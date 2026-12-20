package org.ncssar.rid2caltopo.coverage

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.DeflaterOutputStream
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * Pure-Kotlin classic RGBA GeoTIFF writer (EPSG:3857 Web Mercator, Deflate compression) for map
 * coverage shading. Matches docs/design/MAP_COVERAGE.md and MappingGeoTiff conventions so CalTopo
 * autoplaces the map sheet without manual alignment.
 *
 * Contains coverage shading only: unsearched pixels are fully transparent (0, 0, 0, 0); no labels,
 * assignment boundaries, or CalTopo artifacts are burned in. No coordinates are logged.
 */
object MapCoverageGeoTiff {
    const val EPSG_WEB_MERCATOR = 3857
    const val MAX_DIMENSION = 8192
    const val ROWS_PER_STRIP = 64
    const val SINGLE_DIRECTION_ALPHA = 0.27
    private const val EARTH_RADIUS = 6378137.0
    private const val MAX_MERCATOR_LAT = 85.05112878

    data class EncodedGeoTiff(
        val bytes: ByteArray,
        val width: Int,
        val height: Int,
        val pixelScaleMeters: Double,
        val minMercX: Double,
        val minMercY: Double,
        val maxMercX: Double,
        val maxMercY: Double,
        val cellCount: Int,
    )

    internal fun lonToMercX(lonDeg: Double): Double = EARTH_RADIUS * Math.toRadians(lonDeg)

    internal fun latToMercY(latDeg: Double): Double {
        val clamped = latDeg.coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT)
        return EARTH_RADIUS * ln(tan(PI / 4.0 + Math.toRadians(clamped) / 2.0))
    }

    /** Computes straight RGBA bytes (0..255) for one cell, or null when unsearched. */
    fun cellRgbaBytes(cell: MapCoverageCell, settings: MapCoverageSettings): IntArray? {
        val visible = maxOf(cell.bestPixelsPerFoot[0], cell.bestPixelsPerFoot[1])
        val ir = cell.bestPixelsPerFoot[2]
        val vRatio = if (settings.requiredPixelsPerFoot > 0) visible / settings.requiredPixelsPerFoot else 0.0
        val irRatio = if (settings.requiredIRPixelsPerFoot > 0) ir / settings.requiredIRPixelsPerFoot else 0.0
        if (!(maxOf(irRatio, vRatio) > 0.0)) return null
        val passes = cell.scoringPasses()
        val pod = maxOf(
            if (visible > 0) MapCoveragePod.cumulative(passes, settings.requiredPixelsPerFoot) else 0.0,
            if (ir > 0) MapCoveragePod.cumulative(passes, settings.requiredIRPixelsPerFoot) else 0.0,
        )
        val scored = MapCoveragePod.colorRatio(pod)
        val ratio = if (scored > 0) scored else 0.01
        val maxAlpha = if (settings.bidirectional && !cell.bidirectionalCovered) {
            SINGLE_DIRECTION_ALPHA
        } else {
            MapCoverageColor.DEFAULT_ALPHA
        }
        val minAlpha = min(MapCoverageController.MIN_SHADING_ALPHA, maxAlpha)
        val alpha = minAlpha + (maxAlpha - minAlpha) * min(1.0, ratio)
        val c = MapCoverageColor.rgba(ratio, 1.0, alpha)
        fun ch(v: Double) = (v * 255.0).toInt().coerceIn(0, 255)
        return intArrayOf(ch(c.r), ch(c.g), ch(c.b), ch(c.a))
    }

    /** Encodes the coverage grid into a classic little-endian RGBA Deflate GeoTIFF in EPSG:3857. */
    fun encode(
        grid: MapCoverageGrid,
        settings: MapCoverageSettings,
        description: String = "R2C map coverage",
        metadata: MapCoverageTiffMetadata? = null,
        legend: MapCoverageLegendInfo? = null,
    ): EncodedGeoTiff {
        val snapshot = grid.snapshotCells()
        require(grid.hasOrigin && snapshot.isNotEmpty()) { "No coverage cells to export." }
        val size = grid.cellSizeMeters
        require(size > 0.0 && size.isFinite()) { "Invalid cell size." }

        val rad = PI / 180.0
        val latScale = EARTH_RADIUS * rad
        val cosOrigin = cos(grid.originLatitude * rad).coerceAtLeast(1e-6)
        val lonScale = EARTH_RADIUS * rad * cosOrigin

        fun cellMercBounds(ix: Int, iy: Int): DoubleArray {
            val x0 = ix * size
            val y0 = iy * size
            val latS = grid.originLatitude + y0 / latScale
            val latN = grid.originLatitude + (y0 + size) / latScale
            val lonW = grid.originLongitude + x0 / lonScale
            val lonE = grid.originLongitude + (x0 + size) / lonScale
            return doubleArrayOf(lonToMercX(lonW), latToMercY(latS), lonToMercX(lonE), latToMercY(latN))
        }

        var minMx = Double.POSITIVE_INFINITY
        var minMy = Double.POSITIVE_INFINITY
        var maxMx = Double.NEGATIVE_INFINITY
        var maxMy = Double.NEGATIVE_INFINITY
        val shaded = ArrayList<Pair<DoubleArray, IntArray>>(snapshot.size)
        for ((ix, iy, cell) in snapshot) {
            val rgba = cellRgbaBytes(cell, settings) ?: continue
            val b = cellMercBounds(ix, iy)
            if (b[0] < minMx) minMx = b[0]
            if (b[1] < minMy) minMy = b[1]
            if (b[2] > maxMx) maxMx = b[2]
            if (b[3] > maxMy) maxMy = b[3]
            shaded.add(b to rgba)
        }
        require(shaded.isNotEmpty()) { "No shaded coverage cells to export." }

        var pixelScale = size / cosOrigin
        val spanX = max(pixelScale, maxMx - minMx)
        val spanY = max(pixelScale, maxMy - minMy)
        var width = ceil(spanX / pixelScale).toInt().coerceAtLeast(1)
        var height = ceil(spanY / pixelScale).toInt().coerceAtLeast(1)
        if (width > MAX_DIMENSION || height > MAX_DIMENSION) {
            val factor = max(width.toDouble() / MAX_DIMENSION, height.toDouble() / MAX_DIMENSION)
            pixelScale *= factor
            width = ceil(spanX / pixelScale).toInt().coerceIn(1, MAX_DIMENSION)
            height = ceil(spanY / pixelScale).toInt().coerceIn(1, MAX_DIMENSION)
        }

        val originMx = minMx
        val originMy = maxMy
        val pixels = ByteArray(width * height * 4) // initialized to transparent (0,0,0,0)

        for ((b, rgba) in shaded) {
            val px0 = floor((b[0] - originMx) / pixelScale).toInt().coerceIn(0, width - 1)
            val px1 = (ceil((b[2] - originMx) / pixelScale).toInt() - 1).coerceIn(px0, width - 1)
            val py0 = floor((originMy - b[3]) / pixelScale).toInt().coerceIn(0, height - 1)
            val py1 = (ceil((originMy - b[1]) / pixelScale).toInt() - 1).coerceIn(py0, height - 1)
            val r = rgba[0].toByte()
            val g = rgba[1].toByte()
            val bl = rgba[2].toByte()
            val a = rgba[3].toByte()
            for (py in py0..py1) {
                val rowOff = py * width * 4
                for (px in px0..px1) {
                    val o = rowOff + px * 4
                    pixels[o] = r
                    pixels[o + 1] = g
                    pixels[o + 2] = bl
                    pixels[o + 3] = a
                }
            }
        }

        var outPixels = pixels
        var outWidth = width
        var outHeight = height
        var outScale = pixelScale
        if (legend != null) {
            val cellPx = MapCoverageLegend.chooseCellPx(width, height, MAX_DIMENSION)
            val composed = MapCoverageLegend.compose(pixels, width, height, cellPx, legend, MAX_DIMENSION)
            outPixels = composed.pixels
            outWidth = composed.width
            outHeight = composed.height
            outScale = pixelScale / cellPx
        }

        val tiffBytes = buildClassicRgbaGeoTiff(
            pixels = outPixels,
            width = outWidth,
            height = outHeight,
            pixelScaleMeters = outScale,
            originMercX = originMx,
            originMercY = originMy,
            description = description,
            metadata = metadata,
        )
        return EncodedGeoTiff(
            bytes = tiffBytes,
            width = outWidth,
            height = outHeight,
            pixelScaleMeters = outScale,
            minMercX = originMx,
            minMercY = originMy - outHeight * outScale,
            maxMercX = originMx + outWidth * outScale,
            maxMercY = originMy,
            cellCount = shaded.size,
        )
    }

    /** Writes an encoded GeoTIFF atomically via a temporary file. */
    fun writeToFile(encoded: EncodedGeoTiff, destination: File) {
        destination.parentFile?.mkdirs()
        val tmp = File(destination.parentFile, destination.name + ".tmp")
        tmp.writeBytes(encoded.bytes)
        if (!tmp.renameTo(destination)) {
            destination.writeBytes(encoded.bytes)
            tmp.delete()
        }
    }

    private fun buildClassicRgbaGeoTiff(
        pixels: ByteArray,
        width: Int,
        height: Int,
        pixelScaleMeters: Double,
        originMercX: Double,
        originMercY: Double,
        description: String?,
        metadata: MapCoverageTiffMetadata? = null,
    ): ByteArray {
        val rowsPerStrip = min(ROWS_PER_STRIP, height).coerceAtLeast(1)
        val stripCount = (height + rowsPerStrip - 1) / rowsPerStrip
        val compressedStrips = ArrayList<ByteArray>(stripCount)
        val rowBytes = width * 4
        for (s in 0 until stripCount) {
            val startRow = s * rowsPerStrip
            val rows = min(rowsPerStrip, height - startRow)
            val baos = ByteArrayOutputStream(rows * rowBytes / 4 + 64)
            DeflaterOutputStream(baos).use { def ->
                def.write(pixels, startRow * rowBytes, rows * rowBytes)
            }
            compressedStrips.add(baos.toByteArray())
        }

        fun shorts(vararg v: Int): ByteArray =
            ByteBuffer.allocate(v.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { v.forEach { putShort(it.toShort()) } }.array()
        fun longs(vararg v: Int): ByteArray =
            ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { v.forEach { putInt(it) } }.array()
        fun doubles(vararg v: Double): ByteArray =
            ByteBuffer.allocate(v.size * 8).order(ByteOrder.LITTLE_ENDIAN).apply { v.forEach { putDouble(it) } }.array()

        val entries = sortedMapOf<Int, Pair<Int, ByteArray>>()
        fun tag(id: Int, type: Int, data: ByteArray) { entries[id] = type to data }

        tag(256, 4, longs(width))                         // ImageWidth
        tag(257, 4, longs(height))                        // ImageLength
        tag(258, 3, shorts(8, 8, 8, 8))                   // BitsPerSample
        tag(259, 3, shorts(8))                            // Compression = Deflate (zlib)
        tag(262, 3, shorts(2))                            // PhotometricInterpretation = RGB
        fun asciiTag(id: Int, text: String, maxChars: Int) {
            val ascii = text.filter { it.code in 32..126 }.take(maxChars).toByteArray(Charsets.US_ASCII) + 0.toByte()
            // Odd-length values get a second NUL so the next value stays word-aligned; count includes one NUL.
            tag(id, 2, if (ascii.size % 2 == 0) ascii else ascii + 0.toByte())
        }
        (metadata?.imageDescription ?: description)?.takeIf { it.isNotBlank() }?.let { asciiTag(270, it, 900) }
        metadata?.let { m ->
            m.software.takeIf { it.isNotBlank() }?.let { asciiTag(305, it, 100) }
            m.dateTimeLocal.takeIf { it.length == 19 }?.let { tag(306, 2, it.toByteArray(Charsets.US_ASCII) + 0.toByte()) }
            m.artist.takeIf { it.isNotBlank() }?.let { asciiTag(315, it, 200) }
        }
        tag(273, 4, longs(*IntArray(stripCount)))         // StripOffsets (patched below)
        tag(274, 3, shorts(1))                            // Orientation = TopLeft
        tag(277, 3, shorts(4))                            // SamplesPerPixel = 4 (RGBA)
        tag(278, 4, longs(rowsPerStrip))                  // RowsPerStrip
        tag(279, 4, longs(*IntArray(stripCount)))         // StripByteCounts (patched below)
        tag(284, 3, shorts(1))                            // PlanarConfiguration = Chunky
        tag(338, 3, shorts(2))                            // ExtraSamples = Unassociated Alpha
        tag(33550, 12, doubles(pixelScaleMeters, pixelScaleMeters, 0.0)) // ModelPixelScaleTag
        tag(33922, 12, doubles(0.0, 0.0, 0.0, originMercX, originMercY, 0.0)) // ModelTiepointTag
        tag(34735, 3, shorts(                             // GeoKeyDirectoryTag: EPSG:3857 Projected, PixelIsArea
            1, 1, 0, 3,
            1024, 0, 1, 1,
            1025, 0, 1, 1,
            3072, 0, 1, EPSG_WEB_MERCATOR,
        ))

        val ifdBase = 8 + 2 + entries.size * 12 + 4
        val extraSize = entries.values.sumOf { if (it.second.size > 4) it.second.size else 0 }
        var dataOffset = ifdBase + extraSize
        if (dataOffset % 2 != 0) dataOffset++

        val stripOffsets = IntArray(stripCount)
        val stripCounts = IntArray(stripCount)
        var cursor = dataOffset
        for (i in 0 until stripCount) {
            stripOffsets[i] = cursor
            stripCounts[i] = compressedStrips[i].size
            cursor += compressedStrips[i].size
            if (cursor % 2 != 0) cursor++
        }
        entries[273] = 4 to longs(*stripOffsets)
        entries[279] = 4 to longs(*stripCounts)

        val out = ByteBuffer.allocate(cursor).order(ByteOrder.LITTLE_ENDIAN)
        out.put('I'.code.toByte()).put('I'.code.toByte())
        out.putShort(42.toShort())
        out.putInt(8)
        out.putShort(entries.size.toShort())

        var extraCursor = ifdBase
        for ((id, pair) in entries) {
            val (type, data) = pair
            val unitBytes = when (type) { 2 -> 1; 3 -> 2; 12 -> 8; else -> 4 }
            val count = data.size / unitBytes
            out.putShort(id.toShort()).putShort(type.toShort()).putInt(count)
            if (data.size <= 4) {
                out.put(data)
                repeat(4 - data.size) { out.put(0.toByte()) }
            } else {
                out.putInt(extraCursor)
                System.arraycopy(data, 0, out.array(), extraCursor, data.size)
                extraCursor += data.size
            }
        }
        out.putInt(0) // next IFD = 0

        for (i in 0 until stripCount) {
            val strip = compressedStrips[i]
            System.arraycopy(strip, 0, out.array(), stripOffsets[i], strip.size)
        }
        return out.array()
    }
}

/** Standard TIFF metadata written into archived coverage GeoTIFFs. No coordinates. */
data class MapCoverageTiffMetadata(
    val imageDescription: String,
    val software: String,
    /** TIFF DateTime, "YYYY:MM:DD HH:MM:SS", local time (TIFF convention). */
    val dateTimeLocal: String,
    val artist: String,
)

object MapCoverageTiffTags {
    fun softwareName(versionName: String = runCatching { org.ncssar.rid2caltopo.BuildConfig.VERSION_NAME }.getOrDefault("")): String =
        if (versionName.isBlank()) "RID2Caltopo" else "RID2Caltopo ${versionName.trim()}"

    private fun num(v: Double): String = if (v == Math.rint(v)) v.toInt().toString() else String.format(Locale.US, "%.1f", v)

    private fun local(ms: Long, pattern: String, zone: TimeZone): String =
        SimpleDateFormat(pattern, Locale.US).apply { timeZone = zone }.format(Date(ms))

    /** Local time range for titles and descriptions, e.g. "19Dec 9:24 AM PST" or "19Dec 9:24–9:31 AM PST". */
    /** Single local timestamp with zone, e.g. "19Dec 9:24 AM PST". */
    fun localStamp(ms: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val abbrev = zone.getDisplayName(zone.inDaylightTime(Date(ms)), TimeZone.SHORT, Locale.US)
        return "${local(ms, "ddMMM h:mm a", zone)} $abbrev"
    }

    fun localRange(startMs: Long, endMs: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val day = SimpleDateFormat("ddMMM", Locale.US).apply { timeZone = zone }
        val sameDay = day.format(Date(startMs)) == day.format(Date(endMs))
        val startPat = if (sameDay && local(startMs, "a", zone) == local(endMs, "a", zone)) "h:mm" else "h:mm a"
        val start = "${day.format(Date(startMs))} ${local(startMs, startPat, zone)}"
        val end = if (sameDay) local(endMs, "h:mm a", zone) else "${day.format(Date(endMs))} ${local(endMs, "h:mm a", zone)}"
        val abbrev = zone.getDisplayName(zone.inDaylightTime(Date(endMs)), TimeZone.SHORT, Locale.US)
        return "$start\u2013$end $abbrev"
    }

    fun build(
        droneDesignator: String,
        drones: List<String>,
        pilots: List<String>,
        startTimeMs: Long,
        endTimeMs: Long,
        cellSizeMeters: Double,
        cellCount: Int,
        settings: MapCoverageSettings,
        imperial: Boolean = MapCoverageUnits.imperialPreferred(),
        software: String = softwareName(),
        zone: TimeZone = TimeZone.getDefault(),
        sensorMode: CoverageSensorMode = CoverageSensorMode.VISUAL,
    ): MapCoverageTiffMetadata {
        val droneList = (listOf(droneDesignator) + drones).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val pilotList = pilots.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val desc = buildString {
            append("R2C map coverage. Drone: ").append(droneList.joinToString(", ").ifEmpty { "unknown" })
            if (pilotList.isNotEmpty()) append(". Pilot: ").append(pilotList.joinToString(", "))
            append(". Start: ").append(localStamp(startTimeMs, zone))
            append(". Finish: ").append(localStamp(endTimeMs, zone))
            append(". Cell size: ").append(MapCoverageUnits.cellSize(cellSizeMeters, imperial)).append(". Cells: ").append(cellCount)
            append(". Min gimbal pitch: ").append(num(settings.pitchGateDegrees)).append(" deg")
            append(". ").append(mapCoverageSensorTargetText(settings, sensorMode, imperial))
            append(". Bidirectional: ").append(if (settings.bidirectional) "on" else "off")
            append(". Scoring: Cumulative POD across distinct passes. Color scale: red <50%, orange 50-75%, yellow 75-100%, green >=100%")
            if (settings.bidirectional) append("; lighter hatched = one direction only")
            append(".")
        }
        return MapCoverageTiffMetadata(
            imageDescription = desc,
            software = software,
            dateTimeLocal = local(endTimeMs, "yyyy:MM:dd HH:mm:ss", zone),
            artist = pilotList.joinToString(", ").ifEmpty { "RID2Caltopo" },
        )
    }
}

/**
 * Metadata for one archived coverage snapshot. Associates coverage with its droneDesignator and
 * date/time range so Reset can warn about unarchived work and Restore can list archives per incident.
 */
data class MapCoverageArchiveEntry(
    @SerializedName("archiveId")
    val archiveId: String,
    @SerializedName("incidentId")
    val incidentId: String,
    @SerializedName("droneDesignator")
    val droneDesignator: String,
    @SerializedName("drones")
    val drones: List<String>,
    @SerializedName("pilots")
    val pilots: List<String>,
    @SerializedName("startTimeMs")
    val startTimeMs: Long,
    @SerializedName("endTimeMs")
    val endTimeMs: Long,
    @SerializedName("archivedAtMs")
    val archivedAtMs: Long,
    @SerializedName("cellCount")
    val cellCount: Int,
    @SerializedName("geoTiffFileName")
    val geoTiffFileName: String,
    @SerializedName("gridFileName")
    val gridFileName: String,
    @SerializedName("geoTiffBytes")
    val geoTiffBytes: Long,
    @SerializedName("publishedAtMs")
    val publishedAtMs: Long? = null,
    /** CalTopo MapGeoImage id of this device's coverage sheet, and the map it was published to. */
    @SerializedName("publishedSheetId")
    val publishedSheetId: String? = null,
    @SerializedName("publishedMapId")
    val publishedMapId: String? = null,
    /** "visual" or "ir"; null in archives saved before separate Visual/IR coverage (inferred from the grid). */
    @SerializedName("sensorMode")
    val sensorMode: String? = null,
)

/** Per-incident archive store under `<cluesDir>/coverage-archives/<safe-incident>/`. */
object MapCoverageArchiveStore {
    private val gson = Gson()

    private fun safeName(raw: String, fallback: String): String {
        val cleaned = raw.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("").trim('_')
        return cleaned.ifEmpty { fallback }
    }

    fun archivesDirectory(cluesDirectory: File, incidentId: String): File =
        File(File(cluesDirectory, "coverage-archives"), safeName(incidentId, "default"))

    fun geoTiffFile(cluesDirectory: File, entry: MapCoverageArchiveEntry): File =
        File(archivesDirectory(cluesDirectory, entry.incidentId), entry.geoTiffFileName)

    fun gridFile(cluesDirectory: File, entry: MapCoverageArchiveEntry): File =
        File(archivesDirectory(cluesDirectory, entry.incidentId), entry.gridFileName)

    fun metaFile(cluesDirectory: File, entry: MapCoverageArchiveEntry): File =
        File(archivesDirectory(cluesDirectory, entry.incidentId), "${entry.archiveId}.meta.json")

    private fun utcStamp(ms: Long): String {
        val fmt = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(ms))
    }

    /** Archives the grid as a GeoTIFF (.tif), restorable grid (.grid.json), and metadata (.meta.json). */
    fun archive(
        grid: MapCoverageGrid,
        settings: MapCoverageSettings,
        cluesDirectory: File,
        incidentId: String,
        droneDesignator: String,
        startTimeMs: Long?,
        endTimeMs: Long?,
        archivedAtMs: Long = System.currentTimeMillis(),
        sensorMode: CoverageSensorMode = CoverageSensorMode.VISUAL,
    ): MapCoverageArchiveEntry {
        val cells = grid.snapshotCells()
        require(grid.hasOrigin && cells.isNotEmpty()) { "No coverage recorded to archive." }

        val drones = cells.flatMap { it.third.drones }.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        val pilots = cells.flatMap { it.third.pilots }.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
        val primaryDrone = droneDesignator.trim().ifEmpty { drones.firstOrNull() ?: "unknown" }
        val effectiveStart = startTimeMs ?: archivedAtMs
        val effectiveEnd = max(effectiveStart, endTimeMs ?: archivedAtMs)

        val dir = archivesDirectory(cluesDirectory, incidentId)
        dir.mkdirs()

        val id = "${safeName(primaryDrone, "drone")}_${utcStamp(effectiveStart)}_${utcStamp(effectiveEnd)}_$archivedAtMs" +
            (if (sensorMode == CoverageSensorMode.IR) "_ir" else "")
        val tifName = "$id.tif"
        val gridName = "$id.grid.json"

        val encoded = MapCoverageGeoTiff.encode(
            grid = grid,
            settings = settings,
            description = "R2C map coverage $primaryDrone",
            metadata = MapCoverageTiffTags.build(
                droneDesignator = primaryDrone,
                drones = drones,
                pilots = pilots,
                startTimeMs = effectiveStart,
                endTimeMs = effectiveEnd,
                cellSizeMeters = grid.cellSizeMeters,
                cellCount = grid.count,
                settings = settings,
                sensorMode = sensorMode,
            ),
            legend = MapCoverageLegendInfo.build(
                deviceName = runCatching { org.ncssar.rid2caltopo.app.R2CActivity.MyDeviceName }.getOrNull(),
                droneDesignator = primaryDrone,
                drones = drones,
                pilots = pilots,
                startTimeMs = effectiveStart,
                endTimeMs = effectiveEnd,
                cellSizeMeters = grid.cellSizeMeters,
                grid = grid,
                settings = settings,
                sensorMode = sensorMode,
            ),
        )
        val tifFile = File(dir, tifName)
        MapCoverageGeoTiff.writeToFile(encoded, tifFile)

        val gFile = File(dir, gridName)
        writeAtomically(gFile, grid.encoded())

        val entry = MapCoverageArchiveEntry(
            archiveId = id,
            incidentId = incidentId,
            droneDesignator = primaryDrone,
            drones = if (drones.isEmpty()) listOf(primaryDrone) else drones,
            pilots = pilots,
            startTimeMs = effectiveStart,
            endTimeMs = effectiveEnd,
            archivedAtMs = archivedAtMs,
            cellCount = grid.count,
            geoTiffFileName = tifName,
            gridFileName = gridName,
            geoTiffBytes = encoded.bytes.size.toLong(),
            publishedAtMs = null,
            sensorMode = sensorMode.key,
        )
        writeAtomically(File(dir, "$id.meta.json"), gson.toJson(entry))
        return entry
    }

    /** Lists archived coverage entries for an incident, newest first. */
    fun list(cluesDirectory: File, incidentId: String): List<MapCoverageArchiveEntry> {
        val dir = archivesDirectory(cluesDirectory, incidentId)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".meta.json") } ?: return emptyList()
        return files.mapNotNull { f ->
            runCatching { gson.fromJson(MapCoverageJsonCompat.archiveMeta(f.readText()), MapCoverageArchiveEntry::class.java) }.getOrNull()
        }.sortedWith(compareByDescending<MapCoverageArchiveEntry> { it.archivedAtMs }.thenByDescending { it.endTimeMs })
    }

    /**
     * Re-renders an archived entry's GeoTIFF from its saved grid snapshot so the current writer
     * (including the bottom legend card) is always used, even for archives saved by older builds.
     * The archive id, file name and metadata entry are unchanged. Returns the GeoTIFF file, or the
     * existing file if the grid snapshot cannot be loaded.
     */
    fun refreshGeoTiff(cluesDirectory: File, entry: MapCoverageArchiveEntry, settings: MapCoverageSettings): File {
        val tif = geoTiffFile(cluesDirectory, entry)
        val g = MapCoverageGrid()
        val mode = sensorModeOf(cluesDirectory, entry)
        val loaded = try { loadGrid(g, cluesDirectory, entry) } catch (e: Exception) { false }
        if (!loaded || !g.hasOrigin || g.count == 0) return tif
        try {
            val encoded = MapCoverageGeoTiff.encode(
                grid = g,
                settings = settings,
                description = "R2C map coverage ${entry.droneDesignator}",
                metadata = MapCoverageTiffTags.build(
                    droneDesignator = entry.droneDesignator,
                    drones = entry.drones,
                    pilots = entry.pilots,
                    startTimeMs = entry.startTimeMs,
                    endTimeMs = entry.endTimeMs,
                    cellSizeMeters = g.cellSizeMeters,
                    cellCount = g.count,
                    settings = settings,
                    sensorMode = sensorModeOf(cluesDirectory, entry),
                ),
                legend = MapCoverageLegendInfo.build(
                    deviceName = runCatching { org.ncssar.rid2caltopo.app.R2CActivity.MyDeviceName }.getOrNull(),
                    droneDesignator = entry.droneDesignator,
                    drones = entry.drones,
                    pilots = entry.pilots,
                    startTimeMs = entry.startTimeMs,
                    endTimeMs = entry.endTimeMs,
                    cellSizeMeters = g.cellSizeMeters,
                    grid = g,
                    settings = settings,
                    sensorMode = sensorModeOf(cluesDirectory, entry),
                ),
            )
            MapCoverageGeoTiff.writeToFile(encoded, tif)
        } catch (e: Exception) {
            // Keep the existing file if re-rendering fails.
        }
        return tif
    }

    /** Loads a previously archived grid snapshot into [grid]. */
    fun loadGrid(grid: MapCoverageGrid, cluesDirectory: File, entry: MapCoverageArchiveEntry): Boolean =
        loadGrid(grid, cluesDirectory, entry, null)

    /**
     * Loads an archived grid. For a legacy archive without sensorMode that mixes visible and IR cells, only the
     * cells of [mode] are loaded.
     */
    fun loadGrid(grid: MapCoverageGrid, cluesDirectory: File, entry: MapCoverageArchiveEntry, mode: CoverageSensorMode?): Boolean {
        val f = gridFile(cluesDirectory, entry)
        if (!f.isFile) return false
        grid.load(f.readText())
        if (mode != null && entry.sensorMode.isNullOrBlank()) {
            val v = MapCoverageGrid(); val ir = MapCoverageGrid()
            grid.splitLegacy(v, ir)
            grid.copyFrom(if (mode == CoverageSensorMode.IR) ir else v)
        }
        return true
    }

    /** Archive sensor mode: stored sensorMode, else inferred from the grid (IR only if only IR cells were recorded). */
    fun sensorModeOf(cluesDirectory: File, entry: MapCoverageArchiveEntry): CoverageSensorMode {
        CoverageSensorMode.fromKey(entry.sensorMode)?.let { return it }
        val g = MapCoverageGrid()
        val ok = try { val f = gridFile(cluesDirectory, entry); if (f.isFile) { g.load(f.readText()); true } else false } catch (e: Exception) { false }
        return if (ok) g.inferredSensorMode() else CoverageSensorMode.VISUAL
    }

    /** Marks an archived entry as published/exported and updates its metadata file. */
    fun markPublished(
        cluesDirectory: File,
        entry: MapCoverageArchiveEntry,
        publishedAtMs: Long = System.currentTimeMillis(),
        sheetId: String? = entry.publishedSheetId,
        mapId: String? = entry.publishedMapId,
    ): MapCoverageArchiveEntry {
        val updated = entry.copy(publishedAtMs = publishedAtMs, publishedSheetId = sheetId, publishedMapId = mapId)
        val f = metaFile(cluesDirectory, updated)
        f.parentFile?.mkdirs()
        writeAtomically(f, gson.toJson(updated))
        return updated
    }

    /** Clears the published mark and stored sheet id after the sheet is removed from CalTopo. */
    fun clearPublished(cluesDirectory: File, entry: MapCoverageArchiveEntry): MapCoverageArchiveEntry {
        val updated = entry.copy(publishedAtMs = null, publishedSheetId = null, publishedMapId = null)
        val f = metaFile(cluesDirectory, updated)
        f.parentFile?.mkdirs()
        writeAtomically(f, gson.toJson(updated))
        return updated
    }

    private fun writeAtomically(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.writeText(text)
            tmp.delete()
        }
    }
}

/** Display label for the Restore picker: droneDesignator + local date/time range + cell count. No coordinates. */
object MapCoverageArchiveLabel {
    fun format(entry: MapCoverageArchiveEntry, zone: TimeZone = TimeZone.getDefault(), nowMs: Long = System.currentTimeMillis()): String =
        format(entry, CoverageSensorMode.fromKey(entry.sensorMode) ?: CoverageSensorMode.VISUAL, zone, nowMs)

    fun format(entry: MapCoverageArchiveEntry, mode: CoverageSensorMode, zone: TimeZone = TimeZone.getDefault(), nowMs: Long = System.currentTimeMillis()): String {
        val now = java.util.Calendar.getInstance(zone).apply { timeInMillis = nowMs }
        val start = java.util.Calendar.getInstance(zone).apply { timeInMillis = entry.startTimeMs }
        val end = java.util.Calendar.getInstance(zone).apply { timeInMillis = entry.endTimeMs }
        fun sameDay(a: java.util.Calendar, b: java.util.Calendar) =
            a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR) &&
                a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR)
        fun fmt(pattern: String, ms: Long) = SimpleDateFormat(pattern, Locale.US).apply { timeZone = zone }.format(Date(ms))
        val day = if (sameDay(start, now)) "" else fmt(if (start.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR)) "MMM d, " else "MMM d, yyyy, ", entry.startTimeMs)
        val range = if (sameDay(start, end)) {
            day + fmt("h:mm", entry.startTimeMs) + "\u2013" + fmt("h:mm a", entry.endTimeMs)
        } else {
            day + fmt("h:mm a", entry.startTimeMs) + " \u2013 " + fmt("MMM d, h:mm a", entry.endTimeMs)
        }
        return "${entry.droneDesignator} \u00b7 $range (${entry.cellCount} cells) \u00b7 ${mode.displayName}"
    }
}

/**
 * Ready-to-publish coverage GeoTIFF package. Used for local share/export now and structured to plug
 * directly into a future CalTopo MapSheet upload endpoint once verified.
 */
data class MapCoveragePublishRequest(
    val incidentId: String,
    val archiveId: String,
    val droneDesignator: String,
    val title: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val geoTiffFile: File,
    val byteCount: Long,
    val cellCount: Int,
    val contentType: String = "image/tiff",
    val epsg: Int = MapCoverageGeoTiff.EPSG_WEB_MERCATOR,
) {
    companion object {
        fun build(entry: MapCoverageArchiveEntry, geoTiffFile: File): MapCoveragePublishRequest {
            require(geoTiffFile.isFile && geoTiffFile.length() > 0L) { "Archived GeoTIFF file is missing." }
            val range = MapCoverageTiffTags.localRange(entry.startTimeMs, entry.endTimeMs)
            return MapCoveragePublishRequest(
                incidentId = entry.incidentId,
                archiveId = entry.archiveId,
                droneDesignator = entry.droneDesignator,
                title = "Coverage - ${entry.droneDesignator} ($range)",
                startTimeMs = entry.startTimeMs,
                endTimeMs = entry.endTimeMs,
                geoTiffFile = geoTiffFile,
                byteCount = geoTiffFile.length(),
                cellCount = entry.cellCount,
            )
        }
    }
}
