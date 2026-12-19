package org.ncssar.rid2caltopo.coverage

import com.google.gson.Gson
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

// Map coverage Phase 1 (docs/design/MAP_COVERAGE.md): brush, gate, SEI requirement, per-cell storage.
// Kotlin twin of apple/Sources/R2CCore/MapCoverage.swift; keep the two in step.
// Coordinates live only in the incident data file, never in logs.

enum class MapCoverageSensor(val index: Int) { WIDE(0), ZOOM(1), IR(2) }

/** Coverage settings. The pitch gate defaults to -20 degrees and is configurable. */
data class MapCoverageSettings(
    val enabled: Boolean = false,
    /** Paint only when the gimbal pitch is at or below this angle (looking down). */
    val pitchGateDegrees: Double = DEFAULT_PITCH_GATE_DEGREES,
    /** High-foliage areas: a cell is fully searched only after looks from two headings >= 135 degrees apart. */
    val bidirectional: Boolean = false,
    val cellSizeMeters: Double = 5.0,
    /** Required pixels per foot for visible sensors and for IR. */
    val requiredPixelsPerFoot: Double = 10.0,
    val requiredIRPixelsPerFoot: Double = 5.0,
) {
    companion object {
        const val DEFAULT_PITCH_GATE_DEGREES = -20.0
    }
}

/** One telemetry update from the video stream. */
data class MapCoverageSample(
    val latitude: Double,
    val longitude: Double,
    /** DEM height above ground at the aircraft, metres. Null when the DEM height is not valid. */
    val aglMeters: Double?,
    val headingDegrees: Double,
    val pitchDegrees: Double,
    val horizontalFovDegrees: Double,
    val verticalFovDegrees: Double,
    /** Horizontal image width in pixels, for pixels per foot. */
    val imageWidthPixels: Double = 1920.0,
    val sensor: MapCoverageSensor = MapCoverageSensor.WIDE,
    val sensorPackage: String = "",
    /** True only when the sample came from SEI telemetry in the video stream. */
    val hasSEI: Boolean,
    val pilot: String = "",
    val drone: String = "",
    val timeMs: Long,
)

enum class MapCoverageGateResult { PAINT, DISABLED, NO_SEI, PITCH_ABOVE_GATE, INVALID_HEIGHT, INVALID_SAMPLE }

object MapCoverageGate {
    /** Coverage is supported only for drones that stream SEI telemetry (gimbal attitude, zoom, position). */
    fun evaluate(s: MapCoverageSample, settings: MapCoverageSettings): MapCoverageGateResult {
        if (!settings.enabled) return MapCoverageGateResult.DISABLED
        if (!s.hasSEI) return MapCoverageGateResult.NO_SEI
        if (!s.latitude.isFinite() || !s.longitude.isFinite() || !s.headingDegrees.isFinite() || !s.pitchDegrees.isFinite() ||
            !(s.horizontalFovDegrees > 0 && s.horizontalFovDegrees < 180)
        ) return MapCoverageGateResult.INVALID_SAMPLE
        val agl = s.aglMeters
        if (agl == null || !agl.isFinite() || agl <= 0) return MapCoverageGateResult.INVALID_HEIGHT
        if (s.pitchDegrees > settings.pitchGateDegrees) return MapCoverageGateResult.PITCH_ABOVE_GATE
        return MapCoverageGateResult.PAINT
    }
}

/** Per-cell record. Best values are kept, so a repeat pass can improve a cell. */
data class MapCoverageCell(
    var bestPixelsPerFoot: DoubleArray = doubleArrayOf(0.0, 0.0, 0.0), // wide, zoom, ir
    var sensorPackage: String = "",
    /** Bit i set: viewed while the camera heading was in sector i (16 sectors of 22.5 degrees). */
    var sectorMask: Int = 0,
    val pilots: MutableList<String> = mutableListOf(),
    val drones: MutableList<String> = mutableListOf(),
) {
    fun copyDeep() = MapCoverageCell(bestPixelsPerFoot.copyOf(), sensorPackage, sectorMask, pilots.toMutableList(), drones.toMutableList())

    /** True when two recorded sectors are at least 135 degrees apart. */
    val bidirectionalCovered: Boolean
        get() {
            val set = (0 until 16).filter { sectorMask and (1 shl it) != 0 }
            for (a in set) for (b in set) if (b > a) {
                val d = (b - a) * 22.5
                if (min(d, 360.0 - d) >= 135.0) return true
            }
            return false
        }

    override fun equals(other: Any?): Boolean {
        if (other !is MapCoverageCell) return false
        return bestPixelsPerFoot.contentEquals(other.bestPixelsPerFoot) && sensorPackage == other.sensorPackage &&
            sectorMask == other.sectorMask && pilots == other.pilots && drones == other.drones
    }

    override fun hashCode(): Int = bestPixelsPerFoot.contentHashCode() * 31 + sectorMask

    companion object {
        fun sectorForHeading(h: Double): Int {
            val n = (h % 360.0 + 360.0) % 360.0
            return (n / 22.5).toInt() % 16
        }
    }
}

/** Ground grid of square cells in a local equirectangular frame fixed at the first painted sample. */
class MapCoverageGrid(cellSizeMeters: Double = 5.0) {
    var cellSizeMeters: Double = cellSizeMeters
        private set
    var originLatitude = 0.0
        private set
    var originLongitude = 0.0
        private set
    var hasOrigin = false
        private set
    private val cells = HashMap<Long, MapCoverageCell>()

    @get:Synchronized
    val count: Int get() = cells.size

    fun localXY(latitude: Double, longitude: Double): Pair<Double, Double> {
        val rad = Math.PI / 180
        val x = (longitude - originLongitude) * rad * EARTH_RADIUS * cos(originLatitude * rad)
        val y = (latitude - originLatitude) * rad * EARTH_RADIUS
        return x to y
    }

    @Synchronized
    fun setOriginIfNeeded(latitude: Double, longitude: Double) {
        if (!hasOrigin) { originLatitude = latitude; originLongitude = longitude; hasOrigin = true }
    }

    /** Records one observation of a cell. Best pixels-per-foot per sensor is kept. */
    @Synchronized
    fun observe(ix: Int, iy: Int, sensor: MapCoverageSensor, pixelsPerFoot: Double, headingDegrees: Double,
                sensorPackage: String, pilot: String, drone: String) {
        val k = key(ix, iy)
        val c = cells.getOrPut(k) { MapCoverageCell() }
        if (pixelsPerFoot.isFinite() && pixelsPerFoot > c.bestPixelsPerFoot[sensor.index]) {
            c.bestPixelsPerFoot[sensor.index] = pixelsPerFoot
        }
        if (c.sensorPackage.isEmpty()) c.sensorPackage = sensorPackage
        c.sectorMask = c.sectorMask or (1 shl MapCoverageCell.sectorForHeading(headingDegrees))
        if (pilot.isNotEmpty() && !c.pilots.contains(pilot)) c.pilots.add(pilot)
        if (drone.isNotEmpty() && !c.drones.contains(drone)) c.drones.add(drone)
    }

    @Synchronized
    fun cell(ix: Int, iy: Int): MapCoverageCell? = cells[key(ix, iy)]?.copyDeep()

    @Synchronized
    fun cellIndex(latitude: Double, longitude: Double): Pair<Int, Int> {
        val (x, y) = localXY(latitude, longitude)
        return floor(x / cellSizeMeters).toInt() to floor(y / cellSizeMeters).toInt()
    }

    /** Reset: clears all cells and the origin. */
    @Synchronized
    fun reset() { cells.clear(); hasOrigin = false }

    // Persistence (one JSON file per incident)

    private data class StoredCell(val x: Int, val y: Int, val c: MapCoverageCell)
    private data class Stored(val version: Int, val cellSizeMeters: Double, val originLatitude: Double,
                              val originLongitude: Double, val hasOrigin: Boolean, val cells: List<StoredCell>)

    @Synchronized
    fun encoded(): String {
        val list = cells.map { (k, v) -> val (x, y) = index(k); StoredCell(x, y, v) }
            .sortedWith(compareBy({ it.x }, { it.y }))
        return Gson().toJson(Stored(1, cellSizeMeters, originLatitude, originLongitude, hasOrigin, list))
    }

    @Synchronized
    fun load(json: String) {
        val s = Gson().fromJson(json, Stored::class.java) ?: throw IllegalArgumentException("invalid coverage file")
        if (s.version != 1) throw IllegalArgumentException("unsupported coverage version")
        cellSizeMeters = s.cellSizeMeters
        originLatitude = s.originLatitude; originLongitude = s.originLongitude; hasOrigin = s.hasOrigin
        cells.clear()
        for (c in s.cells ?: emptyList()) {
            val cell = c.c
            // Gson may leave defaults null for missing fields in older files.
            cells[key(c.x, c.y)] = MapCoverageCell(
                cell.bestPixelsPerFoot ?: doubleArrayOf(0.0, 0.0, 0.0), cell.sensorPackage ?: "", cell.sectorMask,
                cell.pilots ?: mutableListOf(), cell.drones ?: mutableListOf())
        }
    }

    @Synchronized
    fun snapshotCells(): List<Triple<Int, Int, MapCoverageCell>> =
        cells.map { (k, v) -> val (x, y) = index(k); Triple(x, y, v.copyDeep()) }

    companion object {
        private const val EARTH_RADIUS = 6378137.0
        fun key(ix: Int, iy: Int): Long = (ix.toLong() shl 32) or (iy.toLong() and 0xffffffffL)
        fun index(k: Long): Pair<Int, Int> = (k shr 32).toInt() to k.toInt()
    }
}

/** File naming: one coverage file per incident, in the same folder area as clues. */
object MapCoverageStore {
    /** Android clues folder: filesDir/clues (same as FlightArchiveStore). */
    fun cluesDirectory(filesDir: File): File = File(filesDir, "clues")

    fun fileName(incidentId: String): String {
        val safe = incidentId.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("")
        return "coverage-${safe.ifEmpty { "default" }}.json"
    }

    fun save(grid: MapCoverageGrid, directory: File, incidentId: String) {
        directory.mkdirs()
        val target = File(directory, fileName(incidentId))
        val tmp = File(directory, target.name + ".tmp")
        tmp.writeText(grid.encoded())
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw java.io.IOException("could not replace coverage file")
        }
    }

    /** Returns false when no file exists for the incident. */
    fun load(grid: MapCoverageGrid, directory: File, incidentId: String): Boolean {
        val f = File(directory, fileName(incidentId))
        if (!f.exists()) return false
        grid.load(f.readText())
        return true
    }
}

/** Resolution colour: green when the threshold is met, shading toward red below it. Alpha keeps the map readable. */
object MapCoverageColor {
    const val DEFAULT_ALPHA = 0.45

    data class Rgba(val r: Double, val g: Double, val b: Double, val a: Double)

    fun rgba(pixelsPerFoot: Double, required: Double, alpha: Double = DEFAULT_ALPHA): Rgba {
        if (!(pixelsPerFoot > 0) || !(required > 0)) return Rgba(0.0, 0.0, 0.0, 0.0)
        val t = min(1.0, pixelsPerFoot / required) // 0 red .. 1 green
        val r = if (t < 0.5) 1.0 else 1.0 - (t - 0.5) * 2 * 0.8
        val g = if (t < 0.5) t * 2 * 0.85 else 0.85
        return Rgba(r, g, 0.1, alpha)
    }

    /** Android ARGB int for a cell; 0 (fully transparent) when unsearched. */
    fun argb(pixelsPerFoot: Double, required: Double, alpha: Double = DEFAULT_ALPHA): Int {
        val c = rgba(pixelsPerFoot, required, alpha)
        fun ch(v: Double) = (v * 255).toInt().coerceIn(0, 255)
        return (ch(c.a) shl 24) or (ch(c.r) shl 16) or (ch(c.g) shl 8) or ch(c.b)
    }
}

/**
 * Brush: the ground line from the left edge of the view, through the centre, to the right edge,
 * using flat-ground ray intersection at the DEM height above ground. The strip between the previous
 * line and the current line is painted.
 */
class MapCoverageBrush {
    private data class Line(val left: Pair<Double, Double>, val right: Pair<Double, Double>, val timeMs: Long)
    private val previous = HashMap<String, Line>()
    /** A gap longer than this, or a jump, starts a new strip. */
    var maxGapMs = 5_000L
    var maxJumpMeters = 300.0
    /** True when the last painted sample could not be joined to the previous line (gap or jump). */
    @Volatile var lastStripBroken = false
        private set
    /** Pixels per foot at the view centre of the last painted sample. */
    @Volatile var lastCentrePixelsPerFoot = 0.0
        private set

    @Synchronized
    fun reset() = previous.clear()

    /** Ground hit of the view ray at image position (sx, sy) in [-1, 1]: east/north metres from the aircraft and slant. */
    internal fun groundHit(s: MapCoverageSample, sx: Double, sy: Double, maxRange: Double = 3000.0): Triple<Double, Double, Double>? {
        val agl = s.aglMeters ?: return null
        if (agl <= 0) return null
        val rad = Math.PI / 180
        val yaw = s.headingDegrees * rad; val pitch = s.pitchDegrees * rad
        val fx = sin(yaw) * cos(pitch); val fy = cos(yaw) * cos(pitch); val fz = sin(pitch)
        val rx = cos(yaw); val ry = -sin(yaw)
        val ux = -sin(yaw) * sin(pitch); val uy = -cos(yaw) * sin(pitch); val uz = cos(pitch)
        val h = tan(s.horizontalFovDegrees * rad / 2); val v = tan(s.verticalFovDegrees * rad / 2)
        val x = sx * h; val y = sy * v
        var dx = fx + rx * x + ux * y; var dy = fy + ry * x + uy * y; var dz = fz + uz * y
        val n = sqrt(dx * dx + dy * dy + dz * dz)
        dx /= n; dy /= n; dz /= n
        if (dz >= -1e-6) return null
        val slant = agl / -dz
        if (slant > maxRange) return null
        return Triple(dx * slant, dy * slant, slant)
    }

    /** Processes one sample. Returns the gate result; cells are painted only for PAINT. */
    fun process(s: MapCoverageSample, grid: MapCoverageGrid, settings: MapCoverageSettings): MapCoverageGateResult {
        val gate = MapCoverageGate.evaluate(s, settings)
        val key = s.drone
        if (gate != MapCoverageGateResult.PAINT) {
            if (gate != MapCoverageGateResult.DISABLED) synchronized(this) { previous.remove(key) }
            return gate
        }
        val l = groundHit(s, -1.0, 0.0)
        val r = groundHit(s, 1.0, 0.0)
        if (l == null || r == null) {
            synchronized(this) { previous.remove(key) }
            return MapCoverageGateResult.INVALID_SAMPLE
        }
        grid.setOriginIfNeeded(s.latitude, s.longitude)
        val (ax, ay) = grid.localXY(s.latitude, s.longitude)
        val line = Line((ax + l.first) to (ay + l.second), (ax + r.first) to (ay + r.second), s.timeMs)
        val prev = synchronized(this) { val p = previous[key]; previous[key] = line; p }

        // The current line is always painted; the strip to the previous line is added when continuous.
        val polygons = mutableListOf(listOf(line.left, line.right))
        var broke = false
        if (prev != null && s.timeMs - prev.timeMs <= maxGapMs && s.timeMs >= prev.timeMs &&
            hypot(line.left.first - prev.left.first, line.left.second - prev.left.second) <= maxJumpMeters
        ) polygons.add(listOf(prev.left, prev.right, line.right, line.left))
        else if (prev != null) broke = true
        lastStripBroken = broke
        val centre = groundHit(s, 0.0, 0.0)
        lastCentrePixelsPerFoot = if (centre != null)
            pixelsPerFoot(centre.third, s.horizontalFovDegrees, s.imageWidthPixels) else 0.0
        val size = grid.cellSizeMeters
        for (poly in polygons) paint(poly, size, grid, s, ax to ay)
        return MapCoverageGateResult.PAINT
    }

    private fun paint(polygon: List<Pair<Double, Double>>, cellSize: Double, grid: MapCoverageGrid, s: MapCoverageSample,
                      aircraft: Pair<Double, Double>) {
        val minX = floor(polygon.minOf { it.first } / cellSize).toInt()
        val maxX = floor(polygon.maxOf { it.first } / cellSize).toInt()
        val minY = floor(polygon.minOf { it.second } / cellSize).toInt()
        val maxY = floor(polygon.maxOf { it.second } / cellSize).toInt()
        if (maxX - minX >= 4000 || maxY - minY >= 4000) return
        val isStrip = polygon.size == 4
        for (ix in minX..maxX) for (iy in minY..maxY) {
            val cx = (ix + 0.5) * cellSize; val cy = (iy + 0.5) * cellSize
            val inside = if (isStrip) pointInPolygon(cx, cy, polygon)
            else distanceToSegment(cx, cy, polygon[0], polygon[1]) <= cellSize * 0.5
            if (!inside) continue
            val ground = hypot(cx - aircraft.first, cy - aircraft.second)
            val slant = hypot(ground, s.aglMeters ?: 0.0)
            val ppf = pixelsPerFoot(slant, s.horizontalFovDegrees, s.imageWidthPixels)
            grid.observe(ix, iy, s.sensor, ppf, s.headingDegrees, s.sensorPackage, s.pilot, s.drone)
        }
    }

    companion object {
        /** Pixels per foot: image width / ground width at the slant range, converted to feet. */
        fun pixelsPerFoot(slantMeters: Double, horizontalFovDegrees: Double, imageWidthPixels: Double): Double {
            val widthMeters = 2 * slantMeters * tan(horizontalFovDegrees * Math.PI / 360)
            if (widthMeters <= 0 || imageWidthPixels <= 0) return 0.0
            return imageWidthPixels / widthMeters * 0.3048
        }

        internal fun pointInPolygon(x: Double, y: Double, p: List<Pair<Double, Double>>): Boolean {
            var inside = false
            var j = p.size - 1
            for (i in p.indices) {
                val (xi, yi) = p[i]; val (xj, yj) = p[j]
                if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
                j = i
            }
            return inside
        }

        internal fun distanceToSegment(x: Double, y: Double, a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
            val dx = b.first - a.first; val dy = b.second - a.second
            val len2 = dx * dx + dy * dy
            val t = if (len2 > 0) max(0.0, min(1.0, ((x - a.first) * dx + (y - a.second) * dy) / len2)) else 0.0
            return hypot(x - (a.first + t * dx), y - (a.second + t * dy))
        }
    }
}
