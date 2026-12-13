import XCTest
@testable import R2CCore

final class BtrxAccuracyRingTests: XCTestCase {
    func testCircleIsClosedAndAboutFiveDegrees() {
        for radius in [15.24, 50.0, 500.0] {
            checkCircle(lat: 40, lon: -105, radiusM: radius)
            checkCircle(lat: 80, lon: 10, radiusM: radius)
        }
    }

    func testTitleFollowsUnits() {
        XCTAssertEqual(
            BtrxAccuracyRing.title("Garmin/0x11-1", radiusM: 22.86, units: .imperial),
            "BTRX range: Garmin/0x11-1 75'"
        )
        XCTAssertEqual(
            BtrxAccuracyRing.title("Garmin/0x11-1", radiusM: 22.86, units: .metric),
            "BTRX range: Garmin/0x11-1 23 m"
        )
        XCTAssertNil(BtrxAccuracyRing.titleIfKnown("Garmin/0x11-1", plusMinus2sM: .nan, units: .imperial))
    }

    func testDescriptionUsesClueTitleAndShortId() {
        let marker = "AbCdEf12-1111-1111-1111-111111111111"
        XCTAssertEqual(BtrxAccuracyRing.shortClueID(marker), "abcdef12")
        XCTAssertEqual(
            BtrxAccuracyRing.description("BTRX: Ada", markerID: marker),
            "Accuracy ring for clue BTRX: Ada (abcdef12)"
        )
    }

    func testUnknownSigmaSkipsAndHasNoTitle() {
        for value in [Double.nan, Double.infinity, -Double.infinity, -1.0, -0.01] {
            XCTAssertFalse(BtrxAccuracyRing.known(value))
            XCTAssertNil(BtrxAccuracyRing.titleIfKnown("Garmin/0x11-1", plusMinus2sM: value))
            XCTAssertFalse(BtrxAccuracyRing.shouldQueue(plusMinus2sM: value, publish: true))
        }
        XCTAssertFalse(BtrxAccuracyRing.known(Float.nan))
        XCTAssertFalse(BtrxAccuracyRing.known(Float.infinity))
        XCTAssertFalse(BtrxAccuracyRing.known(Float(-1)))
        XCTAssertFalse(BtrxAccuracyRing.shouldQueue(plusMinus2sM: 15.24, publish: false))
        XCTAssertTrue(BtrxAccuracyRing.shouldQueue(plusMinus2sM: 15.24, publish: true))
        XCTAssertEqual(BtrxAccuracyRing.skipReason(publish: false, plusMinus2sM: 15.24, btrxClue: true), BtrxAccuracyRing.skipLocalOnly)
        XCTAssertEqual(BtrxAccuracyRing.skipReason(publish: true, plusMinus2sM: .nan, btrxClue: true), BtrxAccuracyRing.skipNo2Sigma)
        XCTAssertNil(BtrxAccuracyRing.skipReason(publish: true, plusMinus2sM: 15.24, btrxClue: true))
        XCTAssertEqual(BtrxAccuracyRing.skipReason(publish: true, plusMinus2sM: 15.24, btrxClue: false), BtrxAccuracyRing.skipNotBtrx)
        XCTAssertEqual(BtrxAccuracyRing.ringLine(clueID: "AbCdEf12-rest", publish: true, plusMinus2sM: 15.24, btrxClue: true),
                       "BTRX ring queued clue=abcdef12")
        XCTAssertEqual(BtrxAccuracyRing.ringLine(clueID: "AbCdEf12-rest", publish: true, plusMinus2sM: 15.24, btrxClue: false),
                       "BTRX ring skipped clue=abcdef12 reason=not_btrx_clue")
    }

    func testRingIdIsDeterministicAndNotTheClueId() {
        let clueID = "11111111-1111-1111-1111-111111111111"
        let ring = BtrxAccuracyRing.ringID(clueID)
        XCTAssertEqual(ring, BtrxAccuracyRing.ringID(clueID))
        XCTAssertNotEqual(clueID, ring)
        XCTAssertNotEqual(ring, BtrxAccuracyRing.ringID("22222222-2222-2222-2222-222222222222"))
    }

    func testFeatureIsASeparateClosedShape() {
        let feature = BtrxAccuracyRing.feature(
            ringID: "ring-1", lat: 40, lon: -105, radiusM: 22.86,
            labelName: "Garmin/0x11-1", clueTitle: "BTRX: Ada",
            markerID: "ABCDEF12-1111-1111-1111-111111111111",
            folderID: "folder-1", units: .imperial
        )
        XCTAssertEqual(feature["type"] as? String, "Feature")
        XCTAssertNil(feature["folderId"])
        let properties = feature["properties"] as? [String: Any]
        XCTAssertEqual(properties?["class"] as? String, "Shape")
        XCTAssertEqual(properties?["title"] as? String, "BTRX range: Garmin/0x11-1 75'")
        XCTAssertEqual(properties?["description"] as? String, "Accuracy ring for clue BTRX: Ada (abcdef12)")
        XCTAssertEqual(properties?["folderId"] as? String, "folder-1")
        XCTAssertEqual(properties?["stroke"] as? String, "#000000")
        XCTAssertEqual(properties?["stroke-width"] as? Int, 2)
        XCTAssertEqual(properties?["stroke-opacity"] as? Int, 1)
        let bare = BtrxAccuracyRing.feature(
            ringID: "ring-1", lat: 40, lon: -105, radiusM: 22.86,
            labelName: "Garmin/0x11-1", clueTitle: "BTRX: Ada", markerID: "ABCDEF12-rest",
            folderID: "  ", units: .metric
        )
        let bareProperties = bare["properties"] as? [String: Any]
        XCTAssertNil(bareProperties?["folderId"])
        XCTAssertEqual(bareProperties?["title"] as? String, "BTRX range: Garmin/0x11-1 23 m")
        let geometry = feature["geometry"] as? [String: Any]
        let coordinates = geometry?["coordinates"] as? [[Double]]
        XCTAssertEqual(coordinates?.count, 73)
        XCTAssertEqual(coordinates?.first, coordinates?.last)
        XCTAssertEqual(coordinates?.first?.count, 2)
        let pending = BtrxAccuracyRingRequest.pending(
            clueId: "c", lat: 1, lon: 2, radiusM: 15.24, clueTitle: "BTRX: Ada", labelName: "Ada #2")
        let encoded = try! JSONEncoder().encode(pending)
        let roundTrip = try! JSONDecoder().decode(BtrxAccuracyRingRequest.self, from: encoded)
        XCTAssertEqual(roundTrip.clueTitle, "BTRX: Ada")
        XCTAssertEqual(roundTrip.labelName, "Ada #2")
        XCTAssertEqual(roundTrip.ringId, BtrxAccuracyRing.ringID("c"))
        XCTAssertEqual(roundTrip.state, BtrxAccuracyRing.pending)
    }

    func testOldSidecarLoadsWithoutNewFields() throws {
        let json = """
        {"clueId":"c","ringId":"r","lat":1,"lon":2,"radiusM":22.86,"title":"75ft","state":"pending","lastError":"","attempts":1}
        """.data(using: .utf8)!
        let loaded = try JSONDecoder().decode(BtrxAccuracyRingRequest.self, from: json)
        XCTAssertNil(loaded.clueTitle)
        XCTAssertNil(loaded.labelName)
        XCTAssertEqual(loaded.title, "75ft")
        XCTAssertEqual(BtrxAccuracyRing.mapLabel(nil, clueTitle: "BTRX: Garmin/0x11-1", recordTitle: "BTRX: other"), "Garmin/0x11-1")
        XCTAssertEqual(BtrxAccuracyRing.clueTitleForRing(nil, "BTRX: Ada"), "BTRX: Ada")
        XCTAssertEqual(loaded.ringId, "r")
    }

    private func checkCircle(lat: Double, lon: Double, radiusM: Double) {
        let points = BtrxAccuracyRing.circle(lat: lat, lon: lon, radiusM: radiusM)
        XCTAssertEqual(points.count, 73)
        XCTAssertEqual(points[0], points[72])
        let bearings = (0..<72).map { bearing(lat, lon, points[$0][1], points[$0][0]) }
        XCTAssertLessThan(angularDifference(bearings[0], 0), 0.25)
        for k in 0..<71 {
            let step = (bearings[k + 1] - bearings[k] + 360).truncatingRemainder(dividingBy: 360)
            XCTAssertLessThan(abs(step - 5), 0.25, "bearing step \(step) at k=\(k)")
        }
        for k in 0..<72 {
            let distance = haversine(lat, lon, points[k][1], points[k][0])
            XCTAssertLessThanOrEqual(abs(distance - radiusM), radiusM * 0.01)
        }
    }

    private func haversine(_ lat1: Double, _ lon1: Double, _ lat2: Double, _ lon2: Double) -> Double {
        let phi1 = lat1 * .pi / 180
        let phi2 = lat2 * .pi / 180
        let dPhi = phi2 - phi1
        let dLambda = (lon2 - lon1) * .pi / 180
        let a = sin(dPhi / 2) * sin(dPhi / 2) + cos(phi1) * cos(phi2) * sin(dLambda / 2) * sin(dLambda / 2)
        return 2 * BtrxAccuracyRing.earthRadiusM * asin(sqrt(a))
    }

    private func bearing(_ lat1: Double, _ lon1: Double, _ lat2: Double, _ lon2: Double) -> Double {
        let phi1 = lat1 * .pi / 180
        let phi2 = lat2 * .pi / 180
        let dLambda = (lon2 - lon1) * .pi / 180
        let y = sin(dLambda) * cos(phi2)
        let x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
        return (atan2(y, x) * 180 / .pi + 360).truncatingRemainder(dividingBy: 360)
    }

    private func angularDifference(_ a: Double, _ b: Double) -> Double {
        let d = abs(a - b).truncatingRemainder(dividingBy: 360)
        return min(d, 360 - d)
    }
}
