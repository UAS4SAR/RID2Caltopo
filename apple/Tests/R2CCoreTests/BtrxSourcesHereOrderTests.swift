import XCTest
@testable import R2CCore

/// Build 491: one sources list, sorted by RSSI then age on open and Refresh, stable in between.
final class BtrxSourcesHereOrderTests: XCTestCase {
    private func src(_ key: UInt64, rssi: Int, lastUs: Int64) -> BtrxBearingSource {
        var s = BtrxBearingSource(index: 0, key: key, shortID: "S\(key)", provisional: false, devClass: 1, rgb: 0x2196F3, flags: 0,
                                  firstHeardUs: 0, lastHeardUs: lastUs, reportsIn: 10, reportsUsed: 10, reportsInWindow: 10,
                                  peakAlpha: 0.5, estimate: nil, latestRay: nil, logicalReportsInWindow: 10)
        s.lastRssiDbm = rssi
        return s
    }

    func testOneListWithNoDuplicates() {
        XCTAssertEqual(BtrxSourcesHereOrder.union([2, 5, 7], [7, 9, 2]), [2, 5, 7, 9])
    }

    func testSortedByRssiThenAgeOnOpenAndRefreshAndStableInBetween() {
        let order = BtrxSourcesHereOrder()
        let open = [src(1, rssi: -50, lastUs: 100), src(2, rssi: -50, lastUs: 90), src(3, rssi: -40, lastUs: 10), src(4, rssi: -70, lastUs: 100)]
        XCTAssertEqual(order.arrange(open).map(\.key), [3, 1, 2, 4])
        let later = [src(1, rssi: -30, lastUs: 200), src(2, rssi: -80, lastUs: 200), src(3, rssi: -90, lastUs: 5), src(4, rssi: -20, lastUs: 200), src(5, rssi: -10, lastUs: 200)]
        XCTAssertEqual(order.arrange(later).map(\.key), [3, 1, 2, 4, 5])
        XCTAssertEqual(order.arrange(later.filter { $0.key != 2 }).map(\.key), [3, 1, 4, 5])
        order.requestRefresh()
        XCTAssertEqual(order.arrange(later.filter { $0.key != 2 }).map(\.key), [5, 4, 1, 3])
    }

    func testTiesOnRssiGoToTheMostRecentlyHeard() {
        XCTAssertEqual(BtrxSourcesHereOrder.rank([src(1, rssi: -60, lastUs: 10), src(2, rssi: -60, lastUs: 20)]).map(\.key), [2, 1])
    }
}
