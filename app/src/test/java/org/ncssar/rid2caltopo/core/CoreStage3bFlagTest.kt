package org.ncssar.rid2caltopo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxPinpoint
import org.ncssar.rid2caltopo.coverage.MapCoverageGate
import org.ncssar.rid2caltopo.coverage.MapCoverageGateResult
import org.ncssar.rid2caltopo.coverage.MapCoverageSample
import org.ncssar.rid2caltopo.coverage.MapCoverageSettings

class CoreStage3bFlagTest {
    @Test fun shippingDefaultsKeepLegacyDecisions() {
        CoreFlags.resetToShippingDefaults()
        assertEquals(CoreFlags.runModeEnables("btrxProtocol"), CoreFlags.btrxProtocol)
        assertEquals(CoreFlags.runModeEnables("mapCoverage"), CoreFlags.mapCoverage)
        assertEquals(BtrxPinpoint.Arrow.LEFT, BtrxPinpoint.arrowOf(10.0))
        assertEquals(5, BtrxPinpoint.barsOf(-70.0))
    }

    @Test fun rustDecisionsWhenFlagsOnAndLibraryPresent() {
        CoreFlags.resetToShippingDefaults()
        if (!R2cNative.available) return
        CoreFlags.btrxProtocol = true
        CoreFlags.mapCoverage = true
        try {
            assertEquals(BtrxPinpoint.Arrow.AHEAD, BtrxPinpoint.arrowOf(1.0))
            val sample = MapCoverageSample(
                latitude = 39.0, longitude = -121.0, aglMeters = 40.0, headingDegrees = 0.0,
                pitchDegrees = -30.0, horizontalFovDegrees = 70.0, verticalFovDegrees = 50.0,
                hasSEI = true, timeMs = 0L,
            )
            assertEquals(
                MapCoverageGateResult.PAINT,
                MapCoverageGate.evaluate(sample, MapCoverageSettings(enabled = true)),
            )
        } finally {
            CoreFlags.resetToShippingDefaults()
        }
    }
}
