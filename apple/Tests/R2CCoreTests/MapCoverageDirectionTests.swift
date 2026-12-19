import XCTest
@testable import R2CCore

final class MapCoverageDirectionTests: XCTestCase {
    private func mask(_ headings: [Double]) -> UInt16 {
        headings.reduce(UInt16(0)) { $0 | (UInt16(1) << UInt16(MapCoverageCell.sector(forHeading: $1))) }
    }

    private func az(_ headings: Double...) -> Double? {
        MapCoverageDirection.singleDirectionAzimuthDeg(directionMask: mask(headings))
    }

    func testSingleSectorPointsToSectorMidpoint() {
        XCTAssertEqual(az(0)!, 11.25, accuracy: 1e-9)
        XCTAssertEqual(az(90)!, 101.25, accuracy: 1e-9)
        XCTAssertEqual(az(180)!, 191.25, accuracy: 1e-9)
        XCTAssertEqual(az(270)!, 281.25, accuracy: 1e-9)
        XCTAssertEqual(MapCoverageCell.sector(forHeading: 22.4), 0)
        XCTAssertEqual(MapCoverageCell.sector(forHeading: 22.5), 1)
        XCTAssertEqual(MapCoverageCell.sector(forHeading: -1), 15)
    }

    func testWraparoundAcrossNorthAveragesNearNorth() {
        let a = az(350, 10)!
        XCTAssertTrue(a < 1e-6 || a > 360 - 1e-6, "azimuth \(a)")
        let b = az(340, 5, 20)!
        XCTAssertTrue(b < 15 || b > 345, "azimuth \(b)")
    }

    func testEmptyMaskIsNil() {
        XCTAssertNil(MapCoverageDirection.singleDirectionAzimuthDeg(directionMask: 0))
    }

    func testBidirectionalMaskIsNil() {
        XCTAssertNil(az(0, 180))
        XCTAssertNil(az(10, 150))
        XCTAssertNotNil(az(0, 90))
        XCTAssertNotNil(az(0, 120))
    }
}
