package org.ncssar.rid2caltopo.btrx

/**
 * Which app mutes the Drone Pod should hold (RC-30). Pure: the Desk Pod model sends the
 * frames this plans, on the same queue as SCAN_CFG. The pod keeps at most
 * [POD_MUTE_LIMIT_LEGACY] src ids before build [MUTE32_FIRST_BUILD], and [POD_MUTE_LIMIT_MAX]
 * after it, in memory, with no ack for op 1 / 2. A refused add can teach a lower cap.
 *
 * Priority, then first-heard order: own aircraft, then the user's mutes, then launch-site
 * auto mutes. A rotation link follows the device's current src id (op 2 on the old id).
 */
object BtrxPodMuteSync {
    const val POD_MUTE_LIMIT_MAX = 32
    const val POD_MUTE_LIMIT_LEGACY = 8
    /** First build the firmware documents as allowing 32 mutes (the build after 0x010F). */
    const val MUTE32_FIRST_BUILD = 0x0110

    /** 32 at [MUTE32_FIRST_BUILD] and later. 8 when the build is older or not known yet. */
    fun limitForBuild(buildHash: Int?): Int =
        if (buildHash != null && buildHash >= MUTE32_FIRST_BUILD /* 0x0110 */) POD_MUTE_LIMIT_MAX else POD_MUTE_LIMIT_LEGACY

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
    /** RC-33 category rule. After row ignores, ahead of launch auto-mutes. */
    const val PRIO_RULE = "rule"
    const val PRIO_LAUNCH = "launch"

    const val REASON_NEW = "new"
    const val REASON_RESEND = "resend"
    const val REASON_RECONNECT = "reconnect"
    const val REASON_POD_RESTART = "pod_restart"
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
        /** The RC-36 DJI own-aircraft rule matched this source. */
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
                    .thenByDescending { if (it.prio == PRIO_ROW || it.prio == PRIO_RULE) it.rssiDbm ?: Int.MIN_VALUE else 0 }
                    .thenBy { it.firstHeardUs }
                    .thenBy { it.srcId },
            )
        val seen = HashSet<Int>()
        val unique = ArrayList<Source>()
        for (s in ranked) if (seen.add(s.srcId)) unique += s
        val kept = unique.take(limit.coerceAtLeast(0))
        return Desired(kept, (unique.size - kept.size).coerceAtLeast(0))
    }

    internal fun prioRank(prio: String?) = when (prio) {
        PRIO_OWN -> 0
        PRIO_ROW -> 1
        PRIO_RULE -> 2
        PRIO_USER -> 3
        else -> 4
    }

    /**
     * Own, then user, then launch-only. Superseded addresses are left out (the live src id carries the mute).
     * Own is an ignored answer ("Own aircraft" or auto-resolved, and not own-cleared) or a muted own-suspect.
     * A "Not mine" answer is own-cleared and not ignored, so it is never [PRIO_OWN]. Undo of an auto-resolve
     * un-ignores the source, which drops it from own the same way.
     */
    /**
     * Own aircraft from the name, without an engine position estimate. The name starts with
     * "DJI ", the launch RSSI is the strongest and at least −50 dBm, and a DJI aircraft is the
     * active telemetry source.
     */
    fun djiOwnAircraft(name: String?, rssiDbm: Int?, strongestDbm: Int?, djiTelemetry: Boolean): Boolean {
        if (!djiTelemetry || name == null || rssiDbm == null || strongestDbm == null) return false
        if (!name.startsWith("DJI ")) return false
        if (rssiDbm < -50) return false
        return rssiDbm >= strongestDbm
    }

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
        val strongest = if (djiTelemetry) {
            sources.filter { !it.superseded }.maxOfOrNull { it.maxRssiDbm ?: it.lastRssiDbm ?: Int.MIN_VALUE }
        } else null
        return sources.filter { it.srcId != 0 && !it.superseded }.map { s ->
        val user = s.key in userKeys || (s.srcId != 0 && s.srcId in userSrc) ||
            (s.logicalId != 0 && s.logicalId in userLogical)
        val row = (s.srcId != 0 && s.srcId in rowSrc) || (s.logicalId != 0 && s.logicalId in rowLogical)
        val rule = (s.srcId != 0 && s.srcId in ruleSrc) || (s.logicalId != 0 && s.logicalId in ruleLogical)
        val ownBlocked = blocked.answered(s)
        val namedOwn = !ownBlocked && djiOwnAircraft(s.uiName, s.maxRssiDbm ?: s.lastRssiDbm, strongest, djiTelemetry)
        val own = namedOwn || (answers.answered(s) && s.ignored && !s.ownCleared) || (s.ownSuspect && s.muted)
        val prio = when {
            own -> PRIO_OWN
            row -> PRIO_ROW
            rule -> PRIO_RULE
            user -> PRIO_USER
            s.launch && s.muted && !user && !own && !row && !rule -> PRIO_LAUNCH
            else -> null
        }
        Source(
            srcId = s.srcId, logicalId = s.logicalId, label = s.uiName,
            ageMs = ((nowUs - s.lastHeardUs) / 1_000L).coerceAtLeast(0L),
            firstHeardUs = s.firstHeardUs, prio = prio, rssiDbm = s.lastRssiDbm,
            namedOwn = namedOwn, ownBlocked = ownBlocked,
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

    fun setExemptSrc(srcId: Int) { exemptSrc = srcId }

    fun keptIds(): Set<Int> = desired.mapTo(HashSet()) { it.srcId }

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
    fun remember(sources: List<BtrxPodMuteSync.Source>): BtrxPodMuteSync.Step {
        present = sources.filter { it.srcId != 0 }
        val pick = BtrxPodMuteSync.desired(visible(sources), slotLimit())
        desired = pick.kept
        val logs = ArrayList<String>()
        noteOverflow(pick.overflow, logs)
        return BtrxPodMuteSync.Step(emptyList(), logs, warnings())
    }

    /**
     * A fingerprint link: the old id was a user mute, so the new id is muted the same way.
     * Queues STEER_MUTE op 1 (reason link) unless that add is already applied or waiting.
     */
    fun carryUserMute(srcId: Int, nowMs: Long): BtrxPodMuteSync.Step {
        if (srcId == 0 || (exemptSrc != 0 && srcId == exemptSrc)) {
            return BtrxPodMuteSync.Step(emptyList(), emptyList(), warnings())
        }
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
    fun push(nowMs: Long, sources: List<BtrxPodMuteSync.Source>): BtrxPodMuteSync.Step {
        present = sources.filter { it.srcId != 0 }
        val pick = BtrxPodMuteSync.desired(visible(sources), slotLimit())
        desired = pick.kept
        val logs = ArrayList<String>()
        noteOverflow(pick.overflow, logs)
        queueDiff()
        return finish(nowMs, logs)
    }

    /**
     * Recompute [desired] from the last set after [setExemptSrc], and queue the diff.
     * Used when pinpoint opens or closes with no fresh snapshot.
     */
    fun rebaseExempt(nowMs: Long): BtrxPodMuteSync.Step {
        val pick = BtrxPodMuteSync.desired(visible(present), slotLimit())
        desired = pick.kept
        val logs = ArrayList<String>()
        noteOverflow(pick.overflow, logs)
        queueDiff()
        return finish(nowMs, logs)
    }

    /** Same desired-set update as [rebaseExempt], without queueing frames (the link cannot send). */
    fun stageExempt() {
        val pick = BtrxPodMuteSync.desired(visible(present), slotLimit())
        desired = pick.kept
    }

    /**
     * Scan dropped the app's session mutes. Op 0, then whatever [desired] still holds
     * (own aircraft, user, launch). The caller updates that set with [remember] first.
     * Same drain, BBMUTE log line, and MUTE_ACK notes as [onSessionReset].
     */
    fun onScanMuteReset(nowMs: Long): BtrxPodMuteSync.Step = onSessionReset(nowMs, "scan")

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
        if (exemptSrc != 0) {
            removeAsked.remove(exemptSrc)
            val keptPending = ArrayDeque<BtrxPodMuteSync.Send>()
            for (p in pending) {
                if (p.srcId == exemptSrc && p.op == BtrxProtocol.MUTE_ADD) continue
                keptPending += p
            }
            pending.clear()
            for (p in keptPending) pending += p
        }
        val want = desired.associateBy { it.srcId }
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
