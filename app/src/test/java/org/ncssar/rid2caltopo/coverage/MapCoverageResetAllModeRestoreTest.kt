package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MapCoverageResetAllModeRestoreTest {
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

    private fun controller(dir: File, id: String): MapCoverageController {
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true)
        c.openIncident(id, dir)
        c.onSampleWithDwell(sample(39.0, t0, false))
        c.onSampleWithDwell(sample(39.0005, t0 + 60_000L, false))
        c.onSampleWithDwell(sample(39.001, t0 + 120_000L, true))
        c.onSampleWithDwell(sample(39.0015, t0 + 300_000L, true))
        return c
    }

    private val V = CoverageSensorMode.VISUAL
    private val IR = CoverageSensorMode.IR

    @Test fun resetAllClearsBothModesTimestampsAndUnarchivedFlags() {
        val dir = tmp.newFolder()
        val c = controller(dir, "INC-RA")
        assertTrue(c.cellCount(V) > 0)
        assertTrue(c.cellCount(IR) > 0)
        assertTrue(c.hasUnarchivedChanges(V))
        assertTrue(c.hasUnarchivedChanges(IR))
        c.resetAll(dir)
        assertEquals(0, c.cellCount(V))
        assertEquals(0, c.cellCount(IR))
        assertFalse(c.hasUnarchivedChanges(V))
        assertFalse(c.hasUnarchivedChanges(IR))
        val c2 = MapCoverageController(MemStore())
        c2.openIncident("INC-RA", dir)
        assertEquals("reset survives restart (Visual)", 0, c2.cellCount(V))
        assertEquals("reset survives restart (IR)", 0, c2.cellCount(IR))
    }

    @Test fun resetStillClearsOnlyTheSelectedMode() {
        val dir = tmp.newFolder()
        val c = controller(dir, "INC-RS")
        c.selectMode(IR)
        val visual = c.cellCount(V)
        c.reset(dir)
        assertEquals(0, c.cellCount(IR))
        assertEquals(visual, c.cellCount(V))
    }

    @Test fun modeScopedRestoreFromCombinedArchiveRestoresOnlyThatMode() {
        val dir = tmp.newFolder()
        val c = controller(dir, "INC-MR")
        val e = c.archiveSnapshot(dir, t0 + 400_000L)
        assertTrue(e.isBoth)
        val archivedVisual = c.cellCount(V)
        val archivedIr = c.cellCount(IR)
        c.resetAll(dir)
        // New IR coverage after the reset; restoring Visual only must leave it alone.
        c.onSampleWithDwell(sample(39.003, t0 + 600_000L, true))
        c.onSampleWithDwell(sample(39.0035, t0 + 700_000L, true))
        val irBefore = c.cellCount(IR)
        assertTrue(irBefore > 0)
        assertTrue(c.restoreArchive(e, dir, false, V))
        assertEquals(archivedVisual, c.cellCount(V))
        assertEquals("IR untouched by Visual-only restore", irBefore, c.cellCount(IR))
        assertFalse(c.hasUnarchivedChanges(V))
        assertTrue(c.hasUnarchivedChanges(IR))

        // And IR only, with Visual coverage present.
        c.resetAll(dir)
        c.onSampleWithDwell(sample(39.004, t0 + 800_000L, false))
        c.onSampleWithDwell(sample(39.0045, t0 + 900_000L, false))
        val visualBefore = c.cellCount(V)
        assertTrue(c.restoreArchive(e, dir, false, IR))
        assertEquals(archivedIr, c.cellCount(IR))
        assertEquals("Visual untouched by IR-only restore", visualBefore, c.cellCount(V))
    }

    @Test fun unfilteredRestoreOfCombinedArchiveStillRestoresBothModes() {
        val dir = tmp.newFolder()
        val c = controller(dir, "INC-MB")
        val e = c.archiveSnapshot(dir, t0 + 400_000L)
        val v = c.cellCount(V); val ir = c.cellCount(IR)
        c.resetAll(dir)
        assertTrue(c.restoreArchive(e, dir, false))
        assertEquals(v, c.cellCount(V))
        assertEquals(ir, c.cellCount(IR))
    }
}
