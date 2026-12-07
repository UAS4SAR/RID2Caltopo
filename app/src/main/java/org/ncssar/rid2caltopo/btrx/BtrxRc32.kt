package org.ncssar.rid2caltopo.btrx

import java.util.Locale
import kotlin.math.abs

/**
 * RC-32 pure helpers. Android and iOS share the ids, numbers, and the strings below.
 * No radio, disk, or UI. [BtrxTime.ageMs] is the only age subtraction: a missing time is
 * null, and [Long.MIN_VALUE] is never subtracted (that overflow made BBDRAW skip forever).
 */
object BtrxTime {
    /**
     * Milliseconds from [at] to [now]. Null when [at] is null, [Long.MIN_VALUE], or the
     * subtraction would overflow. A negative result means [now] is before [at].
     */
    fun ageMs(now: Long, at: Long?): Long? {
        if (at == null || at == Long.MIN_VALUE) return null
        val delta = now - at
        if (at < 0L && now >= 0L && delta < 0L) return null
        return delta
    }

    /**
     * True while a mute-session reset must wait. A null or [Long.MIN_VALUE] [at]
     * (never reset) is not blocked. The old `now - Long.MIN_VALUE < 2_000` test overflowed
     * and blocked the first reset forever.
     */
    fun muteResetBlocked(now: Long, at: Long?): Boolean {
        val age = ageMs(now, at) ?: return false
        return age < 2_000L
    }
}

/**
 * Airborne from the position feed's AGL. Becomes airborne when a sample no older than
 * [SAMPLE_MS] has AGL at least [ON_M]. Stays airborne until AGL is below [OFF_M] for [LAND_MS],
 * or no position sample for [STALE_MS].
 */
class BtrxAirborne {
    private val lock = Any()
    private var airborne = false
    private var belowSince: Long? = null
    private var lastPosAt: Long? = null

    fun note(nowMs: Long, sampleAtMs: Long, aglM: Double?) = synchronized(lock) {
        val age = BtrxTime.ageMs(nowMs, sampleAtMs)
        if (age == null || age > STALE_MS) return
        if (lastPosAt == null || sampleAtMs >= lastPosAt!!) lastPosAt = sampleAtMs
        if (aglM == null || !aglM.isFinite()) return
        val fresh = age <= SAMPLE_MS
        if (!airborne) {
            if (fresh && aglM >= ON_M) airborne = true
            return
        }
        if (aglM < OFF_M) {
            val since = belowSince ?: sampleAtMs.also { belowSince = it }
            val held = BtrxTime.ageMs(sampleAtMs, since) ?: 0L
            if (held >= LAND_MS) {
                airborne = false
                belowSince = null
            }
        } else {
            belowSince = null
        }
    }

    fun current(nowMs: Long): Boolean = synchronized(lock) {
        val age = BtrxTime.ageMs(nowMs, lastPosAt)
        if (airborne && (lastPosAt == null || age == null || age >= STALE_MS)) {
            airborne = false
            belowSince = null
        }
        airborne
    }

    companion object {
        const val ON_M = 3.0
        const val OFF_M = 1.0
        const val SAMPLE_MS = 5_000L
        const val LAND_MS = 10_000L
        const val STALE_MS = 60_000L
    }
}

/** `BBATT` lines and the Link health attitude sentence. Same text on iOS. */
object BtrxAttLog {
    fun gimbalRollSigned(fullTurnDeg: Double): Double {
        if (!fullTurnDeg.isFinite()) return fullTurnDeg
        return if (fullTurnDeg > 180.0) fullTurnDeg - 360.0 else fullTurnDeg
    }

    fun line(
        tMs: Long,
        podRoll: Double?,
        podPitch: Double?,
        podAgeMs: Long?,
        podSat: Boolean?,
        podGated: Boolean?,
        rollDistrusted: Boolean?,
        gimbalPitch: Double?,
        gimbalRoll: Double?,
        aglM: Double?,
        stream: String,
    ): String {
        val trust = when (rollDistrusted) {
            null -> "-"
            true -> "distrusted"
            false -> "trusted"
        }
        return "BBATT t_ms=$tMs pod_roll=${d1(podRoll)} pod_pitch=${d1(podPitch)} " +
            "pod_age_ms=${podAgeMs?.toString() ?: "-"} pod_sat=${bit(podSat)} pod_gated=${bit(podGated)} " +
            "roll_trust=$trust air_att=none gimbal_pitch=${d1(gimbalPitch)} gimbal_roll=${d3(gimbalRoll)} " +
            "agl=${d1(aglM)} stream=$stream"
    }

    fun note(stream: String): String =
        "BBATT note stream=$stream airframe_roll_pitch=absent source=dji-sei-245 " +
            "(tag 4: yaw, gimbal pitch, gimbal roll word, position; tags 6/9/10 constant or optics)"

    /** Link health. [roll] and [pitch] null when no report has arrived. */
    fun podAttitude(roll: Double?, pitch: Double?, ageS: Long?): String {
        if (roll == null || pitch == null || ageS == null) return NO_REPORT
        return "Pod attitude: roll ${d1(roll)}° pitch ${d1(pitch)}° (age $ageS s). " +
            "The DJI stream carries no aircraft roll or pitch to compare."
    }

    const val NO_REPORT = "Pod attitude: no report yet."

    private fun d1(v: Double?): String =
        if (v == null || !v.isFinite()) "-" else String.format(Locale.US, "%.1f", v)

    private fun d3(v: Double?): String =
        if (v == null || !v.isFinite()) "-" else String.format(Locale.US, "%.3f", v)

    private fun bit(v: Boolean?): String = when (v) {
        null -> "-"
        true -> "1"
        false -> "0"
    }
}

/**
 * Live compass trust from ORIENT only. HEALTH `hdg_q` and ACK `trusted` are not inputs.
 * Injectable [clock] is the default sample time when a caller uses [onSampleNow].
 */
class BtrxCompassTrust(private val clock: () -> Long = System::currentTimeMillis) {
    enum class State { UNKNOWN, GOOD, DISTURBED }

    private val lock = Any()
    private var live = State.UNKNOWN
    private var lastAt: Long? = null
    private var badSince: Long? = null
    private var goodSince: Long? = null

    /**
     * True when the field is off the saved reference by more than 40%, or, when [refUt]
     * is unknown or 0, when the firmware `field-off` bit is set. The firmware `trusted` bit
     * is not used.
     */
    fun fieldDisturbed(magUt: Int, refUt: Int?, firmwareFieldOff: Boolean): Boolean {
        if (refUt != null && refUt > 0) {
            return abs(magUt - refUt).toDouble() / refUt.toDouble() > FIELD_FRACTION
        }
        return firmwareFieldOff
    }

    fun onSample(atMs: Long, magUt: Int, refUt: Int?, firmwareFieldOff: Boolean, magCal: Boolean, ok: Boolean): State =
        synchronized(lock) {
            lastAt = atMs
            val good = magCal && ok && !fieldDisturbed(magUt, refUt, firmwareFieldOff)
            apply(atMs, good)
            promote(atMs)
            live
        }

    fun onSampleNow(magUt: Int, refUt: Int?, firmwareFieldOff: Boolean, magCal: Boolean, ok: Boolean): State =
        onSample(clock(), magUt, refUt, firmwareFieldOff, magCal, ok)

    fun state(nowMs: Long = clock()): State = synchronized(lock) {
        val age = BtrxTime.ageMs(nowMs, lastAt)
        if (lastAt != null && (age == null || age >= STALE_MS)) {
            live = State.UNKNOWN
            badSince = null
            goodSince = null
            return State.UNKNOWN
        }
        promote(nowMs)
        live
    }

    fun reset() = synchronized(lock) {
        live = State.UNKNOWN
        lastAt = null
        badSince = null
        goodSince = null
    }

    private fun apply(atMs: Long, good: Boolean) {
        if (good) {
            badSince = null
            if (live == State.UNKNOWN) {
                live = State.GOOD
                goodSince = null
                return
            }
            if (live == State.DISTURBED) {
                if (goodSince == null) goodSince = atMs
            }
        } else {
            goodSince = null
            if (badSince == null) badSince = atMs
        }
    }

    private fun promote(nowMs: Long) {
        if (live != State.DISTURBED && badSince != null) {
            val held = BtrxTime.ageMs(nowMs, badSince) ?: 0L
            if (held >= BAD_MS) {
                live = State.DISTURBED
                badSince = null
            }
        }
        if (live == State.DISTURBED && goodSince != null) {
            val held = BtrxTime.ageMs(nowMs, goodSince) ?: 0L
            if (held >= GOOD_MS) {
                live = State.GOOD
                goodSince = null
            }
        }
    }

    companion object {
        const val FIELD_FRACTION = 0.40
        const val BAD_MS = 10_000L
        const val GOOD_MS = 5_000L
        const val STALE_MS = 30_000L
    }
}

/**
 * Freshest mount-calibrated bit by arrival time. ACK is applied last so it wins a tie.
 * [steer] is ignored unless [bit6Usable] (build unknown or ≥ 0x0102).
 */
object BtrxMountFreshness {
    fun choose(
        healthAt: Long?,
        health: Boolean?,
        ackAt: Long?,
        ack: Boolean?,
        steerAt: Long?,
        steer: Boolean?,
        bit6Usable: Boolean,
    ): Boolean? {
        var bestAt: Long? = null
        var best: Boolean? = null
        fun take(at: Long?, value: Boolean?) {
            if (at == null || value == null) return
            if (bestAt == null || at >= bestAt!!) {
                bestAt = at
                best = value
            }
        }
        if (bit6Usable) take(steerAt, steer)
        take(healthAt, health)
        take(ackAt, ack)
        return best
    }
}

/** BBDRAW throttle. The first line for a key always prints. An identical line stays suppressed. */
class BtrxDrawLogThrottle {
    private val lastLine = HashMap<Long, String>()
    private val lastMs = HashMap<Long, Long>()

    fun allow(key: Long, line: String, now: Long): Boolean {
        val prev = lastLine[key]
        if (prev == null) {
            lastLine[key] = line
            lastMs[key] = now
            return true
        }
        if (line == prev) return false
        val age = BtrxTime.ageMs(now, lastMs[key])
        if (age != null && age < 1_000L) return false
        lastLine[key] = line
        lastMs[key] = now
        return true
    }
}

/** `BBUI` lines. Identical disabled lines are not repeated; [BtrxUiGateLog] does that. */
object BtrxUiLog {
    const val ID_IMU_CALIBRATE = "imu_calibrate"
    const val ID_IMU_STARBOARD = "imu_starboard"
    const val ID_IMU_CANCEL = "imu_cancel"
    const val ID_IMU_CHECK = "imu_check"
    const val ID_IMU_CLEAR = "imu_clear"
    const val ID_IMU_CLOSE = "imu_close"
    const val ID_COMPASS_START = "compass_start"
    const val ID_COMPASS_END = "compass_end"
    const val ID_COMPASS_KEEP = "compass_end_confirm_keep"
    const val ID_COMPASS_STOP = "compass_end_confirm_stop"
    const val ID_CARD_CALIBRATE = "card_calibrate"
    const val ID_CARD_COMPASS = "card_compass"
    const val ID_BANNER_DISMISS = "banner_dismiss"

    fun tap(id: String, state: String) = "BBUI tap id=$id state=$state"
    fun disabled(id: String, reason: String) = "BBUI disabled id=$id reason=\"$reason\""
    fun enabled(id: String) = "BBUI enabled id=$id"
}

/**
 * Disabled reasons shown under the IMU and compass buttons, and logged as `BBUI disabled`.
 * Null means the button is enabled. A missing id means the button is not on screen.
 */
object BtrxUiGates {
    data class Input(
        val paired: Boolean,
        val linkReady: Boolean,
        val firmwareTooOld: Boolean,
        val step: BtrxImuCal.Step,
        val waiting: Boolean,
        val compass: BtrxImuCal.CompassState,
        val canStart: Boolean,
        val canStartStarboard: Boolean,
        val canCheckOrClear: Boolean,
        val canClear: Boolean,
        val canCompassStart: Boolean,
        val canCompassEnd: Boolean,
    )

    /** Id → on-screen reason, for buttons that are visible and disabled. */
    fun disabled(i: Input): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fun put(id: String, reason: String?) {
            if (reason != null) out[id] = reason
        }
        put(BtrxUiLog.ID_IMU_CALIBRATE, calibrate(i))
        if (starboardShown(i)) put(BtrxUiLog.ID_IMU_STARBOARD, starboard(i))
        if (i.canCheckOrClear) {
            put(BtrxUiLog.ID_IMU_CHECK, check(i))
            put(BtrxUiLog.ID_IMU_CLEAR, clear(i))
        }
        put(BtrxUiLog.ID_COMPASS_START, compassStart(i))
        put(BtrxUiLog.ID_COMPASS_END, compassEnd(i))
        return out
    }

    fun calibrate(i: Input): String? {
        if (!i.paired) return BtrxRc32Text.REASON_NO_POD
        if (!i.linkReady) return BtrxRc32Text.REASON_NO_LINK
        if (i.firmwareTooOld) return BtrxRc32Text.REASON_FIRMWARE
        if (compassBlocks(i)) return BtrxRc32Text.REASON_COMPASS_OPEN
        if (i.step == BtrxImuCal.Step.STBD_COUNTDOWN) return BtrxRc32Text.REASON_COUNTDOWN
        if (i.waiting) return BtrxRc32Text.REASON_BUSY
        if (!i.canStart) return BtrxRc32Text.REASON_MOUNT_BUSY
        return null
    }

    fun starboard(i: Input): String? {
        if (!i.paired) return BtrxRc32Text.REASON_NO_POD
        if (!i.linkReady) return BtrxRc32Text.REASON_NO_LINK
        if (i.firmwareTooOld) return BtrxRc32Text.REASON_FIRMWARE
        if (compassBlocks(i)) return BtrxRc32Text.REASON_COMPASS_OPEN
        if (i.step == BtrxImuCal.Step.STBD_COUNTDOWN) return BtrxRc32Text.REASON_COUNTDOWN
        if (i.waiting) return BtrxRc32Text.REASON_BUSY
        if (!i.canStartStarboard) return BtrxRc32Text.REASON_STBD
        return null
    }

    fun check(i: Input): String? {
        if (!i.paired) return BtrxRc32Text.REASON_NO_POD
        if (!i.linkReady) return BtrxRc32Text.REASON_NO_LINK
        if (i.waiting) return BtrxRc32Text.REASON_BUSY
        if (!i.canCheckOrClear) return BtrxRc32Text.REASON_MOUNT_BUSY
        return null
    }

    fun clear(i: Input): String? {
        if (!i.paired) return BtrxRc32Text.REASON_NO_POD
        if (!i.linkReady) return BtrxRc32Text.REASON_NO_LINK
        if (compassBlocks(i)) return BtrxRc32Text.REASON_COMPASS_OPEN
        if (i.waiting) return BtrxRc32Text.REASON_BUSY
        if (!i.canClear) return BtrxRc32Text.REASON_MOUNT_BUSY
        return null
    }

    fun compassStart(i: Input): String? {
        if (!i.paired) return BtrxRc32Text.REASON_NO_POD
        if (!i.linkReady) return BtrxRc32Text.REASON_NO_LINK
        if (i.firmwareTooOld) return BtrxRc32Text.REASON_FIRMWARE
        if (compassBlocks(i)) return BtrxRc32Text.REASON_COMPASS_OPEN
        if (i.step == BtrxImuCal.Step.STBD_COUNTDOWN || i.step in FLOW) return BtrxRc32Text.REASON_MOUNT_BUSY
        if (i.waiting) return BtrxRc32Text.REASON_BUSY
        if (!i.canCompassStart) return BtrxRc32Text.REASON_COMPASS_START
        return null
    }

    fun compassEnd(i: Input): String? {
        if (!i.paired) return BtrxRc32Text.REASON_NO_POD
        if (!i.linkReady) return BtrxRc32Text.REASON_NO_LINK
        if (!i.canCompassEnd) return BtrxRc32Text.REASON_NO_SESSION
        return null
    }

    private fun starboardShown(i: Input): Boolean =
        i.canStartStarboard || i.step == BtrxImuCal.Step.STBD_READY ||
            i.step == BtrxImuCal.Step.STBD_COUNTDOWN || i.step == BtrxImuCal.Step.STBD

    private fun compassBlocks(i: Input): Boolean =
        i.compass == BtrxImuCal.CompassState.STARTING ||
            i.compass == BtrxImuCal.CompassState.OPEN ||
            i.compass == BtrxImuCal.CompassState.ENDING

    private val FLOW = setOf(
        BtrxImuCal.Step.LEVEL, BtrxImuCal.Step.STBD_READY,
        BtrxImuCal.Step.STBD_COUNTDOWN, BtrxImuCal.Step.STBD,
    )
}

/** Logs a disabled reason once per change, and `BBUI enabled` when it clears. */
class BtrxUiGateLog {
    private val last = HashMap<String, String>()

    fun diff(disabled: Map<String, String>): List<String> {
        val lines = ArrayList<String>()
        val ids = LinkedHashSet<String>()
        ids.addAll(last.keys)
        ids.addAll(disabled.keys)
        for (id in ids) {
            val prev = last[id]
            val now = disabled[id]
            if (prev == now) continue
            if (now != null) lines += BtrxUiLog.disabled(id, now)
            if (now == null && prev != null) lines += BtrxUiLog.enabled(id)
        }
        last.clear()
        last.putAll(disabled)
        return lines
    }
}

/** On-screen contract strings for RC-32 (both platforms). */
object BtrxRc32Text {
    const val REASON_NO_POD = "No Drone Pod is paired."
    const val REASON_NO_LINK = "The Desk Pod link is not ready."
    const val REASON_FIRMWARE = "The Drone Pod firmware is too old for this."
    const val REASON_BUSY = "Waiting for the Drone Pod to answer."
    const val REASON_COUNTDOWN = "The starboard countdown is still running."
    const val REASON_COMPASS_OPEN = "A compass session is open."
    const val REASON_MOUNT_BUSY = "Finish the mount calibration first."
    const val REASON_STBD = "The level step is not done yet."
    const val REASON_COMPASS_START = "The compass session cannot start right now."
    const val REASON_NO_SESSION = "No compass session is open."

    const val KEEP_TURNING = "Keep turning: slow figure-eights and quarter turns. Compass calibration %d of 3. It saves by itself; do not stop yet."
    const val ALMOST = "Almost done: hold still for a few seconds until it says saved."
    const val STOP_TITLE = "Stop compass session?"
    const val STOP_BODY = "Nothing will be saved. Keep turning the drone until it saves by itself (about 2 minutes)."
    const val KEEP = "Keep turning"
    const val STOP_ANYWAY = "Stop anyway"
    const val STOP_WITHOUT_SAVING = "Stop without saving"

    fun guidance(mag: Int, system: Int): String {
        val m = mag.coerceIn(0, 3)
        return if (m == 3 && system >= 2) ALMOST else KEEP_TURNING.format(Locale.US, m)
    }

    fun progress(mag: Int): Float = mag.coerceIn(0, 3) / 3f

    /** Confirm before ending only while mag calibration is still below 3. */
    fun endNeedsConfirm(mag: Int): Boolean = mag < 3
}

/** Diagnostic lines that must reach the debug log (kept at the default level). */
object BtrxFieldLog {
    fun debug(log: BtrxClient.Logger, line: String) = log.debug(line)
    fun debugAll(log: BtrxClient.Logger, lines: List<String>) {
        for (line in lines) log.debug(line)
    }
}
