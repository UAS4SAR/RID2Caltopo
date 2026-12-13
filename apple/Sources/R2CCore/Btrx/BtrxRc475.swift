import Foundation

/// Build 475. When a focused or pinpointed source goes quiet, rank up to two likely
/// replacement addresses. Pure: the card calls `rank`; only a tap calls `Chooser.tap`.
/// Same constants, scores, sentences, and log lines as Android's BtrxRc475.kt.
public enum BtrxRc475 {
    public static let BEFORE_S: Int64 = 10
    public static let AFTER_S: Int64 = 20
    public static let RSSI_TOL_DB = 6.0
    public static let RATE_RATIO_MAX = 2.0
    public static let MAX_CANDIDATES = 2
    public static let MIN_SCORE = 0.35
    public static let NONE_YET = "No likely new address yet"
    public static let VIA_FOCUS = "focus"
    public static let VIA_PINPOINT = "pinpoint"
    private static let recentN = 10

    public struct Candidate: Equatable, Sendable, Identifiable {
        public var id: UInt64 { key }
        public var key: UInt64
        public var srcId: Int
        public var label: String
        public var rssiDbm: Int
        public var reports: Int
        public var score: Double
        public var dRssi: Double
        public var rateRatio: Double
        public var dtS: Double
        public var rank: Int
        public init(key: UInt64, srcId: Int, label: String, rssiDbm: Int, reports: Int, score: Double,
                    dRssi: Double, rateRatio: Double, dtS: Double, rank: Int) {
            self.key = key; self.srcId = srcId; self.label = label; self.rssiDbm = rssiDbm
            self.reports = reports; self.score = score; self.dRssi = dRssi; self.rateRatio = rateRatio
            self.dtS = dtS; self.rank = rank
        }
    }

    public struct QuietCard: Equatable, Sendable {
        public var quietKey: UInt64
        public var quietSrc: Int
        public var quietLabel: String
        public var sentence: String
        public var candidates: [Candidate]
        public init(quietKey: UInt64, quietSrc: Int, quietLabel: String, sentence: String, candidates: [Candidate]) {
            self.quietKey = quietKey; self.quietSrc = quietSrc; self.quietLabel = quietLabel
            self.sentence = sentence; self.candidates = candidates
        }
    }

    public static func rowText(_ c: Candidate) -> String { "\(c.label) \(c.rssiDbm) dBm \(c.reports) reports" }

    public static func sentence(label: String, quietMs: Int64, othersLive: Bool, candidates: [Candidate]) -> String {
        let q = BtrxQuietReason.clockMs(quietMs)
        if !othersLive { return "\(label) went quiet (\(q)). Nothing else is being heard." }
        let base = "\(label) went quiet (\(q)). Others are still heard — it may have changed address."
        if candidates.isEmpty { return base + " " + NONE_YET }
        return base
    }

    public static func logLine(quiet: String, ranked: [Candidate]) -> String {
        guard let best = ranked.first else {
            return "BBROTATE quiet=\(quiet) n=0 best=- best_dt_s=- best_drssi=- best_rate_ratio=- best_score=-"
        }
        return "BBROTATE quiet=\(quiet) n=\(ranked.count) best=\(best.label) best_dt_s=\(fmt(best.dtS)) " +
            "best_drssi=\(fmt(best.dRssi)) best_rate_ratio=\(fmt(best.rateRatio)) best_score=\(fmt(best.score))"
    }

    public static func followLog(quiet: String, to: String, rank: Int, via: String) -> String {
        "BBROTATE follow quiet=\(quiet) to=\(to) rank=\(rank) via=\(via)"
    }

    /// Likely replacements for `quiet`. `blockedKeys` are user mute, row ignore, and category
    /// rule. `tempAudibleKeys` stay eligible: a Pinpoint temp mute is not a user mute.
    /// `recentRssi` is the last up-to-10 readings; empty falls back to the current dBm.
    public static func rank(_ quiet: BtrxBearingSource, sources: [BtrxBearingSource], nowUs: Int64,
                            recentRssi: [UInt64: [Int]] = [:], blockedKeys: Set<UInt64> = [],
                            tempAudibleKeys: Set<UInt64> = []) -> [Candidate] {
        guard let quietRate = perSecond(quiet), let quietMed = median(readings(quiet, recentRssi)) else { return [] }
        let start = quiet.lastHeardUs - BEFORE_S * 1_000_000
        let end = quiet.lastHeardUs + AFTER_S * 1_000_000
        let windowS = Double(max(BEFORE_S, AFTER_S))
        var out: [Candidate] = []
        for s in sources {
            if s.key == quiet.key || s.superseded { continue }
            if blockedKeys.contains(s.key) || s.ignored { continue }
            if s.muted && !tempAudibleKeys.contains(s.key) { continue }
            if !sameClass(quiet, s) { continue }
            if s.firstHeardUs < start || s.firstHeardUs > end { continue }
            if !BtrxFreshness.freshUs(hostNowUs: nowUs, lastHeardHostUs: s.lastHeardUs) { continue }
            guard let rssi = s.lastRssiDbm, let med = median(readings(s, recentRssi)) else { continue }
            let dRssi = med - quietMed
            if abs(dRssi) > RSSI_TOL_DB { continue }
            guard let rate = perSecond(s) else { continue }
            let ratio = rate / quietRate
            if ratio < 1.0 / RATE_RATIO_MAX || ratio > RATE_RATIO_MAX { continue }
            let dtS = Double(s.firstHeardUs - quiet.lastHeardUs) / 1_000_000
            let timeScore = clamp01(1 - abs(dtS) / windowS)
            let rssiScore = clamp01(1 - abs(dRssi) / RSSI_TOL_DB)
            let rateScore = clamp01(1 - abs(log(ratio)) / log(RATE_RATIO_MAX))
            let score = 0.4 * timeScore + 0.4 * rssiScore + 0.2 * rateScore
            if score < MIN_SCORE { continue }
            let reports = s.reportsIn > 0 ? s.reportsIn : s.reportsUsed
            out.append(Candidate(key: s.key, srcId: s.srcId, label: s.uiName, rssiDbm: rssi, reports: reports,
                                 score: score, dRssi: dRssi, rateRatio: ratio, dtS: dtS, rank: 0))
        }
        out.sort { a, b in
            if a.score != b.score { return a.score > b.score }
            let da = abs(a.dRssi), db = abs(b.dRssi)
            if da != db { return da < db }
            return a.label < b.label
        }
        return out.prefix(MAX_CANDIDATES).enumerated().map { i, c in
            var copy = c
            copy.rank = i + 1
            return copy
        }
    }

    /// Last up-to-10 RSSI samples. Records one value when the report count moves forward.
    public final class Recent: @unchecked Sendable {
        private var counts: [UInt64: Int] = [:]
        private var samples: [UInt64: [Int]] = [:]

        public init() {}

        public func clear() {
            counts.removeAll()
            samples.removeAll()
        }

        public func note(_ sources: [BtrxBearingSource]) {
            let live = Set(sources.map(\.key))
            counts = counts.filter { live.contains($0.key) }
            samples = samples.filter { live.contains($0.key) }
            for s in sources {
                let prev = counts[s.key]
                counts[s.key] = s.reportsIn
                guard let rssi = s.lastRssiDbm else { continue }
                if let prev, s.reportsIn <= prev { continue }
                var q = samples[s.key] ?? []
                q.append(rssi)
                if q.count > recentN { q.removeFirst(q.count - recentN) }
                samples[s.key] = q
            }
        }

        public func of(_ key: UInt64) -> [Int] { samples[key] ?? [] }
    }

    /// Logs when the ranked labels change. A repeat of the same list returns nil.
    public final class Watch: @unchecked Sendable {
        private var sig: String?
        public init() {}
        public func clear() { sig = nil }
        public func note(quiet: String, ranked: [Candidate]) -> String? {
            let next = quiet + "|" + ranked.map(\.label).joined(separator: ",")
            if next == sig { return nil }
            sig = next
            return BtrxRc475.logLine(quiet: quiet, ranked: ranked)
        }
    }

    /// Holds focus and the pinpoint target. `tick` only ranks. `tap` is the only write.
    public final class Chooser: @unchecked Sendable {
        public var focusKey: UInt64
        public var pinpointSrc: Int
        public init(focusKey: UInt64, pinpointSrc: Int = 0) {
            self.focusKey = focusKey
            self.pinpointSrc = pinpointSrc
        }

        public func tick(_ quiet: BtrxBearingSource, sources: [BtrxBearingSource], nowUs: Int64,
                         recentRssi: [UInt64: [Int]] = [:], blockedKeys: Set<UInt64> = [],
                         tempAudibleKeys: Set<UInt64> = []) -> [Candidate] {
            BtrxRc475.rank(quiet, sources: sources, nowUs: nowUs, recentRssi: recentRssi,
                           blockedKeys: blockedKeys, tempAudibleKeys: tempAudibleKeys)
        }

        public func tap(_ c: Candidate, quietLabel: String, via: String) -> String {
            if via == BtrxRc475.VIA_PINPOINT { pinpointSrc = c.srcId } else { focusKey = c.key }
            return BtrxRc475.followLog(quiet: quietLabel, to: c.label, rank: c.rank, via: via)
        }
    }

    private static func readings(_ s: BtrxBearingSource, _ recent: [UInt64: [Int]]) -> [Int] {
        let saved = Array((recent[s.key] ?? []).suffix(recentN))
        if !saved.isEmpty { return saved }
        return s.lastRssiDbm.map { [$0] } ?? []
    }

    private static func median(_ values: [Int]) -> Double? {
        if values.isEmpty { return nil }
        let v = values.sorted()
        let n = v.count
        if n % 2 == 1 { return Double(v[n / 2]) }
        return Double(v[n / 2 - 1] + v[n / 2]) / 2
    }

    private static func perSecond(_ s: BtrxBearingSource) -> Double? {
        let n = s.reportsIn > 0 ? s.reportsIn : s.reportsUsed
        if n <= 0 { return nil }
        let span = Double(max(Int64(0), s.lastHeardUs - s.firstHeardUs)) / 1_000_000
        if span <= 0 { return nil }
        return Double(n) / span
    }

    private static func company(_ s: BtrxBearingSource) -> Int { s.companyId != 0 ? s.companyId : s.make }

    private static func samsung42(_ s: BtrxBearingSource) -> Bool {
        let named = s.uiName.lowercased().hasPrefix("samsung") || s.makeName?.caseInsensitiveCompare("Samsung") == .orderedSame
        let sam = company(s) == BtrxRc33.companySamsung || named
        return sam && s.modelKind == BtrxIdentText.modelMfgType && (s.model & 0xFF) == 0x42
    }

    /// Same company and model kind, or both Samsung manufacturer type 0x42.
    private static func sameClass(_ a: BtrxBearingSource, _ b: BtrxBearingSource) -> Bool {
        if samsung42(a) && samsung42(b) { return true }
        let ca = company(a), cb = company(b)
        if ca == 0 || ca != cb || a.modelKind != b.modelKind { return false }
        if a.modelKind == BtrxIdentText.modelMfgType && (a.model & 0xFF) != (b.model & 0xFF) { return false }
        return true
    }

    private static func clamp01(_ v: Double) -> Double { min(1, max(0, v)) }

    /// Two decimals, US dot, trailing zeros dropped. Matches Android `Locale.US`.
    private static func fmt(_ v: Double) -> String {
        let neg = v < 0
        let scaled = Int((abs(v) * 100).rounded())
        let whole = scaled / 100
        let frac = scaled % 100
        let body: String
        if frac == 0 { body = "\(whole)" }
        else if frac % 10 == 0 { body = "\(whole).\(frac / 10)" }
        else { body = String(format: "%d.%02d", whole, frac) }
        if neg && !(whole == 0 && frac == 0) { return "-" + body }
        return body
    }
}
