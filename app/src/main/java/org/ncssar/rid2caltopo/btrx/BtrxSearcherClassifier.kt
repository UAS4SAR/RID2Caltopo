package org.ncssar.rid2caltopo.btrx

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 3-tier searcher classifier. Pure logic: [nowMs] is a parameter and there is no I/O.
 * Evaluated once per published bearing snapshot on the BTRX worker.
 */
class BtrxSearcherClassifier {
    enum class Tier { T1_PRIORITY, T2_POSSIBLE, T3_LIKELY }
    enum class Override { NONE, SUBJECT, TEAM }
    enum class Reason {
        LIVE_TRACK, LOCKSTEP, ICP, LAUNCH, SWEEP, STALE_TRACK, ASSIGNMENT,
        CORRIDOR, CLUSTER, CARRYOVER, VO, PEER_OWN,
    }
    enum class Quality { GOOD, FAIR, POOR }
    enum class Origin { LOCAL, FUSED, PEER }

    data class Fix(
        val tMs: Long,
        val lat: Double,
        val lon: Double,
        val major2sM: Double,
        val minor2sM: Double,
        val axisDeg: Double,
        val quality: Quality,
        val origin: Origin,
    )

    data class TrackHit(
        val trackId: String,
        val tMs: Long,
        val trackLat: Double,
        val trackLon: Double,
        val fixLat: Double,
        val fixLon: Double,
    )

    data class Fingerprint(
        val companyId: Int,
        val make: Int,
        val modelKind: Int,
        val model: Int,
        val addrType: Int,
        val devClass: Int,
        val matchInfo: BtrxRc476.MatchInfo? = null,
    )

    data class SourceIn(
        val key: Long,
        val srcId: Int,
        val logicalId: Int,
        val label: String,
        val rgb: Int,
        val fingerprint: Fingerprint,
        val estimate: BtrxBearingEstimate?,
        val lastRssiDbm: Int?,
        val maxRssiDbm: Int?,
        val lastHeardMs: Long,
        val firstHeardMs: Long,
        val effectiveReports: Float,
        val launch: Boolean,
        val ignored: Boolean,
        val superseded: Boolean,
        val provisional: Boolean,
        val muted: Boolean,
        val ownSuspect: Boolean,
        val ownCleared: Boolean,
        val linkState: Int,
        val rayFit: Fix? = null,
    )

    data class Input(
        val nowMs: Long,
        val sources: List<SourceIn>,
        val context: CaltopoSearcherContext.Snapshot,
        val fused: Map<Int, Fix> = emptyMap(),
        val airborne: Boolean = false,
        val droneLat: Double? = null,
        val droneLon: Double? = null,
        val droneAglM: Double? = null,
        val focusKey: Long = 0L,
        val pinpointSrcId: Int = 0,
        val listenScan: Boolean = true,
        val peerOwnSrcIds: Set<Int> = emptySet(),
        val fingerprintLinks: List<Pair<Int, Int>> = emptyList(),
        val continuity: List<Pair<Int, Int>> = emptyList(),
        val rotationLinks: List<Pair<Int, Int>> = emptyList(),
        val remapped: List<Int> = emptyList(),
        val enabled: Boolean = true,
    )

    data class SourceView(
        val key: Long,
        val srcId: Int,
        val logicalId: Int,
        val tier: Tier,
        val reasons: Set<Reason>,
        val override: Override,
        val matchedLabel: String?,
        val podIgnored: Boolean,
    )

    data class IgnoredGhost(
        val srcId: Int,
        val logicalId: Int,
        val label: String,
        val lat: Double,
        val lon: Double,
        val expiresMs: Long,
    )

    data class State(
        val enabled: Boolean,
        val revision: Long,
        val byKey: Map<Long, SourceView>,
        val ignored: List<IgnoredGhost>,
        val activeCount: Int,
        val tier3Count: Int,
        val showSearchers: Boolean,
        val pendingAdds: List<Int>,
        val pendingRemoves: List<Int>,
        val logs: List<String>,
    )

    private class SourceState(
        var key: Long,
        var srcId: Int,
        var logicalId: Int,
        var label: String,
        var rgb: Int,
        var fingerprint: Fingerprint,
        val fixes: ArrayDeque<Fix> = ArrayDeque(),
        var tier: Tier = Tier.T1_PRIORITY,
        var candidateTier: Tier = Tier.T1_PRIORITY,
        var candidateSinceMs: Long = 0L,
        var reasons: MutableSet<Reason> = mutableSetOf(),
        var matchedTrackId: String? = null,
        var matchedZoneId: String? = null,
        val trackHits: MutableMap<String, ArrayDeque<TrackHit>> = mutableMapOf(),
        var override: Override = Override.NONE,
        var lastSeenMs: Long = 0L,
        var lastRssiDbm: Int? = null,
        var lastFix: Fix? = null,
        var podIgnored: Boolean = false,
        var ignoreExpiresMs: Long = 0L,
        var icpSinceMs: Long = 0L,
        var tentativeCarry: Boolean = false,
        var predecessorSrcId: Int = 0,
    )

    private data class Tombstone(
        val srcId: Int,
        val logicalId: Int,
        val fingerprint: Fingerprint,
        val tier: Tier,
        val override: Override,
        val reasons: Set<Reason>,
        val matchedTrackId: String?,
        val matchedZoneId: String?,
        val trackHits: Map<String, List<TrackHit>>,
        val fixes: List<Fix>,
        val lastFix: Fix?,
        val lastSeenMs: Long,
        val label: String,
        val rgb: Int,
    )

    private val byKey = LinkedHashMap<Long, SourceState>()
    private val bySrc = HashMap<Int, SourceState>()
    private val tombstones = ArrayList<Tombstone>()
    private val overridesByLogical = HashMap<Int, Override>()
    private val overridesBySrc = HashMap<Int, Override>()
    private val groundLoud = HashMap<Int, Int>()
    private var revision = 0L
    private var sweepUntilMs = 0L
    private var wasAirborne = false
    private var lastClusterMs = 0L
    private var clusterMembers = HashSet<Long>()
    private var clusterSince = HashMap<String, Long>()
    private var showSearchers = true
    private var showSearchersManual: Boolean? = null
    private var lastShowCollapse = false

    fun noteGroundRssi(srcId: Int, rssi: Int) {
        if (srcId == 0) return
        val prev = groundLoud[srcId]
        if (prev == null || rssi > prev) {
            if (groundLoud.size >= 128 && prev == null) {
                val oldest = groundLoud.keys.first()
                groundLoud.remove(oldest)
            }
            groundLoud[srcId] = rssi
        }
    }

    fun setOverride(srcId: Int, logicalId: Int, override: Override) {
        if (logicalId != 0) overridesByLogical[logicalId] = override
        if (srcId != 0) overridesBySrc[srcId] = override
        val st = bySrc[srcId] ?: byKey.values.firstOrNull { it.logicalId == logicalId && logicalId != 0 }
        if (st != null) st.override = override
    }

    fun setShowSearchers(on: Boolean, manual: Boolean) {
        if (manual) showSearchersManual = on
        showSearchers = on
    }

    fun showSearchers(): Boolean = showSearchers

    fun resetSession(keepOverrides: Boolean = true) {
        byKey.clear(); bySrc.clear(); tombstones.clear(); groundLoud.clear()
        clusterMembers.clear(); clusterSince.clear()
        sweepUntilMs = 0; wasAirborne = false; revision++
        if (!keepOverrides) {
            overridesByLogical.clear(); overridesBySrc.clear()
        }
        showSearchersManual = null
        showSearchers = true
    }

    fun onTrackSample(sample: CaltopoSearcherContext.TrackSample, nowMs: Long) {
        for (st in bySrc.values) matchTrack(st, sample, nowMs)
    }

    fun evaluate(input: Input): State {
        val logs = ArrayList<String>()
        val adds = ArrayList<Int>()
        val removes = ArrayList<Int>()
        if (!input.enabled) {
            return State(false, revision, emptyMap(), emptyList(), 0, 0, true, emptyList(), emptyList(), emptyList())
        }
        if (!input.listenScan) {
            return publish(input, adds, removes, logs)
        }
        noteAirborne(input)
        expireTombstones(input.nowMs)
        applyRemaps(input, removes)
        applyCarryover(input, adds, logs)
        val liveKeys = HashSet<Long>()
        for (src in input.sources) {
            if (excluded(src)) continue
            liveKeys += src.key
            val st = bind(src, input.nowMs)
            appendFix(st, src, input)
            classify(st, src, input, adds, removes, logs)
        }
        detectClusters(input)
        for (src in input.sources) {
            if (excluded(src) || src.key !in liveKeys) continue
            val st = byKey[src.key] ?: continue
            if (Reason.CLUSTER in st.reasons || clusterMembers.contains(src.key)) {
                if (st.tier == Tier.T1_PRIORITY && st.override == Override.NONE && src.key !in focusHold(input, src)) {
                    applyCandidate(st, Tier.T2_POSSIBLE, setOf(Reason.CLUSTER), input.nowMs, logs)
                }
            }
        }
        retireMissing(input, liveKeys)
        updateShowSearchers(input.nowMs)
        revision++
        return publish(input, adds, removes, logs)
    }

    fun sweepNow(input: Input): State {
        sweepUntilMs = input.nowMs + SWEEP_WINDOW_S * 1000L
        return evaluate(input)
    }

    private fun excluded(src: SourceIn): Boolean {
        if (src.ignored || src.superseded || src.provisional || src.srcId == 0) return true
        if (src.muted) return true
        if (src.ownSuspect && !src.ownCleared) return true
        return false
    }

    private fun bind(src: SourceIn, nowMs: Long): SourceState {
        val existing = byKey[src.key] ?: bySrc[src.srcId]
        val st = existing ?: SourceState(src.key, src.srcId, src.logicalId, src.label, src.rgb, src.fingerprint)
        st.key = src.key
        st.srcId = src.srcId
        st.logicalId = src.logicalId
        st.label = src.label
        st.rgb = src.rgb
        st.fingerprint = src.fingerprint
        st.lastSeenMs = nowMs
        st.lastRssiDbm = src.lastRssiDbm
        st.override = overridesByLogical[src.logicalId] ?: overridesBySrc[src.srcId] ?: st.override
        byKey[src.key] = st
        bySrc[src.srcId] = st
        return st
    }

    private fun appendFix(st: SourceState, src: SourceIn, input: Input) {
        if (input.nowMs - src.lastHeardMs > 5_000L) return
        val last = st.fixes.lastOrNull()
        if (last != null && input.nowMs - last.tMs < 1_000L) return
        val fix = selectFix(src, input) ?: return
        st.fixes.addLast(fix)
        st.lastFix = fix
        while (st.fixes.isNotEmpty() && input.nowMs - st.fixes.first().tMs > 60_000L) st.fixes.removeFirst()
        while (st.fixes.size > 60) st.fixes.removeFirst()
    }

    fun selectFix(src: SourceIn, input: Input): Fix? {
        val local = localFix(src, input.nowMs)
        val fused = input.fused[src.srcId]
        if (fused != null && (local == null || fused.major2sM <= local.major2sM)) return fused
        return local
    }

    private fun localFix(src: SourceIn, nowMs: Long): Fix? {
        val est = src.estimate
        if (est != null) {
            val major = 2.0 * est.axisMajor1sM
            val minor = 2.0 * est.axisMinor1sM
            return Fix(nowMs, est.lat, est.lon, major, minor, est.axisMajorDeg.toDouble(),
                grade(major, est.ambiguous, src.effectiveReports, fused = false, rayFit = false), Origin.LOCAL)
        }
        return src.rayFit
    }

    companion object {
        const val SWEEP_WINDOW_S = 90
        const val CLUSTER_RADIUS_M = 35.0
        const val CLUSTER_MIN = 3
        const val TOMBSTONE_MS = 20 * 60_000L
        const val HIT_KEEP = 6
        const val HIT_TTL_MS = 180_000L

        fun grade(major2sM: Double, ambiguous: Boolean, effectiveReports: Float, fused: Boolean, rayFit: Boolean): Quality {
            if (ambiguous) return Quality.POOR
            if (major2sM <= 40 && (effectiveReports >= 30f || fused)) return Quality.GOOD
            if (major2sM <= 80 && (effectiveReports >= 10f || fused || rayFit)) return Quality.FAIR
            return Quality.POOR
        }

        fun wallMs(nowWallMs: Long, nowMonoUs: Long, engineUs: Long): Long =
            nowWallMs - (nowMonoUs - engineUs) / 1000L
    }

    private fun matchTrack(st: SourceState, sample: CaltopoSearcherContext.TrackSample, nowMs: Long) {
        val fix = alignedFix(st, sample.updatedTs) ?: return
        val d = BtrxSearcherGeo.metersBetween(fix.lat, fix.lon, sample.lat, sample.lon)
        val hitR = CaltopoSearcherContext.TRACK_BASE_M + min(fix.minor2sM, 40.0)
        val hits = st.trackHits.getOrPut(sample.trackId) { ArrayDeque() }
        if (d <= hitR) {
            hits.addLast(TrackHit(sample.trackId, sample.updatedTs, sample.lat, sample.lon, fix.lat, fix.lon))
            while (hits.size > HIT_KEEP) hits.removeFirst()
        } else if (st.matchedTrackId == sample.trackId && d > 2 * hitR) {
            hits.clear()
            st.matchedTrackId = null
        }
        pruneHits(st, nowMs)
    }

    private fun alignedFix(st: SourceState, t: Long): Fix? {
        if (st.fixes.isEmpty()) return null
        val nearest = st.fixes.minBy { abs(it.tMs - t) }
        if (abs(nearest.tMs - t) <= 5_000L) return nearest
        val before = st.fixes.lastOrNull { it.tMs <= t }
        val after = st.fixes.firstOrNull { it.tMs >= t }
        if (before == null || after == null) return null
        if (after.tMs - before.tMs > 10_000L) return null
        val span = (after.tMs - before.tMs).coerceAtLeast(1L)
        val u = (t - before.tMs).toDouble() / span
        return Fix(
            t,
            before.lat + (after.lat - before.lat) * u,
            before.lon + (after.lon - before.lon) * u,
            before.major2sM + (after.major2sM - before.major2sM) * u,
            before.minor2sM + (after.minor2sM - before.minor2sM) * u,
            before.axisDeg,
            if (before.quality == Quality.POOR || after.quality == Quality.POOR) Quality.POOR else before.quality,
            before.origin,
        )
    }

    private fun pruneHits(st: SourceState, nowMs: Long) {
        for (hits in st.trackHits.values) {
            while (hits.isNotEmpty() && nowMs - hits.first().tMs > HIT_TTL_MS) hits.removeFirst()
        }
    }

    private fun classify(
        st: SourceState,
        src: SourceIn,
        input: Input,
        adds: MutableList<Int>,
        removes: MutableList<Int>,
        logs: MutableList<String>,
    ) {
        pruneHits(st, input.nowMs)
        val prev = st.tier
        val (want, reasons) = rule(st, src, input)
        applyCandidate(st, want, reasons, input.nowMs, logs)
        if (st.podIgnored && st.override != Override.SUBJECT && input.nowMs < st.ignoreExpiresMs) {
            st.tier = Tier.T3_LIKELY
        }
        if (st.tier != prev) {
            logs += "BBTIER src=${st.srcId} tier=${tierNum(st.tier)} reason=${st.reasons.firstOrNull()?.name ?: "NONE"}"
        }
        val wantIgnore = st.tier == Tier.T3_LIKELY && st.override != Override.SUBJECT &&
            src.srcId != input.pinpointSrcId && src.key != input.focusKey
        if (wantIgnore && !st.podIgnored) adds += st.srcId
        if ((!wantIgnore || st.override == Override.SUBJECT) && st.podIgnored) removes += st.srcId
        if (src.key == input.focusKey && st.podIgnored) removes += st.srcId
    }

    private fun rule(st: SourceState, src: SourceIn, input: Input): Pair<Tier, Set<Reason>> {
        if (st.override == Override.SUBJECT) return Tier.T1_PRIORITY to setOf(Reason.VO)
        if (st.override == Override.TEAM) return Tier.T3_LIKELY to setOf(Reason.VO)
        if (src.key == input.focusKey || (input.pinpointSrcId != 0 && src.srcId == input.pinpointSrcId)) {
            return Tier.T1_PRIORITY to st.reasons
        }
        val fix = st.lastFix
        val live = liveTrackMatch(st, input)
        if (live != null && fix != null && fix.quality != Quality.POOR) {
            st.matchedTrackId = live.first
            return Tier.T3_LIKELY to setOf(live.second)
        }
        if (fix != null && fix.quality != Quality.POOR) {
            val zone = zoneHit(fix, input.context, tight = true)
            if (zone != null && fix.major2sM <= zone.radiusM) {
                if (st.icpSinceMs == 0L) st.icpSinceMs = input.nowMs
                if (input.nowMs - st.icpSinceMs >= 5_000L) {
                    st.matchedZoneId = zone.id
                    return Tier.T3_LIKELY to setOf(Reason.ICP)
                }
            } else st.icpSinceMs = 0L
        } else st.icpSinceMs = 0L
        val sweep = sweepMatch(st, src, input)
        if (sweep != null) return Tier.T3_LIKELY to setOf(sweep)
        if (src.launch && input.airborne) return Tier.T3_LIKELY to setOf(Reason.LAUNCH)
        if (src.srcId in input.peerOwnSrcIds) return Tier.T3_LIKELY to setOf(Reason.PEER_OWN)
        if (st.reasons.contains(Reason.CARRYOVER) && st.tier == Tier.T3_LIKELY) {
            return Tier.T3_LIKELY to setOf(Reason.CARRYOVER)
        }
        val t2 = tier2(st, src, input)
        if (t2.isNotEmpty()) return Tier.T2_POSSIBLE to t2
        if (fix == null && (src.launch || src.srcId in input.peerOwnSrcIds)) {
            return Tier.T3_LIKELY to setOf(if (src.launch) Reason.LAUNCH else Reason.PEER_OWN)
        }
        return Tier.T1_PRIORITY to emptySet()
    }

    private fun liveTrackMatch(st: SourceState, input: Input): Pair<String, Reason>? {
        for ((trackId, hits) in st.trackHits) {
            if (hits.size < 2) continue
            val first = hits.first()
            val last = hits.last()
            if (last.tMs - first.tMs < 15_000L) continue
            if (input.nowMs - last.tMs > 60_000L) continue
            val trackDisp = BtrxSearcherGeo.metersBetween(first.trackLat, first.trackLon, last.trackLat, last.trackLon)
            val fixDisp = BtrxSearcherGeo.metersBetween(first.fixLat, first.fixLon, last.fixLat, last.fixLon)
            val minor = st.lastFix?.minor2sM ?: 20.0
            if (trackDisp < 15.0 && fixDisp <= max(20.0, minor)) return trackId to Reason.LIVE_TRACK
            if (trackDisp >= 15.0) {
                val lo = 0.5 * trackDisp - 15.0
                val hi = 1.5 * trackDisp + 15.0
                if (fixDisp in lo..hi) {
                    val h1 = BtrxSearcherGeo.headingDeg(first.trackLat, first.trackLon, last.trackLat, last.trackLon)
                    val h2 = BtrxSearcherGeo.headingDeg(first.fixLat, first.fixLon, last.fixLat, last.fixLon)
                    if (BtrxSearcherGeo.headingDeltaDeg(h1, h2) <= 45.0) return trackId to Reason.LOCKSTEP
                }
            }
        }
        return null
    }

    private fun zoneHit(fix: Fix, ctx: CaltopoSearcherContext.Snapshot, tight: Boolean): CaltopoSearcherContext.IcpZone? {
        for (z in ctx.icpZones) {
            val d = BtrxSearcherGeo.metersBetween(fix.lat, fix.lon, z.lat, z.lon)
            val r = if (tight) z.radiusM else 2 * z.radiusM
            if (d <= r) return z
        }
        return null
    }

    private fun sweepMatch(st: SourceState, src: SourceIn, input: Input): Reason? {
        val inWindow = input.nowMs <= sweepUntilMs && sweepUntilMs != 0L
        if (!inWindow && !(src.launch && input.airborne)) return null
        if (src.launch) return Reason.LAUNCH
        val loud = groundLoud[src.srcId]
        val launch = input.context.launchLat to input.context.launchLon
        if (loud != null && loud >= -70 && launch.first != null && launch.second != null &&
            input.droneLat != null && input.droneLon != null &&
            BtrxSearcherGeo.metersBetween(input.droneLat, input.droneLon, launch.first!!, launch.second!!) <= CaltopoSearcherContext.LAUNCH_RADIUS_M
        ) return Reason.SWEEP
        val fix = st.lastFix
        if (fix != null && fix.quality != Quality.POOR) {
            val z = zoneHit(fix, input.context, tight = true)
            if (z != null) return if (z.kind == CaltopoSearcherContext.ZoneKind.LAUNCH) Reason.LAUNCH else Reason.SWEEP
        }
        if (inWindow && input.context.launchLat == null && input.droneLat != null && fix != null &&
            BtrxSearcherGeo.metersBetween(fix.lat, fix.lon, input.droneLat, input.droneLon!!) <= CaltopoSearcherContext.LAUNCH_RADIUS_M
        ) return Reason.SWEEP
        return null
    }

    private fun tier2(st: SourceState, src: SourceIn, input: Input): Set<Reason> {
        val reasons = LinkedHashSet<Reason>()
        val fix = st.lastFix
        val now = input.nowMs
        for ((id, track) in input.context.tracks) {
            val last = track.last ?: continue
            val ageS = (now - last.updatedTs) / 1000.0
            if (ageS > CaltopoSearcherContext.TRACK_STALE_MAX_AGE_S) continue
            val radius = input.context.coneRadiusM(track, now)
            val hits = st.trackHits[id]
            if (ageS <= CaltopoSearcherContext.TRACK_LIVE_MAX_AGE_S) {
                if (hits != null && hits.isNotEmpty()) reasons += Reason.LIVE_TRACK
                else if (fix != null && BtrxSearcherGeo.metersBetween(fix.lat, fix.lon, last.lat, last.lon) <= radius) {
                    reasons += Reason.LIVE_TRACK
                }
            } else if (fix != null && BtrxSearcherGeo.metersBetween(fix.lat, fix.lon, last.lat, last.lon) <= radius) {
                reasons += Reason.STALE_TRACK
            }
        }
        if (fix != null) {
            val near = zoneHit(fix, input.context, tight = false)
            if (near != null) reasons += Reason.ICP
            for (a in input.context.assignments) {
                if (!a.bbox.padded(5.0, fix.lat).contains(fix.lat, fix.lon)) continue
                val inside = when {
                    a.polygon != null -> BtrxSearcherGeo.pointInPolygon(fix.lat, fix.lon, a.polygon)
                    a.line != null -> BtrxSearcherGeo.distanceToPolylineM(fix.lat, fix.lon, a.line) <= CaltopoSearcherContext.ASSIGNMENT_LINE_HALF_WIDTH_M
                    else -> false
                }
                if (inside) reasons += Reason.ASSIGNMENT
            }
            for (c in input.context.corridors) {
                if (!c.bbox.contains(fix.lat, fix.lon)) continue
                if (BtrxSearcherGeo.distanceToPolylineM(fix.lat, fix.lon, c.points) <= c.halfWidthM) reasons += Reason.CORRIDOR
            }
        }
        if (src.key in clusterMembers) reasons += Reason.CLUSTER
        if (Reason.CARRYOVER in st.reasons && st.tier == Tier.T2_POSSIBLE) reasons += Reason.CARRYOVER
        return reasons
    }

    private fun applyCandidate(st: SourceState, want: Tier, reasons: Set<Reason>, nowMs: Long, logs: MutableList<String>) {
        if (want == st.tier) {
            st.reasons = reasons.toMutableSet()
            st.candidateTier = want
            st.candidateSinceMs = nowMs
            return
        }
        if (st.candidateTier != want) {
            st.candidateTier = want
            st.candidateSinceMs = nowMs
        }
        val held = nowMs - st.candidateSinceMs
        val ok = when {
            st.tier == Tier.T2_POSSIBLE && want == Tier.T1_PRIORITY -> held >= 10_000L
            st.tier == Tier.T1_PRIORITY && want == Tier.T2_POSSIBLE -> held >= 3_000L
            else -> true
        }
        if (ok) {
            st.tier = want
            st.reasons = reasons.toMutableSet()
        }
    }

    private fun detectClusters(input: Input) {
        if (input.nowMs - lastClusterMs < 2_000L) return
        lastClusterMs = input.nowMs
        data class Node(val key: Long, val logical: Int, val phone: Boolean, val fix: Fix)
        val nodes = ArrayList<Node>()
        for (src in input.sources) {
            if (excluded(src)) continue
            val st = byKey[src.key] ?: continue
            val fix = st.lastFix ?: continue
            if (fix.quality == Quality.POOR) continue
            if (input.nowMs - src.lastHeardMs > 30_000L) continue
            val phone = src.fingerprint.devClass == 1
            nodes += Node(src.key, src.logicalId, phone, fix)
        }
        val parent = IntArray(nodes.size) { it }
        fun find(i: Int): Int {
            var x = i
            while (parent[x] != x) x = parent[x]
            return x
        }
        for (i in nodes.indices) for (j in i + 1 until nodes.size) {
            val a = nodes[i].fix
            val b = nodes[j].fix
            val d = BtrxSearcherGeo.metersBetween(a.lat, a.lon, b.lat, b.lon)
            if (d <= CLUSTER_RADIUS_M && d <= a.major2sM + b.major2sM) {
                val pa = find(i); val pb = find(j)
                if (pa != pb) parent[pb] = pa
            }
        }
        val groups = HashMap<Int, MutableList<Node>>()
        for (i in nodes.indices) groups.getOrPut(find(i)) { mutableListOf() }.add(nodes[i])
        val next = HashSet<Long>()
        for (g in groups.values) {
            val logicals = g.map { it.logical }.filter { it != 0 }.toSet()
            val phones = g.count { it.phone }
            if (logicals.size >= CLUSTER_MIN && phones >= 2) {
                val id = logicals.sorted().joinToString(",")
                val since = clusterSince.getOrPut(id) { input.nowMs }
                if (input.nowMs - since >= 10_000L) next += g.map { it.key }
            }
        }
        clusterSince.keys.retainAll(groups.values.map { g -> g.map { it.logical }.filter { it != 0 }.toSet().sorted().joinToString(",") }.toSet())
        clusterMembers = next
    }

    private fun noteAirborne(input: Input) {
        if (input.airborne && !wasAirborne) sweepUntilMs = input.nowMs + SWEEP_WINDOW_S * 1000L
        wasAirborne = input.airborne
    }

    private fun applyCarryover(input: Input, adds: MutableList<Int>, logs: MutableList<String>) {
        val links = ArrayList<Pair<Int, Int>>()
        links += input.fingerprintLinks
        links += input.continuity
        for (src in input.sources) {
            if (src.logicalId == 0) continue
            val predSrc = bySrc.values.firstOrNull { it.logicalId == src.logicalId && it.srcId != src.srcId }?.srcId
                ?: tombstones.firstOrNull { it.logicalId == src.logicalId && it.srcId != src.srcId }?.srcId
            if (predSrc != null) links += src.srcId to predSrc
        }
        links += input.rotationLinks
        val used = HashSet<Int>()
        for ((newId, oldId) in links) {
            if (newId == 0 || oldId == 0 || newId == oldId || newId in used) continue
            val neu = input.sources.firstOrNull { it.srcId == newId } ?: continue
            if (carry(neu, oldId, input, adds, logs, tentative = neu.linkState == BtrxIdentText.LINK_TENTATIVE)) used += newId
        }
        for (src in input.sources) {
            if (src.srcId in used || src.srcId in bySrc) continue
            if (src.fingerprint.addrType != 2 && src.fingerprint.addrType != 3) continue
            val matches = tombstones.filter { tombstoneFits(it, src) }
            if (matches.size == 1) carry(src, matches[0].srcId, input, adds, logs, tentative = false)
        }
    }

    private fun tombstoneFits(t: Tombstone, src: SourceIn): Boolean {
        if (t.fingerprint.companyId != src.fingerprint.companyId) return false
        if (t.fingerprint.modelKind != src.fingerprint.modelKind) return false
        if (t.fingerprint.model != src.fingerprint.model) return false
        if (t.fingerprint.devClass != src.fingerprint.devClass) return false
        if (BtrxRc476.conflicts(t.fingerprint.matchInfo, src.fingerprint.matchInfo)) return false
        val fix = src.estimate?.let { BtrxSearcherGeo.LatLon(it.lat, it.lon) } ?: return false
        val last = t.lastFix ?: return false
        return BtrxSearcherGeo.metersBetween(fix.lat, fix.lon, last.lat, last.lon) <= 60.0
    }

    private fun carry(neu: SourceIn, oldId: Int, input: Input, adds: MutableList<Int>, logs: MutableList<String>, tentative: Boolean): Boolean {
        val old = bySrc[oldId]
        val tomb = tombstones.firstOrNull { it.srcId == oldId }
        if (old == null && tomb == null) return false
        val st = bind(neu, input.nowMs)
        val tier = old?.tier ?: tomb!!.tier
        val override = old?.override ?: tomb!!.override
        st.tier = if (override == Override.SUBJECT) Tier.T1_PRIORITY else tier
        st.override = override
        st.reasons = ((old?.reasons ?: tomb!!.reasons) + Reason.CARRYOVER).toMutableSet()
        st.matchedTrackId = old?.matchedTrackId ?: tomb?.matchedTrackId
        st.matchedZoneId = old?.matchedZoneId ?: tomb?.matchedZoneId
        st.tentativeCarry = tentative
        st.predecessorSrcId = oldId
        if (old != null) {
            st.fixes.clear(); st.fixes.addAll(old.fixes)
            st.trackHits.clear(); st.trackHits.putAll(old.trackHits)
            st.lastFix = old.lastFix
        } else if (tomb != null) {
            st.fixes.clear(); st.fixes.addAll(tomb.fixes)
            st.lastFix = tomb.lastFix
        }
        if (override != Override.NONE) {
            if (neu.logicalId != 0) overridesByLogical[neu.logicalId] = override
            overridesBySrc[neu.srcId] = override
        }
        logs += "BBTIER src=${neu.srcId} tier=${tierNum(st.tier)} reason=CARRYOVER"
        if (st.tier == Tier.T3_LIKELY && override != Override.SUBJECT && !tentative) adds += neu.srcId
        return true
    }

    private fun applyRemaps(input: Input, removes: MutableList<Int>) {
        for (id in input.remapped) {
            val st = bySrc.remove(id) ?: continue
            byKey.remove(st.key)
            if (st.podIgnored) removes += id
        }
    }

    private fun retireMissing(input: Input, liveKeys: Set<Long>) {
        val gone = byKey.filterKeys { it !in liveKeys }.values.toList()
        for (st in gone) {
            if (st.tier != Tier.T1_PRIORITY || st.override != Override.NONE) {
                tombstones += Tombstone(
                    st.srcId, st.logicalId, st.fingerprint, st.tier, st.override, st.reasons.toSet(),
                    st.matchedTrackId, st.matchedZoneId, st.trackHits.mapValues { it.value.toList() },
                    st.fixes.toList(), st.lastFix, st.lastSeenMs, st.label, st.rgb,
                )
            }
            byKey.remove(st.key)
        }
    }

    private fun expireTombstones(nowMs: Long) {
        tombstones.removeAll { nowMs - it.lastSeenMs > TOMBSTONE_MS }
    }

    private fun updateShowSearchers(nowMs: Long) {
        val active = byKey.values.count { nowMs - it.lastSeenMs <= 60_000L } +
            bySrc.values.count { it.podIgnored && it.key !in byKey }
        showSearchersManual?.let { showSearchers = it; return }
        if (active > 6) {
            showSearchers = false
            lastShowCollapse = true
        } else if (active <= 4) {
            showSearchers = true
            lastShowCollapse = false
        } else if (!lastShowCollapse) {
            showSearchers = true
        }
    }

    private fun focusHold(input: Input, src: SourceIn) =
        if (src.key == input.focusKey) setOf(src.key) else emptySet()

    private fun publish(input: Input, adds: List<Int>, removes: List<Int>, logs: List<String>): State {
        val views = LinkedHashMap<Long, SourceView>()
        for (st in byKey.values) {
            val label = matchedLabel(st, input.context)
            views[st.key] = SourceView(st.key, st.srcId, st.logicalId, st.tier, st.reasons.toSet(), st.override, label, st.podIgnored)
        }
        val ghosts = ArrayList<IgnoredGhost>()
        for (st in bySrc.values) {
            if (!st.podIgnored) continue
            if (st.key in byKey) continue
            val fix = st.lastFix ?: continue
            ghosts += IgnoredGhost(st.srcId, st.logicalId, st.label, fix.lat, fix.lon, st.ignoreExpiresMs)
        }
        val active = views.size + ghosts.size
        val t3 = views.values.count { it.tier == Tier.T3_LIKELY } + ghosts.size
        return State(true, revision, views, ghosts, active, t3, showSearchers, adds.distinct(), removes.distinct(), logs)
    }

    private fun matchedLabel(st: SourceState, ctx: CaltopoSearcherContext.Snapshot): String? {
        st.matchedTrackId?.let { id -> ctx.tracks[id]?.title?.let { return it } }
        st.matchedZoneId?.let { id -> ctx.icpZones.firstOrNull { it.id == id }?.label?.let { return it } }
        return null
    }

    fun markPodIgnored(srcId: Int, expiresMs: Long) {
        bySrc[srcId]?.let { it.podIgnored = true; it.ignoreExpiresMs = expiresMs }
    }

    fun markPodCleared(srcId: Int) {
        bySrc[srcId]?.let { it.podIgnored = false; it.ignoreExpiresMs = 0L }
    }

    fun reasonText(view: SourceView): String = when {
        view.override == Override.SUBJECT -> "Marked subject"
        view.override == Override.TEAM -> "Marked team"
        Reason.LIVE_TRACK in view.reasons || Reason.LOCKSTEP in view.reasons ->
            view.matchedLabel?.let { "Near $it" } ?: "Near team track"
        Reason.ICP in view.reasons -> "At ICP"
        Reason.LAUNCH in view.reasons || Reason.SWEEP in view.reasons -> "At launch"
        Reason.CLUSTER in view.reasons -> "Team cluster"
        Reason.STALE_TRACK in view.reasons -> "Near stale track"
        Reason.ASSIGNMENT in view.reasons -> "In assignment"
        Reason.CORRIDOR in view.reasons -> "On corridor"
        Reason.CARRYOVER in view.reasons -> "Carried"
        Reason.PEER_OWN in view.reasons -> "Peer aircraft"
        else -> ""
    }

    private fun tierNum(t: Tier) = when (t) {
        Tier.T1_PRIORITY -> 1
        Tier.T2_POSSIBLE -> 2
        Tier.T3_LIKELY -> 3
    }
}
