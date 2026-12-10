import XCTest
@testable import R2CCore

/// RC-39: ignoring chip, quiet-banner suppression, signals summary, frozen row order.
final class BtrxRc39Tests: XCTestCase {
    func testChipText_ignoring_when_desk_drone_connected_and_ignored() {
        XCTAssertEqual(
            BtrxRc39Display.chipIgnoring,
            BtrxRc39Display.chipText(deskConnected: true, droneConnected: true, reportsIgnored: true, fallback: "BTRX: no Drone Pod reports")
        )
    }

    func testChipText_fallback_when_any_condition_false() {
        let fallback = "BTRX ready"
        XCTAssertEqual(fallback, BtrxRc39Display.chipText(deskConnected: false, droneConnected: true, reportsIgnored: true, fallback: fallback))
        XCTAssertEqual(fallback, BtrxRc39Display.chipText(deskConnected: true, droneConnected: false, reportsIgnored: true, fallback: fallback))
        XCTAssertEqual(fallback, BtrxRc39Display.chipText(deskConnected: true, droneConnected: true, reportsIgnored: false, fallback: fallback))
    }

    func testSuppressQuietBanner_only_in_ignoring_state() {
        XCTAssertTrue(BtrxRc39Display.suppressQuietBanner(deskConnected: true, droneConnected: true, reportsIgnored: true))
        XCTAssertFalse(BtrxRc39Display.suppressQuietBanner(deskConnected: false, droneConnected: true, reportsIgnored: true))
        XCTAssertFalse(BtrxRc39Display.suppressQuietBanner(deskConnected: true, droneConnected: false, reportsIgnored: true))
        XCTAssertFalse(BtrxRc39Display.suppressQuietBanner(deskConnected: true, droneConnected: true, reportsIgnored: false))
    }

    func testQuietReason_and_readiness_text_suppressed_when_ignoring() {
        let hidden = BtrxQuietReason.reason(
            nowMs: 20_000, watchedLastMs: 0, lastPodFrameMs: nil, lastOtherHeardMs: nil,
            othersIgnored: false, healthAdvSum: nil, healthAgeMs: nil, newSince: 0,
            deskConnected: true, droneConnected: true, reportsIgnored: true)
        XCTAssertNil(hidden)
        let shown = BtrxQuietReason.reason(
            nowMs: 20_000, watchedLastMs: 0, lastPodFrameMs: nil, lastOtherHeardMs: nil,
            othersIgnored: false, healthAdvSum: nil, healthAgeMs: nil, newSince: 0)
        XCTAssertEqual(shown, "No reports from the Drone Pod for 0:20 (radio link)")
        XCTAssertNil(BtrxRc34.priorityQuiet(shown, deskConnected: true, droneConnected: true, reportsIgnored: true))
        XCTAssertEqual(shown, BtrxRc34.priorityQuiet(shown))

        let ignored = BtrxReadiness.evaluate(linkInput(steer: nil, reportsIgnored: true))
        XCTAssertTrue(ignored.fails.contains { $0.id == "link" && $0.text == BtrxReadiness.linkYetText })
        XCTAssertFalse(ignored.bannerBody?.contains("No reports from the Drone Pod") == true)
        let aged = BtrxReadiness.evaluate(linkInput(steer: 20, reportsIgnored: true))
        XCTAssertTrue(aged.fails.contains { $0.id == "link" && $0.text.hasPrefix("No reports from the Drone Pod for ") })
        XCTAssertFalse(aged.bannerBody?.contains("No reports from the Drone Pod") == true)

        let visible = BtrxReadiness.evaluate(linkInput(steer: nil, reportsIgnored: false))
        XCTAssertTrue(visible.bannerBody?.contains(BtrxReadiness.linkYetText) == true)
    }

    func testSignalsSummary_text() {
        XCTAssertEqual("Mute", BtrxRc39Display.mute)
        XCTAssertEqual("Signals: active 3, muted 2", BtrxRc39Display.signalsSummary(active: 3, muted: 2))
        XCTAssertEqual("Signals: active 0, muted 0", BtrxRc39Display.signalsSummary(active: 0, muted: 0))
        XCTAssertFalse(BtrxRc39Display.signalsSummary(active: 3, muted: 2).contains("saved"))
        XCTAssertFalse(BtrxRc39Display.signalsSummary(active: 3, muted: 2).contains("ignored"))
    }

    func testFrozenOrder_keeps_existing_order_and_appends_new() {
        XCTAssertEqual(
            [UInt64(1), 3, 4],
            BtrxRc39Display.frozenOrder(previous: [1, 2, 3], current: [3, 1, 4])
        )
    }

    func testFrozenOrder_drops_vanished_ids() {
        XCTAssertEqual([UInt64(2)], BtrxRc39Display.frozenOrder(previous: [1, 2, 3], current: [2]))
    }

    func testFrozenOrder_resort_on_reopen() {
        XCTAssertEqual([UInt64(3), 1, 2], BtrxRc39Display.frozenOrder(previous: [], current: [3, 1, 2]))
    }

    func testDefaults_declutter_flags_off_focus_trail_on() {
        XCTAssertFalse(BtrxRc39Display.showAlertStack)
        XCTAssertFalse(BtrxRc39Display.showBearingRays)
        XCTAssertFalse(BtrxRc39Display.showStrongestHere)
        XCTAssertFalse(BtrxRc39Display.showNotamWhileBtrx)
        XCTAssertTrue(BtrxRc39Display.showFocusTrail)
        XCTAssertTrue(BtrxRc39Display.focusTrailDrawn(focusKey: 7, trailCount: 2))
        XCTAssertFalse(BtrxRc39Display.strongestHereDrawn())
    }

    private func linkInput(steer: Double?, reportsIgnored: Bool) -> BtrxReadiness.Input {
        var input = BtrxReadiness.Input()
        input.nowMs = 20_000
        input.deskReady = true
        input.paired = true
        input.pairedAgeMs = 10_000
        input.deskConnected = true
        input.droneConnected = true
        input.reportsIgnored = reportsIgnored
        input.steerAgeS = steer
        return input
    }
}
