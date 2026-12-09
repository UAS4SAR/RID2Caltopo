package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** SPEC-465 focused-row fix quality. Unknown inputs print an em dash, never a default. */
class BtrxFixQualityTest {
    @Test fun thresholdsAtEachBoundary() {
        assertEquals(
            "Good",
            BtrxFixQuality.grade(
                BtrxFixQuality.EFF_GOOD,
                BtrxFixQuality.SPREAD_GOOD_DEG,
                BtrxFixQuality.GATED_GOOD,
                BtrxFixQuality.HEADING_GOOD_S,
            ),
        )
        assertEquals(
            "Fair",
            BtrxFixQuality.grade(
                BtrxFixQuality.EFF_FAIR,
                BtrxFixQuality.SPREAD_FAIR_DEG,
                BtrxFixQuality.GATED_FAIR,
                BtrxFixQuality.HEADING_FAIR_S,
            ),
        )
        assertEquals("Poor", BtrxFixQuality.grade(BtrxFixQuality.EFF_FAIR - 0.1, 60.0, 0.0, 0.0))
        assertEquals("Fair", BtrxFixQuality.grade(BtrxFixQuality.EFF_GOOD - 0.1, 60.0, 0.0, 0.0))
        assertEquals("Poor", BtrxFixQuality.grade(30.0, BtrxFixQuality.SPREAD_FAIR_DEG - 0.1, 0.0, 0.0))
        assertEquals("Fair", BtrxFixQuality.grade(30.0, BtrxFixQuality.SPREAD_GOOD_DEG - 0.1, 0.0, 0.0))
        assertEquals("Poor", BtrxFixQuality.grade(30.0, 60.0, BtrxFixQuality.GATED_FAIR + 0.01, 0.0))
        assertEquals("Fair", BtrxFixQuality.grade(30.0, 60.0, BtrxFixQuality.GATED_GOOD + 0.01, 0.0))
        assertEquals("Poor", BtrxFixQuality.grade(30.0, 60.0, 0.0, BtrxFixQuality.HEADING_FAIR_S + 0.1))
        assertEquals("Fair", BtrxFixQuality.grade(30.0, 60.0, 0.0, BtrxFixQuality.HEADING_GOOD_S + 0.1))
    }

    @Test fun overallIsWorstOfKnownGradesAndNeedsThree() {
        assertEquals("Poor", BtrxFixQuality.grade(40.0, 70.0, 0.6, 0.2))
        assertEquals("Fair", BtrxFixQuality.grade(12.0, 70.0, 0.1, null))
        assertEquals("—", BtrxFixQuality.grade(40.0, 70.0, null, null))
        assertEquals("—", BtrxFixQuality.grade(null, null, null, null))
        assertEquals("—", BtrxFixQuality.grade(Double.NaN, Double.POSITIVE_INFINITY, 0.0, null))
        assertEquals("Good", BtrxFixQuality.grade(30.0, 60.0, 0.0, Double.NaN))
    }

    @Test fun textPrintsDashForUnknownAndStaleForOldVideoHeading() {
        assertEquals(
            "— · — rays, —° spread, ±— m, —",
            BtrxFixQuality.line(null, null, null, null, null, null, null),
        )
        assertEquals(
            "Good · 12 rays, 70° spread, ±40 m, video heading",
            BtrxFixQuality.line(32.0, 70.0, 0.1, 0.4, 12, 40.2, BtrxFixQuality.HEADING_VIDEO),
        )
        assertEquals(
            "Good · 12 rays, 70° spread, ±40 m, video heading",
            BtrxFixQuality.line(32.0, 70.0, 0.1, 0.4, 12, 40.2, BtrxRc35.SRC_DJI),
        )
        assertEquals(
            "Poor · 12 rays, 70° spread, ±40 m, video heading (stale)",
            BtrxFixQuality.line(32.0, 70.0, 0.0, BtrxFixQuality.HEADING_FAIR_S + 0.1, 12, 40.0, "video"),
        )
        assertEquals(
            "Fair · 12 rays, 70° spread, ±40 m, video heading",
            BtrxFixQuality.line(32.0, 70.0, 0.0, BtrxFixQuality.HEADING_FAIR_S, 12, 40.0, "video"),
        )
        assertEquals(
            "Fair · 4 rays, 60° spread, ±— m, —",
            BtrxFixQuality.line(30.0, 59.6, 0.0, 0.2, 4, null, BtrxRc35.SRC_POD),
        )
        assertEquals(
            "Good · 0 rays, 60° spread, ±10 m, —",
            BtrxFixQuality.line(30.0, 60.0, 0.0, null, 0, 10.4, "video"),
        )
    }

    @Test fun gatedFractionSpreadAndFlooredSemiMajor() {
        assertNull(BtrxFixQuality.gatedFraction(reportsUsed = 3, reportsIn = 0))
        assertEquals(0.25, BtrxFixQuality.gatedFraction(75, 100)!!, 0.0)
        assertEquals(0.0, BtrxFixQuality.gatedFraction(10, 10)!!, 0.0)
        assertEquals(1.0, BtrxFixQuality.gatedFraction(0, 4)!!, 0.0)
        assertNull(BtrxFixQuality.spreadDeg(emptyList()))
        val rays = listOf(
            BtrxRc35.RayObs(0.0, 0.0, 10.0, 0L),
            BtrxRc35.RayObs(0.0, 0.0, 80.0, 1L),
        )
        assertEquals(BtrxRc35.bearingSpreadDeg(rays), BtrxFixQuality.spreadDeg(rays)!!, 0.0)
        assertNull(BtrxFixQuality.pm2sM(null))
        val estimate = BtrxBearingEstimate(1.0, 2.0, 15f, 4f, 0f, false, 0.0, 0.0, 0f)
        assertEquals(estimate.plusMinus2sM.toDouble(), BtrxFixQuality.pm2sM(estimate)!!, 0.0)
    }
}
