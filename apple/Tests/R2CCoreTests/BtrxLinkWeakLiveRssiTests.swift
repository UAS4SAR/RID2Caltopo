import XCTest
@testable import R2CCore

/// link_weak follows live LoRa readings on paired Drone Pod frames, not only Desk Pod HEALTH.
final class BtrxLinkWeakLiveRssiTests: XCTestCase {
    typealias P = BtrxProtocol
    var now: Int64 = 100_000
    var model: BtrxDeskPodModel!
    let desk: UInt32 = 0x66C8_42CA
    let pod: UInt32 = 0x0189_68BE
    let podId: UInt32 = 0x45D3_5AF0
    var seq = 0

    override func setUp() {
        super.setUp()
        model = BtrxDeskPodModel(log: BtrxTestLogger(), clock: { [unowned self] in self.now })
        model.attach(sender)
        model.onConfigured(localNode: desk)
        ready()
        installCommitted()
    }

    // Pairing helpers copied from BtrxDeskPodModelTests.
    let sender = BtrxDeskPodModelTests.FakeSender()
    var deskSeq = 0
    var podSeq = 0

    func meta(_ from: UInt32, backlog: Bool = false) -> BtrxRadioMeta {
        BtrxRadioMeta(fromNode: from, toNode: from == desk ? desk : 0xFFFF_FFFF, rxRssi: -45, rxSnr: 9.5, arrivalMs: now, backlog: backlog)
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

    func ready() { model.setLink(BtrxDeskPodModel.LinkStatus(kind: .bluetooth, phase: .ready)) }

    func installCommitted() {
        model.startPairing()
        deskPair(1)
        pairReq()
        model.confirmPod()
        pairAck()
        keyAck()
        deskPair(0)
        model.clearPairingResult()
    }

    func meta(_ from: UInt32) -> BtrxRadioMeta {
        BtrxRadioMeta(fromNode: from, toNode: from == desk ? desk : 0xFFFF_FFFF, rxRssi: -45, rxSnr: 9.5, arrivalMs: now, backlog: false)
    }

    func weak() -> String {
        return model.snapshot().readiness.checks.first { $0.id == "link_weak" }?.result ?? "missing"
    }

    func deskHealth(_ rssi: Int, _ snr: Int, backlog: Bool = false) {
        var p = [UInt8](repeating: 0, count: 34)
        P.putU32(&p, 0, 3600); p[4] = 0x1D; p[5] = 0x01; p[6] = 3
        p[19] = UInt8(bitPattern: Int8(rssi)); p[20] = UInt8(bitPattern: Int8(snr))
        seq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: seq, payload: p)),
                      meta: BtrxRadioMeta(fromNode: desk, toNode: desk, rxRssi: 0, rxSnr: 0, arrivalMs: now, backlog: backlog))
    }

    func podReport(_ rssi: Int, _ snr: Float, backlog: Bool = false, from: UInt32? = nil) {
        seq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.SRC_REPORT, seq: seq, podId: 0, payload: [UInt8](repeating: 0, count: 14))),
                      meta: BtrxRadioMeta(fromNode: from ?? pod, toNode: 0xFFFF_FFFF, rxRssi: rssi, rxSnr: snr, arrivalMs: now, backlog: backlog))
    }

    func testLivePairedPodPacketClearsWeakDeskHealthAtOnce() {
        deskHealth(-112, -5)
        XCTAssertEqual("fail", weak())
        now += 2_000
        podReport(-90, 11)
        XCTAssertEqual("pass", weak())
    }

    func testLiveWeakPairedPodPacketFailsAtOnce() {
        deskHealth(-90, 11)
        XCTAssertEqual("pass", weak())
        now += 2_000
        podReport(-111, 3)
        XCTAssertEqual("fail", weak())
        now += 500
        podReport(-95, -2) // SNR <= 0 is weak too
        XCTAssertEqual("fail", weak())
    }

    func testBacklogOrNoRssiPacketsDoNotChangeLinkWeak() {
        deskHealth(-112, -5)
        XCTAssertEqual("fail", weak())
        now += 1_000
        podReport(-90, 11, backlog: true)
        XCTAssertEqual("fail", weak())
        podReport(0, 0) // not heard over LoRa: no reading
        XCTAssertEqual("fail", weak())
        podReport(-80, 12, from: 0x4A5C_BDB0) // another pod
        XCTAssertEqual("fail", weak())
        deskHealth(-80, 12, backlog: true)
        XCTAssertEqual("fail", weak())
    }

    func testBacklogOrNoRssiPacketsDoNotTriggerLinkWeak() {
        deskHealth(-90, 11)
        XCTAssertEqual("pass", weak())
        podReport(-115, -6, backlog: true)
        XCTAssertEqual("pass", weak())
        podReport(0, 0)
        XCTAssertEqual("pass", weak())
        podReport(-115, -6, from: 0x4A5C_BDB0)
        XCTAssertEqual("pass", weak())
    }
}
