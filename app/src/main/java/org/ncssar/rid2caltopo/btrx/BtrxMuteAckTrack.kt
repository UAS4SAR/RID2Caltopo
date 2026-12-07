package org.ncssar.rid2caltopo.btrx

/**
 * STEER_MUTE ops 0-2 wait for MUTE_ACK on build 0x0111. Ops are idempotent.
 * Result 0 or 1 is success. Result 2 is refused. An evicted id is not held on the pod.
 */
class BtrxMuteAckTrack {
    data class Send(val op: Int, val srcId: Int)

    class Inflight(val op: Int, val srcId: Int, var sends: Int, var sentAtMs: Long)

    private val inflight = ArrayList<Inflight>()
    private val held = HashSet<Int>()
    private var lowStreak = 0

    fun heldIds(): Set<Int> = held.toSet()
    fun inFlight(): Boolean = inflight.isNotEmpty()

    fun resetHeld() {
        held.clear()
        inflight.clear()
        lowStreak = 0
    }

    fun noteSend(op: Int, srcId: Int, nowMs: Long) {
        val row = inflight.firstOrNull { it.op == op && it.srcId == srcId }
        if (row == null) inflight += Inflight(op, srcId, 1, nowMs)
        else {
            row.sends++
            row.sentAtMs = nowMs
        }
    }

    /** Resends due now, and ops that have had 3 sends with no ack. */
    fun due(nowMs: Long): Pair<List<Send>, List<Send>> {
        val resend = ArrayList<Send>()
        val gaveUp = ArrayList<Send>()
        val keep = ArrayList<Inflight>()
        for (row in inflight) {
            if (nowMs - row.sentAtMs < RETRY_MS) {
                keep += row
                continue
            }
            if (row.sends >= MAX_SENDS) gaveUp += Send(row.op, row.srcId)
            else {
                resend += Send(row.op, row.srcId)
                keep += row
            }
        }
        inflight.clear()
        inflight += keep
        return resend to gaveUp
    }

    fun onAck(ack: BtrxRc37Wire.MuteAck): String? {
        inflight.removeAll { it.op == ack.op && it.srcId == ack.srcId }
        var log: String? = null
        when (ack.result) {
            0, 1 -> when (ack.op) {
                BtrxProtocol.MUTE_CLEAR -> held.clear()
                BtrxProtocol.MUTE_ADD -> if (ack.srcId != 0) held += ack.srcId
                BtrxProtocol.MUTE_REMOVE -> held.remove(ack.srcId)
            }
            2 -> {
                if (ack.op == BtrxProtocol.MUTE_ADD) held.remove(ack.srcId)
                log = "BBMUTE refused op=${opName(ack.op)} id=0x%04x".format(ack.srcId)
            }
        }
        if (ack.evicted != 0) {
            held.remove(ack.evicted)
            val ev = "BBMUTE evicted id=0x%04x (pod holds %d)".format(ack.evicted, ack.muteCount)
            log = if (log == null) ev else "$log; $ev"
        }
        return log
    }

    /**
     * Pod mute_count below the number the app believes the pod holds, with nothing in flight,
     * on two SRC_REPORTs in a row: the pod cleared mutes. Returns true once, on the second report.
     */
    fun noteMuteCount(count: Int, nowMs: Long): Boolean {
        if (inflight.isNotEmpty() || count >= held.size) {
            lowStreak = 0
            return false
        }
        lowStreak++
        if (lowStreak < 2) return false
        lowStreak = 0
        return true
    }

    fun markNotHeld(srcId: Int) {
        held.remove(srcId)
    }

    companion object {
        const val RETRY_MS = 2_000L
        const val MAX_SENDS = 3
        fun opName(op: Int): String = when (op) {
            BtrxProtocol.MUTE_CLEAR -> "clear"
            BtrxProtocol.MUTE_ADD -> "add"
            BtrxProtocol.MUTE_REMOVE -> "remove"
            else -> op.toString()
        }
        fun giveUpLine(op: Int, srcId: Int) =
            "BBMUTE no answer op=${opName(op)} id=0x%04x after 3 sends".format(srcId)
        fun clearedLine(podCount: Int, held: Int) =
            "BBMUTE pod mute_count $podCount < $held held: pod cleared mutes; re-sending"
    }
}
