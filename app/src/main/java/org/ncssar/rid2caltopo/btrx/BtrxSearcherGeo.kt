package org.ncssar.rid2caltopo.btrx

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Local equirectangular geometry for searcher classification. Distances are metres.
 * Pure Kotlin; no I/O.
 */
object BtrxSearcherGeo {
    const val M_PER_DEG_LAT = 111_320.0

    data class LatLon(val lat: Double, val lon: Double)

    data class BBox(
        val south: Double,
        val west: Double,
        val north: Double,
        val east: Double,
    ) {
        fun padded(metres: Double, atLat: Double): BBox {
            val dLat = metres / M_PER_DEG_LAT
            val dLon = metres / (M_PER_DEG_LAT * cos(Math.toRadians(atLat)).coerceAtLeast(0.01))
            return BBox(south - dLat, west - dLon, north + dLat, east + dLon)
        }

        fun contains(lat: Double, lon: Double): Boolean =
            lat in south..north && lon in west..east
    }

    fun metersBetween(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val mid = (aLat + bLat) * 0.5
        val dN = (bLat - aLat) * M_PER_DEG_LAT
        val dE = (bLon - aLon) * M_PER_DEG_LAT * cos(Math.toRadians(mid))
        return hypot(dE, dN)
    }

    fun headingDeg(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Double {
        val mid = (fromLat + toLat) * 0.5
        val dN = (toLat - fromLat) * M_PER_DEG_LAT
        val dE = (toLon - fromLon) * M_PER_DEG_LAT * cos(Math.toRadians(mid))
        var deg = Math.toDegrees(atan2(dE, dN))
        if (deg < 0) deg += 360.0
        return deg
    }

    fun headingDeltaDeg(a: Double, b: Double): Double {
        var d = abs(a - b) % 360.0
        if (d > 180.0) d = 360.0 - d
        return d
    }

    fun bboxOf(points: List<LatLon>): BBox? {
        if (points.isEmpty()) return null
        var south = points[0].lat
        var north = south
        var west = points[0].lon
        var east = west
        for (p in points) {
            south = min(south, p.lat); north = max(north, p.lat)
            west = min(west, p.lon); east = max(east, p.lon)
        }
        return BBox(south, west, north, east)
    }

    fun centroid(points: List<LatLon>): LatLon? {
        if (points.isEmpty()) return null
        return LatLon(points.sumOf { it.lat } / points.size, points.sumOf { it.lon } / points.size)
    }

    fun boundingRadiusM(center: LatLon, points: List<LatLon>): Double {
        var best = 0.0
        for (p in points) best = max(best, metersBetween(center.lat, center.lon, p.lat, p.lon))
        return best
    }

    fun pointInPolygon(lat: Double, lon: Double, ring: List<LatLon>): Boolean {
        if (ring.size < 3) return false
        var inside = false
        var j = ring.lastIndex
        for (i in ring.indices) {
            val yi = ring[i].lat
            val xi = ring[i].lon
            val yj = ring[j].lat
            val xj = ring[j].lon
            val intersect = ((yi > lat) != (yj > lat)) &&
                (lon < (xj - xi) * (lat - yi) / ((yj - yi).takeIf { abs(it) > 1e-15 } ?: 1e-15) + xi)
            if (intersect) inside = !inside
            j = i
        }
        return inside
    }

    fun distanceToPolylineM(lat: Double, lon: Double, points: List<LatLon>): Double {
        if (points.isEmpty()) return Double.POSITIVE_INFINITY
        if (points.size == 1) return metersBetween(lat, lon, points[0].lat, points[0].lon)
        var best = Double.POSITIVE_INFINITY
        for (i in 0 until points.lastIndex) {
            best = min(best, distanceToSegmentM(lat, lon, points[i], points[i + 1]))
        }
        return best
    }

    fun distanceToSegmentM(lat: Double, lon: Double, a: LatLon, b: LatLon): Double {
        val mid = (a.lat + b.lat + lat) / 3.0
        val mLon = M_PER_DEG_LAT * cos(Math.toRadians(mid)).coerceAtLeast(0.01)
        val ax = a.lon * mLon
        val ay = a.lat * M_PER_DEG_LAT
        val bx = b.lon * mLon
        val by = b.lat * M_PER_DEG_LAT
        val px = lon * mLon
        val py = lat * M_PER_DEG_LAT
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 1e-9) 0.0 else ((px - ax) * dx + (py - ay) * dy) / len2
        val u = t.coerceIn(0.0, 1.0)
        return hypot(px - (ax + u * dx), py - (ay + u * dy))
    }

    fun simplify(points: List<LatLon>, maxVertices: Int): List<LatLon> {
        if (points.size <= maxVertices || maxVertices < 2) return points
        val step = (points.size - 1).toDouble() / (maxVertices - 1)
        val out = ArrayList<LatLon>(maxVertices)
        for (i in 0 until maxVertices) {
            val idx = min(points.lastIndex, (i * step).toInt())
            val p = points[idx]
            if (out.isEmpty() || out.last() != p) out += p
        }
        if (out.last() != points.last()) out[out.lastIndex] = points.last()
        return out
    }

    fun coneRadiusM(ageS: Double, speedMps: Double): Double {
        val age = max(0.0, ageS)
        return min(CaltopoSearcherContext.TRACK_CAP_M, CaltopoSearcherContext.TRACK_BASE_M + speedMps * age)
    }
}
