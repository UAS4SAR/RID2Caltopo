import XCTest
@testable import R2CCore

final class MapCoveragePublishBothTests: XCTestCase {
    private func controller(_ id: String) throws -> (MapCoverageController, URL) {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("covboth-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let store = MemoryCoverageSettingsStore()
        store.s = MapCoverageSettings(enabled: true)
        store.explicit = true
        let c = MapCoverageController(prefs: store)
        c.setSEIAvailable(true)
        try c.openIncident(id, directory: dir)
        return (c, dir)
    }

    private func sample(lat: Double, t: Int64, sensor: MapCoverageSensor) -> MapCoverageSample {
        MapCoverageSample(latitude: lat, longitude: -121.0, aglMeters: 60, headingDegrees: 0, pitchDegrees: -45,
                          horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: sensor,
                          sensorPackage: "M4T", hasSEI: true, pilot: "KJT", drone: "M4TD", timeMs: t)
    }

    func testSummaryReportsBothSuccessAndPartialFailures() {
        XCTAssertEqual(MapCoveragePublisher.publishBothSummary([.visual: nil, .ir: nil]), "Published Visual and IR to CalTopo")
        XCTAssertEqual(MapCoveragePublisher.publishBothSummary([.visual: nil, .ir: "Publish failed (HTTP 500)"]),
                       "Published Visual to CalTopo. IR failed: Publish failed (HTTP 500)")
        XCTAssertEqual(MapCoveragePublisher.publishBothSummary([.visual: "No coverage cells to publish.", .ir: nil]),
                       "Published IR to CalTopo. Visual failed: No coverage cells to publish.")
        XCTAssertEqual(MapCoveragePublisher.publishBothSummary([.visual: "a", .ir: "b"]), "Visual failed: a. IR failed: b")
    }

    func testPreparingOneModeDoesNotChangeDisplayedModeAndUsesThatModesGrid() throws {
        let (c, dir) = try controller("INC-B")
        _ = onSampleWithDwell(c, sample(lat: 39.0, t: 1_000_000, sensor: .wide))
        _ = onSampleWithDwell(c, sample(lat: 39.01, t: 1_001_000, sensor: .ir))
        XCTAssertGreaterThan(c.cellCount(for: .visual), 0)
        XCTAssertGreaterThan(c.cellCount(for: .ir), 0)
        c.selectMode(.visual)
        let ir = try c.preparePublish(directory: dir, mode: .ir, nowMs: 1_100_000)
        XCTAssertEqual(c.selectedMode, .visual)
        let visual = try c.preparePublish(directory: dir, mode: .visual, nowMs: 1_100_001)
        XCTAssertEqual(c.selectedMode, .visual)
        XCTAssertNotEqual(ir.archiveId, visual.archiveId)
        XCTAssertTrue(FileManager.default.fileExists(atPath: ir.geoTiffURL.path))
        XCTAssertTrue(FileManager.default.fileExists(atPath: visual.geoTiffURL.path))
        let archives = c.listArchives(directory: dir)
        XCTAssertEqual(MapCoverageArchiveStore.sensorMode(of: archives.first { $0.archiveId == ir.archiveId }!, cluesDirectory: dir), .ir)
        XCTAssertEqual(MapCoverageArchiveStore.sensorMode(of: archives.first { $0.archiveId == visual.archiveId }!, cluesDirectory: dir), .visual)
    }

    func testButtonLabelsAndBothAvailability() throws {
        let (c, _) = try controller("INC-C")
        _ = onSampleWithDwell(c, sample(lat: 39.0, t: 1_000_000, sensor: .wide))
        XCTAssertFalse(CoverageSensorMode.allCases.allSatisfy { c.cellCount(for: $0) > 0 })
        XCTAssertEqual("Publish \(c.selectedMode.displayName) to CalTopo", "Publish Visual to CalTopo")
        c.selectMode(.ir)
        XCTAssertEqual("Publish \(c.selectedMode.displayName) to CalTopo", "Publish IR to CalTopo")
        XCTAssertEqual("Remove \(c.selectedMode.displayName) from CalTopo", "Remove IR from CalTopo")
    }
}
