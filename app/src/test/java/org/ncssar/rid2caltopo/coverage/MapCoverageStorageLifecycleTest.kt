package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.GZIPInputStream

class MapCoverageStorageLifecycleTest {
    @get:Rule val tmp = TemporaryFolder()
    private val day = 24L * 60L * 60L * 1000L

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

    private fun makeIncident(dir: File, id: String): MapCoverageController {
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true)
        c.openIncident(id, dir)
        c.onSampleWithDwell(sample(t = 1_000_000L))
        c.onSampleWithDwell(sample(lat = 39.0005, t = 1_060_000L))
        c.archive(dir, 2_000_000L)
        c.save(dir)
        return c
    }

    private fun setIncidentMtime(dir: File, id: String, ms: Long, gz: Boolean = false) {
        for (suffix in listOf("", "-ir")) File(dir, "coverage-$id$suffix.json" + if (gz) ".gz" else "").setLastModified(ms)
    }

    @Test fun gzipArchiveIsStandardGzipAndLegacyGridStillReads() {
        val dir = tmp.newFolder()
        val c = makeIncident(dir, "INC-G")
        val entry = c.listArchives(dir).first()
        assertTrue(entry.gridFileName.endsWith(".grid.json.gz"))
        val adir = MapCoverageArchiveStore.archivesDirectory(dir, "INC-G")
        val gz = File(adir, entry.gridFileName)
        val bytes = gz.readBytes()
        assertEquals(0x1f, bytes[0].toInt() and 0xff); assertEquals(0x8b, bytes[1].toInt() and 0xff); assertEquals(8, bytes[2].toInt())
        val json = GZIPInputStream(gz.inputStream()).use { it.readBytes() }.toString(Charsets.UTF_8)
        assertTrue(json.contains("\"cells\""))
        val g = MapCoverageGrid()
        assertTrue(MapCoverageArchiveStore.loadGrid(g, dir, entry))
        assertEquals(c.grid.count, g.count)

        // Legacy uncompressed archive whose metadata names .grid.json.
        val legacy = File(adir, entry.gridFileName.removeSuffix(".gz"))
        legacy.writeText(json)
        gz.delete()
        val meta = MapCoverageArchiveStore.metaFile(dir, entry)
        meta.writeText(meta.readText().replace(entry.gridFileName, legacy.name))
        val legacyEntry = c.listArchives(dir).first()
        assertTrue(legacyEntry.gridFileName.endsWith(".grid.json"))
        val g2 = MapCoverageGrid()
        assertTrue(MapCoverageArchiveStore.loadGrid(g2, dir, legacyEntry))
        assertEquals(c.grid.count, g2.count)
    }

    @Test fun stage1GzipsUntouchedIncidentsSkippingActiveAndUnarchivesOnOpen() {
        val dir = tmp.newFolder()
        for (id in listOf("OLD", "ACTIVE", "RECENT")) makeIncident(dir, id)
        val now = 100 * day + 10_000_000_000L
        for (id in listOf("OLD", "ACTIVE")) setIncidentMtime(dir, id, now - 11 * day)
        setIncidentMtime(dir, "RECENT", now - 2 * day)
        val r = MapCoverageStorageLifecycle.run(dir, "ACTIVE", 10, 50, now)
        assertEquals(1, r.archivedIncidents)
        assertFalse(File(dir, "coverage-OLD.json").exists())
        assertTrue(File(dir, "coverage-OLD.json.gz").exists())
        assertTrue(File(dir, "coverage-ACTIVE.json").exists())
        assertTrue(File(dir, "coverage-RECENT.json").exists())
        val names = MapCoverageArchiveStore.archivesDirectory(dir, "OLD").list()!!.toList()
        assertTrue(names.any { it.endsWith(".grid.json.gz") })
        assertFalse(names.any { it.endsWith(".grid.json") })

        val c = MapCoverageController(MemStore())
        c.openIncident("OLD", dir)
        assertTrue(c.grid.count > 0)
        assertTrue(File(dir, "coverage-OLD.json").exists())
        assertFalse(File(dir, "coverage-OLD.json.gz").exists())
        assertFalse(c.hasUnarchivedChanges)
    }

    @Test fun stage2DeletesLongArchivedIncidentsOnly() {
        val dir = tmp.newFolder()
        for (id in listOf("GONE", "KEEP", "ACTIVE")) makeIncident(dir, id)
        val t0 = 1_000 * day
        for (id in listOf("GONE", "KEEP", "ACTIVE")) setIncidentMtime(dir, id, t0 - 11 * day)
        MapCoverageStorageLifecycle.run(dir, null, 10, 50, t0)
        for (id in listOf("GONE", "KEEP", "ACTIVE")) assertTrue(File(dir, "coverage-$id.json.gz").exists())
        setIncidentMtime(dir, "GONE", t0 - 51 * day, gz = true)
        setIncidentMtime(dir, "ACTIVE", t0 - 51 * day, gz = true)
        setIncidentMtime(dir, "KEEP", t0 - 20 * day, gz = true)
        val r = MapCoverageStorageLifecycle.run(dir, "ACTIVE", 10, 50, t0)
        assertEquals(1, r.deletedIncidents)
        assertFalse(File(dir, "coverage-GONE.json.gz").exists())
        assertFalse(MapCoverageArchiveStore.archivesDirectory(dir, "GONE").exists())
        assertTrue(File(dir, "coverage-KEEP.json.gz").exists())
        assertTrue(File(dir, "coverage-ACTIVE.json.gz").exists())
    }

    @Test fun totalCoverageBytes() {
        val dir = tmp.newFolder()
        assertEquals(0L, MapCoverageStorageLifecycle.totalCoverageBytes(dir))
        makeIncident(dir, "INC-B")
        File(dir, "other.txt").writeText("unrelated")
        val expected = dir.walkTopDown().filter { f ->
            f.isFile && generateSequence(f) { if (it.parentFile == dir) null else it.parentFile }.any { it.name.startsWith("coverage-") }
        }.sumOf { it.length() }
        assertTrue(expected > 0)
        assertEquals(expected, MapCoverageStorageLifecycle.totalCoverageBytes(dir))
    }
}

class MapCoverageMergeRestoreTest {
    private fun cell(ppf: DoubleArray, peaks: List<Double>? = null) = MapCoverageCell(bestPixelsPerFoot = ppf).also { c ->
        peaks?.let { c.passPeaks = it.toMutableList() }
    }

    private fun put(g: MapCoverageGrid, lat: Double, lon: Double, c: MapCoverageCell): Pair<Int, Int> {
        g.setOriginIfNeeded(lat, lon)
        val (ix, iy) = g.cellIndex(lat, lon)
        g.putCell(ix, iy, c)
        return ix to iy
    }

    @Test fun mergeSameOriginCombinesCellsDirectionsPassesAndTimes() {
        val a = MapCoverageGrid(); val b = MapCoverageGrid()
        val ca = cell(doubleArrayOf(1.0, 0.0, 0.0), listOf(1.0, 3.0)).also { it.sectorMask = 0b0001 }
        val (ix, iy) = put(a, 39.0, -121.0, ca)
        val cb = cell(doubleArrayOf(0.0, 2.0, 0.0), listOf(2.0, 5.0)).also { it.sectorMask = 0b1000 }
        b.setOriginIfNeeded(39.0, -121.0)
        b.putCell(ix, iy, cb)
        b.putCell(ix + 3, iy, cell(doubleArrayOf(4.0, 0.0, 0.0), listOf(4.0)))
        a.firstSampleTimeMs = 500; a.lastSampleTimeMs = 900
        b.firstSampleTimeMs = 100; b.lastSampleTimeMs = 700
        a.mergeFrom(b)
        assertEquals(2, a.count)
        val m = a.cell(ix, iy)!!
        assertEquals(1.0, m.bestPixelsPerFoot[0], 0.0)
        assertEquals(2.0, m.bestPixelsPerFoot[1], 0.0)
        assertEquals(0b1001, m.sectorMask)
        assertEquals(listOf(5.0, 3.0, 2.0, 1.0), m.passPeaks)
        assertEquals(100L, a.firstSampleTimeMs)
        assertEquals(900L, a.lastSampleTimeMs)
    }

    @Test fun mergeCapsPassPeaksAtEight() {
        val a = MapCoverageGrid(); val b = MapCoverageGrid()
        val (ix, iy) = put(a, 39.0, -121.0, cell(doubleArrayOf(1.0, 0.0, 0.0), listOf(9.0, 8.0, 7.0, 6.0, 5.0)))
        b.setOriginIfNeeded(39.0, -121.0)
        b.putCell(ix, iy, cell(doubleArrayOf(1.0, 0.0, 0.0), listOf(10.0, 4.0, 3.0, 2.0, 1.0)))
        a.mergeFrom(b)
        assertEquals(listOf(10.0, 9.0, 8.0, 7.0, 6.0, 5.0, 4.0, 3.0), a.cell(ix, iy)!!.passPeaks)
    }

    @Test fun mergeDifferentOriginProjectsCells() {
        val a = MapCoverageGrid()
        put(a, 39.0, -121.0, cell(doubleArrayOf(1.0, 0.0, 0.0), listOf(1.0)))
        val b = MapCoverageGrid()
        b.setOriginIfNeeded(39.009, -121.009)
        val (sx, sy) = b.cellIndex(39.0, -121.0)
        b.putCell(sx, sy, cell(doubleArrayOf(2.0, 0.0, 0.0), listOf(2.0)))
        val (fx0, fy0) = b.cellIndex(39.004, -121.0)
        b.putCell(fx0, fy0, cell(doubleArrayOf(3.0, 0.0, 0.0), listOf(3.0)))
        a.mergeFrom(b)
        fun near(ix: Int, iy: Int, v: Double): Boolean {
            for (dx in -1..1) for (dy in -1..1) if (a.cell(ix + dx, iy + dy)?.bestPixelsPerFoot?.get(0) == v) return true
            return false
        }
        assertEquals(3, a.count)
        val (ax, ay) = a.cellIndex(39.0, -121.0)
        assertTrue(near(ax, ay, 2.0))
        val (fx, fy) = a.cellIndex(39.004, -121.0)
        assertTrue(near(fx, fy, 3.0))
        assertEquals(1.0, a.cell(ax, ay)!!.bestPixelsPerFoot[0], 0.0)
    }
}
