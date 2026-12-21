package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Calendar
import java.util.TimeZone

class MapCoverageRestoreResetTest {
    @get:Rule val tmp = TemporaryFolder()

    private class MemStore : MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled = true)
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings }
        override fun hasExplicitEnabled() = true
    }

    private fun sample(lat: Double = 39.0, t: Long, drone: String = "M4TD") = MapCoverageSample(
        latitude = lat, longitude = -121.0, aglMeters = 60.0, headingDegrees = 0.0, pitchDegrees = -45.0,
        horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, sensorPackage = "M4T", hasSEI = true,
        pilot = "KJT", drone = drone, timeMs = t)

    private fun localMs(zone: TimeZone, y: Int, mo: Int, d: Int, h: Int, mi: Int): Long =
        Calendar.getInstance(zone).apply { clear(); set(y, mo - 1, d, h, mi, 0) }.timeInMillis

    @Test fun resetWarningStateTracksUnarchivedChanges() {
        val dir = tmp.newFolder("clues")
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true)
        c.openIncident("INC-R", dir)
        assertFalse(c.hasUnarchivedChanges)
        assertEquals(MapCoverageGateResult.PAINT, c.onSampleWithDwell(sample(t = 1_000_000L)))
        assertTrue("painted cells not yet saved", c.hasUnarchivedChanges)
        c.archive(dir, nowMs = 1_100_000L)
        assertFalse("saved coverage needs no warning", c.hasUnarchivedChanges)
        c.onSampleWithDwell(sample(lat = 39.0005, t = 1_200_000L))
        assertTrue("new painting after save needs warning again", c.hasUnarchivedChanges)
        c.reset(dir)
        assertFalse(c.hasUnarchivedChanges)
        assertEquals(0, c.grid.count)
    }

    @Test fun restoreListLabelShowsDroneAndLocalTimeRange() {
        val zone = TimeZone.getTimeZone("America/Los_Angeles")
        val start = localMs(zone, 2026, 12, 19, 6, 4)
        val end = localMs(zone, 2026, 12, 19, 6, 12)
        val entry = MapCoverageArchiveEntry(
            archiveId = "a", incidentId = "INC-R", droneDesignator = "M4TD", drones = listOf("M4TD"), pilots = emptyList(),
            startTimeMs = start, endTimeMs = end, archivedAtMs = end, cellCount = 142,
            geoTiffFileName = "a.tif", gridFileName = "a.grid.json", geoTiffBytes = 1,
        )
        assertEquals("M4TD \u00b7 Dec 19, 6:04\u20136:12 AM (142 cells) \u00b7 Visual",
            MapCoverageArchiveLabel.format(entry, zone, nowMs = localMs(zone, 2026, 12, 20, 9, 0)))
        // Same local day as "now": no date prefix. Times are in the given (device) zone.
        assertEquals("M4TD \u00b7 6:04\u20136:12 AM (142 cells) \u00b7 Visual", MapCoverageArchiveLabel.format(entry, zone, nowMs = end))
        val utc = MapCoverageArchiveLabel.format(entry, TimeZone.getTimeZone("UTC"), nowMs = end)
        assertTrue(utc, utc.startsWith("M4TD \u00b7 2:04\u20132:12 PM"))
    }

    @Test fun restoreBringsArchivedCoverageBackVisibleAndClean() {
        val dir = tmp.newFolder("clues")
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true)
        c.openIncident("INC-R", dir)
        val t0 = 1_700_000_000_000L
        c.onSampleWithDwell(sample(t = t0))
        c.onSampleWithDwell(sample(lat = 39.0005, t = t0 + 60_000L))
        val saved = c.archive(dir, nowMs = t0 + 70_000L)
        val count = c.grid.count
        c.reset(dir)
        assertEquals(0, c.grid.count)

        // After a restart, the incident reopens with the saved archive listed newest first.
        val c2 = MapCoverageController(MemStore())
        c2.openIncident("INC-R", dir)
        val list = c2.listArchives(dir)
        assertEquals(1, list.size)
        assertEquals(saved.archiveId, list[0].archiveId)
        assertEquals("M4TD", list[0].droneDesignator)

        assertTrue(c2.restoreArchive(list[0], dir))
        assertEquals(count, c2.grid.count)
        assertFalse(c2.hasUnarchivedChanges)
        assertTrue("restored cells are visible while the toggle is on", c2.settings.enabled && c2.displayVisible)
        assertEquals(t0 - 2_000L, c2.firstSampleTimeMs) // dwell pre-roll starts 2 s earlier
        assertEquals(t0 + 60_000L, c2.lastSampleTimeMs)

        // Restored coverage survives a restart.
        val c3 = MapCoverageController(MemStore())
        c3.openIncident("INC-R", dir)
        assertEquals(count, c3.grid.count)
    }
}
