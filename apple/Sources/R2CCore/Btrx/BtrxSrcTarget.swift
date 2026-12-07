import Foundation

/// The app picks the steering target. The pod does not. Candidates are already filtered:
/// mapped, at least one RSSI, age ≠ 255, and not muted, ignored, own, or dropped by Ignore.
public final class BtrxSrcTarget {
    public struct Cand: Equatable, Sendable {
        public let srcId: Int
        public let bestRssi: Int
        public let readingMs: Int64
        public init(srcId: Int, bestRssi: Int, readingMs: Int64) {
            self.srcId = srcId; self.bestRssi = bestRssi; self.readingMs = readingMs
        }
    }

    public static let holdMs: Int64 = 3_000
    public static let beatDb = 3
    public static let confirm = 2

    private var current = 0
    private var currentRssi = Int.min
    private var lastHeardMs = Int64.min
    private var challenger = 0
    private var challengerStreak = 0

    public init() {}

    public func reset() {
        current = 0
        currentRssi = Int.min
        lastHeardMs = Int64.min
        challenger = 0
        challengerStreak = 0
    }

    /// The src id to steer on, or 0 when this report has no candidate and the hold has expired.
    public func pick(_ candidates: [Cand], focusedSrcId: Int, reportMs: Int64) -> Int {
        if focusedSrcId != 0, let c = candidates.first(where: { $0.srcId == focusedSrcId }) {
            hold(c)
            return current
        }
        if let heard = candidates.first(where: { $0.srcId == current }) {
            currentRssi = heard.bestRssi
            lastHeardMs = heard.readingMs
        }
        let held = current != 0 && reportMs - lastHeardMs <= Self.holdMs && reportMs >= lastHeardMs
        let rival: Cand? = held ? strongest(candidates.filter { $0.srcId != current && $0.bestRssi >= currentRssi + Self.beatDb }) : nil
        if let rival {
            if rival.srcId == challenger { challengerStreak += 1 }
            else { challenger = rival.srcId; challengerStreak = 1 }
            if challengerStreak >= Self.confirm, let c = candidates.first(where: { $0.srcId == challenger }) {
                hold(c)
            }
            return current
        }
        challenger = 0
        challengerStreak = 0
        if held { return current }
        guard let best = strongest(candidates) else {
            current = 0
            return 0
        }
        hold(best)
        return current
    }

    /// Loudest candidate. An equal RSSI goes to the lower src id.
    private func strongest(_ candidates: [Cand]) -> Cand? {
        candidates.max { a, b in
            if a.bestRssi != b.bestRssi { return a.bestRssi < b.bestRssi }
            return a.srcId > b.srcId
        }
    }

    private func hold(_ c: Cand) {
        current = c.srcId
        currentRssi = c.bestRssi
        lastHeardMs = c.readingMs
        challenger = 0
        challengerStreak = 0
    }

    public static func bestRssi(port: Int?, stbd: Int?) -> Int? {
        [port, stbd].compactMap { $0 }.max()
    }
}
