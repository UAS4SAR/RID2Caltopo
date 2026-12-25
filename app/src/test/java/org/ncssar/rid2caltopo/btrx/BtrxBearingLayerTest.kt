package org.ncssar.rid2caltopo.btrx

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** The Android boundary of the bearing layer (spec 7, 9.4) against a fake native layer. */
class BtrxBearingLayerTest {
    private class FakeEngine(override val available: Boolean = true) : BtrxBearingEngine {
        val calls = mutableListOf<String>()
        var created = 0
        var destroyed = 0
        var publish = false
        var podSession = 1.0
        var sourcesAtResult = intArrayOf()
        val poses = mutableListOf<LongArray>()
        val poseMasks = mutableListOf<Int>()
        val steers = mutableListOf<Pair<Long, Boolean>>()
        val srcReports = mutableListOf<Pair<Long, Boolean>>()
        val targets = mutableListOf<Int>()
        val syncs = mutableListOf<List<Long>>()
        val flags = mutableListOf<Triple<List<Long>, Int, Int>>()
        override fun create(incidentKey: ByteArray, fadeTotalS: Float, fadeShapeP: Float, lagTrace: Boolean): Long {
            calls += "create $fadeTotalS $fadeShapeP $lagTrace ${incidentKey.size}"; created++; return 42L
        }
        override fun destroy(handle: Long) { destroyed++ }
        override fun pushPose(handle: Long, tUs: Long, pushUs: Long, mask: Int, lat: Double, lon: Double, aglM: Float, yawTrueDeg: Float): Int {
            poses += longArrayOf(tUs, pushUs); poseMasks += mask; return 0
        }
        override fun pushSteer(handle: Long, payload: ByteArray, arrivalUs: Long, pushUs: Long, backlog: Boolean, logInput: Boolean): Int {
            steers += arrivalUs to backlog; return 0
        }
        override fun pushSrcReport(
            handle: Long, payload: ByteArray, arrivalUs: Long, pushUs: Long, backlog: Boolean,
            targetSrcId: Int, unmappedOut: IntArray, countOut: IntArray,
        ): Int {
            srcReports += arrivalUs to backlog
            targets += targetSrcId
            countOut[0] = 0
            return 0
        }
        val pps = mutableListOf<Pair<Boolean, Int>>()
        override fun pushTimeSync(handle: Long, t1HostUs: Long, t2PodMs: Long, t3PodMs: Long, t4HostUs: Long): Int {
            syncs += listOf(t1HostUs, t2PodMs, t3PodMs, t4HostUs); return 0
        }
        override fun pushTimeSyncPps(
            handle: Long, t1HostUs: Long, t2PodMs: Long, t3PodMs: Long, t4HostUs: Long, ppsOk: Boolean, ppsX10: Int,
        ): Int {
            pps += ppsOk to ppsX10
            return pushTimeSync(handle, t1HostUs, t2PodMs, t3PodMs, t4HostUs)
        }
        override fun pushHealth(handle: Long, hostUs: Long, payload: ByteArray, out: LongArray): Int {
            calls += "health ${payload.size}"; out[0] = 3; out[1] = 10; out[2] = if (payload.size >= 34) 1 else 0; out[3] = 7; return 0
        }
        override fun noteConnected(handle: Long, hostUs: Long): Int { calls += "connected"; return 0 }
        override fun noteRendered(handle: Long, seq: Long, hostUs: Long): Int { calls += "rendered $seq"; return 0 }
        override fun setSourceFlags(handle: Long, keys: LongArray, mask: Int, value: Int): Int { flags += Triple(keys.toList(), mask, value); return 0 }
        override fun setFade(handle: Long, totalS: Float, shapeP: Float): Int { calls += "fade $totalS $shapeP"; return 0 }
        override fun setStableSrcIds(handle: Long, stable: Boolean): Int { calls += "stable $stable"; return 0 }
        override fun reset(handle: Long, what: Int, key: Long): Int = 0
        override fun signalUnmapAll(handle: Long): Int { calls += "unmapAll"; return 0 }
        override fun setFocus(handle: Long, key: Long): Int { calls += "focus $key"; return 0 }
        override fun setFocusFilter(handle: Long, classMask: Int, companyId: Int, hideOthers: Boolean): Int {
            calls += "filter $classMask $companyId $hideOthers"; return 0
        }
        var focusFilterMeta = false
        override fun tick(handle: Long, nowUs: Long): Int = if (publish) 1.also { publish = false } else 0
        var withFine = false
        override fun copySnapshot(handle: Long, rgba: ByteBuffer, fine: ByteBuffer?, trail: DoubleArray?, keys: LongArray, shortIds: ByteArray, meta: DoubleArray): Int {
            meta.fill(0.0)
            meta[BtrxBearingNative.META_FOCUS_INDEX] = -1.0
            if (withFine) {
                meta[BtrxBearingNative.META_FOCUS_INDEX] = 0.0
                meta[BtrxBearingNative.META_FINE_VALID] = 1.0; meta[BtrxBearingNative.META_FINE_CELLS] = 160.0
                meta[12] = 37.002; meta[13] = 36.998; meta[14] = -121.998; meta[15] = -122.002
                fine!!.put(0, 7); fine.put(3, 200.toByte())
                meta[BtrxBearingNative.META_TRAIL_COUNT] = 2.0
                trail!![0] = 37.0; trail[1] = -122.0; trail[2] = -71.0; trail[3] = 37.0001; trail[4] = -122.0; trail[5] = -64.0
            }
            meta[0] = 5.0; meta[1] = 1e9; meta[2] = 2.0; meta[3] = 2.0
            meta[4] = 37.01; meta[5] = 37.0; meta[6] = -121.99; meta[7] = -122.0; meta[8] = 2.0
            val q = BtrxBearingNative.META_STATS
            meta[q + 0] = 12.0; meta[q + 2] = 9.0; meta[q + 14] = 1.0; meta[q + 15] = 40.0; meta[q + 16] = 3.0
            meta[q + 24] = 2.0; meta[q + 25] = podSession
            meta[q + 27 + 6 * 7] = 4.0; meta[q + 27 + 6 * 7 + 1] = 800.0
            for (i in 0 until 2) {
                keys[i] = 100L + i
                "ID000$i".toByteArray().copyInto(shortIds, 8 * i)
                val o = BtrxBearingNative.META_SOURCES + BtrxBearingNative.META_PER_SOURCE * i
                meta[o + 1] = 1.0; meta[o + 2] = 230.0; meta[o + 3] = 159.0; meta[o + 4] = 0.0
                meta[o + 5] = if (i == 1) BtrxBearingNative.SRC_MUTED.toDouble() else 0.0
                meta[o + 10] = 23.0
                if (i == 0) meta[o + 12] = 0.5
                meta[o + 31] = if (i == 0) 0xF1A3.toDouble() else 7.0
                meta[o + 32] = if (i == 1) 1.0 else 0.0
                if (i == 0) { meta[o + 13] = 1.0; meta[o + 15] = 37.005; meta[o + 16] = -121.995; meta[o + 17] = 9f.toDouble() }
                meta[o + 35] = if (i == 0) -64.0 else -128.0; meta[o + 36] = if (i == 0) -58.0 else -128.0
                if (i == 0) {
                    meta[o + 23] = 1.0; meta[o + 28] = 120.0; meta[o + 29] = Double.NaN; meta[o + 33] = 1.0; meta[o + 34] = 31.5
                    meta[o + 37] = 1.0; meta[o + 38] = 37.0001; meta[o + 39] = -122.0
                    meta[o + 41] = 1.0; meta[o + 42] = 37.004; meta[o + 43] = -121.996
                    meta[o + 44] = 1.0
                }
                if (i == 1) meta[o + 5] = (BtrxBearingNative.SRC_MUTED or BtrxBearingNative.SRC_OWN_SUSPECT).toDouble()
                if (focusFilterMeta) {
                    meta[o + 45] = if (i == 0) 0x0087.toDouble() else 0.0
                    meta[o + 46] = if (i == 0) 1.0 else 0.0
                    if (i == 1) meta[o + 5] = (BtrxBearingNative.SRC_MUTED or BtrxBearingNative.SRC_LAUNCH).toDouble()
                }
                // ABI 4 identity fields
                val make = if (focusFilterMeta && i == 0) 0x0087 else 0
                meta[o + BtrxBearingNative.META_SRC_MAKE] = make.toDouble()
                meta[o + BtrxBearingNative.META_SRC_MODEL_KIND] = if (make != 0) BtrxIdentText.MODEL_MFG_TYPE.toDouble() else 0.0
                meta[o + BtrxBearingNative.META_SRC_MODEL] = if (make != 0) 0x10.toDouble() else 0.0
                meta[o + BtrxBearingNative.META_SRC_ADDR_TYPE] = 2.0
                meta[o + BtrxBearingNative.META_SRC_INSTANCE] = 1.0
                meta[o + BtrxBearingNative.META_SRC_LINK_STATE] = 0.0
                meta[o + BtrxBearingNative.META_SRC_LINK_CONF] = 0.0
                meta[o + BtrxBearingNative.META_SRC_LOGICAL_ID] = (10 + i).toDouble()
                meta[o + BtrxBearingNative.META_SRC_LOGICAL_REPORTS] = 23.0
            }
            if (focusFilterMeta) {
                meta[BtrxBearingNative.META_FOCUS_BITS] = 3.0
                meta[BtrxBearingNative.META_FOCUS_CLASS_MASK] = 4.0
                meta[BtrxBearingNative.META_FOCUS_COMPANY] = 0x0087.toDouble()
            } else {
                meta[BtrxBearingNative.META_FOCUS_COMPANY] = -1.0
            }
            return 2
        }
        override fun companyName(id: Int): String? = BtrxMakers.NAMES[id]
        var stats: DoubleArray? = null
        override fun copyStats(handle: Long, out: DoubleArray): Int {
            val st = stats ?: return BtrxBearingNative.E_NO_SNAPSHOT
            st.copyInto(out); return 0
        }
        override fun sourcesAt(handle: Long, lat: Double, lon: Double, radiusM: Float, out: IntArray): Int {
            sourcesAtResult.copyInto(out); return sourcesAtResult.size
        }
        override fun halfStrengthS(totalS: Float, shapeP: Float): Float = BtrxBearingSettings.halfStrengthFallbackS(totalS, shapeP)
        override fun drainLog(handle: Long): String? = null
        override fun logInput(handle: Long, line: String) {}
    }

    private var now = 1_000_000_000L
    private var wall = 1_700_000_000_000L
    private val pings = mutableListOf<Pair<Int, Long>>()

    private fun layer(engine: FakeEngine) = BtrxBearingLayer(engine, monoUs = { now }, wallMs = { wall })

    private fun tickAt(l: BtrxBearingLayer, us: Long, linkOk: Boolean = true) {
        now = us
        l.tick { seq, t1 -> if (linkOk) { pings += seq to t1; true } else false }
    }

    /**
     * The fake snapshot's engine axis is 9 m (raw 2σ 18 m) and its ray apex is 0,0, so the
     * heading floor is the great-circle range from there to the fix and replaces ±18 m.
     */
    private fun assertHeadingFloor(source: BtrxBearingSource, label: String) {
        val est = source.estimate!!
        val ray = source.latestRay!!
        val range = BtrxEllipseFloor.rangeM(ray.apexLat, ray.apexLon, est.lat, est.lon)!!
        val (major1s, minor1s) = BtrxEllipseFloor.floored1s(9.0, 0.0, range)
        assertTrue(BtrxEllipseFloor.floorM(range) > 18.0)
        assertEquals(major1s.toFloat(), est.axisMajor1sM, 0f)
        assertEquals(minor1s.toFloat(), est.axisMinor1sM, 0f)
        assertTrue(est.axisMajor1sM >= est.axisMinor1sM)
        assertEquals(1797657.75f, est.plusMinus2sM, 0f)
        assertEquals(label, BtrxBearingText.label(source))
    }

    private fun meta(backlog: Boolean = false, arrivalMs: Long = wall) = BtrxClient.RadioMeta(7, 1, -60, 5f, arrivalMs, backlog)
    private fun frame(type: Int, payload: ByteArray) = P.Frame(1, type, 1, 0, 0, payload)

    @Test fun startFailsWithoutLibraryAndUsesSettings() {
        val off = layer(FakeEngine(available = false))
        assertFalse(off.start(BtrxBearingSettings(), trace = false, linkUp = true))
        assertFalse(off.isRunning)
        val e = FakeEngine()
        val l = layer(e)
        assertTrue(l.start(BtrxBearingSettings(1200f, 2f), trace = true, linkUp = true))
        assertEquals("create 1200.0 2.0 true 16", e.calls[0])
        assertTrue("connected" in e.calls)
        l.stop()
        assertEquals(1, e.destroyed)
        assertNull(l.snapshot.value)
    }

    @Test fun settingsAreClamped() {
        val e = FakeEngine()
        val l = layer(e)
        assertTrue(l.start(BtrxBearingSettings(5f, 9f), false, false))
        assertEquals("create 60.0 4.0 false 16", e.calls[0])
        l.setFade(BtrxBearingSettings(99999f, 0f))
        assertTrue("fade 1800.0 1.0" in e.calls)
    }

    @Test fun timePingBurstThenEvery30s() {
        val l = layer(FakeEngine())
        l.start(BtrxBearingSettings(), false, true)
        val t0 = now
        var t = t0
        while (t <= t0 + 65_000_000L) { tickAt(l, t); t += 200_000L }
        // Burst of 3 one second apart, then every 30 s.
        val times = pings.map { it.second }
        assertEquals(5, pings.size)
        assertEquals(listOf(0, 1, 2, 3, 4), pings.map { it.first })
        assertEquals(1000L, times[1] - times[0])
        assertEquals(1000L, times[2] - times[1])
        assertEquals(30_000L, times[3] - times[2])
        assertEquals(30_000L, times[4] - times[3])
        // Reconnect: a new burst at once.
        l.onConnected()
        tickAt(l, now + 200_000L)
        tickAt(l, now + 1_000_000L)
        assertEquals(7, pings.size)
    }

    @Test fun pongMatchesItsPing() {
        val e = FakeEngine()
        val l = layer(e)
        l.start(BtrxBearingSettings(), false, true)
        tickAt(l, now)
        val (seq, t1) = pings.single()
        val t1Us = now
        now += 80_000L
        val pong = ByteArray(16).also { it[0] = seq.toByte(); P.putU32(it, 2, t1); P.putU32(it, 6, 5000); P.putU32(it, 10, 5001) }
        l.onFrame(frame(P.TIME_PONG, pong), meta(), fromPairedPod = true, fromDeskPod = false)
        assertEquals(listOf(t1Us, 5000L, 5001L, now), e.syncs.single())
        // The same pong again (or a wrong t1) is ignored.
        l.onFrame(frame(P.TIME_PONG, pong), meta(), true, false)
        val bad = pong.copyOf().also { P.putU32(it, 2, t1 + 1) }
        l.onFrame(frame(P.TIME_PONG, bad), meta(), true, false)
        assertEquals(1, e.syncs.size)
    }

    @Test fun pongDebugLineAndUnknownSeq() {
        val logs = mutableListOf<String>()
        val e = FakeEngine()
        val l = BtrxBearingLayer(e, monoUs = { now }, wallMs = { wall }, log = { logs += it })
        l.start(BtrxBearingSettings(), trace = false, linkUp = true)
        tickAt(l, now)
        val (seq, t1) = pings.single()
        val t1Us = now
        val stale = ByteArray(16).also {
            it[0] = seq.toByte()
            P.putU32(it, 2, t1 + 1)
            P.putU32(it, 6, 113251)
            P.putU32(it, 10, 113251)
        }
        l.onFrame(frame(P.TIME_PONG, stale), meta(), true, false)
        assertEquals(0, e.syncs.size)
        assertTrue(logs.any { it.contains("reason=stale") && it.contains("src_id=-") })
        now += 246_000L
        val pong = ByteArray(16).also {
            it[0] = seq.toByte()
            P.putU32(it, 2, t1)
            P.putU32(it, 6, 113251)
            P.putU32(it, 10, 113251)
        }
        l.onFrame(frame(P.TIME_PONG, pong), meta(), true, false)
        assertEquals(listOf(t1Us, 113251L, 113251L, now), e.syncs.single())
        val accepted = logs.single { it.startsWith("BBCLOCK src=pong ") && !it.contains("ignored") }
        assertTrue(accepted.contains("BBCLOCK src=pong"))
        assertTrue(accepted.contains("t1=$t1Us"))
        assertTrue(accepted.contains("t2=113251"))
        assertTrue(accepted.contains("rtt_ms=246"))
        val unknown = ByteArray(16).also {
            it[0] = 9
            P.putU32(it, 2, 1)
            P.putU32(it, 6, 1)
            P.putU32(it, 10, 1)
        }
        l.onFrame(frame(P.TIME_PONG, unknown), meta(), true, false)
        assertEquals(1, e.syncs.size)
        assertTrue(logs.any { it.contains("BBCLOCK src=pong ignored") && it.contains("reason=unknown_seq") && it.contains("ping_seq=9") })
        assertTrue(BtrxClient.ALWAYS_LOGGED.contains(P.TIME_PONG))
        assertTrue(BtrxClient.ALWAYS_LOGGED.contains(P.TIME_PING))
    }

    @Test fun ppsClockLineAndPpsOkChangeLog() {
        fun stats(source: Int, err: Int) = BtrxBearingStats(
            0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
            false, 0, 0, 0, 0, 0, 0f, 0f, 0, err, source, 0, 0, emptyList(),
        )
        assertEquals("Pod clock: aircraft PPS, ±3 ms", BtrxBearingText.clockLine(stats(3, 3)))
        assertEquals("Pod clock: TIME_PONG, ±20 ms", BtrxBearingText.clockLine(stats(2, 20)))
        assertEquals("Pod clock: arrival minimum (no TIME_PONG yet)", BtrxBearingText.clockLine(stats(1, -1)))
        assertEquals("Pod clock: not yet known", BtrxBearingText.clockLine(stats(0, 0)))
        assertEquals(
            "BBCLOCK pps_ok=0->1 pps_x10=1234 phase_ms=123.4 host_subsec_ms=10.0 diff_ms=113.4 source=pps",
            BtrxBearingText.ppsChangeLog(false, true, 1234, 1_000_000L, 1_020_000L, "pps"),
        )
        // Phase 123.4 ms minus phone sub-second 456.7 ms, already inside [-500, 500).
        assertEquals(
            "BBCLOCK pps_ok=0->1 pps_x10=1234 phase_ms=123.4 host_subsec_ms=456.7 diff_ms=-333.3 source=pps",
            BtrxBearingText.ppsChangeLog(false, true, 1234, 456_700L, 456_700L, "pps"),
        )
        // Phase just after a second, phone sub-second just before it: +0.5 ms, not -999.5.
        assertEquals(
            "BBCLOCK pps_ok=0->1 pps_x10=1 phase_ms=0.1 host_subsec_ms=999.6 diff_ms=0.5 source=pps",
            BtrxBearingText.ppsChangeLog(false, true, 1, 4_989_600L, 5_009_600L, "pps"),
        )
        // Phase 999.9 ms, phone sub-second 0.6 ms: -0.7 ms.
        assertEquals(
            "BBCLOCK pps_ok=0->1 pps_x10=9999 phase_ms=999.9 host_subsec_ms=0.6 diff_ms=-0.7 source=pps",
            BtrxBearingText.ppsChangeLog(false, true, 9999, 4_990_600L, 5_010_600L, "pps"),
        )

        val logs = mutableListOf<String>()
        val e = FakeEngine()
        val l = BtrxBearingLayer(e, monoUs = { now }, wallMs = { wall }, log = { logs += it })
        l.start(BtrxBearingSettings(), false, true)
        fun pong(flags: Int, x10: Int, rttUs: Long): Pair<Long, Long> {
            val n = pings.size
            var spins = 0
            while (pings.size == n && spins < 40) {
                now += 1_000_000L
                wall += 1_000L
                tickAt(l, now)
                spins++
            }
            val (seq, t1) = pings.last()
            val t1Us = now
            now += rttUs
            wall += rttUs / 1_000L
            val payload = ByteArray(16).also {
                it[0] = seq.toByte()
                it[1] = flags.toByte()
                P.putU32(it, 2, t1)
                P.putU32(it, 6, t1)
                P.putU32(it, 10, t1)
                it[14] = (x10 and 0xFF).toByte()
                it[15] = ((x10 ushr 8) and 0xFF).toByte()
            }
            l.onFrame(frame(P.TIME_PONG, payload), meta(), true, false)
            return t1Us to now
        }
        pong(0, 0, 20_000L)
        assertTrue(logs.none { it.startsWith("BBCLOCK pps_ok=") })
        assertEquals(false to 0, e.pps.last())
        val ok = pong(1, 1234, 20_000L)
        val ppsLine = logs.last { it.startsWith("BBCLOCK pps_ok=") }
        assertEquals(BtrxBearingText.ppsChangeLog(false, true, 1234, ok.first, ok.second, "pps"), ppsLine)
        assertEquals(true to 1234, e.pps.last())
        val again = logs.count { it.startsWith("BBCLOCK pps_ok=") }
        pong(1, 2000, 20_000L)
        assertEquals(again, logs.count { it.startsWith("BBCLOCK pps_ok=") })
        val cleared = pong(0, 0, 20_000L)
        assertEquals(
            BtrxBearingText.ppsChangeLog(true, false, 0, cleared.first, cleared.second, "pong"),
            logs.last { it.startsWith("BBCLOCK pps_ok=") },
        )
        val wide = pong(1, 100, 900_000L)
        assertEquals(
            BtrxBearingText.ppsChangeLog(false, true, 100, wide.first, wide.second, "pong"),
            logs.last { it.startsWith("BBCLOCK pps_ok=") },
        )
        pong(0, 0, 20_000L)
        assertTrue(logs.last { it.startsWith("BBCLOCK pps_ok=") }.contains("source=pong"))
        val over = pong(1, 10_000, 20_000L)
        assertEquals(
            BtrxBearingText.ppsChangeLog(false, true, 10_000, over.first, over.second, "pong"),
            logs.last { it.startsWith("BBCLOCK pps_ok=") },
        )
        assertEquals(true to 10_000, e.pps.last())
    }

    @Test fun steerAndHealthRouting() {
        val e = FakeEngine()
        val l = layer(e)
        l.start(BtrxBearingSettings(), false, true)
        wall += 0
        val src = ByteArray(14)
        l.onFrame(frame(P.SRC_REPORT, src), meta(backlog = true, arrivalMs = wall - 30), fromPairedPod = true, fromDeskPod = false)
        assertEquals(now - 30_000L to true, e.srcReports.single())
        l.onFrame(frame(P.SRC_REPORT, src), meta(), fromPairedPod = false, fromDeskPod = true)
        assertEquals(1, e.srcReports.size)
        l.onFrame(frame(P.HEALTH, ByteArray(34)), meta(), fromPairedPod = false, fromDeskPod = true)
        assertTrue("health 34" in e.calls)
        assertFalse(e.calls.any { it.startsWith("stable") })
    }

    /** The paired Drone Pod's HEALTH build (offset 4) switches the layer to stable src ids at 0x0106. */
    @Test fun stableSrcIdsFollowThePairedPodBuild() {
        val e = FakeEngine()
        val l = layer(e)
        l.start(BtrxBearingSettings(), false, true)
        fun health(build: Int, size: Int = 44) = ByteArray(size).also { it[4] = build.toByte(); it[5] = (build ushr 8).toByte() }
        l.onFrame(frame(P.HEALTH, health(0x0105, 34)), meta(), fromPairedPod = true, fromDeskPod = false)
        assertFalse(l.stableSrcIds)
        assertFalse(e.calls.any { it.startsWith("stable") })
        l.onFrame(frame(P.HEALTH, health(0x0106, 44)), meta(), fromPairedPod = false, fromDeskPod = true)
        assertFalse("the Desk Pod's build does not decide", l.stableSrcIds)
        l.onFrame(frame(P.HEALTH, health(0x0106, 44)), meta(), fromPairedPod = true, fromDeskPod = false)
        assertTrue(l.stableSrcIds)
        l.onFrame(frame(P.HEALTH, health(0x0107, 44)), meta(), fromPairedPod = true, fromDeskPod = false)
        assertEquals(listOf("stable true"), e.calls.filter { it.startsWith("stable") })
        l.onFrame(frame(P.HEALTH, health(0x0105, 34)), meta(), fromPairedPod = true, fromDeskPod = false)
        assertFalse("an older pod paired later goes back", l.stableSrcIds)
        assertEquals(listOf("stable true", "stable false"), e.calls.filter { it.startsWith("stable") })
    }

    @Test fun poseOnlyFromTheDronePodStream() {
        val e = FakeEngine()
        val l = layer(e)
        l.start(BtrxBearingSettings(), false, true)
        l.onYaw("R2C-1", 10.0, wall)
        assertEquals(0, e.poses.size)
        l.steeringDesignator = "r2c-1"
        l.onYaw("R2C-1", 10.0, wall - 40)
        assertEquals(BtrxBearingNative.POSE_YAW, e.poseMasks.last())
        assertEquals(now - 40_000L, e.poses.last()[0])
        l.onYaw("R2C-2", 10.0, wall)
        assertEquals(1, e.poses.size)
        l.onPosition("R2C-1", 37.0, -122.0, wall - 900)
        assertEquals(BtrxBearingNative.POSE_POSITION, e.poseMasks.last())
        assertEquals(now - 900_000L, e.poses.last()[0])
        l.noteAgl("R2C-1", 45.0)
        l.onPosition("R2C-1", 37.0, -122.0, wall + 5000) // drone clock ahead: arrival time
        assertEquals(BtrxBearingNative.POSE_POSITION or BtrxBearingNative.POSE_AGL, e.poseMasks.last())
        assertEquals(now, e.poses.last()[0])
        l.onPosition("R2C-1", 0.0, 0.0, wall)
        assertEquals(3, e.poses.size)
    }

    @Test fun snapshotDecodeTapAndMute() {
        val e = FakeEngine()
        val l = layer(e)
        l.start(BtrxBearingSettings(), false, true)
        e.publish = true
        tickAt(l, now + 200_000L)
        val s = l.snapshot.value!!
        assertEquals(5L, s.seq)
        assertEquals(2, s.sources.size)
        assertEquals("ID0000", s.sources[0].shortId)
        assertEquals(0xE69F00, s.sources[0].rgb)
        assertFalse(s.sources[0].muted)
        assertTrue(s.sources[1].muted)
        assertEquals(0xF1A3, s.sources[0].srcId)
        assertFalse(s.sources[0].srcKeyed)
        assertEquals(7, s.sources[1].srcId)
        assertTrue(s.sources[1].srcKeyed)
        assertNull(s.sources[1].estimate)
        assertHeadingFloor(s.sources[0], "@ID0000/#F1A3-1 · 23 · -64 dBm · ±1797658 m")
        assertEquals("Reports lost while no app: 3 since connect (40 since the Desk Pod started)", BtrxBearingText.lostLine(s.stats))
        assertEquals(800, s.stats.lag[7].p50Ms)
        e.sourcesAtResult = intArrayOf(1, 0)
        assertEquals(listOf(101L, 100L), l.sourcesAt(37.005, -121.995, 50f).map { it.key })
        l.setMuted(listOf(100L, 101L), true)
        assertEquals(Triple(listOf(100L, 101L), BtrxBearingNative.SRC_MUTED, BtrxBearingNative.SRC_MUTED), e.flags.last())
        l.setMuted(listOf(100L), false)
        assertEquals(0, e.flags.last().third)
        l.noteRendered(5L); l.noteRendered(5L)
        assertEquals(1, e.calls.count { it == "rendered 5" })
    }

    /** Nov 20: company id, focus match, focus filter and launch flag decode; filter and clear. */
    @Test fun snapshotDecodesFocusFilterAndLaunch() {
        val e = FakeEngine()
        val l = layer(e)
        l.start(BtrxBearingSettings(), false, true)
        e.publish = true
        tickAt(l, now + 200_000L)
        var s = l.snapshot.value!!
        assertFalse(s.focusActive)
        assertEquals(BtrxBearingFocusFilter.NONE, s.focusFilter)
        e.focusFilterMeta = true
        e.publish = true
        tickAt(l, now + 400_000L)
        s = l.snapshot.value!!
        assertTrue(s.focusActive)
        assertEquals(BtrxBearingFocusFilter(4, 0x0087, true), s.focusFilter)
        assertEquals(0x0087, s.sources[0].companyId)
        assertEquals("Garmin", s.sources[0].maker)
        assertTrue(s.sources[0].focusMatch)
        assertFalse(s.sources[1].focusMatch)
        assertTrue(s.sources[1].launch)
        assertHeadingFloor(s.sources[0], "Garmin/0x10-1 · 23 · -64 dBm · ±1797658 m")
        l.setFocusFilter(BtrxBearingFocusFilter.NONE.withClass(2).copy(hideOthers = true))
        assertEquals("filter 4 -1 true", e.calls.last())
        l.clearFocus()
        assertEquals(listOf("focus 0", "filter 0 -1 false"), e.calls.takeLast(2))
        assertTrue(e.flags.none { it.second == BtrxBearingNative.SRC_IGNORED })
    }

    /** A strong DJI-named launch source is not ignored and is not a pod mute. */
    @Test fun noAutoResolveAndNoPodMuteForDjiOrLaunch() {
        val e = FakeEngine()
        val logs = mutableListOf<String>()
        val l = BtrxBearingLayer(e, monoUs = { now }, wallMs = { wall }, log = { logs += it })
        l.steeringDesignator = "r2c-1"
        l.start(BtrxBearingSettings(), false, true)
        l.onYaw("R2C-1", 10.0, wall)
        e.publish = true
        tickAt(l, now + 200_000L)
        val published = l.snapshot.value!!
        val dji = published.sources[0].copy(
            key = 9L, srcId = 50203, shortId = "DJI1", shortLabel = "DJI UAV-16148C",
            flags = BtrxBearingNative.SRC_LAUNCH or BtrxBearingNative.SRC_MUTED,
            lastRssiDbm = -35, maxRssiDbm = -35,
        )
        val snap = BtrxBearingSnapshot(
            published.seq, published.tUs, published.width, published.height,
            published.north, published.south, published.east, published.west,
            published.rgba, listOf(dji), published.stats,
        )
        val rows = l.podMuteSources(snap)
        assertNull(rows.single().prio)
        assertFalse(rows.single().namedOwn)
        assertTrue(logs.none { it.contains("auto-resolved") })
        assertTrue(e.flags.none { it.second == BtrxBearingNative.SRC_IGNORED })
    }

    @Test fun snapshotDecodesWatchTestFields() {
        val e = FakeEngine()
        val l = layer(e)
        l.start(BtrxBearingSettings(), false, true)
        e.publish = true
        tickAt(l, now + 200_000L)
        var s = l.snapshot.value!!
        assertEquals(0L, s.focusKey)
        assertNull(s.fine)
        assertTrue(s.trail.isEmpty())
        val a = s.sources[0]
        assertTrue(a.pinned)
        assertEquals(-64, a.lastRssiDbm)
        assertEquals(-58, a.maxRssiDbm)
        assertEquals(37.0001, a.strongestLat!!, 1e-9)
        assertEquals(37.004, a.labelLat!!, 1e-9)
        assertTrue(a.latestRay!!.ambiguous)
        assertEquals(31.5f, a.latestRay!!.rangeM!!, 1e-3f)
        assertEquals(120f, a.latestRay!!.lengthM, 1e-3f)
        assertFalse(a.ownSuspect)
        val b = s.sources[1]
        assertTrue(b.ownSuspect)
        assertNull(b.lastRssiDbm)
        assertNull(b.strongestLat)
        assertFalse(b.pinned)
        l.setFocus(100L)
        assertEquals("focus 100", e.calls.last())
        e.withFine = true
        e.publish = true
        tickAt(l, now + 400_000L)
        s = l.snapshot.value!!
        assertEquals(100L, s.focusKey)
        assertEquals(160, s.fine!!.cells)
        assertEquals(37.002, s.fine!!.north, 1e-9)
        assertEquals(7.toByte(), s.fine!!.rgba[0])
        assertEquals(160 * 160 * 4, s.fine!!.rgba.size)
        assertEquals(listOf(-71, -64), s.trail.map { it.rssiDbm })
        l.clearOwnSuspect(101L)
        assertEquals(Triple(listOf(101L), BtrxBearingNative.SRC_OWN_CLEARED or BtrxBearingNative.SRC_OWN_SUSPECT,
            BtrxBearingNative.SRC_OWN_CLEARED), e.flags.last())
    }

    @Test fun podRestartStartsABurst() {
        val e = FakeEngine()
        val l = layer(e)
        l.start(BtrxBearingSettings(), false, true)
        var t = now
        repeat(20) { tickAt(l, t); t += 200_000L }      // burst done
        assertEquals(3, pings.size)
        e.publish = true; tickAt(l, t); t += 200_000L   // session 1 seen
        e.podSession = 2.0
        e.publish = true; tickAt(l, t); t += 200_000L   // session 2: burst
        tickAt(l, t)
        assertEquals(4, pings.size)
    }

    @Test fun pingWithoutLinkKeepsSchedule() {
        val l = layer(FakeEngine())
        l.start(BtrxBearingSettings(), false, false)
        tickAt(l, now, linkOk = false)
        assertEquals(0, pings.size)
        assertEquals(now + BtrxBearingLayer.PING_BURST_SPACING_US, l.nextPingAtUs)
    }

    @Test fun engineTargetAndOverlaySampleAreTheSamePick() {
        val e = FakeEngine()
        val l = layer(e)
        assertTrue(l.start(BtrxBearingSettings(), false, true))
        var sampleId = -1
        l.onSrcSample = { sample, _, _ -> sampleId = sample.srcId }
        val prev = BtrxRc35.mapCueMode
        BtrxRc35.mapCueMode = BtrxRc35.ListenMode.SCAN
        try {
            l.onFrame(frame(P.NEW_SIGNAL, shortSignal(0x0200, 2) + shortSignal(0x0100, 1)), meta(), true, false)
            l.onFrame(frame(P.SRC_REPORT, srcReport(0x0200 to -50, 0x0100 to -50)), meta(), true, false)
        } finally {
            BtrxRc35.mapCueMode = prev
        }
        assertEquals(listOf(0x0100), e.targets)
        assertEquals(0x0100, sampleId)
    }

    @Test fun pinpointReadsSrcReportInIgnoreBeforeTheEngine() {
        val e = FakeEngine()
        val l = layer(e)
        assertTrue(l.start(BtrxBearingSettings(), false, true))
        assertEquals(listOf("BBPIN open src=0100"), l.pinpoint.open(0x0100))
        val lines = ArrayList<String>()
        var view: BtrxPinpoint.View? = null
        l.onReportFed = { v, logs -> view = v; lines += logs }
        val prev = BtrxRc35.mapCueMode
        BtrxRc35.mapCueMode = BtrxRc35.ListenMode.IGNORE
        try {
            l.onFrame(frame(P.SRC_REPORT, srcReport(0x0100 to -50)), meta(), true, false)
        } finally {
            BtrxRc35.mapCueMode = prev
        }
        assertTrue(e.srcReports.isEmpty())
        assertEquals(BtrxPinpoint.Arrow.AHEAD, view?.arrow)
        assertEquals(-50, view?.portDbm)
        assertEquals(-50, view?.stbdDbm)
        assertTrue(lines.any { it.startsWith("BBPIN src=0100 ") })
        val src = BtrxBearingSource(
            index = 0, key = 1L, shortId = "s", provisional = false, devClass = 0, rgb = 0, flags = 0,
            firstHeardUs = 0L, lastHeardUs = 0L, reportsIn = 1, reportsUsed = 1, reportsInWindow = 1,
            peakAlpha = 1f, estimate = null, latestRay = null, srcId = 0x0100,
        )
        val sig = l.signalFor(src, listOf(src))
        assertEquals(-50, sig?.rssiPortDbm)
        assertEquals(-50, sig?.rssiStbdDbm)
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

    private fun srcReport(vararg rssi: Pair<Int, Int>): ByteArray {
        val p = ByteArray(14 + rssi.size * 6)
        p[0] = 1
        P.putU32(p, 1, 10_000L)
        p[5] = 0x01
        p[8] = 0xFF.toByte()
        p[9] = 0xFF.toByte()
        p[10] = 1
        rssi.forEachIndexed { i, (id, db) ->
            val o = 14 + i * 6
            p[o] = (id and 0xFF).toByte()
            p[o + 1] = ((id ushr 8) and 0xFF).toByte()
            p[o + 2] = db.toByte()
            p[o + 3] = db.toByte()
            p[o + 4] = 1
            p[o + 5] = 0x11
        }
        return p
    }

    @Test fun fadeReadout() {
        assertEquals(300f, BtrxBearingSettings.halfStrengthFallbackS(600f, 1f), 1e-3f)
        assertEquals("7:04", BtrxBearingSettings.minSec(BtrxBearingSettings.halfStrengthFallbackS(600f, 2f)))
        assertEquals("Linear", BtrxBearingSettings.shapeLabel(1f))
        assertEquals("Accelerating", BtrxBearingSettings.shapeLabel(4f))
        assertEquals("half strength at 5:00", BtrxBearingText.halfStrength(300f))
        assertEquals("12 s ago", BtrxBearingText.lastHeard(13_000_000L, 1_000_000L))
    }

    // ---- field test Nov 13: status line, pose stream ----

    private fun statsArray(reportsIn: Int, used: Int, noHeading: Int, noPosition: Int) =
        DoubleArray(BtrxBearingNative.STATS_SIZE).also { it[0] = reportsIn.toDouble(); it[2] = used.toDouble(); it[4] = noHeading.toDouble(); it[5] = noPosition.toDouble(); it[24] = 1.0 }

    @Test fun statusExplainsMissingPoseBeforeAnySnapshot() {
        val e = FakeEngine()
        val l = layer(e)
        l.start(BtrxBearingSettings(), false, true)
        e.stats = statsArray(12, 0, 7, 5)
        l.steeringDesignator = null
        l.liveStreamCount = 1
        l.onFrame(frame(P.SRC_REPORT, ByteArray(14)), meta(), fromPairedPod = true, fromDeskPod = false)
        tickAt(l, now + 200_000L)
        val st = l.status.value!!
        assertEquals(12, st.stats!!.reportsIn)
        assertTrue(st.line!!, st.line!!.startsWith("Bearing layer: on the stream of the drone carrying the Drone Pod"))
        assertTrue(st.line!!.endsWith("Reports 12: placed 0, no heading 7, no position 5, late 0, gated 0"))
        // A stream is now the pose stream, but no SEI yaw has come in.
        l.steeringDesignator = "1sar7djmtrc4td"
        tickAt(l, now + 1_100_000L)
        assertTrue(l.status.value!!.line!!.startsWith("Bearing layer: no heading from 1sar7djmtrc4td video (DJI SEI)"))
        // Yaw arrives (case-insensitive designator), then position: the next reason is "no report placed yet".
        l.onYaw("1SAR7DjMtrc4td", 90.0, wall)
        tickAt(l, now + 1_100_000L)
        assertTrue(l.status.value!!.line!!.startsWith("Bearing layer: no Remote ID position for 1sar7djmtrc4td"))
        l.onPosition("1sar7DjMtrc4td", 39.153047, -121.132901, wall)
        tickAt(l, now + 1_100_000L)
        assertTrue(l.status.value!!.line!!.startsWith("Bearing layer: no report placed yet"))
        // Shading on screen: no status line.
        e.publish = true
        tickAt(l, now + 1_100_000L)
        assertNull(l.status.value!!.line)
        l.stop()
        assertNull(l.status.value)
    }

    @Test fun statusReasonsInOrder() {
        fun line(steer: Float? = 1f, d: String? = "A", live: Int = 1, yaw: Float? = 0.1f, pos: Float? = 0.5f, drawing: Boolean = false, hidden: Boolean = false) =
            BtrxBearingText.statusLine(BtrxBearingStatusInput(null, d, live, steer, yaw, pos, drawing, hidden))
        assertNull(line(drawing = true))
        assertEquals("Bearing layer: no reports from the paired Drone Pod", line(steer = null))
        assertEquals("Bearing layer: no reports from the paired Drone Pod", line(steer = 11f))
        assertTrue(line(d = null, live = 0)!!.startsWith("Bearing layer: no drone video."))
        assertEquals("Bearing layer: no heading from A video (DJI SEI)", line(yaw = 3.5f))
        assertEquals("Bearing layer: no Remote ID position for A", line(pos = null))
        assertEquals("Bearing layer: every source with shading is hidden", line(hidden = true))
        assertEquals("Bearing layer: no report placed yet", line())
    }

    @Test fun effectivePoseStream() {
        assertEquals("A", BtrxSteeringTarget.effective(null, setOf("A")))
        assertNull(BtrxSteeringTarget.effective(null, setOf("A", "B")))
        assertEquals("B", BtrxSteeringTarget.effective("B", setOf("A", "B")))
        assertEquals("A", BtrxSteeringTarget.effective("C", setOf("A")))
        assertNull(BtrxSteeringTarget.effective("C", emptySet()))
    }

    /** Nov 17: either answer closes the suggestion at once (ownAnswers) and sets the layer flags; it never comes back for that source. */
    @Test fun ownSuggestionAnswersCloseAndStay() {
        val e = FakeEngine()
        val logs = mutableListOf<String>()
        val l = BtrxBearingLayer(e, monoUs = { now }, wallMs = { wall }, log = { logs += it })
        l.start(BtrxBearingSettings(), false, true)
        val own = BtrxOwnSuggestionTest.src(7L, "QBXFvg", srcId = 50203, flags = BtrxBearingNative.SRC_OWN_SUSPECT)
        val other = BtrxOwnSuggestionTest.src(8L, "Ab12Cd", srcId = 0, flags = BtrxBearingNative.SRC_OWN_SUSPECT)
        assertEquals(own, BtrxOwnSuggestion.pick(listOf(own, other), l.ownAnswers.value))
        l.answerOwnSuggestion(own, own = true)
        // Build 492: own aircraft is a reversible Mute, not an ignore.
        assertEquals(Triple(listOf(7L), BtrxBearingNative.SRC_MUTED, BtrxBearingNative.SRC_MUTED), e.flags.last())
        assertTrue(logs.last().startsWith("BBOWN QBXFvg answered own aircraft (id 50203)"))
        // The same snapshot (flags not yet ignored) no longer shows it; the next suspect does.
        assertEquals(other, BtrxOwnSuggestion.pick(listOf(own, other), l.ownAnswers.value))
        l.answerOwnSuggestion(other, own = false)
        assertEquals(Triple(listOf(8L), BtrxBearingNative.SRC_OWN_CLEARED or BtrxBearingNative.SRC_OWN_SUSPECT,
            BtrxBearingNative.SRC_OWN_CLEARED), e.flags.last())
        assertTrue(logs.last().startsWith("BBOWN Ab12Cd answered not mine"))
        assertNull(BtrxOwnSuggestion.pick(listOf(own, other), l.ownAnswers.value))
        // Across a layer restart (fresh native flags) and an address change with the same src_id.
        l.stop(); l.start(BtrxBearingSettings(), false, true)
        val rotated = own.copy(key = 99L)
        assertNull(BtrxOwnSuggestion.pick(listOf(own, rotated, other), l.ownAnswers.value))
    }

    /** Mute hides the source in the bearing layer before any MUTE_ACK. Scan drops that hide. */
    @Test fun sessionMuteHidesTheSourceAndScanClearsIt() {
        val e = FakeEngine()
        val l = BtrxBearingLayer(e, monoUs = { now }, wallMs = { wall })
        l.start(BtrxBearingSettings(), false, true)
        l.applyRc33Hides(setOf(7L))
        assertEquals(Triple(listOf(7L), BtrxBearingNative.SRC_IGNORED, BtrxBearingNative.SRC_IGNORED), e.flags.last())
        l.clearSessionHides()
        assertEquals(Triple(listOf(7L), BtrxBearingNative.SRC_IGNORED, 0), e.flags.last())
    }

    /** "Mute all except this" hides the planned keys in one write; the layer can still un-hide only those. */
    @Test fun ignoreAllAppliesAndRestoresOnlyItsKeys() {
        val e = FakeEngine()
        val logs = mutableListOf<String>()
        val l = BtrxBearingLayer(e, monoUs = { now }, wallMs = { wall }, log = { logs += it })
        l.start(BtrxBearingSettings(), false, true)
        val plan = BtrxIgnoreAllPlan(1L, "Garmin", listOf(8L, 9L, 10L), listOf(1000), podRoom = 31, overLimit = 0)
        l.applyIgnoreAll(plan)
        assertEquals(Triple(listOf(8L, 9L, 10L), BtrxBearingNative.SRC_IGNORED, BtrxBearingNative.SRC_IGNORED), e.flags.last())
        assertEquals(setOf(8L, 9L, 10L), l.ignoredByAll.value)
        assertEquals("BBIGN all except Garmin: 3 muted here, 1 to the Drone Pod (room 31, 0 over its list)", logs.last())
        l.setIgnored(3L, true)                                  // own aircraft, not part of it
        assertEquals(3, l.restoreIgnoreAll())
        assertEquals(Triple(listOf(8L, 9L, 10L), BtrxBearingNative.SRC_IGNORED, 0), e.flags.last())
        assertTrue(l.ignoredByAll.value.isEmpty())
        assertEquals("BBIGN restore: 3 no longer ignored here", logs.last())
        assertEquals(0, l.restoreIgnoreAll())
    }

    /** Dec 22 2026: a reconnect to the same Desk Pod keeps the displayed BTRX state. */
    @Test fun sameDeskPodReconnectKeepsDisplayedStateAndDifferentDeskPodClears() {
        val a = 0x66c842caL
        val b = 0x12345678L
        assertFalse(BtrxDisplaySession.reconnectClearsDisplay(null, a))
        assertFalse(BtrxDisplaySession.reconnectClearsDisplay(a, a))
        assertTrue(BtrxDisplaySession.reconnectClearsDisplay(a, b))

        val e = FakeEngine()
        val l = layer(e)
        l.start(BtrxBearingSettings(), false, true)
        e.calls.clear()
        l.onConnected(BtrxDisplaySession.reconnectClearsDisplay(a, a))
        assertFalse("same Desk Pod reconnect keeps the signal book and engine sources", e.calls.contains("unmapAll"))
        l.onConnected()
        assertFalse("default reconnect keeps the displayed state", e.calls.contains("unmapAll"))
        l.onConnected(BtrxDisplaySession.reconnectClearsDisplay(a, b))
        assertTrue("a different Desk Pod clears", e.calls.contains("unmapAll"))
        // The reconnect burst still starts.
        pings.clear()
        l.onConnected(false)
        tickAt(l, now + 200_000L)
        assertEquals(1, pings.size)
    }
}
