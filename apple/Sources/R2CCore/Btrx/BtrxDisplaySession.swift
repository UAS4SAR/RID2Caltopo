import Foundation

/// Dec 22 2026: the displayed BTRX state (sources, signal book, pinpoint, ignores, signals panel)
/// belongs to the process session, not to a view or a link.
/// - The UI's launch `.task` can run again when the app comes back to the front. Only the first
///   run in this process may initialize the display state.
/// - A transient Desk Pod link drop and reconnect to the same Desk Pod keeps the display state.
///   Only a different Desk Pod clears it here; a Drone Pod restart (pod time going backwards)
///   and an explicit user clear keep their own clears.
public enum BtrxDisplaySession {
    /// The Desk Pod start at UI launch. True only for the first call in this process.
    public static func claimDeskPodStart() -> Bool { OncePerProcess.deskPodStart.claim() }

    /// The signals-panel reset at UI launch. True only for the first call in this process.
    public static func claimPanelReset() -> Bool { OncePerProcess.panelReset.claim() }

    /// A Desk Pod finished configuring with node `connectedNode`. `previousNode` is the Desk Pod
    /// node last configured in this process (nil before the first one).
    public static func reconnectClearsDisplay(previousNode: UInt32?, connectedNode: UInt32) -> Bool {
        guard let previousNode else { return false }
        return previousNode != connectedNode
    }

    /// Testable once-per-process flag.
    public final class OncePerProcess: @unchecked Sendable {
        fileprivate static let deskPodStart = OncePerProcess()
        fileprivate static let panelReset = OncePerProcess()
        private let lock = NSLock()
        private var claimed = false
        public init() {}
        /// True only the first time.
        public func claim() -> Bool {
            lock.lock(); defer { lock.unlock() }
            if claimed { return false }
            claimed = true
            return true
        }
    }
}
