import Foundation

/// Pinpoint (build 467). Pure: one selected source's port/starboard RSSI and the pod yaw
/// from SRC_REPORT, plus the picker order and the bulk-mute line. No radio and no UI.
/// Initial thresholds, to tune from field data. Unknown values are "—" on screen and "-" in the log.
/// Same constants, log lines, and decisions as Android's BtrxPinpoint.
public enum BtrxPinpoint {
    /// Mean window for each patch. Initial value.
    public static let SMOOTH_S = 3.0
    /// Δ at or beyond this points left or right. Inside it, the arrow is ahead. Initial value, tune from field data.
    public static let AHEAD_DEADBAND_DB = 1.5
    /// Nominal yaw window. Samples are kept for `TURN_KEEP_S`; the rate uses that kept span.
    public static let TURN_WINDOW_S = 1.0
    /// How long a yaw sample stays. SRC_REPORT is about 1 Hz, so a 1 s prune left a single
    /// sample and the turn was always unknown. Initial value.
    public static let TURN_KEEP_S = 3.0
    /// Shortest span that yields a turn. A shorter pair is unknown.
    public static let TURN_MIN_DT_S = 0.5
    /// |rate| below this is steady. Yaw increasing is a right turn. Initial value.
    public static let TURN_DEADBAND_DPS = 3.0
    /// No SRC_REPORT record for the source in this long: not heard.
    public static let STALE_S = 5.0
    /// 0 bars.
    public static let BARS_LO_DBM = -100.0
    /// 10 bars.
    public static let BARS_HI_DBM = -40.0
    public static let BAR_COUNT = 10
    public static let CAPTION = "Initial values: ahead ±1.5 dB, 3 s smoothing"
    public static let NOT_HEARD = "not heard"
    private static let LOG_MS: Int64 = 1_000
    private static let DASH = "—"
    private static let usLocale = Locale(identifier: "en_US_POSIX")

    public enum Arrow: Equatable, Sendable { case left, ahead, right, unknown }
    public enum Turn: Equatable, Sendable { case left, right, steady, unknown }

    /// One SRC_REPORT, pod clock `tMs`. A nil RSSI is a side that was not heard.
    public struct Report: Equatable, Sendable {
        public var tMs: Int64
        public var yawX10: Int?
        public var yawOk: Bool
        public var yawEpoch: Int
        public var records: [Record]
        public struct Record: Equatable, Sendable {
            public var srcId: Int
            public var rssiPort: Int?
            public var rssiStbd: Int?
            public init(srcId: Int, rssiPort: Int?, rssiStbd: Int?) {
                self.srcId = srcId; self.rssiPort = rssiPort; self.rssiStbd = rssiStbd
            }
        }
        public init(tMs: Int64, yawX10: Int?, yawOk: Bool, yawEpoch: Int, records: [Record]) {
            self.tMs = tMs; self.yawX10 = yawX10; self.yawOk = yawOk; self.yawEpoch = yawEpoch; self.records = records
        }
        public init(_ report: BtrxRc37Wire.SrcReport) {
            self.init(tMs: report.tMs, yawX10: report.yawX10, yawOk: report.yawOk, yawEpoch: report.yawEpoch,
                      records: report.records.map { Record(srcId: $0.srcId, rssiPort: $0.rssiPort, rssiStbd: $0.rssiStbd) })
        }
    }

    public struct Feed: Equatable, Sendable {
        public var view: View?
        public var logs: [String]
        public init(view: View?, logs: [String]) { self.view = view; self.logs = logs }
    }

    /// What the panel shows. `portDbm` and `stbdDbm` are the latest raw readings still inside
    /// the smooth window. `deltaDb` is the smoothed difference. Nil and `barsKnown` false show "—".
    public struct View: Equatable, Sendable {
        public var srcId: Int
        public var heard: Bool
        public var label: String
        public var arrow: Arrow
        public var turn: Turn
        public var bars: Int
        public var barsKnown: Bool
        public var portDbm: Int?
        public var stbdDbm: Int?
        public var smoothedPort: Double?
        public var smoothedStbd: Double?
        public var deltaDb: Double?
        public var portText: String
        public var stbdText: String
        public var deltaText: String
        public var arrowText: String
        public var turnTag: String
        public var barsText: String
        public var caption: String
        public var logLine: String
        /// "Port <n> dBm  Stbd <n> dBm  Δ <n> dB", with "—" where a value is unknown.
        public var readingLine: String { "Port \(portText) dBm  Stbd \(stbdText) dBm  Δ \(deltaText) dB" }
        public init(srcId: Int, heard: Bool, label: String, arrow: Arrow, turn: Turn, bars: Int, barsKnown: Bool,
                    portDbm: Int?, stbdDbm: Int?, smoothedPort: Double?, smoothedStbd: Double?, deltaDb: Double?,
                    portText: String, stbdText: String, deltaText: String, arrowText: String, turnTag: String,
                    barsText: String, caption: String, logLine: String) {
            self.srcId = srcId; self.heard = heard; self.label = label; self.arrow = arrow; self.turn = turn
            self.bars = bars; self.barsKnown = barsKnown; self.portDbm = portDbm; self.stbdDbm = stbdDbm
            self.smoothedPort = smoothedPort; self.smoothedStbd = smoothedStbd; self.deltaDb = deltaDb
            self.portText = portText; self.stbdText = stbdText; self.deltaText = deltaText
            self.arrowText = arrowText; self.turnTag = turnTag; self.barsText = barsText
            self.caption = caption; self.logLine = logLine
        }
    }

    /// One snapshot source, plus the stored per-side RSSI. Muted and focused rows stay in the list.
    public struct RankSource: Equatable, Sendable {
        public var key: UInt64
        public var srcId: Int
        public var uiName: String
        public var shortId: String
        public var className: String
        public var maker: String?
        public var deviceInfoLine: String?
        public var lastRssiDbm: Int?
        public var maxRssiDbm: Int?
        public var rssiPortDbm: Int?
        public var rssiStbdDbm: Int?
        public var lastHeardUs: Int64
        public var reportsInWindow: Int
        public var muted: Bool
        public var focused: Bool
        public var own: Bool
        public var fresh: Bool
        /// Launch-point tag from the bearing snapshot. Informational.
        public var launch: Bool
        /// False when this src is only in the signal, name, or pod-mute stores.
        public var inBearing: Bool
        /// Seconds since the store last heard this src, when that clock is not `lastHeardUs`.
        /// Nil uses `lastHeardUs`. Negative means the time was never measured ("—").
        public var heardAgoS: Int64?
        public init(key: UInt64, srcId: Int, uiName: String, shortId: String, className: String, maker: String?,
                    deviceInfoLine: String?, lastRssiDbm: Int?, maxRssiDbm: Int?, rssiPortDbm: Int?, rssiStbdDbm: Int?,
                    lastHeardUs: Int64, reportsInWindow: Int, muted: Bool, focused: Bool, own: Bool, fresh: Bool,
                    launch: Bool = false, inBearing: Bool = true, heardAgoS: Int64? = nil) {
            self.key = key; self.srcId = srcId; self.uiName = uiName; self.shortId = shortId; self.className = className
            self.maker = maker; self.deviceInfoLine = deviceInfoLine; self.lastRssiDbm = lastRssiDbm
            self.maxRssiDbm = maxRssiDbm; self.rssiPortDbm = rssiPortDbm; self.rssiStbdDbm = rssiStbdDbm
            self.lastHeardUs = lastHeardUs; self.reportsInWindow = reportsInWindow
            self.muted = muted; self.focused = focused; self.own = own; self.fresh = fresh
            self.launch = launch; self.inBearing = inBearing; self.heardAgoS = heardAgoS
        }
    }

    /// A src the pod or the app has seen that is not in the bearing snapshot: DETECT2 / SRC_REPORT
    /// signal store, NEW_SIGNAL name and device info, or a mute the app sent.
    public struct SeenSignal: Equatable, Sendable {
        public var srcId: Int
        public var name: String?
        public var deviceInfoLine: String?
        public var maker: String?
        public var rssiPortDbm: Int?
        public var rssiStbdDbm: Int?
        public var peakRssiDbm: Int?
        public var hits: Int?
        public var seenMs: Int64
        public var appMuted: Bool
        public init(srcId: Int, name: String?, deviceInfoLine: String?, maker: String?, rssiPortDbm: Int?,
                    rssiStbdDbm: Int?, peakRssiDbm: Int?, hits: Int?, seenMs: Int64, appMuted: Bool) {
            self.srcId = srcId; self.name = name; self.deviceInfoLine = deviceInfoLine; self.maker = maker
            self.rssiPortDbm = rssiPortDbm; self.rssiStbdDbm = rssiStbdDbm; self.peakRssiDbm = peakRssiDbm
            self.hits = hits; self.seenMs = seenMs; self.appMuted = appMuted
        }
    }

    public struct PickerRow: Equatable, Sendable {
        public var key: UInt64
        public var srcId: Int
        public var srcHex: String
        public var uiName: String
        public var shortId: String
        public var className: String
        public var maker: String?
        public var deviceInfoLine: String?
        public var lastRssiDbm: Int?
        public var maxRssiDbm: Int?
        public var rssiPortDbm: Int?
        public var rssiStbdDbm: Int?
        public var heardAgoS: Int64
        public var reportsInWindow: Int
        public var tags: [String]
        public init(key: UInt64, srcId: Int, srcHex: String, uiName: String, shortId: String, className: String,
                    maker: String?, deviceInfoLine: String?, lastRssiDbm: Int?, maxRssiDbm: Int?, rssiPortDbm: Int?,
                    rssiStbdDbm: Int?, heardAgoS: Int64, reportsInWindow: Int, tags: [String]) {
            self.key = key; self.srcId = srcId; self.srcHex = srcHex; self.uiName = uiName; self.shortId = shortId
            self.className = className; self.maker = maker; self.deviceInfoLine = deviceInfoLine
            self.lastRssiDbm = lastRssiDbm; self.maxRssiDbm = maxRssiDbm; self.rssiPortDbm = rssiPortDbm
            self.rssiStbdDbm = rssiStbdDbm; self.heardAgoS = heardAgoS; self.reportsInWindow = reportsInWindow
            self.tags = tags
        }
    }

    /// Rule names for the Nearby Signals line. `text` is nil when no category rule is on.
    public struct BulkMuteSummary: Equatable, Sendable {
        public var ruleNames: [String]
        public var matched: Int
        public var appOnly: Int
        public var text: String?
        public static let empty = BulkMuteSummary(ruleNames: [], matched: 0, appOnly: 0, text: nil)
        public init(ruleNames: [String], matched: Int, appOnly: Int, text: String?) {
            self.ruleNames = ruleNames; self.matched = matched; self.appOnly = appOnly; self.text = text
        }
    }

    public static func srcHex(_ srcId: Int) -> String { String(format: "%04x", srcId & 0xFFFF) }
    public static func openLog(_ srcId: Int) -> String { "BBPIN open src=\(srcHex(srcId))" }
    public static func closeLog(_ srcId: Int) -> String { "BBPIN close src=\(srcHex(srcId))" }
    public static func unmuteLog(_ srcId: Int, podSent: Bool) -> String {
        "BBPIN unmute src=\(srcHex(srcId)) pod=\(podSent ? "sent" : "none")"
    }

    /// Positive Δ is port louder: the target is to port, so the arrow points left.
    public static func arrowOf(_ delta: Double?) -> Arrow {
        if CoreFlags.btrxProtocol, let rust = R2cNative.pinpointArrow(delta) {
            switch rust {
            case "LEFT": return .left
            case "RIGHT": return .right
            case "AHEAD": return .ahead
            default: return .unknown
            }
        }
        guard let delta else { return .unknown }
        if delta >= AHEAD_DEADBAND_DB { return .left }
        if delta <= -AHEAD_DEADBAND_DB { return .right }
        return .ahead
    }

    /// Linear from `BARS_LO_DBM` (0) to `BARS_HI_DBM` (10), clamped. Nil is 0 and not a measurement.
    public static func barsOf(_ best: Double?) -> Int {
        if CoreFlags.btrxProtocol, let rust = R2cNative.pinpointBars(best) { return rust }
        guard let best else { return 0 }
        let raw = (best - BARS_LO_DBM) / (BARS_HI_DBM - BARS_LO_DBM) * Double(BAR_COUNT)
        return min(BAR_COUNT, max(0, Int(raw.rounded())))
    }

    public static func formatLog(srcId: Int, port: Int?, stbd: Int?, delta: Double?, arrow: Arrow, turn: Turn,
                                 bars: Int, barsKnown: Bool) -> String {
        let deltaText = delta.map { String(format: "%+.1f", locale: usLocale, $0) } ?? "-"
        return "BBPIN src=\(srcHex(srcId)) rssi_port=\(port.map(String.init) ?? "-") rssi_stbd=\(stbd.map(String.init) ?? "-") delta=\(deltaText) arrow=\(arrowLog(arrow)) turn=\(turnLog(turn)) bars=\(barsKnown ? String(bars) : "-")"
    }

    /// One src id, one row. Bearing rows win. `outside` rows whose src id is already in
    /// `bearing` are not repeated. A bearing row with src id 0 stays; it has no id to merge on.
    public static func unionBySrc(_ bearing: [RankSource], _ outside: [RankSource]) -> [RankSource] {
        var ids = Set<Int>()
        for s in bearing where s.srcId != 0 { ids.insert(s.srcId) }
        if outside.isEmpty { return bearing }
        let extra = outside.filter { $0.srcId == 0 || !ids.contains($0.srcId) }
        return extra.isEmpty ? bearing : bearing + extra
    }

    /// Seconds from a wall-clock `seenMs`. Never seen is -1, which the picker shows as "—".
    /// A later `nowMs` makes a muted source go stale; the age is not held at zero.
    public static func heardAgoS(seenMs: Int64, nowMs: Int64) -> Int64 {
        if seenMs <= 0 { return -1 }
        if nowMs <= seenMs { return 0 }
        return (nowMs - seenMs) / 1_000
    }

    /// Order while the picker stays open. `previousKeys` is the order from open or Refresh.
    /// Every previous key that `rows` still carries stays, in that order, with the current
    /// row. Nothing in `previousKeys` is dropped for mute, staleness, or rank, and a key that
    /// is only in `rows` is not appended. `rank` is for open and Refresh.
    public static func frozenOrder(previousKeys: [UInt64], rows: [PickerRow]) -> [PickerRow] {
        if previousKeys.isEmpty { return [] }
        var byKey: [UInt64: PickerRow] = [:]
        byKey.reserveCapacity(rows.count)
        for row in rows where byKey[row.key] == nil { byKey[row.key] = row }
        var out: [PickerRow] = []
        out.reserveCapacity(previousKeys.count)
        var seen = Set<UInt64>()
        for key in previousKeys {
            if !seen.insert(key).inserted { continue }
            guard let row = byKey[key] else { continue }
            out.append(row)
        }
        return out
    }

    /// True when a report should rebuild the picker. Closed feeds do not.
    /// Opening the picker, the pinpoint panel, or the Mute… menu builds once.
    public final class ListGate: @unchecked Sendable {
        public private(set) var pickerOpen = false
        public private(set) var panelOpen = false
        public private(set) var muteMenuOpen = false
        public var open: Bool { pickerOpen || panelOpen || muteMenuOpen }
        public private(set) var builds = 0

        public init() {}

        /// False when every surface is closed: the caller does no list work.
        public func onReport() -> Bool {
            if !open { return false }
            builds += 1
            return true
        }

        /// True only on the transition to open, which is the one immediate build.
        public func setPicker(_ open: Bool) -> Bool {
            if pickerOpen == open { return false }
            pickerOpen = open
            return noteOpened(open)
        }

        public func setPanel(_ open: Bool) -> Bool {
            if panelOpen == open { return false }
            panelOpen = open
            return noteOpened(open)
        }

        public func setMuteMenu(_ open: Bool) -> Bool {
            if muteMenuOpen == open { return false }
            muteMenuOpen = open
            return noteOpened(open)
        }

        /// Refresh while the picker is open. Does not build when the picker is closed.
        public func noteRefresh() -> Bool {
            if !pickerOpen { return false }
            builds += 1
            return true
        }

        private func noteOpened(_ open: Bool) -> Bool {
            if !open { return false }
            builds += 1
            return true
        }
    }

    /// Frozen picker order and the pending-new count. The gate decides whether a feed may store.
    public final class Lists: @unchecked Sendable {
        private let gate = ListGate()
        private var pickerOrderFrozen = false
        private var frozenKeys: [UInt64] = []
        public private(set) var rows: [PickerRow] = []
        public private(set) var pendingNew = 0

        public init() {}

        public var open: Bool { gate.open }
        public var builds: Int { gate.builds }
        public var pickerOpen: Bool { gate.pickerOpen }

        public func onReport() -> Bool { gate.onReport() }

        public var frozenIds: [UInt64] { order.frozenIds }
        public var heldNewCount: Int { order.heldNewCount }
        private let order = BtrxListOrder()

        public func retarget(_ alias: [UInt64: UInt64]) {
            order.retarget(alias)
            if !alias.isEmpty { frozenKeys = BtrxRc476.remapIds(frozenKeys, alias: alias) }
        }

        public func setPicker(_ open: Bool) -> Bool {
            let build = gate.setPicker(open)
            if !open {
                pickerOrderFrozen = false
                frozenKeys = []
                order.reset()
                pendingNew = 0
            }
            return build
        }

        public func setPanel(_ open: Bool) -> Bool { gate.setPanel(open) }
        public func setMuteMenu(_ open: Bool) -> Bool { gate.setMuteMenu(open) }

        public func noteRefresh() -> Bool {
            guard gate.noteRefresh() else { return false }
            pickerOrderFrozen = false
            frozenKeys = []
            order.reset()
            return true
        }

        /// `ranked` is the current fresh union. Frozen order drops aged ids and does not insert.
        public func store(ranked: [PickerRow], resort: Bool) {
            guard gate.open else { return }
            let ids = ranked.map(\.key)
            if resort || !order.frozen { order.refresh(ids) } else { order.update(ids) }
            if gate.pickerOpen {
                frozenKeys = order.frozenIds
                pickerOrderFrozen = true
            }
            let byKey = Dictionary(ranked.map { ($0.key, $0) }, uniquingKeysWith: { a, _ in a })
            rows = order.frozenIds.compactMap { byKey[$0] }
            pendingNew = order.heldNewCount
        }
    }

    /// Strongest first: max of the latest port, starboard, and `lastRssiDbm`, then `maxRssiDbm`,
    /// then the most recently heard. Nothing is dropped for mute, focus, ignore, launch, or own-aircraft.
    /// Tags, in order: muted, launch, own?, focused, new, strongest, not in bearing.
    public static func rank(_ sources: [RankSource], nowUs: Int64) -> [PickerRow] {
        let sorted = sources.filter { listable($0, nowUs: nowUs) }.sorted { a, b in
            let sa = latestStrength(a), sb = latestStrength(b)
            if sa != sb { return sa > sb }
            let ma = a.maxRssiDbm ?? Int.min, mb = b.maxRssiDbm ?? Int.min
            if ma != mb { return ma > mb }
            if a.lastHeardUs != b.lastHeardUs { return a.lastHeardUs > b.lastHeardUs }
            return a.key < b.key
        }
        let strongestAt = sorted.firstIndex { latestStrength($0) != Int.min } ?? -1
        return sorted.enumerated().map { index, s in
            var tags: [String] = []
            if s.muted { tags.append("muted") }
            if s.launch { tags.append("launch") }
            if s.own { tags.append("own?") }
            if s.focused { tags.append("focused") }
            if s.fresh { tags.append("new") }
            if index == strongestAt { tags.append("strongest") }
            if !s.inBearing { tags.append("not in bearing") }
            return PickerRow(key: s.key, srcId: s.srcId, srcHex: srcHex(s.srcId), uiName: s.uiName, shortId: s.shortId,
                             className: s.className, maker: s.maker, deviceInfoLine: s.deviceInfoLine,
                             lastRssiDbm: s.lastRssiDbm, maxRssiDbm: s.maxRssiDbm, rssiPortDbm: s.rssiPortDbm,
                             rssiStbdDbm: s.rssiStbdDbm, heardAgoS: s.heardAgoS ?? heardSeconds(nowUs, s.lastHeardUs),
                             reportsInWindow: s.reportsInWindow, tags: tags)
        }
    }

    /// Heard-ago is 0...60 s. An unknown age is not a live report.
    private static func listable(_ s: RankSource, nowUs: Int64) -> Bool {
        if let age = s.heardAgoS { return age >= 0 && age <= BtrxFreshness.maxAgeS }
        if s.lastHeardUs <= 0 { return nowUs == 0 }
        return BtrxFreshness.freshUs(hostNowUs: nowUs, lastHeardHostUs: s.lastHeardUs)
    }

    /// Nearby Signals and the pinpoint picker when the bearing engine has no view.
    /// Bearing rows are empty: only the signal store, name book, and pod-mute src ids.
    public static func rowsWithoutBearing(seen: [SeenSignal], podMuted: Set<Int>, sessionSrc: Set<Int>, wallMs: Int64) -> [PickerRow] {
        rank(withOutside([], seen: seen, podMuted: podMuted, sessionSrc: sessionSrc, wallMs: wallMs), nowUs: 0)
    }

    /// Bearing rows plus every src the signal store still has, then pod-mute src ids neither listed.
    public static func withOutside(_ bearing: [RankSource], seen: [SeenSignal], podMuted: Set<Int>,
                                   sessionSrc: Set<Int>, wallMs: Int64) -> [RankSource] {
        var bearingIds = Set<Int>()
        for row in bearing where row.srcId != 0 { bearingIds.insert(row.srcId) }
        var outside: [RankSource] = []
        for row in seen {
            if row.srcId == 0 || bearingIds.contains(row.srcId) { continue }
            outside.append(outsideRank(row, wallMs: wallMs, podMuted: podMuted, sessionSrc: sessionSrc))
        }
        var have = bearingIds
        for row in outside { have.insert(row.srcId) }
        for id in podMuted where id != 0 && !have.contains(id) {
            outside.append(muteOnlyRank(id))
            have.insert(id)
        }
        return unionBySrc(bearing, outside)
    }

    /// A signal-store or name-book src that the bearing snapshot does not list.
    public static func outsideRank(_ seen: SeenSignal, wallMs: Int64, podMuted: Set<Int>, sessionSrc: Set<Int>) -> RankSource {
        let ago = heardAgoS(seenMs: seen.seenMs, nowMs: wallMs)
        let hex = srcHex(seen.srcId)
        let name = keptText(seen.name) ?? keptText(seen.maker) ?? hex
        let peak = seen.peakRssiDbm ?? [seen.rssiPortDbm, seen.rssiStbdDbm].compactMap { $0 }.max()
        return RankSource(
            key: UInt64(seen.srcId & 0xFFFF), srcId: seen.srcId, uiName: name, shortId: hex, className: "—",
            maker: seen.maker, deviceInfoLine: seen.deviceInfoLine, lastRssiDbm: peak, maxRssiDbm: seen.peakRssiDbm,
            rssiPortDbm: seen.rssiPortDbm, rssiStbdDbm: seen.rssiStbdDbm, lastHeardUs: 0,
            reportsInWindow: seen.hits ?? 0,
            muted: podMuted.contains(seen.srcId) || seen.appMuted || sessionSrc.contains(seen.srcId),
            focused: false, own: false, fresh: ago >= 0 && ago <= Int64(BtrxStaleness.newS),
            inBearing: false, heardAgoS: ago)
    }

    /// A src the app sent a mute for, with no bearing row and no signal-store row.
    public static func muteOnlyRank(_ srcId: Int) -> RankSource {
        let hex = srcHex(srcId)
        return RankSource(
            key: UInt64(srcId & 0xFFFF), srcId: srcId, uiName: hex, shortId: hex, className: "—",
            maker: nil, deviceInfoLine: nil, lastRssiDbm: nil, maxRssiDbm: nil,
            rssiPortDbm: nil, rssiStbdDbm: nil, lastHeardUs: 0, reportsInWindow: 0,
            muted: true, focused: false, own: false, fresh: false, inBearing: false, heardAgoS: -1)
    }

    /// GATT device-info rows when the pod read them, otherwise the advertised name line.
    public static func deviceInfoLine(_ info: BtrxDeviceInfo?) -> String? {
        guard let info else { return nil }
        let gatt = BtrxRc35.deviceInfoRows(info)
        if !gatt.isEmpty { return gatt.joined(separator: " · ") }
        return BtrxDeviceInfoText.line(info)
    }

    public static func ruleNames(_ rulesOn: Set<String>) -> [String] {
        var out: [String] = []
        for id in BtrxRc33.ruleIds where rulesOn.contains(id) {
            guard let name = ruleShort[id], !out.contains(name) else { continue }
            out.append(name)
        }
        return out
    }

    /// `matched` counts sources the rules match. `appOnly` counts those the app is muting that
    /// are not both in the planner's kept set and acked. A focused or pinpoint source is not
    /// app-muted. Never treats a mute as on the pod before MUTE_ACK.
    public static func bulkSummary(rulesOn: Set<String>, subjects: [BtrxIgnoreSubject], focusKey: UInt64,
                                   exemptSrc: Set<Int>, keptSrc: Set<Int>, ackedSrc: Set<Int>) -> BulkMuteSummary {
        let names = ruleNames(rulesOn)
        if names.isEmpty { return .empty }
        let matchedRows = subjects.filter { subject in rulesOn.contains { BtrxIgnoreMatch.matches(rule: $0, subject: subject) } }
        let onPod = keptSrc.intersection(ackedSrc)
        let appOnly = matchedRows.reduce(0) { count, s in
            let focused = s.focus || s.key == focusKey
            let exempt = s.srcId != 0 && exemptSrc.contains(s.srcId)
            if focused || exempt { return count }
            return s.srcId == 0 || !onPod.contains(s.srcId) ? count + 1 : count
        }
        return BulkMuteSummary(ruleNames: names, matched: matchedRows.count, appOnly: appOnly,
                               text: bulkLine(names, matched: matchedRows.count, appOnly: appOnly))
    }

    public static func bulkLine(_ names: [String], matched: Int, appOnly: Int) -> String? {
        if names.isEmpty { return nil }
        let count = matched == 1 ? "1 source" : "\(matched) sources"
        let base = "Bulk mutes: \(names.joined(separator: ", ")) (\(count))"
        return appOnly > 0 ? "\(base) · \(appOnly) app-only" : base
    }

    /// Shortest step in tenths of a degree, range (-1800, 1800]. 3599 → 0 is +1, not a full turn left.
    public static func unwrapTenths(from: Int, to: Int) -> Int {
        var d = to - from
        if d > 1800 { d -= 3600 }
        if d <= -1800 { d += 3600 }
        return d
    }

    private static let ruleShort = [
        BtrxRc33.hideApple: "Apple",
        BtrxRc33.hideSamsung: "Samsung",
        BtrxRc33.hideAppliances: "chargers, cameras and appliances",
        BtrxRc33.androidSearch: "Apple",
        BtrxRc33.iphoneSearch: "Android",
    ]

    private static func heardSeconds(_ nowUs: Int64, _ lastUs: Int64) -> Int64 { max(0, (nowUs - lastUs) / 1_000_000) }
    private static func keptText(_ value: String?) -> String? {
        guard let trimmed = value?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else { return nil }
        return trimmed
    }
    private static func latestStrength(_ s: RankSource) -> Int {
        [s.rssiPortDbm, s.rssiStbdDbm, s.lastRssiDbm].compactMap { $0 }.max() ?? Int.min
    }
    private static func dbmText(_ v: Int?) -> String { v.map(String.init) ?? DASH }
    private static func deltaUi(_ delta: Double?) -> String {
        delta.map { String(format: "%+.1f", locale: usLocale, $0) } ?? DASH
    }
    private static func arrowLog(_ arrow: Arrow) -> String {
        switch arrow {
        case .left: return "left"
        case .ahead: return "ahead"
        case .right: return "right"
        case .unknown: return "-"
        }
    }
    private static func arrowUi(_ arrow: Arrow) -> String { arrow == .unknown ? DASH : arrowLog(arrow) }
    private static func turnLog(_ turn: Turn) -> String {
        switch turn {
        case .left: return "left"
        case .right: return "right"
        case .steady: return "steady"
        case .unknown: return "-"
        }
    }
    private static func turnUi(_ turn: Turn) -> String {
        switch turn {
        case .left: return "Turning left"
        case .right: return "Turning right"
        case .steady: return "Steady"
        case .unknown: return DASH
        }
    }

    /// Readings for the open source. Feed every SRC_REPORT while it is open; a closed session
    /// keeps nothing. Times are the report's pod clock. `ingest`'s `nowMs` is the log throttle.
    /// Touch it on the BTRX queue only.
    public final class Session: @unchecked Sendable {
        private struct Sample: Equatable { var tMs: Int64; var dbm: Int }
        private struct Yaw: Equatable { var tMs: Int64; var yawX10: Int?; var ok: Bool; var epoch: Int }

        private var port: [Sample] = []
        private var stbd: [Sample] = []
        private var yaw: [Yaw] = []
        private var opened = false
        private var openSrc = 0
        private var lastHeard = Int64.min
        private var lastLogAt = Int64.min
        private var podT: Int64 = 0
        private var wallAtPod: Int64 = 0
        private var clocked = false

        public init() {}

        public var isOpen: Bool { opened }
        public var srcId: Int { opened ? openSrc : 0 }
        public func exemptSrc() -> Set<Int> { opened && openSrc != 0 ? [openSrc] : [] }

        public func open(_ srcId: Int) -> [String] {
            if srcId == 0 { return [] }
            if opened && openSrc == srcId { return [] }
            var lines: [String] = []
            if opened { lines.append(BtrxPinpoint.closeLog(openSrc)) }
            clear()
            opened = true
            openSrc = srcId
            lines.append(BtrxPinpoint.openLog(srcId))
            return lines
        }

        public func close() -> [String] {
            guard opened else { return [] }
            let line = BtrxPinpoint.closeLog(openSrc)
            opened = false
            openSrc = 0
            clear()
            return [line]
        }

        /// Pod time went backwards. The panel stays open; the window starts over.
        public func onPodRestart() {
            port.removeAll(); stbd.removeAll(); yaw.removeAll()
            lastHeard = Int64.min
            clocked = false
            lastLogAt = Int64.min
        }

        public func ingest(_ report: Report, nowMs: Int64, live: Bool = true) -> Feed {
            guard opened else { return Feed(view: nil, logs: []) }
            if !live { return Feed(view: evaluate(podNow(nowMs)), logs: []) }
            podT = report.tMs
            wallAtPod = nowMs
            clocked = true
            yaw.append(Yaw(tMs: report.tMs, yawX10: report.yawX10, ok: report.yawOk && report.yawX10 != nil, epoch: report.yawEpoch))
            if let rec = report.records.first(where: { $0.srcId == openSrc }) {
                lastHeard = report.tMs
                if let dbm = rec.rssiPort { port.append(Sample(tMs: report.tMs, dbm: dbm)) }
                if let dbm = rec.rssiStbd { stbd.append(Sample(tMs: report.tMs, dbm: dbm)) }
            }
            return publish(report.tMs, wallMs: nowMs)
        }

        /// Advances not-heard and the 1 Hz line when reports pause. `nowMs` is wall time.
        public func poll(_ nowMs: Int64) -> Feed {
            guard opened else { return Feed(view: nil, logs: []) }
            return publish(podNow(nowMs), wallMs: nowMs)
        }

        /// Current panel state. Does not emit a log line.
        public func view(_ nowMs: Int64) -> View? { opened ? evaluate(podNow(nowMs)) : nil }

        private func podNow(_ wallMs: Int64) -> Int64 { clocked ? podT + (wallMs - wallAtPod) : wallMs }

        private func publish(_ podNow: Int64, wallMs: Int64) -> Feed {
            let view = evaluate(podNow)
            if lastLogAt != Int64.min && wallMs >= lastLogAt && wallMs - lastLogAt < BtrxPinpoint.LOG_MS {
                return Feed(view: view, logs: [])
            }
            lastLogAt = wallMs
            return Feed(view: view, logs: [view.logLine])
        }

        private func evaluate(_ now: Int64) -> View {
            let smoothMs = Int64(SMOOTH_S * 1000)
            let turnMs = Int64(TURN_KEEP_S * 1000)
            let staleMs = Int64(STALE_S * 1000)
            prune(&port, now, smoothMs)
            prune(&stbd, now, smoothMs)
            pruneYaw(now, turnMs)
            let heard = lastHeard != Int64.min && now - lastHeard < staleMs
            if !heard { return blank(openSrc) }
            let pMean = mean(port)
            let sMean = mean(stbd)
            let delta: Double? = (pMean != nil && sMean != nil) ? pMean! - sMean! : nil
            let best = [pMean, sMean].compactMap { $0 }.max()
            let arrow = BtrxPinpoint.arrowOf(delta)
            let turn = turnOf()
            let bars = BtrxPinpoint.barsOf(best)
            let known = best != nil
            let portDbm = port.last?.dbm
            let stbdDbm = stbd.last?.dbm
            return View(srcId: openSrc, heard: true, label: "", arrow: arrow, turn: turn, bars: bars, barsKnown: known,
                        portDbm: portDbm, stbdDbm: stbdDbm, smoothedPort: pMean, smoothedStbd: sMean, deltaDb: delta,
                        portText: BtrxPinpoint.dbmText(portDbm), stbdText: BtrxPinpoint.dbmText(stbdDbm),
                        deltaText: BtrxPinpoint.deltaUi(delta), arrowText: BtrxPinpoint.arrowUi(arrow),
                        turnTag: BtrxPinpoint.turnUi(turn), barsText: known ? "\(bars)" : DASH, caption: CAPTION,
                        logLine: BtrxPinpoint.formatLog(srcId: openSrc, port: portDbm, stbd: stbdDbm, delta: delta,
                                                       arrow: arrow, turn: turn, bars: bars, barsKnown: known))
        }

        private func blank(_ src: Int) -> View {
            View(srcId: src, heard: false, label: NOT_HEARD, arrow: .unknown, turn: .unknown, bars: 0, barsKnown: false,
                 portDbm: nil, stbdDbm: nil, smoothedPort: nil, smoothedStbd: nil, deltaDb: nil,
                 portText: DASH, stbdText: DASH, deltaText: DASH, arrowText: DASH, turnTag: DASH, barsText: DASH,
                 caption: CAPTION,
                 logLine: BtrxPinpoint.formatLog(srcId: src, port: nil, stbd: nil, delta: nil, arrow: .unknown,
                                                turn: .unknown, bars: 0, barsKnown: false))
        }

        /// Sign of the unwrapped yaw change from the oldest kept sample to the newest.
        /// Only the newest sample's yaw_ok gates the result. Older samples count while they
        /// stay ok and in the same epoch, walking back from the newest until that run breaks.
        /// The absolute heading is never used.
        private func turnOf() -> Turn {
            guard let newest = yaw.last, newest.ok, newest.yawX10 != nil else { return .unknown }
            var oldest = newest
            var count = 1
            if yaw.count >= 2 {
                for i in stride(from: yaw.count - 2, through: 0, by: -1) {
                    let s = yaw[i]
                    if !s.ok || s.yawX10 == nil || s.epoch != newest.epoch { break }
                    oldest = s
                    count += 1
                }
            }
            if count < 2 { return .unknown }
            let dt = Double(newest.tMs - oldest.tMs) / 1000
            if dt < BtrxPinpoint.TURN_MIN_DT_S { return .unknown }
            let tenths = BtrxPinpoint.unwrapTenths(from: oldest.yawX10!, to: newest.yawX10!)
            let rate = (Double(tenths) / 10) / dt
            if rate >= TURN_DEADBAND_DPS { return .right }
            if rate <= -TURN_DEADBAND_DPS { return .left }
            return .steady
        }

        private func clear() {
            port.removeAll(); stbd.removeAll(); yaw.removeAll()
            lastHeard = Int64.min
            lastLogAt = Int64.min
            clocked = false
        }

        private func prune(_ samples: inout [Sample], _ now: Int64, _ windowMs: Int64) {
            let cut = now - windowMs
            while let first = samples.first, first.tMs < cut { samples.removeFirst() }
        }

        private func pruneYaw(_ now: Int64, _ windowMs: Int64) {
            let cut = now - windowMs
            while let first = yaw.first, first.tMs < cut { yaw.removeFirst() }
        }

        private func mean(_ samples: [Sample]) -> Double? {
            if samples.isEmpty { return nil }
            return samples.reduce(0.0) { $0 + Double($1.dbm) } / Double(samples.count)
        }
    }
}
