package org.ncssar.rid2caltopo.btrx

/**
 * Last ATT_OK roll and pitch. Firmware 0x0113 clears ATT_OK once the IMU sample is more than 1 s
 * old. The last good angles stay in use, with that sample's timestamp, until 3 s after it. Past
 * that they are still the angles passed on, with [Fix.trusted] false. The steering engine treats
 * that the way it treats an untrusted roll: [BtrxSteerSample.imuOk] is false, so it does not
 * correct for roll and does not gate. The angles are not replaced with zero.
 */
class BtrxAttitudeHold {
    data class Fix(
        val rollX2: Int,
        val pitchX2: Int,
        /** Pod-clock time of the IMU sample these angles came from. */
        val attitudeMs: Long,
        /** Host arrival of the report that carried that sample. */
        val arrivalMs: Long,
        val trusted: Boolean,
    )

    private data class Good(val rollX2: Int, val pitchX2: Int, val attitudeMs: Long, val arrivalMs: Long)

    private var good: Good? = null

    /** Pod-clock time of the held sample. Null until the first ATT_OK report. Stays put while ATT_OK is clear. */
    val attitudeMs: Long? get() = good?.attitudeMs

    /** Host arrival of the held sample. Null until the first ATT_OK report. */
    val arrivalMs: Long? get() = good?.arrivalMs

    fun reset() {
        good = null
    }

    /**
     * Angles to use for [readingMs] on the pod clock. An ATT_OK sample replaces the held one.
     * Otherwise the held sample stays trusted while [readingMs] is less than 3 s after it
     * (and not more than 1 s before it).
     */
    fun apply(report: BtrxRc37Wire.SrcReport, arrivalMs: Long, readingMs: Long): Fix {
        if (report.attOk && report.attAge != BtrxRc37Wire.AGE_NONE) {
            val next = Good(report.rollX2, report.pitchX2, report.attitudeMs, arrivalMs)
            good = next
            return Fix(next.rollX2, next.pitchX2, next.attitudeMs, next.arrivalMs, fresh(readingMs, next.attitudeMs))
        }
        val held = good
        if (held == null) {
            return Fix(report.rollX2, report.pitchX2, report.attitudeMs, arrivalMs, trusted = false)
        }
        val age = readingMs - held.attitudeMs
        val trusted = age < HOLD_MS && age >= -FRESH_MS
        return Fix(held.rollX2, held.pitchX2, held.attitudeMs, held.arrivalMs, trusted)
    }

    private fun fresh(readingMs: Long, attitudeMs: Long): Boolean {
        val age = readingMs - attitudeMs
        return age <= FRESH_MS && age >= -FRESH_MS
    }

    companion object {
        /** ATT_OK window already used by the sample: |attitude − reading| ≤ 1 s. */
        const val FRESH_MS = 1_000L

        /** Stop trusting the last good sample once the reading is this long after it. */
        const val HOLD_MS = 3_000L
    }
}
