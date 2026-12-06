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
     * both patches have at least two hits, a pose
     * exists, and the source is not ignored, superseded, or own aircraft.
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
        val sampleUs = arrivalHostUs - DETECT2_LATENCY_MS * 1_000L - ageMs.toLong() * 1_000L
        val spanUs = spanDs.toLong() * 100_000L
        val poses = synchronized(lock) {
            if (!seenWindow.add(windowKey(srcId, windowEndMs))) return null
            ring.filter { it.hostUs in (sampleUs - POSE_MATCH_US)..sampleUs }.toList()
        }
        if (poses.isEmpty()) return undo(srcId, windowEndMs)
        val window = poses.filter { it.hostUs in (sampleUs - spanUs)..sampleUs }
        val yaws = window.mapNotNull { it.yawTrueDeg }
        val positions = window.mapNotNull { p -> if (p.lat != null && p.lon != null) p.lat to p.lon else null }
        if (yaws.isEmpty() || positions.isEmpty()) return undo(srcId, windowEndMs)
        if (yawRangeDeg(yaws) > YAW_SWING_MAX_DEG) return undo(srcId, windowEndMs)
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
            sigmaDeg = BtrxRssiRay.detect2SigmaDeg(geom.halfWidthDeg),
            windowEndMs = windowEndMs,
        )
    }

    private fun undo(srcId: Int, windowEndMs: Long): Obs? {
        synchronized(lock) { seenWindow.remove(windowKey(srcId, windowEndMs)) }
        return null
    }

    private fun windowKey(srcId: Int, windowEndMs: Long) = (srcId.toLong() shl 32) xor (windowEndMs and 0xFFFFFFFFL)

    companion object {
        const val DETECT2_LATENCY_MS = 600L
        const val POSE_MATCH_MS = 2_000L
        const val YAW_SWING_MAX_DEG = 15.0
        const val ATT_GATED = 0x01
        const val ATT_IMU_OK = 0x02
        const val ATT_IMU_MISSING = 0x04
        private const val POSE_MATCH_US = POSE_MATCH_MS * 1_000L
        private const val RING_US = 30_000_000L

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
