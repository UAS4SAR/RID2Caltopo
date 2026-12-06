import Foundation
import CBtrxBearing

/// Focus by class and/or maker (Nov 20 back-deck test: 40 devices around the takeoff spot).
/// `classMask`: bit (1 << class) per bearing class (1 phone, 2 watch, 3 hearing aid, 4 tag,
/// 5 audio, 6 computer, 0 unknown); `companyId`: Bluetooth SIG company id, -1 = any;
/// `hideOthers`: the others are not drawn at all instead of dimmed. Same as Android.
public struct BtrxBearingFocusFilter: Sendable, Equatable {
    public var classMask: Int
    public var companyId: Int
    public var hideOthers: Bool

    public init(classMask: Int = 0, companyId: Int = -1, hideOthers: Bool = false) {
        self.classMask = classMask; self.companyId = companyId; self.hideOthers = hideOthers
    }

    public static let none = BtrxBearingFocusFilter()

    public var active: Bool { classMask != 0 || companyId >= 0 }

    public func withClass(_ devClass: Int) -> BtrxBearingFocusFilter {
        var f = self; f.classMask ^= (1 << devClass); return f
    }

    public func withCompany(_ id: Int) -> BtrxBearingFocusFilter {
        var f = self; f.companyId = companyId == id ? -1 : id; return f
    }

    public func withHideOthers(_ on: Bool) -> BtrxBearingFocusFilter {
        var f = self; f.hideOthers = on; return f
    }

    public var logText: String {
        guard active else { return "none" }
        return String(format: "classes 0x%x, company %@%@", classMask,
                      companyId < 0 ? "any" : String(format: "0x%04x", companyId), hideOthers ? ", others hidden" : "")
    }
}

/// Map display thresholds (Developer Tools > BTRX > Bearing map layer, Nov 20): estimates wider
/// than ±`maxPlusMinusM` (2 sigma; 0 = no limit) are not drawn, nor labels of sources with fewer
/// than `minReports` reports in the fade window; `launchAutoMute` mutes sources strong at the
/// takeoff spot before takeoff. The focused source always shows. Same as Android.
public struct BtrxBearingDisplay: Sendable, Equatable, Codable {
    public static let defaultMaxPlusMinusM = 50
    public static let defaultMinReports = 5
    public static let minPlusMinusM = 10
    /// The engine's own limit (est_max_axis_2s_m 100) is ±100 m; above that the slider means "no limit".
    public static let maxPlusMinusLimitM = 100
    public static let maxMinReports = 30

    public var maxPlusMinusM: Int
    public var minReports: Int
    public var launchAutoMute: Bool

    public init(maxPlusMinusM: Int = BtrxBearingDisplay.defaultMaxPlusMinusM, minReports: Int = BtrxBearingDisplay.defaultMinReports, launchAutoMute: Bool = true) {
        self.maxPlusMinusM = maxPlusMinusM; self.minReports = minReports; self.launchAutoMute = launchAutoMute
    }

    public func clamped() -> BtrxBearingDisplay {
        BtrxBearingDisplay(maxPlusMinusM: maxPlusMinusM <= 0 ? 0 : min(max(maxPlusMinusM, Self.minPlusMinusM), Self.maxPlusMinusLimitM),
                           minReports: min(max(minReports, 1), Self.maxMinReports), launchAutoMute: launchAutoMute)
    }
}

/// How the map draws one source (Android and iPad overlays).
public enum BtrxBearingDrawMode: Sendable, Equatable { case full, dim, hidden, lastHeard }

/// One entry of the focus menu: a class or a maker present on the map, with its count.
public struct BtrxBearingFocusOption: Sendable, Equatable, Identifiable {
    public let isClass: Bool, value: Int, label: String, count: Int
    public var id: String { "\(isClass ? "c" : "m")\(value)" }
    public init(isClass: Bool, value: Int, label: String, count: Int) {
        self.isClass = isClass; self.value = value; self.label = label; self.count = count
    }
}

public enum BtrxBearingView {
    public static let focusMenu = "Focus…"
    public static let focusMenuTitle = "Focus on"
    public static let focusClasses = "Kinds"
    public static let focusMakers = "Makers"
    public static let focusHideOthers = "Hide the others"
    public static let focusNoneOnMap = "No sources on the map yet"
    public static let launchShow = "Show"
    public static let launchHide = "Hide"
    public static let settingMaxPm = "Hide estimates wider than"
    public static let settingMinReports = "Hide labels with fewer reports than"
    public static let settingLaunchMute = "Mute strong sources near the takeoff spot"
    /// Nov 23 launch zone; numbers from the engine's BTRX_BEARING_LAUNCH_* (same as Android's BtrxLaunchZone).
    public static let settingLaunchMuteHint =
        "Devices heard \(BTRX_BEARING_LAUNCH_RSSI_DBM) dBm or stronger within \(BTRX_BEARING_LAUNCH_RADIUS_M) m of the takeoff spot in the first "
        + "\(BTRX_BEARING_LAUNCH_WINDOW_S / 60) min, on the ground and through the initial climb (up to \(BTRX_BEARING_LAUNCH_ZONE_MAX_AGL_M) m AGL, "
        + "until the drone first leaves that area), are muted: usually the team at the launch site. Show them from the map chip."

    public static func maxPlusMinusText(_ m: Int) -> String { m <= 0 ? "no limit" : "±\(m) m" }

    /// The "Hide estimates wider than" slider runs 10...110 in steps of 10; 110 = no limit (0).
    public static func maxPmFromSlider(_ v: Float) -> Int {
        let m = Int((v / 10).rounded()) * 10
        return m > BtrxBearingDisplay.maxPlusMinusLimitM ? 0 : max(m, BtrxBearingDisplay.minPlusMinusM)
    }

    public static func sliderFromMaxPm(_ m: Int) -> Float { m <= 0 ? Float(BtrxBearingDisplay.maxPlusMinusLimitM + 10) : Float(m) }

    /// Hidden: muted, ignored, not heard for ``BtrxStaleness/hideS`` (Nov 23), or outside a "hide
    /// the others" focus; dimmed: outside any other focus. A watched (focused) source that is
    /// stale and not muted or ignored is ``BtrxBearingDrawMode/lastHeard`` instead of hidden.
    public static func drawMode(_ s: BtrxBearingSource, _ snap: BtrxBearingSnapshot, listen: BtrxListenMode = .scan) -> BtrxBearingDrawMode {
        if listen == .ignore { return .hidden }
        if BtrxStaleness.stale(s, nowUs: snap.tUs) {
            return keyFocused(s, focusKey: snap.focusKey) && !s.muted && !s.ignored ? .lastHeard : .hidden
        }
        return drawMode(s, focusKey: snap.focusKey, focusActive: snap.focusActive, hideOthers: snap.focusFilter.hideOthers, listen: listen)
    }

    /// One line for a ``BtrxBearingDrawMode/lastHeard`` marker. dBm is ``BtrxBearingSource/maxRssiDbm``,
    /// left off when there is none (-128).
    public static func lastHeardLabel(_ s: BtrxBearingSource, nowUs: Int64) -> String {
        let clock = BtrxQuietReason.clockSeconds(BtrxStaleness.ageS(nowUs: nowUs, thenUs: s.lastHeardUs))
        let dbm = s.maxRssiDbm.map { " · \($0) dBm" } ?? ""
        return "\(s.uiName) · last heard \(clock) ago\(dbm)"
    }

    /// Ring position: strongest point, else the estimate, else the label point.
    public static func lastHeardPoint(_ s: BtrxBearingSource) -> (Double, Double)? {
        if let lat = s.strongestLat, let lon = s.strongestLon { return (lat, lon) }
        if let e = s.estimate { return (e.lat, e.lon) }
        if let lat = s.labelLat, let lon = s.labelLon { return (lat, lon) }
        return nil
    }

    public static func drawMode(_ s: BtrxBearingSource, focusKey: UInt64, focusActive: Bool, hideOthers: Bool, listen: BtrxListenMode = .scan) -> BtrxBearingDrawMode {
        if listen == .ignore { return .hidden }
        if s.muted || s.ignored { return .hidden }
        if !focusActive || s.focusMatch || keyFocused(s, focusKey: focusKey) { return .full }
        return hideOthers ? .hidden : .dim
    }

    /// Key focus hits this source: its own key, or (via ``BtrxBearingSource/focusMatch``) a tentative
    /// continuation of the same logical device. Class/maker focus alone leaves `focusKey` 0.
    public static func keyFocused(_ s: BtrxBearingSource, focusKey: UInt64) -> Bool {
        focusKey != 0 && (s.key == focusKey || s.focusMatch)
    }

    /// The estimate (dot, ellipses, pin) is drawn: not wider than the limit, unless this is the focused source.
    public static func estimateShown(_ s: BtrxBearingSource, _ d: BtrxBearingDisplay, focusKey: UInt64) -> Bool {
        guard let e = s.estimate else { return false }
        if keyFocused(s, focusKey: focusKey) { return true }
        return d.maxPlusMinusM <= 0 || e.plusMinus2sM <= Float(d.maxPlusMinusM)
    }

    /// The label is drawn: enough reports, or pinned, or the focused logical device. Superseded: never.
    public static func labelShown(_ s: BtrxBearingSource, _ d: BtrxBearingDisplay, focusKey: UInt64) -> Bool {
        !s.superseded && (keyFocused(s, focusKey: focusKey) || s.pinned || s.logicalReportsInWindow >= d.minReports)
    }

    /// Label placement priority: focused, pinned, valid estimate, then more reports. Nov 23: a
    /// new source ranks with the focus matches (first billing), a fading one last.
    public static func labelPriority(_ s: BtrxBearingSource, _ snap: BtrxBearingSnapshot) -> Int {
        let base = labelPriority(s, focusKey: snap.focusKey, focusActive: snap.focusActive)
        if keyFocused(s, focusKey: snap.focusKey) { return base }
        let reports = min(max(s.reportsInWindow, 0), 99_999)
        switch BtrxStaleness.tier(s, nowUs: snap.tUs) {
        case BtrxStaleness.tierNew: return max(base, 3 * 100_000 + reports)
        case BtrxStaleness.tierFading, BtrxStaleness.tierStale: return reports
        default: return base
        }
    }

    /// Nearby Sources row: `last heard m:ss ago` for the watched source once it has been quiet 10 s.
    public static func panelHeard(_ s: BtrxBearingSource, nowUs: Int64, focusKey: UInt64) -> String {
        let age = BtrxStaleness.ageS(nowUs: nowUs, thenUs: s.lastHeardUs)
        if keyFocused(s, focusKey: focusKey) && age >= BtrxQuietReason.quietS {
            return "last heard \(BtrxQuietReason.clockSeconds(age)) ago"
        }
        return BtrxBearingText.lastHeard(nowUs: nowUs, lastUs: s.lastHeardUs)
    }

    /// Map label with the "new" tag for a source first heard within ``BtrxStaleness/newS``.
    public static func mapLabel(_ s: BtrxBearingSource, nowUs: Int64) -> String {
        (BtrxStaleness.isNew(s, nowUs: nowUs) ? "\(BtrxStaleness.newTag) · " : "") + BtrxBearingText.label(s)
    }

    public static func labelPriority(_ s: BtrxBearingSource, focusKey: UInt64, focusActive: Bool) -> Int {
        let tier: Int
        if keyFocused(s, focusKey: focusKey) { tier = 4 }
        else if focusActive && s.focusMatch { tier = 3 }
        else if s.pinned { tier = 2 }
        else if s.estimate != nil { tier = 1 }
        else { tier = 0 }
        return tier * 100_000 + min(max(s.reportsInWindow, 0), 99_999)
    }

    /// Live (non-superseded) source for a key focus, preferring the tentative successor.
    public static func focusedSource(_ sources: [BtrxBearingSource], focusKey: UInt64) -> BtrxBearingSource? {
        guard focusKey != 0, let byKey = sources.first(where: { $0.key == focusKey }) else { return nil }
        let lid = byKey.logicalId
        if lid == 0 || !byKey.superseded { return byKey }
        return sources.first(where: { !$0.superseded && $0.logicalId == lid }) ?? byKey
    }

    /// Classes and makers among the sources not ignored, most first (ties by name): the focus menu.
    public static func focusOptions(_ sources: [BtrxBearingSource]) -> [BtrxBearingFocusOption] {
        let live = sources.filter { !$0.ignored }
        let order: (BtrxBearingFocusOption, BtrxBearingFocusOption) -> Bool = { a, b in
            a.count != b.count ? a.count > b.count : a.label < b.label
        }
        let classes = Dictionary(grouping: live, by: \.devClass)
            .map { BtrxBearingFocusOption(isClass: true, value: $0.key, label: BtrxBearingText.className($0.key), count: $0.value.count) }
            .sorted(by: order)
        let makers = Dictionary(grouping: live.filter { $0.companyId != 0 }, by: \.companyId)
            .map { BtrxBearingFocusOption(isClass: false, value: $0.key, label: BtrxMakers.maker($0.key) ?? "?", count: $0.value.count) }
            .sorted(by: order)
        return classes + makers
    }

    /// "watch, Garmin · others hidden" for the focus chip; nil with no filter.
    public static func filterText(_ f: BtrxBearingFocusFilter) -> String? {
        guard f.active else { return nil }
        var parts = (0...6).filter { f.classMask & (1 << $0) != 0 }.map { BtrxBearingText.className($0) }
        if f.companyId >= 0, let m = BtrxMakers.maker(f.companyId) { parts.append(m) }
        return parts.joined(separator: ", ") + (f.hideOthers ? " · others hidden" : "")
    }

    /// Launch chip: "3 muted at takeoff" (sources flagged at the launch point and still muted).
    public static func launchChipText(mutedCount: Int, flaggedCount: Int) -> String? {
        if mutedCount > 0 { return "\(mutedCount) muted at takeoff" }
        if flaggedCount > 0 { return "\(flaggedCount) at takeoff shown" }
        return nil
    }

    public static func minReportsText(_ n: Int) -> String { BtrxBearingText.reports(n) }
}

/// Greedy label placement on screen (Nov 20: labels piled on each other and on the drone
/// telemetry label near takeoff). Highest priority first; each label tries 8 spots around its
/// anchor and takes the first that overlaps no placed label and no obstacle (by `margin`);
/// none free: hidden. Pure geometry in points; Android has the same (BtrxLabelLayout in
/// BtrxBearingView.kt) and both run test-fixtures/btrx/label-layout.tsv.
public enum BtrxLabelLayout {
    public struct Box: Sendable, Equatable {
        public let left: Float, top: Float, right: Float, bottom: Float
        public init(left: Float, top: Float, right: Float, bottom: Float) {
            self.left = left; self.top = top; self.right = right; self.bottom = bottom
        }
        public func overlaps(_ o: Box, margin: Float) -> Bool {
            left < o.right + margin && o.left < right + margin && top < o.bottom + margin && o.top < bottom + margin
        }
    }

    public struct Item: Sendable, Equatable {
        public let id: Int64, anchorX: Float, anchorY: Float, width: Float, height: Float, priority: Int
        public init(id: Int64, anchorX: Float, anchorY: Float, width: Float, height: Float, priority: Int) {
            self.id = id; self.anchorX = anchorX; self.anchorY = anchorY; self.width = width; self.height = height; self.priority = priority
        }
    }

    public struct Placed: Sendable, Equatable {
        public let id: Int64, spot: Int, box: Box
    }

    public static let spots = 8

    /// Spot `k` of `it`: 0 right-above (the old fixed place), 1 right-below, 2 left-above, 3 left-below, 4 above, 5 below, 6 right, 7 left.
    public static func spot(_ it: Item, _ k: Int, gap: Float) -> Box {
        let w = it.width, h = it.height, x = it.anchorX, y = it.anchorY
        let l: Float, t: Float
        switch k {
        case 0: (l, t) = (x + gap, y - gap - h)
        case 1: (l, t) = (x + gap, y + gap)
        case 2: (l, t) = (x - gap - w, y - gap - h)
        case 3: (l, t) = (x - gap - w, y + gap)
        case 4: (l, t) = (x - w / 2, y - 2 * gap - h)
        case 5: (l, t) = (x - w / 2, y + 2 * gap)
        case 6: (l, t) = (x + gap, y - h / 2)
        default: (l, t) = (x - gap - w, y - h / 2)
        }
        return Box(left: l, top: t, right: l + w, bottom: t + h)
    }

    /// Placed labels by id; ids missing from the result are hidden.
    public static func place(_ items: [Item], obstacles: [Box], gap: Float, margin: Float) -> [Int64: Placed] {
        let order = items.sorted { a, b in a.priority != b.priority ? a.priority > b.priority : a.id < b.id }
        var taken: [Box] = []
        var out: [Int64: Placed] = [:]
        for it in order {
            for k in 0..<spots {
                let b = spot(it, k, gap: gap)
                if obstacles.contains(where: { b.overlaps($0, margin: margin) }) || taken.contains(where: { b.overlaps($0, margin: margin) }) { continue }
                taken.append(b)
                out[it.id] = Placed(id: it.id, spot: k, box: b)
                break
            }
        }
        return out
    }
}

/// Source staleness (Ken, Nov 23 Timberland flight: an iPhone and two "unknown" sources heard
/// a few times early stayed on the map all flight). Presentation only: a source not heard for
/// ``fadeStartS`` fades, and by ``hideS`` it is off the map and out of the panel. The focused
/// source stays (a last-heard ring) and the engine keeps its focus (btrx_bearing.h stale_*;
/// the evidence, the snapshot's source list, replay and logs keep every source). New sources
/// (first heard within ``newS``) get a "new" tag and first place.
/// Same as Android; both run test-fixtures/btrx/staleness.tsv.
public enum BtrxStaleness {
    public static let fadeStartS = Float(BTRX_BEARING_STALE_FADE_START_S)
    public static let hideS = Float(BTRX_BEARING_STALE_HIDE_S)
    public static let newS: Float = 10
    /// The open Nearby Sources panel re-sorts at most this often (rows update in place between).
    public static let panelResortS: Float = 12
    /// Panel score: RSSI less this much per second since last heard.
    public static let agePenaltyDbPerS: Float = 0.5
    public static let newTag = "new"
    public static let tierNew = 0, tierFresh = 1, tierFading = 2, tierStale = 3

    public static func ageS(nowUs: Int64, thenUs: Int64) -> Float { Float(max(nowUs - thenUs, 0)) / 1e6 }

    /// 1 up to ``fadeStartS``, then linear to 0 at ``hideS`` (the engine's btrx_bearing_presence).
    public static func presence(ageS: Float) -> Float { btrx_bearing_presence(fadeStartS, hideS, ageS) }

    public static func presence(_ s: BtrxBearingSource, nowUs: Int64) -> Float { presence(ageS: ageS(nowUs: nowUs, thenUs: s.lastHeardUs)) }

    public static func tier(firstAgeS: Float, lastAgeS: Float) -> Int {
        if lastAgeS >= hideS { return tierStale }
        if lastAgeS > fadeStartS { return tierFading }
        return firstAgeS <= newS ? tierNew : tierFresh
    }

    public static func tier(_ s: BtrxBearingSource, nowUs: Int64) -> Int {
        tier(firstAgeS: ageS(nowUs: nowUs, thenUs: s.firstHeardUs), lastAgeS: ageS(nowUs: nowUs, thenUs: s.lastHeardUs))
    }

    public static func isNew(_ s: BtrxBearingSource, nowUs: Int64) -> Bool { tier(s, nowUs: nowUs) == tierNew }

    public static func stale(_ s: BtrxBearingSource, nowUs: Int64) -> Bool { tier(s, nowUs: nowUs) == tierStale }

    /// Signal strength and freshness: the latest RSSI (else the peak; none = -127) less 0.5 dB per second unheard.
    public static func score(_ s: BtrxBearingSource, nowUs: Int64) -> Float {
        Float(s.lastRssiDbm ?? s.maxRssiDbm ?? -127) - agePenaltyDbPerS * min(ageS(nowUs: nowUs, thenUs: s.lastHeardUs), hideS)
    }

    /// New, fresh, fading, stale; within each the higher score; then the key.
    public static func rank(_ sources: [BtrxBearingSource], nowUs: Int64) -> [BtrxBearingSource] {
        let ranked: [(source: BtrxBearingSource, tier: Int, score: Float)] =
            sources.map { (source: $0, tier: tier($0, nowUs: nowUs), score: score($0, nowUs: nowUs)) }
        return ranked.sorted { (a, b) -> Bool in
            if a.tier != b.tier { return a.tier < b.tier }
            if a.score != b.score { return a.score > b.score }
            return a.source.key < b.source.key
        }.map { $0.source }
    }
}

/// Row order of the open Nearby Sources panel (Ken, Nov 23): ranked by ``BtrxStaleness/rank(_:nowUs:)``,
/// but re-sorted at most every ``BtrxStaleness/panelResortS`` and never while a finger is on the
/// list, so a row does not move under a tap. Between re-sorts rows keep their places (values
/// update in place), newcomers join at the end, evicted sources leave. Stale sources are left
/// out at a re-sort unless `showOlder`; changing `showOlder` re-sorts at once. Same as Android.
public final class BtrxPanelOrder {
    private var keys: [UInt64] = []
    private var sortedAtUs: Int64?
    private var older = false

    public init() {}

    public func arrange(_ sources: [BtrxBearingSource], nowUs: Int64, holding: Bool, showOlder: Bool, focusKey: UInt64 = 0) -> [BtrxBearingSource] {
        let byKey = Dictionary(sources.map { ($0.key, $0) }, uniquingKeysWith: { a, _ in a })
        let shown = { (s: BtrxBearingSource) in showOlder || !BtrxStaleness.stale(s, nowUs: nowUs) || BtrxBearingView.keyFocused(s, focusKey: focusKey) }
        let due = sortedAtUs.map { showOlder != older || nowUs < $0 || nowUs - $0 >= Int64(BtrxStaleness.panelResortS * 1e6) } ?? true
        if due && (!holding || sortedAtUs == nil) {
            keys = BtrxStaleness.rank(sources.filter(shown), nowUs: nowUs).map(\.key)
            sortedAtUs = nowUs
            older = showOlder
        } else {
            let kept = keys.filter { byKey[$0] != nil }
            let keptSet = Set(kept)
            keys = kept + BtrxStaleness.rank(sources.filter { !keptSet.contains($0.key) && shown($0) }, nowUs: nowUs).map(\.key)
        }
        return keys.compactMap { byKey[$0] }
    }

    /// Sources left out as stale (the "Show N older" button). The watched source stays listed.
    public func olderCount(_ sources: [BtrxBearingSource], nowUs: Int64, focusKey: UInt64 = 0) -> Int {
        sources.filter { BtrxStaleness.stale($0, nowUs: nowUs) && !BtrxBearingView.keyFocused($0, focusKey: focusKey) }.count
    }
}

/// Ken, Nov 23: "Show bearing layer on map" was off by default; it goes on whenever BTRX is
/// enabled (a Desk Pod link on at launch, or turned on), unless it already is. Turning BTRX off
/// leaves it as it is. The setting being on does not draw the layer or its status notice until
/// the Desk Pod link is READY (Ken, Nov 25). Same as Android.
public enum BtrxBearingAutoOn {
    public static func shouldTurnOn(btrxEnabled: Bool, bearingOn: Bool) -> Bool { btrxEnabled && !bearingOn }
}
