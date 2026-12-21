package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MapCoveragePublishBothTest {
    @get:Rule val tmp = TemporaryFolder()

    private class MemStore : MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled = true)
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings }
        override fun hasExplicitEnabled() = true
    }

    private fun sample(lat: Double, t: Long, sensor: MapCoverageSensor) = MapCoverageSample(
        latitude = lat, longitude = -121.0, aglMeters = 60.0, headingDegrees = 0.0, pitchDegrees = -45.0,
        horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, sensor = sensor, sensorPackage = "M4T", hasSEI = true,
        pilot = "KJT", drone = "M4TD", timeMs = t)

    @Test fun summaryReportsBothSuccessAndPartialFailures() {
        assertEquals("Published Visual and IR to CalTopo",
            MapCoverageRuntime.publishBothSummary(mapOf(CoverageSensorMode.VISUAL to null, CoverageSensorMode.IR to null)))
        val irFailed = MapCoverageRuntime.publishBothSummary(mapOf(CoverageSensorMode.VISUAL to null, CoverageSensorMode.IR to "Publish failed (HTTP 500)"))
        assertEquals("Published Visual to CalTopo. IR failed: Publish failed (HTTP 500)", irFailed)
        val visualFailed = MapCoverageRuntime.publishBothSummary(mapOf(CoverageSensorMode.VISUAL to "No coverage cells to publish.", CoverageSensorMode.IR to null))
        assertEquals("Published IR to CalTopo. Visual failed: No coverage cells to publish.", visualFailed)
        val bothFailed = MapCoverageRuntime.publishBothSummary(mapOf(CoverageSensorMode.VISUAL to "a", CoverageSensorMode.IR to "b"))
        assertEquals("Visual failed: a. IR failed: b", bothFailed)
    }

    @Test fun preparingOneModeDoesNotChangeTheDisplayedModeAndUsesThatModesGrid() {
        val dir = tmp.newFolder("clues")
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true); c.openIncident("INC-B", dir)
        c.onSampleWithDwell(sample(39.0, 1_000_000L, MapCoverageSensor.WIDE))
        c.onSampleWithDwell(sample(39.01, 1_001_000L, MapCoverageSensor.IR))
        assertTrue(c.cellCount(CoverageSensorMode.VISUAL) > 0 && c.cellCount(CoverageSensorMode.IR) > 0)
        c.selectMode(CoverageSensorMode.VISUAL)
        val ir = c.preparePublish(dir, CoverageSensorMode.IR, 1_100_000L)
        assertEquals(CoverageSensorMode.VISUAL, c.selectedMode)
        val visual = c.preparePublish(dir, CoverageSensorMode.VISUAL, 1_100_001L)
        assertEquals(CoverageSensorMode.VISUAL, c.selectedMode)
        assertNotEquals(ir.archiveId, visual.archiveId)
        assertTrue(ir.geoTiffFile.isFile && visual.geoTiffFile.isFile)
        val archives = c.listArchives(dir)
        assertEquals(CoverageSensorMode.IR, MapCoverageArchiveStore.sensorModeOf(dir, archives.first { it.archiveId == ir.archiveId }))
        assertEquals(CoverageSensorMode.VISUAL, MapCoverageArchiveStore.sensorModeOf(dir, archives.first { it.archiveId == visual.archiveId }))
        assertTrue(CoverageSensorMode.entries.all { c.cellCount(it) > 0 })
    }

    @Test fun bothButtonOnlyWhenBothModesHaveCoverage() {
        val dir = tmp.newFolder("clues")
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true); c.openIncident("INC-C", dir)
        c.onSampleWithDwell(sample(39.0, 1_000_000L, MapCoverageSensor.WIDE))
        assertFalse(CoverageSensorMode.entries.all { c.cellCount(it) > 0 })
        assertEquals("Publish Visual to CalTopo", "Publish ${c.selectedMode.displayName} to CalTopo")
        c.selectMode(CoverageSensorMode.IR)
        assertEquals("Publish IR to CalTopo", "Publish ${c.selectedMode.displayName} to CalTopo")
        assertEquals("Remove IR from CalTopo", "Remove ${c.selectedMode.displayName} from CalTopo")
    }
}
