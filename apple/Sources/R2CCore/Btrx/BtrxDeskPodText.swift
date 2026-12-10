import Foundation

/// The Desk Pod screen's wording, shared logic so the iPad and Android say the same
/// thing (Android: BtrxDeskPodText.kt; keep them matching).
public enum BtrxDeskPodText {
    public typealias Model = BtrxDeskPodModel
    /// Developer Tools entry and screen title (the btrx receiver system; the pods keep their names inside).
    public static let title = "BTRX"
    /// Top of the BTRX pane (Settings > Developer Tools > BTRX): opens the BTRX page in the system browser.
    public static let learnMore = "Learn more about BTRX"
    public static let learnMoreURL = "https://rid2caltopo.com/btrx"
    public static let usbPaused = "Desk Pod is attached by USB; Bluetooth paused"
    public static let bluetoothToggle = "Connect over Bluetooth"
    public static let podStaleHint = "Not asking any more: nod the drone pod twice again."
    /// iPad: the first Bluetooth connection waits up to 90 s for the PIN to be typed.
    public static let enterPIN = "Enter the PIN printed on the Desk Pod (\(MeshtasticPhoneAPI.defaultPIN) by default) when iPadOS asks."
    public static let pinHint = "Bluetooth PIN: printed on the Desk Pod (\(MeshtasticPhoneAPI.defaultPIN) by default for now)."
    // MARK: Desk Pod button confirmation (firmware 0x0108). Same as Android.

    public static let confirmPairTitle = "Change Drone Pod pairing?"
    public static let confirmPairBody = "The Desk Pod button was tapped. Confirm opens the Desk Pod's pairing window so a Drone Pod can pair. Cancel leaves the pairing as it is."
    public static let confirmResetTitle = "Factory reset the Desk Pod?"
    public static let confirmResetBody = "The Desk Pod button was held 10 s. A factory reset erases the Desk Pod's saved settings and its pairing, and cannot be undone. The Drone Pod must be paired again afterwards."
    public static let confirmOk = "Confirm"
    public static let confirmResetOk = "Factory reset"
    public static let confirmCancel = "Cancel"
    public static let confirmWaiting = "Confirmed. Waiting for the Desk Pod…"
    public static let deskResetWarning = "The Desk Pod was factory reset from its button and is no longer paired. Re-pair the Drone Pod (or Pair drone pod)."

    public static func confirmTitle(_ v: BtrxButtonConfirm.View) -> String {
        switch v.action {
        case BtrxProtocol.CFM_ACTION_DESK_PAIR: return confirmPairTitle
        case BtrxProtocol.CFM_ACTION_FACTORY_RESET: return confirmResetTitle
        default: return "Desk Pod button action \(v.action)?"
        }
    }

    public static func confirmBody(_ v: BtrxButtonConfirm.View) -> String {
        switch v.action {
        case BtrxProtocol.CFM_ACTION_DESK_PAIR: return confirmPairBody
        case BtrxProtocol.CFM_ACTION_FACTORY_RESET: return confirmResetBody
        default: return "The Desk Pod asks to confirm a button action this app does not know."
        }
    }

    public static func confirmCountdown(_ v: BtrxButtonConfirm.View) -> String {
        v.confirmSent ? confirmWaiting : "Nothing happens unless you confirm (\(v.secondsLeft) s left)."
    }

    /// Desk Pod pane: whether the Desk Pod asks this app before its button acts.
    public static func buttonConfirmLine(_ s: Model.Snapshot) -> String {
        let tail: String
        switch s.buttonConfirmLink {
        case .on: tail = "asks this app to confirm pairing or a factory reset"
        case .noLink: tail = "acts at once (no link to the Desk Pod)"
        case .oldFirmware: tail = "acts at once (confirmation needs Desk Pod firmware 0x0108)"
        case .notInFront: tail = "acts at once (this app is not in front)"
        }
        return "Desk Pod button: " + tail
    }

    public static let mute = "Mute"
    public static let clearMutes = "Clear mutes"
    // One Desk Pod and one Drone Pod per app: replace, never add another.
    public static let pairPod = "Pair drone pod"
    public static let replacePod = "Replace Drone Pod"
    public static let replacePodTitle = "Replace Drone Pod?"
    public static let replacePodOK = "Unpair and pair new"
    public static let replaceDesk = "Replace Desk Pod"
    public static let replaceDeskTitle = "Replace Desk Pod?"
    public static let replaceDeskOK = "Forget and scan"
    public static let replaceKeep = "Keep current"
    // Re-pair: the operator opens pairing; they then nod the Drone Pod to pair.
    public static let repairPod = "Re-pair Drone Pod"
    public static let repairPodTitle = "Re-pair Drone Pod?"
    public static let repairPodOK = "Open pairing"
    /// Under the quiet warning, only when another Drone Pod is on the air. Opens the Re-pair confirmation.
    public static let pairHeardPod = "Pair the Drone Pod that's on the air"
    public static let pairingHeld = "Pairing held (hardware fault). The saved pairing is not in use; it is not cleared. Repair the cable or IMU, or factory-reset only if you intend to clear it."
    public static let waitKey = "The Drone Pod accepted the pairing. Waiting for it to take the key (up to 60 s)."
    public static let waitKeyRepair = "The Drone Pod accepted the pairing. Waiting for it to take the key (up to 60 s). The previous pairing stays in use until then."
    public static let keyRetry = "The Drone Pod could not take the key (refused or the save failed); waiting for the Desk Pod to retry."
    public static let pairedOK = "Drone Pod paired."
    public static let repaired = "Drone Pod re-paired."
    public static let pairedPortQuiet = "Drone Pod paired, but its port board was not heard on the cable in the last 3 s. Check the cable between the boards."
    public static let keyNoSetHeld = "The Desk Pod is holding an unusable pairing, so it will not send a key. The previous Drone Pod pairing is unchanged. Repair the hardware or factory-reset the Desk Pod, then try again."
    public static let keyNoSetHeldNone = "The Desk Pod is holding an unusable pairing, so it will not send a key. No Drone Pod was paired."
    public static let keyTimeoutKept = "The Drone Pod did not finish pairing in 60 s, so it kept its previous pairing and key. This app still uses the previous Drone Pod."
    public static let keyTimeoutNone = "The Drone Pod did not finish pairing in 60 s. It is not paired. Try again."
    public static let staged = "Drone Pod reports the pairing is staged."

    /// Body of the "Re-pair Drone Pod?" confirmation.
    /// `nameHeardPod` adds one sentence when "Pair the Drone Pod that's on the air" opened it.
    public static func repairPodMessage(_ s: Model.Snapshot, nameHeardPod: Bool = false) -> String {
        let base = "This opens a 60 s pairing window on the Desk Pod and on any Drone Pod that hears the request. "
            + "Nod the Drone Pod, then confirm it is the pod in your hand. "
            + "Do it on the ground, not in flight. Steering keeps working meanwhile; if you do not confirm, the remembered pod stays paired as it was."
        guard nameHeardPod, let node = s.heardOtherPods.first?.node else { return base }
        return base + " Another Drone Pod \(BtrxClient.nodeName(node)) is on the air. Nod that pod if it is the one you want to pair."
    }

    // Own aircraft (saved): STEER_MUTE op 3 / 4 (firmware 0x0106); the local toggle stays for older builds.
    public static let ownSaved = "Own aircraft (saved)"
    public static let ownSavedDone = "Saved"
    public static let ownSavedRemove = "Remove"
    public static let ownSavedHint = "Saved on the Drone Pod: it leaves the address out of STEER and DETECT, also after a restart. Pick a source heard in the last 60 s."
    public static func ownSavedTitle(_ count: Int) -> String { "Own aircraft saved on the Drone Pod: \(count)" }
    public static func srcIdText(_ id: Int) -> String { String(format: "source %04X", id) }

    /// Body of the "Replace Drone Pod?" confirmation.
    public static func replacePodMessage(_ s: Model.Snapshot) -> String {
        let pod = s.pairedPod.map { String(format: "Drone Pod %@ (pod_id %08x)", BtrxClient.nodeName($0.node), $0.podId) } ?? "The current Drone Pod"
        return "\(pod) will be unpaired from this app, then pairing starts for the new pod. "
            + "The old pod keeps its own pairing until the new pairing completes, and keeps sending; this app ignores it until then."
    }

    /// Body of the "Replace Desk Pod?" confirmation.
    public static func replaceDeskMessage(_ s: Model.Snapshot) -> String {
        let desk = s.link.deviceName.map { "Desk Pod \($0)" } ?? "The current Desk Pod"
        return "\(desk) will be forgotten and the app will ask you which Desk Pod to use. The paired Drone Pod stays paired."
    }

    // Steering overlay hide/show (only the card on the stream tile). Same as Android.

    public static let steerPick = "Drone Pod is on this drone"
    public static let steerChooseAgain = "Choose another drone"
    public static let steerRoll = "Roll correction (debug; only after the bench roll check)"
    public static func steerTileLine(chosen: String?, liveCount: Int) -> String {
        if let chosen { return "Steering overlay on: \(chosen)" }
        if liveCount > 1 { return "Several streams are live: tap \"\(steerPick)\" on the drone carrying the pod." }
        return "Steering overlay on the live stream (one live)."
    }
    public static let steerNone = "No STEER yet (firmware 0x0101 or later sends one about every second once the pod is paired)."

    // Drone Pod IMU calibration (design doc section 29.3).
    public static let imuCalTitle = "Drone Pod IMU"
    public static let imuCalHint = "Calibrate once after the lid goes on, and again whenever the IMU board is refitted. Set the Drone Pod level and keep it still, then tap Calibrate. Needs Drone Pod firmware 0x0102 or later."
    public static let imuCalStart = "Calibrate"
    public static let imuCalStartAgain = "Start again"
    public static let imuCalStbd = "Start starboard step"
    public static let imuCalStbdRetry = "Retry starboard step"
    public static let imuCalCancel = "Cancel calibration"
    public static let imuCalClose = "Close"
    public static let imuCalCheck = "Check"
    public static let imuCalClear = "Clear saved calibration (mount and compass)"
    public static func imuCalCountdown(_ seconds: Int) -> String { "Measuring in \(seconds) s" }

    public static let imuCompassTitle = "Compass (BNO055 pods)"
    public static let imuCompassHint = "Compass calibration is done once on the airframe, outside and away from vehicles and steel, motors off. Fit the Drone Pod to the drone, tap Start compass session, then turn the drone slowly through figure-eights and quarter turns and hold it still. The pod saves the result by itself; there is nothing to confirm. Only Drone Pods with a BNO055 IMU, firmware 0x010F or later."
    public static let imuCompassStart = "Start compass session"
    public static let imuCompassEnd = "Stop without saving"
    public static let imuCompassEndNote = "Ends the session. Nothing is saved by ending it early."
    public static let compassStopTitle = "Stop compass session?"
    public static let compassStopBody = "Nothing will be saved. Keep turning the drone until it saves by itself (about 2 minutes)."
    public static let compassKeepTurning = "Keep turning"
    public static let compassStopAnyway = "Stop anyway"
    public static let compassAlmostDone = "Almost done: hold still for a few seconds until it says saved."
    public static func compassKeepTurningLine(_ mag: Int) -> String {
        let m = min(max(mag, 0), 3)
        return "Keep turning: slow figure-eights and quarter turns. Compass calibration \(m) of 3. It saves by itself; do not stop yet."
    }
    public static let uiNoPod = "No Drone Pod is paired."
    public static let uiLinkNotReady = "The Desk Pod link is not ready."
    public static let uiFirmwareOld = "The Drone Pod firmware is too old for this."
    public static let uiBusy = "Waiting for the Drone Pod to answer."
    public static let uiCountdown = "The starboard countdown is still running."
    public static let uiCompassOpen = "A compass session is open."
    public static let uiMountBusy = "Finish the mount calibration first."
    public static let uiNeedLevel = "The level step is not done yet."
    public static let uiNoCalInProgress = "No calibration is in progress."
    public static let uiFinishStep = "Finish or cancel the calibration step first."
    public static let uiEndCompassFirst = "End the compass session before clearing."
    public static let uiNoCompassOpen = "No compass session is open."
    public static let uiNoResult = "No calibration result to close."
    public static let uiNotNow = "Not available right now."
    public static let imuCompassClose = "Close"
    public static let imuCompassWaiting = "Waiting for the first orientation report…"
    public static let imuFieldOff = "The magnetic field is off from the saved reference: move away from steel or power."
    public static let imuRepeatPartA = "The pod suggests repeating the level and starboard steps (the chip's accelerometer offsets moved)."

    /// "Session open: 1:23 of up to 5:00".
    public static func compassElapsed(_ seconds: Int) -> String {
        let s = max(0, seconds)
        return String(format: "Session open: %d:%02d of up to 5:00", locale: Locale(identifier: "en_US_POSIX"), s / 60, s % 60)
    }

    /// "Compass: saved on the pod (heading quality good)" or "Compass: not saved".
    public static func compassSavedLine(saved: Bool, hdgQ: Int?) -> String {
        if saved {
            let q = hdgQ.map { " (heading quality \(BtrxProtocol.hdgQName($0)))" } ?? ""
            return "Compass: saved on the pod\(q)"
        }
        return "Compass: not saved"
    }
    public static let steerMuted = "A steering source is muted on the Drone Pod."

    /// `buildHash` is the paired pod HEALTH build. 32 from 0x0110, 8 when known and older,
    /// and no number when the build is unknown.
    public static func steerMuteHint(buildHash: Int?) -> String {
        let holds: String
        if let buildHash {
            let limit = buildHash >= BtrxPodMuteSync.MUTE32_FIRST_BUILD
                ? BtrxPodMuteSync.POD_MUTE_LIMIT_MAX
                : BtrxPodMuteSync.POD_MUTE_LIMIT_LEGACY
            holds = "The pod holds up to \(limit) mutes"
        } else {
            holds = "The pod holds a limited number of mutes"
        }
        return "Tap the overlay on the stream view to mute its source (for example a search team); the next strongest takes its place. \(holds); they clear when it restarts, and a muted source unheard for 60 s comes back under a new color."
    }

    /// Build to show in ``steerMuteHint(buildHash:)``. Nil while pod evidence is unknown or stale,
    /// and when OK/OLD evidence has no build number.
    public static func steerMuteBuild(_ s: Model.Snapshot) -> Int? {
        switch s.podBuild {
        case .OK(let build), .OLD(let build): return build
        case .UNKNOWN: return nil
        }
    }

    /// Bench line for the Desk Pod screen: src, hint word, kind, age (the swatch is drawn beside it).
    public static func steerLine(_ v: BtrxSteering.View) -> String {
        "Last STEER: src \(v.srcId) (\(BtrxProtocol.devClassName(v.devClass))), \(v.hint.word), \(ago(v.ageMs)) (steer_seq \(v.steerSeq))"
    }

    public enum StepStatus: Sendable { case pending, active, done, failed }

    public struct Step: Sendable, Equatable {
        public let title: String, status: StepStatus, detail: String
    }

    public static func linkLine(_ s: Model.Snapshot) -> String {
        let kind: String
        switch s.link.kind {
        case .bluetooth: kind = "Bluetooth"
        case .usb: kind = "USB (debug)"
        case .none: kind = "None"
        }
        return "\(kind): \(phaseName(s.link.phase))" + reconnectSuffix(s.link)
    }

    /// Bluetooth connects failing in a row: "; reconnecting, attempt N (last failure: ...)". Same as Android.
    public static func reconnectSuffix(_ link: Model.LinkStatus) -> String {
        if link.failedAttempts <= 0 || link.phase == .ready || link.phase == .off || link.phase == .pausedForUSB { return "" }
        let last = link.lastFailure.map { " (last failure: \($0))" } ?? ""
        return "; reconnecting, attempt \(link.failedAttempts + 1)\(last)"
    }

    public static func phaseName(_ p: Model.LinkPhase) -> String {
        switch p {
        case .off: return "off"
        case .unavailable: return "unavailable"
        case .noPermission: return "permission needed"
        case .scanning: return "looking for the Desk Pod"
        case .bonding: return "pairing with the Desk Pod (enter the PIN)"
        case .connecting: return "connecting"
        case .configuring: return "reading configuration"
        case .ready: return "connected"
        case .retryWait: return "waiting to retry"
        case .awaitingChoice: return "waiting for you to choose a Desk Pod"
        case .declined: return "no Desk Pod chosen"
        case .pausedForUSB: return "paused (USB attached)"
        }
    }

    public static func deviceLine(_ s: Model.Snapshot) -> String? {
        let node = s.localNode.map(BtrxClient.nodeName)
        switch (s.link.deviceName, node) {
        case let (name?, node?): return "\(name) (node \(node))"
        case let (name?, nil): return name
        case let (nil, node?): return "Node \(node)"
        default: return nil
        }
    }

    public static func roleLine(_ s: Model.Snapshot) -> String {
        guard let r = s.role else { return "Role: not reported yet" }
        let held = r.flags & BtrxProtocol.FLAG_PAIRING_HELD != 0
        if r.role == BtrxProtocol.roleDroneImuFault {
            return "Role: drone-imu-fault (hardware fault: \(BtrxProtocol.droneFaultKind(r.flags) ?? "unknown")). This is a Drone Pod board, not a Desk Pod; it is not transmitting. Fix the IMU board or cable."
        }
        if r.role == BtrxProtocol.roleDeskPod && held {
            return "Role: Desk Pod (pairing held: this board has a pairing for a different role, a hardware fault). It is not a new Desk Pod."
        }
        if held {
            return "Role: \(BtrxProtocol.roleName(r.role)) (pairing held: this board has a pairing for a different role, a hardware fault)."
        }
        return r.role == BtrxProtocol.roleDeskPod ? "Role: Desk Pod" : "Role: \(BtrxProtocol.roleName(r.role)) (not a Desk Pod)"
    }

    public static func firmwareLine(_ s: Model.Snapshot) -> String {
        guard let r = s.role else { return "Firmware: not reported yet" }
        return "Firmware build: \(String(format: "0x%04x", r.buildHash)) (\(BtrxProtocol.buildSupportText(r.buildHash)))"
    }

    public static func healthLines(_ s: Model.Snapshot) -> [String] {
        var out: [String] = []
        if let h = s.dronePodHealth {
            let hh = h.health
            out.append("Drone Pod \(BtrxClient.nodeName(h.node)): \(hh.confirmed == 1 ? "confirmed" : "not confirmed"), \(hh.scanning == 1 ? "listening" : "not listening")")
            out.append(BtrxAttLog.linkHealth(rollDeg: s.podRollDeg, pitchDeg: s.podPitchDeg, ageS: s.podAttitudeAgeS))
            out.append("Last HEALTH: \(ago(s.nowMs - h.arrivalMs)) (pod uptime \(hh.uptimeS) s, flags \(BtrxProtocol.statusFlagNames(hh.flags)))")
            out.append("Desk Pod hears Drone Pod: RSSI \(h.rxRssi) dBm, SNR \(String(format: "%.1f", h.rxSnr)) dB")
            out.append("Drone Pod hears Desk Pod: RSSI \(hh.loraRssi) dBm, SNR \(hh.loraSnr) dB")
            if let e = hh.ext { out.append(contentsOf: dronePodExtLines(e)) }
            if let lost = hh.scanLostPerS { out.append(scanLostLine(lost)) }
            if s.pairedPod != nil, let line = BtrxPodBuild.firmwareLine(s.podBuild) { out.append(line) }
            if s.sawSrcReport {
                out.append(String(format: "Drone Pod reports: %d waiting, %d lost, %d missed on the air", s.srcUnsent, s.srcLost, s.srcMissed))
            }
            if let lines = cableLines(hh) { out.append(contentsOf: lines) }
        } else {
            out.append("Drone Pod: no HEALTH report yet (one arrives about every 60 s)")
            out.append(BtrxAttLog.linkHealth(rollDeg: s.podRollDeg, pitchDeg: s.podPitchDeg, ageS: s.podAttitudeAgeS))
            if s.pairedPod != nil, let line = BtrxPodBuild.firmwareLine(s.podBuild) { out.append(line) }
        }
        let last = s.lastDetectMs.map { ", last \(ago(s.nowMs - $0))" } ?? ""
        out.append("Detections: \(s.detectsLastMinute) in the last minute\(last)")
        if s.otherPodNodes > 0 { out.append("Other Drone Pods heard on the channel: \(s.otherPodNodes)") }
        if let lost = s.deskPhoneLost { out.append(deskPhoneLostLine(lost)) }
        let droneHeld = (s.dronePodHealth?.health.flags ?? 0) & BtrxProtocol.FLAG_PAIRING_HELD != 0
        let deskHeld = (s.deskHealthFlags ?? 0) & BtrxProtocol.FLAG_PAIRING_HELD != 0
        if droneHeld || deskHeld { out.append(pairingHeld) }
        // Desk Pod HEALTH from byte 30: only phone_lost and reset_reason mean anything (38-43 are always 0).
        if let e = s.deskHealthExt { out.append("Desk Pod last reset: \(resetReasonText(e.resetReason))") }
        out.append(contentsOf: deskPowerLines(s))
        out.append(deskWindowLine(s))
        return out
    }

    /// The Desk Pod's own HEALTH supply fields (build 0x010B, PROTOCOL.md "Supply fields"):
    /// rails, USB power, why it started and the warnings. Same lines as Android.
    public static func deskSupplyLines(_ w: BtrxProtocol.HealthPower) -> [String] {
        typealias P = BtrxProtocol
        func mv(_ v: Int) -> String { v == 0 ? "not read yet" : "\(v) mV" }
        var out = ["Desk Pod supply: VDD \(mv(w.vddMv)) (min \(w.vddMinMv) mV), VDDH \(mv(w.vddhMv)) (min \(w.vddhMinMv) mV), "
            + "VBAT " + (w.vbatMv == 0 ? "none seen" : "\(w.vbatMv) mV")]
        out.append("Desk Pod USB power: " + (w.powerFlags & P.PWR_VBUS != 0 ? "present" : "ABSENT")
            + ", lost \(w.vbusDrops) time\(w.vbusDrops == 1 ? "" : "s") while running (flags \(P.powerFlagNames(w.powerFlags)))")
        out.append("Desk Pod started by: \(P.bootCauseName(w.bootCause))")
        var warn: [String] = []
        if w.powerFlags & P.PWR_VDD_LOW != 0 { warn.append("3.3 V rail below 3.0 V") }
        if w.powerFlags & P.PWR_POF != 0 { warn.append("supply sagged (power-fail) since it started") }
        if w.powerFlags & P.PWR_PREV_POF != 0 { warn.append("supply sagged in the run before") }
        if w.powerFlags & P.PWR_PREV_VBUS_LOST != 0 { warn.append("USB power lost in the run before") }
        if !warn.isEmpty { out.append("Desk Pod power warning: " + warn.joined(separator: "; ")) }
        return out
    }

    /// A debug log line when the Desk Pod's supply state changes (flags, drops, boot cause), else nil.
    public static func deskSupplyChange(_ old: BtrxProtocol.HealthPower?, _ new: BtrxProtocol.HealthPower) -> String? {
        if let o = old, o.powerFlags == new.powerFlags, o.vbusDrops == new.vbusDrops, o.bootCause == new.bootCause { return nil }
        return "desk pod power:" + BtrxFrameLog.powerFields(new)
    }

    /// Desk Pod power (Nov 17): went silent, restarted after a drop, and its standard
    /// DeviceMetrics when it sends them. Same lines as Android.
    public static func deskPowerLines(_ s: Model.Snapshot) -> [String] {
        var out: [String] = []
        if s.deskSilent { out.append((s.deskSilentPowerOk ? BtrxDeskPodPower.linkDropped : BtrxDeskPodPower.silent) + (s.deskSilentReason.map { " (link lost: \($0))" } ?? "")) }
        if let r = s.deskRestart {
            let down = r.downMs.map { "; back about \($0 / 1000) s after the link dropped" } ?? ""
            out.append("\(r.text) \(ago(s.nowMs - r.atMs)) (uptime \(r.uptimeS) s\(down))")
        }
        if let w = s.deskHealthPower { out.append(contentsOf: deskSupplyLines(w)) }
        if let m = s.deskDeviceMetrics, let line = BtrxDeskPodPower.metricsLine(m) {
            out.append(line + (s.deskDeviceMetricsAtMs.map { ", \(ago(s.nowMs - $0))" } ?? ""))
        }
        return out
    }

    /// The Desk Pod's pairing state, from DESK_PAIR (not HEALTH). Same as Android.
    public static func deskWindowLine(_ s: Model.Snapshot) -> String {
        s.windowOpen ? "Desk Pod pairing window: open, \(s.windowSecondsLeft) s left (\(deskPairSourceText(s.windowSource)))"
            : "Desk Pod pairing window: closed"
    }

    /// DESK_PAIR source: 1 button, 2 phone/USB-opened (DESK_PAIR), 3 app-opened (PAIR_OPEN, build 0x0107).
    public static func deskPairSourceText(_ src: Int) -> String {
        switch src {
        case BtrxProtocol.deskSrcButton: return "button"
        case BtrxProtocol.deskSrcLink: return "phone/USB-opened"
        case BtrxProtocol.deskSrcPairOpen: return "app-opened"
        default: return "source \(src)"
        }
    }

    /// Drone Pod HEALTH offset 44 (build 0x010A; absent on 0x0109). Same as Android.
    /// Pod B cable from a 69-byte or longer HEALTH. Nil when those bytes are absent.
    public static func cableLines(_ h: BtrxProtocol.Health) -> [String]? {
        let uart = h.uartState
        let lost = h.portUartLostPerS
        if uart == nil && lost == nil { return nil }
        let lostN = lost ?? 0
        let line: String
        if let uart {
            let fb = (uart & BtrxProtocol.uartFallbackMask) >> 1
            let fresh = uart & BtrxProtocol.uartPortStatFresh == 0 ? "no data, " : ""
            line = "Pod cable: \(fresh)\(fb) fallbacks, \(lostN) frames lost/s"
        } else {
            line = "Pod cable: \(lostN) frames lost/s"
        }
        let scan = h.portScanLostPerS == nil ? "Pod B scan lost: no data" : "Pod B scan lost: \(h.portScanLostPerS!)/s"
        return [line, scan]
    }

    public static func scanLostLine(_ perS: Int) -> String { "Drone Pod scan reports lost: \(perS) per second" }

    /// Drone Pod HEALTH fields from build 0x0106 (offsets 34-43).
    public static func dronePodExtLines(_ e: BtrxProtocol.HealthExt) -> [String] {
        ["Drone Pod last reset: \(resetReasonText(e.resetReason))",
         "Drone Pod pairing window last opened by: \(pairSourceText(e.pairSource)); nods ignored while paired: \(e.nodsIgnored)",
         "Drone Pod leaves out: \(excludeText(e.excludeFlags)); \(e.excludedPerS) ad(s) left out per second"]
    }

    /// reset_reason (nRF52 RESETREAS) in words; the hex value too unless it is 0.
    public static func resetReasonText(_ v: UInt32) -> String {
        if v == 0 { return "power on or brown-out" }
        let words = ["reset-pin": "reset pin", "watchdog": "watchdog", "soft-reset": "software reset", "lockup": "CPU lockup",
                     "wake-pin": "wake from pin", "wake-lpcomp": "wake from LPCOMP", "wake-debug": "debug interface",
                     "wake-nfc": "wake from NFC", "wake-usb": "wake from USB"]
        let names = BtrxProtocol.resetReasonNames(v).split(separator: ",").map { words[String($0)] ?? String($0) }.joined(separator: ", ")
        return "\(names) (\(String(format: "0x%x", v)))"
    }

    public static func pairSourceText(_ src: Int) -> String {
        switch src {
        case BtrxProtocol.pairSrcNone: return "nothing since it started"
        case BtrxProtocol.pairSrcNod: return "a nod (not paired yet)"
        case BtrxProtocol.pairSrcApp: return "this app (Re-pair)"
        case BtrxProtocol.pairSrcAppNod: return "this app and a nod (Re-pair)"
        default: return "unknown (\(src))"
        }
    }

    /// exclude_flags: which of its own boards, the Desk Pod and DJI the pod leaves out of STEER and DETECT.
    public static func excludeText(_ flags: Int) -> String {
        let items: [(Int, String)] = [(BtrxProtocol.EXCL_OWN, "its own board"), (BtrxProtocol.EXCL_OTHER_BOARD, "the other board"),
                                      (BtrxProtocol.EXCL_DESK_POD, "the Desk Pod"), (BtrxProtocol.EXCL_DJI, "DJI"), (BtrxProtocol.EXCL_DJI_OWN, "an own aircraft")]
        let on = items.filter { flags & $0.0 != 0 }.map { $0.1 }
        let off = items.filter { flags & $0.0 == 0 }.map { $0.1 }
        if on.isEmpty { return "nothing yet (\(off.joined(separator: ", ")) not known)" }
        if off.isEmpty { return on.joined(separator: ", ") }
        return on.joined(separator: ", ") + " (not yet: " + off.joined(separator: ", ") + ")"
    }

    /// Desk Pod HEALTH phone_lost (build 0x0104): messages dropped from its full queue to this app.
    public static func deskPhoneLostLine(_ lost: UInt32) -> String {
        "Desk Pod to app: \(lost == UInt32.max ? "4294967295+" : String(lost)) message(s) dropped since the Desk Pod started (queue full)"
    }

    /// "Live frames: ..." plus the packets dropped before btrx decoding, when there are any.
    public static func liveFramesLine(_ s: Model.Snapshot) -> String {
        let dropped = s.droppedEncrypted + s.droppedOtherPort == 0 ? ""
            : "; dropped: encrypted=\(s.droppedEncrypted) other-port=\(s.droppedOtherPort)"
        return countsLine("Live frames", s.liveCounts) + dropped
    }

    public static func countsLine(_ label: String, _ counts: [String: Int]) -> String {
        "\(label): " + (counts.isEmpty ? "none" : counts.keys.sorted().map { "\($0)=\(counts[$0]!)" }.joined(separator: " "))
    }

    public static func pairedLine(_ s: Model.Snapshot) -> String? {
        s.pairedPod.map {
            // dev_a / dev_b are 0 for a pod adopted from its live HEALTH (not paired in this app): not known.
            $0.devA == 0 && $0.devB == 0
                ? String(format: "Paired Drone Pod: %@, pod_id %08x", BtrxClient.nodeName($0.node), $0.podId)
                : String(format: "Paired Drone Pod: %@, pod_id %08x, dev_a %08x, dev_b %08x", BtrxClient.nodeName($0.node), $0.podId, $0.devA, $0.devB)
        }
    }

    /// 24-hour clock in `zone` (the device zone on screen; tests pass a fixed zone). Example: 17:23.
    public static func clockHm(_ ms: Int64, zone: TimeZone = .current) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = zone
        f.dateFormat = "HH:mm"
        return f.string(from: Date(timeIntervalSince1970: Double(ms) / 1000.0))
    }

    /// 12-hour clock for the Desk Pod dropout line only. Example: 9:58 AM, 12:05 PM.
    /// `en_US_POSIX`, unpadded hour. "silent since" stays on ``clockHm``.
    public static func clockHma(_ ms: Int64, zone: TimeZone = .current) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = zone
        f.dateFormat = "h:mm a"
        f.amSymbol = "AM"
        f.pmSymbol = "PM"
        return f.string(from: Date(timeIntervalSince1970: Double(ms) / 1000.0))
    }

    /// First line of Link health. `zone` is the device zone on screen; tests pass a fixed zone.
    public static func deskLinkDropoutLine(_ s: Model.Snapshot, zone: TimeZone = .current) -> String {
        s.deskLinkDrops.summary(nowMs: s.nowMs, zone: zone)
    }

    /// Newest dropouts, at most five. Nil when this session has none.
    public static func deskLinkDropoutRecent(_ s: Model.Snapshot, zone: TimeZone = .current) -> String? {
        s.deskLinkDrops.recentLine(nowMs: s.nowMs, zone: zone)
    }

    /// Warnings under the paired pod: an unexpected pod_id from it, or the paired pod quiet.
    /// `zone` formats "silent since HH:mm". The device default on screen; tests pass a fixed zone.
    public static func pairedPodWarnings(_ s: Model.Snapshot, zone: TimeZone = .current) -> [String] {
        guard s.pairedPod != nil else { return [] }
        var w: [String] = []
        if let id = s.lastMismatchPodId, s.pairedPodIdMismatches > 0 {
            w.append(String(format: "Paired Drone Pod is sending pod_id %08x (%d frame(s) ignored); re-pair it.", id, s.pairedPodIdMismatches))
        }
        if s.pairedPodQuiet { w.append(pairedQuietLine(s, zone: zone)) }
        return w
    }

    /// The quiet line: names the paired pod, and another pod on the air when there is one.
    public static func pairedQuietLine(_ s: Model.Snapshot, zone: TimeZone = .current) -> String {
        let name = s.pairedPod.map { BtrxClient.nodeName($0.node) } ?? ""
        let head = s.lastPairedHeardMs == 0
            ? "Paired pod \(name) has not been heard this session"
            : "Paired pod \(name) silent since \(clockHm(s.lastPairedHeardMs, zone: zone))"
        let others = s.heardOtherPods
        if others.isEmpty { return "\(head)." }
        let recent = BtrxClient.nodeName(others[0].node)
        let more = others.count - 1
        let suffix = more == 0 ? "" : " (and \(more) more)"
        return "\(head); another Drone Pod \(recent) is on the air\(suffix)."
    }

    public static let waitingForNod = "Drone Pod is waiting for a nod."

    public static func steps(_ p: Model.Pairing, waitingForNod: Bool = false, staged: Bool = false) -> [Step] {
        let order: [Model.PairStep] = [.openWindow, .waitNod, .podFound, .confirming, .waitKey]
        let current: Model.PairStep?
        switch p.step {
        case .failed: current = p.failedAt
        case .cancelled, .idle, .paired: current = nil
        default: current = p.step
        }
        let currentIndex = current.flatMap { order.firstIndex(of: $0) } ?? (p.step == .paired ? order.count : -1)
        let c = p.candidate
        return order.enumerated().map { i, step in
            let status: StepStatus
            if p.step == .idle { status = .pending }
            else if p.step == .cancelled { status = (c != nil && i <= 1) ? .done : .pending }
            else if i < currentIndex { status = .done }
            else if i == currentIndex { status = p.step == .failed ? .failed : .active }
            else { status = .pending }
            switch step {
            case .openWindow:
                return Step(title: "Desk Pod opens its pairing window", status: status,
                            detail: status == .active ? "Asked over the link." : "")
            case .waitNod:
                var detail = ""
                if status == .active {
                    detail = "\(p.windowSecondsLeft) s left in the pairing window. Hold the pod still for 3 s, then tip it at least 25° and back, twice."
                    if waitingForNod { detail += " \(Self.waitingForNod)" }
                }
                return Step(title: "Nod the drone pod twice", status: status, detail: detail)
            case .podFound:
                return Step(title: "Confirm the Drone Pod", status: status,
                            detail: (c.map(candidateLine) ?? "") + (p.podStale && status == .active ? "\n\(podStaleHint)" : ""))
            case .confirming:
                let detail: String
                if p.aOk != nil {
                    detail = acknowledgeDetail(p)
                } else if status == .active {
                    detail = "PAIR_CONFIRM sent (try \(p.confirmTries)); waiting for PAIR_ACK."
                } else { detail = "" }
                return Step(title: "Drone Pod acknowledges", status: status, detail: detail)
            case .waitKey:
                var detail = ""
                if status == .active {
                    detail = "Waiting for the Drone Pod to take the key."
                    if staged { detail += " \(Self.staged)" }
                }
                return Step(title: "Drone Pod takes the key", status: status, detail: detail)
            default:
                return Step(title: String(describing: step), status: status, detail: "")
            }
        }
    }

    private static func acknowledgeDetail(_ p: Model.Pairing) -> String {
        guard let aOk = p.aOk else { return "" }
        if aOk == 1 {
            let port: String
            switch p.bOk {
            case 1: port = " Port board heard on the cable in the last 3 s: yes."
            case 0: port = " Port board heard on the cable in the last 3 s: no."
            default: port = ""
            }
            return "The Drone Pod accepted the pairing.\(port)"
        }
        let flags = p.ackFlags.map { " flags=\(BtrxProtocol.statusFlagNames($0))" } ?? ""
        return "The Drone Pod did not take the pairing (a_ok=\(aOk)).\(flags)"
    }

    public static func candidateLine(_ c: Model.Candidate) -> String {
        String(format: "%@  dev_a %08x  dev_b %08x  imu_ok %d  RSSI %d dBm  SNR %.1f dB", BtrxClient.nodeName(c.node), c.devA, c.devB, c.imuOk, c.rssi, c.snr)
    }

    public static func ago(_ ms: Int64) -> String {
        let s = max(ms, 0) / 1000
        return s < 120 ? "\(s) s ago" : "\(s / 60) min ago"
    }
}
