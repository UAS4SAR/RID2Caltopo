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

    private func source(srcId: Int, logicalId: Int) -> BtrxBearingSource {
        BtrxBearingSource(index: 0, key: UInt64(srcId), shortID: "x", provisional: false, devClass: 1, rgb: 0, flags: 0,
                          firstHeardUs: 0, lastHeardUs: 0, reportsIn: 0, reportsUsed: 0, reportsInWindow: 0,
                          peakAlpha: 0, estimate: nil, latestRay: nil, srcId: srcId, logicalId: logicalId)
    }

    private func advertName(_ a: btrx_bearing_advert_t) -> [UInt8] {
        let n = Int(a.name_len)
        return withUnsafeBytes(of: a.name) { Array($0.prefix(n)) }
    }
}

