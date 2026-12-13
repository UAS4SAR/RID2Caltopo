package org.ncssar.rid2caltopo.btrx

import org.json.JSONArray
import org.json.JSONObject
import org.ncssar.rid2caltopo.data.PlainFileSafeWriter
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.round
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

    /** Whole feet, for example "50ft". Call only when [known] is true. */
    fun title(radiusM: Double): String {
        val feet = radiusM * METERS_TO_FEET
        if (!feet.isFinite()) return ""
        return "${round(feet).toLong()}ft"
    }

    fun titleIfKnown(plusMinus2sM: Double): String? =
        if (!known(plusMinus2sM)) null else title(plusMinus2sM)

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

    /** Feature posted to `/api/v1/map/<mapId>/Shape/<ringId>`. No folder and no parent. */
    fun feature(ringId: String, lat: Double, lon: Double, radiusM: Double): JSONObject {
        val coordinates = JSONArray()
        for (point in circle(lat, lon, radiusM)) {
            coordinates.put(JSONArray().put(point[0]).put(point[1]))
        }
        val properties = JSONObject()
            .put("class", "Shape")
            .put("title", title(radiusM))
            .put("stroke", "#000000")
            .put("stroke-width", 2)
            .put("stroke-opacity", 1)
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
            .put("state", state)
            .put("lastError", lastError)
            .put("attempts", attempts)

        companion object {
            fun pending(clueId: String, lat: Double, lon: Double, radiusM: Double) = Request(
                clueId = clueId,
                ringId = ringId(clueId),
                lat = lat,
                lon = lon,
                radiusM = radiusM,
                title = title(radiusM),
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
                    title = json.optString("title").ifBlank { title(radiusM) },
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
