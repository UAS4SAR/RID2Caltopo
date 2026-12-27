import XCTest
@testable import R2CCore

/// RC-38: stale Drone Pod build, the sticky too-old latches, and the scan gate.
final class BtrxRc38Tests: XCTestCase {
    typealias P = BtrxProtocol
    typealias Model = BtrxDeskPodModel

    private let oldKnown = "Drone Pod firmware too old (build 0x010F). This app needs build 0x0111 or later."
    private let oldNull = "Drone Pod firmware too old (older than build 0x0111). This app needs build 0x0111 or later."

    // MARK: BtrxPodBuild

    func testR4_1_freshInstall() {
        let build = BtrxPodBuild()
        XCTAssertEqual(build.status(nowMs: 0), .UNKNOWN)
        XCTAssertFalse(build.tooOld(nowMs: 0))
        XCTAssertTrue(build.waiting(nowMs: 0))
    }

    func testR4_2_oldHealthStaleAfter151s() {
        var build = BtrxPodBuild()
        build.onHealth(build: 0x010F, nowMs: 1_000)
        XCTAssertEqual(build.status(nowMs: 1_000), .OLD(build: 0x010F))
        XCTAssertTrue(build.tooOld(nowMs: 1_000))
        XCTAssertEqual(build.status(nowMs: 1_000 + BtrxPodBuild.FRESH_MS), .OLD(build: 0x010F))
        XCTAssertEqual(build.status(nowMs: 1_000 + 151_000), .UNKNOWN)
        XCTAssertFalse(build.tooOld(nowMs: 1_000 + 151_000))
        XCTAssertTrue(build.waiting(nowMs: 1_000 + 151_000))
    }

    func testR4_3_resetClearsOld() {
        var build = BtrxPodBuild()
        build.onHealth(build: 0x010F, nowMs: 1_000)
        build.reset()
        XCTAssertEqual(build.status(nowMs: 1_000), .UNKNOWN)
        XCTAssertFalse(build.tooOld(nowMs: 1_000))
    }

    func testR4_4_srcReportOrHealthClearsOld() {
        var health = BtrxPodBuild()
        health.onHealth(build: 0x010F, nowMs: 1_000)
        health.onHealth(build: 0x0111, nowMs: 2_000)
        XCTAssertEqual(health.status(nowMs: 2_000), .OK(build: 0x0111))
        XCTAssertFalse(health.tooOld(nowMs: 2_000))

        var report = BtrxPodBuild()
        report.onHealth(build: 0x010F, nowMs: 1_000)
        report.onSrcReportOrNewSignal(nowMs: 2_000)
        XCTAssertEqual(report.status(nowMs: 2_000), .OK(build: 0x010F))
        XCTAssertFalse(report.tooOld(nowMs: 2_000))
    }

    func testR4_5_retiredSteerThenSrcReport() {
        var build = BtrxPodBuild()
        build.onRetired(type: P.DETECT, nowMs: 1_000)
        XCTAssertEqual(build.status(nowMs: 1_000), .UNKNOWN, "DETECT does not mark the pod old")
        build.onRetired(type: P.STEER, nowMs: 1_000)
        XCTAssertEqual(build.status(nowMs: 1_000), .OLD(build: nil))
        XCTAssertEqual(BtrxPodBuild.oldText(nil), oldNull)
        build.onSrcReportOrNewSignal(nowMs: 2_000)
        XCTAssertEqual(build.status(nowMs: 2_000), .OK(build: nil))
        build.onHealth(build: 0x0111, nowMs: 3_000)
        build.onRetired(type: P.DETECT2, nowMs: 3_000)
        XCTAssertEqual(build.status(nowMs: 3_000), .OK(build: 0x0111), "a retired frame does not override fresh OK")
    }

    // MARK: model and layer

    func testR4_6_deskHealthDoesNotChangePairedStatus() {
        let rig = Rig()
        rig.pair()
        rig.ready()
        rig.podHealth(0x010F)
        XCTAssertEqual(rig.model.snapshot().podBuild, .OLD(build: 0x010F))
        rig.model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .retryWait))
        rig.ready()
        rig.deskHealth(0x0111)
        let s = rig.model.snapshot()
        XCTAssertEqual(s.podBuild, .UNKNOWN)
        XCTAssertFalse(s.podBuildTooOld)
        XCTAssertEqual(s.dronePodHealth?.health.buildHash, 0x010F, "the stale pod HEALTH is still stored")
        XCTAssertEqual(s.role?.buildHash, nil, "the Desk Pod HEALTH is not the Drone Pod build")
    }

    func testR4_7_staleBuildAfterReconnectIsNotTooOld() {
        let rig = Rig()
        rig.pair()
        rig.ready()
        rig.podHealth(0x010F)
        rig.model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .retryWait))
        rig.ready()
        rig.deskHealth(0x0111)
        let s = rig.model.snapshot()
        let firmware = s.readiness.checks.first { $0.id == "firmware" }
        XCTAssertEqual(firmware?.result, "unknown")
        XCTAssertFalse(s.readiness.fails.contains { $0.id == "firmware" })
        XCTAssertFalse(s.podBuildTooOld)
        let gates = BtrxUiGates.evaluate(paired: true, linkReady: true, droneBuild: s.gateDroneBuild,
                                         view: s.imuCal ?? BtrxImuCal().view(nowMs: rig.now), firmwareTooOld: s.podBuildTooOld)
        XCTAssertFalse(gates.values.contains { $0.reason == BtrxDeskPodText.uiFirmwareOld })
        XCTAssertEqual(s.scanGate.state, .WAITING)
        XCTAssertEqual(s.scanGate.hint, BtrxPodBuild.WAITING_FOR_POD)
        XCTAssertTrue(rig.log.debugs.contains("BBUI scan_gate state=WAITING build=none reason=Waiting for Drone Pod"))
        XCTAssertTrue(BtrxDeskPodText.healthLines(s).contains(BtrxPodBuild.WAITING_FOR_POD))
        XCTAssertFalse(BtrxDeskPodText.healthLines(s).contains { $0.contains("too old") })
    }

    func testR4_8_srcReportWithoutHealthPassesLink() throws {
        let rig = Rig()
        rig.pair()
        rig.ready()
        rig.model.enginePicksTarget = true
        BtrxListenSession.shared.setUserMode(.scan)
        defer { BtrxListenSession.shared.setUserMode(.scan) }
        let clock = LayerClock()
        let layer = makeLayer(clock)
        var samples = 0
        layer.onSrcSample = { sample, report, arrival in
            samples += 1
            rig.model.onSrcSample(sample, report, arrivalMs: arrival)
        }
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(), trace: false, linkUp: true))
        layer.onFrame(layerFrame(P.NEW_SIGNAL, BtrxRc37Fixtures.newSignalShort(srcId: 0x0202, mac: [6, 5, 4, 3, 2, 1])),
                      meta: layerMeta(clock), fromPairedPod: true, fromDeskPod: false)
        var snaps: [BtrxBearingSnapshot] = []
        layer.onSnapshot = { if let s = $0 { snaps.append(s) } }
        layer.steeringDesignator = "pod"
        for step in 0..<80 {
            let wall = LayerClock.wallBaseMs + clock.us / 1000
            rig.now = wall
            layer.onYaw(designator: "pod", yawTrueDeg: 90, decodedAtWallMs: wall)
            if step % 5 == 0 {
                layer.noteAgl(designator: "pod", aglM: 0)
                layer.onPosition(designator: "pod", lat: 39.15, lon: -121.13, fixWallMs: wall)
                let payload = BtrxRc37Fixtures.srcReport(rseq: step + 1, tMs: clock.us / 1000 - 5_000, srcId: 0x0202,
                                                         port: -60, stbd: -68, flags: P.srcFAttOk | P.srcFImuCal)
                let frame = layerFrame(P.SRC_REPORT, payload)
                layer.onFrame(frame, meta: layerMeta(clock), fromPairedPod: true, fromDeskPod: false)
                rig.model.onFrame(frame, meta: rig.meta(rig.pod))
            }
            layer.tick { _, _ in false }
            clock.us += 200_000
        }
        layer.stop()
        let s = rig.model.snapshot()
        XCTAssertEqual(s.podBuild, .OK(build: nil))
        XCTAssertGreaterThan(samples, 0)
        XCTAssertFalse(snaps.isEmpty)
        XCTAssertGreaterThan(try XCTUnwrap(snaps.last).sources.count, 0)
        func result(_ id: String) -> String? { s.readiness.checks.first { $0.id == id }?.result }
        XCTAssertEqual(result("link"), "pass")
        XCTAssertEqual(result("imu_ok"), "unknown")
        XCTAssertEqual(result("imu_mount"), "pass")
        XCTAssertEqual(result("imu_roll"), "pass")
        XCTAssertLessThanOrEqual(s.podAttitudeAgeS ?? 99, Int(BtrxReadiness.steerFreshS))
    }

    func testR4_9_layerProcessesReportsAfterOldHealth() {
        let clock = LayerClock()
        var lines: [String] = []
        let layer = withUnsafeMutablePointer(to: &lines) { makeLayer(clock, lines: $0) }
        var samples = 0
        layer.onSrcSample = { _, _, _ in samples += 1 }
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(), trace: false, linkUp: true))
        BtrxListenSession.shared.setUserMode(.scan)
        layer.onFrame(layerFrame(P.HEALTH, healthPayload(0x010F)), meta: layerMeta(clock), fromPairedPod: true, fromDeskPod: false)
        XCTAssertTrue(layer.firmwareTooOld)
        layer.onFrame(layerFrame(P.HEALTH, healthPayload(0x0111)), meta: layerMeta(clock), fromPairedPod: true, fromDeskPod: false)
        XCTAssertFalse(layer.firmwareTooOld)
        layer.onFrame(layerFrame(P.NEW_SIGNAL, BtrxRc37Fixtures.newSignalShort(srcId: 0x0101)),
                      meta: layerMeta(clock), fromPairedPod: true, fromDeskPod: false)
        let payload = BtrxRc37Fixtures.srcReport(rseq: 1, tMs: 20_000, srcId: 0x0101, port: -60, stbd: -68, flags: P.srcFAttOk | P.srcFImuCal)
        layer.onFrame(layerFrame(P.SRC_REPORT, payload), meta: layerMeta(clock), fromPairedPod: true, fromDeskPod: false)
        XCTAssertTrue(lines.contains { $0.hasPrefix("NEW_SIGNAL ") })
        XCTAssertEqual(samples, 1)
        XCTAssertTrue(layer.sawSrcReport)
        XCTAssertFalse(layer.firmwareTooOld)
        layer.stop()
    }

    func testR4_10_readinessFirmwareAndChip() {
        func input(_ status: BtrxPodBuild.Status, steer: Double?) -> BtrxReadiness.Input {
            var i = BtrxReadiness.Input()
            i.deskReady = true
            i.paired = true
            i.pairedAgeMs = 30_000
            i.podBuild = status
            switch status {
            case .OK(let build), .OLD(let build): i.droneBuild = build
            case .UNKNOWN: i.droneBuild = nil
            }
            i.deskBuild = 0x0111
            i.steerAgeS = steer
            i.steerImuOk = true
            i.steerImuCal = true
            i.mountCalibrated = true
            i.compassSaved = true
            i.hasBno055 = true
            i.yawAgeS = 1
            i.hasDesignator = true
            i.liveStreams = 1
            i.activeScanRequested = true
            i.healthScanMode = .ACTIVE
            i.scanAckedActive = true
            i.deskLoraRssi = -80
            i.deskLoraSnr = 5
            i.bLinkAgeS = 1
            i.droneHealthAgeS = 1
            i.healthImuOk = true
            return i
        }
        let unknown = BtrxReadiness.evaluate(input(.UNKNOWN, steer: nil))
        XCTAssertEqual(unknown.checks.first { $0.id == "firmware" }?.result, "unknown")
        XCTAssertNil(unknown.fails.first { $0.id == "firmware" })
        let active = BtrxMapStatus.Status(text: BtrxMapStatus.active, active: true)
        let unknownChip = BtrxReadiness.chip(existing: active, report: unknown)
        XCTAssertEqual(unknownChip?.text, BtrxMapStatus.activeNoReports)
        XCTAssertFalse(unknownChip?.text.contains("Pod firmware too old") ?? true)

        let old = BtrxReadiness.evaluate(input(.OLD(build: 0x010F), steer: 1))
        XCTAssertEqual(old.fails.first { $0.id == "firmware" }?.text, oldKnown)
        let oldChip = BtrxReadiness.chip(existing: BtrxMapStatus.Status(text: BtrxMapStatus.active, active: true), report: old)
        XCTAssertTrue(oldChip?.text.contains("Pod firmware too old") ?? false)

        let older = BtrxReadiness.evaluate(input(.OLD(build: nil), steer: 1))
        XCTAssertEqual(older.fails.first { $0.id == "firmware" }?.text, oldNull)

        let ok = BtrxReadiness.evaluate(input(.OK(build: 0x0111), steer: 1))
        XCTAssertEqual(ok.checks.first { $0.id == "firmware" }?.result, "pass")
        XCTAssertNil(ok.fails.first { $0.id == "firmware_old" })
    }

    func testR4_11_scanGateStatesAndToggle() {
        let cases: [(Bool, Bool, BtrxPodBuild.Status, Bool, BtrxScanGate.State, String?)] = [
            (false, true, .OK(build: 0x0111), true, .DESK_NOT_CONNECTED, BtrxScanGate.deskNotConnected),
            (true, false, .UNKNOWN, false, .NO_POD, BtrxScanGate.noPod),
            (true, true, .OLD(build: 0x010F), true, .POD_TOO_OLD, oldKnown),
            (true, true, .OLD(build: nil), false, .POD_TOO_OLD, oldNull),
            (true, true, .UNKNOWN, false, .WAITING, BtrxPodBuild.WAITING_FOR_POD),
            (true, true, .OK(build: 0x0111), false, .WAITING, BtrxPodBuild.WAITING_FOR_POD),
            (true, true, .OK(build: 0x0111), true, .READY, nil),
        ]
        for row in cases {
            let gate = BtrxScanGate.evaluate(deskReady: row.0, paired: row.1, status: row.2, podReporting: row.3)
            XCTAssertEqual(gate.state, row.4)
            XCTAssertEqual(gate.hint, row.5)
            XCTAssertTrue(gate.enabled)
        }
        let rig = Rig()
        XCTAssertNotEqual(rig.model.snapshot().scanGate.state, .READY)
        rig.model.setListenMode(.scan)
        XCTAssertEqual(rig.model.listenMode, .scan)
        rig.model.setListenMode(.ignore)
        XCTAssertEqual(rig.model.listenMode, .ignore)
        let blocked = BtrxScanGate.evaluate(deskReady: false, paired: false, status: .OLD(build: nil), podReporting: false)
        XCTAssertNotEqual(blocked.state, .READY)
        XCTAssertTrue(blocked.enabled)
        rig.model.setListenMode(.scan)
        XCTAssertEqual(rig.model.listenMode, .scan)
    }

    func testR4_12_statusSheetRow() {
        let waiting = BtrxScanGate.evaluate(deskReady: true, paired: true, status: .UNKNOWN, podReporting: false)
        let row = BtrxScanGate.sheetRow(mode: .ignore, gate: waiting)
        XCTAssertEqual(row.title, "New signals: Mute / Scan")
        XCTAssertEqual(row.mode, "Muted")
        XCTAssertEqual(row.switchLabel, "Scan")
        XCTAssertEqual(row.hint, BtrxPodBuild.WAITING_FOR_POD)
        let ready = BtrxScanGate.evaluate(deskReady: true, paired: true, status: .OK(build: 0x0111), podReporting: true)
        let clear = BtrxScanGate.sheetRow(mode: .scan, gate: ready)
        XCTAssertEqual(clear.mode, "Scan")
        XCTAssertEqual(clear.switchLabel, "Mute")
        XCTAssertNil(clear.hint)
        let line = BtrxScanGate.logLine(state: .WAITING, status: .UNKNOWN, hint: BtrxPodBuild.WAITING_FOR_POD)
        XCTAssertEqual(line, "BBUI scan_gate state=WAITING build=none reason=Waiting for Drone Pod")
        let oldLine = BtrxScanGate.logLine(state: .POD_TOO_OLD, status: .OLD(build: 0x010F), hint: oldKnown)
        XCTAssertEqual(oldLine, "BBUI scan_gate state=POD_TOO_OLD build=0x010f reason=\(oldKnown)")
        let okLine = BtrxScanGate.logLine(state: .READY, status: .OK(build: 0x0111), hint: nil)
        XCTAssertEqual(okLine, "BBUI scan_gate state=READY build=0x0111 reason=-")
    }

    // MARK: harness

    private func healthPayload(_ build: Int) -> [UInt8] {
        var p = [UInt8](repeating: 0, count: 44)
        P.putU32(&p, 0, 11)
        p[4] = UInt8(build & 0xFF)
        p[5] = UInt8((build >> 8) & 0xFF)
        p[6] = UInt8(P.roleStarboard)
        p[13] = 1
        return p
    }

    private func layerFrame(_ type: Int, _ payload: [UInt8]) -> P.Frame {
        P.Frame(version: 1, type: type, seq: 1, podId: 0, flags: 0, payload: payload)
    }

    private func layerMeta(_ clock: LayerClock) -> BtrxRadioMeta {
        BtrxRadioMeta(fromNode: 2, toNode: 1, rxRssi: -60, rxSnr: 8, arrivalMs: LayerClock.wallBaseMs + clock.us / 1000, backlog: false)
    }

    private func makeLayer(_ clock: LayerClock, lines: UnsafeMutablePointer<[String]>? = nil) -> BtrxBearingLayer {
        BtrxBearingLayer(monoUs: { clock.us }, wallMs: { LayerClock.wallBaseMs + clock.us / 1000 },
                         log: { lines?.pointee.append($0) }, debugLog: { lines?.pointee.append($0) },
                         incidentKey: { [UInt8](repeating: 7, count: 16) })
    }
}

private final class LayerClock: @unchecked Sendable {
    static let wallBaseMs: Int64 = 1_790_000_000_000
    var us: Int64 = 100_000_000
}

/// A paired Desk Pod link the RC-38 model tests can drive without the radio.
private final class Rig {
    typealias P = BtrxProtocol
    typealias Model = BtrxDeskPodModel

    final class Sender: BtrxFrameSender {
        var isReady = true
        var seq = 0
        var sent: [(UInt32, [UInt8], Int)] = []
        func nextSeq() -> Int { seq += 1; return seq }
        func sendFrame(to: UInt32, frame: [UInt8], channel: Int) { sent.append((to, frame, channel)) }
    }

    final class ClockBox { var now: Int64 = 1_700_000_000_000 }
    let log = BtrxTestLogger()
    let clock = ClockBox()
    var now: Int64 {
        get { clock.now }
        set { clock.now = newValue }
    }
    let desk: UInt32 = 0x66C8_42CA
    let pod: UInt32 = 0x0189_68BE
    let model: Model
    let sender = Sender()
    private var deskSeq = 0
    private var podSeq = 0

    init() {
        let clock = self.clock
        let log = self.log
        model = Model(log: log, clock: { clock.now })
        model.attach(sender)
        model.onConfigured(localNode: desk)
        sender.sent.removeAll()
    }

    func meta(_ from: UInt32) -> BtrxRadioMeta {
        BtrxRadioMeta(fromNode: from, toNode: 0xFFFF_FFFF, rxRssi: -45, rxSnr: 9, arrivalMs: now, backlog: false)
    }

    func ready() { model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .ready)) }

    func pair() {
        model.startPairing()
        deskPair(1)
        pairReq()
        model.confirmPod()
        pairAck()
        keyAck()
        deskPair(0)
        model.clearPairingResult()
    }

    func podHealth(_ build: Int) { health(from: pod, build: build, role: P.roleStarboard) }
    func deskHealth(_ build: Int) { health(from: desk, build: build, role: P.roleDeskPod) }

    private func health(from: UInt32, build: Int, role: Int) {
        var p = [UInt8](repeating: 0, count: 44)
        P.putU32(&p, 0, 91)
        p[4] = UInt8(build & 0xFF)
        p[5] = UInt8((build >> 8) & 0xFF)
        p[6] = UInt8(role)
        p[8] = 1
        p[13] = 1
        let seq: Int
        if from == desk { deskSeq += 1; seq = deskSeq } else { podSeq += 1; seq = podSeq }
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: seq, podId: 0, payload: p)), meta: meta(from))
    }

    private func deskPair(_ open: Int) {
        deskSeq += 1
        let frame = try! P.decodeFrame(P.encodeFrame(P.DESK_PAIR, seq: deskSeq, payload: [UInt8(open), 1, 60, 0]))
        model.onFrame(frame, meta: meta(desk))
    }

    private func pairReq() {
        var p = [UInt8](repeating: 0, count: 27)
        P.putU32(&p, 4, 0x4C8C_125B)
        P.putU32(&p, 8, 0x351C_2971)
        p[13] = 1; p[15] = 1; p[16] = 1; p[17] = 2; p[18] = 1
        p.replaceSubrange(19..<27, with: P.fromHex("570b73e9475dfe3f"))
        podSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.PAIR_REQ, seq: podSeq, payload: p)), meta: meta(pod))
    }

    private func pairAck() {
        podSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.PAIR_ACK, seq: podSeq, flags: P.F_IS_ACK, payload: [1, 1, 0, 0])), meta: meta(pod))
    }

    private func keyAck() {
        var p = [UInt8](repeating: 0, count: P.KEY_ACK_LEN)
        p[0] = UInt8(P.KEY_ACK_INSTALLED)
        P.putU32(&p, 1, 0xA1B2_C3D4)
        p[5] = 1
        podSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.KEY_ACK, seq: podSeq, payload: p)), meta: meta(pod))
    }
}
