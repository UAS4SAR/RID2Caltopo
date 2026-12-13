package org.ncssar.rid2caltopo.btrx

import org.json.JSONObject
import org.junit.Assert.assertEquals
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

    @Test fun titleRoundsFeet() {
        assertEquals("50ft", BtrxAccuracyRing.title(15.24))
        assertEquals("164ft", BtrxAccuracyRing.title(50.0))
        assertEquals("50ft", BtrxAccuracyRing.titleIfKnown(15.24))
    }

    @Test fun unknownSigmaSkipsAndHasNoTitle() {
        for (value in doubleArrayOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -1.0, -0.01)) {
            assertFalse(BtrxAccuracyRing.known(value))
            assertNull(BtrxAccuracyRing.titleIfKnown(value))
            assertFalse(BtrxAccuracyRing.shouldQueue(value, publish = true))
        }
        assertFalse(BtrxAccuracyRing.known(Float.NaN))
        assertFalse(BtrxAccuracyRing.known(Float.POSITIVE_INFINITY))
        assertFalse(BtrxAccuracyRing.known(-1f))
        assertFalse(BtrxAccuracyRing.shouldQueue(15.24, publish = false))
        assertTrue(BtrxAccuracyRing.shouldQueue(15.24, publish = true))
    }

    @Test fun ringIdIsDeterministicAndNotTheClueId() {
        val clueId = "11111111-1111-1111-1111-111111111111"
        val ring = BtrxAccuracyRing.ringId(clueId)
        assertEquals(ring, BtrxAccuracyRing.ringId(clueId))
        assertNotEquals(clueId, ring)
        assertNotEquals(ring, BtrxAccuracyRing.ringId("22222222-2222-2222-2222-222222222222"))
    }

    @Test fun featureIsASeparateClosedShape() {
        val feature = BtrxAccuracyRing.feature("ring-1", 40.0, -105.0, 50.0)
        assertEquals("Feature", feature.getString("type"))
        assertFalse(feature.has("folderId"))
        val properties = feature.getJSONObject("properties")
        assertEquals("Shape", properties.getString("class"))
        assertEquals("164ft", properties.getString("title"))
        assertEquals("#000000", properties.getString("stroke"))
        assertEquals(2, properties.getInt("stroke-width"))
        assertEquals(1, properties.getInt("stroke-opacity"))
        assertFalse(properties.has("folderId"))
        val coordinates = feature.getJSONObject("geometry").getJSONArray("coordinates")
        assertEquals(73, coordinates.length())
        val first = coordinates.getJSONArray(0)
        val last = coordinates.getJSONArray(72)
        assertEquals(2, first.length())
        assertEquals(first.getDouble(0), last.getDouble(0), 0.0)
        assertEquals(first.getDouble(1), last.getDouble(1), 0.0)
        val roundTrip = BtrxAccuracyRing.Request.fromJson(JSONObject(BtrxAccuracyRing.Request.pending("c", 1.0, 2.0, 15.24).toJson().toString()))
        assertEquals("50ft", roundTrip?.title)
        assertEquals(BtrxAccuracyRing.PENDING, roundTrip?.state)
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
