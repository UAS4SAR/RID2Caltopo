import XCTest
import CBtrxBearing
@testable import R2CCore

/// Swift copy of Android's BtrxLaunchZoneTest.kt (Ken, Nov 23): strong sources near the takeoff
/// point are tagged on the ground and through the initial climb. The engine applies the tag and
/// does not mute. The numbers match btrx_bearing.h and test-fixtures/btrx/launch-zone.tsv.
final class BtrxLaunchZoneTests: XCTestCase {
    private static let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        .deletingLastPathComponent().deletingLastPathComponent()

    func testConstantsMatchEngineDefaultsAndFixture() throws {
        var c = btrx_bearing_config_t()
        btrx_bearing_config_default(&c)
        XCTAssertEqual(c.launch_rssi_dbm, Float(BTRX_BEARING_LAUNCH_RSSI_DBM))
        XCTAssertEqual(c.launch_radius_m, Float(BTRX_BEARING_LAUNCH_RADIUS_M))
        XCTAssertEqual(c.launch_zone_max_agl_m, Float(BTRX_BEARING_LAUNCH_ZONE_MAX_AGL_M))
        XCTAssertEqual(c.launch_window_s, Float(BTRX_BEARING_LAUNCH_WINDOW_S))
        XCTAssertEqual(c.launch_max_agl_m, 5)
        let engine = try String(contentsOf: Self.root.appendingPathComponent("apple/Sources/CBtrxBearing/btrx_bearing.c"), encoding: .utf8)
        XCTAssertFalse(engine.contains("launch_auto_mute"))
        let rows = try String(contentsOf: Self.root.appendingPathComponent("test-fixtures/btrx/launch-zone.tsv"), encoding: .utf8)
            .split(separator: "\n").map { $0.components(separatedBy: "\t") }.filter { $0[0] == "const" }
        var k: [String: Int] = [:]
        for r in rows { k[r[1]] = Int(r[2]) }
        XCTAssertEqual(k["rssi_dbm"], Int(BTRX_BEARING_LAUNCH_RSSI_DBM))
        XCTAssertEqual(k["radius_m"], Int(BTRX_BEARING_LAUNCH_RADIUS_M))
        XCTAssertEqual(k["zone_max_agl_m"], Int(BTRX_BEARING_LAUNCH_ZONE_MAX_AGL_M))
        XCTAssertEqual(k["window_s"], Int(BTRX_BEARING_LAUNCH_WINDOW_S))
    }
}
