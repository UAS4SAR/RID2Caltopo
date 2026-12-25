import Foundation

/// Build 477 display helpers. Category comes from `BtrxCategory` (appearance, then
/// hearing-aid UUIDs). Nothing here is guessed, and nothing is stored.
public enum BtrxRc477 {
    /// HEALTH `b_link_age_s` 0xFFFF: no cable frame in the last 3 s. Numeric ages stay numbers.
    public static let linkAgeNone = "no cable frame in 3 s"

    public enum Icon: String, Sendable {
        case phone, tablet, watch, hearing, earphones, unknown
    }

    /// phone 0, tablet 1, watch 2, hearing aid 3, earphones/headset 4, other 5, unknown 6.
    public static func categoryRank(_ category: String) -> Int {
        switch category {
        case BtrxCategory.phone: return 0
        case BtrxCategory.tablet: return 1
        case BtrxCategory.watch: return 2
        case BtrxCategory.hearing: return 3
        case BtrxCategory.ear: return 4
        case BtrxCategory.other: return 5
        default: return 6
        }
    }

    /// "other" and "unknown" share the question glyph. A category that is not known is never named.
    public static func iconKey(_ category: String) -> Icon {
        switch category {
        case BtrxCategory.phone: return .phone
        case BtrxCategory.tablet: return .tablet
        case BtrxCategory.watch: return .watch
        case BtrxCategory.hearing: return .hearing
        case BtrxCategory.ear: return .earphones
        default: return .unknown
        }
    }

    /// SF Symbol for a list row. Same glyph as [iconKey].
    public static func symbol(_ icon: Icon) -> String {
        switch icon {
        case .phone: return "iphone"
        case .tablet: return "ipad"
        case .watch: return "applewatch"
        case .hearing: return "ear"
        case .earphones: return "headphones"
        case .unknown: return "questionmark"
        }
    }

    /// Rank 0–4 (phone through earphones). Other and unknown stay plain.
    public static func highlighted(_ category: String) -> Bool { (0...4).contains(categoryRank(category)) }

    /// Added inside a label-priority tier: higher categories sort first, and it stays under one tier.
    public static func categorySlot(_ category: String) -> Int { (6 - categoryRank(category)) * 100_000 }

    /// Priority categories: light amber. Other and unknown stay white. Alpha matches the old label box.
    public static let labelBg: UInt32 = 0xD9FFFFFF
    public static let labelBgPriority: UInt32 = 0xD9FFF3C4
    public static func labelBackground(_ category: String) -> UInt32 { highlighted(category) ? labelBgPriority : labelBg }

    public static func linkAgeText(_ ageS: Int) -> String { ageS == 0xFFFF ? linkAgeNone : String(ageS) }

    public static func categoryOf(_ source: BtrxBearingSource, info: BtrxDeviceInfo?) -> String {
        BtrxCategory.of(appearance: info?.appearance, uuids: BtrxCategory.uuids(info), devClass: source.devClass)
    }

    /// 50 ft. A leader is drawn only when `plusMinus2sM` is finite and at most this. 50 × 0.3048 = 15.24.
    public static let leaderMaxM = 15.24
    /// No leader when the label box is this close to the estimate dot, in points.
    public static let leaderOnDotPt: Float = 6
    /// An ellipse with no drawn estimate gets a leader only past this displacement, in points.
    public static let ellipseLeaderMinPt: Float = 12

    /// True at 15.24 m. False above it, and false for NaN and infinities.
    public static func leaderShown(_ plusMinus2sM: Float) -> Bool {
        plusMinus2sM.isFinite && Double(plusMinus2sM) <= leaderMaxM
    }

    /// Drawn estimate within 50 ft, and the label is not sitting on the centroid.
    public static func estimateLeader(plusMinus2sM: Float, distancePt: Float) -> Bool {
        leaderShown(plusMinus2sM) && distancePt.isFinite && distancePt >= leaderOnDotPt
    }

    /// Search ellipse and no drawn estimate: leader only after the label is pushed out.
    public static func ellipseLeader(_ distancePt: Float) -> Bool {
        distancePt.isFinite && distancePt > ellipseLeaderMinPt
    }

    /// One map line: `name · -61 dBm ▲`. The dBm part is omitted when RSSI is unknown.
    /// ▲ stronger, ▼ weaker, and no arrow for steady or unknown. No report count.
    public static func mapLabelText(name: String, rssiDbm: Int?, trend: BtrxTrend) -> String {
        let dbm = rssiDbm.map { " · \($0) dBm" } ?? ""
        let arrow: String
        switch trend {
        case .stronger: arrow = " ▲"
        case .weaker: arrow = " ▼"
        case .steady, .unknown: arrow = ""
        }
        return name + dbm + arrow
    }

    /// Compact map name. Advertised LocalName, else maker and category, else `hashName`.
    /// No `/0x42` and no instance `-n`. A ` #n` uniqueness suffix from the stamped label is kept.
    public static func labelName(_ source: BtrxBearingSource, info: BtrxDeviceInfo?) -> String {
        let base = advertised(source, info: info) ?? makerCategory(source, info: info) ?? hashName(source)
        return base + uniqueness(source, info: info, base: base)
    }

    /// List row and dialog title. Same choice as `labelName`, and the model suffix stays on the
    /// maker/category form. A LocalName and the `@/#` form are unchanged.
    public static func shownLabel(_ source: BtrxBearingSource, info: BtrxDeviceInfo?) -> String {
        if let ad = advertised(source, info: info) { return ad + uniqueness(source, info: info, base: ad) }
        if let head = makerCategory(source, info: info) {
            let detail = head + "/" + BtrxCategory.modelSuffix(source)
            return detail + uniqueness(source, info: info, base: detail)
        }
        let hash = hashName(source)
        return hash + uniqueness(source, info: info, base: hash)
    }

    /// `@shortId/#SRCID-n~` from `BtrxIdentText.formatName` with no maker. Used only when there
    /// is no LocalName, no named maker, and no known category.
    public static func hashName(_ source: BtrxBearingSource) -> String {
        BtrxIdentText.formatName(make: 0, modelKind: BtrxIdentText.modelNone, model: 0,
                                 instance: source.instance, tentative: source.linkState == BtrxIdentText.linkTentative,
                                 srcId: source.srcId, shortId: source.shortID.isEmpty ? nil : source.shortID)
    }

    /// CalTopo title. `label` is the dialog name (`shownLabel`): maker, category and model when known.
    public static func clueTitle(_ label: String) -> String { "BTRX: " + label.trimmingCharacters(in: .whitespacesAndNewlines) }

    public static let notAGpsFix = "Estimated from BTRX bearings; not a GPS fix of the device"
    public static let ringMinM = 5.0
    public static let ringMaxM = 2000.0

    /// Fields the clue text may include. Nil or unknown values are left out of `clueDescription`.
    /// No coordinates: the store writes the location into the clue's lat/lng.
    public struct ClueText: Equatable, Sendable {
        public var maker: String?
        public var category: String?
        public var advertisedName: String?
        public var serviceUuids: [Int]
        public var appearance: Int?
        public var addressChanges: Int?
        public var lastRssiDbm: Int?
        public var maxRssiDbm: Int?
        public var reports: Int?
        public var plusMinus2sM: Float?
        public var timeText: String

        public init(maker: String? = nil, category: String? = nil, advertisedName: String? = nil,
                    serviceUuids: [Int] = [], appearance: Int? = nil, addressChanges: Int? = nil,
                    lastRssiDbm: Int? = nil, maxRssiDbm: Int? = nil, reports: Int? = nil,
                    plusMinus2sM: Float? = nil, timeText: String = "") {
            self.maker = maker
            self.category = category
            self.advertisedName = advertisedName
            self.serviceUuids = serviceUuids
            self.appearance = appearance
            self.addressChanges = addressChanges
            self.lastRssiDbm = lastRssiDbm
            self.maxRssiDbm = maxRssiDbm
            self.reports = reports
            self.plusMinus2sM = plusMinus2sM
            self.timeText = timeText
        }
    }

    /// Known fields from the source. An unknown category, a non-finite accuracy and a zero carry count are omitted.
    public static func clueText(_ source: BtrxBearingSource, info: BtrxDeviceInfo?, addressChanges: Int,
                                plusMinus2sM: Float, timeText: String) -> ClueText {
        let company = source.companyId != 0 ? source.companyId : source.make
        let reports = max(source.reportsUsed, source.reportsIn)
        let pm: Float? = plusMinus2sM.isFinite && plusMinus2sM >= 0 ? plusMinus2sM : nil
        return ClueText(
            maker: BtrxMakers.named(company),
            category: knownCategory(categoryOf(source, info: info)),
            advertisedName: knownName(info?.name),
            serviceUuids: BtrxCategory.uuids(info).sorted(),
            appearance: info?.appearance,
            addressChanges: addressChanges > 0 ? addressChanges : nil,
            lastRssiDbm: source.lastRssiDbm,
            maxRssiDbm: source.maxRssiDbm,
            reports: reports > 0 ? reports : nil,
            plusMinus2sM: pm,
            timeText: timeText
        )
    }

    /// Prefill body. Skips anything that is not known. Service names come from `BtrxSigTables`,
    /// otherwise `0x` hex. The accuracy ring uses `ringRadiusM`.
    public static func clueDescription(_ text: ClueText, units: DisplayUnits = .current) -> String {
        var lines: [String] = []
        if let maker = knownName(text.maker) { lines.append("Maker: \(maker)") }
        if let category = knownCategory(text.category) { lines.append("Category: \(category)") }
        if let name = knownName(text.advertisedName) { lines.append("Advertised name: \(name)") }
        if let services = serviceLine(text.serviceUuids) { lines.append(services) }
        if let appearance = text.appearance { lines.append(BtrxDeviceInfoText.appearance(appearance)) }
        if let n = text.addressChanges, n > 0 {
            lines.append("same device continued across \(n) address changes")
        }
        if let rssi = rssiLine(text.lastRssiDbm, text.maxRssiDbm, text.reports) { lines.append(rssi) }
        if let raw = text.plusMinus2sM, raw.isFinite, raw >= 0 {
            lines.append("estimated, accuracy about ±\(units.length(Double(raw))) (2 sigma)")
            let ring = ringRadiusM(raw)
            if ring.isFinite { lines.append("accuracy ring ±\(units.length(ring))") }
        }
        lines.append(notAGpsFix)
        let time = text.timeText.trimmingCharacters(in: .whitespacesAndNewlines)
        if !time.isEmpty { lines.append("Time: \(time)") }
        return lines.joined(separator: "\n")
    }

    /// Adds the pilot, drone designator and track label of the aircraft the clue is bound to,
    /// ahead of the device fields. A blank or missing value is left out, so no empty label line
    /// is written. Lines already present are not repeated.
    public static func withAircraftIdentity(_ description: String, pilot: String?, designator: String?, trackLabel: String?) -> String {
        var head: [String] = []
        if let pilot = pilot?.trimmingCharacters(in: .whitespacesAndNewlines), !pilot.isEmpty { head.append("found by: \(pilot)") }
        if let designator = designator?.trimmingCharacters(in: .whitespacesAndNewlines), !designator.isEmpty { head.append("Designator: \(designator)") }
        if let trackLabel = trackLabel?.trimmingCharacters(in: .whitespacesAndNewlines), !trackLabel.isEmpty { head.append("Track label: \(trackLabel)") }
        let existing = Set(description.split(separator: "\n", omittingEmptySubsequences: false).map { $0.trimmingCharacters(in: .whitespaces) })
        let fresh = head.filter { !existing.contains($0) }
        if fresh.isEmpty { return description }
        let body = description.trimmingCharacters(in: .whitespacesAndNewlines)
        return body.isEmpty ? fresh.joined(separator: "\n") : fresh.joined(separator: "\n") + "\n" + body
    }

    /// Drawn ring radius in metres. Below 5 becomes 5, above 2000 becomes 2000. NaN, infinite and negative stay NaN.
    public static func ringRadiusM(_ plusMinus2sM: Float) -> Double {
        let m = Double(plusMinus2sM)
        guard m.isFinite, m >= 0 else { return .nan }
        return min(ringMaxM, max(ringMinM, m))
    }

    /// How many address carries land on each current key, following the chain.
    /// `links` are old key to new key from the 476 book. Empty when nothing was carried.
    public static func addressChangeCounts(_ links: [(UInt64, UInt64)]) -> [UInt64: Int] {
        if links.isEmpty { return [:] }
        var alias: [UInt64: UInt64] = [:]
        for (old, new) in links { alias[old] = new }
        func land(_ start: UInt64) -> UInt64 {
            var cur = start
            var seen = Set<UInt64>()
            for _ in 0..<8 {
                if !seen.insert(cur).inserted { return cur }
                guard let next = alias[cur] else { return cur }
                cur = next
            }
            return cur
        }
        var counts: [UInt64: Int] = [:]
        for (_, newKey) in links {
            let key = land(newKey)
            counts[key, default: 0] += 1
        }
        return counts
    }

    private static func serviceLine(_ uuids: [Int]) -> String? {
        let ids = Array(Set(uuids.filter { $0 != 0 })).sorted()
        if ids.isEmpty { return nil }
        let parts = ids.map { id -> String in
            BtrxSigTables.service(id) ?? String(format: "0x%04X", id & 0xFFFF)
        }
        return "Services: " + parts.joined(separator: ", ")
    }

    private static func rssiLine(_ last: Int?, _ maxRssi: Int?, _ reports: Int?) -> String? {
        var bits: [String] = []
        if let last { bits.append("last \(last) dBm") }
        if let maxRssi { bits.append("max \(maxRssi) dBm") }
        if let reports, reports > 0 { bits.append("\(reports) reports") }
        if bits.isEmpty { return nil }
        return "RSSI " + bits.joined(separator: ", ")
    }

    private static func knownCategory(_ category: String?) -> String? {
        let c = category?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if c.isEmpty || c.caseInsensitiveCompare(BtrxCategory.unknown) == .orderedSame { return nil }
        return c
    }

    private static func knownName(_ raw: String?) -> String? {
        guard let raw else { return nil }
        let cleaned = BtrxSourceLabel.sanitize(raw).trimmingCharacters(in: .whitespacesAndNewlines)
        return cleaned.isEmpty ? nil : cleaned
    }

    private static func advertised(_ source: BtrxBearingSource, info: BtrxDeviceInfo?) -> String? {
        if let name = info?.name {
            let named = BtrxSourceLabel.sanitize(name)
            if !named.isEmpty { return named }
        }
        let suffix = numberedSuffix(source.uiName)
        let base = stripNumber(source.uiName, suffix)
        if base.isEmpty || generated(source, info: info).contains(base) { return nil }
        return base
    }

    private static func uniqueness(_ source: BtrxBearingSource, info: BtrxDeviceInfo?, base: String) -> String {
        let unique = numberedSuffix(source.uiName)
        if unique.isEmpty { return "" }
        let stamped = stripNumber(source.uiName, unique)
        if stamped == base || stamped == BtrxSourceLabel.sanitize(base) { return unique }
        if generated(source, info: info).contains(stamped) { return unique }
        return ""
    }

    private static func stripNumber(_ ui: String, _ suffix: String) -> String {
        suffix.isEmpty ? ui : String(ui.dropLast(suffix.count))
    }

    private static func generated(_ source: BtrxBearingSource, info: BtrxDeviceInfo?) -> [String] {
        let full = BtrxCategory.logLabel(source, info: info)
        let short = BtrxCategory.label(source, info: info)
        let display = source.displayName
        var names = [full, short, display, BtrxSourceLabel.sanitize(full), BtrxSourceLabel.sanitize(short), BtrxSourceLabel.sanitize(display)]
        let company = source.companyId != 0 ? source.companyId : source.make
        let suffix = BtrxCategory.modelSuffix(source)
        if let maker = BtrxMakers.named(company) { names.append("\(maker)/\(suffix)") }
        if let head = makerCategory(source, info: info) { names.append("\(head)/\(suffix)") }
        return names
    }

    /// Maker plus category, maker alone, or category alone. Nil when both are unknown.
    private static func makerCategory(_ source: BtrxBearingSource, info: BtrxDeviceInfo?) -> String? {
        let cat = categoryOf(source, info: info)
        let company = source.companyId != 0 ? source.companyId : source.make
        let maker = BtrxMakers.named(company)
        if cat != BtrxCategory.unknown, let maker { return "\(maker) \(cat)" }
        if cat != BtrxCategory.unknown { return cat }
        return maker
    }

    private static func numberedSuffix(_ ui: String) -> String {
        guard let range = ui.range(of: " #", options: .backwards) else { return "" }
        let n = ui[range.upperBound...]
        if n.isEmpty || n.contains(where: { !$0.isNumber }) { return "" }
        return String(ui[range.lowerBound...])
    }
}
