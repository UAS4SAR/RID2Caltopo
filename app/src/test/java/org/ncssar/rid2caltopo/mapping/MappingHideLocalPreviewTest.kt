package org.ncssar.rid2caltopo.mapping

import android.content.ContextWrapper
import android.content.SharedPreferences
import java.io.File
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** "Hide local preview" clears the selection and hides visible local layers, matching iOS. */
class MappingHideLocalPreviewTest {
    @get:Rule val folder = TemporaryFolder()

    private class PreferencesContext(private val files: File) : ContextWrapper(null) {
        val values = mutableMapOf<String, Any>()
        private val editor = Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, args ->
            when (method.name) {
                "putString" -> { if (args[1] == null) values.remove(args[0] as String) else values[args[0] as String] = args[1]; proxy }
                "putStringSet" -> { values[args[0] as String] = (args[1] as Set<*>).toSet(); proxy }
                "remove" -> { values.remove(args[0] as String); proxy }
                "apply" -> null
                else -> error("Unexpected preference edit " + method.name)
            }
        } as SharedPreferences.Editor
        private val preferences = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getAll" -> values.toMap()
                "getString" -> values[args[0]] ?: args[1]
                "getStringSet" -> values[args[0]] ?: args[1]
                "edit" -> editor
                else -> error("Unexpected preference read " + method.name)
            }
        } as SharedPreferences
        override fun getSharedPreferences(name: String, mode: Int) = preferences
        override fun getFilesDir(): File = files
    }

    private fun withTiles(context: PreferencesContext, layer: MappingLayer) {
        val dir = File(context.filesDir, "mapping-layers/" + layer.id).apply { mkdirs() }
        File(dir, "layer.json").writeText(layer.json().toString())
        File(dir, "18/1").mkdirs()
        File(dir, "18/1/2.png").writeBytes(byteArrayOf(1))
    }

    private fun layer(id: String, incident: String) = MappingLayer(id, incident, "Local map",
        "http://127.0.0.1/tiles/{Z}/{X}/{Y}.png", 10, 20)

    @Test fun hideLocalPreviewClearsSelectionAndHidesIncidentLayersUntilReselected() {
        val context = PreferencesContext(folder.root)
        val a = layer("a817d2b0-bc06-4080-9f15-6fd4cd7e0c92", "incident")
        val b = layer("b817d2b0-bc06-4080-9f15-6fd4cd7e0c93", "incident")
        context.values["incident"] = "[" + a.json() + "," + b.json() + "]"
        withTiles(context, a); withTiles(context, b)
        assertTrue(MappingLayer.selectLocal(context, a))
        assertEquals(2, MappingLayer.load(context, "incident").size)

        MappingLayer.hideLocalPreview(context)
        assertNull(MappingLayer.selectedLocal(context))
        assertTrue(MappingLayer.load(context, "incident").isEmpty())

        assertTrue(MappingLayer.selectLocal(context, b))
        assertEquals(b, MappingLayer.selectedLocal(context))
        assertEquals(listOf(b), MappingLayer.load(context, "incident"))
    }
}
