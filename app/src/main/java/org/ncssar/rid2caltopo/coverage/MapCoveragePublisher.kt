package org.ncssar.rid2caltopo.coverage

import org.json.JSONObject
import java.io.File
import java.util.Base64

/**
 * Publishes an archived coverage GeoTIFF to CalTopo as a Map Sheet, following the flow captured from
 * the CalTopo web app: POST /api/v1/rendergeo (GeoTIFF as a base64 data URL inside the single `json`
 * form field), poll GET /api/v1/geoprogress/<job>, then attach with a single-object
 * POST /api/v1/map/<mapId>/MapGeoImage. The whole-map CollaborativeMap save is never used.
 * Requests are signed by the existing CaltopoSession HMAC-SHA256 transport. No coordinates,
 * credentials or signatures are logged.
 */
object MapCoveragePublisher {
    const val RENDERGEO_PATH = "/api/v1/rendergeo"
    const val GEOPROGRESS_PREFIX = "/api/v1/geoprogress/"
    const val POLL_INTERVAL_MS = 1_500L
    const val POLL_TIMEOUT_MS = 90_000L

    enum class Step(val label: String) {
        SAVE("Saving coverage"),
        UPLOAD("Uploading GeoTIFF"),
        PROCESS("Processing map sheet"),
        ATTACH("Attaching to map"),
    }

    data class Response(val ok: Boolean, val httpCode: Int, val result: JSONObject?, val error: String?)

    /** Transport abstraction so the flow can be unit-tested without network access. */
    interface Transport {
        fun post(path: String, json: JSONObject): Response
        fun get(path: String): Response
        fun delete(path: String): Response
    }

    data class RenderedImage(val backendImageId: String, val maxZoom: Int?, val downloadableSize: Long?)

    sealed class Outcome {
        data class Published(val title: String, val backendImageId: String, val mapGeoImageId: String?, val folderId: String?, val updatedInPlace: Boolean = false) : Outcome()
        data class Failed(val step: Step, val httpCode: Int, val message: String) : Outcome() {
            fun describe(): String = buildString {
                append("Publish failed while ")
                append(when (step) {
                    Step.SAVE -> "saving coverage"
                    Step.UPLOAD -> "uploading the GeoTIFF"
                    Step.PROCESS -> "processing the map sheet"
                    Step.ATTACH -> "attaching to the map"
                })
                if (httpCode > 0) append(" (HTTP $httpCode)")
                append(": ")
                append(message)
            }
        }
    }

    class PublishException(val step: Step, val httpCode: Int, message: String) : Exception(message)

    fun mapGeoImagePath(mapId: String) = "/api/v1/map/$mapId/MapGeoImage"
    fun mapGeoImagePath(mapId: String, sheetId: String) = "/api/v1/map/$mapId/MapGeoImage/$sheetId"

    /** Repeatable sheet id per device + map, distinct from the R2C device marker id (the bare deviceId). */
    fun deterministicSheetId(deviceId: String, mapId: String): String =
        deterministicSheetId(deviceId, mapId, CoverageSensorMode.VISUAL)

    /** Repeatable sheet id per device + map + sensor mode; Visual and IR ids differ, and neither is the device marker id. */
    fun deterministicSheetId(deviceId: String, mapId: String, mode: CoverageSensorMode): String {
        if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
            org.ncssar.rid2caltopo.core.R2cNative.publisherDeterministicSheetId(deviceId, mapId, mode.key)?.let { return it }
        }
        return java.util.UUID.nameUUIDFromBytes("rid2caltopo:coverage-sheet:$deviceId:$mapId:${mode.key}".toByteArray(Charsets.UTF_8)).toString()
    }

    fun sheetTitle(deviceName: String?): String = sheetTitle(deviceName, CoverageSensorMode.VISUAL)

    /** "<deviceName> Visual Coverage" / "<deviceName> IR Coverage" (fallback "RID2Caltopo Visual Coverage" / "RID2Caltopo IR Coverage"). */
    fun sheetTitle(deviceName: String?, mode: CoverageSensorMode): String {
        if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
            org.ncssar.rid2caltopo.core.R2cNative.publisherSheetTitle(deviceName, mode.key)?.let { return it }
        }
        val n = deviceName?.trim().orEmpty()
        val base = if (n.isEmpty() || n == "<unknown>") "RID2Caltopo" else n
        return "$base ${mode.displayName} Coverage"
    }

    private val DATE_PREFIX = Regex("^\\d{2}[A-Z][a-z]{2} ")

    /** Local-time day prefix "ddMMM" (e.g. "25Dec"), English month abbreviation, never UTC. */
    fun dayPrefix(nowMs: Long = System.currentTimeMillis(), zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String =
        java.text.SimpleDateFormat("ddMMM", java.util.Locale.US).apply { timeZone = zone }.format(java.util.Date(nowMs))

    /** "<ddMMM> <deviceName> Visual Coverage" / "<ddMMM> <deviceName> IR Coverage". Idempotent: an existing day prefix is replaced. */
    fun datedSheetTitle(deviceName: String?, mode: CoverageSensorMode, nowMs: Long = System.currentTimeMillis(),
                        zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
        if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
            org.ncssar.rid2caltopo.core.R2cNative.publisherDatedSheetTitle(deviceName, mode.key, dayPrefix(nowMs, zone))?.let { return it }
        }
        val n = deviceName?.trim().orEmpty()
        // Already a dated sheet title: replace its day prefix rather than appending "<mode> Coverage" again.
        if (DATE_PREFIX.containsMatchIn(n) && n.endsWith(" Coverage")) return dayPrefix(nowMs, zone) + " " + n.replace(DATE_PREFIX, "")
        return dayPrefix(nowMs, zone) + " " + sheetTitle(deviceName, mode)
    }

    /** Repeatable sheet id per device + map + sensor mode + local day (ddMMM), so each day's sheet is separate
     * and same-day republishes update that day's sheet. */
    fun datedDeterministicSheetId(deviceId: String, mapId: String, mode: CoverageSensorMode, dayPrefix: String): String {
        if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
            org.ncssar.rid2caltopo.core.R2cNative.publisherDatedSheetId(deviceId, mapId, mode.key, dayPrefix)?.let { return it }
        }
        return java.util.UUID.nameUUIDFromBytes("rid2caltopo:coverage-sheet:$deviceId:$mapId:${mode.key}:$dayPrefix".toByteArray(Charsets.UTF_8)).toString()
    }

    /** Stored published id only if that sheet is still on the map with [title] (i.e. it is this day's sheet). */
    fun storedSheetIdForTitle(sheets: List<MapSheet>, storedId: String?, title: String): String? {
        if (storedId.isNullOrBlank()) return null
        return sheets.firstOrNull { it.id.equals(storedId, true) && it.title.trim() == title }?.id
    }

    /** Title of the single coverage sheet published by builds before separate Visual/IR sheets. */
    fun legacySheetTitle(deviceName: String?): String {
        val n = deviceName?.trim().orEmpty()
        return if (n.isEmpty() || n == "<unknown>") "RID2CaltopoCoverage" else "${n}Coverage"
    }

    fun legacyDeterministicSheetId(deviceId: String, mapId: String): String =
        java.util.UUID.nameUUIDFromBytes("rid2caltopo:coverage-sheet:$deviceId:$mapId".toByteArray(Charsets.UTF_8)).toString()

    data class MapSheet(val id: String, val title: String)

    /**
     * Picks the sheet to update in place: one matching the deterministic id, else a stored published id
     * still on the map, else one titled like ours.
     */
    fun matchExistingSheet(sheets: List<MapSheet>, deterministicId: String, storedId: String?, title: String): String? {
        if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage && org.ncssar.rid2caltopo.core.R2cNative.available) {
            return org.ncssar.rid2caltopo.core.R2cNative.publisherMatchSheet(
                sheets.map { it.id to it.title }, deterministicId, storedId, title,
            )
        }
        sheets.firstOrNull { it.id.equals(deterministicId, true) }?.let { return it.id }
        if (!storedId.isNullOrBlank()) sheets.firstOrNull { it.id.equals(storedId, true) }?.let { return it.id }
        return sheets.firstOrNull { it.title.trim() == title }?.id
    }

    private val SHEET_ID_PATH = Regex("^/api/v1/map/[^/]+/MapGeoImage/[0-9A-Za-z-]+$")

    /** True for the CalTopo paths a personal signed account may use for coverage publishing. */
    @JvmStatic
    fun isCoveragePublishPath(path: String?): Boolean {
        if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
            org.ncssar.rid2caltopo.core.R2cNative.publisherIsPublishPath(path)?.let { return it }
        }
        if (path == null) return false
        if (path == RENDERGEO_PATH) return true
        if (SHEET_ID_PATH.matches(path)) return true
        if (!path.startsWith(GEOPROGRESS_PREFIX)) return false
        val id = path.substring(GEOPROGRESS_PREFIX.length)
        return id.isNotEmpty() && id.all { it.isLetterOrDigit() || it == '-' }
    }

    fun renderGeoJson(tifBytes: ByteArray, title: String): JSONObject = JSONObject()
        .put("url", "data:image/tiff;base64," + Base64.getEncoder().encodeToString(tifBytes))
        .put("title", title)
        .put("shared", false)
        .put("accountId", JSONObject.NULL)

    fun parseJobId(result: JSONObject?): String {
        val id = result?.optString("id", "")?.trim().orEmpty()
        if (id.isEmpty()) throw PublishException(Step.UPLOAD, 200, "CalTopo did not return a processing job id.")
        return id
    }

    sealed class Progress {
        object Pending : Progress()
        data class Done(val image: RenderedImage) : Progress()
        data class Error(val message: String) : Progress()
    }

    /** Parses a geoprogress `result`: {state: "..."} while working, {state: "done", image: {...}} at the end. */
    fun parseProgress(result: JSONObject?): Progress {
        if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
            val image = result?.optJSONObject("image")
            val props = image?.optJSONObject("properties")
            val maxZoom = if (props != null && props.has("maxZoom") && !props.isNull("maxZoom")) props.optInt("maxZoom") else null
            val size = if (props != null && props.has("downloadableSize") && !props.isNull("downloadableSize")) props.optLong("downloadableSize") else null
            org.ncssar.rid2caltopo.core.R2cNative.publisherParseProgress(
                result != null,
                result?.optString("state", "") ?: "",
                if (result != null && result.has("error")) result.optString("error", "") else null,
                if (image == null) null else image.optString("id", ""),
                maxZoom,
                size,
            )?.let { parsed ->
                return when (parsed.kind) {
                    "done" -> Progress.Done(RenderedImage(parsed.backendImageId, parsed.maxZoom, parsed.downloadableSize))
                    "pending" -> Progress.Pending
                    else -> Progress.Error(parsed.message)
                }
            }
        }
        if (result == null) return Progress.Error("CalTopo returned no progress information.")
        val state = result.optString("state", "").trim()
        val lower = state.lowercase()
        if (lower.startsWith("error") || lower.startsWith("fail") || result.has("error")) {
            val detail = result.optString("error", "").ifBlank { state }.ifBlank { "unknown error" }
            return Progress.Error("CalTopo could not process the GeoTIFF: $detail")
        }
        if (lower != "done") return Progress.Pending
        val image = result.optJSONObject("image")
            ?: return Progress.Error("CalTopo finished processing but returned no map sheet.")
        val id = image.optString("id", "").trim()
        if (id.isEmpty()) return Progress.Error("CalTopo finished processing but returned no map sheet id.")
        val props = image.optJSONObject("properties")
        val maxZoom = if (props != null && props.has("maxZoom") && !props.isNull("maxZoom")) props.optInt("maxZoom") else null
        val size = if (props != null && props.has("downloadableSize") && !props.isNull("downloadableSize")) props.optLong("downloadableSize") else null
        return Progress.Done(RenderedImage(id, maxZoom, size))
    }

    fun mapGeoImageJson(image: RenderedImage, title: String, folderId: String?, id: String? = null): JSONObject {
        if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
            org.ncssar.rid2caltopo.core.R2cNative.publisherMapGeoImageJson(
                image.backendImageId, title, folderId, id, image.maxZoom, image.downloadableSize,
            )?.let { return JSONObject(it) }
        }
        val props = JSONObject()
            .put("class", "MapGeoImage")
            .put("backendImageId", image.backendImageId)
            .put("title", title)
            .put("croppable", false)
            .put("folderId", if (folderId.isNullOrBlank()) JSONObject.NULL else folderId)
        if (image.downloadableSize != null) props.put("downloadableSize", image.downloadableSize)
        if (image.maxZoom != null) props.put("maxZoom", image.maxZoom)
        return JSONObject()
            .put("type", "Feature")
            .put("id", if (id.isNullOrBlank()) JSONObject.NULL else id)
            .put("geometry", JSONObject.NULL)
            .put("properties", props)
    }

    private fun checkOk(step: Step, r: Response) {
        if (!r.ok) {
            val msg = r.error?.takeIf { it.isNotBlank() } ?: "CalTopo rejected the request."
            throw PublishException(step, r.httpCode, msg.take(200))
        }
        val status = r.result?.optString("status", "") ?: ""
        if (status.isNotEmpty() && status != "ok") throw PublishException(step, r.httpCode, "CalTopo status: $status")
    }

    /**
     * Runs upload, processing and attach. Blocking; call off the UI thread.
     * [onProgress] receives the current step label.
     */
    fun publish(
        mapId: String,
        geoTiff: File,
        title: String,
        folderId: String?,
        transport: Transport,
        targetSheetId: String? = null,
        allowNullIdFallback: Boolean = true,
        replaceExisting: Boolean = false,
        onProgress: (String) -> Unit = {},
        pollIntervalMs: Long = POLL_INTERVAL_MS,
        pollTimeoutMs: Long = POLL_TIMEOUT_MS,
        clock: () -> Long = { System.currentTimeMillis() },
        sleep: (Long) -> Unit = { Thread.sleep(it) },
    ): Outcome {
        try {
            if (mapId.isBlank()) throw PublishException(Step.UPLOAD, 0, "No CalTopo map is connected.")
            if (!geoTiff.isFile || geoTiff.length() <= 0L) throw PublishException(Step.SAVE, 0, "Archived GeoTIFF file is missing.")

            onProgress("Uploading GeoTIFF…")
            val upload = transport.post(RENDERGEO_PATH, renderGeoJson(geoTiff.readBytes(), title))
            checkOk(Step.UPLOAD, upload)
            val jobId = parseJobId(upload.result)

            onProgress("Processing map sheet…")
            val deadline = clock() + pollTimeoutMs
            var image: RenderedImage? = null
            while (image == null) {
                sleep(pollIntervalMs)
                val p = transport.get(GEOPROGRESS_PREFIX + jobId)
                checkOk(Step.PROCESS, p)
                when (val parsed = parseProgress(p.result)) {
                    is Progress.Done -> image = parsed.image
                    is Progress.Error -> throw PublishException(Step.PROCESS, p.httpCode, parsed.message)
                    Progress.Pending -> if (clock() >= deadline) {
                        throw PublishException(Step.PROCESS, p.httpCode, "Timed out after ${pollTimeoutMs / 1000} s waiting for CalTopo to process the GeoTIFF.")
                    }
                }
            }

            onProgress("Attaching to map…")
            var attachedId: String?
            var inPlace = false
            if (!targetSheetId.isNullOrBlank() && replaceExisting) {
                // Updating an existing sheet in place keeps CalTopo's previous backendImageId (the old
                // raster stays visible), so delete the old sheet and recreate it with the same id.
                onProgress("Replacing existing map sheet…")
                val del = try { transport.delete(mapGeoImagePath(mapId, targetSheetId)) } catch (e: Exception) { null }
                if (del != null && !del.ok && del.httpCode != 404) {
                    throw PublishException(Step.ATTACH, del.httpCode, (del.error?.takeIf { it.isNotBlank() } ?: "Could not remove the previous map sheet."))
                }
            }
            if (!targetSheetId.isNullOrBlank()) {
                val attach = transport.post(mapGeoImagePath(mapId, targetSheetId), mapGeoImageJson(image, title, folderId, targetSheetId))
                val rejected = try { checkOk(Step.ATTACH, attach); false } catch (e: PublishException) {
                    if (allowNullIdFallback && attach.httpCode >= 400) true else throw e
                }
                if (!rejected) {
                    attachedId = attach.result?.optString("id", "")?.ifBlank { null } ?: targetSheetId
                    inPlace = true
                    return Outcome.Published(title, image.backendImageId, attachedId, folderId?.ifBlank { null }, inPlace)
                }
            }
            val attach = transport.post(mapGeoImagePath(mapId), mapGeoImageJson(image, title, folderId))
            checkOk(Step.ATTACH, attach)
            attachedId = attach.result?.optString("id", "")?.ifBlank { null }
            return Outcome.Published(title, image.backendImageId, attachedId, folderId?.ifBlank { null }, false)
        } catch (e: PublishException) {
            return Outcome.Failed(e.step, e.httpCode, e.message ?: "unknown error")
        } catch (e: Exception) {
            return Outcome.Failed(Step.UPLOAD, 0, e.message ?: e.javaClass.simpleName)
        }
    }

    sealed class RemoveOutcome {
        data class Removed(val sheetId: String) : RemoveOutcome()
        object NotFound : RemoveOutcome()
        data class Failed(val httpCode: Int, val message: String) : RemoveOutcome()
    }

    /** Deletes this device's coverage sheet. Tries each candidate id until one is deleted; 404 moves to the next. */
    fun remove(mapId: String, candidateIds: List<String>, transport: Transport): RemoveOutcome {
        if (mapId.isBlank()) return RemoveOutcome.Failed(0, "No CalTopo map is connected.")
        val ids = candidateIds.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        if (ids.isEmpty()) return RemoveOutcome.NotFound
        for (id in ids) {
            val r = try { transport.delete(mapGeoImagePath(mapId, id)) } catch (e: Exception) {
                return RemoveOutcome.Failed(0, e.message ?: e.javaClass.simpleName)
            }
            if (r.ok) return RemoveOutcome.Removed(id)
            if (r.httpCode == 404) continue
            return RemoveOutcome.Failed(r.httpCode, (r.error?.takeIf { it.isNotBlank() } ?: "CalTopo rejected the request.").take(200))
        }
        return RemoveOutcome.NotFound
    }
}
