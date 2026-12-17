import Foundation

/// RC-39 map declutter. Declutter flags start off. The focused-source strength trail stays on.
/// "Dismiss" on the dialogs hides only. Proximity alerts are a separate feature.
public enum BtrxRc39Display {
    nonisolated(unsafe) public static var showAlertStack = false
    nonisolated(unsafe) public static var showBearingRays = false
    nonisolated(unsafe) public static var showStrongestHere = false
    nonisolated(unsafe) public static var showNotamWhileBtrx = false
    /// Strength-trail dots for the focused source. The strongest-here star stays on `showStrongestHere`.
    nonisolated(unsafe) public static var showFocusTrail = true

    /// Trail dots: the flag is on, a source is focused, and the snapshot trail is not empty.
    public static func focusTrailDrawn(focusKey: UInt64, trailCount: Int) -> Bool {
        showFocusTrail && focusKey != 0 && trailCount > 0
    }

    /// The strongest-here star and label. Independent of `showFocusTrail`.
    public static func strongestHereDrawn() -> Bool { showStrongestHere }

    public static let chipIgnoring = "BTRX: Reports muted"
    public static let reportsIgnoredTitle = "Reports are muted"
    public static let reportsIgnoredBody =
        "The Desk Pod and Drone Pod are connected. New reports stay off the map until you enable them."
    public static let enableReports = "Enable reports"
    public static let notNow = "Not now"
    public static let ignoreMute = "Ignore / Mute"
    public static let focus = "Focus"
    /// Build 492: the focused source's Focus button.
    public static let unfocus = "Unfocus"
    public static let cancel = "Cancel"
    public static let refresh = "Refresh"
    public static let dismiss = "Dismiss"
    /// Nearby row, map ellipse sheet, and new-signal card.
    public static let mute = "Mute"
    public static let submitClue = "Submit clue"
    public static let clueUnavailable = "Clue unavailable: open the map first."
    public static let sourceGone = "Source no longer heard"

    public static func chipText(deskConnected: Bool, droneConnected: Bool, reportsIgnored: Bool, fallback: String) -> String {
        deskConnected && droneConnected && reportsIgnored ? chipIgnoring : fallback
    }

    public static func suppressQuietBanner(deskConnected: Bool, droneConnected: Bool, reportsIgnored: Bool) -> Bool {
        deskConnected && droneConnected && reportsIgnored
    }

    /// Next to Refresh on Nearby Signals and the Pinpoint picker. Nil when nothing is held.
    public static func refreshHint(_ heldNew: Int) -> String? {
        heldNew > 0 ? "\(heldNew) new - tap Refresh" : nil
    }

    /// "Signals: active N, muted N".
    public static func signalsSummary(active: Int, muted: Int) -> String {
        "Signals: active \(active), muted \(muted)"
    }

    /// Session mute rows, plus session keys (sources with no src id), plus sources a Hide…
    /// rule is hiding. A focused source a rule would hide stays drawn and is not counted.
    /// `superseded` keys are skipped. `rules` is the set of Hide… ids that are on.
    public static func mutedCount(rows: Int, sessionKeys: Int, subjects: [BtrxIgnoreSubject], superseded: Set<UInt64> = [], focusKey: UInt64, rules: Set<String>) -> Int {
        let ruleHidden = subjects.reduce(into: 0) { count, s in
            if superseded.contains(s.key) || s.focus || s.key == focusKey { return }
            if rules.contains(where: { BtrxIgnoreMatch.matches(rule: $0, subject: s) }) { count += 1 }
        }
        return rows + sessionKeys + ruleHidden
    }

    /// Sources the ranker would count except the hidden test: not superseded, heard within
    /// 120 s, and either ignored or in `hiddenKeys`.
    public static func ignoredCount(_ sources: [BtrxBearingSource], hiddenKeys: Set<UInt64>, nowUs: Int64) -> Int {
        sources.reduce(into: 0) { count, s in
            if s.superseded { return }
            if nowUs < s.lastHeardUs || nowUs - s.lastHeardUs > BtrxRc33.keepUs { return }
            if s.ignored || hiddenKeys.contains(s.key) { count += 1 }
        }
    }

    /// Frozen signals-list order. An empty list adopts `current` (first open). Otherwise `merge`
    /// keeps that order, drops ids that left `current`, and does not insert.
    public struct SignalsOrder: Equatable, Sendable {
        public var keys: [UInt64]
        public init(keys: [UInt64]) { self.keys = keys }

        public func retarget(_ alias: [UInt64: UInt64]) -> SignalsOrder {
            if alias.isEmpty { return self }
            return SignalsOrder(keys: BtrxRc476.remapIds(keys, alias: alias))
        }

        public func merge(_ current: [UInt64]) -> SignalsOrder {
            if keys.isEmpty {
                var seen = Set<UInt64>()
                return SignalsOrder(keys: current.filter { seen.insert($0).inserted })
            }
            let live = Set(current)
            var seen = Set<UInt64>()
            return SignalsOrder(keys: keys.filter { live.contains($0) && seen.insert($0).inserted })
        }

        public func refresh(_ current: [UInt64]) -> SignalsOrder {
            var seen = Set<UInt64>()
            return SignalsOrder(keys: current.filter { seen.insert($0).inserted })
        }

        public func heldNew(_ current: [UInt64]) -> Int {
            if keys.isEmpty { return 0 }
            let have = Set(keys)
            var seen = Set<UInt64>()
            return current.reduce(0) { $0 + (seen.insert($1).inserted && !have.contains($1) ? 1 : 0) }
        }
    }

    /// Grey a row that left the ranked list, or that is older than the live window.
    public static func rowStale(key: UInt64, current: Set<UInt64>, ageMs: Int64) -> Bool {
        !current.contains(key) || ageMs > BtrxRc34.liveMs
    }

    /// Screen boxes of map labels, in draw order. `hit` returns the last box that contains
    /// the point (topmost / last drawn).
    public final class LabelHits: @unchecked Sendable {
        public struct Box: Equatable, Sendable {
            public var key: UInt64
            public var left: Float
            public var top: Float
            public var right: Float
            public var bottom: Float
            public init(key: UInt64, left: Float, top: Float, right: Float, bottom: Float) {
                self.key = key; self.left = left; self.top = top; self.right = right; self.bottom = bottom
            }
        }

        private let lock = NSLock()
        private var boxes: [Box] = []
        public init() {}

        public func clear() { lock.lock(); boxes.removeAll(); lock.unlock() }

        public func add(key: UInt64, left: Float, top: Float, right: Float, bottom: Float) {
            lock.lock()
            boxes.append(Box(key: key, left: left, top: top, right: right, bottom: bottom))
            lock.unlock()
        }

        public func hit(_ x: Float, _ y: Float) -> UInt64? {
            lock.lock(); defer { lock.unlock() }
            for box in boxes.reversed() {
                if x >= box.left && x <= box.right && y >= box.top && y <= box.bottom { return box.key }
            }
            return nil
        }

        /// Build 495: the label whose box, grown by `padding` on each side, contains (x, y). A point inside a
        /// box itself wins; otherwise the nearest padded box. Nil when none is within the padding.
        public func paddedHit(_ x: Float, _ y: Float, padding: Float) -> UInt64? {
            lock.lock(); defer { lock.unlock() }
            var best: UInt64?
            var bestDistance = Float.infinity
            for box in boxes.reversed() {
                guard x >= box.left - padding, x <= box.right + padding,
                      y >= box.top - padding, y <= box.bottom + padding else { continue }
                let dx = max(box.left - x, 0, x - box.right)
                let dy = max(box.top - y, 0, y - box.bottom)
                let d = (dx * dx + dy * dy).squareRoot()
                if d < bestDistance { bestDistance = d; best = box.key }
            }
            return best
        }
    }

    /// Keeps `previous` order for ids still in `current` and drops the rest. New ids wait for
    /// Refresh. An empty `previous` is a reopen: `current` order.
    public static func frozenOrder(previous: [UInt64], current: [UInt64]) -> [UInt64] {
        if previous.isEmpty { return current }
        let live = Set(current)
        var seen = Set<UInt64>()
        return previous.filter { live.contains($0) && seen.insert($0).inserted }
    }

    /// Desk link READY, a paired Drone Pod, and the caller's Scan/Ignore flag.
    public static func fromSnapshot(_ s: BtrxDeskPodModel.Snapshot, reportsIgnored: Bool) -> (desk: Bool, drone: Bool, ignored: Bool) {
        let desk = s.link.phase == .ready && !s.bluetoothPausedForUSB
        let drone = s.pairedPod != nil
        return (desk, drone, reportsIgnored)
    }

    /// Nil when this banner sentence is hidden in the ignoring state. Other sentences stay.
    public static func omitQuietBanner(_ text: String?, deskConnected: Bool, droneConnected: Bool, reportsIgnored: Bool) -> String? {
        guard let text, !text.isEmpty else { return nil }
        guard suppressQuietBanner(deskConnected: deskConnected, droneConnected: droneConnected, reportsIgnored: reportsIgnored) else {
            return text
        }
        if text.hasPrefix("No reports from the Drone Pod") { return nil }
        if text.contains("no Drone Pod reports") || text.contains("No Drone Pod reports") { return nil }
        return text
    }
}
