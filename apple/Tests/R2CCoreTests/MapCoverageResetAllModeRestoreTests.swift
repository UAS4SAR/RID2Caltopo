import XCTest
@testable import R2CCore

final class MapCoverageResetAllModeRestoreTests: XCTestCase {
    private let t0: Int64 = 1_700_000_000_000

    private final class MemStore: MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled: true)
        func load() -> MapCoverageSettings { s }
        func save(_ settings: MapCoverageSettings) { s = settings }
        func hasExplicitEnabled() -> Bool { true }
    }

    private func sample(_ lat: Double, _ t: Int64, ir: Bool) -> MapCoverageSample {
        MapCoverageSample(
            latitude: lat, longitude: -121.0, aglMeters: 60.0, headingDegrees: 0.0, pitchDegrees: -45.0,
            horizontalFovDegrees: 70.0, verticalFovDegrees: 40.0, sensor: ir ? .ir : .wide,
            sensorPackage: "M4T", hasSEI: true, pilot: "KJT", drone: "M4TD", timeMs: t)
    }

    private func tempDir() throws -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("rc62-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }

    private func controller(_ dir: URL, _ id: String) throws -> MapCoverageController {
        let c = MapCoverageController(prefs: MemStore())
        c.setSEIAvailable(true)
        try c.openIncident(id, directory: dir)
         _ = onSampleWithDwell(c, sample(39.0, t0, ir: false))
         _ = onSampleWithDwell(c, sample(39.0005, t0 + 60_000, ir: false))
         _ = onSampleWithDwell(c, sample(39.001, t0 + 120_000, ir: true))
         _ = onSampleWithDwell(c, sample(39.0015, t0 + 300_000, ir: true))
        return c
    }

    func testResetAllClearsBothModesTimestampsAndUnarchivedFlags() throws {
        let dir = try tempDir()
        let c = try controller(dir, "INC-RA")
        XCTAssertGreaterThan(c.cellCount(for: .visual), 0)
        XCTAssertGreaterThan(c.cellCount(for: .ir), 0)
        XCTAssertTrue(c.hasUnarchivedChanges(for: .visual))
        XCTAssertTrue(c.hasUnarchivedChanges(for: .ir))
        try c.resetAll(directory: dir)
        XCTAssertEqual(c.cellCount(for: .visual), 0)
        XCTAssertEqual(c.cellCount(for: .ir), 0)
        XCTAssertFalse(c.hasUnarchivedChanges(for: .visual))
        XCTAssertFalse(c.hasUnarchivedChanges(for: .ir))
        let c2 = MapCoverageController(prefs: MemStore())
        try c2.openIncident("INC-RA", directory: dir)
        XCTAssertEqual(c2.cellCount(for: .visual), 0, "reset survives restart (Visual)")
        XCTAssertEqual(c2.cellCount(for: .ir), 0, "reset survives restart (IR)")
    }

    func testResetStillClearsOnlyTheSelectedMode() throws {
        let dir = try tempDir()
        let c = try controller(dir, "INC-RS")
        c.selectMode(.ir)
        let visual = c.cellCount(for: .visual)
        try c.reset(directory: dir)
        XCTAssertEqual(c.cellCount(for: .ir), 0)
        XCTAssertEqual(c.cellCount(for: .visual), visual)
    }

    func testModeScopedRestoreFromCombinedArchiveRestoresOnlyThatMode() throws {
        let dir = try tempDir()
        let c = try controller(dir, "INC-MR")
        let e = try c.archiveSnapshot(directory: dir, nowMs: t0 + 400_000)
        XCTAssertTrue(e.isBoth)
        let archivedVisual = c.cellCount(for: .visual)
        let archivedIr = c.cellCount(for: .ir)
        try c.resetAll(directory: dir)
         _ = onSampleWithDwell(c, sample(39.003, t0 + 600_000, ir: true))
         _ = onSampleWithDwell(c, sample(39.0035, t0 + 700_000, ir: true))
        let irBefore = c.cellCount(for: .ir)
        XCTAssertGreaterThan(irBefore, 0)
        XCTAssertTrue(try c.restoreArchive(e, directory: dir, merge: false, modeFilter: .visual))
        XCTAssertEqual(c.cellCount(for: .visual), archivedVisual)
        XCTAssertEqual(c.cellCount(for: .ir), irBefore, "IR untouched by Visual-only restore")
        XCTAssertFalse(c.hasUnarchivedChanges(for: .visual))
        XCTAssertTrue(c.hasUnarchivedChanges(for: .ir))

        try c.resetAll(directory: dir)
         _ = onSampleWithDwell(c, sample(39.004, t0 + 800_000, ir: false))
         _ = onSampleWithDwell(c, sample(39.0045, t0 + 900_000, ir: false))
        let visualBefore = c.cellCount(for: .visual)
        XCTAssertTrue(try c.restoreArchive(e, directory: dir, merge: false, modeFilter: .ir))
        XCTAssertEqual(c.cellCount(for: .ir), archivedIr)
        XCTAssertEqual(c.cellCount(for: .visual), visualBefore, "Visual untouched by IR-only restore")
    }

    func testUnfilteredRestoreOfCombinedArchiveStillRestoresBothModes() throws {
        let dir = try tempDir()
        let c = try controller(dir, "INC-MB")
        let e = try c.archiveSnapshot(directory: dir, nowMs: t0 + 400_000)
        let v = c.cellCount(for: .visual); let ir = c.cellCount(for: .ir)
        try c.resetAll(directory: dir)
        XCTAssertTrue(try c.restoreArchive(e, directory: dir, merge: false))
        XCTAssertEqual(c.cellCount(for: .visual), v)
        XCTAssertEqual(c.cellCount(for: .ir), ir)
    }
}
