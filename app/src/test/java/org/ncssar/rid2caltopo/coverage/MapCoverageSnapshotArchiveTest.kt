package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MapCoverageSnapshotArchiveTest {
    @get:Rule val tmp = TemporaryFolder()
    private val t0 = 1_700_000_000_000L

    private class MemStore : MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled = true)
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings }
        override fun hasExplicitEnabled() = true
    }

    private fun sample(lat: Double, t: Long, ir: Boolean) = MapCoverageSample(
        latitude = lat, longitude = -121.0, aglMeters = 60.0, headingDegrees = 0.0, pitchDegrees = -45.0,
        horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, sensor = if (ir) MapCoverageSensor.IR else MapCoverageSensor.WIDE,
        sensorPackage = "M4T", hasSEI = true, pilot = "KJT", drone = "M4TD", timeMs = t)

    private fun controller(dir: File, id: String, visual: Boolean, ir: Boolean): MapCoverageController {
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true)
        c.openIncident(id, dir)
        if (visual) {
            c.onSampleWithDwell(sample(39.0, t0, false))
            c.onSampleWithDwell(sample(39.0005, t0 + 60_000L, false))
        }
        if (ir) {
            c.onSampleWithDwell(sample(39.001, t0 + 120_000L, true))
            c.onSampleWithDwell(sample(39.0015, t0 + 300_000L, true))
        }
        return c
    }

    private fun unarchived(c: MapCoverageController, m: CoverageSensorMode) = c.hasUnarchivedChanges(m)

    @Test fun bothModesProduceOneCombinedSnapshotStampedWithLastSampleTime() {
        val dir = tmp.newFolder()
        val c = controller(dir, "INC-B", visual = true, ir = true)
        assertTrue(c.cellCount(CoverageSensorMode.VISUAL) > 0)
        assertTrue(c.cellCount(CoverageSensorMode.IR) > 0)
        val now = t0 + 9_000_000L
        val e = c.archiveSnapshot(dir, now)
        assertTrue(e.isBoth)
        assertEquals(t0 + 300_000L, e.archivedAtMs)
        assertNotEquals(now, e.archivedAtMs)
        assertEquals(t0 - 2_000L, e.startTimeMs) // dwell pre-roll starts 2 s earlier
        assertEquals(t0 + 300_000L, e.irEndTimeMs)
        assertFalse(unarchived(c, CoverageSensorMode.VISUAL))
        assertFalse(unarchived(c, CoverageSensorMode.IR))
        val list = c.listArchives(dir)
        assertEquals(1, list.size)
        assertTrue(MapCoverageArchiveLabel.format(list.first()).endsWith("Visual + IR"))
        // Re-archiving the same coverage state replaces the earlier snapshot: one archive on disk.
        val e2 = c.archiveSnapshot(dir, now)
        assertEquals(1, c.listArchives(dir).size)
        assertEquals(e2.archiveId, c.listArchives(dir).first().archiveId)
        // The replacement reuses the same stem (the old files were removed first), so no _2 copy is left.
        assertFalse(e2.archiveId.endsWith("_2"))
        val adir = adir0(dir, "INC-B")
        assertEquals(1, adir.listFiles()!!.count { it.name.endsWith(".meta.json") })
        assertEquals(2, adir.listFiles()!!.count { it.name.endsWith(".grid.json.gz") })
        assertEquals(2, adir.listFiles()!!.count { it.name.endsWith(".tif") })
        assertTrue(MapCoverageArchiveStore.gridFile(dir, e2).isFile)
        assertTrue(MapCoverageArchiveStore.loadModeGrid(MapCoverageGrid(), dir, e2, CoverageSensorMode.IR))
        assertEquals(
            "Archived ${e2.droneDesignator} (${"%,d".format(e2.cellCount)} Visual + ${"%,d".format(e2.irCellCount)} IR cells, " +
                "${(e2.geoTiffBytes + MapCoverageArchiveStore.geoTiffFile(dir, e2, CoverageSensorMode.IR).length() + 1023) / 1024} KB GeoTIFFs)",
            MapCoverageArchiveSummary.archived(dir, e2, CoverageSensorMode.VISUAL),
        )
    }

    private fun adir0(dir: File, id: String) = MapCoverageArchiveStore.archivesDirectory(dir, id)

    @Test fun repeatArchiveOfSingleModeLeavesOneArchiveAndChangedStateAddsOne() {
        val dir = tmp.newFolder()
        val c = controller(dir, "INC-D", visual = true, ir = false)
        c.archiveSnapshot(dir, t0 + 1)
        c.archiveSnapshot(dir, t0 + 2)
        c.archiveSnapshot(dir, t0 + 3)
        assertEquals(1, c.listArchives(dir).size)
        // Older duplicates already on disk are left alone by listing, and collapse on the next archive of that state.
        val only = c.listArchives(dir).first()
        val adir = MapCoverageArchiveStore.archivesDirectory(dir, "INC-D")
        java.io.File(adir, "dup.meta.json").writeText(MapCoverageArchiveStore.metaFile(dir, only).readText().replace(only.archiveId, "dup"))
        assertEquals(2, c.listArchives(dir).size)
        c.archiveSnapshot(dir, t0 + 4)
        assertEquals(1, c.listArchives(dir).size)
        // A changed coverage state is a new archive.
        c.onSampleWithDwell(sample(39.002, t0 + 600_000L, false))
        c.archiveSnapshot(dir, t0 + 5)
        assertEquals(2, c.listArchives(dir).size)
    }

    @Test fun statusLineStrings() {
        assertEquals("2,935 Visual + 2,149 IR cells (up to date) • 11 snapshots", coverageArchiveStatus(2935, 2149, false, 11))
        assertEquals("2,935 Visual + 2,149 IR cells (unarchived changes) • 1 snapshot", coverageArchiveStatus(2935, 2149, true, 1))
        assertEquals("2,149 IR cells (up to date)", coverageArchiveStatus(0, 2149, false, 0))
        assertEquals("No active cells • 3 snapshots", coverageArchiveStatus(0, 0, false, 3))
    }

    @Test fun singleModeSnapshotsAreStampedWithThatModesLastSampleTime() {
        val dir = tmp.newFolder()
        val v = controller(dir, "INC-V", visual = true, ir = false)
        val ve = v.archiveSnapshot(dir, t0 + 9_000_000L)
        assertFalse(ve.isBoth)
        assertEquals("visual", ve.sensorMode)
        assertEquals(t0 + 60_000L, ve.archivedAtMs)
        assertFalse(unarchived(v, CoverageSensorMode.VISUAL))

        val i = controller(dir, "INC-I", visual = false, ir = true)
        val ie = i.archiveSnapshot(dir, t0 + 9_000_000L)
        assertFalse(ie.isBoth)
        assertEquals("ir", ie.sensorMode)
        assertEquals(t0 + 300_000L, ie.archivedAtMs)
        assertFalse(unarchived(i, CoverageSensorMode.IR))
    }

    @Test fun restoreKeepsToTheSnapshotScope() {
        val dir = tmp.newFolder()
        val c = controller(dir, "INC-R", visual = true, ir = true)
        val both = c.archiveSnapshot(dir, t0 + 9_000_000L)
        c.selectMode(CoverageSensorMode.VISUAL)
        val visualOnly = c.archive(dir, t0 + 9_100_000L).also { assertEquals("visual", it.sensorMode) }
        c.selectMode(CoverageSensorMode.IR)
        val irOnly = c.archive(dir, t0 + 9_200_000L).also { assertEquals("ir", it.sensorMode) }
        c.selectMode(CoverageSensorMode.VISUAL)
        val vCount = c.cellCount(CoverageSensorMode.VISUAL)
        val iCount = c.cellCount(CoverageSensorMode.IR)

        // Visual snapshot leaves IR alone, even when IR is empty.
        c.reset(dir)
        assertEquals(0, c.cellCount(CoverageSensorMode.VISUAL))
        assertEquals(iCount, c.cellCount(CoverageSensorMode.IR))
        assertTrue(c.restoreArchive(visualOnly, dir))
        assertEquals(vCount, c.cellCount(CoverageSensorMode.VISUAL))
        assertEquals(iCount, c.cellCount(CoverageSensorMode.IR))

        // IR snapshot leaves Visual alone.
        c.selectMode(CoverageSensorMode.IR)
        c.reset(dir)
        c.selectMode(CoverageSensorMode.VISUAL)
        c.reset(dir)
        assertTrue(c.restoreArchive(irOnly, dir))
        assertEquals(iCount, c.cellCount(CoverageSensorMode.IR))
        assertEquals(0, c.cellCount(CoverageSensorMode.VISUAL))

        // Combined snapshot restores both.
        assertTrue(c.restoreArchive(both, dir))
        assertEquals(vCount, c.cellCount(CoverageSensorMode.VISUAL))
        assertEquals(iCount, c.cellCount(CoverageSensorMode.IR))
        assertEquals(t0 + 300_000L, c.gridFor(CoverageSensorMode.IR).lastSampleTimeMs)

        // Combined merge into populated modes keeps both populated.
        assertTrue(c.restoreArchive(both, dir, merge = true))
        assertEquals(vCount, c.cellCount(CoverageSensorMode.VISUAL))
        assertEquals(iCount, c.cellCount(CoverageSensorMode.IR))

        // Visual snapshot after reset of Visual only does not bring IR back from the archive, nor remove it.
        c.selectMode(CoverageSensorMode.VISUAL)
        c.reset(dir)
        assertTrue(c.restoreArchive(visualOnly, dir))
        assertEquals(iCount, c.cellCount(CoverageSensorMode.IR))
    }

    @Test fun legacySingleModeArchivesStillListAndRestore() {
        val dir = tmp.newFolder()
        val c = controller(dir, "INC-L", visual = true, ir = false)
        val e = c.archive(dir, t0 + 5_000L)
        val adir = MapCoverageArchiveStore.archivesDirectory(dir, "INC-L")
        // Legacy: uncompressed grid, metadata without sensorMode.
        val plain = File(adir, e.gridFileName.removeSuffix(".gz"))
        plain.writeText(MapCoverageArchiveStore.readGridText(File(adir, e.gridFileName)))
        File(adir, e.gridFileName).delete()
        val meta = MapCoverageArchiveStore.metaFile(dir, e)
        val text = meta.readText().replace("\"gridFileName\":\"${e.gridFileName}\"", "\"gridFileName\":\"${plain.name}\"")
            .replace(Regex(",?\"sensorMode\":\"visual\""), "")
        meta.writeText(text)
        val listed = c.listArchives(dir)
        assertEquals(1, listed.size)
        assertFalse(listed.first().isBoth)
        assertNull(listed.first().sensorMode)
        val n = c.cellCount(CoverageSensorMode.VISUAL)
        c.reset(dir)
        assertTrue(c.restoreArchive(listed.first(), dir))
        assertEquals(n, c.cellCount(CoverageSensorMode.VISUAL))
    }
}
