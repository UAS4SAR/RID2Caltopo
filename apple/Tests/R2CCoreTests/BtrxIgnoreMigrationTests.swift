import XCTest
@testable import R2CCore

/// Build 492: app-side ignores become mutes, and no list drops a source for being ignored.
final class BtrxIgnoreMigrationTests: XCTestCase {
    private func src(_ key: UInt64, _ f: UInt32) -> BtrxBearingSource {
        var s = BtrxBearingSource(index: 0, key: key, shortID: "S\(key)", provisional: false, devClass: 1, rgb: 0x2196F3, flags: f,
                                  firstHeardUs: 0, lastHeardUs: 1_000_000, reportsIn: 10, reportsUsed: 10, reportsInWindow: 10,
                                  peakAlpha: 0.5, estimate: nil, latestRay: nil, logicalReportsInWindow: 10)
        s.lastRssiDbm = -67
        return s
    }

    func testIgnoredSourcesMigrateToMutes() {
        let plan = BtrxIgnoreMigration.plan([
            BtrxIgnoreMigration.Source(key: 1, srcId: 0x11, ignored: true),
            BtrxIgnoreMigration.Source(key: 2, srcId: 0, ignored: false),
            BtrxIgnoreMigration.Source(key: 3, srcId: 0x33, ignored: true),
            BtrxIgnoreMigration.Source(key: 1, srcId: 0x11, ignored: true),
        ])
        XCTAssertEqual(plan.keys, [1, 3])
        XCTAssertEqual(plan.srcIds, [0x11, 0x33])
    }

    func testNothingToMigrateWhenNoneIgnored() {
        XCTAssertTrue(BtrxIgnoreMigration.plan([BtrxIgnoreMigration.Source(key: 2, srcId: 5, ignored: false)]).keys.isEmpty)
    }

    func testRecentListKeepsIgnoredSources() {
        let sources = [src(1, 1), src(2, 0)]
        XCTAssertTrue(sources[0].ignored)
        XCTAssertEqual(Set(BtrxRecentSources.list(sources, nowUs: 1_000_000).map(\.key)), [1, 2])
    }

    func testRowShowsRssi() {
        XCTAssertEqual(BtrxSourcesHereOrder.rssiText(src(1, 0)), "-67 dBm")
        var none = src(1, 0)
        none.lastRssiDbm = nil
        none.maxRssiDbm = nil
        XCTAssertEqual(BtrxSourcesHereOrder.rssiText(none), "— dBm")
    }
}
