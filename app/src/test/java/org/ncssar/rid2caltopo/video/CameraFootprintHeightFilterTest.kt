package org.ncssar.rid2caltopo.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 490: the footprint height holds through a stale gap and converges gradually. */
class CameraFootprintHeightFilterTest {
    private fun dem(h: Double) = CameraFootprintHeightChoice.Ready(1.0, 2.0, h, CameraFootprintHeightSource.DEM_AGL)
    private fun ato(h: Double) = CameraFootprintHeightChoice.Ready(3.0, 4.0, h, CameraFootprintHeightSource.ATO_FALLBACK)
    private fun h(c: CameraFootprintHeightChoice) = (c as CameraFootprintHeightChoice.Ready).heightMeters
    private fun src(c: CameraFootprintHeightChoice) = (c as CameraFootprintHeightChoice.Ready).source

    @Test fun holdsTheLastDemHeightThroughAStaleGapOfThreeSecondsOrLess() {
        val f = CameraFootprintHeightFilter()
        assertEquals(40.0, h(f.apply(0, dem(40.0), false)), 1e-9)
        // DEM stale or pending: selection would fall back to ATO, 5 m different.
        val held = f.apply(2_000, ato(45.0), false)
        assertEquals(CameraFootprintHeightSource.DEM_AGL, src(held))
        assertEquals(40.0, h(held), 1e-9)
        assertEquals(40.0, h(f.apply(3_000, ato(45.0), false)), 1e-9)
        // Past 3 s the fallback is allowed.
        val late = f.apply(3_001, ato(45.0), false)
        assertEquals(CameraFootprintHeightSource.ATO_FALLBACK, src(late))
        assertEquals(45.0, h(late), 1e-9)
    }

    @Test fun doesNotHoldWhenPositionIsStaleOrDemIsNonPositive() {
        val f = CameraFootprintHeightFilter()
        f.apply(0, dem(40.0), false)
        assertEquals(CameraFootprintHeightChoice.Unavailable, f.apply(500, CameraFootprintHeightChoice.Unavailable, true))
        f.apply(1_000, dem(40.0), false)
        val np = CameraFootprintHeightChoice.NonPositive(-2.0, CameraFootprintHeightSource.DEM_AGL)
        assertEquals(np, f.apply(1_500, np, false))
    }

    @Test fun smoothingConvergesWithinAFewSeconds() {
        val f = CameraFootprintHeightFilter()
        f.apply(0, dem(40.0), false)
        // A real 5 m change: the first step is small, and it converges within about 6 s (tau 2 s).
        val first = h(f.apply(100, dem(45.0), false))
        assertTrue(first > 40.0 && first < 41.0)
        var last = first
        var t = 100L
        while (t < 6_000) {
            t += 100
            val v = h(f.apply(t, dem(45.0), false))
            assertTrue(v >= last)
            last = v
        }
        assertEquals(45.0, last, 0.3)
    }

    @Test fun transitionLogIgnoresHeightChangesButLogsSourceChanges() {
        val lines = mutableListOf<String>()
        val log = CameraFootprintTransitionLog { lines += it }
        log.note("A5", true, null, 25.0, "dem_agl", null)
        log.note("A5", true, null, 25.4, "dem_agl", null)
        assertEquals(1, lines.size)
        log.note("A5", true, null, 30.0, "ato_fallback", null)
        assertEquals(2, lines.size)
    }
}
