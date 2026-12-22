package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/**
 * Build 0x011D sets IMUCAL_F_NO_COMPASS (0x80) in the HEALTH / IMU_CAL_ACK flags when the
 * Drone Pod's IMU has no compass (a BMI160).
 */
class BtrxNoCompassFlagTest {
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

    private var airborne = true

    /** 63-byte HEALTH, build 0x011D, calibration tail cal=0xF7 hdg_q=3, with the given tail flags. */
    private fun health(tailFlags: Int) {
        val h = P.fromHex("640000000f01020201000001000100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003f73d03")
        h[4] = 0x1D; h[5] = 0x01
        h[61] = tailFlags.toByte()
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

    private fun report(): BtrxReadiness.Report =
        BtrxReadiness.evaluate(model.readinessInput(yawAgeS = 1f, rollDistrusted = false, hasDesignator = true, liveStreams = 1, airborne = airborne))

    private fun check(id: String) = report().checks.firstOrNull { it.id == id }?.result

    private fun runBmi160(inAir: Boolean) {
        airborne = inAir
        pairAndAdopt()
        repeat(5) {
            // Mount calibrated (0x01) + imu ok (0x04) + NO_COMPASS (0x80); COMPASS_SAVED clear.
            health(0x85)
            steer()
            now += 1_000
        }
        val imu = BtrxImuCal()
        imu.onHealth(P.HealthImuCal(cal = 0xF7, flags = 0x85, hdgQ = 3), now)
        assertFalse("NO_COMPASS means the pod is not a BNO055", imu.sawBno055())
        assertEquals("unknown", check(BtrxReadiness.ID_IMU_COMPASS))
        assertEquals("unknown", check(BtrxReadiness.ID_IMU_COMPASS_LIVE))
        val r = report()
        assertEquals("BTRX ready", r.badge)
        assertFalse((r.fails + r.advisories).any { it.short.contains("compass") })
    }

    @Test fun bmi160NoCompassHealthAirborne() = runBmi160(true)

    @Test fun bmi160NoCompassHealthOnGround() = runBmi160(false)

    @Test
    fun realBno055WithoutSavedCompassStillFailsCompassNotCalibrated() {
        airborne = false
        pairAndAdopt()
        repeat(5) {
            // Mount calibrated + imu ok, bit 7 clear, COMPASS_SAVED clear: a BNO055 needing Part B.
            health(0x05)
            steer()
            now += 1_000
        }
        val imu = BtrxImuCal()
        imu.onHealth(P.HealthImuCal(cal = 0xF7, flags = 0x05, hdgQ = 3), now)
        assertTrue(imu.sawBno055())
        assertEquals("fail", check(BtrxReadiness.ID_IMU_COMPASS))
        assertTrue(report().fails.any { it.id == BtrxReadiness.ID_IMU_COMPASS && it.short == BtrxReadiness.SHORT_COMPASS })
    }

    @Test
    fun noCompassAckClearsBno055AndLaterTailWithoutItSetsItAgain() {
        val imu = BtrxImuCal()
        imu.onHealth(P.HealthImuCal(cal = 0xF7, flags = 0x05, hdgQ = 3), 1_000L)
        assertTrue(imu.sawBno055())
        imu.onHealth(P.HealthImuCal(cal = 0xF7, flags = 0x85, hdgQ = 0), 2_000L)
        assertFalse(imu.sawBno055())
        imu.onHealth(P.HealthImuCal(cal = 0xF7, flags = 0x05, hdgQ = 3), 3_000L)
        assertTrue(imu.sawBno055())
        imu.onAck(
            P.ImuCalAck(op = 3, tag = 1, status = 0, flags = 0x85, rollX2 = 0, pitchX2 = 0, tiltX2 = 0, face = 0,
                yPoints = 0, gyroBiasX10 = listOf(0, 0, 0), cal = 0xF7, hdgQ = 0, refUt = 0),
            4_000L,
        )
        assertFalse("an extended ack with NO_COMPASS clears BNO055", imu.sawBno055())
        assertEquals("calibrated,imu,no-compass", P.imuCalFlagNames(0x85))
    }
}
