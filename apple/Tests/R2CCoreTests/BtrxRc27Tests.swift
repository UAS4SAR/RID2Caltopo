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
