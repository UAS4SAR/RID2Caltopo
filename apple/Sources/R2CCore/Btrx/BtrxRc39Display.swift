import Foundation

/// RC-39 map declutter. Flags start off. "Dismiss" on the dialogs hides only.
/// Proximity alerts are a separate feature.
public enum BtrxRc39Display {
    nonisolated(unsafe) public static var showAlertStack = false
    nonisolated(unsafe) public static var showBearingRays = false
    nonisolated(unsafe) public static var showStrongestHere = false
    nonisolated(unsafe) public static var showNotamWhileBtrx = false

    public static let chipIgnoring = "BTRX: Ignoring reports"
    public static let reportsIgnoredTitle = "Reports are ignored"
    public static let reportsIgnoredBody =
        "The Desk Pod and Drone Pod are connected. New reports stay off the map until you enable them."
    public static let enableReports = "Enable reports"
    public static let notNow = "Not now"
    public static let ignoreMute = "Ignore / Mute"
    public static let focus = "Focus"
    public static let cancel = "Cancel"

    public static func chipText(deskConnected: Bool, droneConnected: Bool, reportsIgnored: Bool, fallback: String) -> String {
        deskConnected && droneConnected && reportsIgnored ? chipIgnoring : fallback
    }

    public static func suppressQuietBanner(deskConnected: Bool, droneConnected: Bool, reportsIgnored: Bool) -> Bool {
        deskConnected && droneConnected && reportsIgnored
    }

    public static func signalsSummary(active: Int, ignored: Int) -> String {
        "Signals: active \(active), ignored \(ignored)"
    }

    /// Keeps `previous` order for ids still in `current`, drops vanished ids, and appends ids
    /// new in `current` at the end in `current` order. An empty `previous` is a reopen: `current` order.
    public static func frozenOrder(previous: [UInt64], current: [UInt64]) -> [UInt64] {
        if previous.isEmpty { return current }
        let live = Set(current)
        let kept = previous.filter { live.contains($0) }
        let seen = Set(kept)
        return kept + current.filter { !seen.contains($0) }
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
