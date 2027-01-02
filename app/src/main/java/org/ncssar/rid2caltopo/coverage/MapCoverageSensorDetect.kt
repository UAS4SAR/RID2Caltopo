package org.ncssar.rid2caltopo.coverage

import kotlin.math.abs
import kotlin.math.tan

/**
 * Visual vs IR auto-detection from DJI type-245 SEI tag-10 optics.
 *
 * Tag 10 carries the active sensor readout width and height (micrometres). The app receives the
 * pinhole FOVs computed from them: hfov = 2 atan(w / 2f), vfov = 2 atan(h / 2f), so
 * tan(hfov / 2) / tan(vfov / 2) = w / h exactly, independent of focal length / zoom.
 *
 * Measured on the Matrice 4TD (2026-10-06 ground zoom sweep, native/tests/R2CDJICameraTelemetryTests.c):
 *   wide 1x 9652/5429 = 1.778, medium 3x 1.778, tele 7x 1.778, tele 112x 1.779; IR 7680/6144 = 1.250.
 * IR is reported when the aspect is within [IR_ASPECT_TOLERANCE] of 5:4 (1.25). Anything else is Visual
 * (16:9 = 1.778, 4:3 = 1.333). Invalid FOVs fall back to Visual.
 */
object MapCoverageSensorDetect {
    const val IR_ASPECT = 1.25
    const val IR_ASPECT_TOLERANCE = 0.03

    /** Sensor readout aspect ratio recovered from the FOVs, or null when the FOVs are unusable. */
    fun sensorAspect(horizontalFovDegrees: Double, verticalFovDegrees: Double): Double? {
        if (!horizontalFovDegrees.isFinite() || !verticalFovDegrees.isFinite()) return null
        if (!(horizontalFovDegrees > 0 && horizontalFovDegrees < 180)) return null
        if (!(verticalFovDegrees > 0 && verticalFovDegrees < 180)) return null
        val v = tan(Math.toRadians(verticalFovDegrees / 2))
        if (!(v > 0)) return null
        return tan(Math.toRadians(horizontalFovDegrees / 2)) / v
    }

    fun detect(horizontalFovDegrees: Double, verticalFovDegrees: Double): MapCoverageSensor {
        val aspect = sensorAspect(horizontalFovDegrees, verticalFovDegrees) ?: return MapCoverageSensor.WIDE
        return if (abs(aspect - IR_ASPECT) <= IR_ASPECT_TOLERANCE) MapCoverageSensor.IR else MapCoverageSensor.WIDE
    }
}

/** Target Size presets. Thresholds are stored internally in px/ft. */
enum class MapCoverageTargetPreset(val key: String, val displayName: String, val visualPxPerFoot: Double, val irPxPerFoot: Double) {
    PERSON("person", "Person", 10.0, 5.0),
    BACKPACK("backpack", "Backpack", 15.0, 8.0),
    CELLPHONE("cellphone", "Cellphone", 40.0, 20.0),
    CUSTOM("custom", "Custom", 10.0, 5.0);

    companion object {
        fun fromKey(key: String?): MapCoverageTargetPreset =
            entries.firstOrNull { it.key == key?.trim()?.lowercase() } ?: PERSON
    }
}

/** px/ft <-> px/m conversion for Target Size display/input in preferred units. */
object MapCoverageTargetUnits {
    const val FEET_PER_METER = 3.28084

    /** Display value in preferred units (rounded to a whole number). */
    fun display(pxPerFoot: Double, imperial: Boolean): Double =
        Math.round(if (imperial) pxPerFoot else pxPerFoot * FEET_PER_METER).toDouble()

    fun displayText(pxPerFoot: Double, imperial: Boolean): String =
        "${display(pxPerFoot, imperial).toInt()} ${if (imperial) "px/ft" else "px/m"}"

    /** Converts a typed value in preferred units back to px/ft. */
    fun toPxPerFoot(value: Double, imperial: Boolean): Double = if (imperial) value else value / FEET_PER_METER
}

/** Legend / TIFF text for the active Target Size, e.g. "Sensor: Visual - Target: Person (10 px/ft)". */
fun mapCoverageSensorTargetText(settings: MapCoverageSettings, mode: CoverageSensorMode, imperial: Boolean): String {
    val ppf = if (mode == CoverageSensorMode.IR) settings.requiredIRPixelsPerFoot else settings.requiredPixelsPerFoot
    if (org.ncssar.rid2caltopo.core.CoreFlags.mapCoverage) {
        org.ncssar.rid2caltopo.core.R2cNative.coverageSensorTargetText(mode.displayName, settings.targetPresetEnum.displayName, ppf, imperial)?.let { return it }
    }
    return "Sensor: ${mode.displayName} - Target: ${settings.targetPresetEnum.displayName} (${MapCoverageTargetUnits.displayText(ppf, imperial)})"
}
