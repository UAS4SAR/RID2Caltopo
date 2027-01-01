package org.ncssar.rid2caltopo.btrx

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** Build 485: DFU wire, offer rows, and the OTA state machine. */
class BtrxOta485Test {
    @Test fun dfuReqIsSixBytesLittleEndian() {
        val arm = P.dfuReqPayload(P.DFU_T_PORT, P.DFU_OP_ARM, 0)
        assertEquals(6, arm.size)
        assertEquals(1, arm[0].toInt() and 0xFF)
        assertEquals(1, arm[1].toInt() and 0xFF)
        assertEquals(0, arm[2].toInt() and 0xFF)
        assertEquals(0, arm[5].toInt() and 0xFF)
        val token = 0xA1B2C3D4L
        val go = P.dfuReqPayload(P.DFU_T_STARBOARD, P.DFU_OP_GO, token)
        assertEquals(2, go[0].toInt() and 0xFF)
        assertEquals(2, go[1].toInt() and 0xFF)
        assertEquals(0xD4, go[2].toInt() and 0xFF)
        assertEquals(0xC3, go[3].toInt() and 0xFF)
        assertEquals(0xB2, go[4].toInt() and 0xFF)
        assertEquals(0xA1, go[5].toInt() and 0xFF)
        val frame = P.decodeFrame(P.dfuReqFrame(7, 0x11, P.DFU_T_DESK, P.DFU_OP_ARM, 0))
        assertEquals(P.DFU_REQ, frame.type)
        assertEquals(6, frame.payload.size)
        assertEquals(3, frame.payload[0].toInt() and 0xFF)
    }

    @Test fun dfuAckDecodesAddressMsbFirstAndRejectsShort() {
        val raw = ByteArray(13)
        raw[0] = 1
        raw[1] = 1
        raw[2] = 2
        raw[3] = 0x78
        raw[4] = 0x56
        raw[5] = 0x34
        raw[6] = 0x12
        byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0xAA.toByte()).copyInto(raw, 7)
        val ack = P.parseDfuAck(raw)
        assertEquals(P.DFU_S_RESTARTING, ack.status)
        assertEquals(1, ack.target)
        assertEquals(2, ack.op)
        assertEquals(0x12345678L, ack.token)
        assertEquals("AA:05:04:03:02:01", ack.address)
        assertEquals("RESTARTING", P.dfuStatusName(ack.status))
        try {
            P.parseDfuAck(raw.copyOf(12))
            throw AssertionError("short DFU_ACK was accepted")
        } catch (_: P.PayloadException) {
        }
    }

    @Test fun stopPayloadIsNineBytes() {
        val p = P.stopPayload(0x11223344L, 0x55667788L, 2)
        assertEquals(9, p.size)
        assertEquals(0x44, p[0].toInt() and 0xFF)
        assertEquals(0x33, p[1].toInt() and 0xFF)
        assertEquals(0x22, p[2].toInt() and 0xFF)
        assertEquals(0x11, p[3].toInt() and 0xFF)
        assertEquals(0x88, p[4].toInt() and 0xFF)
        assertEquals(0x77, p[5].toInt() and 0xFF)
        assertEquals(0x66, p[6].toInt() and 0xFF)
        assertEquals(0x55, p[7].toInt() and 0xFF)
        assertEquals(2, p[8].toInt() and 0xFF)
        val frame = P.decodeFrame(P.stopFrame(3, 9, 1, 2, 0))
        assertEquals(P.STOP, frame.type)
        assertEquals(9, frame.payload.size)
    }

    @Test fun portBuildParsesFrom72ByteStarboardHealth() {
        val p70 = ByteArray(70)
        p70[4] = 0x19
        p70[5] = 0x01
        p70[29] = 1
        assertNull(P.parseHealth(p70).portBuild)
        val unknown = p70 + byteArrayOf(0, 0)
        assertEquals(0, P.parseHealth(unknown).portBuild)
        val p72 = p70 + byteArrayOf(0x19, 0x01)
        val h = P.parseHealth(p72)
        assertEquals(0x0119, h.buildHash)
        assertEquals(1, h.scanning)
        assertEquals(0x0119, h.portBuild)
        assertTrue(BtrxFrameLog.describe(P.HEALTH, p72).contains("port_build=0x0119"))
    }

    @Test fun eachStatusReachesTheSpecifiedState() {
        val h = harness()
        h.start(port())
        h.ack(status = P.DFU_S_BAD_REQUEST, op = P.DFU_OP_ARM)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, h.machine.phase)
        assertEquals("The Port refused the update request.", h.machine.message)

        val token = harness()
        token.start(port())
        token.ack(status = P.DFU_S_BAD_TOKEN, op = P.DFU_OP_ARM)
        assertEquals(BtrxOtaUpdate.Phase.ARM, token.machine.phase)
        assertEquals(2, token.transport.arms())
        token.ack(status = P.DFU_S_BAD_TOKEN, op = P.DFU_OP_ARM)
        token.ack(status = P.DFU_S_BAD_TOKEN, op = P.DFU_OP_ARM)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, token.machine.phase)
        assertEquals("The Port rejected the update token.", token.machine.message)
        assertEquals(3, token.transport.arms())

        val busy = harness()
        busy.start(port())
        busy.ack(status = P.DFU_S_BUSY, op = P.DFU_OP_ARM)
        assertEquals(BtrxOtaUpdate.Phase.ARM, busy.machine.phase)
        assertEquals("The Port is busy (scanning, pairing or calibration).", busy.machine.step)
        assertEquals(1, busy.transport.arms())
        busy.tick(busy.t + 1_999)
        assertEquals(1, busy.transport.arms())
        busy.tick(busy.t + 1)
        assertEquals(2, busy.transport.arms())
        assertTrue(busy.machine.logs.any { it == "BBOTA port arm busy retry=1" })

        val silent = harness()
        silent.start(port())
        silent.ack(status = P.DFU_S_PORT_NOT_HEARD, op = P.DFU_OP_ARM)
        assertEquals(BtrxOtaUpdate.Phase.ARM, silent.machine.phase)
        silent.tick(silent.t + 5_000)
        silent.ack(status = P.DFU_S_PORT_NOT_HEARD, op = P.DFU_OP_ARM)
        silent.tick(silent.t + 5_000)
        silent.ack(status = P.DFU_S_PORT_NOT_HEARD, op = P.DFU_OP_ARM)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, silent.machine.phase)
        assertEquals("The starboard board cannot hear the port board.", silent.machine.message)

        val armed = harness()
        armed.start(port())
        armed.ack(status = P.DFU_S_ARMED, op = P.DFU_OP_ARM, token = 0x11)
        assertEquals(BtrxOtaUpdate.Phase.GO, armed.machine.phase)
        assertEquals(0x11L, armed.transport.dfu.last().third)
        armed.ack(status = P.DFU_S_RESTARTING, op = P.DFU_OP_GO, token = 0x11, address = ADDR)
        assertEquals(BtrxOtaUpdate.Phase.BOOTLOADER, armed.machine.phase)
    }

    @Test fun wrongTargetAndShortAckAreIgnored() {
        val h = harness()
        h.start(port())
        h.machine.onAckBytes(h.t, ByteArray(12))
        assertEquals(BtrxOtaUpdate.Phase.ARM, h.machine.phase)
        h.ack(status = P.DFU_S_ARMED, op = P.DFU_OP_ARM, token = 5, target = P.DFU_T_STARBOARD)
        assertEquals(BtrxOtaUpdate.Phase.ARM, h.machine.phase)
        assertEquals(1, h.transport.arms())
        h.ack(status = P.DFU_S_RESTARTING, op = P.DFU_OP_GO, token = 5)
        assertEquals(BtrxOtaUpdate.Phase.ARM, h.machine.phase)
    }

    @Test fun timeoutRetriesTheArmStepThreeTimes() {
        val h = harness()
        h.start(port(), settle = false)
        assertEquals(BtrxOtaUpdate.Phase.STOP_SCAN, h.machine.phase)
        h.tick(1_500)
        assertEquals(1, h.transport.arms())
        h.tick(h.t + 10_000)
        assertEquals(2, h.transport.arms())
        h.tick(h.t + 10_000)
        assertEquals(3, h.transport.arms())
        h.tick(h.t + 10_000)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, h.machine.phase)
        assertEquals("No answer from the Port.", h.machine.message)
        assertEquals(3, h.transport.arms())
        assertTrue(h.machine.logs.any { it.startsWith("BBOTA port arm timeout retry=") })
    }

    @Test fun happyPathUpdatesPortThenStarboardThenDesk() {
        val h = harness()
        h.start(port(), starboard(), desk(), starboardScanning = 1, deskScanning = 1, settle = false)
        assertEquals(listOf("BBOTA start nodes=port,starboard,desk bundled=0x0119", "BBOTA sha256 ok"), h.machine.logs.take(2))
        assertEquals(1, h.transport.ignores)
        assertTrue(h.machine.listenForcedIgnore)
        assertFalse(h.machine.previousListenWasIgnore!!)
        assertFalse(h.machine.restoresListen)
        assertEquals(1, h.transport.starboardStops)
        assertEquals(0, h.transport.deskStops)
        assertTrue(h.machine.logs.contains("BBOTA stop_scan sent"))
        assertEquals(BtrxOtaUpdate.Phase.STOP_SCAN, h.machine.phase)
        assertEquals("Stopping Drone Pod scanning for Port (1 of 3).", h.machine.step)
        h.health(scanning = 1, build = 0x0115, portBuild = 0x0115)
        assertEquals(BtrxOtaUpdate.Phase.STOP_SCAN, h.machine.phase)
        h.tick(1_500)
        assertEquals(BtrxOtaUpdate.Phase.ARM, h.machine.phase)
        assertNull(h.machine.overall)
        finishNode(h, P.DFU_T_PORT, "port", portBuild = 0x0119, starboardBuild = 0x0115)
        assertEquals(BtrxOtaUpdate.Phase.STOP_SCAN, h.machine.phase)
        assertEquals(2, h.transport.starboardStops)
        finishNode(h, P.DFU_T_STARBOARD, "starboard", portBuild = 0x0119, starboardBuild = 0x0119)
        assertEquals(1, h.transport.deskStops)
        finishNode(h, P.DFU_T_DESK, "desk", desk = true)
        assertEquals(BtrxOtaUpdate.Phase.DONE, h.machine.phase)
        assertEquals("All pods updated to 0x0119.", h.machine.message)
        assertEquals(
            listOf(
                "Port updated to 0x0119.",
                "Starboard updated to 0x0119.",
                "Desk Pod updated to 0x0119.",
            ),
            h.machine.results,
        )
        assertTrue(h.machine.logs.contains("BBOTA done ok=port,starboard,desk"))
        assertEquals(listOf(P.DFU_T_PORT, P.DFU_T_STARBOARD, P.DFU_T_DESK), h.transport.armTargets())
        assertFalse(h.machine.logs.any { it.contains("lat=") || it.contains("lon=") })
    }

    @Test fun reversedNodesStillFlashPortBeforeStarboard() {
        val h = harness()
        h.start(starboard(), port(), desk(), starboardScanning = 1, deskScanning = 1, settle = false)
        assertEquals(listOf("BBOTA start nodes=port,starboard,desk bundled=0x0119", "BBOTA sha256 ok"), h.machine.logs.take(2))
        assertEquals("Stopping Drone Pod scanning for Port (1 of 3).", h.machine.step)
    }

    @Test fun starboardAloneIsRefusedWhilePortIsOlder() {
        val h = harness()
        h.start(starboard(), knownPort = 0x0115)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, h.machine.phase)
        assertEquals(BtrxOtaText.PORT_BEFORE_STARBOARD, h.machine.message)
        assertEquals(0, h.transport.arms())
    }

    @Test fun singleNode() {
        val h = harness()
        h.start(starboard(), starboardScanning = 0, knownPort = 0x0119)
        finishNode(h, P.DFU_T_STARBOARD, "starboard", portBuild = 0, starboardBuild = 0x0119)
        assertEquals(BtrxOtaUpdate.Phase.DONE, h.machine.phase)
        assertTrue(h.machine.logs.contains("BBOTA done ok=starboard"))
        assertEquals(0, h.transport.deskStops)
    }

    @Test fun shaMismatchStartsNothing() {
        val h = harness()
        h.zipOk = false
        h.start(port(), starboardScanning = 1)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, h.machine.phase)
        assertEquals("Bundled firmware failed its checksum. Update not started.", h.machine.message)
        assertEquals(0, h.transport.starboardStops)
        assertEquals(0, h.transport.arms())
        assertEquals(0, h.transport.ignores)
        assertTrue(h.machine.logs.contains("BBOTA sha256 mismatch"))
        assertFalse(h.machine.logs.contains("BBOTA sha256 ok"))
    }

    @Test fun scanningThatWillNotStop() {
        val h = harness()
        h.start(port(), starboardScanning = 1, settle = false)
        h.tick(1_499)
        assertEquals(BtrxOtaUpdate.Phase.STOP_SCAN, h.machine.phase)
        h.health(scanning = 1, build = 0x0115, portBuild = 0x0115)
        assertEquals(BtrxOtaUpdate.Phase.STOP_SCAN, h.machine.phase)
        h.tick(1_500)
        assertEquals(BtrxOtaUpdate.Phase.ARM, h.machine.phase)
        assertTrue(h.machine.logs.contains("BBOTA stop_scan unconfirmed; continuing"))
        assertEquals(1, h.transport.arms())
    }

    @Test fun portStillScanningNeedsCtrlAck() {
        val h = harness()
        h.start(port(), starboardScanning = 0, portScanning = 1, settle = false)
        assertEquals(BtrxOtaUpdate.Phase.STOP_SCAN, h.machine.phase)
        h.machine.onStopAck(h.t)
        assertEquals(BtrxOtaUpdate.Phase.ARM, h.machine.phase)
    }

    @Test fun busyThenSuccessAndTokenErrorThenSuccess() {
        val busy = harness()
        busy.start(port())
        busy.ack(status = P.DFU_S_BUSY, op = P.DFU_OP_ARM)
        busy.tick(busy.t + 2_000)
        finishNode(busy, P.DFU_T_PORT, "port", portBuild = 0x0119, starboardBuild = 0x0115)
        assertEquals(BtrxOtaUpdate.Phase.DONE, busy.machine.phase)

        val token = harness()
        token.start(port())
        token.ack(status = P.DFU_S_BAD_TOKEN, op = P.DFU_OP_ARM)
        finishNode(token, P.DFU_T_PORT, "port", portBuild = 0x0119, starboardBuild = 0x0115)
        assertEquals(BtrxOtaUpdate.Phase.DONE, token.machine.phase)
        assertEquals(2, token.transport.arms())
    }

    @Test fun dfuFailureStopsTheSequence() {
        val h = harness()
        h.start(port(), starboard())
        h.ack(status = P.DFU_S_ARMED, op = P.DFU_OP_ARM, token = 4)
        h.ack(status = P.DFU_S_RESTARTING, op = P.DFU_OP_GO, token = 4, address = ADDR)
        h.tick(2_000)
        h.machine.onBootloaderFound(h.t)
        h.machine.onDfuError(h.t, "gatt 133")
        assertEquals(BtrxOtaUpdate.Phase.TRANSFER, h.machine.phase)
        h.machine.onDfuError(h.t, "gatt 133")
        h.machine.onDfuError(h.t, "gatt 133")
        assertEquals(BtrxOtaUpdate.Phase.FAILED, h.machine.phase)
        assertEquals("gatt 133", h.machine.message)
        assertEquals(listOf(P.DFU_T_PORT), h.transport.armTargets())
        assertTrue(h.machine.results.any { it.startsWith("Port not updated:") && it.contains("AdaDFU") })
        assertTrue(h.machine.results.contains("Starboard not updated: not started."))
        assertTrue(h.machine.logs.contains("BBOTA done ok=none fail=port"))
    }

    @Test fun rejoinTimeoutAndWrongBuild() {
        val timeout = harness()
        timeout.start(port())
        driveToRejoin(timeout, P.DFU_T_PORT)
        timeout.health(scanning = 0, build = 0x0115, portBuild = 0x0115)
        assertEquals(BtrxOtaUpdate.Phase.REJOIN, timeout.machine.phase)
        timeout.tick(timeout.t + 120_000)
        assertEquals("The Port did not report back after the update.", timeout.machine.message)

        val wrong = harness()
        wrong.start(port())
        driveToRejoin(wrong, P.DFU_T_PORT)
        wrong.health(scanning = 0, build = 0x0115, portBuild = 0x0118)
        assertEquals(BtrxOtaUpdate.Phase.FAILED, wrong.machine.phase)
        assertEquals("The Port reports 0x0118 after the update.", wrong.machine.message)
    }

    @Test fun cancelBeforeGoAndDuringTransfer() {
        val beforeGo = harness()
        beforeGo.start(port())
        beforeGo.machine.cancel(beforeGo.t)
        assertEquals(BtrxOtaUpdate.Phase.CANCELLED, beforeGo.machine.phase)
        assertEquals("Update cancelled.", beforeGo.machine.message)
        assertNull(beforeGo.machine.detail)
        assertEquals(0, beforeGo.transport.gos())
        assertEquals(0, beforeGo.dfu.aborts)

        val mid = harness()
        mid.start(port())
        mid.ack(status = P.DFU_S_ARMED, op = P.DFU_OP_ARM, token = 9)
        mid.ack(status = P.DFU_S_RESTARTING, op = P.DFU_OP_GO, token = 9, address = ADDR)
        mid.tick(2_000)
        mid.machine.onBootloaderFound(mid.t)
        assertEquals(1, mid.dfu.started.size)
        mid.machine.cancel(mid.t)
        assertEquals(BtrxOtaUpdate.Phase.CANCELLED, mid.machine.phase)
        assertEquals("Update cancelled.", mid.machine.message)
        assertEquals(
            "Port may be in update mode; power-cycle it if it does not come back. Use Finish update if it stays in update mode.",
            mid.machine.detail,
        )
        assertEquals(1, mid.dfu.aborts)
        assertEquals(1, mid.transport.gos())
    }

    @Test fun deskLinkDropThenReconnectConfirmsTheNewBuild() {
        val h = harness()
        h.start(desk(), deskScanning = 0)
        assertEquals(0, h.transport.starboardStops)
        driveToRejoin(h, P.DFU_T_DESK)
        h.machine.onDeskHealth(h.t, scanning = 0, build = 0x0115, linkReady = false)
        assertEquals(BtrxOtaUpdate.Phase.REJOIN, h.machine.phase)
        h.machine.onDeskHealth(h.t, scanning = 0, build = 0x0119, linkReady = false)
        assertEquals(BtrxOtaUpdate.Phase.REJOIN, h.machine.phase)
        h.machine.onDeskHealth(h.t, scanning = 0, build = 0x0115, linkReady = true)
        assertTrue(h.machine.logs.any { it.contains("rejoin old retry=1") })
        assertTrue(
            h.machine.phase == BtrxOtaUpdate.Phase.ARM || h.machine.phase == BtrxOtaUpdate.Phase.STOP_SCAN,
        )
        if (h.machine.phase == BtrxOtaUpdate.Phase.STOP_SCAN) h.tick(h.t + 1_500)
        h.ack(status = P.DFU_S_ARMED, op = P.DFU_OP_ARM, token = 8, target = P.DFU_T_DESK)
        h.ack(status = P.DFU_S_RESTARTING, op = P.DFU_OP_GO, token = 8, target = P.DFU_T_DESK, address = ADDR)
        h.tick(h.t + 2_000)
        h.machine.onBootloaderFound(h.t)
        h.machine.onDfuDone(h.t)
        h.machine.onDeskHealth(h.t, scanning = 0, build = 0x0119, linkReady = true)
        assertEquals(BtrxOtaUpdate.Phase.DONE, h.machine.phase)
        assertTrue(h.machine.logs.contains("BBOTA desk rejoined build=0x0119"))
        assertTrue(h.machine.logs.contains("BBOTA done ok=desk"))
    }

    @Test fun bootloaderMissingFailsTheNode() {
        val h = harness()
        h.start(port())
        h.ack(status = P.DFU_S_ARMED, op = P.DFU_OP_ARM, token = 1)
        h.ack(status = P.DFU_S_RESTARTING, op = P.DFU_OP_GO, token = 1, address = ADDR)
        h.tick(h.t + 1_999)
        assertTrue(h.dfu.found.isEmpty())
        h.tick(h.t + 1)
        assertEquals(listOf(ADDR), h.dfu.found)
        h.tick(h.t + 30_000)
        assertEquals(BtrxOtaUpdate.Phase.BOOTLOADER, h.machine.phase)
        assertEquals(2, h.dfu.found.size)
        h.tick(h.t + 30_000)
        assertEquals("Could not find the Port in update mode.", h.machine.message)
        assertEquals(0, h.dfu.started.size)
    }

    @Test fun offerRowsMatchTheBuildRules() {
        val rows = BtrxFirmwareOffer.rows(
            linkReady = true, pairingAccepted = true,
            portBuild = 0x0110, starboardBuild = 0x0119, deskBuild = 0x0115, bundledBuild = 0x011A,
        )
        assertEquals(listOf(BtrxFirmwareOffer.Node.PORT, BtrxFirmwareOffer.Node.STARBOARD, BtrxFirmwareOffer.Node.DESK), rows.map { it.node })
        assertEquals("Port firmware 0x0110: update over USB required (build >= 0x0119 needed for over-the-air)", rows[0].text)
        assertFalse(rows[0].canUpdate)
        assertEquals("Starboard firmware 0x0119 -> 0x011a", rows[1].text)
        assertTrue(rows[1].canUpdate)
        assertEquals("Desk Pod firmware 0x0115: update over USB required (build >= 0x0119 needed for over-the-air)", rows[2].text)
        assertFalse(rows[2].canUpdate)

        val current = BtrxFirmwareOffer.rows(true, true, 0x0119, 0x0120, 0x0119, 0x0119)
        assertTrue(current.isEmpty())
        assertTrue(BtrxFirmwareOffer.rows(true, true, 0, null, null, 0x0119).isEmpty())
        val starboardUsb = BtrxFirmwareOffer.rows(true, true, 0, 0x0115, null, 0x0119)
        assertEquals("Starboard firmware 0x0115: update over USB required (build >= 0x0119 needed for over-the-air)", starboardUsb.single().text)
        assertFalse(starboardUsb.single().canUpdate)
        assertTrue(BtrxFirmwareOffer.rows(true, true, null, null, null, 0x0119).isEmpty())
        assertTrue(BtrxFirmwareOffer.rows(false, true, 0x0110, 0x0115, 0x0115, 0x0119).isEmpty())
        assertTrue(BtrxFirmwareOffer.rows(true, false, 0x0110, 0x0115, 0x0115, 0x0119).isEmpty())
        val shown = BtrxFirmwareOffer.rows(true, true, null, 0x0115, 0x0115, 0x0119)
        assertTrue(BtrxFirmwareOffer.stripShows(true, true, shown, readinessFailing = true))
        assertFalse(BtrxFirmwareOffer.stripShows(false, true, shown, readinessFailing = true))
        assertEquals("Update pod firmware", BtrxOtaText.SHEET)
        assertEquals("The drone is on the ground and powered.", BtrxOtaText.GROUND)
        assertEquals("Start update", BtrxOtaText.START)
        assertEquals("Cancel", BtrxOtaText.CANCEL)
        assertEquals("Close", BtrxOtaText.CLOSE)
        assertEquals("Update", BtrxOtaText.UPDATE)
        assertEquals("The drone is airborne.", BtrxOtaText.AIRBORNE)
    }

    @Test fun checksumMatchesSha256AndSize() {
        val bytes = byteArrayOf(1, 2, 3, 4)
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(Locale.US, it.toInt() and 0xFF) }
        assertTrue(BtrxFirmwareOffer.checksumMatches(bytes, sha, 4))
        assertFalse(BtrxFirmwareOffer.checksumMatches(bytes, sha, 5))
        assertFalse(BtrxFirmwareOffer.checksumMatches(bytes, "00", 4))
        val manifest = """{"fwBuild":"0x0119","file":"btrx-rak4631-dfu.zip","sha256":"$sha","size":4}"""
        val parsed = BtrxFirmwareOffer.manifest(manifest)
        assertEquals(0x0119, parsed!!.fwBuild)
        assertEquals("btrx-rak4631-dfu.zip", parsed.file)
        assertEquals(sha, parsed.sha256)
        assertEquals(4L, parsed.size)
    }

    private fun port() = BtrxOtaUpdate.Target(BtrxFirmwareOffer.Node.PORT, 0x0115)
    private fun starboard() = BtrxOtaUpdate.Target(BtrxFirmwareOffer.Node.STARBOARD, 0x0115)
    private fun desk() = BtrxOtaUpdate.Target(BtrxFirmwareOffer.Node.DESK, 0x0115)

    private fun finishNode(
        h: Harness,
        target: Int,
        logName: String,
        portBuild: Int? = null,
        starboardBuild: Int = 0x0115,
        desk: Boolean = false,
    ) {
        if (h.machine.phase == BtrxOtaUpdate.Phase.STOP_SCAN) h.tick(h.t + BtrxOtaUpdate.STOP_SETTLE_MS)
        if (h.machine.phase == BtrxOtaUpdate.Phase.STOP_SCAN) h.tick(h.t + BtrxOtaUpdate.DESK_STOP_TIMEOUT_MS)
        h.ack(status = P.DFU_S_ARMED, op = P.DFU_OP_ARM, token = 0xABC, target = target)
        assertTrue(h.machine.logs.any { it == "BBOTA $logName arm token=0" })
        assertTrue(h.machine.logs.any { it == "BBOTA $logName ack status=ARMED" })
        h.ack(status = P.DFU_S_RESTARTING, op = P.DFU_OP_GO, token = 0xABC, target = target, address = ADDR)
        h.tick(h.t + 2_000)
        h.machine.onBootloaderFound(h.t)
        h.machine.onDfuProgress(h.t, 40)
        assertTrue(h.machine.logs.any { it == "BBOTA $logName dfu progress=40" })
        val title = when (target) {
            P.DFU_T_PORT -> "Port"
            P.DFU_T_STARBOARD -> "Starboard"
            else -> "Desk Pod"
        }
        assertTrue(h.machine.progressLine!!.startsWith("Updating $title ("))
        assertTrue(h.machine.progressLine!!.endsWith(": 40%"))
        h.machine.onDfuDone(h.t)
        if (desk) {
            h.machine.onDeskHealth(h.t, scanning = 1, build = 0x0119, linkReady = true)
        } else {
            h.health(scanning = 1, build = starboardBuild, portBuild = portBuild)
        }
        assertTrue(h.machine.logs.any { it == "BBOTA $logName rejoined build=0x0119" })
    }

    private fun driveToRejoin(h: Harness, target: Int) {
        if (h.machine.phase == BtrxOtaUpdate.Phase.STOP_SCAN) h.tick(h.t + BtrxOtaUpdate.STOP_SETTLE_MS)
        h.ack(status = P.DFU_S_ARMED, op = P.DFU_OP_ARM, token = 3, target = target)
        h.ack(status = P.DFU_S_RESTARTING, op = P.DFU_OP_GO, token = 3, target = target, address = ADDR)
        h.tick(h.t + 2_000)
        h.machine.onBootloaderFound(h.t)
        h.machine.onDfuDone(h.t)
        assertEquals(BtrxOtaUpdate.Phase.REJOIN, h.machine.phase)
    }

    private class Transport : BtrxOtaUpdate.Transport {
        var ignores = 0
        var starboardStops = 0
        var deskStops = 0
        val dfu = ArrayList<Triple<Int, Int, Long>>()
        override fun setListenIgnore() { ignores++ }
        override fun sendStarboardStop(): Boolean { starboardStops++; return true }
        override fun sendDeskStop() { deskStops++ }
        override fun sendDfu(target: Int, op: Int, token: Long) { dfu += Triple(target, op, token) }
        fun arms() = dfu.count { it.second == P.DFU_OP_ARM }
        fun gos() = dfu.count { it.second == P.DFU_OP_GO }
        fun armTargets() = dfu.filter { it.second == P.DFU_OP_ARM }.map { it.first }
    }

    private class FakeDfu : BtrxOtaUpdate.Dfu {
        val found = ArrayList<String>()
        val started = ArrayList<String>()
        var aborts = 0
        override fun find(address: String) { found += address }
        override fun startTransfer(address: String) { started += address }
        override fun abort() { aborts++ }
    }

    private class Harness {
        val transport = Transport()
        val dfu = FakeDfu()
        val machine = BtrxOtaUpdate(transport, dfu)
        var t = 0L
        var zipOk = true
        fun start(
            vararg nodes: BtrxOtaUpdate.Target,
            starboardScanning: Int? = 0,
            portScanning: Int? = null,
            deskScanning: Int? = 0,
            settle: Boolean = true,
            knownPort: Int? = 0x0119,
        ) {
            machine.start(
                t, nodes.toList(), 0x0119, BtrxOtaUpdate.ZipSha { zipOk },
                listenWasIgnore = false, starboardScanning, portScanning, deskScanning,
                knownBuilds = mapOf(BtrxFirmwareOffer.Node.PORT to knownPort),
            )
            if (settle && machine.phase == BtrxOtaUpdate.Phase.STOP_SCAN) tick(t + BtrxOtaUpdate.STOP_SETTLE_MS)
        }
        fun tick(to: Long) { t = to; machine.tick(t) }
        fun health(scanning: Int, build: Int, portBuild: Int?) {
            machine.onStarboardHealth(t, scanning, build, portBuild)
        }
        fun ack(
            status: Int,
            op: Int,
            token: Long = 0,
            target: Int = P.DFU_T_PORT,
            address: String = "00:00:00:00:00:00",
        ) {
            machine.onAck(t, P.DfuAck(status, target, op, token, address))
        }
    }

    private fun harness() = Harness()

    companion object {
        const val ADDR = "AA:05:04:03:02:01"
    }
}
