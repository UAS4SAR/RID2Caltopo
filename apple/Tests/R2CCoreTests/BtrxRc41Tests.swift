import XCTest
@testable import R2CCore

/// RC-41: focused strength trail, quiet suffix on the reports line, BBCOUNT throttle.
final class BtrxRc41Tests: XCTestCase {
    func testFocusTrail_drawn_when_focused_with_points_and_star_stays_off() {
        XCTAssertTrue(BtrxRc39Display.showFocusTrail)
        XCTAssertFalse(BtrxRc39Display.showStrongestHere)
        XCTAssertTrue(BtrxRc39Display.focusTrailDrawn(focusKey: 7, trailCount: 4))
        XCTAssertFalse(BtrxRc39Display.focusTrailDrawn(focusKey: 0, trailCount: 4))
        XCTAssertFalse(BtrxRc39Display.focusTrailDrawn(focusKey: 7, trailCount: 0))
        XCTAssertFalse(BtrxRc39Display.strongestHereDrawn())
        let previous = BtrxRc39Display.showFocusTrail
        BtrxRc39Display.showFocusTrail = false
        defer { BtrxRc39Display.showFocusTrail = previous }
        XCTAssertFalse(BtrxRc39Display.focusTrailDrawn(focusKey: 7, trailCount: 4))
    }

    func testReportsLine_suffix_only_after_quiet_window() {
        let now: Int64 = 30_000_000
        XCTAssertEqual("4 reports", BtrxRc35.reportsLine(4, nowUs: now, lastHeardUs: now - 9_000_000))
        XCTAssertEqual("4 reports", BtrxRc35.reportsLine(4, nowUs: now, lastHeardUs: now - 10_000_000))
        XCTAssertEqual("4 reports · last heard 0:11 ago", BtrxRc35.reportsLine(4, nowUs: now, lastHeardUs: now - 11_000_000))
        let quiet = BtrxRc35.ellipseLines(name: "Samsung", trend: .steady, rssi: -92, reports: 4, nowUs: now, lastHeardUs: now - 11_000_000)
        XCTAssertEqual("4 reports · last heard 0:11 ago", quiet[2])
        let fresh = BtrxRc35.ellipseLines(name: "Samsung", trend: .steady, rssi: -92, reports: 4, nowUs: now, lastHeardUs: now - 10_000_000)
        XCTAssertEqual("4 reports", fresh[2])
    }

    func testCountLine_throttled_to_once_per_five_seconds() {
        XCTAssertEqual(
            "BBCOUNT src=40516 in=14 used=9 win=6 heard_age_s=39",
            BtrxRc41.countLine(srcId: 40516, reportsIn: 14, reportsUsed: 9, reportsInWindow: 6, heardAgeS: 39)
        )
        XCTAssertTrue(BtrxRc41.countLogged(focused: true, labelShown: false))
        XCTAssertTrue(BtrxRc41.countLogged(focused: false, labelShown: true))
        XCTAssertFalse(BtrxRc41.countLogged(focused: false, labelShown: false))
        var throttle = BtrxRc41.CountThrottle()
        XCTAssertTrue(throttle.allow(key: 7, nowMs: 1_000))
        XCTAssertFalse(throttle.allow(key: 7, nowMs: 5_999))
        XCTAssertTrue(throttle.allow(key: 7, nowMs: 6_000))
        XCTAssertTrue(throttle.allow(key: 8, nowMs: 1_000))
    }
}
