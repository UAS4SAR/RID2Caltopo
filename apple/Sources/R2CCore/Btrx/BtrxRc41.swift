import Foundation

/// RC-41: which sources get a BBCOUNT line, and the line itself.
/// The receive counters are not changed. A line is logged for the focused source and for
/// sources whose ellipse label is on the map, at most once per 5 s per source.
public enum BtrxRc41 {
    public static let intervalMs: Int64 = 5_000

    public static func heardAgeS(nowUs: Int64, lastHeardUs: Int64) -> Int64 {
        BtrxRc34.ageMs(nowUs: nowUs, thenUs: lastHeardUs) / 1_000
    }

    public static func countLine(srcId: Int, reportsIn: Int, reportsUsed: Int, reportsInWindow: Int, heardAgeS: Int64) -> String {
        "BBCOUNT src=\(srcId) in=\(reportsIn) used=\(reportsUsed) win=\(reportsInWindow) heard_age_s=\(heardAgeS)"
    }

    /// True when this source's search ellipse draws a reports line. iOS labels every such ellipse.
    /// The focused source is logged separately even when this is false.
    public static func showsEllipseReports(_ s: BtrxBearingSource, snap: BtrxBearingSnapshot, listen: BtrxListenMode) -> Bool {
        let mode = BtrxBearingView.drawMode(s, snap, listen: listen)
        if mode == .hidden || mode == .lastHeard { return false }
        let focused = BtrxBearingView.keyFocused(s, focusKey: snap.focusKey)
        guard let search = BtrxRc35.searchEllipse(s, nowUs: snap.tUs, trend: BtrxTrendCache.shared.get(s.key),
                                                  focused: focused, show: mode == .full || mode == .dim),
              !search.lines.isEmpty else { return false }
        return true
    }

    public static func countLogged(focused: Bool, labelShown: Bool) -> Bool { focused || labelShown }

    /// First line for a key prints. Later lines wait until ``intervalMs`` have passed.
    public struct CountThrottle: Equatable, Sendable {
        private var lastMs: [UInt64: Int64] = [:]
        public init() {}

        public mutating func allow(key: UInt64, nowMs: Int64) -> Bool {
            if let prev = lastMs[key], nowMs >= prev, nowMs - prev < BtrxRc41.intervalMs { return false }
            lastMs[key] = nowMs
            return true
        }
    }
}
