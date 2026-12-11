package org.ncssar.rid2caltopo.btrx

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SPEC-471: BBDRAW, BBELL, and the BBv1 P position line never carry a coordinate. */
class BtrxRc471Test {
    @Test fun drawEllipseAndPoseLinesOmitCoordinates() {
        val lat = 39.153069
        val lon = -121.131366
        val src = BtrxBearingSource(
            index = 0, key = 1L, shortId = "S", provisional = false, devClass = 0, rgb = 0, flags = 0,
            firstHeardUs = 0L, lastHeardUs = 0L, reportsIn = 1, reportsUsed = 1, reportsInWindow = 1,
            peakAlpha = 1f, estimate = null,
            latestRay = BtrxBearingRay(lat, lon, 10f, 12f, 80f, null, 5_000_000L),
            srcId = 7,
        )
        val draw = BtrxBearingDrawLog.line(src, "Phone", false, 90.0, false, 0L)
        BtrxRc35.EllipseBook.clear()
        val bell = BtrxRc35.EllipseBook.bell(7, 3, 22.4, 14.6, 9.2, "est", 0L, lat, lon)
        val pose = BtrxPoseTrace.position(1_700_000_000_000_000L, BtrxBearingNative.POSE_POSITION, lat, lon, 42.5f)
        BtrxRc35.EllipseBook.clear()
        val literals = listOf("39.153069", "-121.131366", "121.131366", "39.1530690")
        for (line in listOf(draw, bell, pose)) {
            assertNull(coordinateLeak(line!!, literals))
        }
        assertTrue(draw.contains("apex=<redacted>"))
        assertTrue(draw.contains("ray=10.0/12.0/80/0/-"))
        assertTrue(draw.contains("rayt=5000000"))
        assertTrue(bell!!.contains("ctr=<redacted>"))
        assertTrue(bell.contains("maj2s=15"))
        assertFalse(bell.contains("39.15"))
        val fields = pose.split(' ')
        assertEquals(listOf("BBv1", "P", "1700000000000000", "1", "<redacted>", "<redacted>", "42.5", "0", "0", "0"), fields)
    }

    private fun coordinateLeak(line: String, literals: List<String>): String? {
        for (lit in literals) if (line.contains(lit)) return lit
        val frac = Regex("""[-+]?\d+\.\d{4,}""")
        for (m in frac.findAll(line)) {
            val v = m.value.toDouble()
            if (abs(v) <= 180.0) return m.value
        }
        return null
    }
}
