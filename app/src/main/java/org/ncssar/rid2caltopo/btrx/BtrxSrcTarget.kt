package org.ncssar.rid2caltopo.btrx

/**
 * The app picks the steering target. The pod does not. Candidates are already filtered:
 * mapped, at least one RSSI, age ≠ 255, and not muted, ignored, own, or dropped by Ignore.
 */
class BtrxSrcTarget {
    data class Cand(val srcId: Int, val bestRssi: Int, val readingMs: Long)

    private var current = 0
    private var currentRssi = Int.MIN_VALUE
    private var lastHeardMs = Long.MIN_VALUE
    private var challenger = 0
    private var challengerStreak = 0

    fun reset() {
        current = 0
        currentRssi = Int.MIN_VALUE
        lastHeardMs = Long.MIN_VALUE
        challenger = 0
        challengerStreak = 0
    }

    /** The src id to steer on, or 0 when this report has no candidate and the hold has expired. */
    fun pick(candidates: List<Cand>, focusedSrcId: Int, reportMs: Long): Int {
        if (focusedSrcId != 0 && candidates.any { it.srcId == focusedSrcId }) {
            val c = candidates.first { it.srcId == focusedSrcId }
            hold(c)
            return current
        }
        val heard = candidates.firstOrNull { it.srcId == current }
        if (heard != null) {
            currentRssi = heard.bestRssi
            lastHeardMs = heard.readingMs
        }
        val held = current != 0 && reportMs - lastHeardMs <= HOLD_MS && reportMs >= lastHeardMs
        val rival = if (held) strongest(candidates.filter { it.srcId != current && it.bestRssi >= currentRssi + BEAT_DB }) else null
        if (rival != null) {
            if (rival.srcId == challenger) challengerStreak++ else {
                challenger = rival.srcId
                challengerStreak = 1
            }
            if (challengerStreak >= CONFIRM) {
                val c = candidates.first { it.srcId == challenger }
                hold(c)
            }
            return current
        }
        challenger = 0
        challengerStreak = 0
        if (held) return current
        val best = strongest(candidates)
        if (best == null) {
            current = 0
            return 0
        }
        hold(best)
        return current
    }

    /** Loudest candidate. An equal RSSI goes to the lower src id. */
    private fun strongest(candidates: List<Cand>): Cand? =
        candidates.maxWithOrNull(compareBy<Cand> { it.bestRssi }.thenByDescending { it.srcId })

    private fun hold(c: Cand) {
        current = c.srcId
        currentRssi = c.bestRssi
        lastHeardMs = c.readingMs
        challenger = 0
        challengerStreak = 0
    }

    companion object {
        const val HOLD_MS = 3_000L
        const val BEAT_DB = 3
        const val CONFIRM = 2

        fun bestRssi(port: Int?, stbd: Int?): Int? = listOfNotNull(port, stbd).maxOrNull()
    }
}
