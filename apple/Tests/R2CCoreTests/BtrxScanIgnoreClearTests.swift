import XCTest
@testable import R2CCore

/// Ignore -> Scan clears every app mute (rows, session keys, Hide… rules) and the pod
/// path sends STEER_MUTE op 0. Ignore -> Ignore and Scan -> Scan do not. Own-aircraft
/// FILTER_LIST rows are not this list.
final class BtrxScanIgnoreClearTests: XCTestCase {
    typealias P = BtrxProtocol
    typealias Model = BtrxDeskPodModel

    /// SCAN from IGNORE clears rows, session keys, and Hide… rules. A second SCAN, and IGNORE
    /// while already ignoring, do not.
    func testIgnoreToScanClearsAppMutesAndSameModeDoesNot() {
        let name = "btrx-rc44-" + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        let store = BtrxIgnoreStore(defaults: defaults)
        XCTAssertEqual(store.setRule(BtrxRc33.hideApple, on: true), "BBIGN rule on=hide_apple")
        let row = subject(key: 7, src: 0x148C)
        let logical = subject(key: 8, src: 0, logical: 5)
        let session = subject(key: 99, src: 0)
        _ = store.ignoreRow(row, among: [row])
        _ = store.ignoreRow(logical, among: [logical])
        _ = store.ignoreRow(session, among: [session])
        XCTAssertEqual(store.rowCount, 2)
        XCTAssertEqual(store.sessionKeyCount, 1)
        XCTAssertTrue(store.ruleOn(BtrxRc33.hideApple))
        XCTAssertEqual(BtrxRc33.restoreIgnoredCount(ruleCount: store.ruleCount, rowCount: store.rowCount), 0)
        let requested = Requested()
        BtrxScanIgnoreClear.install { rows, ids in requested.add(rows, ids) }

        XCTAssertNil(BtrxScanIgnoreClear.take(from: .scan, to: .scan, changed: false, store: store))
        XCTAssertNil(BtrxScanIgnoreClear.take(from: .ignore, to: .scan, changed: false, store: store))
        XCTAssertEqual(store.rowCount, 2)
        XCTAssertTrue(requested.values.isEmpty)

        let cleared = BtrxScanIgnoreClear.take(from: .ignore, to: .scan, changed: true, store: store)
        XCTAssertEqual(cleared?.savedRows, 4)
        XCTAssertEqual(cleared?.srcIds, [])
        XCTAssertEqual(store.rowCount, 0)
        XCTAssertEqual(store.sessionKeyCount, 0)
        XCTAssertFalse(store.ruleOn(BtrxRc33.hideApple))
        XCTAssertEqual(requested.values.map(\.0), [4])
        XCTAssertEqual(requested.values.map(\.1), [[]])
        let summary = BtrxRc39Display.signalsSummary(active: 3, muted: 1)
        XCTAssertEqual(summary, "Signals: active 3, muted 1")
        XCTAssertFalse(summary.contains("saved"))
        XCTAssertFalse(summary.contains("ignored"))

        XCTAssertEqual(store.setRule(BtrxRc33.hideApple, on: true), "BBIGN rule on=hide_apple")
        let during = subject(key: 100, src: 0)
        let added = subject(key: 11, src: 0x10)
        _ = store.ignoreRow(during, among: [during])
        _ = store.ignoreRow(added, among: [added])
        let heldRows = store.rowCount
        let heldSession = store.sessionKeyCount
        XCTAssertNil(BtrxScanIgnoreClear.take(from: .scan, to: .scan, changed: false, store: store))
        XCTAssertEqual(store.rowCount, heldRows)
        XCTAssertEqual(store.sessionKeyCount, heldSession)
        XCTAssertTrue(store.ruleOn(BtrxRc33.hideApple))

        XCTAssertNil(BtrxScanIgnoreClear.take(from: .ignore, to: .ignore, changed: true, store: store))
        XCTAssertEqual(store.rowCount, heldRows)
        XCTAssertTrue(store.ruleOn(BtrxRc33.hideApple))

        XCTAssertNotNil(BtrxScanIgnoreClear.take(from: .ignore, to: .scan, changed: true, store: store))
        XCTAssertEqual(store.rowCount, 0)
        XCTAssertEqual(store.sessionKeyCount, 0)
        XCTAssertFalse(store.ruleOn(BtrxRc33.hideApple))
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

    func testScanEntrySendsMuteClearAndLeavesTheSavedFilterList() {
        ready([0x0001])
        sender.sent.removeAll()
        log.debugs.removeAll()
        let row = BtrxPodMuteSync.Source(srcId: 0x0020, logicalId: 0, label: "row", ageMs: 0, firstHeardUs: 1, prio: BtrxPodMuteSync.prioRow)
        _ = model.noteBearingMutes([row])
        XCTAssertEqual(sentMutes().map(\.0), [P.MUTE_ADD])
        XCTAssertEqual(sentMutes().map(\.1), [0x0020])
        now += 1_000
        sender.sent.removeAll()
        log.debugs.removeAll()
        model.clearPodMutesForScan([], appCount: 0)
        XCTAssertEqual(sentMutes().map(\.0), [P.MUTE_CLEAR])
        XCTAssertEqual(sentMutes().map(\.1), [0])
        XCTAssertTrue(log.debugs.contains("BBMUTE send op=clear src=0 label=- prio=- reason=scan"))
        XCTAssertTrue(log.debugs.contains("BBUI scan mute_reset app=0 pod=op0"))
        XCTAssertEqual(model.snapshot().savedIgnores, [0x0001])
        XCTAssertTrue(savedLists.isEmpty)
    }

    func testScanClearReaddsAMuteThatIsStillDesired() {
        ready([])
        sender.sent.removeAll()
        log.debugs.removeAll()
        let own = BtrxPodMuteSync.Source(srcId: 0x0004, logicalId: 0, label: "own", ageMs: 0, firstHeardUs: 1, prio: BtrxPodMuteSync.prioOwn)
        model.clearPodMutesForScan([own], appCount: 0)
        XCTAssertEqual(sentMutes().map(\.0), [P.MUTE_CLEAR, P.MUTE_ADD])
        XCTAssertEqual(sentMutes().map(\.1), [0, 0x0004])
        XCTAssertTrue(log.debugs.contains { $0.contains("op=clear") && $0.contains("reason=scan") })
        XCTAssertTrue(log.debugs.contains { $0.contains("op=add src=4") && $0.contains("reason=scan") })
    }

    func testDownLinkDefersOp0UntilTheLinkCanSend() {
        model.clearPodMutesForScan([], appCount: 0)
        XCTAssertTrue(sentMutes().isEmpty)
        ready([])
        sender.isReady = false
        sender.sent.removeAll()
        log.debugs.removeAll()
        model.clearPodMutesForScan([], appCount: 0)
        XCTAssertTrue(sentMutes().isEmpty)
        sender.isReady = true
        now += 2_000
        model.tick()
        XCTAssertEqual(sentMutes().map(\.0), [P.MUTE_CLEAR])
        XCTAssertEqual(sentMutes().map(\.1), [0])
        XCTAssertTrue(log.debugs.contains("BBMUTE send op=clear src=0 label=- prio=- reason=scan"))
    }

    private func ready(_ saved: [Int]) {
        model.restorePairedPod(pod0106, savedIgnoreIds: saved)
        model.setLink(Model.LinkStatus(kind: .usb, phase: .ready))
        podHealth(0x0111)
        // The Desk Pod lists the pod as paired (state 1); only then is the saved hint adopted.
        var k = [UInt8](repeating: 0, count: 12 + 11)
        k[0] = 1; k[2] = 6; k[11] = 1
        P.putU32(&k, 12, pod)
        k[16] = 1
        k[22] = 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.POD_KEYS, seq: 3, payload: k)),
                      meta: BtrxRadioMeta(fromNode: 0x66C8_42CA, toNode: 0x66C8_42CA, rxRssi: -45, rxSnr: 9.5, arrivalMs: now, backlog: false))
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

    private func sentMutes() -> [(Int, Int)] {
        sender.sent.compactMap { try? P.decodeFrame($0.1) }.filter { $0.type == P.STEER_MUTE }
            .map { (Int($0.payload[0]), Int($0.payload[1]) | (Int($0.payload[2]) << 8)) }
    }

    private func subject(key: UInt64, src: Int, logical: Int = 0) -> BtrxIgnoreSubject {
        BtrxIgnoreSubject(key: key, srcId: src, logicalId: logical, shortId: "s", companyId: 1, uiName: "A",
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
