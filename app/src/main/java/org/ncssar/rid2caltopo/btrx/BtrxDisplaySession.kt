package org.ncssar.rid2caltopo.btrx

/**
 * Dec 22 2026: the displayed BTRX state belongs to the process session, not to a link.
 * A transient Desk Pod link drop and reconnect to the same Desk Pod keeps the displayed
 * sources, signal book, pinpoint and ignores. Only a different Desk Pod clears it here;
 * a Drone Pod restart (pod time going backwards), a new service start in this process, and an
 * explicit user clear keep their own clears. Same rule as iOS BtrxDisplaySession.
 */
object BtrxDisplaySession {
    /** A Desk Pod finished configuring with node [connectedNode]. [previousNode] is the Desk Pod
     *  node last configured in this process (null before the first one). */
    fun reconnectClearsDisplay(previousNode: Long?, connectedNode: Long): Boolean =
        previousNode != null && previousNode != connectedNode
}
