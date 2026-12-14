package org.ncssar.rid2caltopo.btrx

/**
 * Whether the map's BTRX readiness strip may show. Hidden until a Desk Pod is set up
 * ([BtrxMapStatus.setUp]) and one has been found or a connection has started this session.
 * The readiness report itself is unchanged.
 */
object BtrxReadinessStripGate {
    fun show(setUp: Boolean, detected: Boolean): Boolean = setUp && detected
}
