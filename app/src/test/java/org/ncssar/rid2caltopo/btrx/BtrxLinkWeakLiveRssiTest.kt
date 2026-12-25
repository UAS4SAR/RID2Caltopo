package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** link_weak follows live LoRa readings on paired Drone Pod frames, not only Desk Pod HEALTH. */
class BtrxLinkWeakLiveRssiTest {
    private var now = 100_000L
    private val logger = object : BtrxClient.Logger {
        override fun info(message: String) {}
        override fun warn(message: String) {}
    }
    private val model = BtrxDeskPodModel(logger, clock = { now })
    private val desk = 0x66C842CAL
    private val pod = 0x018968BEL
    private val podId = 0x45D35AF0L
    private var seq = 0

    init {
        model.onConfigured(desk)
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, podId, 0x4C8C125BL, 0x351C2971L))
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
    }

    private fun weak(): String {
        val input = model.readinessInput(yawAgeS = 1f, rollDistrusted = false, hasDesignator = true, liveStreams = 1)
        return BtrxReadiness.evaluate(input).checks.first { it.id == BtrxReadiness.ID_LINK_WEAK }.result
    }

    private fun deskHealth(rssi: Int, snr: Int, backlog: Boolean = false) {
        val p = ByteArray(34).also {
            P.putU32(it, 0, 3600); it[4] = 0x1D; it[5] = 0x01; it[6] = P.ROLE_DESK_POD.toByte()
            it[19] = rssi.toByte(); it[20] = snr.toByte()
        }
        model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = ++seq, payload = p)),
            BtrxClient.RadioMeta(desk, desk, 0, 0f, now, backlog))
    }

    private fun podReport(rssi: Int, snr: Float, backlog: Boolean = false, from: Long = pod) {
        val p = ByteArray(14)
        model.onFrame(P.decodeFrame(P.encodeFrame(P.SRC_REPORT, seq = ++seq, podId = podId, payload = p)),
            BtrxClient.RadioMeta(from, 0xFFFFFFFFL, rssi, snr, now, backlog))
    }

    @Test
    fun livePairedPodPacketClearsWeakDeskHealthAtOnce() {
        deskHealth(-112, -5)
        assertEquals(BtrxReadiness.RESULT_FAIL, weak())
        now += 2_000
        podReport(-90, 11f)
        assertEquals(BtrxReadiness.RESULT_PASS, weak())
    }

    @Test
    fun liveWeakPairedPodPacketFailsAtOnce() {
        deskHealth(-90, 11)
        assertEquals(BtrxReadiness.RESULT_PASS, weak())
        now += 2_000
        podReport(-111, 3f)
        assertEquals(BtrxReadiness.RESULT_FAIL, weak())
        now += 500
        podReport(-95, -2f) // SNR <= 0 is weak too
        assertEquals(BtrxReadiness.RESULT_FAIL, weak())
    }

    @Test
    fun backlogOrNoRssiPacketsDoNotChangeLinkWeak() {
        deskHealth(-112, -5)
        assertEquals(BtrxReadiness.RESULT_FAIL, weak())
        now += 1_000
        podReport(-90, 11f, backlog = true)
        assertEquals(BtrxReadiness.RESULT_FAIL, weak())
        podReport(0, 0f) // not heard over LoRa: no reading
        assertEquals(BtrxReadiness.RESULT_FAIL, weak())
        podReport(-80, 12f, from = 0x4A5CBDB0L) // another pod
        assertEquals(BtrxReadiness.RESULT_FAIL, weak())
        deskHealth(-80, 12, backlog = true)
        assertEquals(BtrxReadiness.RESULT_FAIL, weak())
    }

    @Test
    fun backlogOrNoRssiPacketsDoNotTriggerLinkWeak() {
        deskHealth(-90, 11)
        assertEquals(BtrxReadiness.RESULT_PASS, weak())
        podReport(-115, -6f, backlog = true)
        assertEquals(BtrxReadiness.RESULT_PASS, weak())
        podReport(0, 0f)
        assertEquals(BtrxReadiness.RESULT_PASS, weak())
        podReport(-115, -6f, from = 0x4A5CBDB0L)
        assertEquals(BtrxReadiness.RESULT_PASS, weak())
    }
}
