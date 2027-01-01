import Foundation
#if canImport(R2CCoreFFI)
import R2CCoreFFI
#endif

/// Client-side multi-drone LOB relay. Cross-drone identity is src_id.
public final class BtrxLobRelay: @unchecked Sendable {
    public struct Lob: Equatable, Sendable {
        public var srcId: Int
        public var lat: Double
        public var lng: Double
        public var brg: Double
        public var hw: Double
        public var ts: Int64
        public var rssi: Int?
        public var rng: Int?
        public var co: Int?
        public var cls: Int?
        public var tier: Int?
    }

    public struct RemoteLob: Equatable, Sendable {
        public var fromZoneId: String
        public var lob: Lob
        public var receivedTs: Int64
        public var drone: String?
    }

    public struct FusedFix: Equatable, Sendable {
        public var srcId: Int
        public var lat: Double
        public var lon: Double
        public var major2sM: Double
        public var minor2sM: Double
        public var axisDeg: Double
        public var peers: Int
        public var origin: BtrxSearcherClassifier.Origin
    }

    public struct Digest: Equatable, Sendable {
        public var sourceEpoch: String
        public var seq: Int
        public var sampleTs: Int64
        public var drone: String?
        public var lobs: [Lob]
        public var ownSrcIds: [Int]
    }

    public static let digestGapMs: Int64 = 5_000
    public static let lobTtlMs: Int64 = 30_000
    public static let maxLobs = 12
    public static let maxPeers = 8
    public static let maxLobsPerPeer = 24

    private let lock = NSLock()
    private var remote: [String: RemoteLob] = [:]
    private var lastSent: [Int: Lob] = [:]
    private var lastDigestMs: Int64 = 0
    private var seq = 0
    private var lastOwn: [Int] = []
    private var ownUpdatedMs: Int64 = 0
    private var peerOwn: [String: (Int64, Set<Int>)] = [:]
    public private(set) var sourceEpoch = UUID().uuidString

    public init() {}

    public func reset() {
        lock.lock(); defer { lock.unlock() }
        remote.removeAll(); lastSent.removeAll(); lastDigestMs = 0; seq = 0
        lastOwn = []; ownUpdatedMs = 0; peerOwn.removeAll()
        sourceEpoch = UUID().uuidString
    }

    public func eligible(_ src: BtrxBearingSource, nowUs: Int64, tier: BtrxSearcherClassifier.Tier?, excluded: Bool) -> Bool {
        if excluded { return false }
        if tier == .t3Likely { return false }
        guard let ray = src.latestRay, !ray.ambiguous else { return false }
        if (nowUs - ray.tUs) / 1000 > 5_000 { return false }
        if ray.halfWidthDeg > 25 { return false }
        if src.reportsInWindow < 3 && src.logicalReportsInWindow < 3 { return false }
        return src.srcId != 0
    }

    public func maybeDigest(nowMs: Int64, nowUs: Int64, sources: [BtrxBearingSource],
                            tiers: [UInt64: BtrxSearcherClassifier.Tier], excluded: (BtrxBearingSource) -> Bool,
                            ownSrcIds: [Int], drone: String?, relayEnabled: Bool, forceFull: Bool) -> Digest? {
        lock.lock(); defer { lock.unlock() }
        guard relayEnabled else { return nil }
        if !forceFull && lastDigestMs != 0 && nowMs - lastDigestMs < Self.digestGapMs { return nil }
        var lobs: [Lob] = []
        for s in sources {
            let tier = tiers[s.key]
            guard eligible(s, nowUs: nowUs, tier: tier, excluded: excluded(s)), let ray = s.latestRay else { continue }
            var brg = Double(ray.centreTrueDeg).truncatingRemainder(dividingBy: 360)
            if brg < 0 { brg += 360 }
            let lob = Lob(srcId: s.srcId, lat: ray.apexLat, lng: ray.apexLon, brg: brg, hw: Double(ray.halfWidthDeg),
                          ts: BtrxSearcherClassifier.wallMs(nowWallMs: nowMs, nowMonoUs: nowUs, engineUs: ray.tUs),
                          rssi: s.lastRssiDbm, rng: ray.rangeM.map { min(5000, max(1, Int($0))) },
                          co: s.companyId == 0 ? nil : s.companyId, cls: s.devClass,
                          tier: tier == .t1Priority ? 1 : (tier == .t2Possible ? 2 : nil))
            let prev = lastSent[s.srcId]
            let due = forceFull || prev == nil
                || BtrxSearcherGeo.headingDeltaDeg(prev!.brg, lob.brg) >= 5
                || BtrxSearcherGeo.metersBetween(prev!.lat, prev!.lng, lob.lat, lob.lng) >= 15
                || nowMs - lastDigestMs >= 15_000
            if due { lobs.append(lob) }
        }
        let ordered = Array(lobs.sorted { a, b in
            let ta = a.tier ?? 9, tb = b.tier ?? 9
            return ta == tb ? a.hw < b.hw : ta < tb
        }.prefix(Self.maxLobs))
        let own = Array(Set(ownSrcIds)).prefix(16).map { $0 }
        let ownChanged = own != lastOwn || nowMs - ownUpdatedMs >= 30_000
        if ordered.isEmpty && !ownChanged && !forceFull { return nil }
        seq += 1
        lastDigestMs = nowMs
        for lob in ordered { lastSent[lob.srcId] = lob }
        if ownChanged { lastOwn = own; ownUpdatedMs = nowMs }
        return Digest(sourceEpoch: sourceEpoch, seq: seq, sampleTs: nowMs, drone: drone, lobs: ordered, ownSrcIds: own)
    }

    public func encode(_ digest: Digest, mapId: String, zoneId: String) -> [String: Any] {
        var lobs: [[String: Any]] = []
        for lob in digest.lobs {
            var o: [String: Any] = [
                "srcId": lob.srcId, "lat": round6(lob.lat), "lng": round6(lob.lng),
                "brg": round1(lob.brg), "hw": lob.hw, "ts": lob.ts,
            ]
            if let v = lob.rssi { o["rssi"] = v }
            if let v = lob.rng { o["rng"] = v }
            if let v = lob.co { o["co"] = v }
            if let v = lob.cls { o["cls"] = v }
            if let v = lob.tier { o["tier"] = v }
            lobs.append(o)
        }
        var jo: [String: Any] = [
            "type": "btrx_lob_digest", "v": 1, "mapId": mapId, "zoneId": zoneId, "guid": zoneId,
            "sourceEpoch": digest.sourceEpoch, "seq": digest.seq, "sampleTs": digest.sampleTs, "lobs": lobs,
        ]
        if let drone = digest.drone { jo["drone"] = drone }
        if !digest.ownSrcIds.isEmpty { jo["ownSrcIds"] = digest.ownSrcIds }
        return jo
    }

    public func ingestPeer(_ payload: [String: Any], nowMs: Int64) {
        lock.lock(); defer { lock.unlock() }
        let from = payload["fromZoneId"] as? String ?? ""
        guard !from.isEmpty else { return }
        expireLocked(nowMs)
        let peers = Set(remote.values.map(\.fromZoneId))
        if !peers.contains(from) && peers.count >= Self.maxPeers { return }
        let rows = payload["lobs"] as? [[String: Any]] ?? []
        var n = remote.values.filter { $0.fromZoneId == from }.count
        let received = (payload["receivedTs"] as? Int64) ?? Int64(payload["receivedTs"] as? Int ?? Int(nowMs))
        for row in rows {
            guard let lob = Self.parseLob(row) else { continue }
            let key = "\(from)#\(lob.srcId)"
            if n >= Self.maxLobsPerPeer && remote[key] == nil { continue }
            remote[key] = RemoteLob(fromZoneId: from, lob: lob, receivedTs: received, drone: payload["drone"] as? String)
            n += 1
        }
        if let own = payload["ownSrcIds"] as? [Int] {
            peerOwn[from] = (nowMs, Set(own))
        }
    }

    public func dropPeer(_ fromZoneId: String) {
        lock.lock(); defer { lock.unlock() }
        remote = remote.filter { $0.value.fromZoneId != fromZoneId }
        peerOwn.removeValue(forKey: fromZoneId)
    }

    public func expire(_ nowMs: Int64) {
        lock.lock(); defer { lock.unlock() }
        expireLocked(nowMs)
    }

    private func expireLocked(_ nowMs: Int64) {
        remote = remote.filter { nowMs - $0.value.receivedTs <= Self.lobTtlMs }
        peerOwn = peerOwn.filter { nowMs - $0.value.0 <= 90_000 }
    }

    public func peerOwnSrcIds(nowMs: Int64) -> Set<Int> {
        lock.lock(); defer { lock.unlock() }
        expireLocked(nowMs)
        return peerOwn.values.reduce(into: Set<Int>()) { $0.formUnion($1.1) }
    }

    public func fuse(srcId: Int, localCompany: Int, localRays: [BtrxRayFit.Obs], nowMs: Int64) -> FusedFix? {
        lock.lock(); defer { lock.unlock() }
        expireLocked(nowMs)
        let remotes = remote.values.filter {
            $0.lob.srcId == srcId && (localCompany == 0 || $0.lob.co == nil || $0.lob.co == 0 || $0.lob.co == localCompany)
        }
        guard !remotes.isEmpty, !localRays.isEmpty else { return nil }
        var obs = Array(localRays.suffix(8))
        for r in remotes {
            obs.append(BtrxRayFit.Obs(lat: r.lob.lat, lon: r.lob.lng, bearingDeg: r.lob.brg, sigmaDeg: max(r.lob.hw, 10)))
        }
        guard crossingOk(localRays, remotes) else { return nil }
        let ell: BtrxRayFit.Ellipse
        if CoreFlags.btrxSearcher {
            let fitRays = obs.map { FitRay(lat: $0.lat, lon: $0.lon, bearingDeg: $0.bearingDeg, tMs: nowMs, sigmaDeg: $0.sigmaDeg, detect2: $0.detect2) }
            guard let rust = R2cNative.fuseWinner(srcId: UInt32(max(srcId, 0)), rays: fitRays, nowMs: nowMs) else { return nil }
            ell = BtrxRayFit.Ellipse(lat: rust.lat, lon: rust.lon, majorM: rust.majorM, minorM: rust.minorM, axisDeg: rust.axisDeg, spreadDeg: rust.spreadDeg, rays: Int(rust.rays))
        } else {
            guard let fit = BtrxRayFit.fit(obs),
                  let drawn = BtrxRayFit.provisionalEllipse(fit, apexLat: localRays.last?.lat, apexLon: localRays.last?.lon) else { return nil }
            ell = drawn
        }
        if behindAny(ell.lat, ell.lon, obs) { return nil }
        for ray in obs where BtrxSearcherGeo.metersBetween(ell.lat, ell.lon, ray.lat, ray.lon) > 3_000 { return nil }
        return FusedFix(srcId: srcId, lat: ell.lat, lon: ell.lon, major2sM: ell.majorM, minor2sM: ell.minorM,
                        axisDeg: ell.axisDeg, peers: remotes.count, origin: .fused)
    }

    public static func parseLob(_ o: [String: Any]) -> Lob? {
        let srcId = int(o["srcId"]) ?? 0
        guard (1...65535).contains(srcId) else { return nil }
        guard let lat = dbl(o["lat"]), let lng = dbl(o["lng"]), let brg = dbl(o["brg"]), let hw = dbl(o["hw"]) else { return nil }
        let ts = int64(o["ts"]) ?? 0
        guard lat.isFinite, lng.isFinite, (-90...90).contains(lat), (-180...180).contains(lng) else { return nil }
        guard brg.isFinite, brg >= 0, brg < 360, hw.isFinite, hw > 0, hw <= 90, ts > 0 else { return nil }
        return Lob(srcId: srcId, lat: lat, lng: lng, brg: brg, hw: hw, ts: ts,
                   rssi: int(o["rssi"]), rng: int(o["rng"]), co: int(o["co"]), cls: int(o["cls"]),
                   tier: int(o["tier"]).flatMap { (1...2).contains($0) ? $0 : nil })
    }

    private func crossingOk(_ local: [BtrxRayFit.Obs], _ remotes: [RemoteLob]) -> Bool {
        for a in local {
            for r in remotes {
                let spread = BtrxSearcherGeo.headingDeltaDeg(a.bearingDeg, r.lob.brg)
                let base = BtrxSearcherGeo.metersBetween(a.lat, a.lon, r.lob.lat, r.lob.lng)
                if spread >= 20 && base >= 50 { return true }
            }
        }
        return false
    }

    private func behindAny(_ lat: Double, _ lon: Double, _ rays: [BtrxRayFit.Obs]) -> Bool {
        for r in rays {
            let h = BtrxSearcherGeo.headingDeg(fromLat: r.lat, fromLon: r.lon, toLat: lat, toLon: lon)
            if BtrxSearcherGeo.headingDeltaDeg(h, r.bearingDeg) > 90 { return true }
        }
        return false
    }

    private func round6(_ v: Double) -> Double { (v * 1_000_000).rounded() / 1_000_000 }
    private func round1(_ v: Double) -> Double { (v * 10).rounded() / 10 }

    private static func dbl(_ any: Any?) -> Double? {
        if let d = any as? Double { return d }
        if let n = any as? NSNumber { return n.doubleValue }
        if let i = any as? Int { return Double(i) }
        return nil
    }
    private static func int(_ any: Any?) -> Int? {
        if let i = any as? Int { return i }
        if let n = any as? NSNumber { return n.intValue }
        return nil
    }
    private static func int64(_ any: Any?) -> Int64? {
        if let i = any as? Int64 { return i }
        if let i = any as? Int { return Int64(i) }
        if let n = any as? NSNumber { return n.int64Value }
        return nil
    }
}
