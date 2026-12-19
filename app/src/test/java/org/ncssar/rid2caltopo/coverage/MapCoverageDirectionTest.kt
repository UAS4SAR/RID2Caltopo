package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.*
import org.junit.Test

class MapCoverageDirectionTest {
    private fun mask(vararg headings: Double): Int =
        headings.fold(0) { m, h -> m or (1 shl MapCoverageCell.sectorForHeading(h)) }

    private fun az(vararg headings: Double) = MapCoverageDirection.singleDirectionAzimuthDeg(mask(*headings))

    @Test fun singleSectorPointsToSectorMidpoint() {
        assertEquals(11.25, az(0.0)!!, 1e-9)        // North sector
        assertEquals(101.25, az(90.0)!!, 1e-9)      // East sector
        assertEquals(191.25, az(180.0)!!, 1e-9)     // South sector
        assertEquals(281.25, az(270.0)!!, 1e-9)     // West sector
        // Bucket convention: sector i = [i*22.5, (i+1)*22.5)
        assertEquals(0, MapCoverageCell.sectorForHeading(22.4))
        assertEquals(1, MapCoverageCell.sectorForHeading(22.5))
        assertEquals(15, MapCoverageCell.sectorForHeading(-1.0))
    }

    @Test fun wraparoundAcrossNorthAveragesNearNorth() {
        val a = az(350.0, 10.0)!!   // sectors 15 and 0
        assertTrue("azimuth $a", a < 1e-6 || a > 360 - 1e-6)
        val b = az(340.0, 5.0, 20.0)!!
        assertTrue("azimuth $b", b < 15 || b > 345)
    }

    @Test fun emptyMaskIsNull() {
        assertNull(MapCoverageDirection.singleDirectionAzimuthDeg(0))
    }

    @Test fun bidirectionalMaskIsNull() {
        assertNull(az(0.0, 180.0))
        assertNull(az(10.0, 150.0))      // sectors 0 and 6: 135 deg
        assertNotNull(az(0.0, 90.0))     // 90 deg apart: still single direction
        assertNotNull(az(0.0, 120.0))
    }
}
