package org.ncssar.rid2caltopo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.coverage.CoverageSensorMode
import org.ncssar.rid2caltopo.coverage.MapCoveragePublisher
import org.ncssar.rid2caltopo.video.mapcache.MapCacheBudgetPolicy
import org.ncssar.rid2caltopo.video.mapcache.MapTileUsagePolicy

class CoreStage45FlagTest {
    @Test fun shippingDefaultsKeepLegacyDecisions() {
        CoreFlags.resetToShippingDefaults()
        assertEquals(CoreFlags.runModeEnables("mapCoverage"), CoreFlags.mapCoverage)
        assertEquals(CoreFlags.runModeEnables("tileCache"), CoreFlags.tileCache)
        assertEquals("Tablet Visual Coverage", MapCoveragePublisher.sheetTitle("Tablet", CoverageSensorMode.VISUAL))
        assertEquals(10_000_000_000L, MapCacheBudgetPolicy.defaultLimit(100_000_000_000L))
        assertFalse(MapTileUsagePolicy.allowsOfflineDownload("OSM-Standard", "https://tile.openstreetmap.org/1/2/3.png"))
    }

    @Test fun rustDecisionsWhenFlagsOnAndLibraryPresent() {
        CoreFlags.resetToShippingDefaults()
        if (!R2cNative.available) return
        CoreFlags.mapCoverage = true
        CoreFlags.tileCache = true
        try {
            assertEquals("Tablet IR Coverage", MapCoveragePublisher.sheetTitle("Tablet", CoverageSensorMode.IR))
            assertEquals(
                "06f63da4-6118-3f15-b0c6-a3bf4b4f932f",
                MapCoveragePublisher.deterministicSheetId("dev", "map", CoverageSensorMode.VISUAL),
            )
            assertEquals(4_000_000_000L, MapCacheBudgetPolicy.defaultLimit(5_000_000_000L))
            assertTrue(MapTileUsagePolicy.allowsOfflineDownload("USGS-ScannedTopo", "https://historical1.arcgis.com/tile"))
            assertEquals(7L, MapTileUsagePolicy.cacheAgeDays(1))
        } finally {
            CoreFlags.resetToShippingDefaults()
        }
    }
}
