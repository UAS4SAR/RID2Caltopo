package org.ncssar.rid2caltopo.btrx

import java.util.Locale
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/**
 * Machine-readable gyro-yaw and SEI yaw lines for the session / BTRX log
 * (firmware 0x010C STEER format 2, PROTOCOL.md "Gyro yaw" and "Drift test").
 * Nothing here is sent to CalTopo.
 */
object BtrxYawLog {
    /** Minimum gap between `Btrx sei_yaw` lines (10 Hz is enough for interpolation). */
    const val SEI_LOG_INTERVAL_MS = 100L

    data class SeiSample(val tMs: Long, val yawTrueDeg: Double, val stream: String)

    @Volatile var sink: ((String) -> Unit)? = null

    @Volatile var latestSei: SeiSample? = null
        private set

    private val lock = Any()
    private var lastSeiLogMs = Long.MIN_VALUE / 2
    private val lastHeadingLogMs = HashMap<String, Long>()

    fun resetForTest() {
        synchronized(lock) {
            latestSei = null
            lastSeiLogMs = Long.MIN_VALUE / 2
            lastHeadingLogMs.clear()
        }
    }

    /** RC-30 heading input, 1 Hz per stream, from the same place the yaw is fed to the layer. */
    fun noteHeading(tMs: Long, rawCamYawDeg: Double, yawTrueDeg: Double, stream: String) {
        if (!rawCamYawDeg.isFinite() || !yawTrueDeg.isFinite()) return
        val emit = synchronized(lock) {
            val key = stream.trim()
            val prev = lastHeadingLogMs[key] ?: Long.MIN_VALUE / 2
            if (tMs - prev < 1_000L && tMs >= prev) return
            lastHeadingLogMs[key] = tMs
            BtrxHeadingLog.line(tMs, rawCamYawDeg, yawTrueDeg, stream)
        }
        sink?.invoke(emit)
    }

    /**
     * Same `Btrx gyro_yaw` prefix as the old STEER format-2 line so existing log tools keep matching.
     * SRC_REPORT has no yaw_fixed, turns, or bias; those words are omitted. sample_ms is the attitude time.
     */
    fun srcLine(arrivalMs: Long, st: BtrxRc37Wire.SrcReport, backlog: Boolean = false): String? {
        val yaw = st.yawX10 ?: return null
        if (!st.yawOk) return null
        val sample = st.attitudeMs
        val yflags = ((st.yawEpoch and 3) shl 5) or (if (st.yawOk) 0x01 else 0) or (if (st.yawSettled) 0x02 else 0)
        val sei = synchronized(lock) { latestSei }
        val seiPart = if (sei != null)
            " sei_t_ms=${sei.tMs} sei_yaw_true_deg=${"%.3f".format(Locale.US, sei.yawTrueDeg)}" +
                if (sei.stream.isNotEmpty()) " sei_stream=${sei.stream}" else ""
        else ""
        return "Btrx gyro_yaw arrival_ms=$arrivalMs window_end_ms=${st.tMs} sample_ms=$sample " +
            "yaw_x10=$yaw yflags=0x%02x epoch=${st.yawEpoch} backlog=${if (backlog) 1 else 0}".format(yflags) +
            seiPart
    }

    fun seiLine(sample: SeiSample): String =
        "Btrx sei_yaw t_ms=${sample.tMs} yaw_true_deg=${"%.3f".format(Locale.US, sample.yawTrueDeg)}" +
            if (sample.stream.isNotEmpty()) " stream=${sample.stream}" else ""

    fun noteSei(tMs: Long, yawTrueDeg: Double, stream: String = "") {
        if (!yawTrueDeg.isFinite()) return
        val sample = SeiSample(tMs, yawTrueDeg, stream)
        val emit: String? = synchronized(lock) {
            latestSei = sample
            if (tMs - lastSeiLogMs >= SEI_LOG_INTERVAL_MS || tMs < lastSeiLogMs) {
                lastSeiLogMs = tMs
                seiLine(sample)
            } else null
        }
        if (emit != null) sink?.invoke(emit)
    }

    fun logSrc(arrivalMs: Long, st: BtrxRc37Wire.SrcReport, backlog: Boolean = false) {
        srcLine(arrivalMs, st, backlog)?.let { sink?.invoke(it) ?: Unit }
    }
}
