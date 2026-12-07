import XCTest
@testable import R2CCore

/// RC-32 roll advisory, attitude log, compass trust, calibration card, and logging.
final class BtrxRc32Tests: XCTestCase {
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
        i.mountCalibrated = true
        i.compassSaved = true
        i.compassTrusted = true
        i.compassLive = .good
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

    private func item(_ report: BtrxReadiness.Report, _ id: String) -> BtrxReadiness.Item? {
        (report.fails + report.advisories).first { $0.id == id }
    }

    func testRollOutcomes() {
        var pass = readyInput()
        pass.rollDistrusted = false
        let ok = BtrxReadiness.evaluate(pass)
        XCTAssertEqual(ok.checks.first { $0.id == "imu_roll" }?.result, "pass")
        XCTAssertTrue(ok.ready)
        XCTAssertNil(item(ok, "imu_roll"))

        var flight = readyInput()
        flight.rollDistrusted = true
        flight.mountCalibrated = true
        flight.airborne = true
        let advisory = BtrxReadiness.evaluate(flight)
        XCTAssertEqual(item(advisory, "imu_roll")?.severity, .advisory)
        XCTAssertEqual(item(advisory, "imu_roll")?.short, "pod roll ignored")
        XCTAssertEqual(item(advisory, "imu_roll")?.text, BtrxReadiness.rollFlightText)
        XCTAssertTrue(advisory.ready, "an in-flight roll advisory does not block ready")
        XCTAssertEqual(advisory.badge, "BTRX: pod roll ignored")
        XCTAssertEqual(advisory.bannerTitle, BtrxReadiness.advisoryTitle)
        XCTAssertEqual(advisory.cardButton, .none)
        XCTAssertFalse(advisory.needsCalibrate)

        var ground = readyInput()
        ground.rollDistrusted = true
        ground.mountCalibrated = true
        ground.airborne = false
        let grounded = BtrxReadiness.evaluate(ground)
        XCTAssertEqual(item(grounded, "imu_roll")?.severity, .fail)
        XCTAssertEqual(item(grounded, "imu_roll")?.short, BtrxReadiness.imuRollShort)
        XCTAssertEqual(item(grounded, "imu_roll")?.text, BtrxReadiness.rollGroundText)
        XCTAssertFalse(grounded.ready)
        XCTAssertEqual(grounded.badge, "BTRX: pod roll looks wrong")
        XCTAssertEqual(grounded.cardButton, .none)

        var unknown = readyInput()
        unknown.rollDistrusted = true
        unknown.mountCalibrated = nil
        let uncal = BtrxReadiness.evaluate(unknown)
        XCTAssertEqual(item(uncal, "imu_roll")?.text, BtrxReadiness.imuRollText)
        XCTAssertEqual(uncal.cardButton, .calibrate)
        XCTAssertFalse(uncal.ready)

        var notSaved = readyInput()
        notSaved.rollDistrusted = true
        notSaved.mountCalibrated = false
        let missing = BtrxReadiness.evaluate(notSaved)
        XCTAssertEqual(item(missing, "imu_roll")?.text, BtrxReadiness.imuRollText)
        XCTAssertEqual(missing.cardButton, .calibrate)
    }

    func testChipAndBannerAdvisory() {
        let active = BtrxMapStatus.Status(text: BtrxMapStatus.active, active: true)
        var flight = readyInput()
        flight.rollDistrusted = true
        flight.airborne = true
        flight.compassLive = .disturbed
        let both = BtrxReadiness.evaluate(flight)
        XCTAssertEqual(BtrxReadiness.chip(existing: active, report: both)?.text, "BTRX: pod roll ignored")
        XCTAssertEqual(both.bannerTitle, "BTRX advisory")
        XCTAssertTrue(both.bannerBody?.contains(BtrxReadiness.rollFlightText) == true)

        var compass = readyInput()
        compass.airborne = true
        compass.compassLive = .disturbed
        let air = BtrxReadiness.evaluate(compass)
        XCTAssertTrue(air.ready)
        XCTAssertEqual(air.badge, "BTRX: compass disturbed")
        XCTAssertEqual(item(air, "imu_compass_live")?.text, BtrxReadiness.compassAirText)
        XCTAssertEqual(BtrxReadiness.chip(existing: active, report: air)?.text, "BTRX: compass disturbed")

        compass.airborne = false
        let dirt = BtrxReadiness.evaluate(compass)
        XCTAssertTrue(dirt.ready)
        XCTAssertEqual(dirt.badge, "BTRX ready")
        XCTAssertEqual(item(dirt, "imu_compass_live")?.text, BtrxReadiness.compassGroundText)
        XCTAssertEqual(BtrxReadiness.chip(existing: active, report: dirt)?.text, "BTRX ready")
        XCTAssertEqual(dirt.bannerTitle, "BTRX advisory")

        var banner = BtrxReadiness.BannerDismiss()
        banner.dismiss(Set(dirt.bannerIds))
        XCTAssertTrue(banner.hidden(Set(dirt.bannerIds)))
        XCTAssertFalse(banner.hidden(Set(air.bannerIds + ["imu_roll"])))
    }

    func testAirborneTracker() {
        var t = BtrxAirborne()
        t.update(aglM: 2.9, positionAtMs: 0, nowMs: 0)
        XCTAssertFalse(t.airborne)
        t.update(aglM: 3.0, positionAtMs: 1_000, nowMs: 1_000)
        XCTAssertTrue(t.airborne)
        t.update(aglM: 10, positionAtMs: 0, nowMs: 5_000)
        XCTAssertTrue(t.airborne, "a sample 5 s old still counts")
        var late = BtrxAirborne()
        late.update(aglM: 10, positionAtMs: 0, nowMs: 5_001)
        XCTAssertFalse(late.airborne)

        t.update(aglM: 0.5, positionAtMs: 2_000, nowMs: 2_000)
        XCTAssertTrue(t.airborne)
        t.update(aglM: 0.5, positionAtMs: 11_999, nowMs: 11_999)
        XCTAssertTrue(t.airborne, "low AGL has to hold 10 s")
        t.update(aglM: 0.5, positionAtMs: 12_000, nowMs: 12_000)
        XCTAssertFalse(t.airborne)

        var hold = BtrxAirborne()
        hold.update(aglM: 4, positionAtMs: 0, nowMs: 0)
        hold.update(aglM: 0.2, positionAtMs: 1_000, nowMs: 1_000)
        hold.update(aglM: 1.0, positionAtMs: 2_000, nowMs: 2_000)
        XCTAssertTrue(hold.airborne, "1.0 m is not below the landing threshold")
        hold.update(aglM: 0.2, positionAtMs: 3_000, nowMs: 3_000)
        hold.update(aglM: nil, positionAtMs: 3_000, nowMs: 13_000)
        XCTAssertFalse(hold.airborne)

        var stale = BtrxAirborne()
        stale.update(aglM: 8, positionAtMs: 0, nowMs: 0)
        stale.update(aglM: 8, positionAtMs: 0, nowMs: 59_999)
        XCTAssertTrue(stale.airborne)
        stale.update(aglM: 8, positionAtMs: 0, nowMs: 60_000)
        XCTAssertFalse(stale.airborne)

        var huge = BtrxAirborne()
        huge.update(aglM: 5, positionAtMs: 1_800_000_000_000, nowMs: 1_800_000_000_000)
        XCTAssertTrue(huge.airborne)
    }

    func testAttitudeLog() {
        let full = BtrxAttLog.line(tMs: 1_800_000_000_000, podRollDeg: 1.5, podPitchDeg: -2, podAgeMs: 400,
                                   podSat: false, podGated: true, rollDistrusted: true,
                                   gimbalPitchDeg: -12.5, gimbalRollDeg: -0.003, aglM: 40, stream: "R2C-1")
        XCTAssertEqual(full, "BBATT t_ms=1800000000000 pod_roll=1.5 pod_pitch=-2.0 pod_age_ms=400 pod_sat=0 pod_gated=1 roll_trust=distrusted air_att=none gimbal_pitch=-12.5 gimbal_roll=-0.003 agl=40.0 stream=R2C-1")
        let empty = BtrxAttLog.line(tMs: 1_800_000_000_000, podRollDeg: nil, podPitchDeg: nil, podAgeMs: nil,
                                    podSat: false, podGated: false, rollDistrusted: false,
                                    gimbalPitchDeg: nil, gimbalRollDeg: nil, aglM: nil, stream: "R2C-1")
        XCTAssertEqual(empty, "BBATT t_ms=1800000000000 pod_roll=- pod_pitch=- pod_age_ms=- pod_sat=0 pod_gated=0 roll_trust=trusted air_att=none gimbal_pitch=- gimbal_roll=- agl=- stream=R2C-1")
        XCTAssertEqual(BtrxAttLog.note(stream: "R2C-1"),
                       "BBATT note stream=R2C-1 airframe_roll_pitch=absent source=dji-sei-245 (tag 4: yaw, gimbal pitch, gimbal roll word, position; tags 6/9/10 constant or optics)")
        XCTAssertEqual(BtrxAttLog.signedGimbalRoll(357), -3)
        XCTAssertEqual(BtrxAttLog.signedGimbalRoll(180), 180)
        XCTAssertEqual(BtrxAttLog.signedGimbalRoll(-0.003), -0.003)
        XCTAssertNil(BtrxAttLog.signedGimbalRoll(nil))
        XCTAssertEqual(BtrxAttLog.linkHealth(rollDeg: 1.5, pitchDeg: -2, ageS: 3),
                       "Pod attitude: roll 1.5° pitch -2.0° (age 3 s). The DJI stream carries no aircraft roll or pitch to compare.")
        XCTAssertEqual(BtrxAttLog.noReport, BtrxAttLog.linkHealth(rollDeg: nil, pitchDeg: nil, ageS: nil))
        XCTAssertEqual("Pod attitude: no report yet.", BtrxAttLog.noReport)
    }

    func testCompassTrust() {
        let trust = BtrxCompassTrust(clock: { 0 })
        XCTAssertEqual(trust.live, .unknown)
        XCTAssertFalse(BtrxCompassTrust.fieldDisturbed(magUt: 56, refUt: 40, firmwareFieldOff: true))
        XCTAssertTrue(BtrxCompassTrust.fieldDisturbed(magUt: 57, refUt: 40, firmwareFieldOff: false))
        XCTAssertTrue(BtrxCompassTrust.fieldDisturbed(magUt: 23, refUt: 40, firmwareFieldOff: false))
        XCTAssertFalse(BtrxCompassTrust.fieldDisturbed(magUt: 50, refUt: nil, firmwareFieldOff: false))
        XCTAssertTrue(BtrxCompassTrust.fieldDisturbed(magUt: 50, refUt: nil, firmwareFieldOff: true))
        XCTAssertTrue(BtrxCompassTrust.fieldDisturbed(magUt: 50, refUt: 0, firmwareFieldOff: true))
        trust.noteRefUt(0)
        trust.noteOrient(atMs: 0, ok: true, magCal: true, magUt: 40, firmwareFieldOff: false)
        XCTAssertEqual(trust.live, .good, "the first good ORIENT is trusted at once, without the firmware trusted bit")
        trust.noteHealthHdgQ(0)
        XCTAssertEqual(trust.live, .good, "HEALTH hdg_q poor does not change live trust")

        trust.noteRefUt(40)
        trust.noteOrient(atMs: 1_000, ok: true, magCal: true, magUt: 57, firmwareFieldOff: false)
        XCTAssertEqual(trust.live, .good)
        trust.noteOrient(atMs: 10_999, ok: true, magCal: true, magUt: 57, firmwareFieldOff: false)
        XCTAssertEqual(trust.live, .good, "bad samples have to last 10 s")
        trust.noteOrient(atMs: 11_000, ok: true, magCal: true, magUt: 57, firmwareFieldOff: false)
        XCTAssertEqual(trust.live, .disturbed)
        trust.noteOrient(atMs: 12_000, ok: true, magCal: true, magUt: 40, firmwareFieldOff: true)
        XCTAssertEqual(trust.live, .disturbed)
        trust.noteOrient(atMs: 16_999, ok: true, magCal: true, magUt: 40, firmwareFieldOff: false)
        XCTAssertEqual(trust.live, .disturbed)
        trust.noteOrient(atMs: 17_000, ok: true, magCal: true, magUt: 40, firmwareFieldOff: false)
        XCTAssertEqual(trust.live, .good)

        trust.noteOrient(atMs: 20_000, ok: false, magCal: true, magUt: 40, firmwareFieldOff: false)
        trust.tick(nowMs: 49_999)
        XCTAssertEqual(trust.live, .good)
        trust.tick(nowMs: 50_000)
        XCTAssertEqual(trust.live, .unknown)

        let cold = BtrxCompassTrust(clock: { 0 })
        cold.noteOrient(atMs: 0, ok: true, magCal: false, magUt: 40, firmwareFieldOff: false)
        cold.noteOrient(atMs: 9_999, ok: true, magCal: false, magUt: 40, firmwareFieldOff: false)
        XCTAssertEqual(cold.live, .unknown)
        cold.noteOrient(atMs: 10_000, ok: true, magCal: false, magUt: 40, firmwareFieldOff: false)
        XCTAssertEqual(cold.live, .disturbed)
        cold.noteOrient(atMs: 10_000, ok: true, magCal: true, magUt: 40, firmwareFieldOff: false)
        XCTAssertEqual(cold.live, .disturbed, "a good sample does not clear a disturbance until it has held 5 s")
    }

    func testCompassReadiness() {
        var saved = readyInput()
        saved.compassTrusted = false
        saved.compassLive = .unknown
        let pass = BtrxReadiness.evaluate(saved)
        XCTAssertEqual(pass.checks.first { $0.id == "imu_compass" }?.result, "pass")
        XCTAssertTrue(pass.ready)
        XCTAssertFalse(BtrxReadiness.compassText.contains("(or not trusted)"))

        var missing = readyInput()
        missing.compassSaved = false
        let failed = BtrxReadiness.evaluate(missing)
        XCTAssertEqual(item(failed, "imu_compass")?.text, BtrxReadiness.compassText)
        XCTAssertEqual(failed.cardButton, .compass)
        XCTAssertNil(item(failed, "imu_compass_live"))

        var unknown = readyInput()
        unknown.compassSaved = nil
        let waiting = BtrxReadiness.evaluate(unknown)
        XCTAssertEqual(waiting.checks.first { $0.id == "imu_compass" }?.result, "unknown")
        XCTAssertTrue(waiting.ready)

        var lsm = readyInput()
        lsm.hasBno055 = false
        lsm.compassSaved = false
        lsm.compassLive = .disturbed
        let noCompass = BtrxReadiness.evaluate(lsm)
        XCTAssertEqual(noCompass.checks.first { $0.id == "imu_compass" }?.result, "unknown")
        XCTAssertEqual(noCompass.checks.first { $0.id == "imu_compass_live" }?.result, "unknown")
        XCTAssertTrue(noCompass.logTransitions.contains { $0.hasPrefix("BBREADY check=imu_compass_live ") })
    }

    func testMountFreshness() {
        let staleHealth = BtrxTimedFlag(value: false, atMs: 1_000)
        let freshAck = BtrxTimedFlag(value: true, atMs: 30_000)
        XCTAssertEqual(BtrxFlagFreshness.newest([freshAck, staleHealth, nil]), true)
        let clear = BtrxTimedFlag(value: false, atMs: 40_000)
        let healthTrue = BtrxTimedFlag(value: true, atMs: 35_000)
        XCTAssertEqual(BtrxFlagFreshness.newest([clear, healthTrue]), false)
        XCTAssertNil(BtrxFlagFreshness.newest([nil, nil]))
        let oldSteer = BtrxTimedFlag(value: false, atMs: 10)
        XCTAssertEqual(BtrxFlagFreshness.newest([freshAck, oldSteer]), true)
    }

    func testCardButtonAndSteps() {
        var mount = readyInput()
        mount.mountCalibrated = false
        let needsMount = BtrxReadiness.evaluate(mount)
        XCTAssertEqual(needsMount.cardButton, .calibrate)
        XCTAssertEqual(needsMount.cardButton.title, "Calibrate IMU")

        var remount = readyInput()
        remount.repeatPartA = true
        let again = BtrxReadiness.evaluate(remount)
        XCTAssertEqual(again.cardButton, .calibrate)

        var compass = readyInput()
        compass.compassSaved = false
        compass.yawAgeS = 4
        let both = BtrxReadiness.evaluate(compass)
        XCTAssertEqual(both.cardButton, .none, "compass is not the only fail")

        var heading = readyInput()
        heading.liveStreams = 0
        heading.yawAgeS = nil
        let video = BtrxReadiness.evaluate(heading)
        XCTAssertEqual(video.cardButton, .none)

        let done = BtrxReadiness.evaluate(readyInput())
        XCTAssertEqual(done.beforeFlight.map(\.line), [
            "1. Drone Pod IMU mount calibration (Part A): done",
            "2. Compass calibration (Part B): done",
            "3. Live drone video on, and the Drone Pod is on this drone: done",
        ])
        XCTAssertEqual(done.beforeFlight.map(\.ok), [true, true, true])

        var checking = readyInput()
        checking.mountCalibrated = nil
        checking.steerImuCal = nil
        checking.compassSaved = nil
        checking.yawAgeS = nil
        checking.liveStreams = 0
        let unknown = BtrxReadiness.evaluate(checking)
        XCTAssertEqual(unknown.beforeFlight[0].line, "1. Drone Pod IMU mount calibration (Part A): checking")
        XCTAssertNil(unknown.beforeFlight[0].ok)
        XCTAssertEqual(unknown.beforeFlight[1].line, "2. Compass calibration (Part B): checking")
        XCTAssertEqual(unknown.beforeFlight[2].line, "3. Live drone video on, and the Drone Pod is on this drone: needed")
        XCTAssertEqual(unknown.beforeFlight[2].detail, BtrxReadiness.headingNoVideo)

        var lsm = readyInput()
        lsm.hasBno055 = false
        XCTAssertEqual(BtrxReadiness.evaluate(lsm).beforeFlight[1].line,
                       "2. Compass calibration (Part B): not needed (this Drone Pod has no compass)")
        var needed = readyInput()
        needed.mountCalibrated = false
        needed.compassSaved = false
        let bad = BtrxReadiness.evaluate(needed)
        XCTAssertEqual(bad.beforeFlight[0].line, "1. Drone Pod IMU mount calibration (Part A): needed")
        XCTAssertEqual(bad.beforeFlight[1].line, "2. Compass calibration (Part B): checking",
                       "a failed mount check hides the compass result")
    }

    func testCompassGuidanceAndUiLog() {
        XCTAssertEqual(BtrxDeskPodText.imuCompassEnd, "Stop without saving")
        XCTAssertEqual(BtrxDeskPodText.compassStopTitle, "Stop compass session?")
        XCTAssertEqual(BtrxDeskPodText.compassStopBody, "Nothing will be saved. Keep turning the drone until it saves by itself (about 2 minutes).")
        XCTAssertEqual(BtrxDeskPodText.compassKeepTurning, "Keep turning")
        XCTAssertEqual(BtrxDeskPodText.compassStopAnyway, "Stop anyway")
        XCTAssertEqual(BtrxDeskPodText.compassKeepTurningLine(1),
                       "Keep turning: slow figure-eights and quarter turns. Compass calibration 1 of 3. It saves by itself; do not stop yet.")
        XCTAssertEqual(BtrxDeskPodText.compassKeepTurningLine(9),
                       "Keep turning: slow figure-eights and quarter turns. Compass calibration 3 of 3. It saves by itself; do not stop yet.")
        XCTAssertEqual(BtrxDeskPodText.compassAlmostDone, "Almost done: hold still for a few seconds until it says saved.")
        XCTAssertEqual(BtrxUiLog.tap(id: "compass_end", state: "IDLE/OPEN"), "BBUI tap id=compass_end state=IDLE/OPEN")
        XCTAssertEqual(BtrxUiLog.disabled(id: "imu_calibrate", reason: BtrxDeskPodText.uiNoPod),
                       "BBUI disabled id=imu_calibrate reason=\"No Drone Pod is paired.\"")
        XCTAssertEqual(BtrxUiLog.enabled(id: "imu_calibrate"), "BBUI enabled id=imu_calibrate")

        let idle = BtrxImuCal().view(nowMs: 0)
        let blocked = BtrxUiGates.evaluate(paired: false, linkReady: false, droneBuild: 0x0101, view: idle)
        XCTAssertEqual(blocked["imu_calibrate"]?.reason, BtrxDeskPodText.uiNoPod)
        XCTAssertFalse(blocked["compass_start"]?.enabled ?? true)
        let link = BtrxUiGates.evaluate(paired: true, linkReady: false, droneBuild: 0x010F, view: idle)
        XCTAssertEqual(link["imu_check"]?.reason, BtrxDeskPodText.uiLinkNotReady)
        let old = BtrxUiGates.evaluate(paired: true, linkReady: true, droneBuild: 0x0101, view: idle, firmwareTooOld: true)
        XCTAssertEqual(old["compass_end"]?.reason, BtrxDeskPodText.uiFirmwareOld)
        let ready = BtrxUiGates.evaluate(paired: true, linkReady: true, droneBuild: 0x0111, view: idle)
        XCTAssertEqual(ready["imu_calibrate"]?.enabled, true)
        XCTAssertEqual(ready["imu_starboard"]?.reason, BtrxDeskPodText.uiNeedLevel)
        XCTAssertEqual(ready["imu_cancel"]?.reason, BtrxDeskPodText.uiNoCalInProgress)
        XCTAssertEqual(ready["compass_end"]?.reason, BtrxDeskPodText.uiNoCompassOpen)
    }

    func testLogsAtDebugAndDrawThrottle() {
        let log = BtrxTestLogger()
        let model = BtrxDeskPodModel(log: log, clock: { 5_000 })
        _ = model.snapshot()
        XCTAssertTrue(log.debugs.contains { $0.hasPrefix("BBREADY ") })
        XCTAssertFalse(log.infos.contains { $0.hasPrefix("BBREADY ") })
        let src = BtrxPodMuteSync.Source(srcId: 7, logicalId: 7, label: "Phone", ageMs: 0, firstHeardUs: 1, prio: BtrxPodMuteSync.prioUser)
        _ = model.noteBearingMutes([src])
        XCTAssertTrue(log.debugs.contains { $0.hasPrefix("BBMUTE ") })
        XCTAssertFalse(log.infos.contains { $0.hasPrefix("BBMUTE ") })
        let disabled = log.debugs.filter { $0.hasPrefix("BBUI disabled id=imu_calibrate ") }
        XCTAssertEqual(disabled.count, 1, "an identical disabled line is not repeated by a second snapshot")
        _ = model.snapshot()
        XCTAssertEqual(log.debugs.filter { $0.hasPrefix("BBUI disabled id=imu_calibrate ") }.count, 1)

        var throttle = BtrxDrawLogThrottle()
        let now: Int64 = 1_800_000_000_000
        XCTAssertTrue(throttle.allow(source: 4, line: "one", nowMs: now))
        XCTAssertFalse(throttle.allow(source: 4, line: "one", nowMs: now + 5_000))
        XCTAssertFalse(throttle.allow(source: 4, line: "two", nowMs: now + 999))
        XCTAssertTrue(throttle.allow(source: 4, line: "two", nowMs: now + 1_000))
        var fresh = BtrxDrawLogThrottle()
        XCTAssertTrue(fresh.allow(source: 1, line: "first", nowMs: now), "no previous stamp, including Int64.min, still prints")
        XCTAssertNil(BtrxTime.ageMs(now: now, at: Int64.min))
        XCTAssertNil(BtrxTime.ageMs(now: now, at: nil))
        XCTAssertEqual(BtrxTime.ageMs(now: now, at: now - 400), 400)
    }

    func testImuStampsDoNotTrapAtWallTime() {
        let wall: Int64 = 1_800_000_000_000
        let cal = BtrxImuCal()
        let flags = BtrxProtocol.IMUCAL_F_CALIBRATED | BtrxProtocol.IMUCAL_F_COMPASS_SAVED | BtrxProtocol.IMUCAL_F_TRUSTED | BtrxProtocol.IMUCAL_F_REPEAT_PART_A
        cal.onHealth(BtrxProtocol.HealthImuCal(cal: 0xC0, flags: flags, hdgQ: 3), nowMs: wall)
        cal.onHealth(BtrxProtocol.HealthImuCal(cal: 0x40, flags: 0, hdgQ: 1), nowMs: wall - 1)
        let view = cal.view(nowMs: wall)
        XCTAssertEqual(view.compass.calStatus, 0xC0)
        XCTAssertEqual(view.compass.hdgQ, 3)
        XCTAssertEqual(view.compass.trusted, true)
        XCTAssertEqual(view.compass.compassSaved, true)
        XCTAssertEqual(view.compass.repeatPartA, true)
        cal.onOrient(BtrxProtocol.Orient(tMs: 0, flags: BtrxProtocol.ORI_F_TRUSTED, cal: 0xFF, magUt: 40, headingX10: nil, q: []), nowMs: wall - 5)
        XCTAssertEqual(cal.view(nowMs: wall).compass.calStatus, 0xC0, "an older ORIENT does not replace the newer HEALTH")
        let level = cal.start(nowMs: wall + 10)!
        XCTAssertTrue(cal.onAck(BtrxProtocol.ImuCalAck(op: level.op, tag: level.tag, status: BtrxProtocol.IMUCAL_OK, flags: BtrxProtocol.IMUCAL_F_LEVEL_HELD,
                                                       rollX2: 0, pitchX2: 0, tiltX2: 0, face: 0, yPoints: 0, gyroBiasX10: [0, 0, 0],
                                                       cal: 1, hdgQ: 2, refUt: 41), nowMs: wall + 10))
        XCTAssertEqual(cal.view(nowMs: wall + 10).compass.hdgQ, 2)
    }
}
