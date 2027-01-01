package org.ncssar.rid2caltopo.btrx

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

/**
 * Client-side multi-drone LOB relay. Digests are built and consumed on the BTRX worker.
 * Cross-drone identity is src_id. No MAC addresses leave the tablet.
 */
class BtrxLobRelay {
    data class Lob(
        val srcId: Int,
        val lat: Double,
        val lng: Double,
        val brg: Double,
        val hw: Double,
        val ts: Long,
        val rssi: Int? = null,
        val rng: Int? = null,
        val co: Int? = null,
        val cls: Int? = null,
        val tier: Int? = null,
    )

    data class RemoteLob(
        val fromZoneId: String,
        val lob: Lob,
        val receivedTs: Long,
        val drone: String?,
    )

    data class FusedFix(
        val srcId: Int,
        val lat: Double,
        val lon: Double,
        val major2sM: Double,
        val minor2sM: Double,
        val axisDeg: Double,
        val peers: Int,
        val origin: BtrxSearcherClassifier.Origin,
    )

    data class Digest(
        val sourceEpoch: String,
        val seq: Int,
        val sampleTs: Long,
        val drone: String?,
        val lobs: List<Lob>,
        val ownSrcIds: List<Int>,
    )

    private val remote = LinkedHashMap<Pair<String, Int>, RemoteLob>()
    private val lastSent = HashMap<Int, Lob>()
    private var lastDigestMs = 0L
    private var seq = 0
    private var lastOwn: List<Int> = emptyList()
    private var ownUpdatedMs = 0L
    private val peerOwn = HashMap<String, Pair<Long, Set<Int>>>()
    var sourceEpoch: String = java.util.UUID.randomUUID().toString()
        private set

    fun reset() {
        remote.clear(); lastSent.clear(); lastDigestMs = 0; seq = 0
        lastOwn = emptyList(); ownUpdatedMs = 0; peerOwn.clear()
        sourceEpoch = java.util.UUID.randomUUID().toString()
    }

    fun eligible(src: BtrxBearingSource, nowMs: Long, nowUs: Long, tier: BtrxSearcherClassifier.Tier?, excluded: Boolean): Boolean {
        if (excluded) return false
        if (tier == BtrxSearcherClassifier.Tier.T3_LIKELY) return false
        val ray = src.latestRay ?: return false
        if (ray.ambiguous) return false
        val ageMs = (nowUs - ray.tUs) / 1000L
        if (ageMs > 5_000L) return false
        if (ray.halfWidthDeg > 25f) return false
        if (src.reportsInWindow < 3 && src.logicalReportsInWindow < 3) return false
        return src.srcId != 0
    }

    fun maybeDigest(
        nowMs: Long,
        nowUs: Long,
        sources: List<BtrxBearingSource>,
        tiers: Map<Long, BtrxSearcherClassifier.Tier>,
        excluded: (BtrxBearingSource) -> Boolean,
        ownSrcIds: List<Int>,
        drone: String?,
        relayEnabled: Boolean,
        forceFull: Boolean,
    ): Digest? {
        if (!relayEnabled) return null
        if (!forceFull && lastDigestMs != 0L && nowMs - lastDigestMs < DIGEST_GAP_MS) return null
        val lobs = ArrayList<Lob>()
        for (s in sources) {
            val tier = tiers[s.key]
            if (!eligible(s, nowMs, nowUs, tier, excluded(s))) continue
            val ray = s.latestRay!!
            val lob = Lob(
                srcId = s.srcId,
                lat = ray.apexLat,
                lng = ray.apexLon,
                brg = ((ray.centreTrueDeg % 360f) + 360f) % 360f.toDouble(),
                hw = ray.halfWidthDeg.toDouble(),
                ts = BtrxSearcherClassifier.wallMs(nowMs, nowUs, ray.tUs),
                rssi = s.lastRssiDbm,
                rng = ray.rangeM?.toInt()?.coerceIn(1, 5000),
                co = s.companyId.takeIf { it != 0 },
                cls = s.devClass,
                tier = when (tier) {
                    BtrxSearcherClassifier.Tier.T1_PRIORITY -> 1
                    BtrxSearcherClassifier.Tier.T2_POSSIBLE -> 2
                    else -> null
                },
            )
            val prev = lastSent[s.srcId]
            val due = forceFull || prev == null ||
                BtrxSearcherGeo.headingDeltaDeg(prev.brg, lob.brg) >= 5.0 ||
                BtrxSearcherGeo.metersBetween(prev.lat, prev.lng, lob.lat, lob.lng) >= 15.0 ||
                nowMs - lastDigestMs >= 15_000L
            if (due) lobs += lob
        }
        val ordered = lobs.sortedWith(compareBy<Lob> { it.tier ?: 9 }.thenBy { it.hw }).take(MAX_LOBS)
        val own = ownSrcIds.distinct().take(16)
        val ownChanged = own != lastOwn || nowMs - ownUpdatedMs >= 30_000L
        if (ordered.isEmpty() && !ownChanged && !forceFull) return null
        seq += 1
        lastDigestMs = nowMs
        for (lob in ordered) lastSent[lob.srcId] = lob
        if (ownChanged) {
            lastOwn = own
            ownUpdatedMs = nowMs
        }
        return Digest(sourceEpoch, seq, nowMs, drone, ordered, own)
    }

    fun encode(digest: Digest, mapId: String, zoneId: String): JSONObject {
        val jo = JSONObject()
        jo.put("type", "btrx_lob_digest")
        jo.put("v", 1)
        jo.put("mapId", mapId)
        jo.put("zoneId", zoneId)
        jo.put("guid", zoneId)
        jo.put("sourceEpoch", digest.sourceEpoch)
        jo.put("seq", digest.seq)
        jo.put("sampleTs", digest.sampleTs)
        digest.drone?.let { jo.put("drone", it) }
        val arr = JSONArray()
        for (lob in digest.lobs) {
            val o = JSONObject()
            o.put("srcId", lob.srcId)
            o.put("lat", round6(lob.lat))
            o.put("lng", round6(lob.lng))
            o.put("brg", round1(lob.brg))
            o.put("hw", lob.hw)
            o.put("ts", lob.ts)
            lob.rssi?.let { o.put("rssi", it) }
            lob.rng?.let { o.put("rng", it) }
            lob.co?.let { o.put("co", it) }
            lob.cls?.let { o.put("cls", it) }
            lob.tier?.let { o.put("tier", it) }
            arr.put(o)
        }
        jo.put("lobs", arr)
        if (digest.ownSrcIds.isNotEmpty()) jo.put("ownSrcIds", JSONArray(digest.ownSrcIds))
        return jo
    }

    fun ingestPeer(payload: JSONObject, nowMs: Long) {
        val from = payload.optString("fromZoneId", "")
        if (from.isEmpty()) return
        expire(nowMs)
        val peers = remote.keys.map { it.first }.toSet()
        if (from !in peers && peers.size >= MAX_PEERS) return
        val lobs = payload.optJSONArray("lobs") ?: JSONArray()
        var n = remote.keys.count { it.first == from }
        for (i in 0 until lobs.length()) {
            val o = lobs.optJSONObject(i) ?: continue
            val lob = parseLob(o) ?: continue
            if (n >= MAX_LOBS_PER_PEER && Pair(from, lob.srcId) !in remote) continue
            remote[from to lob.srcId] = RemoteLob(from, lob, payload.optLong("receivedTs", nowMs), payload.optString("drone").ifEmpty { null })
            n++
        }
        val own = payload.optJSONArray("ownSrcIds")
        if (own != null) {
            val ids = HashSet<Int>()
            for (i in 0 until own.length()) ids += own.optInt(i)
            peerOwn[from] = nowMs to ids
        }
    }

    fun dropPeer(fromZoneId: String) {
        remote.keys.filter { it.first == fromZoneId }.toList().forEach { remote.remove(it) }
        peerOwn.remove(fromZoneId)
    }

    fun expire(nowMs: Long) {
        remote.entries.removeAll { nowMs - it.value.receivedTs > LOB_TTL_MS }
        peerOwn.entries.removeAll { nowMs - it.value.first > 90_000L }
    }

    fun peerOwnSrcIds(nowMs: Long): Set<Int> {
        expire(nowMs)
        return peerOwn.values.flatMap { it.second }.toSet()
    }

    fun remoteFor(srcId: Int, localCompany: Int, nowMs: Long): List<RemoteLob> {
        expire(nowMs)
        return remote.values.filter { r ->
            r.lob.srcId == srcId && (localCompany == 0 || r.lob.co == null || r.lob.co == 0 || r.lob.co == localCompany)
        }
    }

    fun fuse(
        srcId: Int,
        localCompany: Int,
        localRays: List<BtrxRc35.RayObs>,
        nowMs: Long,
    ): FusedFix? {
        val remotes = remoteFor(srcId, localCompany, nowMs)
        if (remotes.isEmpty() || localRays.isEmpty()) return null
        val rays = ArrayList(localRays.takeLast(8))
        for (r in remotes) {
            rays += BtrxRc35.RayObs(r.lob.lat, r.lob.lng, r.lob.brg, r.lob.ts, sigmaDeg = max(r.lob.hw, 10.0))
        }
        if (!crossingOk(localRays, remotes)) return null
        val ell = fusedEllipse(srcId, rays, nowMs) ?: return null
        if (behindAny(ell.lat, ell.lon, rays)) return null
        for (ray in rays) {
            if (BtrxSearcherGeo.metersBetween(ell.lat, ell.lon, ray.lat, ray.lon) > 3_000) return null
        }
        return FusedFix(srcId, ell.lat, ell.lon, ell.majorM, ell.minorM, ell.axisDeg, remotes.size, BtrxSearcherClassifier.Origin.FUSED)
    }

    fun peerFixes(nowMs: Long): List<FusedFix> {
        expire(nowMs)
        val bySrc = remote.values.groupBy { it.lob.srcId }
        val out = ArrayList<FusedFix>()
        for ((srcId, rows) in bySrc) {
            val peers = rows.map { it.fromZoneId }.toSet()
            if (peers.size < 2) continue
            val rays = rows.map { BtrxRc35.RayObs(it.lob.lat, it.lob.lng, it.lob.brg, it.lob.ts, sigmaDeg = max(it.lob.hw, 10.0)) }
            val ell = fusedEllipse(srcId, rays, nowMs) ?: continue
            out += FusedFix(srcId, ell.lat, ell.lon, ell.majorM, ell.minorM, ell.axisDeg, peers.size, BtrxSearcherClassifier.Origin.PEER)
            if (out.size >= 8) break
        }
        return out
    }

    private fun fusedEllipse(srcId: Int, rays: List<BtrxRc35.RayObs>, nowMs: Long): BtrxRc35.SearchEllipse? {
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxSearcher && org.ncssar.rid2caltopo.core.R2cNative.available) {
            val fit = org.ncssar.rid2caltopo.core.R2cNative.fuseWinner(srcId, rays, nowMs) ?: return null
            return BtrxRc35.SearchEllipse(
                lat = fit.lat, lon = fit.lon, majorM = fit.majorM, minorM = fit.minorM, axisDeg = fit.axisDeg,
                rgb = 0, lines = emptyList(), provisional = true, faint = false,
            )
        }
        return BtrxRc35.provisionalEllipse(rays, nowMs, focused = true, rgb = 0, lines = emptyList())
    }

    companion object {
        const val DIGEST_GAP_MS = 5_000L
        const val LOB_TTL_MS = 30_000L
        const val MAX_LOBS = 12
        const val MAX_PEERS = 8
        const val MAX_LOBS_PER_PEER = 24

        fun parseLob(o: JSONObject): Lob? {
            val srcId = o.optInt("srcId", 0)
            if (srcId !in 1..65535) return null
            val lat = o.optDouble("lat", Double.NaN)
            val lng = o.optDouble("lng", Double.NaN)
            val brg = o.optDouble("brg", Double.NaN)
            val hw = o.optDouble("hw", Double.NaN)
            val ts = o.optLong("ts", 0L)
            if (!lat.isFinite() || !lng.isFinite() || lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
            if (!brg.isFinite() || brg < 0.0 || brg >= 360.0) return null
            if (!hw.isFinite() || hw <= 0.0 || hw > 90.0) return null
            if (ts <= 0L) return null
            return Lob(srcId, lat, lng, brg, hw, ts,
                rssi = o.optInt("rssi").takeIf { o.has("rssi") },
                rng = o.optInt("rng").takeIf { o.has("rng") },
                co = o.optInt("co").takeIf { o.has("co") },
                cls = o.optInt("cls").takeIf { o.has("cls") },
                tier = o.optInt("tier").takeIf { o.has("tier") && o.optInt("tier") in 1..2 },
            )
        }

        private fun round6(v: Double) = Math.round(v * 1_000_000.0) / 1_000_000.0
        private fun round1(v: Double) = Math.round(v * 10.0) / 10.0

        private fun crossingOk(local: List<BtrxRc35.RayObs>, remotes: List<RemoteLob>): Boolean {
            for (a in local) for (r in remotes) {
                val spread = BtrxSearcherGeo.headingDeltaDeg(a.bearingDeg, r.lob.brg)
                val base = BtrxSearcherGeo.metersBetween(a.lat, a.lon, r.lob.lat, r.lob.lng)
                if (spread >= 20.0 && base >= 50.0) return true
            }
            return false
        }

        private fun behindAny(lat: Double, lon: Double, rays: List<BtrxRc35.RayObs>): Boolean {
            for (r in rays) {
                val h = BtrxSearcherGeo.headingDeg(r.lat, r.lon, lat, lon)
                if (BtrxSearcherGeo.headingDeltaDeg(h, r.bearingDeg) > 90.0) return true
            }
            return false
        }
    }
}
