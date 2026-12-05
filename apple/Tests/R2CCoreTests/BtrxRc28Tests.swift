import CBtrxBearing
import XCTest
@testable import R2CCore

/// RC-28: active scanning switch, SCAN_CFG, and advertised name / TX power / appearance.
/// Same vectors as Android (`tools/btrx_bearing_test/vectors/rc28_vectors.json`).
final class BtrxRc28Tests: XCTestCase {
    private static let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
        .deletingLastPathComponent().deletingLastPathComponent()
    private let json: [String: Any] = {
        let url = BtrxRc28Tests.root.appendingPathComponent("tools/btrx_bearing_test/vectors/rc28_vectors.json")
        let data = try! Data(contentsOf: url)
        return try! JSONSerialization.jsonObject(with: data) as! [String: Any]
    }()

    private func hex(_ s: String) -> [UInt8] { BtrxProtocol.fromHex(s) }
    private func rows(_ key: String) -> [[String: Any]] { json[key] as! [[String: Any]] }
    private func num(_ o: [String: Any], _ k: String) -> Int? {
        if o[k] is NSNull || o[k] == nil { return nil }
        return (o[k] as! NSNumber).intValue
    }

    func testScanCfgPayloadAndFrameMatchTheFirmware() {
        let c = json["scanCfg"] as! [String: Any]
        let podId = (c["podId"] as! NSNumber).uint32Value
        let seq = (c["seq"] as! NSNumber).intValue
        XCTAssertEqual(BtrxProtocol.hex(BtrxScan.cfgPayload(active: true)), c["activePayload"] as! String)
        XCTAssertEqual(BtrxProtocol.hex(BtrxScan.cfgPayload(active: false)), c["passivePayload"] as! String)
        XCTAssertEqual(13, BtrxScan.cfgPayload(active: true).count)
        XCTAssertEqual(BtrxProtocol.hex(BtrxProtocol.scanCfgFrame(seq: seq, podId: podId, active: true)), c["activeFrame"] as! String)
        XCTAssertEqual(BtrxProtocol.hex(BtrxProtocol.scanCfgFrame(seq: seq, podId: podId, active: false)), c["passiveFrame"] as! String)
        let on = try! BtrxProtocol.decodeFrame(hex(c["activeFrame"] as! String))
        XCTAssertEqual(BtrxProtocol.SCAN_CFG, on.type)
        XCTAssertEqual(0, on.flags)
        XCTAssertEqual(podId, on.podId)
        XCTAssertEqual(seq, on.seq)
    }

    func testScanAckParseAndRefusalByFlags() throws {
        let a = json["scanAck"] as! [String: Any]
        let ok = try BtrxProtocol.parseScanCfg(hex(a["okActive"] as! String))
        XCTAssertEqual(1, ok.activeScan)
        XCTAssertEqual(0, ok.result)
        let passive = try BtrxProtocol.parseScanCfg(hex(a["okPassive"] as! String))
        XCTAssertEqual(2, passive.activeScan)
        XCTAssertEqual(0, passive.result)
        let changed = try BtrxProtocol.parseScanCfg(hex(a["changedActive"] as! String))
        XCTAssertEqual(1, changed.result)
        let okFrame = try BtrxProtocol.decodeFrame(hex(a["frameOkPassive"] as! String))
        XCTAssertEqual(BtrxProtocol.SCAN_CFG_ACK, okFrame.type)
        XCTAssertFalse(BtrxProtocol.scanCfgAckRefused(flags: okFrame.flags))
        XCTAssertEqual(BtrxProtocol.F_IS_ACK, okFrame.flags)
        let okPayload = try BtrxProtocol.parseScanCfg(okFrame.payload)
        XCTAssertEqual(2, okPayload.activeScan)
        XCTAssertEqual(0, okPayload.result)
        let err = try BtrxProtocol.decodeFrame(hex(a["frameError"] as! String))
        XCTAssertTrue(BtrxProtocol.scanCfgAckRefused(flags: err.flags))
        XCTAssertEqual(BtrxProtocol.F_IS_ACK | BtrxProtocol.F_ERROR, err.flags)
        XCTAssertEqual(2, try BtrxProtocol.parseScanCfg(err.payload).activeScan)
    }

    func testHealthModeCases() {
        for row in rows("healthMode") {
            let mode = BtrxScan.modeFromHealth(scanning: num(row, "scanning"), keyState: num(row, "keyState"))
            switch row["mode"] as! String {
            case "active": XCTAssertEqual(BtrxScanMode.ACTIVE, mode)
            case "passive": XCTAssertEqual(BtrxScanMode.PASSIVE, mode)
            case "not-scanning": XCTAssertEqual(BtrxScanMode.NOT_SCANNING, mode)
            case "unknown": XCTAssertEqual(BtrxScanMode.UNKNOWN, mode)
            default: XCTFail(row["mode"] as! String)
            }
        }
    }

    func testAdvertisedFieldsAndLines() {
        for row in rows("ad") {
            let info = BtrxDeviceInfoParser.parse(adv: hex(row["adv"] as! String), rsp: hex(row["rsp"] as! String))
            let expect = row["expect"] as! [String: Any]
            let title = row["name"] as! String
            XCTAssertEqual(expect["name"] is NSNull ? nil : expect["name"] as? String, info.name, title)
            XCTAssertEqual(expect["nameShortened"] as! Bool, info.nameShortened, title)
            XCTAssertEqual(num(expect, "txPower"), info.txPower, title)
            XCTAssertEqual(num(expect, "appearance"), info.appearance, title)
            let services = expect["serviceData"] as! [[String: Any]]
            XCTAssertEqual(services.count, info.serviceData.count, title)
            for (i, s) in services.enumerated() {
                XCTAssertEqual((s["uuid"] as! NSNumber).intValue, info.serviceData[i].uuid16, title)
                XCTAssertEqual(hex(s["data"] as! String), info.serviceData[i].data, title)
            }
            let line = row["line"]
            let want: String? = (line is NSNull || line == nil) ? nil : line as? String
            XCTAssertEqual(want, BtrxDeviceInfoText.line(info), title)
        }
    }

    func testAppearanceCategories() {
        let table = json["appearanceCategories"] as! [String: String]
        XCTAssertEqual(table.count, BtrxDeviceInfoText.appearanceCategories.count)
        for (hex, name) in table {
            let value = Int(hex.dropFirst(2), radix: 16)!
            XCTAssertEqual(name, BtrxDeviceInfoText.appearanceCategories[value], hex)
            let info = BtrxDeviceInfo(name: nil, nameShortened: false, txPower: nil, appearance: value, serviceData: [], updatedMs: 0)
            XCTAssertEqual("Appearance: \(name) (0x\(hex.dropFirst(2).uppercased()))", BtrxDeviceInfoText.line(info), hex)
        }
        let unknown = BtrxDeviceInfo(name: nil, nameShortened: false, txPower: nil, appearance: 0x0941, serviceData: [], updatedMs: 0)
        XCTAssertEqual("Appearance: 0x0941", BtrxDeviceInfoText.line(unknown))
    }

    func testTextsMatchTheFixture() {
        let texts = json["texts"] as! [String: String]
        let code = [
            "title": BtrxScan.title, "explanation": BtrxScan.explanation,
            "modeActive": BtrxScan.modeActive, "modePassive": BtrxScan.modePassive,
            "modeNotScanning": BtrxScan.modeNotScanning, "modeUnknown": BtrxScan.modeUnknown,
            "modeMismatchActiveAsked": BtrxScan.modeMismatchActiveAsked,
            "modeMismatchPassiveAsked": BtrxScan.modeMismatchPassiveAsked,
            "waitingForLink": BtrxScan.waitingForLink, "warnNoAck": BtrxScan.warnNoAck,
            "warnRefused": BtrxScan.warnRefused, "warnMismatchPassive": BtrxScan.warnMismatchPassive,
            "warnMismatchActive": BtrxScan.warnMismatchActive,
        ]
        XCTAssertEqual(texts.keys.sorted(), code.keys.sorted())
        for (k, v) in texts { XCTAssertEqual(v, code[k], k) }
    }

    func testActiveScanDefaultsOnWhenNothingIsStored() {
        let name = "btrx.rc28.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        XCTAssertEqual(true, BtrxScan.readActiveScan(defaults))
        defaults.set(false, forKey: BtrxScan.defaultsKey)
        XCTAssertEqual(false, BtrxScan.readActiveScan(defaults))
        defaults.set(true, forKey: BtrxScan.defaultsKey)
        XCTAssertEqual(true, BtrxScan.readActiveScan(defaults))
        XCTAssertEqual("btrx.activeScan", BtrxScan.defaultsKey)
    }

    func testNameLogOmitsAbsentFields() {
        let named = BtrxDeviceInfoParser.parse(adv: hex("0201060a0947616c617879205339020a0403194000"), rsp: [])
        XCTAssertEqual("BTRX name: src=9 name=\"Galaxy S9\" tx=4 appearance=0x0040", BtrxDeviceInfoText.logLine(srcId: 9, info: named))
        let power = BtrxDeviceInfoParser.parse(adv: hex("020106020af4"), rsp: [])
        XCTAssertEqual("BTRX name: src=3 tx=-12", BtrxDeviceInfoText.logLine(srcId: 3, info: power))
    }

    func testStoreMergesRotationDropsTheLeastRecentAndReportsNameChanges() {
        let store = BtrxDeviceInfoStore()
        let galaxy = BtrxDeviceInfoParser.parse(adv: hex("0201060a0947616c617879205339020a0403194000"), rsp: [])
        let power = BtrxDeviceInfoParser.parse(adv: hex("020106020af4"), rsp: [])
        XCTAssertTrue(store.update(srcId: 10, info: galaxy, nowMs: 100))
        XCTAssertFalse(store.update(srcId: 10, info: galaxy, nowMs: 150), "the same name is not logged again")
        XCTAssertFalse(store.update(srcId: 11, info: power, nowMs: 200), "no name, so no log")
        let merged = store.lookup(srcIds: [10, 11])
        XCTAssertEqual("Galaxy S9", merged?.name)
        XCTAssertEqual(false, merged?.nameShortened)
        XCTAssertEqual(-12, merged?.txPower, "11 was updated later and is the TX power to keep")
        XCTAssertEqual(64, merged?.appearance, "appearance stays from 10, the only entry that has it")
        var renamed = galaxy
        renamed.name = "Galaxy S10"
        XCTAssertTrue(store.update(srcId: 10, info: renamed, nowMs: 300))
        XCTAssertEqual("Galaxy S10", store.lookup(srcIds: [11, 10])?.name)
        XCTAssertEqual(4, store.lookup(srcIds: [11, 10])?.txPower, "10's newer TX power replaces 11")
        let a = source(srcId: 10, logicalId: 7)
        let b = source(srcId: 11, logicalId: 7)
        let other = source(srcId: 12, logicalId: 8)
        let none = source(srcId: 13, logicalId: 0)
        XCTAssertEqual([10, 11], BtrxDeviceInfoStore.srcIds(for: a, among: [a, b, other, none]))
        XCTAssertEqual([13], BtrxDeviceInfoStore.srcIds(for: none, among: [none, a]))
        XCTAssertEqual("Galaxy S10", store.lookup(srcIds: BtrxDeviceInfoStore.srcIds(for: b, among: [a, b]))?.name)
        var cleared = galaxy
        cleared.name = nil
        XCTAssertFalse(store.update(srcId: 10, info: cleared, nowMs: 400), "a record with no name does not clear the stored one")
        XCTAssertEqual("Galaxy S10", store.lookup(srcIds: [10])?.name)

        store.clear()
        XCTAssertNil(store.lookup(srcIds: [10, 11]))
        var filler = BtrxDeviceInfo(name: nil, nameShortened: false, txPower: 1, appearance: nil, serviceData: [], updatedMs: 0)
        for i in 1...BtrxDeviceInfoStore.cap {
            filler.txPower = i
            XCTAssertFalse(store.update(srcId: i, info: filler, nowMs: Int64(i)))
        }
        filler.name = "new"
        XCTAssertTrue(store.update(srcId: BtrxDeviceInfoStore.cap + 1, info: filler, nowMs: Int64(BtrxDeviceInfoStore.cap + 1)))
        XCTAssertNil(store.lookup(srcIds: [1]), "the least recently updated id is dropped")
        XCTAssertNotNil(store.lookup(srcIds: [2]))
        XCTAssertEqual("new", store.lookup(srcIds: [BtrxDeviceInfoStore.cap + 1])?.name)
    }

    func testFullDetect2RecordsUpdateTheStoreAndDigestsDoNot() {
        var lines: [String] = []
        let clock = BtrxBearingLayerTests.Clock()
        let layer = BtrxBearingLayer(monoUs: { clock.us }, wallMs: { BtrxBearingLayerTests.wallBaseMs },
                                     log: { _ in }, traceLog: { _ in }, debugLog: { lines.append($0) },
                                     incidentKey: { [UInt8](repeating: 1, count: 16) })
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(), trace: false, linkUp: true))
        let adv = hex("0201060a0947616c617879205339020a0403194000")
        let mac: [UInt8] = [1, 2, 3, 4, 5, 6]
        layer.onFrame(frame(detect2(full: true, mac: mac, addrType: 1, adv: adv, rsp: [], hash: nil)),
                      meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
        let src = BtrxDetect2Fields.podSrcId(macLsbFirst: mac, addrType: 1)
        let info = BtrxDeviceInfoParser.parse(adv: adv, rsp: [])
        XCTAssertEqual([BtrxDeviceInfoText.logLine(srcId: src, info: info)], lines)
        let row = source(srcId: src, logicalId: 4)
        let partner = source(srcId: src &+ 1, logicalId: 4)
        XCTAssertEqual(info.name, layer.deviceInfoFor(source: row, sources: [row])?.name)
        layer.onFrame(frame(detect2(full: false, mac: mac, addrType: 1, adv: [], rsp: [], hash: BtrxDetect2Fields.infoHash(adv: adv, rsp: []))),
                      meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
        XCTAssertEqual(1, lines.count, "a digest does not log or replace the name")
        layer.onFrame(frame(detect2(full: true, mac: mac, addrType: 1, adv: adv, rsp: [], hash: 1)),
                      meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
        XCTAssertEqual(1, lines.count, "a full record with a bad info_hash is not stored")
        XCTAssertEqual("Galaxy S9", layer.deviceInfoFor(source: partner, sources: [partner, row])?.name)
        let signal = layer.signalFor(source: row, sources: [row])
        XCTAssertEqual("Galaxy S9", signal?.name, "a matching digest keeps the name")
        XCTAssertEqual(-64, signal?.rssiPortDbm)
        XCTAssertEqual(-64, signal?.rssiStbdDbm)
        XCTAssertEqual(-64, signal?.peakRssiDbm)
        XCTAssertEqual(2, signal?.hits)
        XCTAssertEqual(BtrxBearingLayerTests.wallBaseMs, signal?.seenMs)
        layer.notePairedPod(node: 9, podId: 9)
        XCTAssertNil(layer.deviceInfoFor(source: row, sources: [row]))
        XCTAssertNil(layer.signalFor(source: row, sources: [row]))
        layer.stop()
    }

    func testAdFixtureFillsTheCAdvertName() {
        for row in rows("ad") {
            let adv = hex(row["adv"] as! String)
            let rsp = hex(row["rsp"] as! String)
            let expect = row["expect"] as! [String: Any]
            let title = row["name"] as! String
            var out = btrx_bearing_advert_t()
            adv.withUnsafeBufferPointer { a in
                rsp.withUnsafeBufferPointer { r in
                    btrx_bearing_advert_from_ad(a.baseAddress, UInt8(min(a.count, 255)),
                                                r.baseAddress, UInt8(min(r.count, 255)), 0, &out)
                }
            }
            let want = expect["name"] is NSNull ? nil : expect["name"] as? String
            if let want {
                XCTAssertEqual(Array(want.utf8), advertName(out), title)
                let short = (out.name_flags & UInt8(BTRX_BEARING_ADV_NAME_SHORT)) != 0
                XCTAssertEqual(expect["nameShortened"] as! Bool, short, title)
            } else {
                XCTAssertEqual(0, out.name_len, title)
                XCTAssertEqual(0, out.name_flags, title)
            }
        }
    }

    func testPushAdvertPassesTheParsedName() throws {
        let clock = BtrxBearingLayerTests.Clock()
        let layer = BtrxBearingLayer(monoUs: { clock.us }, wallMs: { BtrxBearingLayerTests.wallBaseMs },
                                     log: { _ in }, traceLog: { _ in }, debugLog: { _ in },
                                     incidentKey: { [UInt8](repeating: 1, count: 16) })
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(), trace: false, linkUp: true))
        var pushed: [btrx_bearing_advert_t] = []
        layer.onPushAdvert = { pushed.append($0) }
        let adv = hex("0201060a0947616c617879205339020a0403194000")
        let mac: [UInt8] = [1, 2, 3, 4, 5, 6]
        let info = BtrxDeviceInfoParser.parse(adv: adv, rsp: [])
        layer.onFrame(frame(detect2(full: true, mac: mac, addrType: 1, adv: adv, rsp: [], hash: nil)),
                      meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
        XCTAssertEqual(1, pushed.count)
        XCTAssertEqual(Array(info.name!.utf8), advertName(pushed[0]))
        XCTAssertEqual(0, pushed[0].name_flags & UInt8(BTRX_BEARING_ADV_NAME_SHORT))
        pushed.removeAll()
        layer.onFrame(frame(detect2(full: false, mac: mac, addrType: 1, adv: [], rsp: [], hash: BtrxDetect2Fields.infoHash(adv: adv, rsp: []))),
                      meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
        XCTAssertEqual(1, pushed.count, "a digest is still pushed, with no name bytes")
        XCTAssertEqual(0, pushed[0].name_len)
        pushed.removeAll()
        let shortAdv = hex("0201060608506978656c")
        layer.onFrame(frame(detect2(full: true, mac: [9, 8, 7, 6, 5, 4], addrType: 1, adv: shortAdv, rsp: [], hash: nil)),
                      meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
        XCTAssertEqual(Array("Pixel".utf8), advertName(pushed[0]))
        XCTAssertNotEqual(0, pushed[0].name_flags & UInt8(BTRX_BEARING_ADV_NAME_SHORT))
        pushed.removeAll()
        let detect = try BtrxProtocol.decodeFrame(BtrxProtocolTests.example("DETECT"))
        layer.onFrame(detect, meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
        XCTAssertEqual(1, pushed.count)
        XCTAssertEqual(0, pushed[0].name_len, "DETECT 0x70 has no advertising name")
        layer.stop()
    }

    func testDigestKeepsLastKnownFieldsAndUpdatesSignal() {
        let store = BtrxDeviceInfoStore()
        var full = BtrxDeviceInfoParser.parse(adv: hex("0201060a0947616c617879205339020a0403194000"), rsp: [])
        full.serviceData = [BtrxDeviceInfo.ServiceData(uuid16: 0xFE9F, data: [1, 2, 3])]
        full.rssiPortDbm = -60
        full.rssiStbdDbm = -70
        full.peakRssiDbm = -55
        full.hits = 4
        XCTAssertTrue(store.update(srcId: 10, info: full, nowMs: 100))
        store.updateSignal(srcId: 10, rssiPortDbm: nil, rssiStbdDbm: -66, peakRssiDbm: -54, hits: 9, nowMs: 200)
        let kept = store.lookup(srcIds: [10])
        XCTAssertEqual("Galaxy S9", kept?.name)
        XCTAssertEqual(false, kept?.nameShortened)
        XCTAssertEqual(4, kept?.txPower)
        XCTAssertEqual(64, kept?.appearance)
        XCTAssertEqual([1, 2, 3] as [UInt8], kept?.serviceData.first?.data)
        XCTAssertEqual(-60, kept?.rssiPortDbm, "a digest with no port sample keeps the last port RSSI")
        XCTAssertEqual(-66, kept?.rssiStbdDbm)
        XCTAssertEqual(-54, kept?.peakRssiDbm)
        XCTAssertEqual(9, kept?.hits)
        XCTAssertEqual(200, kept?.seenMs)

        var shorter = full
        shorter.name = "Galaxy"
        shorter.nameShortened = true
        shorter.txPower = nil
        shorter.appearance = nil
        shorter.serviceData = []
        XCTAssertFalse(store.update(srcId: 10, info: shorter, nowMs: 300), "a shortened name does not downgrade")
        XCTAssertEqual("Galaxy S9", store.lookup(srcIds: [10])?.name)
        XCTAssertEqual(false, store.lookup(srcIds: [10])?.nameShortened)
        XCTAssertEqual(4, store.lookup(srcIds: [10])?.txPower)
        XCTAssertEqual(64, store.lookup(srcIds: [10])?.appearance)
        XCTAssertEqual(0xFE9F, store.lookup(srcIds: [10])?.serviceData.first?.uuid16)

        var alsoShorter = full
        alsoShorter.name = "Pix"
        alsoShorter.nameShortened = false
        XCTAssertTrue(store.update(srcId: 10, info: alsoShorter, nowMs: 350), "a shorter complete name replaces the stored name")
        XCTAssertEqual("Pix", store.lookup(srcIds: [10])?.name)
        XCTAssertEqual(false, store.lookup(srcIds: [10])?.nameShortened)

        store.updateSignal(srcId: 99, rssiPortDbm: -40, rssiStbdDbm: -41, peakRssiDbm: -39, hits: 2, nowMs: 400)
        let unknown = store.lookup(srcIds: [99])
        XCTAssertNil(unknown?.name)
        XCTAssertNil(unknown?.txPower)
        XCTAssertNil(unknown?.appearance)
        XCTAssertEqual(0, unknown?.serviceData.count)
        XCTAssertEqual(-40, unknown?.rssiPortDbm)
        XCTAssertEqual(-41, unknown?.rssiStbdDbm)
        XCTAssertEqual(-39, unknown?.peakRssiDbm)
        XCTAssertEqual(2, unknown?.hits)
        XCTAssertEqual(400, unknown?.seenMs)

        let partner = store.lookup(srcIds: [99, 10])
        XCTAssertEqual("Pix", partner?.name, "the name stays with the src id that has one")
        XCTAssertEqual(-40, partner?.rssiPortDbm, "99 was updated later and is the port RSSI to keep")
        XCTAssertEqual(2, partner?.hits)
    }

    func testLayerDigestKeepsTheRecordAndRefreshesSignal() {
        var wall: Int64 = 5_000
        let clock = BtrxBearingLayerTests.Clock()
        let layer = BtrxBearingLayer(monoUs: { clock.us }, wallMs: { wall },
                                     log: { _ in }, traceLog: { _ in }, debugLog: { _ in },
                                     incidentKey: { [UInt8](repeating: 1, count: 16) })
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(), trace: false, linkUp: true))
        let adv = hex("06169ffe010203")
        let mac: [UInt8] = [4, 4, 4, 4, 4, 4]
        layer.onFrame(frame(detect2(full: true, mac: mac, addrType: 1, adv: adv, rsp: [], hash: nil, rssiPort: -50, rssiStbd: -80, peakRssi: -48, hitsPort: 3, hitsStbd: 1)),
                      meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
        let src = BtrxDetect2Fields.podSrcId(macLsbFirst: mac, addrType: 1)
        let row = source(srcId: src, logicalId: 2)
        wall = 9_000
        layer.onFrame(frame(detect2(full: false, mac: mac, addrType: 1, adv: [], rsp: [], hash: BtrxDetect2Fields.infoHash(adv: adv, rsp: []),
                                    rssiPort: 127, rssiStbd: -70, peakRssi: -128, hitsPort: 2, hitsStbd: 2)),
                      meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
        let signal = layer.signalFor(source: row, sources: [row])
        XCTAssertNil(signal?.name)
        XCTAssertEqual(0xFE9F, layer.deviceInfoFor(source: row, sources: [row])?.serviceData.first?.uuid16)
        XCTAssertEqual([1, 2, 3] as [UInt8], signal?.serviceData.first?.data)
        XCTAssertEqual(-50, signal?.rssiPortDbm, "127 means no port sample")
        XCTAssertEqual(-70, signal?.rssiStbdDbm)
        XCTAssertEqual(-48, signal?.peakRssiDbm, "-128 means no peak")
        XCTAssertEqual(4, signal?.hits)
        XCTAssertEqual(9_000, signal?.seenMs)
        wall = 12_000
        layer.onFrame(frame(detect2(full: false, mac: mac, addrType: 1, adv: [], rsp: [], hash: 1, rssiPort: -20, rssiStbd: -20, peakRssi: -20, hitsPort: 9, hitsStbd: 9)),
                      meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
        XCTAssertEqual(-50, layer.signalFor(source: row, sources: [row])?.rssiPortDbm, "a digest that disagrees with the cached hash does not move signal")
        XCTAssertEqual(9_000, layer.signalFor(source: row, sources: [row])?.seenMs)
        let other: [UInt8] = [8, 8, 8, 8, 8, 8]
        wall = 15_000
        layer.onFrame(frame(detect2(full: false, mac: other, addrType: 1, adv: [], rsp: [], hash: 7, rssiPort: -33, rssiStbd: -128, peakRssi: 127, hitsPort: 1, hitsStbd: 0)),
                      meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
        let unknownSrc = BtrxDetect2Fields.podSrcId(macLsbFirst: other, addrType: 1)
        let unknown = source(srcId: unknownSrc, logicalId: 0)
        let only = layer.signalFor(source: unknown, sources: [unknown])
        XCTAssertNil(only?.name)
        XCTAssertNil(only?.txPower)
        XCTAssertEqual(0, only?.serviceData.count)
        XCTAssertEqual(-33, only?.rssiPortDbm)
        XCTAssertNil(only?.rssiStbdDbm)
        XCTAssertNil(only?.peakRssiDbm)
        XCTAssertEqual(1, only?.hits)
        XCTAssertEqual(15_000, only?.seenMs)
        layer.stop()
    }

    private func source(srcId: Int, logicalId: Int) -> BtrxBearingSource {
        BtrxBearingSource(index: 0, key: UInt64(srcId), shortID: "x", provisional: false, devClass: 1, rgb: 0, flags: 0,
                          firstHeardUs: 0, lastHeardUs: 0, reportsIn: 0, reportsUsed: 0, reportsInWindow: 0,
                          peakAlpha: 0, estimate: nil, latestRay: nil, srcId: srcId, logicalId: logicalId)
    }

    private func frame(_ payload: [UInt8]) -> BtrxProtocol.Frame {
        BtrxProtocol.Frame(version: 1, type: BtrxProtocol.DETECT2, seq: 1, podId: 1, flags: 0, payload: payload)
    }

    private func meta(_ clock: BtrxBearingLayerTests.Clock) -> BtrxRadioMeta {
        BtrxRadioMeta(fromNode: 2, toNode: 1, rxRssi: -60, rxSnr: 8, arrivalMs: BtrxBearingLayerTests.wallBaseMs, backlog: false)
    }

    private func advertName(_ a: btrx_bearing_advert_t) -> [UInt8] {
        let n = Int(a.name_len)
        return withUnsafeBytes(of: a.name) { Array($0.prefix(n)) }
    }

    /// One DETECT2 record. `hash` nil uses the firmware hash of adv+rsp so the record is accepted.
    private func detect2(full: Bool, mac: [UInt8], addrType: Int, adv: [UInt8], rsp: [UInt8], hash: Int?,
                         rssiPort: Int = -64, rssiStbd: Int = -64, peakRssi: Int = -64, hitsPort: Int = 1, hitsStbd: Int = 1) -> [UInt8] {
        let info = hash ?? BtrxDetect2Fields.infoHash(adv: adv, rsp: rsp)
        var body = [UInt8]()
        body.append(UInt8((addrType & 0x03) | (full ? BtrxProtocol.D2_FULL : 0)))
        body.append(contentsOf: mac.prefix(6))
        while body.count < 7 { body.append(0) }
        body.append(UInt8(info & 0xFF))
        body.append(UInt8((info >> 8) & 0xFF))
        body.append(contentsOf: [0, 0, 0])
        body.append(UInt8(bitPattern: Int8(clamping: rssiPort)))
        body.append(UInt8(bitPattern: Int8(clamping: rssiStbd)))
        body.append(UInt8(bitPattern: Int8(clamping: peakRssi)))
        body.append(UInt8(clamping: hitsPort))
        body.append(UInt8(clamping: hitsStbd))
        if full {
            body.append(UInt8(adv.count))
            body.append(contentsOf: adv)
            body.append(UInt8(rsp.count))
            body.append(contentsOf: rsp)
        }
        var header = [UInt8](repeating: 0, count: BtrxProtocol.DETECT2_HDR_LEN)
        header[10] = 1
        header[11] = 1
        return header + [UInt8(body.count)] + body
    }
}
