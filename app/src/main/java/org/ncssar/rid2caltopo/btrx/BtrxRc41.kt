package org.ncssar.rid2caltopo.btrx

/**
 * RC-41: which sources get a BBCOUNT line, and the line itself.
 * The receive counters are not changed. A line is logged for the focused source and for
 * sources whose ellipse label is on the map, at most once per [INTERVAL_MS] per source.
 */
object BtrxRc41 {
    const val INTERVAL_MS = 5_000L

    fun heardAgeS(nowUs: Long, lastHeardUs: Long): Long = BtrxRc34.ageMs(nowUs, lastHeardUs) / 1_000L

    fun countLine(srcId: Int, reportsIn: Int, reportsUsed: Int, reportsInWindow: Int, heardAgeS: Long): String =
        "BBCOUNT src=$srcId in=$reportsIn used=$reportsUsed win=$reportsInWindow heard_age_s=$heardAgeS"

    /**
     * Keys of unfocused sources whose search-ellipse label is drawn: not while ignoring,
     * not hidden, last-heard, or mute-follow, then the three smallest ellipses.
     * The focused source is logged separately even when it has no ellipse label.
     */
    fun labeledSourceKeys(snap: BtrxBearingSnapshot): Set<Long> {
        if (BtrxRc35.mapCueMode == BtrxRc35.ListenMode.IGNORE) return emptySet()
        val follow = BtrxRc34.muteFollowKeys(snap.sources, snap.tUs, snap.focusKey)
        val areas = ArrayList<Pair<Long, Double>>()
        for (s in snap.sources) {
            if (BtrxBearingView.keyFocused(s, snap.focusKey)) continue
            val mode = BtrxBearingView.drawMode(s, snap)
            if (mode == BtrxBearingDrawMode.HIDDEN || mode == BtrxBearingDrawMode.LAST_HEARD || s.key in follow) continue
            val trend = BtrxRc35.mapTrends[s.srcId] ?: BtrxRc35.Trend.UNKNOWN
            val ell = BtrxRc35.searchEllipse(s, snap.tUs, trend, focused = false, show = true) ?: continue
            areas += s.key to (ell.majorM * ell.minorM)
        }
        return areas.sortedBy { it.second }.take(3).map { it.first }.toSet()
    }

    fun countLogged(focused: Boolean, labelShown: Boolean): Boolean = focused || labelShown

    /** First line for a key prints. Later lines wait until [INTERVAL_MS] have passed. */
    class CountThrottle {
        private val lastMs = HashMap<Long, Long>()

        fun allow(key: Long, nowMs: Long): Boolean {
            val prev = lastMs[key]
            if (prev != null && nowMs >= prev && nowMs - prev < INTERVAL_MS) return false
            lastMs[key] = nowMs
            return true
        }
    }
}
