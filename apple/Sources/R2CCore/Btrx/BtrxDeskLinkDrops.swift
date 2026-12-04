import Foundation

/// Dropouts of the accepted Desk Pod during this app process. Not persisted.
/// A drop is READY leaving for any other phase, then back to READY. The first connect
/// (never READY before) is not one. Phase OFF and PAUSED_FOR_USB are intentional and
/// are not dropouts. A further phase while a drop is already open keeps the first cause.
/// The in-app Bluetooth switch and a USB pause do not reset this; Forget, Look for Desk
/// Pods, No/None, and a different Desk Pod do (the model calls ``reset()``).
public struct BtrxDeskLinkDrops: Equatable, Sendable {
    public struct Drop: Equatable, Sendable {
        public var startedMs: Int64
        public var endedMs: Int64?
        public var cause: String
        public init(startedMs: Int64, endedMs: Int64?, cause: String) {
            self.startedMs = startedMs
            self.endedMs = endedMs
            self.cause = cause
        }
    }

    public enum Event: Equatable, Sendable {
        case dropped(cause: String)
        case recovered(cause: String, durationMs: Int64, completed: Int)
    }

    /// Completed READY → down → READY drops. Separate from ``drops``, which keeps the last 20.
    public private(set) var count = 0
    /// Oldest first. The open drop, if any, is the last with `endedMs == nil`.
    public private(set) var drops: [Drop] = []

    public static let kept = 20
    /// Newest first on the Desk Pod screen.
    public static let recentShown = 5

    public init() {}

    public mutating func reset() {
        count = 0
        drops.removeAll()
    }

    /// `accepted` is a Yes this process, or the link that is leaving READY is a USB debug link.
    public mutating func onLink(previous: BtrxDeskPodModel.LinkPhase, next: BtrxDeskPodModel.LinkPhase, accepted: Bool, nowMs: Int64,
                                lastFailure: String? = nil, detail: String = "", detachReason: String? = nil) -> Event? {
        if next == .ready {
            guard let index = drops.lastIndex(where: { $0.endedMs == nil }) else { return nil }
            drops[index].endedMs = nowMs
            count += 1
            let drop = drops[index]
            return .recovered(cause: drop.cause, durationMs: (drop.endedMs ?? nowMs) - drop.startedMs, completed: count)
        }
        if drops.contains(where: { $0.endedMs == nil }) { return nil }
        guard previous == .ready, accepted, next != .off, next != .pausedForUSB else { return nil }
        let why = Self.cause(lastFailure: lastFailure, detail: detail, detachReason: detachReason)
        if drops.count >= Self.kept { drops.removeFirst() }
        drops.append(Drop(startedMs: nowMs, endedMs: nil, cause: why))
        return .dropped(cause: why)
    }

    public func summary(nowMs: Int64, zone: TimeZone = .current) -> String {
        let open = drops.last { $0.endedMs == nil }
        if count == 0, open == nil { return "No dropouts this session" }
        if let open, count == 0 {
            return "Desk Pod link down since \(BtrxDeskPodText.clockHma(open.startedMs, zone: zone)) (\(Self.durationText(nowMs - open.startedMs)) so far)"
        }
        let times = count == 1 ? "time" : "times"
        if let open {
            return "Desk Pod link dropped \(count) \(times) this session, down since \(BtrxDeskPodText.clockHma(open.startedMs, zone: zone)) (\(Self.durationText(nowMs - open.startedMs)) so far)"
        }
        guard let last = drops.last(where: { $0.endedMs != nil }) else {
            return "Desk Pod link dropped \(count) \(times) this session"
        }
        let dur = Self.durationText((last.endedMs ?? last.startedMs) - last.startedMs)
        return "Desk Pod link dropped \(count) \(times) this session, last at \(BtrxDeskPodText.clockHma(last.startedMs, zone: zone)) for \(dur)"
    }

    /// Nil when this session has no drop. Newest first, at most ``recentShown``.
    public func recentLine(nowMs: Int64, zone: TimeZone = .current) -> String? {
        guard !drops.isEmpty else { return nil }
        let items = drops.suffix(Self.recentShown).reversed().map { drop -> String in
            let clock = BtrxDeskPodText.clockHma(drop.startedMs, zone: zone)
            if let ended = drop.endedMs {
                return "\(clock) \(Self.durationText(ended - drop.startedMs)) (\(drop.cause))"
            }
            return "\(clock) ongoing (\(Self.durationText(nowMs - drop.startedMs)))"
        }
        return "Recent dropouts: " + items.joined(separator: "; ")
    }

    public static func droppedLine(_ cause: String) -> String {
        "Desk Pod link dropped (\(cause))"
    }

    public static func recoveredLine(cause: String, durationMs: Int64, completed: Int) -> String {
        "Desk Pod link recovered after \(durationText(durationMs)) (\(cause)); \(completed) drop(s) this session"
    }

    /// 0–59 s, then minutes, then hours. Seconds stop at 60 min. Negative clamps to 0 s.
    public static func durationText(_ ms: Int64) -> String {
        let sec = max(Int64(0), ms) / 1000
        if sec < 60 { return "\(sec) s" }
        if sec < 3600 {
            let minutes = sec / 60
            let seconds = sec % 60
            return seconds == 0 ? "\(minutes) min" : "\(minutes) min \(seconds) s"
        }
        let hours = sec / 3600
        let minutes = (sec % 3600) / 60
        return minutes == 0 ? "\(hours) hr" : "\(hours) hr \(minutes) min"
    }

    /// ``lastFailure``, else ``detail``, else the detach / sessionLost reason.
    public static func cause(lastFailure: String?, detail: String, detachReason: String?) -> String {
        if let lastFailure, let text = nonempty(lastFailure) { return classify(text) }
        if let text = nonempty(detail) { return classify(text) }
        return classify(detachReason ?? "")
    }

    public static func classify(_ raw: String) -> String {
        var text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        let lost = "Bluetooth link lost: "
        if text.hasPrefix(lost) {
            text = String(text.dropFirst(lost.count)).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        let lower = text.lowercased()
        if lower.contains("adapter off") || lower.contains("bluetooth is off") || lower.contains("powered off") || lower.contains("bluetooth state") {
            return "adapter off"
        }
        if lower.contains("timed out") || lower.contains("connection timed out") || lower.contains("a bluetooth operation timed out") {
            return "timeout"
        }
        if let range = lower.range(of: #"disconnected \(status \d+\)"#, options: .regularExpression) {
            return String(lower[range])
        }
        if let range = lower.range(of: #"connection failed \(status \d+\)"#, options: .regularExpression) {
            return String(lower[range])
        }
        if text.count <= 80 { return text }
        return String(text.prefix(80))
    }

    private static func nonempty(_ s: String) -> String? {
        let t = s.trimmingCharacters(in: .whitespacesAndNewlines)
        return t.isEmpty ? nil : t
    }
}
