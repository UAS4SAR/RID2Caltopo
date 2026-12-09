package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Firmware 0x0113 clears ATT_OK after 1 s. The last good roll and pitch stay in use for 3 s. */
class BtrxAttitudeHoldTest {
    @Test fun holdInsideThreeSecondsAndDistrustAfter() {
        val hold = BtrxAttitudeHold()
        val good = report(tMs = 10_000, attOk = true, roll = 100, pitch = -16, attAge = 1)
        val fresh = BtrxSteerSample.fromReport(good, 1, hold, arrivalMs = 5_000)
        assertEquals(9_980L, hold.attitudeMs)
        assertEquals(5_000L, hold.arrivalMs)
        assertTrue(fresh.imuOk)
        assertTrue(fresh.gated)
        assertEquals(100, fresh.rollX2)
        assertEquals(-16, fresh.pitchX2)

        // Wire angles are zero and ATT_OK is clear. 2 s after the good sample: still trusted.
        val inside = report(tMs = 12_000, attOk = false, roll = 0, pitch = 0, attAge = 255)
        val held = BtrxSteerSample.fromReport(inside, 1, hold, arrivalMs = 7_000)
        assertEquals(9_980L, hold.attitudeMs)
        assertEquals(5_000L, hold.arrivalMs)
        assertTrue(held.imuOk)
        assertTrue(held.gated)
        assertEquals(100, held.rollX2)
        assertEquals(-16, held.pitchX2)

        // 4 s after the good sample: same angles, untrusted. imuOk false is the engine's signal.
        val after = report(tMs = 14_000, attOk = false, roll = 0, pitch = 0, attAge = 255)
        val stale = BtrxSteerSample.fromReport(after, 1, hold, arrivalMs = 9_000)
        assertEquals(9_980L, hold.attitudeMs)
        assertEquals(5_000L, hold.arrivalMs)
        assertFalse(stale.imuOk)
        assertFalse(stale.gated)
        assertEquals(100, stale.rollX2)
        assertEquals(-16, stale.pitchX2)
    }

    private fun report(tMs: Long, attOk: Boolean, roll: Int, pitch: Int, attAge: Int) = BtrxRc37Wire.SrcReport(
        1, tMs, if (attOk) BtrxRc37Wire.F_ATT_OK else 0, roll, pitch, null, attAge, 0, 0, 0,
        listOf(BtrxRc37Wire.SrcRecord(1, -60, -62, 1)),
    )
}
