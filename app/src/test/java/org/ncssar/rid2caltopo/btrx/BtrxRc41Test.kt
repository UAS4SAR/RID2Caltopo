package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RC-41: focused strength trail, quiet suffix on the reports line, BBCOUNT throttle. */
class BtrxRc41Test {
    @Test fun focusTrail_drawn_when_focused_with_points_and_star_stays_off() {
        assertTrue(BtrxRc39Display.showFocusTrail)
        assertFalse(BtrxRc39Display.showStrongestHere)
        assertTrue(BtrxRc39Display.focusTrailDrawn(focusKey = 7L, trailCount = 4))
        assertFalse(BtrxRc39Display.focusTrailDrawn(focusKey = 0L, trailCount = 4))
        assertFalse(BtrxRc39Display.focusTrailDrawn(focusKey = 7L, trailCount = 0))
        assertFalse(BtrxRc39Display.strongestHereDrawn())
        val previous = BtrxRc39Display.showFocusTrail
        BtrxRc39Display.showFocusTrail = false
        try {
            assertFalse(BtrxRc39Display.focusTrailDrawn(focusKey = 7L, trailCount = 4))
        } finally {
            BtrxRc39Display.showFocusTrail = previous
        }
    }

    @Test fun reportsLine_suffix_only_after_quiet_window() {
        val now = 30_000_000L
        assertEquals("4 reports", BtrxRc35.reportsLine(4, now, now - 9_000_000L))
        assertEquals("4 reports", BtrxRc35.reportsLine(4, now, now - 10_000_000L))
        assertEquals("4 reports · last heard 0:11 ago", BtrxRc35.reportsLine(4, now, now - 11_000_000L))
        val lines = BtrxRc35.ellipseLines("Samsung", BtrxRc35.Trend.STEADY, -92, 4, now, now - 11_000_000L)
        assertEquals("4 reports · last heard 0:11 ago", lines[2])
        assertEquals("4 reports", BtrxRc35.ellipseLines("Samsung", BtrxRc35.Trend.STEADY, -92, 4, now, now - 10_000_000L)[2])
    }

    @Test fun countLine_throttled_to_once_per_five_seconds() {
        assertEquals("BBCOUNT src=40516 in=14 used=9 win=6 heard_age_s=39", BtrxRc41.countLine(40516, 14, 9, 6, 39))
        assertTrue(BtrxRc41.countLogged(focused = true, labelShown = false))
        assertTrue(BtrxRc41.countLogged(focused = false, labelShown = true))
        assertFalse(BtrxRc41.countLogged(focused = false, labelShown = false))
        val throttle = BtrxRc41.CountThrottle()
        assertTrue(throttle.allow(7L, 1_000L))
        assertFalse(throttle.allow(7L, 5_999L))
        assertTrue(throttle.allow(7L, 6_000L))
        assertTrue(throttle.allow(8L, 1_000L))
    }
}
