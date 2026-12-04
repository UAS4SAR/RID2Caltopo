package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxImuCal.Step
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** The IMU calibration flow (design doc section 29.3). Same cases as the iPad's BtrxImuCalTests. */
class BtrxImuCalTest {
    private var now = 50_000L
    private val cal = BtrxImuCal()
    private val v get() = cal.view(now)

    private fun ack(r: BtrxImuCal.Request, status: Int = P.IMUCAL_OK, flags: Int = P.IMUCAL_F_IMU_OK, roll: Int = 0, pitch: Int = 0, tilt: Int = 6, face: Int = 0, y: Int = 0) =
        P.ImuCalAck(r.op, r.tag, status, flags, roll, pitch, tilt, face, y, listOf(0, 0, 0))

    /** Level OK, Start starboard step, countdown; returns the starboard request. */
    private fun throughCountdown(): BtrxImuCal.Request {
        val level = cal.start(now)!!
        assertTrue(cal.onAck(ack(level, flags = P.IMUCAL_F_IMU_OK or P.IMUCAL_F_LEVEL_HELD)))
        assertTrue(cal.startStarboard(now))
        now += BtrxImuCal.STBD_COUNTDOWN_MS
        return cal.tick(now)!!
    }

    @Test
    fun happyPathLevelThenStarboardIsCalibrated() {
        assertTrue(v.canStart); assertFalse(v.canStartStarboard); assertTrue(v.canCheckOrClear)
        assertNull(v.calibrated)
        val level = cal.start(now)!!
        assertEquals(P.IMUCAL_OP_LEVEL, level.op)
        assertEquals(1, level.tag)
        assertEquals(Step.LEVEL, v.step)
        assertTrue(v.message.startsWith("Hold the pod level and still"))
        assertTrue(v.waiting); assertTrue(v.canCancel); assertFalse(v.canStart); assertFalse(v.canCheckOrClear)
        assertNull(cal.start(now)) // one request at a time
        assertTrue(cal.onAck(ack(level, flags = P.IMUCAL_F_IMU_OK or P.IMUCAL_F_LEVEL_HELD, tilt = 7)))
        assertEquals(Step.STBD_READY, v.step)
        assertTrue(v.message, v.message.startsWith("Level step done (board 3.5° from flat in the lid)."))
        assertTrue(v.canStartStarboard)
        assertTrue(cal.startStarboard(now))
        assertEquals(Step.STBD_COUNTDOWN, v.step)
        assertTrue(v.message.startsWith("Tip the starboard side down about 20° and hold"))
        assertEquals(3, v.countdownS)
        now += 1_000
        assertNull(cal.tick(now))
        assertEquals(2, v.countdownS)
        now += 2_000
        val stbd = cal.tick(now)!!
        assertEquals(P.IMUCAL_OP_STBD, stbd.op)
        assertEquals(2, stbd.tag)
        assertEquals(Step.STBD, v.step)
        assertTrue(cal.onAck(ack(stbd, flags = P.IMUCAL_F_IMU_OK or P.IMUCAL_F_CALIBRATED, roll = 41, pitch = -1)))
        assertEquals(Step.CALIBRATED, v.step)
        assertEquals("Calibrated. The pod read roll +20.5° for the tip (pitch -0.5°). It is saved on the pod.", v.message)
        assertEquals(true, v.calibrated)
        assertFalse(v.calibratedFromSteer)
        assertTrue(v.canClose); assertFalse(v.canCancel); assertFalse(v.canStartStarboard)
        cal.close()
        assertEquals(Step.IDLE, v.step)
        assertEquals("", v.message)
        assertEquals(true, v.calibrated) // closing keeps what is known
    }

    @Test
    fun answersWithAnotherTagOrOpAreIgnored() {
        val level = cal.start(now)!!
        assertFalse(cal.onAck(ack(level).copy(tag = level.tag + 1)))
        assertFalse(cal.onAck(ack(level).copy(op = P.IMUCAL_OP_QUERY)))
        assertEquals(Step.LEVEL, v.step)
        assertTrue(v.waiting)
        assertTrue(cal.onAck(ack(level)))
        assertFalse(cal.onAck(ack(level))) // a repeat after the answer
        assertEquals(Step.STBD_READY, v.step)
    }

    @Test
    fun tagsRunOneTo255AndWrap() {
        var last = 0
        repeat(256) {
            val r = cal.check(now)!!
            assertTrue(r.tag in 1..255)
            assertTrue(cal.onAck(ack(r)))
            last = r.tag
        }
        assertEquals(1, last) // 255 then 1 (0 is never used)
    }

    @Test
    fun noAnswerTimesOutAfterEightSeconds() {
        val level = cal.start(now)!!
        now += BtrxImuCal.ACK_TIMEOUT_MS - 1
        cal.tick(now)
        assertEquals(Step.LEVEL, v.step)
        now += 1
        assertNull(cal.tick(now))
        assertEquals(Step.FAILED, v.step)
        assertEquals(
            "Level step: no response from the Drone Pod within 8 s. Check the link; IMU calibration needs Drone Pod firmware 0x0102 or later.",
            v.message,
        )
        assertEquals(v.message, cal.takeTimeoutNotice())
        assertNull(cal.takeTimeoutNotice())
        assertTrue(v.message.contains("0x0102"))
        assertFalse(v.canStartStarboard) // no level held
        assertTrue(v.canStart); assertTrue(v.canClose)
        assertFalse(cal.onAck(ack(level))) // a late answer is not ours any more
        assertEquals(Step.FAILED, v.step)
    }

    @Test
    fun timeoutNamesThePodTheRequestWasSentTo() {
        val node = 0x018968BEL
        val podId = 0x45D35AF0L
        fun named(op: String) =
            "$op: no response from Drone Pod !018968be (pod 45d35af0) within 8 s. Check the link; IMU calibration needs Drone Pod firmware 0x0102 or later."
        val level = cal.start(now)!!
        cal.rememberTarget(level, node, podId)
        now += BtrxImuCal.ACK_TIMEOUT_MS
        assertNull(cal.tick(now))
        assertEquals(named("Level step"), v.message)
        assertEquals(v.message, cal.takeTimeoutNotice())

        val check = cal.check(now)!!
        cal.rememberTarget(check, node, podId)
        now += BtrxImuCal.ACK_TIMEOUT_MS
        cal.tick(now)
        assertEquals(named("Check"), v.message)

        val session = cal.startCompass(now)!!
        cal.rememberTarget(session, node, podId)
        now += BtrxImuCal.ACK_TIMEOUT_MS
        cal.tick(now)
        assertEquals(named("Compass session"), v.compass.message)
        assertEquals(BtrxImuCal.CompassState.OVER_UNKNOWN, v.compass.state)

        openSession()
        val end = cal.endCompass(now)!!
        cal.rememberTarget(end, node, podId)
        now += BtrxImuCal.ACK_TIMEOUT_MS
        cal.tick(now)
        assertEquals(named("End compass session"), v.compass.message)
        assertEquals(v.compass.message, cal.takeTimeoutNotice())
    }

    @Test
    fun starboardTimeoutOffersRetryBecauseTheLevelIsKept() {
        throughCountdown()
        now += BtrxImuCal.ACK_TIMEOUT_MS
        cal.tick(now)
        assertEquals(Step.FAILED, v.step)
        assertTrue(v.message.startsWith("Starboard step: no response from the Drone Pod within 8 s."))
        assertTrue(v.canStartStarboard)
    }

    @Test
    fun failedStarboardWithLevelHeldIsRetried() {
        val stbd = throughCountdown()
        assertTrue(cal.onAck(ack(stbd, status = P.IMUCAL_TILT_SMALL, flags = P.IMUCAL_F_IMU_OK or P.IMUCAL_F_LEVEL_HELD, roll = 9)))
        assertEquals(Step.FAILED, v.step)
        assertEquals(P.IMUCAL_TILT_SMALL, v.failedStatus)
        assertEquals("Starboard step: " + BtrxImuCal.statusText(P.IMUCAL_TILT_SMALL), v.message)
        assertTrue(v.canStartStarboard)
        assertTrue(cal.startStarboard(now))
        now += BtrxImuCal.STBD_COUNTDOWN_MS
        val again = cal.tick(now)!!
        assertEquals(P.IMUCAL_OP_STBD, again.op)
        assertTrue(cal.onAck(ack(again, flags = P.IMUCAL_F_IMU_OK or P.IMUCAL_F_CALIBRATED, roll = 40)))
        assertEquals(Step.CALIBRATED, v.step)
    }

    @Test
    fun failedStarboardWithoutLevelNeedsStartAgain() {
        val stbd = throughCountdown()
        cal.onAck(ack(stbd, status = P.IMUCAL_NEED_LEVEL, flags = P.IMUCAL_F_IMU_OK))
        assertEquals(Step.FAILED, v.step)
        assertFalse(v.canStartStarboard)
        assertFalse(cal.startStarboard(now))
        assertTrue(v.canStart)
    }

    @Test
    fun saveFailIsAFailureWithRetry() {
        val stbd = throughCountdown()
        cal.onAck(ack(stbd, status = P.IMUCAL_SAVE_FAIL, flags = P.IMUCAL_F_IMU_OK or P.IMUCAL_F_LEVEL_HELD))
        assertEquals(Step.FAILED, v.step)
        assertTrue(v.canStartStarboard)
        assertTrue(v.message.contains("not saved"))
    }

    @Test
    fun failedLevelShowsWhy() {
        val level = cal.start(now)!!
        cal.onAck(ack(level, status = P.IMUCAL_NOT_LEVEL))
        assertEquals(Step.FAILED, v.step)
        assertEquals("Level step: " + BtrxImuCal.statusText(P.IMUCAL_NOT_LEVEL), v.message)
        assertFalse(v.canStartStarboard)
        val l2 = cal.start(now)!!
        cal.onAck(ack(l2, status = P.IMUCAL_NO_IMU, flags = 0))
        assertTrue(v.message.contains("motion sensor"))
    }

    @Test
    fun cancelEndsTheFlowAndSendsNothing() {
        cal.start(now)!!
        cal.cancel()
        assertEquals(Step.IDLE, v.step)
        assertEquals(BtrxImuCal.CANCELLED, v.message)
        assertFalse(v.waiting)
        assertTrue(v.canStart); assertTrue(v.canClose)
        // Cancel during the countdown: the starboard request never goes out.
        val level = cal.start(now)!!
        cal.onAck(ack(level, flags = P.IMUCAL_F_LEVEL_HELD))
        cal.startStarboard(now)
        cal.cancel()
        now += BtrxImuCal.STBD_COUNTDOWN_MS
        assertNull(cal.tick(now))
        assertEquals(BtrxImuCal.CANCELLED, v.message)
        // After the starboard step was sent: it may still save on the pod.
        throughCountdown()
        cal.cancel()
        assertEquals(BtrxImuCal.CANCELLED_AFTER_STBD, v.message)
        cal.close()
        assertEquals("", v.message)
        assertFalse(v.canClose)
    }

    @Test
    fun cancelOutsideTheFlowDoesNothing() {
        val r = cal.check(now)!!
        cal.cancel()
        assertEquals(Step.CHECKING, v.step)
        assertTrue(cal.onAck(ack(r, flags = P.IMUCAL_F_IMU_OK or P.IMUCAL_F_CALIBRATED, face = 1, y = 1)))
        assertEquals(Step.IDLE, v.step)
    }

    @Test
    fun checkDescribesTheSavedCalibration() {
        val r = cal.check(now)!!
        assertEquals(P.IMUCAL_OP_QUERY, r.op)
        assertFalse(v.canCheckOrClear); assertFalse(v.canStart)
        cal.onAck(ack(r, flags = P.IMUCAL_F_IMU_OK or P.IMUCAL_F_CALIBRATED, roll = 1, pitch = -3, face = 1, y = 1))
        assertEquals(Step.IDLE, v.step)
        assertEquals("A saved calibration is in use. Board component side down, its Y arrow pointing aft. Roll now +0.5°, pitch -1.5°.", v.message)
        assertEquals(true, v.calibrated)
        assertTrue(v.canClose)
        val r2 = cal.check(now)!!
        cal.onAck(ack(r2, flags = P.IMUCAL_F_IMU_OK, face = 255, y = 255))
        assertTrue(v.message.startsWith("No saved calibration: the pod uses the mounting set in its firmware build. Roll now"))
        assertEquals(false, v.calibrated)
        val r3 = cal.check(now)!!
        cal.onAck(ack(r3, status = P.IMUCAL_BUSY))
        assertEquals(Step.IDLE, v.step) // busy is information, not a failure
        assertEquals("The pod is still measuring a calibration step.", v.message)
    }

    @Test
    fun clearGoesBackToTheBuildSetting() {
        cal.onSteer(imuOk = true, imuCal = true)
        val r = cal.clear(now)!!
        assertEquals(P.IMUCAL_OP_CLEAR, r.op)
        assertEquals(Step.CLEARING, v.step)
        cal.onAck(ack(r, flags = P.IMUCAL_F_IMU_OK))
        assertEquals(Step.IDLE, v.step)
        assertEquals(false, v.calibrated)
        assertTrue(v.message.startsWith("Everything saved on the pod was cleared:"))
        assertTrue(v.message.contains("compass profile"))
    }

    @Test
    fun checkAndClearWaitForTheFlow() {
        cal.start(now)
        assertNull(cal.check(now))
        assertNull(cal.clear(now))
    }

    @Test
    fun steerBit6CountsOnlyWhileTheImuIsOk() {
        cal.onSteer(imuOk = false, imuCal = false)
        assertNull(v.calibrated)
        cal.onSteer(imuOk = true, imuCal = true)
        assertEquals(true, v.calibrated)
        assertTrue(v.calibratedFromSteer)
        assertEquals("IMU calibration: a saved calibration is in use (STEER).", BtrxImuCal.calibratedLine(v))
        cal.onSteer(imuOk = false, imuCal = false) // IMU dropped out: keep the last known
        assertEquals(true, v.calibrated)
        cal.onSteer(imuOk = true, imuCal = false)
        assertEquals(false, v.calibrated)
        // An ACK (even an unmatched one) is the newest word.
        assertFalse(cal.onAck(P.ImuCalAck(3, 99, 0, P.IMUCAL_F_IMU_OK or P.IMUCAL_F_CALIBRATED, 0, 0, 0, 0, 0, listOf(0, 0, 0))))
        assertEquals(true, v.calibrated)
        assertFalse(v.calibratedFromSteer)
        assertEquals("IMU calibration: a saved calibration is in use (the pod's answer).", BtrxImuCal.calibratedLine(v))
        cal.reset()
        assertEquals("IMU calibration: not known yet (tap Check).", BtrxImuCal.calibratedLine(v))
    }

    @Test
    fun linkLostAndNotSentFailTheStep() {
        cal.start(now)
        cal.linkLost("Bluetooth off")
        assertEquals(Step.FAILED, v.step)
        assertEquals("The link to the Desk Pod was lost (Bluetooth off).", v.message)
        assertFalse(v.waiting)
        cal.linkLost("again") // nothing out: no change
        assertEquals("The link to the Desk Pod was lost (Bluetooth off).", v.message)
        val r = cal.check(now)!!
        cal.notSent(BtrxImuCal.Request(r.op, r.tag + 1), "other") // not the one out
        assertEquals(Step.CHECKING, v.step)
        cal.notSent(null, "busy guard") // a request is out: not touched
        assertEquals(Step.CHECKING, v.step)
        cal.notSent(r, "The Desk Pod is not connected.")
        assertEquals(Step.FAILED, v.step)
        assertEquals("The Desk Pod is not connected.", v.message)
        cal.close()
        cal.notSent(null, "No Drone Pod is paired. Pair it first.")
        assertEquals(Step.FAILED, v.step)
    }

    @Test
    fun startStarboardOnlyAfterLevel() {
        assertFalse(cal.startStarboard(now))
        assertEquals(Step.IDLE, v.step)
    }

    @Test
    fun everyStatusHasPlainWords() {
        val texts = (0..9).map { BtrxImuCal.statusText(it) }
        assertEquals("OK.", texts[0])
        assertEquals(10, texts.toSet().size)
        assertTrue(texts.drop(1).all { it.endsWith(".") && it.length > 20 })
        assertTrue(texts[P.IMUCAL_MOTION].contains("moved too much"))
        assertTrue(texts[P.IMUCAL_TILT_SMALL].contains("too small"))
        assertTrue(texts[P.IMUCAL_NOT_ROLL].contains("not a roll"))
        assertEquals("Unknown answer from the pod (status 42).", BtrxImuCal.statusText(42))
        assertEquals("Level step", BtrxImuCal.opLabel(P.IMUCAL_OP_LEVEL))
        assertEquals("Starboard step", BtrxImuCal.opLabel(P.IMUCAL_OP_STBD))
        assertNotNull(BtrxImuCal.faceWords(0))
        assertEquals("to starboard", BtrxImuCal.yWords(3))
        assertTrue(BtrxImuCal.statusText(P.IMUCAL_NO_COMPASS).contains("LSM6DSOX"))
        assertTrue(BtrxImuCal.statusText(P.IMUCAL_FIELD_DISTURBED).contains("Nothing was saved"))
        assertTrue(BtrxImuCal.statusText(P.IMUCAL_SESSION_TIMEOUT).contains("5 minutes"))
        assertTrue(BtrxImuCal.statusText(P.IMUCAL_NO_SESSION).contains("no session open"))
        assertEquals("Calibration: system 3, gyro 3, accel 1, mag 2 (3 is full)", BtrxImuCal.calLine(0b11110110))
        assertEquals("Heading quality: fair", BtrxImuCal.hdgLine(2, false))
        assertEquals("Heading: trusted", BtrxImuCal.hdgLine(1, true))
        assertEquals("Magnetic field: 48 µT", BtrxImuCal.fieldLine(48, false))
        assertEquals("Session open: 1:23 of up to 5:00", org.ncssar.rid2caltopo.btrx.BtrxDeskPodText.compassElapsed(83))
    }

    private fun sessionAck(op: Int, tag: Int, status: Int, flags: Int, cal: Int = 0xF7, hdg: Int = 3, air: Int = 0x1234, ref: Int = 48) =
        P.ImuCalAck(op, tag, status, flags, 0, 0, 0, 0, 0, listOf(0, 0, 0), cal, hdg, air, ref)

    private fun openSession(): BtrxImuCal.Request {
        val r = cal.startCompass(now)!!
        assertEquals(P.IMUCAL_OP_SESSION, r.op)
        assertNull(r.airframe)
        assertEquals(2, P.imuCalPayload(r.op, r.tag, r.airframe).size)
        assertEquals(BtrxImuCal.CompassState.STARTING, v.compass.state)
        assertEquals(BtrxImuCal.ASKING_SESSION, v.compass.message)
        assertTrue(cal.onAck(sessionAck(r.op, r.tag, P.IMUCAL_OK, P.IMUCAL_F_CALIBRATED or P.IMUCAL_F_IMU_OK or P.IMUCAL_F_SESSION, hdg = 1, ref = 0), now))
        assertEquals(BtrxImuCal.CompassState.OPEN, v.compass.state)
        assertEquals(0x1234, v.compass.airframe)
        assertFalse(cal.takeSessionResult())
        return r
    }

    @Test
    fun compassSessionSavesOnTheMatchingResultAck() {
        val r = openSession()
        assertFalse(v.canStart); assertFalse(v.canStartStarboard); assertTrue(v.canCheckOrClear); assertFalse(v.canClear)
        assertTrue(v.compass.canEnd); assertFalse(v.compass.canStart)
        val orient = P.parseOrient(P.fromHex("40e2010087f730d2040040000000000000"))
        cal.onOrient(orient, now)
        assertEquals(0xF7, v.compass.calStatus)
        assertEquals(true, v.compass.trusted)
        assertEquals(3, v.compass.hdgQ)
        assertEquals(48, v.compass.magUt)
        assertEquals(123.4, v.compass.headingDeg!!, 0.001)
        assertTrue(v.compass.orientFresh)
        assertEquals(BtrxImuCal.CompassState.OPEN, v.compass.state) // ORIENT does not end a session
        now += 6_001
        assertFalse(v.compass.orientFresh)
        val other = sessionAck(P.IMUCAL_OP_SESSION, r.tag + 1, P.IMUCAL_OK, P.IMUCAL_F_COMPASS_SAVED or P.IMUCAL_F_TRUSTED)
        assertFalse(cal.onAck(other, now))
        assertEquals(BtrxImuCal.CompassState.OPEN, v.compass.state)
        val saved = P.parseImuCalAck(P.fromHex("040700350000000000000000000000f703341230")).copy(tag = r.tag)
        assertTrue(cal.onAck(saved, now))
        assertTrue(cal.takeSessionResult())
        assertEquals(BtrxImuCal.CompassState.SAVED, v.compass.state)
        assertEquals("Compass calibration saved on the pod. Heading quality: good. Reference field 48 µT.", v.compass.message)
        assertEquals(true, v.compass.compassSaved)
        assertEquals(48, v.compass.refUt)
        assertTrue(v.compass.canClose); assertTrue(v.compass.canStart)
        cal.closeCompass()
        assertEquals(BtrxImuCal.CompassState.NONE, v.compass.state)
        assertEquals(true, v.compass.compassSaved)
        assertEquals(48, v.compass.refUt)
    }

    @Test
    fun compassSessionFieldDisturbedAndTimeoutAreNotSaved() {
        val r = openSession()
        val disturbed = P.parseImuCalAck(P.fromHex("04070b050000000000000000000000d100341200")).copy(tag = r.tag)
        assertTrue(cal.onAck(disturbed, now))
        assertEquals(BtrxImuCal.CompassState.NOT_SAVED, v.compass.state)
        assertTrue(v.compass.message.contains("field was disturbed"))
        cal.reset()
        val r2 = openSession()
        val timed = P.parseImuCalAck(P.fromHex("04070c0500000000000000000000005000000000")).copy(tag = r2.tag)
        assertTrue(cal.onAck(timed, now))
        assertEquals(BtrxImuCal.CompassState.NOT_SAVED, v.compass.state)
        assertTrue(v.compass.message.contains("timed out after 5 minutes"))
    }

    @Test
    fun endingASessionEarlySavesNothingAndAMissingSessionIsUnknown() {
        openSession()
        val end = cal.endCompass(now)!!
        assertEquals(P.IMUCAL_OP_SESSION_END, end.op)
        assertEquals(BtrxImuCal.CompassState.ENDING, v.compass.state)
        assertTrue(cal.onAck(sessionAck(end.op, end.tag, P.IMUCAL_OK, P.IMUCAL_F_IMU_OK), now))
        assertEquals(BtrxImuCal.CompassState.ENDED, v.compass.state)
        assertEquals("Compass session ended. Nothing was saved by ending it early.", v.compass.message)
        cal.reset()
        openSession()
        val end2 = cal.endCompass(now)!!
        val none = P.parseImuCalAck(P.fromHex("05090d050000000000000000000000f703000030")).copy(tag = end2.tag, op = end2.op)
        assertTrue(cal.onAck(none, now))
        assertEquals(BtrxImuCal.CompassState.OVER_UNKNOWN, v.compass.state)
        assertTrue(v.compass.message.contains("no session open"))
    }

    @Test
    fun aSessionResultThatArrivesBeforeTheEndReplyWins() {
        val start = openSession()
        val end = cal.endCompass(now)!!
        val saved = P.parseImuCalAck(P.fromHex("040700350000000000000000000000f703341230")).copy(tag = start.tag)
        assertTrue(cal.onAck(saved, now))
        assertEquals(BtrxImuCal.CompassState.SAVED, v.compass.state)
        assertTrue(cal.onAck(sessionAck(end.op, end.tag, P.IMUCAL_OK, P.IMUCAL_F_IMU_OK), now))
        assertEquals(BtrxImuCal.CompassState.SAVED, v.compass.state)
    }

    @Test
    fun healthAndCheckResolveALostSessionAck() {
        openSession()
        cal.onHealth(P.HealthImuCal(0x11, 0, 0), now + 1_000)
        assertEquals(BtrxImuCal.CompassState.OPEN, v.compass.state)
        cal.onHealth(P.HealthImuCal(0xF4, P.IMUCAL_F_SESSION or P.IMUCAL_F_IMU_OK, 1), now + 20_000)
        assertEquals(BtrxImuCal.CompassState.OPEN, v.compass.state)
        cal.onHealth(null, now + BtrxImuCal.HEALTH_GRACE_MS)
        assertEquals(BtrxImuCal.CompassState.OPEN, v.compass.state)
        cal.reset()
        openSession()
        cal.onHealth(P.HealthImuCal(0xF7, P.IMUCAL_F_TRUSTED or P.IMUCAL_F_COMPASS_SAVED, 3), now + BtrxImuCal.HEALTH_GRACE_MS)
        assertEquals(BtrxImuCal.CompassState.SAVED, v.compass.state)
        assertTrue(v.compass.message.contains("trusted heading"))
        cal.reset()
        openSession()
        cal.onHealth(P.HealthImuCal(0x50, P.IMUCAL_F_IMU_OK, 0), now + BtrxImuCal.HEALTH_GRACE_MS)
        assertEquals(BtrxImuCal.CompassState.OVER_UNKNOWN, v.compass.state)
        assertTrue(v.compass.message.contains("nothing may have been saved"))
        cal.reset()
        openSession()
        val check = cal.check(now)!!
        assertNull(cal.endCompass(now)) // one request at a time
        assertTrue(cal.onAck(sessionAck(check.op, check.tag, P.IMUCAL_OK, P.IMUCAL_F_TRUSTED or P.IMUCAL_F_COMPASS_SAVED or P.IMUCAL_F_CALIBRATED), now))
        assertEquals(BtrxImuCal.CompassState.SAVED, v.compass.state)
        cal.reset()
        openSession()
        val check2 = cal.check(now)!!
        assertTrue(cal.onAck(sessionAck(check2.op, check2.tag, P.IMUCAL_OK, P.IMUCAL_F_IMU_OK, hdg = 1), now))
        assertEquals(BtrxImuCal.CompassState.OVER_UNKNOWN, v.compass.state)
    }

    @Test
    fun compassSessionTimesOutLinkLossAndClear() {
        openSession()
        assertNull(cal.tick(now + BtrxImuCal.SESSION_MAX_MS + 30_000L - 1))
        assertEquals(BtrxImuCal.CompassState.OPEN, v.compass.state)
        assertNull(cal.tick(now + BtrxImuCal.SESSION_MAX_MS + 30_000L))
        assertEquals(BtrxImuCal.CompassState.OVER_UNKNOWN, v.compass.state)
        assertEquals(BtrxImuCal.NO_WORD, v.compass.message)
        cal.reset()
        openSession()
        cal.linkLost("Bluetooth off")
        assertEquals(BtrxImuCal.CompassState.OVER_UNKNOWN, v.compass.state)
        assertEquals(BtrxImuCal.LINK_LOST_OPEN, v.compass.message)
        assertEquals(Step.IDLE, v.step)
        cal.reset()
        cal.startCompass(now)
        cal.linkLost("Bluetooth off")
        assertEquals(BtrxImuCal.CompassState.OVER_UNKNOWN, v.compass.state)
        assertTrue(v.compass.message.contains("Bluetooth off"))
        assertEquals(Step.IDLE, v.step)
        cal.reset()
        openSession()
        cal.onOrient(P.parseOrient(P.fromHex("40e2010087f730d2040040000000000000")), now)
        assertNull(cal.clear(now)) // open session: end it first
        cal.endCompass(now)
        // still ending, and a request is out
        assertNull(cal.clear(now))
        cal.reset()
        val start = cal.startCompass(now)!!
        cal.onAck(sessionAck(start.op, start.tag, P.IMUCAL_OK, P.IMUCAL_F_SESSION or P.IMUCAL_F_COMPASS_SAVED, ref = 40), now)
        // leave the session by a saved result so clear is allowed
        cal.onAck(sessionAck(P.IMUCAL_OP_SESSION, start.tag, P.IMUCAL_OK, P.IMUCAL_F_COMPASS_SAVED or P.IMUCAL_F_TRUSTED, ref = 40), now)
        assertEquals(BtrxImuCal.CompassState.SAVED, v.compass.state)
        val clear = cal.clear(now)!!
        cal.onAck(ack(clear, flags = P.IMUCAL_F_IMU_OK), now)
        assertEquals(BtrxImuCal.CompassState.NONE, v.compass.state)
        assertEquals(false, v.compass.compassSaved)
        assertNull(v.compass.airframe)
        assertNull(v.compass.refUt)
        assertTrue(v.message.contains("compass profile"))
    }

    @Test
    fun compassStartIsRefusedWithoutACompassOrWhileBusy() {
        val r = cal.startCompass(now)!!
        assertTrue(cal.onAck(P.parseImuCalAck(P.fromHex("04020a05000000ffff000000000000")).copy(tag = r.tag), now))
        assertEquals(BtrxImuCal.CompassState.NOT_SAVED, v.compass.state)
        assertTrue(v.compass.message.contains("LSM6DSOX"))
        assertEquals(Step.IDLE, v.step)
        cal.reset()
        val level = cal.start(now)!!
        assertNull(cal.startCompass(now))
        cal.onAck(ack(level, flags = P.IMUCAL_F_IMU_OK or P.IMUCAL_F_LEVEL_HELD))
        assertEquals(Step.STBD_READY, v.step)
        assertNull(cal.startCompass(now))
        cal.cancel()
        val again = cal.startCompass(now)!!
        assertTrue(cal.onAck(sessionAck(again.op, again.tag, P.IMUCAL_OK, P.IMUCAL_F_IMU_OK), now)) // status 0, session flag clear
        assertEquals(BtrxImuCal.CompassState.NOT_SAVED, v.compass.state)
        assertEquals("The pod did not open a session.", v.compass.message)
        cal.reset()
        val busy = cal.startCompass(now)!!
        assertTrue(cal.onAck(sessionAck(busy.op, busy.tag, P.IMUCAL_BUSY, P.IMUCAL_F_IMU_OK), now))
        assertTrue(v.compass.message.contains("level or starboard step"))
        cal.reset()
        openSession()
        cal.reset()
        assertEquals(BtrxImuCal.CompassState.NONE, v.compass.state)
        assertNull(v.compass.calStatus)
        assertNull(v.compass.compassSaved)
        assertNull(v.compass.airframe)
        assertEquals(Step.IDLE, v.step)
    }
}
