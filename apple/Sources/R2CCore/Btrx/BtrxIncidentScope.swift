import Foundation

/// Incident-map gate for searcher filtering and multi-drone BTRX relay.
public enum BtrxIncidentScope {
    public static func hasIncidentMap(_ mapId: String?) -> Bool {
        let id = (mapId ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if id.isEmpty { return false }
        return !id.lowercased().hasPrefix("standalone_")
    }

    /// Relay needs an incident map, local BTRX active, and at least one other BTRX-active peer.
    public static func relayEnabled(mapId: String?, localBtrxActive: Bool, onlinePeerBtrxCount: Int) -> Bool {
        hasIncidentMap(mapId) && localBtrxActive && onlinePeerBtrxCount >= 1
    }
}
