import XCTest
@testable import R2CCore

/// RC-31 pre-flight readiness. Same cases as Android's BtrxRc31Test.
final class BtrxRc31Tests: XCTestCase {
    private func readyInput() -> BtrxReadiness.Input {
        var i = BtrxReadiness.Input()
        i.deskReady = true
        i.paired = true
        i.pairedAgeMs = 30_000
        i.droneBuild = 0x0111
        i.deskBuild = 0x010F
        i.steerAgeS = 1
        i.steerImuOk = true
        i.steerImuCal = true
        i.rollDistrusted = false
        i.mountCalibrated = true
        i.compassSaved = true
        i.compassTrusted = true
        i.repeatPartA = false
        i.hasBno055 = true
        i.yawAgeS = 1
        i.hasDesignator = true
        i.liveStreams = 1
        i.activeScanRequested = true
        i.healthScanMode = .ACTIVE
        i.scanAckedActive = true
        i.deskLoraRssi = -80
        i.deskLoraSnr = 5
        i.podBMissing = false
        i.bLinkAgeS = 1
        i.clockUnsynced = false
        i.droneHealthAgeS = 1
        i.healthImuOk = true
        return i
    }

    private func item(_ report: BtrxReadiness.Report, _ id: String) -> BtrxReadiness.Item? {
        (report.fails + report.advisories).first { $0.id == id }
    }

    func testReady() {
        let report = BtrxReadiness.evaluate(readyInput())
        XCTAssertTrue(report.ready)
        XCTAssertEqual(report.badge, "BTRX ready")
        XCTAssertTrue(report.fails.isEmpty)
        XCTAssertTrue(report.advisories.isEmpty)
        XCTAssertNil(report.bannerTitle)
        XCTAssertNil(report.bannerBody)
        XCTAssertTrue(report.logTransitions.contains("BBREADY check=desk_link result=pass text=-"))
        XCTAssertTrue(report.logTransitions.contains("BBREADY ready=1 fails=-"))
        XCTAssertTrue(BtrxReadiness.evaluate(readyInput(), previous: report).logTransitions.isEmpty)
    }

    func testFailsInIsolation() {
        func only(_ mutate: (inout BtrxReadiness.Input) -> Void, id: String, short: String, text: String) {
            var input = readyInput()
            mutate(&input)
            let report = BtrxReadiness.evaluate(input)
            let hits = report.fails.filter { $0.id == id }
            XCTAssertEqual(hits.count, 1, id)
            XCTAssertEqual(hits[0].short, short, id)
            XCTAssertEqual(hits[0].text, text, id)
            XCTAssertEqual(report.fails.count, 1, "extra fails with \(id): \(report.fails.map(\.id))")
            XCTAssertFalse(report.ready)
            XCTAssertEqual(report.badge, "BTRX: \(short)")
        }

        only({ $0.deskReady = false }, id: "desk_link", short: BtrxReadiness.deskLinkShort, text: BtrxReadiness.deskLinkText)
        only({ $0.paired = false }, id: "pod_pair", short: BtrxReadiness.podPairShort, text: BtrxReadiness.podPairText)
        only({ $0.droneBuild = 0x0101 }, id: "firmware", short: BtrxReadiness.podFirmwareShort,
             text: "Drone Pod firmware too old (build 0x0101). This app needs build 0x0111 or later.")
        only({ $0.deskBuild = 0x00FF }, id: "desk_firmware", short: BtrxReadiness.deskFirmwareShort,
             text: "Desk Pod firmware 0x00ff is older than this app supports. Update the Desk Pod to 0x0100 or later.")
        only({ $0.healthImuOk = false }, id: "imu_ok", short: BtrxReadiness.imuOkShort, text: BtrxReadiness.imuOkText)
        only({ $0.mountCalibrated = false }, id: "imu_mount", short: BtrxReadiness.imuMountShort, text: BtrxReadiness.imuMountText)
        only({ $0.rollDistrusted = true }, id: "imu_roll", short: BtrxReadiness.imuRollShort, text: BtrxReadiness.rollGroundText)
        only({ $0.liveStreams = 0; $0.yawAgeS = nil }, id: "heading", short: BtrxReadiness.headingShort, text: BtrxReadiness.headingNoVideo)
        only({ $0.hasDesignator = false; $0.yawAgeS = nil }, id: "heading", short: BtrxReadiness.headingShort, text: BtrxReadiness.headingNoDesignator)
        only({ $0.yawAgeS = 4 }, id: "heading", short: BtrxReadiness.headingShort, text: BtrxReadiness.headingNoYaw)
        only({ $0.scanWarning = BtrxScan.warnNoAck }, id: "scan", short: BtrxReadiness.scanNoAckShort, text: BtrxReadiness.scanNoAckText)
        only({ $0.scanWarning = BtrxScan.warnRefused }, id: "scan", short: BtrxReadiness.scanRefusedShort, text: BtrxReadiness.scanRefusedText)
        only({ $0.scanWarning = BtrxScan.warnMismatchPassive }, id: "scan", short: BtrxReadiness.scanOffShort, text: BtrxReadiness.scanOffText)
        only({ $0.activeScanRequested = false; $0.scanWarning = BtrxScan.warnMismatchActive }, id: "scan",
             short: BtrxReadiness.scanMismatchShort, text: BtrxReadiness.scanMismatchText)
        var muteInput = readyInput()
        muteInput.muteWarnings = [BtrxPodMuteSync.notTaken("Phone")]
        let muteReport = BtrxReadiness.evaluate(muteInput)
        XCTAssertEqual(muteReport.checks.first { $0.id == "mutes" }?.result, "pass")
        XCTAssertTrue(muteReport.ready)
        only({ $0.steerAgeS = 12 }, id: "link", short: BtrxReadiness.linkShort,
             text: "No reports from the Drone Pod for 12 s. Check that the Drone Pod is on, in range of the Desk Pod, and paired.")
        only({ $0.deskLoraRssi = -110 }, id: "link_weak", short: BtrxReadiness.linkWeakShort,
             text: "The radio link to the Drone Pod is weak (RSSI -110 dBm). Stay closer, or check the antennas, before relying on detections.")
        only({ $0.podBMissing = true }, id: "cable", short: BtrxReadiness.cableShort, text: BtrxReadiness.cableText)
        only({ $0.bLinkAgeS = 11 }, id: "cable", short: BtrxReadiness.cableShort, text: BtrxReadiness.cableText)
        only({ $0.clockUnsynced = true }, id: "clock", short: BtrxReadiness.clockShort, text: BtrxReadiness.clockText)
        only({ $0.compassSaved = false }, id: "imu_compass", short: BtrxReadiness.compassShort, text: BtrxReadiness.compassText)
    }

    func testCompassOnlyWhenBno055() {
        var lsm = readyInput()
        lsm.hasBno055 = false
        lsm.compassSaved = false
        lsm.compassTrusted = false
        let report = BtrxReadiness.evaluate(lsm)
        XCTAssertNil(item(report, "imu_compass"))
        XCTAssertTrue(report.ready)
        XCTAssertEqual(report.checks.first { $0.id == "imu_compass" }?.result, "unknown")
    }

    func testFirmwareRanges() {
        var old = readyInput()
        old.droneBuild = 0x0101
        old.steerImuCal = false
        old.mountCalibrated = nil
        let tooOld = BtrxReadiness.evaluate(old)
        XCTAssertEqual(item(tooOld, "firmware")?.short, BtrxReadiness.podFirmwareShort)
        XCTAssertEqual(item(tooOld, "firmware")?.text, "Drone Pod firmware too old (build 0x0101). This app needs build 0x0111 or later.")
        XCTAssertNil(item(tooOld, "imu_mount"))
        XCTAssertNil(item(tooOld, "firmware_old"))

        for build in [0x0102, 0x010E] {
            var mid = readyInput()
            mid.droneBuild = build
            let report = BtrxReadiness.evaluate(mid)
            XCTAssertFalse(report.ready, String(format: "0x%04x", build))
            XCTAssertEqual(item(report, "firmware")?.short, BtrxReadiness.podFirmwareShort)
            XCTAssertEqual(item(report, "firmware")?.text,
                           String(format: "Drone Pod firmware too old (build 0x%04X). This app needs build 0x0111 or later.", build))
            XCTAssertNil(item(report, "firmware_old"))
        }

        let current = BtrxReadiness.evaluate(readyInput())
        XCTAssertNil(item(current, "firmware"))
        XCTAssertNil(item(current, "firmware_old"))
    }

    func testGraceAndMissingHealth() {
        var grace = readyInput()
        grace.pairedAgeMs = 2_000
        grace.steerAgeS = nil
        grace.steerImuOk = nil
        grace.steerImuCal = nil
        let early = BtrxReadiness.evaluate(grace)
        XCTAssertNil(item(early, "imu_ok"))
        XCTAssertNil(item(early, "imu_mount"))
        XCTAssertNil(item(early, "link"))

        grace.pairedAgeMs = 4_000
        let late = BtrxReadiness.evaluate(grace)
        XCTAssertEqual(item(late, "link")?.text, BtrxReadiness.linkYetText)
        XCTAssertNil(item(late, "imu_ok"))
        XCTAssertNil(item(late, "imu_mount"))

        var dec5 = readyInput()
        dec5.droneBuild = nil
        dec5.droneHealthAgeS = nil
        dec5.healthImuOk = nil
        dec5.mountCalibrated = nil
        dec5.compassSaved = nil
        dec5.compassTrusted = nil
        dec5.hasBno055 = false
        dec5.steerImuOk = true
        dec5.steerImuCal = false
        dec5.steerAgeS = 1
        dec5.healthScanMode = .UNKNOWN
        dec5.scanAckedActive = nil
        dec5.bLinkAgeS = nil
        let report = BtrxReadiness.evaluate(dec5)
        XCTAssertEqual(report.fails.map(\.id), ["imu_mount"])
        XCTAssertEqual(item(report, "imu_mount")?.text, BtrxReadiness.imuMountText)
    }

    func testDismiss() {
        var banner = BtrxReadiness.BannerDismiss()
        let mount: Set<String> = ["imu_mount"]
        XCTAssertFalse(banner.hidden(mount))
        banner.dismiss(mount)
        XCTAssertTrue(banner.hidden(mount))
        XCTAssertTrue(banner.hidden(["imu_mount"]))
        let both: Set<String> = ["imu_mount", "link"]
        XCTAssertFalse(banner.hidden(both), "a new id shows the banner")
        banner.dismiss(both)
        XCTAssertTrue(banner.hidden(["link"]))
        banner.observe(failIds: [])
        XCTAssertTrue(banner.ids.isEmpty, "ready clears dismiss")
        XCTAssertFalse(banner.hidden(mount))
        banner.dismiss(mount)
        banner.observe(failIds: ["link"])
        XCTAssertFalse(banner.ids.contains("imu_mount"))
        XCTAssertFalse(banner.hidden(mount), "the same id leaving and returning shows again")
    }

    func testChip() {
        let ready = BtrxReadiness.evaluate(readyInput())
        XCTAssertNil(BtrxReadiness.chip(existing: nil, report: ready))
        let connecting = BtrxMapStatus.Status(text: BtrxMapStatus.inactivePrefix + BtrxMapStatus.connecting, active: false)
        var down = readyInput()
        down.deskReady = false
        let notReady = BtrxReadiness.evaluate(down)
        XCTAssertEqual(BtrxReadiness.chip(existing: connecting, report: notReady), connecting)
        let active = BtrxMapStatus.Status(text: BtrxMapStatus.active, active: true)
        let readyChip = BtrxReadiness.chip(existing: active, report: ready)
        XCTAssertEqual(readyChip?.text, "BTRX ready")
        XCTAssertEqual(readyChip?.active, true)
        XCTAssertEqual(readyChip?.warning, false)
        var uncal = readyInput()
        uncal.mountCalibrated = false
        let mount = BtrxReadiness.evaluate(uncal)
        let mountChip = BtrxReadiness.chip(existing: active, report: mount)
        XCTAssertEqual(mountChip?.text, "BTRX: IMU not calibrated")
        XCTAssertEqual(mountChip?.active, true)
        XCTAssertEqual(mountChip?.warning, true)
        let notice = BtrxMapStatus.Status(text: BtrxMapStatus.activePrefix + "Desk Pod restarted (power-on)", active: true, warning: true)
        XCTAssertEqual(BtrxReadiness.chip(existing: notice, report: ready), notice)
        XCTAssertEqual(BtrxReadiness.chip(existing: notice, report: mount)?.text, "BTRX: IMU not calibrated")
    }

    func testRollWarningMatchesImuRoll() {
        XCTAssertEqual(BtrxDirectionCue.rollWarning(mountCalibrated: nil, airborne: false), "Drone Pod roll looks wrong (IMU not calibrated?). Roll is ignored for bearings. Calibrate the IMU on the Desk Pod screen: pod level and still, tap Calibrate, then tip the starboard side down 15–30° when asked.")
        XCTAssertEqual(BtrxDirectionCue.rollWarning(mountCalibrated: nil, airborne: false), BtrxReadiness.imuRollText)
        var input = readyInput()
        input.mountCalibrated = nil
        input.rollDistrusted = true
        XCTAssertEqual(item(BtrxReadiness.evaluate(input), "imu_roll")?.text, BtrxDirectionCue.rollWarning(mountCalibrated: nil, airborne: false))
    }

    func testReadyFlipsLog() {
        let ready = BtrxReadiness.evaluate(readyInput())
        var input = readyInput()
        input.rollDistrusted = true
        let failed = BtrxReadiness.evaluate(input, previous: ready)
        XCTAssertTrue(failed.logTransitions.contains("BBREADY check=imu_roll result=fail text=\(BtrxReadiness.rollGroundText)"))
        XCTAssertTrue(failed.logTransitions.contains("BBREADY ready=0 fails=imu_roll"))
    }

    func testStoppedPodWithNoReportsLeadsWithLinkNotActiveScanOff() {
        var input = readyInput()
        input.steerAgeS = 500
        input.healthScanMode = .NOT_SCANNING
        input.activeScanRequested = true
        input.scanAckedActive = true
        input.droneHealthAgeS = 5
        let report = BtrxReadiness.evaluate(input)
        XCTAssertFalse(report.fails.contains { $0.id == "scan" })
        XCTAssertEqual(report.badge, "BTRX: \(BtrxReadiness.linkShort)")
    }

    func testStaleHealthDoesNotEmitActiveScanOff() {
        var input = readyInput()
        input.healthScanMode = .PASSIVE
        input.activeScanRequested = true
        input.scanAckedActive = true
        input.droneHealthAgeS = BtrxReadiness.healthStaleS + 10
        let report = BtrxReadiness.evaluate(input)
        XCTAssertFalse(report.fails.contains { $0.id == "scan" })
    }
}
