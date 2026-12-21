import XCTest
@testable import R2CCore

final class MapCoverageSnapshotArchiveTests: XCTestCase {
    private final class MemStore: MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled: true)
        func load() -> MapCoverageSettings { s }
        func save(_ settings: MapCoverageSettings) { s = settings }
        func hasExplicitEnabled() -> Bool { true }
    }

    private let t0: Int64 = 1_700_000_000_000

    private func sample(lat: Double, t: Int64, ir: Bool) -> MapCoverageSample {
        MapCoverageSample(latitude: lat, longitude: -121, aglMeters: 60, headingDegrees: 0, pitchDegrees: -45,
                          horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: ir ? .ir : .wide,
                          sensorPackage: "M4T", hasSEI: true, pilot: "P1", drone: "D1", timeMs: t)
    }

    private func tempDir() -> URL {
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("covsnap-\(UUID().uuidString)")
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }

    private func controller(_ dir: URL, _ id: String, visual: Bool, ir: Bool) throws -> MapCoverageController {
        let c = MapCoverageController(prefs: MemStore())
        c.setSEIAvailable(true)
        try c.openIncident(id, directory: dir)
        if visual {
            _ = onSampleWithDwell(c, sample(lat: 39.0, t: t0, ir: false))
            _ = onSampleWithDwell(c, sample(lat: 39.0005, t: t0 + 60_000, ir: false))
        }
        if ir {
            _ = onSampleWithDwell(c, sample(lat: 39.001, t: t0 + 120_000, ir: true))
            _ = onSampleWithDwell(c, sample(lat: 39.0015, t: t0 + 300_000, ir: true))
        }
        return c
    }

    func testBothModesProduceOneCombinedSnapshotStampedWithLastSampleTime() throws {
        let dir = tempDir()
        let c = try controller(dir, "INC-B", visual: true, ir: true)
        XCTAssertGreaterThan(c.cellCount(for: .visual), 0)
        XCTAssertGreaterThan(c.cellCount(for: .ir), 0)
        let now = t0 + 9_000_000
        let e = try c.archiveSnapshot(directory: dir, nowMs: now)
        XCTAssertTrue(e.isBoth)
        XCTAssertEqual(e.archivedAtMs, t0 + 300_000)
        XCTAssertNotEqual(e.archivedAtMs, now)
        XCTAssertEqual(e.startTimeMs, t0 - 2_000) // dwell pre-roll starts 2 s earlier
        XCTAssertEqual(e.irEndTimeMs, t0 + 300_000)
        XCTAssertFalse(c.hasUnarchivedChanges(for: .visual))
        XCTAssertFalse(c.hasUnarchivedChanges(for: .ir))
        let list = c.listArchives(directory: dir)
        XCTAssertEqual(list.count, 1)
        XCTAssertTrue(MapCoverageArchiveLabel.format(list[0]).hasSuffix("Visual + IR"))
        // Re-archiving the same coverage state replaces the earlier snapshot: one archive on disk.
        let e2 = try c.archiveSnapshot(directory: dir, nowMs: now)
        XCTAssertEqual(c.listArchives(directory: dir).count, 1)
        XCTAssertEqual(c.listArchives(directory: dir).first?.archiveId, e2.archiveId)
        // The replacement reuses the same stem (the old files were removed first), so no _2 copy is left.
        XCTAssertFalse(e2.archiveId.hasSuffix("_2"))
        let names = try FileManager.default.contentsOfDirectory(atPath: MapCoverageArchiveStore.archivesDirectory(cluesDirectory: dir, incidentID: "INC-B").path)
        XCTAssertEqual(names.filter { $0.hasSuffix(".meta.json") }.count, 1)
        XCTAssertEqual(names.filter { $0.hasSuffix(".grid.json.gz") }.count, 2)
        XCTAssertEqual(names.filter { $0.hasSuffix(".tif") }.count, 2)
        XCTAssertTrue(FileManager.default.fileExists(atPath: MapCoverageArchiveStore.gridURL(cluesDirectory: dir, entry: e2).path))
        let ir = MapCoverageGrid()
        XCTAssertTrue(try MapCoverageArchiveStore.loadModeGrid(ir, cluesDirectory: dir, entry: e2, mode: .ir))
        XCTAssertEqual(ir.count, c.cellCount(for: .ir))
    }

    func testRepeatArchiveOfSingleModeLeavesOneArchiveAndChangedStateAddsOne() throws {
        let dir = tempDir()
        let c = try controller(dir, "INC-D", visual: true, ir: false)
        _ = try c.archiveSnapshot(directory: dir, nowMs: t0 + 1)
        _ = try c.archiveSnapshot(directory: dir, nowMs: t0 + 2)
        _ = try c.archiveSnapshot(directory: dir, nowMs: t0 + 3)
        XCTAssertEqual(c.listArchives(directory: dir).count, 1)
        let only = c.listArchives(directory: dir)[0]
        let adir = MapCoverageArchiveStore.archivesDirectory(cluesDirectory: dir, incidentID: "INC-D")
        let meta = try String(contentsOf: MapCoverageArchiveStore.metaURL(cluesDirectory: dir, entry: only), encoding: .utf8)
        try meta.replacingOccurrences(of: only.archiveId, with: "dup").write(to: adir.appendingPathComponent("dup.meta.json"), atomically: true, encoding: .utf8)
        XCTAssertEqual(c.listArchives(directory: dir).count, 2)
        _ = try c.archiveSnapshot(directory: dir, nowMs: t0 + 4)
        XCTAssertEqual(c.listArchives(directory: dir).count, 1)
        _ = onSampleWithDwell(c, sample(lat: 39.002, t: t0 + 600_000, ir: false))
        _ = try c.archiveSnapshot(directory: dir, nowMs: t0 + 5)
        XCTAssertEqual(c.listArchives(directory: dir).count, 2)
    }

    func testStatusLineStrings() {
        XCTAssertEqual(coverageArchiveStatus(visualCells: 2935, irCells: 2149, unarchived: false, snapshots: 11),
                       "2,935 Visual + 2,149 IR cells (up to date) • 11 snapshots")
        XCTAssertEqual(coverageArchiveStatus(visualCells: 2935, irCells: 2149, unarchived: true, snapshots: 1),
                       "2,935 Visual + 2,149 IR cells (unarchived changes) • 1 snapshot")
        XCTAssertEqual(coverageArchiveStatus(visualCells: 0, irCells: 2149, unarchived: false, snapshots: 0), "2,149 IR cells (up to date)")
        XCTAssertEqual(coverageArchiveStatus(visualCells: 0, irCells: 0, unarchived: false, snapshots: 3), "No active cells • 3 snapshots")
    }

    func testSingleModeSnapshotsAreStampedWithThatModesLastSampleTime() throws {
        let dir = tempDir()
        let v = try controller(dir, "INC-V", visual: true, ir: false)
        let ve = try v.archiveSnapshot(directory: dir, nowMs: t0 + 9_000_000)
        XCTAssertFalse(ve.isBoth)
        XCTAssertEqual(ve.sensorMode, "visual")
        XCTAssertEqual(ve.archivedAtMs, t0 + 60_000)
        XCTAssertFalse(v.hasUnarchivedChanges(for: .visual))

        let i = try controller(dir, "INC-I", visual: false, ir: true)
        let ie = try i.archiveSnapshot(directory: dir, nowMs: t0 + 9_000_000)
        XCTAssertFalse(ie.isBoth)
        XCTAssertEqual(ie.sensorMode, "ir")
        XCTAssertEqual(ie.archivedAtMs, t0 + 300_000)
        XCTAssertFalse(i.hasUnarchivedChanges(for: .ir))
    }

    func testRestoreKeepsToTheSnapshotScope() throws {
        let dir = tempDir()
        let c = try controller(dir, "INC-R", visual: true, ir: true)
        let both = try c.archiveSnapshot(directory: dir, nowMs: t0 + 9_000_000)
        c.selectMode(.visual)
        let visualOnly = try c.archive(directory: dir, nowMs: t0 + 9_100_000)
        XCTAssertEqual(visualOnly.sensorMode, "visual")
        c.selectMode(.ir)
        let irOnly = try c.archive(directory: dir, nowMs: t0 + 9_200_000)
        XCTAssertEqual(irOnly.sensorMode, "ir")
        c.selectMode(.visual)
        let vCount = c.cellCount(for: .visual)
        let iCount = c.cellCount(for: .ir)

        try c.reset(directory: dir)
        XCTAssertEqual(c.cellCount(for: .visual), 0)
        XCTAssertEqual(c.cellCount(for: .ir), iCount)
        XCTAssertTrue(try c.restoreArchive(visualOnly, directory: dir))
        XCTAssertEqual(c.cellCount(for: .visual), vCount)
        XCTAssertEqual(c.cellCount(for: .ir), iCount)

        c.selectMode(.ir)
        try c.reset(directory: dir)
        c.selectMode(.visual)
        try c.reset(directory: dir)
        XCTAssertTrue(try c.restoreArchive(irOnly, directory: dir))
        XCTAssertEqual(c.cellCount(for: .ir), iCount)
        XCTAssertEqual(c.cellCount(for: .visual), 0)

        XCTAssertTrue(try c.restoreArchive(both, directory: dir))
        XCTAssertEqual(c.cellCount(for: .visual), vCount)
        XCTAssertEqual(c.cellCount(for: .ir), iCount)
        XCTAssertEqual(c.grid(for: .ir).lastSampleTimeMs, t0 + 300_000)

        XCTAssertTrue(try c.restoreArchive(both, directory: dir, merge: true))
        XCTAssertEqual(c.cellCount(for: .visual), vCount)
        XCTAssertEqual(c.cellCount(for: .ir), iCount)

        c.selectMode(.visual)
        try c.reset(directory: dir)
        XCTAssertTrue(try c.restoreArchive(visualOnly, directory: dir))
        XCTAssertEqual(c.cellCount(for: .ir), iCount)
    }

    func testLegacySingleModeArchivesStillListAndRestore() throws {
        let dir = tempDir()
        let c = try controller(dir, "INC-L", visual: true, ir: false)
        let e = try c.archive(directory: dir, nowMs: t0 + 5_000)
        let adir = MapCoverageArchiveStore.archivesDirectory(cluesDirectory: dir, incidentID: "INC-L")
        let gz = adir.appendingPathComponent(e.gridFileName)
        let plain = adir.appendingPathComponent(String(e.gridFileName.dropLast(3)))
        try MapCoverageGzip.readJSON(gz).write(to: plain)
        try FileManager.default.removeItem(at: gz)
        let meta = MapCoverageArchiveStore.metaURL(cluesDirectory: dir, entry: e)
        var obj = try JSONSerialization.jsonObject(with: Data(contentsOf: meta)) as! [String: Any]
        obj["gridFileName"] = plain.lastPathComponent
        obj.removeValue(forKey: "sensorMode")
        try JSONSerialization.data(withJSONObject: obj).write(to: meta)
        let listed = c.listArchives(directory: dir)
        XCTAssertEqual(listed.count, 1)
        XCTAssertFalse(listed[0].isBoth)
        XCTAssertNil(listed[0].sensorMode)
        let n = c.cellCount(for: .visual)
        try c.reset(directory: dir)
        XCTAssertTrue(try c.restoreArchive(listed[0], directory: dir))
        XCTAssertEqual(c.cellCount(for: .visual), n)
    }
}
