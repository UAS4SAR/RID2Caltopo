package org.ncssar.rid2caltopo.coverage

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Reads coverage JSON written by the minified 2.6.3 (496/497) release builds, where R8 renamed
 * (and for the grid header, removed) the persisted fields. Those files use keys a, b, c... and the
 * grid header has no "version". Canonical files are returned unchanged.
 */
internal object MapCoverageJsonCompat {
    private val archiveKeys = linkedMapOf(
        "a" to "archiveId", "b" to "incidentId", "c" to "droneDesignator", "d" to "drones", "e" to "pilots",
        "f" to "startTimeMs", "g" to "endTimeMs", "h" to "archivedAtMs", "i" to "cellCount", "j" to "geoTiffFileName",
        "k" to "gridFileName", "l" to "geoTiffBytes", "m" to "publishedAtMs", "n" to "publishedSheetId",
        "o" to "publishedMapId", "p" to "sensorMode",
    )
    private val storedKeys = linkedMapOf("a" to "originLatitude", "b" to "originLongitude", "c" to "hasOrigin", "d" to "cells")
    private val cellKeys = linkedMapOf(
        "a" to "bestPixelsPerFoot", "b" to "sensorPackage", "c" to "sectorMask", "d" to "pilots", "e" to "drones",
        "f" to "passPeaks", "g" to "passLastSeenMs", "h" to "passStartHeading", "i" to "passActivePeak", "j" to "passActive",
    )

    private fun parse(json: String): JsonObject? = try {
        val e = JsonParser.parseString(json)
        if (e.isJsonObject) e.asJsonObject else null
    } catch (_: Exception) { null }

    private fun rename(obj: JsonObject, keys: Map<String, String>): JsonObject {
        val out = JsonObject()
        for ((k, v) in obj.entrySet()) out.add(keys[k] ?: k, v)
        return out
    }

    /** Archive metadata (.meta.json). */
    fun archiveMeta(json: String): String {
        val o = parse(json) ?: return json
        if (o.has("archiveId") || !o.has("a")) return json
        return rename(o, archiveKeys).toString()
    }

    private fun fixCell(c: JsonElement): JsonElement {
        if (!c.isJsonObject) return c
        val o = c.asJsonObject
        return if (!o.has("bestPixelsPerFoot") && o.has("a")) rename(o, cellKeys) else o
    }

    private fun fixStoredCell(e: JsonElement): JsonElement {
        if (!e.isJsonObject) return e
        val o = e.asJsonObject
        // Canonical StoredCell always has "x"; the renamed form has "a", "b", "c".
        val out = if (!o.has("x") && o.has("a") && o.has("c")) {
            val n = JsonObject()
            n.add("x", o.get("a")); n.add("y", o.get("b")); n.add("c", o.get("c"))
            n
        } else o.deepCopy()
        if (out.has("c")) out.add("c", fixCell(out.get("c")))
        return out
    }

    /** Incident grid or archive grid snapshot. */
    fun grid(json: String): String {
        val o = parse(json) ?: return json
        val renamed = !o.has("cells") && !o.has("version") && o.has("d")
        val out = if (renamed) rename(o, storedKeys) else o.deepCopy()
        // 496/497 release builds dropped "version" (and "cellSizeMeters") from the written grid.
        if (!out.has("version") && (out.has("cells") || out.has("hasOrigin"))) out.addProperty("version", 1)
        if (!out.has("cellSizeMeters")) out.addProperty("cellSizeMeters", 5.0)
        if (out.has("cells") && out.get("cells").isJsonArray) {
            val arr = JsonArray()
            for (e in out.getAsJsonArray("cells")) arr.add(fixStoredCell(e))
            out.add("cells", arr)
        }
        return out.toString()
    }
}
