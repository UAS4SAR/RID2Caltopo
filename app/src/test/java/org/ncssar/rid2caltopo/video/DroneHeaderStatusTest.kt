package org.ncssar.rid2caltopo.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.video.surface.AolState
import org.ncssar.rid2caltopo.video.surface.MeasurementStatus

/** RC-44 header: five fixed fields, a five-second hold, then a steady em dash. */
class DroneHeaderStatusTest {
    private val t0 = 1_000_000L

    private fun header(
        ato: Double? = 6.0,
        agl: Double? = 9.0,
        aolFeet: Double? = -2.0,
        aolStatus: MeasurementStatus = if (aolFeet == null) MeasurementStatus.Unknown else MeasurementStatus.Available,
        range: Double? = 42.0,
        heading: Double? = 7.0,
        headingLabel: String = "HDG",
        positionStale: Boolean = false,
        atoStatus: MeasurementStatus = MeasurementStatus.Available,
        aglStatus: MeasurementStatus = MeasurementStatus.Available,
        now: Long = t0,
        key: String = "drone-a",
        hold: DroneHeaderHold,
    ) = droneHeaderStatusText(
        droneKey = key,
        atoFeet = ato,
        aglFeet = agl,
        aglStale = false,
        rangeFeet = range,
        headingDeg = heading,
        headingLabel = headingLabel,
        positionStale = positionStale,
        atoStatus = atoStatus,
        aglStatus = aglStatus,
        aol = AolState(feet = aolFeet, status = aolStatus),
        nowMsec = now,
        hold = hold,
    )

    @Test fun fiveFieldsStayInDrawnOrder() {
        val text = header(hold = DroneHeaderHold())
        var at = -1
        for (label in listOf("ATO:", "AGL:", "AOL:", "HDG:", "RNG:")) {
            val next = text.indexOf(label)
            assertTrue("$label in $text", next > at)
            at = next
        }
        assertFalse(text.contains("?"))
    }

    @Test fun headingSlotStaysBeforeRange() {
        val text = header(headingLabel = "CAM", heading = 91.0, hold = DroneHeaderHold())
        assertTrue(text.indexOf("CAM:") < text.indexOf("RNG:"))
        assertFalse(text.contains("HDG:"))
        assertFalse(text.contains("?"))
    }

    @Test fun holdThenDashThenRecovery() {
        val hold = DroneHeaderHold()
        val good = header(hold = hold, now = t0)
        assertTrue(good.contains("6'"))
        val started = header(
            ato = null, agl = null, aolFeet = null, range = null, heading = null,
            positionStale = true, now = t0, hold = hold,
        )
        assertEquals(good, started)
        val within = header(
            ato = null, agl = null, aolFeet = null, range = null, heading = null,
            positionStale = true, now = t0 + DRONE_HEADER_HOLD_MSEC, hold = hold,
        )
        assertEquals(good, within)
        assertFalse(within.contains("?"))
        val expired = header(
            ato = null, agl = null, aolFeet = null, range = null, heading = null,
            positionStale = true, now = t0 + DRONE_HEADER_HOLD_MSEC + 1, hold = hold,
        )
        assertTrue(expired.contains("\u2014"))
        assertFalse(expired.contains("6'"))
        assertFalse(expired.contains("?"))
        assertFalse(expired.contains("POS?"))
        val back = header(ato = 66.0, now = t0 + DRONE_HEADER_HOLD_MSEC + 1_000, hold = hold)
        assertTrue(back.contains("66'"))
        assertFalse(back.contains("\u2014"))
    }

    @Test fun fixedWidthsDoNotMoveLaterFields() {
        val narrow = header(ato = 6.0, agl = 9.0, aolFeet = -5.0, range = 42.0, heading = 7.0, hold = DroneHeaderHold())
        val wide = header(ato = 125.0, agl = 90.0, aolFeet = -25.0, range = 4200.0, heading = 273.0, hold = DroneHeaderHold())
        val hold = DroneHeaderHold()
        header(hold = hold, now = t0)
        header(ato = null, agl = null, aolFeet = null, range = null, heading = null, now = t0, hold = hold)
        val dashed = header(
            ato = null, agl = null, aolFeet = null, range = null, heading = null,
            now = t0 + DRONE_HEADER_HOLD_MSEC + 1, hold = hold,
        )
        for (label in listOf(" AGL:", " AOL:", " HDG:", " RNG:")) {
            assertEquals(label, narrow.indexOf(label), wide.indexOf(label))
            assertEquals(label, narrow.indexOf(label), dashed.indexOf(label))
        }
    }

    @Test fun dronesDoNotShareAHold() {
        val hold = DroneHeaderHold()
        header(key = "a", hold = hold, now = t0)
        val other = header(
            key = "b", ato = null, agl = null, aolFeet = null, range = null, heading = null,
            now = t0, hold = hold,
        )
        assertFalse(other.contains("6'"))
        assertTrue(other.contains("\u2014"))
    }

    @Test fun statusWordsNeverBecomeQuestionMarks() {
        val text = header(
            atoStatus = MeasurementStatus.CalibrationRequired,
            aglStatus = MeasurementStatus.Pending,
            agl = 12.0,
            aolFeet = null,
            aolStatus = MeasurementStatus.Pending,
            heading = null,
            range = null,
            hold = DroneHeaderHold(),
        )
        assertFalse(text.contains("?"))
        assertFalse(text.contains("CAL"))
        assertFalse(text.contains("Unk"))
        assertFalse(text.contains("--"))
        for (label in listOf("ATO:", "AGL:", "AOL:", "HDG:", "RNG:")) assertTrue(text.contains(label))
    }
}
