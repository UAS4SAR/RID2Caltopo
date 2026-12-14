package org.ncssar.rid2caltopo.btrx

/**
 * Build 483: is this Bluetooth device one of our BTRX Desk Pods, or could it be any Meshtastic radio?
 * The scan is filtered only on the Meshtastic service UUID, so a scan result alone proves nothing.
 *
 * A scan result counts as "Desk Pod seen" only when its address (Android) or peripheral id (iOS) is the
 * remembered or approved Desk Pod, or its advertised name starts with [NAME_PREFIX] (firmware 0x0119 names
 * the Desk Pod BTRXDesk_xxxx; older builds keep the Meshtastic name). Anything else counts only after the
 * link is READY and a BTRX HEALTH or ROLE_REPORT with role desk-pod came from the connected node.
 * A connect attempt, GATT open or phase change alone never counts.
 */
object BtrxDeskPodIdentity {
    const val NAME_PREFIX = "BTRXDesk_"

    /** The scan result is the remembered/approved Desk Pod, or advertises a BTRX Desk Pod name. */
    fun scanResultIsDeskPod(id: String?, name: String?, knownIds: Collection<String?>): Boolean {
        if (id != null && knownIds.any { it != null && it.equals(id, ignoreCase = true) }) return true
        return nameIsDeskPod(name)
    }

    fun nameIsDeskPod(name: String?): Boolean =
        name != null && name.trim().startsWith(NAME_PREFIX, ignoreCase = true)

    /**
     * The connected node proved it is a Desk Pod: the link is READY and a BTRX HEALTH or ROLE_REPORT
     * from the connected node (fromConnectedNode) carried role [BtrxProtocol.ROLE_DESK_POD] and was not
     * the faulted-Drone-Pod-appearing-as-desk case.
     */
    fun confirmedByFrame(ready: Boolean, fromConnectedNode: Boolean, role: Int?, faultedDronePod: Boolean = false): Boolean =
        ready && fromConnectedNode && role == BtrxProtocol.ROLE_DESK_POD && !faultedDronePod
}
