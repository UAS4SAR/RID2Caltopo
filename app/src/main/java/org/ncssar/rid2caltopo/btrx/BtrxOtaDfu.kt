package org.ncssar.rid2caltopo.btrx

import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import java.io.File
import java.util.concurrent.Executor
import no.nordicsemi.android.dfu.DfuBaseService
import no.nordicsemi.android.dfu.DfuLogListener
import no.nordicsemi.android.dfu.DfuProgressListenerAdapter
import no.nordicsemi.android.dfu.DfuServiceController
import no.nordicsemi.android.dfu.DfuServiceInitiator
import no.nordicsemi.android.dfu.DfuServiceListenerHelper
import org.ncssar.rid2caltopo.app.R2CActivity

/**
 * Android bootloader scan and legacy Nordic DFU. Runs off the UI thread.
 * The state machine only sees [BtrxOtaUpdate.Dfu].
 */
internal class BtrxOtaDfu(
    context: Context,
    private val worker: Executor,
    private val onFound: () -> Unit,
    private val onProgress: (Int) -> Unit,
    private val onDone: () -> Unit,
    private val onError: (String) -> Unit,
) : BtrxOtaUpdate.Dfu {
    private val app = context.applicationContext
    @Volatile var zipPath: String? = null
    /** Bootloader address last seen by the idle scan. Cleared when that scan stops. */
    @Volatile var idleSeen: String? = null
    var onLibraryLog: (String) -> Unit = {}
    var onAdvertised: (String) -> Unit = {}
    @Volatile private var generation = 0
    @Volatile private var idleGen = 0
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var callback: ScanCallback? = null
    private var idleCallback: ScanCallback? = null
    private var listening = false
    private var controller: DfuServiceController? = null

    /**
     * Short recovery scan after a board may have been left in the bootloader.
     * [address] empty or null accepts any AdaDFU name; otherwise only that bootloader address.
     * Low power: this scan can sit for minutes, and it is not the in-update search.
     */
    fun watchIdle(address: String?, onSeen: (String) -> Unit) {
        val want = address?.takeIf { BluetoothAdapter.checkBluetoothAddress(it) }?.uppercase()
        val gen = ++idleGen
        post {
            if (gen != idleGen) return@post
            stopIdleLocked()
            val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            val scanner = adapter?.bluetoothLeScanner
            if (adapter == null || !adapter.isEnabled || scanner == null) return@post
            val cb = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val found = result.device.address?.uppercase() ?: return
                    val name = result.scanRecord?.deviceName ?: result.device.name
                    // Build 488: a saved address alone also matches the Desk Pod in normal desk mode.
                    val match = BtrxOtaRecovery.advertisementIsBootloader(want, found, name)
                    if (!match) return
                    worker.execute {
                        if (gen != idleGen) return@execute
                        idleSeen = found
                        onSeen(found)
                    }
                }
            }
            idleCallback = cb
            val filters = if (want != null) listOf(ScanFilter.Builder().setDeviceAddress(want).build()) else null
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
            try {
                scanner.startScan(filters, settings, cb)
            } catch (_: SecurityException) {
                idleCallback = null
            }
        }
    }

    fun stopIdleWatch() {
        idleGen++
        idleSeen = null
        post { stopIdleLocked() }
    }

    override fun watch(address: String) {
        watchIdle(address) { found -> onAdvertised(found) }
    }

    override fun stopWatch() {
        idleGen++
        post { stopIdleLocked() }
    }

    override fun find(address: String) {
        val gen = ++generation
        post {
            if (gen != generation) return@post
            stopScan()
            val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            val scanner = adapter?.bluetoothLeScanner
            if (adapter == null || !adapter.isEnabled || scanner == null || !BluetoothAdapter.checkBluetoothAddress(address)) {
                return@post
            }
            val want = address.uppercase()
            val cb = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    if (gen != generation) return
                    if (!result.device.address.equals(want, ignoreCase = true)) return
                    stopScan()
                    worker.execute {
                        if (gen == generation) onFound()
                    }
                }
            }
            callback = cb
            val filter = ScanFilter.Builder().setDeviceAddress(want).build()
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            try {
                scanner.startScan(listOf(filter), settings, cb)
            } catch (_: SecurityException) {
                callback = null
            }
        }
    }

    override fun startTransfer(address: String) {
        val gen = generation
        val path = zipPath
        post {
            if (gen != generation) return@post
            stopScan()
            if (path == null || !File(path).isFile) {
                worker.execute { if (gen == generation) onError("Could not read the bundled firmware.") }
                return@post
            }
            if (!listening) {
                DfuServiceListenerHelper.registerProgressListener(app, progress)
                DfuServiceListenerHelper.registerLogListener(app, libraryLog)
                listening = true
            }
            DfuServiceInitiator.createDfuNotificationChannel(app)
            val starter = DfuServiceInitiator(address)
                .setDeviceName("AdaDFU")
                .setForceDfu(true)
                .setKeepBond(false)
                .setForeground(true)
                .setDisableNotification(false)
                .setPacketsReceiptNotificationsEnabled(true)
                // PRN 8 (<= 10): the Adafruit UF2 bootloader's legacy DFU rejects faster bursts with Status 6 OPERATION FAILED.
                .setPacketsReceiptNotificationsValue(8)
                .setUnsafeExperimentalButtonlessServiceInSecureDfuEnabled(false)
                .setZip(Uri.fromFile(File(path)), path)
            try {
                controller = starter.start(app, BtrxDfuService::class.java)
            } catch (e: Exception) {
                worker.execute { if (gen == generation) onError(e.message ?: "Could not start the update.") }
            }
        }
    }

    override fun abort() {
        generation++
        post {
            stopScan()
            controller?.abort()
            controller = null
            if (listening) {
                DfuServiceListenerHelper.unregisterProgressListener(app, progress)
                DfuServiceListenerHelper.unregisterLogListener(app, libraryLog)
                listening = false
            }
        }
    }

    private val libraryLog = DfuLogListener { _, _, message ->
        val gen = generation
        if (message.isNullOrBlank()) return@DfuLogListener
        worker.execute { if (gen == generation) onLibraryLog(message) }
    }

    private val progress = object : DfuProgressListenerAdapter() {
        override fun onProgressChanged(deviceAddress: String, percent: Int, speed: Float, avgSpeed: Float, currentPart: Int, partsTotal: Int) {
            val gen = generation
            worker.execute { if (gen == generation) onProgress(percent) }
        }

        override fun onDfuCompleted(deviceAddress: String) {
            val gen = generation
            worker.execute { if (gen == generation) onDone() }
        }

        override fun onDfuAborted(deviceAddress: String) {
            // Cancel already moved the state machine.
        }

        override fun onError(deviceAddress: String, error: Int, errorType: Int, message: String?) {
            val gen = generation
            val text = message?.takeIf { it.isNotBlank() } ?: "Update failed ($error)."
            worker.execute { if (gen == generation) onError(text) }
        }
    }

    private fun stopScan() {
        stopOne(callback)
        callback = null
        stopIdleLocked()
    }

    private fun stopIdleLocked() {
        stopOne(idleCallback)
        idleCallback = null
    }

    private fun stopOne(cb: ScanCallback?) {
        if (cb == null) return
        val scanner = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter?.bluetoothLeScanner
        try {
            scanner?.stopScan(cb)
        } catch (_: SecurityException) {
        }
    }

    private fun post(block: () -> Unit) {
        val h = handler ?: Handler(thread().looper).also { handler = it }
        h.post(block)
    }

    private fun thread(): HandlerThread {
        val existing = thread
        if (existing != null) return existing
        val created = HandlerThread("btrx-ota")
        created.start()
        thread = created
        return created
    }
}

/** Legacy DFU service for the bundled btrx zip. Declared in the manifest. */
class BtrxDfuService : DfuBaseService() {
    override fun getNotificationTarget(): Class<out Activity> = R2CActivity::class.java
}
