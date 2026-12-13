package org.ncssar.rid2caltopo.btrx

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.ncssar.rid2caltopo.data.DisplayUnits
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class BtrxAccuracyRingTest {
    @Test fun circleIsClosedAndAboutFiveDegrees() {
        for (radius in doubleArrayOf(15.24, 50.0, 500.0)) {
            checkCircle(40.0, -105.0, radius)
            checkCircle(80.0, 10.0, radius)
        }
    }

    @Test fun titleFollowsUnits() {
        assertEquals(
            "BTRX range: Garmin/0x11-1 75'",
            BtrxAccuracyRing.title("Garmin/0x11-1", 22.86, DisplayUnits.IMPERIAL),
        )
        assertEquals(
            "BTRX range: Garmin/0x11-1 23 m",
            BtrxAccuracyRing.title("Garmin/0x11-1", 22.86, DisplayUnits.METRIC),
        )
        assertNull(BtrxAccuracyRing.titleIfKnown("Garmin/0x11-1", Double.NaN, DisplayUnits.IMPERIAL))
    }

    @Test fun descriptionUsesClueTitleAndShortId() {
        val marker = "AbCdEf12-1111-1111-1111-111111111111"
        assertEquals("abcdef12", BtrxAccuracyRing.shortClueId(marker))
        assertEquals(
            "Accuracy ring for clue BTRX: Ada (abcdef12)",
            BtrxAccuracyRing.description("BTRX: Ada", marker),
        )
    }

    @Test fun unknownSigmaSkipsAndHasNoTitle() {
        for (value in doubleArrayOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1.0, -0.01)) {
            assertFalse(BtrxAccuracyRing.known(value))
            assertNull(BtrxAccuracyRing.titleIfKnown("Garmin/0x11-1", value))
            assertFalse(BtrxAccuracyRing.shouldQueue(value, publish = true))
        }
        assertFalse(BtrxAccuracyRing.known(Float.NaN))
        assertFalse(BtrxAccuracyRing.known(Float.POSITIVE_INFINITY))
        assertFalse(BtrxAccuracyRing.known(-1f))
        assertFalse(BtrxAccuracyRing.shouldQueue(15.24, publish = false))
        assertTrue(BtrxAccuracyRing.shouldQueue(15.24, publish = true))
        assertEquals(BtrxAccuracyRing.SKIP_LOCAL_ONLY, BtrxAccuracyRing.skipReason(false, 15.24, true))
        assertEquals(BtrxAccuracyRing.SKIP_NO_2SIGMA, BtrxAccuracyRing.skipReason(true, Double.NaN, true))
        assertNull(BtrxAccuracyRing.skipReason(true, 15.24, true))
        assertEquals(BtrxAccuracyRing.SKIP_NOT_BTRX, BtrxAccuracyRing.skipReason(true, 15.24, false))
        assertEquals("BTRX ring queued clue=abcdef12", BtrxAccuracyRing.ringLine("AbCdEf12-rest", true, 15.24, true))
        assertEquals(
            "BTRX ring skipped clue=abcdef12 reason=not_btrx_clue",
            BtrxAccuracyRing.ringLine("AbCdEf12-rest", true, 15.24, false),
        )
    }

    @Test fun ringIdIsDeterministicAndNotTheClueId() {
        val clueId = "11111111-1111-1111-1111-111111111111"
        val ring = BtrxAccuracyRing.ringId(clueId)
        assertEquals(ring, BtrxAccuracyRing.ringId(clueId))
        assertNotEquals(clueId, ring)
        assertNotEquals(ring, BtrxAccuracyRing.ringId("22222222-2222-2222-2222-222222222222"))
    }

    @Test fun featureIsASeparateClosedShape() {
        val feature = BtrxAccuracyRing.feature(
            "ring-1", 40.0, -105.0, 22.86,
            "Garmin/0x11-1", "BTRX: Ada", "ABCDEF12-1111-1111-1111-111111111111",
            "folder-1", DisplayUnits.IMPERIAL,
        )
        assertEquals("Feature", feature.getString("type"))
        assertFalse(feature.has("folderId"))
        val properties = feature.getJSONObject("properties")
        assertEquals("Shape", properties.getString("class"))
        assertEquals("BTRX range: Garmin/0x11-1 75'", properties.getString("title"))
        assertEquals("Accuracy ring for clue BTRX: Ada (abcdef12)", properties.getString("description"))
        assertEquals("folder-1", properties.getString("folderId"))
        assertEquals("#000000", properties.getString("stroke"))
        assertEquals(2, properties.getInt("stroke-width"))
        assertEquals(1, properties.getInt("stroke-opacity"))
        val bare = BtrxAccuracyRing.feature(
            "ring-1", 40.0, -105.0, 22.86,
            "Garmin/0x11-1", "BTRX: Ada", "ABCDEF12-rest",
            "  ", DisplayUnits.METRIC,
        )
        assertFalse(bare.getJSONObject("properties").has("folderId"))
        assertEquals("BTRX range: Garmin/0x11-1 23 m", bare.getJSONObject("properties").getString("title"))
        val coordinates = feature.getJSONObject("geometry").getJSONArray("coordinates")
        assertEquals(73, coordinates.length())
        val first = coordinates.getJSONArray(0)
        val last = coordinates.getJSONArray(72)
        assertEquals(2, first.length())
        assertEquals(first.getDouble(0), last.getDouble(0), 0.0)
        assertEquals(first.getDouble(1), last.getDouble(1), 0.0)
        val roundTrip = BtrxAccuracyRing.Request.fromJson(
            JSONObject(BtrxAccuracyRing.Request.pending("c", 1.0, 2.0, 15.24, "BTRX: Ada", "Ada #2").toJson().toString()),
        )
        assertEquals("BTRX: Ada", roundTrip?.clueTitle)
        assertEquals("Ada #2", roundTrip?.labelName)
        assertEquals(BtrxAccuracyRing.ringId("c"), roundTrip?.ringId)
        assertEquals(BtrxAccuracyRing.PENDING, roundTrip?.state)
    }

    @Test fun oldSidecarLoadsWithoutNewFields() {
        val old = JSONObject(
            """{"clueId":"c","ringId":"r","lat":1,"lon":2,"radiusM":22.86,"title":"75ft","state":"pending","lastError":"","attempts":1}""",
        )
        val loaded = BtrxAccuracyRing.Request.fromJson(old)
        assertEquals("", loaded?.clueTitle)
        assertEquals("", loaded?.labelName)
        assertEquals("75ft", loaded?.title)
        assertEquals("Garmin/0x11-1", BtrxAccuracyRing.mapLabel("", "BTRX: Garmin/0x11-1", "BTRX: other"))
        assertEquals("BTRX: Ada", BtrxAccuracyRing.clueTitleForRing("", "BTRX: Ada"))
    }

    private fun checkCircle(lat: Double, lon: Double, radiusM: Double) {
        val points = BtrxAccuracyRing.circle(lat, lon, radiusM)
        assertEquals(73, points.size)
        assertEquals(points[0][0], points[72][0], 0.0)
        assertEquals(points[0][1], points[72][1], 0.0)
        val bearings = DoubleArray(72) { k -> bearing(lat, lon, points[k][1], points[k][0]) }
        assertTrue(angularDifference(bearings[0], 0.0) < 0.25)
        for (k in 0 until 71) {
            val step = (bearings[k + 1] - bearings[k] + 360.0) % 360.0
            assertTrue("bearing step $step at k=$k lat=$lat r=$radiusM", abs(step - 5.0) < 0.25)
        }
        for (k in 0 until 72) {
            val distance = haversine(lat, lon, points[k][1], points[k][0])
            assertTrue(abs(distance - radiusM) <= radiusM * 0.01)
        }
    }

    private fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dPhi = phi2 - phi1
        val dLambda = Math.toRadians(lon2 - lon1)
        val a = sin(dPhi / 2) * sin(dPhi / 2) + cos(phi1) * cos(phi2) * sin(dLambda / 2) * sin(dLambda / 2)
        return 2 * BtrxAccuracyRing.EARTH_RADIUS_M * asin(sqrt(a))
    }

    private fun bearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLambda = Math.toRadians(lon2 - lon1)
        val y = sin(dLambda) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    private fun angularDifference(a: Double, b: Double): Double {
        val d = abs(a - b) % 360.0
        return minOf(d, 360.0 - d)
    }
}
