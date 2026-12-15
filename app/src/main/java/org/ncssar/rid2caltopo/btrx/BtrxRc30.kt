package org.ncssar.rid2caltopo.btrx

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Map, dialog, chip, banner and log label (RC-30). An advertised name wins over the
 * make/model rule. Two current sources that would show the same text get ` #2`, ` #3`, …
 * in first-heard order.
 */
object BtrxSourceLabel {
    const val MAX_CHARS = 20
    private const val ELLIPSIS = "…"

    /** Control characters removed, whitespace collapsed and trimmed, then at most [MAX_CHARS]. */
    fun sanitize(raw: String): String {
        val collapsed = buildString(raw.length) {
            var pendingSpace = false
            for (ch in raw.trim()) {
                if (ch.code < 0x20 || ch.code == 0x7F) continue
                if (ch.isWhitespace()) pendingSpace = isNotEmpty()
                else {
                    if (pendingSpace) append(' ')
                    pendingSpace = false
                    append(ch)
                }
            }
        }.trim()
        if (collapsed.length <= MAX_CHARS) return collapsed
        return collapsed.take(MAX_CHARS) + ELLIPSIS
    }

    /** Advertised name when it survives [sanitize]; otherwise the make/model display name. */
    fun base(source: BtrxBearingSource, advertised: String?, unlabeled: String = source.displayName): String {
        val named = advertised?.let { sanitize(it) }?.takeIf { it.isNotEmpty() }
        return named ?: unlabeled
    }

    /**
     * Unique labels for [sources]. Rank is by first heard among the sources in this call that
     * share a base label (superseded sources are not numbered). The earliest keeps the plain
     * label; the next is ` #2`.
     */
    fun assign(
        sources: List<BtrxBearingSource>,
        unlabeled: (BtrxBearingSource) -> String = { it.displayName },
        advertisedOf: (BtrxBearingSource) -> String?,
    ): Map<Long, String> {
        val current = sources.filter { !it.superseded }
        val bases = current.associate { it.key to base(it, advertisedOf(it), unlabeled(it)) }
        val rank = HashMap<Long, Int>()
        for (group in current.groupBy { bases.getValue(it.key) }.values) {
            val ordered = group.sortedWith(compareBy<BtrxBearingSource> { it.firstHeardUs }.thenBy { it.key })
            ordered.forEachIndexed { i, s -> rank[s.key] = i + 1 }
        }
        return sources.associate { s ->
            val text = bases[s.key] ?: base(s, advertisedOf(s), unlabeled(s))
            val n = rank[s.key] ?: 1
            s.key to if (n <= 1) text else "$text #$n"
        }
    }
}

/** Log line when the pilot dismisses an own-aircraft suggestion without answering. */
object BtrxOwnResolve {
    fun dismissed(shortId: String) = "BBOWN $shortId dismissed"
}

/** Focus picker and "BTRX sources here": sources the map may already have faded. */
object BtrxRecentSources {
    const val HEARD_US = BtrxFreshness.MAX_AGE_US
    const val DIM_AFTER_S = 5L

    fun list(sources: List<BtrxBearingSource>, nowUs: Long): List<BtrxBearingSource> =
        sources.filter { s ->
            !s.ignored && !s.superseded && BtrxFreshness.freshUs(nowUs, s.lastHeardUs)
        }.sortedWith(compareByDescending<BtrxBearingSource> { it.lastHeardUs }.thenBy { it.key })

    /** `heard <n> s ago`, and whether it should be dimmed (last heard more than 5 s ago). */
    fun heard(nowUs: Long, lastUs: Long): Pair<String, Boolean> {
        val s = ((nowUs - lastUs) / 1_000_000L).coerceAtLeast(0L)
        return "heard $s s ago" to (s > DIM_AFTER_S)
    }
}

/** One sticky chip: the newest non-muted, non-own, non-launch source, for 60 s after it was last heard. */
object BtrxNewSourceChip {
    const val HOLD_US = 60_000_000L

    data class Chip(val key: Long, val label: String, val ageS: Long) {
        val text: String get() = "New: $label · $ageS s ago · Focus"
    }

    fun pick(
        sources: List<BtrxBearingSource>,
        nowUs: Long,
        dismissed: Set<Long>,
        focusKey: Long,
        labelOf: (BtrxBearingSource) -> String,
    ): Chip? {
        val eligible = sources.filter { s ->
            !BtrxRc34.appRequestedMute(s.muted, steerBit5 = false, muteTableFull = false, s.srcId).hidden &&
                !s.ignored && !s.ownSuspect && !s.launch && !s.superseded &&
                s.key !in dismissed && s.key != focusKey &&
                nowUs - s.lastHeardUs <= HOLD_US
        }
        val newest = eligible.maxWithOrNull(compareBy<BtrxBearingSource> { it.firstHeardUs }.thenBy { it.key }) ?: return null
        val age = ((nowUs - newest.lastHeardUs) / 1_000_000L).coerceAtLeast(0L)
        return Chip(newest.key, labelOf(newest), age)
    }
}

/**
 * Second line of the focus chip when the focused source has no valid estimate (RC-30).
 * Heading is the same yaw the layer feeds the engine. [rel] = wrap180(ray centre − heading).
 */
object BtrxDirectionCue {
    /** Current direction only. RC-34: 8 s ([BtrxRc34.DROP_MS]), not the old 30 s ray age. */
    const val RAY_MAX_AGE_S = BtrxRc34.DROP_MS / 1000L
    const val MIN_EFFECTIVE = 8.0
    const val ROLL_WARNING = BtrxReadiness.IMU_ROLL_TEXT

    /** The same sentence [BtrxReadiness] picks for `imu_roll`. */
    fun rollWarning(mountCalibrated: Boolean?, airborne: Boolean): String =
        BtrxReadiness.rollText(mountCalibrated, airborne)

    fun wrap180(deg: Double): Double {
        var x = deg % 360.0
        if (x > 180.0) x -= 360.0
        if (x <= -180.0) x += 360.0
        return x
    }

    fun sector(rel: Double): String {
        val a = abs(rel)
        val left = rel < 0
        return when {
            a <= 22.5 -> "AHEAD"
            a >= 157.5 -> "BEHIND"
            a <= 67.5 -> if (left) "LEFT-AHEAD" else "RIGHT-AHEAD"
            a < 112.5 -> if (left) "LEFT" else "RIGHT"
            else -> if (left) "LEFT-BEHIND" else "RIGHT-BEHIND"
        }
    }

    fun needK(effective: Float): Int = ceil(MIN_EFFECTIVE - effective.toDouble()).toInt().coerceAtLeast(1)

    /**
     * Direction from a fresh ray, or null when [source] has a valid estimate (the estimate
     * sentence stays) or the last report is older than [BtrxRc34.DROP_MS]. A ray younger
     * than that always produces a direction, including when effective reports are under 8.
     * [yawDeg] null, or no ray yet, is [BtrxRc34.HEARD_NO_DIRECTION] while the source is
     * still inside that window.
     */
    fun line(source: BtrxBearingSource, yawDeg: Double?, nowUs: Long): String? {
        if (source.estimate != null) return null
        val heardMs = BtrxRc34.ageMs(nowUs, source.lastHeardUs)
        val ray = source.latestRay
        val rayMs = ray?.let { BtrxRc34.ageMs(nowUs, it.tUs) }
        val headingOk = yawDeg != null && yawDeg.isFinite()
        val fresh = ray != null && rayMs != null && rayMs <= BtrxRc34.DROP_MS && headingOk
        if (!fresh) {
            return if (heardMs <= BtrxRc34.DROP_MS) BtrxRc34.HEARD_NO_DIRECTION else null
        }
        val ageS = (rayMs!! / 1000L).toInt()
        val rel = wrap180(ray!!.centreTrueDeg.toDouble() - yawDeg!!)
        val rough = source.effectiveReports < MIN_EFFECTIVE
        return if (ray.ambiguous) ambiguous(rel, ageS, rough) else direction(sector(rel), ageS, rough)
    }

    private fun direction(sector: String, ageS: Int, rough: Boolean): String =
        if (rough) "Direction: $sector (rough, $ageS s ago)" else "Direction: $sector ($ageS s ago)"

    private fun ambiguous(rel: Double, ageS: Int, rough: Boolean): String {
        val a = abs(rel)
        val roughBit = if (rough) "rough, " else ""
        if (a <= 22.5 || a >= 157.5) return "Direction: ahead or behind ($roughBit$ageS s ago)"
        val side = if (rel < 0) "LEFT" else "RIGHT"
        return "Direction: $side side, front or back unsure ($roughBit$ageS s ago)"
    }

    /** `cue="..."` or `cue="-"` for a BBDRAW line. */
    fun cueField(source: BtrxBearingSource, yawDeg: Double?, nowUs: Long, focused: Boolean): String {
        if (!focused) return "cue=\"-\""
        val text = line(source, yawDeg, nowUs) ?: return "cue=\"-\""
        return "cue=\"$text\""
    }
}

/** One BBDRAW line. Identical text on both platforms. Null fields print as `-`. */
object BtrxBearingDrawLog {
    fun line(
        source: BtrxBearingSource,
        label: String,
        focused: Boolean,
        yawDeg: Double?,
        rollDistrusted: Boolean,
        nowUs: Long,
    ): String {
        val ray = source.latestRay
        val rayField = if (ray == null) "-/-/-/-/-" else {
            val mirror = ray.mirrorTrueDeg?.takeIf { it.isFinite() }?.let { fmt1(it.toDouble()) } ?: "-"
            "${fmt1(ray.centreTrueDeg.toDouble())}/${fmt1(ray.halfWidthDeg.toDouble())}/" +
                "${ray.lengthM.roundToInt()}/${if (ray.ambiguous) 1 else 0}/$mirror"
        }
        val est = source.estimate
        val maj = est?.plusMinus2sM?.roundToInt() ?: 0
        val min = est?.let { (2f * it.axisMinor1sM).roundToInt() } ?: 0
        val axis = est?.axisMajorDeg?.roundToInt() ?: 0
        val hdg = if (yawDeg != null && yawDeg.isFinite()) fmt1(yawDeg) else "-"
        val rssi = source.lastRssiDbm?.toString() ?: "-"
        val roll = if (rollDistrusted) "distrusted" else "trusted"
        val cue = BtrxDirectionCue.cueField(source, yawDeg, nowUs, focused)
        val apex = if (ray == null) "- -" else "<redacted>"
        val rayt = ray?.tUs?.toString() ?: "-"
        return "BBDRAW src=${source.srcId} label=$label focus=${if (focused) 1 else 0} hdg=$hdg " +
            "ray=$rayField apex=$apex rayt=$rayt est=${if (est != null) 1 else 0} maj2s=$maj min2s=$min axis=$axis " +
            "eff=${fmt1(source.effectiveReports.toDouble())} rssi=$rssi roll=$roll $cue"
    }

    /**
     * Sources that get a line this snapshot: a live ray, an estimate, or any source still
     * inside [BtrxRc34.DROP_MS] (so a new detection is logged before it has a ray), and
     * always the focused one. A mute the app did not ask for does not drop the line.
     * The two-argument form keeps the previous ray-or-estimate rule.
     */
    fun included(source: BtrxBearingSource, focusKey: Long): Boolean = included(source, focusKey, nowUs = null)

    fun included(source: BtrxBearingSource, focusKey: Long, nowUs: Long): Boolean =
        included(source, focusKey, nowUs as Long?, listenSuppressed = false)

    /**
     * [listenSuppressed] is RC-35 Ignore. It does not drop the line: Ignore hides cues and
     * keeps STEER / DETECT2 / BBIDENT / BBDRAW / sei_yaw.
     */
    fun included(source: BtrxBearingSource, focusKey: Long, nowUs: Long, listenSuppressed: Boolean): Boolean =
        included(source, focusKey, nowUs as Long?, listenSuppressed)

    private fun included(source: BtrxBearingSource, focusKey: Long, nowUs: Long?, listenSuppressed: Boolean = false): Boolean {
        if (source.superseded) return false
        if (source.key == focusKey && focusKey != 0L) return BtrxRc35.keepDrawLog(listenSuppressed)
        if (source.ignored) return false
        if (BtrxRc34.appRequestedMute(source.muted, steerBit5 = false, muteTableFull = false, source.srcId).hidden) return false
        val ray = source.latestRay
        val rayLive = ray != null && (nowUs == null || BtrxRc34.ageMs(nowUs, ray.tUs) <= BtrxRc34.DROP_MS)
        val draw = rayLive || source.estimate != null ||
            (nowUs != null && BtrxRc34.ageMs(nowUs, source.lastHeardUs) <= BtrxRc34.DROP_MS)
        return draw && BtrxRc35.keepDrawLog(listenSuppressed)
    }

    private fun fmt1(v: Double) = String.format(Locale.US, "%.1f", v)
}

/** Heading line, 1 Hz, from the same place the yaw is fed to the layer. */
object BtrxHeadingLog {
    fun line(tMs: Long, rawCamYawDeg: Double, yawTrueDeg: Double, stream: String) =
        "BBHDG t_ms=$tMs raw_cam_yaw=${fmt(rawCamYawDeg)} rule=cam_minus_90 yaw_true=${fmt(yawTrueDeg)} stream=$stream"

    private fun fmt(v: Double) = String.format(Locale.US, "%.3f", v)
}

/**
 * Build 489: stable Recent-list order. The first non-empty list takes the ranked order. After that [merge]
 * keeps existing keys in place, drops keys that left, and adds new keys at the end. [refresh] takes the
 * ranked order again (most recent first).
 */
class BtrxRecentOrder {
    var keys: List<Long> = emptyList()
        private set
    private var refreshPending = false

    fun requestRefresh() { refreshPending = true }

    fun merge(ranked: List<Long>): List<Long> {
        val distinct = ranked.distinct()
        keys = if (keys.isEmpty() || refreshPending) {
            distinct
        } else {
            val live = distinct.toHashSet()
            val kept = keys.filter { it in live }
            val have = kept.toHashSet()
            kept + distinct.filter { it !in have }
        }
        refreshPending = false
        return keys
    }
}
