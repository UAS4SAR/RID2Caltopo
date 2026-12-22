import XCTest
@testable import R2CCore

/// Build 0x011D sets IMUCAL_F_NO_COMPASS (0x80) in the HEALTH / IMU_CAL_ACK flags when the
/// Drone Pod's IMU has no compass (a BMI160).
final class BtrxNoCompassFlagTests: XCTestCase {
    typealias P = BtrxProtocol
    typealias Model = BtrxDeskPodModel

    final class FakeSender: BtrxFrameSender {
        var isReady = true
        var seq = 0
        var sent: [(UInt32, [UInt8], Int)] = []
        func nextSeq() -> Int { seq += 1; return seq }
        func sendFrame(to: UInt32, frame: [UInt8], channel: Int) { sent.append((to, frame, channel)) }
    }

    var now: Int64 = 100_000
    var model: Model!
    var sender: FakeSender!
    let desk: UInt32 = 0x66C8_42CA
    let pod: UInt32 = 0x0189_68BE
    let pairedPodId: UInt32 = 0x45D3_5AF0
    var deskSeq = 0
    var podSeq = 0

    override func setUp() {
        super.setUp()
        model = Model(log: BtrxTestLogger(), clock: { [unowned self] in self.now }, onPaired: { _ in }, onForgotten: {})
        let sender = FakeSender()
        self.sender = sender
        model.attach(sender)
        model.onConfigured(localNode: desk)
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .ready))
        BtrxReadinessFlightFeed.publish(BtrxReadinessFlight(yawAgeS: 1, hasDesignator: true, liveStreams: 1, airborne: true))
    }

    override func tearDown() {
        BtrxReadinessFlightFeed.publish(BtrxReadinessFlight())
        super.tearDown()
    }

    func meta(_ from: UInt32, backlog: Bool = false) -> BtrxRadioMeta {
        BtrxRadioMeta(fromNode: from, toNode: from == desk ? desk : 0xFFFF_FFFF, rxRssi: -45, rxSnr: 9.5, arrivalMs: now, backlog: backlog)
    }

    var paired: [Model.PairedPod] = []
    func send(_ type: Int, _ payload: [UInt8], from: UInt32, podId: UInt32 = 0) {
        podSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(type, seq: podSeq, podId: podId, payload: payload)), meta: meta(from))
    }
    func deskPair(_ open: Int, seconds: Int = 60, backlog: Bool = false, seq: Int? = nil, source: Int = 1) {
        let s: Int
        if let seq { s = seq } else { deskSeq += 1; s = deskSeq }
        let frame = try! P.decodeFrame(P.encodeFrame(P.DESK_PAIR, seq: s, payload: [UInt8(open), UInt8(source), UInt8(seconds & 0xFF), UInt8(seconds >> 8)]))
        model.onFrame(frame, meta: meta(desk, backlog: backlog))
    }

    func pairReq(nonce: String = "570b73e9475dfe3f", from: UInt32? = nil, backlog: Bool = false, imuOk: UInt8 = 1, devB: UInt32 = 0x351C_2971) {
        var p = [UInt8](repeating: 0, count: 27)
        P.putU32(&p, 4, 0x4C8C_125B); P.putU32(&p, 8, devB)
        p[13] = 1; p[15] = 1
        p[16] = imuOk; p[17] = 2; p[18] = devB == 0 ? 0 : 1
        p.replaceSubrange(19..<27, with: P.fromHex(nonce))
        podSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.PAIR_REQ, seq: podSeq, payload: p)), meta: meta(from ?? pod, backlog: backlog))
    }

    func pairAck(_ a: UInt8 = 1, _ b: UInt8 = 1, from: UInt32? = nil) {
        podSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.PAIR_ACK, seq: podSeq, flags: P.F_IS_ACK, payload: [a, b, 0, 0])), meta: meta(from ?? pod))
    }

    func keyAck(status: Int = P.KEY_ACK_INSTALLED, keyId: UInt32 = 0xA1B2_C3D4, channel: Int = 1, from: UInt32? = nil, podId: UInt32 = 0, backlog: Bool = false) {
        var p = [UInt8](repeating: 0, count: P.KEY_ACK_LEN)
        p[0] = UInt8(status)
        P.putU32(&p, 1, keyId)
        p[5] = UInt8(channel)
        let who = from ?? pod
        let seq: Int
        if who == desk { deskSeq += 1; seq = deskSeq } else { podSeq += 1; seq = podSeq }
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.KEY_ACK, seq: seq, podId: podId, payload: p)), meta: meta(who, backlog: backlog))
    }

    func installCommitted() {
        let sent = sender.sent
        let callbacks = paired.count
        model.startPairing()
        deskPair(1)
        pairReq()
        model.confirmPod()
        pairAck()
        keyAck()
        deskPair(0)
        model.clearPairingResult()
        sender.sent = sent
        if paired.count > callbacks { paired.removeLast(paired.count - callbacks) }
        XCTAssertEqual(model.snapshot().pairedPod?.podId, pairedPodId)
    }

    var airborne = true

    func publishAirborne(_ v: Bool) {
        airborne = v
        BtrxReadinessFlightFeed.publish(BtrxReadinessFlight(yawAgeS: 1, hasDesignator: true, liveStreams: 1, airborne: v))
    }

    /// 63-byte HEALTH, build 0x011D, calibration tail cal=0xF7 hdg_q=3, with the given tail flags.
    func health(tailFlags: UInt8) {
        var h = P.fromHex("640000000f01020201000001000100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003f73d03")
        h[4] = 0x1D; h[5] = 0x01
        h[61] = tailFlags
        send(P.HEALTH, h, from: pod, podId: pairedPodId)
    }

    /// SRC_REPORT with attitude ok and IMU calibrated, so the mount check passes and reports arrive.
    func steer() {
        podSeq += 1
        let payload = BtrxRc37Fixtures.srcReport(rseq: podSeq & 0xFF, tMs: now, srcId: 0xBEEF, port: -61, stbd: -70, flags: 0x03)
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.SRC_REPORT, seq: podSeq, podId: pairedPodId, payload: payload)), meta: meta(pod))
    }

    func advance(_ ms: Int64) { now += ms; model.tick() }

    func check(_ id: String) -> String? {
        model.snapshot().readiness.checks.first { $0.id == id }?.result
    }

    func runBmi160(airborne: Bool) {
        publishAirborne(airborne)
        installCommitted()
        for _ in 0..<5 {
            // Mount calibrated (0x01) + imu ok (0x04) + NO_COMPASS (0x80); COMPASS_SAVED clear.
            health(tailFlags: 0x85)
            steer()
            advance(1_000)
        }
        let imu = BtrxImuCal()
        imu.onHealth(P.HealthImuCal(cal: 0xF7, flags: 0x85, hdgQ: 3), nowMs: now)
        XCTAssertFalse(imu.sawBno055(), "NO_COMPASS means the pod is not a BNO055")
        XCTAssertEqual(check("imu_compass"), "unknown")
        XCTAssertEqual(check("imu_compass_live"), "unknown")
        let r = model.snapshot().readiness
        XCTAssertEqual(r.badge, "BTRX ready")
        XCTAssertFalse((r.fails + r.advisories).contains { $0.short.contains("compass") })
    }

    func testBmi160NoCompassHealthAirborne() { runBmi160(airborne: true) }
    func testBmi160NoCompassHealthOnGround() { runBmi160(airborne: false) }

    func testRealBno055WithoutSavedCompassStillFailsCompassNotCalibrated() {
        publishAirborne(false)
        installCommitted()
        for _ in 0..<5 {
            // Mount calibrated + imu ok, bit 7 clear, COMPASS_SAVED clear: a BNO055 needing Part B.
            health(tailFlags: 0x05)
            steer()
            advance(1_000)
        }
        let imu = BtrxImuCal()
        imu.onHealth(P.HealthImuCal(cal: 0xF7, flags: 0x05, hdgQ: 3), nowMs: now)
        XCTAssertTrue(imu.sawBno055())
        XCTAssertEqual(check("imu_compass"), "fail")
        XCTAssertTrue(model.snapshot().readiness.fails.contains { $0.id == "imu_compass" && $0.short == "compass not calibrated" })
    }

    func testNoCompassAckClearsBno055AndLaterTailWithoutItSetsItAgain() {
        let imu = BtrxImuCal()
        imu.onHealth(P.HealthImuCal(cal: 0xF7, flags: 0x05, hdgQ: 3), nowMs: 1_000)
        XCTAssertTrue(imu.sawBno055())
        imu.onHealth(P.HealthImuCal(cal: 0xF7, flags: 0x85, hdgQ: 0), nowMs: 2_000)
        XCTAssertFalse(imu.sawBno055())
        let ack = BtrxProtocol.ImuCalAck(op: 3, tag: 1, status: 0, flags: 0x85, rollX2: 0, pitchX2: 0, tiltX2: 0, face: 0,
                                         yPoints: 0, gyroBiasX10: [0, 0, 0], cal: 0xF7, hdgQ: 0, refUt: 0)
        imu.onHealth(P.HealthImuCal(cal: 0xF7, flags: 0x05, hdgQ: 3), nowMs: 3_000)
        XCTAssertTrue(imu.sawBno055())
        imu.onAck(ack, nowMs: 4_000)
        XCTAssertFalse(imu.sawBno055(), "an extended ack with NO_COMPASS clears BNO055")
        XCTAssertEqual(P.imuCalFlagNames(0x85), "calibrated,imu,no-compass")
    }
}
