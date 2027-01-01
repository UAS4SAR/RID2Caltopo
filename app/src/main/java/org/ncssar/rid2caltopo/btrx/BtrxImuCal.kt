package org.ncssar.rid2caltopo.btrx

import java.util.Locale
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/**
 * The Drone Pod's IMU calibration (firmware/PROTOCOL.md "IMU_CAL"). Pure Kotlin, owned by
 * [BtrxDeskPodModel], which sends the requests this returns (IMU_CAL to the paired pod's node,
 * like STEER_MUTE) and feeds back the paired pod's IMU_CAL_ACK, STEER, HEALTH and ORIENT frames.
 * Keep the same names in Swift. Not thread-safe: the model's lock guards it.
 *
 * Mount flow (unchanged): Calibrate sends level (op 1); a good level step offers the starboard
 * step (op 2) after [STBD_COUNTDOWN_MS]. Check is op 3, Clear is op 0. One request at a time,
 * matched by tag and op.
 *
 * Compass session (op 4 / op 5, BNO055, its own [CompassState]): started and ended only by a
 * user tap. The pod saves a finished session by itself and sends an unsolicited IMU_CAL_ACK.
 * Nothing here sends on its own except the starboard request when the mount countdown ends.
 */
class BtrxImuCal {
    enum class Step {
        IDLE,
        /** Level request out; the pod must be held level and still. */
        LEVEL,
        /** Level step done; waiting for the operator to start the starboard step. */
        STBD_READY,
        /** Counting down while the operator tips the starboard side down. */
        STBD_COUNTDOWN,
        /** Starboard-down request out; hold the tip still. */
        STBD,
        CALIBRATED,
        FAILED,
        CLEARING,
        CHECKING,
    }

    enum class CompassState { NONE, STARTING, OPEN, ENDING, SAVED, NOT_SAVED, ENDED, OVER_UNKNOWN }

    data class Request(val op: Int, val tag: Int, val airframe: Int? = null)

    /** The pod [queueImuCal] sent this request to. Null until the model remembers it. */
    data class Target(val node: Long, val podId: Long)

    data class CompassView(
        val state: CompassState,
        val message: String,
        /** Paired, no request out, mount idle, and not already in a session. The screen also requires a paired pod. */
        val canStart: Boolean,
        /** Session is open and no request is out. */
        val canEnd: Boolean,
        /** A finished compass result can be dismissed. */
        val canClose: Boolean,
        /** Newest of ORIENT.cal, an ack's cal, and HEALTH imu_cal. */
        val calStatus: Int?,
        /** Newest HEALTH/ack hdg_q. An ORIENT with the trusted bit sets this to 3. */
        val hdgQ: Int?,
        val trusted: Boolean?,
        /** From ORIENT. Null until one arrives. */
        val fieldOff: Boolean?,
        val magUt: Int?,
        val headingDeg: Double?,
        /** IMU_CAL_ACK / HEALTH flags bit 4. False after a successful clear. */
        val compassSaved: Boolean?,
        val repeatPartA: Boolean?,
        /** Null when none or not reported. */
        val airframe: Int?,
        val refUt: Int?,
        /** Seconds since the session opened, while [CompassState.OPEN]. */
        val sessionElapsedS: Int?,
        /** An ORIENT arrived within [ORIENT_FRESH_MS] of the view's clock. */
        val orientFresh: Boolean,
    )

    data class View(
        val step: Step,
        val message: String,
        /** Seconds left in [Step.STBD_COUNTDOWN]. */
        val countdownS: Int,
        /** A request is out and no answer has come yet. */
        val waiting: Boolean,
        /** "Calibrate" (or "Start again"): sends the level step. */
        val canStart: Boolean,
        /** "Start starboard step" (after level) or "Retry starboard step" (after a failed one, level kept). */
        val canStartStarboard: Boolean,
        /** "Cancel calibration": ends the flow. */
        val canCancel: Boolean,
        /** "Close": ends a finished result. */
        val canClose: Boolean,
        /** "Check". Clear uses [canClear]: it is off while a compass session is open. */
        val canCheckOrClear: Boolean,
        /** "Clear saved calibration". Off while a compass session is open (end it first). */
        val canClear: Boolean,
        /** Null when not known yet. */
        val calibrated: Boolean?,
        /** Where [calibrated] came from. */
        val calibratedFromSteer: Boolean,
        val lastAck: P.ImuCalAck?,
        val failedStatus: Int?,
        val compass: CompassView,
    )

    private var step = Step.IDLE
    private var message = ""
    private var pending: Request? = null
    /** Set by the model when it actually sends [pending]. */
    private var pendingTarget: Target? = null
    /** One timeout sentence, taken once by the model so it can log it. */
    private var timeoutNotice: String? = null
    private var pendingSentMs = 0L
    private var countdownEndMs = 0L
    private var lastTag = 0
    private var lastAck: P.ImuCalAck? = null
    private var failedStatus: Int? = null
    /** The pod holds a good level step (ACK flags bit 1), so the starboard step can be (re)tried. */
    private var levelHeld = false
    private var calibrated: Boolean? = null
    private var calibratedFromSteer = false
    private var lastNowMs = 0L

    private var compassState = CompassState.NONE
    private var compassMessage = ""
    /** Tag of the op 4 that opened the session. An unsolicited result carries it. */
    private var startTag: Int? = null
    private var openedAtMs = 0L
    private var lastSessionSeenMs = 0L
    private var sessionResult = false

    private var calStatus: Int? = null
    private var calAtMs: Long? = null
    private var hdgQ: Int? = null
    private var hdgAtMs: Long? = null
    private var trusted: Boolean? = null
    private var trustedAtMs: Long? = null
    private var compassSaved: Boolean? = null
    private var savedAtMs: Long? = null
    private var repeatPartA: Boolean? = null
    private var repeatAtMs: Long? = null
    private var airframe: Int? = null
    private var refUt: Int? = null
    private var fieldOff: Boolean? = null
    private var magUt: Int? = null
    private var headingDeg: Double? = null
    private var lastOrientMs = 0L
    /** 63-byte HEALTH imu_cal, a 20-byte ACK, or an ORIENT. */
    private var sawBno = false

    val currentStep: Step get() = step

    /** Forget everything (the paired pod was forgotten or replaced). */
    fun reset() {
        step = Step.IDLE; message = ""; pending = null; pendingTarget = null; timeoutNotice = null; countdownEndMs = 0
        lastAck = null; failedStatus = null; levelHeld = false
        calibrated = null; calibratedFromSteer = false
        sawBno = false
        clearCompass(keepFacts = false)
    }

    /** True once a BNO055 calibration tail, extended ack, or ORIENT has been seen. */
    fun sawBno055(): Boolean = sawBno

    private fun busy(): Boolean = pending != null || step == Step.STBD_COUNTDOWN

    private fun compassBlocksMount(): Boolean =
        compassState == CompassState.STARTING || compassState == CompassState.OPEN || compassState == CompassState.ENDING

    private fun send(op: Int, nowMs: Long, airframe: Int? = null): Request {
        lastTag = lastTag % 255 + 1 // 1..255
        val r = Request(op, lastTag, airframe)
        pending = r
        pendingTarget = null
        pendingSentMs = nowMs
        if (op == P.IMUCAL_OP_SESSION) startTag = lastTag
        return r
    }

    /** "Calibrate" / "Start again": the level step. Null while another request, the countdown, or a compass session runs. */
    fun start(nowMs: Long): Request? {
        lastNowMs = nowMs
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            org.ncssar.rid2caltopo.core.R2cNative.imuCanStart(busy(), compassBlocksMount())?.let { if (!it) return null }
        } else if (busy() || compassBlocksMount()) return null
        step = Step.LEVEL; message = HOLD_LEVEL; failedStatus = null; levelHeld = false
        return send(P.IMUCAL_OP_LEVEL, nowMs)
    }

    /** "Start starboard step" / "Retry starboard step": begins the countdown. */
    fun startStarboard(nowMs: Long): Boolean {
        lastNowMs = nowMs
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            val allowed = org.ncssar.rid2caltopo.core.R2cNative.imuCanStartStarboard(
                busy(), compassBlocksMount(), step == Step.STBD_READY, step == Step.FAILED && levelHeld,
            )
            if (allowed == false) return false
            if (allowed == null && (busy() || compassBlocksMount() || !(step == Step.STBD_READY || (step == Step.FAILED && levelHeld)))) return false
        } else if (busy() || compassBlocksMount() || !(step == Step.STBD_READY || (step == Step.FAILED && levelHeld))) return false
        step = Step.STBD_COUNTDOWN; message = TIP_STBD; failedStatus = null
        countdownEndMs = nowMs + STBD_COUNTDOWN_MS
        return true
    }

    /** "Check": status (op 3). Also works during an open compass session (still one request at a time). */
    fun check(nowMs: Long): Request? {
        lastNowMs = nowMs
        if (busy() || step !in IDLE_STEPS) return null
        step = Step.CHECKING; message = "Asking the Drone Pod which calibration it uses…"; failedStatus = null
        return send(P.IMUCAL_OP_QUERY, nowMs)
    }

    /**
     * "Clear saved calibration": clear (op 0). Refused while a compass session is open
     * (that would cancel it; end the session first).
     */
    fun clear(nowMs: Long): Request? {
        lastNowMs = nowMs
        if (busy() || step !in IDLE_STEPS || compassState == CompassState.OPEN) return null
        step = Step.CLEARING; message = "Clearing the saved calibration on the Drone Pod…"; failedStatus = null
        return send(P.IMUCAL_OP_CLEAR, nowMs)
    }

    /**
     * "Start compass session": op 4. [airframe] 0 (the default; this app has no airframe concept yet)
     * sends the 2-byte form. Null while a request is out, the mount flow is mid-step, or a session
     * is starting, open, or ending.
     */
    fun startCompass(nowMs: Long, airframe: Int = 0): Request? {
        lastNowMs = nowMs
        if (pending != null || step !in IDLE_STEPS || compassBlocksMount()) return null
        compassState = CompassState.STARTING
        compassMessage = ASKING_SESSION
        return send(P.IMUCAL_OP_SESSION, nowMs, airframe.takeIf { it != 0 })
    }

    /** "End session": op 5. Saves nothing. Null unless a session is open and no request is out. */
    fun endCompass(nowMs: Long): Request? {
        lastNowMs = nowMs
        if (pending != null || compassState != CompassState.OPEN) return null
        compassState = CompassState.ENDING
        compassMessage = ENDING_SESSION
        return send(P.IMUCAL_OP_SESSION_END, nowMs)
    }

    /** "Close" on a finished compass result. Live facts (cal, saved, field) stay. */
    fun closeCompass() {
        if (compassState !in COMPASS_FINISHED) return
        compassState = CompassState.NONE
        compassMessage = ""
    }

    /**
     * About once a second: the mount countdown (returns the starboard request when it ends),
     * the answer timeout, and the compass safety net (no send).
     */
    fun tick(nowMs: Long): Request? {
        lastNowMs = nowMs
        val p = pending
        if (p != null) {
            if (nowMs - pendingSentMs >= ACK_TIMEOUT_MS) timeout(p)
        } else if (step == Step.STBD_COUNTDOWN && nowMs >= countdownEndMs) {
            step = Step.STBD; message = HOLD_TIP
            return send(P.IMUCAL_OP_STBD, nowMs)
        }
        if (compassState == CompassState.OPEN && openedAtMs != 0L && nowMs - openedAtMs >= SESSION_MAX_MS + 30_000L) {
            compassState = CompassState.OVER_UNKNOWN
            compassMessage = NO_WORD
        }
        return null
    }

    /** The model sent [r] to this pod. Ignored when [r] is no longer the request out. */
    fun rememberTarget(r: Request, node: Long, podId: Long) {
        if (pending == r) pendingTarget = Target(node, podId)
    }

    /** The timeout sentence from the latest [tick], once. Null when the last tick did not time out. */
    fun takeTimeoutNotice(): String? {
        val text = timeoutNotice
        timeoutNotice = null
        return text
    }

    /** The model could not send [r] (no paired pod, or the Desk Pod is not connected). */
    fun notSent(r: Request?, reason: String) {
        if (if (r == null) busy() else pending != r) return
        val op = r?.op ?: pending?.op
        pending = null
        pendingTarget = null
        if (op == P.IMUCAL_OP_SESSION || op == P.IMUCAL_OP_SESSION_END) {
            compassState = CompassState.OVER_UNKNOWN
            compassMessage = reason
            return
        }
        step = Step.FAILED; message = reason; failedStatus = null
        if (compassBlocksMount()) {
            compassState = CompassState.OVER_UNKNOWN
            compassMessage = reason
        }
    }

    /** "Cancel calibration": ends the mount flow in the app; nothing is sent to the pod. */
    fun cancel() {
        if (step !in FLOW_STEPS) return
        val sentStbd = pending?.op == P.IMUCAL_OP_STBD
        pending = null
        pendingTarget = null
        step = Step.IDLE
        message = if (sentStbd) CANCELLED_AFTER_STBD else CANCELLED
    }

    /** "Close": ends a finished mount result (calibrated, failed, or a check/clear answer). */
    fun close() {
        if (step == Step.CALIBRATED || step == Step.FAILED || step == Step.IDLE) {
            step = Step.IDLE; message = ""; failedStatus = null
        }
    }

    /**
     * The link to the Desk Pod ended. A mount request or countdown still fails as before.
     * An open compass session becomes [CompassState.OVER_UNKNOWN]: the pod may still be in it.
     */
    fun linkLost(reason: String) {
        val op = pending?.op
        val was = compassState
        val mountBusy = busy()
        if (mountBusy && op != P.IMUCAL_OP_SESSION && op != P.IMUCAL_OP_SESSION_END) {
            pending = null
            pendingTarget = null
            step = Step.FAILED
            message = "The link to the Desk Pod was lost ($reason)."
            failedStatus = null
        } else if (mountBusy) {
            pending = null
            pendingTarget = null
        }
        if (was == CompassState.STARTING || was == CompassState.OPEN || was == CompassState.ENDING) {
            compassState = CompassState.OVER_UNKNOWN
            compassMessage = if (was == CompassState.OPEN && op == null) LINK_LOST_OPEN
            else "The link to the Desk Pod was lost ($reason)."
        }
    }

    /** STEER from the paired pod: bit 6 says a saved calibration is in use; it is only set while the IMU is ok. */
    fun onSteer(imuOk: Boolean, imuCal: Boolean) {
        if (!imuOk) return
        calibrated = imuCal; calibratedFromSteer = true
    }

    /**
     * ORIENT from the paired pod. Stores the latest orientation. It carries no session flag
     * and does not end a session.
     */
    fun onOrient(o: P.Orient, nowMs: Long) {
        lastNowMs = nowMs
        lastOrientMs = nowMs
        // Build 0x011C on a BMI160 sends empty ORIENT frames with flags 0x00. Only a magnetic
        // heading (ORI_F_MAGNETIC, set by a BNO055 in NDOF) marks the pod as a BNO055.
        if (o.magnetic) sawBno = true
        noteCal(o.cal, nowMs)
        noteTrusted(o.trusted, nowMs)
        if (o.trusted) noteHdg(3, nowMs)
        fieldOff = o.fieldOff
        magUt = o.magUt
        headingDeg = o.headingDeg
    }

    /**
     * HEALTH imu_cal from the paired pod, or null on a HEALTH with no calibration tail.
     * A tail whose session bit is clear ends an open session only after [HEALTH_GRACE_MS],
     * so a HEALTH built before the start can still be in flight.
     */
    fun onHealth(imuCal: P.HealthImuCal?, nowMs: Long) {
        lastNowMs = nowMs
        if (imuCal == null) return
        // Build 0x011D says explicitly that the IMU has no compass; otherwise a calibration tail means a BNO055.
        if (imuCal.flags and P.IMUCAL_F_NO_COMPASS != 0) sawBno = false else sawBno = true
        noteCal(imuCal.cal, nowMs)
        noteHdg(imuCal.hdgQ, nowMs)
        noteTrusted(imuCal.flags and P.IMUCAL_F_TRUSTED != 0, nowMs)
        noteSaved(imuCal.flags and P.IMUCAL_F_COMPASS_SAVED != 0, nowMs)
        noteRepeat(imuCal.flags and P.IMUCAL_F_REPEAT_PART_A != 0, nowMs)
        if (compassState != CompassState.OPEN) return
        if (imuCal.flags and P.IMUCAL_F_SESSION != 0) {
            lastSessionSeenMs = nowMs
            return
        }
        if (nowMs - openedAtMs >= HEALTH_GRACE_MS) resolveSessionOver(imuCal.flags and P.IMUCAL_F_TRUSTED != 0)
    }

    /**
     * IMU_CAL_ACK from the paired pod. True when it answered the request out, or when it was
     * the unsolicited compass-session result for [startTag]. [takeSessionResult] is then true.
     * An op-4 ack with a different tag is ignored.
     */
    fun onAck(ack: P.ImuCalAck, nowMs: Long = Long.MIN_VALUE): Boolean {
        sessionResult = false
        if (ack.flags and P.IMUCAL_F_NO_COMPASS != 0) {
            sawBno = false
        } else if (ack.cal != null) {
            sawBno = true
        }
        val t = if (nowMs == Long.MIN_VALUE) lastNowMs else nowMs.also { lastNowMs = it }
        if (ack.op == P.IMUCAL_OP_SESSION && startTag != null && ack.tag != startTag) return false
        calibrated = ack.calibrated
        calibratedFromSteer = false
        if (ack.cal != null) applyExtended(ack, t)
        val p = pending
        if (p != null && ack.tag == p.tag && ack.op == p.op) {
            pending = null
            pendingTarget = null
            lastAck = ack
            levelHeld = ack.levelHeld
            when (p.op) {
                P.IMUCAL_OP_LEVEL -> if (ack.status == P.IMUCAL_OK) {
                    levelHeld = true
                    step = Step.STBD_READY; failedStatus = null
                    message = "Level step done (board ${deg(ack.tiltX2)} from flat in the lid). $NEXT_STBD"
                } else fail(p.op, ack.status)
                P.IMUCAL_OP_STBD -> if (ack.status == P.IMUCAL_OK) {
                    step = Step.CALIBRATED; failedStatus = null; levelHeld = false
                    calibrated = true
                    message = "Calibrated. The pod read roll ${signedDeg(ack.rollX2)} for the tip (pitch ${signedDeg(ack.pitchX2)}). It is saved on the pod."
                } else fail(p.op, ack.status)
                P.IMUCAL_OP_CLEAR -> if (ack.status == P.IMUCAL_OK) {
                    step = Step.IDLE; failedStatus = null; levelHeld = false
                    calibrated = false
                    clearCompassFacts()
                    message = CLEARED
                } else fail(p.op, ack.status)
                P.IMUCAL_OP_SESSION -> onSessionOpen(ack, t)
                P.IMUCAL_OP_SESSION_END -> onSessionEnd(ack)
                else -> if (ack.status == P.IMUCAL_OK || ack.status == P.IMUCAL_BUSY) {
                    step = Step.IDLE; failedStatus = null
                    message = describe(ack)
                } else fail(p.op, ack.status)
            }
            if (p.op == P.IMUCAL_OP_QUERY && !ack.sessionOpen && compassState in SESSION_WATCH) {
                resolveSessionOver(ack.trusted)
            }
            return true
        }
        return takeUnsolicited(ack)
    }

    /** True once after [onAck] handled an unsolicited compass-session result. */
    fun takeSessionResult(): Boolean = sessionResult.also { sessionResult = false }

    fun view(nowMs: Long): View = View(
        step = step,
        message = message,
        countdownS = if (step == Step.STBD_COUNTDOWN) ((countdownEndMs - nowMs + 999) / 1000).toInt().coerceAtLeast(0) else 0,
        waiting = pending != null,
        canStart = !busy() && step !in FLOW_STEPS && step != Step.CLEARING && step != Step.CHECKING && !compassBlocksMount(),
        canStartStarboard = !busy() && !compassBlocksMount() && (step == Step.STBD_READY || (step == Step.FAILED && levelHeld)),
        canCancel = step in FLOW_STEPS,
        canClose = step == Step.CALIBRATED || step == Step.FAILED || (step == Step.IDLE && message.isNotEmpty()),
        canCheckOrClear = !busy() && step in IDLE_STEPS,
        canClear = !busy() && step in IDLE_STEPS && compassState != CompassState.OPEN,
        calibrated = calibrated,
        calibratedFromSteer = calibratedFromSteer,
        lastAck = lastAck,
        failedStatus = failedStatus,
        compass = compassView(nowMs),
    )

    private fun compassView(nowMs: Long) = CompassView(
        state = compassState,
        message = compassMessage,
        canStart = pending == null && step in IDLE_STEPS && compassState in COMPASS_STARTABLE,
        canEnd = compassState == CompassState.OPEN && pending == null,
        canClose = compassState in COMPASS_FINISHED,
        calStatus = calStatus,
        hdgQ = hdgQ,
        trusted = trusted,
        fieldOff = fieldOff,
        magUt = magUt,
        headingDeg = headingDeg,
        compassSaved = compassSaved,
        repeatPartA = repeatPartA,
        airframe = airframe,
        refUt = refUt,
        sessionElapsedS = if (compassState == CompassState.OPEN && openedAtMs > 0L)
            ((nowMs - openedAtMs) / 1000).toInt().coerceAtLeast(0) else null,
        orientFresh = lastOrientMs > 0L && nowMs - lastOrientMs <= ORIENT_FRESH_MS,
    )

    private fun onSessionOpen(ack: P.ImuCalAck, t: Long) {
        when {
            ack.status == P.IMUCAL_OK && ack.sessionOpen -> {
                compassState = CompassState.OPEN
                openedAtMs = t
                lastSessionSeenMs = t
                compassMessage = SESSION_OPEN
            }
            ack.status == P.IMUCAL_OK -> {
                compassState = CompassState.NOT_SAVED
                compassMessage = "The pod did not open a session."
            }
            ack.status == P.IMUCAL_BUSY -> {
                compassState = CompassState.NOT_SAVED
                compassMessage = "The pod is measuring a level or starboard step; wait and try again."
            }
            else -> {
                compassState = CompassState.NOT_SAVED
                compassMessage = statusText(ack.status)
            }
        }
    }

    private fun onSessionEnd(ack: P.ImuCalAck) {
        // A result ack that arrived first already says what the session did.
        if (compassState == CompassState.SAVED || compassState == CompassState.NOT_SAVED) return
        when (ack.status) {
            P.IMUCAL_OK -> {
                compassState = CompassState.ENDED
                compassMessage = "Compass session ended. Nothing was saved by ending it early."
            }
            P.IMUCAL_NO_SESSION -> {
                compassState = CompassState.OVER_UNKNOWN
                compassMessage = statusText(P.IMUCAL_NO_SESSION)
            }
            else -> {
                compassState = CompassState.NOT_SAVED
                compassMessage = statusText(ack.status)
            }
        }
    }

    private fun takeUnsolicited(ack: P.ImuCalAck): Boolean {
        if (ack.op != P.IMUCAL_OP_SESSION || ack.tag != startTag) return false
        if (compassState !in SESSION_WATCH) return false
        when (ack.status) {
            P.IMUCAL_OK -> if (!ack.sessionOpen) {
                compassState = CompassState.SAVED
                compassMessage = savedText(ack)
            } else return false
            P.IMUCAL_FIELD_DISTURBED, P.IMUCAL_SESSION_TIMEOUT -> {
                compassState = CompassState.NOT_SAVED
                compassMessage = statusText(ack.status)
            }
            else -> return false
        }
        sessionResult = true
        return true
    }

    private fun resolveSessionOver(trustedNow: Boolean) {
        if (trustedNow) {
            compassState = CompassState.SAVED
            compassMessage = "The session is over and the pod reports a trusted heading (calibration saved)."
        } else {
            compassState = CompassState.OVER_UNKNOWN
            compassMessage = "The session is over. The pod does not report a trusted heading: nothing may have been saved. Try again if you need a compass calibration."
        }
    }

    private fun applyExtended(ack: P.ImuCalAck, t: Long) {
        ack.cal?.let { noteCal(it, t) }
        ack.hdgQ?.let { noteHdg(it, t) }
        noteTrusted(ack.trusted, t)
        noteSaved(ack.compassSaved, t)
        noteRepeat(ack.repeatPartA, t)
        if (ack.airframe != null) airframe = ack.airframe.takeIf { it != 0 }
        if (ack.refUt != null) refUt = ack.refUt.takeIf { it != 0 }
    }

    private fun noteCal(v: Int, t: Long) { if (fresher(t, calAtMs)) { calStatus = v; calAtMs = t } }
    private fun noteHdg(v: Int, t: Long) { if (fresher(t, hdgAtMs)) { hdgQ = v; hdgAtMs = t } }
    private fun noteTrusted(v: Boolean, t: Long) { if (fresher(t, trustedAtMs)) { trusted = v; trustedAtMs = t } }
    private fun noteSaved(v: Boolean, t: Long) { if (fresher(t, savedAtMs)) { compassSaved = v; savedAtMs = t } }
    private fun noteRepeat(v: Boolean, t: Long) { if (fresher(t, repeatAtMs)) { repeatPartA = v; repeatAtMs = t } }

    /** True when [t] is newer than [at]. A null [at] has never been set (not [Long.MIN_VALUE]). */
    private fun fresher(t: Long, at: Long?): Boolean = at == null || t >= at

    /** Op 0 succeeded: the pod dropped mount, compass profile, reference field, airframe, and any session. */
    private fun clearCompassFacts() {
        compassState = CompassState.NONE
        compassMessage = ""
        startTag = null
        openedAtMs = 0L
        lastSessionSeenMs = 0L
        compassSaved = false
        savedAtMs = lastNowMs
        airframe = null
        refUt = null
        repeatPartA = null
        repeatAtMs = null
    }

    private fun clearCompass(keepFacts: Boolean) {
        compassState = CompassState.NONE
        compassMessage = ""
        startTag = null
        openedAtMs = 0L
        lastSessionSeenMs = 0L
        sessionResult = false
        if (keepFacts) return
        calStatus = null; calAtMs = null
        hdgQ = null; hdgAtMs = null
        trusted = null; trustedAtMs = null
        compassSaved = null; savedAtMs = null
        repeatPartA = null; repeatAtMs = null
        airframe = null; refUt = null
        fieldOff = null; magUt = null; headingDeg = null
        lastOrientMs = 0L
    }

    private fun fail(op: Int, status: Int) {
        step = Step.FAILED; failedStatus = status
        message = "${opLabel(op)}: ${statusText(status)}"
    }

    private fun timeout(p: Request) {
        val text = timeoutText(p.op, pendingTarget)
        pending = null
        pendingTarget = null
        timeoutNotice = text
        if (p.op == P.IMUCAL_OP_SESSION || p.op == P.IMUCAL_OP_SESSION_END) {
            compassState = CompassState.OVER_UNKNOWN
            compassMessage = text
            return
        }
        if (p.op == P.IMUCAL_OP_LEVEL) levelHeld = false
        step = Step.FAILED; failedStatus = null
        message = text
        if (compassState == CompassState.STARTING || compassState == CompassState.OPEN || compassState == CompassState.ENDING) {
            compassState = CompassState.OVER_UNKNOWN
            compassMessage = text
        }
    }

    companion object {
        /** Give up on an answer after this long (pod A answers "no IMU" itself after 6 s). */
        const val ACK_TIMEOUT_MS = 8_000L
        /** Countdown before the starboard-down request, as r2c_sim's 3 s. */
        const val STBD_COUNTDOWN_MS = 3_000L
        /** A HEALTH built before the session opened may still be in flight this long. */
        const val HEALTH_GRACE_MS = 15_000L
        /** The pod ends a compass session on its own after this long (status 12, nothing saved). */
        const val SESSION_MAX_MS = 300_000L
        /** ORIENT during a session is fresh for the screen this long after it arrives. */
        const val ORIENT_FRESH_MS = 6_000L

        val FLOW_STEPS = setOf(Step.LEVEL, Step.STBD_READY, Step.STBD_COUNTDOWN, Step.STBD)
        val IDLE_STEPS = setOf(Step.IDLE, Step.CALIBRATED, Step.FAILED)
        private val COMPASS_STARTABLE = setOf(
            CompassState.NONE, CompassState.SAVED, CompassState.NOT_SAVED, CompassState.ENDED, CompassState.OVER_UNKNOWN,
        )
        private val COMPASS_FINISHED = setOf(
            CompassState.SAVED, CompassState.NOT_SAVED, CompassState.ENDED, CompassState.OVER_UNKNOWN,
        )
        /** States in which a session-over signal (check ack, HEALTH, or the result ack) still applies. */
        private val SESSION_WATCH = setOf(CompassState.OPEN, CompassState.ENDING, CompassState.OVER_UNKNOWN)

        const val HOLD_LEVEL = "Hold the pod level and still. Measuring for about 2 seconds…"
        const val NEXT_STBD = "Next: tap Start starboard step, then tip the starboard side down about 20° and hold it still before the countdown ends."
        const val TIP_STBD = "Tip the starboard side down about 20° and hold it still."
        const val HOLD_TIP = "Hold the tip still. Measuring for about 1 second…"
        const val CANCELLED = "Calibration cancelled. Nothing was saved; the pod keeps the calibration it had."
        const val CANCELLED_AFTER_STBD = "Calibration cancelled. The starboard step had already been sent: if it worked, the pod saved it. Tap Check to see."
        const val ASKING_SESSION = "Asking the Drone Pod to open a compass session…"
        const val SESSION_OPEN = "Compass session open. Turn the drone slowly through figure-eights and quarter turns, then hold it still."
        const val ENDING_SESSION = "Ending the compass session…"
        const val CLEARED = "Everything saved on the pod was cleared: mount, compass profile, reference field and airframe tag; any compass session was cancelled. The pod uses the mounting set in its firmware build."
        const val NO_WORD = "No word from the pod about the session. Tap Check."
        const val LINK_LOST_OPEN = "The link to the Desk Pod was lost; the pod may still be in the session. Reconnect and tap Check."

        /**
         * Timeout sentence. [target] is the pod the request was sent to; without one the
         * sentence says "the Drone Pod" and does not invent a name.
         */
        fun timeoutText(op: Int, target: Target?): String {
            val who = if (target == null) "the Drone Pod" else
                "Drone Pod ${BtrxClient.nodeName(target.node)} (pod %08x)".format(Locale.US, target.podId and 0xFFFFFFFFL)
            return "${opLabel(op)}: no response from $who within ${ACK_TIMEOUT_MS / 1000} s. Check the link; IMU calibration needs Drone Pod firmware 0x0102 or later."
        }

        fun opLabel(op: Int): String = when (op) {
            P.IMUCAL_OP_LEVEL -> "Level step"
            P.IMUCAL_OP_STBD -> "Starboard step"
            P.IMUCAL_OP_CLEAR -> "Clear"
            P.IMUCAL_OP_QUERY -> "Check"
            P.IMUCAL_OP_SESSION -> "Compass session"
            P.IMUCAL_OP_SESSION_END -> "End compass session"
            else -> "Request $op"
        }

        /** IMU_CAL_ACK status in plain words, with what to do (PROTOCOL.md status table). */
        fun statusText(status: Int): String = when (status) {
            P.IMUCAL_OK -> "OK."
            P.IMUCAL_MOTION -> "The pod moved too much. Hold it still and try again."
            P.IMUCAL_TILT_SMALL -> "The tip was too small (under 8°). Tip the starboard side down further, about 20°, and try again."
            P.IMUCAL_NOT_LEVEL -> "The pod was not level (more than 20° off flat). Set it level and start again."
            P.IMUCAL_NEED_LEVEL -> "The level step is needed first. Start again with the pod level."
            P.IMUCAL_NO_IMU -> "No answer from the motion sensor: the port board or its IMU did not respond. Check the cable between the boards."
            P.IMUCAL_NOT_ROLL -> "That was not a roll: the tip was mostly nose up or down, or diagonal. Tip only the starboard side down and try again."
            P.IMUCAL_BAD_OP -> "The Drone Pod did not accept the request."
            P.IMUCAL_SAVE_FAIL -> "Worked out but not saved: in use until the pod is powered off. Try the starboard step again."
            P.IMUCAL_BUSY -> "The pod is still measuring. Wait a moment and try again."
            P.IMUCAL_NO_COMPASS -> "No compass on this Drone Pod (LSM6DSOX build, or the chip is not in NDOF mode)."
            P.IMUCAL_FIELD_DISTURBED -> "The field was disturbed or the chip reported an error. Nothing was saved. Move away from steel, power and vehicles and try again."
            P.IMUCAL_SESSION_TIMEOUT -> "The session timed out after 5 minutes. Nothing was saved."
            P.IMUCAL_NO_SESSION -> "The pod had no session open: it already finished or timed out. Tap Check to see whether a compass calibration is saved."
            else -> "Unknown answer from the pod (status $status)."
        }

        fun savedText(a: P.ImuCalAck): String {
            val q = a.hdgQ?.let { " Heading quality: ${P.hdgQName(it)}." } ?: ""
            val ref = a.refUt?.let { " Reference field $it µT." } ?: ""
            return "Compass calibration saved on the pod.$q$ref"
        }

        /** The "Check" answer in words. */
        fun describe(a: P.ImuCalAck): String {
            if (a.status == P.IMUCAL_BUSY) return "The pod is still measuring a calibration step."
            val mount = if (a.face == P.IMU_UNKNOWN && a.yPoints == P.IMU_UNKNOWN) "" else
                " Board ${faceWords(a.face)}, its Y arrow pointing ${yWords(a.yPoints)}."
            val cal = if (a.calibrated) "A saved calibration is in use." else "No saved calibration: the pod uses the mounting set in its firmware build."
            return "$cal$mount Roll now ${signedDeg(a.rollX2)}, pitch ${signedDeg(a.pitchX2)}."
        }

        fun faceWords(face: Int): String = when (face) { 0 -> "component side up"; 1 -> "component side down"; else -> "facing unknown" }
        fun yWords(y: Int): String = when (y) { 0 -> "forward"; 1 -> "aft"; 2 -> "to port"; 3 -> "to starboard"; else -> "unknown" }

        fun deg(x2: Int): String = String.format(Locale.US, "%.1f°", x2 / 2.0)
        fun signedDeg(x2: Int): String = String.format(Locale.US, "%+.1f°", x2 / 2.0)

        /** "Calibration: system 3, gyro 3, accel 1, mag 2 (3 is full)". */
        fun calLine(cal: Int): String =
            "Calibration: system ${P.calSys(cal)}, gyro ${P.calGyro(cal)}, accel ${P.calAccel(cal)}, mag ${P.calMag(cal)} (3 is full)"

        /** "Heading: trusted" when the pod says so, otherwise "Heading quality: fair". */
        fun hdgLine(hdgQ: Int?, trusted: Boolean?): String? = when {
            trusted == true -> "Heading: trusted"
            hdgQ != null -> "Heading quality: ${P.hdgQName(hdgQ)}"
            else -> null
        }

        /** Field strength from ORIENT. The screen adds the field-off warning itself. */
        fun fieldLine(magUt: Int?, fieldOff: Boolean?): String? {
            if (magUt == null && fieldOff == null) return null
            return magUt?.let { "Magnetic field: $it µT" } ?: "Magnetic field: not reported"
        }

        /** The Desk Pod screen's calibration line. */
        fun calibratedLine(v: View): String = when (v.calibrated) {
            null -> "IMU calibration: not known yet (tap Check)."
            true -> "IMU calibration: a saved calibration is in use (${if (v.calibratedFromSteer) "STEER" else "the pod's answer"})."
            false -> "IMU calibration: none saved; the pod uses the mounting set in its firmware build (${if (v.calibratedFromSteer) "STEER" else "the pod's answer"})."
        }
    }
}
