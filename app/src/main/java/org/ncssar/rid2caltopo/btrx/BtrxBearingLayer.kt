package org.ncssar.rid2caltopo.btrx

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** Fade and rotation-confirmation settings (spec 2.4, RC-29): Developer Tools > BTRX, saved in the app config. */
data class BtrxBearingSettings(
    val fadeTotalS: Float = DEFAULT_TOTAL_S,
    val fadeShapeP: Float = DEFAULT_SHAPE_P,
    /** How long an old address must stay silent before a rotation takes its identity. Seconds. */
    val linkConfirmS: Float = DEFAULT_LINK_CONFIRM_S,
) {
    val fadeMinutes: Int get() = (fadeTotalS / 60f).roundToInt()

    fun clamped() = BtrxBearingSettings(
        fadeTotalS.coerceIn(MIN_TOTAL_S, MAX_TOTAL_S),
        fadeShapeP.coerceIn(MIN_SHAPE_P, MAX_SHAPE_P),
        snapLinkConfirmS(linkConfirmS),
    )

    companion object {
        /** Slider range and defaults of the UI (Ken: 1-30 min, default 10; p 1-4, linear). */
        const val MIN_TOTAL_S = 60f
        const val MAX_TOTAL_S = 1800f
        const val DEFAULT_TOTAL_S = 600f
        const val MIN_SHAPE_P = 1f
        const val MAX_SHAPE_P = 4f
        const val DEFAULT_SHAPE_P = 1f
        /** Rotation confirmation window: 10..120 s, step 5, default 20 (RC-29). */
        const val MIN_LINK_CONFIRM_S = 10f
        const val MAX_LINK_CONFIRM_S = 120f
        const val DEFAULT_LINK_CONFIRM_S = 20f
        const val LINK_CONFIRM_STEP_S = 5f

        /**
         * Nearest 5 s, then clamped to 10..120. Midpoints (12.5, 17.5, …) round to the
         * higher step. A non-finite value is the default.
         */
        fun snapLinkConfirmS(seconds: Float): Float {
            if (!seconds.isFinite()) return DEFAULT_LINK_CONFIRM_S
            val snapped = (seconds / LINK_CONFIRM_STEP_S).roundToInt() * LINK_CONFIRM_STEP_S
            return snapped.coerceIn(MIN_LINK_CONFIRM_S, MAX_LINK_CONFIRM_S)
        }

        /** Only when the native library is missing: weight 1 - (a/N)^p is 0.5 at N * 0.5^(1/p). */
        fun halfStrengthFallbackS(totalS: Float, shapeP: Float): Float = totalS * 0.5f.pow(1f / shapeP)

        /** "m:ss". */
        fun minSec(seconds: Float): String {
            val s = seconds.roundToInt().coerceAtLeast(0)
            return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
        }

        fun shapeLabel(p: Float): String = when {
            p < 1.05f -> "Linear"
            p > 3.95f -> "Accelerating"
            else -> String.format(Locale.US, "p = %.1f", p)
        }
    }
}

data class BtrxBearingEstimate(
    val lat: Double, val lon: Double,
    val axisMajor1sM: Float, val axisMinor1sM: Float, val axisMajorDeg: Float,
    val ambiguous: Boolean, val secondLat: Double, val secondLon: Double, val secondMass: Float,
) {
    /** 2 sigma long axis, the "± m" of the label. */
    val plusMinus2sM: Float get() = 2f * axisMajor1sM
}

data class BtrxBearingRay(
    val apexLat: Double, val apexLon: Double, val centreTrueDeg: Float, val halfWidthDeg: Float,
    /** Wedge length: the RSSI range estimate times a margin, up to the 400 m footprint. */
    val lengthM: Float, val mirrorTrueDeg: Float?, val tUs: Long,
    /** Front and back about equally likely: draw both lobes alike (centre = the front one). */
    val ambiguous: Boolean = false,
    /** RSSI slant range estimate, null when unknown. */
    val rangeM: Float? = null,
)

/** Strength trail point of the focused source: drone position and strongest-patch RSSI. */
data class BtrxBearingTrailPoint(val lat: Double, val lon: Double, val rssiDbm: Int)

data class BtrxBearingSource(
    val index: Int,
    val key: Long,
    val shortId: String,
    val provisional: Boolean,
    val devClass: Int,
    /** 0xRRGGBB. */
    val rgb: Int,
    val flags: Int,
    val firstHeardUs: Long,
    val lastHeardUs: Long,
    val reportsIn: Int,
    val reportsUsed: Int,
    val reportsInWindow: Int,
    val peakAlpha: Float,
    val estimate: BtrxBearingEstimate?,
    val latestRay: BtrxBearingRay?,
    /** The Drone Pod's src_id in the latest report of this source (0 = none). Opaque 16-bit key. */
    val srcId: Int = 0,
    /** Build 0x0106+: seen only as an extra so far, keyed by its stable src_id. */
    val srcKeyed: Boolean = false,
    /** Strongest-patch mean RSSI of the latest report / strongest in the fade window; null = none. */
    val lastRssiDbm: Int? = null,
    val maxRssiDbm: Int? = null,
    /** "Strongest here": where the drone heard it strongest (fade window). */
    val strongestLat: Double? = null,
    val strongestLon: Double? = null,
    /** Label point inside the shaded area. */
    val labelLat: Double? = null,
    val labelLon: Double? = null,
    /** Estimate valid and tight (2 sigma <= 30 m): drawn as a distinct "pinned" marker. */
    val pinned: Boolean = false,
    /** Bluetooth SIG company id from the Drone Pod (0 = unknown). */
    val companyId: Int = 0,
    /** A focus (source, class or maker) is active and this source is in it. */
    val focusMatch: Boolean = false,
    /** ABI 4: company id used for the display name (0 unknown). */
    val make: Int = 0,
    val modelKind: Int = 0,
    val model: Int = 0,
    val addrType: Int = 0xFF,
    val instance: Int = 0,
    val linkState: Int = BtrxIdentText.LINK_NONE,
    val linkConfidence: Float = 0f,
    val logicalId: Int = 0,
    val logicalReportsInWindow: Int = 0,
    /** Resolved company short name from the bundled table, or null. */
    val makeName: String? = null,
    /** Fade-weighted evidence (ABI 6). The direction cue's "need ~k more reports" uses it. */
    val effectiveReports: Float = 0f,
    /** RC-30 short label: advertised name, else the make/model rule, unique for this snapshot. */
    val shortLabel: String = "",
) {
    val muted: Boolean get() = flags and BtrxBearingNative.SRC_MUTED != 0
    val ignored: Boolean get() = flags and BtrxBearingNative.SRC_IGNORED != 0
    /** "Not mine": the suggestion was cleared. Not an own-aircraft mute. */
    val ownCleared: Boolean get() = flags and BtrxBearingNative.SRC_OWN_CLEARED != 0
    /** The layer suggests "Own aircraft": strong while the drone moved. Estimate hidden until decided. */
    val ownSuspect: Boolean get() = flags and BtrxBearingNative.SRC_OWN_SUSPECT != 0
    val className: String get() = BtrxBearingText.className(devClass)
    /** Strong at the launch point before takeoff (Nov 20); muted by the layer while launch auto mute is on. */
    val launch: Boolean get() = flags and BtrxBearingNative.SRC_LAUNCH != 0
    /** Short maker name, "0x1234" when not in [BtrxMakers], null when unknown. */
    val maker: String? get() = BtrxMakers.maker(companyId)
    /** Map / panel name: make/model-instance, never from the address. */
    val displayName: String get() = BtrxIdentText.formatName(
        make, modelKind, model, instance, linkState == BtrxIdentText.LINK_TENTATIVE, makeName,
        srcId, shortId.ifEmpty { null },
    )
    val superseded: Boolean get() = linkState == BtrxIdentText.LINK_SUPERSEDED
    /** Chip, dialog, banner and log name. [shortLabel] once the layer has stamped it. */
    val uiName: String get() = shortLabel.ifEmpty { displayName }
}

data class BtrxBearingLag(val count: Int, val p50Ms: Int, val p90Ms: Int, val p99Ms: Int, val maxMs: Int, val lateDrops: Int)

data class BtrxBearingStats(
    val reportsIn: Int, val entriesIn: Int, val used: Int, val gated: Int, val noHeading: Int, val noPosition: Int,
    val lateDropped: Int, val ringDropped: Int, val bucketsExpiredEarly: Int, val ignored: Int, val backlogHistory: Int,
    val steerTruncated: Int, val extrasUnresolved: Int, val provisionalMerges: Int,
    val deskLostKnown: Boolean, val deskLost: Long, val deskLostSinceConnect: Long, val podALost: Long,
    val tilesInUse: Int, val tilesTotal: Int, val fadeTotalS: Float, val fadeShapeP: Float,
    val podOffsetMs: Int, val podOffsetErrMs: Int, val offsetSource: Int, val podSession: Long, val displayLagMs: Int,
    /** By btrx_bearing_stage_t. */
    val lag: List<BtrxBearingLag>,
    /** ABI 6: IMU-ok reports whose roll was saturated or implausible. Default so fakes still compile. */
    val rollImplausible: Int = 0,
    /** ABI 6: the roll-trust window is at or above the distrust fraction. */
    val rollDistrusted: Boolean = false,
)

class BtrxBearingSnapshot(
    val seq: Long, val tUs: Long, val width: Int, val height: Int,
    val north: Double, val south: Double, val east: Double, val west: Double,
    /** width * height * 4, premultiplied RGBA, row 0 north (Bitmap.Config.ARGB_8888 byte order). */
    val rgba: ByteArray,
    val sources: List<BtrxBearingSource>,
    val stats: BtrxBearingStats,
    /** Focused source key, 0 = none. */
    val focusKey: Long = 0L,
    /** Fine layer (2.5 m cells; reports while low and slow, or strong), drawn over [rgba]. */
    val fine: BtrxBearingFine? = null,
    /** Strength trail of the focused source, oldest first. */
    val trail: List<BtrxBearingTrailPoint> = emptyList(),
    /** Focus filter in effect (Nov 20): by class bits and/or maker, the others hidden or dimmed. */
    val focusFilter: BtrxBearingFocusFilter = BtrxBearingFocusFilter(),
    /** A focus (key or filter) is active: [BtrxBearingSource.focusMatch] says who is in it. */
    val focusActive: Boolean = focusKey != 0L,
    /** C snapshot launch point. Null when the engine has none. Wrapper-only; ABI 8 unchanged. */
    val launchLat: Double? = null,
    val launchLon: Double? = null,
)

class BtrxBearingFine(
    val cells: Int, val north: Double, val south: Double, val east: Double, val west: Double,
    /** cells * cells * 4, premultiplied RGBA, row 0 north. */
    val rgba: ByteArray,
)

/**
 * Why the layer draws nothing (field test, Nov 13): [line] is the short map status, null
 * while shading is on screen; [stats] are the library counters (also before the first
 * snapshot, when no drone pose exists yet).
 */
data class BtrxBearingStatus(val line: String?, val stats: BtrxBearingStats?)

/** Inputs of [BtrxBearingText.statusLine], the same on the iPad. Ages in seconds, null = never. */
data class BtrxBearingStatusInput(
    val stats: BtrxBearingStats?,
    val designator: String?,
    val liveStreams: Int,
    val steerAgeS: Float?,
    val yawAgeS: Float?,
    val positionAgeS: Float?,
    /** Unmuted shading is on screen. */
    val drawing: Boolean,
    /** Shading exists but every source with it is hidden (muted or ignored). */
    val allHidden: Boolean,
    /** Pod-mute warnings appended to the line (RC-30). */
    val notices: List<String> = emptyList(),
    /** Freshest mount calibration, for the roll sentence (RC-32). Null when unknown. */
    val mountCalibrated: Boolean? = null,
    /** In flight by the AGL rule (RC-32). */
    val airborne: Boolean = false,
)

/**
 * Android boundary of the BTRX bearing layer (spec sections 3 and 7): owns the native
 * handle, stamps and pushes inputs, drives `tick` from the BTRX worker every 200 ms,
 * schedules TIME_PING, and publishes snapshots for the map overlay. Same surface as the
 * iPad's BtrxBearingLayer.swift. Developer Tools only; nothing goes to CalTopo.
 *
 * Threads: [start], [stop], [onFrame], [onConnected] and [tick] run on the BTRX worker.
 * [onYaw] (SEI thread), [onPosition] (RID thread) and [setMuted]/[sourcesAt] (UI) are
 * O(1) or a few microseconds and never wait on grid work.
 */
class BtrxBearingLayer(
    private val engine: BtrxBearingEngine,
    /** Host monotonic clock, microseconds (SystemClock.elapsedRealtimeNanos() / 1000). */
    private val monoUs: () -> Long,
    private val wallMs: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
    /** BBv1/BBLAG/BBRND lines (lag trace on), to the session log. */
    private val traceLog: (String) -> Unit = {},
    private val incidentKey: () -> ByteArray = { ByteArray(16).also { SecureRandom().nextBytes(it) } },
) {
    private val handleLock = ReentrantReadWriteLock()
    @Volatile private var handle = 0L
    @Volatile private var lagTrace = false
    /** Last confirmation window written to the log, so a slider release at the same value logs once. */
    private var loggedLinkConfirmS: Float? = null
    @Volatile var steeringDesignator: String? = null

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()
    private val _snapshot = MutableStateFlow<BtrxBearingSnapshot?>(null)
    val snapshot: StateFlow<BtrxBearingSnapshot?> = _snapshot.asStateFlow()
    @Volatile var lastError: String? = null
        private set
    private val _status = MutableStateFlow<BtrxBearingStatus?>(null)
    /** Map status line and counters, refreshed about once a second while the layer is on. */
    val status: StateFlow<BtrxBearingStatus?> = _status.asStateFlow()
    /** Live (non-playback) stream count, for the status line (worker, each tick). */
    @Volatile var liveStreamCount = 0
    /** Freshest mount bit, written by the manager when it builds readiness (RC-32). */
    @Volatile var statusMountCalibrated: Boolean? = null

    // Host times (us) of the last STEER from the paired pod, yaw and position accepted; 0 = never.
    @Volatile private var lastSteerUs = 0L
    @Volatile private var lastYawUs = 0L
    @Volatile private var lastPositionUs = 0L
    private var nextStatusUs = 0L
    private val statsBuf = DoubleArray(BtrxBearingNative.STATS_SIZE)

    private val aglByDesignator = ConcurrentHashMap<String, Pair<Float, Long>>()
    private val aglWallByDesignator = ConcurrentHashMap<String, Pair<Float, Long>>()
    private val airborneTracker = BtrxAirborne()
    /** True while the AGL rule says the aircraft is airborne (RC-32). */
    val airborne: Boolean get() = airborneTracker.current(wallMs())
    private val attLock = Any()
    private var attStream: String? = null
    private var lastAttLogMs: Long? = null
    private var gimbalPitchDeg: Double? = null
    private var gimbalRollDeg: Double? = null

    private data class PodAtt(
        val roll: Double, val pitch: Double, val atMs: Long, val sat: Boolean, val gated: Boolean,
    )
    @Volatile private var podAtt: PodAtt? = null
    /** Last ATT_OK roll and pitch. Shared with the steering sample built from the same report. */
    private val attitudeHold = BtrxAttitudeHold()

    // Snapshot copy buffers (worker only) and the lock that keeps sourcesAt's indexes and
    // the published Kotlin snapshot the same snapshot.
    private val snapLock = Any()
    private var rgbaBuffer: ByteBuffer? = null
    private var fineBuffer: ByteBuffer? = null
    private val trailBuf = DoubleArray(3 * BtrxBearingNative.TRAIL_MAX)
    private val keys = LongArray(BtrxBearingNative.MAX_SOURCES)
    private val shortIds = ByteArray(8 * BtrxBearingNative.MAX_SOURCES)
    private val meta = DoubleArray(BtrxBearingNative.META_SIZE)
    private val healthOut = LongArray(4)

    // TIME_PING (spec 3.2): every 30 s, plus a burst of 3 at start, pod restart and reconnect.
    private var pingSeq = 0
    private val pingT1Us = LongArray(256)
    private val pingT1Ms = LongArray(256) { -1L }
    /** Last TIME_PONG pps_ok bit, so a change (and the first 1) logs once. */
    private var ppsOkSeen = false
    private var ppsOkLatched = false
    private var burstLeft = 0
    private var nextPingUs = Long.MAX_VALUE
    private var lastPodSession = -1L
    private var lastRenderedSeq = -1L

    val isRunning: Boolean get() = handle != 0L

    /** Worker. Creates the native layer; false (and [lastError]) if the library is missing or create fails. */
    fun start(settings: BtrxBearingSettings, trace: Boolean, linkUp: Boolean): Boolean {
        if (handle != 0L) return true
        if (!engine.available) {
            lastError = "The bearing layer library is not in this build."
            log("bearing: library unavailable; layer stays off")
            return false
        }
        val s = settings.clamped()
        val h = engine.create(incidentKey(), s.fadeTotalS, s.fadeShapeP, trace)
        if (h == 0L) {
            lastError = "The bearing layer could not start."
            log("bearing: create failed; layer stays off")
            return false
        }
        // JNI create keeps the C default. Apply a saved window before the first tick.
        val confirmOk = engine.setLinkConfirm(h, s.linkConfirmS) >= 0
        lastError = null
        lagTrace = trace
        stableSrcIds = false
        podBuildEvidence.reset()
        handleLock.write { handle = h }
        rgbaBuffer = null
        attitudeHold.reset()
        podAtt = null
        lastPodSession = -1L
        lastRenderedSeq = -1L
        pingT1Ms.fill(-1L)
        ppsOkSeen = false
        ppsOkLatched = false
        lastSteerUs = 0L; lastYawUs = 0L; lastPositionUs = 0L; nextStatusUs = 0L
        val now = monoUs()
        if (linkUp) engine.noteConnected(h, now)
        startBurst(now)
        _running.value = true
        log("bearing: layer on (fade ${BtrxBearingSettings.minSec(s.fadeTotalS)}, p ${"%.1f".format(Locale.US, s.fadeShapeP)}${if (trace) ", lag trace" else ""})")
        if (confirmOk) logLinkConfirm(s.linkConfirmS, force = true)
        if (trace) traceLog("BBv1 F $now ${s.fadeTotalS} ${s.fadeShapeP}")
        return true
    }

    /** Worker. Destroys the native layer and clears the overlay. */
    fun stop() {
        val h = handle
        if (h == 0L) return
        handleLock.write { handle = 0L }
        attitudeHold.reset()
        podAtt = null
        deviceInfo.clear()
        engine.destroy(h)
        synchronized(snapLock) { _snapshot.value = null }
        _status.value = null
        _running.value = false
        burstLeft = 0
        nextPingUs = Long.MAX_VALUE
        ppsOkSeen = false
        ppsOkLatched = false
        log("bearing: layer off")
    }

    private inline fun <T> withHandle(default: T, block: (Long) -> T): T = handleLock.read {
        val h = handle
        if (h == 0L) default else block(h)
    }

    private fun startBurst(nowUs: Long) {
        burstLeft = PING_BURST
        nextPingUs = nowUs
    }

    /** Host time of a wall-clock stamp taken [wallStampMs]; never in the future, at most [maxBackMs] back. */
    private fun hostUsOfWall(wallStampMs: Long, nowUs: Long, maxBackMs: Long): Long {
        val back = (wallMs() - wallStampMs).coerceIn(0L, maxBackMs)
        return nowUs - back * 1000L
    }

    // ---- inputs ----

    /** Ignore is on: source reports are counted and not pushed into the engine. */
    private val ignoringReports: Boolean
        get() = BtrxRc35.mapCueMode == BtrxRc35.ListenMode.IGNORE

    /** One dropped src id. The manager logs every 16th. Worker. */
    var onListenDrop: ((Int) -> Unit)? = null

    /** True after DJI yaw or a position fix for the marked aircraft. */
    @Volatile var djiTelemetry: Boolean = false
        private set

    /**
     * How a user "Own aircraft" answer is stored. [BtrxOwnIgnore.Path.LOCAL_MUTE] is an op 1 mute.
     * [BtrxOwnIgnore.Path.SAVED_IGNORE] records the src id for op 3. [BtrxOwnIgnore.Path.POD_LEARNED]
     * sends nothing: HEALTH exclude bit 0x10 is already set. A DJI name alone does not take this path.
     */
    var djiOwnPath: () -> BtrxOwnIgnore.Path = { BtrxOwnIgnore.Path.LOCAL_MUTE }

    private val detect2Rays = BtrxDetect2Rays()
    /** Latest engine clock, copied with stats. 0 = no offset yet. */
    private var clockSource = 0
    private var clockOffsetMs = 0
    private var clockErrMs = 0

    private fun rememberClock(st: BtrxBearingStats) {
        clockSource = st.offsetSource
        clockOffsetMs = st.podOffsetMs
        clockErrMs = st.podOffsetErrMs
    }
    private fun dropSrc(srcId: Int) {
        if (srcId != 0) onListenDrop?.invoke(srcId)
    }

    /**
     * Worker (from BtrxClient.Listener.onFrame). [fromPairedPod]: from the paired Drone
     * Pod's node; [fromDeskPod]: the Desk Pod's own frame (its HEALTH). SRC_REPORT,
     * NEW_SIGNAL, TIME_PONG and HEALTH. Retired frames are not forwarded here.
     */
    fun onFrame(frame: P.Frame, meta: BtrxClient.RadioMeta, fromPairedPod: Boolean, fromDeskPod: Boolean) {
        if (handle == 0L) return
        val now = monoUs()
        val arrivalUs = hostUsOfWall(meta.arrivalMs, now, MAX_ARRIVAL_BACK_MS)
        when (frame.type) {
            P.SRC_REPORT -> if (fromPairedPod) {
                podBuildEvidence.onSrcReportOrNewSignal(wallMs())
                onSrcReport(frame, meta, arrivalUs, now)
            }
            P.NEW_SIGNAL -> if (fromPairedPod) {
                podBuildEvidence.onSrcReportOrNewSignal(wallMs())
                onNewSignal(frame, arrivalUs, meta.backlog)
            }
            P.TIME_PONG -> if (fromPairedPod) onPong(frame.payload, arrivalUs)
            P.HEALTH -> if (fromPairedPod || fromDeskPod) withHandle(Unit) { h ->
                if (fromPairedPod && frame.payload.size >= 6) {
                    val build = P.u16(frame.payload, 4)
                    droneBuild = build
                    val stable = build >= P.BUILD_STABLE_IDS && build < P.BUILD_SRC_REPORT
                    applyStableIds(h, stable)
                    podBuildEvidence.onHealth(build, wallMs())
                }
                val st = engine.pushHealth(h, arrivalUs, frame.payload, healthOut)
                if (st >= 0 && lagTrace) {
                    val lost = if (healthOut[2] != 0L) healthOut[3].toString() else "unknown"
                    traceLog("BBv1 H $arrivalUs ${healthOut[0]} ${healthOut[1]} $lost")
                }
            }
        }
    }

    private val podBuildEvidence = BtrxPodBuild()

    /** Fresh paired-pod evidence is [BtrxPodBuild.Status.Old]. Not a latch. */
    val firmwareTooOld: Boolean
        get() = podBuildEvidence.tooOld(wallMs())

    private var droneBuild: Int? = null
    private var lastTMs: Long? = null
    private var lastRseq: Int? = null
    private var prevLost: Int? = null
    @Volatile var reportUnsent = 0
        private set
    @Volatile var reportLost = 0
        private set
    @Volatile var reportMissed = 0
        private set
    @Volatile var sawSrcReport = false
        private set
    private val signals = BtrxSignalBook()
    private val srcTarget = BtrxSrcTarget()
    private val unmappedIds = IntArray(40)
    private val unmappedCount = IntArray(1)
    var onPodRestart: (() -> Unit)? = null
    var onSrcSample: ((BtrxSteerSample, BtrxRc37Wire.SrcReport, Long) -> Unit)? = null
    /** A live NEW_SIGNAL src id. Pinpoint's temporary mute uses it. Null RSSI. */
    var onFreshSrcId: ((Int) -> Unit)? = null
    /** Live (not backlog) NEW_SIGNAL entries, for the targeted Query Details result. */
    var onDevInfoResult: ((List<BtrxRc37Wire.NewSignalEntry>) -> Unit)? = null
    /** Pinpoint state for the open source, and any BBPIN lines due. The manager logs them. */
    val pinpoint = BtrxPinpoint.Session()
    /** User mutes and the Pinpoint temp set. Read on the BTRX worker before a snapshot copy. */
    var muteContext: () -> BtrxRc476.MuteContext = { BtrxRc476.MuteContext() }
    private val continuity = BtrxRc476.Book()
    /** Carry counts for the live keys, replaced after each continuity pass. Read from the UI. */
    @Volatile private var addressChangeByKey: Map<Long, Int> = emptyMap()
    private var pendingContinuity: BtrxRc476.Step? = null

    /** The continuity step from the latest snapshot, if it logged or merged. Cleared on read. */
    fun takeContinuity(): BtrxRc476.Step? {
        val step = pendingContinuity
        pendingContinuity = null
        return step
    }
    var onReportFed: ((BtrxPinpoint.View?, List<String>) -> Unit)? = null
    /**
     * Fingerprint link: send this op for the new src id. Op 1 is a user mute, op 3 is own
     * aircraft. Ignore is not delivered here.
     */
    var onDeviceLink: ((Int, Int) -> Unit)? = null
    /** Fingerprint match even when the old id has no Decision. newId, oldId. */
    var onFingerprintLink: ((Int, Int) -> Unit)? = null
    var onSrcRemapped: ((Int) -> Unit)? = null
    /** Pre-takeoff RSSI while ListenMode is IGNORE (feedPinpoint still runs). */
    var onGroundRssi: ((Int, Int) -> Unit)? = null
    /** Sends SIGNAL_ACK (op, pairs). True when it went out. */
    var sendSignalAck: (Int, List<BtrxRc37Wire.SignalPair>) -> Boolean = { _, _ -> false }

    private val backlogBurst = BtrxBacklogBurst()

    /** Log the connect backlog once, when the queued SRC_REPORT burst ends. */
    fun finishBacklog() {
        backlogBurst.finish()?.let { log(it) }
    }

    private fun onSrcReport(frame: P.Frame, meta: BtrxClient.RadioMeta, arrivalUs: Long, nowUs: Long) {
        val parsed = runCatching { P.parseSrcReport(frame.payload) }.getOrNull() ?: return
        if (meta.backlog) backlogBurst.note(parsed.tMs.toLong(), parsed.records.size)
        else finishBacklog()
        if (!meta.backlog) lastSteerUs = nowUs
        sawSrcReport = true
        reportUnsent = parsed.unsent
        val prev = prevLost
        if (prev != null) reportLost += (parsed.lost - prev) and 0xFF
        prevLost = parsed.lost
        val wentBack = lastTMs?.let { parsed.tMs < it } == true
        if (wentBack) {
            podBuildEvidence.reset()
            podBuildEvidence.onSrcReportOrNewSignal(wallMs())
            lastTMs = parsed.tMs
            lastRseq = null
            signals.clear()
            srcTarget.reset()
            attitudeHold.reset()
            pinpoint.onPodRestart()
            ownOp3.clear()
            appIgnored.clear()
            withHandle(Unit) { engine.signalUnmapAll(it) }
            onPodRestart?.invoke()
        } else lastTMs = parsed.tMs
        if (parsed.n > 0) {
            val prevSeq = lastRseq
            if (prevSeq != null) {
                val gap = (parsed.rseq - prevSeq - 1) and 0xFF
                if (gap in 1..50) reportMissed += gap
            }
            lastRseq = parsed.rseq
        }
        if (parsed.stbdGap) log("SRC_REPORT stbd_gap: starboard readings thin")
        if (!meta.backlog) {
            val shown = attitudeHold.apply(parsed, meta.arrivalMs, parsed.tMs)
            podAtt = PodAtt(
                shown.rollX2 / 2.0,
                shown.pitchX2 / 2.0,
                shown.arrivalMs,
                shown.rollX2 == 127 || shown.rollX2 == -128,
                false,
            )
        }
        feedPinpoint(parsed, live = !meta.backlog)
        if (ignoringReports) {
            for (r in parsed.records) dropSrc(r.srcId)
            return
        }
        val target = pickTarget(parsed)
        withHandle(Unit) { h ->
            val st = engine.pushSrcReport(h, frame.payload, arrivalUs, nowUs, meta.backlog, target, unmappedIds, unmappedCount)
            if (st < 0 && st != E_LATE) log("bearing: SRC_REPORT not used (status $st)")
            val n = unmappedCount[0].coerceIn(0, unmappedIds.size)
            if (n > 0) {
                val ids = (0 until n).map { unmappedIds[it] }
                val chunks = signals.needFull(ids, wallMs(), P.maxSignalAckPairs(1))
                for (chunk in chunks) {
                    if (sendSignalAck(P.SACK_NEED, chunk)) signals.noteAsked(chunk, wallMs())
                }
            }
        }
        if (!meta.backlog) {
            onSrcSample?.invoke(
                BtrxSteerSample.fromReport(parsed, target, attitudeHold, meta.arrivalMs),
                parsed, meta.arrivalMs,
            )
        }
    }

    /**
     * SRC_REPORT RSSI for pinpoint and the per-side store. Runs in Scan and Ignore, before
     * Ignore drops the report. Mutes do not gate this.
     */
    private fun feedPinpoint(parsed: BtrxRc37Wire.SrcReport, live: Boolean) {
        val now = wallMs()
        if (live) {
            for (rec in parsed.records) {
                if (rec.srcId == 0) continue
                val peak = listOfNotNull(rec.rssiPort, rec.rssiStbd).maxOrNull()
                deviceInfo.updateSignal(rec.srcId, rec.rssiPort, rec.rssiStbd, peak, rec.nPort + rec.nStbd, now, live = true)
                if (peak != null && !airborne) onGroundRssi?.invoke(rec.srcId, peak)
            }
        }
        val fed = pinpoint.ingest(BtrxPinpoint.Report.from(parsed), now, live = live)
        onReportFed?.invoke(if (pinpoint.isOpen) fed.view else null, fed.logs)
    }

    private fun pickTarget(parsed: BtrxRc37Wire.SrcReport): Int {
        if (ignoringReports) return 0
        val answers = _ownAnswers.value
        val known = _snapshot.value?.sources.orEmpty()
        val cands = ArrayList<BtrxSrcTarget.Cand>()
        for (r in parsed.records) {
            if (r.age == 255) continue
            val best = BtrxSrcTarget.bestRssi(r.rssiPort, r.rssiStbd) ?: continue
            if (signals.mapping(r.srcId) == null) continue
            val carried = signals.decision(r.srcId)
            if (carried != null && (carried.muted || carried.ignored || carried.own)) continue
            val rows = known.filter { it.srcId == r.srcId }
            val excluded = rows.any { s ->
                s.ignored || s.muted || s.superseded || (s.ownSuspect && s.muted) ||
                    (answers.answered(s) && !s.ownCleared)
            }
            if (excluded) continue
            cands += BtrxSrcTarget.Cand(r.srcId, best, r.readingMs(parsed.tMs))
        }
        val focused = _snapshot.value?.sources?.firstOrNull { it.key == _snapshot.value?.focusKey && it.key != 0L }?.srcId ?: 0
        return srcTarget.pick(cands, focused, parsed.tMs)
    }

    private fun onNewSignal(frame: P.Frame, arrivalUs: Long, backlog: Boolean) {
        val parsed = runCatching { P.parseNewSignal(frame.payload) }.getOrNull() ?: return
        val nowMs = wallMs()
        refreshSignalDecisions()
        val result = signals.onNewSignal(parsed, nowMs)
        log(result.log)
        if (!backlog) onDevInfoResult?.invoke(parsed.entries)
        if (!backlog) {
            for (e in parsed.entries) if (e.srcId != 0) onFreshSrcId?.invoke(e.srcId)
        }
        for (id in result.remapped) {
            log("BBSIG id=0x%04x remapped: old address gone, per-id state cleared".format(id))
            BtrxRc35.EllipseBook.drop(id)
            deviceInfo.drop(id)
            onSrcRemapped?.invoke(id)
        }
        for (link in result.links) {
            log("BBLINK devinfo id=0x%04x same device as id=0x%04x".format(link.newId, link.oldId))
            if (link.decision.muted) userMutedSrc.add(link.newId)
            if (link.decision.own) ownOp3.add(link.newId)
            if (link.decision.ignored) appIgnored.add(link.newId)
            for (op in link.decision.wireOps()) onDeviceLink?.invoke(op, link.newId)
        }
        for ((newId, oldId) in result.fingerprintLinks) onFingerprintLink?.invoke(newId, oldId)
        withHandle(Unit) { h ->
            for (e in parsed.entries) engine.signalMap(h, e.srcId, e.mac, e.addrType)
            for (e in parsed.entries) {
                if (!e.full) continue
                val ad = engine.advertFromAd(e.adv ?: ByteArray(0), e.rsp ?: ByteArray(0), e.infoHash)
                // Build 493: one diagnostic line per full record (no coordinates).
                log("BBSIGFULL src=0x%04x company=0x%04x adv=%s rsp=%s".format(
                    java.util.Locale.US, e.srcId, ad.companyId, hexBytes(e.adv), hexBytes(e.rsp)))
                engine.pushAdvert(
                    h, arrivalUs, 0, 0, e.mac, e.addrType, 0, ad.companyId, ad.uuid16, ad.mfg, ad.fpHash,
                    P.RSSI_NOT_HEARD, P.RSSI_NOT_HEARD, ad.name, ad.nameShortened,
                )
                val info = BtrxDeviceInfoParser.parse(e.adv ?: ByteArray(0), e.rsp ?: ByteArray(0)).let { parsedInfo ->
                    // GATT Device Information strings from NEW_SIGNAL TLVs 0x11..0x15 (same as iOS).
                    if (!e.hasDevInfoTags) parsedInfo else parsedInfo.copy(
                        manufacturerName = e.manufacturer ?: parsedInfo.manufacturerName,
                        modelNumber = e.model ?: parsedInfo.modelNumber,
                        serialNumber = e.serial ?: parsedInfo.serialNumber,
                        firmwareRevision = e.firmware ?: parsedInfo.firmwareRevision,
                        hardwareRevision = e.hardware ?: parsedInfo.hardwareRevision,
                    )
                }
                if (!backlog && deviceInfo.update(e.srcId, info, nowMs)) {
                    log(BtrxDeviceInfoText.logLine(e.srcId, info))
                }
            }
        }
        if (result.have.isNotEmpty()) sendSignalAck(P.SACK_HAVE, result.have)
    }

    private val deviceInfo = BtrxDeviceInfoStore()
    private var pairedIdentity = 0L to 0L
    private var mismatchLogMs = 0L
    /** Src ids whose own-aircraft ignore was sent as STEER_MUTE op 3. */
    private val ownOp3 = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
    fun ownSrcIds(): Set<Int> = ownOp3.toSet()
    fun signalMapping(srcId: Int): BtrxSignalBook.Addr? = signals.mapping(srcId)
    /** Src ids the user ignored in the app. Not sent to the pod. */
    private val appIgnored = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    /** The paired Drone Pod changed, or there is none: drop cached addresses. */
    fun notePairedPod(node: Long, podId: Long) {
        val next = node to podId
        if (next == pairedIdentity) return
        pairedIdentity = next
        podBuildEvidence.reset()
        deviceInfo.clear()
        ownOp3.clear()
        appIgnored.clear()
    }

    /** Desk Pod sent STEER_MUTE op 3 for this src id (own aircraft, not a bulk ignore). */
    fun noteOwnOp3(srcId: Int) {
        if (srcId != 0) ownOp3.add(srcId)
    }

    private fun applyCarriedIgnores(snap: BtrxBearingSnapshot) {
        for (s in snap.sources) {
            val d = signals.decision(s.srcId) ?: continue
            if (d.ignored && !s.ignored) setIgnored(s.key, true)
        }
    }

    /**
     * Build 492: Focus on a muted source unmutes it, so the focused source is drawn.
     * A session-muted source (Nearby "Mute", "Mute all except this") is released as well.
     */
    private fun unmuteForFocus(key: Long) {
        val src = _snapshot.value?.sources?.firstOrNull { it.key == key } ?: return
        if (src.muted) setMuted(listOf(key), false)
        if (src.key in sessionMutedKeys) sessionUnmute?.invoke(src)
    }

    /** Build 492: set by BtrxManager; drops the source's session mute rows. */
    @Volatile var sessionUnmute: ((BtrxBearingSource) -> Unit)? = null

    /**
     * Build 492: no ignore in the UI. Any source the app ignored (own aircraft, "Ignore all except this",
     * a carried decision) becomes a reversible mute, so it shows again, muted, and can be unmuted.
     * Returns [snap] with those flags changed, so the published snapshot is already migrated.
     */
    private fun migrateIgnoresToMutes(snap: BtrxBearingSnapshot): BtrxBearingSnapshot {
        // Session mutes also set SRC_IGNORED in the engine; they are reversible mutes and stay as they are.
        val ignored = snap.sources.filter { (it.ignored && it.key !in rc33Hidden) || (it.srcId != 0 && it.srcId in appIgnored) }
        val plan = BtrxIgnoreMigration.plan(ignored.map { BtrxIgnoreMigration.Source(it.key, it.srcId, ignored = true) })
        if (plan.keys.isEmpty()) return snap
        withHandle(Unit) { h ->
            engine.setSourceFlags(h, plan.keys.toLongArray(), BtrxBearingNative.SRC_MUTED, BtrxBearingNative.SRC_MUTED)
            engine.setSourceFlags(h, plan.keys.toLongArray(), BtrxBearingNative.SRC_IGNORED, 0)
        }
        rememberUserMute(plan.keys, true)
        appIgnored.removeAll(plan.srcIds.toSet())
        ownOp3.removeAll(plan.srcIds.toSet())
        _ignoredByAll.value = emptySet()
        log("BBIGN migrated ${plan.keys.size} ignored source(s) to muted")
        val keys = plan.keys.toHashSet()
        return snap.revised(snap.sources.map {
            if (it.key in keys) it.copy(flags = (it.flags or BtrxBearingNative.SRC_MUTED) and BtrxBearingNative.SRC_IGNORED.inv()) else it
        })
    }

    private fun refreshSignalDecisions() {
        val snap = _snapshot.value ?: return
        for (s in snap.sources) {
            if (s.srcId == 0) continue
            val userMute = s.srcId in userMutedSrc || (s.logicalId != 0 && s.logicalId in userMutedLogical)
            val own = s.srcId in ownOp3
            val ignored = (s.ignored || s.srcId in appIgnored) && !own
            signals.noteDecision(s.srcId, BtrxSignalBook.Decision(userMute, ignored, own))
        }
    }

    /**
     * Name, TX power and appearance for [source], including partners that share its
     * non-zero logical id so a rotation keeps the name. Null when none of them has any.
     */
    fun deviceInfoFor(source: BtrxBearingSource, sources: List<BtrxBearingSource>): BtrxDeviceInfo? =
        deviceInfo.lookupFor(source, sources)

    /** Address carries from the 476 book that landed on [key]. Zero when this device did not continue. */
    fun addressChanges(key: Long): Int = addressChangeByKey[key] ?: 0

    /**
     * Last-known DETECT2 RSSI and hit counts for [source], including rotation partners.
     * Not shown in the UI (the overlay still uses STEER RSSI).
     */
    fun signalFor(source: BtrxBearingSource, sources: List<BtrxBearingSource>): BtrxDeviceSignal? =
        deviceInfo.signalFor(source, sources)

    /**
     * Src ids the signal store or NEW_SIGNAL book has seen, including ones the bearing
     * snapshot no longer lists. The pod mute list is not here; the manager adds that.
     */
    fun seenSignals(): List<BtrxPinpoint.SeenSignal> {
        val out = ArrayList<BtrxPinpoint.SeenSignal>()
        val seen = HashSet<Int>()
        for (row in deviceInfo.known()) {
            if (row.srcId == 0 || !seen.add(row.srcId)) continue
            val book = signals.devInfo(row.srcId)
            val maker = row.info.manufacturerName?.takeIf { it.isNotBlank() }
                ?: book?.manufacturer?.takeIf { it.isNotBlank() }
            out += BtrxPinpoint.SeenSignal(
                srcId = row.srcId,
                name = row.info.name,
                deviceInfoLine = BtrxPinpoint.deviceInfoLine(row.info),
                maker = maker,
                rssiPortDbm = row.rssiPortDbm,
                rssiStbdDbm = row.rssiStbdDbm,
                peakRssiDbm = row.peakRssiDbm,
                hits = row.hits,
                seenMs = row.seenMs,
                appMuted = signals.decision(row.srcId)?.muted == true,
            )
        }
        for (w in signals.watched()) {
            if (w.srcId == 0 || !seen.add(w.srcId)) continue
            val name = listOfNotNull(w.manufacturer, w.model).joinToString(" ").ifBlank { null }
            out += BtrxPinpoint.SeenSignal(
                srcId = w.srcId,
                name = name,
                deviceInfoLine = null,
                maker = w.manufacturer?.takeIf { it.isNotBlank() },
                rssiPortDbm = null,
                rssiStbdDbm = null,
                peakRssiDbm = null,
                hits = null,
                seenMs = 0L,
                appMuted = w.muted,
            )
        }
        return out
    }


    private val companyNameCache = HashMap<Int, String?>()
    private fun cachedCompanyName(id: Int): String? {
        if (id == 0) return null
        return companyNameCache.getOrPut(id) { engine.companyName(id) }
    }

    /** The paired Drone Pod's build decides how extras are keyed (stable src_id from 0x0106). */
    @Volatile var stableSrcIds = false
        private set

    private fun applyStableIds(h: Long, stable: Boolean) {
        if (stable == stableSrcIds) return
        if (engine.setStableSrcIds(h, stable) >= 0) {
            stableSrcIds = stable
            log("bearing: src_id " + if (stable) "stable (build 0x0106+): extras keyed by src_id" else "per pod session (older build)")
        }
    }

    private fun onPong(payload: ByteArray, t4Us: Long) {
        val t = try { P.parseTime(payload) } catch (_: P.PayloadException) { return }
        val i = t.pingSeq and 0xFF
        val sentT1 = pingT1Ms[i]
        if (sentT1 < 0) {
            log("BBCLOCK src=pong ignored reason=unknown_seq src_id=- ping_seq=${t.pingSeq}")
            return
        }
        if (sentT1 != t.t1) {
            log("BBCLOCK src=pong ignored reason=stale src_id=- ping_seq=${t.pingSeq}")
            return
        }
        val t1Us = pingT1Us[i]
        pingT1Ms[i] = -1L
        val rttUs = t4Us - t1Us
        if (rttUs < 0 || rttUs > MAX_PONG_RTT_US) {
            log("BBCLOCK src=pong ignored reason=rtt src_id=- ping_seq=${t.pingSeq}")
            return
        }
        withHandle(Unit) { h -> engine.pushTimeSyncPps(h, t1Us, t.t2, t.t3, t4Us, t.ppsOk, t.ppsX10) }
        val offUs = ((t1Us - t.t2 * 1_000L) + (t4Us - t.t3 * 1_000L)) / 2
        log("BBCLOCK src=pong t1=$t1Us t2=${t.t2} t3=${t.t3} t4=$t4Us rtt_ms=${rttUs / 1_000L} offset_ms=${offUs / 1_000L}")
        val usable = t.ppsOk && t.ppsX10 <= BtrxBearingText.PPS_X10_MAX && rttUs / 2_000L < BtrxBearingText.PPS_MAX_UNCERT_MS
        val changed = (!ppsOkSeen && t.ppsOk) || (ppsOkSeen && t.ppsOk != ppsOkLatched)
        if (changed) {
            log(BtrxBearingText.ppsChangeLog(ppsOkLatched, t.ppsOk, t.ppsX10, t1Us, t4Us, if (usable) "pps" else "pong"))
        }
        ppsOkSeen = true
        ppsOkLatched = t.ppsOk
        if (lagTrace) traceLog("BBv1 S $t1Us ${t.t2} ${t.t3} $t4Us")
    }

    /** Worker: the app (re)connected to the Desk Pod. [clearDisplay] only for a different Desk Pod
     *  (Dec 22 2026): a reconnect to the same Desk Pod keeps the displayed sources, signal book,
     *  pinpoint and ignores. */
    fun onConnected(clearDisplay: Boolean = false) {
        finishBacklog()
        if (clearDisplay) clearDisplayedSession()
        podBuildEvidence.reset()
        if (handle == 0L) return
        val now = monoUs()
        withHandle(Unit) { h -> engine.noteConnected(h, now) }
        startBurst(now)
    }

    private fun hexBytes(b: ByteArray?): String =
        if (b == null || b.isEmpty()) "-" else b.joinToString("") { "%02x".format(java.util.Locale.US, it) }

    /**
     * Drop in-memory sources, the signal book, device-info rows, pinpoint, session mutes,
     * and list order inputs. Paired pod, saved keys, and own-aircraft answers stay.
     * Engine sources clear on the next tick when the layer is running.
     */
    fun clearDisplayedSession() {
        signals.clear()
        deviceInfo.clear()
        srcTarget.reset()
        pinpoint.close()
        appIgnored.clear()
        userMutedKeys.clear()
        userMutedSrc.clear()
        userMutedLogical.clear()
        rc33Hidden.clear()
        _ignoredByAll.value = emptySet()
        BtrxRc35.EllipseBook.clear()
        detect2Rays.clearWindows()
        explicitFocusKey = 0L
        backlogBurst.reset()
        if (handle != 0L) reset()
        // Build 493: also forget the engine's src_id map, so SRC_REPORT ids look unmapped and the
        // existing needFull path asks the pod (SIGNAL_ACK op=need) to resend full NEW_SIGNAL records.
        withHandle(Unit) { engine.signalUnmapAll(it) }
        val published = synchronized(snapLock) {
            val snap = _snapshot.value ?: return@synchronized null
            val cleared = snap.revised(emptyList(), focusKey = 0L, focusActive = false)
            _snapshot.value = cleared
            cleared
        }
        published?.let { onPublished?.invoke(it) }
    }

    /**
     * SEI thread: DJI aircraft yaw, true north ([DjiCameraOrientation.aircraftYawTrueNorthDeg]),
     * for stream [designator] decoded at wall time [decodedAtWallMs]. Only the stream marked
     * "Drone Pod is on this drone" feeds the layer.
     */
    fun onYaw(designator: String, yawTrueDeg: Double, decodedAtWallMs: Long) {
        if (yawTrueDeg.isFinite() && sameDrone(designator)) {
            latestYawTrueDeg = yawTrueDeg
            djiTelemetry = true
        }
        if (handle == 0L || !yawTrueDeg.isFinite() || !sameDrone(designator)) return
        val now = monoUs()
        val t = hostUsOfWall(decodedAtWallMs, now, MAX_YAW_BACK_MS)
        detect2Rays.notePose(t, null, null, yawTrueDeg)
        withHandle(Unit) { h -> engine.pushPose(h, t, now, BtrxBearingNative.POSE_YAW, 0.0, 0.0, 0f, yawTrueDeg.toFloat()) }
        lastYawUs = now
        if (lagTrace) traceLog("BBv1 P $t ${BtrxBearingNative.POSE_YAW} 0 0 0 ${"%.3f".format(Locale.US, yawTrueDeg)} 0 0")
    }

    /**
     * SEI thread: gimbal pitch ([tiltDegrees] / raw tilt) and the tag-4 gimbal-roll word
     * (`attitudeAnglesDeg[1]`, still a full-turn angle). There is no airframe roll or pitch
     * in the DJI SEI. Logs `BBATT` at about 1 Hz for the stream marked on this drone.
     */
    fun onSeiAttitude(designator: String, gimbalPitch: Double?, gimbalRollWord: Double?, decodedAtWallMs: Long) {
        if (!sameDrone(designator)) return
        val stream = designator.trim()
        if (stream.isEmpty()) return
        val lines = synchronized(attLock) {
            if (gimbalPitch != null && gimbalPitch.isFinite()) gimbalPitchDeg = gimbalPitch
            if (gimbalRollWord != null && gimbalRollWord.isFinite()) gimbalRollDeg = BtrxAttLog.gimbalRollSigned(gimbalRollWord)
            val out = ArrayList<String>(2)
            if (attStream != stream) {
                attStream = stream
                lastAttLogMs = null
                out += BtrxAttLog.note(stream)
            }
            val age = BtrxTime.ageMs(decodedAtWallMs, lastAttLogMs)
            val due = lastAttLogMs == null || age == null || age >= 1_000L || decodedAtWallMs < (lastAttLogMs ?: decodedAtWallMs)
            if (due) {
                lastAttLogMs = decodedAtWallMs
                val pod = podAtt
                val key = stream.uppercase()
                val agl = aglWallByDesignator[key]?.let { (metres, at) ->
                    val held = BtrxTime.ageMs(decodedAtWallMs, at)
                    if (held != null && held in 0..60_000L) metres.toDouble() else null
                }
                val trust = _snapshot.value?.stats?.rollDistrusted ?: _status.value?.stats?.rollDistrusted
                out += BtrxAttLog.line(
                    decodedAtWallMs,
                    pod?.roll, pod?.pitch, pod?.let { BtrxTime.ageMs(decodedAtWallMs, it.atMs) },
                    pod?.sat, pod?.gated, trust,
                    gimbalPitchDeg, gimbalRollDeg, agl, stream,
                )
            }
            out
        }
        lines.forEach(log)
    }

    /** Main thread (DroneAltitudeCoordinator): the latest height above ground for [designator]. */
    fun noteAgl(designator: String, aglM: Double?) {
        if (handle == 0L) return
        val key = designator.trim().uppercase()
        if (aglM == null || !aglM.isFinite()) {
            aglByDesignator.remove(key)
            aglWallByDesignator.remove(key)
        } else {
            aglByDesignator[key] = aglM.toFloat() to monoUs()
            aglWallByDesignator[key] = aglM.toFloat() to wallMs()
        }
    }

    /** RID thread: a track point for [designator] with its fix time [fixWallMs] (epoch ms). */
    fun onPosition(designator: String, lat: Double, lon: Double, fixWallMs: Long) {
        if (handle == 0L || !lat.isFinite() || !lon.isFinite() || (lat == 0.0 && lon == 0.0) || !sameDrone(designator)) return
        djiTelemetry = true
        val now = monoUs()
        val t = hostUsOfWall(if (fixWallMs > 0) fixWallMs else wallMs(), now, MAX_POS_BACK_MS)
        var mask = BtrxBearingNative.POSE_POSITION
        val agl = aglByDesignator[designator.trim().uppercase()]?.takeIf { now - it.second <= AGL_MAX_AGE_US }?.first
        if (agl != null) mask = mask or BtrxBearingNative.POSE_AGL
        detect2Rays.notePose(t, lat, lon, null)
        withHandle(Unit) { h -> engine.pushPose(h, t, now, mask, lat, lon, agl ?: 0f, 0f) }
        lastPositionUs = now
        val wall = wallMs()
        airborneTracker.note(wall, wall, agl?.toDouble())
        if (lagTrace) traceLog(BtrxPoseTrace.position(t, mask, lat, lon, agl ?: 0f))
    }

    private fun sameDrone(designator: String): Boolean {
        val chosen = steeringDesignator ?: return false
        return chosen.trim().equals(designator.trim(), ignoreCase = true)
    }

    // ---- work ----

    /**
     * Worker, every 200 ms. Runs the library tick, copies a newly published snapshot,
     * drains the library's log lines, and sends any due TIME_PING through [sendPing]
     * (pingSeq, t1 ms; false when there is no link or paired pod).
     */
    fun tick(sendPing: (Int, Long) -> Boolean) {
        if (handle == 0L) return
        if (pinpoint.isOpen) {
            val fed = pinpoint.poll(wallMs())
            onReportFed?.invoke(fed.view, fed.logs)
        }
        val now = monoUs()
        val r = withHandle(0) { h -> engine.tick(h, now) }
        if (r == 1) copySnapshot()
        if (now >= nextStatusUs) {
            nextStatusUs = now + STATUS_INTERVAL_US
            updateStatus(now)
        }
        withHandle(null) { h -> engine.drainLog(h) }?.let { lines -> lines.split('\n').forEach(traceLog) }
        if (now >= nextPingUs) {
            val seq = pingSeq
            val t1Ms = (now / 1000L) and 0xFFFFFFFFL
            if (sendPing(seq, t1Ms)) {
                pingT1Us[seq] = now
                pingT1Ms[seq] = t1Ms
                pingSeq = (pingSeq + 1) and 0xFF
            }
            // A ping that could not go out is not retried early: the schedule keeps its pace.
            burstLeft = (burstLeft - 1).coerceAtLeast(0)
            nextPingUs = now + if (burstLeft > 0) PING_BURST_SPACING_US else PING_INTERVAL_US
        }
    }

    private fun ageS(t: Long, now: Long): Float? = if (t == 0L) null else (now - t).coerceAtLeast(0L) / 1e6f

    /** Seconds since the last aircraft yaw (DJI SEI camera yaw − 90). Null when none has arrived. */
    fun yawAgeS(nowUs: Long = monoUs()): Float? = ageS(lastYawUs, nowUs)

    /**
     * Seconds since [onYaw] last accepted an SEI yaw and stored it in the host clock.
     * Null when no yaw has been accepted. Same age as [yawAgeS].
     */
    fun headingAgeS(nowUs: Long = monoUs()): Float? = ageS(lastYawUs, nowUs)

    /** Worker, about once a second: the map status line from the stats and the pose feeds. */
    private fun updateStatus(now: Long) {
        val stats = if (withHandle(-1) { h -> engine.copyStats(h, statsBuf) } == 0) decodeStats(statsBuf, 0) else _snapshot.value?.stats
        if (stats != null) rememberClock(stats)
        val snap = _snapshot.value
        val shaded = snap?.sources?.filter { it.peakAlpha > 0f }.orEmpty()
        val drawing = shaded.any { !it.muted && !it.ignored }
        val input = BtrxBearingStatusInput(
            stats = stats, designator = steeringDesignator, liveStreams = liveStreamCount,
            steerAgeS = ageS(lastSteerUs, now), yawAgeS = ageS(lastYawUs, now), positionAgeS = ageS(lastPositionUs, now),
            drawing = drawing, allHidden = shaded.isNotEmpty() && !drawing,
            notices = statusNotices,
            mountCalibrated = statusMountCalibrated, airborne = airborne,
        )
        val next = BtrxBearingStatus(BtrxBearingText.statusLine(input), stats)
        val prev = _status.value
        if (prev?.line != next.line) log("bearing: status ${next.line?.replace('\n', ' ') ?: "drawing"}")
        _status.value = next
    }

    private fun copySnapshot() {
        val buf = rgbaBuffer ?: ByteBuffer.allocateDirect(MAX_RGBA_BYTES).order(ByteOrder.nativeOrder()).also { rgbaBuffer = it }
        val fbuf = fineBuffer ?: ByteBuffer.allocateDirect(FINE_RGBA_BYTES).order(ByteOrder.nativeOrder()).also { fineBuffer = it }
        val mute = muteContext()
        val published = synchronized(snapLock) {
            val n = withHandle(-1) { h -> engine.copySnapshot(h, buf, fbuf, trailBuf, keys, shortIds, meta) }
            if (n < 0) return@synchronized null
            var snap = stampLabels(decode(buf, fbuf, n))
            snap = noteContinuity(snap, mute)
            rememberClock(snap.stats)
            snap = guardFocus(snap)
            logDrawn(snap)
            applyCarriedIgnores(snap)
            snap = migrateIgnoresToMutes(snap)
            noteSearchRays(snap)
            logAppLinks(snap)
            _snapshot.value = snap
            if (lastPodSession >= 0 && snap.stats.podSession != lastPodSession) {
                log("bearing: Drone Pod session ${snap.stats.podSession} (pod restart); TIME_PING burst")
                startBurst(monoUs())
            }
            lastPodSession = snap.stats.podSession
            snap
        }
        published?.let { onPublished?.invoke(it) }
    }

    /** Worker, after each published snapshot: pod-mute sync. Must not do slow work. */
    var onPublished: ((BtrxBearingSnapshot) -> Unit)? = null

    private fun stampLabels(snap: BtrxBearingSnapshot): BtrxBearingSnapshot {
        val names = BtrxSourceLabel.assign(
            snap.sources,
            { BtrxCategory.logLabel(it, deviceInfo.lookupFor(it, snap.sources)) },
        ) { advertisedName(it, snap.sources) }
        if (names.isEmpty()) return snap
        return snap.revised(snap.sources.map { it.copy(shortLabel = names[it.key] ?: it.uiName) })
    }

    private fun advertisedName(source: BtrxBearingSource, sources: List<BtrxBearingSource>): String? =
        deviceInfo.lookupFor(source, sources)?.name

    /**
     * Carry a quiet source onto one clear new address. Logs and the ellipse copy
     * happen here; the manager moves Pinpoint and the frozen list from [takeContinuity].
     */
    private fun noteContinuity(snap: BtrxBearingSnapshot, mute: BtrxRc476.MuteContext): BtrxBearingSnapshot {
        val audible = HashSet<Long>()
        val blocked = HashSet<Long>()
        for (s in snap.sources) {
            if (s.srcId != 0 && (s.srcId in mute.tempAudibleSrc || s.srcId == mute.pinpointSrc)) audible += s.key
            if (s.ignored || (s.muted && s.key !in audible)) blocked += s.key
        }
        val info = snap.sources.associate { it.key to BtrxRc476.info(it, deviceInfo.lookupFor(it, snap.sources)) }
        val step = continuity.tick(
            snap.sources, snap.tUs, snap.focusKey, mute.pinpointSrc,
            mute.userMutedSrc, audible, blocked, info,
        )
        if (step.logs.isNotEmpty() || step.fresh.isNotEmpty()) pendingContinuity = step
        step.logs.forEach { log(it) }
        for (c in step.fresh) BtrxRc35.EllipseBook.carry(c.oldSrc, c.newSrc)
        if (step.focusKey != snap.focusKey) pinFocus(step.focusKey)
        addressChangeByKey = BtrxRc477.addressChangeCounts(step.carries.map { it.oldKey to it.newKey })
        val sources = BtrxRc476.apply(snap.sources, step.carries, step.revived)
        val focus = step.focusKey
        val active = focus != 0L || snap.focusActive
        return if (sources == snap.sources && focus == snap.focusKey) snap
        else snap.revised(sources, focusKey = focus, focusActive = active)
    }

    /**
     * Own aircraft and own-suspect sources never become the focus unless the user focused that device.
     */
    private fun guardFocus(snap: BtrxBearingSnapshot): BtrxBearingSnapshot {
        var key = snap.focusKey
        var active = snap.focusActive
        val focused = snap.sources.firstOrNull { it.key == key }
        val answers = _ownAnswers.value
        if (focused != null && (focused.ownSuspect || answers.answered(focused)) && !userFocused(focused, snap.sources)) {
            log("bearing: own aircraft is not focused automatically (${focused.shortId})")
            pinFocus(0L)
            key = 0L
            active = snap.focusFilter.active
        }
        return if (key == snap.focusKey && active == snap.focusActive) snap else snap.revised(focusKey = key, focusActive = active)
    }

    private fun userFocused(source: BtrxBearingSource, sources: List<BtrxBearingSource>): Boolean {
        if (explicitFocusKey == 0L) return false
        if (source.key == explicitFocusKey) return true
        val explicit = sources.firstOrNull { it.key == explicitFocusKey } ?: return false
        return explicit.logicalId != 0 && explicit.logicalId == source.logicalId
    }

    private fun pinFocus(key: Long) {
        withHandle(Unit) { h -> engine.setFocus(h, key) }
    }

    private val drawLog = BtrxDrawLogThrottle()
    private val countLog = BtrxRc41.CountThrottle()
    private val loggedAppLinks = HashSet<String>()

    /** Debug, once per distinct confirmed app-side Samsung link line. */
    private fun logAppLinks(snap: BtrxBearingSnapshot) {
        for (link in BtrxRc34.confirmedLinks(snap.sources, snap.tUs)) {
            if (loggedAppLinks.add(link.log)) log(link.log)
        }
    }

    private fun logDrawn(snap: BtrxBearingSnapshot) {
        val now = wallMs()
        val yaw = latestYawTrueDeg
        for (s in snap.sources) {
            val listenSuppressed = BtrxRc35.mapCueMode == BtrxRc35.ListenMode.IGNORE
            if (!BtrxBearingDrawLog.included(s, snap.focusKey, snap.tUs, listenSuppressed)) continue
            val line = BtrxBearingDrawLog.line(s, s.uiName, s.key == snap.focusKey && snap.focusKey != 0L, yaw, snap.stats.rollDistrusted, snap.tUs)
            if (drawLog.allow(s.key, line, now)) log(line)
        }
        logCounts(snap, now)
    }

    /** Worker. Focused source, and sources whose ellipse label is shown. At most once per 5 s. */
    private fun logCounts(snap: BtrxBearingSnapshot, nowMs: Long) {
        val labels = BtrxRc41.labeledSourceKeys(snap)
        for (s in snap.sources) {
            val focused = BtrxBearingView.keyFocused(s, snap.focusKey)
            if (!BtrxRc41.countLogged(focused, s.key in labels)) continue
            if (!countLog.allow(s.key, nowMs)) continue
            log(BtrxRc41.countLine(s.srcId, s.reportsIn, s.reportsUsed, s.reportsInWindow, BtrxRc41.heardAgeS(snap.tUs, s.lastHeardUs)))
        }
    }

    /** Sources for [BtrxPodMutePlanner]: user-confirmed own, row ignores, rule hides, then user mutes. */
    fun podMuteSources(
        snapshot: BtrxBearingSnapshot? = _snapshot.value,
        rowSrc: Set<Int> = emptySet(),
        rowLogical: Set<Int> = emptySet(),
        ruleSrc: Set<Int> = emptySet(),
        ruleLogical: Set<Int> = emptySet(),
    ): List<BtrxPodMuteSync.Source> {
        val snap = snapshot ?: return emptyList()
        val classified = BtrxPodMuteSync.classify(
            snap.sources, snap.tUs, _ownAnswers.value, userMutedKeys, userMutedSrc, userMutedLogical,
            rowSrc, rowLogical, ruleSrc, ruleLogical, djiTelemetry = djiTelemetry,
        )
        return classified
    }

    /** App-side rays for provisional ellipses, and a throttled BBELL line. Worker. */
    private fun noteSearchRays(snap: BtrxBearingSnapshot) {
        if (ignoringReports) return
        val nowMs = wallMs()
        for (s in snap.sources) {
            if (s.ignored || s.superseded) continue
            val ray = s.latestRay
            if (ray != null) {
                // Engine sources, including STEER extras, are already keyed by src_id. No MAC.
                BtrxRc35.EllipseBook.add(s.srcId, ray.apexLat, ray.apexLon, ray.centreTrueDeg.toDouble(), ray.tUs / 1000L)
            }
            val focused = s.key == snap.focusKey && snap.focusKey != 0L
            val ell = BtrxRc35.searchEllipse(s, snap.tUs, BtrxRc35.Trend.UNKNOWN, focused, show = true, displayGate = false) ?: continue
            val obs = BtrxRc35.EllipseBook.rays(s.srcId)
            val line = BtrxRc35.EllipseBook.bell(
                s.srcId,
                n = if (obs.isNotEmpty()) obs.size else maxOf(s.reportsUsed, s.reportsIn),
                spreadDeg = if (obs.isNotEmpty()) BtrxRc35.bearingSpreadDeg(obs) else 0.0,
                majorM = ell.majorM,
                minorM = ell.minorM,
                kind = if (ell.provisional) "prov" else "est",
                nowMs = nowMs,
                lat = ell.lat,
                lon = ell.lon,
            )
            if (line != null) log(line)
        }
    }

    private val rc33Hidden = HashSet<Long>()

    /** Build 492: keys hidden by a session mute (Nearby "Mute", "Mute all except this"). */
    val sessionMutedKeys: Set<Long> get() = synchronized(rc33Hidden) { rc33Hidden.toSet() }

    /**
     * Worker: hide RC-33 row and rule matches from map shading. Does not clear an own-aircraft
     * ignore or an "Ignore all except this" ignore.
     */
    fun applyRc33Hides(hide: Set<Long>) {
        val snap = _snapshot.value
        val answers = _ownAnswers.value
        val byAll = _ignoredByAll.value
        val remove = ArrayList<Long>()
        for (key in rc33Hidden) {
            if (key in hide) continue
            if (key in byAll) continue
            val source = snap?.sources?.firstOrNull { it.key == key }
            if (source != null && answers.answered(source) && !source.ownCleared) continue
            remove += key
        }
        val add = hide.filter { it !in rc33Hidden }
        if (add.isNotEmpty()) {
            withHandle(Unit) { h ->
                engine.setSourceFlags(h, add.toLongArray(), BtrxBearingNative.SRC_IGNORED, BtrxBearingNative.SRC_IGNORED)
            }
        }
        if (remove.isNotEmpty()) {
            withHandle(Unit) { h ->
                engine.setSourceFlags(h, remove.toLongArray(), BtrxBearingNative.SRC_IGNORED, 0)
            }
        }
        rc33Hidden.removeAll(remove.toSet())
        rc33Hidden.addAll(add)
    }

    /**
     * Worker. Scan dropped session mutes: clear the bearing hides those rows, keys, and
     * rules produced. Own-aircraft ignores stay. Signal-book ignored bits are cleared so
     * the next snapshot does not put the hide back.
     */
    fun clearSessionHides() {
        val snap = _snapshot.value
        val own = _ownAnswers.value
        val clear = ArrayList<Long>()
        val srcIds = ArrayList<Int>()
        for (key in rc33Hidden + _ignoredByAll.value) {
            val source = snap?.sources?.firstOrNull { it.key == key }
            if (source != null && own.answered(source) && !source.ownCleared) continue
            clear += key
            if (source != null && source.srcId != 0 && source.srcId !in ownOp3) {
                appIgnored.remove(source.srcId)
                srcIds += source.srcId
            }
        }
        if (clear.isNotEmpty()) {
            withHandle(Unit) { h ->
                engine.setSourceFlags(h, clear.toLongArray(), BtrxBearingNative.SRC_IGNORED, 0)
            }
        }
        rc33Hidden.removeAll(clear.toSet())
        _ignoredByAll.value = emptySet()
        signals.dropIgnored(srcIds)
    }

    private fun decodeStats(m: DoubleArray, q: Int): BtrxBearingStats {
        fun st(i: Int) = m[q + i]
        val lag = (0 until BtrxBearingNative.STAGE_COUNT).map { k ->
            val o = 27 + 6 * k
            BtrxBearingLag(st(o).toInt(), st(o + 1).toInt(), st(o + 2).toInt(), st(o + 3).toInt(), st(o + 4).toInt(), st(o + 5).toInt())
        }
        return BtrxBearingStats(
            reportsIn = st(0).toInt(), entriesIn = st(1).toInt(), used = st(2).toInt(), gated = st(3).toInt(),
            noHeading = st(4).toInt(), noPosition = st(5).toInt(), lateDropped = st(6).toInt(), ringDropped = st(7).toInt(),
            bucketsExpiredEarly = st(8).toInt(), ignored = st(9).toInt(), backlogHistory = st(10).toInt(),
            steerTruncated = st(11).toInt(), extrasUnresolved = st(12).toInt(), provisionalMerges = st(13).toInt(),
            deskLostKnown = st(14) != 0.0, deskLost = st(15).toLong(), deskLostSinceConnect = st(16).toLong(), podALost = st(17).toLong(),
            tilesInUse = st(18).toInt(), tilesTotal = st(19).toInt(), fadeTotalS = st(20).toFloat(), fadeShapeP = st(21).toFloat(),
            podOffsetMs = st(22).toInt(), podOffsetErrMs = st(23).toInt(), offsetSource = st(24).toInt(), podSession = st(25).toLong(),
            displayLagMs = st(26).toInt(), lag = lag,
            rollImplausible = st(87).toInt(), rollDistrusted = st(88) != 0.0,
        )
    }

    private fun decode(buf: ByteBuffer, fbuf: ByteBuffer, count: Int): BtrxBearingSnapshot {
        val m = meta
        val w = m[2].toInt()
        val ht = m[3].toInt()
        val rgba = ByteArray(w * ht * 4)
        buf.position(0)
        buf.get(rgba, 0, minOf(rgba.size, buf.capacity()))
        buf.position(0)
        val stats = decodeStats(m, BtrxBearingNative.META_STATS)
        val sources = (0 until count.coerceAtMost(BtrxBearingNative.MAX_SOURCES)).map { i ->
            val o = BtrxBearingNative.META_SOURCES + BtrxBearingNative.META_PER_SOURCE * i
            fun v(j: Int) = m[o + j]
            val id = String(shortIds, 8 * i, 8, Charsets.US_ASCII).trimEnd('\u0000')
            val ray = if (v(23) != 0.0) BtrxBearingRay(
                v(24), v(25), v(26).toFloat(), v(27).toFloat(), v(28).toFloat(), v(29).toFloat().takeIf { it.isFinite() }, v(30).toLong(),
                ambiguous = v(33) != 0.0, rangeM = v(34).toFloat().takeIf { it.isFinite() && it > 0f },
            ) else null
            val est = if (v(13) != 0.0) {
                // One floor per source: overlay, ±m, BBDRAW maj2s/min2s, and BBELL all read these axes.
                val range = ray?.let { BtrxEllipseFloor.rangeM(it.apexLat, it.apexLon, v(15), v(16)) }
                val (major1s, minor1s) = BtrxEllipseFloor.floored1s(v(17), v(18), range)
                BtrxBearingEstimate(
                    v(15), v(16), major1s.toFloat(), minor1s.toFloat(), v(19).toFloat(), v(14) != 0.0, v(20), v(21), v(22).toFloat(),
                )
            } else null
            fun rssi(j: Int) = v(j).toInt().takeIf { it > -128 }
            BtrxBearingSource(
                index = i, key = keys[i], shortId = id, provisional = v(0) != 0.0, devClass = v(1).toInt(),
                rgb = (v(2).toInt() shl 16) or (v(3).toInt() shl 8) or v(4).toInt(), flags = v(5).toInt(),
                firstHeardUs = v(6).toLong(), lastHeardUs = v(7).toLong(), reportsIn = v(8).toInt(), reportsUsed = v(9).toInt(),
                reportsInWindow = v(10).toInt(), peakAlpha = v(12).toFloat(), estimate = est, latestRay = ray,
                effectiveReports = v(11).toFloat(),
                srcId = v(31).toInt(), srcKeyed = v(32) != 0.0,
                lastRssiDbm = rssi(35), maxRssiDbm = rssi(36),
                strongestLat = if (v(37) != 0.0) v(38) else null, strongestLon = if (v(37) != 0.0) v(39) else null,
                labelLat = if (v(41) != 0.0) v(42) else null, labelLon = if (v(41) != 0.0) v(43) else null,
                pinned = v(44) != 0.0,
                companyId = v(45).toInt(), focusMatch = v(46) != 0.0,
                make = v(BtrxBearingNative.META_SRC_MAKE).toInt(),
                modelKind = v(BtrxBearingNative.META_SRC_MODEL_KIND).toInt(),
                model = v(BtrxBearingNative.META_SRC_MODEL).toInt(),
                addrType = v(BtrxBearingNative.META_SRC_ADDR_TYPE).toInt(),
                instance = v(BtrxBearingNative.META_SRC_INSTANCE).toInt(),
                linkState = v(BtrxBearingNative.META_SRC_LINK_STATE).toInt(),
                linkConfidence = v(BtrxBearingNative.META_SRC_LINK_CONF).toFloat(),
                logicalId = v(BtrxBearingNative.META_SRC_LOGICAL_ID).toInt(),
                logicalReportsInWindow = v(BtrxBearingNative.META_SRC_LOGICAL_REPORTS).toInt(),
                makeName = cachedCompanyName(v(BtrxBearingNative.META_SRC_MAKE).toInt()),
            )
        }
        val focusIdx = m[BtrxBearingNative.META_FOCUS_INDEX].toInt()
        val focusKey = if (focusIdx in 0 until count) keys[focusIdx] else 0L
        val fc = m[BtrxBearingNative.META_FINE_CELLS].toInt()
        val fine = if (m[BtrxBearingNative.META_FINE_VALID] != 0.0 && fc > 0 && fc * fc * 4 <= fbuf.capacity()) {
            val fr = ByteArray(fc * fc * 4)
            fbuf.position(0); fbuf.get(fr, 0, fr.size); fbuf.position(0)
            val q = BtrxBearingNative.META_FINE_NORTH
            BtrxBearingFine(fc, m[q], m[q + 1], m[q + 2], m[q + 3], fr)
        } else null
        val nt = m[BtrxBearingNative.META_TRAIL_COUNT].toInt().coerceIn(0, BtrxBearingNative.TRAIL_MAX)
        val trail = (0 until nt).map { BtrxBearingTrailPoint(trailBuf[3 * it], trailBuf[3 * it + 1], trailBuf[3 * it + 2].toInt()) }
        val bits = m[BtrxBearingNative.META_FOCUS_BITS].toInt()
        val filter = BtrxBearingFocusFilter(
            classMask = m[BtrxBearingNative.META_FOCUS_CLASS_MASK].toInt(),
            companyId = m[BtrxBearingNative.META_FOCUS_COMPANY].toInt(),
            hideOthers = bits and 2 != 0,
        )
        val launchValid = m.size > BtrxBearingNative.META_LAUNCH_VALID && m[BtrxBearingNative.META_LAUNCH_VALID] != 0.0
        val launchLat = if (launchValid) m[BtrxBearingNative.META_LAUNCH_LAT] else null
        val launchLon = if (launchValid) m[BtrxBearingNative.META_LAUNCH_LON] else null
        return BtrxBearingSnapshot(m[0].toLong(), m[1].toLong(), w, ht, m[4], m[5], m[6], m[7], rgba, sources, stats, focusKey, fine, trail,
            focusFilter = filter, focusActive = bits and 1 != 0, launchLat = launchLat, launchLon = launchLon)
    }

    /** Same snapshot with stamped labels or a corrected focus key (RC-30). */
    private fun BtrxBearingSnapshot.revised(
        sources: List<BtrxBearingSource> = this.sources,
        focusKey: Long = this.focusKey,
        focusActive: Boolean = this.focusActive,
    ) = BtrxBearingSnapshot(
        seq, tUs, width, height, north, south, east, west, rgba, sources, stats, focusKey, fine, trail, focusFilter, focusActive,
        launchLat, launchLon,
    )

    // ---- UI ----

    /** UI thread, microseconds: sources with shading within [radiusM] (muted included), by contribution. */
    fun sourcesAt(lat: Double, lon: Double, radiusM: Float): List<BtrxBearingSource> = synchronized(snapLock) {
        val snap = _snapshot.value ?: return emptyList()
        val out = IntArray(BtrxBearingNative.MAX_SOURCES)
        val n = withHandle(0) { h -> engine.sourcesAt(h, lat, lon, radiusM, out) }
        (0 until n).mapNotNull { snap.sources.getOrNull(out[it]) }
    }

    /** UI thread: panel checkboxes and "Mute all"/"Unmute all" (shown at the next tick). */
    fun setMuted(keys: List<Long>, muted: Boolean) {
        if (keys.isEmpty()) return
        val now = monoUs()
        withHandle(Unit) { h ->
            engine.setSourceFlags(h, keys.toLongArray(), BtrxBearingNative.SRC_MUTED, if (muted) BtrxBearingNative.SRC_MUTED else 0)
        }
        rememberUserMute(keys, muted)
        if (lagTrace) keys.forEach { traceLog("BBv1 M $now ${"%016x".format(it)} ${if (muted) 1 else 0}") }
    }

    private fun rememberUserMute(keys: List<Long>, muted: Boolean) {
        val known = _snapshot.value?.sources?.filter { it.key in keys }.orEmpty()
        if (muted) {
            userMutedKeys.addAll(keys)
            known.forEach {
                if (it.srcId != 0) userMutedSrc.add(it.srcId)
                if (it.logicalId != 0) userMutedLogical.add(it.logicalId)
            }
        } else {
            userMutedKeys.removeAll(keys.toSet())
            known.forEach {
                userMutedSrc.remove(it.srcId)
                userMutedLogical.remove(it.logicalId)
            }
        }
    }

    /** BTRX pane: own aircraft (never accumulated). */
    fun setIgnored(key: Long, ignored: Boolean) {
        withHandle(Unit) { h ->
            engine.setSourceFlags(h, longArrayOf(key), BtrxBearingNative.SRC_IGNORED, if (ignored) BtrxBearingNative.SRC_IGNORED else 0)
        }
        val src = _snapshot.value?.sources?.firstOrNull { it.key == key }?.srcId ?: 0
        if (src != 0) {
            if (ignored) appIgnored.add(src) else appIgnored.remove(src)
        }
    }

    fun setFade(settings: BtrxBearingSettings) {
        val s = settings.clamped()
        withHandle(Unit) { h -> engine.setFade(h, s.fadeTotalS, s.fadeShapeP) }
        if (lagTrace) traceLog("BBv1 F ${monoUs()} ${s.fadeTotalS} ${s.fadeShapeP}")
    }

    /**
     * Rotation confirmation window, applied on the next tick (including a tentative link
     * already open). No restart. Logs only when the clamped value changes, and at [start].
     */
    fun setLinkConfirm(settings: BtrxBearingSettings) {
        val seconds = settings.clamped().linkConfirmS
        val applied = withHandle(false) { h -> engine.setLinkConfirm(h, seconds) >= 0 }
        if (applied) logLinkConfirm(seconds, force = false)
    }

    private fun logLinkConfirm(seconds: Float, force: Boolean) {
        if (!force && loggedLinkConfirmS == seconds) return
        loggedLinkConfirmS = seconds
        log("bearing: rotation confirmation ${seconds.roundToInt()} s")
    }

    fun reset() {
        withHandle(Unit) { h -> engine.reset(h, BtrxBearingNative.RESET_ALL, 0L) }
    }

    /**
     * Worker. Ignore just became Scan: drop every engine source and the published list.
     * Pose and own-aircraft answers stay. Session hides are cleared by [clearSessionHides];
     * the pod mute list is cleared by STEER_MUTE op 0, not here.
     */
    fun resetForScan() {
        clearDisplayedSession()
    }

    /** UI thread: "Focus this source" (0 = clear). Applied at the next tick, which publishes. */
    fun setFocus(key: Long) {
        explicitFocusKey = key
        if (key != 0L) unmuteForFocus(key)
        withHandle(Unit) { h -> engine.setFocus(h, key) }
    }

    /** UI thread: focus by class and/or maker (Nov 20); [BtrxBearingFocusFilter.NONE] clears. Next tick. */
    fun setFocusFilter(filter: BtrxBearingFocusFilter) {
        withHandle(Unit) { h -> engine.setFocusFilter(h, filter.classMask, filter.companyId, filter.hideOthers) }
        log("bearing: focus filter ${filter.logText()}")
    }

    /** UI thread: "Clear focus": the focused source and the class/maker filter. */
    fun clearFocus() {
        explicitFocusKey = 0L
        withHandle(Unit) { h ->
            engine.setFocus(h, 0L)
            engine.setFocusFilter(h, 0, -1, false)
        }
    }

    // Own-aircraft suggestion answers (Nov 17 watch test): "Own aircraft (saved)" went to the
    // pod's saved list only, so the layer's source stayed own-suspect and not ignored and the
    // card never closed. Answers are kept here, by address key and src_id, for the life of the
    // app (across layer restarts), and the card reads them, so it closes at once and never
    // comes back for that source. A StateFlow so the card hides before the next tick.
    private val _ownAnswers = MutableStateFlow(BtrxOwnAnswers())
    val ownAnswers: StateFlow<BtrxOwnAnswers> = _ownAnswers.asStateFlow()
    /** Banner × : hidden for this source this session, without an answer. */
    private val _ownDismissed = MutableStateFlow(BtrxOwnAnswers())
    val ownDismissed: StateFlow<BtrxOwnAnswers> = _ownDismissed.asStateFlow()
    private val userMutedKeys = HashSet<Long>()
    private val userMutedSrc = HashSet<Int>()
    private val userMutedLogical = HashSet<Int>()
    private var explicitFocusKey = 0L
    /** Newest-source chip the pilot dismissed. */
    private val _newChipDismissed = MutableStateFlow<Set<Long>>(emptySet())
    val newChipDismissed: StateFlow<Set<Long>> = _newChipDismissed.asStateFlow()
    /** Latest true-north yaw fed for the Drone Pod's stream. */
    @Volatile var latestYawTrueDeg: Double? = null
        private set
    @Volatile private var statusNotices: List<String> = emptyList()

    /** Pod-mute warnings for the map status line. Worker. */
    fun setStatusNotices(lines: List<String>) {
        if (statusNotices == lines) return
        statusNotices = lines
        if (handle != 0L) updateStatus(monoUs())
    }

    /**
     * UI thread: the own-aircraft suggestion answered. [own] = "Own aircraft": ignored on this
     * device at once (the caller also saves it on the pod when the firmware keeps a list);
     * otherwise "Not mine": the suspect flag cleared. A flag write and a set update; never
     * waits on grid work.
     */
    fun answerOwnSuggestion(src: BtrxBearingSource, own: Boolean) {
        _ownAnswers.update { it.plus(src.key, src.srcId) }
        // Build 492: own aircraft is a reversible Mute, not an ignore.
        if (own) setMuted(listOf(src.key), true) else clearOwnSuspect(src.key)
        log("BBOWN ${src.shortId} answered ${if (own) "own aircraft" else "not mine"}" + if (src.srcId != 0) " (id ${src.srcId})" else "")
    }

    /** UI thread: banner × hides that source's suggestion for this session, without answering. */
    fun dismissOwnSuggestion(src: BtrxBearingSource) {
        _ownDismissed.update { it.plus(src.key, src.srcId) }
        log(BtrxOwnResolve.dismissed(src.shortId))
    }

    /** UI thread: × on the new-source chip. */
    fun dismissNewChip(key: Long) {
        _newChipDismissed.update { it + key }
    }

    // "Ignore all except this" (Nov 17): the keys it ignored here, so "Restore ignored" undoes
    // only those. A StateFlow so the Restore button shows at once.
    private val _ignoredByAll = MutableStateFlow<Set<Long>>(emptySet())
    val ignoredByAll: StateFlow<Set<Long>> = _ignoredByAll.asStateFlow()

    /** Worker: "Ignore all except this": ignore every key in [plan] here (one flag write) and record them. */
    fun applyIgnoreAll(plan: BtrxIgnoreAllPlan) {
        if (plan.localKeys.isEmpty()) return
        withHandle(Unit) { h ->
            engine.setSourceFlags(h, plan.localKeys.toLongArray(), BtrxBearingNative.SRC_IGNORED, BtrxBearingNative.SRC_IGNORED)
        }
        _ignoredByAll.update { it + plan.localKeys }
        for (s in _snapshot.value?.sources.orEmpty()) if (s.key in plan.localKeys && s.srcId != 0) appIgnored.add(s.srcId)
        log("BBIGN all except ${plan.keepId}: ${plan.localKeys.size} muted here, ${plan.podSrcIds.size} to the Drone Pod " +
            "(room ${plan.podRoom}, ${plan.overLimit} over its list)")
    }

    /** Worker: "Restore ignored": stop ignoring only what "Ignore all except this" ignored here. Returns how many. */
    fun restoreIgnoreAll(): Int {
        val keys = _ignoredByAll.value
        if (keys.isEmpty()) return 0
        withHandle(Unit) { h -> engine.setSourceFlags(h, keys.toLongArray(), BtrxBearingNative.SRC_IGNORED, 0) }
        for (s in _snapshot.value?.sources.orEmpty()) if (s.key in keys) appIgnored.remove(s.srcId)
        _ignoredByAll.value = emptySet()
        log("BBIGN restore: ${keys.size} no longer ignored here")
        return keys.size
    }

    /** UI thread: the own-aircraft suggestion answered "not on the drone". */
    fun clearOwnSuspect(key: Long) {
        withHandle(Unit) { h ->
            engine.setSourceFlags(h, longArrayOf(key), BtrxBearingNative.SRC_OWN_CLEARED or BtrxBearingNative.SRC_OWN_SUSPECT,
                BtrxBearingNative.SRC_OWN_CLEARED)
        }
    }

    /** UI thread: the overlay showing snapshot [seq] is on screen (T7). */
    fun noteRendered(seq: Long) {
        if (seq == lastRenderedSeq) return
        lastRenderedSeq = seq
        val now = monoUs()
        withHandle(Unit) { h -> engine.noteRendered(h, seq, now) }
    }

    fun halfStrengthS(settings: BtrxBearingSettings): Float {
        val s = settings.clamped()
        return engine.halfStrengthS(s.fadeTotalS, s.fadeShapeP)
    }

    /** Test hook: the next TIME_PING time (host us), Long.MAX_VALUE when none is scheduled. */
    internal val nextPingAtUs: Long get() = nextPingUs

    companion object {
        const val TICK_MS = 200L
        const val PING_BURST = 3
        const val PING_BURST_SPACING_US = 1_000_000L
        const val PING_INTERVAL_US = 30_000_000L
        const val MAX_PONG_RTT_US = 10_000_000L
        const val STATUS_INTERVAL_US = 1_000_000L
        private const val MAX_ARRIVAL_BACK_MS = 2_000L
        private const val MAX_YAW_BACK_MS = 2_000L
        private const val MAX_POS_BACK_MS = 3_000L
        private const val AGL_MAX_AGE_US = 10_000_000L
        private const val E_LATE = -5
        /** 192 x 192 cells (config default), with room for a larger grid. */
        private const val MAX_RGBA_BYTES = 256 * 256 * 4
        private const val FINE_RGBA_BYTES = BtrxBearingNative.FINE_CELLS * BtrxBearingNative.FINE_CELLS * 4
    }
}

/**
 * Where the video and RID code hand yaw, position and AGL to a running bearing layer
 * without touching [BtrxManager]: null while the layer is off, so the SEI and RID paths
 * pay one volatile read.
 */
object BtrxBearingFeed {
    @Volatile var sink: BtrxBearingLayer? = null
}

/** Own-aircraft suggestion answers, by address key and by src_id (an address that rotates keeps its src_id). */
data class BtrxOwnAnswers(val keys: Set<Long> = emptySet(), val srcIds: Set<Int> = emptySet()) {
    fun plus(key: Long, srcId: Int) = BtrxOwnAnswers(keys + key, if (srcId != 0) srcIds + srcId else srcIds)
    fun minus(key: Long, srcId: Int) = BtrxOwnAnswers(keys - key, if (srcId != 0) srcIds - srcId else srcIds)
    fun answered(s: BtrxBearingSource): Boolean = s.key in keys || (s.srcId != 0 && s.srcId in srcIds)
    operator fun plus(other: BtrxOwnAnswers) = BtrxOwnAnswers(keys + other.keys, srcIds + other.srcIds)
}

/** Which source the own-aircraft card shows: the first suspect not ignored, not answered and not dismissed. */
object BtrxOwnSuggestion {
    fun pick(
        sources: List<BtrxBearingSource>,
        answers: BtrxOwnAnswers,
        dismissed: BtrxOwnAnswers = BtrxOwnAnswers(),
    ): BtrxBearingSource? =
        sources.firstOrNull { it.ownSuspect && !it.ignored && !answers.answered(it) && !dismissed.answered(it) }
}

/**
 * "Mute all except this": [localKeys] = every other tracked source, muted for this session
 * on this device. [podSrcIds] = those with a src id (STEER_MUTE op 1 through the mute planner,
 * not the saved FILTER_LIST). The planner enforces the pod cap; [podRoom] and [overLimit] stay 0.
 */
data class BtrxIgnoreAllPlan(
    val keepKey: Long, val keepId: String, val localKeys: List<Long>, val podSrcIds: List<Int>,
    val podRoom: Int, val overLimit: Int,
) {
    val count: Int get() = localKeys.size
}

object BtrxIgnoreAllExcept {
    /** The pod saves only a source heard in the last 60 s; leave a margin for the relay. */
    const val POD_HEARD_US = 50_000_000L
    const val POD_LIST_MAX = 32

    /**
     * Never the kept source (nor another address with its src_id or logical id); skips sources
     * already ignored here (own aircraft) and suspected own aircraft. Saved-list support and
     * how full that list is are ignored: this is a session mute, not FILTER_LIST.
     * The pods' own boards and the Desk Pod never reach the layer (the pod leaves them out).
     */
    @Suppress("UNUSED_PARAMETER")
    fun plan(
        sources: List<BtrxBearingSource>, nowUs: Long, keep: BtrxBearingSource, savedSrcIds: Collection<Int>,
        podStored: Int?, podSupported: Boolean,
    ): BtrxIgnoreAllPlan {
        val others = sources.filter { s ->
            s.key != keep.key &&
                !(keep.logicalId != 0 && s.logicalId == keep.logicalId) &&
                !(keep.srcId != 0 && s.srcId == keep.srcId) && !s.ignored && !s.ownSuspect
        }.sortedWith(compareByDescending<BtrxBearingSource> { it.maxRssiDbm ?: Int.MIN_VALUE }.thenByDescending { it.reportsIn })
        val pod = others.filter { it.srcId != 0 }.map { it.srcId }.distinct()
        return BtrxIgnoreAllPlan(keep.key, keep.uiName, others.map { it.key }, pod, 0, 0)
    }
}

/** Lag-trace position line. [lat] and [lon] are never written. Eight fields follow `P`. */
object BtrxPoseTrace {
    fun position(tUs: Long, mask: Int, @Suppress("UNUSED_PARAMETER") lat: Double, @Suppress("UNUSED_PARAMETER") lon: Double, agl: Float): String {
        return "BBv1 P $tUs $mask <redacted> <redacted> $agl 0 0 0"
    }
}

/** Panel and pane wording, identical to the iPad (BtrxBearingText in BtrxBearingLayer.swift). */
object BtrxBearingText {
    const val PANEL_TITLE = "BTRX sources here"
    const val RECENT = "Recent"
    const val MUTE_ALL = "Mute all"
    const val UNMUTE_ALL = "Unmute all"
    const val DONE = "Done"
    const val SECTION = "Bearing map layer"
    const val LAYER_TITLE = "Bearing layer"
    const val LAYER_HINT = "Always on while BTRX is enabled, with no switch; drawn on the map while the map is the primary view. Shades where each BTRX source is likely to be; tap the shading to show or hide sources."
    const val LAYER_RETRY = "Try again"
    const val FADE_TIME = "Fade time"
    const val FADE_SHAPE = "Fade shape"
    const val ROTATION_CONFIRM = "Rotation confirmation"
    const val ROTATION_CONFIRM_HINT = "How long the old address must stay silent before the new one takes over its identity."
    const val LAG_TRACE = "Lag trace log (restarts the layer)"
    const val SOURCES = "Sources"
    const val NO_SOURCES = "No sources yet."
    /** Nov 23: the panel's sources were all not heard for a minute (Show N older lists them). */
    const val PANEL_SOURCES = "Sources"
    /** Build 491: per-row shading toggle in the sources panel. */
    const val UNMUTE = "Unmute"
    const val MUTE_ROW = "Mute"
    const val PANEL_ALL_STALE = "Not heard in the last minute."
    const val HIDE_OLDER = "Hide older"
    fun showOlder(n: Int): String = "Show $n older (not heard for 1 min)"
    const val IGNORE = "Ignore (own aircraft)"
    const val UNIGNORE = "Stop ignoring"
    const val FOCUS = "Focus this source"
    const val CLEAR_FOCUS = "Clear focus"
    const val OWN_SUGGEST_SAVE = "Own aircraft"
    const val OWN_SUGGEST_KEEP = "Not mine"
    const val OWN_SUGGEST_COLLAPSE = "Collapse"
    const val IGNORE_ALL_EXCEPT = "Mute all except this"
    const val IGNORE_ALL_CONFIRM = "Mute"
    const val CANCEL = "Cancel"

    /** The confirmation title: "Mute 27 other sources?". */
    fun ignoreAllTitle(n: Int): String = "Mute $n other source${if (n == 1) "" else "s"}?"

    /**
     * Session mute only. [podSupported] is unused: this is not the saved FILTER_LIST.
     */
    @Suppress("UNUSED_PARAMETER")
    fun ignoreAllDetail(p: BtrxIgnoreAllPlan, podSupported: Boolean = false): String =
        "Keeps ${p.keepId}. Mutes ${p.count} other source${if (p.count == 1) "" else "s"} for this session."
    const val OWN_SUSPECT_TAG = "own aircraft?"
    const val STRONGEST_HERE = "strongest here"
    const val PINNED_TITLE = "BTRX source located"
    const val CLOSE = "Close"
    /** The × at the top right of a map popup: hides the popup; focus and mutes stay as they are. */
    const val DISMISS = "Dismiss"

    /** Own-aircraft suggestion banner (Nov 17: one line; it was a three-line card over the map). */
    fun ownSuggestion(s: BtrxBearingSource): String = "${s.uiName} (${s.className}) on the drone?"

    /** The banner collapsed to a chip. */
    fun ownSuggestionCollapsed(s: BtrxBearingSource): String = "${s.uiName} on drone?"

    /** Why it is suggested (the banner's accessibility description). */
    const val OWN_SUGGEST_WHY = "Stronger than -40 dBm for a minute while the drone moved. No estimate is drawn for it until you decide."

    /** Inspect card of a pinned source: one line per field. */
    fun inspectLines(s: BtrxBearingSource, nowUs: Long): List<String> {
        val est = s.estimate
        val makeHex = "0x%04X".format(java.util.Locale.US, s.make and 0xFFFF)
        val makePart = if (s.make == 0) "Make ?" else "Make $makeHex" + (s.makeName?.let { " ($it)" } ?: "")
        val ident = "$makePart · model ${BtrxIdentText.modelDesc(s.modelKind, s.model)} · addr ${BtrxIdentText.addrTypeName(s.addrType)} · logical #${s.logicalId}"
        return listOfNotNull(
            "Source ${s.uiName}" + (if (s.srcId != 0) " (id ${s.srcId})" else "") + " · ${s.className}",
            ident,
            if (s.linkState == BtrxIdentText.LINK_TENTATIVE)
                "continues an earlier address (confidence %.2f)".format(java.util.Locale.US, s.linkConfidence)
            else null,
            if (s.launch) "Heard strongly near the takeoff spot" + if (s.muted) " (muted)" else "" else null,
            est?.let { "Estimate %.6f, %.6f".format(java.util.Locale.US, it.lat, it.lon) },
            est?.let { "Uncertainty ±${it.plusMinus2sM.roundToInt()} m (2σ)" + if (it.ambiguous) " · ambiguous" else "" },
            "Reports ${s.logicalReportsInWindow} in the fade window (${s.reportsUsed} used of ${s.reportsIn})",
            "Last heard ${lastHeard(nowUs, s.lastHeardUs)}",
            s.maxRssiDbm?.let { "Peak RSSI $it dBm" + (s.lastRssiDbm?.let { l -> " (latest $l dBm)" } ?: "") },
        )
    }

    /** Distance and true bearing from the camera crosshair to a target: "42 m · 135°". */
    /** Build 495: the distance follows the Display units setting (ft or mi when imperial). */
    fun crosshairToTarget(
        distanceM: Double,
        bearingDeg: Double,
        units: org.ncssar.rid2caltopo.data.DisplayUnits = org.ncssar.rid2caltopo.data.Units.current,
    ): String =
        "${units.distance(distanceM)} · ${((bearingDeg % 360 + 360) % 360).roundToInt() % 360}°"

    fun className(devClass: Int): String = when (devClass) {
        1 -> "phone"
        2 -> "watch"
        3 -> "hearing aid"
        4 -> "tag"
        5 -> "audio"
        6 -> "computer"
        else -> "unknown"
    }

    fun minutes(m: Int): String = if (m == 1) "1 min" else "$m min"

    /** "20 s". Always the number, a space, and s. */
    fun seconds(n: Int): String = "$n s"

    fun halfStrength(seconds: Float): String = "half strength at ${BtrxBearingSettings.minSec(seconds)}"

    fun lastHeard(nowUs: Long, lastUs: Long): String {
        val s = ((nowUs - lastUs) / 1_000_000L).coerceAtLeast(0L)
        return when {
            s < 60 -> "$s s ago"
            s < 3600 -> "${s / 60} min ago"
            else -> "${s / 3600} h ago"
        }
    }

    fun reports(n: Int): String = if (n == 1) "1 rpt" else "$n rpt"

    /**
     * Map label (ABI 4): `Apple/0x10-1 · 42 · -61 dBm · ±18 m`. No class word, no address hash.
     * Superseded sources should not be labelled ([BtrxBearingView.labelShown]).
     */
    fun label(s: BtrxBearingSource, name: String = s.uiName): String {
        val rssi = s.lastRssiDbm?.let { " · $it dBm" } ?: ""
        var base = "$name · ${s.logicalReportsInWindow}$rssi"
        if (s.ownSuspect) base += " · $OWN_SUSPECT_TAG"
        val est = s.estimate ?: return base
        return base + " · ±${est.plusMinus2sM.roundToInt()} m" + if (est.ambiguous) " · ambiguous" else ""
    }

    /** Status screen (spec 3.4): "Reports lost while no app: N ...". */
    fun lostLine(st: BtrxBearingStats): String =
        if (!st.deskLostKnown) "Reports lost while no app: unknown (older firmware)"
        else "Reports lost while no app: ${st.deskLostSinceConnect} since connect (${st.deskLost} since the Desk Pod started)"

    fun lagLine(st: BtrxBearingStats): String {
        val total = st.lag.getOrNull(7)
        val pod = st.lag.getOrNull(0)
        fun f(l: BtrxBearingLag?) = if (l == null || l.count == 0) "–" else "p50 ${l.p50Ms} / p99 ${l.p99Ms} ms"
        return "Lag: pod→arrival ${f(pod)}; total ${f(total)}; late ${st.lateDropped}, history ${st.backlogHistory}"
    }

    fun countsLine(st: BtrxBearingStats): String =
        "Reports ${st.reportsIn}: used ${st.used}, gated ${st.gated}, no heading ${st.noHeading}, no position ${st.noPosition}"

    /** Older than this, the input counts as missing in the status line. */
    const val STATUS_STEER_STALE_S = 10f
    const val STATUS_YAW_STALE_S = 3f
    const val STATUS_POSITION_STALE_S = 5f

    /**
     * Map status while the layer is on and draws nothing (field test, Nov 13): the first
     * missing input, then the report counts; null while shading is on screen.
     */
    fun statusLine(i: BtrxBearingStatusInput): String? {
        fun stale(age: Float?, limit: Float) = age == null || age > limit
        val reason = if (i.drawing) null else when {
            stale(i.steerAgeS, STATUS_STEER_STALE_S) -> "Bearing layer: no reports from the paired Drone Pod"
            i.designator == null && i.liveStreams == 0 ->
                "Bearing layer: no drone video. The heading comes from the live stream of the drone carrying the Drone Pod"
            i.designator == null -> "Bearing layer: on the stream of the drone carrying the Drone Pod, tap \"Drone Pod is on this drone\""
            stale(i.yawAgeS, STATUS_YAW_STALE_S) -> "Bearing layer: no heading from ${i.designator} video (DJI SEI)"
            stale(i.positionAgeS, STATUS_POSITION_STALE_S) -> "Bearing layer: no Remote ID position for ${i.designator}"
            i.allHidden -> "Bearing layer: every source with shading is hidden"
            (i.stats?.used ?: 0) == 0 -> "Bearing layer: no report placed yet"
            else -> "Bearing layer: shading still too faint to show"
        }
        val base = when {
            reason == null -> null
            i.stats == null || i.stats.reportsIn == 0 -> reason
            else -> reason + "\nReports ${i.stats.reportsIn}: placed ${i.stats.used}, no heading ${i.stats.noHeading}, " +
                "no position ${i.stats.noPosition}, late ${i.stats.lateDropped}, gated ${i.stats.gated}"
        }
        val extras = buildList {
            if (i.stats?.rollDistrusted == true) add(BtrxDirectionCue.rollWarning(i.mountCalibrated, i.airborne))
            i.notices.forEach { if (it.isNotEmpty()) add(it) }
        }
        return when {
            base == null && extras.isEmpty() -> null
            base == null -> extras.joinToString("\n")
            extras.isEmpty() -> base
            else -> base + "\n" + extras.joinToString("\n")
        }
    }

    /** pps_x10 above this is not a phase. Round-trip uncertainty at or above this stays on TIME_PONG. */
    const val PPS_X10_MAX = 9999
    const val PPS_MAX_UNCERT_MS = 450L

    fun clockLine(st: BtrxBearingStats): String = when (st.offsetSource) {
        3 -> "Pod clock: aircraft PPS, ±${st.podOffsetErrMs} ms"
        2 -> "Pod clock: TIME_PONG, ±${st.podOffsetErrMs} ms"
        1 -> "Pod clock: arrival minimum (no TIME_PONG yet)"
        else -> "Pod clock: not yet known"
    }

    /**
     * One line when pps_ok changes, and the first time it arrives set.
     * diff is the PPS phase minus the phone sub-second of (t1+t4)/2, wrapped to [-500, 500) ms.
     */
    fun ppsChangeLog(fromOk: Boolean, toOk: Boolean, ppsX10: Int, t1Us: Long, t4Us: Long, source: String): String {
        val phaseUs = ppsX10.toLong() * 100L
        val coarse = (t1Us + t4Us) / 2
        var sub = coarse % 1_000_000L
        if (sub < 0) sub += 1_000_000L
        var diff = phaseUs - sub
        diff %= 1_000_000L
        if (diff < 0) diff += 1_000_000L
        if (diff >= 500_000L) diff -= 1_000_000L
        return "BBCLOCK pps_ok=${if (fromOk) 1 else 0}->${if (toOk) 1 else 0} pps_x10=$ppsX10 " +
            "phase_ms=${ppsTenths(phaseUs)} host_subsec_ms=${ppsTenths(sub)} diff_ms=${ppsTenths(diff)} source=$source"
    }

    private fun ppsTenths(us: Long): String {
        val neg = us < 0
        var t = us / 100
        if (neg) t = -t
        return "${if (neg) "-" else ""}${t / 10}.${t % 10}"
    }
}
