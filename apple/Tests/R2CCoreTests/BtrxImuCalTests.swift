import XCTest
@testable import R2CCore

/// The IMU calibration flow (design doc section 29.3). Swift copy of Android's BtrxImuCalTest.kt.
final class BtrxImuCalTests: XCTestCase {
    typealias P = BtrxProtocol
    typealias Step = BtrxImuCal.Step

    var now: Int64 = 50_000
    var cal = BtrxImuCal()
    var v: BtrxImuCal.View { cal.view(nowMs: now) }

    override func setUp() { super.setUp(); now = 50_000; cal = BtrxImuCal() }

    func ack(_ r: BtrxImuCal.Request, status: Int = P.IMUCAL_OK, flags: Int = P.IMUCAL_F_IMU_OK, roll: Int = 0, pitch: Int = 0,
             tilt: Int = 6, face: Int = 0, y: Int = 0, tag: Int? = nil, op: Int? = nil) -> P.ImuCalAck {
        P.ImuCalAck(op: op ?? r.op, tag: tag ?? r.tag, status: status, flags: flags, rollX2: roll, pitchX2: pitch, tiltX2: tilt,
                    face: face, yPoints: y, gyroBiasX10: [0, 0, 0])
    }

    /// Level OK, Start starboard step, countdown; returns the starboard request.
    func throughCountdown() -> BtrxImuCal.Request {
        let level = cal.start(nowMs: now)!
        XCTAssertTrue(cal.onAck(ack(level, flags: P.IMUCAL_F_IMU_OK | P.IMUCAL_F_LEVEL_HELD)))
        XCTAssertTrue(cal.startStarboard(nowMs: now))
        now += BtrxImuCal.stbdCountdownMs
        return cal.tick(nowMs: now)!
    }

    func testHappyPathLevelThenStarboardIsCalibrated() {
        XCTAssertTrue(v.canStart); XCTAssertFalse(v.canStartStarboard); XCTAssertTrue(v.canCheckOrClear)
        XCTAssertNil(v.calibrated)
        let level = cal.start(nowMs: now)!
        XCTAssertEqual(P.IMUCAL_OP_LEVEL, level.op)
        XCTAssertEqual(1, level.tag)
        XCTAssertEqual(.LEVEL, v.step)
        XCTAssertTrue(v.message.hasPrefix("Hold the pod level and still"))
        XCTAssertTrue(v.waiting); XCTAssertTrue(v.canCancel); XCTAssertFalse(v.canStart); XCTAssertFalse(v.canCheckOrClear)
        XCTAssertNil(cal.start(nowMs: now)) // one request at a time
        XCTAssertTrue(cal.onAck(ack(level, flags: P.IMUCAL_F_IMU_OK | P.IMUCAL_F_LEVEL_HELD, tilt: 7)))
        XCTAssertEqual(.STBD_READY, v.step)
        XCTAssertTrue(v.message.hasPrefix("Level step done (board 3.5° from flat in the lid)."), v.message)
        XCTAssertTrue(v.canStartStarboard)
        XCTAssertTrue(cal.startStarboard(nowMs: now))
        XCTAssertEqual(.STBD_COUNTDOWN, v.step)
        XCTAssertTrue(v.message.hasPrefix("Tip the starboard side down about 20° and hold"))
        XCTAssertEqual(3, v.countdownS)
        now += 1_000
        XCTAssertNil(cal.tick(nowMs: now))
        XCTAssertEqual(2, v.countdownS)
        now += 2_000
        let stbd = cal.tick(nowMs: now)!
        XCTAssertEqual(P.IMUCAL_OP_STBD, stbd.op)
        XCTAssertEqual(2, stbd.tag)
        XCTAssertEqual(.STBD, v.step)
        XCTAssertTrue(cal.onAck(ack(stbd, flags: P.IMUCAL_F_IMU_OK | P.IMUCAL_F_CALIBRATED, roll: 41, pitch: -1)))
        XCTAssertEqual(.CALIBRATED, v.step)
        XCTAssertEqual("Calibrated. The pod read roll +20.5° for the tip (pitch -0.5°). It is saved on the pod.", v.message)
        XCTAssertEqual(true, v.calibrated)
        XCTAssertFalse(v.calibratedFromSteer)
        XCTAssertTrue(v.canClose); XCTAssertFalse(v.canCancel); XCTAssertFalse(v.canStartStarboard)
        cal.close()
        XCTAssertEqual(.IDLE, v.step)
        XCTAssertEqual("", v.message)
        XCTAssertEqual(true, v.calibrated) // closing keeps what is known
    }

    func testAnswersWithAnotherTagOrOpAreIgnored() {
        let level = cal.start(nowMs: now)!
        XCTAssertFalse(cal.onAck(ack(level, tag: level.tag + 1)))
        XCTAssertFalse(cal.onAck(ack(level, op: P.IMUCAL_OP_QUERY)))
        XCTAssertEqual(.LEVEL, v.step)
        XCTAssertTrue(v.waiting)
        XCTAssertTrue(cal.onAck(ack(level)))
        XCTAssertFalse(cal.onAck(ack(level))) // a repeat after the answer
        XCTAssertEqual(.STBD_READY, v.step)
    }

    func testTagsRunOneTo255AndWrap() {
        var last = 0
        for _ in 0..<256 {
            let r = cal.check(nowMs: now)!
            XCTAssertTrue((1...255).contains(r.tag))
            XCTAssertTrue(cal.onAck(ack(r)))
            last = r.tag
        }
        XCTAssertEqual(1, last) // 255 then 1 (0 is never used)
    }

    func testNoAnswerTimesOutAfterEightSeconds() {
        let level = cal.start(nowMs: now)!
        now += BtrxImuCal.ackTimeoutMs - 1
        _ = cal.tick(nowMs: now)
        XCTAssertEqual(.LEVEL, v.step)
        now += 1
        XCTAssertNil(cal.tick(nowMs: now))
        XCTAssertEqual(.FAILED, v.step)
        XCTAssertEqual(
            "Level step: no response from the Drone Pod within 8 s. Check the link; IMU calibration needs Drone Pod firmware 0x0102 or later.",
            v.message)
        XCTAssertEqual(v.message, cal.takeTimeoutNotice())
        XCTAssertNil(cal.takeTimeoutNotice())
        XCTAssertTrue(v.message.contains("0x0102"))
        XCTAssertFalse(v.canStartStarboard) // no level held
        XCTAssertTrue(v.canStart); XCTAssertTrue(v.canClose)
        XCTAssertFalse(cal.onAck(ack(level))) // a late answer is not ours any more
        XCTAssertEqual(.FAILED, v.step)
    }

    func testTimeoutNamesThePodTheRequestWasSentTo() {
        let node: UInt32 = 0x0189_68BE
        let podId: UInt32 = 0x45D3_5AF0
        func named(_ op: String) -> String {
            "\(op): no response from Drone Pod !018968be (pod 45d35af0) within 8 s. Check the link; IMU calibration needs Drone Pod firmware 0x0102 or later."
        }
        let level = cal.start(nowMs: now)!
        cal.rememberTarget(level, node: node, podId: podId)
        now += BtrxImuCal.ackTimeoutMs
        XCTAssertNil(cal.tick(nowMs: now))
        XCTAssertEqual(named("Level step"), v.message)
        XCTAssertEqual(v.message, cal.takeTimeoutNotice())

        let check = cal.check(nowMs: now)!
        cal.rememberTarget(check, node: node, podId: podId)
        now += BtrxImuCal.ackTimeoutMs
        _ = cal.tick(nowMs: now)
        XCTAssertEqual(named("Check"), v.message)

        let session = cal.startCompass(nowMs: now)!
        cal.rememberTarget(session, node: node, podId: podId)
        now += BtrxImuCal.ackTimeoutMs
        _ = cal.tick(nowMs: now)
        XCTAssertEqual(named("Compass session"), v.compass.message)
        XCTAssertEqual(.OVER_UNKNOWN, v.compass.state)

        _ = openSession()
        let end = cal.endCompass(nowMs: now)!
        cal.rememberTarget(end, node: node, podId: podId)
        now += BtrxImuCal.ackTimeoutMs
        _ = cal.tick(nowMs: now)
        XCTAssertEqual(named("End compass session"), v.compass.message)
        XCTAssertEqual(v.compass.message, cal.takeTimeoutNotice())
    }

    func testStarboardTimeoutOffersRetryBecauseTheLevelIsKept() {
        _ = throughCountdown()
        now += BtrxImuCal.ackTimeoutMs
        _ = cal.tick(nowMs: now)
        XCTAssertEqual(.FAILED, v.step)
        XCTAssertTrue(v.message.hasPrefix("Starboard step: no response from the Drone Pod within 8 s."))
        XCTAssertTrue(v.canStartStarboard)
    }

    func testFailedStarboardWithLevelHeldIsRetried() {
        let stbd = throughCountdown()
        XCTAssertTrue(cal.onAck(ack(stbd, status: P.IMUCAL_TILT_SMALL, flags: P.IMUCAL_F_IMU_OK | P.IMUCAL_F_LEVEL_HELD, roll: 9)))
        XCTAssertEqual(.FAILED, v.step)
        XCTAssertEqual(P.IMUCAL_TILT_SMALL, v.failedStatus)
        XCTAssertEqual("Starboard step: " + BtrxImuCal.statusText(P.IMUCAL_TILT_SMALL), v.message)
        XCTAssertTrue(v.canStartStarboard)
        XCTAssertTrue(cal.startStarboard(nowMs: now))
        now += BtrxImuCal.stbdCountdownMs
        let again = cal.tick(nowMs: now)!
        XCTAssertEqual(P.IMUCAL_OP_STBD, again.op)
        XCTAssertTrue(cal.onAck(ack(again, flags: P.IMUCAL_F_IMU_OK | P.IMUCAL_F_CALIBRATED, roll: 40)))
        XCTAssertEqual(.CALIBRATED, v.step)
    }

    func testFailedStarboardWithoutLevelNeedsStartAgain() {
        let stbd = throughCountdown()
        cal.onAck(ack(stbd, status: P.IMUCAL_NEED_LEVEL, flags: P.IMUCAL_F_IMU_OK))
        XCTAssertEqual(.FAILED, v.step)
        XCTAssertFalse(v.canStartStarboard)
        XCTAssertFalse(cal.startStarboard(nowMs: now))
        XCTAssertTrue(v.canStart)
    }

    func testSaveFailIsAFailureWithRetry() {
        let stbd = throughCountdown()
        cal.onAck(ack(stbd, status: P.IMUCAL_SAVE_FAIL, flags: P.IMUCAL_F_IMU_OK | P.IMUCAL_F_LEVEL_HELD))
        XCTAssertEqual(.FAILED, v.step)
        XCTAssertTrue(v.canStartStarboard)
        XCTAssertTrue(v.message.contains("not saved"))
    }

    func testFailedLevelShowsWhy() {
        let level = cal.start(nowMs: now)!
        cal.onAck(ack(level, status: P.IMUCAL_NOT_LEVEL))
        XCTAssertEqual(.FAILED, v.step)
        XCTAssertEqual("Level step: " + BtrxImuCal.statusText(P.IMUCAL_NOT_LEVEL), v.message)
        XCTAssertFalse(v.canStartStarboard)
        let l2 = cal.start(nowMs: now)!
        cal.onAck(ack(l2, status: P.IMUCAL_NO_IMU, flags: 0))
        XCTAssertTrue(v.message.contains("motion sensor"))
    }

    func testCancelEndsTheFlowAndSendsNothing() {
        _ = cal.start(nowMs: now)!
        cal.cancel()
        XCTAssertEqual(.IDLE, v.step)
        XCTAssertEqual(BtrxImuCal.cancelled, v.message)
        XCTAssertFalse(v.waiting)
        XCTAssertTrue(v.canStart); XCTAssertTrue(v.canClose)
        // Cancel during the countdown: the starboard request never goes out.
        let level = cal.start(nowMs: now)!
        cal.onAck(ack(level, flags: P.IMUCAL_F_LEVEL_HELD))
        cal.startStarboard(nowMs: now)
        cal.cancel()
        now += BtrxImuCal.stbdCountdownMs
        XCTAssertNil(cal.tick(nowMs: now))
        XCTAssertEqual(BtrxImuCal.cancelled, v.message)
        // After the starboard step was sent: it may still save on the pod.
        _ = throughCountdown()
        cal.cancel()
        XCTAssertEqual(BtrxImuCal.cancelledAfterStbd, v.message)
        cal.close()
        XCTAssertEqual("", v.message)
        XCTAssertFalse(v.canClose)
    }

    func testCancelOutsideTheFlowDoesNothing() {
        let r = cal.check(nowMs: now)!
        cal.cancel()
        XCTAssertEqual(.CHECKING, v.step)
        XCTAssertTrue(cal.onAck(ack(r, flags: P.IMUCAL_F_IMU_OK | P.IMUCAL_F_CALIBRATED, face: 1, y: 1)))
        XCTAssertEqual(.IDLE, v.step)
    }

    func testCheckDescribesTheSavedCalibration() {
        let r = cal.check(nowMs: now)!
        XCTAssertEqual(P.IMUCAL_OP_QUERY, r.op)
        XCTAssertFalse(v.canCheckOrClear); XCTAssertFalse(v.canStart)
        cal.onAck(ack(r, flags: P.IMUCAL_F_IMU_OK | P.IMUCAL_F_CALIBRATED, roll: 1, pitch: -3, face: 1, y: 1))
        XCTAssertEqual(.IDLE, v.step)
        XCTAssertEqual("A saved calibration is in use. Board component side down, its Y arrow pointing aft. Roll now +0.5°, pitch -1.5°.", v.message)
        XCTAssertEqual(true, v.calibrated)
        XCTAssertTrue(v.canClose)
        let r2 = cal.check(nowMs: now)!
        cal.onAck(ack(r2, flags: P.IMUCAL_F_IMU_OK, face: 255, y: 255))
        XCTAssertTrue(v.message.hasPrefix("No saved calibration: the pod uses the mounting set in its firmware build. Roll now"))
        XCTAssertEqual(false, v.calibrated)
        let r3 = cal.check(nowMs: now)!
        cal.onAck(ack(r3, status: P.IMUCAL_BUSY))
        XCTAssertEqual(.IDLE, v.step) // busy is information, not a failure
        XCTAssertEqual("The pod is still measuring a calibration step.", v.message)
    }

    func testClearGoesBackToTheBuildSetting() {
        cal.onSteer(imuOk: true, imuCal: true)
        let r = cal.clear(nowMs: now)!
        XCTAssertEqual(P.IMUCAL_OP_CLEAR, r.op)
        XCTAssertEqual(.CLEARING, v.step)
        cal.onAck(ack(r, flags: P.IMUCAL_F_IMU_OK))
        XCTAssertEqual(.IDLE, v.step)
        XCTAssertEqual(false, v.calibrated)
        XCTAssertTrue(v.message.hasPrefix("Everything saved on the pod was cleared:"))
        XCTAssertTrue(v.message.contains("compass profile"))
    }

    func testCheckAndClearWaitForTheFlow() {
        _ = cal.start(nowMs: now)
        XCTAssertNil(cal.check(nowMs: now))
        XCTAssertNil(cal.clear(nowMs: now))
    }

    func testSteerBit6CountsOnlyWhileTheImuIsOk() {
        cal.onSteer(imuOk: false, imuCal: false)
        XCTAssertNil(v.calibrated)
        cal.onSteer(imuOk: true, imuCal: true)
        XCTAssertEqual(true, v.calibrated)
        XCTAssertTrue(v.calibratedFromSteer)
        XCTAssertEqual("IMU calibration: a saved calibration is in use (STEER).", BtrxImuCal.calibratedLine(v))
        cal.onSteer(imuOk: false, imuCal: false) // IMU dropped out: keep the last known
        XCTAssertEqual(true, v.calibrated)
        cal.onSteer(imuOk: true, imuCal: false)
        XCTAssertEqual(false, v.calibrated)
        // An ACK (even an unmatched one) is the newest word.
        XCTAssertFalse(cal.onAck(P.ImuCalAck(op: 3, tag: 99, status: 0, flags: P.IMUCAL_F_IMU_OK | P.IMUCAL_F_CALIBRATED, rollX2: 0, pitchX2: 0,
                                            tiltX2: 0, face: 0, yPoints: 0, gyroBiasX10: [0, 0, 0])))
        XCTAssertEqual(true, v.calibrated)
        XCTAssertFalse(v.calibratedFromSteer)
        XCTAssertEqual("IMU calibration: a saved calibration is in use (the pod's answer).", BtrxImuCal.calibratedLine(v))
        cal.reset()
        XCTAssertEqual("IMU calibration: not known yet (tap Check).", BtrxImuCal.calibratedLine(v))
    }

    func testLinkLostAndNotSentFailTheStep() {
        _ = cal.start(nowMs: now)
        cal.linkLost(reason: "Bluetooth off")
        XCTAssertEqual(.FAILED, v.step)
        XCTAssertEqual("The link to the Desk Pod was lost (Bluetooth off).", v.message)
        XCTAssertFalse(v.waiting)
        cal.linkLost(reason: "again") // nothing out: no change
        XCTAssertEqual("The link to the Desk Pod was lost (Bluetooth off).", v.message)
        let r = cal.check(nowMs: now)!
        cal.notSent(BtrxImuCal.Request(op: r.op, tag: r.tag + 1), reason: "other") // not the one out
        XCTAssertEqual(.CHECKING, v.step)
        cal.notSent(nil, reason: "busy guard") // a request is out: not touched
        XCTAssertEqual(.CHECKING, v.step)
        cal.notSent(r, reason: "The Desk Pod is not connected.")
        XCTAssertEqual(.FAILED, v.step)
        XCTAssertEqual("The Desk Pod is not connected.", v.message)
        cal.close()
        cal.notSent(nil, reason: "No Drone Pod is paired. Pair it first.")
        XCTAssertEqual(.FAILED, v.step)
    }

    func testStartStarboardOnlyAfterLevel() {
        XCTAssertFalse(cal.startStarboard(nowMs: now))
        XCTAssertEqual(.IDLE, v.step)
    }

    func testEveryStatusHasPlainWords() {
        let texts = (0...9).map { BtrxImuCal.statusText($0) }
        XCTAssertEqual("OK.", texts[0])
        XCTAssertEqual(10, Set(texts).count)
        XCTAssertTrue(texts.dropFirst().allSatisfy { $0.hasSuffix(".") && $0.count > 20 })
        XCTAssertTrue(texts[P.IMUCAL_MOTION].contains("moved too much"))
        XCTAssertTrue(texts[P.IMUCAL_TILT_SMALL].contains("too small"))
        XCTAssertTrue(texts[P.IMUCAL_NOT_ROLL].contains("not a roll"))
        XCTAssertEqual("Unknown answer from the pod (status 42).", BtrxImuCal.statusText(42))
        XCTAssertEqual("Level step", BtrxImuCal.opLabel(P.IMUCAL_OP_LEVEL))
        XCTAssertEqual("Starboard step", BtrxImuCal.opLabel(P.IMUCAL_OP_STBD))
        XCTAssertFalse(BtrxImuCal.faceWords(0).isEmpty)
        XCTAssertEqual("to starboard", BtrxImuCal.yWords(3))
        XCTAssertTrue(BtrxImuCal.statusText(P.IMUCAL_NO_COMPASS).contains("LSM6DSOX"))
        XCTAssertTrue(BtrxImuCal.statusText(P.IMUCAL_FIELD_DISTURBED).contains("Nothing was saved"))
        XCTAssertTrue(BtrxImuCal.statusText(P.IMUCAL_SESSION_TIMEOUT).contains("5 minutes"))
        XCTAssertTrue(BtrxImuCal.statusText(P.IMUCAL_NO_SESSION).contains("no session open"))
        XCTAssertEqual("Calibration: system 3, gyro 3, accel 1, mag 2 (3 is full)", BtrxImuCal.calLine(0b11110110))
        XCTAssertEqual("Heading quality: fair", BtrxImuCal.hdgLine(2, false))
        XCTAssertEqual("Heading: trusted", BtrxImuCal.hdgLine(1, true))
        XCTAssertEqual("Magnetic field: 48 µT", BtrxImuCal.fieldLine(48, false))
        XCTAssertEqual("Session open: 1:23 of up to 5:00", BtrxDeskPodText.compassElapsed(83))
    }

    func sessionAck(op: Int, tag: Int, status: Int, flags: Int, cal: Int = 0xF7, hdg: Int = 3, air: Int = 0x1234, ref: Int = 48) -> P.ImuCalAck {
        P.ImuCalAck(op: op, tag: tag, status: status, flags: flags, rollX2: 0, pitchX2: 0, tiltX2: 0, face: 0, yPoints: 0, gyroBiasX10: [0, 0, 0],
                    cal: cal, hdgQ: hdg, airframe: air, refUt: ref)
    }

    func retag(_ a: P.ImuCalAck, tag: Int, op: Int? = nil) -> P.ImuCalAck {
        P.ImuCalAck(op: op ?? a.op, tag: tag, status: a.status, flags: a.flags, rollX2: a.rollX2, pitchX2: a.pitchX2, tiltX2: a.tiltX2,
                    face: a.face, yPoints: a.yPoints, gyroBiasX10: a.gyroBiasX10, cal: a.cal, hdgQ: a.hdgQ, airframe: a.airframe, refUt: a.refUt)
    }

    func openSession() -> BtrxImuCal.Request {
        let r = cal.startCompass(nowMs: now)!
        XCTAssertEqual(P.IMUCAL_OP_SESSION, r.op)
        XCTAssertNil(r.airframe)
        XCTAssertEqual(2, P.imuCalPayload(op: r.op, tag: r.tag, airframe: r.airframe).count)
        XCTAssertEqual(BtrxImuCal.CompassState.STARTING, v.compass.state)
        XCTAssertEqual(BtrxImuCal.askingSession, v.compass.message)
        XCTAssertTrue(cal.onAck(sessionAck(op: r.op, tag: r.tag, status: P.IMUCAL_OK, flags: P.IMUCAL_F_CALIBRATED | P.IMUCAL_F_IMU_OK | P.IMUCAL_F_SESSION, hdg: 1, ref: 0), nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.OPEN, v.compass.state)
        XCTAssertEqual(0x1234, v.compass.airframe)
        XCTAssertFalse(cal.takeSessionResult())
        return r
    }

    func testCompassSessionSavesOnTheMatchingResultAck() throws {
        let r = openSession()
        XCTAssertFalse(v.canStart); XCTAssertFalse(v.canStartStarboard); XCTAssertTrue(v.canCheckOrClear); XCTAssertFalse(v.canClear)
        XCTAssertTrue(v.compass.canEnd); XCTAssertFalse(v.compass.canStart)
        let orient = try P.parseOrient(P.fromHex("40e2010087f730d2040040000000000000"))
        cal.onOrient(orient, nowMs: now)
        XCTAssertEqual(0xF7, v.compass.calStatus)
        XCTAssertEqual(true, v.compass.trusted)
        XCTAssertEqual(3, v.compass.hdgQ)
        XCTAssertEqual(48, v.compass.magUt)
        XCTAssertEqual(123.4, v.compass.headingDeg!, accuracy: 0.001)
        XCTAssertTrue(v.compass.orientFresh)
        XCTAssertEqual(BtrxImuCal.CompassState.OPEN, v.compass.state)
        now += 6_001
        XCTAssertFalse(v.compass.orientFresh)
        let other = sessionAck(op: P.IMUCAL_OP_SESSION, tag: r.tag + 1, status: P.IMUCAL_OK, flags: P.IMUCAL_F_COMPASS_SAVED | P.IMUCAL_F_TRUSTED)
        XCTAssertFalse(cal.onAck(other, nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.OPEN, v.compass.state)
        let saved = retag(try P.parseImuCalAck(P.fromHex("040700350000000000000000000000f703341230")), tag: r.tag)
        XCTAssertTrue(cal.onAck(saved, nowMs: now))
        XCTAssertTrue(cal.takeSessionResult())
        XCTAssertEqual(BtrxImuCal.CompassState.SAVED, v.compass.state)
        XCTAssertEqual("Compass calibration saved on the pod. Heading quality: good. Reference field 48 µT.", v.compass.message)
        XCTAssertEqual(true, v.compass.compassSaved)
        XCTAssertEqual(48, v.compass.refUt)
        XCTAssertTrue(v.compass.canClose); XCTAssertTrue(v.compass.canStart)
        cal.closeCompass()
        XCTAssertEqual(BtrxImuCal.CompassState.NONE, v.compass.state)
        XCTAssertEqual(true, v.compass.compassSaved)
        XCTAssertEqual(48, v.compass.refUt)
    }

    func testCompassSessionFieldDisturbedAndTimeoutAreNotSaved() throws {
        let r = openSession()
        let disturbed = retag(try P.parseImuCalAck(P.fromHex("04070b050000000000000000000000d100341200")), tag: r.tag)
        XCTAssertTrue(cal.onAck(disturbed, nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.NOT_SAVED, v.compass.state)
        XCTAssertTrue(v.compass.message.contains("field was disturbed"))
        cal.reset()
        let r2 = openSession()
        let timed = retag(try P.parseImuCalAck(P.fromHex("04070c0500000000000000000000005000000000")), tag: r2.tag)
        XCTAssertTrue(cal.onAck(timed, nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.NOT_SAVED, v.compass.state)
        XCTAssertTrue(v.compass.message.contains("timed out after 5 minutes"))
    }

    func testEndingASessionEarlySavesNothingAndAMissingSessionIsUnknown() throws {
        openSession()
        let end = cal.endCompass(nowMs: now)!
        XCTAssertEqual(P.IMUCAL_OP_SESSION_END, end.op)
        XCTAssertEqual(BtrxImuCal.CompassState.ENDING, v.compass.state)
        XCTAssertTrue(cal.onAck(sessionAck(op: end.op, tag: end.tag, status: P.IMUCAL_OK, flags: P.IMUCAL_F_IMU_OK), nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.ENDED, v.compass.state)
        XCTAssertEqual("Compass session ended. Nothing was saved by ending it early.", v.compass.message)
        cal.reset()
        openSession()
        let end2 = cal.endCompass(nowMs: now)!
        let none = retag(try P.parseImuCalAck(P.fromHex("05090d050000000000000000000000f703000030")), tag: end2.tag, op: end2.op)
        XCTAssertTrue(cal.onAck(none, nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.OVER_UNKNOWN, v.compass.state)
        XCTAssertTrue(v.compass.message.contains("no session open"))
    }

    func testASessionResultThatArrivesBeforeTheEndReplyWins() throws {
        let start = openSession()
        let end = cal.endCompass(nowMs: now)!
        let saved = retag(try P.parseImuCalAck(P.fromHex("040700350000000000000000000000f703341230")), tag: start.tag)
        XCTAssertTrue(cal.onAck(saved, nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.SAVED, v.compass.state)
        XCTAssertTrue(cal.onAck(sessionAck(op: end.op, tag: end.tag, status: P.IMUCAL_OK, flags: P.IMUCAL_F_IMU_OK), nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.SAVED, v.compass.state)
    }

    func testHealthAndCheckResolveALostSessionAck() {
        openSession()
        cal.onHealth(P.HealthImuCal(cal: 0x11, flags: 0, hdgQ: 0), nowMs: now + 1_000)
        XCTAssertEqual(BtrxImuCal.CompassState.OPEN, v.compass.state)
        cal.onHealth(P.HealthImuCal(cal: 0xF4, flags: P.IMUCAL_F_SESSION | P.IMUCAL_F_IMU_OK, hdgQ: 1), nowMs: now + 20_000)
        XCTAssertEqual(BtrxImuCal.CompassState.OPEN, v.compass.state)
        cal.onHealth(nil, nowMs: now + BtrxImuCal.healthGraceMs)
        XCTAssertEqual(BtrxImuCal.CompassState.OPEN, v.compass.state)
        cal.reset()
        openSession()
        cal.onHealth(P.HealthImuCal(cal: 0xF7, flags: P.IMUCAL_F_TRUSTED | P.IMUCAL_F_COMPASS_SAVED, hdgQ: 3), nowMs: now + BtrxImuCal.healthGraceMs)
        XCTAssertEqual(BtrxImuCal.CompassState.SAVED, v.compass.state)
        XCTAssertTrue(v.compass.message.contains("trusted heading"))
        cal.reset()
        openSession()
        cal.onHealth(P.HealthImuCal(cal: 0x50, flags: P.IMUCAL_F_IMU_OK, hdgQ: 0), nowMs: now + BtrxImuCal.healthGraceMs)
        XCTAssertEqual(BtrxImuCal.CompassState.OVER_UNKNOWN, v.compass.state)
        XCTAssertTrue(v.compass.message.contains("nothing may have been saved"))
        cal.reset()
        openSession()
        let check = cal.check(nowMs: now)!
        XCTAssertNil(cal.endCompass(nowMs: now))
        XCTAssertTrue(cal.onAck(sessionAck(op: check.op, tag: check.tag, status: P.IMUCAL_OK, flags: P.IMUCAL_F_TRUSTED | P.IMUCAL_F_COMPASS_SAVED | P.IMUCAL_F_CALIBRATED), nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.SAVED, v.compass.state)
        cal.reset()
        openSession()
        let check2 = cal.check(nowMs: now)!
        XCTAssertTrue(cal.onAck(sessionAck(op: check2.op, tag: check2.tag, status: P.IMUCAL_OK, flags: P.IMUCAL_F_IMU_OK, hdg: 1), nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.OVER_UNKNOWN, v.compass.state)
    }

    func testCompassSessionTimesOutLinkLossAndClear() throws {
        openSession()
        XCTAssertNil(cal.tick(nowMs: now + BtrxImuCal.sessionMaxMs + 30_000 - 1))
        XCTAssertEqual(BtrxImuCal.CompassState.OPEN, v.compass.state)
        XCTAssertNil(cal.tick(nowMs: now + BtrxImuCal.sessionMaxMs + 30_000))
        XCTAssertEqual(BtrxImuCal.CompassState.OVER_UNKNOWN, v.compass.state)
        XCTAssertEqual(BtrxImuCal.noWord, v.compass.message)
        cal.reset()
        openSession()
        cal.linkLost(reason: "Bluetooth off")
        XCTAssertEqual(BtrxImuCal.CompassState.OVER_UNKNOWN, v.compass.state)
        XCTAssertEqual(BtrxImuCal.linkLostOpen, v.compass.message)
        XCTAssertEqual(Step.IDLE, v.step)
        cal.reset()
        cal.startCompass(nowMs: now)
        cal.linkLost(reason: "Bluetooth off")
        XCTAssertEqual(BtrxImuCal.CompassState.OVER_UNKNOWN, v.compass.state)
        XCTAssertTrue(v.compass.message.contains("Bluetooth off"))
        XCTAssertEqual(Step.IDLE, v.step)
        cal.reset()
        openSession()
        cal.onOrient(try P.parseOrient(P.fromHex("40e2010087f730d2040040000000000000")), nowMs: now)
        XCTAssertNil(cal.clear(nowMs: now))
        cal.endCompass(nowMs: now)
        XCTAssertNil(cal.clear(nowMs: now))
        cal.reset()
        let start = cal.startCompass(nowMs: now)!
        XCTAssertTrue(cal.onAck(sessionAck(op: start.op, tag: start.tag, status: P.IMUCAL_OK, flags: P.IMUCAL_F_SESSION | P.IMUCAL_F_COMPASS_SAVED, ref: 40), nowMs: now))
        XCTAssertTrue(cal.onAck(sessionAck(op: P.IMUCAL_OP_SESSION, tag: start.tag, status: P.IMUCAL_OK, flags: P.IMUCAL_F_COMPASS_SAVED | P.IMUCAL_F_TRUSTED, ref: 40), nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.SAVED, v.compass.state)
        let clear = cal.clear(nowMs: now)!
        XCTAssertTrue(cal.onAck(ack(clear, flags: P.IMUCAL_F_IMU_OK), nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.NONE, v.compass.state)
        XCTAssertEqual(false, v.compass.compassSaved)
        XCTAssertNil(v.compass.airframe)
        XCTAssertNil(v.compass.refUt)
        XCTAssertTrue(v.message.contains("compass profile"))
    }

    func testCompassStartIsRefusedWithoutACompassOrWhileBusy() throws {
        let r = cal.startCompass(nowMs: now)!
        XCTAssertTrue(cal.onAck(retag(try P.parseImuCalAck(P.fromHex("04020a05000000ffff000000000000")), tag: r.tag), nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.NOT_SAVED, v.compass.state)
        XCTAssertTrue(v.compass.message.contains("LSM6DSOX"))
        XCTAssertEqual(Step.IDLE, v.step)
        cal.reset()
        let level = cal.start(nowMs: now)!
        XCTAssertNil(cal.startCompass(nowMs: now))
        XCTAssertTrue(cal.onAck(ack(level, flags: P.IMUCAL_F_IMU_OK | P.IMUCAL_F_LEVEL_HELD)))
        XCTAssertEqual(Step.STBD_READY, v.step)
        XCTAssertNil(cal.startCompass(nowMs: now))
        cal.cancel()
        let again = cal.startCompass(nowMs: now)!
        XCTAssertTrue(cal.onAck(sessionAck(op: again.op, tag: again.tag, status: P.IMUCAL_OK, flags: P.IMUCAL_F_IMU_OK), nowMs: now))
        XCTAssertEqual(BtrxImuCal.CompassState.NOT_SAVED, v.compass.state)
        XCTAssertEqual("The pod did not open a session.", v.compass.message)
        cal.reset()
        let busy = cal.startCompass(nowMs: now)!
        XCTAssertTrue(cal.onAck(sessionAck(op: busy.op, tag: busy.tag, status: P.IMUCAL_BUSY, flags: P.IMUCAL_F_IMU_OK), nowMs: now))
        XCTAssertTrue(v.compass.message.contains("level or starboard step"))
        cal.reset()
        openSession()
        cal.reset()
        XCTAssertEqual(BtrxImuCal.CompassState.NONE, v.compass.state)
        XCTAssertNil(v.compass.calStatus)
        XCTAssertNil(v.compass.compassSaved)
        XCTAssertNil(v.compass.airframe)
        XCTAssertEqual(Step.IDLE, v.step)
    }

    /// The same words as Android (BtrxImuCal.kt): spot-check a few shared strings.
    func testWordsMatchAndroid() {
        XCTAssertEqual("Hold the pod level and still. Measuring for about 2 seconds…", BtrxImuCal.holdLevel)
        XCTAssertEqual("Tip the starboard side down about 20° and hold it still.", BtrxImuCal.tipStbd)
        XCTAssertEqual(8_000, BtrxImuCal.ackTimeoutMs)
        XCTAssertEqual(3_000, BtrxImuCal.stbdCountdownMs)
    }
}
