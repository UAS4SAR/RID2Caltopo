import XCTest
@testable import R2CCore

/// Build 490: tapped-source rows keep their places; Refresh re-sorts.
final class BtrxPanelPinTests: XCTestCase {
    private func src(_ key: UInt64, rssi: Int, lastUs: Int64) -> BtrxBearingSource {
        var s = BtrxBearingSource(index: 0, key: key, shortID: "S\(key)", provisional: false, devClass: 1, rgb: 0x2196F3, flags: 0,
                                  firstHeardUs: 0, lastHeardUs: lastUs, reportsIn: 10, reportsUsed: 10, reportsInWindow: 10,
                                  peakAlpha: 0.5, estimate: nil, latestRay: nil, logicalReportsInWindow: 10)
        s.lastRssiDbm = rssi
        return s
    }
    private func s(_ seconds: Double) -> Int64 { Int64(seconds * 1e6) }
    private func live(_ l: [BtrxBearingSource]) -> [UInt64: BtrxBearingSource] { Dictionary(l.map { ($0.key, $0) }, uniquingKeysWith: { a, _ in a }) }

    func testOrderStaysAcrossLastHeardAndStaleChangesAndDroppedPasses() {
        let order = BtrxPanelOrder(), pin = BtrxPinnedRows()
        let rows: [UInt64] = [1, 2, 3]
        func pass(_ l: [BtrxBearingSource], _ now: Int64) -> [UInt64] {
            order.arrange(pin.resolve(rows, live: live(l)), nowUs: now, holding: false, showOlder: false).map(\.key)
        }
        let first = pass([src(1, rssi: -60, lastUs: s(100)), src(2, rssi: -50, lastUs: s(100)), src(3, rssi: -70, lastUs: s(100))], s(100))
        XCTAssertEqual(first, [2, 1, 3])
        XCTAssertEqual(pass([src(1, rssi: -60, lastUs: s(100)), src(2, rssi: -50, lastUs: s(100)), src(3, rssi: -30, lastUs: s(110))], s(110)), first)
        XCTAssertEqual(pass([src(1, rssi: -60, lastUs: s(100)), src(3, rssi: -30, lastUs: s(112))], s(112)), first)
        XCTAssertEqual(pass([src(1, rssi: -60, lastUs: s(100)), src(2, rssi: -50, lastUs: s(190)), src(3, rssi: -30, lastUs: s(190))], s(200)), first)
    }

    func testRefreshResortsMostRecentAndStrongest() {
        let order = BtrxPanelOrder(), pin = BtrxPinnedRows()
        let rows: [UInt64] = [1, 2, 3]
        let l1 = [src(1, rssi: -60, lastUs: s(100)), src(2, rssi: -50, lastUs: s(100)), src(3, rssi: -70, lastUs: s(100))]
        XCTAssertEqual(order.arrange(pin.resolve(rows, live: live(l1)), nowUs: s(100), holding: false, showOlder: false).map(\.key), [2, 1, 3])
        let l2 = [src(1, rssi: -60, lastUs: s(100)), src(2, rssi: -50, lastUs: s(100)), src(3, rssi: -30, lastUs: s(110))]
        XCTAssertEqual(order.arrange(pin.resolve(rows, live: live(l2)), nowUs: s(110), holding: false, showOlder: false).map(\.key), [2, 1, 3])
        order.requestRefresh()
        XCTAssertEqual(order.arrange(pin.resolve(rows, live: live(l2)), nowUs: s(110), holding: true, showOlder: false).map(\.key), [3, 2, 1])
    }

    func testFootprintHeightHoldsThroughAStaleGapAndConverges() {
        let f = CameraFootprintHeightFilter()
        func height(_ c: CameraFootprintHeightChoice) -> Double? { if case let .ready(_, _, h, _) = c { return h }; return nil }
        func source(_ c: CameraFootprintHeightChoice) -> CameraFootprintHeightSource? { if case let .ready(_, _, _, s) = c { return s }; return nil }
        let dem = { (h: Double) in CameraFootprintHeightChoice.ready(latitude: 1, longitude: 2, heightMeters: h, source: .demAgl) }
        let ato = { (h: Double) in CameraFootprintHeightChoice.ready(latitude: 3, longitude: 4, heightMeters: h, source: .atoFallback) }
        XCTAssertEqual(height(f.apply(nowMs: 0, choice: dem(40), positionStale: false)), 40)
        let held = f.apply(nowMs: 2000, choice: ato(45), positionStale: false)
        XCTAssertEqual(source(held), .demAgl)
        XCTAssertEqual(height(held), 40)
        XCTAssertEqual(height(f.apply(nowMs: 3000, choice: ato(45), positionStale: false)), 40)
        XCTAssertEqual(source(f.apply(nowMs: 3001, choice: ato(45), positionStale: false)), .atoFallback)
        // Smoothing: a real 5 m change converges within a few seconds.
        let g = CameraFootprintHeightFilter()
        _ = g.apply(nowMs: 0, choice: dem(40), positionStale: false)
        let first = height(g.apply(nowMs: 100, choice: dem(45), positionStale: false))!
        XCTAssertTrue(first > 40 && first < 41)
        var last = first
        var t: Int64 = 100
        while t < 6000 { t += 100; let v = height(g.apply(nowMs: t, choice: dem(45), positionStale: false))!; XCTAssertGreaterThanOrEqual(v, last); last = v }
        XCTAssertEqual(last, 45, accuracy: 0.3)
        // Transition log: height changes alone do not log, a source change does.
        var lines: [String] = []
        let log = CameraFootprintTransitionLog { lines.append($0) }
        log.note(aircraft: "A5", shown: true, hideReason: nil, aglMeters: 25, source: "dem_agl", crosshairShown: nil)
        log.note(aircraft: "A5", shown: true, hideReason: nil, aglMeters: 25.4, source: "dem_agl", crosshairShown: nil)
        XCTAssertEqual(lines.count, 1)
        log.note(aircraft: "A5", shown: true, hideReason: nil, aglMeters: 30, source: "ato_fallback", crosshairShown: nil)
        XCTAssertEqual(lines.count, 2)
    }
}
