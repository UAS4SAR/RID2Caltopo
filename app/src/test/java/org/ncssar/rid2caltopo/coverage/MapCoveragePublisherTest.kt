package org.ncssar.rid2caltopo.coverage

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

/** Mocked tests for the CalTopo Map Sheet publish flow. No network access. */
class MapCoveragePublisherTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeTransport(
        val upload: MapCoveragePublisher.Response,
        val progress: MutableList<MapCoveragePublisher.Response>,
        val attach: MapCoveragePublisher.Response,
    ) : MapCoveragePublisher.Transport {
        val posts = mutableListOf<Pair<String, JSONObject>>()
        val gets = mutableListOf<String>()
        override fun post(path: String, json: JSONObject): MapCoveragePublisher.Response {
            posts += path to json
            return if (path == MapCoveragePublisher.RENDERGEO_PATH) upload else attach
        }
        override fun delete(path: String): MapCoveragePublisher.Response = MapCoveragePublisher.Response(true, 200, null, null)
        override fun get(path: String): MapCoveragePublisher.Response {
            gets += path
            return if (progress.size > 1) progress.removeAt(0) else progress.first()
        }
    }

    private fun ok(json: String) = MapCoveragePublisher.Response(true, 200, JSONObject(json), null)
    private fun fail(code: Int, msg: String) = MapCoveragePublisher.Response(false, code, null, msg)

    private fun tif(): File = tmp.newFile("coverage.tif").apply { writeBytes(byteArrayOf(0x49, 0x49, 0x2A, 0x00, 1, 2, 3)) }

    private val doneJson = """{"state":"done","image":{"id":"ABC123","type":"Feature","properties":{"maxZoom":14,"downloadableSize":36864,"title":"t"}}}"""

    private fun run(t: FakeTransport, file: File = tif(), folder: String? = "folder-1", mapId: String = "MAP123"): MapCoveragePublisher.Outcome {
        var now = 0L
        return MapCoveragePublisher.publish(
            mapId = mapId, geoTiff = file, title = "Coverage - M4TD", folderId = folder, transport = t,
            clock = { now }, sleep = { now += it },
        )
    }

    @Test fun renderGeoJsonEmbedsTiffAsDataUrl() {
        val bytes = byteArrayOf(0x49, 0x49, 0x2A, 0x00, 9)
        val j = MapCoveragePublisher.renderGeoJson(bytes, "Coverage - M4TD")
        assertEquals("data:image/tiff;base64," + Base64.getEncoder().encodeToString(bytes), j.getString("url"))
        assertEquals("Coverage - M4TD", j.getString("title"))
        assertFalse(j.getBoolean("shared"))
        assertTrue(j.isNull("accountId"))
        assertEquals(setOf("url", "title", "shared", "accountId"), j.keys().asSequence().toSet())
    }

    @Test fun progressParserHandlesQueuedDoneAndErrors() {
        assertEquals(MapCoveragePublisher.Progress.Pending, MapCoveragePublisher.parseProgress(JSONObject("""{"state":"Queued . . ."}""")))
        assertEquals(MapCoveragePublisher.Progress.Pending, MapCoveragePublisher.parseProgress(JSONObject("""{"state":"Initializing . . ."}""")))
        val done = MapCoveragePublisher.parseProgress(JSONObject(doneJson))
        assertTrue(done is MapCoveragePublisher.Progress.Done)
        val img = (done as MapCoveragePublisher.Progress.Done).image
        assertEquals("ABC123", img.backendImageId)
        assertEquals(14, img.maxZoom)
        assertEquals(36864L, img.downloadableSize)
        assertTrue(MapCoveragePublisher.parseProgress(JSONObject("""{"state":"Error: bad projection"}""")) is MapCoveragePublisher.Progress.Error)
        assertTrue(MapCoveragePublisher.parseProgress(JSONObject("""{"state":"done"}""")) is MapCoveragePublisher.Progress.Error)
        assertTrue(MapCoveragePublisher.parseProgress(null) is MapCoveragePublisher.Progress.Error)
    }

    @Test fun mapGeoImageJsonIncludesFolderWhenKnown() {
        val img = MapCoveragePublisher.RenderedImage("ABC123", 14, 36864L)
        val j = MapCoveragePublisher.mapGeoImageJson(img, "Coverage - M4TD", "folder-1")
        assertEquals("Feature", j.getString("type"))
        assertTrue(j.isNull("id"))
        assertTrue(j.isNull("geometry"))
        val p = j.getJSONObject("properties")
        assertEquals("MapGeoImage", p.getString("class"))
        assertEquals("ABC123", p.getString("backendImageId"))
        assertEquals("Coverage - M4TD", p.getString("title"))
        assertEquals(36864L, p.getLong("downloadableSize"))
        assertEquals(14, p.getInt("maxZoom"))
        assertFalse(p.getBoolean("croppable"))
        assertEquals("folder-1", p.getString("folderId"))
        assertTrue(MapCoveragePublisher.mapGeoImageJson(img, "t", null).getJSONObject("properties").isNull("folderId"))
        assertEquals("/api/v1/map/MAP123/MapGeoImage", MapCoveragePublisher.mapGeoImagePath("MAP123"))
    }

    @Test fun happyPathRunsThreeStepsInOrder() {
        val t = FakeTransport(
            ok("""{"id":"job-1","manual":false}"""),
            mutableListOf(ok("""{"state":"Queued . . ."}"""), ok("""{"state":"Initializing . . ."}"""), ok(doneJson)),
            ok("""{"id":"feature-1"}"""),
        )
        val out = run(t)
        assertTrue(out.toString(), out is MapCoveragePublisher.Outcome.Published)
        out as MapCoveragePublisher.Outcome.Published
        assertEquals("ABC123", out.backendImageId)
        assertEquals("feature-1", out.mapGeoImageId)
        assertEquals("folder-1", out.folderId)
        assertEquals(listOf("/api/v1/rendergeo", "/api/v1/map/MAP123/MapGeoImage"), t.posts.map { it.first })
        assertEquals(listOf("/api/v1/geoprogress/job-1", "/api/v1/geoprogress/job-1", "/api/v1/geoprogress/job-1"), t.gets)
        assertEquals("ABC123", t.posts[1].second.getJSONObject("properties").getString("backendImageId"))
    }

    @Test fun uploadRejectionStopsBeforePolling() {
        val t = FakeTransport(fail(403, "Forbidden"), mutableListOf(ok(doneJson)), ok("{}"))
        val out = run(t) as MapCoveragePublisher.Outcome.Failed
        assertEquals(MapCoveragePublisher.Step.UPLOAD, out.step)
        assertEquals(403, out.httpCode)
        assertTrue(out.describe().contains("uploading the GeoTIFF (HTTP 403)"))
        assertTrue(t.gets.isEmpty())
        assertEquals(1, t.posts.size)
    }

    @Test fun processingErrorFailsFast() {
        val t = FakeTransport(ok("""{"id":"job-1"}"""), mutableListOf(ok("""{"state":"Failed"}""")), ok("{}"))
        val out = run(t) as MapCoveragePublisher.Outcome.Failed
        assertEquals(MapCoveragePublisher.Step.PROCESS, out.step)
        assertEquals(1, t.posts.size)
    }

    @Test fun processingTimeoutGivesUp() {
        val t = FakeTransport(ok("""{"id":"job-1"}"""), mutableListOf(ok("""{"state":"Queued . . ."}""")), ok("{}"))
        val out = run(t) as MapCoveragePublisher.Outcome.Failed
        assertEquals(MapCoveragePublisher.Step.PROCESS, out.step)
        assertTrue(out.message.contains("Timed out"))
        assertTrue(t.gets.size in 55..65)
    }

    @Test fun attachRejectionIsReported() {
        val t = FakeTransport(ok("""{"id":"job-1"}"""), mutableListOf(ok(doneJson)), fail(404, "Not found"))
        val out = run(t) as MapCoveragePublisher.Outcome.Failed
        assertEquals(MapCoveragePublisher.Step.ATTACH, out.step)
        assertEquals(404, out.httpCode)
        assertTrue(out.describe().contains("attaching to the map (HTTP 404): Not found"))
    }

    @Test fun missingMapOrFileFailsWithoutRequests() {
        val t = FakeTransport(ok("""{"id":"job-1"}"""), mutableListOf(ok(doneJson)), ok("{}"))
        assertTrue(run(t, mapId = "") is MapCoveragePublisher.Outcome.Failed)
        val missing = File(tmp.root, "nope.tif")
        val out = run(t, file = missing) as MapCoveragePublisher.Outcome.Failed
        assertEquals(MapCoveragePublisher.Step.SAVE, out.step)
        assertTrue(t.posts.isEmpty())
    }

    @Test fun personalGuardAllowsOnlyCoveragePublishPaths() {
        assertTrue(MapCoveragePublisher.isCoveragePublishPath("/api/v1/rendergeo"))
        assertTrue(MapCoveragePublisher.isCoveragePublishPath("/api/v1/geoprogress/2245a90c-7938-4bd0-8fd6-d0ecd531e7dc"))
        assertFalse(MapCoveragePublisher.isCoveragePublishPath("/api/v1/geoprogress/"))
        assertFalse(MapCoveragePublisher.isCoveragePublishPath("/api/v1/geoprogress/a/b"))
        assertFalse(MapCoveragePublisher.isCoveragePublishPath("/api/v1/acct/X/CollaborativeMap"))
        assertFalse(MapCoveragePublisher.isCoveragePublishPath(null))
        assertNull(null)
    }

    @Test fun deterministicSheetIdIsRepeatableAndDiffersFromDeviceId() {
        val dev = "0f6a2c1e-1111-2222-3333-444455556666"
        val a = MapCoveragePublisher.deterministicSheetId(dev, "AB3V0PM")
        assertEquals(a, MapCoveragePublisher.deterministicSheetId(dev, "AB3V0PM"))
        assertFalse(a.equals(dev, true))
        assertFalse(a == MapCoveragePublisher.deterministicSheetId(dev, "OTHER"))
        java.util.UUID.fromString(a)
    }

    @Test fun sheetTitleUsesDeviceNameWithoutSpacesOrTime() {
        assertEquals("a5pro Visual Coverage", MapCoveragePublisher.sheetTitle(" a5pro "))
        assertEquals("RID2Caltopo Visual Coverage", MapCoveragePublisher.sheetTitle(""))
        assertEquals("RID2Caltopo Visual Coverage", MapCoveragePublisher.sheetTitle(null))
    }

    @Test fun matchPrefersDeterministicThenStoredThenTitle() {
        val sheets = listOf(
            MapCoveragePublisher.MapSheet("t1", "a5pro Visual Coverage"),
            MapCoveragePublisher.MapSheet("s1", "old"),
            MapCoveragePublisher.MapSheet("D1", "x"),
        )
        assertEquals("D1", MapCoveragePublisher.matchExistingSheet(sheets, "d1", "s1", "a5pro Visual Coverage"))
        assertEquals("s1", MapCoveragePublisher.matchExistingSheet(sheets, "zz", "s1", "a5pro Visual Coverage"))
        assertEquals("t1", MapCoveragePublisher.matchExistingSheet(sheets, "zz", null, "a5pro Visual Coverage"))
        assertNull(MapCoveragePublisher.matchExistingSheet(sheets, "zz", "qq", "none"))
    }

    @Test fun republishUpdatesTargetIdInPlace() {
        val t = FakeTransport(ok("""{"id":"job-1"}"""), mutableListOf(ok(doneJson)), ok("""{"id":"sheet-7"}"""))
        val out = MapCoveragePublisher.publish("MAP", tif(), "a5pro Visual Coverage", null, t,
            targetSheetId = "sheet-7", allowNullIdFallback = false, pollIntervalMs = 1, sleep = {})
        assertTrue(out is MapCoveragePublisher.Outcome.Published)
        assertTrue((out as MapCoveragePublisher.Outcome.Published).updatedInPlace)
        assertEquals("sheet-7", out.mapGeoImageId)
        assertEquals("/api/v1/map/MAP/MapGeoImage/sheet-7", t.posts[1].first)
        assertEquals("sheet-7", t.posts[1].second.getString("id"))
        assertEquals(2, t.posts.size)
    }

    @Test fun firstCreateFallsBackOnceWhenClientIdRejected() {
        val t = object : MapCoveragePublisher.Transport {
            val posts = mutableListOf<String>()
            val ids = mutableListOf<Any>()
            override fun post(path: String, json: JSONObject): MapCoveragePublisher.Response {
                posts += path
                if (path == MapCoveragePublisher.RENDERGEO_PATH) return ok("""{"id":"job-1"}""")
                ids += json.get("id")
                return if (path.endsWith("/MapGeoImage")) ok("""{"id":"srv-1"}""") else fail(400, "bad id")
            }
            override fun get(path: String) = ok(doneJson)
            override fun delete(path: String) = ok("{}")
        }
        val out = MapCoveragePublisher.publish("MAP", tif(), "a5pro Visual Coverage", null, t,
            targetSheetId = "det-1", allowNullIdFallback = true, pollIntervalMs = 1, sleep = {})
        assertTrue(out is MapCoveragePublisher.Outcome.Published)
        out as MapCoveragePublisher.Outcome.Published
        assertFalse(out.updatedInPlace)
        assertEquals("srv-1", out.mapGeoImageId)
        assertEquals(listOf("/api/v1/rendergeo", "/api/v1/map/MAP/MapGeoImage/det-1", "/api/v1/map/MAP/MapGeoImage"), t.posts)
    }

    @Test fun republishOfExistingSheetDoesNotFallBackToCreate() {
        val t = FakeTransport(ok("""{"id":"job-1"}"""), mutableListOf(ok(doneJson)), fail(500, "nope"))
        val out = MapCoveragePublisher.publish("MAP", tif(), "a5pro Visual Coverage", null, t,
            targetSheetId = "sheet-7", allowNullIdFallback = false, pollIntervalMs = 1, sleep = {})
        assertTrue(out is MapCoveragePublisher.Outcome.Failed)
        assertEquals(2, t.posts.size)
    }

    @Test fun removeDeletesCandidatesAndSkips404() {
        val deletes = mutableListOf<String>()
        val t = object : MapCoveragePublisher.Transport {
            override fun post(path: String, json: JSONObject) = fail(0, "")
            override fun get(path: String) = fail(0, "")
            override fun delete(path: String): MapCoveragePublisher.Response {
                deletes += path
                return if (path.endsWith("gone")) fail(404, "not found") else ok("{}")
            }
        }
        val r = MapCoveragePublisher.remove("MAP", listOf("gone", "live"), t)
        assertEquals(MapCoveragePublisher.RemoveOutcome.Removed("live"), r)
        assertEquals(listOf("/api/v1/map/MAP/MapGeoImage/gone", "/api/v1/map/MAP/MapGeoImage/live"), deletes)
        assertEquals(MapCoveragePublisher.RemoveOutcome.NotFound, MapCoveragePublisher.remove("MAP", listOf("gone"), t))
    }

    @Test fun removeReportsServerError() {
        val t = object : MapCoveragePublisher.Transport {
            override fun post(path: String, json: JSONObject) = fail(0, "")
            override fun get(path: String) = fail(0, "")
            override fun delete(path: String) = fail(403, "forbidden")
        }
        assertEquals(MapCoveragePublisher.RemoveOutcome.Failed(403, "forbidden"), MapCoveragePublisher.remove("MAP", listOf("a"), t))
    }

    @Test fun personalGuardAllowsSheetIdPaths() {
        assertTrue(MapCoveragePublisher.isCoveragePublishPath("/api/v1/map/MAP/MapGeoImage/abc-123"))
        assertFalse(MapCoveragePublisher.isCoveragePublishPath("/api/v1/map/MAP/MapGeoImage/"))
        assertFalse(MapCoveragePublisher.isCoveragePublishPath("/api/v1/map/MAP/Marker/abc"))
    }

    private inner class RecordingTransport(val deleteResponse: MapCoveragePublisher.Response) : MapCoveragePublisher.Transport {
        val calls = mutableListOf<String>()
        override fun post(path: String, json: JSONObject): MapCoveragePublisher.Response {
            calls += "POST $path"
            return if (path == MapCoveragePublisher.RENDERGEO_PATH) ok("""{"id":"job-1"}""") else ok("""{"id":"sheet-7"}""")
        }
        override fun delete(path: String): MapCoveragePublisher.Response { calls += "DELETE $path"; return deleteResponse }
        override fun get(path: String) = ok(doneJson)
    }

    @Test fun republishOfExistingSheetDeletesThenRecreatesSameId() {
        val t = RecordingTransport(ok("{}"))
        val out = MapCoveragePublisher.publish("MAP", tif(), "a5pro Visual Coverage", null, t,
            targetSheetId = "sheet-7", allowNullIdFallback = false, replaceExisting = true, pollIntervalMs = 1, sleep = {})
        assertTrue(out is MapCoveragePublisher.Outcome.Published)
        assertEquals(listOf("POST /api/v1/rendergeo", "DELETE /api/v1/map/MAP/MapGeoImage/sheet-7", "POST /api/v1/map/MAP/MapGeoImage/sheet-7"), t.calls)
    }

    @Test fun republishTreatsDelete404AsAlreadyGone() {
        val t = RecordingTransport(fail(404, "not found"))
        val out = MapCoveragePublisher.publish("MAP", tif(), "a5pro Visual Coverage", null, t,
            targetSheetId = "sheet-7", allowNullIdFallback = false, replaceExisting = true, pollIntervalMs = 1, sleep = {})
        assertTrue(out is MapCoveragePublisher.Outcome.Published)
        assertEquals(3, t.calls.size)
    }

    @Test fun republishReportsFailedDeleteAndDoesNotRecreate() {
        val t = RecordingTransport(fail(403, "forbidden"))
        val out = MapCoveragePublisher.publish("MAP", tif(), "a5pro Visual Coverage", null, t,
            targetSheetId = "sheet-7", allowNullIdFallback = false, replaceExisting = true, pollIntervalMs = 1, sleep = {})
        assertTrue(out is MapCoveragePublisher.Outcome.Failed)
        assertEquals(listOf("POST /api/v1/rendergeo", "DELETE /api/v1/map/MAP/MapGeoImage/sheet-7"), t.calls)
    }

    @Test fun mapSheetPublishWithoutFolderSendsNullFolderId() {
        val t = FakeTransport(
            ok("""{"id":"job-1","manual":false}"""),
            mutableListOf(ok(doneJson)),
            ok("""{"id":"feature-1"}"""),
        )
        val out = run(t, folder = null)
        assertTrue(out.toString(), out is MapCoveragePublisher.Outcome.Published)
        assertNull((out as MapCoveragePublisher.Outcome.Published).folderId)
        val attach = t.posts.first { it.first == "/api/v1/map/MAP123/MapGeoImage" }.second
        assertTrue(attach.getJSONObject("properties").isNull("folderId"))
    }
}
