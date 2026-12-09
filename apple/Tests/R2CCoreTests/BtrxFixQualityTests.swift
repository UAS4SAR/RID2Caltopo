import XCTest
@testable import R2CCore

/// SPEC-465 focused-row fix quality. Unknown inputs print an em dash, never a default.
final class BtrxFixQualityTests: XCTestCase {
    func testThresholdsAtEachBoundary() {
        XCTAssertEqual(
            "Good",
            BtrxFixQuality.grade(
                effectiveReports: BtrxFixQuality.EFF_GOOD,
                bearingSpreadDeg: BtrxFixQuality.SPREAD_GOOD_DEG,
                gatedFraction: BtrxFixQuality.GATED_GOOD,
                headingAgeS: BtrxFixQuality.HEADING_GOOD_S))
        XCTAssertEqual(
            "Fair",
            BtrxFixQuality.grade(
                effectiveReports: BtrxFixQuality.EFF_FAIR,
                bearingSpreadDeg: BtrxFixQuality.SPREAD_FAIR_DEG,
                gatedFraction: BtrxFixQuality.GATED_FAIR,
                headingAgeS: BtrxFixQuality.HEADING_FAIR_S))
        XCTAssertEqual("Poor", BtrxFixQuality.grade(effectiveReports: BtrxFixQuality.EFF_FAIR - 0.1, bearingSpreadDeg: 60, gatedFraction: 0, headingAgeS: 0))
        XCTAssertEqual("Fair", BtrxFixQuality.grade(effectiveReports: BtrxFixQuality.EFF_GOOD - 0.1, bearingSpreadDeg: 60, gatedFraction: 0, headingAgeS: 0))
        XCTAssertEqual("Poor", BtrxFixQuality.grade(effectiveReports: 30, bearingSpreadDeg: BtrxFixQuality.SPREAD_FAIR_DEG - 0.1, gatedFraction: 0, headingAgeS: 0))
        XCTAssertEqual("Fair", BtrxFixQuality.grade(effectiveReports: 30, bearingSpreadDeg: BtrxFixQuality.SPREAD_GOOD_DEG - 0.1, gatedFraction: 0, headingAgeS: 0))
        XCTAssertEqual("Poor", BtrxFixQuality.grade(effectiveReports: 30, bearingSpreadDeg: 60, gatedFraction: BtrxFixQuality.GATED_FAIR + 0.01, headingAgeS: 0))
        XCTAssertEqual("Fair", BtrxFixQuality.grade(effectiveReports: 30, bearingSpreadDeg: 60, gatedFraction: BtrxFixQuality.GATED_GOOD + 0.01, headingAgeS: 0))
        XCTAssertEqual("Poor", BtrxFixQuality.grade(effectiveReports: 30, bearingSpreadDeg: 60, gatedFraction: 0, headingAgeS: BtrxFixQuality.HEADING_FAIR_S + 0.1))
        XCTAssertEqual("Fair", BtrxFixQuality.grade(effectiveReports: 30, bearingSpreadDeg: 60, gatedFraction: 0, headingAgeS: BtrxFixQuality.HEADING_GOOD_S + 0.1))
    }

    func testOverallIsWorstOfKnownGradesAndNeedsThree() {
        XCTAssertEqual("Poor", BtrxFixQuality.grade(effectiveReports: 40, bearingSpreadDeg: 70, gatedFraction: 0.6, headingAgeS: 0.2))
        XCTAssertEqual("Fair", BtrxFixQuality.grade(effectiveReports: 12, bearingSpreadDeg: 70, gatedFraction: 0.1, headingAgeS: nil))
        XCTAssertEqual("—", BtrxFixQuality.grade(effectiveReports: 40, bearingSpreadDeg: 70, gatedFraction: nil, headingAgeS: nil))
        XCTAssertEqual("—", BtrxFixQuality.grade(effectiveReports: nil, bearingSpreadDeg: nil, gatedFraction: nil, headingAgeS: nil))
        XCTAssertEqual("—", BtrxFixQuality.grade(effectiveReports: .nan, bearingSpreadDeg: .infinity, gatedFraction: 0, headingAgeS: nil))
        XCTAssertEqual("Good", BtrxFixQuality.grade(effectiveReports: 30, bearingSpreadDeg: 60, gatedFraction: 0, headingAgeS: .nan))
    }

    func testTextPrintsDashForUnknownAndStaleForOldVideoHeading() {
        XCTAssertEqual(
            "— · — rays, —° spread, ±— m, —",
            BtrxFixQuality.line(effectiveReports: nil, bearingSpreadDeg: nil, gatedFraction: nil, headingAgeS: nil, rays: nil, pm2sM: nil, headingSource: nil))
        XCTAssertEqual(
            "Good · 12 rays, 70° spread, ±40 m, video heading",
            BtrxFixQuality.line(effectiveReports: 32, bearingSpreadDeg: 70, gatedFraction: 0.1, headingAgeS: 0.4, rays: 12, pm2sM: 40.2, headingSource: BtrxFixQuality.HEADING_VIDEO))
        XCTAssertEqual(
            "Good · 12 rays, 70° spread, ±40 m, video heading",
            BtrxFixQuality.line(effectiveReports: 32, bearingSpreadDeg: 70, gatedFraction: 0.1, headingAgeS: 0.4, rays: 12, pm2sM: 40.2, headingSource: BtrxRc35.headingDji))
        XCTAssertEqual(
            "Poor · 12 rays, 70° spread, ±40 m, video heading (stale)",
            BtrxFixQuality.line(effectiveReports: 32, bearingSpreadDeg: 70, gatedFraction: 0, headingAgeS: BtrxFixQuality.HEADING_FAIR_S + 0.1, rays: 12, pm2sM: 40, headingSource: "video"))
        XCTAssertEqual(
            "Fair · 12 rays, 70° spread, ±40 m, video heading",
            BtrxFixQuality.line(effectiveReports: 32, bearingSpreadDeg: 70, gatedFraction: 0, headingAgeS: BtrxFixQuality.HEADING_FAIR_S, rays: 12, pm2sM: 40, headingSource: "video"))
        XCTAssertEqual(
            "Fair · 4 rays, 60° spread, ±— m, —",
            BtrxFixQuality.line(effectiveReports: 30, bearingSpreadDeg: 59.6, gatedFraction: 0, headingAgeS: 0.2, rays: 4, pm2sM: nil, headingSource: BtrxRc35.headingPod))
        XCTAssertEqual(
            "Good · 0 rays, 60° spread, ±10 m, —",
            BtrxFixQuality.line(effectiveReports: 30, bearingSpreadDeg: 60, gatedFraction: 0, headingAgeS: nil, rays: 0, pm2sM: 10.4, headingSource: "video"))
    }

    func testGatedFractionSpreadAndFlooredSemiMajor() {
        XCTAssertNil(BtrxFixQuality.gatedFraction(reportsUsed: 3, reportsIn: 0))
        XCTAssertEqual(0.25, BtrxFixQuality.gatedFraction(reportsUsed: 75, reportsIn: 100)!, accuracy: 0)
        XCTAssertEqual(0, BtrxFixQuality.gatedFraction(reportsUsed: 10, reportsIn: 10)!, accuracy: 0)
        XCTAssertEqual(1, BtrxFixQuality.gatedFraction(reportsUsed: 0, reportsIn: 4)!, accuracy: 0)
        XCTAssertNil(BtrxFixQuality.spreadDeg([]))
        let rays = [
            BtrxRayFit.Obs(lat: 0, lon: 0, bearingDeg: 10),
            BtrxRayFit.Obs(lat: 0, lon: 0, bearingDeg: 80),
        ]
        XCTAssertEqual(70, BtrxFixQuality.spreadDeg(rays)!, accuracy: 0)
        XCTAssertNil(BtrxFixQuality.pm2sM(nil))
        let estimate = BtrxBearingEstimate(lat: 1, lon: 2, axisMajor1sM: 15, axisMinor1sM: 4, axisMajorDeg: 0,
                                           ambiguous: false, secondLat: 0, secondLon: 0, secondMass: 0)
        XCTAssertEqual(Double(estimate.plusMinus2sM), BtrxFixQuality.pm2sM(estimate)!, accuracy: 0)
    }
}
