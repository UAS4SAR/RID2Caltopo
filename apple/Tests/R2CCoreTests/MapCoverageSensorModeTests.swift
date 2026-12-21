import XCTest
@testable import R2CCore

final class MapCoverageSensorModeTests: XCTestCase {
    private func tempDir() -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("covmode-\(UUID().uuidString)")
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }

    private func sample(lat: Double = 39.0, t: Int64, sensor: MapCoverageSensor) -> MapCoverageSample {
        MapCoverageSample(latitude: lat, longitude: -121.0, aglMeters: 60, headingDegrees: 0, pitchDegrees: -45,
                          horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: sensor,
                          sensorPackage: "M4T", hasSEI: true, pilot: "KJT", drone: "M4TD", timeMs: t)
    }

    private func controller(_ dir: URL, _ id: String = "INC-M") throws -> MapCoverageController {
        let store = MemoryCoverageSettingsStore()
        store.s = MapCoverageSettings(enabled: true)
        store.explicit = true
        let c = MapCoverageController(prefs: store)
        c.setSEIAvailable(true)
        try c.openIncident(id, directory: dir)
        return c
    }

    private func ppf(_ c: MapCoverageCell, _ i: Int) -> Double { i < c.bestPixelsPerFoot.count ? c.bestPixelsPerFoot[i] : 0 }

    func testVisualAndIRFramesGoToSeparateGrids() throws {
        let dir = tempDir()
        let c = try controller(dir)
        onSampleWithDwell(c, sample(t: 1_000_000, sensor: .wide))
        onSampleWithDwell(c, sample(lat: 39.0004, t: 1_001_000, sensor: .zoom))
        let visual = c.cellCount(for: .visual)
        XCTAssertGreaterThan(visual, 0)
        XCTAssertEqual(c.cellCount(for: .ir), 0)
        onSampleWithDwell(c, sample(lat: 39.01, t: 1_002_000, sensor: .ir))
        let ir = c.cellCount(for: .ir)
        XCTAssertGreaterThan(ir, 0)
        XCTAssertEqual(c.cellCount(for: .visual), visual, "IR frames never change Visual cells")
        for cell in c.grid(for: .visual).snapshotCells() { XCTAssertEqual(ppf(cell.2, 2), 0) }
        for cell in c.grid(for: .ir).snapshotCells() { XCTAssertEqual(ppf(cell.2, 0), 0); XCTAssertEqual(ppf(cell.2, 1), 0) }
        onSampleWithDwell(c, sample(lat: 39.02, t: 1_003_000, sensor: .wide))
        XCTAssertEqual(c.cellCount(for: .ir), ir, "Visual frames never change IR cells")
    }

    func testUnarchivedChangesAndResetArePerMode() throws {
        let dir = tempDir()
        let c = try controller(dir)
        onSampleWithDwell(c, sample(t: 1_000_000, sensor: .wide))
        onSampleWithDwell(c, sample(lat: 39.01, t: 1_001_000, sensor: .ir))
        c.selectMode(.visual)
        _ = try c.archive(directory: dir, nowMs: 1_100_000)
        XCTAssertFalse(c.hasUnarchivedChanges(for: .visual))
        XCTAssertTrue(c.hasUnarchivedChanges(for: .ir))
        c.selectMode(.ir)
        let visual = c.cellCount(for: .visual)
        try c.reset(directory: dir)
        XCTAssertEqual(c.cellCount(for: .ir), 0)
        XCTAssertEqual(c.cellCount(for: .visual), visual, "reset only clears the selected mode")
    }

    func testAutoSwitchFollowsActiveSensorOnlyWhenDisplayedModeIsEmpty() throws {
        let dir = tempDir()
        let c = try controller(dir)
        XCTAssertEqual(c.selectedMode, .visual)
        onSampleWithDwell(c, sample(t: 1_000_000, sensor: .ir))
        XCTAssertEqual(c.selectedMode, .ir, "empty Visual + IR telemetry switches to IR")
        onSampleWithDwell(c, sample(lat: 39.01, t: 1_001_000, sensor: .wide))
        XCTAssertEqual(c.selectedMode, .visual, "camera transition IR -> Visual shows Visual")
        c.selectMode(.visual)
        onSampleWithDwell(c, sample(lat: 39.02, t: 1_002_000, sensor: .ir))
        XCTAssertEqual(c.selectedMode, .ir, "camera transition Visual -> IR follows the camera over the manual choice")
    }

    func testArchivesRecordModeAndRestoreSwitchesToIt() throws {
        let dir = tempDir()
        let c = try controller(dir)
        onSampleWithDwell(c, sample(t: 1_000_000, sensor: .wide))
        onSampleWithDwell(c, sample(lat: 39.01, t: 1_001_000, sensor: .ir))
        onSampleWithDwell(c, sample(lat: 39.0104, t: 1_002_000, sensor: .ir))
        c.selectMode(.visual)
        let v = try c.archive(directory: dir, nowMs: 1_100_000)
        c.selectMode(.ir)
        let i = try c.archive(directory: dir, nowMs: 1_100_000)
        XCTAssertEqual(v.sensorMode, "visual")
        XCTAssertEqual(i.sensorMode, "ir")
        XCTAssertNotEqual(v.archiveId, i.archiveId)
        XCTAssertTrue(MapCoverageArchiveLabel.format(i, mode: .ir).hasSuffix(" \u{00b7} IR"))
        try c.reset(directory: dir) // clears IR only
        c.selectMode(.visual)
        let visualBefore = c.cellCount(for: .visual)
        XCTAssertGreaterThan(visualBefore, 0)
        XCTAssertTrue(try c.restoreArchive(i, directory: dir))
        XCTAssertEqual(c.selectedMode, .ir)
        XCTAssertEqual(c.cellCount(for: .ir), i.cellCount)
        XCTAssertEqual(c.cellCount(for: .visual), visualBefore, "restoring IR leaves Visual untouched")
        let req = try c.preparePublish(directory: dir)
        XCTAssertEqual(req.archiveId, i.archiveId)
        let c2 = try controller(dir)
        XCTAssertEqual(c2.cellCount(for: .ir), i.cellCount)
    }

    func testLegacyArchiveWithoutSensorModeIsInferredAndRestored() throws {
        let dir = tempDir()
        let c = try controller(dir)
        onSampleWithDwell(c, sample(t: 1_000_000, sensor: .ir))
        c.selectMode(.ir)
        let irEntry = try c.archive(directory: dir, nowMs: 1_100_000)
        func strip(_ e: MapCoverageArchiveEntry) throws {
            let url = MapCoverageArchiveStore.metaURL(cluesDirectory: dir, entry: e)
            var obj = try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any]
            obj.removeValue(forKey: "sensorMode")
            try JSONSerialization.data(withJSONObject: obj).write(to: url)
        }
        try strip(irEntry)
        let legacyIR = c.listArchives(directory: dir).first { $0.archiveId == irEntry.archiveId }!
        XCTAssertNil(legacyIR.sensorMode)
        XCTAssertEqual(MapCoverageArchiveStore.sensorMode(of: legacyIR, cluesDirectory: dir), .ir)

        onSampleWithDwell(c, sample(lat: 39.01, t: 1_200_000, sensor: .wide))
        c.selectMode(.visual)
        let vEntry = try c.archive(directory: dir, nowMs: 1_300_000)
        try strip(vEntry)
        let legacyV = c.listArchives(directory: dir).first { $0.archiveId == vEntry.archiveId }!
        XCTAssertNil(legacyV.sensorMode)
        XCTAssertEqual(MapCoverageArchiveStore.sensorMode(of: legacyV, cluesDirectory: dir), .visual)

        try c.reset(directory: dir)
        XCTAssertTrue(try c.restoreArchive(legacyIR, directory: dir))
        XCTAssertEqual(c.selectedMode, .ir)
        XCTAssertGreaterThan(c.cellCount(for: .ir), 0)
    }

    func testLegacyMixedIncidentFileIsSplitBySensor() throws {
        let dir = tempDir()
        let mixed = MapCoverageGrid()
        mixed.setOriginIfNeeded(latitude: 39.0, longitude: -121.0)
        mixed.observe(ix: 0, iy: 0, sensor: .wide, pixelsPerFoot: 12, headingDegrees: 0, sensorPackage: "M4T", pilot: "KJT", drone: "M4TD")
        mixed.observe(ix: 1, iy: 0, sensor: .ir, pixelsPerFoot: 6, headingDegrees: 0, sensorPackage: "M4T", pilot: "KJT", drone: "M4TD")
        mixed.observe(ix: 2, iy: 0, sensor: .zoom, pixelsPerFoot: 11, headingDegrees: 0, sensorPackage: "M4T", pilot: "KJT", drone: "M4TD")
        mixed.observe(ix: 2, iy: 0, sensor: .ir, pixelsPerFoot: 5, headingDegrees: 0, sensorPackage: "M4T", pilot: "KJT", drone: "M4TD")
        try MapCoverageStore.save(mixed, to: dir, incidentID: "INC-L")
        let c = try controller(dir, "INC-L")
        XCTAssertEqual(c.cellCount(for: .visual), 2)
        XCTAssertEqual(c.cellCount(for: .ir), 2)
        try c.save(directory: dir)
        XCTAssertTrue(MapCoverageStore.irFileExists(in: dir, incidentID: "INC-L"))
    }

    func testDeterministicSheetIDsDifferPerModeAndFromDeviceMarker() {
        let v = MapCoveragePublisher.deterministicSheetID(deviceID: "dev-1", mapID: "MAP", mode: .visual)
        let i = MapCoveragePublisher.deterministicSheetID(deviceID: "dev-1", mapID: "MAP", mode: .ir)
        XCTAssertNotEqual(v, i)
        XCTAssertNotEqual(v, "dev-1"); XCTAssertNotEqual(i, "dev-1")
        // Known MD5 name-based UUID values computed independently (Python uuid.uuid3), matching Android UUID.nameUUIDFromBytes.
        XCTAssertEqual(v, MapCoveragePublisher.deterministicSheetID(deviceID: "dev-1", mapID: "MAP", mode: .visual))
        XCTAssertEqual(v, "56844d3c-de13-3846-8f85-8e1dad99ac07")
        XCTAssertEqual(i, "ddcaa927-7d33-3f0f-afca-3c824ffca2ba")
    }

    func testSheetTitlesAndLegendUseSpacedModeFormat() throws {
        XCTAssertEqual(MapCoveragePublisher.sheetTitle(deviceName: "Ken T.'s Tab", mode: .visual), "Ken T.'s Tab Visual Coverage")
        XCTAssertEqual(MapCoveragePublisher.sheetTitle(deviceName: "Ken T.'s Tab", mode: .ir), "Ken T.'s Tab IR Coverage")
        XCTAssertEqual(MapCoveragePublisher.sheetTitle(deviceName: nil, mode: .visual), "RID2Caltopo Visual Coverage")
        XCTAssertEqual(MapCoveragePublisher.sheetTitle(deviceName: "<unknown>", mode: .ir), "RID2Caltopo IR Coverage")
        let dir = tempDir()
        let c = try controller(dir)
        onSampleWithDwell(c, sample(t: 1_000_000, sensor: .ir))
        let g = c.grid(for: .ir)
        let info = MapCoverageLegendInfo.build(deviceName: "iPad", droneDesignator: "M4TD", drones: ["M4TD"], pilots: ["KJT"],
                                               startTimeMs: 1_000_000, endTimeMs: 1_000_000, cellSizeMeters: g.cellSizeMeters,
                                               grid: g, settings: c.settings, sensorMode: .ir)
        let lines = MapCoverageLegend.lines(info)
        XCTAssertEqual(lines[0], "iPad IR Coverage")
        XCTAssertTrue(lines.contains("Sensor: IR - Target: Person (5 px/ft)"), "\(lines)")
        XCTAssertFalse(lines.contains { $0.contains("39.") || $0.contains("-121") })
    }

    func testRepublishAndRemoveTouchOnlyThatModesSheet() async throws {
        let v = MapCoveragePublisher.deterministicSheetID(deviceID: "dev-1", mapID: "MAP", mode: .visual)
        let i = MapCoveragePublisher.deterministicSheetID(deviceID: "dev-1", mapID: "MAP", mode: .ir)
        let sheets = [MapCoveragePublisher.MapSheet(id: v, title: "iPad Visual Coverage"),
                      MapCoveragePublisher.MapSheet(id: i, title: "iPad IR Coverage")]
        XCTAssertEqual(MapCoveragePublisher.matchExistingSheet(sheets.filter { $0.id != v }, deterministicID: i, storedID: nil, title: "iPad IR Coverage"), i)
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("cov-\(UUID().uuidString).tif")
        try Data([0x49, 0x49, 0x2A, 0x00, 1]).write(to: url)
        let done = #"{"state":"done","image":{"id":"ABC","properties":{"maxZoom":14}}}"#
        let t = MapCoveragePublisherTests.ScriptTransport(upload: "", done: done) { _ in
            MapCoveragePublisher.Response(ok: true, httpCode: 200, result: ["id": "x"], error: nil)
        }
        let out = await MapCoveragePublisher.publish(mapID: "MAP", geoTiffURL: url, title: "iPad IR Coverage", folderID: nil, transport: t,
                                                     targetSheetID: i, allowNullIDFallback: false, replaceExisting: true, pollIntervalMs: 1, sleep: { _ in })
        guard case .published = out else { return XCTFail("\(out)") }
        XCTAssertEqual(t.deletes, ["/api/v1/map/MAP/MapGeoImage/\(i)"])
        XCTAssertEqual(t.posts.map { $0.0 }, ["/api/v1/rendergeo", "/api/v1/map/MAP/MapGeoImage/\(i)"])
        XCTAssertFalse((t.deletes + t.posts.map { $0.0 }).contains { $0.contains(v) })
        let t2 = MapCoveragePublisherTests.ScriptTransport(upload: "", done: done) { _ in
            MapCoveragePublisher.Response(ok: true, httpCode: 200, result: nil, error: nil)
        }
        _ = await MapCoveragePublisher.remove(mapID: "MAP", candidateIDs: [i], transport: t2)
        XCTAssertEqual(t2.deletes, ["/api/v1/map/MAP/MapGeoImage/\(i)"])
    }
}
