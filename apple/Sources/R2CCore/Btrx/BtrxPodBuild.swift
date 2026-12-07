import Foundation

/// Fresh evidence of the paired Drone Pod's firmware (RC-38). No clock and no radio:
/// every call takes `nowMs`. Evidence older than ``FRESH_MS`` reads ``UNKNOWN``.
/// A newer frame replaces the previous one. Nothing is kept once it is stale.
public struct BtrxPodBuild: Equatable, Sendable {
    public enum Status: Equatable, Sendable {
        case UNKNOWN
        case OLD(build: Int?)
        case OK(build: Int?)
    }

    /// Five HEALTH periods. HEALTH is every 30 s.
    public static let FRESH_MS: Int64 = 150_000
    public static let BUILD_SRC_REPORT = 0x0111

    public static let WAITING_FOR_POD = "Waiting for Drone Pod"

    public static func oldText(_ build: Int?) -> String {
        if let build {
            return String(format: "Drone Pod firmware too old (build 0x%04X). This app needs build 0x0111 or later.", build)
        }
        return "Drone Pod firmware too old (older than build 0x0111). This app needs build 0x0111 or later."
    }

    /// Desk Pod screen firmware sentence. Nil when the pod is current.
    public static func firmwareLine(_ status: Status) -> String? {
        switch status {
        case .UNKNOWN: return WAITING_FOR_POD
        case .OLD(let build): return oldText(build)
        case .OK: return nil
        }
    }

    public static func buildToken(_ status: Status) -> String {
        switch status {
        case .OK(let build), .OLD(let build):
            if let build { return String(format: "0x%04x", build) }
            return "none"
        case .UNKNOWN:
            return "none"
        }
    }

    private var evidence = Status.UNKNOWN
    private var atMs: Int64 = 0
    private var heard = false

    public init() {}

    public mutating func onHealth(build: Int, nowMs: Int64) {
        evidence = build >= Self.BUILD_SRC_REPORT ? .OK(build: build) : .OLD(build: build)
        atMs = nowMs
        heard = true
    }

    /// Only a 0x0111 pod sends these. Clears ``OLD``. Keeps a build from fresh evidence.
    public mutating func onSrcReportOrNewSignal(nowMs: Int64) {
        let kept: Int?
        switch status(nowMs: nowMs) {
        case .OK(let build), .OLD(let build): kept = build
        case .UNKNOWN: kept = nil
        }
        evidence = .OK(build: kept)
        atMs = nowMs
        heard = true
    }

    /// STEER 0x73 or DETECT2 0x78 while ``UNKNOWN`` proves an older pod. DETECT and GATTQ do not.
    /// A retired frame does not replace an ``OK`` that is still fresh.
    public mutating func onRetired(type: Int, nowMs: Int64) {
        guard type == BtrxProtocol.STEER || type == BtrxProtocol.DETECT2 else { return }
        guard case .UNKNOWN = status(nowMs: nowMs) else { return }
        evidence = .OLD(build: nil)
        atMs = nowMs
        heard = true
    }

    public mutating func reset() {
        evidence = .UNKNOWN
        atMs = 0
        heard = false
    }

    public func status(nowMs: Int64) -> Status {
        guard heard, nowMs - atMs <= Self.FRESH_MS else { return .UNKNOWN }
        return evidence
    }

    public func tooOld(nowMs: Int64) -> Bool {
        if case .OLD = status(nowMs: nowMs) { return true }
        return false
    }

    public func waiting(nowMs: Int64) -> Bool {
        if case .UNKNOWN = status(nowMs: nowMs) { return true }
        return false
    }
}
