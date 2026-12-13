package org.ncssar.rid2caltopo.btrx

import org.json.JSONArray
import org.json.JSONObject
import org.ncssar.rid2caltopo.data.DisplayUnits
import org.ncssar.rid2caltopo.data.PlainFileSafeWriter
import org.ncssar.rid2caltopo.data.Units
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * CalTopo accuracy ring for one published BTRX clue. The radius is the raw ±2σ in metres
 * (not the on-map display clamp). Unknown accuracy produces no ring and no title.
 * Coordinates are only written into the Shape request and the sidecar, never into logs.
 */
object BtrxAccuracyRing {
    const val EARTH_RADIUS_M = 6_371_008.8
    const val METERS_TO_FEET = 3.280839895
    const val POINT_COUNT = 73
    const val PENDING = "pending"
    const val PUBLISHED = "published"
    const val PENDING_TEXT = "Accuracy ring upload pending."

    fun known(plusMinus2sM: Double): Boolean = plusMinus2sM.isFinite() && plusMinus2sM >= 0.0

    fun known(plusMinus2sM: Float): Boolean = known(plusMinus2sM.toDouble())

    /** Publish a Shape only when the clue is going to CalTopo and ±2σ is known. */
    fun shouldQueue(plusMinus2sM: Double, publish: Boolean): Boolean = publish && known(plusMinus2sM)

    const val SKIP_LOCAL_ONLY = "local_only"
    const val SKIP_NO_2SIGMA = "no_2sigma"
    const val SKIP_NOT_BTRX = "not_btrx_clue"
    const val SKIP_MAP = "map_mismatch"
    const val SKIP_TEAM = "team_mismatch"
    const val SKIP_SETTLED_FOLDER = "settled_folder"

    /** Null when a ring should be queued. [btrxClue] false is the ordinary video clue path. */
    fun skipReason(publish: Boolean, plusMinus2sM: Double, btrxClue: Boolean): String? {
        if (!btrxClue) return SKIP_NOT_BTRX
        if (!publish) return SKIP_LOCAL_ONLY
        if (!known(plusMinus2sM)) return SKIP_NO_2SIGMA
        return null
    }

    fun ringLine(clueId: String, publish: Boolean, plusMinus2sM: Double, btrxClue: Boolean): String {
        val short = shortClueId(clueId)
        val reason = skipReason(publish, plusMinus2sM, btrxClue) ?: return "BTRX ring queued clue=$short"
        return "BTRX ring skipped clue=$short reason=$reason"
    }

    fun ringSkipped(clueId: String, reason: String): String =
        "BTRX ring skipped clue=${shortClueId(clueId)} reason=$reason"

    /**
     * `BTRX range: <label> 75'` or `BTRX range: <label> 23 m`.
     * [units] is read by the caller at POST time. The stored radius stays metres.
     */
    fun title(labelName: String, radiusM: Double, units: DisplayUnits = Units.current): String {
        if (!radiusM.isFinite()) return ""
        return "BTRX range: $labelName ${radiusLabel(radiusM, units)}"
    }

    fun titleIfKnown(labelName: String, plusMinus2sM: Double, units: DisplayUnits = Units.current): String? =
        if (!known(plusMinus2sM)) null else title(labelName, plusMinus2sM, units)

    /** Imperial whole feet with an apostrophe, metric whole metres from [DisplayUnits.length]. */
    fun radiusLabel(radiusM: Double, units: DisplayUnits): String {
        val shown = units.length(radiusM)
        if (units == DisplayUnits.METRIC) return shown
        return shown.substringBefore(' ') + "'"
    }

    /** First 8 characters of the marker id sent as `r2c-clue-id`, lowercased. */
    fun shortClueId(markerId: String): String =
        markerId.trim().take(8).lowercase(Locale.US)

    fun description(clueTitle: String, markerId: String): String =
        "Accuracy ring for clue $clueTitle (${shortClueId(markerId)})"

    /** Stored map label, else the clue title with a leading "BTRX: " removed. */
    fun mapLabel(storedLabel: String, clueTitle: String, recordTitle: String): String {
        val stored = storedLabel.trim()
        if (stored.isNotEmpty()) return stored
        val title = clueTitle.trim().ifEmpty { recordTitle.trim() }
        val prefix = "BTRX: "
        return if (title.startsWith(prefix)) title.substring(prefix.length) else title
    }

    fun clueTitleForRing(stored: String, recordTitle: String): String =
        stored.trim().ifEmpty { recordTitle.trim() }

    fun failureText(statusCode: Int): String =
        if (statusCode > 0) "Accuracy ring upload failed (HTTP $statusCode)."
        else "Accuracy ring upload failed."

    fun backoffKey(clueId: String): String = "ring:$clueId"

    /** Same Shape id on every retry. Lowercase, and not the clue id. */
    fun ringId(clueId: String): String =
        UUID.nameUUIDFromBytes("btrx-ring-$clueId".toByteArray(StandardCharsets.UTF_8)).toString()

    /**
     * Closed geodesic circle. 73 points, [lon, lat], first identical to last.
     * Bearings are k * 5 degrees for k = 0..71, then the start point again.
     */
    fun circle(lat: Double, lon: Double, radiusM: Double): List<DoubleArray> {
        val points = ArrayList<DoubleArray>(POINT_COUNT)
        for (k in 0 until 72) {
            points += destination(lat, lon, radiusM, k * 5.0)
        }
        points += points[0].copyOf()
        return points
    }

    /** Feature posted to `/api/v1/map/<mapId>/Shape/<ringId>`. No parent link. `folderId` only when known. */
    fun feature(
        ringId: String,
        lat: Double,
        lon: Double,
        radiusM: Double,
        labelName: String,
        clueTitle: String,
        markerId: String,
        folderId: String? = null,
        units: DisplayUnits = Units.current,
    ): JSONObject {
        val coordinates = JSONArray()
        for (point in circle(lat, lon, radiusM)) {
            coordinates.put(JSONArray().put(point[0]).put(point[1]))
        }
        val properties = JSONObject()
            .put("class", "Shape")
            .put("title", title(labelName, radiusM, units))
            .put("description", description(clueTitle, markerId))
            .put("stroke", "#000000")
            .put("stroke-width", 2)
            .put("stroke-opacity", 1)
        val folder = folderId?.trim().orEmpty()
        if (folder.isNotEmpty()) properties.put("folderId", folder)
        return JSONObject()
            .put("id", ringId)
            .put("type", "Feature")
            .put("geometry", JSONObject().put("type", "LineString").put("coordinates", coordinates))
            .put("properties", properties)
    }

    private fun destination(latDeg: Double, lonDeg: Double, distanceM: Double, bearingDeg: Double): DoubleArray {
        val phi1 = Math.toRadians(latDeg)
        val lambda1 = Math.toRadians(lonDeg)
        val theta = Math.toRadians(bearingDeg)
        val delta = distanceM / EARTH_RADIUS_M
        val sinPhi1 = sin(phi1)
        val cosPhi1 = cos(phi1)
        val sinDelta = sin(delta)
        val cosDelta = cos(delta)
        val phi2 = asin(sinPhi1 * cosDelta + cosPhi1 * sinDelta * cos(theta))
        val lambda2 = lambda1 + atan2(sin(theta) * sinDelta * cosPhi1, cosDelta - sinPhi1 * sin(phi2))
        return doubleArrayOf(wrapLon(Math.toDegrees(lambda2)), Math.toDegrees(phi2))
    }

    private fun wrapLon(deg: Double): Double {
        val wrapped = ((deg + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        return if (wrapped == -180.0) 180.0 else wrapped
    }

    data class Request(
        val clueId: String,
        val ringId: String,
        val lat: Double,
        val lon: Double,
        val radiusM: Double,
        val title: String,
        val clueTitle: String = "",
        val labelName: String = "",
        val state: String,
        val lastError: String,
        val attempts: Int,
    ) {
        fun displayError(): String = lastError.ifBlank { PENDING_TEXT }

        fun toJson(): JSONObject = JSONObject()
            .put("clueId", clueId)
            .put("ringId", ringId)
            .put("lat", lat)
            .put("lon", lon)
            .put("radiusM", radiusM)
            .put("title", title)
            .put("clueTitle", clueTitle)
            .put("labelName", labelName)
            .put("state", state)
            .put("lastError", lastError)
            .put("attempts", attempts)

        companion object {
            fun pending(
                clueId: String,
                lat: Double,
                lon: Double,
                radiusM: Double,
                clueTitle: String = "",
                labelName: String = "",
            ) = Request(
                clueId = clueId,
                ringId = ringId(clueId),
                lat = lat,
                lon = lon,
                radiusM = radiusM,
                title = "",
                clueTitle = clueTitle,
                labelName = labelName,
                state = PENDING,
                lastError = "",
                attempts = 0,
            )

            fun fromJson(json: JSONObject): Request? {
                val clueId = json.optString("clueId")
                val ring = json.optString("ringId")
                if (clueId.isBlank() || ring.isBlank() || !json.has("lat") || !json.has("lon") || !json.has("radiusM")) {
                    return null
                }
                val lat = json.optDouble("lat")
                val lon = json.optDouble("lon")
                val radiusM = json.optDouble("radiusM")
                if (!lat.isFinite() || !lon.isFinite() || !radiusM.isFinite() || radiusM < 0.0) return null
                return Request(
                    clueId = clueId,
                    ringId = ring,
                    lat = lat,
                    lon = lon,
                    radiusM = radiusM,
                    title = json.optString("title"),
                    clueTitle = json.optString("clueTitle"),
                    labelName = json.optString("labelName"),
                    state = json.optString("state").ifBlank { PENDING },
                    lastError = json.optString("lastError"),
                    attempts = json.optInt("attempts"),
                )
            }
        }
    }
}

/** `btrx-ring-<clueId>.json` beside the clue image. Dropped with the clue. */
object BtrxAccuracyRingFiles {
    fun file(image: File, clueId: String): File =
        File(image.parentFile ?: image, "btrx-ring-$clueId.json")

    fun write(image: File, request: BtrxAccuracyRing.Request) {
        val target = file(image, request.clueId)
        target.parentFile?.mkdirs()
        val bytes = request.toJson().toString().toByteArray(StandardCharsets.UTF_8)
        PlainFileSafeWriter.replace(target, bytes) { it.isNotEmpty() }
    }

    fun read(image: File, clueId: String): BtrxAccuracyRing.Request? {
        val target = file(image, clueId)
        if (!target.isFile) return null
        return runCatching {
            BtrxAccuracyRing.Request.fromJson(JSONObject(target.readText(StandardCharsets.UTF_8)))
        }.getOrNull()
    }

    fun delete(image: File, clueId: String) {
        file(image, clueId).delete()
    }
}
