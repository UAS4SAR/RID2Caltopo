package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MapCoverageTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun sample(lat: Double = 39.0, lon: Double = -121.0, agl: Double? = 60.0, heading: Double = 0.0, pitch: Double = -90.0,
                       sei: Boolean = true, t: Long = 0, drone: String = "D1") = MapCoverageSample(
        latitude = lat, longitude = lon, aglMeters = agl, headingDegrees = heading, pitchDegrees = pitch,
        horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, sensorPackage = "M4T", hasSEI = sei,
        pilot = "P1", drone = drone, timeMs = t)

    private val on = MapCoverageSettings(enabled = true)
    private fun north(m: Double) = 39.0 + m / 111195.0

    @Test fun pitchGateDefaultAndConfigurable() {
        assertEquals(-20.0, MapCoverageSettings().pitchGateDegrees, 0.0)
        assertEquals(MapCoverageGateResult.PAINT, MapCoverageGate.evaluate(sample(pitch = -20.0), on))
        assertEquals(MapCoverageGateResult.PAINT, MapCoverageGate.evaluate(sample(pitch = -60.0), on))
        assertEquals(MapCoverageGateResult.PITCH_ABOVE_GATE, MapCoverageGate.evaluate(sample(pitch = -19.9), on))
        assertEquals(MapCoverageGateResult.PITCH_ABOVE_GATE, MapCoverageGate.evaluate(sample(pitch = 0.0), on))
        assertEquals(MapCoverageGateResult.PAINT, MapCoverageGate.evaluate(sample(pitch = -30.0), on.copy(pitchGateDegrees = -20.0)))
        assertEquals(MapCoverageGateResult.PITCH_ABOVE_GATE, MapCoverageGate.evaluate(sample(pitch = -60.0), on.copy(pitchGateDegrees = -70.0)))
    }

    @Test fun seiAndHeightAndToggleGates() {
        assertEquals(MapCoverageGateResult.NO_SEI, MapCoverageGate.evaluate(sample(sei = false), on))
        assertEquals(MapCoverageGateResult.INVALID_HEIGHT, MapCoverageGate.evaluate(sample(agl = null), on))
        assertEquals(MapCoverageGateResult.INVALID_HEIGHT, MapCoverageGate.evaluate(sample(agl = 0.0), on))
        assertEquals(MapCoverageGateResult.DISABLED, MapCoverageGate.evaluate(sample(), MapCoverageSettings(enabled = false)))
        val grid = MapCoverageGrid()
        assertEquals(MapCoverageGateResult.NO_SEI, MapCoverageBrush().process(sample(sei = false), grid, on))
        assertEquals(0, grid.count)
    }

    @Test fun nadirBrushPaintsCellsAndKeepsBest() {
        val grid = MapCoverageGrid(); val brush = MapCoverageBrush()
        assertEquals(MapCoverageGateResult.PAINT, brush.process(sample(), grid, on))
        assertTrue(grid.count > 5)
        val (ix, iy) = grid.cellIndex(39.0, -121.0)
        val c = grid.cell(ix, iy)!!
        assertTrue(c.bestPixelsPerFoot[0] > 0)
        assertEquals(listOf("P1"), c.pilots); assertEquals(listOf("D1"), c.drones); assertEquals("M4T", c.sensorPackage)
        val best = c.bestPixelsPerFoot[0]
        brush.process(sample(agl = 120.0, t = 1000), grid, on)
        assertEquals(best, grid.cell(ix, iy)!!.bestPixelsPerFoot[0], 1e-9)
        brush.process(sample(agl = 30.0, t = 2000), grid, on)
        assertTrue(grid.cell(ix, iy)!!.bestPixelsPerFoot[0] > best)
    }

    @Test fun stripBetweenUpdatesFillsGapOfFastPass() {
        val grid = MapCoverageGrid(); val brush = MapCoverageBrush()
        brush.process(sample(t = 0), grid, on)
        val first = grid.count
        brush.process(sample(lat = north(100.0), t = 1000), grid, on)
        assertTrue(grid.count > first * 2)
        val (mx, my) = grid.cellIndex(north(50.0), -121.0)
        assertNotNull(grid.cell(mx, my))
    }

    @Test fun gatedSampleBreaksStrip() {
        val grid = MapCoverageGrid(); val brush = MapCoverageBrush()
        brush.process(sample(t = 0), grid, on)
        brush.process(sample(pitch = -10.0, t = 500), grid, on)
        brush.process(sample(lat = north(100.0), t = 1000), grid, on)
        val (mx, my) = grid.cellIndex(north(50.0), -121.0)
        assertNull(grid.cell(mx, my))
    }

    @Test fun bidirectionalSectors() {
        val c = MapCoverageCell()
        assertFalse(c.bidirectionalCovered)
        c.sectorMask = c.sectorMask or 1
        assertFalse(c.bidirectionalCovered)
        c.sectorMask = c.sectorMask or (1 shl 2)
        assertFalse(c.bidirectionalCovered)
        c.sectorMask = c.sectorMask or (1 shl 6)
        assertTrue(c.bidirectionalCovered)
        assertEquals(15, MapCoverageCell.sectorForHeading(359.0))
        assertEquals(15, MapCoverageCell.sectorForHeading(-10.0))
    }

    @Test fun persistenceRoundTripPerIncidentAndReset() {
        val dir = tmp.newFolder("clues")
        val grid = MapCoverageGrid(); val brush = MapCoverageBrush()
        brush.process(sample(heading = 90.0), grid, on)
        val n = grid.count
        assertTrue(n > 0)
        MapCoverageStore.save(grid, dir, "INC/1")
        assertEquals("coverage-INC_1.json", MapCoverageStore.fileName("INC/1"))
        val loaded = MapCoverageGrid()
        assertTrue(MapCoverageStore.load(loaded, dir, "INC/1"))
        assertEquals(n, loaded.count)
        assertEquals(grid.originLatitude, loaded.originLatitude, 0.0)
        val cmp = compareBy<Triple<Int, Int, MapCoverageCell>>({ it.first }, { it.second })
        assertEquals(grid.snapshotCells().sortedWith(cmp), loaded.snapshotCells().sortedWith(cmp))
        assertFalse(MapCoverageStore.load(MapCoverageGrid(), dir, "INC2"))
        grid.reset()
        assertEquals(0, grid.count)
        assertFalse(grid.hasOrigin)
    }

    @Test fun resolutionColourIsTransparentWhenUnsearched() {
        val green = MapCoverageColor.rgba(20.0, 10.0)
        assertTrue(green.g > green.r); assertEquals(0.45, green.a, 0.0)
        val red = MapCoverageColor.rgba(1.0, 10.0)
        assertTrue(red.r > red.g)
        assertEquals(0, MapCoverageColor.argb(0.0, 10.0))
    }

    private class MemStore : MapCoverageSettingsStore {
        var s = MapCoverageSettings()
        var explicit = false
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings }
        override fun hasExplicitEnabled() = explicit
    }

    @Test fun controllerToggleSeiGateSettingsAndReset() {
        val store = MemStore().apply { explicit = true }
        val c = MapCoverageController(store)
        val dir: File = tmp.newFolder("clues2")
        assertFalse(c.toggleEnabled)
        assertNotNull(c.toggleUnavailableReason)
        assertFalse(c.setEnabled(true))
        assertFalse(c.settings.enabled)
        c.setSeiAvailable(true)
        assertTrue(c.setEnabled(true))
        assertTrue(store.s.enabled)
        c.setPitchGateDegrees(-30.0)
        assertEquals(-30.0, store.s.pitchGateDegrees, 0.0)
        c.setPitchGateDegrees(10.0) // out of range ignored
        assertEquals(-30.0, store.s.pitchGateDegrees, 0.0)
        c.setBidirectional(true)
        assertTrue(store.s.bidirectional)
        c.openIncident("A", dir)
        assertEquals(MapCoverageGateResult.PAINT, c.onSampleWithDwell(sample(pitch = -40.0)))
        assertTrue(c.grid.count > 0)
        c.setSeiAvailable(false)
        assertEquals(MapCoverageGateResult.NO_SEI, c.onSampleWithDwell(sample(t = 100)))
        c.save(dir)
        // Restart: a new controller loads the incident's coverage.
        val c2 = MapCoverageController(store)
        c2.openIncident("A", dir)
        assertEquals(c.grid.count, c2.grid.count)
        c2.reset(dir)
        val c3 = MapCoverageController(store)
        c3.openIncident("A", dir)
        assertEquals(0, c3.grid.count)
    }
}

class MapCoverageLowerHalfTest {
    private fun sample(lat: Double = 39.0, lon: Double = -121.0, agl: Double? = 60.0, heading: Double = 0.0, pitch: Double = -45.0,
                       t: Long = 0) = MapCoverageSample(
        latitude = lat, longitude = lon, aglMeters = agl, headingDegrees = heading, pitchDegrees = pitch,
        horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, sensorPackage = "M4T", hasSEI = true,
        pilot = "P1", drone = "D1", timeMs = t)

    private val on = MapCoverageSettings(enabled = true, viewDepth = 0.5) // former fixed centreline
    /** Cell at (east, north) metres from (39, -121). */
    private fun cellAt(grid: MapCoverageGrid, east: Double, north: Double) =
        grid.cellIndex(39.0 + north / 111195.0, -121.0 + east / (111195.0 * kotlin.math.cos(Math.toRadians(39.0))))
            .let { grid.cell(it.first, it.second) }

    @Test fun stationaryFramePaintsCentrelineDownToBottomEdge() {
        val grid = MapCoverageGrid(); val brush = MapCoverageBrush()
        val s = sample()
        assertEquals(MapCoverageGateResult.PAINT, brush.process(s, grid, on))
        val centre = brush.groundHit(s, 0.0, 0.0)!!
        val bottom = brush.groundHit(s, 0.0, -1.0)!!
        assertTrue(bottom.second < centre.second) // heading north: bottom edge is nearer, south of the centreline
        for (f in listOf(0.0, 0.25, 0.5, 0.75, 1.0)) {
            val n = centre.second + (bottom.second - centre.second) * f
            assertNotNull("lower half at fraction $f", cellAt(grid, 0.0, n))
        }
        // Nothing beyond the centreline toward the far edge.
        assertNull(cellAt(grid, 0.0, centre.second + 15.0))
    }

    @Test fun cellsNearBottomEdgeHaveHigherResolution() {
        val grid = MapCoverageGrid(); val brush = MapCoverageBrush()
        val s = sample()
        brush.process(s, grid, on)
        val centre = brush.groundHit(s, 0.0, 0.0)!!
        val bottom = brush.groundHit(s, 0.0, -1.0)!!
        val c = cellAt(grid, 0.0, centre.second)!!.bestPixelsPerFoot[0]
        val b = cellAt(grid, 0.0, bottom.second)!!.bestPixelsPerFoot[0]
        assertTrue("bottom $b > centreline $c", b > c)
    }

    @Test fun steepPitchPastNadirDoesNotPaintBackwardsOrBlowUp() {
        for (pitch in listOf(-80.0, -90.0)) {
            val grid = MapCoverageGrid(); val brush = MapCoverageBrush()
            val s = sample(pitch = pitch)
            assertEquals(MapCoverageGateResult.PAINT, brush.process(s, grid, on))
            assertTrue(grid.count > 5)
            assertTrue(grid.count < 5000)
            val bottom = brush.groundHit(s, 0.0, -1.0)!!
            assertTrue("bottom edge lands behind the drone at $pitch", bottom.second < 0)
            assertNotNull(cellAt(grid, 0.0, bottom.second / 2))
            // Nothing far ahead of the centreline.
            val centre = brush.groundHit(s, 0.0, 0.0)!!
            assertNull(cellAt(grid, 0.0, centre.second + 20.0))
            grid.snapshotCells().forEach { (_, _, c) -> assertTrue(c.bestPixelsPerFoot[0].isFinite()) }
        }
    }
}

class MapCoverageStatusTest {
    private class MemStore : MapCoverageSettingsStore {
        var s = MapCoverageSettings()
        var explicit = false
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings }
        override fun hasExplicitEnabled() = explicit
    }

    private fun sample(pitch: Double = -90.0, agl: Double? = 60.0, sei: Boolean = true, lat: Double = 39.0, t: Long = 0) =
        MapCoverageSample(latitude = lat, longitude = -121.0, aglMeters = agl, headingDegrees = 0.0, pitchDegrees = pitch,
            horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, hasSEI = sei, drone = "D1", timeMs = t)

    @Test fun defaultPitchGateIsMinus20AndConfigurable() {
        assertEquals(-20.0, MapCoverageSettings.DEFAULT_PITCH_GATE_DEGREES, 0.0)
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true)
        c.setEnabled(true)
        assertEquals(MapCoverageGateResult.PAINT, c.onSampleWithDwell(sample(pitch = -25.0)))
        assertEquals(MapCoverageGateResult.PITCH_ABOVE_GATE, c.onSampleWithDwell(sample(pitch = -15.0, t = 100)))
        c.setPitchGateDegrees(-10.0)
        assertEquals(MapCoverageGateResult.PAINT, c.onSampleWithDwell(sample(pitch = -15.0, t = 200)))
    }

    @Test fun liveStatusReasons() {
        val c = MapCoverageController(MemStore())
        assertNull(c.liveStatus())
        c.setSeiAvailable(true)
        c.setEnabled(true)
        assertEquals("Waiting for drone telemetry", c.liveStatus())
        c.onSampleWithDwell(sample(pitch = -8.0))
        assertEquals("Gimbal too shallow (-8°, need ≤ -20°)", c.liveStatus())
        c.onSampleWithDwell(sample(agl = null, t = 10))
        assertEquals("No terrain AGL", c.liveStatus())
        c.onSampleWithDwell(sample(t = 20))
        assertTrue(c.liveStatus()!!.startsWith("Active / Painting"))
        assertEquals("Waiting for drone telemetry", c.liveStatus(System.currentTimeMillis() + 10_000))
        c.setSeiAvailable(false)
        assertEquals("Waiting for telemetry", c.liveStatus()) // SEI seen earlier: shown as waiting
    }

    @Test fun weakResolutionStillVisible() {
        val c = MapCoverageController(MemStore())
        val cell = MapCoverageCell(bestPixelsPerFoot = doubleArrayOf(0.5, 0.0, 0.0))
        val argb = c.shadingArgb(cell)
        assertTrue((argb ushr 24) >= (0.30 * 255).toInt() - 1)
        assertEquals(0, c.shadingArgb(MapCoverageCell()))
    }

    @Test fun savedMinus45SettingIsKept() {
        val store = MemStore().apply { s = MapCoverageSettings(pitchGateDegrees = -45.0) }
        assertEquals(-45.0, MapCoverageController(store).settings.pitchGateDegrees, 0.0)
    }
}

class MapCoverageDefaultOnTest {
    private class Store(var s: MapCoverageSettings = MapCoverageSettings(), var explicit: Boolean = false) : MapCoverageSettingsStore {
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings; explicit = true }
        override fun hasExplicitEnabled() = explicit
    }
    private fun sample(sei: Boolean = true) = MapCoverageSample(latitude = 39.0, longitude = -121.0, aglMeters = 60.0,
        headingDegrees = 0.0, pitchDegrees = -90.0, horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0,
        hasSEI = sei, drone = "D1", timeMs = 0)

    @Test fun defaultsOnWhenSeiAvailable() {
        val store = Store()
        val c = MapCoverageController(store)
        assertFalse(c.active)
        c.setSeiAvailable(true)
        assertTrue(c.settings.enabled)
        assertTrue(c.active)
        assertEquals(MapCoverageGateResult.PAINT, c.onSampleWithDwell(sample()))
        assertTrue(c.grid.count > 0)
    }

    @Test fun explicitOffIsRespected() {
        val store = Store()
        val c = MapCoverageController(store)
        c.setSeiAvailable(true)
        assertTrue(c.setEnabled(false))
        c.setSeiAvailable(false)
        c.setSeiAvailable(true)
        assertFalse(c.settings.enabled)
        assertFalse(c.active)
        // Restart keeps the explicit off.
        val c2 = MapCoverageController(store)
        c2.setSeiAvailable(true)
        assertFalse(c2.active)
    }

    @Test fun quietWithoutSei() {
        val c = MapCoverageController(Store())
        assertFalse(c.active)
        assertNull(c.liveStatus())
        c.onSampleWithDwell(sample(sei = false))
        assertEquals(0, c.grid.count)
        assertNull(c.liveStatus())
        // Default on, but SEI disappears: inactive and no status.
        c.setSeiAvailable(true)
        assertNotNull(c.liveStatus())
        c.setSeiAvailable(false)
        assertFalse(c.active)
        assertEquals("Waiting for telemetry", c.liveStatus()) // SEI was seen earlier in the session
    }
}

class MapCoverageTelemetryLossTest {
    private class Store : MapCoverageSettingsStore {
        var s = MapCoverageSettings()
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings }
        override fun hasExplicitEnabled() = false
    }
    private fun sample(t: Long = 0) = MapCoverageSample(latitude = 39.0, longitude = -121.0, aglMeters = 60.0,
        headingDegrees = 0.0, pitchDegrees = -90.0, horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0,
        hasSEI = true, drone = "D1", timeMs = t)

    @Test fun paintedCoverageStaysVisibleWhenTelemetryStops() {
        val c = MapCoverageController(Store())
        c.setSeiAvailable(true)
        assertTrue(c.active)
        c.onSampleWithDwell(sample())
        assertTrue(c.grid.count > 0)
        c.setSeiAvailable(false)
        assertFalse(c.active)            // not recording
        assertTrue(c.displayVisible)     // but still shown
        assertTrue(c.grid.count > 0)
        assertEquals("Waiting for telemetry", c.liveStatus())
        // Repeated dropouts do not hide it.
        c.setSeiAvailable(true); c.setSeiAvailable(false)
        assertTrue(c.displayVisible)
        // Explicit toggle off hides it.
        c.setSeiAvailable(true)
        c.setEnabled(false)
        assertFalse(c.displayVisible)
    }

    @Test fun quietWhenSeiNeverSeenAndNothingPainted() {
        val c = MapCoverageController(Store())
        assertFalse(c.displayVisible)
        assertNull(c.liveStatus())
    }

    @Test fun loadedIncidentCoverageShownWithoutLiveSei() {
        val dir = kotlin.io.path.createTempDirectory("cov").toFile()
        val a = MapCoverageController(Store())
        a.setSeiAvailable(true)
        a.openIncident("I", dir)
        a.onSampleWithDwell(sample())
        a.save(dir)
        val b = MapCoverageController(Store().apply { s = MapCoverageSettings(enabled = true) })
        b.openIncident("I", dir)
        assertTrue(b.grid.count > 0)
        assertTrue(b.settings.enabled)
        assertTrue(b.displayVisible)
        b.reset(dir)
        assertEquals(0, b.grid.count)    // Reset clears the painted coverage
        dir.deleteRecursively()
    }
}
