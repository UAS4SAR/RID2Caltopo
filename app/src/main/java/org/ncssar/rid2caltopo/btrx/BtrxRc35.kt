package org.ncssar.rid2caltopo.btrx

import java.util.Locale
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * RC-35 listen mode, new-signal panel, RSSI trend, DJI heading fallback, and search ellipses.
 * Pure aside from [CueSession]'s in-memory state. Android and iOS share the strings, ids, and logs.
 *
 * Scan / Ignore is not [BtrxScan]. Ignore does not write an app ignore or a pod mute.
 * Every launch starts in Ignore. Reports while Ignore is on are counted and not shown.
 * Switching to Scan clears the panel queue so only reports after the switch are shown.
 *
 * Trend: compare the latest RSSI with the mean of samples at least [TREND_MIN_MS] (3 s) and at
 * most [TREND_WINDOW_MS] (8 s) older. Delta of ±[TREND_DB] (3 dB) or more is Stronger / Weaker.
 * A smaller change, including a 1 dB flicker, is Steady. One sample, or no sample in that
 * window, is Unknown.
 *
 * Search ellipse: an engine estimate (est present) is drawn at 2σ even when it is wider than
 * the ±50 m display gate. Both 2σ semi-axes are raised to the heading-error floor
 * ([BtrxEllipseFloor]) when the latest ray apex has a finite great-circle range to the fix.
 * With no estimate, a provisional ellipse is least squares on rays
 * from different aircraft positions: at least 3 rays, baselines at least 50 m, and at least
 * 20° of bearing spread. It is large on a short arc and smaller once the aircraft has gone
 * around the source. Unfocused ellipses stay past 8 s, dim after 60 s without reports, and
 * drop after 10 min or when that source is ignored. Listen-suppressed sources are not drawn.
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
    /** New-signal card. The Scan/Ignore listen chip does not use this label. */
    const val IGNORE = "Mute"
    /** Accessibility name for the panel ×. The button itself is [CLOSE_MARK]. */
    const val DISMISS = "Dismiss"
    const val CLOSE_MARK = "×"
    const val FOCUS = "Focus"
    const val NEXT = "Next"
    const val CHIP_A11Y = "Scan or mute new signals"
    const val CHIP_HEIGHT_DP = 32
    const val BREAKPOINT_DP = 600
    const val CHIP_SCAN_RGB = 0x2E7D32
    const val CHIP_IGNORE_RGB = 0x424242
    const val CHIP_AMBER_RGB = 0xFFB300
    const val ELLIPSE_MIN_RAYS = 3
    /** STEER rays share this sigma, so 1/sigma² leaves their relative weights as they are today. */
    const val STEER_RAY_SIGMA_DEG = 10.0
    const val DETECT2_SIGMA_MIN_DEG = 25.0
    /** A DETECT2 observation counts as half a ray toward [ELLIPSE_MIN_RAYS]. */
    const val DETECT2_RAY_FRACTION = 0.5
    const val ELLIPSE_MIN_BASE_M = 50.0
    const val ELLIPSE_MIN_SPREAD_DEG = 20.0
    /**
     * Display cap for a drawn search ellipse or estimate ring, 2-sigma semi-major metres.
     * The engine may still publish an estimate up to est_max_axis_2s_m (160).
     */
    const val ELLIPSE_MAX_ESTIMATE_MAJOR_M = 100.0
    /** A drawn estimate stays visible until its 2-sigma semi-major exceeds this. */
    const val ELLIPSE_ESTIMATE_HYSTERESIS_MAJOR_M = 110.0
    /** Provisional (non-engine) 2-sigma semi-major above this is not drawn. */
    const val ELLIPSE_MAX_PROVISIONAL_MAJOR_M = ELLIPSE_MAX_ESTIMATE_MAJOR_M
    const val ELLIPSE_DIM_MS = 60_000L
    const val ELLIPSE_DROP_MS = 600_000L
    const val BELL_EVERY_MS = 5_000L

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

    /** Map overlay reads this. Default Ignore at process start. A local [CueSession] does not write it. */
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
        val mode: ListenMode = ListenMode.IGNORE,
        val broadcasts: Int = 0,
        val distinctSources: Int = 0,
        val cardKey: Long? = null,
        val cardIndex: Int = 0,
        val cardTotal: Int = 0,
        /** New sources queued while a signal is focused. Zero when the panel may show. */
        val queuedNew: Int = 0,
        val imuTrusted: Boolean = true,
        val headingSrc: String = SRC_DJI,
        val trends: Map<Int, Trend> = emptyMap(),
    )

    /**
     * One aircraft position and the true bearing heard there.
     * [sigmaDeg] is the bearing uncertainty. STEER rays use [STEER_RAY_SIGMA_DEG].
     * DETECT2 rays use max(2 × the engine half-width, [DETECT2_SIGMA_MIN_DEG]) and [detect2] is set.
     */
    data class RayObs(
        val lat: Double,
        val lon: Double,
        val bearingDeg: Double,
        val tMs: Long,
        val sigmaDeg: Double = STEER_RAY_SIGMA_DEG,
        val detect2: Boolean = false,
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
        /** Unfocused ellipses use a 1.5 dp stroke. */
        val thin: Boolean = false,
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

    fun listenLog(mode: ListenMode, reason: String = "user"): String =
        "BBUI listen mode=${if (mode == ListenMode.IGNORE) "ignore" else "scan"} reason=$reason"

    /** Every 16th dropped broadcast for one src id. Replaces `listen suppress`. */
    fun dropLog(srcId: Int, n: Int): String = "BBUI listen drop src=$srcId n=$n"

    fun chipLabel(ui: ListenUi): String = when (ui.mode) {
        ListenMode.IGNORE -> if (ui.distinctSources <= 0) "IGNORE" else "IGNORE · ${ui.distinctSources}"
        ListenMode.SCAN -> if (ui.queuedNew > 0) "SCAN · +${ui.queuedNew} new" else "SCAN"
    }

    /** One strength line for the compact new-signal card. */
    fun panelStrength(trend: Trend, rssi: Int?): String = trendSentence(trend, rssi)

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
        val actions = mutableListOf(FOCUS, IGNORE, CLOSE_MARK)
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

    /**
     * "N reports", plus " · last heard m:ss ago" once [lastHeardUs] is more than
     * [BtrxQuietReason.QUIET_S] old. The phrase matches [BtrxBearingView.panelHeard].
     */
    fun reportsLine(reports: Int, nowUs: Long, lastHeardUs: Long): String {
        val base = "$reports reports"
        val ageS = BtrxStaleness.ageS(nowUs, lastHeardUs)
        if (ageS <= BtrxQuietReason.QUIET_S) return base
        return "$base · last heard ${BtrxQuietReason.clockSeconds(ageS)} ago"
    }

    fun ellipseLines(
        name: String,
        trend: Trend,
        rssi: Int?,
        reports: Int,
        nowUs: Long? = null,
        lastHeardUs: Long? = null,
    ): List<String> {
        val word = when (trend) {
            Trend.STRONGER -> "stronger"
            Trend.WEAKER -> "weaker"
            Trend.STEADY -> "steady"
            Trend.UNKNOWN -> "rssi"
        }
        val rssiBit = rssi?.let { "$it dBm" }.orEmpty()
        val reportsText = if (nowUs != null && lastHeardUs != null) reportsLine(reports, nowUs, lastHeardUs) else "$reports reports"
        return listOf(name, "$word $rssiBit".trim(), reportsText)
    }

    /**
     * Drawable search ellipse, or null when cues are off or there is no fix. An engine estimate
     * wins. Otherwise [EllipseBook] rays are solved app-side. Unfocused ellipses are not dropped
     * at 8 s. The display-width slider is not an input.
     */
    fun searchEllipse(
        source: BtrxBearingSource,
        nowUs: Long,
        trend: Trend,
        focused: Boolean,
        show: Boolean,
        name: String = source.uiName,
        displayGate: Boolean = true,
    ): SearchEllipse? {
        if (!show || source.superseded || source.ignored) return null
        val age = BtrxRc34.ageMs(nowUs, source.lastHeardUs)
        if (!focused && age > ELLIPSE_DROP_MS) return null
        val faint = !focused && age > ELLIPSE_DIM_MS
        val reports = maxOf(source.reportsUsed, source.reportsIn, 1)
        val lines = ellipseLines(name, trend, source.lastRssiDbm, reports, nowUs, source.lastHeardUs)
        val estimate = source.estimate
        if (estimate != null) {
            val major2s = 2.0 * estimate.axisMajor1sM
            if (displayGate && !BtrxEstimateDisplayState.allows(source.key, major2s)) return null
            return SearchEllipse(
                lat = estimate.lat,
                lon = estimate.lon,
                majorM = major2s,
                minorM = 2.0 * estimate.axisMinor1sM,
                axisDeg = estimate.axisMajorDeg.toDouble(),
                rgb = source.rgb,
                lines = lines,
                provisional = false,
                faint = faint,
                thin = !focused,
            )
        }
        return provisionalEllipse(
            EllipseBook.rays(source.srcId),
            nowMs = nowUs / 1000L,
            focused = focused,
            rgb = source.rgb,
            lines = lines,
            srcId = source.srcId,
        )?.copy(faint = faint, thin = !focused)
    }

    /**
     * Least squares of bearing lines. Null until there are [ELLIPSE_MIN_RAYS] rays, a baseline of
     * [ELLIPSE_MIN_BASE_M], and [ELLIPSE_MIN_SPREAD_DEG] of bearing spread. [nowMs] uses the same
     * clock as [RayObs.tMs].
     */
    fun provisionalEllipse(
        rays: List<RayObs>,
        nowMs: Long,
        focused: Boolean,
        rgb: Int,
        lines: List<String>,
        srcId: Int = 1,
    ): SearchEllipse? {
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxFits && org.ncssar.rid2caltopo.core.R2cNative.available) {
            val fitted = org.ncssar.rid2caltopo.core.R2cNative.fitProvisional(
                srcId = srcId,
                rays = rays,
                apexLat = rays.maxByOrNull { it.tMs }?.lat,
                apexLon = rays.maxByOrNull { it.tMs }?.lon,
                nowMs = nowMs,
                focused = focused,
            )
            return fitted?.let {
                SearchEllipse(
                    lat = it.lat,
                    lon = it.lon,
                    majorM = it.majorM,
                    minorM = it.minorM,
                    axisDeg = it.axisDeg,
                    rgb = rgb,
                    lines = lines,
                    provisional = true,
                    faint = !focused && (nowMs - (rays.maxOfOrNull { r -> r.tMs } ?: nowMs)).coerceAtLeast(0L) > ELLIPSE_DIM_MS,
                    thin = !focused,
                )
            }
        }
        if (rayCount(rays) + 1e-9 < ELLIPSE_MIN_RAYS) return null
        val apex = rays.reduce { a, b -> if (b.tMs >= a.tMs) b else a }
        val age = (nowMs - apex.tMs).coerceAtLeast(0L)
        if (!focused && age > ELLIPSE_DROP_MS) return null
        val baseline = maxBaselineM(rays)
        if (baseline < ELLIPSE_MIN_BASE_M) return null
        val spread = bearingSpreadDeg(rays)
        if (spread < ELLIPSE_MIN_SPREAD_DEG) return null
        val fix = intersectRays(rays) ?: return null
        val tightness = (spread / ELLIPSE_MIN_SPREAD_DEG) * (baseline / ELLIPSE_MIN_BASE_M)
        val inflate = sigmaInflate(rays)
        val rawMajor = ((480.0 / tightness) * inflate).coerceIn(30.0, 700.0)
        val rawMinor = rawMajor * (ELLIPSE_MIN_SPREAD_DEG / spread).coerceIn(0.2, 1.0)
        // Latest ray apex to the fix. A missing finite range applies no heading floor.
        val range = BtrxEllipseFloor.rangeM(apex.lat, apex.lon, fix.first, fix.second)
        val (major, minor) = BtrxEllipseFloor.floored2s(rawMajor, rawMinor, range)
        if (major > ELLIPSE_MAX_PROVISIONAL_MAJOR_M) return null
        val faint = !focused && age > ELLIPSE_DIM_MS
        return SearchEllipse(
            lat = fix.first,
            lon = fix.second,
            majorM = major,
            minorM = minor,
            axisDeg = rays.last().bearingDeg,
            rgb = rgb,
            lines = lines,
            provisional = true,
            faint = faint,
            thin = !focused,
        )
    }

    fun bearingSpreadDeg(rays: List<RayObs>): Double {
        var spread = 0.0
        for (i in rays.indices) {
            for (j in i + 1 until rays.size) {
                spread = max(spread, angleDeltaDeg(rays[i].bearingDeg, rays[j].bearingDeg))
            }
        }
        return spread
    }

    fun maxBaselineM(rays: List<RayObs>): Double {
        var best = 0.0
        for (i in rays.indices) {
            for (j in i + 1 until rays.size) {
                best = max(best, metersBetween(rays[i].lat, rays[i].lon, rays[j].lat, rays[j].lon))
            }
        }
        return best
    }

    /** Normal equations of the bearing lines in local east/north. Null when the rays are parallel. */
    fun intersectRays(rays: List<RayObs>): Pair<Double, Double>? {
        if (rays.isEmpty()) return null
        val lat0 = rays.sumOf { it.lat } / rays.size
        val lon0 = rays.sumOf { it.lon } / rays.size
        var a00 = 0.0
        var a01 = 0.0
        var a11 = 0.0
        var b0 = 0.0
        var b1 = 0.0
        // Mean weight is 1, so equal sigmas match the unweighted fit (the det scale stays put).
        val meanW = rays.sumOf { 1.0 / (it.sigmaDeg * it.sigmaDeg).coerceAtLeast(1e-6) } / rays.size
        for (r in rays) {
            val w = (1.0 / (r.sigmaDeg * r.sigmaDeg).coerceAtLeast(1e-6)) / meanW
            val th = Math.toRadians(r.bearingDeg)
            val eastN = -sin(th)
            val northN = cos(th)
            val (east, north) = localEn(lat0, lon0, r.lat, r.lon)
            a00 += w * eastN * eastN
            a01 += w * eastN * northN
            a11 += w * northN * northN
            val along = eastN * east + northN * north
            b0 += w * eastN * along
            b1 += w * northN * along
        }
        val det = a00 * a11 - a01 * a01
        if (kotlin.math.abs(det) < 1e-4) return null
        val east = (b0 * a11 - a01 * b1) / det
        val north = (a00 * b1 - a01 * b0) / det
        val lat = lat0 + north / 111_320.0
        val lon = lon0 + east / (111_320.0 * cos(Math.toRadians(lat0)).coerceAtLeast(0.2))
        return lat to lon
    }

    /** STEER counts 1. DETECT2 counts [DETECT2_RAY_FRACTION]. */
    fun rayCount(rays: List<RayObs>): Double =
        rays.sumOf { if (it.detect2) DETECT2_RAY_FRACTION else 1.0 }

    /** Larger sigma than a STEER ray inflates the axes. Equal STEER sigmas leave the size unchanged. */
    private fun sigmaInflate(rays: List<RayObs>): Double {
        if (rays.isEmpty()) return 1.0
        val ref = 1.0 / (STEER_RAY_SIGMA_DEG * STEER_RAY_SIGMA_DEG)
        val mean = rays.sumOf { 1.0 / (it.sigmaDeg * it.sigmaDeg).coerceAtLeast(1e-6) } / rays.size
        return sqrt(ref / mean).coerceAtLeast(1.0)
    }

    private fun angleDeltaDeg(a: Double, b: Double): Double {
        var d = kotlin.math.abs(a - b) % 360.0
        if (d > 180.0) d = 360.0 - d
        return d
    }

    private fun localEn(lat0: Double, lon0: Double, lat: Double, lon: Double): Pair<Double, Double> {
        val north = (lat - lat0) * 111_320.0
        val east = (lon - lon0) * 111_320.0 * cos(Math.toRadians(lat0))
        return east to north
    }

    private fun metersBetween(lat: Double, lon: Double, lat2: Double, lon2: Double): Double {
        val (east, north) = localEn(lat, lon, lat2, lon2)
        return kotlin.math.hypot(east, north)
    }

    /**
     * Rays accumulated while Scan is on. Cleared when Scan is entered. The overlay and
     * [searchEllipse] read it. Ignore does not add rays.
     */
    object EllipseBook {
        private val lock = Any()
        private val rays = HashMap<Int, ArrayDeque<RayObs>>()
        private val lastLogMs = HashMap<Int, Long>()
        private val lastSig = HashMap<Int, String>()
        private val uncMs = HashMap<Int, Long>()

        /** Copy [from]'s rays onto [to] so a carried track keeps its ellipse history. */
        fun carry(from: Int, to: Int) {
            if (from == 0 || to == 0 || from == to) return
            synchronized(lock) {
                val old = rays[from] ?: return
                val q = rays.getOrPut(to) { ArrayDeque() }
                val merged = ArrayDeque<RayObs>()
                merged.addAll(old)
                merged.addAll(q)
                while (merged.size > 64) merged.removeFirst()
                rays[to] = merged
            }
        }

        fun drop(srcId: Int) = synchronized(lock) {
            rays.remove(srcId)
            lastLogMs.remove(srcId)
            lastSig.remove(srcId)
            uncMs.remove(srcId)
        }

        fun clear() = synchronized(lock) {
            rays.clear()
            lastLogMs.clear()
            lastSig.clear()
            uncMs.clear()
        }

        /**
         * Keyed only by src_id. A STEER extra has no MAC; do not key it by a zero or invented address.
         */
        fun add(
            srcId: Int,
            lat: Double,
            lon: Double,
            bearingDeg: Double,
            tMs: Long,
            sigmaDeg: Double = STEER_RAY_SIGMA_DEG,
            detect2: Boolean = false,
        ) {
            if (srcId == 0) return
            synchronized(lock) {
                val q = rays.getOrPut(srcId) { ArrayDeque() }
                if (detect2 && q.any { it.detect2 && it.tMs == tMs }) return
                val last = q.lastOrNull()
                if (last != null && last.tMs == tMs && last.lat == lat && last.lon == lon && last.bearingDeg == bearingDeg) return
                q.addLast(RayObs(lat, lon, bearingDeg, tMs, sigmaDeg, detect2))
                while (q.size > 64) q.removeFirst()
            }
        }

        /** A STEER extra has src_id and no MAC. The book key is that src_id, same as a DETECT2 hash of (mac, addr_type). */
        fun addSteerExtra(
            srcId: Int,
            lat: Double,
            lon: Double,
            bearingDeg: Double,
            tMs: Long,
            sigmaDeg: Double = STEER_RAY_SIGMA_DEG,
        ) = add(srcId, lat, lon, bearingDeg, tMs, sigmaDeg, detect2 = false)

        /** Uncertainty of the latest DETECT2 sample for [srcId], appended on the next BBELL line. */
        fun noteDetect2Uncertainty(srcId: Int, uncertaintyMs: Long) {
            if (srcId == 0) return
            synchronized(lock) { uncMs[srcId] = uncertaintyMs }
        }

        fun rays(srcId: Int): List<RayObs> = synchronized(lock) { rays[srcId]?.toList().orEmpty() }

        /**
         * On change, at most once per 5 s per source.
         * [lat] and [lon] are the search-ellipse center actually drawn. They are not logged.
         */
        @Suppress("UNUSED_PARAMETER")
        fun bell(
            srcId: Int,
            n: Int,
            spreadDeg: Double,
            majorM: Double,
            minorM: Double,
            kind: String,
            nowMs: Long,
            lat: Double,
            lon: Double,
        ): String? {
            val sig = "$n ${spreadDeg.toInt()} ${majorM.toInt()} ${minorM.toInt()} $kind"
            synchronized(lock) {
                val prev = lastLogMs[srcId]
                if (lastSig[srcId] == sig) return null
                if (prev != null && nowMs >= prev && nowMs - prev < BELL_EVERY_MS) return null
                lastLogMs[srcId] = nowMs
                lastSig[srcId] = sig
            }
            val d2 = synchronized(lock) { rays[srcId]?.count { it.detect2 } ?: 0 }
            val unc = synchronized(lock) { uncMs[srcId] }
            val tail = if (unc != null) " unc_ms=$unc" else ""
            val center = " ctr=<redacted>"
            return "BBELL src=$srcId rays=$n spread=${"%.0f".format(Locale.US, spreadDeg)} maj2s=${"%.0f".format(Locale.US, majorM)} min2s=${"%.0f".format(Locale.US, minorM)} kind=$kind d2=$d2$center$tail"
        }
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
     * In-memory Scan / Ignore session. Starts in Ignore. Not written to prefs, so every
     * process starts in Ignore. Drop counts reset each time Ignore is entered. Entering
     * Scan clears the panel queue and [arrivedSinceScan].
     */
    class CueSession {
        private val _ui = MutableStateFlow(ListenUi())
        val ui: StateFlow<ListenUi> = _ui.asStateFlow()

        private var mode = ListenMode.IGNORE
        private var broadcasts = 0
        private val distinct = LinkedHashSet<Int>()
        private val perSrc = HashMap<Int, Int>()
        private val reports = HashMap<Long, Int>()
        private val shownKeys = HashSet<Long>()
        private val sinceScan = LinkedHashSet<Long>()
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
        private var focusKey = 0L
        private var scanReset = false

        val modeNow: ListenMode get() = mode

        /** Distinct sources observed after the latest switch to Scan. */
        val arrivedSinceScan: Int get() = sinceScan.size

        /** True once after a switch to Scan, so the caller can reset the bearing engine. */
        fun consumeScanReset(): Boolean = scanReset.also { scanReset = false }

        /** Process start. Drops queued cards and heard-source counts. Mode returns to Ignore. */
        fun clearForLaunch() {
            mode = ListenMode.IGNORE
            broadcasts = 0
            distinct.clear()
            perSrc.clear()
            reports.clear()
            shownKeys.clear()
            sinceScan.clear()
            queue.clear()
            labels.clear()
            closed.clear()
            lookedAt = Long.MIN_VALUE
            seeded = false
            rssi.clear()
            trendWas.clear()
            focusKey = 0L
            scanReset = false
            publish()
        }

        fun setMode(next: ListenMode, nowMs: Long): List<String> {
            if (next == mode) return emptyList()
            mode = next
            if (next == ListenMode.IGNORE) {
                broadcasts = 0
                distinct.clear()
                perSrc.clear()
            } else {
                queue.clear()
                shownKeys.clear()
                sinceScan.clear()
                scanReset = true
            }
            publish()
            return listOf(listenLog(next))
        }

        /**
         * One broadcast dropped before it reached the bearing engine. Returns a log line on
         * every 16th drop of that src id.
         */
        fun noteDrop(srcId: Int): String? {
            if (mode != ListenMode.IGNORE || srcId == 0) return null
            broadcasts++
            distinct += srcId
            val n = perSrc.getOrDefault(srcId, 0) + 1
            perSrc[srcId] = n
            publish()
            return if (n % SUPPRESS_EVERY == 0) dropLog(srcId, n) else null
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
            val wasFocused = this.focusKey != 0L
            this.focusKey = focusKey
            if (wasFocused && this.focusKey == 0L) lookedAt = nowMs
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
                    if (s.srcId != 0 && n / SUPPRESS_EVERY != prevBucket && n / SUPPRESS_EVERY > 0) logs += dropLog(s.srcId, n)
                }
                if (mode == ListenMode.SCAN && delta > 0 && !explicit) sinceScan += s.key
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
            if (focusKey != 0L) {
                queue.addFirst(key)
                return false
            }
            if (queue.isEmpty() || lookedAt == Long.MIN_VALUE || nowMs - lookedAt >= LOOK_MS) {
                queue.addFirst(key)
                lookedAt = nowMs
                return true
            }
            val head = queue.removeFirst()
            queue.addFirst(key)
            queue.addFirst(head)
            return false
        }

        private fun publish() {
            val showPanel = mode == ListenMode.SCAN && focusKey == 0L
            val visible = if (showPanel) queue.firstOrNull() else null
            val index = if (visible == null) 0 else 1
            _ui.value = ListenUi(
                mode = mode,
                broadcasts = broadcasts,
                distinctSources = distinct.size,
                cardKey = visible,
                cardIndex = index,
                cardTotal = if (showPanel) queue.size else 0,
                queuedNew = if (mode == ListenMode.SCAN && focusKey != 0L) queue.size else 0,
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

/**
 * Heading-error floor shared by the drawn search ellipse, its ±m label, BBDRAW, and BBELL.
 * Both 2σ semi-axes rise to at least [floorM] of the great-circle range from the latest ray
 * apex to the fix. No ray, or a non-finite range, leaves the axes alone. 1σ axes are half of that.
 */
object BtrxEllipseFloor {
    /** assumed, not measured; conservative until a measured estimate exists */
    const val HEADING_SIGMA_DEG = 8.0

    private const val EARTH_RADIUS_M = 6_371_008.8

    /** 2σ semi-axis floor in metres at [rangeM] from the ray apex. */
    fun floorM(rangeM: Double): Double =
        rangeM * tan(Math.toRadians(HEADING_SIGMA_DEG))

    /**
     * Great-circle metres from the ray apex to the fix.
     * Null when an input or the distance is not finite.
     */
    fun rangeM(apexLat: Double, apexLon: Double, fixLat: Double, fixLon: Double): Double? {
        if (!apexLat.isFinite() || !apexLon.isFinite() || !fixLat.isFinite() || !fixLon.isFinite()) return null
        val lat1 = Math.toRadians(apexLat)
        val lat2 = Math.toRadians(fixLat)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(fixLon - apexLon)
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
        val distance = EARTH_RADIUS_M * 2 * atan2(sqrt(h), sqrt((1.0 - h).coerceAtLeast(0.0)))
        return distance.takeIf { it.isFinite() }
    }

    /** 2σ semi-axes. Major stays >= minor. A null or non-finite [rangeM] applies no floor. */
    fun floored2s(majorM: Double, minorM: Double, rangeM: Double?): Pair<Double, Double> {
        if (rangeM == null || !rangeM.isFinite()) return majorM to minorM
        val floor = floorM(rangeM)
        var major = max(majorM, floor)
        val minor = max(minorM, floor)
        if (major < minor) major = minor
        return major to minor
    }

    /** 1σ semi-axes. Each is half the floored 2σ axis. */
    fun floored1s(major1sM: Double, minor1sM: Double, rangeM: Double?): Pair<Double, Double> {
        val (major2s, minor2s) = floored2s(2.0 * major1sM, 2.0 * minor1sM, rangeM)
        return major2s / 2.0 to minor2s / 2.0
    }
}
