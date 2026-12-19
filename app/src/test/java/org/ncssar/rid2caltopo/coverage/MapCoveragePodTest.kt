package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.*
import org.junit.Test

class MapCoveragePodTest {
    private class MemStore(var s: MapCoverageSettings = MapCoverageSettings(enabled = true)) : MapCoverageSettingsStore {
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings }
        override fun hasExplicitEnabled() = true
    }

    private val t0 = 1_000_000L

    /** One observation of cell (0,0) at [ppf], camera heading [heading], at time [t]. */
    private fun obs(g: MapCoverageGrid, ppf: Double, heading: Double, t: Long, sensor: MapCoverageSensor = MapCoverageSensor.WIDE) =
        g.observe(0, 0, sensor, ppf, heading, "DJI-SEI", "KJT", "M4TD", t)

    private fun cell(g: MapCoverageGrid) = g.cell(0, 0)!!

    /** Colour band from an ARGB shading: compares hue against the band edges. */
    private fun band(argb: Int): String {
        val r = (argb shr 16) and 0xff
        val g = (argb shr 8) and 0xff
        return when {
            argb ushr 24 == 0 -> "none"
            r >= 250 -> if (g < 0.5 * 2 * 0.85 * 255 + 1) "red" else "orange"
            else -> "green-or-yellow"
        }
    }

    private fun isGreen(argb: Int) = ((argb shr 16) and 0xff) <= 0.2 * 255 + 1 && (argb shr 16) and 0xff < ((argb shr 8) and 0xff)
    private fun alpha(argb: Int) = argb ushr 24

    @Test fun singlePassBandsMatchPreviousBehavior() {
        val c = MapCoverageController(MemStore())
        for ((r, green) in listOf(0.3 to false, 0.6 to false, 0.8 to false, 0.99 to true, 1.2 to true)) {
            val g = MapCoverageGrid()
            obs(g, r * 10, 0.0, t0)
            val argb = c.shadingArgb(cell(g))
            assertEquals("r=$r", green, isGreen(argb))
        }
        // Single pass band edges: 0.5 -> POD 0.45, 0.75 -> 0.675, 0.98 -> 0.882.
        assertEquals(0.45, MapCoveragePod.cumulative(listOf(5.0), 10.0), 1e-9)
        assertEquals(0.675, MapCoveragePod.cumulative(listOf(7.5), 10.0), 1e-9)
        assertTrue(MapCoveragePod.cumulative(listOf(9.8), 10.0) >= 0.88)
        assertEquals(0.5, MapCoveragePod.colorRatio(0.45), 1e-9)
        assertEquals(0.75, MapCoveragePod.colorRatio(0.675), 1e-9)
    }

    @Test fun hoveringOnTheSamePassDoesNotInflateScore() {
        val g = MapCoverageGrid()
        var t = t0
        repeat(200) { obs(g, 8.0, 10.0, t); t += 100 }          // 20 s hover
        repeat(50) { obs(g, 8.0, 40.0, t); t += 100 }           // sweep within 45 deg of start
        val c = cell(g)
        assertEquals(1, c.scoringPasses().size)
        val pod = MapCoveragePod.cumulative(c.scoringPasses(), 10.0)
        assertEquals(0.72, pod, 1e-9)
        assertTrue(pod < MapCoveragePod.GREEN_FROM)
    }

    @Test fun leavingForTwoSecondsAndReenteringAtEightyPercentTurnsYellowGreen() {
        val c = MapCoverageController(MemStore())
        val g = MapCoverageGrid()
        obs(g, 8.0, 0.0, t0)
        obs(g, 8.0, 0.0, t0 + 500)
        assertFalse(isGreen(c.shadingArgb(cell(g))))
        // Gap of 1.9 s: same pass.
        obs(g, 8.0, 0.0, t0 + 500 + 1_900)
        assertEquals(1, cell(g).scoringPasses().size)
        // Gap of 2.0 s: new pass.
        obs(g, 8.0, 0.0, t0 + 2_400 + 2_000)
        assertEquals(2, cell(g).scoringPasses().size)
        assertTrue(isGreen(c.shadingArgb(cell(g))))
    }

    @Test fun turningFortyFiveDegreesAtEightyPercentTurnsYellowGreen() {
        val c = MapCoverageController(MemStore())
        val g = MapCoverageGrid()
        obs(g, 8.0, 350.0, t0)
        obs(g, 8.0, 30.0, t0 + 200)   // 40 deg from start: same pass
        assertEquals(1, cell(g).scoringPasses().size)
        assertFalse(isGreen(c.shadingArgb(cell(g))))
        obs(g, 8.0, 35.0, t0 + 400)   // 45 deg across north: new pass
        assertEquals(2, cell(g).scoringPasses().size)
        assertTrue(isGreen(c.shadingArgb(cell(g))))
    }

    @Test fun distantPassesNeverAddUpToGreen() {
        val c = MapCoverageController(MemStore())
        val g = MapCoverageGrid()
        var t = t0
        repeat(12) { obs(g, 2.4, 0.0, t); t += 3_000 }   // 24% of target, each a distinct pass
        val cell = cell(g)
        assertEquals(MapCoverageCell.MAX_PASSES, cell.scoringPasses().size)
        assertEquals(0.0, MapCoveragePod.cumulative(cell.scoringPasses(), 10.0), 0.0)
        val argb = c.shadingArgb(cell)
        assertTrue(alpha(argb) > 0)
        assertFalse(isGreen(argb))
    }

    @Test fun changingTargetSizeRecomputesCumulativePod() {
        val store = MemStore()
        val c = MapCoverageController(store)
        val g = MapCoverageGrid()
        obs(g, 8.0, 0.0, t0)
        obs(g, 8.0, 0.0, t0 + 5_000)
        assertTrue("two 8 px/ft passes vs Person 10 -> green", isGreen(c.shadingArgb(cell(g))))
        c.setTargetPreset(MapCoverageTargetPreset.CELLPHONE)   // 40 px/ft: 8 is 20% < floor
        assertFalse(isGreen(c.shadingArgb(cell(g))))
        c.setTargetPreset(MapCoverageTargetPreset.PERSON)
        c.setCustomTarget(CoverageSensorMode.VISUAL, 9.0)      // 8/9 = 0.89 each -> green
        assertTrue(isGreen(c.shadingArgb(cell(g))))
        c.setCustomTarget(CoverageSensorMode.VISUAL, 12.0)     // 0.667 each -> POD 0.88? check below
        val pod = MapCoveragePod.cumulative(cell(g).scoringPasses(), 12.0)
        assertEquals(1 - (1 - 0.9 * 8 / 12) * (1 - 0.9 * 8 / 12), pod, 1e-9)
    }

    @Test fun persistenceRoundTripAndLegacyLoad() {
        val g = MapCoverageGrid()
        g.setOriginIfNeeded(10.0, 20.0)
        obs(g, 8.0, 0.0, t0)
        obs(g, 7.0, 0.0, t0 + 3_000)
        obs(g, 9.0, 90.0, t0 + 3_200)
        val json = g.encoded()
        assertTrue(json, json.contains("passPeaks"))
        val back = MapCoverageGrid()
        back.load(json)
        assertEquals(cell(g).scoringPasses(), cell(back).scoringPasses())
        assertEquals(3, cell(back).scoringPasses().size)
        assertEquals(9.0, cell(back).bestPixelsPerFoot[0], 0.0)

        // Legacy file without pass arrays: one pass at the best px/ft.
        val legacy = """{"version":1,"cellSizeMeters":5.0,"originLatitude":10.0,"originLongitude":20.0,"hasOrigin":true,
            "cells":[{"x":0,"y":0,"c":{"bestPixelsPerFoot":[8.0,0.0,0.0],"sensorPackage":"M4T","sectorMask":1,"pilots":[],"drones":[]}}]}"""
        val lg = MapCoverageGrid()
        lg.load(legacy)
        assertEquals(listOf(8.0), cell(lg).scoringPasses())
        val c = MapCoverageController(MemStore())
        assertFalse(isGreen(c.shadingArgb(cell(lg))))
        // Re-entering later adds a second distinct pass.
        obs(lg, 8.0, 0.0, t0 + 60_000)
        assertEquals(2, cell(lg).scoringPasses().size)
        assertTrue(isGreen(c.shadingArgb(cell(lg))))
    }

    @Test fun liveOverlayOpacityRespectsBidirectional() {
        val store = MemStore()
        val c = MapCoverageController(store)
        val one = MapCoverageGrid()
        obs(one, 12.0, 0.0, t0)
        val two = MapCoverageGrid()
        obs(two, 12.0, 0.0, t0)
        obs(two, 12.0, 180.0, t0 + 100)
        c.setBidirectional(false)
        val fullOne = alpha(c.shadingArgb(cell(one)))
        assertEquals(fullOne, alpha(c.shadingArgb(cell(two))))
        c.setBidirectional(true)
        val dimOne = alpha(c.shadingArgb(cell(one)))
        val fullTwo = alpha(c.shadingArgb(cell(two)))
        assertTrue("single direction dimmed: $dimOne < $fullOne", dimOne < fullOne)
        assertEquals("two directions >=135 apart: full opacity", fullOne, fullTwo)
        assertEquals(MapCoverageGeoTiff.SINGLE_DIRECTION_ALPHA, dimOne / 255.0, 1.0 / 255)
    }
}
