package org.ncssar.rid2caltopo.btrx

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.PairStep
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodText.StepStatus
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

class BtrxDeskPodModelTest {
    private var now = 100_000L
    private val logs = mutableListOf<String>()
    private val logger = object : BtrxClient.Logger {
        override fun info(message: String) { logs += message }
        override fun warn(message: String) { logs += "W $message" }
    }
    private val paired = mutableListOf<BtrxDeskPodModel.PairedPod>()
    private val savedLists = mutableListOf<List<Int>>()
    private var unpaired = 0
    private val model = BtrxDeskPodModel(
        logger, clock = { now }, onPaired = { paired += it }, onSavedIgnores = { savedLists += it }, onUnpaired = { unpaired++ },
    )

    private class FakeSender : BtrxFrameSender {
        override var isReady = true
        var seq = 0
        val sent = mutableListOf<Pair<Long, ByteArray>>()
        val sentChannel = mutableListOf<Int>()
        override fun nextSeq() = ++seq
        override fun sendFrame(to: Long, frame: ByteArray, channel: Int) {
            sent += to to frame
            sentChannel += channel
        }
    }

    private val sender = FakeSender()
    private val desk = 0x66C842CAL
    private val pod = 0x018968BEL
    private var deskSeq = 0
    private var podSeq = 0

    init {
        model.attach(sender)
        model.onConfigured(desk)
        sender.sent.clear()
        sender.sentChannel.clear()
    }

    private fun meta(from: Long, backlog: Boolean = false) = BtrxClient.RadioMeta(from, if (from == desk) desk else 0xFFFFFFFFL, -45, 9.5f, now, backlog)

    private fun deskPair(open: Int, seconds: Int = 60, backlog: Boolean = false, seq: Int = ++deskSeq, source: Int = 1) =
        model.onFrame(P.decodeFrame(P.encodeFrame(P.DESK_PAIR, seq = seq, payload = byteArrayOf(open.toByte(), source.toByte(), seconds.toByte(), (seconds shr 8).toByte()))), meta(desk, backlog))

    private fun pairReq(nonce: String = "570b73e9475dfe3f", from: Long = pod, backlog: Boolean = false, imuOk: Int = 1, devB: Long = 0x351C2971L) {
        val p = ByteArray(27)
        P.putU32(p, 4, 0x4C8C125BL); P.putU32(p, 8, devB)
        p[12] = 0; p[13] = 1; p[14] = 0; p[15] = 1
        p[16] = imuOk.toByte(); p[17] = 2; p[18] = if (devB == 0L) 0 else 1
        P.fromHex(nonce).copyInto(p, 19)
        model.onFrame(P.decodeFrame(P.encodeFrame(P.PAIR_REQ, seq = ++podSeq, payload = p)), meta(from, backlog))
    }

    private fun pairAck(a: Int = 1, b: Int = 1, backlog: Boolean = false, from: Long = pod) =
        model.onFrame(P.decodeFrame(P.encodeFrame(P.PAIR_ACK, seq = ++podSeq, flags = P.F_IS_ACK, payload = byteArrayOf(a.toByte(), b.toByte(), 0, 0))), meta(from, backlog))

    private fun keyAck(status: Int = P.KEY_ACK_INSTALLED, keyId: Long = 0xA1B2C3D4L, channel: Int = 1, from: Long = pod, podId: Long = 0L, backlog: Boolean = false) {
        val p = ByteArray(P.KEY_ACK_LEN)
        p[0] = status.toByte()
        P.putU32(p, 1, keyId)
        p[5] = channel.toByte()
        val seq = if (from == desk) ++deskSeq else ++podSeq
        model.onFrame(P.decodeFrame(P.encodeFrame(P.KEY_ACK, seq = seq, podId = podId, payload = p)), meta(from, backlog))
    }

    private fun advance(ms: Long) { now += ms; model.tick() }
    private val step get() = model.snapshot().pairing.step

    // ---- the desk window ----

    @Test
    fun backlogOpenInsideItsWindowCounts() {
        // Ken tapped while the link was still being made: the open frame arrives in the backlog.
        deskPair(1, backlog = true)
        advance(5_000)
        model.startPairing()
        assertEquals(PairStep.WAIT_NOD, step)
        assertEquals(55, model.snapshot().pairing.windowSecondsLeft)
        assertTrue(model.snapshot().windowFromBacklog)
    }

    @Test
    fun backlogOpenFollowedByBacklogCloseIsClosed() {
        deskPair(1, backlog = true)
        deskPair(0, backlog = true)
        model.startPairing()
        assertEquals(PairStep.OPEN_WINDOW, step)
        assertFalse(model.snapshot().windowOpen)
    }

    @Test
    fun expiredWindowIsClosed() {
        deskPair(1, seconds = 60)
        advance(60_000)
        assertFalse(model.snapshot().windowOpen)
        model.startPairing()
        assertEquals(PairStep.OPEN_WINDOW, step)
    }

    @Test
    fun repeatOfTheSameOpenFrameDoesNotExtendTheWindow() {
        deskPair(1, seq = 40)
        advance(30_000)
        deskPair(1, seq = 40)
        assertEquals(30, model.snapshot().windowSecondsLeft)
        deskPair(1, seq = 41) // a new tap does restart it
        assertEquals(60, model.snapshot().windowSecondsLeft)
    }

    @Test
    fun secondsZeroMeansSixty() {
        val w = BtrxDeskWindow()
        w.onDeskPair(1, P.DeskPair(1, 1, 0), 0, false)
        assertEquals(60, w.secondsLeft(0))
        assertTrue(w.isOpen(59_999))
        assertFalse(w.isOpen(60_000))
        assertEquals(BtrxDeskWindow.CloseReason.EXPIRED, w.lastClose)
    }

    @Test
    fun unexpectedWindowSecondsAreHonoured() {
        // 0x010F: the Desk Pod may send a length other than 60, and may send a second
        // DESK_PAIR that extends the remaining time after it hears a PAIR_REQ.
        model.startPairing()
        deskPair(1, seconds = 90)
        assertEquals(PairStep.WAIT_NOD, step)
        advance(65_000)
        assertEquals(PairStep.WAIT_NOD, step)
        assertEquals(25, model.snapshot().pairing.windowSecondsLeft)
        advance(25_000)
        assertEquals(PairStep.FAILED, step)
        assertEquals(PairStep.WAIT_NOD, model.snapshot().pairing.failedAt)
    }

    @Test
    fun aSecondDeskPairExtendsTheWaitNodWindow() {
        model.startPairing()
        deskPair(1, seconds = 60, seq = 10)
        advance(50_000)
        assertEquals(PairStep.WAIT_NOD, step)
        deskPair(1, seconds = 30, seq = 11)   // Desk Pod keeps at least 30 s after PAIR_REQ
        assertEquals(30, model.snapshot().windowSecondsLeft)
        advance(20_000)
        assertEquals(PairStep.WAIT_NOD, step) // past the original 60 s
        advance(10_000)
        assertEquals(PairStep.FAILED, step)
        assertEquals(PairStep.WAIT_NOD, model.snapshot().pairing.failedAt)
    }

    // ---- the pairing flow ----

    @Test
    fun fullPairingFlowSendsPairConfirmWithANonZeroPodId() {
        model.startPairing()
        assertEquals(PairStep.OPEN_WINDOW, step)
        assertEquals(BtrxDeskPodModel.OPENING_WINDOW, model.snapshot().pairing.message)
        val open = sender.sent.single()
        assertEquals(desk, open.first)
        assertEquals(P.DESK_PAIR, P.decodeFrame(open.second).type)
        assertEquals(0, P.decodeFrame(open.second).payload.size)
        assertTrue(sender.sent.none { P.decodeFrame(it.second).type == P.PAIR_OPEN })
        deskPair(1)
        assertEquals(PairStep.WAIT_NOD, step)
        pairReq()
        val s = model.snapshot().pairing
        assertEquals(PairStep.POD_FOUND, s.step)
        assertEquals(pod, s.candidate!!.node)
        assertEquals(1, sender.sent.size) // only the window-open DESK_PAIR until the operator confirms
        model.confirmPod()
        assertEquals(PairStep.CONFIRMING, step)
        val (to, frame) = sender.sent.last()
        assertEquals(pod, to)
        val f = P.decodeFrame(frame)
        assertEquals(P.PAIR_CONFIRM, f.type)
        assertEquals(0x45D35AF0L, f.podId)
        assertEquals("45d35af0", "%08x".format(P.u32(f.payload, 0)))
        assertEquals("570b73e9475dfe3f", P.hex(f.payload.copyOfRange(4, 12)))
        assertEquals(1, f.payload[14].toInt()) // confirm
        assertEquals(0, f.payload[15].toInt()) // channel 0
        assertEquals(0, f.payload[16].toInt()) // no key
        pairAck(1, 1)
        keyAck()
        val done = model.snapshot()
        assertEquals(PairStep.PAIRED, done.pairing.step)
        assertEquals("Drone Pod paired.", done.pairing.message)
        assertEquals(BtrxDeskPodModel.PairedPod(pod, 0x45D35AF0L, 0x4C8C125BL, 0x351C2971L), done.pairedPod)
        assertEquals(1, paired.size)
        assertTrue(BtrxDeskPodText.steps(done.pairing).all { it.status == StepStatus.DONE })
    }

    @Test
    fun portBoardMissingIsShownAfterPairing() {
        model.startPairing(); deskPair(1); pairReq(devB = 0)
        assertTrue(model.snapshot().pairing.candidate!!.warnings.any { it.contains("port board") })
        model.confirmPod(); pairAck(1, 0); keyAck()
        assertEquals(BtrxDeskPodText.PAIRED_PORT_QUIET, model.snapshot().pairing.message)
    }

    @Test
    fun pairReqWithoutAnOpenWindowIsIgnored() {
        pairReq()
        model.startPairing()
        pairReq()
        assertEquals(PairStep.OPEN_WINDOW, step)
        assertTrue(logs.any { it.contains("no Desk Pod window open") })
    }

    @Test
    fun backlogPairReqIsNeverActedOn() {
        model.startPairing(); deskPair(1)
        pairReq(backlog = true)
        assertEquals(PairStep.WAIT_NOD, step)
        pairReq()
        assertEquals(PairStep.POD_FOUND, step)
    }

    @Test
    fun deskPairCloseEndsTheNodWaitWithAFailure() {
        model.startPairing(); deskPair(1)
        deskPair(0)
        val p = model.snapshot().pairing
        assertEquals(PairStep.FAILED, p.step)
        assertEquals(PairStep.WAIT_NOD, p.failedAt)
        assertEquals(BtrxDeskPodModel.WINDOW_CLOSED_EARLY, p.message)
        val steps = BtrxDeskPodText.steps(p)
        assertEquals(listOf(StepStatus.DONE, StepStatus.FAILED, StepStatus.PENDING, StepStatus.PENDING, StepStatus.PENDING), steps.map { it.status })
    }

    @Test
    fun deskWindowEndingDoesNotFailWhileThePodKeepsAsking() {
        // The pod's own window decides; the Desk Pod's is advisory once a pod has asked.
        model.startPairing(); deskPair(1, seconds = 10); pairReq()
        repeat(6) { advance(2_000); pairReq() }
        deskPair(0)
        assertEquals(PairStep.POD_FOUND, step)
        assertFalse(model.snapshot().pairing.podStale)
        model.confirmPod()
        assertEquals(PairStep.CONFIRMING, step)
        assertEquals(1, sender.sent.count { P.decodeFrame(it.second).type == P.PAIR_CONFIRM })
    }

    @Test
    fun podThatStopsAskingIsMarkedStaleAndNotConfirmed() {
        model.startPairing(); deskPair(1); pairReq()
        advance(6_000) // three missed 2 s repeats are not stale yet (threshold 7 s)
        assertFalse(model.snapshot().pairing.podStale)
        advance(BtrxDeskPodModel.POD_REQUEST_STALE_MS - 6_000 + 1_000)
        var p = model.snapshot().pairing
        assertEquals(PairStep.POD_FOUND, p.step)
        assertTrue(p.podStale)
        assertEquals(BtrxDeskPodModel.STALE_MESSAGE, p.message)
        assertTrue(BtrxDeskPodText.steps(p)[2].detail.endsWith(BtrxDeskPodText.POD_STALE_HINT))
        model.confirmPod()
        assertTrue(sender.sent.none { P.decodeFrame(it.second).type == P.PAIR_CONFIRM }) // no 30 s wait for a PAIR_ACK that cannot come
        assertEquals(PairStep.POD_FOUND, step)
        // Another nod: a fresh PAIR_REQ with a new nonce.
        pairReq(nonce = "0102030405060708")
        p = model.snapshot().pairing
        assertFalse(p.podStale)
        model.confirmPod()
        val confirm = sender.sent.map { P.decodeFrame(it.second) }.single { it.type == P.PAIR_CONFIRM }
        assertEquals("0102030405060708", P.hex(confirm.payload.copyOfRange(4, 12)))
    }

    @Test
    fun confirmRightAfterTheRequestsStopIsRefusedBeforeTheTick() {
        model.startPairing(); deskPair(1); pairReq()
        now += BtrxDeskPodModel.POD_REQUEST_STALE_MS + 1 // no tick yet
        model.confirmPod()
        assertTrue(sender.sent.none { P.decodeFrame(it.second).type == P.PAIR_CONFIRM })
        assertTrue(model.snapshot().pairing.podStale)
    }

    @Test
    fun onlyANewDeskPodTapLetsAnotherPodReplaceAStaleCandidate() {
        model.startPairing(); deskPair(1); pairReq()
        advance(BtrxDeskPodModel.POD_REQUEST_STALE_MS + 1_000)
        pairReq(from = 0x11112222L)
        var p = model.snapshot().pairing
        assertEquals(pod, p.candidate!!.node) // a different pod cannot revive it
        assertTrue(p.podStale)
        deskPair(1, backlog = true, seq = 90) // not a live tap
        assertEquals(PairStep.POD_FOUND, step)
        deskPair(1) // a new live tap: back to the nod
        p = model.snapshot().pairing
        assertEquals(PairStep.WAIT_NOD, p.step)
        assertNull(p.candidate)
        pairReq(from = 0x11112222L)
        p = model.snapshot().pairing
        assertEquals(PairStep.POD_FOUND, p.step)
        assertEquals(0x11112222L, p.candidate!!.node)
        assertFalse(p.podStale)
    }

    @Test
    fun staleCandidateEndsTheFlowOnceTheDeskWindowHasClosed() {
        model.startPairing(); deskPair(1, seconds = 10); pairReq()
        advance(8_000)
        assertTrue(model.snapshot().pairing.podStale)
        assertEquals(PairStep.POD_FOUND, step) // window still open: another nod can revive it
        advance(3_000)
        val p = model.snapshot().pairing
        assertEquals(PairStep.FAILED, p.step)
        assertEquals(PairStep.POD_FOUND, p.failedAt)
        assertEquals(BtrxDeskPodModel.STALE_ENDED_MESSAGE, p.message)
        assertTrue(p.message.contains("Tap Pair drone pod and nod the drone pod twice again"))
    }

    @Test
    fun staleCandidateEndsTheFlowTwoMinutesAfterItWasFound() {
        model.startPairing(); deskPair(1); pairReq()
        // The pod keeps asking and the Desk Pod window is renewed by new taps.
        var t = 0L
        while (t < 116_000) {
            advance(2_000); t += 2_000
            pairReq()
            if (t % 50_000 == 0L) deskPair(1)
        }
        assertEquals(PairStep.POD_FOUND, step)
        deskPair(1) // window open well past the stale point
        advance(BtrxDeskPodModel.POD_REQUEST_STALE_MS + 1_000)
        assertTrue(model.snapshot().windowOpen)
        val p = model.snapshot().pairing
        assertEquals(PairStep.FAILED, p.step)
        assertEquals(BtrxDeskPodModel.STALE_ENDED_MESSAGE, p.message)
    }

    @Test
    fun repeatedPairReqIsAnsweredAgainUpToEightTimes() {
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod()
        repeat(10) { pairReq() }
        assertEquals(BtrxDeskPodModel.MAX_CONFIRM_TRIES, sender.sent.count { P.decodeFrame(it.second).type == P.PAIR_CONFIRM })
        pairReq(nonce = "0102030405060708") // a different request is not answered
        assertEquals(BtrxDeskPodModel.MAX_CONFIRM_TRIES, sender.sent.count { P.decodeFrame(it.second).type == P.PAIR_CONFIRM })
    }

    @Test
    fun noPairAckTimesOut() {
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod()
        advance(BtrxDeskPodModel.ACK_TIMEOUT_MS)
        assertEquals(PairStep.FAILED, step)
        assertEquals(PairStep.CONFIRMING, model.snapshot().pairing.failedAt)
        assertEquals(
            "No PAIR_ACK from the Drone Pod within ${BtrxDeskPodModel.ACK_TIMEOUT_MS / 1000} s. Try Pair drone pod again.",
            model.snapshot().pairing.message,
        )
    }

    @Test
    fun aOkZeroIsAFailure() {
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod()
        pairAck(0, 0)
        assertEquals(PairStep.FAILED, step)
        assertNull(model.snapshot().pairedPod)
        assertEquals(
            "The Drone Pod did not take the pairing (a_ok=0). flags=none",
            BtrxDeskPodText.steps(model.snapshot().pairing)[3].detail,
        )
    }

    @Test
    fun windowOpenTimesOut() {
        model.startPairing()
        advance(BtrxDeskPodModel.WINDOW_OPEN_WAIT_MS)
        assertEquals(PairStep.FAILED, step)
        assertEquals(PairStep.OPEN_WINDOW, model.snapshot().pairing.failedAt)
        assertEquals(BtrxDeskPodModel.WINDOW_NOT_OPEN, model.snapshot().pairing.message)
    }

    @Test
    fun pairingUserTextDoesNotTellTheOperatorToPressTheButton() {
        val samples = listOf(
            BtrxDeskPodModel.STALE_ENDED_MESSAGE,
            BtrxDeskPodModel.STALE_MESSAGE,
            BtrxDeskPodModel.WINDOW_NOT_OPEN,
            BtrxDeskPodModel.WINDOW_CLOSED_EARLY,
            BtrxDeskPodModel.OPENING_WINDOW,
            BtrxDeskPodModel.REPAIR_OPENING,
            "No PAIR_ACK from the Drone Pod within ${BtrxDeskPodModel.ACK_TIMEOUT_MS / 1000} s. Try Pair drone pod again.",
        )
        val shown = samples + listOf(
            BtrxDeskPodModel.Pairing(step = PairStep.OPEN_WINDOW, message = BtrxDeskPodModel.OPENING_WINDOW),
            BtrxDeskPodModel.Pairing(step = PairStep.OPEN_WINDOW, repair = true, message = BtrxDeskPodModel.REPAIR_OPENING),
            BtrxDeskPodModel.Pairing(step = PairStep.FAILED, failedAt = PairStep.OPEN_WINDOW, message = BtrxDeskPodModel.WINDOW_NOT_OPEN),
            BtrxDeskPodModel.Pairing(step = PairStep.FAILED, failedAt = PairStep.WAIT_NOD, message = BtrxDeskPodModel.WINDOW_CLOSED_EARLY),
            BtrxDeskPodModel.Pairing(step = PairStep.FAILED, failedAt = PairStep.POD_FOUND, message = BtrxDeskPodModel.STALE_ENDED_MESSAGE),
            BtrxDeskPodModel.Pairing(step = PairStep.FAILED, failedAt = PairStep.CONFIRMING,
                message = "No PAIR_ACK from the Drone Pod within ${BtrxDeskPodModel.ACK_TIMEOUT_MS / 1000} s. Try Pair drone pod again."),
        ).flatMap { p ->
            val pairing = p as? BtrxDeskPodModel.Pairing ?: return@flatMap emptyList()
            listOf(pairing.message) + BtrxDeskPodText.steps(pairing).flatMap { listOf(it.title, it.detail) }
        }
        val blob = (samples + shown).joinToString("\n")
        assertFalse(blob, blob.contains("button", ignoreCase = true))
        assertEquals("Desk Pod opens its pairing window", BtrxDeskPodText.steps(
            BtrxDeskPodModel.Pairing(step = PairStep.OPEN_WINDOW, message = BtrxDeskPodModel.OPENING_WINDOW),
        )[0].title)
        assertEquals("Asked over the link.", BtrxDeskPodText.steps(
            BtrxDeskPodModel.Pairing(step = PairStep.OPEN_WINDOW),
        )[0].detail)
    }

    @Test
    fun cancelEndsTheFlowAndSendsNothing() {
        model.startPairing(); deskPair(1); pairReq()
        val sent = sender.sent.size
        model.cancelPairing()
        assertEquals(PairStep.CANCELLED, step)
        model.confirmPod()
        assertEquals(sent, sender.sent.size) // cancel sends nothing
        assertTrue(sender.sent.none { P.decodeFrame(it.second).type == P.PAIR_CONFIRM })
        model.clearPairingResult()
        assertEquals(PairStep.IDLE, step)
    }

    @Test
    fun anotherPodAskingDuringConfirmationIsIgnored() {
        model.startPairing(); deskPair(1); pairReq()
        pairReq(from = 0x11112222L)
        assertEquals(pod, model.snapshot().pairing.candidate!!.node)
    }

    @Test
    fun linkLossFailsAPairingInProgress() {
        model.startPairing(); deskPair(1)
        model.detach(sender, "disconnected")
        assertEquals(PairStep.FAILED, step)
        assertTrue(model.snapshot().pairing.message.contains("link to the Desk Pod was lost"))
    }

    @Test
    fun pairingNeedsAReadyLink() {
        sender.isReady = false
        model.startPairing()
        assertEquals(PairStep.FAILED, step)
    }

    @Test
    fun newTapWhileWaitingForTheNodRestartsTheCountdown() {
        model.startPairing(); deskPair(1)
        advance(40_000)
        deskPair(1)
        assertEquals(60, model.snapshot().pairing.windowSecondsLeft)
        assertEquals(PairStep.WAIT_NOD, step)
    }

    // ---- link health ----

    @Test
    fun healthAndDetectRateComeFromLiveFrames() {
        val health = P.decodeFrame(P.fromHex(BtrxProtocolTest.EXAMPLES.getValue("HEALTH")))
        val detect = P.decodeFrame(P.fromHex(BtrxProtocolTest.EXAMPLES.getValue("DETECT")))
        model.onFrame(detect, meta(pod, backlog = true))
        repeat(5) { now += 3_000; model.onFrame(detect, meta(pod)) }
        model.onFrame(health, meta(pod))
        var s = model.snapshot()
        assertEquals(5, s.detectsLastMinute)
        assertEquals(1, s.backlogCounts["DETECT"])
        assertEquals(5, s.liveCounts["DETECT"])
        assertEquals(pod, s.dronePodHealth!!.node)
        assertEquals(1, s.dronePodHealth!!.health.confirmed)
        val lines = BtrxDeskPodText.healthLines(s)
        assertTrue(lines.toString(), lines[0].contains("confirmed, listening"))
        assertTrue(lines.toString(), lines.any { it == "Drone Pod hears Desk Pod: RSSI -30 dBm, SNR 12 dB" })
        assertTrue(lines.toString(), lines.any { it == "Desk Pod hears Drone Pod: RSSI -45 dBm, SNR 9.5 dB" })
        now += 61_000
        s = model.snapshot()
        assertEquals(0, s.detectsLastMinute)
    }

    @Test
    fun onlyThePairedPodsHealthIsShownOnceKnown() {
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, 1, 2, 3))
        val health = P.decodeFrame(P.fromHex(BtrxProtocolTest.EXAMPLES.getValue("HEALTH")))
        model.onFrame(health, meta(0x22223333L))
        assertNull(model.snapshot().dronePodHealth)
        assertEquals(1, model.snapshot().otherPodNodes)
        model.onFrame(health, meta(pod))
        assertNotNull(model.snapshot().dronePodHealth)
    }

    @Test
    fun newSessionResetsCountersButKeepsTheWindow() {
        deskPair(1)
        model.onFrame(P.decodeFrame(P.fromHex(BtrxProtocolTest.EXAMPLES.getValue("DETECT"))), meta(pod))
        val next = FakeSender()
        model.attach(next)
        val s = model.snapshot()
        assertTrue(s.liveCounts.isEmpty())
        assertTrue(s.windowOpen)
    }

    private fun role(build: Int) = P.RoleReport(role = P.ROLE_DESK_POD, source = 0, confirmed = 1, flags = 0, buildHash = build,
        devId = 1, peerId = 0, podId = 0, imuWhoami = 0, txPolicy = 0)

    @Test
    fun linkDropLogsTheLastHealthUptimes() {
        model.detach(sender, "first")
        assertTrue(logs.toString(), logs.contains("link drop (first): no Desk Pod HEALTH this session; no Drone Pod HEALTH"))
        model.attach(sender)
        model.onConfigured(desk)
        val h34 = ByteArray(34).also { P.putU32(it, 0, 500); it[6] = 3 }
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, payload = h34)), meta(desk))
        model.onFrame(P.decodeFrame(P.fromHex(BtrxProtocolTest.EXAMPLES.getValue("HEALTH"))), meta(pod))
        val podUptime = model.snapshot().dronePodHealth!!.health.uptimeS
        now += 12_000
        model.detach(sender, "disconnected (status 8)")
        val line = "link drop (disconnected (status 8)): Desk Pod last HEALTH uptime_s=500, 12 s ago; " +
            "Drone Pod last HEALTH uptime_s=$podUptime, 12 s ago"
        assertTrue(logs.toString(), logs.contains(line))
    }

    @Test
    fun deskPodOwnHealthShowsPhoneLostAndIsNotDronePodHealth() {
        model.onLocalRoleReport(role(0x0104))
        var s = model.snapshot()
        assertTrue(s.roleSupported)
        assertEquals("Firmware build: 0x0104 (supported)", BtrxDeskPodText.firmwareLine(s))
        val h34 = ByteArray(34).also { P.putU32(it, 0, 500); it[6] = 3; P.putU32(it, 30, 17L) }
        val frame = P.decodeFrame(P.encodeFrame(P.HEALTH, payload = h34))
        model.onFrame(frame, meta(desk, backlog = true))
        assertEquals(null, model.snapshot().deskPhoneLost) // backlog: not current
        model.onFrame(frame, meta(desk))
        s = model.snapshot()
        assertEquals(17L, s.deskPhoneLost)
        assertEquals(null, s.dronePodHealth)
        assertEquals(0, s.otherPodNodes)
        assertTrue(BtrxDeskPodText.healthLines(s).toString(),
            BtrxDeskPodText.healthLines(s).contains("Desk Pod to app: 17 message(s) dropped since the Desk Pod started (queue full)"))
        // A 30-byte HEALTH (older Desk Pod) adds no line.
        model.onLocalRoleReport(role(0x00FF))
        assertEquals("Firmware build: 0x00ff (older than this app supports; update to 0x0100 or newer)", BtrxDeskPodText.firmwareLine(model.snapshot()))
    }

    @Test
    fun droppedPacketsShowOnTheLiveFramesLineAndRestartWithTheSession() {
        assertEquals("Live frames: none", BtrxDeskPodText.liveFramesLine(model.snapshot()))
        model.onPacketDropped(encrypted = true); model.onPacketDropped(encrypted = true); model.onPacketDropped(encrypted = false)
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, payload = ByteArray(30))), meta(desk))
        val s = model.snapshot()
        assertEquals(2, s.droppedEncrypted); assertEquals(1, s.droppedOtherPort)
        assertEquals("Live frames: HEALTH=1; dropped: encrypted=2 other-port=1", BtrxDeskPodText.liveFramesLine(s))
        model.attach(FakeSender())
        assertEquals("Live frames: none", BtrxDeskPodText.liveFramesLine(model.snapshot()))
    }

    @Test
    fun linkLineShowsReconnectAttemptsAndTheLastFailure() {
        fun line(link: BtrxDeskPodModel.LinkStatus): String { model.setLink(link); return BtrxDeskPodText.linkLine(model.snapshot()) }
        val bt = BtrxDeskPodModel.LinkKind.BLUETOOTH
        assertEquals("Bluetooth: connecting", line(BtrxDeskPodModel.LinkStatus(bt, BtrxDeskPodModel.LinkPhase.CONNECTING)))
        assertEquals("Bluetooth: waiting to retry; reconnecting, attempt 2 (last failure: connection failed (status 8))",
            line(BtrxDeskPodModel.LinkStatus(bt, BtrxDeskPodModel.LinkPhase.RETRY_WAIT, failedAttempts = 1, lastFailure = "connection failed (status 8)")))
        assertEquals("Bluetooth: connecting; reconnecting, attempt 10 (last failure: connection failed (status 147))",
            line(BtrxDeskPodModel.LinkStatus(bt, BtrxDeskPodModel.LinkPhase.CONNECTING, failedAttempts = 9, lastFailure = "connection failed (status 147)")))
        assertEquals("Bluetooth: connected", line(BtrxDeskPodModel.LinkStatus(bt, BtrxDeskPodModel.LinkPhase.READY, failedAttempts = 0)))
        assertEquals("Bluetooth: off", line(BtrxDeskPodModel.LinkStatus(bt, BtrxDeskPodModel.LinkPhase.OFF, failedAttempts = 3, lastFailure = "x")))
        assertEquals("Bluetooth: waiting for you to choose a Desk Pod", line(BtrxDeskPodModel.LinkStatus(bt, BtrxDeskPodModel.LinkPhase.AWAITING_CHOICE)))
        assertEquals("Bluetooth: no Desk Pod chosen", line(BtrxDeskPodModel.LinkStatus(bt, BtrxDeskPodModel.LinkPhase.DECLINED)))
    }

    /**
     * Field, Nov 16 (BT RX Desk Pod serial log): Drone Pod A !018968be sends 40-byte STEER
     * (two extra sources) and 34-byte HEALTH (build 0x0104) through Desk Pod !66c842ca. The whole
     * path (Meshtastic FromRadio -> BtrxClient -> model) must keep them for the paired pod.
     */
    @Test
    fun build0104FramesFromPairedPod018968beReachTheScreenThroughTheClient() {
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, 0x45D35AF0L, 0x4C8C125BL, 0x351C2971L))
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.USB, BtrxDeskPodModel.LinkPhase.READY))
        val out = mutableListOf<ByteArray>()
        val quiet = object : BtrxClient.Logger {
            override fun info(message: String) {}
            override fun warn(message: String) { throw AssertionError("client warned: $message") }
            override fun debug(message: String) {}
        }
        val client = BtrxClient(
            send = { out += it }, log = quiet,
            listener = object : BtrxClient.Listener {
                override fun onConfigured(localNode: Long) = model.onConfigured(localNode)
                override fun onLocalRoleReport(report: P.RoleReport) = model.onLocalRoleReport(report)
                override fun onFrame(frame: P.Frame, meta: BtrxClient.RadioMeta) = model.onFrame(frame, meta)
                override fun onPacketDropped(encrypted: Boolean) = model.onPacketDropped(encrypted)
            },
            random = java.util.Random(1), clock = { now },
        )
        client.start()
        val msgs = mutableListOf<ByteArray>()
        MeshtasticSerial.StreamDecoder({ msgs += it }).also { d -> out.forEach { d.feed(it) } }
        val configId = MeshtasticSerial.ProtoReader(msgs.single()).let { r -> r.tag(); r.varint() }
        fun feed(proto: ByteArray) = client.onBytes(MeshtasticSerial.frame(proto))
        feed(MeshtasticSerial.ProtoWriter().bytesField(3, MeshtasticSerial.ProtoWriter().varint(1, desk).bytes()).bytes())
        feed(MeshtasticSerial.ProtoWriter().varint(7, configId).bytes())
        now += BtrxClient.SERIAL_QUIET_GAP_MS
        client.checkQuietGap()

        val steer27 = P.steerPayload(P.Steer(steerSeq = 9, flags = P.STEER_F_TARGET or P.STEER_F_IMU_OK, windowEndMs = 145_298L, ageMs = 61,
            srcId = 1, rssiPort = -37, rssiStbd = -30, peakRssi = -25, hitsPort = 7, hitsStbd = 7, companyId = 0, devClass = 0, addrType = 0,
            macLsbFirst = byteArrayOf(1, 2, 3, 4, 5, 6), rollX2 = 5, pitchX2 = 6))
        val steer40 = steer27 + byteArrayOf(0x12) +
            byteArrayOf(2, 0, (-50).toByte(), (-55).toByte(), 0x33, (1 shl 2).toByte()) +
            byteArrayOf(3, 0, (-70).toByte(), (-128).toByte(), 0x01, (2 shl 2).toByte())
        assertEquals(40, steer40.size)
        val health34 = ByteArray(34).also { P.putU32(it, 0, 300); it[4] = 0x04; it[5] = 0x01; it[6] = 2; it[8] = 1; it[29] = 1; P.putU32(it, 30, 0) }
        fun fromPod(type: Int, payload: ByteArray, seq: Int) = MeshtasticSerialTest.fromRadioPacket(
            pod, 0xFFFFFFFFL, -68, 13f, P.PRIVATE_APP_PORT, P.encodeFrame(type, seq = seq, podId = 0x45D35AF0L, payload = payload))
        feed(fromPod(P.STEER, steer40, 1))
        feed(fromPod(P.HEALTH, health34, 2))
        feed(fromPod(P.DETECT, P.decodeFrame(P.fromHex(BtrxProtocolTest.EXAMPLES.getValue("DETECT"))).payload, 3))

        assertEquals(1, client.frameCount("STEER"))
        assertEquals(1, client.frameCount("HEALTH"))
        assertFalse(client.summary(), client.summary().contains("rejected"))
        val s = model.snapshot()
        assertEquals(1, s.liveCounts["STEER"]); assertEquals(1, s.liveCounts["HEALTH"]); assertEquals(1, s.liveCounts["DETECT"])
        assertEquals(pod, s.dronePodHealth!!.node)
        assertEquals(0x0104, s.dronePodHealth!!.health.buildHash)
        assertEquals(1, s.detectsLastMinute)
        assertEquals(0, s.pairedPodIdMismatches)
        assertEquals(0, s.otherPodNodes)
        assertTrue(s.lastSteer != null)
    }

    // ---- backlog and paired-pod filtering ----

    private fun podFrame(name: String, podId: Long = 0): P.Frame {
        val ex = P.decodeFrame(P.fromHex(BtrxProtocolTest.EXAMPLES.getValue(name)))
        return P.decodeFrame(P.encodeFrame(ex.type, seq = ex.seq, podId = podId, payload = ex.payload))
    }

    @Test
    fun backlogHealthAndRssiAreNotShownAsCurrent() {
        model.onFrame(podFrame("HEALTH"), meta(pod, backlog = true))
        model.onFrame(podFrame("DETECT"), meta(0x22223333L, backlog = true))
        val s = model.snapshot()
        assertNull(s.dronePodHealth)
        assertNull(s.lastPacketRssi)
        assertEquals(0, s.otherPodNodes)
        assertEquals(0, s.detectsLastMinute)
        assertEquals(1, s.backlogCounts["HEALTH"])
    }

    @Test
    fun oncePairedOnlyThePairedNodeCounts() {
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, 0x45D35AF0L, 0x4C8C125BL, 0x351C2971L))
        model.onFrame(podFrame("DETECT"), meta(0x22223333L))        // another pod: refused
        model.onFrame(podFrame("DETECT"), meta(pod))                // queued before pairing: pod_id 0, right node
        model.onFrame(podFrame("DETECT", 0x45D35AF0L), meta(pod))   // the paired pod_id
        model.onFrame(podFrame("DETECT", 0x12345678L), meta(pod))   // a different pod_id: refused
        model.onFrame(podFrame("HEALTH", 0x12345678L), meta(pod))
        val s = model.snapshot()
        assertEquals(2, s.detectsLastMinute)
        assertEquals(1, s.otherPodNodes)
        assertNull(s.dronePodHealth)
        model.onFrame(podFrame("HEALTH", 0x45D35AF0L), meta(pod))
        assertEquals(pod, model.snapshot().dronePodHealth!!.node)
    }

    @Test
    fun rssiComesOnlyFromThePairedPod() {
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, 1, 2, 3))
        model.onFrame(podFrame("DETECT"), BtrxClient.RadioMeta(0x22223333L, 0xFFFFFFFFL, -90, 1f, now, false))
        assertNull(model.snapshot().lastPacketRssi)
        model.onFrame(podFrame("DETECT"), meta(pod))
        assertEquals(-45, model.snapshot().lastPacketRssi)
    }

    @Test
    fun pairedNodeWithAnUnexpectedPodIdIsCountedLoggedAndShown() {
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, 0x45D35AF0L, 0x4C8C125BL, 0x351C2971L))
        repeat(3) { model.onFrame(podFrame("DETECT", 0x12345678L), meta(pod)) }
        val s = model.snapshot()
        assertEquals(3, s.pairedPodIdMismatches)
        assertEquals(0x12345678L, s.lastMismatchPodId)
        assertEquals(1, logs.count { it.startsWith("W paired node !018968be sending pod_id 12345678") && it.endsWith("re-pair") })
        assertEquals(
            listOf("Paired Drone Pod is sending pod_id 12345678 (3 frame(s) ignored); re-pair it."),
            BtrxDeskPodText.pairedPodWarnings(s),
        )
        model.forgetPairedPod()
        assertEquals(0, model.snapshot().pairedPodIdMismatches)
    }

    @Test
    fun quietPairedPodShowsAReplairHint() {
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, 0x45D35AF0L, 0x4C8C125BL, 0x351C2971L))
        now += 60_000
        val heardAt = now
        model.onFrame(podFrame("HEALTH", 0x45D35AF0L), meta(pod))
        now += BtrxDeskPodModel.PAIRED_QUIET_MS
        assertFalse(model.snapshot().pairedPodQuiet)
        now += 1
        val s = model.snapshot()
        assertTrue(s.pairedPodQuiet)
        val zone = java.time.ZoneOffset.ofHours(-8)
        assertEquals(
            listOf("Paired pod !018968be silent since ${BtrxDeskPodText.clockHm(heardAt, zone)}."),
            BtrxDeskPodText.pairedPodWarnings(s, zone),
        )
        assertEquals(heardAt, s.lastPairedHeardMs)
        assertFalse(s.canPairHeardPod)
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.RETRY_WAIT))
        assertFalse(model.snapshot().pairedPodQuiet) // not while the link is down
    }

    private val utc: java.time.ZoneOffset = java.time.ZoneOffset.UTC
    private val otherPod = 0x4A5CBDB0L
    private fun utc(hour: Int, minute: Int): Long =
        java.time.LocalDate.of(2026, 12, 3).atTime(hour, minute).toInstant(utc).toEpochMilli()

    private fun paired018968() = BtrxDeskPodModel.PairedPod(pod, pairedPodId, 0x4C8C125BL, 0x351C2971L)

    private fun noPairingTraffic() = sender.sent.none {
        val t = P.decodeFrame(it.second).type
        t == P.PAIR_OPEN || t == P.DESK_PAIR || t == P.PAIR_CONFIRM
    }

    @Test
    fun silentPairedPodNamesAnotherPodOnTheAir() {
        now = utc(17, 23)
        ready()
        model.restorePairedPod(paired018968())
        model.onFrame(podFrame("HEALTH", pairedPodId), meta(pod))
        now += 90_000
        assertFalse(model.snapshot().pairedPodQuiet)
        model.onFrame(steerFrame(podId = 0), meta(otherPod))
        model.onFrame(podFrame("HEALTH", 0xAABBCCDDL), meta(otherPod))
        model.onFrame(P.decodeFrame(P.encodeFrame(P.ORIENT, seq = ++podSeq, podId = 0, payload = byteArrayOf(0))), meta(otherPod))
        model.onFrame(podFrame("DETECT"), meta(0x99999999L, backlog = true))
        val mid = model.snapshot()
        assertEquals(1, mid.otherPodNodes)
        assertEquals(0xAABBCCDDL, mid.heardOtherPods.single().podId)
        assertEquals(pod, mid.dronePodHealth!!.node)
        assertNull(mid.lastSteer)
        assertEquals(paired018968(), mid.pairedPod)
        now = utc(17, 23) + BtrxDeskPodModel.PAIRED_QUIET_MS + 1
        val s = model.snapshot()
        assertTrue(s.pairedPodQuiet)
        assertEquals(
            listOf("Paired pod !018968be silent since 17:23; another Drone Pod !4a5cbdb0 is on the air."),
            BtrxDeskPodText.pairedPodWarnings(s, utc),
        )
        assertEquals(paired018968(), s.pairedPod)
        assertTrue(noPairingTraffic())
        assertTrue(s.canPairHeardPod)
        model.startPairing()
        assertEquals(PairStep.IDLE, step)
        assertTrue(noPairingTraffic())
        assertTrue(model.snapshot().canPairHeardPod)
        val body = BtrxDeskPodText.repairPodMessage(s, nameHeardPod = true)
        assertTrue(body.endsWith("Another Drone Pod !4a5cbdb0 is on the air. Nod that pod if it is the one you want to pair."))
        assertEquals(BtrxDeskPodText.repairPodMessage(s), BtrxDeskPodText.repairPodMessage(s, nameHeardPod = false))
        model.repairDronePod()
        assertEquals(PairStep.OPEN_WINDOW, step)
        assertFalse(model.snapshot().canPairHeardPod)
        assertEquals(0xFFFFFFFFL, sender.sent[0].first)
        P.decodeFrame(sender.sent[0].second).let { assertEquals(P.PAIR_OPEN, it.type); assertEquals(0L, it.podId) }
        assertEquals(P.DESK_PAIR, P.decodeFrame(sender.sent[1].second).type)
        assertEquals(paired018968(), model.snapshot().pairedPod)
        model.detach(sender, "gone")
        assertEquals(0, model.snapshot().otherPodNodes)
        assertTrue(model.snapshot().heardOtherPods.isEmpty())
    }

    @Test
    fun severalOtherPodsNameTheMostRecent() {
        now = utc(17, 23)
        ready()
        model.restorePairedPod(paired018968())
        model.onFrame(podFrame("HEALTH", pairedPodId), meta(pod))
        now += 10_000
        model.onFrame(podFrame("DETECT"), meta(0x11111111L))
        now += 10_000
        model.onFrame(podFrame("DETECT"), meta(0x22222222L))
        now += 10_000
        model.onFrame(podFrame("HEALTH"), meta(otherPod))
        now = utc(17, 23) + BtrxDeskPodModel.PAIRED_QUIET_MS + 1
        val s = model.snapshot()
        assertEquals(3, s.otherPodNodes)
        assertEquals(otherPod, s.heardOtherPods.first().node)
        assertEquals(
            listOf("Paired pod !018968be silent since 17:23; another Drone Pod !4a5cbdb0 is on the air (and 2 more)."),
            BtrxDeskPodText.pairedPodWarnings(s, utc),
        )
        assertTrue(s.canPairHeardPod)
        assertEquals(paired018968(), s.pairedPod)
        assertTrue(noPairingTraffic())
    }

    @Test
    fun anOtherPodDropsOffTheAirAfterTwoMinutesAndReturnsWhenHeardAgain() {
        now = utc(17, 23)
        ready()
        model.restorePairedPod(paired018968())
        model.onFrame(podFrame("HEALTH", pairedPodId), meta(pod))
        now += 1_000
        model.onFrame(podFrame("DETECT", 0x11111111L), meta(otherPod))
        now = utc(17, 23) + 1_000 + BtrxDeskPodModel.OTHER_POD_HEARD_MS
        assertEquals(1, model.snapshot().otherPodNodes) // still inside the window
        now += 1
        val quiet = model.snapshot()
        assertTrue(quiet.pairedPodQuiet)
        assertEquals(0, quiet.otherPodNodes)
        assertTrue(quiet.heardOtherPods.isEmpty())
        assertEquals(
            listOf("Paired pod !018968be silent since 17:23."),
            BtrxDeskPodText.pairedPodWarnings(quiet, utc),
        )
        assertFalse(quiet.canPairHeardPod)
        model.onFrame(podFrame("HEALTH", 0x11111111L), meta(otherPod))
        val back = model.snapshot()
        assertEquals(1, back.otherPodNodes)
        assertEquals(0x11111111L, back.heardOtherPods.single().podId)
        assertTrue(back.canPairHeardPod)
        assertTrue(BtrxDeskPodText.pairedPodWarnings(back, utc).single().endsWith("another Drone Pod !4a5cbdb0 is on the air."))
        model.forgetPairedPod()
        assertEquals(0, model.snapshot().otherPodNodes)
        assertTrue(model.snapshot().heardOtherPods.isEmpty())
    }

    @Test
    fun aPairedPodNeverHeardThisSessionIsNamedThatWay() {
        now = utc(17, 23)
        ready()
        model.restorePairedPod(paired018968())
        now += BtrxDeskPodModel.PAIRED_QUIET_MS + 1
        val alone = model.snapshot()
        assertEquals(0L, alone.lastPairedHeardMs)
        assertEquals(
            listOf("Paired pod !018968be has not been heard this session."),
            BtrxDeskPodText.pairedPodWarnings(alone, utc),
        )
        assertFalse(alone.canPairHeardPod)
        model.onFrame(podFrame("DETECT"), meta(otherPod))
        now += 1_000
        model.onFrame(podFrame("DETECT"), meta(0x11111111L))
        val s = model.snapshot()
        assertEquals(
            listOf("Paired pod !018968be has not been heard this session; another Drone Pod !11111111 is on the air (and 1 more)."),
            BtrxDeskPodText.pairedPodWarnings(s, utc),
        )
        assertEquals(0x11111111L, s.heardOtherPods.first().node)
        assertTrue(s.canPairHeardPod)
        assertEquals(paired018968(), s.pairedPod)
        assertTrue(noPairingTraffic())
    }

    @Test
    fun noHintBeforeTheFirstTwoMinutesOfASession() {
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, 1, 2, 3))
        now += 100_000
        model.attach(FakeSender()) // reconnect restarts the wait
        now += 100_000
        assertFalse(model.snapshot().pairedPodQuiet)
        now += 30_000
        assertTrue(model.snapshot().pairedPodQuiet)
    }

    // ---- steering (STEER / STEER_MUTE) ----

    private val pairedPodId = 0x45D35AF0L
    // ---- one Drone Pod per app ----

    @Test
    fun pairingIsNotStartedWhileADronePodIsPaired() {
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, 0x45D35AF0L, 0x4C8C125BL, 0x351C2971L))
        model.startPairing()
        assertEquals(PairStep.IDLE, step)
        assertTrue(logs.any { it.contains("is paired; use Replace Drone Pod") })
    }

    @Test
    fun replaceUnpairsTheCurrentPodThenRunsTheWholePairingFlow() {
        val old = BtrxDeskPodModel.PairedPod(0x0BADF00DL, 0x11111111L, 0x4C8C125BL, 0x351C2971L)
        model.restorePairedPod(old)
        model.replacePairedPod()
        assertNull(model.snapshot().pairedPod) // unpaired first
        assertEquals(PairStep.OPEN_WINDOW, step)
        assertTrue(logs.any { it.contains("Drone Pod !0badf00d pod_id=11111111 unpaired in this app to replace it") })
        // firmware 0x0102 has no unpair message; the only send is the window-open DESK_PAIR
        assertEquals(listOf(P.DESK_PAIR), sender.sent.map { P.decodeFrame(it.second).type })
        assertEquals(desk, sender.sent.single().first)
        assertTrue(sender.sent.none { P.decodeFrame(it.second).type == P.PAIR_OPEN })
        deskPair(1)
        pairReq()
        model.confirmPod()
        pairAck(1, 1)
        keyAck()
        val done = model.snapshot()
        assertEquals(PairStep.PAIRED, done.pairing.step)
        assertEquals(pod, done.pairedPod!!.node)
        assertEquals(1, paired.size)
        // The old pod keeps sending with its old pod_id: ignored now.
        model.onFrame(P.decodeFrame(P.encodeFrame(P.STEER, seq = ++podSeq, podId = 0x11111111L, payload = P.fromHex(BtrxProtocolTest.STEER_PAYLOAD))), meta(0x0BADF00DL))
        assertNull(model.snapshot().lastSteer)
    }

    @Test
    fun replaceWithNothingPairedJustStartsPairing() {
        model.replacePairedPod()
        assertEquals(PairStep.OPEN_WINDOW, step)
    }

    @Test
    fun replaceTextNamesThePodAndWhatThePodStillHolds() {
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, 0x45D35AF0L, 0x4C8C125BL, 0x351C2971L))
        val msg = BtrxDeskPodText.replacePodMessage(model.snapshot())
        assertTrue(msg, msg.startsWith("Drone Pod !018968be (pod_id 45d35af0) will be unpaired from this app"))
        assertTrue(msg.contains("keeps its own pairing"))
    }

    private fun ready() = model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
    private fun steerFrame(podId: Long = pairedPodId, src: Int = 0xBEEF): P.Frame {
        val s = P.parseSteer(P.fromHex(BtrxProtocolTest.STEER_PAYLOAD))
        val p = P.steerPayload(s); p[8] = src.toByte(); p[9] = (src ushr 8).toByte()
        return P.decodeFrame(P.encodeFrame(P.STEER, seq = ++podSeq, podId = podId, payload = p))
    }

    @Test
    fun steerOverlayShowsOnlyWhilePairedLinkedAndArriving() {
        ready()
        model.onFrame(steerFrame(podId = 0), meta(pod))
        assertNull(model.snapshot().steerOverlay) // not paired yet: ignored
        assertNull(model.snapshot().lastSteer)
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, pairedPodId, 0x4C8C125BL, 0x351C2971L))
        model.onFrame(steerFrame(), meta(pod))
        val v = model.snapshot().steerOverlay!!
        assertEquals(BtrxSteering.Hint.LEFT, v.hint)
        assertEquals(0xBEEF, v.srcId)
        assertEquals(0, v.colorIndex)
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.RETRY_WAIT))
        assertNull(model.snapshot().steerOverlay) // link down: hidden
        assertNotNull(model.snapshot().lastSteer) // the Desk Pod screen keeps the last one
        ready()
        assertNotNull(model.snapshot().steerOverlay)
        now += BtrxSteering.SHOW_MS + 1
        assertNull(model.snapshot().steerOverlay) // STEER stopped arriving
        assertEquals(BtrxSteering.Hint.LOST, model.snapshot().lastSteer!!.hint)
    }

    @Test
    fun steerIsFilteredByPairedNodeAndPodId() {
        ready()
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, pairedPodId, 0x4C8C125BL, 0x351C2971L))
        model.onFrame(steerFrame(), meta(0x22223333L))              // another node
        model.onFrame(steerFrame(podId = 0x12345678L), meta(pod))   // another pod_id
        model.onFrame(steerFrame(), meta(pod, backlog = true))      // connect backlog
        assertNull(model.snapshot().lastSteer)
        model.onFrame(steerFrame(), meta(pod))
        assertNotNull(model.snapshot().steerOverlay)
    }

    @Test
    fun muteAndClearMutesGoToThePairedPodNode() {
        ready()
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, pairedPodId, 0x4C8C125BL, 0x351C2971L))
        model.muteSteeringSource()
        assertTrue(sender.sent.isEmpty()) // no source yet
        assertTrue(logs.any { it.startsWith("W steering: Mute not sent") })
        model.onFrame(steerFrame(src = 0x0102), meta(pod))
        model.muteSteeringSource()
        val (to, bytes) = sender.sent.last()
        assertEquals(pod, to)
        val f = P.decodeFrame(bytes)
        assertEquals(P.STEER_MUTE, f.type)
        assertEquals(pairedPodId, f.podId)
        assertEquals("010201", P.hex(f.payload)) // op 1, src 0x0102
        model.clearSteeringMutes()
        assertEquals("000000", P.hex(P.decodeFrame(sender.sent.last().second).payload))
        assertEquals(pod, sender.sent.last().first)
    }

    @Test
    fun muteIsRefusedWithoutAPairing() {
        ready()
        model.clearSteeringMutes()
        model.muteSteeringSource()
        assertTrue(sender.sent.none { P.decodeFrame(it.second).type == P.STEER_MUTE })
    }

    // ---- IMU calibration (IMU_CAL / IMU_CAL_ACK) ----

    private fun imuAck(op: Int, tag: Int, status: Int = P.IMUCAL_OK, flags: Int = P.IMUCAL_F_IMU_OK or P.IMUCAL_F_LEVEL_HELD, podId: Long = pairedPodId) =
        P.decodeFrame(P.encodeFrame(P.IMU_CAL_ACK, seq = ++podSeq, podId = podId, flags = P.F_IS_ACK,
            payload = P.imuCalAckPayload(P.ImuCalAck(op, tag, status, flags, 40, 0, 4, 0, 0, listOf(0, 0, 0)))))
    private fun lastImuCal(): Pair<Long, P.Frame> = sender.sent.last().let { it.first to P.decodeFrame(it.second) }
    private val imu get() = model.snapshot().imuCal!!

    @Test
    fun imuCalGoesToThePairedPodNodeAndOnlyItsAnswerCounts() {
        ready()
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, pairedPodId, 0x4C8C125BL, 0x351C2971L))
        model.startImuCal()
        val (to, f) = lastImuCal()
        assertEquals(pod, to)
        assertEquals(P.IMU_CAL, f.type)
        assertEquals(pairedPodId, f.podId)
        assertEquals("0101", P.hex(f.payload)) // level, tag 1
        assertEquals(BtrxImuCal.Step.LEVEL, imu.step)
        model.onFrame(imuAck(1, 1), meta(0x22223333L))               // another node
        model.onFrame(imuAck(1, 1, podId = 0x12345678L), meta(pod))  // another pod_id
        model.onFrame(imuAck(1, 1), meta(pod, backlog = true))       // connect backlog
        assertEquals(BtrxImuCal.Step.LEVEL, imu.step)
        model.onFrame(imuAck(1, 2), meta(pod))                        // another tag
        assertEquals(BtrxImuCal.Step.LEVEL, imu.step)
        assertTrue(logs.any { it.contains("matches no request out; ignored") })
        model.onFrame(imuAck(1, 1), meta(pod))
        assertEquals(BtrxImuCal.Step.STBD_READY, imu.step)
        // The starboard step goes out from tick() when the countdown ends.
        model.startImuCalStarboard()
        assertEquals(BtrxImuCal.Step.STBD_COUNTDOWN, imu.step)
        val before = sender.sent.size
        advance(1_000)
        assertEquals(before, sender.sent.size)
        advance(2_000)
        val (to2, f2) = lastImuCal()
        assertEquals(pod, to2)
        assertEquals(pairedPodId, f2.podId)
        assertEquals("0202", P.hex(f2.payload)) // starboard, tag 2
        model.onFrame(imuAck(2, 2, flags = P.IMUCAL_F_IMU_OK or P.IMUCAL_F_CALIBRATED), meta(pod))
        assertEquals(BtrxImuCal.Step.CALIBRATED, imu.step)
        assertEquals(true, imu.calibrated)
    }

    @Test
    fun imuCalAnswerBeforePairingIsIgnored() {
        ready()
        model.onFrame(imuAck(3, 1, flags = P.IMUCAL_F_IMU_OK or P.IMUCAL_F_CALIBRATED, podId = 0), meta(pod))
        assertNull(imu.calibrated)
    }

    @Test
    fun imuCalIsRefusedWithoutAPairingOrLink() {
        ready()
        model.startImuCal()
        assertTrue(sender.sent.none { P.decodeFrame(it.second).type == P.IMU_CAL })
        assertEquals(BtrxImuCal.Step.FAILED, imu.step)
        assertEquals("No Drone Pod is paired. Pair it first.", imu.message)
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, pairedPodId, 0x4C8C125BL, 0x351C2971L))
        sender.isReady = false
        model.checkImuCal()
        assertTrue(sender.sent.none { P.decodeFrame(it.second).type == P.IMU_CAL })
        assertEquals("The Desk Pod is not connected.", imu.message)
    }

    @Test
    fun imuCalTimesOutCheckClearAndSteerBit6() {
        ready()
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, pairedPodId, 0x4C8C125BL, 0x351C2971L))
        val p = P.steerPayload(P.parseSteer(P.fromHex(BtrxProtocolTest.STEER_PAYLOAD)))
        p[1] = (P.STEER_F_IMU_OK or P.STEER_F_IMU_CAL).toByte()
        model.onFrame(P.decodeFrame(P.encodeFrame(P.STEER, seq = ++podSeq, podId = pairedPodId, payload = p)), meta(pod))
        assertEquals(true, imu.calibrated)
        assertTrue(imu.calibratedFromSteer)
        model.checkImuCal()
        assertEquals("0301", P.hex(lastImuCal().second.payload))
        advance(BtrxImuCal.ACK_TIMEOUT_MS)
        assertEquals(BtrxImuCal.Step.FAILED, imu.step)
        assertEquals(
            "Check: no response from Drone Pod !018968be (pod 45d35af0) within 8 s. Check the link; IMU calibration needs Drone Pod firmware 0x0102 or later.",
            imu.message,
        )
        assertTrue(logs.contains("W imu cal: ${imu.message}"))
        model.clearImuCal()
        assertEquals("0002", P.hex(lastImuCal().second.payload))
        model.onFrame(imuAck(0, 2, flags = P.IMUCAL_F_IMU_OK), meta(pod))
        assertEquals(false, imu.calibrated)
        model.closeImuCalResult()
        assertEquals("", imu.message)
    }

    @Test
    fun imuCalTimeoutNamesLevelAndCompassOps() {
        ready()
        model.restorePairedPod(paired018968())
        fun named(op: String) =
            "$op: no response from Drone Pod !018968be (pod 45d35af0) within 8 s. Check the link; IMU calibration needs Drone Pod firmware 0x0102 or later."
        model.startImuCal()
        advance(BtrxImuCal.ACK_TIMEOUT_MS)
        assertEquals(named("Level step"), imu.message)
        assertTrue(logs.contains("W imu cal: ${named("Level step")}"))
        model.startImuCalCompass()
        advance(BtrxImuCal.ACK_TIMEOUT_MS)
        assertEquals(named("Compass session"), imu.compass.message)
        assertTrue(logs.contains("W imu cal: ${named("Compass session")}"))
        model.startImuCalCompass()
        val tag = lastImuCal().second.payload[1].toInt() and 0xFF
        model.onFrame(imuAck(P.IMUCAL_OP_SESSION, tag, flags = P.IMUCAL_F_IMU_OK or P.IMUCAL_F_SESSION), meta(pod))
        assertEquals(BtrxImuCal.CompassState.OPEN, imu.compass.state)
        model.endImuCalCompass()
        advance(BtrxImuCal.ACK_TIMEOUT_MS)
        assertEquals(named("End compass session"), imu.compass.message)
        assertTrue(logs.contains("W imu cal: ${named("End compass session")}"))
    }

    @Test
    fun imuCalCancelLinkLossAndForget() {
        ready()
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, pairedPodId, 0x4C8C125BL, 0x351C2971L))
        model.startImuCal()
        val n = sender.sent.size
        model.cancelImuCal()
        assertEquals(n, sender.sent.size) // cancel sends nothing
        assertEquals(BtrxImuCal.CANCELLED, imu.message)
        model.startImuCal()
        model.detach(sender, "test")
        assertEquals(BtrxImuCal.Step.FAILED, imu.step)
        assertTrue(imu.message.startsWith("The link to the Desk Pod was lost"))
        model.forgetPairedPod()
        assertEquals(BtrxImuCal.Step.IDLE, imu.step)
        assertNull(imu.calibrated)
    }

    @Test
    fun forgettingThePodClearsSteering() {
        ready()
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, pairedPodId, 0x4C8C125BL, 0x351C2971L))
        model.onFrame(steerFrame(), meta(pod))
        model.forgetPairedPod()
        assertNull(model.snapshot().lastSteer)
        assertNull(model.snapshot().steerOverlay)
    }

    @Test
    fun aPodRestartIsLoggedAndResetsSteering() {
        ready()
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, pairedPodId, 0x4C8C125BL, 0x351C2971L))
        model.onFrame(steerFrame(src = 5), meta(pod))
        model.onFrame(steerFrame(src = 6), meta(pod))
        assertEquals(1, model.snapshot().steerOverlay!!.colorIndex)
        val p = P.steerPayload(P.parseSteer(P.fromHex(BtrxProtocolTest.STEER_PAYLOAD)))
        P.putU32(p, 2, 1_000L); p[8] = 6; p[9] = 0 // window_end_ms went back
        model.onFrame(P.decodeFrame(P.encodeFrame(P.STEER, seq = ++podSeq, podId = pairedPodId, payload = p)), meta(pod))
        assertEquals(0, model.snapshot().steerOverlay!!.colorIndex)
        assertTrue(logs.any { it.startsWith("steering: window_end_ms went back to 1000: the Drone Pod restarted") })
    }

    @Test
    fun rollCorrectionIsOffUntilSwitchedOn() {
        assertFalse(model.snapshot().steeringRollCorrection)
        model.setSteeringRollCorrection(true)
        assertTrue(model.snapshot().steeringRollCorrection)
    }

    @Test
    fun learnMoreLinkOpensTheBtrxPageAtTheTopOfThePane() {
        assertEquals("Learn more about BTRX", BtrxDeskPodText.LEARN_MORE)
        assertEquals("https://rid2caltopo.com/btrx", BtrxDeskPodText.LEARN_MORE_URL)
        val wd = java.io.File(requireNotNull(System.getProperty("user.dir")))
        val rel = "app/src/main/java/org/ncssar/rid2caltopo/ui/DeskPodScreen.kt"
        val src = listOf(java.io.File(wd, rel), java.io.File(wd.parentFile ?: wd, rel)).first { it.isFile }.readText()
        val link = src.indexOf("LearnMoreLink()")
        assertTrue(link in 0 until src.indexOf("SectionTitle(\"Connection\")"))
        assertTrue(src.contains("Intent.ACTION_VIEW"))
    }

    @Test
    fun btrxOpensFromDeveloperToolsNotTheMainMenu() {
        val wd = java.io.File(requireNotNull(System.getProperty("user.dir")))
        val rel = "app/src/main/java/org/ncssar/rid2caltopo/ui/MainScreen.kt"
        val src = listOf(java.io.File(wd, rel), java.io.File(wd.parentFile ?: wd, rel))
            .first { it.isFile }.readText()
        assertFalse(src.contains("DropdownMenuItem(text = { Text(\"BTRX\") }"))
        val tools = src.indexOf("title = { Text(\"Developer Tools\") }")
        assertTrue(tools > 0)
        val entry = src.indexOf("BtrxDeskPodText.TITLE", tools)
        assertTrue(entry > tools)
        assertTrue(src.substring(tools, entry).contains("showDeskPod = true"))
        assertTrue(src.contains("DeskPodScreen(onDismiss = { showDeskPod = false })"))
    }

    // ---- firmware 0x0106: re-pair, own aircraft (saved), HEALTH 44 ----

    private val pod0106 = BtrxDeskPodModel.PairedPod(pod, 0x45D35AF0L, 0x4C8C125BL, 0x351C2971L)

    private fun podHealth(build: Int, size: Int = 44, ext: ((ByteArray) -> Unit)? = null) {
        val p = ByteArray(size).also { P.putU32(it, 0, 500); it[4] = build.toByte(); it[5] = (build shr 8).toByte(); it[6] = P.ROLE_STARBOARD.toByte(); it[8] = 1 }
        ext?.invoke(p)
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++podSeq, podId = pod0106.podId, payload = p)), meta(pod))
    }

    /** A 6-byte FILTER_ACK (build 0x0106), or the 8-byte one (0x0107) when [srcId] is given. */
    private fun filterAck(op: Int, ok: Int, stored: Int, from: Long = pod, srcId: Int? = null) =
        model.onFrame(P.decodeFrame(P.encodeFrame(P.FILTER_ACK, seq = ++podSeq, podId = pod0106.podId,
            flags = if (ok == 0) P.F_ERROR else 0,
            payload = byteArrayOf(1, op.toByte(), ok.toByte(), 0x34, 0x12, stored.toByte()) +
                (srcId?.let { byteArrayOf(it.toByte(), (it shr 8).toByte()) } ?: ByteArray(0)))), meta(from))

    @Test
    fun repairSendsPairOpenAndDeskPairThenPairsTheSamePodAgain() {
        model.restorePairedPod(pod0106)
        podHealth(0x0106)
        sender.sent.clear()
        model.repairDronePod()
        assertEquals(2, sender.sent.size)
        val (to1, f1) = sender.sent[0]; val (to2, f2) = sender.sent[1]
        assertEquals(0xFFFFFFFFL, to1)
        P.decodeFrame(f1).let { assertEquals(P.PAIR_OPEN, it.type); assertEquals(0L, it.podId); assertEquals(0, it.payload.size) }
        assertEquals(desk, to2)
        assertEquals(P.DESK_PAIR, P.decodeFrame(f2).type)
        val p0 = model.snapshot().pairing
        assertEquals(PairStep.OPEN_WINDOW, p0.step); assertTrue(p0.repair)
        assertEquals("Desk Pod opens its pairing window", BtrxDeskPodText.steps(p0)[0].title)
        assertEquals("Asked over the link.", BtrxDeskPodText.steps(p0)[0].detail)
        assertEquals(pod0106, model.snapshot().pairedPod)   // still paired while re-pairing
        deskPair(1)                                       // the Desk Pod answers (source 2 in the field)
        assertEquals(PairStep.WAIT_NOD, step)
        assertEquals("Nod the drone pod twice", BtrxDeskPodText.steps(model.snapshot().pairing)[1].title)
        assertEquals("Nod the drone pod twice.", model.snapshot().pairing.message)
        pairReq()
        assertEquals(PairStep.POD_FOUND, step)
        model.confirmPod()
        assertEquals(PairStep.CONFIRMING, step)
        pairAck()
        keyAck()
        assertEquals(PairStep.PAIRED, step)
        assertEquals("Drone Pod re-paired.", model.snapshot().pairing.message)
        assertEquals(pod, model.snapshot().pairedPod!!.node)
    }

    @Test
    fun repairFailureKeepsThePodPaired() {
        model.restorePairedPod(pod0106)
        model.repairDronePod()
        advance(BtrxDeskPodModel.REPAIR_WINDOW_WAIT_MS + 1000)
        val p = model.snapshot().pairing
        assertEquals(PairStep.FAILED, p.step)
        assertTrue(p.message, p.message.endsWith(BtrxDeskPodModel.REPAIR_KEPT))
        assertEquals(pod0106, model.snapshot().pairedPod)
        // Cancel also leaves it paired.
        model.repairDronePod()
        deskPair(1)
        model.cancelPairing()
        assertEquals(pod0106, model.snapshot().pairedPod)
    }

    @Test
    fun repairNeedsAPairedPodAndALink() {
        sender.sent.clear()
        model.repairDronePod()
        assertEquals(PairStep.FAILED, step)
        assertEquals(BtrxDeskPodModel.REPAIR_NOT_PAIRED, model.snapshot().pairing.message)
        model.clearPairingResult()
        model.restorePairedPod(pod0106)
        sender.isReady = false
        model.repairDronePod()
        assertEquals(PairStep.FAILED, step)
        assertTrue(sender.sent.isEmpty())
        // startPairing still refuses with a pod paired (Replace or Re-pair instead)
        sender.isReady = true
        model.clearPairingResult()
        model.startPairing()
        assertEquals(PairStep.IDLE, step)
    }

    @Test
    fun repairOfAnOlderPodStillBroadcastsPairOpenAndAsksForANod() {
        model.restorePairedPod(pod0106)
        podHealth(0x0105, size = 34)
        sender.sent.clear()
        model.repairDronePod()
        assertEquals(listOf(P.PAIR_OPEN, P.DESK_PAIR), sender.sent.map { P.decodeFrame(it.second).type })
        assertEquals(0xFFFFFFFFL, sender.sent[0].first)
        assertEquals(0L, P.decodeFrame(sender.sent[0].second).podId)
        deskPair(1)
        assertEquals("Nod the drone pod twice", BtrxDeskPodText.steps(model.snapshot().pairing)[1].title)
        assertEquals("Nod the drone pod twice.", model.snapshot().pairing.message)
    }

    @Test
    fun ownAircraftSavedOnBuild0106() {
        model.restorePairedPod(pod0106)
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.USB, BtrxDeskPodModel.LinkPhase.READY))
        assertFalse(model.snapshot().savedIgnoreSupported)
        sender.sent.clear()
        model.ignoreSourceSaved(0x148C)
        assertTrue("older or unknown build: nothing sent", sender.sent.isEmpty())
        assertTrue(model.snapshot().filterMessage!!.contains("0x0106"))
        podHealth(0x0105, size = 34)
        assertFalse(model.snapshot().savedIgnoreSupported)
        podHealth(0x0106)
        assertTrue(model.snapshot().savedIgnoreSupported)
        model.ignoreSourceSaved(0xF1A3)
        val f = P.decodeFrame(sender.sent.single().second)
        assertEquals(pod, sender.sent.single().first)
        assertEquals(P.STEER_MUTE, f.type)
        assertArrayEquals(byteArrayOf(3, 0xA3.toByte(), 0xF1.toByte()), f.payload)
        assertEquals(listOf(0xF1A3), model.snapshot().filterPending.map { it.srcId })
        assertTrue(model.snapshot().filterPendingFor(0xF1A3))
        model.ignoreSourceSaved(0xF1A3)                  // one at a time per source
        assertEquals(1, sender.sent.size)
        filterAck(P.FILTER_OP_REMOVE, 1, 1)              // not the op we asked for
        assertTrue(model.snapshot().savedIgnores.isEmpty())
        filterAck(P.FILTER_OP_ADD, 1, 1, from = 0x0BADBEEFL) // another pod's answer is not ours
        assertTrue(model.snapshot().savedIgnores.isEmpty())
        filterAck(P.FILTER_OP_ADD, 1, 1)
        assertEquals(listOf(0xF1A3), model.snapshot().savedIgnores)
        assertTrue(model.snapshot().filterPending.isEmpty())
        assertEquals(listOf(listOf(0xF1A3)), savedLists)
        assertTrue(model.snapshot().filterMessage!!.startsWith("Saved source F1A3 on the Drone Pod"))
        // not saved: ok=0
        model.ignoreSourceSaved(0x0002)
        filterAck(P.FILTER_OP_ADD, 0, 1)
        assertEquals(listOf(0xF1A3), model.snapshot().savedIgnores)
        assertTrue(model.snapshot().filterMessage!!.contains("did not save"))
        // remove
        model.unignoreSourceSaved(0xF1A3)
        assertArrayEquals(byteArrayOf(4, 0xA3.toByte(), 0xF1.toByte()), P.decodeFrame(sender.sent.last().second).payload)
        filterAck(P.FILTER_OP_REMOVE, 1, 0)
        assertTrue(model.snapshot().savedIgnores.isEmpty())
        assertEquals(emptyList<Int>(), savedLists.last())
        // no answer
        model.ignoreSourceSaved(0x0003)
        advance(BtrxDeskPodModel.FILTER_ACK_TIMEOUT_MS + 1000)
        assertTrue(model.snapshot().filterPending.isEmpty())
        assertEquals("No answer from the Drone Pod for source 0003. Try again.", model.snapshot().filterMessage)
    }

    private fun savedIgnoreReady(saved: List<Int> = emptyList(), build: Int = 0x0106) {
        model.restorePairedPod(pod0106, saved)
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.USB, BtrxDeskPodModel.LinkPhase.READY))
        podHealth(build)
        sender.sent.clear()
    }

    @Test
    fun sixByteAcksMatchTheOldestWaitingRequestOfThatOp() {
        savedIgnoreReady(listOf(0x0003))
        model.ignoreSourceSaved(0x0001)
        model.ignoreSourceSaved(0x0002)
        model.unignoreSourceSaved(0x0003)
        assertEquals(3, sender.sent.size)
        assertEquals(listOf(0x0001, 0x0002, 0x0003), model.snapshot().filterPending.map { it.srcId })
        filterAck(P.FILTER_OP_REMOVE, 1, 0)             // the op 4 answer, though sent last
        assertEquals(listOf(0x0001, 0x0002), model.snapshot().filterPending.map { it.srcId })
        assertTrue(model.snapshot().savedIgnores.isEmpty())
        filterAck(P.FILTER_OP_ADD, 1, 1)
        assertEquals(listOf(0x0001), model.snapshot().savedIgnores)
        filterAck(P.FILTER_OP_ADD, 0, 1)
        assertEquals(listOf(0x0001), model.snapshot().savedIgnores)
        assertTrue(model.snapshot().filterMessage!!.contains("did not save source 0002"))
        assertTrue(model.snapshot().filterPending.isEmpty())
    }

    @Test
    fun eightByteAcksMatchByEchoedSrcId() {
        savedIgnoreReady(build = 0x0107)
        model.ignoreSourceSaved(0x0001)
        model.ignoreSourceSaved(0x0002)
        filterAck(P.FILTER_OP_ADD, 1, 1, srcId = 0x0002)  // out of order
        assertEquals(listOf(0x0002), model.snapshot().savedIgnores)
        assertEquals(listOf(0x0001), model.snapshot().filterPending.map { it.srcId })
        filterAck(P.FILTER_OP_ADD, 1, 2, srcId = 0)       // a FILTER_LIST answer: not ours
        filterAck(P.FILTER_OP_REPLACE, 1, 2, srcId = 0x0001) // op 0: not ours
        filterAck(P.FILTER_OP_ADD, 1, 2, srcId = 0x0009)  // no request for 0x0009
        filterAck(P.FILTER_OP_REMOVE, 1, 2, srcId = 0x0001) // wrong op
        assertEquals(listOf(0x0001), model.snapshot().filterPending.map { it.srcId })
        assertEquals(listOf(0x0002), model.snapshot().savedIgnores)
        filterAck(P.FILTER_OP_ADD, 1, 2, srcId = 0x0001)
        assertEquals(listOf(0x0001, 0x0002), model.snapshot().savedIgnores)
        assertTrue(model.snapshot().filterPending.isEmpty())
        // 0x0107: op 3 for an already-saved id answers ok and it stays saved
        model.ignoreSourceSaved(0x0001)
        filterAck(P.FILTER_OP_ADD, 1, 2, srcId = 0x0001)
        assertEquals(listOf(0x0001, 0x0002), model.snapshot().savedIgnores)
    }

    @Test
    fun pendingRequestsAreCappedAndTimeOutEachOnItsOwn() {
        savedIgnoreReady()
        (1..BtrxDeskPodModel.MAX_PENDING_FILTERS + 1).forEach { model.ignoreSourceSaved(it) }
        assertEquals(BtrxDeskPodModel.MAX_PENDING_FILTERS, sender.sent.size)
        assertEquals("Waiting for the Drone Pod to answer earlier changes.", model.snapshot().filterMessage)
        advance(5_000)
        model.ignoreSourceSaved(0x0100)                 // still full
        filterAck(P.FILTER_OP_ADD, 1, 1)
        model.ignoreSourceSaved(0x0100)
        assertEquals(BtrxDeskPodModel.MAX_PENDING_FILTERS + 1, sender.sent.size)
        advance(BtrxDeskPodModel.FILTER_ACK_TIMEOUT_MS - 4_000)  // the first three expire, 0x0100 does not
        assertEquals(listOf(0x0100), model.snapshot().filterPending.map { it.srcId })
        model.detach(sender, "test")
        assertTrue(model.snapshot().filterPending.isEmpty())
    }

    @Test
    fun removeOfASavedButAbsentSourceOnBuild0106KeepsTheRow() {
        savedIgnoreReady(listOf(0x148C))                 // saved earlier; no longer heard
        model.unignoreSourceSaved(0x148C)
        // reuses the src_id op 3 was sent with
        assertArrayEquals(byteArrayOf(4, 0x8C.toByte(), 0x14), P.decodeFrame(sender.sent.single().second).payload)
        filterAck(P.FILTER_OP_REMOVE, 0, 1)              // 0x0106: not in the live table
        assertEquals(listOf(0x148C), model.snapshot().savedIgnores)
        assertTrue(savedLists.isEmpty())
        val msg = model.snapshot().filterMessage!!
        assertTrue(msg, msg.contains("no longer tracks source 148C") && msg.contains("0x0107") && msg.contains("stays in this list"))
        assertTrue(model.snapshot().filterPending.isEmpty())
    }

    @Test
    fun removeOfASavedButAbsentSourceOnBuild0107() {
        savedIgnoreReady(listOf(0x148C, 0x2000), build = 0x0107)
        model.unignoreSourceSaved(0x148C)
        filterAck(P.FILTER_OP_REMOVE, 1, 1, srcId = 0x148C) // 0x0107 removes the saved entry
        assertEquals(listOf(0x2000), model.snapshot().savedIgnores)
        assertTrue(model.snapshot().filterMessage!!.startsWith("Removed source 148C"))
        model.unignoreSourceSaved(0x2000)
        filterAck(P.FILTER_OP_REMOVE, 0, 0, srcId = 0x2000) // nothing under that id on the pod
        assertTrue(model.snapshot().savedIgnores.isEmpty())
        assertEquals(listOf(listOf(0x2000), emptyList<Int>()), savedLists)
        assertTrue(model.snapshot().filterMessage!!.contains("had nothing saved under source 2000"))
    }

    @Test
    fun deskPairSourceIsTheDeskPodPairingState() {
        val closed = BtrxDeskPodText.healthLines(model.snapshot())
        assertTrue(closed.toString(), "Desk Pod pairing window: closed" in closed)
        deskPair(1, seconds = 60, source = P.DESK_SRC_LINK)
        assertEquals(P.DESK_SRC_LINK, model.snapshot().windowSource)
        assertTrue("Desk Pod pairing window: open, 60 s left (phone/USB-opened)" in BtrxDeskPodText.healthLines(model.snapshot()))
        deskPair(1, seconds = 60, source = P.DESK_SRC_PAIR_OPEN)
        assertTrue("Desk Pod pairing window: open, 60 s left (app-opened)" in BtrxDeskPodText.healthLines(model.snapshot()))
        deskPair(0)
        assertEquals(0, model.snapshot().windowSource)
        assertEquals("button", BtrxDeskPodText.deskPairSourceText(P.DESK_SRC_BUTTON))
    }

    @Test
    fun savedIgnoresRestoreWithThePodAndClearWhenItIsReplaced() {
        model.restorePairedPod(pod0106, listOf(0x148C, 0, 0x10000, 7))
        assertEquals(listOf(7, 0x148C), model.snapshot().savedIgnores)
        model.forgetPairedPod()
        assertTrue(model.snapshot().savedIgnores.isEmpty())
        assertEquals(emptyList<Int>(), savedLists.last())
        model.restorePairedPod(null, listOf(5))
        assertTrue(model.snapshot().savedIgnores.isEmpty())
    }

    @Test
    fun health44LinesForBothPods() {
        model.restorePairedPod(pod0106)
        podHealth(0x0106) { p ->
            P.putU32(p, 34, 0); p[38] = P.PAIR_SRC_NOD.toByte(); p[39] = 38; p[41] = 12
            p[43] = (P.EXCL_OWN or P.EXCL_OTHER_BOARD or P.EXCL_DJI).toByte()
        }
        val desk44 = ByteArray(44).also { it[4] = 0x06; it[5] = 0x01; it[6] = P.ROLE_DESK_POD.toByte(); P.putU32(it, 34, 2) }
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, payload = desk44)), meta(desk))
        val lines = BtrxDeskPodText.healthLines(model.snapshot())
        assertTrue(lines.toString(), "Drone Pod last reset: power on or brown-out" in lines)
        assertTrue(lines.toString(), "Drone Pod pairing window last opened by: a nod (not paired yet); nods ignored while paired: 38" in lines)
        assertTrue(lines.toString(), "Drone Pod leaves out: its own board, the other board, DJI (not yet: the Desk Pod, an own aircraft); 12 ad(s) left out per second" in lines)
        assertTrue(lines.toString(), "Desk Pod last reset: watchdog (0x2)" in lines)
        assertEquals(2L, model.snapshot().deskHealthExt!!.resetReason)
        assertEquals("nothing yet (its own board, the other board, the Desk Pod, DJI, an own aircraft not known)", BtrxDeskPodText.excludeText(0))
        assertEquals("software reset, wake from pin (0x10004)", BtrxDeskPodText.resetReasonText(0x10004))
    }

    // ---- Desk Pod button confirmation (firmware 0x0108) ----

    private fun confirmReq(action: Int, token: Int, state: Int, timeoutS: Int = if (state == P.CFM_ASK) 15 else 0,
                           backlog: Boolean = false, version: Int = 1, from: Long = desk) =
        model.onFrame(P.decodeFrame(P.encodeFrame(P.CONFIRM_REQ, seq = ++deskSeq,
            payload = byteArrayOf(version.toByte(), action.toByte(), token.toByte(), (token shr 8).toByte(), timeoutS.toByte(), state.toByte()))), meta(from, backlog))

    /** CONFIRM_RSP frames sent to the Desk Pod, as (token, answer). */
    private fun confirmRsps(): List<Pair<Int, Int>> = sender.sent.filter { it.first == desk }.map { P.decodeFrame(it.second) }
        .filter { it.type == P.CONFIRM_RSP }.map { P.parseConfirmRsp(it.payload).let { r -> r.token to r.answer } }

    private fun buttonReady(build: Int = 0x0108) {
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
        model.onLocalRoleReport(role(build))
        model.setButtonPanelAvailable(true)
        sender.sent.clear()
    }

    @Test
    fun keepaliveEvery5sOnlyWhileReadyIn0108AndInFront() {
        buttonReady()
        advance(1_000)
        assertEquals(listOf(0 to P.CFM_KEEPALIVE), confirmRsps())
        val rsp = sender.sent.map { P.decodeFrame(it.second) }.single { it.type == P.CONFIRM_RSP }
        assertArrayEquals(byteArrayOf(1, 0, 0, 3), rsp.payload)
        assertEquals(0L, P.decodeFrame(sender.sent.single().second).podId)
        repeat(4) { advance(1_000) }
        assertEquals(1, confirmRsps().size)                       // 4 s after: not yet
        advance(1_000)
        assertEquals(2, confirmRsps().size)                       // 5 s
        repeat(10) { advance(1_000) }
        assertEquals(4, confirmRsps().size)                       // 10 s more: two more
        assertEquals(BtrxDeskPodModel.ButtonConfirmLink.ON, model.snapshot().buttonConfirmLink)
        // app in the background: none, and the button acts at once on the Desk Pod
        model.setButtonPanelAvailable(false)
        repeat(12) { advance(1_000) }
        assertEquals(4, confirmRsps().size)
        assertEquals(BtrxDeskPodModel.ButtonConfirmLink.NOT_IN_FRONT, model.snapshot().buttonConfirmLink)
        model.setButtonPanelAvailable(true)
        advance(1_000)
        assertEquals(5, confirmRsps().size)                       // at once when back in front
        // link not ready: none
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.RETRY_WAIT))
        repeat(12) { advance(1_000) }
        assertEquals(5, confirmRsps().size)
        assertEquals(BtrxDeskPodModel.ButtonConfirmLink.NO_LINK, model.snapshot().buttonConfirmLink)
    }

    @Test
    fun noKeepaliveToADeskPodBefore0108() {
        buttonReady(0x0107)
        repeat(12) { advance(1_000) }
        assertTrue(confirmRsps().isEmpty())
        assertEquals(BtrxDeskPodModel.ButtonConfirmLink.OLD_FIRMWARE, model.snapshot().buttonConfirmLink)
        assertEquals("Desk Pod button: acts at once (confirmation needs Desk Pod firmware 0x0108)", BtrxDeskPodText.buttonConfirmLine(model.snapshot()))
        // no ROLE_REPORT yet: the Desk Pod's own HEALTH build counts
        model.attach(sender); model.onConfigured(desk)
        assertEquals(BtrxDeskPodModel.ButtonConfirmLink.OLD_FIRMWARE, model.snapshot().buttonConfirmLink)
        val desk44 = ByteArray(44).also { it[4] = 0x08; it[5] = 0x01; it[6] = P.ROLE_DESK_POD.toByte() }
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, payload = desk44)), meta(desk))
        advance(1_000)
        assertEquals(listOf(0 to P.CFM_KEEPALIVE), confirmRsps())
        // an ask proves the feature even when the reported build is older (e.g. a stale role)
        model.attach(sender); model.onConfigured(desk); model.onLocalRoleReport(role(0x0107)); sender.sent.clear()
        confirmReq(P.CFM_ACTION_DESK_PAIR, 9, P.CFM_ASK)
        advance(1_000)
        assertEquals(listOf(9 to P.CFM_SHOWN, 0 to P.CFM_KEEPALIVE), confirmRsps())
    }

    @Test
    fun askShowsThePanelAndAnswersShownAtOnce() {
        buttonReady()
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x1234, P.CFM_ASK)
        assertEquals(listOf(0x1234 to P.CFM_SHOWN), confirmRsps())  // before any tick: well inside 3 s
        assertArrayEquals(byteArrayOf(1, 0x34, 0x12, 2), P.decodeFrame(sender.sent.single().second).payload)
        val v = model.snapshot().buttonConfirm!!
        assertEquals(0x1234, v.token); assertFalse(v.factoryReset); assertEquals(15, v.secondsLeft)
        assertEquals(BtrxDeskPodText.CONFIRM_PAIR_TITLE, BtrxDeskPodText.confirmTitle(v))
        model.answerButtonConfirm(true)
        assertEquals(0x1234 to P.CFM_CONFIRM, confirmRsps().last())
        assertTrue(model.snapshot().buttonConfirm!!.confirmSent)
        model.answerButtonConfirm(true)                               // once only
        model.answerButtonConfirm(false)
        assertEquals(2, confirmRsps().size)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x1234, P.CFM_DONE)
        assertNull(model.snapshot().buttonConfirm)
        assertEquals("Desk Pod button: pairing opened (confirmed).", model.snapshot().buttonNotice!!.text)
        advance(BtrxButtonConfirm.NOTICE_MS)
        assertNull(model.snapshot().buttonNotice)                     // brief on the map
        assertNotNull(model.snapshot().buttonLastNotice)              // kept in the pane
    }

    @Test
    fun cancelAndDroppedAndDoneWithoutAskingClose() {
        buttonReady()
        confirmReq(P.CFM_ACTION_DESK_PAIR, 7, P.CFM_ASK)
        model.answerButtonConfirm(false)
        assertEquals(7 to P.CFM_CANCEL, confirmRsps().last())
        assertNull(model.snapshot().buttonConfirm)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 7, P.CFM_DROPPED)
        assertEquals("Desk Pod button: cancelled; nothing was changed.", model.snapshot().buttonNotice!!.text)
        // dropped by the Desk Pod (a reset hold replaces a waiting tap: state 2, then a new ask)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 8, P.CFM_ASK)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 8, P.CFM_DROPPED)
        confirmReq(P.CFM_ACTION_FACTORY_RESET, 9, P.CFM_ASK)
        assertEquals(9, model.snapshot().buttonConfirm!!.token)
        assertTrue(model.snapshot().buttonConfirm!!.factoryReset)
        assertEquals(BtrxDeskPodText.CONFIRM_RESET_TITLE, BtrxDeskPodText.confirmTitle(model.snapshot().buttonConfirm!!))
        // done without asking (state 3) for a token asked while the app could not show it
        model.answerButtonConfirm(false)
        model.setButtonPanelAvailable(false)
        sender.sent.clear()
        confirmReq(P.CFM_ACTION_DESK_PAIR, 10, P.CFM_ASK)
        assertNull(model.snapshot().buttonConfirm)
        assertTrue("not in front: no shown", confirmRsps().isEmpty())
        confirmReq(P.CFM_ACTION_DESK_PAIR, 10, P.CFM_DONE_NO_APP)
        assertEquals("Desk Pod button: pairing opened.", model.snapshot().buttonNotice!!.text)
        assertTrue(logs.any { it.contains("desk button: action=desk-pair token=10 state=done-no-app") })
    }

    @Test
    fun panelClosesAfter15sAndUnknownTokensAreIgnored() {
        buttonReady()
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0101, P.CFM_ASK)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0202, P.CFM_DONE)          // never asked here
        confirmReq(P.CFM_ACTION_FACTORY_RESET, 0x0303, P.CFM_DONE_NO_APP)
        assertEquals(0x0101, model.snapshot().buttonConfirm!!.token)
        assertNull(model.snapshot().buttonNotice)
        assertNull(model.snapshot().deskResetAtMs)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0101, P.CFM_ASK, version = 2)  // other version: ignored
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0404, P.CFM_ASK, backlog = true) // stale, from the connect backlog
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0505, P.CFM_ASK, from = pod)     // not the Desk Pod
        assertEquals(0x0101, model.snapshot().buttonConfirm!!.token)
        assertEquals(listOf(0x0101 to P.CFM_SHOWN), confirmRsps().filter { it.first != 0 })
        advance(14_000)
        assertEquals(1, model.snapshot().buttonConfirm!!.secondsLeft)
        advance(1_000)
        assertNull(model.snapshot().buttonConfirm)
        assertEquals("Desk Pod button: no answer in 15 s; nothing was changed.", model.snapshot().buttonNotice!!.text)
        model.answerButtonConfirm(true)                                 // nothing to answer
        assertFalse(confirmRsps().any { it.second == P.CFM_CONFIRM })
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0101, P.CFM_DROPPED)        // the Desk Pod's drop: quiet
        assertEquals("Desk Pod button: request dropped (no answer in time, or replaced); nothing was changed.", model.snapshot().buttonLastNotice!!.text)
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x0101, P.CFM_DROPPED)        // a repeat of the outcome
        assertEquals(1, logs.count { it.contains("token=257 state=dropped:") })
    }

    @Test
    fun confirmedFactoryResetAsksTheRoleAndSaysTheDeskPodIsUnpaired() {
        model.restorePairedPod(pod0106)
        buttonReady()
        confirmReq(P.CFM_ACTION_FACTORY_RESET, 0x2222, P.CFM_ASK)
        model.answerButtonConfirm(true)
        sender.sent.clear()
        confirmReq(P.CFM_ACTION_FACTORY_RESET, 0x2222, P.CFM_DONE)
        val s = model.snapshot()
        assertNull(s.buttonConfirm)
        assertEquals(now, s.deskResetAtMs)
        assertEquals(BtrxButtonConfirm.RESET_DONE, s.buttonNotice!!.text)
        assertEquals(listOf(P.ROLE_GET), sender.sent.filter { it.first == desk }.map { P.decodeFrame(it.second).type })
        assertEquals(pod0106, s.pairedPod)                               // the app's record stays: Re-pair uses it
        advance(BtrxButtonConfirm.NOTICE_MS + 1_000)
        assertNotNull("the reset notice stays longer", model.snapshot().buttonNotice)
        // the link is lost while a panel is up: it closes
        confirmReq(P.CFM_ACTION_DESK_PAIR, 0x2223, P.CFM_ASK)
        model.detach(sender, "test")
        assertNull(model.snapshot().buttonConfirm)
        assertNotNull(model.snapshot().deskResetAtMs)                    // until a pairing completes
    }

    // ---- "Ignore all except this" (Nov 17) ----

    private fun sentMutes() = sender.sent.map { P.decodeFrame(it.second) }.filter { it.type == P.STEER_MUTE }
        .map { (it.payload[0].toInt() and 0xFF) to ((it.payload[1].toInt() and 0xFF) or ((it.payload[2].toInt() and 0xFF) shl 8)) }

    private fun readyPod0109() {
        model.restorePairedPod(pod0106)
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.USB, BtrxDeskPodModel.LinkPhase.READY))
        podHealth(0x0109)
        sender.sent.clear()
    }

    /** Paced 4 at a time on 0x0109, records what the pod took, Restore removes only those. */
    @Test
    fun ignoreAllExceptIsPacedRecordedAndRestored() {
        readyPod0109()
        model.ignoreSourceSaved(0x0100)                       // saved before: Restore must leave it
        filterAck(P.FILTER_OP_ADD, 1, 1, srcId = 0x0100)
        sender.sent.clear()
        val ids = (1..10).map { 0x1000 + it }
        model.ignoreAllExcept(ids + 0x0100, "QBXFvg", 27)
        assertEquals(ids.take(BtrxDeskPodModel.MAX_PENDING_FILTERS).map { P.MUTE_IGNORE to it }, sentMutes())
        assertTrue(logs.any { it.startsWith("ignore all except QBXFvg: 27 ignored in the app; STEER_MUTE ignore queued for 10 src_id(s)") })
        var st = model.snapshot().ignoreAll!!
        assertEquals(6, st.queued); assertEquals(4, st.waiting); assertTrue(st.active)
        // Acks free slots one by one; 0x1003 is refused (not heard in the last 60 s).
        var stored = 1
        for (id in ids) {
            if (id == 0x1003) filterAck(P.FILTER_OP_ADD, 0, stored, srcId = id) else filterAck(P.FILTER_OP_ADD, 1, ++stored, srcId = id)
        }
        assertEquals(10, sentMutes().size)
        st = model.snapshot().ignoreAll!!
        assertFalse(st.active)
        assertEquals(ids - 0x1003, st.saved)
        assertEquals(1, st.refused)
        assertEquals(10, model.snapshot().podListStored)
        assertTrue(model.snapshot().filterMessage!!.startsWith("Ignore all except: 9 saved on the Drone Pod, 1 refused"))
        assertTrue(logs.any { it.startsWith("ignore all except: done: Ignore all except: 9 saved") })
        // Restore: op 4 only for the 9 it added, never 0x0100.
        sender.sent.clear()
        model.restoreIgnoreAll()
        assertEquals((ids - 0x1003).take(4).map { P.MUTE_UNIGNORE to it }, sentMutes())
        for (id in ids - 0x1003) filterAck(P.FILTER_OP_REMOVE, 1, --stored, srcId = id)
        assertEquals((ids - 0x1003).map { P.MUTE_UNIGNORE to it }, sentMutes())
        assertTrue(sentMutes().none { it.second == 0x0100 })
        assertEquals(listOf(0x0100), model.snapshot().savedIgnores)
        st = model.snapshot().ignoreAll!!
        assertTrue(st.saved.isEmpty()); assertEquals(9, st.removed); assertTrue(st.restoring)
        assertEquals("Restore ignored: removed 9 from the Drone Pod.", model.snapshot().filterMessage)
    }

    /** The pod's list holds 32: past that nothing more is sent, and the count left off is reported. */
    @Test
    fun ignoreAllExceptStopsAtThePodsListLimit() {
        readyPod0109()
        model.ignoreSourceSaved(0x0100)
        filterAck(P.FILTER_OP_ADD, 1, 30, srcId = 0x0100)     // the pod already holds 30 (some set by FILTER_LIST)
        sender.sent.clear()
        val ids = (1..6).map { 0x2000 + it }
        model.ignoreAllExcept(ids, "QBXFvg", 6)
        assertEquals(listOf(0x2001, 0x2002), sentMutes().map { it.second })
        filterAck(P.FILTER_OP_ADD, 1, 31, srcId = 0x2001)
        filterAck(P.FILTER_OP_ADD, 1, 32, srcId = 0x2002)
        val st = model.snapshot().ignoreAll!!
        assertEquals(2, sentMutes().size)
        assertEquals(4, st.overLimit)
        assertFalse(st.active)
        assertTrue(model.snapshot().filterMessage!!.contains("4 left off (its list holds 32)"))
        assertTrue(logs.any { it == "ignore all except: the Drone Pod's list is full (32 entries); 4 not sent" })
    }

    /** No answer within 10 s counts as refused; a lost link stops the rest. */
    @Test
    fun ignoreAllExceptTimeoutsAndLinkLoss() {
        readyPod0109()
        model.ignoreAllExcept((1..6).map { 0x3000 + it }, "QBXFvg", 6)
        assertEquals(4, sentMutes().size)
        advance(BtrxDeskPodModel.FILTER_ACK_TIMEOUT_MS + 1000)
        assertEquals(6, sentMutes().size)                      // the next two went out
        assertEquals(4, model.snapshot().ignoreAll!!.refused)
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.USB, BtrxDeskPodModel.LinkPhase.RETRY_WAIT))
        model.detach(sender, "test")
        assertFalse(model.snapshot().ignoreAll!!.active)
        assertTrue(logs.any { it.startsWith("W ignore all except: stopped, 2 request(s) dropped: the link to the Desk Pod was lost") })
    }

    @Test
    fun ignoreWarningSetClearedAndDismissed() {
        savedIgnoreReady()
        model.ignoreSourceSaved(0x0003)
        advance(BtrxDeskPodModel.FILTER_ACK_TIMEOUT_MS + 1000)
        assertEquals(BtrxIgnoreWarning.unconfirmed("source 0003"), model.snapshot().ignoreWarning)
        assertEquals("No answer from the Drone Pod for source 0003. Try again.", model.snapshot().filterMessage)
        model.dismissIgnoreWarning()
        assertNull(model.snapshot().ignoreWarning)

        model.ignoreSourceSaved(0x0003)
        filterAck(P.FILTER_OP_ADD, 0, 0, srcId = 0x0003)
        assertEquals(BtrxIgnoreWarning.refused("source 0003"), model.snapshot().ignoreWarning)
        assertTrue(model.snapshot().filterMessage!!.contains("did not save source 0003"))
        model.ignoreSourceSaved(0x0004)
        filterAck(P.FILTER_OP_ADD, 1, 1, srcId = 0x0004)
        assertEquals(BtrxIgnoreWarning.refused("source 0003"), model.snapshot().ignoreWarning)
        model.ignoreSourceSaved(0x0003)
        filterAck(P.FILTER_OP_ADD, 1, 2, srcId = 0x0003)
        assertNull(model.snapshot().ignoreWarning)

        sender.sent.clear()
        model.ignoreAllExcept(listOf(0x0010, 0x0011), "QBXFvg", 2)
        filterAck(P.FILTER_OP_ADD, 0, 3, srcId = 0x0010)
        filterAck(P.FILTER_OP_ADD, 0, 3, srcId = 0x0011)
        assertEquals(BtrxIgnoreWarning.bulk(2, 2), model.snapshot().ignoreWarning)
        model.ignoreAllExcept(listOf(0x0012), "QBXFvg", 1)
        filterAck(P.FILTER_OP_ADD, 1, 4, srcId = 0x0012)
        assertNull(model.snapshot().ignoreWarning)

        model.ignoreSourceSaved(0x0020)
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.USB, BtrxDeskPodModel.LinkPhase.RETRY_WAIT))
        model.detach(sender, "test")
        assertEquals(BtrxIgnoreWarning.linkLost(), model.snapshot().ignoreWarning)
        assertEquals("No answer from the Drone Pod: the link to the Desk Pod was lost.", model.snapshot().filterMessage)
        model.forgetPairedPod()
        assertNull(model.snapshot().ignoreWarning)
    }


    // ---- Re-pair broadcasts; no automatic pairing or stored-pod change ----

    private val newPod = 0x4A5CBDB0L
    private val newPodId = 0x6C43C883L
    private val thirdPod = 0x0BADBEEFL

    private fun liveHealth(from: Long, podId: Long, confirmed: Int = 1, role: Int = P.ROLE_STARBOARD, backlog: Boolean = false) {
        val p = ByteArray(44).also { P.putU32(it, 0, 500); it[4] = 0x0E; it[5] = 0x01; it[6] = role.toByte(); it[8] = confirmed.toByte(); it[39] = 1 }
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++podSeq, podId = podId, payload = p)), meta(from, backlog))
    }

    @Test
    fun repairAlwaysBroadcastsPairOpenAndAcceptsAnyPod() {
        model.restorePairedPod(pod0106)
        podHealth(0x010E)
        liveHealth(newPod, newPodId)
        sender.sent.clear()
        model.repairDronePod()
        assertEquals(0xFFFFFFFFL, sender.sent[0].first)
        P.decodeFrame(sender.sent[0].second).let {
            assertEquals(P.PAIR_OPEN, it.type); assertEquals(0L, it.podId); assertEquals(0, it.payload.size)
        }
        assertEquals(desk, sender.sent[1].first)
        assertTrue(logs.any { it.contains("PAIR_OPEN broadcast on channel 0") })
        assertTrue(BtrxDeskPodText.repairPodMessage(model.snapshot()).contains("Nod the Drone Pod"))
        assertFalse(BtrxDeskPodText.repairPodMessage(model.snapshot()).contains(BtrxClient.nodeName(pod0106.node)))
        deskPair(1)
        assertEquals("Nod the drone pod twice.", model.snapshot().pairing.message)
        pairReq(from = newPod)                   // whichever pod answers may be paired
        assertEquals(PairStep.POD_FOUND, step)
        assertEquals(newPod, model.snapshot().pairing.candidate!!.node)
        model.confirmPod()
        pairAck(from = newPod)
        keyAck(from = newPod)
        assertEquals(PairStep.PAIRED, step)
        val now0 = model.snapshot().pairedPod!!
        assertEquals(newPod, now0.node)
        assertEquals(P.podIdFor(0x4C8C125BL), now0.podId)  // assigned from PAIR_REQ dev_a
        assertEquals(now0, paired.last())
        sender.sent.clear()
        assertTrue(model.sendTimePing(1, 1234))
        assertEquals(newPod, sender.sent[0].first)
        assertEquals(now0.podId, P.decodeFrame(sender.sent[0].second).podId)
    }

    @Test
    fun silenceDoesNotChangeTheRememberedPodAndAnyFrameCountsAsHeard() {
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
        model.restorePairedPod(pod0106)
        advance(200_000)
        liveHealth(newPod, newPodId)
        advance(60_000)
        assertEquals(pod0106, model.snapshot().pairedPod)
        assertTrue(paired.isEmpty())               // onPaired not called (no auto-adopt)
        assertTrue(model.snapshot().pairedPodQuiet)
        // A STEER from the remembered node (not only HEALTH) clears the offline hint.
        model.onFrame(steerFrame(), meta(pod))
        assertFalse(model.snapshot().pairedPodQuiet)
        // Tick and another pod's HEALTH never send PAIR_OPEN on their own.
        sender.sent.clear()
        advance(1_000)
        liveHealth(thirdPod, 0x11112222L)
        advance(1_000)
        assertTrue(sender.sent.none { P.decodeFrame(it.second).type == P.PAIR_OPEN })
        assertEquals(pod0106, model.snapshot().pairedPod)
    }

    @Test
    fun nodPromptStaysForEveryPairingIncludingRepair() {
        liveHealth(pod, 0x45D35AF0L, confirmed = 1)
        model.startPairing()
        deskPair(1)
        assertEquals("Nod the drone pod twice.", model.snapshot().pairing.message)
        advance(60_000)
        assertTrue(model.snapshot().pairing.message, model.snapshot().pairing.message.contains("Nod the drone pod twice within the window."))
        assertFalse(model.snapshot().pairing.message.contains("ignores nods"))
        model.clearPairingResult()
        model.restorePairedPod(pod0106)
        model.repairDronePod()
        deskPair(1)
        assertEquals("Nod the drone pod twice.", model.snapshot().pairing.message)
        assertEquals("Nod the drone pod twice", BtrxDeskPodText.steps(model.snapshot().pairing)[1].title)
        advance(60_000)
        assertTrue(model.snapshot().pairing.message, model.snapshot().pairing.message.contains("Nod the drone pod twice within the window."))
        assertFalse(model.snapshot().pairing.message.contains("ignores nods"))
    }

    @Test
    fun healthWaitNodFlagIsShownDuringPairingAndDoesNotChangeTheStoredPod() {
        model.restorePairedPod(pod0106)
        assertEquals(pod0106, model.snapshot().pairedPod)
        model.repairDronePod()
        deskPair(1, seconds = 60)
        assertEquals(PairStep.WAIT_NOD, step)
        assertEquals("Nod the drone pod twice.", model.snapshot().pairing.message)
        assertFalse(model.snapshot().dronePodWaitingForNod)
        // Remembered pod: HEALTH with flags bit 7 (waiting for a nod).
        val p = ByteArray(44).also {
            P.putU32(it, 0, 500); it[4] = 0x0F; it[5] = 0x01; it[6] = P.ROLE_STARBOARD.toByte(); it[8] = 1
            it[9] = (P.FLAG_WAIT_NOD or P.FLAG_SCANNING).toByte()
        }
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++podSeq, podId = pod0106.podId, payload = p)), meta(pod))
        assertTrue(model.snapshot().dronePodWaitingForNod)
        assertEquals("Nod the drone pod twice. ${BtrxDeskPodText.WAITING_FOR_NOD}", model.snapshot().pairing.message)
        assertTrue(BtrxDeskPodText.steps(model.snapshot().pairing, waitingForNod = true)[1].detail.contains(BtrxDeskPodText.WAITING_FOR_NOD))
        assertEquals(pod0106, model.snapshot().pairedPod)
        assertEquals(1, sender.sent.count { P.decodeFrame(it.second).type == P.PAIR_OPEN })
        // A later HEALTH without the bit clears it.
        p[9] = P.FLAG_SCANNING.toByte()
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++podSeq, podId = pod0106.podId, payload = p)), meta(pod))
        assertFalse(model.snapshot().dronePodWaitingForNod)
        assertEquals("Nod the drone pod twice.", model.snapshot().pairing.message)
    }

    @Test
    fun waitNodFlagOnAnotherPodDuringRepairIsShownWithoutAdoptingIt() {
        model.restorePairedPod(pod0106)
        model.repairDronePod()
        deskPair(1, seconds = 60)
        val p = ByteArray(44).also {
            P.putU32(it, 0, 500); it[4] = 0x0F; it[5] = 0x01; it[6] = P.ROLE_STARBOARD.toByte(); it[8] = 1
            it[9] = P.FLAG_WAIT_NOD.toByte()
        }
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++podSeq, podId = newPodId, payload = p)), meta(newPod))
        assertTrue(model.snapshot().dronePodWaitingForNod)
        assertEquals("Nod the drone pod twice. ${BtrxDeskPodText.WAITING_FOR_NOD}", model.snapshot().pairing.message)
        assertEquals(pod0106, model.snapshot().pairedPod) // not adopted
        assertTrue(paired.isEmpty())
        assertEquals(1, sender.sent.count { P.decodeFrame(it.second).type == P.PAIR_OPEN })
    }

    // ---- build 0x010F at 24daaf2: key wait from confirm; pairing held; no key reset ----

    private fun elapse(ms: Long) { now += ms }

    private fun heldDesk(podId: Long = 0L) = P.RoleReport(
        role = P.ROLE_DESK_POD, source = P.ROLE_SRC_DEFAULT, confirmed = 0, flags = P.FLAG_PAIRING_HELD,
        buildHash = 0x010F, devId = 1, peerId = 0, podId = podId, imuWhoami = 0, txPolicy = 2,
    )

    private fun deskHealthFlags(flags: Int) {
        val payload = ByteArray(30)
        payload[6] = P.ROLE_DESK_POD.toByte()
        payload[9] = (flags and 0xFF).toByte()
        payload[10] = ((flags shr 8) and 0xFF).toByte()
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++deskSeq, payload = payload)), meta(desk))
    }

    private fun sentTypes() = sender.sent.map { P.decodeFrame(it.second).type }

    private fun stageFirstPod() {
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod(); pairAck()
    }

    private fun stageReplacement() {
        model.restorePairedPod(pod0106)
        model.repairDronePod()
        deskPair(1)
        pairReq(from = newPod)
        model.confirmPod()
        pairAck(from = newPod)
    }

    @Test
    fun nothingSendsKeyResetOrStartsPairingOnItsOwn() {
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
        model.restorePairedPod(pod0106)
        sender.sent.clear()
        model.attach(sender)
        model.onConfigured(desk)
        model.tick()
        podHealth(0x010F, size = 60) { it[59] = P.KEY_STATE_RESERVED3.toByte() }
        advance(5_000)
        model.onFrame(steerFrame(podId = 0x11111111L), meta(pod))
        liveHealth(newPod, newPodId)
        advance(1_000)
        assertTrue(sentTypes().none { it == P.KEY_RESET || it == P.B_CFG || it == P.PAIR_OPEN || it == P.ROLE_SET })
        assertEquals(pod0106, model.snapshot().pairedPod)
        assertEquals(PairStep.IDLE, step)
    }

    @Test
    fun keyWaitIsSixtySecondsFromTheFirstConfirm() {
        model.startPairing(); deskPair(1); pairReq()
        model.confirmPod()
        val first = sentTypes().count { it == P.PAIR_CONFIRM }
        elapse(20_000)
        pairReq()
        assertEquals(first + 1, sentTypes().count { it == P.PAIR_CONFIRM })
        elapse(30_000)
        assertEquals(PairStep.CONFIRMING, step)
        pairAck()
        assertEquals(PairStep.WAIT_KEY, step)
        pairReq()
        assertEquals(first + 1, sentTypes().count { it == P.PAIR_CONFIRM })
        advance(9_000)
        assertEquals(PairStep.WAIT_KEY, step)
        advance(1_000)
        val p = model.snapshot().pairing
        assertEquals(PairStep.FAILED, p.step)
        assertEquals(PairStep.WAIT_KEY, p.failedAt)
        assertEquals(BtrxDeskPodText.KEY_TIMEOUT_NONE, p.message)
        assertNull(model.snapshot().pairedPod)
    }

    @Test
    fun pairAckFiftySecondsAfterConfirmLeavesAboutTenSeconds() {
        model.restorePairedPod(pod0106)
        model.repairDronePod()
        deskPair(1)
        pairReq(from = newPod)
        model.confirmPod()
        elapse(50_000)
        pairAck(from = newPod)
        assertEquals(PairStep.WAIT_KEY, step)
        assertEquals(pod0106, model.snapshot().pairedPod)
        advance(9_000)
        assertEquals(PairStep.WAIT_KEY, step)
        advance(1_000)
        assertEquals(PairStep.FAILED, step)
        assertEquals(BtrxDeskPodText.KEY_TIMEOUT_KEPT, model.snapshot().pairing.message)
        assertEquals(pod0106, model.snapshot().pairedPod)
        assertTrue(paired.isEmpty())
    }

    @Test
    fun keyAck2WhileWaitingShowsTheSaveFailedRetry() {
        stageReplacement()
        keyAck(status = P.KEY_ACK_REFUSED, from = newPod)
        assertEquals(PairStep.WAIT_KEY, step)
        assertEquals(BtrxDeskPodText.KEY_RETRY, model.snapshot().pairing.message)
        assertTrue(model.snapshot().pairing.message.contains("refused or the save failed"))
        assertEquals(pod0106, model.snapshot().pairedPod)
        keyAck(status = 3, from = newPod)
        keyAck(status = 4, from = newPod)
        assertEquals(PairStep.WAIT_KEY, step)
        assertEquals(pod0106, model.snapshot().pairedPod)
        assertTrue(paired.isEmpty())
        keyAck(from = newPod)
        assertEquals(PairStep.PAIRED, step)
        assertEquals(newPod, model.snapshot().pairedPod!!.node)
    }

    @Test
    fun role3WithPairingHeldIsNotANewDeskPod() {
        val report = heldDesk(0L)
        assertTrue(P.isFaultedDronePodAppearingAsDesk(report))
        model.onLocalRoleReport(report)
        val s = model.snapshot()
        assertEquals(0L, s.role!!.podId)
        assertEquals(
            "Role: Desk Pod (pairing held: this board has a pairing for a different role, a hardware fault). It is not a new Desk Pod.",
            BtrxDeskPodText.roleLine(s),
        )
        assertEquals(PairStep.IDLE, s.pairing.step)
        assertTrue(sender.sent.isEmpty())
        assertNull(s.pairedPod)
        val port = report.copy(role = P.ROLE_PORT)
        assertEquals(
            "Role: port (pairing held: this board has a pairing for a different role, a hardware fault).",
            BtrxDeskPodText.roleLine(s.copy(role = port)),
        )
    }

    @Test
    fun deskPairingHeldDuringWaitKeyFailsImmediatelyAndKeepsThePod() {
        stageReplacement()
        assertEquals(PairStep.WAIT_KEY, step)
        model.onLocalRoleReport(heldDesk())
        val p = model.snapshot().pairing
        assertEquals(PairStep.FAILED, p.step)
        assertEquals(BtrxDeskPodText.KEY_NO_SET_HELD, p.message)
        assertEquals(pod0106, model.snapshot().pairedPod)
        assertTrue(paired.isEmpty())
    }

    @Test
    fun deskHealthPairingHeldDuringWaitKeyFailsImmediately() {
        stageFirstPod()
        deskHealthFlags(P.FLAG_PAIRING_HELD)
        assertEquals(PairStep.FAILED, step)
        assertEquals(BtrxDeskPodText.KEY_NO_SET_HELD_NONE, model.snapshot().pairing.message)
        assertNull(model.snapshot().pairedPod)
        assertTrue(BtrxDeskPodText.healthLines(model.snapshot()).contains(BtrxDeskPodText.PAIRING_HELD))
    }

    @Test
    fun confirmWithPairingHeldDoesNotSendPairConfirm() {
        model.startPairing(); deskPair(1); pairReq()
        model.onLocalRoleReport(heldDesk())
        sender.sent.clear()
        model.confirmPod()
        assertEquals(PairStep.FAILED, step)
        assertEquals(BtrxDeskPodText.KEY_NO_SET_HELD_NONE, model.snapshot().pairing.message)
        assertTrue(sentTypes().none { it == P.PAIR_CONFIRM || it == P.KEY_RESET })
        assertNull(model.snapshot().pairedPod)
    }

    @Test
    fun droneHealthPairingHeldIsShownAndDoesNotStartPairing() {
        liveHealth(pod, 0x45D35AF0L, confirmed = 1)
        val h = model.snapshot().dronePodHealth!!.health
        val flagged = h.copy(flags = h.flags or P.FLAG_PAIRING_HELD)
        val s = model.snapshot().copy(dronePodHealth = model.snapshot().dronePodHealth!!.copy(health = flagged))
        val lines = BtrxDeskPodText.healthLines(s)
        assertTrue(lines.any { it.contains("pairing-held") })
        assertTrue(lines.contains(BtrxDeskPodText.PAIRING_HELD))
        assertEquals(PairStep.IDLE, model.snapshot().pairing.step)
    }

    @Test
    fun pairedPodIdIsAcceptedAndADifferentPodIdIsRefused() {
        val pairedPod = BtrxDeskPodModel.PairedPod(pod, 0x45D35AF0L, 0x4C8C125BL, 0x351C2971L)
        model.restorePairedPod(pairedPod)
        model.onFrame(podFrame("DETECT", pairedPod.podId), meta(pod))
        assertEquals(1, model.snapshot().detectsLastMinute)
        assertEquals(0, model.snapshot().pairedPodIdMismatches)
        model.onFrame(podFrame("DETECT", 0x11111111L), meta(pod))
        assertEquals(1, model.snapshot().detectsLastMinute)
        assertEquals(1, model.snapshot().pairedPodIdMismatches)
        assertEquals(0x11111111L, model.snapshot().lastMismatchPodId)
    }

    @Test
    fun snapshotHasNoKeyReset() {
        assertTrue(BtrxDeskPodModel.Snapshot::class.java.declaredFields.none { it.name.contains("keyReset", ignoreCase = true) })
        assertTrue(BtrxDeskPodModel::class.java.declaredMethods.none { it.name == "resetPairingKey" })
    }

    @Test
    fun pairAckDoesNotPersistOrSwitchThePod() {
        stageReplacement()
        assertEquals(PairStep.WAIT_KEY, step)
        assertEquals(pod0106, model.snapshot().pairedPod)
        assertTrue(paired.isEmpty())
        sender.sent.clear()
        assertTrue(model.sendTimePing(1, 1234))
        model.clearSteeringMutes()
        assertEquals(listOf(pod, pod), sender.sent.map { it.first })
        assertEquals(pod0106.podId, P.decodeFrame(sender.sent[0].second).podId)
        assertEquals(P.TIME_PING, P.decodeFrame(sender.sent[0].second).type)
        assertEquals(P.STEER_MUTE, P.decodeFrame(sender.sent[1].second).type)
    }

    @Test
    fun keyAck0CommitsPairingAndSwitchesPod() {
        stageReplacement()
        val before = paired.size
        keyAck(from = newPod)
        assertEquals(PairStep.PAIRED, step)
        assertEquals(BtrxDeskPodText.REPAIRED, model.snapshot().pairing.message)
        val nowPod = model.snapshot().pairedPod!!
        assertEquals(newPod, nowPod.node)
        assertEquals(before + 1, paired.size)
        assertEquals(nowPod, paired.last())
        sender.sent.clear()
        assertTrue(model.sendTimePing(2, 9))
        assertEquals(newPod, sender.sent.single().first)
        assertEquals(nowPod.podId, P.decodeFrame(sender.sent.single().second).podId)
    }

    @Test
    fun keyAck0AfterLostPairAckStillCommits() {
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod()
        assertEquals(PairStep.CONFIRMING, step)
        keyAck()
        val done = model.snapshot()
        assertEquals(PairStep.PAIRED, done.pairing.step)
        assertNull(done.pairing.aOk)
        assertNull(done.pairing.bOk)
        assertEquals(BtrxDeskPodText.PAIRED_OK, done.pairing.message)
        assertEquals(pod, done.pairedPod!!.node)
        assertEquals(1, paired.size)
    }

    @Test
    fun pairingWithoutKeyAckKeepsPreviousPodAfter60s() {
        stageReplacement()
        advance(BtrxDeskPodModel.KEY_WAIT_MS)
        val p = model.snapshot().pairing
        assertEquals(PairStep.FAILED, p.step)
        assertEquals(PairStep.WAIT_KEY, p.failedAt)
        assertEquals(BtrxDeskPodText.KEY_TIMEOUT_KEPT, p.message)
        assertEquals(pod0106, model.snapshot().pairedPod)
        assertTrue(paired.isEmpty())
    }

    @Test
    fun pairingWithoutKeyAckAndNoStoredPodStaysUnpaired() {
        stageFirstPod()
        advance(BtrxDeskPodModel.KEY_WAIT_MS)
        val p = model.snapshot().pairing
        assertEquals(PairStep.FAILED, p.step)
        assertEquals(BtrxDeskPodText.KEY_TIMEOUT_NONE, p.message)
        assertNull(model.snapshot().pairedPod)
        assertTrue(paired.isEmpty())
    }

    @Test
    fun keyAckFromAnotherNodeIsIgnored() {
        stageReplacement()
        keyAck(from = thirdPod)
        keyAck(from = newPod, podId = 0x99L)
        assertEquals(PairStep.WAIT_KEY, step)
        assertEquals(pod0106, model.snapshot().pairedPod)
        assertTrue(paired.isEmpty())
        assertTrue(logs.any { it.contains("KEY_ACK") && it.contains("ignored") })
    }

    @Test
    fun keyAck2WhileStagedKeepsWaiting() {
        stageReplacement()
        keyAck(status = P.KEY_ACK_REFUSED, from = newPod)
        assertEquals(PairStep.WAIT_KEY, step)
        assertEquals(BtrxDeskPodText.KEY_RETRY, model.snapshot().pairing.message)
        assertEquals(pod0106, model.snapshot().pairedPod)
        keyAck(from = newPod)
        assertEquals(PairStep.PAIRED, step)
        assertEquals(newPod, model.snapshot().pairedPod!!.node)
    }

    @Test
    fun pairAckBOkWording() {
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod(); pairAck(1, 0)
        assertEquals(PairStep.WAIT_KEY, step)
        assertEquals(BtrxDeskPodText.WAIT_KEY, model.snapshot().pairing.message)
        assertEquals(
            "The Drone Pod accepted the pairing. Port board heard on the cable in the last 3 s: no.",
            BtrxDeskPodText.steps(model.snapshot().pairing)[3].detail,
        )
        assertEquals(
            "The Drone Pod accepted the pairing. Port board heard on the cable in the last 3 s: yes.",
            BtrxDeskPodText.steps(BtrxDeskPodModel.Pairing(aOk = 1, bOk = 1))[3].detail,
        )
        assertEquals(
            "The Drone Pod accepted the pairing.",
            BtrxDeskPodText.steps(BtrxDeskPodModel.Pairing(aOk = 1, bOk = null))[3].detail,
        )
        assertNull(model.snapshot().pairedPod)
        keyAck()
        assertEquals(BtrxDeskPodText.PAIRED_PORT_QUIET, model.snapshot().pairing.message)
        assertFalse(model.snapshot().pairing.message.contains("B_CFG"))
        assertTrue(logs.any { it.contains("last 3 s") })
        assertFalse(model.snapshot().pairing.message.contains("5 s"))
    }

    @Test
    fun healthPairingFlagShownWhileStaged() {
        stageReplacement()
        val p = ByteArray(44).also {
            P.putU32(it, 0, 500); it[4] = 0x0F; it[5] = 0x01; it[6] = P.ROLE_STARBOARD.toByte(); it[8] = 1
            it[9] = P.FLAG_PAIRING.toByte()
        }
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++podSeq, podId = newPodId, payload = p)), meta(newPod))
        val s = model.snapshot()
        assertTrue(s.dronePodStaged)
        assertEquals(pod0106, s.pairedPod)
        assertTrue(paired.isEmpty())
        assertTrue(BtrxDeskPodText.steps(s.pairing, staged = true)[4].detail.contains(BtrxDeskPodText.STAGED))
        p[9] = 0
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++podSeq, podId = newPodId, payload = p)), meta(newPod))
        assertFalse(model.snapshot().dronePodStaged)
        assertEquals(pod0106, model.snapshot().pairedPod)
    }

    @Test
    fun repairKeepsOldPodUntilKeyAck() {
        stageReplacement()
        val confirms = sender.sent.count { P.decodeFrame(it.second).type == P.PAIR_CONFIRM }
        pairReq(from = newPod)
        assertEquals(confirms, sender.sent.count { P.decodeFrame(it.second).type == P.PAIR_CONFIRM })
        sender.sent.clear()
        assertTrue(model.sendTimePing(4, 8))
        assertEquals(pod, sender.sent.single().first)
        assertEquals(pod0106.podId, P.decodeFrame(sender.sent.single().second).podId)
        keyAck(from = newPod)
        assertEquals(newPod, model.snapshot().pairedPod!!.node)
    }

    @Test
    fun noAppCodeSendsRoleSetOrPairConfirmZero() {
        val wd = java.io.File(requireNotNull(System.getProperty("user.dir")))
        val main = listOf(java.io.File(wd, "app/src/main"), java.io.File(wd, "src/main")).first { it.isDirectory }
        val hits = main.walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, raw ->
                val code = raw.substringBefore("//").trim()
                if (code.startsWith("*") || code.startsWith("/*") || code.startsWith("//")) return@mapIndexedNotNull null
                val role = code.contains("ROLE_SET") && !code.contains("const val ROLE_SET") && !code.contains("ROLE_SET to")
                val confirm0 = Regex("""confirm\s*=\s*0""").containsMatchIn(code)
                val resetSend = code.contains("keyResetFrame") || code.contains("resetPairingKey") || code.contains("encodeFrame(P.KEY_RESET") || code.contains("encodeFrame(KEY_RESET")
                val bcfgSend = code.contains("encodeFrame(P.B_CFG") || code.contains("encodeFrame(B_CFG") || code.contains("bCfgFrame")
                if (role || confirm0 || resetSend || bcfgSend) "${f.name}:${i + 1}: $raw" else null
            }
        }.toList()
        assertEquals(emptyList<String>(), hits)
        val screen = java.io.File(main, "java/org/ncssar/rid2caltopo/ui/DeskPodScreen.kt").readText()
        val wording = java.io.File(main, "java/org/ncssar/rid2caltopo/btrx/BtrxDeskPodText.kt").readText()
        assertFalse(screen.contains("RESET_KEY"))
        assertFalse(screen.contains("Reset pairing key"))
        assertFalse(wording.contains("Reset pairing key"))
        assertFalse(wording.contains("KEY_RESET_"))
    }

    private fun orientFrame(fromPodId: Long) = P.decodeFrame(P.encodeFrame(
        P.ORIENT, seq = ++podSeq, podId = fromPodId, payload = P.fromHex("40e2010087f730d2040040000000000000"),
    ))

    private val health63 = P.fromHex("640000000f01020201000001000100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003f73d03")

    @Test
    fun orientAndHealthComeOnlyFromThePairedPod() {
        ready()
        val before = sender.sent.size
        model.onFrame(orientFrame(0), meta(pod))
        assertNull(imu.compass.magUt)
        assertEquals(before, sender.sent.size)
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, pairedPodId, 0x4C8C125BL, 0x351C2971L))
        advance(BtrxDeskPodModel.PAIRED_QUIET_MS + 1_000)
        assertTrue(model.snapshot().pairedPodQuiet)
        model.onFrame(orientFrame(pairedPodId), meta(0x22223333L))
        assertNull(imu.compass.magUt)
        assertTrue(model.snapshot().pairedPodQuiet)
        val n = sender.sent.size
        model.onFrame(orientFrame(pairedPodId), meta(pod))
        assertEquals(48, imu.compass.magUt)
        assertEquals(123.4, imu.compass.headingDeg!!, 0.001)
        assertFalse(model.snapshot().pairedPodQuiet)
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++podSeq, podId = pairedPodId, payload = health63)), meta(pod))
        assertEquals(0xF7, imu.compass.calStatus)
        assertEquals(3, imu.compass.hdgQ)
        assertEquals(true, imu.compass.compassSaved)
        assertEquals(true, imu.compass.trusted)
        assertEquals(n, sender.sent.size)
        assertTrue(sender.sent.none { P.decodeFrame(it.second).type == P.KEY_RESET || P.decodeFrame(it.second).type == P.PAIR_OPEN })
    }

    @Test
    fun pairingRepairAndCompassNeverSendKeyReset() {
        ready()
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod(); pairAck(); keyAck()
        assertEquals(PairStep.PAIRED, step)
        model.repairDronePod()
        deskPair(1)
        pairReq(from = newPod)
        model.confirmPod()
        pairAck(from = newPod)
        keyAck(from = newPod)
        val pairedNow = model.snapshot().pairedPod!!
        assertEquals(newPod, pairedNow.node)
        val before = sender.sent.size
        model.onFrame(orientFrame(pairedNow.podId), meta(newPod))
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++podSeq, podId = pairedNow.podId, payload = health63)), meta(newPod))
        advance(1_000)
        assertEquals(before, sender.sent.size)
        model.startImuCalCompass()
        val (to, frame) = lastImuCal()
        assertEquals(newPod, to)
        assertEquals(P.IMU_CAL, frame.type)
        assertEquals(pairedNow.podId, frame.podId)
        assertEquals(P.IMUCAL_OP_SESSION, frame.payload[0].toInt() and 0xFF)
        assertEquals(2, frame.payload.size)
        val sentAfter = sender.sent.drop(before)
        assertTrue(sentAfter.none {
            val t = P.decodeFrame(it.second).type
            t == P.PAIR_OPEN || t == P.DESK_PAIR || t == P.PAIR_CONFIRM || t == P.KEY_RESET || t == P.KEY_SET
        })
        val tag = frame.payload[1].toInt() and 0xFF
        val open = P.parseImuCalAck(P.fromHex("0407000d0000000000000000000000f401341200")).copy(tag = tag)
        model.onFrame(P.decodeFrame(P.encodeFrame(P.IMU_CAL_ACK, seq = ++podSeq, podId = pairedNow.podId, flags = P.F_IS_ACK,
            payload = P.imuCalAckPayload(open))), meta(newPod))
        assertEquals(BtrxImuCal.CompassState.OPEN, imu.compass.state)
        val saved = P.parseImuCalAck(P.fromHex("040700350000000000000000000000f703341230")).copy(tag = tag)
        model.onFrame(P.decodeFrame(P.encodeFrame(P.IMU_CAL_ACK, seq = ++podSeq, podId = pairedNow.podId, flags = P.F_IS_ACK,
            payload = P.imuCalAckPayload(saved))), meta(newPod))
        assertEquals(BtrxImuCal.CompassState.SAVED, imu.compass.state)
        assertTrue(logs.any { it.contains("compass session result") })
        assertTrue(sender.sent.none { P.decodeFrame(it.second).type == P.KEY_RESET })
        assertEquals(P.ROLE_DRONE_IMU_FAULT, 4)
    }

    @Test
    fun role4IsADroneImuFaultAndNotADeskPod() {
        val report = P.parseRoleReport(P.fromHex("04030009020f01ddccbbaa0000000000000000a000"))
        assertFalse(P.isFaultedDronePodAppearingAsDesk(report))
        assertEquals("not a Desk Pod (role=4 (drone-imu-fault, fault=IMU but no cable peer))", P.notDeskPodReason(report))
        model.onLocalRoleReport(report)
        val s = model.snapshot()
        assertEquals(
            "Role: drone-imu-fault (hardware fault: IMU but no cable peer). This is a Drone Pod board, not a Desk Pod; it is not transmitting. Fix the IMU board or cable.",
            BtrxDeskPodText.roleLine(s),
        )
        assertEquals(PairStep.IDLE, s.pairing.step)
        assertNull(s.pairedPod)
        assertTrue(sender.sent.isEmpty())
        assertFalse(s.role!!.role == P.ROLE_DESK_POD)
    }

    // ---- per-pod keys (POD_KEYS, build 0x010F) ----

    private val otherNode = 0x11112222L

    private fun clearSent() {
        sender.sent.clear()
        sender.sentChannel.clear()
    }

    private fun podKeys(vararg pods: P.PodKey, flags: Int = 0, backlog: Boolean = false) {
        val payload = ByteArray(12 + 11 * pods.size)
        payload[0] = 1
        payload[1] = flags.toByte()
        payload[2] = 6
        payload[11] = pods.size.toByte()
        pods.forEachIndexed { i, e ->
            val o = 12 + 11 * i
            P.putU32(payload, o, e.node)
            payload[o + 4] = e.ch.toByte()
            P.putU32(payload, o + 5, e.keyId)
            payload[o + 9] = e.pendCh.toByte()
            payload[o + 10] = e.state.toByte()
        }
        model.onFrame(P.decodeFrame(P.encodeFrame(P.POD_KEYS, seq = ++deskSeq, podId = desk, payload = payload)), meta(desk, backlog))
    }

    private fun quietSnapshot() {
        val s = model.snapshot()
        assertEquals("", s.pairing.message)
        assertNull(s.filterMessage)
        assertNull(s.buttonNotice)
        assertNull(s.deskRestartNotice)
        assertFalse(logs.any { it.contains("Desk Pod full") || it.contains("Android") || it.contains("iOS") })
    }

    @Test
    fun onConfiguredAsksForTheKeyTableOnceAndDoesNotWait() {
        clearSent()
        model.attach(sender)
        model.onConfigured(desk)
        assertEquals(1, sender.sent.size)
        assertEquals(desk, sender.sent.single().first)
        assertEquals(0, sender.sentChannel.single())
        val f = P.decodeFrame(sender.sent.single().second)
        assertEquals(P.POD_KEYS, f.type)
        assertEquals(0, f.payload.size)
        assertEquals(0L, f.podId)
        advance(60_000)
        assertEquals(1, sender.sent.size)
    }

    @Test
    fun pairedPodCommandsUseItsChannelAndPairingStaysOnZero() {
        ready()
        model.restorePairedPod(paired018968())
        clearSent()
        assertTrue(model.sendTimePing(1, 1000))
        model.onFrame(steerFrame(src = 0x0102), meta(pod))
        model.muteSteeringSource()
        model.clearSteeringMutes()
        model.startImuCal()
        assertEquals(listOf(0, 0, 0, 0), sender.sentChannel)
        assertEquals(listOf(P.TIME_PING, P.STEER_MUTE, P.STEER_MUTE, P.IMU_CAL), sender.sent.map { P.decodeFrame(it.second).type })

        podKeys(P.PodKey(pod, 4, 0xA9D2CBC5L, 0, 0))
        clearSent()
        assertTrue(model.sendTimePing(2, 1000))
        model.muteSteeringSource()
        model.clearSteeringMutes()
        assertEquals(listOf(4, 4, 4), sender.sentChannel)

        podKeys(P.PodKey(pod, 3, 0xA9D2CBC5L, 5, 1))
        clearSent()
        assertTrue(model.sendTimePing(3, 1000))
        assertEquals(3, sender.sentChannel.single())

        clearSent()
        model.repairDronePod()
        assertEquals(0xFFFFFFFFL, sender.sent[0].first)
        assertEquals(P.PAIR_OPEN, P.decodeFrame(sender.sent[0].second).type)
        assertEquals(0, sender.sentChannel[0])
        assertEquals(desk, sender.sent[1].first)
        assertEquals(P.DESK_PAIR, P.decodeFrame(sender.sent[1].second).type)
        assertEquals(0, sender.sentChannel[1])
    }

    @Test
    fun pairConfirmStaysOnChannelZeroEvenWhenTheNodeIsInTheTable() {
        podKeys(P.PodKey(pod, 6, 1, 0, 0))
        model.startPairing(); deskPair(1); pairReq()
        clearSent()
        model.confirmPod()
        assertEquals(pod, sender.sent.single().first)
        assertEquals(P.PAIR_CONFIRM, P.decodeFrame(sender.sent.single().second).type)
        assertEquals(0, sender.sentChannel.single())
    }

    @Test
    fun aNewPodAndAMissingTableUseChannelZeroAndALaterTableReplacesTheWholeMap() {
        ready()
        model.restorePairedPod(paired018968())
        podKeys(P.PodKey(pod, 9, 0, 2, 2))
        clearSent()
        assertTrue(model.sendTimePing(1, 1))
        assertEquals(0, sender.sentChannel.single())

        podKeys(P.PodKey(otherNode, 5, 1, 0, 0))
        clearSent()
        assertTrue(model.sendTimePing(2, 2))
        assertEquals(0, sender.sentChannel.single())

        podKeys(P.PodKey(pod, 2, 1, 0, 0), P.PodKey(otherNode, 5, 1, 0, 0))
        clearSent()
        assertTrue(model.sendTimePing(3, 3))
        assertEquals(2, sender.sentChannel.single())
        podKeys(P.PodKey(pod, 7, 1, 0, 0))
        clearSent()
        assertTrue(model.sendTimePing(4, 4))
        assertEquals(7, sender.sentChannel.single())
        assertEquals(paired018968(), model.snapshot().pairedPod)
    }

    @Test
    fun theChannelMapClearsWhenTheLinkSessionEnds() {
        ready()
        model.restorePairedPod(paired018968())
        podKeys(P.PodKey(pod, 4, 1, 0, 0))
        clearSent()
        assertTrue(model.sendTimePing(1, 1))
        assertEquals(4, sender.sentChannel.single())
        model.detach(sender, "test")
        model.attach(sender)
        model.onConfigured(desk)
        assertEquals(desk, sender.sent.last().first)
        assertEquals(P.POD_KEYS, P.decodeFrame(sender.sent.last().second).type)
        assertEquals(0, sender.sentChannel.last())
        clearSent()
        assertTrue(model.sendTimePing(2, 2))
        assertEquals(0, sender.sentChannel.single())
    }

    @Test
    fun aPodMissingFromTheNextTableIsUnpairedAndCanPairAgain() {
        ready()
        model.restorePairedPod(paired018968(), listOf(0x0102))
        val savedBefore = savedLists.size
        podKeys(P.PodKey(pod, 4, 1, 0, 0))
        assertEquals(0, unpaired)
        podKeys()
        assertNull(model.snapshot().pairedPod)
        assertEquals(1, unpaired)
        assertEquals(savedBefore + 1, savedLists.size)
        assertEquals(emptyList<Int>(), savedLists.last())
        assertEquals(1, logs.count { it.contains("left the Desk Pod key table; unpaired in this app") })
        assertTrue(logs.any { it.contains("!018968be") })
        quietSnapshot()
        assertFalse(model.sendTimePing(1, 1))
        model.startPairing()
        assertEquals(PairStep.OPEN_WINDOW, step)
        deskPair(1); pairReq(); model.confirmPod(); pairAck(); keyAck()
        assertEquals(PairStep.PAIRED, step)
        assertEquals(pod, model.snapshot().pairedPod!!.node)
        clearSent()
        assertTrue(model.sendTimePing(2, 2))
        assertEquals(0, sender.sentChannel.single())
    }

    @Test
    fun aPodNeverListedOrOnlyPendingIsNotClearedByATableThatLacksIt() {
        ready()
        model.restorePairedPod(paired018968())
        podKeys()
        assertEquals(paired018968(), model.snapshot().pairedPod)
        assertEquals(0, unpaired)
        podKeys(P.PodKey(otherNode, 3, 1, 0, 0))
        podKeys(P.PodKey(otherNode, 3, 1, 0, 0))
        assertEquals(paired018968(), model.snapshot().pairedPod)
        assertEquals(0, unpaired)

        model.forgetPairedPod()
        model.restorePairedPod(paired018968())
        val u = unpaired
        podKeys(P.PodKey(pod, 6, 0, 2, 2))
        clearSent()
        assertTrue(model.sendTimePing(1, 1))
        assertEquals(0, sender.sentChannel.single())
        podKeys()
        assertEquals(paired018968(), model.snapshot().pairedPod)
        assertEquals(u, unpaired)

        podKeys(P.PodKey(pod, 0, 1, 0, 0))
        podKeys()
        assertNull(model.snapshot().pairedPod)
        assertEquals(u + 1, unpaired)
        quietSnapshot()
    }

    @Test
    fun droppingAPodThatIsNotThePairedOneOnlyChangesTheMap() {
        ready()
        model.restorePairedPod(paired018968())
        podKeys(P.PodKey(pod, 2, 1, 0, 0), P.PodKey(otherNode, 5, 1, 0, 1))
        val u = unpaired
        podKeys(P.PodKey(pod, 2, 1, 0, 0))
        assertEquals(paired018968(), model.snapshot().pairedPod)
        assertEquals(u, unpaired)
        assertFalse(logs.any { it.contains("left the Desk Pod key table") })
        quietSnapshot()
        clearSent()
        assertTrue(model.sendTimePing(1, 1))
        assertEquals(2, sender.sentChannel.single())
    }

    @Test
    fun aMalformedKeyTableIsIgnoredAndLeavesTheMap() {
        ready()
        model.restorePairedPod(paired018968())
        podKeys(P.PodKey(pod, 4, 1, 0, 0))
        val bad = P.encodeFrame(P.POD_KEYS, seq = ++deskSeq, podId = desk, payload = P.fromHex("020006000000000000000000"))
        model.onFrame(P.decodeFrame(bad), meta(desk))
        assertTrue(logs.any { it.startsWith("W POD_KEYS ignored:") })
        assertEquals(paired018968(), model.snapshot().pairedPod)
        clearSent()
        assertTrue(model.sendTimePing(1, 1))
        assertEquals(4, sender.sentChannel.single())
        val before = sender.sentChannel.single()
        podKeys(P.PodKey(pod, 9, 1, 0, 0), backlog = true)
        model.onFrame(P.decodeFrame(P.encodeFrame(P.POD_KEYS, seq = ++deskSeq, podId = 0x99L, payload = P.fromHex("010006000000000000000000"))), meta(0x99L))
        clearSent()
        assertTrue(model.sendTimePing(2, 2))
        assertEquals(before, sender.sentChannel.single())
        podKeys(P.PodKey(pod, 1, 1, 0, 0), flags = 0x02)
        assertFalse(logs.any { it.contains("Desk Pod full") })
        clearSent()
        assertTrue(model.sendTimePing(3, 3))
        assertEquals(1, sender.sentChannel.single())
    }

    // ---- RC-24b: the Desk Pod table adopts the paired pod; the saved pref is only a hint ----

    private val podIdA = 0x45D35AF0L
    private val podIdB = 0x11111111L

    private fun hear(node: Long, podId: Long) {
        model.onFrame(P.decodeFrame(P.encodeFrame(P.DETECT, seq = ++podSeq, podId = podId, payload = byteArrayOf(0))), meta(node))
    }

    private fun confirmedHealth(node: Long, podId: Long, confirmed: Int = 1, backlog: Boolean = false) {
        val payload = ByteArray(30)
        payload[8] = confirmed.toByte()
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++podSeq, podId = podId, payload = payload)), meta(node, backlog))
    }

    private fun adopted(node: Long, podId: Long, devA: Long = 0L, devB: Long = 0L) =
        BtrxDeskPodModel.PairedPod(node, podId, devA, devB)

    /** Adoption sends SCAN_CFG, and the mute-session clear that RC-32 no longer drops on the first reset. */
    private fun assertOnlyScanCfg() {
        assertTrue(sender.sent.isNotEmpty())
        assertTrue(sender.sent.all {
            val t = P.decodeFrame(it.second).type
            t == P.SCAN_CFG || t == P.STEER_MUTE
        })
        assertTrue(sender.sent.any { P.decodeFrame(it.second).type == P.SCAN_CFG })
    }

    private fun assertNoAdoptionFrames() {
        assertTrue(sender.sent.none {
            val t = P.decodeFrame(it.second).type
            t == P.PAIR_OPEN || t == P.DESK_PAIR || t == P.PAIR_CONFIRM || t == P.KEY_RESET || t == P.KEY_SET
        })
    }

    @Test
    fun aPodKeysRowThatHasBeenHeardIsAdoptedAndSendsNothing() {
        ready()
        clearSent()
        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 4, 1, 0, 0))
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)
        assertOnlyScanCfg()
        assertEquals(1, paired.size)
        assertNoAdoptionFrames()
    }

    @Test
    fun adoptionWaitsForTheFrameWhenTheTableArrivesFirst() {
        ready()
        clearSent()
        podKeys(P.PodKey(pod, 4, 1, 0, 0))
        assertNull(model.snapshot().pairedPod)
        hear(pod, podIdA)
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)
        assertOnlyScanCfg()
    }

    @Test
    fun adoptionWaitsForTheTableWhenTheFrameArrivesFirst() {
        ready()
        clearSent()
        hear(pod, podIdA)
        assertNull(model.snapshot().pairedPod)
        podKeys(P.PodKey(pod, 4, 1, 0, 0))
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)
        assertOnlyScanCfg()
    }

    @Test
    fun aZeroPodIdDoesNotAdoptUntilAHeaderCarriesOne() {
        ready()
        hear(pod, 0L)
        podKeys(P.PodKey(pod, 1, 1, 0, 0))
        assertNull(model.snapshot().pairedPod)
        hear(pod, podIdA)
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)
    }

    @Test
    fun aState2RowIsNotAdopted() {
        ready()
        clearSent()
        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 6, 1, 0, 2))
        assertNull(model.snapshot().pairedPod)
        assertTrue(sender.sent.isEmpty())
    }

    @Test
    fun theMostRecentlyHeardPairedRowIsAdoptedAndATieTakesTheLowerNode() {
        ready()
        hear(pod, podIdA)
        now += 1_000
        hear(otherNode, podIdB)
        podKeys(P.PodKey(pod, 1, 1, 0, 0), P.PodKey(otherNode, 2, 1, 0, 1))
        assertEquals(adopted(otherNode, podIdB), model.snapshot().pairedPod)

        podKeys()
        assertNull(model.snapshot().pairedPod)
        model.detach(sender, "reset")
        model.attach(sender)
        model.onConfigured(desk)
        ready()
        val tie = now
        hear(otherNode, podIdB)
        now = tie
        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 1, 1, 0, 0), P.PodKey(otherNode, 2, 1, 0, 1))
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)
    }

    @Test
    fun aRowThatHasNotBeenHeardIsSkipped() {
        ready()
        hear(otherNode, podIdB)
        podKeys(P.PodKey(pod, 1, 1, 0, 0), P.PodKey(otherNode, 2, 1, 0, 1))
        assertEquals(adopted(otherNode, podIdB), model.snapshot().pairedPod)
    }

    @Test
    fun adoptionDoesNotRunDuringPairingAndDoesNotReplaceAPairedPod() {
        ready()
        model.startPairing()
        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 1, 1, 0, 0))
        assertNull(model.snapshot().pairedPod)
        assertEquals(PairStep.OPEN_WINDOW, step)
        model.cancelPairing()

        clearSent()
        model.restorePairedPod(paired018968())
        hear(otherNode, podIdB)
        podKeys(P.PodKey(otherNode, 3, 1, 0, 0))
        assertEquals(paired018968(), model.snapshot().pairedPod)
        assertTrue(sender.sent.isEmpty())
    }

    @Test
    fun imuAndCompassStayOffUntilAdoptionOnAReadyLink() {
        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 1, 1, 0, 0))
        assertNull(model.snapshot().pairedPod)
        clearSent()
        model.startImuCal()
        assertEquals("No Drone Pod is paired. Pair it first.", model.snapshot().imuCal!!.message)
        model.startImuCalCompass()
        assertEquals("No Drone Pod is paired. Pair it first.", model.snapshot().imuCal!!.message)
        assertEquals(2, logs.count { it.contains("No Drone Pod is paired. Pair it first.") })
        assertTrue(sender.sent.none { P.decodeFrame(it.second).type == P.IMU_CAL })

        ready()
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)
        clearSent()
        model.startImuCal()
        val frame = P.decodeFrame(sender.sent.single().second)
        assertEquals(P.IMU_CAL, frame.type)
        assertEquals(podIdA, frame.podId)
        assertEquals(pod, sender.sent.single().first)
    }

    @Test
    fun imuStartsAfterAdoptionWithNoSavedPref() {
        ready()
        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 2, 1, 0, 0))
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)
        clearSent()
        model.startImuCalCompass()
        val frame = P.decodeFrame(sender.sent.single().second)
        assertEquals(P.IMU_CAL, frame.type)
        assertEquals(P.IMUCAL_OP_SESSION, frame.payload[0].toInt() and 0xFF)
    }

    @Test
    fun oneConfirmedHealthIsAdoptedUntilATableTakesOver() {
        ready()
        clearSent()
        confirmedHealth(pod, podIdA)
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)
        assertOnlyScanCfg()
        assertTrue(logs.any { it.contains("from confirmed HEALTH") })

        hear(otherNode, podIdB)
        podKeys(P.PodKey(otherNode, 5, 1, 0, 0))
        assertEquals(adopted(otherNode, podIdB), model.snapshot().pairedPod)
        assertTrue(logs.any { it.contains("POD_KEYS does not list") })
        assertNoAdoptionFrames()
    }

    @Test
    fun twoConfirmedHealthsAdoptNoneAndUnconfirmedOrBacklogHealthDoesNot() {
        ready()
        clearSent()
        confirmedHealth(pod, podIdA)
        confirmedHealth(otherNode, podIdB)
        assertNull(model.snapshot().pairedPod)
        assertTrue(logs.any { it.contains("more than one confirmed Drone Pod") })
        assertTrue(sender.sent.all {
            val t = P.decodeFrame(it.second).type
            t == P.SCAN_CFG || t == P.STEER_MUTE
        })

        model.detach(sender, "reset")
        model.attach(sender)
        model.onConfigured(desk)
        ready()
        clearSent()
        confirmedHealth(pod, podIdA, confirmed = 0)
        assertNull(model.snapshot().pairedPod)
        confirmedHealth(pod, 0L)
        assertNull(model.snapshot().pairedPod)
        confirmedHealth(pod, podIdA, backlog = true)
        assertNull(model.snapshot().pairedPod)
        assertTrue(sender.sent.none { P.decodeFrame(it.second).type == P.PAIR_CONFIRM })
    }

    @Test
    fun aTableThatConfirmsTheHealthPodKeepsItAndALaterMissClearsIt() {
        ready()
        confirmedHealth(pod, podIdA)
        podKeys(P.PodKey(pod, 3, 1, 0, 0))
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)
        val u = unpaired
        podKeys()
        assertNull(model.snapshot().pairedPod)
        assertEquals(u + 1, unpaired)
    }

    @Test
    fun aPodSeenInTheTableThenMissingIsClearedAndAnotherHeardPodIsAdopted() {
        ready()
        hear(pod, podIdA)
        now += 1_000
        hear(otherNode, podIdB)
        podKeys(P.PodKey(pod, 1, 1, 0, 0), P.PodKey(otherNode, 2, 1, 0, 1))
        assertEquals(adopted(otherNode, podIdB), model.snapshot().pairedPod)
        val u = unpaired
        podKeys(P.PodKey(pod, 4, 1, 0, 0))
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)
        assertEquals(u + 1, unpaired)
        assertTrue(logs.any { it.contains("left the Desk Pod key table") })
    }

    @Test
    fun aPodDroppedWhileTheLinkWasDownIsClearedByTheFirstTable() {
        ready()
        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 1, 1, 0, 0))
        assertNotNull(model.snapshot().pairedPod)
        model.detach(sender, "blip")
        model.attach(sender)
        model.onConfigured(desk)
        ready()
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)
        podKeys()
        assertNull(model.snapshot().pairedPod)
    }

    @Test
    fun theSameDeskPodReconnectKeepsThePodAndADifferentDeskPodClearsIt() {
        ready()
        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 1, 1, 0, 0))
        val adoptedPod = model.snapshot().pairedPod
        model.detach(sender, "blip")
        model.attach(sender)
        model.onConfigured(desk)
        assertEquals(adoptedPod, model.snapshot().pairedPod)

        val u = unpaired
        model.onConfigured(0x11223344L)
        assertNull(model.snapshot().pairedPod)
        assertEquals(u + 1, unpaired)
        assertTrue(logs.any { it.contains("was paired through Desk Pod !66c842ca") })
    }

    @Test
    fun forgetIsNotAdoptedAgainUntilTheLinkSessionEndsOrLookForDeskPods() {
        ready()
        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 1, 1, 0, 0))
        model.forgetPairedPod()
        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 1, 1, 0, 0))
        assertNull(model.snapshot().pairedPod)
        assertTrue(logs.any { it.contains("unpaired in this app") })

        model.onLookForDeskPods()
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)

        model.forgetPairedPod()
        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 1, 1, 0, 0))
        assertNull(model.snapshot().pairedPod)
        model.detach(sender, "blip")
        model.attach(sender)
        model.onConfigured(desk)
        ready()
        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 1, 1, 0, 0))
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)
    }

    @Test
    fun commitSetsPairedViaAndTheNextListingTableSetsTheSeenFlag() {
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod(); pairAck(); keyAck()
        val committed = model.snapshot().pairedPod!!
        assertEquals(pod, committed.node)
        podKeys()
        assertEquals(committed, model.snapshot().pairedPod)
        podKeys(P.PodKey(pod, 4, 1, 0, 0))
        assertEquals(committed, model.snapshot().pairedPod)
        podKeys()
        assertNull(model.snapshot().pairedPod)

        model.startPairing(); deskPair(1); pairReq(); model.confirmPod(); pairAck(); keyAck()
        assertNotNull(model.snapshot().pairedPod)
        model.detach(sender, "blip")
        model.attach(sender)
        model.onConfigured(desk)
        assertNotNull(model.snapshot().pairedPod)
        val u = unpaired
        model.onConfigured(0x99AABBCCL)
        assertNull(model.snapshot().pairedPod)
        assertEquals(u + 1, unpaired)
    }

    @Test
    fun aSavedPrefStaysAHintUntilTheSameNodeIsAdopted() {
        val hinted = BtrxDeskPodModel.PairedPod(pod, podIdA, 0x4C8C125BL, 0x351C2971L)
        model.rememberPairedHint(hinted, listOf(0x148C, 0, 0x10000, 7))
        assertNull(model.snapshot().pairedPod)
        assertTrue(model.snapshot().savedIgnores.isEmpty())
        ready()
        model.startImuCal()
        assertEquals("No Drone Pod is paired. Pair it first.", model.snapshot().imuCal!!.message)

        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 1, 1, 0, 0))
        assertEquals(hinted, model.snapshot().pairedPod)
        assertEquals(listOf(7, 0x148C), model.snapshot().savedIgnores)
        assertEquals(hinted, paired.last())

        model.forgetPairedPod()
        model.rememberPairedHint(BtrxDeskPodModel.PairedPod(pod, 1L, 2L, 3L), listOf(9))
        model.onLookForDeskPods()
        hear(pod, podIdA)
        podKeys(P.PodKey(pod, 1, 1, 0, 0))
        assertEquals(adopted(pod, podIdA), model.snapshot().pairedPod)
        assertEquals(listOf(9), model.snapshot().savedIgnores)
    }

    @Test
    fun emptyKeyTableStillAdoptsTheFirstConfirmedHealth() {
        ready()
        clearSent()
        podKeys()
        hear(0x4A5CBDB0L, 0x6C43C883L)
        confirmedHealth(0x4A5CBDB0L, 0x6C43C883L)
        assertEquals(adopted(0x4A5CBDB0L, 0x6C43C883L), model.snapshot().pairedPod)
        assertTrue(logs.any { it.contains("from confirmed HEALTH") })
        podKeys()
        assertEquals(adopted(0x4A5CBDB0L, 0x6C43C883L), model.snapshot().pairedPod)
    }

    @Test
    fun confirmedHealthBeforeTheDeskNodeIsKnownIsKeptUntilConfigureOrReady() {
        val lines = mutableListOf<String>()
        val got = mutableListOf<BtrxDeskPodModel.PairedPod>()
        val fresh = BtrxDeskPodModel(
            object : BtrxClient.Logger {
                override fun info(message: String) { lines += message }
                override fun warn(message: String) { lines += "W $message" }
            },
            clock = { now },
            onPaired = { got += it },
        )
        val link = FakeSender()
        fresh.attach(link)
        fresh.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
        val payload = ByteArray(30)
        payload[8] = 1
        fresh.onFrame(
            P.decodeFrame(P.encodeFrame(P.HEALTH, seq = 1, podId = 0x6C43C883L, payload = payload)),
            BtrxClient.RadioMeta(0x4A5CBDB0L, 0xFFFFFFFFL, -40, 8f, now, false),
        )
        assertNull(fresh.snapshot().pairedPod)
        fresh.onConfigured(desk)
        assertEquals(adopted(0x4A5CBDB0L, 0x6C43C883L), fresh.snapshot().pairedPod)
        assertEquals(1, got.size)
        assertTrue(lines.any { it.contains("from confirmed HEALTH") })

        val later = BtrxDeskPodModel(
            object : BtrxClient.Logger {
                override fun info(message: String) {}
                override fun warn(message: String) {}
            },
            clock = { now },
        )
        val link2 = FakeSender()
        later.attach(link2)
        later.onConfigured(desk)
        later.onFrame(
            P.decodeFrame(P.encodeFrame(P.HEALTH, seq = 1, podId = 0x6C43C883L, payload = payload)),
            BtrxClient.RadioMeta(0x4A5CBDB0L, 0xFFFFFFFFL, -40, 8f, now, false),
        )
        assertNull(later.snapshot().pairedPod)
        later.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
        assertEquals(adopted(0x4A5CBDB0L, 0x6C43C883L), later.snapshot().pairedPod)
    }

    @Test
    fun savedHintAdoptsOnTheFirstLiveFrame() {
        val hinted = BtrxDeskPodModel.PairedPod(pod, podIdA, 0x4C8C125BL, 0x351C2971L)
        model.rememberPairedHint(hinted, listOf(7))
        ready()
        clearSent()
        hear(pod, podIdA)
        assertEquals(hinted, model.snapshot().pairedPod)
        assertTrue(logs.any { it.contains("from saved hint") })
        assertEquals(listOf(7), model.snapshot().savedIgnores)
        podKeys()
        assertEquals(hinted, model.snapshot().pairedPod)
    }

    // ---- RC-26: acceptance lasts the process; dropouts of that Desk Pod ----

    private val deskMac = "AA:BB:CC:DD:EE:01"
    private val pacific = ZoneId.of("America/Los_Angeles")

    private fun seenPod(id: String = deskMac) = listOf(BtrxDeskPodChoice.Candidate(id, -50))

    private fun offer(id: String = deskMac) {
        model.offerDeskPods(seenPod(id), emptyMap(), emptyMap(), null, now)
    }

    private fun link(phase: BtrxDeskPodModel.LinkPhase, failure: String? = null, detail: String = "", kind: BtrxDeskPodModel.LinkKind = BtrxDeskPodModel.LinkKind.BLUETOOTH, paused: Boolean = false) {
        model.setLink(BtrxDeskPodModel.LinkStatus(kind, phase, detail, lastFailure = failure), paused)
    }

    @Test
    fun yesSurvivesADropoutAndDoesNotAskAgain() {
        offer()
        assertEquals(BtrxDeskPodChoice.Phase.ASKING, model.snapshot().deskChoicePhase)
        model.answerDeskPod(BtrxDeskPodChoice.Answer.Yes)
        link(BtrxDeskPodModel.LinkPhase.READY)
        val at = ZonedDateTime.of(2026, 12, 4, 9, 58, 0, 0, pacific).toInstant().toEpochMilli()
        now = at
        link(BtrxDeskPodModel.LinkPhase.RETRY_WAIT, "disconnected (status 147)")
        var s = model.snapshot()
        assertEquals(BtrxDeskPodChoice.Phase.APPROVED, s.deskChoicePhase)
        assertNull(s.deskPodChoice)
        assertEquals(0, s.deskLinkDropCount)
        assertEquals("disconnected (status 147)", s.deskLinkDrops.single().cause)
        offer("11:22:33:44:55:66")
        assertNull(model.snapshot().deskPodChoice)
        now = at + 6_000
        link(BtrxDeskPodModel.LinkPhase.READY)
        s = model.snapshot()
        assertEquals(1, s.deskLinkDropCount)
        assertEquals(BtrxDeskPodChoice.Phase.APPROVED, s.deskChoicePhase)
        assertEquals(
            "Desk Pod link dropped 1 time this session, last at 9:58 AM for 6 s",
            BtrxDeskPodText.deskLinkDropLine(s, pacific),
        )
        assertTrue(logs.contains("Desk Pod link dropped (disconnected (status 147))"))
        assertTrue(logs.contains("Desk Pod link recovered after 6 s (disconnected (status 147)); 1 drop(s) this session"))
    }

    @Test
    fun detachReasonIsTheCauseWhenTheLinkStatusHasNone() {
        offer(); model.answerDeskPod(BtrxDeskPodChoice.Answer.Yes)
        link(BtrxDeskPodModel.LinkPhase.READY)
        model.detach(sender, "disconnected (status 19)")
        link(BtrxDeskPodModel.LinkPhase.RETRY_WAIT)
        assertEquals("disconnected (status 19)", model.snapshot().deskLinkDrops.single().cause)
    }

    @Test
    fun noAndLookForAndForgetResetTheChoiceAndTheDrops() {
        offer()
        model.answerDeskPod(BtrxDeskPodChoice.Answer.No)
        assertEquals(BtrxDeskPodChoice.Phase.DECLINED, model.snapshot().deskChoicePhase)
        offer()
        assertNull(model.snapshot().deskPodChoice)
        assertEquals(BtrxDeskPodChoice.Phase.DECLINED, model.snapshot().deskChoicePhase)

        model.resetDeskChoice()
        offer()
        assertNotNull(model.snapshot().deskPodChoice)
        model.answerDeskPod(BtrxDeskPodChoice.Answer.Yes)
        link(BtrxDeskPodModel.LinkPhase.READY)
        link(BtrxDeskPodModel.LinkPhase.RETRY_WAIT, "timeout")
        link(BtrxDeskPodModel.LinkPhase.READY)
        assertEquals(1, model.snapshot().deskLinkDropCount)
        model.resetDeskChoice()
        assertEquals(BtrxDeskPodChoice.Phase.NOT_ASKED, model.snapshot().deskChoicePhase)
        assertEquals(0, model.snapshot().deskLinkDropCount)
        assertTrue(model.snapshot().deskLinkDrops.isEmpty())
        offer()
        assertEquals(BtrxDeskPodChoice.Phase.ASKING, model.snapshot().deskChoicePhase)
    }

    @Test
    fun bluetoothSwitchOffKeepsApprovalPairedPodAndDropHistory() {
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, 1, 2, 3))
        offer(); model.answerDeskPod(BtrxDeskPodChoice.Answer.Yes)
        link(BtrxDeskPodModel.LinkPhase.READY)
        link(BtrxDeskPodModel.LinkPhase.RETRY_WAIT, "timeout")
        now += 1_000
        link(BtrxDeskPodModel.LinkPhase.READY)
        link(BtrxDeskPodModel.LinkPhase.OFF, detail = "Bluetooth link is off.")
        var s = model.snapshot()
        assertEquals(BtrxDeskPodChoice.Phase.APPROVED, s.deskChoicePhase)
        assertNull(s.deskPodChoice)
        assertEquals(1, s.deskLinkDropCount)
        assertNotNull(s.pairedPod)
        link(BtrxDeskPodModel.LinkPhase.SCANNING)
        link(BtrxDeskPodModel.LinkPhase.READY)
        s = model.snapshot()
        assertEquals(1, s.deskLinkDropCount)
        assertEquals(BtrxDeskPodChoice.Phase.APPROVED, s.deskChoicePhase)
        offer("11:22:33:44:55:66")
        assertNull(model.snapshot().deskPodChoice)
    }

    @Test
    fun usbPauseIsNotADropout() {
        offer(); model.answerDeskPod(BtrxDeskPodChoice.Answer.Yes)
        link(BtrxDeskPodModel.LinkPhase.READY)
        link(BtrxDeskPodModel.LinkPhase.CONFIGURING, detail = "Attached by USB.", kind = BtrxDeskPodModel.LinkKind.USB, paused = true)
        link(BtrxDeskPodModel.LinkPhase.READY, detail = "Attached by USB.", kind = BtrxDeskPodModel.LinkKind.USB, paused = true)
        link(BtrxDeskPodModel.LinkPhase.READY)
        assertEquals(0, model.snapshot().deskLinkDropCount)
        assertTrue(model.snapshot().deskLinkDrops.isEmpty())
        assertEquals(BtrxDeskPodChoice.Phase.APPROVED, model.snapshot().deskChoicePhase)
    }

    @Test
    fun adapterOffWhileApprovedIsADropoutAndALaterPhaseKeepsTheCause() {
        offer(); model.answerDeskPod(BtrxDeskPodChoice.Answer.Yes)
        link(BtrxDeskPodModel.LinkPhase.READY)
        link(BtrxDeskPodModel.LinkPhase.UNAVAILABLE, "Bluetooth is off.", "Bluetooth is off.")
        link(BtrxDeskPodModel.LinkPhase.CONNECTING, "connection timed out")
        val drop = model.snapshot().deskLinkDrops.single()
        assertEquals("adapter off", drop.cause)
        assertNull(drop.endedMs)
        assertEquals(0, model.snapshot().deskLinkDropCount)
    }

    // ---- RC-28 active Bluetooth scanning ----

    private val scanPod = BtrxDeskPodModel.PairedPod(pod, pairedPodId, 0x4C8C125BL, 0x351C2971L)

    private fun scanCfgs() = sender.sent.map { P.decodeFrame(it.second) }.filter { it.type == P.SCAN_CFG }

    private fun ackScan(active: Boolean, result: Int = 0, flags: Int = P.F_IS_ACK, from: Long = pod) {
        val payload = BtrxScan.cfgPayload(active) + result.toByte()
        model.onFrame(P.decodeFrame(P.encodeFrame(P.SCAN_CFG_ACK, seq = ++podSeq, podId = pairedPodId, flags = flags, payload = payload)), meta(from))
    }

    private fun healthScan(scanning: Int, keyState: Int?) {
        val payload = ByteArray(if (keyState == null) 30 else 60)
        payload[29] = scanning.toByte()
        if (keyState != null) payload[59] = keyState.toByte()
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++podSeq, podId = pairedPodId, payload = payload)), meta(pod))
    }

    @Test fun setActiveScanPersistsAndLogs() {
        val saved = mutableListOf<Boolean>()
        val lines = mutableListOf<String>()
        val local = BtrxDeskPodModel(
            object : BtrxClient.Logger {
                override fun info(message: String) { lines += message }
                override fun warn(message: String) { lines += "W $message" }
            },
            clock = { now },
            onActiveScanChanged = { saved += it },
        )
        assertTrue(local.snapshot().activeScanRequested)
        assertEquals(BtrxScan.MODE_UNKNOWN, local.snapshot().scanStatusText)
        val out = FakeSender()
        local.attach(out)
        local.onConfigured(desk)
        local.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
        local.restorePairedPod(scanPod)
        out.sent.clear(); lines.clear()
        local.setActiveScan(false)
        assertEquals(listOf(false), saved)
        assertTrue(lines.any { it == "Active Bluetooth scanning: off (setting)" })
        assertTrue(lines.any { it.contains("tx SCAN_CFG scan_mode=passive (setting changed)") })
        val frame = out.sent.map { P.decodeFrame(it.second) }.single { it.type == P.SCAN_CFG }
        assertArrayEquals(BtrxScan.cfgPayload(false), frame.payload)
        assertEquals(pod, out.sent.last().first)
        assertEquals(0, out.sentChannel.last())
    }

    @Test fun setActiveScanSendsWhenReady() {
        ready()
        model.restorePairedPod(scanPod)
        sender.sent.clear(); logs.clear()
        model.setActiveScan(false)
        assertEquals(1, scanCfgs().size)
        assertArrayEquals(BtrxScan.cfgPayload(false), scanCfgs().single().payload)
        assertTrue(logs.any { it.contains("tx SCAN_CFG scan_mode=passive (setting changed)") })
        assertNull(model.snapshot().scanWarning)
    }

    @Test fun setActiveScanStaysPendingUntilTheLinkIsReady() {
        model.restorePairedPod(scanPod)
        sender.sent.clear(); logs.clear()
        model.setActiveScan(false)
        assertTrue(scanCfgs().isEmpty())
        assertEquals(BtrxScan.WAITING_FOR_LINK, model.snapshot().scanStatusText)
        assertTrue(logs.any { it == "Active Bluetooth scanning: off (setting)" })
        ready()
        assertArrayEquals(BtrxScan.cfgPayload(false), scanCfgs().single().payload)
        assertTrue(logs.any { it.contains("tx SCAN_CFG scan_mode=passive (link ready)") })
    }

    @Test fun adoptingAPodSendsActiveScan() {
        ready()
        sender.sent.clear(); logs.clear()
        model.startPairing(); deskPair(1); pairReq(); model.confirmPod(); pairAck(); keyAck()
        assertEquals(PairStep.PAIRED, model.snapshot().pairing.step)
        assertTrue(logs.any { it.contains("tx SCAN_CFG scan_mode=active (pod adopted)") })
        assertEquals(model.snapshot().pairedPod!!.podId, scanCfgs().last().podId)
    }

    @Test fun scanAckOkClearsTheWarningAndAChangeIsLogged() {
        ready(); model.restorePairedPod(scanPod); sender.sent.clear(); logs.clear()
        model.setActiveScan(false)
        model.dismissScanWarning()
        ackScan(active = false, result = 1)
        assertNull(model.snapshot().scanWarning)
        assertTrue(logs.any { it.contains("rx SCAN_CFG_ACK scan_mode=passive applied-with-change") })
        ackScan(active = false)
        assertTrue(logs.any { it.contains("rx SCAN_CFG_ACK scan_mode=passive ok") })
    }

    @Test fun refusedScanAckWarnsAndDoesNotRetry() {
        ready(); model.restorePairedPod(scanPod); sender.sent.clear()
        model.setActiveScan(false)
        ackScan(active = false, flags = P.F_IS_ACK or P.F_ERROR)
        assertEquals(BtrxScan.WARN_REFUSED, model.snapshot().scanWarning)
        val n = scanCfgs().size
        advance(BtrxDeskPodModel.SCAN_ACK_TIMEOUT_MS)
        assertEquals(n, scanCfgs().size)
        assertEquals(BtrxScan.WARN_REFUSED, model.snapshot().scanWarning)
    }

    @Test fun missingScanAckRetriesOnceThenWarns() {
        ready(); model.restorePairedPod(scanPod); sender.sent.clear(); logs.clear()
        model.setActiveScan(false)
        val n = scanCfgs().size
        advance(BtrxDeskPodModel.SCAN_ACK_TIMEOUT_MS)
        assertEquals(n + 1, scanCfgs().size)
        assertTrue(logs.any { it.contains("tx SCAN_CFG scan_mode=passive (retry)") })
        assertNull(model.snapshot().scanWarning)
        advance(BtrxDeskPodModel.SCAN_ACK_TIMEOUT_MS)
        assertEquals(n + 1, scanCfgs().size)
        assertEquals(BtrxScan.WARN_NO_ACK, model.snapshot().scanWarning)
    }

    @Test fun healthMismatchResendsOnceThenWarns() {
        model.restorePairedPod(scanPod)
        ready()
        ackScan(active = true)
        logs.clear(); sender.sent.clear()
        healthScan(scanning = 1, keyState = 0x03)
        assertTrue(logs.any { it == "Drone Pod scan mode: passive (HEALTH key_state)" })
        assertTrue(logs.any { it.contains("tx SCAN_CFG scan_mode=active (health mismatch)") })
        assertEquals(1, scanCfgs().size)
        assertNull(model.snapshot().scanWarning)
        ackScan(active = true)
        healthScan(scanning = 1, keyState = 0x03)
        assertEquals(BtrxScan.WARN_MISMATCH_PASSIVE, model.snapshot().scanWarning)
        assertEquals(BtrxScan.MODE_MISMATCH_ACTIVE_ASKED, model.snapshot().scanStatusText)
        assertEquals(1, logs.count { it == "Drone Pod scan mode: passive (HEALTH key_state)" })
    }

    @Test fun notScanningNeverWarns() {
        model.restorePairedPod(scanPod)
        ready()
        ackScan(active = true)
        logs.clear()
        healthScan(scanning = 0, keyState = 0x07)
        healthScan(scanning = 0, keyState = 0x07)
        assertNull(model.snapshot().scanWarning)
        assertEquals(BtrxScan.MODE_NOT_SCANNING, model.snapshot().scanStatusText)
        assertEquals(1, logs.count { it == "Drone Pod scan mode: not scanning (HEALTH key_state)" })
        healthScan(scanning = 1, keyState = null)
        assertEquals(BtrxScan.MODE_UNKNOWN, model.snapshot().scanStatusText)
        assertNull(model.snapshot().scanWarning)
    }

    @Test fun dismissAndALaterSuccessAndForgetClearTheScanWarning() {
        ready(); model.restorePairedPod(scanPod)
        model.setActiveScan(false)
        ackScan(active = false, flags = P.F_IS_ACK or P.F_ERROR)
        assertEquals(BtrxScan.WARN_REFUSED, model.snapshot().scanWarning)
        model.dismissScanWarning()
        assertNull(model.snapshot().scanWarning)

        sender.sent.clear()
        model.setActiveScan(false)
        advance(BtrxDeskPodModel.SCAN_ACK_TIMEOUT_MS)
        advance(BtrxDeskPodModel.SCAN_ACK_TIMEOUT_MS)
        assertEquals(BtrxScan.WARN_NO_ACK, model.snapshot().scanWarning)
        ackScan(active = false)
        assertNull(model.snapshot().scanWarning)

        ackScan(active = false, flags = P.F_IS_ACK or P.F_ERROR)
        assertEquals(BtrxScan.WARN_REFUSED, model.snapshot().scanWarning)
        model.forgetPairedPod()
        assertNull(model.snapshot().scanWarning)
        assertEquals(BtrxScan.MODE_UNKNOWN, model.snapshot().scanStatusText)
        assertFalse(model.snapshot().activeScanRequested)
    }

    @Test fun linkLostWhileAScanSendIsPendingDoesNotWarn() {
        model.restorePairedPod(scanPod)
        ready()
        assertTrue(scanCfgs().isNotEmpty())
        assertNull(model.snapshot().scanWarning)
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.RETRY_WAIT))
        assertNull(model.snapshot().scanWarning)
        assertEquals(BtrxScan.WAITING_FOR_LINK, model.snapshot().scanStatusText)
        val n = scanCfgs().size
        ready()
        assertEquals(n + 1, scanCfgs().size)
        assertTrue(logs.any { it.contains("tx SCAN_CFG scan_mode=active (link ready)") })
        assertNull(model.snapshot().scanWarning)
    }
}
