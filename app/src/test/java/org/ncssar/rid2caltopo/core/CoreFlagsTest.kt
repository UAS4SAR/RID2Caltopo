package org.ncssar.rid2caltopo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxEstimateDisplayGate

class CoreFlagsTest {
    @Test fun shippingDefaultsKeepLegacyPath() {
        CoreFlags.resetToShippingDefaults()
        val expected = CoreFlags.allFlagsRequested()
        assertEquals(expected, CoreFlags.ping)
        assertEquals(expected, CoreFlags.btrxDisplayGate)
        assertEquals(expected, CoreFlags.mapCoverage)
    }

    @Test fun displayGateLegacyUnchangedWhenFlagOff() {
        CoreFlags.resetToShippingDefaults()
        assertTrue(BtrxEstimateDisplayGate.allows(100.0, previouslyShown = false))
        assertFalse(BtrxEstimateDisplayGate.allows(100.1, previouslyShown = false))
        assertTrue(BtrxEstimateDisplayGate.allows(110.0, previouslyShown = true))
        assertFalse(BtrxEstimateDisplayGate.allows(110.1, previouslyShown = true))
    }

    @Test fun rustPingWhenLibraryPresent() {
        val pong = R2cNative.ping("stage0") ?: return
        assertEquals("r2c-core:stage0", pong)
    }
}
