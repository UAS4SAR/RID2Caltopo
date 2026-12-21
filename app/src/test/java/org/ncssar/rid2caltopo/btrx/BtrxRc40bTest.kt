package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkKind
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkPhase
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkStatus
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** RC-40b: no diagnostics before pairing is accepted, and the Drone Pod firmware notice. */
class BtrxRc40bTest {
    @Test fun gate_hidden_before_pairing_accepted() {
        assertFalse(BtrxReadinessStripGate.show(setUp = true, detected = true, choiceApproved = false, linkReady = false))
    }

    @Test fun gate_shown_after_yes() {
        assertTrue(BtrxReadinessStripGate.show(setUp = true, detected = true, choiceApproved = true, linkReady = false))
    }

    @Test fun gate_shown_when_link_ready() {
        assertTrue(BtrxReadinessStripGate.show(setUp = true, detected = true, choiceApproved = false, linkReady = true))
    }

    @Test fun gate_hidden_when_not_detected() {
        assertFalse(BtrxReadinessStripGate.show(setUp = true, detected = false, choiceApproved = true, linkReady = true))
    }

    @Test fun desk_link_text_after_drop_says_reconnecting() {
        val failed = BtrxReadiness.evaluate(BtrxReadiness.Input(deskReady = false, deskLinkLost = true))
        val item = failed.fails.single { it.id == BtrxReadiness.ID_DESK_LINK }
        assertEquals(BtrxReadiness.SHORT_DESK, item.short)
        assertEquals("Desk Pod link lost. Reconnecting...", item.text)
        assertEquals(BtrxReadiness.TEXT_DESK_LOST, item.text)

        val model = model()
        model.setLink(LinkStatus(LinkKind.BLUETOOTH, LinkPhase.READY))
        model.setLink(LinkStatus(LinkKind.BLUETOOTH, LinkPhase.RETRY_WAIT))
        val input = model.readinessInput(null, false, false, 0)
        assertTrue(input.deskLinkLost)
        assertFalse(input.deskReady)
        assertEquals(
            "Desk Pod link lost. Reconnecting...",
            BtrxReadiness.evaluate(input).fails.single { it.id == BtrxReadiness.ID_DESK_LINK }.text,
        )
    }

    @Test fun desk_link_text_never_connected_unchanged() {
        val failed = BtrxReadiness.evaluate(BtrxReadiness.Input(deskReady = false))
        val item = failed.fails.single { it.id == BtrxReadiness.ID_DESK_LINK }
        assertEquals(BtrxReadiness.SHORT_DESK, item.short)
        assertEquals(BtrxReadiness.TEXT_DESK, item.text)
        assertEquals(
            "Desk Pod not connected. Turn the Desk Pod on and wait until the link is ready.",
            item.text,
        )

        val input = model().readinessInput(null, false, false, 0)
        assertFalse(input.deskLinkLost)
        assertEquals(BtrxReadiness.TEXT_DESK, BtrxReadiness.evaluate(input).fails.single { it.id == BtrxReadiness.ID_DESK_LINK }.text)
    }

    @Test fun drone_offer_when_older_than_bundled() {
        assertEquals(
            "Drone Pod firmware 0x0115 \u2013 update to 0x0119 available",
            BtrxFirmwareOffer.droneNotice(ready = true, paired = true, droneBuild = 0x0115, bundledBuild = 0x0119),
        )
        assertEquals(
            "BBOTA drone=0x0115 desk=0x0115 bundled=0x0119 offer=1 drone_offer=1",
            BtrxFirmwareOffer.logLine(0x0115, 0x0115, 0x0119, offer = true, droneOffer = true),
        )
    }

    @Test fun drone_offer_none_when_equal_or_newer_or_unknown_or_unpaired() {
        assertNull(BtrxFirmwareOffer.droneNotice(ready = true, paired = true, droneBuild = 0x0119, bundledBuild = 0x0119))
        assertNull(BtrxFirmwareOffer.droneNotice(ready = true, paired = true, droneBuild = 0x0120, bundledBuild = 0x0119))
        assertNull(BtrxFirmwareOffer.droneNotice(ready = true, paired = true, droneBuild = null, bundledBuild = 0x0119))
        assertNull(BtrxFirmwareOffer.droneNotice(ready = true, paired = true, droneBuild = 0x0115, bundledBuild = null))
        assertNull(BtrxFirmwareOffer.droneNotice(ready = false, paired = true, droneBuild = 0x0115, bundledBuild = 0x0119))
        assertNull(BtrxFirmwareOffer.droneNotice(ready = true, paired = false, droneBuild = 0x0115, bundledBuild = 0x0119))
        assertEquals(
            "BBOTA drone=none desk=none bundled=0x0119 offer=0 drone_offer=0",
            BtrxFirmwareOffer.logLine(null, null, 0x0119, offer = false, droneOffer = false),
        )
    }

    @Test fun drone_build_number_kept_from_backlog_health() {
        val rig = rig()
        rig.model.rememberPairedHint(BtrxDeskPodModel.PairedPod(rig.node, rig.podId, 1L, 2L))
        rig.model.setLink(LinkStatus(LinkKind.BLUETOOTH, LinkPhase.READY))
        rig.health(0x0115, backlog = true)
        assertNull(rig.model.snapshot().pairedPod)
        assertTrue(rig.model.podBuildStatus() is BtrxPodBuild.Status.Unknown)
        rig.podKeys()
        rig.hear()
        assertEquals(rig.node, rig.model.snapshot().pairedPod!!.node)
        rig.src()
        val status = rig.model.podBuildStatus() as BtrxPodBuild.Status.Ok
        assertEquals(0x0115, status.build)
        assertEquals(0x0115, rig.model.readinessInput(null, false, false, 0).droneBuild)
        val scan = rig.model.collectScanGateLog()
        assertTrue(scan, scan!!.contains("build=0x0115"))
        assertFalse(scan.contains("build=none"))
    }

    @Test fun too_old_below_0x0111_unchanged() {
        val current = BtrxPodBuild()
        current.onHealth(0x0111, 0L)
        assertTrue(current.status(0L) is BtrxPodBuild.Status.Ok)
        assertFalse(current.tooOld(0L))

        val below = BtrxPodBuild()
        below.onHealth(0x0110, 0L)
        val old = below.status(0L) as BtrxPodBuild.Status.Old
        assertEquals(0x0110, old.build)
        assertTrue(below.tooOld(0L))
        assertEquals(
            "Drone Pod firmware too old (build 0x0110). This app needs build 0x0111 or later.",
            BtrxPodBuild.oldText(0x0110),
        )

        val rig = rig()
        rig.model.rememberPairedHint(BtrxDeskPodModel.PairedPod(rig.node, rig.podId, 1L, 2L))
        rig.model.setLink(LinkStatus(LinkKind.BLUETOOTH, LinkPhase.READY))
        rig.health(0x0110, backlog = true)
        rig.podKeys()
        rig.hear()
        val adopted = rig.model.podBuildStatus() as BtrxPodBuild.Status.Old
        assertEquals(0x0110, adopted.build)
        assertTrue(rig.model.podBuildStatus().let { rig.model.readinessInput(null, false, false, 0).podBuild is BtrxPodBuild.Status.Old })
        val report = BtrxReadiness.evaluate(rig.model.readinessInput(null, false, false, 0))
        assertEquals(
            BtrxPodBuild.oldText(0x0110),
            report.fails.single { it.id == BtrxReadiness.ID_FIRMWARE }.text,
        )
    }

    private fun model(): BtrxDeskPodModel = BtrxDeskPodModel(
        object : BtrxClient.Logger {
            override fun info(message: String) {}
            override fun warn(message: String) {}
        },
        clock = { 1_000L },
    )

    private class Rig {
        val node = 0x018968BEL
        val podId = 0x45D35AF0L
        val desk = 0x66C842CAL
        var now = 1_000_000L
        val model: BtrxDeskPodModel

        init {
            val sender = object : BtrxFrameSender {
                override var isReady = true
                private var seq = 0
                override fun nextSeq() = ++seq
                override fun sendFrame(to: Long, frame: ByteArray, channel: Int) {}
            }
            model = BtrxDeskPodModel(
                object : BtrxClient.Logger {
                    override fun info(message: String) {}
                    override fun warn(message: String) {}
                },
                clock = { now },
            )
            model.attach(sender)
            model.onConfigured(desk)
        }

        fun health(build: Int, backlog: Boolean) {
            val payload = ByteArray(30)
            payload[4] = (build and 0xFF).toByte()
            payload[5] = ((build ushr 8) and 0xFF).toByte()
            val frame = P.decodeFrame(P.encodeFrame(P.HEALTH, seq = 1, podId = podId, payload = payload))
            model.onFrame(frame, BtrxClient.RadioMeta(node, 0xFFFFFFFFL, -40, 8f, now, backlog))
        }

        /** The Desk Pod lists this pod as paired (state 1); only then is it adopted. */
        fun podKeys() {
            val payload = ByteArray(12 + 11)
            payload[0] = 1
            payload[2] = 6
            payload[11] = 1
            P.putU32(payload, 12, node)
            payload[16] = 1
            payload[22] = 1
            model.onFrame(P.decodeFrame(P.encodeFrame(P.POD_KEYS, seq = 9, podId = desk, payload = payload)),
                BtrxClient.RadioMeta(desk, desk, -40, 8f, now, false))
        }

        fun hear() {
            val frame = P.decodeFrame(P.encodeFrame(P.DETECT, seq = 2, podId = podId, payload = byteArrayOf(0)))
            model.onFrame(frame, BtrxClient.RadioMeta(node, 0xFFFFFFFFL, -40, 8f, now, false))
        }

        fun src() {
            val p = ByteArray(14)
            p[0] = 1
            P.putU32(p, 1, 5_000L)
            p[5] = (BtrxRc37Wire.F_ATT_OK or BtrxRc37Wire.F_IMU_CAL).toByte()
            val frame = P.decodeFrame(P.encodeFrame(P.SRC_REPORT, seq = 3, podId = podId, payload = p))
            model.onFrame(frame, BtrxClient.RadioMeta(node, 0xFFFFFFFFL, -40, 8f, now, false))
        }
    }

    private fun rig() = Rig()
}
