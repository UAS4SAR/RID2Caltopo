package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Test

/** Build 491: one sources list, sorted by RSSI then age on open and Refresh, stable in between. */
class BtrxSourcesHereOrderTest {
    private fun src(key: Long, rssi: Int, lastUs: Long) = BtrxBearingSource(
        index = 0, key = key, shortId = "S$key", provisional = false, devClass = 1, rgb = 0x2196F3, flags = 0,
        firstHeardUs = 0L, lastHeardUs = lastUs, reportsIn = 10, reportsUsed = 10, reportsInWindow = 10, peakAlpha = 0.5f,
        estimate = null, latestRay = null, lastRssiDbm = rssi,
    )

    @Test fun oneListWithNoDuplicates() {
        assertEquals(listOf(2L, 5L, 7L, 9L), BtrxSourcesHereOrder.union(listOf(2L, 5L, 7L), listOf(7L, 9L, 2L)))
    }

    @Test fun sortedByRssiThenAgeOnOpenAndRefreshAndStableInBetween() {
        val order = BtrxSourcesHereOrder()
        // 1: -50 now; 2: -50 older; 3: -40; 4: -70
        val open = listOf(src(1, -50, 100), src(2, -50, 90), src(3, -40, 10), src(4, -70, 100))
        assertEquals(listOf(3L, 1L, 2L, 4L), order.arrange(open).map { it.key })
        // Strengths and ages change, and 5 is new: order stays, 5 goes to the end.
        val later = listOf(src(1, -30, 200), src(2, -80, 200), src(3, -90, 5), src(4, -20, 200), src(5, -10, 200))
        assertEquals(listOf(3L, 1L, 2L, 4L, 5L), order.arrange(later).map { it.key })
        // 2 leaves: dropped, the others keep their places.
        assertEquals(listOf(3L, 1L, 4L, 5L), order.arrange(later.filter { it.key != 2L }).map { it.key })
        // Refresh re-sorts by RSSI then age: 5 (-10), 4 (-20), 1 (-30), 3 (-90).
        order.requestRefresh()
        assertEquals(listOf(5L, 4L, 1L, 3L), order.arrange(later.filter { it.key != 2L }).map { it.key })
    }

    @Test fun tiesOnRssiGoToTheMostRecentlyHeard() {
        assertEquals(listOf(2L, 1L), BtrxSourcesHereOrder.rank(listOf(src(1, -60, 10), src(2, -60, 20))).map { it.key })
    }
}
