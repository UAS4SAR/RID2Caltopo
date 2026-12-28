package org.ncssar.rid2caltopo.btrx

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkKind
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkPhase
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkStatus
import org.ncssar.rid2caltopo.data.CaltopoClient
import org.ncssar.rid2caltopo.data.CaltopoMap
import org.ncssar.rid2caltopo.data.TrackerPeerCoordinator

/**
 * Owns the Desk Pod link and the [BtrxDeskPodModel] behind the Desk Pod screen.
 *
 * - Bluetooth ([BtrxBleLink]) is the primary link. It runs only after the operator
 *   turns it on in the Desk Pod screen. It scans until the operator chooses a Desk Pod
 *   ([BtrxDeskPodChoice]); it never connects on its own. That choice lasts for this
 *   process, including while the in-app Bluetooth switch is off, and is what a dropout
 *   reconnects to. The remembered address is only the last-used marker.
 * - USB ([BtrxUsbLink]) is an opt-in debug link ("Use USB link (debug)", off by
 *   default). The Desk Pod has no battery, so a tablet's USB-C port is often just its
 *   power: with the switch off a plugged-in Desk Pod is never opened, the USB attach
 *   activity is disabled, and Bluetooth stays the link. With it on, plugging a Desk
 *   Pod in stops Bluetooth first and opens USB ([BtrxLinkArbiter]); the screen says
 *   "Desk Pod is attached by USB; Bluetooth paused". Closing USB sends
 *   ToRadio{disconnect} so the firmware re-enables Bluetooth, which resumes after a
 *   few seconds. R2C never holds both links.
 *
 * All link work runs on [worker] or the links' own threads; UI calls only post to it.
 */
object BtrxManager {
    private const val TAG = "Btrx"
    const val VENDOR_ID = 0x239A
    const val PRODUCT_ID = 0x8029
    private const val ACTION_USB_PERMISSION = "org.ncssar.rid2caltopo.btrx.USB_PERMISSION"
    private const val PREFS = "btrx_desk_pod"
    private const val KEY_BLE_ENABLED = "ble_enabled"
    private const val KEY_ADDRESS = "ble_address"
    private const val KEY_NAME = "ble_name"
    /** address -> Meshtastic node number, 8 lowercase hex digits. Written at READY. */
    private const val KEY_DESK_NODES = "desk_nodes"
    /** address -> last-connected epoch ms. "Never paired" is a missing entry. */
    private const val KEY_DESK_SEEN = "desk_last_connected"
    private const val KEY_PAIRED = "paired_pod"
    /** src ids the paired Drone Pod saved on its ignore list (build 0x0106), hex, comma separated. */
    private const val KEY_SAVED_IGNORES = "paired_pod_saved_ignores"
    private const val KEY_USB_DEBUG = "usb_debug"
    /** Old "Show steering overlay on the stream" choice; removed at launch (Nov 23). */
    private const val KEY_OVERLAY_SHOWN = "steer_overlay_shown"
    /** "Talking": a Desk Pod frame within this long (STEER arrives about once a second). */
    private const val KEY_BEARING_FADE_S = "bearing_fade_total_s"
    private const val KEY_BEARING_FADE_P = "bearing_fade_shape_p"
    private const val KEY_BEARING_LINK_CONFIRM_S = "bearing_link_confirm_s"
    private const val KEY_BEARING_LAG_TRACE = "bearing_lag_trace"
    private const val KEY_BEARING_MAX_PM = "bearing_max_plus_minus_m"
    private const val KEY_BEARING_MIN_REPORTS = "bearing_min_reports"
    private const val KEY_SEARCHER_FILTER = "searcher_filtering"
    /** Time the Desk Pod takes to advertise again after a clean USB close. */
    private const val BLE_RESUME_AFTER_USB_MS = 3_000L

    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "btrx-usb").apply { isDaemon = true } }
    private lateinit var appContext: Context
    @Volatile private var installed = false
    @Volatile private var usbHost = false
    @Volatile private var link: BtrxUsbLink? = null
    @Volatile private var ble: BtrxBleLink? = null
    /** Boards that answered with a role other than Desk Pod, ignored until unplugged. */
    private val rejected = mutableSetOf<String>()
    private val requested = mutableSetOf<String>()
    private val arbiter = BtrxLinkArbiter()
    private var bleStatus = LinkStatus(LinkKind.BLUETOOTH, LinkPhase.OFF)
    /** Worker: Desk Pod node of the last completed configuration in this process (kept across link drops). */
    private var lastConfiguredDeskNode: Long? = null

    val logger = object : BtrxClient.Logger {
        override fun info(message: String) = CaltopoClient.CTInfo(TAG, message)
        override fun warn(message: String) = CaltopoClient.CTWarn(TAG, message)
        override fun debug(message: String) = CaltopoClient.CTDebug(TAG, message)
    }

    init {
        BtrxYawLog.sink = { logger.debug(it) }
    }

    val searcher = BtrxSearcherRuntime(
        post = { work -> worker.execute(work) },
        log = { logger.debug(it) },
    )
    val searcherState get() = searcher.state

    val model = BtrxDeskPodModel(
        logger,
        onPaired = { pod -> worker.execute { bearing.notePairedPod(pod.node, pod.podId); savePairedPod(pod) } },
        onSavedIgnores = { ids -> worker.execute { saveSavedIgnores(ids) } },
        onUnpaired = { worker.execute { bearing.notePairedPod(0L, 0L); clearPairedPodPrefs(); publish() } },
        onActiveScanChanged = { on -> worker.execute { prefs().edit().putBoolean(BtrxScan.PREF_KEY, on).apply() } },
    )

    private val _snapshot = MutableStateFlow(model.snapshot())
    /** Desk Pod screen state, refreshed about once a second while a link or Bluetooth is on. */
    val snapshot: StateFlow<BtrxDeskPodModel.Snapshot> = _snapshot.asStateFlow()

    private val _telemetryWindow = MutableStateFlow(BtrxTelemetryWindow.MAP)
    /**
     * Where BTRX telemetry is drawn (Ken, Nov 23): the map's bearing layer or the stream's
     * steering overlay, whichever window is primary ([BtrxTelemetryRoute]). Always shown while
     * BTRX is enabled; there is no on/off (the old "Show steering overlay on the stream" and
     * "Show bearing layer on map" switches are gone, and the saved overlay choice is dropped).
     */
    val telemetryWindow: StateFlow<BtrxTelemetryWindow> = _telemetryWindow.asStateFlow()

    /**
     * The live view reports its panes' on-screen areas (0 = not shown) on every layout change
     * and divider drag; telemetry moves to the larger one, with [BtrxTelemetryRoute.HYSTERESIS].
     */
    fun reportPaneAreas(mapArea: Double, streamArea: Double) {
        val before = _telemetryWindow.value
        val next = BtrxTelemetryRoute.primary(mapArea, streamArea, before)
        if (next == before) return
        _telemetryWindow.value = next
        logger.info("BTRX telemetry now on the ${BtrxTelemetryRoute.windowName(next).lowercase()} (primary view; map area ${"%.0f".format(java.util.Locale.US, mapArea)}, stream area ${"%.0f".format(java.util.Locale.US, streamArea)})")
    }
    private val _bluetoothEnabled = MutableStateFlow(false)
    val bluetoothEnabled: StateFlow<Boolean> = _bluetoothEnabled.asStateFlow()

    private val _usbDebugEnabled = MutableStateFlow(false)
    /** "Use USB link (debug)": off by default; a plugged-in Desk Pod is then power only. */
    val usbDebugEnabled: StateFlow<Boolean> = _usbDebugEnabled.asStateFlow()
    @Volatile private var powerOnlyLogged = false

    // ---- bearing map layer (Developer Tools; docs/btrx/BEARING-LAYER-spec.md) ----

    /** The BTRX bearing layer. On whenever BTRX is enabled (Nov 23); only the worker starts, ticks and stops it. */
    val bearing = BtrxBearingLayer(
        engine = BtrxBearingNative,
        monoUs = { android.os.SystemClock.elapsedRealtimeNanos() / 1000L },
        // Debug level: the session log drops INFO lines at the default level, so the
        // Nov 13 field test left no trace of the layer at all.
        log = { logger.debug(it) },
        traceLog = { logger.debug(it) },
    )

    init {
        bearing.sendSignalAck = { op: Int, pairs: List<BtrxRc37Wire.SignalPair> -> model.sendSignalAck(op, pairs) }
        bearing.onSrcSample = { sample, report, arrival -> model.onSrcSample(sample, report, arrival) }
        bearing.onFreshSrcId = { srcId -> model.notePinpointFresh(srcId, null) }
        bearing.onDevInfoResult = { entries -> model.onQueryDetailsSignal(entries) }
        model.onQueryDetailsNotice = { text ->
            _queryDetailsNotice.value = text
            android.os.Handler(android.os.Looper.getMainLooper()).post { CaltopoClient.ShowToast(text) }
        }
        bearing.onDeviceLink = { op, srcId -> model.carryDeviceLink(op, srcId) }
        bearing.onFingerprintLink = { newId, oldId -> searcher.noteFingerprint(newId, oldId) }
        bearing.onSrcRemapped = { srcId -> searcher.noteRemap(srcId); model.queueSessionRemove(srcId) }
        bearing.onGroundRssi = { srcId, rssi -> searcher.noteGroundRssi(srcId, rssi) }
        model.enginePicksTarget = true
        model.onOwnOp3 = { srcId -> bearing.noteOwnOp3(srcId) }
        bearing.djiOwnPath = {
            val pod = model.snapshot()
            when {
                pod.podLearnedOwnAircraft -> BtrxOwnIgnore.Path.POD_LEARNED
                pod.savedIgnoreSupported -> BtrxOwnIgnore.Path.SAVED_IGNORE
                else -> BtrxOwnIgnore.Path.LOCAL_MUTE
            }
        }
        model.onOwnSaved = { srcId ->
            worker.execute {
                val src = bearing.snapshot.value?.sources?.firstOrNull { it.srcId == srcId } ?: return@execute
                bearing.answerOwnSuggestion(src, own = true)
            }
        }
        bearing.onReportFed = { view, lines ->
            lines.forEach { logger.debug(it) }
            if (view != null) _pinpoint.value = view
            onPinpointReportForLists()
        }
        bearing.muteContext = {
            val user = model.podMuteHeld().kept
            val temp = model.pinpointTempSrcIds()
            BtrxRc476.MuteContext(user, temp, bearing.pinpoint.srcId)
        }
        bearing.onPublished = { snap ->
            bearing.takeContinuity()?.let { step ->
                _trackAlias.value = step.alias
                pickerOrder.retarget(step.alias)
                nearbyOrder.retarget(step.alias)
                for (c in step.fresh) {
                    if (!bearing.pinpoint.isOpen || c.oldSrc == 0 || bearing.pinpoint.srcId != c.oldSrc) continue
                    model.armPinpointTemp(c.newSrc)
                    bearing.pinpoint.open(c.newSrc).forEach { logger.debug(it) }
                    _pinpoint.value = bearing.pinpoint.view(System.currentTimeMillis())
                }
            }
            val decision = muteDecision(snap)
            decision.logs.forEach { logger.debug(it) }
            val follow = BtrxRc34.muteFollowKeys(snap.sources, snap.tUs, snap.focusKey)
            listen.observe(
                snap.sources, System.currentTimeMillis(), snap.tUs,
                decision.hideKeys, follow, snap.focusKey, seedIfFirst = true,
            ).forEach { logger.debug(it) }
            BtrxRc35.publishMapCue(listen.ui.value)
            refreshQuiet(snap, decision, rebase = false)
            publishMutes(snap, decision)
            bearing.setStatusNotices(emptyList())
            val nowMs = System.currentTimeMillis()
            searcher.noteSrcReport(nowMs)
            val scan = listen.ui.value.mode == BtrxRc35.ListenMode.SCAN
            val cont = emptyList<Pair<Int, Int>>()
            val rot = BtrxRc34.confirmedLinks(snap.sources, snap.tUs).map { it.newSrc to it.oldSrc }
            val result = searcher.onPublished(
                snap, nowMs, snap.tUs, bearing.airborne, scan, bearing.pinpoint.srcId,
                cont, rot, null, null, model.sessionIgnore.podSync,
            ) { id -> bearing.signalMapping(id) }
            model.applySearcherIntents(result.pendingAdds, result.pendingRemoves, nowMs) { id -> bearing.signalMapping(id) }
            val incident = BtrxIncidentScope.hasIncidentMap(CaltopoMap.GetMapId())
            val active = incident && searcher.btrxActive(bearing.isRunning, bearing.airborne, scan, nowMs)
            val tracker = TrackerPeerCoordinator.getInstance()
            tracker.noteBtrxActive(active)
            val relayOn = BtrxIncidentScope.relayEnabled(CaltopoMap.GetMapId(), active, tracker.onlinePeerBtrxCount())
            val digest = searcher.relay.maybeDigest(
                nowMs, snap.tUs, snap.sources,
                result.byKey.mapValues { it.value.tier },
                { s -> s.ignored || s.superseded || s.srcId == 0 },
                bearing.ownSrcIds().toList(),
                bearing.steeringDesignator,
                relayOn,
                false,
            )
            if (digest != null && incident) {
                tracker.sendBtrxLobDigest(searcher.relay.encode(digest, CaltopoMap.GetMapId(), tracker.coordinationGuid()))
            }
        }
    }
    private val _bearingOn = MutableStateFlow(false)
    /**
     * The bearing engine. Ken, Nov 23: on whenever BTRX is enabled (at launch with a link on, and
     * when a link is turned on), with no switch; the map draws it only while the map is the
     * primary window ([telemetryWindow]). Not persisted, so no install keeps it off.
     */
    val bearingOn: StateFlow<Boolean> = _bearingOn.asStateFlow()
    private val _bearingSettings = MutableStateFlow(BtrxBearingSettings())
    val bearingSettings: StateFlow<BtrxBearingSettings> = _bearingSettings.asStateFlow()
    private val _bearingDisplay = MutableStateFlow(BtrxBearingDisplay())
    /** Map thresholds and launch auto mute (Developer Tools > BTRX, Nov 20). */
    val bearingDisplay: StateFlow<BtrxBearingDisplay> = _bearingDisplay.asStateFlow()
    private val _bearingLagTrace = MutableStateFlow(false)
    val bearingLagTrace: StateFlow<Boolean> = _bearingLagTrace.asStateFlow()
    private var bearingTick: java.util.concurrent.ScheduledFuture<*>? = null
    /** RID track points of every drone; the layer keeps only the "Drone Pod is on this drone" stream. */
    private val bearingTrackListener = org.ncssar.rid2caltopo.data.CaltopoLiveTrack.LocalTrackListener { _, mappedId, lat, lng, _, timestampMsec ->
        bearing.onPosition(mappedId, lat, lng, timestampMsec)
    }

    /**
     * "Try again" after the bearing layer failed to start (its error shows in the Desk Pod
     * screen). Only turns it on: there is no way to turn BTRX telemetry off (Ken, Nov 23).
     */
    fun retryBearingLayer() = worker.execute { autoBearingOn("try again after: ${bearing.lastError ?: "no error"}") }

    /** Worker: BTRX enabled, so the bearing layer goes on (unless it already is). */
    private fun autoBearingOn(reason: String) {
        if (!BtrxBearingAutoOn.shouldTurnOn(btrxEnabled = true, bearingOn = _bearingOn.value)) return
        logger.info("bearing layer on: $reason")
        _bearingOn.value = true
        applyBearingOn(true)
    }

    private fun applyBearingOn(on: Boolean) {
        if (on) {
            updateBearingSteering()
            val linkUp = _snapshot.value.link.phase == LinkPhase.READY
            if (!bearing.start(_bearingSettings.value, _bearingLagTrace.value, linkUp)) {
                _bearingOn.value = false
                return
            }
            searcher.setFilteringEnabled(prefs().getBoolean(KEY_SEARCHER_FILTER, true))
            searcher.start()
            BtrxBearingFeed.sink = bearing
            org.ncssar.rid2caltopo.data.CaltopoLiveTrack.AddLocalTrackListener(bearingTrackListener)
            if (bearingTick == null) {
                bearingTick = worker.scheduleWithFixedDelay({
                    try {
                        updateBearingSteering()
                        bearing.tick { pingSeq, t1Ms -> model.sendTimePing(pingSeq, t1Ms) }
                    } catch (e: Exception) {
                        logger.warn("bearing: tick failed: ${e.message}")
                    }
                }, BtrxBearingLayer.TICK_MS, BtrxBearingLayer.TICK_MS, TimeUnit.MILLISECONDS)
            }
        } else {
            bearingTick?.cancel(false)
            bearingTick = null
            BtrxBearingFeed.sink = null
            org.ncssar.rid2caltopo.data.CaltopoLiveTrack.RemoveLocalTrackListener(bearingTrackListener)
            bearing.stop()
            searcher.stop()
            model.clearSessionIgnore()
        }
    }

    fun setSearcherFiltering(on: Boolean) = worker.execute {
        prefs().edit().putBoolean(KEY_SEARCHER_FILTER, on).apply()
        searcher.setFilteringEnabled(on)
        if (!on) model.clearSessionIgnore()
    }

    fun searcherFilteringEnabled(): Boolean = prefs().getBoolean(KEY_SEARCHER_FILTER, true)

    fun notePeerLob(jo: org.json.JSONObject) = worker.execute {
        searcher.relay.ingestPeer(jo, System.currentTimeMillis())
    }

    fun dropPeerLobs(zoneId: String) = worker.execute { searcher.relay.dropPeer(zoneId) }

    fun markSearcherSubject(src: BtrxBearingSource) = worker.execute {
        searcher.setOverride(src.srcId, src.logicalId, BtrxSearcherClassifier.Override.SUBJECT)
        model.queueSessionRemove(src.srcId)
    }

    fun markSearcherTeam(src: BtrxBearingSource) = worker.execute {
        searcher.setOverride(src.srcId, src.logicalId, BtrxSearcherClassifier.Override.TEAM)
        bearing.signalMapping(src.srcId)?.let { addr ->
            model.applySearcherIntents(listOf(src.srcId), emptyList(), System.currentTimeMillis()) { id ->
                if (id == src.srcId) addr else bearing.signalMapping(id)
            }
        }
        if (bearing.snapshot.value?.focusKey == src.key) bearing.clearFocus()
    }

    fun clearSearcherOverride(src: BtrxBearingSource) = worker.execute {
        searcher.setOverride(src.srcId, src.logicalId, BtrxSearcherClassifier.Override.NONE)
    }

    fun sweepLaunchIcp() = worker.execute {
        val snap = bearing.snapshot.value ?: return@execute
        val nowMs = System.currentTimeMillis()
        searcher.onPublished(
            snap, nowMs, snap.tUs, bearing.airborne, listen.ui.value.mode == BtrxRc35.ListenMode.SCAN,
            bearing.pinpoint.srcId, emptyList(), emptyList(), null, null, model.sessionIgnore.podSync,
        ) { id -> bearing.signalMapping(id) }
        searcher.classifier.sweepNow(
            BtrxSearcherClassifier.Input(nowMs, emptyList(), searcher.context.snapshot(nowMs)),
        )
    }

    /**
     * The bearing layer's pose stream: the "Drone Pod is on this drone" choice, else the
     * only live stream (the overlay's own rule, [BtrxSteeringTarget.effective]).
     */
    private fun updateBearingSteering() {
        val live = liveSteeringStreams()
        bearing.liveStreamCount = live.size
        val effective = BtrxSteeringTarget.effective(_steeringStream.value, live)
        if (bearing.steeringDesignator != effective) logger.debug("bearing: pose stream ${effective ?: "none"}")
        bearing.steeringDesignator = effective
    }

    // ---- map double tap opens the Desk Pod screen (Ken, Nov 13) ----

    /** Last live frame from the paired Drone Pod ([BtrxMapStatus.isDronePodReport]); 0 = none. */
    @Volatile private var lastDronePodReportMs = 0L
    private val _deskPodScreenRequests = MutableStateFlow(0)
    /** Increments when the map asks for the Desk Pod screen (double tap while it is talking). */
    val deskPodScreenRequests: StateFlow<Int> = _deskPodScreenRequests.asStateFlow()

    /**
     * The Desk Pod link is READY. (Until Nov 16 this also needed a Desk Pod frame within 10 s,
     * which flapped with no Drone Pod reporting: the Desk Pod's own HEALTH comes every 30 s.)
     */
    fun deskPodTalking(): Boolean = _snapshot.value.link.phase == LinkPhase.READY

    /** Map or stream double tap: opens the Desk Pod screen and returns true only while it is talking. */
    fun openDeskPodScreenFromMap(): Boolean {
        if (!deskPodTalking()) return false
        logger.debug("double tap: Desk Pod screen")
        _deskPodScreenRequests.value = _deskPodScreenRequests.value + 1
        return true
    }

    /** The BTRX status chip at the top of the map: opens the Desk Pod screen whatever the link state. */
    fun openDeskPodScreenFromStatus() {
        logger.debug("map status tap: Desk Pod screen")
        _deskPodScreenRequests.value = _deskPodScreenRequests.value + 1
    }

    // ---- BTRX status chip at the top of the map (Ken, Nov 16) ----

    private val _mapStatus = MutableStateFlow<BtrxMapStatus.Status?>(null)
    /** "BTRX: Active" / "BTRX: Inactive - <reason>"; null (no chip) unless paired and READY this session or a user connect is under two minutes old. */
    val mapStatus: StateFlow<BtrxMapStatus.Status?> = _mapStatus.asStateFlow()
    private val mapStatusLock = Any()
    private val chipSession = BtrxMapStatus.Session()
    private fun requestChipConnect() = chipSession.request(android.os.SystemClock.elapsedRealtime())
    private fun forgetChipSession() { chipSession.forget(); BtrxRadioCoordinator.forgetSession() }

    private fun updateMapStatus() {
        if (!installed) return
        val snap = _snapshot.value
        chipSession.observe(snap.link.phase == LinkPhase.READY && !snap.bluetoothPausedForUsb)
        val setUp = deskPodSetUp()
        val gate = stripGate(snap)
        val next = if (!gate.show) null else BtrxMapStatus.status(
            setUp, snap.link, setUp && bluetoothOff(), snap.bluetoothPausedForUsb,
            BtrxMapStatus.dronePodReporting(lastDronePodReportMs, android.os.SystemClock.elapsedRealtime()),
            deskPodSilent = snap.deskSilent,
            deskPodNotice = snap.deskRestartNotice,
            linkEnabled = _bluetoothEnabled.value || link != null,
            readyEarlier = chipSession.readyEarlier,
            requestedAtMs = chipSession.requestedAtMs,
            nowMs = android.os.SystemClock.elapsedRealtime(),
            deskPodPowerOk = snap.deskSilentPowerOk,
        )
        synchronized(mapStatusLock) {
            if (next == _mapStatus.value) return
            _mapStatus.value = next
        }
        logger.debug("map status: ${next?.text ?: "hidden"}")
    }

    private fun bluetoothOff(): Boolean = runCatching {
        (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter?.isEnabled == false
    }.getOrDefault(false)

    /** Fade, shape and rotation confirmation: applied at once (next tick) and saved. No layer restart. */
    fun setBearingSettings(settings: BtrxBearingSettings) {
        val s = settings.clamped()
        _bearingSettings.value = s
        worker.execute { commitBearingSettings(s, bearing, prefs()) }
    }

    /** Worker body of [setBearingSettings]: live fade and confirmation, then prefs. */
    internal fun commitBearingSettings(settings: BtrxBearingSettings, layer: BtrxBearingLayer, prefs: SharedPreferences) {
        val s = settings.clamped()
        layer.setFade(s)
        layer.setLinkConfirm(s)
        prefs.edit()
            .putFloat(KEY_BEARING_FADE_S, s.fadeTotalS)
            .putFloat(KEY_BEARING_FADE_P, s.fadeShapeP)
            .putFloat(KEY_BEARING_LINK_CONFIRM_S, s.linkConfirmS)
            .apply()
    }

    /** Saved fade and confirmation. A missing [KEY_BEARING_LINK_CONFIRM_S] is 20 s; garbage is [BtrxBearingSettings.clamped]. */
    internal fun bearingSettingsFrom(prefs: SharedPreferences): BtrxBearingSettings = BtrxBearingSettings(
        prefs.getFloat(KEY_BEARING_FADE_S, BtrxBearingSettings.DEFAULT_TOTAL_S),
        prefs.getFloat(KEY_BEARING_FADE_P, BtrxBearingSettings.DEFAULT_SHAPE_P),
        prefs.getFloat(KEY_BEARING_LINK_CONFIRM_S, BtrxBearingSettings.DEFAULT_LINK_CONFIRM_S),
    ).clamped()

    /** Display thresholds: applied at once and saved. */
    fun setBearingDisplay(display: BtrxBearingDisplay) {
        val d = display.clamped()
        _bearingDisplay.value = d
        worker.execute {
            prefs().edit().putInt(KEY_BEARING_MAX_PM, d.maxPlusMinusM).putInt(KEY_BEARING_MIN_REPORTS, d.minReports).apply()
        }
    }

    /** Lag trace (BBv1/BBLAG/BBRND lines in the session log); restarts a running layer. */
    fun setBearingLagTrace(on: Boolean) {
        _bearingLagTrace.value = on
        worker.execute {
            prefs().edit().putBoolean(KEY_BEARING_LAG_TRACE, on).apply()
            if (bearing.isRunning) { applyBearingOn(false); applyBearingOn(true) }
        }
    }

    private val modelListener = object : BtrxClient.Listener {
        override fun onConfigured(localNode: Long) {
            model.onConfigured(localNode)
            worker.execute {
                // Dec 22 2026: a reconnect to the same Desk Pod keeps the displayed BTRX state.
                val clearDisplay = BtrxDisplaySession.reconnectClearsDisplay(lastConfiguredDeskNode, localNode)
                lastConfiguredDeskNode = localNode
                if (clearDisplay) {
                    model.endPinpointTemp(BtrxPodMuteSync.REASON_RESET)
                }
                bearing.onConnected(clearDisplay)
                if (clearDisplay) {
                    _pinpoint.value = null
                    _pinpointOthersMuted.value = false
                }
            }
        }
        override fun onConnectBacklogDrained() {
            model.onConnectBacklogDrained()
            worker.execute { bearing.finishBacklog() }
        }
        override fun onLocalRoleReport(report: BtrxProtocol.RoleReport) {
            model.onLocalRoleReport(report)
            // Build 483: the connected node answered ROLE_REPORT role desk-pod: it is a BTRX Desk Pod.
            if (BtrxDeskPodIdentity.confirmedByFrame(
                    ready = model.snapshot().link.phase == LinkPhase.READY, fromConnectedNode = true, role = report.role,
                    faultedDronePod = BtrxProtocol.isFaultedDronePodAppearingAsDesk(report),
                )
            ) BtrxRadioCoordinator.noteDeskPodDetected()
        }
        override fun onPacketDropped(encrypted: Boolean) = model.onPacketDropped(encrypted)
        override fun onDeskDeviceMetrics(metrics: MeshtasticSerial.DeviceMetrics, source: String) = model.onDeskDeviceMetrics(metrics, source)
        override fun onFrame(frame: BtrxProtocol.Frame, meta: BtrxClient.RadioMeta) {
            val origin = model.bearingOrigin(frame, meta)
            if (BtrxMapStatus.isDronePodReport(frame.type, meta.backlog, origin == BtrxDeskPodModel.BEARING_FROM_POD)) {
                lastDronePodReportMs = android.os.SystemClock.elapsedRealtime()
            }
            model.onFrame(frame, meta)
            noteDeskPodConfirmed(frame, meta)
            if (!meta.backlog && (frame.type == BtrxProtocol.DFU_ACK || frame.type == BtrxProtocol.CTRL_ACK ||
                    frame.type == BtrxProtocol.HEALTH)) {
                worker.execute { otaSession?.onFrame(frame, meta) }
            }
            // The overlay follows each SRC_REPORT (about every second), not only the 1 s tick.
            if ((frame.type == BtrxProtocol.SRC_REPORT || frame.type == BtrxProtocol.IMU_CAL_ACK) && !meta.backlog) {
                worker.execute { publish() }
            }
            if (bearing.isRunning && (frame.type == BtrxProtocol.SRC_REPORT || frame.type == BtrxProtocol.NEW_SIGNAL ||
                    frame.type == BtrxProtocol.TIME_PONG || frame.type == BtrxProtocol.HEALTH)) {
                if (origin != BtrxDeskPodModel.BEARING_FROM_OTHER) worker.execute {
                    bearing.onFrame(frame, meta, origin == BtrxDeskPodModel.BEARING_FROM_POD, origin == BtrxDeskPodModel.BEARING_FROM_DESK)
                }
            }
        }
    }

    /**
     * Build 483: the connected node (Bluetooth or the USB debug link) sent a BTRX HEALTH with role desk-pod.
     * Only then does an unidentified scan result or a USB attach count as "Desk Pod seen".
     */
    private fun noteDeskPodConfirmed(frame: BtrxProtocol.Frame, meta: BtrxClient.RadioMeta) {
        if (frame.type != BtrxProtocol.HEALTH || BtrxRadioCoordinator.deskPodFoundThisSession()) return
        val snap = model.snapshot()
        val ready = snap.link.phase == LinkPhase.READY
        val local = snap.localNode
        val fromNode = local != null && meta.fromNode == local
        val health = runCatching { BtrxProtocol.parseHealth(frame.payload) }.getOrNull()
        // A role-3 HEALTH with pairing held is a faulted Drone Pod, not a Desk Pod.
        val faulted = health != null && health.role == BtrxProtocol.ROLE_DESK_POD && health.flags and BtrxProtocol.FLAG_PAIRING_HELD != 0
        if (BtrxDeskPodIdentity.confirmedByFrame(ready, fromNode, health?.role, faulted)) BtrxRadioCoordinator.noteDeskPodDetected()
    }

    fun isDeskPodCandidate(d: UsbDevice?): Boolean = d != null && d.vendorId == VENDOR_ID && d.productId == PRODUCT_ID

    /** Current USB link, if any. */
    fun currentLink(): BtrxUsbLink? = link

    @Synchronized
    fun install(context: Context) {
        if (installed) return
        appContext = context.applicationContext
        installed = true
        otaSession = BtrxOtaSession(
            appContext,
            model,
            worker,
            listenWasIgnore = { listen.ui.value.mode == BtrxRc35.ListenMode.IGNORE },
            forceListenIgnore = { setListenMode(BtrxRc35.ListenMode.IGNORE) },
            log = { logger.debug(it) },
            onRun = { _otaRun.value = it },
            holdDesk = { bleLink().holdForOta() },
            releaseDesk = { bleLink().releaseOtaHold() },
            closeDesk = { bleLink().closeForOta() },
            onRecoveryVisible = { _firmwareRecovery.value = it },
            linkReady = {
                val snap = model.snapshot()
                snap.link.phase == LinkPhase.READY && !snap.bluetoothPausedForUsb
            },
            airborneNow = { bearing.airborne },
        )
        usbHost = appContext.packageManager.hasSystemFeature("android.hardware.usb.host")
        if (usbHost) {
            val filter = IntentFilter().apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
                addAction(ACTION_USB_PERMISSION)
            }
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        worker.execute {
            runCatching {
                appContext.assets.open("btrx/sig_tables.txt").bufferedReader().use { BtrxSigTables.install(it.readText()) }
            }
            val p = prefs()
            // The saved pod is a hint. pairedPod stays null until this Desk Pod's table (or one confirmed HEALTH) adopts it.
            model.rememberPairedHint(loadPairedPod(), loadSavedIgnores())
            model.restoreActiveScan(BtrxScan.storedOrDefault(if (p.contains(BtrxScan.PREF_KEY)) p.getBoolean(BtrxScan.PREF_KEY, true) else null))
            model.setReadDeviceInfo(if (p.contains(BtrxScan.PREF_READ_DEVICE_INFO)) p.getBoolean(BtrxScan.PREF_READ_DEVICE_INFO, true) else true)
            model.setIncludePrivateAddresses(p.getBoolean(BtrxScan.PREF_INCLUDE_RPA, false))
            val enabled = p.getBoolean(KEY_BLE_ENABLED, false)
            _bluetoothEnabled.value = enabled
            val usbDebug = p.getBoolean(KEY_USB_DEBUG, false)
            _usbDebugEnabled.value = usbDebug
            // Ken, Nov 23: no way to hide BTRX telemetry any more; drop the old saved choice.
            if (p.contains(KEY_OVERLAY_SHOWN)) {
                logger.info("steering overlay: dropped the saved show/hide choice (${p.getBoolean(KEY_OVERLAY_SHOWN, true)}); telemetry follows the primary window")
                p.edit().remove(KEY_OVERLAY_SHOWN).apply()
            }
            _bearingSettings.value = bearingSettingsFrom(p)
            _bearingLagTrace.value = p.getBoolean(KEY_BEARING_LAG_TRACE, false)
            _bearingDisplay.value = BtrxBearingDisplay(
                p.getInt(KEY_BEARING_MAX_PM, BtrxBearingDisplay.DEFAULT_MAX_PLUS_MINUS_M),
                p.getInt(KEY_BEARING_MIN_REPORTS, BtrxBearingDisplay.DEFAULT_MIN_REPORTS),
            ).clamped()
            if (p.contains("bearing_launch_auto_mute")) p.edit().remove("bearing_launch_auto_mute").apply()
            // Build 466: session mutes start empty. Drop the two stale ignore prefs if a previous build wrote them.
            if (p.contains(BtrxRc33.STALE_KEY_RULES) || p.contains(BtrxRc33.STALE_KEY_ROWS)) {
                p.edit().remove(BtrxRc33.STALE_KEY_RULES).remove(BtrxRc33.STALE_KEY_ROWS).apply()
                logger.info("BTRX: deleted saved ignore prefs")
            }
            setAttachActivityEnabled(usbDebug)
            if (usbHost && usbDebug) scanAttached()
            applyArbiter(arbiter.update(bluetoothEnabled = enabled, usbDebugEnabled = usbDebug))
            if (enabled || usbDebug) autoBearingOn("BTRX enabled at launch")
            publish()
        }
        worker.scheduleWithFixedDelay({
            try {
                model.tick(); updateLinkStatus(); retainSteeringStream(); publish(); noteQuietReason(); refreshQuietTick()
            } catch (e: Exception) { logger.warn("Desk Pod tick failed: ${e.message}") }
        }, 1, 1, TimeUnit.SECONDS)
    }

    // ---- Desk Pod screen actions (post to the worker; never block the caller) ----

    fun setBluetoothEnabled(enabled: Boolean) = worker.execute {
        // RC-26: the switch stops or starts the radio only. Do not call model.resetDeskChoice()
        // or ble.clearApproved() here. Approval stays for this process, so turning the switch
        // back on reconnects to that Desk Pod with no prompt.
        prefs().edit().putBoolean(KEY_BLE_ENABLED, enabled).apply()
        _bluetoothEnabled.value = enabled
        if (enabled) requestChipConnect() else {
            forgetChipSession()
            otaSession?.btrxStopped()
        }
        logger.info("Desk Pod Bluetooth link turned ${if (enabled) "on" else "off"}")
        applyArbiter(arbiter.update(bluetoothEnabled = enabled))
        if (enabled) autoBearingOn("Desk Pod Bluetooth link turned on")
        publish()
    }

    /** The USB debug switch. Off closes an open USB link (Bluetooth then resumes). */
    fun setUsbDebugEnabled(enabled: Boolean) = worker.execute {
        prefs().edit().putBoolean(KEY_USB_DEBUG, enabled).apply()
        _usbDebugEnabled.value = enabled
        powerOnlyLogged = false
        logger.info("Desk Pod USB debug link turned ${if (enabled) "on" else "off"}")
        setAttachActivityEnabled(enabled)
        if (!enabled) {
            // Clear the USB link before Bluetooth starts, so the arbiter and status never see both.
            val closing = synchronized(this) { link.also { link = null } }
            if (closing != null) {
                closing.close("USB debug link turned off")
                model.detach(closing.client, "USB debug link turned off")
                lastUsbCloseMs = System.currentTimeMillis()
            }
        }
        applyArbiter(arbiter.update(usbDebugEnabled = enabled))
        if (enabled) autoBearingOn("Desk Pod USB debug link turned on")
        if (enabled && usbHost) scanAttached()
        publish()
    }

    /** Keeps Android from offering RID2Caltopo (and granting it the port) on every plug-in while USB debug is off. */
    private fun setAttachActivityEnabled(enabled: Boolean) {
        runCatching {
            appContext.packageManager.setComponentEnabledSetting(
                ComponentName(appContext, BtrxUsbAttachActivity::class.java),
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }.onFailure { logger.warn("USB attach activity not ${if (enabled) "enabled" else "disabled"}: ${it.message}") }
    }

    /**
     * "Replace Desk Pod" after its confirmation: forgets the remembered Desk Pod so the next
     * connection scans for any Desk Pod. One app uses one Desk Pod at a time.
     */
    fun forgetDeskPod() = worker.execute {
        val address = prefs().getString(KEY_ADDRESS, null)
        val edit = prefs().edit().remove(KEY_ADDRESS).remove(KEY_NAME)
        if (address != null) {
            edit.putString(KEY_DESK_NODES, BtrxDeskPodChoice.serializeNodes(BtrxDeskPodChoice.forgetAddress(loadDeskNodes(), address)))
            edit.putString(KEY_DESK_SEEN, BtrxDeskPodChoice.serializeTimes(BtrxDeskPodChoice.forgetAddress(loadDeskSeen(), address)))
        }
        edit.apply()
        model.resetDeskChoice()
        ble?.clearApproved()
        forgetChipSession()
        logger.info("Desk Pod forgotten; the next Bluetooth connection scans for any Desk Pod")
        if (arbiter.active == BtrxLinkArbiter.Link.BLUETOOTH) {
            ble?.stop("Desk Pod forgotten")
            ble?.start()
        }
        publish()
    }

    /** Yes on the one-Desk-Pod card. */
    fun acceptDeskPod() = worker.execute {
        applyDeskChoice(model.answerDeskPod(BtrxDeskPodChoice.Answer.Yes))
        publish()
    }

    /** A row on the several-Desk-Pods card. */
    fun chooseDeskPod(address: String) = worker.execute {
        applyDeskChoice(model.answerDeskPod(BtrxDeskPodChoice.Answer.Pick(address)))
        publish()
    }

    /** No, or None. Nothing connects again until Look for Desk Pods. */
    fun declineDeskPod() = worker.execute {
        applyDeskChoice(model.answerDeskPod(BtrxDeskPodChoice.Answer.No))
        publish()
    }

    /** Clears the choice and scans again. The prompt opens when a Desk Pod is seen. */
    fun lookForDeskPods() = worker.execute {
        model.resetDeskChoice()
        model.onLookForDeskPods()
        if (_bluetoothEnabled.value && arbiter.active == BtrxLinkArbiter.Link.BLUETOOTH) ble?.lookForDeskPods()
        else ble?.clearApproved()
        publish()
    }

    private fun applyDeskChoice(decision: BtrxDeskPodChoice.Decision) {
        when (decision) {
            is BtrxDeskPodChoice.Decision.Connect -> ble?.approve(decision.id)
            BtrxDeskPodChoice.Decision.Decline -> ble?.decline()
            BtrxDeskPodChoice.Decision.None -> Unit
        }
    }

    fun forgetPairedPod() = worker.execute {
        clearPairedPodPrefs()
        model.forgetPairedPod()
        publish()
    }

    fun startPairing() = worker.execute { requestChipConnect(); model.startPairing(); publish() }
    /** "Replace Drone Pod" after its confirmation: unpair the current pod here, then pair. */
    fun replacePairedPod() = worker.execute {
        clearPairedPodPrefs()
        requestChipConnect()
        model.replacePairedPod()
        publish()
    }
    /** "Re-pair Drone Pod" after its confirmation: PAIR_OPEN plus the Desk Pod window (build 0x0106). */
    fun repairDronePod() = worker.execute { requestChipConnect(); model.repairDronePod(); publish() }
    /** Desk Pod button panel (firmware 0x0108): Confirm / Cancel. */
    fun answerButtonConfirm(confirm: Boolean) = worker.execute { model.answerButtonConfirm(confirm); publish() }
    /** The button panel host is on screen (app in front): keepalive and "shown" go out only then. */
    fun setButtonPanelAvailable(available: Boolean) = worker.execute { model.setButtonPanelAvailable(available); publish() }
    /** "Own aircraft (saved)" / "Remove" on a source (STEER_MUTE op 3 / 4, build 0x0106). */
    fun dismissIgnoreWarning() = worker.execute { model.dismissIgnoreWarning(); publish() }

    /** "Active Bluetooth scanning". The model persists it and sends SCAN_CFG when it can. */
    fun setActiveScan(on: Boolean) = worker.execute { model.setActiveScan(on); publish() }

    fun setReadDeviceInfo(on: Boolean) = worker.execute {
        prefs().edit().putBoolean(BtrxScan.PREF_READ_DEVICE_INFO, on).apply()
        model.setReadDeviceInfo(on)
        publish()
    }

    fun setIncludePrivateAddresses(on: Boolean) = worker.execute {
        prefs().edit().putBoolean(BtrxScan.PREF_INCLUDE_RPA, on).apply()
        model.setIncludePrivateAddresses(on)
        publish()
    }

    fun dismissScanWarning() = worker.execute { model.dismissScanWarning(); publish() }

    fun ignoreSourceSaved(srcId: Int) = worker.execute { model.ignoreSourceSaved(srcId); publish() }
    /**
     * "Mute all except this": every other planned source goes through the session Mute path
     * (in-memory rows or session keys, bearing hide, STEER_MUTE op 1). Not FILTER_LIST.
     */
    fun ignoreAllExcept(plan: BtrxIgnoreAllPlan) = worker.execute {
        val sources = bearing.snapshot.value?.sources.orEmpty()
        var state = _ignores.value
        for (key in plan.localKeys) {
            val source = sources.firstOrNull { it.key == key } ?: continue
            state = withSessionMute(state, source)
        }
        _ignores.value = state
        syncSessionMutes()
        publish()
    }
    /**
     * No-op. Build 466 does not restore session mutes. The name stays so the map UI still compiles;
     * [BtrxRc33.IgnoreState.restoreCount] is always 0, so the button stays hidden.
     */
    fun restoreIgnoreAll() = Unit
    fun unignoreSourceSaved(srcId: Int) = worker.execute { model.unignoreSourceSaved(srcId); publish() }
    fun confirmPod() = worker.execute { requestChipConnect(); model.confirmPod(); publish() }
    fun cancelPairing() = worker.execute { model.cancelPairing(); publish() }
    fun clearPairingResult() = worker.execute { model.clearPairingResult(); publish() }
    /** "Mute" on the stream-view steering overlay. */
    fun muteSteeringSource() = worker.execute { model.muteSteeringSource(); publish() }
    /** "Clear mutes" on the Desk Pod screen. */
    fun clearSteeringMutes() = worker.execute { model.clearSteeringMutes(); publish() }
    /** Drone Pod IMU calibration (Desk Pod screen; design doc section 29.3). */
    fun startImuCal() = worker.execute { model.startImuCal(); publish() }
    fun startImuCalStarboard() = worker.execute { model.startImuCalStarboard(); publish() }
    fun checkImuCal() = worker.execute { model.checkImuCal(); publish() }
    fun clearImuCal() = worker.execute { model.clearImuCal(); publish() }
    fun cancelImuCal() = worker.execute { model.cancelImuCal(); publish() }
    fun closeImuCalResult() = worker.execute { model.closeImuCalResult(); publish() }
    /** "Start compass session". Airframe tag omitted: this app has no airframe concept yet. */
    fun startImuCalCompass() = worker.execute { model.startImuCalCompass(); publish() }
    fun endImuCalCompass() = worker.execute { model.endImuCalCompass(); publish() }
    fun closeImuCalCompass() = worker.execute { model.closeImuCalCompass(); publish() }

    /** `BBUI tap` at debug. Posted to the BTRX worker so the UI thread does not write the log. */
    fun logUiTap(id: String, state: String) {
        worker.execute { logger.debug(BtrxUiLog.tap(id, state)) }
    }

    /** Debug line, off the UI thread. The text is the log line itself. */
    fun logDebug(line: String) {
        worker.execute { logger.debug(line) }
    }

    private val hideSession = BtrxRc33.HideSession()
    private val imuHold = BtrxImuDropoutHold()
    private val failStrip = BtrxRc33.FailStrip()
    private val _failStrip = MutableStateFlow<BtrxRc33.Strip?>(null)
    val failStripState: StateFlow<BtrxRc33.Strip?> = _failStrip.asStateFlow()
    private var stripGateShow: Boolean? = null
    private val _firmwareOffer = MutableStateFlow<String?>(null)
    /** Non-pink "update available" line while the Desk Pod link is READY and its build is older than the bundle. */
    val firmwareOffer: StateFlow<String?> = _firmwareOffer.asStateFlow()
    private val _droneFirmwareOffer = MutableStateFlow<String?>(null)
    /** Same for the paired Drone Pod's build evidence, when it is older than the bundle. */
    val droneFirmwareOffer: StateFlow<String?> = _droneFirmwareOffer.asStateFlow()
    private val _firmwareRecovery = MutableStateFlow(false)
    /** True when an AdaDFU bootloader is advertising and no update is running. */
    val firmwareRecovery: StateFlow<Boolean> = _firmwareRecovery.asStateFlow()
    private val _firmwareRecoveryIntent = MutableStateFlow(false)
    /** The confirmation sheet was opened from Finish update. */
    val firmwareRecoveryIntent: StateFlow<Boolean> = _firmwareRecoveryIntent.asStateFlow()
    private val _firmwareRows = MutableStateFlow<List<BtrxFirmwareOffer.Row>>(emptyList())
    /** Per-node firmware rows (build 485). Empty unless the link is READY and pairing was accepted. */
    val firmwareRows: StateFlow<List<BtrxFirmwareOffer.Row>> = _firmwareRows.asStateFlow()
    private val _otaSheet = MutableStateFlow(BtrxOtaSheet.NONE)
    val otaSheet: StateFlow<BtrxOtaSheet> = _otaSheet.asStateFlow()
    private val _otaRun = MutableStateFlow(BtrxOtaRun())
    val otaRun: StateFlow<BtrxOtaRun> = _otaRun.asStateFlow()
    private val _otaAirborne = MutableStateFlow(false)
    /** Live aircraft telemetry (AGL rule). Absent telemetry stays false so the pilot's confirmation stands. */
    val otaAirborne: StateFlow<Boolean> = _otaAirborne.asStateFlow()
    private val _deskPodScreenVisible = MutableStateFlow(false)
    /** True while the Desk Pod screen dialog is up, so only that screen hosts the update sheet. */
    val deskPodScreenVisible: StateFlow<Boolean> = _deskPodScreenVisible.asStateFlow()
    private var otaSession: BtrxOtaSession? = null
    private val _stripGateOpen = MutableStateFlow(false)
    /** Map strip and status chip: set up, detected, and accepted or link-up. */
    val stripGateOpen: StateFlow<Boolean> = _stripGateOpen.asStateFlow()
    private var lastBbota: String? = null
    @Volatile private var bundledFirmware: Int? = null
    private var bundledFirmwareLoaded = false
    private val _statusSheet = MutableStateFlow(false)
    val statusSheetOpen: StateFlow<Boolean> = _statusSheet.asStateFlow()
    /** Scan / Ignore for this process only. Every launch starts in Ignore. Not a pod mute. */
    val listen = BtrxRc35.CueSession()
    val listenUi: StateFlow<BtrxRc35.ListenUi> = listen.ui
    private val _queryDetailsNotice = MutableStateFlow<String?>(null)
    /** Latest Query Details feedback (result or timeout). Cleared by the UI after showing it. */
    val queryDetailsNotice: StateFlow<String?> = _queryDetailsNotice.asStateFlow()

    fun clearQueryDetailsNotice() { _queryDetailsNotice.value = null }

    /** A Desk Pod was identified this session. Nothing about BTRX shows before that. */
    fun deskPodDetected(): Boolean = BtrxRadioCoordinator.deskPodFoundThisSession()

    /**
     * Query Details for one source. [onFeedback] gets the immediate text (in flight, or why not)
     * on the main thread. The send runs on the BTRX worker, never the main thread.
     */
    fun queryDetails(srcId: Int, onFeedback: (String) -> Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        worker.execute {
            val text = model.queryDetails(srcId)
            main.post { onFeedback(text) }
        }
    }

    init {
        bearing.onListenDrop = { src -> listen.noteDrop(src)?.let { logger.debug(it) } }
        BtrxRc35.publishMapCue(listen.ui.value)
        logDebug(BtrxRc35.listenLog(BtrxRc35.ListenMode.IGNORE, "launch"))
    }

    fun setListenMode(mode: BtrxRc35.ListenMode) {
        val logs = listen.setMode(mode, System.currentTimeMillis())
        val enteredScan = logs.isNotEmpty() && mode == BtrxRc35.ListenMode.SCAN
        val reset = listen.consumeScanReset()
        BtrxRc35.publishMapCue(listen.ui.value)
        logs.forEach { logDebug(it) }
        // Only a real Ignore -> Scan change. Same-mode, reconnect, and refresh do not call this.
        if (enteredScan) {
            val current = _ignores.value
            val n = current.rows.size + current.sessionKeys.size + current.rules.size
            _ignores.value = BtrxRc33.IgnoreState()
            logDebug("BBUI scan mute_reset app=$n pod=op0")
            worker.execute {
                val snap = bearing.snapshot.value
                val sources = if (snap == null) emptyList() else bearing.podMuteSources(snap)
                model.clearPodMutesForScan(sources)
                if (model.resumePodScanningIfStopped()) logDebug("BBUI scan start_pod sent")
                bearing.clearSessionHides()
                bearing.resetForScan()
                _pinpoint.value = null
                _pinpointOthersMuted.value = false
                if (listGate.open) refreshPinpointLists(bearing.snapshot.value, resort = false)
            }
        } else if (reset) {
            worker.execute { bearing.resetForScan() }
        }
    }

    fun dismissNewSignal() {
        logDebug(listen.dismiss(System.currentTimeMillis()))
    }

    fun nextNewSignal() {
        listen.next(System.currentTimeMillis())
    }

    fun focusNewSignal(key: Long) {
        logDebug("BBUI tap id=new_source_focus")
        listen.closeCard(key, System.currentTimeMillis())
        bearing.setFocus(key)
    }

    fun ignoreNewSignal(source: BtrxBearingSource, sources: List<BtrxBearingSource>) {
        logDebug("BBUI tap id=new_source_ignore")
        listen.closeCard(source.key, System.currentTimeMillis())
        ignoreSignalRow(source, sources)
    }

    private val _signalsHidden = MutableStateFlow(true)
    /** In-memory for this process. The signals list starts hidden (RC-39). */
    val signalsHidden: StateFlow<Boolean> = _signalsHidden.asStateFlow()
    private val _ignores = MutableStateFlow(BtrxRc33.IgnoreState())
    val ignores: StateFlow<BtrxRc33.IgnoreState> = _ignores.asStateFlow()
    private val _pinpoint = MutableStateFlow<BtrxPinpoint.View?>(null)
    /** Open pinpoint panel. Null when the panel is closed. */
    val pinpoint: StateFlow<BtrxPinpoint.View?> = _pinpoint.asStateFlow()
    private val _trackAlias = MutableStateFlow<Map<Long, Long>>(emptyMap())
    /** Old source key to the address that continued its track. Frozen lists keep that row's place. */
    val trackAlias: StateFlow<Map<Long, Long>> = _trackAlias.asStateFlow()
    private val _pinpointOthersMuted = MutableStateFlow(false)
    /** True while other sources are temporarily muted for the open Pinpoint panel. */
    val pinpointOthersMuted: StateFlow<Boolean> = _pinpointOthersMuted.asStateFlow()
    private val _pickerRows = MutableStateFlow<List<BtrxPinpoint.PickerRow>>(emptyList())
    /**
     * Picker rows. Order is frozen while the picker is open; Refresh and opening it re-rank.
     * The list is the bearing snapshot unioned with signal, name, and pod-mute src ids.
     */
    val pickerRows: StateFlow<List<BtrxPinpoint.PickerRow>> = _pickerRows.asStateFlow()
    private val _nearbyRows = MutableStateFlow<List<BtrxPinpoint.PickerRow>>(emptyList())
    /**
     * Seen-signal rows when the bearing engine has no view. Rebuilt while that panel or its
     * summary chip is on screen, at most once a second. Refresh builds at once.
     */
    val nearbyRows: StateFlow<List<BtrxPinpoint.PickerRow>> = _nearbyRows.asStateFlow()
    private var nearbyShown = false
    private var nearbyToken = 0L
    private var nearbyAtMs = 0L
    private val _pinpointPendingNew = MutableStateFlow(0)
    /** Sources heard since the picker froze its order. Cleared on Refresh and when the picker closes. */
    val pinpointPendingNew: StateFlow<Int> = _pinpointPendingNew.asStateFlow()
    private val listGate = BtrxPinpoint.ListGate()
    /** Picker, pinpoint panel, or Mute… menu. Report feeds do no list work while this is false. */
    val pinpointListsOpen: Boolean get() = listGate.open
    /** How many times a report or an open/Refresh was allowed to build the lists. */
    internal val pinpointListBuilds: Int get() = listGate.builds
    private val pickerOrder = BtrxListOrder()
    private val nearbyOrder = BtrxListOrder()
    private val _nearbyHeldNew = MutableStateFlow(0)
    /** Fresh Nearby rows waiting for Refresh. */
    val nearbyHeldNew: StateFlow<Int> = _nearbyHeldNew.asStateFlow()
    private val _bulkMuteSummary = MutableStateFlow(BtrxPinpoint.BulkMuteSummary.EMPTY)
    /**
     * Category rules that are on, how many sources they match, and how many of those are
     * muted in the app but not held on the pod. [BtrxPinpoint.BulkMuteSummary.text] is null
     * when no rule is on. A pod mute counts only after MUTE_ACK.
     */
    val bulkMuteSummary: StateFlow<BtrxPinpoint.BulkMuteSummary> = _bulkMuteSummary.asStateFlow()

    fun openStatusSheet() { _statusSheet.value = true }
    fun closeStatusSheet() { _statusSheet.value = false }

    fun setDeskPodScreenVisible(visible: Boolean) { _deskPodScreenVisible.value = visible }

    /** Opens the confirmation sheet, or the progress sheet when an update is already running. */
    fun openFirmwareUpdate() {
        _firmwareRecoveryIntent.value = false
        val run = _otaRun.value
        _otaSheet.value = if (run.phase != BtrxOtaUpdate.Phase.IDLE && !run.finished) BtrxOtaSheet.RUN else BtrxOtaSheet.CONFIRM
    }

    /** Finish update: the same ground check, then the DFU transfer with no STOP, arm or go. */
    fun openFirmwareRecovery() {
        _firmwareRecoveryIntent.value = true
        val run = _otaRun.value
        _otaSheet.value = if (run.phase != BtrxOtaUpdate.Phase.IDLE && !run.finished) BtrxOtaSheet.RUN else BtrxOtaSheet.CONFIRM
    }

    /** Confirm-sheet Cancel: hide only. Does not abort an update. */
    fun dismissFirmwareUpdate() {
        if (_otaSheet.value == BtrxOtaSheet.CONFIRM) {
            _firmwareRecoveryIntent.value = false
            _otaSheet.value = BtrxOtaSheet.NONE
        }
    }

    /** Finish-sheet Close. */
    fun closeFirmwareUpdate() {
        _otaSheet.value = BtrxOtaSheet.NONE
        worker.execute { otaSession?.close() }
    }

    fun startFirmwareUpdate() {
        val recovery = _firmwareRecoveryIntent.value
        _firmwareRecoveryIntent.value = false
        _otaSheet.value = BtrxOtaSheet.RUN
        worker.execute {
            if (bearing.airborne) {
                _otaRun.value = BtrxOtaRun(
                    phase = BtrxOtaUpdate.Phase.FAILED,
                    step = BtrxOtaText.AIRBORNE,
                    message = BtrxOtaText.AIRBORNE,
                    finished = true,
                )
                return@execute
            }
            val rows = _firmwareRows.value.filter { it.canUpdate }
            val bundled = rows.firstOrNull()?.bundled ?: bundledFirmwareBuild()
            if (bundled == null || (!recovery && rows.isEmpty())) {
                _otaSheet.value = BtrxOtaSheet.NONE
                return@execute
            }
            if (recovery) otaSession?.startRecovery(bundled)
            else otaSession?.start(rows.map { BtrxOtaUpdate.Target(it.node, it.build) }, bundled)
        }
    }

    /** Progress-sheet Cancel: abort between steps, or abort a running transfer. */
    fun cancelFirmwareUpdate() {
        worker.execute { otaSession?.cancel() }
    }

    fun setSignalsHidden(hidden: Boolean, via: String?) {
        if (_signalsHidden.value == hidden) return
        _signalsHidden.value = hidden
        if (hidden) _bulkMuteSummary.value = BtrxPinpoint.BulkMuteSummary.EMPTY
        logDebug(if (hidden) "BBUI panel signals hidden" else "BBUI panel signals shown via=${via ?: "-"}")
    }

    /**
     * Snapshot-less Nearby Signals is on screen (the list or the summary chip). Builds once.
     * [token] is that appearance. A later appearance's stop does not clear an older one's flag.
     */
    fun setNearbyPanelShown(shown: Boolean, token: Long) {
        worker.execute {
            if (shown) {
                nearbyToken = token
                nearbyShown = true
                publishNearby(force = true)
            } else if (nearbyToken == token) {
                nearbyShown = false
                nearbyOrder.reset()
                _nearbyHeldNew.value = 0
            }
        }
    }

    /** Refresh on the snapshot-less list. No-op while that list is not shown. */
    fun refreshNearbyRows() {
        worker.execute { publishNearby(force = true) }
    }

    /** One-second tick. Skipped when the last build was under a second ago. */
    fun tickNearbyRows() {
        worker.execute { publishNearby(force = false) }
    }

    private fun publishNearby(force: Boolean) {
        if (!nearbyShown) return
        val now = System.currentTimeMillis()
        if (!force && now - nearbyAtMs < 1_000L) return
        nearbyAtMs = now
        val held = model.podMuteHeld()
        val ranked = BtrxPinpoint.rowsWithoutBearing(
            bearing.seenSignals(),
            (held.kept + held.acked) - model.pinpointTempSrcIds(),
            sessionSrcIds(_ignores.value),
            now,
        )
        val ids = ranked.map { it.key }
        if (force || !nearbyOrder.frozen) nearbyOrder.refresh(ids) else nearbyOrder.update(ids)
        val byKey = ranked.associateBy { it.key }
        _nearbyRows.value = nearbyOrder.frozenIds.mapNotNull { byKey[it] }
        _nearbyHeldNew.value = nearbyOrder.heldNewCount
    }

    /**
     * New service start in this process, including a cached process after the task was swiped.
     * Clears display state. Paired pod, saved keys, and preferences stay.
     */
    fun beginSession() {
        worker.execute {
            _ignores.value = BtrxRc33.IgnoreState()
            pickerOrder.reset()
            nearbyOrder.reset()
            _pickerRows.value = emptyList()
            _nearbyRows.value = emptyList()
            _pinpointPendingNew.value = 0
            _nearbyHeldNew.value = 0
            _pinpoint.value = null
            _trackAlias.value = emptyMap()
            listen.clearForLaunch()
            model.endPinpointTemp(BtrxPodMuteSync.REASON_RESET)
            bearing.clearDisplayedSession()
            _pinpointOthersMuted.value = false
        }
    }

    /** The activity left the foreground. Ends Pinpoint's temporary mutes. */
    fun onAppBackground() = finishPinpoint(BtrxPodMuteSync.REASON_BACKGROUND)

    /** The service is stopping or the task was removed. Ends Pinpoint's temporary mutes. */
    fun onAppKilled() = finishPinpoint(BtrxPodMuteSync.REASON_KILLED)

    /** The open source was lost and the panel is closing. A lost panel that stays open does not call this. */
    fun closePinpointLost() = finishPinpoint(BtrxPodMuteSync.REASON_LOST)

    private fun sessionSrcIds(state: BtrxRc33.IgnoreState): Set<Int> {
        val out = HashSet<Int>()
        for (token in state.rows) {
            val id = BtrxRc33.decodeRow(token)?.srcId ?: continue
            if (id != 0) out += id
        }
        return out
    }

    /**
     * Bulk-mute line for the Nearby Signals panel. Call only while that panel is shown.
     * No rule means no line and no counting. Not run from the SRC_REPORT path.
     */
    fun signalsBulkSummary(
        snap: BtrxBearingSnapshot,
        state: BtrxRc33.IgnoreState,
    ): BtrxPinpoint.BulkMuteSummary {
        if (state.rules.isEmpty()) {
            _bulkMuteSummary.value = BtrxPinpoint.BulkMuteSummary.EMPTY
            return BtrxPinpoint.BulkMuteSummary.EMPTY
        }
        val exempt = bearing.pinpoint.exemptSrc()
        val held = model.podMuteHeld()
        val summary = BtrxPinpoint.bulkSummary(
            state.rules, rc33Subjects(snap), snap.focusKey, exempt, held.kept, held.acked,
        )
        _bulkMuteSummary.value = summary
        return summary
    }

    /** Picker opened or closed. Opening ranks once. Reports while it stays open keep that order. */
    fun setPinpointPickerOpen(open: Boolean) {
        worker.execute { applyPickerOpen(open) }
    }

    /** Pinpoint panel. Opening builds the lists once; closing stops report builds when nothing else is open. */
    fun setPinpointPanelOpen(open: Boolean) {
        worker.execute { applyPanelOpen(open) }
    }

    /** Mute… menu. Same rebuild rule as the picker and the panel. */
    fun setMuteMenuOpen(open: Boolean) {
        worker.execute { applyMuteMenuOpen(open) }
    }

    /** Re-rank. The button is on the picker, so this does nothing while the picker is closed. */
    fun refreshPinpointPicker() {
        worker.execute {
            if (!listGate.noteRefresh()) return@execute
            pickerOrder.reset()
            refreshPinpointLists(bearing.snapshot.value, resort = true)
        }
    }

    internal fun setPinpointPickerOpenNow(open: Boolean) = applyPickerOpen(open)
    internal fun setPinpointPanelOpenNow(open: Boolean) = applyPanelOpen(open)
    internal fun setMuteMenuOpenNow(open: Boolean) = applyMuteMenuOpen(open)

    /** SRC_REPORT hook. Closed: no list work. Open: values update, order stays until Refresh. */
    internal fun onPinpointReportForLists() {
        if (!listGate.onReport()) return
        refreshPinpointLists(bearing.snapshot.value, resort = false)
    }

    private fun applyPickerOpen(open: Boolean) {
        val build = listGate.setPicker(open)
        if (!open) {
            pickerOrder.reset()
            _pinpointPendingNew.value = 0
        }
        if (build) refreshPinpointLists(bearing.snapshot.value, resort = true)
    }

    private fun applyPanelOpen(open: Boolean) {
        if (!listGate.setPanel(open)) return
        refreshPinpointLists(bearing.snapshot.value, resort = false)
    }

    private fun applyMuteMenuOpen(open: Boolean) {
        if (!listGate.setMuteMenu(open)) return
        refreshPinpointLists(bearing.snapshot.value, resort = false)
    }

    fun toggleIgnoreRule(id: String) {
        if (BtrxRc33.preset(id) == null) return
        val current = _ignores.value
        val on = id !in current.rules
        _ignores.value = current.copy(rules = if (on) current.rules + id else current.rules - id)
        logDebug(if (on) BtrxRc33.ruleOn(id) else BtrxRc33.ruleOff(id))
        worker.execute { syncSessionMutes() }
    }

    /**
     * Opens pinpoint for this src id. A muted source is unmuted first: the session mute is
     * cleared, category rules stay on but skip this src, and the pod is sent MUTE_REMOVE when
     * it holds the mute. Logs `BBPIN open` and, when it was muted, `BBPIN unmute`.
     */
    fun openPinpoint(srcId: Int) = worker.execute { openPinpointNow(srcId, 0L) }

    /** Opens pinpoint for the snapshot source with this key. Same unmute rule as [openPinpoint]. */
    fun openPinpoint(key: Long) = worker.execute { openPinpointNow(0, key) }

    /**
     * Opens pinpoint for a picker row. [key] may be a bearing key or, for a src that is only in
     * the other stores, that src id. A miss on the key still unmutes [srcId].
     */
    fun openPinpoint(key: Long, srcId: Int) = worker.execute { openPinpointNow(srcId, key) }

    /** Closes the panel, stops the BBPIN line, and lets category rules mute the source again. */
    fun closePinpoint() = finishPinpoint(BtrxPodMuteSync.REASON_CLOSED)

    private fun finishPinpoint(reason: String) = worker.execute {
        val open = bearing.pinpoint.isOpen || model.pinpointTempActive()
        if (!open && reason != BtrxPodMuteSync.REASON_RESET) return@execute
        bearing.pinpoint.close().forEach { logger.debug(it) }
        _pinpoint.value = null
        applyPanelOpen(false)
        model.setPinpointExempt(0)
        model.endPinpointTemp(reason)
        refreshQuiet(bearing.snapshot.value, null, rebase = false)
        syncSessionMutes()
        _pinpointOthersMuted.value = model.pinpointTempActive()
        if (listGate.open) {
            pickerOrder.reset()
            refreshPinpointLists(bearing.snapshot.value, resort = true)
        }
        publishNearby(force = true)
    }

    private fun openPinpointNow(srcId: Int, key: Long) {
        val snap = bearing.snapshot.value
        val sources = snap?.sources.orEmpty()
        val byKey = if (key != 0L) sources.firstOrNull { it.key == key } else null
        val source = byKey ?: sources.firstOrNull { srcId != 0 && it.srcId == srcId }
        val id = when {
            source != null && source.srcId != 0 -> source.srcId
            srcId != 0 -> srcId
            else -> return
        }
        val held = model.podMuteHeld()
        val wasPod = id in held.kept || id in held.acked
        bearing.pinpoint.open(id).forEach { logger.debug(it) }
        val cleared = if (source != null) {
            val next = BtrxPinpoint.dropSessionMute(_ignores.value, source.srcId, source.logicalId, source.key)
            val changed = next != _ignores.value
            if (changed) _ignores.value = next
            changed
        } else {
            val next = BtrxPinpoint.dropSessionMuteSrc(_ignores.value, id)
            val changed = next != _ignores.value
            if (changed) _ignores.value = next
            changed
        }
        val ruleHit = source != null && snap != null && source.key != snap.focusKey && !source.focusMatch &&
            BtrxRc33.matchesAny(_ignores.value.rules, rc33Subjects(listOf(source), snap.focusKey).single())
        model.armPinpointTemp(id)
        refreshQuiet(bearing.snapshot.value, null, rebase = false)
        syncSessionMutes()
        _pinpointOthersMuted.value = model.pinpointTempActive()
        val pod = model.takePinpointRemove(id)
        if (cleared || ruleHit || pod || wasPod) logger.debug(BtrxPinpoint.unmuteLog(id, pod))
        _pinpoint.value = bearing.pinpoint.view(System.currentTimeMillis())
        applyPanelOpen(true)
    }

    fun ignoreSignalRow(source: BtrxBearingSource, sources: List<BtrxBearingSource>) {
        val next = withSessionMute(_ignores.value, source)
        _ignores.value = next
        val decision = BtrxRc33.decide(rc33Subjects(sources, 0L), next, 0L)
        val classified = BtrxPodMuteSync.classify(
            sources, 0L, BtrxOwnAnswers(), emptySet(), emptySet(), emptySet(),
            decision.rowSrc, decision.rowLogical, decision.ruleSrc, decision.ruleLogical,
        )
        val pod = source.srcId != 0 && BtrxPodMuteSync.desired(classified).kept.any {
            it.srcId == source.srcId && it.prio == BtrxPodMuteSync.PRIO_ROW
        }
        logDebug(BtrxRc33.rowLog(source.shortId, source.logicalId, pod))
        worker.execute { syncSessionMutes() }
    }

    /** No-op. Session mutes are not saved and are not restored. Name kept for the map UI. */
    fun restoreRc33Ignores() = Unit

    /** A source with no src id (no row token) is session-key only. A src id is an in-memory row plus op 1. */
    init {
        // Build 492: Focus on a session-muted source releases its session mute.
        bearing.sessionUnmute = { src -> worker.execute { releaseSessionMute(src) } }
    }

    /** Build 492: "Unmute" on a source muted for this session. */
    fun unmuteSession(source: BtrxBearingSource) = worker.execute { releaseSessionMute(source) }

    private fun releaseSessionMute(source: BtrxBearingSource) {
        val token = BtrxRc33.rowToken(source.srcId, source.logicalId)
        val cur = _ignores.value
        _ignores.value = cur.copy(sessionKeys = cur.sessionKeys - source.key, rows = if (token == null) cur.rows else cur.rows - token)
        syncSessionMutes()
        publish()
    }

    private fun withSessionMute(current: BtrxRc33.IgnoreState, source: BtrxBearingSource): BtrxRc33.IgnoreState {
        val token = BtrxRc33.rowToken(source.srcId, source.logicalId)
        return if (token == null) current.copy(sessionKeys = current.sessionKeys + source.key)
        else current.copy(rows = current.rows + token)
    }

    /** Worker. Hide the current session mutes and tell the pod planner (op 1, MUTE_ACK). */
    private fun syncSessionMutes() {
        val snap = bearing.snapshot.value
        if (snap != null) {
            val decision = muteDecision(snap)
            decision.logs.forEach { logger.debug(it) }
            publishMutes(snap, decision)
        } else {
            model.setPinpointExempt(bearing.pinpoint.exemptSrc().firstOrNull() ?: 0)
            model.rebasePinpointExempt()
            if (listGate.open) refreshPinpointLists(null, resort = false)
        }
    }

    /** Category rules skip the source pinpoint has open. The rule set itself is unchanged. */
    private fun muteDecision(snap: BtrxBearingSnapshot): BtrxRc33.HideDecision {
        val exempt = bearing.pinpoint.exemptSrc()
        model.setPinpointExempt(exempt.firstOrNull() ?: 0)
        return hideSession.decide(rc33Subjects(snap), _ignores.value, snap.focusKey, exempt)
    }

    private fun publishMutes(snap: BtrxBearingSnapshot, decision: BtrxRc33.HideDecision) {
        bearing.applyRc33Hides(decision.hideKeys)
        model.notePodMuteSources(bearing.podMuteSources(
            snap, decision.rowSrc, decision.rowLogical, decision.ruleSrc, decision.ruleLogical,
        ))
        if (listGate.open) refreshPinpointLists(snap, resort = false)
    }

    private fun refreshPinpointLists(snap: BtrxBearingSnapshot?, resort: Boolean) {
        if (!listGate.open) return
        val ranked = rankUnion(snap)
        val ids = ranked.map { it.key }
        if (resort || !pickerOrder.frozen) pickerOrder.refresh(ids) else pickerOrder.update(ids)
        val byKey = ranked.associateBy { it.key }
        _pickerRows.value = pickerOrder.frozenIds.mapNotNull { byKey[it] }
        _pinpointPendingNew.value = pickerOrder.heldNewCount
    }

    /** Bearing rows plus every src the signal store, name book, or sent pod-mute list still has. */
    private fun rankUnion(snap: BtrxBearingSnapshot?): List<BtrxPinpoint.PickerRow> {
        val sources = snap?.sources.orEmpty()
        val focus = snap?.focusKey ?: 0L
        val nowUs = snap?.tUs ?: 0L
        val wall = System.currentTimeMillis()
        val exempt = bearing.pinpoint.exemptSrc()
        val state = _ignores.value
        val subjects = if (snap == null) emptyList() else rc33Subjects(snap)
        val byKey = subjects.associateBy { it.key }
        val held = model.podMuteHeld()
        val podMuted = (held.kept + held.acked) - model.pinpointTempSrcIds()
        val bearingRows = sources.map { s ->
            val info = bearing.deviceInfoFor(s, sources)
            val sig = bearing.signalFor(s, sources)
            val subject = byKey[s.key]
            val rule = subject != null && BtrxRc33.matchesAny(state.rules, subject)
            val focused = s.focusMatch || s.key == focus
            val exempted = s.srcId != 0 && s.srcId in exempt
            val session = state.rowMatches(s.srcId, s.logicalId, s.key)
            BtrxPinpoint.RankSource(
                key = s.key,
                srcId = s.srcId,
                uiName = s.uiName,
                shortId = s.shortId,
                className = s.className,
                maker = s.maker ?: s.makeName,
                deviceInfoLine = BtrxPinpoint.deviceInfoLine(info),
                lastRssiDbm = s.lastRssiDbm,
                maxRssiDbm = s.maxRssiDbm,
                rssiPortDbm = sig?.rssiPortDbm,
                rssiStbdDbm = sig?.rssiStbdDbm,
                lastHeardUs = s.lastHeardUs,
                reportsInWindow = s.reportsInWindow,
                muted = s.muted || session || (rule && !focused && !exempted) || (s.srcId != 0 && s.srcId in podMuted),
                focused = focused,
                own = s.ownSuspect,
                fresh = snap != null && BtrxStaleness.isNew(s, nowUs),
                launch = s.launch,
            )
        }
        return BtrxPinpoint.rank(
            BtrxPinpoint.withOutside(bearingRows, bearing.seenSignals(), podMuted, sessionSrcIds(state), wall),
            nowUs,
        )
    }

    fun dismissFailStrip() {
        val logs = synchronized(failStrip) { failStrip.dismiss(System.currentTimeMillis()) }
        _failStrip.value = null
        logs.forEach { logDebug(it) }
    }

    private fun rc33Subjects(snap: org.ncssar.rid2caltopo.btrx.BtrxBearingSnapshot, focusOverride: Long? = null): List<BtrxRc33.Subject> =
        rc33Subjects(snap.sources, focusOverride ?: snap.focusKey)

    private fun rc33Subjects(sources: List<BtrxBearingSource>, focusKey: Long): List<BtrxRc33.Subject> =
        sources.map { source ->
            val info = bearing.deviceInfoFor(source, sources)
            BtrxRc33.subject(
                source, source.key == focusKey,
                BtrxRc33.Advertised(
                    name = info?.name,
                    serviceIds = info?.serviceData?.map { it.uuid16 }?.toSet() ?: emptySet(),
                    appearance = info?.appearance,
                ),
            )
        }
    /** Debug: steering roll correction (off until the bench roll check). */
    fun setSteeringRollCorrection(on: Boolean) = worker.execute { model.setSteeringRollCorrection(on); publish() }

    private val _steeringStream = MutableStateFlow<String?>(null)
    /** The stream the operator marked "Drone Pod is on this drone" (see [BtrxSteeringTarget]). */
    val steeringStream: StateFlow<String?> = _steeringStream.asStateFlow()

    fun chooseSteeringStream(designator: String?) {
        if (_steeringStream.value != designator) logger.info("steering: overlay drone ${designator ?: "cleared"}")
        _steeringStream.value = designator
        bearing.steeringDesignator = BtrxSteeringTarget.effective(designator, liveSteeringStreams())
    }

    /** Live, non-playback stream designators (the tiles that can carry the overlay). */
    fun liveSteeringStreams(): Set<String> = org.ncssar.rid2caltopo.video.StreamRegistry.streams.value
        .filterValues { it.state == org.ncssar.rid2caltopo.video.StreamState.LIVE && !it.isLocalPlayback }.keys

    private fun retainSteeringStream() {
        val chosen = _steeringStream.value ?: return
        if (BtrxSteeringTarget.retained(chosen, liveSteeringStreams()) == null) {
            logger.info("steering: stream $chosen ended; overlay drone choice cleared")
            _steeringStream.value = null
        }
    }

    fun rememberedDeskPodName(): String? = if (installed) prefs().getString(KEY_NAME, null) else null

    // ---- link arbitration ----

    private fun publish() {
        model.collectUiGateLogs().forEach { logger.debug(it) }
        model.collectScanGateLog()?.let { logger.debug(it) }
        _snapshot.value = model.snapshot()
        _otaAirborne.value = bearing.airborne
        updateMapStatus()
        updateReadiness()
        updateFirmwareOffer()
    }

    private val _readiness = MutableStateFlow(BtrxReadiness.evaluate(BtrxReadiness.Input()))
    /** RC-31 pre-flight report, refreshed with [snapshot] (about 1 Hz, and on link events). */
    val readiness: StateFlow<BtrxReadiness.Report> = _readiness.asStateFlow()
    private val _readinessBannerVisible = MutableStateFlow(false)
    /** Map banner: hidden while the current fail ids are a subset of the dismissed set, and while ready. */
    val readinessBannerVisible: StateFlow<Boolean> = _readinessBannerVisible.asStateFlow()
    private val readinessLock = Any()
    private var loggedReadiness: BtrxReadiness.Report? = null
    private var readinessDismiss = BtrxReadiness.DismissState()

    /** Same inputs as [updateMapStatus]. False before [install]. */
    private fun deskPodSetUp(): Boolean {
        if (!installed) return false
        return BtrxMapStatus.setUp(
            bluetoothLinkEnabled = _bluetoothEnabled.value,
            deskPodRemembered = prefs().getString(KEY_ADDRESS, null) != null,
            usbLink = link != null,
            pausedForUsb = _snapshot.value.bluetoothPausedForUsb,
        )
    }

    private fun bundledFirmwareBuild(): Int? {
        if (bundledFirmwareLoaded) return bundledFirmware
        bundledFirmwareLoaded = true
        bundledFirmware = runCatching {
            appContext.assets.open("btrx-firmware/manifest.json").bufferedReader().use { reader ->
                BtrxFirmwareOffer.bundledBuild(reader.readText())
            }
        }.getOrNull()
        return bundledFirmware
    }

    private fun updateFirmwareOffer() {
        if (!installed) return
        val bundled = bundledFirmwareBuild()
        val snap = _snapshot.value
        val ready = snap.link.phase == LinkPhase.READY && !snap.bluetoothPausedForUsb
        val text = BtrxFirmwareOffer.notice(ready, BtrxRadioCoordinator.deskPodFoundThisSession(), snap.deskBuild, bundled)
        val droneBuild = when (val status = snap.podBuild) {
            is BtrxPodBuild.Status.Ok -> status.build
            is BtrxPodBuild.Status.Old -> status.build
            else -> null
        }
        val droneText = BtrxFirmwareOffer.droneNotice(ready, snap.pairedPod != null, droneBuild, bundled)
        // Same rule as the 484 strip gate and iOS: Yes, a USB link, or the link already up (auto-reconnect).
        val pairingAccepted = snap.deskChoicePhase == BtrxDeskPodChoice.Phase.APPROVED || snap.link.kind == LinkKind.USB || ready
        val rows = BtrxFirmwareOffer.rows(ready, pairingAccepted, snap.portBuild, droneBuild, snap.deskBuild, bundled)
        if (_firmwareOffer.value != text) _firmwareOffer.value = text
        if (_droneFirmwareOffer.value != droneText) _droneFirmwareOffer.value = droneText
        if (_firmwareRows.value != rows) _firmwareRows.value = rows
        if (droneBuild == null && snap.deskBuild == null && bundled == null) return
        val line = BtrxFirmwareOffer.logLine(droneBuild, snap.deskBuild, bundled, text != null, droneText != null)
        if (line == lastBbota) return
        lastBbota = line
        logger.debug(line)
    }

    private data class GateDecision(val setUp: Boolean, val detected: Boolean, val accepted: Boolean, val show: Boolean)

    /** Shared by the readiness strip and the map status chip. */
    private fun stripGate(snap: BtrxDeskPodModel.Snapshot): GateDecision {
        val setUp = deskPodSetUp()
        val detected = BtrxRadioCoordinator.deskPodFoundThisSession()
        val choiceApproved = snap.deskChoicePhase == BtrxDeskPodChoice.Phase.APPROVED || snap.link.kind == LinkKind.USB
        val linkReady = snap.link.phase == LinkPhase.READY || snap.link.phase == LinkPhase.PAUSED_FOR_USB
        val accepted = choiceApproved || linkReady
        return GateDecision(setUp, detected, accepted, BtrxReadinessStripGate.show(setUp, detected, choiceApproved, linkReady))
    }

    private fun updateReadiness() {
        val roll = bearing.snapshot.value?.stats?.rollDistrusted
            ?: bearing.status.value?.stats?.rollDistrusted
            ?: false
        val input = model.readinessInput(
            yawAgeS = bearing.yawAgeS(),
            rollDistrusted = roll,
            hasDesignator = bearing.steeringDesignator != null,
            liveStreams = bearing.liveStreamCount,
            airborne = bearing.airborne,
        )
        val (adjusted, holdLine) = synchronized(imuHold) { imuHold.apply(input) }
        if (holdLine != null) logger.debug(holdLine)
        bearing.statusMountCalibrated = adjusted.mountCalibrated
        val (desk, drone, reportsIgnored) = BtrxRc39Display.fromSnapshot(
            _snapshot.value,
            listen.ui.value.mode == BtrxRc35.ListenMode.IGNORE,
        )
        val report = BtrxReadiness.evaluate(
            adjusted.copy(deskConnected = desk, droneConnected = drone, reportsIgnored = reportsIgnored),
        )
        val stripFails = report.fails.filter {
            BtrxRc39Display.omitQuietBanner(it.text, desk, drone, reportsIgnored) != null
        }
        val gate = stripGate(_snapshot.value)
        val setUp = gate.setUp
        val detected = gate.detected
        val showStrip = gate.show
        _stripGateOpen.value = showStrip
        if (showStrip != stripGateShow) {
            stripGateShow = showStrip
            logger.debug(
                "BBREADY strip gate setUp=${if (setUp) 1 else 0} detected=${if (detected) 1 else 0} " +
                    "accepted=${if (gate.accepted) 1 else 0} show=${if (showStrip) 1 else 0}",
            )
        }
        val (strip, stripLogs) = if (showStrip) {
            synchronized(failStrip) { failStrip.update(stripFails, input.nowMs) }
        } else {
            null to emptyList()
        }
        stripLogs.forEach { logger.debug(it) }
        _failStrip.value = strip
        BtrxFieldLog.debugAll(logger, report.logTransitions(loggedReadiness))
        listen.noteImu(BtrxRc35.imuTrust(adjusted, report), input.nowMs)?.let { logger.debug(it) }
        BtrxRc35.publishMapCue(listen.ui.value)
        loggedReadiness = report
        _readiness.value = report
        val shown = synchronized(readinessLock) {
            readinessDismiss = BtrxReadiness.advanceDismiss(readinessDismiss, report)
            BtrxReadiness.bannerVisible(report, readinessDismiss.dismissed)
        }
        _readinessBannerVisible.value = shown
    }

    /** Session dismiss of the map banner. The Desk Pod card stays. A new fail id shows the banner again. */
    fun dismissReadinessBanner() {
        synchronized(readinessLock) {
            val ids = BtrxReadiness.bannerIds(_readiness.value)
            readinessDismiss = readinessDismiss.copy(dismissed = ids, previousIds = ids)
            _readinessBannerVisible.value = false
        }
    }

    private fun refreshQuietTick() {
        val snap = bearing.snapshot.value
        val decision = if (snap == null) null else muteDecision(snap)
        decision?.logs?.forEach { logger.debug(it) }
        refreshQuiet(snap, decision, rebase = true)
    }

    /** Suggestion rows are gone. Drop any leftover temp-mute exemption from them. */
    @Suppress("UNUSED_PARAMETER")
    private fun refreshQuiet(snap: BtrxBearingSnapshot?, decision: BtrxRc33.HideDecision?, rebase: Boolean) {
        if (model.setRotateExempt(emptySet()) && rebase && model.pinpointTempActive()) model.rebasePinpointExempt()
    }

    private var lastQuietReason: String? = null

    /** One debug line each time the watched source's quiet reason changes. No address. */
    private fun noteQuietReason() {
        val snap = bearing.snapshot.value
        val pod = _snapshot.value
        val reason = if (snap == null) null else {
            val health = pod.dronePodHealth
            val (desk, drone, reportsIgnored) = BtrxRc39Display.fromSnapshot(
                pod,
                listen.ui.value.mode == BtrxRc35.ListenMode.IGNORE,
            )
            BtrxQuietReason.fromSnapshots(
                snap.sources, snap.focusKey,
                android.os.SystemClock.elapsedRealtimeNanos() / 1000L, System.currentTimeMillis(),
                pod.lastPairedHeardMs,
                health?.let { it.health.advPerSPort + it.health.advPerSStbd },
                health?.arrivalMs,
                bearing.ignoredByAll.value.isNotEmpty(),
                deskConnected = desk,
                droneConnected = drone,
                reportsIgnored = reportsIgnored,
            )
        }
        // Log when the kind of reason changes, not each second its time does.
        val kind = reason?.let { BtrxQuietReason.kind(it) }
        if (kind == lastQuietReason) return
        lastQuietReason = kind
        if (reason != null) logger.debug("watched source quiet: $reason")
    }

    private fun applyArbiter(actions: List<BtrxLinkArbiter.Action>) {
        for (a in actions) when (a) {
            BtrxLinkArbiter.Action.STOP_BLUETOOTH -> ble?.stop(
                "USB or off",
                if (arbiter.bluetoothPausedForUsb) LinkPhase.PAUSED_FOR_USB else LinkPhase.OFF,
            )
            BtrxLinkArbiter.Action.START_BLUETOOTH -> bleLink().start(if (link != null || lastUsbCloseMs > 0) BLE_RESUME_AFTER_USB_MS else 0)
            BtrxLinkArbiter.Action.CLOSE_USB, BtrxLinkArbiter.Action.OPEN_USB -> Unit // USB opens and closes with the cable
        }
        updateLinkStatus()
    }

    @Volatile private var lastUsbCloseMs = 0L

    private fun updateLinkStatus() {
        val usb = link
        val status = when {
            usb != null -> LinkStatus(LinkKind.USB, if (usb.client.state == BtrxClient.State.READY) LinkPhase.READY else LinkPhase.CONFIGURING, "Attached by USB.")
            arbiter.active == BtrxLinkArbiter.Link.BLUETOOTH -> bleStatus
            else -> LinkStatus(LinkKind.NONE, LinkPhase.OFF, "Bluetooth link is off.")
        }
        model.setLink(status, arbiter.bluetoothPausedForUsb)
        _pinpointOthersMuted.value = model.pinpointTempActive()
    }

    private fun bleLink(): BtrxBleLink = ble ?: BtrxBleLink(appContext, logger, object : BtrxBleLink.Events {
        override fun onStatus(phase: LinkPhase, detail: String, deviceName: String?, failedAttempts: Int, lastFailure: String?) {
            bleStatus = LinkStatus(LinkKind.BLUETOOTH, phase, detail, deviceName ?: rememberedDeskPodName(), failedAttempts, lastFailure)
            updateLinkStatus()
            publish()
        }
        override val clientListener: BtrxClient.Listener = modelListener
        override fun onSessionStarted(client: BtrxClient) = model.attach(client)
        override fun onSessionEnded(client: BtrxClient, reason: String) = model.detach(client, reason)
        override fun rememberedAddress(): String? = prefs().getString(KEY_ADDRESS, null)
        override fun rememberedName(): String? = prefs().getString(KEY_NAME, null)
        override fun rememberDevice(address: String, name: String?) {
            if (prefs().getString(KEY_ADDRESS, null) != address) requestChipConnect()
            prefs().edit().putString(KEY_ADDRESS, address).putString(KEY_NAME, name).apply()
        }
        override fun onCandidates(candidates: List<BtrxDeskPodChoice.Candidate>) {
            model.offerDeskPods(candidates, loadDeskNodes(), loadDeskSeen(), prefs().getString(KEY_ADDRESS, null), System.currentTimeMillis())
            publish()
        }
        override fun noteDeskPodConnected(address: String, nodeHex8: String, atMs: Long) {
            val nodes = loadDeskNodes().toMutableMap()
            val seen = loadDeskSeen().toMutableMap()
            nodes[address] = nodeHex8
            seen[address] = atMs
            prefs().edit()
                .putString(KEY_DESK_NODES, BtrxDeskPodChoice.serializeNodes(nodes))
                .putString(KEY_DESK_SEEN, BtrxDeskPodChoice.serializeTimes(seen))
                .apply()
        }
        override fun forgetFaultedDevice(address: String, restoreAddress: String?, restoreName: String?) {
            if (prefs().getString(KEY_ADDRESS, null) != address) return
            val nodes = BtrxDeskPodChoice.forgetAddress(loadDeskNodes(), address)
            val seen = BtrxDeskPodChoice.forgetAddress(loadDeskSeen(), address)
            if (restoreAddress != null) {
                prefs().edit()
                    .putString(KEY_ADDRESS, restoreAddress).putString(KEY_NAME, restoreName)
                    .putString(KEY_DESK_NODES, BtrxDeskPodChoice.serializeNodes(nodes))
                    .putString(KEY_DESK_SEEN, BtrxDeskPodChoice.serializeTimes(seen))
                    .apply()
                logger.info("pairing held: not saving this board as the Desk Pod; restored the previous one")
            } else {
                prefs().edit()
                    .remove(KEY_ADDRESS).remove(KEY_NAME)
                    .putString(KEY_DESK_NODES, BtrxDeskPodChoice.serializeNodes(nodes))
                    .putString(KEY_DESK_SEEN, BtrxDeskPodChoice.serializeTimes(seen))
                    .apply()
                logger.info("pairing held: not saving this board as the Desk Pod")
            }
        }
    }).also { ble = it }

    // ---- USB ----

    /** Called by the USB attach activity, which Android opens when a Desk Pod is plugged in. */
    fun onDeviceAttached(context: Context, device: UsbDevice?) {
        install(context)
        if (installed && usbHost && isDeskPodCandidate(device)) worker.execute { requestChipConnect(); connect(device!!) }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = intent.usbDevice() ?: return
            if (!isDeskPodCandidate(device)) return
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> worker.execute { requestChipConnect(); connect(device) }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> worker.execute { detached(device) }
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    worker.execute {
                        synchronized(this@BtrxManager) { requested.remove(device.deviceName) }
                        if (granted) connect(device) else logger.warn("USB permission denied for ${BtrxUsbLink.describe(device)}")
                    }
                }
            }
        }
    }

    private fun usbManager(): UsbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager

    private fun scanAttached() {
        usbManager().deviceList.values.filter(::isDeskPodCandidate).forEach(::connect)
    }

    private fun connect(device: UsbDevice) {
        // Build 483: a USB attach alone does not count as a Desk Pod; the Adafruit USB id is not BTRX-only.
        // It counts once a BTRX desk-pod HEALTH/ROLE_REPORT confirms it (noteDeskPodConfirmed).
        if (!_usbDebugEnabled.value) {
            if (!powerOnlyLogged) {
                powerOnlyLogged = true
                logger.info("Desk Pod on USB (${BtrxUsbLink.describe(device)}) left alone: USB debug link is off, so it is power only")
            }
            return
        }
        synchronized(this) {
            if (link != null || device.deviceName in rejected) return
        }
        val usb = usbManager()
        if (!usb.hasPermission(device)) {
            synchronized(this) { if (!requested.add(device.deviceName)) return }
            logger.info("requesting USB permission for ${BtrxUsbLink.describe(device)}")
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            usb.requestPermission(device, PendingIntent.getBroadcast(appContext, 0, intent, flags))
            return
        }
        // Bluetooth must be closed before USB opens: never both links at once.
        applyArbiter(arbiter.update(usbAttached = true))
        val newLink = BtrxUsbLink(usb, device, logger, modelListener) { closedLink, reason ->
            worker.execute { usbClosed(closedLink, reason) }
        }
        synchronized(this) { link = newLink }
        model.attach(newLink.client)
        updateLinkStatus()
        try {
            newLink.open()
        } catch (e: Exception) {
            logger.warn("USB open failed for ${BtrxUsbLink.describe(device)}: ${e.message}")
            newLink.close("open failed")
        }
        publish()
    }

    private fun usbClosed(closedLink: BtrxUsbLink, reason: String) {
        synchronized(this) {
            if (link === closedLink) link = null
            if (reason.startsWith("not a Desk Pod")) rejected += closedLink.device.deviceName
        }
        model.detach(closedLink.client, "USB $reason")
        lastUsbCloseMs = System.currentTimeMillis()
        if (link == null) applyArbiter(arbiter.update(usbAttached = false))
        publish()
    }

    private fun detached(device: UsbDevice) {
        synchronized(this) {
            rejected.remove(device.deviceName)
            requested.remove(device.deviceName)
        }
        val current = link
        if (current != null && current.device.deviceName == device.deviceName) current.close("detached")
    }

    // ---- persistence ----

    private fun prefs() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun loadDeskNodes(): Map<String, String> = BtrxDeskPodChoice.parseNodes(prefs().getString(KEY_DESK_NODES, null))

    private fun loadDeskSeen(): Map<String, Long> = BtrxDeskPodChoice.parseTimes(prefs().getString(KEY_DESK_SEEN, null))

    /** Same prefs Forget Drone Pod clears. Also used when a POD_KEYS table drops the stored pod. */
    private fun clearPairedPodPrefs() {
        prefs().edit().remove(KEY_PAIRED).remove(KEY_SAVED_IGNORES).apply()
    }

    private fun savePairedPod(pod: BtrxDeskPodModel.PairedPod) {
        prefs().edit().putString(KEY_PAIRED, "%08x,%08x,%08x,%08x".format(pod.node, pod.podId, pod.devA, pod.devB)).apply()
    }

    private fun saveSavedIgnores(ids: List<Int>) {
        val e = prefs().edit()
        if (ids.isEmpty()) e.remove(KEY_SAVED_IGNORES) else e.putString(KEY_SAVED_IGNORES, ids.joinToString(",") { "%04x".format(it) })
        e.apply()
    }

    private fun loadSavedIgnores(): List<Int> =
        prefs().getString(KEY_SAVED_IGNORES, null)?.split(",")?.mapNotNull { it.toIntOrNull(16) }?.filter { it in 1..0xFFFF } ?: emptyList()

    private fun loadPairedPod(): BtrxDeskPodModel.PairedPod? {
        val parts = prefs().getString(KEY_PAIRED, null)?.split(",") ?: return null
        if (parts.size != 4) return null
        return runCatching {
            val v = parts.map { it.toLong(16) }
            BtrxDeskPodModel.PairedPod(v[0], v[1], v[2], v[3])
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun Intent.usbDevice(): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else getParcelableExtra(UsbManager.EXTRA_DEVICE)

    internal fun deviceFrom(intent: Intent): UsbDevice? = intent.usbDevice()
}
