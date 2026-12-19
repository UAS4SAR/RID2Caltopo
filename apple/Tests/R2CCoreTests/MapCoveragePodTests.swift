import XCTest
@testable import R2CCore

final class MapCoveragePodTests: XCTestCase {
    private final class MemStore: MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled: true)
        func load() -> MapCoverageSettings { s }
        func save(_ settings: MapCoverageSettings) { s = settings }
    }

    private let t0: Int64 = 1_000_000

    private func obs(_ g: MapCoverageGrid, _ ppf: Double, _ heading: Double, _ t: Int64) {
        g.observe(ix: 0, iy: 0, sensor: .wide, pixelsPerFoot: ppf, headingDegrees: heading,
                  sensorPackage: "DJI-SEI", pilot: "KJT", drone: "M4TD", timeMs: t)
    }

    private func cell(_ g: MapCoverageGrid) -> MapCoverageCell { g.cell(ix: 0, iy: 0)! }

    private func isGreen(_ c: (r: Double, g: Double, b: Double, a: Double)) -> Bool { c.r <= 0.2 + 1.0 / 255 && c.r < c.g }

    func testSinglePassBandsMatchPreviousBehavior() {
        let c = MapCoverageController(prefs: MemStore())
        for (r, green) in [(0.3, false), (0.6, false), (0.8, false), (0.99, true), (1.2, true)] {
            let g = MapCoverageGrid()
            obs(g, r * 10, 0, t0)
            XCTAssertEqual(isGreen(c.shading(cell(g))), green, "r=\(r)")
        }
        XCTAssertEqual(MapCoveragePod.cumulative([5], target: 10), 0.45, accuracy: 1e-9)
        XCTAssertEqual(MapCoveragePod.cumulative([7.5], target: 10), 0.675, accuracy: 1e-9)
        XCTAssertGreaterThanOrEqual(MapCoveragePod.cumulative([9.8], target: 10), 0.88)
        XCTAssertEqual(MapCoveragePod.colorRatio(0.45), 0.5, accuracy: 1e-9)
        XCTAssertEqual(MapCoveragePod.colorRatio(0.675), 0.75, accuracy: 1e-9)
    }

    func testHoveringOnTheSamePassDoesNotInflateScore() {
        let g = MapCoverageGrid()
        var t = t0
        for _ in 0..<200 { obs(g, 8, 10, t); t += 100 }
        for _ in 0..<50 { obs(g, 8, 40, t); t += 100 }
        XCTAssertEqual(cell(g).scoringPasses().count, 1)
        let pod = MapCoveragePod.cumulative(cell(g).scoringPasses(), target: 10)
        XCTAssertEqual(pod, 0.72, accuracy: 1e-9)
        XCTAssertLessThan(pod, MapCoveragePod.greenFrom)
    }

    func testLeavingForTwoSecondsAndReenteringAtEightyPercentTurnsYellowGreen() {
        let c = MapCoverageController(prefs: MemStore())
        let g = MapCoverageGrid()
        obs(g, 8, 0, t0)
        obs(g, 8, 0, t0 + 500)
        XCTAssertFalse(isGreen(c.shading(cell(g))))
        obs(g, 8, 0, t0 + 500 + 1_900)
        XCTAssertEqual(cell(g).scoringPasses().count, 1)
        obs(g, 8, 0, t0 + 2_400 + 2_000)
        XCTAssertEqual(cell(g).scoringPasses().count, 2)
        XCTAssertTrue(isGreen(c.shading(cell(g))))
    }

    func testTurningFortyFiveDegreesAtEightyPercentTurnsYellowGreen() {
        let c = MapCoverageController(prefs: MemStore())
        let g = MapCoverageGrid()
        obs(g, 8, 350, t0)
        obs(g, 8, 30, t0 + 200)
        XCTAssertEqual(cell(g).scoringPasses().count, 1)
        XCTAssertFalse(isGreen(c.shading(cell(g))))
        obs(g, 8, 35, t0 + 400)
        XCTAssertEqual(cell(g).scoringPasses().count, 2)
        XCTAssertTrue(isGreen(c.shading(cell(g))))
    }

    func testDistantPassesNeverAddUpToGreen() {
        let c = MapCoverageController(prefs: MemStore())
        let g = MapCoverageGrid()
        var t = t0
        for _ in 0..<12 { obs(g, 2.4, 0, t); t += 3_000 }
        XCTAssertEqual(cell(g).scoringPasses().count, MapCoverageCell.maxPasses)
        XCTAssertEqual(MapCoveragePod.cumulative(cell(g).scoringPasses(), target: 10), 0)
        let s = c.shading(cell(g))
        XCTAssertGreaterThan(s.a, 0)
        XCTAssertFalse(isGreen(s))
    }

    func testChangingTargetSizeRecomputesCumulativePod() {
        let c = MapCoverageController(prefs: MemStore())
        let g = MapCoverageGrid()
        obs(g, 8, 0, t0)
        obs(g, 8, 0, t0 + 5_000)
        XCTAssertTrue(isGreen(c.shading(cell(g))))
        c.setTargetPreset(.cellphone)
        XCTAssertFalse(isGreen(c.shading(cell(g))))
        c.setTargetPreset(.person)
        c.setCustomTarget(mode: .visual, pxPerFoot: 9)
        XCTAssertTrue(isGreen(c.shading(cell(g))))
        c.setCustomTarget(mode: .visual, pxPerFoot: 12)
        let pod = MapCoveragePod.cumulative(cell(g).scoringPasses(), target: 12)
        XCTAssertEqual(pod, 1 - (1 - 0.9 * 8 / 12) * (1 - 0.9 * 8 / 12), accuracy: 1e-9)
    }

    func testPersistenceRoundTripAndLegacyLoad() throws {
        let g = MapCoverageGrid()
        g.setOriginIfNeeded(latitude: 10, longitude: 20)
        obs(g, 8, 0, t0)
        obs(g, 7, 0, t0 + 3_000)
        obs(g, 9, 90, t0 + 3_200)
        let json = try g.encoded()
        XCTAssertTrue(String(decoding: json, as: UTF8.self).contains("passPeaks"))
        let back = MapCoverageGrid()
        try back.load(json)
        XCTAssertEqual(cell(g).scoringPasses(), cell(back).scoringPasses())
        XCTAssertEqual(cell(back).scoringPasses().count, 3)
        XCTAssertEqual(cell(back).bestPixelsPerFoot[0], 9)

        let legacy = """
        {"version":1,"cellSizeMeters":5.0,"originLatitude":10.0,"originLongitude":20.0,"hasOrigin":true,
         "cells":[{"x":0,"y":0,"c":{"bestPixelsPerFoot":[8.0,0.0,0.0],"sensorPackage":"M4T","sectorMask":1,"pilots":[],"drones":[]}}]}
        """
        let lg = MapCoverageGrid()
        try lg.load(Data(legacy.utf8))
        XCTAssertEqual(cell(lg).scoringPasses(), [8])
        let c = MapCoverageController(prefs: MemStore())
        XCTAssertFalse(isGreen(c.shading(cell(lg))))
        obs(lg, 8, 0, t0 + 60_000)
        XCTAssertEqual(cell(lg).scoringPasses().count, 2)
        XCTAssertTrue(isGreen(c.shading(cell(lg))))
    }

    func testLiveOverlayOpacityRespectsBidirectional() {
        let c = MapCoverageController(prefs: MemStore())
        let one = MapCoverageGrid()
        obs(one, 12, 0, t0)
        let two = MapCoverageGrid()
        obs(two, 12, 0, t0)
        obs(two, 12, 180, t0 + 100)
        c.setBidirectional(false)
        let fullOne = c.shading(cell(one)).a
        XCTAssertEqual(fullOne, c.shading(cell(two)).a, accuracy: 1e-9)
        c.setBidirectional(true)
        let dimOne = c.shading(cell(one)).a
        let fullTwo = c.shading(cell(two)).a
        XCTAssertLessThan(dimOne, fullOne)
        XCTAssertEqual(fullOne, fullTwo, accuracy: 1e-9)
        XCTAssertEqual(dimOne, MapCoverageGeoTiff.singleDirectionAlpha, accuracy: 1e-9)
    }
}
