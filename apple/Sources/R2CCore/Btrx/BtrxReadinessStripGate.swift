import Foundation

/// Whether the map's BTRX readiness strip may show. Hidden until a Desk Pod is set up
/// (`BtrxMapStatus.setUp`) and one has been found or a connection has started this session.
/// The readiness report itself is unchanged.
public enum BtrxReadinessStripGate {
    public static func show(setUp: Bool, detected: Bool) -> Bool { setUp && detected }
}

/// Found, or a connect / GATT open, this app session. Cleared with the chip session (forget).
/// READY counts: the link was connected. Scanning does not.
public struct BtrxDeskPodDetection: Sendable, Equatable {
    public private(set) var foundThisSession = false
    public init() {}

    public mutating func noteDetected() { foundThisSession = true }

    public mutating func note(phase: BtrxDeskPodModel.LinkPhase) {
        if Self.connectionAttempt(phase) { foundThisSession = true }
    }

    public mutating func forget() { foundThisSession = false }

    /// Bonding, connecting, configuring, or READY. A scan that has not seen a Desk Pod is not one.
    public static func connectionAttempt(_ phase: BtrxDeskPodModel.LinkPhase) -> Bool {
        switch phase {
        case .bonding, .connecting, .configuring, .ready: return true
        default: return false
        }
    }
}
