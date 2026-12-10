import Foundation

/// Which app mutes the Drone Pod should hold (RC-30). Pure: the Desk Pod model sends the frames this plans.
/// Priority, then first-heard order: own aircraft, then the user's mutes, then launch-site auto mutes.
/// A rotation link follows the device's current src id (op 2 on the old id).
public enum BtrxPodMuteSync {
    public static let POD_MUTE_LIMIT_MAX = 32
    public static let POD_MUTE_LIMIT_LEGACY = 8
    /// First HEALTH build_hash that keeps 32 mute slots. 8 at or below 0x010F, and when the build is unknown.
    public static let MUTE32_FIRST_BUILD = 0x0110
    /// Legacy cap. The planner uses ``muteLimit(buildHash:)`` per paired pod.
    public static let limit = POD_MUTE_LIMIT_LEGACY

    public static func muteLimit(buildHash: Int?) -> Int {
        guard let buildHash, buildHash >= MUTE32_FIRST_BUILD /* 0x0110 */ else { return POD_MUTE_LIMIT_LEGACY }
        return POD_MUTE_LIMIT_MAX
    }

    /// Number to show the user. 32 from 0x0110, 8 when the build is known and older,
    /// and nil when the build is unknown (the planner still uses 8).
    public static func shownLimit(buildHash: Int?) -> Int? {
        guard let buildHash else { return nil }
        return buildHash >= MUTE32_FIRST_BUILD ? POD_MUTE_LIMIT_MAX : POD_MUTE_LIMIT_LEGACY
    }
    public static let maxPerSecond = 4
    public static let goneMs: Int64 = 120_000
    public static let graceMs: Int64 = 3_000
    public static let confirmHits = 2
    public static let noMuteFrames = 5

    public static let prioOwn = "own"
    public static let prioRow = "row"
    public static let prioUser = "user"
    public static let prioRule = "rule"
    public static let prioLaunch = "launch"
    /// Own aircraft: a "DJI " name whose launch RSSI is the strongest and at least this loud.
    public static let djiOwnRssi = -50

    public static let reasonNew = "new"
    public static let reasonResend = "resend"
    public static let reasonReconnect = "reconnect"
    public static let reasonPodRestart = "pod_restart"
    public static let reasonUnmute = "unmute"
    public static let reasonGone = "gone"
    public static let reasonLink = "link"

    public static func notTaken(_ label: String) -> String { "Drone Pod did not take the mute for \(label)." }
    public static func noMutes(_ n: Int) -> String { "Drone Pod reports no mutes; the app is still muting \(n) source(s)." }
    /// `limit` nil omits the number (build not known yet).
    public static func overflow(_ n: Int, limit: Int? = nil) -> String {
        let full = limit.map { "Drone Pod mute list full (\($0))" } ?? "Drone Pod mute list full"
        return "\(full): \(n) lower-priority source(s) muted in the app only."
    }

    public static func sendLog(op: String, srcId: Int, label: String, prio: String, reason: String) -> String {
        "BBMUTE send op=\(op) src=\(srcId) label=\(label) prio=\(prio) reason=\(reason)"
    }

    /// One source the snapshot still knows. `prio` nil = heard, not a desired mute.
    public struct Source: Equatable, Sendable {
        public var srcId: Int
        public var logicalId: Int
        public var label: String
        public var ageMs: Int64
        public var firstHeardUs: Int64
        public var prio: String?
        /// Latest RSSI. Row and rule slots keep the louder sources. -128 when unknown.
        public var rssiDbm: Int
        public init(srcId: Int, logicalId: Int, label: String, ageMs: Int64, firstHeardUs: Int64, prio: String?, rssiDbm: Int = -128) {
            self.srcId = srcId; self.logicalId = logicalId; self.label = label
            self.ageMs = ageMs; self.firstHeardUs = firstHeardUs; self.prio = prio; self.rssiDbm = rssiDbm
        }
    }

    public struct Send: Equatable, Sendable {
        public var op: Int
        public var srcId: Int
        public var label: String
        public var prio: String
        public var reason: String
        public var opName: String {
            switch op {
            case 0: return "clear"
            case 2: return "remove"
            default: return "add"
            }
        }
        public var log: String {
            let lab = label.isEmpty ? "-" : label
            let pr = prio.isEmpty ? "-" : prio
            return BtrxPodMuteSync.sendLog(op: opName, srcId: srcId, label: lab, prio: pr, reason: reason)
        }
        public init(op: Int, srcId: Int, label: String, prio: String, reason: String) {
            self.op = op; self.srcId = srcId; self.label = label; self.prio = prio; self.reason = reason
        }
    }

    public struct Step: Equatable, Sendable {
        public var frames: [Send]
        public var logs: [String]
        public var warnings: [String]
        public init(frames: [Send], logs: [String], warnings: [String]) {
            self.frames = frames; self.logs = logs; self.warnings = warnings
        }
    }

    /// `kept` is the planner's desired set. `acked` is what MUTE_ACK says the pod holds.
    public struct Held: Equatable, Sendable {
        public var kept: Set<Int>
        public var acked: Set<Int>
        public init(kept: Set<Int>, acked: Set<Int>) { self.kept = kept; self.acked = acked }
    }

    /// Desired mutes in priority order, deduped by src id, capped at `limit`.
    public static func desired(_ sources: [Source], limit: Int = POD_MUTE_LIMIT_LEGACY) -> (kept: [Source], overflow: Int) {
        let ranked = sources.filter { $0.srcId != 0 && $0.prio != nil }.sorted { a, b in
            let pa = rank(a.prio), pb = rank(b.prio)
            if pa != pb { return pa < pb }
            if (a.prio == prioRow || a.prio == prioRule), a.rssiDbm != b.rssiDbm { return a.rssiDbm > b.rssiDbm }
            if a.firstHeardUs != b.firstHeardUs { return a.firstHeardUs < b.firstHeardUs }
            return a.srcId < b.srcId
        }
        var seen = Set<Int>()
        var unique: [Source] = []
        for s in ranked where seen.insert(s.srcId).inserted { unique.append(s) }
        let kept = Array(unique.prefix(limit))
        return (kept, max(0, unique.count - kept.count))
    }

    private static func rank(_ prio: String?) -> Int {
        switch prio {
        case prioOwn: return 0
        case prioRow: return 1
        case prioUser: return 2
        case prioRule: return 3
        default: return 4
        }
    }

    /// Own, then user, then launch-only. Superseded addresses are left out (the live src id carries the mute).
    /// Own is an ignored answer ("Own aircraft" or auto-resolved, and not own-cleared) or a muted own-suspect.
    /// A "Not mine" answer is own-cleared and not ignored, so it is never `prioOwn`. Undo of an auto-resolve
    /// un-ignores the source, which drops it from own the same way.
    /// `djiTelemetry` is true while a DJI aircraft is the active telemetry source.
    /// A source named "DJI " (the space is required) whose launch RSSI is the strongest and at least -50 dBm
    /// is own aircraft, even when the engine has not raised own-suspect.
    public static func classify(_ sources: [BtrxBearingSource], nowUs: Int64, answers: BtrxOwnAnswers,
                                userKeys: Set<UInt64>, userSrc: Set<Int>, userLogical: Set<Int>,
                                rowKeys: Set<UInt64> = [], rowSrc: Set<Int> = [], rowLogical: Set<Int> = [],
                                ruleKeys: Set<UInt64> = [], ruleSrc: Set<Int> = [], ruleLogical: Set<Int> = [],
                                djiTelemetry: Bool = false, blockedSrc: Set<Int> = []) -> [Source] {
        let djiIds = djiOwnIds(sources, telemetry: djiTelemetry)
        return sources.filter { $0.srcId != 0 && !$0.superseded }.map { s in
            let user = userKeys.contains(s.key) || (s.srcId != 0 && userSrc.contains(s.srcId))
                || (s.logicalId != 0 && userLogical.contains(s.logicalId))
            let row = rowKeys.contains(s.key) || (s.srcId != 0 && rowSrc.contains(s.srcId))
                || (s.logicalId != 0 && rowLogical.contains(s.logicalId))
            let rule = ruleKeys.contains(s.key) || (s.srcId != 0 && ruleSrc.contains(s.srcId))
                || (s.logicalId != 0 && ruleLogical.contains(s.logicalId))
            let own = (answers.answered(s) && s.ignored && !s.ownCleared) || (s.ownSuspect && s.muted)
                || (djiIds.contains(s.srcId) && !s.ownCleared && !blockedSrc.contains(s.srcId))
            let prio: String? = own ? prioOwn : row ? prioRow : user ? prioUser : rule ? prioRule : (s.launch && s.muted && !user && !own && !row && !rule ? prioLaunch : nil)
            let age = max(Int64(0), (nowUs - s.lastHeardUs) / 1_000)
            return Source(srcId: s.srcId, logicalId: s.logicalId, label: s.uiName, ageMs: age, firstHeardUs: s.firstHeardUs,
                          prio: prio, rssiDbm: s.lastRssiDbm ?? -128)
        }
    }

    /// Launch / peak RSSI. -128 when the source has no reading.
    public static func launchRssi(_ s: BtrxBearingSource) -> Int {
        s.maxRssiDbm ?? s.lastRssiDbm ?? -128
    }

    /// Src ids that are this aircraft: "DJI " prefix, strongest launch RSSI, and that RSSI >= -50.
    public static func djiOwnIds(_ sources: [BtrxBearingSource], telemetry: Bool) -> Set<Int> {
        guard telemetry else { return [] }
        let ranked = sources.filter { $0.srcId != 0 && !$0.superseded }.map { (id: $0.srcId, name: $0.uiName, rssi: launchRssi($0)) }
        guard let best = ranked.map(\.rssi).max(), best >= djiOwnRssi else { return [] }
        return Set(ranked.filter { $0.name.hasPrefix("DJI ") && $0.rssi == best }.map(\.id))
    }
}

/// Diff, rate limit and take-checks. `push` at each bearing snapshot. `noteSession` arms reconnect or a pod restart;
/// the next `push` sends op 0, then the adds (so an adoption with no snapshot yet sends nothing).
public struct BtrxPodMutePlanner: Equatable, Sendable {
    private struct Applied: Equatable {
        var srcId: Int
        var label: String
        var prio: String
        var logicalId: Int
        var sentMs: Int64
        var resent: Bool
        var hits: Int
        var taken: Bool
        var notTaken: Bool
    }

    private var pending: [BtrxPodMuteSync.Send] = []
    private var sentAt: [Int64] = []
    private var applied: [Int: Applied] = [:]
    private var appliedOrder: [Int] = []
    private var desired: [BtrxPodMuteSync.Source] = []
    private var present: [BtrxPodMuteSync.Source] = []
    /// Pinpoint's source. It is not a desired mute, and a taken mute is removed. 0 = none.
    private var exemptSrc = 0
    private var removeAsked = Set<Int>()
    private var lastOverflow = -1
    private var clearStreak = 0
    private var noMutesResent = false
    private var noMutesWarned = false
    private var graceFromMs: Int64 = 0
    private var notTaken: [Int] = []
    private var notTakenLabel: [Int: String] = [:]
    private var sessionReason: String?
    private var firmwareLimit = BtrxPodMuteSync.POD_MUTE_LIMIT_LEGACY
    private var learnedLimit: Int?
    private var notedPod: UInt32 = 0
    private var notedBuild = Int.min
    /// HEALTH build_hash for the warning text. Nil until the build is known.
    private var capBuild: Int?

    /// Cap for this pod: firmware limit, lowered when the pod refuses an add before the list is full.
    private var limit: Int { learnedLimit.map { min(firmwareLimit, $0) } ?? firmwareLimit }

    public init() {}

    /// Per-pod mute cap from HEALTH. A new pod id or build clears a limit learned earlier in the session.
    public mutating func notePod(podId: UInt32, buildHash: Int?) {
        let build = buildHash ?? -1
        guard podId != notedPod || build != notedBuild else { return }
        notedPod = podId
        notedBuild = build
        learnedLimit = nil
        capBuild = buildHash
        firmwareLimit = BtrxPodMuteSync.muteLimit(buildHash: buildHash)
    }

    public var appliedIds: [Int] { appliedOrder.filter { applied[$0] != nil } }

    /// Forget what the pod was told. The next ``push`` sends op 0, then the desired adds, with `reason`.
    public mutating func noteSession(_ reason: String) {
        applied.removeAll(); appliedOrder.removeAll(); pending.removeAll(); sentAt.removeAll()
        clearStreak = 0; noMutesResent = false; noMutesWarned = false
        notTaken.removeAll(); notTakenLabel.removeAll()
        sessionReason = reason
    }

    /// Remember the set without queueing frames (the link is down; a later reset sends it).
    public mutating func remember(_ sources: [BtrxPodMuteSync.Source]) -> BtrxPodMuteSync.Step {
        present = sources.filter { $0.srcId != 0 }
        let pick = BtrxPodMuteSync.desired(visible(sources), limit: limit)
        desired = pick.kept
        var logs: [String] = []
        noteOverflow(pick.overflow, &logs)
        return BtrxPodMuteSync.Step(frames: [], logs: logs, warnings: warnings())
    }

    /// Scan dropped the app's session mutes. Install `sources` (the set after that drop),
    /// forget pending and applied adds, then op 0 and only what `sources` still desires.
    /// A cleared row is not re-added. Own aircraft, user, and launch stay when the caller kept them.
    public mutating func onScanMuteReset(nowMs: Int64, sources: [BtrxPodMuteSync.Source]) -> BtrxPodMuteSync.Step {
        present = sources.filter { $0.srcId != 0 }
        desired = BtrxPodMuteSync.desired(visible(sources), limit: limit).kept
        return onSessionReset(nowMs: nowMs, reason: "scan")
    }

    /// Scan op 0 using the set last installed by ``remember`` or ``onScanMuteReset(_:sources:)``.
    /// Pending and applied adds are dropped; only the current desired set is re-added.
    public mutating func onScanMuteReset(nowMs: Int64) -> BtrxPodMuteSync.Step {
        onSessionReset(nowMs: nowMs, reason: "scan")
    }

    /// Forget what the pod was told. Queue op 0, then the desired adds. `reason` is on the clear and each add.
    public mutating func onSessionReset(nowMs: Int64, reason: String) -> BtrxPodMuteSync.Step {
        applied.removeAll(); appliedOrder.removeAll(); pending.removeAll(); sentAt.removeAll()
        clearStreak = 0; noMutesResent = false; noMutesWarned = false
        notTaken.removeAll(); notTakenLabel.removeAll()
        graceFromMs = nowMs
        sessionReason = nil
        if exemptSrc != 0 { desired.removeAll { $0.srcId == exemptSrc } }
        pending.append(BtrxPodMuteSync.Send(op: BtrxProtocol.MUTE_CLEAR, srcId: 0, label: "-", prio: "-", reason: reason))
        for s in desired { pending.append(add(s, reason)) }
        var logs: [String] = []
        noteOverflow(BtrxPodMuteSync.desired(visible(present), limit: limit).overflow, &logs)
        return finish(nowMs, &logs)
    }

    /// A fingerprint link: the old id was a user mute, so the new id is muted the same way.
    public mutating func carryUserMute(srcId: Int, nowMs: Int64) -> BtrxPodMuteSync.Step {
        if srcId == 0 || srcId == exemptSrc { return BtrxPodMuteSync.Step(frames: [], logs: [], warnings: []) }
        if !desired.contains(where: { $0.srcId == srcId }) {
            desired.append(BtrxPodMuteSync.Source(srcId: srcId, logicalId: 0, label: "", ageMs: 0, firstHeardUs: 0, prio: BtrxPodMuteSync.prioUser))
        }
        if applied[srcId] == nil && !pending.contains(where: { $0.op == BtrxProtocol.MUTE_ADD && $0.srcId == srcId }) {
            pending.append(BtrxPodMuteSync.Send(op: BtrxProtocol.MUTE_ADD, srcId: srcId, label: "", prio: BtrxPodMuteSync.prioUser, reason: BtrxPodMuteSync.reasonLink))
        }
        var logs: [String] = []
        return finish(nowMs, &logs)
    }

    public mutating func push(nowMs: Int64, sources: [BtrxPodMuteSync.Source]) -> BtrxPodMuteSync.Step {
        present = sources.filter { $0.srcId != 0 }
        let pick = BtrxPodMuteSync.desired(visible(sources), limit: limit)
        desired = pick.kept
        var logs: [String] = []
        noteOverflow(pick.overflow, &logs)
        if let reason = sessionReason {
            sessionReason = nil
            graceFromMs = nowMs
            pending.append(BtrxPodMuteSync.Send(op: 0, srcId: 0, label: "-", prio: "-", reason: reason))
            for s in desired { pending.append(add(s, reason)) }
        } else {
            queueDiff()
        }
        return finish(nowMs, &logs)
    }

    /// Op 0 was just sent by Clear mutes. Forget the applied set and send the desired adds (`resend`).
    public mutating func onManualClear(nowMs: Int64) -> BtrxPodMuteSync.Step {
        applied.removeAll(); appliedOrder.removeAll(); pending.removeAll(); sentAt.removeAll()
        clearStreak = 0; noMutesResent = false; noMutesWarned = false
        notTaken.removeAll(); notTakenLabel.removeAll()
        graceFromMs = nowMs
        sessionReason = nil
        for s in desired { pending.append(add(s, BtrxPodMuteSync.reasonResend)) }
        var logs: [String] = []
        return finish(nowMs, &logs)
    }

    /// One STEER. `mutedBit` is flags bit 5. `fresh` are the target and extras with hits.
    public mutating func onSteer(nowMs: Int64, mutedBit: Bool, fresh: Set<Int>) -> BtrxPodMuteSync.Step {
        var logs: [String] = []
        if !applied.isEmpty && nowMs >= graceFromMs + BtrxPodMuteSync.graceMs {
            if mutedBit {
                clearStreak = 0
            } else {
                clearStreak += 1
                if clearStreak >= BtrxPodMuteSync.noMuteFrames && !noMutesResent {
                    clearStreak = 0
                    noMutesResent = true
                    noMutesWarned = true
                    logs.append("BBMUTE pod_no_mutes applied=\(applied.count)")
                    for id in appliedOrder {
                        guard let a = applied[id] else { continue }
                        pending.append(add(source(a), BtrxPodMuteSync.reasonResend))
                    }
                    graceFromMs = nowMs
                }
            }
            for id in appliedOrder {
                guard var a = applied[id] else { continue }
                noteTake(nowMs, &a, fresh.contains(a.srcId), &logs)
                applied[id] = a
            }
        }
        return finish(nowMs, &logs)
    }

    public func warnings() -> [String] {
        var out: [String] = []
        let overflow = BtrxPodMuteSync.desired(visible(present), limit: limit).overflow
        if overflow > 0 { out.append(BtrxPodMuteSync.overflow(overflow, limit: BtrxPodMuteSync.shownLimit(buildHash: capBuild))) }
        if noMutesWarned && !applied.isEmpty { out.append(BtrxPodMuteSync.noMutes(applied.count)) }
        for id in notTaken { if let label = notTakenLabel[id] { out.append(BtrxPodMuteSync.notTaken(label)) } }
        return out
    }

    private mutating func noteTake(_ nowMs: Int64, _ a: inout Applied, _ presentNow: Bool, _ logs: inout [String]) {
        if a.notTaken || a.taken || nowMs < a.sentMs + BtrxPodMuteSync.graceMs { return }
        if presentNow {
            a.hits += 1
            if a.hits < BtrxPodMuteSync.confirmHits { return }
            a.hits = 0
            if !a.resent {
                a.resent = true
                a.sentMs = nowMs
                graceFromMs = nowMs
                pending.append(add(source(a), BtrxPodMuteSync.reasonResend))
            } else {
                a.notTaken = true
                if !notTaken.contains(a.srcId) { notTaken.append(a.srcId) }
                notTakenLabel[a.srcId] = a.label.isEmpty ? String(a.srcId) : a.label
                logs.append("BBMUTE not_taken src=\(a.srcId)")
                noteLearnedLimit(&logs)
            }
        } else if a.hits == 0 {
            a.taken = true
            notTaken.removeAll { $0 == a.srcId }
            notTakenLabel.removeValue(forKey: a.srcId)
            logs.append("BBMUTE taken src=\(a.srcId)")
        }
    }

    /// A refused add while fewer than the current cap are taken means the pod's real cap is lower.
    /// Never raise a learned limit. ``notePod`` clears it when the pod or its build changes.
    private mutating func noteLearnedLimit(_ logs: inout [String]) {
        let takenNow = applied.values.filter(\.taken).count
        guard takenNow < limit else { return }
        let learned = max(1, takenNow)
        guard learnedLimit == nil || learned < learnedLimit! else { return }
        learnedLimit = learned
        logs.append("BBMUTE limit n=\(learned) learned=1")
    }

    public mutating func setExemptSrc(_ srcId: Int) { exemptSrc = srcId }

    public func keptIds() -> Set<Int> { Set(desired.map(\.srcId)) }

    /// True once when this push queued a MUTE_REMOVE for `srcId`.
    public mutating func takeRemove(_ srcId: Int) -> Bool { removeAsked.remove(srcId) != nil }

    /// Recompute desired from the last set after ``setExemptSrc``, and queue the diff.
    public mutating func rebaseExempt(nowMs: Int64) -> BtrxPodMuteSync.Step {
        let pick = BtrxPodMuteSync.desired(visible(present), limit: limit)
        desired = pick.kept
        var logs: [String] = []
        noteOverflow(pick.overflow, &logs)
        queueDiff()
        return finish(nowMs, &logs)
    }

    /// Same desired-set update as ``rebaseExempt``, without queueing frames (the link cannot send).
    public mutating func stageExempt() {
        desired = BtrxPodMuteSync.desired(visible(present), limit: limit).kept
    }

    private func visible(_ sources: [BtrxPodMuteSync.Source]) -> [BtrxPodMuteSync.Source] {
        guard exemptSrc != 0 else { return sources }
        return sources.map { s in
            guard s.srcId == exemptSrc else { return s }
            var copy = s
            copy.prio = nil
            return copy
        }
    }

    private mutating func queueDiff() {
        if exemptSrc != 0 {
            removeAsked.remove(exemptSrc)
            pending.removeAll { $0.srcId == exemptSrc && $0.op == BtrxProtocol.MUTE_ADD }
        }
        let want = Dictionary(uniqueKeysWithValues: desired.map { ($0.srcId, $0) })
        var removals: [BtrxPodMuteSync.Send] = []
        var silentTaken: [Applied] = []
        for id in appliedOrder {
            guard var a = applied[id] else { continue }
            if let row = want[a.srcId] {
                a.label = row.label
                a.prio = row.prio ?? a.prio
                a.logicalId = row.logicalId
                applied[id] = a
                continue
            }
            let reason = (exemptSrc != 0 && a.srcId == exemptSrc) ? BtrxPodMuteSync.reasonUnmute : removalReason(a)
            if a.taken && reason == BtrxPodMuteSync.reasonGone {
                silentTaken.append(a)
                continue
            }
            removals.append(BtrxPodMuteSync.Send(op: 2, srcId: a.srcId, label: a.label, prio: a.prio, reason: reason))
        }
        var adds: [BtrxPodMuteSync.Send] = []
        for s in desired where applied[s.srcId] == nil { adds.append(add(s, BtrxPodMuteSync.reasonNew)) }
        let spare = limit - (applied.count - removals.count)
        let mustEvict = max(0, adds.count - spare)
        if mustEvict > 0 {
            let victims = silentTaken.sorted { prioRank($0.prio) > prioRank($1.prio) }
            for a in victims.prefix(mustEvict) {
                removals.append(BtrxPodMuteSync.Send(op: 2, srcId: a.srcId, label: a.label, prio: a.prio, reason: BtrxPodMuteSync.reasonUnmute))
            }
        }
        var queued = Set(pending.map { "\($0.op):\($0.srcId)" })
        for f in removals {
            if f.op == BtrxProtocol.MUTE_REMOVE { removeAsked.insert(f.srcId) }
            if queued.insert("\(f.op):\(f.srcId)").inserted { pending.append(f) }
        }
        for f in adds where queued.insert("\(f.op):\(f.srcId)").inserted { pending.append(f) }
    }

    private func removalReason(_ a: Applied) -> String {
        if a.logicalId != 0 && desired.contains(where: { $0.logicalId == a.logicalId && $0.srcId != a.srcId }) {
            return BtrxPodMuteSync.reasonLink
        }
        guard let row = present.first(where: { $0.srcId == a.srcId }) else { return BtrxPodMuteSync.reasonGone }
        if row.ageMs > BtrxPodMuteSync.goneMs { return BtrxPodMuteSync.reasonGone }
        return BtrxPodMuteSync.reasonUnmute
    }

    private func prioRank(_ prio: String) -> Int {
        switch prio {
        case BtrxPodMuteSync.prioOwn: return 0
        case BtrxPodMuteSync.prioRow: return 1
        case BtrxPodMuteSync.prioUser: return 2
        case BtrxPodMuteSync.prioRule: return 3
        default: return 4
        }
    }

    private func add(_ s: BtrxPodMuteSync.Source, _ reason: String) -> BtrxPodMuteSync.Send {
        BtrxPodMuteSync.Send(op: 1, srcId: s.srcId, label: s.label, prio: s.prio ?? BtrxPodMuteSync.prioUser, reason: reason)
    }

    private func source(_ a: Applied) -> BtrxPodMuteSync.Source {
        BtrxPodMuteSync.Source(srcId: a.srcId, logicalId: a.logicalId, label: a.label, ageMs: 0, firstHeardUs: 0, prio: a.prio)
    }

    private mutating func noteOverflow(_ n: Int, _ logs: inout [String]) {
        if n == lastOverflow { return }
        let prev = lastOverflow
        lastOverflow = n
        if n > 0 || prev > 0 {
            let slots = n > 0 ? limit : 0
            logs.append("BBMUTE full n=\(slots) app_only=\(n)")
        }
    }

    private mutating func finish(_ nowMs: Int64, _ logs: inout [String]) -> BtrxPodMuteSync.Step {
        let frames = drain(nowMs)
        for f in frames {
            logs.append(f.log)
            switch f.op {
            case 1:
                let prev = applied[f.srcId]
                let logical = desired.first { $0.srcId == f.srcId }?.logicalId ?? prev?.logicalId ?? 0
                if prev == nil {
                    applied[f.srcId] = Applied(srcId: f.srcId, label: f.label, prio: f.prio, logicalId: logical, sentMs: nowMs,
                                               resent: false, hits: 0, taken: false, notTaken: false)
                    appliedOrder.append(f.srcId)
                } else if var a = prev {
                    a.sentMs = nowMs; a.hits = 0; a.label = f.label; a.prio = f.prio; a.logicalId = logical; a.taken = false
                    applied[f.srcId] = a
                }
                graceFromMs = nowMs
            case 2:
                applied.removeValue(forKey: f.srcId)
                appliedOrder.removeAll { $0 == f.srcId }
                notTaken.removeAll { $0 == f.srcId }
                notTakenLabel.removeValue(forKey: f.srcId)
            case 0:
                applied.removeAll(); appliedOrder.removeAll()
                notTaken.removeAll(); notTakenLabel.removeAll()
            default:
                break
            }
        }
        return BtrxPodMuteSync.Step(frames: frames, logs: logs, warnings: warnings())
    }

    private mutating func drain(_ nowMs: Int64) -> [BtrxPodMuteSync.Send] {
        while let first = sentAt.first, nowMs - first >= 1_000 { sentAt.removeFirst() }
        var out: [BtrxPodMuteSync.Send] = []
        while !pending.isEmpty && sentAt.count < BtrxPodMuteSync.maxPerSecond {
            out.append(pending.removeFirst())
            sentAt.append(nowMs)
        }
        return out
    }
}

/// Map, dialog, chip, banner and log label (RC-30).
public enum BtrxSourceLabel {
    public static let maxChars = 20

    public static func sanitize(_ raw: String) -> String {
        var chars: [Character] = []
        var pendingSpace = false
        for scalar in raw.trimmingCharacters(in: .whitespacesAndNewlines).unicodeScalars {
            if scalar.value < 0x20 || scalar.value == 0x7F { continue }
            if CharacterSet.whitespacesAndNewlines.contains(scalar) {
                pendingSpace = !chars.isEmpty
                continue
            }
            if pendingSpace { chars.append(" "); pendingSpace = false }
            chars.append(Character(scalar))
        }
        let collapsed = String(chars).trimmingCharacters(in: .whitespacesAndNewlines)
        if collapsed.count <= maxChars { return collapsed }
        return String(collapsed.prefix(maxChars)) + "…"
    }

    public static func base(_ s: BtrxBearingSource, advertised: String?) -> String {
        if let advertised {
            let named = sanitize(advertised)
            if !named.isEmpty { return named }
        }
        return s.displayName
    }

    /// Unique labels. Rank is by first heard among the sources in this call that share a base (superseded are not numbered).
    public static func assign(_ sources: [BtrxBearingSource], advertised: (BtrxBearingSource) -> String?) -> [UInt64: String] {
        let current = sources.filter { !$0.superseded }
        let bases = Dictionary(uniqueKeysWithValues: current.map { ($0.key, base($0, advertised: advertised($0))) })
        var rank: [UInt64: Int] = [:]
        let groups = Dictionary(grouping: current, by: { bases[$0.key] ?? "" })
        for group in groups.values {
            let ordered = group.sorted { a, b in a.firstHeardUs != b.firstHeardUs ? a.firstHeardUs < b.firstHeardUs : a.key < b.key }
            for (i, s) in ordered.enumerated() { rank[s.key] = i + 1 }
        }
        var out: [UInt64: String] = [:]
        for s in sources {
            let text = bases[s.key] ?? base(s, advertised: advertised(s))
            let n = rank[s.key] ?? 1
            out[s.key] = n <= 1 ? text : "\(text) #\(n)"
        }
        return out
    }
}

/// "Own aircraft" answered for the pilot when the match is clear. No pod saved-list op.
public enum BtrxOwnResolve {
    public static let companyDJI = 0x08AA
    public static let holdUs: Int64 = 120_000_000
    public static let noteMs: Int64 = 10_000
    public static let reasonName = "dji_name"
    public static let reasonCompany = "dji_company"
    public static let reasonHeld = "held_120s"

    public static func note(_ label: String) -> String { "Own aircraft muted automatically: \(label). Undo" }

    public static func reason(advertised: String?, companyId: Int, heldUs: Int64, blocked: Bool) -> String? {
        if blocked { return nil }
        let name = advertised?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if name.range(of: "^dji", options: [.regularExpression, .caseInsensitive]) != nil { return reasonName }
        if (companyId & 0xFFFF) == companyDJI { return reasonCompany }
        if heldUs >= holdUs { return reasonHeld }
        return nil
    }

    public static func log(_ shortId: String, _ reason: String) -> String { "BBOWN \(shortId) auto-resolved (\(reason))" }
    public static func dismissed(_ shortId: String) -> String { "BBOWN \(shortId) dismissed" }
}

public struct BtrxOwnAutoNote: Equatable, Sendable {
    public var key: UInt64
    public var srcId: Int
    public var shortId: String
    public var label: String
    public var untilWallMs: Int64
    public var text: String { BtrxOwnResolve.note(label) }
    public init(key: UInt64, srcId: Int, shortId: String, label: String, untilWallMs: Int64) {
        self.key = key; self.srcId = srcId; self.shortId = shortId; self.label = label; self.untilWallMs = untilWallMs
    }
}

/// "Show" on the launch chip: launch mutes except own aircraft and own-suspect sources.
public enum BtrxShowLaunch {
    public static func isOwn(_ s: BtrxBearingSource, answers: BtrxOwnAnswers) -> Bool {
        s.ownSuspect || answers.answered(s)
    }

    public static func eligible(_ sources: [BtrxBearingSource], answers: BtrxOwnAnswers) -> [BtrxBearingSource] {
        sources.filter { $0.launch && !$0.ignored && !isOwn($0, answers: answers) }
    }

    public static func unmuteKeys(_ sources: [BtrxBearingSource], answers: BtrxOwnAnswers) -> [UInt64] {
        eligible(sources, answers: answers).filter(\.muted).map(\.key)
    }

    /// Muted count, then how many Show is about.
    public static func counts(_ sources: [BtrxBearingSource], answers: BtrxOwnAnswers) -> (muted: Int, flagged: Int) {
        let rows = eligible(sources, answers: answers)
        return (rows.filter(\.muted).count, rows.count)
    }
}

/// Focus picker and "BTRX sources here": sources the map may already have faded.
public enum BtrxRecentSources {
    public static let heardUs: Int64 = 120_000_000
    public static let newUs: Int64 = 180_000_000
    public static let title = "Recent"

    public static func list(_ sources: [BtrxBearingSource], nowUs: Int64) -> [BtrxBearingSource] {
        sources.filter { s in
            !s.ignored && !s.superseded && (nowUs - s.lastHeardUs <= heardUs || nowUs - s.firstHeardUs <= newUs)
        }.sorted { a, b in
            if a.lastHeardUs != b.lastHeardUs { return a.lastHeardUs > b.lastHeardUs }
            return a.key < b.key
        }
    }

    public static func heard(nowUs: Int64, lastUs: Int64) -> (text: String, dimmed: Bool) {
        let s = max(Int64(0), (nowUs - lastUs) / 1_000_000)
        return ("heard \(s) s ago", s > 5)
    }
}

/// One sticky chip: the newest non-muted, non-own, non-launch source, for 60 s after it was last heard.
public enum BtrxNewSourceChip {
    public static let holdUs: Int64 = 60_000_000

    public struct Chip: Equatable, Sendable {
        public var key: UInt64
        public var label: String
        public var ageS: Int64
        public var text: String { "New: \(label) · \(ageS) s ago · Focus" }
        public init(key: UInt64, label: String, ageS: Int64) { self.key = key; self.label = label; self.ageS = ageS }
    }

    public static func pick(_ sources: [BtrxBearingSource], nowUs: Int64, dismissed: Set<UInt64>, focusKey: UInt64,
                            labelOf: (BtrxBearingSource) -> String) -> Chip? {
        let eligible = sources.filter { s in
            !BtrxRc34.treatSteerMutedBit(appAsked: s.muted, steerBit5: false, muteTableFull: false)
                && !s.ignored && !s.ownSuspect && !s.launch && !s.superseded
                && !dismissed.contains(s.key) && s.key != focusKey
                && nowUs - s.lastHeardUs <= holdUs
        }
        guard let newest = eligible.max(by: { a, b in
            if a.firstHeardUs != b.firstHeardUs { return a.firstHeardUs < b.firstHeardUs }
            return a.key < b.key
        }) else { return nil }
        let age = max(Int64(0), (nowUs - newest.lastHeardUs) / 1_000_000)
        return Chip(key: newest.key, label: labelOf(newest), ageS: age)
    }
}

/// Direction line for a focused source that has no valid estimate.
/// RC-34: a fresh ray (age at most DROP_MS) is a direction even with fewer than 8 reports.
/// The 8-report gate stays on the estimate only. After DROP_MS this returns nil.
public enum BtrxDirectionCue {
    /// Max age of a current direction, in seconds. RC-34 uses DROP_MS (8 s), not the old 30 s ray age.
    public static let rayMaxAgeS: Int64 = BtrxRc34.dropMs / 1_000
    public static let minEffective = 8.0
    /// Same sentence as the readiness `imu_roll` row for this mount and airborne state.
    public static func rollWarning(mountCalibrated: Bool?, airborne: Bool) -> String {
        BtrxReadiness.rollText(mountCalibrated: mountCalibrated, airborne: airborne)
    }

    public static func wrap180(_ deg: Double) -> Double {
        var x = deg.truncatingRemainder(dividingBy: 360)
        if x > 180 { x -= 360 }
        if x <= -180 { x += 360 }
        return x
    }

    public static func sector(_ rel: Double) -> String {
        let a = abs(rel)
        let left = rel < 0
        if a <= 22.5 { return "AHEAD" }
        if a >= 157.5 { return "BEHIND" }
        if a <= 67.5 { return left ? "LEFT-AHEAD" : "RIGHT-AHEAD" }
        if a < 112.5 { return left ? "LEFT" : "RIGHT" }
        return left ? "LEFT-BEHIND" : "RIGHT-BEHIND"
    }

    public static func needK(_ effective: Float) -> Int {
        let e = effective.isFinite ? Double(effective) : 0
        return max(1, Int(ceil(minEffective - e)))
    }

    /// Nil when `source` has a valid estimate (the estimate sentence stays) or the ray is past DROP_MS.
    public static func line(_ source: BtrxBearingSource, yawDeg: Double?, nowUs: Int64) -> String? {
        BtrxRc34.directionLine(source, yawDeg: yawDeg, nowUs: nowUs)
    }

    public static func cueField(_ source: BtrxBearingSource, yawDeg: Double?, nowUs: Int64, focused: Bool) -> String {
        if !focused { return "cue=\"-\"" }
        guard let text = line(source, yawDeg: yawDeg, nowUs: nowUs) else { return "cue=\"-\"" }
        return "cue=\"\(text)\""
    }
}

/// One BBDRAW line. Identical text on both platforms.
public enum BtrxBearingDrawLog {
    public static func line(_ source: BtrxBearingSource, label: String, focused: Bool, yawDeg: Double?,
                            rollDistrusted: Bool, nowUs: Int64) -> String {
        let posix = Locale(identifier: "en_US_POSIX")
        func fmt1(_ v: Double) -> String { String(format: "%.1f", locale: posix, v) }
        func fmt6(_ v: Double) -> String { String(format: "%.6f", locale: posix, v) }
        let ray = source.latestRay
        let rayField: String
        if let ray {
            let mirror = (ray.mirrorTrueDeg?.isFinite == true) ? fmt1(Double(ray.mirrorTrueDeg!)) : "-"
            rayField = "\(fmt1(Double(ray.centreTrueDeg)))/\(fmt1(Double(ray.halfWidthDeg)))/\(Int(Double(ray.lengthM).rounded()))/\(ray.ambiguous ? 1 : 0)/\(mirror)"
        } else {
            rayField = "-/-/-/-/-"
        }
        let est = source.estimate
        let maj = est.map { Int(Double($0.plusMinus2sM).rounded()) } ?? 0
        let minor = est.map { Int((Double(2 * $0.axisMinor1sM)).rounded()) } ?? 0
        let axis = est.map { Int(Double($0.axisMajorDeg).rounded()) } ?? 0
        let hdg = (yawDeg?.isFinite == true) ? fmt1(yawDeg!) : "-"
        let rssi = source.lastRssiDbm.map(String.init) ?? "-"
        let roll = rollDistrusted ? "distrusted" : "trusted"
        let cue = BtrxDirectionCue.cueField(source, yawDeg: yawDeg, nowUs: nowUs, focused: focused)
        let apex = ray.map { "\(fmt6($0.apexLat)) \(fmt6($0.apexLon))" } ?? "- -"
        let rayt = ray.map { String($0.tUs) } ?? "-"
        return "BBDRAW src=\(source.srcId) label=\(label) focus=\(focused ? 1 : 0) hdg=\(hdg) ray=\(rayField) apex=\(apex) rayt=\(rayt) est=\(est != nil ? 1 : 0) maj2s=\(maj) min2s=\(minor) axis=\(axis) eff=\(fmt1(Double(source.effectiveReports))) rssi=\(rssi) roll=\(roll) \(cue)"
    }

    /// `listen` `.ignore` drops the source from the map. `forLog` keeps the scan path so BBDRAW still records while cues are hidden.
    public static func included(_ source: BtrxBearingSource, focusKey: UInt64, nowUs: Int64? = nil, listen: BtrxListenMode = .scan, forLog: Bool = false) -> Bool {
        if !forLog && listen == .ignore { return false }
        if source.superseded { return false }
        if source.key == focusKey && focusKey != 0 { return true }
        if BtrxRc34.treatSteerMutedBit(appAsked: source.muted, steerBit5: false, muteTableFull: false) || source.ignored { return false }
        if source.estimate != nil { return true }
        guard let ray = source.latestRay else { return false }
        guard let nowUs else { return true }
        return BtrxRc34.rayVisible(ageUs: nowUs - ray.tUs)
    }
}

/// Heading line, 1 Hz, from the same place the yaw is fed to the layer.
public enum BtrxHeadingLog {
    public static func line(tMs: Int64, rawCamYawDeg: Double, yawTrueDeg: Double, stream: String) -> String {
        let posix = Locale(identifier: "en_US_POSIX")
        func fmt(_ v: Double) -> String { String(format: "%.3f", locale: posix, v) }
        return "BBHDG t_ms=\(tMs) raw_cam_yaw=\(fmt(rawCamYawDeg)) rule=cam_minus_90 yaw_true=\(fmt(yawTrueDeg)) stream=\(stream)"
    }
}
