package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** No background GATTQ_CFG while a targeted Query Details (on=2) is pending; pod-wide on=1 resumes afterwards. */
class BtrxQueryDetailsHoldoffTest {
    private class Rig {
        var now = 10_000L
        val sent = mutableListOf<Pair<Long, ByteArray>>()
        val node = 0x018968BEL
        val podId = 0x45D35AF0L
        val notices = mutableListOf<String>()
        val model: BtrxDeskPodModel

        init {
            val log = object : BtrxClient.Logger {
                override fun info(message: String) {}
                override fun warn(message: String) {}
                override fun debug(message: String) {}
            }
            val sender = object : BtrxFrameSender {
                override var isReady = true
                private var seq = 0
                override fun nextSeq() = ++seq
                override fun sendFrame(to: Long, frame: ByteArray, channel: Int) { sent += to to frame }
            }
            model = BtrxDeskPodModel(log, clock = { now })
            model.onQueryDetailsNotice = { notices += it }
            model.attach(sender)
            model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
            model.onConfigured(0x66C842CAL)
            model.restorePairedPod(BtrxDeskPodModel.PairedPod(node, podId, 0x4C8C125BL, 0x351C2971L))
            model.onFrame(health(500), meta())
            sent.clear()
        }

        fun meta() = BtrxClient.RadioMeta(node, 0xFFFFFFFFL, -45, 9.5f, now, false)

        fun health(uptime: Long, build: Int = 0x011F): P.Frame {
            val h = ByteArray(44)
            P.putU32(h, 0, uptime)
            h[4] = (build and 0xFF).toByte()
            h[5] = ((build ushr 8) and 0xFF).toByte()
            h[6] = P.ROLE_STARBOARD.toByte()
            return P.decodeFrame(P.encodeFrame(P.HEALTH, seq = 1, podId = podId, payload = h))
        }

        fun target(id: Int, tMs: Long) {
            val r = BtrxRc37Wire.SrcReport(
                1, tMs, BtrxRc37Wire.F_ATT_OK, 0, 0, null, 1, 0, 0, 0,
                listOf(BtrxRc37Wire.SrcRecord(id, -60, -62, 1, 2, 3)),
            )
            model.onSrcSample(BtrxSteerSample.fromReport(r, id), r, now)
        }

        fun cfgs(): List<String> = sent.map { P.decodeFrame(it.second) }.filter { it.type == P.GATTQ_CFG }.map { P.hex(it.payload) }

        /** Protect 0x1234 is on the pod, then a Query Details for 0x8161 is pending. */
        fun startPendingQuery() {
            target(0x1234, 50_000)
            now += BtrxGattqProtect.DEBOUNCE_MS
            model.tick()
            assertEquals(listOf("010000003412"), cfgs())
            sent.clear()
            now += 1_000
            assertEquals(BtrxQueryDetails.IN_FLIGHT, model.queryDetails(0x8161))
            assertEquals(listOf("020000006181"), cfgs())
            sent.clear()
        }

        /** Target changes to 0x2222 (debounced), then 0x3333, and ticks pass: nothing background goes out. */
        fun changeTargetsWhilePending() {
            now += 500
            target(0x2222, 60_000)
            now += 100
            target(0x3333, 61_000)
            assertEquals(emptyList<String>(), cfgs())
            repeat(4) {
                now += 1_000
                model.tick()
                target(0x3333, 62_000L + it)
            }
            now += 5_000
            model.onFrame(health(560), meta())
            model.tick()
            assertEquals("background GATTQ_CFG sent while on=2 pending", emptyList<String>(), cfgs())
        }
    }

    private fun result(id: Int, status: Int) = listOf(
        BtrxRc37Wire.NewSignalEntry(
            id, 1, 0, false, true, byteArrayOf(1, 0, 0, 0, 0, 1), 1,
            null, null, BtrxRc37Wire.DevInfoStatus(status, 0, 0, 1),
            null, null, null, null, null, true,
        ),
    )

    @Test fun targetChangeAndPollAreHeldWhilePendingAndResumeWithTheLatestTargetAfterTheResult() {
        val rig = Rig()
        rig.startPendingQuery()
        rig.changeTargetsWhilePending()
        rig.model.onQueryDetailsSignal(result(0x8161, 6))
        assertEquals(listOf(BtrxQueryDetails.resultText(6, null)), rig.notices)
        assertEquals(listOf("010000003333"), rig.cfgs())
        // Background steering carries on normally afterwards.
        rig.sent.clear()
        rig.now += 5_000
        rig.target(0x4444, 80_000)
        rig.model.tick()
        assertEquals(listOf("010000004444"), rig.cfgs())
    }

    @Test fun timeoutResumesPodWideGattqWithTheLatestTarget() {
        val rig = Rig()
        rig.startPendingQuery()
        rig.changeTargetsWhilePending()
        rig.now += BtrxQueryDetails.TIMEOUT_MS
        rig.model.tick()
        assertEquals(listOf(BtrxQueryDetails.TIMED_OUT), rig.notices)
        assertEquals(listOf("010000003333"), rig.cfgs())
    }

    @Test fun resultWithNoTargetChangeStillRestoresPodWideGattq() {
        val rig = Rig()
        rig.startPendingQuery()
        rig.now += 1_000
        rig.model.onQueryDetailsSignal(result(0x8161, 0))
        assertEquals(listOf("010000003412"), rig.cfgs())
    }

    @Test fun disconnectEndsThePendingQueryAndRestoresPodWideGattqOnReconnect() {
        val rig = Rig()
        rig.startPendingQuery()
        rig.changeTargetsWhilePending()
        rig.model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.CONNECTING))
        assertEquals(listOf(BtrxQueryDetails.NOT_CONNECTED), rig.notices)
        assertEquals(emptyList<String>(), rig.cfgs())
        rig.now += 1_000
        rig.model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
        rig.model.onFrame(rig.health(600), rig.meta())
        rig.model.tick()
        val after = rig.cfgs()
        assertTrue("expected resumed on=1 with 0x3333, got $after", after.isNotEmpty())
        assertTrue("expected only on=1 protect 0x3333, got $after", after.all { it == "010000003333" })
        // The query is no longer pending: a new one can start.
        rig.sent.clear()
        assertEquals(BtrxQueryDetails.IN_FLIGHT, rig.model.queryDetails(0x8161))
    }
}
