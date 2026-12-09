package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RC-32: in-flight roll advisory, BBATT, compass trust, calibration card, logging. */
class BtrxRc32Test {
    private val wall = 1_800_000_000_000L

    private fun ready() = BtrxReadiness.Input(
        nowMs = 10_000L,
        deskReady = true,
        paired = true,
        pairedAgeMs = 60_000L,
        droneBuild = 0x0111,
        deskBuild = 0x010F,
        steerAgeS = 1f,
        steerImuOk = true,
        steerImuCal = true,
        rollDistrusted = false,
        mountCalibrated = true,
        airborne = false,
        compassSaved = true,
        compassTrusted = true,
        compassDisturbed = false,
        repeatPartA = false,
        hasBno055 = true,
        yawAgeS = 1f,
        hasDesignator = true,
        liveStreams = 1,
        activeScanRequested = true,
        healthScanMode = BtrxScanMode.ACTIVE,
        scanAckedActive = true,
        deskLoraRssi = -80,
        deskLoraSnr = 8,
        bLinkAgeS = 1,
        droneHealthAgeS = 5f,
        healthImuOk = true,
    )

    @Test fun imuRollHasFourOutcomesAndTheAdvisoryDoesNotBlockReady() {
        val pass = BtrxReadiness.evaluate(ready())
        assertEquals(BtrxReadiness.RESULT_PASS, pass.checks.first { it.id == BtrxReadiness.ID_IMU_ROLL }.result)
        assertTrue(pass.ready)

        val flight = BtrxReadiness.evaluate(ready().copy(rollDistrusted = true, airborne = true))
        val flightItem = flight.advisories.single { it.id == BtrxReadiness.ID_IMU_ROLL }
        assertEquals(BtrxReadiness.SHORT_ROLL_IGNORED, flightItem.short)
        assertEquals(BtrxReadiness.TEXT_ROLL_FLIGHT, flightItem.text)
        assertTrue(flight.ready)
        assertEquals("BTRX: ${BtrxReadiness.SHORT_ROLL_IGNORED}", flight.badge)
        assertEquals(BtrxReadiness.ADVISORY_TITLE, flight.bannerTitle)
        assertEquals(BtrxReadiness.TEXT_ROLL_FLIGHT, flight.bannerBody)

        val ground = BtrxReadiness.evaluate(ready().copy(rollDistrusted = true, airborne = false))
        val groundItem = ground.fails.single { it.id == BtrxReadiness.ID_IMU_ROLL }
        assertEquals(BtrxReadiness.SHORT_ROLL, groundItem.short)
        assertEquals(BtrxReadiness.TEXT_ROLL_GROUND, groundItem.text)
        assertFalse(ground.ready)
        assertEquals(BtrxReadiness.NOT_READY_TITLE, ground.bannerTitle)

        val unknown = BtrxReadiness.evaluate(ready().copy(rollDistrusted = true, mountCalibrated = null, steerImuCal = null))
        assertEquals(BtrxReadiness.IMU_ROLL_TEXT, unknown.fails.single { it.id == BtrxReadiness.ID_IMU_ROLL }.text)
        val uncal = BtrxReadiness.evaluate(ready().copy(rollDistrusted = true, mountCalibrated = false, steerImuCal = false))
        assertEquals(BtrxReadiness.IMU_ROLL_TEXT, uncal.fails.single { it.id == BtrxReadiness.ID_IMU_ROLL }.text)
        assertTrue(BtrxReadiness.IMU_ROLL_TEXT.contains("IMU not calibrated?"))
        assertFalse(BtrxReadiness.TEXT_ROLL_FLIGHT.contains("IMU not calibrated?"))
        assertFalse(BtrxReadiness.TEXT_ROLL_GROUND.contains("IMU not calibrated?"))
    }

    @Test fun chipUsesTheInFlightAdvisoryAndStaysReadyOnTheGround() {
        val active = BtrxMapStatus.Status(BtrxMapStatus.ACTIVE, active = true)
        val flight = BtrxReadiness.evaluate(ready().copy(rollDistrusted = true, airborne = true, compassDisturbed = true))
        assertEquals("BTRX: pod roll ignored", BtrxReadiness.chip(active, flight)!!.text)
        val compassOnly = BtrxReadiness.evaluate(ready().copy(airborne = true, compassDisturbed = true))
        assertEquals("BTRX: compass disturbed", compassOnly.badge)
        assertEquals("BTRX: compass disturbed", BtrxReadiness.chip(active, compassOnly)!!.text)
        val ground = BtrxReadiness.evaluate(ready().copy(airborne = false, compassDisturbed = true))
        assertEquals(BtrxReadiness.BADGE_READY, ground.badge)
        assertEquals(BtrxReadiness.BADGE_READY, BtrxReadiness.chip(active, ground)!!.text)
        assertEquals(BtrxReadiness.ADVISORY_TITLE, ground.bannerTitle)
        assertEquals(BtrxReadiness.TEXT_COMPASS_LIVE_GROUND, ground.bannerBody)
        assertTrue(ground.ready)
    }

    @Test fun advisoryBannerDismissesUntilANewAdvisoryIdAppears() {
        val roll = BtrxReadiness.evaluate(ready().copy(rollDistrusted = true, airborne = true))
        assertTrue(BtrxReadiness.bannerVisible(roll, emptySet()))
        val dismissed = roll.advisories.map { it.id }.toSet()
        assertFalse(BtrxReadiness.bannerVisible(roll, dismissed))
        val both = BtrxReadiness.evaluate(ready().copy(rollDistrusted = true, airborne = true, compassDisturbed = true))
        var state = BtrxReadiness.advanceDismiss(BtrxReadiness.DismissState(dismissed, dismissed), both)
        assertTrue(BtrxReadiness.bannerVisible(both, state.dismissed))
        state = BtrxReadiness.advanceDismiss(state, BtrxReadiness.evaluate(ready()))
        assertTrue(state.dismissed.isEmpty())
    }

    @Test fun airborneTrackerUsesThreeMetresTenSecondsAndSixtySeconds() {
        val a = BtrxAirborne()
        a.note(0L, 0L, 2.9)
        assertFalse(a.current(0L))
        a.note(1_000L, 1_000L, 3.0)
        assertTrue(a.current(1_000L))
        a.note(2_000L, 2_000L, 0.5)
        assertTrue(a.current(2_000L))
        a.note(11_999L, 11_999L, 0.5)
        assertTrue(a.current(11_999L))
        a.note(12_000L, 12_000L, 0.9)
        assertFalse(a.current(12_000L))

        val hold = BtrxAirborne()
        hold.note(0L, 0L, 5.0)
        assertTrue(hold.current(59_999L))
        assertFalse(hold.current(60_000L))

        val staleSample = BtrxAirborne()
        staleSample.note(10_000L, 0L, 10.0)
        assertFalse(staleSample.current(10_000L))
    }

    @Test fun bbattLineNoteAndGimbalRollSign() {
        assertEquals(
            "BBATT t_ms=5 pod_roll=-1.5 pod_pitch=2.0 pod_age_ms=40 pod_sat=1 pod_gated=0 " +
                "roll_trust=distrusted air_att=none gimbal_pitch=-14.6 gimbal_roll=-0.003 agl=12.5 stream=DJI",
            BtrxAttLog.line(5L, -1.5, 2.0, 40L, true, false, true, -14.562, -0.003, 12.5, "DJI"),
        )
        assertEquals(
            "BBATT t_ms=5 pod_roll=- pod_pitch=- pod_age_ms=- pod_sat=- pod_gated=- " +
                "roll_trust=- air_att=none gimbal_pitch=- gimbal_roll=- agl=- stream=",
            BtrxAttLog.line(5L, null, null, null, null, null, null, null, null, null, ""),
        )
        assertEquals(
            "BBATT note stream=DJI airframe_roll_pitch=absent source=dji-sei-245 " +
                "(tag 4: yaw, gimbal pitch, gimbal roll word, position; tags 6/9/10 constant or optics)",
            BtrxAttLog.note("DJI"),
        )
        assertEquals(0.003, BtrxAttLog.gimbalRollSigned(0.003), 1e-9)
        assertEquals(-1.0, BtrxAttLog.gimbalRollSigned(359.0), 1e-9)
        assertEquals(180.0, BtrxAttLog.gimbalRollSigned(180.0), 1e-9)
        assertEquals(
            "Pod attitude: roll -1.5° pitch 2.0° (age 3 s). The DJI stream carries no aircraft roll or pitch to compare.",
            BtrxAttLog.podAttitude(-1.5, 2.0, 3L),
        )
        assertEquals(BtrxAttLog.NO_REPORT, BtrxAttLog.podAttitude(null, null, null))
        assertEquals("Pod attitude: no report yet.", BtrxAttLog.NO_REPORT)
    }

    @Test fun compassTrustFieldHysteresisAndStale() {
        assertFalse(BtrxCompassTrust().fieldDisturbed(140, 100, true))
        assertTrue(BtrxCompassTrust().fieldDisturbed(141, 100, false))
        assertTrue(BtrxCompassTrust().fieldDisturbed(40, null, true))
        assertFalse(BtrxCompassTrust().fieldDisturbed(40, null, false))
        assertTrue(BtrxCompassTrust().fieldDisturbed(40, 0, true))

        var t = 0L
        val trust = BtrxCompassTrust { t }
        trust.onSampleNow(40, 40, firmwareFieldOff = true, magCal = true, ok = true)
        assertEquals(BtrxCompassTrust.State.GOOD, trust.state(t))
        t = 9_000L
        trust.onSampleNow(200, 40, false, true, true)
        assertEquals(BtrxCompassTrust.State.GOOD, trust.state(t))
        t = 19_000L
        trust.onSampleNow(200, 40, false, true, true)
        assertEquals(BtrxCompassTrust.State.DISTURBED, trust.state(t))
        t = 23_000L
        trust.onSampleNow(40, 40, true, true, true)
        assertEquals(BtrxCompassTrust.State.DISTURBED, trust.state(t))
        t = 28_000L
        trust.onSampleNow(40, 40, true, true, true)
        assertEquals(BtrxCompassTrust.State.GOOD, trust.state(t))
        assertEquals(BtrxCompassTrust.State.UNKNOWN, trust.state(t + 30_000L))
    }

    @Test fun healthHeadingQualityDoesNotAffectLiveTrust() {
        var t = 0L
        val trust = BtrxCompassTrust { t }
        // No hdg_q parameter. Firmware trusted is not required; field-off is ignored when refUt matches.
        trust.onSample(t, magUt = 40, refUt = 40, firmwareFieldOff = true, magCal = true, ok = true)
        assertEquals(BtrxCompassTrust.State.GOOD, trust.state(t))
        trust.onSample(t, magUt = 40, refUt = 40, firmwareFieldOff = false, magCal = false, ok = true)
        assertEquals(BtrxCompassTrust.State.GOOD, trust.state(t))
    }

    @Test fun imuCompassFailsOnlyWhenNotSavedAndLiveIsAnAdvisory() {
        val missing = BtrxReadiness.evaluate(ready().copy(compassSaved = false, compassTrusted = true))
        val compass = missing.fails.single { it.id == BtrxReadiness.ID_IMU_COMPASS }
        assertEquals(BtrxReadiness.SHORT_COMPASS, compass.short)
        assertEquals(BtrxReadiness.TEXT_COMPASS, compass.text)
        assertFalse(compass.text.contains("(or not trusted)"))
        val trustedOff = BtrxReadiness.evaluate(ready().copy(compassSaved = true, compassTrusted = false, compassDisturbed = false))
        assertTrue(trustedOff.fails.none { it.id == BtrxReadiness.ID_IMU_COMPASS })
        assertTrue(trustedOff.ready)
        val unknown = BtrxReadiness.evaluate(ready().copy(compassSaved = null))
        assertTrue(unknown.fails.none { it.id == BtrxReadiness.ID_IMU_COMPASS })
        assertTrue(unknown.advisories.none { it.id == BtrxReadiness.ID_IMU_COMPASS_LIVE })
        val air = BtrxReadiness.evaluate(ready().copy(compassDisturbed = true, airborne = true))
        assertEquals(BtrxReadiness.TEXT_COMPASS_LIVE_AIR, air.advisories.single { it.id == BtrxReadiness.ID_IMU_COMPASS_LIVE }.text)
        assertTrue(air.ready)
        val gnd = BtrxReadiness.evaluate(ready().copy(compassDisturbed = true, airborne = false))
        assertEquals(BtrxReadiness.TEXT_COMPASS_LIVE_GROUND, gnd.advisories.single().text)
        assertTrue(gnd.logTransitions(null).any { it.startsWith("BBREADY check=imu_compass_live result=advisory") })
    }

    @Test fun mountCalibrationFollowsTheFreshestEvidence() {
        assertEquals(
            true,
            BtrxMountFreshness.choose(
                healthAt = 1_000L, health = false,
                ackAt = 2_000L, ack = true,
                steerAt = 500L, steer = false,
                bit6Usable = true,
            ),
        )
        assertEquals(
            false,
            BtrxMountFreshness.choose(
                healthAt = 2_000L, health = true,
                ackAt = 3_000L, ack = false,
                steerAt = 4_000L, steer = true,
                bit6Usable = false,
            ),
        )
        assertEquals(
            true,
            BtrxMountFreshness.choose(null, null, null, null, steerAt = 5L, steer = true, bit6Usable = true),
        )
        assertNull(BtrxMountFreshness.choose(null, null, null, null, 5L, true, bit6Usable = false))
    }

    @Test fun cardButtonAndBeforeFlightSteps() {
        val mount = BtrxReadiness.evaluate(ready().copy(mountCalibrated = false, steerImuCal = false))
        assertEquals(BtrxReadiness.CardButton.CALIBRATE, BtrxReadiness.cardButton(mount))
        val remount = BtrxReadiness.evaluate(ready().copy(repeatPartA = true))
        assertEquals(BtrxReadiness.CardButton.CALIBRATE, BtrxReadiness.cardButton(remount))
        val compass = BtrxReadiness.evaluate(ready().copy(compassSaved = false))
        assertEquals(BtrxReadiness.CardButton.COMPASS, BtrxReadiness.cardButton(compass))
        val roll = BtrxReadiness.evaluate(ready().copy(rollDistrusted = true, airborne = true))
        assertNull(BtrxReadiness.cardButton(roll))
        val heading = BtrxReadiness.evaluate(ready().copy(yawAgeS = null, liveStreams = 0, hasDesignator = false))
        assertNull(BtrxReadiness.cardButton(heading))
        val uncalRoll = BtrxReadiness.evaluate(ready().copy(rollDistrusted = true, mountCalibrated = null, steerImuCal = null))
        assertEquals(BtrxReadiness.CardButton.CALIBRATE, BtrxReadiness.cardButton(uncalRoll))

        val done = BtrxReadiness.evaluate(ready())
        assertEquals("1. Drone Pod IMU mount calibration (Part A): done", done.steps[0].line)
        assertEquals("2. Compass calibration (Part B): done", done.steps[1].line)
        assertEquals("3. Live drone video on, and the Drone Pod is on this drone: done", done.steps[2].line)
        assertNull(done.steps[2].detail)

        val need = BtrxReadiness.evaluate(ready().copy(mountCalibrated = false, compassSaved = false, yawAgeS = null, liveStreams = 0, hasDesignator = false))
        assertEquals("1. Drone Pod IMU mount calibration (Part A): needed", need.steps[0].line)
        assertEquals("2. Compass calibration (Part B): needed", need.steps[1].line)
        assertEquals("3. Live drone video on, and the Drone Pod is on this drone: needed", need.steps[2].line)
        assertEquals(BtrxReadiness.TEXT_HEADING_NO_VIDEO, need.steps[2].detail)

        val checking = BtrxReadiness.evaluate(ready().copy(mountCalibrated = null, steerImuCal = null, compassSaved = null, hasBno055 = true))
        assertEquals("1. Drone Pod IMU mount calibration (Part A): checking", checking.steps[0].line)
        assertEquals("2. Compass calibration (Part B): checking", checking.steps[1].line)
        val noCompass = BtrxReadiness.evaluate(ready().copy(hasBno055 = false))
        assertEquals(
            "2. Compass calibration (Part B): not needed (this Drone Pod has no compass)",
            noCompass.steps[1].line,
        )
        val noDesignator = BtrxReadiness.evaluate(ready().copy(yawAgeS = null, liveStreams = 1, hasDesignator = false))
        assertEquals(BtrxReadiness.TEXT_HEADING_NO_DESIGNATOR, noDesignator.steps[2].detail)
        val noYaw = BtrxReadiness.evaluate(ready().copy(yawAgeS = 9f))
        assertEquals(BtrxReadiness.TEXT_HEADING_NO_YAW, noYaw.steps[2].detail)
    }

    @Test fun compassGuidanceConfirmAndUiLog() {
        assertEquals(
            "Keep turning: slow figure-eights and quarter turns. Compass calibration 1 of 3. It saves by itself; do not stop yet.",
            BtrxRc32Text.guidance(1, 0),
        )
        assertEquals(BtrxRc32Text.ALMOST, BtrxRc32Text.guidance(3, 2))
        assertEquals(
            "Almost done: hold still for a few seconds until it says saved.",
            BtrxRc32Text.ALMOST,
        )
        assertTrue(BtrxRc32Text.endNeedsConfirm(2))
        assertFalse(BtrxRc32Text.endNeedsConfirm(3))
        assertEquals("Stop compass session?", BtrxRc32Text.STOP_TITLE)
        assertEquals(
            "Nothing will be saved. Keep turning the drone until it saves by itself (about 2 minutes).",
            BtrxRc32Text.STOP_BODY,
        )
        assertEquals("Keep turning", BtrxRc32Text.KEEP)
        assertEquals("Stop anyway", BtrxRc32Text.STOP_ANYWAY)
        assertEquals("Stop without saving", BtrxDeskPodText.IMU_COMPASS_END)
        assertEquals("BBUI tap id=compass_end state=open", BtrxUiLog.tap(BtrxUiLog.ID_COMPASS_END, "open"))
        assertEquals(
            "BBUI disabled id=imu_calibrate reason=\"No Drone Pod is paired.\"",
            BtrxUiLog.disabled(BtrxUiLog.ID_IMU_CALIBRATE, BtrxRc32Text.REASON_NO_POD),
        )
        assertEquals("BBUI enabled id=imu_calibrate", BtrxUiLog.enabled(BtrxUiLog.ID_IMU_CALIBRATE))
        val gate = BtrxUiGateLog()
        val first = gate.diff(mapOf(BtrxUiLog.ID_IMU_CALIBRATE to BtrxRc32Text.REASON_NO_POD))
        assertEquals(listOf(BtrxUiLog.disabled(BtrxUiLog.ID_IMU_CALIBRATE, BtrxRc32Text.REASON_NO_POD)), first)
        assertTrue(gate.diff(mapOf(BtrxUiLog.ID_IMU_CALIBRATE to BtrxRc32Text.REASON_NO_POD)).isEmpty())
        assertEquals(
            listOf(BtrxUiLog.disabled(BtrxUiLog.ID_IMU_CALIBRATE, BtrxRc32Text.REASON_BUSY)),
            gate.diff(mapOf(BtrxUiLog.ID_IMU_CALIBRATE to BtrxRc32Text.REASON_BUSY)),
        )
        assertEquals(
            listOf(BtrxUiLog.enabled(BtrxUiLog.ID_IMU_CALIBRATE)),
            gate.diff(emptyMap()),
        )
    }

    @Test fun bbreadyAndBbmuteReachDebugNotInfo() {
        val info = ArrayList<String>()
        val debug = ArrayList<String>()
        val log = object : BtrxClient.Logger {
            override fun info(message: String) { info += message }
            override fun warn(message: String) {}
            override fun debug(message: String) { debug += message }
        }
        val report = BtrxReadiness.evaluate(BtrxReadiness.Input())
        BtrxFieldLog.debugAll(log, report.logTransitions(null))
        val model = BtrxDeskPodModel(log, clock = { wall })
        model.notePodMuteSources((1..9).map {
            BtrxPodMuteSync.Source(it, 0, "s$it", 0L, it.toLong(), BtrxPodMuteSync.PRIO_USER)
        })
        assertTrue(debug.any { it.startsWith("BBREADY check=") })
        assertTrue(debug.any { it.startsWith("BBMUTE ") })
        assertTrue(info.none { it.startsWith("BBREADY") || it.startsWith("BBMUTE") })
        val gates = model.collectUiGateLogs()
        assertTrue(gates.any { it == BtrxUiLog.disabled(BtrxUiLog.ID_IMU_CALIBRATE, BtrxRc32Text.REASON_NO_POD) })
        assertTrue(model.collectUiGateLogs().isEmpty())
    }

    @Test fun drawThrottlePrintsChangesAfterASecondAndSurvivesTheMinValueOverflow() {
        assertTrue(wall - Long.MIN_VALUE < 1_000L)
        val throttle = BtrxDrawLogThrottle()
        assertTrue(throttle.allow(7L, "a", wall))
        assertFalse(throttle.allow(7L, "a", wall + 5_000L))
        assertFalse(throttle.allow(7L, "b", wall + 500L))
        assertTrue(throttle.allow(7L, "b", wall + 1_000L))
        assertTrue(throttle.allow(8L, "a", Long.MIN_VALUE))
        val src = BtrxBearingSource(
            index = 0, key = 1L, shortId = "S", provisional = false, devClass = 0, rgb = 0, flags = 0,
            firstHeardUs = 0L, lastHeardUs = 0L, reportsIn = 1, reportsUsed = 1, reportsInWindow = 1,
            peakAlpha = 1f, estimate = null, latestRay = null, srcId = 7,
        )
        val line = BtrxBearingDrawLog.line(src, "Phone", false, null, true, 0L)
        assertTrue(line.startsWith("BBDRAW src=7 label=Phone "))
        assertTrue(line.contains("ray=-/-/-/-/- apex=- - rayt=- est="))
        assertTrue(line.contains("roll=distrusted"))
        val drawn = src.copy(
            latestRay = BtrxBearingRay(39.153069, -121.131366, 10f, 12f, 80f, null, 5_000_000L),
        )
        val withRay = BtrxBearingDrawLog.line(drawn, "Phone", false, null, false, 0L)
        assertTrue(withRay.contains("ray=10.0/12.0/80/0/- apex=39.153069 -121.131366 rayt=5000000 est="))
        assertTrue(withRay.contains("roll=trusted"))
    }

    @Test fun calAtMsAcceptsAWallClockSampleAfterTheMinValueSentinel() {
        assertTrue(wall - Long.MIN_VALUE < 0L)
        val cal = BtrxImuCal()
        cal.onHealth(BtrxProtocol.HealthImuCal(0x80, 0, 0), wall)
        assertEquals(0x80, cal.view(wall).compass.calStatus)
    }

    @Test fun hdgAtMsAcceptsAWallClockSampleAfterTheMinValueSentinel() {
        assertTrue(wall - Long.MIN_VALUE < 0L)
        val cal = BtrxImuCal()
        cal.onHealth(BtrxProtocol.HealthImuCal(0, 0, 1), wall)
        assertEquals(1, cal.view(wall).compass.hdgQ)
    }

    @Test fun trustedAtMsAcceptsAWallClockSampleAfterTheMinValueSentinel() {
        assertTrue(wall - Long.MIN_VALUE < 0L)
        val cal = BtrxImuCal()
        cal.onHealth(BtrxProtocol.HealthImuCal(0, BtrxProtocol.IMUCAL_F_TRUSTED, 0), wall)
        assertEquals(true, cal.view(wall).compass.trusted)
    }

    @Test fun savedAtMsAcceptsAWallClockSampleAfterTheMinValueSentinel() {
        assertTrue(wall - Long.MIN_VALUE < 0L)
        val cal = BtrxImuCal()
        cal.onHealth(BtrxProtocol.HealthImuCal(0, BtrxProtocol.IMUCAL_F_COMPASS_SAVED, 0), wall)
        assertEquals(true, cal.view(wall).compass.compassSaved)
    }

    @Test fun repeatAtMsAcceptsAWallClockSampleAfterTheMinValueSentinel() {
        assertTrue(wall - Long.MIN_VALUE < 0L)
        val cal = BtrxImuCal()
        cal.onHealth(BtrxProtocol.HealthImuCal(0, BtrxProtocol.IMUCAL_F_REPEAT_PART_A, 0), wall)
        assertEquals(true, cal.view(wall).compass.repeatPartA)
    }

    @Test fun muteResetAtMsMinValueDoesNotBlockTheFirstReset() {
        assertTrue(wall - Long.MIN_VALUE < 2_000L)
        assertFalse(BtrxTime.muteResetBlocked(wall, null))
        assertFalse(BtrxTime.muteResetBlocked(wall, Long.MIN_VALUE))
        assertTrue(BtrxTime.muteResetBlocked(wall, wall - 1_000L))
        assertFalse(BtrxTime.muteResetBlocked(wall, wall - 2_000L))
    }

    @Test fun statusLineUsesTheSameRollSentence() {
        fun stats(distrusted: Boolean) = BtrxBearingStats(
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            false, 0L, 0L, 0L, 0, 0, 0f, 0f, 0, 0, 0, 0L, 0, emptyList(),
            rollDistrusted = distrusted,
        )
        fun line(mount: Boolean?, airborne: Boolean) = BtrxBearingText.statusLine(
            BtrxBearingStatusInput(
                stats(true), "d", 1, 0f, 0f, 0f, true, false,
                mountCalibrated = mount, airborne = airborne,
            ),
        )
        assertEquals(BtrxReadiness.TEXT_ROLL_FLIGHT, line(true, true))
        assertEquals(BtrxReadiness.TEXT_ROLL_GROUND, line(true, false))
        assertEquals(BtrxReadiness.IMU_ROLL_TEXT, line(null, true))
        assertNull(BtrxBearingText.statusLine(
            BtrxBearingStatusInput(stats(false), "d", 1, 0f, 0f, 0f, true, false, mountCalibrated = true, airborne = true),
        ))
    }
}
