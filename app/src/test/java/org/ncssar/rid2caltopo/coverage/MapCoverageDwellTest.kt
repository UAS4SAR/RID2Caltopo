package org.ncssar.rid2caltopo.coverage

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class MapCoverageDwellTest {
    private class MemStore(var s: MapCoverageSettings = MapCoverageSettings(enabled = true)) : MapCoverageSettingsStore {
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings }
        override fun hasExplicitEnabled() = true
    }

    private fun fakePrefs(): SharedPreferences {
        val map = HashMap<String, Any?>()
        lateinit var prefs: SharedPreferences
        val editor = Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
            when (method.name) {
                "putString", "putBoolean", "putFloat", "putInt", "putLong" -> { map[args[0] as String] = args[1]; proxy }
                "remove" -> { map.remove(args[0] as String); proxy }
                "clear" -> { map.clear(); proxy }
                else -> if (method.returnType == SharedPreferences.Editor::class.java) proxy else null
            }
        } as SharedPreferences.Editor
        prefs = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "edit" -> editor
                "contains" -> map.containsKey(args[0] as String)
                "getString" -> (map[args[0] as String] as? String) ?: args[1]
                "getBoolean" -> (map[args[0] as String] as? Boolean) ?: args[1]
                "getFloat" -> (map[args[0] as String] as? Float) ?: args[1]
                "getAll" -> map
                else -> null
            }
        } as SharedPreferences
        return prefs
    }

    private fun sample(lat: Double = 39.0, pitch: Double = -45.0, t: Long = 0) = MapCoverageSample(
        latitude = lat, longitude = -121.0, aglMeters = 60.0, headingDegrees = 0.0, pitchDegrees = pitch,
        horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, sensorPackage = "M4T", hasSEI = true,
        pilot = "P1", drone = "D1", timeMs = t)

    /** Cell under the view centre of a stationary -45 degree sample at (39, -121). */
    private fun centreCell(g: MapCoverageGrid): MapCoverageCell {
        val brush = MapCoverageBrush()
        val s = sample()
        val c = brush.groundHit(s, 0.0, 0.0)!!
        val (ix, iy) = g.cellIndex(39.0 + c.second / 111195.0, -121.0 + c.first / (111195.0 * kotlin.math.cos(Math.toRadians(39.0))))
        return g.cell(ix, iy)!!
    }

    /** Stationary hover: frames every [stepMs] from 0 through [durationMs]. */
    private fun hover(durationMs: Long, stepMs: Long = 100): Pair<MapCoverageGrid, MapCoverageController> {
        val c = MapCoverageController(MemStore()).also { it.setSeiAvailable(true) }
        var t = 0L
        while (t <= durationMs) { c.onSample(sample(t = t)); t += stepMs }
        return c.grid to c
    }

    private fun argbOf(c: MapCoverageController, g: MapCoverageGrid) = c.shadingArgb(centreCell(g))
    private fun alpha(a: Int) = a ushr 24
    private fun red(a: Int) = (a shr 16) and 0xff
    private fun green(a: Int) = (a shr 8) and 0xff

    private fun podOf(g: MapCoverageGrid, md: Double = 1.5) =
        MapCoveragePod.cumulativeDwell(centreCell(g).scoringPassDwells(), 10.0, md)

    @Test fun singleFrameWhipPanIsNotScoredAndTransparent() {
        val (g, c) = hover(0)
        val cell = centreCell(g)
        assertEquals(0.0, cell.passActiveDwellMs, 1e-9)
        assertEquals(0, alpha(c.shadingArgb(cell)))
        assertNull(MapCoverageGeoTiff.cellRgbaBytes(cell, MapCoverageSettings(enabled = true)))
    }

    @Test fun tenthSecondIsNotScoredButTwoTenthsScores() {
        val (g1, _) = hover(100)
        assertEquals(200.0, centreCell(g1).passActiveDwellMs, 1e-9)
        val c = MapCoverageController(MemStore()).also { it.setSeiAvailable(true) }
        c.onSample(sample(t = 0)); c.onSample(sample(t = 50))
        assertEquals(100.0, centreCell(c.grid).passActiveDwellMs, 1e-9)
        assertEquals(0, alpha(argbOf(c, c.grid)))
    }

    /** Cell observed with dwell tracking: one pass of [dwellMs] at [ppf]. */
    private fun dwellCell(dwellMs: Double, ppf: Double = 12.0): MapCoverageCell {
        val g = MapCoverageGrid()
        g.observe(0, 0, MapCoverageSensor.WIDE, ppf, 0.0, "M4T", "P", "D", 0L, dwellMs, false)
        return g.cell(0, 0)!!
    }

    private fun shade(cell: MapCoverageCell, md: Double = 1.5): Int =
        MapCoverageController(MemStore(MapCoverageSettings(enabled = true, minDwellSeconds = md))).shadingArgb(cell)

    @Test fun dwellBandsOrangeYellowGreenAndDarkening() {
        val md = 1.5
        fun pod(d: Double) = MapCoveragePod.cumulativeDwell(dwellCell(d).scoringPassDwells(), 10.0, md)
        assertEquals(0.0, pod(100.0), 0.0)
        assertEquals(0, alpha(shade(dwellCell(100.0))))
        for (d in listOf(200.0, 300.0, 490.0)) {
            val p = pod(d)
            assertTrue("orange at " + d + " pod " + p, p >= MapCoveragePod.RED_BELOW && p < MapCoveragePod.ORANGE_BELOW)
        }
        var last = 0.0
        for (d in listOf(500.0, 800.0, 1100.0, 1490.0)) {
            val p = pod(d)
            assertTrue("yellow at " + d + " pod " + p, p >= MapCoveragePod.ORANGE_BELOW && p < MapCoveragePod.GREEN_FROM)
            assertTrue("yellow rises with dwell", p > last)
            last = p
        }
        val p15 = pod(1500.0)
        assertTrue("1.5s pod " + p15, p15 >= MapCoveragePod.GREEN_FROM)
        val a15 = shade(dwellCell(1500.0))
        val a225 = shade(dwellCell(2250.0))
        val a30 = shade(dwellCell(3000.0))
        val a40 = shade(dwellCell(4000.0))
        assertTrue("standard green at 1.5 s", red(a15) <= 0.2 * 255 + 1)
        assertTrue("darkening green " + green(a15) + " > " + green(a225) + " > " + green(a30), green(a15) > green(a225) && green(a225) > green(a30))
        assertTrue(red(a225) < red(a15) && red(a30) <= red(a225))
        assertEquals(green(a30), green(a40))
        assertEquals(red(a30), red(a40))
        assertTrue("alpha boost " + alpha(a30) + " > " + alpha(a15), alpha(a30) > alpha(a15))
        assertEquals(0.0, MapCoveragePod.greenDepth(p15, dwellCell(1500.0).scoringPassDwells(), md), 1e-9)
        assertEquals(0.5, MapCoveragePod.greenDepth(pod(2250.0), dwellCell(2250.0).scoringPassDwells(), md), 1e-9)
        assertEquals(1.0, MapCoveragePod.greenDepth(pod(3000.0), dwellCell(3000.0).scoringPassDwells(), md), 1e-9)
        // Two 1.5 s passes (separated by > 2 s) also darken fully.
        val g = MapCoverageGrid()
        g.observe(0, 0, MapCoverageSensor.WIDE, 12.0, 0.0, "M4T", "P", "D", 0L, 1500.0, false)
        g.observe(0, 0, MapCoverageSensor.WIDE, 12.0, 0.0, "M4T", "P", "D", 10_000L, 1500.0, false)
        val two = g.cell(0, 0)!!
        assertEquals(2, two.scoringPassDwells().size)
        assertEquals(1.0, MapCoveragePod.greenDepth(MapCoveragePod.cumulativeDwell(two.scoringPassDwells(), 10.0, md), two.scoringPassDwells(), md), 1e-9)
        // GeoTIFF uses the same darkened green and alpha.
        val tif = MapCoverageGeoTiff.cellRgbaBytes(dwellCell(3000.0), MapCoverageSettings(enabled = true))!!
        assertEquals(green(a30), tif[1])
        assertEquals(alpha(a30), tif[3])
        val tif15 = MapCoverageGeoTiff.cellRgbaBytes(dwellCell(1500.0), MapCoverageSettings(enabled = true))!!
        assertEquals(green(a15), tif15[1])
    }

    @Test fun brushAccumulatesFrameIntervalsIntoDwell() {
        // 15 frames at 10 Hz span 1.4 s and credit 1.5 s (each frame one interval, including the unknown first).
        val (g15, _) = hover(1400)
        assertEquals(1500.0, centreCell(g15).passActiveDwellMs, 1e-6)
        val (g3, _) = hover(200)
        assertEquals(300.0, centreCell(g3).passActiveDwellMs, 1e-6)
    }

    @Test fun poorResolutionWithLongDwellDoesNotBecomeGreen() {
        val g = MapCoverageGrid()
        g.observe(0, 0, MapCoverageSensor.WIDE, 6.0, 0.0, "M4T", "P", "D", 0L, 3000.0, false)
        val pod = MapCoveragePod.cumulativeDwell(g.cell(0, 0)!!.scoringPassDwells(), 10.0, 1.5)
        assertTrue("pod " + pod, pod < MapCoveragePod.GREEN_FROM)
    }

    @Test fun minDwellDefaultPersistenceClampingAndBandScaling() {
        assertEquals(1.5, MapCoverageSettings().minDwellSeconds, 0.0)
        val prefs = fakePrefs()
        assertEquals(1.5, SharedPreferencesCoverageSettingsStore(prefs).load().minDwellSeconds, 1e-6)
        val c = MapCoverageController(SharedPreferencesCoverageSettingsStore(prefs))
        c.setMinDwellSeconds(3.0)
        assertEquals(3.0, SharedPreferencesCoverageSettingsStore(prefs).load().minDwellSeconds, 1e-6)
        c.setMinDwellSeconds(0.1)
        assertEquals(0.5, c.settings.minDwellSeconds, 1e-9)
        c.setMinDwellSeconds(9.0)
        assertEquals(5.0, c.settings.minDwellSeconds, 1e-9)
        c.setMinDwellSeconds(Double.NaN)
        assertEquals(5.0, c.settings.minDwellSeconds, 1e-9)
        assertEquals(1.5, MapCoverageSettings.clampMinDwell(Double.NEGATIVE_INFINITY), 0.0)
        val p = MapCoveragePod.dwellPassPod(10.0, 10.0, 1500.0, 3.0)
        assertTrue("pod " + p, p >= MapCoveragePod.ORANGE_BELOW && p < MapCoveragePod.GREEN_FROM)
        assertTrue(MapCoveragePod.dwellPassPod(10.0, 10.0, 3000.0, 3.0) >= MapCoveragePod.GREEN_FROM)
        val o = MapCoveragePod.dwellPassPod(10.0, 10.0, 800.0, 3.0)
        assertTrue("pod " + o, o >= MapCoveragePod.RED_BELOW && o < MapCoveragePod.ORANGE_BELOW)
        assertEquals(0.2, MapCoveragePod.orangeCutoffSeconds(0.5), 1e-12)
    }

    @Test fun legacyCellsWithoutDwellKeepFullCredit() {
        val legacy = """{"version":1,"cellSizeMeters":5.0,"originLatitude":39.0,"originLongitude":-121.0,"hasOrigin":true,
            "cells":[{"x":0,"y":0,"c":{"bestPixelsPerFoot":[12.0,0.0,0.0],"passPeaks":[12.0]}}]}"""
        val g = MapCoverageGrid()
        g.load(legacy)
        val cell = g.cell(0, 0)!!
        assertNull(cell.passDwellMs)
        assertNull(cell.scoringPassDwells()[0].second)
        val pod = MapCoveragePod.cumulativeDwell(cell.scoringPassDwells(), 10.0, 1.5)
        assertEquals(MapCoveragePod.cumulative(listOf(12.0), 10.0), pod, 1e-12)
        assertEquals(0.0, MapCoveragePod.greenDepth(pod, cell.scoringPassDwells(), 1.5), 0.0)
        val c = MapCoverageController(MemStore()).also { it.setSeiAvailable(true) }
        assertTrue(alpha(c.shadingArgb(cell)) > 0)
        g.observe(0, 0, MapCoverageSensor.WIDE, 12.0, 180.0, "M4T", "P", "D", 100_000L, 0.0, true)
        val after = g.cell(0, 0)!!.scoringPassDwells()
        assertTrue(after.any { it.second == null })
    }

    @Test fun restoreMergeKeepsPerPassDwell() {
        val a = MapCoverageGrid(); val b = MapCoverageGrid()
        a.observe(0, 0, MapCoverageSensor.WIDE, 12.0, 0.0, "M4T", "P", "D", 0L, 400.0, false)
        b.observe(0, 0, MapCoverageSensor.WIDE, 11.0, 0.0, "M4T", "P", "D", 0L, 2500.0, false)
        a.mergeFrom(b)
        val passes = a.cell(0, 0)!!.scoringPassDwells()
        assertEquals(2, passes.size)
        assertEquals(12.0, passes[0].first, 1e-9); assertEquals(400.0, passes[0].second!!, 1e-9)
        assertEquals(11.0, passes[1].first, 1e-9); assertEquals(2500.0, passes[1].second!!, 1e-9)
        val g2 = MapCoverageGrid(); g2.load(a.encoded())
        assertEquals(passes, g2.cell(0, 0)!!.scoringPassDwells())
        val legacy = MapCoverageGrid()
        legacy.observe(0, 0, MapCoverageSensor.WIDE, 9.0, 0.0, "M4T", "P", "D", 0L)
        a.mergeFrom(legacy)
        val merged = a.cell(0, 0)!!.scoringPassDwells()
        assertEquals(3, merged.size)
        assertNull(merged.first { it.first == 9.0 }.second)
    }

    @Test fun fastFlyoverAndStreamPauseDoNotAccumulateFakeDwell() {
        val c = MapCoverageController(MemStore()).also { it.setSeiAvailable(true) }
        for (i in 0..10) c.onSample(sample(lat = 39.0 + i * 10.0 / 111195.0, t = i * 100L))
        var maxDwell = 0.0
        for ((_, _, cell) in c.grid.snapshotCells()) maxDwell = maxOf(maxDwell, cell.passActiveDwellMs, cell.passDwellMs?.maxOrNull() ?: 0.0)
        assertTrue("max dwell " + maxDwell, maxDwell < 1500.0)
        val c2 = MapCoverageController(MemStore()).also { it.setSeiAvailable(true) }
        c2.onSample(sample(t = 0)); c2.onSample(sample(t = 10_000))
        assertEquals(0.0, centreCell(c2.grid).passActiveDwellMs, 1e-9)
    }
}
