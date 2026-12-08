package org.ncssar.rid2caltopo.btrx

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/**
 * Ignore -> Scan clears saved rows and queues STEER_MUTE op 4. Hide… rules and session
 * keys stay. Same-mode, snapshot, and reconnect do not clear.
 */
class BtrxScanIgnoreClearTest {
    @Before fun startInIgnore() {
        BtrxManager.setListenMode(BtrxRc35.ListenMode.IGNORE)
        BtrxManager.restoreRc33Ignores()
    }

    @After fun restoreListen() {
        BtrxManager.setListenMode(BtrxRc35.ListenMode.IGNORE)
        BtrxManager.restoreRc33Ignores()
    }

    @Test fun ignoreToScanClearsSavedRowsKeepsRulesAndSessionIgnores() {
        BtrxManager.toggleIgnoreRule(BtrxRc33.RULE_HIDE_APPLE)
        val saved = src(7, 0x148C)
        val logical = src(8, 0, logical = 5)
        val session = src(99, 0)
        BtrxManager.ignoreSignalRow(saved, listOf(saved))
        BtrxManager.ignoreSignalRow(logical, listOf(logical))
        BtrxManager.ignoreSignalRow(session, listOf(session))
        assertTrue(BtrxManager.ignores.value.rows.isNotEmpty())
        assertTrue(99L in BtrxManager.ignores.value.sessionKeys)

        BtrxManager.setListenMode(BtrxRc35.ListenMode.SCAN)
        val cleared = BtrxManager.ignores.value
        assertTrue(cleared.rows.isEmpty())
        assertEquals(setOf(BtrxRc33.RULE_HIDE_APPLE), cleared.rules)
        assertEquals(setOf(99L), cleared.sessionKeys)
        assertEquals("Signals: active 3, ignored 1", BtrxRc39Display.signalsSummary(3, 1, cleared.rows.size))
        assertFalse(BtrxRc39Display.signalsSummary(3, 1, cleared.rows.size).contains("saved"))

        val during = src(100, 0)
        BtrxManager.ignoreSignalRow(during, listOf(during))
        val added = src(11, 0x10)
        BtrxManager.ignoreSignalRow(added, listOf(added))
        BtrxManager.setListenMode(BtrxRc35.ListenMode.SCAN)
        assertTrue(BtrxManager.ignores.value.rows.isNotEmpty())
        assertTrue(100L in BtrxManager.ignores.value.sessionKeys)
        assertEquals(setOf(BtrxRc33.RULE_HIDE_APPLE), BtrxManager.ignores.value.rules)

        val held = BtrxManager.ignores.value.rows
        BtrxManager.model.snapshot()
        BtrxManager.setListenMode(BtrxRc35.ListenMode.SCAN)
        assertEquals(held, BtrxManager.ignores.value.rows)
        assertTrue(100L in BtrxManager.ignores.value.sessionKeys)

        BtrxManager.setListenMode(BtrxRc35.ListenMode.IGNORE)
        BtrxManager.setListenMode(BtrxRc35.ListenMode.SCAN)
        val again = BtrxManager.ignores.value
        assertTrue(again.rows.isEmpty())
        assertEquals(setOf(99L, 100L), again.sessionKeys)
        assertEquals(setOf(BtrxRc33.RULE_HIDE_APPLE), again.rules)
        assertFalse(BtrxRc39Display.signalsSummary(1, 0, again.rows.size).contains("saved"))
    }

    private var now = 100_000L
    private val logs = mutableListOf<String>()
    private val logger = object : BtrxClient.Logger {
        override fun info(message: String) { logs += message }
        override fun warn(message: String) { logs += "W $message" }
    }
    private val savedLists = mutableListOf<List<Int>>()
    private val model = BtrxDeskPodModel(logger, clock = { now }, onSavedIgnores = { savedLists += it })
    private val sender = FakeSender()
    private val pod = 0x018968BEL
    private val pod0106 = BtrxDeskPodModel.PairedPod(pod, 0x45D35AF0L, 0x4C8C125BL, 0x351C2971L)
    private var podSeq = 0

    init {
        model.attach(sender)
        model.onConfigured(0x66C842CAL)
        sender.sent.clear()
    }

    @Test fun scanClearQueuesOp4ForEachSavedIdAndAcksRemoveThem() {
        ready(listOf(0x0001, 0x0002, 0x0003, 0x0004, 0x0005, 0x0006))
        model.clearSavedIgnoresForScan(listOf(0x0020, 0), 8)
        val ids = listOf(0x0001, 0x0002, 0x0003, 0x0004, 0x0005, 0x0006, 0x0020)
        assertEquals(ids.take(4).map { P.MUTE_UNIGNORE to it }, sentMutes())
        assertTrue(logs.any { it == "BBUI scan start: clearing 7 saved ignore(s) on the Drone Pod, 8 saved row(s)" })
        val before = sender.sent.size
        model.snapshot()
        assertEquals(before, sender.sent.size)
        var stored = 7
        for (id in ids) {
            filterAck(P.FILTER_OP_REMOVE, 1, --stored, srcId = id)
        }
        assertEquals(ids.map { P.MUTE_UNIGNORE to it }, sentMutes())
        assertTrue(model.snapshot().savedIgnores.isEmpty())
        assertEquals(emptyList<Int>(), savedLists.last())
        assertTrue(logs.any { it == "BBUI scan start: done: 7 confirmed, 0 failed" })
    }

    @Test fun scanClearAgainAfterAcksAndDropsConflictingOp3() {
        ready(emptyList())
        model.ignoreAllExcept(listOf(0x1001, 0x1002, 0x1003, 0x1004, 0x1005), "keep", 5)
        assertEquals(4, sentMutes().size)
        sender.sent.clear()
        logs.clear()
        model.clearSavedIgnoresForScan(listOf(0x1005), 1)
        assertTrue(sentMutes().none { it.second == 0x1005 })
        repeat(4) { filterAck(P.FILTER_OP_ADD, 1, it + 1, srcId = 0x1001 + it) }
        assertEquals(listOf(P.MUTE_UNIGNORE to 0x1005), sentMutes().filter { it.second == 0x1005 })
        filterAck(P.FILTER_OP_REMOVE, 1, 0, srcId = 0x1005)
        assertTrue(logs.any { it == "BBUI scan start: done: 1 confirmed, 0 failed" })
    }

    @Test fun noPodOrDownLinkStillLogsAndSendsNothing() {
        model.clearSavedIgnoresForScan(listOf(0x0004), 2)
        assertTrue(sender.sent.isEmpty())
        assertTrue(logs.any { it == "BBUI scan start: pod clear not sent: No Drone Pod is paired." })
        ready(listOf(0x0004))
        sender.isReady = false
        logs.clear()
        sender.sent.clear()
        model.clearSavedIgnoresForScan(emptyList(), 1)
        assertTrue(sentMutes().isEmpty())
        assertTrue(logs.any { it == "BBUI scan start: pod clear not sent: The Desk Pod is not connected." })
    }

    @Test fun linkLostMidClearWarnsAndDoesNotRetry() {
        ready(listOf(0x0001, 0x0002, 0x0003, 0x0004, 0x0005, 0x0006))
        model.clearSavedIgnoresForScan(emptyList(), 6)
        assertEquals(4, sentMutes().size)
        model.detach(sender, "test")
        assertEquals(BtrxIgnoreWarning.linkLost(), model.snapshot().ignoreWarning)
        assertEquals("No answer from the Drone Pod: the link to the Desk Pod was lost.", model.snapshot().filterMessage)
        assertTrue(logs.any { it == "BBUI scan start: link lost, 6 not confirmed" })
        val again = FakeSender()
        model.attach(again)
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.USB, BtrxDeskPodModel.LinkPhase.READY))
        now += 1_000
        model.tick()
        assertTrue(again.sent.none { frame ->
            val f = P.decodeFrame(frame.second)
            f.type == P.STEER_MUTE && f.payload[0].toInt() == P.MUTE_UNIGNORE
        })
    }

    private fun ready(saved: List<Int>) {
        model.restorePairedPod(pod0106, saved)
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.USB, BtrxDeskPodModel.LinkPhase.READY))
        podHealth(0x0111)
        sender.isReady = true
        sender.sent.clear()
        logs.clear()
    }

    private fun podHealth(build: Int) {
        val p = ByteArray(44).also { P.putU32(it, 0, 500); it[4] = build.toByte(); it[5] = (build shr 8).toByte(); it[6] = P.ROLE_STARBOARD.toByte(); it[8] = 1 }
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++podSeq, podId = pod0106.podId, payload = p)),
            BtrxClient.RadioMeta(pod, 0xFFFFFFFFL, -45, 9.5f, now, false))
    }

    private fun filterAck(op: Int, ok: Int, stored: Int, srcId: Int) =
        model.onFrame(P.decodeFrame(P.encodeFrame(P.FILTER_ACK, seq = ++podSeq, podId = pod0106.podId,
            flags = if (ok == 0) P.F_ERROR else 0,
            payload = byteArrayOf(1, op.toByte(), ok.toByte(), 0x34, 0x12, stored.toByte(), srcId.toByte(), (srcId shr 8).toByte()))),
            BtrxClient.RadioMeta(pod, 0xFFFFFFFFL, -45, 9.5f, now, false))

    private fun sentMutes() = sender.sent.map { P.decodeFrame(it.second) }.filter { it.type == P.STEER_MUTE }
        .map { (it.payload[0].toInt() and 0xFF) to ((it.payload[1].toInt() and 0xFF) or ((it.payload[2].toInt() and 0xFF) shl 8)) }

    private fun src(key: Long, srcId: Int, logical: Int = 0) = BtrxBearingSource(
        index = 0, key = key, shortId = "s$key", provisional = false, devClass = 0, rgb = 0, flags = 0,
        firstHeardUs = 0, lastHeardUs = 0, reportsIn = 1, reportsUsed = 1, reportsInWindow = 1,
        peakAlpha = 1f, estimate = null, latestRay = null, srcId = srcId, logicalId = logical,
    )

    private class FakeSender : BtrxFrameSender {
        override var isReady = true
        private var seq = 0
        val sent = mutableListOf<Pair<Long, ByteArray>>()
        override fun nextSeq() = ++seq
        override fun sendFrame(to: Long, frame: ByteArray, channel: Int) { sent += to to frame }
    }
}
