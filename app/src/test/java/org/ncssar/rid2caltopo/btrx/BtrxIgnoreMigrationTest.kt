package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 492: app-side ignores become mutes, and no list drops a source for being ignored. */
class BtrxIgnoreMigrationTest {
    private fun src(key: Long, flags: Int) = BtrxBearingSource(
        index = 0, key = key, shortId = "S$key", provisional = false, devClass = 1, rgb = 0x2196F3, flags = flags,
        firstHeardUs = 0L, lastHeardUs = 1_000_000L, reportsIn = 10, reportsUsed = 10, reportsInWindow = 10, peakAlpha = 0.5f,
        estimate = null, latestRay = null, lastRssiDbm = -67,
    )

    @Test fun ignoredSourcesMigrateToMutes() {
        val plan = BtrxIgnoreMigration.plan(listOf(
            BtrxIgnoreMigration.Source(1L, 0x11, ignored = true),
            BtrxIgnoreMigration.Source(2L, 0, ignored = false),
            BtrxIgnoreMigration.Source(3L, 0x33, ignored = true),
            BtrxIgnoreMigration.Source(1L, 0x11, ignored = true),
        ))
        assertEquals(listOf(1L, 3L), plan.keys)
        assertEquals(listOf(0x11, 0x33), plan.srcIds)
    }

    @Test fun nothingToMigrateWhenNoneIgnored() {
        assertTrue(BtrxIgnoreMigration.plan(listOf(BtrxIgnoreMigration.Source(2L, 5, ignored = false))).keys.isEmpty())
    }

    @Test fun recentListKeepsIgnoredSources() {
        val sources = listOf(src(1L, BtrxBearingNative.SRC_IGNORED), src(2L, 0))
        assertTrue(sources[0].ignored)
        assertEquals(setOf(1L, 2L), BtrxRecentSources.list(sources, 1_000_000L).map { it.key }.toSet())
    }

    @Test fun rowShowsRssi() {
        assertEquals("-67 dBm", BtrxSourcesHereOrder.rssiText(src(1L, 0)))
        assertEquals("— dBm", BtrxSourcesHereOrder.rssiText(src(1L, 0).copy(lastRssiDbm = null, maxRssiDbm = null)))
        assertFalse(BtrxSourcesHereOrder.rssiText(src(1L, 0)).isEmpty())
    }
}
