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
        assertEquals(listOf("own", "new"), rows[3].tags)
        assertEquals("0002", rows[0].srcHex)
        assertEquals(-40, rows[0].rssiPortDbm)
        assertNull(rows[0].rssiStbdDbm)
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

    /** Hide… menu copy is Mute…. The estimate, label, older, signals-list, and launch Hide strings stay. */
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
        assertEquals("Hide", BtrxBearingView.LAUNCH_HIDE)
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

    private fun turn(from: Int, to: Int): BtrxPinpoint.Turn {
        val s = BtrxPinpoint.Session()
        s.open(1)
        s.ingest(yaw(0, from, ok = true, epoch = 0), 0)
        return s.ingest(yaw(1_000, to, ok = true, epoch = 0), 1_000).view!!.turn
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
