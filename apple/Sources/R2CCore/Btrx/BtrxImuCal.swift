import Foundation

/// The Drone Pod's IMU calibration (firmware/PROTOCOL.md "IMU_CAL"). Owned by ``BtrxDeskPodModel``,
/// which sends the requests this returns (IMU_CAL to the paired pod's node, like STEER_MUTE) and
/// feeds back the paired pod's IMU_CAL_ACK, STEER, HEALTH and ORIENT frames. Same as Android's
/// BtrxImuCal.kt; keep them matching. Not thread-safe: the model's queue confines it.
///
/// Mount flow: Calibrate sends level (op 1); a good level step offers the starboard step (op 2)
/// after ``stbdCountdownMs``. Check is op 3, Clear is op 0. One request at a time, matched by tag and op.
///
/// Compass session (op 4 / op 5, BNO055, its own ``CompassState``): started and ended only by a
/// user tap. The pod saves a finished session by itself and sends an unsolicited IMU_CAL_ACK.
/// Nothing here sends on its own except the starboard request when the mount countdown ends.
public final class BtrxImuCal {
    private typealias P = BtrxProtocol

    public enum Step: String, Sendable {
        case IDLE
        /// Level request out; the pod must be held level and still.
        case LEVEL
        /// Level step done; waiting for the operator to start the starboard step.
        case STBD_READY
        /// Counting down while the operator tips the starboard side down.
        case STBD_COUNTDOWN
        /// Starboard-down request out; hold the tip still.
        case STBD
        case CALIBRATED
        case FAILED
        case CLEARING
        case CHECKING
    }

    public enum CompassState: String, Sendable {
        case NONE, STARTING, OPEN, ENDING, SAVED, NOT_SAVED, ENDED, OVER_UNKNOWN
    }

    public struct Request: Sendable, Equatable {
        public let op: Int, tag: Int
        public let airframe: Int?
        public init(op: Int, tag: Int, airframe: Int? = nil) { self.op = op; self.tag = tag; self.airframe = airframe }
    }

    /// The pod the model sent this request to. Nil until the model remembers it.
    public struct Target: Sendable, Equatable {
        public let node: UInt32, podId: UInt32
        public init(node: UInt32, podId: UInt32) { self.node = node; self.podId = podId }
    }

    public struct CompassView: Sendable, Equatable {
        public let state: CompassState
        public let message: String
        /// Paired, no request out, mount idle, and not already in a session. The screen also requires a paired pod.
        public let canStart: Bool
        /// Session is open and no request is out.
        public let canEnd: Bool
        /// A finished compass result can be dismissed.
        public let canClose: Bool
        /// Newest of ORIENT.cal, an ack's cal, and HEALTH imu_cal.
        public let calStatus: Int?
        /// Newest HEALTH/ack hdg_q. An ORIENT with the trusted bit sets this to 3.
        public let hdgQ: Int?
        public let trusted: Bool?
        /// From ORIENT. Nil until one arrives.
        public let fieldOff: Bool?
        public let magUt: Int?
        public let headingDeg: Double?
        /// IMU_CAL_ACK / HEALTH flags bit 4. False after a successful clear.
        public let compassSaved: Bool?
        public let repeatPartA: Bool?
        /// Nil when none or not reported.
        public let airframe: Int?
        public let refUt: Int?
        /// Seconds since the session opened, while ``CompassState/OPEN``.
        public let sessionElapsedS: Int?
        /// An ORIENT arrived within ``orientFreshMs`` of the view's clock.
        public let orientFresh: Bool
    }

    public struct View: Sendable, Equatable {
        public let step: Step
        public let message: String
        /// Seconds left in ``Step/STBD_COUNTDOWN``.
        public let countdownS: Int
        /// A request is out and no answer has come yet.
        public let waiting: Bool
        /// "Calibrate" (or "Start again"): sends the level step.
        public let canStart: Bool
        /// "Start starboard step" (after level) or "Retry starboard step" (after a failed one, level kept).
        public let canStartStarboard: Bool
        /// "Cancel calibration": ends the flow.
        public let canCancel: Bool
        /// "Close": ends a finished result.
        public let canClose: Bool
        /// "Check". Clear uses ``canClear``: it is off while a compass session is open.
        public let canCheckOrClear: Bool
        /// "Clear saved calibration". Off while a compass session is open (end it first).
        public let canClear: Bool
        /// Nil when not known yet.
        public let calibrated: Bool?
        /// Where ``calibrated`` came from.
        public let calibratedFromSteer: Bool
        public let lastAck: BtrxProtocol.ImuCalAck?
        public let failedStatus: Int?
        public let compass: CompassView
    }

    /// Give up on an answer after this long (pod A answers "no IMU" itself after 6 s).
    public static let ackTimeoutMs: Int64 = 8_000
    /// Countdown before the starboard-down request, as r2c_sim's 3 s.
    public static let stbdCountdownMs: Int64 = 3_000
    /// A HEALTH built before the session opened may still be in flight this long.
    public static let healthGraceMs: Int64 = 15_000
    /// The pod ends a compass session on its own after this long (status 12, nothing saved).
    public static let sessionMaxMs: Int64 = 300_000
    /// ORIENT during a session is fresh for the screen this long after it arrives.
    public static let orientFreshMs: Int64 = 6_000

    public static let flowSteps: Set<Step> = [.LEVEL, .STBD_READY, .STBD_COUNTDOWN, .STBD]
    public static let idleSteps: Set<Step> = [.IDLE, .CALIBRATED, .FAILED]
    private static let compassStartable: Set<CompassState> = [.NONE, .SAVED, .NOT_SAVED, .ENDED, .OVER_UNKNOWN]
    private static let compassFinished: Set<CompassState> = [.SAVED, .NOT_SAVED, .ENDED, .OVER_UNKNOWN]
    /// States in which a session-over signal (check ack, HEALTH, or the result ack) still applies.
    private static let sessionWatch: Set<CompassState> = [.OPEN, .ENDING, .OVER_UNKNOWN]

    public static let holdLevel = "Hold the pod level and still. Measuring for about 2 seconds…"
    public static let nextStbd = "Next: tap Start starboard step, then tip the starboard side down about 20° and hold it still before the countdown ends."
    public static let tipStbd = "Tip the starboard side down about 20° and hold it still."
    public static let holdTip = "Hold the tip still. Measuring for about 1 second…"
    public static let cancelled = "Calibration cancelled. Nothing was saved; the pod keeps the calibration it had."
    public static let cancelledAfterStbd = "Calibration cancelled. The starboard step had already been sent: if it worked, the pod saved it. Tap Check to see."
    public static let askingSession = "Asking the Drone Pod to open a compass session…"
    public static let sessionOpen = "Compass session open. Turn the drone slowly through figure-eights and quarter turns, then hold it still."
    public static let endingSession = "Ending the compass session…"
    public static let cleared = "Everything saved on the pod was cleared: mount, compass profile, reference field and airframe tag; any compass session was cancelled. The pod uses the mounting set in its firmware build."
    public static let noWord = "No word from the pod about the session. Tap Check."
    public static let linkLostOpen = "The link to the Desk Pod was lost; the pod may still be in the session. Reconnect and tap Check."

    private var step: Step = .IDLE
    private var message = ""
    private var pending: Request?
    /// Set by the model when it actually sends `pending`.
    private var pendingTarget: Target?
    /// One timeout sentence, taken once by the model so it can log it.
    private var timeoutNotice: String?
    private var pendingSentMs: Int64 = 0
    private var countdownEndMs: Int64 = 0
    private var lastTag = 0
    private var lastAck: BtrxProtocol.ImuCalAck?
    private var failedStatus: Int?
    /// The pod holds a good level step (ACK flags bit 1), so the starboard step can be (re)tried.
    private var levelHeld = false
    private var calibrated: Bool?
    private var calibratedFromSteer = false
    /// A 63-byte HEALTH tail, a 20-byte ACK, or an ORIENT has been seen (BNO055).
    private var sawBno = false
    private var lastNowMs: Int64 = 0

    private var compassState: CompassState = .NONE
    private var compassMessage = ""
    /// Tag of the op 4 that opened the session. An unsolicited result carries it.
    private var startTag: Int?
    private var openedAtMs: Int64 = 0
    private var lastSessionSeenMs: Int64 = 0
    private var sessionResult = false

    private var calStatus: Int?
    private var calAtMs: Int64?
    private var hdgQ: Int?
    private var hdgAtMs: Int64?
    private var trusted: Bool?
    private var trustedAtMs: Int64?
    private var compassSaved: Bool?
    private var savedAtMs: Int64?
    private var repeatPartA: Bool?
    private var repeatAtMs: Int64?
    private var airframe: Int?
    private var refUt: Int?
    private var fieldOff: Bool?
    private var magUt: Int?
    private var headingDeg: Double?
    private var lastOrientMs: Int64 = 0

    public init() {}

    public var currentStep: Step { step }

    /// True once a BNO055 calibration tail, extended ack, or ORIENT has been seen.
    public func sawBno055() -> Bool { sawBno }

    /// Forget everything (the paired pod was forgotten or replaced).
    public func reset() {
        step = .IDLE; message = ""; pending = nil; pendingTarget = nil; timeoutNotice = nil; countdownEndMs = 0
        lastAck = nil; failedStatus = nil; levelHeld = false
        calibrated = nil; calibratedFromSteer = false
        sawBno = false
        clearCompass(keepFacts: false)
    }

    private func busy() -> Bool { pending != nil || step == .STBD_COUNTDOWN }

    private func compassBlocksMount() -> Bool {
        compassState == .STARTING || compassState == .OPEN || compassState == .ENDING
    }

    private func send(_ op: Int, _ nowMs: Int64, airframe: Int? = nil) -> Request {
        lastTag = lastTag % 255 + 1 // 1..255
        let r = Request(op: op, tag: lastTag, airframe: airframe)
        pending = r
        pendingTarget = nil
        pendingSentMs = nowMs
        if op == P.IMUCAL_OP_SESSION { startTag = lastTag }
        return r
    }

    /// "Calibrate" / "Start again": the level step. Nil while another request, the countdown, or a compass session runs.
    public func start(nowMs: Int64) -> Request? {
        lastNowMs = nowMs
        if CoreFlags.btrxProtocol, let allowed = R2cNative.imuCanStart(busy: busy(), compassBlocks: compassBlocksMount()) {
            if !allowed { return nil }
        } else if busy() || compassBlocksMount() { return nil }
        step = .LEVEL; message = Self.holdLevel; failedStatus = nil; levelHeld = false
        return send(P.IMUCAL_OP_LEVEL, nowMs)
    }

    /// "Start starboard step" / "Retry starboard step": begins the countdown.
    @discardableResult
    public func startStarboard(nowMs: Int64) -> Bool {
        lastNowMs = nowMs
        if CoreFlags.btrxProtocol, let allowed = R2cNative.imuCanStartStarboard(busy: busy(), compassBlocks: compassBlocksMount(), stbdReady: step == .STBD_READY, failedWithLevel: step == .FAILED && levelHeld) {
            if !allowed { return false }
        } else if busy() || compassBlocksMount() || !(step == .STBD_READY || (step == .FAILED && levelHeld)) { return false }
        step = .STBD_COUNTDOWN; message = Self.tipStbd; failedStatus = nil
        countdownEndMs = nowMs + Self.stbdCountdownMs
        return true
    }

    /// "Check": status (op 3). Also works during an open compass session (still one request at a time).
    public func check(nowMs: Int64) -> Request? {
        lastNowMs = nowMs
        if busy() || !Self.idleSteps.contains(step) { return nil }
        step = .CHECKING; message = "Asking the Drone Pod which calibration it uses…"; failedStatus = nil
        return send(P.IMUCAL_OP_QUERY, nowMs)
    }

    /// "Clear saved calibration": clear (op 0). Refused while a compass session is open
    /// (that would cancel it; end the session first).
    public func clear(nowMs: Int64) -> Request? {
        lastNowMs = nowMs
        if busy() || !Self.idleSteps.contains(step) || compassState == .OPEN { return nil }
        step = .CLEARING; message = "Clearing the saved calibration on the Drone Pod…"; failedStatus = nil
        return send(P.IMUCAL_OP_CLEAR, nowMs)
    }

    /// "Start compass session": op 4. `airframe` 0 (the default; this app has no airframe concept yet)
    /// sends the 2-byte form. Nil while a request is out, the mount flow is mid-step, or a session
    /// is starting, open, or ending.
    public func startCompass(nowMs: Int64, airframe: Int = 0) -> Request? {
        lastNowMs = nowMs
        if pending != nil || !Self.idleSteps.contains(step) || compassBlocksMount() { return nil }
        compassState = .STARTING
        compassMessage = Self.askingSession
        return send(P.IMUCAL_OP_SESSION, nowMs, airframe: airframe == 0 ? nil : airframe)
    }

    /// "End session": op 5. Saves nothing. Nil unless a session is open and no request is out.
    public func endCompass(nowMs: Int64) -> Request? {
        lastNowMs = nowMs
        if pending != nil || compassState != .OPEN { return nil }
        compassState = .ENDING
        compassMessage = Self.endingSession
        return send(P.IMUCAL_OP_SESSION_END, nowMs)
    }

    /// "Close" on a finished compass result. Live facts (cal, saved, field) stay.
    public func closeCompass() {
        guard Self.compassFinished.contains(compassState) else { return }
        compassState = .NONE
        compassMessage = ""
    }

    /// About once a second: the mount countdown (returns the starboard request when it ends),
    /// the answer timeout, and the compass safety net (no send).
    public func tick(nowMs: Int64) -> Request? {
        lastNowMs = nowMs
        if let p = pending {
            if nowMs - pendingSentMs >= Self.ackTimeoutMs { timeout(p) }
        } else if step == .STBD_COUNTDOWN && nowMs >= countdownEndMs {
            step = .STBD; message = Self.holdTip
            return send(P.IMUCAL_OP_STBD, nowMs)
        }
        if compassState == .OPEN && openedAtMs != 0 && nowMs - openedAtMs >= Self.sessionMaxMs + 30_000 {
            compassState = .OVER_UNKNOWN
            compassMessage = Self.noWord
        }
        return nil
    }

    /// The model sent `r` to this pod. Ignored when `r` is no longer the request out.
    public func rememberTarget(_ r: Request, node: UInt32, podId: UInt32) {
        if pending == r { pendingTarget = Target(node: node, podId: podId) }
    }

    /// The timeout sentence from the latest `tick`, once. Nil when the last tick did not time out.
    public func takeTimeoutNotice() -> String? {
        let text = timeoutNotice
        timeoutNotice = nil
        return text
    }

    /// The model could not send `r` (no paired pod, or the Desk Pod is not connected).
    public func notSent(_ r: Request?, reason: String) {
        if let r { if pending != r { return } } else if busy() { return }
        let op = r?.op ?? pending?.op
        pending = nil
        pendingTarget = nil
        if op == P.IMUCAL_OP_SESSION || op == P.IMUCAL_OP_SESSION_END {
            compassState = .OVER_UNKNOWN
            compassMessage = reason
            return
        }
        step = .FAILED; message = reason; failedStatus = nil
        if compassBlocksMount() {
            compassState = .OVER_UNKNOWN
            compassMessage = reason
        }
    }

    /// "Cancel calibration": ends the mount flow in the app; nothing is sent to the pod.
    public func cancel() {
        guard Self.flowSteps.contains(step) else { return }
        let sentStbd = pending?.op == P.IMUCAL_OP_STBD
        pending = nil
        pendingTarget = nil
        step = .IDLE
        message = sentStbd ? Self.cancelledAfterStbd : Self.cancelled
    }

    /// "Close": ends a finished mount result (calibrated, failed, or a check/clear answer).
    public func close() {
        if step == .CALIBRATED || step == .FAILED || step == .IDLE {
            step = .IDLE; message = ""; failedStatus = nil
        }
    }

    /// The link to the Desk Pod ended. A mount request or countdown still fails as before.
    /// An open compass session becomes ``CompassState/OVER_UNKNOWN``: the pod may still be in it.
    public func linkLost(reason: String) {
        let op = pending?.op
        let was = compassState
        let mountBusy = busy()
        if mountBusy && op != P.IMUCAL_OP_SESSION && op != P.IMUCAL_OP_SESSION_END {
            pending = nil
            pendingTarget = nil
            step = .FAILED
            message = "The link to the Desk Pod was lost (\(reason))."
            failedStatus = nil
        } else if mountBusy {
            pending = nil
            pendingTarget = nil
        }
        if was == .STARTING || was == .OPEN || was == .ENDING {
            compassState = .OVER_UNKNOWN
            compassMessage = (was == .OPEN && op == nil) ? Self.linkLostOpen : "The link to the Desk Pod was lost (\(reason))."
        }
    }

    /// STEER from the paired pod: bit 6 says a saved calibration is in use; it is only set while the IMU is ok.
    public func onSteer(imuOk: Bool, imuCal: Bool) {
        guard imuOk else { return }
        calibrated = imuCal; calibratedFromSteer = true
    }

    /// ORIENT from the paired pod. Stores the latest orientation. It carries no session flag
    /// and does not end a session.
    public func onOrient(_ o: BtrxProtocol.Orient, nowMs: Int64) {
        lastNowMs = nowMs
        // Build 0x011C on a BMI160 sends empty ORIENT frames with flags 0x00. Only a magnetic
        // heading (ORI_F_MAGNETIC, set by a BNO055 in NDOF) marks the pod as a BNO055.
        if o.magnetic { sawBno = true }
        lastOrientMs = nowMs
        noteCal(o.cal, nowMs)
        noteTrusted(o.trusted, nowMs)
        if o.trusted { noteHdg(3, nowMs) }
        fieldOff = o.fieldOff
        magUt = o.magUt
        headingDeg = o.headingDeg
    }

    /// HEALTH imu_cal from the paired pod, or nil on a HEALTH with no calibration tail.
    /// A tail whose session bit is clear ends an open session only after ``healthGraceMs``,
    /// so a HEALTH built before the start can still be in flight.
    public func onHealth(_ imuCal: BtrxProtocol.HealthImuCal?, nowMs: Int64) {
        lastNowMs = nowMs
        guard let imuCal else { return }
        // Build 0x011D says explicitly that the IMU has no compass; otherwise a calibration tail means a BNO055.
        if imuCal.flags & P.IMUCAL_F_NO_COMPASS != 0 { sawBno = false } else { sawBno = true }
        noteCal(imuCal.cal, nowMs)
        noteHdg(imuCal.hdgQ, nowMs)
        noteTrusted(imuCal.flags & P.IMUCAL_F_TRUSTED != 0, nowMs)
        noteSaved(imuCal.flags & P.IMUCAL_F_COMPASS_SAVED != 0, nowMs)
        noteRepeat(imuCal.flags & P.IMUCAL_F_REPEAT_PART_A != 0, nowMs)
        guard compassState == .OPEN else { return }
        if imuCal.flags & P.IMUCAL_F_SESSION != 0 {
            lastSessionSeenMs = nowMs
            return
        }
        if nowMs - openedAtMs >= Self.healthGraceMs { resolveSessionOver(imuCal.flags & P.IMUCAL_F_TRUSTED != 0) }
    }

    /// IMU_CAL_ACK from the paired pod. True when it answered the request out, or when it was
    /// the unsolicited compass-session result for the start tag. ``takeSessionResult()`` is then true.
    /// An op-4 ack with a different tag is ignored.
    @discardableResult
    public func onAck(_ ack: BtrxProtocol.ImuCalAck, nowMs: Int64? = nil) -> Bool {
        sessionResult = false
        if ack.flags & P.IMUCAL_F_NO_COMPASS != 0 {
            sawBno = false
        } else if ack.cal != nil {
            sawBno = true
        }
        let t: Int64
        if let nowMs { lastNowMs = nowMs; t = nowMs } else { t = lastNowMs }
        if ack.op == P.IMUCAL_OP_SESSION, let startTag, ack.tag != startTag { return false }
        calibrated = ack.calibrated
        calibratedFromSteer = false
        noteSaved(ack.compassSaved, t)
        if ack.cal != nil { applyExtended(ack, t) }
        if let p = pending, ack.tag == p.tag, ack.op == p.op {
            pending = nil
            pendingTarget = nil
            lastAck = ack
            levelHeld = ack.levelHeld
            switch p.op {
            case P.IMUCAL_OP_LEVEL:
                if ack.status == P.IMUCAL_OK {
                    levelHeld = true
                    step = .STBD_READY; failedStatus = nil
                    message = "Level step done (board \(Self.deg(ack.tiltX2)) from flat in the lid). \(Self.nextStbd)"
                } else { fail(p.op, ack.status) }
            case P.IMUCAL_OP_STBD:
                if ack.status == P.IMUCAL_OK {
                    step = .CALIBRATED; failedStatus = nil; levelHeld = false
                    calibrated = true
                    message = "Calibrated. The pod read roll \(Self.signedDeg(ack.rollX2)) for the tip (pitch \(Self.signedDeg(ack.pitchX2))). It is saved on the pod."
                } else { fail(p.op, ack.status) }
            case P.IMUCAL_OP_CLEAR:
                if ack.status == P.IMUCAL_OK {
                    step = .IDLE; failedStatus = nil; levelHeld = false
                    calibrated = false
                    clearCompassFacts()
                    message = Self.cleared
                } else { fail(p.op, ack.status) }
            case P.IMUCAL_OP_SESSION: onSessionOpen(ack, t)
            case P.IMUCAL_OP_SESSION_END: onSessionEnd(ack)
            default:
                if ack.status == P.IMUCAL_OK || ack.status == P.IMUCAL_BUSY {
                    step = .IDLE; failedStatus = nil
                    message = Self.describe(ack)
                } else { fail(p.op, ack.status) }
            }
            if p.op == P.IMUCAL_OP_QUERY && !ack.sessionOpen && Self.sessionWatch.contains(compassState) {
                resolveSessionOver(ack.trusted)
            }
            return true
        }
        return takeUnsolicited(ack)
    }

    /// True once after ``onAck`` handled an unsolicited compass-session result.
    public func takeSessionResult() -> Bool {
        let was = sessionResult
        sessionResult = false
        return was
    }

    public func view(nowMs: Int64) -> View {
        View(
            step: step,
            message: message,
            countdownS: step == .STBD_COUNTDOWN ? max(0, Int((countdownEndMs - nowMs + 999) / 1000)) : 0,
            waiting: pending != nil,
            canStart: !busy() && !Self.flowSteps.contains(step) && step != .CLEARING && step != .CHECKING && !compassBlocksMount(),
            canStartStarboard: !busy() && !compassBlocksMount() && (step == .STBD_READY || (step == .FAILED && levelHeld)),
            canCancel: Self.flowSteps.contains(step),
            canClose: step == .CALIBRATED || step == .FAILED || (step == .IDLE && !message.isEmpty),
            canCheckOrClear: !busy() && Self.idleSteps.contains(step),
            canClear: !busy() && Self.idleSteps.contains(step) && compassState != .OPEN,
            calibrated: calibrated,
            calibratedFromSteer: calibratedFromSteer,
            lastAck: lastAck,
            failedStatus: failedStatus,
            compass: compassView(nowMs)
        )
    }

    private func compassView(_ nowMs: Int64) -> CompassView {
        CompassView(
            state: compassState,
            message: compassMessage,
            canStart: pending == nil && Self.idleSteps.contains(step) && Self.compassStartable.contains(compassState),
            canEnd: compassState == .OPEN && pending == nil,
            canClose: Self.compassFinished.contains(compassState),
            calStatus: calStatus,
            hdgQ: hdgQ,
            trusted: trusted,
            fieldOff: fieldOff,
            magUt: magUt,
            headingDeg: headingDeg,
            compassSaved: compassSaved,
            repeatPartA: repeatPartA,
            airframe: airframe,
            refUt: refUt,
            sessionElapsedS: (compassState == .OPEN && openedAtMs > 0) ? max(0, Int((nowMs - openedAtMs) / 1000)) : nil,
            orientFresh: lastOrientMs > 0 && nowMs - lastOrientMs <= Self.orientFreshMs
        )
    }

    private func onSessionOpen(_ ack: BtrxProtocol.ImuCalAck, _ t: Int64) {
        if ack.status == P.IMUCAL_OK && ack.sessionOpen {
            compassState = .OPEN
            openedAtMs = t
            lastSessionSeenMs = t
            compassMessage = Self.sessionOpen
        } else if ack.status == P.IMUCAL_OK {
            compassState = .NOT_SAVED
            compassMessage = "The pod did not open a session."
        } else if ack.status == P.IMUCAL_BUSY {
            compassState = .NOT_SAVED
            compassMessage = "The pod is measuring a level or starboard step; wait and try again."
        } else {
            compassState = .NOT_SAVED
            compassMessage = Self.statusText(ack.status)
        }
    }

    private func onSessionEnd(_ ack: BtrxProtocol.ImuCalAck) {
        // A result ack that arrived first already says what the session did.
        if compassState == .SAVED || compassState == .NOT_SAVED { return }
        switch ack.status {
        case P.IMUCAL_OK:
            compassState = .ENDED
            compassMessage = "Compass session ended. Nothing was saved by ending it early."
        case P.IMUCAL_NO_SESSION:
            compassState = .OVER_UNKNOWN
            compassMessage = Self.statusText(P.IMUCAL_NO_SESSION)
        default:
            compassState = .NOT_SAVED
            compassMessage = Self.statusText(ack.status)
        }
    }

    private func takeUnsolicited(_ ack: BtrxProtocol.ImuCalAck) -> Bool {
        guard ack.op == P.IMUCAL_OP_SESSION, ack.tag == startTag, Self.sessionWatch.contains(compassState) else { return false }
        switch ack.status {
        case P.IMUCAL_OK:
            if ack.sessionOpen { return false }
            compassState = .SAVED
            compassMessage = Self.savedText(ack)
        case P.IMUCAL_FIELD_DISTURBED, P.IMUCAL_SESSION_TIMEOUT:
            compassState = .NOT_SAVED
            compassMessage = Self.statusText(ack.status)
        default:
            return false
        }
        sessionResult = true
        return true
    }

    private func resolveSessionOver(_ trustedNow: Bool) {
        if trustedNow {
            compassState = .SAVED
            compassMessage = "The session is over and the pod reports a trusted heading (calibration saved)."
        } else {
            compassState = .OVER_UNKNOWN
            compassMessage = "The session is over. The pod does not report a trusted heading: nothing may have been saved. Try again if you need a compass calibration."
        }
    }

    private func applyExtended(_ ack: BtrxProtocol.ImuCalAck, _ t: Int64) {
        if let cal = ack.cal { noteCal(cal, t) }
        if let q = ack.hdgQ { noteHdg(q, t) }
        noteTrusted(ack.trusted, t)
        noteSaved(ack.compassSaved, t)
        noteRepeat(ack.repeatPartA, t)
        if let air = ack.airframe { airframe = air == 0 ? nil : air }
        if let ref = ack.refUt { refUt = ref == 0 ? nil : ref }
    }

    private func newer(_ t: Int64, _ at: Int64?) -> Bool { at == nil || t >= at! }
    private func noteCal(_ v: Int, _ t: Int64) { if newer(t, calAtMs) { calStatus = v; calAtMs = t } }
    private func noteHdg(_ v: Int, _ t: Int64) { if newer(t, hdgAtMs) { hdgQ = v; hdgAtMs = t } }
    private func noteTrusted(_ v: Bool, _ t: Int64) { if newer(t, trustedAtMs) { trusted = v; trustedAtMs = t } }
    private func noteSaved(_ v: Bool, _ t: Int64) { if newer(t, savedAtMs) { compassSaved = v; savedAtMs = t } }
    private func noteRepeat(_ v: Bool, _ t: Int64) { if newer(t, repeatAtMs) { repeatPartA = v; repeatAtMs = t } }

    /// Op 0 succeeded: the pod dropped mount, compass profile, reference field, airframe, and any session.
    private func clearCompassFacts() {
        compassState = .NONE
        compassMessage = ""
        startTag = nil
        openedAtMs = 0
        lastSessionSeenMs = 0
        compassSaved = false
        savedAtMs = lastNowMs
        airframe = nil
        refUt = nil
        repeatPartA = nil
        repeatAtMs = nil
    }

    private func clearCompass(keepFacts: Bool) {
        compassState = .NONE
        compassMessage = ""
        startTag = nil
        openedAtMs = 0
        lastSessionSeenMs = 0
        sessionResult = false
        if keepFacts { return }
        calStatus = nil; calAtMs = nil
        hdgQ = nil; hdgAtMs = nil
        trusted = nil; trustedAtMs = nil
        compassSaved = nil; savedAtMs = nil
        repeatPartA = nil; repeatAtMs = nil
        airframe = nil; refUt = nil
        fieldOff = nil; magUt = nil; headingDeg = nil
        lastOrientMs = 0
    }

    private func fail(_ op: Int, _ status: Int) {
        step = .FAILED; failedStatus = status
        message = "\(Self.opLabel(op)): \(Self.statusText(status))"
    }

    private func timeout(_ p: Request) {
        let text = Self.timeoutText(p.op, pendingTarget)
        pending = nil
        pendingTarget = nil
        timeoutNotice = text
        if p.op == P.IMUCAL_OP_SESSION || p.op == P.IMUCAL_OP_SESSION_END {
            compassState = .OVER_UNKNOWN
            compassMessage = text
            return
        }
        if p.op == P.IMUCAL_OP_LEVEL { levelHeld = false }
        step = .FAILED; failedStatus = nil
        message = text
        if compassState == .STARTING || compassState == .OPEN || compassState == .ENDING {
            compassState = .OVER_UNKNOWN
            compassMessage = text
        }
    }

    /// Timeout sentence. `target` is the pod the request was sent to; without one the
    /// sentence says "the Drone Pod" and does not invent a name.
    public static func timeoutText(_ op: Int, _ target: Target?) -> String {
        let who: String
        if let target {
            who = String(format: "Drone Pod %@ (pod %08x)", BtrxClient.nodeName(target.node), target.podId)
        } else {
            who = "the Drone Pod"
        }
        return "\(opLabel(op)): no response from \(who) within \(ackTimeoutMs / 1000) s. Check the link; IMU calibration needs Drone Pod firmware 0x0102 or later."
    }

    public static func opLabel(_ op: Int) -> String {
        switch op {
        case P.IMUCAL_OP_LEVEL: return "Level step"
        case P.IMUCAL_OP_STBD: return "Starboard step"
        case P.IMUCAL_OP_CLEAR: return "Clear"
        case P.IMUCAL_OP_QUERY: return "Check"
        case P.IMUCAL_OP_SESSION: return "Compass session"
        case P.IMUCAL_OP_SESSION_END: return "End compass session"
        default: return "Request \(op)"
        }
    }

    /// IMU_CAL_ACK status in plain words, with what to do (PROTOCOL.md status table).
    public static func statusText(_ status: Int) -> String {
        switch status {
        case P.IMUCAL_OK: return "OK."
        case P.IMUCAL_MOTION: return "The pod moved too much. Hold it still and try again."
        case P.IMUCAL_TILT_SMALL: return "The tip was too small (under 8°). Tip the starboard side down further, about 20°, and try again."
        case P.IMUCAL_NOT_LEVEL: return "The pod was not level (more than 20° off flat). Set it level and start again."
        case P.IMUCAL_NEED_LEVEL: return "The level step is needed first. Start again with the pod level."
        case P.IMUCAL_NO_IMU: return "No answer from the motion sensor: the port board or its IMU did not respond. Check the cable between the boards."
        case P.IMUCAL_NOT_ROLL: return "That was not a roll: the tip was mostly nose up or down, or diagonal. Tip only the starboard side down and try again."
        case P.IMUCAL_BAD_OP: return "The Drone Pod did not accept the request."
        case P.IMUCAL_SAVE_FAIL: return "Worked out but not saved: in use until the pod is powered off. Try the starboard step again."
        case P.IMUCAL_BUSY: return "The pod is still measuring. Wait a moment and try again."
        case P.IMUCAL_NO_COMPASS: return "No compass on this Drone Pod (LSM6DSOX build, or the chip is not in NDOF mode)."
        case P.IMUCAL_FIELD_DISTURBED: return "The field was disturbed or the chip reported an error. Nothing was saved. Move away from steel, power and vehicles and try again."
        case P.IMUCAL_SESSION_TIMEOUT: return "The session timed out after 5 minutes. Nothing was saved."
        case P.IMUCAL_NO_SESSION: return "The pod had no session open: it already finished or timed out. Tap Check to see whether a compass calibration is saved."
        default: return "Unknown answer from the pod (status \(status))."
        }
    }

    public static func savedText(_ a: BtrxProtocol.ImuCalAck) -> String {
        let q = a.hdgQ.map { " Heading quality: \(P.hdgQName($0))." } ?? ""
        let ref = a.refUt.map { " Reference field \($0) µT." } ?? ""
        return "Compass calibration saved on the pod.\(q)\(ref)"
    }

    /// The "Check" answer in words.
    public static func describe(_ a: BtrxProtocol.ImuCalAck) -> String {
        if a.status == P.IMUCAL_BUSY { return "The pod is still measuring a calibration step." }
        let mount = (a.face == P.IMU_UNKNOWN && a.yPoints == P.IMU_UNKNOWN) ? "" :
            " Board \(faceWords(a.face)), its Y arrow pointing \(yWords(a.yPoints))."
        let cal = a.calibrated ? "A saved calibration is in use." : "No saved calibration: the pod uses the mounting set in its firmware build."
        return "\(cal)\(mount) Roll now \(signedDeg(a.rollX2)), pitch \(signedDeg(a.pitchX2))."
    }

    public static func faceWords(_ face: Int) -> String {
        switch face { case 0: return "component side up"; case 1: return "component side down"; default: return "facing unknown" }
    }

    public static func yWords(_ y: Int) -> String {
        switch y { case 0: return "forward"; case 1: return "aft"; case 2: return "to port"; case 3: return "to starboard"; default: return "unknown" }
    }

    public static func deg(_ x2: Int) -> String { String(format: "%.1f°", locale: Locale(identifier: "en_US_POSIX"), Double(x2) / 2.0) }
    public static func signedDeg(_ x2: Int) -> String { String(format: "%+.1f°", locale: Locale(identifier: "en_US_POSIX"), Double(x2) / 2.0) }

    /// "Calibration: system 3, gyro 3, accel 1, mag 2 (3 is full)".
    public static func calLine(_ cal: Int) -> String {
        "Calibration: system \(P.calSys(cal)), gyro \(P.calGyro(cal)), accel \(P.calAccel(cal)), mag \(P.calMag(cal)) (3 is full)"
    }

    /// "Heading: trusted" when the pod says so, otherwise "Heading quality: fair".
    public static func hdgLine(_ hdgQ: Int?, _ trusted: Bool?) -> String? {
        if trusted == true { return "Heading: trusted" }
        if let hdgQ { return "Heading quality: \(P.hdgQName(hdgQ))" }
        return nil
    }

    /// Field strength from ORIENT. The screen adds the field-off warning itself.
    public static func fieldLine(_ magUt: Int?, _ fieldOff: Bool?) -> String? {
        if magUt == nil && fieldOff == nil { return nil }
        if let magUt { return "Magnetic field: \(magUt) µT" }
        return "Magnetic field: not reported"
    }

    /// The Desk Pod screen's calibration line.
    public static func calibratedLine(_ v: View) -> String {
        let src = v.calibratedFromSteer ? "STEER" : "the pod's answer"
        switch v.calibrated {
        case nil: return "IMU calibration: not known yet (tap Check)."
        case true?: return "IMU calibration: a saved calibration is in use (\(src))."
        case false?: return "IMU calibration: none saved; the pod uses the mounting set in its firmware build (\(src))."
        }
    }
}
