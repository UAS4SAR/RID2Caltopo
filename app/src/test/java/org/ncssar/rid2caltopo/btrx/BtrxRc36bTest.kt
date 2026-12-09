package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** RC-36b: mute cap, exclude bit 0x10, saved own-aircraft, DETECT2 rays, backlog POD_KEYS. */
class BtrxRc36bTest {
    @Test fun legacyBuildStopsAtEightAndANewBuildSendsThirtyTwo() {
        assertEquals(8, BtrxPodMuteSync.limitForBuild(null))
        assertEquals(8, BtrxPodMuteSync.limitForBuild(0x010F))
        assertEquals(32, BtrxPodMuteSync.limitForBuild(BtrxPodMuteSync.MUTE32_FIRST_BUILD /* 0x0110 */))
        val legacy = BtrxPodMutePlanner()
        legacy.setPodCap(1L, 0x010F)
        val legacyAdds = drainAdds(legacy, (1..10).map { mute(it) }, 5)
        assertEquals((1..8).toList(), legacyAdds.distinct())
        assertTrue(legacyAdds.none { it > 8 })
        val fresh = BtrxPodMutePlanner()
        fresh.setPodCap(1L, 0x0110)
        val wide = drainAdds(fresh, (1..33).map { mute(it) }, 12)
        assertEquals((1..32).toList(), wide.distinct())
        assertTrue(wide.none { it == 33 })
    }

    @Test fun aRefusedSeventhAddLearnsSixAndANewPodForgetsIt() {
        val p = BtrxPodMutePlanner()
        p.setPodCap(1L, 0x010F)
        val seven = (1..7).map { mute(it) }
        drainAdds(p, seven, 3)
        var t = 4_000L
        p.onSteer(t, mutedFlag = true, freshSrcIds = setOf(7))
        val resend = p.onSteer(t + 100, mutedFlag = true, freshSrcIds = setOf(7))
        assertTrue(resend.frames.any { it.op == P.MUTE_ADD && it.srcId == 7 })
        t = 7_200L
        p.onSteer(t, mutedFlag = true, freshSrcIds = setOf(7))
        val refused = p.onSteer(t + 100, mutedFlag = true, freshSrcIds = setOf(7))
        assertTrue(refused.logs.contains("BBMUTE not_taken src=7"))
        assertTrue(refused.logs.contains("BBMUTE limit n=6 learned=1"))
        val eighth = p.push(8_000L, (1..8).map { mute(it) })
        assertTrue(eighth.frames.none { it.op == P.MUTE_ADD && it.srcId == 8 })
        assertTrue(eighth.frames.none { it.op == P.MUTE_ADD && it.srcId == 7 })
        p.setPodCap(2L, 0x010F)
        val again = drainAdds(p, (1..7).map { mute(it) }, 4)
        assertTrue(again.contains(7))
    }

    @Test fun excludeFlagsNameDjiOwnAndAnUnknownBit() {
        assertEquals("dji-own", P.excludeFlagNames(0x10))
        assertEquals("dji,dji-own", P.excludeFlagNames(0x18))
        assertEquals("own-board,other-board,desk-pod,dji,dji-own", P.excludeFlagNames(0x1F))
        assertEquals("0x20", P.excludeFlagNames(0x20))
        assertEquals("dji-own,0x20", P.excludeFlagNames(0x30))
        val health = ByteArray(44).also {
            it[4] = 0x07; it[5] = 0x01; it[6] = P.ROLE_STARBOARD.toByte(); it[43] = 0x10
        }
        assertTrue(BtrxFrameLog.describe(P.HEALTH, health).contains("exclude_flags=dji-own"))
        assertTrue(BtrxDeskPodText.excludeText(0x10).contains("an own aircraft"))
    }

    @Test fun djiRuleSendsOp3OnceAndARefusalFallsBackThenRetries() {
        val t = BtrxOwnIgnore()
        val view = BtrxOwnIgnore.View(7, "DJI UAV-16148C", rule = true, named = true, heard = true, blocked = false)
        assertTrue(t.note(0L, listOf(view), true, podLearnedOwn = false, listFull = false).ignore.isEmpty())
        assertTrue(t.note(1_000L, listOf(view), true, false, false).ignore.isEmpty())
        val sent = t.note(3_000L, listOf(view), true, false, false)
        assertEquals(1, sent.ignore.size)
        assertEquals(false, sent.ignore.single().retry)
        assertTrue(sent.muteSrc.isEmpty())
        assertTrue(t.note(4_000L, listOf(view), true, false, false).ignore.isEmpty())
        val refused = t.onAck(3_000L, 7, ok = 0, listFull = false)
        assertEquals(setOf(7), refused.muteSrc)
        assertEquals(BtrxOwnIgnore.line(7, "DJI UAV-16148C", "refused"), refused.logs.single())
        val held = t.note(3_000L, listOf(view), true, false, false)
        assertEquals(setOf(7), held.muteSrc)
        assertTrue(held.ignore.isEmpty())
        val retry = t.note(33_000L, listOf(view), true, false, false)
        assertEquals(true, retry.ignore.single().retry)
        assertEquals(7, retry.ignore.single().srcId)
        val full = BtrxOwnIgnore()
        full.note(0L, listOf(view), true, false, false)
        full.note(1_000L, listOf(view), true, false, false)
        full.note(3_000L, listOf(view), true, false, false)
        val stay = full.onAck(3_000L, 7, ok = 0, listFull = true)
        assertEquals(setOf(7), stay.muteSrc)
        assertTrue(full.note(60_000L, listOf(view), true, false, false).ignore.isEmpty())
    }

    @Test fun podLearnedOwnAndNotMineSendNothingAndUndoUsesTheSavedId() {
        val learned = BtrxOwnIgnore()
        val view = BtrxOwnIgnore.View(7, "DJI UAV-16148C", true, true, true, blocked = false)
        repeat(3) { i ->
            val step = learned.note(i * 2_000L, listOf(view), true, podLearnedOwn = true, listFull = false)
            assertTrue(step.ignore.isEmpty())
            assertTrue(step.muteSrc.isEmpty())
        }
        val blocked = BtrxOwnIgnore()
        val notMine = view.copy(rule = false, blocked = true)
        val nothing = blocked.note(5_000L, listOf(notMine), true, false, false)
        assertTrue(nothing.ignore.isEmpty())
        assertTrue(nothing.muteSrc.isEmpty())
        val saved = BtrxOwnIgnore()
        saved.note(0L, listOf(view), true, false, false)
        saved.note(1_000L, listOf(view), true, false, false)
        saved.note(3_000L, listOf(view), true, false, false)
        assertEquals(BtrxOwnIgnore.line(7, "DJI UAV-16148C", "ok"), saved.onAck(3_000L, 7, ok = 1, listFull = false).logs.single())
        assertEquals(7, saved.undo(7))
        assertNull(saved.undo(7))
    }

    @Test fun notMineIsNotAnOwnMute() {
        val src = BtrxBearingSource(
            index = 0, key = 1L, shortId = "DJI", provisional = false, devClass = 0, rgb = 0, flags = 0,
            firstHeardUs = 0L, lastHeardUs = 0L, reportsIn = 2, reportsUsed = 2, reportsInWindow = 2,
            peakAlpha = 1f, estimate = null, latestRay = null, srcId = 7, shortLabel = "DJI UAV-16148C",
            lastRssiDbm = -35, maxRssiDbm = -35,
        )
        val rows = BtrxPodMuteSync.classify(
            listOf(src), 0L, BtrxOwnAnswers(), emptySet(), emptySet(), emptySet(),
            djiTelemetry = true, blocked = BtrxOwnAnswers().plus(1L, 7),
        )
        assertTrue(rows.single().ownBlocked)
        assertEquals(false, rows.single().namedOwn)
        assertNull(rows.single().prio)
    }

    @Test fun modelSendsOp3ThenOp4WithTheSavedId() {
        val fx = ModelFixture()
        fx.readySaved(0x0111)
        fx.ownAt(0L); fx.ownAt(1_000L)
        val sent = fx.ownAt(3_000L)
        val ignores = fx.mutes().filter { it.op == P.MUTE_IGNORE }
        assertEquals(listOf(7), ignores.map { it.srcId })
        assertTrue(fx.mutes().none { it.op == P.MUTE_ADD })
        assertTrue(sent.logs.contains(BtrxOwnIgnore.line(7, "DJI UAV-16148C", "sent")) ||
            fx.logs.any { it == BtrxOwnIgnore.line(7, "DJI UAV-16148C", "sent") })
        fx.ack(7, ok = 1)
        fx.clear()
        fx.model.undoAutoOwnSaved(7)
        assertEquals(P.MUTE_UNIGNORE to 7, fx.mutes().single().let { it.op to it.srcId })
    }

    @Test fun modelRefusalMutesThenRetriesOp3() {
        val fx = ModelFixture()
        fx.readySaved(0x0111)
        fx.ownAt(0L); fx.ownAt(1_000L); fx.ownAt(3_000L)
        fx.ack(7, ok = 0)
        assertTrue(fx.logs.any { it == BtrxOwnIgnore.line(7, "DJI UAV-16148C", "refused") })
        fx.clear()
        fx.ownAt(3_000L)
        assertTrue(fx.mutes().any { it.op == P.MUTE_ADD && it.srcId == 7 })
        assertTrue(fx.mutes().none { it.op == P.MUTE_IGNORE })
        fx.clear()
        fx.ownAt(33_000L)
        assertTrue(fx.mutes().any { it.op == P.MUTE_IGNORE && it.srcId == 7 })
        assertTrue(fx.logs.any { it == BtrxOwnIgnore.line(7, "DJI UAV-16148C", "retry") })
    }

    @Test fun modelBit10SendsNothing() {
        val fx = ModelFixture()
        fx.readySaved(0x0111, exclude = 0x10)
        assertTrue(fx.model.snapshot().podLearnedOwnAircraft)
        fx.ownAt(0L); fx.ownAt(1_000L); fx.ownAt(3_000L)
        assertTrue(fx.mutes().isEmpty())
    }

    @Test fun detect2OnlyEllipseShrinksAndSteerIsTighter() {
        val steer = (0..2).map { i -> rayAt(i * 20.0, 80.0, i * 1_000L, detect2 = false, sigma = BtrxRc35.STEER_RAY_SIGMA_DEG) }
        val smear = steer.flatMap { r ->
            listOf(r.copy(sigmaDeg = 25.0, detect2 = true), r.copy(tMs = r.tMs + 10, sigmaDeg = 25.0, detect2 = true))
        }
        val steerFit = BtrxRc35.provisionalEllipse(steer, 2_000L, focused = false, rgb = 1, lines = emptyList())
        val d2Fit = BtrxRc35.provisionalEllipse(smear, 2_010L, focused = false, rgb = 1, lines = emptyList())
        assertNotNull(steerFit)
        assertNotNull(d2Fit)
        assertTrue(d2Fit!!.majorM > steerFit!!.majorM)
        assertNull(BtrxRc35.provisionalEllipse((0 until 5).map { i ->
            rayAt(i * 8.0, 80.0, i.toLong(), detect2 = true, sigma = 25.0)
        }, 4L, false, 0, emptyList()))
        val narrow = (0 until 6).map { i -> rayAt((i % 3) * 20.0, 80.0, i * 1_000L, detect2 = true, sigma = 25.0) }
        val first = BtrxRc35.provisionalEllipse(narrow, 5_000L, false, 1, emptyList())
        val around = narrow + (0 until 6).map { i -> rayAt(i * 30.0, 120.0, 20_000L + i, detect2 = true, sigma = 25.0) }
        val second = BtrxRc35.provisionalEllipse(around, 21_000L, false, 1, emptyList())
        assertNotNull(first)
        assertNotNull(second)
        assertTrue(second!!.majorM < first!!.majorM)
        BtrxRc35.EllipseBook.clear()
        BtrxRc35.EllipseBook.add(4, narrow[0].lat, narrow[0].lon, narrow[0].bearingDeg, 1L, 25.0, detect2 = true)
        val line = BtrxRc35.EllipseBook.bell(4, 1, 30.0, 100.0, 40.0, "prov", 0L, 39.153069, -121.131366)
        assertNotNull(line)
        assertTrue(line!!.endsWith(" d2=1 ctr=39.153069 -121.131366"))
    }

    @Test fun detect2GatesDropTheRecord() {
        val rays = BtrxDetect2Rays()
        val arrival = 10_000_000L
        val age = 100
        val sample = arrival - BtrxDetect2Rays.DETECT2_FALLBACK_LATENCY_MS * 1_000L - age * 1_000L
        rays.notePose(sample - 200_000L, 39.15, -121.13, 90.0)
        val ok = rays.observe(true, BtrxDetect2Rays.ATT_IMU_OK, 0, arrival, age, 10, -40, -40, 4, 4, 5_000L, 9, false)
        assertNotNull(ok)
        assertTrue(ok!!.sigmaDeg >= BtrxRc35.DETECT2_SIGMA_MIN_DEG)
        val centreDelta = angleDelta(ok.bearingDeg, 90.0)
        assertTrue("centre ${ok.bearingDeg}", centreDelta < 45.0)
        assertNull(rays.observe(true, BtrxDetect2Rays.ATT_IMU_OK, 0, arrival, age, 10, -40, -40, 4, 4, 5_000L, 9, false))
        assertNull(base(rays, arrival, age, scan = false))
        assertNull(base(rays, arrival, age, flags = BtrxDetect2Rays.ATT_GATED or BtrxDetect2Rays.ATT_IMU_OK, window = 2))
        assertNull(base(rays, arrival, age, flags = BtrxDetect2Rays.ATT_IMU_MISSING, window = 3))
        assertNull(base(rays, arrival, age, flags = 0, window = 4))
        assertNull(base(rays, arrival, age, hitsStbd = 1, window = 5))
        assertNotNull(base(rays, arrival, age, rollX2 = 100, window = 6))
        assertNull(base(rays, arrival, age, excluded = true, window = 7))
        val swing = BtrxDetect2Rays()
        swing.notePose(sample - 300_000L, 39.15, -121.13, 0.0)
        swing.notePose(sample - 100_000L, 39.15, -121.13, 20.0)
        assertNull(base(swing, arrival, age, window = 8))
        val bare = BtrxDetect2Rays()
        assertNull(base(bare, arrival, age, window = 9))
    }

    @Test fun linkOrderingsAdoptAtTheFirstConfirmedHealth() {
        link("live empty") { fx ->
            fx.model.onConnectBacklogDrained()
            fx.podKeys()
            assertNull(fx.model.snapshot().pairedPod)
            fx.confirmedHealth()
        }
        link("live table") { fx ->
            fx.model.onConnectBacklogDrained()
            fx.podKeys(P.PodKey(fx.pod, 1, 1, 0, 0))
            assertNull(fx.model.snapshot().pairedPod)
            fx.confirmedHealth()
        }
        link("backlog empty") { fx ->
            fx.podKeys(backlog = true)
            fx.model.onConnectBacklogDrained()
            fx.confirmedHealth()
        }
        link("backlog table") { fx ->
            fx.podKeys(P.PodKey(fx.pod, 4, 1, 0, 0), backlog = true)
            fx.model.onConnectBacklogDrained()
            assertNull(fx.model.snapshot().pairedPod)
            fx.confirmedHealth()
        }
        val live = ModelFixture()
        live.model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
        live.podKeys()
        live.model.onConnectBacklogDrained()
        assertTrue(live.logs.none { it == "pairing: POD_KEYS re-request after connect backlog" })
        live.confirmedHealth()
        assertEquals(live.pod, live.model.snapshot().pairedPod!!.node)
    }

    private fun link(label: String, body: (ModelFixture) -> Unit) {
        val fx = ModelFixture()
        fx.model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
        body(fx)
        val paired = fx.model.snapshot().pairedPod
        assertNotNull(label, paired)
        assertEquals(label, fx.pod, paired!!.node)
        assertEquals(label, fx.podId, paired.podId)
        assertTrue(label, fx.logs.any { it == "pairing: POD_KEYS re-request after connect backlog" })
    }

    private fun mute(srcId: Int) =
        BtrxPodMuteSync.Source(srcId, 0, "s$srcId", 0L, srcId.toLong(), BtrxPodMuteSync.PRIO_USER)

    private fun drainAdds(p: BtrxPodMutePlanner, sources: List<BtrxPodMuteSync.Source>, seconds: Int): List<Int> {
        val ids = ArrayList<Int>()
        for (s in 0..seconds) {
            ids += p.push(s * 1_000L, sources).frames.filter { it.op == P.MUTE_ADD }.map { it.srcId }
        }
        return ids
    }

    private fun rayAt(bearingFromTargetDeg: Double, distM: Double, tMs: Long, detect2: Boolean, sigma: Double): BtrxRc35.RayObs {
        val (lat, lon) = BtrxRc35.destination(39.15, -121.13, bearingFromTargetDeg, distM)
        return BtrxRc35.RayObs(lat, lon, (bearingFromTargetDeg + 180.0) % 360.0, tMs, sigma, detect2)
    }

    private fun angleDelta(a: Double, b: Double): Double {
        var d = kotlin.math.abs(a - b) % 360.0
        if (d > 180.0) d = 360.0 - d
        return d
    }

    private fun base(
        rays: BtrxDetect2Rays,
        arrival: Long,
        age: Int,
        scan: Boolean = true,
        flags: Int = BtrxDetect2Rays.ATT_IMU_OK,
        rollX2: Int = 0,
        hitsStbd: Int = 4,
        excluded: Boolean = false,
        window: Long = 1L,
    ) = rays.observe(scan, flags, rollX2, arrival, age, 10, -40, -42, 4, hitsStbd, window, 9, excluded)

    private class ModelFixture {
        var now = 10_000L
        val logs = mutableListOf<String>()
        val desk = 0x66C842CAL
        val pod = 0x018968BEL
        val podId = 0x45D35AF0L
        private var seq = 0
        private val sender = object : BtrxFrameSender {
            override var isReady = true
            override fun nextSeq() = ++seq
            val sent = mutableListOf<Pair<Long, ByteArray>>()
            override fun sendFrame(to: Long, frame: ByteArray, channel: Int) { sent += to to frame }
        }
        val model = BtrxDeskPodModel(
            object : BtrxClient.Logger {
                override fun info(message: String) { logs += message }
                override fun warn(message: String) { logs += "W $message" }
                override fun debug(message: String) { logs += message }
            },
            clock = { now },
        )

        init {
            model.attach(sender)
            model.onConfigured(desk)
        }

        fun readySaved(build: Int, exclude: Int = 0) {
            model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, podId, 0L, 0L))
            model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
            val p = ByteArray(44).also {
                P.putU32(it, 0, 500); it[4] = build.toByte(); it[5] = (build shr 8).toByte()
                it[6] = P.ROLE_STARBOARD.toByte(); it[8] = 1; it[43] = exclude.toByte()
            }
            model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++seq, podId = podId, payload = p)), meta(pod))
            clear()
        }

        fun ownAt(t: Long): BtrxPodMuteSync.Step {
            now = t
            val before = sender.sent.size
            model.notePodMuteSources(listOf(
                BtrxPodMuteSync.Source(7, 0, "DJI UAV-16148C", 0L, 0L, BtrxPodMuteSync.PRIO_OWN, rssiDbm = -35, namedOwn = true),
            ))
            return BtrxPodMuteSync.Step(emptyList(), logs.drop(before), emptyList())
        }

        fun ack(src: Int, ok: Int) {
            val payload = byteArrayOf(1, P.FILTER_OP_ADD.toByte(), ok.toByte(), 0x34, 0x12, 1, src.toByte(), (src shr 8).toByte())
            model.onFrame(P.decodeFrame(P.encodeFrame(P.FILTER_ACK, seq = ++seq, podId = podId, payload = payload)), meta(pod))
        }

        fun mutes() = sender.sent.map { P.decodeFrame(it.second) }.filter { it.type == P.STEER_MUTE }.map { P.parseSteerMute(it.payload) }

        fun clear() {
            sender.sent.clear()
        }

        fun podKeys(vararg pods: P.PodKey, backlog: Boolean = false) {
            val payload = ByteArray(12 + 11 * pods.size)
            payload[0] = 1; payload[2] = 6; payload[11] = pods.size.toByte()
            pods.forEachIndexed { i, e ->
                val o = 12 + 11 * i
                P.putU32(payload, o, e.node)
                payload[o + 4] = e.ch.toByte()
                P.putU32(payload, o + 5, e.keyId)
                payload[o + 9] = e.pendCh.toByte()
                payload[o + 10] = e.state.toByte()
            }
            model.onFrame(P.decodeFrame(P.encodeFrame(P.POD_KEYS, seq = ++seq, podId = desk, payload = payload)), meta(desk, backlog))
        }

        fun confirmedHealth() {
            val payload = ByteArray(30)
            payload[8] = 1
            model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++seq, podId = podId, payload = payload)), meta(pod))
        }

        private fun meta(from: Long, backlog: Boolean = false) =
            BtrxClient.RadioMeta(from, if (from == desk) desk else 0xFFFFFFFFL, -40, 8f, now, backlog)
    }
}
