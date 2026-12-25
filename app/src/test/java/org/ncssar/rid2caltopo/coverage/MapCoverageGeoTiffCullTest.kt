package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.InflaterInputStream

class MapCoverageGeoTiffCullTest {
    @get:Rule val tmp = TemporaryFolder()
    private val settings = MapCoverageSettings(enabled = true, bidirectional = false)

    private fun grid(vararg cells: Triple<Int, Int, Double>): MapCoverageGrid {
        val g = MapCoverageGrid()
        g.setOriginIfNeeded(39.0, -121.0)
        for ((ix, iy, ppf) in cells) g.observe(ix, iy, MapCoverageSensor.WIDE, ppf, 0.0, "M4T", "P", "D", 0L, 2000.0, false)
        return g
    }

    private fun pixels(e: MapCoverageGeoTiff.EncodedGeoTiff): ByteArray {
        val bb = ByteBuffer.wrap(e.bytes).order(ByteOrder.LITTLE_ENDIAN)
        val ifd = bb.getInt(4)
        val n = bb.getShort(ifd).toInt() and 0xffff
        var offs = IntArray(0); var counts = IntArray(0); var rps = 0
        for (i in 0 until n) {
            val p = ifd + 2 + i * 12
            val id = bb.getShort(p).toInt() and 0xffff
            val cnt = bb.getInt(p + 4); val vo = bb.getInt(p + 8)
            fun arr() = if (cnt == 1) intArrayOf(vo) else IntArray(cnt) { bb.getInt(vo + 4 * it) }
            when (id) { 273 -> offs = arr(); 279 -> counts = arr(); 278 -> rps = vo }
        }
        val out = ByteArrayOutputStream()
        for (i in offs.indices) InflaterInputStream(ByteArrayInputStream(e.bytes, offs[i], counts[i])).use { it.copyTo(out) }
        return out.toByteArray()
    }
    private fun painted(px: ByteArray) = (3 until px.size step 4).count { (px[it].toInt() and 0xff) > 0 }

    @Test fun subThresholdCellsAreCulledAndBoundsTightenToGreenCells() {
        val greenOnly = grid(Triple(0, 0, 12.0))
        val mixed = grid(Triple(0, 0, 12.0), Triple(40, 0, 9.0), Triple(-40, 5, 4.0), Triple(0, 40, 6.0))
        val yellow = mixed.cell(40, 0)!!
        assertTrue("fixture yellow cell is sub-threshold", MapCoverageGeoTiff.cellColorRatio(yellow, settings)!! < 1.0)
        assertTrue(MapCoverageGeoTiff.cellColorRatio(mixed.cell(0, 0)!!, settings)!! >= 1.0)
        val a = MapCoverageGeoTiff.encode(greenOnly, settings)
        val b = MapCoverageGeoTiff.encode(mixed, settings)
        assertEquals(a.width, b.width); assertEquals(a.height, b.height)
        assertEquals(a.minMercX, b.minMercX, 1e-6); assertEquals(a.maxMercX, b.maxMercX, 1e-6)
        assertEquals(a.minMercY, b.minMercY, 1e-6); assertEquals(a.maxMercY, b.maxMercY, 1e-6)
        assertTrue(pixels(a).contentEquals(pixels(b)))
        assertTrue(painted(pixels(b)) > 0)
        // Kept green pixels stay green (g dominant over r is not required; alpha present and matches green-only render).
    }

    @Test fun subThresholdOnlyGridEncodesFullyTransparentAndArchivesWithoutError() {
        val g = grid(Triple(0, 0, 4.0), Triple(3, 0, 6.0), Triple(0, 3, 9.0))
        for (c in g.snapshotCells()) assertTrue(MapCoverageGeoTiff.cellColorRatio(c.third, settings)!! < 1.0)
        val e = MapCoverageGeoTiff.encode(g, settings)
        assertEquals(0, painted(pixels(e)))
        val dir = tmp.newFolder("clues")
        val entry = MapCoverageArchiveStore.archive(g, settings, dir, "inc", "D", 1_000L, 2_000L, 3_000L)
        assertTrue(MapCoverageArchiveStore.geoTiffFile(dir, entry).isFile)
        val restored = MapCoverageGrid()
        assertTrue(MapCoverageArchiveStore.loadGrid(restored, dir, entry))
        assertEquals(3, restored.count)
    }

    @Test fun liveOverlayAndLegendKeepFullColorRamp() {
        val g = grid(Triple(0, 0, 4.0))
        val c = g.cell(0, 0)!!
        val rgba = MapCoverageGeoTiff.cellRgbaBytes(c, settings)!!
        assertTrue("cell shading keeps red/orange/yellow", rgba[3] > 0 && rgba[0] > rgba[1])
        val live = MapCoverageColor.rgba(0.3, 1.0)
        assertTrue(live.a > 0 && live.r > live.g)
        val yellow = MapCoverageColor.rgba(0.9, 1.0)
        assertTrue(yellow.a > 0 && yellow.r > 0.3)
        val legend = MapCoverageLegendInfo.build(
            deviceName = "A5", droneDesignator = "D", drones = listOf("D"), pilots = listOf("P"),
            startTimeMs = 1_000L, endTimeMs = 2_000L, cellSizeMeters = g.cellSizeMeters, grid = g, settings = settings,
            sensorMode = CoverageSensorMode.VISUAL,
        )
        assertEquals(listOf("<50%", "50-75%", "75-100%", ">=100%"), MapCoverageLegend.swatches(legend).map { it.second }.take(4))
        val withLegend = MapCoverageGeoTiff.encode(g, settings, legend = legend)
        assertTrue("legend card composed", withLegend.height > MapCoverageGeoTiff.encode(g, settings).height)
    }
}
