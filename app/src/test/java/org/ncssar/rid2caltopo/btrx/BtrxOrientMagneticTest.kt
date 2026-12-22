package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/**
 * Build 0x011C on a BMI160 sends empty ORIENT frames (flags 0x00). Only an ORIENT with
 * ORI_F_MAGNETIC marks the pod as a BNO055 and feeds live compass trust.
 */
class BtrxOrientMagneticTest {
    private var now = 100_000L
    private val logger = object : BtrxClient.Logger {
        override fun info(message: String) {}
        override fun warn(message: String) {}
    }
    private val sender = object : BtrxFrameSender {
        override var isReady = true
        private var seq = 0
        override fun nextSeq() = ++seq
        override fun sendFrame(to: Long, frame: ByteArray, channel: Int) {}
    }
    private val model = BtrxDeskPodModel(logger, clock = { now }, onPaired = {}, onSavedIgnores = {}, onUnpaired = {})
    private val desk = 0x66C842CAL
    private val pod = 0x018968BEL
    private val pairedPodId = 0x45D35AF0L
    private var deskSeq = 0
    private var podSeq = 0

    private fun meta(from: Long) = BtrxClient.RadioMeta(from, if (from == desk) desk else 0xFFFFFFFFL, -45, 9.5f, now, false)

    private fun send(type: Int, payload: ByteArray, from: Long, podId: Long = 0L) {
        val seq = if (from == desk) ++deskSeq else ++podSeq
        model.onFrame(P.decodeFrame(P.encodeFrame(type, seq = seq, podId = podId, payload = payload)), meta(from))
    }

    private fun pairAndAdopt() {
        model.attach(sender)
        model.onConfigured(desk)
        model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
        model.startPairing()
        send(P.DESK_PAIR, byteArrayOf(1, 1, 60, 0), desk)
        val p = ByteArray(27)
        P.putU32(p, 4, 0x4C8C125BL); P.putU32(p, 8, 0x351C2971L)
        p[13] = 1; p[15] = 1; p[16] = 1; p[17] = 2; p[18] = 1
        P.fromHex("570b73e9475dfe3f").copyInto(p, 19)
        send(P.PAIR_REQ, p, pod)
        model.confirmPod()
        model.onFrame(P.decodeFrame(P.encodeFrame(P.PAIR_ACK, seq = ++podSeq, flags = P.F_IS_ACK, payload = byteArrayOf(1, 1, 0, 0))), meta(pod))
        val k = ByteArray(P.KEY_ACK_LEN)
        P.putU32(k, 1, 0xA1B2C3D4L); k[5] = 1
        send(P.KEY_ACK, k, pod)
        assertEquals(pairedPodId, model.snapshot().pairedPod?.podId)
    }

    /** 63-byte HEALTH from the pod with build 0x011C and a calibration tail whose bit 4 (compass saved) is set. */
    private fun healthCompassSaved() {
        val h = P.fromHex("640000000f01020201000001000100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003f73d03")
        h[4] = 0x1C; h[5] = 0x01
        h[61] = (h[61].toInt() or 0x10).toByte()
        send(P.HEALTH, h, pod, pairedPodId)
    }

    /** SRC_REPORT with attitude ok and IMU calibrated, so the mount check passes and reports arrive. */
    private fun steer() {
        val p = ByteArray(20)
        p[0] = (++podSeq and 0xFF).toByte()
        P.putU32(p, 1, now)
        p[5] = 0x07
        p[8] = 0xFF.toByte(); p[9] = 0xFF.toByte()
        p[10] = 255.toByte()
        p[14] = 0xEF.toByte(); p[15] = 0xBE.toByte()
        p[16] = (-61).toByte(); p[17] = (-70).toByte(); p[18] = 1
        model.onFrame(P.decodeFrame(P.encodeFrame(P.SRC_REPORT, seq = podSeq, podId = pairedPodId, payload = p)), meta(pod))
    }

    private fun orient(flags: Int, cal: Int, magUt: Int, headingNone: Boolean) {
        val o = ByteArray(17)
        o[4] = flags.toByte(); o[5] = cal.toByte(); o[6] = magUt.toByte()
        if (headingNone) { o[7] = 0xFF.toByte(); o[8] = 0xFF.toByte() }
        send(P.ORIENT, o, pod, pairedPodId)
    }

    private fun report(): BtrxReadiness.Report =
        BtrxReadiness.evaluate(model.readinessInput(yawAgeS = 1f, rollDistrusted = false, hasDesignator = true, liveStreams = 1, airborne = true))

    private fun check(id: String) = report().checks.firstOrNull { it.id == id }?.result

    @Test
    fun bmi160EmptyOrientDoesNotDisturbCompass() {
        pairAndAdopt()
        repeat(15) {
            healthCompassSaved()
            steer()
            orient(flags = 0x00, cal = 0, magUt = 0, headingNone = true)
            now += 1_000
        }
        val imu = BtrxImuCal()
        imu.onOrient(P.Orient(tMs = 0, flags = 0, cal = 0, magUt = 0, headingX10 = null, q = listOf(0, 0, 0, 0)), now)
        assertFalse("an empty ORIENT is not BNO055 evidence", imu.sawBno055())
        assertNotEquals("advisory", check(BtrxReadiness.ID_IMU_COMPASS_LIVE))
        val r = report()
        assertFalse(r.advisories.any { it.short == BtrxReadiness.SHORT_COMPASS_LIVE })
        assertNotEquals("BTRX: compass disturbed", r.badge)
    }

    @Test
    fun realBno055DisturbedOrientStillAdvisesCompassDisturbed() {
        pairAndAdopt()
        // Magnetic, fusion ok, magnetometer not calibrated: a disturbed BNO055.
        repeat(15) {
            healthCompassSaved()
            steer()
            orient(flags = P.ORI_F_OK or P.ORI_F_MAGNETIC, cal = 0xC0, magUt = 90, headingNone = false)
            now += 1_000
        }
        val imu = BtrxImuCal()
        imu.onOrient(P.Orient(tMs = 0, flags = P.ORI_F_MAGNETIC, cal = 0, magUt = 40, headingX10 = null, q = emptyList()), now)
        assertTrue(imu.sawBno055())
        assertEquals("advisory", check(BtrxReadiness.ID_IMU_COMPASS_LIVE))
        assertEquals("BTRX: compass disturbed", report().badge)
    }

    @Test
    fun emptyOrientAfterBno055SeenKeepsBno055() {
        val imu = BtrxImuCal()
        imu.onOrient(P.Orient(tMs = 0, flags = P.ORI_F_MAGNETIC or P.ORI_F_OK, cal = 0xFF, magUt = 40, headingX10 = null, q = emptyList()), 1_000L)
        assertTrue(imu.sawBno055())
        // A BNO055 fusion read failure sends flags 0x00; sawBno stays set.
        imu.onOrient(P.Orient(tMs = 0, flags = 0, cal = 0, magUt = 0, headingX10 = null, q = listOf(0, 0, 0, 0)), 2_000L)
        assertTrue("sawBno stays set once a magnetic ORIENT was seen", imu.sawBno055())
    }
}
