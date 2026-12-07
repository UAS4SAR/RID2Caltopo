package org.ncssar.rid2caltopo.btrx

/**
 * RC-36b own aircraft. The DJI name rule is answered with STEER_MUTE op 3 (saved ignore)
 * after it holds on [REPORTS] consecutive reports spanning at least [SPAN_MS], with no
 * weaker named sample between them. FILTER_ACK ok=0 falls back to the op 1 mute and retries
 * op 3 at most every [RETRY_MS] while the source is still heard. A full ignore list stays
 * on the mute. HEALTH exclude bit 0x10, a source that stops being heard, and "Not mine"
 * send nothing.
 *
 * The Desk Pod model sends op 3 through the existing saved-ignore path and op 4 on undo.
 */
class BtrxOwnIgnore {
    enum class Path { LOCAL_MUTE, SAVED_IGNORE, POD_LEARNED }

    data class View(
        val srcId: Int,
        val label: String,
        val rule: Boolean,
        val named: Boolean,
        val heard: Boolean,
        val blocked: Boolean,
    )

    data class Send(val srcId: Int, val label: String, val retry: Boolean)

    data class Step(val ignore: List<Send>, val muteSrc: Set<Int>, val logs: List<String>) {
        companion object {
            val EMPTY = Step(emptyList(), emptySet(), emptyList())
        }
    }

    private class Row {
        var label: String = "-"
        var hits: Int = 0
        var firstMs: Long = 0L
        var lastMs: Long = 0L
        var phase: Int = WATCH
        var nextRetryMs: Long = 0L
        var sent: Boolean = false
    }

    private val rows = HashMap<Int, Row>()

    fun knows(srcId: Int): Boolean = srcId in rows

    fun savedSrcIds(): Set<Int> = rows.filterValues { it.phase == SAVED }.keys

    fun reset() = rows.clear()

    /**
     * One snapshot. [views] are the sources still in the snapshot; a watched id that is
     * absent is treated as no longer heard.
     */
    fun note(
        nowMs: Long,
        views: List<View>,
        savedIgnoreSupported: Boolean,
        podLearnedOwn: Boolean,
        listFull: Boolean,
    ): Step {
        if (!savedIgnoreSupported) return Step.EMPTY
        val ignore = ArrayList<Send>()
        val mute = HashSet<Int>()
        val present = views.map { it.srcId }.toSet()
        for (id in rows.keys.toList()) {
            if (id !in present) noteOne(nowMs, View(id, rows[id]?.label ?: "-", false, false, false, false), podLearnedOwn, listFull, ignore, mute)
        }
        for (v in views) noteOne(nowMs, v, podLearnedOwn, listFull, ignore, mute)
        return Step(ignore, mute, emptyList())
    }

    fun onAck(nowMs: Long, srcId: Int, ok: Int, listFull: Boolean): Step {
        val row = rows[srcId] ?: return Step.EMPTY
        if (row.phase != WAIT && row.phase != FALLBACK) return Step.EMPTY
        return if (ok == 1) {
            row.phase = SAVED
            Step(emptyList(), emptySet(), listOf(line(srcId, row.label, "ok")))
        } else {
            row.phase = FALLBACK
            row.nextRetryMs = if (listFull) Long.MAX_VALUE else nowMs + RETRY_MS
            Step(emptyList(), setOf(srcId), listOf(line(srcId, row.label, "refused")))
        }
    }

    /**
     * The same device came back under [srcId] after an address change. Op 3 is sent on the
     * saved-ignore path; this row waits for that FILTER_ACK and does not send a second one.
     * Returns false when op 3 is already waiting or saved.
     */
    fun adopt(srcId: Int): Boolean {
        val row = rows.getOrPut(srcId) { Row() }
        if (row.phase == SAVED || row.phase == WAIT) return false
        row.phase = WAIT
        row.sent = true
        if (row.label.isEmpty()) row.label = "-"
        return true
    }

    /** The link did not take the op 3. Stay on the watch so a later snapshot can send it. */
    fun abort(srcId: Int, nowMs: Long) {
        val row = rows[srcId] ?: return
        if (row.phase == WAIT) {
            row.phase = WATCH
            row.sent = false
            row.nextRetryMs = nowMs + RETRY_MS
        }
    }

    /** Undo: op 4 uses the src id op 3 was sent with. Null when op 3 was never sent. */
    fun undo(srcId: Int): Int? {
        val row = rows.remove(srcId) ?: return null
        return if (row.sent) srcId else null
    }

    private fun noteOne(
        nowMs: Long,
        v: View,
        podLearnedOwn: Boolean,
        listFull: Boolean,
        ignore: MutableList<Send>,
        mute: MutableSet<Int>,
    ) {
        if (!v.rule && !v.named && !v.blocked && v.heard && v.srcId !in rows) return
        val row = rows.getOrPut(v.srcId) { Row() }
        if (v.label.isNotEmpty()) row.label = v.label
        if (v.blocked || podLearnedOwn || !v.heard) {
            if (v.blocked) rows.remove(v.srcId)
            else row.hits = 0
            return
        }
        if (v.rule) {
            if (row.hits == 0) row.firstMs = nowMs
            row.hits++
            row.lastMs = nowMs
        } else if (v.named) {
            row.hits = 0
        }
        when (row.phase) {
            WATCH -> {
                if (v.rule && row.hits >= REPORTS && row.lastMs - row.firstMs >= SPAN_MS && nowMs >= row.nextRetryMs) {
                    row.phase = WAIT
                    row.sent = true
                    ignore += Send(v.srcId, row.label, retry = false)
                }
            }
            FALLBACK -> {
                if (v.rule) mute += v.srcId
                if (v.rule && !listFull && nowMs >= row.nextRetryMs) {
                    row.nextRetryMs = nowMs + RETRY_MS
                    ignore += Send(v.srcId, row.label, retry = true)
                }
            }
        }
    }

    companion object {
        const val REPORTS = 3
        const val SPAN_MS = 3_000L
        const val RETRY_MS = 30_000L
        private const val WATCH = 0
        private const val WAIT = 1
        private const val SAVED = 2
        private const val FALLBACK = 3

        fun line(srcId: Int, label: String, result: String) =
            "BBMUTE own_ignore src=$srcId label=${label.ifEmpty { "-" }} op=3 result=$result"
    }
}
