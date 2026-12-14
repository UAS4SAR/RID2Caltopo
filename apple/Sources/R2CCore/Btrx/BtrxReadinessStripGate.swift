import Foundation

/// Whether the map's BTRX readiness strip and status chip may show. Hidden until a Desk Pod
/// is set up (`BtrxMapStatus.setUp`), one has been found this session, and the user has
/// accepted it (or the link is already up). The readiness report itself is unchanged.
public enum BtrxReadinessStripGate {
    /// `accepted` is ``accepted(choiceApproved:linkReady:)``.
    public static func show(setUp: Bool, detected: Bool, accepted: Bool) -> Bool {
        setUp && detected && accepted
    }

    /// Yes / a picked Desk Pod this session, or a USB debug link (no pairing prompt).
    public static func choiceApproved(choice: BtrxDeskPodChoice.State, linkKind: BtrxDeskPodModel.LinkKind) -> Bool {
        if case .approved = choice { return true }
        return linkKind == .usb
    }

    /// Link phase READY. READY paused for USB still counts as the link being up.
    public static func linkReady(phase: BtrxDeskPodModel.LinkPhase) -> Bool {
        phase == .ready || phase == .pausedForUSB
    }

    public static func accepted(choiceApproved: Bool, linkReady: Bool) -> Bool {
        choiceApproved || linkReady
    }
}

/// Identified as a BTRX Desk Pod this app session (build 483: BtrxDeskPodIdentity). Cleared with the chip session (forget).
/// READY counts: the link was connected. Scanning does not.
public struct BtrxDeskPodDetection: Sendable, Equatable {
    public private(set) var foundThisSession = false
    public init() {}

    public mutating func noteDetected() { foundThisSession = true }

    public mutating func forget() { foundThisSession = false }

    /// Bonding, connecting, configuring, or READY. A scan that has not seen a Desk Pod is not one.
    public static func connectionAttempt(_ phase: BtrxDeskPodModel.LinkPhase) -> Bool {
        switch phase {
        case .bonding, .connecting, .configuring, .ready: return true
        default: return false
        }
    }
}
