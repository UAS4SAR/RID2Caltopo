package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** RC-36c: DETECT2 sample time, pose gate, STEER extras keyed by src_id, mute cap hex. */
class BtrxRc36cTest {
    @Test fun muteCapHex() {
        // 32 mutes at build_hash >= 0x0110, 8 below and when unknown
        assertEquals(32, BtrxPodMuteSync.limitForBuild(BtrxPodMuteSync.MUTE32_FIRST_BUILD /* 0x0110 */))
        assertEquals(32, BtrxPodMuteSync.limitForBuild(0x0110))
        assertEquals(8, BtrxPodMuteSync.limitForBuild(0x010F))
        assertEquals(8, BtrxPodMuteSync.limitForBuild(null))
        assertTrue(0x0110 >= BtrxPodMuteSync.MUTE32_FIRST_BUILD /* 0x0110 */)
    }

    @Test fun timePongSampleIsWindowEndPlusOffsetNotArrival() {
        val windowEndMs = 1_000_000L
        val age = 100
        val podOffsetUs = 12_000L * 1_000L
        val sample = windowEndMs * 1_000L + podOffsetUs - age * 1_000L
        val arrival = sample + 4_000_000L
        val fallback = arrival - BtrxDetect2Rays.DETECT2_FALLBACK_LATENCY_MS * 1_000L - age * 1_000L
        assertTrue(fallback != sample)
        val rays = BtrxDetect2Rays()
        rays.notePose(sample, 39.15, -121.13, 90.0)
        rays.notePose(fallback, 39.16, -121.14, 200.0)
        val obs = rays.observe(
            true, BtrxDetect2Rays.ATT_IMU_OK, 0, arrival, age, 10, -40, -40, 4, 4, windowEndMs, 9, false,
            offsetSource = 2, podOffsetUs = podOffsetUs, podOffsetErrMs = 200,
        )
        assertNotNull(obs)
        assertEquals(sample, obs!!.sampleHostUs)
        assertEquals(400L, obs.uncertaintyMs)
        val missed = BtrxDetect2Rays()
        missed.notePose(fallback, 39.15, -121.13, 200.0)
        assertNull(missed.observe(
            true, BtrxDetect2Rays.ATT_IMU_OK, 0, arrival, age, 10, -40, -40, 4, 4, windowEndMs, 9, false,
            offsetSource = 2, podOffsetUs = podOffsetUs, podOffsetErrMs = 200,
        ))
        val wideErr = BtrxDetect2Rays()
        wideErr.notePose(sample, 39.15, -121.13, 90.0)
        val wide = wideErr.observe(
            true, BtrxDetect2Rays.ATT_IMU_OK, 0, arrival, age, 10, -40, -40, 4, 4, windowEndMs + 1, 9, false,
            offsetSource = 2, podOffsetUs = podOffsetUs, podOffsetErrMs = 900,
        )
        assertEquals(900L, wide!!.uncertaintyMs)
        assertEquals(windowEndMs * 1_000L + podOffsetUs - age * 1_000L + 1_000L, wide.sampleHostUs)
    }

    @Test fun ppsSourceUsesPodOffsetWithThreeMillisecondFloor() {
        val windowEndMs = 1_000_000L
        val age = 100
        val podOffsetUs = 12_000L * 1_000L
        val arrival = 90_000_000L
        val pps = BtrxDetect2Rays.sampleHostUs(arrival, age, windowEndMs, 3, podOffsetUs)
        val pong = BtrxDetect2Rays.sampleHostUs(arrival, age, windowEndMs, 2, podOffsetUs)
        assertEquals(windowEndMs * 1_000L + podOffsetUs - age * 1_000L, pps)
        assertEquals(pong, pps)
        assertEquals(BtrxDetect2Rays.PPS_UNCERTAIN_FLOOR_MS, BtrxDetect2Rays.uncertaintyMs(3, 1))
        assertEquals(12L, BtrxDetect2Rays.uncertaintyMs(3, 12))
    }

    @Test fun arrivalMinimumUsesTheSameSampleTime() {
        val windowEndMs = 2_000_000L
        val age = 40
        val podOffsetUs = -3_500L * 1_000L
        val sample = windowEndMs * 1_000L + podOffsetUs - age * 1_000L
        val arrival = sample + 4_000_000L
        val rays = BtrxDetect2Rays()
        rays.notePose(sample, 39.15, -121.13, 45.0)
        val tight = rays.observe(
            true, BtrxDetect2Rays.ATT_IMU_OK, 0, arrival, age, 10, -40, -42, 4, 4, windowEndMs, 3, false,
            offsetSource = 1, podOffsetUs = podOffsetUs, podOffsetErrMs = 100,
        )
        assertEquals(sample, tight!!.sampleHostUs)
        assertEquals(BtrxDetect2Rays.ARRIVAL_MIN_UNCERTAIN_FLOOR_MS, tight.uncertaintyMs)
        val loose = BtrxDetect2Rays()
        loose.notePose(sample, 39.15, -121.13, 45.0)
        val wide = loose.observe(
            true, BtrxDetect2Rays.ATT_IMU_OK, 0, arrival, age, 10, -40, -42, 4, 4, windowEndMs, 4, false,
            offsetSource = 1, podOffsetUs = podOffsetUs, podOffsetErrMs = 2_500,
        )
        assertEquals(2_500L, wide!!.uncertaintyMs)
    }

    @Test fun noOffsetSampleIsArrivalMinus1250MinusAge() {
        val arrival = 20_000_000L
        val age = 80
        val sample = arrival - 1_250L * 1_000L - age * 1_000L
        val rays = BtrxDetect2Rays()
        rays.notePose(sample, 39.15, -121.13, 90.0)
        val obs = rays.observe(
            true, BtrxDetect2Rays.ATT_IMU_OK, 0, arrival, age, 10, -40, -40, 4, 4, 9_000L, 9, false,
            offsetSource = 0,
        )
        assertNotNull(obs)
        assertEquals(sample, obs!!.sampleHostUs)
        assertEquals(BtrxDetect2Rays.DETECT2_FALLBACK_UNCERTAIN_MS, obs.uncertaintyMs)
        assertTrue(obs.sigmaDeg >= BtrxRc35.DETECT2_SIGMA_MIN_DEG)
    }

    @Test fun fourSecondLagWithoutOffsetSkipsATurningHeadingAndKeepsASteadyOne() {
        val arrival = 30_000_000L
        val age = 50
        val sample = arrival - BtrxDetect2Rays.DETECT2_FALLBACK_LATENCY_MS * 1_000L - age * 1_000L
        val half = BtrxDetect2Rays.DETECT2_FALLBACK_UNCERTAIN_MS * 1_000L
        val turning = BtrxDetect2Rays()
        turning.notePose(sample - half, null, null, 0.0)
        turning.notePose(sample, 39.15, -121.13, 135.0)
        turning.notePose(sample + half, null, null, 270.0)
        assertNull(turning.observe(
            true, BtrxDetect2Rays.ATT_IMU_OK, 0, arrival, age, 10, -40, -40, 4, 4, 1L, 9, false,
        ))
        val steady = BtrxDetect2Rays()
        steady.notePose(sample - half, null, null, 80.0)
        steady.notePose(sample, 39.15, -121.13, 90.0)
        steady.notePose(sample + half, null, null, 90.0)
        val kept = steady.observe(
            true, BtrxDetect2Rays.ATT_IMU_OK, 0, arrival, age, 10, -40, -40, 4, 4, 2L, 9, false,
        )
        assertNotNull(kept)
        val geom = BtrxRssiRay.centreAndHalfWidth(-40, -40, 4, 4, 90f, 0f)
        assertNotNull(geom)
        val floor = BtrxRssiRay.detect2SigmaDeg(geom!!.halfWidthDeg)
        assertEquals(floor + 5.0, kept!!.sigmaDeg, 0.05)
        assertTrue(kept.sigmaDeg > floor)
        val flat = BtrxDetect2Rays()
        flat.notePose(sample - half, null, null, 90.0)
        flat.notePose(sample, 39.15, -121.13, 90.0)
        flat.notePose(sample + half, null, null, 90.0)
        val still = flat.observe(
            true, BtrxDetect2Rays.ATT_IMU_OK, 0, arrival, age, 10, -40, -40, 4, 4, 3L, 8, false,
        )
        assertNotNull(still)
        assertEquals(floor, still!!.sigmaDeg, 0.05)
        assertTrue(still.sigmaDeg >= 25.0)
    }

    @Test fun fifteenDegreeSpanGateStillDropsASlewOnATightClock() {
        val windowEndMs = 50_000L
        val age = 20
        val podOffsetUs = 6_000L * 1_000L
        val sample = windowEndMs * 1_000L + podOffsetUs - age * 1_000L
        val arrival = sample + 300_000L
        val rays = BtrxDetect2Rays()
        rays.notePose(sample - 300_000L, 39.15, -121.13, 0.0)
        rays.notePose(sample, 39.15, -121.13, 20.0)
        assertNull(rays.observe(
            true, BtrxDetect2Rays.ATT_IMU_OK, 0, arrival, age, 10, -40, -40, 4, 4, windowEndMs, 9, false,
            offsetSource = 2, podOffsetUs = podOffsetUs, podOffsetErrMs = 200,
        ))
    }

    @Test fun steerExtraAndDetect2ShareOneEllipseBook() {
        val mac = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55, 0x66)
        val addrType = 1
        val src = BtrxDetect2Fields.podSrcId(mac, addrType)
        val zeroMac = BtrxDetect2Fields.podSrcId(ByteArray(6), 0)
        assertNotEquals(0, src)
        assertNotEquals(zeroMac, src)
        BtrxRc35.EllipseBook.clear()
        val steer = listOf(0.0 to 0L, 80.0 to 1_000L)
        for ((bearing, t) in steer) {
            val ray = rayAt(bearing, 100.0, t, detect2 = false, sigma = BtrxRc35.STEER_RAY_SIGMA_DEG)
            BtrxRc35.EllipseBook.addSteerExtra(src, ray.lat, ray.lon, ray.bearingDeg, ray.tMs, ray.sigmaDeg)
        }
        val detect2 = listOf(40.0 to 2_000L, 130.0 to 3_000L)
        for ((bearing, t) in detect2) {
            val ray = rayAt(bearing, 110.0, t, detect2 = true, sigma = 25.0)
            BtrxRc35.EllipseBook.add(src, ray.lat, ray.lon, ray.bearingDeg, ray.tMs, ray.sigmaDeg, detect2 = true)
        }
        val book = BtrxRc35.EllipseBook.rays(src)
        assertEquals(4, book.size)
        assertEquals(2, book.count { it.detect2 })
        assertEquals(2, book.count { !it.detect2 })
        assertTrue(BtrxRc35.EllipseBook.rays(zeroMac).isEmpty())
        assertNull(BtrxRc35.provisionalEllipse(book.filter { !it.detect2 }, 3_000L, false, 1, listOf("s")))
        assertNull(BtrxRc35.provisionalEllipse(book.filter { it.detect2 }, 3_000L, false, 1, listOf("d")))
        val ellipse = BtrxRc35.provisionalEllipse(book, 3_000L, false, 1, listOf("joined"))
        assertNotNull(ellipse)
        assertTrue(ellipse!!.provisional)
        BtrxRc35.EllipseBook.noteDetect2Uncertainty(src, 400)
        val line = BtrxRc35.EllipseBook.bell(src, book.size, 40.0, 100.0, 40.0, "prov", 0L, 39.15, -121.13)
        assertNotNull(line)
        assertTrue(line!!.contains(" d2=2 ctr=39.150000 -121.130000 unc_ms=400"))
        assertTrue(line.startsWith("BBELL src=$src rays=4 "))
    }

    private fun rayAt(bearingFromTargetDeg: Double, distM: Double, tMs: Long, detect2: Boolean, sigma: Double): BtrxRc35.RayObs {
        val (lat, lon) = BtrxRc35.destination(39.15, -121.13, bearingFromTargetDeg, distM)
        return BtrxRc35.RayObs(lat, lon, (bearingFromTargetDeg + 180.0) % 360.0, tMs, sigma, detect2)
    }
}
