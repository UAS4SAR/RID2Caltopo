package org.ncssar.rid2caltopo.btrx

import java.util.Locale

/**
 * Which app mutes the Drone Pod should hold (RC-30). Pure: the Desk Pod model sends the
 * frames this plans, on the same queue as SCAN_CFG. The pod keeps at most
 * [POD_MUTE_LIMIT_LEGACY] src ids before build [MUTE32_FIRST_BUILD], and [POD_MUTE_LIMIT_MAX]
 * after it, in memory, with no ack for op 1 / 2. A refused add can teach a lower cap.
 *
 * Priority, then first-heard order: own aircraft the user confirmed, then row ignores,
 * category rules, then the user's mutes. While Pinpoint is open, [PRIO_TEMP] fills only the
 * slots left after that set (loudest first). A rotation link follows the device's current
 * src id (op 2 on the old id). A DJI name or a launch-point tag is never a mute.
 */
object BtrxPodMuteSync {
    const val POD_MUTE_LIMIT_MAX = 32
    const val POD_MUTE_LIMIT_LEGACY = 8
    /** First build the firmware documents as allowing 32 mutes (the build after 0x010F). */
    const val MUTE32_FIRST_BUILD = 0x0110

    /** 32 at [MUTE32_FIRST_BUILD] and later. 8 when the build is older or not known yet. */
    fun limitForBuild(buildHash: Int?): Int {
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            org.ncssar.rid2caltopo.core.R2cNative.muteLimitForBuild(buildHash)?.let { return it }
        }
        return if (buildHash != null && buildHash >= MUTE32_FIRST_BUILD /* 0x0110 */) POD_MUTE_LIMIT_MAX else POD_MUTE_LIMIT_LEGACY
    }

    /**
     * Number to show the user. 32 from 0x0110, 8 when the build is known and older,
     * and null when the build is unknown (the planner still uses 8).
     */
    fun shownLimit(buildHash: Int?): Int? = when {
        buildHash == null -> null
        buildHash >= MUTE32_FIRST_BUILD -> POD_MUTE_LIMIT_MAX
        else -> POD_MUTE_LIMIT_LEGACY
    }
    const val MAX_FRAMES_PER_SEC = 4
    const val GONE_MS = 120_000L
    const val TAKE_GRACE_MS = 3_000L
    const val TAKE_HITS = 2
    const val NO_MUTES_STREAK = 5

    const val PRIO_OWN = "own"
    /** RC-33 row ignore. Ahead of rule-hidden sources, still behind own aircraft. */
    const val PRIO_ROW = "row"
    const val PRIO_USER = "user"
    /** RC-33 category rule. After row ignores, ahead of the user's other mutes. */
    const val PRIO_RULE = "rule"
    /** Pinpoint-only. Lowest priority. Never a user mute, ignore, or saved setting. */
    const val PRIO_TEMP = "temp"

    const val REASON_CLOSED = "closed"
    const val REASON_LOST = "lost"
    const val REASON_SWITCH = "switch"
    const val REASON_BACKGROUND = "background"
    const val REASON_KILLED = "killed"
    const val REASON_DISCONNECT = "disconnect"
    const val REASON_RESET = "reset"
    /** Shown on the Pinpoint panel while the temporary mute is in effect. */
    const val PINPOINT_TEMP_LINE = "Other sources muted while pinpointing"

    fun pinpointTempStart(target: Int, others: Int, sent: Int, appOnly: Int, limit: Int) =
        "BBMUTE pinpoint_temp start target=${hex(target)} others=$others sent=$sent app_only=$appOnly limit=$limit"

    fun pinpointTempEnd(reason: String, removed: Int, restored: Int) =
        "BBMUTE pinpoint_temp end reason=$reason removed=$removed restored=$restored"

    private fun hex(srcId: Int) = "%04x".format(Locale.US, srcId and 0xFFFF)

    const val REASON_NEW = "new"
    const val REASON_RESEND = "resend"
    const val REASON_RECONNECT = "reconnect"
    const val REASON_POD_RESTART = "pod_restart"
    /** Pod mute_count dropped with nothing in flight. The pod did not restart. */
    const val REASON_POD_CLEARED = "pod_cleared"
    const val REASON_SCAN = "scan"
    const val TRIGGER_SRC_T = "srcreport_t_back"
    const val TRIGGER_HEALTH = "health_uptime_back"
    const val TRIGGER_MUTE_COUNT = "mute_count_low"
    const val TRIGGER_LINK = "link"
    const val TRIGGER_SCAN = "scan"

    fun reasonForTrigger(trigger: String): String = when (trigger) {
        TRIGGER_MUTE_COUNT -> REASON_POD_CLEARED
        TRIGGER_LINK -> REASON_RECONNECT
        TRIGGER_SCAN -> REASON_SCAN
        else -> REASON_POD_RESTART
    }

    fun resetLog(reason: String, trigger: String, podTMs: Long?, prevTMs: Long?, podMute: Int, held: Int): String {
        val pod = podTMs?.toString() ?: "-"
        val prev = prevTMs?.toString() ?: "-"
        return "BBMUTE reset reason=$reason trigger=$trigger pod_t=$pod prev_t=$prev pod_mute=$podMute held=$held"
    }

    const val REASON_UNMUTE = "unmute"
    const val REASON_GONE = "gone"
    const val REASON_LINK = "link"

    fun notTakenWarning(label: String) = "Drone Pod did not take the mute for $label."
    fun noMutesWarning(n: Int) = "Drone Pod reports no mutes; the app is still muting $n source(s)."
    /** [limit] null omits the number (build not known yet). */
    fun overflowWarning(n: Int, limit: Int? = null): String {
        val full = if (limit == null) "Drone Pod mute list full" else "Drone Pod mute list full ($limit)"
        return "$full: $n lower-priority source(s) muted in the app only."
    }

    fun sendLog(op: String, srcId: Int, label: String, prio: String, reason: String) =
        "BBMUTE send op=$op src=$srcId label=$label prio=$prio reason=$reason"

    /** One source the snapshot still knows. [prio] null = heard, not a desired mute. */
    data class Source(
        val srcId: Int,
        val logicalId: Int,
        val label: String,
        val ageMs: Long,
        val firstHeardUs: Long,
        val prio: String?,
        /** Latest RSSI. Row and rule slots keep the loudest sources. */
        val rssiDbm: Int? = null,
        /** Kept for callers. Classify always leaves this false: a DJI name is not a mute. */
        val namedOwn: Boolean = false,
        /** The user marked this source "Not mine". Op 3 is never sent for it. */
        val ownBlocked: Boolean = false,
    )

    data class Send(val op: Int, val srcId: Int, val label: String, val prio: String, val reason: String) {
        val opName: String
            get() = when (op) {
                BtrxProtocol.MUTE_CLEAR -> "clear"
                BtrxProtocol.MUTE_REMOVE -> "remove"
                else -> "add"
            }
        val log: String get() = sendLog(opName, srcId, label.ifEmpty { "-" }, prio.ifEmpty { "-" }, reason)
    }

    data class Step(val frames: List<Send>, val logs: List<String>, val warnings: List<String>)

    /** [kept] is the planner's desired set. [acked] is what MUTE_ACK says the pod holds. */
    data class Held(val kept: Set<Int>, val acked: Set<Int>)

    /** Desired mutes in priority order, deduped by src id, capped at [limit]. */
    data class Desired(val kept: List<Source>, val overflow: Int)

    fun desired(sources: List<Source>, limit: Int = POD_MUTE_LIMIT_LEGACY): Desired {
        val ranked = sources.filter { it.srcId != 0 && it.prio != null }
            .sortedWith(
                compareBy<Source> { prioRank(it.prio) }
                    .thenByDescending {
                        if (it.prio == PRIO_ROW || it.prio == PRIO_RULE || it.prio == PRIO_TEMP) {
                            it.rssiDbm ?: Int.MIN_VALUE
                        } else 0
                    }
                    .thenBy { it.firstHeardUs }
                    .thenBy { it.srcId },
            )
        val seen = HashSet<Int>()
        val unique = ArrayList<Source>()
        for (s in ranked) if (seen.add(s.srcId)) unique += s
        val kept = unique.take(limit.coerceAtLeast(0))
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            org.ncssar.rid2caltopo.core.R2cNative.muteDesired(sources, limit)?.let { rust ->
                val byId = unique.associateBy { it.srcId }
                val rustKept = rust.kept.mapNotNull { byId[it] }
                return Desired(rustKept, rust.overflow.toInt())
            }
        }
        return Desired(kept, (unique.size - kept.size).coerceAtLeast(0))
    }

    internal fun prioRank(prio: String?) = when (prio) {
        PRIO_OWN -> 0
        PRIO_ROW -> 1
        PRIO_RULE -> 2
        PRIO_USER -> 3
        PRIO_TEMP -> 4
        else -> 5
    }

    /**
     * Own, then row, then rule, then user. Superseded addresses are left out (the live src id carries the mute).
     * Own is only a user answer of "Own aircraft" that is still ignored and not own-cleared.
     * A DJI name, a launch-point tag, and an own-suspect suggestion are not mutes.
     * A "Not mine" answer is own-cleared and not ignored, so it is never [PRIO_OWN].
     * [djiTelemetry] is unused: a DJI aircraft as the telemetry source does not mute.
     */
    fun classify(
        sources: List<BtrxBearingSource>,
        nowUs: Long,
        answers: BtrxOwnAnswers,
        userKeys: Set<Long>,
        userSrc: Set<Int>,
        userLogical: Set<Int>,
        rowSrc: Set<Int> = emptySet(),
        rowLogical: Set<Int> = emptySet(),
        ruleSrc: Set<Int> = emptySet(),
        ruleLogical: Set<Int> = emptySet(),
        djiTelemetry: Boolean = false,
        blocked: BtrxOwnAnswers = BtrxOwnAnswers(),
    ): List<Source> {
        return sources.filter { it.srcId != 0 && !it.superseded }.map { s ->
        val user = s.key in userKeys || (s.srcId != 0 && s.srcId in userSrc) ||
            (s.logicalId != 0 && s.logicalId in userLogical)
        val row = (s.srcId != 0 && s.srcId in rowSrc) || (s.logicalId != 0 && s.logicalId in rowLogical)
        val rule = (s.srcId != 0 && s.srcId in ruleSrc) || (s.logicalId != 0 && s.logicalId in ruleLogical)
        val ownBlocked = blocked.answered(s)
        val own = answers.answered(s) && s.ignored && !s.ownCleared
        val prio = when {
            own -> PRIO_OWN
            row -> PRIO_ROW
            rule -> PRIO_RULE
            user -> PRIO_USER
            else -> null
        }
        Source(
            srcId = s.srcId, logicalId = s.logicalId, label = s.uiName,
            ageMs = ((nowUs - s.lastHeardUs) / 1_000L).coerceAtLeast(0L),
            firstHeardUs = s.firstHeardUs, prio = prio, rssiDbm = s.lastRssiDbm,
            namedOwn = false, ownBlocked = ownBlocked,
        )
        }
    }
}

/**
 * Diff, rate limit and take-checks for [BtrxPodMuteSync]. One instance per Desk Pod model.
 * [push] at each bearing snapshot (≤ 1 Hz). [onSessionReset] is reconnect or a pod restart.
 * [onManualClear] follows the Desk Pod screen's Clear mutes (that button already sent op 0).
 */
class BtrxPodMutePlanner {
    private val pending = ArrayDeque<BtrxPodMuteSync.Send>()
    private val sentAt = ArrayDeque<Long>()
    private val applied = LinkedHashMap<Int, Applied>()
    private var desired = emptyList<BtrxPodMuteSync.Source>()
    private var present = emptyList<BtrxPodMuteSync.Source>()
    private var lastOverflow = -1
    private var clearStreak = 0
    private var noMutesResent = false
    private var noMutesWarned = false
    private var graceFromMs = 0L
    private val notTakenLabels = LinkedHashMap<Int, String>()
    private var capPodId = Long.MIN_VALUE
    private var capBuild: Int? = null
    private var nominalLimit = BtrxPodMuteSync.POD_MUTE_LIMIT_LEGACY
    private var learnedLimit: Int? = null
    /** Pinpoint's source. It is not a desired mute, and a taken mute is removed. 0 = none. */
    private var exemptSrc = 0
    private val removeAsked = HashSet<Int>()
    /** Pinpoint is open and other fresh sources may use spare mute slots. */
    private var tempOn = false
    private var tempTarget = 0
    /** Sticky temporary mutes. A source that goes stale stays until Pinpoint ends. */
    private val tempHeld = LinkedHashMap<Int, BtrxPodMuteSync.Source>()
    /** Previous target to mute on the next recompute when Pinpoint switches source. */
    private val tempForce = HashSet<Int>()
    /**
     * Went-quiet replacement candidates. Exempt from the temp mute the way the pinpoint
     * target is. Not removed from the user mute set.
     */
    private var rotateExempt = emptySet<Int>()
    private var tempSwitchFrom = 0
    /** The next recompute logs one start line (and a switch end, when [tempSwitchFrom] is set). */
    private var tempStartPending = false

    fun setExemptSrc(srcId: Int) { exemptSrc = srcId }

    /**
     * Sources the went-quiet card is offering. They stay off the temp-mute list.
     * A user mute on the same id is left alone. Returns true when the set changes.
     */
    fun setRotateExempt(ids: Set<Int>): Boolean {
        val next = HashSet<Int>()
        for (id in ids) if (id != 0 && id != tempTarget && id != exemptSrc) next += id
        if (next == rotateExempt) return false
        rotateExempt = next
        return true
    }

    private fun spared(srcId: Int) = srcId == tempTarget || srcId == exemptSrc || srcId in rotateExempt

    /** User mutes only. Temporary Pinpoint mutes stay out of lists, counts, and row styling. */
    fun keptIds(): Set<Int> = desired.filter { it.prio != BtrxPodMuteSync.PRIO_TEMP }.mapTo(HashSet()) { it.srcId }

    /** Desired src ids in slot order, including temporary Pinpoint mutes. */
    fun desiredIds(): List<Int> = desired.map { it.srcId }

    val tempActive: Boolean get() = tempOn

    fun tempSrcIds(): Set<Int> = tempHeld.keys.toSet()

    /**
     * Pinpoint opened on [target], or switched to it. The next [push] or [rebaseExempt]
     * fills spare slots and writes the start line. Call after the open-time unmute of [target].
     */
    fun armPinpointTemp(target: Int) {
        if (target == 0) return
        if (tempOn && tempTarget == target) return
        if (tempOn && tempTarget != 0) {
            tempSwitchFrom = tempTarget
            tempForce.add(tempTarget)
        } else if (!tempOn) {
            tempHeld.clear()
            tempSwitchFrom = 0
        }
        tempOn = true
        tempTarget = target
        exemptSrc = target
        rotateExempt = rotateExempt - target
        tempStartPending = true
    }

    /**
     * A live SRC_REPORT or NEW_SIGNAL id while Pinpoint is open. Fresh, not the target,
     * and not already a user mute. Sticky after the first add.
     */
    fun notePinpointFresh(srcId: Int, rssiDbm: Int?, nowMs: Long): BtrxPodMuteSync.Step {
        if (!tempOn || srcId == 0 || spared(srcId)) {
            return BtrxPodMuteSync.Step(emptyList(), emptyList(), warnings())
        }
        val row = present.firstOrNull { it.srcId == srcId }
        if (row != null && row.prio != null) return BtrxPodMuteSync.Step(emptyList(), emptyList(), warnings())
        val held = tempHeld[srcId]
        if (held == null) {
            tempHeld[srcId] = BtrxPodMuteSync.Source(
                srcId, row?.logicalId ?: 0, row?.label ?: "", 0L, nowMs * 1_000L,
                BtrxPodMuteSync.PRIO_TEMP, rssiDbm,
            )
        } else {
            val next = rssiDbm ?: held.rssiDbm
            if (next == held.rssiDbm) return BtrxPodMuteSync.Step(emptyList(), emptyList(), warnings())
            tempHeld[srcId] = held.copy(rssiDbm = next, ageMs = 0L)
            if (tempStartPending || !tempRssiChangesSlots(next)) {
                return BtrxPodMuteSync.Step(emptyList(), emptyList(), warnings())
            }
        }
        if (tempStartPending) return BtrxPodMuteSync.Step(emptyList(), emptyList(), warnings())
        return apply(present, nowMs, queue = true)
    }

    /**
     * Pinpoint ended. Drops the temporary class and diffs back to the user's desired set.
     * [send] false forgets the class without frames (the link is down; reconnect clears).
     * Disconnect keeps the pinpoint exempt so the open source stays unmuted.
     */
    fun endPinpointTemp(reason: String, nowMs: Long, send: Boolean): BtrxPodMuteSync.Step {
        if (!tempOn) {
            if (reason == BtrxPodMuteSync.REASON_RESET) exemptSrc = 0
            return BtrxPodMuteSync.Step(emptyList(), emptyList(), warnings())
        }
        val logs = ArrayList<String>()
        if (tempStartPending) {
            val preview = apply(present, nowMs, queue = false)
            logs += preview.logs
        }
        val before = desired.toList()
        tempOn = false
        tempHeld.clear()
        tempForce.clear()
        tempSwitchFrom = 0
        tempStartPending = false
        if (reason != BtrxPodMuteSync.REASON_DISCONNECT) exemptSrc = 0
        val userPick = BtrxPodMuteSync.desired(visible(present), slotLimit())
        desired = userPick.kept
        val beforeIds = before.map { it.srcId }.toSet()
        val afterIds = desired.map { it.srcId }.toSet()
        val beforeTemp = before.filter { it.prio == BtrxPodMuteSync.PRIO_TEMP }.map { it.srcId }.toSet()
        logs += BtrxPodMuteSync.pinpointTempEnd(
            reason,
            beforeTemp.count { it !in afterIds },
            afterIds.count { it !in beforeIds },
        )
        noteOverflow(userPick.overflow, logs)
        if (!send) {
            val keep = ArrayDeque<BtrxPodMuteSync.Send>()
            for (p in pending) if (p.prio != BtrxPodMuteSync.PRIO_TEMP) keep += p
            pending.clear()
            for (p in keep) pending += p
            return BtrxPodMuteSync.Step(emptyList(), logs, warnings())
        }
        // One MUTE_CLEAR plus re-adding the user's mutes beats dribbling a MUTE_REMOVE
        // per temporary id at 4 frames/sec. Equal cost keeps the per-id removes.
        if (1 + desired.size < beforeTemp.size) {
            pending.clear()
            pending += BtrxPodMuteSync.Send(BtrxProtocol.MUTE_CLEAR, 0, "-", "-", reason)
            for (s in desired) pending += sendAdd(s, reason)
            logs += "BBMUTE pinpoint_temp clear temps=${beforeTemp.size} user=${desired.size}"
        } else {
            queueDiff()
        }
        return finish(nowMs, logs)
    }

    /** True once when this push queued a MUTE_REMOVE for [srcId]. */
    fun takeRemove(srcId: Int): Boolean = removeAsked.remove(srcId)

    private fun visible(sources: List<BtrxPodMuteSync.Source>): List<BtrxPodMuteSync.Source> {
        if (exemptSrc == 0) return sources
        return sources.map { if (it.srcId == exemptSrc) it.copy(prio = null) else it }
    }

    /**
     * Per-pod cap from HEALTH build_hash. A learned cap (a refused add) is kept until the
     * pod id or the build changes, and is never raised during that session.
     */
    fun setPodCap(podId: Long, buildHash: Int?) {
        if (podId != capPodId || buildHash != capBuild) {
            learnedLimit = null
            capPodId = podId
            capBuild = buildHash
        }
        nominalLimit = BtrxPodMuteSync.limitForBuild(buildHash)
    }

    private fun slotLimit(): Int = learnedLimit ?: nominalLimit

    private class Applied(
        val srcId: Int,
        var label: String,
        var prio: String,
        var logicalId: Int,
        var sentMs: Long,
        var resent: Boolean,
        var hits: Int,
        var taken: Boolean,
        var notTaken: Boolean,
    )

    /** Remember the set without queueing frames (the link is down; a reconnect sends it). */
    fun remember(sources: List<BtrxPodMuteSync.Source>): BtrxPodMuteSync.Step =
        apply(sources, nowMs = 0L, queue = false)

    /**
     * A fingerprint link: the old id was a user mute, so the new id is muted the same way.
     * Queues STEER_MUTE op 1 (reason link) unless that add is already applied or waiting.
     */
    fun carryUserMute(srcId: Int, nowMs: Long): BtrxPodMuteSync.Step {
        if (srcId == 0 || (exemptSrc != 0 && srcId == exemptSrc)) {
            return BtrxPodMuteSync.Step(emptyList(), emptyList(), warnings())
        }
        if (desired.none { it.srcId == srcId } && desired.size >= slotLimit()) dropWeakestTemp()
        if (desired.none { it.srcId == srcId }) {
            desired = desired + BtrxPodMuteSync.Source(srcId, 0, "", 0L, 0L, BtrxPodMuteSync.PRIO_USER)
        }
        if (applied[srcId] == null && pending.none { it.op == BtrxProtocol.MUTE_ADD && it.srcId == srcId }) {
            pending += BtrxPodMuteSync.Send(
                BtrxProtocol.MUTE_ADD, srcId, "", BtrxPodMuteSync.PRIO_USER, BtrxPodMuteSync.REASON_LINK,
            )
        }
        return finish(nowMs, ArrayList())
    }

    /** Latest desired set, and any frames due at [nowMs] (at most 4 in the last second). */
    fun push(nowMs: Long, sources: List<BtrxPodMuteSync.Source>): BtrxPodMuteSync.Step =
        apply(sources, nowMs, queue = true)

    /**
     * Recompute [desired] from the last set after [setExemptSrc], and queue the diff.
     * Used when pinpoint opens or closes with no fresh snapshot.
     */
    fun rebaseExempt(nowMs: Long): BtrxPodMuteSync.Step = apply(present, nowMs, queue = true)

    /** Same desired-set update as [rebaseExempt], without queueing frames (the link cannot send). */
    fun stageExempt(nowMs: Long = 0L): BtrxPodMuteSync.Step = apply(present, nowMs, queue = false)

    /**
     * Scan dropped the app's session mutes. Op 0, then whatever [desired] still holds
     * (own aircraft, user, launch). The caller updates that set with [remember] first.
     * Same drain, BBMUTE log line, and MUTE_ACK notes as [onSessionReset].
     */
    fun onScanMuteReset(nowMs: Long): BtrxPodMuteSync.Step {
        clearTempClass()
        return onSessionReset(nowMs, BtrxPodMuteSync.REASON_SCAN)
    }

    /**
     * Forget what the pod was told. Queue op 0, then the desired adds.
     * [reason] is `reconnect` or `pod_restart` (also used on each add).
     */
    fun onSessionReset(nowMs: Long, reason: String): BtrxPodMuteSync.Step {
        applied.clear()
        pending.clear()
        sentAt.clear()
        clearStreak = 0
        noMutesResent = false
        noMutesWarned = false
        notTakenLabels.clear()
        graceFromMs = nowMs
        if (exemptSrc != 0) desired = desired.filter { it.srcId != exemptSrc }
        val logs = ArrayList<String>()
        pending += BtrxPodMuteSync.Send(BtrxProtocol.MUTE_CLEAR, 0, "-", "-", reason)
        for (s in desired) pending += sendAdd(s, reason)
        noteOverflow(BtrxPodMuteSync.desired(visible(present), slotLimit()).overflow, logs)
        return finish(nowMs, logs)
    }

    /** Frames already queued, at most 4 per second. Used by the Desk Pod model's tick. */
    fun drainDue(nowMs: Long): BtrxPodMuteSync.Step = finish(nowMs, ArrayList())

    /** Op 0 was just sent by Clear mutes. Forget the applied set and send the desired adds (`resend`). */
    fun onManualClear(nowMs: Long): BtrxPodMuteSync.Step {
        applied.clear()
        pending.clear()
        sentAt.clear()
        clearStreak = 0
        noMutesResent = false
        noMutesWarned = false
        notTakenLabels.clear()
        graceFromMs = nowMs
        for (s in desired) pending += sendAdd(s, BtrxPodMuteSync.REASON_RESEND)
        return finish(nowMs, ArrayList())
    }

    /**
     * One STEER. [mutedFlag] is flags bit 5. [freshSrcIds] are the target and extras with hits
     * in this frame. After 3 s, a mute that stays out of STEER is taken. Two appearances resend
     * op 1 once; two more after another 3 s mark it not taken. Five frames with bit 5 clear
     * (applied set non-empty, after the grace) resend every mute once, then warn.
     */
    fun onSteer(nowMs: Long, mutedFlag: Boolean, freshSrcIds: Set<Int>): BtrxPodMuteSync.Step {
        val logs = ArrayList<String>()
        if (applied.isNotEmpty() && nowMs >= graceFromMs + BtrxPodMuteSync.TAKE_GRACE_MS) {
            if (mutedFlag) {
                clearStreak = 0
            } else {
                clearStreak++
                if (clearStreak >= BtrxPodMuteSync.NO_MUTES_STREAK && !noMutesResent) {
                    clearStreak = 0
                    noMutesResent = true
                    noMutesWarned = true
                    logs += "BBMUTE pod_no_mutes applied=${applied.size}"
                    for (a in applied.values) pending += sendAdd(a.toSource(), BtrxPodMuteSync.REASON_RESEND)
                    graceFromMs = nowMs
                }
            }
            for (a in applied.values.toList()) noteTake(nowMs, a, a.srcId in freshSrcIds, logs)
        }
        return finish(nowMs, logs)
    }

    /** True when this src id is a mute the app asked for (own, row, rule, user, or launch). */
    fun appAskedSrc(srcId: Int): Boolean =
        srcId != exemptSrc && present.any { it.srcId == srcId && it.prio != null }

    /** True when at least one requested mute did not fit (8 before 0x0110, 32 from 0x0110). */
    fun muteTableFull(): Boolean = BtrxPodMuteSync.desired(visible(present), slotLimit()).overflow > 0

    fun warnings(): List<String> {
        val out = ArrayList<String>()
        val overflow = BtrxPodMuteSync.desired(visible(present), slotLimit()).overflow
        if (overflow > 0) out += BtrxPodMuteSync.overflowWarning(overflow, BtrxPodMuteSync.shownLimit(capBuild))
        if (noMutesWarned && applied.isNotEmpty()) out += BtrxPodMuteSync.noMutesWarning(applied.size)
        notTakenLabels.values.forEach { out += BtrxPodMuteSync.notTakenWarning(it) }
        return out
    }

    private fun noteTake(nowMs: Long, a: Applied, presentNow: Boolean, logs: MutableList<String>) {
        if (a.notTaken || a.taken || nowMs < a.sentMs + BtrxPodMuteSync.TAKE_GRACE_MS) return
        if (presentNow) {
            a.hits++
            if (a.hits < BtrxPodMuteSync.TAKE_HITS) return
            a.hits = 0
            if (!a.resent) {
                a.resent = true
                a.sentMs = nowMs
                graceFromMs = nowMs
                pending += sendAdd(a.toSource(), BtrxPodMuteSync.REASON_RESEND)
            } else {
                a.notTaken = true
                notTakenLabels[a.srcId] = a.label.ifEmpty { a.srcId.toString() }
                logs += "BBMUTE not_taken src=${a.srcId}"
                learnCap(logs)
            }
        } else if (a.hits == 0) {
            a.taken = true
            notTakenLabels.remove(a.srcId)
            logs += "BBMUTE taken src=${a.srcId}"
        }
    }

    private fun queueDiff() {
        if (exemptSrc != 0) removeAsked.remove(exemptSrc)
        val want = desired.associateBy { it.srcId }
        val keptPending = ArrayDeque<BtrxPodMuteSync.Send>()
        for (p in pending) {
            if (p.op == BtrxProtocol.MUTE_ADD && p.srcId !in want) continue
            keptPending += p
        }
        pending.clear()
        for (p in keptPending) pending += p
        val removals = ArrayList<BtrxPodMuteSync.Send>()
        val silentTaken = ArrayList<Applied>()
        for (a in applied.values.toList()) {
            if (a.srcId in want) {
                want[a.srcId]?.let {
                    a.label = it.label
                    a.prio = it.prio ?: a.prio
                    a.logicalId = it.logicalId
                }
                continue
            }
            // Pinpoint asked for this source: take it off the pod even when a taken mute
            // would otherwise stay through a long silence.
            val reason = if (a.srcId == exemptSrc && exemptSrc != 0) {
                BtrxPodMuteSync.REASON_UNMUTE
            } else {
                removalReason(a)
            }
            // A pod-accepted mute stays for the session. Silence (gone) is expected.
            // A higher-priority add may evict one of these, and that removal is unmute.
            if (a.taken && reason == BtrxPodMuteSync.REASON_GONE) {
                silentTaken += a
                continue
            }
            removals += BtrxPodMuteSync.Send(
                BtrxProtocol.MUTE_REMOVE, a.srcId, a.label, a.prio, reason,
            )
        }
        val adds = ArrayList<BtrxPodMuteSync.Send>()
        for (s in desired) if (applied[s.srcId] == null) adds += sendAdd(s, BtrxPodMuteSync.REASON_NEW)
        val spare = slotLimit() - (applied.size - removals.size)
        val mustEvict = (adds.size - spare).coerceAtLeast(0)
        if (mustEvict > 0) {
            val victims = silentTaken.sortedByDescending { BtrxPodMuteSync.prioRank(it.prio) }
            for (a in victims.take(mustEvict)) {
                removals += BtrxPodMuteSync.Send(
                    BtrxProtocol.MUTE_REMOVE, a.srcId, a.label, a.prio, BtrxPodMuteSync.REASON_UNMUTE,
                )
            }
        }
        val queued = pending.map { it.op to it.srcId }.toMutableSet()
        for (f in removals) {
            if (f.op == BtrxProtocol.MUTE_REMOVE) removeAsked += f.srcId
            if (queued.add(f.op to f.srcId)) pending += f
        }
        for (f in adds) if (queued.add(f.op to f.srcId)) pending += f
    }

    private fun removalReason(a: Applied): String {
        if (a.logicalId != 0 && desired.any { it.logicalId == a.logicalId && it.srcId != a.srcId }) {
            return BtrxPodMuteSync.REASON_LINK
        }
        val row = present.firstOrNull { it.srcId == a.srcId }
        if (row == null || row.ageMs > BtrxPodMuteSync.GONE_MS) return BtrxPodMuteSync.REASON_GONE
        return BtrxPodMuteSync.REASON_UNMUTE
    }

    private fun sendAdd(s: BtrxPodMuteSync.Source, reason: String) = BtrxPodMuteSync.Send(
        BtrxProtocol.MUTE_ADD, s.srcId, s.label, s.prio ?: BtrxPodMuteSync.PRIO_USER, reason,
    )

    private fun clearTempClass() {
        tempOn = false
        tempHeld.clear()
        tempForce.clear()
        tempSwitchFrom = 0
        tempStartPending = false
        tempTarget = 0
        rotateExempt = emptySet()
        if (desired.any { it.prio == BtrxPodMuteSync.PRIO_TEMP }) {
            desired = desired.filter { it.prio != BtrxPodMuteSync.PRIO_TEMP }
        }
    }

    /** User slots first. Temporary mutes take what is left, loudest RSSI then earliest first-heard. */
    private fun apply(sources: List<BtrxPodMuteSync.Source>, nowMs: Long, queue: Boolean): BtrxPodMuteSync.Step {
        present = sources.filter { it.srcId != 0 }
        if (tempOn) absorbTemp()
        val beforeIds = desired.map { it.srcId }.toSet()
        val beforeTemp = desired.filter { it.prio == BtrxPodMuteSync.PRIO_TEMP }.map { it.srcId }.toSet()
        val userPick = BtrxPodMuteSync.desired(visible(present), slotLimit())
        val userUnique = visible(present).filter { it.srcId != 0 && it.prio != null }.map { it.srcId }.distinct().size
        val temps = if (tempOn) selectTemps(userUnique) else emptyList()
        desired = userPick.kept + temps
        val logs = ArrayList<String>()
        noteOverflow(userPick.overflow, logs)
        if (tempStartPending) {
            if (tempSwitchFrom != 0) {
                val afterIds = desired.map { it.srcId }.toSet()
                logs += BtrxPodMuteSync.pinpointTempEnd(
                    BtrxPodMuteSync.REASON_SWITCH,
                    beforeTemp.count { it !in afterIds },
                    afterIds.count { it !in beforeIds },
                )
                tempSwitchFrom = 0
            }
            logs += startLine()
            tempStartPending = false
        }
        if (!queue) return BtrxPodMuteSync.Step(emptyList(), logs, warnings())
        queueDiff()
        return finish(nowMs, logs)
    }

    private fun absorbTemp() {
        for (id in rotateExempt) tempHeld.remove(id)
        for (id in tempForce.toList()) {
            if (spared(id)) continue
            val row = present.firstOrNull { it.srcId == id }
            if (row != null && row.prio != null) tempHeld.remove(id)
            else if (!tempHeld.containsKey(id)) {
                val base = row ?: BtrxPodMuteSync.Source(id, 0, "", 0L, 0L, BtrxPodMuteSync.PRIO_TEMP, null)
                tempHeld[id] = base.copy(prio = BtrxPodMuteSync.PRIO_TEMP)
            }
        }
        tempForce.clear()
        for (s in present) {
            if (s.srcId == 0 || spared(s.srcId)) {
                tempHeld.remove(s.srcId)
                continue
            }
            if (s.prio != null) {
                tempHeld.remove(s.srcId)
                continue
            }
            val held = tempHeld[s.srcId]
            if (held != null) {
                val first = minOf(held.firstHeardUs, s.firstHeardUs)
                tempHeld[s.srcId] = s.copy(prio = BtrxPodMuteSync.PRIO_TEMP, firstHeardUs = first)
            } else if (s.ageMs <= BtrxFreshness.MAX_AGE_MS) {
                tempHeld[s.srcId] = s.copy(prio = BtrxPodMuteSync.PRIO_TEMP)
            }
        }
    }

    private fun selectTemps(userUnique: Int): List<BtrxPodMuteSync.Source> {
        val free = (slotLimit() - userUnique).coerceAtLeast(0)
        return tempHeld.values.sortedWith(tempOrder()).take(free).map { it.copy(prio = BtrxPodMuteSync.PRIO_TEMP) }
    }

    private fun tempOrder() = compareByDescending<BtrxPodMuteSync.Source> { it.rssiDbm ?: Int.MIN_VALUE }
        .thenBy { it.firstHeardUs }
        .thenBy { it.srcId }

    private fun startLine(): String {
        val sent = desired.count { it.prio == BtrxPodMuteSync.PRIO_TEMP }
        val others = present.count {
            it.srcId != 0 && it.srcId != tempTarget && it.srcId !in rotateExempt && it.ageMs <= BtrxFreshness.MAX_AGE_MS
        }
        return BtrxPodMuteSync.pinpointTempStart(
            tempTarget, others, sent, (tempHeld.size - sent).coerceAtLeast(0), slotLimit(),
        )
    }

    /** A louder report takes a full temporary list from the weakest slot. */
    private fun tempRssiChangesSlots(rssi: Int?): Boolean {
        if (rssi == null) return false
        val sent = desired.filter { it.prio == BtrxPodMuteSync.PRIO_TEMP }
        if (sent.isEmpty() || tempHeld.size <= sent.size) return false
        val weakest = sent.minWithOrNull(tempOrder()) ?: return false
        return tempOrder().compare(BtrxPodMuteSync.Source(0, 0, "", 0L, Long.MAX_VALUE, BtrxPodMuteSync.PRIO_TEMP, rssi), weakest) < 0
    }

    /** A user mute takes the slot of the weakest temporary mute. The victim stays app-only. */
    private fun dropWeakestTemp() {
        val weak = desired.filter { it.prio == BtrxPodMuteSync.PRIO_TEMP }.minWithOrNull(
            compareBy<BtrxPodMuteSync.Source> { it.rssiDbm ?: Int.MIN_VALUE }
                .thenByDescending { it.firstHeardUs }
                .thenByDescending { it.srcId },
        ) ?: return
        desired = desired.filter { it.srcId != weak.srcId }
        pending += BtrxPodMuteSync.Send(
            BtrxProtocol.MUTE_REMOVE, weak.srcId, weak.label, BtrxPodMuteSync.PRIO_TEMP, BtrxPodMuteSync.REASON_UNMUTE,
        )
    }

    private fun noteOverflow(n: Int, logs: MutableList<String>) {
        if (n == lastOverflow) return
        val prev = lastOverflow
        lastOverflow = n
        if (n > 0 || prev > 0) {
            val slots = if (n > 0) slotLimit() else 0
            logs += "BBMUTE full n=$slots app_only=$n"
        }
    }

    private fun finish(nowMs: Long, logs: MutableList<String>): BtrxPodMuteSync.Step {
        val frames = drain(nowMs)
        for (f in frames) {
            logs += f.log
            when (f.op) {
                BtrxProtocol.MUTE_ADD -> {
                    val prev = applied[f.srcId]
                    val logical = desired.firstOrNull { it.srcId == f.srcId }?.logicalId ?: prev?.logicalId ?: 0
                    if (prev == null) {
                        applied[f.srcId] = Applied(
                            f.srcId, f.label, f.prio, logical, nowMs,
                            resent = false, hits = 0, taken = false, notTaken = false,
                        )
                    } else {
                        prev.sentMs = nowMs
                        prev.hits = 0
                        prev.label = f.label
                        prev.prio = f.prio
                        prev.logicalId = logical
                        prev.taken = false
                    }
                    graceFromMs = nowMs
                }
                BtrxProtocol.MUTE_REMOVE -> {
                    applied.remove(f.srcId)
                    notTakenLabels.remove(f.srcId)
                }
                BtrxProtocol.MUTE_CLEAR -> {
                    applied.clear()
                    notTakenLabels.clear()
                }
            }
        }
        return BtrxPodMuteSync.Step(frames, logs, warnings())
    }

    private fun drain(nowMs: Long): List<BtrxPodMuteSync.Send> {
        while (sentAt.isNotEmpty() && nowMs - sentAt.first() >= 1_000L) sentAt.removeFirst()
        val out = ArrayList<BtrxPodMuteSync.Send>()
        while (pending.isNotEmpty() && sentAt.size < BtrxPodMuteSync.MAX_FRAMES_PER_SEC) {
            out += pending.removeFirst()
            sentAt.addLast(nowMs)
        }
        return out
    }

    /**
     * A refused add while fewer than the current cap are taken means the pod's real cap is
     * the number taken (at least 1). Kept for this pod until the pod id or build changes.
     */
    private fun learnCap(logs: MutableList<String>) {
        val taken = applied.values.count { it.taken }
        val limit = slotLimit()
        if (taken >= limit) return
        val learned = taken.coerceAtLeast(1)
        val prev = learnedLimit
        if (prev != null && learned >= prev) return
        learnedLimit = learned
        logs += "BBMUTE limit n=$learned learned=1"
    }

    private fun Applied.toSource() = BtrxPodMuteSync.Source(srcId, logicalId, label, 0L, 0L, prio)
}
