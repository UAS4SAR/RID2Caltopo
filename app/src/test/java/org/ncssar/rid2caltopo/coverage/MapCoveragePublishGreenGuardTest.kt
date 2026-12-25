package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MapCoveragePublishGreenGuardTest {
    @get:Rule val tmp = TemporaryFolder()
    private class MemStore : MapCoverageSettingsStore {
        override fun load() = MapCoverageSettings(enabled = true)
        override fun save(settings: MapCoverageSettings) {}
    }

    private fun sample(lat: Double, t: Long, sensor: MapCoverageSensor, agl: Double) = MapCoverageSample(
        latitude = lat, longitude = -121.0, aglMeters = agl, headingDegrees = 0.0, pitchDegrees = -45.0,
        horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, sensorPackage = "M4T", hasSEI = true,
        pilot = "KJT", drone = "M4TD", timeMs = t, sensor = sensor,
    )

    private fun controller(id: String, dir: java.io.File) = MapCoverageController(MemStore()).also { it.setSeiAvailable(true); it.openIncident(id, dir) }

    @Test fun yellowOnlyGridIsDeclinedForPublishButStillArchives() {
        val dir = tmp.newFolder("clues")
        val c = controller("INC-Y", dir)
        c.selectMode(CoverageSensorMode.VISUAL)
        c.onSampleWithDwell(sample(39.0, 1_000_000L, MapCoverageSensor.WIDE, 60.0))
        assertTrue(c.cellCount(CoverageSensorMode.VISUAL) > 0)
        val saved = c.archiveSnapshot(dir, 1_050_000L)
        assertTrue(MapCoverageArchiveStore.geoTiffFile(dir, saved).isFile)
        val req = c.preparePublish(dir, CoverageSensorMode.VISUAL, 1_100_000L)
        assertFalse("yellow-only must be declined", c.publishHasGreenCoverage(dir, CoverageSensorMode.VISUAL, req.archiveId))
    }

    @Test fun greenGridPassesPublishGuard() {
        val dir = tmp.newFolder("clues")
        val c = controller("INC-G", dir)
        c.selectMode(CoverageSensorMode.VISUAL)
        c.onSampleWithDwell(sample(39.0, 1_000_000L, MapCoverageSensor.WIDE, 20.0))
        val req = c.preparePublish(dir, CoverageSensorMode.VISUAL, 1_100_000L)
        assertTrue(c.publishHasGreenCoverage(dir, CoverageSensorMode.VISUAL, req.archiveId))
    }

    @Test fun publishBothChecksEachModeSeparately() {
        val dir = tmp.newFolder("clues")
        val c = controller("INC-B", dir)
        c.onSampleWithDwell(sample(39.0, 1_000_000L, MapCoverageSensor.WIDE, 20.0))
        c.onSampleWithDwell(sample(39.01, 1_001_000L, MapCoverageSensor.IR, 150.0))
        assertTrue(c.cellCount(CoverageSensorMode.VISUAL) > 0 && c.cellCount(CoverageSensorMode.IR) > 0)
        val v = c.preparePublish(dir, CoverageSensorMode.VISUAL, 1_100_000L)
        val i = c.preparePublish(dir, CoverageSensorMode.IR, 1_100_001L)
        assertTrue(c.publishHasGreenCoverage(dir, CoverageSensorMode.VISUAL, v.archiveId))
        assertFalse(c.publishHasGreenCoverage(dir, CoverageSensorMode.IR, i.archiveId))
        assertEquals("Published Visual to CalTopo. IR failed: No green coverage to publish.",
            MapCoverageRuntime.publishBothSummary(mapOf(CoverageSensorMode.VISUAL to null, CoverageSensorMode.IR to "No green coverage to publish.")))
    }
}
