package org.ncssar.rid2caltopo.btrx

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.sin

/**
 * App-side copy of the engine's STEER port/stbd RSSI to latest-ray mapping
 * (`bb_pattern_build_v1`, `bb_loglik`, `bb_latest_ray` in the C bearing engine).
 * Same constants and the same centre / half-width. DETECT2 uses this; the engine is unchanged.
 *
 * Pattern: patches at ±45° azimuth, 45° down, half-power beamwidth [HPBW_DEG].
 * Likelihood: Student-t on port − stbd, roll term k(depression) × roll.
 * The ray edge is [RAY_HALFWIDTH_LL]. A second lobe within [RAY_AMBIGUOUS_LL] is ambiguous,
 * and the lobe in front of the nose is the centre then.
 */
object BtrxRssiRay {
    const val HPBW_DEG = 90f
    const val STUDENT_NU = 4f
    const val SIGMA_SAMPLE_DB = 5.5f
    const val SIGMA_C0_DB = 0.5f
    const val SIGMA_MODEL_DB = 2f
    const val C0_DB = 0f
    const val RAY_HALFWIDTH_LL = -0.5f
    const val RAY_AMBIGUOUS_LL = 0.5f
    const val FOOTPRINT_M = 400f
    /** Engine `default_agl_m`. Depression for the ray is atan2(agl, footprint / 2). */
    const val DEFAULT_AGL_M = 30f
    const val ROLL_MAX_DEG = 45f
    const val RSSI_NOT_HEARD = -128
    const val PATTERN_AZ = 360
    const val PATTERN_DEP = 46

    data class Geom(val centreTrueDeg: Double, val halfWidthDeg: Double)

    private val patternDelta: FloatArray by lazy { buildPattern() }

    /**
     * Centre and half-width, degrees true, for one window's port and starboard means.
     * Null when either patch was not heard. [yawTrueDeg] is the aircraft's true heading.
     * [rollDeg] is pod roll, positive starboard down (0 when roll is unknown).
     */
    fun centreAndHalfWidth(
        rssiPort: Int,
        rssiStbd: Int,
        hitsPort: Int,
        hitsStbd: Int,
        yawTrueDeg: Float,
        rollDeg: Float,
        aglM: Float = DEFAULT_AGL_M,
    ): Geom? {
        if (hitsPort <= 0 || hitsStbd <= 0) return null
        if (rssiPort == RSSI_NOT_HEARD || rssiStbd == RSSI_NOT_HEARD) return null
        val obs = rssiPort.toFloat() - rssiStbd.toFloat()
        val ss2 = SIGMA_SAMPLE_DB * SIGMA_SAMPLE_DB
        val sigma2 = ss2 * (1f / hitsPort + 1f / hitsStbd) + SIGMA_C0_DB * SIGMA_C0_DB + SIGMA_MODEL_DB * SIGMA_MODEL_DB
        val dep = (atan2(aglM.toDouble(), (FOOTPRINT_M * 0.5f).toDouble()) * (180.0 / Math.PI)).toFloat()
        val ll = FloatArray(PATTERN_AZ)
        var kmax = 0
        for (k in 0 until PATTERN_AZ) {
            ll[k] = logLik(obs, rollDeg, sigma2, k.toFloat() - yawTrueDeg, dep)
            if (ll[k] > ll[kmax]) kmax = k
        }
        val thr = RAY_HALFWIDTH_LL
        val inMain = BooleanArray(PATTERN_AZ)
        var left = 0
        var right = 0
        while (left < 359 && ll[(kmax - left - 1 + 360) % 360] > thr) left++
        while (right < 359 - left && ll[(kmax + right + 1) % 360] > thr) right++
        for (k in -left..right) inMain[(kmax + k + 360) % 360] = true
        val len = left + right + 1
        if (len >= 359) return Geom(kmax.toDouble(), 180.0)
        var centre = wrap360(kmax.toFloat() + 0.5f * (right - left))
        var half = 0.5f * len
        var mirror = Float.NaN
        var m = -1
        for (k in 0 until PATTERN_AZ) if (!inMain[k] && (m < 0 || ll[k] > ll[m])) m = k
        var ml = 0
        var mr = 0
        if (m >= 0 && ll[m] > thr) {
            while (ml < 359 && !inMain[(m - ml - 1 + 360) % 360] && ll[(m - ml - 1 + 360) % 360] > thr) ml++
            while (mr < 359 && !inMain[(m + mr + 1) % 360] && ll[(m + mr + 1) % 360] > thr) mr++
            mirror = wrap360(m.toFloat() + 0.5f * (mr - ml))
            if (ll[kmax] - ll[m] < RAY_AMBIGUOUS_LL) {
                val mainFront = abs(wrap180(centre - yawTrueDeg)) < 90f
                val mirrorFront = abs(wrap180(mirror - yawTrueDeg)) < 90f
                if (!mainFront && mirrorFront) {
                    val swap = centre
                    centre = mirror
                    mirror = swap
                    val hw = 0.5f * (ml + mr + 1)
                    if (hw > half) half = hw
                }
            }
        }
        return Geom(centre.toDouble(), half.toDouble())
    }

    /** DETECT2 rays are smeared window means: at least twice the engine half-width, and at least 25°. */
    fun detect2SigmaDeg(halfWidthDeg: Double): Double = max(2.0 * halfWidthDeg, 25.0)

    private fun logLik(obs: Float, rollDeg: Float, sigma2: Float, phiDeg: Float, depDeg: Float): Float {
        val corrected = obs + rollK(depDeg) * rollDeg
        val r = corrected - lookup(phiDeg, depDeg) - C0_DB
        val nu = STUDENT_NU
        return -0.5f * (nu + 1f) * ln1p((r * r / (nu * sigma2)).toDouble()).toFloat()
    }

    /** Roll bias of port − stbd per degree of roll, by depression. Same knots as `bb_roll_k`. */
    private fun rollK(depDeg: Float): Float = when {
        depDeg <= 30f -> 0.10f
        depDeg <= 45f -> 0.10f + 0.03f * (depDeg - 30f) / 15f
        depDeg >= 90f -> 0.22f
        else -> 0.13f + 0.09f * (depDeg - 45f) / 45f
    }

    private fun lookup(azDeg: Float, depDeg: Float): Float {
        var a = floor(wrap360(azDeg) + 0.5f).toInt()
        if (a >= PATTERN_AZ) a -= PATTERN_AZ
        var d = floor(depDeg * 0.5f + 0.5f).toInt()
        if (d < 0) d = 0
        if (d >= PATTERN_DEP) d = PATTERN_DEP - 1
        return patternDelta[d * PATTERN_AZ + a]
    }

    private fun buildPattern(): FloatArray {
        val delta = FloatArray(PATTERN_DEP * PATTERN_AZ)
        val bp = doubleArrayOf(0.5, -0.5, 0.7071067811865476)
        val bs = doubleArrayOf(0.5, 0.5, 0.7071067811865476)
        val deg = Math.PI / 180.0
        for (d in 0 until PATTERN_DEP) {
            val eps = (2 * d) * deg
            for (a in 0 until PATTERN_AZ) {
                val phi = a * deg
                val u0 = cos(eps) * cos(phi)
                val u1 = cos(eps) * sin(phi)
                val u2 = sin(eps)
                val gp = gainDb(acos(clamp(u0 * bp[0] + u1 * bp[1] + u2 * bp[2])).toFloat() / deg.toFloat())
                val gs = gainDb(acos(clamp(u0 * bs[0] + u1 * bs[1] + u2 * bs[2])).toFloat() / deg.toFloat())
                delta[d * PATTERN_AZ + a] = gp - gs
            }
        }
        return delta
    }

    private fun gainDb(thetaDeg: Float): Float {
        val g = -12f * (thetaDeg / HPBW_DEG) * (thetaDeg / HPBW_DEG)
        return if (g < -20f) -20f else g
    }

    private fun clamp(v: Double) = when {
        v > 1.0 -> 1.0
        v < -1.0 -> -1.0
        else -> v
    }

    private fun wrap360(d: Float): Float {
        var r = d % 360f
        if (r < 0f) r += 360f
        if (r >= 360f) r -= 360f
        return r
    }

    private fun wrap180(d: Float): Float {
        var r = (d + 180f) % 360f
        if (r < 0f) r += 360f
        return r - 180f
    }
}
