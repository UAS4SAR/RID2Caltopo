package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** Pinpoint math, picker order, unmute, and the bulk-mute line (build 467). */
class BtrxPinpointTest {
    @Test fun arrowUsesTheDeadbandAndNeedsBothSides() {
        val s = BtrxPinpoint.Session()
        s.open(1)
        assertEquals(BtrxPinpoint.Arrow.LEFT, s.ingest(rep(0, 1, -50, -60), 0).view!!.arrow)
        assertEquals(10.0, s.view(0)!!.deltaDb!!, 1e-9)
        val ahead = BtrxPinpoint.Session()
        ahead.open(1)
        assertEquals(BtrxPinpoint.Arrow.AHEAD, ahead.ingest(rep(0, 1, -50, -51), 0).view!!.arrow)
        val right = BtrxPinpoint.Session()
        right.open(1)
        assertEquals(BtrxPinpoint.Arrow.RIGHT, right.ingest(rep(0, 1, -60, -50), 0).view!!.arrow)
        val one = BtrxPinpoint.Session()
        one.open(1)
        val missing = one.ingest(rep(0, 1, -58, null), 0).view!!
        assertEquals(BtrxPinpoint.Arrow.UNKNOWN, missing.arrow)
        assertNull(missing.deltaDb)
        assertTrue(missing.barsKnown)
        assertEquals(
            "BBPIN src=0001 rssi_port=-58 rssi_stbd=- delta=- arrow=- turn=- bars=7",
            missing.logLine,
        )
    }

    @Test fun deadbandIsMeasuredOnTheSmoothedDelta() {
        val s = BtrxPinpoint.Session()
        s.open(1)
        s.ingest(rep(0, 1, -50, -53), 0)
        val at = s.ingest(rep(1_000, 1, -50, -50), 1_000).view!!
        assertEquals(1.5, at.deltaDb!!, 1e-9)
        assertEquals(BtrxPinpoint.Arrow.LEFT, at.arrow)
        val under = BtrxPinpoint.Session()
        under.open(1)
        under.ingest(rep(0, 1, -50, -52), 0)
        val below = under.ingest(rep(1_000, 1, -50, -50), 1_000).view!!
        assertEquals(1.0, below.deltaDb!!, 1e-9)
        assertEquals(BtrxPinpoint.Arrow.AHEAD, below.arrow)
    }

    @Test fun barsMapAcrossTheRangeAndClamp() {
        assertEquals(0, BtrxPinpoint.barsOf(null))
        assertEquals(0, BtrxPinpoint.barsOf(-110.0))
        assertEquals(0, BtrxPinpoint.barsOf(-100.0))
        assertEquals(5, BtrxPinpoint.barsOf(-70.0))
        assertEquals(10, BtrxPinpoint.barsOf(-40.0))
        assertEquals(10, BtrxPinpoint.barsOf(-30.0))
        val s = BtrxPinpoint.Session()
        s.open(1)
        val none = s.ingest(rep(0, 1, null, null), 0).view!!
        assertEquals(0, none.bars)
        assertFalse(none.barsKnown)
        assertEquals("—", none.barsText)
        assertTrue(none.heard)
    }

    @Test fun turnFollowsYawChangeNotHeading() {
        assertEquals(BtrxPinpoint.Turn.RIGHT, turn(0, 100))
        assertEquals(BtrxPinpoint.Turn.LEFT, turn(100, 40))
        assertEquals(BtrxPinpoint.Turn.STEADY, turn(0, 20))
        assertEquals(BtrxPinpoint.Turn.RIGHT, turn(0, 30))
        assertEquals(BtrxPinpoint.Turn.STEADY, turn(3599, 0))
        assertEquals(1, BtrxPinpoint.unwrapTenths(3599, 0))
        val bad = BtrxPinpoint.Session()
        bad.open(1)
        bad.ingest(yaw(0, 0, ok = true, epoch = 0), 0)
        assertEquals(BtrxPinpoint.Turn.UNKNOWN, bad.ingest(yaw(1_000, 100, ok = false, epoch = 0), 1_000).view!!.turn)
        val epoch = BtrxPinpoint.Session()
        epoch.open(1)
        epoch.ingest(yaw(0, 100, ok = true, epoch = 0), 0)
        assertEquals(BtrxPinpoint.Turn.UNKNOWN, epoch.ingest(yaw(1_000, 100, ok = true, epoch = 1), 1_000).view!!.turn)
        val missing = BtrxPinpoint.Session()
        missing.open(1)
        missing.ingest(yaw(0, null, ok = false, epoch = 0), 0)
        assertEquals(BtrxPinpoint.Turn.UNKNOWN, missing.ingest(yaw(1_000, null, ok = false, epoch = 0), 1_000).view!!.turn)
    }

    /** 1 Hz SRC_REPORTs used to leave one yaw sample inside the 1 s prune, so the turn stayed unknown. */
    @Test fun turnKeepsOneHertzSamplesAndTrustsOnlyTheNewestOk() {
        assertEquals(3.0, BtrxPinpoint.TURN_KEEP_S, 0.0)
        assertEquals(0.5, BtrxPinpoint.TURN_MIN_DT_S, 0.0)
        assertEquals(1.0, BtrxPinpoint.TURN_WINDOW_S, 0.0)
        // A gap just over 1 s used to prune the older sample. 10 deg in 1.1 s is a right turn.
        assertEquals(BtrxPinpoint.Turn.RIGHT, feed(yaw(0, 0, true, 0), yaw(1_100, 100, true, 0)))
        assertEquals(BtrxPinpoint.Turn.LEFT, feed(yaw(0, 100, true, 0), yaw(1_000, 40, true, 0)))
        assertEquals(BtrxPinpoint.Turn.STEADY, feed(yaw(0, 0, true, 0), yaw(1_000, 20, true, 0)))
        assertEquals(BtrxPinpoint.Turn.STEADY, feed(yaw(0, 3599, true, 0), yaw(1_000, 0, true, 0)))
        // Three 1 Hz reports: the oldest is still inside the 3 s keep.
        assertEquals(
            BtrxPinpoint.Turn.RIGHT,
            feed(yaw(0, 0, true, 0), yaw(1_000, 40, true, 0), yaw(2_000, 80, true, 0)),
        )
        // Newest not ok: unknown, even after a real turn.
        assertEquals(
            BtrxPinpoint.Turn.UNKNOWN,
            feed(yaw(0, 0, true, 0), yaw(1_000, 100, true, 0), yaw(2_000, 200, false, 0)),
        )
        // An older not-ok sample sits before the ok run and does not cancel it. 10 deg in 1 s.
        assertEquals(
            BtrxPinpoint.Turn.RIGHT,
            feed(yaw(0, 0, false, 0), yaw(1_000, 0, true, 0), yaw(2_000, 100, true, 0)),
        )
        // Epoch change: only samples after the change. Two of them still turn; one is unknown.
        assertEquals(
            BtrxPinpoint.Turn.RIGHT,
            feed(yaw(0, 0, true, 0), yaw(1_000, 0, true, 1), yaw(2_000, 100, true, 1)),
        )
        assertEquals(
            BtrxPinpoint.Turn.UNKNOWN,
            feed(yaw(0, 0, true, 0), yaw(1_000, 200, true, 1)),
        )
        // Shorter than 0.5 s, even with a large yaw step.
        assertEquals(BtrxPinpoint.Turn.UNKNOWN, feed(yaw(0, 0, true, 0), yaw(400, 200, true, 0)))
        // A sample older than TURN_KEEP_S is gone, so this rate is 10 deg over the kept 3 s (right), not 10 deg over 4 s (steady).
        assertEquals(
            BtrxPinpoint.Turn.RIGHT,
            feed(yaw(0, 0, true, 0), yaw(1_000, 0, true, 0), yaw(4_000, 100, true, 0)),
        )
    }

    @Test fun notHeardAfterFiveSecondsAndTheLogUsesDashes() {
        val s = BtrxPinpoint.Session()
        assertEquals(listOf("BBPIN open src=0007"), s.open(7))
        assertTrue(s.ingest(rep(0, 7, -40, -40), 0).view!!.heard)
        assertTrue(s.ingest(quiet(4_999), 4_999).view!!.heard)
        val late = s.ingest(quiet(5_000), 5_000).view!!
        assertFalse(late.heard)
        assertEquals("not heard", late.label)
        assertEquals("—", late.portText)
        assertEquals("—", late.arrowText)
        assertEquals("—", late.turnTag)
        assertEquals(
            "BBPIN src=0007 rssi_port=- rssi_stbd=- delta=- arrow=- turn=- bars=-",
            late.logLine,
        )
        assertEquals(listOf("BBPIN close src=0007"), s.close())
        assertTrue(s.close().isEmpty())
    }

    @Test fun dataLineIsAtMostOneHertz() {
        val s = BtrxPinpoint.Session()
        s.open(0xc642)
        val first = s.ingest(rep(0, 0xc642, -58, -66), 0)
        assertEquals(
            "BBPIN src=c642 rssi_port=-58 rssi_stbd=-66 delta=+8.0 arrow=left turn=- bars=7",
            first.logs.single(),
        )
        assertTrue(s.ingest(rep(999, 0xc642, -58, -66), 999).logs.isEmpty())
        assertEquals(1, s.ingest(rep(1_000, 0xc642, -58, -66), 1_000).logs.size)
        assertTrue(s.ingest(rep(1_999, 0xc642, -58, -66), 1_999).logs.isEmpty())
    }

    @Test fun pickerRanksMutedAndFocusedByStrength() {
        val rows = BtrxPinpoint.rank(
            listOf(
                picked(1, port = -60, max = -60, heard = 50, focused = true),
                picked(2, port = -40, max = -30, heard = 10, muted = true),
                picked(3, last = -70, max = -70, heard = 90),
                picked(4, heard = 80, own = true, fresh = true),
            ),
            nowUs = 1_000_000L,
        )
        assertEquals(listOf(2L, 1L, 3L, 4L), rows.map { it.key })
        assertEquals(listOf("muted", "strongest"), rows[0].tags)
        assertEquals(listOf("focused"), rows[1].tags)
        assertTrue(rows[2].tags.isEmpty())
        assertEquals(listOf("own?", "new"), rows[3].tags)
        assertEquals("0002", rows[0].srcHex)
        assertEquals(-40, rows[0].rssiPortDbm)
        assertNull(rows[0].rssiStbdDbm)
    }

    @Test fun frozenOrderKeepsPreviousOrderAndAppendsNone() {
        val ranked = BtrxPinpoint.rank(
            listOf(
                picked(1, port = -55, heard = 1),
                picked(2, port = -40, heard = 2, muted = true),
                picked(3, port = -70, heard = 3),
                picked(4, port = -30, heard = 4),
            ),
            nowUs = 5_000_000L,
        )
        assertEquals(listOf(4L, 2L, 1L, 3L), ranked.map { it.key })
        val frozen = BtrxPinpoint.frozenOrder(listOf(1L, 2L, 3L), ranked)
        assertEquals(listOf(1L, 2L, 3L), frozen.map { it.key })
        assertEquals(-55, frozen[0].rssiPortDbm)
        assertEquals(listOf("muted"), frozen[1].tags)
        assertTrue(frozen.none { it.key == 4L })
        val kept = BtrxPinpoint.rank(listOf(picked(2, port = -80, muted = true)), nowUs = 0L).single()
        val later = BtrxPinpoint.rank(listOf(picked(1, port = -41), picked(9, port = -20)), nowUs = 0L)
        val still = BtrxPinpoint.frozenOrder(listOf(2L, 1L), later + kept)
        assertEquals(listOf(2L, 1L), still.map { it.key })
        assertEquals(-80, still[0].rssiPortDbm)
        assertEquals(-41, still[1].rssiPortDbm)
        assertTrue(BtrxPinpoint.frozenOrder(emptyList(), ranked).isEmpty())
    }

    @Test fun unionKeepsMutedOutsideSourcesAndHonestAge() {
        assertEquals(-1L, BtrxPinpoint.heardAgoS(0L, 5_000L))
        assertEquals(0L, BtrxPinpoint.heardAgoS(5_000L, 5_000L))
        assertEquals(12L, BtrxPinpoint.heardAgoS(1_000L, 13_000L))
        val bearing = picked(10, port = -50)
        val same = picked(10, port = -20).copy(inBearing = false)
        val outside = picked(11, port = -30, muted = true).copy(
            inBearing = false,
            heardAgoS = 12L,
            launch = false,
        )
        val merged = BtrxPinpoint.unionBySrc(listOf(bearing), listOf(same, outside))
        assertEquals(listOf(10L, 11L), merged.map { it.key })
        assertTrue(merged[0].inBearing)
        assertEquals(-50, merged[0].rssiPortDbm)
        val rows = BtrxPinpoint.rank(merged, nowUs = 90_000_000L)
        val extra = rows.single { it.key == 11L }
        assertEquals(12L, extra.heardAgoS)
        assertEquals(listOf("muted", "not in bearing"), extra.tags.filter { it != "strongest" && it != "new" })
        val tagged = BtrxPinpoint.rank(
            listOf(picked(1, port = -40, focused = true, own = true, fresh = true).copy(launch = true, inBearing = false, muted = true)),
            nowUs = 0L,
        ).single()
        assertEquals(listOf("muted", "launch", "own?", "focused", "new", "strongest", "not in bearing"), tagged.tags)
    }

    @Test fun snapshotLessNearbyAndPickerRows() {
        val seen = BtrxPinpoint.SeenSignal(
            srcId = 0x00AB,
            name = "Pod",
            deviceInfoLine = "Pod info",
            maker = "Acme",
            rssiPortDbm = -48,
            rssiStbdDbm = -55,
            peakRssiDbm = -40,
            hits = 4,
            seenMs = 9_000L,
            appMuted = false,
        )
        val dropped = seen.copy(srcId = 0, name = "drop")
        val rows = BtrxPinpoint.rowsWithoutBearing(listOf(seen, dropped), setOf(0x00CD), setOf(0x00AB), 13_000L)
        assertEquals(listOf(0x00AB, 0x00CD), rows.map { it.srcId })
        val pod = rows[0]
        assertEquals("Pod", pod.uiName)
        assertEquals("00ab", pod.srcHex)
        assertEquals("00ab", pod.shortId)
        assertEquals(-48, pod.rssiPortDbm)
        assertEquals(-55, pod.rssiStbdDbm)
        assertEquals(-40, pod.maxRssiDbm)
        assertEquals(-40, pod.lastRssiDbm)
        assertEquals(4L, pod.heardAgoS)
        assertEquals(4, pod.reportsInWindow)
        assertEquals(listOf("muted", "new", "strongest", "not in bearing"), pod.tags)
        val mute = rows[1]
        assertEquals("00cd", mute.uiName)
        assertEquals(null, mute.rssiPortDbm)
        assertEquals(null, mute.rssiStbdDbm)
        assertEquals(null, mute.maxRssiDbm)
        assertEquals(-1L, mute.heardAgoS)
        assertEquals(listOf("muted", "not in bearing"), mute.tags)
        assertTrue(BtrxPinpoint.rowsWithoutBearing(emptyList(), emptySet(), emptySet(), 0L).isEmpty())
    }

    @Test fun closedListFeedsDoNoWorkUntilASurfaceOpens() {
        val gate = BtrxPinpoint.ListGate()
        assertFalse(gate.open)
        assertFalse(gate.onReport())
        assertFalse(gate.onReport())
        assertEquals(0, gate.builds)
        assertFalse(gate.noteRefresh())
        assertTrue(gate.setPicker(true))
        assertFalse(gate.setPicker(true))
        assertEquals(1, gate.builds)
        assertTrue(gate.onReport())
        assertEquals(2, gate.builds)
        assertTrue(gate.noteRefresh())
        assertEquals(3, gate.builds)
        assertFalse(gate.setPicker(false))
        assertFalse(gate.onReport())
        assertFalse(gate.noteRefresh())
        assertEquals(3, gate.builds)
        assertTrue(gate.setPanel(true))
        assertTrue(gate.onReport())
        assertFalse(gate.setPanel(false))
        assertTrue(gate.setMuteMenu(true))
        assertTrue(gate.onReport())
        assertFalse(gate.setMuteMenu(false))
        assertFalse(gate.onReport())
        assertEquals(7, gate.builds)
        BtrxManager.setPinpointPickerOpenNow(false)
        BtrxManager.setPinpointPanelOpenNow(false)
        BtrxManager.setMuteMenuOpenNow(false)
        try {
            val closed = BtrxManager.pinpointListBuilds
            BtrxManager.onPinpointReportForLists()
            BtrxManager.onPinpointReportForLists()
            assertEquals(closed, BtrxManager.pinpointListBuilds)
            assertFalse(BtrxManager.pinpointListsOpen)
            BtrxManager.setPinpointPickerOpenNow(true)
            assertTrue(BtrxManager.pinpointListsOpen)
            assertEquals(closed + 1, BtrxManager.pinpointListBuilds)
            BtrxManager.onPinpointReportForLists()
            assertEquals(closed + 2, BtrxManager.pinpointListBuilds)
            BtrxManager.setPinpointPickerOpenNow(false)
            BtrxManager.setPinpointPanelOpenNow(true)
            assertEquals(closed + 3, BtrxManager.pinpointListBuilds)
            BtrxManager.onPinpointReportForLists()
            assertEquals(closed + 4, BtrxManager.pinpointListBuilds)
            BtrxManager.setPinpointPanelOpenNow(false)
            BtrxManager.onPinpointReportForLists()
            assertEquals(closed + 4, BtrxManager.pinpointListBuilds)
            assertFalse(BtrxManager.pinpointListsOpen)
        } finally {
            BtrxManager.setPinpointPickerOpenNow(false)
            BtrxManager.setPinpointPanelOpenNow(false)
            BtrxManager.setMuteMenuOpenNow(false)
        }
    }

    @Test fun sessionMuteBySrcIdClearsWithoutABearingRow() {
        val token = BtrxRc33.rowToken(0x00AB, 0)!!
        val state = BtrxRc33.IgnoreState(rules = setOf(BtrxRc33.RULE_HIDE_APPLE), rows = setOf(token))
        val next = BtrxPinpoint.dropSessionMuteSrc(state, 0x00AB)
        assertEquals(setOf(BtrxRc33.RULE_HIDE_APPLE), next.rules)
        assertTrue(next.rows.isEmpty())
        assertEquals(state, BtrxPinpoint.dropSessionMuteSrc(state, 0))
    }

    @Test fun pickerBreaksTiesByMaxRssiThenHeardTime() {
        val rows = BtrxPinpoint.rank(
            listOf(
                picked(1, port = -50, max = -40, heard = 1),
                picked(2, port = -50, max = -40, heard = 9),
                picked(3, port = -50, max = -80, heard = 100),
            ),
            nowUs = 0L,
        )
        assertEquals(listOf(2L, 1L, 3L), rows.map { it.key })
    }

    @Test fun unmuteClearsTheSessionMuteAndSendsRemove() {
        val token = BtrxRc33.rowToken(0x00C6, 0)!!
        val state = BtrxRc33.IgnoreState(
            rules = setOf(BtrxRc33.RULE_HIDE_APPLE),
            rows = setOf(token),
            sessionKeys = setOf(9L),
        )
        val next = BtrxPinpoint.dropSessionMute(state, 0x00C6, 0, 9L)
        assertEquals(setOf(BtrxRc33.RULE_HIDE_APPLE), next.rules)
        assertTrue(next.rows.isEmpty())
        assertTrue(next.sessionKeys.isEmpty())
        assertEquals("BBPIN unmute src=00c6 pod=sent", BtrxPinpoint.unmuteLog(0x00C6, true))
        assertEquals("BBPIN unmute src=00c6 pod=none", BtrxPinpoint.unmuteLog(0x00C6, false))

        val kept = apple(1, 0x0001)
        val exempt = apple(2, 0x0002)
        val decision = BtrxRc33.decide(
            listOf(kept, exempt),
            BtrxRc33.IgnoreState(rules = setOf(BtrxRc33.RULE_HIDE_APPLE)),
            focusKey = 0L,
            exemptSrc = setOf(0x0002),
        )
        assertEquals(setOf(1L), decision.hideKeys)
        assertEquals(setOf(0x0001), decision.ruleSrc)
        assertTrue(decision.logs.any { it.contains("reason=pinpoint") })

        val planner = BtrxPodMutePlanner()
        val src = BtrxPodMuteSync.Source(0x0010, 0, "a", 0L, 1L, BtrxPodMuteSync.PRIO_RULE, rssiDbm = -40)
        assertEquals(P.MUTE_ADD, planner.push(0L, listOf(src)).frames.single().op)
        planner.onSteer(BtrxPodMuteSync.TAKE_GRACE_MS, mutedFlag = true, freshSrcIds = emptySet())
        val gone = src.copy(prio = null, ageMs = BtrxPodMuteSync.GONE_MS + 1)
        assertTrue(planner.push(4_000L, listOf(gone)).frames.none { it.op == P.MUTE_REMOVE })
        planner.setExemptSrc(0x0010)
        val removed = planner.push(5_000L, listOf(gone))
        assertEquals(P.MUTE_REMOVE, removed.frames.single().op)
        assertEquals(0x0010, removed.frames.single().srcId)
        assertTrue(planner.takeRemove(0x0010))
        assertFalse(planner.takeRemove(0x0010))
    }

    @Test fun bulkMuteLineCountsOnlyAckedPodMutes() {
        assertEquals(listOf("Apple", "Samsung"), BtrxPinpoint.ruleNames(setOf(BtrxRc33.RULE_HIDE_SAMSUNG, BtrxRc33.RULE_HIDE_APPLE)))
        assertEquals(listOf("Apple"), BtrxPinpoint.ruleNames(setOf(BtrxRc33.RULE_HIDE_APPLE, BtrxRc33.RULE_ANDROID_SEARCH)))
        assertNull(BtrxPinpoint.bulkLine(emptyList(), 0, 0))
        assertEquals("Bulk mutes: Apple, Samsung (4 sources)", BtrxPinpoint.bulkLine(listOf("Apple", "Samsung"), 4, 0))
        assertEquals("Bulk mutes: Apple (1 source)", BtrxPinpoint.bulkLine(listOf("Apple"), 1, 0))
        val summary = BtrxPinpoint.bulkSummary(
            setOf(BtrxRc33.RULE_HIDE_APPLE),
            listOf(apple(1, 0x0001), apple(2, 0x0002, focused = true), apple(3, 0x0003)),
            focusKey = 2L,
            exemptSrc = setOf(0x0003),
            keptSrc = setOf(0x0001),
            ackedSrc = emptySet(),
        )
        assertEquals(listOf("Apple"), summary.ruleNames)
        assertEquals(3, summary.matched)
        assertEquals(1, summary.appOnly)
        assertEquals("Bulk mutes: Apple (3 sources) · 1 app-only", summary.text)

        val model = model()
        model.ready()
        val a = BtrxPodMuteSync.Source(0x0001, 0, "a", 0L, 1L, BtrxPodMuteSync.PRIO_RULE, rssiDbm = -40)
        val b = BtrxPodMuteSync.Source(0x0002, 0, "b", 0L, 2L, BtrxPodMuteSync.PRIO_RULE, rssiDbm = -50)
        model.desk.notePodMuteSources(listOf(a, b))
        model.ack(P.MUTE_ADD, 0x0001)
        val held = model.desk.podMuteHeld()
        assertEquals(setOf(0x0001, 0x0002), held.kept)
        assertEquals(setOf(0x0001), held.acked)
        val line = BtrxPinpoint.bulkSummary(
            setOf(BtrxRc33.RULE_HIDE_APPLE),
            listOf(apple(1, 0x0001), apple(2, 0x0002)),
            focusKey = 0L,
            exemptSrc = emptySet(),
            keptSrc = held.kept,
            ackedSrc = held.acked,
        )
        assertEquals(1, line.appOnly)
        assertEquals("Bulk mutes: Apple (2 sources) · 1 app-only", line.text)
        model.sender.sent.clear()
        model.desk.setPinpointExempt(0x0001)
        model.desk.notePodMuteSources(listOf(a, b))
        assertTrue(model.sent().any { it.first == P.MUTE_REMOVE && it.second == 0x0001 })
        assertTrue(model.desk.takePinpointRemove(0x0001))
    }

    /** Hide… menu copy is Mute…. Estimate, label, older, and signals-list strings stay. No launch mute; a user mute says Mute. */
    @Test fun categoryAndFocusStringsSayMute() {
        assertEquals("Mute…", BtrxRc33.HIDE_MENU)
        assertEquals("Mute Apple", BtrxRc33.LABEL_HIDE_APPLE)
        assertEquals("Mute Samsung", BtrxRc33.LABEL_HIDE_SAMSUNG)
        assertEquals("Mute chargers, cameras and appliances", BtrxRc33.LABEL_HIDE_APPLIANCES)
        assertEquals("Mute the others", BtrxBearingView.FOCUS_HIDE_OTHERS)
        assertEquals(BtrxRc33.LABEL_HIDE_APPLE, BtrxRc33.preset(BtrxRc33.RULE_HIDE_APPLE)!!.label)
        assertEquals(BtrxRc33.LABEL_HIDE_SAMSUNG, BtrxRc33.preset(BtrxRc33.RULE_HIDE_SAMSUNG)!!.label)
        assertEquals(BtrxRc33.LABEL_HIDE_APPLIANCES, BtrxRc33.preset(BtrxRc33.RULE_HIDE_APPLIANCES)!!.label)
        assertEquals("Hide estimates wider than", BtrxBearingView.SETTING_MAX_PM)
        assertEquals("Hide labels with fewer reports than", BtrxBearingView.SETTING_MIN_REPORTS)
        assertEquals("Hide older", BtrxBearingText.HIDE_OLDER)
        assertEquals("Hide signals list", BtrxRc33.HIDE_SIGNALS)
        assertEquals("Mute all", BtrxBearingText.MUTE_ALL)
        assertEquals(BtrxPodMuteSync.PRIO_USER, "user")
        assertEquals("Searching for an Android: hide Apple", BtrxRc33.LABEL_ANDROID_SEARCH)
        assertEquals("Searching for an iPhone: hide Android", BtrxRc33.LABEL_IPHONE_SEARCH)
    }

    @Test fun categoryRulesStartEmptyAndScanEntryClearsThem() {
        assertTrue(BtrxRc33.IgnoreState().rules.isEmpty())
        assertTrue(BtrxRc33.IgnoreState().rows.isEmpty())
        assertTrue(BtrxRc33.IgnoreState().sessionKeys.isEmpty())
        assertEquals(0, BtrxRc33.IgnoreState().restoreCount)
        BtrxManager.setListenMode(BtrxRc35.ListenMode.IGNORE)
        BtrxManager.setListenMode(BtrxRc35.ListenMode.SCAN)
        BtrxManager.setListenMode(BtrxRc35.ListenMode.IGNORE)
        assertTrue(BtrxManager.ignores.value.rules.isEmpty())
        BtrxManager.toggleIgnoreRule(BtrxRc33.RULE_HIDE_APPLE)
        assertEquals(setOf(BtrxRc33.RULE_HIDE_APPLE), BtrxManager.ignores.value.rules)
        BtrxManager.setListenMode(BtrxRc35.ListenMode.SCAN)
        assertEquals(BtrxRc33.IgnoreState(), BtrxManager.ignores.value)
        BtrxManager.setListenMode(BtrxRc35.ListenMode.IGNORE)
    }

    private fun turn(from: Int, to: Int): BtrxPinpoint.Turn =
        feed(yaw(0, from, ok = true, epoch = 0), yaw(1_000, to, ok = true, epoch = 0))

    private fun feed(vararg reports: BtrxPinpoint.Report): BtrxPinpoint.Turn {
        val s = BtrxPinpoint.Session()
        s.open(1)
        var turn = BtrxPinpoint.Turn.UNKNOWN
        for (r in reports) turn = s.ingest(r, r.tMs).view!!.turn
        return turn
    }

    private fun rep(t: Long, src: Int, port: Int?, stbd: Int?) = BtrxPinpoint.Report(
        t, null, false, 0, listOf(BtrxPinpoint.Report.Record(src, port, stbd)),
    )

    private fun quiet(t: Long) = BtrxPinpoint.Report(t, null, false, 0, emptyList())

    private fun yaw(t: Long, yawX10: Int?, ok: Boolean, epoch: Int) = BtrxPinpoint.Report(
        t, yawX10, ok, epoch, listOf(BtrxPinpoint.Report.Record(1, -50, -50)),
    )

    private fun picked(
        key: Long,
        port: Int? = null,
        stbd: Int? = null,
        last: Int? = null,
        max: Int? = null,
        heard: Long = 0L,
        muted: Boolean = false,
        focused: Boolean = false,
        own: Boolean = false,
        fresh: Boolean = false,
    ) = BtrxPinpoint.RankSource(
        key = key, srcId = key.toInt(), uiName = "n$key", shortId = "s$key", className = "phone",
        maker = null, deviceInfoLine = null, lastRssiDbm = last, maxRssiDbm = max,
        rssiPortDbm = port, rssiStbdDbm = stbd, lastHeardUs = heard, reportsInWindow = 3,
        muted = muted, focused = focused, own = own, fresh = fresh,
    )

    private fun apple(key: Long, srcId: Int, focused: Boolean = false) = BtrxRc33.subject(
        BtrxBearingSource(
            index = 0, key = key, shortId = "s$key", provisional = false, devClass = 0, rgb = 0, flags = 0,
            firstHeardUs = 0L, lastHeardUs = 0L, reportsIn = 1, reportsUsed = 1, reportsInWindow = 1,
            peakAlpha = 1f, estimate = null, latestRay = null, srcId = srcId,
            companyId = BtrxRc33.COMPANY_APPLE,
        ),
        focused,
    )

    private fun model(): Desk {
        val desk = Desk()
        return desk
    }

    private class Desk {
        var now = 100_000L
        val sender = FakeSender()
        val desk = BtrxDeskPodModel(
            object : BtrxClient.Logger {
                override fun info(message: String) {}
                override fun warn(message: String) {}
                override fun debug(message: String) {}
            },
            clock = { now },
        )
        private val pod = 0x018968BEL
        private val paired = BtrxDeskPodModel.PairedPod(pod, 0x45D35AF0L, 0x4C8C125BL, 0x351C2971L)
        private var podSeq = 0

        init {
            desk.attach(sender)
            desk.onConfigured(0x66C842CAL)
        }

        fun ready() {
            desk.restorePairedPod(paired, emptyList())
            desk.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.USB, BtrxDeskPodModel.LinkPhase.READY))
            val build = 0x0111
            val p = ByteArray(44).also {
                P.putU32(it, 0, 500)
                it[4] = build.toByte()
                it[5] = (build shr 8).toByte()
                it[6] = P.ROLE_STARBOARD.toByte()
                it[8] = 1
            }
            desk.onFrame(
                P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++podSeq, podId = paired.podId, payload = p)),
                BtrxClient.RadioMeta(pod, 0xFFFFFFFFL, -45, 9.5f, now, false),
            )
            sender.isReady = true
            sender.sent.clear()
        }

        fun ack(op: Int, srcId: Int) {
            val p = ByteArray(7)
            p[0] = op.toByte()
            p[1] = (srcId and 0xFF).toByte()
            p[2] = ((srcId ushr 8) and 0xFF).toByte()
            p[6] = 1
            desk.onFrame(
                P.decodeFrame(P.encodeFrame(P.MUTE_ACK, seq = ++podSeq, podId = paired.podId, payload = p)),
                BtrxClient.RadioMeta(pod, 0xFFFFFFFFL, -45, 9.5f, now, false),
            )
        }

        fun sent() = sender.sent.map { P.decodeFrame(it.second) }.filter { it.type == P.STEER_MUTE }
            .map { (it.payload[0].toInt() and 0xFF) to ((it.payload[1].toInt() and 0xFF) or ((it.payload[2].toInt() and 0xFF) shl 8)) }
    }

    private class FakeSender : BtrxFrameSender {
        override var isReady = true
        private var seq = 0
        val sent = mutableListOf<Pair<Long, ByteArray>>()
        override fun nextSeq() = ++seq
        override fun sendFrame(to: Long, frame: ByteArray, channel: Int) { sent += to to frame }
    }
}
