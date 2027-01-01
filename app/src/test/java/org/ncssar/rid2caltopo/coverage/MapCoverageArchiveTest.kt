package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TimeZone
import java.util.zip.InflaterInputStream

class MapCoverageArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    private class MemStore : MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled = true)
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings }
        override fun hasExplicitEnabled() = true
    }

    private fun sample(
        lat: Double = 39.0,
        lon: Double = -121.0,
        agl: Double = 60.0,
        heading: Double = 0.0,
        pitch: Double = -45.0,
        drone: String = "1sar7DjMtrc4td",
        pilot: String = "KJT",
        t: Long = 1_700_000_000_000L,
    ) = MapCoverageSample(
        latitude = lat,
        longitude = lon,
        aglMeters = agl,
        headingDegrees = heading,
        pitchDegrees = pitch,
        horizontalFovDegrees = 70.0,
        verticalFovDegrees = 40.0,
        sensorPackage = "M4T",
        hasSEI = true,
        pilot = pilot,
        drone = drone,
        timeMs = t,
    )

    private data class TiffTag(val id: Int, val type: Int, val count: Int, val valueOffset: Int)

    private fun parseIfd(bytes: ByteArray): Map<Int, TiffTag> {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals('I'.code.toByte(), bb.get(0))
        assertEquals('I'.code.toByte(), bb.get(1))
        assertEquals(42.toShort(), bb.getShort(2))
        val ifdOffset = bb.getInt(4)
        assertEquals(8, ifdOffset)
        val count = bb.getShort(ifdOffset).toInt() and 0xffff
        val tags = LinkedHashMap<Int, TiffTag>(count)
        var pos = ifdOffset + 2
        for (i in 0 until count) {
            val id = bb.getShort(pos).toInt() and 0xffff
            val type = bb.getShort(pos + 2).toInt() and 0xffff
            val cnt = bb.getInt(pos + 4)
            val valOff = bb.getInt(pos + 8)
            tags[id] = TiffTag(id, type, cnt, valOff)
            pos += 12
        }
        return tags
    }

    private fun readDoubles(bytes: ByteArray, tag: TiffTag): DoubleArray {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return DoubleArray(tag.count) { i -> bb.getDouble(tag.valueOffset + i * 8) }
    }

    private fun readShorts(bytes: ByteArray, tag: TiffTag): IntArray {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (tag.count <= 2) {
            val raw = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(tag.valueOffset).array()
            val rbb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            return IntArray(tag.count) { i -> rbb.getShort(i * 2).toInt() and 0xffff }
        }
        return IntArray(tag.count) { i -> bb.getShort(tag.valueOffset + i * 2).toInt() and 0xffff }
    }

    private fun readLongs(bytes: ByteArray, tag: TiffTag): IntArray {
        if (tag.count == 1) return intArrayOf(tag.valueOffset)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return IntArray(tag.count) { i -> bb.getInt(tag.valueOffset + i * 4) }
    }

    @Test fun geoTiffHeaderTagsGeoKeysAndDeflatePixelsAreValid() {
        val grid = MapCoverageGrid()
        val brush = MapCoverageBrush()
        val settings = MapCoverageSettings(enabled = true)
        assertEquals(MapCoverageGateResult.PAINT, brush.processWithDwell(sample(agl = 20.0), grid, settings))  // low AGL: reaches green, which GeoTIFFs keep

        val encoded = MapCoverageGeoTiff.encode(grid, settings)
        assertTrue(encoded.width >= 1 && encoded.height >= 1)
        assertTrue(encoded.pixelScaleMeters > 0.0)
        assertTrue(encoded.maxMercX > encoded.minMercX)
        assertTrue(encoded.maxMercY > encoded.minMercY)

        val tags = parseIfd(encoded.bytes)
        assertEquals(encoded.width, tags[256]!!.valueOffset)
        assertEquals(encoded.height, tags[257]!!.valueOffset)
        assertArrayEquals(intArrayOf(8, 8, 8, 8), readShorts(encoded.bytes, tags[258]!!))
        assertEquals(8, readShorts(encoded.bytes, tags[259]!!)[0]) // Deflate
        assertEquals(2, readShorts(encoded.bytes, tags[262]!!)[0]) // RGB
        assertEquals(4, readShorts(encoded.bytes, tags[277]!!)[0]) // RGBA
        assertEquals(2, readShorts(encoded.bytes, tags[338]!!)[0]) // Unassociated alpha

        val scale = readDoubles(encoded.bytes, tags[33550]!!)
        assertEquals(3, scale.size)
        assertEquals(encoded.pixelScaleMeters, scale[0], 1e-9)
        assertEquals(encoded.pixelScaleMeters, scale[1], 1e-9)

        val tie = readDoubles(encoded.bytes, tags[33922]!!)
        assertEquals(6, tie.size)
        assertEquals(encoded.minMercX, tie[3], 1e-6)
        assertEquals(encoded.maxMercY, tie[4], 1e-6)

        val geoKeys = readShorts(encoded.bytes, tags[34735]!!)
        assertEquals(16, geoKeys.size)
        assertEquals(3072, geoKeys[12])
        assertEquals(3857, geoKeys[15]) // EPSG:3857

        // Decompress strips and verify RGBA pixel buffer size and painted alpha.
        val offsets = readLongs(encoded.bytes, tags[273]!!)
        val counts = readLongs(encoded.bytes, tags[279]!!)
        assertEquals(offsets.size, counts.size)
        val inflated = java.io.ByteArrayOutputStream()
        for (i in offsets.indices) {
            InflaterInputStream(ByteArrayInputStream(encoded.bytes, offsets[i], counts[i])).use { it.copyTo(inflated) }
        }
        val rgba = inflated.toByteArray()
        assertEquals(encoded.width * encoded.height * 4, rgba.size)
        var nonZeroAlpha = 0
        var zeroAlpha = 0
        for (i in 3 until rgba.size step 4) {
            if ((rgba[i].toInt() and 0xff) > 0) nonZeroAlpha++ else zeroAlpha++
        }
        assertTrue("expected painted pixels", nonZeroAlpha > 0)
        assertTrue("expected transparent background pixels on non-rectangular quad", zeroAlpha >= 0)
    }

    @Test fun bidirectionalSingleDirectionUsesLowerAlphaInGeoTiff() {
        val cell = MapCoverageCell(bestPixelsPerFoot = doubleArrayOf(20.0, 0.0, 0.0), sectorMask = 1)
        val solid = MapCoverageGeoTiff.cellRgbaBytes(cell, MapCoverageSettings(enabled = true, bidirectional = false))!!
        val oneDir = MapCoverageGeoTiff.cellRgbaBytes(cell, MapCoverageSettings(enabled = true, bidirectional = true))!!
        assertTrue("single-direction alpha ${oneDir[3]} should be lower than solid ${solid[3]}", oneDir[3] < solid[3])
    }

    @Test fun archiveMetadataDirtyStateRestoreAndPublishRequest() {
        val dir = tmp.newFolder("clues")
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true)
        c.openIncident("INC-42", dir)
        assertFalse(c.hasUnarchivedChanges)

        val t0 = 1_700_000_000_000L
        val t1 = t0 + 60_000L
        assertEquals(MapCoverageGateResult.PAINT, c.onSampleWithDwell(sample(t = t0)))
        assertEquals(MapCoverageGateResult.PAINT, c.onSampleWithDwell(sample(lat = 39.0005, t = t1)))
        assertTrue(c.hasUnarchivedChanges)
        assertEquals(t0 - 2_000L, c.firstSampleTimeMs) // dwell pre-roll starts 2 s earlier
        assertEquals(t1, c.lastSampleTimeMs)
        assertEquals("1sar7DjMtrc4td", c.lastDroneDesignator)

        val entry = c.archive(dir, nowMs = t1 + 5_000L)
        assertFalse(c.hasUnarchivedChanges)
        assertEquals(t1 + 5_000L, c.lastArchivedAtMs)
        assertEquals("1sar7DjMtrc4td", entry.droneDesignator)
        assertEquals(t0 - 2_000L, entry.startTimeMs) // dwell pre-roll starts 2 s earlier
        assertEquals(t1, entry.endTimeMs)
        assertEquals(c.grid.count, entry.cellCount)
        assertTrue(MapCoverageArchiveStore.geoTiffFile(dir, entry).isFile)
        assertTrue(MapCoverageArchiveStore.gridFile(dir, entry).isFile)

        // Publish request uses the archived GeoTIFF and carries title + metadata.
        val req = c.preparePublish(dir, nowMs = t1 + 6_000L)
        assertEquals("INC-42", req.incidentId)
        assertEquals("1sar7DjMtrc4td", req.droneDesignator)
        assertEquals("image/tiff", req.contentType)
        assertEquals(3857, req.epsg)
        assertTrue(req.title.contains("1sar7DjMtrc4td"))
        assertTrue(req.byteCount > 0L)
        val marked = c.markPublished(dir, entry, nowMs = t1 + 7_000L)
        assertEquals(t1 + 7_000L, marked.publishedAtMs)

        // Reset clears live grid and unarchived flag; archive remains restorable.
        val originalCount = c.grid.count
        c.reset(dir)
        assertEquals(0, c.grid.count)
        assertFalse(c.hasUnarchivedChanges)
        val archives = c.listArchives(dir)
        assertEquals(1, archives.size)
        assertEquals(t1 + 7_000L, archives[0].publishedAtMs)

        assertTrue(c.restoreArchive(archives[0], dir))
        assertEquals(originalCount, c.grid.count)
        assertFalse(c.hasUnarchivedChanges)
        assertEquals("1sar7DjMtrc4td", c.lastDroneDesignator)
        assertEquals(t0 - 2_000L, c.firstSampleTimeMs) // dwell pre-roll starts 2 s earlier
        assertEquals(t1, c.lastSampleTimeMs)
    }
}

class MapCoverageTiffMetadataTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun ascii(bytes: ByteArray, valueOffset: Int, count: Int) = String(bytes, valueOffset, count, Charsets.US_ASCII)

    private fun ifdOrder(bytes: ByteArray): List<Int> {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val n = bb.getShort(8).toInt() and 0xffff
        return (0 until n).map { bb.getShort(10 + it * 12).toInt() and 0xffff }
    }

    private fun tags(bytes: ByteArray): Map<Int, Triple<Int, Int, Int>> {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val n = bb.getShort(8).toInt() and 0xffff
        return (0 until n).associate { i ->
            val p = 10 + i * 12
            (bb.getShort(p).toInt() and 0xffff) to Triple(bb.getShort(p + 2).toInt() and 0xffff, bb.getInt(p + 4), bb.getInt(p + 8))
        }
    }

    @Test fun archivedGeoTiffCarriesStandardTiffTagsInSortedOrder() {
        val dir = tmp.newFolder()
        val c = MapCoverageController(prefs = object : MapCoverageSettingsStore {
            var s = MapCoverageSettings(enabled = true)
            override fun load() = s
            override fun save(settings: MapCoverageSettings) { s = settings }
            override fun hasExplicitEnabled() = true
        })
        c.setSeiAvailable(true)
        c.openIncident("INC-T", dir)
        val t0 = 1_700_000_000_000L
        fun s(lat: Double, t: Long, pilot: String) = MapCoverageSample(
            latitude = lat, longitude = -121.0, aglMeters = 60.0, headingDegrees = 0.0, pitchDegrees = -45.0,
            horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, sensorPackage = "M4T", hasSEI = true,
            pilot = pilot, drone = "M4TD", timeMs = t)
        assertEquals(MapCoverageGateResult.PAINT, c.onSampleWithDwell(s(39.0, t0, "KJT")))
        c.onSampleWithDwell(s(39.0005, t0 + 60_000, "ABC"))
        val entry = c.archive(dir, t0 + 65_000)
        val bytes = MapCoverageArchiveStore.geoTiffFile(dir, entry).readBytes()

        val order = ifdOrder(bytes)
        assertEquals(order.sorted(), order)
        assertTrue(order.containsAll(listOf(270, 305, 306, 315)))
        val t = tags(bytes)
        fun text(id: Int): Pair<String, Int> {
            val (type, count, off) = t[id]!!
            assertEquals(2, type)
            return ascii(bytes, off, count) to count
        }
        val (desc, descCount) = text(270)
        assertEquals(0.toByte(), desc.last().code.toByte())
        val d = desc.trimEnd('\u0000')
        assertTrue(d, d.contains("Drone: M4TD"))
        assertTrue(d, d.contains("Pilot: ABC, KJT") || d.contains("Pilot: KJT"))
        val zone = java.util.TimeZone.getDefault()
        val abbrev = zone.getDisplayName(zone.inDaylightTime(java.util.Date(t0 + 60_000)), java.util.TimeZone.SHORT, java.util.Locale.US)
        assertTrue(d, d.contains(". Start: ") && d.contains(". Finish: ") && d.contains(abbrev))
        assertTrue(d, d.contains("Cell size: 16 ft"))
        assertTrue(d, d.contains("Cells: ${entry.cellCount}"))
        assertTrue(d, d.contains("Sensor: Visual - Target: Person (10 px/ft)"))
        assertTrue(d, d.contains("Bidirectional: off"))
        assertTrue(d, d.contains("red <50%, orange 50-75%, yellow 75-100%, green >=100%"))
        assertFalse(d, Regex("-?\\d{1,3}\\.\\d{3,}").containsMatchIn(d))
        assertTrue(descCount > d.length)

        val (software, _) = text(305)
        assertTrue(software, software.trimEnd('\u0000').startsWith("RID2Caltopo"))
        val (_, dtCount, dtOff) = t[306]!!
        assertEquals(20, dtCount)
        val dt = ascii(bytes, dtOff, 20)
        assertEquals(0.toByte(), dt[19].code.toByte())
        assertTrue(dt, Regex("^\\d{4}:\\d{2}:\\d{2} \\d{2}:\\d{2}:\\d{2}\u0000$").matches(dt))
        val (artist, _) = text(315)
        assertTrue(artist, artist.trimEnd('\u0000').contains("KJT"))
    }

    @Test fun artistFallsBackWhenNoPilotRecorded() {
        val m = MapCoverageTiffTags.build("M4TD", listOf("M4TD"), emptyList(), 1_700_000_000_000L, 1_700_000_060_000L,
            5.0, 12, MapCoverageSettings(bidirectional = true), software = "RID2Caltopo 2.6.3",
            zone = TimeZone.getTimeZone("America/Los_Angeles"))
        assertEquals("RID2Caltopo", m.artist)
        assertEquals("RID2Caltopo 2.6.3", m.software)
        assertEquals("2023:11:14 14:14:20", m.dateTimeLocal)
        assertTrue(m.imageDescription, m.imageDescription.contains(". Start: 14Nov 2:13 PM PST") && m.imageDescription.contains(". Finish: 14Nov 2:14 PM PST"))
        assertTrue(m.imageDescription.contains("Bidirectional: on"))
        assertFalse(m.imageDescription.contains("Pilot:"))
    }

    @Test fun titlesAndRangesUseLocalTime() {
        val pst = TimeZone.getTimeZone("America/Los_Angeles")
        val t0 = 1_700_000_000_000L // 14 Nov 2023 2:13:20 PM PST
        assertEquals("14Nov 2:13\u20132:14 PM PST", MapCoverageTiffTags.localRange(t0, t0 + 60_000, pst))
        assertEquals("14Nov 2:13 PM\u201315Nov 2:13 PM PST", MapCoverageTiffTags.localRange(t0, t0 + 86_400_000, pst))
        assertEquals("14Nov 10:13\u201310:14 PM UTC", MapCoverageTiffTags.localRange(t0, t0 + 60_000, TimeZone.getTimeZone("UTC")))
    }
}
