import XCTest
@testable import R2CCore

/// Build 492: Mute and Focus are toggles, and a muted source stays in every list.
final class BtrxMuteFocusToggleTests: XCTestCase {
    private func src(_ key: UInt64, _ flags: UInt32 = 0, rssi: Int = -60) -> BtrxBearingSource {
        var s = BtrxBearingSource(index: 0, key: key, shortID: "S\(key)", provisional: false, devClass: 1, rgb: 0x2196F3, flags: flags,
                                  firstHeardUs: 0, lastHeardUs: 1_000_000, reportsIn: 10, reportsUsed: 10, reportsInWindow: 10,
                                  peakAlpha: 0.5, estimate: nil, latestRay: nil, logicalReportsInWindow: 10)
        s.lastRssiDbm = rssi
        return s
    }

    func testLabelsAreToggles() {
        XCTAssertEqual(BtrxBearingText.muteRow, "Mute")
        XCTAssertEqual(BtrxBearingText.unmute, "Unmute")
        XCTAssertEqual(BtrxRc39Display.focus, "Focus")
        XCTAssertEqual(BtrxRc39Display.unfocus, "Unfocus")
    }

    func testFocusMatchesOnlyTheFocusedSource() {
        let a = src(1)
        XCTAssertTrue(BtrxBearingView.keyFocused(a, focusKey: 1))
        XCTAssertFalse(BtrxBearingView.keyFocused(a, focusKey: 2))
        XCTAssertFalse(BtrxBearingView.keyFocused(a, focusKey: 0))
    }

    func testMutedSourcesStayInRecentAndNearby() {
        let muted = src(1, 2, rssi: -40)
        let plain = src(2)
        XCTAssertTrue(muted.muted)
        XCTAssertEqual(Set(BtrxRecentSources.list([muted, plain], nowUs: 1_000_000).map(\.key)), [1, 2])
        let nearby = BtrxSignalsOrder()
        XCTAssertEqual(nearby.arrange([muted, plain], nowUs: 1_000_000, holding: false) { _ in false }.map(\.key).sorted(), [1, 2])
    }

    func testMutedSourceIsNotDrawn() {
        let muted = src(1, 2)
        XCTAssertEqual(BtrxBearingView.drawMode(muted, focusKey: 0, focusActive: false, hideOthers: false), .hidden)
    }
}
