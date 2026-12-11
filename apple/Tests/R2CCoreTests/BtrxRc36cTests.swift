import XCTest
@testable import R2CCore

/// RC-36c: mute cap wording, DETECT2 sample time, extras joined by src_id, TIME_PONG debug lines.
final class BtrxRc36cTests: XCTestCase {
    /// 32 mutes at build_hash >= 0x0110, 8 below and when unknown.
    func testMuteLimit32AtBuildHashAtLeast0x0110() {
        XCTAssertEqual(BtrxPodMuteSync.muteLimit(buildHash: nil), 8)
        XCTAssertEqual(BtrxPodMuteSync.muteLimit(buildHash: 0x010F), 8)
        XCTAssertEqual(BtrxPodMuteSync.muteLimit(buildHash: BtrxPodMuteSync.MUTE32_FIRST_BUILD /* 0x0110 */), 32)
        XCTAssertEqual(BtrxPodMuteSync.muteLimit(buildHash: 0x0111), 32)
        XCTAssertEqual(BtrxDeskPodModel.BTRX_FILTER_MAX, 32)
        XCTAssertEqual(BtrxDeskPodModel.filterListMax, BtrxDeskPodModel.BTRX_FILTER_MAX)
    }

    func testDetect2SampleTimeUsesOffsetOrFallback1250() {
        let pong = BtrxDetect2Rays.sampleHostUs(arrivalHostUs: 90_000_000, ageMs: 100, windowEndMs: 50_000,
                                                offsetSource: 2, podOffsetUs: 5_000_000)
        XCTAssertEqual(pong, 50_000 * 1_000 + 5_000_000 - 100 * 1_000)
        XCTAssertNotEqual(pong, 90_000_000 - BtrxDetect2Rays.DETECT2_FALLBACK_LATENCY_MS * 1_000 - 100 * 1_000)
        let arrivalMin = BtrxDetect2Rays.sampleHostUs(arrivalHostUs: 90_000_000, ageMs: 100, windowEndMs: 50_000,
                                                      offsetSource: 1, podOffsetUs: 5_000_000)
        XCTAssertEqual(arrivalMin, pong)
        let none = BtrxDetect2Rays.sampleHostUs(arrivalHostUs: 80_000_000, ageMs: 250, windowEndMs: 50_000,
                                                offsetSource: 0, podOffsetUs: 5_000_000)
        XCTAssertEqual(none, 80_000_000 - 1_250 * 1_000 - 250 * 1_000)
        XCTAssertEqual(BtrxDetect2Rays.uncertaintyMs(offsetSource: 2, podOffsetErrMs: 200), 400)
        XCTAssertEqual(BtrxDetect2Rays.uncertaintyMs(offsetSource: 1, podOffsetErrMs: -1), 2_000)
        XCTAssertEqual(BtrxDetect2Rays.uncertaintyMs(offsetSource: 0, podOffsetErrMs: 0), BtrxDetect2Rays.DETECT2_FALLBACK_UNCERTAIN_MS)
    }

    func testPpsSourceUsesPodOffsetWithThreeMillisecondFloor() {
        let arrival: Int64 = 90_000_000
        let age = 100
        let window: UInt32 = 50_000
        let offsetUs: Int64 = 5_000_000
        let pps = BtrxDetect2Rays.sampleHostUs(arrivalHostUs: arrival, ageMs: age, windowEndMs: window,
                                               offsetSource: 3, podOffsetUs: offsetUs)
        let pong = BtrxDetect2Rays.sampleHostUs(arrivalHostUs: arrival, ageMs: age, windowEndMs: window,
                                                offsetSource: 2, podOffsetUs: offsetUs)
        XCTAssertEqual(pps, Int64(window) * 1_000 + offsetUs - Int64(age) * 1_000)
        XCTAssertEqual(pps, pong)
        XCTAssertNotEqual(pps, arrival - BtrxDetect2Rays.DETECT2_FALLBACK_LATENCY_MS * 1_000 - Int64(age) * 1_000)
        XCTAssertEqual(BtrxDetect2Rays.uncertaintyMs(offsetSource: 3, podOffsetErrMs: 1), BtrxDetect2Rays.PPS_UNCERTAIN_FLOOR_MS)
        XCTAssertEqual(BtrxDetect2Rays.uncertaintyMs(offsetSource: 3, podOffsetErrMs: 12), 12)
    }

    func testFourSecondLagUsesWindowEndWhenTheClockIsTightAndSkipsASlewWithoutOne() {
        let window: UInt32 = 50_000
        let age = 100
        let offsetUs: Int64 = 5_000_000
        let sample = BtrxDetect2Rays.sampleHostUs(arrivalHostUs: 0, ageMs: age, windowEndMs: window,
                                                  offsetSource: 2, podOffsetUs: offsetUs)
        let sampleMs = sample / 1_000
        let arrivalMs = sampleMs + 4_000
        let wrongMs = arrivalMs - BtrxDetect2Rays.DETECT2_FALLBACK_LATENCY_MS - Int64(age)
        func rec() -> BtrxDetect2Rays.Record {
            BtrxDetect2Rays.Record(srcId: 9, rssiPort: -60, rssiStbd: -55, hitsPort: 3, hitsStbd: 3,
                                   ageMs: age, spanDs: 5, windowEndMs: window)
        }
        let truePose = BtrxDetect2Rays.Pose(tMs: sampleMs, lat: 37, lon: -122, yawDeg: 10)
        let decoy = BtrxDetect2Rays.Pose(tMs: wrongMs, lat: 10, lon: -122, yawDeg: 10)
        let hit = BtrxDetect2Rays.collect(scan: true, gated: false, imuOk: true, imuMissing: false, rollX2: 0,
                                          records: [rec()], arrivalMs: arrivalMs, poses: [truePose, decoy], excludedSrc: [],
                                          offsetSource: 2, podOffsetUs: offsetUs, podOffsetErrMs: 200).first
        XCTAssertEqual(hit?.obs.lat, 37, "tight TIME_PONG finds the pose at window_end, not at arrival")
        XCTAssertEqual(hit?.sampleHostUs, sample)

        let fallbackMs = arrivalMs - BtrxDetect2Rays.DETECT2_FALLBACK_LATENCY_MS - Int64(age)
        let steadyTrue = BtrxDetect2Rays.Pose(tMs: fallbackMs, lat: 37, lon: -122, yawDeg: 0)
        let steadyFar = BtrxDetect2Rays.Pose(tMs: fallbackMs - 4_000, lat: 37, lon: -122, yawDeg: 8)
        let steady = BtrxDetect2Rays.collect(scan: true, gated: false, imuOk: true, imuMissing: false, rollX2: 0,
                                             records: [rec()], arrivalMs: arrivalMs, poses: [steadyTrue, steadyFar], excludedSrc: [])
        let tightPose = BtrxDetect2Rays.Pose(tMs: sampleMs, lat: 37, lon: -122, yawDeg: 0)
        let tight = BtrxDetect2Rays.collect(scan: true, gated: false, imuOk: true, imuMissing: false, rollX2: 0,
                                            records: [rec()], arrivalMs: arrivalMs, poses: [tightPose], excludedSrc: [],
                                            offsetSource: 2, podOffsetUs: offsetUs, podOffsetErrMs: 200)
        XCTAssertEqual(steady.count, 1, "steady heading across the fallback uncertainty is kept")
        XCTAssertEqual(steady[0].sampleHostUs, fallbackMs * 1_000)
        XCTAssertGreaterThan(steady[0].obs.sigmaDeg, tight[0].obs.sigmaDeg, "no-offset sigma is inflated")

        var slew: [BtrxDetect2Rays.Pose] = [BtrxDetect2Rays.Pose(tMs: fallbackMs, lat: 37, lon: -122, yawDeg: 0)]
        for k in -4...4 where k != 0 {
            let t = fallbackMs + Int64(k) * 1_000
            slew.append(BtrxDetect2Rays.Pose(tMs: t, lat: 37, lon: -122, yawDeg: Double(k) * 30))
        }
        let slewed = BtrxDetect2Rays.collect(scan: true, gated: false, imuOk: true, imuMissing: false, rollX2: 0,
                                             records: [BtrxDetect2Rays.Record(srcId: 9, rssiPort: -60, rssiStbd: -55, hitsPort: 3, hitsStbd: 3,
                                                                              ageMs: age, spanDs: 1, windowEndMs: window)],
                                             arrivalMs: arrivalMs, poses: slew, excludedSrc: [])
        XCTAssertTrue(slewed.isEmpty, "30 deg/s across the fallback uncertainty is skipped")

        let spun = [
            BtrxDetect2Rays.Pose(tMs: sampleMs, lat: 37, lon: -122, yawDeg: 0),
            BtrxDetect2Rays.Pose(tMs: sampleMs, lat: 37, lon: -122, yawDeg: 20),
        ]
        let dropped = BtrxDetect2Rays.collect(scan: true, gated: false, imuOk: true, imuMissing: false, rollX2: 0,
                                              records: [rec()], arrivalMs: arrivalMs, poses: spun, excludedSrc: [],
                                              offsetSource: 2, podOffsetUs: offsetUs, podOffsetErrMs: 200)
        XCTAssertTrue(dropped.isEmpty, "yaw span over the DETECT2 span still drops a slew above 15 degrees")
    }

    func testSteerExtraAndDetect2ShareOneEllipseBySrcId() {
        let mac: [UInt8] = [0x11, 0x22, 0x33, 0x44, 0x55, 0x66]
        let src = BtrxDetect2Fields.podSrcId(macLsbFirst: mac, addrType: 1)
        XCTAssertEqual(src, BtrxDetect2Fields.podSrcId(macLsbFirst: mac, addrType: 1))
        func at(_ east: Double, _ north: Double, _ bearing: Double, detect2: Bool) -> BtrxRayFit.Obs {
            let lat0 = 37.0
            let lon0 = -122.0
            return BtrxRayFit.Obs(lat: lat0 + north / 111_320,
                                 lon: lon0 + east / (111_320 * cos(lat0 * .pi / 180)),
                                 bearingDeg: bearing, sigmaDeg: detect2 ? 25 : 1,
                                 rayCount: detect2 ? 0.5 : 1, detect2: detect2)
        }
        let steer = [at(0, 0, 0, detect2: false), at(80, 0, 90, detect2: false)]
        let detect2 = [at(80, 80, 180, detect2: true), at(0, 80, 270, detect2: true)]
        XCTAssertNil(BtrxRayFit.fit(steer))
        XCTAssertNil(BtrxRayFit.fit(detect2))
        var book: [Int: [BtrxRayFit.Obs]] = [:]
        BtrxEllipseBook.add(&book, srcId: 0, steer[0])
        XCTAssertTrue(book.isEmpty, "a missing or zero address is not an ellipse key")
        for obs in steer { BtrxEllipseBook.add(&book, srcId: src, obs) }
        let hashed = BtrxDetect2Fields.podSrcId(macLsbFirst: mac, addrType: 1)
        for obs in detect2 { BtrxEllipseBook.add(&book, srcId: hashed, obs) }
        XCTAssertEqual(Array(book.keys), [src])
        let ellipse = BtrxRayFit.fit(book[src] ?? [])
        XCTAssertNotNil(ellipse, "STEER extra and DETECT2 with the same src_id make one provisional ellipse")
        XCTAssertEqual(ellipse?.d2, 2)
    }

    func testTimePongDebugAcceptsAMatchAndIgnoresAnUnknownSeq() {
        final class Clock: @unchecked Sendable { var us: Int64 = 100_000_000 }
        let clock = Clock()
        var debug: [String] = []
        let layer = BtrxBearingLayer(monoUs: { clock.us }, wallMs: { 1_790_000_000_000 + clock.us / 1000 },
                                     debugLog: { debug.append($0) },
                                     incidentKey: { [UInt8](repeating: 7, count: 16) })
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(), trace: false, linkUp: true))
        var ping: (Int, UInt32)?
        layer.tick { seq, t1 in ping = (seq, t1); return true }
        let (seq, t1) = ping!
        func pong(_ pingSeq: Int, _ t1Ms: UInt32) -> BtrxProtocol.Frame {
            var p = [UInt8](repeating: 0, count: 16)
            p[0] = UInt8(pingSeq)
            BtrxProtocol.putU32(&p, 2, t1Ms)
            let pod = t1Ms + 10
            BtrxProtocol.putU32(&p, 6, pod)
            BtrxProtocol.putU32(&p, 10, pod)
            return BtrxProtocol.Frame(version: 1, type: BtrxProtocol.TIME_PONG, seq: 1, podId: 0, flags: 0, payload: p)
        }
        let meta = BtrxRadioMeta(fromNode: 2, toNode: 1, rxRssi: -40, rxSnr: 8,
                                 arrivalMs: 1_790_000_000_000 + clock.us / 1000, backlog: false)
        layer.onFrame(pong(seq, t1), meta: meta, fromPairedPod: true, fromDeskPod: false)
        XCTAssertTrue(debug.contains { $0.contains("BBCLOCK src=pong") && !$0.contains("ignored") }, debug.joined(separator: "\n"))
        XCTAssertTrue(BtrxClient.alwaysLogged.contains(BtrxProtocol.TIME_PONG))
        XCTAssertTrue(BtrxClient.alwaysLogged.contains(BtrxProtocol.TIME_PING))
        debug.removeAll()
        layer.onFrame(pong((seq + 3) & 0xFF, t1), meta: meta, fromPairedPod: true, fromDeskPod: false)
        XCTAssertTrue(debug.contains { $0.contains("BBCLOCK src=pong ignored") && $0.contains("reason=unknown_seq") }, debug.joined(separator: "\n"))
        layer.stop()
    }
}
