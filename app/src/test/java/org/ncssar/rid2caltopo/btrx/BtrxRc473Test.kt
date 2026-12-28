package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 473: temporary mutes while Pinpoint is open, then the user's set comes back. */
class BtrxRc473Test {
    private fun src(
        id: Int,
        prio: String?,
        rssi: Int? = -40,
        age: Long = 0L,
        first: Long = id.toLong(),
    ) = BtrxPodMuteSync.Source(id, 0, "s$id", age, first, prio, rssi)

    private fun startLine(step: BtrxPodMuteSync.Step) =
        step.logs.first { it.startsWith("BBMUTE pinpoint_temp start") }

    @Test fun lineAndLimits() {
        assertEquals("Other sources muted while pinpointing", BtrxPodMuteSync.PINPOINT_TEMP_LINE)
        assertEquals(8, limitLogged(null))
        assertEquals(8, limitLogged(0x010F))
        assertEquals(32, limitLogged(0x0110))
    }

    @Test fun snapshotRestoresAndEachExit() {
        val reasons = listOf(
            BtrxPodMuteSync.REASON_CLOSED,
            BtrxPodMuteSync.REASON_LOST,
            BtrxPodMuteSync.REASON_BACKGROUND,
            BtrxPodMuteSync.REASON_KILLED,
            BtrxPodMuteSync.REASON_DISCONNECT,
            BtrxPodMuteSync.REASON_RESET,
        )
        val sources = listOf(src(1, BtrxPodMuteSync.PRIO_USER, first = 1), src(2, null), src(3, null, rssi = -30))
        for (reason in reasons) {
            val p = BtrxPodMutePlanner()
            p.push(0L, sources)
            val before = p.keptIds()
            p.armPinpointTemp(2)
            val opened = p.push(0L, sources)
            assertTrue(startLine(opened).contains("target=0002"))
            assertEquals(setOf(1, 3), p.desiredIds().toSet())
            assertFalse(p.keptIds().contains(3))
            val end = p.endPinpointTemp(reason, 1_000L, send = reason != BtrxPodMuteSync.REASON_DISCONNECT)
            assertTrue(end.logs.any { it == "BBMUTE pinpoint_temp end reason=$reason removed=1 restored=0" })
            assertEquals(before, p.keptIds())
            assertEquals(listOf(1), p.desiredIds())
            assertFalse(p.tempActive)
            assertTrue(p.tempSrcIds().isEmpty())
        }
    }

    @Test fun switchKeepsTheUserSetAndMovesTheTarget() {
        val p = BtrxPodMutePlanner()
        val sources = listOf(src(1, BtrxPodMuteSync.PRIO_USER), src(2, null), src(3, null, rssi = -25))
        p.armPinpointTemp(2)
        p.push(0L, sources)
        p.armPinpointTemp(3)
        val step = p.push(1_000L, sources)
        assertTrue(step.logs.any { it.startsWith("BBMUTE pinpoint_temp end reason=switch") })
        assertTrue(step.logs.any { it.contains("BBMUTE pinpoint_temp start target=0003") })
        assertEquals(setOf(1, 2), p.desiredIds().toSet())
        assertEquals(setOf(1), p.keptIds())
        assertTrue(p.tempActive)
    }

    @Test fun staleStaysAndNewFreshSourcesAreMuted() {
        val p = BtrxPodMutePlanner()
        val fresh = listOf(src(1, null), src(2, null, rssi = -35))
        p.armPinpointTemp(1)
        p.push(0L, fresh)
        assertEquals(listOf(2), p.desiredIds())
        p.push(1_000L, listOf(src(1, null), src(2, null, rssi = -35, age = 90_000L)))
        assertEquals(listOf(2), p.desiredIds())
        assertTrue(p.tempActive)
        val added = p.notePinpointFresh(9, -15, 2_000L)
        assertTrue(p.desiredIds().contains(9))
        assertTrue(added.frames.any { it.srcId == 9 && it.op == BtrxProtocol.MUTE_ADD })
        p.push(3_000L, listOf(src(1, null), src(4, null, age = 60_001L), src(5, null, age = 60_000L)))
        assertFalse(p.tempSrcIds().contains(4))
        assertTrue(p.desiredIds().contains(5))
        val lost = p.endPinpointTemp(BtrxPodMuteSync.REASON_LOST, 4_000L, send = true)
        assertTrue(lost.logs.any { it.contains("reason=lost") })
        assertTrue(p.desiredIds().isEmpty())
    }

    @Test fun limitUsesFreeSlotsLoudestFirstAndAUserMuteDisplacesATemp() {
        val p = BtrxPodMutePlanner()
        p.setPodCap(1L, 0x010F)
        val users = (1..6).map { src(it, BtrxPodMuteSync.PRIO_USER, first = it.toLong()) }
        val others = listOf(
            src(10, null, rssi = -10, first = 10),
            src(11, null, rssi = -20, first = 11),
            src(12, null, rssi = -30, first = 12),
            src(13, null, rssi = -10, first = 1),
            src(14, null, rssi = -40, first = 14),
        )
        val sources = users + src(7, null) + others
        p.armPinpointTemp(7)
        val opened = p.push(0L, sources)
        assertEquals(
            "BBMUTE pinpoint_temp start target=0007 others=11 sent=2 app_only=3 limit=8",
            startLine(opened),
        )
        p.push(1_000L, sources)
        assertEquals(setOf(13, 10), p.desiredIds().filter { it >= 10 }.toSet())
        assertEquals((1..6).toSet(), p.keptIds())
        assertTrue(p.warnings().isEmpty())
        assertTrue(p.tempSrcIds().intersect(p.keptIds()).isEmpty())
        val appOnly = p.tempSrcIds() - p.desiredIds().toSet()
        assertEquals(setOf(11, 12, 14), appOnly)
        val more = sources + src(8, BtrxPodMuteSync.PRIO_USER, first = 8)
        val displaced = p.push(2_000L, more)
        assertEquals((1..6).toSet() + 8, p.keptIds())
        assertFalse(p.desiredIds().contains(10))
        assertTrue(p.desiredIds().contains(13))
        assertTrue(displaced.frames.any { it.srcId == 10 && it.op == BtrxProtocol.MUTE_REMOVE && it.prio == BtrxPodMuteSync.PRIO_TEMP })
        assertTrue(displaced.frames.any { it.srcId == 8 && it.op == BtrxProtocol.MUTE_ADD && it.prio == BtrxPodMuteSync.PRIO_USER })
    }

    @Test fun pacingStaysAtFourFramesPerSecond() {
        val p = BtrxPodMutePlanner()
        p.setPodCap(1L, 0x0110)
        val sources = listOf(src(1, null)) + (2..20).map { src(it, null, rssi = -it) }
        p.armPinpointTemp(1)
        val step = p.push(0L, sources)
        assertEquals(4, step.frames.size)
        assertTrue(step.frames.all { it.op == BtrxProtocol.MUTE_ADD && it.prio == BtrxPodMuteSync.PRIO_TEMP })
    }

    @Test fun closeUsesMuteClearWhenItBeatsPerIdRemoves() {
        val none = closeFrames(userCount = 0, tempCount = 4)
        assertEquals(listOf(BtrxProtocol.MUTE_CLEAR), none.map { it.op })
        assertEquals(0, none.single().srcId)

        val some = closeFrames(userCount = 2, tempCount = 5)
        assertEquals(BtrxProtocol.MUTE_CLEAR, some.first().op)
        assertEquals(setOf(1, 2), some.filter { it.op == BtrxProtocol.MUTE_ADD }.map { it.srcId }.toSet())
        assertTrue(some.none { it.op == BtrxProtocol.MUTE_REMOVE })

        val fallback = closeFrames(userCount = 2, tempCount = 3)
        assertTrue(fallback.none { it.op == BtrxProtocol.MUTE_CLEAR })
        assertEquals(3, fallback.count { it.op == BtrxProtocol.MUTE_REMOVE })
    }

    @Test fun closeClearsTemporaryMuteUiState() {
        val p = BtrxPodMutePlanner()
        p.setPodCap(1L, 0x0110)
        val sources = listOf(src(1, null)) + (2..6).map { src(it, null, rssi = -it) }
        p.armPinpointTemp(1)
        p.push(0L, sources)
        val temps = p.tempSrcIds()
        assertTrue(temps.isNotEmpty())
        val acks = BtrxMuteAckTrack()
        for (id in temps) {
            acks.onAck(BtrxRc37Wire.MuteAck(BtrxProtocol.MUTE_ADD, id, 0, 0, temps.size))
        }
        p.endPinpointTemp(BtrxPodMuteSync.REASON_CLOSED, 2_000L, send = true)
        assertFalse(p.tempActive)
        assertTrue(p.tempSrcIds().isEmpty())
        assertTrue(p.keptIds().isEmpty())
        for (id in temps) if (id !in p.keptIds()) acks.markNotHeld(id)
        assertTrue(acks.heldIds().intersect(temps).isEmpty())
    }

    private fun closeFrames(userCount: Int, tempCount: Int): List<BtrxPodMuteSync.Send> {
        val p = BtrxPodMutePlanner()
        p.setPodCap(1L, 0x0110)
        val users = (1..userCount).map { src(it, BtrxPodMuteSync.PRIO_USER, first = it.toLong()) }
        val target = 100
        val temps = (1..tempCount).map { src(200 + it, null, rssi = -it, first = (200 + it).toLong()) }
        val sources = users + src(target, null) + temps
        if (userCount > 0) p.push(0L, sources)
        p.armPinpointTemp(target)
        p.push(0L, sources)
        var now = 1_000L
        while (p.desiredIds().count { it >= 200 } < tempCount && now < 20_000L) {
            p.push(now, sources)
            p.drainDue(now)
            now += 1_000L
        }
        assertEquals(tempCount, p.desiredIds().count { it >= 200 })
        repeat(4) {
            p.drainDue(now)
            now += 1_000L
        }
        val frames = ArrayList<BtrxPodMuteSync.Send>()
        frames += p.endPinpointTemp(BtrxPodMuteSync.REASON_CLOSED, now, send = true).frames
        now += 1_000L
        repeat(12) {
            frames += p.drainDue(now).frames
            now += 1_000L
        }
        return frames
    }

    @Test fun reconnectAndNextLaunchLeakNothing() {
        val sources = listOf(src(1, BtrxPodMuteSync.PRIO_USER), src(2, null), src(3, null, rssi = -22))
        val p = BtrxPodMutePlanner()
        p.armPinpointTemp(2)
        p.push(0L, sources)
        p.endPinpointTemp(BtrxPodMuteSync.REASON_DISCONNECT, 1_000L, send = false)
        val reset = p.onSessionReset(2_000L, BtrxPodMuteSync.REASON_RECONNECT)
        assertTrue(reset.frames.none { it.prio == BtrxPodMuteSync.PRIO_TEMP })
        assertEquals(listOf(1), p.desiredIds())
        p.onScanMuteReset(3_000L)
        assertTrue(p.desiredIds().none { it == 3 })
        val next = BtrxPodMutePlanner()
        val again = next.push(0L, sources)
        assertEquals(listOf(1), next.desiredIds())
        assertFalse(again.logs.any { it.contains("pinpoint_temp") })
        assertFalse(next.tempActive)
    }

    private fun limitLogged(build: Int?): Int {
        val p = BtrxPodMutePlanner()
        p.setPodCap(1L, build)
        val sources = listOf(src(1, null)) + (2..5).map { src(it, null, rssi = -it) }
        p.armPinpointTemp(1)
        val line = startLine(p.push(0L, sources))
        return Regex("limit=(\\d+)").find(line)!!.groupValues[1].toInt()
    }
}
