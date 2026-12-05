import CBtrxBearing
import XCTest
@testable import R2CCore

/// RC-27: DETECT2, labels, last-heard, quiet reason. Same vectors as the C test and Android.
final class BtrxRc27Tests: XCTestCase {
    private static let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        .deletingLastPathComponent().deletingLastPathComponent()
    private let json: [String: Any] = {
        let url = BtrxRc27Tests.root.appendingPathComponent("tools/btrx_bearing_test/vectors/rc27_vectors.json")
        let data = try! Data(contentsOf: url)
        return try! JSONSerialization.jsonObject(with: data) as! [String: Any]
    }()

    private func hex(_ s: String) -> [UInt8] { BtrxProtocol.fromHex(s) }
    private func str(_ o: [String: Any], _ k: String) -> String? {
        if o[k] is NSNull || o[k] == nil { return nil }
        return o[k] as? String
    }
    private func lng(_ o: [String: Any], _ k: String) -> Int64? {
        if o[k] is NSNull || o[k] == nil { return nil }
        return (o[k] as! NSNumber).int64Value
    }
    private func num(_ o: [String: Any], _ k: String) -> Int? {
        if o[k] is NSNull || o[k] == nil { return nil }
        return (o[k] as! NSNumber).intValue
    }
    private func int(_ o: [String: Any], _ k: String) -> Int { (o[k] as! NSNumber).intValue }
    private func rows(_ key: String) -> [[String: Any]] { json[key] as! [[String: Any]] }

    func testInfoHashAndAdvertMatchTheFirmware() {
        let ads = rows("ad")
        XCTAssertGreaterThanOrEqual(ads.count, 5)
        for a in ads {
            let adv = hex(a["adv"] as! String)
            let rsp = hex(a["rsp"] as! String)
            XCTAssertEqual(int(a, "infoHash"), BtrxDetect2Fields.infoHash(adv: adv, rsp: rsp), a["name"] as! String)
            let ad = BtrxDetect2Fields.advertFromAd(adv: adv, rsp: rsp, infoHash: int(a, "infoHash"))
            XCTAssertEqual(int(a, "company"), ad.companyId, (a["name"] as! String) + " company")
            XCTAssertEqual(int(a, "uuid"), ad.uuid16, (a["name"] as! String) + " uuid")
            XCTAssertEqual(hex(a["mfg"] as! String), ad.mfg, a["name"] as! String)
            XCTAssertEqual(BtrxDetect2Fields.fpHash(infoHash: int(a, "infoHash")), ad.fpHash)
        }
    }

    func testDetect2GoldenPayloadFrameAndEdges() throws {
        let d = json["detect2"] as! [String: Any]
        let payload = hex(d["payload"] as! String)
        XCTAssertEqual(101, payload.count)
        let parsed = try BtrxProtocol.parseDetect2(payload)
        XCTAssertEqual(UInt32(int(d, "windowEndMs")), parsed.windowEndMs)
        XCTAssertEqual(int(d, "rollX2"), parsed.rollX2)
        XCTAssertEqual(int(d, "pitchX2"), parsed.pitchX2)
        XCTAssertEqual(int(d, "rollRateDps"), parsed.rollRateDps)
        XCTAssertEqual(int(d, "n"), parsed.n)
        XCTAssertEqual(int(d, "nSeen"), parsed.nSeen)
        XCTAssertEqual(3, parsed.records.count)
        let r0 = parsed.records[0]
        XCTAssertTrue(r0.full); XCTAssertEqual(2, r0.addrType); XCTAssertEqual(2, r0.pdu)
        XCTAssertEqual(0x45F8, r0.infoHash); XCTAssertEqual(1234, r0.ageMs); XCTAssertEqual(17, r0.spanDs)
        XCTAssertEqual(-61, r0.rssiPort); XCTAssertEqual(-128, r0.rssiStbd); XCTAssertEqual(-55, r0.peakRssi)
        XCTAssertEqual(9, r0.hitsPort); XCTAssertEqual(0, r0.hitsStbd)
        XCTAssertEqual(hex("02010605ff4c001005"), r0.adv)
        XCTAssertEqual(hex("06095761746368"), r0.rsp)
        let r1 = parsed.records[1]
        XCTAssertTrue(r1.full); XCTAssertEqual(0, r1.addrType); XCTAssertEqual(0, r1.pdu)
        XCTAssertEqual(hex("e33f11223344"), r1.macLsbFirst)
        XCTAssertEqual(0xF991, r1.infoHash); XCTAssertEqual(250, r1.ageMs); XCTAssertEqual(20, r1.spanDs)
        XCTAssertEqual(-92, r1.rssiPort); XCTAssertEqual(-95, r1.rssiStbd); XCTAssertEqual(-90, r1.peakRssi)
        XCTAssertEqual(3, r1.hitsPort); XCTAssertEqual(2, r1.hitsStbd)
        XCTAssertEqual(15, r1.adv.count); XCTAssertEqual(0, r1.rsp.count)
        let r2 = parsed.records[2]
        XCTAssertFalse(r2.full); XCTAssertEqual(1, r2.addrType); XCTAssertEqual(1, r2.pdu)
        XCTAssertTrue(r2.coded); XCTAssertTrue(r2.varied)
        XCTAssertEqual(0xC9D2, r2.infoHash); XCTAssertEqual(900, r2.ageMs); XCTAssertEqual(5, r2.spanDs)
        XCTAssertEqual(-128, r2.rssiPort); XCTAssertEqual(-77, r2.rssiStbd); XCTAssertEqual(-74, r2.peakRssi)
        XCTAssertEqual(0, r2.hitsPort); XCTAssertEqual(4, r2.hitsStbd)

        let frame = try BtrxProtocol.decodeFrame(hex(d["frame"] as! String))
        XCTAssertEqual(114, (d["frame"] as! String).count / 2)
        XCTAssertEqual(BtrxProtocol.DETECT2, frame.type)
        XCTAssertEqual("DETECT2", frame.typeName)
        XCTAssertEqual(int(d, "seq"), frame.seq)
        XCTAssertEqual(UInt32(int(d, "podId")), frame.podId)
        XCTAssertEqual(payload, frame.payload)
        let line = BtrxDetect2Log.describe(parsed)
        XCTAssertTrue(line.hasPrefix("DETECT2 window_end_ms=595489 n=3 n_seen=7 full=2 digest=1 recs=["), line)
        XCTAssertTrue(line.contains("at=2 full hash=0x45f8 rssi=-61/-128 peak=-55 hits=9/0 cid=0x004c uuid=0x0000 adv=9 rsp=7"), line)
        XCTAssertFalse(line.contains("a0a1"))
        XCTAssertFalse(line.contains("3fe3"))

        XCTAssertEqual(0, try BtrxProtocol.parseDetect2(Array(payload.prefix(30))).records.count)
        let one = try BtrxProtocol.parseDetect2(Array(payload.prefix(48)))
        XCTAssertEqual(1, one.records.count)
        XCTAssertEqual(3, one.n)
        var more = payload
        more[10] = 9
        let bigger = try BtrxProtocol.parseDetect2(more)
        XCTAssertEqual(9, bigger.n)
        XCTAssertEqual(3, bigger.records.count)

        var over = Array(payload.prefix(48))
        over[12 + 18] = 32
        XCTAssertEqual(0, try BtrxProtocol.parseDetect2(over).records.count)

        var slack = [UInt8](repeating: 0, count: 12 + 36 + 3)
        slack.replaceSubrange(0..<48, with: payload.prefix(48))
        slack[10] = 1
        slack[12] = slack[12] &+ 3
        let skipped = try BtrxProtocol.parseDetect2(slack)
        XCTAssertEqual(1, skipped.records.count)
        XCTAssertEqual(0x45F8, skipped.records[0].infoHash)
        XCTAssertEqual(9, skipped.records[0].adv.count)

        XCTAssertThrowsError(try BtrxProtocol.parseDetect2([UInt8](repeating: 0, count: 11)))
    }

    func testCacheAcksTheGoldenFrameThenDigests() throws {
        let d = json["detect2"] as! [String: Any]
        let ack = json["ack"] as! [String: Any]
        let parsed = try BtrxProtocol.parseDetect2(hex(d["payload"] as! String))
        let cache = BtrxDetect2Cache()
        let now: Int64 = 1_000_000
        let plan = cache.plan(parsed.records, now)
        XCTAssertEqual(0, plan.rejected)
        XCTAssertEqual(ack["have"] as! String, BtrxProtocol.hex(BtrxProtocol.detectAckPayload(op: BtrxProtocol.DACK_HAVE, entries: plan.have.map {
            BtrxProtocol.DetectAckEntry(addrType: $0.addrType, macLsbFirst: $0.macLsbFirst, infoHash: $0.infoHash)
        })))
        XCTAssertEqual(ack["need"] as! String, BtrxProtocol.hex(BtrxProtocol.detectAckPayload(op: BtrxProtocol.DACK_NEED_FULL, entries: plan.need.map {
            BtrxProtocol.DetectAckEntry(addrType: $0.addrType, macLsbFirst: $0.macLsbFirst, infoHash: $0.infoHash)
        })))
        XCTAssertEqual(3, plan.pushes.count)
        XCTAssertEqual(0x004C, plan.pushes[0].companyId)

        let rec0 = parsed.records[0]
        let digest0 = BtrxProtocol.Detect2Record(
            addrType: rec0.addrType, pdu: rec0.pdu, coded: rec0.coded, varied: rec0.varied, full: false, macLsbFirst: rec0.macLsbFirst,
            infoHash: rec0.infoHash, ageMs: rec0.ageMs, spanDs: rec0.spanDs, rssiPort: rec0.rssiPort, rssiStbd: rec0.rssiStbd,
            peakRssi: rec0.peakRssi, hitsPort: rec0.hitsPort, hitsStbd: rec0.hitsStbd, adv: [], rsp: [])
        let cached = cache.plan([digest0], now + 1_000)
        XCTAssertTrue(cached.have.isEmpty)
        XCTAssertTrue(cached.need.isEmpty)
        XCTAssertEqual(0x004C, cached.pushes[0].companyId)
        XCTAssertEqual(hex("1005"), cached.pushes[0].mfg)
        XCTAssertEqual(0, cached.pushes[0].uuid16)

        let rec2 = parsed.records[2]
        let asked = cache.plan([rec2], now + 2_000)
        XCTAssertEqual(ack["need"] as! String, BtrxProtocol.hex(BtrxProtocol.detectAckPayload(op: BtrxProtocol.DACK_NEED_FULL, entries: asked.need.map {
            BtrxProtocol.DetectAckEntry(addrType: $0.addrType, macLsbFirst: $0.macLsbFirst, infoHash: $0.infoHash)
        })))
        XCTAssertEqual(0, asked.pushes[0].companyId)
        XCTAssertEqual(0, asked.pushes[0].mfg.count)
        cache.noteAsked(asked.need, now + 2_000)
        let again = cache.plan([rec2], now + 2_000 + 29_000)
        XCTAssertTrue(again.need.isEmpty)
        let later = cache.plan([rec2], now + 2_000 + 30_000)
        XCTAssertEqual(1, later.need.count)

        let bad = BtrxProtocol.Detect2Record(
            addrType: rec0.addrType, pdu: rec0.pdu, coded: rec0.coded, varied: rec0.varied, full: true, macLsbFirst: rec0.macLsbFirst,
            infoHash: rec0.infoHash ^ 0x00FF, ageMs: rec0.ageMs, spanDs: rec0.spanDs, rssiPort: rec0.rssiPort, rssiStbd: rec0.rssiStbd,
            peakRssi: rec0.peakRssi, hitsPort: rec0.hitsPort, hitsStbd: rec0.hitsStbd, adv: rec0.adv, rsp: rec0.rsp)
        let rejected = BtrxDetect2Cache().plan([bad], now)
        XCTAssertEqual(1, rejected.rejected)
        XCTAssertTrue(rejected.have.isEmpty)
        XCTAssertTrue(rejected.pushes.isEmpty)
    }

    func testLabelsMatchTheFixture() {
        let rows = rows("labels")
        XCTAssertGreaterThanOrEqual(rows.count, 12)
        for r in rows {
            let got = BtrxIdentText.formatName(make: int(r, "make"), modelKind: int(r, "modelKind"), model: int(r, "model"),
                                               instance: int(r, "instance"), tentative: (r["tentative"] as! NSNumber).boolValue,
                                               makeName: str(r, "makeName"), srcId: int(r, "srcId"), shortId: str(r, "shortId"))
            XCTAssertEqual(r["expect"] as? String, got)
        }
        XCTAssertEqual("?/?", BtrxIdentText.formatName(make: 0, modelKind: 0, model: 0, instance: 0, tentative: false))
        XCTAssertEqual("Apple/0x10-1", BtrxIdentText.formatName(make: 0x004C, modelKind: BtrxIdentText.modelMfgType, model: 0x10, instance: 1, tentative: false, makeName: "Apple"))
    }

    func testQuietReasonsMatchTheFixture() {
        let rows = rows("quiet")
        XCTAssertGreaterThanOrEqual(rows.count, 10)
        for r in rows {
            let got = BtrxQuietReason.reason(nowMs: lng(r, "now")!, watchedLastMs: lng(r, "watchedLast")!,
                                            lastPodFrameMs: lng(r, "lastPod"), lastOtherHeardMs: lng(r, "lastOther"),
                                            othersIgnored: (r["othersIgnored"] as! NSNumber).boolValue,
                                            healthAdvSum: num(r, "healthSum"), healthAgeMs: lng(r, "healthAge"), newSince: int(r, "newSince"))
            XCTAssertEqual(str(r, "expect"), got, r["name"] as! String)
        }
        XCTAssertEqual("3:12", BtrxQuietReason.clockMs(192_000))
        XCTAssertEqual("1:01:01", BtrxQuietReason.clockMs(3_661_000))
    }

    func testWatchedStaleSourceIsLastHeard() {
        let now: Int64 = 100_000_000
        let stale = src(key: 7, last: now - 61_000_000, rssi: -92, strongest: true)
        let other = src(key: 8, last: now - 1_000_000, rssi: -70, strongest: false)
        let snap = snap(now, [stale, other], focus: 7)
        XCTAssertEqual(BtrxBearingDrawMode.lastHeard, BtrxBearingView.drawMode(stale, snap))
        XCTAssertEqual(BtrxBearingDrawMode.dim, BtrxBearingView.drawMode(other, snap))
        let hidden = self.snap(now, [stale], focus: 0)
        XCTAssertEqual(BtrxBearingDrawMode.hidden, BtrxBearingView.drawMode(stale, hidden))
        var muted = stale
        muted = src(key: 7, last: now - 61_000_000, rssi: -92, strongest: true, flags: UInt32(BTRX_BEARING_SRC_MUTED))
        XCTAssertEqual(BtrxBearingDrawMode.hidden, BtrxBearingView.drawMode(muted, self.snap(now, [muted], focus: 7)))
        var withRssi = stale
        withRssi.maxRssiDbm = -92
        let label = BtrxBearingView.lastHeardLabel(withRssi, nowUs: now)
        XCTAssertTrue(label.contains("last heard 1:01 ago"), label)
        XCTAssertTrue(label.hasSuffix("· -92 dBm"), label)
        var noRssiSrc = stale
        noRssiSrc.maxRssiDbm = nil
        let noRssi = BtrxBearingView.lastHeardLabel(noRssiSrc, nowUs: now)
        XCTAssertFalse(noRssi.contains("dBm"), noRssi)
        let point = BtrxBearingView.lastHeardPoint(stale)
        XCTAssertEqual(39.1, point!.0)
        XCTAssertEqual(-121.1, point!.1)
        XCTAssertTrue(BtrxBearingView.panelHeard(stale, nowUs: now, focusKey: 7).hasPrefix("last heard "))
        XCTAssertFalse(BtrxBearingView.panelHeard(other, nowUs: now, focusKey: 7).hasPrefix("last heard"))
    }

    private func src(key: UInt64, last: Int64, rssi: Int, strongest: Bool, flags: UInt32 = 0) -> BtrxBearingSource {
        BtrxBearingSource(index: 0, key: key, shortID: "AbCdEf", provisional: false, devClass: 1, rgb: 0x2196F3, flags: flags,
                          firstHeardUs: last - 5_000_000, lastHeardUs: last, reportsIn: 4, reportsUsed: 4, reportsInWindow: 4,
                          peakAlpha: 0.4,
                          estimate: BtrxBearingEstimate(lat: 39, lon: -121, axisMajor1sM: 4.5, axisMinor1sM: 2, axisMajorDeg: 30,
                                                       ambiguous: false, secondLat: 0, secondLon: 0, secondMass: 0),
                          latestRay: nil, srcId: 60811, lastRssiDbm: rssi, maxRssiDbm: rssi,
                          strongestLat: strongest ? 39.1 : nil, strongestLon: strongest ? -121.1 : nil)
    }

    private func snap(_ now: Int64, _ sources: [BtrxBearingSource], focus: UInt64) -> BtrxBearingSnapshot {
        let stats = BtrxBearingStats(reportsIn: 0, entriesIn: 0, used: 0, gated: 0, noHeading: 0, noPosition: 0, lateDropped: 0, ringDropped: 0,
                                     bucketsExpiredEarly: 0, ignored: 0, backlogHistory: 0, steerTruncated: 0, extrasUnresolved: 0,
                                     provisionalMerges: 0, deskLostKnown: false, deskLost: 0, deskLostSinceConnect: 0, podALost: 0,
                                     tilesInUse: 0, tilesTotal: 0, fadeTotalS: 0, fadeShapeP: 0, podOffsetMs: 0, podOffsetErrMs: 0,
                                     offsetSource: 0, podSession: 0, displayLagMs: 0, lag: [])
        return BtrxBearingSnapshot(seq: 1, tUs: now, width: 0, height: 0, north: 0, south: 0, east: 0, west: 0, rgba: Data(),
                                   sources: sources, stats: stats, focusKey: focus, focusActive: focus != 0)
    }
}
