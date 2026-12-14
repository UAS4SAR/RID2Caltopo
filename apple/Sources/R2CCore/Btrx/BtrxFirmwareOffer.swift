import Foundation

/// Desk Pod firmware newer in the bundled manifest than on the pod (offer only: no download).
/// Hex builds compare as integers. Unknown or unreadable builds offer nothing.
public enum BtrxFirmwareOffer {
    /// `fwBuild` from manifest JSON, or nil when the field or the text is missing or not hex.
    public static func bundledBuild(manifestJSON: String?) -> Int? {
        guard let manifestJSON else { return nil }
        let pattern = #""fwBuild"\s*:\s*"([^"]+)""#
        guard let regex = try? NSRegularExpression(pattern: pattern),
              let match = regex.firstMatch(in: manifestJSON, range: NSRange(manifestJSON.startIndex..., in: manifestJSON)),
              match.numberOfRanges > 1,
              let range = Range(match.range(at: 1), in: manifestJSON) else { return nil }
        return parseBuild(String(manifestJSON[range]))
    }

    /// A hex build (`0x0119` or `0119`). Nil when blank or not hex.
    public static func parseBuild(_ raw: String?) -> Int? {
        guard var s = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !s.isEmpty else { return nil }
        if s.lowercased().hasPrefix("0x") { s.removeFirst(2) }
        guard !s.isEmpty, s.allSatisfy(\.isHexDigit) else { return nil }
        return Int(s, radix: 16)
    }

    /// The notice while the link is READY, the Desk Pod was detected, and its build is older
    /// than the bundled build. Equal, newer, unknown, or not ready: nil.
    public static func notice(ready: Bool, detected: Bool, deskBuild: Int?, bundledBuild: Int?) -> String? {
        guard ready, detected, let desk = deskBuild, let bundled = bundledBuild, desk < bundled else { return nil }
        return text(desk: desk, bundled: bundled)
    }

    public static func text(desk: Int, bundled: Int) -> String {
        String(format: "Desk Pod firmware 0x%04x → 0x%04x update available", desk, bundled)
    }

    /// Drone Pod build older than the bundle. Nil unless the link is ready, a pod is paired, and both builds are known.
    /// En dash. Lowercase `0x` and four hex digits.
    public static func droneNotice(ready: Bool, paired: Bool, droneBuild: Int?, bundledBuild: Int?) -> String? {
        guard ready, paired, let drone = droneBuild, let bundled = bundledBuild, drone < bundled else { return nil }
        return String(format: "Drone Pod firmware 0x%04x – update to 0x%04x available", drone, bundled)
    }

    /// One line when the comparison changes. No coordinates. Desk-only form kept for existing callers.
    public static func logLine(desk: Int?, bundled: Int?, offer: Bool) -> String {
        let d = desk.map { String(format: "0x%04x", $0) } ?? "none"
        let b = bundled.map { String(format: "0x%04x", $0) } ?? "none"
        return "BBOTA desk=\(d) bundled=\(b) offer=\(offer ? 1 : 0)"
    }

    /// Change-only line including the Drone Pod offer. `offer` is the Desk Pod offer.
    public static func logLine(drone: Int?, desk: Int?, bundled: Int?, offer: Bool, droneOffer: Bool) -> String {
        func hex(_ n: Int?) -> String { n.map { String(format: "0x%04x", $0) } ?? "none" }
        return "BBOTA drone=\(hex(drone)) desk=\(hex(desk)) bundled=\(hex(bundled)) offer=\(offer ? 1 : 0) drone_offer=\(droneOffer ? 1 : 0)"
    }

    /// First build that can enter the bootloader over the air. Older builds need USB.
    public static let otaMinimum = 0x0119

    public struct Row: Identifiable, Sendable, Equatable {
        public enum Action: Sendable, Equatable { case update, usb }
        public let node: BtrxOtaNode
        public let build: Int
        public let bundled: Int
        public let action: Action
        public var id: Int { node.rawValue }
        public var showsUpdate: Bool { action == .update }
        public var text: String {
            switch action {
            case .update: return BtrxOtaText.rowUpdate(node.title, build, bundled)
            case .usb: return BtrxOtaText.rowUsb(node.title, build)
            }
        }
    }

    /// One row per node whose build is known, non-zero, and older than the bundle.
    /// Port build 0 or missing is not a row. Readiness fails do not hide rows: `readinessFailing` is ignored.
    /// Nothing before the Desk Pod link is READY and pairing has been accepted.
    public static func rows(linkReady: Bool, pairingAccepted: Bool, portBuild: Int?, starboardBuild: Int?,
                            deskBuild: Int?, bundledBuild: Int?, readinessFailing: Bool = false) -> [Row] {
        _ = readinessFailing
        guard linkReady, pairingAccepted, let bundled = bundledBuild else { return [] }
        let ordered: [(BtrxOtaNode, Int?)] = [(.port, portBuild), (.starboard, starboardBuild), (.desk, deskBuild)]
        return ordered.compactMap { node, build in
            guard let build, build != 0, build < bundled else { return nil }
            let action: Row.Action = build >= otaMinimum ? .update : .usb
            return Row(node: node, build: build, bundled: bundled, action: action)
        }
    }
}
