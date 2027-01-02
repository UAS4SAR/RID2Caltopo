import Foundation

/// Ignore -> Scan clears every session mute only when listen mode actually changes.
public enum BtrxScanIgnoreClear {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var send: (@Sendable (Int, [Int]) -> Void)?

    public static func install(_ send: @escaping @Sendable (Int, [Int]) -> Void) {
        lock.lock(); self.send = send; lock.unlock()
    }

    /// `appCount` is rows + session keys + rules. `rowSrcIds` stays empty: the pod clear is op 0, not per id.
    public static func request(savedRows: Int, rowSrcIds: [Int]) {
        lock.lock(); let send = self.send; lock.unlock()
        send?(savedRows, rowSrcIds)
    }

    /// `changed` is false when setMode left the mode as it was.
    public static func shouldClear(from: BtrxListenMode, to: BtrxListenMode, changed: Bool) -> Bool {
        changed && from == .ignore && to == .scan
    }

    /// Clears rows, session keys, and Hide… rules when [shouldClear] is true, then asks the pod hook for op 0.
    /// Returns nil when this call is not a clear. `savedRows` is the cleared app-mute count; `srcIds` is empty.
    @discardableResult
    public static func take(from: BtrxListenMode, to: BtrxListenMode, changed: Bool, store: BtrxIgnoreStore) -> (savedRows: Int, srcIds: [Int])? {
        guard shouldClear(from: from, to: to, changed: changed) else { return nil }
        let n = store.clearAllForScan()
        request(savedRows: n, rowSrcIds: [])
        return (n, [])
    }
}

/// Everything the Desk Pod screen shows, and the "Pair drone pod" flow, independent of
/// CoreBluetooth so it is unit tested. Same as Android's BtrxDeskPodModel.kt; keep them
/// matching (steps, timeouts, messages). Not thread-safe: the Bluetooth link confines it
/// to its serial queue and publishes ``Snapshot`` values to the main actor.
///
/// Pairing (brief section 6): the app sends DESK_PAIR to the Desk Pod to open its window
/// (a DESK_PAIR open=1 already seen, including a backlog tap or an old-firmware button
/// tap, still counts), nod the drone pod twice (a live PAIR_REQ while the
/// window is open), the operator confirms, PAIR_CONFIRM with the nonce echoed and a
/// non-zero pod_id. PAIR_REQ is answered again if the same request repeats during
/// confirming (up to ``maxConfirmTries``; not resent while waiting for the key).
/// PAIR_ACK with a_ok 1 only stages the pairing (``PairStep.waitKey``): the stored pod
/// stays until KEY_ACK status 0 from that node. The pod sends KEY_ACK status 0 only after
/// the key is saved. The 60 s wait starts when the first PAIR_CONFIRM is sent, not when
/// PAIR_ACK arrives. b_ok is 1 when the port board was heard on the cable in the last 3 s.
/// It does not gate or fail pairing. The pod only takes PAIR_CONFIRM inside its own 60 s nod
/// window, while it repeats PAIR_REQ every 2 s; once a pod has asked, the Desk Pod's
/// window is advisory, and no PAIR_REQ for ``podRequestStaleMs`` marks the pod stale and
/// asks for another nod. Only the same pod can revive a stale candidate; a different pod
/// needs Pair drone pod again (a new DESK_PAIR open=1 goes back to the nod). A stale pod
/// ends the flow once the Desk Pod window has closed or ``podFoundMaxMs`` after it was found.
///
/// Pod traffic (HEALTH, DETECT, RSSI/SNR) counts only when live: backlog frames can be
/// minutes old. Once a pod is paired, only its LoRa sender node is accepted. Relayed
/// frames carry pod A's pod_id, so a frame is accepted when that pod_id is 0 or the
/// paired pod's id and refused otherwise. A live frame from any other node is only remembered
/// (node, last heard, last non-zero pod_id) for ``otherPodHeardMs``; it is not accepted for
/// steering, HEALTH, or IMU, and it never changes the pairing, the key, or the paired pod.
/// No live frame from the paired pod for ``pairedQuietMs`` is
/// shown too (any accepted frame counts as heard, not only HEALTH). An unconfirmed pod
/// (pod_id reset after a 10 s hold) stops transmitting.
///
/// Steering (design doc section 41): live STEER frames from the paired pod (by node,
/// pod_id 0 or the paired one, like other pod traffic) feed ``BtrxSteering``; the stream
/// view overlay shows only while the link is connected, a pod is paired and STEER keeps
/// arriving. ``muteSteeringSource()`` / ``clearSteeringMutes()`` send STEER_MUTE to that pod.
/// Nothing here ever makes a clue.
///
/// Re-pair is only started by the operator (``repairDronePod(seconds:)``): the app broadcasts
/// PAIR_OPEN (to 0xFFFFFFFF, header pod_id 0) so any pod on the channel may open its window, and
/// DESK_PAIR to the Desk Pod opens the Desk Pod's window. The operator nods the Drone Pod;
/// whichever pod sends PAIR_REQ and then KEY_ACK status 0 becomes the remembered pod.
/// Until that KEY_ACK the remembered pod and its key stay as they were. The app never sends
/// PAIR_OPEN or starts pairing on its own (connect, tick, a silent pod, a different pod's
/// HEALTH, a pod_id mismatch). A new key is made only when a pairing completes.
///
/// The Desk Pod is the source of truth for which Drone Pod is paired (RC-24b). The persisted
/// pod is a hint (saved ignores, and dev_a/dev_b when the node and pod id match). While no pod
/// is paired, pairing is idle, and Forget/Replace has not suppressed adoption for this link
/// session, the app adopts one pod from the latest POD_KEYS table (state 0 or 1, heard most
/// recently, non-zero pod_id). No nod, PAIR_CONFIRM, or other frame is sent for that. With no
/// POD_KEYS on this link, exactly one confirmed HEALTH in the last ``otherPodHeardMs`` is
/// adopted instead; a later table takes over. Adoption never replaces a pod already set.
/// A pod that has been listed in state 0 or 1 is cleared when a later table omits it. A pod
/// never listed (legacy key, or just committed by KEY_ACK) is not cleared by absence. Forget
/// and Replace suppress adoption until the link session ends, a pairing commits, or
/// "Look for Desk Pods". KEY_RESET is retired and is never sent. Same as Android.
///
/// Own aircraft (saved) (firmware 0x0106): STEER_MUTE op 3 / 4 by src_id puts the address on
/// (takes it off) the pod's saved ignore list; FILTER_ACK answers. `savedIgnores` is this app's
/// record of what the pod took (per paired pod, persisted by the caller). Same as Android.
///
/// IMU calibration (design doc section 29.3, firmware 0x0102): ``BtrxImuCal`` runs the flow;
/// IMU_CAL goes to the paired pod's node like STEER_MUTE, and only that pod's live
/// IMU_CAL_ACK (same filter as other pod traffic) answers it. STEER bit 6 feeds "Calibrated".
public final class BtrxDeskPodModel {
    public let sessionIgnore = BtrxSessionIgnoreSync()
    public enum LinkKind: Sendable { case none, bluetooth, usb }
    public enum LinkPhase: Sendable { case off, unavailable, noPermission, scanning, bonding, connecting, configuring, ready, retryWait, awaitingChoice, declined, pausedForUSB }

    public struct LinkStatus: Sendable, Equatable {
        public var kind: LinkKind = .none
        public var phase: LinkPhase = .off
        public var detail = ""
        public var deviceName: String?
        /// Bluetooth: connect attempts that failed in a row (0 once a session reaches READY).
        public var failedAttempts = 0
        /// Bluetooth: why the latest of those attempts failed, e.g. "connection failed (status 147)".
        public var lastFailure: String?
        public init(kind: LinkKind = .none, phase: LinkPhase = .off, detail: String = "", deviceName: String? = nil,
                    failedAttempts: Int = 0, lastFailure: String? = nil) {
            self.kind = kind; self.phase = phase; self.detail = detail; self.deviceName = deviceName
            self.failedAttempts = failedAttempts; self.lastFailure = lastFailure
        }
    }

    public struct PairedPod: Sendable, Equatable, Codable {
        public let node: UInt32, podId: UInt32, devA: UInt32, devB: UInt32
        public init(node: UInt32, podId: UInt32, devA: UInt32, devB: UInt32) { self.node = node; self.podId = podId; self.devA = devA; self.devB = devB }
    }

    public enum PairStep: Sendable { case idle, openWindow, waitNod, podFound, confirming, waitKey, paired, failed, cancelled }
    public static let activeSteps: Set<PairStep> = [.openWindow, .waitNod, .podFound, .confirming, .waitKey]

    /// Android `PairStep` names, used only in `pairing:` debug lines.
    private static func pairingLogStep(_ step: PairStep) -> String {
        switch step {
        case .idle: return "IDLE"
        case .openWindow: return "OPEN_WINDOW"
        case .waitNod: return "WAIT_NOD"
        case .podFound: return "POD_FOUND"
        case .confirming: return "CONFIRMING"
        case .waitKey: return "WAIT_KEY"
        case .paired: return "PAIRED"
        case .failed: return "FAILED"
        case .cancelled: return "CANCELLED"
        }
    }

    public struct Candidate: Sendable, Equatable {
        public let node: UInt32, assignedPodId: UInt32, devA: UInt32, devB: UInt32, buildA: Int, buildB: Int
        public let imuOk: Int, roleA: Int, roleB: Int
        public var nonceHex: String, rssi: Int, snr: Float
        /// Arrival of the latest PAIR_REQ from this pod (they repeat every 2 s inside its nod window).
        public var lastRequestMs: Int64 = 0
        /// Arrival of the PAIR_REQ that made this the candidate.
        public var foundMs: Int64 = 0

        public var warnings: [String] {
            var w: [String] = []
            if devB == 0 || roleB != BtrxProtocol.rolePort { w.append("The port board did not answer; check the cable between the boards. It can still pair but cannot nod again.") }
            if imuOk == 0 { w.append("The Drone Pod's motion sensor is not OK.") }
            return w
        }
    }

    public struct Pairing: Sendable, Equatable {
        public var step: PairStep = .idle
        public var message = ""
        public var failedAt: PairStep?
        public var windowSecondsLeft = 0
        public var candidate: Candidate?
        public var aOk: Int?
        public var bOk: Int?
        public var ackFlags: Int?
        public var confirmTries = 0
        /// The pod stopped repeating PAIR_REQ: its own window has probably closed. Nod again.
        public var podStale = false
        /// "Re-pair Drone Pod": a failure leaves the remembered pod as it was until a new one is confirmed.
        public var repair = false
        public init() {}
    }

    /// A STEER_MUTE op 3 / 4 waiting for its FILTER_ACK. Up to `maxPendingFilters` may wait (one
    /// per src_id); an 8-byte FILTER_ACK (0x0107) is matched by its echoed src_id, a 6-byte one
    /// (0x0106) to the oldest waiting request of that op. Same as Android.
    public struct PendingFilter: Sendable, Equatable {
        public let op: Int, srcId: Int, sentMs: Int64
    }

    public struct HealthReading: Sendable, Equatable {
        public let node: UInt32, arrivalMs: Int64, rxRssi: Int, rxSnr: Float, health: BtrxProtocol.Health
    }

    /// A Drone Pod that is not the paired one, heard on the channel.
    /// `podId` is the last non-zero frame header pod_id seen for `node`, or 0 when none has arrived.
    public struct HeardPod: Sendable, Equatable {
        public let node: UInt32
        public let lastHeardMs: Int64
        public let podId: UInt32
    }

    public struct Snapshot: Sendable, Equatable {
        public var nowMs: Int64 = 0
        public var link = LinkStatus()
        /// This app session's Desk Pod choice. Not persisted. Nil approval until the user answers.
        public var deskPodChoice = BtrxDeskPodChoice.State.notAsked
        /// Dropouts of the accepted Desk Pod this process. Not persisted. Empty after a new choice.
        public var deskLinkDrops = BtrxDeskLinkDrops()
        public var bluetoothPausedForUSB = false
        public var localNode: UInt32?
        public var role: BtrxProtocol.RoleReport?
        public var dronePodHealth: HealthReading?
        /// HEALTH flags bit 7 (build 0x010F): a Drone Pod has an open PAIR_OPEN nod window.
        public var dronePodWaitingForNod = false
        /// Other pods still on the air (last live frame within `otherPodHeardMs`; not the paired one).
        public var otherPodNodes = 0
        /// Arrival of the latest live frame accepted from the paired node this session; 0 if none.
        public var lastPairedHeardMs: Int64 = 0
        /// Other Drone Pods still on the air, most recently heard first.
        public var heardOtherPods: [HeardPod] = []
        public var detectsLastMinute = 0
        public var lastDetectMs: Int64?
        public var lastPacketRssi: Int?
        public var lastPacketSnr: Float?
        public var liveCounts: [String: Int] = [:]
        public var backlogCounts: [String: Int] = [:]
        public var windowOpen = false
        public var windowSecondsLeft = 0
        public var windowFromBacklog = false
        public var pairing = Pairing()
        /// HEALTH flags bit 4 while ``PairStep.waitKey``: the candidate has staged the pairing. Not adopted.
        public var dronePodStaged = false
        public var pairedPod: PairedPod?
        /// Live frames from the paired node carrying an unexpected non-zero pod_id (refused).
        public var pairedPodIdMismatches = 0
        public var lastMismatchPodId: UInt32?
        /// Paired, connected, and no live frame from the paired pod for over ``pairedQuietMs``.
        public var pairedPodQuiet = false
        /// The stream-view steering overlay, or nil when it must not show.
        public var steerOverlay: BtrxSteering.View?
        /// The latest STEER whatever the link state, for the Desk Pod screen's bench line.
        public var lastSteer: BtrxSteering.View?
        /// Debug: roll correction of the steering hint (off until the bench roll check).
        public var steeringRollCorrection = BtrxSteering.rollCorrectionDefault
        /// The Drone Pod IMU calibration flow (Desk Pod screen).
        public var imuCal: BtrxImuCal.View?
        /// phone_lost from the Desk Pod's own HEALTH (build 0x0104); nil before one or on older builds.
        public var deskPhoneLost: UInt32?
        /// This session: packets dropped before btrx decoding, encrypted for another channel.
        public var droppedEncrypted = 0
        /// This session: packets dropped before btrx decoding, another port (not 256).
        public var droppedOtherPort = 0
        /// The Desk Pod's own HEALTH fields from build 0x0106 (reset reason etc.), or nil.
        public var deskHealthExt: BtrxProtocol.HealthExt?
        /// The Desk Pod's own HEALTH supply fields (build 0x010B), or nil.
        public var deskHealthPower: BtrxProtocol.HealthPower?
        /// The Desk Pod's own HEALTH status flags, or nil before one arrives.
        public var deskHealthFlags: Int?
        /// Paired pod build 0x0106+: "Own aircraft (saved)" is offered; else the local toggle only.
        public var savedIgnoreSupported = false
        /// Latest paired-pod HEALTH exclude_flags bit 0x10: the pod learned an own aircraft this boot.
        public var podLearnedOwnAircraft = false
        /// src ids the paired pod confirmed on its saved ignore list (FILTER_ACK ok=1).
        public var savedIgnores: [Int] = []
        /// Src ids MUTE_ACK has confirmed the pod is holding. A sent mute is not in this set until the ack.
        public var podAckedMutes: Set<Int> = []
        /// Op 3 / 4 requests waiting for FILTER_ACK, oldest first.
        public var filterPending: [PendingFilter] = []
        /// The latest saved-ignore result, for the BTRX pane.
        public var filterMessage: String?
        /// A failed ignore the user has not dismissed. Separate from ``filterMessage``.
        public var ignoreWarning: String?
        /// The Active Bluetooth scanning setting (default on). Separate from ``podScanMode``.
        public var activeScanRequested = true
        /// HEALTH of the paired Drone Pod only. Unknown until a HEALTH with both fields arrives.
        public var podScanMode = BtrxScanMode.UNKNOWN
        /// A failed scanning change the user has not dismissed. Separate from ``ignoreWarning``.
        public var scanWarning: String?
        /// Link health line for the scanning switch.
        public var scanStatusText = BtrxScan.modeUnknown
        /// "Ignore all except this" on the pod (Nov 17): progress and what it added, or nil.
        public var ignoreAll: IgnoreAllStatus?
        /// Entries on the pod's saved ignore list, from the latest FILTER_ACK (nil = none seen yet).
        public var podListStored: Int?
        /// DESK_PAIR source of the latest open (1 button, 2 phone/USB, 3 PAIR_OPEN).
        public var deskWindowSource = 0
        /// Desk Pod button confirmation (build 0x0108): the Confirm/Cancel panel, or nil.
        public var buttonConfirm: BtrxButtonConfirm.View?
        /// The latest button result while it is shown on the map (non-blocking), or nil.
        public var buttonNotice: BtrxButtonConfirm.Notice?
        /// The latest button result, kept for the Desk Pod pane.
        public var buttonLastNotice: BtrxButtonConfirm.Notice?
        public var buttonConfirmLink: ButtonConfirmLink = .noLink
        /// When the Desk Pod reported a factory reset from its button (it comes back unpaired), until a pairing completes.
        public var deskResetAtMs: Int64?
        /// Newest STEER roll/pitch for the link-health line. Nil before the first STEER.
        public var podRollDeg: Double?
        public var podPitchDeg: Double?
        public var podAttitudeAgeS: Int?
        /// SRC_REPORT counters for this link. Shown once a report has arrived.
        public var sawSrcReport = false
        public var srcUnsent = 0
        public var srcLost = 0
        public var srcMissed = 0
        public var readDeviceInfo = true
        public var includePrivateAddresses = false
        /// The last session ended with the Desk Pod silent (Nov 17), and no session has started since.
        public var deskSilent = false
        /// Why that session ended.
        public var deskSilentReason: String?
        /// The Desk Pod's power was fine just before that session ended (link drop, not power).
        public var deskSilentPowerOk = false
        /// "Desk Pod restarted (power-on)" while fresh (the map chip), else nil.
        public var deskRestartNotice: String?
        /// Desk Pod build: ROLE_REPORT when it is a Desk Pod, else its own HEALTH. Nil before either.
        public var deskBuild: Int?
        /// Port build from the paired starboard HEALTH bytes 70-71. Nil before a 72-byte HEALTH. 0 means unknown.
        /// A connect-backlog HEALTH supplies this until a live HEALTH replaces it.
        public var portBuild: Int?
        /// Starboard HEALTH byte 29. A connect-backlog HEALTH supplies this until a live HEALTH replaces it.
        public var starboardScanning: Int?
        /// Desk Pod HEALTH byte 29. Nil before a Desk Pod HEALTH this link session.
        public var deskScanning: Int?
        /// Desk Pod HEALTH build only (not ROLE_REPORT). Nil before one arrives this link session.
        public var deskHealthBuildOnly: Int?
        /// Arrival of the Desk Pod's own HEALTH, for the update's rejoin check.
        public var deskHealthAtMs: Int64 = 0
        /// The latest restart after a link drop, kept for the Desk Pod screen.
        public var deskRestart: BtrxDeskPodPower.Restart?
        /// The Desk Pod's own standard DeviceMetrics, when it sent any.
        public var deskDeviceMetrics: MeshtasticPhoneAPI.DeviceMetrics?
        public var deskDeviceMetricsAtMs: Int64?
        /// Drone Pod mute sync warnings (RC-30), also on the map status line.
        public var podMuteWarnings: [String] = []
        /// Pre-flight readiness (RC-31). Recomputed in ``snapshot()`` about once a second.
        public var readiness = BtrxReadiness.evaluate(BtrxReadiness.Input())
        /// Paired Drone Pod firmware evidence (RC-38). ``UNKNOWN`` until a fresh frame.
        public var podBuild = BtrxPodBuild.Status.UNKNOWN
        /// Build passed to UI gates: a known build only while ``podBuild`` is ``OK`` or ``OLD``.
        public var gateDroneBuild: Int? = nil
        public var podBuildTooOld = false
        public var scanGate = BtrxScanGate.Result(state: .DESK_NOT_CONNECTED, hint: BtrxScanGate.deskNotConnected)
        public init() {}
        /// An op 3 / 4 for `srcId` is waiting for its FILTER_ACK.
        public func filterPendingFor(_ srcId: Int) -> Bool { filterPending.contains { $0.srcId == srcId } }
        /// What opened the Desk Pod's current window (DESK_PAIR source), 0 when closed.
        public var windowSource: Int { windowOpen ? deskWindowSource : 0 }
        public var roleSupported: Bool { role.map { BtrxProtocol.buildSupported($0.buildHash) } ?? false }
        /// The "Pair the Drone Pod that's on the air" button: the paired pod is quiet, another
        /// pod is on the air, and pairing is not already in a step. Tapping it only opens the
        /// existing Re-pair confirmation; a frame never starts pairing.
        public var canPairHeardPod: Bool {
            pairedPodQuiet && !heardOtherPods.isEmpty && !BtrxDeskPodModel.activeSteps.contains(pairing.step)
        }
    }

    /// How long "Pair drone pod" waits for the Desk Pod to report its window open.
    public static let windowOpenWaitMs: Int64 = 20_000
    public static let ackTimeoutMs: Int64 = 30_000
    /// KEY_ACK status 0 must arrive within this long of the first PAIR_CONFIRM.
    public static let keyWaitMs: Int64 = 60_000
    public static let maxConfirmTries = 8
    public static let detectWindowMs: Int64 = 60_000
    /// PAIR_REQ repeats every 2 s while the pod's own window is open.
    public static let podRequestStaleMs: Int64 = 7_000
    /// A stale candidate ends the flow this long after it was found, even with the window open.
    public static let podFoundMaxMs: Int64 = 120_000
    /// No live frame from the paired pod for this long: the paired pod is quiet.
    public static let pairedQuietMs: Int64 = 120_000
    /// Another Drone Pod stays on the air this long after its last live frame.
    /// Same window as `pairedQuietMs`: HEALTH is about every 60 s, so a HEALTH-only pod
    /// still counts, and the window matches the quiet threshold already shown.
    public static let otherPodHeardMs: Int64 = 120_000
    public static let mismatchLogEvery = 50
    /// Re-pair: the Desk Pod answers DESK_PAIR at once; a manual tap also counts until then.
    public static let repairWindowWaitMs: Int64 = 30_000
    public static let filterAckTimeoutMs: Int64 = 10_000
    /// SCAN_CFG with no SCAN_CFG_ACK: one retry, then the warning.
    public static let scanAckTimeoutMs: Int64 = 10_000
    /// Op 3 / 4 requests that may wait for FILTER_ACK at once (one per src_id).
    public static let maxPendingFilters = 4
    /// Saved ignore list (BTRX_FILTER_MAX) is 32, separate from the RAM mute table.
    public static let BTRX_FILTER_MAX = 32
    public static let filterListMax = BTRX_FILTER_MAX
    public static let repairKept = "The Drone Pod stays paired as it was."
    public static let repairNotPaired = "No Drone Pod is paired. Use Pair drone pod."
    public static let repairOpening = "Opening the pairing windows on the Desk Pod and the Drone Pod…"
    public static let openingWindowMessage = "Opening the Desk Pod's pairing window."
    public static let windowDidNotOpenMessage = "The Desk Pod did not open its pairing window. Try again."
    public static let waitNodClosedEarlyMessage = "The Desk Pod closed its pairing window before a Drone Pod asked to pair. Tap Pair drone pod, then nod the drone pod again."
    public static let staleEndedMessage = "The Drone Pod stopped asking to pair and its pairing window is over. Tap Pair drone pod and nod the drone pod twice again."
    public static var noPairAckMessage: String {
        "No PAIR_ACK from the Drone Pod within \(ackTimeoutMs / 1000) s. Try Pair drone pod again."
    }
    public static let staleMessage = "The Drone Pod stopped asking to pair; its own pairing window has probably closed. Nod the drone pod twice again, then confirm."

    private let log: BtrxLogger
    private let clock: () -> Int64
    private let onPaired: (PairedPod) -> Void
    private let onSavedIgnores: ([Int]) -> Void
    /// The Desk Pod dropped the paired pod from its table. Same persistence as Forget (UserDefaults).
    private let onForgotten: () -> Void
    private let onActiveScanChanged: (Bool) -> Void
    private weak var sender: BtrxFrameSender?
    private var link = LinkStatus()
    private var choice = BtrxDeskPodChoice.State.notAsked
    private var deskLinkDrops = BtrxDeskLinkDrops()
    /// ``detach`` reason, consumed by the next ``setLink`` when the status itself has no failure text.
    private var pendingDetachReason: String?
    private var pausedForUSB = false
    private var localNode: UInt32?
    /// Latest POD_KEYS: node → channel for entries in state 0 or 1 (ch 0 included). Replaced whole on each table.
    private var podChannels: [UInt32: Int] = [:]
    private var role: BtrxProtocol.RoleReport?
    private var window = BtrxDeskWindow()
    private var pairing = Pairing()
    private var stepDeadlineMs: Int64 = 0
    /// When the first PAIR_CONFIRM of this attempt was sent. Repeats do not change it. 0 = none yet.
    private var confirmAtMs: Int64 = 0
    private var pairedPod: PairedPod?
    /// Persisted pod plus saved-ignore ids. Not ``pairedPod``: IMU, steering, and Re-pair ignore it
    /// until adoption or a committed pairing of that node.
    private struct PairedHint {
        var pod: PairedPod
        var savedIgnoreIds: Set<Int>
    }
    private var pairedHint: PairedHint?
    /// Desk Pod ``localNode`` at adoption or at ``commitPairing``. A different Desk Pod clears the pod.
    private var pairedVia: UInt32?
    /// Nodes listed in a POD_KEYS table at state 0 or 1 while they were the paired pod. Reset for a
    /// node when that pod is committed again (the next table confirms it). Kept across a link drop
    /// so the first table after reconnect can clear a pod the Desk Pod dropped while the link was down.
    private var seenInTable: Set<UInt32> = []
    /// Adopted from confirmed HEALTH because this link had no POD_KEYS yet. The next table may replace it.
    private var pairedFromFallback = false
    /// That fallback was the saved hint. Chooses the POD_KEYS clear sentence.
    private var pairedFromHint = false
    /// Forget / Replace: do not adopt again until the link session ends, a pairing commits, or Look for Desk Pods.
    private var adoptionSuppressed = false
    /// A live POD_KEYS table has been parsed on this link. Until then the confirmed-HEALTH fallback may adopt.
    private var podKeysReceived = false
    /// Any live POD_KEYS (including an empty table) has been parsed. A connect-backlog reply does not count.
    private var livePodKeysApplied = false
    /// A table arrived during a user pairing. Applied once that pairing is no longer in an active step.
    private var pendingTableRecheck = false
    /// Last live non-backlog frame from a pod node: last non-zero header pod_id and when it arrived.
    private var podHeard: [UInt32: PodHeard] = [:]
    /// Confirmed HEALTH (confirmed == 1, non-zero pod_id), cleared when the link session ends.
    private var confirmedHealth: [UInt32: PodHeard] = [:]
    private struct PodHeard {
        var podId: UInt32
        var lastHeardMs: Int64
    }
    /// Arrival of the latest live frame accepted from the stored paired node this session; 0 = none.
    private var lastPairedHeardMs: Int64 = 0
    private var lastHealth: HealthReading?
    /// Port build and starboard scanning from a paired starboard HEALTH in the connect backlog.
    private var backlogPortBuild: Int?
    private var backlogStarboardScanning: Int?
    private let cable = BtrxRc476.Cable()
    /// HEALTH flags bit 7 seen on a live pod that is not the remembered one, during an active pairing.
    private var peekedWaitNod = false
    /// HEALTH flags bit 4 seen on the candidate node while it is not the remembered pod, during waitKey.
    private var peekedStaged = false
    private var deskPhoneLost: UInt32?
    private var deskHealthExt: BtrxProtocol.HealthExt?
    private var deskHealthPower: BtrxProtocol.HealthPower?
    private var deskHealthFlags: Int?
    private var savedIgnores = Set<Int>()
    private var pendingFilters: [PendingFilter] = []
    private var filterMessage: String?
    private var ignoreWarning: String?
    private var ignoreWarningKind = BtrxIgnoreWarning.KIND_NONE
    private var ignoreWarningSrc = 0
    /// Active Bluetooth scanning. Default on. Persisted by ``onActiveScanChanged``.
    private var activeScanRequested: Bool
    private var podScanMode = BtrxScanMode.UNKNOWN
    private var scanWarning: String?
    private enum ScanPhase { case idle, waitLink, waitAck, waitHealth }
    private var scanPhase = ScanPhase.idle
    private var scanSentAt: Int64 = 0
    private var scanAckRetries = 0
    /// The authoritative HEALTH already disagreed once; the next disagreement warns.
    private var scanHealthResend = false
    /// The send now waiting for an ack is the one HEALTH mismatch resend (a retry of it counts too).
    private var scanAwaitingMismatchAck = false

    // "Ignore all except this" (Nov 17): op 3 for many src_ids, paced by maxPendingFilters. Same as Android.
    private var bulkQueue: [(op: Int, srcId: Int)] = []   // not sent yet
    private var bulkSent: [Int: Int] = [:]                // srcId -> op, sent, waiting for FILTER_ACK
    private var bulkSaved: [Int] = []                     // src_ids this action got onto the pod; Restore removes only these
    private var bulkRefused = 0
    private var bulkOverLimit = 0
    private var bulkRemoved = 0
    private var bulkRestoring = false
    private var bulkActive = false
    private var podListStored: Int?
    /// Ignore -> Scan asked for STEER_MUTE op 0 before the link could send it.
    private var scanMuteResetPending = false
    private struct MuteReset {
        var trigger: String
        var podTMs: Int64?
        var prevTMs: Int64?
        var podMute: Int
        var held: Int
    }
    /// Reconnect or pod restart asked for op 0 before the link could send it.
    private var sessionResetPending: MuteReset?
    private var lastPodMuteCount = 0
    private var muteResetAtMs: Int64?
    /// The Desk Pod's own latest live HEALTH this session: uptime_s and arrival (logged when the link drops).
    private var deskUptimeS: UInt32?
    private var deskHealthAtMs: Int64 = 0
    private var droppedEncrypted = 0
    private var droppedOtherPort = 0
    /// Node id -> last live frame from a Drone Pod that is not the paired one. Expired entries stay until cleared, so a later frame can keep the last non-zero pod_id.
    private var otherPods: [UInt32: HeardPod] = [:]
    private var detectTimes: [Int64] = []
    private var lastDetectMs: Int64?
    private var lastRssi: Int?
    private var lastSnr: Float?
    private var liveCounts: [String: Int] = [:]
    private var backlogCounts: [String: Int] = [:]
    private var podIdMismatches = 0
    private var lastMismatchPodId: UInt32?
    /// Start of the current wait for the paired pod's HEALTH (session start, pairing, restore).
    private var quietWatchSinceMs: Int64 = 0
    private let steering = BtrxSteering()
    /// Used only when the bearing layer is not the owner of the steering target.
    private let steerTarget = BtrxSrcTarget()
    /// Last ATT_OK attitude, used when this model builds the steering sample itself.
    private let attitudeHold = BtrxAttitudeHold()
    /// The bearing layer picks the target and feeds it through ``onSrcSample``.
    public var enginePicksTarget = false
    /// STEER_MUTE op 3 went out for own aircraft. The bearing layer records the src id.
    public var onOwnOp3: ((Int) -> Void)?
    private let muteAcks = BtrxMuteAckTrack()
    private var retiredLogged = Set<Int>()
    private var sawSrcReport = false
    private var srcUnsent = 0
    private var srcLost = 0
    private var srcMissed = 0
    private var prevLost: Int?
    private var lastSrcTMs: Int64?
    private var lastSrcRseq: Int?
    private var readDeviceInfo = true
    private var includePrivateAddresses = false
    private var gattqSentAt: Int64 = 0
    private var gattqUptime: UInt32?
    private let gattqProtect = BtrxGattqProtect()
    private var podBuild = BtrxPodBuild()
    /// Last HEALTH build from each node this link session, including connect backlog.
    private var healthBuildByNode: [UInt32: (build: Int, atMs: Int64)] = [:]
    /// The Desk Pod link reached READY at least once this process.
    private var deskLinkWasReady = false
    private var lastScanLog: String?
    /// Scan / Ignore for this process. The map chip uses the same session.
    public private(set) var listenMode = BtrxListenMode.ignore
    private var mutePlanner = BtrxPodMutePlanner()
    private var ownIgnore = BtrxOwnIgnore()
    /// FILTER_ACK ok=1 for an automatic op 3. The layer answers that source as own aircraft.
    public var onOwnSaved: ((Int) -> Void)?
    private var podMuteWarnings: [String] = []
    private var dronePodUptimeS: UInt32?
    private let imuCal = BtrxImuCal()
    private lazy var buttonConfirm = BtrxButtonConfirm(log: log)
    /// The panel host is on screen (app in front); set by the UI.
    private var buttonPanelAvailable = false
    /// The Desk Pod's build from its own HEALTH, when no ROLE_REPORT gave it.
    private var deskHealthBuild: Int?
    /// HEALTH byte 29 from the Desk Pod's own HEALTH. Cleared with the link session.
    private var deskScanningNow: Int?
    /// Desk Pod HEALTH LoRa of the last packet that board heard. 0 = none yet.
    private var deskLoraRssi: Int?
    private var deskLoraSnr: Int?
    /// When the current pod was paired or adopted. Nil while unpaired. Grace starts here.
    private var pairedAtMs: Int64?
    /// Latest paired-pod STEER, including when the IMU is not ok (``BtrxImuCal`` ignores that case).
    private var lastSteerAtMs: Int64?
    private var lastSteerImuOk: Bool?
    private var lastSteerImuCal: Bool?
    /// Latest chosen-target SRC_REPORT record age, ms. Nil when that report had no target record.
    private var lastSteerRecAgeMs: Int64?
    /// Latest chosen-target record time minus attitude sample time, ms.
    private var lastSteerAttGapMs: Int64?
    /// Last accepted SCAN_CFG_ACK: true active, false passive, nil until one is accepted.
    private var scanAckedActive: Bool?
    private var lastReadiness: BtrxReadiness.Report?
    private var imuHold = BtrxImuDropoutHold.State()
    private var mountAck: BtrxTimedFlag?
    private var mountHealth: BtrxTimedFlag?
    private var mountSteer: BtrxTimedFlag?
    private var compassAck: BtrxTimedFlag?
    private var compassHealth: BtrxTimedFlag?
    private let compassTrust = BtrxCompassTrust()
    private var lastSteerRollX2: Int?
    private var lastSteerPitchX2: Int?
    private var uiGates: [String: BtrxUiGate] = [:]
    private var deskResetAtMs: Int64?
    private let power = BtrxDeskPodPower()

    /// Whether this app keeps the Desk Pod asking before its button acts (the keepalive). Same as Android.
    public enum ButtonConfirmLink: Sendable, Equatable {
        /// Keepalive every 5 s: the Desk Pod asks here first.
        case on
        /// No ready link to the Desk Pod.
        case noLink
        /// The Desk Pod reports a build before 0x0108 (or none yet): its button acts at once.
        case oldFirmware
        /// The app is not in front, so it cannot show the panel: the button acts at once.
        case notInFront
    }

    public init(log: BtrxLogger, clock: @escaping () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }, onPaired: @escaping (PairedPod) -> Void = { _ in },
                onSavedIgnores: @escaping ([Int]) -> Void = { _ in }, onForgotten: @escaping () -> Void = {},
                activeScan: Bool = true, onActiveScanChanged: @escaping (Bool) -> Void = { _ in }) {
        self.log = log
        self.clock = clock
        self.onPaired = onPaired
        self.onSavedIgnores = onSavedIgnores
        self.onForgotten = onForgotten
        self.activeScanRequested = activeScan
        self.onActiveScanChanged = onActiveScanChanged
    }

    // MARK: link

    /// The scan's Desk Pods. Asks once per session; an answer already given is left as it is.
    public func offerDeskPodChoice(seen: [BtrxDeskPodChoice.Seen], rememberedAddress: String?) {
        let prompt = BtrxDeskPodChoice.makePrompt(seen: seen, rememberedAddress: rememberedAddress, nowMs: clock())
        choice = BtrxDeskPodChoice.offer(choice, prompt)
    }

    /// Yes, No/None, or a picked address. The approved address when this answer approves one.
    public func answerDeskPodChoice(_ answer: BtrxDeskPodChoice.Answer) -> String? {
        let before = choice
        choice = BtrxDeskPodChoice.answered(choice, answer)
        if case .declined = choice, choice != before { deskLinkDrops.reset() }
        if case .approved(let id) = choice, case .approved(let previous) = before, id != previous {
            deskLinkDrops.reset()
        }
        switch answer {
        case .yes, .pick:
            if case .approved(let id) = choice { return id }
            return nil
        case .no:
            return nil
        }
    }

    public func deskPodChoiceNow() -> BtrxDeskPodChoice.State { choice }

    /// Look for Desk Pods or Forget Desk Pod. Not the Bluetooth link switch: that stops the
    /// radio and leaves this choice, so the same Desk Pod reconnects without a prompt.
    public func resetDeskPodChoice() {
        choice = BtrxDeskPodChoice.reset(choice)
        deskLinkDrops.reset()
    }

    public func setLink(_ status: LinkStatus, bluetoothPausedForUSB: Bool = false) {
        let previous = link
        let detachReason = pendingDetachReason
        pendingDetachReason = nil
        link = status
        pausedForUSB = bluetoothPausedForUSB
        if status.phase == .ready { deskLinkWasReady = true }
        if previous.phase == .ready && status.phase != .ready {
            endTargetedQueryOnDisconnect()
            podBuild.reset()
            healthBuildByNode.removeAll(); healthReadingByNode.removeAll()
            endPinpointTemp(BtrxPodMuteSync.reasonDisconnect)
            scanLinkLost()
        }
        if previous.phase != .ready && status.phase == .ready {
            let had = pairedPod
            scanLinkReady()
            considerAdoption()
            if had != nil && pairedPod != nil { resendGattq() }
        }
        let accepted = deskPodAccepted(previous)
        guard let event = deskLinkDrops.onLink(
            previous: previous.phase, next: status.phase, accepted: accepted, nowMs: clock(),
            lastFailure: status.lastFailure, detail: status.detail, detachReason: detachReason) else { return }
        switch event {
        case .dropped(let cause):
            log.debug(BtrxDeskLinkDrops.droppedLine(cause))
        case .recovered(let cause, let durationMs, let completed):
            log.debug(BtrxDeskLinkDrops.recoveredLine(cause: cause, durationMs: durationMs, completed: completed))
        }
    }

    /// A Desk Pod the user accepted, or a USB debug link that is up. Phase OFF does not clear this.
    private func deskPodAccepted(_ previous: LinkStatus) -> Bool {
        if case .approved = choice { return true }
        return previous.kind == .usb && previous.phase == .ready
    }

    /// A new session on the current link. Counters restart; the window and the paired pod do not.
    public func attach(_ sender: BtrxFrameSender) {
        self.sender = sender
        localNode = nil
        podChannels.removeAll()
        role = nil
        deskPhoneLost = nil
        deskHealthExt = nil
        deskHealthPower = nil
        deskUptimeS = nil; deskHealthAtMs = 0
        deskHealthFlags = nil
        deskLoraRssi = nil; deskLoraSnr = nil
        droppedEncrypted = 0; droppedOtherPort = 0
        liveCounts = [:]; backlogCounts = [:]
        detectTimes.removeAll()
        deskHealthBuild = nil
        deskScanningNow = nil
        buttonConfirm.newSession()
        quietWatchSinceMs = clock()
        lastPairedHeardMs = 0
        peekedWaitNod = false
        peekedStaged = false
        // New link session: the channel map and the "no POD_KEYS yet" fallback start over.
        // The paired pod, pairedVia, and seen-in-table flags stay (re-checked by the next table
        // and by onConfigured when the Desk Pod node changes).
        podKeysReceived = false
        livePodKeysApplied = false
        pendingTableRecheck = false
        confirmedHealth.removeAll()
        healthBuildByNode.removeAll(); healthReadingByNode.removeAll()
        adoptionSuppressed = false
        power.onSessionStarted()
        if link.phase == .ready && pairedPod != nil { resendGattq() }
    }

    /// The Desk Pod's own standard Meshtastic DeviceMetrics (node_info or TELEMETRY_APP).
    public func onDeskDeviceMetrics(_ metrics: MeshtasticPhoneAPI.DeviceMetrics, source: String) {
        power.onDeviceMetrics(metrics, source: source, nowMs: clock())
    }

    public func detach(_ sender: BtrxFrameSender, reason: String) {
        guard self.sender === sender else { return }
        pendingDetachReason = reason
        self.sender = nil
        log.debug(linkDropLine(reason: reason, nowMs: clock()))
        let now = clock()
        let powerOk = BtrxDeskPodPower.powerOkAtDrop(
            health: deskHealthPower, healthAgeMs: deskHealthAtMs > 0 ? now - deskHealthAtMs : nil,
            metrics: power.metrics, metricsAgeMs: power.metricsAtMs.map { now - $0 })
        if let line = power.onDrop(reason: reason, nowMs: now, powerOk: powerOk) { log.warn(line) }
        if Self.activeSteps.contains(pairing.step) { fail(pairing.step, "The link to the Desk Pod was lost (\(reason)).") }
        if !pendingFilters.isEmpty { filterMessage = "No answer from the Drone Pod: the link to the Desk Pod was lost." }
        if ignoresWaiting() { setIgnoreWarning(BtrxIgnoreWarning.linkLost(), kind: BtrxIgnoreWarning.KIND_LINK, srcId: 0) }
        pendingFilters.removeAll()
        bulkStop(forget: false, why: "the link to the Desk Pod was lost")
        imuCal.linkLost(reason: reason)
        buttonConfirm.linkLost(nowMs: clock(), reason: reason)
        otherPods.removeAll()
        // RC-24b deviation: do not clear pairedPod on a plain link dropout of the same Desk Pod.
        // Steering, IMU calibration, saved-ignore state, and the map chip already require READY,
        // and clearing here would reset them on every Bluetooth blip. The pod stays. The first
        // POD_KEYS after reconnect re-checks it (a pod already seen in a table and now absent is
        // cleared), and onConfigured clears it when the Desk Pod node changed. The confirmed-HEALTH
        // fallback map is per link and does not survive this drop.
        podKeysReceived = false
        livePodKeysApplied = false
        pendingTableRecheck = false
        confirmedHealth.removeAll()
        healthBuildByNode.removeAll(); healthReadingByNode.removeAll()
        podChannels.removeAll()
        adoptionSuppressed = false
        scanLinkLost()
    }

    /// Logged when a session ends (Nov 16: tell a Desk Pod reboot from a radio drop): the
    /// Desk Pod's and the Drone Pod's last HEALTH uptime and age. Same text as Android.
    private func linkDropLine(reason: String, nowMs: Int64) -> String {
        let desk = deskUptimeS.map { "Desk Pod last HEALTH uptime_s=\($0), \((nowMs - deskHealthAtMs) / 1000) s ago" }
            ?? "no Desk Pod HEALTH this session"
        let pod = lastHealth.map { "Drone Pod last HEALTH uptime_s=\($0.health.uptimeS), \((nowMs - $0.arrivalMs) / 1000) s ago" }
            ?? "no Drone Pod HEALTH"
        return "link drop (\(reason)): \(desk); \(pod)"
    }

    /// Remembers the persisted pod as a hint. Does not set ``pairedPod`` and does not enable IMU
    /// calibration, steering, or Re-pair. On adoption of the same node the saved ignore ids are
    /// restored, and dev_a/dev_b are kept when the pod id matches too.
    public func restorePairedPod(_ pod: PairedPod?, savedIgnoreIds: [Int] = []) {
        if let pod {
            pairedHint = PairedHint(pod: pod, savedIgnoreIds: Set(savedIgnoreIds.filter { (1...0xFFFF).contains($0) }))
        } else {
            pairedHint = nil
        }
    }

    /// "Replace Drone Pod" (after the operator confirmed): forget the current pod in this app,
    /// then start pairing. There is no unpair message. PAIR_CONFIRM with confirm=0 is declined
    /// and the pod keeps its pairing. The pod keeps its previous pairing and key until a new
    /// pairing fully completes (KEY_ACK status 0), or a factory reset. This app ignores the old
    /// pod from now on; it keeps sending until that new pairing completes. Same as Android.
    public func replacePairedPod() {
        let old = pairedPod
        forgetPairedPod()
        if let old {
            log.debug(String(format: "pairing: Drone Pod %@ pod_id=%08x unpaired in this app to replace it; ", BtrxClient.nodeName(old.node), old.podId)
                + "the pod keeps its own pairing until a new pairing completes")
        }
        startPairing()
    }

    public func forgetPairedPod() {
        // Stays suppressed until this link session ends, a pairing commits, or Look for Desk Pods.
        // Otherwise the Desk Pod's table would adopt the same pod again at once.
        if let pod = pairedPod {
            clearPairedPod(why: "pairing: Drone Pod \(BtrxClient.nodeName(pod.node)) unpaired in this app", suppressAdoption: true)
        } else {
            adoptionSuppressed = true
            pairedHint = nil
        }
    }

    /// "Look for Desk Pods": Forget/Replace no longer blocks adoption on the next link.
    public func noteLookForDeskPods() { adoptionSuppressed = false }

    /// Clears the paired pod, its hint, and (when it was set) the persisted copy via ``onForgotten``.
    private func clearPairedPod(why: String, suppressAdoption: Bool) {
        if pairedPod != nil { endTargetedQueryOnDisconnect() }
        let had = pairedPod != nil
        clearPodState(why: "the Drone Pod was unpaired")
        pairedPod = nil
        pairedAtMs = nil
        lastHealth = nil
        backlogPortBuild = nil
        backlogStarboardScanning = nil
        podBuild.reset()
        lastPairedHeardMs = 0
        pairedVia = nil
        pairedFromFallback = false
        pairedFromHint = false
        pairedHint = nil
        if suppressAdoption { adoptionSuppressed = true }
        guard had else { return }
        log.debug(why)
        onForgotten()
    }

    /// Everything this app keeps per paired pod (saved ignores, pending changes, steering, calibration).
    private func clearPodState(why: String) {
        if !savedIgnores.isEmpty {
            // The old pod keeps its list in flash; this app no longer knows it is paired to it.
            log.debug("own aircraft (saved): forgetting \(savedIgnores.count) saved id(s) with the unpaired pod")
            savedIgnores.removeAll(); onSavedIgnores([])
        }
        pendingFilters.removeAll(); filterMessage = nil
        clearIgnoreWarning()
        clearScanSync()
        bulkStop(forget: true, why: why)
        otherPods.removeAll()
        podIdMismatches = 0; lastMismatchPodId = nil
        steering.reset()
        clearSteerSample()
        imuCal.reset()
        clearCalEvidence()
        mutePlanner = BtrxPodMutePlanner()
        ownIgnore = BtrxOwnIgnore()
        podMuteWarnings = []
        dronePodUptimeS = nil
    }

    // MARK: client listener

    public func onConfigured(localNode node: UInt32) {
        let previous = localNode
        if let pod = pairedPod, let via = pairedVia, via != node {
            clearPairedPod(why: "pairing: Drone Pod \(BtrxClient.nodeName(pod.node)) was paired through Desk Pod \(BtrxClient.nodeName(via)); this Desk Pod is \(BtrxClient.nodeName(node)); unpaired in this app",
                           suppressAdoption: false)
        } else if let previous, previous != node {
            // A different Desk Pod ends Forget/Replace suppression even when nothing is paired.
            adoptionSuppressed = false
        }
        localNode = node
        considerAdoption()
        // The Desk Pod also sends the table on attach. Ask once; nothing waits for the answer.
        guard let s = sender, s.isReady else { return }
        s.sendFrame(to: node, frame: BtrxProtocol.podKeysRequestFrame(seq: s.nextSeq()), channel: 0)
    }

    /// Channel for a command to one pod. The Desk Pod, a broadcast, and a node with no table entry stay on 0.
    private func channel(for node: UInt32) -> Int {
        if node == localNode || node == MeshtasticPhoneAPI.broadcast { return 0 }
        return podChannels[node] ?? 0
    }

    /// Replace the channel map from a live POD_KEYS table. State 0 and 1 are paired. Every live
    /// table is authority, an empty one included: it drops a pod adopted only from confirmed
    /// HEALTH or a saved hint. A pod seen in an earlier state 0 or 1
    /// row and absent now is cleared, including the first table after a reconnect. A pod never
    /// seen in a table, and one listed only as state 2, stays. Neither clear nor adoption runs
    /// while the operator's pairing is in an active step.
    private func onPodKeys(_ table: BtrxProtocol.PodKeys) {
        livePodKeysApplied = true
        var next: [UInt32: Int] = [:]
        for entry in table.pods where entry.state == 0 || entry.state == 1 {
            next[entry.node] = entry.ch
        }
        // Every live POD_KEYS reply is authoritative, an empty table included: an empty table means
        // no Drone Pod is paired on this Desk Pod. Channel 0 stays usable for pairing only.
        podKeysReceived = true
        podChannels = next
        if Self.activeSteps.contains(pairing.step) {
            pendingTableRecheck = true
            return
        }
        applyKeyTable(next: next, authoritative: true)
        considerAdoption()
    }

    /// `next` is this table's state 0 and 1 nodes. A HEALTH- or hint-only pod is cleared by any
    /// table that omits it, an empty table included. A pod already seen in a table is cleared when it is absent,
    /// including from an empty table.
    private func applyKeyTable(next: [UInt32: Int], authoritative: Bool) {
        guard let pod = pairedPod else { return }
        if next[pod.node] != nil {
            seenInTable.insert(pod.node)
            pairedFromFallback = false
            pairedFromHint = false
            return
        }
        if seenInTable.contains(pod.node) {
            clearPairedPod(why: "pairing: Drone Pod \(BtrxClient.nodeName(pod.node)) left the Desk Pod key table; unpaired in this app",
                           suppressAdoption: false)
            return
        }
        if pairedFromFallback {
            let name = BtrxClient.nodeName(pod.node)
            let why = pairedFromHint
                ? "pairing: POD_KEYS does not list Drone Pod \(name); the saved hint is not this Desk Pod's pairing"
                : "pairing: POD_KEYS does not list Drone Pod \(name); the confirmed-HEALTH match is not this Desk Pod's pairing"
            clearPairedPod(why: why, suppressAdoption: false)
        }
    }

    /// The table that arrived during a user pairing, applied once that step has ended.
    private func deferredTableCheck() {
        // sender == nil: a link teardown is in progress (it already nil'd the sender, then failed
        // the pairing step). Do not apply the table on the way down; the next session's first
        // POD_KEYS does that. See detach.
        guard pendingTableRecheck, !Self.activeSteps.contains(pairing.step), sender != nil else { return }
        pendingTableRecheck = false
        guard podKeysReceived else { return }
        applyKeyTable(next: podChannels, authoritative: true)
        considerAdoption()
    }

    /// Read-only adoption. Sends nothing. Never replaces a pod, never runs during a user pairing,
    /// and never runs after Forget/Replace until this link session ends.
    private func considerAdoption() {
        guard !adoptionSuppressed, !Self.activeSteps.contains(pairing.step) else { return }
        guard sender != nil, localNode != nil else { return }
        // Only the Desk Pod's POD_KEYS table (state 0/1) adopts a pod. A confirmed HEALTH on the
        // unpaired Channel 0, or a saved hint before the table, never adopts one.
        guard podKeysReceived, pairedPod == nil else { return }
        adoptFromTable()
    }

    private func adoptFromTable() {
        var best: (node: UInt32, podId: UInt32, heard: Int64)?
        for (node, heard) in podHeard where podChannels[node] != nil && heard.podId != 0 {
            guard let current = best else { best = (node, heard.podId, heard.lastHeardMs); continue }
            if heard.lastHeardMs > current.heard || (heard.lastHeardMs == current.heard && node < current.node) {
                best = (node, heard.podId, heard.lastHeardMs)
            }
        }
        guard let best else { return }
        adopt(node: best.node, podId: best.podId, heardMs: best.heard, fromFallback: false)
    }

    private func adopt(node: UInt32, podId: UInt32, heardMs: Int64, fromFallback: Bool, via: String? = nil) {
        let hint = pairedHint
        let sameNode = hint?.pod.node == node
        let devA: UInt32 = (sameNode && hint?.pod.podId == podId) ? hint!.pod.devA : 0
        let devB: UInt32 = (sameNode && hint?.pod.podId == podId) ? hint!.pod.devB : 0
        let ignores = sameNode ? (hint?.savedIgnoreIds ?? []) : []
        if !sameNode && hint != nil && !(hint?.savedIgnoreIds.isEmpty ?? true) { onSavedIgnores([]) }
        let pod = PairedPod(node: node, podId: podId, devA: devA, devB: devB)
        imuCal.reset()
        clearCalEvidence()
        steering.reset()
        clearSteerSample()
        podBuild.reset()
        savedIgnores = ignores
        ownIgnore = BtrxOwnIgnore()
        mutePlanner.notePod(podId: podId, buildHash: lastHealth.flatMap { $0.node == node ? $0.health.buildHash : nil })
        pendingFilters.removeAll(); filterMessage = nil
        clearIgnoreWarning()
        bulkStop(forget: true, why: nil)
        otherPods.removeAll()
        podIdMismatches = 0; lastMismatchPodId = nil
        pairedPod = pod
        applyRememberedReading(node: node)
        pairedAtMs = clock()
        pairedVia = localNode
        pairedFromFallback = fromFallback
        pairedFromHint = via != nil
        if !fromFallback { seenInTable.insert(node) }
        pairedHint = PairedHint(pod: pod, savedIgnoreIds: ignores)
        quietWatchSinceMs = heardMs
        lastPairedHeardMs = heardMs
        let source = via ?? (fromFallback ? "confirmed HEALTH" : "the Desk Pod key table")
        log.debug(String(format: "pairing: adopted Drone Pod %@ pod_id=%08x from %@",
                         BtrxClient.nodeName(node), podId, source))
        onPaired(pod)
        noteScanPodAdopted()
        // After the adoption mute reset, so a remembered HEALTH does not make that reset send.
        applyRememberedHealth(node: node)
    }

    /// Any live frame from a pod node, including ones ``acceptsPodTraffic`` will not accept once a
    /// pod is paired. Backlog is not heard. A non-zero header pod_id is what adoption can use.
    private func notePodHeard(_ frame: BtrxProtocol.Frame, _ meta: BtrxRadioMeta) {
        var heard = podHeard[meta.fromNode] ?? PodHeard(podId: 0, lastHeardMs: 0)
        heard.lastHeardMs = meta.arrivalMs
        if frame.podId != 0 { heard.podId = frame.podId }
        podHeard[meta.fromNode] = heard
    }
    /// A non-btrx packet the client dropped (encrypted for another channel, or another port).
    public func onPacketDropped(encrypted: Bool) { if encrypted { droppedEncrypted += 1 } else { droppedOtherPort += 1 } }
    public func onLocalRoleReport(_ report: BtrxProtocol.RoleReport) {
        role = report
        if pairing.step == .waitKey && report.flags & BtrxProtocol.FLAG_PAIRING_HELD != 0 { failKeyHeld() }
    }

    public func onFrame(_ frame: BtrxProtocol.Frame, meta: BtrxRadioMeta) {
        if meta.backlog { backlogCounts[frame.typeName, default: 0] += 1 } else { liveCounts[frame.typeName, default: 0] += 1 }
        let fromDesk: Bool
        if CoreFlags.btrxProtocol, let rust = R2cNative.deskFromDesk(localNode: localNode, fromNode: meta.fromNode) {
            fromDesk = rust
        } else {
            fromDesk = localNode != nil && meta.fromNode == localNode
        }
        if !meta.backlog && !fromDesk {
            notePodHeard(frame, meta)
            // Confirmed HEALTH is counted even after a pod is paired: a second confirmed node
            // withdraws a HEALTH-only adoption. Backlog is not counted.
            if frame.type == BtrxProtocol.HEALTH, let h = try? BtrxProtocol.parseHealth(frame.payload), frame.podId != 0 {
                if h.confirmed == 1 {
                    confirmedHealth[meta.fromNode] = PodHeard(podId: frame.podId, lastHeardMs: meta.arrivalMs)
                } else {
                    confirmedHealth.removeValue(forKey: meta.fromNode)
                }
            }
        }
        do {
            switch frame.type {
            case BtrxProtocol.DESK_PAIR: if fromDesk { try onDeskPair(frame, meta) }
            // Desk Pod button confirmation (0x0108): live asks from the Desk Pod itself only.
            case BtrxProtocol.CONFIRM_REQ: if fromDesk && !meta.backlog { onConfirmReq(try BtrxProtocol.parseConfirmReq(frame.payload)) }
            // Pairing frames come from whichever pod is being paired, so they are not filtered.
            case BtrxProtocol.PAIR_REQ: onPairReq(try BtrxProtocol.parsePairReq(frame.payload), meta)
            case BtrxProtocol.PAIR_ACK: onPairAck(try BtrxProtocol.parsePairAck(frame.payload), meta)
            case BtrxProtocol.KEY_ACK: if !meta.backlog { onKeyAck(frame, try BtrxProtocol.parseKeyAck(frame.payload), meta) }
            case BtrxProtocol.POD_KEYS:
                if fromDesk && !meta.backlog {
                    do { onPodKeys(try BtrxProtocol.parsePodKeys(frame.payload)) } catch let e as BtrxProtocol.PayloadError {
                        log.warn("POD_KEYS ignored: \(e.message)")
                    } catch {
                        log.warn("POD_KEYS ignored: \(error)")
                    }
                }
            // The Desk Pod's own HEALTH (sent to its app from build 0x0104): only phone_lost is shown.
            case BtrxProtocol.HEALTH where localNode != nil && meta.fromNode == localNode:
                if !meta.backlog {
                    let h = try BtrxProtocol.parseHealth(frame.payload)
                    if let lost = h.phoneLost { deskPhoneLost = lost }
                    if let e = h.ext { deskHealthExt = e }
                    if let w = h.power {
                        if let line = BtrxDeskPodText.deskSupplyChange(deskHealthPower, w) { log.debug(line) }
                        deskHealthPower = w
                    }
                    deskUptimeS = h.uptimeS
                    deskHealthBuild = h.buildHash
                    deskScanningNow = h.scanning
                    deskHealthFlags = h.flags
                    deskLoraRssi = h.loraRssi
                    deskLoraSnr = h.loraSnr
                    deskHealthAtMs = meta.arrivalMs
                    if let line = power.onDeskHealth(uptimeS: Int64(h.uptimeS), resetReason: h.ext?.resetReason, arrivalMs: meta.arrivalMs) {
                        log.warn(line)
                    }
                    if pairing.step == .waitKey && h.flags & BtrxProtocol.FLAG_PAIRING_HELD != 0 { failKeyHeld() }
                }
            default:
                let pairedBacklogHealth = meta.backlog && frame.type == BtrxProtocol.HEALTH && pairedPod?.node == meta.fromNode
                if meta.fromNode != localNode && (acceptsPodTraffic(frame, meta) || pairedBacklogHealth) {
                    try onPodTraffic(frame, meta)
                }
            }
        } catch {
            // Logged with decode-error by BtrxFrameLog; nothing to act on.
        }
        // A live frame can complete an adoption that was waiting on this node.
        // Build evidence from a backlog HEALTH is kept (the connect backlog often holds the only HEALTH).
        // onPodTraffic records build evidence once pairedPod is set; the adopting frame is noted again.
        rememberHealthBuild(frame, meta)
        if !meta.backlog {
            considerAdoption()
            notePairedEvidence(frame, meta)
        } else if frame.type == BtrxProtocol.HEALTH {
            notePairedEvidence(frame, meta)
        }
    }

    /// Last HEALTH build per node this link session, including backlog. Not the Desk Pod's own HEALTH.
    private func rememberHealthBuild(_ frame: BtrxProtocol.Frame, _ meta: BtrxRadioMeta) {
        guard frame.type == BtrxProtocol.HEALTH else { return }
        if let local = localNode, meta.fromNode == local { return }
        guard let h = try? BtrxProtocol.parseHealth(frame.payload) else { return }
        healthBuildByNode[meta.fromNode] = (build: h.buildHash, atMs: meta.arrivalMs)
        if !meta.backlog {
            healthReadingByNode[meta.fromNode] = HealthReading(node: meta.fromNode, arrivalMs: meta.arrivalMs,
                                                               rxRssi: meta.rxRssi, rxSnr: meta.rxSnr, health: h)
        }
    }

    /// Latest live HEALTH per pod node this link session, kept even while that pod is unpaired and
    /// its frames are not shown. Applied to ``lastHealth`` only once the node becomes the paired pod,
    /// so a freshly adopted or paired pod shows its status without waiting for its next HEALTH.
    private var healthReadingByNode: [UInt32: HealthReading] = [:]

    private func applyRememberedReading(node: UInt32) {
        if lastHealth?.node == node { return }
        if let r = healthReadingByNode[node] { lastHealth = r }
    }

    /// The adopting frame was not a HEALTH: use the newest HEALTH already seen from this node.
    private func applyRememberedHealth(node: UInt32) {
        guard let remembered = healthBuildByNode[node] else { return }
        podBuild.onHealth(build: remembered.build, nowMs: remembered.atMs)
    }

    private func notePairedEvidence(_ frame: BtrxProtocol.Frame, _ meta: BtrxRadioMeta) {
        guard let pod = pairedPod, meta.fromNode == pod.node else { return }
        switch frame.type {
        case BtrxProtocol.HEALTH:
            if let h = try? BtrxProtocol.parseHealth(frame.payload) {
                podBuild.onHealth(build: h.buildHash, nowMs: meta.arrivalMs)
            }
        case BtrxProtocol.SRC_REPORT, BtrxProtocol.NEW_SIGNAL:
            podBuild.onSrcReportOrNewSignal(nowMs: meta.arrivalMs)
        case BtrxProtocol.STEER, BtrxProtocol.DETECT2, BtrxProtocol.DETECT,
             BtrxProtocol.GATTQ_GET, BtrxProtocol.GATTQ_RES:
            podBuild.onRetired(type: frame.type, nowMs: meta.arrivalMs)
        default:
            break
        }
    }

    /// Live frames only; once paired, the LoRa sender must be the paired node, and pod_id 0 or pod A's id.
    private func acceptsPodTraffic(_ frame: BtrxProtocol.Frame, _ meta: BtrxRadioMeta) -> Bool {
        if CoreFlags.btrxProtocol, let kind = R2cNative.deskAcceptPodTraffic(backlog: meta.backlog, pairedNode: pairedPod?.node, pairedPodId: pairedPod?.podId ?? 0, fromNode: meta.fromNode, framePodId: frame.podId) {
            switch kind {
            case "ACCEPT":
                lastPairedHeardMs = meta.arrivalMs
                return true
            case "BACKLOG", "UNPAIRED":
                if kind == "UNPAIRED" && Self.activeSteps.contains(pairing.step) { noteWaitNodFromFrame(frame, meta) }
                return false
            case "OTHER_NODE":
                noteOtherPod(frame, meta)
                if Self.activeSteps.contains(pairing.step) { noteWaitNodFromFrame(frame, meta) }
                return false
            default:
                podIdMismatches += 1
                if frame.podId != lastMismatchPodId || podIdMismatches % Self.mismatchLogEvery == 0 {
                    log.warn(String(format: "paired node %@ sending pod_id %08x (paired as %08x, %d frame(s) refused); re-pair",
                                    BtrxClient.nodeName(pairedPod?.node ?? 0), frame.podId, pairedPod?.podId ?? 0, podIdMismatches))
                }
                lastMismatchPodId = frame.podId
                return false
            }
        }
        if meta.backlog { return false }
        // Nothing paired: an unpaired Channel-0 pod's status, health, calibration and signals are
        // not processed or shown. During an active pairing its HEALTH only feeds the nod feedback.
        guard let paired = pairedPod else {
            if Self.activeSteps.contains(pairing.step) { noteWaitNodFromFrame(frame, meta) }
            return false
        }
        if meta.fromNode != paired.node {
            noteOtherPod(frame, meta)
            if Self.activeSteps.contains(pairing.step) { noteWaitNodFromFrame(frame, meta) }
            return false
        }
        // Frames queued before pairing still carry pod_id 0 from the right node; accept by node.
        if frame.podId == 0 || frame.podId == paired.podId {
            lastPairedHeardMs = meta.arrivalMs
            return true
        }
        podIdMismatches += 1
        if frame.podId != lastMismatchPodId || podIdMismatches % Self.mismatchLogEvery == 0 {
            log.warn(String(format: "paired node %@ sending pod_id %08x (paired as %08x, %d frame(s) refused); re-pair",
                            BtrxClient.nodeName(paired.node), frame.podId, paired.podId, podIdMismatches))
        }
        lastMismatchPodId = frame.podId
        return false
    }

    /// link_weak follows the LoRa link as it is now. Desk Pod HEALTH carries its last LoRa reading
    /// but arrives only every 30-60 s, so every live frame from the paired Drone Pod that the Desk
    /// Pod heard over LoRa (rx_rssi != 0; frames from the phone/USB link carry 0) refreshes it too.
    /// Backlog frames never update it.
    private func noteLinkLora(_ meta: BtrxRadioMeta) {
        if meta.backlog || meta.rxRssi == 0 { return }
        deskLoraRssi = meta.rxRssi
        deskLoraSnr = Int(meta.rxSnr.rounded())
    }

    private func onPodTraffic(_ frame: BtrxProtocol.Frame, _ meta: BtrxRadioMeta) throws {
        if !meta.backlog { lastRssi = meta.rxRssi; lastSnr = meta.rxSnr; noteLinkLora(meta) }
        switch frame.type {
        case BtrxProtocol.HEALTH:
            let h = try BtrxProtocol.parseHealth(frame.payload)
            // Build evidence is kept even when this HEALTH is connect backlog.
            if pairedPod != nil { podBuild.onHealth(build: h.buildHash, nowMs: meta.arrivalMs) }
            if meta.backlog {
                if pairedPod != nil {
                    if h.portBuild != nil { backlogPortBuild = h.portBuild }
                    backlogStarboardScanning = h.scanning
                }
                break
            }
            if pairedPod != nil, let previous = dronePodUptimeS, h.uptimeS < previous {
                noteMuteSession(BtrxPodMuteSync.triggerHealth)
                sessionIgnore.onPodRestart()
            }
            if pairedPod != nil {
                sessionIgnore.noteBuild(buildHash: h.buildHash, healthLen: frame.payload.count, portBuild: h.portBuild)
                sessionIgnore.onHealth(h.session, nowMs: meta.arrivalMs)
            }
            if pairedPod != nil { dronePodUptimeS = h.uptimeS }
            lastHealth = HealthReading(node: meta.fromNode, arrivalMs: meta.arrivalMs, rxRssi: meta.rxRssi, rxSnr: meta.rxSnr, health: h)
            backlogPortBuild = nil
            backlogStarboardScanning = nil
            cable.onHealth(portMissing: (h.flags & BtrxProtocol.FLAG_B_MISSING) != 0,
                           linkAgeS: h.bLinkAgeS == 0xFFFF ? nil : h.bLinkAgeS, nowMs: meta.arrivalMs)
            refreshWaitNodMessage()
            if let pod = pairedPod, meta.fromNode == pod.node {
                mutePlanner.notePod(podId: pod.podId, buildHash: h.buildHash)
            }
            if pairedPod != nil {
                imuCal.onHealth(h.imuCal, nowMs: meta.arrivalMs)
                if let imu = h.imuCal {
                    mountHealth = BtrxTimedFlag(value: imu.flags & BtrxProtocol.IMUCAL_F_CALIBRATED != 0, atMs: meta.arrivalMs)
                    compassHealth = BtrxTimedFlag(value: imu.flags & BtrxProtocol.IMUCAL_F_COMPASS_SAVED != 0, atMs: meta.arrivalMs)
                    compassTrust.noteHealthHdgQ(imu.hdgQ)
                }
                onScanHealth(h)
                maybeSendGattq(h, now: meta.arrivalMs)
            }
        case BtrxProtocol.SCAN_CFG_ACK:
            if pairedPod != nil { onScanCfgAck(frame) }
        case BtrxProtocol.SRC_REPORT:
            onSrcReport(frame, meta)
        case BtrxProtocol.NEW_SIGNAL:
            if pairedPod != nil { podBuild.onSrcReportOrNewSignal(nowMs: meta.arrivalMs) }
        case BtrxProtocol.MUTE_ACK:
            if pairedPod != nil && srcReportPod() { onMuteAck(frame) }
        case BtrxProtocol.SESSION_IGNORE_ACK:
            if pairedPod != nil && srcReportPod(), let ack = try? BtrxProtocol.parseSessionIgnoreAck(frame.payload) {
                sessionIgnore.onAck(ack, nowMs: clock())
            }
        case BtrxProtocol.GATTQ_CFG:
            if pairedPod != nil, frame.payload.count == BtrxRc37Wire.gattqAckLen || frame.payload.count >= BtrxRc37Wire.gattqAckWithId,
               let ack = try? BtrxProtocol.parseGattqCfgAck(frame.payload) {
                log.debug(String(format: "GATTQ_CFG ack on=%d min_rssi=%d per_min=%d flags=0x%02x ok=%d %@", ack.on, ack.minRssi, ack.perMin, ack.flags, ack.ok ?? -1, BtrxRc37Wire.protectLog(ack.protectId)))
            }
        case BtrxProtocol.DETECT, BtrxProtocol.STEER, BtrxProtocol.DETECT2, BtrxProtocol.GATTQ_GET, BtrxProtocol.GATTQ_RES:
            noteRetired(frame, nowMs: meta.arrivalMs)
        case BtrxProtocol.FILTER_ACK:
            if pairedPod != nil { onFilterAck(try BtrxProtocol.parseFilterAck(frame.payload), frameFlags: frame.flags) }
        // Only from the paired pod: an answer before pairing is not ours.
        case BtrxProtocol.IMU_CAL_ACK:
            if pairedPod != nil {
                let ack = try BtrxProtocol.parseImuCalAck(frame.payload)
                let answered = imuCal.onAck(ack, nowMs: meta.arrivalMs)
                recordCalAck(ack, atMs: meta.arrivalMs)
                if answered {
                    if imuCal.takeSessionResult() {
                        log.info("imu cal: compass session result tag=\(ack.tag) status=\(BtrxProtocol.imuCalStatusName(ack.status))")
                    } else {
                        log.debug("imu cal: \(BtrxProtocol.imuCalOpName(ack.op)) tag=\(ack.tag) answered: \(BtrxProtocol.imuCalStatusName(ack.status))")
                    }
                } else {
                    log.debug("imu cal: IMU_CAL_ACK tag=\(ack.tag) op=\(BtrxProtocol.imuCalOpName(ack.op)) matches no request out; ignored")
                }
            }
        // ORIENT is pod traffic: acceptsPodTraffic already required the paired node and pod id
        // (and counted it as heard). Before pairing, pairedPod is nil and every node is accepted,
        // so ignore it here. ORIENT and HEALTH never queue a send.
        case BtrxProtocol.ORIENT:
            if let pod = pairedPod, frame.podId == pod.podId {
                let orient = try BtrxProtocol.parseOrient(frame.payload)
                let now = clock()
                imuCal.onOrient(orient, nowMs: now)
                if !meta.backlog, let line = cable.onOrient(nowMs: now) { log.debug(line) }
                // A non-magnetic ORIENT (flags without ORI_F_MAGNETIC, e.g. the empty 0x011C BMI160
                // frame) says nothing about the compass and does not feed live compass trust.
                if orient.magnetic {
                    compassTrust.noteOrient(atMs: now, ok: orient.ok, magCal: orient.magCal3,
                                            magUt: Double(orient.magUt), firmwareFieldOff: orient.fieldOff)
                }
            }
        default: break
        }
    }

    private func onDeskPair(_ frame: BtrxProtocol.Frame, _ meta: BtrxRadioMeta) throws {
        let dp = try BtrxProtocol.parseDeskPair(frame.payload)
        window.onDeskPair(seq: frame.seq, dp, arrivalMs: meta.arrivalMs, backlog: meta.backlog)
        let now = meta.arrivalMs
        if dp.open == 1 {
            if window.openedFromBacklog { log.debug("pairing: Desk Pod window open from a tap that arrived with the connect backlog (\(window.secondsLeft(nowMs: now)) s left)") }
            // A new tap while waiting for the nod restarts the countdown on the new window.
            if pairing.step == .openWindow || pairing.step == .waitNod {
                enterWaitNod(now)
            } else if pairing.step == .podFound && pairing.podStale && !meta.backlog {
                // A live tap while the found pod is stale starts over at the nod (any pod may answer).
                log.debug("pairing: new Desk Pod tap while \(pairing.candidate.map { BtrxClient.nodeName($0.node) } ?? "null") is stale; waiting for a nod")
                pairing.candidate = nil
                pairing.podStale = false
                enterWaitNod(now)
            }
        } else {
            switch pairing.step {
            case .waitNod: fail(.waitNod, Self.waitNodClosedEarlyMessage)
            // .podFound: the pod's own window decides (see onPairReq / tick); the Desk Pod's is advisory.
            default: break
            }
        }
    }

    private func onPairReq(_ req: BtrxProtocol.PairReq, _ meta: BtrxRadioMeta) {
        let now = meta.arrivalMs
        if meta.backlog {
            log.debug("pairing: PAIR_REQ from \(BtrxClient.nodeName(meta.fromNode)) in the connect backlog ignored (stale)")
            return
        }
        let nonce = BtrxProtocol.hex(req.nonce)
        let open = window.isOpen(nowMs: now)
        func newCandidate() {
            guard open else {
                log.debug("pairing: PAIR_REQ from \(BtrxClient.nodeName(meta.fromNode)) ignored: no Desk Pod window open")
                return
            }
            let c = Candidate(node: meta.fromNode, assignedPodId: BtrxProtocol.podId(forDevA: req.devA), devA: req.devA, devB: req.devB,
                              buildA: req.buildA, buildB: req.buildB, imuOk: req.imuOk, roleA: req.roleA, roleB: req.roleB,
                              nonceHex: nonce, rssi: meta.rxRssi, snr: meta.rxSnr, lastRequestMs: now, foundMs: now)
            pairing.step = .podFound
            pairing.candidate = c
            pairing.podStale = false
            pairing.message = askedMessage(c)
            log.debug(String(format: "pairing: PAIR_REQ from %@ dev_a=%08x dev_b=%08x imu_ok=%d; waiting for the operator", BtrxClient.nodeName(c.node), c.devA, c.devB, c.imuOk))
        }
        switch pairing.step {
        case .waitNod:
            newCandidate()
        case .podFound:
            guard var c = pairing.candidate else { return }
            if meta.fromNode == c.node {
                if pairing.podStale { log.debug("pairing: \(BtrxClient.nodeName(c.node)) is asking to pair again") }
                c.nonceHex = nonce; c.rssi = meta.rxRssi; c.snr = meta.rxSnr; c.lastRequestMs = now
                pairing.candidate = c
                pairing.podStale = false
                pairing.message = askedMessage(c)
            } else {
                // Only the same pod may revive a stale candidate; another pod needs a new Desk Pod tap.
                log.debug("pairing: another Drone Pod \(BtrxClient.nodeName(meta.fromNode)) also asked to pair; ignored"
                         + (pairing.podStale ? " (tap Pair drone pod to pair a different pod)" : ""))
            }
        case .confirming:
            guard let c = pairing.candidate else { return }
            if meta.fromNode == c.node && nonce == c.nonceHex && pairing.confirmTries < Self.maxConfirmTries {
                pairing.confirmTries += 1
                log.debug("pairing: PAIR_REQ repeated; answering again (try \(pairing.confirmTries))")
                sendConfirm(c)
            }
        default:
            if !open { log.debug("pairing: PAIR_REQ from \(BtrxClient.nodeName(meta.fromNode)) ignored: no Desk Pod window open") }
        }
    }

    private func askedMessage(_ c: Candidate) -> String {
        "Drone Pod \(BtrxClient.nodeName(c.node)) asked to pair. Confirm it is the pod in your hand."
    }

    private func onPairAck(_ ack: BtrxProtocol.PairAck, _ meta: BtrxRadioMeta) {
        guard !meta.backlog, pairing.step == .confirming, let c = pairing.candidate, meta.fromNode == c.node else { return }
        if connectedBoardPairingHeld() {
            pairing.aOk = ack.aOk
            pairing.bOk = ack.bOk
            pairing.ackFlags = ack.flags
            failKeyHeld()
            return
        }
        if ack.aOk == 1 {
            peekedStaged = false
            pairing.step = .waitKey
            pairing.aOk = ack.aOk
            pairing.bOk = ack.bOk
            pairing.ackFlags = ack.flags
            pairing.message = pairing.repair ? BtrxDeskPodText.waitKeyRepair : BtrxDeskPodText.waitKey
            pairing.failedAt = nil
            stepDeadlineMs = confirmAtMs != 0 ? confirmAtMs + Self.keyWaitMs : meta.arrivalMs + Self.keyWaitMs
            log.debug(String(format: "pairing: PAIR_ACK a_ok=%d b_ok=%d; staged %@ pod_id=%08x, waiting for KEY_ACK (b_ok: port board heard on the cable in the last 3 s; information only)",
                             ack.aOk, ack.bOk, BtrxClient.nodeName(c.node), c.assignedPodId))
        } else {
            pairing.aOk = ack.aOk
            pairing.bOk = ack.bOk
            pairing.ackFlags = ack.flags
            fail(.confirming, "The Drone Pod did not take the pairing (a_ok=0, flags=\(BtrxProtocol.statusFlagNames(ack.flags))).")
        }
    }

    /// KEY_ACK status 0 from the candidate commits the pairing (also while still confirming, if
    /// PAIR_ACK was lost). The pod sends status 0 only after the key is saved. Status 2 during
    /// waitKey (refused, or the save failed; the candidate stays staged) keeps waiting.
    /// Status 3 and 4 are retired key-reset answers: logged and dropped. Any other node or pod_id is ignored.
    private func onKeyAck(_ frame: BtrxProtocol.Frame, _ ack: BtrxProtocol.KeyAck, _ meta: BtrxRadioMeta) {
        if let c = pairing.candidate, pairing.step == .waitKey || pairing.step == .confirming {
            let rightPod = frame.podId == 0 || frame.podId == c.assignedPodId
            if meta.fromNode != c.node || !rightPod {
                log.debug(String(format: "pairing: KEY_ACK from %@ pod_id=%08x ignored", BtrxClient.nodeName(meta.fromNode), frame.podId))
                return
            }
            switch ack.status {
            case BtrxProtocol.KEY_ACK_INSTALLED:
                commitPairing(c, meta)
            case BtrxProtocol.KEY_ACK_REFUSED:
                if pairing.step == .waitKey {
                    log.warn("pairing: KEY_ACK status 2 from \(BtrxClient.nodeName(c.node)); the Desk Pod may retry")
                    pairing.message = BtrxDeskPodText.keyRetry
                }
            default:
                log.debug("pairing: KEY_ACK status \(ack.status) (\(BtrxProtocol.keyAckStatusName(ack.status))) during \(Self.pairingLogStep(pairing.step)); ignored")
            }
            return
        }
        log.debug("KEY_ACK status \(ack.status) (\(BtrxProtocol.keyAckStatusName(ack.status))) ignored")
    }

    /// What PAIR_ACK used to do at once: the stored pod changes only here.
    private func commitPairing(_ c: Candidate, _ meta: BtrxRadioMeta) {
        let pod = PairedPod(node: c.node, podId: c.assignedPodId, devA: c.devA, devB: c.devB)
        if pairedPod?.node != pod.node {
            steering.reset()
            clearSteerSample()
            if !savedIgnores.isEmpty { savedIgnores.removeAll(); onSavedIgnores([]) }
            bulkStop(forget: true, why: "another Drone Pod was paired")
        }
        let resetBuild = pairedPod != pod
        if resetBuild {
            imuCal.reset()
            clearCalEvidence()
            podBuild.reset()
        }
        let bOk = pairing.bOk
        pairedPod = pod
        applyRememberedReading(node: pod.node)
        pairedAtMs = meta.arrivalMs
        otherPods.removeAll()
        podIdMismatches = 0; lastMismatchPodId = nil
        quietWatchSinceMs = meta.arrivalMs
        lastPairedHeardMs = meta.arrivalMs
        if bOk == 0 { pairing.message = BtrxDeskPodText.pairedPortQuiet }
        else if pairing.repair { pairing.message = BtrxDeskPodText.repaired }
        else { pairing.message = BtrxDeskPodText.pairedOK }
        pairing.step = .paired
        pairing.failedAt = nil
        log.debug(String(format: "pairing: KEY_ACK status 0 (saved); paired %@ pod_id=%08x b_ok=%@",
                         BtrxClient.nodeName(c.node), c.assignedPodId, bOk.map(String.init) ?? "null"))
        deskResetAtMs = nil
        // The next POD_KEYS that lists this node confirms it. A table from before this commit does not.
        seenInTable.remove(pod.node)
        pairedVia = localNode
        pairedFromFallback = false
        pairedFromHint = false
        adoptionSuppressed = false
        pairedHint = PairedHint(pod: pod, savedIgnoreIds: savedIgnores)
        onPaired(pod)
        noteScanPodAdopted()
        if resetBuild { applyRememberedHealth(node: pod.node) }
        deferredTableCheck()
    }

    // MARK: pairing actions

    /// DESK_PAIR open to the Desk Pod's own node. Same frame Re-pair already sends. No PAIR_OPEN.
    private func sendDeskPairOpen(_ s: BtrxFrameSender, local: UInt32) {
        s.sendFrame(to: local, frame: BtrxProtocol.deskPairOpenFrame(seq: s.nextSeq()), channel: 0)
    }

    /// "Pair drone pod". One app pairs exactly one Drone Pod: with a pod already paired this
    /// does nothing; the screen offers ``replacePairedPod()`` instead. Same as Android.
    public func startPairing() {
        let now = clock()
        if let p = pairedPod {
            log.debug("pairing: not started: Drone Pod \(BtrxClient.nodeName(p.node)) is paired; use Replace Drone Pod")
            return
        }
        guard let s = sender, s.isReady, let local = localNode else {
            pairing = Pairing()
            pairing.step = .failed; pairing.failedAt = .openWindow; pairing.message = "The Desk Pod is not connected."
            return
        }
        confirmAtMs = 0
        log.debug("pairing: DESK_PAIR to the Desk Pod")
        sendDeskPairOpen(s, local: local)
        pairing = Pairing()
        pairing.step = .openWindow
        pairing.message = Self.openingWindowMessage
        stepDeadlineMs = now + Self.windowOpenWaitMs
        if window.isOpen(nowMs: now) { enterWaitNod(now) }
    }

    /// "Re-pair Drone Pod" (after the operator confirmed). Broadcasts PAIR_OPEN
    /// (to 0xFFFFFFFF, header pod_id 0) so any pod on the channel may open its window, and
    /// DESK_PAIR to the Desk Pod opens the Desk Pod's. Then the normal flow: the operator
    /// nods the Drone Pod, and whichever pod sends PAIR_REQ and then KEY_ACK status 0
    /// becomes the remembered pod. Nothing is unpaired first: until that KEY_ACK the
    /// remembered pod stays as it was, here and on the pod. Never called on its own. Same as Android.
    public func repairDronePod(seconds: Int? = nil) {
        let now = clock()
        if Self.activeSteps.contains(pairing.step) {
            log.debug("pairing: re-pair not started: pairing already in progress at \(Self.pairingLogStep(pairing.step))")
            return
        }
        guard pairedPod != nil else {
            pairing = Pairing(); pairing.repair = true
            pairing.step = .failed; pairing.failedAt = .openWindow; pairing.message = Self.repairNotPaired
            return
        }
        guard let s = sender, s.isReady, let local = localNode else {
            pairing = Pairing(); pairing.repair = true
            pairing.step = .failed; pairing.failedAt = .openWindow; pairing.message = "The Desk Pod is not connected. \(Self.repairKept)"
            return
        }
        podBuild.reset()
        confirmAtMs = 0
        log.debug("pairing: re-pair: PAIR_OPEN broadcast on channel 0 seconds=\(seconds.map { String($0) } ?? "default") (pod_id 0), DESK_PAIR to the Desk Pod")
        s.sendFrame(to: MeshtasticPhoneAPI.broadcast, frame: BtrxProtocol.pairOpenFrame(seq: s.nextSeq(), podId: 0, seconds: seconds), channel: 0)
        sendDeskPairOpen(s, local: local)
        pairing = Pairing()
        pairing.step = .openWindow
        pairing.repair = true
        pairing.message = Self.repairOpening
        stepDeadlineMs = now + Self.repairWindowWaitMs
        if window.isOpen(nowMs: now) { enterWaitNod(now) }
    }

    /// The operator confirmed the pod shown. The 60 s key wait starts at this first PAIR_CONFIRM.
    public func confirmPod() {
        let now = clock()
        guard pairing.step == .podFound, let c = pairing.candidate else { return }
        if connectedBoardPairingHeld() {
            failKeyHeld()
            return
        }
        if pairing.podStale || now - c.lastRequestMs > Self.podRequestStaleMs {
            markStale(c)
            return
        }
        if confirmAtMs == 0 { confirmAtMs = now }
        pairing.step = .confirming
        pairing.confirmTries = 1
        pairing.message = "Waiting for the Drone Pod to acknowledge."
        stepDeadlineMs = now + Self.ackTimeoutMs
        log.debug(String(format: "pairing: PAIR_CONFIRM to %@ nonce=%@ pod_id=%08x", BtrxClient.nodeName(c.node), c.nonceHex, c.assignedPodId))
        sendConfirm(c)
    }

    /// "Cancel pairing": ends the flow. Nothing is sent; the pod's own window runs out.
    public func cancelPairing() {
        guard Self.activeSteps.contains(pairing.step) else { return }
        log.debug("pairing: cancelled by the operator at \(Self.pairingLogStep(pairing.step))")
        pairing.step = .cancelled
        pairing.message = "Pairing cancelled."
        pairing.failedAt = nil
        deferredTableCheck()
    }

    public func clearPairingResult() {
        if !Self.activeSteps.contains(pairing.step) { pairing = Pairing() }
    }

    /// Timeouts; call about once a second.
    public func tick() {
        let now = clock()
        trimDetects(now)
        let open = window.isOpen(nowMs: now)
        switch pairing.step {
        case .openWindow:
            if now >= stepDeadlineMs {
                fail(.openWindow, Self.windowDidNotOpenMessage)
            }
        // 0x010F: PAIR_REQ comes only after the nod, for up to 60 s. Wait for the whole
        // Desk Pod window, including a later DESK_PAIR that extends seconds_left.
        case .waitNod: if !open { fail(.waitNod, windowEndedMessage("No Drone Pod asked to pair. Nod the drone pod twice within the window.")) }
        case .podFound:
            if let c = pairing.candidate {
                if !pairing.podStale && now - c.lastRequestMs > Self.podRequestStaleMs { markStale(c) }
                if pairing.podStale && (!open || now - c.foundMs > Self.podFoundMaxMs) { fail(.podFound, Self.staleEndedMessage) }
            }
        case .confirming:
            let keyDeadline = confirmAtMs != 0 ? confirmAtMs + Self.keyWaitMs : nil
            if let keyDeadline, now >= keyDeadline {
                fail(.confirming, keyTimeoutMessage())
            } else if now >= stepDeadlineMs {
                fail(.confirming, Self.noPairAckMessage)
            }
        case .waitKey:
            if connectedBoardPairingHeld() { failKeyHeld() }
            else if now >= stepDeadlineMs { fail(.waitKey, keyTimeoutMessage()) }
        default: break
        }
        if Self.activeSteps.contains(pairing.step) { pairing.windowSecondsLeft = window.secondsLeft(nowMs: now) }
        flushSessionIgnore()
        let expired = pendingFilters.filter { now - $0.sentMs > Self.filterAckTimeoutMs }
        for pf in expired {
            log.warn(String(format: "own aircraft (saved): no FILTER_ACK for %@ src=0x%04x within %d s", BtrxProtocol.muteOpName(pf.op), pf.srcId, Int(Self.filterAckTimeoutMs / 1000)))
            filterMessage = "No answer from the Drone Pod for \(BtrxDeskPodText.srcIdText(pf.srcId)). Try again."
            if pf.op == BtrxProtocol.MUTE_IGNORE && bulkSent[pf.srcId] == nil {
                setIgnoreWarning(BtrxIgnoreWarning.unconfirmed(BtrxDeskPodText.srcIdText(pf.srcId)), kind: BtrxIgnoreWarning.KIND_SRC, srcId: pf.srcId)
            }
        }
        pendingFilters.removeAll { now - $0.sentMs > Self.filterAckTimeoutMs }
        for pf in expired {
            if let op = bulkSent.removeValue(forKey: pf.srcId), op == BtrxProtocol.MUTE_IGNORE { bulkRefused += 1 }
        }
        if bulkActive { pumpBulk() }
        flushSessionReset()
        flushScanMuteReset()
        compassTrust.tick(nowMs: now)
        expireTargetedQuery()
        if !targetedQuery.busy, let id = gattqProtect.poll(nowMs: now) {
            _ = sendGattq(on: readDeviceInfo, protectId: id)
        }
        resumeGattqAfterQuery()
        if let r = imuCal.tick(nowMs: now) { sendImuCal(r) }
        if let line = imuCal.takeTimeoutNotice() { log.warn("imu cal: \(line)") }
        buttonConfirm.tick(nowMs: now)
        if buttonConfirm.keepaliveDue(nowMs: now, enabled: buttonConfirmLinkNow == .on) {
            sendToDesk { BtrxProtocol.confirmRspFrame(seq: $0, token: 0, answer: BtrxProtocol.CFM_KEEPALIVE) }
        }
        considerAdoption()
        scanTick(now)
    }

    // MARK: Desk Pod button confirmation (firmware 0x0108)

    /// The Desk Pod's build: its ROLE_REPORT, else its own HEALTH; nil before either.
    private var deskBuild: Int? {
        if let r = role, r.role == BtrxProtocol.roleDeskPod { return r.buildHash }
        return deskHealthBuild
    }

    private var buttonConfirmLinkNow: ButtonConfirmLink {
        if link.phase != .ready || !(sender?.isReady ?? false) || localNode == nil { return .noLink }
        if !BtrxProtocol.buttonConfirmSupported(deskBuild) && !buttonConfirm.seenThisSession { return .oldFirmware }
        if !buttonPanelAvailable { return .notInFront }
        return .on
    }

    /// The UI says whether the Confirm/Cancel panel can be seen (app in front, view on screen).
    /// Off: no keepalive and no "shown", so the Desk Pod button acts on its own (3 s after an ask).
    public func setButtonPanelAvailable(_ available: Bool) {
        if available != buttonPanelAvailable { log.info("desk button: panel \(available ? "available" : "not available (app not in front)")") }
        buttonPanelAvailable = available
    }

    public func applySearcherIntents(adds: [Int], removes: [Int], nowMs: Int64, mapping: (Int) -> BtrxSignalBook.Addr?) {
        for id in removes { sessionIgnore.queueRemove(srcId: id, vo: true) }
        for id in adds {
            guard let addr = mapping(id) else { continue }
            sessionIgnore.queueAdd(srcId: id, addr: .init(type: addr.type, mac: addr.mac), nowMs: nowMs)
        }
    }

    public func queueSessionRemove(_ srcId: Int) { sessionIgnore.queueRemove(srcId: srcId, vo: true) }

    public func clearSessionIgnore() { sessionIgnore.queueClear() }

    private func flushSessionIgnore() {
        guard let frame = sessionIgnore.tick(nowMs: clock(), muteFramesInWindow: 0) else { return }
        guard let pod = pairedPod, srcReportPod(), link.phase == .ready, let s = sender, s.isReady else { return }
        s.sendFrame(to: pod.node, frame: BtrxProtocol.sessionIgnoreFrame(seq: s.nextSeq(), podId: pod.podId, op: frame.op, batchSeq: frame.batchSeq, ttlMin: frame.ttlMin, ids: frame.ids), channel: channel(for: pod.node))
    }

    private func sendToDesk(_ frame: (Int) -> [UInt8]) {
        guard let s = sender, let local = localNode else { return }
        s.sendFrame(to: local, frame: frame(s.nextSeq()), channel: 0)
    }

    private func onConfirmReq(_ r: BtrxProtocol.ConfirmReq) {
        let now = clock()
        let res = buttonConfirm.onRequest(r, nowMs: now, canShow: buttonPanelAvailable)
        for a in res.answers { sendToDesk { BtrxProtocol.confirmRspFrame(seq: $0, token: a.token, answer: a.answer) } }
        if res.deskReset {
            deskResetAtMs = now
            // It keeps the link but forgets its saved role and pairing: ask what it is now.
            log.warn("desk button: the Desk Pod factory reset; it comes back unpaired. ROLE_GET sent.")
            sendToDesk { BtrxProtocol.roleGetFrame(seq: $0) }
        }
    }

    /// Confirm (true) or Cancel (false) on the Desk Pod button panel.
    public func answerButtonConfirm(_ confirm: Bool) {
        guard let a = buttonConfirm.answer(confirm: confirm, nowMs: clock()) else { return }
        sendToDesk { BtrxProtocol.confirmRspFrame(seq: $0, token: a.token, answer: a.answer) }
    }

    public func snapshot() -> Snapshot {
        let now = clock()
        trimDetects(now)
        let heard = heardOnAir(now)
        var s = Snapshot()
        s.nowMs = now; s.link = link; s.deskPodChoice = choice; s.deskLinkDrops = deskLinkDrops
        s.bluetoothPausedForUSB = pausedForUSB; s.localNode = localNode; s.role = role
        s.deskPhoneLost = deskPhoneLost; s.dronePodHealth = lastHealth
        s.otherPodNodes = heard.count; s.lastPairedHeardMs = lastPairedHeardMs; s.heardOtherPods = heard
        s.detectsLastMinute = detectTimes.count
        s.lastDetectMs = lastDetectMs; s.lastPacketRssi = lastRssi; s.lastPacketSnr = lastSnr
        s.liveCounts = liveCounts; s.backlogCounts = backlogCounts
        s.droppedEncrypted = droppedEncrypted; s.droppedOtherPort = droppedOtherPort
        s.windowOpen = window.isOpen(nowMs: now); s.windowSecondsLeft = window.secondsLeft(nowMs: now); s.windowFromBacklog = window.openedFromBacklog
        var p = pairing
        if Self.activeSteps.contains(p.step) { p.windowSecondsLeft = window.secondsLeft(nowMs: now) }
        s.pairing = p
        s.dronePodWaitingForNod = waitingForNod
        s.dronePodStaged = dronePodStaged
        s.pairedPod = pairedPod
        s.pairedPodIdMismatches = podIdMismatches; s.lastMismatchPodId = lastMismatchPodId
        s.pairedPodQuiet = pairedQuiet(now)
        s.steerOverlay = steeringLinkUp ? steering.view(nowMs: now) : nil
        s.lastSteer = steering.lastView(nowMs: now)
        s.steeringRollCorrection = steering.rollCorrection
        s.imuCal = imuCal.view(nowMs: now)
        s.deskHealthExt = deskHealthExt
        s.deskHealthPower = deskHealthPower
        s.deskHealthFlags = deskHealthFlags
        s.savedIgnoreSupported = savedIgnoreSupportedNow
        s.podLearnedOwnAircraft = podLearnedOwnAircraftNow
        s.savedIgnores = savedIgnores.sorted()
        s.podAckedMutes = muteAcks.heldIds()
        s.filterPending = pendingFilters
        s.filterMessage = filterMessage
        s.ignoreWarning = ignoreWarning
        s.activeScanRequested = activeScanRequested
        s.podScanMode = podScanMode
        s.scanWarning = scanWarning
        s.scanStatusText = BtrxScan.statusText(activeRequested: activeScanRequested, mode: podScanMode,
                                               waitingForLink: scanPhase == .waitLink)
        s.ignoreAll = ignoreAllStatus
        s.podListStored = podListStored
        s.deskWindowSource = window.source
        s.buttonConfirm = buttonConfirm.view(nowMs: now)
        s.buttonNotice = buttonConfirm.liveNotice(nowMs: now)
        s.buttonLastNotice = buttonConfirm.notice
        s.buttonConfirmLink = buttonConfirmLinkNow
        s.deskResetAtMs = deskResetAtMs
        if let roll = lastSteerRollX2, let pitch = lastSteerPitchX2, let at = lastSteerAtMs {
            s.podRollDeg = Double(roll) / 2
            s.podPitchDeg = Double(pitch) / 2
            s.podAttitudeAgeS = Int((BtrxTime.ageMs(now: now, at: at) ?? 0) / 1000)
        }
        s.sawSrcReport = sawSrcReport
        s.srcUnsent = srcUnsent
        s.srcLost = srcLost
        s.srcMissed = srcMissed
        s.readDeviceInfo = readDeviceInfo
        s.includePrivateAddresses = includePrivateAddresses
        s.deskSilent = power.silentSinceMs != nil
        s.deskSilentReason = power.silentReason
        s.deskSilentPowerOk = power.silentPowerOk
        s.deskRestartNotice = power.restartNotice(nowMs: now)
        s.deskBuild = deskBuild
        s.portBuild = lastHealth?.health.portBuild ?? backlogPortBuild
        s.starboardScanning = lastHealth?.health.scanning ?? backlogStarboardScanning
        s.deskScanning = deskScanningNow
        s.deskHealthBuildOnly = deskHealthBuild
        s.deskHealthAtMs = deskHealthAtMs
        s.deskRestart = power.restart
        s.deskDeviceMetrics = power.metrics
        s.deskDeviceMetricsAtMs = power.metricsAtMs
        s.podMuteWarnings = podMuteWarnings
        let readyInput = readinessInput(now: now)
        let report = BtrxReadiness.evaluate(readyInput, previous: lastReadiness)
        BtrxImuTrustFeed.publish(BtrxRc35.imuTrust(readyInput, report: report))
        for line in report.logTransitions { log.debug(line) }
        lastReadiness = report
        s.readiness = report
        let gate = gateBuild(nowMs: now)
        s.podBuild = gate.status
        s.gateDroneBuild = gate.build
        s.podBuildTooOld = gate.tooOld
        let reporting = BtrxMapStatus.dronePodReporting(secondsSinceReport: lastDetectMs.map { Double(max(Int64(0), now - $0)) / 1000 })
        let scan = BtrxScanGate.evaluate(deskReady: s.link.phase == .ready && !pausedForUSB, paired: s.pairedPod != nil,
                                         status: gate.status, podReporting: reporting)
        s.scanGate = scan
        let scanLog = BtrxScanGate.logLine(state: scan.state, status: gate.status, hint: scan.hint)
        if scanLog != lastScanLog {
            lastScanLog = scanLog
            log.debug(scanLog)
        }
        logUiGates(s.imuCal, paired: s.pairedPod != nil, linkReady: s.link.phase == .ready && !pausedForUSB)
        return s
    }

    /// Scan / Ignore. Never blocked by ``BtrxScanGate``. Same session the bearing layer reads.
    /// The session-mute clear is ``BtrxScanIgnoreClear`` plus ``clearPodMutesForScan``.
    public func setListenMode(_ mode: BtrxListenMode) {
        listenMode = mode
        BtrxListenSession.shared.setUserMode(mode)
    }

    /// Update flow: remember happens in the caller. This switches to Ignore when it is not already.
    /// It does not switch back to Scan.
    public func otaUseIgnore() {
        if listenMode != .ignore { setListenMode(.ignore) }
    }

    /// STOP (0x41) to the paired starboard node on its pod channel, and to the Desk Pod on channel 0
    /// when `includeDesk` is set. Same channel rule as STEER_MUTE.
    public func otaSendStop(includeDesk: Bool) {
        guard let s = sender, s.isReady else { return }
        let payload = BtrxProtocol.stopPayload(sessionId: 1, timeMs: UInt32(truncatingIfNeeded: clock()), profile: 0)
        if let pod = pairedPod {
            s.sendFrame(to: pod.node, frame: BtrxProtocol.encodeFrame(BtrxProtocol.STOP, seq: s.nextSeq(), podId: pod.podId, payload: payload),
                        channel: channel(for: pod.node))
        }
        if includeDesk, let local = localNode {
            s.sendFrame(to: local, frame: BtrxProtocol.encodeFrame(BtrxProtocol.STOP, seq: s.nextSeq(), payload: payload), channel: 0)
        }
    }

    /// START (0x40) to the paired starboard node on its pod channel, mirroring ``otaSendStop``.
    /// Sent after OTA when starboard was stopped and did not reboot (e.g. port-only update or cancel/fail).
    public func otaSendStart() {
        guard let s = sender, s.isReady, let pod = pairedPod else { return }
        s.sendFrame(to: pod.node,
                    frame: BtrxProtocol.startFrame(seq: s.nextSeq(), podId: pod.podId, sessionId: 1,
                                                   timeMs: UInt32(truncatingIfNeeded: clock()), profile: 0),
                    channel: channel(for: pod.node))
    }

    /// If the Drone Pod last reported NOT_SCANNING, send START (0x40) so Scan resumes reports.
    @discardableResult
    public func resumePodScanningIfStopped() -> Bool {
        guard podScanMode == .NOT_SCANNING, let s = sender, s.isReady, pairedPod != nil else { return false }
        otaSendStart()
        return true
    }

    /// DFU_REQ. Target 3 goes to the Desk Pod's own node on channel 0. Targets 1 and 2 go to
    /// starboard's node on the pod channel.
    public func otaSendDfu(target: Int, op: Int, token: UInt32) {
        guard let s = sender, s.isReady else { return }
        let payload = BtrxProtocol.dfuReqPayload(target: target, op: op, token: token)
        if target == BtrxProtocol.dfuTargetDesk {
            guard let local = localNode else { return }
            s.sendFrame(to: local, frame: BtrxProtocol.encodeFrame(BtrxProtocol.DFU_REQ, seq: s.nextSeq(), payload: payload), channel: 0)
        } else if let pod = pairedPod {
            s.sendFrame(to: pod.node,
                        frame: BtrxProtocol.encodeFrame(BtrxProtocol.DFU_REQ, seq: s.nextSeq(), podId: pod.podId, payload: payload),
                        channel: channel(for: pod.node))
        }
    }

    /// Freshest calibration bit. A successful clear is false even if the flag byte still says calibrated.
    private func recordCalAck(_ ack: BtrxProtocol.ImuCalAck, atMs: Int64) {
        let cleared = ack.op == BtrxProtocol.IMUCAL_OP_CLEAR && ack.status == BtrxProtocol.IMUCAL_OK
        mountAck = BtrxTimedFlag(value: cleared ? false : ack.calibrated, atMs: atMs)
        compassAck = BtrxTimedFlag(value: cleared ? false : ack.compassSaved, atMs: atMs)
        if let ref = ack.refUt, ref > 0 { compassTrust.noteRefUt(Double(ref)) }
    }

    private func uiTapState() -> String {
        let v = imuCal.view(nowMs: clock())
        return "\(v.step.rawValue)/\(v.compass.state.rawValue)"
    }

    /// `BBUI tap` for a button the screen handles itself (card, banner, compass confirm).
    public func logUiTap(_ id: String) {
        log.debug(BtrxUiLog.tap(id: id, state: uiTapState()))
    }

    private func gateBuild(nowMs: Int64) -> (status: BtrxPodBuild.Status, build: Int?, tooOld: Bool) {
        let status = pairedPod == nil ? BtrxPodBuild.Status.UNKNOWN : podBuild.status(nowMs: nowMs)
        switch status {
        case .OK(let build), .OLD(let build):
            let known = build
            let old = { if case .OLD = status { return true }; return false }()
            return (status, known, old)
        case .UNKNOWN:
            return (status, nil, false)
        }
    }

    private func logUiGates(_ view: BtrxImuCal.View?, paired: Bool, linkReady: Bool) {
        guard let view else { return }
        let gate = gateBuild(nowMs: clock())
        let gates = BtrxUiGates.evaluate(paired: paired, linkReady: linkReady, droneBuild: gate.build, view: view, firmwareTooOld: gate.tooOld)
        for id in BtrxUiGates.ids {
            guard let gate = gates[id] else { continue }
            let previous = uiGates[id]
            if gate.enabled {
                if previous?.enabled == false { log.debug(BtrxUiLog.enabled(id: id)) }
            } else if previous == nil || previous?.enabled != false || previous?.reason != gate.reason {
                log.debug(BtrxUiLog.disabled(id: id, reason: gate.reason))
            }
            uiGates[id] = gate
        }
    }

    /// RC-31 input from this model plus the bearing layer's latest yaw / roll sample.
    private func readinessInput(now: Int64) -> BtrxReadiness.Input {
        let flight = BtrxReadinessFlightFeed.read()
        let imu = imuCal.view(nowMs: now)
        let health = (pairedPod != nil) ? lastHealth?.health : nil
        var input = BtrxReadiness.Input()
        input.nowMs = now
        input.deskReady = link.phase == .ready && !pausedForUSB
        input.deskLinkLost = deskLinkWasReady && link.phase != .ready && link.phase != .pausedForUSB
        input.paired = pairedPod != nil
        input.pairedAgeMs = pairedPod == nil ? 0 : pairedAtMs.map { max(Int64(0), now - $0) } ?? 0
        let gate = gateBuild(nowMs: now)
        input.podBuild = gate.status
        input.droneBuild = gate.build
        input.deskBuild = deskBuild
        input.steerAgeS = lastSteerAtMs.map { Double(max(Int64(0), now - $0)) / 1000 }
        input.steerImuOk = lastSteerImuOk
        input.steerImuCal = lastSteerImuCal
        input.rollDistrusted = flight.rollDistrusted
        input.airborne = flight.airborne
        let steerUsable = health == nil || health!.buildHash >= BtrxReadiness.firmwareCal
        input.mountCalibrated = BtrxFlagFreshness.newest([mountAck, mountHealth, steerUsable ? mountSteer : nil])
        input.compassSaved = BtrxFlagFreshness.newest([compassAck, compassHealth])
        input.compassLive = compassTrust.live
        input.compassTrusted = imu.compass.trusted
        input.repeatPartA = imu.compass.repeatPartA
        input.hasBno055 = imuCal.sawBno055()
        input.yawAgeS = flight.yawAgeS
        input.hasDesignator = flight.hasDesignator
        input.liveStreams = flight.liveStreams
        input.activeScanRequested = activeScanRequested
        input.scanWarning = scanWarning
        input.healthScanMode = podScanMode
        input.scanAckedActive = scanAckedActive
        input.scanAwaitingAck = scanPhase == .waitAck
        input.muteWarnings = podMuteWarnings
        input.deskLoraRssi = deskLoraRssi
        input.deskLoraSnr = deskLoraSnr
        input.podBMissing = health.map { ($0.flags & BtrxProtocol.FLAG_B_MISSING) != 0 } ?? false
        input.bLinkAgeS = health.flatMap { $0.bLinkAgeS == 0xFFFF ? nil : $0.bLinkAgeS }
        input.clockUnsynced = health.map { ($0.flags & BtrxProtocol.FLAG_CLOCK_UNSYNCED) != 0 } ?? false
        input.droneHealthAgeS = lastHealth.flatMap { pairedPod == nil ? nil : Double(max(Int64(0), now - $0.arrivalMs)) / 1000 }
        input.healthImuOk = health.map { $0.imuOk != 0 }
        input.healthImuMissing = health.map { ($0.flags & BtrxProtocol.FLAG_IMU_MISSING) != 0 } ?? false
        input.recAgeMs = lastSteerRecAgeMs
        input.attGapMs = lastSteerAttGapMs
        input.cableLiveClear = cable.liveClear
        input.deskConnected = link.phase == .ready && !pausedForUSB
        input.droneConnected = pairedPod != nil
        input.reportsIgnored = BtrxListenSession.shared.mode == .ignore
        let explicitUncalibrated = BtrxFlagFreshness.newest([mountAck, mountHealth]) == false
        let held = BtrxImuDropoutHold.apply(input, state: imuHold, explicitUncalibrated: explicitUncalibrated)
        imuHold = held.state
        if let line = held.log { log.debug(line) }
        BtrxMountCalFeed.publish(held.input.mountCalibrated)
        return held.input
    }

    private func clearSteerSample() {
        lastSteerAtMs = nil
        lastSteerImuOk = nil
        lastSteerImuCal = nil
        lastSteerRecAgeMs = nil
        lastSteerAttGapMs = nil
        lastSteerRollX2 = nil
        lastSteerPitchX2 = nil
    }

    private func clearCalEvidence() {
        mountAck = nil
        mountHealth = nil
        mountSteer = nil
        compassAck = nil
        compassHealth = nil
        compassTrust.reset()
    }

    private var savedIgnoreSupportedNow: Bool {
        guard let pod = pairedPod else { return false }
        return BtrxProtocol.savedIgnoreSupported(lastHealth.flatMap { $0.node == pod.node ? $0.health.buildHash : nil })
    }

    private var podLearnedOwnAircraftNow: Bool {
        guard let pod = pairedPod, let h = lastHealth, h.node == pod.node else { return false }
        return (h.health.ext?.excludeFlags ?? 0) & BtrxProtocol.EXCL_DJI_OWN != 0
    }

    /// After the connect backlog drains, ask again if this link has not yet applied a live POD_KEYS.
    public func onConnectBacklogEnded() {
        guard !livePodKeysApplied else { return }
        guard let s = sender, s.isReady, let node = localNode else { return }
        log.debug("pairing: POD_KEYS re-request after connect backlog")
        s.sendFrame(to: node, frame: BtrxProtocol.podKeysRequestFrame(seq: s.nextSeq()), channel: 0)
    }

    // MARK: own aircraft (saved): STEER_MUTE op 3 / 4, FILTER_ACK (firmware 0x0106)

    /// "Own aircraft (saved)": the pod puts the address behind `srcId` on its saved ignore list.
    public func ignoreSourceSaved(_ srcId: Int) { filterAction(op: BtrxProtocol.MUTE_IGNORE, srcId: srcId, trackOwn: true) }

    /// "Remove": the pod takes the address behind `srcId` off its saved ignore list.
    public func unignoreSourceSaved(_ srcId: Int) { filterAction(op: BtrxProtocol.MUTE_UNIGNORE, srcId: srcId) }

    /// Undo of an automatic own-aircraft ignore: op 4 with the src id op 3 used.
    public func undoAutoOwnSaved(_ srcId: Int) {
        ownIgnore.undo(srcId)
        unignoreSourceSaved(srcId)
    }

    @discardableResult
    private func filterAction(op: Int, srcId: Int, trackOwn: Bool = false) -> Bool {
        let now = clock()
        let busy = pendingFilters.contains { $0.srcId == srcId && now - $0.sentMs <= Self.filterAckTimeoutMs }
        var blocked: String?
        if pairedPod == nil { blocked = "No Drone Pod is paired." }
        else if !srcReportPod() { blocked = "This app sends STEER_MUTE only to build 0x0111 or later." }
        else if !savedIgnoreSupportedNow { blocked = "The Drone Pod's firmware does not save ignored sources (needs build 0x0106). Use Own aircraft on this device." }
        else if !(sender?.isReady ?? false) { blocked = "The Desk Pod is not connected." }
        else if !(1...0xFFFF).contains(srcId) { blocked = "That source has no Drone Pod id yet." }
        else if busy { blocked = "Waiting for the Drone Pod to answer the last change to \(BtrxDeskPodText.srcIdText(srcId))." }
        else if pendingFilters.count >= Self.maxPendingFilters { blocked = "Waiting for the Drone Pod to answer earlier changes." }
        if let blocked {
            log.warn(String(format: "own aircraft (saved): %@ src=0x%04x not sent: %@", BtrxProtocol.muteOpName(op), srcId, blocked))
            filterMessage = blocked
            return false
        }
        guard let pod = pairedPod, let s = sender else { return false }
        log.debug(String(format: "own aircraft (saved): STEER_MUTE %@ src=0x%04x to %@", BtrxProtocol.muteOpName(op), srcId, BtrxClient.nodeName(pod.node)))
        s.sendFrame(to: pod.node, frame: BtrxProtocol.steerMuteFrame(seq: s.nextSeq(), podId: pod.podId, op: op, srcId: srcId), channel: channel(for: pod.node))
        pendingFilters.removeAll { $0.srcId == srcId } // an expired one not yet ticked out
        pendingFilters.append(PendingFilter(op: op, srcId: srcId, sentMs: now))
        filterMessage = op == BtrxProtocol.MUTE_IGNORE ? "Saving on the Drone Pod…" : "Removing from the Drone Pod…"
        if trackOwn && op == BtrxProtocol.MUTE_IGNORE { onOwnOp3?(srcId) }
        return true
    }

    // MARK: "Ignore all except this" (Nov 17). Same as Android.

    /// Progress of "Ignore all except this" / "Restore ignored" on the pod.
    public struct IgnoreAllStatus: Sendable, Equatable {
        public var saved: [Int], queued: Int, waiting: Int, refused: Int, overLimit: Int, removed: Int
        public var restoring: Bool, active: Bool
    }

    private var ignoreAllStatus: IgnoreAllStatus? {
        if !bulkActive && bulkSaved.isEmpty && bulkRefused == 0 && bulkOverLimit == 0 && bulkRemoved == 0 { return nil }
        return IgnoreAllStatus(saved: bulkSaved, queued: bulkQueue.count, waiting: bulkSent.count, refused: bulkRefused,
                               overLimit: bulkOverLimit, removed: bulkRemoved, restoring: bulkRestoring, active: bulkActive)
    }

    /// "Mute all except this": op 3 for each of `srcIds` (strongest first; the app already
    /// mutes all `localCount` here), at most `maxPendingFilters` waiting at a time, and no more
    /// than the pod's list holds (`filterListMax`). The ids the pod takes are recorded so
    /// `restoreIgnoreAll` removes only those.
    public func ignoreAllExcept(_ srcIds: [Int], keepId: String, localCount: Int) {
        var ids: [Int] = []
        for id in srcIds where (1...0xFFFF).contains(id) && !savedIgnores.contains(id) && !bulkSaved.contains(id)
            && bulkSent[id] == nil && !ids.contains(id) { ids.append(id) }
        log.debug("mute all except \(keepId): \(localCount) muted in the app; STEER_MUTE mute queued for \(ids.count) src_id(s) "
            + "(pod list \(podListStored ?? savedIgnores.count) of \(Self.filterListMax))")
        bulkQueue.removeAll { $0.op == BtrxProtocol.MUTE_IGNORE }
        bulkRefused = 0; bulkOverLimit = 0; bulkRemoved = 0; bulkRestoring = false
        bulkQueue += ids.map { (op: BtrxProtocol.MUTE_IGNORE, srcId: $0) }
        bulkActive = !bulkQueue.isEmpty || !bulkSent.isEmpty
        if bulkActive { pumpBulk() } else { finishBulk(force: true) }
    }

    /// Op 4 for every src id "Mute all except this" got onto the pod (and any still waiting).
    public func restoreIgnoreAll() {
        let dropped = bulkQueue.filter { $0.op == BtrxProtocol.MUTE_IGNORE }.count
        bulkQueue.removeAll { $0.op == BtrxProtocol.MUTE_IGNORE }
        var ids = bulkSaved
        for (id, op) in bulkSent.sorted(by: { $0.key < $1.key }) where op == BtrxProtocol.MUTE_IGNORE && !ids.contains(id) { ids.append(id) }
        log.debug("restore ignored: STEER_MUTE stop ignoring queued for \(ids.count) src_id(s)" + (dropped > 0 ? "; \(dropped) not sent yet, dropped" : ""))
        for id in ids where !bulkQueue.contains(where: { $0.srcId == id }) { bulkQueue.append((op: BtrxProtocol.MUTE_UNIGNORE, srcId: id)) }
        bulkRefused = 0; bulkOverLimit = 0; bulkRemoved = 0; bulkRestoring = true
        bulkActive = !bulkQueue.isEmpty || !bulkSent.isEmpty
        if bulkActive { pumpBulk() } else { finishBulk(force: true) }
    }

    /// Ignore -> Scan. `sources` is the planner set after session mutes were dropped. STEER_MUTE op 0,
    /// then whatever desired remains (own aircraft, user, launch). Own-aircraft FILTER_LIST is not this list.
    /// A down link defers op 0 until it can send. `appCount` is the cleared app-mute count.
    public func clearPodMutesForScan(_ sources: [BtrxPodMuteSync.Source], appCount: Int) {
        endPinpointTemp(BtrxPodMuteSync.reasonReset)
        log.debug("BBUI scan mute_reset app=\(appCount) pod=op0")
        let adjusted = sessionMuteSources(sources, blockedSrc: [])
        if steerMuteLinkReady && srcReportPod() {
            scanMuteResetPending = false
            sessionResetPending = nil
            muteResetAtMs = clock()
            applyMuteStep(mutePlanner.onScanMuteReset(nowMs: clock(), sources: adjusted))
            log.debug(BtrxPodMuteSync.resetLog(reason: BtrxPodMuteSync.reasonScan, trigger: BtrxPodMuteSync.triggerScan, podTMs: lastSrcTMs, prevTMs: nil, podMute: lastPodMuteCount, held: muteAcks.heldIds().count))
        } else {
            _ = mutePlanner.remember(adjusted)
            scanMuteResetPending = true
        }
    }

    /// Old name. Session mutes are already gone; this only asks the pod for op 0. `rowSrcIds` is unused.
    public func clearSavedIgnoresForScan(rowSrcIds: [Int], savedRows: Int) {
        _ = rowSrcIds
        clearPodMutesForScan([], appCount: savedRows)
    }

    private var steerMuteLinkReady: Bool {
        pairedPod != nil && link.phase == .ready && (sender?.isReady ?? false)
    }

    /// Sends a deferred scan op 0 once the link can take it. A reset inside 2 s waits.
    private func flushScanMuteReset() {
        guard scanMuteResetPending, steerMuteLinkReady else { return }
        if BtrxTime.muteResetBlocked(now: clock(), at: muteResetAtMs) { return }
        scanMuteResetPending = false
        muteResetAtMs = clock()
        applyMuteStep(mutePlanner.onScanMuteReset(nowMs: clock()))
        log.debug(BtrxPodMuteSync.resetLog(reason: BtrxPodMuteSync.reasonScan, trigger: BtrxPodMuteSync.triggerScan, podTMs: lastSrcTMs, prevTMs: nil, podMute: lastPodMuteCount, held: muteAcks.heldIds().count))
    }

    private var podListFull: Bool {
        (podListStored ?? savedIgnores.count) + pendingFilters.filter { $0.op == BtrxProtocol.MUTE_IGNORE }.count >= Self.filterListMax
    }

    private func pumpBulk() {
        var i = 0
        while i < bulkQueue.count && pendingFilters.count < Self.maxPendingFilters {
            let (op, id) = bulkQueue[i]
            if pendingFilters.contains(where: { $0.srcId == id }) { i += 1; continue }
            if op == BtrxProtocol.MUTE_IGNORE && podListFull {
                let left = bulkQueue.filter { $0.op == BtrxProtocol.MUTE_IGNORE }.count
                bulkOverLimit += left
                bulkQueue.removeAll { $0.op == BtrxProtocol.MUTE_IGNORE }
                log.debug("ignore all except: the Drone Pod's list is full (\(Self.filterListMax) entries); \(left) not sent")
                i = 0
                continue
            }
            bulkQueue.remove(at: i)
            if filterAction(op: op, srcId: id) { bulkSent[id] = op }
            else {
                let left = bulkQueue.count + 1
                if !bulkRestoring { bulkRefused += left }
                log.warn("ignore all except: stopped, \(left) request(s) not sent: \(filterMessage ?? "")")
                bulkQueue.removeAll()
                break
            }
        }
        finishBulk(force: false)
    }

    private func finishBulk(force: Bool) {
        if !force && !(bulkActive && bulkQueue.isEmpty && bulkSent.isEmpty) { return }
        bulkActive = false
        let listMax = Self.filterListMax
        let msg: String
        if bulkRestoring {
            msg = "Removed \(bulkRemoved) muted source(s) from the Drone Pod" + (bulkSaved.isEmpty ? "" : "; \(bulkSaved.count) still on its list") + "."
        } else {
            msg = "Mute all except: \(bulkSaved.count) muted on the Drone Pod"
                + (bulkRefused > 0 ? ", \(bulkRefused) refused (not heard by the pod in the last 60 s)" : "")
                + (bulkOverLimit > 0 ? ", \(bulkOverLimit) left off (its list holds \(listMax))" : "")
                + " (list \(podListStored ?? savedIgnores.count) of \(listMax))."
        }
        filterMessage = msg
        if !bulkRestoring {
            let failed = bulkRefused + bulkOverLimit
            let total = bulkSaved.count + failed
            if failed > 0 && total > 0 {
                setIgnoreWarning(BtrxIgnoreWarning.bulk(failed: failed, total: total), kind: BtrxIgnoreWarning.KIND_BULK, srcId: 0)
            } else if ignoreWarningKind == BtrxIgnoreWarning.KIND_BULK && total > 0 {
                clearIgnoreWarning()
            }
        }
        log.debug(bulkRestoring ? "restore ignored: done: \(msg)" : "ignore all except: done: \(msg)")
    }

    private func bulkStop(forget: Bool, why: String?) {
        if bulkActive, let why { log.warn("ignore all except: stopped, \(bulkQueue.count + bulkSent.count) request(s) dropped: \(why)") }
        bulkQueue.removeAll(); bulkSent.removeAll(); bulkActive = false
        if forget { bulkSaved.removeAll(); bulkRefused = 0; bulkOverLimit = 0; bulkRemoved = 0; bulkRestoring = false; podListStored = nil }
    }

    private func onFilterAck(_ ack: BtrxProtocol.FilterAck, frameFlags: Int) {
        typealias P = BtrxProtocol
        let wantOp: Int? = ack.op == P.FILTER_OP_ADD ? P.MUTE_IGNORE : ack.op == P.FILTER_OP_REMOVE ? P.MUTE_UNIGNORE : nil
        let idx: Int?
        if wantOp == nil || ack.srcId == 0 { idx = nil }           // op 0 replace / 0x0107 FILTER_LIST answer: not ours
        else if let sid = ack.srcId { idx = pendingFilters.firstIndex { $0.srcId == sid && $0.op == wantOp } }   // 0x0107: by echoed id
        else { idx = pendingFilters.firstIndex { $0.op == wantOp } } // 0x0106: oldest waiting request of that op
        guard let idx else {
            log.debug("own aircraft (saved): FILTER_ACK op=\(ack.op) ok=\(ack.ok) stored=\(ack.stored) src_id=\(ack.srcId.map { String(format: "0x%04x", $0) } ?? "none") matches no request out; ignored")
            return
        }
        let pend = pendingFilters.remove(at: idx)
        podListStored = ack.stored
        let id = BtrxDeskPodText.srcIdText(pend.srcId)
        log.debug(String(format: "own aircraft (saved): FILTER_ACK op=%d ok=%d list_crc=0x%04x stored=%d flags=0x%02x for src=0x%04x (%@)",
                        ack.op, ack.ok, ack.listCrc, ack.stored, frameFlags, pend.srcId, ack.srcId != nil ? "by src_id" : "6-byte ack, oldest waiting"))
        let added = pend.op == P.MUTE_IGNORE
        if let line = ownIgnore.onAck(srcId: pend.srcId, ok: ack.ok, listFull: ack.stored >= Self.filterListMax, nowMs: clock()) {
            log.debug(line)
            if ack.ok == 1 { onOwnSaved?(pend.srcId) }
        }
        if ack.ok == 1 {
            let changed = added ? savedIgnores.insert(pend.srcId).inserted : savedIgnores.remove(pend.srcId) != nil
            if changed { onSavedIgnores(savedIgnores.sorted()) }
            filterMessage = added ? "Saved \(id) on the Drone Pod (\(ack.stored) of \(Self.filterListMax) saved)."
                : "Removed \(id) from the Drone Pod (\(ack.stored) of \(Self.filterListMax) saved)."
            if added && ignoreWarningKind == BtrxIgnoreWarning.KIND_SRC && ignoreWarningSrc == pend.srcId { clearIgnoreWarning() }
        } else if added {
            filterMessage = "The Drone Pod did not save \(id): it saves only a source heard in the last 60 s, and holds \(Self.filterListMax)."
            if bulkSent[pend.srcId] == nil {
                setIgnoreWarning(BtrxIgnoreWarning.refused(id), kind: BtrxIgnoreWarning.KIND_SRC, srcId: pend.srcId)
            }
        } else if ack.srcId == nil {
            // 0x0106: op 4 resolves the id in its live table only; the saved row stays (Remove again on 0x0107).
            filterMessage = "The Drone Pod no longer tracks \(id), so it could not remove it; that needs Drone Pod firmware 0x0107. It stays in this list."
        } else {
            // 0x0107: op 4 removes every saved entry ignored under that id; ok=0 means none was on the pod.
            if savedIgnores.remove(pend.srcId) != nil { onSavedIgnores(savedIgnores.sorted()) }
            filterMessage = "The Drone Pod had nothing saved under \(id); removed from this list."
        }
        if let op = bulkSent.removeValue(forKey: pend.srcId) {
            if op == P.MUTE_IGNORE {
                if ack.ok == 1 { if !bulkSaved.contains(pend.srcId) { bulkSaved.append(pend.srcId) } } else { bulkRefused += 1 }
            } else if let k = bulkSaved.firstIndex(of: pend.srcId) { bulkSaved.remove(at: k); bulkRemoved += 1 }
            pumpBulk()
        }
    }

    /// The user dismissed the ignore warning. It stays gone until another failure.
    public func dismissIgnoreWarning() { clearIgnoreWarning() }

    /// Active Bluetooth scanning. Stores, persists, and sends SCAN_CFG when the Drone Pod link is ready.
    public func setActiveScan(_ on: Bool) {
        activeScanRequested = on
        onActiveScanChanged(on)
        log.info("Active Bluetooth scanning: \(on ? "on" : "off") (setting)")
        scanWarning = nil
        scanAckRetries = 0
        sendScan(reason: "setting changed")
    }

    /// The user dismissed the scanning warning. It stays gone until another failure.
    public func dismissScanWarning() { scanWarning = nil }

    /// Pairing completed or the Desk Pod's table adopted the pod: send the current setting.
    private func noteScanPodAdopted() {
        scanAckRetries = 0
        sendScan(reason: "pod adopted")
        noteMuteSession(BtrxPodMuteSync.triggerLink)
    }

    /// Each time the link to the paired Drone Pod becomes READY.
    private func scanLinkReady() {
        guard pairedPod != nil else { return }
        scanAckRetries = 0
        sendScan(reason: "link ready")
        noteMuteSession(BtrxPodMuteSync.triggerLink)
    }

    /// A send still in flight is sent again on the next READY. No warning.
    private func scanLinkLost() {
        if scanPhase == .waitAck || scanPhase == .waitLink { scanPhase = .waitLink }
    }

    private func sendScan(reason: String) {
        let keepMismatch = reason == "health mismatch" || (reason == "retry" && scanHealthResend)
        if keepMismatch { scanAwaitingMismatchAck = true } else { scanHealthResend = false; scanAwaitingMismatchAck = false }
        guard pairedPod != nil else { return }
        guard link.phase == .ready, let pod = pairedPod, let s = sender, s.isReady else {
            scanPhase = .waitLink
            return
        }
        let active = activeScanRequested
        s.sendFrame(to: pod.node, frame: BtrxProtocol.scanCfgFrame(seq: s.nextSeq(), podId: pod.podId, active: active),
                    channel: channel(for: pod.node))
        log.debug("tx SCAN_CFG scan_mode=\(active ? "active" : "passive") (\(reason))")
        scanPhase = .waitAck
        scanSentAt = clock()
    }

    private func scanTick(_ now: Int64) {
        guard scanPhase == .waitAck, now - scanSentAt >= Self.scanAckTimeoutMs else { return }
        if scanAckRetries < 1 {
            scanAckRetries = 1
            sendScan(reason: "retry")
        } else {
            scanWarning = BtrxScan.warnNoAck
            scanPhase = .idle
        }
    }

    private func onScanCfgAck(_ frame: BtrxProtocol.Frame) {
        let cfg = try? BtrxProtocol.parseScanCfg(frame.payload)
        let mode: String
        switch cfg?.activeScan {
        case 0, 1: mode = "active"
        case 2: mode = "passive"
        default: mode = cfg.map { String($0.activeScan) } ?? "?"
        }
        if BtrxProtocol.scanCfgAckRefused(flags: frame.flags) {
            log.debug("rx SCAN_CFG_ACK scan_mode=\(mode) refused")
            if scanPhase == .waitAck {
                scanWarning = BtrxScan.warnRefused
                scanPhase = .idle
            }
            return
        }
        let changed = cfg?.result == 1
        log.debug("rx SCAN_CFG_ACK scan_mode=\(mode) \(changed ? "applied-with-change" : "ok")")
        guard scanPhase == .waitAck || scanWarning != nil else { return }
        scanWarning = nil
        scanAckRetries = 0
        if !scanAwaitingMismatchAck { scanHealthResend = false }
        scanAwaitingMismatchAck = false
        switch cfg?.activeScan {
        case 0, 1: scanAckedActive = true
        case 2: scanAckedActive = false
        default: break
        }
        scanPhase = .waitHealth
    }

    /// HEALTH from the paired pod. The first ACTIVE or PASSIVE report after an OK ack is authoritative.
    private func onScanHealth(_ h: BtrxProtocol.Health) {
        let mode = BtrxScan.modeFromHealth(scanning: h.scanning, keyState: h.keyState)
        if mode != podScanMode {
            podScanMode = mode
            log.debug("Drone Pod scan mode: \(BtrxScan.modeLogName(mode)) (HEALTH key_state)")
        }
        if scanModeMatches(mode) {
            scanWarning = nil
            if scanPhase == .waitHealth { scanPhase = .idle; scanHealthResend = false }
            return
        }
        guard scanPhase == .waitHealth else { return }
        if mode == .NOT_SCANNING || mode == .UNKNOWN {
            scanPhase = .idle
            return
        }
        if !scanHealthResend {
            scanHealthResend = true
            scanAckRetries = 0
            sendScan(reason: "health mismatch")
            return
        }
        scanWarning = activeScanRequested ? BtrxScan.warnMismatchPassive : BtrxScan.warnMismatchActive
        scanPhase = .idle
    }

    private func scanModeMatches(_ mode: BtrxScanMode) -> Bool {
        (activeScanRequested && mode == .ACTIVE) || (!activeScanRequested && mode == .PASSIVE)
    }

    /// Forget / unpair. The setting itself stays.
    private func clearScanSync() {
        scanWarning = nil
        scanPhase = .idle
        scanAckRetries = 0
        scanHealthResend = false
        scanAwaitingMismatchAck = false
        scanAckedActive = nil
        podScanMode = .UNKNOWN
    }

    /// SIGNAL_ACK to the paired Drone Pod, on the same channel as steer mute. Only while the
    /// link is READY and the pod speaks build 0x0111. True when the frame was queued.
    @discardableResult
    public func sendSignalAck(op: Int, pairs: [BtrxRc37Wire.SignalPair]) -> Bool {
        if pairs.isEmpty { return false }
        guard let pod = pairedPod, srcReportPod(), link.phase == .ready, let s = sender, s.isReady else { return false }
        let chunk = Array(pairs.prefix(BtrxProtocol.maxSignalAckPairs(channel: 1)))
        s.sendFrame(to: pod.node, frame: BtrxProtocol.signalAckFrame(seq: s.nextSeq(), podId: pod.podId, op: op, pairs: chunk), channel: channel(for: pod.node))
        let name = op == BtrxProtocol.sackHave ? "have" : "need-full"
        log.debug("tx SIGNAL_ACK op=\(name) n=\(chunk.count)")
        return true
    }

    private func ignoresWaiting() -> Bool {
        pendingFilters.contains { $0.op == BtrxProtocol.MUTE_IGNORE }
            || bulkQueue.contains { $0.op == BtrxProtocol.MUTE_IGNORE }
            || bulkSent.contains { $0.value == BtrxProtocol.MUTE_IGNORE }
    }

    private func setIgnoreWarning(_ text: String, kind: Int, srcId: Int) {
        ignoreWarning = text
        ignoreWarningKind = kind
        ignoreWarningSrc = srcId
    }

    private func clearIgnoreWarning() {
        ignoreWarning = nil
        ignoreWarningKind = BtrxIgnoreWarning.KIND_NONE
        ignoreWarningSrc = 0
    }

    private var steeringLinkUp: Bool { pairedPod != nil && link.phase == .ready && sender != nil }

    // MARK: steering actions

    /// "Mute": STEER_MUTE op 1 for the current steering source, to the paired pod.
    public func muteSteeringSource() {
        guard let pod = pairedPod else { log.warn("steering: Mute not sent: no paired Drone Pod"); return }
        guard let v = steering.view(nowMs: clock()), v.canMute else { log.warn("steering: Mute not sent: no current steering source"); return }
        guard let s = sender, s.isReady else { log.warn("steering: Mute not sent: the Desk Pod is not connected"); return }
        guard srcReportPod() else { log.warn("steering: Mute not sent: Drone Pod firmware is older than 0x0111"); return }
        log.info("steering: STEER_MUTE mute src=\(v.srcId) to \(BtrxClient.nodeName(pod.node))")
        s.sendFrame(to: pod.node, frame: BtrxProtocol.steerMuteFrame(seq: s.nextSeq(), podId: pod.podId, op: BtrxProtocol.MUTE_ADD, srcId: v.srcId), channel: channel(for: pod.node))
        muteAcks.noteSend(op: BtrxProtocol.MUTE_ADD, srcId: v.srcId, nowMs: clock())
    }

    // MARK: bearing map layer (docs/btrx/BEARING-LAYER-spec.md section 7)

    public static let bearingFromOther = 0, bearingFromPod = 1, bearingFromDesk = 2

    /// Where a frame comes from, for the bearing layer: the paired Drone Pod's node (backlog
    /// included: the layer judges frames by window time), the Desk Pod itself (its own
    /// HEALTH), or neither. Same as Android's `bearingOrigin`.
    public func bearingOrigin(_ frame: BtrxProtocol.Frame, meta: BtrxRadioMeta) -> Int {
        if let local = localNode, meta.fromNode == local { return Self.bearingFromDesk }
        guard let paired = pairedPod, meta.fromNode == paired.node else { return Self.bearingFromOther }
        return frame.podId == 0 || frame.podId == paired.podId ? Self.bearingFromPod : Self.bearingFromOther
    }

    /// TIME_PING to the paired Drone Pod (spec 3.2). False with no paired pod or no ready link.
    @discardableResult
    public func sendTimePing(pingSeq: Int, t1Ms: UInt32) -> Bool {
        guard let pod = pairedPod, let s = sender, s.isReady else { return false }
        s.sendFrame(to: pod.node, frame: BtrxProtocol.timePingFrame(seq: s.nextSeq(), podId: pod.podId, pingSeq: pingSeq, t1Ms: t1Ms), channel: channel(for: pod.node))
        return true
    }

    /// Debug switch on the Desk Pod screen; off by default until the bench roll check.
    public func setSteeringRollCorrection(_ on: Bool) {
        if steering.rollCorrection != on { log.debug("steering: roll correction \(on ? "on" : "off") (debug)") }
        steering.rollCorrection = on
    }

    // MARK: IMU calibration actions (design doc section 29.3)

    /// "Calibrate" / "Start again": the level step at once.
    public func startImuCal() {
        logUiTap("imu_calibrate")
        imuCalAction { imuCal.start(nowMs: clock()) }
    }

    /// "Start starboard step" / "Retry starboard step": the countdown, then the starboard-down step (from ``tick()``).
    public func startImuCalStarboard() {
        logUiTap("imu_starboard")
        if let blocked = imuCalBlocked {
            log.warn("imu cal: starboard step not started: \(blocked)")
            imuCal.notSent(nil, reason: blocked)
        } else if imuCal.startStarboard(nowMs: clock()) {
            log.debug("imu cal: starboard step countdown")
        }
    }

    /// "Check": which calibration the pod uses.
    public func checkImuCal() {
        logUiTap("imu_check")
        imuCalAction { imuCal.check(nowMs: clock()) }
    }

    /// "Clear saved calibration": back to the mounting set in the pod's build.
    public func clearImuCal() {
        logUiTap("imu_clear")
        imuCalAction { imuCal.clear(nowMs: clock()) }
    }

    /// "Cancel calibration": ends the flow; nothing is sent.
    public func cancelImuCal() {
        logUiTap("imu_cancel")
        if BtrxImuCal.flowSteps.contains(imuCal.currentStep) { log.debug("imu cal: cancelled by the operator at \(imuCal.currentStep.rawValue)") }
        imuCal.cancel()
    }

    /// "Close": ends a finished calibration result.
    public func closeImuCalResult() {
        logUiTap("imu_close")
        imuCal.close()
    }

    /// "Start compass session". `airframe` stays 0: this app has no airframe concept yet,
    /// so the request is the 2-byte form (no airframe tag). Sent only because the operator tapped.
    public func startImuCalCompass() {
        logUiTap("compass_start")
        imuCalAction { imuCal.startCompass(nowMs: clock(), airframe: 0) }
    }

    /// "Stop without saving". Sent only because the operator tapped. Ending early saves nothing.
    /// `logTap` is false when the screen already logged `compass_end` before the confirm dialog.
    public func endImuCalCompass(logTap: Bool = true) {
        if logTap { logUiTap("compass_end") }
        imuCalAction { imuCal.endCompass(nowMs: clock()) }
    }

    /// "Close" on a finished compass result. Sends nothing.
    public func closeImuCalCompass() { imuCal.closeCompass() }

    private func imuCalAction(_ start: () -> BtrxImuCal.Request?) {
        if let blocked = imuCalBlocked {
            log.warn("imu cal: not sent: \(blocked)")
            imuCal.notSent(nil, reason: blocked)
        } else if let r = start() {
            sendImuCal(r)
        }
    }

    /// Why IMU_CAL cannot go out now, or nil.
    private var imuCalBlocked: String? {
        if pairedPod == nil { return "No Drone Pod is paired. Pair it first." }
        if !(sender?.isReady ?? false) { return "The Desk Pod is not connected." }
        return nil
    }

    private func sendImuCal(_ r: BtrxImuCal.Request) {
        guard let pod = pairedPod, let s = sender, s.isReady else {
            let reason = imuCalBlocked ?? "No Drone Pod is paired."
            log.warn("imu cal: \(BtrxProtocol.imuCalOpName(r.op)) not sent: \(reason)")
            imuCal.notSent(r, reason: reason)
            return
        }
        log.debug("imu cal: IMU_CAL \(BtrxProtocol.imuCalOpName(r.op)) tag=\(r.tag) to \(BtrxClient.nodeName(pod.node))")
        imuCal.rememberTarget(r, node: pod.node, podId: pod.podId)
        s.sendFrame(to: pod.node, frame: BtrxProtocol.imuCalFrame(seq: s.nextSeq(), podId: pod.podId, op: r.op, tag: r.tag, airframe: r.airframe), channel: channel(for: pod.node))
    }

    /// "Clear mutes": STEER_MUTE op 0, to the paired pod.
    public func clearSteeringMutes() {
        guard let pod = pairedPod else { log.warn("steering: Clear mutes not sent: no paired Drone Pod"); return }
        guard let s = sender, s.isReady else { log.warn("steering: Clear mutes not sent: the Desk Pod is not connected"); return }
        guard srcReportPod() else { log.warn("steering: Clear mutes not sent: Drone Pod firmware is older than 0x0111"); return }
        log.info("steering: STEER_MUTE clear to \(BtrxClient.nodeName(pod.node))")
        s.sendFrame(to: pod.node, frame: BtrxProtocol.steerMuteFrame(seq: s.nextSeq(), podId: pod.podId, op: BtrxProtocol.MUTE_CLEAR), channel: channel(for: pod.node))
        muteAcks.noteSend(op: BtrxProtocol.MUTE_CLEAR, srcId: 0, nowMs: clock())
        applyMuteStep(mutePlanner.onManualClear(nowMs: clock()))
    }

    /// While pinpoint holds `srcId`, category and session mutes for it are not sent to the pod. 0 clears.
    public func setPinpointExempt(_ srcId: Int) { mutePlanner.setExemptSrc(srcId) }

    /// Went-quiet card candidates stay off the Pinpoint temp mute. User mutes stay.
    @discardableResult
    public func setRotateExempt(_ ids: Set<Int>) -> Bool { mutePlanner.setRotateExempt(ids) }

    /// Pinpoint opened or switched. The next mute push fills spare slots and logs the start line.
    public func armPinpointTemp(target: Int) { mutePlanner.armPinpointTemp(target: target) }

    /// A merged track keeps its picker place.
    public func retargetTrack(_ alias: [UInt64: UInt64]) { pinpointLists.retarget(alias) }

    public var pinpointTempActive: Bool { mutePlanner.tempActive }

    /// Temporary mutes, including ones that did not fit on the pod. Hidden from user lists.
    public func pinpointTempSrcIds() -> Set<Int> { mutePlanner.tempSrcIds() }

    /// SRC_REPORT or NEW_SIGNAL id while Pinpoint's temporary mute is on.
    public func notePinpointFresh(srcId: Int, rssiDbm: Int?) {
        applyMuteStep(mutePlanner.notePinpointFresh(srcId: srcId, rssiDbm: rssiDbm, nowMs: clock()))
    }

    /// Pinpoint ended. Restores the user's mute set. Disconnect keeps the open source exempt.
    @discardableResult
    public func endPinpointTemp(_ reason: String) -> BtrxPodMuteSync.Step {
        let temps = mutePlanner.tempSrcIds()
        let send = steerMuteLinkReady && reason != BtrxPodMuteSync.reasonDisconnect
        let step = mutePlanner.endPinpointTemp(reason: reason, nowMs: clock(), send: send)
        applyMuteStep(step)
        let kept = mutePlanner.keptIds()
        for id in temps where !kept.contains(id) { muteAcks.markNotHeld(id) }
        return step
    }

    private let pinpointLists = BtrxPinpoint.Lists()
    /// Picker, pinpoint panel, or Mute… menu. Report feeds do no list work while this is false.
    public var pinpointListsOpen: Bool { pinpointLists.open }
    /// How many times a report or an open/Refresh was allowed to build the lists.
    public var pinpointListBuilds: Int { pinpointLists.builds }
    /// Picker rows last stored. Order is frozen while the picker is open.
    public var pinpointPickerRows: [BtrxPinpoint.PickerRow] { pinpointLists.rows }
    /// Sources heard since the picker froze its order. Cleared on Refresh and when the picker closes.
    public var pinpointPendingNew: Int { pinpointLists.pendingNew }

    /// SRC_REPORT hook. Closed: no list work. Open: the caller may store values; order stays until Refresh.
    public func notePinpointReport() -> Bool { pinpointLists.onReport() }

    /// Picker opened or closed. Opening returns true so the caller ranks once.
    public func setPinpointPickerOpen(_ open: Bool) -> Bool { pinpointLists.setPicker(open) }

    /// Pinpoint panel. Opening returns true for one immediate build.
    public func setPinpointPanelOpen(_ open: Bool) -> Bool { pinpointLists.setPanel(open) }

    /// Mute… menu. Same rebuild rule as the picker and the panel.
    public func setMuteMenuOpen(_ open: Bool) -> Bool { pinpointLists.setMuteMenu(open) }

    /// Re-rank. The button is on the picker, so this is false while the picker is closed.
    public func notePinpointRefresh() -> Bool { pinpointLists.noteRefresh() }

    /// Stores the ranked union. Does nothing while every surface is closed.
    public func storePinpointRanked(_ ranked: [BtrxPinpoint.PickerRow], resort: Bool) {
        pinpointLists.store(ranked: ranked, resort: resort)
    }

    /// Queue MUTE_REMOVE for the exempt source from the last mute set, when the link can send.
    public func rebasePinpointExempt() {
        if steerMuteLinkReady && srcReportPod() {
            applyMuteStep(mutePlanner.rebaseExempt(nowMs: clock()))
        } else {
            applyMuteStep(mutePlanner.stageExempt())
        }
    }

    /// True once if the last mute diff queued MUTE_REMOVE for `srcId`.
    public func takePinpointRemove(_ srcId: Int) -> Bool { mutePlanner.takeRemove(srcId) }

    /// Kept planner slots, and the src ids MUTE_ACK has confirmed. A mute is on the pod only when acked.
    public func podMuteHeld() -> BtrxPodMuteSync.Held {
        BtrxPodMuteSync.Held(kept: mutePlanner.keptIds(), acked: muteAcks.heldIds())
    }

    /// Bearing snapshot (≤ 1 Hz): recompute the pod mute list and send the diff. Returns the warning lines.
    /// `blockedSrc` is "Not mine": those sources get neither op 3 nor an own-aircraft op 1.
    /// While a scan op 0 is waiting for the link, this only remembers the set.
    public func noteBearingMutes(_ sources: [BtrxPodMuteSync.Source], blockedSrc: Set<Int> = []) -> [String] {
        let rows = sessionMuteSources(sources, blockedSrc: blockedSrc)
        if scanMuteResetPending {
            _ = mutePlanner.remember(rows)
            flushScanMuteReset()
            return []
        }
        let step = mutePlanner.push(nowMs: clock(), sources: rows)
        applyMuteStep(step)
        return []
    }

    /// Own-aircraft saved filter (op 3) instead of a mute slot when the pod keeps that list.
    private func sessionMuteSources(_ sources: [BtrxPodMuteSync.Source], blockedSrc: Set<Int>) -> [BtrxPodMuteSync.Source] {
        let own = ownIgnore.note(nowMs: clock(), sources: sources, blocked: blockedSrc,
                                 savedIgnore: savedIgnoreSupportedNow, podLearned: podLearnedOwnAircraftNow)
        var rows = sources
        if !own.suppressMute.isEmpty {
            rows = rows.map { s in
                guard own.suppressMute.contains(s.srcId), s.prio == BtrxPodMuteSync.prioOwn else { return s }
                var copy = s
                copy.prio = nil
                return copy
            }
        }
        for req in own.send {
            if filterAction(op: BtrxProtocol.MUTE_IGNORE, srcId: req.srcId, trackOwn: true) {
                log.debug(BtrxOwnIgnore.line(src: req.srcId, label: req.label, result: req.result))
            } else {
                ownIgnore.revert(req.srcId)
            }
        }
        return rows
    }

    public func setReadDeviceInfo(_ on: Bool) {
        readDeviceInfo = on
        if !on && srcReportPod() { sendGattq(on: false) }
        if on { gattqSentAt = 0 }
    }

    public func setIncludePrivateAddresses(_ on: Bool) {
        includePrivateAddresses = on
        gattqSentAt = 0
    }

    private func maybeSendGattq(_ h: BtrxProtocol.Health, now: Int64) {
        guard srcReportPod() else { return }
        let restarted = gattqUptime != nil && h.uptimeS < gattqUptime!
        gattqUptime = h.uptimeS
        if restarted {
            resendGattq()
            return
        }
        let onBit = h.gattqState.map { $0 & BtrxProtocol.gattqOn != 0 }
        if !readDeviceInfo {
            if onBit == true && now - gattqSentAt >= 10_000 { _ = sendGattq(on: false) }
            return
        }
        let need = gattqSentAt == 0 || onBit == false
        if need && now - gattqSentAt >= 10_000 { _ = sendGattq(on: true) }
    }

    /// Reconnect or pod restart. The 2 s protect debounce does not hold this send.
    private func resendGattq() {
        let id = gattqProtect.flush() ?? gattqProtect.protectId(steering.currentSrc)
        _ = sendGattq(on: readDeviceInfo, protectId: id)
    }

    private func noteGattqTarget(now: Int64) {
        guard let id = gattqProtect.onTarget(steering.currentSrc, nowMs: now) else { return }
        // A GATTQ_CFG on=1 now would cancel the pending one-shot on the pod.
        if targetedQuery.busy { return }
        _ = sendGattq(on: readDeviceInfo, protectId: id)
    }

    private let targetedQuery = BtrxQueryDetails.Pending()
    /// Result or timeout text of a targeted details query, for the UI.
    public var onQueryDetailsNotice: ((String) -> Void)?

    /// Query Details: GATTQ_CFG on = 2 for one source. Returns the text to show now:
    /// in flight when sent, otherwise why it was not sent.
    public func queryDetails(srcId: Int) -> String {
        let now = clock()
        let pod = pairedPod
        let connected = pod != nil && link.phase == .ready && (sender?.isReady ?? false) && !pairedQuiet(now)
        let build = lastHealth.flatMap { h in pod != nil && h.node == pod!.node ? h.health.buildHash : nil }
        if let gate = BtrxQueryDetails.gate(droneConnected: connected, droneBuild: build, srcId: srcId, busy: targetedQuery.busy) {
            return gate
        }
        guard let pod, let s = sender else { return BtrxQueryDetails.sendFailed }
        let flags = includePrivateAddresses ? BtrxProtocol.gattqFIncludeRpa : 0
        s.sendFrame(to: pod.node, frame: BtrxRc37Wire.gattqTargetedFrame(seq: s.nextSeq(), podId: pod.podId, srcId: srcId, minRssi: 0, flags: flags), channel: channel(for: pod.node))
        targetedQuery.start(srcId, nowMs: now)
        // Hold the periodic on = 1 resend off while the one-shot runs.
        gattqSentAt = now
        log.debug(String(format: "tx GATTQ_CFG on=2 min_rssi=0 per_min=0 flags=0x%02x src=0x%04x", flags, srcId))
        return BtrxQueryDetails.inFlight
    }

    /// NEW_SIGNAL entries from the bearing layer. Ends a pending targeted query on its TLV 0x10.
    public func onQueryDetailsSignal(_ entries: [BtrxRc37Wire.NewSignalEntry]) {
        for e in entries {
            guard let st = e.devInfoStatus, targetedQuery.matches(e.srcId, hasStatus: true) else { continue }
            targetedQuery.clear()
            gattqResumeWanted = true
            let details = BtrxQueryDetails.detailsText(manufacturer: e.manufacturer, model: e.model, serial: e.serial, firmware: e.firmware, hardware: e.hardware)
            log.debug(String(format: "query details src=0x%04x status=%d %@", e.srcId, st.status, BtrxRc37Wire.devInfoStatusName(st.status)))
            onQueryDetailsNotice?(BtrxQueryDetails.resultText(status: st.status, details: details))
            resumeGattqAfterQuery()
            return
        }
    }

    private func expireTargetedQuery() {
        if let text = targetedQuery.expire(nowMs: clock()) {
            log.debug("query details timed out")
            gattqResumeWanted = true
            onQueryDetailsNotice?(text)
        }
    }

    /// The Desk Pod link dropped or the Drone Pod was unpaired while a targeted query was pending.
    /// The answer can no longer arrive: end the query and tell the UI, and restore pod-wide
    /// GATTQ once the pod is reachable again.
    private func endTargetedQueryOnDisconnect() {
        guard targetedQuery.busy else { return }
        targetedQuery.clear()
        gattqResumeWanted = true
        log.debug("query details ended: disconnected")
        onQueryDetailsNotice?(BtrxQueryDetails.notConnected)
    }

    /// Set when a targeted query ends; pod-wide GATTQ (on=1) is off on the pod until the app sends it again.
    private var gattqResumeWanted = false

    /// After a targeted query ends (result, timeout, or disconnect), send GATTQ_CFG on=1 again with
    /// the latest desired protect target. Held until the pod can be reached.
    private func resumeGattqAfterQuery() {
        guard gattqResumeWanted, !targetedQuery.busy else { return }
        let id = gattqProtect.flush() ?? gattqProtect.protectId(steering.currentSrc)
        _ = sendGattq(on: readDeviceInfo, protectId: id)
    }

    @discardableResult
    private func sendGattq(on: Bool, protectId: Int? = nil) -> Bool {
        // Every background GATTQ_CFG (on=1 or on=0) waits while a targeted on=2 query is pending:
        // the pod replaces its query state with any later cfg, which would cancel the one-shot.
        if targetedQuery.busy { return false }
        guard srcReportPod(), let pod = pairedPod, link.phase == .ready, let s = sender, s.isReady else { return false }
        let id = protectId ?? gattqProtect.protectId(steering.currentSrc)
        let flags = on && includePrivateAddresses ? BtrxProtocol.gattqFIncludeRpa : 0
        s.sendFrame(to: pod.node, frame: BtrxProtocol.gattqCfgFrame(seq: s.nextSeq(), podId: pod.podId, on: on, minRssi: 0, perMin: 0, flags: flags, protectId: id), channel: channel(for: pod.node))
        let now = clock()
        gattqSentAt = now
        gattqProtect.commit(id, nowMs: now)
        gattqResumeWanted = false
        log.debug(String(format: "tx GATTQ_CFG on=%d min_rssi=0 per_min=0 flags=0x%02x protect=0x%04x", on ? 1 : 0, flags, id))
        return true
    }

    private func srcReportPod() -> Bool {
        if case .OK = podBuild.status(nowMs: clock()) { return true }
        return false
    }

    private func noteRetired(_ frame: BtrxProtocol.Frame, nowMs: Int64) {
        if retiredLogged.insert(frame.type).inserted {
            log.debug(String(format: "rx retired %@ (0x%02x) from !%08x dropped: this app speaks build 0x0111", BtrxProtocol.typeName(frame.type), frame.type, frame.podId))
        }
        if pairedPod != nil { podBuild.onRetired(type: frame.type, nowMs: nowMs) }
    }

    /// Bearing layer's app-picked target for this SRC_REPORT.
    public func onSrcSample(_ sample: BtrxSteerSample, _ report: BtrxRc37Wire.SrcReport, arrivalMs: Int64) {
        applySteer(sample, report, arrivalMs)
    }

    /// The old src id was muted by the user (op 1) or was own aircraft (op 3).
    public func carryDeviceLink(op: Int, srcId: Int) {
        switch op {
        case BtrxProtocol.MUTE_ADD:
            applyMuteStep(mutePlanner.carryUserMute(srcId: srcId, nowMs: clock()))
        case BtrxProtocol.MUTE_IGNORE:
            if ownIgnore.adopt(srcId) {
                if !filterAction(op: BtrxProtocol.MUTE_IGNORE, srcId: srcId, trackOwn: true) { ownIgnore.revert(srcId) }
            }
        default: break
        }
    }

    private func applySteer(_ sample: BtrxSteerSample, _ report: BtrxRc37Wire.SrcReport, _ arrivalMs: Int64) {
        let restarted = pairedPod != nil && steering.onSteer(sample, nowMs: arrivalMs)
        if restarted {
            let held = muteAcks.heldIds().count
            muteAcks.resetHeld()
            noteMuteSession(BtrxPodMuteSync.triggerSrcT, podTMs: sample.podTMs, podMute: report.muteCount, held: held)
            // Adopt the target onSteer just took, then send it. A held previous id is not the one to protect.
            _ = gattqProtect.onTarget(steering.currentSrc, nowMs: arrivalMs)
            resendGattq()
        } else {
            noteGattqTarget(now: arrivalMs)
        }
        if mutePlanner.tempActive {
            for r in report.records where r.srcId != 0 {
                let rssi = [r.rssiPort, r.rssiStbd].compactMap { $0 }.max()
                applyMuteStep(mutePlanner.notePinpointFresh(srcId: r.srcId, rssiDbm: rssi, nowMs: clock()))
            }
        }
        if pairedPod != nil {
            notePodMuteSrc(sample, report)
            imuCal.onSteer(imuOk: sample.imuOk, imuCal: sample.imuCal)
            lastSteerAtMs = arrivalMs
            lastSteerImuOk = sample.imuOk
            lastSteerImuCal = sample.imuCal
            lastSteerRecAgeMs = sample.recAgeMs
            lastSteerAttGapMs = sample.attGapMs
            lastSteerRollX2 = sample.rollX2
            lastSteerPitchX2 = sample.pitchX2
            mountSteer = BtrxTimedFlag(value: sample.imuCal, atMs: arrivalMs)
        }
    }

    private func localTargetId(_ st: BtrxRc37Wire.SrcReport) -> Int {
        var cands: [BtrxSrcTarget.Cand] = []
        for r in st.records {
            if r.age == 255 { continue }
            guard let best = BtrxSrcTarget.bestRssi(port: r.rssiPort, stbd: r.rssiStbd) else { continue }
            cands.append(BtrxSrcTarget.Cand(srcId: r.srcId, bestRssi: best, readingMs: r.readingMs(st.tMs)))
        }
        return steerTarget.pick(cands, focusedSrcId: 0, reportMs: st.tMs)
    }

    private func onSrcReport(_ frame: BtrxProtocol.Frame, _ meta: BtrxRadioMeta) {
        guard let st = try? BtrxProtocol.parseSrcReport(frame.payload) else {
            if pairedPod != nil { podBuild.onSrcReportOrNewSignal(nowMs: meta.arrivalMs) }
            return
        }
        if pairedPod != nil {
            if let last = lastSrcTMs, st.tMs < last { podBuild.reset() }
            podBuild.onSrcReportOrNewSignal(nowMs: meta.arrivalMs)
        }
        detectTimes.append(meta.arrivalMs)
        lastDetectMs = meta.arrivalMs
        trimDetects(meta.arrivalMs)
        sawSrcReport = true
        if !meta.backlog {
            let port = st.records.contains { $0.rssiPort != nil }
            if let line = cable.onSrcReport(portRssi: port, portSilent: st.portSilent, nowMs: meta.arrivalMs) { log.debug(line) }
        }
        srcUnsent = st.unsent
        if let prev = prevLost { srcLost += (st.lost - prev) & 0xFF }
        prevLost = st.lost
        lastPodMuteCount = st.muteCount
        if let last = lastSrcTMs, st.tMs < last {
            let held = muteAcks.heldIds().count
            lastSrcRseq = nil
            steerTarget.reset()
            attitudeHold.reset()
            muteAcks.resetHeld()
            noteMuteSession(BtrxPodMuteSync.triggerSrcT, podTMs: st.tMs, prevTMs: last, podMute: st.muteCount, held: held)
        }
        lastSrcTMs = st.tMs
        if st.n > 0 {
            if let prev = lastSrcRseq {
                let gap = (st.rseq - prev - 1) & 0xFF
                if (1...50).contains(gap) { srcMissed += gap }
            }
            lastSrcRseq = st.rseq
        }
        if !enginePicksTarget {
            applySteer(BtrxSteerSample.fromReport(st, targetId: localTargetId(st), hold: attitudeHold, arrivalMs: meta.arrivalMs), st, meta.arrivalMs)
        }
        if srcReportPod() && muteAcks.noteMuteCount(st.muteCount, nowMs: meta.arrivalMs) {
            let held = muteAcks.heldIds().count
            log.debug(BtrxMuteAckTrack.clearedLine(podCount: st.muteCount, held: held))
            muteAcks.resetHeld()
            noteMuteSession(BtrxPodMuteSync.triggerMuteCount, podTMs: st.tMs, prevTMs: lastSrcTMs, podMute: st.muteCount, held: held)
        }
        let due = muteAcks.due(nowMs: meta.arrivalMs)
        for g in due.gaveUp { log.debug(BtrxMuteAckTrack.giveUpLine(op: g.op, srcId: g.srcId)) }
        for r in due.resend { enqueueMute(op: r.op, srcId: r.srcId) }
    }

    private func onMuteAck(_ frame: BtrxProtocol.Frame) {
        guard let ack = try? BtrxProtocol.parseMuteAck(frame.payload) else { return }
        if let line = try? BtrxFrameLog.describe(BtrxProtocol.MUTE_ACK, frame.payload) { log.debug(line) }
        if let line = muteAcks.onAck(ack) { log.debug(line) }
    }

    private func enqueueMute(op: Int, srcId: Int) {
        guard let pod = pairedPod, srcReportPod(), link.phase == .ready, let s = sender, s.isReady else { return }
        s.sendFrame(to: pod.node, frame: BtrxProtocol.steerMuteFrame(seq: s.nextSeq(), podId: pod.podId, op: op, srcId: srcId), channel: channel(for: pod.node))
        muteAcks.noteSend(op: op, srcId: srcId, nowMs: clock())
    }

    private func notePodMuteSrc(_ sample: BtrxSteerSample, _ report: BtrxRc37Wire.SrcReport) {
        guard link.phase == .ready, sender?.isReady == true else { return }
        _ = sample
        var fresh = Set<Int>()
        for r in report.records where r.srcId != 0 && (r.rssiPort != nil || r.rssiStbd != nil) { fresh.insert(r.srcId) }
        applyMuteStep(mutePlanner.onSteer(nowMs: clock(), mutedBit: report.muteCount > 0, fresh: fresh))
    }

    /// Reconnect or pod restart. Op 0, then the desired adds, as soon as the link can send.
    /// A later bearing snapshot must not carry this clear: that would re-add sources the
    /// snapshot just named. A down link keeps the reason until ``flushSessionReset``.
    private func noteMuteSession(_ trigger: String, podTMs: Int64? = nil, prevTMs: Int64? = nil, podMute: Int? = nil, held: Int? = nil) {
        let reason = BtrxPodMuteSync.reasonForTrigger(trigger)
        let pod = podTMs ?? lastSrcTMs
        let count = podMute ?? lastPodMuteCount
        let heldCount = held ?? muteAcks.heldIds().count
        guard steerMuteLinkReady else {
            sessionResetPending = MuteReset(trigger: trigger, podTMs: pod, prevTMs: prevTMs, podMute: count, held: heldCount)
            return
        }
        let now = clock()
        if BtrxTime.muteResetBlocked(now: now, at: muteResetAtMs) { return }
        sessionResetPending = nil
        muteResetAtMs = now
        log.debug(BtrxPodMuteSync.resetLog(reason: reason, trigger: trigger, podTMs: pod, prevTMs: prevTMs, podMute: count, held: heldCount))
        if trigger == BtrxPodMuteSync.triggerScan {
            applyMuteStep(mutePlanner.onScanMuteReset(nowMs: now))
        } else {
            applyMuteStep(mutePlanner.onSessionReset(nowMs: now, reason: reason))
        }
    }

    private func flushSessionReset() {
        guard let pending = sessionResetPending else { return }
        noteMuteSession(pending.trigger, podTMs: pending.podTMs, prevTMs: pending.prevTMs, podMute: pending.podMute, held: pending.held)
    }

    private func applyMuteStep(_ step: BtrxPodMuteSync.Step) {
        podMuteWarnings = []
        for line in step.logs { log.debug(line) }
        guard let pod = pairedPod, let s = sender, s.isReady, srcReportPod() else { return }
        let channel = channel(for: pod.node)
        for f in step.frames {
            s.sendFrame(to: pod.node, frame: BtrxProtocol.steerMuteFrame(seq: s.nextSeq(), podId: pod.podId, op: f.op, srcId: f.srcId),
                        channel: channel)
            if f.op <= BtrxProtocol.MUTE_REMOVE { muteAcks.noteSend(op: f.op, srcId: f.srcId, nowMs: clock()) }
        }
    }

    private func pairedQuiet(_ now: Int64) -> Bool {
        guard let pod = pairedPod, link.phase == .ready, sender != nil else { return false }
        // Any accepted live frame from this node (HEALTH, STEER, DETECT, …) counts, not only HEALTH.
        if CoreFlags.btrxProtocol, let rust = R2cNative.deskPairedQuiet(nowMs: now, lastPairedHeardMs: lastPairedHeardMs, quietWatchSinceMs: quietWatchSinceMs) {
            return rust
        }
        return now - max(lastPairedHeardMs, quietWatchSinceMs) > Self.pairedQuietMs
    }

    /// A live frame from a node that is not the paired pod. Not accepted for steering, HEALTH, or IMU.
    private func noteOtherPod(_ frame: BtrxProtocol.Frame, _ meta: BtrxRadioMeta) {
        let prev = otherPods[meta.fromNode]
        let podId: UInt32 = frame.podId != 0 ? frame.podId : (prev?.podId ?? 0)
        otherPods[meta.fromNode] = HeardPod(node: meta.fromNode, lastHeardMs: meta.arrivalMs, podId: podId)
    }

    /// Still on the air: last live frame within `otherPodHeardMs`, most recently heard first.
    private func heardOnAir(_ now: Int64) -> [HeardPod] {
        otherPods.values.filter { now - $0.lastHeardMs <= Self.otherPodHeardMs }
            .sorted { a, b in
                if a.lastHeardMs != b.lastHeardMs { return a.lastHeardMs > b.lastHeardMs }
                return a.node < b.node
            }
    }

    // MARK: internals

    private func enterWaitNod(_ now: Int64) {
        pairing.step = .waitNod
        pairing.windowSecondsLeft = window.secondsLeft(nowMs: now)
        pairing.message = waitNodMessage()
        log.debug("pairing: Desk Pod window open, \(window.secondsLeft(nowMs: now)) s left; waiting for PAIR_REQ")
    }

    /// HEALTH flags bit 7: the pod heard PAIR_OPEN and is in its nod window (build 0x010F).
    private var waitingForNod: Bool {
        let fromHealth = ((lastHealth?.health.flags ?? 0) & BtrxProtocol.FLAG_WAIT_NOD) != 0
        return fromHealth || (Self.activeSteps.contains(pairing.step) && peekedWaitNod)
    }

    /// HEALTH flags bit 4 on the candidate while the pairing is staged. Does not adopt the pod.
    private var dronePodStaged: Bool {
        guard pairing.step == .waitKey, let c = pairing.candidate else { return false }
        let fromHealth = lastHealth.flatMap { $0.node == c.node ? ($0.health.flags & BtrxProtocol.FLAG_PAIRING) : nil } ?? 0
        return fromHealth != 0 || peekedStaged
    }

    /// Nod-wait text for the pairing nod (HEALTH flags bit 7).
    private func waitNodMessage() -> String {
        waitingForNod ? "Nod the drone pod twice. \(BtrxDeskPodText.waitingForNod)" : "Nod the drone pod twice."
    }

    private func refreshWaitNodMessage() {
        guard pairing.step == .waitNod else { return }
        pairing.message = waitNodMessage()
        pairing.windowSecondsLeft = window.secondsLeft(nowMs: clock())
    }

    /// During pairing only: notice bit 7 on HEALTH from a node that is not the remembered pod. Does not change the stored pod.
    private func noteWaitNodFromFrame(_ frame: BtrxProtocol.Frame, _ meta: BtrxRadioMeta) {
        if meta.backlog || frame.type != BtrxProtocol.HEALTH { return }
        guard let h = try? BtrxProtocol.parseHealth(frame.payload) else { return }
        peekedWaitNod = (h.flags & BtrxProtocol.FLAG_WAIT_NOD) != 0
        if pairing.step == .waitKey && pairing.candidate?.node == meta.fromNode {
            peekedStaged = (h.flags & BtrxProtocol.FLAG_PAIRING) != 0
        }
        refreshWaitNodMessage()
    }

    private func markStale(_ c: Candidate) {
        if !pairing.podStale { log.debug("pairing: no PAIR_REQ from \(BtrxClient.nodeName(c.node)) for over \(Self.podRequestStaleMs / 1000) s; asking for another nod") }
        pairing.podStale = true
        pairing.message = Self.staleMessage
    }

    private func windowEndedMessage(_ fallback: String) -> String {
        window.lastClose == .closedByDeskPod ? "The Desk Pod closed its pairing window. \(fallback)" : "The pairing window ran out. \(fallback)"
    }

    private func fail(_ at: PairStep, _ message: String) {
        let alreadyKept = message.contains(Self.repairKept) ||
            message == BtrxDeskPodText.keyTimeoutKept ||
            message == BtrxDeskPodText.keyNoSetHeld ||
            message == BtrxDeskPodText.keyNoSetHeldNone
        let m = pairing.repair && pairedPod != nil && !alreadyKept ? "\(message) \(Self.repairKept)" : message
        log.warn("pairing failed at \(at): \(m)")
        pairing.step = .failed
        pairing.failedAt = at
        pairing.message = m
        pairing.windowSecondsLeft = 0
        deferredTableCheck()
    }

    private func keyTimeoutMessage() -> String {
        pairedPod != nil ? BtrxDeskPodText.keyTimeoutKept : BtrxDeskPodText.keyTimeoutNone
    }

    /// The connected board's ROLE_REPORT or its own HEALTH has pairing held. It will not send a key.
    private func connectedBoardPairingHeld() -> Bool {
        (role?.flags ?? 0) & BtrxProtocol.FLAG_PAIRING_HELD != 0 || (deskHealthFlags ?? 0) & BtrxProtocol.FLAG_PAIRING_HELD != 0
    }

    private func failKeyHeld() {
        fail(pairing.step, pairedPod != nil ? BtrxDeskPodText.keyNoSetHeld : BtrxDeskPodText.keyNoSetHeldNone)
    }

    private func sendConfirm(_ c: Candidate) {
        guard let s = sender else { return }
        let frame = BtrxProtocol.pairConfirmFrame(seq: s.nextSeq(), podId: c.assignedPodId, nonce: BtrxProtocol.fromHex(c.nonceHex),
                                                  roleA: c.roleA != 0 ? c.roleA : BtrxProtocol.roleStarboard,
                                                  roleB: c.roleB != 0 ? c.roleB : BtrxProtocol.rolePort)
        s.sendFrame(to: c.node, frame: frame, channel: 0)
    }

    private func trimDetects(_ now: Int64) {
        while let first = detectTimes.first, now - first > Self.detectWindowMs { detectTimes.removeFirst() }
    }
}
