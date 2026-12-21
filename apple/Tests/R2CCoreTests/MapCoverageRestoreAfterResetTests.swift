import XCTest
@testable import R2CCore

/// Save IR -> Reset -> list archives -> Restore must find and restore the saved IR coverage.
final class MapCoverageRestoreAfterResetTests: XCTestCase {
    private final class MemStore: MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled: true)
        func load() -> MapCoverageSettings { s }
        func save(_ settings: MapCoverageSettings) { s = settings }
        func hasExplicitEnabled() -> Bool { true }
    }

    private func sample(lat: Double = 39.0, t: Int64, sensor: MapCoverageSensor) -> MapCoverageSample {
        MapCoverageSample(latitude: lat, longitude: -121, aglMeters: 60, headingDegrees: 0, pitchDegrees: -90,
                          horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: sensor,
                          sensorPackage: "M4T", hasSEI: true, pilot: "P1", drone: "D1", timeMs: t)
    }

    func testSaveIRThenResetThenListAndRestore() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("cov-restore-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let id = "INC-IR"
        let c = MapCoverageController(prefs: MemStore())
        c.setSEIAvailable(true)
        try c.openIncident(id, directory: dir)

        // Record IR coverage, select IR, Save.
        onSampleWithDwell(c, sample(t: 1_000_000, sensor: .ir))
        onSampleWithDwell(c, sample(lat: 39.0004, t: 1_001_000, sensor: .ir))
        c.selectMode(.ir)
        let savedCells = c.cellCount(for: .ir)
        XCTAssertGreaterThan(savedCells, 0)
        let saved = try c.archive(directory: dir, nowMs: 1_070_000)
        XCTAssertEqual(saved.incidentId, id)

        // Reset IR.
        try c.reset(directory: dir)
        XCTAssertEqual(c.cellCount(for: .ir), 0)
        XCTAssertEqual(c.incidentID, id, "reset must not change the incident")

        // Restore list (same controller, as the Restore sheet does).
        let list = c.listArchives(directory: dir)
        XCTAssertFalse(list.isEmpty, "saved IR archive must be listed after reset")
        XCTAssertTrue(list.contains { $0.archiveId == saved.archiveId })

        // Restore.
        let entry = try XCTUnwrap(list.first { $0.archiveId == saved.archiveId })
        XCTAssertTrue(try c.restoreArchive(entry, directory: dir))
        XCTAssertEqual(c.selectedMode, .ir)
        XCTAssertEqual(c.cellCount(for: .ir), savedCells)

        // After a relaunch, the same incident still lists and restores the archive.
        let c2 = MapCoverageController(prefs: MemStore())
        try c2.openIncident(id, directory: dir)
        let list2 = c2.listArchives(directory: dir)
        XCTAssertTrue(list2.contains { $0.archiveId == saved.archiveId })
        try c2.reset(directory: dir)
        XCTAssertTrue(try c2.restoreArchive(try XCTUnwrap(list2.first { $0.archiveId == saved.archiveId }), directory: dir))
        XCTAssertEqual(c2.cellCount(for: .ir), savedCells)

        // Listing is per incident: the standalone incident has none of this incident's archives.
        let c3 = MapCoverageController(prefs: MemStore())
        try c3.openIncident("standalone", directory: dir)
        XCTAssertTrue(c3.listArchives(directory: dir).isEmpty)
    }
}
