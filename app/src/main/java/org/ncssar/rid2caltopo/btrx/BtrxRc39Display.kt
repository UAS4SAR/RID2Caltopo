package org.ncssar.rid2caltopo.btrx

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * RC-39 map declutter. Declutter flags start off. The focused-source strength trail stays on.
 * [DISMISS] closes the source-gone dialog. Proximity alerts are a separate feature.
 */
object BtrxRc39Display {
    var showAlertStack by mutableStateOf(false)
    var showBearingRays by mutableStateOf(false)
    var showStrongestHere by mutableStateOf(false)
    var showNotamWhileBtrx by mutableStateOf(false)
    /** Strength-trail dots for the focused source. The strongest-here star stays on [showStrongestHere]. */
    var showFocusTrail by mutableStateOf(true)

    /** Trail dots: the flag is on, a source is focused, and the snapshot trail is not empty. */
    fun focusTrailDrawn(focusKey: Long, trailCount: Int): Boolean =
        showFocusTrail && focusKey != 0L && trailCount > 0

    /** The strongest-here star and label. Independent of [showFocusTrail]. */
    fun strongestHereDrawn(): Boolean = showStrongestHere

    const val CHIP_IGNORING = "BTRX: Reports muted"
    const val REPORTS_IGNORED_TITLE = "Reports are muted"
    const val REPORTS_IGNORED_BODY =
        "The Desk Pod and Drone Pod are connected. New reports stay off the map until you enable them."
    const val ENABLE_REPORTS = "Enable reports"
    const val NOT_NOW = "Not now"
    const val FOCUS = "Focus"
    /** Build 492: the focused source's Focus button. */
    const val UNFOCUS = "Unfocus"
    const val CANCEL = "Cancel"
    const val REFRESH = "Refresh"
    const val DISMISS = "Dismiss"
    /** Nearby row, map ellipse sheet, and new-signal card. */
    const val MUTE = "Mute"
    const val SUBMIT_CLUE = "Submit clue"
    const val CLUE_UNAVAILABLE = "Clue unavailable: open the map first."
    const val SOURCE_GONE = "Source no longer heard"

    fun chipText(deskConnected: Boolean, droneConnected: Boolean, reportsIgnored: Boolean, fallback: String): String =
        if (deskConnected && droneConnected && reportsIgnored) CHIP_IGNORING else fallback

    fun suppressQuietBanner(deskConnected: Boolean, droneConnected: Boolean, reportsIgnored: Boolean): Boolean =
        deskConnected && droneConnected && reportsIgnored

    /** "Signals: active N, muted N". */
    fun signalsSummary(active: Int, muted: Int): String = "Signals: active $active, muted $muted"

    /** Next to Refresh on Nearby Signals and the Pinpoint picker. Null when nothing is held. */
    fun refreshHint(heldNew: Int): String? = if (heldNew > 0) "$heldNew new - tap Refresh" else null

    /**
     * Session mute rows, plus session keys (sources with no src id), plus sources a Hide…
     * rule is hiding. A focused source a rule would hide stays drawn and is not counted.
     */
    fun mutedCount(state: BtrxRc33.IgnoreState, subjects: List<BtrxRc33.Subject>, focusKey: Long): Int {
        val ruleHidden = subjects.count { s ->
            !s.superseded && !s.focused && s.key != focusKey && BtrxRc33.matchesAny(state.rules, s)
        }
        return state.rows.size + state.sessionKeys.size + ruleHidden
    }

    /**
     * Sources that rankSignals would count except the hidden test: not superseded, heard
     * within [BtrxRc33.OLD_US], and either ignored or in [hiddenKeys].
     */
    fun ignoredCount(sources: List<BtrxBearingSource>, hiddenKeys: Set<Long>, nowUs: Long): Int =
        sources.count { s ->
            !s.superseded &&
                BtrxRc33.heardSeconds(nowUs, s.lastHeardUs) * 1_000_000L <= BtrxRc33.OLD_US &&
                (s.ignored || s.key in hiddenKeys)
        }

    /**
     * Frozen signals-list order. An empty list adopts [current] (first open). Otherwise [merge]
     * keeps that order, drops ids that left [current], and does not insert. [refresh] replaces
     * the list. [heldNew] counts fresh ids that are waiting for Refresh.
     */
    data class SignalsOrder(val keys: List<Long>) {
        fun retarget(alias: Map<Long, Long>): SignalsOrder =
            if (alias.isEmpty()) this else SignalsOrder(BtrxRc476.remapIds(keys, alias))

        fun merge(current: List<Long>): SignalsOrder {
            if (keys.isEmpty()) return SignalsOrder(current.distinct())
            val live = current.toHashSet()
            return SignalsOrder(keys.filter { it in live }.distinct())
        }

        fun refresh(current: List<Long>): SignalsOrder = SignalsOrder(current.distinct())

        fun heldNew(current: List<Long>): Int {
            if (keys.isEmpty()) return 0
            val have = keys.toHashSet()
            return current.distinct().count { it !in have }
        }
    }

    /** Grey a row that left the ranked list, or that is older than the live window. */
    fun rowStale(key: Long, current: Set<Long>, ageMs: Long): Boolean =
        key !in current || ageMs > BtrxRc34.LIVE_MS

    /**
     * Screen boxes of map labels, in draw order. [hit] returns the last box that contains
     * the point (topmost / last drawn).
     */
    class LabelHits {
        private val boxes = ArrayList<LabelBox>()

        fun clear() { boxes.clear() }

        fun add(key: Long, left: Float, top: Float, right: Float, bottom: Float) {
            boxes += LabelBox(key, left, top, right, bottom)
        }

        fun hit(x: Float, y: Float): Long? {
            for (i in boxes.indices.reversed()) {
                val b = boxes[i]
                if (x >= b.left && x <= b.right && y >= b.top && y <= b.bottom) return b.key
            }
            return null
        }
    }

    data class LabelBox(val key: Long, val left: Float, val top: Float, val right: Float, val bottom: Float)

    /**
     * Keeps [previous] order for ids still in [current] and drops the rest. New ids wait for
     * Refresh. An empty [previous] is a reopen: [current] order.
     */
    fun frozenOrder(previous: List<Long>, current: List<Long>): List<Long> {
        if (previous.isEmpty()) return current.toList()
        val live = current.toHashSet()
        return previous.filter { it in live }.distinct()
    }

    /** Desk link READY, a paired Drone Pod, and the caller's Scan/Ignore flag. */
    fun fromSnapshot(s: BtrxDeskPodModel.Snapshot, reportsIgnored: Boolean): Triple<Boolean, Boolean, Boolean> {
        val desk = s.link.phase == BtrxDeskPodModel.LinkPhase.READY && !s.bluetoothPausedForUsb
        val drone = s.pairedPod != null
        return Triple(desk, drone, reportsIgnored)
    }

    /** Null when this banner sentence is hidden in the ignoring state. Other sentences stay. */
    fun omitQuietBanner(text: String?, deskConnected: Boolean, droneConnected: Boolean, reportsIgnored: Boolean): String? {
        if (text.isNullOrEmpty()) return null
        if (!suppressQuietBanner(deskConnected, droneConnected, reportsIgnored)) return text
        if (text.startsWith("No reports from the Drone Pod")) return null
        if (text.contains("no Drone Pod reports") || text.contains("No Drone Pod reports")) return null
        return text
    }
}
