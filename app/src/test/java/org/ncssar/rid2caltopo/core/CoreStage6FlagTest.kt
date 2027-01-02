package org.ncssar.rid2caltopo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.ncssar.rid2caltopo.data.TrackerReconnectPolicy
import org.ncssar.rid2caltopo.data.TrackerTabletLink

class CoreStage6FlagTest {
    @Test fun shippingDefaultsKeepLegacyDecisions() {
        CoreFlags.resetToShippingDefaults()
        assertEquals(CoreFlags.runModeEnables("tracker"), CoreFlags.tracker)
        assertEquals(
            "https://r2c-tracker.com/t/Bz2DZg",
            TrackerTabletLink.shortUrl("https://r2c-tracker.com/ncssar/", "Kjt A5 Pro"),
        )
        val policy = TrackerReconnectPolicy()
        assertEquals(2_000L, policy.takeRetryDelay(TrackerReconnectPolicy.RetryKind.CONNECT_FAILURE, false))
    }

    @Test fun rustDecisionsWhenFlagOnAndLibraryPresent() {
        CoreFlags.resetToShippingDefaults()
        if (!R2cNative.available) return
        CoreFlags.tracker = true
        try {
            assertEquals(
                "https://r2c-tracker.com/t/Bz2DZg",
                TrackerTabletLink.shortUrl("https://r2c-tracker.com/ncssar/", "Kjt A5 Pro"),
            )
            val policy = TrackerReconnectPolicy()
            assertEquals(2_000L, policy.takeRetryDelay(TrackerReconnectPolicy.RetryKind.CONNECT_FAILURE, false))
            assertEquals(4_000L, policy.takeRetryDelay(TrackerReconnectPolicy.RetryKind.CONNECT_FAILURE, false))
            assertEquals(30_000L, TrackerReconnectPolicy.helloAckTimeoutMs(true, false))
        } finally {
            CoreFlags.resetToShippingDefaults()
        }
    }
}
