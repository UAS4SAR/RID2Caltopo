package org.ncssar.rid2caltopo.btrx

import android.content.SharedPreferences
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RC-29: rotation confirmation window is a saved setting, snapped, and applied live. */
class BtrxRc29Test {
    @Test fun defaultIs20AndExistingConstructorsKeepIt() {
        assertEquals(20f, BtrxBearingSettings().linkConfirmS)
        assertEquals(20f, BtrxBearingSettings(1200f, 2f).linkConfirmS)
        assertEquals(20f, BtrxBearingSettings.DEFAULT_LINK_CONFIRM_S)
    }

    @Test fun clampedSnapsToFiveSecondsThenClamps() {
        fun snap(v: Float) = BtrxBearingSettings(linkConfirmS = v).clamped().linkConfirmS
        assertEquals(15f, snap(13f))
        assertEquals(10f, snap(12f))
        assertEquals(15f, snap(12.5f))
        assertEquals(20f, snap(17.5f))
        assertEquals(10f, snap(5f))
        assertEquals(120f, snap(200f))
        assertEquals(20f, snap(20f))
        assertEquals(20f, snap(Float.NaN))
        val both = BtrxBearingSettings(5f, 9f, 13f).clamped()
        assertEquals(60f, both.fadeTotalS)
        assertEquals(4f, both.fadeShapeP)
        assertEquals(15f, both.linkConfirmS)
        assertEquals(21, ((BtrxBearingSettings.MAX_LINK_CONFIRM_S - BtrxBearingSettings.MIN_LINK_CONFIRM_S) /
            BtrxBearingSettings.LINK_CONFIRM_STEP_S).toInt() - 1)
    }

    @Test fun textsAreTheExactStrings() {
        assertEquals("Rotation confirmation", BtrxBearingText.ROTATION_CONFIRM)
        assertEquals("20 s", BtrxBearingText.seconds(20))
        assertEquals("1 s", BtrxBearingText.seconds(1))
        assertEquals(
            "How long the old address must stay silent before the new one takes over its identity.",
            BtrxBearingText.ROTATION_CONFIRM_HINT,
        )
        assertEquals(
            "Rotation confirmation: 20 s",
            "${BtrxBearingText.ROTATION_CONFIRM}: ${BtrxBearingText.seconds(20)}",
        )
    }

    @Test fun sliderIsAfterFadeShapeAndBeforeLagTrace() {
        val ui = source("src/main/java/org/ncssar/rid2caltopo/ui/BtrxBearingUi.kt")
        val shape = ui.indexOf("BtrxBearingText.FADE_SHAPE")
        val confirm = ui.indexOf("BtrxBearingText.ROTATION_CONFIRM")
        val hint = ui.indexOf("BtrxBearingText.ROTATION_CONFIRM_HINT")
        val lag = ui.indexOf("BtrxBearingText.LAG_TRACE")
        assertTrue(shape >= 0 && confirm > shape && hint > confirm && lag > hint)
        assertTrue(ui.contains("valueRange = 10f..120f, steps = 21"))
        assertTrue(ui.contains("onValueChange = { confirmS = it }"))
        assertTrue(ui.contains("onValueChangeFinished = { BtrxManager.setBearingSettings(draft) }"))
        val hintBlock = ui.substring(hint, lag)
        assertTrue(hintBlock.contains("horizontalScroll"))
        assertTrue(hintBlock.contains("maxLines = 1"))
        assertTrue(hintBlock.contains("softWrap = false"))
        assertFalse(hintBlock.contains("Ellipsis"))
    }

    @Test fun startAppliesLinkConfirmAndLogsOnce() {
        val engine = FakeEngine()
        val logs = mutableListOf<String>()
        val layer = BtrxBearingLayer(engine, monoUs = { 1L }, log = { logs += it })
        assertTrue(layer.start(BtrxBearingSettings(), trace = false, linkUp = false))
        assertEquals(listOf("create", "linkConfirm"), engine.calls.take(2))
        assertEquals(20f, engine.confirms.single())
        assertEquals(listOf("bearing: rotation confirmation 20 s"), logs.filter { it.startsWith("bearing: rotation") })
        layer.setLinkConfirm(BtrxBearingSettings())
        assertEquals(listOf(20f, 20f), engine.confirms)
        assertEquals(1, logs.count { it == "bearing: rotation confirmation 20 s" })
        layer.stop()
        assertTrue(layer.start(BtrxBearingSettings(linkConfirmS = 13f), false, false))
        assertEquals(15f, engine.confirms.last())
        assertTrue(layer.isRunning)
        assertEquals(1, engine.destroyed)
        assertTrue(logs.contains("bearing: rotation confirmation 15 s"))
    }

    @Test fun setLinkConfirmChangesTheWindowWithoutRestart() {
        val engine = FakeEngine()
        val logs = mutableListOf<String>()
        val layer = BtrxBearingLayer(engine, monoUs = { 1L }, log = { logs += it })
        assertTrue(layer.start(BtrxBearingSettings(linkConfirmS = 40f), false, false))
        assertEquals(40f, engine.confirms.single())
        assertEquals("bearing: rotation confirmation 40 s", logs.last { it.startsWith("bearing: rotation") })
        layer.setLinkConfirm(BtrxBearingSettings(linkConfirmS = 12.5f))
        assertEquals(15f, engine.confirms.last())
        assertEquals(1, engine.created)
        assertEquals(0, engine.destroyed)
        assertTrue(layer.isRunning)
        assertEquals("bearing: rotation confirmation 15 s", logs.last { it.startsWith("bearing: rotation") })
        val logged = logs.count { it.startsWith("bearing: rotation") }
        layer.setLinkConfirm(BtrxBearingSettings(linkConfirmS = 15f))
        assertEquals(logged, logs.count { it.startsWith("bearing: rotation") })
    }

    @Test fun loadingPrefsWithTheKeyMissingYields20() {
        val prefs = MemPrefs()
        assertFalse(prefs.contains("bearing_link_confirm_s"))
        val loaded = BtrxManager.bearingSettingsFrom(prefs)
        assertEquals(20f, loaded.linkConfirmS)
        assertEquals(BtrxBearingSettings.DEFAULT_TOTAL_S, loaded.fadeTotalS)
        assertEquals(BtrxBearingSettings.DEFAULT_SHAPE_P, loaded.fadeShapeP)
        prefs.edit().putFloat("bearing_link_confirm_s", 13f).apply()
        assertEquals(15f, BtrxManager.bearingSettingsFrom(prefs).linkConfirmS)
        prefs.edit().putFloat("bearing_link_confirm_s", 200f).apply()
        assertEquals(120f, BtrxManager.bearingSettingsFrom(prefs).linkConfirmS)
    }

    @Test fun setBearingSettingsPersistsLinkConfirmAndCallsEngine() {
        val manager = source("src/main/java/org/ncssar/rid2caltopo/btrx/BtrxManager.kt")
        val apply = manager.substringAfter("fun setBearingSettings")
        assertTrue(apply.substringBefore("fun commitBearingSettings").contains("commitBearingSettings(s, bearing, prefs())"))
        assertTrue(manager.contains("\"bearing_link_confirm_s\""))

        val engine = FakeEngine()
        val layer = BtrxBearingLayer(engine, monoUs = { 1L })
        assertTrue(layer.start(BtrxBearingSettings(), false, false))
        val prefs = MemPrefs()
        BtrxManager.commitBearingSettings(BtrxBearingSettings(linkConfirmS = 40f), layer, prefs)
        assertEquals(40f, prefs.floats["bearing_link_confirm_s"])
        assertEquals(BtrxBearingSettings.DEFAULT_TOTAL_S, prefs.floats["bearing_fade_total_s"])
        assertEquals(BtrxBearingSettings.DEFAULT_SHAPE_P, prefs.floats["bearing_fade_shape_p"])
        assertEquals(40f, engine.confirms.last())
        assertEquals(1, engine.created)
        assertTrue(layer.isRunning)

        BtrxManager.commitBearingSettings(BtrxBearingSettings(linkConfirmS = 13f), layer, prefs)
        assertEquals(15f, prefs.floats["bearing_link_confirm_s"])
        assertEquals(15f, engine.confirms.last())
        assertEquals(0, engine.destroyed)
    }

    private class FakeEngine : BtrxBearingEngine {
        override val available = true
        val calls = mutableListOf<String>()
        val confirms = mutableListOf<Float>()
        var created = 0
        var destroyed = 0
        override fun create(incidentKey: ByteArray, fadeTotalS: Float, fadeShapeP: Float, lagTrace: Boolean): Long {
            calls += "create"; created++; return 7L
        }
        override fun destroy(handle: Long) { destroyed++ }
        override fun pushPose(handle: Long, tUs: Long, pushUs: Long, mask: Int, lat: Double, lon: Double, aglM: Float, yawTrueDeg: Float) = 0
        override fun pushSteer(handle: Long, payload: ByteArray, arrivalUs: Long, pushUs: Long, backlog: Boolean, logInput: Boolean) = 0
        override fun pushTimeSync(handle: Long, t1HostUs: Long, t2PodMs: Long, t3PodMs: Long, t4HostUs: Long) = 0
        override fun pushHealth(handle: Long, hostUs: Long, payload: ByteArray, out: LongArray) = 0
        override fun noteConnected(handle: Long, hostUs: Long) = 0
        override fun noteRendered(handle: Long, seq: Long, hostUs: Long) = 0
        override fun setSourceFlags(handle: Long, keys: LongArray, mask: Int, value: Int) = 0
        override fun setFade(handle: Long, totalS: Float, shapeP: Float) = 0
        override fun setLinkConfirm(handle: Long, confirmS: Float): Int {
            calls += "linkConfirm"; confirms += confirmS; return 0
        }
        override fun setStableSrcIds(handle: Long, stable: Boolean) = 0
        override fun reset(handle: Long, what: Int, key: Long) = 0
        override fun setFocus(handle: Long, key: Long) = 0
        override fun tick(handle: Long, nowUs: Long) = 0
        override fun copySnapshot(handle: Long, rgba: ByteBuffer, fine: ByteBuffer?, trail: DoubleArray?, keys: LongArray, shortIds: ByteArray, meta: DoubleArray) = 0
        override fun copyStats(handle: Long, out: DoubleArray) = 0
        override fun sourcesAt(handle: Long, lat: Double, lon: Double, radiusM: Float, out: IntArray) = 0
        override fun halfStrengthS(totalS: Float, shapeP: Float) = 0f
        override fun drainLog(handle: Long): String? = null
        override fun logInput(handle: Long, line: String) {}
    }

    private class MemPrefs : SharedPreferences {
        val floats = linkedMapOf<String, Float>()
        private val editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Float>()
            override fun putString(key: String?, value: String?) = this
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = this
            override fun putLong(key: String?, value: Long) = this
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) pending[key] = value
                return this
            }
            override fun putBoolean(key: String?, value: Boolean) = this
            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) pending.remove(key).also { floats.remove(key) }
                return this
            }
            override fun clear() = this
            override fun commit(): Boolean { apply(); return true }
            override fun apply() { floats.putAll(pending); pending.clear() }
        }
        override fun getAll(): MutableMap<String, *> = floats.toMutableMap()
        override fun getString(key: String?, defValue: String?) = defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String?, defValue: Int) = defValue
        override fun getLong(key: String?, defValue: Long) = defValue
        override fun getFloat(key: String?, defValue: Float) = if (key != null && key in floats) floats.getValue(key) else defValue
        override fun getBoolean(key: String?, defValue: Boolean) = defValue
        override fun contains(key: String?) = key != null && key in floats
        override fun edit(): SharedPreferences.Editor = editor
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private fun source(rel: String): String {
        val wd = File("").absoluteFile
        return listOf(File(wd, rel), File(wd, "app/$rel")).first { it.isFile }.readText()
    }
}
