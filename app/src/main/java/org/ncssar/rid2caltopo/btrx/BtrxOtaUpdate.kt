package org.ncssar.rid2caltopo.btrx

import java.util.Locale

/**
 * Over-the-air pod firmware update (build 487). Pure state machine: no UI and no Bluetooth
 * types. The host feeds acks, HEALTH, DFU progress and clock ticks, and performs the
 * [Transport] / [Dfu] / [ZipSha] effects.
 *
 * One run updates every node it was given, port then starboard then Desk Pod, after one
 * ground check. A drone board is stopped, then armed after a short settle. Retries stay
 * inside the run. Works with firmware that does not send HEALTH after STOP.
 */
class BtrxOtaUpdate(
    private val transport: Transport,
    private val dfu: Dfu,
) {
    fun interface ZipSha {
        fun matches(): Boolean
    }

    interface Transport {
        fun setListenIgnore()
        /** False when starboard cannot be addressed (no paired Drone Pod). */
        fun sendStarboardStop(): Boolean
        /** START (0x40) to starboard when an update ends and starboard was stopped without rebooting. */
        fun sendStarboardStart(): Boolean = true
        fun sendDeskStop()
        fun sendDfu(target: Int, op: Int, token: Long)
        /** Stop Desk Pod reconnect and scanning while this pod's DFU link is in use. */
        fun holdDeskLink() {}
        /** Allow Desk Pod reconnect again. */
        fun releaseDeskLink() {}
        /** Drop the app's GATT to the Desk Pod before the bootloader link starts. */
        fun closeDeskGatt() {}
    }

    interface Dfu {
        fun find(address: String)
        fun startTransfer(address: String)
        fun abort()
        /** Look for [address] during rejoin. Default does nothing; the host may call [onBootloaderAdvertised]. */
        fun watch(address: String) {}
        fun stopWatch() {}
    }

    enum class Phase {
        IDLE, CHECKSUM, STOP_SCAN, ARM, GO, BOOTLOADER, TRANSFER, REJOIN, LINK_WAIT,
        DONE, FAILED, CANCELLED
    }

    data class Target(val node: BtrxFirmwareOffer.Node, val build: Int)

    var phase: Phase = Phase.IDLE
        private set
    var message: String? = null
        private set
    var detail: String? = null
        private set
    var step: String = ""
        private set
    var progressLine: String? = null
        private set
    var overall: String? = null
        private set
    var results: List<String> = emptyList()
        private set
    val logs = ArrayList<String>()
    /** Listen mode at Start. Remembered so the host does not switch back to Scan. */
    var previousListenWasIgnore: Boolean? = null
        private set
    /** True after Start has forced Ignore. Never cleared: Scan is not restored. */
    var listenForcedIgnore: Boolean = false
        private set
    /** Always false. The machine has no path that returns listen mode to Scan. */
    val restoresListen: Boolean = false

    private data class Item(
        val node: BtrxFirmwareOffer.Node,
        val fromBuild: Int,
        var ok: Boolean = false,
        var fail: String? = null,
        var goSent: Boolean = false,
        var restarting: Boolean = false,
        var transferStarted: Boolean = false,
    )

    private val items = ArrayList<Item>()
    private var index = 0
    private var bundled = 0
    private var now = 0L
    private var deadline = 0L
    private var tokenFails = 0
    private var busyRetries = 0
    private var armTries = 0
    private var armTimeouts = 0
    private var goTries = 0
    private var goLost = 0
    private var sentArm = false
    private var portSilentTries = 0
    private var transferTries = 0
    private var bootScans = 0
    private var bootRetries = 0
    private var oldBuildRetries = 0
    private var nodeStartedAt = 0L
    private var armedAt = 0L
    private var goToken = 0L
    private var waitingBusy = false
    private var waitingPort = false
    private var deskStop = false
    private var needDeskQuiet = false
    private var deskQuiet = false
    private var nodesNeedDrone = false
    private var starboardScanning: Int? = null
    private var portScanning: Int? = null
    private var deskScanning: Int? = null
    private var bootAt = 0L
    private var findStarted = false
    private var sawOldApp = false
    private var dfuAddress = ""
    private var lastProgress = -1
    private var transferDeadline = 0L
    private var deskHeld = false
    private var starboardStopped = false
    private var recoverAny = false
    private var deskLinkReady = true
    private var linkDownAt = 0L
    private var rejoinSawAda = false
    private var rejoinSawDown = false
    private var airborne = false
    /** Latest non-zero build heard for a node that may not be in this run. */
    private val knownBuild = HashMap<BtrxFirmwareOffer.Node, Int>()
    /** Node already advertising AdaDFU when its update starts. */
    private val alreadyAda = HashMap<BtrxFirmwareOffer.Node, String>()

    val finished: Boolean
        get() = phase == Phase.DONE || phase == Phase.FAILED || phase == Phase.CANCELLED

    fun start(
        nowMs: Long,
        nodes: List<Target>,
        bundledBuild: Int,
        zip: ZipSha,
        listenWasIgnore: Boolean,
        starboardScanning: Int?,
        portScanning: Int?,
        deskScanning: Int?,
        alreadyAdvertising: Map<BtrxFirmwareOffer.Node, String> = emptyMap(),
        knownBuilds: Map<BtrxFirmwareOffer.Node, Int?> = emptyMap(),
    ) {
        if (phase != Phase.IDLE || nodes.isEmpty()) return
        now = nowMs
        bundled = bundledBuild
        recoverAny = false
        rememberBuilds(knownBuilds)
        items.clear()
        orderedNodes(nodes).forEach { items += Item(it.node, it.build) }
        index = 0
        if (starboardBlockedByPort()) {
            log("BBOTA start refused: port before starboard")
            failEarly(BtrxOtaText.PORT_BEFORE_STARBOARD)
            return
        }
        alreadyAda.clear()
        alreadyAda.putAll(alreadyAdvertising)
        this.starboardScanning = starboardScanning
        this.portScanning = portScanning
        this.deskScanning = deskScanning
        previousListenWasIgnore = listenWasIgnore
        phase = Phase.CHECKSUM
        log("BBOTA start nodes=${items.joinToString(",") { it.node.logName }} bundled=${hex(bundledBuild)}")
        if (!zip.matches()) {
            log("BBOTA sha256 mismatch")
            failEarly(BtrxOtaText.CHECKSUM_FAIL)
            return
        }
        log("BBOTA sha256 ok")
        if (!listenWasIgnore) transport.setListenIgnore()
        listenForcedIgnore = true
        beginNode(resetBudget = true)
    }

    fun tick(nowMs: Long) {
        now = nowMs
        when (phase) {
            Phase.STOP_SCAN -> if (now >= deadline) {
                if (!deskStop) log("BBOTA stop_scan unconfirmed; continuing")
                else log("BBOTA stop_scan unconfirmed; continuing")
                armCurrent()
            }
            Phase.TRANSFER -> if (now >= transferDeadline) retryTransfer("stall")
            Phase.ARM -> when {
                waitingBusy && now - nodeStartedAt >= BUSY_BUDGET_MS -> failNode(BtrxOtaText.busy(labelNode()))
                waitingBusy && now >= deadline -> armCurrent()
                waitingPort && now >= deadline -> armCurrent()
                !waitingBusy && !waitingPort && now >= deadline -> onArmTimeout()
            }
            Phase.GO -> if (now >= deadline) onGoTimeout()
            Phase.BOOTLOADER -> onBootTick()
            Phase.REJOIN -> onRejoinTick()
            Phase.LINK_WAIT -> if (now >= deadline) failNode(linkLost())
            else -> Unit
        }
    }

    fun cancel(nowMs: Long) {
        now = nowMs
        if (phase == Phase.IDLE || finished) return
        val item = items.getOrNull(index)
        val inBootloader = item?.restarting == true && !item.ok
        if (phase == Phase.BOOTLOADER || phase == Phase.TRANSFER || inBootloader) dfu.abort()
        dfu.stopWatch()
        releaseDesk()
        resumeStarboardIfStopped()
        log("BBOTA cancel")
        phase = Phase.CANCELLED
        message = BtrxOtaText.CANCELLED
        step = BtrxOtaText.CANCELLED
        detail = item?.takeIf { inBootloader }?.let { if (recoverAny) BtrxOtaText.powerCycleBoard() else BtrxOtaText.powerCycle(it.node) }
        progressLine = null
        results = if (items.isEmpty()) emptyList() else resultLines()
    }

    /** Short or undecodable payloads are ignored, as are acks for another target or op. */
    fun onAckBytes(nowMs: Long, bytes: ByteArray) {
        now = nowMs
        val ack = try {
            BtrxProtocol.parseDfuAck(bytes)
        } catch (_: BtrxProtocol.PayloadException) {
            return
        }
        onAck(ack)
    }

    fun onAck(nowMs: Long, ack: BtrxProtocol.DfuAck) {
        now = nowMs
        onAck(ack)
    }

    fun onStopAck(nowMs: Long) {
        now = nowMs
        if (phase != Phase.STOP_SCAN || deskStop) return
        log("BBOTA stop_scan ack")
        armCurrent()
    }

    fun onPortScanning(nowMs: Long, scanning: Int) {
        now = nowMs
        portScanning = scanning
    }

    /** Live aircraft telemetry. Before a drone board is armed, airborne ends the run. */
    fun onAirborne(nowMs: Long, on: Boolean) {
        now = nowMs
        airborne = on
        if (!on || finished || sentArm) return
        val item = items.getOrNull(index) ?: return
        if (item.node == BtrxFirmwareOffer.Node.DESK) return
        if (phase == Phase.STOP_SCAN || phase == Phase.LINK_WAIT) failNode(BtrxOtaText.AIRBORNE)
    }

    /** Desk Pod GATT. A drone-board image transfer keeps going while this is down. */
    fun onDeskLink(nowMs: Long, ready: Boolean) {
        now = nowMs
        val was = deskLinkReady
        deskLinkReady = ready
        if (ready) {
            if (phase == Phase.LINK_WAIT) {
                log("BBOTA ${nameOf(current())} link back")
                beginNode(resetBudget = false)
            } else if (phase == Phase.REJOIN) {
                linkDownAt = 0L
            }
            return
        }
        if (was) onLinkLost()
    }

    fun onStarboardHealth(nowMs: Long, scanning: Int, build: Int, portBuild: Int?) {
        now = nowMs
        starboardScanning = scanning
        rememberBuild(BtrxFirmwareOffer.Node.STARBOARD, build)
        rememberBuild(BtrxFirmwareOffer.Node.PORT, portBuild)
        if (phase == Phase.BOOTLOADER) noteOldApp(build, portBuild)
        if (phase != Phase.REJOIN) return
        if (!deskLinkReady && !recoverAny && current().node != BtrxFirmwareOffer.Node.DESK) return
        if (recoverAny) {
            if (build == bundled || portBuild == bundled) nodeOk(current(), bundled)
            return
        }
        val item = current()
        when (item.node) {
            BtrxFirmwareOffer.Node.PORT -> considerBuild(item, portBuild, rebooted = scanning == 1)
            BtrxFirmwareOffer.Node.STARBOARD -> considerBuild(item, build, rebooted = scanning == 1)
            BtrxFirmwareOffer.Node.DESK -> Unit
        }
    }

    fun onDeskHealth(nowMs: Long, scanning: Int, build: Int, linkReady: Boolean) {
        now = nowMs
        deskScanning = scanning
        rememberBuild(BtrxFirmwareOffer.Node.DESK, build)
        onDeskLink(nowMs, linkReady)
        if (finished) return
        if (phase == Phase.STOP_SCAN && deskStop && scanning == 0) {
            deskQuiet = true
            armCurrent()
            return
        }
        if (phase == Phase.BOOTLOADER && current().node == BtrxFirmwareOffer.Node.DESK && build == current().fromBuild) {
            sawOldApp = true
        }
        if (phase != Phase.REJOIN) return
        if (!linkReady) {
            rejoinSawDown = true
            return
        }
        if (recoverAny) {
            if (build == bundled) nodeOk(current(), bundled)
            return
        }
        if (current().node == BtrxFirmwareOffer.Node.DESK) {
            considerBuild(current(), build, rebooted = rejoinSawDown)
        }
    }

    /**
     * After cancel or failure once RESTARTING was seen: the node, its bootloader address, and the
     * build it had. Null once that node has rejoined or no restart began.
     * [recoverAny] has no node name; the first value is null.
     */
    fun leftInBootloader(): Triple<BtrxFirmwareOffer.Node?, String, Int>? {
        if (phase != Phase.FAILED && phase != Phase.CANCELLED) return null
        val item = items.getOrNull(index) ?: return null
        if (!item.restarting || item.ok || dfuAddress.isEmpty()) return null
        val node = if (recoverAny) null else item.node
        return Triple(node, dfuAddress, item.fromBuild)
    }

    /**
     * Finish an update for a board already in the bootloader. Skips STOP, arm and go.
     * [node] null waits for whichever board next reports [bundledBuild]. The sheet says
     * "the board", never a guessed role.
     */
    fun startRecovery(
        nowMs: Long,
        node: BtrxFirmwareOffer.Node?,
        fromBuild: Int,
        address: String,
        bundledBuild: Int,
        zip: ZipSha,
        listenWasIgnore: Boolean,
        knownBuilds: Map<BtrxFirmwareOffer.Node, Int?> = emptyMap(),
    ) {
        if (phase != Phase.IDLE && !finished) return
        if (address.isEmpty()) return
        now = nowMs
        bundled = bundledBuild
        recoverAny = node == null
        rememberBuilds(knownBuilds)
        items.clear()
        items += Item(node ?: BtrxFirmwareOffer.Node.DESK, fromBuild)
        index = 0
        alreadyAda.clear()
        items[0].restarting = true
        dfuAddress = address
        previousListenWasIgnore = listenWasIgnore
        phase = Phase.CHECKSUM
        log("BBOTA recovery start")
        if (!zip.matches()) {
            log("BBOTA sha256 mismatch")
            failEarly(BtrxOtaText.CHECKSUM_FAIL)
            return
        }
        log("BBOTA sha256 ok")
        if (!listenWasIgnore) transport.setListenIgnore()
        listenForcedIgnore = true
        if (recoverAny || items[0].node == BtrxFirmwareOffer.Node.DESK) {
            holdDesk()
            transport.closeDeskGatt()
        }
        beginTransfer(items[0])
    }

    fun onBootloaderFound(nowMs: Long) {
        now = nowMs
        if (phase != Phase.BOOTLOADER) return
        beginTransfer(current())
    }

    /** The bootloader address was seen again. During rejoin this arms a transfer retry at the timeout. */
    fun onBootloaderAdvertised(nowMs: Long, address: String) {
        now = nowMs
        if (address.isEmpty() || phase != Phase.REJOIN) return
        if (dfuAddress.isEmpty() || address.equals(dfuAddress, ignoreCase = true)) rejoinSawAda = true
    }

    fun onDfuProgress(nowMs: Long, percent: Int) {
        now = nowMs
        if (phase != Phase.TRANSFER) return
        val p = percent.coerceIn(0, 100)
        if (p == lastProgress) return
        lastProgress = p
        transferDeadline = now + TRANSFER_STALL_MS
        val item = current()
        progressLine = progressText(item, p)
        step = progressLine!!
        log("BBOTA ${nameOf(item)} dfu progress=$p")
    }

    fun onDfuDone(nowMs: Long) {
        now = nowMs
        if (phase != Phase.TRANSFER) return
        releaseDesk()
        dfu.watch(dfuAddress)
        val item = current()
        phase = Phase.REJOIN
        deadline = now + REJOIN_TIMEOUT_MS
        linkDownAt = if (deskLinkReady) 0L else now
        rejoinSawAda = false
        rejoinSawDown = !deskLinkReady && item.node == BtrxFirmwareOffer.Node.DESK
        step = if (recoverAny) "Waiting for the board to report back." else rejoinStep(item)
        progressLine = null
    }

    fun onDfuError(nowMs: Long, text: String) {
        now = nowMs
        if (phase != Phase.TRANSFER && phase != Phase.BOOTLOADER) return
        retryTransfer("connect", text)
    }

    private fun onAck(ack: BtrxProtocol.DfuAck) {
        if (phase != Phase.ARM && phase != Phase.GO) return
        val item = items.getOrNull(index) ?: return
        if (ack.target != item.node.wire) return
        if (phase == Phase.ARM && ack.op != BtrxProtocol.DFU_OP_ARM) return
        if (phase == Phase.GO && ack.op != BtrxProtocol.DFU_OP_GO) return
        if (waitingBusy || waitingPort) return
        log("BBOTA ${item.node.logName} ack status=${BtrxProtocol.dfuStatusName(ack.status)}")
        when (ack.status) {
            BtrxProtocol.DFU_S_ARMED -> if (phase == Phase.ARM) {
                armedAt = now
                goToken = ack.token
                goTries = 0
                armTimeouts = 0
                sendGo(item, ack.token)
            }
            BtrxProtocol.DFU_S_RESTARTING -> if (phase == Phase.GO) enterBootloader(item, ack.address)
            BtrxProtocol.DFU_S_BAD_REQUEST -> failNode(BtrxOtaText.refused(labelNode()))
            BtrxProtocol.DFU_S_BAD_TOKEN -> {
                tokenFails++
                log("BBOTA ${item.node.logName} token retry=$tokenFails")
                if (tokenFails >= MAX_TOKEN) failNode(BtrxOtaText.rejectedToken(labelNode()))
                else armCurrent()
            }
            BtrxProtocol.DFU_S_BUSY -> onBusy(item)
            BtrxProtocol.DFU_S_PORT_NOT_HEARD -> onPortSilent(item)
            else -> Unit
        }
    }

    private fun beginNode(resetBudget: Boolean) {
        val item = current()
        if (resetBudget) {
            nodeStartedAt = now
            busyRetries = 0
            transferTries = 0
            bootRetries = 0
            oldBuildRetries = 0
        }
        armTries = 0
        armTimeouts = 0
        goTries = 0
        goLost = 0
        sentArm = false
        tokenFails = 0
        portSilentTries = 0
        bootScans = 0
        waitingBusy = false
        waitingPort = false
        deskStop = false
        sawOldApp = false
        rejoinSawAda = false
        val known = alreadyAda.remove(item.node)
        if (known != null) {
            log("BBOTA ${item.node.logName} already AdaDFU")
            item.restarting = true
            dfuAddress = known
            if (item.node == BtrxFirmwareOffer.Node.DESK) {
                holdDesk()
                transport.closeDeskGatt()
            }
            beginTransfer(item)
            return
        }
        if (item.node != BtrxFirmwareOffer.Node.DESK && airborne) {
            failNode(BtrxOtaText.AIRBORNE)
            return
        }
        if (!deskLinkReady) {
            enterLinkWait()
            return
        }
        if (item.node == BtrxFirmwareOffer.Node.DESK) beginDeskStop() else beginDroneStop()
    }

    private fun beginDroneStop() {
        nodesNeedDrone = true
        deskStop = false
        if (!transport.sendStarboardStop()) {
            if (index == 0 && items.none { it.ok }) failEarly(BtrxOtaText.STOP_FAIL)
            else failNode(BtrxOtaText.STOP_FAIL)
            log("BBOTA stop_scan timeout")
            return
        }
        starboardStopped = true
        log("BBOTA stop_scan sent")
        phase = Phase.STOP_SCAN
        deadline = now + STOP_SETTLE_MS
        step = BtrxOtaText.stopping(labelNode(), index + 1, items.size)
        overall = null
        progressLine = null
    }

    private fun beginDeskStop() {
        nodesNeedDrone = false
        needDeskQuiet = deskScanning == 1
        if (!needDeskQuiet) {
            armCurrent()
            return
        }
        transport.sendDeskStop()
        log("BBOTA stop_scan sent")
        deskStop = true
        deskQuiet = false
        phase = Phase.STOP_SCAN
        deadline = now + DESK_STOP_TIMEOUT_MS
        step = BtrxOtaText.stopping(labelNode(), index + 1, items.size)
        overall = null
        progressLine = null
    }

    private fun armCurrent() {
        val item = current()
        if (item.node != BtrxFirmwareOffer.Node.DESK && airborne) {
            failNode(BtrxOtaText.AIRBORNE)
            return
        }
        if (!deskLinkReady) {
            enterLinkWait()
            return
        }
        waitingBusy = false
        waitingPort = false
        deskStop = false
        armTries++
        sentArm = true
        phase = Phase.ARM
        deadline = now + ACK_TIMEOUT_MS
        overall = null
        progressLine = null
        step = BtrxOtaText.arming(labelNode(), index + 1, items.size)
        transport.sendDfu(item.node.wire, BtrxProtocol.DFU_OP_ARM, 0)
        log("BBOTA ${nameOf(item)} arm token=0")
    }

    private fun onArmTimeout() {
        val item = current()
        armTimeouts++
        if (armTimeouts >= MAX_STEP) {
            failNode(BtrxOtaText.noAnswer(labelNode()))
            return
        }
        log("BBOTA ${nameOf(item)} arm timeout retry=$armTimeouts")
        armCurrent()
    }

    private fun onGoTimeout() {
        val item = current()
        val tokenLost = now - armedAt >= TOKEN_VALID_MS || goTries >= MAX_STEP
        if (!tokenLost) {
            log("BBOTA ${nameOf(item)} go timeout retry=$goTries")
            sendGo(item, goToken)
            return
        }
        goLost++
        log("BBOTA ${nameOf(item)} go lost retry=$goLost")
        if (goLost >= MAX_STEP) failNode(BtrxOtaText.noAnswer(labelNode()))
        else armCurrent()
    }

    private fun onBusy(item: Item) {
        val stepName = if (phase == Phase.GO) "go" else "arm"
        busyRetries++
        log("BBOTA ${nameOf(item)} $stepName busy retry=$busyRetries")
        if (busyRetries > MAX_BUSY || now - nodeStartedAt >= BUSY_BUDGET_MS) {
            failNode(BtrxOtaText.busy(labelNode()))
            return
        }
        if (item.node != BtrxFirmwareOffer.Node.DESK) transport.sendStarboardStop()
        waitingBusy = true
        waitingPort = false
        phase = Phase.ARM
        deadline = now + BUSY_RETRY_MS
        step = BtrxOtaText.busy(labelNode())
    }

    private fun onPortSilent(item: Item) {
        portSilentTries++
        log("BBOTA ${item.node.logName} arm port_silent retry=$portSilentTries")
        if (portSilentTries >= MAX_PORT) {
            failNode(BtrxOtaText.PORT_SILENT)
            return
        }
        waitingPort = true
        waitingBusy = false
        phase = Phase.ARM
        deadline = now + PORT_RETRY_MS
        step = BtrxOtaText.PORT_SILENT
    }

    private fun sendGo(item: Item, token: Long) {
        goTries++
        item.goSent = true
        waitingBusy = false
        phase = Phase.GO
        deadline = now + ACK_TIMEOUT_MS
        step = BtrxOtaText.going(labelNode(), index + 1, items.size)
        transport.sendDfu(item.node.wire, BtrxProtocol.DFU_OP_GO, token)
        log("BBOTA ${nameOf(item)} go token=0x%08x".format(Locale.US, token and 0xFFFFFFFFL))
        if (item.node == BtrxFirmwareOffer.Node.DESK) holdDesk()
    }

    private fun enterBootloader(item: Item, address: String) {
        item.restarting = true
        dfuAddress = address
        findStarted = false
        bootScans = 0
        sawOldApp = false
        bootAt = now
        phase = Phase.BOOTLOADER
        step = BtrxOtaText.finding(labelNode(), index + 1, items.size)
        progressLine = null
        if (item.node == BtrxFirmwareOffer.Node.DESK) transport.closeDeskGatt()
    }

    private fun onBootTick() {
        if (!findStarted && now >= bootAt + BOOTLOADER_DELAY_MS) {
            findStarted = true
            bootScans = 1
            dfu.find(dfuAddress)
        }
        val searchEnd = bootAt + BOOTLOADER_DELAY_MS + BOOTLOADER_TIMEOUT_MS * bootScans.coerceAtLeast(1)
        if (now < searchEnd) return
        val item = current()
        if (sawOldApp && !item.transferStarted && bootRetries < MAX_BOOT_RETRY) {
            bootRetries++
            log("BBOTA ${nameOf(item)} boot old retry=$bootRetries")
            item.restarting = false
            beginNode(resetBudget = false)
            return
        }
        if (bootScans < 2) {
            bootScans++
            log("BBOTA ${nameOf(item)} boot rescan=$bootScans")
            dfu.find(dfuAddress)
            return
        }
        failNode(BtrxOtaText.notFound(labelNode()))
    }

    private fun noteOldApp(build: Int, portBuild: Int?) {
        val item = current()
        if (item.transferStarted) return
        val reported = when (item.node) {
            BtrxFirmwareOffer.Node.PORT -> portBuild
            BtrxFirmwareOffer.Node.STARBOARD -> build
            BtrxFirmwareOffer.Node.DESK -> null
        }
        if (reported != null && reported == item.fromBuild) sawOldApp = true
    }

    private fun beginTransfer(item: Item) {
        dfu.stopWatch()
        phase = Phase.TRANSFER
        item.transferStarted = true
        lastProgress = -1
        transferDeadline = now + TRANSFER_STALL_MS
        overall = null
        val line = progressText(item, 0)
        step = line
        progressLine = line
        dfu.startTransfer(dfuAddress)
    }

    private fun retryTransfer(reason: String, error: String? = null) {
        val item = current()
        transferTries++
        dfu.abort()
        log("BBOTA ${nameOf(item)} transfer $reason retry=$transferTries")
        if (transferTries >= MAX_TRANSFER) {
            val text = when {
                reason == "stall" -> if (recoverAny) "The board update stopped making progress." else BtrxOtaText.stalled(item.node)
                !error.isNullOrBlank() -> error
                else -> if (recoverAny) "The board update stopped making progress." else BtrxOtaText.stalled(item.node)
            }
            failNode(text)
            return
        }
        beginTransfer(item)
    }

    private fun onRejoinTick() {
        val item = current()
        if (!deskLinkReady && item.node != BtrxFirmwareOffer.Node.DESK && !recoverAny) {
            if (linkDownAt == 0L) linkDownAt = now
            if (now - linkDownAt >= LINK_WAIT_MS) failNode(linkLost())
            return
        }
        if (now >= deadline) {
            if (rejoinSawAda) {
                log("BBOTA ${nameOf(item)} rejoin adadfu")
                retryTransfer("rejoin")
            } else {
                failNode(if (recoverAny) "The board did not report back after the update." else BtrxOtaText.noReport(item.node))
            }
        }
    }

    private fun considerBuild(item: Item, build: Int?, rebooted: Boolean) {
        if (build == null || build == 0) return
        if (build == bundled) {
            nodeOk(item, build)
            return
        }
        if (build == item.fromBuild) {
            if (!rebooted) return
            oldBuildRetries++
            log("BBOTA ${nameOf(item)} rejoin old retry=$oldBuildRetries")
            if (oldBuildRetries > MAX_OLD_BUILD) {
                failNode(BtrxOtaText.reports(labelNode(), build))
            } else {
                item.restarting = false
                beginNode(resetBudget = false)
            }
            return
        }
        failNode(BtrxOtaText.reports(labelNode(), build))
    }

    private fun onLinkLost() {
        if (finished || phase == Phase.IDLE || phase == Phase.CHECKSUM || phase == Phase.LINK_WAIT) return
        val item = items.getOrNull(index) ?: return
        val droneImage = item.node != BtrxFirmwareOffer.Node.DESK && (phase == Phase.TRANSFER || phase == Phase.BOOTLOADER)
        val deskDfu = item.node == BtrxFirmwareOffer.Node.DESK && (phase == Phase.TRANSFER || phase == Phase.BOOTLOADER)
        if (droneImage || deskDfu) return
        if (phase == Phase.REJOIN) {
            if (linkDownAt == 0L) linkDownAt = now
            if (item.node == BtrxFirmwareOffer.Node.DESK) rejoinSawDown = true
            return
        }
        enterLinkWait()
    }

    private fun enterLinkWait() {
        phase = Phase.LINK_WAIT
        deadline = now + LINK_WAIT_MS
        waitingBusy = false
        waitingPort = false
        step = "Waiting for the Desk Pod link for ${labelNode()} (${index + 1} of ${items.size})."
        progressLine = null
        log("BBOTA ${nameOf(current())} link wait")
    }

    private fun holdDesk() {
        if (deskHeld) return
        deskHeld = true
        log("BBOTA desk link hold")
        transport.holdDeskLink()
    }

    private fun releaseDesk() {
        if (!deskHeld) return
        deskHeld = false
        log("BBOTA desk link release")
        transport.releaseDeskLink()
    }

    private fun resumeStarboardIfStopped() {
        if (!starboardStopped) return
        starboardStopped = false
        if (transport.sendStarboardStart()) {
            log("BBOTA start_scan sent")
        }
    }

    private fun nodeOk(item: Item, build: Int) {
        item.ok = true
        item.fail = null
        if (item.node == BtrxFirmwareOffer.Node.STARBOARD) starboardStopped = false
        dfu.stopWatch()
        log("BBOTA ${nameOf(item)} rejoined build=${hex(build)}")
        index++
        if (index >= items.size) finishOk()
        else beginNode(resetBudget = true)
    }

    private fun finishOk() {
        releaseDesk()
        resumeStarboardIfStopped()
        phase = Phase.DONE
        message = if (claimAllUpdated()) BtrxOtaText.allUpdated(bundled) else BtrxOtaText.FINISHED
        step = message!!
        detail = null
        progressLine = null
        overall = null
        results = resultLines()
        log("BBOTA done ok=${okList()}")
    }

    private fun failNode(text: String) {
        val item = items.getOrNull(index)
        item?.fail = text
        dfu.stopWatch()
        releaseDesk()
        resumeStarboardIfStopped()
        phase = Phase.FAILED
        message = text
        step = text
        detail = if (item?.restarting == true) {
            if (recoverAny) BtrxOtaText.ADVICE_ADA else BtrxOtaText.powerCycle(item.node)
        } else null
        progressLine = null
        results = resultLines()
        val failed = item?.let { nameOf(it) } ?: "none"
        log("BBOTA done ok=${okList()} fail=$failed")
    }

    private fun failEarly(text: String) {
        releaseDesk()
        phase = Phase.FAILED
        message = text
        step = text
        detail = null
        progressLine = null
        overall = null
        results = emptyList()
    }

    /**
     * "All pods updated" only when this run included every node, or each node left out already
     * reports the bundled build or newer. A nameless recovery does not count as covering Desk Pod.
     * Build 0 is unknown and is not current.
     */
    private fun claimAllUpdated(): Boolean {
        if (recoverAny) return everyNode().all { knownCurrent(it) }
        val ran = items.map { it.node }.toSet()
        if (ran.size >= everyNode().size) return true
        return everyNode().all { it in ran || knownCurrent(it) }
    }

    private fun knownCurrent(node: BtrxFirmwareOffer.Node): Boolean {
        val build = knownBuild[node] ?: return false
        return build != 0 && build >= bundled
    }

    private fun rememberBuilds(known: Map<BtrxFirmwareOffer.Node, Int?>) {
        knownBuild.clear()
        known.forEach { (node, build) -> rememberBuild(node, build) }
    }

    /** 0 and null are unknown, so they do not replace a build already heard. */
    private fun rememberBuild(node: BtrxFirmwareOffer.Node, build: Int?) {
        if (build == null || build == 0) return
        knownBuild[node] = build
    }

    private fun everyNode() = listOf(
        BtrxFirmwareOffer.Node.PORT,
        BtrxFirmwareOffer.Node.STARBOARD,
        BtrxFirmwareOffer.Node.DESK,
    )

    /** Port (Pod B) before starboard (Pod A) before the Desk Pod. 0x0120 raises the inter-board cable baud. */
    private fun orderedNodes(nodes: List<Target>): List<Target> {
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            val order = org.ncssar.rid2caltopo.core.R2cNative.otaOrderedNodes(nodes.map { it.node.wire })
            if (order != null) {
                val byWire = nodes.associateBy { it.node.wire }
                return order.mapNotNull { byWire[it] }
            }
        }
        return nodes.sortedBy { nodeRank(it.node) }
    }

    private fun nodeRank(node: BtrxFirmwareOffer.Node): Int = when (node) {
        BtrxFirmwareOffer.Node.PORT -> 0
        BtrxFirmwareOffer.Node.STARBOARD -> 1
        BtrxFirmwareOffer.Node.DESK -> 2
    }

    /**
     * Starboard OTA is refused unless port is in this run or already at the bundled build.
     * Flashing starboard first would raise the cable baud and lock port out of OTA.
     */
    private fun starboardBlockedByPort(): Boolean {
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            org.ncssar.rid2caltopo.core.R2cNative.otaStarboardBlocked(
                items.map { it.node.wire },
                knownBuild[BtrxFirmwareOffer.Node.PORT],
                bundled,
            )?.let { return it }
        }
        if (items.none { it.node == BtrxFirmwareOffer.Node.STARBOARD }) return false
        if (items.any { it.node == BtrxFirmwareOffer.Node.PORT }) return false
        val port = knownBuild[BtrxFirmwareOffer.Node.PORT] ?: return true
        return port < bundled
    }

    private fun resultLines(): List<String> = items.map { item ->
        val title = if (recoverAny) "A board" else item.node.title
        when {
            item.ok -> "$title updated to ${hex(bundled)}."
            item.fail == null -> "$title not updated: not started."
            item.restarting -> "$title not updated: still ${hex(item.fromBuild)}, in update mode (AdaDFU). ${BtrxOtaText.ADVICE_ADA}"
            else -> "$title not updated: ${item.fail}"
        }
    }

    private fun okList(): String {
        val names = items.filter { it.ok }.joinToString(",") { nameOf(it) }
        return names.ifEmpty { "none" }
    }

    private fun labelNode(): BtrxFirmwareOffer.Node = current().node

    private fun nameOf(item: Item) = if (recoverAny) "board" else item.node.logName

    private fun progressText(item: Item, percent: Int): String {
        val k = index + 1
        val n = items.size
        return if (recoverAny) "Updating the board ($k of $n): $percent%" else BtrxOtaText.updating(item.node, k, n, percent)
    }

    private fun rejoinStep(item: Item): String {
        if (item.node == BtrxFirmwareOffer.Node.DESK && !deskLinkReady) {
            return "Waiting for the Desk Pod to reconnect (${index + 1} of ${items.size})."
        }
        return BtrxOtaText.rejoining(item.node, index + 1, items.size)
    }

    private fun linkLost(): String {
        val item = items.getOrNull(index)
        val who = if (item == null) "The board" else if (recoverAny) "The board" else "The ${item.node.title}"
        return "$who was not updated: the Desk Pod link did not return. Move closer to the Desk Pod and try again."
    }

    private fun current(): Item = items[index]

    private fun log(line: String) {
        logs += line
    }

    private fun hex(v: Int): String = BtrxFirmwareOffer.hex4(v)

    companion object {
        const val STOP_SETTLE_MS = 1_500L
        const val DESK_STOP_TIMEOUT_MS = 10_000L
        const val ACK_TIMEOUT_MS = 10_000L
        const val TOKEN_VALID_MS = 30_000L
        const val BUSY_RETRY_MS = 2_000L
        const val BUSY_BUDGET_MS = 60_000L
        const val PORT_RETRY_MS = 5_000L
        const val BOOTLOADER_DELAY_MS = 2_000L
        const val BOOTLOADER_TIMEOUT_MS = 30_000L
        const val REJOIN_TIMEOUT_MS = 120_000L
        const val LINK_WAIT_MS = 120_000L
        const val TRANSFER_STALL_MS = 45_000L
        const val MAX_TOKEN = 3
        const val MAX_BUSY = 10
        const val MAX_STEP = 3
        const val MAX_PORT = 3
        const val MAX_TRANSFER = 3
        const val MAX_BOOT_RETRY = 2
        const val MAX_OLD_BUILD = 1
    }
}

/** Strings shared with the iOS update sheet. */
object BtrxOtaText {
    const val SHEET = "Update pod firmware"
    const val GROUND = "The drone is on the ground and powered."
    const val AIRBORNE = "The drone is airborne."
    const val START = "Start update"
    const val CANCEL = "Cancel"
    const val CLOSE = "Close"
    const val UPDATE = "Update"
    const val CHECKSUM_FAIL = "Bundled firmware failed its checksum. Update not started."
    const val STOP_FAIL = "Could not stop Drone Pod scanning. Update not started."
    const val CANCELLED = "Update cancelled."
    const val PORT_SILENT = "The starboard board cannot hear the port board."
    const val PORT_BEFORE_STARBOARD = "Update the Port board before Starboard. Starboard first would leave Port unreachable over the air."
    const val ADVICE_ADA = "Use Finish update if it stays in update mode. Power-cycle it if it does not come back. Flash over USB if Finish update does not work."
    const val RECOVERY = "A board is in update mode (AdaDFU)."
    const val FINISH = "Finish update"
    const val FINISHED = "Update finished."

    fun refused(node: BtrxFirmwareOffer.Node) = "The ${shown(node)} refused the update request."
    fun busy(node: BtrxFirmwareOffer.Node) = "The ${shown(node)} is busy (scanning, pairing or calibration)."
    fun rejectedToken(node: BtrxFirmwareOffer.Node) = "The ${shown(node)} rejected the update token."
    fun noAnswer(node: BtrxFirmwareOffer.Node) = "No answer from the ${shown(node)}."
    fun notFound(node: BtrxFirmwareOffer.Node) = "Could not find the ${shown(node)} in update mode."
    fun noReport(node: BtrxFirmwareOffer.Node) = "The ${shown(node)} did not report back after the update."
    fun reports(node: BtrxFirmwareOffer.Node, build: Int) =
        "The ${shown(node)} reports ${BtrxFirmwareOffer.hex4(build)} after the update."
    fun stalled(node: BtrxFirmwareOffer.Node) = "The ${shown(node)} update stopped making progress."
    fun powerCycle(node: BtrxFirmwareOffer.Node) =
        "${node.title} may be in update mode; power-cycle it if it does not come back. Use Finish update if it stays in update mode."
    fun powerCycleBoard() =
        "The board may be in update mode; power-cycle it if it does not come back. Use Finish update if it stays in update mode."
    fun allUpdated(bundled: Int) = "All pods updated to ${BtrxFirmwareOffer.hex4(bundled)}."
    fun updating(node: BtrxFirmwareOffer.Node, k: Int, n: Int, percent: Int) =
        "Updating ${node.title} ($k of $n): $percent%"
    fun stopping(node: BtrxFirmwareOffer.Node, k: Int, n: Int) =
        "Stopping Drone Pod scanning for ${node.title} ($k of $n)."
    fun arming(node: BtrxFirmwareOffer.Node, k: Int, n: Int) =
        "Asking the ${shown(node)} to prepare the update ($k of $n)."
    fun going(node: BtrxFirmwareOffer.Node, k: Int, n: Int) =
        "Starting the ${shown(node)} update ($k of $n)."
    fun finding(node: BtrxFirmwareOffer.Node, k: Int, n: Int) =
        "Looking for the ${shown(node)} in update mode ($k of $n)."
    fun rejoining(node: BtrxFirmwareOffer.Node, k: Int, n: Int) =
        "Waiting for the ${shown(node)} to report back ($k of $n)."

    private fun shown(node: BtrxFirmwareOffer.Node) = node.title
}

/** Build 488: rules for the recovery watch after a failed or cancelled OTA. Pure, so both can be unit tested. */
internal object BtrxOtaRecovery {
    const val BOOTLOADER_NAME = "AdaDFU"

    /**
     * The idle scan saw a board in the bootloader. In normal desk mode the Desk Pod advertises from the same
     * address as its bootloader, so a saved address alone is not enough: the advertised name must be "AdaDFU".
     * With no saved address, any AdaDFU counts, as before.
     */
    fun advertisementIsBootloader(want: String?, found: String?, name: String?): Boolean {
        if (name != BOOTLOADER_NAME) return false
        return want == null || found.equals(want, ignoreCase = true)
    }

    /**
     * The node left in the bootloader is back in normal mode: the Desk Pod link is READY and a desk-pod HEALTH
     * arrived (Desk Pod watched), or the watched node's build is at least the bundled build. A null [node]
     * (recovery for whichever board) clears only when every node's build is known and at least [bundled].
     */
    fun backInNormalMode(
        node: BtrxFirmwareOffer.Node?,
        linkReady: Boolean,
        deskPodHealth: Boolean,
        deskBuild: Int?,
        portBuild: Int?,
        starboardBuild: Int?,
        bundled: Int?,
    ): Boolean {
        fun updated(build: Int?) = bundled != null && build != null && build >= bundled
        return when (node) {
            BtrxFirmwareOffer.Node.DESK -> (linkReady && deskPodHealth) || updated(deskBuild)
            BtrxFirmwareOffer.Node.PORT -> updated(portBuild)
            BtrxFirmwareOffer.Node.STARBOARD -> updated(starboardBuild)
            null -> updated(deskBuild) && updated(portBuild) && updated(starboardBuild)
        }
    }
}
