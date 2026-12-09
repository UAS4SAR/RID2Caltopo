package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** RC-37 wire examples from PROTOCOL.md (build 0x0111). */
class BtrxRc37Test {
    private fun h(s: String) = P.fromHex(s)

    @Test fun srcReportExample() {
        val s = P.parseSrcReport(h("0740e2010005fad87b00020000003412c3ba0832"))
        assertEquals(7, s.rseq)
        assertEquals(123456L, s.tMs)
        assertEquals(0x05, s.flags)
        assertEquals(-6, s.rollX2)
        assertEquals(-40, s.pitchX2)
        assertEquals(123, s.yawX10)
        assertEquals(2, s.attAge)
        assertEquals(1, s.n)
        assertEquals(0x1234, s.records[0].srcId)
        assertEquals(-61, s.records[0].rssiPort)
        assertEquals(-70, s.records[0].rssiStbd)
        assertEquals(8, s.records[0].age)
        assertEquals(2, s.records[0].nPort)
        assertEquals(3, s.records[0].nStbd)
        assertEquals(123296L, s.records[0].readingMs(s.tMs))
        assertEquals(123416L, s.attitudeMs)
        assertEquals("ok,yaw", P.srcFlagNames(s.flags))
    }

    @Test fun srcReportRejectsABadLength() {
        for (bad in listOf(ByteArray(15), h("0740e2010005fad87b00020000003412c3ba08"), ByteArray(14 + 6 * 34))) {
            try {
                P.parseSrcReport(bad); throw AssertionError("accepted ${bad.size}")
            } catch (e: P.PayloadException) {
                assertTrue(e.message!!.contains("SRC_REPORT"))
            }
        }
        val empty = P.parseSrcReport(ByteArray(14))
        assertEquals(0, empty.n)
        val full = P.parseSrcReport(srcRecords(33))
        assertEquals(33, full.n)
        val yaw = h("0740e2010005fad8ffff02000000341280ba0010")
        val none = P.parseSrcReport(yaw)
        assertNull(none.yawX10)
        assertNull(none.records[0].rssiPort)
        assertEquals(0, none.records[0].nPort)
        assertEquals(-70, none.records[0].rssiStbd)
        assertEquals(1, none.records[0].nStbd)
    }

    @Test fun inconsistentCountIsSanitizedAndLoggedOnce() {
        val lines = mutableListOf<String>()
        BtrxRc37Wire.resetInconsistentLog()
        BtrxRc37Wire.inconsistentLog = { lines += it }
        val raw = h("0740e2010005fad87b00020000003412c3ba0830")
        val once = P.parseSrcReport(raw)
        P.parseSrcReport(raw)
        assertNull(once.records[0].rssiPort)
        assertEquals(0, once.records[0].nPort)
        assertEquals(-70, once.records[0].rssiStbd)
        assertEquals(3, once.records[0].nStbd)
        assertEquals(listOf("SRC_REPORT id=0x1234 port count 0 with rssi=-61: treated as no reading"), lines)
        BtrxRc37Wire.inconsistentLog = null
    }

    @Test fun gattqCfgIsSixBytesAndTheAckCarriesProtectId() {
        val req = P.encodeGattqCfg(true, -75, 3, BtrxRc37Wire.GATTQ_ALLOW_TARGET, 0x1234)
        assertEquals("01b503013412", P.hex(req))
        assertEquals(6, req.size)
        val ack = P.parseGattqCfgAck(h("01b50301003412"))
        assertEquals(1, ack.on)
        assertEquals(-75, ack.minRssi)
        assertEquals(3, ack.perMin)
        assertEquals(1, ack.flags)
        assertEquals(0, ack.ok)
        assertEquals(0x1234, ack.protectId)
        val none = P.encodeGattqCfg(true, -75, 3, BtrxRc37Wire.GATTQ_ALLOW_TARGET, BtrxRc37Wire.PROTECT_NONE)
        assertEquals("01b50301ffff", P.hex(none))
        val noneAck = P.parseGattqCfgAck(h("01b5030100ffff"))
        assertEquals(0xFFFF, noneAck.protectId)
        val longer = P.parseGattqCfgAck(h("01b50301003412aa"))
        assertEquals(0x1234, longer.protectId)
        val old = P.parseGattqCfgAck(h("01b0020001"))
        assertEquals(1, old.on)
        assertEquals(-80, old.minRssi)
        assertEquals(2, old.perMin)
        assertEquals(1, old.ok)
        assertNull(old.protectId)
        try {
            P.parseGattqCfgAck(h("01b503010034")); throw AssertionError("6-byte ack accepted")
        } catch (e: P.PayloadException) { }
        try {
            P.parseGattqCfgAck(ByteArray(4)); throw AssertionError("short ack accepted")
        } catch (e: P.PayloadException) { }
    }

    @Test fun protectIdFollowsTheTargetAndDebounces() {
        val g = BtrxGattqProtect()
        assertEquals(BtrxGattqProtect.NONE, g.protectId(0))
        assertNull(g.onTarget(0, 0))
        assertEquals(0x1234, g.onTarget(0x1234, 0))
        g.commit(0x1234, 0)
        assertNull(g.onTarget(0x1234, 1_000))
        assertNull(g.onTarget(0x2222, 1_000))
        assertNull(g.poll(1_999))
        assertEquals(0x2222, g.flush())
        assertEquals(0x2222, g.poll(2_000))
        g.commit(0x2222, 2_000)
        assertNull(g.poll(3_000))
        assertNull(g.onTarget(0x2222, 5_000))

        val rig = rig()
        rig.model.setReadDeviceInfo(false)
        val off = P.decodeFrame(rig.sent.single().second)
        assertEquals(P.GATTQ_CFG, off.type)
        assertEquals("00000000ffff", P.hex(off.payload))
        rig.sent.clear()
        rig.model.setReadDeviceInfo(true)
        assertTrue(rig.sent.isEmpty())
        rig.model.onSrcSample(BtrxSteerSample.fromReport(report(0x1234, 50_000), 0x1234), report(0x1234, 50_000), rig.now)
        assertTrue(rig.sent.isEmpty())
        rig.now += BtrxGattqProtect.DEBOUNCE_MS
        rig.model.tick()
        val on = P.decodeFrame(rig.sent.single().second)
        assertEquals(6, on.payload.size)
        assertEquals("010000003412", P.hex(on.payload))
        assertEquals(0, on.payload[3].toInt() and BtrxRc37Wire.GATTQ_ALLOW_TARGET)
        rig.sent.clear()
        rig.model.onSrcSample(BtrxSteerSample.fromReport(report(0x2222, 60_000), 0x2222), report(0x2222, 60_000), rig.now)
        assertTrue(rig.sent.isEmpty())
        rig.model.onSrcSample(BtrxSteerSample.fromReport(report(0x3333, 40_000), 0x3333), report(0x3333, 40_000), rig.now)
        val cfgs = rig.sent.map { P.decodeFrame(it.second) }.filter { it.type == P.GATTQ_CFG }
        assertEquals(1, cfgs.size)
        assertEquals(6, cfgs[0].payload.size)
        assertEquals("010000003333", P.hex(cfgs[0].payload))
        assertTrue(rig.sent.none { P.decodeFrame(it.second).let { f -> f.type == P.GATTQ_CFG && f.payload.size != 6 } })
        rig.sent.clear()
        rig.now += 5_000
        rig.model.onSrcSample(BtrxSteerSample.fromReport(report(0x3333, 70_000), 0x3333), report(0x3333, 70_000), rig.now)
        rig.model.tick()
        assertTrue(rig.sent.isEmpty())
    }

    private fun srcRecords(n: Int): ByteArray {
        val p = ByteArray(14 + n * 6)
        for (i in 0 until n) {
            val o = 14 + i * 6
            p[o + 2] = BtrxRc37Wire.RSSI_NONE.toByte()
            p[o + 3] = BtrxRc37Wire.RSSI_NONE.toByte()
        }
        return p
    }

    private fun report(id: Int, tMs: Long) = BtrxRc37Wire.SrcReport(
        1, tMs, BtrxRc37Wire.F_ATT_OK, 0, 0, null, 1, 0, 0, 0,
        listOf(BtrxRc37Wire.SrcRecord(id, -60, -62, 1, 2, 3)),
    )

    @Test fun newSignalShortExample() {
        val n = P.parseNewSignal(h("0b3412015544332211c00000"))
        assertEquals(1, n.entries.size)
        assertEquals(0x1234, n.entries[0].srcId)
        assertEquals(1, n.entries[0].addrType)
        assertEquals(0, n.entries[0].pdu)
        assertEquals(false, n.entries[0].full)
        assertEquals(0, n.entries[0].infoHash)
        assertEquals("55", "%02x".format(n.entries[0].mac[0]))
    }

    @Test fun muteAckExampleIsExactlySeven() {
        fun same(a: BtrxRc37Wire.MuteAck) {
            assertEquals(1, a.op)
            assertEquals(0x1234, a.srcId)
            assertEquals(0, a.result)
            assertEquals(0x0042, a.evicted)
            assertEquals(32, a.muteCount)
        }
        same(P.parseMuteAck(h("01341200420020")))
        same(P.parseMuteAck(h("01341200420020AA")))
        same(P.parseMuteAck(h("01341200420020AABB")))
        try {
            P.parseMuteAck(ByteArray(6)); throw AssertionError("short ack accepted")
        } catch (e: P.PayloadException) { }
    }

    @Test fun signalAckAndGattq() {
        val p = P.encodeSignalAck(P.SACK_HAVE, listOf(BtrxRc37Wire.SignalPair(0x1234, 0)))
        assertEquals(5, p.size)
        assertEquals(0, p[0].toInt())
        val ack = P.parseGattqCfgAck(h("01b0020001"))
        assertEquals(1, ack.on)
        assertEquals(-80, ack.minRssi)
        assertEquals(2, ack.perMin)
        assertEquals(1, ack.ok)
    }

    @Test fun signalAckPairsThatFitThePodChannel() {
        val n = P.maxSignalAckPairs(1)
        assertEquals(51, n)
        val frame = BtrxRc37Wire.signalAckFrame(1, 1L, 0, List(n) { BtrxRc37Wire.SignalPair(it + 1, 0) })
        val radio = MeshtasticSerial.toRadioPacket(1L, 2L, P.PRIVATE_APP_PORT, frame, 1)
        assertTrue(radio.size <= BtrxClient.MAX_TO_RADIO_BLE)
        assertTrue(frame.size <= BtrxClient.MAX_SEND_FRAME)
        println("RC37 max SIGNAL_ACK pairs channel=1: $n frame=${frame.size} toradio=${radio.size}")
    }

    @Test fun signalAckFiftyOnePairsFitBothChannels() {
        val pairs = List(51) { BtrxRc37Wire.SignalPair(it + 1, it) }
        val frame = BtrxRc37Wire.signalAckFrame(1, 1L, P.SACK_NEED, pairs)
        val ch0 = MeshtasticSerial.toRadioPacket(1L, 1L, P.PRIVATE_APP_PORT, frame, channel = 0, hopLimit = 0)
        val ch1 = MeshtasticSerial.toRadioPacket(1L, 1L, P.PRIVATE_APP_PORT, frame, channel = 1, hopLimit = 0)
        assertTrue("ch0=${ch0.size}", ch0.size <= BtrxClient.MAX_TO_RADIO_BLE)
        assertTrue("ch1=${ch1.size}", ch1.size <= BtrxClient.MAX_TO_RADIO_BLE)
        assertFalse(ch0[0] == 0x94.toByte() && ch0.getOrNull(1) == 0xC3.toByte())
        println("RC37 51-pair ToRadio channel0=${ch0.size} channel1=${ch1.size}")
    }

    @Test fun targetTieGoesToTheLowerSrcId() {
        val t = BtrxSrcTarget()
        val hi = BtrxSrcTarget.Cand(0x0200, -50, 0)
        val lo = BtrxSrcTarget.Cand(0x0100, -50, 0)
        assertEquals(0x0100, t.pick(listOf(hi, lo), 0, 0))
        val held = BtrxSrcTarget()
        assertEquals(0x0300, held.pick(listOf(BtrxSrcTarget.Cand(0x0300, -60, 0)), 0, 0))
        val rivals = listOf(
            BtrxSrcTarget.Cand(0x0300, -60, 1_000),
            BtrxSrcTarget.Cand(0x0200, -57, 1_000),
            BtrxSrcTarget.Cand(0x0100, -57, 1_000),
        )
        assertEquals(0x0300, held.pick(rivals, 0, 1_000))
        assertEquals(0x0100, held.pick(rivals.map { it.copy(readingMs = 2_000) }, 0, 2_000))
    }

    @Test fun focusWinsAndTheOverlayUsesThatSameId() {
        val owner = BtrxSrcTarget()
        val loud = BtrxSrcTarget.Cand(0x0200, -40, 1_000)
        val focus = BtrxSrcTarget.Cand(0x0100, -70, 1_000)
        val id = owner.pick(listOf(loud, focus), 0x0100, 1_000)
        assertEquals(0x0100, id)
        val report = BtrxRc37Wire.SrcReport(
            1, 1_000, BtrxRc37Wire.F_ATT_OK, 0, 0, null, 1, 0, 0, 0,
            listOf(
                BtrxRc37Wire.SrcRecord(0x0200, -40, -42, 1),
                BtrxRc37Wire.SrcRecord(0x0100, -70, -72, 1),
            ),
        )
        val sample = BtrxSteerSample.fromReport(report, id)
        assertEquals(id, sample.srcId)
        val rig = rig()
        rig.model.enginePicksTarget = true
        rig.model.onFrame(rig.srcFrame(report), rig.meta())
        assertNull(rig.model.snapshot().steerOverlay)
        rig.model.onSrcSample(sample, report, rig.now)
        assertEquals(0x0100, rig.model.snapshot().steerOverlay!!.srcId)
        rig.model.onFrame(rig.srcFrame(report), rig.meta())
        assertEquals(0x0100, rig.model.snapshot().steerOverlay!!.srcId)
    }

    @Test fun fingerprintLinkSendsThePodOpTheOldIdHad() {
        val book = BtrxSignalBook()
        book.noteDecision(0x0100, BtrxSignalBook.Decision(muted = true, ignored = true, own = false))
        book.onNewSignal(signal(0x0100, 1), 0)
        val muted = book.onNewSignal(signal(0x0200, 2), 0).links.single()
        assertEquals(0x0100, muted.oldId)
        assertEquals(listOf(P.MUTE_ADD), muted.decision.wireOps())
        val ownBook = BtrxSignalBook()
        ownBook.noteDecision(0x0100, BtrxSignalBook.Decision(false, false, true))
        ownBook.onNewSignal(signal(0x0100, 1), 0)
        val own = ownBook.onNewSignal(signal(0x0200, 2), 0).links.single()
        assertEquals(listOf(P.MUTE_IGNORE), own.decision.wireOps())
        val ignoreBook = BtrxSignalBook()
        ignoreBook.noteDecision(0x0100, BtrxSignalBook.Decision(false, true, false))
        ignoreBook.onNewSignal(signal(0x0100, 1), 0)
        val ignored = ignoreBook.onNewSignal(signal(0x0200, 2), 0).links.single()
        assertTrue(ignored.decision.wireOps().isEmpty())
        assertTrue(ignored.decision.ignored)

        val rig = rig()
        rig.model.carryDeviceLink(P.MUTE_ADD, 0x0200)
        val add = P.decodeFrame(rig.sent.last().second)
        assertEquals(P.STEER_MUTE, add.type)
        assertEquals("010002", P.hex(add.payload))
        rig.now += BtrxMuteAckTrack.RETRY_MS
        rig.model.onFrame(rig.srcFrame(BtrxRc37Wire.SrcReport(1, 5_000, 0, 0, 0, null, 255, 0, 0, 0, emptyList())), rig.meta())
        val resent = rig.sent.map { P.decodeFrame(it.second) }.filter { it.type == P.STEER_MUTE }
        assertEquals(2, resent.size)
        assertEquals("010002", P.hex(resent[1].payload))

        rig.sent.clear()
        rig.model.carryDeviceLink(P.MUTE_IGNORE, 0x0300)
        val op3 = P.decodeFrame(rig.sent.single().second)
        assertEquals(P.STEER_MUTE, op3.type)
        assertEquals(P.MUTE_IGNORE, P.parseSteerMute(op3.payload).op)
        assertEquals(0x0300, P.parseSteerMute(op3.payload).srcId)
        rig.sent.clear()
        rig.model.carryDeviceLink(P.MUTE_IGNORE, 0x0300)
        assertTrue(rig.sent.isEmpty())
    }

    @Test fun targetHoldsThenYieldsToALouderSource() {
        val t = BtrxSrcTarget()
        val a = BtrxSrcTarget.Cand(1, -60, 0)
        assertEquals(1, t.pick(listOf(a), 0, 0))
        val louder = BtrxSrcTarget.Cand(2, -50, 1000)
        assertEquals(1, t.pick(listOf(a, louder), 0, 1000))
        assertEquals(2, t.pick(listOf(a.copy(readingMs = 2000), louder.copy(readingMs = 2000)), 0, 2000))
    }

    @Test fun muteAckSuccessAndEviction() {
        val m = BtrxMuteAckTrack()
        m.noteSend(P.MUTE_ADD, 0x1234, 0)
        assertTrue(m.onAck(BtrxRc37Wire.MuteAck(P.MUTE_ADD, 0x1234, 0, 0x42, 1))!!.contains("evicted"))
        assertTrue(0x1234 in m.heldIds())
        assertTrue(!m.heldIds().contains(0x42))
    }

    @Test fun healthCableFields() {
        val p = ByteArray(70)
        p[63] = 0x03
        p[64] = 3
        p[65] = 12; p[66] = 0
        p[67] = 0; p[68] = 0
        p[69] = (P.UART_POD_A_FAST or P.UART_POD_B_FAST or P.UART_PORT_STAT_FRESH).toByte()
        val h = P.parseHealth(p)
        assertEquals(0x03, h.gattqState)
        assertEquals(3, h.gattqAttempts)
        assertEquals(12, h.portScanLostPerS)
        assertEquals(0, h.portUartLostPerS)
        val lines = BtrxDeskPodText.cableLines(h)!!
        assertEquals("Pod cable: 0 fallbacks, 0 frames lost/s", lines[0])
        assertEquals("Pod B scan lost: 12/s", lines[1])
        assertEquals("portScanLost=12/s cableLost=0/s fallbacks=0,fresh", BtrxFrameLog.cableLog(h.portScanLostPerS, 0, h.uartState))
        assertNull(h.imuCal)

        val stale = p.copyOf()
        stale[67] = 5
        stale[69] = 0x04
        val hs = P.parseHealth(stale)
        assertEquals("Pod cable: no data, 2 fallbacks, 5 frames lost/s", BtrxDeskPodText.cableLines(hs)!![0])
        assertEquals(
            "portScanLost=12/s cableLost=5/s fallbacks=2,no-data,stale",
            BtrxFrameLog.cableLog(hs.portScanLostPerS, 5, hs.uartState),
        )
    }

    @Test fun healthAcceptsSixtyNineBytesAndShorter() {
        val p69 = ByteArray(69)
        p69[63] = 0x03
        p69[64] = 4
        p69[65] = 7
        p69[67] = 0x34
        p69[68] = 0x12
        val h = P.parseHealth(p69)
        assertEquals(0x03, h.gattqState)
        assertEquals(4, h.gattqAttempts)
        assertEquals(7, h.portScanLostPerS)
        assertEquals(0x1234, h.portUartLostPerS)
        assertNull(h.uartState)
        assertNull(h.imuCal)
        assertFalse(P.healthPortScanStale(p69))
        val lines = BtrxDeskPodText.cableLines(h)!!
        assertEquals("Pod cable: 4660 frames lost/s", lines[0])
        assertEquals("Pod B scan lost: 7/s", lines[1])
        val cable = BtrxFrameLog.cableLog(h.portScanLostPerS, h.portUartLostPerS!!, h.uartState)
        assertEquals("portScanLost=7/s cableLost=4660/s", cable)
        assertFalse(cable.contains("baud"))
        assertFalse(cable.contains("uart="))
        assertFalse(cable.contains("unknown"))
        assertTrue(BtrxFrameLog.describe(P.HEALTH, p69).contains(cable))

        val stale = ByteArray(69)
        stale[65] = 0xFF.toByte()
        stale[66] = 0xFF.toByte()
        stale[67] = 2
        val hs = P.parseHealth(stale)
        assertNull(hs.portScanLostPerS)
        assertEquals(2, hs.portUartLostPerS)
        assertNull(hs.uartState)
        assertTrue(P.healthPortScanStale(stale))
        assertEquals("Pod B scan lost: no data", BtrxDeskPodText.cableLines(hs)!![1])

        val shorter = ByteArray(68)
        shorter[63] = 0x03
        shorter[67] = 9
        val s = P.parseHealth(shorter)
        assertEquals(P.HealthImuCal(0, 0, 0), s.imuCal)
        assertNull(s.gattqState)
        assertNull(s.gattqAttempts)
        assertNull(s.portScanLostPerS)
        assertNull(s.portUartLostPerS)
        assertNull(s.uartState)
        assertNull(BtrxDeskPodText.cableLines(s))
        assertFalse(BtrxFrameLog.describe(P.HEALTH, shorter).contains("cableLost"))
    }

    @Test fun healthSeventyByteZeroTailIsNotBno() {
        val zeros = ByteArray(70)
        zeros[63] = 0x03
        zeros[64] = 3
        zeros[65] = 12; zeros[66] = 0
        zeros[67] = 1; zeros[68] = 0
        zeros[69] = 0x21
        val z = P.parseHealth(zeros)
        assertNull(z.imuCal)
        assertEquals(0x03, z.gattqState)
        assertEquals(3, z.gattqAttempts)
        assertEquals(12, z.portScanLostPerS)
        assertEquals(1, z.portUartLostPerS)
        assertEquals(0x21, z.uartState)
        val imu = BtrxImuCal()
        imu.onHealth(z.imuCal, 1_000)
        assertFalse(imu.sawBno055())
        val compass = imu.view(1_000).compass
        assertNull(compass.calStatus)
        assertNull(compass.hdgQ)
        assertNull(BtrxImuCal.hdgLine(compass.hdgQ, compass.trusted))

        val kept = ByteArray(70)
        kept[60] = 0xFF.toByte()
        kept[61] = 0x3D
        kept[62] = 3
        kept[63] = 0x01
        kept[64] = 2
        val k = P.parseHealth(kept)
        assertEquals(P.HealthImuCal(0xFF, 0x3D, 3), k.imuCal)
        assertEquals(1, k.gattqState)
        assertEquals(2, k.gattqAttempts)
        assertEquals(0, k.portScanLostPerS)
        assertEquals(0, k.portUartLostPerS)
        assertEquals(0, k.uartState)

        val sixtyFive = ByteArray(65)
        sixtyFive[60] = 0xFF.toByte()
        sixtyFive[63] = 0x03
        sixtyFive[64] = 9
        val s65 = P.parseHealth(sixtyFive)
        assertEquals(P.HealthImuCal(0xFF, 0, 0), s65.imuCal)
        assertNull(s65.gattqState)
        assertNull(s65.gattqAttempts)
        assertNull(s65.portScanLostPerS)
        assertNull(s65.portUartLostPerS)
        assertNull(s65.uartState)

        val sixtyThree = ByteArray(63)
        assertEquals(P.HealthImuCal(0, 0, 0), P.parseHealth(sixtyThree).imuCal)

        val sixty = ByteArray(60)
        sixty[59] = 0x03
        val s60 = P.parseHealth(sixty)
        assertEquals(0x03, s60.keyState)
        assertNull(s60.imuCal)
        assertNull(s60.gattqState)
        assertNull(s60.gattqAttempts)
        assertNull(s60.portScanLostPerS)
        assertNull(s60.portUartLostPerS)
        assertNull(s60.uartState)
    }

    private fun signal(id: Int, mac0: Int) = BtrxRc37Wire.NewSignal(
        listOf(BtrxRc37Wire.NewSignalEntry(
            id, 1, 0, false, true, byteArrayOf(mac0.toByte(), 0, 0, 0, 0, 1), 1,
            null, null, null, "Acme", "Pod", "SN1", null, null, true,
        )),
        0,
    )

    private class Rig {
        var now = 10_000L
        val sent = mutableListOf<Pair<Long, ByteArray>>()
        val node = 0x018968BEL
        val podId = 0x45D35AF0L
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
            model.attach(sender)
            model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
            model.onConfigured(0x66C842CAL)
            model.restorePairedPod(BtrxDeskPodModel.PairedPod(node, podId, 0x4C8C125BL, 0x351C2971L))
            val health = ByteArray(44)
            P.putU32(health, 0, 500)
            health[4] = 0x11
            health[5] = 0x01
            health[6] = P.ROLE_STARBOARD.toByte()
            model.onFrame(P.decodeFrame(P.encodeFrame(P.HEALTH, seq = 1, podId = podId, payload = health)), meta())
            sent.clear()
        }

        fun meta() = BtrxClient.RadioMeta(node, 0xFFFFFFFFL, -45, 9.5f, now, false)

        fun srcFrame(st: BtrxRc37Wire.SrcReport): P.Frame {
            val p = ByteArray(14 + st.records.size * BtrxRc37Wire.SRC_REC)
            p[0] = st.rseq.toByte()
            P.putU32(p, 1, st.tMs)
            p[5] = st.flags.toByte()
            p[6] = st.rollX2.toByte()
            p[7] = st.pitchX2.toByte()
            val yaw = st.yawX10 ?: BtrxRc37Wire.YAW_NONE
            p[8] = (yaw and 0xFF).toByte()
            p[9] = ((yaw ushr 8) and 0xFF).toByte()
            p[10] = st.attAge.toByte()
            p[11] = st.muteCount.toByte()
            st.records.forEachIndexed { i, r ->
                val o = 14 + i * BtrxRc37Wire.SRC_REC
                p[o] = (r.srcId and 0xFF).toByte()
                p[o + 1] = ((r.srcId ushr 8) and 0xFF).toByte()
                p[o + 2] = (r.rssiPort ?: BtrxRc37Wire.RSSI_NONE).toByte()
                p[o + 3] = (r.rssiStbd ?: BtrxRc37Wire.RSSI_NONE).toByte()
                p[o + 4] = r.age.toByte()
                p[o + 5] = BtrxRc37Wire.counts(r.nPort, r.nStbd).toByte()
            }
            return P.decodeFrame(P.encodeFrame(P.SRC_REPORT, seq = 2, podId = podId, payload = p))
        }
    }

    private fun rig() = Rig()
}
