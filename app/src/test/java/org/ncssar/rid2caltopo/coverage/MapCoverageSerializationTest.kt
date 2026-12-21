package org.ncssar.rid2caltopo.coverage

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MapCoverageSerializationTest {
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

    private fun painted(): MapCoverageController {
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true)
        c.openIncident("INC-S", tmp.newFolder())
        c.onSampleWithDwell(sample(t = 1_000_000L))
        c.onSampleWithDwell(sample(lat = 39.0005, t = 1_060_000L))
        return c
    }

    @Test fun gridJsonUsesCanonicalKeysAndRoundTrips() {
        val c = painted()
        assertTrue(c.grid.count > 0)
        val json = c.grid.encoded()
        val o = JsonParser.parseString(json).asJsonObject
        for (k in listOf("version", "cellSizeMeters", "originLatitude", "originLongitude", "hasOrigin", "cells")) assertTrue("missing $k", o.has(k))
        val cell0 = o.getAsJsonArray("cells")[0].asJsonObject
        for (k in listOf("x", "y", "c")) assertTrue("missing cell key $k", cell0.has(k))
        val inner = cell0.getAsJsonObject("c")
        for (k in listOf("bestPixelsPerFoot", "sensorPackage", "sectorMask", "pilots", "drones")) assertTrue("missing $k", inner.has(k))
        val copy = MapCoverageGrid()
        copy.load(json)
        assertEquals(c.grid.count, copy.count)
        assertEquals(json, copy.encoded())
    }

    @Test fun archiveMetadataUsesCanonicalKeysAndRoundTrips() {
        val dir = tmp.newFolder("clues")
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true)
        c.openIncident("INC-M", dir)
        c.onSampleWithDwell(sample(t = 1_000_000L))
        val entry = c.archive(dir, nowMs = 1_100_000L)
        val meta = MapCoverageArchiveStore.archivesDirectory(dir, "INC-M").listFiles { f -> f.name.endsWith(".meta.json") }!!.single()
        val o = JsonParser.parseString(meta.readText()).asJsonObject
        for (k in listOf("archiveId", "incidentId", "droneDesignator", "drones", "pilots", "startTimeMs", "endTimeMs",
            "archivedAtMs", "cellCount", "geoTiffFileName", "gridFileName", "geoTiffBytes", "sensorMode")) assertTrue("missing $k", o.has(k))
        val listed = c.listArchives(dir).single()
        assertEquals(entry, listed)
    }

    @Test fun readsReleaseRenamedGridAndMetadataFromBuilds496And497() {
        val c = painted()
        val canonical = c.grid.encoded()
        val o = JsonParser.parseString(canonical).asJsonObject
        // Shape written by the minified 496/497 release: version and cellSizeMeters dropped, keys renamed.
        val renamed = com.google.gson.JsonObject()
        renamed.add("a", o.get("originLatitude"))
        renamed.add("b", o.get("originLongitude"))
        renamed.add("c", o.get("hasOrigin"))
        val cells = com.google.gson.JsonArray()
        for (e in o.getAsJsonArray("cells")) {
            val sc = e.asJsonObject
            val inner = sc.getAsJsonObject("c")
            val ni = com.google.gson.JsonObject()
            val map = linkedMapOf("bestPixelsPerFoot" to "a", "sensorPackage" to "b", "sectorMask" to "c", "pilots" to "d",
                "drones" to "e", "passPeaks" to "f", "passLastSeenMs" to "g", "passStartHeading" to "h", "passActivePeak" to "i", "passActive" to "j")
            for ((k, v) in inner.entrySet()) ni.add(map[k] ?: k, v)
            val n = com.google.gson.JsonObject()
            n.add("a", sc.get("x")); n.add("b", sc.get("y")); n.add("c", ni)
            cells.add(n)
        }
        renamed.add("d", cells)
        val loaded = MapCoverageGrid()
        loaded.load(renamed.toString())
        assertEquals(c.grid.count, loaded.count)
        // Release files have no time range; compare grid content without it.
        loaded.firstSampleTimeMs = c.grid.firstSampleTimeMs
        loaded.lastSampleTimeMs = c.grid.lastSampleTimeMs
        assertEquals(canonical, loaded.encoded())

        val metaRenamed = """{"a":"id1","b":"INC","c":"M4TD","d":["M4TD"],"e":["KJT"],"f":1,"g":2,"h":3,"i":4,"j":"id1.tif","k":"id1.grid.json","l":10,"p":"ir"}"""
        val entry = com.google.gson.Gson().fromJson(MapCoverageJsonCompat.archiveMeta(metaRenamed), MapCoverageArchiveEntry::class.java)
        assertEquals("id1", entry.archiveId)
        assertEquals("id1.grid.json", entry.gridFileName)
        assertEquals("ir", entry.sensorMode)
        assertEquals(4, entry.cellCount)
    }

    @Test fun unsavedStateComparesContentNotCellCountAfterReload() {
        val dir = tmp.newFolder("clues")
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true)
        c.openIncident("INC-U", dir)
        c.onSampleWithDwell(sample(t = 1_000_000L))
        c.onSampleWithDwell(sample(lat = 39.0005, t = 1_060_000L))
        val savedCount = c.grid.count
        c.archive(dir, nowMs = 1_100_000L)
        c.save(dir)
        // Reload unchanged: saved.
        val same = MapCoverageController(MemStore())
        same.openIncident("INC-U", dir)
        assertEquals(savedCount, same.grid.count)
        assertFalse(same.hasUnarchivedChanges)
        // Replace content with a different area but the same number of cells.
        c.reset(dir)
        c.onSampleWithDwell(sample(lat = 39.01, t = 2_000_000L))
        c.onSampleWithDwell(sample(lat = 39.0105, t = 2_060_000L))
        assertEquals(savedCount, c.grid.count)
        c.save(dir)
        val changed = MapCoverageController(MemStore())
        changed.openIncident("INC-U", dir)
        assertEquals(savedCount, changed.grid.count)
        assertTrue("same cell count but different cells must be unsaved", changed.hasUnarchivedChanges)
    }
}

class MapCoverageTimeRangePersistenceTest {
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

    @Test fun sampleTimeRangeSurvivesSaveReloadAndArchiveKeepsRange() {
        val dir = tmp.newFolder()
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true)
        c.openIncident("INC-T", dir)
        c.onSampleWithDwell(sample(t = 1_000_000L))
        c.onSampleWithDwell(sample(lat = 39.0005, t = 1_060_000L))
        assertEquals(998_000L, c.firstSampleTimeMs)
        assertEquals(1_060_000L, c.lastSampleTimeMs)
        c.save(dir)
        val file = java.io.File(dir, MapCoverageStore.fileName("INC-T"))
        val o = JsonParser.parseString(file.readText()).asJsonObject
        assertEquals(998_000L, o.get("firstSampleTimeMs").asLong)
        assertEquals(1_060_000L, o.get("lastSampleTimeMs").asLong)

        // Not archived: reload must still know the range.
        val c2 = MapCoverageController(MemStore())
        c2.openIncident("INC-T", dir)
        assertEquals(998_000L, c2.firstSampleTimeMs)
        assertEquals(1_060_000L, c2.lastSampleTimeMs)
        val archivedAt = 5_000_000L
        val entry = c2.archive(dir, archivedAt)
        assertEquals(998_000L, entry.startTimeMs)
        assertEquals(1_060_000L, entry.endTimeMs)
        assertTrue(entry.startTimeMs < entry.endTimeMs)
        assertNotEquals(archivedAt, entry.startTimeMs)

        // Archived and reloaded: still clean, range preserved, publish keeps it.
        val c3 = MapCoverageController(MemStore())
        c3.openIncident("INC-T", dir)
        assertFalse(c3.hasUnarchivedChanges)
        assertEquals(998_000L, c3.firstSampleTimeMs)
        assertEquals(1_060_000L, c3.lastSampleTimeMs)
        val req = c3.preparePublish(dir, 6_000_000L)
        assertEquals(entry.archiveId, req.archiveId)
        val again = c3.listArchives(dir).first { it.archiveId == entry.archiveId }
        assertEquals(998_000L, again.startTimeMs)
        assertEquals(1_060_000L, again.endTimeMs)
    }

    @Test fun olderGridFileWithoutRangeFallsBackToArchiveTimes() {
        val dir = tmp.newFolder()
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true)
        c.openIncident("INC-O", dir)
        c.onSampleWithDwell(sample(t = 1_000_000L))
        c.onSampleWithDwell(sample(lat = 39.0005, t = 1_060_000L))
        val entry = c.archive(dir, 2_000_000L)
        c.save(dir)
        // Simulate files written by an older build: strip the range from the grid file and the marker.
        for (f in dir.listFiles()!!.filter { it.name.startsWith("coverage-INC-O") && it.name.endsWith(".json") }) {
            val o = JsonParser.parseString(f.readText()).asJsonObject
            o.remove("firstSampleTimeMs"); o.remove("lastSampleTimeMs")
            f.writeText(o.toString())
        }
        val c2 = MapCoverageController(MemStore())
        c2.openIncident("INC-O", dir)
        assertFalse(c2.hasUnarchivedChanges)
        assertEquals(entry.startTimeMs, c2.firstSampleTimeMs)
        assertEquals(entry.endTimeMs, c2.lastSampleTimeMs)
        assertEquals(998_000L, c2.firstSampleTimeMs)
    }
}
