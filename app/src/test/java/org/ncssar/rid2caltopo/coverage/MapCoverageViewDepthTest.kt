package org.ncssar.rid2caltopo.coverage

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class MapCoverageViewDepthTest {
    private fun sample(pitch: Double = -45.0, t: Long = 0) = MapCoverageSample(
        latitude = 39.0, longitude = -121.0, aglMeters = 60.0, headingDegrees = 0.0, pitchDegrees = pitch,
        horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, sensorPackage = "M4T", hasSEI = true,
        pilot = "P1", drone = "D1", timeMs = t)

    private fun cellAt(grid: MapCoverageGrid, east: Double, north: Double) =
        grid.cellIndex(39.0 + north / 111195.0, -121.0 + east / (111195.0 * kotlin.math.cos(Math.toRadians(39.0))))
            .let { grid.cell(it.first, it.second) }

    private fun painted(depth: Double, s: MapCoverageSample = sample()): MapCoverageGrid {
        val grid = MapCoverageGrid()
        assertEquals(MapCoverageGateResult.PAINT, MapCoverageBrush().process(s, grid, MapCoverageSettings(enabled = true, viewDepth = depth)))
        return grid
    }

    private class MemStore(var s: MapCoverageSettings = MapCoverageSettings(enabled = true)) : MapCoverageSettingsStore {
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings }
        override fun hasExplicitEnabled() = true
    }

    /** In-memory SharedPreferences via dynamic proxy (only the methods the settings store uses). */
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

    @Test fun defaultViewDepthIs75Percent() {
        assertEquals(0.75, MapCoverageSettings().viewDepth, 0.0)
        assertEquals(0.75, MapCoverageSettings.DEFAULT_VIEW_DEPTH, 0.0)
        assertEquals(0.75, SharedPreferencesCoverageSettingsStore(fakePrefs()).load().viewDepth, 1e-6)
        assertEquals(0.0, MapCoverageSettings.viewDepthImageY(0.5), 1e-12)
        assertEquals(0.5, MapCoverageSettings.viewDepthImageY(0.75), 1e-12)
        assertEquals(1.0, MapCoverageSettings.viewDepthImageY(1.0), 1e-12)
    }

    @Test fun viewDepthPersistsAndIsClamped() {
        val prefs = fakePrefs()
        val c = MapCoverageController(SharedPreferencesCoverageSettingsStore(prefs))
        c.setViewDepth(0.6)
        assertEquals(0.6, SharedPreferencesCoverageSettingsStore(prefs).load().viewDepth, 1e-6)
        c.setViewDepth(0.05)
        assertEquals(0.25, c.settings.viewDepth, 1e-9)
        assertEquals(0.25, SharedPreferencesCoverageSettingsStore(prefs).load().viewDepth, 1e-6)
        c.setViewDepth(1.5)
        assertEquals(1.0, c.settings.viewDepth, 1e-9)
        c.setViewDepth(Double.NaN)
        assertEquals(1.0, c.settings.viewDepth, 1e-9)
        prefs.edit().putFloat("coverage_view_depth", 0f).apply()
        assertEquals(0.25, SharedPreferencesCoverageSettingsStore(prefs).load().viewDepth, 1e-6)
        assertEquals(0.75, MapCoverageSettings.clampViewDepth(Double.POSITIVE_INFINITY), 0.0)
        val mem = MemStore()
        val c2 = MapCoverageController(mem)
        c2.setViewDepth(0.9)
        assertEquals(0.9, mem.s.viewDepth, 1e-9)
    }

    @Test fun fiftyPercentMatchesFormerCentrelineAndDeeperSettingsPaintMore() {
        val s = sample()
        val brush = MapCoverageBrush()
        val centre = brush.groundHit(s, 0.0, 0.0)!!
        val half75 = brush.groundHit(s, 0.0, 0.5)!!
        val top = brush.groundHit(s, 0.0, 1.0)!!
        val bottom = brush.groundHit(s, 0.0, -1.0)!!
        assertTrue(bottom.second < centre.second && centre.second < half75.second && half75.second < top.second)

        val g50 = painted(0.5); val g75 = painted(0.75); val g100 = painted(1.0)
        // 50%: centreline painted, nothing beyond it.
        assertNotNull(cellAt(g50, 0.0, centre.second))
        assertNull(cellAt(g50, 0.0, centre.second + 15.0))
        // 75%: centreline inside, 75% line painted, nothing beyond the 75% line.
        assertNotNull(cellAt(g75, 0.0, centre.second))
        assertNotNull(cellAt(g75, 0.0, (centre.second + half75.second) / 2))
        assertNotNull(cellAt(g75, 0.0, half75.second))
        assertNull(cellAt(g75, 0.0, half75.second + 15.0))
        // 100%: the whole view down from the top edge.
        assertNotNull(cellAt(g100, 0.0, (half75.second + top.second) / 2))
        assertNotNull(cellAt(g100, 0.0, top.second))
        assertTrue("50=" + g50.count + " 75=" + g75.count + " 100=" + g100.count, g50.count < g75.count && g75.count < g100.count)
        // Default settings behave like 75%.
        val gd = MapCoverageGrid()
        MapCoverageBrush().process(s, gd, MapCoverageSettings(enabled = true))
        assertEquals(g75.count, gd.count)
    }

    @Test fun changedViewDepthAppliesToTheNextSample() {
        val s = sample()
        val brush = MapCoverageBrush()
        val half75 = brush.groundHit(s, 0.0, 0.5)!!
        val grid = MapCoverageGrid()
        brush.process(s, grid, MapCoverageSettings(enabled = true, viewDepth = 0.5))
        assertNull(cellAt(grid, 0.0, half75.second))
        brush.process(s.copy(timeMs = 1000), grid, MapCoverageSettings(enabled = true, viewDepth = 0.75))
        assertNotNull(cellAt(grid, 0.0, half75.second))
    }

    @Test fun shallowViewWithDepthLineAboveHorizonStillPaints() {
        // At a shallow pitch the 100% (top edge) ray can miss the ground; the sample must still paint.
        val grid = painted(1.0, sample(pitch = -20.0))
        assertTrue(grid.count > 0)
        assertTrue("count " + grid.count, grid.count < 2_000_000)
    }
}
