package org.ncssar.rid2caltopo.btrx

import java.util.Locale

/**
 * Over-the-air pod firmware update (build 486). Pure state machine: no UI and no Bluetooth
 * types. The host feeds acks, HEALTH, DFU progress and clock ticks, and performs the
 * [Transport] / [Dfu] / [ZipSha] effects.
 *
 * Phases: [Phase.CHECKSUM], [Phase.STOP_SCAN], [Phase.ARM], [Phase.GO], [Phase.BOOTLOADER],
 * [Phase.TRANSFER], [Phase.REJOIN], then [Phase.DONE], [Phase.FAILED] or [Phase.CANCELLED].
 * DFU_ACK status names in the BBOTA log are [BtrxProtocol.dfuStatusName].
 * Listen mode is forced to Ignore once and is never switched back to Scan.
 * A STOP that is not confirmed within 10 s is logged and the arm still starts.
 * TRANSFER fails when DFU progress does not advance for [TRANSFER_STALL_MS].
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
    }

    enum class Phase {
        IDLE, CHECKSUM, STOP_SCAN, ARM, GO, BOOTLOADER, TRANSFER, REJOIN, DONE, FAILED, CANCELLED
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
    )

    private val items = ArrayList<Item>()
    private var index = 0
    private var bundled = 0
    private var now = 0L
    private var deadline = 0L
    private var tokenFails = 0
    private var busyFails = 0
    private var timeoutRetries = 0
    private var waitingBusy = false
    private var nodesNeedDrone = false
    private var needDeskQuiet = false
    private var starboardQuiet = false
    private var deskQuiet = false
    private var portBlocking = false
    private var stopAck = false
    private var starboardScanning: Int? = null
    private var portScanning: Int? = null
    private var deskScanning: Int? = null
    private var bootAt = 0L
    private var findStarted = false
    private var dfuAddress = ""
    private var lastProgress = -1
    private var transferDeadline = 0L
    private var deskHeld = false
    private var recoverAny = false
    /** Node already advertising AdaDFU at its bootloader address when its update starts. */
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
    ) {
        if (phase != Phase.IDLE || nodes.isEmpty()) return
        now = nowMs
        bundled = bundledBuild
        recoverAny = false
        items.clear()
        nodes.forEach { items += Item(it.node, it.build) }
        index = 0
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
        beginStop(fresh = false)
    }

    fun tick(nowMs: Long) {
        now = nowMs
        when (phase) {
            Phase.STOP_SCAN -> if (now >= deadline) {
                log("BBOTA stop_scan unconfirmed; continuing")
                armFirst()
            }
            Phase.TRANSFER -> if (now >= transferDeadline) stall()
            Phase.ARM -> if (now >= deadline) {
                if (waitingBusy) armCurrent() else onTimeout()
            }
            Phase.GO -> if (now >= deadline) onTimeout()
            Phase.BOOTLOADER -> {
                if (!findStarted && now >= bootAt + BOOTLOADER_DELAY_MS) {
                    findStarted = true
                    dfu.find(dfuAddress)
                }
                if (now >= bootAt + BOOTLOADER_DELAY_MS + BOOTLOADER_TIMEOUT_MS) {
                    failNode(BtrxOtaText.notFound(current().node))
                }
            }
            Phase.REJOIN -> if (now >= deadline) failNode(BtrxOtaText.noReport(current().node))
            else -> Unit
        }
    }

    fun cancel(nowMs: Long) {
        now = nowMs
        if (phase == Phase.IDLE || finished) return
        val item = items.getOrNull(index)
        val inBootloader = item?.restarting == true && !item.ok
        if (phase == Phase.BOOTLOADER || phase == Phase.TRANSFER || inBootloader) dfu.abort()
        releaseDesk()
        log("BBOTA cancel")
        phase = Phase.CANCELLED
        message = BtrxOtaText.CANCELLED
        step = BtrxOtaText.CANCELLED
        detail = item?.takeIf { inBootloader }?.let { BtrxOtaText.powerCycle(it.node) }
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
        if (phase != Phase.STOP_SCAN) return
        stopAck = true
        portBlocking = false
        maybeLeaveStop()
    }

    fun onPortScanning(nowMs: Long, scanning: Int) {
        now = nowMs
        portScanning = scanning
        portBlocking = scanning != 0 && !stopAck
        if (phase == Phase.STOP_SCAN) maybeLeaveStop()
    }

    fun onStarboardHealth(nowMs: Long, scanning: Int, build: Int, portBuild: Int?) {
        now = nowMs
        starboardScanning = scanning
        if (phase == Phase.STOP_SCAN && scanning == 0) {
            starboardQuiet = true
            maybeLeaveStop()
        }
        if (phase != Phase.REJOIN) return
        if (recoverAny) {
            if (build == bundled || portBuild == bundled) nodeOk(current(), bundled)
            return
        }
        val item = current()
        when (item.node) {
            BtrxFirmwareOffer.Node.PORT -> considerBuild(item, portBuild)
            BtrxFirmwareOffer.Node.STARBOARD -> considerBuild(item, build)
            BtrxFirmwareOffer.Node.DESK -> Unit
        }
    }

    fun onDeskHealth(nowMs: Long, scanning: Int, build: Int, linkReady: Boolean) {
        now = nowMs
        deskScanning = scanning
        if (phase == Phase.STOP_SCAN && needDeskQuiet && scanning == 0) {
            deskQuiet = true
            maybeLeaveStop()
        }
        if (phase != Phase.REJOIN) return
        if (recoverAny) {
            if (linkReady && build == bundled) nodeOk(current(), bundled)
            return
        }
        if (current().node == BtrxFirmwareOffer.Node.DESK && linkReady) {
            considerBuild(current(), build)
        }
    }

    /**
     * After cancel or failure once RESTARTING was seen: the node, its bootloader address, and the
     * build it had. Null once that node has rejoined or no restart began.
     */
    fun leftInBootloader(): Triple<BtrxFirmwareOffer.Node, String, Int>? {
        if (phase != Phase.FAILED && phase != Phase.CANCELLED) return null
        val item = items.getOrNull(index) ?: return null
        if (!item.restarting || item.ok || dfuAddress.isEmpty()) return null
        return Triple(item.node, dfuAddress, item.fromBuild)
    }

    /**
     * Finish an update for a board already in the bootloader. Skips STOP, arm and go.
     * [node] null waits for whichever board next reports [bundledBuild].
     */
    fun startRecovery(
        nowMs: Long,
        node: BtrxFirmwareOffer.Node?,
        fromBuild: Int,
        address: String,
        bundledBuild: Int,
        zip: ZipSha,
        listenWasIgnore: Boolean,
    ) {
        if (phase != Phase.IDLE && !finished) return
        if (address.isEmpty()) return
        now = nowMs
        bundled = bundledBuild
        recoverAny = node == null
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

    fun onDfuProgress(nowMs: Long, percent: Int) {
        now = nowMs
        if (phase != Phase.TRANSFER) return
        val p = percent.coerceIn(0, 100)
        if (p == lastProgress) return
        lastProgress = p
        transferDeadline = now + TRANSFER_STALL_MS
        val item = current()
        progressLine = if (recoverAny) "Updating the board: $p%" else BtrxOtaText.updating(item.node, p)
        step = progressLine!!
        log("BBOTA ${if (recoverAny) "board" else item.node.logName} dfu progress=$p")
    }

    fun onDfuDone(nowMs: Long) {
        now = nowMs
        if (phase != Phase.TRANSFER) return
        releaseDesk()
        val item = current()
        phase = Phase.REJOIN
        deadline = now + REJOIN_TIMEOUT_MS
        step = if (recoverAny) "Waiting for the board to come back." else "Waiting for the ${item.node.title} to come back."
        progressLine = null
    }

    fun onDfuError(nowMs: Long, text: String) {
        now = nowMs
        if (phase != Phase.TRANSFER && phase != Phase.BOOTLOADER) return
        failNode(text)
    }

    private fun onAck(ack: BtrxProtocol.DfuAck) {
        if (phase != Phase.ARM && phase != Phase.GO) return
        val item = items.getOrNull(index) ?: return
        if (ack.target != item.node.wire) return
        if (phase == Phase.ARM && ack.op != BtrxProtocol.DFU_OP_ARM) return
        if (phase == Phase.GO && ack.op != BtrxProtocol.DFU_OP_GO) return
        if (waitingBusy) return
        log("BBOTA ${item.node.logName} ack status=${BtrxProtocol.dfuStatusName(ack.status)}")
        when (ack.status) {
            BtrxProtocol.DFU_S_ARMED -> if (phase == Phase.ARM) sendGo(item, ack.token)
            BtrxProtocol.DFU_S_RESTARTING -> if (phase == Phase.GO) enterBootloader(item, ack.address)
            BtrxProtocol.DFU_S_BAD_REQUEST -> failNode(BtrxOtaText.refused(item.node))
            BtrxProtocol.DFU_S_BAD_TOKEN -> {
                tokenFails++
                if (tokenFails >= MAX_TOKEN) failNode(BtrxOtaText.rejectedToken(item.node))
                else armCurrent()
            }
            BtrxProtocol.DFU_S_BUSY -> {
                busyFails++
                if (busyFails >= MAX_BUSY) failNode(BtrxOtaText.busy(item.node))
                else {
                    waitingBusy = true
                    deadline = now + BUSY_RETRY_MS
                    step = BtrxOtaText.busy(item.node)
                }
            }
            BtrxProtocol.DFU_S_PORT_NOT_HEARD -> failNode(BtrxOtaText.PORT_SILENT)
            else -> Unit
        }
    }

    private fun beginStop(fresh: Boolean) {
        nodesNeedDrone = items.any { it.node != BtrxFirmwareOffer.Node.DESK }
        needDeskQuiet = deskScanning == 1
        var sent = false
        if (nodesNeedDrone) {
            if (!transport.sendStarboardStop()) {
                failEarly(BtrxOtaText.STOP_FAIL)
                log("BBOTA stop_scan timeout")
                return
            }
            sent = true
        }
        if (needDeskQuiet) {
            transport.sendDeskStop()
            sent = true
        }
        if (sent) log("BBOTA stop_scan sent")
        if (fresh) {
            starboardQuiet = false
            deskQuiet = false
            stopAck = false
        } else {
            starboardQuiet = starboardScanning == 0
            deskQuiet = deskScanning == 0
            stopAck = false
        }
        portBlocking = portScanning != null && portScanning != 0
        if (!nodesNeedDrone && !needDeskQuiet) {
            armFirst()
            return
        }
        if ((!nodesNeedDrone || starboardQuiet) && !portBlocking && (!needDeskQuiet || deskQuiet)) {
            armFirst()
        } else {
            phase = Phase.STOP_SCAN
            deadline = now + STOP_TIMEOUT_MS
            step = "Stopping Drone Pod scanning."
            overall = nodeCount()
            progressLine = null
        }
    }

    private fun maybeLeaveStop() {
        if (phase != Phase.STOP_SCAN) return
        if (nodesNeedDrone && !starboardQuiet) return
        if (portBlocking && !stopAck) return
        if (needDeskQuiet && !deskQuiet) return
        armFirst()
    }

    private fun armFirst() {
        tokenFails = 0
        busyFails = 0
        timeoutRetries = 0
        armCurrent()
    }

    private fun armCurrent() {
        val item = current()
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
        waitingBusy = false
        phase = Phase.ARM
        deadline = now + ACK_TIMEOUT_MS
        overall = nodeCount()
        progressLine = null
        step = "Asking the ${item.node.title} to prepare the update."
        transport.sendDfu(item.node.wire, BtrxProtocol.DFU_OP_ARM, 0)
        log("BBOTA ${item.node.logName} arm token=0")
    }

    private fun sendGo(item: Item, token: Long) {
        item.goSent = true
        waitingBusy = false
        phase = Phase.GO
        deadline = now + ACK_TIMEOUT_MS
        step = "Starting the ${item.node.title} update."
        transport.sendDfu(item.node.wire, BtrxProtocol.DFU_OP_GO, token)
        log("BBOTA ${item.node.logName} go token=0x%08x".format(Locale.US, token and 0xFFFFFFFFL))
        if (item.node == BtrxFirmwareOffer.Node.DESK) holdDesk()
    }

    private fun enterBootloader(item: Item, address: String) {
        item.restarting = true
        dfuAddress = address
        findStarted = false
        bootAt = now
        phase = Phase.BOOTLOADER
        step = "Waiting for the ${item.node.title} to enter update mode."
        progressLine = null
        if (item.node == BtrxFirmwareOffer.Node.DESK) transport.closeDeskGatt()
    }

    private fun beginTransfer(item: Item) {
        phase = Phase.TRANSFER
        lastProgress = -1
        transferDeadline = now + TRANSFER_STALL_MS
        overall = nodeCount()
        val line = if (recoverAny) "Updating the board: 0%" else BtrxOtaText.updating(item.node, 0)
        step = line
        progressLine = line
        dfu.startTransfer(dfuAddress)
    }

    private fun stall() {
        val item = current()
        dfu.abort()
        log("BBOTA ${if (recoverAny) "board" else item.node.logName} dfu stall")
        failNode(if (recoverAny) "The board update stopped making progress." else BtrxOtaText.stalled(item.node))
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

    private fun onTimeout() {
        if (timeoutRetries >= 1) failNode(BtrxOtaText.noAnswer(current().node))
        else {
            timeoutRetries++
            armCurrent()
        }
    }

    private fun considerBuild(item: Item, build: Int?) {
        if (build == null || build == 0) return
        if (build == item.fromBuild) return
        if (build == bundled) nodeOk(item, build)
        else failNode(BtrxOtaText.reports(item.node, build))
    }

    private fun nodeOk(item: Item, build: Int) {
        item.ok = true
        val name = if (recoverAny) "board" else item.node.logName
        log("BBOTA $name rejoined build=${hex(build)}")
        index++
        if (index >= items.size) finishOk()
        else beginStop(fresh = true)
    }

    private fun finishOk() {
        releaseDesk()
        phase = Phase.DONE
        message = BtrxOtaText.updated(bundled)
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
        releaseDesk()
        phase = Phase.FAILED
        message = text
        step = text
        detail = if (item?.restarting == true && !recoverAny) BtrxOtaText.powerCycle(item.node) else null
        progressLine = null
        results = resultLines()
        val failed = item?.node?.logName ?: "none"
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

    private fun resultLines(): List<String> = items.map { item ->
        when {
            item.ok -> "${if (recoverAny) "A board" else item.node.title} updated to ${hex(bundled)}."
            item.fail != null -> "${if (recoverAny) "A board" else item.node.title} failed: ${item.fail}"
            else -> "${if (recoverAny) "A board" else item.node.title} not updated."
        }
    }

    private fun okList(): String {
        val names = items.filter { it.ok }.joinToString(",") { if (recoverAny) "board" else it.node.logName }
        return names.ifEmpty { "none" }
    }

    private fun nodeCount(): String = "Node ${index + 1} of ${items.size}"

    private fun current(): Item = items[index]

    private fun log(line: String) {
        logs += line
    }

    private fun hex(v: Int): String = BtrxFirmwareOffer.hex4(v)

    companion object {
        const val STOP_TIMEOUT_MS = 10_000L
        const val ACK_TIMEOUT_MS = 10_000L
        const val BUSY_RETRY_MS = 3_000L
        const val BOOTLOADER_DELAY_MS = 2_000L
        const val BOOTLOADER_TIMEOUT_MS = 30_000L
        const val REJOIN_TIMEOUT_MS = 120_000L
        const val TRANSFER_STALL_MS = 45_000L
        const val MAX_TOKEN = 3
        const val MAX_BUSY = 3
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

    fun refused(node: BtrxFirmwareOffer.Node) = "The ${node.title} refused the update request."
    fun busy(node: BtrxFirmwareOffer.Node) = "The ${node.title} is busy (scanning, pairing or calibration)."
    fun rejectedToken(node: BtrxFirmwareOffer.Node) = "The ${node.title} rejected the update token."
    fun noAnswer(node: BtrxFirmwareOffer.Node) = "No answer from the ${node.title}."
    fun notFound(node: BtrxFirmwareOffer.Node) = "Could not find the ${node.title} in update mode."
    fun noReport(node: BtrxFirmwareOffer.Node) = "The ${node.title} did not report back after the update."
    fun reports(node: BtrxFirmwareOffer.Node, build: Int) =
        "The ${node.title} reports ${BtrxFirmwareOffer.hex4(build)} after the update."
    fun stalled(node: BtrxFirmwareOffer.Node) = "The ${node.title} update stopped making progress."
    fun powerCycle(node: BtrxFirmwareOffer.Node) =
        "${node.title} may be in update mode; power-cycle it if it does not come back. Use Finish update if it stays in update mode."
    const val RECOVERY = "A board is in update mode (AdaDFU)."
    const val FINISH = "Finish update"
    fun updated(bundled: Int) = "Pod firmware updated to ${BtrxFirmwareOffer.hex4(bundled)}."
    fun updating(node: BtrxFirmwareOffer.Node, percent: Int) = "Updating ${node.title}: $percent%"
    fun nodeOf(k: Int, n: Int) = "Node $k of $n"
}
