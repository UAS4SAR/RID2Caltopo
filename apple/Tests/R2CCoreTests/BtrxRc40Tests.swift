import XCTest
import CBtrxBearing
@testable import R2CCore

/// RC-40: frozen signals order, eligible ignored count, saved-row matching, label hits.
final class BtrxRc40Tests: XCTestCase {
    func testOrder_merge_appends_new_at_end() {
        let order = BtrxRc39Display.SignalsOrder(keys: [1, 2])
        XCTAssertEqual([UInt64(1), 2], order.merge([2, 1, 4]).keys)
        XCTAssertEqual(1, order.heldNew([2, 1, 4]))
    }

    func testOrder_merge_keeps_aged_out_in_place() {
        let order = BtrxRc39Display.SignalsOrder(keys: [1, 2, 3])
        XCTAssertEqual([UInt64(1), 3], order.merge([1, 3]).keys)
        XCTAssertTrue(BtrxRc39Display.rowStale(key: 2, current: [1, 3], ageMs: 0))
        XCTAssertTrue(BtrxRc39Display.rowStale(key: 1, current: [1, 3], ageMs: BtrxRc34.liveMs + 1))
        XCTAssertFalse(BtrxRc39Display.rowStale(key: 1, current: [1, 3], ageMs: BtrxRc34.liveMs))
    }

    func testOrder_no_resort_until_refresh() {
        let order = BtrxRc39Display.SignalsOrder(keys: [1, 2])
        XCTAssertEqual([UInt64(1), 2], order.merge([2, 1]).keys)
    }

    func testOrder_refresh_resorts_to_rankSignals() {
        let now: Int64 = 100_000_000
        let quiet = src(1, last: now, rssi: -80)
        let loud = src(2, last: now, rssi: -40)
        let ranked = BtrxSignalsOrder.rank([quiet, loud], nowUs: now).map(\.key)
        XCTAssertEqual([UInt64(2), 1], ranked)
        let order = BtrxRc39Display.SignalsOrder(keys: [1, 2])
        XCTAssertEqual([UInt64(1), 2], order.merge(ranked).keys)
        XCTAssertEqual(ranked, order.refresh(ranked).keys)
    }

    func testIgnored_count_eligible_only() {
        let now: Int64 = 200_000_000
        let live = src(1, last: now, rssi: -40)
        let ignored = src(2, last: now, rssi: -40, flags: UInt32(BTRX_BEARING_SRC_IGNORED))
        let hidden = src(3, last: now, rssi: -40)
        let old = src(4, last: now - 130_000_000, rssi: -20, flags: UInt32(BTRX_BEARING_SRC_IGNORED))
        let superseded = src(5, last: now, rssi: -20, flags: UInt32(BTRX_BEARING_SRC_IGNORED), link: BtrxIdentText.linkSuperseded)
        XCTAssertEqual(2, BtrxRc39Display.ignoredCount([live, ignored, hidden, old, superseded], hiddenKeys: [3], nowUs: now))
    }

    /// Dismiss is not an input. A live source stays in the rank and out of the ignored
    /// count unless it is ignored or listed in hiddenKeys. The summary is active and muted only.
    func testCounts_unaffected_by_dismiss() {
        let now: Int64 = 300_000_000
        let active = src(1, last: now, rssi: -70)
        let ignored = src(2, last: now, rssi: -40, flags: UInt32(BTRX_BEARING_SRC_IGNORED))
        let stillShown = src(3, last: now, rssi: -30)
        let sources = [active, ignored, stillShown]
        let hidden: Set<UInt64> = []
        XCTAssertEqual(1, BtrxRc39Display.ignoredCount(sources, hiddenKeys: hidden, nowUs: now))
        XCTAssertEqual(
            [UInt64(3), 1],
            BtrxSignalsOrder.rank(sources.filter { !$0.ignored && !hidden.contains($0.key) }, nowUs: now).map(\.key)
        )
        let summary = BtrxRc39Display.signalsSummary(active: 2, muted: 1)
        XCTAssertEqual("Signals: active 2, muted 1", summary)
        XCTAssertFalse(summary.localizedCaseInsensitiveContains("dismiss"))
        XCTAssertFalse(summary.contains("saved"))
        XCTAssertFalse(summary.contains("ignored"))
    }

    func testSummary_omits_saved_suffix() {
        XCTAssertEqual("Signals: active 3, muted 2", BtrxRc39Display.signalsSummary(active: 3, muted: 2))
        XCTAssertEqual("Signals: active 0, muted 0", BtrxRc39Display.signalsSummary(active: 0, muted: 0))
        XCTAssertFalse(BtrxRc39Display.signalsSummary(active: 3, muted: 2).contains("saved"))
        XCTAssertFalse(BtrxRc39Display.signalsSummary(active: 3, muted: 2).contains("ignored"))
    }

    func testRow_match_requires_src() {
        let row = BtrxIgnoreRow(src: 12, addr: nil, logical: 4)
        XCTAssertTrue(row.matches(subject(key: 1, src: 12, logical: 4)))
        XCTAssertFalse(row.matches(subject(key: 1, src: 12, logical: 5)))
        XCTAssertFalse(row.matches(subject(key: 2, src: 99, logical: 4)))
    }

    func testRow_match_logical_only_row_never_matches() {
        let row = BtrxIgnoreRow(src: nil, addr: nil, logical: 9)
        XCTAssertFalse(row.matches(subject(key: 3, src: 1, logical: 9)))
        XCTAssertFalse(row.matches(subject(key: 0, src: 0, logical: 9)))
    }

    func testMuted_source_is_hidden_by_drawMode() {
        let muted = src(1, last: 0, rssi: -40, flags: UInt32(BTRX_BEARING_SRC_MUTED))
        XCTAssertEqual(BtrxBearingDrawMode.hidden, BtrxBearingView.drawMode(muted, focusKey: 0, focusActive: false, hideOthers: false))
    }

    func testLabelHitAt_returns_key_inside_box() {
        let hits = BtrxRc39Display.LabelHits()
        hits.add(key: 1, left: 0, top: 0, right: 10, bottom: 10)
        hits.add(key: 2, left: 5, top: 5, right: 15, bottom: 15)
        XCTAssertEqual(2, hits.hit(6, 6))
        XCTAssertEqual(1, hits.hit(1, 1))
        XCTAssertNil(hits.hit(20, 20))
    }

    private func subject(key: UInt64, src: Int, logical: Int) -> BtrxIgnoreSubject {
        BtrxIgnoreSubject(key: key, srcId: src, logicalId: logical, shortId: "s", companyId: 0, uiName: "n",
                          name: nil, serviceIds: [], appearance: nil, rssi: -60)
    }

    private func src(_ key: UInt64, last: Int64, rssi: Int, flags: UInt32 = 0, link: Int = 0) -> BtrxBearingSource {
        var source = BtrxBearingSource(index: 0, key: key, shortID: "S\(key)", provisional: false, devClass: 1, rgb: 1,
                                       flags: flags, firstHeardUs: last, lastHeardUs: last, reportsIn: 1, reportsUsed: 1,
                                       reportsInWindow: 1, peakAlpha: 1, estimate: nil, latestRay: nil, lastRssiDbm: rssi)
        source.linkState = link
        source.srcId = Int(key)
        return source
    }
}
