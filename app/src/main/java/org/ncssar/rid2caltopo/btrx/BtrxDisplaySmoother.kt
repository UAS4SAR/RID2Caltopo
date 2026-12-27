package org.ncssar.rid2caltopo.btrx

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min

/**
 * Display-only smoothing for a drawn source marker and its label. The solver state, the
 * ellipse math and Submit Clue coordinates are never changed: callers draw at the returned
 * point and keep reading the raw estimate everywhere else.
 *
 * - First fix, or a jump over [SNAP_M]: snap to the computed location.
 * - Within [DEADBAND_M] of the drawn point: the drawn point does not move.
 * - Otherwise ease toward the computed location by [FRACTION] of the distance per new
 *   snapshot, at most [MAX_STEP_M] per snapshot, so the marker glides instead of jumping.
 * - One step per snapshot stamp, so a redraw of the same snapshot (pan, zoom) does not move it.
 * - [retain] drops sources that are gone, so memory stays bounded.
 */
class BtrxDisplaySmoother(
    private val deadbandM: Double = DEADBAND_M,
    private val snapM: Double = SNAP_M,
    private val fraction: Double = FRACTION,
    private val maxStepM: Double = MAX_STEP_M,
) {
    data class Point(val lat: Double, val lon: Double)

    private class Track(var lat: Double, var lon: Double, var stamp: Long)

    private val tracks = HashMap<Long, Track>()

    val size: Int @Synchronized get() = tracks.size

    /** Drawn position for [key] given the computed ([lat], [lon]) of snapshot [stamp]. */
    @Synchronized
    fun position(key: Long, lat: Double, lon: Double, stamp: Long): Point {
        if (!lat.isFinite() || !lon.isFinite()) return Point(lat, lon)
        val t = tracks[key]
        if (t == null) {
            tracks[key] = Track(lat, lon, stamp)
            return Point(lat, lon)
        }
        if (t.stamp == stamp) return Point(t.lat, t.lon)
        t.stamp = stamp
        val dist = distanceM(t.lat, t.lon, lat, lon)
        if (dist > snapM) {
            t.lat = lat
            t.lon = lon
        } else if (dist > deadbandM) {
            val step = min(dist * fraction, maxStepM)
            val f = step / dist
            t.lat += (lat - t.lat) * f
            t.lon += (lon - t.lon) * f
        }
        return Point(t.lat, t.lon)
    }

    /** Forget every source whose key is not in [live]. */
    @Synchronized
    fun retain(live: Set<Long>) {
        tracks.keys.retainAll(live)
    }

    companion object {
        const val DEADBAND_M = 2.5
        const val SNAP_M = 500.0
        const val FRACTION = 0.35
        const val MAX_STEP_M = 25.0

        fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = (lat2 - lat1) * 111_320.0
            val dLon = (lon2 - lon1) * 111_320.0 * cos((lat1 + lat2) / 2.0 * PI / 180.0)
            return hypot(dLat, dLon)
        }
    }
}
