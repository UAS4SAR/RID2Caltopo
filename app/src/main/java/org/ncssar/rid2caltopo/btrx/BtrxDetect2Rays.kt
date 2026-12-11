package org.ncssar.rid2caltopo.btrx

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * DETECT2 records become per-source ellipse rays. The pod sends port and starboard means
 * and no yaw; position and yaw come from the app pose ring filled where the layer calls pushPose.
 * One observation per source per DETECT2 window. A record that fails a gate is dropped with no log.
 */
class BtrxDetect2Rays {
    data class Pose(val hostUs: Long, val lat: Double?, val lon: Double?, val yawTrueDeg: Double?)

    data class Obs(
        val srcId: Int,
        val lat: Double,
        val lon: Double,
        val bearingDeg: Double,
        val sigmaDeg: Double,
        val windowEndMs: Long,
        val sampleHostUs: Long,
        val uncertaintyMs: Long,
    )

    private val lock = Any()
    private val ring = ArrayDeque<Pose>()
    private val seenWindow = HashSet<Long>()

    /** Host time of a pushPose, with whichever of position and yaw that call carried. */
    fun notePose(hostUs: Long, lat: Double?, lon: Double?, yawTrueDeg: Double?) {
        val hasPos = lat != null && lon != null && lat.isFinite() && lon.isFinite()
        val hasYaw = yawTrueDeg != null && yawTrueDeg.isFinite()
        if (!hasPos && !hasYaw) return
        synchronized(lock) {
            ring.addLast(Pose(hostUs, if (hasPos) lat else null, if (hasPos) lon else null, if (hasYaw) yawTrueDeg else null))
            val keep = hostUs - RING_US
            while (ring.isNotEmpty() && ring.first().hostUs < keep) ring.removeFirst()
        }
    }

    fun clearWindows() = synchronized(lock) { seenWindow.clear() }

    /**
     * One DETECT2 record. Null unless Scan is on, the header is not gated and the IMU is ok,
     * both patches have at least two hits, a pose exists near the sample, and the source is not
     * ignored, superseded, or own aircraft.
     *
     * [offsetSource] 3 is aircraft PPS, 2 is TIME_PONG, 1 is the arrival-minimum fallback, 0 is no offset yet.
     * [podOffsetUs] is host−pod, the same quantity as the engine's `off_us`.
     */
    fun observe(
        scan: Boolean,
        attitudeFlags: Int,
        rollX2: Int,
        arrivalHostUs: Long,
        ageMs: Int,
        spanDs: Int,
        rssiPort: Int,
        rssiStbd: Int,
        hitsPort: Int,
        hitsStbd: Int,
        windowEndMs: Long,
        srcId: Int,
        excluded: Boolean,
        offsetSource: Int = 0,
        podOffsetUs: Long = 0L,
        podOffsetErrMs: Int = 0,
    ): Obs? {
        if (!scan || srcId == 0 || excluded) return null
        if (attitudeFlags and ATT_GATED != 0) return null
        if (attitudeFlags and ATT_IMU_OK == 0) return null
        if (attitudeFlags and ATT_IMU_MISSING != 0) return null
        val saturated = rollX2 == 127 || rollX2 == -128
        val roll = rollX2 * 0.5f
        // |roll| past the engine's plausible/max (45°) is unknown roll: no correction, and the ray is kept.
        val rollForRay = if (saturated || kotlin.math.abs(roll) > BtrxRssiRay.ROLL_MAX_DEG) 0f else roll
        if (hitsPort < 2 || hitsStbd < 2) return null
        if (rssiPort == BtrxRssiRay.RSSI_NOT_HEARD || rssiStbd == BtrxRssiRay.RSSI_NOT_HEARD) return null
        val sampleUs = sampleHostUs(arrivalHostUs, ageMs, windowEndMs, offsetSource, podOffsetUs)
        val uncertainty = uncertaintyMs(offsetSource, podOffsetErrMs)
        val spanUs = spanDs.toLong() * 100_000L
        val gateUs = max(POSE_MATCH_MS, uncertainty) * 1_000L
        val uncUs = uncertainty * 1_000L
        val poses = synchronized(lock) {
            if (!seenWindow.add(windowKey(srcId, windowEndMs))) return null
            ring.toList()
        }
        if (poses.none { val dt = it.hostUs - sampleUs; dt >= -gateUs && dt <= gateUs }) return undo(srcId, windowEndMs)
        val window = poses.filter { it.hostUs in (sampleUs - spanUs)..sampleUs }
        val yaws = window.mapNotNull { it.yawTrueDeg }
        val positions = window.mapNotNull { p -> if (p.lat != null && p.lon != null) p.lat to p.lon else null }
        if (yaws.isEmpty() || positions.isEmpty()) return undo(srcId, windowEndMs)
        if (yawRangeDeg(yaws) > YAW_SWING_MAX_DEG) return undo(srcId, windowEndMs)
        val uncYaws = poses.mapNotNull { p ->
            if (p.hostUs in (sampleUs - uncUs)..(sampleUs + uncUs) && p.yawTrueDeg != null) p.hostUs to p.yawTrueDeg else null
        }
        val extra = extraSigmaDeg(uncYaws, uncertainty)
        if (extra > EXTRA_SIGMA_MAX_DEG) return undo(srcId, windowEndMs)
        val yaw = circularMean(yaws).toFloat()
        val lat = positions.sumOf { it.first } / positions.size
        val lon = positions.sumOf { it.second } / positions.size
        val geom = BtrxRssiRay.centreAndHalfWidth(
            rssiPort, rssiStbd, hitsPort, hitsStbd, yaw, rollForRay,
        ) ?: return undo(srcId, windowEndMs)
        return Obs(
            srcId = srcId,
            lat = lat,
            lon = lon,
            bearingDeg = geom.centreTrueDeg,
            sigmaDeg = BtrxRssiRay.detect2SigmaDeg(geom.halfWidthDeg) + extra,
            windowEndMs = windowEndMs,
            sampleHostUs = sampleUs,
            uncertaintyMs = uncertainty,
        )
    }

    private fun undo(srcId: Int, windowEndMs: Long): Obs? {
        synchronized(lock) { seenWindow.remove(windowKey(srcId, windowEndMs)) }
        return null
    }

    private fun windowKey(srcId: Int, windowEndMs: Long) = (srcId.toLong() shl 32) xor (windowEndMs and 0xFFFFFFFFL)

    companion object {
        /** No clock offset yet: median STEER delay 250 ms plus the 1.0 s DETECT2 wait. */
        const val DETECT2_FALLBACK_LATENCY_MS = 1_250L
        /** No clock offset yet. Covers the p90/max DETECT2 lag behind STEER. */
        const val DETECT2_FALLBACK_UNCERTAIN_MS = 4_500L
        /** TIME_PONG offset uncertainty floor (offsetSource 2). */
        const val TIME_PONG_UNCERTAIN_FLOOR_MS = 400L
        /** Arrival-minimum offset uncertainty floor (offsetSource 1). */
        const val ARRIVAL_MIN_UNCERTAIN_FLOOR_MS = 2_000L
        /** Aircraft PPS offset uncertainty floor (offsetSource 3). Phase is good to about ±1 ms. */
        const val PPS_UNCERTAIN_FLOOR_MS = 3L
        const val POSE_MATCH_MS = 2_000L
        const val YAW_SWING_MAX_DEG = 15.0
        const val EXTRA_SIGMA_MAX_DEG = 45.0
        const val ATT_GATED = 0x01
        const val ATT_IMU_OK = 0x02
        const val ATT_IMU_MISSING = 0x04
        private const val RING_US = 30_000_000L

        /**
         * Host time of the DETECT2 sample.
         * offsetSource 3 (aircraft PPS), 2 (TIME_PONG), and 1 (arrival minimum): window_end + pod offset − age.
         * Otherwise arrival − [DETECT2_FALLBACK_LATENCY_MS] − age.
         */
        fun sampleHostUs(arrivalHostUs: Long, ageMs: Int, windowEndMs: Long, offsetSource: Int, podOffsetUs: Long): Long =
            when (offsetSource) {
                1, 2, 3 -> windowEndMs * 1_000L + podOffsetUs - ageMs.toLong() * 1_000L
                else -> arrivalHostUs - DETECT2_FALLBACK_LATENCY_MS * 1_000L - ageMs.toLong() * 1_000L
            }

        /** Time uncertainty of [sampleHostUs], milliseconds. */
        fun uncertaintyMs(offsetSource: Int, podOffsetErrMs: Int): Long = when (offsetSource) {
            3 -> max(podOffsetErrMs.toLong(), PPS_UNCERTAIN_FLOOR_MS)
            2 -> max(podOffsetErrMs.toLong(), TIME_PONG_UNCERTAIN_FLOOR_MS)
            1 -> max(podOffsetErrMs.toLong(), ARRIVAL_MIN_UNCERTAIN_FLOOR_MS)
            else -> DETECT2_FALLBACK_UNCERTAIN_MS
        }

        /**
         * Extra bearing sigma from yaw over the uncertainty interval.
         * max(yaw span / 2, yaw rate × uncertainty seconds). Above [EXTRA_SIGMA_MAX_DEG] the ray is dropped.
         */
        fun extraSigmaDeg(yaws: List<Pair<Long, Double>>, uncertaintyMs: Long): Double {
            if (yaws.isEmpty()) return 0.0
            val span = yawRangeDeg(yaws.map { it.second })
            return max(span / 2.0, yawRateDegPerS(yaws) * (uncertaintyMs / 1_000.0))
        }

        /** Absolute heading change per second across [yaws], unwrapped sample to sample. */
        fun yawRateDegPerS(yaws: List<Pair<Long, Double>>): Double {
            if (yaws.size < 2) return 0.0
            val sorted = yaws.sortedBy { it.first }
            var turned = 0.0
            for (i in 1 until sorted.size) turned += kotlin.math.abs(signedDelta(sorted[i].second, sorted[i - 1].second))
            val dtS = (sorted.last().first - sorted.first().first) / 1_000_000.0
            if (dtS <= 0.0) return 0.0
            return turned / dtS
        }

        private fun signedDelta(to: Double, from: Double): Double {
            var d = (to - from) % 360.0
            if (d > 180.0) d -= 360.0
            if (d < -180.0) d += 360.0
            return d
        }

        fun yawRangeDeg(degs: List<Double>): Double {
            if (degs.size < 2) return 0.0
            val a = degs.map { wrap360(it) }.sorted()
            var maxGap = a.first() + 360.0 - a.last()
            for (i in 1 until a.size) maxGap = max(maxGap, a[i] - a[i - 1])
            return 360.0 - maxGap
        }

        fun circularMean(degs: List<Double>): Double {
            var s = 0.0
            var c = 0.0
            for (d in degs) {
                val r = Math.toRadians(d)
                s += sin(r)
                c += cos(r)
            }
            return wrap360(Math.toDegrees(atan2(s, c)))
        }

        private fun wrap360(d: Double): Double {
            var r = d % 360.0
            if (r < 0) r += 360.0
            return r
        }
    }
}
