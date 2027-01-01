package org.ncssar.rid2caltopo.btrx

/**
 * Whether a 2-sigma semi-major may be drawn. A hidden estimate appears at
 * [BtrxRc35.ELLIPSE_MAX_ESTIMATE_MAJOR_M] or below. A visible estimate stays until it
 * exceeds [BtrxRc35.ELLIPSE_ESTIMATE_HYSTERESIS_MAJOR_M].
 */
object BtrxEstimateDisplayGate {
    fun allows(plusMinus2sM: Double, previouslyShown: Boolean): Boolean {
        val limit = if (previouslyShown) {
            BtrxRc35.ELLIPSE_ESTIMATE_HYSTERESIS_MAJOR_M
        } else {
            BtrxRc35.ELLIPSE_MAX_ESTIMATE_MAJOR_M
        }
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxDisplayGate || org.ncssar.rid2caltopo.core.CoreFlags.btrxFits) {
            org.ncssar.rid2caltopo.core.R2cNative.estimateDisplayAllows(plusMinus2sM, previouslyShown)?.let { return it }
        }
        return plusMinus2sM.isFinite() && plusMinus2sM <= limit
    }

    fun capM(previouslyShown: Boolean): Double =
        if (previouslyShown) BtrxRc35.ELLIPSE_ESTIMATE_HYSTERESIS_MAJOR_M
        else BtrxRc35.ELLIPSE_MAX_ESTIMATE_MAJOR_M
}

/** Per-source display memory for the estimate gate. Map drawing and labels share it. */
object BtrxEstimateDisplayState {
    private val shown = HashMap<Long, Boolean>()

    @Synchronized
    fun previouslyShown(key: Long): Boolean = shown[key] == true

    /** Updates and returns whether this source's estimate may be drawn. */
    @Synchronized
    fun allows(key: Long, plusMinus2sM: Double): Boolean {
        val next = BtrxEstimateDisplayGate.allows(plusMinus2sM, shown[key] == true)
        shown[key] = next
        return next
    }

    @Synchronized
    fun forget(key: Long) {
        shown.remove(key)
    }

    @Synchronized
    fun reset() {
        shown.clear()
    }
}
