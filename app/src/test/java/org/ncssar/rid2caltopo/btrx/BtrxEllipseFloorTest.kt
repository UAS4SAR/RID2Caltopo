package org.ncssar.rid2caltopo.btrx

import kotlin.math.tan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** SPEC-465 heading-error floor. 8° is assumed, not measured. */
class BtrxEllipseFloorTest {
    @Test fun range100MetresIsTheHeadingFloor() {
        val floor = BtrxEllipseFloor.floorM(100.0)
        assertEquals(100.0 * tan(Math.toRadians(BtrxEllipseFloor.HEADING_SIGMA_DEG)), floor, 1e-9)
        val (major, minor) = BtrxEllipseFloor.floored2s(1.0, 0.5, 100.0)
        assertEquals(floor, major, 1e-6)
        assertEquals(floor, minor, 1e-6)
        assertTrue(major >= minor)
        val (major1s, minor1s) = BtrxEllipseFloor.floored1s(0.5, 0.25, 100.0)
        assertEquals(floor / 2.0, major1s, 1e-6)
        assertEquals(floor / 2.0, minor1s, 1e-6)
        val (apexLat, apexLon) = BtrxRc35.destination(39.15, -121.13, 0.0, 100.0)
        assertEquals(100.0, BtrxEllipseFloor.rangeM(apexLat, apexLon, 39.15, -121.13)!!, 0.05)
    }

    @Test fun unknownRangeAppliesNoFloor() {
        val axes = listOf(
            BtrxEllipseFloor.floored2s(30.0, 12.0, null),
            BtrxEllipseFloor.floored2s(30.0, 12.0, Double.NaN),
            BtrxEllipseFloor.floored2s(30.0, 12.0, Double.POSITIVE_INFINITY),
            BtrxEllipseFloor.floored2s(30.0, 12.0, Double.NEGATIVE_INFINITY),
        )
        for ((major, minor) in axes) {
            assertEquals(30.0, major, 0.0)
            assertEquals(12.0, minor, 0.0)
        }
        assertNull(BtrxEllipseFloor.rangeM(Double.NaN, -121.0, 39.0, -121.0))
        val (major1s, minor1s) = BtrxEllipseFloor.floored1s(15.0, 6.0, null)
        assertEquals(15.0, major1s, 0.0)
        assertEquals(6.0, minor1s, 0.0)
    }

    @Test fun majorStaysAtLeastTheMinor() {
        val floor = BtrxEllipseFloor.floorM(100.0)
        val above = BtrxEllipseFloor.floored2s(floor + 20.0, floor / 2.0, 100.0)
        assertEquals(floor + 20.0, above.first, 1e-6)
        assertEquals(floor, above.second, 1e-6)
        assertTrue(above.first >= above.second)
        val raised = BtrxEllipseFloor.floored2s(1.0, 50.0, 100.0)
        assertTrue(raised.first >= raised.second)
        assertTrue(raised.first >= floor)
        assertTrue(raised.second >= floor)
    }
}
