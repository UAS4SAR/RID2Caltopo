import CBtrxBearing
import XCTest
@testable import R2CCore

/// SYNC_PPS (firmware 0x0114): the shared engine snaps the pod clock, and the
/// clock line plus the pps_ok log match Android.
final class BtrxPpsClockTests: XCTestCase {
    func testClockLineAndPhaseLog() {
        func stats(_ source: Int, _ err: Int) -> BtrxBearingStats {
            BtrxBearingStats(reportsIn: 0, entriesIn: 0, used: 0, gated: 0, noHeading: 0, noPosition: 0,
                             lateDropped: 0, ringDropped: 0, bucketsExpiredEarly: 0, ignored: 0, backlogHistory: 0,
                             steerTruncated: 0, extrasUnresolved: 0, provisionalMerges: 0, deskLostKnown: false,
                             deskLost: 0, deskLostSinceConnect: 0, podALost: 0, tilesInUse: 0, tilesTotal: 0,
                             fadeTotalS: 0, fadeShapeP: 0, podOffsetMs: 0, podOffsetErrMs: err, offsetSource: source,
                             podSession: 0, displayLagMs: 0, lag: [])
        }
        XCTAssertEqual(BtrxBearingText.clockLine(stats(3, 3)), "Pod clock: aircraft PPS, ±3 ms")
        XCTAssertEqual(BtrxBearingText.clockLine(stats(2, 20)), "Pod clock: TIME_PONG, ±20 ms")
        XCTAssertEqual(BtrxBearingText.clockLine(stats(1, -1)), "Pod clock: arrival minimum (no TIME_PONG yet)")
        XCTAssertEqual(BtrxBearingText.clockLine(stats(0, 0)), "Pod clock: not yet known")
        XCTAssertEqual(
            BtrxBearingText.ppsChangeLog(fromOk: false, toOk: true, ppsX10: 1234, t1Us: 1_000_000, t4Us: 1_020_000, source: "pps"),
            "BBCLOCK pps_ok=0->1 pps_x10=1234 phase_ms=123.4 host_subsec_ms=10.0 diff_ms=113.4 source=pps")
        XCTAssertEqual(
            BtrxBearingText.ppsChangeLog(fromOk: false, toOk: true, ppsX10: 1234, t1Us: 456_700, t4Us: 456_700, source: "pps"),
            "BBCLOCK pps_ok=0->1 pps_x10=1234 phase_ms=123.4 host_subsec_ms=456.7 diff_ms=-333.3 source=pps")
        XCTAssertEqual(
            BtrxBearingText.ppsChangeLog(fromOk: false, toOk: true, ppsX10: 1, t1Us: 4_989_600, t4Us: 5_009_600, source: "pps"),
            "BBCLOCK pps_ok=0->1 pps_x10=1 phase_ms=0.1 host_subsec_ms=999.6 diff_ms=0.5 source=pps")
        XCTAssertEqual(
            BtrxBearingText.ppsChangeLog(fromOk: false, toOk: true, ppsX10: 9999, t1Us: 4_990_600, t4Us: 5_010_600, source: "pps"),
            "BBCLOCK pps_ok=0->1 pps_x10=9999 phase_ms=999.9 host_subsec_ms=0.6 diff_ms=-0.7 source=pps")
    }

    func testEngineSelectsPpsOrFallsBack() {
        func run(_ t1: Int64, _ t2: UInt32, _ t3: UInt32, _ t4: Int64, _ ok: Bool, _ x10: UInt16) -> btrx_bearing_stats_t {
            var cfg = btrx_bearing_config_t()
            btrx_bearing_config_default(&cfg)
            var key = [UInt8](repeating: 3, count: 16)
            var h: OpaquePointer?
            XCTAssertEqual(btrx_bearing_create(&cfg, &key, &h), BTRX_BEARING_OK)
            defer { btrx_bearing_destroy(h) }
            XCTAssertEqual(btrx_bearing_push_time_sync_pps(h, t1, t2, t3, t4, ok, x10), BTRX_BEARING_OK)
            var published = false
            XCTAssertEqual(btrx_bearing_tick(h, t4 + 1_000, &published), BTRX_BEARING_OK)
            var st = btrx_bearing_stats_t()
            XCTAssertEqual(btrx_bearing_stats_copy(h, &st), BTRX_BEARING_OK)
            return st
        }
        let nearZero = run(4_989_400, 1000, 1000, 5_009_400, true, 1)
        XCTAssertEqual(nearZero.offset_source, 3)
        XCTAssertEqual(nearZero.pod_offset_err_ms, 3)
        XCTAssertEqual(nearZero.pod_offset_ms, 4000)
        let nearSecond = run(4_990_600, 1000, 1000, 5_010_600, true, 9999)
        XCTAssertEqual(nearSecond.offset_source, 3)
        XCTAssertEqual(nearSecond.pod_offset_ms, 3999)
        let zeros = run(2_000_000, 1520, 1520, 2_040_000, false, 0)
        XCTAssertEqual(zeros.offset_source, 2)
        XCTAssertEqual(zeros.pod_offset_err_ms, 20)
        XCTAssertEqual(zeros.pod_offset_ms, 500)
        let cleared = run(2_000_000, 1520, 1520, 2_040_000, false, 0)
        XCTAssertEqual(cleared.offset_source, 2)
        let wide = run(1_000_000, 0, 0, 1_900_000, true, 100)
        XCTAssertEqual(wide.offset_source, 2)
        XCTAssertEqual(wide.pod_offset_err_ms, 450)
        XCTAssertEqual(wide.pod_offset_ms, 1450)
        let over = run(1_000_000, 0, 0, 1_020_000, true, 10000)
        XCTAssertEqual(over.offset_source, 2)
        XCTAssertEqual(over.pod_offset_ms, 1010)

        var cfg = btrx_bearing_config_t()
        btrx_bearing_config_default(&cfg)
        var key = [UInt8](repeating: 4, count: 16)
        var h: OpaquePointer?
        XCTAssertEqual(btrx_bearing_create(&cfg, &key, &h), BTRX_BEARING_OK)
        defer { btrx_bearing_destroy(h) }
        XCTAssertEqual(btrx_bearing_push_time_sync_pps(
            h, Int64(4_989_400), UInt32(1000), UInt32(1000), Int64(5_009_400), true, UInt16(1)), BTRX_BEARING_OK)
        var published = false
        btrx_bearing_tick(h, 5_100_000, &published)
        XCTAssertEqual(btrx_bearing_push_time_sync(h, Int64(8_000_000), UInt32(4000), UInt32(4000), Int64(8_020_000)), BTRX_BEARING_OK)
        btrx_bearing_tick(h, 8_100_000, &published)
        var st = btrx_bearing_stats_t()
        XCTAssertEqual(btrx_bearing_stats_copy(h, &st), BTRX_BEARING_OK)
        XCTAssertEqual(st.offset_source, 2, "a pong with pps_ok clear leaves PPS")
    }

    func testLayerLogsPpsOkChanges() {
        final class Clock: @unchecked Sendable { var us: Int64 = 100_000_000 }
        let clock = Clock()
        var debug: [String] = []
        let layer = BtrxBearingLayer(monoUs: { clock.us }, wallMs: { 1_790_000_000_000 + clock.us / 1000 },
                                     debugLog: { debug.append($0) },
                                     incidentKey: { [UInt8](repeating: 7, count: 16) })
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(), trace: false, linkUp: true))
        func deliver(flags: UInt8, x10: Int, rttUs: Int64) -> (Int64, Int64) {
            var ping: (Int, UInt32)?
            var spins = 0
            while ping == nil && spins < 40 {
                clock.us += 1_000_000
                layer.tick { seq, t1 in ping = (seq, t1); return true }
                spins += 1
            }
            let (seq, t1) = ping!
            let t1Us = clock.us
            clock.us += rttUs
            var p = [UInt8](repeating: 0, count: 16)
            p[0] = UInt8(seq)
            p[1] = flags
            BtrxProtocol.putU32(&p, 2, t1)
            BtrxProtocol.putU32(&p, 6, t1)
            BtrxProtocol.putU32(&p, 10, t1)
            p[14] = UInt8(x10 & 0xFF)
            p[15] = UInt8((x10 >> 8) & 0xFF)
            let meta = BtrxRadioMeta(fromNode: 2, toNode: 1, rxRssi: -40, rxSnr: 8,
                                     arrivalMs: 1_790_000_000_000 + clock.us / 1000, backlog: false)
            layer.onFrame(BtrxProtocol.Frame(version: 1, type: BtrxProtocol.TIME_PONG, seq: 1, podId: 0, flags: 0, payload: p),
                          meta: meta, fromPairedPod: true, fromDeskPod: false)
            return (t1Us, clock.us)
        }
        _ = deliver(flags: 0, x10: 0, rttUs: 20_000)
        XCTAssertFalse(debug.contains { $0.hasPrefix("BBCLOCK pps_ok=") })
        let ok = deliver(flags: 1, x10: 1234, rttUs: 20_000)
        XCTAssertEqual(debug.last { $0.hasPrefix("BBCLOCK pps_ok=") } ?? "",
                       BtrxBearingText.ppsChangeLog(fromOk: false, toOk: true, ppsX10: 1234, t1Us: ok.0, t4Us: ok.1, source: "pps"))
        let n = debug.filter { $0.hasPrefix("BBCLOCK pps_ok=") }.count
        _ = deliver(flags: 1, x10: 2000, rttUs: 20_000)
        XCTAssertEqual(debug.filter { $0.hasPrefix("BBCLOCK pps_ok=") }.count, n)
        let cleared = deliver(flags: 0, x10: 0, rttUs: 20_000)
        XCTAssertEqual(debug.last { $0.hasPrefix("BBCLOCK pps_ok=") } ?? "",
                       BtrxBearingText.ppsChangeLog(fromOk: true, toOk: false, ppsX10: 0, t1Us: cleared.0, t4Us: cleared.1, source: "pong"))
        let wide = deliver(flags: 1, x10: 100, rttUs: 900_000)
        XCTAssertEqual(debug.last { $0.hasPrefix("BBCLOCK pps_ok=") } ?? "",
                       BtrxBearingText.ppsChangeLog(fromOk: false, toOk: true, ppsX10: 100, t1Us: wide.0, t4Us: wide.1, source: "pong"))
        _ = deliver(flags: 0, x10: 0, rttUs: 20_000)
        let over = deliver(flags: 1, x10: 10_000, rttUs: 20_000)
        XCTAssertEqual(debug.last { $0.hasPrefix("BBCLOCK pps_ok=") } ?? "",
                       BtrxBearingText.ppsChangeLog(fromOk: false, toOk: true, ppsX10: 10_000, t1Us: over.0, t4Us: over.1, source: "pong"))
        layer.stop()
    }
}
