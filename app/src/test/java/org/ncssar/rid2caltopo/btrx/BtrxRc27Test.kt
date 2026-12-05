package org.ncssar.rid2caltopo.btrx

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** RC-27: DETECT2, labels, last-heard, quiet reason. Same vectors as the C test and iOS. */
class BtrxRc27Test {
    private val root = sequenceOf(
        File("../tools/btrx_bearing_test/vectors/rc27_vectors.json"),
        File("tools/btrx_bearing_test/vectors/rc27_vectors.json"),
    ).first { it.isFile }
    private val json = JSONObject(root.readText())

    private fun hex(s: String) = P.fromHex(s)
    private fun str(o: JSONObject, k: String) = if (o.isNull(k)) null else o.getString(k)
    private fun lng(o: JSONObject, k: String) = if (o.isNull(k)) null else o.getLong(k)
    private fun num(o: JSONObject, k: String) = if (o.isNull(k)) null else o.getInt(k)

    @Test fun infoHashAndAdvertMatchTheFirmware() {
        val ads = json.getJSONArray("ad")
        assertTrue(ads.length() >= 5)
        for (i in 0 until ads.length()) {
            val a = ads.getJSONObject(i)
            val adv = hex(a.getString("adv"))
            val rsp = hex(a.getString("rsp"))
            assertEquals(a.getString("name"), a.getInt("infoHash"), BtrxDetect2Fields.infoHash(adv, rsp))
            val ad = BtrxDetect2Fields.advertFromAd(adv, rsp, a.getInt("infoHash"))
            assertEquals(a.getString("name") + " company", a.getInt("company"), ad.companyId)
            assertEquals(a.getString("name") + " uuid", a.getInt("uuid"), ad.uuid16)
            assertArrayEquals(a.getString("name"), hex(a.getString("mfg")), ad.mfg)
            assertEquals(BtrxDetect2Fields.fpHash(a.getInt("infoHash")), ad.fpHash)
        }
    }

    @Test fun detect2GoldenPayloadFrameAndEdges() {
        val d = json.getJSONObject("detect2")
        val payload = hex(d.getString("payload"))
        assertEquals(101, payload.size)
        val parsed = P.parseDetect2(payload)
        assertEquals(d.getLong("windowEndMs"), parsed.windowEndMs)
        assertEquals(d.getInt("rollX2"), parsed.rollX2)
        assertEquals(d.getInt("pitchX2"), parsed.pitchX2)
        assertEquals(d.getInt("rollRateDps"), parsed.rollRateDps)
        assertEquals(d.getInt("n"), parsed.n)
        assertEquals(d.getInt("nSeen"), parsed.nSeen)
        assertEquals(3, parsed.records.size)
        val r0 = parsed.records[0]
        assertTrue(r0.full); assertEquals(2, r0.addrType); assertEquals(2, r0.pdu)
        assertEquals(0x45F8, r0.infoHash); assertEquals(1234, r0.ageMs); assertEquals(17, r0.spanDs)
        assertEquals(-61, r0.rssiPort); assertEquals(-128, r0.rssiStbd); assertEquals(-55, r0.peakRssi)
        assertEquals(9, r0.hitsPort); assertEquals(0, r0.hitsStbd)
        assertArrayEquals(hex("02010605ff4c001005"), r0.adv)
        assertArrayEquals(hex("06095761746368"), r0.rsp)
        val r1 = parsed.records[1]
        assertTrue(r1.full); assertEquals(0, r1.addrType); assertEquals(0, r1.pdu)
        assertArrayEquals(hex("e33f11223344"), r1.macLsbFirst)
        assertEquals(0xF991, r1.infoHash); assertEquals(250, r1.ageMs); assertEquals(20, r1.spanDs)
        assertEquals(-92, r1.rssiPort); assertEquals(-95, r1.rssiStbd); assertEquals(-90, r1.peakRssi)
        assertEquals(3, r1.hitsPort); assertEquals(2, r1.hitsStbd)
        assertEquals(15, r1.adv.size); assertEquals(0, r1.rsp.size)
        val r2 = parsed.records[2]
        assertFalse(r2.full); assertEquals(1, r2.addrType); assertEquals(1, r2.pdu)
        assertTrue(r2.coded); assertTrue(r2.varied)
        assertEquals(0xC9D2, r2.infoHash); assertEquals(900, r2.ageMs); assertEquals(5, r2.spanDs)
        assertEquals(-128, r2.rssiPort); assertEquals(-77, r2.rssiStbd); assertEquals(-74, r2.peakRssi)
        assertEquals(0, r2.hitsPort); assertEquals(4, r2.hitsStbd)

        val frame = P.decodeFrame(hex(d.getString("frame")))
        assertEquals(114, d.getString("frame").length / 2)
        assertEquals(P.DETECT2, frame.type)
        assertEquals("DETECT2", frame.typeName)
        assertEquals(d.getInt("seq"), frame.seq)
        assertEquals(d.getLong("podId"), frame.podId)
        assertArrayEquals(payload, frame.payload)
        val line = BtrxDetect2Log.describe(parsed)
        assertTrue(line.startsWith("DETECT2 window_end_ms=595489 n=3 n_seen=7 full=2 digest=1 recs=["))
        assertTrue(line.contains("at=2 full hash=0x45f8 rssi=-61/-128 peak=-55 hits=9/0 cid=0x004c uuid=0x0000 adv=9 rsp=7"))
        assertFalse(line.contains("a0a1"))
        assertFalse(line.contains("3fe3"))

        assertEquals(0, P.parseDetect2(payload.copyOf(30)).records.size)
        val one = P.parseDetect2(payload.copyOf(48))
        assertEquals(1, one.records.size)
        assertEquals(3, one.n)
        val more = payload.copyOf()
        more[10] = 9
        val bigger = P.parseDetect2(more)
        assertEquals(9, bigger.n)
        assertEquals(3, bigger.records.size)

        val over = payload.copyOf(48)
        over[12 + 18] = 32
        assertEquals(0, P.parseDetect2(over).records.size)

        val slack = ByteArray(12 + 36 + 3)
        payload.copyInto(slack, 0, 0, 48)
        slack[10] = 1
        slack[12] = (slack[12] + 3).toByte()
        val skipped = P.parseDetect2(slack)
        assertEquals(1, skipped.records.size)
        assertEquals(0x45F8, skipped.records[0].infoHash)
        assertEquals(9, skipped.records[0].adv.size)

        try {
            P.parseDetect2(ByteArray(11))
            assertTrue("short header must throw", false)
        } catch (_: P.PayloadException) {}
    }

    @Test fun cacheAcksTheGoldenFrameThenDigests() {
        val d = json.getJSONObject("detect2")
        val ack = json.getJSONObject("ack")
        val parsed = P.parseDetect2(hex(d.getString("payload")))
        val cache = BtrxDetect2Cache()
        val now = 1_000_000L
        val plan = cache.plan(parsed.records, now)
        assertEquals(0, plan.rejected)
        assertEquals(ack.getString("have"), P.hex(P.detectAckPayload(P.DACK_HAVE, plan.have.map { P.DetectAckEntry(it.addrType, it.macLsbFirst, it.infoHash) })))
        assertEquals(ack.getString("need"), P.hex(P.detectAckPayload(P.DACK_NEED_FULL, plan.need.map { P.DetectAckEntry(it.addrType, it.macLsbFirst, it.infoHash) })))
        assertEquals(3, plan.pushes.size)
        assertEquals(0x004C, plan.pushes[0].companyId)

        val rec0 = parsed.records[0]
        val digest0 = P.Detect2Record(
            rec0.addrType, rec0.pdu, rec0.coded, rec0.varied, false, rec0.macLsbFirst, rec0.infoHash,
            rec0.ageMs, rec0.spanDs, rec0.rssiPort, rec0.rssiStbd, rec0.peakRssi, rec0.hitsPort, rec0.hitsStbd,
            ByteArray(0), ByteArray(0),
        )
        val cached = cache.plan(listOf(digest0), now + 1_000)
        assertTrue(cached.have.isEmpty())
        assertTrue(cached.need.isEmpty())
        assertEquals(0x004C, cached.pushes.single().companyId)
        assertArrayEquals(hex("1005"), cached.pushes.single().mfg)
        assertEquals(0, cached.pushes.single().uuid16)

        val rec2 = parsed.records[2]
        val asked = cache.plan(listOf(rec2), now + 2_000)
        assertEquals(ack.getString("need"), P.hex(P.detectAckPayload(P.DACK_NEED_FULL, asked.need.map { P.DetectAckEntry(it.addrType, it.macLsbFirst, it.infoHash) })))
        assertEquals(0, asked.pushes.single().companyId)
        assertEquals(0, asked.pushes.single().mfg.size)
        cache.noteAsked(asked.need, now + 2_000)
        val again = cache.plan(listOf(rec2), now + 2_000 + 29_000)
        assertTrue(again.need.isEmpty())
        val later = cache.plan(listOf(rec2), now + 2_000 + 30_000)
        assertEquals(1, later.need.size)

        val bad = P.Detect2Record(
            rec0.addrType, rec0.pdu, rec0.coded, rec0.varied, true, rec0.macLsbFirst, rec0.infoHash xor 0x00FF,
            rec0.ageMs, rec0.spanDs, rec0.rssiPort, rec0.rssiStbd, rec0.peakRssi, rec0.hitsPort, rec0.hitsStbd,
            rec0.adv, rec0.rsp,
        )
        val rejected = BtrxDetect2Cache().plan(listOf(bad), now)
        assertEquals(1, rejected.rejected)
        assertTrue(rejected.have.isEmpty())
        assertTrue(rejected.pushes.isEmpty())
    }

    @Test fun labelsMatchTheFixture() {
        val rows = json.getJSONArray("labels")
        assertTrue(rows.length() >= 12)
        for (i in 0 until rows.length()) {
            val r = rows.getJSONObject(i)
            val got = BtrxIdentText.formatName(
                r.getInt("make"), r.getInt("modelKind"), r.getInt("model"), r.getInt("instance"),
                r.getBoolean("tentative"), str(r, "makeName"), r.getInt("srcId"), str(r, "shortId"),
            )
            assertEquals(r.getString("expect"), got)
        }
        assertEquals("?/?", BtrxIdentText.formatName(0, 0, 0, 0, false))
        assertEquals("Apple/0x10-1", BtrxIdentText.formatName(0x004C, BtrxIdentText.MODEL_MFG_TYPE, 0x10, 1, false, "Apple"))
    }

    @Test fun quietReasonsMatchTheFixture() {
        val rows = json.getJSONArray("quiet")
        assertTrue(rows.length() >= 10)
        for (i in 0 until rows.length()) {
            val r = rows.getJSONObject(i)
            val got = BtrxQuietReason.reason(
                r.getLong("now"), r.getLong("watchedLast"), lng(r, "lastPod"), lng(r, "lastOther"),
                r.getBoolean("othersIgnored"), num(r, "healthSum"), lng(r, "healthAge"), r.getInt("newSince"),
            )
            val expect = str(r, "expect")
            assertEquals(r.getString("name"), expect, got)
        }
        assertEquals("3:12", BtrxQuietReason.clockMs(192_000))
        assertEquals("1:01:01", BtrxQuietReason.clockMs(3_661_000))
    }

    @Test fun watchedStaleSourceIsLastHeard() {
        val now = 100_000_000L
        val stale = src(key = 7, last = now - 61_000_000, rssi = -92, strongest = true)
        val other = src(key = 8, last = now - 1_000_000, rssi = -70, strongest = false)
        val snap = snap(now, listOf(stale, other), focus = 7)
        assertEquals(BtrxBearingDrawMode.LAST_HEARD, BtrxBearingView.drawMode(stale, snap))
        assertEquals(BtrxBearingDrawMode.DIM, BtrxBearingView.drawMode(other, snap))
        val hidden = snap(now, listOf(stale), focus = 0)
        assertEquals(BtrxBearingDrawMode.HIDDEN, BtrxBearingView.drawMode(stale, hidden))
        val muted = stale.copy(flags = BtrxBearingNative.SRC_MUTED)
        assertEquals(BtrxBearingDrawMode.HIDDEN, BtrxBearingView.drawMode(muted, snap(now, listOf(muted), focus = 7)))
        val label = BtrxBearingView.lastHeardLabel(stale.copy(maxRssiDbm = -92), now)
        assertTrue(label.contains("last heard 1:01 ago"))
        assertTrue(label.endsWith("· -92 dBm"))
        val noRssi = BtrxBearingView.lastHeardLabel(stale.copy(maxRssiDbm = null), now)
        assertFalse(noRssi.contains("dBm"))
        val point = BtrxBearingView.lastHeardPoint(stale)
        assertEquals(39.1, point!!.first, 0.0)
        assertEquals(-121.1, point.second, 0.0)
        assertTrue(BtrxBearingView.panelHeard(stale, now, 7L).startsWith("last heard "))
        assertFalse(BtrxBearingView.panelHeard(other, now, 7L).startsWith("last heard"))
    }

    private fun src(key: Long, last: Long, rssi: Int, strongest: Boolean) = BtrxBearingSource(
        index = 0, key = key, shortId = "AbCdEf", provisional = false, devClass = 1, rgb = 0x2196F3, flags = 0,
        firstHeardUs = last - 5_000_000, lastHeardUs = last, reportsIn = 4, reportsUsed = 4, reportsInWindow = 4,
        peakAlpha = 0.4f,
        estimate = BtrxBearingEstimate(39.0, -121.0, 9f, 4f, 30f, false, 0.0, 0.0, 0f),
        latestRay = null, lastRssiDbm = rssi, maxRssiDbm = rssi,
        strongestLat = if (strongest) 39.1 else null, strongestLon = if (strongest) -121.1 else null,
        srcId = 60811,
    )

    private fun snap(now: Long, sources: List<BtrxBearingSource>, focus: Long) = BtrxBearingSnapshot(
        1L, now, 0, 0, 0.0, 0.0, 0.0, 0.0, ByteArray(0), sources,
        BtrxBearingStats(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, 0L, 0L, 0L, 0, 0, 0f, 0f, 0, 0, 0, 0L, 0, emptyList()),
        focusKey = focus,
    )
}
