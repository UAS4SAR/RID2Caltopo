package org.ncssar.rid2caltopo.btrx

import kotlin.math.roundToInt

/**
 * Quality line for the focused Nearby row (SPEC-465).
 * Grades use only the inputs that are present and finite. Fewer than [MIN_KNOWN_GRADES]
 * known grades prints [UNKNOWN]. The text never fills an unknown value with a default.
 * [plusMinus2sM] is the floored 2σ semi-major already stored on the estimate.
 */
object BtrxFixQuality {
    const val EFF_GOOD = 30.0
    const val EFF_FAIR = 10.0
    const val SPREAD_GOOD_DEG = 60.0
    const val SPREAD_FAIR_DEG = 30.0
    const val GATED_GOOD = 0.25
    const val GATED_FAIR = 0.5
    const val HEADING_GOOD_S = 1.0
    const val HEADING_FAIR_S = 3.0
    const val MIN_KNOWN_GRADES = 3

    const val GRADE_GOOD = "Good"
    const val GRADE_FAIR = "Fair"
    const val GRADE_POOR = "Poor"
    const val UNKNOWN = "—"
    /** Value of [line]'s heading source when the cue yaw is DJI SEI camera yaw. */
    const val HEADING_VIDEO = "video"
    const val VIDEO_HEADING = "video heading"
    const val VIDEO_HEADING_STALE = "video heading (stale)"

    private enum class Band { POOR, FAIR, GOOD }

    /**
     * Share of reports that were not used. Null when [reportsIn] is 0
     * (no fraction) or the result is not finite.
     */
    fun gatedFraction(reportsUsed: Int, reportsIn: Int): Double? {
        if (reportsIn == 0) return null
        val fraction = 1.0 - reportsUsed.toDouble() / reportsIn.toDouble()
        return fraction.takeIf { it.isFinite() }
    }

    /** [BtrxRc35.bearingSpreadDeg] of the book. Null when the book has no rays. */
    fun spreadDeg(rays: List<BtrxRc35.RayObs>): Double? =
        if (rays.isEmpty()) null else BtrxRc35.bearingSpreadDeg(rays).takeIf { it.isFinite() }

    /** Floored 2σ semi-major, metres. Null when there is no estimate or the axis is not finite. */
    fun pm2sM(estimate: BtrxBearingEstimate?): Double? =
        estimate?.plusMinus2sM?.toDouble()?.takeIf { it.isFinite() }

    /**
     * Worst of the known grades among effective reports, bearing spread, gated fraction,
     * and heading age. [UNKNOWN] when fewer than [MIN_KNOWN_GRADES] of those are known.
     */
    fun grade(
        effectiveReports: Double?,
        bearingSpreadDeg: Double?,
        gatedFraction: Double?,
        headingAgeS: Double?,
    ): String {
        val known = listOfNotNull(
            bandEff(effectiveReports),
            bandSpread(bearingSpreadDeg),
            bandGated(gatedFraction),
            bandHeading(headingAgeS),
        )
        if (known.size < MIN_KNOWN_GRADES) return UNKNOWN
        var worst = known[0]
        for (band in known) if (band.ordinal < worst.ordinal) worst = band
        return label(worst)
    }

    /**
     * `"<Grade> · <N> rays, <S>° spread, ±<M> m, <video heading|—>"`.
     * A video heading older than [HEADING_FAIR_S] prints [VIDEO_HEADING_STALE].
     * [headingSource] is [HEADING_VIDEO] or [BtrxRc35.SRC_DJI] for video yaw.
     */
    fun line(
        effectiveReports: Double?,
        bearingSpreadDeg: Double?,
        gatedFraction: Double?,
        headingAgeS: Double?,
        rays: Int?,
        pm2sM: Double?,
        headingSource: String?,
    ): String {
        val grade = grade(effectiveReports, bearingSpreadDeg, gatedFraction, headingAgeS)
        val count = rays?.toString() ?: UNKNOWN
        val spread = whole(bearingSpreadDeg)
        val metres = whole(pm2sM)
        val heading = headingWords(headingSource, headingAgeS)
        return "$grade · $count rays, $spread° spread, ±$metres m, $heading"
    }

    private fun finite(value: Double?): Double? = value?.takeIf { it.isFinite() }

    private fun bandEff(value: Double?): Band? {
        val v = finite(value) ?: return null
        return when {
            v >= EFF_GOOD -> Band.GOOD
            v >= EFF_FAIR -> Band.FAIR
            else -> Band.POOR
        }
    }

    private fun bandSpread(value: Double?): Band? {
        val v = finite(value) ?: return null
        return when {
            v >= SPREAD_GOOD_DEG -> Band.GOOD
            v >= SPREAD_FAIR_DEG -> Band.FAIR
            else -> Band.POOR
        }
    }

    private fun bandGated(value: Double?): Band? {
        val v = finite(value) ?: return null
        return when {
            v <= GATED_GOOD -> Band.GOOD
            v <= GATED_FAIR -> Band.FAIR
            else -> Band.POOR
        }
    }

    private fun bandHeading(value: Double?): Band? {
        val v = finite(value) ?: return null
        return when {
            v <= HEADING_GOOD_S -> Band.GOOD
            v <= HEADING_FAIR_S -> Band.FAIR
            else -> Band.POOR
        }
    }

    private fun label(band: Band): String = when (band) {
        Band.GOOD -> GRADE_GOOD
        Band.FAIR -> GRADE_FAIR
        Band.POOR -> GRADE_POOR
    }

    private fun videoHeading(headingSource: String?): Boolean =
        headingSource == HEADING_VIDEO || headingSource == BtrxRc35.SRC_DJI

    private fun headingWords(headingSource: String?, headingAgeS: Double?): String {
        if (!videoHeading(headingSource)) return UNKNOWN
        val age = finite(headingAgeS) ?: return UNKNOWN
        return if (age > HEADING_FAIR_S) VIDEO_HEADING_STALE else VIDEO_HEADING
    }

    private fun whole(value: Double?): String {
        val v = finite(value) ?: return UNKNOWN
        return v.roundToInt().toString()
    }
}
