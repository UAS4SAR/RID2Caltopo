import XCTest
@testable import R2CCore

/// SPEC-465: heading-error floor and the BBELL center.
final class BtrxEllipseFloorTests: XCTestCase {
    func testFloorAt100mUnknownRangeAndMajorStaysAtLeastMinor() {
        XCTAssertEqual(BtrxEllipseFloor.HEADING_SIGMA_DEG, 8)
        let floor = BtrxEllipseFloor.floorM(100)
        XCTAssertEqual(floor, 100 * tan(8 * .pi / 180), accuracy: 1e-9)

        let raised = BtrxEllipseFloor.apply(majorM: 1, minorM: 1, rangeM: 100)
        XCTAssertEqual(raised.majorM, floor, accuracy: 1e-6)
        XCTAssertEqual(raised.minorM, floor, accuracy: 1e-6)
        XCTAssertGreaterThanOrEqual(raised.majorM, raised.minorM)

        let mixed = BtrxEllipseFloor.apply(majorM: floor + 10, minorM: 1, rangeM: 100)
        XCTAssertEqual(mixed.majorM, floor + 10, accuracy: 1e-6)
        XCTAssertEqual(mixed.minorM, floor, accuracy: 1e-6)
        XCTAssertGreaterThanOrEqual(mixed.majorM, mixed.minorM)

        let swapped = BtrxEllipseFloor.apply(majorM: 10, minorM: 80, rangeM: 100)
        XCTAssertGreaterThanOrEqual(swapped.majorM, swapped.minorM)
        XCTAssertGreaterThanOrEqual(swapped.minorM, floor - 1e-6)

        let one = BtrxEllipseFloor.apply1s(major1sM: 1, minor1sM: 0.5, rangeM: 100)
        XCTAssertEqual(one.major1sM, floor / 2, accuracy: 1e-6)
        XCTAssertEqual(one.minor1sM, floor / 2, accuracy: 1e-6)
        XCTAssertGreaterThanOrEqual(one.major1sM, one.minor1sM)

        let untouched = BtrxEllipseFloor.apply(majorM: 40, minorM: 30, rangeM: nil)
        XCTAssertEqual(untouched.majorM, 40)
        XCTAssertEqual(untouched.minorM, 30)
        let nan = BtrxEllipseFloor.apply(majorM: 40, minorM: 12, rangeM: .nan)
        XCTAssertEqual(nan.majorM, 40)
        XCTAssertEqual(nan.minorM, 12)
        let inf = BtrxEllipseFloor.apply(majorM: 12, minorM: 4, rangeM: .infinity)
        XCTAssertEqual(inf.majorM, 12)
        XCTAssertEqual(inf.minorM, 4)
        let below = BtrxEllipseFloor.apply(majorM: 9, minorM: 18, rangeM: nil)
        XCTAssertEqual(below.majorM, 9)
        XCTAssertEqual(below.minorM, 18)
    }

    func testProvisionalEllipseFloorsFromTheLastRayAndSkipsAnUnknownRange() throws {
        let apexLat = 37.0
        let apexLon = -122.0
        let fixLat = apexLat + (100.0 / 6_371_008.8) * (180 / .pi)
        let fit = BtrxRayFit.Ellipse(lat: fixLat, lon: apexLon, majorM: 10, minorM: 4, axisDeg: 15,
                                     spreadDeg: 40, rays: 4, d2: 1)
        let range = try! XCTUnwrap(BtrxEllipseFloor.rangeM(apexLat: apexLat, apexLon: apexLon, fixLat: fixLat, fixLon: apexLon))
        XCTAssertEqual(range, 100, accuracy: 0.05)
        let drawn = try XCTUnwrap(BtrxRayFit.provisionalEllipse(fit, apexLat: apexLat, apexLon: apexLon))
        let floor = BtrxEllipseFloor.floorM(range)
        XCTAssertEqual(drawn.majorM, floor, accuracy: 1e-3)
        XCTAssertEqual(drawn.minorM, floor, accuracy: 1e-3)
        XCTAssertGreaterThanOrEqual(drawn.majorM, drawn.minorM)
        XCTAssertEqual(drawn.lat, fit.lat)
        XCTAssertEqual(drawn.lon, fit.lon)
        XCTAssertEqual(drawn.rays, 4)
        XCTAssertEqual(drawn.d2, 1)

        let noRay = try XCTUnwrap(BtrxRayFit.provisionalEllipse(fit, apexLat: nil, apexLon: nil))
        XCTAssertEqual(noRay.majorM, 10)
        XCTAssertEqual(noRay.minorM, 4)
        let nonFinite = try XCTUnwrap(BtrxRayFit.provisionalEllipse(fit, apexLat: .nan, apexLon: apexLon))
        XCTAssertEqual(nonFinite.majorM, 10)
        XCTAssertEqual(nonFinite.minorM, 4)
        let wide = BtrxRayFit.Ellipse(lat: fixLat, lon: apexLon, majorM: 161, minorM: 40, axisDeg: 15,
                                      spreadDeg: 40, rays: 4, d2: 0)
        XCTAssertNil(BtrxRayFit.provisionalEllipse(wide, apexLat: nil, apexLon: nil))
        let tight = BtrxRayFit.Ellipse(lat: fixLat, lon: apexLon, majorM: 160, minorM: 40, axisDeg: 15,
                                       spreadDeg: 40, rays: 4, d2: 0)
        XCTAssertEqual(BtrxRayFit.provisionalEllipse(tight, apexLat: nil, apexLon: nil)?.majorM, 160)
    }

    func testBellCenterSitsAfterD2() {
        let line = BtrxRayFit.logLine(src: 4, rays: 3, spread: 22.4, major: 14.6, minor: 9.2, kind: "est", d2: 0,
                                      lat: 37.1234567, lon: -121.0000004)
        XCTAssertEqual(line, "BBELL src=4 rays=3 spread=22 maj2s=15 min2s=9 kind=est d2=0 ctr=<redacted>")
        XCTAssertFalse(line.contains("unc_ms"))
    }
}
