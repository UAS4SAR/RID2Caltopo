import XCTest
@testable import R2CCore

final class MapCoverageTests: XCTestCase {
    fileprivate func sample(lat: Double = 39, lon: Double = -121, agl: Double? = 60, heading: Double = 0, pitch: Double = -90,
                        sei: Bool = true, t: Int64 = 0, drone: String = "D1", sensor: MapCoverageSensor = .wide) -> MapCoverageSample {
        MapCoverageSample(latitude: lat, longitude: lon, aglMeters: agl, headingDegrees: heading, pitchDegrees: pitch,
                          horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: sensor,
                          sensorPackage: "M4T", hasSEI: sei, pilot: "P1", drone: drone, timeMs: t)
    }
    private let on = MapCoverageSettings(enabled: true)

    func testPitchGateDefaultAndConfigurable() {
        XCTAssertEqual(MapCoverageSettings().pitchGateDegrees, -20)
        XCTAssertEqual(MapCoverageGate.evaluate(sample(pitch: -20), settings: on), .paint)
        XCTAssertEqual(MapCoverageGate.evaluate(sample(pitch: -60), settings: on), .paint)
        XCTAssertEqual(MapCoverageGate.evaluate(sample(pitch: -19.9), settings: on), .pitchAboveGate)
        XCTAssertEqual(MapCoverageGate.evaluate(sample(pitch: 0), settings: on), .pitchAboveGate)
        var loose = on; loose.pitchGateDegrees = -20
        XCTAssertEqual(MapCoverageGate.evaluate(sample(pitch: -30), settings: loose), .paint)
        var strict = on; strict.pitchGateDegrees = -70
        XCTAssertEqual(MapCoverageGate.evaluate(sample(pitch: -60), settings: strict), .pitchAboveGate)
    }

    func testSEIAndHeightAndToggleGates() {
        XCTAssertEqual(MapCoverageGate.evaluate(sample(sei: false), settings: on), .noSEI)
        XCTAssertEqual(MapCoverageGate.evaluate(sample(agl: nil), settings: on), .invalidHeight)
        XCTAssertEqual(MapCoverageGate.evaluate(sample(agl: 0), settings: on), .invalidHeight)
        XCTAssertEqual(MapCoverageGate.evaluate(sample(), settings: MapCoverageSettings(enabled: false)), .disabled)
        let grid = MapCoverageGrid(), brush = MapCoverageBrush()
        XCTAssertEqual(brush.process(sample(sei: false), grid: grid, settings: on), .noSEI)
        XCTAssertEqual(grid.count, 0)
    }

    func testNadirBrushPaintsCellsAndKeepsBest() {
        let grid = MapCoverageGrid(), brush = MapCoverageBrush()
        XCTAssertEqual(brush.process(sample(), grid: grid, settings: on), .paint)
        XCTAssertGreaterThan(grid.count, 5)
        let (ix, iy) = grid.cellIndex(latitude: 39, longitude: -121)
        let c = grid.cell(ix: ix, iy: iy)
        XCTAssertNotNil(c)
        XCTAssertGreaterThan(c!.bestPixelsPerFoot[0], 0)
        XCTAssertEqual(c!.pilots, ["P1"]); XCTAssertEqual(c!.drones, ["D1"]); XCTAssertEqual(c!.sensorPackage, "M4T")
        // Lower pass gives better resolution; a later higher pass must not reduce it.
        let best = c!.bestPixelsPerFoot[0]
        brush.process(sample(agl: 120, t: 1000), grid: grid, settings: on)
        XCTAssertEqual(grid.cell(ix: ix, iy: iy)!.bestPixelsPerFoot[0], best, accuracy: 1e-9)
        brush.process(sample(agl: 30, t: 2000), grid: grid, settings: on)
        XCTAssertGreaterThan(grid.cell(ix: ix, iy: iy)!.bestPixelsPerFoot[0], best)
    }

    func testStripBetweenUpdatesFillsGapOfFastPass() {
        let grid = MapCoverageGrid(), brush = MapCoverageBrush()
        brush.process(sample(t: 0), grid: grid, settings: on)
        let first = grid.count
        // Move ~100 m north in 1 s.
        brush.process(sample(lat: 39 + 100.0 / 111_195, t: 1000), grid: grid, settings: on)
        XCTAssertGreaterThan(grid.count, first * 2)
        // A cell midway between the two footprints is painted.
        let mid = grid.cellIndex(latitude: 39 + 50.0 / 111_195, longitude: -121)
        XCTAssertNotNil(grid.cell(ix: mid.0, iy: mid.1))
    }

    func testGatedSampleBreaksStrip() {
        let grid = MapCoverageGrid(), brush = MapCoverageBrush()
        brush.process(sample(t: 0), grid: grid, settings: on)
        brush.process(sample(pitch: -10, t: 500), grid: grid, settings: on)
        brush.process(sample(lat: 39 + 100.0 / 111_195, t: 1000), grid: grid, settings: on)
        let mid = grid.cellIndex(latitude: 39 + 50.0 / 111_195, longitude: -121)
        XCTAssertNil(grid.cell(ix: mid.0, iy: mid.1))
    }

    func testBidirectionalSectors() {
        var c = MapCoverageCell()
        XCTAssertFalse(c.bidirectionalCovered)
        c.sectorMask |= 1 << 0
        XCTAssertFalse(c.bidirectionalCovered)
        c.sectorMask |= 1 << 2   // 45° apart
        XCTAssertFalse(c.bidirectionalCovered)
        c.sectorMask |= 1 << 6   // 135° from sector 0
        XCTAssertTrue(c.bidirectionalCovered)
        XCTAssertEqual(MapCoverageCell.sector(forHeading: 359), 15)
        XCTAssertEqual(MapCoverageCell.sector(forHeading: -10), 15)
        var s = MapCoverageSettings(); s.bidirectional = true
        let data = try! JSONEncoder().encode(s)
        XCTAssertTrue(try! JSONDecoder().decode(MapCoverageSettings.self, from: data).bidirectional)
    }

    func testPersistenceRoundTripPerIncidentAndReset() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("cov-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let grid = MapCoverageGrid(), brush = MapCoverageBrush()
        brush.process(sample(heading: 90), grid: grid, settings: on)
        let n = grid.count
        XCTAssertGreaterThan(n, 0)
        try MapCoverageStore.save(grid, to: dir, incidentID: "INC/1")
        XCTAssertEqual(MapCoverageStore.fileName(incidentID: "INC/1"), "coverage-INC_1.json")
        let loaded = MapCoverageGrid()
        XCTAssertTrue(try MapCoverageStore.load(loaded, from: dir, incidentID: "INC/1"))
        XCTAssertEqual(loaded.count, n)
        XCTAssertEqual(loaded.originLatitude, grid.originLatitude)
        let a = grid.snapshotCells().sorted { ($0.0, $0.1) < ($1.0, $1.1) }
        let b = loaded.snapshotCells().sorted { ($0.0, $0.1) < ($1.0, $1.1) }
        XCTAssertEqual(a.map(\.2), b.map(\.2))
        let other = MapCoverageGrid()
        XCTAssertFalse(try MapCoverageStore.load(other, from: dir, incidentID: "INC2"))
        grid.reset()
        XCTAssertEqual(grid.count, 0)
        XCTAssertFalse(grid.hasOrigin)
    }

    func testResolutionColour() {
        let green = MapCoverageColor.rgba(pixelsPerFoot: 20, required: 10)
        XCTAssertGreaterThan(green.g, green.r)
        XCTAssertEqual(green.a, 0.45)
        let red = MapCoverageColor.rgba(pixelsPerFoot: 1, required: 10)
        XCTAssertGreaterThan(red.r, red.g)
        XCTAssertEqual(MapCoverageColor.rgba(pixelsPerFoot: 0, required: 10).a, 0)
    }
}

final class MemoryCoverageSettingsStore: MapCoverageSettingsStore {
    var s = MapCoverageSettings()
    var explicit = false
    func load() -> MapCoverageSettings { s }
    func save(_ settings: MapCoverageSettings) { s = settings; explicit = true }
    func hasExplicitEnabled() -> Bool { explicit }
}

extension MapCoverageTests {
    func testControllerToggleSEIGateSettingsAndReset() throws {
        let store = MemoryCoverageSettingsStore()
        store.explicit = true
        let c = MapCoverageController(prefs: store)
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("covc-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        XCTAssertFalse(c.toggleEnabled)
        XCTAssertNotNil(c.toggleUnavailableReason)
        XCTAssertFalse(c.setEnabled(true))
        XCTAssertFalse(c.settings.enabled)
        c.setSEIAvailable(true)
        XCTAssertTrue(c.setEnabled(true))
        XCTAssertTrue(store.s.enabled)
        c.setPitchGateDegrees(-30)
        XCTAssertEqual(store.s.pitchGateDegrees, -30)
        c.setPitchGateDegrees(10) // out of range ignored
        XCTAssertEqual(store.s.pitchGateDegrees, -30)
        c.setBidirectional(true)
        XCTAssertTrue(store.s.bidirectional)
        try c.openIncident("A", directory: dir)
        XCTAssertEqual(c.onSample(sample(pitch: -40)), .paint)
        XCTAssertGreaterThan(c.grid.count, 0)
        c.setSEIAvailable(false)
        XCTAssertEqual(c.onSample(sample(t: 100)), .noSEI)
        try c.save(directory: dir)
        let c2 = MapCoverageController(prefs: store)
        try c2.openIncident("A", directory: dir)
        XCTAssertEqual(c2.grid.count, c.grid.count)
        try c2.reset(directory: dir)
        let c3 = MapCoverageController(prefs: store)
        try c3.openIncident("A", directory: dir)
        XCTAssertEqual(c3.grid.count, 0)
    }
}

extension MapCoverageTests {
    func testDefaultPitchGateMinus20AndLiveStatusReasons() {
        XCTAssertEqual(MapCoverageSettings.defaultPitchGateDegrees, -20)
        let store = MemoryCoverageSettingsStore()
        store.explicit = true
        let c = MapCoverageController(prefs: store)
        XCTAssertNil(c.liveStatus())
        c.setSEIAvailable(true)
        c.setEnabled(true)
        XCTAssertEqual(c.liveStatus(), "Waiting for drone telemetry")
        XCTAssertEqual(c.onSample(sample(pitch: -25)), .paint)
        XCTAssertTrue(c.liveStatus()!.hasPrefix("Active / Painting"))
        XCTAssertEqual(c.onSample(sample(pitch: -8, t: 10)), .pitchAboveGate)
        XCTAssertEqual(c.liveStatus(), "Gimbal too shallow (-8°, need ≤ -20°)")
        XCTAssertEqual(c.onSample(sample(agl: nil, t: 20)), .invalidHeight)
        XCTAssertEqual(c.liveStatus(), "No terrain AGL")
        XCTAssertEqual(c.liveStatus(nowMs: Int64(Date().timeIntervalSince1970 * 1000) + 10_000), "Waiting for drone telemetry")
        c.setPitchGateDegrees(-5)
        XCTAssertEqual(c.onSample(sample(pitch: -8, t: 30)), .paint)
        c.setSEIAvailable(false)
        XCTAssertEqual(c.liveStatus(), "Waiting for telemetry") // SEI seen earlier
    }

    func testWeakResolutionStillVisible() {
        let c = MapCoverageController(prefs: MemoryCoverageSettingsStore())
        var cell = MapCoverageCell()
        cell.bestPixelsPerFoot[0] = 0.5
        XCTAssertGreaterThanOrEqual(c.shading(cell).a, 0.30)
        XCTAssertEqual(c.shading(MapCoverageCell()).a, 0)
    }
}

extension MapCoverageTests {
    func testDefaultsOnWhenSEIAvailable() {
        let store = MemoryCoverageSettingsStore()
        let c = MapCoverageController(prefs: store)
        XCTAssertFalse(c.active)
        c.setSEIAvailable(true)
        XCTAssertTrue(c.settings.enabled)
        XCTAssertTrue(c.active)
        XCTAssertEqual(c.onSample(sample()), .paint)
        XCTAssertGreaterThan(c.grid.count, 0)
    }

    func testExplicitOffIsRespected() {
        let store = MemoryCoverageSettingsStore()
        let c = MapCoverageController(prefs: store)
        c.setSEIAvailable(true)
        XCTAssertTrue(c.setEnabled(false))
        c.setSEIAvailable(false)
        c.setSEIAvailable(true)
        XCTAssertFalse(c.active)
        let c2 = MapCoverageController(prefs: store)
        c2.setSEIAvailable(true)
        XCTAssertFalse(c2.active)
    }

    func testQuietWithoutSEI() {
        let c = MapCoverageController(prefs: MemoryCoverageSettingsStore())
        XCTAssertFalse(c.active)
        XCTAssertNil(c.liveStatus())
        c.onSample(sample(sei: false))
        XCTAssertEqual(c.grid.count, 0)
        XCTAssertNil(c.liveStatus())
        c.setSEIAvailable(true)
        XCTAssertNotNil(c.liveStatus())
        c.setSEIAvailable(false)
        XCTAssertFalse(c.active)
        XCTAssertEqual(c.liveStatus(), "Waiting for telemetry")
    }
}

extension MapCoverageTests {
    func testPaintedCoverageStaysVisibleWhenTelemetryStops() {
        let store = MemoryCoverageSettingsStore()
        let c = MapCoverageController(prefs: store)
        c.setSEIAvailable(true)
        XCTAssertTrue(c.active)
        c.onSample(sample())
        XCTAssertGreaterThan(c.grid.count, 0)
        c.setSEIAvailable(false)
        XCTAssertFalse(c.active)
        XCTAssertTrue(c.displayVisible)
        XCTAssertGreaterThan(c.grid.count, 0)
        XCTAssertEqual(c.liveStatus(), "Waiting for telemetry")
        c.setSEIAvailable(true); c.setSEIAvailable(false)
        XCTAssertTrue(c.displayVisible)
        c.setSEIAvailable(true)
        c.setEnabled(false)
        XCTAssertFalse(c.displayVisible)
    }

    func testQuietWhenSEINeverSeenAndNothingPainted() {
        let c = MapCoverageController(prefs: MemoryCoverageSettingsStore())
        XCTAssertFalse(c.displayVisible)
        XCTAssertNil(c.liveStatus())
    }

    func testLoadedIncidentCoverageShownWithoutLiveSEI() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("covl-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let a = MapCoverageController(prefs: MemoryCoverageSettingsStore())
        a.setSEIAvailable(true)
        try a.openIncident("I", directory: dir)
        a.onSample(sample())
        try a.save(directory: dir)
        let loadedStore = MemoryCoverageSettingsStore()
        loadedStore.s.enabled = true
        let b = MapCoverageController(prefs: loadedStore)
        try b.openIncident("I", directory: dir)
        XCTAssertGreaterThan(b.grid.count, 0)
        XCTAssertTrue(b.displayVisible)
        try b.reset(directory: dir)
        XCTAssertEqual(b.grid.count, 0)
    }
}
