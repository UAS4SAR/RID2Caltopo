package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Export/Publish after restore must re-render old (pre-legend) archive GeoTIFFs with the legend card. */
class MapCoverageLegendRefreshTest {
    @get:Rule val tmp = TemporaryFolder()

    private class MemStore : MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled = true)
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings }
        override fun hasExplicitEnabled() = true
    }

    private fun sample(lat: Double = 39.0, t: Long) = MapCoverageSample(
        latitude = lat, longitude = -121.0, aglMeters = 60.0, headingDegrees = 0.0, pitchDegrees = -45.0,
        horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, sensorPackage = "M4T", hasSEI = true,
        pilot = "KJT", drone = "M4TD", timeMs = t)

    private fun tiffHeight(f: File): Int {
        val b = f.readBytes()
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        val n = bb.getShort(8).toInt() and 0xffff
        for (i in 0 until n) {
            val o = 10 + i * 12
            if ((bb.getShort(o).toInt() and 0xffff) == 257) return bb.getInt(o + 8)
        }
        error("no height")
    }

    @Test fun exportAfterRestoreRerendersOldArchiveWithLegend() {
        val dir = tmp.newFolder("clues")
        val t0 = 1_700_000_000_000L
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true)
        c.openIncident("INC-L", dir)
        c.onSampleWithDwell(sample(t = t0))
        c.onSampleWithDwell(sample(lat = 39.0005, t = t0 + 60_000L))
        val saved = c.archive(dir, t0 + 70_000L)
        val tif = MapCoverageArchiveStore.geoTiffFile(dir, saved)
        val legendHeight = tiffHeight(tif)

        // Simulate an archive written by a pre-legend build.
        val g = MapCoverageGrid()
        assertTrue(MapCoverageArchiveStore.loadGrid(g, dir, saved))
        tif.writeBytes(MapCoverageGeoTiff.encode(g, MapCoverageSettings(enabled = true)).bytes)
        val oldHeight = tiffHeight(tif)
        assertTrue(oldHeight < legendHeight)

        c.reset(dir)
        val c2 = MapCoverageController(MemStore())
        c2.openIncident("INC-L", dir)
        assertTrue(c2.restoreArchive(c2.listArchives(dir)[0], dir))
        assertFalse(c2.hasUnarchivedChanges)

        val req = c2.preparePublish(dir, t0 + 90_000L)
        assertEquals(saved.archiveId, req.archiveId)
        assertEquals("restored export re-rendered with legend", legendHeight, tiffHeight(req.geoTiffFile))

        // Empty live grid: publishing the newest saved archive also refreshes it.
        tif.writeBytes(MapCoverageGeoTiff.encode(g, MapCoverageSettings(enabled = true)).bytes)
        val c3 = MapCoverageController(MemStore())
        c3.openIncident("INC-L", dir)
        c3.reset(dir)
        assertEquals(0, c3.grid.count)
        val req3 = c3.preparePublish(dir, t0 + 95_000L)
        assertEquals(legendHeight, tiffHeight(req3.geoTiffFile))
    }
}
