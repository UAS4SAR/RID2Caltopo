package org.ncssar.rid2caltopo.btrx

/**
 * Which protect_id a GATTQ_CFG should carry, and when a target change is allowed to send.
 * 0xFFFF is none. A change inside [DEBOUNCE_MS] of the last send is held until that time
 * has passed, or until [flush] on reconnect or pod restart. An unchanged id does not send.
 */
class BtrxGattqProtect {
    private var lastSent: Int? = null
    private var pending: Int? = null
    private var sentAt = 0L

    /** The id to put on the wire. 0 and any other "no target" is [NONE]. */
    fun protectId(targetSrcId: Int): Int = if (targetSrcId == 0) NONE else targetSrcId and 0xFFFF

    /**
     * A new target. Returns the id to send now, or null when nothing should go out for the id.
     * Does not count as sent until [commit].
     */
    fun onTarget(targetSrcId: Int, nowMs: Long): Int? {
        val id = protectId(targetSrcId)
        if (id == (lastSent ?: NONE)) {
            pending = null
            return null
        }
        pending = id
        if (lastSent != null && nowMs - sentAt < DEBOUNCE_MS) return null
        return id
    }

    /** A held change whose debounce has elapsed, or null. */
    fun poll(nowMs: Long): Int? {
        val id = pending ?: return null
        if (lastSent != null && nowMs - sentAt < DEBOUNCE_MS) return null
        return id
    }

    /** The held id, ignoring the debounce. Null when nothing is waiting. */
    fun flush(): Int? = pending

    /** The cfg with [id] went out. A held change is dropped; this id is the baseline. */
    fun commit(id: Int, nowMs: Long) {
        lastSent = id and 0xFFFF
        sentAt = nowMs
        pending = null
    }

    companion object {
        const val NONE = 0xFFFF
        const val DEBOUNCE_MS = 2_000L
    }
}
