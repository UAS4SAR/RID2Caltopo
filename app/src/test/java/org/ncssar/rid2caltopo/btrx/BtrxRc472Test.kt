package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 472: 60 s lists, backlog does not stamp last-heard, order stays until Refresh. */
class BtrxRc472Test {
    @Test fun backlogDoesNotRefreshLastHeard() {
        val store = BtrxDeviceInfoStore()
        store.updateSignal(1, -40, null, -40, 1, 5_000L, live = false)
        assertTrue(store.known().isEmpty())
        store.updateSignal(1, -40, null, -40, 1, 1_000L, live = true)
        store.updateSignal(1, -50, null, -50, 2, 9_000L, live = false)
        assertEquals(1_000L, store.known().single().seenMs)
        assertEquals(1_000L, BtrxFreshness.nextLastHeardHostMs(1_000L, 9_000L, backlog = true))
        assertEquals(9_000L, BtrxFreshness.nextLastHeardHostMs(1_000L, 9_000L, backlog = false))
    }

    @Test fun sixtySecondCutOnRankRecentAndRows() {
        val now = 10_000_000_000L
        val fresh = src(1, -40, now - 10_000_000L)
        val edge = src(2, -50, now - 60_000_000L)
        val old = src(3, -20, now - 2_000_000_000L)
        assertEquals(listOf(1L, 2L), BtrxRc33.rankSignals(listOf(old, edge, fresh), now).map { it.key })
        assertEquals(listOf(1L, 2L), BtrxRecentSources.list(listOf(old, edge, fresh), now).map { it.key })
        val seen = BtrxPinpoint.SeenSignal(1, "A", null, null, -40, null, -40, 1, now / 1_000L - 2_000L, false)
        val rows = BtrxPinpoint.rowsWithoutBearing(listOf(seen), setOf(9), emptySet(), now / 1_000L)
        assertEquals(listOf(1), rows.map { it.srcId })
        assertEquals(0, BtrxPinpoint.rank(listOf(picked(4, heardAgo = 61L)), now).size)
        assertEquals(1, BtrxPinpoint.rank(listOf(picked(4, heardAgo = 60L)), now).size)
    }

    @Test fun sessionResetClearsHolders() {
        val store = BtrxDeviceInfoStore()
        val book = BtrxSignalBook()
        val order = BtrxListOrder()
        val pinpoint = BtrxPinpoint.Session()
        store.updateSignal(1, -40, null, -40, 1, 1_000L, live = true)
        order.refresh(listOf(1L, 2L))
        BtrxSessionReset.clearStores(store, book, order, pinpoint)
        assertTrue(store.known().isEmpty())
        assertTrue(order.frozenIds.isEmpty())
        assertEquals(0, order.heldNewCount)
        assertTrue(BtrxSessionReset.holders.contains("BtrxDeviceInfoStore"))
        assertTrue(BtrxSessionReset.holders.contains("BtrxBearingLayer.signals"))
        assertTrue(BtrxSessionReset.holders.contains("BtrxRc35.CueSession"))
    }

    @Test fun frozenOrderHoldsNewSourcesUntilRefresh() {
        val order = BtrxListOrder()
        order.refresh(listOf(1L, 2L))
        assertEquals(listOf(1L, 2L), order.update(listOf(2L, 1L, 3L)))
        assertEquals(1, order.heldNewCount)
        assertEquals(listOf(1L), order.update(listOf(1L, 3L)))
        assertEquals(1, order.heldNewCount)
        order.refresh(listOf(3L, 1L))
        assertEquals(listOf(3L, 1L), order.frozenIds)
        assertEquals(0, order.heldNewCount)
        assertEquals("1 new - tap Refresh", BtrxRc39Display.refreshHint(1))
        assertNull(BtrxRc39Display.refreshHint(0))
    }

    @Test fun scanDoesNotResurrectA2000sSource() {
        val now = 3_000_000_000L
        val ancient = src(9, -20, now - 2_000_000_000L)
        assertTrue(BtrxRc33.rankSignals(listOf(ancient), now).isEmpty())
        assertTrue(BtrxRecentSources.list(listOf(ancient), now).isEmpty())
        val store = BtrxDeviceInfoStore()
        store.updateSignal(9, -20, null, -20, 1, now / 1_000L - 2_000_000L, live = true)
        BtrxSessionReset.clearStores(store, BtrxSignalBook(), BtrxListOrder(), BtrxPinpoint.Session())
        assertTrue(store.known().isEmpty())
    }

    @Test fun backlogBurstLogsOnce() {
        val burst = BtrxBacklogBurst()
        burst.note(7_600L, 2)
        burst.note(57_000L, 3)
        assertEquals("BBBACKLOG n=2 span_s=49 dropped_stale=5", burst.finish())
        assertNull(burst.finish())
        burst.note(80_000L, 1)
        assertNull(burst.finish())
    }

    private fun src(key: Long, rssi: Int, last: Long) = BtrxBearingSource(
        index = 0, key = key, shortId = "s$key", provisional = false, devClass = 0, rgb = 0, flags = 0,
        firstHeardUs = last, lastHeardUs = last, reportsIn = 1, reportsUsed = 1, reportsInWindow = 1,
        peakAlpha = 1f, estimate = null, latestRay = null, srcId = key.toInt(), lastRssiDbm = rssi,
    )

    private fun picked(key: Long, heardAgo: Long) = BtrxPinpoint.RankSource(
        key = key, srcId = key.toInt(), uiName = "n", shortId = "s", className = "phone",
        maker = null, deviceInfoLine = null, lastRssiDbm = -40, maxRssiDbm = -40,
        rssiPortDbm = -40, rssiStbdDbm = null, lastHeardUs = 0L, reportsInWindow = 1,
        muted = false, focused = false, own = false, fresh = false, heardAgoS = heardAgo,
    )
}
