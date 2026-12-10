package org.ncssar.rid2caltopo.btrx

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/**
 * Ignore -> Scan clears every app mute (rows, session keys, Hide… rules) and the pod
 * path sends STEER_MUTE op 0. Ignore -> Ignore and Scan -> Scan do not. Own-aircraft
 * FILTER_LIST rows are not this list.
 */
class BtrxScanIgnoreClearTest {
    @Before fun startInIgnore() = resetListen()

    @After fun restoreListen() = resetListen()

    /** SCAN from IGNORE clears. A second SCAN, and IGNORE while already ignoring, do not. */
    private fun resetListen() {
        BtrxManager.setListenMode(BtrxRc35.ListenMode.IGNORE)
        BtrxManager.setListenMode(BtrxRc35.ListenMode.SCAN)
        BtrxManager.setListenMode(BtrxRc35.ListenMode.IGNORE)
    }

    @Test fun ignoreToScanClearsAppMutesAndSameModeDoesNot() {
        BtrxManager.toggleIgnoreRule(BtrxRc33.RULE_HIDE_APPLE)
        val row = src(7, 0x148C)
        val logical = src(8, 0, logical = 5)
        val session = src(99, 0)
        BtrxManager.ignoreSignalRow(row, listOf(row))
        BtrxManager.ignoreSignalRow(logical, listOf(logical))
        BtrxManager.ignoreSignalRow(session, listOf(session))
        val before = BtrxManager.ignores.value
        assertEquals(setOf(BtrxRc33.rowToken(0x148C, 0), BtrxRc33.rowToken(0, 5)), before.rows)
        assertEquals(setOf(99L), before.sessionKeys)
        assertEquals(setOf(BtrxRc33.RULE_HIDE_APPLE), before.rules)
        assertEquals(0, before.restoreCount)

        BtrxManager.setListenMode(BtrxRc35.ListenMode.SCAN)
        assertEquals(BtrxRc33.IgnoreState(), BtrxManager.ignores.value)
        assertEquals("Signals: active 3, muted 1", BtrxRc39Display.signalsSummary(3, 1))
        assertFalse(BtrxRc39Display.signalsSummary(3, 1).contains("saved"))
        assertFalse(BtrxRc39Display.signalsSummary(3, 1).contains("ignored"))

        BtrxManager.toggleIgnoreRule(BtrxRc33.RULE_HIDE_APPLE)
        val during = src(100, 0)
        val added = src(11, 0x10)
        BtrxManager.ignoreSignalRow(during, listOf(during))
        BtrxManager.ignoreSignalRow(added, listOf(added))
        val held = BtrxManager.ignores.value
        BtrxManager.model.snapshot()
        BtrxManager.setListenMode(BtrxRc35.ListenMode.SCAN)
        assertEquals(held, BtrxManager.ignores.value)

        val ignored = BtrxManager.ignores.value
        BtrxManager.setListenMode(BtrxRc35.ListenMode.IGNORE)
        BtrxManager.setListenMode(BtrxRc35.ListenMode.IGNORE)
        assertEquals(ignored, BtrxManager.ignores.value)

        BtrxManager.setListenMode(BtrxRc35.ListenMode.SCAN)
        assertEquals(BtrxRc33.IgnoreState(), BtrxManager.ignores.value)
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

    @Test fun scanEntrySendsMuteClearAndLeavesTheSavedFilterList() {
        ready(listOf(0x0001))
        sender.sent.clear()
        logs.clear()
        val row = BtrxPodMuteSync.Source(0x0020, 0, "row", 0L, 1L, BtrxPodMuteSync.PRIO_ROW)
        model.notePodMuteSources(listOf(row))
        assertEquals(listOf(P.MUTE_ADD to 0x0020), sentMutes())
        now += 1_000
        sender.sent.clear()
        logs.clear()
        model.clearPodMutesForScan(emptyList())
        assertEquals(listOf(P.MUTE_CLEAR to 0), sentMutes())
        assertTrue(logs.any { it == "BBMUTE send op=clear src=0 label=- prio=- reason=scan" })
        assertEquals(listOf(0x0001), model.snapshot().savedIgnores)
        assertTrue(savedLists.isEmpty())
    }

    @Test fun scanClearReaddsAMuteThatIsStillDesired() {
        ready(emptyList())
        sender.sent.clear()
        logs.clear()
        val own = BtrxPodMuteSync.Source(0x0004, 0, "own", 0L, 1L, BtrxPodMuteSync.PRIO_OWN)
        model.clearPodMutesForScan(listOf(own))
        assertEquals(listOf(P.MUTE_CLEAR to 0, P.MUTE_ADD to 0x0004), sentMutes())
        assertTrue(logs.any { it.contains("op=clear") && it.contains("reason=scan") })
        assertTrue(logs.any { it.contains("op=add src=4") && it.contains("reason=scan") })
    }

    @Test fun downLinkDefersOp0UntilTheLinkCanSend() {
        model.clearPodMutesForScan(emptyList())
        assertTrue(sentMutes().isEmpty())
        ready(emptyList())
        sender.isReady = false
        sender.sent.clear()
        logs.clear()
        model.clearPodMutesForScan(emptyList())
        assertTrue(sentMutes().isEmpty())
        sender.isReady = true
        now += 2_000
        model.tick()
        assertEquals(listOf(P.MUTE_CLEAR to 0), sentMutes())
        assertTrue(logs.any { it == "BBMUTE send op=clear src=0 label=- prio=- reason=scan" })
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
