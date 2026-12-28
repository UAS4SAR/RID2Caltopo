import XCTest
@testable import R2CCore

final class BtrxSearcherFilterTests: XCTestCase {
    func testIncidentScopeAndCone() {
        XCTAssertFalse(BtrxIncidentScope.hasIncidentMap(""))
        XCTAssertFalse(BtrxIncidentScope.hasIncidentMap("Standalone_abc"))
        XCTAssertTrue(BtrxIncidentScope.hasIncidentMap("4J0LF02"))
        XCTAssertFalse(BtrxIncidentScope.relayEnabled(mapId: "4J0LF02", localBtrxActive: true, onlinePeerBtrxCount: 0))
        XCTAssertTrue(BtrxIncidentScope.relayEnabled(mapId: "4J0LF02", localBtrxActive: true, onlinePeerBtrxCount: 1))
        XCTAssertEqual(400, BtrxSearcherGeo.coneRadiusM(ageS: 400, speedMps: 1.2), accuracy: 0.01)
    }

    func testContextParsesTrackAndIcp() {
        let ctx = CaltopoSearcherContext()
        let track: [String: Any] = [
            "id": "t1",
            "properties": ["class": "AppTrack", "title": "Team 3"],
            "geometry": ["type": "LineString", "coordinates": [[-122.0, 37.0, 0, 1_700_000_005_000]]],
        ]
        ctx.ingest(feature: track, source: "delta", receivedAtMs: 1_700_000_006_000)
        XCTAssertEqual(1_700_000_005_000, ctx.snapshot(nowMs: 1_700_000_006_000).tracks["t1"]?.last?.updatedTs)
        let marker: [String: Any] = [
            "id": "m1",
            "properties": ["class": "Marker", "title": "Incident Command"],
            "geometry": ["type": "Point", "coordinates": [-122.0, 37.0]],
        ]
        ctx.ingest(feature: marker, source: "delta", receivedAtMs: 1)
        XCTAssertEqual(.icp, ctx.snapshot(nowMs: 1).icpZones.first { $0.id == "m1" }?.kind)
    }

    func testClassifierTier1AndSubjectOverride() {
        let c = BtrxSearcherClassifier()
        let src = BtrxSearcherClassifier.SourceIn(
            key: 1, srcId: 11, logicalId: 11, label: "S", rgb: 1,
            fingerprint: .init(companyId: 1, make: 1, modelKind: 0, model: 0, addrType: 1, devClass: 1),
            estimate: BtrxBearingEstimate(lat: 37, lon: -122, axisMajor1sM: 8, axisMinor1sM: 4, axisMajorDeg: 0, ambiguous: false, secondLat: 0, secondLon: 0, secondMass: 0),
            lastRssiDbm: -70, maxRssiDbm: -60, lastHeardMs: 10_000, firstHeardMs: 0, effectiveReports: 40,
            launch: false, ignored: false, superseded: false, provisional: false, muted: false, ownSuspect: false, ownCleared: true, linkState: 0)
        let ctx = CaltopoSearcherContext.Snapshot(mapId: "M", revision: 0, builtAtMs: 0, tracks: [:], icpZones: [], assignments: [], corridors: [], launchLat: nil, launchLon: nil)
        let st = c.evaluate(.init(nowMs: 20_000, sources: [src], context: ctx))
        XCTAssertEqual(.t1Priority, st.byKey[1]?.tier)
        c.setOverride(srcId: 11, logicalId: 11, override: .subject)
        let again = c.evaluate(.init(nowMs: 21_000, sources: [src], context: ctx))
        XCTAssertEqual(.t1Priority, again.byKey[1]?.tier)
        XCTAssertTrue(again.byKey[1]?.reasons.contains(.vo) == true)
    }

    func testTier1LabelsUncapped() {
        let keys = BtrxTierStyle.ellipseLabelKeys(candidates: (1...5).map {
            .init(key: UInt64($0), tier: .t1Priority, labelShown: true, area: Double($0), focused: false)
        }, showSearchers: false)
        XCTAssertEqual(5, keys.count)
    }

    func testSessionIgnoreCodec() throws {
        let ids = Array(1...100)
        let payload = try BtrxProtocol.encodeSessionIgnore(op: 1, batchSeq: 7, ttlMin: 15, ids: ids)
        XCTAssertEqual(205, payload.count)
        let frame = BtrxProtocol.sessionIgnoreFrame(seq: 1, podId: 1, op: 1, batchSeq: 7, ttlMin: 15, ids: ids)
        XCTAssertEqual(218, frame.count)
        XCTAssertThrowsError(try BtrxProtocol.encodeSessionIgnore(op: 1, batchSeq: 1, ttlMin: 15, ids: Array(1...101)))
        var ack = [UInt8](repeating: 0, count: 12)
        ack[0] = 1; ack[1] = 1; ack[2] = 7; ack[3] = 1; ack[4] = 2; ack[6] = 2; ack[8] = 0x34; ack[9] = 0x12; ack[10] = 9
        let parsed = try BtrxProtocol.parseSessionIgnoreAck(ack)
        XCTAssertEqual(7, parsed.batchSeq)
        XCTAssertEqual(0x1234, parsed.crc16)
        XCTAssertEqual(9, parsed.sessGen)
        XCTAssertEqual(0xFFFF, BtrxProtocol.sessionTableCrc([]))
        var health72 = [UInt8](repeating: 0, count: 72)
        health72[4] = 0x20; health72[5] = 0x01
        XCTAssertNil(try BtrxProtocol.parseHealth(health72).session)
        var health78 = [UInt8](repeating: 0, count: 78)
        health78[4] = 0x20; health78[5] = 0x01
        health78[72] = 3; health78[74] = 4; health78[76] = 0xAA
        let sess = try BtrxProtocol.parseHealth(health78).session
        XCTAssertEqual(3, sess?.gen)
        XCTAssertEqual(4, sess?.count)
        XCTAssertEqual(0xAA, sess?.crc)
    }

    func testSyncGatingAndReboot() {
        let sync = BtrxSessionIgnoreSync()
        sync.noteBuild(buildHash: 0x011F, healthLen: 72, portBuild: nil)
        XCTAssertEqual(.appOnly, sync.podSync)
        XCTAssertNil(sync.tick(nowMs: 1_000, muteFramesInWindow: 0))
        XCTAssertTrue(BtrxProtocol.sessionIgnoreSupported(0x0120))
        XCTAssertTrue(BtrxProtocol.sessionIgnoreSupported(0x0121))
        XCTAssertFalse(BtrxProtocol.sessionIgnoreSupported(0x011F))
        sync.noteBuild(buildHash: 0x0120, healthLen: 78, portBuild: 0x0120)
        sync.queueAdd(srcId: 11, addr: .init(type: 1, mac: [1, 2, 3, 4, 5, 6]), nowMs: 1_000)
        XCTAssertNil(sync.tick(nowMs: 1_500, muteFramesInWindow: 0))
        let frame = sync.tick(nowMs: 2_100, muteFramesInWindow: 0)
        XCTAssertEqual(1, frame?.op)
        sync.onAck(.init(version: 1, op: 1, batchSeq: frame!.batchSeq, ok: 1, applied: 1, skipped: 0, total: 1, crc16: 1, sessGen: 1), nowMs: 2_200)
        XCTAssertTrue(sync.heldIds().contains(11))
        sync.onPodRestart()
        XCTAssertTrue(sync.heldIds().isEmpty)
    }

    func testLobParseAndTtl() {
        let lob = BtrxLobRelay.parseLob(["srcId": 11, "lat": 37.0, "lng": -122.0, "brg": 10.0, "hw": 12.0, "ts": 19_000])
        XCTAssertEqual(11, lob?.srcId)
        let relay = BtrxLobRelay()
        relay.ingestPeer(["fromZoneId": "peer", "receivedTs": 20_000, "lobs": [["srcId": 11, "lat": 37.0, "lng": -122.0, "brg": 10.0, "hw": 12.0, "ts": 19_000]]], nowMs: 20_000)
        relay.expire(50_001)
        XCTAssertTrue(relay.peerOwnSrcIds(nowMs: 50_001).isEmpty)
    }
}
