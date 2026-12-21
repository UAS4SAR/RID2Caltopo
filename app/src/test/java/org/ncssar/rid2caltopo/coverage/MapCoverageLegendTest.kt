package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.InflaterInputStream

/** Legend card in the bottom margin of archived coverage GeoTIFFs. */
class MapCoverageLegendTest {
    private fun sample(lat: Double, t: Long) = MapCoverageSample(
        latitude = lat, longitude = -121.0, aglMeters = 60.0, headingDegrees = 0.0, pitchDegrees = -45.0,
        horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, sensorPackage = "M4T", hasSEI = true,
        pilot = "KJT", drone = "M4TD", timeMs = t)

    private fun grid(): MapCoverageGrid {
        val g = MapCoverageGrid()
        val brush = MapCoverageBrush()
        val s = MapCoverageSettings(enabled = true)
        brush.processWithDwell(sample(39.0, 1_700_000_000_000L), g, s)
        brush.processWithDwell(sample(39.0005, 1_700_000_060_000L), g, s)
        return g
    }

    private fun legend(bidir: Boolean = false) = MapCoverageLegendInfo.build(
        deviceName = "a5pro", droneDesignator = "M4TD", drones = listOf("M4TD"), pilots = listOf("KJT"),
        startTimeMs = 1_700_000_000_000L, endTimeMs = 1_700_000_060_000L, cellSizeMeters = 5.0,
        grid = grid(), settings = MapCoverageSettings(enabled = true, bidirectional = bidir))

    private class Tag(val count: Int, val offset: Int)

    private fun tags(b: ByteArray): Map<Int, Tag> {
        val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        val n = bb.getShort(8).toInt() and 0xffff
        val m = HashMap<Int, Tag>()
        for (i in 0 until n) {
            val o = 10 + i * 12
            val id = bb.getShort(o).toInt() and 0xffff
            val type = bb.getShort(o + 2).toInt() and 0xffff
            val count = bb.getInt(o + 4)
            val size = count * (if (type == 3) 2 else if (type == 12) 8 else if (type == 2) 1 else 4)
            m[id] = Tag(count, if (size <= 4) o + 8 else bb.getInt(o + 8))
        }
        return m
    }

    private fun long(b: ByteArray, t: Tag) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt(t.offset)
    private fun longs(b: ByteArray, t: Tag) = IntArray(t.count) { ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt(t.offset + 4 * it) }
    private fun doubles(b: ByteArray, t: Tag) = DoubleArray(t.count) { ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getDouble(t.offset + 8 * it) }

    private fun pixels(b: ByteArray, t: Map<Int, Tag>): ByteArray {
        val offs = longs(b, t[273]!!); val counts = longs(b, t[279]!!)
        val out = java.io.ByteArrayOutputStream()
        for (i in offs.indices) InflaterInputStream(ByteArrayInputStream(b, offs[i], counts[i])).use { it.copyTo(out) }
        return out.toByteArray()
    }

    @Test fun legendAddsBottomMarginAndKeepsGeoreferencing() {
        val g = grid()
        val plain = MapCoverageGeoTiff.encode(g, MapCoverageSettings(enabled = true))
        val withLegend = MapCoverageGeoTiff.encode(g, MapCoverageSettings(enabled = true), legend = legend())
        val k = withLegend.width.let { MapCoverageLegend.chooseCellPx(plain.width, plain.height, 8192) }
        assertTrue(k > 1)
        assertTrue("legend margin", withLegend.height > plain.height * k)
        assertTrue(withLegend.width >= plain.width * k)
        assertTrue(withLegend.width <= 8192 && withLegend.height <= 8192)
        assertEquals(plain.pixelScaleMeters / k, withLegend.pixelScaleMeters, 1e-9)
        assertEquals(plain.minMercX, withLegend.minMercX, 1e-6)
        assertEquals(plain.maxMercY, withLegend.maxMercY, 1e-6)

        val t = tags(withLegend.bytes)
        assertEquals(withLegend.width, long(withLegend.bytes, t[256]!!))
        assertEquals(withLegend.height, long(withLegend.bytes, t[257]!!))
        val tie = doubles(withLegend.bytes, t[33922]!!)
        assertEquals(plain.minMercX, tie[3], 1e-6)
        assertEquals(plain.maxMercY, tie[4], 1e-6)
        val scale = doubles(withLegend.bytes, t[33550]!!)
        assertEquals(plain.pixelScaleMeters / k, scale[0], 1e-9)
        assertEquals(scale[0], scale[1], 0.0)

        val px = pixels(withLegend.bytes, t)
        assertEquals(withLegend.width * withLegend.height * 4, px.size)
        val w = withLegend.width
        val scaledH = plain.height * k
        // Gap rows are transparent.
        for (y in scaledH until scaledH + MapCoverageLegend.GAP_PX) for (x in 0 until w) {
            assertEquals(0, px[(y * w + x) * 4 + 3].toInt())
        }
        var white = 0; var dark = 0; var opaque = 0
        for (y in scaledH + MapCoverageLegend.GAP_PX until withLegend.height) for (x in 0 until w) {
            val o = (y * w + x) * 4
            val r = px[o].toInt() and 0xff; val gg = px[o + 1].toInt() and 0xff; val b = px[o + 2].toInt() and 0xff
            val a = px[o + 3].toInt() and 0xff
            if (a == 255) opaque++
            if (r > 245 && gg > 245 && b > 245) white++
            if (r < 60 && gg < 60 && b < 60 && a == 255) dark++
        }
        assertTrue("white card", white > 1000)
        assertTrue("dark text/border", dark > 200)
        assertTrue(opaque > 1000)

        System.getenv("LEGEND_PREVIEW_DIR")?.let { dir ->
            val img = java.awt.image.BufferedImage(w, withLegend.height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
            for (y in 0 until withLegend.height) for (x in 0 until w) {
                val o = (y * w + x) * 4
                val a = px[o + 3].toInt() and 0xff
                // composite over light grey so transparency is visible
                fun c(v: Int) = (v * a + 200 * (255 - a)) / 255
                img.setRGB(x, y, (0xff shl 24) or (c(px[o].toInt() and 0xff) shl 16) or (c(px[o + 1].toInt() and 0xff) shl 8) or c(px[o + 2].toInt() and 0xff))
            }
            javax.imageio.ImageIO.write(img, "png", File(dir, "legend-android.png"))
        }
    }

    @Test fun legendLinesContainNoCoordinatesAndDescribeCoverage() {
        val lines = MapCoverageLegend.lines(legend(true))
        assertEquals("a5pro Visual Coverage", lines[0])
        assertTrue(lines.any { it == "Drone: M4TD" })
        assertTrue(lines.any { it == "Pilot: KJT" })
        assertTrue(lines.any { it.startsWith("Start: ") })
        assertTrue(lines.any { it.startsWith("Finish: ") })
        assertTrue(lines.any { it == "Min Gimbal Pitch: -20 deg" })
        assertTrue(lines.any { it.startsWith("16 ft cells") })
        assertTrue(MapCoverageLegend.lines(legend().copy(imperial = false)).any { it.startsWith("5 m cells") && it.contains(" ha)") })
        assertEquals("16 ft", MapCoverageUnits.cellSize(5.0, true))
        assertEquals("5 m", MapCoverageUnits.cellSize(5.0, false))
        assertTrue(lines.any { it.contains("Bidirectional: On") })
        assertTrue(lines.none { it.contains("39.") || it.contains("-121") })
        assertEquals("RID2Caltopo Visual Coverage", MapCoverageLegend.lines(legend().copy(deviceName = null))[0])
    }

    @Test fun upscaleChoiceIsBounded() {
        assertEquals(32, MapCoverageLegend.chooseCellPx(10, 10, 8192))
        assertEquals(1, MapCoverageLegend.chooseCellPx(2000, 100, 8192))
        assertTrue(MapCoverageLegend.chooseCellPx(600, 600, 8192) * 600 <= 8192)
    }

    private fun drawn(text: String): List<Pair<Int, Int>> {
        val pts = mutableListOf<Pair<Int, Int>>()
        MapCoverageLegend.Font.draw(text, 0, 0, 1) { x, y -> pts += x to y }
        return pts
    }

    @Test fun curlyPunctuationDrawsAsStraightAscii() {
        val curly = "Ken T.\u2019s \u2018x\u2019 \u201Cq\u201D a\u2014b c\u2013d e\u00A0f"
        val ascii = "Ken T.'s 'x' \"q\" a-b c-d e f"
        assertEquals(drawn(ascii), drawn(curly))
        assertTrue(drawn("'") != drawn("?"))
        assertTrue(drawn("\"").isNotEmpty() && drawn("\"") != drawn("?"))
    }

    @Test fun legendShowsMinDwellAndDarkerGreenRange() {
        val lines = MapCoverageLegend.lines(legend())
        assertTrue(lines.toString(), lines.contains("Min Dwell: 1.5 s"))
        assertTrue(lines.toString(), lines.contains("Darker green up to 3 s"))
        val custom = MapCoverageLegendInfo.build(
            deviceName = "a5pro", droneDesignator = "M4TD", drones = listOf("M4TD"), pilots = listOf("KJT"),
            startTimeMs = 1_700_000_000_000L, endTimeMs = 1_700_000_060_000L, cellSizeMeters = 5.0,
            grid = grid(), settings = MapCoverageSettings(enabled = true, minDwellSeconds = 2.5))
        val customLines = MapCoverageLegend.lines(custom)
        assertTrue(customLines.toString(), customLines.contains("Min Dwell: 2.5 s"))
        assertTrue(customLines.toString(), customLines.contains("Darker green up to 5 s"))
        assertEquals("Min Dwell: 2 s", MapCoverageLegend.minDwellText(2.0))
        val labels = MapCoverageLegend.swatches(custom).map { it.second }
        assertEquals(listOf("<50%", "50-75%", "75-100%", ">=100%", "darker >=5 s dwell"), labels)
    }
}
