package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RC-39: ignoring chip, quiet-banner suppression, signals summary, frozen row order. */
class BtrxRc39Test {
    @Test fun chipText_ignoring_when_desk_drone_connected_and_ignored() {
        assertEquals(
            BtrxRc39Display.CHIP_IGNORING,
            BtrxRc39Display.chipText(true, true, true, "BTRX: no Drone Pod reports"),
        )
    }

    @Test fun chipText_fallback_when_any_condition_false() {
        val fallback = "BTRX ready"
        assertEquals(fallback, BtrxRc39Display.chipText(false, true, true, fallback))
        assertEquals(fallback, BtrxRc39Display.chipText(true, false, true, fallback))
        assertEquals(fallback, BtrxRc39Display.chipText(true, true, false, fallback))
    }

    @Test fun suppressQuietBanner_only_in_ignoring_state() {
        assertTrue(BtrxRc39Display.suppressQuietBanner(true, true, true))
        assertFalse(BtrxRc39Display.suppressQuietBanner(false, true, true))
        assertFalse(BtrxRc39Display.suppressQuietBanner(true, false, true))
        assertFalse(BtrxRc39Display.suppressQuietBanner(true, true, false))
    }

    @Test fun quietReason_and_readiness_text_suppressed_when_ignoring() {
        val hidden = BtrxQuietReason.reason(
            nowMs = 20_000L, watchedLastMs = 0L, lastPodFrameMs = null, lastOtherHeardMs = null,
            othersIgnored = false, healthAdvSum = null, healthAgeMs = null, newSince = 0,
            deskConnected = true, droneConnected = true, reportsIgnored = true,
        )
        assertNull(hidden)
        val shown = BtrxQuietReason.reason(
            nowMs = 20_000L, watchedLastMs = 0L, lastPodFrameMs = null, lastOtherHeardMs = null,
            othersIgnored = false, healthAdvSum = null, healthAgeMs = null, newSince = 0,
        )
        assertEquals("No reports from the Drone Pod for 0:20 (radio link)", shown)
        assertNull(BtrxRc34.priorityQuiet(shown, deskConnected = true, droneConnected = true, reportsIgnored = true))
        assertEquals(shown, BtrxRc34.priorityQuiet(shown))

        val ignored = linkInput(steerAgeS = null, reportsIgnored = true)
        val report = BtrxReadiness.evaluate(ignored)
        assertTrue(report.fails.any { it.id == BtrxReadiness.ID_LINK && it.text == BtrxReadiness.TEXT_LINK_YET })
        assertTrue(report.bannerBody == null || !report.bannerBody!!.contains("No reports from the Drone Pod"))
        val aged = BtrxReadiness.evaluate(linkInput(steerAgeS = 20f, reportsIgnored = true))
        assertTrue(aged.fails.any { it.id == BtrxReadiness.ID_LINK && it.text.startsWith("No reports from the Drone Pod for ") })
        assertTrue(aged.bannerBody == null || !aged.bannerBody!!.contains("No reports from the Drone Pod"))

        val visible = BtrxReadiness.evaluate(linkInput(steerAgeS = null, reportsIgnored = false))
        assertTrue(visible.bannerBody!!.contains(BtrxReadiness.TEXT_LINK_YET))
    }

    @Test fun signalsSummary_text() {
        assertEquals("Mute", BtrxRc39Display.MUTE)
        assertEquals("Signals: active 3, muted 2", BtrxRc39Display.signalsSummary(3, 2))
        assertEquals("Signals: active 0, muted 0", BtrxRc39Display.signalsSummary(0, 0))
        assertFalse(BtrxRc39Display.signalsSummary(3, 2).contains("saved"))
        assertFalse(BtrxRc39Display.signalsSummary(3, 2).contains("ignored"))
    }

    @Test fun frozenOrder_keeps_existing_order_and_appends_new() {
        assertEquals(listOf(1L, 3L, 4L), BtrxRc39Display.frozenOrder(listOf(1L, 2L, 3L), listOf(3L, 1L, 4L)))
    }

    @Test fun frozenOrder_drops_vanished_ids() {
        assertEquals(listOf(2L), BtrxRc39Display.frozenOrder(listOf(1L, 2L, 3L), listOf(2L)))
    }

    @Test fun frozenOrder_resort_on_reopen() {
        assertEquals(listOf(3L, 1L, 2L), BtrxRc39Display.frozenOrder(emptyList(), listOf(3L, 1L, 2L)))
    }

    @Test fun defaults_declutter_flags_off_focus_trail_on() {
        assertFalse(BtrxRc39Display.showAlertStack)
        assertFalse(BtrxRc39Display.showBearingRays)
        assertFalse(BtrxRc39Display.showStrongestHere)
        assertFalse(BtrxRc39Display.showNotamWhileBtrx)
        assertTrue(BtrxRc39Display.showFocusTrail)
        assertTrue(BtrxRc39Display.focusTrailDrawn(7L, 2))
        assertFalse(BtrxRc39Display.strongestHereDrawn())
    }

    private fun linkInput(steerAgeS: Float?, reportsIgnored: Boolean) = BtrxReadiness.Input(
        nowMs = 20_000L,
        deskReady = true,
        paired = true,
        pairedAgeMs = 10_000L,
        deskConnected = true,
        droneConnected = true,
        reportsIgnored = reportsIgnored,
        steerAgeS = steerAgeS,
    )
}
