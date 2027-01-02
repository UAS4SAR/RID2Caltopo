package org.ncssar.rid2caltopo.btrx

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * Searcher context extracted from the existing CalTopo artifact cache. No extra network
 * calls. Pure in-memory state; ingest is cheap enough for the CalTopo thread, snapshot
 * building is for the BTRX worker.
 */
class CaltopoSearcherContext {
    enum class ZoneKind { ICP, STAGING, LAUNCH }

    data class TrackSample(val trackId: String, val lat: Double, val lon: Double, val updatedTs: Long)

    data class SearcherTrack(
        val trackId: String,
        val title: String,
        val samples: List<TrackSample>,
        val lastReceivedMs: Long,
    ) {
        val last: TrackSample? get() = samples.lastOrNull()
    }

    data class IcpZone(
        val id: String,
        val kind: ZoneKind,
        val lat: Double,
        val lon: Double,
        val radiusM: Double,
        val label: String,
    )

    data class AssignmentArea(
        val id: String,
        val title: String,
        val status: String,
        val polygon: List<BtrxSearcherGeo.LatLon>?,
        val line: List<BtrxSearcherGeo.LatLon>?,
        val bbox: BtrxSearcherGeo.BBox,
    )

    data class Corridor(
        val id: String,
        val title: String,
        val points: List<BtrxSearcherGeo.LatLon>,
        val halfWidthM: Double,
        val bbox: BtrxSearcherGeo.BBox,
    )

    data class Snapshot(
        val mapId: String,
        val revision: Long,
        val builtAtMs: Long,
        val tracks: Map<String, SearcherTrack>,
        val icpZones: List<IcpZone>,
        val assignments: List<AssignmentArea>,
        val corridors: List<Corridor>,
        val launchLat: Double? = null,
        val launchLon: Double? = null,
    ) {
        fun trackSpeedMps(track: SearcherTrack): Double {
            val samples = track.samples
            if (samples.size < 2) return WALK_SPEED_MPS
            val a = samples[samples.lastIndex - 1]
            val b = samples.last()
            val dt = (b.updatedTs - a.updatedTs) / 1000.0
            if (dt <= 0.2) return WALK_SPEED_MPS
            val speed = BtrxSearcherGeo.metersBetween(a.lat, a.lon, b.lat, b.lon) / dt
            return if (speed > 3.0) min(speed, 15.0) else WALK_SPEED_MPS
        }

        fun coneRadiusM(track: SearcherTrack, nowMs: Long): Double {
            val last = track.last ?: return TRACK_BASE_M
            val ageS = max(0.0, (nowMs - last.updatedTs) / 1000.0)
            return BtrxSearcherGeo.coneRadiusM(ageS, trackSpeedMps(track))
        }
    }

    private data class TrackBuf(
        val title: String,
        val samples: ArrayDeque<TrackSample>,
        var lastReceivedMs: Long,
    )

    private val lock = Any()
    private var mapId: String = ""
    private var revision: Long = 0
    private val tracks = LinkedHashMap<String, TrackBuf>()
    private val markers = LinkedHashMap<String, IcpZone>()
    private val shapeZones = LinkedHashMap<String, IcpZone>()
    private val assignments = LinkedHashMap<String, AssignmentArea>()
    private val corridors = LinkedHashMap<String, Corridor>()
    private val folders = HashMap<String, String>()
    private var droneFolderId: String? = null
    private var launchLat: Double? = null
    private var launchLon: Double? = null

    fun setMapId(id: String) = synchronized(lock) {
        if (mapId != id) {
            clearLocked()
            mapId = id
        }
    }

    fun setDroneFolderId(id: String?) = synchronized(lock) { droneFolderId = id }

    fun setLaunch(lat: Double?, lon: Double?) = synchronized(lock) {
        launchLat = lat
        launchLon = lon
        revision++
    }

    fun clear() = synchronized(lock) { clearLocked() }

    fun ingest(feature: JSONObject, source: String, receivedAtMs: Long) = synchronized(lock) {
        ingestLocked(feature, source, receivedAtMs)
        revision++
    }

    fun reconcile(features: List<JSONObject>, receivedAtMs: Long) = synchronized(lock) {
        val keep = HashSet<String>()
        for (f in features) {
            val id = featureId(f) ?: continue
            keep += id
            ingestLocked(f, "full", receivedAtMs)
        }
        tracks.keys.retainAll(keep)
        markers.keys.retainAll(keep)
        shapeZones.keys.retainAll(keep)
        assignments.keys.retainAll(keep)
        corridors.keys.retainAll(keep)
        folders.keys.retainAll(keep)
        revision++
    }

    fun snapshot(nowMs: Long): Snapshot = synchronized(lock) {
        pruneTracksLocked(nowMs)
        val trackMap = LinkedHashMap<String, SearcherTrack>()
        for ((id, buf) in tracks) {
            trackMap[id] = SearcherTrack(id, buf.title, buf.samples.toList(), buf.lastReceivedMs)
        }
        val zones = ArrayList<IcpZone>()
        zones += markers.values
        zones += shapeZones.values
        val lat = launchLat
        val lon = launchLon
        if (lat != null && lon != null) {
            zones += IcpZone("launch", ZoneKind.LAUNCH, lat, lon, LAUNCH_RADIUS_M, "Launch")
        }
        Snapshot(mapId, revision, nowMs, trackMap, zones, assignments.values.toList(), corridors.values.toList(), lat, lon)
    }

    private fun clearLocked() {
        tracks.clear(); markers.clear(); shapeZones.clear(); assignments.clear(); corridors.clear(); folders.clear()
        launchLat = null; launchLon = null
        revision++
    }

    private fun ingestLocked(feature: JSONObject, source: String, receivedAtMs: Long) {
        val id = featureId(feature) ?: return
        if (isDelete(feature) || source == "ids-prune") {
            tracks.remove(id); markers.remove(id); shapeZones.remove(id)
            assignments.remove(id); corridors.remove(id); folders.remove(id)
            return
        }
        val props = feature.optJSONObject("properties") ?: JSONObject()
        val cls = props.optString("class", "")
        if (cls == "Folder") {
            folders[id] = props.optString("title", "")
            return
        }
        if (isDroneFeature(id, props)) {
            tracks.remove(id); corridors.remove(id)
            return
        }
        when (cls) {
            "AppTrack" -> ingestTrack(id, props, feature, receivedAtMs)
            "Marker" -> ingestMarker(id, props, feature)
            "Assignment" -> ingestAssignment(id, props, feature)
            "Shape" -> ingestShape(id, props, feature)
        }
    }

    private fun ingestTrack(id: String, props: JSONObject, feature: JSONObject, receivedAtMs: Long) {
        val coord = lastCoordinate(feature.optJSONObject("geometry")) ?: return
        val ts = updatedTs(coord, props, receivedAtMs)
        val sample = TrackSample(id, coord.lat, coord.lon, ts)
        val buf = tracks.getOrPut(id) { TrackBuf(props.optString("title", id), ArrayDeque(), receivedAtMs) }
        buf.lastReceivedMs = receivedAtMs
        val last = buf.samples.lastOrNull()
        when {
            last == null -> buf.samples.addLast(sample)
            ts > last.updatedTs -> buf.samples.addLast(sample)
            ts == last.updatedTs && (sample.lat != last.lat || sample.lon != last.lon) -> {
                buf.samples.removeLast(); buf.samples.addLast(sample)
            }
        }
        while (buf.samples.size > TRACK_SAMPLES) buf.samples.removeFirst()
        pruneTracksLocked(receivedAtMs)
        trimTrackLimitLocked()
    }

    private fun ingestMarker(id: String, props: JSONObject, feature: JSONObject) {
        if (isR2cMarker(props)) {
            markers.remove(id)
            return
        }
        val geom = feature.optJSONObject("geometry") ?: return
        if (geom.optString("type") != "Point") return
        val coord = point(geom.optJSONArray("coordinates")) ?: return
        val kind = markerKind(props) ?: run { markers.remove(id); return }
        val radius = if (kind == ZoneKind.ICP) ICP_RADIUS_M else STAGING_RADIUS_M
        markers[id] = IcpZone(id, kind, coord.lat, coord.lon, radius, props.optString("title", id))
    }

    private fun ingestAssignment(id: String, props: JSONObject, feature: JSONObject) {
        val status = props.optString("status", "").uppercase()
        if (status != "INPROGRESS" && status != "PREPARING") {
            assignments.remove(id)
            return
        }
        val geom = feature.optJSONObject("geometry") ?: return
        val type = geom.optString("type")
        val title = props.optString("title", id)
        when (type) {
            "Polygon", "MultiPolygon" -> {
                val ring = outerRing(geom) ?: return
                val simple = BtrxSearcherGeo.simplify(ring, ASSIGNMENT_VERTICES)
                val box = BtrxSearcherGeo.bboxOf(simple) ?: return
                assignments[id] = AssignmentArea(id, title, status, simple, null, box)
            }
            "LineString", "MultiLineString" -> {
                val line = linePoints(geom) ?: return
                val simple = BtrxSearcherGeo.simplify(line, ASSIGNMENT_VERTICES)
                val box = BtrxSearcherGeo.bboxOf(simple)?.padded(ASSIGNMENT_LINE_HALF_WIDTH_M, simple[0].lat) ?: return
                assignments[id] = AssignmentArea(id, title, status, null, simple, box)
            }
            else -> assignments.remove(id)
        }
        trimAssignmentsLocked()
    }

    private fun ingestShape(id: String, props: JSONObject, feature: JSONObject) {
        val geom = feature.optJSONObject("geometry") ?: return
        val type = geom.optString("type")
        val title = props.optString("title", "")
        val folderTitle = folders[props.optString("folderId", "")] ?: ""
        val kind = zoneKindFromText("$title $folderTitle ${props.optString("marker-symbol", "")}")
        if ((type == "Polygon" || type == "MultiPolygon") && kind != null) {
            val ring = outerRing(geom) ?: return
            val center = BtrxSearcherGeo.centroid(ring) ?: return
            val radius = min(250.0, max(ICP_RADIUS_M, BtrxSearcherGeo.boundingRadiusM(center, ring)))
            shapeZones[id] = IcpZone(id, kind, center.lat, center.lon, radius, title.ifEmpty { id })
            corridors.remove(id)
            return
        }
        shapeZones.remove(id)
        if (type != "LineString" && type != "MultiLineString") {
            corridors.remove(id)
            return
        }
        if (isArchivedCorridor(id, props, folderTitle)) {
            corridors.remove(id)
            return
        }
        if (!corridorTitle("$title $folderTitle")) {
            corridors.remove(id)
            return
        }
        val line = linePoints(geom) ?: return
        val simple = BtrxSearcherGeo.simplify(line, CORRIDOR_VERTICES)
        val box = BtrxSearcherGeo.bboxOf(simple)?.padded(CORRIDOR_HALF_WIDTH_M, simple[0].lat) ?: return
        corridors[id] = Corridor(id, title.ifEmpty { id }, simple, CORRIDOR_HALF_WIDTH_M, box)
        trimCorridorsLocked()
    }

    private fun pruneTracksLocked(nowMs: Long) {
        val cutoff = nowMs - TRACK_RETAIN_MS
        val drop = ArrayList<String>()
        for ((id, buf) in tracks) {
            while (buf.samples.isNotEmpty() && buf.samples.first().updatedTs < cutoff) buf.samples.removeFirst()
            if (buf.samples.isEmpty() || buf.lastReceivedMs < cutoff) drop += id
        }
        for (id in drop) tracks.remove(id)
    }

    private fun trimTrackLimitLocked() {
        if (tracks.size <= TRACK_LIMIT) return
        val ordered = tracks.entries.sortedBy { it.value.samples.lastOrNull()?.updatedTs ?: 0L }
        val extra = tracks.size - TRACK_LIMIT
        for (i in 0 until extra) tracks.remove(ordered[i].key)
    }

    private fun trimAssignmentsLocked() {
        if (assignments.size <= ASSIGNMENT_LIMIT) return
        val extra = assignments.size - ASSIGNMENT_LIMIT
        val keys = assignments.keys.take(extra)
        for (k in keys) assignments.remove(k)
    }

    private fun trimCorridorsLocked() {
        if (corridors.size <= CORRIDOR_LIMIT) return
        val extra = corridors.size - CORRIDOR_LIMIT
        val keys = corridors.keys.take(extra)
        for (k in keys) corridors.remove(k)
    }

    private fun isDroneFeature(id: String, props: JSONObject): Boolean {
        val hasProp = props.has("r2c_prop") && !props.isNull("r2c_prop")
        val folderId = props.optString("folderId", "")
        val folderTitle = folders[folderId] ?: ""
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxSearcher && org.ncssar.rid2caltopo.core.R2cNative.available) {
            org.ncssar.rid2caltopo.core.R2cNative.isDroneFeature(hasProp, folderId, folderTitle, droneFolderId)?.let { return it }
        }
        if (hasProp) return true
        if (droneFolderId != null && folderId == droneFolderId) return true
        return folderTitle.equals("Drone Tracks", ignoreCase = true)
    }

    private fun isR2cMarker(props: JSONObject): Boolean {
        if (props.has("r2c-guid") && !props.isNull("r2c-guid")) return true
        if (props.has("r2c_prop") && !props.isNull("r2c_prop")) return true
        return props.optString("marker-symbol", "") == "Drone"
    }

    private fun isArchivedCorridor(id: String, props: JSONObject, folderTitle: String): Boolean {
        if (props.has("r2c_prop") && !props.isNull("r2c_prop")) return true
        if (folderTitle.equals("Drone Tracks", ignoreCase = true)) return true
        if (props.optString("description", "").contains("/v/")) return true
        return try {
            org.ncssar.rid2caltopo.data.CaltopoMap.isArchivedShape(id)
        } catch (_: Throwable) {
            false
        }
    }

    companion object {
        const val TRACK_BASE_M = 30.0
        const val WALK_SPEED_MPS = 1.2
        const val TRACK_CAP_M = 400.0
        const val TRACK_LIVE_MAX_AGE_S = 60
        const val TRACK_STALE_MAX_AGE_S = 1800
        const val ICP_RADIUS_M = 100.0
        const val STAGING_RADIUS_M = 75.0
        const val LAUNCH_RADIUS_M = 50.0
        const val ASSIGNMENT_LINE_HALF_WIDTH_M = 50.0
        const val CORRIDOR_HALF_WIDTH_M = 30.0
        const val TRACK_SAMPLES = 32
        const val TRACK_LIMIT = 256
        const val TRACK_RETAIN_MS = 30 * 60_000L
        const val ASSIGNMENT_LIMIT = 128
        const val ASSIGNMENT_VERTICES = 256
        const val CORRIDOR_LIMIT = 128
        const val CORRIDOR_VERTICES = 512

        private val ICP_WORDS = listOf("icp", "command", "command post", "incident command", "base camp", "basecamp")
        private val STAGING_WORDS = listOf("staging", "stage area", "helispot", "helibase", "lz", "landing zone", "launch", "parking")
        private val SYMBOL_WORDS = listOf("icp", "command", "staging", "helispot", "parking")
        private val CORRIDOR_WORDS = listOf(
            "road", "rd", "trail", "route", "corridor", "highway", "hwy", "drive", "access", "fire road", "path",
        )

        fun isDelete(feature: JSONObject): Boolean {
            if (feature.optBoolean("deleted", false)) return true
            val properties = feature.optJSONObject("properties")
            if (properties == null) return feature.has("id") && !feature.has("geometry")
            if (properties.optBoolean("deleted", false)) return true
            val action = properties.optString("action", "")
            return action.equals("delete", true) || action.equals("removed", true)
        }

        fun featureId(feature: JSONObject): String? {
            val id = feature.optString("id", "")
            if (id.isNotEmpty()) return id
            return feature.optJSONObject("properties")?.optString("id")?.takeIf { it.isNotEmpty() }
        }

        fun tokens(text: String): List<String> =
            text.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

        fun markerKind(props: JSONObject): ZoneKind? {
            val title = props.optString("title", "")
            val symbol = props.optString("marker-symbol", "")
            zoneKindFromText("$title $symbol")?.let { return it }
            val joined = tokens("$title $symbol").joinToString(" ")
            if (SYMBOL_WORDS.any { joined.contains(it) }) {
                return if (joined.contains("icp") || joined.contains("command")) ZoneKind.ICP else ZoneKind.STAGING
            }
            return null
        }

        fun zoneKindFromText(text: String): ZoneKind? {
            val lower = text.lowercase()
            val toks = tokens(text)
            val joined = toks.joinToString(" ")
            if (ICP_WORDS.any { phrase -> phrase.contains(' ') && lower.contains(phrase) || toks.contains(phrase) || joined.contains(phrase) }) {
                return ZoneKind.ICP
            }
            if (STAGING_WORDS.any { phrase -> phrase.contains(' ') && lower.contains(phrase) || toks.contains(phrase) }) {
                return ZoneKind.STAGING
            }
            return null
        }

        fun corridorTitle(text: String): Boolean {
            val lower = text.lowercase()
            val toks = tokens(text)
            return CORRIDOR_WORDS.any { phrase ->
                if (phrase.contains(' ')) lower.contains(phrase) else toks.contains(phrase)
            }
        }

        data class Coord(val lat: Double, val lon: Double, val ts: Long?)

        fun lastCoordinate(geometry: JSONObject?): Coord? {
            if (geometry == null) return null
            return when (geometry.optString("type")) {
                "Point" -> point(geometry.optJSONArray("coordinates"))
                "LineString" -> lastOfLine(geometry.optJSONArray("coordinates"))
                "MultiLineString" -> {
                    val lines = geometry.optJSONArray("coordinates") ?: return null
                    if (lines.length() == 0) null else lastOfLine(lines.optJSONArray(lines.length() - 1))
                }
                else -> null
            }
        }

        fun updatedTs(coord: Coord, props: JSONObject, receivedAtMs: Long): Long {
            val fromCoord = coord.ts
            val chosen = when {
                fromCoord != null && plausibleEpochMs(fromCoord) -> fromCoord
                else -> propertyUpdated(props) ?: receivedAtMs
            }
            return if (chosen > receivedAtMs + 60_000L) receivedAtMs else chosen
        }

        private fun plausibleEpochMs(v: Long): Boolean = v > 1_000_000_000_000L && v < 10_000_000_000_000L

        private fun propertyUpdated(props: JSONObject): Long? {
            if (!props.has("updated") || props.isNull("updated")) return null
            val raw = props.opt("updated") ?: return null
            val n = when (raw) {
                is Number -> raw.toLong()
                is String -> raw.toLongOrNull()
                else -> null
            } ?: return null
            return if (plausibleEpochMs(n)) n else null
        }

        private fun point(arr: JSONArray?): Coord? {
            if (arr == null || arr.length() < 2) return null
            val lon = arr.optDouble(0, Double.NaN)
            val lat = arr.optDouble(1, Double.NaN)
            if (!lat.isFinite() || !lon.isFinite()) return null
            val ts = if (arr.length() >= 4) arr.optLong(3, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE } else null
            return Coord(lat, lon, ts)
        }

        private fun lastOfLine(arr: JSONArray?): Coord? {
            if (arr == null || arr.length() == 0) return null
            return point(arr.optJSONArray(arr.length() - 1))
        }

        private fun linePoints(geom: JSONObject): List<BtrxSearcherGeo.LatLon>? {
            val type = geom.optString("type")
            val coords = geom.optJSONArray("coordinates") ?: return null
            val out = ArrayList<BtrxSearcherGeo.LatLon>()
            if (type == "LineString") {
                for (i in 0 until coords.length()) {
                    val c = point(coords.optJSONArray(i)) ?: continue
                    out += BtrxSearcherGeo.LatLon(c.lat, c.lon)
                }
            } else {
                for (i in 0 until coords.length()) {
                    val line = coords.optJSONArray(i) ?: continue
                    for (j in 0 until line.length()) {
                        val c = point(line.optJSONArray(j)) ?: continue
                        out += BtrxSearcherGeo.LatLon(c.lat, c.lon)
                    }
                }
            }
            return out.takeIf { it.size >= 2 }
        }

        private fun outerRing(geom: JSONObject): List<BtrxSearcherGeo.LatLon>? {
            val coords = geom.optJSONArray("coordinates") ?: return null
            val ring = if (geom.optString("type") == "Polygon") coords.optJSONArray(0)
            else coords.optJSONArray(0)?.optJSONArray(0)
            if (ring == null) return null
            val out = ArrayList<BtrxSearcherGeo.LatLon>()
            for (i in 0 until ring.length()) {
                val c = point(ring.optJSONArray(i)) ?: continue
                out += BtrxSearcherGeo.LatLon(c.lat, c.lon)
            }
            return out.takeIf { it.size >= 3 }
        }
    }
}
