package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 492: Mute and Focus are toggles, and a muted source stays in every list. */
class BtrxMuteFocusToggleTest {
    private fun src(key: Long, flags: Int = 0, rssi: Int = -60) = BtrxBearingSource(
        index = 0, key = key, shortId = "S$key", provisional = false, devClass = 1, rgb = 0x2196F3, flags = flags,
        firstHeardUs = 0L, lastHeardUs = 1_000_000L, reportsIn = 10, reportsUsed = 10, reportsInWindow = 10, peakAlpha = 0.5f,
        estimate = null, latestRay = null, lastRssiDbm = rssi,
    )

    @Test fun labelsAreToggles() {
        assertEquals("Mute", BtrxBearingText.MUTE_ROW)
        assertEquals("Unmute", BtrxBearingText.UNMUTE)
        assertEquals("Focus", BtrxRc39Display.FOCUS)
        assertEquals("Unfocus", BtrxRc39Display.UNFOCUS)
    }

    @Test fun focusMatchesOnlyTheFocusedSource() {
        val a = src(1L)
        assertTrue(BtrxBearingView.keyFocused(a, 1L))
        assertFalse(BtrxBearingView.keyFocused(a, 2L))
        assertFalse(BtrxBearingView.keyFocused(a, 0L))
    }

    @Test fun mutedSourcesStayInRecentAndNearby() {
        val now = 1_000_000L
        val muted = src(1L, BtrxBearingNative.SRC_MUTED, -40)
        val plain = src(2L, 0, -70)
        assertTrue(muted.muted)
        assertEquals(setOf(1L, 2L), BtrxRecentSources.list(listOf(muted, plain), now).map { it.key }.toSet())
        assertEquals(listOf(1L, 2L), BtrxRc33.rankSignals(listOf(muted, plain), now, emptySet()).map { it.key })
    }

    @Test fun mutedSourceIsNotDrawn() {
        val muted = src(1L, BtrxBearingNative.SRC_MUTED)
        assertEquals(BtrxBearingDrawMode.HIDDEN, BtrxBearingView.drawMode(muted, 0L, false, false))
    }
}
