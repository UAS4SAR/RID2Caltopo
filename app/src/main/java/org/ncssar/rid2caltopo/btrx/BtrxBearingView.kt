package org.ncssar.rid2caltopo.btrx

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Focus by class and/or maker (Nov 20 back-deck test: 40 devices around the takeoff spot).
 * [classMask]: bit (1 shl class) per bearing class (1 phone, 2 watch, 3 hearing aid, 4 tag,
 * 5 audio, 6 computer, 0 unknown); [companyId]: Bluetooth SIG company id, -1 = any;
 * [hideOthers]: the others are not drawn at all instead of dimmed. Same as the iPad.
 */
data class BtrxBearingFocusFilter(val classMask: Int = 0, val companyId: Int = -1, val hideOthers: Boolean = false) {
    val active: Boolean get() = classMask != 0 || companyId >= 0

    fun withClass(devClass: Int): BtrxBearingFocusFilter = copy(classMask = classMask xor (1 shl devClass))
    fun withCompany(id: Int): BtrxBearingFocusFilter = copy(companyId = if (companyId == id) -1 else id)

    fun logText(): String = if (!active) "none" else
        "classes 0x%x, company %s%s".format(java.util.Locale.US, classMask, if (companyId < 0) "any" else "0x%04x".format(java.util.Locale.US, companyId),
            if (hideOthers) ", others hidden" else "")

    companion object {
        val NONE = BtrxBearingFocusFilter()
    }
}

/**
 * Map display thresholds (Developer Tools > BTRX > Bearing map layer, Nov 20): estimates wider
 * than ±[maxPlusMinusM] (2 sigma; 0 = no limit) are not drawn, nor labels of sources with fewer
 * than [minReports] reports in the fade window. The focused source ignores that slider.
 * Every source, focused included, still hides an estimate wider than the 100 m display gate.
 * Same as the iPad.
 */
data class BtrxBearingDisplay(
    val maxPlusMinusM: Int = DEFAULT_MAX_PLUS_MINUS_M,
    val minReports: Int = DEFAULT_MIN_REPORTS,
) {
    fun clamped() = copy(
        maxPlusMinusM = if (maxPlusMinusM <= 0) 0 else maxPlusMinusM.coerceIn(MIN_PLUS_MINUS_M, MAX_PLUS_MINUS_M),
        minReports = minReports.coerceIn(1, MAX_MIN_REPORTS),
    )

    companion object {
        const val DEFAULT_MAX_PLUS_MINUS_M = 50
        const val DEFAULT_MIN_REPORTS = 5
        const val MIN_PLUS_MINUS_M = 10
        /** The engine's own limit (est_max_axis_2s_m 100) is ±100 m; above that the slider means "no limit". */
        const val MAX_PLUS_MINUS_M = 100
        const val MAX_MIN_REPORTS = 30
    }
}

/** How the map draws one source (Android and iPad overlays). */
enum class BtrxBearingDrawMode { FULL, DIM, HIDDEN, LAST_HEARD }

/** One entry of the focus menu: a class or a maker present on the map, with its count. */
data class BtrxBearingFocusOption(val isClass: Boolean, val value: Int, val label: String, val count: Int)

object BtrxBearingView {
    const val FOCUS_MENU = "Focus…"
    const val FOCUS_MENU_TITLE = "Focus on"
    const val FOCUS_CLASSES = "Kinds"
    const val FOCUS_MAKERS = "Makers"
    const val FOCUS_HIDE_OTHERS = "Mute the others"
    const val FOCUS_NONE_ON_MAP = "No sources on the map yet"
    const val SETTING_MAX_PM = "Hide estimates wider than"
    const val SETTING_MIN_REPORTS = "Hide labels with fewer reports than"

    fun maxPlusMinusText(m: Int): String = if (m <= 0) "no limit" else "±$m m"

    /** The "Hide estimates wider than" slider runs 10..110 in steps of 10; 110 = no limit (0). */
    fun maxPmFromSlider(v: Float): Int {
        val m = (v / 10f).roundToInt() * 10
        return if (m > BtrxBearingDisplay.MAX_PLUS_MINUS_M) 0 else m.coerceAtLeast(BtrxBearingDisplay.MIN_PLUS_MINUS_M)
    }

    fun sliderFromMaxPm(m: Int): Float = if (m <= 0) (BtrxBearingDisplay.MAX_PLUS_MINUS_M + 10).toFloat() else m.toFloat()

    /**
     * Hidden: muted, ignored, not heard for [BtrxStaleness.HIDE_S] (Nov 23), or outside a "hide
     * the others" focus; dimmed: outside any other focus. A watched (focused) source that is
     * stale and not muted or ignored is [BtrxBearingDrawMode.LAST_HEARD] instead of hidden.
     */
    fun drawMode(s: BtrxBearingSource, snap: BtrxBearingSnapshot): BtrxBearingDrawMode = when {
        BtrxStaleness.stale(s, snap.tUs) ->
            if (keyFocused(s, snap.focusKey) && !s.muted && !s.ignored) BtrxBearingDrawMode.LAST_HEARD
            else BtrxBearingDrawMode.HIDDEN
        else -> drawMode(s, snap.focusKey, snap.focusActive, snap.focusFilter.hideOthers)
    }

    /**
     * One line for a [BtrxBearingDrawMode.LAST_HEARD] marker. dBm is [BtrxBearingSource.maxRssiDbm],
     * left off when there is none (-128).
     */
    fun lastHeardLabel(s: BtrxBearingSource, nowUs: Long, name: String = s.uiName): String {
        val clock = BtrxQuietReason.clockSeconds(BtrxStaleness.ageS(nowUs, s.lastHeardUs))
        val dbm = s.maxRssiDbm?.let { " · $it dBm" } ?: ""
        return "$name · last heard $clock ago$dbm"
    }

    /** Ring position: strongest point, else the estimate, else the label point. */
    fun lastHeardPoint(s: BtrxBearingSource): Pair<Double, Double>? = when {
        s.strongestLat != null && s.strongestLon != null -> s.strongestLat to s.strongestLon
        s.estimate != null -> s.estimate.lat to s.estimate.lon
        s.labelLat != null && s.labelLon != null -> s.labelLat to s.labelLon
        else -> null
    }

    fun drawMode(s: BtrxBearingSource, focusKey: Long, focusActive: Boolean, hideOthers: Boolean): BtrxBearingDrawMode = when {
        s.ignored || BtrxRc34.appRequestedMute(s.muted, steerBit5 = false, muteTableFull = false, s.srcId).hidden ->
            BtrxBearingDrawMode.HIDDEN
        !focusActive || s.focusMatch || keyFocused(s, focusKey) -> BtrxBearingDrawMode.FULL
        hideOthers -> BtrxBearingDrawMode.HIDDEN
        else -> BtrxBearingDrawMode.DIM
    }

    /**
     * Key focus hits this source: its own key, or (via [BtrxBearingSource.focusMatch]) a tentative
     * continuation of the same logical device. Class/maker focus alone leaves [focusKey] 0.
     */
    fun keyFocused(s: BtrxBearingSource, focusKey: Long): Boolean =
        focusKey != 0L && (s.key == focusKey || s.focusMatch)

    /**
     * The estimate (dot, ellipses, pin) is drawn only while its 2-sigma semi-major is inside
     * the display gate (100 m to appear, 110 m to stay). Focus does not bypass that gate.
     * An unfocused estimate must also sit inside the Developer Tools width, unless that
     * slider is "no limit".
     */
    fun estimateShown(s: BtrxBearingSource, d: BtrxBearingDisplay, focusKey: Long): Boolean {
        val e = s.estimate ?: return false
        if (!BtrxEstimateDisplayState.allows(s.key, e.plusMinus2sM.toDouble())) return false
        if (keyFocused(s, focusKey)) return true
        return d.maxPlusMinusM <= 0 || e.plusMinus2sM <= d.maxPlusMinusM
    }

    /**
     * The label is drawn: the focused logical device or a pinned source, even without a fix;
     * otherwise enough reports and a drawn location estimate ([estimateShown]). A bearing-only
     * source that is neither focused nor pinned gets no map label; it stays in Nearby signals.
     * Superseded: never.
     */
    fun labelShown(s: BtrxBearingSource, d: BtrxBearingDisplay, focusKey: Long): Boolean =
        !s.superseded && (
            keyFocused(s, focusKey) || s.pinned ||
                (s.logicalReportsInWindow >= d.minReports && estimateShown(s, d, focusKey))
            )

    /**
     * Label placement priority: focused, pinned, valid estimate, then more reports. Nov 23: a
     * new source ranks with the focus matches (first billing), a fading one last.
     * Inside a tier, [category] (phone first) outranks report count. Stale and fading stay
     * report-count only.
     */
    fun labelPriority(s: BtrxBearingSource, snap: BtrxBearingSnapshot, category: String = BtrxCategory.UNKNOWN): Int {
        val base = labelPriority(s, snap.focusKey, snap.focusActive, category)
        if (keyFocused(s, snap.focusKey)) return base
        val reports = s.reportsInWindow.coerceIn(0, 99_999)
        return when (BtrxStaleness.tier(s, snap.tUs)) {
            BtrxStaleness.TIER_NEW -> maxOf(base, 3 * 1_000_000 + BtrxRc477.categorySlot(category) + reports)
            BtrxStaleness.TIER_FADING, BtrxStaleness.TIER_STALE -> reports
            else -> base
        }
    }

    /** Nearby Sources row: `last heard m:ss ago` for the watched source once it has been quiet 10 s. */
    fun panelHeard(s: BtrxBearingSource, nowUs: Long, focusKey: Long): String {
        val age = BtrxStaleness.ageS(nowUs, s.lastHeardUs)
        return if (keyFocused(s, focusKey) && age >= BtrxQuietReason.QUIET_S)
            "last heard ${BtrxQuietReason.clockSeconds(age)} ago"
        else BtrxBearingText.lastHeard(nowUs, s.lastHeardUs)
    }

    /** Map label with the "new" tag for a source first heard within [BtrxStaleness.NEW_S]. */
    fun mapLabel(s: BtrxBearingSource, nowUs: Long, name: String = s.uiName): String =
        (if (BtrxStaleness.isNew(s, nowUs)) "${BtrxStaleness.NEW_TAG} · " else "") + BtrxBearingText.label(s, name)

    fun labelPriority(s: BtrxBearingSource, focusKey: Long, focusActive: Boolean, category: String = BtrxCategory.UNKNOWN): Int {
        val tier = when {
            keyFocused(s, focusKey) -> 4
            focusActive && s.focusMatch -> 3
            s.pinned -> 2
            s.estimate != null -> 1
            else -> 0
        }
        return tier * 1_000_000 + BtrxRc477.categorySlot(category) + s.reportsInWindow.coerceIn(0, 99_999)
    }

    /** Live (non-superseded) source for a key focus, preferring the tentative successor. */
    fun focusedSource(sources: List<BtrxBearingSource>, focusKey: Long): BtrxBearingSource? {
        if (focusKey == 0L) return null
        val byKey = sources.firstOrNull { it.key == focusKey } ?: return null
        val lid = byKey.logicalId
        if (lid == 0 || !byKey.superseded) return byKey
        return sources.firstOrNull { !it.superseded && it.logicalId == lid } ?: byKey
    }

    /** Classes and makers among the sources not ignored, most first (ties by name): the focus menu. */
    fun focusOptions(sources: List<BtrxBearingSource>): List<BtrxBearingFocusOption> {
        val live = sources.filter { !it.ignored }
        val classes = live.groupingBy { it.devClass }.eachCount()
            .map { (c, n) -> BtrxBearingFocusOption(true, c, BtrxBearingText.className(c), n) }
            .sortedWith(compareByDescending<BtrxBearingFocusOption> { it.count }.thenBy { it.label })
        val makers = live.filter { it.companyId != 0 }.groupingBy { it.companyId }.eachCount()
            .map { (id, n) -> BtrxBearingFocusOption(false, id, BtrxMakers.maker(id) ?: "?", n) }
            .sortedWith(compareByDescending<BtrxBearingFocusOption> { it.count }.thenBy { it.label })
        return classes + makers
    }

    /** "watch, Garmin · others hidden" for the focus chip; null with no filter. */
    fun filterText(f: BtrxBearingFocusFilter): String? {
        if (!f.active) return null
        val parts = (0..6).filter { f.classMask and (1 shl it) != 0 }.map { BtrxBearingText.className(it) } +
            listOfNotNull(f.companyId.takeIf { it >= 0 }?.let { BtrxMakers.maker(it) })
        return parts.joinToString(", ") + if (f.hideOthers) " · others hidden" else ""
    }

    fun minReportsText(n: Int): String = BtrxBearingText.reports(n)

    fun pm(m: Float): String = "±${m.roundToInt()} m"
}

/**
 * Greedy label placement on screen (Nov 20: labels piled on each other and on the drone
 * telemetry label near takeoff). Highest priority first; each label tries 8 spots around its
 * anchor and takes the first that overlaps no placed label and no obstacle (by [margin]).
 * A label that loses all 8 tries the same 8 at 2×, 3× and 4× the gap, and is hidden only
 * when nothing inside 4× is free. A later, lower-priority label never moves one already
 * placed. Pure geometry in pixels; the iPad has the same (BtrxLabelLayout.swift) and both
 * run test-fixtures/btrx/label-layout.tsv.
 */
object BtrxLabelLayout {
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun overlaps(o: Box, margin: Float): Boolean =
            left < o.right + margin && o.left < right + margin && top < o.bottom + margin && o.top < bottom + margin

        /** Closest point of this box to (x, y). The point itself when it lies inside. */
        fun nearest(x: Float, y: Float): Pair<Float, Float> = x.coerceIn(left, right) to y.coerceIn(top, bottom)

        fun distance(x: Float, y: Float): Float {
            val (nx, ny) = nearest(x, y)
            return hypot(nx - x, ny - y)
        }
    }

    data class Item(val id: Long, val anchorX: Float, val anchorY: Float, val width: Float, val height: Float, val priority: Int)

    data class Placed(val id: Long, val spot: Int, val box: Box, val ring: Int)

    const val SPOTS = 8
    /** Gap multipliers. Ring 1 is the base gap. */
    const val RINGS = 4

    /** Spot [k] of [it]: 0 right-above (the old fixed place), 1 right-below, 2 left-above, 3 left-below, 4 above, 5 below, 6 right, 7 left. */
    fun spot(it: Item, k: Int, gap: Float): Box {
        val w = it.width; val h = it.height; val x = it.anchorX; val y = it.anchorY
        val (l, t) = when (k) {
            0 -> (x + gap) to (y - gap - h)
            1 -> (x + gap) to (y + gap)
            2 -> (x - gap - w) to (y - gap - h)
            3 -> (x - gap - w) to (y + gap)
            4 -> (x - w / 2) to (y - 2 * gap - h)
            5 -> (x - w / 2) to (y + 2 * gap)
            6 -> (x + gap) to (y - h / 2)
            else -> (x - gap - w) to (y - h / 2)
        }
        return Box(l, t, l + w, t + h)
    }

    /** Placed labels by id; ids missing from the map are hidden. [Placed.ring] is 1..[RINGS]. */
    fun place(items: List<Item>, obstacles: List<Box>, gap: Float, margin: Float): Map<Long, Placed> {
        val order = items.sortedWith(compareByDescending<Item> { it.priority }.thenBy { it.id })
        val taken = ArrayList<Box>(items.size)
        val out = LinkedHashMap<Long, Placed>()
        for (it in order) {
            var placed = false
            for (ring in 1..RINGS) {
                val g = gap * ring
                for (k in 0 until SPOTS) {
                    val b = spot(it, k, g)
                    if (obstacles.any { o -> b.overlaps(o, margin) } || taken.any { o -> b.overlaps(o, margin) }) continue
                    taken += b
                    out[it.id] = Placed(it.id, k, b, ring)
                    placed = true
                    break
                }
                if (placed) break
            }
        }
        return out
    }
}

/**
 * Source staleness (Ken, Nov 23 Timberland flight: an iPhone and two "unknown" sources heard
 * a few times early stayed on the map all flight). Presentation only: a source not heard for
 * [FADE_START_S] fades, and by [HIDE_S] it is off the map and out of the panel. The focused
 * source stays (a last-heard ring) and the engine keeps its focus (btrx_bearing.h stale_*;
 * the evidence, the snapshot's source list, replay and logs keep every source). New sources
 * (first heard within [NEW_S]) get a "new" tag and first place.
 * Same as the iPad; both run test-fixtures/btrx/staleness.tsv.
 */
object BtrxStaleness {
    /** Same as BTRX_BEARING_STALE_FADE_START_S / _HIDE_S in btrx_bearing.h (BtrxStalenessTest checks). */
    const val FADE_START_S = 25f
    const val HIDE_S = 60f
    const val NEW_S = 10f
    /** The open Nearby Sources panel re-sorts at most this often (rows update in place between). */
    const val PANEL_RESORT_S = 12f
    /** Panel score: RSSI less this much per second since last heard. */
    const val AGE_PENALTY_DB_PER_S = 0.5f
    const val NEW_TAG = "new"
    const val TIER_NEW = 0
    const val TIER_FRESH = 1
    const val TIER_FADING = 2
    const val TIER_STALE = 3

    fun ageS(nowUs: Long, thenUs: Long): Float = ((nowUs - thenUs).coerceAtLeast(0L)) / 1e6f

    /** 1 up to [FADE_START_S], then linear to 0 at [HIDE_S] (btrx_bearing_presence). */
    fun presence(ageS: Float): Float {
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            org.ncssar.rid2caltopo.core.R2cNative.displayPresence(ageS)?.let { return it }
        }
        return when {
            !(ageS > FADE_START_S) -> 1f
            ageS >= HIDE_S -> 0f
            else -> (HIDE_S - ageS) / (HIDE_S - FADE_START_S)
        }
    }

    fun presence(s: BtrxBearingSource, nowUs: Long): Float = presence(ageS(nowUs, s.lastHeardUs))

    fun tier(firstAgeS: Float, lastAgeS: Float): Int = when {
        lastAgeS >= HIDE_S -> TIER_STALE
        lastAgeS > FADE_START_S -> TIER_FADING
        firstAgeS <= NEW_S -> TIER_NEW
        else -> TIER_FRESH
    }

    fun tier(s: BtrxBearingSource, nowUs: Long): Int = tier(ageS(nowUs, s.firstHeardUs), ageS(nowUs, s.lastHeardUs))

    fun isNew(s: BtrxBearingSource, nowUs: Long): Boolean = tier(s, nowUs) == TIER_NEW

    fun stale(s: BtrxBearingSource, nowUs: Long): Boolean = tier(s, nowUs) == TIER_STALE

    /** Signal strength and freshness: the latest RSSI (else the peak; none = -127) less 0.5 dB per second unheard. */
    fun score(s: BtrxBearingSource, nowUs: Long): Float =
        (s.lastRssiDbm ?: s.maxRssiDbm ?: -127).toFloat() - AGE_PENALTY_DB_PER_S * minOf(ageS(nowUs, s.lastHeardUs), HIDE_S)

    /** New, fresh, fading, stale; within each the higher score; then the key. */
    fun rank(sources: List<BtrxBearingSource>, nowUs: Long): List<BtrxBearingSource> =
        sources.map { Triple(it, tier(it, nowUs), score(it, nowUs)) }
            .sortedWith(compareBy<Triple<BtrxBearingSource, Int, Float>> { it.second }
                .thenByDescending { it.third }
                .thenComparator { a, b -> java.lang.Long.compareUnsigned(a.first.key, b.first.key) })
            .map { it.first }
}

/**
 * Row order of the open Nearby Sources panel (Ken, Nov 23): ranked by [BtrxStaleness.rank], but
 * re-sorted at most every [BtrxStaleness.PANEL_RESORT_S] and never while a finger is on the list,
 * so a row does not move under a tap. Between re-sorts rows keep their places (values update in
 * place), newcomers join at the end, evicted sources leave. Stale sources are left out at a
 * re-sort unless [showOlder]; changing [showOlder] re-sorts at once. Same as the iPad.
 */
class BtrxPanelOrder {
    private var keys: List<Long> = emptyList()
    private var sortedAtUs: Long? = null
    private var older: Boolean = false
    private var refreshRequested = false

    /** Build 490: the Refresh button. The next [arrange] re-ranks, even with a finger down (a tap is a finger). */
    fun requestRefresh() { refreshRequested = true }

    fun arrange(sources: List<BtrxBearingSource>, nowUs: Long, holding: Boolean, showOlder: Boolean, focusKey: Long = 0L): List<BtrxBearingSource> {
        val byKey = sources.associateBy { it.key }
        val at = sortedAtUs
        // No 12 s resort. Order changes on the first pass, when Show older flips, and on Refresh.
        val refresh = refreshRequested
        refreshRequested = false
        val due = at == null || showOlder != older || refresh
        fun shown(s: BtrxBearingSource) = showOlder || !BtrxStaleness.stale(s, nowUs) || BtrxBearingView.keyFocused(s, focusKey)
        if (due && (!holding || at == null || refresh)) {
            keys = BtrxStaleness.rank(sources.filter(::shown), nowUs).map { it.key }
            sortedAtUs = nowUs
            older = showOlder
        } else {
            val kept = keys.filter { it in byKey }
            val keptSet = kept.toHashSet()
            keys = kept + BtrxStaleness.rank(sources.filter { it.key !in keptSet && shown(it) }, nowUs).map { it.key }
        }
        return keys.mapNotNull { byKey[it] }
    }

    /** Sources left out as stale (the "Show N older" button). The watched source stays listed. */
    fun olderCount(sources: List<BtrxBearingSource>, nowUs: Long, focusKey: Long = 0L): Int =
        sources.count { BtrxStaleness.stale(it, nowUs) && !BtrxBearingView.keyFocused(it, focusKey) }
}

/**
 * Build 490: the tapped-source rows keep their places. The live snapshot drops a source (or marks it
 * superseded) for a pass now and then; [BtrxPanelOrder] then forgot its key and appended it at the end
 * when it came back, so rows swapped places and vanished and reappeared. This keeps the last-known copy of
 * every row key seen, and returns it when the live list lacks it, so the row stays put (dimmed by its age).
 */
class BtrxPinnedRows {
    private val last = HashMap<Long, BtrxBearingSource>()

    fun resolve(rows: List<Long>, live: Map<Long, BtrxBearingSource>): List<BtrxBearingSource> =
        rows.mapNotNull { key ->
            live[key]?.also { last[key] = it } ?: last[key]
        }
}

/**
 * Ken, Nov 23: "Show bearing layer on map" was off by default; it goes on whenever BTRX is
 * enabled (a Desk Pod link on at launch, or turned on), unless it already is. Turning BTRX off
 * leaves it as it is. The setting being on does not draw the layer or its status notice until
 * the Desk Pod link is READY (Ken, Nov 25). Same as the iPad.
 */
object BtrxBearingAutoOn {
    fun shouldTurnOn(btrxEnabled: Boolean, bearingOn: Boolean): Boolean = btrxEnabled && !bearingOn
}

/**
 * Launch-zone auto mute (Ken, Nov 23): searchers around the takeoff point only appear as the
 * drone lifts. Same numbers as the engine's BTRX_BEARING_LAUNCH_* (btrx_bearing.h) and
 * test-fixtures/btrx/launch-zone.tsv; the engine applies them (config defaults).
 */
object BtrxLaunchZone {
    const val RSSI_DBM = -70
    const val RADIUS_M = 30
    const val ZONE_MAX_AGL_M = 40
    const val WINDOW_S = 300
}

/**
 * Build 491: the "BTRX sources here" panel is one list: the tapped rows plus the Recent sources, no duplicates,
 * without superseded or ignored sources. [rank] is strongest RSSI first (the latest RSSI, else the peak),
 * then most recently heard, then the key. The order is set when the panel opens and on Refresh; in between
 * existing rows keep their places, new sources are appended, and sources that left are dropped.
 */
class BtrxSourcesHereOrder {
    private var keys: List<Long> = emptyList()
    private var started = false
    private var refreshRequested = false

    fun requestRefresh() { refreshRequested = true }

    fun arrange(sources: List<BtrxBearingSource>): List<BtrxBearingSource> {
        val byKey = sources.associateBy { it.key }
        val ranked = rank(sources).map { it.key }
        val refresh = refreshRequested
        refreshRequested = false
        keys = if (!started || refresh) {
            ranked
        } else {
            val kept = keys.filter { it in byKey }
            val have = kept.toHashSet()
            kept + ranked.filter { it !in have }
        }
        started = true
        return keys.mapNotNull { byKey[it] }
    }

    companion object {
        fun rssi(s: BtrxBearingSource): Int = s.lastRssiDbm ?: s.maxRssiDbm ?: -127

        /** Build 492: "-67 dBm", or "— dBm" when no RSSI is known. */
        fun rssiText(s: BtrxBearingSource): String {
            val r = s.lastRssiDbm ?: s.maxRssiDbm
            return if (r == null) "— dBm" else "$r dBm"
        }

        fun rank(sources: List<BtrxBearingSource>): List<BtrxBearingSource> =
            sources.sortedWith(
                compareByDescending<BtrxBearingSource> { rssi(it) }
                    .thenByDescending { it.lastHeardUs }
                    .thenComparator { a, b -> java.lang.Long.compareUnsigned(a.key, b.key) },
            )

        /** Tapped keys first, then Recent keys, each once. */
        fun union(rows: List<Long>, recent: List<Long>): List<Long> = (rows + recent).distinct()
    }
}
