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

    /// 1 Hz SRC_REPORTs used to leave one yaw sample inside the 1 s prune, so the turn stayed unknown.
    func testTurnKeepsOneHertzSamplesAndTrustsOnlyTheNewestOk() {
        XCTAssertEqual(3.0, BtrxPinpoint.TURN_KEEP_S)
        XCTAssertEqual(0.5, BtrxPinpoint.TURN_MIN_DT_S)
        XCTAssertEqual(1.0, BtrxPinpoint.TURN_WINDOW_S)
        // A gap just over 1 s used to prune the older sample. 10 deg in 1.1 s is a right turn.
        XCTAssertEqual(.right, feed(yaw(0, 0, ok: true, epoch: 0), yaw(1_100, 100, ok: true, epoch: 0)))
        XCTAssertEqual(.left, feed(yaw(0, 100, ok: true, epoch: 0), yaw(1_000, 40, ok: true, epoch: 0)))
        XCTAssertEqual(.steady, feed(yaw(0, 0, ok: true, epoch: 0), yaw(1_000, 20, ok: true, epoch: 0)))
        XCTAssertEqual(.steady, feed(yaw(0, 3599, ok: true, epoch: 0), yaw(1_000, 0, ok: true, epoch: 0)))
        // Three 1 Hz reports: the oldest is still inside the 3 s keep.
        XCTAssertEqual(.right, feed(yaw(0, 0, ok: true, epoch: 0), yaw(1_000, 40, ok: true, epoch: 0), yaw(2_000, 80, ok: true, epoch: 0)))
        // Newest not ok: unknown, even after a real turn.
        XCTAssertEqual(.unknown, feed(yaw(0, 0, ok: true, epoch: 0), yaw(1_000, 100, ok: true, epoch: 0), yaw(2_000, 200, ok: false, epoch: 0)))
        // An older not-ok sample sits before the ok run and does not cancel it. 10 deg in 1 s.
        XCTAssertEqual(.right, feed(yaw(0, 0, ok: false, epoch: 0), yaw(1_000, 0, ok: true, epoch: 0), yaw(2_000, 100, ok: true, epoch: 0)))
        // Epoch change: only samples after the change. Two of them still turn; one is unknown.
        XCTAssertEqual(.right, feed(yaw(0, 0, ok: true, epoch: 0), yaw(1_000, 0, ok: true, epoch: 1), yaw(2_000, 100, ok: true, epoch: 1)))
        XCTAssertEqual(.unknown, feed(yaw(0, 0, ok: true, epoch: 0), yaw(1_000, 200, ok: true, epoch: 1)))
        // Shorter than 0.5 s, even with a large yaw step.
        XCTAssertEqual(.unknown, feed(yaw(0, 0, ok: true, epoch: 0), yaw(400, 200, ok: true, epoch: 0)))
        // A sample older than TURN_KEEP_S is gone, so this rate is 10 deg over the kept 3 s (right), not 10 deg over 4 s (steady).
        XCTAssertEqual(.right, feed(yaw(0, 0, ok: true, epoch: 0), yaw(1_000, 0, ok: true, epoch: 0), yaw(4_000, 100, ok: true, epoch: 0)))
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
        XCTAssertEqual(rows[3].tags, ["own?", "new"])
        XCTAssertEqual("0002", rows[0].srcHex)
        XCTAssertEqual(Optional(-40), rows[0].rssiPortDbm)
        XCTAssertNil(rows[0].rssiStbdDbm)
    }

    func testFrozenOrderKeepsPreviousOrderAndAppendsNone() {
        let ranked = BtrxPinpoint.rank([
            picked(1, port: -55, heard: 1),
            picked(2, port: -40, heard: 2, muted: true),
            picked(3, port: -70, heard: 3),
            picked(4, port: -30, heard: 4),
        ], nowUs: 5_000_000)
        XCTAssertEqual(ranked.map(\.key), [UInt64(4), 2, 1, 3])
        let frozen = BtrxPinpoint.frozenOrder(previousKeys: [1, 2, 3], rows: ranked)
        XCTAssertEqual(frozen.map(\.key), [UInt64(1), 2, 3])
        XCTAssertEqual(Optional(-55), frozen[0].rssiPortDbm)
        XCTAssertEqual(frozen[1].tags, ["muted"])
        XCTAssertTrue(frozen.allSatisfy { $0.key != 4 })
        let kept = BtrxPinpoint.rank([picked(2, port: -80, muted: true)], nowUs: 0)[0]
        let later = BtrxPinpoint.rank([picked(1, port: -41), picked(9, port: -20)], nowUs: 0)
        let still = BtrxPinpoint.frozenOrder(previousKeys: [2, 1], rows: later + [kept])
        XCTAssertEqual(still.map(\.key), [UInt64(2), 1])
        XCTAssertEqual(Optional(-80), still[0].rssiPortDbm)
        XCTAssertEqual(Optional(-41), still[1].rssiPortDbm)
        XCTAssertTrue(BtrxPinpoint.frozenOrder(previousKeys: [], rows: ranked).isEmpty)

        let lists = BtrxPinpoint.Lists()
        XCTAssertTrue(lists.setPicker(true))
        lists.store(ranked: BtrxPinpoint.rank([picked(1, port: -40), picked(2, port: -50)], nowUs: 0), resort: true)
        XCTAssertEqual(lists.rows.map(\.key), [UInt64(1), 2])
        let moved = BtrxPinpoint.rank([
            picked(2, port: -30, muted: true),
            picked(3, port: -10),
            picked(1, port: -70),
        ], nowUs: 0)
        lists.store(ranked: moved, resort: false)
        XCTAssertEqual(lists.rows.map(\.key), [UInt64(1), 2])
        XCTAssertEqual(Optional(-30), lists.rows[1].rssiPortDbm)
        XCTAssertEqual(1, lists.pendingNew)
        XCTAssertTrue(lists.noteRefresh())
        lists.store(ranked: moved, resort: true)
        XCTAssertEqual(lists.rows.map(\.key), moved.map(\.key))
        XCTAssertEqual(0, lists.pendingNew)
    }

    func testUnionKeepsMutedOutsideSourcesAndHonestAge() {
        XCTAssertEqual(Int64(-1), BtrxPinpoint.heardAgoS(seenMs: 0, nowMs: 5_000))
        XCTAssertEqual(Int64(0), BtrxPinpoint.heardAgoS(seenMs: 5_000, nowMs: 5_000))
        XCTAssertEqual(Int64(12), BtrxPinpoint.heardAgoS(seenMs: 1_000, nowMs: 13_000))
        let bearing = picked(10, port: -50, heard: 90_000_000)
        var same = picked(10, port: -20)
        same.inBearing = false
        var outside = picked(11, port: -30, muted: true)
        outside.inBearing = false
        outside.heardAgoS = 12
        let merged = BtrxPinpoint.unionBySrc([bearing], [same, outside])
        XCTAssertEqual(merged.map(\.key), [UInt64(10), 11])
        XCTAssertTrue(merged[0].inBearing)
        XCTAssertEqual(Optional(-50), merged[0].rssiPortDbm)
        let rows = BtrxPinpoint.rank(merged, nowUs: 90_000_000)
        let extra = rows.first { $0.key == 11 }!
        XCTAssertEqual(Int64(12), extra.heardAgoS)
        XCTAssertEqual(["muted", "not in bearing"], extra.tags.filter { $0 != "strongest" && $0 != "new" })
        var taggedSource = picked(1, port: -40, focused: true, own: true, fresh: true)
        taggedSource.launch = true
        taggedSource.inBearing = false
        taggedSource.muted = true
        let tagged = BtrxPinpoint.rank([taggedSource], nowUs: 0)[0]
        XCTAssertEqual(["muted", "launch", "own?", "focused", "new", "strongest", "not in bearing"], tagged.tags)
        let seen = BtrxPinpoint.SeenSignal(srcId: 0x00AB, name: "Pod", deviceInfoLine: nil, maker: nil,
                                          rssiPortDbm: -44, rssiStbdDbm: nil, peakRssiDbm: -40, hits: 3,
                                          seenMs: 1_000, appMuted: true)
        let union = BtrxPinpoint.withOutside([bearing], seen: [seen], podMuted: [0x00CD], sessionSrc: [], wallMs: 13_000)
        XCTAssertEqual(Set(union.map(\.srcId)), Set([10, 0x00AB, 0x00CD]))
        let mutedOnly = union.first { $0.srcId == 0x00CD }!
        XCTAssertTrue(BtrxPinpoint.rank([mutedOnly], nowUs: 0).isEmpty)
        XCTAssertEqual(Int64(-1), mutedOnly.heardAgoS)
    }

    func testSnapshotLessNearbyAndPickerRows() {
        let seen = BtrxPinpoint.SeenSignal(srcId: 0x00AB, name: "Pod", deviceInfoLine: "Pod info", maker: "Acme",
                                          rssiPortDbm: -48, rssiStbdDbm: -55, peakRssiDbm: -40, hits: 4,
                                          seenMs: 9_000, appMuted: false)
        let dropped = BtrxPinpoint.SeenSignal(srcId: 0, name: "drop", deviceInfoLine: nil, maker: nil,
                                             rssiPortDbm: nil, rssiStbdDbm: nil, peakRssiDbm: nil, hits: nil,
                                             seenMs: 0, appMuted: false)
        let rows = BtrxPinpoint.rowsWithoutBearing(seen: [seen, dropped], podMuted: [0x00CD], sessionSrc: [0x00AB], wallMs: 13_000)
        XCTAssertEqual(rows.map(\.srcId), [0x00AB])
        let pod = rows[0]
        XCTAssertEqual("Pod", pod.uiName)
        XCTAssertEqual("00ab", pod.srcHex)
        XCTAssertEqual("00ab", pod.shortId)
        XCTAssertEqual(Optional(-48), pod.rssiPortDbm)
        XCTAssertEqual(Optional(-55), pod.rssiStbdDbm)
        XCTAssertEqual(Optional(-40), pod.maxRssiDbm)
        XCTAssertEqual(Optional(-40), pod.lastRssiDbm)
        XCTAssertEqual(Int64(4), pod.heardAgoS)
        XCTAssertEqual(4, pod.reportsInWindow)
        XCTAssertEqual(["muted", "new", "strongest", "not in bearing"], pod.tags)
        XCTAssertTrue(BtrxPinpoint.rowsWithoutBearing(seen: [], podMuted: [], sessionSrc: [], wallMs: 0).isEmpty)
    }

    func testClosedListFeedsDoNoWorkUntilASurfaceOpens() {
        let gate = BtrxPinpoint.ListGate()
        XCTAssertFalse(gate.open)
        XCTAssertFalse(gate.onReport())
        XCTAssertFalse(gate.onReport())
        XCTAssertEqual(0, gate.builds)
        XCTAssertFalse(gate.noteRefresh())
        XCTAssertTrue(gate.setPicker(true))
        XCTAssertFalse(gate.setPicker(true))
        XCTAssertEqual(1, gate.builds)
        XCTAssertTrue(gate.onReport())
        XCTAssertEqual(2, gate.builds)
        XCTAssertTrue(gate.noteRefresh())
        XCTAssertEqual(3, gate.builds)
        XCTAssertFalse(gate.setPicker(false))
        XCTAssertFalse(gate.onReport())
        XCTAssertFalse(gate.noteRefresh())
        XCTAssertEqual(3, gate.builds)
        XCTAssertTrue(gate.setPanel(true))
        XCTAssertTrue(gate.onReport())
        XCTAssertFalse(gate.setPanel(false))
        XCTAssertTrue(gate.setMuteMenu(true))
        XCTAssertTrue(gate.onReport())
        XCTAssertFalse(gate.setMuteMenu(false))
        XCTAssertFalse(gate.onReport())
        XCTAssertEqual(7, gate.builds)

        let desk = BtrxDeskPodModel(log: BtrxTestLogger(), clock: { 0 })
        let closed = desk.pinpointListBuilds
        XCTAssertFalse(desk.notePinpointReport())
        XCTAssertFalse(desk.notePinpointReport())
        XCTAssertEqual(closed, desk.pinpointListBuilds)
        XCTAssertFalse(desk.pinpointListsOpen)
        XCTAssertFalse(desk.notePinpointRefresh())
        XCTAssertTrue(desk.setPinpointPickerOpen(true))
        XCTAssertTrue(desk.pinpointListsOpen)
        XCTAssertEqual(closed + 1, desk.pinpointListBuilds)
        desk.storePinpointRanked(BtrxPinpoint.rank([picked(1, port: -40)], nowUs: 0), resort: true)
        XCTAssertEqual([UInt64(1)], desk.pinpointPickerRows.map(\.key))
        XCTAssertTrue(desk.notePinpointReport())
        XCTAssertEqual(closed + 2, desk.pinpointListBuilds)
        desk.storePinpointRanked(BtrxPinpoint.rank([picked(9, port: -10), picked(1, port: -55)], nowUs: 0), resort: false)
        XCTAssertEqual([UInt64(1)], desk.pinpointPickerRows.map(\.key))
        XCTAssertEqual(Optional(-55), desk.pinpointPickerRows[0].rssiPortDbm)
        XCTAssertEqual(1, desk.pinpointPendingNew)
        XCTAssertFalse(desk.setPinpointPickerOpen(false))
        XCTAssertEqual(0, desk.pinpointPendingNew)
        XCTAssertFalse(desk.notePinpointReport())
        XCTAssertEqual(closed + 2, desk.pinpointListBuilds)
        XCTAssertTrue(desk.setPinpointPanelOpen(true))
        XCTAssertEqual(closed + 3, desk.pinpointListBuilds)
        XCTAssertTrue(desk.notePinpointReport())
        XCTAssertEqual(closed + 4, desk.pinpointListBuilds)
        XCTAssertFalse(desk.setPinpointPanelOpen(false))
        XCTAssertFalse(desk.notePinpointReport())
        XCTAssertEqual(closed + 4, desk.pinpointListBuilds)
        XCTAssertFalse(desk.pinpointListsOpen)
        XCTAssertEqual([UInt64(1)], desk.pinpointPickerRows.map(\.key))
        desk.storePinpointRanked(BtrxPinpoint.rank([picked(4, port: -20)], nowUs: 0), resort: true)
        XCTAssertEqual([UInt64(1)], desk.pinpointPickerRows.map(\.key))
    }

    func testSessionMuteBySrcIdClearsWithoutABearingRow() {
        let name = "btrx-pinpoint-src-" + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        let store = BtrxIgnoreStore(defaults: defaults)
        XCTAssertEqual(store.setRule(BtrxRc33.hideApple, on: true), "BBIGN rule on=hide_apple")
        store.muteSource(subject(key: 4, src: 0x00AB))
        XCTAssertTrue(store.releaseSessionMuteSrc(0x00AB))
        XCTAssertTrue(store.ruleOn(BtrxRc33.hideApple))
        XCTAssertEqual(0, store.rowCount)
        XCTAssertFalse(store.releaseSessionMuteSrc(0))
        XCTAssertFalse(store.sessionSrcIds().contains(0x00AB))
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

    /// Mute… menu copy. The estimate, label, older, and signals-list strings stay.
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
        feed(yaw(0, from, ok: true, epoch: 0), yaw(1_000, to, ok: true, epoch: 0))
    }

    private func feed(_ reports: BtrxPinpoint.Report...) -> BtrxPinpoint.Turn {
        let s = BtrxPinpoint.Session()
        _ = s.open(1)
        var turn = BtrxPinpoint.Turn.unknown
        for r in reports { turn = s.ingest(r, nowMs: r.tMs).view!.turn }
        return turn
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
            // The Desk Pod lists the pod as paired (state 1); only then is the saved hint adopted.
            var k = [UInt8](repeating: 0, count: 12 + 11)
            k[0] = 1; k[2] = 6; k[11] = 1
            BtrxProtocol.putU32(&k, 12, pod)
            k[16] = 1
            k[22] = 1
            desk.onFrame(try! BtrxProtocol.decodeFrame(BtrxProtocol.encodeFrame(BtrxProtocol.POD_KEYS, seq: 99, payload: k)),
                         meta: BtrxRadioMeta(fromNode: 0x66C8_42CA, toNode: 0x66C8_42CA, rxRssi: -45, rxSnr: 9.5, arrivalMs: clock.now, backlog: false))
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
