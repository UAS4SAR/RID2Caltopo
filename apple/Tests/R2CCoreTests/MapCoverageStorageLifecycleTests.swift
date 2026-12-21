import XCTest
@testable import R2CCore

final class MapCoverageStorageLifecycleTests: XCTestCase {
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
        let d = FileManager.default.temporaryDirectory.appendingPathComponent("covlife-\(UUID().uuidString)")
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        return d
    }

    private let day: Int64 = 24 * 60 * 60 * 1000

    private func makeIncident(_ dir: URL, _ id: String, archive: Bool = true) throws -> MapCoverageController {
        let c = MapCoverageController(prefs: MemStore())
        c.setSEIAvailable(true)
        try c.openIncident(id, directory: dir)
        _ = onSampleWithDwell(c, sample(t: 1_000_000))
        _ = onSampleWithDwell(c, sample(lat: 39.0005, t: 1_060_000))
        if archive { _ = try c.archive(directory: dir, nowMs: 2_000_000) }
        try c.save(directory: dir)
        return c
    }

    /// Sets the modification time of an incident's Visual and IR live files (plain or `.gz`).
    private func setIncidentMtime(_ dir: URL, _ id: String, ms: Int64, gz: Bool = false) {
        for suffix in ["", "-ir"] {
            setMtime(dir.appendingPathComponent("coverage-\(id)\(suffix).json" + (gz ? ".gz" : "")), ms: ms)
        }
    }

    private func setMtime(_ url: URL, ms: Int64) {
        try? FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: Double(ms) / 1000)], ofItemAtPath: url.path)
    }

    private func exists(_ url: URL) -> Bool { FileManager.default.fileExists(atPath: url.path) }

    func testGzipArchiveIsStandardGzipAndLegacyGridStillReads() throws {
        let dir = tempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        let c = try makeIncident(dir, "INC-G")
        let entry = try XCTUnwrap(c.listArchives(directory: dir).first)
        XCTAssertTrue(entry.gridFileName.hasSuffix(".grid.json.gz"))
        let gz = MapCoverageArchiveStore.geoTiffURL(cluesDirectory: dir, entry: entry).deletingLastPathComponent()
            .appendingPathComponent(entry.gridFileName)
        let bytes = [UInt8](try Data(contentsOf: gz))
        XCTAssertEqual(bytes[0], 0x1f); XCTAssertEqual(bytes[1], 0x8b); XCTAssertEqual(bytes[2], 0x08)
        // gunzip reads it and yields the JSON grid.
        let p = Process()
        p.executableURL = URL(fileURLWithPath: "/usr/bin/gunzip")
        p.arguments = ["-c", gz.path]
        let pipe = Pipe()
        p.standardOutput = pipe
        try p.run()
        let out = pipe.fileHandleForReading.readDataToEndOfFile()
        p.waitUntilExit()
        XCTAssertEqual(p.terminationStatus, 0)
        let obj = try XCTUnwrap(JSONSerialization.jsonObject(with: out) as? [String: Any])
        XCTAssertNotNil(obj["cells"])
        let g = MapCoverageGrid()
        XCTAssertTrue(try MapCoverageArchiveStore.loadGrid(g, cluesDirectory: dir, entry: entry))
        XCTAssertEqual(g.count, c.grid.count)

        // Legacy uncompressed archive: rename to .grid.json and point metadata at it.
        let legacy = gz.deletingPathExtension()
        try Data(out).write(to: legacy)
        try FileManager.default.removeItem(at: gz)
        let meta = MapCoverageArchiveStore.metaURL(cluesDirectory: dir, entry: entry)
        var m = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(contentsOf: meta)) as? [String: Any])
        m["gridFileName"] = legacy.lastPathComponent
        try JSONSerialization.data(withJSONObject: m).write(to: meta)
        let legacyEntry = try XCTUnwrap(c.listArchives(directory: dir).first)
        XCTAssertTrue(legacyEntry.gridFileName.hasSuffix(".grid.json"))
        let g2 = MapCoverageGrid()
        XCTAssertTrue(try MapCoverageArchiveStore.loadGrid(g2, cluesDirectory: dir, entry: legacyEntry))
        XCTAssertEqual(g2.count, c.grid.count)
        // Metadata still naming the .gz after the lifecycle wrote .gz, while only plain exists, also resolves.
        m["gridFileName"] = legacy.lastPathComponent + ".gz"
        try JSONSerialization.data(withJSONObject: m).write(to: meta)
        let e3 = try XCTUnwrap(c.listArchives(directory: dir).first)
        let g3 = MapCoverageGrid()
        XCTAssertTrue(try MapCoverageArchiveStore.loadGrid(g3, cluesDirectory: dir, entry: e3))
    }

    func testStage1GzipsUntouchedIncidentsSkippingActiveAndUnarchivesOnOpen() throws {
        let dir = tempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        _ = try makeIncident(dir, "OLD")
        _ = try makeIncident(dir, "ACTIVE")
        _ = try makeIncident(dir, "RECENT")
        let now: Int64 = 100 * day + 10_000_000_000
        for id in ["OLD", "ACTIVE"] { setIncidentMtime(dir, id, ms: now - 11 * day) }
        setIncidentMtime(dir, "RECENT", ms: now - 2 * day)
        let r = MapCoverageStorageLifecycle.run(directory: dir, activeIncidentID: "ACTIVE", archiveAfterDays: 10, deleteAfterDays: 50, nowMs: now)
        XCTAssertEqual(r.archivedIncidents, 1)
        XCTAssertFalse(exists(dir.appendingPathComponent("coverage-OLD.json")))
        XCTAssertTrue(exists(dir.appendingPathComponent("coverage-OLD.json.gz")))
        XCTAssertTrue(exists(dir.appendingPathComponent("coverage-ACTIVE.json")))
        XCTAssertTrue(exists(dir.appendingPathComponent("coverage-RECENT.json")))
        // Archive grid snapshots were gzipped too.
        let adir = dir.appendingPathComponent("coverage-archives/OLD")
        let names = try FileManager.default.contentsOfDirectory(atPath: adir.path)
        XCTAssertTrue(names.contains { $0.hasSuffix(".grid.json.gz") })
        XCTAssertFalse(names.contains { $0.hasSuffix(".grid.json") })
        let list = MapCoverageArchiveStore.list(cluesDirectory: dir, incidentID: "OLD")
        XCTAssertEqual(list.count, 1)
        let g = MapCoverageGrid()
        XCTAssertTrue(try MapCoverageArchiveStore.loadGrid(g, cluesDirectory: dir, entry: list[0]))
        XCTAssertGreaterThan(g.count, 0)

        // Opening the incident unarchives transparently and reloads the cells.
        let c = MapCoverageController(prefs: MemStore())
        try c.openIncident("OLD", directory: dir)
        XCTAssertGreaterThan(c.grid.count, 0)
        XCTAssertTrue(exists(dir.appendingPathComponent("coverage-OLD.json")))
        XCTAssertFalse(exists(dir.appendingPathComponent("coverage-OLD.json.gz")))
        XCTAssertFalse(c.hasUnarchivedChanges, "content comparison still sees the archived grid")
    }

    func testStage2DeletesLongArchivedIncidentsOnly() throws {
        let dir = tempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        for id in ["GONE", "KEEP", "ACTIVE"] { _ = try makeIncident(dir, id) }
        let t0: Int64 = 1_000 * day
        for id in ["GONE", "KEEP", "ACTIVE"] { setIncidentMtime(dir, id, ms: t0 - 11 * day) }
        MapCoverageStorageLifecycle.run(directory: dir, activeIncidentID: nil, archiveAfterDays: 10, deleteAfterDays: 50, nowMs: t0)
        for id in ["GONE", "KEEP", "ACTIVE"] { XCTAssertTrue(exists(dir.appendingPathComponent("coverage-\(id).json.gz"))) }
        // GONE and ACTIVE archived 51 days ago; KEEP only 20.
        setIncidentMtime(dir, "GONE", ms: t0 - 51 * day, gz: true)
        setIncidentMtime(dir, "ACTIVE", ms: t0 - 51 * day, gz: true)
        setIncidentMtime(dir, "KEEP", ms: t0 - 20 * day, gz: true)
        let r = MapCoverageStorageLifecycle.run(directory: dir, activeIncidentID: "ACTIVE", archiveAfterDays: 10, deleteAfterDays: 50, nowMs: t0)
        XCTAssertEqual(r.deletedIncidents, 1)
        XCTAssertFalse(exists(dir.appendingPathComponent("coverage-GONE.json.gz")))
        XCTAssertFalse(exists(dir.appendingPathComponent("coverage-archives/GONE")))
        XCTAssertTrue(exists(dir.appendingPathComponent("coverage-KEEP.json.gz")))
        XCTAssertTrue(exists(dir.appendingPathComponent("coverage-ACTIVE.json.gz")))
    }

    func testTotalCoverageBytes() throws {
        let dir = tempDir()
        defer { try? FileManager.default.removeItem(at: dir) }
        XCTAssertEqual(MapCoverageStorageLifecycle.totalCoverageBytes(directory: dir), 0)
        _ = try makeIncident(dir, "INC-B")
        try Data("unrelated".utf8).write(to: dir.appendingPathComponent("other.txt"))
        var expected: Int64 = 0
        let fm = FileManager.default
        for name in try fm.contentsOfDirectory(atPath: dir.path) where name.hasPrefix("coverage-") {
            let u = dir.appendingPathComponent(name)
            var isDir: ObjCBool = false
            fm.fileExists(atPath: u.path, isDirectory: &isDir)
            if isDir.boolValue {
                for case let f as URL in fm.enumerator(at: u, includingPropertiesForKeys: [.fileSizeKey])! {
                    expected += Int64((try? f.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0)
                }
            } else {
                expected += Int64((try fm.attributesOfItem(atPath: u.path)[.size] as? NSNumber)?.int64Value ?? 0)
            }
        }
        XCTAssertGreaterThan(expected, 0)
        XCTAssertEqual(MapCoverageStorageLifecycle.totalCoverageBytes(directory: dir), expected)
    }
}

final class MapCoverageMergeRestoreTests: XCTestCase {
    private func cell(_ ppf: [Double], peaks: [Double]? = nil) -> MapCoverageCell {
        var c = MapCoverageCell()
        c.bestPixelsPerFoot = ppf
        c.passPeaks = peaks
        return c
    }

    private func put(_ g: MapCoverageGrid, lat: Double, lon: Double, _ c: MapCoverageCell) -> (Int, Int) {
        g.setOriginIfNeeded(latitude: lat, longitude: lon)
        let (ix, iy) = g.cellIndex(latitude: lat, longitude: lon)
        g.putCell(ix: ix, iy: iy, c)
        return (ix, iy)
    }

    func testMergeSameOriginCombinesCellsDirectionsPassesAndTimes() {
        let a = MapCoverageGrid(), b = MapCoverageGrid()
        var ca = cell([1, 0, 0], peaks: [1, 3])
        ca.sectorMask = 0b0001
        let (ix, iy) = put(a, lat: 39, lon: -121, ca)
        var cb = cell([0, 2, 0], peaks: [2, 5])
        cb.sectorMask = 0b1000
        b.setOriginIfNeeded(latitude: 39, longitude: -121)
        b.putCell(ix: ix, iy: iy, cb)
        b.putCell(ix: ix + 3, iy: iy, cell([4, 0, 0], peaks: [4]))
        a.firstSampleTimeMs = 500; a.lastSampleTimeMs = 900
        b.firstSampleTimeMs = 100; b.lastSampleTimeMs = 700
        a.merge(from: b)
        XCTAssertEqual(a.count, 2)
        let m = try! XCTUnwrap(a.cell(ix: ix, iy: iy))
        XCTAssertEqual(m.bestPixelsPerFoot[0], 1)
        XCTAssertEqual(m.bestPixelsPerFoot[1], 2)
        XCTAssertEqual(m.sectorMask, 0b1001)
        XCTAssertEqual(m.passPeaks, [5, 3, 2, 1])
        XCTAssertEqual(a.firstSampleTimeMs, 100)
        XCTAssertEqual(a.lastSampleTimeMs, 900)
    }

    func testMergeCapsPassPeaksAtEight() {
        let a = MapCoverageGrid(), b = MapCoverageGrid()
        let (ix, iy) = put(a, lat: 39, lon: -121, cell([1, 0, 0], peaks: [9, 8, 7, 6, 5]))
        b.setOriginIfNeeded(latitude: 39, longitude: -121)
        b.putCell(ix: ix, iy: iy, cell([1, 0, 0], peaks: [10, 4, 3, 2, 1]))
        a.merge(from: b)
        XCTAssertEqual(a.cell(ix: ix, iy: iy)?.passPeaks, [10, 9, 8, 7, 6, 5, 4, 3])
    }

    func testMergeDifferentOriginProjectsCells() {
        let a = MapCoverageGrid()
        _ = put(a, lat: 39, lon: -121, cell([1, 0, 0], peaks: [1]))
        let b = MapCoverageGrid()
        // b's origin is about 1 km away, so its cell indices differ from a's for the same ground.
        b.setOriginIfNeeded(latitude: 39.009, longitude: -121.009)
        let (sameIx, sameIy) = b.cellIndex(latitude: 39, longitude: -121)
        b.putCell(ix: sameIx, iy: sameIy, cell([2, 0, 0], peaks: [2]))
        let (farIx, farIy) = b.cellIndex(latitude: 39.004, longitude: -121)
        b.putCell(ix: farIx, iy: farIy, cell([3, 0, 0], peaks: [3]))
        XCTAssertFalse(sameIx == 0 && sameIy == 0 && b.originLatitude == a.originLatitude)
        a.merge(from: b)
        // Grids with different origins are not aligned, so a projected cell may land on a neighbour: look within one cell.
        func near(_ ix: Int, _ iy: Int, _ v: Double) -> Bool {
            for dx in -1...1 { for dy in -1...1 where a.cell(ix: ix + dx, iy: iy + dy)?.bestPixelsPerFoot[0] == v { return true } }
            return false
        }
        XCTAssertEqual(a.count, 3)
        let (ax, ay) = a.cellIndex(latitude: 39, longitude: -121)
        XCTAssertTrue(near(ax, ay, 2), "same ground merged into a's cell")
        let (fx, fy) = a.cellIndex(latitude: 39.004, longitude: -121)
        XCTAssertTrue(near(fx, fy, 3), "other ground projected to its own cell")
        XCTAssertEqual(a.cell(ix: ax, iy: ay)?.bestPixelsPerFoot[0], 1, "a's own cell is unchanged")
        XCTAssertEqual(a.originLatitude, 39)
    }
}

private extension MapCoverageGrid {
    func setOriginForTest() {}
}
