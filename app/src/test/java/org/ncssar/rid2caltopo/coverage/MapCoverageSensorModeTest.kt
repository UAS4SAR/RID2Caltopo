package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MapCoverageSensorModeTest {
    @get:Rule val tmp = TemporaryFolder()

    private class MemStore : MapCoverageSettingsStore {
        var s = MapCoverageSettings(enabled = true)
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings }
        override fun hasExplicitEnabled() = true
    }

    private fun sample(lat: Double = 39.0, t: Long, sensor: MapCoverageSensor) = MapCoverageSample(
        latitude = lat, longitude = -121.0, aglMeters = 60.0, headingDegrees = 0.0, pitchDegrees = -45.0,
        horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, sensor = sensor, sensorPackage = "M4T", hasSEI = true,
        pilot = "KJT", drone = "M4TD", timeMs = t)

    private fun controller(dir: File, id: String = "INC-M") = MapCoverageController(MemStore()).also {
        it.setSeiAvailable(true); it.openIncident(id, dir)
    }

    @Test fun visualAndIrFramesGoToSeparateGrids() {
        val dir = tmp.newFolder("clues")
        val c = controller(dir)
        c.onSampleWithDwell(sample(t = 1_000_000L, sensor = MapCoverageSensor.WIDE))
        c.onSampleWithDwell(sample(lat = 39.0004, t = 1_001_000L, sensor = MapCoverageSensor.ZOOM))
        val visualAfterVisible = c.cellCount(CoverageSensorMode.VISUAL)
        assertTrue(visualAfterVisible > 0)
        assertEquals(0, c.cellCount(CoverageSensorMode.IR))
        c.onSampleWithDwell(sample(lat = 39.01, t = 1_002_000L, sensor = MapCoverageSensor.IR))
        val ir = c.cellCount(CoverageSensorMode.IR)
        assertTrue(ir > 0)
        assertEquals("IR frames never change Visual cells", visualAfterVisible, c.cellCount(CoverageSensorMode.VISUAL))
        for ((_, _, cell) in c.gridFor(CoverageSensorMode.VISUAL).snapshotCells()) assertEquals(0.0, cell.bestPixelsPerFoot[2], 0.0)
        for ((_, _, cell) in c.gridFor(CoverageSensorMode.IR).snapshotCells()) {
            assertEquals(0.0, cell.bestPixelsPerFoot[0], 0.0); assertEquals(0.0, cell.bestPixelsPerFoot[1], 0.0)
        }
        c.onSampleWithDwell(sample(lat = 39.02, t = 1_003_000L, sensor = MapCoverageSensor.WIDE))
        assertEquals("Visual frames never change IR cells", ir, c.cellCount(CoverageSensorMode.IR))
    }

    @Test fun unarchivedChangesAndResetArePerMode() {
        val dir = tmp.newFolder("clues")
        val c = controller(dir)
        c.onSampleWithDwell(sample(t = 1_000_000L, sensor = MapCoverageSensor.WIDE))
        c.onSampleWithDwell(sample(lat = 39.01, t = 1_001_000L, sensor = MapCoverageSensor.IR))
        c.selectMode(CoverageSensorMode.VISUAL)
        c.archive(dir, nowMs = 1_100_000L)
        assertFalse(c.hasUnarchivedChanges(CoverageSensorMode.VISUAL))
        assertTrue(c.hasUnarchivedChanges(CoverageSensorMode.IR))
        c.selectMode(CoverageSensorMode.IR)
        val visual = c.cellCount(CoverageSensorMode.VISUAL)
        c.reset(dir)
        assertEquals(0, c.cellCount(CoverageSensorMode.IR))
        assertEquals("reset only clears the selected mode", visual, c.cellCount(CoverageSensorMode.VISUAL))
    }

    @Test fun autoSwitchFollowsActiveSensorOnlyWhenDisplayedModeIsEmpty() {
        val dir = tmp.newFolder("clues")
        val c = controller(dir)
        assertEquals(CoverageSensorMode.VISUAL, c.selectedMode)
        c.onSampleWithDwell(sample(t = 1_000_000L, sensor = MapCoverageSensor.IR))
        assertEquals("empty Visual + IR telemetry switches to IR", CoverageSensorMode.IR, c.selectedMode)
        c.onSampleWithDwell(sample(lat = 39.01, t = 1_001_000L, sensor = MapCoverageSensor.WIDE))
        assertEquals("camera transition IR -> Visual shows Visual", CoverageSensorMode.VISUAL, c.selectedMode)
        c.selectMode(CoverageSensorMode.VISUAL)
        assertEquals(CoverageSensorMode.VISUAL, c.selectedMode)
        c.onSampleWithDwell(sample(lat = 39.02, t = 1_002_000L, sensor = MapCoverageSensor.IR))
        assertEquals("camera transition Visual -> IR follows the camera over the manual choice", CoverageSensorMode.IR, c.selectedMode)
    }

    @Test fun archivesRecordModeAndRestoreSwitchesToIt() {
        val dir = tmp.newFolder("clues")
        val c = controller(dir)
        c.onSampleWithDwell(sample(t = 1_000_000L, sensor = MapCoverageSensor.WIDE))
        c.onSampleWithDwell(sample(lat = 39.01, t = 1_001_000L, sensor = MapCoverageSensor.IR))
        c.onSampleWithDwell(sample(lat = 39.0104, t = 1_002_000L, sensor = MapCoverageSensor.IR))
        c.selectMode(CoverageSensorMode.VISUAL)
        val v = c.archive(dir, nowMs = 1_100_000L)
        c.selectMode(CoverageSensorMode.IR)
        val i = c.archive(dir, nowMs = 1_100_000L)
        assertEquals("visual", v.sensorMode)
        assertEquals("ir", i.sensorMode)
        assertNotEquals("same-millisecond archives of both modes keep distinct ids", v.archiveId, i.archiveId)
        assertTrue(MapCoverageArchiveLabel.format(i, CoverageSensorMode.IR).endsWith(" \u00b7 IR"))
        c.reset(dir) // clears IR only
        c.selectMode(CoverageSensorMode.VISUAL)
        val visualBefore = c.cellCount(CoverageSensorMode.VISUAL)
        assertTrue(visualBefore > 0)
        assertTrue(c.restoreArchive(i, dir))
        assertEquals(CoverageSensorMode.IR, c.selectedMode)
        assertEquals(i.cellCount, c.cellCount(CoverageSensorMode.IR))
        assertEquals("restoring IR leaves Visual untouched", visualBefore, c.cellCount(CoverageSensorMode.VISUAL))
        // preparePublish for IR uses the IR archive.
        val req = c.preparePublish(dir)
        assertEquals(i.archiveId, req.archiveId)
        // Survives restart in separate files.
        val c2 = controller(dir)
        assertEquals(i.cellCount, c2.cellCount(CoverageSensorMode.IR))
    }

    @Test fun legacyArchiveWithoutSensorModeIsInferredAndRestored() {
        val dir = tmp.newFolder("clues")
        val c = controller(dir)
        c.onSampleWithDwell(sample(t = 1_000_000L, sensor = MapCoverageSensor.IR))
        c.selectMode(CoverageSensorMode.IR)
        val irEntry = c.archive(dir, nowMs = 1_100_000L)
        // Simulate an older build: strip sensorMode from the metadata.
        val meta = MapCoverageArchiveStore.metaFile(dir, irEntry)
        meta.writeText(meta.readText().replace(Regex(",?\\s*\"sensorMode\"\\s*:\\s*\"ir\""), ""))
        assertFalse(meta.readText().contains("sensorMode"))
        val legacy = MapCoverageArchiveStore.list(dir, "INC-M").first { it.archiveId == irEntry.archiveId }
        assertNull(legacy.sensorMode)
        assertEquals(CoverageSensorMode.IR, MapCoverageArchiveStore.sensorModeOf(dir, legacy))

        c.onSampleWithDwell(sample(lat = 39.01, t = 1_200_000L, sensor = MapCoverageSensor.WIDE))
        c.selectMode(CoverageSensorMode.VISUAL)
        val vEntry = c.archive(dir, nowMs = 1_300_000L)
        val vMeta = MapCoverageArchiveStore.metaFile(dir, vEntry)
        vMeta.writeText(vMeta.readText().replace(Regex(",?\\s*\"sensorMode\"\\s*:\\s*\"visual\""), ""))
        val legacyV = MapCoverageArchiveStore.list(dir, "INC-M").first { it.archiveId == vEntry.archiveId }
        assertNull(legacyV.sensorMode)
        assertEquals(CoverageSensorMode.VISUAL, MapCoverageArchiveStore.sensorModeOf(dir, legacyV))

        c.reset(dir)
        assertTrue(c.restoreArchive(legacy, dir))
        assertEquals(CoverageSensorMode.IR, c.selectedMode)
        assertTrue(c.cellCount(CoverageSensorMode.IR) > 0)
    }

    @Test fun legacyMixedIncidentFileIsSplitBySensor() {
        val dir = tmp.newFolder("clues")
        val mixed = MapCoverageGrid()
        mixed.setOriginIfNeeded(39.0, -121.0)
        mixed.observe(0, 0, MapCoverageSensor.WIDE, 12.0, 0.0, "M4T", "KJT", "M4TD")
        mixed.observe(1, 0, MapCoverageSensor.IR, 6.0, 0.0, "M4T", "KJT", "M4TD")
        mixed.observe(2, 0, MapCoverageSensor.ZOOM, 11.0, 0.0, "M4T", "KJT", "M4TD")
        mixed.observe(2, 0, MapCoverageSensor.IR, 5.0, 0.0, "M4T", "KJT", "M4TD")
        MapCoverageStore.save(mixed, dir, "INC-L")
        val c = controller(dir, "INC-L")
        assertEquals(2, c.cellCount(CoverageSensorMode.VISUAL))
        assertEquals(2, c.cellCount(CoverageSensorMode.IR))
        c.save(dir)
        assertTrue(MapCoverageStore.irFileExists(dir, "INC-L"))
    }

    @Test fun deterministicSheetIdsDifferPerModeAndFromDeviceMarker() {
        val v = MapCoveragePublisher.deterministicSheetId("dev-1", "MAP", CoverageSensorMode.VISUAL)
        val i = MapCoveragePublisher.deterministicSheetId("dev-1", "MAP", CoverageSensorMode.IR)
        assertNotEquals(v, i)
        assertNotEquals("dev-1", v); assertNotEquals("dev-1", i)
        assertEquals(java.util.UUID.nameUUIDFromBytes("rid2caltopo:coverage-sheet:dev-1:MAP:visual".toByteArray()).toString(), v)
        assertEquals(java.util.UUID.nameUUIDFromBytes("rid2caltopo:coverage-sheet:dev-1:MAP:ir".toByteArray()).toString(), i)
        assertEquals("56844d3c-de13-3846-8f85-8e1dad99ac07", v)
        assertEquals("ddcaa927-7d33-3f0f-afca-3c824ffca2ba", i)
    }

    @Test fun sheetTitlesAndLegendUseSpacedModeFormat() {
        assertEquals("Ken T.'s Tab Visual Coverage", MapCoveragePublisher.sheetTitle("Ken T.'s Tab", CoverageSensorMode.VISUAL))
        assertEquals("Ken T.'s Tab IR Coverage", MapCoveragePublisher.sheetTitle("Ken T.'s Tab", CoverageSensorMode.IR))
        assertEquals("RID2Caltopo Visual Coverage", MapCoveragePublisher.sheetTitle(null, CoverageSensorMode.VISUAL))
        assertEquals("RID2Caltopo IR Coverage", MapCoveragePublisher.sheetTitle("<unknown>", CoverageSensorMode.IR))
        val dir = tmp.newFolder("clues")
        val c = controller(dir)
        c.onSampleWithDwell(sample(t = 1_000_000L, sensor = MapCoverageSensor.IR))
        val g = c.gridFor(CoverageSensorMode.IR)
        val info = MapCoverageLegendInfo.build("a5pro", "M4TD", listOf("M4TD"), listOf("KJT"), 1_000_000L, 1_000_000L,
            g.cellSizeMeters, g, c.settings, sensorMode = CoverageSensorMode.IR)
        val lines = MapCoverageLegend.lines(info)
        assertEquals("a5pro IR Coverage", lines[0])
        assertTrue(lines.toString(), lines.contains("Sensor: IR - Target: Person (5 px/ft)"))
        assertTrue(lines.none { it.contains("39.") || it.contains("-121") })
    }

    private class RecTransport : MapCoveragePublisher.Transport {
        val calls = mutableListOf<String>()
        override fun post(path: String, json: org.json.JSONObject): MapCoveragePublisher.Response {
            calls += "POST $path"
            val r = if (path == MapCoveragePublisher.RENDERGEO_PATH) """{"id":"job-1"}""" else """{"id":"x"}"""
            return MapCoveragePublisher.Response(true, 200, org.json.JSONObject(r), null)
        }
        override fun get(path: String) = MapCoveragePublisher.Response(true, 200,
            org.json.JSONObject("""{"state":"done","image":{"id":"ABC","properties":{"maxZoom":14}}}"""), null)
        override fun delete(path: String): MapCoveragePublisher.Response {
            calls += "DELETE $path"; return MapCoveragePublisher.Response(true, 200, null, null)
        }
    }

    @Test fun republishAndRemoveTouchOnlyThatModesSheet() {
        val v = MapCoveragePublisher.deterministicSheetId("dev-1", "MAP", CoverageSensorMode.VISUAL)
        val i = MapCoveragePublisher.deterministicSheetId("dev-1", "MAP", CoverageSensorMode.IR)
        val sheets = listOf(MapCoveragePublisher.MapSheet(v, "a5pro Visual Coverage"), MapCoveragePublisher.MapSheet(i, "a5pro IR Coverage"))
        assertEquals(i, MapCoveragePublisher.matchExistingSheet(sheets.filterNot { it.id == v }, i, null, "a5pro IR Coverage"))
        assertEquals(v, MapCoveragePublisher.matchExistingSheet(sheets.filterNot { it.id == i }, v, null, "a5pro Visual Coverage"))
        val f = tmp.newFile("c.tif").apply { writeBytes(byteArrayOf(0x49, 0x49, 0x2A, 0x00, 1)) }
        val t = RecTransport()
        val out = MapCoveragePublisher.publish("MAP", f, "a5pro IR Coverage", null, t,
            targetSheetId = i, allowNullIdFallback = false, replaceExisting = true, pollIntervalMs = 1, sleep = {})
        assertTrue(out is MapCoveragePublisher.Outcome.Published)
        assertEquals(listOf("POST /api/v1/rendergeo", "DELETE /api/v1/map/MAP/MapGeoImage/$i", "POST /api/v1/map/MAP/MapGeoImage/$i"), t.calls)
        assertTrue(t.calls.none { it.contains(v) })
        val t2 = RecTransport()
        MapCoveragePublisher.remove("MAP", listOf(i), t2)
        assertEquals(listOf("DELETE /api/v1/map/MAP/MapGeoImage/$i"), t2.calls)
    }
}
