package org.ncssar.rid2caltopo.video

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.ncssar.rid2caltopo.data.CaltopoMap
import java.lang.reflect.Field

class MapPaneDroneTracksMarkerTest {
    private lateinit var folderIdField: Field
    private var originalFolderId: String? = null
    private val droneFolder = "drone-tracks-folder"

    @Before
    fun setUp() {
        folderIdField = CaltopoMap::class.java.getDeclaredField("FolderId").apply { isAccessible = true }
        originalFolderId = folderIdField.get(null) as String?
        folderIdField.set(null, droneFolder)
    }

    @After
    fun tearDown() {
        folderIdField.set(null, originalFolderId)
    }

    private fun folder(id: String, title: String) = JSONObject().put("id", id)
        .put("properties", JSONObject().put("class", "Folder").put("title", title))

    private fun marker(id: String, title: String, folderId: String) = JSONObject().put("id", id)
        .put("properties", JSONObject().put("class", "Marker").put("title", title).put("folderId", folderId))
        .put("geometry", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(-122.0).put(37.0)))

    private fun track(id: String, className: String, folderId: String) = JSONObject().put("id", id)
        .put("properties", JSONObject().put("class", className).put("title", id).put("folderId", folderId))
        .put(
            "geometry",
            JSONObject().put("type", "LineString").put(
                "coordinates",
                JSONArray().put(JSONArray().put(-122.0).put(37.0)).put(JSONArray().put(-122.1).put(37.1))
            )
        )

    @Test
    fun markerInActiveDroneTracksFolderIsRenderedAndRespectsHiddenState() {
        val features = listOf(
            folder(droneFolder, "Drone Tracks"),
            marker("src", "src", droneFolder),
            track("shape-track", "Shape", droneFolder),
            track("live-track", "LiveTrack", droneFolder)
        )

        val state = buildArtifactOverlayState(features)
        assertEquals(listOf("src"), state.points.map { it.id })
        assertEquals(emptyList<String>(), state.lines.map { it.id })

        assertEquals(emptyList<String>(), buildArtifactOverlayState(features, hiddenItemIds = setOf("src")).points.map { it.id })
        assertEquals(emptyList<String>(), buildArtifactOverlayState(features, hiddenFolderIds = setOf(droneFolder)).points.map { it.id })
    }

    @Test
    fun tracksInActiveDroneTracksFolderStaySuppressed() {
        val state = buildArtifactOverlayState(
            listOf(
                folder(droneFolder, "Drone Tracks"),
                track("shape-track", "Shape", droneFolder),
                track("live-track", "LiveTrack", droneFolder)
            )
        )
        assertEquals(0, state.lines.size)
        assertEquals(0, state.points.size)
    }
}
