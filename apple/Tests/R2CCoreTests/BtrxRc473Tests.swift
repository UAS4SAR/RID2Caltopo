import XCTest
@testable import R2CCore

/// Build 473: temporary mutes while Pinpoint is open, then the user's set comes back.
final class BtrxRc473Tests: XCTestCase {
    private func src(_ id: Int, _ prio: String?, rssi: Int = -40, age: Int64 = 0, first: Int64? = nil) -> BtrxPodMuteSync.Source {
        BtrxPodMuteSync.Source(srcId: id, logicalId: 0, label: "s\(id)", ageMs: age, firstHeardUs: first ?? Int64(id), prio: prio, rssiDbm: rssi)
    }

    private func startLine(_ step: BtrxPodMuteSync.Step) -> String {
        step.logs.first { $0.hasPrefix("BBMUTE pinpoint_temp start") } ?? ""
    }

    func testLineAndLimits() {
        XCTAssertEqual(BtrxPodMuteSync.pinpointTempLine, "Other sources muted while pinpointing")
        XCTAssertEqual(limitLogged(nil), 8)
        XCTAssertEqual(limitLogged(0x010F), 8)
        XCTAssertEqual(limitLogged(0x0110), 32)
    }

    func testSnapshotRestoresAndEachExit() {
        let reasons = [
            BtrxPodMuteSync.reasonClosed, BtrxPodMuteSync.reasonLost, BtrxPodMuteSync.reasonBackground,
            BtrxPodMuteSync.reasonKilled, BtrxPodMuteSync.reasonDisconnect, BtrxPodMuteSync.reasonReset,
        ]
        let sources = [src(1, BtrxPodMuteSync.prioUser, first: 1), src(2, nil), src(3, nil, rssi: -30)]
        for reason in reasons {
            var p = BtrxPodMutePlanner()
            _ = p.push(nowMs: 0, sources: sources)
            let before = p.keptIds()
            p.armPinpointTemp(target: 2)
            let opened = p.push(nowMs: 0, sources: sources)
            XCTAssertTrue(startLine(opened).contains("target=0002"))
            XCTAssertEqual(Set(p.desiredIds()), Set([1, 3]))
            XCTAssertFalse(p.keptIds().contains(3))
            let end = p.endPinpointTemp(reason: reason, nowMs: 1_000, send: reason != BtrxPodMuteSync.reasonDisconnect)
            XCTAssertTrue(end.logs.contains("BBMUTE pinpoint_temp end reason=\(reason) removed=1 restored=0"))
            XCTAssertEqual(p.keptIds(), before)
            XCTAssertEqual(p.desiredIds(), [1])
            XCTAssertFalse(p.tempActive)
            XCTAssertTrue(p.tempSrcIds().isEmpty)
        }
    }

    func testSwitchKeepsTheUserSetAndMovesTheTarget() {
        var p = BtrxPodMutePlanner()
        let sources = [src(1, BtrxPodMuteSync.prioUser), src(2, nil), src(3, nil, rssi: -25)]
        p.armPinpointTemp(target: 2)
        _ = p.push(nowMs: 0, sources: sources)
        p.armPinpointTemp(target: 3)
        let step = p.push(nowMs: 1_000, sources: sources)
        XCTAssertTrue(step.logs.contains { $0.hasPrefix("BBMUTE pinpoint_temp end reason=switch") })
        XCTAssertTrue(step.logs.contains { $0.contains("BBMUTE pinpoint_temp start target=0003") })
        XCTAssertEqual(Set(p.desiredIds()), Set([1, 2]))
        XCTAssertEqual(p.keptIds(), Set([1]))
        XCTAssertTrue(p.tempActive)
    }

    func testStaleStaysAndNewFreshSourcesAreMuted() {
        var p = BtrxPodMutePlanner()
        p.armPinpointTemp(target: 1)
        _ = p.push(nowMs: 0, sources: [src(1, nil), src(2, nil, rssi: -35)])
        XCTAssertEqual(p.desiredIds(), [2])
        _ = p.push(nowMs: 1_000, sources: [src(1, nil), src(2, nil, rssi: -35, age: 90_000)])
        XCTAssertEqual(p.desiredIds(), [2])
        XCTAssertTrue(p.tempActive)
        let added = p.notePinpointFresh(srcId: 9, rssiDbm: -15, nowMs: 2_000)
        XCTAssertTrue(p.desiredIds().contains(9))
        XCTAssertTrue(added.frames.contains { $0.srcId == 9 && $0.op == BtrxProtocol.MUTE_ADD })
        _ = p.push(nowMs: 3_000, sources: [src(1, nil), src(4, nil, age: 60_001), src(5, nil, age: 60_000)])
        XCTAssertFalse(p.tempSrcIds().contains(4))
        XCTAssertTrue(p.desiredIds().contains(5))
        let lost = p.endPinpointTemp(reason: BtrxPodMuteSync.reasonLost, nowMs: 4_000, send: true)
        XCTAssertTrue(lost.logs.contains { $0.contains("reason=lost") })
        XCTAssertTrue(p.desiredIds().isEmpty)
    }

    func testLimitUsesFreeSlotsLoudestFirstAndAUserMuteDisplacesATemp() {
        var p = BtrxPodMutePlanner()
        p.notePod(podId: 1, buildHash: 0x010F)
        let users = (1...6).map { src($0, BtrxPodMuteSync.prioUser, first: Int64($0)) }
        let others = [
            src(10, nil, rssi: -10, first: 10),
            src(11, nil, rssi: -20, first: 11),
            src(12, nil, rssi: -30, first: 12),
            src(13, nil, rssi: -10, first: 1),
            src(14, nil, rssi: -40, first: 14),
        ]
        let sources = users + [src(7, nil)] + others
        p.armPinpointTemp(target: 7)
        let opened = p.push(nowMs: 0, sources: sources)
        XCTAssertEqual(startLine(opened), "BBMUTE pinpoint_temp start target=0007 others=11 sent=2 app_only=3 limit=8")
        _ = p.push(nowMs: 1_000, sources: sources)
        XCTAssertEqual(Set(p.desiredIds().filter { $0 >= 10 }), Set([13, 10]))
        XCTAssertEqual(p.keptIds(), Set(1...6))
        XCTAssertTrue(p.warnings().isEmpty)
        XCTAssertTrue(p.tempSrcIds().isDisjoint(with: p.keptIds()))
        XCTAssertEqual(p.tempSrcIds().subtracting(p.desiredIds()), Set([11, 12, 14]))
        let displaced = p.push(nowMs: 2_000, sources: sources + [src(8, BtrxPodMuteSync.prioUser, first: 8)])
        XCTAssertEqual(p.keptIds(), Set(1...6).union([8]))
        XCTAssertFalse(p.desiredIds().contains(10))
        XCTAssertTrue(p.desiredIds().contains(13))
        XCTAssertTrue(displaced.frames.contains { $0.srcId == 10 && $0.op == BtrxProtocol.MUTE_REMOVE && $0.prio == BtrxPodMuteSync.prioTemp })
        XCTAssertTrue(displaced.frames.contains { $0.srcId == 8 && $0.op == BtrxProtocol.MUTE_ADD && $0.prio == BtrxPodMuteSync.prioUser })
    }

    func testPacingStaysAtFourFramesPerSecond() {
        var p = BtrxPodMutePlanner()
        p.notePod(podId: 1, buildHash: 0x0110)
        let sources = [src(1, nil)] + (2...20).map { src($0, nil, rssi: -$0) }
        p.armPinpointTemp(target: 1)
        let step = p.push(nowMs: 0, sources: sources)
        XCTAssertEqual(step.frames.count, 4)
        XCTAssertTrue(step.frames.allSatisfy { $0.op == BtrxProtocol.MUTE_ADD && $0.prio == BtrxPodMuteSync.prioTemp })
    }

    func testCloseUsesMuteClearWhenItBeatsPerIdRemoves() {
        let none = closeFrames(userCount: 0, tempCount: 4)
        XCTAssertEqual(none.map(\.op), [BtrxProtocol.MUTE_CLEAR])
        XCTAssertEqual(none.first?.srcId, 0)

        let some = closeFrames(userCount: 2, tempCount: 5)
        XCTAssertEqual(some.first?.op, BtrxProtocol.MUTE_CLEAR)
        XCTAssertEqual(Set(some.filter { $0.op == BtrxProtocol.MUTE_ADD }.map(\.srcId)), Set([1, 2]))
        XCTAssertFalse(some.contains { $0.op == BtrxProtocol.MUTE_REMOVE })

        let fallback = closeFrames(userCount: 2, tempCount: 3)
        XCTAssertFalse(fallback.contains { $0.op == BtrxProtocol.MUTE_CLEAR })
        XCTAssertEqual(fallback.filter { $0.op == BtrxProtocol.MUTE_REMOVE }.count, 3)
    }

    func testCloseClearsTemporaryMuteUiState() {
        var p = BtrxPodMutePlanner()
        p.notePod(podId: 1, buildHash: 0x0110)
        let sources = [src(1, nil)] + (2...6).map { src($0, nil, rssi: -$0) }
        p.armPinpointTemp(target: 1)
        _ = p.push(nowMs: 0, sources: sources)
        let temps = p.tempSrcIds()
        XCTAssertFalse(temps.isEmpty)
        let acks = BtrxMuteAckTrack()
        for id in temps {
            _ = acks.onAck(.init(op: BtrxProtocol.MUTE_ADD, srcId: id, result: 0, evicted: 0, muteCount: temps.count))
        }
        _ = p.endPinpointTemp(reason: BtrxPodMuteSync.reasonClosed, nowMs: 2_000, send: true)
        XCTAssertFalse(p.tempActive)
        XCTAssertTrue(p.tempSrcIds().isEmpty)
        XCTAssertTrue(p.keptIds().isEmpty)
        for id in temps where !p.keptIds().contains(id) { acks.markNotHeld(id) }
        XCTAssertTrue(acks.heldIds().isDisjoint(with: temps))
    }

    private func closeFrames(userCount: Int, tempCount: Int) -> [BtrxPodMuteSync.Send] {
        var p = BtrxPodMutePlanner()
        p.notePod(podId: 1, buildHash: 0x0110)
        let users = (1...max(userCount, 1)).prefix(userCount).map { src($0, BtrxPodMuteSync.prioUser, first: Int64($0)) }
        let target = 100
        let temps = (1...tempCount).map { src(200 + $0, nil, rssi: -$0, first: Int64(200 + $0)) }
        let sources = Array(users) + [src(target, nil)] + temps
        if userCount > 0 { _ = p.push(nowMs: 0, sources: sources) }
        p.armPinpointTemp(target: target)
        _ = p.push(nowMs: 0, sources: sources)
        var now: Int64 = 1_000
        while p.desiredIds().filter({ $0 >= 200 }).count < tempCount && now < 20_000 {
            _ = p.push(nowMs: now, sources: sources)
            _ = p.drainDue(nowMs: now)
            now += 1_000
        }
        XCTAssertEqual(tempCount, p.desiredIds().filter({ $0 >= 200 }).count)
        for _ in 0..<4 {
            _ = p.drainDue(nowMs: now)
            now += 1_000
        }
        var frames = p.endPinpointTemp(reason: BtrxPodMuteSync.reasonClosed, nowMs: now, send: true).frames
        now += 1_000
        for _ in 0..<12 {
            frames.append(contentsOf: p.drainDue(nowMs: now).frames)
            now += 1_000
        }
        return frames
    }

    func testReconnectAndNextLaunchLeakNothing() {
        let sources = [src(1, BtrxPodMuteSync.prioUser), src(2, nil), src(3, nil, rssi: -22)]
        var p = BtrxPodMutePlanner()
        p.armPinpointTemp(target: 2)
        _ = p.push(nowMs: 0, sources: sources)
        _ = p.endPinpointTemp(reason: BtrxPodMuteSync.reasonDisconnect, nowMs: 1_000, send: false)
        let reset = p.onSessionReset(nowMs: 2_000, reason: BtrxPodMuteSync.reasonReconnect)
        XCTAssertTrue(reset.frames.allSatisfy { $0.prio != BtrxPodMuteSync.prioTemp })
        XCTAssertEqual(p.desiredIds(), [1])
        _ = p.onScanMuteReset(nowMs: 3_000)
        XCTAssertFalse(p.desiredIds().contains(3))
        var next = BtrxPodMutePlanner()
        let again = next.push(nowMs: 0, sources: sources)
        XCTAssertEqual(next.desiredIds(), [1])
        XCTAssertFalse(again.logs.contains { $0.contains("pinpoint_temp") })
        XCTAssertFalse(next.tempActive)
    }

    private func limitLogged(_ build: Int?) -> Int {
        var p = BtrxPodMutePlanner()
        p.notePod(podId: 1, buildHash: build)
        let sources = [src(1, nil)] + (2...5).map { src($0, nil, rssi: -$0) }
        p.armPinpointTemp(target: 1)
        let line = startLine(p.push(nowMs: 0, sources: sources))
        guard let range = line.range(of: #"limit=(\d+)"#, options: .regularExpression) else { return -1 }
        return Int(line[range].dropFirst("limit=".count)) ?? -1
    }
}
