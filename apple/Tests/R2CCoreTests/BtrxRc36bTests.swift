import XCTest
@testable import R2CCore

/// RC-36b: DETECT2 rays, own-aircraft op 3, and the first-link POD_KEYS reorderings.
final class BtrxRc36bTests: XCTestCase {
    func testDetect2OnlyEllipseShrinksAndSteerIsTighter() {
        func at(_ east: Double, _ north: Double, _ bearing: Double, sigma: Double, detect2: Bool) -> BtrxRayFit.Obs {
            let lat0 = 37.0
            let lon0 = -122.0
            return BtrxRayFit.Obs(lat: lat0 + north / 111_320,
                                 lon: lon0 + east / (111_320 * cos(lat0 * .pi / 180)),
                                 bearingDeg: bearing, sigmaDeg: sigma, rayCount: detect2 ? 0.5 : 1, detect2: detect2)
        }
        func arc(_ count: Int, sigma: Double, detect2: Bool) -> [BtrxRayFit.Obs] {
            (0..<count).map { i in
                let step = 30.0
                let phi = Double(i) * step * .pi / 180
                return at(160 * sin(phi), 160 * cos(phi), Double(i) * step + 180, sigma: sigma, detect2: detect2)
            }
        }
        let ray = BtrxRayFit.steerRay(rssiPort: -60, rssiStbd: -60, hitsPort: 4, hitsStbd: 4, rollDeg: 0, yawDeg: 90)
        let centre = try! XCTUnwrap(ray).centreTrueDeg
        XCTAssertLessThan(abs(BtrxRayFit.wrap180(centre - 90)), 20, "equal RSSI looks along the nose")
        let sigma = BtrxRayFit.detect2SigmaDeg(ray!.halfWidthDeg)
        XCTAssertGreaterThanOrEqual(sigma, 25)

        XCTAssertNil(BtrxRayFit.fit(Array(arc(6, sigma: sigma, detect2: true).prefix(4))), "4 × 0.5 is under 3 rays")
        let first = try! XCTUnwrap(BtrxRayFit.fit(arc(6, sigma: sigma, detect2: true)))
        let tighter = try! XCTUnwrap(BtrxRayFit.fit(arc(12, sigma: sigma, detect2: true)))
        XCTAssertGreaterThan(first.majorM, tighter.majorM)
        XCTAssertEqual(first.d2, 6)
        let steer = try! XCTUnwrap(BtrxRayFit.fit(arc(6, sigma: 1, detect2: false)))
        XCTAssertLessThan(steer.majorM, first.majorM)
        XCTAssertEqual(BtrxRayFit.logLine(src: 7, rays: 6, spread: 150, major: 80, minor: 40, kind: "prov", d2: 6, lat: 37.25, lon: -122.5),
                       "BBELL src=7 rays=6 spread=150 maj2s=80 min2s=40 kind=prov d2=6 ctr=<redacted>")
    }

    func testDetect2SkipsGatedMissingPatchYawSwingNoPoseIgnoreAndOwn() {
        let pose = BtrxDetect2Rays.Pose(tMs: 10_000, lat: 37, lon: -122, yawDeg: 10)
        func rec(_ src: Int, port: Int = -60, stbd: Int = -55, hp: Int = 3, hs: Int = 3, age: Int = 100, span: Int = 5) -> BtrxDetect2Rays.Record {
            BtrxDetect2Rays.Record(srcId: src, rssiPort: port, rssiStbd: stbd, hitsPort: hp, hitsStbd: hs,
                                   ageMs: age, spanDs: span, windowEndMs: 1)
        }
        let good = rec(9)
        let base = BtrxDetect2Rays.collect(scan: true, gated: false, imuOk: true, imuMissing: false, rollX2: 0,
                                           records: [good], arrivalMs: 10_000 + BtrxDetect2Rays.DETECT2_FALLBACK_LATENCY_MS + 100,
                                           poses: [pose], excludedSrc: [])
        XCTAssertEqual(base.count, 1)
        XCTAssertEqual(base[0].obs.rayCount, 0.5)
        func none(_ scan: Bool = true, gated: Bool = false, imu: Bool = true, missing: Bool = false,
                  records: [BtrxDetect2Rays.Record] = [good], poses: [BtrxDetect2Rays.Pose] = [pose],
                  excluded: Set<Int> = [], arrival: Int64 = 10_000 + BtrxDetect2Rays.DETECT2_FALLBACK_LATENCY_MS + 100) -> Int {
            BtrxDetect2Rays.collect(scan: scan, gated: gated, imuOk: imu, imuMissing: missing, rollX2: 0,
                                    records: records, arrivalMs: arrival, poses: poses, excludedSrc: excluded).count
        }
        XCTAssertEqual(none(gated: true), 0)
        XCTAssertEqual(none(imu: false), 0)
        XCTAssertEqual(none(missing: true), 0)
        XCTAssertEqual(none(records: [rec(9, hs: 1)]), 0)
        XCTAssertEqual(none(records: [rec(9, stbd: -128)]), 0)
        XCTAssertEqual(none(false), 0)
        XCTAssertEqual(none(excluded: [9]), 0)
        let swing = [pose, BtrxDetect2Rays.Pose(tMs: 10_000, lat: 37, lon: -122, yawDeg: 40)]
        XCTAssertEqual(none(poses: swing), 0)
        XCTAssertEqual(none(poses: [], arrival: 10_000), 0)
        let stale = BtrxDetect2Rays.Pose(tMs: 0, lat: 37, lon: -122, yawDeg: 10)
        XCTAssertEqual(none(poses: [stale]), 0)
    }

    func testOwnIgnoreSendsOp3OnceThenFallsBackAndRespectsBlocks() {
        var plan = BtrxOwnIgnore()
        let src = BtrxPodMuteSync.Source(srcId: 257, logicalId: 0, label: "DJI Mini", ageMs: 0, firstHeardUs: 1, prio: "own", rssiDbm: -40)
        let a = plan.note(nowMs: 0, sources: [src], blocked: [], savedIgnore: true, podLearned: false)
        let b = plan.note(nowMs: 1_500, sources: [src], blocked: [], savedIgnore: true, podLearned: false)
        XCTAssertTrue(a.send.isEmpty && b.send.isEmpty)
        XCTAssertTrue(a.suppressMute.contains(257))
        let c = plan.note(nowMs: 3_000, sources: [src], blocked: [], savedIgnore: true, podLearned: false)
        XCTAssertEqual(c.send.map(\.result), ["sent"])
        XCTAssertEqual(BtrxOwnIgnore.line(src: 257, label: "DJI Mini", result: "sent"),
                       "BBMUTE own_ignore src=257 label=DJI Mini op=3 result=sent")
        let again = plan.note(nowMs: 3_100, sources: [src], blocked: [], savedIgnore: true, podLearned: false)
        XCTAssertTrue(again.send.isEmpty)
        XCTAssertEqual(plan.onAck(srcId: 257, ok: 0, listFull: false, nowMs: 3_000),
                       "BBMUTE own_ignore src=257 label=DJI Mini op=3 result=refused")
        let fallback = plan.note(nowMs: 3_200, sources: [src], blocked: [], savedIgnore: true, podLearned: false)
        XCTAssertFalse(fallback.suppressMute.contains(257), "ok=0 falls back to the op 1 mute")
        XCTAssertTrue(fallback.send.isEmpty)
        let retry = plan.note(nowMs: 3_000 + 30_000, sources: [src], blocked: [], savedIgnore: true, podLearned: false)
        XCTAssertEqual(retry.send.map(\.result), ["retry"])

        var learned = BtrxOwnIgnore()
        let quiet = learned.note(nowMs: 5_000, sources: [src], blocked: [], savedIgnore: true, podLearned: true)
        XCTAssertTrue(quiet.send.isEmpty)
        XCTAssertTrue(quiet.suppressMute.contains(257))

        var blocked = BtrxOwnIgnore()
        let no = blocked.note(nowMs: 9_000, sources: [src], blocked: [257], savedIgnore: true, podLearned: false)
        XCTAssertTrue(no.send.isEmpty)
        XCTAssertTrue(no.suppressMute.contains(257))

        var old = BtrxOwnIgnore()
        let mute = old.note(nowMs: 0, sources: [src], blocked: [], savedIgnore: false, podLearned: false)
        XCTAssertTrue(mute.send.isEmpty)
        XCTAssertTrue(mute.suppressMute.isEmpty, "older firmware keeps the op 1 mute")
    }
}

/// Desk Pod model: op 3 on the wire, and both connect orderings adopt at the first confirmed HEALTH.
final class BtrxRc36bModelTests: XCTestCase {
    typealias P = BtrxProtocol
    final class Sender: BtrxFrameSender {
        var isReady = true
        var seq = 0
        var sent: [(UInt32, [UInt8], Int)] = []
        func nextSeq() -> Int { seq += 1; return seq }
        func sendFrame(to: UInt32, frame: [UInt8], channel: Int) { sent.append((to, frame, channel)) }
    }

    var now: Int64 = 50_000
    let log = BtrxTestLogger()
    let sender = Sender()
    var model: BtrxDeskPodModel!
    let desk: UInt32 = 0x66C8_42CA
    let pod: UInt32 = 0x4A5C_BDB0
    let podId: UInt32 = 0x6C43_C883
    var seq = 0

    override func setUp() {
        super.setUp()
        model = BtrxDeskPodModel(log: log, clock: { [unowned self] in self.now })
        model.attach(sender)
        model.onConfigured(localNode: desk)
        model.setLink(BtrxDeskPodModel.LinkStatus(kind: .bluetooth, phase: .ready))
        sender.sent.removeAll()
        log.debugs.removeAll()
    }

    func meta(_ from: UInt32, backlog: Bool = false) -> BtrxRadioMeta {
        BtrxRadioMeta(fromNode: from, toNode: from == desk ? desk : 0xFFFF_FFFF, rxRssi: -40, rxSnr: 8, arrivalMs: now, backlog: backlog)
    }

    func health(build: Int = 0x0111, confirmed: UInt8 = 1, flags: Int = 0, from: UInt32? = nil, id: UInt32? = nil, backlog: Bool = false) {
        var p = [UInt8](repeating: 0, count: 44)
        P.putU32(&p, 0, 500)
        p[4] = UInt8(build & 0xFF); p[5] = UInt8(build >> 8)
        p[6] = UInt8(P.roleStarboard); p[8] = confirmed
        p[43] = UInt8(flags)
        seq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: seq, podId: id ?? podId, payload: p)),
                      meta: meta(from ?? pod, backlog: backlog))
    }

    func keys(_ entries: [(UInt32, Int)], backlog: Bool = false) {
        var p = [UInt8](repeating: 0, count: 12 + 11 * entries.count)
        p[0] = 1; p[2] = 6; p[11] = UInt8(entries.count)
        for (i, e) in entries.enumerated() {
            let o = 12 + 11 * i
            P.putU32(&p, o, e.0)
            p[o + 4] = UInt8(e.1)
        }
        seq += 1
        model.onFrame(try! P.decodeFrame(P.encodeFrame(P.POD_KEYS, seq: seq, payload: p)), meta: meta(desk, backlog: backlog))
    }

    func adoptByHint() {
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(node: pod, podId: podId, devA: 1, devB: 2))
        health()
        keys([(pod, 1)])   // only the Desk Pod's POD_KEYS table adopts the hinted pod
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod)
        sender.sent.removeAll()
        log.debugs.removeAll()
    }

    func muteOps() -> [Int] {
        sender.sent.compactMap { pair -> Int? in
            guard let f = try? P.decodeFrame(pair.1), f.type == P.STEER_MUTE, f.payload.count >= 3 else { return nil }
            return Int(f.payload[0])
        }
    }

    func djiNote(_ t: Int64, blocked: Set<Int> = []) {
        now = t
        _ = model.noteBearingMutes([
            BtrxPodMuteSync.Source(srcId: 0x0101, logicalId: 0, label: "DJI Mini", ageMs: 0, firstHeardUs: 1, prio: "own", rssiDbm: -40)
        ], blockedSrc: blocked)
    }

    func testNamedDjiWithoutUserAnswerSendsNothing() {
        adoptByHint()
        let src = BtrxPodMuteSync.Source(srcId: 0x0101, logicalId: 0, label: "DJI Mini", ageMs: 0, firstHeardUs: 1, prio: nil, rssiDbm: -40)
        djiQuiet(now, src)
        djiQuiet(now + 1_500, src)
        djiQuiet(now + 3_000, src)
        XCTAssertTrue(muteOps().isEmpty)
        XCTAssertFalse(log.debugs.contains { $0.contains("own_ignore") })
    }

    private func djiQuiet(_ t: Int64, _ src: BtrxPodMuteSync.Source) {
        now = t
        _ = model.noteBearingMutes([src])
    }

    func testOp3OnceThenFallbackRetryBitAndUndo() throws {
        adoptByHint()
        let t0 = now
        djiNote(t0)
        djiNote(t0 + 1_500)
        XCTAssertFalse(muteOps().contains(P.MUTE_ADD))
        XCTAssertFalse(muteOps().contains(P.MUTE_IGNORE))
        djiNote(t0 + 3_000)
        XCTAssertFalse(muteOps().contains(P.MUTE_ADD))
        XCTAssertEqual(muteOps().filter { $0 == P.MUTE_IGNORE }, [P.MUTE_IGNORE])
        XCTAssertTrue(log.debugs.contains("BBMUTE own_ignore src=257 label=DJI Mini op=3 result=sent"))
        seq += 1
        let ack = P.encodeFrame(P.FILTER_ACK, seq: seq, podId: podId, flags: P.F_ERROR,
                                payload: [1, UInt8(P.FILTER_OP_ADD), 0, 0, 0, 1, 0x01, 0x01])
        model.onFrame(try! P.decodeFrame(ack), meta: meta(pod))
        XCTAssertTrue(log.debugs.contains("BBMUTE own_ignore src=257 label=DJI Mini op=3 result=refused"))
        sender.sent.removeAll()
        djiNote(t0 + 3_200)
        XCTAssertEqual(muteOps(), [P.MUTE_ADD])
        sender.sent.removeAll()
        djiNote(t0 + 3_000 + 30_000)
        XCTAssertTrue(muteOps().contains(P.MUTE_IGNORE))
        XCTAssertTrue(log.debugs.contains("BBMUTE own_ignore src=257 label=DJI Mini op=3 result=retry"))

        adoptByHint()
        health(flags: P.EXCL_DJI_OWN)
        XCTAssertTrue(model.snapshot().podLearnedOwnAircraft)
        sender.sent.removeAll()
        djiNote(now + 10_000)
        djiNote(now + 13_000)
        XCTAssertFalse(muteOps().contains(P.MUTE_ADD))
        XCTAssertFalse(muteOps().contains(P.MUTE_IGNORE))

        adoptByHint()
        sender.sent.removeAll()
        djiNote(now + 20_000, blocked: [0x0101])
        djiNote(now + 24_000, blocked: [0x0101])
        XCTAssertFalse(muteOps().contains(P.MUTE_ADD))
        XCTAssertFalse(muteOps().contains(P.MUTE_IGNORE))

        adoptByHint()
        djiNote(now)
        djiNote(now + 1_500)
        djiNote(now + 3_000)
        seq += 1
        let ok = P.encodeFrame(P.FILTER_ACK, seq: seq, podId: podId, payload: [1, UInt8(P.FILTER_OP_ADD), 1, 0, 0, 1, 0x01, 0x01])
        model.onFrame(try! P.decodeFrame(ok), meta: meta(pod))
        XCTAssertEqual(model.snapshot().savedIgnores, [0x0101])
        XCTAssertTrue(log.debugs.contains("BBMUTE own_ignore src=257 label=DJI Mini op=3 result=ok"))
        sender.sent.removeAll()
        model.undoAutoOwnSaved(0x0101)
        let undo = try P.decodeFrame(XCTUnwrap(sender.sent.last).1)
        XCTAssertEqual(undo.type, P.STEER_MUTE)
        XCTAssertEqual(undo.payload, [UInt8(P.MUTE_UNIGNORE), 0x01, 0x01])
    }

    func testPodKeysOrderingsAdoptAtTheFirstConfirmedHealth() {
        keys([])
        XCTAssertNil(model.snapshot().pairedPod)
        health(confirmed: 1)
        XCTAssertNil(model.snapshot().pairedPod, "live empty table is authoritative: HEALTH on Channel 0 does not adopt")
        XCTAssertNil(model.snapshot().dronePodHealth)

        setUp()
        keys([(pod, 1)])
        XCTAssertNil(model.snapshot().pairedPod)
        health(confirmed: 1)
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod, "live non-empty table, then HEALTH")

        setUp()
        keys([], backlog: true)
        keys([(pod, 1)], backlog: true)
        XCTAssertNil(model.snapshot().pairedPod)
        model.onConnectBacklogEnded()
        XCTAssertTrue(log.debugs.contains("pairing: POD_KEYS re-request after connect backlog"))
        XCTAssertEqual(try! P.decodeFrame(sender.sent.last!.1).type, P.POD_KEYS)
        keys([])
        health(confirmed: 1)
        XCTAssertNil(model.snapshot().pairedPod, "backlog reply, then a live empty table: HEALTH does not adopt")

        setUp()
        keys([(pod, 2)], backlog: true)
        model.onConnectBacklogEnded()
        keys([(pod, 2)])   // live reply to the re-request
        health(confirmed: 1)
        XCTAssertEqual(model.snapshot().pairedPod?.node, pod, "backlog non-empty table is re-requested and the live reply adopts")

        setUp()
        keys([])
        sender.sent.removeAll()
        log.debugs.removeAll()
        model.onConnectBacklogEnded()
        XCTAssertTrue(sender.sent.isEmpty, "a live POD_KEYS already applied: no second request")
    }
}
