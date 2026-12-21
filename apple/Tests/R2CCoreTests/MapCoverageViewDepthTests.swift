import XCTest
@testable import R2CCore

final class MapCoverageViewDepthTests: XCTestCase {
    private func sample(pitch: Double = -45, t: Int64 = 0) -> MapCoverageSample {
        MapCoverageSample(latitude: 39, longitude: -121, aglMeters: 60, headingDegrees: 0, pitchDegrees: pitch,
                          horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: .wide,
                          sensorPackage: "M4T", hasSEI: true, pilot: "P1", drone: "D1", timeMs: t)
    }

    private func cell(_ grid: MapCoverageGrid, east: Double, north: Double) -> MapCoverageCell? {
        let (ix, iy) = grid.cellIndex(latitude: 39 + north / 111195, longitude: -121 + east / (111195 * cos(39 * .pi / 180)))
        return grid.cell(ix: ix, iy: iy)
    }

    private func painted(_ depth: Double, _ s: MapCoverageSample? = nil) -> MapCoverageGrid {
        let grid = MapCoverageGrid()
        XCTAssertEqual(MapCoverageBrush().process(s ?? sample(), grid: grid, settings: MapCoverageSettings(enabled: true, viewDepth: depth)), .paint)
        return grid
    }

    private func defaults() -> UserDefaults {
        let name = "covdepth-" + UUID().uuidString
        let d = UserDefaults(suiteName: name)!
        d.removePersistentDomain(forName: name)
        return d
    }

    func testDefaultViewDepthIs75Percent() {
        XCTAssertEqual(MapCoverageSettings().viewDepth, 0.75)
        XCTAssertEqual(MapCoverageSettings.defaultViewDepth, 0.75)
        XCTAssertEqual(UserDefaultsCoverageSettingsStore(defaults: defaults()).load().viewDepth, 0.75)
        XCTAssertEqual(MapCoverageSettings.viewDepthImageY(0.5), 0, accuracy: 1e-12)
        XCTAssertEqual(MapCoverageSettings.viewDepthImageY(0.75), 0.5, accuracy: 1e-12)
        XCTAssertEqual(MapCoverageSettings.viewDepthImageY(1.0), 1, accuracy: 1e-12)
        // Older saved settings without the key decode to the 75% default.
        let old = try! JSONDecoder().decode(MapCoverageSettings.self, from: Data(#"{"enabled":true}"#.utf8))
        XCTAssertEqual(old.viewDepth, 0.75)
    }

    func testViewDepthPersistsAndIsClamped() {
        let d = defaults()
        let c = MapCoverageController(prefs: UserDefaultsCoverageSettingsStore(defaults: d))
        c.setViewDepth(0.6)
        XCTAssertEqual(UserDefaultsCoverageSettingsStore(defaults: d).load().viewDepth, 0.6, accuracy: 1e-9)
        c.setViewDepth(0.05)
        XCTAssertEqual(c.settings.viewDepth, 0.25)
        XCTAssertEqual(UserDefaultsCoverageSettingsStore(defaults: d).load().viewDepth, 0.25, accuracy: 1e-9)
        c.setViewDepth(1.5)
        XCTAssertEqual(c.settings.viewDepth, 1.0)
        c.setViewDepth(.nan)
        XCTAssertEqual(c.settings.viewDepth, 1.0)
        d.set(0.0, forKey: "coverage_view_depth")
        XCTAssertEqual(UserDefaultsCoverageSettingsStore(defaults: d).load().viewDepth, 0.25)
        XCTAssertEqual(MapCoverageSettings.clampViewDepth(.infinity), 0.75)
    }

    func testFiftyPercentMatchesFormerCentrelineAndDeeperSettingsPaintMore() {
        let s = sample()
        let centre = MapCoverageBrush.groundHit(s, sx: 0, sy: 0)!
        let half75 = MapCoverageBrush.groundHit(s, sx: 0, sy: 0.5)!
        let top = MapCoverageBrush.groundHit(s, sx: 0, sy: 1)!
        let bottom = MapCoverageBrush.groundHit(s, sx: 0, sy: -1)!
        XCTAssertTrue(bottom.north < centre.north && centre.north < half75.north && half75.north < top.north)

        let g50 = painted(0.5), g75 = painted(0.75), g100 = painted(1.0)
        XCTAssertNotNil(cell(g50, east: 0, north: centre.north))
        XCTAssertNil(cell(g50, east: 0, north: centre.north + 15))
        XCTAssertNotNil(cell(g75, east: 0, north: centre.north))
        XCTAssertNotNil(cell(g75, east: 0, north: (centre.north + half75.north) / 2))
        XCTAssertNotNil(cell(g75, east: 0, north: half75.north))
        XCTAssertNil(cell(g75, east: 0, north: half75.north + 15))
        XCTAssertNotNil(cell(g100, east: 0, north: (half75.north + top.north) / 2))
        XCTAssertNotNil(cell(g100, east: 0, north: top.north))
        XCTAssertTrue(g50.count < g75.count && g75.count < g100.count)
        let gd = MapCoverageGrid()
        _ = MapCoverageBrush().process(s, grid: gd, settings: MapCoverageSettings(enabled: true))
        XCTAssertEqual(gd.count, g75.count)
    }

    func testChangedViewDepthAppliesToTheNextSample() {
        let s = sample()
        let brush = MapCoverageBrush()
        let half75 = MapCoverageBrush.groundHit(s, sx: 0, sy: 0.5)!
        let grid = MapCoverageGrid()
        _ = brush.process(s, grid: grid, settings: MapCoverageSettings(enabled: true, viewDepth: 0.5))
        XCTAssertNil(cell(grid, east: 0, north: half75.north))
        _ = brush.process(sample(t: 1000), grid: grid, settings: MapCoverageSettings(enabled: true, viewDepth: 0.75))
        XCTAssertNotNil(cell(grid, east: 0, north: half75.north))
    }

    func testShallowViewWithDepthLineAboveHorizonStillPaints() {
        let grid = painted(1.0, sample(pitch: -20))
        XCTAssertGreaterThan(grid.count, 0)
        XCTAssertLessThan(grid.count, 2_000_000)
    }
}
