import XCTest
import CBtrxBearing

final class BtrxRc37EngineTests: XCTestCase {
    func testParseSrcReportExample() {
        let payload = hex("0740e2010005fad87b00020000003412c3ba0832")
        var out = btrx_bearing_src_report_t()
        let st = payload.withUnsafeBytes { raw in
            btrx_bearing_parse_src_report(raw.bindMemory(to: UInt8.self).baseAddress, payload.count, &out)
        }
        XCTAssertEqual(st, BTRX_BEARING_OK)
        XCTAssertEqual(out.rseq, 7)
        XCTAssertEqual(out.t_ms, 123456)
        XCTAssertEqual(out.flags, 0x05)
        XCTAssertEqual(out.roll_x2, -6)
        XCTAssertEqual(out.pitch_x2, -40)
        XCTAssertEqual(out.yaw_x10, 123)
        XCTAssertEqual(out.att_age, 2)
        XCTAssertEqual(out.n, 1)
        XCTAssertEqual(out.rec.0.src_id, 0x1234)
        XCTAssertEqual(out.rec.0.rssi_port, -61)
        XCTAssertEqual(out.rec.0.rssi_stbd, -70)
        XCTAssertEqual(out.rec.0.age, 8)
        XCTAssertEqual(out.rec.0.n_port, 2)
        XCTAssertEqual(out.rec.0.n_stbd, 3)
    }

    func testAbiIs8() {
        XCTAssertEqual(btrx_bearing_abi_version(), 8)
    }

    func testSrcReportLengthsAndInconsistentCount() {
        var empty = btrx_bearing_src_report_t()
        let none = [UInt8](repeating: 0, count: 14)
        XCTAssertEqual(parse(none, &empty), BTRX_BEARING_OK)
        XCTAssertEqual(empty.n, 0)
        var full = btrx_bearing_src_report_t()
        XCTAssertEqual(parse(srcPayload(33), &full), BTRX_BEARING_OK)
        XCTAssertEqual(full.n, 33)
        var bad = btrx_bearing_src_report_t()
        XCTAssertEqual(parse(srcPayload(34), &bad), BTRX_BEARING_E_INVALID)
        XCTAssertEqual(parse(hex("0740e2010005fad87b00020000003412c3ba08"), &bad), BTRX_BEARING_E_INVALID)
        XCTAssertEqual(parse([UInt8](repeating: 0, count: 19), &bad), BTRX_BEARING_E_INVALID)
        var odd = btrx_bearing_src_report_t()
        let inconsistent = hex("0740e2010005fad87b00020000003412c3ba0830")
        XCTAssertEqual(parse(inconsistent, &odd), BTRX_BEARING_OK)
        XCTAssertEqual(odd.rec.0.rssi_port, -128)
        XCTAssertEqual(odd.rec.0.n_port, 0)
        XCTAssertEqual(odd.rec.0.rssi_stbd, -70)
        XCTAssertEqual(odd.rec.0.n_stbd, 3)
        var yaw = btrx_bearing_src_report_t()
        XCTAssertEqual(parse(hex("0740e2010005fad8ffff02000000341280ba0010"), &yaw), BTRX_BEARING_OK)
        XCTAssertEqual(yaw.yaw_x10, 0xFFFF)
        XCTAssertEqual(yaw.rec.0.rssi_port, -128)
        XCTAssertEqual(yaw.rec.0.n_port, 0)
    }

    func testReadingTimeClampsAtZeroJustAfterBoot() {
        XCTAssertEqual(btrx_bearing_src_time_ms(1000, 100), 0)
        XCTAssertEqual(btrx_bearing_src_time_ms(1000, 0), 1000)
        XCTAssertEqual(btrx_bearing_src_time_ms(1000, 100) + 500, 500)
        let h = makeEngine()
        defer { btrx_bearing_destroy(h) }
        var mac: [UInt8] = [1, 2, 3, 4, 5, 6]
        btrx_bearing_signal_map(h, 4, &mac, 0)
        var payload = header(tMs: 1000, flags: 0x01, pitchX2: 0, attAge: 0, n: 1)
        payload += record(src: 4, port: -40, stbd: -42, age: 100)
        var unmapped = [UInt16](repeating: 0, count: 2)
        var n = Int32(0)
        XCTAssertEqual(push(h, payload, arrival: 1_000_000, target: 4, unmapped: &unmapped, n: &n), BTRX_BEARING_OK)
        XCTAssertEqual(n, 0)
        pose(h, tUs: 500_000)
        tick(h, now: 15_000_000, times: 40)
        var stats = btrx_bearing_stats_t()
        btrx_bearing_stats_copy(h, &stats)
        XCTAssertEqual(stats.late_dropped, 0)
        XCTAssertGreaterThan(stats.reports_in, 0)
    }

    func testPushMapsWindowAndLeavesUnmapped() {
        let h = makeEngine()
        defer { btrx_bearing_destroy(h) }
        var mac = [UInt8](repeating: 0, count: 6)
        mac[0] = 1
        mac[5] = 0xA0
        XCTAssertEqual(btrx_bearing_signal_map(h, 1, &mac, 1), BTRX_BEARING_OK)
        var payload = header(tMs: 5_000, flags: 0x01, pitchX2: 0, attAge: 1, n: 1)
        payload += record(src: 1, port: -60, stbd: -62, age: 1)
        var unmapped = [UInt16](repeating: 0, count: 8)
        var n = Int32(0)
        let st = push(h, payload, arrival: 6_000_000, target: 1, unmapped: &unmapped, n: &n)
        XCTAssertEqual(st, BTRX_BEARING_OK)
        XCTAssertEqual(n, 0)
        pose(h, tUs: 5_500_000)
        tick(h, now: 20_000_000, times: 120)
        var stats = btrx_bearing_stats_t()
        XCTAssertEqual(btrx_bearing_stats_copy(h, &stats), BTRX_BEARING_OK)
        XCTAssertEqual(stats.reports_in, 1)
        XCTAssertEqual(stats.used, 1)
        XCTAssertEqual(stats.gated, 0)
        XCTAssertEqual(stats.late_dropped, 0)
        XCTAssertEqual(stats.no_position, 0)
        let snap = btrx_bearing_snapshot_acquire(h)
        XCTAssertNotNil(snap)
        if let snap, snap.pointee.source_count > 0 {
            XCTAssertTrue(snap.pointee.sources.0.latest_ray.valid)
            XCTAssertEqual(snap.pointee.sources.0.src_id, 1)
        } else {
            XCTFail("no source")
        }
    }

    func testUnmappedIdIsReturnedAndNotPushed() {
        let h = makeEngine()
        defer { btrx_bearing_destroy(h) }
        let payload = hex("0740e2010005fad87b00020000003412c3ba0832")
        var unmapped = [UInt16](repeating: 0, count: 4)
        var n = Int32(0)
        XCTAssertEqual(push(h, payload, arrival: 124_000_000, target: 0, unmapped: &unmapped, n: &n), BTRX_BEARING_OK)
        XCTAssertEqual(n, 1)
        XCTAssertEqual(unmapped[0], 0x1234)
        var stats = btrx_bearing_stats_t()
        btrx_bearing_stats_copy(h, &stats)
        XCTAssertEqual(stats.reports_in, 0)
    }

    func testRemapReplacesTheAddressKey() {
        let h = makeEngine()
        defer { btrx_bearing_destroy(h) }
        var a: [UInt8] = [1, 2, 3, 4, 5, 6]
        var b: [UInt8] = [9, 8, 7, 6, 5, 4]
        XCTAssertEqual(btrx_bearing_signal_map(h, 7, &a, 1), BTRX_BEARING_OK)
        let first = pushOne(h, src: 7, tMs: 5_000, arrival: 6_000_000)
        XCTAssertEqual(btrx_bearing_signal_map(h, 7, &b, 1), BTRX_BEARING_OK)
        let second = pushOne(h, src: 7, tMs: 8_000, arrival: 9_000_000)
        XCTAssertNotEqual(first, 0)
        XCTAssertNotEqual(first, second)
    }

    func testAge255IsPresenceWithoutARay() {
        let h = makeEngine()
        defer { btrx_bearing_destroy(h) }
        var mac: [UInt8] = [1, 2, 3, 4, 5, 6]
        btrx_bearing_signal_map(h, 3, &mac, 0)
        var payload = header(tMs: 10_000, flags: 0x01, pitchX2: 0, attAge: 1, n: 1)
        payload += record(src: 3, port: -50, stbd: -55, age: 255)
        var unmapped = [UInt16](repeating: 0, count: 2)
        var n = Int32(0)
        XCTAssertEqual(push(h, payload, arrival: 11_000_000, target: 3, unmapped: &unmapped, n: &n), BTRX_BEARING_OK)
        pose(h, tUs: 10_500_000)
        tick(h, now: 25_000_000, times: 30)
        var stats = btrx_bearing_stats_t()
        btrx_bearing_stats_copy(h, &stats)
        XCTAssertGreaterThan(stats.gated, 0, "reports \(stats.reports_in) nohead \(stats.no_heading) nopos \(stats.no_position) late \(stats.late_dropped)")
        let snap = btrx_bearing_snapshot_acquire(h)
        if let snap, snap.pointee.source_count > 0 {
            XCTAssertFalse(snap.pointee.sources.0.latest_ray.valid)
        }
    }

    func testPitchWeightAndGate() {
        let full = weight(pitchX2: 70)
        let half = weight(pitchX2: 110)
        let gated = weight(pitchX2: 112)
        XCTAssertGreaterThan(full, 0)
        XCTAssertEqual(half, full * 0.5, accuracy: full * 0.15)
        XCTAssertEqual(gated, 0, accuracy: 0.01)
    }

    func testThirtyThreeRecordsForTenSecondsDoesNotDrop() {
        let h = makeEngine()
        defer { btrx_bearing_destroy(h) }
        for i in 0..<33 {
            var mac = [UInt8](repeating: 0, count: 6)
            mac[0] = UInt8(i)
            mac[5] = 0xA0
            btrx_bearing_signal_map(h, UInt16(i + 1), &mac, 1)
        }
        var unmapped = [UInt16](repeating: 0, count: 40)
        var n = Int32(0)
        for sec in 0..<10 {
            var payload = header(tMs: UInt32(sec * 1000 + 5000), flags: 0x01, pitchX2: 0, attAge: 1, n: 33)
            for i in 0..<33 {
                payload += record(src: UInt16(i + 1), port: -60, stbd: -62, age: 1)
            }
            let st = push(h, payload, arrival: Int64(sec) * 1_000_000 + 6_000_000, target: 1, unmapped: &unmapped, n: &n)
            XCTAssertNotEqual(st, BTRX_BEARING_W_DROPPED)
            XCTAssertEqual(n, 0)
        }
        tick(h, now: 20_000_000, times: 120)
        var stats = btrx_bearing_stats_t()
        btrx_bearing_stats_copy(h, &stats)
        XCTAssertEqual(stats.ring_dropped, 0)
        XCTAssertEqual(stats.reports_in, 330)
    }

    private func weight(pitchX2: Int8) -> Float {
        let h = makeEngine()
        defer { btrx_bearing_destroy(h) }
        var mac: [UInt8] = [1, 2, 3, 4, 5, 6]
        btrx_bearing_signal_map(h, 1, &mac, 1)
        var payload = header(tMs: 20_000, flags: 0x01, pitchX2: pitchX2, attAge: 1, n: 1)
        payload += record(src: 1, port: -40, stbd: -42, age: 1)
        var unmapped = [UInt16](repeating: 0, count: 2)
        var n = Int32(0)
        _ = push(h, payload, arrival: 21_000_000, target: 1, unmapped: &unmapped, n: &n)
        pose(h, tUs: 20_500_000)
        tick(h, now: 34_000_000, times: 30)
        let snap = btrx_bearing_snapshot_acquire(h)
        if let snap, snap.pointee.source_count > 0 {
            return snap.pointee.sources.0.effective_reports
        }
        return 0
    }

    private func pushOne(_ h: OpaquePointer?, src: UInt16, tMs: UInt32, arrival: Int64) -> UInt64 {
        var payload = header(tMs: tMs, flags: 0x01, pitchX2: 0, attAge: 1, n: 1)
        payload += record(src: src, port: -50, stbd: -51, age: 1)
        var unmapped = [UInt16](repeating: 0, count: 2)
        var n = Int32(0)
        _ = push(h, payload, arrival: arrival, target: src, unmapped: &unmapped, n: &n)
        pose(h, tUs: arrival - 500_000)
        tick(h, now: arrival + 14_000_000, times: 30)
        let snap = btrx_bearing_snapshot_acquire(h)
        if let snap, snap.pointee.source_count > 0 { return snap.pointee.sources.0.key }
        return 0
    }

    private func makeEngine() -> OpaquePointer? {
        var cfg = btrx_bearing_config_t()
        btrx_bearing_config_default(&cfg)
        cfg.launch_auto_mute = false
        var key = [UInt8](repeating: 0x11, count: 16)
        var h: OpaquePointer?
        let st = btrx_bearing_create(&cfg, &key, &h)
        XCTAssertEqual(st, BTRX_BEARING_OK)
        return h
    }

    private func push(_ h: OpaquePointer?, _ payload: [UInt8], arrival: Int64, target: UInt16, unmapped: inout [UInt16], n: inout Int32) -> btrx_bearing_status_t {
        var local = unmapped
        var count = n
        let cap = Int32(local.count)
        let st: btrx_bearing_status_t = payload.withUnsafeBytes { raw in
            local.withUnsafeMutableBufferPointer { buf in
                btrx_bearing_push_src_report(
                    h, raw.bindMemory(to: UInt8.self).baseAddress, payload.count,
                    arrival, arrival, false, target,
                    buf.baseAddress, cap, &count)
            }
        }
        unmapped = local
        n = count
        return st
    }

    private func sync(_ h: OpaquePointer?, podMs: Int64) {
        let us = podMs * 1000
        btrx_bearing_push_time_sync(h, us, UInt32(podMs), UInt32(podMs), us)
    }

    private func pose(_ h: OpaquePointer?, tUs: Int64) {
        var p = btrx_bearing_pose_t()
        p.t_us = tUs
        p.push_us = tUs
        p.mask = UInt32(BTRX_BEARING_POSE_POSITION | BTRX_BEARING_POSE_AGL | BTRX_BEARING_POSE_YAW)
        p.lat_deg = 39
        p.lon_deg = -121
        p.agl_m = 30
        p.yaw_true_deg = 12
        btrx_bearing_push_pose(h, &p)
    }

    private func tick(_ h: OpaquePointer?, now: Int64, times: Int) {
        var published = false
        for i in 0..<times {
            btrx_bearing_tick(h, now + Int64(i) * 1000, &published)
        }
    }

    private func header(tMs: UInt32, flags: UInt8, pitchX2: Int8, attAge: UInt8, n: Int) -> [UInt8] {
        var p = [UInt8](repeating: 0, count: 14)
        p[0] = 1
        p[1] = UInt8(tMs & 0xFF)
        p[2] = UInt8((tMs >> 8) & 0xFF)
        p[3] = UInt8((tMs >> 16) & 0xFF)
        p[4] = UInt8((tMs >> 24) & 0xFF)
        p[5] = flags
        p[7] = UInt8(bitPattern: pitchX2)
        p[8] = 0xFF
        p[9] = 0xFF
        p[10] = attAge
        return p
    }

    private func record(src: UInt16, port: Int8, stbd: Int8, age: UInt8, counts: UInt8? = nil) -> [UInt8] {
        let np: UInt8 = port == -128 ? 0 : 1
        let ns: UInt8 = stbd == -128 ? 0 : 1
        let c = counts ?? (np | (ns << 4))
        return [UInt8(src & 0xFF), UInt8(src >> 8), UInt8(bitPattern: port), UInt8(bitPattern: stbd), age, c]
    }

    private func parse(_ payload: [UInt8], _ out: inout btrx_bearing_src_report_t) -> btrx_bearing_status_t {
        payload.withUnsafeBytes { raw in
            btrx_bearing_parse_src_report(raw.bindMemory(to: UInt8.self).baseAddress, payload.count, &out)
        }
    }

    private func srcPayload(_ n: Int) -> [UInt8] {
        var p = header(tMs: 1_000, flags: 0, pitchX2: 0, attAge: 0, n: n)
        for i in 0..<n {
            p += record(src: UInt16(i + 1), port: -128, stbd: -128, age: 0, counts: 0)
        }
        return p
    }

    private func hex(_ s: String) -> [UInt8] {
        var out: [UInt8] = []
        var i = s.startIndex
        while i < s.endIndex {
            let j = s.index(i, offsetBy: 2)
            out.append(UInt8(s[i..<j], radix: 16)!)
            i = j
        }
        return out
    }
}
