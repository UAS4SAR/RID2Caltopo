package org.ncssar.rid2caltopo.btrx

import android.content.Context
import java.io.File
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkPhase

enum class BtrxOtaSheet { NONE, CONFIRM, RUN }

data class BtrxOtaRun(
    val phase: BtrxOtaUpdate.Phase = BtrxOtaUpdate.Phase.IDLE,
    val step: String = "",
    val progressLine: String? = null,
    val overall: String? = null,
    val message: String? = null,
    val detail: String? = null,
    val results: List<String> = emptyList(),
    val finished: Boolean = false,
)

/**
 * Host for [BtrxOtaUpdate]: bundled zip check, STOP / DFU_REQ on the existing send path,
 * bootloader scan and legacy DFU. All of that runs on [worker], never the UI thread.
 */
internal class BtrxOtaSession(
    context: Context,
    private val model: BtrxDeskPodModel,
    private val worker: ScheduledExecutorService,
    private val listenWasIgnore: () -> Boolean,
    private val forceListenIgnore: () -> Unit,
    private val log: (String) -> Unit,
    private val onRun: (BtrxOtaRun) -> Unit,
    private val holdDesk: () -> Unit = {},
    private val releaseDesk: () -> Unit = {},
    private val closeDesk: () -> Unit = {},
    private val onRecoveryVisible: (Boolean) -> Unit = {},
    private val linkReady: () -> Boolean = { true },
    private val airborneNow: () -> Boolean = { false },
) {
    private val app = context.applicationContext
    private var machine: BtrxOtaUpdate? = null
    private var logged = 0
    private var ticks: ScheduledFuture<*>? = null
    private var zipFile: File? = null
    private var savedNode: BtrxFirmwareOffer.Node? = null
    private var savedAddress: String? = null
    private var savedFrom = 0
    private var recoveryLogged = false
    private var recoveryVisible = false
    private var watching = false
    private var idleLimit: ScheduledFuture<*>? = null
    /** Build 488: bundled build of the last run, for the back-in-normal-mode check. */
    private var lastBundled: Int? = null

    init {
        worker.execute {
            runCatching { File(app.cacheDir, "btrx-ota").listFiles()?.forEach { it.delete() } }
        }
    }

    private val dfu = BtrxOtaDfu(
        app,
        worker,
        onFound = { dispatch { update -> update.onBootloaderFound(System.currentTimeMillis()) } },
        onProgress = { pct -> dispatch { update -> update.onDfuProgress(System.currentTimeMillis(), pct) } },
        onDone = { dispatch { update -> update.onDfuDone(System.currentTimeMillis()) } },
        onError = { text -> dispatch { update -> update.onDfuError(System.currentTimeMillis(), text) } },
    )

    init {
        dfu.onLibraryLog = { message -> log("BBOTA dfu: $message") }
        dfu.onAdvertised = { address ->
            dispatch { update -> update.onBootloaderAdvertised(System.currentTimeMillis(), address) }
        }
    }

    private val transport = object : BtrxOtaUpdate.Transport {
        override fun setListenIgnore() = forceListenIgnore()
        override fun sendStarboardStop(): Boolean = model.sendOtaStarboardStop()
        override fun sendStarboardStart(): Boolean = model.sendOtaStarboardStart()
        override fun sendDeskStop() { model.sendOtaDeskStop() }
        override fun sendDfu(target: Int, op: Int, token: Long) { model.sendOtaDfu(target, op, token) }
        override fun holdDeskLink() = holdDesk()
        override fun releaseDeskLink() = releaseDesk()
        override fun closeDeskGatt() = closeDesk()
    }

    fun running(): Boolean = machine?.finished == false && machine?.phase != BtrxOtaUpdate.Phase.IDLE

    fun start(nodes: List<BtrxOtaUpdate.Target>, bundled: Int) {
        lastBundled = bundled
        stopTicks()
        val seen = dfu.idleSeen
        stopIdleWatch()
        val next = BtrxOtaUpdate(transport, dfu)
        machine = next
        logged = 0
        val snap = model.snapshot()
        val recoverNode = savedNode?.takeIf { node ->
            val addr = savedAddress
            addr != null && seen != null && seen.equals(addr, ignoreCase = true) && nodes.any { it.node == node }
        }
        if (recoverNode == null) {
            savedNode = null
            savedAddress = null
            savedFrom = 0
        }
        val already = if (recoverNode != null && savedAddress != null) mapOf(recoverNode to savedAddress!!) else emptyMap()
        next.start(
            System.currentTimeMillis(),
            nodes,
            bundled,
            BtrxOtaUpdate.ZipSha { zipMatches() },
            listenWasIgnore(),
            snap.starboardScanning,
            portScanning = null,
            snap.deskScanning,
            alreadyAdvertising = already,
            knownBuilds = knownBuilds(snap),
        )
        publish(next)
        if (!next.finished) ensureTicks() else afterFinished(next)
    }

    /** Bundled zip to the AdaDFU already found. Skips STOP, arm and go. */
    fun startRecovery(bundled: Int) {
        lastBundled = bundled
        val address = dfu.idleSeen ?: savedAddress ?: return
        stopTicks()
        stopIdleWatch()
        val next = BtrxOtaUpdate(transport, dfu)
        machine = next
        logged = 0
        val snap = model.snapshot()
        next.startRecovery(
            System.currentTimeMillis(),
            savedNode,
            savedFrom,
            address,
            bundled,
            BtrxOtaUpdate.ZipSha { zipMatches() },
            listenWasIgnore(),
            knownBuilds = knownBuilds(snap),
        )
        publish(next)
        if (!next.finished) ensureTicks() else afterFinished(next)
    }

    fun cancel() {
        val current = machine ?: return
        current.cancel(System.currentTimeMillis())
        publish(current)
        stopTicks()
        afterFinished(current)
    }

    fun close() {
        deleteZip()
    }

    /** Bluetooth link turned off. The recovery scan is not a background task of its own. */
    fun btrxStopped() {
        stopIdleWatch()
    }

    fun onFrame(frame: BtrxProtocol.Frame, meta: BtrxClient.RadioMeta) {
        if (watching) noteNormalMode(frame, meta)
        val current = machine ?: return
        if (current.finished) return
        val now = System.currentTimeMillis()
        when (frame.type) {
            BtrxProtocol.DFU_ACK -> current.onAckBytes(now, frame.payload)
            BtrxProtocol.CTRL_ACK -> {
                val ack = runCatching { BtrxProtocol.parseCtrlAck(frame.payload) }.getOrNull() ?: return
                if (ack.ackedType == BtrxProtocol.STOP) current.onStopAck(now)
            }
            BtrxProtocol.HEALTH -> {
                val health = runCatching { BtrxProtocol.parseHealth(frame.payload) }.getOrNull() ?: return
                val snap = model.snapshot()
                val local = snap.localNode
                if (local != null && meta.fromNode == local) {
                    val ready = snap.link.phase == LinkPhase.READY && !snap.bluetoothPausedForUsb
                    current.onDeskHealth(now, health.scanning, health.buildHash, ready)
                } else if (snap.pairedPod?.node == meta.fromNode) {
                    current.onStarboardHealth(now, health.scanning, health.buildHash, health.portBuild)
                }
            }
        }
        publish(current)
        if (current.finished) {
            stopTicks()
            afterFinished(current)
        } else ensureTicks()
    }

    private fun dispatch(block: (BtrxOtaUpdate) -> Unit) {
        val current = machine ?: return
        if (current.finished) return
        block(current)
        publish(current)
        if (current.finished) {
            stopTicks()
            afterFinished(current)
        }
    }

    private fun publish(current: BtrxOtaUpdate) {
        while (logged < current.logs.size) log(current.logs[logged++])
        onRun(BtrxOtaRun(
            phase = current.phase,
            step = current.step,
            progressLine = current.progressLine,
            overall = current.overall,
            message = current.message,
            detail = current.detail,
            results = current.results,
            finished = current.finished,
        ))
    }

    private fun ensureTicks() {
        if (ticks != null) return
        ticks = worker.scheduleAtFixedRate({
            val current = machine ?: return@scheduleAtFixedRate
            if (current.finished) {
                stopTicks()
                return@scheduleAtFixedRate
            }
            val now = System.currentTimeMillis()
            current.onAirborne(now, airborneNow())
            current.onDeskLink(now, linkReady())
            current.tick(now)
            publish(current)
            if (current.finished) {
                stopTicks()
                afterFinished(current)
            }
        }, 200, 200, TimeUnit.MILLISECONDS)
    }

    private fun stopTicks() {
        ticks?.cancel(false)
        ticks = null
    }

    private fun knownBuilds(snap: BtrxDeskPodModel.Snapshot) = mapOf(
        BtrxFirmwareOffer.Node.PORT to snap.portBuild,
        BtrxFirmwareOffer.Node.STARBOARD to snap.droneBuild,
        BtrxFirmwareOffer.Node.DESK to snap.deskBuild,
    )

    private fun zipMatches(): Boolean {
        val manifestText = runCatching {
            app.assets.open("btrx-firmware/manifest.json").bufferedReader().use { it.readText() }
        }.getOrNull() ?: return false
        val manifest = BtrxFirmwareOffer.manifest(manifestText) ?: return false
        val bytes = runCatching {
            app.assets.open("btrx-firmware/${manifest.file}").use { it.readBytes() }
        }.getOrNull() ?: return false
        if (!BtrxFirmwareOffer.checksumMatches(bytes, manifest.sha256, manifest.size)) return false
        val dir = File(app.cacheDir, "btrx-ota")
        if (!dir.isDirectory && !dir.mkdirs()) return false
        val out = File(dir, manifest.file)
        runCatching { out.writeBytes(bytes) }.getOrElse { return false }
        zipFile = out
        dfu.zipPath = out.absolutePath
        return true
    }

    private fun afterFinished(current: BtrxOtaUpdate) {
        if (current.phase == BtrxOtaUpdate.Phase.DONE) {
            savedNode = null
            savedAddress = null
            savedFrom = 0
            stopIdleWatch()
            return
        }
        val left = current.leftInBootloader()
        if (left == null) {
            stopIdleWatch()
            return
        }
        savedNode = left.first
        savedAddress = left.second
        savedFrom = left.third
        startIdleWatch()
    }

    /** Scan only after cancel or failure once RESTARTING was seen. Stops itself after 10 minutes. */
    private fun startIdleWatch() {
        stopIdleWatch()
        watching = true
        dfu.watchIdle(savedAddress) { address -> noteRecovery(address) }
        idleLimit = worker.schedule({ stopIdleWatch() }, IDLE_WATCH_LIMIT_MS, TimeUnit.MILLISECONDS)
    }

    private fun stopIdleWatch() {
        idleLimit?.cancel(false)
        idleLimit = null
        watching = false
        recoveryLogged = false
        dfu.stopIdleWatch()
        hideRecovery()
    }

    /** Build 488: the watched node is back in normal mode, so the recovery notice and watch end before the 10-minute limit. */
    private fun noteNormalMode(frame: BtrxProtocol.Frame, meta: BtrxClient.RadioMeta) {
        if (!watching || running() || frame.type != BtrxProtocol.HEALTH) return
        val health = runCatching { BtrxProtocol.parseHealth(frame.payload) }.getOrNull() ?: return
        val snap = model.snapshot()
        val local = snap.localNode
        val fromDesk = local != null && meta.fromNode == local
        val ready = snap.link.phase == LinkPhase.READY && !snap.bluetoothPausedForUsb
        val deskPodHealth = fromDesk && health.role == BtrxProtocol.ROLE_DESK_POD &&
            health.flags and BtrxProtocol.FLAG_PAIRING_HELD == 0
        val deskBuild = if (fromDesk) health.buildHash else snap.deskBuild
        if (!BtrxOtaRecovery.backInNormalMode(savedNode, ready, deskPodHealth, deskBuild, snap.portBuild, snap.droneBuild, lastBundled)) return
        stopIdleWatch()
        savedNode = null
        savedAddress = null
        savedFrom = 0
        log("BBOTA recovery cleared: node back in normal mode")
    }

    private fun noteRecovery(address: String) {
        if (!watching || running()) return
        if (address.isEmpty()) return
        if (!recoveryLogged) {
            recoveryLogged = true
            log("BBOTA recovery found")
        }
        if (!recoveryVisible) {
            recoveryVisible = true
            onRecoveryVisible(true)
        }
    }

    private fun hideRecovery() {
        if (!recoveryVisible) return
        recoveryVisible = false
        onRecoveryVisible(false)
    }

    private fun deleteZip() {
        zipFile?.delete()
        zipFile = null
        dfu.zipPath = null
    }

    private companion object {
        const val IDLE_WATCH_LIMIT_MS = 10 * 60 * 1000L
    }
}
