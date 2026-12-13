import XCTest
import CBtrxBearing
@testable import R2CCore

/// Build 475: ranked replacement addresses after a source goes quiet.
final class BtrxRc475Tests: XCTestCase {
    private let quietLast: Int64 = 100_000_000
    private var now: Int64 { quietLast + 9_000_000 }

    func testConstantsMatchTheSpec() {
        XCTAssertEqual(BtrxRc475.BEFORE_S, Int64(10))
        XCTAssertEqual(BtrxRc475.AFTER_S, Int64(20))
        XCTAssertEqual(BtrxRc475.RSSI_TOL_DB, 6.0)
        XCTAssertEqual(BtrxRc475.RATE_RATIO_MAX, 2.0)
        XCTAssertEqual(BtrxRc475.MAX_CANDIDATES, 2)
        XCTAssertEqual(BtrxRc475.MIN_SCORE, 0.35)
    }

    func testKensSamsungRanksTwoAndDropsAWeakerThird() throws {
        let quiet = src(1, "Samsung/0x42-1", first: quietLast - 10_000_000, last: quietLast, rssi: -88, reports: 27)
        let bsi = src(2, "@BsiJH6/#1D63-23", first: quietLast - 10_000_000, last: now, rssi: -87, reports: 41)
        let z1 = src(3, "@Z1OvO/#7FB5-25", first: quietLast - 5_000_000, last: now, rssi: -86, reports: 31)
        let weaker = src(4, "Samsung/0x42-9", first: quietLast - 8_000_000, last: now, rssi: -84, reports: 69)
        let ranked = BtrxRc475.rank(quiet, sources: [quiet, bsi, z1, weaker], nowUs: now)
        XCTAssertEqual(ranked.map(\.label), ["@Z1OvO/#7FB5-25", "@BsiJH6/#1D63-23"])
        XCTAssertEqual(ranked.count, 2)
        XCTAssertGreaterThanOrEqual(ranked[0].score, ranked[1].score)
        XCTAssertTrue(ranked.allSatisfy { $0.score >= BtrxRc475.MIN_SCORE })
        let bsiRow = try XCTUnwrap(ranked.first { $0.label.hasPrefix("@BsiJH6") })
        XCTAssertEqual(bsiRow.rssiDbm, -87)
        XCTAssertEqual(bsiRow.reports, 41)
        let line = BtrxRc475.logLine(quiet: quiet.uiName, ranked: ranked)
        XCTAssertTrue(line.hasPrefix("BBROTATE quiet=Samsung/0x42-1 n=2 best=@Z1OvO/#7FB5-25 "))
        assertNoCoordinates(line)
        let watch = BtrxRc475.Watch()
        XCTAssertEqual(watch.note(quiet: quiet.uiName, ranked: ranked), Optional(line))
        XCTAssertNil(watch.note(quiet: quiet.uiName, ranked: ranked))
    }

    func testGatesDropMakeRssiRateWindowMuteAndLowScore() {
        let quiet = src(1, "Samsung/0x42-1", first: quietLast - 10_000_000, last: quietLast, rssi: -88, reports: 27)
        let apple = src(5, "Apple/phone", first: quietLast, last: now, rssi: -88, reports: 24, company: 0x004C, model: 0x10)
        XCTAssertTrue(BtrxRc475.rank(quiet, sources: [quiet, apple], nowUs: now).isEmpty)
        let off7 = src(6, "Samsung/0x42-7", first: quietLast, last: now, rssi: -81, reports: 24)
        XCTAssertTrue(BtrxRc475.rank(quiet, sources: [quiet, off7], nowUs: now).isEmpty)
        let edge6 = src(7, "Samsung/0x42-6", first: quietLast, last: now, rssi: -82, reports: 24)
        XCTAssertEqual(BtrxRc475.rank(quiet, sources: [quiet, edge6], nowUs: now).map(\.label), ["Samsung/0x42-6"])
        let fastNow = quietLast + 10_000_000
        let fast = src(8, "Samsung/0x42-fast", first: quietLast, last: fastNow, rssi: -88, reports: 81)
        XCTAssertTrue(BtrxRc475.rank(quiet, sources: [quiet, fast], nowUs: fastNow).isEmpty)
        let twice = src(9, "Samsung/0x42-2x", first: quietLast, last: fastNow, rssi: -88, reports: 54)
        XCTAssertEqual(BtrxRc475.rank(quiet, sources: [quiet, twice], nowUs: fastNow).map(\.label), ["Samsung/0x42-2x"])
        let early = src(10, "Samsung/0x42-early", first: quietLast - 11_000_000, last: now, rssi: -88, reports: 40)
        XCTAssertTrue(BtrxRc475.rank(quiet, sources: [quiet, early], nowUs: now).isEmpty)
        var muted = src(2, "@BsiJH6/#1D63-23", first: quietLast - 10_000_000, last: now, rssi: -87, reports: 41)
        muted.flags = UInt32(BTRX_BEARING_SRC_MUTED)
        XCTAssertTrue(BtrxRc475.rank(quiet, sources: [quiet, muted], nowUs: now).isEmpty)
        XCTAssertEqual(
            BtrxRc475.rank(quiet, sources: [quiet, muted], nowUs: now, tempAudibleKeys: [muted.key]).map(\.label),
            ["@BsiJH6/#1D63-23"])
        XCTAssertTrue(BtrxRc475.rank(quiet, sources: [quiet, muted], nowUs: now, blockedKeys: [muted.key], tempAudibleKeys: [muted.key]).isEmpty)
        let weakLast = quietLast + 30_000_000
        let weak = src(11, "Samsung/0x42-weak", first: quietLast + 20_000_000, last: weakLast, rssi: -82, reports: 54)
        XCTAssertTrue(BtrxRc475.rank(quiet, sources: [quiet, weak], nowUs: weakLast).isEmpty)
        let none = BtrxRc475.sentence(label: quiet.uiName, quietMs: 30_000, othersLive: true, candidates: [])
        XCTAssertFalse(none.contains("No likely new address"))
        XCTAssertFalse(none.contains("New since"))
    }

    func testACandidateOlderThanSixtySecondsDropsOut() {
        let quiet = src(1, "Samsung/0x42-1", first: quietLast - 10_000_000, last: quietLast, rssi: -88, reports: 27)
        let cand = src(2, "@BsiJH6/#1D63-23", first: quietLast, last: quietLast + 5_000_000, rssi: -87, reports: 14)
        let freshNow = quietLast + 20_000_000
        let staleNow = quietLast + 70_000_000
        XCTAssertEqual(BtrxRc475.rank(quiet, sources: [quiet, cand], nowUs: freshNow).map(\.label), ["@BsiJH6/#1D63-23"])
        XCTAssertTrue(BtrxRc475.rank(quiet, sources: [quiet, cand], nowUs: staleNow).isEmpty)
        let line = BtrxRc475.logLine(quiet: quiet.uiName, ranked: [])
        XCTAssertTrue(line.contains("n=0 best=-"))
        assertNoCoordinates(line)
    }

    func testFocusMovesOnlyWhenTheRowIsTapped() {
        let quiet = src(1, "Samsung/0x42-1", first: quietLast - 10_000_000, last: quietLast, rssi: -88, reports: 27)
        let bsi = src(2, "@BsiJH6/#1D63-23", first: quietLast - 10_000_000, last: now, rssi: -87, reports: 41)
        let z1 = src(3, "@Z1OvO/#7FB5-25", first: quietLast - 5_000_000, last: now, rssi: -86, reports: 31)
        let sources = [quiet, bsi, z1]
        let chooser = BtrxRc475.Chooser(focusKey: quiet.key)
        let ranked = chooser.tick(quiet, sources: sources, nowUs: now)
        XCTAssertEqual(chooser.focusKey, quiet.key)
        XCTAssertEqual(chooser.pinpointSrc, 0)
        XCTAssertFalse(ranked.isEmpty)
        _ = chooser.tick(quiet, sources: sources, nowUs: now)
        XCTAssertEqual(chooser.focusKey, quiet.key)
        let follow = chooser.tap(ranked[0], quietLabel: quiet.uiName, via: BtrxRc475.VIA_FOCUS)
        XCTAssertEqual(chooser.focusKey, ranked[0].key)
        XCTAssertEqual(chooser.pinpointSrc, 0)
        XCTAssertEqual(follow, "BBROTATE follow quiet=Samsung/0x42-1 to=@Z1OvO/#7FB5-25 rank=1 via=focus")
        assertNoCoordinates(follow)
        _ = chooser.tick(quiet, sources: sources, nowUs: now)
        XCTAssertEqual(chooser.focusKey, ranked[0].key)
        let pin = BtrxRc475.Chooser(focusKey: quiet.key)
        let pinLog = pin.tap(ranked[0], quietLabel: quiet.uiName, via: BtrxRc475.VIA_PINPOINT)
        XCTAssertEqual(pin.focusKey, quiet.key)
        XCTAssertEqual(pin.pinpointSrc, ranked[0].srcId)
        XCTAssertTrue(pinLog.contains("via=pinpoint"))
        assertNoCoordinates(pinLog)
    }

    func testPinpointPickRecomputesTempMutesAndLeavesUserMutes() {
        var p = BtrxPodMutePlanner()
        let sources = [
            srcMute(9, BtrxPodMuteSync.prioUser),
            srcMute(1, nil),
            srcMute(2, nil, rssi: -55),
            srcMute(3, nil, rssi: -60),
        ]
        p.armPinpointTemp(target: 1)
        _ = p.push(nowMs: 0, sources: sources)
        XCTAssertTrue(p.desiredIds().contains(2))
        XCTAssertEqual(p.keptIds(), Set([9]))
        XCTAssertTrue(p.setRotateExempt([2, 9]))
        _ = p.push(nowMs: 1_000, sources: sources)
        XCTAssertFalse(p.tempSrcIds().contains(2))
        XCTAssertFalse(p.desiredIds().contains(2))
        XCTAssertTrue(p.desiredIds().contains(3))
        XCTAssertTrue(p.desiredIds().contains(9))
        XCTAssertEqual(p.keptIds(), Set([9]))
        let fresh = p.notePinpointFresh(srcId: 2, rssiDbm: -20, nowMs: 1_500)
        XCTAssertTrue(fresh.frames.isEmpty)
        XCTAssertFalse(p.tempSrcIds().contains(2))
        p.armPinpointTemp(target: 2)
        _ = p.setRotateExempt([])
        _ = p.push(nowMs: 2_000, sources: sources)
        XCTAssertFalse(p.desiredIds().contains(2))
        XCTAssertTrue(p.desiredIds().contains(1))
        XCTAssertEqual(p.keptIds(), Set([9]))
        XCTAssertFalse(p.keptIds().contains(1))
        XCTAssertFalse(p.keptIds().contains(2))
    }

    private func assertNoCoordinates(_ line: String) {
        XCTAssertFalse(line.contains("lat"))
        XCTAssertFalse(line.contains("lon"))
        XCTAssertNil(line.range(of: #"-?\d{1,3}\.\d{3,}"#, options: .regularExpression))
    }

    private func srcMute(_ id: Int, _ prio: String?, rssi: Int = -40) -> BtrxPodMuteSync.Source {
        BtrxPodMuteSync.Source(srcId: id, logicalId: 0, label: "s\(id)", ageMs: 0, firstHeardUs: Int64(id), prio: prio, rssiDbm: rssi)
    }

    private func src(_ key: UInt64, _ label: String, first: Int64, last: Int64, rssi: Int, reports: Int,
                     company: Int = 0x0075, model: Int = 0x42) -> BtrxBearingSource {
        var s = BtrxBearingSource(
            index: 0, key: key, shortID: label, provisional: false, devClass: 0, rgb: 1, flags: 0,
            firstHeardUs: first, lastHeardUs: last, reportsIn: reports, reportsUsed: reports, reportsInWindow: reports,
            peakAlpha: 1, estimate: nil, latestRay: nil, srcId: Int(key), companyId: company, make: company,
            modelKind: BtrxIdentText.modelMfgType, model: model, addrType: 0)
        s.shortLabel = label
        s.lastRssiDbm = rssi
        return s
    }
}
