import Foundation

/// RC-33 pure helpers. Same numbers, ids, sentences, and log lines as Android's BtrxRc33.kt.
/// No radio, disk, or UI. Google 16-bit service UUIDs 0xFE2C, 0xFEF3, and 0xFCF1 are not in any
/// SIG table in this repo (company ids are; those UUIDs are unverified here).
public enum BtrxRc33 {
    public static let holdMs: Int64 = 10_000
    public static let stripSuppressMs: Int64 = 300_000
    public static let newToastMs: Int64 = 4_000
    public static let newToastGapMs: Int64 = 20_000
    public static let podMuteLimit = 8
    public static let panelWidthPt: CGFloat = 340
    public static let toastWidthPt: CGFloat = 360
    public static let bearingWidthPt: CGFloat = 420
    public static let recentUs: Int64 = 30_000_000
    public static let keepUs: Int64 = BtrxFreshness.maxAgeUs
    public static let strongUs: Int64 = 10_000_000
    public static let resortUs: Int64 = 3_000_000
    public static let trendUs: Int64 = 10_000_000
    public static let trendDb = 3

    public static let hideApple = "hide_apple"
    public static let hideSamsung = "hide_samsung"
    public static let hideAppliances = "hide_appliances"
    public static let androidSearch = "android_search"
    public static let iphoneSearch = "iphone_search"
    public static let ruleIds = [hideApple, hideSamsung, hideAppliances, androidSearch, iphoneSearch]

    public static let companyApple = 0x004C
    public static let companySamsung = 0x0075
    public static let companyGoogle = 0x00E0
    public static let companyVictron = 0x02E1
    public static let companyOtodata = 0x03B1
    /// Unverified against a SIG assigned-numbers table in this repo.
    public static let googleServiceIds: Set<Int> = [0xFE2C, 0xFEF3, 0xFCF1]

    public static let applianceNeedles = [
        "charger", "connie", "ring", "rngssl", "camera", "cam-", "doorbell", "refrigerator", "fridge",
        "washer", "dryer", "oven", "dishwasher", "tv", "roku", "victron", "otodata", "mocreo", "thermostat",
    ]

    public static let sheetTitle = "BTRX status"
    public static let openDesk = "Open Desk Pod screen"
    public static let signalsList = "Signals list"
    public static let showSignals = "Show signals list"
    public static let hideSignals = "Hide signals list"
    public static let hideMenu = "Mute…"
    public static let pinpoint = "Pinpoint"
    public static let pinpointThis = "Pinpoint this"
    public static let nearby = "Nearby signals"
    public static let signalsPill = "Signals"
    public static let focus = "Focus"
    /// Build 492: the focused source's Focus button.
    public static let unfocus = "Unfocus"
    public static let ignore = "Ignore"
    public static let strongest = "strongest"
    public static let restoreTitle = "Restore all ignored signals?"
    public static let restore = "Restore"
    public static let cancel = "Cancel"
    public static let presetTitles: [String: String] = [
        hideApple: "Mute Apple",
        hideSamsung: "Mute Samsung",
        hideAppliances: "Mute chargers, cameras and appliances",
        androidSearch: "Searching for an Android: hide Apple",
        iphoneSearch: "Searching for an iPhone: hide Android",
    ]

    public static func nearbyTitle(_ n: Int) -> String { "\(nearby) (\(n))" }
    public static func signalsPillTitle(_ n: Int) -> String { "\(signalsPill) (\(n))" }
    public static func newSignal(_ label: String) -> String { "New signal: \(label)" }
    public static func whereNext(_ body: String) -> String { "Where next: \(body)" }
    public static func stripMore(_ first: String, extra: Int) -> String { extra > 0 ? "\(first) (+\(extra) more)" : first }
    public static func heard(_ seconds: Int64) -> String { "heard \(seconds) s ago" }
    public static func rssi(_ dbm: Int?) -> String { dbm.map { "\($0) dBm" } ?? "-" }
    public static func fromDrone(bearing: Int, meters: Int) -> String { "\(bearing)° \(meters) m from the drone" }

    public static func chipTap(_ badge: String) -> String { "BBUI tap id=btrx_chip state=\(badge)" }
    public static func sheetTap(_ action: String) -> String { "BBUI tap id=btrx_sheet_\(action)" }
    public static func stripShow(_ ids: [String]) -> String { "BBUI strip show ids=\(ids.joined(separator: ","))" }
    public static func stripSuppress(id: String, leftS: Int) -> String { "BBUI strip suppress id=\(id) left_s=\(leftS)" }
    public static let stripDismiss = "BBUI tap id=strip_dismiss"
    public static let panelHidden = "BBUI panel signals hidden"
    public static func panelShown(_ via: String) -> String { "BBUI panel signals shown via=\(via)" }
    public static func toastLog(key: UInt64, label: String) -> String { "BBUI toast new_source key=\(key) label=\(label)" }
    public static let toastDismiss = "BBUI tap id=new_source_dismiss scope=session"
    public static let toastFocus = "BBUI tap id=new_source_focus"
    public static func ruleOn(_ id: String) -> String { "BBIGN rule on=\(id)" }
    public static func ruleOff(_ id: String) -> String { "BBIGN rule off=\(id)" }
    public static func restoreLog(rows: Int, rules: Int) -> String { "BBIGN restore rows=\(rows) rules=\(rules)" }

    /// Always 0. Session mutes are not restored; Scan clears them, and Clear mutes is the pod undo.
    /// Call sites that showed "Restore ignored (n)" stay hidden.
    public static func restoreIgnoredCount(ruleCount: Int, rowCount: Int) -> Int {
        _ = ruleCount
        _ = rowCount
        return 0
    }
    public static func rowLog(src: String, logical: Int, pod: Bool) -> String { "BBIGN row src=\(src) logical=\(logical) pod=\(pod ? 1 : 0)" }
    public static func hiddenLog(src: Int, logical: Int, by: String) -> String { "BBIGN hidden src=\(src) logical=\(logical) by=\(by)" }
    public static func keepFocus(src: String, rule: String) -> String { "BBIGN rule keep focus src=\(src) rule=\(rule)" }
    public static func holdLog(_ ms: Int64) -> String { "BBREADY hold imu_ok dropout \(ms) ms" }

    public static func appearanceCategory(_ value: Int) -> Int { value >> 6 }
}

/// Keeps a known-good IMU and mount calibration through a short dropout.
/// An ACK or HEALTH that says not calibrated (`explicitUncalibrated`) is never held.
public enum BtrxImuDropoutHold {
    public struct State: Equatable, Sendable {
        public var armed = false
        public var holding = false
        public var dropStart: Int64?
        public init() {}
    }

    public struct Result: Equatable, Sendable {
        public var input: BtrxReadiness.Input
        public var state: State
        public var log: String?
        public init(input: BtrxReadiness.Input, state: State, log: String?) {
            self.input = input; self.state = state; self.log = log
        }
    }

    public static func apply(_ input: BtrxReadiness.Input, state: State, explicitUncalibrated: Bool) -> Result {
        var state = state
        var input = input
        if explicitUncalibrated {
            state.armed = false
            state.holding = false
            state.dropStart = nil
            return Result(input: input, state: state, log: nil)
        }
        let good = imuGood(input) && input.mountCalibrated == true
        let lost = state.armed && !good
        if lost {
            if state.dropStart == nil { state.dropStart = input.nowMs }
            let elapsed = input.nowMs - (state.dropStart ?? input.nowMs)
            if elapsed < BtrxRc33.holdMs {
                input.steerImuOk = true
                input.healthImuOk = true
                input.healthImuMissing = false
                input.mountCalibrated = true
                input.rollDistrusted = false
                state.holding = true
                return Result(input: input, state: state, log: nil)
            }
            state.holding = false
            return Result(input: input, state: state, log: nil)
        }
        var log: String?
        if state.holding, let start = state.dropStart {
            let elapsed = input.nowMs - start
            if elapsed < BtrxRc33.holdMs { log = BtrxRc33.holdLog(elapsed) }
        }
        state.holding = false
        state.dropStart = nil
        if good { state.armed = true }
        return Result(input: input, state: state, log: log)
    }

    private static func imuGood(_ input: BtrxReadiness.Input) -> Bool {
        guard let age = input.droneHealthAgeS, age.isFinite, age <= BtrxReadiness.healthStaleS else { return false }
        return input.healthImuOk == true && !input.healthImuMissing
    }
}

/// Fail strip under the chip row. A shown id stays off the strip for five minutes after it
/// clears or the pilot dismisses it. The chip is unaffected.
public enum BtrxFailStrip {
    public struct State: Equatable, Sendable {
        public var until: [String: Int64] = [:]
        public var shown: [String] = []
        public init() {}
    }

    public struct Step: Equatable, Sendable {
        public var ids: [String]
        public var text: String?
        public var logs: [String]
        public var state: State
        public init(ids: [String], text: String?, logs: [String], state: State) {
            self.ids = ids; self.text = text; self.logs = logs; self.state = state
        }
    }

    public static func display(state: State, fails: [(id: String, text: String)], nowMs: Int64) -> (ids: [String], text: String?) {
        var seen = Set<String>()
        let visible = fails.filter { fail in
            let until = state.until[fail.id] ?? 0
            return until <= nowMs && seen.insert(fail.id).inserted
        }
        let ids = visible.map(\.id)
        return (ids, visible.first.map { BtrxRc33.stripMore($0.text, extra: visible.count - 1) })
    }

    public static func step(state: State, fails: [(id: String, text: String)], nowMs: Int64, dismiss: Bool) -> Step {
        var state = state
        var logs: [String] = []
        let failIds = fails.map(\.id)
        if dismiss {
            for id in state.shown where state.until[id] == nil || (state.until[id] ?? 0) <= nowMs {
                state.until[id] = nowMs + BtrxRc33.stripSuppressMs
                logs.append(BtrxRc33.stripSuppress(id: id, leftS: Int(BtrxRc33.stripSuppressMs / 1000)))
            }
            state.shown = []
        } else {
            for id in state.shown where !failIds.contains(id) {
                state.until[id] = nowMs + BtrxRc33.stripSuppressMs
                logs.append(BtrxRc33.stripSuppress(id: id, leftS: Int(BtrxRc33.stripSuppressMs / 1000)))
            }
        }
        var seen = Set<String>()
        let visible = fails.filter { fail in
            let until = state.until[fail.id] ?? 0
            return until <= nowMs && seen.insert(fail.id).inserted
        }
        let ids = visible.map(\.id)
        if !dismiss && ids != state.shown && !ids.isEmpty {
            logs.append(BtrxRc33.stripShow(ids))
        }
        state.shown = ids
        let text = visible.first.map { BtrxRc33.stripMore($0.text, extra: visible.count - 1) }
        return Step(ids: ids, text: text, logs: logs, state: state)
    }
}

/// One new-source toast. Session silence is in-memory and stays set once the pilot dismisses.
public enum BtrxNewToast {
    public struct State: Equatable, Sendable {
        public var silenced = false
        public var key: UInt64?
        public var label = ""
        public var untilMs: Int64 = 0
        public var nextMs: Int64 = 0
        public var loggedKey: UInt64?
        public init() {}
    }

    public struct Step: Equatable, Sendable {
        public var text: String?
        public var key: UInt64?
        public var label: String?
        public var log: String?
        public var state: State
        public init(text: String?, key: UInt64?, label: String?, log: String?, state: State) {
            self.text = text; self.key = key; self.label = label; self.log = log; self.state = state
        }
    }

    /// `candidate` is the newest source `BtrxNewSourceChip.pick` would choose, or nil.
    public static func step(state: State, nowMs: Int64, candidate: (key: UInt64, label: String)?) -> Step {
        var state = state
        if state.silenced {
            state.key = nil
            return Step(text: nil, key: nil, label: nil, log: nil, state: state)
        }
        if let key = state.key, nowMs < state.untilMs {
            return Step(text: BtrxRc33.newSignal(state.label), key: key, label: state.label, log: nil, state: state)
        }
        state.key = nil
        guard let candidate, nowMs >= state.nextMs else {
            return Step(text: nil, key: nil, label: nil, log: nil, state: state)
        }
        state.key = candidate.key
        state.label = candidate.label
        state.untilMs = nowMs + BtrxRc33.newToastMs
        state.nextMs = nowMs + BtrxRc33.newToastGapMs
        let log = state.loggedKey == candidate.key ? nil : BtrxRc33.toastLog(key: candidate.key, label: candidate.label)
        state.loggedKey = candidate.key
        return Step(text: BtrxRc33.newSignal(candidate.label), key: candidate.key, label: candidate.label, log: log, state: state)
    }

    public static func silence(_ state: State) -> State {
        var state = state
        state.silenced = true
        state.key = nil
        return state
    }
}

public struct BtrxIgnoreSubject: Equatable, Sendable {
    public var key: UInt64
    public var srcId: Int
    public var logicalId: Int
    public var shortId: String
    public var companyId: Int
    public var uiName: String
    public var name: String?
    public var serviceIds: [Int]
    public var appearance: Int?
    public var rssi: Int?
    public var focus: Bool

    public init(key: UInt64, srcId: Int, logicalId: Int, shortId: String, companyId: Int, uiName: String,
                name: String?, serviceIds: [Int], appearance: Int?, rssi: Int?, focus: Bool = false) {
        self.key = key; self.srcId = srcId; self.logicalId = logicalId; self.shortId = shortId
        self.companyId = companyId; self.uiName = uiName; self.name = name; self.serviceIds = serviceIds
        self.appearance = appearance; self.rssi = rssi; self.focus = focus
    }

    public init(source: BtrxBearingSource, info: BtrxDeviceInfo?) {
        self.init(key: source.key, srcId: source.srcId, logicalId: source.logicalId, shortId: source.shortID,
                  companyId: source.companyId != 0 ? source.companyId : source.make, uiName: source.uiName, name: info?.name,
                  serviceIds: info?.serviceData.map(\.uuid16) ?? [], appearance: info?.appearance, rssi: source.lastRssiDbm,
                  focus: false)
    }
}

public enum BtrxIgnoreMatch {
    /// `appearanceCategory` is `value >> 6`. Nil means the rule does not care (every preset).
    public static func matches(rule: String, subject: BtrxIgnoreSubject, appearanceCategory: Int? = nil) -> Bool {
        if !appearanceOk(appearanceCategory, subject.appearance) { return false }
        switch rule {
        case BtrxRc33.hideApple, BtrxRc33.androidSearch:
            return subject.companyId == BtrxRc33.companyApple || starts(subject.uiName, "apple") || starts(subject.name, "apple")
        case BtrxRc33.hideSamsung:
            return subject.companyId == BtrxRc33.companySamsung || starts(subject.uiName, "samsung") || starts(subject.name, "samsung")
        case BtrxRc33.hideAppliances:
            if subject.companyId == BtrxRc33.companyVictron || subject.companyId == BtrxRc33.companyOtodata { return true }
            let hay = ((subject.name ?? "") + "\n" + subject.uiName).lowercased()
            return BtrxRc33.applianceNeedles.contains { hay.contains($0) }
        case BtrxRc33.iphoneSearch:
            if subject.companyId == BtrxRc33.companySamsung || subject.companyId == BtrxRc33.companyGoogle { return true }
            return subject.serviceIds.contains { BtrxRc33.googleServiceIds.contains($0) }
        default:
            return false
        }
    }

    public static func appearanceOk(_ category: Int?, _ appearance: Int?) -> Bool {
        guard let category else { return true }
        guard let appearance else { return false }
        return BtrxRc33.appearanceCategory(appearance) == category
    }

    private static func starts(_ text: String?, _ prefix: String) -> Bool {
        guard let text else { return false }
        return text.lowercased().hasPrefix(prefix)
    }
}

public struct BtrxIgnoreRow: Codable, Equatable, Sendable {
    public var src: Int?
    public var addr: String?
    public var logical: Int?
    public init(src: Int?, addr: String?, logical: Int?) {
        self.src = src; self.addr = addr; self.logical = logical
    }

    public static func identity(_ s: BtrxIgnoreSubject) -> BtrxIgnoreRow {
        BtrxIgnoreRow(src: s.srcId != 0 ? s.srcId : nil, addr: String(format: "%016llx", s.key), logical: s.logicalId != 0 ? s.logicalId : nil)
    }

    /// An address is a key match. Otherwise src is required, and a stored logical id must also
    /// match. A logical-only row (no src, no address) never matches.
    public func matches(_ s: BtrxIgnoreSubject) -> Bool {
        if let addr, addr.caseInsensitiveCompare(String(format: "%016llx", s.key)) == .orderedSame { return true }
        guard let src, src != 0, s.srcId == src else { return false }
        if let logical, logical != 0, s.logicalId != logical { return false }
        return true
    }

    /// Same token shape as Android's saved row (`src:N` or `src:N+logical:M`). Address-only rows use `addr:`.
    public var logToken: String {
        if let src, src != 0 {
            if let logical, logical != 0 { return "src:\(src)+logical:\(logical)" }
            return "src:\(src)"
        }
        if let addr, !addr.isEmpty { return "addr:\(addr)" }
        return "logical:\(logical ?? 0)"
    }
}

/// Row mutes, session keys, and Hide… rule toggles. In memory only. Build 466 deletes the stale
/// `btrx.ignore.rules` and `btrx.ignore.rows` defaults and never writes them.
public final class BtrxIgnoreStore: @unchecked Sendable {
    public static let rulesKey = "btrx.ignore.rules"
    public static let rowsKey = "btrx.ignore.rows"
    /// Set when this process deleted a stale ignore pref. The Desk Pod log line uses it once.
    /// A `let` box so the flag is not a nonisolated global `var` (Swift 6).
    private final class StalePrefFlag: @unchecked Sendable {
        let lock = NSLock()
        var deleted = false
    }
    private static let stalePrefFlag = StalePrefFlag()
    public static var deletedStalePrefs: Bool {
        stalePrefFlag.lock.lock()
        defer { stalePrefFlag.lock.unlock() }
        return stalePrefFlag.deleted
    }
    public static let shared = BtrxIgnoreStore(defaults: .standard)

    private let defaults: UserDefaults
    private let lock = NSLock()
    private var rows: [BtrxIgnoreRow] = []
    private var sessionKeys = Set<UInt64>()
    private var rules = Set<String>()
    /// Src id exempt from category rules while Pinpoint is open. 0 = none. Rows and session keys still hide.
    private var pinpointExempt = 0
    private var loggedSkips: Set<String> = []
    private var loggedHidden: Set<String> = []

    public init(defaults: UserDefaults) {
        self.defaults = defaults
        let hadRules = defaults.object(forKey: Self.rulesKey) != nil
        let hadRows = defaults.object(forKey: Self.rowsKey) != nil
        if hadRules { defaults.removeObject(forKey: Self.rulesKey) }
        if hadRows { defaults.removeObject(forKey: Self.rowsKey) }
        if hadRules || hadRows {
            Self.stalePrefFlag.lock.lock()
            Self.stalePrefFlag.deleted = true
            Self.stalePrefFlag.lock.unlock()
        }
    }

    public var rowCount: Int { lock.lock(); defer { lock.unlock() }; return rows.count }
    /// Sources muted with no src id and no logical id (app-side session keys).
    public var sessionKeyCount: Int { lock.lock(); defer { lock.unlock() }; return sessionKeys.count }
    public var ruleCount: Int { lock.lock(); defer { lock.unlock() }; return rules.count }
    public func ruleOn(_ id: String) -> Bool { lock.lock(); defer { lock.unlock() }; return rules.contains(id) }
    /// Category rules currently on. Empty at launch; ``clearAllForScan`` empties them again.
    public func activeRules() -> Set<String> { lock.lock(); defer { lock.unlock() }; return rules }
    public var pinpointExemptSrc: Int { lock.lock(); defer { lock.unlock() }; return pinpointExempt }

    /// Category rules skip this src until ``clearPinpointExempt``. Session rows are unchanged.
    public func setPinpointExempt(_ srcId: Int) {
        lock.lock(); pinpointExempt = srcId; lock.unlock()
    }

    public func clearPinpointExempt() { setPinpointExempt(0) }

    /// True when a session row or session key covers this source. Category rules are not included.
    public func sessionMatches(_ s: BtrxIgnoreSubject) -> Bool {
        lock.lock(); defer { lock.unlock() }
        return sessionKeys.contains(s.key) || rows.contains { $0.matches(s) }
    }

    /// Src ids on session rows. Session keys have no src id and are not included.
    public func sessionSrcIds() -> Set<Int> {
        lock.lock(); defer { lock.unlock() }
        return Set(rows.compactMap(\.src).filter { $0 != 0 })
    }

    /// Drops session rows for this src id when the source is not in the bearing snapshot. Rules stay.
    /// True when a row was removed. Src id 0 removes nothing.
    @discardableResult
    public func releaseSessionMuteSrc(_ srcId: Int) -> Bool {
        if srcId == 0 { return false }
        lock.lock()
        let before = rows.count
        rows.removeAll { $0.src == srcId }
        let changed = rows.count != before
        lock.unlock()
        return changed
    }

    /// Drops session rows and session keys for this source. Category rules stay.
    /// True when a row or session key was removed.
    @discardableResult
    public func releaseSessionMute(srcId: Int, logicalId: Int, key: UInt64) -> Bool {
        lock.lock()
        let before = rows.count + sessionKeys.count
        if key != 0 { sessionKeys.remove(key) }
        let addr = String(format: "%016llx", key)
        rows.removeAll { row in
            if srcId != 0, row.src == srcId { return true }
            if key != 0, row.addr?.caseInsensitiveCompare(addr) == .orderedSame { return true }
            if logicalId != 0, row.logical == logicalId, row.src == nil || row.src == 0 { return true }
            return false
        }
        let changed = rows.count + sessionKeys.count != before
        lock.unlock()
        return changed
    }

    public struct Plan: Equatable, Sendable {
        public var hideKeys: Set<UInt64>
        public var logs: [String]
        public init(hideKeys: Set<UInt64>, logs: [String]) { self.hideKeys = hideKeys; self.logs = logs }
    }

    public struct Groups: Equatable, Sendable {
        public var rowKeys = Set<UInt64>()
        public var rowSrc = Set<Int>()
        public var rowLogical = Set<Int>()
        public var ruleKeys = Set<UInt64>()
        public var ruleSrc = Set<Int>()
        public var ruleLogical = Set<Int>()
    }

    public func hides(_ s: BtrxIgnoreSubject, focusKey: UInt64) -> Bool {
        lock.lock(); defer { lock.unlock() }
        if sessionKeys.contains(s.key) || rows.contains(where: { $0.matches(s) }) { return true }
        if s.key == focusKey { return false }
        if pinpointExempt != 0 && s.srcId == pinpointExempt { return false }
        return rules.contains { BtrxIgnoreMatch.matches(rule: $0, subject: s) }
    }

    public func plan(_ subjects: [BtrxIgnoreSubject], focusKey: UInt64) -> Plan {
        lock.lock(); defer { lock.unlock() }
        var hide = Set<UInt64>()
        var logs: [String] = []
        var skips = Set<String>()
        var freshHidden = Set<String>()
        func noteHidden(_ s: BtrxIgnoreSubject, _ by: String) {
            let token = "\(s.key)|\(by)"
            freshHidden.insert(token)
            if !loggedHidden.contains(token) { logs.append(BtrxRc33.hiddenLog(src: s.srcId, logical: s.logicalId, by: by)) }
        }
        for s in subjects {
            let rowHit = rows.first { $0.matches(s) }
            let sessionHit = sessionKeys.contains(s.key)
            let exempt = pinpointExempt != 0 && s.srcId == pinpointExempt
            let hit = rules.filter { BtrxIgnoreMatch.matches(rule: $0, subject: s) }.sorted()
            if sessionHit || rowHit != nil {
                hide.insert(s.key)
                noteHidden(s, sessionHit ? "row:session" : "row:\(rowHit!.logToken)")
                continue
            }
            if s.key == focusKey && !hit.isEmpty {
                for rule in hit {
                    let token = "\(s.key)|\(rule)"
                    skips.insert(token)
                    if !loggedSkips.contains(token) { logs.append(BtrxRc33.keepFocus(src: s.shortId, rule: rule)) }
                }
                continue
            }
            if exempt && !hit.isEmpty {
                let token = "\(s.key)|pinpoint"
                skips.insert(token)
                if !loggedSkips.contains(token) {
                    let src = s.shortId.isEmpty ? "-" : s.shortId
                    logs.append("BBIGN rule skip src=\(src) logical=\(s.logicalId) reason=pinpoint")
                }
                continue
            }
            if let rule = hit.first {
                hide.insert(s.key)
                noteHidden(s, "rule:\(rule)")
            }
        }
        loggedSkips = skips
        loggedHidden = freshHidden
        return Plan(hideKeys: hide, logs: logs)
    }

    public func groups(_ subjects: [BtrxIgnoreSubject], focusKey: UInt64) -> Groups {
        lock.lock(); defer { lock.unlock() }
        var g = Groups()
        for s in subjects {
            if sessionKeys.contains(s.key) || rows.contains(where: { $0.matches(s) }) {
                g.rowKeys.insert(s.key)
                if s.srcId != 0 { g.rowSrc.insert(s.srcId) }
                if s.logicalId != 0 { g.rowLogical.insert(s.logicalId) }
            }
            let exempt = pinpointExempt != 0 && s.srcId == pinpointExempt
            let rule = !exempt && rules.contains { BtrxIgnoreMatch.matches(rule: $0, subject: s) }
            if rule && s.key != focusKey {
                g.ruleKeys.insert(s.key)
                if s.srcId != 0 { g.ruleSrc.insert(s.srcId) }
                if s.logicalId != 0 { g.ruleLogical.insert(s.logicalId) }
            }
        }
        return g
    }

    /// Mute this source and every current rotation partner (same logical id). Session only. Returns log lines.
    /// A source with no src id and no logical id is a session key (app-side only, no STEER_MUTE).
    @discardableResult
    public func ignoreRow(_ subject: BtrxIgnoreSubject, among subjects: [BtrxIgnoreSubject]) -> [String] {
        lock.lock()
        let linked = subjects.filter { partner in
            partner.key == subject.key || (subject.logicalId != 0 && partner.logicalId == subject.logicalId)
        }
        for s in linked { addLocked(s) }
        lock.unlock()
        let candidates = linked.map { (srcId: $0.srcId, rssi: $0.rssi ?? Int.min) }
        return linked.map { s in
            BtrxRc33.rowLog(src: s.shortId, logical: s.logicalId, pod: Self.podSlot(s.srcId, candidates))
        }
    }

    /// One session mute, without rotation partners. `srcId == 0 && logicalId == 0` is a session key.
    public func muteSource(_ s: BtrxIgnoreSubject) {
        lock.lock(); addLocked(s); lock.unlock()
    }

    private func addLocked(_ s: BtrxIgnoreSubject) {
        if s.srcId == 0 && s.logicalId == 0 {
            sessionKeys.insert(s.key)
            return
        }
        let row = BtrxIgnoreRow.identity(s)
        if !rows.contains(where: { $0.matches(s) && $0.src == row.src && $0.addr == row.addr }) { rows.append(row) }
    }

    public static func podSlot(_ srcId: Int, _ candidates: [(srcId: Int, rssi: Int)]) -> Bool {
        guard srcId != 0 else { return false }
        let top = candidates.filter { $0.srcId != 0 }.sorted { a, b in
            if a.rssi != b.rssi { return a.rssi > b.rssi }
            return a.srcId < b.srcId
        }
        var seen = Set<Int>()
        var kept: [Int] = []
        for c in top where seen.insert(c.srcId).inserted { kept.append(c.srcId) }
        return kept.prefix(BtrxRc33.podMuteLimit).contains(srcId)
    }

    /// Returns the log line, or nil when the set did not change. In memory only.
    @discardableResult
    public func setRule(_ id: String, on: Bool) -> String? {
        lock.lock()
        let changed = on ? rules.insert(id).inserted : rules.remove(id) != nil
        lock.unlock()
        guard changed else { return nil }
        return on ? BtrxRc33.ruleOn(id) : BtrxRc33.ruleOff(id)
    }

    /// Build 492: "Unmute" / Focus on a session-muted source drops its rows and session keys.
    public func release(_ subjects: [BtrxIgnoreSubject]) {
        lock.lock(); defer { lock.unlock() }
        for s in subjects {
            sessionKeys.remove(s.key)
            rows.removeAll { $0.matches(s) }
        }
    }

    /// Rows, session keys, and Hide… rules. Scan entry. Nothing is written.
    @discardableResult
    public func clearAllForScan() -> Int {
        lock.lock()
        let n = rows.count + sessionKeys.count + rules.count
        rows = []
        sessionKeys = []
        rules = []
        loggedSkips = []
        loggedHidden = []
        lock.unlock()
        if defaults.object(forKey: Self.rowsKey) != nil { defaults.removeObject(forKey: Self.rowsKey) }
        if defaults.object(forKey: Self.rulesKey) != nil { defaults.removeObject(forKey: Self.rulesKey) }
        return n
    }

    /// No-op. Session mutes are not restored. The name stays so the map UI still compiles.
    @discardableResult
    public func restore() -> (rows: Int, rules: Int, log: String) {
        (0, 0, BtrxRc33.restoreLog(rows: 0, rules: 0))
    }
}

public enum BtrxRssiTrend {
    public static func note(_ samples: inout [(Int64, Int)], tUs: Int64, rssi: Int) {
        if let last = samples.last, tUs >= last.0, tUs - last.0 < 1_000_000 {
            samples[samples.count - 1] = (tUs, rssi)
        } else {
            samples.append((tUs, rssi))
        }
        if samples.count > 16 { samples.removeFirst(samples.count - 16) }
    }

    /// Latest versus the sample recorded at least 10 s earlier. No such sample is "·".
    public static func arrow(_ samples: [(Int64, Int)]) -> String {
        guard let last = samples.last else { return "·" }
        guard let prior = samples.last(where: { last.0 - $0.0 >= BtrxRc33.trendUs }) else { return "·" }
        let delta = last.1 - prior.1
        if delta >= BtrxRc33.trendDb { return "↑" }
        if delta <= -BtrxRc33.trendDb { return "↓" }
        return "→"
    }
}

/// Nearby-signals order. Frozen at the first arrange until `refresh`. Aged rows drop in place.
/// New sources are counted in `heldNewCount`, not inserted.
public final class BtrxSignalsOrder {
    private var keys: [UInt64] = []
    private var sortedAt: Int64?
    public private(set) var heldNewCount = 0
    public init() {}

    public func arrange(_ sources: [BtrxBearingSource], nowUs: Int64, holding: Bool, hidden: (BtrxBearingSource) -> Bool) -> [BtrxBearingSource] {
        _ = holding
        let pool = sources.filter { s in
            !s.superseded && !hidden(s) && BtrxFreshness.freshUs(hostNowUs: nowUs, lastHeardHostUs: s.lastHeardUs)
        }
        let ranked = Self.rank(pool, nowUs: nowUs)
        let byKey = Dictionary(ranked.map { ($0.key, $0) }, uniquingKeysWith: { a, _ in a })
        if sortedAt == nil {
            keys = ranked.map(\.key)
            sortedAt = nowUs
            heldNewCount = 0
        } else {
            let fresh = Set(byKey.keys)
            keys = keys.filter { fresh.contains($0) }
            let have = Set(keys)
            heldNewCount = ranked.reduce(0) { $0 + (have.contains($1.key) ? 0 : 1) }
        }
        return keys.compactMap { byKey[$0] }
    }

    public func reset() {
        keys = []
        sortedAt = nil
        heldNewCount = 0
    }

    public func refresh(_ sources: [BtrxBearingSource], nowUs: Int64, holding: Bool = false, hidden: @escaping (BtrxBearingSource) -> Bool) -> [BtrxBearingSource] {
        sortedAt = nil
        heldNewCount = 0
        return arrange(sources, nowUs: nowUs, holding: holding, hidden: hidden)
    }

    /// Fresh before older. Inside each group, category rank (phone first), then RSSI for fresh
    /// or last heard for older. A missing category is unknown and does not move a row.
    /// The frozen list keeps this order until Refresh.
    public static func rank(_ sources: [BtrxBearingSource], nowUs: Int64, categories: [UInt64: String] = [:]) -> [BtrxBearingSource] {
        sources.sorted { a, b in
            // RC-34: the loudest-first "current" bucket is LIVE_MS, not the old 30 s window.
            let ar = BtrxRc34.current(ageMs: BtrxRc34.ageMs(nowUs: nowUs, thenUs: a.lastHeardUs))
            let br = BtrxRc34.current(ageMs: BtrxRc34.ageMs(nowUs: nowUs, thenUs: b.lastHeardUs))
            if ar != br { return ar }
            let ca = BtrxRc477.categoryRank(categories[a.key] ?? BtrxCategory.unknown)
            let cb = BtrxRc477.categoryRank(categories[b.key] ?? BtrxCategory.unknown)
            if ca != cb { return ca < cb }
            if ar {
                let ra = a.lastRssiDbm ?? Int.min
                let rb = b.lastRssiDbm ?? Int.min
                if ra != rb { return ra > rb }
            }
            if a.lastHeardUs != b.lastHeardUs { return a.lastHeardUs > b.lastHeardUs }
            return a.key < b.key
        }
    }

    /// Strongest tag. RC-34 uses the LIVE_MS window so the list and the map marker agree.
    public static func strongestKey(_ sources: [BtrxBearingSource], nowUs: Int64) -> UInt64? {
        BtrxRc34.strongestKey(sources, nowUs: nowUs)
    }
}

public enum BtrxWhereNext {
    public static func line(_ source: BtrxBearingSource, droneLat: Double?, droneLon: Double?, yawDeg: Double?, nowUs: Int64,
                            sources: [BtrxBearingSource] = [], nowMs: Int64 = 0, lastPodFrameMs: Int64? = nil,
                            othersIgnored: Bool = false, healthAdvSum: Int? = nil, healthAgeMs: Int64? = nil,
                            podKnown: Bool = false, deskConnected: Bool = false, droneConnected: Bool = false,
                            reportsIgnored: Bool = false) -> String {
        BtrxRc34.focusLine(source, sources: sources.isEmpty ? [source] : sources, yawDeg: yawDeg, nowUs: nowUs,
                           droneLat: droneLat, droneLon: droneLon, nowMs: nowMs, lastPodFrameMs: lastPodFrameMs,
                           othersIgnored: othersIgnored, healthAdvSum: healthAdvSum, healthAgeMs: healthAgeMs,
                           podKnown: podKnown, deskConnected: deskConnected, droneConnected: droneConnected,
                           reportsIgnored: reportsIgnored)
    }

    public static func geodesic(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double) -> (bearing: Int, meters: Int) {
        let r = 6_371_000.0
        let p1 = fromLat * .pi / 180, p2 = toLat * .pi / 180
        let dp = (toLat - fromLat) * .pi / 180, dl = (toLon - fromLon) * .pi / 180
        let a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        let meters = Int((r * 2 * atan2(sqrt(a), sqrt(max(0, 1 - a)))).rounded())
        let y = sin(dl) * cos(p2)
        let x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        var deg = atan2(y, x) * 180 / .pi
        if deg < 0 { deg += 360 }
        return (Int(deg.rounded()) % 360, meters)
    }
}

/// The grey bearing chip keeps a "Bearing layer:" reason only when the fail strip is not
/// already covering that cause, and never a readiness sentence.
public enum BtrxBearingChipLine {
    public static func line(statusLine: String?, stripIds: Set<String>, readinessTexts: Set<String>) -> String? {
        guard let statusLine else { return nil }
        guard let bearing = statusLine.split(separator: "\n", omittingEmptySubsequences: false).map(String.init)
            .first(where: { $0.hasPrefix("Bearing layer:") }) else { return nil }
        if readinessTexts.contains(bearing) { return nil }
        if stripIds.contains("heading"), bearing.contains("heading") || bearing.contains("drone video") || bearing.contains("Drone Pod is on this drone") || bearing.contains("Remote ID position") {
            return nil
        }
        if !stripIds.isDisjoint(with: ["link", "desk_link", "pod_pair"]), bearing.contains("no reports") { return nil }
        if stripIds.contains("imu_roll"), bearing.contains("roll") { return nil }
        return bearing
    }
}
