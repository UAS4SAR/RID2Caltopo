import Foundation

/// 3-tier searcher classifier. Pure logic: `nowMs` is a parameter and there is no I/O.
public final class BtrxSearcherClassifier {
    public enum Tier: Int, Sendable { case t1Priority = 1, t2Possible = 2, t3Likely = 3 }
    public enum Override: Sendable, Equatable { case none, subject, team }
    public enum Reason: String, Sendable, Equatable {
        case liveTrack, lockstep, icp, launch, sweep, staleTrack, assignment
        case corridor, cluster, carryover, vo, peerOwn
    }
    public enum Quality: Sendable { case good, fair, poor }
    public enum Origin: Sendable { case local, fused, peer }

    public struct Fix: Equatable, Sendable {
        public var tMs: Int64
        public var lat: Double
        public var lon: Double
        public var major2sM: Double
        public var minor2sM: Double
        public var axisDeg: Double
        public var quality: Quality
        public var origin: Origin
        public init(tMs: Int64, lat: Double, lon: Double, major2sM: Double, minor2sM: Double, axisDeg: Double, quality: Quality, origin: Origin) {
            self.tMs = tMs; self.lat = lat; self.lon = lon; self.major2sM = major2sM; self.minor2sM = minor2sM
            self.axisDeg = axisDeg; self.quality = quality; self.origin = origin
        }
    }

    public struct TrackHit: Equatable, Sendable {
        public var trackId: String
        public var tMs: Int64
        public var trackLat: Double
        public var trackLon: Double
        public var fixLat: Double
        public var fixLon: Double
    }

    public struct Fingerprint: Equatable, Sendable {
        public var companyId: Int
        public var make: Int
        public var modelKind: Int
        public var model: Int
        public var addrType: Int
        public var devClass: Int
        public var matchInfo: BtrxRc476.MatchInfo?
        public init(companyId: Int, make: Int, modelKind: Int, model: Int, addrType: Int, devClass: Int, matchInfo: BtrxRc476.MatchInfo? = nil) {
            self.companyId = companyId; self.make = make; self.modelKind = modelKind; self.model = model
            self.addrType = addrType; self.devClass = devClass; self.matchInfo = matchInfo
        }
    }

    public struct SourceIn: Sendable {
        public var key: UInt64
        public var srcId: Int
        public var logicalId: Int
        public var label: String
        public var rgb: Int
        public var fingerprint: Fingerprint
        public var estimate: BtrxBearingEstimate?
        public var lastRssiDbm: Int?
        public var maxRssiDbm: Int?
        public var lastHeardMs: Int64
        public var firstHeardMs: Int64
        public var effectiveReports: Float
        public var launch: Bool
        public var ignored: Bool
        public var superseded: Bool
        public var provisional: Bool
        public var muted: Bool
        public var ownSuspect: Bool
        public var ownCleared: Bool
        public var linkState: Int
        public var rayFit: Fix?
        public init(key: UInt64, srcId: Int, logicalId: Int, label: String, rgb: Int, fingerprint: Fingerprint,
                    estimate: BtrxBearingEstimate?, lastRssiDbm: Int?, maxRssiDbm: Int?, lastHeardMs: Int64, firstHeardMs: Int64,
                    effectiveReports: Float, launch: Bool, ignored: Bool, superseded: Bool, provisional: Bool, muted: Bool,
                    ownSuspect: Bool, ownCleared: Bool, linkState: Int, rayFit: Fix? = nil) {
            self.key = key; self.srcId = srcId; self.logicalId = logicalId; self.label = label; self.rgb = rgb
            self.fingerprint = fingerprint; self.estimate = estimate; self.lastRssiDbm = lastRssiDbm; self.maxRssiDbm = maxRssiDbm
            self.lastHeardMs = lastHeardMs; self.firstHeardMs = firstHeardMs; self.effectiveReports = effectiveReports
            self.launch = launch; self.ignored = ignored; self.superseded = superseded; self.provisional = provisional
            self.muted = muted; self.ownSuspect = ownSuspect; self.ownCleared = ownCleared; self.linkState = linkState; self.rayFit = rayFit
        }
    }

    public struct Input: Sendable {
        public var nowMs: Int64
        public var sources: [SourceIn]
        public var context: CaltopoSearcherContext.Snapshot
        public var fused: [Int: Fix]
        public var airborne: Bool
        public var droneLat: Double?
        public var droneLon: Double?
        public var droneAglM: Double?
        public var focusKey: UInt64
        public var pinpointSrcId: Int
        public var listenScan: Bool
        public var peerOwnSrcIds: Set<Int>
        public var fingerprintLinks: [(Int, Int)]
        public var continuity: [(Int, Int)]
        public var rotationLinks: [(Int, Int)]
        public var remapped: [Int]
        public var enabled: Bool
        public init(nowMs: Int64, sources: [SourceIn], context: CaltopoSearcherContext.Snapshot, fused: [Int: Fix] = [:],
                    airborne: Bool = false, droneLat: Double? = nil, droneLon: Double? = nil, droneAglM: Double? = nil,
                    focusKey: UInt64 = 0, pinpointSrcId: Int = 0, listenScan: Bool = true, peerOwnSrcIds: Set<Int> = [],
                    fingerprintLinks: [(Int, Int)] = [], continuity: [(Int, Int)] = [], rotationLinks: [(Int, Int)] = [],
                    remapped: [Int] = [], enabled: Bool = true) {
            self.nowMs = nowMs; self.sources = sources; self.context = context; self.fused = fused; self.airborne = airborne
            self.droneLat = droneLat; self.droneLon = droneLon; self.droneAglM = droneAglM; self.focusKey = focusKey
            self.pinpointSrcId = pinpointSrcId; self.listenScan = listenScan; self.peerOwnSrcIds = peerOwnSrcIds
            self.fingerprintLinks = fingerprintLinks; self.continuity = continuity; self.rotationLinks = rotationLinks
            self.remapped = remapped; self.enabled = enabled
        }
    }

    public struct SourceView: Equatable, Sendable {
        public var key: UInt64
        public var srcId: Int
        public var logicalId: Int
        public var tier: Tier
        public var reasons: Set<Reason>
        public var override: Override
        public var matchedLabel: String?
        public var podIgnored: Bool
    }

    public struct IgnoredGhost: Equatable, Sendable {
        public var srcId: Int
        public var logicalId: Int
        public var label: String
        public var lat: Double
        public var lon: Double
        public var expiresMs: Int64
    }

    public struct State: Equatable, Sendable {
        public var enabled: Bool
        public var revision: Int64
        public var byKey: [UInt64: SourceView]
        public var ignored: [IgnoredGhost]
        public var activeCount: Int
        public var tier3Count: Int
        public var showSearchers: Bool
        public var pendingAdds: [Int]
        public var pendingRemoves: [Int]
        public var logs: [String]
    }

    public static let sweepWindowS = 90
    public static let clusterRadiusM = 35.0
    public static let clusterMin = 3
    public static let tombstoneMs: Int64 = 20 * 60_000
    public static let hitKeep = 6
    public static let hitTtlMs: Int64 = 180_000

    private final class SourceState {
        var key: UInt64
        var srcId: Int
        var logicalId: Int
        var label: String
        var rgb: Int
        var fingerprint: Fingerprint
        var fixes: [Fix] = []
        var tier: Tier = .t1Priority
        var candidateTier: Tier = .t1Priority
        var candidateSinceMs: Int64 = 0
        var reasons: Set<Reason> = []
        var matchedTrackId: String?
        var matchedZoneId: String?
        var trackHits: [String: [TrackHit]] = [:]
        var override: Override = .none
        var lastSeenMs: Int64 = 0
        var lastRssiDbm: Int?
        var lastFix: Fix?
        var podIgnored = false
        var ignoreExpiresMs: Int64 = 0
        var icpSinceMs: Int64 = 0
        var tentativeCarry = false
        var predecessorSrcId = 0
        init(key: UInt64, srcId: Int, logicalId: Int, label: String, rgb: Int, fingerprint: Fingerprint) {
            self.key = key; self.srcId = srcId; self.logicalId = logicalId; self.label = label; self.rgb = rgb; self.fingerprint = fingerprint
        }
    }

    private struct Tombstone {
        var srcId: Int
        var logicalId: Int
        var fingerprint: Fingerprint
        var tier: Tier
        var override: Override
        var reasons: Set<Reason>
        var matchedTrackId: String?
        var matchedZoneId: String?
        var lastFix: Fix?
        var lastSeenMs: Int64
        var fixes: [Fix]
        var label: String
    }

    private var byKey: [UInt64: SourceState] = [:]
    private var bySrc: [Int: SourceState] = [:]
    private var tombstones: [Tombstone] = []
    private var overridesByLogical: [Int: Override] = [:]
    private var overridesBySrc: [Int: Override] = [:]
    private var groundLoud: [Int: Int] = [:]
    private var revision: Int64 = 0
    private var sweepUntilMs: Int64 = 0
    private var wasAirborne = false
    private var lastClusterMs: Int64 = 0
    private var clusterMembers = Set<UInt64>()
    private var clusterSince: [String: Int64] = [:]
    private var showSearchers = true
    private var showSearchersManual: Bool?
    private var lastShowCollapse = false

    public init() {}

    public func noteGroundRssi(srcId: Int, rssi: Int) {
        guard srcId != 0 else { return }
        if let prev = groundLoud[srcId] {
            if rssi > prev { groundLoud[srcId] = rssi }
        } else {
            if groundLoud.count >= 128, let oldest = groundLoud.keys.first { groundLoud.removeValue(forKey: oldest) }
            groundLoud[srcId] = rssi
        }
    }

    public func setOverride(srcId: Int, logicalId: Int, override: Override) {
        if logicalId != 0 { overridesByLogical[logicalId] = override }
        if srcId != 0 { overridesBySrc[srcId] = override }
        let st = bySrc[srcId] ?? byKey.values.first { $0.logicalId == logicalId && logicalId != 0 }
        st?.override = override
    }

    public func setShowSearchers(_ on: Bool, manual: Bool) {
        if manual { showSearchersManual = on }
        showSearchers = on
    }

    public func resetSession(keepOverrides: Bool = true) {
        byKey.removeAll(); bySrc.removeAll(); tombstones.removeAll(); groundLoud.removeAll()
        clusterMembers.removeAll(); clusterSince.removeAll()
        sweepUntilMs = 0; wasAirborne = false; revision += 1
        if !keepOverrides { overridesByLogical.removeAll(); overridesBySrc.removeAll() }
        showSearchersManual = nil
        showSearchers = true
    }

    public func onTrackSample(_ sample: CaltopoSearcherContext.TrackSample, nowMs: Int64) {
        for st in bySrc.values { matchTrack(st, sample, nowMs) }
    }

    public func evaluate(_ input: Input) -> State {
        var logs: [String] = []
        var adds: [Int] = []
        var removes: [Int] = []
        if !input.enabled {
            return State(enabled: false, revision: revision, byKey: [:], ignored: [], activeCount: 0, tier3Count: 0,
                         showSearchers: true, pendingAdds: [], pendingRemoves: [], logs: [])
        }
        if !input.listenScan { return publish(input, adds, removes, logs) }
        noteAirborne(input)
        tombstones.removeAll { input.nowMs - $0.lastSeenMs > Self.tombstoneMs }
        applyRemaps(input, &removes)
        applyCarryover(input, &adds, &logs)
        var live = Set<UInt64>()
        for src in input.sources {
            if excluded(src) { continue }
            live.insert(src.key)
            let st = bind(src, input.nowMs)
            appendFix(st, src, input)
            classify(st, src, input, &adds, &removes, &logs)
        }
        detectClusters(input)
        for src in input.sources where !excluded(src) {
            guard let st = byKey[src.key] else { continue }
            if clusterMembers.contains(src.key), st.tier == .t1Priority, st.override == .none, src.key != input.focusKey {
                applyCandidate(st, .t2Possible, [.cluster], input.nowMs, &logs)
            }
        }
        retireMissing(input, live)
        updateShowSearchers(input.nowMs)
        revision += 1
        return publish(input, adds, removes, logs)
    }

    public func sweepNow(_ input: Input) -> State {
        sweepUntilMs = input.nowMs + Int64(Self.sweepWindowS) * 1000
        return evaluate(input)
    }

    public static func grade(major2sM: Double, ambiguous: Bool, effectiveReports: Float, fused: Bool, rayFit: Bool) -> Quality {
        if ambiguous { return .poor }
        if major2sM <= 40 && (effectiveReports >= 30 || fused) { return .good }
        if major2sM <= 80 && (effectiveReports >= 10 || fused || rayFit) { return .fair }
        return .poor
    }

    public static func wallMs(nowWallMs: Int64, nowMonoUs: Int64, engineUs: Int64) -> Int64 {
        nowWallMs - (nowMonoUs - engineUs) / 1000
    }

    public func markPodIgnored(srcId: Int, expiresMs: Int64) {
        bySrc[srcId]?.podIgnored = true
        bySrc[srcId]?.ignoreExpiresMs = expiresMs
    }

    public func markPodCleared(srcId: Int) {
        bySrc[srcId]?.podIgnored = false
        bySrc[srcId]?.ignoreExpiresMs = 0
    }

    public func reasonText(_ view: SourceView) -> String {
        if view.override == .subject { return "Marked subject" }
        if view.override == .team { return "Marked team" }
        if view.reasons.contains(.liveTrack) || view.reasons.contains(.lockstep) {
            return view.matchedLabel.map { "Near \($0)" } ?? "Near team track"
        }
        if view.reasons.contains(.icp) { return "At ICP" }
        if view.reasons.contains(.launch) || view.reasons.contains(.sweep) { return "At launch" }
        if view.reasons.contains(.cluster) { return "Team cluster" }
        if view.reasons.contains(.staleTrack) { return "Near stale track" }
        if view.reasons.contains(.assignment) { return "In assignment" }
        if view.reasons.contains(.corridor) { return "On corridor" }
        if view.reasons.contains(.carryover) { return "Carried" }
        if view.reasons.contains(.peerOwn) { return "Peer aircraft" }
        return ""
    }

    private func excluded(_ src: SourceIn) -> Bool {
        if src.ignored || src.superseded || src.provisional || src.srcId == 0 { return true }
        if src.muted { return true }
        if src.ownSuspect && !src.ownCleared { return true }
        return false
    }

    private func bind(_ src: SourceIn, _ nowMs: Int64) -> SourceState {
        let st = byKey[src.key] ?? bySrc[src.srcId] ?? SourceState(key: src.key, srcId: src.srcId, logicalId: src.logicalId, label: src.label, rgb: src.rgb, fingerprint: src.fingerprint)
        st.key = src.key; st.srcId = src.srcId; st.logicalId = src.logicalId; st.label = src.label; st.rgb = src.rgb
        st.fingerprint = src.fingerprint; st.lastSeenMs = nowMs; st.lastRssiDbm = src.lastRssiDbm
        st.override = overridesByLogical[src.logicalId] ?? overridesBySrc[src.srcId] ?? st.override
        byKey[src.key] = st
        bySrc[src.srcId] = st
        return st
    }

    private func appendFix(_ st: SourceState, _ src: SourceIn, _ input: Input) {
        if input.nowMs - src.lastHeardMs > 5_000 { return }
        if let last = st.fixes.last, input.nowMs - last.tMs < 1_000 { return }
        guard let fix = selectFix(src, input) else { return }
        st.fixes.append(fix)
        st.lastFix = fix
        st.fixes.removeAll { input.nowMs - $0.tMs > 60_000 }
        if st.fixes.count > 60 { st.fixes.removeFirst(st.fixes.count - 60) }
    }

    private func selectFix(_ src: SourceIn, _ input: Input) -> Fix? {
        let local = localFix(src, input.nowMs)
        if let fused = input.fused[src.srcId], local == nil || fused.major2sM <= local!.major2sM { return fused }
        return local
    }

    private func localFix(_ src: SourceIn, _ nowMs: Int64) -> Fix? {
        if let est = src.estimate {
            let major = 2.0 * Double(est.axisMajor1sM)
            let minor = 2.0 * Double(est.axisMinor1sM)
            return Fix(tMs: nowMs, lat: est.lat, lon: est.lon, major2sM: major, minor2sM: minor, axisDeg: Double(est.axisMajorDeg),
                       quality: Self.grade(major2sM: major, ambiguous: est.ambiguous, effectiveReports: src.effectiveReports, fused: false, rayFit: false),
                       origin: .local)
        }
        return src.rayFit
    }

    private func matchTrack(_ st: SourceState, _ sample: CaltopoSearcherContext.TrackSample, _ nowMs: Int64) {
        guard let fix = alignedFix(st, sample.updatedTs) else { return }
        let d = BtrxSearcherGeo.metersBetween(fix.lat, fix.lon, sample.lat, sample.lon)
        let hitR = CaltopoSearcherContext.trackBaseM + min(fix.minor2sM, 40)
        var hits = st.trackHits[sample.trackId] ?? []
        if d <= hitR {
            hits.append(TrackHit(trackId: sample.trackId, tMs: sample.updatedTs, trackLat: sample.lat, trackLon: sample.lon, fixLat: fix.lat, fixLon: fix.lon))
            if hits.count > Self.hitKeep { hits.removeFirst(hits.count - Self.hitKeep) }
        } else if st.matchedTrackId == sample.trackId && d > 2 * hitR {
            hits.removeAll()
            st.matchedTrackId = nil
        }
        st.trackHits[sample.trackId] = hits
        pruneHits(st, nowMs)
    }

    private func alignedFix(_ st: SourceState, _ t: Int64) -> Fix? {
        guard !st.fixes.isEmpty else { return nil }
        let nearest = st.fixes.min { abs($0.tMs - t) < abs($1.tMs - t) }!
        if abs(nearest.tMs - t) <= 5_000 { return nearest }
        guard let before = st.fixes.last(where: { $0.tMs <= t }), let after = st.fixes.first(where: { $0.tMs >= t }) else { return nil }
        if after.tMs - before.tMs > 10_000 { return nil }
        let span = max(1, after.tMs - before.tMs)
        let u = Double(t - before.tMs) / Double(span)
        return Fix(tMs: t, lat: before.lat + (after.lat - before.lat) * u, lon: before.lon + (after.lon - before.lon) * u,
                   major2sM: before.major2sM + (after.major2sM - before.major2sM) * u,
                   minor2sM: before.minor2sM + (after.minor2sM - before.minor2sM) * u,
                   axisDeg: before.axisDeg,
                   quality: before.quality == .poor || after.quality == .poor ? .poor : before.quality,
                   origin: before.origin)
    }

    private func pruneHits(_ st: SourceState, _ nowMs: Int64) {
        for (id, hits) in st.trackHits {
            st.trackHits[id] = hits.filter { nowMs - $0.tMs <= Self.hitTtlMs }
        }
    }

    private func classify(_ st: SourceState, _ src: SourceIn, _ input: Input, _ adds: inout [Int], _ removes: inout [Int], _ logs: inout [String]) {
        pruneHits(st, input.nowMs)
        let prev = st.tier
        let (want, reasons) = rule(st, src, input)
        applyCandidate(st, want, reasons, input.nowMs, &logs)
        if st.podIgnored && st.override != .subject && input.nowMs < st.ignoreExpiresMs { st.tier = .t3Likely }
        if st.tier != prev {
            logs.append("BBTIER src=\(st.srcId) tier=\(st.tier.rawValue) reason=\(st.reasons.first?.rawValue ?? "NONE")")
        }
        let wantIgnore = st.tier == .t3Likely && st.override != .subject && src.srcId != input.pinpointSrcId && src.key != input.focusKey
        if wantIgnore && !st.podIgnored { adds.append(st.srcId) }
        if (!wantIgnore || st.override == .subject) && st.podIgnored { removes.append(st.srcId) }
        if src.key == input.focusKey && st.podIgnored { removes.append(st.srcId) }
    }

    private func rule(_ st: SourceState, _ src: SourceIn, _ input: Input) -> (Tier, Set<Reason>) {
        if st.override == .subject { return (.t1Priority, [.vo]) }
        if st.override == .team { return (.t3Likely, [.vo]) }
        if src.key == input.focusKey || (input.pinpointSrcId != 0 && src.srcId == input.pinpointSrcId) {
            return (.t1Priority, st.reasons)
        }
        let fix = st.lastFix
        if let live = liveTrackMatch(st, input), let fix, fix.quality != .poor {
            st.matchedTrackId = live.0
            return (.t3Likely, [live.1])
        }
        if let fix, fix.quality != .poor {
            if let zone = zoneHit(fix, input.context, tight: true), fix.major2sM <= zone.radiusM {
                if st.icpSinceMs == 0 { st.icpSinceMs = input.nowMs }
                if input.nowMs - st.icpSinceMs >= 5_000 {
                    st.matchedZoneId = zone.id
                    return (.t3Likely, [.icp])
                }
            } else { st.icpSinceMs = 0 }
        } else { st.icpSinceMs = 0 }
        if let sweep = sweepMatch(st, src, input) { return (.t3Likely, [sweep]) }
        if src.launch && input.airborne { return (.t3Likely, [.launch]) }
        if input.peerOwnSrcIds.contains(src.srcId) { return (.t3Likely, [.peerOwn]) }
        if st.reasons.contains(.carryover) && st.tier == .t3Likely { return (.t3Likely, [.carryover]) }
        let t2 = tier2(st, src, input)
        if !t2.isEmpty { return (.t2Possible, t2) }
        if fix == nil && (src.launch || input.peerOwnSrcIds.contains(src.srcId)) {
            return (.t3Likely, [src.launch ? .launch : .peerOwn])
        }
        return (.t1Priority, [])
    }

    private func liveTrackMatch(_ st: SourceState, _ input: Input) -> (String, Reason)? {
        for (trackId, hits) in st.trackHits {
            guard hits.count >= 2 else { continue }
            let first = hits[0], last = hits[hits.count - 1]
            if last.tMs - first.tMs < 15_000 { continue }
            if input.nowMs - last.tMs > 60_000 { continue }
            let trackDisp = BtrxSearcherGeo.metersBetween(first.trackLat, first.trackLon, last.trackLat, last.trackLon)
            let fixDisp = BtrxSearcherGeo.metersBetween(first.fixLat, first.fixLon, last.fixLat, last.fixLon)
            let minor = st.lastFix?.minor2sM ?? 20
            if trackDisp < 15 && fixDisp <= max(20, minor) { return (trackId, .liveTrack) }
            if trackDisp >= 15 {
                let lo = 0.5 * trackDisp - 15
                let hi = 1.5 * trackDisp + 15
                if fixDisp >= lo && fixDisp <= hi {
                    let h1 = BtrxSearcherGeo.headingDeg(fromLat: first.trackLat, fromLon: first.trackLon, toLat: last.trackLat, toLon: last.trackLon)
                    let h2 = BtrxSearcherGeo.headingDeg(fromLat: first.fixLat, fromLon: first.fixLon, toLat: last.fixLat, toLon: last.fixLon)
                    if BtrxSearcherGeo.headingDeltaDeg(h1, h2) <= 45 { return (trackId, .lockstep) }
                }
            }
        }
        return nil
    }

    private func zoneHit(_ fix: Fix, _ ctx: CaltopoSearcherContext.Snapshot, tight: Bool) -> CaltopoSearcherContext.IcpZone? {
        for z in ctx.icpZones {
            let d = BtrxSearcherGeo.metersBetween(fix.lat, fix.lon, z.lat, z.lon)
            if d <= (tight ? z.radiusM : 2 * z.radiusM) { return z }
        }
        return nil
    }

    private func sweepMatch(_ st: SourceState, _ src: SourceIn, _ input: Input) -> Reason? {
        let inWindow = sweepUntilMs != 0 && input.nowMs <= sweepUntilMs
        if !inWindow && !(src.launch && input.airborne) { return nil }
        if src.launch { return .launch }
        if let loud = groundLoud[src.srcId], loud >= -70, let la = input.context.launchLat, let lo = input.context.launchLon,
           let dLat = input.droneLat, let dLon = input.droneLon,
           BtrxSearcherGeo.metersBetween(dLat, dLon, la, lo) <= CaltopoSearcherContext.launchRadiusM {
            return .sweep
        }
        if let fix = st.lastFix, fix.quality != .poor, let z = zoneHit(fix, input.context, tight: true) {
            return z.kind == .launch ? .launch : .sweep
        }
        return nil
    }

    private func tier2(_ st: SourceState, _ src: SourceIn, _ input: Input) -> Set<Reason> {
        var reasons = Set<Reason>()
        let fix = st.lastFix
        for (id, track) in input.context.tracks {
            guard let last = track.last else { continue }
            let ageS = Double(input.nowMs - last.updatedTs) / 1000
            if ageS > Double(CaltopoSearcherContext.trackStaleMaxAgeS) { continue }
            let radius = input.context.coneRadiusM(track, nowMs: input.nowMs)
            if ageS <= Double(CaltopoSearcherContext.trackLiveMaxAgeS) {
                if let hits = st.trackHits[id], !hits.isEmpty { reasons.insert(.liveTrack) }
                else if let fix, BtrxSearcherGeo.metersBetween(fix.lat, fix.lon, last.lat, last.lon) <= radius { reasons.insert(.liveTrack) }
            } else if let fix, BtrxSearcherGeo.metersBetween(fix.lat, fix.lon, last.lat, last.lon) <= radius {
                reasons.insert(.staleTrack)
            }
        }
        if let fix {
            if zoneHit(fix, input.context, tight: false) != nil { reasons.insert(.icp) }
            for a in input.context.assignments {
                if !a.bbox.padded(5, atLat: fix.lat).contains(lat: fix.lat, lon: fix.lon) { continue }
                let inside: Bool
                if let poly = a.polygon { inside = BtrxSearcherGeo.pointInPolygon(lat: fix.lat, lon: fix.lon, ring: poly) }
                else if let line = a.line { inside = BtrxSearcherGeo.distanceToPolylineM(lat: fix.lat, lon: fix.lon, points: line) <= CaltopoSearcherContext.assignmentLineHalfWidthM }
                else { inside = false }
                if inside { reasons.insert(.assignment) }
            }
            for c in input.context.corridors where c.bbox.contains(lat: fix.lat, lon: fix.lon) {
                if BtrxSearcherGeo.distanceToPolylineM(lat: fix.lat, lon: fix.lon, points: c.points) <= c.halfWidthM {
                    reasons.insert(.corridor)
                }
            }
        }
        if clusterMembers.contains(src.key) { reasons.insert(.cluster) }
        if st.reasons.contains(.carryover) && st.tier == .t2Possible { reasons.insert(.carryover) }
        return reasons
    }

    private func applyCandidate(_ st: SourceState, _ want: Tier, _ reasons: Set<Reason>, _ nowMs: Int64, _ logs: inout [String]) {
        if want == st.tier {
            st.reasons = reasons
            st.candidateTier = want
            st.candidateSinceMs = nowMs
            return
        }
        if st.candidateTier != want {
            st.candidateTier = want
            st.candidateSinceMs = nowMs
        }
        let held = nowMs - st.candidateSinceMs
        let ok: Bool
        if st.tier == .t2Possible && want == .t1Priority { ok = held >= 10_000 }
        else if st.tier == .t1Priority && want == .t2Possible { ok = held >= 3_000 }
        else { ok = true }
        if ok { st.tier = want; st.reasons = reasons }
        _ = logs
    }

    private func detectClusters(_ input: Input) {
        if input.nowMs - lastClusterMs < 2_000 { return }
        lastClusterMs = input.nowMs
        struct Node { var key: UInt64; var logical: Int; var phone: Bool; var fix: Fix }
        var nodes: [Node] = []
        for src in input.sources where !excluded(src) {
            guard let st = byKey[src.key], let fix = st.lastFix, fix.quality != .poor else { continue }
            if input.nowMs - src.lastHeardMs > 30_000 { continue }
            nodes.append(Node(key: src.key, logical: src.logicalId, phone: src.fingerprint.devClass == 1, fix: fix))
        }
        var parent = Array(nodes.indices)
        func find(_ i: Int) -> Int {
            var x = i
            while parent[x] != x { x = parent[x] }
            return x
        }
        for i in nodes.indices {
            for j in (i + 1)..<nodes.count {
                let d = BtrxSearcherGeo.metersBetween(nodes[i].fix.lat, nodes[i].fix.lon, nodes[j].fix.lat, nodes[j].fix.lon)
                if d <= Self.clusterRadiusM && d <= nodes[i].fix.major2sM + nodes[j].fix.major2sM {
                    let pa = find(i), pb = find(j)
                    if pa != pb { parent[pb] = pa }
                }
            }
        }
        var groups: [Int: [Node]] = [:]
        for i in nodes.indices { groups[find(i), default: []].append(nodes[i]) }
        var next = Set<UInt64>()
        var liveIds = Set<String>()
        for g in groups.values {
            let logicals = Set(g.map(\.logical).filter { $0 != 0 })
            let phones = g.filter(\.phone).count
            if logicals.count >= Self.clusterMin && phones >= 2 {
                let id = logicals.sorted().map(String.init).joined(separator: ",")
                liveIds.insert(id)
                let since = clusterSince[id] ?? input.nowMs
                clusterSince[id] = since
                if input.nowMs - since >= 10_000 { next.formUnion(g.map(\.key)) }
            }
        }
        clusterSince = clusterSince.filter { liveIds.contains($0.key) }
        clusterMembers = next
    }

    private func noteAirborne(_ input: Input) {
        if input.airborne && !wasAirborne { sweepUntilMs = input.nowMs + Int64(Self.sweepWindowS) * 1000 }
        wasAirborne = input.airborne
    }

    private func applyCarryover(_ input: Input, _ adds: inout [Int], _ logs: inout [String]) {
        var links = input.fingerprintLinks + input.continuity
        for src in input.sources where src.logicalId != 0 {
            let pred = bySrc.values.first { $0.logicalId == src.logicalId && $0.srcId != src.srcId }?.srcId
                ?? tombstones.first { $0.logicalId == src.logicalId && $0.srcId != src.srcId }?.srcId
            if let pred { links.append((src.srcId, pred)) }
        }
        links += input.rotationLinks
        var used = Set<Int>()
        for (newId, oldId) in links {
            if newId == 0 || oldId == 0 || newId == oldId || used.contains(newId) { continue }
            guard let neu = input.sources.first(where: { $0.srcId == newId }) else { continue }
            if carry(neu, oldId, input, &adds, &logs, tentative: neu.linkState == BtrxIdentText.linkTentative) {
                used.insert(newId)
            }
        }
        for src in input.sources {
            if used.contains(src.srcId) || bySrc[src.srcId] != nil { continue }
            if src.fingerprint.addrType != 2 && src.fingerprint.addrType != 3 { continue }
            let matches = tombstones.filter { tombstoneFits($0, src) }
            if matches.count == 1 { _ = carry(src, matches[0].srcId, input, &adds, &logs, tentative: false) }
        }
    }

    private func tombstoneFits(_ t: Tombstone, _ src: SourceIn) -> Bool {
        if t.fingerprint.companyId != src.fingerprint.companyId { return false }
        if t.fingerprint.modelKind != src.fingerprint.modelKind { return false }
        if t.fingerprint.model != src.fingerprint.model { return false }
        if t.fingerprint.devClass != src.fingerprint.devClass { return false }
        if BtrxRc476.conflicts(t.fingerprint.matchInfo, src.fingerprint.matchInfo) { return false }
        guard let est = src.estimate, let last = t.lastFix else { return false }
        return BtrxSearcherGeo.metersBetween(est.lat, est.lon, last.lat, last.lon) <= 60
    }

    private func carry(_ neu: SourceIn, _ oldId: Int, _ input: Input, _ adds: inout [Int], _ logs: inout [String], tentative: Bool) -> Bool {
        let old = bySrc[oldId]
        let tomb = tombstones.first { $0.srcId == oldId }
        if old == nil && tomb == nil { return false }
        let st = bind(neu, input.nowMs)
        let override = old?.override ?? tomb!.override
        let tier = old?.tier ?? tomb!.tier
        st.tier = override == .subject ? .t1Priority : tier
        st.override = override
        st.reasons = (old?.reasons ?? tomb!.reasons).union([.carryover])
        st.matchedTrackId = old?.matchedTrackId ?? tomb?.matchedTrackId
        st.matchedZoneId = old?.matchedZoneId ?? tomb?.matchedZoneId
        st.tentativeCarry = tentative
        st.predecessorSrcId = oldId
        if let old {
            st.fixes = old.fixes
            st.trackHits = old.trackHits
            st.lastFix = old.lastFix
        } else if let tomb {
            st.fixes = tomb.fixes
            st.lastFix = tomb.lastFix
        }
        if override != .none {
            if neu.logicalId != 0 { overridesByLogical[neu.logicalId] = override }
            overridesBySrc[neu.srcId] = override
        }
        logs.append("BBTIER src=\(neu.srcId) tier=\(st.tier.rawValue) reason=CARRYOVER")
        if st.tier == .t3Likely && override != .subject && !tentative { adds.append(neu.srcId) }
        return true
    }

    private func applyRemaps(_ input: Input, _ removes: inout [Int]) {
        for id in input.remapped {
            guard let st = bySrc.removeValue(forKey: id) else { continue }
            byKey.removeValue(forKey: st.key)
            if st.podIgnored { removes.append(id) }
        }
    }

    private func retireMissing(_ input: Input, _ live: Set<UInt64>) {
        for (key, st) in byKey where !live.contains(key) {
            if st.tier != .t1Priority || st.override != .none {
                tombstones.append(Tombstone(srcId: st.srcId, logicalId: st.logicalId, fingerprint: st.fingerprint, tier: st.tier,
                                            override: st.override, reasons: st.reasons, matchedTrackId: st.matchedTrackId,
                                            matchedZoneId: st.matchedZoneId, lastFix: st.lastFix, lastSeenMs: st.lastSeenMs,
                                            fixes: st.fixes, label: st.label))
            }
            byKey.removeValue(forKey: key)
        }
        _ = input
    }

    private func updateShowSearchers(_ nowMs: Int64) {
        let active = byKey.values.filter { nowMs - $0.lastSeenMs <= 60_000 }.count
        if let manual = showSearchersManual { showSearchers = manual; return }
        if active > 6 { showSearchers = false; lastShowCollapse = true }
        else if active <= 4 { showSearchers = true; lastShowCollapse = false }
        else if !lastShowCollapse { showSearchers = true }
    }

    private func publish(_ input: Input, _ adds: [Int], _ removes: [Int], _ logs: [String]) -> State {
        var views: [UInt64: SourceView] = [:]
        for st in byKey.values {
            let label = st.matchedTrackId.flatMap { input.context.tracks[$0]?.title }
                ?? st.matchedZoneId.flatMap { id in input.context.icpZones.first { $0.id == id }?.label }
            views[st.key] = SourceView(key: st.key, srcId: st.srcId, logicalId: st.logicalId, tier: st.tier, reasons: st.reasons,
                                       override: st.override, matchedLabel: label, podIgnored: st.podIgnored)
        }
        var ghosts: [IgnoredGhost] = []
        for st in bySrc.values where st.podIgnored && byKey[st.key] == nil {
            if let fix = st.lastFix {
                ghosts.append(IgnoredGhost(srcId: st.srcId, logicalId: st.logicalId, label: st.label, lat: fix.lat, lon: fix.lon, expiresMs: st.ignoreExpiresMs))
            }
        }
        let t3 = views.values.filter { $0.tier == .t3Likely }.count + ghosts.count
        return State(enabled: true, revision: revision, byKey: views, ignored: ghosts, activeCount: views.count + ghosts.count,
                     tier3Count: t3, showSearchers: showSearchers, pendingAdds: Array(Set(adds)), pendingRemoves: Array(Set(removes)), logs: logs)
    }
}
