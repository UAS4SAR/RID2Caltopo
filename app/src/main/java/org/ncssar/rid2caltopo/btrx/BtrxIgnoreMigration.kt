package org.ncssar.rid2caltopo.btrx

/** Build 492: turns app-side ignores into mutes. Pure, so it is unit tested. */
object BtrxIgnoreMigration {
    data class Source(val key: Long, val srcId: Int, val ignored: Boolean)
    data class Plan(val keys: List<Long>, val srcIds: List<Int>)

    /** The ignored sources among [sources]: their keys become muted and their ignore is cleared. */
    fun plan(sources: List<Source>): Plan {
        val hit = sources.filter { it.ignored }.distinctBy { it.key }
        return Plan(hit.map { it.key }, hit.map { it.srcId }.filter { it != 0 })
    }
}
