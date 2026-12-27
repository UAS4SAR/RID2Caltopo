import XCTest
@testable import R2CCore

/// Swift copy of Android's BtrxQueryDetailsHoldoffTest.kt. No background GATTQ_CFG while a targeted
/// Query Details (on=2) is pending; pod-wide on=1 resumes afterwards.
final class BtrxQueryDetailsHoldoffTests: XCTestCase {
    typealias P = BtrxProtocol

    private final class ClockBox { var now: Int64 = 10_000 }
    private final class SentBox { var sent: [(UInt32, [UInt8], Int)] = [] }

    private final class Rig {
        let clock = ClockBox()
        var now: Int64 {
            get { clock.now }
            set { clock.now = newValue }
        }
        let sentBox = SentBox()
        var sent: [(UInt32, [UInt8], Int)] {
            get { sentBox.sent }
            set { sentBox.sent = newValue }
        }
        var notices: [String] = []
        let node: UInt32 = 0x0189_68BE
        let podId: UInt32 = 0x45D3_5AF0
        let model: BtrxDeskPodModel
        let sender: CapturingSender

        init() {
            let sender = CapturingSender(sent: sentBox)
            self.sender = sender
            let box = clock
            model = BtrxDeskPodModel(log: BtrxTestLogger(), clock: { box.now })
            model.onQueryDetailsNotice = { [unowned self] text in self.notices.append(text) }
            model.attach(sender)
            model.setLink(BtrxDeskPodModel.LinkStatus(kind: .bluetooth, phase: .ready))
            model.onConfigured(localNode: 0x66C8_42CA)
            model.restorePairedPod(BtrxDeskPodModel.PairedPod(node: node, podId: podId, devA: 0x4C8C_125B, devB: 0x351C_2971))
            model.onFrame(health(500), meta: meta())
            var k = [UInt8](repeating: 0, count: 12 + 11)
            k[0] = 1; k[2] = 6; k[11] = 1
            P.putU32(&k, 12, node)
            k[16] = 1
            k[22] = 1
            model.onFrame(try! P.decodeFrame(P.encodeFrame(P.POD_KEYS, seq: 2, payload: k)),
                          meta: BtrxRadioMeta(fromNode: 0x66C8_42CA, toNode: 0x66C8_42CA, rxRssi: -45, rxSnr: 9.5, arrivalMs: now, backlog: false))
            sent.removeAll()
        }

        func meta() -> BtrxRadioMeta {
            BtrxRadioMeta(fromNode: node, toNode: 0xFFFF_FFFF, rxRssi: -45, rxSnr: 9.5, arrivalMs: now, backlog: false)
        }

        func health(_ uptime: UInt32) -> BtrxProtocol.Frame {
            var h = [UInt8](repeating: 0, count: 44)
            P.putU32(&h, 0, uptime)
            h[4] = 0x1F
            h[5] = 0x01
            h[6] = UInt8(P.roleStarboard)
            return try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: 1, podId: podId, payload: h))
        }

        func target(_ id: Int, tMs: Int64) {
            let r = BtrxRc37Wire.SrcReport(rseq: 1, tMs: tMs, flags: BtrxRc37Wire.fAttOk, rollX2: 0, pitchX2: 0, yawX10: nil,
                                           attAge: 1, muteCount: 0, unsent: 0, lost: 0, records: [
                                            BtrxRc37Wire.SrcRecord(srcId: id, rssiPort: -60, rssiStbd: -62, age: 1, nPort: 2, nStbd: 3),
                                           ])
            model.onSrcSample(BtrxSteerSample.fromReport(r, targetId: id), r, arrivalMs: now)
        }

        func cfgs() throws -> [String] {
            try sent.map { try P.decodeFrame($0.1) }.filter { $0.type == P.GATTQ_CFG }.map { P.hex($0.payload) }
        }

        /// Protect 0x1234 is on the pod, then a Query Details for 0x8161 is pending.
        func startPendingQuery() throws {
            target(0x1234, tMs: 50_000)
            now += BtrxGattqProtect.debounceMs
            model.tick()
            XCTAssertEqual(["010000003412"], try cfgs())
            sent.removeAll()
            now += 1_000
            XCTAssertEqual(BtrxQueryDetails.inFlight, model.queryDetails(srcId: 0x8161))
            XCTAssertEqual(["020000006181"], try cfgs())
            sent.removeAll()
        }

        /// Target changes to 0x2222 (debounced), then 0x3333, and ticks pass: nothing background goes out.
        func changeTargetsWhilePending() throws {
            now += 500
            target(0x2222, tMs: 60_000)
            now += 100
            target(0x3333, tMs: 61_000)
            XCTAssertEqual([], try cfgs())
            for i in 0..<4 {
                now += 1_000
                model.tick()
                target(0x3333, tMs: 62_000 + Int64(i))
            }
            now += 5_000
            model.onFrame(health(560), meta: meta())
            model.tick()
            XCTAssertEqual([], try cfgs(), "background GATTQ_CFG sent while on=2 pending")
        }
    }

    private final class CapturingSender: BtrxFrameSender {
        var isReady = true
        var seq = 0
        let sent: SentBox
        init(sent: SentBox) { self.sent = sent }
        func nextSeq() -> Int { seq += 1; return seq }
        func sendFrame(to: UInt32, frame: [UInt8], channel: Int) { sent.sent.append((to, frame, channel)) }
    }

    private func result(_ id: Int, _ status: Int) -> [BtrxRc37Wire.NewSignalEntry] {
        [BtrxRc37Wire.NewSignalEntry(srcId: id, addrType: 1, pdu: 0, coded: false, full: true, mac: [1, 0, 0, 0, 0, 1], infoHash: 1,
                                     adv: nil, rsp: nil, devInfoStatus: BtrxRc37Wire.DevInfoStatus(status: status, rflags: 0, denied: 0, attempts: 1),
                                     manufacturer: nil, model: nil, serial: nil, firmware: nil, hardware: nil, hasDevInfoTags: true)]
    }

    func testTargetChangeAndPollAreHeldWhilePendingAndResumeWithTheLatestTargetAfterTheResult() throws {
        let rig = Rig()
        try rig.startPendingQuery()
        try rig.changeTargetsWhilePending()
        rig.model.onQueryDetailsSignal(result(0x8161, 6))
        XCTAssertEqual([BtrxQueryDetails.resultText(status: 6, details: nil)], rig.notices)
        XCTAssertEqual(["010000003333"], try rig.cfgs())
        rig.sent.removeAll()
        rig.now += 5_000
        rig.target(0x4444, tMs: 80_000)
        rig.model.tick()
        XCTAssertEqual(["010000004444"], try rig.cfgs())
    }

    func testTimeoutResumesPodWideGattqWithTheLatestTarget() throws {
        let rig = Rig()
        try rig.startPendingQuery()
        try rig.changeTargetsWhilePending()
        rig.now += BtrxQueryDetails.timeoutMs
        rig.model.tick()
        XCTAssertEqual([BtrxQueryDetails.timedOut], rig.notices)
        XCTAssertEqual(["010000003333"], try rig.cfgs())
    }

    func testResultWithNoTargetChangeStillRestoresPodWideGattq() throws {
        let rig = Rig()
        try rig.startPendingQuery()
        rig.now += 1_000
        rig.model.onQueryDetailsSignal(result(0x8161, 0))
        XCTAssertEqual(["010000003412"], try rig.cfgs())
    }

    func testDisconnectEndsThePendingQueryAndRestoresPodWideGattqOnReconnect() throws {
        let rig = Rig()
        try rig.startPendingQuery()
        try rig.changeTargetsWhilePending()
        rig.model.setLink(BtrxDeskPodModel.LinkStatus(kind: .bluetooth, phase: .connecting))
        XCTAssertEqual([BtrxQueryDetails.notConnected], rig.notices)
        XCTAssertEqual([], try rig.cfgs())
        rig.now += 1_000
        rig.model.setLink(BtrxDeskPodModel.LinkStatus(kind: .bluetooth, phase: .ready))
        rig.model.onFrame(rig.health(600), meta: rig.meta())
        rig.model.tick()
        let after = try rig.cfgs()
        XCTAssertFalse(after.isEmpty, "expected resumed on=1 with 0x3333, got \(after)")
        XCTAssertTrue(after.allSatisfy { $0 == "010000003333" }, "expected only on=1 protect 0x3333, got \(after)")
        rig.sent.removeAll()
        XCTAssertEqual(BtrxQueryDetails.inFlight, rig.model.queryDetails(srcId: 0x8161))
    }
}
