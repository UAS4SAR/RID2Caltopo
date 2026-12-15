package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Test

/** Build 489: stable Recent list with Refresh. */
class BtrxRecentOrderTest {
    @Test fun orderStaysAcrossLastHeardChangesAndNewSourcesAreAppended() {
        val order = BtrxRecentOrder()
        assertEquals(listOf(3L, 1L, 2L), order.merge(listOf(3L, 1L, 2L)))
        // lastHeard changed: ranked order is now 2, 3, 1, and 4 is new.
        assertEquals(listOf(3L, 1L, 2L, 4L), order.merge(listOf(2L, 3L, 1L, 4L)))
        // 1 left.
        assertEquals(listOf(3L, 2L, 4L), order.merge(listOf(1L, 4L, 2L, 3L).filter { it != 1L }))
        // Everything gone, then a new list: sorted afresh.
        assertEquals(emptyList<Long>(), order.merge(emptyList()))
        assertEquals(listOf(7L, 6L), order.merge(listOf(7L, 6L)))
    }

    @Test fun refreshResortsByMostRecent() {
        val order = BtrxRecentOrder()
        order.merge(listOf(3L, 1L, 2L))
        order.merge(listOf(2L, 3L, 1L, 4L))
        order.requestRefresh()
        assertEquals(listOf(2L, 3L, 1L, 4L), order.merge(listOf(2L, 3L, 1L, 4L)))
        assertEquals(listOf(2L, 3L, 1L, 4L, 5L), order.merge(listOf(5L, 4L, 3L, 2L, 1L)))
    }
}
