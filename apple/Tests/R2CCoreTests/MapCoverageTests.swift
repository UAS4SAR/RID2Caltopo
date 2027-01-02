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
        XCTAssertEqual(onSampleWithDwell(c, sample(pitch: -40)), .paint)
        XCTAssertGreaterThan(c.grid.count, 0)
        c.setSEIAvailable(false)
        XCTAssertEqual(onSampleWithDwell(c, sample(t: 100)), .noSEI)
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
        XCTAssertEqual(onSampleWithDwell(c, sample(pitch: -25)), .paint)
        XCTAssertTrue(c.liveStatus()!.hasPrefix("Active / Painting"))
        XCTAssertEqual(onSampleWithDwell(c, sample(pitch: -8, t: 10)), .pitchAboveGate)
        XCTAssertEqual(c.liveStatus(), "Gimbal too shallow (-8°, need ≤ -20°)")
        XCTAssertEqual(onSampleWithDwell(c, sample(agl: nil, t: 20)), .invalidHeight)
        XCTAssertEqual(c.liveStatus(), "No terrain AGL")
        XCTAssertEqual(c.liveStatus(nowMs: Int64(Date().timeIntervalSince1970 * 1000) + 10_000), "Waiting for drone telemetry")
        c.setPitchGateDegrees(-5)
        XCTAssertEqual(onSampleWithDwell(c, sample(pitch: -8, t: 30)), .paint)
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
        XCTAssertEqual(onSampleWithDwell(c, sample()), .paint)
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
        onSampleWithDwell(c, sample(sei: false))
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
        onSampleWithDwell(c, sample())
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
        onSampleWithDwell(a, sample())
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

final class MapCoverageLowerHalfTests: XCTestCase {
    private func sample(agl: Double? = 60, pitch: Double = -45, t: Int64 = 0) -> MapCoverageSample {
        MapCoverageSample(latitude: 39, longitude: -121, aglMeters: agl, headingDegrees: 0, pitchDegrees: pitch,
                          horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: .wide,
                          sensorPackage: "M4T", hasSEI: true, pilot: "P1", drone: "D1", timeMs: t)
    }
    private let on = MapCoverageSettings(enabled: true, viewDepth: 0.5) // former fixed centreline

    /// Cell at (east, north) metres from (39, -121).
    private func cell(_ grid: MapCoverageGrid, east: Double, north: Double) -> MapCoverageCell? {
        let (ix, iy) = grid.cellIndex(latitude: 39 + north / 111195, longitude: -121 + east / (111195 * cos(39 * .pi / 180)))
        return grid.cell(ix: ix, iy: iy)
    }

    func testStationaryFramePaintsCentrelineDownToBottomEdge() {
        let grid = MapCoverageGrid(), brush = MapCoverageBrush()
        let s = sample()
        XCTAssertEqual(brush.process(s, grid: grid, settings: on), .paint)
        let centre = MapCoverageBrush.groundHit(s, sx: 0, sy: 0)!
        let bottom = MapCoverageBrush.groundHit(s, sx: 0, sy: -1)!
        XCTAssertLessThan(bottom.north, centre.north)
        for f in [0.0, 0.25, 0.5, 0.75, 1.0] {
            let n = centre.north + (bottom.north - centre.north) * f
            XCTAssertNotNil(cell(grid, east: 0, north: n), "lower half at fraction \(f)")
        }
        XCTAssertNil(cell(grid, east: 0, north: centre.north + 15))
    }

    func testCellsNearBottomEdgeHaveHigherResolution() {
        let grid = MapCoverageGrid(), brush = MapCoverageBrush()
        let s = sample()
        brush.process(s, grid: grid, settings: on)
        let centre = MapCoverageBrush.groundHit(s, sx: 0, sy: 0)!
        let bottom = MapCoverageBrush.groundHit(s, sx: 0, sy: -1)!
        let c = cell(grid, east: 0, north: centre.north)!.bestPixelsPerFoot[0]
        let b = cell(grid, east: 0, north: bottom.north)!.bestPixelsPerFoot[0]
        XCTAssertGreaterThan(b, c)
    }

    func testSteepPitchPastNadirDoesNotPaintBackwardsOrBlowUp() {
        for pitch in [-80.0, -90.0] {
            let grid = MapCoverageGrid(), brush = MapCoverageBrush()
            let s = sample(pitch: pitch)
            XCTAssertEqual(brush.process(s, grid: grid, settings: on), .paint)
            XCTAssertGreaterThan(grid.count, 5)
            XCTAssertLessThan(grid.count, 5000)
            let bottom = MapCoverageBrush.groundHit(s, sx: 0, sy: -1)!
            XCTAssertLessThan(bottom.north, 0, "bottom edge lands behind the drone at \(pitch)")
            XCTAssertNotNil(cell(grid, east: 0, north: bottom.north / 2))
            let centre = MapCoverageBrush.groundHit(s, sx: 0, sy: 0)!
            XCTAssertNil(cell(grid, east: 0, north: centre.north + 20))
            for (_, _, c) in grid.snapshotCells() { XCTAssertTrue(c.bestPixelsPerFoot[0].isFinite) }
        }
    }
}

import zlib

final class MapCoverageArchiveTests: XCTestCase {
    private final class MemStore: MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled: true)
        func load() -> MapCoverageSettings { s }
        func save(_ settings: MapCoverageSettings) { s = settings }
        func hasExplicitEnabled() -> Bool { true }
    }

    private func sample(
        lat: Double = 39,
        lon: Double = -121,
        agl: Double = 60,
        heading: Double = 0,
        pitch: Double = -45,
        drone: String = "1sar7DjMtrc4td",
        pilot: String = "KJT",
        t: Int64 = 1_700_000_000_000
    ) -> MapCoverageSample {
        MapCoverageSample(
            latitude: lat, longitude: lon, aglMeters: agl, headingDegrees: heading, pitchDegrees: pitch,
            horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: .wide,
            sensorPackage: "M4T", hasSEI: true, pilot: pilot, drone: drone, timeMs: t
        )
    }

    private struct TiffTag { let id: UInt16; let type: UInt16; let count: UInt32; let valueOffset: UInt32 }

    private func u16(_ d: Data, _ o: Int) -> UInt16 {
        UInt16(d[o]) | (UInt16(d[o + 1]) << 8)
    }
    private func u32(_ d: Data, _ o: Int) -> UInt32 {
        UInt32(d[o]) | (UInt32(d[o + 1]) << 8) | (UInt32(d[o + 2]) << 16) | (UInt32(d[o + 3]) << 24)
    }
    private func f64(_ d: Data, _ o: Int) -> Double {
        let lo = UInt64(u32(d, o))
        let hi = UInt64(u32(d, o + 4))
        return Double(bitPattern: lo | (hi << 32))
    }

    private func parseIFD(_ d: Data) -> [UInt16: TiffTag] {
        XCTAssertEqual(d[0], 0x49)
        XCTAssertEqual(d[1], 0x49)
        XCTAssertEqual(u16(d, 2), 42)
        let off = Int(u32(d, 4))
        XCTAssertEqual(off, 8)
        let count = Int(u16(d, off))
        var tags: [UInt16: TiffTag] = [:]
        var pos = off + 2
        for _ in 0..<count {
            let id = u16(d, pos)
            tags[id] = TiffTag(id: id, type: u16(d, pos + 2), count: u32(d, pos + 4), valueOffset: u32(d, pos + 8))
            pos += 12
        }
        return tags
    }

    private func readShorts(_ d: Data, _ tag: TiffTag) -> [UInt16] {
        if tag.count <= 2 {
            var out: [UInt16] = []
            for i in 0..<Int(tag.count) { out.append(UInt16((tag.valueOffset >> (i * 16)) & 0xffff)) }
            return out
        }
        return (0..<Int(tag.count)).map { u16(d, Int(tag.valueOffset) + $0 * 2) }
    }

    private func readLongs(_ d: Data, _ tag: TiffTag) -> [UInt32] {
        if tag.count == 1 { return [tag.valueOffset] }
        return (0..<Int(tag.count)).map { u32(d, Int(tag.valueOffset) + $0 * 4) }
    }

    private func readDoubles(_ d: Data, _ tag: TiffTag) -> [Double] {
        (0..<Int(tag.count)).map { f64(d, Int(tag.valueOffset) + $0 * 8) }
    }

    private func inflate(_ compressed: Data, expectedBytes: Int) -> Data {
        var out = Data(count: expectedBytes)
        var destLen = uLong(expectedBytes)
        let status = out.withUnsafeMutableBytes { dst in
            compressed.withUnsafeBytes { src in
                uncompress(
                    dst.bindMemory(to: UInt8.self).baseAddress!,
                    &destLen,
                    src.bindMemory(to: UInt8.self).baseAddress!,
                    uLong(compressed.count)
                )
            }
        }
        XCTAssertEqual(status, Z_OK)
        out.count = Int(destLen)
        return out
    }

    func testGeoTiffHeaderTagsGeoKeysAndDeflatePixelsAreValid() throws {
        let grid = MapCoverageGrid()
        let brush = MapCoverageBrush()
        let settings = MapCoverageSettings(enabled: true)
        XCTAssertEqual(processWithDwell(brush, sample(agl: 20), grid: grid, settings: settings), .paint)  // low AGL: reaches green, which GeoTIFFs keep

        let encoded = try MapCoverageGeoTiff.encode(grid: grid, settings: settings)
        XCTAssertGreaterThanOrEqual(encoded.width, 1)
        XCTAssertGreaterThanOrEqual(encoded.height, 1)
        XCTAssertGreaterThan(encoded.pixelScaleMeters, 0)
        XCTAssertGreaterThan(encoded.maxMercX, encoded.minMercX)
        XCTAssertGreaterThan(encoded.maxMercY, encoded.minMercY)

        let tags = parseIFD(encoded.data)
        XCTAssertEqual(Int(tags[256]!.valueOffset), encoded.width)
        XCTAssertEqual(Int(tags[257]!.valueOffset), encoded.height)
        XCTAssertEqual(readShorts(encoded.data, tags[258]!), [8, 8, 8, 8])
        XCTAssertEqual(readShorts(encoded.data, tags[259]!), [8]) // Deflate
        XCTAssertEqual(readShorts(encoded.data, tags[262]!), [2]) // RGB
        XCTAssertEqual(readShorts(encoded.data, tags[277]!), [4]) // RGBA
        XCTAssertEqual(readShorts(encoded.data, tags[338]!), [2]) // Unassociated alpha

        let scale = readDoubles(encoded.data, tags[33550]!)
        XCTAssertEqual(scale.count, 3)
        XCTAssertEqual(scale[0], encoded.pixelScaleMeters, accuracy: 1e-9)
        XCTAssertEqual(scale[1], encoded.pixelScaleMeters, accuracy: 1e-9)

        let tie = readDoubles(encoded.data, tags[33922]!)
        XCTAssertEqual(tie.count, 6)
        XCTAssertEqual(tie[3], encoded.minMercX, accuracy: 1e-6)
        XCTAssertEqual(tie[4], encoded.maxMercY, accuracy: 1e-6)

        let geoKeys = readShorts(encoded.data, tags[34735]!)
        XCTAssertEqual(geoKeys.count, 16)
        XCTAssertEqual(geoKeys[12], 3072)
        XCTAssertEqual(geoKeys[15], 3857)

        let offsets = readLongs(encoded.data, tags[273]!)
        let counts = readLongs(encoded.data, tags[279]!)
        let rps = Int(tags[278]!.valueOffset)
        XCTAssertEqual(offsets.count, counts.count)

        var rgba = Data()
        for i in 0..<offsets.count {
            let startRow = i * rps
            let rows = min(rps, encoded.height - startRow)
            let strip = encoded.data.subdata(in: Int(offsets[i])..<(Int(offsets[i]) + Int(counts[i])))
            rgba.append(inflate(strip, expectedBytes: rows * encoded.width * 4))
        }
        XCTAssertEqual(rgba.count, encoded.width * encoded.height * 4)
        var nonZeroAlpha = 0
        for i in stride(from: 3, to: rgba.count, by: 4) where rgba[i] > 0 { nonZeroAlpha += 1 }
        XCTAssertGreaterThan(nonZeroAlpha, 0)
    }

    func testBidirectionalSingleDirectionUsesLowerAlphaInGeoTiff() {
        var cell = MapCoverageCell(); cell.bestPixelsPerFoot = [20, 0, 0]; cell.sectorMask = 1
        let solid = MapCoverageGeoTiff.cellRgbaBytes(cell, settings: MapCoverageSettings(enabled: true, bidirectional: false))!
        let oneDir = MapCoverageGeoTiff.cellRgbaBytes(cell, settings: MapCoverageSettings(enabled: true, bidirectional: true))!
        XCTAssertLessThan(oneDir.3, solid.3)
    }

    func testArchiveMetadataDirtyStateRestoreAndPublishRequest() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("cov-arch-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }

        let c = MapCoverageController(prefs: MemStore())
        c.setSEIAvailable(true)
        try c.openIncident("INC-42", directory: dir)
        XCTAssertFalse(c.hasUnarchivedChanges)

        let t0: Int64 = 1_700_000_000_000
        let t1 = t0 + 60_000
        XCTAssertEqual(onSampleWithDwell(c, sample(t: t0)), .paint)
        XCTAssertEqual(onSampleWithDwell(c, sample(lat: 39.0005, t: t1)), .paint)
        XCTAssertTrue(c.hasUnarchivedChanges)
        XCTAssertEqual(c.firstSampleTimeMs, t0 - 2_000) // dwell pre-roll starts 2 s earlier
        XCTAssertEqual(c.lastSampleTimeMs, t1)
        XCTAssertEqual(c.lastDroneDesignator, "1sar7DjMtrc4td")

        let entry = try c.archive(directory: dir, nowMs: t1 + 5_000)
        XCTAssertFalse(c.hasUnarchivedChanges)
        XCTAssertEqual(c.lastArchivedAtMs, t1 + 5_000)
        XCTAssertEqual(entry.droneDesignator, "1sar7DjMtrc4td")
        XCTAssertEqual(entry.startTimeMs, t0 - 2_000) // dwell pre-roll starts 2 s earlier
        XCTAssertEqual(entry.endTimeMs, t1)
        XCTAssertEqual(entry.cellCount, c.grid.count)
        XCTAssertTrue(FileManager.default.fileExists(atPath: MapCoverageArchiveStore.geoTiffURL(cluesDirectory: dir, entry: entry).path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: MapCoverageArchiveStore.gridURL(cluesDirectory: dir, entry: entry).path))

        let req = try c.preparePublish(directory: dir, nowMs: t1 + 6_000)
        XCTAssertEqual(req.incidentId, "INC-42")
        XCTAssertEqual(req.droneDesignator, "1sar7DjMtrc4td")
        XCTAssertEqual(req.contentType, "image/tiff")
        XCTAssertEqual(req.epsg, 3857)
        XCTAssertTrue(req.title.contains("1sar7DjMtrc4td"))
        XCTAssertGreaterThan(req.byteCount, 0)

        let marked = try c.markPublished(directory: dir, entry: entry, nowMs: t1 + 7_000)
        XCTAssertEqual(marked.publishedAtMs, t1 + 7_000)

        let originalCount = c.grid.count
        try c.reset(directory: dir)
        XCTAssertEqual(c.grid.count, 0)
        XCTAssertFalse(c.hasUnarchivedChanges)
        let archives = c.listArchives(directory: dir)
        XCTAssertEqual(archives.count, 1)
        XCTAssertEqual(archives[0].publishedAtMs, t1 + 7_000)

        XCTAssertTrue(try c.restoreArchive(archives[0], directory: dir))
        XCTAssertEqual(c.grid.count, originalCount)
        XCTAssertFalse(c.hasUnarchivedChanges)
        XCTAssertEqual(c.lastDroneDesignator, "1sar7DjMtrc4td")
        XCTAssertEqual(c.firstSampleTimeMs, t0 - 2_000) // dwell pre-roll starts 2 s earlier
        XCTAssertEqual(c.lastSampleTimeMs, t1)
    }
}

final class MapCoverageRestoreResetTests: XCTestCase {
    private final class MemStore: MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled: true)
        func load() -> MapCoverageSettings { s }
        func save(_ settings: MapCoverageSettings) { s = settings }
        func hasExplicitEnabled() -> Bool { true }
    }

    private func sample(lat: Double = 39, t: Int64, drone: String = "M4TD") -> MapCoverageSample {
        MapCoverageSample(latitude: lat, longitude: -121, aglMeters: 60, headingDegrees: 0, pitchDegrees: -45,
                          horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: .wide,
                          sensorPackage: "M4T", hasSEI: true, pilot: "KJT", drone: drone, timeMs: t)
    }

    private func localMs(_ zone: TimeZone, _ y: Int, _ mo: Int, _ d: Int, _ h: Int, _ mi: Int) -> Int64 {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = zone
        let date = cal.date(from: DateComponents(year: y, month: mo, day: d, hour: h, minute: mi))!
        return Int64(date.timeIntervalSince1970 * 1000)
    }

    private func tempDir() -> URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("cov-restore-\(UUID().uuidString)", isDirectory: true)
    }

    func testResetWarningStateTracksUnarchivedChanges() throws {
        let dir = tempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        let c = MapCoverageController(prefs: MemStore())
        c.setSEIAvailable(true)
        try c.openIncident("INC-R", directory: dir)
        XCTAssertFalse(c.hasUnarchivedChanges)
        XCTAssertEqual(onSampleWithDwell(c, sample(t: 1_000_000)), .paint)
        XCTAssertTrue(c.hasUnarchivedChanges)
        try c.archive(directory: dir, nowMs: 1_100_000)
        XCTAssertFalse(c.hasUnarchivedChanges)
        onSampleWithDwell(c, sample(lat: 39.0005, t: 1_200_000))
        XCTAssertTrue(c.hasUnarchivedChanges)
        try c.reset(directory: dir)
        XCTAssertFalse(c.hasUnarchivedChanges)
        XCTAssertEqual(c.grid.count, 0)
    }

    func testRestoreListLabelShowsDroneAndLocalTimeRange() {
        let zone = TimeZone(identifier: "America/Los_Angeles")!
        let start = localMs(zone, 2026, 12, 19, 6, 4)
        let end = localMs(zone, 2026, 12, 19, 6, 12)
        let entry = MapCoverageArchiveEntry(
            archiveId: "a", incidentId: "INC-R", droneDesignator: "M4TD", drones: ["M4TD"], pilots: [],
            startTimeMs: start, endTimeMs: end, archivedAtMs: end, cellCount: 142,
            geoTiffFileName: "a.tif", gridFileName: "a.grid.json", geoTiffBytes: 1, publishedAtMs: nil)
        let nextDay = Date(timeIntervalSince1970: Double(localMs(zone, 2026, 12, 20, 9, 0)) / 1000)
        XCTAssertEqual(MapCoverageArchiveLabel.format(entry, timeZone: zone, now: nextDay),
                       "M4TD \u{00b7} Dec 19, 6:04\u{2013}6:12 AM (142 cells) \u{00b7} Visual")
        let sameDay = Date(timeIntervalSince1970: Double(end) / 1000)
        XCTAssertEqual(MapCoverageArchiveLabel.format(entry, timeZone: zone, now: sameDay),
                       "M4TD \u{00b7} 6:04\u{2013}6:12 AM (142 cells) \u{00b7} Visual")
        XCTAssertTrue(MapCoverageArchiveLabel.format(entry, timeZone: TimeZone(identifier: "UTC")!, now: sameDay)
            .hasPrefix("M4TD \u{00b7} 2:04\u{2013}2:12 PM"))
    }

    func testRestoreBringsArchivedCoverageBackVisibleAndClean() throws {
        let dir = tempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        let c = MapCoverageController(prefs: MemStore())
        c.setSEIAvailable(true)
        try c.openIncident("INC-R", directory: dir)
        let t0: Int64 = 1_700_000_000_000
        onSampleWithDwell(c, sample(t: t0))
        onSampleWithDwell(c, sample(lat: 39.0005, t: t0 + 60_000))
        let saved = try c.archive(directory: dir, nowMs: t0 + 70_000)
        let count = c.grid.count
        try c.reset(directory: dir)
        XCTAssertEqual(c.grid.count, 0)

        let c2 = MapCoverageController(prefs: MemStore())
        try c2.openIncident("INC-R", directory: dir)
        let list = c2.listArchives(directory: dir)
        XCTAssertEqual(list.count, 1)
        XCTAssertEqual(list[0].archiveId, saved.archiveId)
        XCTAssertEqual(list[0].droneDesignator, "M4TD")

        XCTAssertTrue(try c2.restoreArchive(list[0], directory: dir))
        XCTAssertEqual(c2.grid.count, count)
        XCTAssertFalse(c2.hasUnarchivedChanges)
        XCTAssertTrue(c2.settings.enabled && c2.displayVisible)
        XCTAssertEqual(c2.firstSampleTimeMs, t0 - 2_000) // dwell pre-roll starts 2 s earlier
        XCTAssertEqual(c2.lastSampleTimeMs, t0 + 60_000)

        let c3 = MapCoverageController(prefs: MemStore())
        try c3.openIncident("INC-R", directory: dir)
        XCTAssertEqual(c3.grid.count, count)
    }

    private func tiffHeight(_ url: URL) throws -> Int {
        let d = try Data(contentsOf: url)
        func u16(_ o: Int) -> Int { Int(d[o]) | Int(d[o + 1]) << 8 }
        func u32(_ o: Int) -> Int { Int(d[o]) | Int(d[o + 1]) << 8 | Int(d[o + 2]) << 16 | Int(d[o + 3]) << 24 }
        for i in 0..<u16(8) where u16(10 + i * 12) == 257 { return u32(10 + i * 12 + 8) }
        throw NSError(domain: "test", code: 1)
    }

    func testExportAfterRestoreRerendersOldArchiveWithLegend() throws {
        let dir = tempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        let t0: Int64 = 1_700_000_000_000
        let c = MapCoverageController(prefs: MemStore())
        c.setSEIAvailable(true)
        try c.openIncident("INC-L", directory: dir)
        onSampleWithDwell(c, sample(t: t0))
        onSampleWithDwell(c, sample(lat: 39.0005, t: t0 + 60_000))
        let saved = try c.archive(directory: dir, nowMs: t0 + 70_000)
        let tif = MapCoverageArchiveStore.geoTiffURL(cluesDirectory: dir, entry: saved)
        let legendHeight = try tiffHeight(tif)

        // Simulate an archive written by a pre-legend build.
        let g = MapCoverageGrid()
        XCTAssertTrue(try MapCoverageArchiveStore.loadGrid(g, cluesDirectory: dir, entry: saved))
        try MapCoverageGeoTiff.encode(grid: g, settings: MapCoverageSettings(enabled: true)).data.write(to: tif)
        XCTAssertLessThan(try tiffHeight(tif), legendHeight)

        try c.reset(directory: dir)
        let c2 = MapCoverageController(prefs: MemStore())
        try c2.openIncident("INC-L", directory: dir)
        XCTAssertTrue(try c2.restoreArchive(c2.listArchives(directory: dir)[0], directory: dir))
        XCTAssertFalse(c2.hasUnarchivedChanges)
        let req = try c2.preparePublish(directory: dir, nowMs: t0 + 90_000)
        XCTAssertEqual(req.archiveId, saved.archiveId)
        XCTAssertEqual(try tiffHeight(req.geoTiffURL), legendHeight, "restored export re-rendered with legend")

        // Empty live grid: publishing the newest saved archive also refreshes it.
        try MapCoverageGeoTiff.encode(grid: g, settings: MapCoverageSettings(enabled: true)).data.write(to: tif)
        let c3 = MapCoverageController(prefs: MemStore())
        try c3.openIncident("INC-L", directory: dir)
        try c3.reset(directory: dir)
        XCTAssertEqual(c3.grid.count, 0)
        let req3 = try c3.preparePublish(directory: dir, nowMs: t0 + 95_000)
        XCTAssertEqual(try tiffHeight(req3.geoTiffURL), legendHeight)
    }

}

final class MapCoverageTiffMetadataTests: XCTestCase {
    private func u16(_ d: Data, _ o: Int) -> UInt16 { UInt16(d[o]) | (UInt16(d[o + 1]) << 8) }
    private func u32(_ d: Data, _ o: Int) -> UInt32 {
        UInt32(d[o]) | (UInt32(d[o + 1]) << 8) | (UInt32(d[o + 2]) << 16) | (UInt32(d[o + 3]) << 24)
    }

    private struct Entry { let type: UInt16; let count: Int; let offset: Int }

    private func ifd(_ d: Data) -> (order: [UInt16], entries: [UInt16: Entry]) {
        let n = Int(u16(d, 8))
        var order: [UInt16] = []
        var entries: [UInt16: Entry] = [:]
        for i in 0..<n {
            let p = 10 + i * 12
            let id = u16(d, p)
            order.append(id)
            entries[id] = Entry(type: u16(d, p + 2), count: Int(u32(d, p + 4)), offset: Int(u32(d, p + 8)))
        }
        return (order, entries)
    }

    private func ascii(_ d: Data, _ e: Entry) -> [UInt8] {
        Array(d[e.offset..<(e.offset + e.count)])
    }

    private final class MemStore: MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled: true)
        func load() -> MapCoverageSettings { s }
        func save(_ settings: MapCoverageSettings) { s = settings }
        func hasExplicitEnabled() -> Bool { true }
    }

    private func sample(lat: Double, t: Int64, pilot: String) -> MapCoverageSample {
        MapCoverageSample(latitude: lat, longitude: -121, aglMeters: 60, headingDegrees: 0, pitchDegrees: -45,
                          horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: .wide,
                          sensorPackage: "M4T", hasSEI: true, pilot: pilot, drone: "M4TD", timeMs: t)
    }

    func testArchivedGeoTiffCarriesStandardTiffTagsInSortedOrder() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("cov-tiff-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let c = MapCoverageController(prefs: MemStore())
        c.setSEIAvailable(true)
        try c.openIncident("INC-T", directory: dir)
        let t0: Int64 = 1_700_000_000_000
        XCTAssertEqual(onSampleWithDwell(c, sample(lat: 39, t: t0, pilot: "KJT")), .paint)
        _ = onSampleWithDwell(c, sample(lat: 39.0005, t: t0 + 60_000, pilot: "ABC"))
        let entry = try c.archive(directory: dir, nowMs: t0 + 65_000)
        let bytes = try Data(contentsOf: MapCoverageArchiveStore.geoTiffURL(cluesDirectory: dir, entry: entry))

        let (order, entries) = ifd(bytes)
        XCTAssertEqual(order, order.sorted())
        for id: UInt16 in [270, 305, 306, 315] { XCTAssertNotNil(entries[id], "missing tag \(id)") }

        let descEntry = entries[270]!
        XCTAssertEqual(descEntry.type, 2)
        let descBytes = ascii(bytes, descEntry)
        XCTAssertEqual(descBytes.last, 0)
        let desc = String(decoding: descBytes.prefix { $0 != 0 }, as: UTF8.self)
        XCTAssertTrue(desc.contains("Drone: M4TD"), desc)
        XCTAssertTrue(desc.contains("Pilot:"), desc)
        XCTAssertTrue(desc.contains(". Start: ") && desc.contains(". Finish: "), desc)
        let stampDate = Date(timeIntervalSince1970: Double(t0 + 60_000) / 1000.0)
        let abbrev = TimeZone.current.abbreviation(for: stampDate) ?? TimeZone.current.identifier
        XCTAssertTrue(desc.contains(abbrev), desc)
        XCTAssertTrue(desc.contains("Cell size: 16 ft") || desc.contains("Cell size: 5 m"), desc)
        XCTAssertTrue(desc.contains("Cells: \(entry.cellCount)"), desc)
        XCTAssertTrue(desc.contains("Sensor: Visual - Target: Person (10 px/ft)"), desc)
        XCTAssertTrue(desc.contains("Bidirectional: off"), desc)
        XCTAssertTrue(desc.contains("red <50%, orange 50-75%, yellow 75-100%, green >=100%"), desc)
        XCTAssertNil(desc.range(of: #"-?\d{1,3}\.\d{3,}"#, options: .regularExpression), desc)

        let software = String(decoding: ascii(bytes, entries[305]!).prefix { $0 != 0 }, as: UTF8.self)
        XCTAssertTrue(software.hasPrefix("RID2Caltopo"), software)

        let dt = entries[306]!
        XCTAssertEqual(dt.type, 2)
        XCTAssertEqual(dt.count, 20)
        let dtBytes = ascii(bytes, dt)
        XCTAssertEqual(dtBytes.last, 0)
        let dtText = String(decoding: dtBytes.dropLast(), as: UTF8.self)
        XCTAssertNotNil(dtText.range(of: #"^\d{4}:\d{2}:\d{2} \d{2}:\d{2}:\d{2}$"#, options: .regularExpression), dtText)

        let artist = String(decoding: ascii(bytes, entries[315]!).prefix { $0 != 0 }, as: UTF8.self)
        XCTAssertTrue(artist.contains("KJT"), artist)
    }

    func testArtistFallsBackWhenNoPilotRecorded() {
        let m = MapCoverageTiffTags.build(droneDesignator: "M4TD", drones: ["M4TD"], pilots: [],
                                          startTimeMs: 1_700_000_000_000, endTimeMs: 1_700_000_060_000,
                                          cellSizeMeters: 5, cellCount: 12,
                                          settings: MapCoverageSettings(bidirectional: true), software: "RID2Caltopo 2.6.3",
                                          timeZone: TimeZone(identifier: "America/Los_Angeles")!)
        XCTAssertEqual(m.artist, "RID2Caltopo")
        XCTAssertEqual(m.software, "RID2Caltopo 2.6.3")
        XCTAssertEqual(m.dateTimeLocal, "2023:11:14 14:14:20")
        XCTAssertTrue(m.imageDescription.contains(". Start: 14Nov 2:13 PM PST") && m.imageDescription.contains(". Finish: 14Nov 2:14 PM PST"), m.imageDescription)
        XCTAssertTrue(m.imageDescription.contains("Bidirectional: on"))
        XCTAssertFalse(m.imageDescription.contains("Pilot:"))
    }
}

final class MapCoveragePublisherTests: XCTestCase {
    final class FakeTransport: MapCoveragePublisher.Transport, @unchecked Sendable {
        let upload: MapCoveragePublisher.Response
        var progress: [MapCoveragePublisher.Response]
        let attach: MapCoveragePublisher.Response
        var posts: [(String, String)] = []
        var gets: [String] = []
        init(_ upload: MapCoveragePublisher.Response, _ progress: [MapCoveragePublisher.Response], _ attach: MapCoveragePublisher.Response) {
            self.upload = upload; self.progress = progress; self.attach = attach
        }
        func post(path: String, json: String) async -> MapCoveragePublisher.Response {
            posts.append((path, json))
            return path == MapCoveragePublisher.renderGeoPath ? upload : attach
        }
        func delete(path: String) async -> MapCoveragePublisher.Response {
            MapCoveragePublisher.Response(ok: true, httpCode: 200, result: nil, error: nil)
        }
        func get(path: String) async -> MapCoveragePublisher.Response {
            gets.append(path)
            return progress.count > 1 ? progress.removeFirst() : progress[0]
        }
    }

    final class Clock: @unchecked Sendable { var now: Int64 = 0 }

    func ok(_ json: String) -> MapCoveragePublisher.Response {
        let obj = try! JSONSerialization.jsonObject(with: Data(json.utf8)) as! [String: Any]
        return MapCoveragePublisher.Response(ok: true, httpCode: 200, result: obj, error: nil)
    }
    func fail(_ code: Int, _ msg: String) -> MapCoveragePublisher.Response {
        MapCoveragePublisher.Response(ok: false, httpCode: code, result: nil, error: msg)
    }

    let doneJSON = #"{"state":"done","image":{"id":"ABC123","type":"Feature","properties":{"maxZoom":14,"downloadableSize":36864,"title":"t"}}}"#

    func tif() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("cov-\(UUID().uuidString).tif")
        try Data([0x49, 0x49, 0x2A, 0x00, 1, 2, 3]).write(to: url)
        return url
    }

    func run(_ t: FakeTransport, file: URL? = nil, folder: String? = "folder-1", mapID: String = "MAP123") async throws -> MapCoveragePublisher.Outcome {
        let clock = Clock()
        let url = try file ?? tif()
        return await MapCoveragePublisher.publish(
            mapID: mapID, geoTiffURL: url, title: "Coverage - M4TD", folderID: folder, transport: t,
            clock: { clock.now }, sleep: { ms in clock.now += ms })
    }

    func parse(_ s: String) -> [String: Any] { try! JSONSerialization.jsonObject(with: Data(s.utf8)) as! [String: Any] }

    func testRenderGeoJSONEmbedsTiffAsDataURL() {
        let bytes = Data([0x49, 0x49, 0x2A, 0x00, 9])
        let j = parse(MapCoveragePublisher.renderGeoJSON(tifBytes: bytes, title: "Coverage - M4TD"))
        XCTAssertEqual(j["url"] as? String, "data:image/tiff;base64," + bytes.base64EncodedString())
        XCTAssertEqual(j["title"] as? String, "Coverage - M4TD")
        XCTAssertEqual(j["shared"] as? Bool, false)
        XCTAssertTrue(j["accountId"] is NSNull)
        XCTAssertEqual(Set(j.keys), ["url", "title", "shared", "accountId"])
    }

    func testProgressParserHandlesQueuedDoneAndErrors() {
        XCTAssertEqual(MapCoveragePublisher.parseProgress(parse(#"{"state":"Queued . . ."}"#)), .pending)
        XCTAssertEqual(MapCoveragePublisher.parseProgress(parse(#"{"state":"Initializing . . ."}"#)), .pending)
        guard case let .done(img) = MapCoveragePublisher.parseProgress(parse(doneJSON)) else { return XCTFail("expected done") }
        XCTAssertEqual(img.backendImageID, "ABC123")
        XCTAssertEqual(img.maxZoom, 14)
        XCTAssertEqual(img.downloadableSize, 36864)
        if case .error = MapCoveragePublisher.parseProgress(parse(#"{"state":"Error: bad projection"}"#)) {} else { XCTFail() }
        if case .error = MapCoveragePublisher.parseProgress(parse(#"{"state":"done"}"#)) {} else { XCTFail() }
        if case .error = MapCoveragePublisher.parseProgress(nil) {} else { XCTFail() }
    }

    func testMapGeoImageJSONIncludesFolderWhenKnown() {
        let img = MapCoveragePublisher.RenderedImage(backendImageID: "ABC123", maxZoom: 14, downloadableSize: 36864)
        let j = parse(MapCoveragePublisher.mapGeoImageJSON(image: img, title: "Coverage - M4TD", folderID: "folder-1"))
        XCTAssertEqual(j["type"] as? String, "Feature")
        XCTAssertTrue(j["id"] is NSNull)
        XCTAssertTrue(j["geometry"] is NSNull)
        let p = j["properties"] as! [String: Any]
        XCTAssertEqual(p["class"] as? String, "MapGeoImage")
        XCTAssertEqual(p["backendImageId"] as? String, "ABC123")
        XCTAssertEqual(p["title"] as? String, "Coverage - M4TD")
        XCTAssertEqual((p["downloadableSize"] as? NSNumber)?.int64Value, 36864)
        XCTAssertEqual((p["maxZoom"] as? NSNumber)?.intValue, 14)
        XCTAssertEqual(p["croppable"] as? Bool, false)
        XCTAssertEqual(p["folderId"] as? String, "folder-1")
        let noFolder = parse(MapCoveragePublisher.mapGeoImageJSON(image: img, title: "t", folderID: nil))["properties"] as! [String: Any]
        XCTAssertTrue(noFolder["folderId"] is NSNull)
        XCTAssertEqual(MapCoveragePublisher.mapGeoImagePath("MAP123"), "/api/v1/map/MAP123/MapGeoImage")
    }

    func testHappyPathRunsThreeStepsInOrder() async throws {
        let t = FakeTransport(ok(#"{"id":"job-1","manual":false}"#),
                              [ok(#"{"state":"Queued . . ."}"#), ok(#"{"state":"Initializing . . ."}"#), ok(doneJSON)],
                              ok(#"{"id":"feature-1"}"#))
        let out = try await run(t)
        guard case let .published(_, backend, feature, folder, _) = out else { return XCTFail("\(out)") }
        XCTAssertEqual(backend, "ABC123")
        XCTAssertEqual(feature, "feature-1")
        XCTAssertEqual(folder, "folder-1")
        XCTAssertEqual(t.posts.map { $0.0 }, ["/api/v1/rendergeo", "/api/v1/map/MAP123/MapGeoImage"])
        XCTAssertEqual(t.gets, Array(repeating: "/api/v1/geoprogress/job-1", count: 3))
        let props = parse(t.posts[1].1)["properties"] as! [String: Any]
        XCTAssertEqual(props["backendImageId"] as? String, "ABC123")
    }

    func testUploadRejectionStopsBeforePolling() async throws {
        let t = FakeTransport(fail(403, "Forbidden"), [ok(doneJSON)], ok("{}"))
        guard case let .failed(step, code, _) = try await run(t) else { return XCTFail() }
        XCTAssertEqual(step, .upload)
        XCTAssertEqual(code, 403)
        XCTAssertTrue(t.gets.isEmpty)
        XCTAssertEqual(t.posts.count, 1)
    }

    func testProcessingErrorFailsFast() async throws {
        let t = FakeTransport(ok(#"{"id":"job-1"}"#), [ok(#"{"state":"Failed"}"#)], ok("{}"))
        guard case let .failed(step, _, _) = try await run(t) else { return XCTFail() }
        XCTAssertEqual(step, .process)
        XCTAssertEqual(t.posts.count, 1)
    }

    func testProcessingTimeoutGivesUp() async throws {
        let t = FakeTransport(ok(#"{"id":"job-1"}"#), [ok(#"{"state":"Queued . . ."}"#)], ok("{}"))
        guard case let .failed(step, _, message) = try await run(t) else { return XCTFail() }
        XCTAssertEqual(step, .process)
        XCTAssertTrue(message.contains("Timed out"))
        XCTAssertTrue((55...65).contains(t.gets.count), "\(t.gets.count)")
    }

    func testAttachRejectionIsReported() async throws {
        let t = FakeTransport(ok(#"{"id":"job-1"}"#), [ok(doneJSON)], fail(404, "Not found"))
        let out = try await run(t)
        guard case let .failed(step, code, _) = out else { return XCTFail() }
        XCTAssertEqual(step, .attach)
        XCTAssertEqual(code, 404)
        XCTAssertTrue(out.describe().contains("attaching to the map (HTTP 404): Not found"), out.describe())
    }

    func testMissingMapOrFileFailsWithoutRequests() async throws {
        let t = FakeTransport(ok(#"{"id":"job-1"}"#), [ok(doneJSON)], ok("{}"))
        if case .failed = try await run(t, mapID: "") {} else { XCTFail() }
        let missing = FileManager.default.temporaryDirectory.appendingPathComponent("missing-\(UUID().uuidString).tif")
        guard case let .failed(step, _, _) = try await run(t, file: missing) else { return XCTFail() }
        XCTAssertEqual(step, .save)
        XCTAssertTrue(t.posts.isEmpty)
    }

    func testPersonalGuardAllowsOnlyCoveragePublishPaths() {
        XCTAssertTrue(MapCoveragePublisher.isCoveragePublishPath("/api/v1/rendergeo"))
        XCTAssertTrue(MapCoveragePublisher.isCoveragePublishPath("/api/v1/geoprogress/2245a90c-7938-4bd0-8fd6-d0ecd531e7dc"))
        XCTAssertFalse(MapCoveragePublisher.isCoveragePublishPath("/api/v1/geoprogress/"))
        XCTAssertFalse(MapCoveragePublisher.isCoveragePublishPath("/api/v1/geoprogress/a/b"))
        XCTAssertFalse(MapCoveragePublisher.isCoveragePublishPath("/api/v1/acct/X/CollaborativeMap"))
        XCTAssertFalse(MapCoveragePublisher.isCoveragePublishPath(nil))
    }

    final class ScriptTransport: MapCoveragePublisher.Transport, @unchecked Sendable {
        var attachByPath: (String) -> MapCoveragePublisher.Response
        var deleteByPath: (String) -> MapCoveragePublisher.Response = { _ in MapCoveragePublisher.Response(ok: true, httpCode: 200, result: nil, error: nil) }
        var uploadJSON: String
        var doneJSON: String
        var posts: [(String, String)] = []
        var deletes: [String] = []
        init(upload: String, done: String, attach: @escaping (String) -> MapCoveragePublisher.Response) {
            uploadJSON = upload; doneJSON = done; attachByPath = attach
        }
        func post(path: String, json: String) async -> MapCoveragePublisher.Response {
            posts.append((path, json))
            if path == MapCoveragePublisher.renderGeoPath {
                return MapCoveragePublisher.Response(ok: true, httpCode: 200, result: ["id": "job-1"], error: nil)
            }
            return attachByPath(path)
        }
        func get(path: String) async -> MapCoveragePublisher.Response {
            let obj = try! JSONSerialization.jsonObject(with: Data(doneJSON.utf8)) as! [String: Any]
            return MapCoveragePublisher.Response(ok: true, httpCode: 200, result: obj, error: nil)
        }
        func delete(path: String) async -> MapCoveragePublisher.Response {
            deletes.append(path)
            return deleteByPath(path)
        }
    }

    func testDeterministicSheetIDIsRepeatableAndDiffersFromDeviceID() {
        let dev = "0f6a2c1e-1111-2222-3333-444455556666"
        let a = MapCoveragePublisher.deterministicSheetID(deviceID: dev, mapID: "AB3V0PM")
        XCTAssertEqual(a, MapCoveragePublisher.deterministicSheetID(deviceID: dev, mapID: "AB3V0PM"))
        XCTAssertNotEqual(a, dev.lowercased())
        XCTAssertNotEqual(a, MapCoveragePublisher.deterministicSheetID(deviceID: dev, mapID: "OTHER"))
        XCTAssertNotNil(UUID(uuidString: a))
        XCTAssertEqual(Array(a)[14], "3")
        // Same algorithm as Android (Java UUID.nameUUIDFromBytes).
        XCTAssertEqual(a, MapCoveragePublisher.deterministicSheetID(deviceID: dev, mapID: "AB3V0PM"))
    }

    func testSheetTitleUsesDeviceName() {
        XCTAssertEqual(MapCoveragePublisher.sheetTitle(deviceName: " iPad "), "iPad Visual Coverage")
        XCTAssertEqual(MapCoveragePublisher.sheetTitle(deviceName: ""), "RID2Caltopo Visual Coverage")
        XCTAssertEqual(MapCoveragePublisher.sheetTitle(deviceName: nil), "RID2Caltopo Visual Coverage")
    }

    func testMatchPrefersDeterministicThenStoredThenTitle() {
        let sheets = [MapCoveragePublisher.MapSheet(id: "t1", title: "iPadCoverage"),
                      MapCoveragePublisher.MapSheet(id: "s1", title: "old"),
                      MapCoveragePublisher.MapSheet(id: "D1", title: "x")]
        XCTAssertEqual(MapCoveragePublisher.matchExistingSheet(sheets, deterministicID: "d1", storedID: "s1", title: "iPadCoverage"), "D1")
        XCTAssertEqual(MapCoveragePublisher.matchExistingSheet(sheets, deterministicID: "zz", storedID: "s1", title: "iPadCoverage"), "s1")
        XCTAssertEqual(MapCoveragePublisher.matchExistingSheet(sheets, deterministicID: "zz", storedID: nil, title: "iPadCoverage"), "t1")
        XCTAssertNil(MapCoveragePublisher.matchExistingSheet(sheets, deterministicID: "zz", storedID: "qq", title: "none"))
    }

    func testRepublishUpdatesTargetIDInPlace() async throws {
        let t = ScriptTransport(upload: "", done: doneJSON) { _ in MapCoveragePublisher.Response(ok: true, httpCode: 200, result: ["id": "sheet-7"], error: nil) }
        let out = await MapCoveragePublisher.publish(mapID: "MAP", geoTiffURL: try tif(), title: "iPadCoverage", folderID: nil, transport: t,
                                                     targetSheetID: "sheet-7", allowNullIDFallback: false, pollIntervalMs: 1, sleep: { _ in })
        guard case let .published(_, _, id, _, inPlace) = out else { return XCTFail("\(out)") }
        XCTAssertTrue(inPlace)
        XCTAssertEqual(id, "sheet-7")
        XCTAssertEqual(t.posts.map { $0.0 }, ["/api/v1/rendergeo", "/api/v1/map/MAP/MapGeoImage/sheet-7"])
        let body = try! JSONSerialization.jsonObject(with: Data(t.posts[1].1.utf8)) as! [String: Any]
        XCTAssertEqual(body["id"] as? String, "sheet-7")
    }

    func testFirstCreateFallsBackOnceWhenClientIDRejected() async throws {
        let t = ScriptTransport(upload: "", done: doneJSON) { path in
            path.hasSuffix("/MapGeoImage")
                ? MapCoveragePublisher.Response(ok: true, httpCode: 200, result: ["id": "srv-1"], error: nil)
                : MapCoveragePublisher.Response(ok: false, httpCode: 400, result: nil, error: "bad id")
        }
        let out = await MapCoveragePublisher.publish(mapID: "MAP", geoTiffURL: try tif(), title: "iPadCoverage", folderID: nil, transport: t,
                                                     targetSheetID: "det-1", allowNullIDFallback: true, pollIntervalMs: 1, sleep: { _ in })
        guard case let .published(_, _, id, _, inPlace) = out else { return XCTFail("\(out)") }
        XCTAssertFalse(inPlace)
        XCTAssertEqual(id, "srv-1")
        XCTAssertEqual(t.posts.map { $0.0 }, ["/api/v1/rendergeo", "/api/v1/map/MAP/MapGeoImage/det-1", "/api/v1/map/MAP/MapGeoImage"])
    }

    func testRepublishOfExistingSheetDoesNotFallBackToCreate() async throws {
        let t = ScriptTransport(upload: "", done: doneJSON) { _ in MapCoveragePublisher.Response(ok: false, httpCode: 500, result: nil, error: "nope") }
        let out = await MapCoveragePublisher.publish(mapID: "MAP", geoTiffURL: try tif(), title: "iPadCoverage", folderID: nil, transport: t,
                                                     targetSheetID: "sheet-7", allowNullIDFallback: false, pollIntervalMs: 1, sleep: { _ in })
        guard case .failed = out else { return XCTFail("\(out)") }
        XCTAssertEqual(t.posts.count, 2)
    }

    func testRemoveDeletesCandidatesAndSkips404() async {
        let t = ScriptTransport(upload: "", done: doneJSON) { _ in MapCoveragePublisher.Response(ok: true, httpCode: 200, result: nil, error: nil) }
        t.deleteByPath = { path in
            path.hasSuffix("gone") ? MapCoveragePublisher.Response(ok: false, httpCode: 404, result: nil, error: "not found")
                                   : MapCoveragePublisher.Response(ok: true, httpCode: 200, result: nil, error: nil)
        }
        let r = await MapCoveragePublisher.remove(mapID: "MAP", candidateIDs: ["gone", "live"], transport: t)
        XCTAssertEqual(r, .removed(sheetID: "live"))
        XCTAssertEqual(t.deletes, ["/api/v1/map/MAP/MapGeoImage/gone", "/api/v1/map/MAP/MapGeoImage/live"])
        let nf = await MapCoveragePublisher.remove(mapID: "MAP", candidateIDs: ["gone"], transport: t)
        XCTAssertEqual(nf, .notFound)
        t.deleteByPath = { _ in MapCoveragePublisher.Response(ok: false, httpCode: 403, result: nil, error: "forbidden") }
        let f = await MapCoveragePublisher.remove(mapID: "MAP", candidateIDs: ["a"], transport: t)
        XCTAssertEqual(f, .failed(httpCode: 403, message: "forbidden"))
    }

    func testPersonalGuardAllowsSheetIDPaths() {
        XCTAssertTrue(MapCoveragePublisher.isCoveragePublishPath("/api/v1/map/MAP/MapGeoImage/abc-123"))
        XCTAssertFalse(MapCoveragePublisher.isCoveragePublishPath("/api/v1/map/MAP/MapGeoImage/"))
        XCTAssertFalse(MapCoveragePublisher.isCoveragePublishPath("/api/v1/map/MAP/Marker/abc"))
    }

    func testArtifactSnapshotRetainsFolderlessMapSheets() throws {
        let json: [String: Any] = ["features": [
            ["type": "Feature", "id": "sheet-1", "properties": ["class": "MapGeoImage", "title": "iPadCoverage"]],
        ]]
        let data = try JSONSerialization.data(withJSONObject: json)
        let snap = try CaltopoArtifactDecoder.decode(data: data)
        XCTAssertEqual(snap.mapSheets, [CaltopoMapSheetRef(id: "sheet-1", title: "iPadCoverage")])
    }

    func testRepublishOfExistingSheetDeletesThenRecreatesSameID() async throws {
        let t = ScriptTransport(upload: "", done: doneJSON) { _ in MapCoveragePublisher.Response(ok: true, httpCode: 200, result: ["id": "sheet-7"], error: nil) }
        let out = await MapCoveragePublisher.publish(mapID: "MAP", geoTiffURL: try tif(), title: "iPadCoverage", folderID: nil, transport: t,
                                                     targetSheetID: "sheet-7", allowNullIDFallback: false, replaceExisting: true, pollIntervalMs: 1, sleep: { _ in })
        guard case .published = out else { return XCTFail("\(out)") }
        XCTAssertEqual(t.deletes, ["/api/v1/map/MAP/MapGeoImage/sheet-7"])
        XCTAssertEqual(t.posts.map { $0.0 }, ["/api/v1/rendergeo", "/api/v1/map/MAP/MapGeoImage/sheet-7"])
    }

    func testRepublishTreatsDelete404AsAlreadyGone() async throws {
        let t = ScriptTransport(upload: "", done: doneJSON) { _ in MapCoveragePublisher.Response(ok: true, httpCode: 200, result: ["id": "sheet-7"], error: nil) }
        t.deleteByPath = { _ in MapCoveragePublisher.Response(ok: false, httpCode: 404, result: nil, error: "not found") }
        let out = await MapCoveragePublisher.publish(mapID: "MAP", geoTiffURL: try tif(), title: "iPadCoverage", folderID: nil, transport: t,
                                                     targetSheetID: "sheet-7", allowNullIDFallback: false, replaceExisting: true, pollIntervalMs: 1, sleep: { _ in })
        guard case .published = out else { return XCTFail("\(out)") }
        XCTAssertEqual(t.posts.count, 2)
    }

    func testRepublishReportsFailedDeleteAndDoesNotRecreate() async throws {
        let t = ScriptTransport(upload: "", done: doneJSON) { _ in MapCoveragePublisher.Response(ok: true, httpCode: 200, result: ["id": "sheet-7"], error: nil) }
        t.deleteByPath = { _ in MapCoveragePublisher.Response(ok: false, httpCode: 403, result: nil, error: "forbidden") }
        let out = await MapCoveragePublisher.publish(mapID: "MAP", geoTiffURL: try tif(), title: "iPadCoverage", folderID: nil, transport: t,
                                                     targetSheetID: "sheet-7", allowNullIDFallback: false, replaceExisting: true, pollIntervalMs: 1, sleep: { _ in })
        guard case .failed = out else { return XCTFail("\(out)") }
        XCTAssertEqual(t.posts.map { $0.0 }, ["/api/v1/rendergeo"])
    }

    func testMapSheetPublishWithoutFolderSendsNullFolderID() async throws {
        let t = FakeTransport(ok(#"{"id":"job-1","manual":false}"#), [ok(doneJSON)], ok(#"{"id":"feature-1"}"#))
        let out = try await run(t, folder: nil)
        guard case let .published(_, _, _, folder, _) = out else { return XCTFail("\(out)") }
        XCTAssertNil(folder)
        let props = parse(t.posts[1].1)["properties"] as! [String: Any]
        XCTAssertTrue(props["folderId"] is NSNull)
    }

}

final class MapCoverageLocalTimeTests: XCTestCase {
    func testTitlesAndRangesUseLocalTime() {
        let pst = TimeZone(identifier: "America/Los_Angeles")!
        let t0: Int64 = 1_700_000_000_000 // 14 Nov 2023 2:13:20 PM PST
        XCTAssertEqual(MapCoverageTiffTags.localRange(startMs: t0, endMs: t0 + 60_000, timeZone: pst), "14Nov 2:13\u{2013}2:14 PM PST")
        XCTAssertEqual(MapCoverageTiffTags.localRange(startMs: t0, endMs: t0 + 86_400_000, timeZone: pst), "14Nov 2:13 PM\u{2013}15Nov 2:13 PM PST")
        XCTAssertEqual(MapCoverageTiffTags.localRange(startMs: t0, endMs: t0 + 60_000, timeZone: TimeZone(identifier: "UTC")!), "14Nov 10:13\u{2013}10:14 PM GMT")
    }
}

final class MapCoverageLegendTests: XCTestCase {
    private func u16(_ d: Data, _ o: Int) -> Int { Int(d[o]) | Int(d[o + 1]) << 8 }
    private func u32(_ d: Data, _ o: Int) -> Int { Int(d[o]) | Int(d[o + 1]) << 8 | Int(d[o + 2]) << 16 | Int(d[o + 3]) << 24 }

    private func tags(_ d: Data) -> [Int: (count: Int, offset: Int, type: Int)] {
        let n = u16(d, 8)
        var m: [Int: (count: Int, offset: Int, type: Int)] = [:]
        for i in 0..<n {
            let o = 10 + i * 12
            let type = u16(d, o + 2), count = u32(d, o + 4)
            let size = count * (type == 3 ? 2 : type == 12 ? 8 : type == 2 ? 1 : 4)
            m[u16(d, o)] = (count, size <= 4 ? o + 8 : u32(d, o + 8), type)
        }
        return m
    }

    private func longs(_ d: Data, _ t: (count: Int, offset: Int, type: Int)) -> [Int] { (0..<t.count).map { u32(d, t.offset + 4 * $0) } }
    private func doubles(_ d: Data, _ t: (count: Int, offset: Int, type: Int)) -> [Double] {
        (0..<t.count).map { i in
            var v: UInt64 = 0
            for b in 0..<8 { v |= UInt64(d[t.offset + 8 * i + b]) << (8 * UInt64(b)) }
            return Double(bitPattern: v)
        }
    }

    private func inflate(_ c: Data, expected: Int) -> [UInt8] {
        var out = [UInt8](repeating: 0, count: expected)
        var len = uLongf(expected)
        let rc = c.withUnsafeBytes { src in
            out.withUnsafeMutableBufferPointer { dst in
                uncompress(dst.baseAddress!, &len, src.bindMemory(to: UInt8.self).baseAddress!, uLong(c.count))
            }
        }
        XCTAssertEqual(rc, Z_OK)
        return out
    }

    private func pixels(_ d: Data) -> [UInt8] {
        let t = tags(d)
        let offs = longs(d, t[273]!), counts = longs(d, t[279]!)
        let w = u32(d, t[256]!.offset), h = u32(d, t[257]!.offset)
        let rps = u32(d, t[278]!.offset)
        var out: [UInt8] = []
        for i in 0..<offs.count {
            let rows = min(rps, h - i * rps)
            out += inflate(d.subdata(in: offs[i]..<(offs[i] + counts[i])), expected: rows * w * 4)
        }
        return out
    }

    private func grid() -> MapCoverageGrid {
        let g = MapCoverageGrid()
        let brush = MapCoverageBrush()
        let s = MapCoverageSettings(enabled: true)
        let smp = MapCoverageSample(latitude: 39, longitude: -121, aglMeters: 60, headingDegrees: 0, pitchDegrees: -45,
                                    horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: .wide,
                                    hasSEI: true, pilot: "KJT", drone: "M4TD", timeMs: 1_700_000_000_000)
        _ = processWithDwell(brush, smp, grid: g, settings: s)
        return g
    }

    private func legend(_ bidir: Bool = false) -> MapCoverageLegendInfo {
        MapCoverageLegendInfo.build(deviceName: "iPad", droneDesignator: "M4TD", drones: ["M4TD"], pilots: ["KJT"],
                                    startTimeMs: 1_700_000_000_000, endTimeMs: 1_700_000_060_000, cellSizeMeters: 5,
                                    grid: grid(), settings: MapCoverageSettings(enabled: true, bidirectional: bidir))
    }

    func testLegendAddsBottomMarginAndKeepsGeoreferencing() throws {
        let g = grid()
        let plain = try MapCoverageGeoTiff.encode(grid: g, settings: MapCoverageSettings(enabled: true))
        let e = try MapCoverageGeoTiff.encode(grid: g, settings: MapCoverageSettings(enabled: true), legend: legend())
        let k = MapCoverageLegend.chooseCellPx(gridW: plain.width, gridH: plain.height, maxDim: 8192)
        XCTAssertGreaterThan(k, 1)
        XCTAssertGreaterThan(e.height, plain.height * k)
        XCTAssertGreaterThanOrEqual(e.width, plain.width * k)
        XCTAssertLessThanOrEqual(e.width, 8192)
        XCTAssertLessThanOrEqual(e.height, 8192)
        XCTAssertEqual(e.pixelScaleMeters, plain.pixelScaleMeters / Double(k), accuracy: 1e-9)
        XCTAssertEqual(e.minMercX, plain.minMercX, accuracy: 1e-6)
        XCTAssertEqual(e.maxMercY, plain.maxMercY, accuracy: 1e-6)

        let t = tags(e.data)
        XCTAssertEqual(u32(e.data, t[256]!.offset), e.width)
        XCTAssertEqual(u32(e.data, t[257]!.offset), e.height)
        let tie = doubles(e.data, t[33922]!)
        XCTAssertEqual(tie[3], plain.minMercX, accuracy: 1e-6)
        XCTAssertEqual(tie[4], plain.maxMercY, accuracy: 1e-6)
        let scale = doubles(e.data, t[33550]!)
        XCTAssertEqual(scale[0], plain.pixelScaleMeters / Double(k), accuracy: 1e-9)
        XCTAssertEqual(scale[0], scale[1])
        XCTAssertNotNil(t[270])

        let px = pixels(e.data)
        XCTAssertEqual(px.count, e.width * e.height * 4)
        let w = e.width
        let scaledH = plain.height * k
        for y in scaledH..<(scaledH + MapCoverageLegend.gapPx) { for x in 0..<w { XCTAssertEqual(px[(y * w + x) * 4 + 3], 0) } }
        var white = 0, dark = 0
        for y in (scaledH + MapCoverageLegend.gapPx)..<e.height { for x in 0..<w {
            let o = (y * w + x) * 4
            if px[o] > 245 && px[o + 1] > 245 && px[o + 2] > 245 { white += 1 }
            if px[o] < 60 && px[o + 1] < 60 && px[o + 2] < 60 && px[o + 3] == 255 { dark += 1 }
        } }
        XCTAssertGreaterThan(white, 1000)
        XCTAssertGreaterThan(dark, 200)

        if let dir = ProcessInfo.processInfo.environment["LEGEND_PREVIEW_DIR"] {
            var ppm = Data("P6\n\(w) \(e.height)\n255\n".utf8)
            for i in stride(from: 0, to: px.count, by: 4) {
                let a = Int(px[i + 3])
                for c in 0..<3 { ppm.append(UInt8((Int(px[i + c]) * a + 200 * (255 - a)) / 255)) }
            }
            try ppm.write(to: URL(fileURLWithPath: dir).appendingPathComponent("legend-ios.ppm"))
        }
    }

    func testLegendLinesDescribeCoverageWithoutCoordinates() {
        let lines = MapCoverageLegend.lines(legend(true))
        XCTAssertEqual(lines[0], "iPad Visual Coverage")
        XCTAssertTrue(lines.contains("Drone: M4TD"))
        XCTAssertTrue(lines.contains("Pilot: KJT"))
        XCTAssertTrue(lines.contains { $0.hasPrefix("Start: ") })
        XCTAssertTrue(lines.contains { $0.hasPrefix("Finish: ") })
        XCTAssertTrue(lines.contains("Min Gimbal Pitch: -20 deg"))
        var imp = legend(); imp.imperial = true
        XCTAssertTrue(MapCoverageLegend.lines(imp).contains { $0.hasPrefix("16 ft cells") && $0.contains(" ac)") })
        var met = legend(); met.imperial = false
        XCTAssertTrue(MapCoverageLegend.lines(met).contains { $0.hasPrefix("5 m cells") && $0.contains(" ha)") })
        XCTAssertEqual(MapCoverageUnits.cellSize(5, imperial: true), "16 ft")
        XCTAssertTrue(lines.contains { $0.contains("Bidirectional: On") })
        XCTAssertFalse(lines.contains { $0.contains("39.") || $0.contains("-121") })
        var l = legend(); l.deviceName = nil
        XCTAssertEqual(MapCoverageLegend.lines(l)[0], "RID2Caltopo Visual Coverage")
    }

    func testUpscaleChoiceIsBounded() {
        XCTAssertEqual(MapCoverageLegend.chooseCellPx(gridW: 10, gridH: 10, maxDim: 8192), 32)
        XCTAssertEqual(MapCoverageLegend.chooseCellPx(gridW: 2000, gridH: 100, maxDim: 8192), 1)
    }

    func testCurlyPunctuationDrawsAsStraightAscii() {
        func drawn(_ text: String) -> [String] {
            var pts: [String] = []
            MapCoverageLegend.Font.draw(text, 0, 0, 1) { x, y in pts.append("\(x),\(y)") }
            return pts
        }
        let curly = "Ken T.\u{2019}s \u{2018}x\u{2019} \u{201C}q\u{201D} a\u{2014}b c\u{2013}d e\u{00A0}f"
        let ascii = "Ken T.'s 'x' \"q\" a-b c-d e f"
        XCTAssertEqual(drawn(ascii), drawn(curly))
        XCTAssertNotEqual(drawn("'"), drawn("?"))
        XCTAssertFalse(drawn("\"").isEmpty)
        XCTAssertNotEqual(drawn("\""), drawn("?"))
    }


    func testLegendShowsMinDwellAndDarkerGreenRange() {
        func info(_ md: Double) -> MapCoverageLegendInfo {
            MapCoverageLegendInfo.build(deviceName: "a5pro", droneDesignator: "M4TD", drones: ["M4TD"], pilots: ["KJT"],
                                        startTimeMs: 1_700_000_000_000, endTimeMs: 1_700_000_060_000, cellSizeMeters: 5,
                                        grid: MapCoverageGrid(), settings: MapCoverageSettings(enabled: true, minDwellSeconds: md))
        }
        let lines = MapCoverageLegend.lines(info(1.5))
        XCTAssertTrue(lines.contains("Min Dwell: 1.5 s"), "\(lines)")
        XCTAssertTrue(lines.contains("Darker green up to 3 s"), "\(lines)")
        let custom = MapCoverageLegend.lines(info(2.5))
        XCTAssertTrue(custom.contains("Min Dwell: 2.5 s"), "\(custom)")
        XCTAssertTrue(custom.contains("Darker green up to 5 s"), "\(custom)")
        XCTAssertEqual(MapCoverageLegend.minDwellText(2.0), "Min Dwell: 2 s")
        XCTAssertEqual(MapCoverageLegend.swatchEntries(info(2.5)).map { $0.1 }, ["<50%", "50-75%", "75-100%", ">=100%", "darker >=5 s dwell"])
    }




}
