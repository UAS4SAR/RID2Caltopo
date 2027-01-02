package org.ncssar.rid2caltopo.coverage

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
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

/**
 * Separate coverage databases and CalTopo Map Sheets per camera sensor group: Visual (wide/zoom) and IR.
 * [key] is stored in archive metadata and used in the deterministic sheet id.
 */
enum class CoverageSensorMode(val key: String, val displayName: String) {
    VISUAL("visual", "Visual"),
    IR("ir", "IR");

    companion object {
        fun of(sensor: MapCoverageSensor): CoverageSensorMode = if (sensor == MapCoverageSensor.IR) IR else VISUAL
        fun fromKey(key: String?): CoverageSensorMode? = entries.firstOrNull { it.key == key?.trim()?.lowercase() }
    }
}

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
    /** Target Size preset key: person, backpack, cellphone or custom. */
    val targetPreset: String = MapCoverageTargetPreset.PERSON.key,
    /** View Depth: fraction of the camera view (image height, bottom edge upward) painted as coverage. */
    val viewDepth: Double = DEFAULT_VIEW_DEPTH,
    /** Min Dwell (seconds): dwell at which a pass gets full credit; darker green up to 2x this. */
    val minDwellSeconds: Double = DEFAULT_MIN_DWELL_S,
) {
    val targetPresetEnum: MapCoverageTargetPreset get() = MapCoverageTargetPreset.fromKey(targetPreset)

    companion object {
        const val DEFAULT_PITCH_GATE_DEGREES = -20.0
        const val DEFAULT_VIEW_DEPTH = 0.75
        const val MIN_VIEW_DEPTH = 0.25
        const val MAX_VIEW_DEPTH = 1.0
        const val VIEW_DEPTH_STEP = 0.05
        const val DEFAULT_MIN_DWELL_S = 1.5
        const val MIN_MIN_DWELL_S = 0.5
        const val MAX_MIN_DWELL_S = 5.0
        const val MIN_DWELL_STEP_S = 0.5

        /** Keeps Min Dwell finite and within [0.5 s, 5.0 s]; non-finite values fall back to the 1.5 s default. */
        fun clampMinDwell(v: Double): Double =
            if (!v.isFinite()) DEFAULT_MIN_DWELL_S else v.coerceIn(MIN_MIN_DWELL_S, MAX_MIN_DWELL_S)

        /** Keeps View Depth finite and within [25%, 100%]; non-finite values fall back to the 75% default. */
        fun clampViewDepth(v: Double): Double {
            if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
                org.ncssar.rid2caltopo.core.R2cNative.coverageClampViewDepth(v)?.let { return it }
            }
            return if (!v.isFinite()) DEFAULT_VIEW_DEPTH else v.coerceIn(MIN_VIEW_DEPTH, MAX_VIEW_DEPTH)
        }

        /**
         * Image y (in [-1, 1], -1 = near/bottom edge, +1 = far/top edge, 0 = centreline) of the far edge of the
         * painted part of the view for View Depth [depth]. 50% -> 0 (the former centreline), 75% -> +0.5, 100% -> +1.
         */
        fun viewDepthImageY(depth: Double): Double = -1.0 + 2.0 * clampViewDepth(depth)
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
        if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
            when (org.ncssar.rid2caltopo.core.R2cNative.coverageGate(
                settings.enabled, s.hasSEI, s.latitude, s.longitude, s.headingDegrees, s.pitchDegrees,
                s.horizontalFovDegrees, s.aglMeters, settings.pitchGateDegrees,
            )) {
                "PAINT" -> return MapCoverageGateResult.PAINT
                "DISABLED" -> return MapCoverageGateResult.DISABLED
                "NO_SEI" -> return MapCoverageGateResult.NO_SEI
                "PITCH_ABOVE_GATE" -> return MapCoverageGateResult.PITCH_ABOVE_GATE
                "INVALID_HEIGHT" -> return MapCoverageGateResult.INVALID_HEIGHT
                "INVALID_SAMPLE" -> return MapCoverageGateResult.INVALID_SAMPLE
            }
        }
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
    @SerializedName("bestPixelsPerFoot")
    var bestPixelsPerFoot: DoubleArray = doubleArrayOf(0.0, 0.0, 0.0), // wide, zoom, ir
    @SerializedName("sensorPackage")
    var sensorPackage: String = "",
    /** Bit i set: viewed while the camera heading was in sector i (16 sectors of 22.5 degrees). */
    @SerializedName("sectorMask")
    var sectorMask: Int = 0,
    @SerializedName("pilots")
    val pilots: MutableList<String> = mutableListOf(),
    @SerializedName("drones")
    val drones: MutableList<String> = mutableListOf(),
    /** Peak px/ft of each distinct pass (at most [MAX_PASSES] highest). Null in legacy files. */
    @SerializedName("passPeaks")
    var passPeaks: MutableList<Double>? = null,
    /** Active pass state (persisted so a restart does not invent passes). */
    @SerializedName("passLastSeenMs")
    var passLastSeenMs: Long = 0L,
    @SerializedName("passStartHeading")
    var passStartHeading: Double = 0.0,
    @SerializedName("passActivePeak")
    var passActivePeak: Double = 0.0,
    @SerializedName("passActive")
    var passActive: Boolean = false,
    /** Dwell (ms) of each committed pass, parallel to [passPeaks]. Null when no dwell was recorded (legacy: full credit). */
    @SerializedName("passDwellMs")
    var passDwellMs: MutableList<Double>? = null,
    /** Dwell (ms) of the active pass. [LEGACY_DWELL_MS] (-1) marks a legacy pass without dwell data. */
    @SerializedName("passActiveDwellMs")
    var passActiveDwellMs: Double = 0.0,
    /** The active pass began on the first sample of a strip, whose frame interval is unknown; add it when known. */
    @SerializedName("passDwellPendingInterval")
    var passDwellPendingInterval: Boolean = false,
) {
    fun copyDeep() = MapCoverageCell(bestPixelsPerFoot.copyOf(), sensorPackage, sectorMask, pilots.toMutableList(), drones.toMutableList(),
        passPeaks?.toMutableList(), passLastSeenMs, passStartHeading, passActivePeak, passActive,
        passDwellMs?.toMutableList(), passActiveDwellMs, passDwellPendingInterval)

    /** Distinct-pass peaks; legacy cells without pass data count as one pass at their best px/ft. */
    fun passes(): List<Double> {
        val p = passPeaks
        if (p != null) return p
        val best = max(bestPixelsPerFoot.getOrElse(0) { 0.0 }, max(bestPixelsPerFoot.getOrElse(1) { 0.0 }, bestPixelsPerFoot.getOrElse(2) { 0.0 }))
        return if (best > 0) listOf(best) else emptyList()
    }

    /** Records one observation into the active pass, or starts a new distinct pass. */
    fun recordPass(pixelsPerFoot: Double, headingDegrees: Double, timeMs: Long) =
        recordPass(pixelsPerFoot, headingDegrees, timeMs, null, false)

    /**
     * Records one observation into the active pass, or starts a new distinct pass. [dwellMs] is the dwell this
     * observation adds (null: dwell not tracked, the pass stays legacy/full credit). [unknownInterval] is true when
     * this observation is the first sample of a strip, so its frame interval is not known yet.
     */
    fun recordPass(pixelsPerFoot: Double, headingDegrees: Double, timeMs: Long, dwellMs: Double?, unknownInterval: Boolean) {
        if (!(pixelsPerFoot.isFinite() && pixelsPerFoot > 0)) return
        // A new cell starts with no committed passes (bestPixelsPerFoot is already updated by observe()).
        val peaks = passPeaks ?: mutableListOf<Double>().also { passPeaks = it }
        val gap = passActive && (timeMs - passLastSeenMs >= NEW_PASS_GAP_MS || timeMs < passLastSeenMs)
        val turned = passActive && angleDiff(headingDegrees, passStartHeading) >= NEW_PASS_AZIMUTH_DEG
        // A legacy cell (passes recorded without dwell) keeps legacy full credit on those passes.
        if (dwellMs != null && passDwellMs == null && (peaks.isNotEmpty() || passActive)) {
            passDwellMs = MutableList(peaks.size) { LEGACY_DWELL_MS }
            if (passActive) passActiveDwellMs = LEGACY_DWELL_MS
        }
        if (!passActive || gap || turned) {
            // Commit the finished active pass, then start a new one.
            if (passActive) commitActive(peaks)
            passActive = true
            passStartHeading = headingDegrees
            passActivePeak = pixelsPerFoot
            if (dwellMs != null) {
                if (passDwellMs == null) passDwellMs = mutableListOf()
                passActiveDwellMs = if (dwellMs.isFinite()) max(0.0, dwellMs) else 0.0
                passDwellPendingInterval = unknownInterval
            }
        } else {
            if (pixelsPerFoot > passActivePeak) passActivePeak = pixelsPerFoot
            if (dwellMs != null && passActiveDwellMs >= 0 && dwellMs.isFinite() && dwellMs > 0) {
                passActiveDwellMs += dwellMs
                if (passDwellPendingInterval) { passActiveDwellMs += dwellMs; passDwellPendingInterval = false }
            }
        }
        passLastSeenMs = timeMs
    }

    private fun commitActive(peaks: MutableList<Double>) {
        val dwells = passDwellMs
        peaks.add(passActivePeak)
        if (dwells != null) {
            dwells.add(passActiveDwellMs)
        }
        while (peaks.size > MAX_PASSES) {
            val i = peaks.indexOf(peaks.min())
            peaks.removeAt(i)
            if (dwells != null && i < dwells.size) dwells.removeAt(i)
        }
    }

    /**
     * Distinct passes with dwell for scoring: (peak px/ft, dwell ms or null for legacy full credit),
     * the [MAX_PASSES] highest peaks.
     */
    fun scoringPassDwells(): List<Pair<Double, Double?>> {
        val peaks = passes()
        val dwells = passDwellMs
        val all = ArrayList<Pair<Double, Double?>>()
        peaks.forEachIndexed { i, p -> all.add(p to dwells?.getOrNull(i)?.takeIf { it >= 0 }) }
        if (passActive) all.add(passActivePeak to (if (dwells == null || passActiveDwellMs < 0) null else passActiveDwellMs))
        all.sortByDescending { it.first }
        return if (all.size > MAX_PASSES) all.subList(0, MAX_PASSES) else all
    }

    /** Pass peaks including the active (not yet committed) pass, capped at the [MAX_PASSES] highest. */
    fun scoringPasses(): List<Double> {
        val all = ArrayList(passes())
        if (passActive) all.add(passActivePeak)
        all.sortDescending()
        return if (all.size > MAX_PASSES) all.subList(0, MAX_PASSES) else all
    }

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
        const val MAX_PASSES = 8
        /** Dwell value stored for passes recorded before dwell tracking (full 1x Min Dwell credit). */
        const val LEGACY_DWELL_MS = -1.0
        const val NEW_PASS_GAP_MS = 2_000L
        const val NEW_PASS_AZIMUTH_DEG = 45.0

        fun angleDiff(a: Double, b: Double): Double {
            val d = ((a - b) % 360.0 + 360.0) % 360.0
            return min(d, 360.0 - d)
        }

        fun sectorForHeading(h: Double): Int {
            if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
                org.ncssar.rid2caltopo.core.R2cNative.coverageSectorForHeading(h)?.let { return it }
            }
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
                sensorPackage: String, pilot: String, drone: String, timeMs: Long = 0L) =
        observe(ix, iy, sensor, pixelsPerFoot, headingDegrees, sensorPackage, pilot, drone, timeMs, null, false)

    /** As [observe], additionally adding [dwellMs] of dwell to the cell's active pass (null: dwell not tracked). */
    @Synchronized
    fun observe(ix: Int, iy: Int, sensor: MapCoverageSensor, pixelsPerFoot: Double, headingDegrees: Double,
                sensorPackage: String, pilot: String, drone: String, timeMs: Long, dwellMs: Double?, unknownInterval: Boolean) {
        val k = key(ix, iy)
        val c = cells.getOrPut(k) { MapCoverageCell() }
        if (pixelsPerFoot.isFinite() && pixelsPerFoot > c.bestPixelsPerFoot[sensor.index]) {
            c.bestPixelsPerFoot[sensor.index] = pixelsPerFoot
        }
        if (c.sensorPackage.isEmpty()) c.sensorPackage = sensorPackage
        c.sectorMask = c.sectorMask or (1 shl MapCoverageCell.sectorForHeading(headingDegrees))
        if (pilot.isNotEmpty() && !c.pilots.contains(pilot)) c.pilots.add(pilot)
        if (drone.isNotEmpty() && !c.drones.contains(drone)) c.drones.add(drone)
        c.recordPass(pixelsPerFoot, headingDegrees, timeMs, dwellMs, unknownInterval)
    }

    @Synchronized
    fun cell(ix: Int, iy: Int): MapCoverageCell? = cells[key(ix, iy)]?.copyDeep()

    @Synchronized
    fun cellIndex(latitude: Double, longitude: Double): Pair<Int, Int> {
        if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
            org.ncssar.rid2caltopo.core.R2cNative.coverageCellIndex(
                latitude, longitude, originLatitude, originLongitude, cellSizeMeters,
            )?.let { return it }
        }
        val (x, y) = localXY(latitude, longitude)
        return floor(x / cellSizeMeters).toInt() to floor(y / cellSizeMeters).toInt()
    }

    /** Reset: clears all cells and the origin. */
    @Synchronized
    fun reset() { cells.clear(); hasOrigin = false; firstSampleTimeMs = null; lastSampleTimeMs = null }

    /**
     * Time range of the samples that painted this grid, persisted in the incident grid file so a restart
     * keeps the coverage Start/Finish. Null in files written before these fields existed.
     */
    @Volatile var firstSampleTimeMs: Long? = null
    @Volatile var lastSampleTimeMs: Long? = null

    /** Oldest and newest cell passLastSeenMs (> 0), used when neither the grid file nor an archive has the range. */
    @Synchronized
    fun passSeenRangeMs(): Pair<Long, Long>? {
        val seen = cells.values.map { it.passLastSeenMs }.filter { it > 0L }
        return if (seen.isEmpty()) null else seen.min() to seen.max()
    }

    // Persistence (one JSON file per incident)

    internal data class StoredCell(
        @SerializedName("x") val x: Int,
        @SerializedName("y") val y: Int,
        @SerializedName("c") val c: MapCoverageCell,
    )
    internal data class Stored(
        @SerializedName("version") val version: Int,
        @SerializedName("cellSizeMeters") val cellSizeMeters: Double,
        @SerializedName("originLatitude") val originLatitude: Double,
        @SerializedName("originLongitude") val originLongitude: Double,
        @SerializedName("hasOrigin") val hasOrigin: Boolean,
        @SerializedName("cells") val cells: List<StoredCell>,
        @SerializedName("firstSampleTimeMs") val firstSampleTimeMs: Long? = null,
        @SerializedName("lastSampleTimeMs") val lastSampleTimeMs: Long? = null,
    )

    @Synchronized
    fun encoded(): String {
        val list = cells.map { (k, v) -> val (x, y) = index(k); StoredCell(x, y, v) }
            .sortedWith(compareBy({ it.x }, { it.y }))
        return Gson().toJson(Stored(1, cellSizeMeters, originLatitude, originLongitude, hasOrigin, list, firstSampleTimeMs, lastSampleTimeMs))
    }

    @Synchronized
    fun load(json: String) {
        val s = Gson().fromJson(MapCoverageJsonCompat.grid(json), Stored::class.java) ?: throw IllegalArgumentException("invalid coverage file")
        if (s.version != 1) throw IllegalArgumentException("unsupported coverage version")
        cellSizeMeters = s.cellSizeMeters
        originLatitude = s.originLatitude; originLongitude = s.originLongitude; hasOrigin = s.hasOrigin
        cells.clear()
        firstSampleTimeMs = s.firstSampleTimeMs
        lastSampleTimeMs = s.lastSampleTimeMs
        for (c in s.cells ?: emptyList()) {
            val cell = c.c
            // Gson may leave defaults null for missing fields in older files.
            val loaded = MapCoverageCell(
                cell.bestPixelsPerFoot ?: doubleArrayOf(0.0, 0.0, 0.0), cell.sensorPackage ?: "", cell.sectorMask,
                cell.pilots ?: mutableListOf(), cell.drones ?: mutableListOf())
            // Legacy files have no pass arrays: one pass at the best px/ft.
            val storedDwells = cell.passDwellMs
            if (cell.passPeaks != null && storedDwells != null) {
                // Keep each dwell with its pass while sorting by peak.
                val pairs = cell.passPeaks!!.mapIndexed { i, pk -> pk to (storedDwells.getOrNull(i) ?: MapCoverageCell.LEGACY_DWELL_MS) }
                    .filter { it.first.isFinite() && it.first > 0 }.sortedByDescending { it.first }.take(MapCoverageCell.MAX_PASSES)
                loaded.passPeaks = pairs.map { it.first }.toMutableList()
                loaded.passDwellMs = pairs.map { it.second }.toMutableList()
            } else {
                loaded.passPeaks = cell.passPeaks?.filter { it.isFinite() && it > 0 }?.sortedDescending()?.take(MapCoverageCell.MAX_PASSES)?.toMutableList()
                    ?: loaded.passes().toMutableList()
                loaded.passDwellMs = null
            }
            loaded.passLastSeenMs = cell.passLastSeenMs
            loaded.passStartHeading = cell.passStartHeading
            loaded.passActivePeak = cell.passActivePeak
            loaded.passActive = cell.passActive
            loaded.passActiveDwellMs = cell.passActiveDwellMs
            loaded.passDwellPendingInterval = cell.passDwellPendingInterval
            cells[key(c.x, c.y)] = loaded
        }
    }

    /**
     * Merges [other] into this grid. Cells present in both take the per-sensor best px/ft maximum, the union of
     * heading sectors, pilots and drones, and the highest distinct-pass peaks (at most 8). Origins that differ are
     * handled by projecting each source cell centre into this grid. The time range is the union of both.
     */
    @Synchronized
    fun mergeFrom(other: MapCoverageGrid) {
        val sameFrame = hasOrigin && other.hasOrigin &&
            Math.abs(originLatitude - other.originLatitude) < 1e-9 &&
            Math.abs(originLongitude - other.originLongitude) < 1e-9 &&
            Math.abs(cellSizeMeters - other.cellSizeMeters) < 1e-9
        if (!hasOrigin && other.hasOrigin) setOrigin(other.originLatitude, other.originLongitude, true)
        for ((ix, iy, src) in other.snapshotCells()) {
            var tx = ix
            var ty = iy
            if (!sameFrame && other.hasOrigin && hasOrigin) {
                val rad = Math.PI / 180.0
                val x = (ix + 0.5) * other.cellSizeMeters
                val y = (iy + 0.5) * other.cellSizeMeters
                val lat = other.originLatitude + y / (EARTH_RADIUS * rad)
                val lon = other.originLongitude + x / (EARTH_RADIUS * rad * Math.cos(other.originLatitude * rad))
                val (lx, ly) = localXY(lat, lon)
                tx = Math.floor(lx / cellSizeMeters).toInt()
                ty = Math.floor(ly / cellSizeMeters).toInt()
            }
            val k = key(tx, ty)
            val dst = cells[k]
            cells[k] = if (dst == null) src.copyDeep() else mergeCells(dst, src)
        }
        val f1 = firstSampleTimeMs; val f2 = other.firstSampleTimeMs
        firstSampleTimeMs = if (f1 == null) f2 else if (f2 == null) f1 else minOf(f1, f2)
        val l1 = lastSampleTimeMs; val l2 = other.lastSampleTimeMs
        lastSampleTimeMs = if (l1 == null) l2 else if (l2 == null) l1 else maxOf(l1, l2)
    }

    private fun mergeCells(a: MapCoverageCell, b: MapCoverageCell): MapCoverageCell {
        val out = a.copyDeep()
        val n = maxOf(out.bestPixelsPerFoot.size, b.bestPixelsPerFoot.size)
        if (n != out.bestPixelsPerFoot.size) out.bestPixelsPerFoot = out.bestPixelsPerFoot.copyOf(n)
        for (i in b.bestPixelsPerFoot.indices) out.bestPixelsPerFoot[i] = maxOf(out.bestPixelsPerFoot[i], b.bestPixelsPerFoot[i])
        out.sectorMask = a.sectorMask or b.sectorMask
        for (p in b.pilots) if (p !in out.pilots) out.pilots.add(p)
        for (d in b.drones) if (d !in out.drones) out.drones.add(d)
        if (out.sensorPackage.isEmpty()) out.sensorPackage = b.sensorPackage
        // Distinct passes: committed peaks plus any active pass, from both cells, keeping the highest 8.
        val pairs = (committedAndActiveDwell(a) + committedAndActiveDwell(b)).filter { it.first.isFinite() && it.first > 0 }
            .sortedWith(compareByDescending<Pair<Double, Double?>> { it.first }.thenByDescending { it.second ?: Double.MAX_VALUE })
            .take(MapCoverageCell.MAX_PASSES)
        out.passPeaks = pairs.map { it.first }.toMutableList()
        out.passDwellMs = if (pairs.any { it.second != null }) pairs.map { it.second ?: MapCoverageCell.LEGACY_DWELL_MS }.toMutableList() else null
        out.passActive = false
        out.passActivePeak = 0.0
        out.passActiveDwellMs = 0.0
        out.passDwellPendingInterval = false
        out.passLastSeenMs = maxOf(a.passLastSeenMs, b.passLastSeenMs)
        return out
    }

    private fun committedAndActiveDwell(c: MapCoverageCell): List<Pair<Double, Double?>> {
        return c.scoringPassDwells()
    }

    /** Replaces this grid's contents with a copy of [other] (cells, origin and cell size). */
    @Synchronized
    fun copyFrom(other: MapCoverageGrid) { load(other.encoded()) }

    /** Independent deep copy of the grid. */
    @Synchronized
    fun snapshotCopy(): MapCoverageGrid {
        val g = MapCoverageGrid(cellSizeMeters)
        g.originLatitude = originLatitude; g.originLongitude = originLongitude; g.hasOrigin = hasOrigin
        for ((k, v) in cells) g.cells[k] = v.copyDeep()
        g.firstSampleTimeMs = firstSampleTimeMs
        g.lastSampleTimeMs = lastSampleTimeMs
        return g
    }

    /** Inserts or replaces one cell (used when splitting legacy mixed grids by sensor). */
    @Synchronized
    fun putCell(ix: Int, iy: Int, cell: MapCoverageCell) { cells[key(ix, iy)] = cell.copyDeep() }

    /** Sets the origin explicitly (used when splitting legacy mixed grids). */
    @Synchronized
    fun setOrigin(latitude: Double, longitude: Double, present: Boolean) {
        originLatitude = latitude; originLongitude = longitude; hasOrigin = present
    }

    /**
     * Splits a legacy single grid holding both visible and IR observations into [visual] and [ir].
     * A cell with any visible (wide/zoom) observation goes to Visual; a cell with an IR observation goes to IR
     * (a cell observed by both appears in both). A cell with no recorded resolution goes to Visual.
     */
    fun splitLegacy(visual: MapCoverageGrid, ir: MapCoverageGrid) {
        for (g in listOf(visual, ir)) {
            g.reset()
            g.cellSizeMeters = cellSizeMeters
            g.setOrigin(originLatitude, originLongitude, hasOrigin)
        }
        for ((ix, iy, c) in snapshotCells()) {
            val visible = maxOf(c.bestPixelsPerFoot.getOrElse(0) { 0.0 }, c.bestPixelsPerFoot.getOrElse(1) { 0.0 }) > 0.0
            val hasIr = c.bestPixelsPerFoot.getOrElse(2) { 0.0 } > 0.0
            if (visible || !hasIr) visual.putCell(ix, iy, c.copyDeep().also { it.bestPixelsPerFoot[2] = 0.0 })
            if (hasIr) ir.putCell(ix, iy, c.copyDeep().also { it.bestPixelsPerFoot[0] = 0.0; it.bestPixelsPerFoot[1] = 0.0 })
        }
    }

    /** Infers the sensor mode of a legacy grid/archive: IR when only IR observations were recorded. */
    fun inferredSensorMode(): CoverageSensorMode {
        val cells = snapshotCells()
        val visible = cells.any { maxOf(it.third.bestPixelsPerFoot.getOrElse(0) { 0.0 }, it.third.bestPixelsPerFoot.getOrElse(1) { 0.0 }) > 0.0 }
        val hasIr = cells.any { it.third.bestPixelsPerFoot.getOrElse(2) { 0.0 } > 0.0 }
        return if (hasIr && !visible) CoverageSensorMode.IR else CoverageSensorMode.VISUAL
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

    fun fileName(incidentId: String): String = fileName(incidentId, CoverageSensorMode.VISUAL)

    /** Visual keeps the legacy file name so older incident files load as Visual (split if mixed). */
    fun fileName(incidentId: String, mode: CoverageSensorMode): String {
        val safe = incidentId.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("")
        val suffix = if (mode == CoverageSensorMode.IR) "-ir" else ""
        return "coverage-${safe.ifEmpty { "default" }}$suffix.json"
    }

    fun irFileExists(directory: File, incidentId: String): Boolean = File(directory, fileName(incidentId, CoverageSensorMode.IR)).exists()

    fun save(grid: MapCoverageGrid, directory: File, incidentId: String, mode: CoverageSensorMode) {
        saveNamed(grid, directory, fileName(incidentId, mode))
    }

    fun load(grid: MapCoverageGrid, directory: File, incidentId: String, mode: CoverageSensorMode): Boolean =
        loadNamed(grid, directory, fileName(incidentId, mode))

    /**
     * Loads both sensor grids for an incident. Without an IR file, a legacy mixed file is split by sensor.
     * Returns true when any file existed.
     */
    fun loadModes(visual: MapCoverageGrid, ir: MapCoverageGrid, directory: File, incidentId: String): Boolean {
        visual.reset(); ir.reset()
        for (m in CoverageSensorMode.entries) MapCoverageStorageLifecycle.unarchiveLiveFile(directory, incidentId, m)
        val hadVisualFile = loadNamed(visual, directory, fileName(incidentId, CoverageSensorMode.VISUAL))
        if (irFileExists(directory, incidentId)) {
            loadNamed(ir, directory, fileName(incidentId, CoverageSensorMode.IR))
        } else if (hadVisualFile) {
            val mixed = MapCoverageGrid().also { it.copyFrom(visual) }
            mixed.splitLegacy(visual, ir)
        }
        return hadVisualFile
    }

    fun save(grid: MapCoverageGrid, directory: File, incidentId: String) = saveNamed(grid, directory, fileName(incidentId))

    private fun saveNamed(grid: MapCoverageGrid, directory: File, name: String) {
        directory.mkdirs()
        val target = File(directory, name)
        val tmp = File(directory, target.name + ".tmp")
        tmp.writeText(grid.encoded())
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw java.io.IOException("could not replace coverage file")
        }
    }

    /** Returns false when no file exists for the incident. */
    fun load(grid: MapCoverageGrid, directory: File, incidentId: String): Boolean = loadNamed(grid, directory, fileName(incidentId))

    private fun loadNamed(grid: MapCoverageGrid, directory: File, name: String): Boolean {
        val f = File(directory, name)
        if (!f.exists()) return false
        grid.load(f.readText())
        return true
    }
}

/** Resolution colour: green when the threshold is met, shading toward red below it. Alpha keeps the map readable. */
/**
 * Direction of a single-direction cell, for the faint live-map arrow.
 *
 * Sectors are bucketed by observe() as floor(heading / 22.5) on the camera azimuth, which is degrees
 * clockwise from true north (0 = north, 90 = east). Sector i is represented by its midpoint i * 22.5 + 11.25.
 * Returns the circular mean azimuth in [0, 360), or null when the mask is empty or already bidirectional
 * (two sectors >= 135 degrees apart).
 */
object MapCoverageDirection {
    fun singleDirectionAzimuthDeg(directionMask: Int): Double? {
        val set = (0 until 16).filter { directionMask and (1 shl it) != 0 }
        if (set.isEmpty()) return null
        for (a in set) for (b in set) if (b > a) {
            val d = (b - a) * 22.5
            if (min(d, 360.0 - d) >= 135.0) return null
        }
        var sx = 0.0; var sy = 0.0
        for (i in set) {
            val mid = Math.toRadians(i * 22.5 + 11.25)
            sx += sin(mid); sy += cos(mid)
        }
        if (hypot(sx, sy) < 1e-9) return null
        val deg = Math.toDegrees(Math.atan2(sx, sy))
        return (deg % 360.0 + 360.0) % 360.0
    }
}

/** SAR cumulative probability of detection across distinct passes. */
object MapCoveragePod {
    const val FLOOR_RATIO = 0.25
    const val RED_BELOW = 0.45
    const val ORANGE_BELOW = 0.675
    const val GREEN_FROM = 0.88

    fun passPod(pxPerFoot: Double, target: Double): Double {
        if (!(target > 0) || !(pxPerFoot > 0)) return 0.0
        val r = pxPerFoot / target
        if (r < FLOOR_RATIO) return 0.0
        return min(0.95, 0.90 * r)
    }

    fun cumulative(passes: List<Double>, target: Double): Double {
        var miss = 1.0
        for (p in passes) miss *= 1.0 - passPod(p, target)
        return 1.0 - miss
    }

    // ---- Dwell-time scoring ----
    /** Passes with less dwell than this score nothing (brief whip-pans / blur). */
    const val MIN_SCORED_DWELL_S = 0.2
    /** passPod at exactly the target resolution (0.90), the reference for "full resolution". */
    const val FULL_RES_POD = 0.90

    /** Dwell (s) below which a scored pass is capped in the Orange band: minDwell / 3, at least 0.2 s. */
    fun orangeCutoffSeconds(minDwellSeconds: Double): Double =
        max(MIN_SCORED_DWELL_S, MapCoverageSettings.clampMinDwell(minDwellSeconds) / 3.0)

    /**
     * POD of one pass combining resolution and dwell. [dwellMs] null = legacy pass (full 1x dwell credit).
     * dwell < 0.2 s: 0. Below the orange cutoff: capped in the Orange band. Below Min Dwell: scaled through
     * the Yellow band. At or above Min Dwell: the plain resolution POD.
     */
    fun dwellPassPod(pxPerFoot: Double, target: Double, dwellMs: Double?, minDwellSeconds: Double): Double {
        val res = passPod(pxPerFoot, target)
        if (dwellMs == null) return res
        val d = dwellMs / 1000.0
        if (!(d >= MIN_SCORED_DWELL_S)) return 0.0
        val md = MapCoverageSettings.clampMinDwell(minDwellSeconds)
        if (d >= md) return res
        if (!(res > 0)) return 0.0
        val resFrac = min(1.0, res / FULL_RES_POD)
        val cut = orangeCutoffSeconds(md)
        if (d < cut) return min(res, ORANGE_BELOW - 1e-6) * resFrac
        val t = if (md > cut) (d - cut) / (md - cut) else 1.0
        val yellow = ORANGE_BELOW + t * (GREEN_FROM - ORANGE_BELOW)
        return min(res, yellow * resFrac)
    }

    /** Cumulative POD across passes, each pass combining its resolution and dwell. */
    fun cumulativeDwell(passes: List<Pair<Double, Double?>>, target: Double, minDwellSeconds: Double): Double {
        var miss = 1.0
        for ((p, d) in passes) miss *= 1.0 - dwellPassPod(p, target, d, minDwellSeconds)
        return 1.0 - miss
    }

    /**
     * True when the cell was observed with dwell tracking but no pass reached 0.2 s of dwell (and no legacy
     * pass): the cell is not scored and stays transparent.
     */
    fun dwellUnscored(passes: List<Pair<Double, Double?>>): Boolean =
        passes.isNotEmpty() && passes.all { it.second != null && it.second!! / 1000.0 < MIN_SCORED_DWELL_S }

    /**
     * Total dwell (s) across qualifying passes (dwell >= 0.2 s; legacy passes count as 1x Min Dwell), used for
     * green darkening.
     */
    fun qualifyingDwellSeconds(passes: List<Pair<Double, Double?>>, minDwellSeconds: Double): Double {
        val md = MapCoverageSettings.clampMinDwell(minDwellSeconds)
        var sum = 0.0
        for ((_, d) in passes) {
            if (d == null) sum += md
            else if (d / 1000.0 >= MIN_SCORED_DWELL_S) sum += d / 1000.0
        }
        return sum
    }

    /** Green darkening 0..1: 0 at 1x Min Dwell total qualifying dwell, 1 at 2x and beyond. */
    fun greenDepth(pod: Double, passes: List<Pair<Double, Double?>>, minDwellSeconds: Double): Double {
        if (!(pod >= GREEN_FROM)) return 0.0
        // Legacy cells (no dwell recorded on any pass) render exactly as before: standard green.
        if (passes.none { it.second != null }) return 0.0
        val md = MapCoverageSettings.clampMinDwell(minDwellSeconds)
        return max(0.0, min(1.0, (qualifyingDwellSeconds(passes, md) - md) / md))
    }

    /** Maps POD onto the existing single-pass colour ratio scale (0.5 / 0.75 / 1.0 band edges). */
    fun colorRatio(pod: Double): Double = when {
        !(pod > 0) -> 0.0
        pod < RED_BELOW -> pod / RED_BELOW * 0.5
        pod < ORANGE_BELOW -> 0.5 + (pod - RED_BELOW) / (ORANGE_BELOW - RED_BELOW) * 0.25
        pod < GREEN_FROM -> 0.75 + (pod - ORANGE_BELOW) / (GREEN_FROM - ORANGE_BELOW) * 0.25
        else -> 1.0 + (pod - GREEN_FROM)
    }
}

object MapCoverageColor {
    const val DEFAULT_ALPHA = 0.45

    data class Rgba(val r: Double, val g: Double, val b: Double, val a: Double)

    /** Dark forest green at full darkening (green depth 1). */
    val DARK_GREEN = doubleArrayOf(0.0, 0.36, 0.06)
    /** Alpha added at full darkening so darker green reads clearly. */
    const val DARK_GREEN_ALPHA_BOOST = 0.25

    fun rgba(pixelsPerFoot: Double, required: Double, alpha: Double = DEFAULT_ALPHA): Rgba =
        rgba(pixelsPerFoot, required, alpha, 0.0)

    /** As [rgba]; [greenDepth] 0..1 darkens a green cell (ratio >= 1) toward dark forest green. */
    fun rgba(pixelsPerFoot: Double, required: Double, alpha: Double, greenDepth: Double): Rgba {
        if (!(pixelsPerFoot > 0) || !(required > 0)) return Rgba(0.0, 0.0, 0.0, 0.0)
        val t = min(1.0, pixelsPerFoot / required) // 0 red .. 1 green
        var r = if (t < 0.5) 1.0 else 1.0 - (t - 0.5) * 2 * 0.8
        var g = if (t < 0.5) t * 2 * 0.85 else 0.85
        var b = 0.1
        var a = alpha
        if (t >= 1.0 && greenDepth > 0) {
            val d = min(1.0, greenDepth)
            r += (DARK_GREEN[0] - r) * d
            g += (DARK_GREEN[1] - g) * d
            b += (DARK_GREEN[2] - b) * d
            a = min(1.0, alpha + DARK_GREEN_ALPHA_BOOST * d)
        }
        return Rgba(r, g, b, a)
    }

    /** Android ARGB int for a cell; 0 (fully transparent) when unsearched. */
    fun argb(pixelsPerFoot: Double, required: Double, alpha: Double = DEFAULT_ALPHA, greenDepth: Double = 0.0): Int {
        val c = rgba(pixelsPerFoot, required, alpha, greenDepth)
        fun ch(v: Double) = (v * 255).toInt().coerceIn(0, 255)
        return (ch(c.a) shl 24) or (ch(c.r) shl 16) or (ch(c.g) shl 8) or ch(c.b)
    }
}

/**
 * Brush: the lower part of the camera footprint on the ground, from the View Depth line (left edge to
 * right edge, [MapCoverageSettings.viewDepth], default 75%) down to the bottom edge, using the same camera
 * basis and flat-ground ray intersection as the camera footprint polygon (image y = -1 is the near/bottom
 * edge). The area swept between the previous painted part and the current one is painted too, so fast
 * flight leaves no gaps.
 */
class MapCoverageBrush {
    private data class Quad(
        val centreLeft: Pair<Double, Double>,
        val centreRight: Pair<Double, Double>,
        val bottomRight: Pair<Double, Double>,
        val bottomLeft: Pair<Double, Double>,
        val timeMs: Long,
    ) {
        val corners: List<Pair<Double, Double>> get() = listOf(centreLeft, centreRight, bottomRight, bottomLeft)
    }
    private val previous = HashMap<String, Quad>()
    /** A gap longer than this, or a jump, starts a new strip. */
    var maxGapMs = 5_000L
    var maxJumpMeters = 300.0
    /** Frame intervals longer than this are stream pauses and add no dwell. */
    var MAX_DWELL_STEP_MS = 1_000.0
    /** Rays that do not reach the ground within this range end here, as the footprint polygon does. */
    var maxRangeMeters = 3000.0
    /** True when the last painted sample could not be joined to the previous one (gap or jump). */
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
        val d = rayDirection(s, sx, sy)
        val dz = d.third
        if (dz >= -1e-6) return null
        val slant = agl / -dz
        if (slant > maxRange) return null
        return Triple(d.first * slant, d.second * slant, slant)
    }

    /** Unit view ray at image position (sx, sy): east, north, up. */
    private fun rayDirection(s: MapCoverageSample, sx: Double, sy: Double): Triple<Double, Double, Double> {
        val rad = Math.PI / 180
        val yaw = s.headingDegrees * rad; val pitch = s.pitchDegrees * rad
        val fx = sin(yaw) * cos(pitch); val fy = cos(yaw) * cos(pitch); val fz = sin(pitch)
        val rx = cos(yaw); val ry = -sin(yaw)
        val ux = -sin(yaw) * sin(pitch); val uy = -cos(yaw) * sin(pitch); val uz = cos(pitch)
        val h = tan(s.horizontalFovDegrees * rad / 2)
        val vfov = if (s.verticalFovDegrees.isFinite() && s.verticalFovDegrees > 0 && s.verticalFovDegrees < 180) s.verticalFovDegrees else 0.0
        val v = tan(vfov * rad / 2)
        val x = sx * h; val y = sy * v
        var dx = fx + rx * x + ux * y; var dy = fy + ry * x + uy * y; var dz = fz + uz * y
        val n = sqrt(dx * dx + dy * dy + dz * dz)
        dx /= n; dy /= n; dz /= n
        return Triple(dx, dy, dz)
    }

    /**
     * Ground point of the View Depth line at image x [sx], east/north metres from the aircraft. The
     * centreline keeps the former behaviour exactly: no ground hit within maxRange skips the sample. A
     * View Depth line above the centreline that misses the ground (or lies beyond maxRange) is lowered
     * until its ray hits, and finally falls back to the bottom-edge rule, so the sample still paints.
     */
    private fun farEdgePoint(s: MapCoverageSample, sx: Double, depthY: Double): Pair<Double, Double>? {
        val hit = groundHit(s, sx, depthY, maxRangeMeters)
        if (hit != null) return hit.first to hit.second
        if (depthY <= 0.0) return null
        var y = depthY - 0.05
        while (y > -1.0) {
            val h = groundHit(s, sx, y, maxRangeMeters)
            if (h != null) return h.first to h.second
            y -= 0.05
        }
        return bottomPoint(s, sx)
    }

    /**
     * Ground point of a bottom-edge ray, east/north metres from the aircraft. Past nadir the bottom
     * ray lands behind the aircraft and is used as is. A ray that misses the ground within maxRange
     * ends at maxRange along its ground direction, like the footprint polygon.
     */
    private fun bottomPoint(s: MapCoverageSample, sx: Double): Pair<Double, Double> {
        val hit = groundHit(s, sx, -1.0, maxRangeMeters)
        if (hit != null) return hit.first to hit.second
        val d = rayDirection(s, sx, -1.0)
        val horiz = hypot(d.first, d.second)
        val (ex, ny) = if (horiz > 1e-8) (d.first / horiz) to (d.second / horiz) else {
            val yaw = s.headingDegrees * Math.PI / 180
            sin(yaw) to cos(yaw)
        }
        return ex * maxRangeMeters to ny * maxRangeMeters
    }

    /** Processes one sample. Returns the gate result; cells are painted only for PAINT. */
    fun process(s: MapCoverageSample, grid: MapCoverageGrid, settings: MapCoverageSettings): MapCoverageGateResult {
        val gate = MapCoverageGate.evaluate(s, settings)
        val key = s.drone
        if (gate != MapCoverageGateResult.PAINT) {
            if (gate != MapCoverageGateResult.DISABLED) synchronized(this) { previous.remove(key) }
            return gate
        }
        val depthY = MapCoverageSettings.viewDepthImageY(settings.viewDepth)
        val l = farEdgePoint(s, -1.0, depthY)
        val r = farEdgePoint(s, 1.0, depthY)
        if (l == null || r == null) {
            synchronized(this) { previous.remove(key) }
            return MapCoverageGateResult.INVALID_SAMPLE
        }
        grid.setOriginIfNeeded(s.latitude, s.longitude)
        val (ax, ay) = grid.localXY(s.latitude, s.longitude)
        val bl = bottomPoint(s, -1.0)
        val br = bottomPoint(s, 1.0)
        val quad = Quad(
            (ax + l.first) to (ay + l.second), (ax + r.first) to (ay + r.second),
            (ax + br.first) to (ay + br.second), (ax + bl.first) to (ay + bl.second),
            s.timeMs,
        )
        val prev = synchronized(this) { val p = previous[key]; previous[key] = quad; p }

        val centre = groundHit(s, 0.0, 0.0)
        lastCentrePixelsPerFoot = if (centre != null)
            pixelsPerFoot(centre.third, s.horizontalFovDegrees, s.imageWidthPixels) else 0.0
        val size = grid.cellSizeMeters
        // The current painted part (bottom edge up to the View Depth line) is always painted.
        val current = quad.corners
        val polygons = mutableListOf(current)
        var broke = false
        var joined = false
        if (prev != null && s.timeMs - prev.timeMs <= maxGapMs && s.timeMs >= prev.timeMs &&
            hypot(quad.centreLeft.first - prev.centreLeft.first, quad.centreLeft.second - prev.centreLeft.second) <= maxJumpMeters
        ) {
            // Swept area: convex hull of the previous and current painted parts.
            polygons.add(convexHull(prev.corners + current))
            joined = true
        } else if (prev != null) broke = true
        lastStripBroken = broke
        // Frame interval credited as dwell. The first sample of a strip has no known interval (credited later,
        // see recordPass); an interval over MAX_DWELL_STEP_MS is a stream pause and adds no dwell.
        val rawDt = if (prev != null && s.timeMs >= prev.timeMs) (s.timeMs - prev.timeMs).toDouble() else 0.0
        val dt = if (rawDt > MAX_DWELL_STEP_MS) 0.0 else rawDt
        val unknownInterval = prev == null
        // Current frame: each cell gets this frame's interval.
        val paintedNow = paint(current, size, grid, s, ax to ay, dt, unknownInterval, null)
        if (joined && polygons.size > 1) {
            // Swept gap only: cells the footprint crossed between frames get the time it took to cross one cell.
            val moved = hypot(quad.centreLeft.first - prev!!.centreLeft.first, quad.centreLeft.second - prev.centreLeft.second)
            val transit = if (moved > 1e-6) dt * size / moved else dt
            paint(polygons[1], size, grid, s, ax to ay, min(dt, transit), false, paintedNow)
        }
        return MapCoverageGateResult.PAINT
    }

    private fun paint(polygon: List<Pair<Double, Double>>, cellSize: Double, grid: MapCoverageGrid, s: MapCoverageSample,
                      aircraft: Pair<Double, Double>, dwellMs: Double, unknownInterval: Boolean,
                      skip: HashSet<Long>?): HashSet<Long> {
        val painted = HashSet<Long>()
        val minX = floor(polygon.minOf { it.first } / cellSize).toInt()
        val maxX = floor(polygon.maxOf { it.first } / cellSize).toInt()
        val minY = floor(polygon.minOf { it.second } / cellSize).toInt()
        val maxY = floor(polygon.maxOf { it.second } / cellSize).toInt()
        if (maxX - minX >= 4000 || maxY - minY >= 4000) return painted
        val degenerate = polygon.size < 3 || polygonArea(polygon) < cellSize * cellSize * 0.01
        for (ix in minX..maxX) for (iy in minY..maxY) {
            val cx = (ix + 0.5) * cellSize; val cy = (iy + 0.5) * cellSize
            val nearEdge = polygon.indices.any { i ->
                distanceToSegment(cx, cy, polygon[i], polygon[(i + 1) % polygon.size]) <= cellSize * 0.5
            }
            val inside = nearEdge || (!degenerate && pointInPolygon(cx, cy, polygon))
            if (!inside) continue
            val ck = (ix.toLong() shl 32) xor (iy.toLong() and 0xffffffffL)
            if (skip != null && skip.contains(ck)) continue
            painted.add(ck)
            // Resolution from the slant range to this cell: nearer cells (toward the bottom edge) score higher.
            val ground = hypot(cx - aircraft.first, cy - aircraft.second)
            val slant = hypot(ground, s.aglMeters ?: 0.0)
            val ppf = pixelsPerFoot(slant, s.horizontalFovDegrees, s.imageWidthPixels)
            grid.observe(ix, iy, s.sensor, ppf, s.headingDegrees, s.sensorPackage, s.pilot, s.drone, s.timeMs, dwellMs, unknownInterval)
        }
        return painted
    }

    companion object {
        /** Pixels per foot: image width / ground width at the slant range, converted to feet. */
        fun pixelsPerFoot(slantMeters: Double, horizontalFovDegrees: Double, imageWidthPixels: Double): Double {
            if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
                org.ncssar.rid2caltopo.core.R2cNative.coveragePixelsPerFoot(slantMeters, horizontalFovDegrees, imageWidthPixels)?.let { return it }
            }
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

        private fun polygonArea(p: List<Pair<Double, Double>>): Double {
            var a = 0.0
            for (i in p.indices) {
                val (x1, y1) = p[i]; val (x2, y2) = p[(i + 1) % p.size]
                a += x1 * y2 - x2 * y1
            }
            return abs(a) / 2
        }

        /** Andrew's monotone chain convex hull. */
        internal fun convexHull(points: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
            val pts = points.distinct().sortedWith(compareBy({ it.first }, { it.second }))
            if (pts.size < 3) return pts
            fun cross(o: Pair<Double, Double>, a: Pair<Double, Double>, b: Pair<Double, Double>) =
                (a.first - o.first) * (b.second - o.second) - (a.second - o.second) * (b.first - o.first)
            val lower = mutableListOf<Pair<Double, Double>>()
            for (p in pts) {
                while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0) lower.removeAt(lower.size - 1)
                lower.add(p)
            }
            val upper = mutableListOf<Pair<Double, Double>>()
            for (p in pts.asReversed()) {
                while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0) upper.removeAt(upper.size - 1)
                upper.add(p)
            }
            return lower.dropLast(1) + upper.dropLast(1)
        }

        internal fun distanceToSegment(x: Double, y: Double, a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
            val dx = b.first - a.first; val dy = b.second - a.second
            val len2 = dx * dx + dy * dy
            val t = if (len2 > 0) max(0.0, min(1.0, ((x - a.first) * dx + (y - a.second) * dy) / len2)) else 0.0
            return hypot(x - (a.first + t * dx), y - (a.second + t * dy))
        }
    }
}
