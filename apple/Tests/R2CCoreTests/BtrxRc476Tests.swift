import XCTest
@testable import R2CCore

final class BtrxRc476Tests: XCTestCase {
    private let quietLast: Int64 = 100_000_000
    private var now: Int64 { quietLast + 9_000_000 }

    func testServiceUuidQuietMergesOntoTheOneClearCandidate() {
        var quiet = svc(1, "0xFEFE-1", 0xFEFE)
        quiet.logicalId = 42
        quiet.rgb = 7
        quiet.instance = 3
        let next = svc(2, "0xFEFE-2", 0xFEFE)
        let step = tick(quiet, next)
        XCTAssertEqual(step.focusKey, next.key)
        XCTAssertEqual(step.pinpointSrc, next.srcId)
        XCTAssertEqual(step.fresh.count, 1)
        XCTAssertTrue(step.logs.contains { $0.hasPrefix("BBROTATE merge quiet=0xFEFE-1 to=0xFEFE-2 score=") })
        var sources = [quiet, next]
        BtrxRc476.apply(&sources, carries: step.carries, revived: step.revived)
        let carried = sources[1]
        let old = sources[0]
        XCTAssertEqual(carried.shortLabel, "0xFEFE-1")
        XCTAssertEqual(carried.logicalId, 42)
        XCTAssertEqual(carried.rgb, 7)
        XCTAssertEqual(carried.instance, 3)
        XCTAssertEqual(old.linkState, BtrxIdentText.linkSuperseded)
    }

    func testADifferentServiceUuidDoesNotMerge() {
        let step = tick(svc(1, "0xFEFE-1", 0xFEFE), svc(2, "0xFEFD-2", 0xFEFD))
        XCTAssertTrue(step.fresh.isEmpty)
        XCTAssertTrue(step.logs.contains { $0.contains("rej_class=") })
    }

    func testNoMakeAndNoModelDoNotMerge() {
        var quiet = svc(1, "bare-1", 0)
        var next = svc(2, "bare-2", 0)
        quiet.modelKind = 0; quiet.model = 0; quiet.companyId = 0; quiet.make = 0
        next.modelKind = 0; next.model = 0; next.companyId = 0; next.make = 0
        XCTAssertTrue(tick(quiet, next).fresh.isEmpty)
    }

    func testOneWinnerMergesAndTwoCloseCandidatesStaySeparate() {
        let one = tick(samsung(1, "Samsung/0x42-1"), samsung(2, "Samsung/0x42-2"))
        XCTAssertEqual(one.fresh.count, 1)
        let quiet = samsung(1, "Samsung/0x42-1")
        let tie = BtrxRc476.Book().tick(sources: [quiet, samsung(2, "Samsung/0x42-a"), samsung(3, "Samsung/0x42-b")],
                                        nowUs: now, focusKey: quiet.key, pinpointSrc: 0)
        XCTAssertTrue(tie.fresh.isEmpty)
        XCTAssertTrue(tie.logs.contains { $0.hasPrefix("BBROTATE ambiguous quiet=Samsung/0x42-1 n=2 ") })
    }

    func testUserMuteBlocksTheMergeAndPinpointTempMutesFollowTheNewAddress() {
        let quiet = samsung(1, "Samsung/0x42-1")
        let next = samsung(2, "Samsung/0x42-2")
        let blocked = BtrxRc476.Book().tick(sources: [quiet, next], nowUs: now, focusKey: quiet.key, pinpointSrc: 0,
                                            userMutedSrc: [quiet.srcId])
        XCTAssertTrue(blocked.fresh.isEmpty)
        let step = tick(quiet, next)
        var p = BtrxPodMutePlanner()
        let sources = [
            mute(9, BtrxPodMuteSync.prioUser),
            mute(quiet.srcId, nil),
            mute(next.srcId, nil, rssi: -55),
            mute(3, nil, rssi: -60),
        ]
        p.armPinpointTemp(target: quiet.srcId)
        _ = p.push(nowMs: 0, sources: sources)
        p.armPinpointTemp(target: step.pinpointSrc)
        _ = p.push(nowMs: 1_000, sources: sources)
        XCTAssertFalse(p.tempSrcIds().contains(step.pinpointSrc))
        XCTAssertEqual(p.keptIds(), Set([9]))
    }

    func testDifferingKnownCategoriesDoNotMergeAndAnUnknownCandidateStillCan() {
        let quiet = samsung(1, "Samsung/0x42-1")
        let next = samsung(2, "Samsung/0x42-2")
        let phone = BtrxRc476.MatchInfo(category: BtrxCategory.phone)
        let watch = BtrxRc476.MatchInfo(category: BtrxCategory.watch)
        let split = BtrxRc476.Book().tick(sources: [quiet, next], nowUs: now, focusKey: quiet.key, pinpointSrc: 0,
                                          info: [quiet.key: phone, next.key: watch])
        XCTAssertTrue(split.fresh.isEmpty)
        let open = BtrxRc476.Book().tick(sources: [quiet, next], nowUs: now, focusKey: quiet.key, pinpointSrc: 0,
                                         info: [quiet.key: phone, next.key: BtrxRc476.MatchInfo()])
        XCTAssertEqual(open.fresh.count, 1)
    }

    func testHearingTheOldAddressAgainDoesNotUndoTheMerge() {
        let book = BtrxRc476.Book()
        let quiet = samsung(1, "Samsung/0x42-1")
        let next = samsung(2, "Samsung/0x42-2")
        let first = book.tick(sources: [quiet, next], nowUs: now, focusKey: quiet.key, pinpointSrc: 0)
        XCTAssertEqual(first.fresh.count, 1)
        let heard = samsung(1, "Samsung/0x42-1", last: now)
        let again = book.tick(sources: [heard, next], nowUs: now, focusKey: next.key, pinpointSrc: 0)
        XCTAssertTrue(again.logs.contains("BBROTATE revive quiet=Samsung/0x42-1"))
        XCTAssertTrue(again.fresh.isEmpty)
        var sources = [heard, next]
        BtrxRc476.apply(&sources, carries: again.carries, revived: again.revived)
        XCTAssertEqual(sources[0].linkState, 0)
        XCTAssertEqual(sources[1].shortLabel, "Samsung/0x42-1")
        let third = book.tick(sources: [heard, next], nowUs: now, focusKey: next.key, pinpointSrc: 0)
        XCTAssertFalse(third.logs.contains { $0.hasPrefix("BBROTATE revive") })
    }

    func testSigTablesResolveMakersServicesAndMembers() {
        BtrxSigTables.loadBundled()
        let sizes = BtrxSigTables.sizes()
        XCTAssertEqual(sizes?.companies, 4087)
        XCTAssertEqual(sizes?.services, 76)
        XCTAssertEqual(sizes?.members, 732)
        XCTAssertEqual(sizes?.bytes, 135900)
        XCTAssertTrue(BtrxSigTables.company(0x0075)?.contains("Samsung") == true)
        XCTAssertEqual(BtrxMakers.named(0x0075), "Samsung")
        XCTAssertEqual(BtrxMakers.named(0x004C), "Apple")
        XCTAssertEqual(BtrxSigTables.service(0x1854), "Hearing Access")
        XCTAssertEqual(BtrxSigTables.member(0xFDF0), "Google LLC")
    }

    func testCategoryUsesAppearanceFirstThenHearingUuids() {
        XCTAssertEqual(BtrxCategory.of(appearance: 0x0040, uuids: [BtrxCategory.uuidHearingAccess], devClass: 0), BtrxCategory.phone)
        XCTAssertEqual(BtrxCategory.of(appearance: nil, uuids: [BtrxCategory.uuidHearingAccess], devClass: 0), BtrxCategory.hearing)
        XCTAssertEqual(BtrxCategory.of(appearance: nil, uuids: [BtrxCategory.uuidAsha], devClass: 0), BtrxCategory.hearing)
        XCTAssertEqual(BtrxCategory.of(appearance: nil, uuids: [], devClass: 0), BtrxCategory.unknown)
        var source = samsung(1, "x")
        source.companyId = 0x0089
        source.make = 0x0089
        source.modelKind = 0
        source.model = 0
        source.shortLabel = ""
        let info = BtrxDeviceInfo(name: nil, nameShortened: false, txPower: nil, appearance: nil, serviceData: [], updatedMs: 0, uuid16: [0x1854])
        let aid = BtrxCategory.label(source, info: info)
        XCTAssertEqual(aid, "GN Hearing/#0001")
        var logged = source
        logged.companyId = 0x0089
        logged.make = 0x0089
        logged.modelKind = 0
        logged.model = 0
        logged.shortLabel = ""
        XCTAssertEqual(BtrxCategory.logLabel(logged, info: info), "GN Hearing hearing aid/#0001")
    }

    func testAdWalkerDecodesBothBlocksAndStopsOnATruncatedTlv() {
        let adv = tlv(0x09, Array("Ada".utf8)) + tlv(0x19, [0x40, 0x00]) + tlv(0x03, [0x54, 0x18]) + [0x05]
        let rsp = tlv(0xFF, [0x4C, 0x00, 0x10, 0x01]) + tlv(0x0A, [0x04])
        let info = BtrxDeviceInfoParser.parse(adv: adv, rsp: rsp)
        XCTAssertEqual(info.name, "Ada")
        XCTAssertEqual(info.appearance, 0x0040)
        XCTAssertTrue(info.uuid16.contains(0x1854))
        XCTAssertEqual(info.manufacturers.first?.companyId, 0x004C)
        XCTAssertEqual(info.manufacturers.first?.continuityType, 0x10)
        XCTAssertEqual(info.manufacturers.first?.continuityLen, 2)
        XCTAssertEqual(info.txPower, 4)
        let store = BtrxDeviceInfoStore()
        store.update(srcId: 7, info: info, nowMs: 1)
        let empty = BtrxDeviceInfo(name: nil, nameShortened: false, txPower: nil, appearance: nil, serviceData: [], updatedMs: 0)
        store.update(srcId: 7, info: empty, nowMs: 2)
        XCTAssertEqual(store.known().first { $0.srcId == 7 }?.info.name, "Ada")
    }

    func testCableFaultClearsOnPortEvidenceAndComesBackOnTheNextBadHealth() {
        let cable = BtrxRc476.Cable()
        cable.onHealth(portMissing: true, linkAgeS: nil, nowMs: 1_000)
        XCTAssertTrue(fails(cable).contains { $0.id == "cable" })
        XCTAssertNil(cable.onSrcReport(portRssi: false, portSilent: false, nowMs: 2_000))
        XCTAssertTrue(fails(cable).contains { $0.id == "cable" })
        XCTAssertEqual(cable.onSrcReport(portRssi: true, portSilent: false, nowMs: 2_500),
                       "BBCABLE clear by=src_report_port since_health_s=1")
        XCTAssertFalse(fails(cable).contains { $0.id == "cable" })
        let again = BtrxRc476.Cable()
        again.onHealth(portMissing: true, linkAgeS: 30, nowMs: 5_000)
        XCTAssertEqual(again.onOrient(nowMs: 7_000), "BBCABLE clear by=orient since_health_s=2")
        again.onHealth(portMissing: true, linkAgeS: 30, nowMs: 9_000)
        XCTAssertFalse(again.liveClear)
        XCTAssertTrue(fails(again).contains { $0.id == "cable" })
    }

    func testAMergedRowKeepsItsFrozenPlace() {
        let order = BtrxListOrder()
        order.refresh([1, 2, 3])
        order.retarget([1: 9])
        XCTAssertEqual(order.frozenIds, [9, 2, 3])
    }

    private func fails(_ cable: BtrxRc476.Cable) -> [BtrxReadiness.Item] {
        var input = BtrxReadiness.Input()
        input.deskReady = true
        input.paired = true
        input.podBMissing = true
        input.cableLiveClear = cable.liveClear
        return BtrxReadiness.evaluate(input).fails
    }

    private func tick(_ quiet: BtrxBearingSource, _ next: BtrxBearingSource) -> BtrxRc476.Step {
        BtrxRc476.Book().tick(sources: [quiet, next], nowUs: now, focusKey: quiet.key, pinpointSrc: quiet.srcId)
    }

    private func samsung(_ key: UInt64, _ label: String, last: Int64? = nil) -> BtrxBearingSource {
        src(key, label, company: 0x0075, model: 0x42, kind: BtrxIdentText.modelMfgType, last: last)
    }

    private func svc(_ key: UInt64, _ label: String, _ model: Int) -> BtrxBearingSource {
        src(key, label, company: 0, model: model, kind: BtrxIdentText.modelService)
    }

    private func src(_ key: UInt64, _ label: String, company: Int, model: Int, kind: Int, last: Int64? = nil) -> BtrxBearingSource {
        let quiet = key == 1
        var s = BtrxBearingSource(
            index: 0, key: key, shortID: label, provisional: false, devClass: 0, rgb: 0, flags: 0,
            firstHeardUs: quiet ? quietLast - 10_000_000 : quietLast, lastHeardUs: last ?? (quiet ? quietLast : now),
            reportsIn: quiet ? 27 : 24, reportsUsed: quiet ? 27 : 24, reportsInWindow: quiet ? 27 : 24,
            peakAlpha: 1, estimate: nil, latestRay: nil, srcId: Int(key), companyId: company, make: company,
            modelKind: kind, model: model, addrType: 0)
        s.shortLabel = label
        s.lastRssiDbm = quiet ? -88 : -87
        return s
    }

    private func mute(_ id: Int, _ prio: String?, rssi: Int = -40) -> BtrxPodMuteSync.Source {
        BtrxPodMuteSync.Source(srcId: id, logicalId: 0, label: "s\(id)", ageMs: 0, firstHeardUs: Int64(id), prio: prio, rssiDbm: rssi)
    }

    private func tlv(_ type: UInt8, _ data: [UInt8]) -> [UInt8] { [UInt8(1 + data.count), type] + data }

    /// Build 494: two carried sources with the same newKey must not trap; the last one wins (as on Android).
    func testDuplicateNewKeysLastWins() {
        let a = svc(1, "A", 0xFEFE)
        let b = svc(3, "B", 0xFEFE)
        let next = svc(2, "N", 0xFEFE)
        let first = BtrxRc476.Carry(oldKey: 1, newKey: 2, oldSrc: 1, newSrc: 2, label: "A", logicalId: 11, rgb: 1, instance: 1, score: 1)
        let last = BtrxRc476.Carry(oldKey: 3, newKey: 2, oldSrc: 3, newSrc: 2, label: "B", logicalId: 33, rgb: 3, instance: 3, score: 1)
        var sources = [a, b, next]
        BtrxRc476.apply(&sources, carries: [first, last], revived: [])
        XCTAssertEqual(sources[2].shortLabel, "B")
        XCTAssertEqual(sources[2].logicalId, 33)
    }

}
