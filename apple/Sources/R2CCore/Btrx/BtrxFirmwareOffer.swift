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

    /// One line when the comparison changes. No coordinates.
    public static func logLine(desk: Int?, bundled: Int?, offer: Bool) -> String {
        let d = desk.map { String(format: "0x%04x", $0) } ?? "none"
        let b = bundled.map { String(format: "0x%04x", $0) } ?? "none"
        return "BBOTA desk=\(d) bundled=\(b) offer=\(offer ? 1 : 0)"
    }
}
