import XCTest
import zlib
@testable import R2CCore

final class MapCoverageGeoTiffCullTests: XCTestCase {
    let settings = MapCoverageSettings(enabled: true, bidirectional: false)

    func grid(_ cells: [(Int, Int, Double)]) -> MapCoverageGrid {
        let g = MapCoverageGrid()
        g.setOriginIfNeeded(latitude: 39, longitude: -121)
        for (ix, iy, ppf) in cells {
            g.observe(ix: ix, iy: iy, sensor: .wide, pixelsPerFoot: ppf, headingDegrees: 0, sensorPackage: "M4T", pilot: "P", drone: "D", timeMs: 0, dwellMs: 2000, unknownInterval: false)
        }
        return g
    }

    func u32(_ d: Data, _ o: Int) -> Int { d.withUnsafeBytes { Int($0.loadUnaligned(fromByteOffset: o, as: UInt32.self).littleEndian) } }
    func u16(_ d: Data, _ o: Int) -> Int { d.withUnsafeBytes { Int($0.loadUnaligned(fromByteOffset: o, as: UInt16.self).littleEndian) } }

    func pixels(_ d: Data) -> [UInt8] {
        let ifd = u32(d, 4)
        let n = u16(d, ifd)
        var offs: [Int] = [], counts: [Int] = []
        for i in 0..<n {
            let p = ifd + 2 + i * 12
            let id = u16(d, p), cnt = u32(d, p + 4), vo = u32(d, p + 8)
            func arr() -> [Int] { cnt == 1 ? [vo] : (0..<cnt).map { u32(d, vo + 4 * $0) } }
            if id == 273 { offs = arr() }
            if id == 279 { counts = arr() }
        }
        var out: [UInt8] = []
        for i in offs.indices {
            var cap = 64 * 1024 * 1024
            var buf = [UInt8](repeating: 0, count: cap)
            let src = d.subdata(in: offs[i]..<(offs[i] + counts[i]))
            let rc = buf.withUnsafeMutableBytes { dst in src.withUnsafeBytes { s in uncompress(dst.bindMemory(to: UInt8.self).baseAddress!, &cap, s.bindMemory(to: UInt8.self).baseAddress!, UInt(src.count)) } }
            XCTAssertEqual(rc, Z_OK)
            out += buf[0..<cap]
        }
        return out
    }
    func painted(_ px: [UInt8]) -> Int { stride(from: 3, to: px.count, by: 4).filter { px[$0] > 0 }.count }

    func testSubThresholdCellsAreCulledAndBoundsTightenToGreenCells() throws {
        let greenOnly = grid([(0, 0, 12)])
        let mixed = grid([(0, 0, 12), (40, 0, 9), (-40, 5, 4), (0, 40, 6)])
        XCTAssertLessThan(MapCoverageGeoTiff.cellColorRatio(mixed.cell(ix: 40, iy: 0)!, settings: settings)!, 1.0)
        XCTAssertGreaterThanOrEqual(MapCoverageGeoTiff.cellColorRatio(mixed.cell(ix: 0, iy: 0)!, settings: settings)!, 1.0)
        let a = try MapCoverageGeoTiff.encode(grid: greenOnly, settings: settings)
        let b = try MapCoverageGeoTiff.encode(grid: mixed, settings: settings)
        XCTAssertEqual(a.width, b.width); XCTAssertEqual(a.height, b.height)
        XCTAssertEqual(a.minMercX, b.minMercX, accuracy: 1e-6); XCTAssertEqual(a.maxMercX, b.maxMercX, accuracy: 1e-6)
        XCTAssertEqual(a.minMercY, b.minMercY, accuracy: 1e-6); XCTAssertEqual(a.maxMercY, b.maxMercY, accuracy: 1e-6)
        XCTAssertEqual(pixels(a.data), pixels(b.data))
        XCTAssertGreaterThan(painted(pixels(b.data)), 0)
    }

    func testSubThresholdOnlyGridEncodesFullyTransparentAndArchivesWithoutError() throws {
        let g = grid([(0, 0, 4), (3, 0, 6), (0, 3, 9)])
        for c in g.snapshotCells() { XCTAssertLessThan(MapCoverageGeoTiff.cellColorRatio(c.2, settings: settings)!, 1.0) }
        let e = try MapCoverageGeoTiff.encode(grid: g, settings: settings)
        XCTAssertEqual(painted(pixels(e.data)), 0)
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("cull-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let entry = try MapCoverageArchiveStore.archive(grid: g, settings: settings, cluesDirectory: dir, incidentID: "inc", droneDesignator: "D", startTimeMs: 1_000, endTimeMs: 2_000, archivedAtMs: 3_000)
        XCTAssertTrue(FileManager.default.fileExists(atPath: MapCoverageArchiveStore.geoTiffURL(cluesDirectory: dir, entry: entry).path))
        let restored = MapCoverageGrid()
        XCTAssertTrue(try MapCoverageArchiveStore.loadGrid(restored, cluesDirectory: dir, entry: entry))
        XCTAssertEqual(restored.count, 3)
    }

    func testLiveOverlayAndLegendKeepFullColorRamp() throws {
        let g = grid([(0, 0, 4)])
        let rgba = MapCoverageGeoTiff.cellRgbaBytes(g.cell(ix: 0, iy: 0)!, settings: settings)!
        XCTAssertTrue(rgba.3 > 0 && rgba.0 > rgba.1, "cell shading keeps red/orange/yellow")
        let live = MapCoverageColor.rgba(pixelsPerFoot: 0.3, required: 1)
        XCTAssertTrue(live.a > 0 && live.r > live.g)
        let legend = MapCoverageLegendInfo.build(deviceName: "iPad", droneDesignator: "D", drones: ["D"], pilots: ["P"],
                                                 startTimeMs: 1_000, endTimeMs: 2_000, cellSizeMeters: g.cellSizeMeters,
                                                 grid: g, settings: settings, sensorMode: .visual)
        XCTAssertEqual(Array(MapCoverageLegend.swatches.map { $0.1 }.prefix(4)), ["<50%", "50-75%", "75-100%", ">=100%"])
        let withLegend = try MapCoverageGeoTiff.encode(grid: g, settings: settings, legend: legend)
        XCTAssertGreaterThan(withLegend.height, try MapCoverageGeoTiff.encode(grid: g, settings: settings).height, "legend card composed")
    }
}
