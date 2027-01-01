import XCTest
import CBtrxBearing
@testable import R2CCore

/// RC-35. Distances checked against ~/agent-tools/btrx-repair/rc35/ray-errors-0934.txt:
/// first 60811 ray in that file is 09:34:02.853 PT, 17.4 m from the inferred Note 9, rssi −87, ray 168.5°,
/// error −98.6°. Peak −75 is 09:34:07.715 at 10.7 m. The spec clocks (09:34:03.215 / .531 and 09:34:07.271,
/// and 09:26:38 at 43.6 m / −92) are the ones replayed here. Ellipse length is not in that file; the
/// fixture uses a 400 m ray, matching the Android replay. The morning estimate was 0.
final class BtrxRc35Tests: XCTestCase {
    private let samsung: UInt64 = 60811

    func testShowCuesIgnoreIsNotAMuteAndScanKeepsRc34() {
        XCTAssertFalse(BtrxRc35.showCues(mode: .ignore, own: false, row: false, user: false, rule: false, launch: false, steerBit5: false, muteTableFull: false))
        XCTAssertTrue(BtrxRc35.showCues(mode: .scan, own: false, row: false, user: false, rule: false, launch: false, steerBit5: true, muteTableFull: true))
        XCTAssertFalse(BtrxRc35.showCues(mode: .scan, own: false, row: true, user: false, rule: false, launch: false, steerBit5: true, muteTableFull: true))
        XCTAssertTrue(BtrxRc35.showCues(mode: .scan, own: false, row: false, user: false, rule: false, launch: true, steerBit5: false, muteTableFull: false))
        XCTAssertFalse(BtrxRc35.showCues(mode: .scan, own: true, row: false, user: false, rule: false, launch: false, steerBit5: false, muteTableFull: false))
        XCTAssertFalse(BtrxRc35.podMute(forListenMode: .ignore))
        XCTAssertFalse(BtrxRc35.podMute(forListenMode: .scan))
    }

    func testListenCountsResetAndDoNotUseAPodSlot() {
        var state = BtrxListenGate.State()
        let on = BtrxListenGate.setMode(state, to: .ignore)
        XCTAssertEqual(on.logs, ["BBUI listen mode=ignore reason=user"])
        state = on.state
        let sight = BtrxNewSignalPanel.Sighting(key: samsung, srcId: 60811, label: "Samsung/0x42-4", tUs: 1, cues: true)
        var noted = BtrxListenGate.note(state, sightings: [sight])
        XCTAssertEqual(noted.state.broadcasts, 1)
        XCTAssertEqual(noted.state.sourceIds, [60811])
        XCTAssertTrue(noted.logs.isEmpty)
        noted = BtrxListenGate.note(noted.state, sightings: [sight])
        XCTAssertEqual(noted.state.broadcasts, 1, "same report is not counted twice")
        var burst = noted.state
        for n in 2...16 {
            let next = BtrxNewSignalPanel.Sighting(key: samsung, srcId: 60811, label: "Samsung/0x42-4", tUs: Int64(n), cues: true)
            let step = BtrxListenGate.note(burst, sightings: [next])
            burst = step.state
            if n == 16 { XCTAssertEqual(step.logs, ["BBUI listen drop src=60811 n=16"]) }
            else { XCTAssertTrue(step.logs.isEmpty) }
        }
        XCTAssertEqual(burst.sourceIds.count, 1)
        let back = BtrxListenGate.setMode(burst, to: .scan)
        XCTAssertEqual(back.logs, ["BBUI listen mode=scan reason=user"])
        XCTAssertEqual(back.state.broadcasts, 16, "leaving Ignore keeps the count until Ignore is entered again")
        let again = BtrxListenGate.setMode(back.state, to: .ignore)
        XCTAssertEqual(again.state.broadcasts, 0)
        XCTAssertTrue(again.state.sourceIds.isEmpty)
    }

    func testTrendHysteresisIsThreeDbOverThreeSeconds() {
        XCTAssertEqual(BtrxRc35.trend(samples: []), .unknown)
        XCTAssertEqual(BtrxRc35.trend(samples: [(0, -87)]), .unknown)
        XCTAssertEqual(BtrxRc35.trend(samples: [(0, -80), (1_000, -70)]), .unknown, "under 3 s")
        XCTAssertEqual(BtrxRc35.trend(samples: [(0, -80), (4_000, -81)]), .steady, "1 dB flicker")
        XCTAssertEqual(BtrxRc35.trend(samples: [(0, -80), (4_000, -78)]), .steady)
        XCTAssertEqual(BtrxRc35.trend(samples: [(0, -87), (4_056, -75)]), .stronger)
        XCTAssertEqual(BtrxRc35.trend(samples: [(0, -70), (4_000, -76)]), .weaker)
        XCTAssertEqual(BtrxTrend.stronger.token, "↑")
        XCTAssertEqual(BtrxTrend.weaker.token, "↓")
        XCTAssertEqual(BtrxTrend.steady.token, "")
        XCTAssertEqual(BtrxRc35.trendLog(src: 60811, dir: "up", rssi: -75), "BBTREND src=60811 dir=up rssi=-75 dBm")
        XCTAssertNil(BtrxTrend.unknown.logDir)
    }

    func testHeadingStaysOnDjiSeiUnlessATrustedPodHeadingIsUsed() {
        let roll = BtrxRc35.heading(rollDistrusted: true, dropout: true, uncalibrated: true, compassUntrusted: true, podHeadingUsed: true)
        XCTAssertEqual(roll.source, "dji_sei_cam")
        XCTAssertFalse(roll.imuTrusted)
        XCTAssertEqual(roll.reason, "roll_distrusted")
        XCTAssertEqual(roll.logLine, "BBHEAD src=dji_sei_cam imu=untrusted reason=roll_distrusted")
        XCTAssertEqual(BtrxRc35.heading(rollDistrusted: false, dropout: true, uncalibrated: false, compassUntrusted: false, podHeadingUsed: false).reason, "dropout")
        XCTAssertEqual(BtrxRc35.heading(rollDistrusted: false, dropout: false, uncalibrated: true, compassUntrusted: false, podHeadingUsed: false).reason, "uncal")
        XCTAssertEqual(BtrxRc35.heading(rollDistrusted: false, dropout: false, uncalibrated: false, compassUntrusted: true, podHeadingUsed: false).reason, "compass")
        let trusted = BtrxRc35.heading(rollDistrusted: false, dropout: false, uncalibrated: false, compassUntrusted: false, podHeadingUsed: false)
        XCTAssertEqual(trusted.source, BtrxRc35.headingDji)
        XCTAssertTrue(trusted.imuTrusted)
        XCTAssertNil(trusted.logLine)
        XCTAssertEqual(BtrxRc35.bbhead(src: BtrxRc35.headingDji, trust: BtrxRc35.ImuTrust()), "BBHEAD src=dji_sei_cam imu=trusted")
        XCTAssertEqual(BtrxRc35.bbhead(src: BtrxRc35.headingDji, trust: BtrxRc35.ImuTrust(rollDistrusted: true)),
                       "BBHEAD src=dji_sei_cam imu=untrusted reason=roll_distrusted")
        let pod = BtrxRc35.heading(rollDistrusted: false, dropout: false, uncalibrated: false, compassUntrusted: false, podHeadingUsed: true)
        XCTAssertEqual(pod.source, "pod_imu")
        XCTAssertEqual(BtrxRc35.headingCaption(roll.source), "Heading: drone camera (heading_src=dji_sei_cam)")
        let cue = BtrxRc35.whereNext(classic: "Direction: AHEAD (rough, 0 s ago)", imuTrusted: false, trend: .unknown, rssi: -87)
        XCTAssertEqual(cue.primary, "Heard, watching strength · -87 dBm")
        XCTAssertFalse(cue.primary.contains("Direction:"))
        XCTAssertEqual(cue.secondary, "Direction: AHEAD (rough, 0 s ago)")
        let stronger = BtrxRc35.whereNext(classic: "Direction: AHEAD (rough, 0 s ago)", imuTrusted: false, trend: .stronger, rssi: -75)
        XCTAssertTrue(stronger.primary.hasPrefix("Getting stronger"))
        XCTAssertEqual(BtrxRc35.whereNext(classic: "Where next: Direction: AHEAD (0 s ago)", imuTrusted: true, trend: .stronger, rssi: -75).primary,
                       "Where next: Direction: AHEAD (0 s ago)")
    }

    func testSearchEllipseStartsLargeAndUsesAWideEstimate() {
        let one = BtrxRc35.searchEllipse(ray(reports: 1, length: 400, half: 3))
        XCTAssertNil(one)
        var tight = BtrxRc35.EllipseRequest(show: true, ageUs: 0, reports: 16, estimateLat: 39.15, estimateLon: -121.13,
                                            estimateMajorM: 10, estimateMinorM: 6, estimateAxisDeg: 20)
        let est = BtrxRc35.searchEllipse(tight)
        XCTAssertEqual(est?.kind, "estimate")
        XCTAssertEqual(est?.majorM ?? 0, 20, accuracy: 0.01)
        let wide = BtrxRc35.EllipseRequest(show: true, ageUs: 0, reports: 2, estimateLat: 39.15, estimateLon: -121.13,
                                           estimateMajorM: 40, estimateMinorM: 20, estimateAxisDeg: 10)
        XCTAssertEqual(BtrxRc35.searchEllipse(wide)?.majorM ?? 0, 80, accuracy: 0.01)
        let over = BtrxRc35.EllipseRequest(show: true, focused: true, ageUs: 0, reports: 8, estimateLat: 39.15, estimateLon: -121.13,
                                           estimateMajorM: 55, estimateMinorM: 20, estimateAxisDeg: 10)
        XCTAssertNil(BtrxRc35.searchEllipse(over))
        let atCap = BtrxRc35.EllipseRequest(show: true, focused: true, ageUs: 0, reports: 8, estimateLat: 39.15, estimateLon: -121.13,
                                            estimateMajorM: 50, estimateMinorM: 20, estimateAxisDeg: 10)
        XCTAssertEqual(BtrxRc35.searchEllipse(atCap)?.majorM ?? 0, 100, accuracy: 0.01)
        tight.ageUs = 6_000_000
        XCTAssertEqual(BtrxRc35.searchEllipse(tight)?.faint, false)
        tight.ageUs = 9_000_000
        XCTAssertNotNil(BtrxRc35.searchEllipse(tight))
        tight.ageUs = 61_000_000
        XCTAssertEqual(BtrxRc35.searchEllipse(tight)?.faint, true)
        tight.ageUs = 601_000_000
        XCTAssertNil(BtrxRc35.searchEllipse(tight))
        tight.focused = true
        XCTAssertNotNil(BtrxRc35.searchEllipse(tight))
        var hidden = ray(reports: 1, length: 400, half: 3)
        hidden.show = false
        XCTAssertNil(BtrxRc35.searchEllipse(hidden))
    }

    func testPanelStaysAndDoesNotDumpOnTheIgnoreToScanSwitch() {
        var state = BtrxNewSignalPanel.State()
        let a = sight(1, tUs: 0)
        let first = BtrxNewSignalPanel.step(state: state, nowMs: 0, mode: .scan, sightings: [a])
        state = first.state
        XCTAssertEqual(first.visible?.key, 1)
        XCTAssertEqual(first.actions, [BtrxRc35.focus, BtrxRc35.ignore, BtrxRc35.closeMark])
        XCTAssertFalse(first.logs.contains("BBUI toast new_source key=1 label=A"))
        XCTAssertTrue(first.logs.contains("BBUI panel new_source key=1 label=A"))
        let held = BtrxNewSignalPanel.step(state: state, nowMs: 1_000, mode: .scan, sightings: [a, sight(2, tUs: 1_000)])
        XCTAssertEqual(held.visible?.key, 1, "the current card has not had its look")
        XCTAssertEqual(held.count, 2)
        XCTAssertEqual(held.logs, [])
        let replaced = BtrxNewSignalPanel.step(state: held.state, nowMs: 3_000, mode: .scan, sightings: [sight(3, tUs: 3_000)])
        XCTAssertEqual(replaced.visible?.key, 3)
        XCTAssertEqual(replaced.index, 1)
        XCTAssertEqual(replaced.count, 3)
        let dismissed = BtrxNewSignalPanel.act(replaced.state, .dismiss, nowMs: 3_100, mode: .scan)
        XCTAssertEqual(dismissed.logs.first, BtrxRc33.toastDismiss)
        XCTAssertFalse(dismissed.state.items.contains { $0.key == 3 })
        XCTAssertTrue(dismissed.state.closed.contains(3))
        let ignored = BtrxNewSignalPanel.act(dismissed.state, .ignore, nowMs: 3_200, mode: .scan)
        XCTAssertEqual(ignored.logs.first, "BBUI tap id=new_source_ignore")
        var during = BtrxNewSignalPanel.seed(BtrxNewSignalPanel.State(), sightings: [sight(9, tUs: 0)], mode: .ignore)
        let hidden = BtrxNewSignalPanel.step(state: during, nowMs: 10, mode: .ignore, sightings: [sight(9, tUs: 5_000)])
        during = hidden.state
        XCTAssertNil(hidden.visible)
        XCTAssertTrue(during.heardDuringIgnore.contains(9))
        let shown = BtrxNewSignalPanel.step(state: during, nowMs: 20_000, mode: .scan, sightings: [sight(9, tUs: 20_000)])
        XCTAssertEqual(shown.visible?.key, 9, "first shown report after Scan opens the panel")
        XCTAssertEqual(shown.count, 1)
    }

    func testDeviceInfoRowsAreOmittedWhenEmpty() {
        XCTAssertEqual(BtrxRc35.deviceInfoRows(manufacturer: " ", model: nil, serial: nil, firmware: nil, hardware: nil), [])
        XCTAssertEqual(BtrxRc35.deviceInfoRows(manufacturer: "Samsung", model: "SM-N960U", serial: nil, firmware: "1.2", hardware: nil),
                       ["Manufacturer: Samsung", "Model: SM-N960U", "Firmware: 1.2"])
        XCTAssertEqual(BtrxRc35.addressWords(0), "public")
        XCTAssertEqual(BtrxRc35.addressWords(2), "random")
        let card = BtrxRc35.signalContent(label: "Samsung/0x42-4", company: "Samsung", kind: "Samsung device", addrType: 0,
                                          rssi: -87, trend: .unknown, firstSeenAgeS: 4, distanceM: 17.4, reports: 4,
                                          serviceIds: [], info: nil)
        XCTAssertEqual(card.title, "Samsung/0x42-4")
        XCTAssertTrue(card.rows.contains("Company: Samsung"))
        XCTAssertTrue(card.rows.contains("Address: public"))
        XCTAssertTrue(card.rows.contains("Heard, watching strength · -87 dBm"))
        XCTAssertTrue(card.rows.contains("17.4 m from the drone"))
        XCTAssertTrue(card.rows.contains("4 reports"))
        XCTAssertTrue(card.rows.contains("First seen 4 s ago"))
        XCTAssertEqual(BtrxRc35.firstSeen(ageS: 4), "First seen 4 s ago")
        XCTAssertEqual(BtrxRc35.companyText(maker: "Samsung", companyId: 0x0075), "Samsung")
        XCTAssertEqual(BtrxRc35.companyText(maker: nil, companyId: 0x00E0), "0x00E0")
        XCTAssertEqual(BtrxRc35.companyText(maker: "  ", companyId: 0x00E0), "0x00E0")
        XCTAssertNil(BtrxRc35.companyText(maker: nil, companyId: 0))
        XCTAssertEqual(BtrxRc35.servicesLine([0, 0x180F, 0x180F, 0x180A]), "Services: 0x180F, 0x180A")
        XCTAssertNil(BtrxRc35.servicesLine([0]))
        XCTAssertEqual(BtrxRc35.panelPosition(1, 2), "1 of 2")
        let unknown = BtrxRc35.signalContent(label: "A", company: nil, kind: BtrxRc34.kindUnknown, addrType: 0xFF,
                                             rssi: nil, trend: .unknown, firstSeenAgeS: nil, distanceM: nil, reports: nil,
                                             serviceIds: [], info: nil)
        XCTAssertFalse(unknown.rows.contains("unknown device"))
        XCTAssertFalse(card.rows.joined(separator: " ").lowercased().contains("mac"))
        XCTAssertEqual(BtrxRc35.ignoringLine(broadcasts: 128, sources: 14, compact: false), "BTRX IGNORING · 128 broadcasts from 14 sources")
        XCTAssertEqual(BtrxRc35.ignoringLine(broadcasts: 128, sources: 14, compact: true), "IGNORING 128 / 14")
    }

    func testReplayMorningBurstAndIgnoreThenScan() {
        let a = BtrxRc35.replay([burst(0, rssi: -87, reports: 1, distance: 17.4),
                                 burst(316, rssi: -87, reports: 2, distance: 17.4),
                                 burst(4_056, rssi: -75, reports: 3, distance: 10.7)])
        XCTAssertEqual(a.count, 3)
        XCTAssertEqual(a[0].mode, .scan)
        XCTAssertFalse(a[0].cueSuppressed)
        XCTAssertTrue(a[0].panelVisible)
        XCTAssertTrue(a[0].panelActions.contains(BtrxRc35.focus))
        XCTAssertTrue(a[0].panelActions.contains(BtrxRc35.ignore))
        XCTAssertTrue(a[0].panelActions.contains(BtrxRc35.closeMark))
        XCTAssertEqual(a[0].trend, "unknown")
        XCTAssertEqual(a[0].headingSrc, "dji_sei_cam")
        XCTAssertFalse(a[0].primaryCue.contains("Direction:"))
        XCTAssertEqual(a[0].primaryCue, "Heard, watching strength · -87 dBm")
        XCTAssertFalse(a[0].provisionalLarge)
        XCTAssertNil(a[0].ellipseMajor)
        XCTAssertEqual(a[0].distance, "17.4 m from the drone")
        XCTAssertTrue(a[0].listShown)
        XCTAssertFalse(a[0].podMuted)
        XCTAssertTrue(a[1].panelVisible)
        XCTAssertEqual(a[1].trend, "unknown")
        XCTAssertEqual(a[2].trend, "stronger")
        XCTAssertTrue(a[2].panelVisible, "Focus was not tapped, so the panel is still up")
        XCTAssertFalse(a[2].cueSuppressed)
        XCTAssertTrue(a[2].primaryCue.hasPrefix("Getting stronger"))
        XCTAssertEqual(a[2].headingSrc, "dji_sei_cam")
        XCTAssertFalse(a[2].provisionalLarge)
        XCTAssertNil(a[2].ellipseMajor)

        // 09:26:38 during Ignore, then Scan, then the 09:34 report. Not hidden for having been heard in Ignore.
        var early = burst(0, rssi: -92, reports: 1, distance: 43.6)
        early.mode = .ignore
        early.rayDeg = nil
        var switched = burst(1_000, rssi: -92, reports: 1, distance: nil)
        switched.report = false
        switched.mode = .scan
        var later = burst(8_000, rssi: -87, reports: 2, distance: 17.4)
        later.mode = .scan
        let b = BtrxRc35.replay([early, switched, later])
        XCTAssertTrue(b[0].cueSuppressed)
        XCTAssertFalse(b[0].panelVisible)
        XCTAssertFalse(b[0].listShown)
        XCTAssertFalse(b[0].podMuted)
        XCTAssertGreaterThanOrEqual(b[0].broadcasts, 1)
        XCTAssertGreaterThanOrEqual(b[0].distinctSources, 1)
        XCTAssertFalse(b[1].panelVisible)
        XCTAssertFalse(b[2].cueSuppressed)
        XCTAssertTrue(b[2].panelVisible)
        XCTAssertTrue(b[2].listShown)
        XCTAssertFalse(b[2].provisionalLarge)
        XCTAssertNil(b[2].ellipseMajor)
        XCTAssertFalse(b[2].podMuted)

        // RC-34 15:45:33 PT Dec 5: src 60811, peak −77, bit 5, mute table full, the app did not ask.
        let scan = rc34(mode: .scan)
        let ignore = rc34(mode: .ignore)
        let shown = BtrxRc35.replay([scan])[0]
        let suppressed = BtrxRc35.replay([ignore])[0]
        XCTAssertFalse(shown.cueSuppressed)
        XCTAssertTrue(shown.listShown)
        XCTAssertTrue(shown.panelVisible)
        XCTAssertFalse(shown.podMuted)
        XCTAssertTrue(suppressed.cueSuppressed)
        XCTAssertFalse(suppressed.listShown)
        XCTAssertFalse(suppressed.panelVisible)
        XCTAssertFalse(suppressed.podMuted)
        XCTAssertGreaterThanOrEqual(suppressed.broadcasts, 1)
    }

    func testIgnoreHidesTheMapDrawAndKeepsTheDefaultScanPath() {
        let s = BtrxBearingSource(index: 0, key: 1, shortID: "aa", provisional: false, devClass: 0, rgb: 1, flags: 0,
                                  firstHeardUs: 0, lastHeardUs: 0, reportsIn: 1, reportsUsed: 1, reportsInWindow: 1,
                                  peakAlpha: 1, estimate: nil, latestRay: nil)
        XCTAssertEqual(BtrxBearingView.drawMode(s, focusKey: 1, focusActive: true, hideOthers: false, listen: .ignore), .hidden)
        XCTAssertFalse(BtrxBearingDrawLog.included(s, focusKey: 1, listen: .ignore))
        XCTAssertTrue(BtrxBearingDrawLog.included(s, focusKey: 1, listen: .ignore, forLog: true))
        XCTAssertTrue(BtrxBearingDrawLog.included(s, focusKey: 1, forLog: true))
        XCTAssertEqual(BtrxBearingView.drawMode(s, focusKey: 0, focusActive: false, hideOthers: false), .full)
    }

    private func sight(_ key: UInt64, tUs: Int64) -> BtrxNewSignalPanel.Sighting {
        BtrxNewSignalPanel.Sighting(key: key, srcId: Int(key), label: key == 1 ? "A" : "S\(key)", tUs: tUs, cues: true)
    }

    private func ray(reports: Int, length: Double, half: Double) -> BtrxRc35.EllipseRequest {
        BtrxRc35.EllipseRequest(show: true, ageUs: 0, reports: reports, rayLat: 39.15, rayLon: -121.13,
                                rayBearingDeg: 168.5, rayLengthM: length, rayHalfWidthDeg: half,
                                fallbackLat: 39.15, fallbackLon: -121.13)
    }

    func testRc36LaunchIgnoreDropsAndScanGrows() {
        let session = BtrxListenSession.shared
        session.resetForTest()
        defer { session.resetForTest() }
        XCTAssertEqual(session.beginLaunch(), "BBUI listen mode=ignore reason=launch")
        XCTAssertNil(session.beginLaunch())
        XCTAssertEqual(session.mode, .ignore)
        for _ in 1..<16 { XCTAssertNil(session.noteDrop(src: 11)) }
        XCTAssertEqual(session.noteDrop(src: 11), "BBUI listen drop src=11 n=16")
        XCTAssertNil(session.noteDrop(src: 22))
        XCTAssertEqual(session.droppedSources, 2)
        XCTAssertEqual(BtrxRc35.listenChip(mode: .ignore, droppedSources: 2, focused: false, queued: 0), "IGNORE · 2")
        XCTAssertEqual(BtrxRc35.listenChip(mode: .ignore, droppedSources: 0, focused: false, queued: 0), "IGNORE")
        session.setUserMode(.scan)
        XCTAssertTrue(session.takeScanReset())
        XCTAssertFalse(session.takeScanReset())
        var panel = BtrxNewSignalPanel.clearForScan(BtrxNewSignalPanel.State())
        XCTAssertEqual(panel.items.count, 0)
        for i in 1...3 {
            let step = BtrxNewSignalPanel.step(state: panel, nowMs: Int64(i) * 10_000, mode: .scan,
                                              sightings: (1...i).map { sight(UInt64($0), tUs: Int64($0)) })
            panel = step.state
            XCTAssertEqual(step.count, i)
        }
        XCTAssertEqual(BtrxRc35.listenChip(mode: .scan, droppedSources: 0, focused: true, queued: 3), "SCAN · +3 new")
        XCTAssertEqual(BtrxRc35.listenChip(mode: .scan, droppedSources: 0, focused: false, queued: 3), "SCAN")
    }

    func testRc36NoPanelWhileFocusedThenShowsTheQueue() {
        let first = BtrxNewSignalPanel.step(state: BtrxNewSignalPanel.State(), nowMs: 0, mode: .scan, sightings: [sight(1, tUs: 1)])
        let held = BtrxNewSignalPanel.step(state: first.state, nowMs: 1_000, mode: .scan, sightings: [sight(1, tUs: 1), sight(2, tUs: 2)], focused: true)
        XCTAssertNil(held.visible)
        XCTAssertEqual(held.count, 2)
        XCTAssertTrue(held.logs.isEmpty)
        let shown = BtrxNewSignalPanel.step(state: held.state, nowMs: 1_100, mode: .scan, sightings: [sight(1, tUs: 1), sight(2, tUs: 2)], focused: false)
        XCTAssertEqual(shown.visible?.key, 2)
        XCTAssertEqual(shown.count, 2)
        XCTAssertEqual(BtrxRc35.panelPosition(shown.index, shown.count), "1 of 2")
    }

    func testRc36UnfocusedEllipseShrinksAndStaysPastEightSeconds() {
        func at(_ east: Double, _ north: Double, _ bearing: Double) -> BtrxRayFit.Obs {
            let lat0 = 37.0
            let lon0 = -122.0
            return BtrxRayFit.Obs(lat: lat0 + north / 111_320,
                                 lon: lon0 + east / (111_320 * cos(lat0 * .pi / 180)),
                                 bearingDeg: bearing)
        }
        func arc(_ count: Int, radius: Double, stepDeg: Double) -> [BtrxRayFit.Obs] {
            (0..<count).map { i in
                let phi = Double(i) * stepDeg * .pi / 180
                let east = radius * sin(phi)
                let north = radius * cos(phi)
                return at(east, north, Double(i) * stepDeg + 180)
            }
        }
        XCTAssertNil(BtrxRayFit.fit(Array(arc(3, radius: 200, stepDeg: 15).prefix(2))))
        XCTAssertNil(BtrxRayFit.fit(arc(3, radius: 10, stepDeg: 40)))
        XCTAssertNil(BtrxRayFit.fit(arc(3, radius: 200, stepDeg: 5)))
        let wide = BtrxRayFit.fit(arc(3, radius: 200, stepDeg: 15))
        let tight = BtrxRayFit.fit(arc(8, radius: 120, stepDeg: 45))
        XCTAssertNotNil(wide)
        XCTAssertNotNil(tight)
        XCTAssertGreaterThan(wide?.majorM ?? 0, tight?.majorM ?? 0)
        if let wide {
            let drawn = BtrxRayFit.provisionalEllipse(wide, apexLat: nil, apexLon: nil)
            if wide.majorM > BtrxRc35.ellipseMaxProvisionalMajorM {
                XCTAssertNil(drawn)
            } else {
                XCTAssertNotNil(drawn)
            }
        }
        if let tight {
            XCTAssertLessThanOrEqual(tight.majorM, BtrxRc35.ellipseMaxProvisionalMajorM)
            XCTAssertNotNil(BtrxRayFit.provisionalEllipse(tight, apexLat: nil, apexLon: nil))
        }
        var aged = BtrxRc35.EllipseRequest(show: true, ageUs: 9_000_000, reports: 4, rayLat: 37, rayLon: -122,
                                           rayBearingDeg: 10, rayLengthM: 400, rayHalfWidthDeg: 20)
        XCTAssertNil(BtrxRc35.searchEllipse(aged))
        aged.estimateLat = 37
        aged.estimateLon = -122
        aged.estimateMajorM = 10
        aged.estimateMinorM = 6
        XCTAssertNotNil(BtrxRc35.searchEllipse(aged))
        aged.ageUs = 61_000_000
        XCTAssertEqual(BtrxRc35.searchEllipse(aged)?.faint, true)
        aged.ageUs = 601_000_000
        XCTAssertNil(BtrxRc35.searchEllipse(aged))
    }

    func testProvisionalEllipseParityGatesAndMajorCap() {
        func at(_ east: Double, _ north: Double, _ bearing: Double) -> BtrxRayFit.Obs {
            BtrxRayFit.Obs(lat: 37.0 + north / 111_320,
                           lon: -122.0 + east / (111_320 * cos(37.0 * .pi / 180)),
                           bearingDeg: bearing)
        }
        func arc(_ count: Int, radius: Double, stepDeg: Double) -> [BtrxRayFit.Obs] {
            (0..<count).map { i in
                let phi = Double(i) * stepDeg * .pi / 180
                return at(radius * sin(phi), radius * cos(phi), Double(i) * stepDeg + 180)
            }
        }
        XCTAssertNil(BtrxRayFit.fit([at(0, 80, 180)]))
        XCTAssertNil(BtrxRayFit.fit(arc(3, radius: 200, stepDeg: 5)))
        let loose = BtrxRayFit.fit(arc(3, radius: 400, stepDeg: 12))
        if let loose, loose.majorM > BtrxRc35.ellipseMaxProvisionalMajorM {
            XCTAssertNil(BtrxRayFit.provisionalEllipse(loose, apexLat: nil, apexLon: nil))
        }
        let tight = try! XCTUnwrap(BtrxRayFit.fit(arc(8, radius: 80, stepDeg: 45)))
        XCTAssertLessThanOrEqual(tight.majorM, BtrxRc35.ellipseMaxProvisionalMajorM)
        XCTAssertNotNil(BtrxRayFit.provisionalEllipse(tight, apexLat: nil, apexLon: nil))
        BtrxEllipseCache.shared.clear()
        BtrxEllipseCache.shared.replace([7: .init(lat: tight.lat, lon: tight.lon, majorM: tight.majorM, minorM: tight.minorM, axisDeg: tight.axisDeg)])
        let source = BtrxBearingSource(index: 0, key: 7, shortID: "aa", provisional: false, devClass: 0, rgb: 1, flags: 0,
                                       firstHeardUs: 0, lastHeardUs: 0, reportsIn: 8, reportsUsed: 8, reportsInWindow: 8,
                                       peakAlpha: 1, estimate: nil, latestRay: nil)
        let drawn = BtrxRc35.searchEllipse(source, nowUs: 0, trend: .unknown, focused: false, show: true)
        XCTAssertEqual(drawn?.provisional, true)
        XCTAssertEqual(drawn?.majorM ?? 0, tight.majorM, accuracy: 0.01)
        BtrxEllipseCache.shared.replace([7: .init(lat: tight.lat, lon: tight.lon, majorM: 101, minorM: 40, axisDeg: 0)])
        XCTAssertNil(BtrxRc35.searchEllipse(source, nowUs: 0, trend: .unknown, focused: false, show: true))
        BtrxEllipseCache.shared.replace([7: .init(lat: tight.lat, lon: tight.lon, majorM: 100, minorM: 40, axisDeg: 0)])
        XCTAssertEqual(BtrxRc35.searchEllipse(source, nowUs: 0, trend: .unknown, focused: true, show: true)?.majorM ?? 0, 100, accuracy: 0.01)
        BtrxEllipseCache.shared.clear()
    }

    /// 09:34 burst, Scan on, roll distrusted, bit 5 set, mute table full, app did not ask. Ray 168.5° is a bad direction.
    private func burst(_ tMs: Int64, rssi: Int, reports: Int, distance: Double?) -> BtrxRc35Replay.Row {
        var row = BtrxRc35Replay.Row(tMs: tMs, mode: .scan, key: samsung, srcId: 60811, label: "Samsung/0x42-4", rssi: rssi)
        row.steerBit5 = true
        row.muteTableFull = true
        row.rollDistrusted = true
        row.headingDeg = 263.8
        row.rayDeg = 168.5
        row.rayLengthM = 400
        row.rayHalfWidthDeg = 3
        row.reports = reports
        row.effectiveReports = 0.8
        row.distanceM = distance
        return row
    }

    /// 15:45:33 PT Dec 5. Peak −77, bit 5, mute table full, appAsked false.
    private func rc34(mode: BtrxListenMode) -> BtrxRc35Replay.Row {
        var row = BtrxRc35Replay.Row(tMs: 0, mode: mode, key: samsung, srcId: 60811, label: "Samsung/0x42-4", rssi: -77)
        row.steerBit5 = true
        row.muteTableFull = true
        row.rayDeg = 10
        row.reports = 1
        return row
    }
}
