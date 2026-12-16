package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 490: tapped-source rows keep their places; Refresh re-sorts. */
class BtrxPanelPinTest {
    private fun src(key: Long, rssi: Int, lastUs: Long) = BtrxBearingSource(
        index = 0, key = key, shortId = "S$key", provisional = false, devClass = 1, rgb = 0x2196F3, flags = 0,
        firstHeardUs = 0L, lastHeardUs = lastUs, reportsIn = 10, reportsUsed = 10, reportsInWindow = 10, peakAlpha = 0.5f,
        estimate = null, latestRay = null, lastRssiDbm = rssi,
    )

    private fun s(us: Double) = (us * 1e6).toLong()
    private fun keys(l: List<BtrxBearingSource>) = l.map { it.key }

    @Test fun orderStaysAcrossLastHeardAndStaleChangesAndDroppedPasses() {
        val order = BtrxPanelOrder()
        val pin = BtrxPinnedRows()
        val rows = listOf(1L, 2L, 3L)
        var now = s(100.0)
        fun pass(live: List<BtrxBearingSource>): List<Long> {
            val here = pin.resolve(rows, live.associateBy { it.key })
            return keys(order.arrange(here, now, holding = false, showOlder = false))
        }
        val first = pass(listOf(src(1, -60, now), src(2, -50, now), src(3, -70, now)))
        assertEquals(listOf(2L, 1L, 3L), first)
        // lastHeard and strength change: 3 is now the strongest and freshest.
        now = s(110.0)
        assertEquals(first, pass(listOf(src(1, -60, s(100.0)), src(2, -50, s(100.0)), src(3, -30, now))))
        // The snapshot drops source 2 for a pass: its row keeps its place.
        now = s(112.0)
        assertEquals(first, pass(listOf(src(1, -60, s(100.0)), src(3, -30, now))))
        // 1 goes stale (heard > 60 s ago): it stays, in place.
        now = s(200.0)
        assertEquals(first, pass(listOf(src(1, -60, s(100.0)), src(2, -50, s(190.0)), src(3, -30, s(190.0)))))
    }

    @Test fun refreshResortsMostRecentAndStrongest() {
        val order = BtrxPanelOrder()
        val pin = BtrxPinnedRows()
        val rows = listOf(1L, 2L, 3L)
        var now = s(100.0)
        val live1 = listOf(src(1, -60, now), src(2, -50, now), src(3, -70, now))
        assertEquals(listOf(2L, 1L, 3L), keys(order.arrange(pin.resolve(rows, live1.associateBy { it.key }), now, false, false)))
        now = s(110.0)
        val live2 = listOf(src(1, -60, s(100.0)), src(2, -50, s(100.0)), src(3, -30, now))
        val held = order.arrange(pin.resolve(rows, live2.associateBy { it.key }), now, false, false)
        assertEquals(listOf(2L, 1L, 3L), keys(held))
        order.requestRefresh()
        // Refresh wins even while a finger is down (the tap).
        val after = order.arrange(pin.resolve(rows, live2.associateBy { it.key }), now, true, false)
        assertEquals(listOf(3L, 2L, 1L), keys(after))
        assertTrue(keys(after).toSet() == setOf(1L, 2L, 3L))
    }
}
