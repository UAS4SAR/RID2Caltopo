import Foundation

/// Owns searcher context, classifier, and LOB relay. Call from the BTRX queue.
public final class BtrxSearcherRuntime: @unchecked Sendable {
    public let context = CaltopoSearcherContext()
    public let classifier = BtrxSearcherClassifier()
    public let relay = BtrxLobRelay()
    public var enabled = true
    public var mapId = ""
    public var lastSrcReportMs: Int64 = 0
    public private(set) var state = BtrxSearcherUiState()
    private var fingerprintLinks: [(Int, Int)] = []
    private var remapped: [Int] = []

    public init() {}

    public func noteFingerprint(newId: Int, oldId: Int) { fingerprintLinks.append((newId, oldId)) }
    public func noteRemap(_ srcId: Int) { remapped.append(srcId) }
    public func noteGroundRssi(srcId: Int, rssi: Int) { classifier.noteGroundRssi(srcId: srcId, rssi: rssi) }
    public func noteSrcReport(nowMs: Int64) { lastSrcReportMs = nowMs }

    public func setShowSearchers(_ on: Bool) { classifier.setShowSearchers(on, manual: true) }

    public func setOverride(srcId: Int, logicalId: Int, override: BtrxSearcherClassifier.Override) {
        classifier.setOverride(srcId: srcId, logicalId: logicalId, override: override)
    }

    public func setEnabled(_ on: Bool) {
        enabled = on
        if !on {
            classifier.resetSession(keepOverrides: true)
            state = BtrxSearcherUiState(enabled: false)
        }
    }

    public func applyArtifactDelta(featuresByID: [String: Data], deleted: [String], full: Bool, nowMs: Int64) {
        context.applyDelta(featuresByID: featuresByID, deletedFeatureIDs: deleted, receivedAtMs: nowMs, full: full)
    }

    public func clearContext() { context.clear() }

    @discardableResult
    public func onPublished(snap: BtrxBearingSnapshot, nowMs: Int64, nowUs: Int64, airborne: Bool, listenScan: Bool,
                            pinpointSrcId: Int, continuity: [(Int, Int)], rotation: [(Int, Int)],
                            droneLat: Double?, droneLon: Double?, podSync: BtrxSessionIgnoreSync.PodSync,
                            rays: (Int) -> [BtrxRayFit.Obs], log: (String) -> Void) -> BtrxSearcherClassifier.State {
        if !enabled || !BtrxIncidentScope.hasIncidentMap(mapId) {
            state = BtrxSearcherUiState(enabled: false)
            return BtrxSearcherClassifier.State(enabled: false, revision: 0, byKey: [:], ignored: [], activeCount: 0,
                                                tier3Count: 0, showSearchers: true, pendingAdds: [], pendingRemoves: [], logs: [])
        }
        if let lat = snap.launchLat, let lon = snap.launchLon { context.setLaunch(lat: lat, lon: lon) }
        let ctx = context.snapshot(nowMs: nowMs)
        for track in ctx.tracks.values {
            if let last = track.last { classifier.onTrackSample(last, nowMs: nowMs) }
        }
        var fused: [Int: BtrxSearcherClassifier.Fix] = [:]
        for s in snap.sources where s.srcId != 0 {
            if let fit = relay.fuse(srcId: s.srcId, localCompany: s.companyId, localRays: rays(s.srcId), nowMs: nowMs) {
                fused[s.srcId] = BtrxSearcherClassifier.Fix(
                    tMs: nowMs, lat: fit.lat, lon: fit.lon, major2sM: fit.major2sM, minor2sM: fit.minor2sM, axisDeg: fit.axisDeg,
                    quality: BtrxSearcherClassifier.grade(major2sM: fit.major2sM, ambiguous: false, effectiveReports: s.effectiveReports, fused: true, rayFit: true),
                    origin: .fused)
            }
        }
        let sources = snap.sources.map { s in
            BtrxSearcherClassifier.SourceIn(
                key: s.key, srcId: s.srcId, logicalId: s.logicalId, label: s.uiName, rgb: Int(s.rgb),
                fingerprint: .init(companyId: s.companyId, make: s.make, modelKind: s.modelKind, model: s.model, addrType: s.addrType, devClass: s.devClass),
                estimate: s.estimate, lastRssiDbm: s.lastRssiDbm, maxRssiDbm: s.maxRssiDbm,
                lastHeardMs: BtrxSearcherClassifier.wallMs(nowWallMs: nowMs, nowMonoUs: nowUs, engineUs: s.lastHeardUs),
                firstHeardMs: BtrxSearcherClassifier.wallMs(nowWallMs: nowMs, nowMonoUs: nowUs, engineUs: s.firstHeardUs),
                effectiveReports: s.effectiveReports, launch: s.launch, ignored: s.ignored, superseded: s.superseded,
                provisional: s.provisional, muted: s.muted, ownSuspect: s.ownSuspect, ownCleared: s.ownCleared, linkState: s.linkState)
        }
        let input = BtrxSearcherClassifier.Input(
            nowMs: nowMs, sources: sources, context: ctx, fused: fused, airborne: airborne,
            droneLat: droneLat, droneLon: droneLon, focusKey: snap.focusKey, pinpointSrcId: pinpointSrcId,
            listenScan: listenScan, peerOwnSrcIds: relay.peerOwnSrcIds(nowMs: nowMs),
            fingerprintLinks: fingerprintLinks, continuity: continuity, rotationLinks: rotation,
            remapped: remapped, enabled: enabled)
        fingerprintLinks.removeAll(); remapped.removeAll()
        let result = classifier.evaluate(input)
        result.logs.forEach(log)
        state = BtrxSearcherUiState(enabled: enabled, revision: result.revision, byKey: result.byKey, ignored: result.ignored,
                                    activeCount: result.activeCount, tier3Count: result.tier3Count, showSearchers: result.showSearchers,
                                    podSync: podSync, pendingAdds: result.pendingAdds, pendingRemoves: result.pendingRemoves)
        return result
    }

    public func btrxActive(layerRunning: Bool, airborne: Bool, listenScan: Bool, nowMs: Int64) -> Bool {
        layerRunning && lastSrcReportMs != 0 && nowMs - lastSrcReportMs <= 10_000 && airborne && listenScan
    }
}

public struct BtrxSearcherUiState: Equatable, Sendable {
    public var enabled: Bool = true
    public var revision: Int64 = 0
    public var byKey: [UInt64: BtrxSearcherClassifier.SourceView] = [:]
    public var ignored: [BtrxSearcherClassifier.IgnoredGhost] = []
    public var activeCount: Int = 0
    public var tier3Count: Int = 0
    public var showSearchers: Bool = true
    public var podSync: BtrxSessionIgnoreSync.PodSync = .appOnly
    public var pendingAdds: [Int] = []
    public var pendingRemoves: [Int] = []
    public init(enabled: Bool = true, revision: Int64 = 0, byKey: [UInt64: BtrxSearcherClassifier.SourceView] = [:],
                ignored: [BtrxSearcherClassifier.IgnoredGhost] = [], activeCount: Int = 0, tier3Count: Int = 0,
                showSearchers: Bool = true, podSync: BtrxSessionIgnoreSync.PodSync = .appOnly,
                pendingAdds: [Int] = [], pendingRemoves: [Int] = []) {
        self.enabled = enabled; self.revision = revision; self.byKey = byKey; self.ignored = ignored
        self.activeCount = activeCount; self.tier3Count = tier3Count; self.showSearchers = showSearchers
        self.podSync = podSync; self.pendingAdds = pendingAdds; self.pendingRemoves = pendingRemoves
    }
}
