package org.ncssar.rid2caltopo.coverage

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Bottom legend card for archived coverage GeoTIFFs. Pure Kotlin (built-in 5x7 bitmap font) so it renders
 * identically on device and in JVM unit tests. No coordinates are drawn or logged.
 */
data class MapCoverageLegendInfo(
    val deviceName: String?,
    val drones: List<String>,
    val pilots: List<String>,
    val startLocal: String,
    val finishLocal: String,
    val minPitchDegrees: Double,
    val imperial: Boolean,
    val sensors: String,
    val target: String,
    val cellSizeMeters: Double,
    val cellCount: Int,
    val bidirectional: Boolean,
    val sensorMode: CoverageSensorMode = CoverageSensorMode.VISUAL,
    /** Min Dwell (seconds) used for dwell scoring when this sheet was rendered. */
    val minDwellSeconds: Double = MapCoverageSettings.DEFAULT_MIN_DWELL_S,
) {
    companion object {
        fun build(
            deviceName: String?,
            droneDesignator: String,
            drones: List<String>,
            pilots: List<String>,
            startTimeMs: Long,
            endTimeMs: Long,
            cellSizeMeters: Double,
            grid: MapCoverageGrid,
            settings: MapCoverageSettings,
            sensorMode: CoverageSensorMode = CoverageSensorMode.VISUAL,
        ): MapCoverageLegendInfo {
            fun num(v: Double) = if (v == Math.rint(v)) v.toInt().toString() else String.format(Locale.US, "%.1f", v)
            val sensors = sensorMode.displayName
            val target = mapCoverageSensorTargetText(settings, sensorMode, MapCoverageUnits.imperialPreferred())
                .substringAfter(" - ")
            val droneList = (listOf(droneDesignator) + drones).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            return MapCoverageLegendInfo(
                deviceName = deviceName,
                drones = droneList,
                pilots = pilots.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                startLocal = MapCoverageTiffTags.localStamp(startTimeMs),
                finishLocal = MapCoverageTiffTags.localStamp(endTimeMs),
                minPitchDegrees = settings.pitchGateDegrees,
                imperial = MapCoverageUnits.imperialPreferred(),
                sensors = sensors,
                target = target,
                cellSizeMeters = cellSizeMeters,
                cellCount = grid.count,
                bidirectional = settings.bidirectional,
                sensorMode = sensorMode,
                minDwellSeconds = MapCoverageSettings.clampMinDwell(settings.minDwellSeconds),
            )
        }
    }
}

object MapCoverageLegend {
    const val GAP_PX = 20
    const val MAX_CELL_PX = 32
    const val TARGET_GRID_PX = 2048
    private const val ACRES_PER_CELL_5M = 0.0061776 // 25 m^2 in acres; scaled by cell size below

    class Raster(val width: Int, val height: Int, val pixels: ByteArray)

    /** Picks an integer upscale so small grids become legible, keeping the image within [maxDim]. */
    fun chooseCellPx(gridW: Int, gridH: Int, maxDim: Int): Int {
        if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
            org.ncssar.rid2caltopo.core.R2cNative.coverageChooseCellPx(gridW, gridH, maxDim)?.let { return it }
        }
        var k = 1
        val largest = max(gridW, gridH)
        while (k < MAX_CELL_PX && largest * (k + 1) <= TARGET_GRID_PX) k++
        while (k > 1 && (gridW * k > maxDim || gridH * k > maxDim)) k--
        return k
    }

    private fun num(v: Double) = if (v == Math.rint(v)) v.toInt().toString() else String.format(Locale.US, "%.1f", v)

    fun title(info: MapCoverageLegendInfo): String =
        info.deviceName?.trim().orEmpty().let {
            val base = if (it.isEmpty() || it == "<unknown>") "RID2Caltopo" else it
            "$base ${info.sensorMode.displayName} Coverage"
        }

    fun pitchText(deg: Double): String = "${num(deg)} deg"

    /** Two-column body rows: left column and right column. */
    fun rows(info: MapCoverageLegendInfo): List<Pair<String, String>> {
        val area = info.cellCount * info.cellSizeMeters * info.cellSizeMeters
        val areaText = if (info.imperial) String.format(Locale.US, "%.1f ac", area / 4046.8564224)
            else String.format(Locale.US, "%.2f ha", area / 10000.0)
        val cellText = MapCoverageUnits.cellSize(info.cellSizeMeters, info.imperial)
        return listOf(
            "Start: ${info.startLocal}" to if (info.target.startsWith("Target:")) "Sensor: ${info.sensors} - ${info.target}" else "Sensor: ${info.sensors} (${info.target})",
            "Finish: ${info.finishLocal}" to "",
            ("Drone: " + info.drones.joinToString(", ").ifEmpty { "unknown" }) to "Min Gimbal Pitch: ${pitchText(info.minPitchDegrees)}",
            (if (info.pilots.isNotEmpty()) "Pilot: " + info.pilots.joinToString(", ") else "") to
                "Bidirectional: ${if (info.bidirectional) "On" else "Off"}",
            "$cellText cells - ${info.cellCount} cells ($areaText)" to "Scoring: Cumulative POD",
            minDwellText(info.minDwellSeconds) to darkerGreenText(info.minDwellSeconds),
        )
    }

    /** Seconds without trailing ".0" noise: 1.5 -> "1.5", 2.0 -> "2". */
    fun minDwellText(seconds: Double): String {
        val md = MapCoverageSettings.clampMinDwell(seconds)
        return "Min Dwell: ${num(md)} s"
    }

    fun darkerGreenText(seconds: Double): String {
        val md = MapCoverageSettings.clampMinDwell(seconds)
        return "Darker green up to ${num(2 * md)} s"
    }

    /** Colour-bar entries: the score bands plus the dark green reached at 2x Min Dwell total dwell. */
    internal fun swatches(info: MapCoverageLegendInfo): List<Pair<IntArray, String>> =
        SWATCHES.map { (ratio, label) -> swatchRgb(ratio) to label } +
            listOf(darkGreenRgb() to "darker >=${num(2 * MapCoverageSettings.clampMinDwell(info.minDwellSeconds))} s dwell")

    private fun darkGreenRgb(): IntArray {
        val c = MapCoverageColor.rgba(1.0, 1.0, 1.0, 1.0)
        fun ch(v: Double) = (v * 255.0).toInt().coerceIn(0, 255)
        return intArrayOf(ch(c.r), ch(c.g), ch(c.b))
    }

    /** Flat list of all legend text, for tests. */
    fun lines(info: MapCoverageLegendInfo): List<String> =
        listOf(title(info)) + rows(info).flatMap { listOf(it.first, it.second) }.filter { it.isNotEmpty() }

    private val SWATCHES = listOf(0.25 to "<50%", 0.6 to "50-75%", 0.85 to "75-100%", 1.0 to ">=100%")

    private fun swatchRgb(ratio: Double): IntArray {
        val c = MapCoverageColor.rgba(ratio, 1.0, 1.0)
        fun ch(v: Double) = (v * 255.0).toInt().coerceIn(0, 255)
        return intArrayOf(ch(c.r), ch(c.g), ch(c.b))
    }

    /**
     * Composes the upscaled coverage raster with a legend card below it. [src] is straight RGBA.
     * Returns the composed raster; the coverage grid stays at column 0 / row 0.
     */
    fun compose(src: ByteArray, gridW: Int, gridH: Int, cellPx: Int, info: MapCoverageLegendInfo, maxDim: Int): Raster {
        val scaledW = gridW * cellPx
        val scaledH = gridH * cellPx
        val rows = rows(info)
        val titleText = title(info)

        // Legend text scale follows the output density so text stays compact on the map but sharp.
        var ls = max(2, min(6, Math.round(max(scaledW, 700) / 450.0).toInt()))
        val colGap = 3 // in ls units
        fun colWidths(sc: Int): Pair<Int, Int> {
            val l = rows.maxOf { Font.width(it.first, sc) }
            val r = rows.maxOf { Font.width(it.second, sc) }
            return l to r
        }
        fun swatchRowWidth(sc: Int): Int {
            var w = 0
            for ((_, label) in swatches(info)) w += 10 * sc + 4 * sc + Font.width(label, sc) + 8 * sc
            if (info.bidirectional) w += Font.width("Single-pass: lighter", sc)
            return w
        }
        fun cardWidth(sc: Int): Int {
            val (l, r) = colWidths(sc)
            val body = l + (if (r > 0) colGap * sc + r else 0)
            return max(max(body, swatchRowWidth(sc)), Font.width(titleText, sc + 1)) + 2 * 6 * sc + 4
        }
        fun cardHeight(sc: Int) = (9 * sc + 2 * sc) + rows.size * 9 * sc + 3 * sc + 10 * sc + 2 * 6 * sc + 4
        // Keep the card compact: shrink text if the card would be much wider than the coverage.
        while (ls > 2 && cardWidth(ls) > max(scaledW, 700) * 1.6) ls--
        while (ls > 1 && scaledH + GAP_PX + cardHeight(ls) > maxDim) ls--

        val cardW = min(cardWidth(ls), maxDim)
        val cardH = cardHeight(ls)
        val outW = min(maxDim, max(scaledW, cardW))
        val top = scaledH + GAP_PX
        val outH = min(maxDim, top + cardH)
        val px = ByteArray(outW * outH * 4)

        for (y in 0 until gridH) {
            for (x in 0 until gridW) {
                val si = (y * gridW + x) * 4
                if (src[si + 3].toInt() == 0 && src[si].toInt() == 0 && src[si + 1].toInt() == 0 && src[si + 2].toInt() == 0) continue
                for (dy in 0 until cellPx) {
                    val oy = y * cellPx + dy
                    if (oy >= outH) break
                    for (dx in 0 until cellPx) {
                        val ox = x * cellPx + dx
                        if (ox >= outW) break
                        val d = (oy * outW + ox) * 4
                        px[d] = src[si]; px[d + 1] = src[si + 1]; px[d + 2] = src[si + 2]; px[d + 3] = src[si + 3]
                    }
                }
            }
        }

        fun put(x: Int, y: Int, r: Int, g: Int, b: Int) {
            if (x < 0 || y < 0 || x >= outW || y >= outH) return
            val d = (y * outW + x) * 4
            px[d] = r.toByte(); px[d + 1] = g.toByte(); px[d + 2] = b.toByte(); px[d + 3] = 255.toByte()
        }
        fun rect(x0: Int, y0: Int, w: Int, h: Int, c: IntArray) {
            for (y in y0 until y0 + h) for (x in x0 until x0 + w) put(x, y, c[0], c[1], c[2])
        }

        val border = max(2, ls)
        val dark = intArrayOf(30, 30, 30)
        rect(0, top, cardW, cardH, dark)
        rect(border, top + border, cardW - 2 * border, cardH - 2 * border, intArrayOf(255, 255, 255))

        val pad = 6 * ls
        var y = top + pad
        Font.draw(titleText, pad, y, ls + 1) { x, yy -> put(x, yy, 20, 20, 20) }
        y += 9 * ls + 2 * ls
        val col2 = pad + colWidths(ls).first + colGap * ls
        for ((l, r) in rows) {
            if (l.isNotEmpty()) Font.draw(l, pad, y, ls) { x, yy -> put(x, yy, 20, 20, 20) }
            if (r.isNotEmpty()) Font.draw(r, col2, y, ls) { x, yy -> put(x, yy, 20, 20, 20) }
            y += 9 * ls
        }
        y += 3 * ls
        val swatch = 8 * ls
        var x = pad
        for ((c, label) in swatches(info)) {
            rect(x - 1, y - 1, swatch + 2, swatch + 2, dark)
            rect(x, y, swatch, swatch, c)
            x += swatch + 4 * ls
            Font.draw(label, x, y + (swatch - 7 * ls) / 2, ls) { xx, yy -> put(xx, yy, 20, 20, 20) }
            x += Font.width(label, ls) + 8 * ls
        }
        if (info.bidirectional) {
            Font.draw("Single-pass: lighter", x, y + (swatch - 7 * ls) / 2, ls) { xx, yy -> put(xx, yy, 90, 90, 90) }
        }
        return Raster(outW, outH, px)
    }

    /** Built-in 5x7 bitmap font. Each glyph is 7 rows; the low 5 bits of each row are pixels, MSB left. */
    object Font {
        private val G: Map<Char, LongArray> = mapOf(
            ' ' to longArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00),
            '\'' to longArrayOf(0x04, 0x04, 0x08, 0x00, 0x00, 0x00, 0x00),
            '"' to longArrayOf(0x0A, 0x0A, 0x00, 0x00, 0x00, 0x00, 0x00),
            '!' to longArrayOf(0x04, 0x04, 0x04, 0x04, 0x00, 0x04, 0x00),
            '%' to longArrayOf(0x19, 0x19, 0x02, 0x04, 0x08, 0x13, 0x13),
            '(' to longArrayOf(0x02, 0x04, 0x04, 0x04, 0x04, 0x04, 0x02),
            ')' to longArrayOf(0x08, 0x04, 0x04, 0x04, 0x04, 0x04, 0x08),
            '+' to longArrayOf(0x00, 0x04, 0x04, 0x1F, 0x04, 0x04, 0x00),
            ',' to longArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x04, 0x08),
            '-' to longArrayOf(0x00, 0x00, 0x00, 0x1F, 0x00, 0x00, 0x00),
            '.' to longArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x04),
            '/' to longArrayOf(0x01, 0x01, 0x02, 0x04, 0x08, 0x08, 0x10),
            '0' to longArrayOf(0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E),
            '1' to longArrayOf(0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E),
            '2' to longArrayOf(0x0E, 0x11, 0x01, 0x02, 0x04, 0x08, 0x1F),
            '3' to longArrayOf(0x1F, 0x02, 0x04, 0x02, 0x01, 0x11, 0x0E),
            '4' to longArrayOf(0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02),
            '5' to longArrayOf(0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E),
            '6' to longArrayOf(0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E),
            '7' to longArrayOf(0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08),
            '8' to longArrayOf(0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E),
            '9' to longArrayOf(0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C),
            ':' to longArrayOf(0x00, 0x00, 0x04, 0x00, 0x00, 0x04, 0x00),
            ';' to longArrayOf(0x00, 0x00, 0x04, 0x00, 0x00, 0x04, 0x08),
            '<' to longArrayOf(0x02, 0x04, 0x08, 0x10, 0x08, 0x04, 0x02),
            '=' to longArrayOf(0x00, 0x00, 0x1F, 0x00, 0x1F, 0x00, 0x00),
            '>' to longArrayOf(0x08, 0x04, 0x02, 0x01, 0x02, 0x04, 0x08),
            '?' to longArrayOf(0x0E, 0x11, 0x01, 0x02, 0x04, 0x00, 0x04),
            'A' to longArrayOf(0x0E, 0x11, 0x11, 0x11, 0x1F, 0x11, 0x11),
            'B' to longArrayOf(0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E),
            'C' to longArrayOf(0x0E, 0x11, 0x10, 0x10, 0x10, 0x11, 0x0E),
            'D' to longArrayOf(0x1E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x1E),
            'E' to longArrayOf(0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F),
            'F' to longArrayOf(0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x10),
            'G' to longArrayOf(0x0E, 0x11, 0x10, 0x10, 0x13, 0x11, 0x0F),
            'H' to longArrayOf(0x11, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11),
            'I' to longArrayOf(0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E),
            'J' to longArrayOf(0x07, 0x02, 0x02, 0x02, 0x02, 0x12, 0x0C),
            'K' to longArrayOf(0x11, 0x12, 0x14, 0x18, 0x14, 0x12, 0x11),
            'L' to longArrayOf(0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F),
            'M' to longArrayOf(0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11),
            'N' to longArrayOf(0x11, 0x19, 0x15, 0x13, 0x11, 0x11, 0x11),
            'O' to longArrayOf(0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E),
            'P' to longArrayOf(0x1E, 0x11, 0x11, 0x1E, 0x10, 0x10, 0x10),
            'Q' to longArrayOf(0x0E, 0x11, 0x11, 0x11, 0x15, 0x12, 0x0D),
            'R' to longArrayOf(0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11),
            'S' to longArrayOf(0x0F, 0x10, 0x10, 0x0E, 0x01, 0x01, 0x1E),
            'T' to longArrayOf(0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04),
            'U' to longArrayOf(0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E),
            'V' to longArrayOf(0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04),
            'W' to longArrayOf(0x11, 0x11, 0x11, 0x15, 0x15, 0x15, 0x0A),
            'X' to longArrayOf(0x11, 0x11, 0x0A, 0x04, 0x0A, 0x11, 0x11),
            'Y' to longArrayOf(0x11, 0x11, 0x0A, 0x04, 0x04, 0x04, 0x04),
            'Z' to longArrayOf(0x1F, 0x01, 0x02, 0x04, 0x08, 0x10, 0x1F),
            '[' to longArrayOf(0x07, 0x04, 0x04, 0x04, 0x04, 0x04, 0x07),
            ']' to longArrayOf(0x1C, 0x04, 0x04, 0x04, 0x04, 0x04, 0x1C),
            '_' to longArrayOf(0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x1F),
            'a' to longArrayOf(0x00, 0x00, 0x0E, 0x01, 0x0F, 0x11, 0x0F),
            'b' to longArrayOf(0x10, 0x10, 0x1E, 0x11, 0x11, 0x11, 0x1E),
            'c' to longArrayOf(0x00, 0x00, 0x0E, 0x10, 0x10, 0x10, 0x0E),
            'd' to longArrayOf(0x01, 0x01, 0x0F, 0x11, 0x11, 0x11, 0x0F),
            'e' to longArrayOf(0x00, 0x00, 0x0E, 0x11, 0x1F, 0x10, 0x0E),
            'f' to longArrayOf(0x06, 0x09, 0x09, 0x1C, 0x08, 0x08, 0x08),
            'g' to longArrayOf(0x00, 0x0F, 0x11, 0x11, 0x0F, 0x01, 0x0E),
            'h' to longArrayOf(0x10, 0x10, 0x1E, 0x11, 0x11, 0x11, 0x11),
            'i' to longArrayOf(0x04, 0x00, 0x04, 0x04, 0x04, 0x04, 0x04),
            'j' to longArrayOf(0x02, 0x00, 0x02, 0x02, 0x02, 0x12, 0x0C),
            'k' to longArrayOf(0x10, 0x10, 0x12, 0x14, 0x18, 0x14, 0x12),
            'l' to longArrayOf(0x0C, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E),
            'm' to longArrayOf(0x00, 0x00, 0x1A, 0x15, 0x15, 0x15, 0x15),
            'n' to longArrayOf(0x00, 0x00, 0x1E, 0x11, 0x11, 0x11, 0x11),
            'o' to longArrayOf(0x00, 0x00, 0x0E, 0x11, 0x11, 0x11, 0x0E),
            'p' to longArrayOf(0x00, 0x00, 0x1E, 0x11, 0x11, 0x1E, 0x10),
            'q' to longArrayOf(0x00, 0x00, 0x0F, 0x11, 0x11, 0x0F, 0x01),
            'r' to longArrayOf(0x00, 0x00, 0x16, 0x19, 0x10, 0x10, 0x10),
            's' to longArrayOf(0x00, 0x00, 0x0F, 0x10, 0x0E, 0x01, 0x1E),
            't' to longArrayOf(0x08, 0x08, 0x1C, 0x08, 0x08, 0x09, 0x06),
            'u' to longArrayOf(0x00, 0x00, 0x11, 0x11, 0x11, 0x13, 0x0D),
            'v' to longArrayOf(0x00, 0x00, 0x11, 0x11, 0x11, 0x0A, 0x04),
            'w' to longArrayOf(0x00, 0x00, 0x11, 0x11, 0x15, 0x15, 0x0A),
            'x' to longArrayOf(0x00, 0x00, 0x11, 0x0A, 0x04, 0x0A, 0x11),
            'y' to longArrayOf(0x00, 0x11, 0x11, 0x11, 0x0F, 0x01, 0x0E),
            'z' to longArrayOf(0x00, 0x00, 0x1F, 0x02, 0x04, 0x08, 0x1F),
        )

        private fun normalize(c: Char): Char = when (c) {
            '\u00b7', '\u2022' -> '-'
            '\u2013', '\u2014', '\u2015' -> '-'
            '\u2018', '\u2019', '\u201A', '\u201B', '\u02BC', '\u2032' -> '\''
            '\u201C', '\u201D', '\u201E', '\u2033' -> '"'
            '\u00A0', '\u2007', '\u202F', '\u2009' -> ' '
            '\u2265' -> '>'
            else -> if (c.code in 32..126) c else '?' 
        }

        private fun glyph(c: Char): LongArray = G[normalize(c)] ?: G['?']!!

        fun width(text: String, scale: Int): Int = if (text.isEmpty()) 0 else text.length * 6 * scale - scale

        fun draw(text: String, x0: Int, y0: Int, scale: Int, plot: (Int, Int) -> Unit) {
            var cx = x0
            for (raw in text) {
                val c = normalize(raw)
                val g = glyph(c)
                for (row in 0 until 7) {
                    val bits = g[row]
                    for (col in 0 until 5) {
                        if ((bits shr (4 - col)) and 1L == 1L) {
                            for (dy in 0 until scale) for (dx in 0 until scale) plot(cx + col * scale + dx, y0 + row * scale + dy)
                        }
                    }
                }
                cx += 6 * scale
            }
        }
    }
}

/** Preferred display units for coverage text. Grid storage stays in meters. */
object MapCoverageUnits {
    /** Reads the app's preferred units; defaults to imperial when unavailable (e.g. JVM tests). */
    fun imperialPreferred(): Boolean = runCatching {
        org.ncssar.rid2caltopo.data.Units.current == org.ncssar.rid2caltopo.data.DisplayUnits.IMPERIAL
    }.getOrDefault(true)

    /** Cell size in preferred units, matching the app's length formatting (whole units), e.g. "16 ft" or "5 m". */
    fun cellSize(meters: Double, imperial: Boolean): String {
        if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
            org.ncssar.rid2caltopo.core.R2cNative.coverageCellSizeText(meters, imperial)?.let { return it }
        }
        val v = if (imperial) meters / 0.3048 else meters
        return "${Math.round(v)} ${if (imperial) "ft" else "m"}"
    }
}
