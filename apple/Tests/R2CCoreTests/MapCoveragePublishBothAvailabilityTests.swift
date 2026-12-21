import XCTest
@testable import R2CCore

/// Publish Both is available when Visual and IR both have coverage, whichever mode is selected,
/// including after reset (saved archives) and restore.
final class MapCoveragePublishBothAvailabilityTests: XCTestCase {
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

    func testBothPublishableAfterSaveResetAndRestoreRegardlessOfSelection() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("cov-both-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let id = "INC-BOTH"
        let c = MapCoverageController(prefs: MemStore())
        c.setSEIAvailable(true)
        try c.openIncident(id, directory: dir)
        XCTAssertFalse(c.bothModesPublishable(directory: dir))

        // Visual only: not both.
        onSampleWithDwell(c, sample(t: 1_000_000, sensor: .wide))
        XCTAssertGreaterThan(c.cellCount(for: .visual), 0)
        XCTAssertFalse(c.bothModesPublishable(directory: dir))

        // Add IR and save both modes.
        onSampleWithDwell(c, sample(lat: 39.0004, t: 1_001_000, sensor: .ir))
        XCTAssertGreaterThan(c.cellCount(for: .ir), 0)
        XCTAssertTrue(c.bothModesPublishable(directory: dir), "both modes have live cells")
        c.selectMode(.visual)
        _ = try c.archive(directory: dir, nowMs: 1_010_000)
        c.selectMode(.ir)
        _ = try c.archive(directory: dir, nowMs: 1_011_000)

        // Reset each mode: saved archives still make both publishable, with either mode selected.
        try c.reset(directory: dir)
        c.selectMode(.visual)
        try c.reset(directory: dir)
        XCTAssertEqual(c.cellCount(for: .visual), 0)
        XCTAssertEqual(c.cellCount(for: .ir), 0)
        for mode in CoverageSensorMode.allCases {
            c.selectMode(mode)
            XCTAssertTrue(c.bothModesPublishable(directory: dir), "after reset, archives count, selected \(mode)")
        }

        // Relaunch, restore Visual then IR: both publishable regardless of selection.
        let c2 = MapCoverageController(prefs: MemStore())
        try c2.openIncident(id, directory: dir)
        let archives = c2.listArchives(directory: dir)
        let visual = try XCTUnwrap(archives.first { MapCoverageArchiveStore.sensorMode(of: $0, cluesDirectory: dir) == .visual })
        let ir = try XCTUnwrap(archives.first { MapCoverageArchiveStore.sensorMode(of: $0, cluesDirectory: dir) == .ir })
        XCTAssertTrue(try c2.restoreArchive(visual, directory: dir))
        XCTAssertTrue(try c2.restoreArchive(ir, directory: dir))
        XCTAssertGreaterThan(c2.cellCount(for: .visual), 0)
        XCTAssertGreaterThan(c2.cellCount(for: .ir), 0)
        for mode in CoverageSensorMode.allCases {
            c2.selectMode(mode)
            XCTAssertTrue(c2.bothModesPublishable(directory: dir), "after restore, selected \(mode)")
        }
    }
}
