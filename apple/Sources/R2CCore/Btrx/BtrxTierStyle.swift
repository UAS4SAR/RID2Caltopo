import Foundation

/// Paint multipliers and label selection for the 3-tier searcher display.
public enum BtrxTierStyle {
    public static let tier3Grey = 0x8A8A8A
    public static let labelT1 = 20_000_000
    public static let labelT2 = 10_000_000
    public static let labelSubject = 30_000_000
    public static let labelFocus = 40_000_000

    public struct Paint: Equatable, Sendable {
        public var rgb: Int
        public var fillAlpha: Int
        public var strokeAlpha: Int
        public var strokeWidthPt: Float
        public var dashed: Bool
        public var ring1Alpha: Int
        public var ring2Alpha: Int
        public var ringWidthPt: Float
        public var halo: Bool
        public var centerDotPt: Float
        public var labelBgAlpha: Int
        public var suffix: String
        public var drawOrder: Int
    }

    public struct Candidate: Equatable, Sendable {
        public var key: UInt64
        public var tier: BtrxSearcherClassifier.Tier
        public var labelShown: Bool
        public var area: Double
        public var focused: Bool
        public init(key: UInt64, tier: BtrxSearcherClassifier.Tier, labelShown: Bool, area: Double, focused: Bool) {
            self.key = key; self.tier = tier; self.labelShown = labelShown; self.area = area; self.focused = focused
        }
    }

    public static func paint(tier: BtrxSearcherClassifier.Tier, sourceRgb: Int, override: BtrxSearcherClassifier.Override) -> Paint {
        switch tier {
        case .t1Priority:
            return Paint(rgb: sourceRgb, fillAlpha: 64, strokeAlpha: 210, strokeWidthPt: 2.5, dashed: false,
                         ring1Alpha: 255, ring2Alpha: 170, ringWidthPt: 2.5, halo: true, centerDotPt: 5,
                         labelBgAlpha: 0xD9, suffix: override == .subject ? " ★" : "", drawOrder: 2)
        case .t2Possible:
            return Paint(rgb: desaturate(sourceRgb, 0.5), fillAlpha: 16, strokeAlpha: 70, strokeWidthPt: 1.25, dashed: false,
                         ring1Alpha: 110, ring2Alpha: 70, ringWidthPt: 1.25, halo: false, centerDotPt: 3,
                         labelBgAlpha: 0x80, suffix: " · team?", drawOrder: 1)
        case .t3Likely:
            return Paint(rgb: tier3Grey, fillAlpha: 0, strokeAlpha: 48, strokeWidthPt: 1.0, dashed: true,
                         ring1Alpha: 48, ring2Alpha: 32, ringWidthPt: 1.0, halo: false, centerDotPt: 2,
                         labelBgAlpha: 0x60, suffix: " · team", drawOrder: 0)
        }
    }

    public static func labelPriority(base: Int, tier: BtrxSearcherClassifier.Tier, override: BtrxSearcherClassifier.Override, focused: Bool) -> Int {
        let b = min(base, 4_999_999)
        if focused { return labelFocus + b }
        if override == .subject { return labelSubject + b }
        switch tier {
        case .t1Priority: return labelT1 + b
        case .t2Possible: return labelT2 + b
        case .t3Likely: return b
        }
    }

    public static func ellipseLabelKeys(candidates: [Candidate], showSearchers: Bool) -> Set<UInt64> {
        var out = Set(candidates.filter { $0.tier == .t1Priority && $0.labelShown }.map(\.key))
        let remaining = max(0, 3 - out.count)
        if remaining > 0 {
            for c in candidates.filter({ $0.tier == .t2Possible && $0.labelShown }).sorted(by: { $0.area < $1.area }).prefix(remaining) {
                out.insert(c.key)
            }
        }
        let t3 = candidates.filter { $0.tier == .t3Likely && ($0.focused || (showSearchers && $0.labelShown)) }.sorted { $0.area < $1.area }
        for c in t3 where c.focused { out.insert(c.key) }
        if showSearchers {
            let slots = max(0, 3 - out.count)
            for c in t3.filter({ !$0.focused }).prefix(slots) { out.insert(c.key) }
        }
        return out
    }

    public static func rasterAlpha(filteringOn: Bool, anyTier23: Bool, base: Int) -> Int {
        filteringOn && anyTier23 ? base / 2 : base
    }

    public static func hiddenFromMap(tier: BtrxSearcherClassifier.Tier, showSearchers: Bool) -> Bool {
        tier == .t3Likely && !showSearchers
    }

    public static func sortTier(_ tier: BtrxSearcherClassifier.Tier) -> Int {
        switch tier {
        case .t1Priority: return 0
        case .t2Possible: return 1
        case .t3Likely: return 2
        }
    }

    public static func desaturate(_ rgb: Int, _ sat: Double) -> Int {
        let r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF
        let y = 0.299 * Double(r) + 0.587 * Double(g) + 0.114 * Double(b)
        func mix(_ c: Int) -> Int { min(255, max(0, Int(y + (Double(c) - y) * sat))) }
        return (mix(r) << 16) | (mix(g) << 8) | mix(b)
    }
}
