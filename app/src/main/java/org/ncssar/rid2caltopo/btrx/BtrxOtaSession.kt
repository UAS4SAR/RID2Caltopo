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
) {
    private val app = context.applicationContext
    private var machine: BtrxOtaUpdate? = null
    private var logged = 0
    private var ticks: ScheduledFuture<*>? = null
    private var zipFile: File? = null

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

    private val transport = object : BtrxOtaUpdate.Transport {
        override fun setListenIgnore() = forceListenIgnore()
        override fun sendStarboardStop(): Boolean = model.sendOtaStarboardStop()
        override fun sendDeskStop() { model.sendOtaDeskStop() }
        override fun sendDfu(target: Int, op: Int, token: Long) { model.sendOtaDfu(target, op, token) }
    }

    fun running(): Boolean = machine?.finished == false && machine?.phase != BtrxOtaUpdate.Phase.IDLE

    fun start(nodes: List<BtrxOtaUpdate.Target>, bundled: Int) {
        stopTicks()
        val next = BtrxOtaUpdate(transport, dfu)
        machine = next
        logged = 0
        val snap = model.snapshot()
        next.start(
            System.currentTimeMillis(),
            nodes,
            bundled,
            BtrxOtaUpdate.ZipSha { zipMatches() },
            listenWasIgnore(),
            snap.starboardScanning,
            portScanning = null,
            snap.deskScanning,
        )
        publish(next)
        if (!next.finished) ensureTicks()
    }

    fun cancel() {
        val current = machine ?: return
        current.cancel(System.currentTimeMillis())
        publish(current)
        stopTicks()
    }

    fun close() {
        deleteZip()
    }

    fun onFrame(frame: BtrxProtocol.Frame, meta: BtrxClient.RadioMeta) {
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
        if (current.finished) stopTicks() else ensureTicks()
    }

    private fun dispatch(block: (BtrxOtaUpdate) -> Unit) {
        val current = machine ?: return
        if (current.finished) return
        block(current)
        publish(current)
        if (current.finished) stopTicks()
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
            current.tick(System.currentTimeMillis())
            publish(current)
            if (current.finished) stopTicks()
        }, 200, 200, TimeUnit.MILLISECONDS)
    }

    private fun stopTicks() {
        ticks?.cancel(false)
        ticks = null
    }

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

    private fun deleteZip() {
        zipFile?.delete()
        zipFile = null
        dfu.zipPath = null
    }
}
