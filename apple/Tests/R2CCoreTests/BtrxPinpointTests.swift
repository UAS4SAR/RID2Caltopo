import XCTest
@testable import R2CCore

/// Pinpoint math, picker order, unmute, and the bulk-mute line (build 467).
/// Same cases as Android's BtrxPinpointTest.kt. Session-mute removal is
/// `BtrxIgnoreStore.releaseSessionMute` (there is no `BtrxPinpoint.dropSessionMute`).
final class BtrxPinpointTests: XCTestCase {
    typealias P = BtrxProtocol

    func testArrowUsesTheDeadbandAndNeedsBothSides() {
        let s = BtrxPinpoint.Session()
        _ = s.open(1)
        XCTAssertEqual(s.ingest(rep(0, 1, -50, -60), nowMs: 0).view!.arrow, .left)
        XCTAssertEqual(s.view(0)?.deltaDb ?? 0, 10, accuracy: 1e-9)
        let ahead = BtrxPinpoint.Session()
        _ = ahead.open(1)
        XCTAssertEqual(ahead.ingest(rep(0, 1, -50, -51), nowMs: 0).view!.arrow, .ahead)
        let right = BtrxPinpoint.Session()
        _ = right.open(1)
        XCTAssertEqual(right.ingest(rep(0, 1, -60, -50), nowMs: 0).view!.arrow, .right)
        let one = BtrxPinpoint.Session()
        _ = one.open(1)
        let missing = one.ingest(rep(0, 1, -58, nil), nowMs: 0).view!
        XCTAssertEqual(missing.arrow, .unknown)
        XCTAssertNil(missing.deltaDb)
        XCTAssertTrue(missing.barsKnown)
        XCTAssertEqual(
            "BBPIN src=0001 rssi_port=-58 rssi_stbd=- delta=- arrow=- turn=- bars=7",
            missing.logLine)
    }

    func testDeadbandIsMeasuredOnTheSmoothedDelta() {
        let s = BtrxPinpoint.Session()
        _ = s.open(1)
        _ = s.ingest(rep(0, 1, -50, -53), nowMs: 0)
        let at = s.ingest(rep(1_000, 1, -50, -50), nowMs: 1_000).view!
        XCTAssertEqual(at.deltaDb ?? 0, 1.5, accuracy: 1e-9)
        XCTAssertEqual(at.arrow, .left)
        let under = BtrxPinpoint.Session()
        _ = under.open(1)
        _ = under.ingest(rep(0, 1, -50, -52), nowMs: 0)
        let below = under.ingest(rep(1_000, 1, -50, -50), nowMs: 1_000).view!
        XCTAssertEqual(below.deltaDb ?? 0, 1.0, accuracy: 1e-9)
        XCTAssertEqual(below.arrow, .ahead)
    }

    func testBarsMapAcrossTheRangeAndClamp() {
        XCTAssertEqual(BtrxPinpoint.barsOf(nil), 0)
        XCTAssertEqual(BtrxPinpoint.barsOf(-110), 0)
        XCTAssertEqual(BtrxPinpoint.barsOf(-100), 0)
        XCTAssertEqual(BtrxPinpoint.barsOf(-70), 5)
        XCTAssertEqual(BtrxPinpoint.barsOf(-40), 10)
        XCTAssertEqual(BtrxPinpoint.barsOf(-30), 10)
        let s = BtrxPinpoint.Session()
        _ = s.open(1)
        let none = s.ingest(rep(0, 1, nil, nil), nowMs: 0).view!
        XCTAssertEqual(none.bars, 0)
        XCTAssertFalse(none.barsKnown)
        XCTAssertEqual("—", none.barsText)
        XCTAssertTrue(none.heard)
    }

    func testTurnFollowsYawChangeNotHeading() {
        XCTAssertEqual(turn(0, 100), .right)
        XCTAssertEqual(turn(100, 40), .left)
        XCTAssertEqual(turn(0, 20), .steady)
        XCTAssertEqual(turn(0, 30), .right)
        XCTAssertEqual(turn(3599, 0), .steady)
        XCTAssertEqual(BtrxPinpoint.unwrapTenths(from: 3599, to: 0), 1)
        let bad = BtrxPinpoint.Session()
        _ = bad.open(1)
        _ = bad.ingest(yaw(0, 0, ok: true, epoch: 0), nowMs: 0)
        XCTAssertEqual(bad.ingest(yaw(1_000, 100, ok: false, epoch: 0), nowMs: 1_000).view!.turn, .unknown)
        let epoch = BtrxPinpoint.Session()
        _ = epoch.open(1)
        _ = epoch.ingest(yaw(0, 100, ok: true, epoch: 0), nowMs: 0)
        XCTAssertEqual(epoch.ingest(yaw(1_000, 100, ok: true, epoch: 1), nowMs: 1_000).view!.turn, .unknown)
        let missing = BtrxPinpoint.Session()
        _ = missing.open(1)
        _ = missing.ingest(yaw(0, nil, ok: false, epoch: 0), nowMs: 0)
        XCTAssertEqual(missing.ingest(yaw(1_000, nil, ok: false, epoch: 0), nowMs: 1_000).view!.turn, .unknown)
    }

    func testNotHeardAfterFiveSecondsAndTheLogUsesDashes() {
        let s = BtrxPinpoint.Session()
        XCTAssertEqual(s.open(7), ["BBPIN open src=0007"])
        XCTAssertTrue(s.ingest(rep(0, 7, -40, -40), nowMs: 0).view!.heard)
        XCTAssertTrue(s.ingest(quiet(4_999), nowMs: 4_999).view!.heard)
        let late = s.ingest(quiet(5_000), nowMs: 5_000).view!
        XCTAssertFalse(late.heard)
        XCTAssertEqual("not heard", late.label)
        XCTAssertEqual("—", late.portText)
        XCTAssertEqual("—", late.arrowText)
        XCTAssertEqual("—", late.turnTag)
        XCTAssertEqual(
            "BBPIN src=0007 rssi_port=- rssi_stbd=- delta=- arrow=- turn=- bars=-",
            late.logLine)
        XCTAssertEqual(s.close(), ["BBPIN close src=0007"])
        XCTAssertTrue(s.close().isEmpty)
    }

    func testDataLineIsAtMostOneHertz() {
        let s = BtrxPinpoint.Session()
        _ = s.open(0xC642)
        let first = s.ingest(rep(0, 0xC642, -58, -66), nowMs: 0)
        XCTAssertEqual(
            ["BBPIN src=c642 rssi_port=-58 rssi_stbd=-66 delta=+8.0 arrow=left turn=- bars=7"],
            first.logs)
        XCTAssertTrue(s.ingest(rep(999, 0xC642, -58, -66), nowMs: 999).logs.isEmpty)
        XCTAssertEqual(s.ingest(rep(1_000, 0xC642, -58, -66), nowMs: 1_000).logs.count, 1)
        XCTAssertTrue(s.ingest(rep(1_999, 0xC642, -58, -66), nowMs: 1_999).logs.isEmpty)
    }

    func testPickerRanksMutedAndFocusedByStrength() {
        let rows = BtrxPinpoint.rank([
            picked(1, port: -60, max: -60, heard: 50, focused: true),
            picked(2, port: -40, max: -30, heard: 10, muted: true),
            picked(3, last: -70, max: -70, heard: 90),
            picked(4, heard: 80, own: true, fresh: true),
        ], nowUs: 1_000_000)
        XCTAssertEqual(rows.map(\.key), [UInt64(2), 1, 3, 4])
        XCTAssertEqual(rows[0].tags, ["muted", "strongest"])
        XCTAssertEqual(rows[1].tags, ["focused"])
        XCTAssertTrue(rows[2].tags.isEmpty)
        XCTAssertEqual(rows[3].tags, ["own", "new"])
        XCTAssertEqual("0002", rows[0].srcHex)
        XCTAssertEqual(Optional(-40), rows[0].rssiPortDbm)
        XCTAssertNil(rows[0].rssiStbdDbm)
    }

    func testPickerBreaksTiesByMaxRssiThenHeardTime() {
        let rows = BtrxPinpoint.rank([
            picked(1, port: -50, max: -40, heard: 1),
            picked(2, port: -50, max: -40, heard: 9),
            picked(3, port: -50, max: -80, heard: 100),
        ], nowUs: 0)
        XCTAssertEqual(rows.map(\.key), [UInt64(2), 1, 3])
    }

    func testUnmuteClearsTheSessionMuteAndSendsRemove() {
        let name = "btrx-pinpoint-unmute-" + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        let store = BtrxIgnoreStore(defaults: defaults)
        XCTAssertEqual(store.setRule(BtrxRc33.hideApple, on: true), "BBIGN rule on=hide_apple")
        store.muteSource(subject(key: 4, src: 0x00C6))
        store.muteSource(subject(key: 9, src: 0))
        XCTAssertEqual(store.rowCount, 1)
        XCTAssertEqual(store.sessionKeyCount, 1)
        XCTAssertTrue(store.releaseSessionMute(srcId: 0x00C6, logicalId: 0, key: 9))
        XCTAssertTrue(store.ruleOn(BtrxRc33.hideApple))
        XCTAssertEqual(store.rowCount, 0)
        XCTAssertEqual(store.sessionKeyCount, 0)
        XCTAssertEqual("BBPIN unmute src=00c6 pod=sent", BtrxPinpoint.unmuteLog(0x00C6, podSent: true))
        XCTAssertEqual("BBPIN unmute src=00c6 pod=none", BtrxPinpoint.unmuteLog(0x00C6, podSent: false))

        store.setPinpointExempt(0x0002)
        let kept = apple(1, 0x0001)
        let exempt = apple(2, 0x0002)
        let decision = store.plan([kept, exempt], focusKey: 0)
        XCTAssertEqual(decision.hideKeys, Set([UInt64(1)]))
        XCTAssertEqual(store.groups([kept, exempt], focusKey: 0).ruleSrc, Set([0x0001]))
        XCTAssertTrue(decision.logs.contains { $0.contains("reason=pinpoint") })

        var planner = BtrxPodMutePlanner()
        let src = BtrxPodMuteSync.Source(srcId: 0x0010, logicalId: 0, label: "a", ageMs: 0, firstHeardUs: 1,
                                         prio: BtrxPodMuteSync.prioRule, rssiDbm: -40)
        XCTAssertEqual(planner.push(nowMs: 0, sources: [src]).frames.map(\.op), [P.MUTE_ADD])
        _ = planner.onSteer(nowMs: BtrxPodMuteSync.graceMs, mutedBit: true, fresh: [])
        var gone = src
        gone.prio = nil
        gone.ageMs = BtrxPodMuteSync.goneMs + 1
        XCTAssertFalse(planner.push(nowMs: 4_000, sources: [gone]).frames.contains { $0.op == P.MUTE_REMOVE })
        planner.setExemptSrc(0x0010)
        let removed = planner.push(nowMs: 5_000, sources: [gone])
        XCTAssertEqual(removed.frames.map(\.op), [P.MUTE_REMOVE])
        XCTAssertEqual(removed.frames.map(\.srcId), [0x0010])
        XCTAssertTrue(planner.takeRemove(0x0010))
        XCTAssertFalse(planner.takeRemove(0x0010))
        defaults.removePersistentDomain(forName: name)
    }

    func testBulkMuteLineCountsOnlyAckedPodMutes() {
        XCTAssertEqual(["Apple", "Samsung"], BtrxPinpoint.ruleNames([BtrxRc33.hideSamsung, BtrxRc33.hideApple]))
        XCTAssertEqual(["Apple"], BtrxPinpoint.ruleNames([BtrxRc33.hideApple, BtrxRc33.androidSearch]))
        XCTAssertNil(BtrxPinpoint.bulkLine([], matched: 0, appOnly: 0))
        XCTAssertEqual("Bulk mutes: Apple, Samsung (4 sources)",
                       BtrxPinpoint.bulkLine(["Apple", "Samsung"], matched: 4, appOnly: 0))
        XCTAssertEqual("Bulk mutes: Apple (1 source)", BtrxPinpoint.bulkLine(["Apple"], matched: 1, appOnly: 0))
        let summary = BtrxPinpoint.bulkSummary(
            rulesOn: [BtrxRc33.hideApple],
            subjects: [apple(1, 0x0001), apple(2, 0x0002, focused: true), apple(3, 0x0003)],
            focusKey: 2, exemptSrc: [0x0003], keptSrc: [0x0001], ackedSrc: Set<Int>())
        XCTAssertEqual(["Apple"], summary.ruleNames)
        XCTAssertEqual(3, summary.matched)
        XCTAssertEqual(1, summary.appOnly)
        XCTAssertEqual("Bulk mutes: Apple (3 sources) · 1 app-only", summary.text ?? "")

        let model = Desk()
        model.ready()
        let a = BtrxPodMuteSync.Source(srcId: 0x0001, logicalId: 0, label: "a", ageMs: 0, firstHeardUs: 1,
                                       prio: BtrxPodMuteSync.prioRule, rssiDbm: -40)
        let b = BtrxPodMuteSync.Source(srcId: 0x0002, logicalId: 0, label: "b", ageMs: 0, firstHeardUs: 2,
                                       prio: BtrxPodMuteSync.prioRule, rssiDbm: -50)
        _ = model.desk.noteBearingMutes([a, b])
        model.ack(P.MUTE_ADD, 0x0001)
        let held = model.desk.podMuteHeld()
        XCTAssertEqual(Set([0x0001, 0x0002]), held.kept)
        XCTAssertEqual(Set([0x0001]), held.acked)
        let line = BtrxPinpoint.bulkSummary(
            rulesOn: [BtrxRc33.hideApple],
            subjects: [apple(1, 0x0001), apple(2, 0x0002)],
            focusKey: 0, exemptSrc: Set<Int>(), keptSrc: held.kept, ackedSrc: held.acked)
        XCTAssertEqual(1, line.appOnly)
        XCTAssertEqual("Bulk mutes: Apple (2 sources) · 1 app-only", line.text ?? "")
        model.sender.sent.removeAll()
        model.desk.setPinpointExempt(0x0001)
        _ = model.desk.noteBearingMutes([a, b])
        XCTAssertTrue(model.sent().contains { $0.0 == P.MUTE_REMOVE && $0.1 == 0x0001 })
        XCTAssertTrue(model.desk.takePinpointRemove(0x0001))
    }

    /// Mute… menu copy. The estimate, label, older, signals-list, and launch Hide strings stay.
    func testCategoryAndFocusStringsSayMute() {
        XCTAssertEqual("Mute…", BtrxRc33.hideMenu)
        XCTAssertEqual("Mute Apple", BtrxRc33.presetTitles[BtrxRc33.hideApple] ?? "")
        XCTAssertEqual("Mute Samsung", BtrxRc33.presetTitles[BtrxRc33.hideSamsung] ?? "")
        XCTAssertEqual("Mute chargers, cameras and appliances", BtrxRc33.presetTitles[BtrxRc33.hideAppliances] ?? "")
        XCTAssertEqual("Mute the others", BtrxBearingView.focusHideOthers)
        XCTAssertEqual("Hide estimates wider than", BtrxBearingView.settingMaxPm)
        XCTAssertEqual("Hide labels with fewer reports than", BtrxBearingView.settingMinReports)
        XCTAssertEqual("Hide older", BtrxBearingText.hideOlder)
        XCTAssertEqual("Hide signals list", BtrxRc33.hideSignals)
        XCTAssertEqual("Hide", BtrxBearingView.launchHide)
        XCTAssertEqual("Searching for an Android: hide Apple", BtrxRc33.presetTitles[BtrxRc33.androidSearch] ?? "")
        XCTAssertEqual("Searching for an iPhone: hide Android", BtrxRc33.presetTitles[BtrxRc33.iphoneSearch] ?? "")
    }

    func testCategoryRulesStartEmptyAndScanEntryClearsThem() {
        let name = "btrx-pinpoint-rules-" + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        let store = BtrxIgnoreStore(defaults: defaults)
        XCTAssertTrue(store.activeRules().isEmpty)
        XCTAssertEqual(0, store.rowCount)
        XCTAssertEqual(0, store.sessionKeyCount)
        XCTAssertEqual(0, BtrxRc33.restoreIgnoredCount(ruleCount: 0, rowCount: 0))
        var mode = BtrxListenMode.ignore
        func setMode(_ next: BtrxListenMode) {
            let from = mode
            let changed = from != next
            mode = next
            _ = BtrxScanIgnoreClear.take(from: from, to: next, changed: changed, store: store)
        }
        setMode(.ignore)
        setMode(.scan)
        setMode(.ignore)
        XCTAssertTrue(store.activeRules().isEmpty)
        XCTAssertEqual(store.setRule(BtrxRc33.hideApple, on: true), "BBIGN rule on=hide_apple")
        XCTAssertEqual(Set([BtrxRc33.hideApple]), store.activeRules())
        setMode(.scan)
        XCTAssertTrue(store.activeRules().isEmpty)
        XCTAssertEqual(0, store.rowCount)
        XCTAssertEqual(0, store.sessionKeyCount)
        XCTAssertEqual(0, BtrxRc33.restoreIgnoredCount(ruleCount: store.ruleCount, rowCount: store.rowCount))
        setMode(.ignore)
        defaults.removePersistentDomain(forName: name)
    }

    private func turn(_ from: Int, _ to: Int) -> BtrxPinpoint.Turn {
        let s = BtrxPinpoint.Session()
        _ = s.open(1)
        _ = s.ingest(yaw(0, from, ok: true, epoch: 0), nowMs: 0)
        return s.ingest(yaw(1_000, to, ok: true, epoch: 0), nowMs: 1_000).view!.turn
    }

    private func rep(_ t: Int64, _ src: Int, _ port: Int?, _ stbd: Int?) -> BtrxPinpoint.Report {
        BtrxPinpoint.Report(tMs: t, yawX10: nil, yawOk: false, yawEpoch: 0,
                            records: [BtrxPinpoint.Report.Record(srcId: src, rssiPort: port, rssiStbd: stbd)])
    }

    private func quiet(_ t: Int64) -> BtrxPinpoint.Report {
        BtrxPinpoint.Report(tMs: t, yawX10: nil, yawOk: false, yawEpoch: 0, records: [])
    }

    private func yaw(_ t: Int64, _ yawX10: Int?, ok: Bool, epoch: Int) -> BtrxPinpoint.Report {
        BtrxPinpoint.Report(tMs: t, yawX10: yawX10, yawOk: ok, yawEpoch: epoch,
                            records: [BtrxPinpoint.Report.Record(srcId: 1, rssiPort: -50, rssiStbd: -50)])
    }

    private func picked(_ key: UInt64, port: Int? = nil, stbd: Int? = nil, last: Int? = nil, max: Int? = nil,
                        heard: Int64 = 0, muted: Bool = false, focused: Bool = false, own: Bool = false,
                        fresh: Bool = false) -> BtrxPinpoint.RankSource {
        BtrxPinpoint.RankSource(key: key, srcId: Int(key), uiName: "n\(key)", shortId: "s\(key)", className: "phone",
                                maker: nil, deviceInfoLine: nil, lastRssiDbm: last, maxRssiDbm: max,
                                rssiPortDbm: port, rssiStbdDbm: stbd, lastHeardUs: heard, reportsInWindow: 3,
                                muted: muted, focused: focused, own: own, fresh: fresh)
    }

    private func apple(_ key: UInt64, _ srcId: Int, focused: Bool = false) -> BtrxIgnoreSubject {
        BtrxIgnoreSubject(key: key, srcId: srcId, logicalId: 0, shortId: "s\(key)", companyId: BtrxRc33.companyApple,
                          uiName: "Apple", name: nil, serviceIds: [], appearance: nil, rssi: -40, focus: focused)
    }

    private func subject(key: UInt64, src: Int) -> BtrxIgnoreSubject {
        BtrxIgnoreSubject(key: key, srcId: src, logicalId: 0, shortId: "s\(key)", companyId: 1, uiName: "A",
                          name: nil, serviceIds: [], appearance: nil, rssi: -40)
    }

    private final class ClockBox: @unchecked Sendable { var now: Int64 = 100_000 }

    private final class Desk {
        let clock: ClockBox
        let sender = FakeSender()
        let desk: BtrxDeskPodModel
        private let pod: UInt32 = 0x0189_68BE
        private let paired = BtrxDeskPodModel.PairedPod(node: 0x0189_68BE, podId: 0x45D3_5AF0, devA: 0x4C8C_125B, devB: 0x351C_2971)
        private var podSeq = 0

        init() {
            let clock = ClockBox()
            self.clock = clock
            desk = BtrxDeskPodModel(log: BtrxTestLogger(), clock: { clock.now })
            desk.attach(sender)
            desk.onConfigured(localNode: 0x66C8_42CA)
        }

        func ready() {
            desk.restorePairedPod(paired, savedIgnoreIds: [])
            desk.setLink(BtrxDeskPodModel.LinkStatus(kind: .usb, phase: .ready))
            let build = 0x0111
            var p = [UInt8](repeating: 0, count: 44)
            BtrxProtocol.putU32(&p, 0, 500)
            p[4] = UInt8(build & 0xFF)
            p[5] = UInt8(build >> 8)
            p[6] = UInt8(BtrxProtocol.roleStarboard)
            p[8] = 1
            podSeq += 1
            desk.onFrame(try! BtrxProtocol.decodeFrame(BtrxProtocol.encodeFrame(BtrxProtocol.HEALTH, seq: podSeq, podId: paired.podId, payload: p)),
                         meta: BtrxRadioMeta(fromNode: pod, toNode: 0xFFFF_FFFF, rxRssi: -45, rxSnr: 9.5, arrivalMs: clock.now, backlog: false))
            sender.isReady = true
            sender.sent.removeAll()
        }

        func ack(_ op: Int, _ srcId: Int) {
            var p = [UInt8](repeating: 0, count: 7)
            p[0] = UInt8(op)
            p[1] = UInt8(srcId & 0xFF)
            p[2] = UInt8((srcId >> 8) & 0xFF)
            p[6] = 1
            podSeq += 1
            desk.onFrame(try! BtrxProtocol.decodeFrame(BtrxProtocol.encodeFrame(BtrxProtocol.MUTE_ACK, seq: podSeq, podId: paired.podId, payload: p)),
                         meta: BtrxRadioMeta(fromNode: pod, toNode: 0xFFFF_FFFF, rxRssi: -45, rxSnr: 9.5, arrivalMs: clock.now, backlog: false))
        }

        func sent() -> [(Int, Int)] {
            sender.sent.compactMap { try? BtrxProtocol.decodeFrame($0.1) }.filter { $0.type == BtrxProtocol.STEER_MUTE }
                .map { (Int($0.payload[0]), Int($0.payload[1]) | (Int($0.payload[2]) << 8)) }
        }
    }

    private final class FakeSender: BtrxFrameSender {
        var isReady = true
        private var seq = 0
        var sent: [(UInt32, [UInt8], Int)] = []
        func nextSeq() -> Int { seq += 1; return seq }
        func sendFrame(to: UInt32, frame: [UInt8], channel: Int) { sent.append((to, frame, channel)) }
    }
}
