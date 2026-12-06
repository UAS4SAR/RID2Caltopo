package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/**
 * Vectors from the btrx R2C integration brief (section 5.3, checked with
 * protocol.py) and from firmware/tools/r2c_sim/test_protocol.py, which were
 * dumped from the firmware's btrx_protocol.cpp.
 */
class BtrxProtocolTest {
    private fun h(s: String) = P.fromHex(s)

    private fun decodeExample(name: String) = P.decodeFrame(h(EXAMPLES.getValue(name)))

    private fun rejection(buf: ByteArray): P.Rejection {
        try {
            P.decodeFrame(buf)
        } catch (e: P.FrameException) {
            return e.reason
        }
        fail("frame was accepted: ${P.hex(buf)}")
        throw AssertionError()
    }

    // ---- CRC and framing ----

    @Test
    fun crc16CcittFalseCheckValue() {
        assertEquals(0x29B1, P.crc16("123456789".toByteArray()))
    }

    @Test
    fun allBriefExamplesDecode() {
        EXAMPLES.forEach { (name, hex) ->
            val f = P.decodeFrame(h(hex))
            assertEquals(name, 1, f.version)
            assertEquals(name, name, f.typeName)
            if (name != "HELLO") assertEquals(name, 0L, f.podId)
        }
    }

    @Test
    fun briefExamplesReEncodeByteForByte() {
        EXAMPLES.forEach { (name, hex) ->
            val f = P.decodeFrame(h(hex))
            assertEquals(name, hex, P.hex(P.encodeFrame(f.type, f.seq, f.podId, f.flags, f.payload)))
        }
    }

    @Test
    fun roleGetEncodesToTheBriefExample() {
        assertEquals(EXAMPLES["ROLE_GET"], P.hex(P.roleGetFrame(1)))
        val f = decodeExample("ROLE_GET")
        assertEquals(P.ROLE_GET, f.type)
        assertEquals(1, f.seq)
        assertEquals(0, f.payload.size)
    }

    @Test
    fun anyOneByteChangeIsRejected() {
        EXAMPLES.forEach { (name, hex) ->
            val good = h(hex)
            for (i in good.indices) {
                val bad = good.copyOf()
                bad[i] = (bad[i].toInt() xor 0x01).toByte()
                val reason = rejection(bad)
                // The length byte can also make the frame look truncated or too long,
                // the version byte is refused before the CRC, and the preamble is checked first.
                val allowed = when (i) {
                    0, 1 -> setOf(P.Rejection.BAD_PREAMBLE)
                    2 -> setOf(P.Rejection.UNSUPPORTED_VERSION)
                    10 -> setOf(P.Rejection.CRC_MISMATCH, P.Rejection.TRUNCATED)
                    else -> setOf(P.Rejection.CRC_MISMATCH)
                }
                assertTrue("$name byte $i -> $reason", reason in allowed)
            }
        }
    }

    @Test
    fun payloadByteChangeFailsTheCrc() {
        val bad = h(EXAMPLES.getValue("DETECT"))
        bad[20] = (bad[20] + 1).toByte()
        assertEquals(P.Rejection.CRC_MISMATCH, rejection(bad))
        val badCrc = h(EXAMPLES.getValue("HELLO"))
        badCrc[badCrc.size - 1] = (badCrc[badCrc.size - 1].toInt() xor 0xFF).toByte()
        assertEquals(P.Rejection.CRC_MISMATCH, rejection(badCrc))
    }

    @Test
    fun versionTwoIsRefusedEvenWithAValidCrc() {
        val frame = h(EXAMPLES.getValue("DETECT"))
        frame[2] = 2
        val len = frame[10].toInt() and 0xFF
        val crc = P.crc16(frame, 2, 11 + len)
        frame[11 + len] = (crc and 0xFF).toByte()
        frame[12 + len] = (crc ushr 8).toByte()
        try {
            P.decodeFrame(frame)
            fail("version 2 accepted")
        } catch (e: P.FrameException) {
            assertEquals(P.Rejection.UNSUPPORTED_VERSION, e.reason)
            assertEquals(2, e.version)
        }
    }

    @Test
    fun shortAndTruncatedFramesAreRejected() {
        assertEquals(P.Rejection.TOO_SHORT, rejection(h("b75201200100000000")))
        val detect = h(EXAMPLES.getValue("DETECT"))
        assertEquals(P.Rejection.TRUNCATED, rejection(detect.copyOf(detect.size - 1)))
        val tooLong = h(EXAMPLES.getValue("ROLE_GET"))
        tooLong[10] = 221.toByte()
        assertEquals(P.Rejection.LENGTH_TOO_LARGE, rejection(tooLong))
    }

    @Test
    fun goldenHelloFrameFromFirmware() {
        val f = decodeExample("HELLO")
        assertEquals(P.HELLO, f.type)
        assertEquals(1, f.seq)
        assertEquals(0xA1B2C3D4L, f.podId)
    }

    // ---- 5.3 example payloads decode to the values shown ----

    @Test
    fun deskPairExample() {
        val f = decodeExample("DESK_PAIR")
        assertEquals(37, f.seq)
        assertEquals(P.DeskPair(open = 1, source = 1, secondsLeft = 60), P.parseDeskPair(f.payload))
    }

    @Test
    fun pairReqExample() {
        val r = P.parsePairReq(decodeExample("PAIR_REQ").payload)
        assertEquals(0L, r.podId)
        assertEquals(0x4C8C125BL, r.devA)
        assertEquals(0x351C2971L, r.devB)
        assertEquals(0x0100, r.buildA)
        assertEquals(0x0100, r.buildB)
        assertEquals(1, r.imuOk)
        assertEquals(P.ROLE_STARBOARD, r.roleA)
        assertEquals(P.ROLE_PORT, r.roleB)
        assertEquals("570b73e9475dfe3f", P.hex(r.nonce))
    }

    @Test
    fun pairAckExample() {
        val f = decodeExample("PAIR_ACK")
        assertEquals(P.F_IS_ACK, f.flags)
        assertEquals(P.PairAck(aOk = 1, bOk = 1, flags = 0), P.parsePairAck(f.payload))
    }

    @Test
    fun timePingExample() {
        val t = P.parseTime(decodeExample("TIME_PING").payload)
        assertEquals(1, t.pingSeq)
        assertEquals(0x12345678L, t.t1)
        assertEquals(0L, t.t2)
        assertEquals(0L, t.t3)
    }

    @Test
    fun detectExampleMatchesTheBrief() {
        val d = P.parseDetect(decodeExample("DETECT").payload)
        assertEquals(356522L, d.windowEndMs)
        assertEquals(2.0, d.rollX2 / 2.0, 0.0)
        assertEquals(-3.0, d.pitchX2 / 2.0, 0.0)
        assertTrue(d.imuOk)
        assertFalse(d.tilted)
        assertEquals(1, d.records.size)
        val r = d.records[0]
        assertEquals("11:22:33:44:55:66", r.address)
        assertEquals("5566", r.addressTail)
        assertEquals(1, r.addressType) // random static
        assertEquals(1, r.deviceClass) // Apple
        assertTrue(r.hasManufacturerData)
        assertFalse(r.longRange)
        assertEquals(-71, r.rssiPort)
        assertEquals(-64, r.rssiStbd)
        assertEquals(9, r.hits)
        assertEquals(850, r.ageMs)
        assertEquals(356522L - 850, d.windowEndMs - r.ageMs)
        assertEquals(0x004C, r.companyId)
        assertEquals(3, r.rxMask)
        // mfg is decoded raw: the bytes after the company ID, exactly as on the wire.
        // This 5.3 example is wrong upstream (mfg_len=4, mfg 4c 00 10 05 repeats the
        // company ID; a real Apple record is mfg_len=2, mfg 10 05) and is being
        // regenerated in UAS4SAR/btrx PR #15. Keep asserting the raw decode of the
        // frame as given; update the vector when the brief is corrected.
        assertEquals(4, r.mfgLen)
        assertEquals("4c001005", P.hex(r.mfg))
        assertEquals(0, r.uuid16)
        assertFalse(r.isRemoteId)
    }

    @Test
    fun healthExample() {
        val hl = P.parseHealth(decodeExample("HEALTH").payload)
        assertEquals(332L, hl.uptimeS)
        assertEquals(0x0100, hl.buildHash)
        assertEquals(P.ROLE_STARBOARD, hl.role)
        assertEquals(1, hl.confirmed)
        assertEquals(P.FLAG_SCANNING, hl.flags)
        assertEquals(24, hl.dieTempC)
        assertEquals(5, hl.advPerSPort)
        assertEquals(6, hl.advPerSStbd)
        assertEquals(-30, hl.loraRssi)
        assertEquals(12, hl.loraSnr)
        assertEquals(2, hl.txPolicy)
        assertEquals(1, hl.scanning)
    }

    // ---- payload vectors from test_protocol.py ----

    @Test
    fun healthPayloadFromFirmware() {
        val hl = P.parseHealth(h("0a00000000010300000000ffff00fc000000000000ecffffff0000000001"))
        assertEquals(10L, hl.uptimeS)
        assertEquals(P.ROLE_DESK_POD, hl.role)
        assertEquals(0xFFFF, hl.bLinkAgeS)
        assertEquals(-4, hl.dieTempC)
        assertEquals(-20, hl.clockOffsetMs)
        assertEquals(1, hl.scanning)
    }

    /** Build 0x010A HEALTH (btrx d74aaec): 46 bytes, scan_lost_per_s u16 at 44; 44 bytes still valid. */
    @Test
    fun health46ScanLostFromBuild010A() {
        val p = ByteArray(46)
        P.putU32(p, 30, 7)
        p[43] = P.EXCL_OWN.toByte()
        p[44] = 0x2A; p[45] = 0x01                                  // 298 per second
        val h = P.parseHealth(p)
        assertEquals(298, h.scanLostPerS)
        assertEquals(7L, h.phoneLost)
        assertEquals(P.EXCL_OWN, h.ext!!.excludeFlags)
        assertNull(P.parseHealth(p.copyOf(44)).scanLostPerS)
        assertEquals(h.ext, P.parseHealth(p.copyOf(44)).ext)
        assertNull(P.parseHealth(p.copyOf(45)).scanLostPerS)
        assertEquals("Drone Pod scan reports lost: 298 per second", org.ncssar.rid2caltopo.btrx.BtrxDeskPodText.scanLostLine(298))
    }

    /** Build 0x0106 HEALTH (PROTOCOL.md): 44 bytes, new fields at 34-43; 30 and 34 still read, longer tolerated. */
    @Test
    fun health44FromBuild0106() {
        val p = ByteArray(44)
        P.putU32(p, 0, 120); p[4] = 0x06; p[5] = 0x01; p[6] = P.ROLE_STARBOARD.toByte()
        P.putU32(p, 30, 3)
        P.putU32(p, 34, 0x00010004L)            // soft-reset + wake-pin
        p[38] = P.PAIR_SRC_APP.toByte()
        p[39] = 0x2C; p[40] = 0x01              // nods_ignored 300
        p[41] = 0x10; p[42] = 0x00              // excluded_per_s 16
        p[43] = (P.EXCL_OWN or P.EXCL_OTHER_BOARD or P.EXCL_DJI).toByte()
        val h = P.parseHealth(p)
        assertEquals(0x0106, h.buildHash)
        assertEquals(3L, h.phoneLost)
        assertEquals(P.HealthExt(0x00010004L, P.PAIR_SRC_APP, 300, 16, 0x0B), h.ext)
        assertEquals("soft-reset,wake-pin", P.resetReasonNames(h.ext!!.resetReason))
        assertEquals("power-on", P.resetReasonNames(0))
        assertEquals("watchdog,0x40000000", P.resetReasonNames(0x40000002L))
        listOf("own-board", "other-board", "dji").forEach { assertTrue(P.excludeFlagNames(0x0B).contains(it)) }
        assertFalse(P.excludeFlagNames(0x0B).contains("desk-pod"))
        assertEquals("app (PAIR_OPEN)", P.pairSourceName(h.ext!!.pairSource))
        assertEquals(h.ext, P.parseHealth(p + ByteArray(6)).ext)   // trailing bytes tolerated
        assertNull(P.parseHealth(p.copyOf(34)).ext)
        assertEquals(3L, P.parseHealth(p.copyOf(34)).phoneLost)
        assertNull(P.parseHealth(p.copyOf(43)).ext)
        assertNull(P.parseHealth(p.copyOf(30)).phoneLost)
        assertNull(h.scanLostPerS)                                  // 44 bytes (0x0106-0x0109): no scan_lost
        val line = BtrxFrameLog.describe(P.HEALTH, p)
        assertTrue(line, line.contains(" phone_lost=3 reset_reason=0x10004(soft-reset,wake-pin) pair_source=app (PAIR_OPEN) nods_ignored=300 excluded_per_s=16 exclude_flags=" +
            P.excludeFlagNames(0x0B)))
        // Desk Pod HEALTH: bytes 38-43 are always 0; only phone_lost and reset_reason are shown
        val desk = p.copyOf().also { it[6] = P.ROLE_DESK_POD.toByte() }
        val deskLine = BtrxFrameLog.describe(P.HEALTH, desk)
        assertTrue(deskLine, deskLine.endsWith(" phone_lost=3 reset_reason=0x10004(soft-reset,wake-pin)"))
        assertFalse(deskLine, deskLine.contains("pair_source"))
        assertEquals("phone/USB-opened", P.deskPairSourceName(2)); assertEquals("app-opened", P.deskPairSourceName(3))
        assertTrue(BtrxFrameLog.describe(P.DESK_PAIR, byteArrayOf(1, 3, 60, 0)).contains("source=app-opened"))
        assertEquals("app and a nod (PAIR_OPEN)", P.pairSourceName(P.PAIR_SRC_APP_NOD))
        assertTrue(P.statusFlagNames(P.FLAG_WAIT_NOD or P.FLAG_SCANNING).contains("waiting-for-nod"))
        assertEquals("this app and a nod (Re-pair)", BtrxDeskPodText.pairSourceText(P.PAIR_SRC_APP_NOD))
        // The app's own DESK_PAIR request has no payload: valid in the tx log, not "payload too short".
        assertEquals("request (opens the Desk Pod pairing window)", BtrxFrameLog.describe(P.DESK_PAIR, ByteArray(0)))
        assertFalse(BtrxFrameLog.format(P.decodeFrame(P.deskPairOpenFrame(1))).contains("too short"))
        assertTrue(BtrxFrameLog.format(P.decodeFrame(P.encodeFrame(P.DESK_PAIR, seq = 2, payload = byteArrayOf(1, 3)))).contains("decode-error"))
        assertEquals("seconds=90", BtrxFrameLog.describe(P.PAIR_OPEN, byteArrayOf(90)))
        assertEquals("seconds=default", BtrxFrameLog.describe(P.PAIR_OPEN, ByteArray(0)))
    }

    @Test
    fun pairOpenAndSavedIgnoreFrames() {
        assertEquals(0x16, P.PAIR_OPEN)
        assertEquals("PAIR_OPEN", P.typeName(P.PAIR_OPEN))
        assertArrayEquals(ByteArray(0), P.pairOpenPayload(null))
        assertArrayEquals(byteArrayOf(30), P.pairOpenPayload(30))
        val f = P.decodeFrame(P.pairOpenFrame(7, 0x45D35AF0L, 90))
        assertEquals(P.PAIR_OPEN, f.type); assertEquals(0x45D35AF0L, f.podId); assertArrayEquals(byteArrayOf(90), f.payload)
        assertEquals(0, P.decodeFrame(P.pairOpenFrame(8, 1L, null)).payload.size)
        val d = P.decodeFrame(P.deskPairOpenFrame(9))
        assertEquals(P.DESK_PAIR, d.type); assertEquals(0L, d.podId); assertEquals(0, d.payload.size)
        // STEER_MUTE op 3 with a large hashed src_id (little-endian), and FILTER_ACK
        val m = P.decodeFrame(P.steerMuteFrame(10, 1L, P.MUTE_IGNORE, 0xF1A3))
        assertArrayEquals(byteArrayOf(3, 0xA3.toByte(), 0xF1.toByte()), m.payload)
        assertEquals("ignore", P.muteOpName(P.MUTE_IGNORE)); assertEquals("unignore", P.muteOpName(P.MUTE_UNIGNORE))
        assertEquals(P.FilterAck(1, P.FILTER_OP_ADD, 1, 0xBEEF, 3), P.parseFilterAck(h("010101efbe03")))
        assertNull(P.parseFilterAck(h("010101efbe03")).srcId)
        assertNull(P.parseFilterAck(h("010101efbe0300")).srcId)   // 7 bytes: no src_id
        assertEquals(P.FilterAck(1, P.FILTER_OP_REMOVE, 0, 0xBEEF, 3, 0xF1A3), P.parseFilterAck(h("010200efbe03a3f1")))
        assertEquals(0, P.parseFilterAck(h("010001efbe030000")).srcId)
        assertEquals("version=1 op=1 ok=1 list_crc=0xbeef stored=3", BtrxFrameLog.describe(P.FILTER_ACK, h("010101efbe03")))
        assertEquals("version=1 op=2 ok=0 list_crc=0xbeef stored=3 src_id=0xf1a3", BtrxFrameLog.describe(P.FILTER_ACK, h("010200efbe03a3f1")))
        assertFalse(P.savedIgnoreSupported(null)); assertFalse(P.savedIgnoreSupported(0x0105)); assertTrue(P.savedIgnoreSupported(0x0106))
    }

    @Test
    fun confirmFramesMatchR2cSim() {
        // Vectors from btrx ec1d105 tools/r2c_sim/protocol.py pack_confirm_req / pack_confirm_rsp.
        assertEquals(0x17, P.CONFIRM_REQ); assertEquals(0x18, P.CONFIRM_RSP)
        assertEquals("CONFIRM_REQ", P.typeName(P.CONFIRM_REQ)); assertEquals("CONFIRM_RSP", P.typeName(P.CONFIRM_RSP))
        assertEquals(P.ConfirmReq(1, P.CFM_ACTION_FACTORY_RESET, 0x1234, 15, P.CFM_ASK), P.parseConfirmReq(h("010234120f00")))
        assertEquals(P.ConfirmReq(1, P.CFM_ACTION_DESK_PAIR, 0xBEEF, 0, P.CFM_DONE_NO_APP), P.parseConfirmReq(h("0101efbe0003")))
        assertEquals(P.ConfirmReq(2, 1, 1, 15, 0), P.parseConfirmReq(h("02010100" + "0f00ff")))  // version kept for the caller; trailing byte ok
        try { P.parseConfirmReq(h("0101efbe00")); fail("5 bytes") } catch (_: P.PayloadException) {}
        assertArrayEquals(h("01341201"), P.confirmRspPayload(0x1234, P.CFM_CONFIRM))
        assertArrayEquals(h("01000003"), P.confirmRspPayload(0, P.CFM_KEEPALIVE))
        val f = P.decodeFrame(P.confirmRspFrame(5, 0xBEEF, P.CFM_SHOWN))
        assertEquals(P.CONFIRM_RSP, f.type); assertEquals(0L, f.podId)
        assertEquals(P.ConfirmRsp(1, 0xBEEF, P.CFM_SHOWN), P.parseConfirmRsp(f.payload))
        assertEquals("version=1 action=factory-reset token=4660 timeout_s=15 state=ask", BtrxFrameLog.describe(P.CONFIRM_REQ, h("010234120f00")))
        assertEquals("version=1 token=0 answer=keepalive", BtrxFrameLog.describe(P.CONFIRM_RSP, h("01000003")))
        assertFalse(P.buttonConfirmSupported(null)); assertFalse(P.buttonConfirmSupported(0x0107)); assertTrue(P.buttonConfirmSupported(0x0108))
    }

    @Test
    fun roleReportPayloadFromFirmware() {
        val r = P.parseRoleReport(h("020200080000015b128c4c71291c35000000000000"))
        assertEquals(P.ROLE_STARBOARD, r.role)
        assertEquals(2, r.source)
        assertEquals(0, r.confirmed)
        assertEquals(P.FLAG_TX_INHIBIT, r.flags)
        assertEquals(0x0100, r.buildHash)
        assertEquals(0x4C8C125BL, r.devId)
        assertEquals(0x351C2971L, r.peerId)
        assertEquals(0L, r.podId)
        assertEquals(0, r.txPolicy)
    }

    @Test
    fun timeCtrlAckAndPairAckPayloadsFromFirmware() {
        assertEquals(300L, P.parseTime(h("070064000000c80000002c0100000000")).t3)
        val ack = P.parseCtrlAck(h("4001010300000004000000"))
        assertEquals(P.START, ack.ackedType)
        assertEquals(1, ack.ackedSeq)
        assertEquals(1, ack.ok)
        assertEquals(3L, ack.sessionId)
        assertEquals(4L, ack.actualMs)
        assertEquals(P.PairAck(1, 0, P.FLAG_PAIRING), P.parsePairAck(h("01001000")))
    }

    @Test
    fun pairReqAndConfirmFramesFromFirmware() {
        val req = P.decodeFrame(h("b75201100201000000001b0100000002000000030000000400050001020101020304050607082ac3"))
        assertEquals(2, req.seq)
        assertEquals(1L, req.podId)
        val fields = P.parsePairReq(req.payload)
        assertEquals(2L, fields.devA)
        assertEquals("0102030405060708", P.hex(fields.nonce))
        val confirm = P.decodeFrame(h(PAIR_CONFIRM_FIRMWARE))
        assertEquals(P.PAIR_CONFIRM, confirm.type)
        assertEquals(3, confirm.seq)
        assertEquals(9L, confirm.podId)
        assertEquals(61, confirm.payload.size)
    }

    @Test
    fun deskPairTooShortIsAPayloadError() {
        assertEquals(P.DeskPair(1, 1, 60), P.parseDeskPair(byteArrayOf(1, 1, 60, 0)))
        try {
            P.parseDeskPair(byteArrayOf(1, 1, 60))
            fail("short DESK_PAIR accepted")
        } catch (_: P.PayloadException) {
        }
    }

    @Test
    fun detectWithTooManyRecordsIsAPayloadError() {
        val p = ByteArray(11)
        p[10] = 8
        try {
            P.parseDetect(p)
            fail("8 records accepted")
        } catch (_: P.PayloadException) {
        }
    }

    @Test
    fun frameLogNeverPrintsTheFullAddress() {
        val line = BtrxFrameLog.format(decodeExample("DETECT"))
        assertTrue(line, line.startsWith("DETECT seq=201 pod=00000000"))
        assertTrue(line, line.contains("..5566"))
        assertFalse(line, line.contains("11:22:33"))
        assertFalse(line, line.contains("112233"))
        assertFalse(line, line.contains("665544"))
    }

    // ---- PAIR_CONFIRM and pod_id (R2C sends) ----

    @Test
    fun pairConfirmEncodesToTheBriefExample() {
        val nonce = h("570b73e9475dfe3f")
        assertEquals(EXAMPLES["PAIR_CONFIRM"], P.hex(P.pairConfirmFrame(seq = 6, podId = 0, nonce = nonce)))
    }

    @Test
    fun pairConfirmWithAssignedPodIdMatchesProtocolPy() {
        // protocol.py: encode_frame(PAIR_CONFIRM, seq=7, pod_id=0x45d35af0, payload=pack_pair_confirm(0x45d35af0, nonce))
        val nonce = h("570b73e9475dfe3f")
        assertEquals(PAIR_CONFIRM_POD_ID, P.hex(P.pairConfirmFrame(seq = 7, podId = 0x45D35AF0L, nonce = nonce)))
    }

    @Test
    fun pairConfirmPayloadReproducesTheFirmwareVector() {
        val f = P.decodeFrame(h(PAIR_CONFIRM_FIRMWARE))
        val payload = P.pairConfirmPayload(
            podId = 9, nonce = h("0102030405060708"), roleA = 2, roleB = 1, confirm = 1,
            channel = 1, psk = ByteArray(16) { 0xAB.toByte() }, name = "btrx",
        )
        assertEquals(P.hex(f.payload), P.hex(payload))
    }

    @Test
    fun pairConfirmRejectsABadNonce() {
        try {
            P.pairConfirmPayload(1, ByteArray(7))
            fail("7-byte nonce accepted")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun podIdIsFnv1aOfDevAAndNeverZero() {
        assertEquals(0x45D35AF0L, P.podIdFor(0x4C8C125BL))
        assertEquals(0xEBEE7337L, P.podIdFor(2))
        assertEquals(0x4B95F515L, P.podIdFor(0))
        for (d in listOf(0L, 1L, 0xFFFFFFFFL, 0x018968BEL)) assertTrue(P.podIdFor(d) != 0L)
    }

    @Test
    fun encodeRejectsOversizedPayload() {
        assertArrayEquals(h(EXAMPLES.getValue("ROLE_GET")), P.encodeFrame(P.ROLE_GET))
        try {
            P.encodeFrame(P.DETECT, payload = ByteArray(221))
            fail("221-byte payload accepted")
        } catch (_: IllegalArgumentException) {
        }
    }

    // ---- steering (firmware 0x0101; vectors from test_protocol.py) ----

    @Test
    fun steerFrameFromFirmwareDecodes() {
        val f = P.decodeFrame(h(STEER_FRAME))
        assertEquals(P.STEER, f.type)
        assertEquals(1, f.seq)
        assertEquals(0x1234L, f.podId)
        assertEquals(27, f.payload.size)
        val s = P.parseSteer(f.payload)
        assertEquals(7, s.steerSeq)
        assertEquals(P.STEER_F_TARGET or P.STEER_F_NEW, s.flags)
        assertTrue(s.target && s.newSource && !s.gated && !s.muted && !s.imuOk && !s.linked)
        assertEquals(0x01020304L, s.windowEndMs)
        assertEquals(321, s.ageMs)
        assertEquals(0xBEEF, s.srcId)
        assertEquals(-61, s.rssiPort)
        assertEquals(-70, s.rssiStbd)
        assertEquals(-58, s.peakRssi)
        assertEquals(3, s.hitsPort)
        assertEquals(4, s.hitsStbd)
        assertEquals(0x004C, s.companyId)
        assertEquals(P.DEV_PHONE, s.devClass)
        assertEquals(2, s.addrType)
        assertEquals("aa0000000055", P.hex(s.macLsbFirst))
        assertEquals("00AA", s.addressTail)
        assertEquals(-6, s.rollX2)
        assertEquals(4, s.pitchX2)
    }

    @Test
    fun steerEncodesToTheFirmwareVector() {
        val s = P.parseSteer(h(STEER_PAYLOAD))
        assertEquals(STEER_PAYLOAD, P.hex(P.steerPayload(s)))
        assertEquals(STEER_FRAME, P.hex(P.encodeFrame(P.STEER, seq = 1, podId = 0x1234L, payload = P.steerPayload(s))))
    }

    @Test
    fun steerWithNoTargetIsAllNotHeard() {
        // pack_steer(1, 0, 5000, 0, 0, -128, -128, -128, 0, 0, 0, 0, 0, bytes(6)), roll/pitch 0
        val payload = h("010088130000000000008080800000000000000000000000000000")
        val s = P.parseSteer(payload)
        assertFalse(s.target)
        assertEquals(5000L, s.windowEndMs)
        assertEquals(0, s.srcId)
        assertFalse(s.portHeard || s.stbdHeard)
        assertEquals(-128, s.peakRssi)
        assertEquals(P.hex(payload), P.hex(P.steerPayload(s)))
    }

    @Test
    fun steerMuteFrameMatchesTheFirmwareVector() {
        assertEquals(STEER_MUTE_FRAME, P.hex(P.steerMuteFrame(2, 0, P.MUTE_ADD, 0x0102)))
        val f = P.decodeFrame(h(STEER_MUTE_FRAME))
        assertEquals(P.STEER_MUTE, f.type)
        assertEquals(P.SteerMute(P.MUTE_ADD, 0x0102), P.parseSteerMute(f.payload))
    }

    @Test
    fun steerMuteCommandBytes() {
        assertEquals("000000", P.hex(P.steerMutePayload(P.MUTE_CLEAR, 0)))
        assertEquals("01efbe", P.hex(P.steerMutePayload(P.MUTE_ADD, 0xBEEF)))
        assertEquals("020700", P.hex(P.steerMutePayload(P.MUTE_REMOVE, 7)))
        val f = P.decodeFrame(P.steerMuteFrame(9, 0x45D35AF0L, P.MUTE_CLEAR))
        assertEquals(0x45D35AF0L, f.podId)
        assertEquals(0, f.flags)
        assertEquals("000000", P.hex(f.payload))
    }

    @Test
    fun steerTooShortIsAPayloadError() {
        try {
            P.parseSteer(ByteArray(26)); fail("short STEER accepted")
        } catch (_: P.PayloadException) {
        }
    }

    @Test
    fun steerFrameLogLine() {
        val line = BtrxFrameLog.format(P.decodeFrame(h(STEER_FRAME)))
        assertTrue(line, line.startsWith("STEER seq=1"))
        assertTrue(line, line.contains("steer_seq=7 steer_flags=target,new src=48879 kind=phone cid=0x004c rssi_port=-61 rssi_stbd=-70 peak=-58 hits_port=3 hits_stbd=4 age_ms=321 [..00AA] addr_type=2"))
        assertTrue(line, line.endsWith("window_end_ms=16909060 roll_x2=-6 pitch_x2=4"))
        val mute = BtrxFrameLog.format(P.decodeFrame(h(STEER_MUTE_FRAME)))
        assertTrue(mute, mute.endsWith("op=add src=258"))
    }

    @Test
    fun firmware0101IsSupported() {
        assertTrue(P.buildSupported(0x0101))
        assertTrue(P.buildSupported(0x0100))
        assertEquals("STEER", P.typeName(0x73))
        assertEquals("STEER_MUTE", P.typeName(0x74))
    }

    // ---- IMU_CAL / IMU_CAL_ACK (firmware 0x0102; protocol.py test vectors) ----

    @Test
    fun imuCalFrameMatchesTheFirmwareVector() {
        assertEquals(IMU_CAL_FRAME, P.hex(P.imuCalFrame(3, 0, P.IMUCAL_OP_STBD, 7)))
        val f = P.decodeFrame(h(IMU_CAL_FRAME))
        assertEquals(P.IMU_CAL, f.type)
        assertEquals(P.ImuCal(P.IMUCAL_OP_STBD, 7), P.parseImuCal(f.payload))
        val g = P.decodeFrame(P.imuCalFrame(9, 0x45D35AF0L, P.IMUCAL_OP_LEVEL, 255))
        assertEquals(0x45D35AF0L, g.podId)
        assertEquals(0, g.flags)
        assertEquals("01ff", P.hex(g.payload))
        assertEquals("0001", P.hex(P.imuCalPayload(P.IMUCAL_OP_CLEAR, 1)))
        assertEquals("0302", P.hex(P.imuCalPayload(P.IMUCAL_OP_QUERY, 2)))
    }

    @Test
    fun imuCalAckRoundTripsTheFirmwareVector() {
        val a = P.parseImuCalAck(h(IMU_CAL_ACK_PAYLOAD))
        assertEquals(P.ImuCalAck(2, 7, 0, 5, 40, -1, 40, 1, 1, listOf(12, -5, 3)), a)
        assertTrue(a.calibrated); assertFalse(a.levelHeld); assertTrue(a.imuOk)
        assertEquals("down", P.imuFaceName(a.face)); assertEquals("aft", P.imuYName(a.yPoints))
        assertEquals(IMU_CAL_ACK_PAYLOAD, P.hex(P.imuCalAckPayload(a)))
        val unknown = P.ImuCalAck(3, 255, 9, 0x06, -128, 127, 255, 255, 255, listOf(-32768, 32767, 0))
        assertEquals(unknown, P.parseImuCalAck(P.imuCalAckPayload(unknown)))
        assertEquals("?", P.imuFaceName(255)); assertEquals("?", P.imuYName(255))
        // As a firmware frame (pod A answers with F_IS_ACK).
        val frame = P.encodeFrame(P.IMU_CAL_ACK, seq = 4, podId = 0x45D35AF0L, flags = P.F_IS_ACK, payload = h(IMU_CAL_ACK_PAYLOAD))
        assertEquals(a, P.parseImuCalAck(P.decodeFrame(frame).payload))
    }

    @Test
    fun imuCalPayloadsTooShortAreRejected() {
        for ((bytes, parse) in listOf<Pair<ByteArray, (ByteArray) -> Unit>>(
            ByteArray(1) to { b -> P.parseImuCal(b) },
            ByteArray(14) to { b -> P.parseImuCalAck(b) },
        )) {
            try { parse(bytes); fail("expected a payload error") } catch (_: P.PayloadException) { }
        }
    }

    @Test
    fun imuCalFrameLogLines() {
        val req = BtrxFrameLog.format(P.decodeFrame(h(IMU_CAL_FRAME)))
        assertTrue(req, req.startsWith("IMU_CAL seq=3"))
        assertTrue(req, req.endsWith("op=starboard tag=7"))
        val ack = BtrxFrameLog.format(P.decodeFrame(P.encodeFrame(P.IMU_CAL_ACK, seq = 4, flags = P.F_IS_ACK, payload = h(IMU_CAL_ACK_PAYLOAD))))
        assertTrue(ack, ack.endsWith("op=starboard tag=7 status=ok cal_flags=calibrated,imu roll_x2=40 pitch_x2=-1 tilt_x2=40 face=down y=aft gyro_bias_x10=12,-5,3"))
    }

    @Test
    fun steerBit6IsTheSavedCalibration() {
        val s = P.parseSteer(P.fromHex(STEER_PAYLOAD))
        assertFalse(s.imuCal)
        val p = P.steerPayload(s); p[1] = (p[1].toInt() or P.STEER_F_IMU_CAL).toByte()
        val c = P.parseSteer(p)
        assertTrue(c.imuCal)
        assertTrue(P.steerFlagNames(c.flags).contains("cal"))
    }

    @Test
    fun firmware0102IsSupported() {
        assertTrue(P.buildSupported(0x0102))
        assertEquals("IMU_CAL", P.typeName(0x75))
        assertEquals("IMU_CAL_ACK", P.typeName(0x76))
    }

    companion object {
        const val IMU_CAL_FRAME = "b75201750300000000000202071644"
        const val IMU_CAL_ACK_PAYLOAD = "0207000528ff2801010c00fbff0300"
        const val STEER_PAYLOAD = "0703040302014101efbec3bac603044c000102aa0000000055fa04"
        const val STEER_FRAME = "b75201730134120000001b0703040302014101efbec3bac603044c000102aa0000000055fa04378f"
        const val STEER_MUTE_FRAME = "b7520174020000000000030102017c69"
        val EXAMPLES = linkedMapOf(
            "ROLE_GET" to "b7520120010000000000005830",
            "DESK_PAIR" to "b75201152500000000000401013c0090ff",
            "PAIR_REQ" to "b7520110ee00000000001b000000005b128c4c71291c3500010001010201570b73e9475dfe3fbd48",
            "PAIR_CONFIRM" to "b75201110600000000003d00000000570b73e9475dfe3f02010100000000000000000000000000000000" +
                "0000000000000000000000000000000000000000000000000000000000005f98",
            "PAIR_ACK" to "b7520112f900000000020401010000e857",
            "TIME_PING" to "b75201300200000000001001007856341200000000000000000000fa86",
            "START" to "b75201400300000000000907000000000000000076b1",
            "DETECT" to "b7520170c9000000000028aa70050004fa010002000152030c66554433221185b9c0094c005a0300044c00100500000000000090c5",
            "HEALTH" to "b7520180af00000000001e4c010000000102020140000000011805000600e20c000000000000020001d190",
            "HELLO" to "b752010101d4c3b2a1000c425452580102000144332211ccbb",
        )
        const val PAIR_CONFIRM_POD_ID = "b752011107f05ad345003df05ad345570b73e9475dfe3f0201010000000000000000000000000000" +
            "00000000000000000000000000000000000000000000000000000000000000009498"
        const val PAIR_CONFIRM_FIRMWARE = "b75201110309000000003d" +
            "0900000001020304050607080201010110" +
            "abababababababababababababababab" +
            "00000000000000000000000000000000" +
            "627472780000000000000000" +
            "74fe"
    }

    // ---- bearing layer extensions (shared vectors with btrx_bearing and the Swift tests) ----

    private fun steer40(count: Int, format: Int = 1, len: Int = 40, target: Boolean = true): ByteArray {
        val p = ByteArray(len)
        p[0] = 9; p[1] = if (target) P.STEER_F_TARGET.toByte() else 0
        P.putU32(p, 2, 123456)
        p[8] = 0x34; p[9] = 0x12
        if (len > 27) p[27] = ((format shl 4) or count).toByte()
        if (len >= 34) { p[28] = 0x05; p[29] = 0x00; p[30] = (-70).toByte(); p[31] = (-128).toByte(); p[32] = 0xF1.toByte(); p[33] = (0x01 or 0x02 or (2 shl 2)).toByte() }
        if (len >= 40) { p[34] = 0x06; p[35] = 0x00; p[36] = (-80).toByte(); p[37] = (-75).toByte(); p[38] = 0x0F; p[39] = (4 shl 2).toByte() }
        return p
    }

    @Test fun buildsAtOrAboveTheMinimumAreSupported() {
        // Field, Nov 16: a 0x0104 Desk Pod was flagged "not in this app's supported list".
        for (b in listOf(0x0100, 0x0101, 0x0102, 0x0103, 0x0104, 0x0105, 0x0200)) {
            assertTrue("0x%04x".format(b), P.buildSupported(b))
            assertEquals("supported", P.buildSupportText(b))
        }
        assertFalse(P.buildSupported(0x00FF))
        assertFalse(P.buildSupported(0))
        assertEquals("older than this app supports; update to 0x0100 or newer", P.buildSupportText(0x00FF))
    }

    @Test fun healthToleratesTrailingBytesFromNewerBuilds() {
        val h40 = ByteArray(40).also { P.putU32(it, 0, 7); it[6] = 3; P.putU32(it, 30, 12L); it[39] = 0x55 }
        val h = P.parseHealth(h40)
        assertEquals(12L, h.phoneLost)
        assertEquals(7L, h.uptimeS)
        // 31-33 bytes: the old 30 fields, no phone_lost.
        assertEquals(null, P.parseHealth(ByteArray(33)).phoneLost)
    }

    @Test fun healthPhoneLostOptional() {
        val h30 = ByteArray(30).also { P.putU32(it, 0, 99); it[6] = 3 }
        assertEquals(null, P.parseHealth(h30).phoneLost)
        val h34 = ByteArray(34).also { P.putU32(it, 0, 99); it[6] = 3; P.putU32(it, 30, 0xFFFFFFFFL) }
        val hl = P.parseHealth(h34)
        assertEquals(0xFFFFFFFFL, hl.phoneLost)
        assertEquals(99L, hl.uptimeS)
        assertEquals(3, hl.role)
    }

    @Test fun steerExtras() {
        assertTrue(P.parseSteer(steer40(0, len = 27)).extras.isEmpty())
        assertTrue(P.parseSteer(steer40(0, len = 28)).extras.isEmpty())
        val one = P.parseSteer(steer40(1, len = 34))
        assertEquals(1, one.extras.size)
        val x = one.extras[0]
        assertEquals(5, x.srcId); assertEquals(-70, x.rssiPort); assertEquals(-128, x.rssiStbd)
        assertEquals(1, x.hitsPort); assertEquals(15, x.hitsStbd)
        assertTrue(x.newSource); assertTrue(x.linked); assertEquals(2, x.devClass)
        val two = P.parseSteer(steer40(2))
        assertEquals(listOf(5, 6), two.extras.map { it.srcId })
        assertEquals(15, two.extras[1].hitsPort); assertEquals(0, two.extras[1].hitsStbd)
        assertFalse(two.extras[1].newSource); assertEquals(4, two.extras[1].devClass)
        assertEquals(1, two.extFormat)
        assertEquals(0x1234, two.srcId)
        // count 3 or a short record: first 27 bytes only.
        assertTrue(P.parseSteer(steer40(3)).let { it.extTruncated && it.extras.isEmpty() })
        assertTrue(P.parseSteer(steer40(1, len = 30)).let { it.extTruncated && it.extras.isEmpty() })
        // format 0 with a count, or no target: no extras.
        assertTrue(P.parseSteer(steer40(1, format = 0, len = 34)).extras.isEmpty())
        assertTrue(P.parseSteer(steer40(1, len = 34, target = false)).extras.isEmpty())
        // future format with 8-byte records: first 6 bytes of each read.
        val f2 = steer40(2, format = 2, len = 44)
        f2[28] = 7; f2[36] = 8; f2[29] = 0; f2[37] = 0
        assertEquals(listOf(7, 8), P.parseSteer(f2).extras.map { it.srcId })
        assertNull(P.parseSteer(f2).yaw)
    }

    @Test fun timePingPayloadMatchesPackTime() {
        val p = P.timePingPayload(0x2A, 0x1_0000_0102L)
        assertEquals("2a000201000000000000000000000000", p.joinToString("") { "%02x".format(it.toInt() and 0xFF) })
        val f = P.decodeFrame(P.timePingFrame(3, 0x11223344L, 1, 1000))
        assertEquals(P.TIME_PING, f.type)
        assertEquals(0x11223344L, f.podId)
        assertEquals(1000L, P.parseTime(f.payload).t1)
    }

    private fun steerFormat2Fixture(): File =
        sequenceOf(File("test-fixtures/btrx/steer-format2.tsv"), File("../test-fixtures/btrx/steer-format2.tsv"))
            .first { it.isFile }

    @Test fun steerFormat2SharedVectors() {
        val rows = steerFormat2Fixture().readLines().filter { it.isNotEmpty() && !it.startsWith("#") }
        assertEquals(16, rows.size)
        for (line in rows) {
            val c = line.split("	")
            val name = c[0]
            val s = P.parseSteer(h(c[1]))
            assertEquals("$name extras", c[2].toInt(), s.extras.size)
            assertEquals("$name ext_format", c[3].toInt(), s.extFormat)
            assertEquals("$name truncated", c[4] == "1", s.extTruncated)
            if (c[5] == "1") {
                val y = s.yaw
                assertTrue("$name has_yaw", y != null)
                require(y != null)
                assertEquals("$name yaw_x10", c[6].toInt(), y.yawX10)
                assertEquals("$name yaw_fixed", c[7].toInt(), y.yawFixedX10)
                assertEquals("$name bias", c[8].toInt(), y.biasZMdps)
                assertEquals("$name t_off", c[9].toInt(), y.tOffMs)
                assertEquals("$name turns", c[10].toInt(), y.turns)
                val expectFlags = if (c[11].startsWith("0x") || c[11].startsWith("0X")) c[11].substring(2).toInt(16) else c[11].toInt()
                assertEquals("$name yflags", expectFlags, y.yflags)
            } else {
                assertNull("$name no yaw", s.yaw)
            }
        }
    }

    @Test fun steerYawLogLineIsMachineReadable() {
        val row = steerFormat2Fixture().readLines().first { it.startsWith("fmt2_0extra	") }
        val s = P.parseSteer(h(row.split("	")[1]))
        val fields = BtrxYawLog.steerFields(s)
        assertTrue(fields, fields.contains("yaw_x10=123") && fields.contains("yaw_fixed_x10=124") &&
            fields.contains("turns=1") && fields.contains("bias_z_mdps=-345") &&
            fields.contains("t_off_ms=-20") && fields.contains("sample_ms=123436") && fields.contains("yflags=0x03"))
        val line = BtrxFrameLog.describe(P.STEER, h(row.split("	")[1]))
        assertTrue(line, line.contains("ext_format=2") && line.contains("yaw_x10=123") && line.contains("sample_ms=123436"))
        val gyro = BtrxYawLog.steerLine(1_700_000_000_000L, s, backlog = false)!!
        assertTrue(gyro, gyro.startsWith("Btrx gyro_yaw arrival_ms=1700000000000") && gyro.contains("window_end_ms=123456"))
        val unknown = P.parseSteer(h(steerFormat2Fixture().readLines().first { it.startsWith("fmt2_0extra_toff_unknown	") }.split("	")[1]))
        assertEquals("-", unknown.yaw!!.sampleMs(unknown.windowEndMs)?.toString() ?: "-")
        assertTrue(BtrxYawLog.steerFields(unknown).contains("sample_ms=-"))
        // format 1 is unchanged and does not grow the log line with yaw fields
        val f1 = steerFormat2Fixture().readLines().first { it.startsWith("fmt1_2extra	") }
        val line1 = BtrxFrameLog.describe(P.STEER, h(f1.split("	")[1]))
        assertTrue(line1, line1.contains("ext_format=1") && !line1.contains("yaw_x10="))
    }

    @Test
    fun keyAckParsesAndNames() {
        val p = ByteArray(6)
        p[0] = 3
        P.putU32(p, 1, 0xA1B2C3D4L)
        p[5] = 1
        assertEquals(P.KeyAck(3, 0xA1B2C3D4L, 1), P.parseKeyAck(p))
        assertEquals("installed (saved)", P.keyAckStatusName(P.KEY_ACK_INSTALLED))
        assertEquals("reserved (retired)", P.keyAckStatusName(1))
        assertEquals("refused or save failed", P.keyAckStatusName(P.KEY_ACK_REFUSED))
        assertEquals("reserved (retired)", P.keyAckStatusName(3))
        assertEquals("reserved (retired)", P.keyAckStatusName(4))
        assertEquals("KEY_SET", P.typeName(P.KEY_SET))
        assertEquals("KEY_ACK", P.typeName(P.KEY_ACK))
        assertEquals("KEY_RESET (retired)", P.typeName(P.KEY_RESET))
        assertEquals("B_CFG (retired)", P.typeName(P.B_CFG))
        assertEquals("ROLE_SET", P.typeName(P.ROLE_SET))
        assertEquals(0x010F, P.BUILD_PAIR_OPEN_NOD)
        assertEquals("status=reserved (retired) key_id=a1b2c3d4 channel=1", BtrxFrameLog.describe(P.KEY_ACK, p))
        val key = ByteArray(39)
        key[0] = 1
        key[1] = 1
        P.putU32(key, 2, 0x01020304L)
        key[6] = 32
        for (i in 7 until key.size) key[i] = 0xEE.toByte()
        val set = BtrxFrameLog.describe(P.KEY_SET, key)
        assertEquals("ver=1 index=1 key_id=01020304", set)
        assertFalse(set, set.contains("ee"))
    }

    @Test
    fun podKeysParsesTheFirmwareExamples() {
        val two = P.parsePodKeys(h("0100060000000000000000020d0c0b0a01c5cbd2a900004433221100000000000202"))
        assertEquals(0, two.flags)
        assertFalse(two.legacy)
        assertEquals(6, two.max)
        assertEquals(0L, two.legacyKeyId)
        assertEquals(2, two.pods.size)
        assertEquals(P.PodKey(0x0a0b0c0dL, 1, 0xa9d2cbc5L, 0, 0), two.pods[0])
        // The second row is pending on channel 2, state 2. The bytes are pend=2, not pend=0.
        assertEquals(P.PodKey(0x11223344L, 0, 0L, 2, 2), two.pods[1])
        val legacy = P.parsePodKeys(h("010106c5cbd2a900000000020d0c0b0a03c5cbd2a900004433221100000000000202"))
        assertEquals(1, legacy.flags)
        assertTrue(legacy.legacy)
        assertEquals(6, legacy.max)
        assertEquals(0xa9d2cbc5L, legacy.legacyKeyId)
        assertEquals(P.PodKey(0x0a0b0c0dL, 3, 0xa9d2cbc5L, 0, 0), legacy.pods[0])
        assertEquals(P.PodKey(0x11223344L, 0, 0L, 2, 2), legacy.pods[1])
        val empty = P.parsePodKeys(h("010006000000000000000000"))
        assertEquals(P.PodKeys(0, 6, 0L, emptyList()), empty)
        val reserved = P.parsePodKeys(h("010206000000000000000000"))
        assertEquals(0x02, reserved.flags)
        assertFalse(reserved.legacy)
        assertTrue(reserved.pods.isEmpty())
        val both = P.parsePodKeys(h("010306c5cbd2a90000000000"))
        assertTrue(both.legacy)
        assertEquals(0x03, both.flags)
        // n = 7 is past the firmware cap and is still parsed when every byte is present.
        val seven = ByteArray(12 + 11 * 7)
        seven[0] = 1; seven[2] = 6; seven[11] = 7
        assertEquals(7, P.parsePodKeys(seven).pods.size)
        assertEquals("POD_KEYS", P.typeName(P.POD_KEYS))
        assertEquals("POD_FORGET", P.typeName(P.POD_FORGET))
    }

    @Test
    fun podKeysRejectsAShortWrongVersionOrTruncatedTable() {
        fun rejected(payload: ByteArray) {
            try {
                P.parsePodKeys(payload)
                fail("expected PayloadException")
            } catch (e: P.PayloadException) {
                assertTrue(e.message, e.message!!.isNotEmpty())
            }
        }
        rejected(ByteArray(11))
        rejected(h("020006000000000000000000"))
        rejected(h("010006000000000000000001"))
        rejected(h("0100060000000000000000020d0c0b0a01c5cbd2a90000"))
    }

    @Test
    fun podKeysFrameDecodesAndTheBuildersMatchTheFirmwareBytes() {
        val raw = h("b752011c05ca42c86600220100060000000000000000020d0c0b0a01c5cbd2a900004433221100000000000202b79d")
        val f = P.decodeFrame(raw)
        assertEquals(P.POD_KEYS, f.type)
        assertEquals(5, f.seq)
        assertEquals(0x66c842caL, f.podId)
        assertEquals(P.PodKey(0x0a0b0c0dL, 1, 0xa9d2cbc5L, 0, 0), P.parsePodKeys(f.payload).pods[0])
        assertEquals("b752011c010000000000003367", P.hex(P.podKeysRequestFrame(1)))
        assertEquals("b752011d020000000000040d0c0b0ad457", P.hex(P.podForgetFrame(2, 0x0a0b0c0dL)))
        val body = BtrxFrameLog.describe(P.POD_KEYS, f.payload)
        assertTrue(body, body.startsWith("ver=1 flags=0x00 max=6 legacy=00000000 n=2 "))
        assertTrue(body, body.contains("!0a0b0c0d ch1 st0 key=a9d2cbc5 pend0"))
        assertTrue(body, body.contains("!11223344 ch0 st2 key=00000000 pend2"))
        assertEquals("request", BtrxFrameLog.describe(P.POD_KEYS, ByteArray(0)))
        assertTrue(BtrxFrameLog.format(P.decodeFrame(P.podKeysRequestFrame(1))).contains("POD_KEYS"))
        assertEquals("!0a0b0c0d", BtrxFrameLog.describe(P.POD_FORGET, P.podForgetFrame(2, 0x0a0b0c0dL).let { P.decodeFrame(it).payload }))
        val legacyForget = ByteArray(4).also { P.putU32(it, 0, 0xFFFFFFFFL) }
        assertEquals("legacy", BtrxFrameLog.describe(P.POD_FORGET, legacyForget))
        val legacyBody = BtrxFrameLog.describe(P.POD_KEYS, h("010106c5cbd2a900000000020d0c0b0a03c5cbd2a900004433221100000000000202"))
        assertTrue(legacyBody, legacyBody.contains("flags=0x01") && legacyBody.contains("legacy=a9d2cbc5") && legacyBody.contains("ch3"))
    }

    @Test
    fun timePingToRadioUsesChannelField3OnlyWhenNonZero() {
        val frame = P.timePingFrame(7, 0x6c001001L, 3, 1000L)
        val to = 0x0a0b0c0dL
        val id = 0x12345678L
        val ch0 = MeshtasticSerial.toRadioPacket(to, id, P.PRIVATE_APP_PORT, frame, channel = 0)
        val ch1 = MeshtasticSerial.toRadioPacket(to, id, P.PRIVATE_APP_PORT, frame, channel = 1)
        assertEquals("0a2e150d0c0b0a2222088002121db7520130070110006c00100300e803000000000000000000000000e6813578563412", P.hex(ch0))
        assertEquals("0a30150d0c0b0a18012222088002121db7520130070110006c00100300e803000000000000000000000000e6813578563412", P.hex(ch1))
    }

    @Test
    fun retiredTypesDecodeAndAreNotBuilt() {
        assertEquals("request, default 60 s", BtrxFrameLog.describe(P.KEY_RESET, ByteArray(0)))
        assertEquals("seconds=45", BtrxFrameLog.describe(P.KEY_RESET, byteArrayOf(45)))
        assertEquals("pairing-held", P.statusFlagNames(P.FLAG_PAIRING_HELD))
        assertFalse(P.statusFlagNames(P.FLAG_PAIRING_HELD).contains("role-mismatch"))
        assertEquals("own IMU, cable peer has none (port board)", P.roleSourceName(P.ROLE_SRC_I2C))
        assertEquals("cable peer has the IMU (starboard board), or a fault with a peer heard", P.roleSourceName(P.ROLE_SRC_UART))
        assertEquals("no cable peer heard (Desk Pod, or fault 'no peer')", P.roleSourceName(P.ROLE_SRC_DEFAULT))
        assertEquals("stored (retired)", P.roleSourceName(P.ROLE_SRC_STORED))
        assertEquals("9", P.roleSourceName(9))
        val role = P.RoleReport(P.ROLE_DESK_POD, P.ROLE_SRC_DEFAULT, 0, P.FLAG_PAIRING_HELD, 0x010F, 1, 0, 0, 0, 2)
        val roleLine = BtrxFrameLog.describe(P.ROLE_REPORT, rolePayload(role))
        assertTrue(roleLine, roleLine.contains("source=no cable peer heard (Desk Pod, or fault 'no peer')") && roleLine.contains("pairing-held"))
        val health = ByteArray(30)
        health[7] = P.ROLE_SRC_UART.toByte()
        assertTrue(BtrxFrameLog.describe(P.HEALTH, health).contains("source=cable"))
        val methods = P::class.java.methods.map { it.name }
        assertFalse(methods.any { it.contains("keyReset", ignoreCase = true) || it.contains("bCfg", ignoreCase = true) })
    }

    private fun rolePayload(r: P.RoleReport): ByteArray {
        val p = ByteArray(21)
        p[0] = r.role.toByte(); p[1] = r.source.toByte(); p[2] = r.confirmed.toByte()
        p[3] = (r.flags and 0xFF).toByte(); p[4] = ((r.flags shr 8) and 0xFF).toByte()
        p[5] = (r.buildHash and 0xFF).toByte(); p[6] = ((r.buildHash shr 8) and 0xFF).toByte()
        P.putU32(p, 7, r.devId); P.putU32(p, 11, r.peerId); P.putU32(p, 15, r.podId)
        p[19] = r.imuWhoami.toByte(); p[20] = r.txPolicy.toByte()
        return p
    }

    @Test
    fun healthKeyStateParsedByLength() {
        val short = ByteArray(59)
        short[58] = 7
        assertNull(P.parseHealth(short).keyState)
        assertFalse(BtrxFrameLog.describe(P.HEALTH, short).contains("key_state"))
        val full = ByteArray(60)
        full[59] = (P.KEY_STATE_RESERVED3 or P.KEY_STATE_PAIRING_KEY).toByte()
        val h = P.parseHealth(full)
        assertEquals(P.KEY_STATE_RESERVED3 or P.KEY_STATE_PAIRING_KEY, h.keyState)
        assertNull(h.imuCal)
        assertTrue(P.keyStateNames(h.keyState!!).contains("reserved3"))
        assertTrue(P.keyStateNames(h.keyState!!).contains("pairing-key"))
        assertFalse(P.keyStateNames(h.keyState!!).contains("reset-wait"))
        val line = BtrxFrameLog.describe(P.HEALTH, full)
        assertTrue(line, line.contains("key_state=") && line.contains("reserved3"))
        assertFalse(line, line.contains("imu_cal"))
        assertEquals(h.power, P.parseHealth(full.copyOf(59)).power)
    }

    /** Golden payloads from firmware r2c_sim protocol.py at 80b42f2 (rc20-vectors.txt), used verbatim. */
    @Test
    fun rc20VectorsParseAndEncodersMatch() {
        assertEquals("04073412", P.hex(P.imuCalPayload(P.IMUCAL_OP_SESSION, 7, 0x1234)))
        assertEquals("0407", P.hex(P.imuCalPayload(P.IMUCAL_OP_SESSION, 7, null)))
        assertEquals("0407", P.hex(P.imuCalPayload(P.IMUCAL_OP_SESSION, 7, 0)))
        assertEquals("0508", P.hex(P.imuCalPayload(P.IMUCAL_OP_SESSION_END, 8)))
        assertEquals("0001", P.hex(P.imuCalPayload(P.IMUCAL_OP_CLEAR, 1)))
        val withAir = P.parseImuCal(h("04073412"))
        assertEquals(P.ImuCal(P.IMUCAL_OP_SESSION, 7, 0x1234), withAir)
        assertEquals(P.ImuCal(P.IMUCAL_OP_SESSION, 7, null), P.parseImuCal(h("0407")))
        assertEquals(P.ImuCal(P.IMUCAL_OP_SESSION_END, 8, null), P.parseImuCal(h("0508")))
        assertEquals(P.ImuCal(P.IMUCAL_OP_CLEAR, 1, null), P.parseImuCal(h("0001")))
        assertTrue(BtrxFrameLog.describe(P.IMU_CAL, h("04073412")).contains("airframe=4660"))
        assertFalse(BtrxFrameLog.describe(P.IMU_CAL, h("0407")).contains("airframe"))

        val lsm = P.parseImuCalAck(h("0103000702ff0a00000100feff0300"))
        assertEquals(1, lsm.op); assertEquals(3, lsm.tag); assertEquals(0, lsm.status); assertEquals(0x07, lsm.flags)
        assertEquals(2, lsm.rollX2); assertEquals(-1, lsm.pitchX2); assertEquals(10, lsm.tiltX2)
        assertEquals(listOf(1, -2, 3), lsm.gyroBiasX10)
        assertNull(lsm.cal); assertNull(lsm.hdgQ); assertNull(lsm.airframe); assertNull(lsm.refUt)
        assertEquals("0103000702ff0a00000100feff0300", P.hex(P.imuCalAckPayload(lsm)))
        assertFalse(BtrxFrameLog.describe(P.IMU_CAL_ACK, h("0103000702ff0a00000100feff0300")).contains("hdg_q"))

        fun ack20(hex: String, op: Int, tag: Int, status: Int, flags: Int, cal: Int, q: Int, air: Int, ref: Int) {
            val a = P.parseImuCalAck(h(hex))
            assertEquals(op, a.op); assertEquals(tag, a.tag); assertEquals(status, a.status); assertEquals(flags, a.flags)
            assertEquals(cal, a.cal); assertEquals(q, a.hdgQ); assertEquals(air, a.airframe); assertEquals(ref, a.refUt)
            assertEquals(hex, P.hex(P.imuCalAckPayload(a)))
        }
        ack20("0407000d0000000000000000000000f401341200", 4, 7, 0, 0x0D, 0xF4, 1, 0x1234, 0)
        ack20("040700350000000000000000000000f703341230", 4, 7, 0, 0x35, 0xF7, 3, 0x1234, 48)
        ack20("04070b050000000000000000000000d100341200", 4, 7, 11, 0x05, 0xD1, 0, 0x1234, 0)
        ack20("04070c0500000000000000000000005000000000", 4, 7, 12, 0x05, 0x50, 0, 0, 0)
        ack20("05090d050000000000000000000000f703000030", 5, 9, 13, 0x05, 0xF7, 3, 0, 48)
        ack20("030400750402000000000000000000f703341230", 3, 4, 0, 0x75, 0xF7, 3, 0x1234, 48)
        val noCompass = P.parseImuCalAck(h("04020a05000000ffff000000000000"))
        assertEquals(10, noCompass.status); assertNull(noCompass.cal); assertEquals(255, noCompass.face)
        val savedLine = BtrxFrameLog.describe(P.IMU_CAL_ACK, h("040700350000000000000000000000f703341230"))
        assertTrue(savedLine, savedLine.contains("cal=3/3/1/3") && savedLine.contains("hdg_q=good") &&
            savedLine.contains("airframe=4660") && savedLine.contains("ref_ut=48") &&
            savedLine.contains("compass-saved") && savedLine.contains("trusted"))
        assertEquals("no compass", P.imuCalStatusName(10))
        assertEquals("field disturbed or chip error", P.imuCalStatusName(11))
        assertEquals("session timed out", P.imuCalStatusName(12))
        assertEquals("no session", P.imuCalStatusName(13))
        assertEquals("compass session", P.imuCalOpName(4))
        assertEquals("end compass session", P.imuCalOpName(5))
        assertEquals("session,compass-saved,trusted,recheck-mount", P.imuCalFlagNames(0x08 or 0x10 or 0x20 or 0x40))
        assertTrue(P.parseImuCalAck(h("0407000d0000000000000000000000f401341200")).sessionOpen)
        assertTrue(P.parseImuCalAck(h("040700350000000000000000000000f703341230")).compassSaved)
        assertTrue(P.parseImuCalAck(h("030400750402000000000000000000f703341230")).repeatPartA)
        assertEquals(3, P.calSys(0xF7)); assertEquals(3, P.calGyro(0xF7)); assertEquals(1, P.calAccel(0xF7)); assertEquals(3, P.calMag(0xF7))
        assertEquals("none", P.hdgQName(0)); assertEquals("poor", P.hdgQName(1)); assertEquals("fair", P.hdgQName(2)); assertEquals("good", P.hdgQName(3))
        assertEquals("9", P.hdgQName(9))

        val o1 = P.parseOrient(h("40e2010087f730d2040040000000000000"))
        assertEquals(123456L, o1.tMs); assertEquals(0x87, o1.flags); assertEquals(0xF7, o1.cal); assertEquals(48, o1.magUt)
        assertEquals(1234, o1.headingX10); assertEquals(123.4, o1.headingDeg!!, 0.001)
        assertEquals(listOf(16384, 0, 0, 0), o1.q)
        assertTrue(o1.ok && o1.magnetic && o1.magCal3 && o1.trusted)
        assertFalse(o1.fieldOff); assertFalse(o1.fullCal3)
        assertEquals("40e2010087f730d2040040000000000000", P.hex(P.orientPayload(o1)))
        val o2 = P.parseOrient(h("88130000435182ffff0000000000000000"))
        assertEquals(5000L, o2.tMs); assertNull(o2.headingX10); assertNull(o2.headingDeg)
        assertTrue(o2.ok && o2.magnetic && o2.fieldOff); assertEquals(130, o2.magUt); assertEquals(0x51, o2.cal)
        assertEquals("88130000435182ffff0000000000000000", P.hex(P.orientPayload(o2)))
        assertEquals(
            "t_ms=123456 flags=ok,magnetic,mag-cal,trusted cal=3/3/1/3 mag_ut=48 heading=123.4 q=16384,0,0,0",
            BtrxFrameLog.describe(P.ORIENT, h("40e2010087f730d2040040000000000000")),
        )
        assertEquals(
            "t_ms=5000 flags=ok,magnetic,field-off cal=1/1/0/1 mag_ut=130 heading=none q=0,0,0,0",
            BtrxFrameLog.describe(P.ORIENT, h("88130000435182ffff0000000000000000")),
        )
        assertEquals("ORIENT", P.typeName(P.ORIENT))
        assertFalse(BtrxClient.ALWAYS_LOGGED.contains(P.ORIENT))
        assertTrue(BtrxClient.ALWAYS_LOGGED.contains(P.POD_KEYS))

        val h63 = P.parseHealth(h("640000000f01020201000001000100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003f73d03"))
        assertEquals(100L, h63.uptimeS); assertEquals(0x010F, h63.buildHash); assertEquals(2, h63.role); assertEquals(2, h63.source)
        assertEquals(1, h63.confirmed); assertEquals(0x03, h63.keyState)
        assertEquals(P.HealthImuCal(0xF7, 0x3D, 3), h63.imuCal)
        val h60 = P.parseHealth(h("640000000f01020201000001000100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003"))
        assertEquals(0x03, h60.keyState); assertNull(h60.imuCal)
        val healthLine = BtrxFrameLog.describe(P.HEALTH, h("640000000f01020201000001000100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003f73d03"))
        assertTrue(healthLine, healthLine.contains("imu_cal=3/3/1/3") && healthLine.contains("imu_cal_flags=calibrated,imu,session,compass-saved,trusted") &&
            healthLine.contains("hdg_q=good") && healthLine.contains("role=starboard") && !healthLine.contains("fault="))
        assertFalse(BtrxFrameLog.describe(P.HEALTH, h("640000000f01020201000001000100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003")).contains("imu_cal"))

        assertEquals("drone-imu-fault", P.roleName(4))
        assertEquals("drone-imu-fault", P.roleName(P.ROLE_DRONE_IMU_FAULT))
        val noPeer = P.parseRoleReport(h("04030009020f01ddccbbaa0000000000000000a000"))
        assertEquals(4, noPeer.role); assertEquals(3, noPeer.source); assertEquals(0x0209, noPeer.flags)
        assertEquals(0xAABBCCDDL, noPeer.devId); assertEquals(0xA0, noPeer.imuWhoami)
        assertEquals("IMU but no cable peer", P.droneFaultKind(noPeer.flags))
        val neither = P.parseRoleReport(h("0402000d000f010100000002000000000000000000"))
        assertEquals(0x000D, neither.flags); assertEquals("no IMU on either board", P.droneFaultKind(neither.flags))
        val both = P.parseRoleReport(h("04020009010f01010000000200000000000000a000"))
        assertEquals(0x0109, both.flags); assertEquals("IMU on both boards", P.droneFaultKind(both.flags))
        assertNull(P.droneFaultKind(0))
        assertEquals("imu-missing", P.statusFlagNames(P.FLAG_IMU_MISSING))
        assertEquals("imu-on-both-boards", P.statusFlagNames(P.FLAG_IMU_BOTH))
        assertEquals("imu-no-peer", P.statusFlagNames(P.FLAG_NO_PEER))
        val roleLine = BtrxFrameLog.describe(P.ROLE_REPORT, h("04030009020f01ddccbbaa0000000000000000a000"))
        assertTrue(roleLine, roleLine.contains("role=4(drone-imu-fault)") && roleLine.contains("imu-no-peer") &&
            roleLine.contains("fault=IMU but no cable peer"))
        assertTrue(BtrxFrameLog.describe(P.ROLE_REPORT, h("0402000d000f010100000002000000000000000000")).contains("fault=no IMU on either board"))
        assertTrue(BtrxFrameLog.describe(P.ROLE_REPORT, h("04020009010f01010000000200000000000000a000")).contains("fault=IMU on both boards"))
        assertEquals("request, default 60 s", BtrxFrameLog.describe(P.KEY_RESET, ByteArray(0)))
        val encoders = P::class.java.methods.map { it.name }
        assertFalse(encoders.any { it.contains("keyReset", ignoreCase = true) })
        assertEquals("KEY_RESET (retired)", P.typeName(P.KEY_RESET))
    }
}
