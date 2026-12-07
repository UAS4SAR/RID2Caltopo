import Foundation

/// Why the Scan/Ignore chip may show nothing (RC-38). The chip itself is never disabled.
public enum BtrxScanGate {
    public enum State: String, Equatable, Sendable {
        case DESK_NOT_CONNECTED
        case NO_POD
        case POD_TOO_OLD
        case WAITING
        case READY
    }

    public static let deskNotConnected = "Desk Pod not connected"
    public static let noPod = "No Drone Pod paired"
    public static let sheetTitle = "New signals: Ignore / Scan"

    public struct Result: Equatable, Sendable {
        public let state: State
        public let hint: String?
        /// Always true. The hint explains an empty list; it does not block the toggle.
        public let enabled: Bool
        public init(state: State, hint: String?, enabled: Bool = true) {
            self.state = state
            self.hint = hint
            self.enabled = enabled
        }
    }

    public struct SheetRow: Equatable, Sendable {
        public let title: String
        public let mode: String
        public let switchLabel: String
        public let hint: String?
        public init(title: String, mode: String, switchLabel: String, hint: String?) {
            self.title = title
            self.mode = mode
            self.switchLabel = switchLabel
            self.hint = hint
        }
    }

    /// `podReporting`: a SRC_REPORT within the last 15 s (``BtrxMapStatus/dronePodReporting``).
    public static func evaluate(deskReady: Bool, paired: Bool, status: BtrxPodBuild.Status, podReporting: Bool) -> Result {
        if !deskReady { return Result(state: .DESK_NOT_CONNECTED, hint: deskNotConnected) }
        if !paired { return Result(state: .NO_POD, hint: noPod) }
        if case .OLD(let build) = status { return Result(state: .POD_TOO_OLD, hint: BtrxPodBuild.oldText(build)) }
        if case .UNKNOWN = status { return Result(state: .WAITING, hint: BtrxPodBuild.WAITING_FOR_POD) }
        if !podReporting { return Result(state: .WAITING, hint: BtrxPodBuild.WAITING_FOR_POD) }
        return Result(state: .READY, hint: nil)
    }

    public static func sheetRow(mode: BtrxListenMode, gate: Result) -> SheetRow {
        let name = mode == .scan ? "Scan" : "Ignore"
        let other = mode == .scan ? "Ignore" : "Scan"
        return SheetRow(title: sheetTitle, mode: name, switchLabel: other, hint: gate.state == .READY ? nil : gate.hint)
    }

    /// `BBUI scan_gate state=<STATE> build=<0x%04x|none> reason=<hint|->`
    public static func logLine(state: State, status: BtrxPodBuild.Status, hint: String?) -> String {
        let reason = (hint == nil || hint!.isEmpty) ? "-" : hint!
        return "BBUI scan_gate state=\(state.rawValue) build=\(BtrxPodBuild.buildToken(status)) reason=\(reason)"
    }
}
