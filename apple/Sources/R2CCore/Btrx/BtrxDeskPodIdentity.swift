import Foundation

/// Build 483: is this Bluetooth device one of our BTRX Desk Pods, or could it be any Meshtastic radio?
/// The scan is filtered only on the Meshtastic service UUID, so a scan result alone proves nothing.
///
/// A scan result counts as "Desk Pod seen" only when its peripheral id is the remembered or approved Desk Pod,
/// or its advertised name starts with `namePrefix` (firmware 0x0119 names the Desk Pod BTRXDesk_xxxx; older
/// builds keep the Meshtastic name). Anything else counts only after the link is READY and a BTRX HEALTH or
/// ROLE_REPORT with role desk-pod came from the connected node. A connect attempt or phase change alone never counts.
public enum BtrxDeskPodIdentity {
    public static let namePrefix = "BTRXDesk_"

    public static func scanResultIsDeskPod(id: UUID?, name: String?, knownIds: [UUID?]) -> Bool {
        if let id, knownIds.contains(where: { $0 == id }) { return true }
        return nameIsDeskPod(name)
    }

    public static func nameIsDeskPod(_ name: String?) -> Bool {
        guard let name else { return false }
        return name.trimmingCharacters(in: .whitespaces).lowercased().hasPrefix(namePrefix.lowercased())
    }

    /// The connected node proved it is a Desk Pod: link READY, frame from the connected node, role desk-pod,
    /// and not the faulted-Drone-Pod-appearing-as-desk case.
    public static func confirmedByFrame(ready: Bool, fromConnectedNode: Bool, role: Int?, faultedDronePod: Bool = false) -> Bool {
        ready && fromConnectedNode && role == BtrxProtocol.roleDeskPod && !faultedDronePod
    }
}
