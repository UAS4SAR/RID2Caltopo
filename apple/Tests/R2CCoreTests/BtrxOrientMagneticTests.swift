import XCTest
@testable import R2CCore

/// Build 0x011C on a BMI160 sends empty ORIENT frames (flags 0x00). Only an ORIENT with
/// ORI_F_MAGNETIC marks the pod as a BNO055 and feeds live compass trust.
final class BtrxOrientMagneticTests: XCTestCase {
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

    /// 63-byte HEALTH from the pod with build 0x011C and a calibration tail whose bit 4 (compass saved) is set.
    func healthCompassSaved() {
        var h = P.fromHex("640000000f01020201000001000100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003f73d03")
        h[4] = 0x1C; h[5] = 0x01
        h[61] |= 0x10
        send(P.HEALTH, h, from: pod, podId: pairedPodId)
    }

    func orient(flags: UInt8, cal: UInt8, magUt: UInt8, headingNone: Bool) {
        var o = [UInt8](repeating: 0, count: 17)
        o[4] = flags; o[5] = cal; o[6] = magUt
        if headingNone { o[7] = 0xFF; o[8] = 0xFF }
        send(P.ORIENT, o, from: pod, podId: pairedPodId)
    }

    func advance(_ ms: Int64) { now += ms; model.tick() }

    func check(_ id: String) -> String? {
        model.snapshot().readiness.checks.first { $0.id == id }?.result
    }

    func testBmi160EmptyOrientDoesNotMarkBno055OrDisturbCompass() {
        installCommitted()
        for _ in 0..<15 {
            healthCompassSaved()
            podSeq += 1
            let steer = BtrxRc37Fixtures.srcReport(rseq: podSeq & 0xFF, tMs: now, srcId: 0xBEEF, port: -61, stbd: -70, flags: 0x03)
            model.onFrame(try! P.decodeFrame(P.encodeFrame(P.SRC_REPORT, seq: podSeq, podId: pairedPodId, payload: steer)), meta: meta(pod))
            orient(flags: 0x00, cal: 0, magUt: 0, headingNone: true)
            advance(1_000)
        }
        let imu = BtrxImuCal()
        imu.onOrient(P.Orient(tMs: 0, flags: 0, cal: 0, magUt: 0, headingX10: nil, q: [0, 0, 0, 0]), nowMs: now)
        XCTAssertFalse(imu.sawBno055(), "an empty ORIENT is not BNO055 evidence")
        // A HEALTH calibration tail still marks the pod as a BNO055, so imu_compass follows compassSaved.
        XCTAssertEqual(check("imu_compass"), "pass")
        XCTAssertNotEqual(check("imu_compass_live"), "advisory")
        let r = model.snapshot().readiness
        XCTAssertFalse(r.advisories.contains { $0.short == "compass disturbed" })
        XCTAssertNotEqual(r.badge, "BTRX: compass disturbed")
    }

    func testRealBno055DisturbedOrientStillAdvisesCompassDisturbed() {
        installCommitted()
        // Magnetic, fusion ok, magnetometer not calibrated: a disturbed BNO055.
        for _ in 0..<15 {
            healthCompassSaved()
            podSeq += 1
            let steer = BtrxRc37Fixtures.srcReport(rseq: podSeq & 0xFF, tMs: now, srcId: 0xBEEF, port: -61, stbd: -70, flags: 0x03)
            model.onFrame(try! P.decodeFrame(P.encodeFrame(P.SRC_REPORT, seq: podSeq, podId: pairedPodId, payload: steer)), meta: meta(pod))
            orient(flags: UInt8(P.ORI_F_OK | P.ORI_F_MAGNETIC), cal: 0xC0, magUt: 90, headingNone: false)
            advance(1_000)
        }
        let imu = BtrxImuCal()
        imu.onOrient(P.Orient(tMs: 0, flags: P.ORI_F_MAGNETIC, cal: 0, magUt: 40, headingX10: nil, q: []), nowMs: now)
        XCTAssertTrue(imu.sawBno055())
        XCTAssertEqual(check("imu_compass_live"), "advisory")
        XCTAssertEqual(model.snapshot().readiness.badge, "BTRX: compass disturbed")
    }

    func testEmptyOrientAfterBno055SeenKeepsBno055AndDoesNotFeedTrust() {
        let imu = BtrxImuCal()
        imu.onOrient(P.Orient(tMs: 0, flags: P.ORI_F_MAGNETIC | P.ORI_F_OK, cal: 0xFF, magUt: 40, headingX10: nil, q: []), nowMs: 1_000)
        XCTAssertTrue(imu.sawBno055())
        // A BNO055 fusion read failure sends flags 0x00; sawBno stays set.
        imu.onOrient(P.Orient(tMs: 0, flags: 0, cal: 0, magUt: 0, headingX10: nil, q: [0, 0, 0, 0]), nowMs: 2_000)
        XCTAssertTrue(imu.sawBno055(), "sawBno stays set once a magnetic ORIENT was seen")
    }
}
