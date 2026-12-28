package org.ncssar.rid2caltopo.btrx

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

class BtrxSearcherFilterTest {
    private fun feature(id: String, cls: String, title: String, geom: JSONObject, extra: JSONObject = JSONObject()): JSONObject {
        val props = JSONObject().put("class", cls).put("title", title)
        extra.keys().forEach { props.put(it, extra.get(it)) }
        return JSONObject().put("id", id).put("properties", props).put("geometry", geom)
    }

    private fun line(lat: Double, lon: Double, ts: Long) = JSONObject()
        .put("type", "LineString")
        .put("coordinates", JSONArray().put(JSONArray().put(lon).put(lat).put(0).put(ts)))

    private fun point(lat: Double, lon: Double) = JSONObject()
        .put("type", "Point")
        .put("coordinates", JSONArray().put(lon).put(lat))

    @Test fun appTrackTimestampPrefersCoordinateThenPropertyThenReceive() {
        val ctx = CaltopoSearcherContext()
        val t0 = 1_700_000_000_000L
        ctx.ingest(feature("t1", "AppTrack", "Team 3", line(37.0, -122.0, t0 + 5_000)), "delta", t0 + 6_000)
        assertEquals(t0 + 5_000, ctx.snapshot(t0 + 6_000).tracks["t1"]!!.last!!.updatedTs)
        val propsOnly = feature("t2", "AppTrack", "Team 4", JSONObject().put("type", "Point").put("coordinates", JSONArray().put(-122.0).put(37.1)),
            JSONObject().put("updated", t0 + 8_000))
        ctx.ingest(propsOnly, "delta", t0 + 9_000)
        assertEquals(t0 + 8_000, ctx.snapshot(t0 + 9_000).tracks["t2"]!!.last!!.updatedTs)
    }

    @Test fun droneTracksAndDeletesAreExcluded() {
        val ctx = CaltopoSearcherContext()
        ctx.setDroneFolderId("drone-folder")
        val drone = feature("d1", "AppTrack", "Drone", line(37.0, -122.0, 1_700_000_000_000L), JSONObject().put("folderId", "drone-folder"))
        ctx.ingest(drone, "delta", 1_700_000_000_000L)
        assertTrue(ctx.snapshot(1_700_000_000_000L).tracks.isEmpty())
        ctx.ingest(feature("t1", "AppTrack", "Team", line(37.0, -122.0, 1_700_000_000_000L)), "delta", 1_700_000_000_000L)
        ctx.ingest(JSONObject().put("id", "t1").put("deleted", true), "ids-prune", 1_700_000_000_100L)
        assertTrue(ctx.snapshot(1_700_000_000_100L).tracks.isEmpty())
    }

    @Test fun icpKeywordsAndAssignmentStatus() {
        val ctx = CaltopoSearcherContext()
        ctx.ingest(feature("m1", "Marker", "Incident Command", point(37.0, -122.0)), "delta", 1L)
        ctx.ingest(feature("a1", "Assignment", "Div A", JSONObject().put("type", "Polygon").put(
            "coordinates", JSONArray().put(JSONArray()
                .put(JSONArray().put(-122.0).put(37.0))
                .put(JSONArray().put(-122.001).put(37.0))
                .put(JSONArray().put(-122.001).put(37.001))
                .put(JSONArray().put(-122.0).put(37.0)))), JSONObject().put("status", "INPROGRESS")), "delta", 1L)
        ctx.ingest(feature("a2", "Assignment", "Done", JSONObject().put("type", "Polygon").put(
            "coordinates", JSONArray().put(JSONArray()
                .put(JSONArray().put(-122.0).put(37.0))
                .put(JSONArray().put(-122.001).put(37.0))
                .put(JSONArray().put(-122.001).put(37.001))
                .put(JSONArray().put(-122.0).put(37.0)))), JSONObject().put("status", "COMPLETED")), "delta", 1L)
        val snap = ctx.snapshot(1L)
        assertEquals(CaltopoSearcherContext.ZoneKind.ICP, snap.icpZones.first { it.id == "m1" }.kind)
        assertEquals(1, snap.assignments.size)
        assertEquals("a1", snap.assignments[0].id)
    }

    @Test fun coneRadiusCapsAt400m() {
        assertEquals(30.0, BtrxSearcherGeo.coneRadiusM(0.0, 1.2), 0.01)
        assertEquals(400.0, BtrxSearcherGeo.coneRadiusM(400.0, 1.2), 0.01)
    }

    private fun src(
        key: Long, srcId: Int, lat: Double, lon: Double, major: Float = 15f, reports: Float = 40f,
        heard: Long = 10_000L, phone: Boolean = true, logical: Int = srcId,
    ) = BtrxSearcherClassifier.SourceIn(
        key, srcId, logical, "S$srcId", 0x112233,
        BtrxSearcherClassifier.Fingerprint(1, 1, 0, 0, 1, if (phone) 1 else 2),
        BtrxBearingEstimate(lat, lon, major / 2f, major / 4f, 0f, false, 0.0, 0.0, 0f),
        -70, -60, heard, 0L, reports, false, false, false, false, false, false, true, 0,
    )

    private fun emptyCtx(now: Long) = CaltopoSearcherContext.Snapshot("", 0, now, emptyMap(), emptyList(), emptyList(), emptyList())

    @Test fun unexplainedSourceIsTier1() {
        val c = BtrxSearcherClassifier()
        val now = 20_000L
        val st = c.evaluate(BtrxSearcherClassifier.Input(now, listOf(src(1, 11, 37.0, -122.0)), emptyCtx(now)))
        assertEquals(BtrxSearcherClassifier.Tier.T1_PRIORITY, st.byKey[1]!!.tier)
    }

    @Test fun icpHoldFiveSecondsBecomesTier3() {
        val c = BtrxSearcherClassifier()
        val ctx = CaltopoSearcherContext.Snapshot(
            "MAP", 1, 0, emptyMap(),
            listOf(CaltopoSearcherContext.IcpZone("icp", CaltopoSearcherContext.ZoneKind.ICP, 37.0, -122.0, 100.0, "ICP")),
            emptyList(), emptyList(),
        )
        var last = c.evaluate(BtrxSearcherClassifier.Input(1_000, listOf(src(1, 11, 37.0, -122.0, heard = 1_000)), ctx))
        last = c.evaluate(BtrxSearcherClassifier.Input(6_500, listOf(src(1, 11, 37.0, -122.0, heard = 6_500)), ctx))
        assertEquals(BtrxSearcherClassifier.Tier.T3_LIKELY, last.byKey[1]!!.tier)
        assertTrue(BtrxSearcherClassifier.Reason.ICP in last.byKey[1]!!.reasons)
    }

    @Test fun subjectOverrideWins() {
        val c = BtrxSearcherClassifier()
        c.setOverride(11, 11, BtrxSearcherClassifier.Override.SUBJECT)
        val now = 20_000L
        val st = c.evaluate(BtrxSearcherClassifier.Input(now, listOf(src(1, 11, 37.0, -122.0)), emptyCtx(now)))
        assertEquals(BtrxSearcherClassifier.Tier.T1_PRIORITY, st.byKey[1]!!.tier)
        assertTrue(BtrxSearcherClassifier.Reason.VO in st.byKey[1]!!.reasons)
    }

    @Test fun lagAlignedTrackMatchAndWalkerPastStationarySubject() {
        val c = BtrxSearcherClassifier()
        val t0 = 100_000L
        // Stationary subject at origin; searcher track walks past.
        for (i in 0..20) {
            val now = t0 + i * 1_000L
            c.evaluate(BtrxSearcherClassifier.Input(now, listOf(src(1, 11, 37.0, -122.0, heard = now)), emptyCtx(now)))
        }
        // Track sample 20 s late still matches buffered fix at T.
        c.onTrackSample(CaltopoSearcherContext.TrackSample("trk", 37.0, -122.0, t0 + 5_000), t0 + 25_000)
        c.onTrackSample(CaltopoSearcherContext.TrackSample("trk", 37.0, -122.0, t0 + 21_000), t0 + 41_000)
        val matched = c.evaluate(BtrxSearcherClassifier.Input(t0 + 22_000, listOf(src(1, 11, 37.0, -122.0, heard = t0 + 22_000)), emptyCtx(t0 + 22_000)))
        assertEquals(BtrxSearcherClassifier.Tier.T3_LIKELY, matched.byKey[1]!!.tier)

        val subject = BtrxSearcherClassifier()
        for (i in 0..20) {
            val now = t0 + i * 1_000L
            subject.evaluate(BtrxSearcherClassifier.Input(now, listOf(src(2, 22, 37.0, -122.0, heard = now)), emptyCtx(now)))
        }
        // Searcher walks 80 m while subject fix stays put: lockstep fails.
        subject.onTrackSample(CaltopoSearcherContext.TrackSample("walk", 37.0, -122.0, t0 + 2_000), t0 + 22_000)
        subject.onTrackSample(CaltopoSearcherContext.TrackSample("walk", 37.0007, -122.0, t0 + 20_000), t0 + 40_000)
        val stay = subject.evaluate(BtrxSearcherClassifier.Input(t0 + 21_000, listOf(src(2, 22, 37.0, -122.0, heard = t0 + 21_000)), emptyCtx(t0 + 21_000)))
        assertTrue(stay.byKey[2]!!.tier != BtrxSearcherClassifier.Tier.T3_LIKELY)
    }

    @Test fun clusterNeedsThreeLogicalIdsAndTwoPhones() {
        val c = BtrxSearcherClassifier()
        val now0 = 50_000L
        fun burst(now: Long, phones: Boolean) = c.evaluate(
            BtrxSearcherClassifier.Input(
                now,
                listOf(
                    src(1, 1, 37.0, -122.0, heard = now, phone = phones, logical = 1),
                    src(2, 2, 37.00005, -122.0, heard = now, phone = phones, logical = 2),
                    src(3, 3, 37.00008, -122.0, heard = now, phone = false, logical = 3),
                ),
                emptyCtx(now),
            ),
        )
        burst(now0, true)
        burst(now0 + 10_000, true)
        val later = burst(now0 + 14_000, true)
        assertEquals(BtrxSearcherClassifier.Tier.T2_POSSIBLE, later.byKey[1]!!.tier)

        val onePerson = BtrxSearcherClassifier()
        onePerson.evaluate(BtrxSearcherClassifier.Input(now0, listOf(
            src(1, 1, 37.0, -122.0, heard = now0, phone = true, logical = 1),
            src(2, 2, 37.00002, -122.0, heard = now0, phone = false, logical = 2),
            src(3, 3, 37.00003, -122.0, heard = now0, phone = false, logical = 3),
        ), emptyCtx(now0)))
        onePerson.evaluate(BtrxSearcherClassifier.Input(now0 + 10_000, listOf(
            src(1, 1, 37.0, -122.0, heard = now0 + 10_000, phone = true, logical = 1),
            src(2, 2, 37.00002, -122.0, heard = now0 + 10_000, phone = false, logical = 2),
            src(3, 3, 37.00003, -122.0, heard = now0 + 10_000, phone = false, logical = 3),
        ), emptyCtx(now0 + 10_000)))
        val again = onePerson.evaluate(BtrxSearcherClassifier.Input(now0 + 14_000, listOf(
            src(1, 1, 37.0, -122.0, heard = now0 + 14_000, phone = true, logical = 1),
            src(2, 2, 37.00002, -122.0, heard = now0 + 14_000, phone = false, logical = 2),
            src(3, 3, 37.00003, -122.0, heard = now0 + 14_000, phone = false, logical = 3),
        ), emptyCtx(now0 + 14_000)))
        assertEquals(BtrxSearcherClassifier.Tier.T1_PRIORITY, again.byKey[1]!!.tier)
    }

    @Test fun fingerprintCarryoverCopiesTier3() {
        val c = BtrxSearcherClassifier()
        c.setOverride(11, 11, BtrxSearcherClassifier.Override.TEAM)
        val now = 10_000L
        c.evaluate(BtrxSearcherClassifier.Input(now, listOf(src(1, 11, 37.0, -122.0, heard = now)), emptyCtx(now)))
        val next = c.evaluate(
            BtrxSearcherClassifier.Input(
                now + 1_000, listOf(src(2, 12, 37.0, -122.0, heard = now + 1_000)), emptyCtx(now + 1_000),
                fingerprintLinks = listOf(12 to 11),
            ),
        )
        assertEquals(BtrxSearcherClassifier.Tier.T3_LIKELY, next.byKey[2]!!.tier)
        assertTrue(12 in next.pendingAdds)
    }

    @Test fun tier1LabelsAreUncappedAndShowSearchersHysteresis() {
        val keys = BtrxTierStyle.ellipseLabelKeys(
            (1L..5L).map { BtrxTierStyle.Candidate(it, BtrxSearcherClassifier.Tier.T1_PRIORITY, true, it.toDouble(), false) },
            showSearchers = false,
        )
        assertEquals(5, keys.size)
        assertEquals(20_000_000 + 10, BtrxTierStyle.labelPriority(10, BtrxSearcherClassifier.Tier.T1_PRIORITY, BtrxSearcherClassifier.Override.NONE, false))
        assertTrue(BtrxTierStyle.hiddenFromMap(BtrxSearcherClassifier.Tier.T3_LIKELY, false))
        assertFalse(BtrxTierStyle.hiddenFromMap(BtrxSearcherClassifier.Tier.T3_LIKELY, true))
    }

    @Test fun sessionIgnoreCodecAndHealthTail() {
        val ids = (1..100).toList()
        val payload = P.encodeSessionIgnore(BtrxRc37Wire.SESS_OP_ADD, 7, 15, ids)
        assertEquals(5 + 200, payload.size)
        val frame = P.sessionIgnoreFrame(1, 1L, BtrxRc37Wire.SESS_OP_ADD, 7, 15, ids)
        assertEquals(218, frame.size)
        try {
            P.encodeSessionIgnore(BtrxRc37Wire.SESS_OP_ADD, 1, 15, (1..101).toList())
            throw AssertionError("101 ids should fail")
        } catch (_: P.PayloadException) {
        }
        val ackPayload = ByteArray(12)
        ackPayload[0] = 1; ackPayload[1] = 1; ackPayload[2] = 7; ackPayload[3] = 1
        ackPayload[4] = 2; ackPayload[5] = 0
        ackPayload[6] = 2; ackPayload[8] = 0x34; ackPayload[9] = 0x12
        ackPayload[10] = 9
        val ack = P.parseSessionIgnoreAck(ackPayload)
        assertEquals(7, ack.batchSeq)
        assertEquals(2, ack.applied)
        assertEquals(0x1234, ack.crc16)
        assertEquals(9, ack.sessGen)
        assertEquals(0xFFFF, P.sessionTableCrc(emptyList()))
        val health72 = ByteArray(72)
        health72[4] = 0x20; health72[5] = 0x01
        assertEquals(null, P.parseHealth(health72).session)
        val health78 = ByteArray(78)
        health78[4] = 0x20; health78[5] = 0x01
        health78[72] = 3; health78[74] = 4; health78[76] = 0xAA.toByte()
        val sess = P.parseHealth(health78).session
        assertNotNull(sess)
        assertEquals(3, sess!!.gen)
        assertEquals(4, sess.count)
        assertEquals(0xAA, sess.crc)
        assertTrue(P.sessionIgnoreSupported(0x0120))
        assertTrue(P.sessionIgnoreSupported(0x0121))
        assertFalse(P.sessionIgnoreSupported(0x011F))
    }

    @Test fun sessionIgnoreSyncGatesRetryAndReboot() {
        val sync = BtrxSessionIgnoreSync()
        sync.noteBuild(0x011F, 72, null)
        assertEquals(BtrxSessionIgnoreSync.PodSync.APP_ONLY, sync.podSync)
        assertEquals(null, sync.tick(1_000, 0))
        sync.noteBuild(0x0120, 78, 0x011F)
        assertEquals(BtrxSessionIgnoreSync.PodSync.PORT_MISMATCH, sync.podSync)
        sync.noteBuild(0x0120, 78, 0x0120)
        assertEquals(BtrxSessionIgnoreSync.PodSync.SUPPORTED, sync.podSync)
        val addr = BtrxSessionIgnoreSync.Addr(1, byteArrayOf(1, 2, 3, 4, 5, 6))
        sync.queueAdd(11, addr, 1_000)
        assertEquals(null, sync.tick(1_500, 0))
        val frame = sync.tick(2_100, 0)
        assertNotNull(frame)
        assertEquals(BtrxRc37Wire.SESS_OP_ADD, frame!!.op)
        val retry = sync.tick(5_200, 0)
        assertNotNull(retry)
        assertEquals(frame.batchSeq, retry!!.batchSeq)
        sync.onAck(BtrxRc37Wire.SessionIgnoreAck(1, frame.op, frame.batchSeq, 1, 1, 0, 1, 0x1111, 1), 5_300)
        assertTrue(11 in sync.heldIds())
        sync.onPodRestart()
        assertTrue(sync.heldIds().isEmpty())
        sync.noteHeard(11, 6_000)
        val again = sync.tick(7_100, 0)
        assertNotNull(again)
    }

    @Test fun lobDigestThrottleAndIncidentGate() {
        assertFalse(BtrxIncidentScope.hasIncidentMap(""))
        assertFalse(BtrxIncidentScope.hasIncidentMap("Standalone_abc"))
        assertTrue(BtrxIncidentScope.hasIncidentMap("4J0LF02"))
        assertFalse(BtrxIncidentScope.relayEnabled("4J0LF02", true, 0))
        assertTrue(BtrxIncidentScope.relayEnabled("4J0LF02", true, 1))
        assertFalse(BtrxIncidentScope.relayEnabled("Standalone_x", true, 2))
        val relay = BtrxLobRelay()
        val ray = BtrxBearingRay(37.0, -122.0, 90f, 10f, 200f, null, 1_000_000L, false, 100f)
        val source = BtrxBearingSource(
            0, 1L, "1", false, 1, 0x112233, 0, 0, 2_000_000L, 10, 10, 10, 1f, null, ray,
            srcId = 11, logicalReportsInWindow = 5,
        )
        assertTrue(relay.eligible(source, 2_000, 2_000_000L, BtrxSearcherClassifier.Tier.T1_PRIORITY, false))
        val d1 = relay.maybeDigest(10_000, 2_000_000L, listOf(source), mapOf(1L to BtrxSearcherClassifier.Tier.T1_PRIORITY), { false }, emptyList(), "D1", true, true)
        assertNotNull(d1)
        val d2 = relay.maybeDigest(12_000, 2_000_000L, listOf(source), mapOf(1L to BtrxSearcherClassifier.Tier.T1_PRIORITY), { false }, emptyList(), "D1", true, false)
        assertEquals(null, d2)
        val peer = JSONObject()
            .put("fromZoneId", "peer")
            .put("receivedTs", 20_000)
            .put("lobs", JSONArray().put(JSONObject().put("srcId", 11).put("lat", 37.0).put("lng", -122.0).put("brg", 10).put("hw", 12).put("ts", 19_000)))
        relay.ingestPeer(peer, 20_000)
        relay.expire(20_000 + 30_001)
        assertTrue(relay.remoteFor(11, 0, 50_002).isEmpty())
    }
}
