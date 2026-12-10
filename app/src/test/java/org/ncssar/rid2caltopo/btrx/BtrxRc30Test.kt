package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RC-30: pod mute planner, labels, own-aircraft resolve, Show, recent sources, direction cue. */
class BtrxRc30Test {
    private fun mute(
        srcId: Int,
        prio: String?,
        first: Long = srcId.toLong(),
        logicalId: Int = 0,
        label: String = "s$srcId",
        ageMs: Long = 0L,
    ) = BtrxPodMuteSync.Source(srcId, logicalId, label, ageMs, first, prio)

    private fun src(
        key: Long = 1L,
        srcId: Int = key.toInt(),
        flags: Int = 0,
        first: Long = 0L,
        last: Long = 0L,
        logicalId: Int = 0,
        company: Int = 0,
        reports: Int = 4,
        effective: Float = 0f,
        ray: BtrxBearingRay? = null,
        est: BtrxBearingEstimate? = null,
        shortId: String = "S$key",
        make: Int = 0,
        model: Int = 0,
        instance: Int = 0,
        makeName: String? = null,
        shortLabel: String = "",
    ) = BtrxBearingSource(
        index = 0, key = key, shortId = shortId, provisional = false, devClass = 0, rgb = 0, flags = flags,
        firstHeardUs = first, lastHeardUs = last, reportsIn = reports, reportsUsed = reports,
        reportsInWindow = reports, peakAlpha = 1f, estimate = est, latestRay = ray, srcId = srcId,
        companyId = company, make = make, modelKind = if (make == 0) 0 else BtrxIdentText.MODEL_MFG_TYPE,
        model = model, instance = instance, logicalId = logicalId, logicalReportsInWindow = reports,
        makeName = makeName, effectiveReports = effective, shortLabel = shortLabel,
    )

    private fun ray(centre: Float, tUs: Long, ambiguous: Boolean = false) =
        BtrxBearingRay(0.0, 0.0, centre, 12f, 180f, 90f, tUs, ambiguous)

    @Test fun plannerPriorityLimitAndOverflowWarning() {
        val own = mute(1, BtrxPodMuteSync.PRIO_OWN, first = 9_000, label = "own")
        val user = mute(2, BtrxPodMuteSync.PRIO_USER, first = 1, label = "user")
        val launch = (3..10).map { mute(it, BtrxPodMuteSync.PRIO_LAUNCH, first = it.toLong(), label = "L$it") }
        val pick = BtrxPodMuteSync.desired(listOf(user) + launch + own)
        assertEquals(8, pick.kept.size)
        assertEquals(2, pick.overflow)
        assertEquals(1, pick.kept[0].srcId)
        assertEquals(2, pick.kept[1].srcId)
        assertEquals(listOf(3, 4, 5, 6, 7, 8), pick.kept.drop(2).map { it.srcId })
        val step = BtrxPodMutePlanner().push(0L, listOf(user) + launch + own)
        assertTrue(step.logs.contains("BBMUTE full n=8 app_only=2"))
        assertTrue(step.warnings.contains(BtrxPodMuteSync.overflowWarning(2)))
        assertEquals(
            "Drone Pod mute list full: 2 lower-priority source(s) muted in the app only.",
            BtrxPodMuteSync.overflowWarning(2),
        )
        assertFalse(BtrxPodMuteSync.overflowWarning(2).contains("(8)"))
    }

    /** 32 from 0x0110, 8 when the build is known and older, no number when the build is unknown. */
    @Test fun capacityTextFollowsThePodBuild() {
        assertEquals(32, BtrxPodMuteSync.shownLimit(0x0110))
        assertEquals(32, BtrxPodMuteSync.limitForBuild(0x0110))
        assertEquals(8, BtrxPodMuteSync.shownLimit(0x010F))
        assertEquals(8, BtrxPodMuteSync.limitForBuild(0x010F))
        assertNull(BtrxPodMuteSync.shownLimit(null))
        assertEquals(8, BtrxPodMuteSync.limitForBuild(null))
        assertEquals(
            "Drone Pod mute list full (32): 1 lower-priority source(s) muted in the app only.",
            BtrxPodMuteSync.overflowWarning(1, 32),
        )
        assertEquals(
            "Drone Pod mute list full (8): 1 lower-priority source(s) muted in the app only.",
            BtrxPodMuteSync.overflowWarning(1, 8),
        )
        val unknown = BtrxPodMuteSync.overflowWarning(1, null)
        assertEquals("Drone Pod mute list full: 1 lower-priority source(s) muted in the app only.", unknown)
        assertFalse(unknown.contains("32"))
        assertFalse(unknown.contains("(8)"))
        assertTrue(BtrxDeskPodText.steerMuteHint(0x0110).contains("The pod holds up to 32 mutes"))
        assertFalse(BtrxDeskPodText.steerMuteHint(0x0110).contains("up to 8 mutes"))
        assertTrue(BtrxDeskPodText.steerMuteHint(0x010F).contains("The pod holds up to 8 mutes"))
        assertFalse(BtrxDeskPodText.steerMuteHint(0x010F).contains("32"))
        val hidden = BtrxDeskPodText.steerMuteHint(null)
        assertTrue(hidden.contains("The pod holds a limited number of mutes"))
        assertFalse(hidden.contains("up to 8"))
        assertFalse(hidden.contains("up to 32"))
        val wide = BtrxPodMutePlanner()
        wide.setPodCap(1L, 0x0110)
        val at32 = wide.push(0L, (1..33).map { mute(it, BtrxPodMuteSync.PRIO_USER) })
        assertTrue(at32.logs.contains("BBMUTE full n=32 app_only=1"))
        assertTrue(at32.warnings.contains(BtrxPodMuteSync.overflowWarning(1, 32)))
        val legacy = BtrxPodMutePlanner()
        legacy.setPodCap(1L, 0x010F)
        val at8 = legacy.push(0L, (1..9).map { mute(it, BtrxPodMuteSync.PRIO_USER) })
        assertTrue(at8.logs.contains("BBMUTE full n=8 app_only=1"))
        assertTrue(at8.warnings.contains(BtrxPodMuteSync.overflowWarning(1, 8)))
    }

    @Test fun plannerDiffAddRemoveAndLinkMove() {
        val p = BtrxPodMutePlanner()
        val add = p.push(0L, listOf(mute(10, BtrxPodMuteSync.PRIO_USER, label = "A")))
        assertEquals(BtrxProtocol.MUTE_ADD, add.frames.single().op)
        assertEquals(BtrxPodMuteSync.REASON_NEW, add.frames.single().reason)
        assertTrue(add.logs.any { it == "BBMUTE send op=add src=10 label=A prio=user reason=new" })
        val drop = p.push(1_000L, listOf(mute(10, null, label = "A")))
        assertEquals(BtrxProtocol.MUTE_REMOVE, drop.frames.single().op)
        assertEquals(BtrxPodMuteSync.REASON_UNMUTE, drop.frames.single().reason)
        val gone = p.push(2_000L, listOf(mute(11, BtrxPodMuteSync.PRIO_USER)))
        p.push(3_000L, emptyList())
        val removed = p.push(4_000L, emptyList())
        assertTrue(removed.frames.isEmpty())
        val linked = BtrxPodMutePlanner()
        linked.push(0L, listOf(mute(10, BtrxPodMuteSync.PRIO_USER, logicalId = 7, label = "old")))
        val move = linked.push(1_000L, listOf(mute(20, BtrxPodMuteSync.PRIO_USER, logicalId = 7, label = "new")))
        assertEquals(listOf(10, 20), move.frames.map { it.srcId })
        assertEquals(BtrxProtocol.MUTE_REMOVE, move.frames[0].op)
        assertEquals(BtrxPodMuteSync.REASON_LINK, move.frames[0].reason)
        assertEquals(BtrxProtocol.MUTE_ADD, move.frames[1].op)
        assertEquals(BtrxPodMuteSync.REASON_NEW, move.frames[1].reason)
        val aged = BtrxPodMutePlanner()
        aged.push(0L, listOf(mute(3, BtrxPodMuteSync.PRIO_LAUNCH, label = "old")))
        val left = aged.push(1_000L, listOf(mute(3, null, label = "old", ageMs = 120_001L)))
        assertEquals(BtrxPodMuteSync.REASON_GONE, left.frames.single().reason)
        assertTrue(gone.frames.any { it.op == BtrxProtocol.MUTE_ADD })
        val kept = BtrxPodMutePlanner()
        kept.push(0L, listOf(mute(50203, BtrxPodMuteSync.PRIO_LAUNCH, label = "DJI UAV-16148C")))
        assertTrue(kept.onSteer(3_000L, mutedFlag = true, freshSrcIds = emptySet()).logs.contains("BBMUTE taken src=50203"))
        val agedTaken = kept.push(3_500L, listOf(mute(50203, null, label = "DJI UAV-16148C", ageMs = 120_001L)))
        assertTrue(agedTaken.frames.none { it.reason == BtrxPodMuteSync.REASON_GONE })
        assertTrue(agedTaken.frames.none { it.srcId == 50203 && it.op == BtrxProtocol.MUTE_REMOVE })
        val silent = kept.push(4_000L, emptyList())
        assertTrue(silent.frames.none { it.op == BtrxProtocol.MUTE_REMOVE && it.reason == BtrxPodMuteSync.REASON_GONE })
        assertTrue(silent.frames.none { it.srcId == 50203 && it.op == BtrxProtocol.MUTE_REMOVE })
        val louder = kept.push(5_000L, (1..8).map { mute(it, BtrxPodMuteSync.PRIO_USER, label = "user") })
        assertTrue(louder.frames.any { it.srcId == 50203 && it.reason == BtrxPodMuteSync.REASON_UNMUTE })
        assertTrue(louder.frames.none { it.reason == BtrxPodMuteSync.REASON_GONE })
    }

    @Test fun plannerRateLimitsRemovalsBeforeAdds() {
        val p = BtrxPodMutePlanner()
        p.push(0L, (1..4).map { mute(it, BtrxPodMuteSync.PRIO_USER) })
        val swapped = p.push(1_000L, (5..10).map { mute(it, BtrxPodMuteSync.PRIO_USER) })
        assertEquals(4, swapped.frames.size)
        assertTrue(swapped.frames.all { it.op == BtrxProtocol.MUTE_REMOVE })
        val rest = p.push(2_000L, (5..10).map { mute(it, BtrxPodMuteSync.PRIO_USER) })
        assertEquals(4, rest.frames.size)
        assertTrue(rest.frames.all { it.op == BtrxProtocol.MUTE_ADD })
        val tail = p.push(3_000L, (5..10).map { mute(it, BtrxPodMuteSync.PRIO_USER) })
        assertEquals(2, tail.frames.size)
        val ordered = BtrxPodMutePlanner()
        ordered.push(0L, listOf(mute(1, BtrxPodMuteSync.PRIO_USER), mute(2, BtrxPodMuteSync.PRIO_USER)))
        val both = ordered.push(1_000L, listOf(mute(3, BtrxPodMuteSync.PRIO_USER), mute(4, BtrxPodMuteSync.PRIO_USER)))
        assertEquals(listOf(1, 2, 3, 4), both.frames.map { it.srcId })
        assertEquals(
            listOf(BtrxProtocol.MUTE_REMOVE, BtrxProtocol.MUTE_REMOVE, BtrxProtocol.MUTE_ADD, BtrxProtocol.MUTE_ADD),
            both.frames.map { it.op },
        )
    }

    @Test fun reconnectAndPodRestartSendClearFirst() {
        val p = BtrxPodMutePlanner()
        p.push(0L, listOf(mute(4, BtrxPodMuteSync.PRIO_OWN, label = "mine")))
        val reconnect = p.onSessionReset(5_000L, BtrxPodMuteSync.REASON_RECONNECT)
        assertEquals(BtrxProtocol.MUTE_CLEAR, reconnect.frames[0].op)
        assertEquals(0, reconnect.frames[0].srcId)
        assertTrue(reconnect.frames[0].log.contains("op=clear src=0 label=- prio=- reason=reconnect"))
        assertEquals(BtrxProtocol.MUTE_ADD, reconnect.frames[1].op)
        assertEquals(BtrxPodMuteSync.REASON_RECONNECT, reconnect.frames[1].reason)
        val restart = p.onSessionReset(6_000L, BtrxPodMuteSync.REASON_POD_RESTART)
        assertEquals(BtrxProtocol.MUTE_CLEAR, restart.frames[0].op)
        assertEquals(BtrxPodMuteSync.REASON_POD_RESTART, restart.frames[1].reason)
        val cleared = p.onManualClear(7_000L)
        assertTrue(cleared.frames.none { it.op == BtrxProtocol.MUTE_CLEAR })
        assertEquals(BtrxPodMuteSync.REASON_RESEND, cleared.frames.single().reason)
    }

    @Test fun takenResendNotTakenAndPodNoMutes() {
        val p = BtrxPodMutePlanner()
        p.push(0L, listOf(mute(5, BtrxPodMuteSync.PRIO_USER, label = "Bob")))
        assertTrue(p.onSteer(2_999L, mutedFlag = true, freshSrcIds = setOf(5)).logs.none { it.startsWith("BBMUTE taken") })
        assertTrue(p.onSteer(3_000L, mutedFlag = true, freshSrcIds = setOf(5)).frames.isEmpty())
        val resend = p.onSteer(3_100L, mutedFlag = true, freshSrcIds = setOf(5))
        assertEquals(BtrxProtocol.MUTE_ADD, resend.frames.single().op)
        assertEquals(BtrxPodMuteSync.REASON_RESEND, resend.frames.single().reason)
        assertTrue(p.onSteer(6_100L, mutedFlag = true, freshSrcIds = setOf(5)).frames.isEmpty())
        val missed = p.onSteer(6_200L, mutedFlag = true, freshSrcIds = setOf(5))
        assertTrue(missed.logs.contains("BBMUTE not_taken src=5"))
        assertTrue(missed.warnings.contains("Drone Pod did not take the mute for Bob."))
        val quiet = BtrxPodMutePlanner()
        quiet.push(0L, listOf(mute(8, BtrxPodMuteSync.PRIO_LAUNCH, label = "site")))
        val taken = quiet.onSteer(3_000L, mutedFlag = true, freshSrcIds = emptySet())
        assertTrue(taken.logs.contains("BBMUTE taken src=8"))
        val none = BtrxPodMutePlanner()
        none.push(0L, listOf(mute(1, BtrxPodMuteSync.PRIO_USER), mute(2, BtrxPodMuteSync.PRIO_USER)))
        var last = none.onSteer(3_000L, mutedFlag = false, freshSrcIds = emptySet())
        repeat(4) { i -> last = none.onSteer(3_001L + i, mutedFlag = false, freshSrcIds = emptySet()) }
        assertTrue(last.logs.contains("BBMUTE pod_no_mutes applied=2"))
        assertTrue(last.warnings.contains(BtrxPodMuteSync.noMutesWarning(2)))
        assertEquals(
            "Drone Pod reports no mutes; the app is still muting 2 source(s).",
            BtrxPodMuteSync.noMutesWarning(2),
        )
        assertTrue(last.frames.isNotEmpty() && last.frames.all { it.op == BtrxProtocol.MUTE_ADD && it.reason == BtrxPodMuteSync.REASON_RESEND })
    }

    @Test fun labelSanitizeCutUniquenessAndFallback() {
        assertEquals("DJIUAV-16148C", BtrxSourceLabel.sanitize(" \nDJI\tUAV-16148C  "))
        assertEquals("DJI UAV", BtrxSourceLabel.sanitize("  DJI   UAV  "))
        assertEquals("AB", BtrxSourceLabel.sanitize("A\u0001B\u007F"))
        val cut = BtrxSourceLabel.sanitize("12345678901234567890EXTRA")
        assertEquals("12345678901234567890…", cut)
        assertEquals(21, cut.length)
        val early = src(key = 1L, first = 10L, make = 0x004C, model = 0x10, instance = 1, makeName = "Apple", shortId = "aaa")
        val later = early.copy(key = 2L, srcId = 2, firstHeardUs = 20L, shortId = "bbb")
        val labels = BtrxSourceLabel.assign(listOf(later, early)) { null }
        assertEquals(early.displayName, labels.getValue(1L))
        assertEquals(early.displayName + " #2", labels.getValue(2L))
        val named = BtrxSourceLabel.assign(listOf(early)) { "  DJI  UAV  " }
        assertEquals("DJI UAV", named.getValue(1L))
        assertEquals(early.displayName, BtrxSourceLabel.base(early, "   "))
    }

    @Test fun autoResolveRulesAndUndoBlocks() {
        assertEquals(BtrxOwnResolve.REASON_NAME, BtrxOwnResolve.reason("  dji UAV-1", 0, 0L, blocked = false))
        assertEquals(BtrxOwnResolve.REASON_COMPANY, BtrxOwnResolve.reason("Other", 0x08AA, 0L, blocked = false))
        assertEquals(BtrxOwnResolve.REASON_COMPANY, BtrxOwnResolve.reason("Other", 0x108AA, 0L, blocked = false))
        assertEquals(BtrxOwnResolve.REASON_NAME, BtrxOwnResolve.reason("DJI", 0x08AA, BtrxOwnResolve.HOLD_US, blocked = false))
        assertEquals(BtrxOwnResolve.REASON_HELD, BtrxOwnResolve.reason("Other", 1, BtrxOwnResolve.HOLD_US, blocked = false))
        assertNull(BtrxOwnResolve.reason("Other", 1, BtrxOwnResolve.HOLD_US - 1, blocked = false))
        assertNull(BtrxOwnResolve.reason("DJI", 0x08AA, BtrxOwnResolve.HOLD_US, blocked = true))
        assertEquals("Own aircraft muted automatically: DJI UAV. Undo", BtrxOwnResolve.note("DJI UAV"))
        assertEquals("BBOWN G3NE4U auto-resolved (dji_name)", BtrxOwnResolve.log("G3NE4U", BtrxOwnResolve.REASON_NAME))
        assertEquals("BBOWN G3NE4U dismissed", BtrxOwnResolve.dismissed("G3NE4U"))
    }

    @Test fun notMineAnswerIsNotOwnMute() {
        val notMine = src(key = 1L, srcId = 11, flags = BtrxBearingNative.SRC_OWN_CLEARED)
        val own = src(key = 2L, srcId = 22, flags = BtrxBearingNative.SRC_IGNORED)
        val launchNotMine = src(
            key = 3L, srcId = 33,
            flags = BtrxBearingNative.SRC_LAUNCH or BtrxBearingNative.SRC_MUTED or BtrxBearingNative.SRC_OWN_CLEARED,
        )
        val answers = BtrxOwnAnswers().plus(1L, 11).plus(2L, 22).plus(3L, 33)
        val rows = BtrxPodMuteSync.classify(listOf(notMine, own, launchNotMine), 10L, answers, emptySet(), emptySet(), emptySet())
        assertNull(rows.first { it.srcId == 11 }.prio)
        assertEquals(BtrxPodMuteSync.PRIO_OWN, rows.first { it.srcId == 22 }.prio)
        assertEquals(BtrxPodMuteSync.PRIO_LAUNCH, rows.first { it.srcId == 33 }.prio)
        // Undo un-ignores and drops the answer. Un-ignored alone is enough: a leftover answer is not own.
        val undone = src(key = 2L, srcId = 22)
        val stillAnswered = BtrxPodMuteSync.classify(listOf(undone), 10L, answers, emptySet(), emptySet(), emptySet())
        assertNull(stillAnswered.single().prio)
        val cleared = BtrxPodMuteSync.classify(
            listOf(undone), 10L, answers.minus(2L, 22), emptySet(), emptySet(), emptySet(),
        )
        assertNull(cleared.single().prio)
    }

    @Test fun showSkipsOwnAndOwnSuspect() {
        val launch = BtrxBearingNative.SRC_LAUNCH or BtrxBearingNative.SRC_MUTED
        val plain = src(key = 1L, flags = launch)
        val suspect = src(key = 2L, flags = launch or BtrxBearingNative.SRC_OWN_SUSPECT)
        val own = src(key = 3L, flags = launch or BtrxBearingNative.SRC_IGNORED)
        val answers = BtrxOwnAnswers().plus(3L, 3)
        assertEquals(listOf(1L), BtrxShowLaunch.unmuteKeys(listOf(plain, suspect, own), answers))
        val counts = BtrxShowLaunch.counts(listOf(plain, suspect, own), answers)
        assertEquals(1, counts.first)
        assertEquals(1, counts.second)
        assertTrue(BtrxShowLaunch.eligible(listOf(plain, suspect, own), answers).none { it.ownSuspect || answers.answered(it) })
    }

    @Test fun recentListWindowAndSort() {
        val now = 600_000_000L
        val fresh = src(key = 1L, last = now - 10_000_000L, first = now - 400_000_000L)
        val heard = src(key = 2L, last = now - 119_000_000L, first = now - 400_000_000L)
        val tooOld = src(key = 3L, last = now - 121_000_000L, first = now - 400_000_000L)
        val brandNew = src(key = 4L, last = now - 200_000_000L, first = now - 179_000_000L)
        val ignored = src(key = 5L, last = now, flags = BtrxBearingNative.SRC_IGNORED)
        val rows = BtrxRecentSources.list(listOf(heard, tooOld, brandNew, fresh, ignored), now)
        assertEquals(listOf(1L, 2L, 4L), rows.map { it.key })
        val (text, dim) = BtrxRecentSources.heard(now, now - 6_000_000L)
        assertEquals("heard 6 s ago", text)
        assertTrue(dim)
        assertFalse(BtrxRecentSources.heard(now, now - 5_000_000L).second)
    }

    @Test fun newSourceChipLifetime() {
        val now = 200_000_000L
        val newest = src(key = 2L, first = 50_000_000L, last = now - 1_000_000L)
        val older = src(key = 1L, first = 10_000_000L, last = now)
        val launch = src(key = 3L, first = 80_000_000L, last = now, flags = BtrxBearingNative.SRC_LAUNCH)
        val own = src(key = 4L, first = 90_000_000L, last = now, flags = BtrxBearingNative.SRC_OWN_SUSPECT)
        val muted = src(key = 5L, first = 95_000_000L, last = now, flags = BtrxBearingNative.SRC_MUTED)
        val chip = BtrxNewSourceChip.pick(listOf(older, launch, own, muted, newest), now, emptySet(), 0L) { it.shortId }
        assertEquals(2L, chip?.key)
        assertEquals("New: S2 · 1 s ago · Focus", chip?.text)
        assertNull(BtrxNewSourceChip.pick(listOf(newest.copy(lastHeardUs = now - 61_000_000L)), now, emptySet(), 0L) { it.shortId })
        assertNull(BtrxNewSourceChip.pick(listOf(newest), now, setOf(2L), 0L) { it.shortId })
        assertNull(BtrxNewSourceChip.pick(listOf(newest), now, emptySet(), 2L) { it.shortId })
    }

    @Test fun directionCueSectorsAmbiguousNeedKAndNoRay() {
        assertEquals("AHEAD", BtrxDirectionCue.sector(0.0))
        assertEquals("AHEAD", BtrxDirectionCue.sector(22.5))
        assertEquals("AHEAD", BtrxDirectionCue.sector(-22.5))
        assertEquals("LEFT-AHEAD", BtrxDirectionCue.sector(-22.6))
        assertEquals("RIGHT-AHEAD", BtrxDirectionCue.sector(22.6))
        assertEquals("LEFT-AHEAD", BtrxDirectionCue.sector(-67.5))
        assertEquals("RIGHT-AHEAD", BtrxDirectionCue.sector(67.5))
        assertEquals("LEFT", BtrxDirectionCue.sector(-67.6))
        assertEquals("RIGHT", BtrxDirectionCue.sector(90.0))
        assertEquals("LEFT", BtrxDirectionCue.sector(-112.4))
        assertEquals("RIGHT", BtrxDirectionCue.sector(112.4))
        assertEquals("LEFT-BEHIND", BtrxDirectionCue.sector(-112.5))
        assertEquals("RIGHT-BEHIND", BtrxDirectionCue.sector(157.4))
        assertEquals("BEHIND", BtrxDirectionCue.sector(157.5))
        assertEquals("BEHIND", BtrxDirectionCue.sector(-180.0))
        val left = src(ray = ray(-90f, 0L), effective = 5.2f)
        assertEquals("Direction: LEFT (rough, 0 s ago)", BtrxDirectionCue.line(left, 0.0, 0L))
        val mature = src(ray = ray(-90f, 0L), effective = 8f)
        assertEquals("Direction: LEFT (0 s ago)", BtrxDirectionCue.line(mature, 0.0, 0L))
        val unsure = src(ray = ray(-90f, 0L, ambiguous = true), effective = 7.2f)
        assertEquals(
            "Direction: LEFT side, front or back unsure (rough, 0 s ago)",
            BtrxDirectionCue.line(unsure, 0.0, 0L),
        )
        val unsureMature = src(ray = ray(-90f, 0L, ambiguous = true), effective = 8f)
        assertEquals(
            "Direction: LEFT side, front or back unsure (0 s ago)",
            BtrxDirectionCue.line(unsureMature, 0.0, 0L),
        )
        val ahead = src(ray = ray(0f, 0L, ambiguous = true), effective = 0f)
        assertEquals("Direction: ahead or behind (rough, 0 s ago)", BtrxDirectionCue.line(ahead, 10.0, 0L))
        assertEquals(BtrxRc34.HEARD_NO_DIRECTION, BtrxDirectionCue.line(src(), 0.0, 0L))
        val stale = src(ray = ray(0f, 0L), effective = 1f)
        assertNull(BtrxDirectionCue.line(stale, 0.0, 31_000_000L))
        assertEquals(8L, BtrxDirectionCue.RAY_MAX_AGE_S)
        val est = BtrxBearingEstimate(1.0, 2.0, 10f, 4f, 20f, false, 0.0, 0.0, 0f)
        assertNull(BtrxDirectionCue.line(src(est = est, ray = ray(0f, 0L)), 0.0, 0L))
        assertEquals(1, BtrxDirectionCue.needK(8f))
        assertEquals(1, BtrxDirectionCue.needK(7.1f))
        assertEquals(BtrxDirectionCue.ROLL_WARNING, BtrxReadiness.IMU_ROLL_TEXT)
        assertEquals(
            "BBHDG t_ms=5 raw_cam_yaw=1.500 rule=cam_minus_90 yaw_true=-88.500 stream=DJI",
            BtrxHeadingLog.line(5L, 1.5, -88.5, "DJI"),
        )
    }
}
