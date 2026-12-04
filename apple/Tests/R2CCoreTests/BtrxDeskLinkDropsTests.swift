import XCTest
@testable import R2CCore

/// Desk Pod link dropouts for one app process: what counts, the cause, and the Link health lines.
/// Same cases as Android's BtrxDeskLinkDropsTest.
final class BtrxDeskLinkDropsTests: XCTestCase {
    typealias Drops = BtrxDeskLinkDrops
    typealias Phase = BtrxDeskPodModel.LinkPhase

    private var zone: TimeZone { TimeZone(identifier: "America/Los_Angeles")! }

    func testClockHmaIsTwelveHourUnpadded() {
        XCTAssertEqual(BtrxDeskPodText.clockHma(local(9, 58), zone: zone), "9:58 AM")
        XCTAssertEqual(BtrxDeskPodText.clockHma(local(12, 5), zone: zone), "12:05 PM")
        XCTAssertEqual(BtrxDeskPodText.clockHm(local(9, 58), zone: zone), "09:58")
    }

    func testDurationWording() {
        XCTAssertEqual(Drops.durationText(0), "0 s")
        XCTAssertEqual(Drops.durationText(1_000), "1 s")
        XCTAssertEqual(Drops.durationText(6_000), "6 s")
        XCTAssertEqual(Drops.durationText(59_000), "59 s")
        XCTAssertEqual(Drops.durationText(60_000), "1 min")
        XCTAssertEqual(Drops.durationText(61_000), "1 min 1 s")
        XCTAssertEqual(Drops.durationText(135_000), "2 min 15 s")
        XCTAssertEqual(Drops.durationText(3_599_000), "59 min 59 s")
        XCTAssertEqual(Drops.durationText(3_600_000), "1 hr")
        XCTAssertEqual(Drops.durationText(3_659_000), "1 hr")
        XCTAssertEqual(Drops.durationText(3_660_000), "1 hr 1 min")
        XCTAssertEqual(Drops.durationText(-5_000), "0 s")
    }

    func testCauseClassification() {
        XCTAssertEqual(Drops.classify("adapter off"), "adapter off")
        XCTAssertEqual(Drops.classify("Bluetooth is off."), "adapter off")
        XCTAssertEqual(Drops.classify("powered off"), "adapter off")
        XCTAssertEqual(Drops.classify("Bluetooth state 4"), "adapter off")
        XCTAssertEqual(Drops.classify("timed out"), "timeout")
        XCTAssertEqual(Drops.classify("connection timed out"), "timeout")
        XCTAssertEqual(Drops.classify("a Bluetooth operation timed out"), "timeout")
        XCTAssertEqual(Drops.classify("disconnected (status 147)"), "disconnected (status 147)")
        XCTAssertEqual(Drops.classify("Bluetooth link lost: disconnected (status 147)"), "disconnected (status 147)")
        XCTAssertEqual(Drops.classify("connection failed (status 8)"), "connection failed (status 8)")
        XCTAssertEqual(Drops.classify("connection failed (status 147)"), "connection failed (status 147)")
        XCTAssertEqual(Drops.cause(lastFailure: "disconnected (status 147)", detail: "Bluetooth is off.", detachReason: "timed out"),
                       "disconnected (status 147)")
        XCTAssertEqual(Drops.cause(lastFailure: nil, detail: "Bluetooth is off.", detachReason: "timed out"), "adapter off")
        XCTAssertEqual(Drops.cause(lastFailure: "  ", detail: "", detachReason: "Bluetooth state 4"), "adapter off")
        let long = String(repeating: "n", count: 90)
        XCTAssertEqual(Drops.classify("Bluetooth link lost: " + long), String(repeating: "n", count: 80))
    }

    func testLogLines() {
        XCTAssertEqual(Drops.droppedLine("disconnected (status 147)"), "Desk Pod link dropped (disconnected (status 147))")
        XCTAssertEqual(Drops.recoveredLine(cause: "disconnected (status 147)", durationMs: 6_000, completed: 3),
                       "Desk Pod link recovered after 6 s (disconnected (status 147)); 3 drop(s) this session")
    }

    func testFirstReadyIsNotADropAndADropoutCompletes() {
        var d = Drops()
        XCTAssertEqual(d.summary(nowMs: 0, zone: zone), "No dropouts this session")
        XCTAssertNil(d.recentLine(nowMs: 0, zone: zone))
        XCTAssertNil(d.onLink(previous: .off, next: .ready, accepted: true, nowMs: local(9, 0)))

        let start = local(9, 58)
        let dropped = d.onLink(previous: .ready, next: .retryWait, accepted: true, nowMs: start, lastFailure: "disconnected (status 147)")
        XCTAssertEqual(dropped, .dropped(cause: "disconnected (status 147)"))
        XCTAssertEqual(d.count, 0)
        XCTAssertEqual(d.drops.count, 1)
        XCTAssertNil(d.drops[0].endedMs)
        XCTAssertEqual(d.summary(nowMs: start + 6_000, zone: zone), "Desk Pod link down since 9:58 AM (6 s so far)")
        XCTAssertEqual(d.recentLine(nowMs: start + 6_000, zone: zone), "Recent dropouts: 9:58 AM ongoing (6 s)")

        let back = d.onLink(previous: .retryWait, next: .ready, accepted: true, nowMs: start + 6_000)
        XCTAssertEqual(back, .recovered(cause: "disconnected (status 147)", durationMs: 6_000, completed: 1))
        XCTAssertEqual(d.count, 1)
        XCTAssertEqual(d.drops[0].endedMs, start + 6_000)
        XCTAssertEqual(d.summary(nowMs: start + 6_000, zone: zone),
                       "Desk Pod link dropped 1 time this session, last at 9:58 AM for 6 s")
        XCTAssertEqual(d.recentLine(nowMs: start + 6_000, zone: zone),
                       "Recent dropouts: 9:58 AM 6 s (disconnected (status 147))")
    }

    func testASecondDropUsesTheLaterTime() {
        var d = Drops()
        complete(&d, at: local(9, 51), durationMs: 2_000, failure: "connection timed out")
        complete(&d, at: local(9, 58), durationMs: 6_000, failure: "disconnected (status 147)")
        XCTAssertEqual(d.count, 2)
        XCTAssertEqual(d.summary(nowMs: local(9, 58) + 6_000, zone: zone),
                       "Desk Pod link dropped 2 times this session, last at 9:58 AM for 6 s")
        XCTAssertEqual(d.recentLine(nowMs: local(9, 58) + 6_000, zone: zone),
                       "Recent dropouts: 9:58 AM 6 s (disconnected (status 147)); 9:51 AM 2 s (timeout)")
    }

    func testOpenDropDoesNotIncreaseTheCompletedCount() {
        var d = Drops()
        complete(&d, at: local(9, 40), durationMs: 1_000, failure: "timed out")
        complete(&d, at: local(9, 45), durationMs: 1_000, failure: "timed out")
        complete(&d, at: local(9, 50), durationMs: 1_000, failure: "timed out")
        let start = local(9, 58)
        _ = d.onLink(previous: .ready, next: .retryWait, accepted: true, nowMs: start, lastFailure: "disconnected (status 147)")
        XCTAssertEqual(d.count, 3)
        XCTAssertEqual(d.summary(nowMs: start + 6_000, zone: zone),
                       "Desk Pod link dropped 3 times this session, down since 9:58 AM (6 s so far)")
        XCTAssertEqual(d.summary(nowMs: start - 1_000, zone: zone),
                       "Desk Pod link dropped 3 times this session, down since 9:58 AM (0 s so far)")
    }

    func testSummaryDurationWording() {
        XCTAssertEqual(summary(durationMs: 0), "Desk Pod link dropped 1 time this session, last at 9:58 AM for 0 s")
        XCTAssertEqual(summary(durationMs: 59_000), "Desk Pod link dropped 1 time this session, last at 9:58 AM for 59 s")
        XCTAssertEqual(summary(durationMs: 60_000), "Desk Pod link dropped 1 time this session, last at 9:58 AM for 1 min")
        XCTAssertEqual(summary(durationMs: 61_000), "Desk Pod link dropped 1 time this session, last at 9:58 AM for 1 min 1 s")
        XCTAssertEqual(summary(durationMs: 3_600_000), "Desk Pod link dropped 1 time this session, last at 9:58 AM for 1 hr")
        XCTAssertEqual(summary(durationMs: 3_660_000), "Desk Pod link dropped 1 time this session, last at 9:58 AM for 1 hr 1 min")
    }

    func testOffAndUsbPauseAreNotDropouts() {
        var d = Drops()
        XCTAssertNil(d.onLink(previous: .ready, next: .off, accepted: true, nowMs: 1_000))
        XCTAssertNil(d.onLink(previous: .off, next: .scanning, accepted: true, nowMs: 2_000))
        XCTAssertNil(d.onLink(previous: .scanning, next: .ready, accepted: true, nowMs: 3_000))
        XCTAssertEqual(d.count, 0)
        XCTAssertTrue(d.drops.isEmpty)
        XCTAssertNil(d.onLink(previous: .ready, next: .pausedForUSB, accepted: true, nowMs: 4_000))
        XCTAssertNil(d.onLink(previous: .pausedForUSB, next: .ready, accepted: true, nowMs: 5_000))
        XCTAssertEqual(d.count, 0)
        XCTAssertTrue(d.drops.isEmpty)
        XCTAssertNil(d.onLink(previous: .ready, next: .retryWait, accepted: false, nowMs: 6_000, lastFailure: "disconnected (status 147)"))
        XCTAssertTrue(d.drops.isEmpty)
    }

    func testAdapterOffIsADropAndALaterPhaseKeepsTheFirstCause() {
        var d = Drops()
        let start = local(9, 58)
        _ = d.onLink(previous: .ready, next: .unavailable, accepted: true, nowMs: start, detail: "Bluetooth is off.")
        XCTAssertEqual(d.drops[0].cause, "adapter off")
        _ = d.onLink(previous: .unavailable, next: .retryWait, accepted: true, nowMs: start + 1_000, lastFailure: "disconnected (status 147)")
        XCTAssertEqual(d.drops.count, 1)
        XCTAssertEqual(d.drops[0].cause, "adapter off")
        XCTAssertNil(d.drops[0].endedMs)
        XCTAssertEqual(d.count, 0)
        _ = d.onLink(previous: .retryWait, next: .ready, accepted: true, nowMs: start + 6_000)
        XCTAssertEqual(d.count, 1)
        XCTAssertEqual(d.drops[0].cause, "adapter off")
        XCTAssertEqual(d.summary(nowMs: start + 6_000, zone: zone),
                       "Desk Pod link dropped 1 time this session, last at 9:58 AM for 6 s")
    }

    func testTwentyOneDropsKeepTheLastTwentyAndTheTrueCount() {
        var d = Drops()
        var t: Int64 = 0
        for i in 1...21 {
            t += 1_000
            _ = d.onLink(previous: .ready, next: .retryWait, accepted: true, nowMs: t, lastFailure: "cause-\(i)")
            t += 1_000
            _ = d.onLink(previous: .retryWait, next: .ready, accepted: true, nowMs: t)
        }
        XCTAssertEqual(d.count, 21)
        XCTAssertEqual(d.drops.count, 20)
        XCTAssertEqual(d.drops.first?.cause, "cause-2")
        XCTAssertEqual(d.drops.last?.cause, "cause-21")
        XCTAssertTrue(d.summary(nowMs: t, zone: zone).hasPrefix("Desk Pod link dropped 21 times this session, last at "))
        let recent = d.recentLine(nowMs: t, zone: zone)!
        XCTAssertTrue(recent.hasPrefix("Recent dropouts: "))
        XCTAssertEqual(recent.split(separator: ";").count, 5)
        XCTAssertTrue(recent.contains("cause-21"))
        XCTAssertTrue(recent.contains("cause-17"))
        XCTAssertFalse(recent.contains("cause-16"))
    }

    func testResetEmptiesTheHistory() {
        var d = Drops()
        complete(&d, at: local(9, 58), durationMs: 6_000, failure: "timed out")
        d.reset()
        XCTAssertEqual(d.count, 0)
        XCTAssertTrue(d.drops.isEmpty)
        XCTAssertEqual(d.summary(nowMs: 0, zone: zone), "No dropouts this session")
        XCTAssertNil(d.recentLine(nowMs: 0, zone: zone))
    }

    private func summary(durationMs: Int64) -> String {
        var d = Drops()
        complete(&d, at: local(9, 58), durationMs: durationMs, failure: "timed out")
        return d.summary(nowMs: local(9, 58) + durationMs, zone: zone)
    }

    private func complete(_ d: inout Drops, at start: Int64, durationMs: Int64, failure: String) {
        _ = d.onLink(previous: .off, next: .ready, accepted: true, nowMs: start - 1)
        _ = d.onLink(previous: .ready, next: .retryWait, accepted: true, nowMs: start, lastFailure: failure)
        _ = d.onLink(previous: .retryWait, next: .ready, accepted: true, nowMs: start + durationMs)
    }

    private func local(_ hour: Int, _ minute: Int) -> Int64 {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = zone
        let date = cal.date(from: DateComponents(year: 2026, month: 12, day: 4, hour: hour, minute: minute, second: 0))!
        return Int64(date.timeIntervalSince1970 * 1000)
    }
}
