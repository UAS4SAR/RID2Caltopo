package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** Build 486: stop-scan continues, DFU stall, backlog port row, bootloader recovery. */
class BtrxOta486Test {
    @Test fun stopTimeoutContinuesToArm() {
        val h = harness()
        h.start(port(), starboardScanning = 1)
        assertEquals(BtrxOtaUpdate.Phase.STOP_SCAN, h.machine.phase)
        h.tick(1_499)
        assertEquals(0, h.transport.arms())
        h.tick(1_500)
        assertEquals(BtrxOtaUpdate.Phase.ARM, h.machine.phase)
        assertTrue(h.machine.logs.contains("BBOTA stop_scan unconfirmed; continuing"))
        assertFalse(h.machine.logs.contains("BBOTA stop_scan timeout"))
        assertEquals(1, h.transport.arms())
        assertEquals("Asking the Port to prepare the update (1 of 1).", h.machine.step)
    }

    @Test fun transferStallFailsWhenProgressDoesNotAdvance() {
        val h = harness()
        h.start(starboard())
        h.tick(1_500)
        h.ack(status = P.DFU_S_ARMED, op = P.DFU_OP_ARM, token = 4, target = P.DFU_T_STARBOARD)
        h.ack(status = P.DFU_S_RESTARTING, op = P.DFU_OP_GO, token = 4, target = P.DFU_T_STARBOARD, address = ADDR)
        h.tick(h.t + 2_000)
        h.machine.onBootloaderFound(h.t)
        assertEquals(BtrxOtaUpdate.Phase.TRANSFER, h.machine.phase)
        h.tick(h.t + 44_999)
        assertEquals(BtrxOtaUpdate.Phase.TRANSFER, h.machine.phase)
        h.machine.onDfuProgress(h.t, 10)
        h.tick(h.t + 44_999)
        assertEquals(BtrxOtaUpdate.Phase.TRANSFER, h.machine.phase)
        h.tick(h.t + 45_000)
        assertEquals(BtrxOtaUpdate.Phase.TRANSFER, h.machine.phase)
        h.tick(h.t + 45_000)
        assertEquals(BtrxOtaUpdate.Phase.TRANSFER, h.machine.phase)
        h.tick(h.t + 45_000)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, h.machine.phase)
        assertEquals("The Starboard update stopped making progress.", h.machine.message)
        assertTrue(h.machine.logs.any { it.contains("BBOTA starboard transfer stall") })
        assertEquals(3, h.dfu.aborts)
        assertTrue(h.machine.detail!!.contains("Finish update"))
        assertTrue(h.machine.detail!!.contains("power-cycle"))
    }

    @Test fun backlogPortBuildGivesPortRowWithoutLiveHealth() {
        val model = BtrxDeskPodModel(object : BtrxClient.Logger {
            override fun info(message: String) {}
            override fun warn(message: String) {}
        })
        val pod = 0x018968BEL
        model.restorePairedPod(BtrxDeskPodModel.PairedPod(pod, 1L, 2L, 3L))
        val payload = ByteArray(72)
        payload[4] = 0x19
        payload[5] = 0x01
        payload[29] = 1
        payload[70] = 0x18
        payload[71] = 0x01
        val frame = P.decodeFrame(P.encodeFrame(P.HEALTH, seq = 1, podId = 1L, payload = payload))
        model.onFrame(frame, BtrxClient.RadioMeta(pod, 0xFFFFFFFFL, -45, 9.5f, 1_000L, true))
        val snap = model.snapshot()
        assertNull(snap.dronePodHealth)
        assertNull(snap.lastPacketRssi)
        assertEquals(0x0118, snap.portBuild)
        assertEquals(1, snap.starboardScanning)
        val rows = BtrxFirmwareOffer.rows(true, true, snap.portBuild, 0x0119, null, 0x011A)
        assertEquals(BtrxFirmwareOffer.Node.PORT, rows.first().node)
        assertTrue(rows.any { it.text.startsWith("Port firmware 0x0118") })
    }

    @Test fun recoveryStartsTransferWithoutArmOrGo() {
        val h = harness()
        h.machine.startRecovery(
            0L,
            BtrxFirmwareOffer.Node.DESK,
            0x0115,
            ADDR,
            0x0119,
            BtrxOtaUpdate.ZipSha { true },
            listenWasIgnore = true,
        )
        assertEquals(BtrxOtaUpdate.Phase.TRANSFER, h.machine.phase)
        assertEquals(0, h.transport.arms())
        assertEquals(0, h.transport.gos())
        assertEquals(0, h.transport.starboardStops)
        assertEquals(listOf(ADDR), h.dfu.started)
        assertTrue(h.machine.logs.contains("BBOTA recovery start"))
        assertTrue(h.machine.logs.contains("BBOTA desk link hold"))
        assertFalse(h.machine.logs.any { it.contains("BBOTA desk arm") || it.contains("BBOTA desk go") })
        assertEquals("Updating Desk Pod (1 of 1): 0%", h.machine.step)
    }

    private fun port() = BtrxOtaUpdate.Target(BtrxFirmwareOffer.Node.PORT, 0x0115)
    private fun starboard() = BtrxOtaUpdate.Target(BtrxFirmwareOffer.Node.STARBOARD, 0x0115)

    private class Transport : BtrxOtaUpdate.Transport {
        var starboardStops = 0
        val dfu = ArrayList<Triple<Int, Int, Long>>()
        override fun setListenIgnore() {}
        override fun sendStarboardStop(): Boolean { starboardStops++; return true }
        override fun sendDeskStop() {}
        override fun sendDfu(target: Int, op: Int, token: Long) { dfu += Triple(target, op, token) }
        fun arms() = dfu.count { it.second == P.DFU_OP_ARM }
        fun gos() = dfu.count { it.second == P.DFU_OP_GO }
    }

    private class FakeDfu : BtrxOtaUpdate.Dfu {
        val started = ArrayList<String>()
        var aborts = 0
        override fun find(address: String) {}
        override fun startTransfer(address: String) { started += address }
        override fun abort() { aborts++ }
    }

    private class Harness {
        val transport = Transport()
        val dfu = FakeDfu()
        val machine = BtrxOtaUpdate(transport, dfu)
        var t = 0L
        fun start(vararg nodes: BtrxOtaUpdate.Target, starboardScanning: Int? = 0) {
            machine.start(
                t, nodes.toList(), 0x0119, BtrxOtaUpdate.ZipSha { true },
                listenWasIgnore = true, starboardScanning, null, 0,
                knownBuilds = mapOf(BtrxFirmwareOffer.Node.PORT to 0x0119),
            )
        }
        fun tick(to: Long) { t = to; machine.tick(t) }
        fun ack(status: Int, op: Int, token: Long, target: Int, address: String = ADDR) {
            machine.onAck(t, P.DfuAck(status, target, op, token, address))
        }
    }

    private fun harness() = Harness()

    companion object {
        const val ADDR = "DA:F4:66:C8:42:CB"
    }
}
