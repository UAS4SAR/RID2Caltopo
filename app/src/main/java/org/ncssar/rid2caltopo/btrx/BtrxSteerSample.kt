package org.ncssar.rid2caltopo.btrx

/**
 * One steering sample. The pod no longer picks a target; [BtrxSrcTarget] does, and this is
 * what section 41's hint rules read. Time is the target record's reading time on pod A's clock.
 */
data class BtrxSteerSample(
    val seq: Int,
    val windowEndMs: Long,
    val srcId: Int,
    val rssiPort: Int,
    val rssiStbd: Int,
    val peakRssi: Int,
    val hitsPort: Int,
    val hitsStbd: Int,
    val rollX2: Int,
    val pitchX2: Int,
    val target: Boolean,
    val gated: Boolean,
    val imuOk: Boolean,
    val imuCal: Boolean,
    val muted: Boolean,
    val portBoardSilent: Boolean,
    val devClass: Int = 0,
    val companyId: Int = 0,
    /** Age of the chosen target's SRC_REPORT record, ms. Null when that record is absent. */
    val recAgeMs: Long? = null,
    /** Chosen-target record time minus the attitude sample time, ms. Null when either is absent. */
    val attGapMs: Long? = null,
    /**
     * SRC_REPORT pod clock (`tMs`). Restart detection uses this, not [windowEndMs]: the reading
     * time steps backwards when a target record's age exceeds the gap since the previous sample.
     */
    val podTMs: Long = windowEndMs,
) {
    val portHeard: Boolean get() = rssiPort != BtrxProtocol.RSSI_NOT_HEARD
    val stbdHeard: Boolean get() = rssiStbd != BtrxProtocol.RSSI_NOT_HEARD

    companion object {
        /** No candidate this report: fade, keep the last hint. */
        fun none(seq: Int, readingMs: Long, muted: Boolean, imuOk: Boolean, imuCal: Boolean, rollX2: Int, pitchX2: Int, portSilent: Boolean, podTMs: Long = readingMs) =
            BtrxSteerSample(
                seq, readingMs, 0, BtrxProtocol.RSSI_NOT_HEARD, BtrxProtocol.RSSI_NOT_HEARD, BtrxProtocol.RSSI_NOT_HEARD,
                0, 0, rollX2, pitchX2, target = false, gated = false, imuOk = imuOk, imuCal = imuCal,
                muted = muted, portBoardSilent = portSilent, podTMs = podTMs,
            )

        /**
         * The sample for [targetId] in this report. [targetId] 0, or an id that is not in the
         * report, is "no target". Attitude freshness uses that record's reading time.
         * [hold] remembers the last ATT_OK sample across reports. Omit it for a one-off sample.
         */
        fun fromReport(
            report: BtrxRc37Wire.SrcReport,
            targetId: Int,
            hold: BtrxAttitudeHold? = null,
            arrivalMs: Long = report.tMs,
        ): BtrxSteerSample {
            val book = hold ?: BtrxAttitudeHold()
            val rec = report.records.firstOrNull { targetId != 0 && it.srcId == targetId }
            val priorAttitude = hold?.attitudeMs
            val reading = rec?.readingMs(report.tMs) ?: report.tMs
            val fix = book.apply(report, arrivalMs, reading)
            val (recAge, attGap) = recordAges(report, rec, priorAttitude)
            if (rec == null) {
                return none(
                    report.rseq, reading, report.muteCount > 0, fix.trusted, report.imuCal,
                    fix.rollX2, fix.pitchX2, report.portSilent, podTMs = report.tMs,
                )
            }
            return target(
                report.rseq, reading, rec.srcId, rec.rssiPort, rec.rssiStbd, fix.rollX2, fix.pitchX2,
                fix.trusted, report.imuCal, report.muteCount > 0, report.portSilent,
                recAgeMs = recAge, attGapMs = attGap, podTMs = report.tMs,
            )
        }

        /**
         * The app-picked target. [imuOk] means the attitude is trusted: ATT_OK and within 1 s of
         * the reading, or a held sample still inside 3 s. Gated when that trusted attitude's
         * |roll| is past 45° or |pitch| past 55°. Hits are 1 per heard side (SRC_REPORT carries
         * means only). Roll and pitch stay on the sample when [imuOk] is false. That is the
         * untrusted-roll signal: [BtrxSteering.deltaDb] skips the correction, and the sample is
         * not gated.
         */
        fun target(
            seq: Int, readingMs: Long, srcId: Int, rssiPort: Int?, rssiStbd: Int?,
            rollX2: Int, pitchX2: Int, imuOk: Boolean, imuCal: Boolean, muted: Boolean, portSilent: Boolean,
            devClass: Int = 0, companyId: Int = 0, recAgeMs: Long? = null, attGapMs: Long? = null,
            podTMs: Long = readingMs,
        ): BtrxSteerSample {
            val port = rssiPort ?: BtrxProtocol.RSSI_NOT_HEARD
            val stbd = rssiStbd ?: BtrxProtocol.RSSI_NOT_HEARD
            val peak = listOfNotNull(rssiPort, rssiStbd).maxOrNull() ?: BtrxProtocol.RSSI_NOT_HEARD
            val roll = rollX2 / 2.0
            val pitch = pitchX2 / 2.0
            val gated = imuOk && (kotlin.math.abs(roll) > 45.0 || kotlin.math.abs(pitch) > 55.0)
            return BtrxSteerSample(
                seq, readingMs, srcId, port, stbd, peak,
                hitsPort = if (rssiPort != null) 1 else 0,
                hitsStbd = if (rssiStbd != null) 1 else 0,
                rollX2 = rollX2,
                pitchX2 = pitchX2,
                target = true, gated = gated, imuOk = imuOk, imuCal = imuCal,
                muted = muted, portBoardSilent = portSilent, devClass = devClass, companyId = companyId,
                recAgeMs = recAgeMs, attGapMs = attGapMs, podTMs = podTMs,
            )
        }

        /** Record age, and record time minus attitude time. Either is null when that time is absent. */
        private fun recordAges(
            report: BtrxRc37Wire.SrcReport,
            rec: BtrxRc37Wire.SrcRecord?,
            priorAttitudeMs: Long?,
        ): Pair<Long?, Long?> {
            if (rec == null || rec.age == BtrxRc37Wire.AGE_NONE) return null to null
            val reading = rec.readingMs(report.tMs)
            val attitude = if (report.attOk && report.attAge != BtrxRc37Wire.AGE_NONE) report.attitudeMs else priorAttitudeMs
            return rec.ageMs.toLong() to attitude?.let { reading - it }
        }
    }
}
