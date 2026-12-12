package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 474: imu_ok follows Drone Pod HEALTH, not a stale attitude sample. */
class BtrxRc474Test {
    private fun ready() = BtrxReadiness.Input(
        nowMs = 10_000L,
        deskReady = true,
        paired = true,
        pairedAgeMs = 60_000L,
        droneBuild = 0x0111,
        deskBuild = 0x010F,
        steerAgeS = 1f,
        steerImuOk = false,
        steerImuCal = true,
        mountCalibrated = true,
        yawAgeS = 1f,
        hasDesignator = true,
        liveStreams = 1,
        activeScanRequested = true,
        healthScanMode = BtrxScanMode.ACTIVE,
        scanAckedActive = true,
        deskLoraRssi = -80,
        deskLoraSnr = 8,
        bLinkAgeS = 1,
        droneHealthAgeS = 30f,
        healthImuOk = true,
        healthImuMissing = false,
    )

    private fun report(ageUnits: Int, attAge: Int, attOk: Boolean) = BtrxRc37Wire.SrcReport(
        1, 50_000L, if (attOk) BtrxRc37Wire.F_ATT_OK else 0, 0, 0, null, attAge, 0, 0, 0,
        listOf(BtrxRc37Wire.SrcRecord(7, -40, -42, ageUnits)),
    )

    private fun imu(input: BtrxReadiness.Input) =
        BtrxReadiness.evaluate(input).checks.first { it.id == BtrxReadiness.ID_IMU_OK }.result

    private fun imuLine(report: BtrxReadiness.Report, previous: BtrxReadiness.Report?): String {
        val lines = report.logTransitions(previous)
        val at = lines.indexOfFirst { it.startsWith("BBREADY check=imu_ok ") }
        assertTrue(at >= 0)
        assertTrue(lines[at + 1].startsWith("BBREADY imu_ok="))
        return lines[at + 1]
    }

    @Test fun staleAttitudeStillPassesWhenHealthSaysTheImuIsOk() {
        for (ageUnits in listOf(75, 100, 125)) {
            val sample = BtrxSteerSample.fromReport(report(ageUnits, attAge = 0, attOk = true), 7)
            assertFalse(sample.imuOk)
            assertEquals(ageUnits * 20L, sample.recAgeMs)
            assertEquals(-ageUnits * 20L, sample.attGapMs)
            val input = ready().copy(
                steerImuOk = sample.imuOk,
                recAgeMs = sample.recAgeMs,
                attGapMs = sample.attGapMs,
            )
            assertEquals(BtrxReadiness.RESULT_PASS, imu(input))
        }
        val none = BtrxSteerSample.fromReport(report(100, attAge = 0, attOk = true), 0)
        assertNull(none.recAgeMs)
        assertNull(none.attGapMs)
        val noAttitude = BtrxSteerSample.fromReport(report(100, attAge = 255, attOk = false), 7)
        assertEquals(2_000L, noAttitude.recAgeMs)
        assertNull(noAttitude.attGapMs)
    }

    @Test fun healthImuNotOkOrMissingFailsAndStaleHealthIsUnknown() {
        assertEquals(BtrxReadiness.RESULT_FAIL, imu(ready().copy(healthImuOk = false)))
        assertEquals(BtrxReadiness.RESULT_FAIL, imu(ready().copy(healthImuMissing = true)))
        assertEquals(BtrxReadiness.RESULT_UNKNOWN, imu(ready().copy(droneHealthAgeS = 151f, healthImuOk = false)))
        assertEquals(BtrxReadiness.RESULT_PASS, imu(ready().copy(droneHealthAgeS = 150f)))
        assertEquals(
            BtrxReadiness.RESULT_UNKNOWN,
            imu(ready().copy(pairedAgeMs = 1_000L, steerAgeS = null, healthImuOk = false)),
        )
    }

    @Test fun imuTextDoesNotMentionTheCableAndACableFaultLeavesImuPassing() {
        assertFalse(BtrxReadiness.TEXT_IMU_OK.contains("cable"))
        assertTrue(BtrxReadiness.TEXT_CABLE.contains("cable"))
        val cableOnly = BtrxReadiness.evaluate(ready().copy(podBMissing = true))
        assertEquals(BtrxReadiness.RESULT_PASS, cableOnly.checks.first { it.id == BtrxReadiness.ID_IMU_OK }.result)
        assertEquals(listOf(BtrxReadiness.ID_CABLE), cableOnly.fails.map { it.id })

        val both = BtrxReadiness.evaluate(ready().copy(healthImuOk = false, podBMissing = true))
        assertEquals(listOf(BtrxReadiness.ID_IMU_OK, BtrxReadiness.ID_CABLE), both.fails.map { it.id })
        assertFalse(both.fails.first { it.id == BtrxReadiness.ID_IMU_OK }.text.contains("cable"))
        assertTrue(both.fails.first { it.id == BtrxReadiness.ID_CABLE }.text.contains("cable"))
        assertEquals("BTRX: ${BtrxReadiness.SHORT_IMU_OK}", both.badge)
        val strip = BtrxRc33.FailStrip().update(both.fails, 0L).first!!
        assertEquals(listOf(BtrxReadiness.ID_IMU_OK, BtrxReadiness.ID_CABLE), strip.ids)
    }

    @Test fun imuOkLogIsChangeOnlyAndHasNoCoordinate() {
        val input = ready().copy(recAgeMs = 2_000L, attGapMs = -2_000L)
        val first = BtrxReadiness.evaluate(input)
        val line = imuLine(first, null)
        assertEquals(
            "BBREADY imu_ok=pass health_imu_ok=1 imu_missing=0 health_age_s=30 rec_age_ms=2000 att_gap_ms=-2000",
            line,
        )
        assertFalse(line.contains("."))
        assertFalse(line.contains(","))
        assertFalse(Regex("-?\\d+\\.\\d+").containsMatchIn(line))
        assertTrue(first.logTransitions(first).none { it.startsWith("BBREADY imu_ok=") })
        val aged = BtrxReadiness.evaluate(input.copy(recAgeMs = 2_200L, attGapMs = -2_200L))
        assertTrue(aged.logTransitions(first).none { it.startsWith("BBREADY imu_ok=") })
        val failed = BtrxReadiness.evaluate(input.copy(healthImuOk = false))
        assertEquals(
            "BBREADY imu_ok=fail health_imu_ok=0 imu_missing=0 health_age_s=30 rec_age_ms=2000 att_gap_ms=-2000",
            imuLine(failed, first),
        )
        assertTrue(failed.logTransitions(failed).none { it.startsWith("BBREADY imu_ok=") })
    }
}
