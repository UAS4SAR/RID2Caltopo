import XCTest
@testable import R2CCore

final class MapCoverageDwellTests: XCTestCase {
    private final class MemStore: MapCoverageSettingsStore {
        var s: MapCoverageSettings
        init(_ s: MapCoverageSettings = MapCoverageSettings(enabled: true)) { self.s = s }
        func load() -> MapCoverageSettings { s }
        func save(_ settings: MapCoverageSettings) { s = settings }
        func hasExplicitEnabled() -> Bool { true }
    }

    private func sample(lat: Double = 39, t: Int64 = 0) -> MapCoverageSample {
        MapCoverageSample(latitude: lat, longitude: -121, aglMeters: 60, headingDegrees: 0, pitchDegrees: -45,
                          horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: .wide,
                          sensorPackage: "M4T", hasSEI: true, pilot: "P1", drone: "D1", timeMs: t)
    }

    private func controller(_ s: MapCoverageSettings = MapCoverageSettings(enabled: true)) -> MapCoverageController {
        let c = MapCoverageController(prefs: MemStore(s))
        c.setSEIAvailable(true)
        return c
    }

    private func centreCell(_ g: MapCoverageGrid) -> MapCoverageCell {
        let s = sample()
        let c = MapCoverageBrush.groundHit(s, sx: 0, sy: 0)!
        let (ix, iy) = g.cellIndex(latitude: 39 + c.north / 111195, longitude: -121 + c.east / (111195 * cos(39 * .pi / 180)))
        if let cell = g.cell(ix: ix, iy: iy) { return cell }
        let best = g.snapshotCells().min { a, b in
            hypot(Double(a.0 - ix), Double(a.1 - iy)) < hypot(Double(b.0 - ix), Double(b.1 - iy))
        }!
        return best.2
    }

    private func hover(_ durationMs: Int64, stepMs: Int64 = 100) -> MapCoverageController {
        let c = controller()
        var t: Int64 = 0
        while t <= durationMs { _ = c.onSample(sample(t: t)); t += stepMs }
        return c
    }

    private func dwellCell(_ dwellMs: Double, _ ppf: Double = 12) -> MapCoverageCell {
        let g = MapCoverageGrid()
        g.observe(ix: 0, iy: 0, sensor: .wide, pixelsPerFoot: ppf, headingDegrees: 0, sensorPackage: "M4T", pilot: "P", drone: "D",
                  timeMs: 0, dwellMs: dwellMs, unknownInterval: false)
        return g.cell(ix: 0, iy: 0)!
    }

    private func shade(_ cell: MapCoverageCell, _ md: Double = 1.5) -> (r: Double, g: Double, b: Double, a: Double) {
        controller(MapCoverageSettings(enabled: true, minDwellSeconds: md)).shading(cell)
    }

    private func defaults() -> UserDefaults {
        let name = "covdwell-" + UUID().uuidString
        let d = UserDefaults(suiteName: name)!
        d.removePersistentDomain(forName: name)
        return d
    }

    func testSingleFrameWhipPanIsNotScoredAndTransparent() {
        let c = hover(0)
        let cell = centreCell(c.grid)
        XCTAssertEqual(cell.passActiveDwellMs ?? -99, 0, accuracy: 1e-9)
        XCTAssertEqual(c.shading(cell).a, 0)
        XCTAssertNil(MapCoverageGeoTiff.cellRgbaBytes(cell, settings: MapCoverageSettings(enabled: true)))
    }

    func testTenthSecondIsNotScoredButTwoTenthsScores() {
        XCTAssertEqual(centreCell(hover(100).grid).passActiveDwellMs ?? -99, 200, accuracy: 1e-9)
        let c = controller()
        _ = c.onSample(sample(t: 0)); _ = c.onSample(sample(t: 50))
        let cell = centreCell(c.grid)
        XCTAssertEqual(cell.passActiveDwellMs ?? -99, 100, accuracy: 1e-9)
        XCTAssertEqual(c.shading(cell).a, 0)
    }

    func testBrushAccumulatesFrameIntervalsIntoDwell() {
        // 15 frames at 10 Hz span 1.4 s and credit 1.5 s (each frame one interval, including the unknown first).
        XCTAssertEqual(centreCell(hover(1400).grid).passActiveDwellMs ?? -99, 1500, accuracy: 1e-6)
        XCTAssertEqual(centreCell(hover(200).grid).passActiveDwellMs ?? -99, 300, accuracy: 1e-6)
    }

    func testDwellBandsOrangeYellowGreenAndDarkening() {
        let md = 1.5
        func pod(_ d: Double) -> Double { MapCoveragePod.cumulativeDwell(dwellCell(d).scoringPassDwells(), target: 10, minDwellSeconds: md) }
        XCTAssertEqual(pod(100), 0)
        XCTAssertEqual(shade(dwellCell(100)).a, 0)
        for d in [200.0, 300.0, 490.0] {
            let p = pod(d)
            XCTAssertTrue(p >= MapCoveragePod.redBelow && p < MapCoveragePod.orangeBelow, "orange at \(d) pod \(p)")
        }
        var last = 0.0
        for d in [500.0, 800.0, 1100.0, 1490.0] {
            let p = pod(d)
            XCTAssertTrue(p >= MapCoveragePod.orangeBelow && p < MapCoveragePod.greenFrom, "yellow at \(d) pod \(p)")
            XCTAssertGreaterThan(p, last)
            last = p
        }
        let p15 = pod(1500)
        XCTAssertGreaterThanOrEqual(p15, MapCoveragePod.greenFrom)
        let a15 = shade(dwellCell(1500)), a225 = shade(dwellCell(2250)), a30 = shade(dwellCell(3000)), a40 = shade(dwellCell(4000))
        XCTAssertLessThanOrEqual(a15.r, 0.2 + 1.0 / 255)
        XCTAssertTrue(a15.g > a225.g && a225.g > a30.g, "darkening \(a15.g) > \(a225.g) > \(a30.g)")
        XCTAssertTrue(a225.r < a15.r && a30.r <= a225.r)
        XCTAssertEqual(a30.g, a40.g)
        XCTAssertEqual(a30.r, a40.r)
        XCTAssertGreaterThan(a30.a, a15.a)
        XCTAssertEqual(MapCoveragePod.greenDepth(pod: p15, passes: dwellCell(1500).scoringPassDwells(), minDwellSeconds: md), 0, accuracy: 1e-9)
        XCTAssertEqual(MapCoveragePod.greenDepth(pod: pod(2250), passes: dwellCell(2250).scoringPassDwells(), minDwellSeconds: md), 0.5, accuracy: 1e-9)
        XCTAssertEqual(MapCoveragePod.greenDepth(pod: pod(3000), passes: dwellCell(3000).scoringPassDwells(), minDwellSeconds: md), 1, accuracy: 1e-9)
        // Two 1.5 s passes (separated by > 2 s) also darken fully.
        let g = MapCoverageGrid()
        g.observe(ix: 0, iy: 0, sensor: .wide, pixelsPerFoot: 12, headingDegrees: 0, sensorPackage: "M4T", pilot: "P", drone: "D", timeMs: 0, dwellMs: 1500, unknownInterval: false)
        g.observe(ix: 0, iy: 0, sensor: .wide, pixelsPerFoot: 12, headingDegrees: 0, sensorPackage: "M4T", pilot: "P", drone: "D", timeMs: 10_000, dwellMs: 1500, unknownInterval: false)
        let two = g.cell(ix: 0, iy: 0)!.scoringPassDwells()
        XCTAssertEqual(two.count, 2)
        XCTAssertEqual(MapCoveragePod.greenDepth(pod: MapCoveragePod.cumulativeDwell(two, target: 10, minDwellSeconds: md), passes: two, minDwellSeconds: md), 1, accuracy: 1e-9)
        // GeoTIFF uses the same darkened green and alpha.
        let tif = MapCoverageGeoTiff.cellRgbaBytes(dwellCell(3000), settings: MapCoverageSettings(enabled: true))!
        XCTAssertEqual(Int(tif.1), Int(a30.g * 255))
        XCTAssertEqual(Int(tif.3), Int(a30.a * 255))
        let tif15 = MapCoverageGeoTiff.cellRgbaBytes(dwellCell(1500), settings: MapCoverageSettings(enabled: true))!
        XCTAssertEqual(Int(tif15.1), Int(a15.g * 255))
    }

    func testPoorResolutionWithLongDwellDoesNotBecomeGreen() {
        let pod = MapCoveragePod.cumulativeDwell(dwellCell(3000, 6).scoringPassDwells(), target: 10, minDwellSeconds: 1.5)
        XCTAssertLessThan(pod, MapCoveragePod.greenFrom)
    }

    func testMinDwellDefaultPersistenceClampingAndBandScaling() {
        XCTAssertEqual(MapCoverageSettings().minDwellSeconds, 1.5)
        let d = defaults()
        XCTAssertEqual(UserDefaultsCoverageSettingsStore(defaults: d).load().minDwellSeconds, 1.5)
        let c = MapCoverageController(prefs: UserDefaultsCoverageSettingsStore(defaults: d))
        c.setMinDwellSeconds(3)
        XCTAssertEqual(UserDefaultsCoverageSettingsStore(defaults: d).load().minDwellSeconds, 3, accuracy: 1e-9)
        c.setMinDwellSeconds(0.1)
        XCTAssertEqual(c.settings.minDwellSeconds, 0.5)
        c.setMinDwellSeconds(9)
        XCTAssertEqual(c.settings.minDwellSeconds, 5)
        c.setMinDwellSeconds(.nan)
        XCTAssertEqual(c.settings.minDwellSeconds, 5)
        XCTAssertEqual(MapCoverageSettings.clampMinDwell(-.infinity), 1.5)
        let p = MapCoveragePod.dwellPassPod(10, target: 10, dwellMs: 1500, minDwellSeconds: 3)
        XCTAssertTrue(p >= MapCoveragePod.orangeBelow && p < MapCoveragePod.greenFrom, "pod \(p)")
        XCTAssertGreaterThanOrEqual(MapCoveragePod.dwellPassPod(10, target: 10, dwellMs: 3000, minDwellSeconds: 3), MapCoveragePod.greenFrom)
        let o = MapCoveragePod.dwellPassPod(10, target: 10, dwellMs: 800, minDwellSeconds: 3)
        XCTAssertTrue(o >= MapCoveragePod.redBelow && o < MapCoveragePod.orangeBelow, "pod \(o)")
        XCTAssertEqual(MapCoveragePod.orangeCutoffSeconds(0.5), 0.2, accuracy: 1e-12)
    }

    func testLegacyCellsWithoutDwellKeepFullCredit() throws {
        let legacy = #"{"version":1,"cellSizeMeters":5.0,"originLatitude":39.0,"originLongitude":-121.0,"hasOrigin":true,"cells":[{"x":0,"y":0,"c":{"bestPixelsPerFoot":[12.0,0.0,0.0],"sensorPackage":"M4T","pilots":[],"drones":[],"sectorMask":0,"passPeaks":[12.0]}}]}"#
        let g = MapCoverageGrid()
        try g.load(Data(legacy.utf8))
        let cell = g.cell(ix: 0, iy: 0)!
        XCTAssertNil(cell.passDwellMs)
        XCTAssertNil(cell.scoringPassDwells()[0].dwellMs)
        let pod = MapCoveragePod.cumulativeDwell(cell.scoringPassDwells(), target: 10, minDwellSeconds: 1.5)
        XCTAssertEqual(pod, MapCoveragePod.cumulative([12.0], target: 10), accuracy: 1e-12)
        XCTAssertEqual(MapCoveragePod.greenDepth(pod: pod, passes: cell.scoringPassDwells(), minDwellSeconds: 1.5), 0)
        XCTAssertGreaterThan(controller().shading(cell).a, 0)
        g.observe(ix: 0, iy: 0, sensor: .wide, pixelsPerFoot: 12, headingDegrees: 180, sensorPackage: "M4T", pilot: "P", drone: "D",
                  timeMs: 100_000, dwellMs: 0, unknownInterval: true)
        XCTAssertTrue(g.cell(ix: 0, iy: 0)!.scoringPassDwells().contains { $0.dwellMs == nil })
    }

    func testRestoreMergeKeepsPerPassDwell() throws {
        let a = MapCoverageGrid(), b = MapCoverageGrid()
        a.observe(ix: 0, iy: 0, sensor: .wide, pixelsPerFoot: 12, headingDegrees: 0, sensorPackage: "M4T", pilot: "P", drone: "D", timeMs: 0, dwellMs: 400, unknownInterval: false)
        b.observe(ix: 0, iy: 0, sensor: .wide, pixelsPerFoot: 11, headingDegrees: 0, sensorPackage: "M4T", pilot: "P", drone: "D", timeMs: 0, dwellMs: 2500, unknownInterval: false)
        a.merge(from: b)
        let passes = a.cell(ix: 0, iy: 0)!.scoringPassDwells()
        XCTAssertEqual(passes.count, 2)
        XCTAssertEqual(passes[0].peak, 12); XCTAssertEqual(passes[0].dwellMs ?? -1, 400)
        XCTAssertEqual(passes[1].peak, 11); XCTAssertEqual(passes[1].dwellMs ?? -1, 2500)
        let g2 = MapCoverageGrid()
        try g2.load(a.encoded())
        let rt = g2.cell(ix: 0, iy: 0)!.scoringPassDwells()
        XCTAssertEqual(rt.map(\.peak), passes.map(\.peak))
        XCTAssertEqual(rt.map(\.dwellMs), passes.map(\.dwellMs))
        let legacy = MapCoverageGrid()
        legacy.observe(ix: 0, iy: 0, sensor: .wide, pixelsPerFoot: 9, headingDegrees: 0, sensorPackage: "M4T", pilot: "P", drone: "D")
        a.merge(from: legacy)
        let merged = a.cell(ix: 0, iy: 0)!.scoringPassDwells()
        XCTAssertEqual(merged.count, 3)
        XCTAssertNil(merged.first { $0.peak == 9 }!.dwellMs)
    }

    func testFastFlyoverAndStreamPauseDoNotAccumulateFakeDwell() {
        let c = controller()
        for i in 0...10 { _ = c.onSample(sample(lat: 39 + Double(i) * 10 / 111195, t: Int64(i) * 100)) }
        var maxDwell = 0.0
        for (_, _, cell) in c.grid.snapshotCells() {
            maxDwell = max(maxDwell, cell.passActiveDwellMs ?? 0, cell.passDwellMs?.max() ?? 0)
        }
        XCTAssertLessThan(maxDwell, 1500)
        let c2 = controller()
        _ = c2.onSample(sample(t: 0)); _ = c2.onSample(sample(t: 10_000))
        XCTAssertEqual(centreCell(c2.grid).passActiveDwellMs ?? -99, 0, accuracy: 1e-9)
    }
}
