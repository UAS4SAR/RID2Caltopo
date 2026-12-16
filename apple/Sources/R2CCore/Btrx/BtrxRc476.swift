import Foundation

/// Build 476. When one candidate clearly wins the 475 matcher, carry the quiet
/// source's label, colour, instance, and logical track onto the new address.
public enum BtrxRc476 {
    public static let winMargin = 0.15

    public struct MatchInfo: Equatable, Sendable {
        public var name: String?
        public var serial: String?
        public var modelText: String?
        public var appearance: Int?
        public var category: String
        public var uuids: Set<Int>
        public var continuity: Int?
        public init(name: String? = nil, serial: String? = nil, modelText: String? = nil,
                    appearance: Int? = nil, category: String = BtrxCategory.unknown,
                    uuids: Set<Int> = [], continuity: Int? = nil) {
            self.name = name
            self.serial = serial
            self.modelText = modelText
            self.appearance = appearance
            self.category = category
            self.uuids = uuids
            self.continuity = continuity
        }
    }

    public struct MuteContext: Equatable, Sendable {
        public var userMutedSrc: Set<Int>
        public var tempAudibleSrc: Set<Int>
        public var pinpointSrc: Int
        public init(userMutedSrc: Set<Int> = [], tempAudibleSrc: Set<Int> = [], pinpointSrc: Int = 0) {
            self.userMutedSrc = userMutedSrc
            self.tempAudibleSrc = tempAudibleSrc
            self.pinpointSrc = pinpointSrc
        }
    }

    public struct Carry: Equatable, Sendable {
        public var oldKey: UInt64
        public var newKey: UInt64
        public var oldSrc: Int
        public var newSrc: Int
        public var label: String
        public var logicalId: Int
        public var rgb: Int
        public var instance: Int
        public var score: Double
    }

    public struct Step: Equatable, Sendable {
        public var logs: [String]
        public var fresh: [Carry]
        public var focusKey: UInt64
        public var pinpointSrc: Int
        public var carries: [Carry]
        public var revived: Set<UInt64>
        public var alias: [UInt64: UInt64] { Dictionary(uniqueKeysWithValues: carries.map { ($0.oldKey, $0.newKey) }) }
    }

    public static func info(_ source: BtrxBearingSource, device: BtrxDeviceInfo?) -> MatchInfo {
        let continuity = device?.manufacturers.first { $0.companyId == 0x004C }?.continuityType
        return MatchInfo(
            name: clean(device?.name),
            serial: clean(device?.serialNumber),
            modelText: clean(device?.modelNumber),
            appearance: device?.appearance,
            category: BtrxCategory.of(appearance: device?.appearance, uuids: BtrxCategory.uuids(device), devClass: source.devClass),
            uuids: BtrxCategory.uuids(device),
            continuity: continuity
        )
    }

    public static func conflicts(_ quiet: MatchInfo?, _ candidate: MatchInfo?) -> Bool {
        guard let quiet, let candidate else { return false }
        if differ(quiet.name, candidate.name) { return true }
        if differ(quiet.serial, candidate.serial) { return true }
        if differ(quiet.modelText, candidate.modelText) { return true }
        if let a = quiet.appearance, let b = candidate.appearance, a != b { return true }
        if quiet.category != BtrxCategory.unknown && candidate.category != BtrxCategory.unknown &&
            quiet.category != candidate.category { return true }
        let left = uuidKind(quiet.uuids)
        let right = uuidKind(candidate.uuids)
        return left != nil && right != nil && left != right
    }

    public static func remapIds(_ ids: [UInt64], alias: [UInt64: UInt64]) -> [UInt64] {
        var next = ids
        for _ in 0..<4 {
            let mapped = next.map { alias[$0] ?? $0 }
            if mapped == next { return distinct(mapped) }
            next = mapped
        }
        return distinct(next)
    }

    /// Copies label, colour, instance, and logical id onto the new address.
    /// The old address is superseded until it is heard again.
    public static func apply(_ sources: inout [BtrxBearingSource], carries: [Carry], revived: Set<UInt64>) {
        if carries.isEmpty { return }
        // Build 494: last wins, like Android associateBy; two quiet sources can carry to the same new address.
        let byNew = Dictionary(carries.map { ($0.newKey, $0) }, uniquingKeysWith: { _, new in new })
        let hidden = Set(carries.map(\.oldKey)).subtracting(revived)
        for i in sources.indices {
            if let carry = byNew[sources[i].key] {
                sources[i].logicalId = carry.logicalId
                sources[i].rgb = UInt32(carry.rgb)
                sources[i].instance = carry.instance
                sources[i].shortLabel = carry.label
            } else if hidden.contains(sources[i].key) {
                sources[i].linkState = BtrxIdentText.linkSuperseded
            }
        }
    }

    public final class Book: @unchecked Sendable {
        private var carries: [UInt64: Carry] = [:]
        private var carryOrder: [UInt64] = []
        private var revived = Set<UInt64>()
        private var evalSig: [UInt64: String] = [:]
        private var ambSig: [UInt64: String] = [:]
        private let lock = NSLock()

        public init() {}

        public func tick(
            sources: [BtrxBearingSource], nowUs: Int64, focusKey: UInt64, pinpointSrc: Int,
            userMutedSrc: Set<Int> = [], tempAudibleKeys: Set<UInt64> = [],
            blockedKeys: Set<UInt64> = [], info: [UInt64: MatchInfo] = [:],
            recent: [UInt64: [Int]] = [:]
        ) -> Step {
            lock.lock(); defer { lock.unlock() }
            var logs: [String] = []
            var fresh: [Carry] = []
            for key in carryOrder {
                guard let carry = carries[key], let old = sources.first(where: { $0.key == carry.oldKey }) else { continue }
                let age = BtrxRc34.ageMs(nowUs: nowUs, thenUs: old.lastHeardUs)
                if age <= BtrxRc34.dropMs && revived.insert(carry.oldKey).inserted {
                    logs.append("BBROTATE revive quiet=\(carry.label)")
                }
            }
            var focus = focusKey
            var pin = pinpointSrc
            for quiet in sources {
                if carries[quiet.key] != nil { continue }
                if quiet.superseded && !revived.contains(quiet.key) { continue }
                let age = BtrxRc34.ageMs(nowUs: nowUs, thenUs: quiet.lastHeardUs)
                if age <= BtrxRc34.dropMs {
                    evalSig.removeValue(forKey: quiet.key)
                    ambSig.removeValue(forKey: quiet.key)
                    continue
                }
                if quiet.srcId != 0 && userMutedSrc.contains(quiet.srcId) { continue }
                let considered = BtrxRc475.consider(
                    quiet, sources, nowUs: nowUs, recent: recent, blocked: blockedKeys, tempAudible: tempAudibleKeys
                ) { a, b in conflicts(info[a.key], info[b.key]) }
                let sig = quiet.uiName + "|\(considered.candidates.count)|" +
                    (considered.candidates.first?.label ?? "-") + "|\(considered.rejects)"
                if evalSig[quiet.key] != sig {
                    evalSig[quiet.key] = sig
                    logs.append(considered.line)
                }
                let ranked = considered.candidates
                if ranked.isEmpty { continue }
                let best = ranked[0]
                if ranked.count > 1 && best.score - ranked[1].score < winMargin {
                    let amb = "\(quiet.uiName)|\(ranked.count)|\(fmt(best.score))|\(fmt(ranked[1].score))"
                    if ambSig[quiet.key] != amb {
                        ambSig[quiet.key] = amb
                        logs.append("BBROTATE ambiguous quiet=\(quiet.uiName) n=\(ranked.count) best_score=\(fmt(best.score)) second_score=\(fmt(ranked[1].score))")
                    }
                    continue
                }
                guard let target = sources.first(where: { $0.key == best.key }) else { continue }
                // Build 494: one quiet source per new address.
                if carries.values.contains(where: { $0.newKey == target.key }) { continue }
                let logical = quiet.logicalId != 0 ? quiet.logicalId : (quiet.srcId != 0 ? quiet.srcId : Int(truncatingIfNeeded: quiet.key))
                let carry = Carry(
                    oldKey: quiet.key, newKey: target.key, oldSrc: quiet.srcId, newSrc: target.srcId,
                    label: quiet.uiName, logicalId: logical, rgb: Int(quiet.rgb), instance: quiet.instance, score: best.score
                )
                if carries[quiet.key] == nil { carryOrder.append(quiet.key) }
                carries[quiet.key] = carry
                fresh.append(carry)
                logs.append("BBROTATE merge quiet=\(quiet.uiName) to=\(target.uiName) score=\(fmt(best.score))")
                if focus == quiet.key { focus = target.key }
                if pin != 0 && pin == quiet.srcId { pin = target.srcId }
            }
            let all = carryOrder.compactMap { carries[$0] }
            return Step(logs: logs, fresh: fresh, focusKey: focus, pinpointSrc: pin, carries: all, revived: revived)
        }
    }

    /// A faulting HEALTH stays until a later healthy HEALTH, or until port-board
    /// evidence after that HEALTH. Starboard-only RSSI does not clear it.
    public final class Cable: @unchecked Sendable {
        private var faultAtMs: Int64?
        private var cleared = false
        private let lock = NSLock()

        public init() {}

        public var liveClear: Bool {
            lock.lock(); defer { lock.unlock() }
            return faultAtMs != nil && cleared
        }

        public func onHealth(portMissing: Bool, linkAgeS: Int?, nowMs: Int64) {
            lock.lock(); defer { lock.unlock() }
            let bad = portMissing || (linkAgeS != nil && linkAgeS! > BtrxReadiness.cableStaleS)
            if !bad {
                faultAtMs = nil
                cleared = false
                return
            }
            if faultAtMs != nowMs {
                faultAtMs = nowMs
                cleared = false
            }
        }

        public func onSrcReport(portRssi: Bool, portSilent: Bool, nowMs: Int64) -> String? {
            if !portRssi || portSilent { return nil }
            return evidence("src_report_port", nowMs)
        }

        public func onOrient(nowMs: Int64) -> String? { evidence("orient", nowMs) }

        private func evidence(_ by: String, _ nowMs: Int64) -> String? {
            lock.lock(); defer { lock.unlock() }
            guard let at = faultAtMs, !cleared, nowMs >= at else { return nil }
            cleared = true
            let since = max(0, (nowMs - at) / 1000)
            return "BBCABLE clear by=\(by) since_health_s=\(since)"
        }
    }

    private static func uuidKind(_ uuids: Set<Int>) -> String? {
        if uuids.contains(BtrxCategory.uuidHearingAccess) || uuids.contains(BtrxCategory.uuidAsha) {
            return BtrxCategory.hearing
        }
        return nil
    }

    private static func clean(_ s: String?) -> String? {
        let t = s?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return t.isEmpty ? nil : t
    }

    private static func differ(_ a: String?, _ b: String?) -> Bool {
        guard let left = clean(a), let right = clean(b) else { return false }
        return left != right
    }

    private static func distinct(_ ids: [UInt64]) -> [UInt64] {
        var seen = Set<UInt64>()
        return ids.filter { seen.insert($0).inserted }
    }

    private static func fmt(_ v: Double) -> String {
        var text = String(format: "%.2f", locale: Locale(identifier: "en_US_POSIX"), v)
        while text.hasSuffix("0") { text.removeLast() }
        if text.hasSuffix(".") { text.removeLast() }
        return text
    }
}
