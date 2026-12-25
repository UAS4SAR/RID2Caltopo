import XCTest
@testable import R2CCore

final class MapCoveragePublishGreenGuardTests: XCTestCase {
    private func controller(_ id: String) throws -> (MapCoverageController, URL) {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("covgreen-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let store = MemoryCoverageSettingsStore()
        store.s = MapCoverageSettings(enabled: true)
        store.explicit = true
        let c = MapCoverageController(prefs: store)
        c.setSEIAvailable(true)
        try c.openIncident(id, directory: dir)
        return (c, dir)
    }

    private func sample(lat: Double, t: Int64, sensor: MapCoverageSensor, agl: Double) -> MapCoverageSample {
        MapCoverageSample(latitude: lat, longitude: -121.0, aglMeters: agl, headingDegrees: 0, pitchDegrees: -45,
                          horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: sensor,
                          sensorPackage: "M4T", hasSEI: true, pilot: "KJT", drone: "M4TD", timeMs: t)
    }

    func testYellowOnlyGridIsDeclinedForPublishButStillArchives() throws {
        let (c, dir) = try controller("INC-Y")
        defer { try? FileManager.default.removeItem(at: dir) }
        c.selectMode(.visual)
        _ = onSampleWithDwell(c, sample(lat: 39.0, t: 1_000_000, sensor: .wide, agl: 60))
        XCTAssertGreaterThan(c.cellCount(for: .visual), 0)
        let saved = try c.archiveSnapshot(directory: dir, nowMs: 1_050_000)
        XCTAssertTrue(FileManager.default.fileExists(atPath: MapCoverageArchiveStore.geoTiffURL(cluesDirectory: dir, entry: saved).path))
        let req = try c.preparePublish(directory: dir, mode: .visual, nowMs: 1_100_000)
        XCTAssertFalse(c.publishHasGreenCoverage(directory: dir, mode: .visual, archiveId: req.archiveId), "yellow-only must be declined")
    }

    func testGreenGridPassesPublishGuard() throws {
        let (c, dir) = try controller("INC-G")
        defer { try? FileManager.default.removeItem(at: dir) }
        c.selectMode(.visual)
        _ = onSampleWithDwell(c, sample(lat: 39.0, t: 1_000_000, sensor: .wide, agl: 20))
        let req = try c.preparePublish(directory: dir, mode: .visual, nowMs: 1_100_000)
        XCTAssertTrue(c.publishHasGreenCoverage(directory: dir, mode: .visual, archiveId: req.archiveId))
    }

    func testPublishBothChecksEachModeSeparately() throws {
        let (c, dir) = try controller("INC-B")
        defer { try? FileManager.default.removeItem(at: dir) }
        _ = onSampleWithDwell(c, sample(lat: 39.0, t: 1_000_000, sensor: .wide, agl: 20))
        _ = onSampleWithDwell(c, sample(lat: 39.01, t: 1_001_000, sensor: .ir, agl: 150))
        XCTAssertGreaterThan(c.cellCount(for: .visual), 0)
        XCTAssertGreaterThan(c.cellCount(for: .ir), 0)
        let v = try c.preparePublish(directory: dir, mode: .visual, nowMs: 1_100_000)
        let i = try c.preparePublish(directory: dir, mode: .ir, nowMs: 1_100_001)
        XCTAssertTrue(c.publishHasGreenCoverage(directory: dir, mode: .visual, archiveId: v.archiveId))
        XCTAssertFalse(c.publishHasGreenCoverage(directory: dir, mode: .ir, archiveId: i.archiveId))
        XCTAssertEqual(MapCoveragePublisher.publishBothSummary([.visual: nil, .ir: "No green coverage to publish."]),
                       "Published Visual to CalTopo. IR failed: No green coverage to publish.")
    }
}
