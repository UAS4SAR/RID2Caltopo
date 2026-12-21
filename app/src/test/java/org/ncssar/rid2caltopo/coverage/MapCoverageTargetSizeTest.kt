package org.ncssar.rid2caltopo.coverage

import android.content.SharedPreferences
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.TimeZone

class MapCoverageTargetSizeTest {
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

    @Test fun defaultIsPersonSoExistingBehaviorIsUnchanged() {
        val s = MapCoverageSettings()
        assertEquals(MapCoverageTargetPreset.PERSON, s.targetPresetEnum)
        assertEquals(10.0, s.requiredPixelsPerFoot, 0.0)
        assertEquals(5.0, s.requiredIRPixelsPerFoot, 0.0)
    }

    @Test fun presetsSetSeparateVisualAndIrThresholds() {
        val c = MapCoverageController(MemStore())
        c.setTargetPreset(MapCoverageTargetPreset.BACKPACK)
        assertEquals("backpack", c.settings.targetPreset)
        assertEquals(15.0, c.settings.requiredPixelsPerFoot, 0.0)
        assertEquals(8.0, c.settings.requiredIRPixelsPerFoot, 0.0)
        c.setTargetPreset(MapCoverageTargetPreset.CELLPHONE)
        assertEquals(40.0, c.settings.requiredPixelsPerFoot, 0.0)
        assertEquals(20.0, c.settings.requiredIRPixelsPerFoot, 0.0)
        c.setTargetPreset(MapCoverageTargetPreset.PERSON)
        assertEquals(10.0, c.settings.requiredPixelsPerFoot, 0.0)
        assertEquals(5.0, c.settings.requiredIRPixelsPerFoot, 0.0)
    }

    @Test fun customAppliesOnlyToTheChosenModeAndRejectsNonPositive() {
        val c = MapCoverageController(MemStore())
        c.setTargetPreset(MapCoverageTargetPreset.BACKPACK)
        c.setCustomTarget(CoverageSensorMode.VISUAL, 12.0)
        assertEquals(MapCoverageTargetPreset.CUSTOM, c.settings.targetPresetEnum)
        assertEquals(12.0, c.settings.requiredPixelsPerFoot, 0.0)
        assertEquals(8.0, c.settings.requiredIRPixelsPerFoot, 0.0)
        c.setCustomTarget(CoverageSensorMode.IR, MapCoverageTargetUnits.toPxPerFoot(20.0, imperial = false))
        assertEquals(20.0 / 3.28084, c.settings.requiredIRPixelsPerFoot, 1e-9)
        assertEquals(12.0, c.settings.requiredPixelsPerFoot, 0.0)
        c.setCustomTarget(CoverageSensorMode.IR, 0.0)
        c.setCustomTarget(CoverageSensorMode.IR, -3.0)
        c.setCustomTarget(CoverageSensorMode.IR, Double.NaN)
        assertEquals(20.0 / 3.28084, c.settings.requiredIRPixelsPerFoot, 1e-9)
        // Choosing Custom keeps current thresholds.
        c.setTargetPreset(MapCoverageTargetPreset.CELLPHONE)
        c.setTargetPreset(MapCoverageTargetPreset.CUSTOM)
        assertEquals(40.0, c.settings.requiredPixelsPerFoot, 0.0)
        assertEquals(20.0, c.settings.requiredIRPixelsPerFoot, 0.0)
    }

    @Test fun preferredUnitsDisplayAndInput() {
        assertEquals("10 px/ft", MapCoverageTargetUnits.displayText(10.0, true))
        assertEquals("33 px/m", MapCoverageTargetUnits.displayText(10.0, false))
        assertEquals("16 px/m", MapCoverageTargetUnits.displayText(5.0, false))
        assertEquals("49 px/m", MapCoverageTargetUnits.displayText(15.0, false))
        assertEquals("26 px/m", MapCoverageTargetUnits.displayText(8.0, false))
        assertEquals("131 px/m", MapCoverageTargetUnits.displayText(40.0, false))
        assertEquals("66 px/m", MapCoverageTargetUnits.displayText(20.0, false))
        assertEquals(12.0, MapCoverageTargetUnits.toPxPerFoot(12.0, true), 0.0)
        assertEquals(12.0, MapCoverageTargetUnits.display(MapCoverageTargetUnits.toPxPerFoot(12.0, false), false), 0.0)
    }

    @Test fun presetAndCustomValuesPersistInSharedPreferences() {
        val prefs = fakePrefs()
        val store = SharedPreferencesCoverageSettingsStore(prefs)
        assertEquals(MapCoverageTargetPreset.PERSON, store.load().targetPresetEnum)
        val c = MapCoverageController(store)
        c.setTargetPreset(MapCoverageTargetPreset.CELLPHONE)
        var reloaded = SharedPreferencesCoverageSettingsStore(prefs).load()
        assertEquals("cellphone", reloaded.targetPreset)
        assertEquals(40f, reloaded.requiredPixelsPerFoot.toFloat())
        assertEquals(20f, reloaded.requiredIRPixelsPerFoot.toFloat())
        MapCoverageController(SharedPreferencesCoverageSettingsStore(prefs)).setCustomTarget(CoverageSensorMode.IR, 7.5)
        reloaded = SharedPreferencesCoverageSettingsStore(prefs).load()
        assertEquals("custom", reloaded.targetPreset)
        assertEquals(40.0, reloaded.requiredPixelsPerFoot, 1e-5)
        assertEquals(7.5, reloaded.requiredIRPixelsPerFoot, 1e-5)
    }

    @Test fun legendAndTag270ShowPresetNameAndPreferredUnitThreshold() {
        val zone = TimeZone.getTimeZone("America/Los_Angeles")
        fun desc(s: MapCoverageSettings, mode: CoverageSensorMode, imperial: Boolean) = MapCoverageTiffTags.build(
            "M4TD", listOf("M4TD"), listOf("KJT"), 1_700_000_000_000L, 1_700_000_060_000L, 5.0, 12, s,
            software = "RID2Caltopo", zone = zone, imperial = imperial, sensorMode = mode).imageDescription
        fun legend(s: MapCoverageSettings, mode: CoverageSensorMode) = mapCoverageSensorTargetText(s, mode, MapCoverageUnits.imperialPreferred())

        val person = MapCoverageSettings()
        assertEquals("Sensor: Visual - Target: Person (10 px/ft)", mapCoverageSensorTargetText(person, CoverageSensorMode.VISUAL, true))
        assertEquals("Sensor: Visual - Target: Person (33 px/m)", mapCoverageSensorTargetText(person, CoverageSensorMode.VISUAL, false))
        assertEquals("Sensor: IR - Target: Person (5 px/ft)", mapCoverageSensorTargetText(person, CoverageSensorMode.IR, true))
        assertEquals("Sensor: IR - Target: Person (16 px/m)", mapCoverageSensorTargetText(person, CoverageSensorMode.IR, false))

        val phone = MapCoverageSettings(requiredPixelsPerFoot = 40.0, requiredIRPixelsPerFoot = 20.0, targetPreset = "cellphone")
        assertEquals("Sensor: Visual - Target: Cellphone (131 px/m)", mapCoverageSensorTargetText(phone, CoverageSensorMode.VISUAL, false))
        assertTrue(desc(phone, CoverageSensorMode.IR, true), desc(phone, CoverageSensorMode.IR, true).contains(". Sensor: IR - Target: Cellphone (20 px/ft)."))
        assertTrue(desc(phone, CoverageSensorMode.IR, false).contains(". Sensor: IR - Target: Cellphone (66 px/m)."))

        val custom = MapCoverageSettings(requiredPixelsPerFoot = 12.0, requiredIRPixelsPerFoot = 6.0, targetPreset = "custom")
        assertEquals("Sensor: Visual - Target: Custom (12 px/ft)", mapCoverageSensorTargetText(custom, CoverageSensorMode.VISUAL, true))
        assertEquals("Sensor: IR - Target: Custom (20 px/m)", mapCoverageSensorTargetText(custom, CoverageSensorMode.IR, false))
        assertTrue(desc(custom, CoverageSensorMode.VISUAL, true).contains(". Sensor: Visual - Target: Custom (12 px/ft)."))
        assertTrue(desc(custom, CoverageSensorMode.VISUAL, false).contains(". Sensor: Visual - Target: Custom (39 px/m)."))
        // Legend row uses the same text.
        assertTrue(legend(person, CoverageSensorMode.VISUAL).startsWith("Sensor: "))
    }

    @Test fun autoDetectsIrAndVisualFromM4tdSeiOptics() {
        // Real M4TD tag-10 optics (2026-10-06 sweep): name, width um, height um, focal um.
        val vectors = listOf(
            Triple("wide 1x", 9652.0 to 5429.0, 6720.0),
            Triple("IR", 7680.0 to 6144.0, 12000.0),
            Triple("medium 3x", 8320.0 to 4679.0, 19350.0),
            Triple("tele 7x", 8055.0 to 4530.0, 40000.0),
            Triple("tele 112x", 516.0 to 290.0, 40000.0),
        )
        for ((name, wh, f) in vectors) {
            val hfov = 2 * Math.toDegrees(Math.atan(wh.first / (2 * f)))
            val vfov = 2 * Math.toDegrees(Math.atan(wh.second / (2 * f)))
            val expected = if (name == "IR") MapCoverageSensor.IR else MapCoverageSensor.WIDE
            assertEquals(name, expected, MapCoverageSensorDetect.detect(hfov, vfov))
        }
        assertEquals(1.25, MapCoverageSensorDetect.sensorAspect(35.489343, 28.718673)!!, 1e-5)
        // 4:3 visual (1.333) is not IR.
        assertEquals(MapCoverageSensor.WIDE, MapCoverageSensorDetect.detect(60.0, 2 * Math.toDegrees(Math.atan(Math.tan(Math.toRadians(30.0)) / (4.0 / 3.0)))))
        // Invalid FOVs fall back to Visual.
        assertEquals(MapCoverageSensor.WIDE, MapCoverageSensorDetect.detect(0.0, 0.0))
        assertEquals(MapCoverageSensor.WIDE, MapCoverageSensorDetect.detect(Double.NaN, 30.0))
        assertEquals(CoverageSensorMode.IR, CoverageSensorMode.of(MapCoverageSensorDetect.detect(35.489343, 28.718673)))
        assertEquals(CoverageSensorMode.VISUAL, CoverageSensorMode.of(MapCoverageSensorDetect.detect(71.368395, 43.991846)))
    }
}

class MapCoverageCameraTransitionTest {
    private class MemStore(var s: MapCoverageSettings = MapCoverageSettings(enabled = true)) : MapCoverageSettingsStore {
        override fun load() = s
        override fun save(settings: MapCoverageSettings) { s = settings }
        override fun hasExplicitEnabled() = true
    }

    private fun detected(hfov: Double, vfov: Double) = MapCoverageSensorDetect.detect(hfov, vfov)

    private fun sample(lat: Double, t: Long, sensor: MapCoverageSensor) = MapCoverageSample(
        latitude = lat, longitude = -121.0, aglMeters = 60.0, headingDegrees = 0.0, pitchDegrees = -45.0,
        horizontalFovDegrees = 70.0, verticalFovDegrees = 40.0, sensor = sensor, sensorPackage = "DJI-SEI", hasSEI = true,
        pilot = "KJT", drone = "M4TD", timeMs = t)

    @Test fun displayedLayerFollowsCameraTransitionsButKeepsManualChoiceBetweenThem() {
        val dir = java.nio.file.Files.createTempDirectory("covtrans").toFile()
        val c = MapCoverageController(MemStore())
        c.setSeiAvailable(true); c.openIncident("INC-T", dir)
        val visual = detected(71.368395, 43.991846)
        val ir = detected(35.489343, 28.718673)
        assertEquals(MapCoverageSensor.WIDE, visual)
        assertEquals(MapCoverageSensor.IR, ir)
        var lat = 39.0
        var t = 1_000_000L
        fun feed(s: MapCoverageSensor) { lat += 0.0005; t += 1_000; c.onSampleWithDwell(sample(lat, t, s)) }

        feed(visual); feed(visual)
        assertTrue(c.cellCount(CoverageSensorMode.VISUAL) > 0)
        // First IR frame is a transition Visual -> IR: display follows.
        feed(ir)
        assertEquals(CoverageSensorMode.IR, c.selectedMode)
        // Ken manually views Visual while the camera stays IR: later IR frames do not override.
        c.selectMode(CoverageSensorMode.VISUAL)
        feed(ir); feed(ir)
        assertEquals("manual choice kept while camera stays IR", CoverageSensorMode.VISUAL, c.selectedMode)
        // Camera switches IR -> Visual (already showing Visual), then Visual -> IR follows again.
        feed(visual)
        assertEquals(CoverageSensorMode.VISUAL, c.selectedMode)
        c.selectMode(CoverageSensorMode.VISUAL)
        feed(ir)
        assertEquals("transition to IR shows IR", CoverageSensorMode.IR, c.selectedMode)
        // Manual IR view while camera is Visual after a transition stays until next transition.
        feed(visual)
        assertEquals(CoverageSensorMode.VISUAL, c.selectedMode)
        c.selectMode(CoverageSensorMode.IR)
        feed(visual)
        assertEquals("manual choice kept while camera stays Visual", CoverageSensorMode.IR, c.selectedMode)
        feed(ir)
        assertEquals(CoverageSensorMode.IR, c.selectedMode)
        // IR frames went to the IR grid only.
        assertTrue(c.cellCount(CoverageSensorMode.IR) > 0)
    }
}
