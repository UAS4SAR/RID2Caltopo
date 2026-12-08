import XCTest
@testable import R2CCore

/// Ignore -> Scan clears saved rows and queues STEER_MUTE op 4. Hide… rules stay.
/// Same-mode, snapshot, and reconnect do not clear.
final class BtrxScanIgnoreClearTests: XCTestCase {
    typealias P = BtrxProtocol
    typealias Model = BtrxDeskPodModel

    func testTakeClearsSavedRowsKeepsHideRulesAndSkipsSameMode() {
        let name = "btrx-rc44-" + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        let store = BtrxIgnoreStore(defaults: defaults)
        XCTAssertEqual(store.setRule(BtrxRc33.hideApple, on: true), "BBIGN rule on=hide_apple")
        let saved = subject(key: 4, src: 0x148C)
        _ = store.ignoreRow(saved, among: [saved])
        XCTAssertGreaterThan(store.rowCount, 0)
        let requested = Requested()
        BtrxScanIgnoreClear.install { rows, ids in requested.add(rows, ids) }

        XCTAssertNil(BtrxScanIgnoreClear.take(from: .scan, to: .scan, changed: false, store: store))
        XCTAssertNil(BtrxScanIgnoreClear.take(from: .ignore, to: .scan, changed: false, store: store))
        XCTAssertGreaterThan(store.rowCount, 0)
        XCTAssertTrue(requested.values.isEmpty)

        let cleared = BtrxScanIgnoreClear.take(from: .ignore, to: .scan, changed: true, store: store)
        XCTAssertEqual(cleared?.savedRows, 1)
        XCTAssertEqual(cleared?.srcIds, [0x148C])
        XCTAssertEqual(store.rowCount, 0)
        XCTAssertTrue(store.ruleOn(BtrxRc33.hideApple))
        XCTAssertEqual(requested.values.count, 1)
        XCTAssertFalse(BtrxRc39Display.signalsSummary(active: 3, ignored: 1, saved: store.rowCount).contains("saved"))

        let during = subject(key: 11, src: 0x10)
        _ = store.ignoreRow(during, among: [during])
        XCTAssertNil(BtrxScanIgnoreClear.take(from: .scan, to: .scan, changed: false, store: store))
        XCTAssertEqual(store.rowCount, 1)
        XCTAssertTrue(store.ruleOn(BtrxRc33.hideApple))

        XCTAssertNotNil(BtrxScanIgnoreClear.take(from: .ignore, to: .scan, changed: true, store: store))
        XCTAssertEqual(store.rowCount, 0)
        XCTAssertTrue(store.ruleOn(BtrxRc33.hideApple))
        defaults.removePersistentDomain(forName: name)
    }

    func testShouldClearOnlyOnARealIgnoreToScanChange() {
        XCTAssertTrue(BtrxScanIgnoreClear.shouldClear(from: .ignore, to: .scan, changed: true))
        XCTAssertFalse(BtrxScanIgnoreClear.shouldClear(from: .scan, to: .scan, changed: false))
        XCTAssertFalse(BtrxScanIgnoreClear.shouldClear(from: .ignore, to: .scan, changed: false))
        XCTAssertFalse(BtrxScanIgnoreClear.shouldClear(from: .scan, to: .ignore, changed: true))
        XCTAssertTrue(BtrxScanIgnoreClear.shouldClear(from: .ignore, to: .scan, changed: true))
    }

    private var now: Int64 = 100_000
    private let log = BtrxTestLogger()
    private var savedLists: [[Int]] = []
    private var model: Model!
    private let sender = FakeSender()
    private let pod: UInt32 = 0x0189_68BE
    private let pod0106 = Model.PairedPod(node: 0x0189_68BE, podId: 0x45D3_5AF0, devA: 0x4C8C_125B, devB: 0x351C_2971)
    private var podSeq = 0

    override func setUp() {
        super.setUp()
        savedLists = []
        model = Model(log: log, clock: { [unowned self] in self.now }, onSavedIgnores: { [unowned self] in self.savedLists.append($0) })
        model.attach(sender)
        model.onConfigured(localNode: 0x66C8_42CA)
        sender.sent.removeAll()
    }

    func testScanClearQueuesOp4ForEachSavedIdAndAcksRemoveThem() {
        ready([0x0001, 0x0002, 0x0003, 0x0004, 0x0005, 0x0006])
        model.clearSavedIgnoresForScan(rowSrcIds: [0x0020, 0], savedRows: 8)
        let ids = [0x0001, 0x0002, 0x0003, 0x0004, 0x0005, 0x0006, 0x0020]
        XCTAssertEqual(sentMutes().map(\.0), Array(repeating: P.MUTE_UNIGNORE, count: 4))
        XCTAssertEqual(sentMutes().map(\.1), Array(ids.prefix(4)))
        XCTAssertTrue(log.debugs.contains("BBUI scan start: clearing 7 saved ignore(s) on the Drone Pod, 8 saved row(s)"))
        let before = sender.sent.count
        _ = model.snapshot()
        XCTAssertEqual(before, sender.sent.count)
        var stored = 7
        for id in ids {
            stored -= 1
            filterAck(op: P.FILTER_OP_REMOVE, ok: 1, stored: stored, srcId: id)
        }
        XCTAssertEqual(sentMutes().map(\.0), Array(repeating: P.MUTE_UNIGNORE, count: ids.count))
        XCTAssertEqual(sentMutes().map(\.1), ids)
        XCTAssertTrue(model.snapshot().savedIgnores.isEmpty)
        XCTAssertEqual(savedLists.last ?? [1], [])
        XCTAssertTrue(log.debugs.contains("BBUI scan start: done: 7 confirmed, 0 failed"))
    }

    func testScanClearAgainAfterAcksAndDropsConflictingOp3() {
        ready([])
        model.ignoreAllExcept([0x1001, 0x1002, 0x1003, 0x1004, 0x1005], keepId: "keep", localCount: 5)
        XCTAssertEqual(sentMutes().count, 4)
        sender.sent.removeAll()
        log.debugs.removeAll()
        model.clearSavedIgnoresForScan(rowSrcIds: [0x1005], savedRows: 1)
        XCTAssertFalse(sentMutes().contains { $0.1 == 0x1005 })
        for n in 0..<4 { filterAck(op: P.FILTER_OP_ADD, ok: 1, stored: n + 1, srcId: 0x1001 + n) }
        let dropped = sentMutes().filter { $0.1 == 0x1005 }
        XCTAssertEqual(dropped.map(\.0), [P.MUTE_UNIGNORE])
        XCTAssertEqual(dropped.map(\.1), [0x1005])
        filterAck(op: P.FILTER_OP_REMOVE, ok: 1, stored: 0, srcId: 0x1005)
        XCTAssertTrue(log.debugs.contains("BBUI scan start: done: 1 confirmed, 0 failed"))
    }

    func testNoPodOrDownLinkStillLogsAndSendsNothing() {
        model.clearSavedIgnoresForScan(rowSrcIds: [0x0004], savedRows: 2)
        XCTAssertTrue(sender.sent.isEmpty)
        XCTAssertTrue(log.debugs.contains("BBUI scan start: pod clear not sent: No Drone Pod is paired."))
        ready([0x0004])
        sender.isReady = false
        log.debugs.removeAll()
        sender.sent.removeAll()
        model.clearSavedIgnoresForScan(rowSrcIds: [], savedRows: 1)
        XCTAssertTrue(sentMutes().isEmpty)
        XCTAssertTrue(log.debugs.contains("BBUI scan start: pod clear not sent: The Desk Pod is not connected."))
    }

    func testLinkLostMidClearWarnsAndDoesNotRetry() {
        ready([0x0001, 0x0002, 0x0003, 0x0004, 0x0005, 0x0006])
        model.clearSavedIgnoresForScan(rowSrcIds: [], savedRows: 6)
        XCTAssertEqual(sentMutes().count, 4)
        model.detach(sender, reason: "test")
        XCTAssertEqual(model.snapshot().ignoreWarning, BtrxIgnoreWarning.linkLost())
        XCTAssertEqual(model.snapshot().filterMessage, "No answer from the Drone Pod: the link to the Desk Pod was lost.")
        XCTAssertTrue(log.debugs.contains("BBUI scan start: link lost, 6 not confirmed"))
        let again = FakeSender()
        model.attach(again)
        model.setLink(Model.LinkStatus(kind: .usb, phase: .ready))
        now += 1_000
        model.tick()
        let retried = again.sent.contains { frame in
            guard let f = try? P.decodeFrame(frame.1), f.type == P.STEER_MUTE, !f.payload.isEmpty else { return false }
            return Int(f.payload[0]) == P.MUTE_UNIGNORE
        }
        XCTAssertFalse(retried)
    }

    private func ready(_ saved: [Int]) {
        model.restorePairedPod(pod0106, savedIgnoreIds: saved)
        model.setLink(Model.LinkStatus(kind: .usb, phase: .ready))
        podHealth(0x0111)
        sender.isReady = true
        sender.sent.removeAll()
        log.debugs.removeAll()
    }

    private func podHealth(_ build: Int) {
        var p = [UInt8](repeating: 0, count: 44)
        P.putU32(&p, 0, 500)
        p[4] = UInt8(build & 0xFF); p[5] = UInt8(build >> 8); p[6] = UInt8(P.roleStarboard); p[8] = 1
        podSeq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: podSeq, podId: pod0106.podId, payload: p)),
                      meta: BtrxRadioMeta(fromNode: pod, toNode: 0xFFFF_FFFF, rxRssi: -45, rxSnr: 9.5, arrivalMs: now, backlog: false))
    }

    private func filterAck(op: Int, ok: Int, stored: Int, srcId: Int) {
        podSeq += 1
        let payload: [UInt8] = [1, UInt8(op), UInt8(ok), 0x34, 0x12, UInt8(stored), UInt8(srcId & 0xFF), UInt8(srcId >> 8)]
        let frame = P.encodeFrame(P.FILTER_ACK, seq: podSeq, podId: pod0106.podId, flags: ok == 0 ? P.F_ERROR : 0, payload: payload)
        model.onFrame(try! P.decodeFrame(frame),
                      meta: BtrxRadioMeta(fromNode: pod, toNode: 0xFFFF_FFFF, rxRssi: -45, rxSnr: 9.5, arrivalMs: now, backlog: false))
    }

    private func sentMutes() -> [(Int, Int)] {
        sender.sent.compactMap { try? P.decodeFrame($0.1) }.filter { $0.type == P.STEER_MUTE }
            .map { (Int($0.payload[0]), Int($0.payload[1]) | (Int($0.payload[2]) << 8)) }
    }

    private func subject(key: UInt64, src: Int) -> BtrxIgnoreSubject {
        BtrxIgnoreSubject(key: key, srcId: src, logicalId: 0, shortId: "s", companyId: 1, uiName: "A",
                          name: "A", serviceIds: [], appearance: nil, rssi: -60)
    }

    private final class Requested: @unchecked Sendable {
        var values: [(Int, [Int])] = []
        func add(_ rows: Int, _ ids: [Int]) { values.append((rows, ids)) }
    }

    private final class FakeSender: BtrxFrameSender {
        var isReady = true
        var seq = 0
        var sent: [(UInt32, [UInt8], Int)] = []
        func nextSeq() -> Int { seq += 1; return seq }
        func sendFrame(to: UInt32, frame: [UInt8], channel: Int) { sent.append((to, frame, channel)) }
    }
}
