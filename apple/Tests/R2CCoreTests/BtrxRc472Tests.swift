import XCTest
@testable import R2CCore

/// Build 472: 60 s lists, backlog does not stamp last-heard, order stays until Refresh.
final class BtrxRc472Tests: XCTestCase {
    func testBacklogDoesNotRefreshLastHeard() {
        let store = BtrxDeviceInfoStore()
        store.updateSignal(srcId: 1, rssiPortDbm: -40, rssiStbdDbm: nil, peakRssiDbm: -40, hits: 1, nowMs: 5_000, live: false)
        XCTAssertTrue(store.known().isEmpty)
        store.updateSignal(srcId: 1, rssiPortDbm: -40, rssiStbdDbm: nil, peakRssiDbm: -40, hits: 1, nowMs: 1_000, live: true)
        store.updateSignal(srcId: 1, rssiPortDbm: -50, rssiStbdDbm: nil, peakRssiDbm: -50, hits: 2, nowMs: 9_000, live: false)
        XCTAssertEqual(Int64(1_000), store.known().first?.info.seenMs)
        XCTAssertEqual(Int64(1_000), BtrxFreshness.nextLastHeardHostMs(previousHostMs: 1_000, hostNowMs: 9_000, backlog: true))
        XCTAssertEqual(Int64(9_000), BtrxFreshness.nextLastHeardHostMs(previousHostMs: 1_000, hostNowMs: 9_000, backlog: false))
    }

    func testSixtySecondCutOnRankRecentAndRows() {
        let now: Int64 = 10_000_000_000
        let fresh = src(1, last: now - 10_000_000, rssi: -40)
        let edge = src(2, last: now - 60_000_000, rssi: -50)
        let old = src(3, last: now - 2_000_000_000, rssi: -20)
        let listed = BtrxSignalsOrder().arrange([old, edge, fresh], nowUs: now, holding: false) { _ in false }
        XCTAssertEqual(listed.map(\.key), [1, 2])
        XCTAssertEqual(BtrxRecentSources.list([old, edge, fresh], nowUs: now).map(\.key), [1, 2])
        let seen = BtrxPinpoint.SeenSignal(srcId: 1, name: "A", deviceInfoLine: nil, maker: nil,
                                          rssiPortDbm: -40, rssiStbdDbm: nil, peakRssiDbm: -40, hits: 1,
                                          seenMs: now / 1_000 - 2_000, appMuted: false)
        let rows = BtrxPinpoint.rowsWithoutBearing(seen: [seen], podMuted: [9], sessionSrc: [], wallMs: now / 1_000)
        XCTAssertEqual(rows.map(\.srcId), [1])
        XCTAssertTrue(BtrxPinpoint.rank([picked(4, heardAgo: 61)], nowUs: now).isEmpty)
        XCTAssertEqual(BtrxPinpoint.rank([picked(4, heardAgo: 60)], nowUs: now).count, 1)
    }

    func testSessionResetClearsHolders() {
        let store = BtrxDeviceInfoStore()
        let book = BtrxSignalBook()
        let order = BtrxListOrder()
        let pinpoint = BtrxPinpoint.Session()
        store.updateSignal(srcId: 1, rssiPortDbm: -40, rssiStbdDbm: nil, peakRssiDbm: -40, hits: 1, nowMs: 1_000, live: true)
        order.refresh([1, 2])
        BtrxSessionReset.clearStores(deviceInfo: store, signals: book, order: order, pinpoint: pinpoint)
        XCTAssertTrue(store.known().isEmpty)
        XCTAssertTrue(order.frozenIds.isEmpty)
        XCTAssertEqual(0, order.heldNewCount)
        XCTAssertTrue(BtrxSessionReset.holders.contains("BtrxDeviceInfoStore"))
        XCTAssertTrue(BtrxSessionReset.holders.contains("BtrxBearingLayer.signals"))
        XCTAssertTrue(BtrxSessionReset.holders.contains("BtrxRc33Model"))
    }

    func testFrozenOrderHoldsNewSourcesUntilRefresh() {
        let order = BtrxListOrder()
        order.refresh([1, 2])
        XCTAssertEqual(order.update([2, 1, 3]), [1, 2])
        XCTAssertEqual(1, order.heldNewCount)
        XCTAssertEqual(order.update([1, 3]), [1])
        XCTAssertEqual(1, order.heldNewCount)
        order.refresh([3, 1])
        XCTAssertEqual(order.frozenIds, [3, 1])
        XCTAssertEqual(0, order.heldNewCount)
        XCTAssertEqual("1 new - tap Refresh", BtrxRc39Display.refreshHint(1))
        XCTAssertNil(BtrxRc39Display.refreshHint(0))
    }

    func testScanDoesNotResurrectA2000sSource() {
        let now: Int64 = 3_000_000_000
        let ancient = src(9, last: now - 2_000_000_000, rssi: -20)
        XCTAssertTrue(BtrxSignalsOrder().arrange([ancient], nowUs: now, holding: false) { _ in false }.isEmpty)
        XCTAssertTrue(BtrxRecentSources.list([ancient], nowUs: now).isEmpty)
        let store = BtrxDeviceInfoStore()
        store.updateSignal(srcId: 9, rssiPortDbm: -20, rssiStbdDbm: nil, peakRssiDbm: -20, hits: 1, nowMs: now / 1_000 - 2_000_000, live: true)
        BtrxSessionReset.clearStores(deviceInfo: store, signals: BtrxSignalBook(), order: BtrxListOrder(), pinpoint: BtrxPinpoint.Session())
        XCTAssertTrue(store.known().isEmpty)
    }

    func testBacklogBurstLogsOnce() {
        let burst = BtrxBacklogBurst()
        burst.note(podTMs: 7_600, recordCount: 2)
        burst.note(podTMs: 57_000, recordCount: 3)
        XCTAssertEqual("BBBACKLOG n=2 span_s=49 dropped_stale=5", burst.finish())
        XCTAssertNil(burst.finish())
        burst.note(podTMs: 80_000, recordCount: 1)
        XCTAssertNil(burst.finish())
    }

    private func src(_ key: UInt64, last: Int64, rssi: Int?) -> BtrxBearingSource {
        BtrxBearingSource(index: 0, key: key, shortID: "S\(key)", provisional: false, devClass: 1, rgb: 1, flags: 0,
                          firstHeardUs: 0, lastHeardUs: last, reportsIn: 1, reportsUsed: 1, reportsInWindow: 1,
                          peakAlpha: 1, estimate: nil, latestRay: nil, lastRssiDbm: rssi, companyId: 0, logicalId: Int(key))
    }

    private func picked(_ key: UInt64, heardAgo: Int64) -> BtrxPinpoint.RankSource {
        var row = BtrxPinpoint.RankSource(key: key, srcId: Int(key), uiName: "n", shortId: "s", className: "phone",
                                          maker: nil, deviceInfoLine: nil, lastRssiDbm: -40, maxRssiDbm: -40,
                                          rssiPortDbm: -40, rssiStbdDbm: nil, lastHeardUs: 0, reportsInWindow: 1,
                                          muted: false, focused: false, own: false, fresh: false)
        row.heardAgoS = heardAgo
        return row
    }
}
