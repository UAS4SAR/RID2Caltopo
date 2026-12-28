import R2CAppleRadios
import R2CCore
import SwiftUI

/// Main menu > BTRX: the btrx Desk Pod Bluetooth link, its status and link health,
/// and the "Pair drone pod" flow. Same sections, order and wording as Android's
/// DeskPodScreen. "Dismiss" only hides this panel; the link keeps running (a calibration
/// in progress too). "Cancel pairing" ends a pairing in progress; "Cancel calibration"
/// ends the IMU calibration flow. One Desk Pod and one Drone Pod per app: "Replace Desk
/// Pod" / "Replace Drone Pod" ask first, then forget or unpair the current one; there is
/// no "Pair another".
struct DeskPodView: View {
    @ObservedObject var center: BtrxDeskPodCenter
    let onDismiss: () -> Void
    @State private var replacing: Replacing?
    @State private var confirmStopCompass = false

    private enum Replacing: Identifiable { case deskPod, dronePod, repairDronePod, repairHeardPod; var id: Self { self } }

    private typealias Text_ = BtrxDeskPodText
    private static let green = Color(red: 0x2E / 255, green: 0x7D / 255, blue: 0x32 / 255)

    var body: some View {
        let s = center.snapshot
        NavigationStack {
            ScrollViewReader { proxy in
            ScrollView {
                VStack(alignment: .leading, spacing: 6) {
                    BtrxReadinessDeskCard(report: s.readiness, onCalibrate: {
                        center.logUiTap("card_calibrate")
                        withAnimation { proxy.scrollTo("btrx-imu", anchor: .top) }
                    }, onCompass: {
                        center.logUiTap("card_compass")
                        withAnimation { proxy.scrollTo("btrx-compass", anchor: .top) }
                    })
                    // The map's button panel is behind this sheet: show it here too.
                    if let v = s.buttonConfirm { BtrxButtonConfirmCard(center: center, view: v).padding(.bottom, 8) }
                    if case .asking(let prompt) = s.deskPodChoice {
                        BtrxDeskPodChoiceCard(center: center, prompt: prompt).padding(.bottom, 8)
                    }
                    // Opens in Safari (the system browser), like Android's ACTION_VIEW.
                    if let url = URL(string: Text_.learnMoreURL) {
                        Link(Text_.learnMore, destination: url)
                    }
                    section("Connection")
                    Toggle(Text_.bluetoothToggle, isOn: Binding(get: { center.bluetoothEnabled }, set: { center.setBluetoothEnabled($0) }))
                    if s.bluetoothPausedForUSB {
                        Text(Text_.usbPaused).fontWeight(.semibold).foregroundStyle(.orange)
                    }
                    Text(Text_.linkLine(s)).fontWeight(.semibold)
                    if !s.link.detail.isEmpty { Text(s.link.detail).font(.footnote) }
                    if let device = Text_.deviceLine(s) { Text(device) }
                    Text(Text_.pinHint).font(.footnote).foregroundStyle(.secondary)
                    if center.bluetoothEnabled {
                        Button(Text_.replaceDesk) { replacing = .deskPod }.buttonStyle(.bordered)
                    }
                    if BtrxDeskPodChoice.showsLookForDeskPods(s.link.phase) {
                        Button(BtrxDeskPodChoice.lookForDeskPods) { center.lookForDeskPods() }.buttonStyle(.bordered)
                    }

                    Divider().padding(.vertical, 6)
                    section("Desk Pod")
                    Text(Text_.roleLine(s))
                    Text(Text_.firmwareLine(s))
                    BtrxFirmwareRows(center: center, session: center.ota, place: .desk)
                    Text(Text_.buttonConfirmLine(s)).font(.footnote)
                    if let n = s.buttonLastNotice { Text(n.text).font(.footnote) }

                    Divider().padding(.vertical, 6)
                    section("Link health")
                    Text(Text_.deskLinkDropoutLine(s))
                    if let recent = Text_.deskLinkDropoutRecent(s) {
                        Text(recent).font(.footnote)
                    }
                    ForEach(Text_.healthLines(s), id: \.self) { Text($0) }
                    Toggle("Read device info", isOn: Binding(get: { s.readDeviceInfo }, set: { center.setReadDeviceInfo($0) }))
                    Toggle("Include private addresses", isOn: Binding(get: { s.includePrivateAddresses }, set: { center.setIncludePrivateAddresses($0) }))
                    Text(s.scanStatusText)
                    Text(Text_.liveFramesLine(s)).font(.footnote)
                    Text(Text_.countsLine("Backlog frames (old, display only)", s.backlogCounts)).font(.footnote)
                    BtrxBearingStatusLines(center: center)

                    Divider().padding(.vertical, 6)
                    section("Pair drone pod")
                    if s.deskResetAtMs != nil { Text(Text_.deskResetWarning).fontWeight(.semibold).foregroundStyle(.red) }
                    if let line = Text_.pairedLine(s) {
                        Text(line)
                        ForEach(Text_.pairedPodWarnings(s), id: \.self) { Text($0).font(.footnote).foregroundStyle(.red) }
                        if s.canPairHeardPod {
                            Button(Text_.pairHeardPod) { replacing = .repairHeardPod }.buttonStyle(.bordered)
                        }
                    }
                    if s.windowOpen && s.pairing.step == .idle {
                        Text("The Desk Pod pairing window is open (\(s.windowSecondsLeft) s left, \(Text_.deskPairSourceText(s.windowSource))).").font(.footnote)
                    }
                    pairing(s.pairing)

                    Divider().padding(.vertical, 6)
                    section(Text_.imuCalTitle).id("btrx-imu")
                    imuCalSection(s)

                    Divider().padding(.vertical, 6)
                    section("Steering")
                    // Ken, Nov 23: read only; telemetry follows the primary window and cannot be turned off.
                    Text(BtrxTelemetryRoute.shownOnLine(center.telemetryWindow)).fontWeight(.semibold)
                    Text(BtrxTelemetryRoute.hint).font(.footnote).foregroundStyle(.secondary)
                    if let st = s.lastSteer {
                        HStack {
                            SteeringMark(view: st, size: 36)
                            Text(Text_.steerLine(st))
                        }
                        Text(st.clue).fontWeight(.semibold)
                        if st.muted { Text(Text_.steerMuted).fontWeight(.semibold) }
                    } else {
                        Text(Text_.steerNone).font(.footnote)
                    }
                    Text(Text_.steerMuteHint(buildHash: Text_.steerMuteBuild(s))).font(.footnote).foregroundStyle(.secondary)
                    if s.pairedPod != nil {
                        Button(Text_.clearMutes) { center.clearSteeringMutes() }.buttonStyle(.bordered)
                    }
                    Text(Text_.steerTileLine(chosen: center.steeringStreamID, liveCount: center.liveSteeringStreams.count)).font(.footnote)
                    if center.steeringStreamID != nil {
                        Button(Text_.steerChooseAgain) { center.chooseSteeringStream(nil) }.buttonStyle(.bordered)
                    }
                    Toggle(Text_.steerRoll, isOn: Binding(get: { s.steeringRollCorrection }, set: { center.setSteeringRollCorrection($0) }))
                        .font(.footnote)

                    Divider().padding(.vertical, 6)
                    section(BtrxBearingText.section)
                    BtrxBearingSection(center: center)
                }
                .frame(maxWidth: 720, alignment: .leading)
                .padding()
            }
            .navigationTitle(Text_.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Dismiss", action: onDismiss) }
            }
            .onAppear { center.noteDeskPodCover(true) }
            .onDisappear { center.noteDeskPodCover(false) }
            .alert(alertTitle(replacing),
                   isPresented: Binding(get: { replacing != nil }, set: { if !$0 { replacing = nil } }),
                   presenting: replacing) { r in
                switch r {
                case .dronePod: Button(Text_.replacePodOK, role: .destructive) { center.replacePairedPod() }
                case .repairDronePod, .repairHeardPod: Button(Text_.repairPodOK) { center.repairDronePod() }
                case .deskPod: Button(Text_.replaceDeskOK, role: .destructive) { center.forgetDeskPod() }
                }
                Button(Text_.replaceKeep, role: .cancel) {}
            } message: { r in
                switch r {
                case .dronePod: Text(Text_.replacePodMessage(s))
                case .repairDronePod: Text(Text_.repairPodMessage(s))
                case .repairHeardPod: Text(Text_.repairPodMessage(s, nameHeardPod: true))
                case .deskPod: Text(Text_.replaceDeskMessage(s))
                }
            }
            }
        }
    }

    private func section(_ title: String) -> some View {
        Text(title).font(.headline).padding(.top, 4)
    }
}

/// Pre-flight card (RC-31). Not dismissible: this is where the pilot fixes it.
private struct BtrxReadinessDeskCard: View {
    let report: BtrxReadiness.Report
    let onCalibrate: () -> Void
    let onCompass: () -> Void
    private static let green = Color(red: 0x2E / 255, green: 0x7D / 255, blue: 0x32 / 255)

    private var tone: Color {
        if !report.fails.isEmpty { return .red }
        if !report.advisories.isEmpty { return .orange }
        return Self.green
    }

    private var title: String {
        if !report.fails.isEmpty { return BtrxReadiness.notReadyTitle }
        if !report.advisories.isEmpty { return BtrxReadiness.advisoryTitle }
        return BtrxReadiness.readyBadge
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("Before flight").font(.subheadline).fontWeight(.semibold)
            ForEach(Array(report.beforeFlight.enumerated()), id: \.offset) { _, step in
                HStack(alignment: .top, spacing: 8) {
                    Text(step.ok == true ? "✓" : step.ok == false ? "✗" : "○")
                        .foregroundStyle(step.ok == true ? Self.green : step.ok == false ? Color.red : Color.secondary)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(step.line)
                        if let detail = step.detail, !detail.isEmpty {
                            Text(detail).font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                }
            }
            Text(title)
                .font(.headline)
                .foregroundStyle(tone)
            ForEach(Array(report.fails.enumerated()), id: \.offset) { _, item in
                Text(item.text).foregroundStyle(.red)
            }
            ForEach(Array(report.advisories.enumerated()), id: \.offset) { _, item in
                Text(item.text).foregroundStyle(.orange)
            }
            if report.cardButton == .calibrate {
                Button(report.cardButton.title, action: onCalibrate).buttonStyle(.borderedProminent)
            } else if report.cardButton == .compass {
                Button(report.cardButton.title, action: onCompass).buttonStyle(.borderedProminent)
            }
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
                .background(tone.opacity(0.12), in: RoundedRectangle(cornerRadius: 10))
        .padding(.bottom, 8)
    }
}

private extension DeskPodView {

    /// Drone Pod IMU calibration (design doc section 29.3): Calibrate (level step at once),
    /// then Start starboard step (countdown, then starboard down), results in plain words,
    /// Retry starboard step after a failed one, Check and Clear saved calibration. Same as
    /// Android's ImuCalSection.
    @ViewBuilder
    private func imuCalSection(_ s: BtrxDeskPodModel.Snapshot) -> some View {
        if let v = s.imuCal {
            let gates = BtrxUiGates.evaluate(paired: s.pairedPod != nil,
                                             linkReady: s.link.phase == .ready && !s.bluetoothPausedForUSB,
                                             droneBuild: s.gateDroneBuild, view: v, firmwareTooOld: s.podBuildTooOld)
            Text(BtrxImuCal.calibratedLine(v)).fontWeight(v.calibrated == true ? .semibold : .regular)
            Text(Text_.imuCalHint).font(.footnote).foregroundStyle(.secondary)
            if !v.message.isEmpty {
                Text(v.message)
                    .fontWeight(v.step == .CALIBRATED ? .semibold : .regular)
                    .foregroundStyle(v.step == .FAILED ? Color.red : Color.primary)
            }
            if v.step == .STBD_COUNTDOWN {
                Text(Text_.imuCalCountdown(v.countdownS)).font(.title2).monospacedDigit()
            }
            HStack(spacing: 8) {
                if v.canStartStarboard || v.step == .STBD_COUNTDOWN {
                    disabledButton(v.step == .FAILED ? Text_.imuCalStbdRetry : Text_.imuCalStbd, id: "imu_starboard", gates: gates, prominent: true) {
                        center.startImuCalStarboard()
                    }
                }
                disabledButton(v.step == .IDLE ? Text_.imuCalStart : Text_.imuCalStartAgain, id: "imu_calibrate", gates: gates,
                               prominent: v.step == .IDLE && !v.canStartStarboard) {
                    center.startImuCal()
                }
                if v.canCancel { Button(Text_.imuCalCancel) { center.cancelImuCal() }.buttonStyle(.bordered) }
                if v.canClose { Button(Text_.imuCalClose) { center.closeImuCalResult() } }
            }
            if let reason = gates["imu_calibrate"]?.reason, !reason.isEmpty {
                Text(reason).font(.footnote).foregroundStyle(.secondary)
            }
            if v.canStartStarboard || v.step == .STBD_COUNTDOWN, let reason = gates["imu_starboard"]?.reason, !reason.isEmpty {
                Text(reason).font(.footnote).foregroundStyle(.secondary)
            }
            HStack(spacing: 8) {
                disabledButton(Text_.imuCalCheck, id: "imu_check", gates: gates) { center.checkImuCal() }
                disabledButton(Text_.imuCalClear, id: "imu_clear", gates: gates) { center.clearImuCal() }
            }
            if let reason = gates["imu_check"]?.reason, !reason.isEmpty, gates["imu_check"]?.enabled != true {
                Text(reason).font(.footnote).foregroundStyle(.secondary)
            }
            if gates["imu_clear"]?.enabled != true, let reason = gates["imu_clear"]?.reason, reason != gates["imu_check"]?.reason {
                Text(reason).font(.footnote).foregroundStyle(.secondary)
            }
            compassBlock(v.compass, gates: gates)
        }
    }

    @ViewBuilder
    private func disabledButton(_ title: String, id: String, gates: [String: BtrxUiGate], prominent: Bool = false, action: @escaping () -> Void) -> some View {
        if prominent {
            Button(title, action: action).buttonStyle(.borderedProminent).disabled(gates[id]?.enabled != true)
        } else {
            Button(title, action: action).buttonStyle(.bordered).disabled(gates[id]?.enabled != true)
        }
    }

    /// Compass session on a BNO055 Drone Pod. No airframe field: this app has no airframe concept yet
    /// (the request omits the tag). Every send is a tap on one of these buttons.
    @ViewBuilder
    private func compassBlock(_ c: BtrxImuCal.CompassView, gates: [String: BtrxUiGate]) -> some View {
        Text(Text_.imuCompassTitle).fontWeight(.semibold).padding(.top, 8).id("btrx-compass")
        Text(Text_.imuCompassHint).font(.footnote).foregroundStyle(.secondary)
        let failed = c.state == .NOT_SAVED || c.state == .OVER_UNKNOWN
        if !c.message.isEmpty {
            Text(c.message).foregroundStyle(failed ? Color.red : Color.primary)
        }
        if c.state == .OPEN {
            let mag = c.calStatus.map { BtrxProtocol.calMag($0) } ?? 0
            let system = c.calStatus.map { BtrxProtocol.calSys($0) } ?? 0
            ProgressView(value: Double(min(mag, 3)), total: 3)
            if let elapsed = c.sessionElapsedS { Text(Text_.compassElapsed(elapsed)) }
            if mag == 3 && system >= 2 {
                Text(Text_.compassAlmostDone)
            } else {
                Text(Text_.compassKeepTurningLine(mag))
            }
            if let cal = c.calStatus { Text(BtrxImuCal.calLine(cal)) }
            if let heading = BtrxImuCal.hdgLine(c.hdgQ, c.trusted) { Text(heading) }
            if let field = BtrxImuCal.fieldLine(c.magUt, c.fieldOff) { Text(field) }
            if c.fieldOff == true { Text(Text_.imuFieldOff).foregroundStyle(Color.red) }
            if c.magUt == nil && c.headingDeg == nil && c.fieldOff == nil { Text(Text_.imuCompassWaiting) }
        } else if c.state != .STARTING && c.state != .ENDING {
            if let saved = c.compassSaved { Text(Text_.compassSavedLine(saved: saved, hdgQ: c.hdgQ)) }
            if c.repeatPartA == true { Text(Text_.imuRepeatPartA) }
        }
        HStack(spacing: 8) {
            disabledButton(Text_.imuCompassStart, id: "compass_start", gates: gates, prominent: true) { center.startImuCalCompass() }
            disabledButton(Text_.imuCompassEnd, id: "compass_end", gates: gates) { requestStopCompass(c) }
            if c.canClose { Button(Text_.imuCompassClose) { center.closeImuCalCompass() } }
        }
        .confirmationDialog(Text_.compassStopTitle, isPresented: $confirmStopCompass, titleVisibility: .visible) {
            Button(Text_.compassKeepTurning, role: .cancel) { center.logUiTap("compass_end_confirm_keep") }
            Button(Text_.compassStopAnyway, role: .destructive) {
                center.logUiTap("compass_end_confirm_stop")
                center.endImuCalCompass(logTap: false)
            }
        } message: {
            Text(Text_.compassStopBody)
        }
        if gates["compass_start"]?.enabled != true, let reason = gates["compass_start"]?.reason, !reason.isEmpty {
            Text(reason).font(.footnote).foregroundStyle(.secondary)
        }
        if gates["compass_end"]?.enabled != true, let reason = gates["compass_end"]?.reason, reason != gates["compass_start"]?.reason {
            Text(reason).font(.footnote).foregroundStyle(.secondary)
        }
        if c.canEnd { Text(Text_.imuCompassEndNote).font(.footnote).foregroundStyle(.secondary) }
    }

    private func requestStopCompass(_ c: BtrxImuCal.CompassView) {
        let mag = c.calStatus.map { BtrxProtocol.calMag($0) } ?? 0
        if mag >= 3 {
            center.endImuCalCompass()
        } else {
            center.logUiTap("compass_end")
            confirmStopCompass = true
        }
    }

    @ViewBuilder
    private func pairing(_ p: BtrxDeskPodModel.Pairing) -> some View {
        let active = BtrxDeskPodModel.activeSteps.contains(p.step)
        if p.step == .idle {
            HStack { pairOrReplaceButton(retry: false) }
        } else {
            ForEach(Array(Text_.steps(p, waitingForNod: center.snapshot.dronePodWaitingForNod, staged: center.snapshot.dronePodStaged).enumerated()), id: \.offset) { i, step in
                HStack(alignment: .top, spacing: 8) {
                    Text(mark(step.status)).bold().foregroundStyle(color(step.status)).frame(width: 20, alignment: .leading)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("\(i + 1). \(step.title)").fontWeight(step.status == .active ? .semibold : .regular)
                        if !step.detail.isEmpty { Text(step.detail).font(.footnote) }
                    }
                }
            }
            ForEach(p.candidate?.warnings ?? [], id: \.self) { Text($0).font(.footnote).foregroundStyle(.red) }
            if !p.message.isEmpty {
                Text(p.message).fontWeight(.semibold)
                    .foregroundStyle(p.step == .failed ? Color.red : p.step == .paired ? Self.green : Color.primary)
            }
            HStack(spacing: 8) {
                if p.step == .podFound && !p.podStale { Button("Confirm pod") { center.confirmPod() }.buttonStyle(.borderedProminent) }
                if active { Button("Cancel pairing") { center.cancelPairing() }.buttonStyle(.bordered) }
                if !active {
                    pairOrReplaceButton(retry: p.step == .failed)
                    Button("Clear result") { center.clearPairingResult() }
                }
            }
            .padding(.top, 4)
        }
    }

    private func alertTitle(_ r: Replacing?) -> String {
        switch r {
        case .dronePod: return Text_.replacePodTitle
        case .repairDronePod, .repairHeardPod: return Text_.repairPodTitle
        default: return Text_.replaceDeskTitle
        }
    }

    /// "Pair drone pod" with none paired; "Re-pair Drone Pod" and "Replace Drone Pod" (both ask
    /// first) once one is paired. Same as Android.
    @ViewBuilder
    private func pairOrReplaceButton(retry: Bool) -> some View {
        if center.snapshot.pairedPod != nil {
            Button(Text_.repairPod) { replacing = .repairDronePod }.buttonStyle(.bordered)
            Button(Text_.replacePod) { replacing = .dronePod }.buttonStyle(.borderedProminent)
        } else {
            Button(retry ? "Try again" : Text_.pairPod) { center.startPairing() }.buttonStyle(.borderedProminent)
        }
    }

    private func mark(_ status: BtrxDeskPodText.StepStatus) -> String {
        switch status {
        case .done: return "✓"
        case .failed: return "✗"
        case .active: return "▶"
        case .pending: return "○"
        }
    }

    private func color(_ status: BtrxDeskPodText.StepStatus) -> Color {
        switch status {
        case .done: return Self.green
        case .failed: return .red
        case .active: return .accentColor
        case .pending: return .secondary
        }
    }
}

// MARK: steering overlay (btrx design doc section 41)

private struct BtrxDeskPodKey: EnvironmentKey {
    static let defaultValue: BtrxDeskPodCenter? = nil
}

extension EnvironmentValues {
    /// The Desk Pod link, for the stream tiles' steering overlay (set by ContentView).
    var btrxDeskPod: BtrxDeskPodCenter? {
        get { self[BtrxDeskPodKey.self] }
        set { self[BtrxDeskPodKey.self] = newValue }
    }
}

/// The pilot's steering overlay on a live stream tile: one circle and vector in the
/// source's color (the hint word only as a small label), no numbers. Tapping the circle (or "Mute") mutes
/// that source on the pod. Shows only while the Desk Pod link is up, a Drone Pod is
/// paired and STEER keeps arriving, and only on the drone carrying the pod
/// (BtrxSteeringTarget): the single live tile, or with several live the one marked
/// "Drone Pod is on this drone". Same as Android's BtrxSteeringOverlay.
struct AppleSteeringOverlay: View {
    let tile: String
    @Environment(\.btrxDeskPod) private var center

    var body: some View {
        if let center { AppleSteeringOverlayContent(center: center, tile: tile) }
    }
}

private struct AppleSteeringOverlayContent: View {
    @ObservedObject var center: BtrxDeskPodCenter
    let tile: String

    var body: some View {
        let live = AppleStreamRegistry.shared.liveSteeringStreamIDs
        let chosen = center.steeringStreamID
        // The card only while the stream is the primary window (Ken, Nov 23: no hide).
        let mode = BtrxSteeringTarget.tileOverlay(tile: tile, live: live, chosen: chosen,
                                                  hasView: center.snapshot.steerOverlay != nil,
                                                  onStream: BtrxTelemetryRoute.streamShows(center.telemetryWindow, deskPodReady: center.mapStatus?.active == true))
        if mode == .pick {
            // Several live streams and none marked yet: offer the pick on each live tile.
            Button { center.chooseSteeringStream(tile) } label: {
                Text(BtrxDeskPodText.steerPick)
                    .font(.system(size: 13))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(.black.opacity(0.55), in: RoundedRectangle(cornerRadius: 10))
            }
            .buttonStyle(.plain)
        } else if mode == .card, let v = center.snapshot.steerOverlay {
            VStack(spacing: 2) {
                // The arrow carries the meaning; the word is a small secondary label only.
                SteeringMark(view: v, size: 132)
                    .contentShape(Circle())
                    .onTapGesture { if v.canMute { center.muteSteeringSource() } }
                    .accessibilityElement()
                    .accessibilityLabel("\(v.hint.word). \(BtrxDeskPodText.mute)")
                    .accessibilityAddTraits(.isButton)
                Text(v.hint.word)
                    .font(.system(size: 10))
                    .foregroundStyle(.white.opacity(0.75))
                // Clue from STEER company_id and dev_class, e.g. "Apple · wearable".
                Text(v.clue)
                    .font(.system(size: 12))
                    .foregroundStyle(.white)
                    .lineLimit(1)
                if v.canMute {
                    Button { center.muteSteeringSource() } label: {
                        Text(BtrxDeskPodText.mute)
                            .font(.caption)
                            .foregroundStyle(.white)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 3)
                            .background(.white.opacity(0.18), in: RoundedRectangle(cornerRadius: 8))
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 6)
            .background(.black.opacity(0.45), in: RoundedRectangle(cornerRadius: 10))
        }
    }
}

/// Circle (shape by device kind) and the pilot's arrow (BtrxSteering.arrowGeometry) in the
/// source's palette color: the arrow points the way to turn (up = straight on, U-turn = turn
/// around) and is longer the weaker (farther) the source; a chevron behind the head means
/// closing. Icons instead of words: LEVEL a gray arrow and a wings-level badge, LOST a slashed
/// circle and no arrow, muted a crossed-out speaker. Also the Desk Pod screen's swatch. Same
/// drawing as Android's SteeringMark.
struct SteeringMark: View {
    let view: BtrxSteering.View
    let size: CGFloat

    static func color(_ rgb: Int) -> Color {
        Color(red: Double((rgb >> 16) & 0xFF) / 255, green: Double((rgb >> 8) & 0xFF) / 255, blue: Double(rgb & 0xFF) / 255)
    }

    var body: some View {
        let color = Self.color(view.colorIndex.map { BtrxSteering.palette[$0] } ?? BtrxSteering.gray)
        let vectorColor = view.gray ? Self.color(BtrxSteering.gray) : color
        let outline = Self.color(BtrxSteering.outline)
        Canvas { ctx, sz in
            let h = min(sz.width, sz.height) / 2
            let c = CGPoint(x: sz.width / 2, y: sz.height / 2)
            func pt(_ p: BtrxSteering.Pt) -> CGPoint { CGPoint(x: c.x + CGFloat(p.x) * h, y: c.y + CGFloat(p.y) * h) }
            func poly(_ points: [BtrxSteering.Pt]) -> Path {
                var path = Path()
                for (i, p) in points.enumerated() { if i == 0 { path.move(to: pt(p)) } else { path.addLine(to: pt(p)) } }
                return path
            }
            func ring(_ center: CGPoint, _ radius: CGFloat) -> Path {
                Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: 2 * radius, height: 2 * radius))
            }
            let unit = h / 66 // stroke widths scale with the mark (66 = half of the 132 pt overlay)
            let r = CGFloat(BtrxSteering.markCircleR) * h
            let circle = ring(c, r)
            switch view.devClass {
            case BtrxProtocol.DEV_PHONE:
                ctx.fill(circle, with: .color(color))
                ctx.stroke(circle, with: .color(outline), lineWidth: 1.5 * unit)
            case BtrxProtocol.DEV_WEARABLE, BtrxProtocol.DEV_AUDIO:
                ctx.stroke(circle, with: .color(outline), lineWidth: 5 * unit)
                ctx.stroke(circle, with: .color(color), lineWidth: 3 * unit)
                ctx.stroke(ring(c, r / 2), with: .color(color), lineWidth: 3 * unit)
            case BtrxProtocol.DEV_TRACKER:
                ctx.stroke(circle, with: .color(outline), lineWidth: 5 * unit)
                ctx.stroke(circle, with: .color(color), style: StrokeStyle(lineWidth: 3 * unit, dash: [8 * unit, 6 * unit]))
            default:
                ctx.stroke(circle, with: .color(outline), lineWidth: 5 * unit)
                ctx.stroke(circle, with: .color(color), lineWidth: 3 * unit)
            }
            if let dir = view.vector {
                let arrow = BtrxSteering.arrowGeometry(dir, length: view.length, closer: view.closer)
                let shaft = poly(arrow.shaft)
                ctx.stroke(shaft, with: .color(outline), style: StrokeStyle(lineWidth: 12 * unit, lineCap: .round, lineJoin: .round))
                ctx.stroke(shaft, with: .color(vectorColor), style: StrokeStyle(lineWidth: 8 * unit, lineCap: .round, lineJoin: .round))
                var head = poly(arrow.head)
                head.closeSubpath()
                ctx.fill(head, with: .color(vectorColor))
                ctx.stroke(head, with: .color(outline), style: StrokeStyle(lineWidth: 2 * unit, lineJoin: .round))
                if !arrow.chevron.isEmpty {
                    let chev = poly(arrow.chevron)
                    ctx.stroke(chev, with: .color(outline), style: StrokeStyle(lineWidth: 8 * unit, lineCap: .round, lineJoin: .round))
                    ctx.stroke(chev, with: .color(vectorColor), style: StrokeStyle(lineWidth: 5 * unit, lineCap: .round, lineJoin: .round))
                }
            } else {
                // LOST: slash through the circle and a dashed ring; no arrow.
                let d = r * 1.5
                ctx.stroke(ring(c, d), with: .color(outline), lineWidth: 5 * unit)
                ctx.stroke(ring(c, d), with: .color(.white), style: StrokeStyle(lineWidth: 3 * unit, dash: [6 * unit, 5 * unit]))
                var slash = Path()
                slash.move(to: CGPoint(x: c.x - d * 0.72, y: c.y - d * 0.72))
                slash.addLine(to: CGPoint(x: c.x + d * 0.72, y: c.y + d * 0.72))
                ctx.stroke(slash, with: .color(outline), style: StrokeStyle(lineWidth: 7 * unit, lineCap: .round))
                ctx.stroke(slash, with: .color(.white), style: StrokeStyle(lineWidth: 4 * unit, lineCap: .round))
            }
            if view.hint == .level {
                // LEVEL badge: an attitude-indicator ring with a level wings line through it.
                let b = CGPoint(x: c.x - h * 0.72, y: c.y + h * 0.78), s = h * 0.2
                ctx.stroke(ring(b, s), with: .color(outline), lineWidth: 5 * unit)
                ctx.stroke(ring(b, s), with: .color(.white), lineWidth: 3 * unit)
                var wings = Path()
                wings.move(to: CGPoint(x: b.x - s * 1.6, y: b.y)); wings.addLine(to: CGPoint(x: b.x + s * 1.6, y: b.y))
                ctx.stroke(wings, with: .color(outline), style: StrokeStyle(lineWidth: 6 * unit, lineCap: .round))
                ctx.stroke(wings, with: .color(.white), style: StrokeStyle(lineWidth: 3.5 * unit, lineCap: .round))
                ctx.fill(ring(b, 2.5 * unit), with: .color(.white))
            }
            if view.muted {
                // Muted badge: a speaker with a cross (a source is muted on the pod; STEER bit 5).
                let b = CGPoint(x: c.x + h * 0.72, y: c.y + h * 0.78), s = h * 0.17
                var speaker = Path()
                speaker.move(to: CGPoint(x: b.x - s * 1.1, y: b.y - s * 0.35))
                speaker.addLine(to: CGPoint(x: b.x - s * 0.55, y: b.y - s * 0.35))
                speaker.addLine(to: CGPoint(x: b.x, y: b.y - s * 0.9))
                speaker.addLine(to: CGPoint(x: b.x, y: b.y + s * 0.9))
                speaker.addLine(to: CGPoint(x: b.x - s * 0.55, y: b.y + s * 0.35))
                speaker.addLine(to: CGPoint(x: b.x - s * 1.1, y: b.y + s * 0.35))
                speaker.closeSubpath()
                ctx.fill(speaker, with: .color(.white))
                ctx.stroke(speaker, with: .color(outline), lineWidth: 1.5 * unit)
                var cross = Path()
                cross.move(to: CGPoint(x: b.x + s * 0.35, y: b.y - s * 0.45)); cross.addLine(to: CGPoint(x: b.x + s * 1.15, y: b.y + s * 0.45))
                cross.move(to: CGPoint(x: b.x + s * 0.35, y: b.y + s * 0.45)); cross.addLine(to: CGPoint(x: b.x + s * 1.15, y: b.y - s * 0.45))
                ctx.stroke(cross, with: .color(outline), style: StrokeStyle(lineWidth: 5.5 * unit, lineCap: .round))
                ctx.stroke(cross, with: .color(.white), style: StrokeStyle(lineWidth: 3 * unit, lineCap: .round))
            }
        }
        .frame(width: size, height: size)
        .opacity(view.faded ? 0.4 : 1)
    }
}

// MARK: - BTRX bearing map layer (docs/btrx/BEARING-LAYER-spec.md sections 2.4, 3.4, 5.2, 7)

/// Developer Tools > BTRX "Bearing map layer": fade time and shape, rotation confirmation,
/// with the live "half strength at m:ss" readout, lag trace, and every source's row. Same
/// controls, labels and order as Android's BtrxBearingSection.
struct BtrxBearingSection: View {
    @ObservedObject var center: BtrxDeskPodCenter
    @State private var minutes: Double?
    @State private var shape: Double?
    @State private var linkConfirm: Double?
    @State private var maxPm: Double?
    @State private var minRpt: Double?

    var body: some View {
        let settings = center.bearingSettings
        let d = center.bearingDisplay
        let pm = maxPm ?? Double(BtrxBearingView.sliderFromMaxPm(d.maxPlusMinusM))
        let rpt = minRpt ?? Double(d.minReports)
        let noLimit = Double(BtrxBearingView.sliderFromMaxPm(0))
        let m = minutes ?? Double(settings.fadeMinutes)
        let p = shape ?? Double(settings.fadeShapeP)
        let confirm = linkConfirm ?? Double(settings.linkConfirmS)
        let draft = BtrxBearingSettings(fadeTotalS: Float(m.rounded()) * 60, fadeShapeP: Float(p),
                                        linkConfirmS: Float(confirm))
        VStack(alignment: .leading, spacing: 6) {
            // Ken, Nov 23: no on/off; the layer runs while BTRX is enabled and the map shows it while primary.
            Text(BtrxBearingText.layerTitle).fontWeight(.semibold)
            Text(BtrxBearingText.layerHint).font(.footnote).foregroundStyle(.secondary)
            Toggle(BtrxScan.title, isOn: Binding(get: { pod.activeScanRequested }, set: { center.setActiveScan($0) }))
            Toggle("Searcher filtering", isOn: Binding(get: { center.searcherFiltering }, set: { center.setSearcherFiltering($0) }))
            if center.searcher.enabled {
                HStack {
                    Button("Show searchers (\(center.searcher.tier3Count))") { center.setShowSearchers(!center.searcher.showSearchers) }
                    Button("Sweep launch / ICP") { center.sweepLaunchIcp() }
                }
                .font(.footnote)
            }
            BtrxOneLineScroll(text: BtrxScan.explanation, foreground: Color.secondary)
            if let warning = pod.scanWarning {
                BtrxIgnoreWarningRow(text: warning) { center.dismissScanWarning() }
            }
            if !center.bearingOn, let error = center.bearingError {
                Text(error).font(.footnote).foregroundStyle(.red)
                Button(BtrxBearingText.layerRetry) { center.retryBearingLayer() }.buttonStyle(.bordered)
            }

            Text("\(BtrxBearingText.fadeTime): \(BtrxBearingText.minutes(Int(m.rounded())))")
            Slider(value: Binding(get: { m }, set: { minutes = $0 }), in: 1...30, step: 1) { editing in
                if !editing { center.setBearingSettings(draft); minutes = nil }
            }
            Text("\(BtrxBearingText.fadeShape): \(BtrxBearingSettings.shapeLabel(Float(p))) (\(BtrxBearingText.halfStrength(draft.halfStrengthS)))")
            HStack {
                Text("Linear").font(.footnote)
                Slider(value: Binding(get: { p }, set: { shape = $0 }), in: 1...4) { editing in
                    if !editing { center.setBearingSettings(draft); shape = nil }
                }
                Text("Accelerating").font(.footnote)
            }
            Text("\(BtrxBearingText.rotationConfirm): \(BtrxBearingText.seconds(Int(confirm.rounded())))")
            Slider(value: Binding(get: { confirm }, set: { linkConfirm = $0 }), in: 10...120, step: 5) { editing in
                if !editing { center.setBearingSettings(draft); linkConfirm = nil }
            }
            BtrxOneLineScroll(text: BtrxBearingText.rotationConfirmHint, foreground: Color.secondary)
            Toggle(BtrxBearingText.lagTrace, isOn: Binding(get: { center.bearingLagTrace }, set: { center.setBearingLagTrace($0) }))
                .font(.footnote)
            // Nov 20: hide wide estimates and thin labels. Same as Android.
            Text("\(BtrxBearingView.settingMaxPm): \(BtrxBearingView.maxPlusMinusText(BtrxBearingView.maxPmFromSlider(Float(pm))))")
            Slider(value: Binding(get: { pm }, set: { maxPm = $0 }), in: Double(BtrxBearingDisplay.minPlusMinusM)...noLimit, step: 10) { editing in
                if !editing {
                    var n = d; n.maxPlusMinusM = BtrxBearingView.maxPmFromSlider(Float(pm))
                    center.setBearingDisplay(n); maxPm = nil
                }
            }
            Text("\(BtrxBearingView.settingMinReports): \(BtrxBearingView.minReportsText(Int(rpt.rounded())))")
            Slider(value: Binding(get: { rpt }, set: { minRpt = $0 }), in: 1...Double(BtrxBearingDisplay.maxMinReports), step: 1) { editing in
                if !editing {
                    var n = d; n.minReports = Int(rpt.rounded())
                    center.setBearingDisplay(n); minRpt = nil
                }
            }
            if center.bearingOn, let line = center.bearingStatus?.line { Text(line).font(.footnote).foregroundStyle(.red) }
            // Counters also before the first snapshot (no drone pose yet), from the status copy.
            if center.bearingOn, center.bearingSnapshot == nil, let st = center.bearingStatus?.stats {
                Text(BtrxBearingText.countsLine(st)).font(.footnote)
                Text(BtrxBearingText.clockLine(st)).font(.footnote)
            }
            if center.bearingOn, let snap = center.bearingSnapshot {
                Text(BtrxBearingText.countsLine(snap.stats)).font(.footnote)
                Text(BtrxBearingText.clockLine(snap.stats)).font(.footnote)
                Text(BtrxBearingText.sources).fontWeight(.semibold)
                let listed = snap.sources.filter { !$0.superseded }
                if listed.isEmpty { Text(BtrxBearingText.noSources).font(.footnote) }
                ForEach(listed) { src in
                    BtrxBearingSourceRow(source: src, nowUs: snap.tUs, focusKey: snap.focusKey,
                                         deviceInfoLine: btrxDeviceInfoLine(center, src, snap)) { shown in center.bearing.setMuted([src.key], muted: !shown) }
                }
            }
        }
    }

    private var pod: BtrxDeskPodModel.Snapshot { center.snapshot }
}

/// "Link health" lines (spec 3.4): reports lost while no app, and the lag stats.
struct BtrxBearingStatusLines: View {
    @ObservedObject var center: BtrxDeskPodCenter

    var body: some View {
        if center.bearingOn, let st = center.bearingSnapshot?.stats ?? center.bearingStatus?.stats {
            Text(BtrxBearingText.lostLine(st))
            Text(BtrxBearingText.lagLine(st)).font(.footnote)
        }
    }
}

/// One row: swatch, checkbox (checked = shown), display name, class, last heard, reports in the fade window.
struct BtrxBearingSourceRow: View {
    let source: BtrxBearingSource
    let nowUs: Int64
    var focusKey: UInt64 = 0
    var deviceInfoLine: String? = nil
    let onShownChange: (Bool) -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
        HStack(spacing: 6) {
            RoundedRectangle(cornerRadius: 3)
                .fill(Color(rgb: source.rgb))
                .overlay(RoundedRectangle(cornerRadius: 3).stroke(Color.black.opacity(0.4), lineWidth: 1))
                .frame(width: 16, height: 16)
            Button { onShownChange(source.muted) } label: {
                Image(systemName: source.muted ? "square" : "checkmark.square.fill").imageScale(.large)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(source.muted ? "Show \(source.displayName)" : "Hide \(source.displayName)")
            Text(source.uiName).fontWeight(.semibold).lineLimit(1).fixedSize(horizontal: true, vertical: false)
            // Nov 23: a source first heard in the last 10 s is tagged "new". Same as Android.
            if BtrxStaleness.isNew(source, nowUs: nowUs) {
                Text(BtrxStaleness.newTag).font(.caption2.weight(.semibold)).foregroundStyle(.white)
                    .padding(.horizontal, 4).background(Color.accentColor, in: RoundedRectangle(cornerRadius: 4))
            }
            // Two lines (Nov 20 A5 test: in a narrow panel "136 rpt" wrapped one letter per line). Same as Android.
            VStack(alignment: .leading, spacing: 0) {
                Text(source.className).lineLimit(1).fixedSize(horizontal: true, vertical: false)
                Text(BtrxBearingView.panelHeard(source, nowUs: nowUs, focusKey: focusKey) + " · " + BtrxBearingText.reports(source.reportsInWindow)
                     + (source.lastRssiDbm.map { " · \($0) dBm" } ?? ""))
                    .font(.footnote).lineLimit(1).fixedSize(horizontal: true, vertical: false)
                if let deviceInfoLine { BtrxOneLineScroll(text: deviceInfoLine) }
                if source.ownSuspect {
                    Text(BtrxBearingText.ownSuspectTag).font(.footnote).foregroundStyle(.red)
                        .lineLimit(1).fixedSize(horizontal: true, vertical: false)
                }
            }
        }
        .fixedSize(horizontal: true, vertical: false)
        }
    }
}

/// A popup's content as is when it fits the height offered, else in a ScrollView of that height
/// (BtrxPopupLayout caps the height above the video PiP; Nov 20). Same as Android's verticalScroll.
struct BtrxScrollsWhenCapped<Content: View>: View {
    @ViewBuilder var content: () -> Content
    var body: some View {
        ViewThatFits(in: .vertical) {
            content()
            ScrollView(.vertical) { content() }
        }
    }
}

/// Popup header: the title, then × at the top right (Ken, Nov 23 watch test). × dismisses the
/// popup only: focus, mutes and ignores stay as they are. Same as Android's BtrxPopupHeader.
struct BtrxPopupHeader<Title: View>: View {
    let onDismiss: () -> Void
    @ViewBuilder var title: () -> Title
    var body: some View {
        HStack(alignment: .center, spacing: 8) {
            title()
            Spacer(minLength: 8)
            Button(action: onDismiss) {
                Image(systemName: "xmark").font(.body.weight(.semibold)).frame(width: 32, height: 32).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(BtrxBearingText.dismiss)
        }
    }
}

/// Places one map popup (the tap panel at `tapAt`, or the inspect card `bottomStart` in from the
/// bottom-left) with BtrxPopupPlacement: inside the map, clear of `obstacle` (the video PiP, in
/// this layout's coordinates), flipped left or up, height capped so the popup scrolls (Ken,
/// Nov 20). Same as Android's BtrxPopupHost.
struct BtrxPopupLayout: Layout {
    var tapAt: CGPoint? = nil
    var bottomStart: CGSize? = nil
    var obstacle: CGRect?
    /// Height of the map attribution strip at the bottom: popups stay above it (Ken, Nov 23).
    var reservedBottom: CGFloat = 0
    var margin: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        proposal.replacingUnspecifiedDimensions()
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard let child = subviews.first else { return }
        let maxW = max(1, bounds.width - 2 * margin)
        let natural = child.sizeThatFits(ProposedViewSize(width: maxW, height: nil))
        let cap = plan(bounds.size, natural).maxHeight
        let sized = child.sizeThatFits(ProposedViewSize(width: maxW, height: cap))
        let final = plan(bounds.size, CGSize(width: sized.width, height: min(sized.height, cap)))
        child.place(at: CGPoint(x: bounds.minX + final.x, y: bounds.minY + final.y), anchor: .topLeading,
                    proposal: ProposedViewSize(width: min(sized.width, maxW), height: min(sized.height, cap)))
    }

    private func plan(_ size: CGSize, _ popup: CGSize) -> BtrxPopupPlacement.Plan {
        let obs = obstacle.map { BtrxPopupPlacement.Box(left: $0.minX, top: $0.minY, right: $0.maxX, bottom: $0.maxY) }
        let height = BtrxPopupPlacement.usableHeight(size.height, reservedBottom: reservedBottom)
        if let bottomStart {
            return BtrxPopupPlacement.atBottomStart(width: size.width, height: height, popupW: popup.width, popupH: popup.height,
                                                    left: bottomStart.width,
                                                    bottom: BtrxPopupPlacement.bottomAboveReserved(bottomStart.height, reservedBottom: reservedBottom),
                                                    obstacle: obs, margin: margin)
        }
        return BtrxPopupPlacement.atPoint(width: size.width, height: height, popupW: popup.width, popupH: popup.height,
                                          x: Double(tapAt?.x ?? 0), y: Double(tapAt?.y ?? 0), obstacle: obs, margin: margin)
    }
}

/// The map tap panel (spec 5.2): "BTRX sources here", one row per source in tap order,
/// "Mute all" / "Unmute all" for the rows listed, "Done". Rows only show or hide shading;
/// the row content follows the live snapshot. Same as Android's BtrxBearingPanel.
struct BtrxBearingPanel: View {
    @ObservedObject var center: BtrxDeskPodCenter
    let rows: [UInt64]
    let onDismiss: () -> Void
    var onFocus: (BtrxBearingSource) -> Void = { _ in }
    /// Build 495: "Submit clue" per row, shown only when that source's estimate is drawn. Nil hides it.
    var canSubmitClue: ((BtrxBearingSource) -> Bool)? = nil
    var onSubmitClue: (BtrxBearingSource) -> Void = { _ in }
    // Nov 23 (Ken): strongest and freshest first, stale ones sink and leave; re-sorted at most
    // every 12 s and never under a finger, so a row does not move as it is tapped. Same as Android.
    /// Build 491: one list, ordered by RSSI then age when the panel opens and on Refresh.
    @State private var order = BtrxSourcesHereOrder()
    /// Build 490: a row the snapshot drops for a pass keeps its place (last-known copy).
    @State private var pinnedRows = BtrxPinnedRows()
    @State private var refreshEpoch = 0

    var body: some View {
        if let snap = center.bearingSnapshot {
            let byKey = Dictionary(snap.sources.filter { !$0.superseded }.map { ($0.key, $0) }, uniquingKeysWith: { a, _ in a })
            let _ = refreshEpoch
            // Build 491: one list, the tapped rows plus the Recent sources. Build 490: a row the snapshot
            // drops for a pass keeps its place (last-known copy).
            let keys = BtrxSourcesHereOrder.union(rows, BtrxRecentSources.list(snap.sources, nowUs: snap.tUs).map(\.key))
            let here = pinnedRows.resolve(keys, live: byKey).filter { !$0.superseded }
            let listed = order.arrange(here)
            VStack(alignment: .leading, spacing: 4) {
            // Title and × stay put while the rows scroll (Ken, Nov 23: Done was below the fold).
            BtrxPopupHeader(onDismiss: onDismiss) {
                HStack {
                    Text(BtrxBearingText.panelTitle).font(.headline)
                    Spacer(minLength: 4)
                    Button(BtrxRc39Display.refresh) { order.requestRefresh(); refreshEpoch += 1 }
                        .font(.caption2)
                        .buttonStyle(.plain)
                }
            }
            BtrxScrollsWhenCapped { VStack(alignment: .leading, spacing: 4) {
                if listed.isEmpty { Text(BtrxBearingText.panelAllStale).font(.footnote) }
                ForEach(listed) { src in
                    HStack {
                        VStack(alignment: .leading, spacing: 1) {
                            HStack(spacing: 6) {
                                Text(src.uiName).fontWeight(.semibold).lineLimit(1)
                                // Build 492: signal strength always shown, right after the name.
                                Text(BtrxSourcesHereOrder.rssiText(src)).font(.caption.weight(.semibold)).lineLimit(1)
                            }
                            Text(BtrxRecentSources.heard(nowUs: snap.tUs, lastUs: src.lastHeardUs).text + " · " + BtrxBearingText.reports(src.reportsInWindow))
                                .font(.caption).lineLimit(1)
                        }
                        Spacer(minLength: 4)
                        // Build 492: Focus/Unfocus toggle.
                        let rowFocused = BtrxBearingView.keyFocused(src, focusKey: snap.focusKey)
                        Button(rowFocused ? BtrxRc39Display.unfocus : BtrxBearingText.focus) {
                            if rowFocused { center.bearing.clearFocus() } else { onFocus(src) }
                        }.font(.footnote)
                        if let canSubmitClue, canSubmitClue(src) {
                            Button(BtrxRc39Display.submitClue) { onSubmitClue(src) }.font(.footnote)
                        }
                        // Shading hidden reversibly, the same as Mute all / Unmute all.
                        let sessionMuted = center.bearing.sessionMutedKeys.contains(src.key)
                        Button(src.muted || sessionMuted ? BtrxBearingText.unmute : BtrxBearingText.muteRow) {
                            if sessionMuted { center.bearing.releaseSessionMute(src.key) }
                            center.bearing.setMuted([src.key], muted: !(src.muted || sessionMuted))
                        }
                            .font(.footnote)
                    }
                    .opacity(0.4 + 0.6 * Double(BtrxStaleness.presence(src, nowUs: snap.tUs)))
                }
                HStack(spacing: 8) {
                    Button(BtrxBearingText.muteAll) { center.bearing.setMuted(listed.map(\.key), muted: true) }.buttonStyle(.bordered)
                    Button(BtrxBearingText.unmuteAll) { center.bearing.setMuted(listed.map(\.key), muted: false) }.buttonStyle(.bordered)
                    Button(BtrxBearingText.done, action: onDismiss)
                }
            } }
            }
            .padding(12)
            .frame(maxWidth: 420, alignment: .leading)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
            .shadow(radius: 6)
        }
    }
}

/// "Save as own aircraft": ignored on this device at once, and on the pod by src_id too when
/// the firmware keeps a saved list. Nov 17: the pod save alone left the layer's source not
/// ignored, so the suggestion card stayed up. Same as Android's btrxSaveOwnAircraft.
@MainActor
func btrxSaveOwnAircraft(_ center: BtrxDeskPodCenter, _ src: BtrxBearingSource) {
    // Build 492: no ignore in the UI. Own aircraft is a reversible Mute, and nothing is sent to the pod.
    center.bearing.setMuted([src.key], muted: true)
}

/// Own-aircraft suggestion (Nov 16 watch test): a source stronger than about -40 dBm for a
/// minute while the drone moved. A suggestion only: nothing is muted until Ken answers. A
/// one-line banner ("QBXFvg (unknown) on the drone?  Own aircraft  Not mine  ×"); × collapses
/// it to a chip, tap the chip to expand. Closes at once on either answer and never comes back
/// for that source. Same as Android.
struct BtrxOwnAircraftSuggestion: View {
    @ObservedObject var center: BtrxDeskPodCenter
    @ObservedObject private var ui = BtrxRc33Model.shared
    var body: some View {
        if BtrxTelemetryRoute.mapShows(bearingOn: center.bearingOn, window: center.telemetryWindow, deskPodReady: center.mapStatus?.active == true) {
            if ui.listen == .scan, let sources = center.bearingSnapshot?.sources,
               let src = BtrxOwnSuggestion.pick(sources, answers: center.bearing.ownAnswers, dismissed: center.bearing.ownDismissed) {
                HStack(spacing: 10) {
                    Text(BtrxBearingText.ownSuggestion(src)).font(.caption).lineLimit(1).truncationMode(.middle)
                        .frame(maxWidth: 220, alignment: .leading)
                    Button(BtrxBearingText.ownSuggestSave) { center.answerOwnSuggestion(src, own: true) }
                        .font(.caption.weight(.semibold)).foregroundStyle(Color(red: 0.54, green: 0.71, blue: 0.97))
                    Button(BtrxBearingText.ownSuggestKeep) { center.answerOwnSuggestion(src, own: false) }
                        .font(.caption).foregroundStyle(.white)
                    Button { center.bearing.dismissOwnSuggestion(src) } label: { Image(systemName: "xmark").font(.caption) }
                        .foregroundStyle(.white).accessibilityLabel(BtrxBearingText.dismiss)
                }
                .buttonStyle(.plain)
                .padding(.leading, 12).padding(.trailing, 10).padding(.vertical, 8)
                .foregroundStyle(.white)
                .background(Color.black.opacity(0.85), in: Capsule())
                .accessibilityElement(children: .contain)
                .accessibilityHint(BtrxBearingText.ownSuggestWhy)
            }
        }
    }
}

/// Recent row: label, age, report count, and a large Focus target (RC-30).
/// Build 489: "Recent" with a Refresh button at the top right, like the Nearby signals list.
struct BtrxRecentHeader: View {
    let order: BtrxRecentOrder
    /// Bumped on Refresh so the list redraws in the new order.
    @State private var epoch = 0
    var body: some View {
        let _ = epoch
        HStack {
            Text(BtrxRecentSources.title).font(.caption.weight(.semibold))
            Spacer(minLength: 4)
            Button(BtrxRc39Display.refresh) { order.refresh(); epoch += 1 }
                .font(.caption2)
                .buttonStyle(.plain)
        }
    }
}

struct BtrxRecentRow: View {
    let source: BtrxBearingSource
    let nowUs: Int64
    /// Build 492: Focus/Unfocus and Mute/Unmute toggles.
    var focused: Bool = false
    var sessionMuted: Bool = false
    var onUnfocus: () -> Void = {}
    var onMute: () -> Void = {}
    let onFocus: () -> Void
    var body: some View {
        let heard = BtrxRecentSources.heard(nowUs: nowUs, lastUs: source.lastHeardUs)
        HStack(spacing: 8) {
            VStack(alignment: .leading, spacing: 1) {
                Text(source.uiName).font(.footnote.weight(.semibold)).lineLimit(1)
                Text(heard.text).font(.caption).foregroundStyle(heard.dimmed ? .secondary : .primary).lineLimit(1)
                Text(BtrxBearingText.reports(source.reportsIn)).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
            }
            Spacer(minLength: 8)
            Button(focused ? BtrxRc39Display.unfocus : BtrxBearingText.focus) { if focused { onUnfocus() } else { onFocus() } }
                .buttonStyle(.bordered)
                .frame(minWidth: 44, minHeight: 44)
            Button(source.muted || sessionMuted ? BtrxBearingText.unmute : BtrxBearingText.muteRow, action: onMute)
                .buttonStyle(.bordered)
                .frame(minWidth: 44, minHeight: 44)
        }
    }
}

/// Sticky chip for the newest source, so a pilot can let go of the sticks and tap Focus.
struct BtrxNewSourceChip: View {
    @ObservedObject var center: BtrxDeskPodCenter
    @ObservedObject private var ui = BtrxRc33Model.shared
    var onFocus: (BtrxBearingSource) -> Void = { _ in }
    var body: some View {
        if ui.listen == .scan, let snap = center.bearingSnapshot,
           BtrxTelemetryRoute.mapShows(bearingOn: center.bearingOn, window: center.telemetryWindow, deskPodReady: center.mapStatus?.active == true),
           let chip = center.bearing.newSourceChip(in: snap.sources, nowUs: snap.tUs, focusKey: snap.focusKey),
           let src = snap.sources.first(where: { $0.key == chip.key }) {
            HStack(spacing: 8) {
                Button(chip.text) { onFocus(src) }
                    .font(.footnote.weight(.semibold))
                    .frame(minHeight: 44)
                Button { center.bearing.dismissNewChip(chip.key) } label: {
                    Image(systemName: "xmark").font(.caption).frame(width: 44, height: 44)
                }
                .accessibilityLabel(BtrxBearingText.dismiss)
            }
            .buttonStyle(.plain)
            .padding(.horizontal, 10)
            .foregroundStyle(.white)
            .background(Color(white: 0.125).opacity(0.92), in: Capsule())
        }
    }
}

/// Inspect card of a pinned (triangulated) source. Same as Android's BtrxPinnedInspectCard.
struct BtrxPinnedInspectCard: View {
    @ObservedObject var center: BtrxDeskPodCenter
    let key: UInt64
    let onFocus: (BtrxBearingSource) -> Void
    let onDismiss: () -> Void
    var body: some View {
        if let snap = center.bearingSnapshot, let src = snap.sources.first(where: { $0.key == key }) {
            VStack(alignment: .leading, spacing: 3) {
            BtrxPopupHeader(onDismiss: onDismiss) {
                HStack(spacing: 6) {
                    RoundedRectangle(cornerRadius: 3).fill(Color(rgb: src.rgb)).frame(width: 16, height: 16)
                    Text(BtrxBearingText.pinnedTitle).font(.headline)
                }
            }
            BtrxScrollsWhenCapped { VStack(alignment: .leading, spacing: 3) {
                ForEach(BtrxBearingText.inspectLines(src, nowUs: snap.tUs), id: \.self) { Text($0).font(.footnote) }
                Text(BtrxRc34.deviceKind(src, info: center.bearing.deviceInfoFor(source: src, sources: snap.sources)))
                    .font(.footnote)
                if let line = btrxDeviceInfoLine(center, src, snap) { BtrxOneLineScroll(text: line) }
                let extra = BtrxRc35.deviceInfoRows(center.bearing.deviceInfoFor(source: src, sources: snap.sources))
                ForEach(extra, id: \.self) { Text($0).font(.footnote) }
                HStack(spacing: 8) {
                    // Build 492: Focus/Unfocus toggle.
                    let rowFocused = BtrxBearingView.keyFocused(src, focusKey: snap.focusKey)
                    Button(rowFocused ? BtrxRc39Display.unfocus : BtrxBearingText.focus) {
                        if rowFocused { center.bearing.clearFocus() } else { onFocus(src) }
                    }.buttonStyle(.bordered)
                    BtrxIgnoreAllExceptButton(center: center, source: src)
                    Button(BtrxBearingText.close, action: onDismiss)
                }
            } }
            }
            .padding(12)
            .frame(maxWidth: 420, alignment: .leading)
            .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
            .shadow(radius: 6)
        }
    }
}

/// Session UI for RC-33: the status sheet, the signals list, the fail strip and the new-source toast.
@MainActor
final class BtrxRc33Model: ObservableObject {
    static let shared = BtrxRc33Model()
    @Published var statusSheet = false
    @Published var signalsHidden = true
    @Published var strip = BtrxFailStrip.State()
    @Published var toast = BtrxNewToast.State()
    @Published var listen = BtrxListenMode.ignore
    @Published var gate: BtrxListenGate.State = {
        var gate = BtrxListenGate.State()
        gate.mode = .ignore
        return gate
    }()
    @Published var panel = BtrxNewSignalPanel.State()
    let order = BtrxSignalsOrder()
    var rssi: [UInt64: [(Int64, Int)]] = [:]
    private var trendLogged: [UInt64: String] = [:]

    func syncStrip(fails: [(id: String, text: String)], nowMs: Int64, dismiss: Bool) -> [String] {
        let step = BtrxFailStrip.step(state: strip, fails: fails, nowMs: nowMs, dismiss: dismiss)
        if step.state != strip { strip = step.state }
        return step.logs
    }

    func syncToast(nowMs: Int64, candidate: (key: UInt64, label: String)?) -> String? {
        let step = BtrxNewToast.step(state: toast, nowMs: nowMs, candidate: candidate)
        if step.state != toast { toast = step.state }
        return step.log
    }

    func silenceToast() { toast = BtrxNewToast.silence(toast) }

    /// Process start. Clears the signals panel, toast, and list order. Listen stays Ignore.
    func resetDisplayed() {
        statusSheet = false
        signalsHidden = true
        panel = BtrxNewSignalPanel.State()
        rssi.removeAll()
        trendLogged.removeAll()
        toast = BtrxNewToast.State()
        order.reset()
    }

    func trend(for key: UInt64, tUs: Int64, rssi value: Int?) -> BtrxTrend {
        guard let value else { return .unknown }
        var samples = rssi[key] ?? []
        BtrxRssiTrend.note(&samples, tUs: tUs, rssi: value)
        rssi[key] = samples
        let trend = BtrxRc35.trend(samples: samples.map { ($0.0 / 1_000, $0.1) })
        BtrxTrendCache.shared.set(key, trend)
        return trend
    }

    /// BBTREND when the direction changes. Not on every report.
    func trendLog(src: Int, key: UInt64, trend: BtrxTrend, rssi: Int?) -> String? {
        guard let dir = trend.logDir, let rssi, trendLogged[key] != dir else { return nil }
        trendLogged[key] = dir
        return BtrxRc35.trendLog(src: src, dir: dir, rssi: rssi)
    }

    func setListen(_ mode: BtrxListenMode) -> String? {
        let previous = listen
        let noted = BtrxListenGate.setMode(gate, to: mode)
        gate = noted.state
        listen = mode
        BtrxListenSession.shared.setUserMode(mode)
        if mode == .scan { panel = BtrxNewSignalPanel.clearForScan(panel) }
        // Real Ignore -> Scan only. Same-mode calls return no log and do not clear.
        BtrxScanIgnoreClear.take(from: previous, to: mode, changed: !noted.logs.isEmpty, store: .shared)
        return noted.logs.first
    }
}

/// Firmware rows under the readiness strip, and the same rows on the Desk Pod screen and the status sheet.
/// "Update" opens one confirmation for every row. The sheet is presented by whichever surface is in front.
struct BtrxFirmwareRows: View {
    enum Place { case map, desk, status }
    @ObservedObject var center: BtrxDeskPodCenter
    @ObservedObject var session: BtrxOtaSession
    var place: Place
    @ObservedObject private var ui = BtrxRc33Model.shared

    private var presentSheet: Bool {
        switch place {
        case .map: return center.deskPodCover == 0 && !ui.statusSheet
        case .status: return ui.statusSheet && center.deskPodCover == 0
        case .desk: return center.deskPodCover > 0
        }
    }

    var body: some View {
        let rows = center.firmwareRows
        Group {
            if !rows.isEmpty || session.recoveryVisible {
                VStack(alignment: .leading, spacing: place == .map ? 4 : 8) {
                    ForEach(rows) { row in
                        HStack(alignment: .firstTextBaseline, spacing: 8) {
                            Text(row.text)
                                .font(place == .map ? .caption : .body)
                                .fixedSize(horizontal: false, vertical: true)
                            if row.showsUpdate {
                                Spacer(minLength: 8)
                                Button(BtrxOtaText.updateButton) {
                                    session.open(rows: center.firmwareRows, bundled: center.bundledFirmwareBuild ?? 0)
                                }
                                .font(place == .map ? .caption.weight(.semibold) : .body)
                                .buttonStyle(.bordered)
                            }
                        }
                    }
                    if session.recoveryVisible {
                        HStack(alignment: .firstTextBaseline, spacing: 8) {
                            Text(BtrxOtaText.recovery)
                                .font(place == .map ? .caption : .body)
                                .fixedSize(horizontal: false, vertical: true)
                            Spacer(minLength: 8)
                            Button(BtrxOtaText.finishUpdate) {
                                session.openRecovery(bundled: center.bundledFirmwareBuild ?? 0)
                            }
                            .font(place == .map ? .caption.weight(.semibold) : .body)
                            .buttonStyle(.bordered)
                        }
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(place == .map ? EdgeInsets(top: 4, leading: 10, bottom: 4, trailing: 10) : EdgeInsets())
                .foregroundStyle(place == .map ? Color.white : Color.primary)
                .background(place == .map ? Color(white: 0.125).opacity(0.92) : Color.clear)
            }
        }
        .sheet(isPresented: Binding(get: { presentSheet && session.sheet.mode != .hidden }, set: { _ in })) {
            BtrxOtaSheetView(session: session)
        }
        .onChange(of: session.ignoreEpoch) { _, _ in
            if ui.listen != .ignore { _ = ui.setListen(.ignore) }
        }
    }
}

/// Confirmation, progress, and result for an over-the-air pod firmware update.
struct BtrxOtaSheetView: View {
    @ObservedObject var session: BtrxOtaSession

    var body: some View {
        let s = session.sheet
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    ForEach(Array(s.lines.enumerated()), id: \.offset) { _, line in
                        Text(line).fixedSize(horizontal: false, vertical: true)
                    }
                    if s.mode == .confirm {
                        Toggle(BtrxOtaText.ground, isOn: Binding(get: { s.groundOn }, set: { session.setGround($0) }))
                        if let reason = s.airborneReason {
                            Text(reason).foregroundStyle(.red).fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    if !s.step.isEmpty {
                        Text(s.step).fixedSize(horizontal: false, vertical: true)
                    }
                    if let progress = s.progress, progress != s.step {
                        Text(progress).fontWeight(.semibold)
                    }
                    if let overall = s.overall {
                        Text(overall).font(.footnote).foregroundStyle(.secondary)
                    }
                }
                .padding()
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .navigationTitle(s.title.isEmpty ? BtrxOtaText.title : s.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                if s.showsCancel {
                    ToolbarItem(placement: .cancellationAction) {
                        Button(BtrxOtaText.cancel) { session.cancel() }
                    }
                }
                if s.showsStart {
                    ToolbarItem(placement: .confirmationAction) {
                        Button(BtrxOtaText.start) { session.start() }
                            .disabled(!s.startEnabled)
                    }
                }
                if s.showsClose {
                    ToolbarItem(placement: .confirmationAction) {
                        Button(BtrxOtaText.close) { session.close() }
                    }
                }
            }
        }
        .interactiveDismissDisabled(s.mode == .progress)
    }
}

/// One line under the status chips. Advisories never get a banner. × or a cleared id suppresses
/// that id for five minutes; the chip still shows it.
struct BtrxFailStripView: View {
    @ObservedObject var center: BtrxDeskPodCenter
    @ObservedObject private var ui = BtrxRc33Model.shared

    var body: some View {
        let conn = BtrxRc39Display.fromSnapshot(center.snapshot, reportsIgnored: ui.listen == .ignore)
        let fails = center.snapshot.readiness.fails.filter {
            BtrxRc39Display.omitQuietBanner($0.text, deskConnected: conn.desk, droneConnected: conn.drone, reportsIgnored: conn.ignored) != nil
        }.map { (id: $0.id, text: $0.text) }
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        let shown = BtrxFailStrip.display(state: ui.strip, fails: fails, nowMs: now)
        Group {
            if center.readinessStripVisible, let text = shown.text {
                HStack(spacing: 8) {
                    Text(text).font(.caption).lineLimit(1).truncationMode(.tail)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .contentShape(Rectangle())
                        .onTapGesture {
                            center.bearing.logDebug(BtrxRc33.sheetTap("strip"))
                            ui.statusSheet = true
                        }
                    Button {
                        center.bearing.logDebug(BtrxRc33.stripDismiss)
                        log(ui.syncStrip(fails: fails, nowMs: now, dismiss: true))
                    } label: {
                        Image(systemName: "xmark").font(.caption.weight(.bold))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(BtrxBearingText.dismiss)
                }
                .padding(.horizontal, 10).padding(.vertical, 4)
                .foregroundStyle(.white)
                .background(Color(white: 0.125).opacity(0.92))
            }
        }
        .onChange(of: center.snapshot.readiness.failIds, initial: true) { _, _ in
            guard center.readinessStripVisible else { return }
            log(ui.syncStrip(fails: fails, nowMs: Int64(Date().timeIntervalSince1970 * 1000), dismiss: false))
        }
        .onChange(of: center.readinessStripVisible) { _, show in
            guard show else { return }
            log(ui.syncStrip(fails: fails, nowMs: Int64(Date().timeIntervalSince1970 * 1000), dismiss: false))
        }
    }

    private func log(_ lines: [String]) { lines.forEach { center.bearing.logDebug($0) } }
}

/// "BTRX status" sheet: fails, advisories, Scan/Ignore, the signals list, Desk Pod.
struct BtrxStatusSheet: View {
    @ObservedObject var center: BtrxDeskPodCenter
    var onOpenDesk: () -> Void
    @ObservedObject private var ui = BtrxRc33Model.shared
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let report = center.snapshot.readiness
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 10) {
                    BtrxFirmwareRows(center: center, session: center.ota, place: .status)
                    ForEach(report.fails, id: \.text) { item in
                        Text(item.text).font(.body).foregroundStyle(.red).fixedSize(horizontal: false, vertical: true)
                    }
                    ForEach(report.advisories, id: \.text) { item in
                        Text(item.text).font(.body).fixedSize(horizontal: false, vertical: true)
                    }
                    scanRow
                    HStack {
                        Text(BtrxRc33.signalsList).font(.body)
                        Spacer()
                        Button(ui.signalsHidden ? BtrxRc33.showSignals : BtrxRc33.hideSignals) {
                            center.bearing.logDebug(BtrxRc33.sheetTap("signals"))
                            if ui.signalsHidden {
                                ui.signalsHidden = false
                                center.bearing.logDebug(BtrxRc33.panelShown("sheet"))
                            } else {
                                ui.signalsHidden = true
                                center.bearing.logDebug(BtrxRc33.panelHidden)
                            }
                        }
                    }
                    Button(BtrxRc33.openDesk) {
                        center.bearing.logDebug(BtrxRc33.sheetTap("open_desk_pod"))
                        onOpenDesk()
                    }
                    .buttonStyle(.borderedProminent)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(16)
            }
            .navigationTitle(BtrxRc33.sheetTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button(BtrxBearingText.done) { dismiss() } } }
        }
    }

    /// Scan/Ignore stays on the status sheet. The map no longer has a SCAN/IGNORE chip.
    @ViewBuilder
    private var scanRow: some View {
        let row = BtrxScanGate.sheetRow(mode: ui.listen, gate: center.snapshot.scanGate)
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(row.title).font(.body)
                    Text(row.mode).font(.body).fontWeight(.semibold)
                }
                Spacer()
                Button(row.switchLabel) {
                    center.bearing.logDebug(BtrxRc33.sheetTap("listen"))
                    let next: BtrxListenMode = ui.listen == .ignore ? .scan : .ignore
                    if let log = ui.setListen(next) { center.bearing.logDebug(log) }
                    if next == .scan { center.resumePodScanningIfStopped() }
                }
            }
            if let hint = row.hint {
                Text(hint).font(.footnote).foregroundStyle(.orange).fixedSize(horizontal: false, vertical: true)
            }
        }
    }
}

/// Not observed state: mutating it while the signals list is built does not schedule another frame.
final class Rc40SignalOrder {
    var order = BtrxRc39Display.SignalsOrder(keys: [])
    var refresh = false
}

/// Map slot composed last among the BTRX overlays: the nearby-signals panel at the leading
/// edge (or the summary once the pilot hides it). Focus is set from a list row or a label tap.
struct BtrxFocusChip: View {
    private static let linkBlue = Color(red: 0x8A / 255, green: 0xB4 / 255, blue: 0xF8 / 255)
    @ObservedObject var center: BtrxDeskPodCenter
    var onFocus: (BtrxBearingSource) -> Void = { _ in }
    /// A Nearby signals row tap: open the same source actions as a map label tap.
    var onOpenSource: (UInt64) -> Void = { _ in }
    @ObservedObject private var ui = BtrxRc33Model.shared
    @State private var signalHolder = Rc40SignalOrder()
    @State private var orderEpoch = 0
    /// Header "Pinpoint" shows the picker. A chosen row, or "Pinpoint this", shows the panel.
    @State private var pinpointPicker = false
    @State private var pinpointSheet = false
    /// Mute… is open. Reports rebuild the picker only while this, the picker, or the panel is open.
    @State private var muteMenu = false

    var body: some View {
        let shown = BtrxTelemetryRoute.mapShows(bearingOn: center.bearingOn, window: center.telemetryWindow, deskPodReady: center.mapStatus?.active == true)
        let snap = shown ? center.bearingSnapshot : nil
        if let snap {
            let linkedAway = appLinkedAway(snap)
            // Build 492: a muted source stays in the Nearby list (its Mute button reads Unmute).
            let hiddenKeys = linkedAway
            let pool = snap.sources.filter { s in
                !s.superseded && !hiddenKeys.contains(s.key)
                    && snap.tUs >= s.lastHeardUs && snap.tUs - s.lastHeardUs <= BtrxRc33.keepUs
            }
            let maps = signalLabelMaps(snap)
            let ranked = BtrxSignalsOrder.rank(pool, nowUs: snap.tUs, categories: maps.categories)
            let currentIds = ranked.map(\.key)
            let currentSet = Set(currentIds)
            let byKey = Dictionary(snap.sources.map { ($0.key, $0) }, uniquingKeysWith: { a, _ in a })
            // Read the frozen order only. A hidden list keeps an empty holder, so the next open merges from rank order.
            let ordered = ui.signalsHidden ? signalHolder.order : signalHolder.order.retarget(center.trackAlias)
            let kept = ui.signalsHidden ? [] : ordered.merge(currentIds).keys
            let rows = kept.compactMap { byKey[$0] }
            let mutedCount = mutedSummaryCount(snap)
            let _ = orderEpoch
            let strongest = ui.listen == .scan ? BtrxSignalsOrder.strongestKey(rows, nowUs: snap.tUs) : nil
            let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
            let sightings = sightings(snap)
            let heading = BtrxImuTrustFeed.read().decision(podHeadingUsed: false)
            GeometryReader { geo in
                let wide = geo.size.width >= BtrxRc35.compactWidthPt
                ZStack(alignment: .topLeading) {
                    VStack(alignment: .leading, spacing: 6) {
                        if let hint = center.snapshot.scanGate.hint {
                            Text(hint)
                                .font(.caption2)
                                .lineLimit(1)
                                .truncationMode(.tail)
                                .foregroundStyle(Color(red: 1, green: 0xB3 / 255, blue: 0))
                                .padding(.horizontal, 8)
                                .padding(.vertical, 3)
                                .background(Color(red: 0x42 / 255, green: 0x42 / 255, blue: 0x42 / 255), in: Capsule())
                        }
                        if ui.signalsHidden {
                            Button(BtrxRc39Display.signalsSummary(active: ranked.count, muted: mutedCount)) {
                                ui.signalsHidden = false
                                center.bearing.logDebug(BtrxRc33.panelShown("summary"))
                            }
                            .font(.footnote.weight(.semibold))
                            .padding(.horizontal, 10).padding(.vertical, 6)
                            .foregroundStyle(.white)
                            .background(Color(white: 0.125).opacity(0.92), in: Capsule())
                        } else {
                            panel(snap, rows: rows, strongest: strongest, current: currentSet, currentIds: currentIds, categories: maps.categories, names: maps.names, maxHeight: geo.size.height * 0.45)
                        }
                        if let warning = center.snapshot.ignoreWarning {
                            BtrxIgnoreWarningRow(text: warning) { center.dismissIgnoreWarning() }
                        }
                        if let scanWarning = center.snapshot.scanWarning {
                            BtrxIgnoreWarningRow(text: scanWarning) { center.dismissScanWarning() }
                        }
                    }
                    .padding(.leading, 8).padding(.top, 4)
                    if BtrxRc39Display.showAlertStack, wide, ui.listen == .scan, let item = ui.panel.visible {
                        newSignalPanel(item, snap: snap, heading: heading, column: 280)
                            .frame(width: 280, alignment: .leading)
                            .padding(.top, 8)
                            .padding(.trailing, 8)
                            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                    }
                }
                .overlay(alignment: .bottom) {
                    if BtrxRc39Display.showAlertStack, !wide, ui.listen == .scan, let item = ui.panel.visible {
                        newSignalPanel(item, snap: snap, heading: heading, column: geo.size.width - 24)
                            .padding(.horizontal, 12)
                            .padding(.bottom, 56)
                            .frame(maxHeight: 120, alignment: .bottom)
                    }
                }
            }
            .onAppear {
                if let line = BtrxListenSession.shared.beginLaunch() {
                    ui.listen = .ignore
                    ui.gate.mode = .ignore
                    center.bearing.logDebug(line)
                }
                if !ui.signalsHidden { center.setSignalsPanelShown(true) }
            }
            .onChange(of: snap.tUs, initial: true) { _, _ in
                noteSignals(snap, sightings: sightings, nowMs: nowMs)
                publishSignalOrder(currentIds: currentIds)
            }
            .onChange(of: ui.signalsHidden) { _, hidden in
                publishSignalOrder(currentIds: currentIds)
                if hidden { muteMenu = false }
                center.setSignalsPanelShown(!hidden)
            }
            .onDisappear {
                muteMenu = false
                center.setSignalsPanelShown(false)
                center.setMuteMenuOpen(false)
            }
        } else if shown {
            nearbyWithoutSnapshot()
        }
    }

    /// Desk Pod is up and the bearing engine has no view. Rows come from seen signals, at most once a second.
    /// Mute and Focus need a bearing source, so they are omitted. Map ellipses stay on the snapshot path.
    @ViewBuilder
    private func nearbyWithoutSnapshot() -> some View {
        let muted = center.nearbyRows.filter { $0.tags.contains("muted") }.count
        let active = center.nearbyRows.count - muted
        GeometryReader { geo in
            VStack(alignment: .leading, spacing: 6) {
                if let hint = center.snapshot.scanGate.hint {
                    Text(hint)
                        .font(.caption2)
                        .lineLimit(1)
                        .truncationMode(.tail)
                        .foregroundStyle(Color(red: 1, green: 0xB3 / 255, blue: 0))
                        .padding(.horizontal, 8)
                        .padding(.vertical, 3)
                        .background(Color(red: 0x42 / 255, green: 0x42 / 255, blue: 0x42 / 255), in: Capsule())
                }
                if ui.signalsHidden {
                    Button(BtrxRc39Display.signalsSummary(active: active, muted: muted)) {
                        ui.signalsHidden = false
                        center.bearing.logDebug(BtrxRc33.panelShown("summary"))
                    }
                    .font(.footnote.weight(.semibold))
                    .padding(.horizontal, 10).padding(.vertical, 6)
                    .foregroundStyle(.white)
                    .background(Color(white: 0.125).opacity(0.92), in: Capsule())
                } else {
                    nearbyPanel(maxHeight: geo.size.height * 0.45)
                }
                if let warning = center.snapshot.ignoreWarning {
                    BtrxIgnoreWarningRow(text: warning) { center.dismissIgnoreWarning() }
                }
                if let scanWarning = center.snapshot.scanWarning {
                    BtrxIgnoreWarningRow(text: scanWarning) { center.dismissScanWarning() }
                }
            }
            .padding(.leading, 8).padding(.top, 4)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }
        .task {
            let token = Int.random(in: 1...Int.max)
            center.setNearbyPanelShown(true, token: token)
            defer { center.setNearbyPanelShown(false, token: token) }
            while !Task.isCancelled {
                do { try await Task.sleep(nanoseconds: 1_000_000_000) }
                catch { break }
                if Task.isCancelled { break }
                center.tickNearbyRows()
            }
        }
    }

    private func nearbyPanel(maxHeight: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(BtrxRc33.nearbyTitle(center.nearbyRows.count)).font(.caption.weight(.semibold))
                Spacer(minLength: 4)
                if let hint = BtrxRc39Display.refreshHint(center.nearbyHeldNew) {
                    Text(hint).font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                }
                Button(BtrxRc39Display.refresh) { center.refreshNearbyRows() }
                    .font(.caption2)
                    .buttonStyle(.plain)
                Button {
                    ui.signalsHidden = true
                    center.bearing.logDebug(BtrxRc33.panelHidden)
                } label: { Image(systemName: "xmark").font(.caption.weight(.bold)) }
                .buttonStyle(.plain)
                .accessibilityLabel(BtrxBearingText.dismiss)
            }
            Button(BtrxRc33.pinpoint) {
                pinpointPicker = true
                pinpointSheet = true
            }
            .font(.caption2)
            .buttonStyle(.plain)
            .foregroundStyle(Self.linkBlue)
            .accessibilityIdentifier("btrx-pinpoint")
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 6) {
                    if center.nearbyRows.isEmpty {
                        Text("No sources").font(.caption2).foregroundStyle(.secondary)
                    }
                    ForEach(center.nearbyRows, id: \.key) { row in
                        nearbySeenRow(row)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .topLeading)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        }
        .padding(8)
        .frame(width: BtrxRc33.panelWidthPt, alignment: .topLeading)
        .frame(maxHeight: max(120, maxHeight), alignment: .top)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
        .sheet(isPresented: Binding(
            get: { pinpointSheet },
            set: { shown in
                if shown {
                    pinpointSheet = true
                } else {
                    pinpointPicker = false
                    pinpointSheet = false
                    center.closePinpoint()
                }
            }
        )) {
            if pinpointPicker {
                BtrxPinpointPicker(center: center) { key, srcId in
                    pinpointPicker = false
                    center.openPinpoint(key: key, srcId: srcId)
                }
            } else {
                BtrxPinpointPanel(center: center)
            }
        }
        .onChange(of: center.pinpoint) { old, view in
            if view != nil && old == nil {
                pinpointPicker = false
                pinpointSheet = true
            } else if view == nil && !pinpointPicker {
                pinpointSheet = false
            }
        }
    }

    private func nearbySeenRow(_ row: BtrxPinpoint.PickerRow) -> some View {
        let peak = row.maxRssiDbm ?? row.lastRssiDbm
        return VStack(alignment: .leading, spacing: 1) {
            Text("\(row.uiName)  \(row.shortId) (\(row.srcHex))").font(.caption.weight(.semibold))
            Text("port \(nearbyDbm(row.rssiPortDbm)) · stbd \(nearbyDbm(row.rssiStbdDbm)) · peak \(nearbyDbm(peak))")
                .font(.caption2).foregroundStyle(.secondary)
            Text(row.heardAgoS < 0 ? "heard —" : BtrxRc33.heard(row.heardAgoS))
                .font(.caption2).foregroundStyle(.secondary)
            if !row.tags.isEmpty {
                Text(row.tags.joined(separator: ", ")).font(.caption2).foregroundStyle(.secondary)
            }
            Button(BtrxRc33.pinpointThis) {
                pinpointPicker = false
                pinpointSheet = true
                center.openPinpoint(key: row.key, srcId: row.srcId)
            }
            .font(.caption2)
            .disabled(row.srcId == 0)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func nearbyDbm(_ value: Int?) -> String { value.map { "\($0) dBm" } ?? "—" }

    /// Session mute rows + session keys + Mute… subjects, matching Android's muted count.
    private func mutedSummaryCount(_ snap: BtrxBearingSnapshot) -> Int {
        let store = BtrxIgnoreStore.shared
        let rules = Set(BtrxRc33.ruleIds.filter { store.ruleOn($0) })
        let subjects = snap.sources.map {
            BtrxIgnoreSubject(source: $0, info: center.bearing.deviceInfoFor(source: $0, sources: snap.sources))
        }
        let superseded = Set(snap.sources.filter(\.superseded).map(\.key))
        return BtrxRc39Display.mutedCount(
            rows: store.rowCount, sessionKeys: store.sessionKeyCount, subjects: subjects,
            superseded: superseded, focusKey: snap.focusKey, rules: rules)
    }

    private func cueHidden(_ s: BtrxBearingSource, _ snap: BtrxBearingSnapshot) -> Bool {
        let info = center.bearing.deviceInfoFor(source: s, sources: snap.sources)
        let store = BtrxIgnoreStore.shared.hides(BtrxIgnoreSubject(source: s, info: info), focusKey: snap.focusKey)
        return !BtrxRc35.showCues(mode: ui.listen, own: s.ownSuspect && (s.muted || s.ignored), row: store,
                                  user: s.muted && !s.launch && !(s.ownSuspect && s.ignored), rule: false,
                                  launch: s.launch && s.muted, steerBit5: false, muteTableFull: false)
    }

    private func sightings(_ snap: BtrxBearingSnapshot) -> [BtrxNewSignalPanel.Sighting] {
        snap.sources.filter { !$0.superseded }.map { s in
            let meters = s.latestRay?.rangeM.map(Double.init)
            return BtrxNewSignalPanel.Sighting(key: s.key, srcId: s.srcId, label: s.uiName, tUs: s.lastHeardUs,
                                               cues: !cueHidden(s, snap), distanceM: meters, firstHeardUs: s.firstHeardUs)
        }
    }

    private func noteSignals(_ snap: BtrxBearingSnapshot, sightings: [BtrxNewSignalPanel.Sighting], nowMs: Int64) {
        if !ui.panel.seeded {
            ui.panel = BtrxNewSignalPanel.seed(ui.panel, sightings: sightings, mode: ui.listen, nowUs: snap.tUs)
        }
        let noted = BtrxListenGate.note(ui.gate, sightings: sightings)
        ui.gate = noted.state
        noted.logs.forEach { center.bearing.logDebug($0) }
        let focused = snap.focusKey != 0 && ui.listen == .scan
        let step = BtrxNewSignalPanel.step(state: ui.panel, nowMs: nowMs, mode: ui.listen, sightings: sightings, focused: focused)
        ui.panel = step.state
        step.logs.forEach { center.bearing.logDebug($0) }
        for s in snap.sources {
            let trend = ui.trend(for: s.key, tUs: s.lastHeardUs, rssi: s.lastRssiDbm)
            if let line = ui.trendLog(src: s.srcId, key: s.key, trend: trend, rssi: s.lastRssiDbm) {
                center.bearing.logDebug(line)
            }
        }
    }

    /// Persists list order outside the view body. Hidden clears it so the next open starts at rank order.
    /// Refresh replaces the list with `currentIds`; otherwise existing keys stay put and new keys append.
    private func publishSignalOrder(currentIds: [UInt64]) {
        if ui.signalsHidden {
            signalHolder.order = BtrxRc39Display.SignalsOrder(keys: [])
            signalHolder.refresh = false
            return
        }
        signalHolder.order = signalHolder.order.retarget(center.trackAlias)
        signalHolder.order = signalHolder.refresh ? signalHolder.order.refresh(currentIds) : signalHolder.order.merge(currentIds)
        signalHolder.refresh = false
    }

    private func actPanel(_ action: BtrxNewSignalPanel.Action, item: BtrxNewSignalPanel.Item, snap: BtrxBearingSnapshot) {
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        let step = BtrxNewSignalPanel.act(ui.panel, action, nowMs: nowMs, mode: ui.listen)
        ui.panel = step.state
        step.logs.forEach { center.bearing.logDebug($0) }
        guard let src = snap.sources.first(where: { $0.key == item.key }) else { return }
        if action == .focus { onFocus(src) }
        if action == .ignore { ignore(src, snap) }
    }

    private func newSignalPanel(_ item: BtrxNewSignalPanel.Item, snap: BtrxBearingSnapshot, heading: BtrxRc35.HeadingDecision, column: CGFloat) -> some View {
        let src = snap.sources.first { $0.key == item.key }
        let trend = src.map { ui.trend(for: $0.key, tUs: $0.lastHeardUs, rssi: $0.lastRssiDbm) } ?? .unknown
        let info = src.flatMap { center.bearing.deviceInfoFor(source: $0, sources: snap.sources) }
        let ageS = src.map { max(Int64(0), (snap.tUs - $0.firstHeardUs) / 1_000_000) }
        let content = BtrxRc35.signalContent(
            label: src?.uiName ?? item.label,
            company: BtrxRc35.companyText(maker: src?.maker, companyId: src?.companyId ?? 0),
            kind: src.map { kindLine($0, snap) },
            addrType: src?.addrType ?? 0xFF,
            rssi: src?.lastRssiDbm,
            trend: trend,
            firstSeenAgeS: ageS,
            distanceM: item.distanceM,
            reports: src.map { max($0.reportsIn, $0.reportsUsed) },
            serviceIds: info?.serviceData.map(\.uuid16) ?? [],
            info: info)
        let strength = content.rows.first {
            $0.contains("dBm") || $0.contains(BtrxRc35.watchingStrength) || $0.contains(BtrxRc35.gettingStronger)
                || $0.contains(BtrxRc35.gettingWeaker) || $0.contains(BtrxRc35.aboutTheSame)
        }
        let card = BtrxNewSignalContent(title: content.title, rows: strength.map { [$0] } ?? Array(content.rows.prefix(1)), trend: content.trend)
        return BtrxNewSignalCard(content: card, index: ui.panel.items.isEmpty ? 1 : min(ui.panel.cursor, ui.panel.items.count - 1) + 1,
                                 count: ui.panel.items.count, column: column,
                                 onFocus: { actPanel(.focus, item: item, snap: snap) },
                                 onIgnore: { actPanel(.ignore, item: item, snap: snap) },
                                 onDismiss: { actPanel(.dismiss, item: item, snap: snap) },
                                 onNext: { actPanel(.next, item: item, snap: snap) })
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier("btrx-new-signal")
    }

    private func panel(_ snap: BtrxBearingSnapshot, rows: [BtrxBearingSource], strongest: UInt64?, current: Set<UInt64>, currentIds: [UInt64], categories: [UInt64: String], names: [UInt64: String], maxHeight: CGFloat) -> some View {
        let focused = BtrxBearingView.focusedSource(snap.sources, focusKey: snap.focusKey)
        return VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(BtrxRc33.nearbyTitle(rows.count)).font(.caption.weight(.semibold))
                Spacer(minLength: 4)
                if let hint = BtrxRc39Display.refreshHint(signalHolder.order.heldNew(currentIds)) {
                    Text(hint).font(.caption2).foregroundStyle(.white.opacity(0.7)).lineLimit(1)
                }
                Button(BtrxRc39Display.refresh) {
                    signalHolder.refresh = true
                    publishSignalOrder(currentIds: currentIds)
                    orderEpoch += 1
                }
                .font(.caption2)
                .buttonStyle(.plain)
                Button {
                    ui.signalsHidden = true
                    center.bearing.logDebug(BtrxRc33.panelHidden)
                } label: { Image(systemName: "xmark").font(.caption.weight(.bold)) }
                .buttonStyle(.plain)
                .accessibilityLabel(BtrxBearingText.dismiss)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    Button(BtrxRc33.pinpoint) {
                        pinpointPicker = true
                        pinpointSheet = true
                    }
                    .font(.caption2)
                    .buttonStyle(.plain)
                    .foregroundStyle(Self.linkBlue)
                    .accessibilityIdentifier("btrx-pinpoint")
                    Button(BtrxRc33.hideMenu) { muteMenu = true }
                    .font(.caption2)
                    .buttonStyle(.plain)
                    .foregroundStyle(Self.linkBlue)
                }
            }
            if let bulk = center.bulkMuteSummary.text {
                Button { muteMenu = true } label: {
                    Text(bulk)
                        .font(.caption)
                        .foregroundStyle(Self.linkBlue)
                        .multilineTextAlignment(.leading)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .buttonStyle(.plain)
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityIdentifier("btrx-bulk-mutes")
            }
            ScrollView {
                VStack(alignment: .leading, spacing: 6) {
                    if let focused {
                        focusCueBlock(focused, snap, untrusted: !BtrxImuTrustFeed.read().decision(podHeadingUsed: false).imuTrusted)
                    }
                    ForEach(rows, id: \.key) { src in
                        row(src, snap: snap, strongest: src.key == strongest, focused: BtrxBearingView.keyFocused(src, focusKey: snap.focusKey), stale: BtrxRc39Display.rowStale(key: src.key, current: current, ageMs: BtrxRc34.ageMs(nowUs: snap.tUs, thenUs: src.lastHeardUs)), category: categories[src.key] ?? BtrxCategory.unknown, name: names[src.key] ?? src.uiName)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .topLeading)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        }
        .padding(8)
        .frame(width: BtrxRc33.panelWidthPt, alignment: .topLeading)
        .frame(maxHeight: max(120, maxHeight), alignment: .top)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
        .confirmationDialog(BtrxRc33.hideMenu, isPresented: $muteMenu, titleVisibility: .visible) {
            muteRuleButtons()
        }
        .onChange(of: muteMenu) { _, open in
            center.setMuteMenuOpen(open)
        }
        .sheet(isPresented: Binding(
            get: { pinpointSheet },
            set: { shown in
                if shown {
                    pinpointSheet = true
                } else {
                    pinpointPicker = false
                    pinpointSheet = false
                    center.closePinpoint()
                }
            }
        )) {
            if pinpointPicker {
                BtrxPinpointPicker(center: center) { key, srcId in
                    pinpointPicker = false
                    center.openPinpoint(key: key, srcId: srcId)
                }
            } else {
                BtrxPinpointPanel(center: center)
            }
        }
        .onChange(of: center.pinpoint) { old, view in
            if view != nil && old == nil {
                pinpointPicker = false
                pinpointSheet = true
            } else if view == nil && !pinpointPicker {
                pinpointSheet = false
            }
        }
    }

    /// Mute… menu. The header button and the bulk-mute line open the same rules.
    @ViewBuilder
    private func muteRuleButtons() -> some View {
        ForEach(BtrxRc33.ruleIds, id: \.self) { id in
            Button {
                let on = !BtrxIgnoreStore.shared.ruleOn(id)
                if let line = BtrxIgnoreStore.shared.setRule(id, on: on) { center.bearing.logDebug(line) }
                center.syncSessionMutes()
            } label: {
                if BtrxIgnoreStore.shared.ruleOn(id) {
                    Label(BtrxRc33.presetTitles[id] ?? id, systemImage: "checkmark")
                } else {
                    Text(BtrxRc33.presetTitles[id] ?? id)
                }
            }
        }
    }

    private func row(_ src: BtrxBearingSource, snap: BtrxBearingSnapshot, strongest: Bool, focused: Bool, stale: Bool, category: String, name: String) -> some View {
        let age = max(Int64(0), (snap.tUs - src.lastHeardUs) / 1_000_000)
        let trend = ui.trend(for: src.key, tUs: src.lastHeardUs, rssi: src.lastRssiDbm)
        let kind = kindLine(src, snap)
        let priorityRow = BtrxRc477.highlighted(category)
        return VStack(alignment: .leading, spacing: 2) {
            HStack(alignment: .top, spacing: 6) {
                if priorityRow {
                    Color(red: 1, green: 0xC1 / 255, blue: 0x07 / 255).frame(width: 3)
                }
                RoundedRectangle(cornerRadius: 2).fill(Color(rgb: src.rgb)).frame(width: 12, height: 12).padding(.top, 3)
                BtrxTrendMark(trend: trend)
                VStack(alignment: .leading, spacing: 1) {
                    HStack(alignment: .firstTextBaseline, spacing: 4) {
                        Image(systemName: BtrxRc477.symbol(BtrxRc477.iconKey(category)))
                            .font(.system(size: 13))
                            .frame(width: 14, height: 14)
                        Text(name).font(.caption.weight(.semibold))
                        if strongest { Text(BtrxRc33.strongest).font(.caption2).foregroundStyle(.secondary) }
                    }
                    if kind != BtrxRc34.kindUnknown {
                        Text(kind).font(.caption2).foregroundStyle(.secondary)
                    }
                    Text("\(BtrxRc33.rssi(src.lastRssiDbm)) · \(BtrxRc33.heard(age))")
                        .font(.caption2).foregroundStyle(.secondary)
                    if focused {
                        Text(qualityLine(src))
                            .font(.caption2)
                            .foregroundStyle(Color(red: 0xB0 / 255, green: 0xBE / 255, blue: 0xC5 / 255))
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .contentShape(Rectangle())
            .onTapGesture { onOpenSource(src.key) }
            HStack(spacing: 4) {
                Spacer(minLength: 0)
                // Build 492: reversible Mute/Unmute, the same as the sources panel.
                let sessionMuted = center.bearing.sessionMutedKeys.contains(src.key)
                Button(src.muted || sessionMuted ? BtrxBearingText.unmute : BtrxRc39Display.mute) {
                    if sessionMuted { center.bearing.releaseSessionMute(src.key) }
                    if src.muted || sessionMuted { center.bearing.setMuted([src.key], muted: false) }
                    else { center.bearing.setMuted([src.key], muted: true); ignore(src, snap) }
                }
                .font(.caption2)
                .buttonStyle(.plain)
                .foregroundStyle(Self.linkBlue)
                .padding(.horizontal, 6)
                .frame(minHeight: 36)
                .contentShape(Rectangle())
                Button(focused ? BtrxRc39Display.unfocus : BtrxRc39Display.focus) {
                    if focused { center.bearing.clearFocus() } else { onFocus(src) }
                }
                .font(.caption2)
                .buttonStyle(.plain)
                .foregroundStyle(Self.linkBlue)
                .padding(.horizontal, 6)
                .frame(minHeight: 36)
                .contentShape(Rectangle())
                Menu {
                    Button(BtrxRc33.pinpointThis) {
                        pinpointPicker = false
                        pinpointSheet = true
                        center.selectPinpoint(src)
                    }
                    .disabled(src.srcId == 0)
                    BtrxIgnoreAllExceptButton(center: center, source: src)
                } label: {
                    Text("⋯")
                        .font(.callout.weight(.semibold))
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("More actions")
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .opacity(stale ? 0.55 : 1)
    }

    /// Focused Nearby row only. Unknown inputs stay an em dash.
    private func qualityLine(_ src: BtrxBearingSource) -> String {
        let rays = center.bearing.ellipseRays(srcId: src.srcId)
        let heading = BtrxImuTrustFeed.read().decision(podHeadingUsed: false).source
        return BtrxFixQuality.line(
            effectiveReports: Double(src.effectiveReports),
            bearingSpreadDeg: BtrxFixQuality.spreadDeg(rays),
            gatedFraction: BtrxFixQuality.gatedFraction(reportsUsed: src.reportsUsed, reportsIn: src.reportsIn),
            headingAgeS: center.bearing.headingAgeS().map(Double.init),
            rays: rays.count,
            pm2sM: BtrxFixQuality.pm2sM(src.estimate),
            headingSource: heading)
    }

    /// Category and visible name for every source, once per snapshot. Memory only.
    private func signalLabelMaps(_ snap: BtrxBearingSnapshot) -> (categories: [UInt64: String], names: [UInt64: String]) {
        var categories: [UInt64: String] = [:]
        var names: [UInt64: String] = [:]
        for s in snap.sources {
            let info = center.bearing.deviceInfoFor(source: s, sources: snap.sources)
            categories[s.key] = BtrxCategory.of(appearance: info?.appearance, uuids: BtrxCategory.uuids(info), devClass: s.devClass)
            names[s.key] = BtrxRc477.shownLabel(s, info: info)
        }
        return (categories, names)
    }

    private func kindLine(_ src: BtrxBearingSource, _ snap: BtrxBearingSnapshot) -> String {
        BtrxRc34.deviceKind(src, info: center.bearing.deviceInfoFor(source: src, sources: snap.sources))
    }

    private func trustedCue(_ src: BtrxBearingSource, _ snap: BtrxBearingSnapshot) -> String {
        let pod = center.snapshot
        let health = pod.dronePodHealth
        let nowMs = pod.nowMs
        let conn = BtrxRc39Display.fromSnapshot(pod, reportsIgnored: ui.listen == .ignore)
        return BtrxWhereNext.line(src, droneLat: src.latestRay?.apexLat, droneLon: src.latestRay?.apexLon,
                                  yawDeg: center.bearing.latestYawTrueDeg, nowUs: snap.tUs, sources: snap.sources,
                                  nowMs: nowMs, lastPodFrameMs: pod.lastPairedHeardMs > 0 ? pod.lastPairedHeardMs : nil,
                                  othersIgnored: !center.bearing.ignoredByAll.isEmpty,
                                  healthAdvSum: health.map { $0.health.advPerSPort + $0.health.advPerSStbd },
                                  healthAgeMs: health.map { max(Int64(0), nowMs - $0.arrivalMs) }, podKnown: true,
                                  deskConnected: conn.desk, droneConnected: conn.drone, reportsIgnored: conn.ignored)
    }

    private func focusCueBlock(_ src: BtrxBearingSource, _ snap: BtrxBearingSnapshot, untrusted: Bool) -> some View {
        let trend = ui.trend(for: src.key, tUs: src.lastHeardUs, rssi: src.lastRssiDbm)
        let next = BtrxRc35.whereNext(classic: trustedCue(src, snap), imuTrusted: !untrusted, trend: trend, rssi: src.lastRssiDbm)
        let sentence = next.primary.isEmpty || next.primary.contains("went quiet")
            ? BtrxRc35.trendSentence(trend, rssi: src.lastRssiDbm) : next.primary
        return VStack(spacing: 2) {
            Text(sentence).font(.caption.weight(.semibold)).multilineTextAlignment(.center)
            if let secondary = next.secondary {
                Text(secondary).font(.caption2).foregroundStyle(.white.opacity(0.6)).multilineTextAlignment(.center)
            }
            if let rssi = src.lastRssiDbm {
                Text(BtrxRc33.rssi(rssi)).font(.caption2).foregroundStyle(.white.opacity(0.75))
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .foregroundStyle(.white)
        .padding(.horizontal, 10).padding(.vertical, 4)
        .background(Color(white: 0.125).opacity(0.9), in: RoundedRectangle(cornerRadius: 10))
    }

    private func appLinkedAway(_ snap: BtrxBearingSnapshot) -> Set<UInt64> {
        Set(BtrxRc34.rotationLinks(snap.sources, nowUs: snap.tUs) {
            center.bearing.deviceInfoFor(source: $0, sources: snap.sources)
        }.filter(\.confirmed).map(\.oldKey))
    }

    private func ignore(_ src: BtrxBearingSource, _ snap: BtrxBearingSnapshot) {
        let subjects = snap.sources.map { BtrxIgnoreSubject(source: $0, info: center.bearing.deviceInfoFor(source: $0, sources: snap.sources)) }
        guard let subject = subjects.first(where: { $0.key == src.key }) else { return }
        BtrxIgnoreStore.shared.ignoreRow(subject, among: subjects).forEach { center.bearing.logDebug($0) }
    }
}

/// Sources the bearing snapshot knows, plus signal, name, and pod-mute src ids.
/// Order freezes when this opens; Refresh re-ranks. Choosing a row opens the pinpoint panel.
private struct BtrxPinpointPicker: View {
    @ObservedObject var center: BtrxDeskPodCenter
    var onSelect: (UInt64, Int) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 8) {
                    if let hint = BtrxRc39Display.refreshHint(center.pinpointPendingNew) {
                        Text(hint)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    if center.pickerRows.isEmpty {
                        Text("No sources").font(.footnote).foregroundStyle(.secondary)
                    }
                    ForEach(center.pickerRows, id: \.key) { row in
                        Button {
                            onSelect(row.key, row.srcId)
                        } label: {
                            rowBody(row)
                        }
                        .disabled(row.srcId == 0)
                        .buttonStyle(.plain)
                        .foregroundStyle(.primary)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
                .frame(maxWidth: .infinity, alignment: .topLeading)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .navigationTitle(BtrxRc33.pinpoint)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(BtrxBearingText.cancel) { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(BtrxRc39Display.refresh) { center.refreshPinpointPicker() }
                }
            }
        }
        .accessibilityIdentifier("btrx-pinpoint-picker")
        .onAppear { center.setPinpointPickerOpen(true) }
        .onDisappear { center.setPinpointPickerOpen(false) }
    }

    private func rowBody(_ row: BtrxPinpoint.PickerRow) -> some View {
        let info = row.deviceInfoLine?.trimmingCharacters(in: .whitespacesAndNewlines)
        let infoLine = (info?.isEmpty == false) ? info : nil
        let maker = row.maker?.trimmingCharacters(in: .whitespacesAndNewlines)
        let makerLine = (maker?.isEmpty == false && maker != infoLine) ? maker : nil
        return VStack(alignment: .leading, spacing: 2) {
            Text("\(row.uiName)  \(row.shortId) (\(row.srcHex))").font(.body.weight(.semibold))
            Text(row.className).font(.subheadline)
            if let makerLine { Text(makerLine).font(.subheadline) }
            if let infoLine { Text(infoLine).font(.subheadline) }
            Text("last \(dbm(row.lastRssiDbm)) · max \(dbm(row.maxRssiDbm))").font(.subheadline)
            Text("port \(dbm(row.rssiPortDbm)) · stbd \(dbm(row.rssiStbdDbm))").font(.subheadline)
            Text("\(row.heardAgoS < 0 ? "heard —" : BtrxRc33.heard(row.heardAgoS)) · \(BtrxBearingText.reports(row.reportsInWindow))").font(.subheadline)
            if !row.tags.isEmpty {
                Text(row.tags.joined(separator: ", ")).font(.caption2)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// Nil is "—". A reading includes the unit, matching Android's picker.
    private func dbm(_ value: Int?) -> String { value.map { "\($0) dBm" } ?? "—" }
}

/// Pinpoint panel. Close stops the BBPIN line and returns to the nearby-signals list.
private struct BtrxPinpointPanel: View {
    @ObservedObject var center: BtrxDeskPodCenter
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let view = center.pinpoint
        NavigationStack {
            VStack(spacing: 6) {
                Text(arrow(view?.arrow ?? .unknown))
                    .font(.system(size: 36))
                    .frame(maxWidth: .infinity)
                    .accessibilityLabel(view?.arrowText ?? "—")
                if let label = view?.label, !label.isEmpty {
                    Text(label).font(.title3).frame(maxWidth: .infinity)
                }
                BtrxPinpointBars(bars: view?.bars ?? 0, known: view?.barsKnown == true)
                    .frame(width: 148, height: 56)
                Text(view?.readingLine ?? "Port — dBm  Stbd — dBm  Δ — dB")
                    .font(.body)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Text(view?.turnTag ?? "—").font(.body).frame(maxWidth: .infinity, alignment: .leading)
                if center.pinpointOthersMuted {
                    Text(BtrxPodMuteSync.pinpointTempLine).font(.body).frame(maxWidth: .infinity, alignment: .leading)
                }
                Text(view?.caption ?? BtrxPinpoint.CAPTION)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Spacer(minLength: 0)
            }
            .padding()
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            .navigationTitle(title(view))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Close") { dismiss() }
                }
            }
        }
        .accessibilityIdentifier("btrx-pinpoint-panel")
    }

    /// uiName plus short id when the snapshot still has the source. Otherwise the src id hex.
    private func title(_ view: BtrxPinpoint.View?) -> String {
        guard let view else { return BtrxRc33.pinpoint }
        guard view.srcId != 0, let src = center.bearingSnapshot?.sources.first(where: { $0.srcId == view.srcId }) else {
            return BtrxPinpoint.srcHex(view.srcId)
        }
        return "\(src.uiName) \(src.shortID)".trimmingCharacters(in: .whitespaces)
    }

    private func arrow(_ arrow: BtrxPinpoint.Arrow) -> String {
        switch arrow {
        case .left: return "←"
        case .ahead: return "↑"
        case .right: return "→"
        case .unknown: return "—"
        }
    }
}

/// Ten bars, shortest to tallest. Same fractions as Android `PinpointBars`: 0.25 at the
/// first bar through 1.0 at the last. Unknown strength draws every bar empty.
private struct BtrxPinpointBars: View {
    let bars: Int
    var known: Bool = true
    private static let graphHeight: CGFloat = 56

    var body: some View {
        let filled = known ? min(BtrxPinpoint.BAR_COUNT, max(0, bars)) : 0
        HStack(alignment: .bottom, spacing: 2) {
            ForEach(0..<BtrxPinpoint.BAR_COUNT, id: \.self) { index in
                let fraction = 0.25 + 0.75 * CGFloat(index) / CGFloat(BtrxPinpoint.BAR_COUNT - 1)
                UnevenRoundedRectangle(topLeadingRadius: 2, bottomLeadingRadius: 0, bottomTrailingRadius: 0, topTrailingRadius: 2)
                    .fill(index < filled ? Self.filled : Self.empty)
                    .frame(width: 5, height: max(1, Self.graphHeight * fraction))
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
        .accessibilityLabel("Signal strength")
        .accessibilityValue(filled == 0 ? "—" : "\(filled) of \(BtrxPinpoint.BAR_COUNT)")
    }

    private static let filled = Color(red: 0x4C / 255, green: 0xAF / 255, blue: 0x50 / 255)
    private static let empty = Color(red: 0x4C / 255, green: 0xAF / 255, blue: 0x50 / 255).opacity(0x55 / 255)
}

/// One line, scrolled sideways: no wrap and no ellipsis.
struct BtrxOneLineScroll: View {
    let text: String
    var foreground: Color? = nil
    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            let line = Text(text).font(.footnote).lineLimit(1).fixedSize(horizontal: true, vertical: false)
            if let foreground { line.foregroundStyle(foreground) } else { line }
        }
    }
}

/// Advertised name, TX power and appearance for one source, including rotation partners.
@MainActor
func btrxDeviceInfoLine(_ center: BtrxDeskPodCenter, _ src: BtrxBearingSource, _ snap: BtrxBearingSnapshot) -> String? {
    guard let info = center.bearing.deviceInfoFor(source: src, sources: snap.sources) else { return nil }
    return BtrxDeviceInfoText.line(info)
}

/// One orange line under the focus chip and under the Desk Pod filter message, on a dark
/// background so it reads over the map. The text scrolls sideways (one line); "Dismiss" stays put.
struct BtrxIgnoreWarningRow: View {
    let text: String
    let onDismiss: () -> Void

    var body: some View {
        HStack(spacing: 0) {
            ScrollView(.horizontal, showsIndicators: false) {
                Text(text).font(.footnote).lineLimit(1)
                    .foregroundStyle(Color(red: 1, green: 167.0 / 255, blue: 38.0 / 255))
            }
            Button(BtrxIgnoreWarning.DISMISS, action: onDismiss).font(.footnote)
                .foregroundStyle(Color(red: 0.54, green: 0.71, blue: 0.97))
        }
        .padding(.leading, 10)
        .frame(maxWidth: 520)
        .background(Color(white: 0.125).opacity(0.9), in: RoundedRectangle(cornerRadius: 12))
    }
}

/// "Focus on" (Nov 20): kinds and makers on the map with counts (tap toggles), "Mute the
/// others", "Clear focus". Applied at once (next tick). Same as Android.
struct BtrxFocusMenu: View {
    @ObservedObject var center: BtrxDeskPodCenter
    var onFocus: (BtrxBearingSource) -> Void = { _ in }
    @Environment(\.dismiss) private var dismiss
    /// Build 489: remembered Recent-list order.
    @State private var focusRecentOrder = BtrxRecentOrder()
    var body: some View {
        let snap = center.bearingSnapshot
        let f = snap?.focusFilter ?? .none
        let options = BtrxBearingView.focusOptions(snap?.sources ?? [])
        let recent = BtrxRecentSources.list(snap?.sources ?? [], nowUs: snap?.tUs ?? 0)
        let orderedRecent = focusRecentOrder.merge(recent.map(\.key)).compactMap { k in recent.first { $0.key == k } }
        NavigationStack {
            List {
                if !recent.isEmpty, let snap {
                    Section {
                        ForEach(orderedRecent) { src in
                            BtrxRecentRow(source: src, nowUs: snap.tUs,
                                          focused: BtrxBearingView.focusedSource(snap.sources, focusKey: snap.focusKey)?.key == src.key,
                                          sessionMuted: center.bearing.sessionMutedKeys.contains(src.key),
                                          onUnfocus: { center.bearing.clearFocus() },
                                          onMute: {
                                              let session = center.bearing.sessionMutedKeys.contains(src.key)
                                              if session { center.bearing.releaseSessionMute(src.key) }
                                              center.bearing.setMuted([src.key], muted: !(src.muted || session))
                                          }) { onFocus(src); dismiss() }
                        }
                    } header: {
                        BtrxRecentHeader(order: focusRecentOrder)
                    }
                }
                if options.isEmpty { Text(BtrxBearingView.focusNoneOnMap).font(.footnote) }
                let kinds = options.filter(\.isClass), makers = options.filter { !$0.isClass }
                if !kinds.isEmpty {
                    Section(BtrxBearingView.focusClasses) {
                        ForEach(kinds) { o in
                            row(o, on: f.classMask & (1 << o.value) != 0) { center.bearing.setFocusFilter(f.withClass(o.value)) }
                        }
                    }
                }
                if !makers.isEmpty {
                    Section(BtrxBearingView.focusMakers) {
                        ForEach(makers) { o in
                            row(o, on: f.companyId == o.value) { center.bearing.setFocusFilter(f.withCompany(o.value)) }
                        }
                    }
                }
                Toggle(BtrxBearingView.focusHideOthers, isOn: Binding(get: { f.hideOthers },
                                                                       set: { center.bearing.setFocusFilter(f.withHideOthers($0)) }))
            }
            .navigationTitle(BtrxBearingView.focusMenuTitle)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button(BtrxBearingText.clearFocus) { center.bearing.clearFocus(); dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) { Button(BtrxBearingText.done) { dismiss() } }
            }
        }
        .frame(minWidth: 320, minHeight: 420)
    }

    private func row(_ o: BtrxBearingFocusOption, on: Bool, toggle: @escaping () -> Void) -> some View {
        Button(action: toggle) {
            HStack {
                Image(systemName: on ? "checkmark.square.fill" : "square")
                Text("\(o.label) (\(o.count))")
                Spacer()
            }
        }
    }
}

/// "Mute all except this": asks first with the count ("Mute 27 other sources?"), then mutes
/// every other tracked source for this session (app mute and STEER_MUTE op 1). Disabled when
/// there is nothing else to mute. Same as Android.
struct BtrxIgnoreAllExceptButton: View {
    @ObservedObject var center: BtrxDeskPodCenter
    let source: BtrxBearingSource
    @State private var plan: BtrxIgnoreAllPlan?
    var body: some View {
        let preview = center.bearingSnapshot.map {
            BtrxIgnoreAllExcept.plan($0.sources, nowUs: $0.tUs, keep: source, savedSrcIds: [],
                                     podStored: nil, podSupported: false)
        }
        Button(BtrxBearingText.ignoreAllExcept) { plan = preview }
            .disabled((preview?.count ?? 0) == 0)
            .alert(BtrxBearingText.ignoreAllTitle(plan?.count ?? 0), isPresented: Binding(get: { plan != nil }, set: { if !$0 { plan = nil } }),
                   presenting: plan) { p in
                Button(BtrxBearingText.ignoreAllConfirm, role: .destructive) { center.ignoreAllExcept(p); plan = nil }
                Button(BtrxBearingText.cancel, role: .cancel) { plan = nil }
            } message: { p in
                Text(BtrxBearingText.ignoreAllDetail(p))
            }
    }
}

extension Color {
    /// 0xRRGGBB.
    init(rgb: UInt32) {
        self.init(red: Double((rgb >> 16) & 0xFF) / 255, green: Double((rgb >> 8) & 0xFF) / 255, blue: Double(rgb & 0xFF) / 255)
    }
}

/// "Which Desk Pod?" at the bottom of the map: not a dialog. The same card is at the top of the Desk Pod screen.
struct BtrxDeskPodChoiceHost: View {
    @ObservedObject var center: BtrxDeskPodCenter

    var body: some View {
        if case .asking(let prompt) = center.snapshot.deskPodChoice {
            BtrxDeskPodChoiceCard(center: center, prompt: prompt)
                .frame(maxWidth: 460)
                .padding(.horizontal, 12)
                .padding(.bottom, 12)
        }
    }
}

struct BtrxDeskPodChoiceCard: View {
    @ObservedObject var center: BtrxDeskPodCenter
    let prompt: BtrxDeskPodChoice.Prompt

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if let line = prompt.singleLine {
                Text(line).font(.headline)
                HStack(spacing: 10) {
                    Button(BtrxDeskPodChoice.no) { center.answerDeskPodChoice(.no) }.buttonStyle(.bordered)
                    Button(BtrxDeskPodChoice.yes) { center.answerDeskPodChoice(.yes) }.buttonStyle(.borderedProminent)
                }
            } else {
                Text(BtrxDeskPodChoice.whichTitle).font(.headline)
                ForEach(prompt.rows, id: \.address) { row in
                    Button(row.text) { center.answerDeskPodChoice(.pick(row.address)) }
                        .buttonStyle(.bordered)
                }
                Button(BtrxDeskPodChoice.none) { center.answerDeskPodChoice(.no) }.buttonStyle(.bordered)
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
        .shadow(radius: 6)
    }
}

/// Desk Pod button confirmation (firmware 0x0108) over the map: a small Confirm/Cancel card at
/// the top, never a sheet or alert, so the map, the stream tiles and the alerts stay usable.
/// Mounted as an overlay at the app root (outside the BTRX pane). While it is on screen and the
/// scene is active it tells the center the panel can be seen: only then does the app send the
/// keepalive and answer "shown", so with the app in the background the Desk Pod button acts on
/// its own. The same card shows inside the Desk Pod pane (a sheet above this). Same as Android.
struct BtrxButtonConfirmHost: View {
    @ObservedObject var center: BtrxDeskPodCenter
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        let s = center.snapshot
        VStack(spacing: 0) {
            // Always present (zero size, no hit testing) so the availability below follows this host.
            Color.clear.frame(width: 0, height: 0).allowsHitTesting(false)
            if let v = s.buttonConfirm {
                BtrxButtonConfirmCard(center: center, view: v)
                    .frame(maxWidth: 460)
                    .padding(.horizontal, 12)
            } else if let n = s.buttonNotice {
                Text(n.text)
                    .font(.footnote)
                    .foregroundStyle(.white)
                    .padding(.horizontal, 12).padding(.vertical, 6)
                    .background(Color.black.opacity(0.7), in: RoundedRectangle(cornerRadius: 10))
                    .frame(maxWidth: 460)
                    .padding(.horizontal, 12)
                    .allowsHitTesting(false)
            }
        }
        .padding(.top, 8)
        .onAppear { center.setButtonPanelAvailable(scenePhase == .active) }
        .onChange(of: scenePhase) { _, phase in center.setButtonPanelAvailable(phase == .active) }
        .onDisappear { center.setButtonPanelAvailable(false) }
    }
}

/// The Confirm/Cancel card (map overlay and Desk Pod pane). Factory reset is red and says it cannot be undone.
struct BtrxButtonConfirmCard: View {
    @ObservedObject var center: BtrxDeskPodCenter
    let view: BtrxButtonConfirm.View

    var body: some View {
        let danger = view.factoryReset
        VStack(alignment: .leading, spacing: 6) {
            Text(BtrxDeskPodText.confirmTitle(view)).font(.headline).foregroundStyle(danger ? Color.red : Color.primary)
            Text(BtrxDeskPodText.confirmBody(view)).font(.footnote)
            Text(BtrxDeskPodText.confirmCountdown(view)).font(.footnote).fontWeight(.semibold)
            if !view.confirmSent {
                HStack(spacing: 10) {
                    Button(BtrxDeskPodText.confirmCancel) { center.answerButtonConfirm(false) }.buttonStyle(.bordered)
                    if danger {
                        Button(BtrxDeskPodText.confirmResetOk, role: .destructive) { center.answerButtonConfirm(true) }
                            .buttonStyle(.borderedProminent).tint(.red)
                    } else {
                        Button(BtrxDeskPodText.confirmOk) { center.answerButtonConfirm(true) }.buttonStyle(.borderedProminent)
                    }
                }
            }
        }
        .padding(14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(danger ? AnyShapeStyle(Color.red.opacity(0.12)) : AnyShapeStyle(.regularMaterial), in: RoundedRectangle(cornerRadius: 12))
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(danger ? Color.red : Color.clear, lineWidth: 2))
        .shadow(radius: 6)
    }
}

struct BtrxTrendMark: View {
    let trend: BtrxTrend
    var body: some View {
        switch trend {
        case .stronger:
            Text("↑").font(.caption.weight(.bold)).foregroundStyle(.green).accessibilityLabel("Stronger")
        case .weaker:
            Text("↓").font(.caption.weight(.bold)).foregroundStyle(.red).accessibilityLabel("Weaker")
        case .steady, .unknown:
            EmptyView()
        }
    }
}

/// Stays until Focus, Mute, or Dismiss. Dismiss hides this card only.
struct BtrxNewSignalCard: View {
    let content: BtrxNewSignalContent
    let index: Int
    let count: Int
    var column: CGFloat = 340
    var onFocus: () -> Void = {}
    var onIgnore: () -> Void = {}
    var onDismiss: () -> Void = {}
    var onNext: () -> Void = {}

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 6) {
                BtrxTrendMark(trend: content.trend)
                Text(content.title).font(.footnote.weight(.semibold)).lineLimit(1)
                Spacer(minLength: 4)
                if count > 1 {
                    Text(BtrxRc35.panelPosition(index, count)).font(.caption2)
                }
                Button(BtrxRc35.closeMark, action: onDismiss)
                    .font(.body.weight(.bold))
                    .frame(width: 32, height: 32)
                    .buttonStyle(.plain)
                    .accessibilityLabel(BtrxRc35.dismiss)
            }
            if let row = content.rows.first(where: {
                $0.contains("dBm") || $0.contains(BtrxRc35.watchingStrength) || $0.contains(BtrxRc35.gettingStronger)
                    || $0.contains(BtrxRc35.gettingWeaker) || $0.contains(BtrxRc35.aboutTheSame)
            }) ?? content.rows.first {
                Text(row).font(.caption2).lineLimit(1)
            }
            HStack(spacing: 8) {
                Button(BtrxRc35.focus, action: onFocus).buttonStyle(.borderedProminent).frame(minHeight: 44)
                Button(BtrxRc39Display.mute, action: onIgnore).buttonStyle(.bordered).frame(minHeight: 44)
            }
        }
        .padding(8)
        .frame(maxWidth: column, alignment: .leading)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12))
    }
}

/// Layout check for the new-signal panel.
struct BtrxRc35ChromePreview: View {
    var wide: Bool
    var body: some View {
        let column: CGFloat = wide ? 280 : 360
        VStack(alignment: .leading, spacing: 8) {
            BtrxNewSignalCard(content: BtrxRc35.signalContent(
                label: "Samsung/0x42-4", company: "Samsung", kind: "Samsung device", addrType: 0,
                rssi: -75, trend: .stronger, firstSeenAgeS: 4, distanceM: 17.4, reports: 4,
                serviceIds: [], info: nil), index: 1, count: 2, column: column)
        }
        .padding(12)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(Color(white: 0.45))
    }
}

#Preview("RC-35 tablet landscape") {
    BtrxRc35ChromePreview(wide: true).frame(width: 1280, height: 800)
}

#Preview("RC-35 phone portrait") {
    BtrxRc35ChromePreview(wide: false).frame(width: 412, height: 915)
}
