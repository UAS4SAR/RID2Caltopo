package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RC-40: frozen signals order, eligible ignored count, saved-row matching, label hits. */
class BtrxRc40Test {
    @Test fun order_merge_appends_new_at_end() {
        val order = BtrxRc39Display.SignalsOrder(listOf(1L, 2L))
        assertEquals(listOf(1L, 2L), order.merge(listOf(2L, 1L, 4L)).keys)
        assertEquals(1, order.heldNew(listOf(2L, 1L, 4L)))
    }

    @Test fun order_merge_keeps_aged_out_in_place() {
        val order = BtrxRc39Display.SignalsOrder(listOf(1L, 2L, 3L))
        assertEquals(listOf(1L, 3L), order.merge(listOf(1L, 3L)).keys)
        assertTrue(BtrxRc39Display.rowStale(2L, setOf(1L, 3L), 0L))
        assertTrue(BtrxRc39Display.rowStale(1L, setOf(1L, 3L), BtrxRc34.LIVE_MS + 1))
        assertFalse(BtrxRc39Display.rowStale(1L, setOf(1L, 3L), BtrxRc34.LIVE_MS))
    }

    @Test fun order_no_resort_until_refresh() {
        val order = BtrxRc39Display.SignalsOrder(listOf(1L, 2L))
        val louderFirst = listOf(2L, 1L)
        assertEquals(listOf(1L, 2L), order.merge(louderFirst).keys)
    }

    @Test fun order_refresh_resorts_to_rankSignals() {
        val now = 100_000_000L
        val quiet = src(1, rssi = -80, last = now)
        val loud = src(2, rssi = -40, last = now)
        val ranked = BtrxRc33.rankSignals(listOf(quiet, loud), now).map { it.key }
        assertEquals(listOf(2L, 1L), ranked)
        val order = BtrxRc39Display.SignalsOrder(listOf(1L, 2L))
        assertEquals(listOf(1L, 2L), order.merge(ranked).keys)
        assertEquals(ranked, order.refresh(ranked).keys)
    }

    @Test fun ignored_count_eligible_only() {
        val now = 200_000_000L
        val live = src(1, rssi = -40, last = now)
        val ignored = src(2, rssi = -40, last = now, flags = BtrxBearingNative.SRC_IGNORED)
        val hidden = src(3, rssi = -40, last = now)
        val old = src(4, rssi = -20, last = now - 130_000_000L, flags = BtrxBearingNative.SRC_IGNORED)
        val superseded = src(5, rssi = -20, last = now, flags = BtrxBearingNative.SRC_IGNORED)
            .copy(linkState = BtrxIdentText.LINK_SUPERSEDED)
        assertEquals(
            2,
            BtrxRc39Display.ignoredCount(listOf(live, ignored, hidden, old, superseded), setOf(3L), now),
        )
    }

    @Test fun hidden_keys_and_counts_ignore_a_dismiss_set() {
        val now = 200_000_000L
        val kept = src(1, rssi = -40, last = now)
        val wouldDismiss = src(2, rssi = -50, last = now)
        val sources = listOf(kept, wouldDismiss)
        val dismissed = setOf(wouldDismiss.key)
        val hiddenKeys = emptySet<Long>()
        assertTrue(dismissed.none { it in hiddenKeys })
        val ranked = BtrxRc33.rankSignals(sources, now, hiddenKeys)
        assertEquals(listOf(1L, 2L), ranked.map { it.key })
        assertEquals(0, BtrxRc39Display.ignoredCount(sources, hiddenKeys, now))
        assertEquals("Nearby signals (2)", BtrxRc33.nearbyTitle(ranked.size))
        assertEquals(
            "Signals: active 2, muted 0",
            BtrxRc39Display.signalsSummary(ranked.size, BtrxRc39Display.ignoredCount(sources, hiddenKeys, now)),
        )
    }

    @Test fun summary_omits_saved_suffix() {
        assertEquals("Signals: active 3, muted 2", BtrxRc39Display.signalsSummary(3, 2))
        assertEquals("Signals: active 0, muted 0", BtrxRc39Display.signalsSummary(0, 0))
        assertFalse(BtrxRc39Display.signalsSummary(3, 2).contains("saved"))
    }

    @Test fun row_match_requires_src() {
        val row = BtrxRc33.RowIgnore(12, 4)
        assertTrue(row.matches(12, 4))
        assertFalse(row.matches(12, 5))
        assertFalse(row.matches(99, 4))
    }

    @Test fun row_match_logical_only_row_never_matches() {
        val row = BtrxRc33.RowIgnore(0, 9)
        assertFalse(row.matches(1, 9))
        assertFalse(row.matches(0, 9))
        assertEquals("logical:9", row.encode())
    }

    @Test fun muted_source_is_hidden_by_drawMode() {
        val muted = src(1, rssi = -40, last = 0L, flags = BtrxBearingNative.SRC_MUTED)
        assertEquals(BtrxBearingDrawMode.HIDDEN, BtrxBearingView.drawMode(muted, 0L, false, false))
    }

    @Test fun labelHitAt_returns_key_inside_box() {
        val hits = BtrxRc39Display.LabelHits()
        hits.add(1L, 0f, 0f, 10f, 10f)
        hits.add(2L, 5f, 5f, 15f, 15f)
        assertEquals(2L, hits.hit(6f, 6f))
        assertEquals(1L, hits.hit(1f, 1f))
        assertNull(hits.hit(20f, 20f))
    }

    private fun src(key: Long, rssi: Int, last: Long, flags: Int = 0) = BtrxBearingSource(
        index = 0, key = key, shortId = "s$key", provisional = false, devClass = 0, rgb = 0, flags = flags,
        firstHeardUs = last, lastHeardUs = last, reportsIn = 1, reportsUsed = 1, reportsInWindow = 1,
        peakAlpha = 1f, estimate = null, latestRay = null, srcId = key.toInt(), lastRssiDbm = rssi,
    )
}
