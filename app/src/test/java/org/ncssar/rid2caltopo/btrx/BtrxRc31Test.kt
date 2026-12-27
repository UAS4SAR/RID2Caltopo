package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RC-31: pre-flight readiness evaluator, badge overlay, and map-banner dismiss. */
class BtrxRc31Test {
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
        compassSaved = true,
        compassTrusted = true,
        repeatPartA = false,
        hasBno055 = false,
        yawAgeS = 1f,
        hasDesignator = true,
        liveStreams = 1,
        activeScanRequested = true,
        scanWarning = null,
        healthScanMode = BtrxScanMode.ACTIVE,
        scanAckedActive = true,
        muteWarnings = emptyList(),
        deskLoraRssi = -80,
        deskLoraSnr = 8,
        podBMissing = false,
        bLinkAgeS = 1,
        clockUnsynced = false,
        droneHealthAgeS = 5f,
        healthImuOk = true,
        healthImuMissing = false,
    )

    private fun fail(input: BtrxReadiness.Input, id: String): BtrxReadiness.Item {
        val report = BtrxReadiness.evaluate(input)
        val hits = report.fails.filter { it.id == id }
        assertEquals("expected one $id fail in ${report.fails.map { it.id }}, badge ${report.badge}", 1, hits.size)
        return hits.single()
    }

    @Test
    fun readyWhenThePodLinkImuHeadingAndScanAreGood() {
        val report = BtrxReadiness.evaluate(ready())
        assertTrue(report.ready)
        assertEquals(BtrxReadiness.BADGE_READY, report.badge)
        assertTrue(report.fails.isEmpty())
        assertTrue(report.advisories.isEmpty())
        assertNull(report.bannerTitle)
        assertNull(report.bannerBody)
    }

    @Test
    fun eachFailIdHasItsExactText() {
        val desk = fail(ready().copy(deskReady = false, paired = false), BtrxReadiness.ID_DESK_LINK)
        assertEquals(BtrxReadiness.SHORT_DESK, desk.short)
        assertEquals(BtrxReadiness.TEXT_DESK, desk.text)
        val deskReport = BtrxReadiness.evaluate(ready().copy(deskReady = false, paired = false, yawAgeS = null))
        assertFalse(deskReport.fails.any { it.id == BtrxReadiness.ID_POD_PAIR || it.id == BtrxReadiness.ID_HEADING })

        val pod = fail(ready().copy(paired = false), BtrxReadiness.ID_POD_PAIR)
        assertEquals(BtrxReadiness.SHORT_POD, pod.short)
        assertEquals(BtrxReadiness.TEXT_POD, pod.text)
        assertFalse(BtrxReadiness.evaluate(ready().copy(paired = false, steerImuCal = false)).fails.any { it.id == BtrxReadiness.ID_IMU_MOUNT })

        val fw = fail(ready().copy(droneBuild = 0x0101, steerImuCal = false, mountCalibrated = null), BtrxReadiness.ID_FIRMWARE)
        assertEquals(BtrxReadiness.SHORT_POD_FIRMWARE, fw.short)
        assertEquals(
            "Drone Pod firmware too old (build 0x0101). This app needs build 0x0111 or later.",
            fw.text,
        )
        assertFalse(BtrxReadiness.evaluate(ready().copy(droneBuild = 0x0101, steerImuCal = false, mountCalibrated = null)).fails.any { it.id == BtrxReadiness.ID_IMU_MOUNT })

        val deskFw = fail(ready().copy(deskBuild = 0x00FF), BtrxReadiness.ID_DESK_FIRMWARE)
        assertEquals(BtrxReadiness.SHORT_DESK_FIRMWARE, deskFw.short)
        assertEquals(
            "Desk Pod firmware 0x00ff is older than this app supports. Update the Desk Pod to 0x0100 or later.",
            deskFw.text,
        )

        val imu = fail(ready().copy(healthImuOk = false), BtrxReadiness.ID_IMU_OK)
        assertEquals(BtrxReadiness.SHORT_IMU_OK, imu.short)
        assertEquals(BtrxReadiness.TEXT_IMU_OK, imu.text)
        assertEquals(BtrxReadiness.TEXT_IMU_OK, fail(ready().copy(healthImuOk = false, healthImuMissing = true), BtrxReadiness.ID_IMU_OK).text)

        val mount = fail(ready().copy(mountCalibrated = false), BtrxReadiness.ID_IMU_MOUNT)
        assertEquals(BtrxReadiness.SHORT_IMU_MOUNT, mount.short)
        assertEquals(BtrxReadiness.TEXT_IMU_MOUNT, mount.text)

        val roll = fail(ready().copy(rollDistrusted = true), BtrxReadiness.ID_IMU_ROLL)
        assertEquals(BtrxReadiness.SHORT_ROLL, roll.short)
        assertEquals(BtrxReadiness.TEXT_ROLL_GROUND, roll.text)

        val noVideo = fail(ready().copy(yawAgeS = null, liveStreams = 0, hasDesignator = false), BtrxReadiness.ID_HEADING)
        assertEquals(BtrxReadiness.SHORT_HEADING, noVideo.short)
        assertEquals(BtrxReadiness.TEXT_HEADING_NO_VIDEO, noVideo.text)
        val noDesignator = fail(ready().copy(yawAgeS = null, liveStreams = 1, hasDesignator = false), BtrxReadiness.ID_HEADING)
        assertEquals(BtrxReadiness.TEXT_HEADING_NO_DESIGNATOR, noDesignator.text)
        val noYaw = fail(ready().copy(yawAgeS = 4f, liveStreams = 1, hasDesignator = true), BtrxReadiness.ID_HEADING)
        assertEquals(BtrxReadiness.TEXT_HEADING_NO_YAW, noYaw.text)

        val noAck = fail(ready().copy(scanWarning = BtrxScan.WARN_NO_ACK), BtrxReadiness.ID_SCAN)
        assertEquals(BtrxReadiness.SHORT_SCAN_NO_ACK, noAck.short)
        assertEquals(BtrxReadiness.TEXT_SCAN_NO_ACK, noAck.text)
        val refused = fail(ready().copy(scanWarning = BtrxScan.WARN_REFUSED), BtrxReadiness.ID_SCAN)
        assertEquals(BtrxReadiness.SHORT_SCAN_REFUSED, refused.short)
        assertEquals(BtrxReadiness.TEXT_SCAN_REFUSED, refused.text)
        val off = fail(ready().copy(scanWarning = BtrxScan.WARN_MISMATCH_PASSIVE), BtrxReadiness.ID_SCAN)
        assertEquals(BtrxReadiness.SHORT_SCAN_OFF, off.short)
        assertEquals(BtrxReadiness.TEXT_SCAN_OFF, off.text)
        val mismatch = fail(ready().copy(activeScanRequested = false, scanWarning = BtrxScan.WARN_MISMATCH_ACTIVE, healthScanMode = BtrxScanMode.ACTIVE), BtrxReadiness.ID_SCAN)
        assertEquals(BtrxReadiness.SHORT_SCAN_MISMATCH, mismatch.short)
        assertEquals(BtrxReadiness.TEXT_SCAN_MISMATCH, mismatch.text)

        val muteText = "Drone Pod did not take the mute for Phone."
        val mute = BtrxReadiness.evaluate(ready().copy(muteWarnings = listOf(muteText)))
        assertTrue(mute.fails.none { it.id == BtrxReadiness.ID_MUTES })
        val two = BtrxReadiness.evaluate(ready().copy(muteWarnings = listOf(muteText, "Drone Pod reports no mutes; the app is still muting 2 source(s).")))
        assertTrue(two.fails.none { it.id == BtrxReadiness.ID_MUTES })

        val yet = fail(ready().copy(steerAgeS = null, pairedAgeMs = 4_000L, steerImuOk = null, steerImuCal = null), BtrxReadiness.ID_LINK)
        assertEquals(BtrxReadiness.SHORT_LINK, yet.short)
        assertEquals(BtrxReadiness.TEXT_LINK_YET, yet.text)
        val aged = fail(ready().copy(steerAgeS = 15f), BtrxReadiness.ID_LINK)
        assertEquals("No reports from the Drone Pod for 15 s. Check that the Drone Pod is on, in range of the Desk Pod, and paired.", aged.text)

        val weak = fail(ready().copy(deskLoraRssi = -110), BtrxReadiness.ID_LINK_WEAK)
        assertEquals(BtrxReadiness.SHORT_LINK_WEAK, weak.short)
        assertEquals("The radio link to the Drone Pod is weak (RSSI -110 dBm). Stay closer, or check the antennas, before relying on detections.", weak.text)
        assertEquals(BtrxReadiness.ID_LINK_WEAK, fail(ready().copy(deskLoraSnr = 0), BtrxReadiness.ID_LINK_WEAK).id)
        assertTrue(BtrxReadiness.evaluate(ready().copy(deskLoraRssi = 0, deskLoraSnr = -5)).ready)

        val cable = fail(ready().copy(podBMissing = true), BtrxReadiness.ID_CABLE)
        assertEquals(BtrxReadiness.SHORT_CABLE, cable.short)
        assertEquals(BtrxReadiness.TEXT_CABLE, cable.text)
        assertEquals(BtrxReadiness.TEXT_CABLE, fail(ready().copy(bLinkAgeS = 11), BtrxReadiness.ID_CABLE).text)

        val clock = fail(ready().copy(clockUnsynced = true), BtrxReadiness.ID_CLOCK)
        assertEquals(BtrxReadiness.SHORT_CLOCK, clock.short)
        assertEquals(BtrxReadiness.TEXT_CLOCK, clock.text)

        val compass = fail(ready().copy(hasBno055 = true, compassSaved = false, compassTrusted = true), BtrxReadiness.ID_IMU_COMPASS)
        assertEquals(BtrxReadiness.SHORT_COMPASS, compass.short)
        assertEquals(BtrxReadiness.TEXT_COMPASS, compass.text)
        assertFalse(BtrxReadiness.evaluate(ready().copy(hasBno055 = false, compassSaved = false, compassTrusted = false)).fails.any { it.id == BtrxReadiness.ID_IMU_COMPASS })
        assertFalse(BtrxReadiness.evaluate(ready().copy(hasBno055 = true, mountCalibrated = false, compassSaved = false)).fails.any { it.id == BtrxReadiness.ID_IMU_COMPASS })
    }

    @Test
    fun firmwareAdvisoryDoesNotBlockReadyAndCurrentBuildHasNoFirmwareItem() {
        val mid = BtrxReadiness.evaluate(ready().copy(droneBuild = 0x0102))
        assertFalse(mid.ready)
        assertEquals(BtrxReadiness.SHORT_POD_FIRMWARE, mid.fails.single { it.id == BtrxReadiness.ID_FIRMWARE }.short)
        val older = BtrxReadiness.evaluate(ready().copy(droneBuild = 0x010E))
        assertFalse(older.ready)
        assertEquals(
            "Drone Pod firmware too old (build 0x010E). This app needs build 0x0111 or later.",
            older.fails.single { it.id == BtrxReadiness.ID_FIRMWARE }.text,
        )
        val current = BtrxReadiness.evaluate(ready().copy(droneBuild = 0x0111))
        assertTrue(current.fails.none { it.id == BtrxReadiness.ID_FIRMWARE || it.id == BtrxReadiness.ID_FIRMWARE_OLD })
        assertTrue(current.advisories.none { it.id == BtrxReadiness.ID_FIRMWARE || it.id == BtrxReadiness.ID_FIRMWARE_OLD })
    }

    @Test
    fun repeatMountCalIsAnAdvisoryWhenTheMountIsOtherwiseCalibrated() {
        val report = BtrxReadiness.evaluate(ready().copy(repeatPartA = true))
        assertTrue(report.ready)
        assertEquals(BtrxReadiness.TEXT_IMU_REMOUNT, report.advisories.single().text)
        assertEquals(BtrxReadiness.SHORT_IMU_REMOUNT, report.advisories.single().short)
    }

    @Test
    fun graceHidesImuAndLinkUntilSteerIsLate() {
        val early = ready().copy(
            pairedAgeMs = 2_000L,
            steerAgeS = null,
            steerImuOk = null,
            steerImuCal = null,
            mountCalibrated = null,
            healthImuOk = null,
            droneHealthAgeS = null,
            bLinkAgeS = null,
        )
        val atTwo = BtrxReadiness.evaluate(early)
        assertTrue(atTwo.fails.none { it.id == BtrxReadiness.ID_IMU_OK || it.id == BtrxReadiness.ID_IMU_MOUNT || it.id == BtrxReadiness.ID_LINK })
        val atFour = BtrxReadiness.evaluate(early.copy(pairedAgeMs = 4_000L))
        assertEquals(BtrxReadiness.TEXT_LINK_YET, fail(early.copy(pairedAgeMs = 4_000L), BtrxReadiness.ID_LINK).text)
        assertTrue(atFour.fails.none { it.id == BtrxReadiness.ID_IMU_OK || it.id == BtrxReadiness.ID_IMU_MOUNT })
    }

    @Test
    fun missingDroneHealthWithFreshSteerBit6ClearFailsMount() {
        val report = BtrxReadiness.evaluate(
            ready().copy(
                droneBuild = null,
                mountCalibrated = null,
                steerImuCal = false,
                healthImuOk = null,
                droneHealthAgeS = null,
                bLinkAgeS = null,
                hasBno055 = false,
            ),
        )
        assertEquals(listOf(BtrxReadiness.ID_IMU_MOUNT), report.fails.map { it.id }.distinct())
        assertEquals(BtrxReadiness.TEXT_IMU_MOUNT, report.fails.single().text)
        assertEquals("BTRX: ${BtrxReadiness.SHORT_IMU_MOUNT}", report.badge)
        assertFalse(report.ready)
    }

    @Test
    fun scanStillWaitingForTheFirstAckIsNotAFail() {
        val report = BtrxReadiness.evaluate(
            ready().copy(
                scanAckedActive = null,
                scanAwaitingAck = true,
                scanWarning = null,
                healthScanMode = BtrxScanMode.PASSIVE,
            ),
        )
        assertTrue(report.ready)
        assertTrue(report.fails.none { it.id == BtrxReadiness.ID_SCAN })
    }

    @Test
    fun dismissHidesASubsetShowsANewIdAndClearsWhenReadyOrTheIdReturns() {
        val mount = BtrxReadiness.evaluate(ready().copy(mountCalibrated = false, steerImuCal = false))
        val mountIds = mount.fails.map { it.id }.toSet()
        assertEquals(setOf(BtrxReadiness.ID_IMU_MOUNT), mountIds)
        assertTrue(BtrxReadiness.bannerVisible(mount, emptySet()))
        assertFalse(BtrxReadiness.bannerVisible(mount, mountIds))

        val both = BtrxReadiness.evaluate(ready().copy(mountCalibrated = false, steerImuCal = false, steerAgeS = 20f))
        assertTrue(BtrxReadiness.bannerVisible(both, mountIds))

        var state = BtrxReadiness.DismissState(dismissed = both.fails.map { it.id }.toSet(), previousIds = both.fails.map { it.id }.toSet())
        val onlyLink = BtrxReadiness.evaluate(ready().copy(steerAgeS = 20f))
        state = BtrxReadiness.advanceDismiss(state, onlyLink)
        assertFalse(BtrxReadiness.bannerVisible(onlyLink, state.dismissed))
        state = BtrxReadiness.advanceDismiss(state, both)
        assertTrue(BtrxReadiness.bannerVisible(both, state.dismissed))

        val cleared = BtrxReadiness.advanceDismiss(state, BtrxReadiness.evaluate(ready()))
        assertTrue(cleared.dismissed.isEmpty())
        assertFalse(BtrxReadiness.bannerVisible(BtrxReadiness.evaluate(ready()), cleared.dismissed))
        assertTrue(BtrxReadiness.bannerVisible(mount, cleared.dismissed))
    }

    @Test
    fun chipKeepsHiddenAndConnectingAndOverlaysActive() {
        val readyReport = BtrxReadiness.evaluate(ready())
        val mountReport = BtrxReadiness.evaluate(ready().copy(mountCalibrated = false))
        assertNull(BtrxReadiness.chip(null, readyReport))
        val connecting = BtrxMapStatus.Status(BtrxMapStatus.INACTIVE_PREFIX + BtrxMapStatus.CONNECTING, active = false)
        assertEquals(connecting, BtrxReadiness.chip(connecting, mountReport))
        val active = BtrxMapStatus.Status(BtrxMapStatus.ACTIVE, active = true)
        val readyChip = BtrxReadiness.chip(active, readyReport)!!
        assertEquals(BtrxReadiness.BADGE_READY, readyChip.text)
        assertTrue(readyChip.active)
        assertFalse(readyChip.warning)
        val failChip = BtrxReadiness.chip(active, mountReport)!!
        assertEquals("BTRX: ${BtrxReadiness.SHORT_IMU_MOUNT}", failChip.text)
        assertTrue(failChip.active)
        assertTrue(failChip.warning)
        val restart = BtrxMapStatus.Status(BtrxMapStatus.ACTIVE_PREFIX + "Desk Pod restarted (power-on)", active = true, warning = true)
        assertEquals(restart, BtrxReadiness.chip(restart, readyReport))
        assertEquals("BTRX: ${BtrxReadiness.SHORT_IMU_MOUNT}", BtrxReadiness.chip(restart, mountReport)!!.text)
    }

    @Test
    fun rollWarningMatchesTheImuRollText() {
        assertEquals(BtrxReadiness.IMU_ROLL_TEXT, BtrxDirectionCue.ROLL_WARNING)
        assertEquals(BtrxReadiness.IMU_ROLL_TEXT, BtrxDirectionCue.rollWarning(null, false))
        assertEquals(BtrxReadiness.IMU_ROLL_TEXT, BtrxDirectionCue.rollWarning(false, true))
        assertEquals(BtrxReadiness.TEXT_ROLL_GROUND, BtrxDirectionCue.rollWarning(true, false))
        assertEquals(BtrxReadiness.TEXT_ROLL_FLIGHT, BtrxDirectionCue.rollWarning(true, true))
    }

    @Test
    fun logsOnlyWhenACheckOrReadyChanges() {
        val first = BtrxReadiness.evaluate(BtrxReadiness.Input())
        val lines = first.logTransitions(null)
        assertTrue(lines.contains("BBREADY check=desk_link result=fail text=${BtrxReadiness.TEXT_DESK}"))
        assertTrue(lines.contains("BBREADY check=pod_pair result=unknown text=-"))
        assertEquals("BBREADY ready=0 fails=desk_link", lines.last())
        assertTrue(first.logTransitions(first).isEmpty())
        val readyLines = BtrxReadiness.evaluate(ready()).logTransitions(first)
        assertTrue(readyLines.contains("BBREADY check=imu_mount result=pass text=-"))
        assertEquals("BBREADY ready=1 fails=-", readyLines.last())
    }

    @Test
    fun stoppedPodWithNoReportsLeadsWithLinkNotActiveScanOff() {
        val report = BtrxReadiness.evaluate(
            ready().copy(
                steerAgeS = 500f,
                healthScanMode = BtrxScanMode.NOT_SCANNING,
                activeScanRequested = true,
                scanAckedActive = true,
                droneHealthAgeS = 5f,
            )
        )
        assertTrue(report.fails.none { it.id == BtrxReadiness.ID_SCAN })
        assertEquals("BTRX: ${BtrxReadiness.SHORT_LINK}", report.badge)
    }

    @Test
    fun staleHealthDoesNotEmitActiveScanOff() {
        val report = BtrxReadiness.evaluate(
            ready().copy(
                healthScanMode = BtrxScanMode.PASSIVE,
                activeScanRequested = true,
                scanAckedActive = true,
                droneHealthAgeS = BtrxReadiness.HEALTH_STALE_S + 10f,
            )
        )
        assertTrue(report.fails.none { it.id == BtrxReadiness.ID_SCAN })
    }
}
