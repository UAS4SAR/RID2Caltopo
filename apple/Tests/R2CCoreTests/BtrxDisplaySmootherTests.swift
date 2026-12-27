import XCTest
@testable import R2CCore

final class BtrxDisplaySmootherTests: XCTestCase {
    private let lat0 = 39.0
    private let lon0 = -121.0
    private func north(_ m: Double) -> Double { lat0 + m / 111_320.0 }
    private func dist(_ p: BtrxDisplaySmoother.Point, _ lat: Double) -> Double {
        BtrxDisplaySmoother.distanceM(p.lat, p.lon, lat, lon0)
    }

    func testFirstFixSnapsAndDeadbandHoldsStill() {
        let s = BtrxDisplaySmoother()
        XCTAssertEqual(s.position(key: 1, lat: lat0, lon: lon0, stamp: 1).lat, lat0)
        XCTAssertEqual(s.position(key: 1, lat: north(2.0), lon: lon0, stamp: 2).lat, lat0, accuracy: 1e-12)
        XCTAssertEqual(s.position(key: 1, lat: north(2.5), lon: lon0, stamp: 3).lat, lat0, accuracy: 1e-12)
    }

    func testBeyondDeadbandEasesAndGlidesTowardTarget() {
        let s = BtrxDisplaySmoother()
        _ = s.position(key: 1, lat: lat0, lon: lon0, stamp: 1)
        let target = north(10)
        let a = s.position(key: 1, lat: target, lon: lon0, stamp: 2)
        XCTAssertEqual(dist(a, lat0), 3.5, accuracy: 0.05)
        let b = s.position(key: 1, lat: target, lon: lon0, stamp: 3)
        XCTAssertTrue(b.lat > a.lat && b.lat < target)
        var last = b
        for i in 4...40 { last = s.position(key: 1, lat: target, lon: lon0, stamp: Int64(i)) }
        XCTAssertLessThanOrEqual(dist(last, target), BtrxDisplaySmoother.deadbandM)
    }

    func testStepIsCappedAndLargeJumpSnaps() {
        let s = BtrxDisplaySmoother()
        _ = s.position(key: 1, lat: lat0, lon: lon0, stamp: 1)
        let capped = s.position(key: 1, lat: north(200), lon: lon0, stamp: 2)
        XCTAssertEqual(dist(capped, lat0), BtrxDisplaySmoother.maxStepM, accuracy: 0.05)
        let snapped = s.position(key: 1, lat: north(900), lon: lon0, stamp: 3)
        XCTAssertEqual(snapped.lat, north(900), accuracy: 1e-12)
    }

    func testRedrawOfSameSnapshotDoesNotAdvance() {
        let s = BtrxDisplaySmoother()
        _ = s.position(key: 1, lat: lat0, lon: lon0, stamp: 10)
        let a = s.position(key: 1, lat: north(10), lon: lon0, stamp: 11)
        let again = s.position(key: 1, lat: north(10), lon: lon0, stamp: 11)
        XCTAssertEqual(a, again)
    }

    func testRetainDropsGoneSources() {
        let s = BtrxDisplaySmoother()
        for k: UInt64 in 1...3 { _ = s.position(key: k, lat: lat0, lon: lon0, stamp: 1) }
        s.retain([2])
        XCTAssertEqual(s.size, 1)
        let back = s.position(key: 1, lat: north(10), lon: lon0, stamp: 2)
        XCTAssertEqual(back.lat, north(10), accuracy: 1e-12)
    }
}
