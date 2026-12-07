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
) {
    val portHeard: Boolean get() = rssiPort != BtrxProtocol.RSSI_NOT_HEARD
    val stbdHeard: Boolean get() = rssiStbd != BtrxProtocol.RSSI_NOT_HEARD

    companion object {
        /** No candidate this report: fade, keep the last hint. */
        fun none(seq: Int, readingMs: Long, muted: Boolean, imuOk: Boolean, imuCal: Boolean, rollX2: Int, pitchX2: Int, portSilent: Boolean) =
            BtrxSteerSample(
                seq, readingMs, 0, BtrxProtocol.RSSI_NOT_HEARD, BtrxProtocol.RSSI_NOT_HEARD, BtrxProtocol.RSSI_NOT_HEARD,
                0, 0, rollX2, pitchX2, target = false, gated = false, imuOk = imuOk, imuCal = imuCal,
                muted = muted, portBoardSilent = portSilent,
            )

        /**
         * The app-picked target. [imuOk] is ATT_OK with a fresh attitude (|attitude − reading| ≤ 1 s).
         * Gated when that attitude's |roll| is past 45° or |pitch| past 55°. Hits are 1 per heard side
         * (SRC_REPORT carries means only).
         */
        /**
         * The sample for [targetId] in this report. [targetId] 0, or an id that is not in the
         * report, is "no target". Attitude freshness uses that record's reading time.
         */
        fun fromReport(report: BtrxRc37Wire.SrcReport, targetId: Int): BtrxSteerSample {
            val rec = report.records.firstOrNull { targetId != 0 && it.srcId == targetId }
            val reading = rec?.readingMs(report.tMs) ?: report.tMs
            val fresh = report.attOk && report.attAge != 255 && kotlin.math.abs(report.attitudeMs - reading) <= 1000
            val roll = if (report.attOk) report.rollX2 else 0
            val pitch = if (report.attOk) report.pitchX2 else 0
            if (rec == null) return none(report.rseq, reading, report.muteCount > 0, fresh, report.imuCal, report.rollX2, report.pitchX2, report.portSilent)
            return target(
                report.rseq, reading, rec.srcId, rec.rssiPort, rec.rssiStbd, roll, pitch,
                fresh, report.imuCal, report.muteCount > 0, report.portSilent,
            )
        }

        fun target(
            seq: Int, readingMs: Long, srcId: Int, rssiPort: Int?, rssiStbd: Int?,
            rollX2: Int, pitchX2: Int, imuOk: Boolean, imuCal: Boolean, muted: Boolean, portSilent: Boolean,
            devClass: Int = 0, companyId: Int = 0,
        ): BtrxSteerSample {
            val port = rssiPort ?: BtrxProtocol.RSSI_NOT_HEARD
            val stbd = rssiStbd ?: BtrxProtocol.RSSI_NOT_HEARD
            val peak = listOfNotNull(rssiPort, rssiStbd).maxOrNull() ?: BtrxProtocol.RSSI_NOT_HEARD
            val roll = if (imuOk) rollX2 / 2.0 else 0.0
            val pitch = if (imuOk) pitchX2 / 2.0 else 0.0
            val gated = imuOk && (kotlin.math.abs(roll) > 45.0 || kotlin.math.abs(pitch) > 55.0)
            return BtrxSteerSample(
                seq, readingMs, srcId, port, stbd, peak,
                hitsPort = if (rssiPort != null) 1 else 0,
                hitsStbd = if (rssiStbd != null) 1 else 0,
                rollX2 = if (imuOk) rollX2 else 0,
                pitchX2 = if (imuOk) pitchX2 else 0,
                target = true, gated = gated, imuOk = imuOk, imuCal = imuCal,
                muted = muted, portBoardSilent = portSilent, devClass = devClass, companyId = companyId,
            )
        }
    }
}
