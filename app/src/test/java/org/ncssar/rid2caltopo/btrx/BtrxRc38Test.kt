package org.ncssar.rid2caltopo.btrx

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** RC-38: fresh pod-build evidence, readiness, and the scan gate. Same names on iOS. */
class BtrxRc38Test {
    @Test fun r4_1_freshInstall() {
        val b = BtrxPodBuild()
        val s = b.status(0L)
        assertTrue(s is BtrxPodBuild.Status.Unknown)
        assertFalse(b.tooOld(0L))
        assertTrue(b.waiting(0L))
    }

    @Test fun r4_2_oldHealthStaleAfter151s() {
        val b = BtrxPodBuild()
        b.onHealth(0x010F, 0L)
        val old = b.status(0L) as BtrxPodBuild.Status.Old
        assertEquals(0x010F, old.build)
        assertTrue(b.tooOld(BtrxPodBuild.FRESH_MS))
        val later = b.status(151_000L)
        assertTrue(later is BtrxPodBuild.Status.Unknown)
        assertFalse(b.tooOld(151_000L))
        assertTrue(b.waiting(151_000L))
    }

    @Test fun r4_3_resetClearsOld() {
        val b = BtrxPodBuild()
        b.onHealth(0x010F, 0L)
        b.reset()
        assertTrue(b.status(1L) is BtrxPodBuild.Status.Unknown)
        assertFalse(b.tooOld(1L))
    }

    @Test fun r4_4_srcReportOrHealthClearsOld() {
        val healed = BtrxPodBuild()
        healed.onHealth(0x010F, 0L)
        healed.onHealth(0x0111, 1_000L)
        val ok = healed.status(1_000L) as BtrxPodBuild.Status.Ok
        assertEquals(0x0111, ok.build)

        val reported = BtrxPodBuild()
        reported.onHealth(0x010F, 0L)
        reported.onSrcReportOrNewSignal(2_000L)
        val cleared = reported.status(2_000L) as BtrxPodBuild.Status.Ok
        assertEquals(0x010F, cleared.build)
        assertFalse(reported.tooOld(2_000L))
    }

    @Test fun r4_5_retiredSteerThenSrcReport() {
        val b = BtrxPodBuild()
        b.onRetired(P.DETECT, 0L)
        b.onRetired(P.GATTQ_GET, 0L)
        b.onRetired(P.GATTQ_RES, 0L)
        assertTrue(b.status(0L) is BtrxPodBuild.Status.Unknown)
        b.onRetired(P.STEER, 1_000L)
        val old = b.status(1_000L) as BtrxPodBuild.Status.Old
        assertNull(old.build)
        b.onSrcReportOrNewSignal(2_000L)
        val ok = b.status(2_000L) as BtrxPodBuild.Status.Ok
        assertNull(ok.build)

        val fresh = BtrxPodBuild()
        fresh.onHealth(0x0111, 0L)
        fresh.onRetired(P.STEER, 1_000L)
        fresh.onRetired(P.DETECT2, 1_000L)
        val stayed = fresh.status(1_000L) as BtrxPodBuild.Status.Ok
        assertEquals(0x0111, stayed.build)
    }

    @Test fun r4_6_deskHealthDoesNotChangePairedStatus() {
        val rig = rig()
        rig.podHealth(0x010F)
        assertTrue(rig.model.podBuildStatus() is BtrxPodBuild.Status.Old)
        rig.dropAndReconnect()
        assertTrue(rig.model.podBuildStatus() is BtrxPodBuild.Status.Unknown)
        assertEquals(0x010F, rig.model.snapshot().droneBuild)
        rig.deskHealth(0x0111)
        assertTrue(rig.model.podBuildStatus() is BtrxPodBuild.Status.Unknown)
        assertEquals(0x010F, rig.model.snapshot().droneBuild)
        assertFalse(rig.model.podBuildStatus().let { it is BtrxPodBuild.Status.Ok })
        assertTrue(BtrxDeskPodText.healthLines(rig.model.snapshot()).contains(BtrxPodBuild.WAITING_FOR_POD))
        assertTrue(BtrxDeskPodText.healthLines(rig.model.snapshot()).none { it.contains("too old") })
    }

    @Test fun r4_7_staleBuildAfterReconnectIsNotTooOld() {
        val rig = rig()
        rig.podHealth(0x010F)
        val marked = rig.model.collectUiGateLogs()
        assertTrue(marked.toString(), marked.any { it.contains(BtrxRc32Text.REASON_FIRMWARE) })
        rig.dropAndReconnect()
        rig.deskHealth(0x0111)
        val input = rig.model.readinessInput(null, false, false, 0)
        val report = BtrxReadiness.evaluate(input)
        val firmware = report.checks.single { it.id == BtrxReadiness.ID_FIRMWARE }
        assertEquals(BtrxReadiness.RESULT_UNKNOWN, firmware.result)
        assertTrue(report.fails.none { it.id == BtrxReadiness.ID_FIRMWARE })
        val gates = rig.model.collectUiGateLogs()
        assertTrue(gates.toString(), gates.none { it.contains(BtrxRc32Text.REASON_FIRMWARE) })
        assertEquals(BtrxScanGate.State.WAITING, rig.model.scanDecision().state)
        assertEquals(BtrxPodBuild.WAITING_FOR_POD, rig.model.scanDecision().hint)
        assertEquals(
            "BBUI scan_gate state=WAITING build=none reason=Waiting for Drone Pod",
            rig.model.collectScanGateLog(),
        )
    }

    @Test fun r4_8_srcReportWithoutHealthPassesLink() {
        val rig = rig()
        rig.podHealth(0x010F)
        rig.dropAndReconnect()
        rig.deskHealth(0x0111)
        rig.model.onFrame(rig.srcFrame(), rig.meta(rig.node))
        val status = rig.model.podBuildStatus() as BtrxPodBuild.Status.Ok
        assertNull(status.build)
        val input = rig.model.readinessInput(null, false, false, 0)
        assertNotNull(input.steerAgeS)
        assertTrue(input.steerAgeS!! <= BtrxReadiness.STEER_FRESH_S)
        assertEquals(true, input.steerImuOk)
        assertEquals(true, input.steerImuCal)
        val report = BtrxReadiness.evaluate(input)
        assertEquals(BtrxReadiness.RESULT_PASS, report.checks.single { it.id == BtrxReadiness.ID_LINK }.result)
        assertEquals(BtrxReadiness.RESULT_PASS, report.checks.single { it.id == BtrxReadiness.ID_FIRMWARE }.result)
        assertEquals(BtrxReadiness.RESULT_PASS, report.checks.single { it.id == BtrxReadiness.ID_IMU_OK }.result)
        assertEquals(BtrxReadiness.RESULT_PASS, report.checks.single { it.id == BtrxReadiness.ID_IMU_MOUNT }.result)
        assertEquals(BtrxReadiness.RESULT_PASS, report.checks.single { it.id == BtrxReadiness.ID_IMU_ROLL }.result)

        val engine = CountingEngine()
        val layer = BtrxBearingLayer(engine, monoUs = { 1_000_000L }, wallMs = { rig.now })
        assertTrue(layer.start(BtrxBearingSettings(), false, true))
        val prev = BtrxRc35.mapCueMode
        BtrxRc35.mapCueMode = BtrxRc35.ListenMode.SCAN
        try {
            layer.onFrame(rig.srcFrame(), rig.meta(rig.node), true, false)
        } finally {
            BtrxRc35.mapCueMode = prev
        }
        assertEquals(1, engine.srcReports)
        assertFalse(layer.firmwareTooOld)
    }

    @Test fun r4_9_layerProcessesReportsAfterOldHealth() {
        val engine = CountingEngine()
        var wall = 5_000L
        val layer = BtrxBearingLayer(engine, monoUs = { 2_000_000L }, wallMs = { wall })
        assertTrue(layer.start(BtrxBearingSettings(), false, true))
        layer.onFrame(healthFrame(0x010F), radio(wall), true, false)
        assertTrue(layer.firmwareTooOld)
        wall += 1_000L
        layer.onFrame(healthFrame(0x0111), radio(wall), true, false)
        assertFalse(layer.firmwareTooOld)
        val prev = BtrxRc35.mapCueMode
        BtrxRc35.mapCueMode = BtrxRc35.ListenMode.SCAN
        try {
            layer.onFrame(srcPayloadFrame(), radio(wall), true, false)
            layer.onFrame(P.Frame(1, P.NEW_SIGNAL, 1, 0L, 0, shortSignal(0x0100, 1)), radio(wall), true, false)
        } finally {
            BtrxRc35.mapCueMode = prev
        }
        assertEquals(1, engine.srcReports)
        assertEquals(1, engine.signals)
        assertFalse(layer.firmwareTooOld)
    }

    @Test fun r4_10_readinessFirmwareAndChip() {
        val unknown = BtrxReadiness.evaluate(flight().copy(
            droneBuild = null,
            podBuild = BtrxPodBuild.Status.Unknown,
            steerAgeS = null,
            steerImuOk = null,
            steerImuCal = null,
            pairedAgeMs = 4_000L,
        ))
        assertEquals(BtrxReadiness.RESULT_UNKNOWN, unknown.checks.single { it.id == BtrxReadiness.ID_FIRMWARE }.result)
        val unknownChip = BtrxReadiness.chip(BtrxMapStatus.Status(BtrxMapStatus.ACTIVE, active = true), unknown)!!
        assertEquals(BtrxMapStatus.ACTIVE_NO_REPORTS, unknownChip.text)
        assertFalse(unknownChip.text.contains("Pod firmware too old"))

        val knownOld = BtrxReadiness.evaluate(flight().copy(
            droneBuild = 0x010F,
            podBuild = BtrxPodBuild.Status.Old(0x010F),
        ))
        val knownFail = knownOld.fails.single { it.id == BtrxReadiness.ID_FIRMWARE }
        assertEquals(BtrxPodBuild.oldText(0x010F), knownFail.text)
        assertTrue(BtrxReadiness.chip(BtrxMapStatus.Status(BtrxMapStatus.ACTIVE, active = true), knownOld)!!.text.contains("Pod firmware too old"))

        val nullOld = BtrxReadiness.evaluate(flight().copy(
            droneBuild = null,
            podBuild = BtrxPodBuild.Status.Old(null),
        ))
        assertEquals(BtrxPodBuild.oldText(null), nullOld.fails.single { it.id == BtrxReadiness.ID_FIRMWARE }.text)
        assertTrue(BtrxReadiness.chip(BtrxMapStatus.Status(BtrxMapStatus.ACTIVE, active = true), nullOld)!!.text.contains("Pod firmware too old"))

        val ok = BtrxReadiness.evaluate(flight().copy(
            droneBuild = 0x0111,
            podBuild = BtrxPodBuild.Status.Ok(0x0111),
        ))
        assertEquals(BtrxReadiness.RESULT_PASS, ok.checks.single { it.id == BtrxReadiness.ID_FIRMWARE }.result)
        val okNull = BtrxReadiness.evaluate(flight().copy(
            droneBuild = null,
            podBuild = BtrxPodBuild.Status.Ok(null),
        ))
        assertEquals(BtrxReadiness.RESULT_PASS, okNull.checks.single { it.id == BtrxReadiness.ID_FIRMWARE }.result)
        assertTrue(ok.checks.none { it.id == BtrxReadiness.ID_FIRMWARE_OLD && it.result == BtrxReadiness.RESULT_ADVISORY })
    }

    @Test fun r4_11_scanGateStatesAndToggle() {
        fun gate(desk: Boolean, paired: Boolean, status: BtrxPodBuild.Status, reporting: Boolean) =
            BtrxScanGate.evaluate(desk, paired, status, reporting)
        assertEquals(BtrxScanGate.State.DESK_NOT_CONNECTED to BtrxScanGate.HINT_DESK, gate(false, true, BtrxPodBuild.Status.Ok(0x0111), true).let { it.state to it.hint })
        assertEquals(BtrxScanGate.State.NO_POD to BtrxScanGate.HINT_NO_POD, gate(true, false, BtrxPodBuild.Status.Ok(0x0111), true).let { it.state to it.hint })
        assertEquals(BtrxScanGate.State.POD_TOO_OLD to BtrxPodBuild.oldText(0x010F), gate(true, true, BtrxPodBuild.Status.Old(0x010F), true).let { it.state to it.hint })
        assertEquals(BtrxScanGate.State.POD_TOO_OLD to BtrxPodBuild.oldText(null), gate(true, true, BtrxPodBuild.Status.Old(null), false).let { it.state to it.hint })
        assertEquals(BtrxScanGate.State.WAITING to BtrxPodBuild.WAITING_FOR_POD, gate(true, true, BtrxPodBuild.Status.Unknown, true).let { it.state to it.hint })
        assertEquals(BtrxScanGate.State.WAITING to BtrxPodBuild.WAITING_FOR_POD, gate(true, true, BtrxPodBuild.Status.Ok(0x0111), false).let { it.state to it.hint })
        val ready = gate(true, true, BtrxPodBuild.Status.Ok(null), true)
        assertEquals(BtrxScanGate.State.READY, ready.state)
        assertNull(ready.hint)

        val session = BtrxRc35.CueSession()
        fun setListenMode(mode: BtrxRc35.ListenMode) { session.setMode(mode, 1L) }
        for (decision in listOf(
            gate(false, false, BtrxPodBuild.Status.Unknown, false),
            gate(true, false, BtrxPodBuild.Status.Unknown, false),
            gate(true, true, BtrxPodBuild.Status.Old(0x010F), false),
            gate(true, true, BtrxPodBuild.Status.Unknown, false),
            ready,
        )) {
            assertTrue(BtrxScanGate.allowsToggle(decision.state))
            setListenMode(BtrxRc35.ListenMode.SCAN)
            assertEquals(BtrxRc35.ListenMode.SCAN, session.modeNow)
            setListenMode(BtrxRc35.ListenMode.IGNORE)
            assertEquals(BtrxRc35.ListenMode.IGNORE, session.modeNow)
        }
    }

    @Test fun r4_12_statusSheetRow() {
        val waiting = BtrxScanGate.evaluate(true, true, BtrxPodBuild.Status.Unknown, false)
        val hidden = BtrxScanGate.sheetRow(BtrxRc35.ListenMode.IGNORE, waiting)
        assertEquals(BtrxScanGate.NEW_SIGNALS, hidden.title)
        assertEquals(BtrxScanGate.MODE_IGNORE, hidden.mode)
        assertEquals(BtrxScanGate.MODE_SCAN, hidden.button)
        assertEquals(BtrxPodBuild.WAITING_FOR_POD, hidden.hint)
        val ready = BtrxScanGate.evaluate(true, true, BtrxPodBuild.Status.Ok(0x0111), true)
        val shown = BtrxScanGate.sheetRow(BtrxRc35.ListenMode.SCAN, ready)
        assertEquals(BtrxScanGate.NEW_SIGNALS, shown.title)
        assertEquals(BtrxScanGate.MODE_SCAN, shown.mode)
        assertEquals(BtrxScanGate.MODE_IGNORE, shown.button)
        assertNull(shown.hint)
    }

    private fun flight() = BtrxReadiness.Input(
        nowMs = 10_000L,
        deskReady = true,
        paired = true,
        pairedAgeMs = 60_000L,
        droneBuild = 0x0111,
        deskBuild = 0x010F,
        steerAgeS = 1f,
        steerImuOk = true,
        steerImuCal = true,
        rollDistrusted = false,
        mountCalibrated = true,
        compassSaved = true,
        compassTrusted = true,
        repeatPartA = false,
        hasBno055 = false,
        yawAgeS = 1f,
        hasDesignator = true,
        liveStreams = 1,
        activeScanRequested = true,
        healthScanMode = BtrxScanMode.ACTIVE,
        scanAckedActive = true,
        deskLoraRssi = -80,
        deskLoraSnr = 8,
        bLinkAgeS = 1,
        clockUnsynced = false,
        droneHealthAgeS = 5f,
        healthImuOk = true,
        healthImuMissing = false,
    )

    private class CountingEngine : BtrxBearingEngine {
        override val available = true
        var srcReports = 0
        var signals = 0
        override fun create(incidentKey: ByteArray, fadeTotalS: Float, fadeShapeP: Float, lagTrace: Boolean) = 7L
        override fun destroy(handle: Long) {}
        override fun pushPose(handle: Long, tUs: Long, pushUs: Long, mask: Int, lat: Double, lon: Double, aglM: Float, yawTrueDeg: Float) = 0
        override fun pushSteer(handle: Long, payload: ByteArray, arrivalUs: Long, pushUs: Long, backlog: Boolean, logInput: Boolean) = 0
        override fun signalMap(handle: Long, srcId: Int, macLsbFirst: ByteArray, addrType: Int): Int {
            signals++; return 0
        }
        override fun pushSrcReport(
            handle: Long, payload: ByteArray, arrivalUs: Long, pushUs: Long, backlog: Boolean,
            targetSrcId: Int, unmappedOut: IntArray, countOut: IntArray,
        ): Int {
            srcReports++; countOut[0] = 0; return 0
        }
        override fun pushTimeSync(handle: Long, t1HostUs: Long, t2PodMs: Long, t3PodMs: Long, t4HostUs: Long) = 0
        override fun pushHealth(handle: Long, hostUs: Long, payload: ByteArray, out: LongArray) = 0
        override fun noteConnected(handle: Long, hostUs: Long) = 0
        override fun noteRendered(handle: Long, seq: Long, hostUs: Long) = 0
        override fun setSourceFlags(handle: Long, keys: LongArray, mask: Int, value: Int) = 0
        override fun setFade(handle: Long, totalS: Float, shapeP: Float) = 0
        override fun setStableSrcIds(handle: Long, stable: Boolean) = 0
        override fun reset(handle: Long, what: Int, key: Long) = 0
        override fun setFocus(handle: Long, key: Long) = 0
        override fun tick(handle: Long, nowUs: Long) = 0
        override fun copySnapshot(handle: Long, rgba: ByteBuffer, fine: ByteBuffer?, trail: DoubleArray?, keys: LongArray, shortIds: ByteArray, meta: DoubleArray) = 0
        override fun copyStats(handle: Long, out: DoubleArray) = 0
        override fun sourcesAt(handle: Long, lat: Double, lon: Double, radiusM: Float, out: IntArray) = 0
        override fun halfStrengthS(totalS: Float, shapeP: Float) = 0f
        override fun drainLog(handle: Long): String? = null
        override fun logInput(handle: Long, line: String) {}
    }

    private class Rig {
        var now = 1_000_000L
        val desk = 0x66C842CAL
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
                override fun sendFrame(to: Long, frame: ByteArray, channel: Int) {}
            }
            model = BtrxDeskPodModel(log, clock = { now })
            model.attach(sender)
            model.onConfigured(desk)
            model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
            model.restorePairedPod(BtrxDeskPodModel.PairedPod(node, podId, 1L, 2L))
            now += 10_000L
        }

        fun meta(from: Long) = BtrxClient.RadioMeta(from, 0xFFFFFFFFL, -45, 9.5f, now, false)

        fun podHealth(build: Int) {
            model.onFrame(healthFrame(build, podId), meta(node))
        }

        fun deskHealth(build: Int) {
            model.onFrame(healthFrame(build, 0L), meta(desk))
        }

        fun dropAndReconnect() {
            model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.RETRY_WAIT))
            model.setLink(BtrxDeskPodModel.LinkStatus(BtrxDeskPodModel.LinkKind.BLUETOOTH, BtrxDeskPodModel.LinkPhase.READY))
        }

        fun srcFrame(): P.Frame = srcPayloadFrame(podId)
    }

    private fun rig() = Rig()
}

private fun healthFrame(build: Int, podId: Long = 1L): P.Frame {
    val payload = ByteArray(44)
    P.putU32(payload, 0, 11L)
    payload[4] = (build and 0xFF).toByte()
    payload[5] = ((build ushr 8) and 0xFF).toByte()
    payload[6] = P.ROLE_STARBOARD.toByte()
    payload[13] = 1
    return P.decodeFrame(P.encodeFrame(P.HEALTH, seq = 1, podId = podId, payload = payload))
}

private fun radio(at: Long) = BtrxClient.RadioMeta(1L, 0L, -40, 8f, at, false)

private fun srcPayloadFrame(podId: Long = 1L): P.Frame {
    val p = ByteArray(14)
    p[0] = 1
    P.putU32(p, 1, 5_000L)
    p[5] = (BtrxRc37Wire.F_ATT_OK or BtrxRc37Wire.F_IMU_CAL).toByte()
    p[6] = 2
    p[7] = 4
    p[8] = 0xFF.toByte()
    p[9] = 0xFF.toByte()
    return P.decodeFrame(P.encodeFrame(P.SRC_REPORT, seq = 2, podId = podId, payload = p))
}

private fun shortSignal(id: Int, mac0: Int): ByteArray {
    val p = ByteArray(12)
    p[0] = 11
    p[1] = (id and 0xFF).toByte()
    p[2] = ((id ushr 8) and 0xFF).toByte()
    p[3] = 1
    p[4] = mac0.toByte()
    return p
}
