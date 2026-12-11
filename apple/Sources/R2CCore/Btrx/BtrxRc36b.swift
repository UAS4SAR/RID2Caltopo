import Foundation

extension BtrxRayFit {
    /// Engine defaults that turn a port/stbd RSSI pair into a ray centre and half-width.
    /// Same numbers as `btrx_bearing_config_default` / `bb_latest_ray`. Do not change the C engine.
    public static let sigmaSampleDb = 5.5
    public static let sigmaC0Db = 0.5
    public static let sigmaModelDb = 2.0
    public static let studentNu = 4.0
    public static let c0Db = 0.0
    public static let hpbwDeg = 90.0
    public static let rayHalfwidthLl = -0.5
    public static let rayAmbiguousLl = 0.5
    public static let footprintM = 400.0
    public static let defaultAglM = 30.0
    public static let rollMaxDeg = 45.0
    public static let rssiNotHeard = -128

    public struct SteerRay: Equatable, Sendable {
        public var centreTrueDeg: Double
        public var halfWidthDeg: Double
    }

    /// One shared mapping: STEER port/stbd RSSI to the ray centre and half-width the engine draws.
    /// Both patches heard. Roll past ``rollMaxDeg`` or a saturated roll byte is applied as 0, matching
    /// the engine's implausible-roll path (the report is not dropped).
    public static func steerRay(rssiPort: Int, rssiStbd: Int, hitsPort: Int, hitsStbd: Int,
                                rollDeg: Double, yawDeg: Double, aglM: Double = defaultAglM) -> SteerRay? {
        guard rssiPort != rssiNotHeard, rssiStbd != rssiNotHeard, hitsPort > 0, hitsStbd > 0 else { return nil }
        let ss2 = sigmaSampleDb * sigmaSampleDb
        let fixed2 = sigmaC0Db * sigmaC0Db + sigmaModelDb * sigmaModelDb
        let sigma2 = ss2 * (1.0 / Double(hitsPort) + 1.0 / Double(hitsStbd)) + fixed2
        guard sigma2 > 0 else { return nil }
        let obs = Double(rssiPort - rssiStbd)
        let dep = atan2(aglM, footprintM * 0.5) * 180 / .pi
        let roll = abs(rollDeg) <= rollMaxDeg ? rollDeg : 0
        var ll = [Double](repeating: 0, count: 360)
        var kmax = 0
        for k in 0..<360 {
            ll[k] = steerLoglik(obs: obs, phiDeg: Double(k) - yawDeg, depDeg: dep, rollDeg: roll, sigma2: sigma2)
            if ll[k] > ll[kmax] { kmax = k }
        }
        let thr = rayHalfwidthLl
        var left = 0
        var right = 0
        while left < 359 && ll[(kmax - left - 1 + 360) % 360] > thr { left += 1 }
        while right < 359 - left && ll[(kmax + right + 1) % 360] > thr { right += 1 }
        var inMain = [Bool](repeating: false, count: 360)
        if left + right + 1 < 359 {
            for k in -left...right { inMain[(kmax + k + 360) % 360] = true }
        }
        let len = left + right + 1
        if len >= 359 {
            return SteerRay(centreTrueDeg: wrap360(Double(kmax)), halfWidthDeg: 180)
        }
        var centre = wrap360(Double(kmax) + 0.5 * Double(right - left))
        var half = 0.5 * Double(len)
        var m = -1
        for k in 0..<360 where !inMain[k] && (m < 0 || ll[k] > ll[m]) { m = k }
        if m < 0 || ll[m] <= thr { return SteerRay(centreTrueDeg: centre, halfWidthDeg: half) }
        var ml = 0, mr = 0
        while ml < 359 && !inMain[(m - ml - 1 + 360) % 360] && ll[(m - ml - 1 + 360) % 360] > thr { ml += 1 }
        while mr < 359 && !inMain[(m + mr + 1) % 360] && ll[(m + mr + 1) % 360] > thr { mr += 1 }
        let mirror = wrap360(Double(m) + 0.5 * Double(mr - ml))
        if ll[kmax] - ll[m] < rayAmbiguousLl {
            let mainFront = abs(wrap180(centre - yawDeg)) < 90
            let mirrorFront = abs(wrap180(mirror - yawDeg)) < 90
            if !mainFront && mirrorFront {
                centre = mirror
                let hw = 0.5 * Double(ml + mr + 1)
                if hw > half { half = hw }
            }
        }
        return SteerRay(centreTrueDeg: centre, halfWidthDeg: half)
    }

    /// DETECT2 bearing uncertainty: max(2 × the engine half-width for this RSSI difference, 25°).
    public static func detect2SigmaDeg(_ halfWidthDeg: Double) -> Double { max(2 * halfWidthDeg, 25) }

    private static func steerLoglik(obs: Double, phiDeg: Double, depDeg: Double, rollDeg: Double, sigma2: Double) -> Double {
        let dpred = patternDelta(phiDeg, depDeg)
        let corrected = obs + (rollDeg == 0 ? 0 : rollK(depDeg) * rollDeg)
        let r = corrected - dpred - c0Db
        let nu = studentNu
        return -0.5 * (nu + 1) * log(1 + r * r / (nu * sigma2))
    }

    private static func rollK(_ dep: Double) -> Double {
        if dep <= 30 { return 0.10 }
        if dep <= 45 { return 0.10 + 0.03 * (dep - 30) / 15 }
        if dep >= 90 { return 0.22 }
        return 0.13 + 0.09 * (dep - 45) / 45
    }

    private static func patternDelta(_ azDeg: Double, _ depDeg: Double) -> Double {
        var a = Int(floor(wrap360(azDeg) + 0.5))
        if a >= 360 { a -= 360 }
        var d = Int(floor(depDeg * 0.5 + 0.5))
        if d < 0 { d = 0 }
        if d > 45 { d = 45 }
        return patternTable[d * 360 + a]
    }

    private static let patternTable: [Double] = {
        var delta = [Double](repeating: 0, count: 46 * 360)
        let bp = (x: 0.5, y: -0.5, z: 0.7071067811865476)
        let bs = (x: 0.5, y: 0.5, z: 0.7071067811865476)
        func gain(_ theta: Double) -> Double {
            let g = -12 * (theta / hpbwDeg) * (theta / hpbwDeg)
            return g < -20 ? -20 : g
        }
        for d in 0..<46 {
            let eps = Double(2 * d) * .pi / 180
            for a in 0..<360 {
                let phi = Double(a) * .pi / 180
                let u = (cos(eps) * cos(phi), cos(eps) * sin(phi), sin(eps))
                var cp = u.0 * bp.x + u.1 * bp.y + u.2 * bp.z
                var cs = u.0 * bs.x + u.1 * bs.y + u.2 * bs.z
                cp = min(1, max(-1, cp))
                cs = min(1, max(-1, cs))
                let gp = gain(acos(cp) * 180 / .pi)
                let gs = gain(acos(cs) * 180 / .pi)
                delta[d * 360 + a] = gp - gs
            }
        }
        return delta
    }()

    static func wrap360(_ d: Double) -> Double {
        var r = d.truncatingRemainder(dividingBy: 360)
        if r < 0 { r += 360 }
        if r >= 360 { r -= 360 }
        return r
    }

    static func wrap180(_ d: Double) -> Double {
        var r = (d + 180).truncatingRemainder(dividingBy: 360)
        if r < 0 { r += 360 }
        return r - 180
    }
}

/// DETECT2 records turned into ellipse observations. Identity still goes through the C engine;
/// these rays do not.
public enum BtrxDetect2Rays {
    /// No pod-clock offset yet: median STEER delay (250 ms) plus the 1.0 s DETECT2 air-gap wait.
    public static let DETECT2_FALLBACK_LATENCY_MS: Int64 = 1250
    /// Uncertainty of that fallback (DETECT2 can trail STEER by up to about 4.3 s).
    public static let DETECT2_FALLBACK_UNCERTAIN_MS: Int64 = 4500
    /// TIME_PONG offset uncertainty floor (offsetSource 2).
    public static let TIME_PONG_UNCERTAIN_FLOOR_MS: Int64 = 400
    /// Arrival-minimum offset uncertainty floor (offsetSource 1).
    public static let ARRIVAL_MIN_UNCERTAIN_FLOOR_MS: Int64 = 2_000
    /// Aircraft PPS offset uncertainty floor (offsetSource 3). Phase is good to about ±1 ms.
    public static let PPS_UNCERTAIN_FLOOR_MS: Int64 = 3
    public static let poseMaxGapMs: Int64 = 2_000
    public static let maxYawSpanDeg = 15.0
    /// `extraSigmaDeg` above this is too uncertain to keep the ray.
    public static let EXTRA_SIGMA_MAX_DEG = 45.0
    public static let minHits = 2
    /// DETECT2 counts as half a ray toward the >= 3 gate.
    public static let rayCount = 0.5

    public struct Pose: Equatable, Sendable {
        public var tMs: Int64
        public var lat: Double?
        public var lon: Double?
        public var yawDeg: Double?
        public init(tMs: Int64, lat: Double? = nil, lon: Double? = nil, yawDeg: Double? = nil) {
            self.tMs = tMs; self.lat = lat; self.lon = lon; self.yawDeg = yawDeg
        }
    }

    public struct Record: Equatable, Sendable {
        public var srcId: Int
        public var rssiPort: Int
        public var rssiStbd: Int
        public var hitsPort: Int
        public var hitsStbd: Int
        public var ageMs: Int
        public var spanDs: Int
        public var windowEndMs: UInt32
        public init(srcId: Int, rssiPort: Int, rssiStbd: Int, hitsPort: Int, hitsStbd: Int,
                    ageMs: Int, spanDs: Int, windowEndMs: UInt32) {
            self.srcId = srcId; self.rssiPort = rssiPort; self.rssiStbd = rssiStbd
            self.hitsPort = hitsPort; self.hitsStbd = hitsStbd
            self.ageMs = ageMs; self.spanDs = spanDs; self.windowEndMs = windowEndMs
        }
    }

    public struct Hit: Equatable, Sendable {
        public var srcId: Int
        public var windowEndMs: UInt32
        public var obs: BtrxRayFit.Obs
        public var sampleHostUs: Int64
        public var uncertaintyMs: Int64
    }

    /// Host time of the DETECT2 sample. `podOffsetUs` is host−pod (`offsetSource` 1, 2, or 3).
    /// With no offset, arrival minus ``DETECT2_FALLBACK_LATENCY_MS`` minus age.
    public static func sampleHostUs(arrivalHostUs: Int64, ageMs: Int, windowEndMs: UInt32,
                                    offsetSource: Int, podOffsetUs: Int64) -> Int64 {
        if offsetSource == 1 || offsetSource == 2 || offsetSource == 3 {
            return Int64(windowEndMs) * 1_000 + podOffsetUs - Int64(ageMs) * 1_000
        }
        return arrivalHostUs - DETECT2_FALLBACK_LATENCY_MS * 1_000 - Int64(ageMs) * 1_000
    }

    /// PPS (`offsetSource` 3): at least 3 ms. TIME_PONG (`2`): at least 400 ms.
    /// Arrival-minimum (`1`): at least 2000 ms. No offset: ``DETECT2_FALLBACK_UNCERTAIN_MS``.
    public static func uncertaintyMs(offsetSource: Int, podOffsetErrMs: Int) -> Int64 {
        let err = Int64(podOffsetErrMs)
        switch offsetSource {
        case 3: return max(err, PPS_UNCERTAIN_FLOOR_MS)
        case 2: return max(err, TIME_PONG_UNCERTAIN_FLOOR_MS)
        case 1: return max(err, ARRIVAL_MIN_UNCERTAIN_FLOOR_MS)
        default: return DETECT2_FALLBACK_UNCERTAIN_MS
        }
    }

    /// Scan mode, header not gated, IMU ok, not IMU-missing. One observation per source per window.
    /// `excludedSrc` is ignored, superseded, or own-aircraft. A record that fails the pose, patch,
    /// or roll-usable checks is left out (nothing is logged).
    /// `offsetSource` 0 none, 1 arrival-minimum, 2 TIME_PONG, 3 aircraft PPS. `podOffsetUs` is host−pod.
    public static func collect(scan: Bool, gated: Bool, imuOk: Bool, imuMissing: Bool, rollX2: Int,
                               records: [Record], arrivalMs: Int64, poses: [Pose], excludedSrc: Set<Int>,
                               offsetSource: Int = 0, podOffsetUs: Int64 = 0, podOffsetErrMs: Int = 0,
                               arrivalHostUs: Int64? = nil) -> [Hit] {
        guard scan, !gated, imuOk, !imuMissing else { return [] }
        let rollDeg = (rollX2 == 127 || rollX2 == -128) ? 0 : Double(rollX2) / 2
        let arrivalUs = arrivalHostUs ?? arrivalMs * 1_000
        let uncertain = uncertaintyMs(offsetSource: offsetSource, podOffsetErrMs: podOffsetErrMs)
        var seen = Set<String>()
        var out: [Hit] = []
        for r in records {
            guard r.srcId != 0, !excludedSrc.contains(r.srcId) else { continue }
            guard r.hitsPort >= minHits, r.hitsStbd >= minHits else { continue }
            guard r.rssiPort != BtrxRayFit.rssiNotHeard, r.rssiStbd != BtrxRayFit.rssiNotHeard else { continue }
            let key = "\(r.srcId):\(r.windowEndMs)"
            guard seen.insert(key).inserted else { continue }
            let sampleUs = sampleHostUs(arrivalHostUs: arrivalUs, ageMs: r.ageMs, windowEndMs: r.windowEndMs,
                                        offsetSource: offsetSource, podOffsetUs: podOffsetUs)
            guard let pose = pose(sampleHostUs: sampleUs, uncertaintyMs: uncertain, spanDs: r.spanDs, poses: poses) else { continue }
            guard let ray = BtrxRayFit.steerRay(rssiPort: r.rssiPort, rssiStbd: r.rssiStbd, hitsPort: r.hitsPort,
                                                hitsStbd: r.hitsStbd, rollDeg: rollDeg, yawDeg: pose.yaw) else { continue }
            let obs = BtrxRayFit.Obs(lat: pose.lat, lon: pose.lon, bearingDeg: ray.centreTrueDeg,
                                     sigmaDeg: BtrxRayFit.detect2SigmaDeg(ray.halfWidthDeg) + pose.extraSigmaDeg,
                                     rayCount: rayCount, detect2: true)
            out.append(Hit(srcId: r.srcId, windowEndMs: r.windowEndMs, obs: obs,
                           sampleHostUs: sampleUs, uncertaintyMs: uncertain))
        }
        return out
    }

    private struct Placed { var lat, lon, yaw, extraSigmaDeg: Double }

    /// Position and circular-mean yaw come from [sample − span, sample].
    /// A pose must lie within max(2 s, uncertainty) of the sample. Yaw over the uncertainty
    /// interval widens sigma, and more than ``EXTRA_SIGMA_MAX_DEG`` drops the ray.
    /// The span window still drops a yaw swing above ``maxYawSpanDeg``.
    private static func pose(sampleHostUs: Int64, uncertaintyMs: Int64, spanDs: Int, poses: [Pose]) -> Placed? {
        let sample = sampleHostUs / 1_000
        let spanMs = Int64(spanDs) * 100
        let gate = max(poseMaxGapMs, uncertaintyMs)
        if !poses.contains(where: { abs($0.tMs - sample) <= gate }) { return nil }
        let window = poses.filter { $0.tMs >= sample - spanMs && $0.tMs <= sample }
        let yaws = window.compactMap(\.yawDeg).filter(\.isFinite)
        if yaws.isEmpty || yawSpan(yaws) > maxYawSpanDeg { return nil }
        let placed = window.filter { ($0.lat?.isFinite ?? false) && ($0.lon?.isFinite ?? false) }
        if placed.isEmpty { return nil }
        let unc = poses.filter { abs($0.tMs - sample) <= uncertaintyMs }
        let uncYaws = unc.compactMap { p -> (Int64, Double)? in
            guard let y = p.yawDeg, y.isFinite else { return nil }
            return (p.tMs, y)
        }
        let extra = extraSigmaDeg(uncYaws, uncertaintyMs: uncertaintyMs)
        if extra > EXTRA_SIGMA_MAX_DEG { return nil }
        let lat = placed.reduce(0.0) { $0 + $1.lat! } / Double(placed.count)
        let lon = placed.reduce(0.0) { $0 + $1.lon! } / Double(placed.count)
        return Placed(lat: lat, lon: lon, yaw: circularMean(yaws), extraSigmaDeg: extra)
    }

    /// `max(yaw span over the uncertainty interval / 2, yaw rate × uncertainty seconds)`.
    static func extraSigmaDeg(_ samples: [(Int64, Double)], uncertaintyMs: Int64) -> Double {
        let span = yawSpan(samples.map(\.1))
        let rate = yawRateDegPerS(samples)
        return max(span / 2, rate * Double(uncertaintyMs) / 1_000)
    }

    /// Absolute heading change per second from the first sample to the last, unwrapped step by step.
    private static func yawRateDegPerS(_ samples: [(Int64, Double)]) -> Double {
        guard samples.count >= 2 else { return 0 }
        let pts = samples.sorted { $0.0 < $1.0 }
        var turned = 0.0
        for i in 1..<pts.count {
            turned += abs(BtrxRayFit.wrap180(pts[i].1 - pts[i - 1].1))
        }
        let dt = Double(pts[pts.count - 1].0 - pts[0].0) / 1_000
        if dt <= 0 { return 0 }
        return turned / dt
    }

    private static func yawSpan(_ deg: [Double]) -> Double { BtrxRayFit.bearingSpread(deg) }

    private static func circularMean(_ deg: [Double]) -> Double {
        var s = 0.0, c = 0.0
        for d in deg {
            let r = d * .pi / 180
            s += sin(r); c += cos(r)
        }
        return BtrxRayFit.wrap360(atan2(s, c) * 180 / .pi)
    }
}

/// App-side ellipse rays keyed only by src_id. A STEER extra has no MAC; a zero MAC or an
/// invented address is not a key. DETECT2 joins the same book when its hashed src_id matches.
public enum BtrxEllipseBook {
    public static func drop(_ book: inout [Int: [BtrxRayFit.Obs]], srcId: Int) {
        book.removeValue(forKey: srcId)
    }

    public static func add(_ book: inout [Int: [BtrxRayFit.Obs]], srcId: Int, _ obs: BtrxRayFit.Obs) {
        guard srcId != 0 else { return }
        var list = book[srcId] ?? []
        list.append(obs)
        if list.count > 64 { list.removeFirst(list.count - 64) }
        book[srcId] = list
    }
}

/// Saved ignore (STEER_MUTE op 3) for a source the user already confirmed as own aircraft
/// (`prioOwn`) whose label starts with "DJI ". A DJI name alone is not selected.
public struct BtrxOwnIgnore: Equatable {
    public static let reportsNeeded = 3
    public static let spanMs: Int64 = 3_000
    public static let retryMs: Int64 = 30_000

    public struct Send: Equatable {
        public var srcId: Int
        public var label: String
        /// `sent` the first time, `retry` at most every 30 s after a refusal.
        public var result: String
    }

    public struct Step: Equatable {
        public var send: [Send]
        public var suppressMute: Set<Int>
        public init(send: [Send] = [], suppressMute: Set<Int> = []) {
            self.send = send; self.suppressMute = suppressMute
        }
    }

    private enum Phase: Equatable { case watching, awaitingAck, saved, fallback, stayMute, stopped }

    private struct Track: Equatable {
        var label = ""
        var count = 0
        var startMs: Int64 = 0
        var phase: Phase = .watching
        var lastOp3Ms: Int64 = 0
    }

    private var tracks: [Int: Track] = [:]

    public init() {}

    public static func line(src: Int, label: String, result: String) -> String {
        let name = label.isEmpty ? "-" : label
        return "BBMUTE own_ignore src=\(src) label=\(name) op=3 result=\(result)"
    }

    /// `savedIgnore` false: leave the source on the op 1 mute path. `podLearned` (HEALTH bit 0x10)
    /// or a source that is no longer heard: send nothing, including no op 1. `blocked` is "Not mine".
    public mutating func note(nowMs: Int64, sources: [BtrxPodMuteSync.Source], blocked: Set<Int>,
                              savedIgnore: Bool, podLearned: Bool) -> Step {
        var step = Step()
        let heard = Set(sources.map(\.srcId))
        if podLearned {
            for id in Array(tracks.keys) {
                if var t = tracks[id] { t.phase = .stopped; tracks[id] = t }
            }
            for id in heard where tracks[id] != nil || sources.contains(where: { $0.srcId == id && $0.prio == BtrxPodMuteSync.prioOwn && $0.label.hasPrefix("DJI ") }) {
                step.suppressMute.insert(id)
            }
            for s in sources where s.prio == BtrxPodMuteSync.prioOwn && s.label.hasPrefix("DJI ") {
                step.suppressMute.insert(s.srcId)
            }
            return step
        }
        for id in Array(tracks.keys) where !heard.contains(id) {
            if var t = tracks[id] { t.phase = .stopped; tracks[id] = t }
            step.suppressMute.insert(id)
        }
        guard savedIgnore else { return step }
        let selected = sources.filter { $0.prio == BtrxPodMuteSync.prioOwn && $0.label.hasPrefix("DJI ") && $0.srcId != 0 }
        var selectedIds = Set<Int>()
        for s in selected {
            selectedIds.insert(s.srcId)
            if blocked.contains(s.srcId) {
                tracks[s.srcId] = nil
                step.suppressMute.insert(s.srcId)
                continue
            }
            var t = tracks[s.srcId] ?? Track()
            t.label = s.label
            switch t.phase {
            case .watching:
                if t.count == 0 { t.startMs = nowMs }
                t.count += 1
                if t.count >= Self.reportsNeeded && nowMs - t.startMs >= Self.spanMs {
                    t.phase = .awaitingAck
                    t.lastOp3Ms = nowMs
                    step.send.append(Send(srcId: s.srcId, label: s.label, result: "sent"))
                }
                step.suppressMute.insert(s.srcId)
            case .awaitingAck, .saved, .stopped:
                step.suppressMute.insert(s.srcId)
            case .fallback:
                if nowMs - t.lastOp3Ms >= Self.retryMs {
                    t.lastOp3Ms = nowMs
                    step.send.append(Send(srcId: s.srcId, label: s.label, result: "retry"))
                }
            case .stayMute:
                break
            }
            tracks[s.srcId] = t
        }
        for id in Array(tracks.keys) where !selectedIds.contains(id) && heard.contains(id) && tracks[id]?.phase == .watching {
            tracks[id] = nil
        }
        return step
    }

    /// FILTER_ACK for an op 3 this planner sent. `listFull` stays on the op 1 mute and does not retry.
    /// A refusal retries at most every 30 s from [nowMs].
    public mutating func onAck(srcId: Int, ok: Int, listFull: Bool, nowMs: Int64) -> String? {
        guard var t = tracks[srcId], t.phase == .awaitingAck || t.phase == .fallback else { return nil }
        if ok == 1 {
            t.phase = .saved
            tracks[srcId] = t
            return Self.line(src: srcId, label: t.label, result: "ok")
        }
        t.phase = listFull ? .stayMute : .fallback
        if !listFull { t.lastOp3Ms = nowMs }
        tracks[srcId] = t
        return Self.line(src: srcId, label: t.label, result: "refused")
    }

    /// Undo: forget the track. The caller sends op 4 with this src id.
    public mutating func undo(_ srcId: Int) {
        tracks[srcId] = nil
    }

    /// The same device came back under `srcId` after an address change. Op 3 is sent on the
    /// saved-ignore path; this row waits for that FILTER_ACK and does not send a second one.
    /// Returns false when op 3 is already waiting or saved.
    public mutating func adopt(_ srcId: Int) -> Bool {
        var row = tracks[srcId] ?? Track()
        if row.phase == .saved || row.phase == .awaitingAck { return false }
        row.phase = .awaitingAck
        if row.label.isEmpty { row.label = "-" }
        tracks[srcId] = row
        return true
    }

    /// The op 3 frame did not go out. A first send can be tried again; a retry is not consumed.
    public mutating func revert(_ srcId: Int) {
        guard var t = tracks[srcId] else { return }
        if t.phase == .awaitingAck {
            t.phase = .watching
            t.count = 0
        } else if t.phase == .fallback {
            t.lastOp3Ms = 0
        }
        tracks[srcId] = t
    }
}
