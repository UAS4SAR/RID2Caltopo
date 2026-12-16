import XCTest
import CBtrxBearing
@testable import R2CCore

final class BtrxRc33Tests: XCTestCase {
    private func ready() -> BtrxReadiness.Input {
        var i = BtrxReadiness.Input()
        i.nowMs = 0
        i.deskReady = true
        i.paired = true
        i.pairedAgeMs = 30_000
        i.droneBuild = 0x0111
        i.deskBuild = 0x010F
        i.steerAgeS = 1
        i.steerImuOk = true
        i.steerImuCal = true
        i.mountCalibrated = true
        i.compassSaved = true
        i.hasBno055 = true
        i.yawAgeS = 1
        i.hasDesignator = true
        i.liveStreams = 1
        i.activeScanRequested = true
        i.healthScanMode = .ACTIVE
        i.scanAckedActive = true
        i.deskLoraRssi = -80
        i.deskLoraSnr = 5
        i.bLinkAgeS = 1
        i.droneHealthAgeS = 1
        i.healthImuOk = true
        return i
    }

    private func arm() -> BtrxImuDropoutHold.State {
        BtrxImuDropoutHold.apply(ready(), state: .init(), explicitUncalibrated: false).state
    }

    func testOneSecondDropoutShowsNoFail() {
        var input = ready()
        input.nowMs = 1_000
        input.steerImuOk = false
        input.healthImuOk = false
        input.mountCalibrated = nil
        input.rollDistrusted = true
        let held = BtrxImuDropoutHold.apply(input, state: arm(), explicitUncalibrated: false)
        XCTAssertNil(held.log)
        let report = BtrxReadiness.evaluate(held.input)
        XCTAssertNil(report.fails.first { ["imu_ok", "imu_mount", "imu_roll"].contains($0.id) })
        XCTAssertFalse(report.fails.contains { $0.text == BtrxReadiness.imuRollText })
        XCTAssertFalse(report.advisories.contains { $0.text == BtrxReadiness.imuRollText })
        XCTAssertNotEqual(held.input.mountCalibrated, nil)
    }

    func testElevenSecondDropoutShowsFails() {
        var input = ready()
        input.nowMs = 11_000
        input.steerImuOk = false
        input.healthImuOk = false
        input.mountCalibrated = nil
        input.rollDistrusted = true
        var state = arm()
        state = BtrxImuDropoutHold.apply(ready(), state: state, explicitUncalibrated: false).state
        var mid = input
        mid.nowMs = 1_000
        state = BtrxImuDropoutHold.apply(mid, state: state, explicitUncalibrated: false).state
        let held = BtrxImuDropoutHold.apply(input, state: state, explicitUncalibrated: false)
        let report = BtrxReadiness.evaluate(held.input)
        XCTAssertNotNil(report.fails.first { $0.id == "imu_ok" })
        XCTAssertTrue(report.fails.contains { $0.text == BtrxReadiness.imuRollText })
    }

    func testExplicitUncalibratedIsImmediate() {
        var input = ready()
        input.nowMs = 500
        input.mountCalibrated = false
        let held = BtrxImuDropoutHold.apply(input, state: arm(), explicitUncalibrated: true)
        XCTAssertEqual(held.input.mountCalibrated, false)
        XCTAssertNil(held.log)
        let report = BtrxReadiness.evaluate(held.input)
        XCTAssertEqual(report.fails.first { $0.id == "imu_mount" }?.text, BtrxReadiness.imuMountText)
    }

    func testRecoveryInsideHoldLogsOnce() {
        var state = arm()
        var dropped = ready()
        dropped.nowMs = 1_000
        dropped.steerImuOk = false
        dropped.healthImuOk = false
        state = BtrxImuDropoutHold.apply(dropped, state: state, explicitUncalibrated: false).state
        var back = ready()
        back.nowMs = 2_000
        let recovered = BtrxImuDropoutHold.apply(back, state: state, explicitUncalibrated: false)
        XCTAssertEqual(recovered.log, "BBREADY hold imu_ok dropout 1000 ms")
        let again = BtrxImuDropoutHold.apply(back, state: recovered.state, explicitUncalibrated: false)
        XCTAssertNil(again.log)
        XCTAssertTrue(BtrxReadiness.evaluate(recovered.input).fails.isEmpty)
    }

    func testStripSuppressesShownIdForFiveMinutes() {
        var state = BtrxFailStrip.State()
        let fails = [(id: "imu_ok", text: BtrxReadiness.imuOkText), (id: "heading", text: BtrxReadiness.headingNoVideo)]
        let shown = BtrxFailStrip.step(state: state, fails: fails, nowMs: 0, dismiss: false)
        XCTAssertEqual(shown.ids, ["imu_ok", "heading"])
        XCTAssertEqual(shown.text, BtrxReadiness.imuOkText + " (+1 more)")
        XCTAssertEqual(shown.logs, ["BBUI strip show ids=imu_ok,heading"])
        state = shown.state
        let dismissed = BtrxFailStrip.step(state: state, fails: fails, nowMs: 1_000, dismiss: true)
        XCTAssertTrue(dismissed.ids.isEmpty)
        XCTAssertEqual(dismissed.logs, [
            "BBUI strip suppress id=imu_ok left_s=300",
            "BBUI strip suppress id=heading left_s=300",
        ])
        let during = BtrxFailStrip.step(state: dismissed.state, fails: fails, nowMs: 200_000, dismiss: false)
        XCTAssertTrue(during.ids.isEmpty)
        let later = BtrxFailStrip.step(state: during.state, fails: [fails[0]], nowMs: 1_000 + BtrxRc33.stripSuppressMs, dismiss: false)
        XCTAssertEqual(later.ids, ["imu_ok"])
        let gone = BtrxFailStrip.step(state: shown.state, fails: [], nowMs: 5_000, dismiss: false)
        XCTAssertEqual(gone.logs.first, "BBUI strip suppress id=imu_ok left_s=300")
        XCTAssertTrue(gone.text == nil)
    }

    func testToastGapAndSessionSilence() {
        var state = BtrxNewToast.State()
        let first = BtrxNewToast.step(state: state, nowMs: 0, candidate: (7, "Apple/0x10-1"))
        XCTAssertEqual(first.text, "New signal: Apple/0x10-1")
        XCTAssertEqual(first.log, "BBUI toast new_source key=7 label=Apple/0x10-1")
        state = first.state
        let still = BtrxNewToast.step(state: state, nowMs: 3_000, candidate: (8, "Other"))
        XCTAssertEqual(still.key, 7)
        XCTAssertNil(still.log)
        let gap = BtrxNewToast.step(state: still.state, nowMs: 4_000, candidate: (8, "Other"))
        XCTAssertNil(gap.text)
        let next = BtrxNewToast.step(state: gap.state, nowMs: 20_000, candidate: (8, "Other"))
        XCTAssertEqual(next.text, "New signal: Other")
        let quiet = BtrxNewToast.step(state: BtrxNewToast.silence(next.state), nowMs: 50_000, candidate: (9, "Later"))
        XCTAssertNil(quiet.text)
        XCTAssertEqual(BtrxRc33.toastDismiss, "BBUI tap id=new_source_dismiss scope=session")
        XCTAssertEqual(BtrxRc33.toastFocus, "BBUI tap id=new_source_focus")
    }

    func testSignalsSortTrendAndStrongest() {
        let now: Int64 = 100_000_000
        let loud = src(1, last: now - 1_000_000, rssi: -40)
        let quiet = src(2, last: now - 2_000_000, rssi: -80)
        let older = src(3, last: now - 40_000_000, rssi: -30)
        let ancient = src(4, last: now - 130_000_000, rssi: -20)
        let ignored = src(5, last: now, rssi: -10, flags: UInt32(BTRX_BEARING_SRC_IGNORED))
        let listed = BtrxSignalsOrder().arrange([quiet, older, ancient, ignored, loud], nowUs: now, holding: false) { _ in false }
        // Build 492: an ignored source is listed (migrated to a mute, which stays listed).
        XCTAssertEqual(listed.map(\.key), [5, 1, 2, 3])
        XCTAssertEqual(BtrxSignalsOrder.strongestKey([quiet, loud, older], nowUs: now), 1)
        var samples: [(Int64, Int)] = []
        BtrxRssiTrend.note(&samples, tUs: 0, rssi: -70)
        BtrxRssiTrend.note(&samples, tUs: 11_000_000, rssi: -66)
        XCTAssertEqual(BtrxRssiTrend.arrow(samples), "↑")
        BtrxRssiTrend.note(&samples, tUs: 12_000_000, rssi: -74)
        XCTAssertEqual(BtrxRssiTrend.arrow([(0, -70), (12_000_000, -74)]), "↓")
        XCTAssertEqual(BtrxRssiTrend.arrow([(0, -70), (12_000_000, -71)]), "→")
        XCTAssertEqual(BtrxRssiTrend.arrow([(12_000_000, -71)]), "·")
        let order = BtrxSignalsOrder()
        let first = order.arrange([loud, quiet], nowUs: now, holding: false) { _ in false }
        let held = order.arrange([quiet, loud], nowUs: now + 1_000_000, holding: true) { _ in false }
        XCTAssertEqual(first.map(\.key), held.map(\.key))
    }

    func testIgnoreRulesAndAppearanceCategory() {
        let apple = subject(company: BtrxRc33.companyApple, ui: "Watch", name: nil)
        XCTAssertTrue(BtrxIgnoreMatch.matches(rule: BtrxRc33.hideApple, subject: apple))
        XCTAssertTrue(BtrxIgnoreMatch.matches(rule: BtrxRc33.androidSearch, subject: subject(company: 0, ui: "Apple Watch", name: "x")))
        XCTAssertTrue(BtrxIgnoreMatch.matches(rule: BtrxRc33.hideSamsung, subject: subject(company: 0, ui: "Phone", name: "Samsung Galaxy")))
        XCTAssertTrue(BtrxIgnoreMatch.matches(rule: BtrxRc33.hideSamsung, subject: subject(company: 0, ui: "Samsung", name: nil)))  // same as Android: uiName prefix counts
        XCTAssertTrue(BtrxIgnoreMatch.matches(rule: BtrxRc33.hideAppliances, subject: subject(company: BtrxRc33.companyVictron, ui: "x", name: "x")))
        XCTAssertTrue(BtrxIgnoreMatch.matches(rule: BtrxRc33.hideAppliances, subject: subject(company: BtrxRc33.companyOtodata, ui: "x", name: nil)))
        XCTAssertTrue(BtrxIgnoreMatch.matches(rule: BtrxRc33.hideAppliances, subject: subject(company: 1, ui: "Hall cam-1", name: nil)))
        XCTAssertTrue(BtrxIgnoreMatch.matches(rule: BtrxRc33.iphoneSearch, subject: subject(company: BtrxRc33.companyGoogle, ui: "Pixel", name: "Pixel")))
        XCTAssertTrue(BtrxIgnoreMatch.matches(rule: BtrxRc33.iphoneSearch, subject: subject(company: 1, ui: "x", name: "x", services: [0xFE2C])))
        XCTAssertFalse(BtrxIgnoreMatch.matches(rule: BtrxRc33.iphoneSearch, subject: subject(company: 1, ui: "x", name: "x", services: [0x180F])))
        let charger = subject(company: 1, ui: "desk charger", name: "desk charger", appearance: 0x0340)
        XCTAssertTrue(BtrxIgnoreMatch.matches(rule: BtrxRc33.hideAppliances, subject: charger))
        XCTAssertEqual(BtrxRc33.appearanceCategory(0x0340), 0x0340 >> 6)
        XCTAssertTrue(BtrxIgnoreMatch.matches(rule: BtrxRc33.hideAppliances, subject: charger, appearanceCategory: BtrxRc33.appearanceCategory(0x0340)))
        XCTAssertFalse(BtrxIgnoreMatch.matches(rule: BtrxRc33.hideAppliances, subject: charger, appearanceCategory: 1))
        XCTAssertFalse(BtrxIgnoreMatch.appearanceOk(13, nil))
        let band = subject(company: 1, ui: "band", name: "band", appearance: 0x0340)
        XCTAssertFalse(BtrxIgnoreMatch.matches(rule: BtrxRc33.hideAppliances, subject: band, appearanceCategory: BtrxRc33.appearanceCategory(0x0340)))
        for id in BtrxRc33.ruleIds { XCTAssertNotNil(BtrxRc33.presetTitles[id]) }
    }

    func testRowIgnoreMatchesSrcAndLogicalAndNothingIsRestored() throws {
        let row = BtrxIgnoreRow(src: 12, addr: nil, logical: 4)
        XCTAssertEqual(row.logToken, "src:12+logical:4")
        XCTAssertTrue(row.matches(subject(company: 1, ui: "A", name: "A", key: 1, src: 12, logical: 4)))
        XCTAssertFalse(row.matches(subject(company: 1, ui: "A", name: "A", key: 1, src: 12, logical: 0)))
        XCTAssertFalse(row.matches(subject(company: 1, ui: "A", name: "A", key: 1, src: 99, logical: 4)))
        XCTAssertFalse(row.matches(subject(company: 1, ui: "A", name: "A", key: 2, src: 1, logical: 2)))
        let name = "btrx-rc33-match-" + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        let store = BtrxIgnoreStore(defaults: defaults)
        store.muteSource(subject(company: 1, ui: "S", name: "S", key: 99, src: 0, logical: 0))
        XCTAssertTrue(store.hides(subject(company: 1, ui: "S", name: "S", key: 99, src: 0, logical: 0), focusKey: 0))
        XCTAssertEqual(BtrxRc33.restoreIgnoredCount(ruleCount: 1, rowCount: 1), 0)
        XCTAssertEqual(BtrxRc33.restoreIgnoredCount(ruleCount: 0, rowCount: 0), 0)
        let restored = store.restore()
        XCTAssertEqual(restored.rows, 0)
        XCTAssertEqual(restored.rules, 0)
        XCTAssertEqual(restored.log, BtrxRc33.restoreLog(rows: 0, rules: 0))
        defaults.removePersistentDomain(forName: name)
    }

    /// Session mute count: rows, sources with no src id, and Hide… matches. A focused rule match stays visible.
    func testMutedCountIsRowsSessionKeysAndRuleHides() {
        let focused = subject(company: BtrxRc33.companyApple, ui: "Watch", name: "Watch", key: 7, src: 7, focus: true)
        let hidden = subject(company: BtrxRc33.companyApple, ui: "Phone", name: "Phone", key: 8, src: 8)
        let plain = subject(company: 1, ui: "Garmin", name: "Garmin", key: 3, src: 3)
        XCTAssertEqual(
            3,
            BtrxRc39Display.mutedCount(rows: 1, sessionKeys: 1, subjects: [focused, hidden, plain], focusKey: 7, rules: [BtrxRc33.hideApple])
        )
        XCTAssertEqual("Signals: active 2, muted 3", BtrxRc39Display.signalsSummary(active: 2, muted: 3))
        XCTAssertFalse(BtrxRc39Display.signalsSummary(active: 2, muted: 3).contains("saved"))
        XCTAssertFalse(BtrxRc39Display.signalsSummary(active: 2, muted: 3).contains("ignored"))
    }

    /// Build 466: rows and rules are not written. Launch deletes the two stale defaults keys.
    func testRowsAndRulesAreNotPersistedAndStaleKeysAreDeleted() throws {
        XCTAssertEqual(BtrxIgnoreStore.rulesKey, "btrx.ignore.rules")
        XCTAssertEqual(BtrxIgnoreStore.rowsKey, "btrx.ignore.rows")
        let name = "btrx-rc33-" + UUID().uuidString
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        defaults.set("hide_apple", forKey: BtrxIgnoreStore.rulesKey)
        defaults.set("src:1", forKey: BtrxIgnoreStore.rowsKey)
        let store = BtrxIgnoreStore(defaults: defaults)
        XCTAssertNil(defaults.object(forKey: BtrxIgnoreStore.rulesKey))
        XCTAssertNil(defaults.object(forKey: BtrxIgnoreStore.rowsKey))
        XCTAssertTrue(BtrxIgnoreStore.deletedStalePrefs)
        let tapped = subject(company: 1, ui: "A", name: "A", key: 0xAB, src: 4, logical: 9, short: "Aa")
        let linked = subject(company: 1, ui: "B", name: "B", key: 0xCD, src: 5, logical: 9, short: "Bb", rssi: -40)
        var loud = tapped
        loud.rssi = -30
        let logs = store.ignoreRow(loud, among: [loud, linked, subject(company: 1, ui: "C", name: "C", key: 1, src: 6, logical: 3, short: "Cc")])
        XCTAssertEqual(logs[0], "BBIGN row src=Aa logical=9 pod=1")
        XCTAssertTrue(logs.contains("BBIGN row src=Bb logical=9 pod=1"))
        XCTAssertEqual(store.setRule(BtrxRc33.hideApple, on: true), "BBIGN rule on=hide_apple")
        XCTAssertNil(store.setRule(BtrxRc33.hideApple, on: true))
        XCTAssertEqual(store.setRule(BtrxRc33.hideApple, on: false), "BBIGN rule off=hide_apple")
        _ = store.setRule(BtrxRc33.hideSamsung, on: true)
        XCTAssertNil(defaults.object(forKey: BtrxIgnoreStore.rulesKey))
        XCTAssertNil(defaults.object(forKey: BtrxIgnoreStore.rowsKey))
        let plan = store.plan([tapped, subject(company: BtrxRc33.companySamsung, ui: "S", name: "Samsung", key: 8, src: 8, logical: 0, short: "Ss")], focusKey: 8)
        XCTAssertTrue(plan.hideKeys.contains(tapped.key))
        XCTAssertFalse(plan.hideKeys.contains(8))
        XCTAssertEqual(plan.logs, [
            "BBIGN hidden src=4 logical=9 by=row:src:4+logical:9",
            "BBIGN rule keep focus src=Ss rule=hide_samsung",
        ])
        let again = store.plan([subject(company: BtrxRc33.companySamsung, ui: "S", name: "Samsung", key: 8, src: 8, logical: 0, short: "Ss")], focusKey: 8)
        XCTAssertTrue(again.logs.isEmpty)
        let reloaded = BtrxIgnoreStore(defaults: defaults)
        XCTAssertEqual(reloaded.rowCount, 0)
        XCTAssertEqual(reloaded.sessionKeyCount, 0)
        XCTAssertFalse(reloaded.ruleOn(BtrxRc33.hideSamsung))
        let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
        let rc33 = try String(contentsOf: root.appendingPathComponent("Sources/R2CCore/Btrx/BtrxRc33.swift"), encoding: .utf8)
        let model = try String(contentsOf: root.appendingPathComponent("Sources/R2CCore/Btrx/BtrxDeskPodModel.swift"), encoding: .utf8)
        XCTAssertFalse(rc33.contains("defaults.set"))
        XCTAssertTrue(rc33.contains("defaults.removeObject(forKey: Self.rulesKey)"))
        XCTAssertTrue(rc33.contains("defaults.removeObject(forKey: Self.rowsKey)"))
        XCTAssertTrue(model.contains("BBUI scan mute_reset app=\\(appCount) pod=op0"))
        XCTAssertTrue(model.contains("clearPodMutesForScan"))
        XCTAssertEqual(BtrxRc33.podMuteLimit, BtrxPodMuteSync.limit)
        defaults.removePersistentDomain(forName: name)
    }

    func testPodSlotsPreferLouderRowIgnores() {
        var sources: [BtrxPodMuteSync.Source] = []
        for n in 1...10 {
            sources.append(BtrxPodMuteSync.Source(srcId: n, logicalId: n, label: "r\(n)", ageMs: 0, firstHeardUs: Int64(n), prio: BtrxPodMuteSync.prioRow, rssiDbm: -n))
        }
        sources.append(BtrxPodMuteSync.Source(srcId: 100, logicalId: 100, label: "rule", ageMs: 0, firstHeardUs: 1, prio: BtrxPodMuteSync.prioRule, rssiDbm: -1))
        let kept = BtrxPodMuteSync.desired(sources).kept
        XCTAssertEqual(kept.count, 8)
        XCTAssertEqual(kept.map(\.srcId), Array(1...8))
        XCTAssertFalse(kept.contains { $0.prio == BtrxPodMuteSync.prioRule })
    }

    func testWhereNextAndBearingChip() {
        var s = src(1, last: 0, rssi: -50)
        let cue = BtrxWhereNext.line(s, droneLat: nil, droneLon: nil, yawDeg: nil, nowUs: 0)
        XCTAssertTrue(cue.hasPrefix("Where next: "))
        XCTAssertFalse(cue.contains(" m from the drone"))
        let ray = BtrxBearingRay(apexLat: 38, apexLon: -121, centreTrueDeg: 10, halfWidthDeg: 5, lengthM: 100, mirrorTrueDeg: nil, tUs: 0)
        s = BtrxBearingSource(index: 0, key: 1, shortID: "A", provisional: false, devClass: 1, rgb: 1, flags: 0,
                              firstHeardUs: 0, lastHeardUs: 0, reportsIn: 1, reportsUsed: 1, reportsInWindow: 1,
                              peakAlpha: 1, estimate: BtrxBearingEstimate(lat: 38.001, lon: -121, axisMajor1sM: 5, axisMinor1sM: 2, axisMajorDeg: 0,
                                                                         ambiguous: false, secondLat: 0, secondLon: 0, secondMass: 0),
                              latestRay: ray, companyId: 0, logicalId: 0)
        let next = BtrxWhereNext.line(s, droneLat: nil, droneLon: nil, yawDeg: nil, nowUs: 0)
        XCTAssertTrue(next.hasPrefix("Where next: "))
        XCTAssertTrue(next.contains(" m from the drone"))
        let status = "Bearing layer: no reports from the paired Drone Pod\n" + BtrxReadiness.imuRollText
        XCTAssertEqual(BtrxBearingChipLine.line(statusLine: status, stripIds: [], readinessTexts: [BtrxReadiness.imuRollText]),
                       "Bearing layer: no reports from the paired Drone Pod")
        XCTAssertNil(BtrxBearingChipLine.line(statusLine: status, stripIds: ["link"], readinessTexts: []))
        XCTAssertNil(BtrxBearingChipLine.line(statusLine: BtrxReadiness.imuRollText, stripIds: [], readinessTexts: [BtrxReadiness.imuRollText]))
        XCTAssertNil(BtrxBearingChipLine.line(statusLine: "Bearing layer: no heading from Alpha video (DJI SEI)", stripIds: ["heading"], readinessTexts: []))
    }

    func testChipStrings() {
        XCTAssertEqual(BtrxRc33.sheetTitle, "BTRX status")
        XCTAssertEqual(BtrxRc33.openDesk, "Open Desk Pod screen")
        XCTAssertEqual(BtrxRc33.showSignals, "Show signals list")
        XCTAssertEqual(BtrxRc33.hideSignals, "Hide signals list")
        XCTAssertEqual(BtrxRc33.chipTap("BTRX ready"), "BBUI tap id=btrx_chip state=BTRX ready")
        XCTAssertEqual(BtrxRc33.sheetTap("show"), "BBUI tap id=btrx_sheet_show")
        XCTAssertEqual(BtrxRc33.panelShown("pill"), "BBUI panel signals shown via=pill")
        XCTAssertEqual(BtrxRc33.panelShown("sheet"), "BBUI panel signals shown via=sheet")
        XCTAssertEqual(BtrxRc33.panelHidden, "BBUI panel signals hidden")
        XCTAssertEqual(BtrxRc33.stripDismiss, "BBUI tap id=strip_dismiss")
        XCTAssertEqual(BtrxRc33.holdMs, 10_000)
        XCTAssertEqual(BtrxRc33.stripSuppressMs, 300_000)
        XCTAssertEqual(BtrxRc33.newToastMs, 4_000)
        XCTAssertEqual(BtrxRc33.newToastGapMs, 20_000)
    }

    private func subject(company: Int, ui: String, name: String?, key: UInt64 = 1, src: Int = 1, logical: Int = 0,
                         short: String = "Q", services: [Int] = [], appearance: Int? = nil, rssi: Int? = -60,
                         focus: Bool = false) -> BtrxIgnoreSubject {
        BtrxIgnoreSubject(key: key, srcId: src, logicalId: logical, shortId: short, companyId: company, uiName: ui,
                          name: name, serviceIds: services, appearance: appearance, rssi: rssi, focus: focus)
    }

    private func src(_ key: UInt64, last: Int64, rssi: Int?, flags: UInt32 = 0) -> BtrxBearingSource {
        BtrxBearingSource(index: 0, key: key, shortID: "S\(key)", provisional: false, devClass: 1, rgb: 1, flags: flags,
                          firstHeardUs: 0, lastHeardUs: last, reportsIn: 1, reportsUsed: 1, reportsInWindow: 1,
                          peakAlpha: 1, estimate: nil, latestRay: nil, lastRssiDbm: rssi, companyId: 0, logicalId: Int(key))
    }
}
