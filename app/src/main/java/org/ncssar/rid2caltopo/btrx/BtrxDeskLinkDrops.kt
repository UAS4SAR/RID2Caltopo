package org.ncssar.rid2caltopo.btrx

import java.time.ZoneId
import java.util.Locale
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkPhase

/**
 * Desk Pod link dropouts for this app process, after a Desk Pod has been accepted.
 * Not persisted. The model feeds [onPhase]; Forget, Look for Desk Pods, No/None, and a
 * different Desk Pod call [reset]. The in-app Bluetooth switch and a USB pause do not.
 *
 * A drop starts when the link leaves [LinkPhase.READY] for any other phase except
 * [LinkPhase.OFF] and [LinkPhase.PAUSED_FOR_USB]. It ends on the next READY. The first
 * READY (the link was never up) is not a drop. A further phase while a drop is open
 * keeps the original start and cause. [count] is completed drops and is not capped;
 * [drops] keeps the newest [MAX] completed-or-open drops.
 */
class BtrxDeskLinkDrops(
    private val log: (String) -> Unit = {},
) {
    data class Drop(val startedMs: Long, val endedMs: Long?, val cause: String)

    private val ring = ArrayList<Drop>()
    /** True after READY, until an intentional leave (off or USB pause) or [reset]. */
    private var armed = false

    /** Completed drops this process. The open drop is not included. */
    var count: Int = 0
        private set

    /** Oldest first, at most [MAX], including an open drop. */
    val drops: List<Drop> get() = ring.toList()

    fun reset() {
        ring.clear()
        armed = false
        count = 0
    }

    fun onPhase(phase: LinkPhase, nowMs: Long, rawCause: String? = null) {
        if (phase == LinkPhase.READY) {
            val openAt = ring.indexOfLast { it.endedMs == null }
            if (openAt >= 0) {
                val open = ring[openAt]
                ring[openAt] = open.copy(endedMs = nowMs)
                count++
                log(
                    "Desk Pod link recovered after ${durationText(nowMs - open.startedMs)} (${open.cause}); " +
                        "$count drop(s) this session",
                )
            }
            armed = true
            return
        }
        if (phase == LinkPhase.OFF || phase == LinkPhase.PAUSED_FOR_USB) {
            armed = false
            return
        }
        if (!armed || ring.any { it.endedMs == null }) return
        val cause = classify(rawCause.orEmpty())
        ring.add(Drop(nowMs, null, cause))
        while (ring.size > MAX) ring.removeAt(0)
        log("Desk Pod link dropped ($cause)")
    }

    fun summary(nowMs: Long, zone: ZoneId): String = summary(drops, count, nowMs, zone)

    fun recentLine(nowMs: Long, zone: ZoneId): String? = recentLine(drops, nowMs, zone)

    companion object {
        const val MAX = 20
        const val RECENT = 5

        fun summary(drops: List<Drop>, completed: Int, nowMs: Long, zone: ZoneId): String {
            val open = drops.lastOrNull { it.endedMs == null }
            if (completed == 0 && open == null) return "No dropouts this session"
            if (completed == 0 && open != null) {
                return "Desk Pod link down since ${BtrxDeskPodText.clockHma(open.startedMs, zone)} " +
                    "(${durationText(nowMs - open.startedMs)} so far)"
            }
            val word = if (completed == 1) "time" else "times"
            if (open != null) {
                return "Desk Pod link dropped $completed $word this session, down since " +
                    "${BtrxDeskPodText.clockHma(open.startedMs, zone)} (${durationText(nowMs - open.startedMs)} so far)"
            }
            val last = drops.last { it.endedMs != null }
            val dur = durationText(last.endedMs!! - last.startedMs)
            return "Desk Pod link dropped $completed $word this session, last at " +
                "${BtrxDeskPodText.clockHma(last.startedMs, zone)} for $dur"
        }

        /** Newest first, at most [RECENT]. Null when there is nothing to list. */
        fun recentLine(drops: List<Drop>, nowMs: Long, zone: ZoneId): String? {
            if (drops.isEmpty()) return null
            val parts = drops.takeLast(RECENT).asReversed().map { d ->
                val clock = BtrxDeskPodText.clockHma(d.startedMs, zone)
                val end = d.endedMs
                if (end == null) "$clock ongoing (${durationText(nowMs - d.startedMs)})"
                else "$clock ${durationText(end - d.startedMs)} (${d.cause})"
            }
            return "Recent dropouts: " + parts.joinToString("; ")
        }

        /** Same wording on the Desk Pod screen and in the recovery log. Negative counts as 0 s. */
        fun durationText(ms: Long): String {
            val s = (ms.coerceAtLeast(0L) / 1000L).toInt()
            if (s < 60) return "$s s"
            if (s < 3600) {
                val m = s / 60
                val rem = s % 60
                return if (rem == 0) "$m min" else "$m min $rem s"
            }
            val h = s / 3600
            val m = (s % 3600) / 60
            return if (m == 0) "$h hr" else "$h hr $m min"
        }

        /**
         * A short cause. Adapter, timeout, and "disconnected (status N)" are classified.
         * Another GATT "(status N)" phrase is kept. Anything else is the raw reason with a
         * leading "Bluetooth link lost: " removed, truncated to 80 characters.
         */
        fun classify(raw: String): String {
            var text = raw.trim()
            val prefix = "Bluetooth link lost: "
            if (text.startsWith(prefix)) text = text.substring(prefix.length).trim()
            val lower = text.lowercase(Locale.US)
            if (lower.contains("adapter off") || lower.contains("bluetooth is off") ||
                lower.contains("powered off") || lower.contains("bluetooth state")
            ) {
                return "adapter off"
            }
            if (lower.contains("timed out")) return "timeout"
            Regex("""disconnected \(status (\d+)\)""").find(text)?.let {
                return "disconnected (status ${it.groupValues[1]})"
            }
            Regex("""[A-Za-z][A-Za-z ]*\(status \d+\)""").find(text)?.let { return it.value.trim() }
            val shortened = text.trim().trimEnd('.')
            return if (shortened.length <= 80) shortened else shortened.take(80)
        }
    }
}
