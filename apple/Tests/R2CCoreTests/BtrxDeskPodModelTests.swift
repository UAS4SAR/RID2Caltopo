import XCTest
@testable import R2CCore

/// Swift copy of Android's BtrxDeskPodModelTest.kt: the desk window (backlog open=1 inside
/// its window, expired, open=0), the "Pair drone pod" flow and link health.
final class BtrxDeskPodModelTests: XCTestCase {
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
    let log = BtrxTestLogger()
    var paired: [Model.PairedPod] = []
    var forgotten = 0
    var model: Model!
    let sender = FakeSender()
    let desk: UInt32 = 0x66C8_42CA
    let pod: UInt32 = 0x0189_68BE
    var deskSeq = 0
    var podSeq = 0

    override func setUp() {
        super.setUp()
        model = Model(log: log, clock: { [unowned self] in self.now }, onPaired: { [unowned self] in self.paired.append($0) },
                      onForgotten: { [unowned self] in self.forgotten += 1 })
        model.attach(sender)
        model.onConfigured(localNode: desk)
        // onConfigured asks for POD_KEYS; that request has its own test.
        sender.sent.removeAll()
    }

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

    func advance(_ ms: Int64) { now += ms; model.tick() }
    var step: Model.PairStep { model.snapshot().pairing.step }
    func example(_ name: String) -> P.Frame { try! P.decodeFrame(BtrxProtocolTests.example(name)) }

    func testBacklogStarboardHealthKeepsPortBuildForTheFirmwareRow() {
        installCommitted()
        var payload = [UInt8](repeating: 0, count: 72)
        payload[4] = 0x19
        payload[5] = 0x01
        payload[29] = 1
        payload[70] = 0x18
        payload[71] = 0x01
        podSeq += 1
        let frame = try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: podSeq, podId: pairedPodId, payload: payload))
        model.onFrame(frame, meta: meta(pod, backlog: true))
        let s = model.snapshot()
        XCTAssertNil(s.dronePodHealth)
        XCTAssertNil(s.lastPacketRssi)
        XCTAssertEqual(0x0118, s.portBuild)
        XCTAssertEqual(1, s.starboardScanning)
        let rows = BtrxFirmwareOffer.rows(linkReady: true, pairingAccepted: true, portBuild: s.portBuild,
                                          starboardBuild: 0x0119, deskBuild: nil, bundledBuild: 0x011A)
        XCTAssertEqual(.port, rows.first?.node)
        XCTAssertTrue(rows.contains { $0.text.hasPrefix("Port firmware 0x0118") })
    }

    // MARK: the desk window

    func testBacklogOpenInsideItsWindowCounts() {
        deskPair(1, backlog: true)
        advance(5_000)
        model.startPairing()
        XCTAssertEqual(.waitNod, step)
        XCTAssertEqual(55, model.snapshot().pairing.windowSecondsLeft)
        XCTAssertTrue(model.snapshot().windowFromBacklog)
    }

    func testBacklogOpenFollowedByBacklogCloseIsClosed() {
        deskPair(1, backlog: true)
        deskPair(0, backlog: true)
        model.startPairing()
        XCTAssertEqual(.openWindow, step)
        XCTAssertFalse(model.snapshot().windowOpen)
    }

    func testExpiredWindowIsClosed() {
        deskPair(1, seconds: 60)
        advance(60_000)
        XCTAssertFalse(model.snapshot().windowOpen)
        model.startPairing()
        XCTAssertEqual(.openWindow, step)
    }

    func testRepeatOfTheSameOpenFrameDoesNotExtendTheWindow() {
        deskPair(1, seq: 40)
        advance(30_000)
        deskPair(1, seq: 40)
        XCTAssertEqual(30, model.snapshot().windowSecondsLeft)
        deskPair(1, seq: 41)
        XCTAssertEqual(60, model.snapshot().windowSecondsLeft)
    }

    func testSecondsZeroMeansSixty() {
        var w = BtrxDeskWindow()
        w.onDeskPair(seq: 1, P.DeskPair(open: 1, source: 1, secondsLeft: 0), arrivalMs: 0, backlog: false)
        XCTAssertEqual(60, w.secondsLeft(nowMs: 0))
        XCTAssertTrue(w.isOpen(nowMs: 59_999))
        XCTAssertFalse(w.isOpen(nowMs: 60_000))
        XCTAssertEqual(.expired, w.lastClose)
    }

    func testUnexpectedWindowSecondsAreHonoured() {
        // 0x010F: the Desk Pod may send a length other than 60, and may send a second
        // DESK_PAIR that extends the remaining time after it hears a PAIR_REQ.
        model.startPairing()
        deskPair(1, seconds: 90)
        XCTAssertEqual(step, .waitNod)
        advance(65_000)
        XCTAssertEqual(step, .waitNod)
        XCTAssertEqual(model.snapshot().pairing.windowSecondsLeft, 25)
        advance(25_000)
        XCTAssertEqual(step, .failed)
        XCTAssertEqual(model.snapshot().pairing.failedAt, .waitNod)
    }

    func testASecondDeskPairExtendsTheWaitNodWindow() {
        model.startPairing()
        deskPair(1, seconds: 60, seq: 10)
        advance(50_000)
        XCTAssertEqual(step, .waitNod)
        deskPair(1, seconds: 30, seq: 11)   // Desk Pod keeps at least 30 s after PAIR_REQ
        XCTAssertEqual(model.snapshot().windowSecondsLeft, 30)
        advance(20_000)
        XCTAssertEqual(step, .waitNod) // past the original 60 s
        advance(10_000)
        XCTAssertEqual(step, .failed)
        XCTAssertEqual(model.snapshot().pairing.failedAt, .waitNod)
    }

    // MARK: the pairing flow

    func testFullPairingFlowSendsPairConfirmWithANonZeroPodId() throws {
        model.startPairing()
        XCTAssertEqual(.openWindow, step)
        deskPair(1)
        XCTAssertEqual(.waitNod, step)
        pairReq()
        let s = model.snapshot().pairing
        XCTAssertEqual(.podFound, s.step)
        XCTAssertEqual(pod, s.candidate?.node)
        XCTAssertEqual(1, sender.sent.count)
        XCTAssertEqual(desk, sender.sent[0].0)
        XCTAssertEqual(P.DESK_PAIR, try P.decodeFrame(sender.sent[0].1).type)
        model.confirmPod()
        XCTAssertEqual(.confirming, step)
        XCTAssertEqual(2, sender.sent.count)
        let (to, frame, _) = sender.sent[1]
        XCTAssertEqual(pod, to)
        let f = try P.decodeFrame(frame)
        XCTAssertEqual(P.PAIR_CONFIRM, f.type)
        XCTAssertEqual(0x45D3_5AF0, f.podId)
        XCTAssertEqual(0x45D3_5AF0, P.u32(f.payload, 0))
        XCTAssertEqual("570b73e9475dfe3f", P.hex(Array(f.payload[4..<12])))
        XCTAssertEqual(1, f.payload[14])
        XCTAssertEqual(0, f.payload[15])
        XCTAssertEqual(0, f.payload[16])
        pairAck(1, 1)
        keyAck()
        let done = model.snapshot()
        XCTAssertEqual(.paired, done.pairing.step)
        XCTAssertEqual("Drone Pod paired.", done.pairing.message)
        XCTAssertEqual(Model.PairedPod(node: pod, podId: 0x45D3_5AF0, devA: 0x4C8C_125B, devB: 0x351C_2971), done.pairedPod)
        XCTAssertEqual(1, paired.count)
        XCTAssertTrue(BtrxDeskPodText.steps(done.pairing).allSatisfy { $0.status == .done })
    }

    func testPortBoardMissingIsShownAfterPairing() {
        model.startPairing(); deskPair(1); pairReq(devB: 0)
        XCTAssertTrue(model.snapshot().pairing.candidate!.warnings.contains { $0.contains("port board") })
        model.confirmPod(); pairAck(1, 0); keyAck()
        XCTAssertEqual(BtrxDeskPodText.pairedPortQuiet, model.snapshot().pairing.message)
    }

    func testPairReqWithoutAnOpenWindowIsIgnored() {
        pairReq()
        model.startPairing()
        pairReq()
        XCTAssertEqual(.openWindow, step)
        XCTAssertTrue(log.debugs.contains { $0.contains("no Desk Pod window open") })
    }

    func testBacklogPairReqIsNeverActedOn() {
        model.startPairing(); deskPair(1)
        pairReq(backlog: true)
        XCTAssertEqual(.waitNod, step)
        pairReq()
        XCTAssertEqual(.podFound, step)
    }

    func testDeskPairCloseEndsTheNodWaitWithAFailure() {
        model.startPairing(); deskPair(1)
        deskPair(0)
        let p = model.snapshot().pairing
        XCTAssertEqual(.failed, p.step)
        XCTAssertEqual(.waitNod, p.failedAt)
        XCTAssertTrue(p.message.contains("closed its pairing window"))
        XCTAssertEqual([.done, .failed, .pending, .pending, .pending], BtrxDeskPodText.steps(p).map(\.status))
    }

    func testDeskWindowEndingDoesNotFailWhileThePodKeepsAsking() {
        model.startPairing(); deskPair(1, seconds: 10); pairReq()
        for _ in 0..<6 { advance(2_000); pairReq() }
        deskPair(0)
        XCTAssertEqual(.podFound, step)
        XCTAssertFalse(model.snapshot().pairing.podStale)
        model.confirmPod()
        XCTAssertEqual(.confirming, step)
        XCTAssertEqual(2, sender.sent.count)
    }

    func testPodThatStopsAskingIsMarkedStaleAndNotConfirmed() throws {
        model.startPairing(); deskPair(1); pairReq()
        advance(6_000) // three missed 2 s repeats are not stale yet (threshold 7 s)
        XCTAssertFalse(model.snapshot().pairing.podStale)
        advance(Model.podRequestStaleMs - 6_000 + 1_000)
        var p = model.snapshot().pairing
        XCTAssertEqual(.podFound, p.step)
        XCTAssertTrue(p.podStale)
        XCTAssertEqual(Model.staleMessage, p.message)
        XCTAssertTrue(BtrxDeskPodText.steps(p)[2].detail.hasSuffix(BtrxDeskPodText.podStaleHint))
        model.confirmPod()
        XCTAssertEqual(1, sender.sent.count)
        XCTAssertEqual(.podFound, step)
        pairReq(nonce: "0102030405060708")
        p = model.snapshot().pairing
        XCTAssertFalse(p.podStale)
        model.confirmPod()
        XCTAssertEqual(2, sender.sent.count)
        XCTAssertEqual("0102030405060708", P.hex(Array(try P.decodeFrame(sender.sent[1].1).payload[4..<12])))
    }

    func testConfirmRightAfterTheRequestsStopIsRefusedBeforeTheTick() {
        model.startPairing(); deskPair(1); pairReq()
        now += Model.podRequestStaleMs + 1
        model.confirmPod()
        XCTAssertEqual(1, sender.sent.count)
        XCTAssertTrue(model.snapshot().pairing.podStale)
    }

    func testOnlyANewDeskPodTapLetsAnotherPodReplaceAStaleCandidate() {
        model.startPairing(); deskPair(1); pairReq()
        advance(Model.podRequestStaleMs + 1_000)
        pairReq(from: 0x1111_2222)
        var p = model.snapshot().pairing
        XCTAssertEqual(pod, p.candidate?.node) // a different pod cannot revive it
        XCTAssertTrue(p.podStale)
        deskPair(1, backlog: true, seq: 90) // not a live tap
        XCTAssertEqual(.podFound, step)
        deskPair(1) // a new live tap: back to the nod
        p = model.snapshot().pairing
        XCTAssertEqual(.waitNod, p.step)
        XCTAssertNil(p.candidate)
        pairReq(from: 0x1111_2222)
        p = model.snapshot().pairing
        XCTAssertEqual(.podFound, p.step)
        XCTAssertEqual(0x1111_2222, p.candidate?.node)
        XCTAssertFalse(p.podStale)
    }

    func testStaleCandidateEndsTheFlowOnceTheDeskWindowHasClosed() {
        model.startPairing(); deskPair(1, seconds: 10); pairReq()
        advance(8_000)
        XCTAssertTrue(model.snapshot().pairing.podStale)
        XCTAssertEqual(.podFound, step) // window still open: another nod can revive it
        advance(3_000)
        let p = model.snapshot().pairing
        XCTAssertEqual(.failed, p.step)
        XCTAssertEqual(.podFound, p.failedAt)
        XCTAssertEqual(Model.staleEndedMessage, p.message)
        XCTAssertTrue(p.message.contains("Tap Pair drone pod and nod the drone pod twice again"))
    }

    func testStaleCandidateEndsTheFlowTwoMinutesAfterItWasFound() {
        model.startPairing(); deskPair(1); pairReq()
        var t: Int64 = 0
        while t < 116_000 {
            advance(2_000); t += 2_000
            pairReq()
            if t % 50_000 == 0 { deskPair(1) }
        }
        XCTAssertEqual(.podFound, step)
        deskPair(1)
        advance(Model.podRequestStaleMs + 1_000)
        XCTAssertTrue(model.snapshot().windowOpen)
        let p = model.snapshot().pairing
        XCTAssertEqual(.failed, p.step)
        XCTAssertEqual(Model.staleEndedMessage, p.message)
    }

    func testRepeatedPairReqIsAnsweredAgainUpToEightTimes() {
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod()
        for _ in 0..<10 { pairReq() }
        XCTAssertEqual(Model.maxConfirmTries + 1, sender.sent.count)
        pairReq(nonce: "0102030405060708")
        XCTAssertEqual(Model.maxConfirmTries + 1, sender.sent.count)
    }

    func testNoPairAckTimesOut() {
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod()
        advance(Model.ackTimeoutMs)
        XCTAssertEqual(.failed, step)
        XCTAssertEqual(.confirming, model.snapshot().pairing.failedAt)
    }

    func testAOkZeroIsAFailure() {
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod()
        pairAck(0, 0)
        XCTAssertEqual(.failed, step)
        XCTAssertNil(model.snapshot().pairedPod)
        XCTAssertEqual("The Drone Pod did not take the pairing (a_ok=0). flags=none", BtrxDeskPodText.steps(model.snapshot().pairing)[3].detail)
    }

    func testWindowOpenTimesOutAfter20s() {
        model.startPairing()
        advance(Model.windowOpenWaitMs - 1)
        XCTAssertEqual(.openWindow, step)
        advance(1)
        XCTAssertEqual(.failed, step)
        XCTAssertEqual(.openWindow, model.snapshot().pairing.failedAt)
        XCTAssertEqual(Model.windowDidNotOpenMessage, model.snapshot().pairing.message)
    }

    func testStartPairingSendsOneDeskPairAndADeskPairReportMovesToTheNod() throws {
        sender.sent.removeAll()
        model.startPairing()
        XCTAssertEqual(.openWindow, step)
        XCTAssertEqual(Model.openingWindowMessage, model.snapshot().pairing.message)
        XCTAssertEqual(1, sender.sent.count)
        XCTAssertEqual(desk, sender.sent[0].0)
        let frame = try P.decodeFrame(sender.sent[0].1)
        XCTAssertEqual(P.DESK_PAIR, frame.type)
        XCTAssertFalse(sender.sent.contains { (try? P.decodeFrame($0.1))?.type == P.PAIR_OPEN })
        let step0 = BtrxDeskPodText.steps(model.snapshot().pairing)[0]
        XCTAssertEqual("Desk Pod opens its pairing window", step0.title)
        XCTAssertEqual("Asked over the link.", step0.detail)
        deskPair(1)
        XCTAssertEqual(.waitNod, step)
    }

    func testPairingFailureTextDoesNotAskForTheDeskPodButton() {
        let messages = [
            Model.staleEndedMessage,
            Model.waitNodClosedEarlyMessage,
            Model.windowDidNotOpenMessage,
            Model.noPairAckMessage,
            Model.openingWindowMessage,
            Model.repairOpening,
            Model.repairNotPaired,
            Model.repairKept,
            "The Desk Pod is not connected.",
            "The Desk Pod is not connected. \(Model.repairKept)",
        ]
        for message in messages {
            XCTAssertFalse(message.localizedCaseInsensitiveContains("button"), message)
        }
        for repair in [false, true] {
            var pairing = Model.Pairing()
            pairing.step = .openWindow
            pairing.repair = repair
            for step in BtrxDeskPodText.steps(pairing) {
                XCTAssertFalse((step.title + " " + step.detail).localizedCaseInsensitiveContains("button"), "\(step.title) \(step.detail)")
            }
        }
        installCommitted()
        model.repairDronePod()
        advance(Model.repairWindowWaitMs)
        XCTAssertFalse(model.snapshot().pairing.message.localizedCaseInsensitiveContains("button"), model.snapshot().pairing.message)
        XCTAssertTrue(model.snapshot().pairing.message.hasPrefix(Model.windowDidNotOpenMessage))
        model.clearPairingResult()
        model.forgetPairedPod()
        model.startPairing()
        deskPair(1)
        deskPair(0)
        XCTAssertEqual(Model.waitNodClosedEarlyMessage, model.snapshot().pairing.message)
        model.clearPairingResult()
        model.startPairing()
        deskPair(1)
        pairReq()
        model.confirmPod()
        advance(Model.ackTimeoutMs)
        XCTAssertEqual(Model.noPairAckMessage, model.snapshot().pairing.message)
    }

    func testCancelEndsTheFlowAndSendsNothing() {
        model.startPairing(); deskPair(1); pairReq()
        model.cancelPairing()
        XCTAssertEqual(.cancelled, step)
        model.confirmPod()
        XCTAssertEqual(1, sender.sent.count)
        model.clearPairingResult()
        XCTAssertEqual(.idle, step)
    }

    func testAnotherPodAskingDuringConfirmationIsIgnored() {
        model.startPairing(); deskPair(1); pairReq()
        pairReq(from: 0x1111_2222)
        XCTAssertEqual(pod, model.snapshot().pairing.candidate?.node)
    }

    func testLinkLossFailsAPairingInProgress() {
        model.startPairing(); deskPair(1)
        model.detach(sender, reason: "disconnected")
        XCTAssertEqual(.failed, step)
        XCTAssertTrue(model.snapshot().pairing.message.contains("link to the Desk Pod was lost"))
    }

    func testPairingNeedsAReadyLink() {
        sender.isReady = false
        model.startPairing()
        XCTAssertEqual(.failed, step)
    }

    func testNewTapWhileWaitingForTheNodRestartsTheCountdown() {
        model.startPairing(); deskPair(1)
        advance(40_000)
        deskPair(1)
        XCTAssertEqual(60, model.snapshot().pairing.windowSecondsLeft)
        XCTAssertEqual(.waitNod, step)
    }

    // MARK: link health

    func testHealthAndDetectRateComeFromLiveFrames() {
        installCommitted()
        let health = example("HEALTH")
        let report = steerFrame()
        model.onFrame(report, meta: meta(pod, backlog: true))
        for _ in 0..<5 { now += 3_000; model.onFrame(steerFrame(), meta: meta(pod)) }
        model.onFrame(health, meta: meta(pod))
        var s = model.snapshot()
        XCTAssertEqual(5, s.detectsLastMinute)
        XCTAssertEqual(1, s.backlogCounts["SRC_REPORT"])
        XCTAssertEqual(5, s.liveCounts["SRC_REPORT"])
        XCTAssertEqual(pod, s.dronePodHealth?.node)
        XCTAssertEqual(1, s.dronePodHealth?.health.confirmed)
        let lines = BtrxDeskPodText.healthLines(s)
        XCTAssertTrue(lines[0].contains("confirmed, listening"), "\(lines)")
        XCTAssertTrue(lines.contains("Drone Pod hears Desk Pod: RSSI -30 dBm, SNR 12 dB"), "\(lines)")
        XCTAssertTrue(lines.contains("Desk Pod hears Drone Pod: RSSI -45 dBm, SNR 9.5 dB"), "\(lines)")
        now += 61_000
        s = model.snapshot()
        XCTAssertEqual(0, s.detectsLastMinute)
    }

    func testOnlyThePairedPodsHealthIsShownOnceKnown() {
        installCommitted()
        let health = example("HEALTH")
        model.onFrame(health, meta: meta(0x2222_3333))
        XCTAssertNil(model.snapshot().dronePodHealth)
        XCTAssertEqual(1, model.snapshot().otherPodNodes)
        model.onFrame(health, meta: meta(pod))
        XCTAssertNotNil(model.snapshot().dronePodHealth)
    }

    func testNewSessionResetsCountersButKeepsTheWindow() {
        deskPair(1)
        model.onFrame(example("DETECT"), meta: meta(pod))
        let next = FakeSender()
        model.attach(next)
        let s = model.snapshot()
        XCTAssertTrue(s.liveCounts.isEmpty)
        XCTAssertTrue(s.windowOpen)
    }

    func testPairedPodRoundTripsThroughCodable() throws {
        let p = Model.PairedPod(node: pod, podId: 0x45D3_5AF0, devA: 0x4C8C_125B, devB: 0x351C_2971)
        XCTAssertEqual(p, try JSONDecoder().decode(Model.PairedPod.self, from: JSONEncoder().encode(p)))
    }

    // MARK: backlog and paired-pod filtering

    private func role(_ build: Int) -> P.RoleReport {
        P.RoleReport(role: P.roleDeskPod, source: 0, confirmed: 1, flags: 0, buildHash: build,
                     devId: 1, peerId: 0, podId: 0, imuWhoami: 0, txPolicy: 0)
    }

    func testLinkDropLogsTheLastHealthUptimes() throws {
        installCommitted()
        model.detach(sender, reason: "first")
        XCTAssertTrue(log.debugs.contains("link drop (first): no Desk Pod HEALTH this session; no Drone Pod HEALTH"), "\(log.debugs)")
        model.attach(sender)
        model.onConfigured(localNode: desk)
        var h34 = [UInt8](repeating: 0, count: 34)
        P.putU32(&h34, 0, 500); h34[6] = 3
        model.onFrame(try P.decodeFrame(P.encodeFrame(P.HEALTH, payload: h34)), meta: meta(desk))
        model.onFrame(try P.decodeFrame(BtrxProtocolTests.example("HEALTH")), meta: meta(pod))
        let podUptime = try XCTUnwrap(model.snapshot().dronePodHealth).health.uptimeS
        now += 12_000
        model.detach(sender, reason: "disconnected (status 8)")
        let line = "link drop (disconnected (status 8)): Desk Pod last HEALTH uptime_s=500, 12 s ago; "
            + "Drone Pod last HEALTH uptime_s=\(podUptime), 12 s ago"
        XCTAssertTrue(log.debugs.contains(line), "\(log.debugs)")
    }

    func testDeskPodOwnHealthShowsPhoneLostAndIsNotDronePodHealth() throws {
        model.onLocalRoleReport(role(0x0104))
        var s = model.snapshot()
        XCTAssertTrue(s.roleSupported)
        XCTAssertEqual("Firmware build: 0x0104 (supported)", BtrxDeskPodText.firmwareLine(s))
        var h34 = [UInt8](repeating: 0, count: 34)
        P.putU32(&h34, 0, 500); h34[6] = 3; P.putU32(&h34, 30, 17)
        let frame = try P.decodeFrame(P.encodeFrame(P.HEALTH, payload: h34))
        model.onFrame(frame, meta: meta(desk, backlog: true))
        XCTAssertNil(model.snapshot().deskPhoneLost) // backlog: not current
        model.onFrame(frame, meta: meta(desk))
        s = model.snapshot()
        XCTAssertEqual(s.deskPhoneLost, 17)
        XCTAssertNil(s.dronePodHealth)
        XCTAssertEqual(s.otherPodNodes, 0)
        XCTAssertTrue(BtrxDeskPodText.healthLines(s).contains("Desk Pod to app: 17 message(s) dropped since the Desk Pod started (queue full)"),
                      "\(BtrxDeskPodText.healthLines(s))")
        model.onLocalRoleReport(role(0x00FF))
        XCTAssertEqual("Firmware build: 0x00ff (older than this app supports; update to 0x0100 or newer)", BtrxDeskPodText.firmwareLine(model.snapshot()))
    }

    final class ModelBridge: BtrxClientListener {
        let model: Model
        init(_ model: Model) { self.model = model }
        func onConfigured(localNode: UInt32) { model.onConfigured(localNode: localNode) }
        func onLocalRoleReport(_ report: BtrxProtocol.RoleReport) { model.onLocalRoleReport(report) }
        func onFrame(_ frame: BtrxProtocol.Frame, meta: BtrxRadioMeta) { model.onFrame(frame, meta: meta) }
        func onVersionRefused(fromNode: UInt32, version: Int) {}
        func onPacketDropped(encrypted: Bool) { model.onPacketDropped(encrypted: encrypted) }
        func onConnectBacklogEnded() { model.onConnectBacklogEnded() }
    }

    func testDroppedPacketsShowOnTheLiveFramesLineAndRestartWithTheSession() throws {
        XCTAssertEqual("Live frames: none", BtrxDeskPodText.liveFramesLine(model.snapshot()))
        model.onPacketDropped(encrypted: true); model.onPacketDropped(encrypted: true); model.onPacketDropped(encrypted: false)
        model.onFrame(try P.decodeFrame(P.encodeFrame(P.HEALTH, payload: [UInt8](repeating: 0, count: 30))), meta: meta(desk))
        let s = model.snapshot()
        XCTAssertEqual(2, s.droppedEncrypted); XCTAssertEqual(1, s.droppedOtherPort)
        XCTAssertEqual("Live frames: HEALTH=1; dropped: encrypted=2 other-port=1", BtrxDeskPodText.liveFramesLine(s))
        model.attach(FakeSender())
        XCTAssertEqual("Live frames: none", BtrxDeskPodText.liveFramesLine(model.snapshot()))
    }

    func testLinkLineShowsReconnectAttemptsAndTheLastFailure() {
        func line(_ link: Model.LinkStatus) -> String { model.setLink(link); return BtrxDeskPodText.linkLine(model.snapshot()) }
        XCTAssertEqual("Bluetooth: connecting", line(Model.LinkStatus(kind: .bluetooth, phase: .connecting)))
        XCTAssertEqual("Bluetooth: waiting to retry; reconnecting, attempt 2 (last failure: connection failed (status 8))",
                       line(Model.LinkStatus(kind: .bluetooth, phase: .retryWait, failedAttempts: 1, lastFailure: "connection failed (status 8)")))
        XCTAssertEqual("Bluetooth: connecting; reconnecting, attempt 10 (last failure: connection failed (status 147))",
                       line(Model.LinkStatus(kind: .bluetooth, phase: .connecting, failedAttempts: 9, lastFailure: "connection failed (status 147)")))
        XCTAssertEqual("Bluetooth: connected", line(Model.LinkStatus(kind: .bluetooth, phase: .ready)))
        XCTAssertEqual("Bluetooth: off", line(Model.LinkStatus(kind: .bluetooth, phase: .off, failedAttempts: 3, lastFailure: "x")))
    }

    /// Field, Nov 16 (BT RX Desk Pod serial log): Drone Pod A !018968be sends 40-byte STEER (two
    /// extra sources) and 34-byte HEALTH (build 0x0104) through Desk Pod !66c842ca. The whole path
    /// (Meshtastic FromRadio -> BtrxClient -> model) must keep them for the paired pod. Same as Android.
    func testBuild0104FramesFromPairedPod018968beReachTheScreenThroughTheClient() throws {
        typealias M = MeshtasticPhoneAPI
        installCommitted()
        model.setLink(Model.LinkStatus(kind: .usb, phase: .ready))
        var out: [[UInt8]] = []
        let clientLog = BtrxTestLogger()
        let bridge = ModelBridge(model)
        let client = BtrxClient(send: { out.append($0) }, log: clientLog, listener: bridge, rng: BtrxTestRandom(state: 1),
                                framing: .serial, clock: { [unowned self] in self.now })
        client.start()
        var msgs: [[UInt8]] = []
        let d = M.StreamDecoder(onMessage: { msgs.append($0) })
        out.forEach { d.feed($0) }
        let r = M.ProtoReader(msgs[0]); _ = try r.tag(); let configId = try r.varint()
        func feed(_ proto: [UInt8]) { client.onBytes(M.frame(proto)) }
        feed(M.ProtoWriter().bytesField(3, M.ProtoWriter().varint(1, UInt64(desk)).bytes()).bytes())
        feed(M.ProtoWriter().varint(7, configId).bytes())
        now += BtrxClient.serialQuietGapMs
        client.checkQuietGap()

        let steer40 = [UInt8](repeating: 0, count: 40)
        XCTAssertEqual(steer40.count, 40)
        var health34 = [UInt8](repeating: 0, count: 34)
        P.putU32(&health34, 0, 300); health34[4] = 0x04; health34[5] = 0x01; health34[6] = 2; health34[8] = 1; health34[29] = 1
        func fromPod(_ type: Int, _ payload: [UInt8], _ seq: Int) -> [UInt8] {
            MeshtasticPhoneAPITests.fromRadioPacket(from: pod, to: 0xFFFF_FFFF, rssi: -68, snr: 13, port: P.privateAppPort,
                                                    payload: P.encodeFrame(type, seq: seq, podId: 0x45D3_5AF0, payload: payload))
        }
        feed(fromPod(P.STEER, steer40, 1))
        feed(fromPod(P.HEALTH, health34, 2))
        feed(fromPod(P.DETECT, example("DETECT").payload, 3))

        XCTAssertEqual(client.frameCount("STEER"), 1)
        XCTAssertEqual(client.frameCount("HEALTH"), 1)
        XCTAssertFalse(client.summary().contains("rejected"), client.summary())
        XCTAssertTrue(clientLog.warns.isEmpty, "\(clientLog.warns)")
        let s = model.snapshot()
        XCTAssertEqual(s.liveCounts["STEER"], 1); XCTAssertEqual(s.liveCounts["HEALTH"], 1); XCTAssertEqual(s.liveCounts["DETECT"], 1)
        XCTAssertEqual(s.dronePodHealth?.node, pod)
        XCTAssertEqual(s.dronePodHealth?.health.buildHash, 0x0104)
        XCTAssertEqual(s.detectsLastMinute, 0, "a retired DETECT does not count as a Drone Pod report")
        XCTAssertEqual(s.pairedPodIdMismatches, 0)
        XCTAssertEqual(s.otherPodNodes, 0)
        XCTAssertNil(s.lastSteer, "a retired STEER is not a steering sample")
    }

    func podFrame(_ name: String, podId: UInt32 = 0) -> P.Frame {
        let ex = example(name)
        return try! P.decodeFrame(P.encodeFrame(ex.type, seq: ex.seq, podId: podId, payload: ex.payload))
    }

    func testBacklogHealthAndRssiAreNotShownAsCurrent() {
        model.onFrame(podFrame("HEALTH"), meta: meta(pod, backlog: true))
        model.onFrame(podFrame("DETECT"), meta: meta(0x2222_3333, backlog: true))
        let s = model.snapshot()
        XCTAssertNil(s.dronePodHealth)
        XCTAssertNil(s.lastPacketRssi)
        XCTAssertEqual(0, s.otherPodNodes)
        XCTAssertEqual(0, s.detectsLastMinute)
        XCTAssertEqual(1, s.backlogCounts["HEALTH"])
    }

    func testOncePairedOnlyThePairedNodeCounts() {
        installCommitted()
        model.onFrame(steerFrame(podId: 0), meta: meta(0x2222_3333))
        model.onFrame(steerFrame(podId: 0), meta: meta(pod))
        model.onFrame(steerFrame(podId: 0x45D3_5AF0), meta: meta(pod))
        model.onFrame(steerFrame(podId: 0x1234_5678), meta: meta(pod))
        model.onFrame(podFrame("HEALTH", podId: 0x1234_5678), meta: meta(pod))
        let s = model.snapshot()
        XCTAssertEqual(2, s.detectsLastMinute)
        XCTAssertEqual(1, s.otherPodNodes)
        XCTAssertNil(s.dronePodHealth)
        model.onFrame(podFrame("HEALTH", podId: 0x45D3_5AF0), meta: meta(pod))
        XCTAssertEqual(pod, model.snapshot().dronePodHealth?.node)
    }

    func testRssiComesOnlyFromThePairedPod() {
        installCommitted()
        model.onFrame(podFrame("DETECT"), meta: BtrxRadioMeta(fromNode: 0x2222_3333, toNode: 0xFFFF_FFFF, rxRssi: -90, rxSnr: 1, arrivalMs: now, backlog: false))
        XCTAssertNil(model.snapshot().lastPacketRssi)
        model.onFrame(podFrame("DETECT"), meta: meta(pod))
        XCTAssertEqual(-45, model.snapshot().lastPacketRssi)
    }

    func testPairedNodeWithAnUnexpectedPodIdIsCountedLoggedAndShown() {
        installCommitted()
        for _ in 0..<3 { model.onFrame(podFrame("DETECT", podId: 0x1234_5678), meta: meta(pod)) }
        let s = model.snapshot()
        XCTAssertEqual(3, s.pairedPodIdMismatches)
        XCTAssertEqual(0x1234_5678, s.lastMismatchPodId)
        XCTAssertEqual(1, log.warns.filter { $0.hasPrefix("paired node !018968be sending pod_id 12345678") && $0.hasSuffix("re-pair") }.count)
        XCTAssertEqual(["Paired Drone Pod is sending pod_id 12345678 (3 frame(s) ignored); re-pair it."], BtrxDeskPodText.pairedPodWarnings(s))
        model.forgetPairedPod()
        XCTAssertEqual(0, model.snapshot().pairedPodIdMismatches)
    }

    func testQuietPairedPodShowsARepairHint() {
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .ready))
        installCommitted()
        now += 60_000
        let heardAt = now
        model.onFrame(podFrame("HEALTH", podId: 0x45D3_5AF0), meta: meta(pod))
        now += Model.pairedQuietMs
        XCTAssertFalse(model.snapshot().pairedPodQuiet)
        now += 1
        let s = model.snapshot()
        XCTAssertTrue(s.pairedPodQuiet)
        let zone = TimeZone(secondsFromGMT: -8 * 3600)!
        XCTAssertEqual(
            ["Paired pod !018968be silent since \(BtrxDeskPodText.clockHm(heardAt, zone: zone))."],
            BtrxDeskPodText.pairedPodWarnings(s, zone: zone))
        XCTAssertEqual(heardAt, s.lastPairedHeardMs)
        XCTAssertFalse(s.canPairHeardPod)
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .retryWait))
        XCTAssertFalse(model.snapshot().pairedPodQuiet) // not while the link is down
    }

    let otherPod: UInt32 = 0x4A5C_BDB0
    var utcZone: TimeZone { TimeZone(secondsFromGMT: 0)! }
    func utc(_ hour: Int, _ minute: Int) -> Int64 {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = utcZone
        let date = cal.date(from: DateComponents(year: 2026, month: 12, day: 3, hour: hour, minute: minute))!
        return Int64(date.timeIntervalSince1970 * 1000)
    }
    func noPairingTraffic() -> Bool {
        !sender.sent.contains {
            guard let t = try? P.decodeFrame($0.1).type else { return false }
            return t == P.PAIR_OPEN || t == P.DESK_PAIR || t == P.PAIR_CONFIRM
        }
    }

    func testSilentPairedPodNamesAnotherPodOnTheAir() throws {
        now = utc(17, 23)
        ready()
        restorePaired()
        model.onFrame(podFrame("HEALTH", podId: pairedPodId), meta: meta(pod))
        now += 90_000
        XCTAssertFalse(model.snapshot().pairedPodQuiet)
        model.onFrame(steerFrame(podId: 0), meta: meta(otherPod))
        model.onFrame(podFrame("HEALTH", podId: 0xAABB_CCDD), meta: meta(otherPod))
        podSeq += 1
        let orient = try P.decodeFrame(P.encodeFrame(P.ORIENT, seq: podSeq, podId: 0, payload: [0]))
        model.onFrame(orient, meta: meta(otherPod))
        model.onFrame(podFrame("DETECT"), meta: meta(0x9999_9999, backlog: true))
        let mid = model.snapshot()
        XCTAssertEqual(1, mid.otherPodNodes)
        XCTAssertEqual(0xAABB_CCDD, mid.heardOtherPods.first?.podId)
        XCTAssertEqual(pod, mid.dronePodHealth?.node)
        XCTAssertNil(mid.lastSteer)
        XCTAssertEqual(pod, mid.pairedPod?.node)
        now = utc(17, 23) + Model.pairedQuietMs + 1
        let s = model.snapshot()
        XCTAssertTrue(s.pairedPodQuiet)
        XCTAssertEqual(
            ["Paired pod !018968be silent since 17:23; another Drone Pod !4a5cbdb0 is on the air."],
            BtrxDeskPodText.pairedPodWarnings(s, zone: utcZone))
        XCTAssertEqual(pairedPodId, s.pairedPod?.podId)
        XCTAssertTrue(noPairingTraffic())
        XCTAssertTrue(s.canPairHeardPod)
        model.startPairing()
        XCTAssertEqual(.idle, step)
        XCTAssertTrue(noPairingTraffic())
        XCTAssertTrue(model.snapshot().canPairHeardPod)
        let body = BtrxDeskPodText.repairPodMessage(s, nameHeardPod: true)
        XCTAssertTrue(body.hasSuffix("Another Drone Pod !4a5cbdb0 is on the air. Nod that pod if it is the one you want to pair."))
        XCTAssertEqual(BtrxDeskPodText.repairPodMessage(s), BtrxDeskPodText.repairPodMessage(s, nameHeardPod: false))
        model.repairDronePod()
        XCTAssertEqual(.openWindow, step)
        XCTAssertFalse(model.snapshot().canPairHeardPod)
        XCTAssertEqual(0xFFFF_FFFF, sender.sent[0].0)
        let open = try P.decodeFrame(sender.sent[0].1)
        XCTAssertEqual(P.PAIR_OPEN, open.type)
        XCTAssertEqual(0, open.podId)
        XCTAssertEqual(P.DESK_PAIR, try P.decodeFrame(sender.sent[1].1).type)
        XCTAssertEqual(pod, model.snapshot().pairedPod?.node)
        model.detach(sender, reason: "gone")
        XCTAssertEqual(0, model.snapshot().otherPodNodes)
        XCTAssertTrue(model.snapshot().heardOtherPods.isEmpty)
    }

    func testSeveralOtherPodsNameTheMostRecent() {
        now = utc(17, 23)
        ready()
        restorePaired()
        model.onFrame(podFrame("HEALTH", podId: pairedPodId), meta: meta(pod))
        now += 10_000
        model.onFrame(podFrame("DETECT"), meta: meta(0x1111_1111))
        now += 10_000
        model.onFrame(podFrame("DETECT"), meta: meta(0x2222_2222))
        now += 10_000
        model.onFrame(podFrame("HEALTH"), meta: meta(otherPod))
        now = utc(17, 23) + Model.pairedQuietMs + 1
        let s = model.snapshot()
        XCTAssertEqual(3, s.otherPodNodes)
        XCTAssertEqual(otherPod, s.heardOtherPods.first?.node)
        XCTAssertEqual(
            ["Paired pod !018968be silent since 17:23; another Drone Pod !4a5cbdb0 is on the air (and 2 more)."],
            BtrxDeskPodText.pairedPodWarnings(s, zone: utcZone))
        XCTAssertTrue(s.canPairHeardPod)
        XCTAssertEqual(pod, s.pairedPod?.node)
        XCTAssertTrue(noPairingTraffic())
    }

    func testAnOtherPodDropsOffTheAirAfterTwoMinutesAndReturnsWhenHeardAgain() {
        now = utc(17, 23)
        ready()
        restorePaired()
        model.onFrame(podFrame("HEALTH", podId: pairedPodId), meta: meta(pod))
        now += 1_000
        model.onFrame(podFrame("DETECT", podId: 0x1111_1111), meta: meta(otherPod))
        now = utc(17, 23) + 1_000 + Model.otherPodHeardMs
        XCTAssertEqual(1, model.snapshot().otherPodNodes)
        now += 1
        let quiet = model.snapshot()
        XCTAssertTrue(quiet.pairedPodQuiet)
        XCTAssertEqual(0, quiet.otherPodNodes)
        XCTAssertTrue(quiet.heardOtherPods.isEmpty)
        XCTAssertEqual(
            ["Paired pod !018968be silent since 17:23."],
            BtrxDeskPodText.pairedPodWarnings(quiet, zone: utcZone))
        XCTAssertFalse(quiet.canPairHeardPod)
        model.onFrame(podFrame("HEALTH", podId: 0x1111_1111), meta: meta(otherPod))
        let back = model.snapshot()
        XCTAssertEqual(1, back.otherPodNodes)
        XCTAssertEqual(0x1111_1111, back.heardOtherPods.first?.podId)
        XCTAssertTrue(back.canPairHeardPod)
        XCTAssertTrue(BtrxDeskPodText.pairedPodWarnings(back, zone: utcZone)[0].hasSuffix("another Drone Pod !4a5cbdb0 is on the air."))
        model.forgetPairedPod()
        XCTAssertEqual(0, model.snapshot().otherPodNodes)
        XCTAssertTrue(model.snapshot().heardOtherPods.isEmpty)
    }

    func testAPairedPodNeverHeardThisSessionIsNamedThatWay() {
        now = utc(17, 23)
        ready()
        restorePaired()
        // A new link session keeps the pod and has not heard it yet.
        model.attach(sender)
        model.onConfigured(localNode: desk)
        now += Model.pairedQuietMs + 1
        let alone = model.snapshot()
        XCTAssertEqual(0, alone.lastPairedHeardMs)
        XCTAssertEqual(
            ["Paired pod !018968be has not been heard this session."],
            BtrxDeskPodText.pairedPodWarnings(alone, zone: utcZone))
        XCTAssertFalse(alone.canPairHeardPod)
        model.onFrame(podFrame("DETECT"), meta: meta(otherPod))
        now += 1_000
        model.onFrame(podFrame("DETECT"), meta: meta(0x1111_1111))
        let s = model.snapshot()
        XCTAssertEqual(
            ["Paired pod !018968be has not been heard this session; another Drone Pod !11111111 is on the air (and 1 more)."],
            BtrxDeskPodText.pairedPodWarnings(s, zone: utcZone))
        XCTAssertEqual(0x1111_1111, s.heardOtherPods.first?.node)
        XCTAssertTrue(s.canPairHeardPod)
        XCTAssertEqual(pod, s.pairedPod?.node)
        XCTAssertTrue(noPairingTraffic())
    }

    func testNoHintBeforeTheFirstTwoMinutesOfASession() {
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .ready))
        installCommitted()
        now += 100_000
        let next = FakeSender()
        model.attach(next) // reconnect restarts the wait
        now += 100_000
        XCTAssertFalse(model.snapshot().pairedPodQuiet)
        now += 30_000
        XCTAssertTrue(model.snapshot().pairedPodQuiet)
        withExtendedLifetime(next) {}
    }

    // MARK: one Drone Pod per app

    func testPairingIsNotStartedWhileADronePodIsPaired() {
        installCommitted()
        model.startPairing()
        XCTAssertEqual(.idle, step)
        XCTAssertTrue(log.debugs.contains { $0.contains("is paired; use Replace Drone Pod") })
    }

    func testReplaceUnpairsTheCurrentPodThenRunsTheWholePairingFlow() {
        installAdopted(Model.PairedPod(node: 0x0BAD_F00D, podId: 0x1111_1111, devA: 0x4C8C_125B, devB: 0x351C_2971))
        model.replacePairedPod()
        XCTAssertNil(model.snapshot().pairedPod) // unpaired first
        XCTAssertEqual(.openWindow, step)
        XCTAssertTrue(log.debugs.contains { $0.contains("Drone Pod !0badf00d pod_id=11111111 unpaired in this app to replace it") })
        XCTAssertEqual(1, sender.sent.count) // firmware 0x0102 has no unpair message; DESK_PAIR opens the window
        XCTAssertEqual(P.DESK_PAIR, try! P.decodeFrame(sender.sent[0].1).type)
        deskPair(1)
        pairReq()
        model.confirmPod()
        pairAck(1, 1)
        keyAck()
        let done = model.snapshot()
        XCTAssertEqual(.paired, done.pairing.step)
        XCTAssertEqual(pod, done.pairedPod?.node)
        XCTAssertEqual(1, paired.count)
        // The old pod keeps sending with its old pod_id: ignored now.
        podSeq += 1
        let old = try! P.decodeFrame(P.encodeFrame(P.STEER, seq: podSeq, podId: 0x1111_1111, payload: P.fromHex(BtrxProtocolTests.steerPayload)))
        model.onFrame(old, meta: meta(0x0BAD_F00D))
        XCTAssertNil(model.snapshot().lastSteer)
    }

    func testReplaceWithNothingPairedJustStartsPairing() {
        model.replacePairedPod()
        XCTAssertEqual(.openWindow, step)
    }

    func testReplaceTextNamesThePodAndWhatThePodStillHolds() {
        installCommitted()
        let msg = BtrxDeskPodText.replacePodMessage(model.snapshot())
        XCTAssertTrue(msg.hasPrefix("Drone Pod !018968be (pod_id 45d35af0) will be unpaired from this app"), msg)
        XCTAssertTrue(msg.contains("keeps its own pairing"))
    }

    // MARK: steering (STEER / STEER_MUTE)

    let pairedPodId: UInt32 = 0x45D3_5AF0
    var srcT: Int64 = 10_000
    func ready() { model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .ready)) }
    func steerFrame(podId: UInt32? = nil, src: Int = 0xBEEF, tMs: Int64? = nil, flags: Int = 0, port: Int = -61, stbd: Int = -70) -> P.Frame {
        let t: Int64
        if let tMs { t = tMs } else { srcT += 1_000; t = srcT }
        podSeq += 1
        let payload = BtrxRc37Fixtures.srcReport(rseq: podSeq & 0xFF, tMs: t, srcId: src, port: port, stbd: stbd, flags: flags)
        return try! P.decodeFrame(P.encodeFrame(P.SRC_REPORT, seq: podSeq, podId: podId ?? pairedPodId, payload: payload))
    }
    /// A finished pairing (KEY_ACK status 0). The persisted pref is not what sets the pod.
    /// Not listed in a POD_KEYS table yet, so a table that omits it does not clear it.
    /// Frames this sends are put back, and the onPaired callback for this commit is removed,
    /// so the caller can still assert what its own steps send and persist.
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
    }

    /// Adoption from a state-0 POD_KEYS row plus one live frame. dev_a/dev_b and saved ignores
    /// come back only when the hint is this same node and pod id.
    func installAdopted(_ pod: Model.PairedPod, savedIgnoreIds: [Int] = []) {
        let sent = sender.sent
        let callbacks = paired.count
        model.restorePairedPod(pod, savedIgnoreIds: savedIgnoreIds)
        podSeq += 1
        model.onFrame(podFrame("DETECT", podId: pod.podId), meta: meta(pod.node))
        deliverPodKeys([(pod.node, 0, 0, 0, 0)])
        sender.sent = sent
        if paired.count > callbacks { paired.removeLast(paired.count - callbacks) }
    }

    func restorePaired() { installCommitted() }

    func testSteerOverlayShowsOnlyWhilePairedLinkedAndArriving() {
        ready()
        model.onFrame(steerFrame(podId: 0), meta: meta(pod))
        XCTAssertNil(model.snapshot().steerOverlay) // not paired yet: ignored
        XCTAssertNil(model.snapshot().lastSteer)
        restorePaired()
        model.onFrame(steerFrame(), meta: meta(pod))
        let v = model.snapshot().steerOverlay
        XCTAssertEqual(.left, v?.hint)
        XCTAssertEqual(0xBEEF, v?.srcId)
        XCTAssertEqual(0, v?.colorIndex)
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .retryWait))
        XCTAssertNil(model.snapshot().steerOverlay) // link down: hidden
        XCTAssertNotNil(model.snapshot().lastSteer) // the Desk Pod screen keeps the last one
        ready()
        XCTAssertNotNil(model.snapshot().steerOverlay)
        now += BtrxSteering.showMs + 1
        XCTAssertNil(model.snapshot().steerOverlay) // STEER stopped arriving
        XCTAssertEqual(.lost, model.snapshot().lastSteer?.hint)
    }

    func testSteerIsFilteredByPairedNodeAndPodId() {
        ready()
        restorePaired()
        model.onFrame(steerFrame(), meta: meta(0x2222_3333))            // another node
        model.onFrame(steerFrame(podId: 0x1234_5678), meta: meta(pod))  // another pod_id
        model.onFrame(steerFrame(), meta: meta(pod, backlog: true))     // connect backlog
        XCTAssertNil(model.snapshot().lastSteer)
        model.onFrame(steerFrame(), meta: meta(pod))
        XCTAssertNotNil(model.snapshot().steerOverlay)
    }

    func testMuteAndClearMutesGoToThePairedPodNode() throws {
        ready()
        restorePaired()
        podHealth(0x0111)
        sender.sent.removeAll()
        model.muteSteeringSource()
        XCTAssertTrue(sender.sent.isEmpty) // no source yet
        XCTAssertTrue(log.warns.contains { $0.hasPrefix("steering: Mute not sent") })
        model.onFrame(steerFrame(src: 0x0102), meta: meta(pod))
        model.muteSteeringSource()
        let (to, bytes, _) = try XCTUnwrap(sender.sent.last)
        XCTAssertEqual(pod, to)
        let f = try P.decodeFrame(bytes)
        XCTAssertEqual(P.STEER_MUTE, f.type)
        XCTAssertEqual(pairedPodId, f.podId)
        XCTAssertEqual("010201", P.hex(f.payload)) // op 1, src 0x0102
        model.clearSteeringMutes()
        XCTAssertEqual("000000", P.hex(try P.decodeFrame(sender.sent.last!.1).payload))
        XCTAssertEqual(pod, sender.sent.last!.0)
    }

    func testMuteIsRefusedWithoutAPairing() {
        ready()
        model.clearSteeringMutes()
        model.muteSteeringSource()
        XCTAssertFalse(sender.sent.contains { (try? P.decodeFrame($0.1))?.type == P.STEER_MUTE })
    }

    // MARK: IMU calibration (IMU_CAL / IMU_CAL_ACK)

    func imuAck(_ op: Int, _ tag: Int, status: Int = P.IMUCAL_OK, flags: Int = P.IMUCAL_F_IMU_OK | P.IMUCAL_F_LEVEL_HELD, podId: UInt32? = nil) -> P.Frame {
        podSeq += 1
        let payload = P.imuCalAckPayload(P.ImuCalAck(op: op, tag: tag, status: status, flags: flags, rollX2: 40, pitchX2: 0, tiltX2: 4, face: 0, yPoints: 0, gyroBiasX10: [0, 0, 0]))
        return try! P.decodeFrame(P.encodeFrame(P.IMU_CAL_ACK, seq: podSeq, podId: podId ?? pairedPodId, flags: P.F_IS_ACK, payload: payload))
    }
    func lastImuCal() -> (UInt32, P.Frame) { let l = sender.sent.last!; return (l.0, try! P.decodeFrame(l.1)) }
    var imu: BtrxImuCal.View { model.snapshot().imuCal! }
    var imuCalSent: Bool { sender.sent.contains { (try? P.decodeFrame($0.1))?.type == P.IMU_CAL } }

    func testImuCalGoesToThePairedPodNodeAndOnlyItsAnswerCounts() {
        ready()
        restorePaired()
        model.startImuCal()
        let (to, f) = lastImuCal()
        XCTAssertEqual(pod, to)
        XCTAssertEqual(P.IMU_CAL, f.type)
        XCTAssertEqual(pairedPodId, f.podId)
        XCTAssertEqual("0101", P.hex(f.payload)) // level, tag 1
        XCTAssertEqual(.LEVEL, imu.step)
        model.onFrame(imuAck(1, 1), meta: meta(0x2222_3333))               // another node
        model.onFrame(imuAck(1, 1, podId: 0x1234_5678), meta: meta(pod))   // another pod_id
        model.onFrame(imuAck(1, 1), meta: meta(pod, backlog: true))        // connect backlog
        XCTAssertEqual(.LEVEL, imu.step)
        model.onFrame(imuAck(1, 2), meta: meta(pod))                        // another tag
        XCTAssertEqual(.LEVEL, imu.step)
        XCTAssertTrue(log.debugs.contains { $0.contains("matches no request out; ignored") })
        model.onFrame(imuAck(1, 1), meta: meta(pod))
        XCTAssertEqual(.STBD_READY, imu.step)
        model.startImuCalStarboard()
        XCTAssertEqual(.STBD_COUNTDOWN, imu.step)
        let before = sender.sent.count
        advance(1_000)
        XCTAssertEqual(before, sender.sent.count)
        advance(2_000)
        let (to2, f2) = lastImuCal()
        XCTAssertEqual(pod, to2)
        XCTAssertEqual(pairedPodId, f2.podId)
        XCTAssertEqual("0202", P.hex(f2.payload)) // starboard, tag 2
        model.onFrame(imuAck(2, 2, flags: P.IMUCAL_F_IMU_OK | P.IMUCAL_F_CALIBRATED), meta: meta(pod))
        XCTAssertEqual(.CALIBRATED, imu.step)
        XCTAssertEqual(true, imu.calibrated)
    }

    func testImuCalAnswerBeforePairingIsIgnored() {
        ready()
        model.onFrame(imuAck(3, 1, flags: P.IMUCAL_F_IMU_OK | P.IMUCAL_F_CALIBRATED, podId: 0), meta: meta(pod))
        XCTAssertNil(imu.calibrated)
    }

    func testImuCalIsRefusedWithoutAPairingOrLink() {
        ready()
        model.startImuCal()
        XCTAssertFalse(imuCalSent)
        XCTAssertEqual(.FAILED, imu.step)
        XCTAssertEqual("No Drone Pod is paired. Pair it first.", imu.message)
        restorePaired()
        sender.isReady = false
        model.checkImuCal()
        XCTAssertFalse(imuCalSent)
        XCTAssertEqual("The Desk Pod is not connected.", imu.message)
    }

    func testImuCalTimesOutCheckClearAndSteerBit6() {
        ready()
        restorePaired()
        model.onFrame(steerFrame(flags: P.srcFAttOk | P.srcFImuCal), meta: meta(pod))
        XCTAssertEqual(true, imu.calibrated)
        XCTAssertTrue(imu.calibratedFromSteer)
        model.checkImuCal()
        XCTAssertEqual("0301", P.hex(lastImuCal().1.payload))
        advance(BtrxImuCal.ackTimeoutMs)
        XCTAssertEqual(.FAILED, imu.step)
        XCTAssertEqual(
            "Check: no response from Drone Pod !018968be (pod 45d35af0) within 8 s. Check the link; IMU calibration needs Drone Pod firmware 0x0102 or later.",
            imu.message)
        XCTAssertTrue(log.warns.contains("imu cal: \(imu.message)"))
        model.clearImuCal()
        XCTAssertEqual("0002", P.hex(lastImuCal().1.payload))
        model.onFrame(imuAck(0, 2, flags: P.IMUCAL_F_IMU_OK), meta: meta(pod))
        XCTAssertEqual(false, imu.calibrated)
        model.closeImuCalResult()
        XCTAssertEqual("", imu.message)
    }

    func testImuCalTimeoutNamesLevelAndCompassOps() {
        ready()
        restorePaired()
        func named(_ op: String) -> String {
            "\(op): no response from Drone Pod !018968be (pod 45d35af0) within 8 s. Check the link; IMU calibration needs Drone Pod firmware 0x0102 or later."
        }
        model.startImuCal()
        advance(BtrxImuCal.ackTimeoutMs)
        XCTAssertEqual(named("Level step"), imu.message)
        XCTAssertTrue(log.warns.contains("imu cal: \(named("Level step"))"))
        model.startImuCalCompass()
        advance(BtrxImuCal.ackTimeoutMs)
        XCTAssertEqual(named("Compass session"), imu.compass.message)
        XCTAssertTrue(log.warns.contains("imu cal: \(named("Compass session"))"))
        model.startImuCalCompass()
        let tag = Int(lastImuCal().1.payload[1])
        model.onFrame(imuAck(P.IMUCAL_OP_SESSION, tag, flags: P.IMUCAL_F_IMU_OK | P.IMUCAL_F_SESSION), meta: meta(pod))
        XCTAssertEqual(.OPEN, imu.compass.state)
        model.endImuCalCompass()
        advance(BtrxImuCal.ackTimeoutMs)
        XCTAssertEqual(named("End compass session"), imu.compass.message)
        XCTAssertTrue(log.warns.contains("imu cal: \(named("End compass session"))"))
    }

    func testImuCalCancelLinkLossAndForget() {
        ready()
        restorePaired()
        model.startImuCal()
        let n = sender.sent.count
        model.cancelImuCal()
        XCTAssertEqual(n, sender.sent.count) // cancel sends nothing
        XCTAssertEqual(BtrxImuCal.cancelled, imu.message)
        model.startImuCal()
        model.detach(sender, reason: "test")
        XCTAssertEqual(.FAILED, imu.step)
        XCTAssertTrue(imu.message.hasPrefix("The link to the Desk Pod was lost"))
        model.forgetPairedPod()
        XCTAssertEqual(.IDLE, imu.step)
        XCTAssertNil(imu.calibrated)
    }

    func testForgettingThePodClearsSteering() {
        ready()
        restorePaired()
        model.onFrame(steerFrame(), meta: meta(pod))
        model.forgetPairedPod()
        XCTAssertNil(model.snapshot().lastSteer)
        XCTAssertNil(model.snapshot().steerOverlay)
    }

    func testAPodRestartIsLoggedAndResetsSteering() {
        ready()
        restorePaired()
        model.onFrame(steerFrame(src: 5), meta: meta(pod))
        // Two reports 3 dB louder are what it takes to leave the held target.
        model.onFrame(steerFrame(src: 6, port: -50), meta: meta(pod))
        model.onFrame(steerFrame(src: 6, port: -50), meta: meta(pod))
        XCTAssertEqual(1, model.snapshot().steerOverlay?.colorIndex)
        advance(2_000)
        model.onFrame(steerFrame(src: 6, tMs: 1_000, port: -50), meta: meta(pod))
        XCTAssertEqual(0, model.snapshot().steerOverlay?.colorIndex)
        XCTAssertFalse(log.infos.contains { $0.contains("reading time went back") })
        XCTAssertTrue(log.debugs.contains { $0.contains("BBMUTE reset reason=pod_restart trigger=srcreport_t_back") }, "\(log.debugs)")
    }

    func testRollCorrectionIsOffUntilSwitchedOn() {
        XCTAssertFalse(model.snapshot().steeringRollCorrection)
        model.setSteeringRollCorrection(true)
        XCTAssertTrue(model.snapshot().steeringRollCorrection)
    }

    func testLearnMoreLinkMatchesAndroid() {
        XCTAssertEqual(BtrxDeskPodText.learnMore, "Learn more about BTRX")
        XCTAssertEqual(BtrxDeskPodText.learnMoreURL, "https://rid2caltopo.com/btrx")
        XCTAssertEqual(URL(string: BtrxDeskPodText.learnMoreURL)?.scheme, "https")
    }

    func testBtrxOpensFromDeveloperToolsNotTheMainMenu() throws {
        let appleRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let content = try String(contentsOf: appleRoot.appendingPathComponent("App/ContentView.swift"), encoding: .utf8)
        let settings = try String(contentsOf: appleRoot.appendingPathComponent("App/CaltopoSettingsView.swift"), encoding: .utf8)
        XCTAssertFalse(content.contains("Button(BtrxDeskPodText.title"))
        XCTAssertFalse(content.contains("showDeskPod"))
        let tools = try XCTUnwrap(settings.range(of: "private struct AppleDeveloperToolsView"))
        let body = String(settings[tools.lowerBound...])
        let entry = try XCTUnwrap(body.range(of: "Button(BtrxDeskPodText.title"))
        let title = try XCTUnwrap(body.range(of: ".navigationTitle(\"Developer Tools\")"))
        XCTAssertTrue(entry.lowerBound < title.lowerBound)
        XCTAssertTrue(body.contains("DeskPodView(center: deskPod, onDismiss: { showDeskPod = false })"))
    }

    // MARK: firmware 0x0106: re-pair, own aircraft (saved), HEALTH 44 (same as Android)

    var savedLists: [[Int]] = []
    let pod0106 = BtrxDeskPodModel.PairedPod(node: 0x0189_68BE, podId: 0x45D3_5AF0, devA: 0x4C8C_125B, devB: 0x351C_2971)

    private func useSavedListModel() {
        model = Model(log: log, clock: { [unowned self] in self.now }, onPaired: { [unowned self] in self.paired.append($0) },
                      onSavedIgnores: { [unowned self] in self.savedLists.append($0) })
        model.attach(sender)
        model.onConfigured(localNode: desk)
    }

    private func podHealth(_ build: Int, size: Int = 44, _ ext: ((inout [UInt8]) -> Void)? = nil) {
        var p = [UInt8](repeating: 0, count: size)
        P.putU32(&p, 0, 500); p[4] = UInt8(build & 0xFF); p[5] = UInt8(build >> 8); p[6] = UInt8(P.roleStarboard); p[8] = 1
        ext?(&p)
        podSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: podSeq, podId: pod0106.podId, payload: p)), meta: meta(pod))
    }

    /// A 6-byte FILTER_ACK (build 0x0106), or the 8-byte one (0x0107) when `srcId` is given.
    private func filterAck(op: Int, ok: Int, stored: Int, from: UInt32? = nil, srcId: Int? = nil) {
        podSeq += 1
        let f = P.encodeFrame(P.FILTER_ACK, seq: podSeq, podId: pod0106.podId, flags: ok == 0 ? P.F_ERROR : 0,
                              payload: [1, UInt8(op), UInt8(ok), 0x34, 0x12, UInt8(stored)]
                                + (srcId.map { [UInt8($0 & 0xFF), UInt8($0 >> 8)] } ?? []))
        model.onFrame(try! P.decodeFrame(f), meta: meta(from ?? pod))
    }

    func testRepairSendsPairOpenAndDeskPairThenPairsTheSamePodAgain() throws {
        installCommitted()
        podHealth(0x0106)
        sender.sent.removeAll()
        model.repairDronePod()
        XCTAssertEqual(sender.sent.count, 2)
        XCTAssertEqual(sender.sent[0].0, 0xFFFF_FFFF)
        let f1 = try P.decodeFrame(sender.sent[0].1)
        XCTAssertEqual(f1.type, P.PAIR_OPEN); XCTAssertEqual(f1.podId, 0); XCTAssertTrue(f1.payload.isEmpty)
        XCTAssertEqual(sender.sent[1].0, desk)
        XCTAssertEqual(try P.decodeFrame(sender.sent[1].1).type, P.DESK_PAIR)
        let p0 = model.snapshot().pairing
        XCTAssertEqual(p0.step, .openWindow); XCTAssertTrue(p0.repair)
        XCTAssertEqual(BtrxDeskPodText.steps(p0)[0].title, "Desk Pod opens its pairing window")
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        deskPair(1)
        XCTAssertEqual(step, .waitNod)
        XCTAssertEqual(BtrxDeskPodText.steps(model.snapshot().pairing)[1].title, "Nod the drone pod twice")
        XCTAssertEqual(model.snapshot().pairing.message, "Nod the drone pod twice.")
        pairReq()
        XCTAssertEqual(step, .podFound)
        model.confirmPod()
        XCTAssertEqual(step, .confirming)
        pairAck()
        keyAck()
        XCTAssertEqual(step, .paired)
        XCTAssertEqual(model.snapshot().pairing.message, "Drone Pod re-paired.")
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
    }

    func testRepairFailureKeepsThePodPaired() {
        installCommitted()
        model.repairDronePod()
        advance(Model.repairWindowWaitMs + 1000)
        let p = model.snapshot().pairing
        XCTAssertEqual(p.step, .failed)
        XCTAssertTrue(p.message.hasSuffix(Model.repairKept), p.message)
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        model.repairDronePod()
        deskPair(1)
        model.cancelPairing()
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
    }

    func testRepairNeedsAPairedPodAndALink() {
        sender.sent.removeAll()
        model.repairDronePod()
        XCTAssertEqual(step, .failed)
        XCTAssertEqual(model.snapshot().pairing.message, Model.repairNotPaired)
        model.clearPairingResult()
        installCommitted()
        sender.isReady = false
        model.repairDronePod()
        XCTAssertEqual(step, .failed)
        XCTAssertTrue(sender.sent.isEmpty)
        sender.isReady = true
        model.clearPairingResult()
        model.startPairing()
        XCTAssertEqual(step, .idle)
    }

    func testRepairOfAnOlderPodStillBroadcastsPairOpenAndAsksForANod() throws {
        installCommitted()
        podHealth(0x0105, size: 34)
        sender.sent.removeAll()
        model.repairDronePod()
        XCTAssertEqual(try sender.sent.map { try P.decodeFrame($0.1).type }, [P.PAIR_OPEN, P.DESK_PAIR])
        XCTAssertEqual(sender.sent[0].0, 0xFFFF_FFFF)
        XCTAssertEqual(try P.decodeFrame(sender.sent[0].1).podId, 0)
        deskPair(1)
        XCTAssertEqual(BtrxDeskPodText.steps(model.snapshot().pairing)[1].title, "Nod the drone pod twice")
        XCTAssertEqual(model.snapshot().pairing.message, "Nod the drone pod twice.")
    }

    func testOwnAircraftSavedOnBuild0106() throws {
        useSavedListModel()
        installCommitted()
        model.setLink(Model.LinkStatus(kind: .usb, phase: .ready))
        XCTAssertFalse(model.snapshot().savedIgnoreSupported)
        sender.sent.removeAll()
        model.ignoreSourceSaved(0x148C)
        XCTAssertTrue(sender.sent.isEmpty, "older or unknown build: nothing sent")
        XCTAssertTrue(model.snapshot().filterMessage!.contains("0x0111"))
        podHealth(0x0105, size: 34)
        XCTAssertFalse(model.snapshot().savedIgnoreSupported)
        podHealth(0x0106)
        XCTAssertTrue(model.snapshot().savedIgnoreSupported)
        model.ignoreSourceSaved(0xF1A3)
        XCTAssertTrue(sender.sent.isEmpty, "build 0x0106 is too old for STEER_MUTE")
        podHealth(0x0111)
        sender.sent.removeAll()
        model.ignoreSourceSaved(0xF1A3)
        XCTAssertEqual(sender.sent.count, 1)
        XCTAssertEqual(sender.sent[0].0, pod)
        let f = try P.decodeFrame(sender.sent[0].1)
        XCTAssertEqual(f.type, P.STEER_MUTE)
        XCTAssertEqual(f.payload, [3, 0xA3, 0xF1])
        XCTAssertEqual(model.snapshot().filterPending.map(\.srcId), [0xF1A3])
        XCTAssertTrue(model.snapshot().filterPendingFor(0xF1A3))
        model.ignoreSourceSaved(0xF1A3)
        XCTAssertEqual(sender.sent.count, 1, "one at a time per source")
        filterAck(op: P.FILTER_OP_REMOVE, ok: 1, stored: 1)
        XCTAssertTrue(model.snapshot().savedIgnores.isEmpty)
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 1, from: 0x0BAD_BEEF)
        XCTAssertTrue(model.snapshot().savedIgnores.isEmpty)
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 1)
        XCTAssertEqual(model.snapshot().savedIgnores, [0xF1A3])
        XCTAssertTrue(model.snapshot().filterPending.isEmpty)
        XCTAssertEqual(savedLists, [[0xF1A3]])
        XCTAssertTrue(model.snapshot().filterMessage!.hasPrefix("Saved source F1A3 on the Drone Pod"))
        model.ignoreSourceSaved(0x0002)
        filterAck(op: P.FILTER_OP_ADD, ok: 0, stored: 1)
        XCTAssertEqual(model.snapshot().savedIgnores, [0xF1A3])
        XCTAssertTrue(model.snapshot().filterMessage!.contains("did not save"))
        model.unignoreSourceSaved(0xF1A3)
        XCTAssertEqual(try P.decodeFrame(sender.sent.last!.1).payload, [4, 0xA3, 0xF1])
        filterAck(op: P.FILTER_OP_REMOVE, ok: 1, stored: 0)
        XCTAssertTrue(model.snapshot().savedIgnores.isEmpty)
        XCTAssertEqual(savedLists.last, [])
        model.ignoreSourceSaved(0x0003)
        advance(Model.filterAckTimeoutMs + 1000)
        XCTAssertTrue(model.snapshot().filterPending.isEmpty)
        XCTAssertEqual(model.snapshot().filterMessage, "No answer from the Drone Pod for source 0003. Try again.")
    }

    func testIgnoreWarningSetClearedAndDismissed() {
        savedIgnoreReady()
        model.ignoreSourceSaved(0x0003)
        advance(Model.filterAckTimeoutMs + 1000)
        XCTAssertEqual(BtrxIgnoreWarning.unconfirmed("source 0003"), model.snapshot().ignoreWarning)
        XCTAssertEqual("No answer from the Drone Pod for source 0003. Try again.", model.snapshot().filterMessage)
        model.dismissIgnoreWarning()
        XCTAssertNil(model.snapshot().ignoreWarning)

        model.ignoreSourceSaved(0x0003)
        filterAck(op: P.FILTER_OP_ADD, ok: 0, stored: 0, srcId: 0x0003)
        XCTAssertEqual(BtrxIgnoreWarning.refused("source 0003"), model.snapshot().ignoreWarning)
        XCTAssertTrue(model.snapshot().filterMessage!.contains("did not save source 0003"))
        model.ignoreSourceSaved(0x0004)
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 1, srcId: 0x0004)
        XCTAssertEqual(BtrxIgnoreWarning.refused("source 0003"), model.snapshot().ignoreWarning)
        model.ignoreSourceSaved(0x0003)
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 2, srcId: 0x0003)
        XCTAssertNil(model.snapshot().ignoreWarning)

        sender.sent.removeAll()
        model.ignoreAllExcept([0x0010, 0x0011], keepId: "QBXFvg", localCount: 2)
        filterAck(op: P.FILTER_OP_ADD, ok: 0, stored: 3, srcId: 0x0010)
        filterAck(op: P.FILTER_OP_ADD, ok: 0, stored: 3, srcId: 0x0011)
        XCTAssertEqual(BtrxIgnoreWarning.bulk(failed: 2, total: 2), model.snapshot().ignoreWarning)
        model.ignoreAllExcept([0x0012], keepId: "QBXFvg", localCount: 1)
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 4, srcId: 0x0012)
        XCTAssertNil(model.snapshot().ignoreWarning)

        model.ignoreSourceSaved(0x0020)
        model.setLink(Model.LinkStatus(kind: .usb, phase: .retryWait))
        model.detach(sender, reason: "test")
        XCTAssertEqual(BtrxIgnoreWarning.linkLost(), model.snapshot().ignoreWarning)
        XCTAssertEqual("No answer from the Drone Pod: the link to the Desk Pod was lost.", model.snapshot().filterMessage)
        model.forgetPairedPod()
        XCTAssertNil(model.snapshot().ignoreWarning)
    }

    private func savedIgnoreReady(_ saved: [Int] = [], build: Int = 0x0111) {
        useSavedListModel()
        model.setLink(Model.LinkStatus(kind: .usb, phase: .ready))
        installAdopted(pod0106, savedIgnoreIds: saved)
        podHealth(build)
        sender.sent.removeAll()
    }

    func testSixByteAcksMatchTheOldestWaitingRequestOfThatOp() {
        savedIgnoreReady([0x0003])
        model.ignoreSourceSaved(0x0001)
        model.ignoreSourceSaved(0x0002)
        model.unignoreSourceSaved(0x0003)
        XCTAssertEqual(sender.sent.count, 3)
        XCTAssertEqual(model.snapshot().filterPending.map(\.srcId), [1, 2, 3])
        filterAck(op: P.FILTER_OP_REMOVE, ok: 1, stored: 0)   // the op 4 answer, though sent last
        XCTAssertEqual(model.snapshot().filterPending.map(\.srcId), [1, 2])
        XCTAssertTrue(model.snapshot().savedIgnores.isEmpty)
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 1)
        XCTAssertEqual(model.snapshot().savedIgnores, [1])
        filterAck(op: P.FILTER_OP_ADD, ok: 0, stored: 1)
        XCTAssertEqual(model.snapshot().savedIgnores, [1])
        XCTAssertTrue(model.snapshot().filterMessage!.contains("did not save source 0002"))
        XCTAssertTrue(model.snapshot().filterPending.isEmpty)
    }

    func testEightByteAcksMatchByEchoedSrcId() {
        savedIgnoreReady(build: 0x0111)
        model.ignoreSourceSaved(0x0001)
        model.ignoreSourceSaved(0x0002)
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 1, srcId: 0x0002)   // out of order
        XCTAssertEqual(model.snapshot().savedIgnores, [2])
        XCTAssertEqual(model.snapshot().filterPending.map(\.srcId), [1])
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 2, srcId: 0)        // a FILTER_LIST answer: not ours
        filterAck(op: P.FILTER_OP_REPLACE, ok: 1, stored: 2, srcId: 1)    // op 0: not ours
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 2, srcId: 9)        // no request for 9
        filterAck(op: P.FILTER_OP_REMOVE, ok: 1, stored: 2, srcId: 1)     // wrong op
        XCTAssertEqual(model.snapshot().filterPending.map(\.srcId), [1])
        XCTAssertEqual(model.snapshot().savedIgnores, [2])
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 2, srcId: 1)
        XCTAssertEqual(model.snapshot().savedIgnores, [1, 2])
        XCTAssertTrue(model.snapshot().filterPending.isEmpty)
        // 0x0107: op 3 for an already-saved id answers ok and it stays saved
        model.ignoreSourceSaved(0x0001)
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 2, srcId: 1)
        XCTAssertEqual(model.snapshot().savedIgnores, [1, 2])
    }

    func testPendingRequestsAreCappedAndTimeOutEachOnItsOwn() {
        savedIgnoreReady()
        for id in 1...(Model.maxPendingFilters + 1) { model.ignoreSourceSaved(id) }
        XCTAssertEqual(sender.sent.count, Model.maxPendingFilters)
        XCTAssertEqual(model.snapshot().filterMessage, "Waiting for the Drone Pod to answer earlier changes.")
        advance(5_000)
        model.ignoreSourceSaved(0x0100)                   // still full
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 1)
        model.ignoreSourceSaved(0x0100)
        XCTAssertEqual(sender.sent.count, Model.maxPendingFilters + 1)
        advance(Model.filterAckTimeoutMs - 4_000)         // the first three expire, 0x0100 does not
        XCTAssertEqual(model.snapshot().filterPending.map(\.srcId), [0x0100])
        model.detach(sender, reason: "test")
        XCTAssertTrue(model.snapshot().filterPending.isEmpty)
    }

    func testRemoveOfASavedButAbsentSourceOnBuild0106KeepsTheRow() throws {
        savedIgnoreReady([0x148C])                        // saved earlier; no longer heard
        model.unignoreSourceSaved(0x148C)
        XCTAssertEqual(sender.sent.count, 1)
        XCTAssertEqual(try P.decodeFrame(sender.sent[0].1).payload, [4, 0x8C, 0x14], "reuses the src_id op 3 was sent with")
        filterAck(op: P.FILTER_OP_REMOVE, ok: 0, stored: 1)  // 0x0106: not in the live table
        XCTAssertEqual(model.snapshot().savedIgnores, [0x148C])
        XCTAssertTrue(savedLists.isEmpty)
        let msg = model.snapshot().filterMessage!
        XCTAssertTrue(msg.contains("no longer tracks source 148C") && msg.contains("0x0107") && msg.contains("stays in this list"), msg)
        XCTAssertTrue(model.snapshot().filterPending.isEmpty)
    }

    func testRemoveOfASavedButAbsentSourceOnBuild0107() {
        savedIgnoreReady([0x148C, 0x2000], build: 0x0111)
        model.unignoreSourceSaved(0x148C)
        filterAck(op: P.FILTER_OP_REMOVE, ok: 1, stored: 1, srcId: 0x148C)
        XCTAssertEqual(model.snapshot().savedIgnores, [0x2000])
        XCTAssertTrue(model.snapshot().filterMessage!.hasPrefix("Removed source 148C"))
        model.unignoreSourceSaved(0x2000)
        filterAck(op: P.FILTER_OP_REMOVE, ok: 0, stored: 0, srcId: 0x2000)  // nothing under that id on the pod
        XCTAssertTrue(model.snapshot().savedIgnores.isEmpty)
        XCTAssertEqual(savedLists, [[0x2000], []])
        XCTAssertTrue(model.snapshot().filterMessage!.contains("had nothing saved under source 2000"))
    }

    func testDeskPairSourceIsTheDeskPodPairingState() {
        XCTAssertTrue(BtrxDeskPodText.healthLines(model.snapshot()).contains("Desk Pod pairing window: closed"))
        deskPair(1, seconds: 60, source: P.deskSrcLink)
        XCTAssertEqual(model.snapshot().windowSource, P.deskSrcLink)
        XCTAssertTrue(BtrxDeskPodText.healthLines(model.snapshot()).contains("Desk Pod pairing window: open, 60 s left (phone/USB-opened)"))
        deskPair(1, seconds: 60, source: P.deskSrcPairOpen)
        XCTAssertTrue(BtrxDeskPodText.healthLines(model.snapshot()).contains("Desk Pod pairing window: open, 60 s left (app-opened)"))
        deskPair(0)
        XCTAssertEqual(model.snapshot().windowSource, 0)
        XCTAssertEqual(BtrxDeskPodText.deskPairSourceText(P.deskSrcButton), "button")
    }

    func testSavedIgnoresRestoreWithThePodAndClearWhenItIsReplaced() {
        model = Model(log: log, clock: { [unowned self] in self.now }, onPaired: { [unowned self] in self.paired.append($0) },
                      onSavedIgnores: { [unowned self] in self.savedLists.append($0) })
        model.restorePairedPod(pod0106, savedIgnoreIds: [0x148C, 0, 0x10000, 7])
        XCTAssertNil(model.snapshot().pairedPod, "a saved pod is a hint until the Desk Pod's pairing is adopted")
        XCTAssertTrue(model.snapshot().savedIgnores.isEmpty)
        model.attach(sender)
        model.onConfigured(localNode: desk)
        model.setLink(Model.LinkStatus(kind: .usb, phase: .ready))
        podHealth(0x0106)
        XCTAssertNil(model.snapshot().pairedPod, "a saved hint is not adopted from HEALTH alone")
        deliverPodKeys([(pod0106.node, 1, 0, 0, 1)])
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        XCTAssertEqual(model.snapshot().savedIgnores, [7, 0x148C])
        XCTAssertTrue(savedLists.isEmpty, "the ids were already saved; adoption does not write them again")
        model.forgetPairedPod()
        XCTAssertNil(model.snapshot().pairedPod)
        XCTAssertTrue(model.snapshot().savedIgnores.isEmpty)
        XCTAssertEqual(savedLists.last, [])
        podHealth(0x0106)
        XCTAssertNil(model.snapshot().pairedPod, "Forget sticks for this link session")
        model.restorePairedPod(nil, savedIgnoreIds: [5])
        XCTAssertTrue(model.snapshot().savedIgnores.isEmpty)
    }

    func testHealth44LinesForBothPods() {
        installCommitted()
        podHealth(0x0106) { p in
            P.putU32(&p, 34, 0); p[38] = UInt8(P.pairSrcNod); p[39] = 38; p[41] = 12
            p[43] = UInt8(P.EXCL_OWN | P.EXCL_OTHER_BOARD | P.EXCL_DJI)
        }
        var desk44 = [UInt8](repeating: 0, count: 44)
        desk44[4] = 0x06; desk44[5] = 0x01; desk44[6] = UInt8(P.roleDeskPod); P.putU32(&desk44, 34, 2)
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, payload: desk44)), meta: meta(desk))
        let lines = BtrxDeskPodText.healthLines(model.snapshot())
        XCTAssertTrue(lines.contains("Drone Pod last reset: power on or brown-out"), "\(lines)")
        XCTAssertTrue(lines.contains("Drone Pod pairing window last opened by: a nod (not paired yet); nods ignored while paired: 38"), "\(lines)")
        XCTAssertTrue(lines.contains("Drone Pod leaves out: its own board, the other board, DJI (not yet: the Desk Pod, an own aircraft); 12 ad(s) left out per second"), "\(lines)")
        XCTAssertTrue(lines.contains("Desk Pod last reset: watchdog (0x2)"), "\(lines)")
        XCTAssertEqual(model.snapshot().deskHealthExt?.resetReason, 2)
        XCTAssertEqual(BtrxDeskPodText.excludeText(0), "nothing yet (its own board, the other board, the Desk Pod, DJI, an own aircraft not known)")
        XCTAssertEqual(BtrxDeskPodText.resetReasonText(0x10004), "software reset, wake from pin (0x10004)")
    }

    // MARK: Desk Pod button confirmation (firmware 0x0108). Same as Android.

    private func confirmReq(_ action: Int, _ token: Int, _ state: Int, timeoutS: Int? = nil, backlog: Bool = false, version: Int = 1, from: UInt32? = nil) {
        deskSeq += 1
        let t = timeoutS ?? (state == P.CFM_ASK ? 15 : 0)
        let payload: [UInt8] = [UInt8(version), UInt8(action), UInt8(token & 0xFF), UInt8(token >> 8), UInt8(t), UInt8(state)]
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.CONFIRM_REQ, seq: deskSeq, payload: payload)), meta: meta(from ?? desk, backlog: backlog))
    }

    /// CONFIRM_RSP frames sent to the Desk Pod, as (token, answer).
    private func confirmRsps() -> [[Int]] {
        sender.sent.filter { $0.0 == desk }.compactMap { try? P.decodeFrame($0.1) }.filter { $0.type == P.CONFIRM_RSP }
            .map { let r = try! P.parseConfirmRsp($0.payload); return [r.token, r.answer] }
    }

    private func buttonReady(_ build: Int = 0x0108) {
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .ready))
        model.onLocalRoleReport(role(build))
        model.setButtonPanelAvailable(true)
        sender.sent.removeAll()
    }

    func testKeepaliveEvery5sOnlyWhileReadyIn0108AndInFront() throws {
        buttonReady()
        advance(1_000)
        XCTAssertEqual(confirmRsps(), [[0, P.CFM_KEEPALIVE]])
        XCTAssertEqual(try P.decodeFrame(sender.sent[0].1).payload, [1, 0, 0, 3])
        XCTAssertEqual(try P.decodeFrame(sender.sent[0].1).podId, 0)
        for _ in 0..<4 { advance(1_000) }
        XCTAssertEqual(confirmRsps().count, 1, "4 s after: not yet")
        advance(1_000)
        XCTAssertEqual(confirmRsps().count, 2)
        for _ in 0..<10 { advance(1_000) }
        XCTAssertEqual(confirmRsps().count, 4)
        XCTAssertEqual(model.snapshot().buttonConfirmLink, .on)
        model.setButtonPanelAvailable(false)
        for _ in 0..<12 { advance(1_000) }
        XCTAssertEqual(confirmRsps().count, 4)
        XCTAssertEqual(model.snapshot().buttonConfirmLink, .notInFront)
        model.setButtonPanelAvailable(true)
        advance(1_000)
        XCTAssertEqual(confirmRsps().count, 5, "at once when back in front")
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .retryWait))
        for _ in 0..<12 { advance(1_000) }
        XCTAssertEqual(confirmRsps().count, 5)
        XCTAssertEqual(model.snapshot().buttonConfirmLink, .noLink)
    }

    func testNoKeepaliveToADeskPodBefore0108() {
        buttonReady(0x0107)
        for _ in 0..<12 { advance(1_000) }
        XCTAssertTrue(confirmRsps().isEmpty)
        XCTAssertEqual(model.snapshot().buttonConfirmLink, .oldFirmware)
        XCTAssertEqual(BtrxDeskPodText.buttonConfirmLine(model.snapshot()), "Desk Pod button: acts at once (confirmation needs Desk Pod firmware 0x0108)")
        model.attach(sender); model.onConfigured(localNode: desk)
        XCTAssertEqual(model.snapshot().buttonConfirmLink, .oldFirmware)
        var desk44 = [UInt8](repeating: 0, count: 44)
        desk44[4] = 0x08; desk44[5] = 0x01; desk44[6] = UInt8(P.roleDeskPod)
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, payload: desk44)), meta: meta(desk))
        advance(1_000)
        XCTAssertEqual(confirmRsps(), [[0, P.CFM_KEEPALIVE]])
        model.attach(sender); model.onConfigured(localNode: desk); model.onLocalRoleReport(role(0x0107)); sender.sent.removeAll()
        confirmReq(P.CFM_ACTION_DESK_PAIR, 9, P.CFM_ASK)
        advance(1_000)
        XCTAssertEqual(confirmRsps(), [[9, P.CFM_SHOWN], [0, P.CFM_KEEPALIVE]])
    }

    func testAskShowsThePanelAndAnswersShownAtOnce() throws {
        buttonReady()
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x1234, P.CFM_ASK)
        XCTAssertEqual(confirmRsps(), [[0x1234, P.CFM_SHOWN]], "before any tick: well inside 3 s")
        XCTAssertEqual(try P.decodeFrame(sender.sent[0].1).payload, [1, 0x34, 0x12, 2])
        let v = try XCTUnwrap(model.snapshot().buttonConfirm)
        XCTAssertEqual(v.token, 0x1234); XCTAssertFalse(v.factoryReset); XCTAssertEqual(v.secondsLeft, 15)
        XCTAssertEqual(BtrxDeskPodText.confirmTitle(v), BtrxDeskPodText.confirmPairTitle)
        model.answerButtonConfirm(true)
        XCTAssertEqual(confirmRsps().last, [0x1234, P.CFM_CONFIRM])
        XCTAssertTrue(model.snapshot().buttonConfirm!.confirmSent)
        model.answerButtonConfirm(true)
        model.answerButtonConfirm(false)
        XCTAssertEqual(confirmRsps().count, 2)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x1234, P.CFM_DONE)
        XCTAssertNil(model.snapshot().buttonConfirm)
        XCTAssertEqual(model.snapshot().buttonNotice?.text, "Desk Pod button: pairing opened (confirmed).")
        advance(BtrxButtonConfirm.noticeMs)
        XCTAssertNil(model.snapshot().buttonNotice)
        XCTAssertNotNil(model.snapshot().buttonLastNotice)
    }

    func testCancelAndDroppedAndDoneWithoutAskingClose() {
        buttonReady()
        confirmReq(P.CFM_ACTION_DESK_PAIR, 7, P.CFM_ASK)
        model.answerButtonConfirm(false)
        XCTAssertEqual(confirmRsps().last, [7, P.CFM_CANCEL])
        XCTAssertNil(model.snapshot().buttonConfirm)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 7, P.CFM_DROPPED)
        XCTAssertEqual(model.snapshot().buttonNotice?.text, "Desk Pod button: cancelled; nothing was changed.")
        confirmReq(P.CFM_ACTION_DESK_PAIR, 8, P.CFM_ASK)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 8, P.CFM_DROPPED)
        confirmReq(P.CFM_ACTION_FACTORY_RESET, 9, P.CFM_ASK)
        XCTAssertEqual(model.snapshot().buttonConfirm?.token, 9)
        XCTAssertEqual(model.snapshot().buttonConfirm?.factoryReset, true)
        XCTAssertEqual(BtrxDeskPodText.confirmTitle(model.snapshot().buttonConfirm!), BtrxDeskPodText.confirmResetTitle)
        model.answerButtonConfirm(false)
        model.setButtonPanelAvailable(false)
        sender.sent.removeAll()
        confirmReq(P.CFM_ACTION_DESK_PAIR, 10, P.CFM_ASK)
        XCTAssertNil(model.snapshot().buttonConfirm)
        XCTAssertTrue(confirmRsps().isEmpty, "not in front: no shown")
        confirmReq(P.CFM_ACTION_DESK_PAIR, 10, P.CFM_DONE_NO_APP)
        XCTAssertEqual(model.snapshot().buttonNotice?.text, "Desk Pod button: pairing opened.")
        XCTAssertTrue(log.infos.contains { $0.contains("desk button: action=desk-pair token=10 state=done-no-app") })
    }

    func testPanelClosesAfter15sAndUnknownTokensAreIgnored() {
        buttonReady()
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0101, P.CFM_ASK)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0202, P.CFM_DONE)
        confirmReq(P.CFM_ACTION_FACTORY_RESET, 0x0303, P.CFM_DONE_NO_APP)
        XCTAssertEqual(model.snapshot().buttonConfirm?.token, 0x0101)
        XCTAssertNil(model.snapshot().buttonNotice)
        XCTAssertNil(model.snapshot().deskResetAtMs)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0101, P.CFM_ASK, version: 2)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0404, P.CFM_ASK, backlog: true)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0505, P.CFM_ASK, from: pod)
        XCTAssertEqual(model.snapshot().buttonConfirm?.token, 0x0101)
        XCTAssertEqual(confirmRsps().filter { $0[0] != 0 }, [[0x0101, P.CFM_SHOWN]])
        advance(14_000)
        XCTAssertEqual(model.snapshot().buttonConfirm?.secondsLeft, 1)
        advance(1_000)
        XCTAssertNil(model.snapshot().buttonConfirm)
        XCTAssertEqual(model.snapshot().buttonNotice?.text, "Desk Pod button: no answer in 15 s; nothing was changed.")
        model.answerButtonConfirm(true)
        XCTAssertFalse(confirmRsps().contains { $0[1] == P.CFM_CONFIRM })
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0101, P.CFM_DROPPED)
        XCTAssertEqual(model.snapshot().buttonLastNotice?.text, "Desk Pod button: request dropped (no answer in time, or replaced); nothing was changed.")
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0101, P.CFM_DROPPED)
        XCTAssertEqual(log.infos.filter { $0.contains("token=257 state=dropped:") }.count, 1)
    }

    func testConfirmedFactoryResetAsksTheRoleAndSaysTheDeskPodIsUnpaired() throws {
        installCommitted()
        buttonReady()
        confirmReq(P.CFM_ACTION_FACTORY_RESET, 0x2222, P.CFM_ASK)
        model.answerButtonConfirm(true)
        sender.sent.removeAll()
        confirmReq(P.CFM_ACTION_FACTORY_RESET, 0x2222, P.CFM_DONE)
        let s = model.snapshot()
        XCTAssertNil(s.buttonConfirm)
        XCTAssertEqual(s.deskResetAtMs, now)
        XCTAssertEqual(s.buttonNotice?.text, BtrxButtonConfirm.resetDone)
        XCTAssertEqual(try sender.sent.filter { $0.0 == desk }.map { try P.decodeFrame($0.1).type }, [P.ROLE_GET])
        XCTAssertEqual(s.pairedPod, pod0106, "the app's record stays: Re-pair uses it")
        advance(BtrxButtonConfirm.noticeMs + 1_000)
        XCTAssertNotNil(model.snapshot().buttonNotice, "the reset notice stays longer")
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x2223, P.CFM_ASK)
        model.detach(sender, reason: "test")
        XCTAssertNil(model.snapshot().buttonConfirm)
        XCTAssertNotNil(model.snapshot().deskResetAtMs)
    }

    // MARK: "Ignore all except this" (Nov 17). Same cases as Android.

    private func sentMutes() -> [(Int, Int)] {
        sender.sent.compactMap { try? P.decodeFrame($0.1) }.filter { $0.type == P.STEER_MUTE }
            .map { (Int($0.payload[0]), Int($0.payload[1]) | Int($0.payload[2]) << 8) }
    }

    private func readyPod0109() {
        useSavedListModel()
        installCommitted()
        model.setLink(Model.LinkStatus(kind: .usb, phase: .ready))
        podHealth(0x0111)
        sender.sent.removeAll()
    }

    func testIgnoreAllExceptIsPacedRecordedAndRestored() {
        readyPod0109()
        model.ignoreSourceSaved(0x0100)
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 1, srcId: 0x0100)
        sender.sent.removeAll()
        let ids = (1...10).map { 0x1000 + $0 }
        model.ignoreAllExcept(ids + [0x0100], keepId: "QBXFvg", localCount: 27)
        XCTAssertEqual(sentMutes().map(\.0), Array(repeating: P.MUTE_IGNORE, count: 4))
        XCTAssertEqual(sentMutes().map(\.1), Array(ids.prefix(Model.maxPendingFilters)))
        XCTAssertTrue(log.debugs.contains { $0.hasPrefix("mute all except QBXFvg: 27 muted in the app; STEER_MUTE mute queued for 10 src_id(s)") })
        var st = model.snapshot().ignoreAll!
        XCTAssertEqual(st.queued, 6); XCTAssertEqual(st.waiting, 4); XCTAssertTrue(st.active)
        var stored = 1
        for id in ids {
            if id == 0x1003 { filterAck(op: P.FILTER_OP_ADD, ok: 0, stored: stored, srcId: id) }
            else { stored += 1; filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: stored, srcId: id) }
        }
        XCTAssertEqual(sentMutes().count, 10)
        st = model.snapshot().ignoreAll!
        XCTAssertFalse(st.active)
        XCTAssertEqual(st.saved, ids.filter { $0 != 0x1003 })
        XCTAssertEqual(st.refused, 1)
        XCTAssertEqual(model.snapshot().podListStored, 10)
        XCTAssertEqual(
            model.snapshot().filterMessage,
            "Mute all except: 9 muted on the Drone Pod, 1 refused (not heard by the pod in the last 60 s) (list 10 of 32)."
        )
        XCTAssertTrue(log.debugs.contains { $0.hasPrefix("ignore all except: done: Mute all except: 9 muted") })
        sender.sent.removeAll()
        model.restoreIgnoreAll()
        let kept = ids.filter { $0 != 0x1003 }
        XCTAssertEqual(sentMutes().map(\.1), Array(kept.prefix(4)))
        for id in kept { stored -= 1; filterAck(op: P.FILTER_OP_REMOVE, ok: 1, stored: stored, srcId: id) }
        XCTAssertEqual(sentMutes().map(\.1), kept)
        XCTAssertTrue(sentMutes().allSatisfy { $0.0 == P.MUTE_UNIGNORE && $0.1 != 0x0100 })
        XCTAssertEqual(model.snapshot().savedIgnores, [0x0100])
        st = model.snapshot().ignoreAll!
        XCTAssertTrue(st.saved.isEmpty); XCTAssertEqual(st.removed, 9); XCTAssertTrue(st.restoring)
        XCTAssertEqual(model.snapshot().filterMessage, "Removed 9 muted source(s) from the Drone Pod.")
    }

    func testIgnoreAllExceptStopsAtThePodsListLimit() {
        readyPod0109()
        model.ignoreSourceSaved(0x0100)
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 30, srcId: 0x0100)
        sender.sent.removeAll()
        model.ignoreAllExcept((1...6).map { 0x2000 + $0 }, keepId: "QBXFvg", localCount: 6)
        XCTAssertEqual(sentMutes().map(\.1), [0x2001, 0x2002])
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 31, srcId: 0x2001)
        filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: 32, srcId: 0x2002)
        let st = model.snapshot().ignoreAll!
        XCTAssertEqual(sentMutes().count, 2)
        XCTAssertEqual(st.overLimit, 4)
        XCTAssertFalse(st.active)
        XCTAssertTrue(model.snapshot().filterMessage!.contains("4 left off (its list holds 32)"))
        XCTAssertTrue(log.debugs.contains("ignore all except: the Drone Pod's list is full (32 entries); 4 not sent"))
    }

    func testIgnoreAllExceptTimeoutsAndLinkLoss() {
        readyPod0109()
        model.ignoreAllExcept((1...6).map { 0x3000 + $0 }, keepId: "QBXFvg", localCount: 6)
        XCTAssertEqual(sentMutes().count, 4)
        advance(Model.filterAckTimeoutMs + 1000)
        XCTAssertEqual(sentMutes().count, 6)
        XCTAssertEqual(model.snapshot().ignoreAll!.refused, 4)
        model.detach(sender, reason: "test")
        XCTAssertFalse(model.snapshot().ignoreAll!.active)
        XCTAssertTrue(log.warns.contains { $0.hasPrefix("ignore all except: stopped, 2 request(s) dropped: the link to the Desk Pod was lost") })
    }


    // MARK: Re-pair broadcasts; no automatic pairing or stored-pod change

    let newPod: UInt32 = 0x4A5C_BDB0
    let newPodId: UInt32 = 0x6C43_C883
    let thirdPod: UInt32 = 0x0BAD_BEEF

    private func liveHealth(_ from: UInt32, _ podId: UInt32, confirmed: UInt8 = 1, role: Int = P.roleStarboard, backlog: Bool = false) {
        var p = [UInt8](repeating: 0, count: 44)
        P.putU32(&p, 0, 500); p[4] = 0x0E; p[5] = 0x01; p[6] = UInt8(role); p[8] = confirmed; p[39] = 1
        podSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: podSeq, podId: podId, payload: p)), meta: meta(from, backlog: backlog))
    }

    func testRc36SavedHintAdoptsOnTheFirstLiveSteer() throws {
        ready()
        model.restorePairedPod(Model.PairedPod(node: newPod, podId: newPodId, devA: 0x1111, devB: 0x2222))
        XCTAssertNil(model.snapshot().pairedPod)
        log.debugs.removeAll()
        sender.sent.removeAll()
        model.onFrame(steerFrame(podId: newPodId), meta: meta(newPod))
        // A saved hint alone does not adopt; only the Desk Pod's POD_KEYS table does.
        XCTAssertNil(model.snapshot().pairedPod)
        deliverPodKeys([(newPod, 3, 0, 0, 1)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, newPod)
        XCTAssertEqual(model.snapshot().pairedPod?.podId, newPodId)
        XCTAssertEqual(model.snapshot().pairedPod?.devA, 0x1111)
        XCTAssertEqual(model.snapshot().pairedPod?.devB, 0x2222)
        XCTAssertTrue(sender.sent.contains { (try? P.decodeFrame($0.1))?.type == P.SCAN_CFG })
    }

    func testRc36ConfirmedHealthBeforeTheDeskNodeIsKnownAdoptsOnConfigure() {
        let localLog = BtrxTestLogger()
        var t: Int64 = 50_000
        var got: [Model.PairedPod] = []
        let fresh = Model(log: localLog, clock: { t }, onPaired: { got.append($0) })
        let link = FakeSender()
        fresh.attach(link)
        fresh.setLink(Model.LinkStatus(kind: .bluetooth, phase: .ready))
        var payload = [UInt8](repeating: 0, count: 44)
        P.putU32(&payload, 0, 31)
        payload[4] = 0x0E
        payload[5] = 0x01
        payload[6] = UInt8(P.roleStarboard)
        payload[8] = 1
        payload[39] = 1
        fresh.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: 1, podId: newPodId, payload: payload)),
                      meta: BtrxRadioMeta(fromNode: newPod, toNode: 0xFFFF_FFFF, rxRssi: -40, rxSnr: 8, arrivalMs: t, backlog: false))
        XCTAssertNil(fresh.snapshot().pairedPod)
        fresh.onConfigured(localNode: desk)
        // A confirmed HEALTH never adopts, even once the Desk Pod node is known.
        XCTAssertNil(fresh.snapshot().pairedPod)
        XCTAssertFalse(localLog.debugs.contains { $0.contains("pairing: adopted") })
        XCTAssertEqual(got.count, 0)
    }

    func testEmptyPodKeysTableIsNotAuthority() {
        ready()
        deliverPodKeys([])
        liveHealth(newPod, newPodId, confirmed: 1)
        XCTAssertNil(model.snapshot().pairedPod, "empty table is authoritative: nothing paired")
        XCTAssertNil(model.snapshot().dronePodHealth)
        deliverPodKeys([])
        XCTAssertNil(model.snapshot().pairedPod)

        model.forgetPairedPod()
        model.detach(sender, reason: "reset")
        let next = FakeSender()
        model.attach(next)
        model.onConfigured(localNode: desk)
        model.noteLookForDeskPods()
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .ready))
        model.restorePairedPod(Model.PairedPod(node: newPod, podId: newPodId, devA: 0x1111, devB: 0x2222))
        model.onFrame(steerFrame(podId: newPodId), meta: meta(newPod))
        XCTAssertNil(model.snapshot().pairedPod, "a saved hint is not adopted without a table")
        deliverPodKeys([])
        XCTAssertNil(model.snapshot().pairedPod, "empty table does not adopt the hint")
        deliverPodKeys([(newPod, 3, 0, 0, 0)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, newPod, "a table listing the hint pod adopts it")
    }

    func testRepairAlwaysBroadcastsPairOpenAndAcceptsAnyPod() throws {
        installCommitted()
        podHealth(0x010E)
        liveHealth(newPod, newPodId)
        sender.sent.removeAll()
        model.repairDronePod()
        XCTAssertEqual(sender.sent[0].0, 0xFFFF_FFFF)
        let open = try P.decodeFrame(sender.sent[0].1)
        XCTAssertEqual(open.type, P.PAIR_OPEN); XCTAssertEqual(open.podId, 0); XCTAssertTrue(open.payload.isEmpty)
        XCTAssertEqual(sender.sent[1].0, desk)
        XCTAssertTrue(log.debugs.contains { $0.contains("PAIR_OPEN broadcast on channel 0") })
        XCTAssertTrue(BtrxDeskPodText.repairPodMessage(model.snapshot()).contains("Nod the Drone Pod"))
        XCTAssertFalse(BtrxDeskPodText.repairPodMessage(model.snapshot()).contains(BtrxClient.nodeName(pod0106.node)))
        deskPair(1)
        XCTAssertEqual(model.snapshot().pairing.message, "Nod the drone pod twice.")
        pairReq(from: newPod)   // whichever pod answers may be paired
        XCTAssertEqual(step, .podFound)
        XCTAssertEqual(model.snapshot().pairing.candidate?.node, newPod)
        model.confirmPod()
        pairAck(from: newPod)
        keyAck(from: newPod)
        XCTAssertEqual(step, .paired)
        let now0 = try XCTUnwrap(model.snapshot().pairedPod)
        XCTAssertEqual(now0.node, newPod)
        XCTAssertEqual(now0.podId, P.podId(forDevA: 0x4C8C_125B))
        XCTAssertEqual(paired.last, now0)
        sender.sent.removeAll()
        XCTAssertTrue(model.sendTimePing(pingSeq: 1, t1Ms: 1234))
        XCTAssertEqual(sender.sent[0].0, newPod)
        XCTAssertEqual(try P.decodeFrame(sender.sent[0].1).podId, now0.podId)
    }

    func testSilenceDoesNotChangeTheRememberedPodAndAnyFrameCountsAsHeard() throws {
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .ready))
        installCommitted()
        advance(200_000)
        liveHealth(newPod, newPodId)
        advance(60_000)
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        XCTAssertTrue(paired.isEmpty)   // onPaired not called (no auto-adopt)
        XCTAssertTrue(model.snapshot().pairedPodQuiet)
        // A STEER from the remembered node (not only HEALTH) clears the offline hint.
        model.onFrame(steerFrame(), meta: meta(pod))
        XCTAssertFalse(model.snapshot().pairedPodQuiet)
        sender.sent.removeAll()
        advance(1_000)
        liveHealth(thirdPod, 0x1111_2222)
        advance(1_000)
        XCTAssertTrue(try sender.sent.map { try P.decodeFrame($0.1).type }.allSatisfy { $0 != P.PAIR_OPEN })
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
    }

    func testNodPromptStaysForEveryPairingIncludingRepair() {
        // A non-empty table is on this link, so one confirmed HEALTH is not the fallback.
        // An empty table is not authority and would adopt this HEALTH.
        deliverPodKeys([(thirdPod, 1, 0, 0, 0)])
        liveHealth(pod, 0x45D3_5AF0, confirmed: 1)
        model.startPairing()
        deskPair(1)
        XCTAssertEqual(model.snapshot().pairing.message, "Nod the drone pod twice.")
        advance(60_000)
        XCTAssertTrue(model.snapshot().pairing.message.contains("Nod the drone pod twice within the window."), model.snapshot().pairing.message)
        XCTAssertFalse(model.snapshot().pairing.message.contains("ignores nods"))
        model.clearPairingResult()
        installCommitted()
        model.repairDronePod()
        deskPair(1)
        XCTAssertEqual(model.snapshot().pairing.message, "Nod the drone pod twice.")
        XCTAssertEqual(BtrxDeskPodText.steps(model.snapshot().pairing)[1].title, "Nod the drone pod twice")
        advance(60_000)
        XCTAssertTrue(model.snapshot().pairing.message.contains("Nod the drone pod twice within the window."), model.snapshot().pairing.message)
        XCTAssertFalse(model.snapshot().pairing.message.contains("ignores nods"))
    }

    func testHealthWaitNodFlagIsShownDuringPairingAndDoesNotChangeTheStoredPod() throws {
        installCommitted()
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        model.repairDronePod()
        deskPair(1, seconds: 60)
        XCTAssertEqual(step, .waitNod)
        XCTAssertEqual(model.snapshot().pairing.message, "Nod the drone pod twice.")
        XCTAssertFalse(model.snapshot().dronePodWaitingForNod)
        var p = [UInt8](repeating: 0, count: 44)
        P.putU32(&p, 0, 500); p[4] = 0x0F; p[5] = 0x01; p[6] = UInt8(P.roleStarboard); p[8] = 1
        p[9] = UInt8(P.FLAG_WAIT_NOD | P.FLAG_SCANNING)
        podSeq += 1
        model.onFrame(try P.decodeFrame(P.encodeFrame(P.HEALTH, seq: podSeq, podId: pod0106.podId, payload: p)), meta: meta(pod))
        XCTAssertTrue(model.snapshot().dronePodWaitingForNod)
        XCTAssertEqual(model.snapshot().pairing.message, "Nod the drone pod twice. \(BtrxDeskPodText.waitingForNod)")
        XCTAssertTrue(BtrxDeskPodText.steps(model.snapshot().pairing, waitingForNod: true)[1].detail.contains(BtrxDeskPodText.waitingForNod))
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        XCTAssertEqual(try sender.sent.filter { try P.decodeFrame($0.1).type == P.PAIR_OPEN }.count, 1)
        p[9] = UInt8(P.FLAG_SCANNING)
        podSeq += 1
        model.onFrame(try P.decodeFrame(P.encodeFrame(P.HEALTH, seq: podSeq, podId: pod0106.podId, payload: p)), meta: meta(pod))
        XCTAssertFalse(model.snapshot().dronePodWaitingForNod)
        XCTAssertEqual(model.snapshot().pairing.message, "Nod the drone pod twice.")
    }

    func testWaitNodFlagOnAnotherPodDuringRepairIsShownWithoutAdoptingIt() throws {
        installCommitted()
        model.repairDronePod()
        deskPair(1, seconds: 60)
        var p = [UInt8](repeating: 0, count: 44)
        P.putU32(&p, 0, 500); p[4] = 0x0F; p[5] = 0x01; p[6] = UInt8(P.roleStarboard); p[8] = 1
        p[9] = UInt8(P.FLAG_WAIT_NOD)
        podSeq += 1
        model.onFrame(try P.decodeFrame(P.encodeFrame(P.HEALTH, seq: podSeq, podId: newPodId, payload: p)), meta: meta(newPod))
        XCTAssertTrue(model.snapshot().dronePodWaitingForNod)
        XCTAssertEqual(model.snapshot().pairing.message, "Nod the drone pod twice. \(BtrxDeskPodText.waitingForNod)")
        XCTAssertEqual(model.snapshot().pairedPod, pod0106) // not adopted
        XCTAssertTrue(paired.isEmpty)
        XCTAssertEqual(try sender.sent.filter { try P.decodeFrame($0.1).type == P.PAIR_OPEN }.count, 1)
    }

    // MARK: build 0x010F at 24daaf2: key wait from confirm; pairing held; no key reset

    private func elapse(_ ms: Int64) { now += ms }

    private func heldDesk(podId: UInt32 = 0) -> P.RoleReport {
        P.RoleReport(role: P.roleDeskPod, source: P.roleSrcDefault, confirmed: 0, flags: P.FLAG_PAIRING_HELD,
                     buildHash: 0x010F, devId: 1, peerId: 0, podId: podId, imuWhoami: 0, txPolicy: 2)
    }

    private func deskHealthFlags(_ flags: Int) {
        var payload = [UInt8](repeating: 0, count: 30)
        payload[6] = UInt8(P.roleDeskPod)
        payload[9] = UInt8(flags & 0xFF)
        payload[10] = UInt8((flags >> 8) & 0xFF)
        deskSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: deskSeq, payload: payload)), meta: meta(desk))
    }

    private func stageFirstPod() {
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod(); pairAck()
    }

    private func stageReplacement() {
        installCommitted()
        model.repairDronePod()
        deskPair(1)
        pairReq(from: newPod)
        model.confirmPod()
        pairAck(from: newPod)
    }

    private func sentTypes() throws -> [Int] { try sender.sent.map { try P.decodeFrame($0.1).type } }

    func testNothingSendsKeyResetOrStartsPairingOnItsOwn() throws {
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .ready))
        installCommitted()
        sender.sent.removeAll()
        model.attach(sender)
        model.onConfigured(localNode: desk)
        model.tick()
        podHealth(0x010F, size: 60) { $0[59] = UInt8(P.KEY_STATE_RESERVED3) }
        advance(5_000)
        model.onFrame(steerFrame(podId: 0x1111_1111), meta: meta(pod))
        liveHealth(newPod, newPodId)
        advance(1_000)
        let types = try sentTypes()
        XCTAssertFalse(types.contains(P.KEY_RESET) || types.contains(P.B_CFG) || types.contains(P.PAIR_OPEN) || types.contains(P.ROLE_SET))
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        XCTAssertEqual(step, .idle)
    }

    func testKeyWaitIsSixtySecondsFromTheFirstConfirm() throws {
        model.startPairing(); deskPair(1); pairReq()
        model.confirmPod()
        let first = try sentTypes().filter { $0 == P.PAIR_CONFIRM }.count
        elapse(20_000)
        pairReq()
        XCTAssertEqual(try sentTypes().filter { $0 == P.PAIR_CONFIRM }.count, first + 1)
        elapse(30_000)
        XCTAssertEqual(step, .confirming)
        pairAck()
        XCTAssertEqual(step, .waitKey)
        pairReq()
        XCTAssertEqual(try sentTypes().filter { $0 == P.PAIR_CONFIRM }.count, first + 1)
        advance(9_000)
        XCTAssertEqual(step, .waitKey)
        advance(1_000)
        let p = model.snapshot().pairing
        XCTAssertEqual(p.step, .failed)
        XCTAssertEqual(p.failedAt, .waitKey)
        XCTAssertEqual(p.message, BtrxDeskPodText.keyTimeoutNone)
        XCTAssertNil(model.snapshot().pairedPod)
    }

    func testPairAckFiftySecondsAfterConfirmLeavesAboutTenSeconds() {
        installCommitted()
        model.repairDronePod()
        deskPair(1)
        pairReq(from: newPod)
        model.confirmPod()
        elapse(50_000)
        pairAck(from: newPod)
        XCTAssertEqual(step, .waitKey)
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        advance(9_000)
        XCTAssertEqual(step, .waitKey)
        advance(1_000)
        XCTAssertEqual(step, .failed)
        XCTAssertEqual(model.snapshot().pairing.message, BtrxDeskPodText.keyTimeoutKept)
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        XCTAssertTrue(paired.isEmpty)
    }

    func testKeyAck2WhileWaitingShowsTheSaveFailedRetry() {
        stageReplacement()
        keyAck(status: P.KEY_ACK_REFUSED, from: newPod)
        XCTAssertEqual(step, .waitKey)
        XCTAssertEqual(model.snapshot().pairing.message, BtrxDeskPodText.keyRetry)
        XCTAssertTrue(model.snapshot().pairing.message.contains("refused or the save failed"))
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        keyAck(status: 3, from: newPod)
        keyAck(status: 4, from: newPod)
        XCTAssertEqual(step, .waitKey)
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        XCTAssertTrue(paired.isEmpty)
        keyAck(from: newPod)
        XCTAssertEqual(step, .paired)
        XCTAssertEqual(model.snapshot().pairedPod?.node, newPod)
    }

    func testRole3WithPairingHeldIsNotANewDeskPod() {
        let report = heldDesk(podId: 0)
        XCTAssertTrue(P.isFaultedDronePodAppearingAsDesk(report))
        model.onLocalRoleReport(report)
        let s = model.snapshot()
        XCTAssertEqual(s.role?.podId, 0)
        XCTAssertEqual(
            BtrxDeskPodText.roleLine(s),
            "Role: Desk Pod (pairing held: this board has a pairing for a different role, a hardware fault). It is not a new Desk Pod."
        )
        XCTAssertEqual(s.pairing.step, .idle)
        XCTAssertTrue(sender.sent.isEmpty)
        XCTAssertNil(s.pairedPod)
        let port = P.RoleReport(role: P.rolePort, source: report.source, confirmed: report.confirmed, flags: report.flags,
                                buildHash: report.buildHash, devId: report.devId, peerId: report.peerId, podId: report.podId,
                                imuWhoami: report.imuWhoami, txPolicy: report.txPolicy)
        var shown = s
        shown.role = port
        XCTAssertEqual(
            BtrxDeskPodText.roleLine(shown),
            "Role: port (pairing held: this board has a pairing for a different role, a hardware fault)."
        )
    }

    func testDeskPairingHeldDuringWaitKeyFailsImmediatelyAndKeepsThePod() {
        stageReplacement()
        XCTAssertEqual(step, .waitKey)
        model.onLocalRoleReport(heldDesk())
        let p = model.snapshot().pairing
        XCTAssertEqual(p.step, .failed)
        XCTAssertEqual(p.message, BtrxDeskPodText.keyNoSetHeld)
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        XCTAssertTrue(paired.isEmpty)
    }

    func testDeskHealthPairingHeldDuringWaitKeyFailsImmediately() {
        stageFirstPod()
        deskHealthFlags(P.FLAG_PAIRING_HELD)
        XCTAssertEqual(step, .failed)
        XCTAssertEqual(model.snapshot().pairing.message, BtrxDeskPodText.keyNoSetHeldNone)
        XCTAssertNil(model.snapshot().pairedPod)
        XCTAssertTrue(BtrxDeskPodText.healthLines(model.snapshot()).contains(BtrxDeskPodText.pairingHeld))
    }

    func testConfirmWithPairingHeldDoesNotSendPairConfirm() throws {
        model.startPairing(); deskPair(1); pairReq()
        model.onLocalRoleReport(heldDesk())
        sender.sent.removeAll()
        model.confirmPod()
        XCTAssertEqual(step, .failed)
        XCTAssertEqual(model.snapshot().pairing.message, BtrxDeskPodText.keyNoSetHeldNone)
        let types = try sentTypes()
        XCTAssertFalse(types.contains(P.PAIR_CONFIRM) || types.contains(P.KEY_RESET))
        XCTAssertNil(model.snapshot().pairedPod)
    }

    func testDroneHealthPairingHeldIsShownAndDoesNotStartPairing() {
        installCommitted()
        liveHealth(pod, 0x45D3_5AF0, confirmed: 1)
        var payload = [UInt8](repeating: 0, count: 44)
        P.putU32(&payload, 0, 500); payload[4] = 0x0E; payload[5] = 0x01; payload[6] = UInt8(P.roleStarboard); payload[8] = 1
        payload[9] = UInt8(P.FLAG_PAIRING_HELD)
        podSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: podSeq, podId: 0x45D3_5AF0, payload: payload)), meta: meta(pod))
        let lines = BtrxDeskPodText.healthLines(model.snapshot())
        XCTAssertTrue(lines.contains { $0.contains("pairing-held") })
        XCTAssertTrue(lines.contains(BtrxDeskPodText.pairingHeld))
        XCTAssertEqual(model.snapshot().pairing.step, .idle)
    }

    func testPairedPodIdIsAcceptedAndADifferentPodIdIsRefused() {
        let pairedPod = BtrxDeskPodModel.PairedPod(node: pod, podId: 0x45D3_5AF0, devA: 0x4C8C_125B, devB: 0x351C_2971)
        installCommitted()
        model.onFrame(steerFrame(podId: pairedPod.podId), meta: meta(pod))
        XCTAssertEqual(model.snapshot().detectsLastMinute, 1)
        XCTAssertEqual(model.snapshot().pairedPodIdMismatches, 0)
        model.onFrame(steerFrame(podId: 0x1111_1111), meta: meta(pod))
        XCTAssertEqual(model.snapshot().detectsLastMinute, 1)
        XCTAssertEqual(model.snapshot().pairedPodIdMismatches, 1)
        XCTAssertEqual(model.snapshot().lastMismatchPodId, 0x1111_1111)
    }

    func testSnapshotHasNoKeyReset() {
        let names = Mirror(reflecting: Model.Snapshot()).children.compactMap(\.label)
        XCTAssertFalse(names.contains { $0.localizedCaseInsensitiveContains("keyReset") })
    }

    func testPairAckDoesNotPersistOrSwitchThePod() throws {
        stageReplacement()
        XCTAssertEqual(step, .waitKey)
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        XCTAssertTrue(paired.isEmpty)
        sender.sent.removeAll()
        XCTAssertTrue(model.sendTimePing(pingSeq: 1, t1Ms: 1234))
        podHealth(0x0111)
        model.clearSteeringMutes()
        XCTAssertEqual(sender.sent.map(\.0), [pod, pod])
        XCTAssertEqual(try P.decodeFrame(sender.sent[0].1).podId, pod0106.podId)
        XCTAssertEqual(try P.decodeFrame(sender.sent[0].1).type, P.TIME_PING)
        XCTAssertEqual(try P.decodeFrame(sender.sent[1].1).type, P.STEER_MUTE)
    }

    func testKeyAck0CommitsPairingAndSwitchesPod() throws {
        stageReplacement()
        let before = paired.count
        keyAck(from: newPod)
        XCTAssertEqual(step, .paired)
        XCTAssertEqual(model.snapshot().pairing.message, BtrxDeskPodText.repaired)
        let nowPod = try XCTUnwrap(model.snapshot().pairedPod)
        XCTAssertEqual(nowPod.node, newPod)
        XCTAssertEqual(paired.count, before + 1)
        XCTAssertEqual(paired.last, nowPod)
        sender.sent.removeAll()
        XCTAssertTrue(model.sendTimePing(pingSeq: 2, t1Ms: 9))
        XCTAssertEqual(sender.sent[0].0, newPod)
        XCTAssertEqual(try P.decodeFrame(sender.sent[0].1).podId, nowPod.podId)
    }

    func testKeyAck0AfterLostPairAckStillCommits() {
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod()
        XCTAssertEqual(step, .confirming)
        keyAck()
        let done = model.snapshot()
        XCTAssertEqual(done.pairing.step, .paired)
        XCTAssertNil(done.pairing.aOk)
        XCTAssertNil(done.pairing.bOk)
        XCTAssertEqual(done.pairing.message, BtrxDeskPodText.pairedOK)
        XCTAssertEqual(done.pairedPod?.node, pod)
        XCTAssertEqual(paired.count, 1)
    }

    func testPairingWithoutKeyAckKeepsPreviousPodAfter60s() {
        stageReplacement()
        advance(Model.keyWaitMs)
        let p = model.snapshot().pairing
        XCTAssertEqual(p.step, .failed)
        XCTAssertEqual(p.failedAt, .waitKey)
        XCTAssertEqual(p.message, BtrxDeskPodText.keyTimeoutKept)
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        XCTAssertTrue(paired.isEmpty)
    }

    func testPairingWithoutKeyAckAndNoStoredPodStaysUnpaired() {
        stageFirstPod()
        advance(Model.keyWaitMs)
        let p = model.snapshot().pairing
        XCTAssertEqual(p.step, .failed)
        XCTAssertEqual(p.message, BtrxDeskPodText.keyTimeoutNone)
        XCTAssertNil(model.snapshot().pairedPod)
        XCTAssertTrue(paired.isEmpty)
    }

    func testKeyAckFromAnotherNodeIsIgnored() {
        stageReplacement()
        keyAck(from: thirdPod)
        keyAck(from: newPod, podId: 0x99)
        XCTAssertEqual(step, .waitKey)
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        XCTAssertTrue(paired.isEmpty)
        XCTAssertTrue(log.debugs.contains { $0.contains("KEY_ACK") && $0.contains("ignored") })
    }

    func testKeyAck2WhileStagedKeepsWaiting() {
        stageReplacement()
        keyAck(status: P.KEY_ACK_REFUSED, from: newPod)
        XCTAssertEqual(step, .waitKey)
        XCTAssertEqual(model.snapshot().pairing.message, BtrxDeskPodText.keyRetry)
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
        keyAck(from: newPod)
        XCTAssertEqual(step, .paired)
        XCTAssertEqual(model.snapshot().pairedPod?.node, newPod)
    }

    func testPairAckBOkWording() {
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod(); pairAck(1, 0)
        XCTAssertEqual(step, .waitKey)
        XCTAssertEqual(model.snapshot().pairing.message, BtrxDeskPodText.waitKey)
        XCTAssertEqual(
            "The Drone Pod accepted the pairing. Port board heard on the cable in the last 3 s: no.",
            BtrxDeskPodText.steps(model.snapshot().pairing)[3].detail)
        var yes = Model.Pairing(); yes.aOk = 1; yes.bOk = 1
        XCTAssertEqual(
            "The Drone Pod accepted the pairing. Port board heard on the cable in the last 3 s: yes.",
            BtrxDeskPodText.steps(yes)[3].detail)
        var missing = Model.Pairing(); missing.aOk = 1
        XCTAssertEqual("The Drone Pod accepted the pairing.", BtrxDeskPodText.steps(missing)[3].detail)
        XCTAssertNil(model.snapshot().pairedPod)
        keyAck()
        XCTAssertEqual(model.snapshot().pairing.message, BtrxDeskPodText.pairedPortQuiet)
        XCTAssertFalse(model.snapshot().pairing.message.contains("B_CFG"))
        XCTAssertTrue(log.debugs.contains { $0.contains("last 3 s") })
        XCTAssertFalse(model.snapshot().pairing.message.contains("5 s"))
    }

    func testHealthPairingFlagShownWhileStaged() {
        stageReplacement()
        var p = [UInt8](repeating: 0, count: 44)
        P.putU32(&p, 0, 500); p[4] = 0x0F; p[5] = 0x01; p[6] = UInt8(P.roleStarboard); p[8] = 1
        p[9] = UInt8(P.FLAG_PAIRING)
        podSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: podSeq, podId: newPodId, payload: p)), meta: meta(newPod))
        let s = model.snapshot()
        XCTAssertTrue(s.dronePodStaged)
        XCTAssertEqual(s.pairedPod, pod0106)
        XCTAssertTrue(paired.isEmpty)
        XCTAssertTrue(BtrxDeskPodText.steps(s.pairing, staged: true)[4].detail.contains(BtrxDeskPodText.staged))
        p[9] = 0
        podSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: podSeq, podId: newPodId, payload: p)), meta: meta(newPod))
        XCTAssertFalse(model.snapshot().dronePodStaged)
        XCTAssertEqual(model.snapshot().pairedPod, pod0106)
    }

    func testRepairKeepsOldPodUntilKeyAck() throws {
        stageReplacement()
        let confirms = try sender.sent.filter { try P.decodeFrame($0.1).type == P.PAIR_CONFIRM }.count
        pairReq(from: newPod)
        XCTAssertEqual(try sender.sent.filter { try P.decodeFrame($0.1).type == P.PAIR_CONFIRM }.count, confirms)
        sender.sent.removeAll()
        XCTAssertTrue(model.sendTimePing(pingSeq: 4, t1Ms: 8))
        XCTAssertEqual(sender.sent[0].0, pod)
        XCTAssertEqual(try P.decodeFrame(sender.sent[0].1).podId, pod0106.podId)
        keyAck(from: newPod)
        XCTAssertEqual(model.snapshot().pairedPod?.node, newPod)
    }

    func testNoAppCodeSendsRoleSetOrPairConfirmZero() throws {
        var root = URL(fileURLWithPath: #filePath)
        for _ in 0..<4 { root.deleteLastPathComponent() }
        let fm = FileManager.default
        var hits: [String] = []
        for rel in ["apple/Sources", "apple/App"] {
            let dir = root.appendingPathComponent(rel)
            guard let en = fm.enumerator(at: dir, includingPropertiesForKeys: nil) else { continue }
            for case let url as URL in en where url.pathExtension == "swift" {
                let lines = try String(contentsOf: url, encoding: .utf8).split(separator: "\n", omittingEmptySubsequences: false)
                for (i, raw) in lines.enumerated() {
                    let code = String(raw.split(separator: "/", maxSplits: 1, omittingEmptySubsequences: false).first ?? "")
                        .trimmingCharacters(in: .whitespaces)
                    if code.isEmpty || code.hasPrefix("*") || code.hasPrefix("/*") || code.hasPrefix("//") { continue }
                    let role = code.contains("ROLE_SET") && !code.contains("let ROLE_SET") && !code.contains("ROLE_SET:")
                    let confirm0 = code.range(of: #"confirm\s*=\s*0"#, options: .regularExpression) != nil
                        || code.range(of: #"confirm\s*:\s*0"#, options: .regularExpression) != nil
                    let resetSend = code.contains("keyResetFrame") || code.contains("resetPairingKey")
                        || code.contains("encodeFrame(P.KEY_RESET") || code.contains("encodeFrame(KEY_RESET")
                    let bcfgSend = code.contains("encodeFrame(P.B_CFG") || code.contains("encodeFrame(B_CFG") || code.contains("bCfgFrame")
                    if role || confirm0 || resetSend || bcfgSend { hits.append("\(url.lastPathComponent):\(i + 1): \(raw)") }
                }
            }
        }
        XCTAssertEqual(hits, [])
        let screen = try String(contentsOf: root.appendingPathComponent("apple/App/DeskPodView.swift"), encoding: .utf8)
        let wording = try String(contentsOf: root.appendingPathComponent("apple/Sources/R2CCore/Btrx/BtrxDeskPodText.swift"), encoding: .utf8)
        XCTAssertFalse(screen.contains("resetKey"))
        XCTAssertFalse(screen.contains("Reset pairing key"))
        XCTAssertFalse(wording.contains("Reset pairing key"))
        XCTAssertFalse(wording.contains("keyReset"))
    }

    private func orientFrame(fromPodId: UInt32) -> P.Frame {
        podSeq += 1
        return try! P.decodeFrame(P.encodeFrame(P.ORIENT, seq: podSeq, podId: fromPodId, payload: P.fromHex("40e2010087f730d2040040000000000000")))
    }

    private let health63 = P.fromHex("640000000f01020201000001000100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003f73d03")

    func testOrientAndHealthComeOnlyFromThePairedPod() throws {
        ready()
        let before = sender.sent.count
        model.onFrame(orientFrame(fromPodId: 0), meta: meta(pod))
        XCTAssertNil(imu.compass.magUt)
        XCTAssertEqual(before, sender.sent.count)
        installCommitted()
        advance(Model.pairedQuietMs + 1_000)
        XCTAssertTrue(model.snapshot().pairedPodQuiet)
        model.onFrame(orientFrame(fromPodId: pairedPodId), meta: meta(0x2222_3333))
        XCTAssertNil(imu.compass.magUt)
        XCTAssertTrue(model.snapshot().pairedPodQuiet)
        let n = sender.sent.count
        model.onFrame(orientFrame(fromPodId: pairedPodId), meta: meta(pod))
        XCTAssertEqual(48, imu.compass.magUt)
        XCTAssertEqual(123.4, imu.compass.headingDeg!, accuracy: 0.001)
        XCTAssertFalse(model.snapshot().pairedPodQuiet)
        podSeq += 1
        model.onFrame(try P.decodeFrame(P.encodeFrame(P.HEALTH, seq: podSeq, podId: pairedPodId, payload: health63)), meta: meta(pod))
        XCTAssertEqual(0xF7, imu.compass.calStatus)
        XCTAssertEqual(3, imu.compass.hdgQ)
        XCTAssertEqual(true, imu.compass.compassSaved)
        XCTAssertEqual(true, imu.compass.trusted)
        XCTAssertEqual(n, sender.sent.count)
        XCTAssertTrue(sender.sent.allSatisfy { (try? P.decodeFrame($0.1))?.type != P.KEY_RESET && (try? P.decodeFrame($0.1))?.type != P.PAIR_OPEN })
    }

    func testPairingRepairAndCompassNeverSendKeyReset() throws {
        ready()
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod(); pairAck(); keyAck()
        XCTAssertEqual(step, .paired)
        model.repairDronePod()
        deskPair(1)
        pairReq(from: newPod)
        model.confirmPod()
        pairAck(from: newPod)
        keyAck(from: newPod)
        let pairedNow = try XCTUnwrap(model.snapshot().pairedPod)
        XCTAssertEqual(newPod, pairedNow.node)
        let before = sender.sent.count
        model.onFrame(orientFrame(fromPodId: pairedNow.podId), meta: meta(newPod))
        podSeq += 1
        model.onFrame(try P.decodeFrame(P.encodeFrame(P.HEALTH, seq: podSeq, podId: pairedNow.podId, payload: health63)), meta: meta(newPod))
        advance(1_000)
        XCTAssertEqual(before, sender.sent.count)
        model.startImuCalCompass()
        let (to, frame) = lastImuCal()
        XCTAssertEqual(newPod, to)
        XCTAssertEqual(P.IMU_CAL, frame.type)
        XCTAssertEqual(pairedNow.podId, frame.podId)
        XCTAssertEqual(P.IMUCAL_OP_SESSION, Int(frame.payload[0]))
        XCTAssertEqual(2, frame.payload.count)
        let sentAfter = sender.sent.dropFirst(before)
        XCTAssertTrue(sentAfter.allSatisfy {
            guard let t = try? P.decodeFrame($0.1).type else { return false }
            return t != P.PAIR_OPEN && t != P.DESK_PAIR && t != P.PAIR_CONFIRM && t != P.KEY_RESET && t != P.KEY_SET
        })
        let tag = Int(frame.payload[1])
        let open = retagAck(try P.parseImuCalAck(P.fromHex("0407000d0000000000000000000000f401341200")), tag: tag)
        podSeq += 1
        model.onFrame(try P.decodeFrame(P.encodeFrame(P.IMU_CAL_ACK, seq: podSeq, podId: pairedNow.podId, flags: P.F_IS_ACK, payload: P.imuCalAckPayload(open))), meta: meta(newPod))
        XCTAssertEqual(BtrxImuCal.CompassState.OPEN, imu.compass.state)
        let saved = retagAck(try P.parseImuCalAck(P.fromHex("040700350000000000000000000000f703341230")), tag: tag)
        podSeq += 1
        model.onFrame(try P.decodeFrame(P.encodeFrame(P.IMU_CAL_ACK, seq: podSeq, podId: pairedNow.podId, flags: P.F_IS_ACK, payload: P.imuCalAckPayload(saved))), meta: meta(newPod))
        XCTAssertEqual(BtrxImuCal.CompassState.SAVED, imu.compass.state)
        XCTAssertTrue(log.infos.contains { $0.contains("compass session result") })
        XCTAssertTrue(sender.sent.allSatisfy { (try? P.decodeFrame($0.1))?.type != P.KEY_RESET })
        XCTAssertEqual(P.roleDroneImuFault, 4)
    }

    func testRole4IsADroneImuFaultAndNotADeskPod() throws {
        let report = try P.parseRoleReport(P.fromHex("04030009020f01ddccbbaa0000000000000000a000"))
        XCTAssertFalse(P.isFaultedDronePodAppearingAsDesk(report))
        XCTAssertEqual("not a Desk Pod (role=4 (drone-imu-fault, fault=IMU but no cable peer))", P.notDeskPodReason(report))
        model.onLocalRoleReport(report)
        let s = model.snapshot()
        XCTAssertEqual(
            "Role: drone-imu-fault (hardware fault: IMU but no cable peer). This is a Drone Pod board, not a Desk Pod; it is not transmitting. Fix the IMU board or cable.",
            BtrxDeskPodText.roleLine(s))
        XCTAssertEqual(Model.PairStep.idle, s.pairing.step)
        XCTAssertNil(s.pairedPod)
        XCTAssertTrue(sender.sent.isEmpty)
        XCTAssertFalse(s.role!.role == P.roleDeskPod)
    }

    // MARK: per-pod keys (build 0x010F)

    /// (node, ch, keyId, pendCh, state)
    private func deliverPodKeys(_ entries: [(UInt32, Int, UInt32, Int, Int)], flags: Int = 0, legacy: UInt32 = 0,
                                from: UInt32? = nil, backlog: Bool = false) {
        var p = [UInt8](repeating: 0, count: 12 + 11 * entries.count)
        p[0] = 1
        p[1] = UInt8(flags)
        p[2] = 6
        P.putU32(&p, 3, legacy)
        p[11] = UInt8(entries.count)
        for (i, e) in entries.enumerated() {
            let o = 12 + 11 * i
            P.putU32(&p, o, e.0)
            p[o + 4] = UInt8(e.1)
            P.putU32(&p, o + 5, e.2)
            p[o + 9] = UInt8(e.3)
            p[o + 10] = UInt8(e.4)
        }
        deskSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.POD_KEYS, seq: deskSeq, payload: p)), meta: meta(from ?? desk, backlog: backlog))
    }

    private func pingChannel() -> Int? {
        let n = sender.sent.count
        guard model.sendTimePing(pingSeq: 1, t1Ms: 1) else { return nil }
        return sender.sent.last.map { sender.sent.count > n ? $0.2 : nil } ?? nil
    }

    func testOnConfiguredRequestsPodKeysOnceAndDoesNotWait() throws {
        sender.sent.removeAll()
        model.onConfigured(localNode: desk)
        XCTAssertEqual(sender.sent.count, 1)
        XCTAssertEqual(sender.sent[0].0, desk)
        XCTAssertEqual(sender.sent[0].2, 0)
        let f = try P.decodeFrame(sender.sent[0].1)
        XCTAssertEqual(f.type, P.POD_KEYS)
        XCTAssertEqual(f.podId, 0)
        XCTAssertTrue(f.payload.isEmpty)
        advance(120_000)
        XCTAssertEqual(sender.sent.count, 1)
    }

    func testCommandsUseThePodChannelAndPairingStaysOnChannel0() throws {
        ready()
        restorePaired()
        podHealth(0x0111)
        model.onFrame(steerFrame(src: 0x0102), meta: meta(pod))
        XCTAssertEqual(pingChannel(), 0)
        model.startImuCal()
        XCTAssertEqual(sender.sent.last?.2, 0)
        XCTAssertEqual(try P.decodeFrame(sender.sent.last!.1).type, P.IMU_CAL)
        model.cancelImuCal()
        model.muteSteeringSource()
        XCTAssertEqual(sender.sent.last?.0, pod)
        XCTAssertEqual(sender.sent.last?.2, 0)
        model.clearSteeringMutes()
        XCTAssertEqual(sender.sent.last?.2, 0)

        // State 2 is not a working key: channel 0, and it is not in the previous set.
        deliverPodKeys([(pod, 9, 0, 9, 2)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
        XCTAssertEqual(forgotten, 0)
        XCTAssertEqual(pingChannel(), 0)
        deliverPodKeys([])
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
        XCTAssertEqual(forgotten, 0)

        deliverPodKeys([(pod, 4, 0xA9D2_CBC5, 0, 0), (otherPod, 3, 1, 0, 0)])
        XCTAssertEqual(pingChannel(), 4)
        model.muteSteeringSource()
        XCTAssertEqual(sender.sent.last?.2, 4)
        model.clearSteeringMutes()
        XCTAssertEqual(sender.sent.last?.2, 4)
        model.startImuCal()
        XCTAssertEqual(sender.sent.last?.2, 4)
        model.cancelImuCal()

        // PAIR_CONFIRM and PAIR_OPEN stay on 0 even though this node is in the map.
        sender.sent.removeAll()
        model.repairDronePod()
        XCTAssertEqual(sender.sent[0].0, 0xFFFF_FFFF)
        XCTAssertEqual(sender.sent[0].2, 0)
        XCTAssertEqual(try P.decodeFrame(sender.sent[0].1).type, P.PAIR_OPEN)
        XCTAssertEqual(sender.sent[1].0, desk)
        XCTAssertEqual(sender.sent[1].2, 0)
        XCTAssertEqual(try P.decodeFrame(sender.sent[1].1).type, P.DESK_PAIR)
        deskPair(1)
        pairReq()
        model.confirmPod()
        let confirm = try XCTUnwrap(sender.sent.last)
        XCTAssertEqual(confirm.0, pod)
        XCTAssertEqual(confirm.2, 0)
        XCTAssertEqual(try P.decodeFrame(confirm.1).type, P.PAIR_CONFIRM)
        XCTAssertEqual(pingChannel(), 4)

        // The whole map is replaced. State 1 stays on its ch. A node left out is not merged back.
        deliverPodKeys([(pod, 2, 0xA9D2_CBC5, 1, 1)])
        XCTAssertEqual(pingChannel(), 2)
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)

        // Flags bit 1 is ignored. Channel 0 in state 0 is stored (sending on 0).
        let warns = log.warns.count
        deliverPodKeys([(pod, 0, 0xA9D2_CBC5, 0, 0)], flags: 0x02)
        XCTAssertEqual(log.warns.count, warns)
        XCTAssertEqual(pingChannel(), 0)
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
    }

    func testAMissingPodIsUnpairedOnlyWhenItWasListed() throws {
        ready()
        restorePaired()
        let before = model.snapshot()
        // Committed by KEY_ACK and never listed: a table that omits it does not clear it.
        deliverPodKeys([], flags: P.POD_KEYS_LEGACY, legacy: 0xA9D2_CBC5)
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
        XCTAssertEqual(forgotten, 0)
        XCTAssertFalse(log.infos.contains { $0.contains("left the Desk Pod key table") })

        // Never listed (legacy shared key): a table that lacks it does not clear it.
        deliverPodKeys([(otherPod, 3, 1, 0, 0)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
        XCTAssertEqual(pingChannel(), 0)

        // State 2 only, then missing: not in the node→ch map, so not cleared.
        deliverPodKeys([(pod, 1, 0, 1, 2)])
        deliverPodKeys([])
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
        XCTAssertEqual(forgotten, 0)

        // Listed in state 0 with ch 0, then absent: that is a drop. ch 0 was stored.
        deliverPodKeys([(pod, 0, 0xA9D2_CBC5, 0, 0), (otherPod, 3, 1, 0, 1)])
        XCTAssertEqual(pingChannel(), 0)
        deliverPodKeys([(otherPod, 5, 1, 0, 0)])
        let after = model.snapshot()
        XCTAssertNil(after.pairedPod)
        XCTAssertEqual(forgotten, 1)
        XCTAssertTrue(after.savedIgnores.isEmpty)
        XCTAssertEqual(after.pairing, before.pairing)
        XCTAssertEqual(after.filterMessage, before.filterMessage)
        XCTAssertEqual(after.buttonNotice, before.buttonNotice)
        XCTAssertEqual(after.deskRestartNotice, before.deskRestartNotice)
        XCTAssertEqual(log.debugs.filter { $0.contains("left the Desk Pod key table") },
                       ["pairing: Drone Pod \(BtrxClient.nodeName(pod)) left the Desk Pod key table; unpaired in this app"])
        XCTAssertFalse(log.warns.contains { $0.localizedCaseInsensitiveContains("full") })
        XCTAssertFalse(log.infos.contains { $0.localizedCaseInsensitiveContains("full") })
        model.startPairing()
        XCTAssertEqual(step, .openWindow)
        XCTAssertEqual(try P.decodeFrame(sender.sent.last!.1).type, P.DESK_PAIR)
        XCTAssertEqual(sender.sent.last?.2, 0)

        // A non-paired pod leaving the table only changes the map.
        cancelIfNeeded()
        installCommitted()
        let forgottenBefore = forgotten
        deliverPodKeys([(pod, 6, 1, 0, 1), (otherPod, 3, 1, 0, 0)])
        XCTAssertEqual(pingChannel(), 6)
        deliverPodKeys([(pod, 6, 1, 0, 1)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
        XCTAssertEqual(forgotten, forgottenBefore)
        XCTAssertEqual(pingChannel(), 6)
        // Replaced whole: the paired node absent from the next table reverts to channel 0, and the pairing clears.
        deliverPodKeys([(otherPod, 1, 1, 0, 0)])
        XCTAssertNil(model.snapshot().pairedPod)
        installCommitted()
        XCTAssertEqual(pingChannel(), 0)
    }

    func testABadPodKeysTableDoesNotClearTheMap() throws {
        ready()
        restorePaired()
        deliverPodKeys([(pod, 4, 1, 0, 0)])
        let bad = try P.decodeFrame(P.encodeFrame(P.POD_KEYS, payload: [1, 0, 6, 0, 0, 0, 0, 0, 0, 0, 0]))
        model.onFrame(bad, meta: meta(desk))
        XCTAssertEqual(pingChannel(), 4)
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
        XCTAssertTrue(log.warns.contains { $0.hasPrefix("POD_KEYS ignored:") })
        deliverPodKeys([], backlog: true)
        XCTAssertEqual(pingChannel(), 4)
        deliverPodKeys([], from: pod)
        XCTAssertEqual(pingChannel(), 4)
        XCTAssertEqual(forgotten, 0)
    }

    func testTheChannelMapClearsWhenTheLinkResetsTheLocalNode() throws {
        ready()
        restorePaired()
        deliverPodKeys([(pod, 4, 1, 0, 0)])
        XCTAssertEqual(pingChannel(), 4)
        let next = FakeSender()
        model.attach(next)
        model.onConfigured(localNode: desk)
        XCTAssertEqual(next.sent.count, 1)
        XCTAssertEqual(next.sent[0].0, desk)
        XCTAssertEqual(next.sent[0].2, 0)
        XCTAssertEqual(try P.decodeFrame(next.sent[0].1).type, P.POD_KEYS)
        XCTAssertTrue(try P.decodeFrame(next.sent[0].1).payload.isEmpty)
        next.sent.removeAll()
        XCTAssertTrue(model.sendTimePing(pingSeq: 2, t1Ms: 5))
        XCTAssertEqual(next.sent[0].0, pod)
        XCTAssertEqual(next.sent[0].2, 0)
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
    }

    // MARK: RC-24b — the Desk Pod table is the paired pod

    private func hearPod(_ node: UInt32, _ podId: UInt32) {
        podSeq += 1
        model.onFrame(podFrame("DETECT", podId: podId), meta: meta(node))
    }

    func testAdoptsTheMostRecentlyHeardPodFromPodKeys() throws {
        ready()
        let before = sender.sent.count
        // Table first, frame later.
        deliverPodKeys([(pod, 2, 0, 0, 0)])
        XCTAssertNil(model.snapshot().pairedPod)
        hearPod(pod, pairedPodId)
        let got = try XCTUnwrap(model.snapshot().pairedPod)
        XCTAssertEqual(got, Model.PairedPod(node: pod, podId: pairedPodId, devA: 0, devB: 0))
        XCTAssertEqual(sender.sent.count, before + 1, "adoption sends SCAN_CFG and nothing else")
        XCTAssertEqual(try P.decodeFrame(sender.sent.last!.1).type, P.SCAN_CFG)
        XCTAssertEqual(paired.count, 1)

        // Adoption does not replace a pod already set, even if another node was heard later.
        now += 1_000
        hearPod(otherPod, 0x1111_2222)
        deliverPodKeys([(pod, 2, 0, 0, 0), (otherPod, 4, 0, 0, 0)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
        XCTAssertEqual(paired.count, 1)

        // Frame first, table later. State 2 is not paired. A row that has never been heard waits.
        model.forgetPairedPod()
        model.noteLookForDeskPods()
        hearPod(otherPod, 0x1111_2222)
        deliverPodKeys([(pod, 1, 0, 0, 2)])
        XCTAssertNil(model.snapshot().pairedPod)
        let neverHeard: UInt32 = 0x0BAD_BEEF
        deliverPodKeys([(neverHeard, 1, 0, 0, 0), (otherPod, 4, 0, 0, 0)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, otherPod, "the node that has not been heard is skipped")

        // Both heard: the later one wins. A tie takes the lower node number.
        model.forgetPairedPod()
        model.noteLookForDeskPods()
        now += 1_000
        hearPod(otherPod, 0x1111_2222)
        deliverPodKeys([(pod, 1, 0, 0, 0), (otherPod, 4, 0, 0, 0)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, otherPod)
        model.forgetPairedPod()
        model.noteLookForDeskPods()
        hearPod(pod, pairedPodId) // same arrival as the previous otherPod frame: now was not moved
        deliverPodKeys([(pod, 1, 0, 0, 1), (otherPod, 4, 0, 0, 0)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, min(pod, otherPod))

        // No adoption while the operator is pairing.
        model.forgetPairedPod()
        model.noteLookForDeskPods()
        model.startPairing()
        let sentAtPair = sender.sent.count
        hearPod(pod, pairedPodId)
        deliverPodKeys([(pod, 1, 0, 0, 0)])
        XCTAssertNil(model.snapshot().pairedPod)
        XCTAssertEqual(sender.sent.count, sentAtPair)
        XCTAssertFalse(try sender.sent.dropFirst(sentAtPair).contains { try P.decodeFrame($0.1).type == P.PAIR_CONFIRM })
    }

    func testImuCalStartsAfterAdoptionWithNoSavedPod() throws {
        ready()
        model.startImuCalCompass()
        XCTAssertEqual("No Drone Pod is paired. Pair it first.", imu.message)
        model.startImuCal()
        XCTAssertEqual("No Drone Pod is paired. Pair it first.", imu.message)
        let before = sender.sent.count
        hearPod(pod, pairedPodId)
        deliverPodKeys([(pod, 3, 0, 0, 0)])
        XCTAssertEqual(sender.sent.count, before + 1, "adoption sends SCAN_CFG")
        XCTAssertEqual(try P.decodeFrame(sender.sent.last!.1).type, P.SCAN_CFG)
        XCTAssertEqual(model.snapshot().pairedPod, Model.PairedPod(node: pod, podId: pairedPodId, devA: 0, devB: 0))
        model.startImuCal()
        XCTAssertEqual(try P.decodeFrame(sender.sent.last!.1).type, P.IMU_CAL)
        XCTAssertNotEqual(imu.message, "No Drone Pod is paired. Pair it first.")
        model.cancelImuCal()
        model.startImuCalCompass()
        XCTAssertEqual(try P.decodeFrame(sender.sent.last!.1).type, P.IMU_CAL)
        XCTAssertNotEqual(imu.message, "No Drone Pod is paired. Pair it first.")
    }

    func testConfirmedHealthFallbackAdoptsOnlyOnePod() throws {
        ready()
        let before = sender.sent.count
        liveHealth(pod, pairedPodId, confirmed: 0)
        XCTAssertNil(model.snapshot().pairedPod)
        liveHealth(pod, pairedPodId, confirmed: 1, backlog: true)
        XCTAssertNil(model.snapshot().pairedPod)
        liveHealth(pod, pairedPodId, confirmed: 1)
        // A confirmed HEALTH on the unpaired Channel 0 never adopts.
        XCTAssertEqual(sender.sent.count, before, "no adoption, no SCAN_CFG")
        XCTAssertNil(model.snapshot().pairedPod)
        XCTAssertNil(model.snapshot().dronePodHealth)

        liveHealth(otherPod, 0x1111_2222, confirmed: 1)
        XCTAssertNil(model.snapshot().pairedPod, "two confirmed nodes: adopt none")
        deliverPodKeys([(otherPod, 4, 0, 0, 0)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, otherPod, "POD_KEYS replaces a HEALTH-only adoption it does not list")

        model.forgetPairedPod()
        model.detach(sender, reason: "new link")
        let next = FakeSender()
        model.attach(next)
        model.onConfigured(localNode: desk)
        model.noteLookForDeskPods()
        liveHealth(pod, pairedPodId, confirmed: 1)
        liveHealth(otherPod, 0x1111_2222, confirmed: 1)
        XCTAssertNil(model.snapshot().pairedPod, "two confirmed nodes and no table: adopt none")
        deliverPodKeys([(pod, 1, 0, 0, 0)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod, "a later table takes over")
    }

    func testClearingFollowsTheDeskPodAndForgetSticks() throws {
        ready()
        installCommitted()
        let via = desk
        deliverPodKeys([])
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod, "KEY_ACK and not yet listed: absence does not clear")
        deliverPodKeys([(pod, 2, 0, 0, 0), (otherPod, 4, 0, 0, 0)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod, "the other pod has not been heard, so it is not adopted")
        now += 1
        hearPod(otherPod, 0x1111_2222)
        deliverPodKeys([(otherPod, 4, 0, 0, 0)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, otherPod)
        XCTAssertEqual(forgotten, 1)

        // Dropped while the link was down: the next table, on the same Desk Pod, clears it.
        model.detach(sender, reason: "blip")
        XCTAssertEqual(model.snapshot().pairedPod?.node, otherPod)
        model.attach(sender)
        model.onConfigured(localNode: via)
        deliverPodKeys([])
        XCTAssertNil(model.snapshot().pairedPod)

        // Same Desk Pod reconnect keeps a pod the table has not rejected.
        installCommitted()
        model.detach(sender, reason: "blip")
        model.attach(sender)
        model.onConfigured(localNode: via)
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)

        // A different Desk Pod clears it.
        model.onConfigured(localNode: 0x0102_0304)
        XCTAssertNil(model.snapshot().pairedPod)

        // Forget is not undone by the table until this link session ends.
        model.onConfigured(localNode: via)
        hearPod(pod, pairedPodId)
        deliverPodKeys([(pod, 1, 0, 0, 0)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
        let sent = sender.sent.count
        model.forgetPairedPod()
        deliverPodKeys([(pod, 1, 0, 0, 0)])
        model.tick()
        XCTAssertNil(model.snapshot().pairedPod)
        XCTAssertEqual(sender.sent.count, sent)
        model.noteLookForDeskPods()
        model.tick()
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)

        model.forgetPairedPod()
        model.detach(sender, reason: "session over")
        model.attach(sender)
        model.onConfigured(localNode: via)
        deliverPodKeys([(pod, 1, 0, 0, 0)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod, "a new link session may adopt again")
    }

    // MARK: Desk Pod acceptance and link dropouts (RC-26)

    /// Phase OFF is not a new choice. A dropout while approved does not open the card.
    func testApprovedChoiceSurvivesADropoutAndLinkOff() {
        approveDeskPod("pod-a")
        now = 5_000_000
        model.setLink(ble(.ready))
        now = 6_000_000
        model.setLink(ble(.retryWait, failure: "disconnected (status 147)"))
        XCTAssertTrue(log.debugs.contains("Desk Pod link dropped (disconnected (status 147))"))
        now = 6_006_000
        model.setLink(ble(.ready))
        XCTAssertTrue(log.debugs.contains("Desk Pod link recovered after 6 s (disconnected (status 147)); 1 drop(s) this session"))
        XCTAssertEqual(model.deskPodChoiceNow(), .approved("pod-a"))
        XCTAssertEqual(model.snapshot().deskLinkDrops.count, 1)
        model.offerDeskPodChoice(seen: [deskSeen("other", rssi: -20, node: 0x2)], rememberedAddress: nil)
        XCTAssertEqual(model.deskPodChoiceNow(), .approved("pod-a"))

        model.setLink(ble(.off, detail: "Bluetooth link is off."))
        model.setLink(ble(.scanning))
        model.setLink(ble(.ready))
        XCTAssertEqual(model.deskPodChoiceNow(), .approved("pod-a"))
        XCTAssertEqual(model.snapshot().deskLinkDrops.count, 1)
        XCTAssertEqual(log.debugs.filter { $0.hasPrefix("Desk Pod link dropped") }.count, 1)
        XCTAssertEqual(log.debugs.filter { $0.hasPrefix("Desk Pod link recovered") }.count, 1)
        model.offerDeskPodChoice(seen: [deskSeen("other", rssi: -20, node: 0x2)], rememberedAddress: nil)
        if case .asking = model.deskPodChoiceNow() { XCTFail("link off offered a new card") }
    }

    func testNoLookForAndForgetResetDropoutHistory() {
        model.setLink(Model.LinkStatus(kind: .usb, phase: .ready))
        model.setLink(Model.LinkStatus(kind: .usb, phase: .retryWait, lastFailure: "timed out"))
        model.setLink(Model.LinkStatus(kind: .usb, phase: .ready))
        XCTAssertEqual(model.snapshot().deskLinkDrops.count, 1)
        model.offerDeskPodChoice(seen: [deskSeen("pod-a")], rememberedAddress: nil)
        XCTAssertNil(model.answerDeskPodChoice(.no))
        XCTAssertEqual(model.deskPodChoiceNow(), .declined)
        XCTAssertEqual(model.snapshot().deskLinkDrops.count, 0)
        XCTAssertTrue(model.snapshot().deskLinkDrops.drops.isEmpty)
        model.offerDeskPodChoice(seen: [deskSeen("pod-a")], rememberedAddress: nil)
        XCTAssertEqual(model.deskPodChoiceNow(), .declined)

        // Look for Desk Pods and Forget Desk Pod both call resetDeskPodChoice.
        model.resetDeskPodChoice()
        XCTAssertEqual(model.deskPodChoiceNow(), .notAsked)
        model.offerDeskPodChoice(seen: [deskSeen("pod-a")], rememberedAddress: nil)
        guard case .asking = model.deskPodChoiceNow() else { return XCTFail("Look for Desk Pods asks again") }
        XCTAssertEqual(model.answerDeskPodChoice(.yes), "pod-a")
        model.setLink(ble(.ready))
        model.setLink(ble(.retryWait, failure: "disconnected (status 147)"))
        model.setLink(ble(.ready))
        XCTAssertEqual(model.snapshot().deskLinkDrops.count, 1)
        model.resetDeskPodChoice()
        XCTAssertEqual(model.deskPodChoiceNow(), .notAsked)
        XCTAssertTrue(model.snapshot().deskLinkDrops.drops.isEmpty)
        model.offerDeskPodChoice(seen: [deskSeen("pod-b", rssi: -20, node: 0x2)], rememberedAddress: nil)
        XCTAssertEqual(model.answerDeskPodChoice(.yes), "pod-b")
        XCTAssertEqual(model.deskPodChoiceNow(), .approved("pod-b"))
        XCTAssertEqual(model.snapshot().deskLinkDrops.count, 0)
    }

    func testUsbPauseIsNotADropoutAndAdapterOffIs() {
        model.setLink(Model.LinkStatus(kind: .usb, phase: .ready))
        model.setLink(Model.LinkStatus(kind: .usb, phase: .pausedForUSB, detail: "paused"))
        model.setLink(Model.LinkStatus(kind: .usb, phase: .ready))
        XCTAssertTrue(model.snapshot().deskLinkDrops.drops.isEmpty)
        model.setLink(Model.LinkStatus(kind: .usb, phase: .unavailable, detail: "Bluetooth is off."))
        XCTAssertEqual(model.snapshot().deskLinkDrops.drops.first?.cause, "adapter off")
    }

    func testDetachReasonIsTheCauseWhenTheStatusHasNoFailure() {
        approveDeskPod("pod-a")
        model.setLink(ble(.ready))
        model.detach(sender, reason: "Bluetooth state 4")
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .unavailable))
        XCTAssertEqual(model.snapshot().deskLinkDrops.drops.first?.cause, "adapter off")
        XCTAssertTrue(log.debugs.contains { $0.hasPrefix("link drop (Bluetooth state 4):") })
    }

    // MARK: RC-28 active Bluetooth scanning

    private func pairedReadyScan() {
        installCommitted()
        ready()
        sender.sent.removeAll()
        log.debugs.removeAll()
        log.infos.removeAll()
    }

    private func scanAck(payload: String, flags: Int) {
        podSeq += 1
        let f = P.encodeFrame(P.SCAN_CFG_ACK, seq: podSeq, podId: pairedPodId, flags: flags, payload: P.fromHex(payload))
        model.onFrame(try! P.decodeFrame(f), meta: meta(pod))
    }

    private func scanHealth(scanning: Int, keyState: Int?) {
        var p = [UInt8](repeating: 0, count: keyState == nil ? 46 : 60)
        P.putU32(&p, 0, 10)
        p[4] = 0x0F; p[5] = 0x01
        p[6] = UInt8(P.roleStarboard)
        p[8] = 1
        p[29] = UInt8(scanning)
        if let keyState { p[59] = UInt8(keyState) }
        podSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: podSeq, podId: pairedPodId, payload: p)), meta: meta(pod))
    }

    func testActiveScanDefaultsOnAndSetPersistsAndLogs() {
        XCTAssertTrue(model.snapshot().activeScanRequested)
        XCTAssertEqual(BtrxScan.modeUnknown, model.snapshot().scanStatusText)
        var saved: [Bool] = []
        model = Model(log: log, clock: { [unowned self] in self.now }, onPaired: { [unowned self] in self.paired.append($0) },
                      activeScan: true, onActiveScanChanged: { saved.append($0) })
        model.attach(sender)
        model.onConfigured(localNode: desk)
        sender.sent.removeAll()
        XCTAssertTrue(saved.isEmpty, "the initial value is not written again")
        model.setActiveScan(false)
        XCTAssertEqual([false], saved)
        XCTAssertFalse(model.snapshot().activeScanRequested)
        XCTAssertTrue(log.infos.contains("Active Bluetooth scanning: off (setting)"))
        XCTAssertTrue(sender.sent.isEmpty, "no Drone Pod yet, so nothing is sent")
        model.setActiveScan(true)
        XCTAssertEqual([false, true], saved)
        XCTAssertTrue(log.infos.contains("Active Bluetooth scanning: on (setting)"))
    }

    func testScanCfgSendsWhenReadyAndWaitsForTheLink() throws {
        installCommitted()
        model.setActiveScan(false)
        XCTAssertTrue(sender.sent.isEmpty)
        XCTAssertEqual(BtrxScan.waitingForLink, model.snapshot().scanStatusText)
        XCTAssertNil(model.snapshot().scanWarning)
        ready()
        XCTAssertEqual(1, sender.sent.count)
        let f = try P.decodeFrame(sender.sent[0].1)
        XCTAssertEqual(P.SCAN_CFG, f.type)
        XCTAssertEqual(pairedPodId, f.podId)
        XCTAssertEqual(pod, sender.sent[0].0)
        XCTAssertEqual("a000a0000081d007d007070002", P.hex(f.payload))
        XCTAssertEqual(0, f.flags)
        XCTAssertTrue(log.debugs.contains("tx SCAN_CFG scan_mode=passive (link ready)"))
    }

    func testScanCfgSendsWhenAPodIsAdopted() {
        ready()
        log.debugs.removeAll()
        installCommitted()
        XCTAssertTrue(log.debugs.contains("tx SCAN_CFG scan_mode=active (pod adopted)"))
    }

    func testScanAckOkClearsAndRefusedWarns() {
        pairedReadyScan()
        model.setActiveScan(false)
        scanAck(payload: "a000a0000081d007d00707000201", flags: P.F_IS_ACK)
        XCTAssertNil(model.snapshot().scanWarning)
        XCTAssertTrue(log.debugs.contains("rx SCAN_CFG_ACK scan_mode=passive applied-with-change"))
        model.setActiveScan(true)
        scanAck(payload: "a000a0000081d007d00707000100", flags: P.F_IS_ACK | P.F_ERROR)
        XCTAssertEqual(BtrxScan.warnRefused, model.snapshot().scanWarning)
        XCTAssertTrue(log.debugs.contains("rx SCAN_CFG_ACK scan_mode=active refused"))
        advance(30_000)
        XCTAssertEqual(BtrxScan.warnRefused, model.snapshot().scanWarning, "a refusal is not retried")
    }

    func testScanNoAckRetriesOnceThenWarns() {
        pairedReadyScan()
        model.setActiveScan(false)
        XCTAssertEqual(1, sender.sent.count)
        advance(Model.scanAckTimeoutMs)
        XCTAssertNil(model.snapshot().scanWarning)
        XCTAssertEqual(2, sender.sent.count)
        XCTAssertTrue(log.debugs.contains("tx SCAN_CFG scan_mode=passive (retry)"))
        advance(Model.scanAckTimeoutMs)
        XCTAssertEqual(BtrxScan.warnNoAck, model.snapshot().scanWarning)
        XCTAssertEqual(2, sender.sent.count, "the second miss warns and does not send again")
    }

    func testScanHealthMismatchResendsOnceThenWarnsAndNotScanningDoesNot() {
        pairedReadyScan()
        scanAck(payload: "a000a0000081d007d00707000100", flags: P.F_IS_ACK)
        XCTAssertTrue(log.debugs.contains("rx SCAN_CFG_ACK scan_mode=active ok"))
        scanHealth(scanning: 1, keyState: 3)
        XCTAssertEqual(BtrxScanMode.PASSIVE, model.snapshot().podScanMode)
        XCTAssertTrue(log.debugs.contains("Drone Pod scan mode: passive (HEALTH key_state)"))
        XCTAssertTrue(log.debugs.contains("tx SCAN_CFG scan_mode=active (health mismatch)"))
        XCTAssertNil(model.snapshot().scanWarning)
        XCTAssertEqual(BtrxScan.modeMismatchActiveAsked, model.snapshot().scanStatusText)
        scanAck(payload: "a000a0000081d007d00707000100", flags: P.F_IS_ACK)
        scanHealth(scanning: 1, keyState: 0)
        XCTAssertEqual(BtrxScan.warnMismatchPassive, model.snapshot().scanWarning)
        scanHealth(scanning: 1, keyState: 7)
        XCTAssertNil(model.snapshot().scanWarning, "a later HEALTH that matches clears the warning")
        XCTAssertEqual(BtrxScan.modeActive, model.snapshot().scanStatusText)

        pairedReadyScan()
        model.setActiveScan(false)
        scanAck(payload: "a000a0000081d007d00707000200", flags: P.F_IS_ACK)
        scanHealth(scanning: 1, keyState: 7)
        scanAck(payload: "a000a0000081d007d00707000200", flags: P.F_IS_ACK)
        scanHealth(scanning: 1, keyState: 7)
        XCTAssertEqual(BtrxScan.warnMismatchActive, model.snapshot().scanWarning)
        XCTAssertEqual(BtrxScan.modeMismatchPassiveAsked, model.snapshot().scanStatusText)

        pairedReadyScan()
        scanAck(payload: "a000a0000081d007d00707000100", flags: P.F_IS_ACK)
        scanHealth(scanning: 0, keyState: 7)
        XCTAssertEqual(BtrxScanMode.NOT_SCANNING, model.snapshot().podScanMode)
        XCTAssertNil(model.snapshot().scanWarning)
        XCTAssertEqual(BtrxScan.modeNotScanning, model.snapshot().scanStatusText)
        XCTAssertTrue(log.debugs.contains("Drone Pod scan mode: not scanning (HEALTH key_state)"))
        scanHealth(scanning: 1, keyState: nil)
        XCTAssertEqual(BtrxScanMode.UNKNOWN, model.snapshot().podScanMode)
        XCTAssertNil(model.snapshot().scanWarning)
        XCTAssertEqual(BtrxScan.modeUnknown, model.snapshot().scanStatusText)
    }

    func testScanWarningDismissLaterSuccessAndForget() {
        pairedReadyScan()
        model.setActiveScan(false)
        advance(Model.scanAckTimeoutMs)
        advance(Model.scanAckTimeoutMs)
        XCTAssertEqual(BtrxScan.warnNoAck, model.snapshot().scanWarning)
        model.dismissScanWarning()
        XCTAssertNil(model.snapshot().scanWarning)
        model.setActiveScan(false)
        advance(Model.scanAckTimeoutMs)
        advance(Model.scanAckTimeoutMs)
        XCTAssertEqual(BtrxScan.warnNoAck, model.snapshot().scanWarning)
        scanAck(payload: "a000a0000081d007d00707000200", flags: P.F_IS_ACK)
        XCTAssertNil(model.snapshot().scanWarning, "a later OK ack clears the warning")
        model.setActiveScan(true)
        scanAck(payload: "a000a0000081d007d00707000100", flags: P.F_IS_ACK | P.F_ERROR)
        XCTAssertEqual(BtrxScan.warnRefused, model.snapshot().scanWarning)
        model.forgetPairedPod()
        XCTAssertNil(model.snapshot().scanWarning)
        XCTAssertEqual(BtrxScanMode.UNKNOWN, model.snapshot().podScanMode)
        XCTAssertEqual(BtrxScan.modeUnknown, model.snapshot().scanStatusText)
        XCTAssertTrue(model.snapshot().activeScanRequested, "forgetting the pod keeps the setting")
    }

    func testScanLinkLostWhilePendingDoesNotWarn() {
        pairedReadyScan()
        model.setActiveScan(false)
        XCTAssertEqual(1, sender.sent.count)
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .retryWait))
        XCTAssertNil(model.snapshot().scanWarning)
        XCTAssertEqual(BtrxScan.waitingForLink, model.snapshot().scanStatusText)
        advance(30_000)
        XCTAssertNil(model.snapshot().scanWarning)
        XCTAssertEqual(1, sender.sent.count, "no retry while the link is down")
        ready()
        XCTAssertEqual(2, sender.sent.count)
        XCTAssertTrue(log.debugs.contains("tx SCAN_CFG scan_mode=passive (link ready)"))
        XCTAssertNil(model.snapshot().scanWarning)
    }

    private func approveDeskPod(_ address: String) {
        model.offerDeskPodChoice(seen: [deskSeen(address)], rememberedAddress: nil)
        XCTAssertEqual(model.answerDeskPodChoice(.yes), address)
    }

    private func deskSeen(_ address: String, rssi: Int = -40, node: UInt32 = 1) -> BtrxDeskPodChoice.Seen {
        BtrxDeskPodChoice.Seen(address: address, rssi: rssi, learnedNode: node)
    }

    private func ble(_ phase: Model.LinkPhase, failure: String? = nil, detail: String = "") -> Model.LinkStatus {
        Model.LinkStatus(kind: .bluetooth, phase: phase, detail: detail, lastFailure: failure)
    }

    private func cancelIfNeeded() {
        if Model.activeSteps.contains(step) { model.cancelPairing() }
    }

    private func retagAck(_ a: P.ImuCalAck, tag: Int) -> P.ImuCalAck {
        P.ImuCalAck(op: a.op, tag: tag, status: a.status, flags: a.flags, rollX2: a.rollX2, pitchX2: a.pitchX2, tiltX2: a.tiltX2,
                    face: a.face, yPoints: a.yPoints, gyroBiasX10: a.gyroBiasX10, cal: a.cal, hdgQ: a.hdgQ, airframe: a.airframe, refUt: a.refUt)
    }

    // MARK: Channel 0 is the unpaired channel: no Drone Pod status until paired

    func testEmptyPodKeysAndUnpairedChannel0HealthDoesNotAdoptOrShowStatus() {
        ready()
        deliverPodKeys([])
        hearPod(newPod, newPodId)
        liveHealth(newPod, newPodId, confirmed: 1)
        for _ in 0..<3 { model.onFrame(steerFrame(podId: newPodId), meta: meta(newPod)) }
        let s = model.snapshot()
        XCTAssertNil(s.pairedPod)
        XCTAssertNil(s.dronePodHealth)
        XCTAssertEqual(0, s.detectsLastMinute)
    }

    func testSavedHintIsNotAdoptedWhenTheDeskPodRepliesWithAnEmptyPodKeys() {
        ready()
        model.restorePairedPod(Model.PairedPod(node: newPod, podId: newPodId, devA: 0x1111, devB: 0x2222))
        model.onFrame(steerFrame(podId: newPodId), meta: meta(newPod))
        liveHealth(newPod, newPodId, confirmed: 1)
        XCTAssertNil(model.snapshot().pairedPod)
        deliverPodKeys([])
        model.onFrame(steerFrame(podId: newPodId), meta: meta(newPod))
        liveHealth(newPod, newPodId, confirmed: 1)
        XCTAssertNil(model.snapshot().pairedPod)
        XCTAssertNil(model.snapshot().dronePodHealth)
    }

    func testPairingOverChannel0StillCompletesAndShowsTheDronePod() {
        ready()
        deliverPodKeys([])
        liveHealth(pod, pairedPodId, confirmed: 1)
        XCTAssertNil(model.snapshot().pairedPod)
        model.startPairing()
        deskPair(1)
        XCTAssertEqual(step, .waitNod)
        // Nod feedback still comes from the unpaired pod's HEALTH while pairing is active, without showing its status.
        XCTAssertNil(model.snapshot().dronePodHealth)
        pairReq()
        model.confirmPod()
        pairAck()
        keyAck()
        XCTAssertEqual(step, .paired)
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
        XCTAssertEqual(model.snapshot().dronePodHealth?.node, pod, "the HEALTH heard before the commit is shown once paired")
        liveHealth(pod, model.snapshot().pairedPod!.podId, confirmed: 1)
        XCTAssertEqual(model.snapshot().dronePodHealth?.node, pod)
    }

    func testNonEmptyPodKeysStillAdoptsThePairedPod() {
        ready()
        hearPod(pod, pairedPodId)
        XCTAssertNil(model.snapshot().pairedPod)
        deliverPodKeys([(pod, 3, 0, 0, 1)])
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
        XCTAssertEqual(model.snapshot().pairedPod?.podId, pairedPodId)
        liveHealth(pod, pairedPodId, confirmed: 1)
        XCTAssertEqual(model.snapshot().dronePodHealth?.node, pod)
    }
}
