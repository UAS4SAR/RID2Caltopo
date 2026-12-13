import XCTest
import CBtrxBearing
@testable import R2CCore

/// RC-34: mute-table overflow must not hide a new source, live cues use 5 s / 8 s, a rough ray
/// does not wait for 8 reports, and public Samsung/0x42 addresses are not linked.
/// Fixture numbers are from ~/agent-tools/btrx-repair/rc34/TIMELINE.md and the RC-30 timeline.
final class BtrxRc34Tests: XCTestCase {
    func testSteerBitDoesNotHideAndRequestedMuteStillDoes() {
        XCTAssertFalse(BtrxRc34.copySteerMutedBit(steerBit5: true))
        XCTAssertFalse(BtrxRc34.treatSteerMutedBit(appAsked: false, steerBit5: true, muteTableFull: true))
        XCTAssertTrue(BtrxRc34.treatSteerMutedBit(appAsked: true, steerBit5: true, muteTableFull: true))
        XCTAssertTrue(BtrxRc34.treatSteerMutedBit(appAsked: true, steerBit5: false, muteTableFull: false))
        XCTAssertTrue(BtrxRc34.appAsked(own: true, row: false, user: false, rule: false, launch: false))
        XCTAssertTrue(BtrxRc34.appAsked(own: false, row: true, user: false, rule: false, launch: false))
        XCTAssertTrue(BtrxRc34.appAsked(own: false, row: false, user: true, rule: false, launch: false))
        XCTAssertTrue(BtrxRc34.appAsked(own: false, row: false, user: false, rule: true, launch: false))
        XCTAssertFalse(BtrxRc34.appAsked(own: false, row: false, user: false, rule: false, launch: true))
        XCTAssertFalse(BtrxRc34.appAsked(own: false, row: false, user: false, rule: false, launch: false))
        XCTAssertEqual(BtrxRc34.keepLog(srcId: 60811), "BBMUTE keep src=60811 bit5=1 asked=0")
        XCTAssertEqual(BtrxRc34.liveMs, 5_000)
        XCTAssertEqual(BtrxRc34.dropMs, 8_000)
        XCTAssertEqual(BtrxPodMuteSync.overflow(1), "Drone Pod mute list full: 1 lower-priority source(s) muted in the app only.")
        XCTAssertFalse(BtrxPodMuteSync.overflow(1).contains("(8)"))
    }

    func testRoughRayDropsAtEightSecondsAndSkipsNeedMoreReports() {
        let fresh = BtrxRc34.directionLine(rayCentreDeg: 0, rayAgeMs: 2_000, headingDeg: 0, ambiguous: false,
                                           effectiveReports: 3, hasEstimate: false, heardAgeMs: 2_000)
        XCTAssertEqual(fresh, "Direction: AHEAD (rough, 2 s ago)")
        let counted = BtrxRc34.directionLine(rayCentreDeg: 0, rayAgeMs: 1_000, headingDeg: 0, ambiguous: false,
                                             effectiveReports: 8, hasEstimate: false, heardAgeMs: 1_000)
        XCTAssertEqual(counted, "Direction: AHEAD (1 s ago)")
        let side = BtrxRc34.directionLine(rayCentreDeg: 90, rayAgeMs: 6_000, headingDeg: 0, ambiguous: true,
                                          effectiveReports: 2, hasEstimate: false, heardAgeMs: 6_000)
        XCTAssertEqual(side, "Direction: RIGHT side, front or back unsure (rough, 6 s ago)")
        let sideSure = BtrxRc34.directionLine(rayCentreDeg: 0, rayAgeMs: 6_000, headingDeg: 0, ambiguous: true,
                                              effectiveReports: 8, hasEstimate: false, heardAgeMs: 6_000)
        XCTAssertEqual(sideSure, "Direction: ahead or behind (6 s ago)")
        XCTAssertEqual(BtrxRc34.directionLine(rayCentreDeg: nil, rayAgeMs: nil, headingDeg: nil, ambiguous: false,
                                              effectiveReports: 1, hasEstimate: false, heardAgeMs: 1_000),
                       "Heard, no direction yet")
        XCTAssertNil(BtrxRc34.directionLine(rayCentreDeg: 10, rayAgeMs: 9_000, headingDeg: 0, ambiguous: false,
                                            effectiveReports: 3, hasEstimate: false, heardAgeMs: 9_000))
        XCTAssertNil(BtrxRc34.directionLine(rayCentreDeg: 10, rayAgeMs: 0, headingDeg: 0, ambiguous: false,
                                            effectiveReports: 3, hasEstimate: true, heardAgeMs: 0))
        XCTAssertFalse(fresh!.contains("need ~"))
        XCTAssertTrue(BtrxRc34.grey(ageMs: 6_000))
        XCTAssertTrue(BtrxRc34.current(ageMs: 5_000))
        XCTAssertTrue(BtrxRc34.dropped(ageMs: 8_001))
        XCTAssertFalse(BtrxRc34.dropped(ageMs: 8_000))
    }

    func testStrongestUsesLiveWindow() {
        let now: Int64 = 100_000_000
        let loudStale = src(1, last: now - 6_000_000, rssi: -40)
        let quieter = src(2, last: now - 1_000_000, rssi: -70)
        XCTAssertEqual(BtrxRc34.strongestKey([loudStale, quieter], nowUs: now), 2)
        let tieOlder = src(3, last: now - 4_000_000, rssi: -70)
        let tieNewer = src(4, last: now - 1_000_000, rssi: -70)
        XCTAssertEqual(BtrxRc34.strongestKey([tieOlder, tieNewer], nowUs: now), 4)
    }

    func testPublicSamsungOverlapDoesNotLinkAndAShortRandomBurstDoes() {
        let old = peer(src: 48121, addr: 0, firstMs: 0, lastMs: 10_000, rssi: -88, reports: 6, short: "S1")
        var neu = peer(src: 16663, addr: 0, firstMs: 9_000, lastMs: 10_000, rssi: -91, reports: 2, short: "S2")
        XCTAssertNil(BtrxRc34.rotationLink(old: old, new: neu, nowUs: 10_000_000))
        neu.addrType = 2
        neu.firstHeardUs = 15_000_000
        neu.lastHeardUs = 18_000_000
        neu.reports = 3
        neu.lastRssi = -86
        let link = BtrxRc34.rotationLink(old: old, new: neu, nowUs: 18_000_000)
        XCTAssertEqual(link?.confirmed, true)
        XCTAssertEqual(link?.log, "BBLINK app L=48121 Samsung/0x42 old=S1 new=S2 conf=3 reason=short_burst")
        neu.reports = 1
        neu.firstHeardUs = 15_000_000
        let early = BtrxRc34.rotationLink(old: old, new: neu, nowUs: 16_000_000)
        XCTAssertEqual(early?.confirmed, false)
        var bothRandomGap = neu
        bothRandomGap.reports = 1
        bothRandomGap.firstHeardUs = 11_000_000
        XCTAssertNil(BtrxRc34.rotationLink(old: old, new: bothRandomGap, nowUs: 12_000_000))
    }

    func testDeviceKindDoesNotCallTheNote9APhone() {
        XCTAssertEqual(kind(company: 0x0075, mfg: 0x42, dev: 0, name: nil), "Samsung device")
        XCTAssertEqual(kind(company: 0x004C, mfg: 0x10, dev: 0, name: nil), "Apple, likely phone")
        XCTAssertEqual(kind(company: 0x004C, mfg: 0x09, dev: 0, name: nil), "Apple, likely computer")
        XCTAssertEqual(kind(company: 0x004C, mfg: 0x01, dev: 0, name: nil), "Apple device")
        XCTAssertEqual(kind(company: 0x0075, mfg: 0x42, dev: 1, name: nil), "Samsung, likely phone")
        XCTAssertEqual(BtrxRc34.deviceKind(company: 0x02E1, makeName: nil, uiName: "ConnieCharger", advertised: "ConnieCharger",
                                           modelKind: 0, model: 0, devClass: 0, services: [], appearance: nil),
                       "Victron Energy, likely charger or battery")
        XCTAssertEqual(BtrxRc34.deviceKind(company: 0, makeName: nil, uiName: "RNGSSL121BAT", advertised: "RNGSSL121BAT",
                                           modelKind: 0, model: 0, devClass: 0, services: [], appearance: nil),
                       "Victron Energy, likely charger or battery")
        XCTAssertEqual(BtrxRc34.deviceKind(company: 0, makeName: nil, uiName: "ConnieBatteries", advertised: "ConnieBatteries",
                                           modelKind: 0, model: 0, devClass: 0, services: [], appearance: nil),
                       "Victron Energy, likely charger or battery")
        XCTAssertEqual(BtrxRc34.deviceKind(company: 0x0075, makeName: nil, uiName: "", advertised: "fridge",
                                           modelKind: BtrxIdentText.modelMfgType, model: 0x42, devClass: 0, services: [], appearance: nil),
                       "Samsung, likely appliance")
        XCTAssertEqual(BtrxRc34.deviceKind(company: 0x0075, makeName: nil, uiName: "", advertised: nil,
                                           modelKind: BtrxIdentText.modelMfgType, model: 0x42, devClass: 0, services: [],
                                           appearance: 6 << 6),
                       "Samsung, likely appliance")
        XCTAssertEqual(BtrxRc34.deviceKind(company: 0x03B1, makeName: nil, uiName: "", advertised: nil,
                                           modelKind: 0, model: 0, devClass: 0, services: [], appearance: nil),
                       "Otodata, likely appliance")
        XCTAssertEqual(BtrxRc34.deviceKind(company: 0x0087, makeName: nil, uiName: "", advertised: nil,
                                           modelKind: 0, model: 0, devClass: 0, services: [], appearance: nil),
                       "Garmin device")
        XCTAssertEqual(BtrxRc34.deviceKind(company: 0x0087, makeName: nil, uiName: "", advertised: "doorbell",
                                           modelKind: 0, model: 0, devClass: 0, services: [], appearance: nil),
                       "Garmin, likely appliance")
        XCTAssertEqual(BtrxRc34.deviceKind(company: 0, makeName: nil, uiName: "", advertised: "doorbell",
                                           modelKind: 0, model: 0, devClass: 0, services: [], appearance: nil),
                       "doorbell, likely appliance")
        XCTAssertEqual(BtrxRc34.deviceKind(company: 0, makeName: "Victron Energy", uiName: "", advertised: nil,
                                           modelKind: 0, model: 0, devClass: 0, services: [], appearance: nil),
                       "Victron Energy device")
        XCTAssertEqual(BtrxRc34.deviceKind(company: 0, makeName: nil, uiName: "x", advertised: nil, modelKind: 0, model: 0,
                                           devClass: 0, services: [0xFE2C], appearance: nil),
                       "device with an Android service id")
        XCTAssertEqual(BtrxRc34.deviceKind(company: 0, makeName: nil, uiName: "@J0hLX-/0xFCF1-5", advertised: nil,
                                           modelKind: 0, model: 0, devClass: 0, services: [0xFCF1], appearance: nil),
                       "device with an Android service id")
        XCTAssertEqual(BtrxRc34.deviceKind(company: 0, makeName: nil, uiName: "x", advertised: nil, modelKind: 0, model: 0,
                                           devClass: 0, services: [], appearance: nil),
                       "unknown device")
        XCTAssertNotEqual(kind(company: 0x0075, mfg: 0x42, dev: 0, name: nil), "Samsung, likely phone")
    }

    func testQuietCueNamesOthersAndANewSamsung() {
        let now: Int64 = 20_000_000
        var watched = src(48121, last: now - 9_000_000, rssi: -88, company: 0x0075, model: 0x42, addr: 0)
        watched.shortLabel = "Samsung/0x42-1"
        var other = src(100, last: now - 1_000_000, rssi: -70, company: 0x02E1, model: 0, addr: 0)
        other.shortLabel = "ConnieCharger"
        var born = src(60811, first: now - 500_000, last: now, rssi: -77, company: 0x0075, model: 0x42, addr: 0)
        born.shortLabel = "Samsung/0x42-4"
        let line = BtrxRc34.quietLine(watched, sources: [watched, other, born], nowUs: now, ageMs: 9_000)
        XCTAssertEqual(line, "Samsung/0x42-1 went quiet (0:09). Others are still heard — it may have changed address. No likely new address yet")
        XCTAssertFalse(line.contains("New since"))
        let alone = BtrxRc34.quietLine(watched, sources: [watched], nowUs: now, ageMs: 11_000)
        XCTAssertEqual(alone, "Samsung/0x42-1 went quiet (0:11). Nothing else is being heard.")
        var ignored = src(200, last: now, rssi: -60, company: 0x004C)
        ignored.flags = UInt32(BTRX_BEARING_SRC_IGNORED)
        let ignoredOnly = BtrxRc34.quietLine(watched, sources: [watched, ignored], nowUs: now, ageMs: 9_000)
        XCTAssertEqual(ignoredOnly, "Samsung/0x42-1 went quiet (0:09). Nothing else is being heard.")
        var old = src(201, last: now, rssi: -60, company: 0x004C)
        old.linkState = BtrxIdentText.linkSuperseded
        let supersededOnly = BtrxRc34.quietLine(watched, sources: [watched, old], nowUs: now, ageMs: 9_000)
        XCTAssertEqual(supersededOnly, "Samsung/0x42-1 went quiet (0:09). Nothing else is being heard.")
        let quietLong = src(48121, last: now - 11_000_000, rssi: -88, company: 0x0075, model: 0x42, addr: 0)
        let radio = BtrxRc34.focusLine(quietLong, sources: [quietLong], yawDeg: 0, nowUs: now, droneLat: nil, droneLon: nil,
                                       nowMs: 50_000, lastPodFrameMs: 30_000, podKnown: true)
        XCTAssertTrue(radio.hasPrefix("No reports from the Drone Pod"))
    }

    func testReplay153551And154533AndRc30Note9() {
        // 15:35:51 PT. Heading 141.8° (samsung-draw.csv 15:35:51.974). On the flight the
        // 148.5° ray was about 0° off the clue (149.6°). 16663 is a different public address.
        let t1535 = 56_151_974 as Int64
        let ray = BtrxRc34.replay([
            sample(tMs: t1535, src: 48121, label: "Samsung/0x42-1", rssi: -88, ray: 148.5, hw: 2, age: 0,
                   asked: false, bit5: false, full: false, heading: 141.8, effective: Float(0.8)),
            sample(tMs: t1535, src: 16663, label: "Samsung/0x42-2", rssi: -92, ray: 42.0, hw: 37.5, age: 0,
                   asked: false, bit5: false, full: false, heading: 141.8, effective: Float(0.8)),
        ])
        let a = ray.first { $0.srcId == 48121 }!
        let b = ray.first { $0.srcId == 16663 }!
        XCTAssertFalse(a.hidden)
        XCTAssertFalse(b.hidden)
        XCTAssertEqual(a.cue, "Direction: AHEAD (rough, 0 s ago)")
        XCTAssertEqual(b.cue, "Direction: LEFT (rough, 0 s ago)")
        XCTAssertEqual(a.kind, "Samsung device")
        XCTAssertEqual(b.kind, "Samsung device")
        XCTAssertTrue(a.strongest)
        XCTAssertFalse(b.strongest)
        XCTAssertNil(a.appLinkSrc)
        XCTAssertNil(b.appLinkSrc)

        // 15:45:33 PT. Mute table full and STEER bit 5 set. The app never asked to mute 60811.
        let t1545 = 1_764_979_533_000 as Int64
        let chirp = BtrxRc34.replay([
            sample(tMs: t1545, src: 60811, label: "Samsung/0x42-4", rssi: -77, ray: nil, hw: nil, age: 0,
                   asked: false, bit5: true, full: true, heading: nil),
        ])[0]
        XCTAssertFalse(chirp.hidden)
        XCTAssertTrue(chirp.toastEligible)
        XCTAssertEqual(chirp.kind, "Samsung device")
        XCTAssertEqual(chirp.cue, "Heard, no direction yet")
        XCTAssertEqual(chirp.keepLog, "BBMUTE keep src=60811 bit5=1 asked=0")
        XCTAssertFalse(chirp.cue!.contains("need ~"))

        // RC-30 heard 60811 properly around 08:15 (about −84 dBm) with the mute table not full.
        // The second row is the same address with bit 5 clear and the table not full.
        let rc30 = BtrxRc34.replay([
            sample(tMs: Int64(8 * 3_600_000 + 15 * 60_000), src: 60811, label: "Samsung/0x42-4", rssi: -84, ray: 180,
                   hw: 20, age: 0, asked: false, bit5: false, full: false, heading: 180),
            sample(tMs: Int64(8 * 3_600_000 + 15 * 60_000 + 1_000), src: 60811, label: "Samsung/0x42-4", rssi: -77,
                   ray: nil, hw: nil, age: 0, asked: false, bit5: false, full: false, heading: nil),
        ])
        XCTAssertTrue(rc30.allSatisfy { !$0.hidden && $0.kind == "Samsung device" })
        XCTAssertNil(rc30[1].keepLog)
        XCTAssertEqual(rc30[1].cue, "Heard, no direction yet")
    }

    private func kind(company: Int, mfg: Int, dev: Int, name: String?) -> String {
        BtrxRc34.deviceKind(company: company, makeName: nil, uiName: "x", advertised: name,
                            modelKind: BtrxIdentText.modelMfgType, model: mfg, devClass: dev, services: [], appearance: nil)
    }

    private func sample(tMs: Int64, src: Int, label: String, rssi: Int, ray: Double?, hw: Double?, age: Int64,
                        asked: Bool, bit5: Bool, full: Bool, heading: Double?, reports: Int = 1,
                        effective: Float? = nil) -> BtrxRc34.Sample {
        BtrxRc34.Sample(tMs: tMs, srcId: src, label: label, company: 0x0075, mfg0: 0x42, addrType: 0, rssi: rssi,
                        rayDeg: ray, halfWidthDeg: hw, lastHeardAgeMs: age, appAskedMute: asked, steerBit5: bit5,
                        muteTableFull: full, headingDeg: heading, effectiveReports: effective ?? Float(reports),
                        devClass: 0, reports: reports)
    }

    private func peer(src: Int, addr: Int, firstMs: Int64, lastMs: Int64, rssi: Int, reports: Int, short: String) -> BtrxRc34.Peer {
        BtrxRc34.Peer(key: UInt64(src), srcId: src, shortId: short, label: short, company: 0x0075, uiName: "Samsung/0x42",
                      modelKind: BtrxIdentText.modelMfgType, model: 0x42, mfg0: 0x42, addrType: addr,
                      firstHeardUs: firstMs * 1_000, lastHeardUs: lastMs * 1_000, meanRssi: rssi, lastRssi: rssi, reports: reports)
    }

    private func src(_ key: UInt64, first: Int64 = 0, last: Int64, rssi: Int, company: Int = 0, model: Int = 0, addr: Int = 0) -> BtrxBearingSource {
        var s = BtrxBearingSource(index: 0, key: key, shortID: "S\(key)", provisional: false, devClass: 0, rgb: 1, flags: 0,
                                  firstHeardUs: first, lastHeardUs: last, reportsIn: 3, reportsUsed: 3, reportsInWindow: 3,
                                  peakAlpha: 1, estimate: nil, latestRay: nil, srcId: Int(key), companyId: company, make: company,
                                  modelKind: BtrxIdentText.modelMfgType, model: model, addrType: addr, logicalId: 0)
        s.lastRssiDbm = rssi
        return s
    }
}
