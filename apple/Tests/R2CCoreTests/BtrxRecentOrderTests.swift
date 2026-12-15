import XCTest
@testable import R2CCore

/// Build 489: stable Recent list with Refresh.
final class BtrxRecentOrderTests: XCTestCase {
    func testOrderStaysAcrossLastHeardChangesAndNewSourcesAreAppended() {
        let order = BtrxRecentOrder()
        XCTAssertEqual(order.merge([3, 1, 2]), [3, 1, 2])
        XCTAssertEqual(order.merge([2, 3, 1, 4]), [3, 1, 2, 4])
        XCTAssertEqual(order.merge([4, 2, 3]), [3, 2, 4])
        XCTAssertEqual(order.merge([]), [])
        XCTAssertEqual(order.merge([7, 6]), [7, 6])
    }

    func testRefreshResortsByMostRecent() {
        let order = BtrxRecentOrder()
        order.merge([3, 1, 2])
        order.merge([2, 3, 1, 4])
        order.refresh()
        XCTAssertEqual(order.merge([2, 3, 1, 4]), [2, 3, 1, 4])
        XCTAssertEqual(order.merge([5, 4, 3, 2, 1]), [2, 3, 1, 4, 5])
    }
}
