package org.ncssar.rid2caltopo.btrx

/**
 * Incident-map gate for searcher filtering and multi-drone BTRX relay.
 * Standalone / empty map ids never enable those features and never send BTRX tracker traffic.
 */
object BtrxIncidentScope {
    fun hasIncidentMap(mapId: String?): Boolean {
        val id = mapId?.trim().orEmpty()
        if (id.isEmpty()) return false
        return !id.startsWith("Standalone_", ignoreCase = true)
    }

    /** Relay needs an incident map, local BTRX active, and at least one other BTRX-active peer. */
    fun relayEnabled(mapId: String?, localBtrxActive: Boolean, onlinePeerBtrxCount: Int): Boolean =
        hasIncidentMap(mapId) && localBtrxActive && onlinePeerBtrxCount >= 1
}
