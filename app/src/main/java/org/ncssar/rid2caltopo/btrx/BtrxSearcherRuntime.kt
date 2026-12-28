package org.ncssar.rid2caltopo.btrx

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.ncssar.rid2caltopo.data.CaltopoMap

/**
 * Owns searcher context, classifier, and LOB relay on the BTRX worker.
 * UI reads [state]. CalTopo ingest extracts fields on the ingest thread and posts here.
 */
class BtrxSearcherRuntime(
    private val post: (() -> Unit) -> Unit,
    private val log: (String) -> Unit,
) {
    val context = CaltopoSearcherContext()
    val classifier = BtrxSearcherClassifier()
    val relay = BtrxLobRelay()

    private val _state = MutableStateFlow(BtrxSearcherUiState())
    val state: StateFlow<BtrxSearcherUiState> = _state.asStateFlow()

    @Volatile var enabled: Boolean = true
    @Volatile var lastSrcReportMs: Long = 0L
    private var started = false
    private var lastMapId = ""
    private var fullBurstAt = 0L
    private val fingerprintLinks = ArrayList<Pair<Int, Int>>()
    private val remapped = ArrayList<Int>()
    private var lastPublished: BtrxBearingSnapshot? = null

    private val artifactListener = CaltopoMap.ArtifactListener { feature, source, receivedAtMsec ->
        val copy = try { JSONObject(feature.toString()) } catch (_: Exception) { return@ArtifactListener }
        post {
            context.ingest(copy, source, receivedAtMsec)
            if (source == "full") fullBurstAt = receivedAtMsec
        }
    }
    private val mapListener = CaltopoMap.MapStatusListener { status, _, _ ->
        post {
            if (status == CaltopoMap.MapStatusListener.mapStatus.down) context.clear()
            val id = CaltopoMap.GetMapId() ?: ""
            if (id != lastMapId) {
                lastMapId = id
                context.setMapId(id)
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        lastMapId = CaltopoMap.GetMapId() ?: ""
        context.setMapId(lastMapId)
        context.setDroneFolderId(CaltopoMap.GetFolderId())
        CaltopoMap.AddArtifactListener(artifactListener, true)
        CaltopoMap.AddMapStatusListener(mapListener)
    }

    fun stop() {
        if (!started) return
        started = false
        CaltopoMap.RemoveArtifactListener(artifactListener)
        CaltopoMap.RemoveMapStatusListener(mapListener)
        context.clear()
        classifier.resetSession(keepOverrides = false)
        relay.reset()
        _state.value = BtrxSearcherUiState()
    }

    fun noteFingerprint(newId: Int, oldId: Int) { fingerprintLinks += newId to oldId }
    fun noteRemap(srcId: Int) { remapped += srcId }
    fun noteGroundRssi(srcId: Int, rssi: Int) { classifier.noteGroundRssi(srcId, rssi) }
    fun noteSrcReport(nowMs: Long) { lastSrcReportMs = nowMs }

    fun setFilteringEnabled(on: Boolean) {
        enabled = on
        if (!on) {
            classifier.resetSession(keepOverrides = true)
            _state.value = BtrxSearcherUiState(enabled = false)
        }
    }

    fun setOverride(srcId: Int, logicalId: Int, override: BtrxSearcherClassifier.Override) {
        classifier.setOverride(srcId, logicalId, override)
    }

    fun setShowSearchers(on: Boolean) { classifier.setShowSearchers(on, manual = true) }

    fun onPublished(
        snap: BtrxBearingSnapshot,
        nowMs: Long,
        nowUs: Long,
        airborne: Boolean,
        listenScan: Boolean,
        pinpointSrcId: Int,
        continuity: List<Pair<Int, Int>>,
        rotation: List<Pair<Int, Int>>,
        droneLat: Double?,
        droneLon: Double?,
        podSync: BtrxSessionIgnoreSync.PodSync,
        mapping: (Int) -> BtrxSignalBook.Addr?,
    ): BtrxSearcherClassifier.State {
        lastPublished = snap
        val mapId = CaltopoMap.GetMapId()
        if (!enabled || !BtrxIncidentScope.hasIncidentMap(mapId)) {
            _state.value = BtrxSearcherUiState(enabled = false)
            return BtrxSearcherClassifier.State(
                enabled = false, revision = 0, byKey = emptyMap(), ignored = emptyList(),
                activeCount = 0, tier3Count = 0, showSearchers = true,
                pendingAdds = emptyList(), pendingRemoves = emptyList(), logs = emptyList(),
            )
        }
        if (fullBurstAt != 0L && nowMs - fullBurstAt >= 1_000L) {
            fullBurstAt = 0L
            val feats = CaltopoMap.GetArtifactFeatureSnapshot()
            context.reconcile(feats, nowMs)
        }
        val launchLat = snap.launchLat
        val launchLon = snap.launchLon
        if (launchLat != null && launchLon != null) context.setLaunch(launchLat, launchLon)
        val ctx = context.snapshot(nowMs)
        for (track in ctx.tracks.values) {
            track.last?.let { classifier.onTrackSample(it, nowMs) }
        }
        val fused = HashMap<Int, BtrxSearcherClassifier.Fix>()
        for (s in snap.sources) {
            if (s.srcId == 0) continue
            val fit = relay.fuse(s.srcId, s.companyId, BtrxRc35.EllipseBook.rays(s.srcId), nowMs) ?: continue
            fused[s.srcId] = BtrxSearcherClassifier.Fix(
                nowMs, fit.lat, fit.lon, fit.major2sM, fit.minor2sM, fit.axisDeg,
                BtrxSearcherClassifier.grade(fit.major2sM, false, s.effectiveReports, fused = true, rayFit = true),
                BtrxSearcherClassifier.Origin.FUSED,
            )
        }
        val sources = snap.sources.map { s ->
            BtrxSearcherClassifier.SourceIn(
                key = s.key, srcId = s.srcId, logicalId = s.logicalId, label = s.uiName, rgb = s.rgb,
                fingerprint = BtrxSearcherClassifier.Fingerprint(s.companyId, s.make, s.modelKind, s.model, s.addrType, s.devClass),
                estimate = s.estimate, lastRssiDbm = s.lastRssiDbm, maxRssiDbm = s.maxRssiDbm,
                lastHeardMs = BtrxSearcherClassifier.wallMs(nowMs, nowUs, s.lastHeardUs),
                firstHeardMs = BtrxSearcherClassifier.wallMs(nowMs, nowUs, s.firstHeardUs),
                effectiveReports = s.effectiveReports, launch = s.launch, ignored = s.ignored,
                superseded = s.superseded, provisional = s.provisional, muted = s.muted,
                ownSuspect = s.ownSuspect, ownCleared = s.ownCleared, linkState = s.linkState,
            )
        }
        val input = BtrxSearcherClassifier.Input(
            nowMs = nowMs, sources = sources, context = ctx, fused = fused, airborne = airborne,
            droneLat = droneLat, droneLon = droneLon, focusKey = snap.focusKey, pinpointSrcId = pinpointSrcId,
            listenScan = listenScan, peerOwnSrcIds = relay.peerOwnSrcIds(nowMs),
            fingerprintLinks = fingerprintLinks.toList(), continuity = continuity, rotationLinks = rotation,
            remapped = remapped.toList(), enabled = enabled,
        )
        fingerprintLinks.clear(); remapped.clear()
        val result = classifier.evaluate(input)
        result.logs.forEach(log)
        _state.value = BtrxSearcherUiState(
            enabled = enabled,
            revision = result.revision,
            byKey = result.byKey,
            ignored = result.ignored,
            activeCount = result.activeCount,
            tier3Count = result.tier3Count,
            showSearchers = result.showSearchers,
            podSync = podSync,
            pendingAdds = result.pendingAdds,
            pendingRemoves = result.pendingRemoves,
        )
        return result
    }

    fun btrxActive(layerRunning: Boolean, airborne: Boolean, listenScan: Boolean, nowMs: Long): Boolean =
        layerRunning && lastSrcReportMs != 0L && nowMs - lastSrcReportMs <= 10_000L && airborne && listenScan
}

data class BtrxSearcherUiState(
    val enabled: Boolean = true,
    val revision: Long = 0,
    val byKey: Map<Long, BtrxSearcherClassifier.SourceView> = emptyMap(),
    val ignored: List<BtrxSearcherClassifier.IgnoredGhost> = emptyList(),
    val activeCount: Int = 0,
    val tier3Count: Int = 0,
    val showSearchers: Boolean = true,
    val podSync: BtrxSessionIgnoreSync.PodSync = BtrxSessionIgnoreSync.PodSync.APP_ONLY,
    val pendingAdds: List<Int> = emptyList(),
    val pendingRemoves: List<Int> = emptyList(),
)
