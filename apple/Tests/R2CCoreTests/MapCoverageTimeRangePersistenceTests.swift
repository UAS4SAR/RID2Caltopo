import XCTest
@testable import R2CCore

/// firstSampleTimeMs / lastSampleTimeMs persist in the live grid file and survive a reload.
final class MapCoverageTimeRangePersistenceTests: XCTestCase {
    private final class MemStore: MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled: true)
        func load() -> MapCoverageSettings { s }
        func save(_ settings: MapCoverageSettings) { s = settings }
        func hasExplicitEnabled() -> Bool { true }
    }

    private func sample(lat: Double = 39.0, t: Int64) -> MapCoverageSample {
        MapCoverageSample(latitude: lat, longitude: -121, aglMeters: 60, headingDegrees: 0, pitchDegrees: -45,
                          horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: .wide,
                          sensorPackage: "M4T", hasSEI: true, pilot: "P1", drone: "D1", timeMs: t)
    }

    private func tempDir() -> URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("cov-time-\(UUID().uuidString)")
    }

    func testSampleTimeRangeSurvivesSaveReloadAndArchiveKeepsRange() throws {
        let dir = tempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        let c = MapCoverageController(prefs: MemStore())
        c.setSEIAvailable(true)
        try c.openIncident("INC-T", directory: dir)
        _ = onSampleWithDwell(c, sample(t: 1_000_000))
        _ = onSampleWithDwell(c, sample(lat: 39.0005, t: 1_060_000))
        XCTAssertEqual(c.firstSampleTimeMs, 998_000)
        XCTAssertEqual(c.lastSampleTimeMs, 1_060_000)
        try c.save(directory: dir)
        let file = dir.appendingPathComponent(MapCoverageStore.fileName(incidentID: "INC-T"))
        let obj = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any])
        XCTAssertEqual((obj["firstSampleTimeMs"] as? NSNumber)?.int64Value, 998_000)
        XCTAssertEqual((obj["lastSampleTimeMs"] as? NSNumber)?.int64Value, 1_060_000)

        // Not archived: reload must still know the range.
        let c2 = MapCoverageController(prefs: MemStore())
        try c2.openIncident("INC-T", directory: dir)
        XCTAssertEqual(c2.firstSampleTimeMs, 998_000)
        XCTAssertEqual(c2.lastSampleTimeMs, 1_060_000)
        let archivedAt: Int64 = 5_000_000
        let entry = try c2.archive(directory: dir, nowMs: archivedAt)
        XCTAssertEqual(entry.startTimeMs, 998_000)
        XCTAssertEqual(entry.endTimeMs, 1_060_000)
        XCTAssertLessThan(entry.startTimeMs, entry.endTimeMs)
        XCTAssertNotEqual(entry.startTimeMs, archivedAt)

        // Archived and reloaded: still clean, range preserved, publish keeps it.
        let c3 = MapCoverageController(prefs: MemStore())
        try c3.openIncident("INC-T", directory: dir)
        XCTAssertFalse(c3.hasUnarchivedChanges)
        XCTAssertEqual(c3.firstSampleTimeMs, 998_000)
        XCTAssertEqual(c3.lastSampleTimeMs, 1_060_000)
        let req = try c3.preparePublish(directory: dir, nowMs: 6_000_000)
        XCTAssertEqual(req.archiveId, entry.archiveId)
        let again = try XCTUnwrap(c3.listArchives(directory: dir).first { $0.archiveId == entry.archiveId })
        XCTAssertEqual(again.startTimeMs, 998_000)
        XCTAssertEqual(again.endTimeMs, 1_060_000)
    }

    func testOlderGridFileWithoutRangeFallsBackToArchiveTimes() throws {
        let dir = tempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        let c = MapCoverageController(prefs: MemStore())
        c.setSEIAvailable(true)
        try c.openIncident("INC-O", directory: dir)
        _ = onSampleWithDwell(c, sample(t: 1_000_000))
        _ = onSampleWithDwell(c, sample(lat: 39.0005, t: 1_060_000))
        let entry = try c.archive(directory: dir, nowMs: 2_000_000)
        try c.save(directory: dir)
        // Simulate files written by an older build: strip the range from grid files and markers.
        for name in try FileManager.default.contentsOfDirectory(atPath: dir.path) where name.hasPrefix("coverage-INC-O") && name.hasSuffix(".json") {
            let url = dir.appendingPathComponent(name)
            var obj = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
            obj.removeValue(forKey: "firstSampleTimeMs"); obj.removeValue(forKey: "lastSampleTimeMs")
            try JSONSerialization.data(withJSONObject: obj).write(to: url)
        }
        let c2 = MapCoverageController(prefs: MemStore())
        try c2.openIncident("INC-O", directory: dir)
        XCTAssertFalse(c2.hasUnarchivedChanges)
        XCTAssertEqual(c2.firstSampleTimeMs, entry.startTimeMs)
        XCTAssertEqual(c2.lastSampleTimeMs, entry.endTimeMs)
        XCTAssertEqual(c2.firstSampleTimeMs, 998_000)
    }
}
