package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BtrxDisplaySmootherTest {
    private val lat0 = 39.0
    private val lon0 = -121.0
    private fun north(m: Double) = lat0 + m / 111_320.0
    private fun dist(p: BtrxDisplaySmoother.Point, lat: Double, lon: Double = lon0) =
        BtrxDisplaySmoother.distanceM(p.lat, p.lon, lat, lon)

    @Test
    fun firstFixSnapsAndDeadbandHoldsStill() {
        val s = BtrxDisplaySmoother()
        val first = s.position(1L, lat0, lon0, 1L)
        assertEquals(lat0, first.lat, 0.0)
        val jitter = s.position(1L, north(2.0), lon0, 2L)
        assertEquals(lat0, jitter.lat, 1e-12)
        val edge = s.position(1L, north(2.5), lon0, 3L)
        assertEquals(lat0, edge.lat, 1e-12)
    }

    @Test
    fun beyondDeadbandEasesAndGlidesTowardTarget() {
        val s = BtrxDisplaySmoother()
        s.position(1L, lat0, lon0, 1L)
        val target = north(10.0)
        val a = s.position(1L, target, lon0, 2L)
        assertEquals(3.5, dist(a, lat0), 0.05)          // 35% of 10 m
        val b = s.position(1L, target, lon0, 3L)
        assertTrue(b.lat > a.lat && b.lat < target)
        var last = b
        for (i in 4..40) last = s.position(1L, target, lon0, i.toLong())
        assertTrue(dist(last, target) <= BtrxDisplaySmoother.DEADBAND_M)
    }

    @Test
    fun stepIsCappedAndLargeJumpSnaps() {
        val s = BtrxDisplaySmoother()
        s.position(1L, lat0, lon0, 1L)
        val capped = s.position(1L, north(200.0), lon0, 2L)
        assertEquals(BtrxDisplaySmoother.MAX_STEP_M, dist(capped, lat0), 0.05)
        val snapped = s.position(1L, north(900.0), lon0, 3L)
        assertEquals(north(900.0), snapped.lat, 1e-12)
    }

    @Test
    fun redrawOfSameSnapshotDoesNotAdvance() {
        val s = BtrxDisplaySmoother()
        s.position(1L, lat0, lon0, 10L)
        val a = s.position(1L, north(10.0), lon0, 11L)
        val again = s.position(1L, north(10.0), lon0, 11L)
        assertEquals(a.lat, again.lat, 0.0)
    }

    @Test
    fun retainDropsGoneSources() {
        val s = BtrxDisplaySmoother()
        s.position(1L, lat0, lon0, 1L)
        s.position(2L, lat0, lon0, 1L)
        s.position(3L, lat0, lon0, 1L)
        s.retain(setOf(2L))
        assertEquals(1, s.size)
        // A dropped source starts again at its next fix.
        val back = s.position(1L, north(10.0), lon0, 2L)
        assertEquals(north(10.0), back.lat, 1e-12)
    }
}
