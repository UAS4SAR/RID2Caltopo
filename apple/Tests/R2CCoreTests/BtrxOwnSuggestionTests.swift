import CBtrxBearing
import XCTest
@testable import R2CCore

/// Nov 17 watch test: the own-aircraft banner (which source, kept closed once answered, one
/// line) and the 0x010B HEALTH supply fields. Android: BtrxOwnSuggestionTest.kt and
/// BtrxDeskPodPowerTest.modelShowsTheDeskPodsHealthSupplyFields.
final class BtrxOwnSuggestionTests: XCTestCase {
    typealias P = BtrxProtocol
    let suspect = UInt32(BTRX_BEARING_SRC_OWN_SUSPECT)

    private func src(_ key: UInt64, _ id: String, srcId: Int = 0, flags: UInt32 = 0,
                     make: Int = 0x004C, modelKind: Int = BtrxIdentText.modelMfgType, model: Int = 0x10,
                     instance: Int = 1, makeName: String? = "Apple") -> BtrxBearingSource {
        BtrxBearingSource(index: 0, key: key, shortID: id, provisional: false, devClass: 0, rgb: 0x2196F3, flags: flags,
                          firstHeardUs: 0, lastHeardUs: 5_000_000, reportsIn: 40, reportsUsed: 30, reportsInWindow: 25,
                          peakAlpha: 0.6, estimate: nil, latestRay: nil, srcId: srcId,
                          make: make, modelKind: modelKind, model: model, instance: instance,
                          logicalReportsInWindow: 25, makeName: makeName)
    }

    func testPickSkipsIgnoredAnsweredAndPlain() {
        let plain = src(1, "Plain1")
        let ignored = src(2, "Ign222", flags: suspect | UInt32(BTRX_BEARING_SRC_IGNORED))
        let q = src(3, "QBXFvg", srcId: 50203, flags: suspect)
        XCTAssertEqual(BtrxOwnSuggestion.pick([plain, ignored, q], answers: BtrxOwnAnswers()), q)
        let a = BtrxOwnAnswers().plus(key: 3, srcId: 50203)
        XCTAssertNil(BtrxOwnSuggestion.pick([plain, ignored, q], answers: a))
        XCTAssertNil(BtrxOwnSuggestion.pick([src(30, "QBXFvg", srcId: 50203, flags: suspect)], answers: a), "same src_id, new address")
        let a0 = BtrxOwnAnswers().plus(key: 4, srcId: 0)
        XCTAssertTrue(a0.srcIds.isEmpty)
        let q0 = src(3, "QBXFvg", flags: suspect)
        XCTAssertEqual(BtrxOwnSuggestion.pick([q0], answers: a0), q0)
        XCTAssertNil(BtrxOwnSuggestion.pick([], answers: BtrxOwnAnswers()))
    }

    func testBannerIsOneShortLine() {
        let q = src(3, "QBXFvg", flags: suspect)
        XCTAssertEqual(BtrxBearingText.ownSuggestion(q), "Apple/0x10-1 (unknown) on the drone?")
        XCTAssertEqual(BtrxBearingText.ownSuggestionCollapsed(q), "Apple/0x10-1 on drone?")
        XCTAssertEqual(BtrxBearingText.ownSuggestSave, "Own aircraft")
        XCTAssertEqual(BtrxBearingText.ownSuggestKeep, "Not mine")
        XCTAssertLessThan(BtrxBearingText.ownSuggestion(q).count, 50)
    }

    /// Either answer closes the suggestion at once and it never comes back for that source,
    /// across a layer restart and an address change with the same src_id (real CBtrxBearing).
    func testAnswersCloseAndStay() {
        var logs: [String] = []
        let layer = BtrxBearingLayer(monoUs: { 100_000_000 }, wallMs: { 1_790_000_000_000 }, log: { logs.append($0) },
                                     incidentKey: { [UInt8](repeating: 7, count: 16) })
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(), trace: false, linkUp: true))
        let own = src(7, "QBXFvg", srcId: 50203, flags: suspect)
        let other = src(8, "Ab12Cd", flags: suspect)
        XCTAssertEqual(BtrxOwnSuggestion.pick([own, other], answers: layer.ownAnswers), own)
        layer.answerOwnSuggestion(own, own: true)
        XCTAssertEqual(logs.last, "BBOWN QBXFvg answered own aircraft (id 50203)")
        XCTAssertEqual(BtrxOwnSuggestion.pick([own, other], answers: layer.ownAnswers), other)
        layer.answerOwnSuggestion(other, own: false)
        XCTAssertEqual(logs.last, "BBOWN Ab12Cd answered not mine")
        XCTAssertNil(BtrxOwnSuggestion.pick([own, other], answers: layer.ownAnswers))
        layer.stop()
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(), trace: false, linkUp: true))
        XCTAssertNil(BtrxOwnSuggestion.pick([own, src(99, "QBXFvg", srcId: 50203, flags: suspect), other], answers: layer.ownAnswers))
        layer.stop()
    }

    private func health59(flags: UInt8 = 0x03, boot: UInt8 = 5, drops: UInt8 = 2) -> [UInt8] {
        var p = [UInt8](repeating: 0, count: 59)
        p[6] = 3
        for (o, v) in [(46, 3301), (48, 3290), (50, 4180), (52, 4012)] { p[o] = UInt8(v & 0xFF); p[o + 1] = UInt8(v >> 8) }
        p[56] = flags; p[57] = boot; p[58] = drops
        return p
    }

    func testHealth59PowerFieldsByLength() throws {
        let h = try P.parseHealth(health59())
        XCTAssertEqual(h.power, P.HealthPower(vddMv: 3301, vddMinMv: 3290, vddhMv: 4180, vddhMinMv: 4012, vbatMv: 0,
                                              powerFlags: 0x03, bootCause: 5, vbusDrops: 2))
        XCTAssertEqual(h.scanLostPerS, 0)
        XCTAssertNil(try P.parseHealth(Array(health59().prefix(58))).power)
        XCTAssertNil(try P.parseHealth(Array(health59().prefix(46))).power)
        XCTAssertNil(try P.parseHealth(Array(health59().prefix(44))).power)
        XCTAssertEqual(try P.parseHealth(health59() + [0, 0, 0, 0]).power, h.power)
        XCTAssertEqual(P.powerFlagNames(0x03), "vbus,usb_ready")
        XCTAssertEqual(P.powerFlagNames(0xFF), "vbus,usb_ready,battery,vdd_low,pof,vbus_lost,prev_pof,prev_vbus_lost")
        XCTAssertEqual(P.powerFlagNames(0), "none")
        XCTAssertEqual((0...7).map { P.bootCauseName($0) } + [P.bootCauseName(9)],
                       ["unknown", "power-on", "brown-out", "reset-pin", "watchdog", "soft-reset", "lockup", "wake", "9"])
    }

    func testHealth59InFrameLogAndDeskPodScreen() throws {
        let w = try XCTUnwrap(try P.parseHealth(health59()).power)
        XCTAssertEqual(BtrxFrameLog.powerFields(w), " vdd_mv=3301 vdd_min_mv=3290 vddh_mv=4180 vddh_min_mv=4012 vbat_mv=0 "
            + "power_flags=0x03(vbus,usb_ready) boot_cause=5(soft-reset) vbus_drops=2")
        XCTAssertEqual(BtrxDeskPodText.deskSupplyLines(w), [
            "Desk Pod supply: VDD 3301 mV (min 3290 mV), VDDH 4180 mV (min 4012 mV), VBAT none seen",
            "Desk Pod USB power: present, lost 2 times while running (flags vbus,usb_ready)",
            "Desk Pod started by: soft-reset",
        ])
        let bad = P.HealthPower(vddMv: 2950, vddMinMv: 2950, vddhMv: 4180, vddhMinMv: 4012, vbatMv: 0,
                                powerFlags: P.PWR_VBUS_LOST | P.PWR_VDD_LOW | P.PWR_POF | P.PWR_PREV_VBUS_LOST, bootCause: 5, vbusDrops: 1)
        let lines = BtrxDeskPodText.deskSupplyLines(bad)
        XCTAssertEqual(lines[1], "Desk Pod USB power: ABSENT, lost 1 time while running (flags vdd_low,pof,vbus_lost,prev_vbus_lost)")
        XCTAssertEqual(lines[3], "Desk Pod power warning: 3.3 V rail below 3.0 V; supply sagged (power-fail) since it started; USB power lost in the run before")
        XCTAssertTrue(BtrxDeskPodText.deskSupplyChange(nil, w)?.hasPrefix("desk pod power: vdd_mv=3301") ?? false)
        XCTAssertNil(BtrxDeskPodText.deskSupplyChange(w, P.HealthPower(vddMv: 3299, vddMinMv: 3290, vddhMv: 4180, vddhMinMv: 4012,
                                                                      vbatMv: 0, powerFlags: 0x03, bootCause: 5, vbusDrops: 2)))
    }

    final class FakeSender: BtrxFrameSender {
        var isReady = true
        func nextSeq() -> Int { 1 }
        func sendFrame(to: UInt32, frame: [UInt8], channel: Int) {}
    }

    func testModelShowsTheDeskPodsHealthSupplyFields() throws {
        let desk: UInt32 = 0x66C8_42CA
        let log = BtrxTestLogger()
        let model = BtrxDeskPodModel(log: log, clock: { 1_000_000 })
        model.attach(FakeSender()); model.onConfigured(localNode: desk)
        func send(_ flags: UInt8, _ drops: UInt8) throws {
            model.onFrame(try P.decodeFrame(P.encodeFrame(P.HEALTH, payload: health59(flags: flags, boot: 1, drops: drops))),
                          meta: BtrxRadioMeta(fromNode: desk, toNode: desk, rxRssi: 0, rxSnr: 0, arrivalMs: 1_000_000, backlog: false))
        }
        try send(0x03, 0)
        let s = model.snapshot()
        XCTAssertEqual(s.deskHealthPower?.vddhMv, 4180)
        XCTAssertEqual(BtrxDeskPodText.deskPowerLines(s), [
            "Desk Pod supply: VDD 3301 mV (min 3290 mV), VDDH 4180 mV (min 4012 mV), VBAT none seen",
            "Desk Pod USB power: present, lost 0 times while running (flags vbus,usb_ready)",
            "Desk Pod started by: power-on",
        ])
        XCTAssertTrue(BtrxDeskPodText.healthLines(s).contains("Desk Pod started by: power-on"))
        XCTAssertEqual(log.debugs.filter { $0.hasPrefix("desk pod power:") }.count, 1)
        try send(0x03, 0)
        XCTAssertEqual(log.debugs.filter { $0.hasPrefix("desk pod power:") }.count, 1)
        try send(0x22, 1)
        XCTAssertTrue(log.debugs.last?.hasSuffix("power_flags=0x22(usb_ready,vbus_lost) boot_cause=1(power-on) vbus_drops=1") ?? false)
    }

    // MARK: "Ignore all except this" planner and layer. Same cases as Android.

    private func s2(_ key: UInt64, _ id: String, _ srcId: Int, _ rssi: Int?, _ heardUs: Int64, reports: Int = 10, flags: UInt32 = 0,
                    make: Int = 0x004C, makeName: String? = "Apple") -> BtrxBearingSource {
        let s = src(key, id, srcId: srcId, flags: flags, make: make, makeName: makeName)
        return BtrxBearingSource(index: 0, key: key, shortID: id, provisional: false, devClass: 0, rgb: 0x2196F3, flags: flags,
                                 firstHeardUs: 0, lastHeardUs: heardUs, reportsIn: reports, reportsUsed: 1, reportsInWindow: 1,
                                 peakAlpha: 0.6, estimate: nil, latestRay: nil, srcId: srcId, maxRssiDbm: rssi,
                                 make: s.make, modelKind: s.modelKind, model: s.model, instance: s.instance,
                                 logicalReportsInWindow: s.logicalReportsInWindow, makeName: s.makeName)
    }

    func testIgnoreAllPlanKeepsSkipsAndOrdersByStrength() {
        let now: Int64 = 100_000_000
        let keep = s2(1, "Garmin", 50703, -60, now, make: 0x0087, makeName: "Garmin")
        let list = [keep, s2(2, "Garmn2", 50703, -58, now), s2(3, "QBXFvg", 50203, -30, now, flags: UInt32(BTRX_BEARING_SRC_IGNORED)),
                    s2(4, "Susp44", 4444, -35, now, flags: suspect), s2(5, "Saved5", 5555, -50, now), s2(6, "Weak66", 6666, -90, now),
                    s2(7, "Strng7", 7777, -55, now), s2(8, "Stale8", 8888, -40, now - 55_000_000), s2(9, "NoId99", 0, -45, now),
                    s2(10, "Tie100", 1000, -55, now, reports: 50)]
        let p = BtrxIgnoreAllExcept.plan(list, nowUs: now, keep: keep, savedSrcIds: [5555], podStored: 1, podSupported: true)
        XCTAssertEqual(p.localKeys, [8, 9, 5, 10, 7, 6])
        XCTAssertEqual(p.count, 6)
        XCTAssertEqual(p.podSrcIds, [8888, 5555, 1000, 7777, 6666])
        XCTAssertEqual(p.podRoom, 0); XCTAssertEqual(p.overLimit, 0)
        XCTAssertEqual(BtrxBearingText.ignoreAllExcept, "Mute all except this")
        XCTAssertEqual(BtrxBearingText.ignoreAllConfirm, "Mute")
        XCTAssertEqual(BtrxBearingText.ignoreAllTitle(p.count), "Mute 6 other sources?")
        XCTAssertEqual(BtrxBearingText.ignoreAllTitle(1), "Mute 1 other source?")
        XCTAssertEqual(BtrxBearingText.ignoreAllDetail(p, podSupported: true),
                       "Keeps Garmin/0x10-1. Mutes 6 other sources for this session.")
        XCTAssertFalse(BtrxBearingText.ignoreAllDetail(p, podSupported: true).contains("Restore"))
        XCTAssertFalse(BtrxBearingText.ignoreAllDetail(p, podSupported: true).contains("saved"))
        let tight = BtrxIgnoreAllExcept.plan([keep, list[5], list[6], list[9]], nowUs: now, keep: keep, savedSrcIds: [], podStored: 31, podSupported: true)
        XCTAssertEqual(tight.podSrcIds, [1000, 7777, 6666])
        XCTAssertEqual(tight.overLimit, 0)
        XCTAssertEqual(tight.podRoom, 0)
        let old = BtrxIgnoreAllExcept.plan([keep, list[5]], nowUs: now, keep: keep, savedSrcIds: [], podStored: nil, podSupported: false)
        XCTAssertEqual(old.podSrcIds, [6666]); XCTAssertEqual(old.localKeys, [6])
        XCTAssertEqual(BtrxBearingText.ignoreAllDetail(old, podSupported: false),
                       "Keeps Garmin/0x10-1. Mutes 1 other source for this session.")
        XCTAssertEqual(BtrxIgnoreAllExcept.plan([keep], nowUs: now, keep: keep, savedSrcIds: [], podStored: nil, podSupported: true).count, 0)
    }

    func testIgnoreAllAppliesAndRestoresOnlyItsKeys() {
        var logs: [String] = []
        let layer = BtrxBearingLayer(monoUs: { 100_000_000 }, wallMs: { 1_790_000_000_000 }, log: { logs.append($0) },
                                     incidentKey: { [UInt8](repeating: 7, count: 16) })
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(), trace: false, linkUp: true))
        layer.applyIgnoreAll(BtrxIgnoreAllPlan(keepKey: 1, keepId: "Garmin", localKeys: [8, 9, 10], podSrcIds: [1000], podRoom: 31, overLimit: 0))
        XCTAssertEqual(layer.ignoredByAll, [8, 9, 10])
        XCTAssertEqual(logs.last, "BBIGN all except Garmin: 3 muted here, 1 to the Drone Pod (room 31, 0 over its list)")
        layer.setIgnored(3, ignored: true)
        XCTAssertEqual(layer.restoreIgnoreAll(), 3)
        XCTAssertTrue(layer.ignoredByAll.isEmpty)
        XCTAssertEqual(logs.last, "BBIGN restore: 3 no longer ignored here")
        XCTAssertEqual(layer.restoreIgnoreAll(), 0)
        layer.stop()
    }

    /// Mute hides the source in the bearing layer before any MUTE_ACK. Scan drops that hide.
    func testSessionMuteHidesTheSourceAndScanClearsIt() {
        let layer = BtrxBearingLayer(monoUs: { 100_000_000 }, wallMs: { 1_790_000_000_000 }, log: { _ in },
                                     incidentKey: { [UInt8](repeating: 7, count: 16) })
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(), trace: false, linkUp: true))
        layer.applyIgnoreAll(BtrxIgnoreAllPlan(keepKey: 1, keepId: "Garmin", localKeys: [7], podSrcIds: [], podRoom: 0, overLimit: 0))
        XCTAssertEqual(layer.ignoredByAll, [7])
        layer.clearSessionHides()
        XCTAssertTrue(layer.ignoredByAll.isEmpty)
        layer.stop()
    }
}
