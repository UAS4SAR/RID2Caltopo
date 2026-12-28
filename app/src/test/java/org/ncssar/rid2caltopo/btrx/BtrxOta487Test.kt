package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/**
 * Build 487: one ground check, settle instead of a HEALTH wait, and bounded retries
 * for busy, a lost DFU_ACK, a stalled transfer, a connect error and a Desk Pod link drop.
 */
class BtrxOta487Test {
    @Test fun ctrlAckIsDebugLogged() {
        assertTrue(BtrxClient.ALWAYS_LOGGED.contains(P.CTRL_ACK))
    }

    @Test fun ctrlAckEndsTheSettleEarly() {
        val h = harness()
        h.start(port(), settle = false)
        assertEquals(BtrxOtaUpdate.Phase.STOP_SCAN, h.machine.phase)
        h.machine.onStopAck(h.t)
        assertEquals(BtrxOtaUpdate.Phase.ARM, h.machine.phase)
        assertEquals(1, h.transport.arms())
        assertTrue(h.machine.logs.contains("BBOTA stop_scan ack"))
    }

    @Test fun badRequestDoesNotRetry() {
        val h = harness()
        h.start(port())
        val arms = h.transport.arms()
        h.ack(P.DFU_S_BAD_REQUEST, P.DFU_OP_ARM)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, h.machine.phase)
        assertEquals("The Port refused the update request.", h.machine.message)
        assertEquals(arms, h.transport.arms())
    }

    @Test fun badTokenOnGoRearms() {
        val h = harness()
        h.start(port())
        h.ack(P.DFU_S_ARMED, P.DFU_OP_ARM, token = 9)
        h.ack(P.DFU_S_BAD_TOKEN, P.DFU_OP_GO, token = 9)
        assertEquals(BtrxOtaUpdate.Phase.ARM, h.machine.phase)
        assertEquals(2, h.transport.arms())
        assertTrue(h.machine.logs.any { it.contains("token retry=1") })
    }

    @Test fun airborneBeforeArmStopsTheRun() {
        val h = harness()
        h.start(port(), settle = false)
        h.machine.onAirborne(h.t, true)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, h.machine.phase)
        assertEquals(BtrxOtaText.AIRBORNE, h.machine.message)
        assertEquals(0, h.transport.arms())
    }

    @Test fun busyIsBoundedByCountAndByTime() {
        val counted = harness()
        counted.start(port())
        repeat(10) {
            counted.ack(P.DFU_S_BUSY, P.DFU_OP_ARM)
            assertEquals(BtrxOtaUpdate.Phase.ARM, counted.machine.phase)
            counted.tick(counted.t + 2_000)
        }
        counted.ack(P.DFU_S_BUSY, P.DFU_OP_ARM)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, counted.machine.phase)
        assertTrue(counted.machine.logs.any { it == "BBOTA port arm busy retry=11" })

        val timed = harness()
        timed.start(port(), settle = false)
        timed.tick(1_500)
        timed.ack(P.DFU_S_BUSY, P.DFU_OP_ARM)
        timed.tick(60_000)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, timed.machine.phase)
        assertEquals("The Port is busy (scanning, pairing or calibration).", timed.machine.message)
    }

    @Test fun lostGoResendsThenRearmsWhenTheTokenExpires() {
        val h = harness()
        h.start(port())
        h.ack(P.DFU_S_ARMED, P.DFU_OP_ARM, token = 4)
        assertEquals(1, h.transport.gos())
        h.tick(h.t + 10_000)
        assertEquals(2, h.transport.gos())
        assertTrue(h.machine.logs.any { it.contains("go timeout retry=1") })
        h.tick(h.t + 10_000)
        h.tick(h.t + 10_000)
        assertEquals(BtrxOtaUpdate.Phase.ARM, h.machine.phase)
        assertTrue(h.machine.logs.any { it.contains("go lost retry=1") })
    }

    @Test fun oldBuildAfterRebootRetriesOnce() {
        val h = harness()
        h.start(starboard())
        driveToRejoin(h, P.DFU_T_STARBOARD)
        h.health(scanning = 1, build = 0x0119, portBuild = null)
        assertTrue(h.machine.logs.any { it.contains("rejoin old retry=1") })
        driveToRejoin(h, P.DFU_T_STARBOARD)
        h.health(scanning = 1, build = 0x0119, portBuild = null)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, h.machine.phase)
        assertTrue(h.machine.message!!.contains("0x0119"))
    }

    @Test fun bootloaderMissRescansThenRetriesArmWhenTheOldAppReturns() {
        val h = harness()
        h.start(port())
        h.ack(P.DFU_S_ARMED, P.DFU_OP_ARM, token = 1)
        h.ack(P.DFU_S_RESTARTING, P.DFU_OP_GO, token = 1, address = ADDR)
        h.tick(h.t + 2_000)
        h.health(scanning = 1, build = 0x0118, portBuild = 0x0119)
        h.tick(h.t + 30_000)
        assertTrue(h.machine.logs.any { it.contains("boot old retry=1") })
        assertEquals(BtrxOtaUpdate.Phase.STOP_SCAN, h.machine.phase)
    }

    @Test fun rejoinTimeoutInAdaDfuRetriesTheTransfer() {
        val h = harness()
        h.start(starboard())
        driveToRejoin(h, P.DFU_T_STARBOARD)
        val started = h.dfu.started.size
        h.machine.onBootloaderAdvertised(h.t, ADDR)
        h.tick(h.t + 120_000)
        assertEquals(BtrxOtaUpdate.Phase.TRANSFER, h.machine.phase)
        assertEquals(started + 1, h.dfu.started.size)
        assertTrue(h.machine.logs.any { it.contains("transfer rejoin retry=1") })
    }

    @Test fun unknownRecoveryDoesNotSayDeskPod() {
        val h = harness()
        h.machine.startRecovery(0L, null, 0x0119, ADDR, 0x011A, BtrxOtaUpdate.ZipSha { true }, true)
        assertEquals(BtrxOtaUpdate.Phase.TRANSFER, h.machine.phase)
        assertTrue(h.machine.step.startsWith("Updating the board ("))
        assertFalse(h.machine.step.contains("Desk Pod"))
        h.machine.onDfuProgress(0L, 10)
        assertFalse(h.machine.step.contains("Desk Pod"))
        h.machine.onDfuDone(0L)
        h.machine.onStarboardHealth(0L, 0, 0x011A, null)
        assertEquals(BtrxOtaUpdate.Phase.DONE, h.machine.phase)
        assertEquals(listOf("A board updated to 0x011a."), h.machine.results)
        assertFalse(h.machine.results.any { it.contains("Desk Pod") })
    }

    @Test fun linkDropWaitsThenRearms() {
        val h = harness()
        h.start(port())
        h.machine.onDeskLink(h.t, false)
        assertEquals(BtrxOtaUpdate.Phase.LINK_WAIT, h.machine.phase)
        assertEquals(0, h.transport.gos())
        h.tick(h.t + 119_000)
        assertEquals(BtrxOtaUpdate.Phase.LINK_WAIT, h.machine.phase)
        h.machine.onDeskLink(h.t, true)
        assertEquals(BtrxOtaUpdate.Phase.STOP_SCAN, h.machine.phase)
        assertTrue(h.machine.logs.any { it.contains("link back") })
        h.tick(h.t + 120_000)
        h.machine.onDeskLink(h.t, false)
        h.tick(h.t + 120_000)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, h.machine.phase)
        assertTrue(h.machine.message!!.contains("Desk Pod link did not return"))
        assertTrue(h.machine.results.any { it.contains("not started") || it.contains("link did not return") })
    }

    @Test fun unattendedRunOfAllThreeNodes() {
        val h = harness()
        h.start(port(), starboard(), desk(), settle = false)
        assertEquals("Stopping Drone Pod scanning for Port (1 of 3).", h.machine.step)

        // Port: busy once, then the image, then the new build. No second confirmation.
        h.tick(1_500)
        h.ack(P.DFU_S_BUSY, P.DFU_OP_ARM, target = P.DFU_T_PORT)
        assertTrue(h.transport.starboardStops >= 2)
        h.tick(h.t + 2_000)
        passNode(h, P.DFU_T_PORT, portBuild = 0x011A, starboardBuild = 0x0119)

        // Starboard: the first arm ack is lost, then the transfer stalls once.
        assertEquals(BtrxOtaUpdate.Phase.STOP_SCAN, h.machine.phase)
        assertEquals("Stopping Drone Pod scanning for Starboard (2 of 3).", h.machine.step)
        h.tick(h.t + 1_500)
        val armsAtStarboard = h.transport.arms()
        h.tick(h.t + 10_000)
        assertEquals(armsAtStarboard + 1, h.transport.arms())
        assertTrue(h.machine.logs.any { it.contains("starboard arm timeout retry=") })
        h.ack(P.DFU_S_ARMED, P.DFU_OP_ARM, token = 6, target = P.DFU_T_STARBOARD)
        h.ack(P.DFU_S_RESTARTING, P.DFU_OP_GO, token = 6, target = P.DFU_T_STARBOARD, address = ADDR)
        h.tick(h.t + 2_000)
        h.machine.onBootloaderFound(h.t)
        h.tick(h.t + 45_000)
        assertEquals(BtrxOtaUpdate.Phase.TRANSFER, h.machine.phase)
        assertTrue(h.machine.logs.any { it.contains("starboard transfer stall retry=1") })
        h.machine.onDfuProgress(h.t, 36)
        assertEquals("Updating Starboard (2 of 3): 36%", h.machine.progressLine)
        h.machine.onDfuDone(h.t)
        h.health(scanning = 1, build = 0x011A, portBuild = 0x011A)

        // Desk: the link drops after arm, then the first connect fails.
        assertEquals(BtrxOtaUpdate.Phase.ARM, h.machine.phase)
        h.machine.onDeskLink(h.t, false)
        assertEquals(BtrxOtaUpdate.Phase.LINK_WAIT, h.machine.phase)
        h.machine.onDeskLink(h.t, true)
        if (h.machine.phase == BtrxOtaUpdate.Phase.STOP_SCAN) h.tick(h.t + 1_500)
        h.ack(P.DFU_S_ARMED, P.DFU_OP_ARM, token = 8, target = P.DFU_T_DESK)
        h.ack(P.DFU_S_RESTARTING, P.DFU_OP_GO, token = 8, target = P.DFU_T_DESK, address = ADDR)
        h.tick(h.t + 2_000)
        h.machine.onBootloaderFound(h.t)
        h.machine.onDfuError(h.t, "connect failed")
        assertEquals(BtrxOtaUpdate.Phase.TRANSFER, h.machine.phase)
        assertTrue(h.machine.logs.any { it.contains("desk transfer connect retry=1") })
        h.machine.onDfuProgress(h.t, 100)
        h.machine.onDfuDone(h.t)
        h.machine.onDeskHealth(h.t, scanning = 0, build = 0x011A, linkReady = true)

        assertEquals(BtrxOtaUpdate.Phase.DONE, h.machine.phase)
        assertEquals("All pods updated to 0x011a.", h.machine.message)
        assertEquals(
            listOf(
                "Port updated to 0x011a.",
                "Starboard updated to 0x011a.",
                "Desk Pod updated to 0x011a.",
            ),
            h.machine.results,
        )
        assertEquals(listOf(P.DFU_T_PORT, P.DFU_T_PORT, P.DFU_T_STARBOARD, P.DFU_T_STARBOARD, P.DFU_T_DESK, P.DFU_T_DESK), h.transport.armTargets())
        assertEquals(1, h.machine.logs.count { it.startsWith("BBOTA start ") })
    }

    @Test fun partialRunDoesNotClaimEveryPod() {
        val unknown = harness()
        unknown.start(port())
        passNode(unknown, P.DFU_T_PORT, portBuild = 0x011A, starboardBuild = 0x011A)
        assertEquals("Update finished.", unknown.machine.message)
        assertEquals(listOf("Port updated to 0x011a."), unknown.machine.results)

        val usb = harness()
        usb.start(
            port(),
            known = mapOf(
                BtrxFirmwareOffer.Node.STARBOARD to 0x011A,
                BtrxFirmwareOffer.Node.DESK to 0x0100,
            ),
        )
        passNode(usb, P.DFU_T_PORT, portBuild = 0x011A, starboardBuild = 0x011A)
        assertEquals("Update finished.", usb.machine.message)
        assertEquals(listOf("Port updated to 0x011a."), usb.machine.results)

        val zero = harness()
        zero.start(
            port(),
            known = mapOf(
                BtrxFirmwareOffer.Node.STARBOARD to 0x011A,
                BtrxFirmwareOffer.Node.DESK to 0,
            ),
        )
        passNode(zero, P.DFU_T_PORT, portBuild = 0x011A, starboardBuild = 0x011A)
        assertEquals("Update finished.", zero.machine.message)

        val current = harness()
        current.start(
            starboard(),
            known = mapOf(
                BtrxFirmwareOffer.Node.PORT to 0x011A,
                BtrxFirmwareOffer.Node.DESK to 0x011B,
            ),
        )
        passNode(current, P.DFU_T_STARBOARD, portBuild = 0x011A, starboardBuild = 0x011A)
        assertEquals("All pods updated to 0x011a.", current.machine.message)
        assertEquals(listOf("Starboard updated to 0x011a."), current.machine.results)

        val heard = harness()
        heard.start(port())
        heard.machine.onDeskHealth(heard.t, scanning = 0, build = 0x011A, linkReady = true)
        passNode(heard, P.DFU_T_PORT, portBuild = 0x011A, starboardBuild = 0x011A)
        assertEquals("All pods updated to 0x011a.", heard.machine.message)
    }

    private fun passNode(h: Harness, target: Int, portBuild: Int?, starboardBuild: Int) {
        h.ack(P.DFU_S_ARMED, P.DFU_OP_ARM, token = 3, target = target)
        h.ack(P.DFU_S_RESTARTING, P.DFU_OP_GO, token = 3, target = target, address = ADDR)
        h.tick(h.t + 2_000)
        h.machine.onBootloaderFound(h.t)
        h.machine.onDfuProgress(h.t, 10)
        h.machine.onDfuDone(h.t)
        h.health(scanning = 1, build = starboardBuild, portBuild = portBuild)
    }

    private fun driveToRejoin(h: Harness, target: Int) {
        if (h.machine.phase == BtrxOtaUpdate.Phase.STOP_SCAN) h.tick(h.t + 1_500)
        h.ack(P.DFU_S_ARMED, P.DFU_OP_ARM, token = 3, target = target)
        h.ack(P.DFU_S_RESTARTING, P.DFU_OP_GO, token = 3, target = target, address = ADDR)
        h.tick(h.t + 2_000)
        h.machine.onBootloaderFound(h.t)
        h.machine.onDfuDone(h.t)
    }

    private fun port() = BtrxOtaUpdate.Target(BtrxFirmwareOffer.Node.PORT, 0x0119)
    private fun starboard() = BtrxOtaUpdate.Target(BtrxFirmwareOffer.Node.STARBOARD, 0x0119)
    private fun desk() = BtrxOtaUpdate.Target(BtrxFirmwareOffer.Node.DESK, 0x0119)

    private class Transport : BtrxOtaUpdate.Transport {
        var starboardStops = 0
        val dfu = ArrayList<Triple<Int, Int, Long>>()
        override fun setListenIgnore() {}
        override fun sendStarboardStop(): Boolean { starboardStops++; return true }
        var starboardStarts = 0
        override fun sendStarboardStart(): Boolean { starboardStarts++; return true }
        override fun sendDeskStop() {}
        override fun sendDfu(target: Int, op: Int, token: Long) { dfu += Triple(target, op, token) }
        fun arms() = dfu.count { it.second == P.DFU_OP_ARM }
        fun gos() = dfu.count { it.second == P.DFU_OP_GO }
        fun armTargets() = dfu.filter { it.second == P.DFU_OP_ARM }.map { it.first }
    }

    private class FakeDfu : BtrxOtaUpdate.Dfu {
        val started = ArrayList<String>()
        override fun find(address: String) {}
        override fun startTransfer(address: String) { started += address }
        override fun abort() {}
    }

    private class Harness {
        val transport = Transport()
        val dfu = FakeDfu()
        val machine = BtrxOtaUpdate(transport, dfu)
        var t = 0L
        fun start(
            vararg nodes: BtrxOtaUpdate.Target,
            settle: Boolean = true,
            known: Map<BtrxFirmwareOffer.Node, Int?> = mapOf(BtrxFirmwareOffer.Node.PORT to 0x011A),
        ) {
            machine.start(
                t, nodes.toList(), 0x011A, BtrxOtaUpdate.ZipSha { true }, true, 0, null, 0,
                knownBuilds = known,
            )
            if (settle && machine.phase == BtrxOtaUpdate.Phase.STOP_SCAN) tick(t + 1_500)
        }
        fun tick(to: Long) { t = to; machine.tick(t) }
        fun health(scanning: Int, build: Int, portBuild: Int?) {
            machine.onStarboardHealth(t, scanning, build, portBuild)
        }
        fun ack(status: Int, op: Int, token: Long = 0, target: Int = P.DFU_T_PORT, address: String = ADDR) {
            machine.onAck(t, P.DfuAck(status, target, op, token, address))
        }
    }

    private fun harness() = Harness()

    @Test
    fun portOnlyOtaSendsStarboardStartWhenPortRejoins() {
        val h = harness()
        h.start(BtrxOtaUpdate.Target(BtrxFirmwareOffer.Node.PORT, 0x0119))
        h.ack(P.DFU_S_ARMED, P.DFU_OP_ARM, token = 0x1111)
        h.ack(P.DFU_S_RESTARTING, P.DFU_OP_GO, token = 0x1111)
        h.machine.onBootloaderFound(h.t)
        h.machine.onDfuDone(h.t)
        h.health(scanning = 0, build = 0x011A, portBuild = 0x011A)
        assertEquals(BtrxOtaUpdate.Phase.DONE, h.machine.phase)
        assertEquals(1, h.transport.starboardStarts)
        assertTrue(h.machine.logs.contains("BBOTA start_scan sent"))
    }

    @Test
    fun starboardOtaDoesNotSendRedundantStartAfterStarboardReboots() {
        val h = harness()
        h.start(BtrxOtaUpdate.Target(BtrxFirmwareOffer.Node.STARBOARD, 0x0119))
        h.ack(P.DFU_S_ARMED, P.DFU_OP_ARM, token = 0x2222, target = P.DFU_T_STARBOARD)
        h.ack(P.DFU_S_RESTARTING, P.DFU_OP_GO, token = 0x2222, target = P.DFU_T_STARBOARD)
        h.machine.onBootloaderFound(h.t)
        h.machine.onDfuDone(h.t)
        h.health(scanning = 1, build = 0x011A, portBuild = 0x011A)
        assertEquals(BtrxOtaUpdate.Phase.DONE, h.machine.phase)
        assertEquals(0, h.transport.starboardStarts)
    }

    @Test
    fun cancelAfterStopSendsStarboardStart() {
        val h = harness()
        h.start(BtrxOtaUpdate.Target(BtrxFirmwareOffer.Node.PORT, 0x0119), settle = false)
        h.machine.cancel(h.t + 100)
        assertEquals(BtrxOtaUpdate.Phase.CANCELLED, h.machine.phase)
        assertEquals(1, h.transport.starboardStarts)
    }

    companion object {
        const val ADDR = "AA:05:04:03:02:01"
    }
}
