package org.ncssar.rid2caltopo.btrx

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * RC-35 listen mode, new-signal panel, RSSI trend, DJI heading fallback, and search ellipses.
 * Pure aside from [CueSession]'s in-memory state. Android and iOS share the strings, ids, and logs.
 *
 * Scan / Ignore is not [BtrxScan]. Ignore does not write an app ignore or a pod mute. There is
 * no persistent hide of a source first heard while Ignore was on. The next report after Scan
 * is turned on is shown, including that subject.
 *
 * Trend: compare the latest RSSI with the mean of samples at least [TREND_MIN_MS] (3 s) and at
 * most [TREND_WINDOW_MS] (8 s) older. Delta of ±[TREND_DB] (3 dB) or more is Stronger / Weaker.
 * A smaller change, including a 1 dB flicker, is Steady. One sample, or no sample in that
 * window, is Unknown.
 *
 * Search ellipse: an engine estimate is drawn at 2σ even when it is wider than the ±50 m
 * display gate and before 8 effective reports. With no estimate, a provisional ellipse uses
 * the latest live ray: major axis max(120 m, ray length or range) times shrink, minor axis
 * max(80 m, the half-width chord) times the same shrink. shrink is 1/sqrt(reports), floored
 * at 0.25. One report on a 400 m ray is about 400 m by 80 m. A real estimate replaces it and
 * is smaller once the fix tightens. No ray and no estimate: a disk of 400 m times shrink
 * around the label or strongest point. Age at most [BtrxRc34.DROP_MS] (8 s), or the focused
 * source. Between [BtrxRc34.LIVE_MS] (5 s) and 8 s the ellipse is faint. After 8 s it is dropped
 * unless focused. Listen-suppressed and muted sources are not drawn.
 *
 * Heading: cues use DJI SEI camera yaw (camera azimuth minus 90), already fed by
 * [BtrxBearingLayer.onYaw] as pose yaw. Pod roll, pitch, and compass heading are not used for
 * a cue while the IMU is untrusted. `heading_src=pod_imu` only when a trusted pod heading is
 * actually selected. This app does not select one.
 */
object BtrxRc35 {
    const val TREND_MIN_MS = 3_000L
    const val TREND_WINDOW_MS = 8_000L
    const val TREND_DB = 3
    const val LOOK_MS = 3_000L
    const val SUPPRESS_EVERY = 16

    const val PROVISIONAL_MIN_MAJOR_M = 120.0
    const val PROVISIONAL_MIN_MINOR_M = 80.0
    const val NO_RAY_RADIUS_M = 400.0
    const val SHRINK_FLOOR = 0.25

    const val SCAN = "Scan"
    const val IGNORE = "Ignore"
    const val DISMISS = "Dismiss"
    const val FOCUS = "Focus"
    const val NEXT = "Next"

    const val SRC_DJI = "dji_sei_cam"
    const val SRC_POD = "pod_imu"
    const val REASON_ROLL = "roll_distrusted"
    const val REASON_DROPOUT = "dropout"
    const val REASON_UNCAL = "uncal"
    const val REASON_COMPASS = "compass"

    const val GETTING_STRONGER = "Getting stronger"
    const val GETTING_WEAKER = "Getting weaker"
    const val ABOUT_THE_SAME = "About the same"
    const val WATCHING_STRENGTH = "Heard, watching strength"
    const val HEADING_DJI = "Heading: drone camera"
    const val HEADING_POD = "Heading: pod IMU"

    /** Map overlay reads this. Default Scan. A local [CueSession] does not write it. */
    @Volatile var mapCueMode: ListenMode = ListenMode.SCAN
    @Volatile var mapTrends: Map<Int, Trend> = emptyMap()

    enum class ListenMode { SCAN, IGNORE }

    enum class Trend { STRONGER, WEAKER, STEADY, UNKNOWN }

    data class CueGate(
        val show: Boolean,
        val explicitHide: Boolean,
        /** Listen mode never assigns a pod mute slot. */
        val podMuteFromListen: Boolean,
        val keepDespiteBit5: Boolean,
    )

    data class ImuTrust(
        val rollDistrusted: Boolean = false,
        val dropout: Boolean = false,
        val uncalibrated: Boolean = false,
        val compassUntrusted: Boolean = false,
    ) {
        val trusted: Boolean
            get() = !rollDistrusted && !dropout && !uncalibrated && !compassUntrusted

        /** First matching reason, in the BBHEAD order. */
        val reason: String?
            get() = when {
                rollDistrusted -> REASON_ROLL
                dropout -> REASON_DROPOUT
                uncalibrated -> REASON_UNCAL
                compassUntrusted -> REASON_COMPASS
                else -> null
            }
    }

    data class ListenUi(
        val mode: ListenMode = ListenMode.SCAN,
        val broadcasts: Int = 0,
        val distinctSources: Int = 0,
        val cardKey: Long? = null,
        val cardIndex: Int = 0,
        val cardTotal: Int = 0,
        val imuTrusted: Boolean = true,
        val headingSrc: String = SRC_DJI,
        val trends: Map<Int, Trend> = emptyMap(),
    )

    data class SearchEllipse(
        val lat: Double,
        val lon: Double,
        val majorM: Double,
        val minorM: Double,
        val axisDeg: Double,
        val rgb: Int,
        val lines: List<String>,
        val provisional: Boolean,
        val faint: Boolean,
    )

    data class PanelDetail(
        val label: String,
        val company: String? = null,
        val kind: String? = null,
        val address: String? = null,
        val rssi: Int? = null,
        val trend: Trend = Trend.UNKNOWN,
        val firstSeen: String? = null,
        val distance: String? = null,
        val reports: Int? = null,
        val services: String? = null,
        val flags: String? = null,
        val extra: List<String> = emptyList(),
    )

    data class WhereNext(val primary: String, val secondary: String?)

    data class ReplayRow(
        val tMs: Long,
        val srcId: Int,
        val label: String,
        val rssi: Int?,
        val mode: ListenMode = ListenMode.SCAN,
        val report: Boolean = true,
        val appAskedMute: Boolean = false,
        val rowIgnored: Boolean = false,
        val launchMuted: Boolean = false,
        val steerBit5: Boolean = false,
        val muteTableFull: Boolean = false,
        val rollDistrusted: Boolean = false,
        val imuDropout: Boolean = false,
        val uncalibrated: Boolean = false,
        val compassUntrusted: Boolean = false,
        val podHeadingUsed: Boolean = false,
        val rayDeg: Double? = null,
        val halfWidthDeg: Double? = null,
        val rayLengthM: Double? = null,
        val distanceM: Double? = null,
        val reports: Int = 1,
        val addrType: Int = 0,
        val companyId: Int = 0,
        val kind: String = "",
        val estimateMajor1sM: Double? = null,
        val estimateMinor1sM: Double? = null,
        val axisDeg: Double? = null,
        val headingDeg: Double? = null,
        val lat: Double = 39.153069,
        val lon: Double = -121.131366,
        val effectiveReports: Float = 1f,
    )

    data class ReplayFrame(
        val tMs: Long,
        val srcId: Int,
        val mode: ListenMode,
        val cueSuppressed: Boolean,
        val panelVisible: Boolean,
        val panelActions: List<String>,
        val panelIndex: Int,
        val panelTotal: Int,
        val trend: Trend,
        val headingSrc: String,
        val primaryCue: String,
        val ellipseMajorM: Double?,
        val ellipseMinorM: Double?,
        val provisionalLarge: Boolean,
        val listShown: Boolean,
        val podMute: Boolean,
        val broadcasts: Int,
        val distinctSources: Int,
        val distance: String?,
    )

    /** BBDRAW stays on while Ignore hides cues. */
    fun keepDrawLog(listenSuppressed: Boolean): Boolean = listenSuppressed || true

    fun listenLog(mode: ListenMode): String =
        "BBUI listen mode=${if (mode == ListenMode.IGNORE) "ignore" else "scan"} reason=user"

    fun suppressLog(srcId: Int, broadcasts: Int): String =
        "BBUI listen suppress src=$srcId broadcasts=$broadcasts"

    fun panelLog(key: Long, label: String): String = "BBUI panel new_source key=$key label=$label"

    fun toastLog(key: Long, label: String): String = BtrxRc33.toastLog(key, label)

    fun trendLog(srcId: Int, trend: Trend, rssi: Int): String? {
        val dir = when (trend) {
            Trend.STRONGER -> "up"
            Trend.WEAKER -> "down"
            Trend.STEADY -> "flat"
            Trend.UNKNOWN -> return null
        }
        return "BBTREND src=$srcId dir=$dir rssi=$rssi dBm"
    }

    fun ignoringBanner(broadcasts: Int, sources: Int): String =
        "BTRX IGNORING · $broadcasts broadcasts from $sources sources"

    fun ignoringCompact(broadcasts: Int, sources: Int): String =
        "IGNORING $broadcasts / $sources"

    fun ofN(index: Int, total: Int): String = "$index of $total"

    fun headingCaption(src: String): String = when (src) {
        SRC_POD -> "$HEADING_POD (heading_src=$SRC_POD)"
        else -> "$HEADING_DJI (heading_src=$SRC_DJI)"
    }

    fun showCues(
        mode: ListenMode,
        appAskedMute: Boolean,
        rowIgnored: Boolean,
        launchMuted: Boolean,
        steerBit5: Boolean,
        muteTableFull: Boolean,
        ownIgnored: Boolean = false,
        ruleHidden: Boolean = false,
        srcId: Int = 0,
    ): CueGate {
        val mute = BtrxRc34.appRequestedMute(appAskedMute, steerBit5, muteTableFull, srcId)
        val explicit = mute.hidden || rowIgnored || launchMuted || ownIgnored || ruleHidden
        return CueGate(
            show = !explicit && mode == ListenMode.SCAN,
            explicitHide = explicit,
            podMuteFromListen = false,
            keepDespiteBit5 = mute.keepLog != null,
        )
    }

    fun trend(samples: List<Pair<Long, Int>>): Trend {
        if (samples.size < 2) return Trend.UNKNOWN
        val (t, rssi) = samples.last()
        val window = samples.dropLast(1).filter { (at, _) ->
            val age = t - at
            age in TREND_MIN_MS..TREND_WINDOW_MS
        }
        if (window.isEmpty()) return Trend.UNKNOWN
        val base = window.sumOf { it.second } / window.size.toDouble()
        val delta = rssi - base
        return when {
            delta >= TREND_DB -> Trend.STRONGER
            delta <= -TREND_DB -> Trend.WEAKER
            else -> Trend.STEADY
        }
    }

    fun trendToken(trend: Trend): String = when (trend) {
        Trend.STRONGER -> "↑"
        Trend.WEAKER -> "↓"
        else -> ""
    }

    fun trendSentence(trend: Trend, rssi: Int?): String {
        val words = when (trend) {
            Trend.STRONGER -> GETTING_STRONGER
            Trend.WEAKER -> GETTING_WEAKER
            Trend.STEADY -> ABOUT_THE_SAME
            Trend.UNKNOWN -> WATCHING_STRENGTH
        }
        return if (rssi == null) words else "$words · $rssi dBm"
    }

    fun whereNext(classic: String?, imuTrusted: Boolean, trend: Trend, rssi: Int?): WhereNext {
        if (!imuTrusted && classic != null && classic.contains("went quiet")) return WhereNext(classic, null)
        if (imuTrusted) return WhereNext(classic ?: trendSentence(trend, rssi), null)
        val secondary = classic?.takeIf { it.contains("Direction:") || it.startsWith("Where next:") }
        return WhereNext(trendSentence(trend, rssi), secondary)
    }

    /**
     * Pod IMU is untrusted on the same readiness conditions RC-32 / RC-33 already surface:
     * roll distrusted, IMU not answering, mount not calibrated, compass not saved or disturbed.
     * The 10 s dropout hold is applied by the caller before this, so a short dropout stays trusted.
     */
    fun imuTrust(input: BtrxReadiness.Input, report: BtrxReadiness.Report): ImuTrust {
        val ids = (report.fails + report.advisories).map { it.id }.toSet()
        return ImuTrust(
            rollDistrusted = input.rollDistrusted || BtrxReadiness.ID_IMU_ROLL in ids,
            dropout = BtrxReadiness.ID_IMU_OK in report.fails.map { it.id },
            uncalibrated = BtrxReadiness.ID_IMU_MOUNT in report.fails.map { it.id },
            compassUntrusted = BtrxReadiness.ID_IMU_COMPASS in ids || BtrxReadiness.ID_IMU_COMPASS_LIVE in ids,
        )
    }

    /** [podHeadingUsed] is true only when a trusted pod heading is the cue heading. */
    fun headingSrc(trust: ImuTrust, podHeadingUsed: Boolean): String =
        if (trust.trusted && podHeadingUsed) SRC_POD else SRC_DJI

    fun bbhead(src: String, trust: ImuTrust): String =
        if (trust.trusted) "BBHEAD src=$src imu=trusted"
        else "BBHEAD src=$src imu=untrusted reason=${trust.reason}"

    fun addressWord(addrType: Int): String? = when (addrType) {
        0 -> "public"
        1, 2, 3 -> "random"
        else -> null
    }

    /** `First seen N s ago`. */
    fun firstSeen(ageS: Long): String = "First seen $ageS s ago"

    /** Named maker, else the company id. Blank and zero are omitted. */
    fun companyText(maker: String?, companyId: Int): String? =
        maker?.trim()?.takeIf { it.isNotEmpty() } ?: companyId.takeIf { it != 0 }?.let { "0x%04X".format(it) }

    fun distanceText(meters: Double?): String? =
        meters?.let { String.format(java.util.Locale.US, "%.1f m from the drone", it) }

    fun deviceInfoRows(info: BtrxDeviceInfo?): List<String> {
        if (info == null) return emptyList()
        return listOfNotNull(
            labeled("Manufacturer", info.manufacturerName),
            labeled("Model", info.modelNumber),
            labeled("Serial", info.serialNumber),
            labeled("Firmware", info.firmwareRevision),
            labeled("Hardware", info.hardwareRevision),
        )
    }

    fun panelDetailLines(d: PanelDetail): List<String> {
        val lines = ArrayList<String>()
        if (d.label.isNotEmpty()) lines += d.label
        d.company?.trim()?.takeIf { it.isNotEmpty() }?.let { lines += "Company: $it" }
        d.kind?.trim()?.takeIf { it.isNotEmpty() && it != BtrxRc34.UNKNOWN_DEVICE }?.let { lines += it }
        d.address?.let { lines += "Address: $it" }
        val trendBit = trendSentence(d.trend, d.rssi)
        lines += trendBit
        d.firstSeen?.let { lines += it }
        d.distance?.let { lines += it }
        d.reports?.let { lines += "$it reports" }
        d.services?.takeIf { it.isNotEmpty() }?.let { lines += it }
        d.flags?.takeIf { it.isNotEmpty() }?.let { lines += it }
        lines += d.extra.filter { it.isNotEmpty() }
        return lines
    }

    fun panelActions(visible: Boolean, total: Int): List<String> {
        if (!visible) return emptyList()
        val actions = mutableListOf(FOCUS, IGNORE, DISMISS)
        if (total > 1) actions += NEXT
        return actions
    }

    private fun labeled(title: String, value: String?): String? =
        value?.trim()?.takeIf { it.isNotEmpty() }?.let { "$title: $it" }

    fun serviceLine(uuids: Collection<Int>): String? {
        val ids = uuids.filter { it != 0 }.distinct()
        if (ids.isEmpty()) return null
        return "Services: " + ids.joinToString(", ") { "0x%04X".format(it) }
    }

    fun shrink(reports: Int): Double =
        (1.0 / sqrt(reports.coerceAtLeast(1).toDouble())).coerceAtLeast(SHRINK_FLOOR)

    fun destination(lat: Double, lon: Double, bearingDeg: Double, distM: Double): Pair<Double, Double> {
        val r = 6_371_008.8
        val d = distM / r
        val br = Math.toRadians(bearingDeg)
        val p1 = Math.toRadians(lat)
        val l1 = Math.toRadians(lon)
        val p2 = asin(sin(p1) * cos(d) + cos(p1) * sin(d) * cos(br))
        val l2 = l1 + atan2(sin(br) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
        return Math.toDegrees(p2) to Math.toDegrees(l2)
    }

    fun ellipseLines(name: String, trend: Trend, rssi: Int?, reports: Int): List<String> {
        val word = when (trend) {
            Trend.STRONGER -> "stronger"
            Trend.WEAKER -> "weaker"
            Trend.STEADY -> "steady"
            Trend.UNKNOWN -> "rssi"
        }
        val rssiBit = rssi?.let { "$it dBm" }.orEmpty()
        return listOf(name, "$word $rssiBit".trim(), "$reports reports")
    }

    /**
     * Drawable search ellipse, or null when cues are off, the source is older than the live
     * window (unless focused), or there is no geometry. The display-width slider is not an input.
     */
    fun searchEllipse(
        source: BtrxBearingSource,
        nowUs: Long,
        trend: Trend,
        focused: Boolean,
        show: Boolean,
    ): SearchEllipse? {
        if (!show || source.superseded) return null
        val age = BtrxRc34.ageMs(nowUs, source.lastHeardUs)
        if (age > BtrxRc34.DROP_MS && !focused) return null
        val faint = age > BtrxRc34.LIVE_MS
        val reports = maxOf(source.reportsUsed, source.reportsIn, 1)
        val lines = ellipseLines(source.uiName, trend, source.lastRssiDbm, reports)
        val estimate = source.estimate
        if (estimate != null) {
            return SearchEllipse(
                lat = estimate.lat,
                lon = estimate.lon,
                majorM = 2.0 * estimate.axisMajor1sM,
                minorM = 2.0 * estimate.axisMinor1sM,
                axisDeg = estimate.axisMajorDeg.toDouble(),
                rgb = source.rgb,
                lines = lines,
                provisional = false,
                faint = faint,
            )
        }
        val ray = source.latestRay?.takeIf { focused || BtrxRc34.ageMs(nowUs, it.tUs) <= BtrxRc34.DROP_MS }
        if (ray != null) {
            val length = ray.lengthM.toDouble().coerceAtLeast(1.0)
            val range = ray.rangeM?.toDouble()?.takeIf { it > 0.0 } ?: length
            val along = minOf(range, length).coerceAtLeast(1.0)
            val scale = shrink(reports)
            val major = max(PROVISIONAL_MIN_MAJOR_M, along) * scale
            val lateral = 2.0 * along * sin(Math.toRadians(ray.halfWidthDeg.toDouble()))
            val minor = max(PROVISIONAL_MIN_MINOR_M, lateral) * scale
            val (lat, lon) = destination(ray.apexLat, ray.apexLon, ray.centreTrueDeg.toDouble(), along * 0.5)
            return SearchEllipse(lat, lon, major, minor, ray.centreTrueDeg.toDouble(), source.rgb, lines, true, faint)
        }
        val lat = source.labelLat ?: source.strongestLat
        val lon = source.labelLon ?: source.strongestLon
        if (lat == null || lon == null) return null
        val radius = NO_RAY_RADIUS_M * shrink(reports)
        return SearchEllipse(lat, lon, radius, radius, 0.0, source.rgb, lines, true, faint)
    }

    fun publishMapCue(ui: ListenUi) {
        mapCueMode = ui.mode
        mapTrends = ui.trends
    }

    fun replay(rows: List<ReplayRow>): List<ReplayFrame> {
        val session = CueSession()
        return rows.map { session.replayStep(it) }
    }

    /**
     * In-memory Scan / Ignore session. Starts in Scan. Not written to prefs, so a restart
     * is Scan again. Counts reset each time Ignore is entered.
     */
    class CueSession {
        private val _ui = MutableStateFlow(ListenUi())
        val ui: StateFlow<ListenUi> = _ui.asStateFlow()

        private var mode = ListenMode.SCAN
        private var broadcasts = 0
        private val distinct = LinkedHashSet<Int>()
        private val perSrc = HashMap<Int, Int>()
        private val reports = HashMap<Long, Int>()
        private val shownKeys = HashSet<Long>()
        private val queue = ArrayDeque<Long>()
        private val labels = HashMap<Long, String>()
        private val closed = HashSet<Long>()
        private var lookedAt = Long.MIN_VALUE
        private var seeded = false
        private val rssi = HashMap<Int, ArrayDeque<Pair<Long, Int>>>()
        private val trendWas = HashMap<Int, Trend>()
        private var trust = ImuTrust()
        private var podHeadingUsed = false
        private var lastHeadMs = Long.MIN_VALUE
        private var lastHead: String? = null

        val modeNow: ListenMode get() = mode

        fun setMode(next: ListenMode, nowMs: Long): List<String> {
            if (next == mode) return emptyList()
            mode = next
            if (next == ListenMode.IGNORE) {
                broadcasts = 0
                distinct.clear()
                perSrc.clear()
            }
            publish()
            return listOf(listenLog(next))
        }

        fun noteImu(next: ImuTrust, nowMs: Long, podHeading: Boolean = false): String? {
            trust = next
            podHeadingUsed = podHeading
            publish()
            val line = bbhead(headingSrc(next, podHeading), next)
            val due = lastHeadMs == Long.MIN_VALUE || nowMs - lastHeadMs >= 1_000L || nowMs < lastHeadMs || line != lastHead
            if (!due) return null
            lastHeadMs = nowMs
            lastHead = line
            return line
        }

        fun trendOf(srcId: Int): Trend = rssi[srcId]?.let { trend(it.toList()) } ?: Trend.UNKNOWN

        fun closeCard(key: Long, nowMs: Long) {
            if (queue.firstOrNull() == key) queue.removeFirst()
            else queue.remove(key)
            closed += key
            lookedAt = nowMs
            publish()
        }

        fun dismiss(nowMs: Long): String {
            queue.removeFirstOrNull()?.let { closed += it }
            lookedAt = nowMs
            publish()
            return "BBUI tap id=new_source_dismiss scope=session"
        }

        fun next(nowMs: Long) {
            if (queue.size < 2) return
            queue.addLast(queue.removeFirst())
            lookedAt = nowMs
            publish()
        }

        fun observe(
            sources: List<BtrxBearingSource>,
            nowMs: Long,
            nowUs: Long,
            hiddenKeys: Set<Long>,
            followKeys: Set<Long>,
            focusKey: Long,
            seedIfFirst: Boolean,
        ): List<String> {
            if (seedIfFirst && !seeded) {
                seeded = true
                for (s in sources) {
                    if (BtrxRc34.ageMs(nowUs, s.firstHeardUs) > BtrxRc34.LIVE_MS) {
                        shownKeys += s.key
                        reports[s.key] = s.reportsIn
                    }
                }
            }
            val logs = ArrayList<String>()
            val ordered = sources.sortedBy { it.lastHeardUs }
            for (s in ordered) {
                if (s.superseded) continue
                val prev = reports[s.key]
                val delta = if (prev == null) 1 else (s.reportsIn - prev).coerceAtLeast(0)
                reports[s.key] = s.reportsIn
                val explicit = s.ignored || s.key in hiddenKeys || s.key in followKeys ||
                    BtrxRc34.appRequestedMute(s.muted, steerBit5 = false, muteTableFull = false, s.srcId).hidden
                val gate = showCues(
                    mode = mode,
                    appAskedMute = s.muted,
                    rowIgnored = s.key in hiddenKeys || s.ignored,
                    launchMuted = s.launch && s.muted,
                    steerBit5 = false,
                    muteTableFull = false,
                    ownIgnored = s.ignored,
                    ruleHidden = s.key in hiddenKeys,
                    srcId = s.srcId,
                )
                if (delta > 0) noteRssi(s.srcId, nowMs, s.lastRssiDbm, logs)
                if (mode == ListenMode.IGNORE && !explicit && delta > 0) {
                    broadcasts += delta
                    if (s.srcId != 0) distinct += s.srcId
                    val n = perSrc.getOrDefault(s.srcId, 0) + delta
                    val prevBucket = perSrc.getOrDefault(s.srcId, 0) / SUPPRESS_EVERY
                    perSrc[s.srcId] = n
                    if (s.srcId != 0 && (n == delta || n / SUPPRESS_EVERY != prevBucket)) logs += suppressLog(s.srcId, n)
                }
                if (gate.show && delta > 0 && s.key !in shownKeys && s.key != focusKey && s.key !in closed) {
                    shownKeys += s.key
                    if (enqueue(nowMs, s.key, s.uiName)) {
                        logs += toastLog(s.key, s.uiName)
                        logs += panelLog(s.key, s.uiName)
                    }
                } else if (gate.show && s.key in shownKeys) {
                    labels[s.key] = s.uiName
                }
            }
            publish()
            return logs
        }

        fun replayStep(row: ReplayRow): ReplayFrame {
            if (row.mode != mode) setMode(row.mode, row.tMs)
            val rowTrust = ImuTrust(row.rollDistrusted, row.imuDropout, row.uncalibrated, row.compassUntrusted)
            trust = rowTrust
            podHeadingUsed = row.podHeadingUsed
            val source = replaySource(row)
            val hidden = if (row.rowIgnored) setOf(source.key) else emptySet()
            if (row.report) observe(listOf(source), row.tMs, 0L, hidden, emptySet(), 0L, seedIfFirst = false)
            val gate = showCues(
                mode = mode,
                appAskedMute = row.appAskedMute,
                rowIgnored = row.rowIgnored,
                launchMuted = row.launchMuted,
                steerBit5 = row.steerBit5,
                muteTableFull = row.muteTableFull,
                srcId = row.srcId,
            )
            val trend = if (row.report) trendOf(row.srcId) else Trend.UNKNOWN
            val classic = if (!gate.show || !row.report) null else {
                val yaw = row.headingDeg
                BtrxDirectionCue.line(source, yaw, 0L)
            }
            val where = whereNext(classic, rowTrust.trusted, trend, row.rssi)
            val shown = gate.show && row.report
            val ellipse = searchEllipse(source, 0L, trend, focused = false, show = shown)
            val card = _ui.value.cardKey
            val visible = shown && card == source.key
            publish()
            return ReplayFrame(
                tMs = row.tMs,
                srcId = row.srcId,
                mode = mode,
                cueSuppressed = !shown,
                panelVisible = visible,
                panelActions = panelActions(visible, _ui.value.cardTotal),
                panelIndex = if (visible) _ui.value.cardIndex else 0,
                panelTotal = _ui.value.cardTotal,
                trend = trend,
                headingSrc = headingSrc(rowTrust, row.podHeadingUsed),
                primaryCue = if (shown) where.primary else "",
                ellipseMajorM = ellipse?.majorM,
                ellipseMinorM = ellipse?.minorM,
                provisionalLarge = ellipse?.provisional == true && (ellipse.majorM >= 200.0),
                listShown = shown,
                podMute = false,
                broadcasts = broadcasts,
                distinctSources = distinct.size,
                distance = if (visible) distanceText(row.distanceM) else null,
            )
        }

        private fun noteRssi(srcId: Int, tMs: Long, value: Int?, logs: MutableList<String>) {
            if (srcId == 0 || value == null) return
            val q = rssi.getOrPut(srcId) { ArrayDeque() }
            val last = q.lastOrNull()
            if (last != null && tMs <= last.first) return
            q.addLast(tMs to value)
            while (q.size > 48) q.removeFirst()
            val now = trend(q.toList())
            if (trendWas.put(srcId, now) != now) trendLog(srcId, now, value)?.let { logs += it }
        }

        /** @return true when this key became the visible card and should be logged. */
        private fun enqueue(nowMs: Long, key: Long, label: String): Boolean {
            labels[key] = label
            if (key in queue) return false
            if (queue.isEmpty() || lookedAt == Long.MIN_VALUE || nowMs - lookedAt >= LOOK_MS) {
                queue.addFirst(key)
                lookedAt = nowMs
                return true
            }
            queue.addLast(key)
            return false
        }

        private fun publish() {
            val visible = if (mode == ListenMode.IGNORE) null else queue.firstOrNull()
            val index = if (visible == null) 0 else 1
            _ui.value = ListenUi(
                mode = mode,
                broadcasts = broadcasts,
                distinctSources = distinct.size,
                cardKey = visible,
                cardIndex = index,
                cardTotal = if (mode == ListenMode.IGNORE) 0 else queue.size,
                imuTrusted = trust.trusted,
                headingSrc = headingSrc(trust, podHeadingUsed),
                trends = rssi.mapValues { trend(it.value.toList()) },
            )
        }

        private fun replaySource(row: ReplayRow): BtrxBearingSource {
            val flags = when {
                row.launchMuted || row.appAskedMute -> BtrxBearingNative.SRC_MUTED
                row.rowIgnored -> BtrxBearingNative.SRC_IGNORED
                else -> 0
            } or if (row.launchMuted) BtrxBearingNative.SRC_LAUNCH else 0
            val ray = row.rayDeg?.let { deg ->
                BtrxBearingRay(
                    apexLat = row.lat, apexLon = row.lon, centreTrueDeg = deg.toFloat(),
                    halfWidthDeg = (row.halfWidthDeg ?: 10.0).toFloat(),
                    lengthM = (row.rayLengthM ?: 400.0).toFloat(),
                    mirrorTrueDeg = null, tUs = 0L, ambiguous = false, rangeM = null,
                )
            }
            val estimate = if (row.estimateMajor1sM != null && row.estimateMinor1sM != null) {
                BtrxBearingEstimate(
                    row.lat, row.lon,
                    row.estimateMajor1sM.toFloat(), row.estimateMinor1sM.toFloat(),
                    (row.axisDeg ?: 0.0).toFloat(),
                    false, row.lat, row.lon, 0f,
                )
            } else null
            return BtrxBearingSource(
                index = 0, key = row.srcId.toLong(), shortId = row.label, provisional = false, devClass = 0,
                rgb = 0xE65100, flags = flags, firstHeardUs = 0L, lastHeardUs = 0L,
                reportsIn = row.reports, reportsUsed = row.reports, reportsInWindow = row.reports,
                peakAlpha = 1f, estimate = estimate, latestRay = ray, srcId = row.srcId,
                lastRssiDbm = row.rssi, companyId = row.companyId,
                modelKind = BtrxIdentText.MODEL_MFG_TYPE, model = 0x42, addrType = row.addrType,
                effectiveReports = row.effectiveReports, shortLabel = row.label,
                labelLat = if (ray == null && estimate == null) row.lat else null,
                labelLon = if (ray == null && estimate == null) row.lon else null,
            )
        }
    }
}
