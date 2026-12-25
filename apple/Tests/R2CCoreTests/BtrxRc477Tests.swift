import XCTest
import CBtrxBearing
@testable import R2CCore

/// Build 477: category rank, list order, label text, link-age wording, focus panel removed.
final class BtrxRc477Tests: XCTestCase {
    func testCategoryRankAndIconKey() {
        XCTAssertEqual(BtrxRc477.categoryRank(BtrxCategory.phone), 0)
        XCTAssertEqual(BtrxRc477.categoryRank(BtrxCategory.tablet), 1)
        XCTAssertEqual(BtrxRc477.categoryRank(BtrxCategory.watch), 2)
        XCTAssertEqual(BtrxRc477.categoryRank(BtrxCategory.hearing), 3)
        XCTAssertEqual(BtrxRc477.categoryRank(BtrxCategory.ear), 4)
        XCTAssertEqual(BtrxRc477.categoryRank(BtrxCategory.other), 5)
        XCTAssertEqual(BtrxRc477.categoryRank(BtrxCategory.unknown), 6)
        XCTAssertEqual(BtrxRc477.categoryRank("not-a-category"), 6)
        XCTAssertEqual(BtrxRc477.iconKey(BtrxCategory.phone), .phone)
        XCTAssertEqual(BtrxRc477.iconKey(BtrxCategory.tablet), .tablet)
        XCTAssertEqual(BtrxRc477.iconKey(BtrxCategory.watch), .watch)
        XCTAssertEqual(BtrxRc477.iconKey(BtrxCategory.hearing), .hearing)
        XCTAssertEqual(BtrxRc477.iconKey(BtrxCategory.ear), .earphones)
        XCTAssertEqual(BtrxRc477.iconKey(BtrxCategory.other), .unknown)
        XCTAssertEqual(BtrxRc477.iconKey(BtrxCategory.unknown), .unknown)
        XCTAssertEqual(BtrxRc477.symbol(.phone), "iphone")
        XCTAssertEqual(BtrxRc477.symbol(.tablet), "ipad")
        XCTAssertEqual(BtrxRc477.symbol(.watch), "applewatch")
        XCTAssertEqual(BtrxRc477.symbol(.hearing), "ear")
        XCTAssertEqual(BtrxRc477.symbol(.earphones), "headphones")
        XCTAssertEqual(BtrxRc477.symbol(.unknown), "questionmark")
        XCTAssertTrue(BtrxRc477.highlighted(BtrxCategory.phone))
        XCTAssertTrue(BtrxRc477.highlighted(BtrxCategory.ear))
        XCTAssertFalse(BtrxRc477.highlighted(BtrxCategory.other))
        XCTAssertFalse(BtrxRc477.highlighted(BtrxCategory.unknown))
    }

    func testLabelPriorityUsesCategoryInsideATierAndTiersStillDominate() {
        let phone = BtrxBearingView.labelPriority(src(1, reports: 3), focusKey: 0, focusActive: false, category: BtrxCategory.phone)
        let watch = BtrxBearingView.labelPriority(src(2, reports: 90), focusKey: 0, focusActive: false, category: BtrxCategory.watch)
        let unknown = BtrxBearingView.labelPriority(src(3, reports: 90), focusKey: 0, focusActive: false, category: BtrxCategory.unknown)
        XCTAssertGreaterThan(phone, watch)
        XCTAssertGreaterThan(watch, unknown)
        let focused = BtrxBearingView.labelPriority(src(4, reports: 1), focusKey: 4, focusActive: true, category: BtrxCategory.unknown)
        let pinnedPhone = BtrxBearingView.labelPriority(src(5, reports: 99, pinned: true), focusKey: 0, focusActive: false, category: BtrxCategory.phone)
        XCTAssertGreaterThan(focused, pinnedPhone)
        XCTAssertGreaterThan(pinnedPhone, phone)
    }

    func testRankSignalsOrdersByCategoryInsideTheLiveBucket() {
        let now: Int64 = 100_000_000
        let loudWatch = src(1, rssi: -40, last: now)
        let quietPhone = src(2, rssi: -80, last: now)
        let olderPhone = src(3, rssi: -20, last: now - 40_000_000)
        let cats: [UInt64: String] = [1: BtrxCategory.watch, 2: BtrxCategory.phone, 3: BtrxCategory.phone]
        XCTAssertEqual(BtrxSignalsOrder.rank([quietPhone, loudWatch], nowUs: now).map(\.key), [1, 2])
        XCTAssertEqual(BtrxSignalsOrder.rank([loudWatch, olderPhone, quietPhone], nowUs: now, categories: cats).map(\.key), [2, 1, 3])
    }

    func testFrozenOrderIgnoresCategoryUntilRefresh() {
        let now: Int64 = 100_000_000
        let watch = src(1, rssi: -40, last: now)
        let phone = src(2, rssi: -80, last: now)
        let ranked = BtrxSignalsOrder.rank([watch, phone], nowUs: now, categories: [1: BtrxCategory.watch, 2: BtrxCategory.phone]).map(\.key)
        XCTAssertEqual(ranked, [2, 1])
        let order = BtrxRc39Display.SignalsOrder(keys: [1, 2])
        XCTAssertEqual(order.merge(ranked).keys, [1, 2])
        XCTAssertEqual(order.refresh(ranked).keys, ranked)
    }

    func testNameRuleLocalNameThenMakerCategoryThenHash() {
        let watchInfo = BtrxDeviceInfo(name: nil, nameShortened: false, txPower: nil, appearance: 0x00C0, serviceData: [], updatedMs: 0)
        var full = watch()
        full.shortLabel = "Garmin watch/0x10-1"
        XCTAssertEqual(BtrxRc477.labelName(full, info: watchInfo), "Garmin watch")
        XCTAssertEqual(BtrxRc477.shownLabel(full, info: watchInfo), "Garmin watch/0x10-1")
        XCTAssertEqual(BtrxCategory.logLabel(full, info: watchInfo), "Garmin watch/0x10-1")
        var numbered = watch()
        numbered.shortLabel = "Garmin watch/0x10-1 #2"
        XCTAssertEqual(BtrxRc477.labelName(numbered, info: watchInfo), "Garmin watch #2")
        XCTAssertEqual(BtrxRc477.shownLabel(numbered, info: watchInfo), "Garmin watch/0x10-1 #2")
        let named = BtrxDeviceInfo(name: "  Ada  ", nameShortened: false, txPower: nil, appearance: 0x00C0, serviceData: [], updatedMs: 0)
        var advertised = watch()
        advertised.shortLabel = "Ada #2"
        XCTAssertEqual(BtrxRc477.labelName(advertised, info: named), "Ada #2")
        XCTAssertEqual(BtrxRc477.shownLabel(advertised, info: named), "Ada #2")
        var makerOnly = watch()
        makerOnly.shortLabel = "Garmin/0x10-1"
        XCTAssertEqual(BtrxRc477.labelName(makerOnly, info: nil), "Garmin")
        XCTAssertEqual(BtrxRc477.shownLabel(makerOnly, info: nil), "Garmin/0x10-1")
        XCTAssertFalse(BtrxRc477.labelName(makerOnly, info: nil).contains("@"))
        let phoneInfo = BtrxDeviceInfo(name: nil, nameShortened: false, txPower: nil, appearance: 0x0040, serviceData: [], updatedMs: 0)
        let phone = bare(shortID: "AbCdEf")
        XCTAssertEqual(BtrxRc477.labelName(phone, info: phoneInfo), "phone")
        XCTAssertEqual(BtrxRc477.shownLabel(phone, info: phoneInfo), "phone/#0010-1")
        var hash = bare(shortID: "AbCdEf")
        hash.instance = 2
        hash.linkState = BtrxIdentText.linkTentative
        let expected = BtrxIdentText.formatName(make: 0, modelKind: BtrxIdentText.modelNone, model: 0, instance: 2,
                                                tentative: true, srcId: 0x10, shortId: "AbCdEf")
        XCTAssertEqual(expected, "@AbCdEf/#0010-2~")
        XCTAssertEqual(BtrxRc477.hashName(hash), expected)
        XCTAssertEqual(BtrxRc477.labelName(hash, info: nil), expected)
        XCTAssertEqual(BtrxRc477.shownLabel(hash, info: nil), expected)
        XCTAssertFalse(BtrxRc477.labelName(hash, info: nil).contains("unknown"))
    }

    func testMapLabelIsOneLineOfNameDbmAndTrend() {
        XCTAssertEqual(BtrxRc477.mapLabelText(name: "Ada", rssiDbm: -61, trend: .stronger), "Ada · -61 dBm ▲")
        XCTAssertEqual(BtrxRc477.mapLabelText(name: "Ada", rssiDbm: -61, trend: .weaker), "Ada · -61 dBm ▼")
        XCTAssertEqual(BtrxRc477.mapLabelText(name: "Ada", rssiDbm: -61, trend: .steady), "Ada · -61 dBm")
        XCTAssertEqual(BtrxRc477.mapLabelText(name: "Ada", rssiDbm: -61, trend: .unknown), "Ada · -61 dBm")
        XCTAssertEqual(BtrxRc477.mapLabelText(name: "Ada", rssiDbm: nil, trend: .stronger), "Ada ▲")
        let unknown = BtrxRc477.mapLabelText(name: "Ada", rssiDbm: nil, trend: .unknown)
        XCTAssertEqual(unknown, "Ada")
        XCTAssertFalse(unknown.contains("dBm"))
        let line = BtrxRc477.mapLabelText(name: "Ada", rssiDbm: -61, trend: .stronger)
        XCTAssertFalse(line.contains("rpt"))
        XCTAssertFalse(line.contains("reports"))
        XCTAssertEqual(BtrxRc477.labelBackground(BtrxCategory.phone), BtrxRc477.labelBgPriority)
        XCTAssertEqual(BtrxRc477.labelBackground(BtrxCategory.ear), BtrxRc477.labelBgPriority)
        XCTAssertEqual(BtrxRc477.labelBackground(BtrxCategory.other), BtrxRc477.labelBg)
        XCTAssertEqual(BtrxRc477.labelBackground(BtrxCategory.unknown), BtrxRc477.labelBg)
    }

    func testLabelLayoutSpreadsOuterRingsWithoutMovingHigherPriority() {
        func item(_ id: Int64, _ priority: Int, _ width: Float = 80) -> BtrxLabelLayout.Item {
            BtrxLabelLayout.Item(id: id, anchorX: 100, anchorY: 100, width: width, height: 16, priority: priority)
        }
        let top = item(1, 50)
        let alone = BtrxLabelLayout.place([top], obstacles: [], gap: 8, margin: 2)
        XCTAssertEqual(alone[1]?.spot, 0)
        XCTAssertEqual(alone[1]?.ring, 1)
        let with = BtrxLabelLayout.place([top] + (2...8).map { item(Int64($0), 10) }, obstacles: [], gap: 8, margin: 2)
        XCTAssertEqual(with[1], alone[1])
        XCTAssertTrue(with.values.contains { $0.ring > 1 })
        XCTAssertTrue(with.values.allSatisfy { (1...BtrxLabelLayout.rings).contains($0.ring) })
        let boxes = Array(with.values.map(\.box))
        for i in boxes.indices {
            for j in boxes.indices where j > i { XCTAssertFalse(boxes[i].overlaps(boxes[j], margin: 2)) }
        }
        let six = BtrxLabelLayout.place((1...6).map { item(Int64($0), 100 - $0, 60) }, obstacles: [], gap: 8, margin: 2)
        XCTAssertEqual(six.count, 6)
        let sixBoxes = Array(six.values.map(\.box))
        for i in sixBoxes.indices {
            for j in sixBoxes.indices where j > i { XCTAssertFalse(sixBoxes[i].overlaps(sixBoxes[j], margin: 2)) }
        }
        let tie = BtrxLabelLayout.place([item(2, 5), item(1, 5)], obstacles: [], gap: 8, margin: 2)
        XCTAssertEqual(tie, BtrxLabelLayout.place([item(1, 5), item(2, 5)], obstacles: [], gap: 8, margin: 2))
        XCTAssertEqual(tie[1]?.spot, 0)
        XCTAssertEqual(tie[1]?.ring, 1)
        let nine = (1...9).map { BtrxLabelLayout.Item(id: Int64($0), anchorX: 300, anchorY: 300, width: 150, height: 16, priority: 100 - $0) }
        let spread = BtrxLabelLayout.place(nine, obstacles: [], gap: 8, margin: 2)
        XCTAssertEqual(spread[1]?.ring, 1)
        XCTAssertEqual(spread[5]?.ring, 2)
        XCTAssertEqual(spread[7]?.ring, 4)
        XCTAssertEqual(spread[8]?.ring, 4)
        XCTAssertNil(spread[9])
        let boxed = BtrxLabelLayout.Item(id: 1, anchorX: 100, anchorY: 100, width: 80, height: 16, priority: 5)
        let wall = BtrxLabelLayout.Box(left: 0, top: 0, right: 400, bottom: 400)
        XCTAssertNil(BtrxLabelLayout.place([boxed], obstacles: [wall], gap: 8, margin: 2)[1])
    }

    func testLeaderShownAtFiftyFeetAndNotForNonFinite() {
        XCTAssertTrue(BtrxRc477.leaderShown(15.24))
        XCTAssertTrue(BtrxRc477.leaderShown(0))
        XCTAssertFalse(BtrxRc477.leaderShown(15.25))
        XCTAssertFalse(BtrxRc477.leaderShown(.nan))
        XCTAssertFalse(BtrxRc477.leaderShown(.infinity))
        XCTAssertFalse(BtrxRc477.leaderShown(-.infinity))
        XCTAssertTrue(BtrxRc477.estimateLeader(plusMinus2sM: 15.24, distancePt: 6))
        XCTAssertFalse(BtrxRc477.estimateLeader(plusMinus2sM: 15.24, distancePt: 5.9))
        XCTAssertFalse(BtrxRc477.estimateLeader(plusMinus2sM: 15.25, distancePt: 40))
        XCTAssertFalse(BtrxRc477.estimateLeader(plusMinus2sM: .nan, distancePt: 40))
        XCTAssertFalse(BtrxRc477.ellipseLeader(12))
        XCTAssertTrue(BtrxRc477.ellipseLeader(12.1))
        XCTAssertFalse(BtrxRc477.ellipseLeader(.nan))
    }

    func testMapHasOneLabelStyle() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("App/RIDTrackMapView.swift")
        let ui = try String(contentsOf: url, encoding: .utf8)
        XCTAssertFalse(ui.contains("drawCenteredLines"))
        XCTAssertTrue(ui.contains("BtrxRc477.mapLabelText"))
        let android = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("app/src/main/java/org/ncssar/rid2caltopo/video/BtrxBearingMapOverlay.kt")
        let overlay = try String(contentsOf: android, encoding: .utf8)
        XCTAssertFalse(overlay.contains("centerBg"))
        XCTAssertFalse(overlay.contains("ell.lines"))
    }

    func testClueTextSkipsUnknownFieldsAndClampsTheRing() {
        XCTAssertEqual(BtrxRc477.clueTitle("Garmin watch/0x10"), "BTRX: Garmin watch/0x10")
        let sparse = BtrxRc477.clueDescription(BtrxRc477.ClueText(category: "unknown", timeText: "noon"))
        XCTAssertFalse(sparse.contains("unknown"))
        XCTAssertFalse(sparse.contains("Maker"))
        XCTAssertFalse(sparse.contains("Category"))
        XCTAssertFalse(sparse.contains("RSSI"))
        XCTAssertFalse(sparse.contains("accuracy"))
        XCTAssertFalse(sparse.contains("address changes"))
        XCTAssertTrue(sparse.contains(BtrxRc477.notAGpsFix))
        XCTAssertTrue(sparse.contains("Time: noon"))
        XCTAssertFalse(sparse.lowercased().contains("life"))
        XCTAssertFalse(sparse.lowercased().contains("proximity alert"))
        BtrxSigTables.install("S\tBEEF\tBeacon\n")
        let text = BtrxRc477.ClueText(
            maker: "Garmin", category: BtrxCategory.watch, advertisedName: "  Ada  ",
            serviceUuids: [0xBEEF, 0xBEE0, 0], appearance: 0x00C0, addressChanges: 2,
            lastRssiDbm: -61, maxRssiDbm: -40, reports: 4, plusMinus2sM: 3.2, timeText: "noon")
        let full = BtrxRc477.clueDescription(text, units: .metric)
        XCTAssertTrue(full.contains("Maker: Garmin"))
        XCTAssertTrue(full.contains("Category: watch"))
        XCTAssertTrue(full.contains("Advertised name: Ada"))
        XCTAssertTrue(full.contains("Services: 0xBEE0, Beacon"))
        XCTAssertTrue(full.contains("Appearance: watch (0x00C0)"))
        XCTAssertTrue(full.contains("same device continued across 2 address changes"))
        XCTAssertTrue(full.contains("RSSI last -61 dBm, max -40 dBm, 4 reports"))
        XCTAssertTrue(full.contains("estimated, accuracy about ±3 m (2 sigma)"))
        XCTAssertTrue(full.contains("accuracy ring ±5 m"))
        XCTAssertFalse(full.lowercased().contains("life"))
        XCTAssertFalse(full.lowercased().contains("proximity alert"))
        XCTAssertFalse(full.contains("latitude"))
        let wide = BtrxRc477.clueDescription(BtrxRc477.ClueText(plusMinus2sM: 2500), units: .metric)
        XCTAssertTrue(wide.contains("±2500 m (2 sigma)"))
        XCTAssertTrue(wide.contains("accuracy ring ±2000 m"))
        let imperial = BtrxRc477.clueDescription(text, units: .imperial)
        XCTAssertTrue(imperial.contains("estimated, accuracy about ±10 ft (2 sigma)"))
        XCTAssertTrue(imperial.contains("accuracy ring ±16 ft"))
        let wideFeet = BtrxRc477.clueDescription(BtrxRc477.ClueText(plusMinus2sM: 2500), units: .imperial)
        XCTAssertTrue(wideFeet.contains("±8202 ft (2 sigma)"))
        XCTAssertTrue(wideFeet.contains("accuracy ring ±6562 ft"))
        XCTAssertEqual(BtrxRc477.ringRadiusM(0), 5)
        XCTAssertEqual(BtrxRc477.ringRadiusM(4.9), 5)
        XCTAssertEqual(BtrxRc477.ringRadiusM(15.24), 15.24, accuracy: 0.001)
        XCTAssertEqual(BtrxRc477.ringRadiusM(2001), 2000)
        XCTAssertTrue(BtrxRc477.ringRadiusM(.nan).isNaN)
        XCTAssertTrue(BtrxRc477.ringRadiusM(.infinity).isNaN)
        XCTAssertTrue(BtrxRc477.ringRadiusM(-1).isNaN)
        XCTAssertEqual(BtrxRc477.addressChangeCounts([(1, 2), (2, 3)])[3], Optional(2))
        XCTAssertEqual(BtrxRc477.addressChangeCounts([(1, 2), (4, 2)])[2], Optional(2))
        XCTAssertTrue(BtrxRc477.addressChangeCounts([]).isEmpty)
    }

    func testLinkAgeText() throws {
        XCTAssertEqual(BtrxRc477.linkAgeText(0xFFFF), BtrxRc477.linkAgeNone)
        XCTAssertEqual(BtrxRc477.linkAgeText(0), "0")
        XCTAssertEqual(BtrxRc477.linkAgeText(12), "12")
        let line = try BtrxFrameLog.describe(BtrxProtocol.HEALTH, hex("0a00000000010300000000ffff00fc000000000000ecffffff0000000001"))
        XCTAssertTrue(line.contains("b_link_age_s=\(BtrxRc477.linkAgeNone)"))
        XCTAssertFalse(line.contains("b_link_age_s=never"))
        let numeric = try BtrxFrameLog.describe(BtrxProtocol.HEALTH, hex("0a00000000010300000000040000fc000000000000ecffffff0000000001"))
        XCTAssertTrue(numeric.contains("b_link_age_s=4"))
    }

    func testFocusPanelIsGone() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("App/DeskPodView.swift")
        let ui = try String(contentsOf: url, encoding: .utf8)
        XCTAssertFalse(ui.contains("func focusLine"))
        XCTAssertFalse(ui.contains("BtrxRc33TopCenter"))
    }

    private func bare(shortID: String) -> BtrxBearingSource {
        BtrxBearingSource(
            index: 0, key: 1, shortID: shortID, provisional: false, devClass: 0, rgb: 0, flags: 0,
            firstHeardUs: 0, lastHeardUs: 0, reportsIn: 1, reportsUsed: 1, reportsInWindow: 1,
            peakAlpha: 1, estimate: nil, latestRay: nil, srcId: 0x10, companyId: 0, make: 0,
            modelKind: BtrxIdentText.modelNone, model: 0, instance: 1)
    }

    private func watch() -> BtrxBearingSource {
        BtrxBearingSource(
            index: 0, key: 1, shortID: "G", provisional: false, devClass: 2, rgb: 0, flags: 0,
            firstHeardUs: 0, lastHeardUs: 0, reportsIn: 1, reportsUsed: 1, reportsInWindow: 1,
            peakAlpha: 1, estimate: nil, latestRay: nil, srcId: 1, companyId: 0x0087, make: 0x0087,
            modelKind: BtrxIdentText.modelMfgType, model: 0x10, instance: 1)
    }

    private func src(_ key: UInt64, reports: Int = 3, pinned: Bool = false, focusMatch: Bool = false, rssi: Int = -60, last: Int64 = 0) -> BtrxBearingSource {
        let est = BtrxBearingEstimate(lat: 39, lon: -121, axisMajor1sM: 9, axisMinor1sM: 4, axisMajorDeg: 30,
                                      ambiguous: false, secondLat: 0, secondLon: 0, secondMass: 0)
        return BtrxBearingSource(
            index: 0, key: key, shortID: "s\(key)", provisional: false, devClass: 1, rgb: 0, flags: 0,
            firstHeardUs: last, lastHeardUs: last, reportsIn: reports, reportsUsed: reports, reportsInWindow: reports,
            peakAlpha: 1, estimate: est, latestRay: nil, srcId: Int(key), lastRssiDbm: rssi, pinned: pinned, focusMatch: focusMatch)
    }

    private func hex(_ s: String) -> [UInt8] {
        stride(from: 0, to: s.count, by: 2).map { i in
            let start = s.index(s.startIndex, offsetBy: i)
            let end = s.index(start, offsetBy: 2)
            return UInt8(s[start..<end], radix: 16)!
        }
    }

    func testBtrxClueIncludesPilotDesignatorAndTrackLabel() {
        let body = BtrxRc477.clueDescription(
            BtrxRc477.ClueText(maker: "Garmin", lastRssiDbm: -80, maxRssiDbm: -71, reports: 147, timeText: "2:52 PM PST"))
        let out = BtrxRc477.withAircraftIdentity(body, pilot: "Ken", designator: "1sar7DjMtrc4td", trackLabel: "1sar7DjMtrc4td_144729Dec24")
        let lines = out.split(separator: "\n", omittingEmptySubsequences: false).map(String.init)
        XCTAssertEqual(lines[0], "found by: Ken")
        XCTAssertEqual(lines[1], "Designator: 1sar7DjMtrc4td")
        XCTAssertEqual(lines[2], "Track label: 1sar7DjMtrc4td_144729Dec24")
        XCTAssertEqual(lines.dropFirst(3).joined(separator: "\n"), body)
        XCTAssertEqual(BtrxRc477.withAircraftIdentity(out, pilot: "Ken", designator: "1sar7DjMtrc4td", trackLabel: "1sar7DjMtrc4td_144729Dec24"), out)
    }

    func testBtrxClueOmitsBlankAircraftIdentity() {
        let body = "Maker: Garmin\nEstimated from BTRX bearings; not a GPS fix of the device"
        XCTAssertEqual(BtrxRc477.withAircraftIdentity(body, pilot: nil, designator: nil, trackLabel: nil), body)
        XCTAssertEqual(BtrxRc477.withAircraftIdentity(body, pilot: "  ", designator: "", trackLabel: " \n"), body)
        let partial = BtrxRc477.withAircraftIdentity(body, pilot: "", designator: "1sar7DjMtrc4td", trackLabel: nil)
        XCTAssertEqual(partial, "Designator: 1sar7DjMtrc4td\n" + body)
        XCTAssertFalse(partial.contains("found by"))
        XCTAssertFalse(partial.contains("Track label"))
        XCTAssertEqual(BtrxRc477.withAircraftIdentity(body, pilot: " Ken ", designator: nil, trackLabel: "  "), "found by: Ken\n" + body)
    }
}
