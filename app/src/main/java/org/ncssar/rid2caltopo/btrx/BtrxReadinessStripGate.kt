package org.ncssar.rid2caltopo.btrx

/**
 * Whether the map's BTRX readiness strip and status chip may show. Hidden until a Desk Pod
 * is set up ([BtrxMapStatus.setUp]), one has been found this session, and the operator has
 * accepted that Desk Pod or the link is already up. The readiness report itself is unchanged.
 */
object BtrxReadinessStripGate {
    /**
     * [choiceApproved]: Yes / a picked Desk Pod this session, or a USB debug link (no prompt).
     * [linkReady]: link phase READY, including READY paused for USB.
     */
    fun show(setUp: Boolean, detected: Boolean, choiceApproved: Boolean, linkReady: Boolean): Boolean =
        setUp && detected && (choiceApproved || linkReady)
}
