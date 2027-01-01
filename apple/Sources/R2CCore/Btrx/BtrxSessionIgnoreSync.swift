import Foundation
#if canImport(R2CCoreFFI)
import R2CCoreFFI
#endif

/// Pod session-ignore batching and sync (build 0x0120). Pure state machine.
public final class BtrxSessionIgnoreSync {
    public enum PodSync: Sendable { case supported, appOnly, portMismatch }
    public enum EntryState: Sendable { case pendingAdd, held, pendingRemove, awaitHeard }

    public struct Addr: Equatable, Sendable {
        public var type: Int
        public var mac: [UInt8]
        public init(type: Int, mac: [UInt8]) { self.type = type; self.mac = mac }
    }

    public struct Entry: Sendable {
        public var srcId: Int
        public var addr: Addr
        public var expiresAtMs: Int64
        public var state: EntryState
        public var ackAtMs: Int64
    }

    public struct Batch: Equatable, Sendable {
        public var op: Int
        public var batchSeq: Int
        public var ids: [Int]
        public var ttlMin: Int
        public var sentAtMs: Int64
        public var attempts: Int
        public var voRemove: Bool
    }

    public struct OutFrame: Equatable, Sendable {
        public var op: Int
        public var batchSeq: Int
        public var ttlMin: Int
        public var ids: [Int]
        public var voRemove: Bool
    }

    public static let ttlMs: Int64 = 15 * 60_000
    public static let batchDelayMs: Int64 = 1_000
    public static let retryMs: Int64 = 3_000
    public static let maxSends = 3

    private var rust: R2cSessionIgnore?

    private func rustOrNil() -> R2cSessionIgnore? {
        guard CoreFlags.btrxProtocol else { return nil }
        if rust == nil { rust = R2cNative.newSessionIgnore() }
        return rust
    }

    private var storedPodSync: PodSync = .appOnly
    private var storedMismatchText: String?

    public var podSync: PodSync {
        switch rustOrNil()?.podSync() {
        case "SUPPORTED": return .supported
        case "PORT_MISMATCH": return .portMismatch
        case "APP_ONLY": return .appOnly
        default: return storedPodSync
        }
    }

    public var mismatchText: String? {
        rustOrNil()?.mismatchText() ?? storedMismatchText
    }

    private var desired: [Int: Entry] = [:]
    private var held: [Int: Entry] = [:]
    private var inflight: Batch?
    private var nextSeq = 1
    private var lastAddQueuedMs: Int64 = 0
    private var backoffUntilMs: Int64 = 0
    private var sawHealth = false
    private var firstHealthCleared = false
    private var logs: [String] = []
    private var frameTimes: [Int64] = []
    private var lastSessFrameMs: Int64 = 0
    private var pendingClear = false
    private var pendingVoRemove = false
    private var pendingResend: Batch?

    public init() {}

    public func reset() {
        desired.removeAll(); held.removeAll(); inflight = nil
        nextSeq = 1; lastAddQueuedMs = 0; backoffUntilMs = 0
        sawHealth = false; firstHealthCleared = false
        logs.removeAll(); frameTimes.removeAll(); lastSessFrameMs = 0
        pendingClear = false; pendingVoRemove = false; pendingResend = nil
        storedPodSync = .appOnly; storedMismatchText = nil
        rustOrNil()?.reset()
    }

    public func noteBuild(buildHash: Int?, healthLen: Int, portBuild: Int?) {
        if let rust = rustOrNil() {
            rust.noteBuild(buildHash: buildHash.map { UInt16(truncatingIfNeeded: $0) }, healthLen: UInt32(healthLen), portBuild: portBuild.map { UInt16(truncatingIfNeeded: $0) })
            return
        }
        let supported = BtrxProtocol.sessionIgnoreSupported(buildHash) && healthLen >= BtrxProtocol.healthSessLen
        let mismatch = supported && (portBuild ?? 0) != 0 && (portBuild ?? 0) < BtrxProtocol.buildSessionIgnore
        storedPodSync = mismatch ? .portMismatch : (supported ? .supported : .appOnly)
        storedMismatchText = mismatch ? "Update both Drone Pod boards to use searcher filtering on the pod" : nil
    }

    public func queueAdd(srcId: Int, addr: Addr, nowMs: Int64, remainingMs: Int64 = BtrxSessionIgnoreSync.ttlMs) {
        if let rust = rustOrNil() {
            rust.queueAdd(srcId: UInt16(truncatingIfNeeded: srcId), addrType: UInt8(truncatingIfNeeded: addr.type), mac: Data(addr.mac), nowMs: nowMs, remainingMs: remainingMs)
            return
        }
        guard srcId != 0 else { return }
        desired[srcId] = Entry(srcId: srcId, addr: addr, expiresAtMs: nowMs + remainingMs, state: .pendingAdd, ackAtMs: 0)
        lastAddQueuedMs = nowMs
        trimDesired()
    }

    public func queueRemove(srcId: Int, vo: Bool = false) {
        if let rust = rustOrNil() {
            rust.queueRemove(srcId: UInt16(truncatingIfNeeded: srcId), vo: vo)
            return
        }
        guard srcId != 0 else { return }
        let addr = desired[srcId]?.addr ?? held[srcId]?.addr ?? Addr(type: 0, mac: [UInt8](repeating: 0, count: 6))
        desired[srcId] = Entry(srcId: srcId, addr: addr, expiresAtMs: 0, state: .pendingRemove, ackAtMs: 0)
        if vo { pendingVoRemove = true }
    }

    public func queueClear() {
        if let rust = rustOrNil() { rust.queueClear(); return }
        desired.removeAll()
        pendingClear = true
    }

    public func noteHeard(srcId: Int, nowMs: Int64) {
        if let rust = rustOrNil() {
            rust.noteHeard(srcId: UInt16(truncatingIfNeeded: srcId), nowMs: nowMs)
            return
        }
        if var d = desired[srcId], d.state == .awaitHeard {
            d.state = .pendingAdd
            desired[srcId] = d
            lastAddQueuedMs = nowMs
        }
        if let h = held[srcId], h.ackAtMs != 0, nowMs - h.ackAtMs > 3_000 {
            desired[srcId]?.state = .pendingAdd
            lastAddQueuedMs = nowMs
        }
    }

    public func noteSrcReport(ids: [Int], nowMs: Int64) {
        for id in ids { noteHeard(srcId: id, nowMs: nowMs) }
    }

    public func onPodRestart() {
        if let rust = rustOrNil() { rust.onPodRestart(); return }
        held.removeAll()
        inflight = nil
        for (id, var e) in desired where e.state != .pendingRemove {
            e.state = .awaitHeard
            desired[id] = e
        }
    }

    public func onHealth(_ session: BtrxProtocol.HealthSession?, nowMs: Int64) {
        if let rust = rustOrNil() {
            guard let session else { return }
            rust.onHealth(gen: UInt16(truncatingIfNeeded: session.gen), count: UInt16(truncatingIfNeeded: session.count), crc: UInt16(truncatingIfNeeded: session.crc), nowMs: nowMs)
            return
        }
        guard let session else { return }
        if !sawHealth {
            sawHealth = true
            if session.count > 0 && desired.isEmpty && !firstHealthCleared {
                pendingClear = true
                firstHealthCleared = true
            }
        }
        if session.gen == 0 && session.count == 0 && !held.isEmpty { onPodRestart() }
        if inflight == nil && (session.count != held.count || session.crc != expectedCrc()) {
            dropExpired(nowMs)
            for (id, var e) in held {
                e.state = .awaitHeard
                desired[id] = e
            }
        }
    }

    public func onAck(_ ack: BtrxRc37Wire.SessionIgnoreAck, nowMs: Int64) {
        if let rust = rustOrNil() {
            rust.onAck(op: UInt8(truncatingIfNeeded: ack.op), batchSeq: UInt8(truncatingIfNeeded: ack.batchSeq), ok: UInt8(truncatingIfNeeded: ack.ok), total: UInt16(truncatingIfNeeded: ack.total), crc: UInt16(truncatingIfNeeded: ack.crc16), sessGen: UInt16(truncatingIfNeeded: ack.sessGen), nowMs: nowMs)
            return
        }
        guard let batch = inflight, ack.batchSeq == batch.batchSeq, ack.op == batch.op else { return }
        inflight = nil
        if ack.ok == 0 {
            logs.append("BBSESS refused op=\(ack.op) seq=\(ack.batchSeq)")
            return
        }
        switch batch.op {
        case BtrxRc37Wire.sessOpClear:
            held.removeAll(); pendingClear = false
        case BtrxRc37Wire.sessOpRemove:
            for id in batch.ids { held.removeValue(forKey: id); desired.removeValue(forKey: id) }
        default:
            if batch.op == BtrxRc37Wire.sessOpReplace { held.removeAll() }
            for id in batch.ids {
                guard var e = desired[id] else { continue }
                e.state = .held
                e.ackAtMs = nowMs
                e.expiresAtMs = nowMs + Int64(batch.ttlMin) * 60_000
                desired[id] = e
                held[id] = e
            }
        }
    }

    public func tick(nowMs: Int64, muteFramesInWindow: Int, maxIds: Int = BtrxRc37Wire.sessMaxIds) -> OutFrame? {
        if let rust = rustOrNil() {
            guard let frame = rust.tick(nowMs: nowMs, muteFramesInWindow: UInt32(muteFramesInWindow), maxIds: UInt32(maxIds)) else { return nil }
            return OutFrame(op: Int(frame.op), batchSeq: Int(frame.batchSeq), ttlMin: Int(frame.ttlMin), ids: frame.ids.map { Int($0) }, voRemove: frame.voRemove)
        }
        dropExpired(nowMs)
        retryOrTimeout(nowMs)
        if let resend = takeResend() { return resend }
        if inflight != nil { return nil }
        if nowMs < backoffUntilMs { return nil }
        if storedPodSync != .supported { return nil }
        frameTimes.removeAll { nowMs - $0 >= 1_000 }
        if muteFramesInWindow + frameTimes.count >= 4 { return nil }
        if !pendingVoRemove && lastSessFrameMs != 0 && nowMs - lastSessFrameMs < 1_000 { return nil }
        guard let frame = nextFrame(nowMs, maxIds) else { return nil }
        inflight = Batch(op: frame.op, batchSeq: frame.batchSeq, ids: frame.ids, ttlMin: frame.ttlMin, sentAtMs: nowMs, attempts: 1, voRemove: frame.voRemove)
        frameTimes.append(nowMs)
        lastSessFrameMs = nowMs
        pendingVoRemove = false
        return frame
    }

    public func takeResend() -> OutFrame? {
        guard let b = pendingResend else { return nil }
        pendingResend = nil
        return OutFrame(op: b.op, batchSeq: b.batchSeq, ttlMin: b.ttlMin, ids: b.ids, voRemove: b.voRemove)
    }

    public func takeLogs() -> [String] {
        if let rust = rustOrNil() { return rust.takeLogs() }
        let out = logs
        logs.removeAll()
        return out
    }

    public func heldIds() -> Set<Int> {
        if let rust = rustOrNil() { return Set(rust.heldIds().map { Int($0) }) }
        return Set(held.keys)
    }

    private func nextFrame(_ nowMs: Int64, _ maxIds: Int) -> OutFrame? {
        let cap = min(BtrxRc37Wire.sessMaxIds, max(0, maxIds))
        if pendingClear { return OutFrame(op: BtrxRc37Wire.sessOpClear, batchSeq: takeSeq(), ttlMin: 0, ids: [], voRemove: false) }
        let removes = desired.values.filter { $0.state == .pendingRemove }.map(\.srcId)
        if !removes.isEmpty {
            return OutFrame(op: BtrxRc37Wire.sessOpRemove, batchSeq: takeSeq(), ttlMin: 0, ids: Array(removes.prefix(cap)), voRemove: pendingVoRemove)
        }
        let adds = desired.values.filter { $0.state == .pendingAdd }
        if adds.isEmpty { return nil }
        if nowMs - lastAddQueuedMs < Self.batchDelayMs && adds.count < cap { return nil }
        let ttl = ttlMin(adds[0], nowMs)
        let group = adds.filter { ttlMin($0, nowMs) == ttl }.prefix(cap)
        return OutFrame(op: BtrxRc37Wire.sessOpAdd, batchSeq: takeSeq(), ttlMin: ttl, ids: group.map(\.srcId), voRemove: false)
    }

    private func retryOrTimeout(_ nowMs: Int64) {
        guard var batch = inflight else { return }
        if nowMs - batch.sentAtMs < Self.retryMs { return }
        if batch.attempts < Self.maxSends {
            batch.sentAtMs = nowMs
            batch.attempts += 1
            inflight = batch
            pendingResend = batch
            return
        }
        logs.append("BBSESS timeout")
        inflight = nil
        backoffUntilMs = nowMs + 10_000
        for id in batch.ids {
            if var e = desired[id], e.state != .pendingRemove {
                e.state = .pendingAdd
                desired[id] = e
            }
        }
    }

    private func dropExpired(_ nowMs: Int64) {
        for (id, e) in held where e.expiresAtMs != 0 && nowMs >= e.expiresAtMs {
            held.removeValue(forKey: id)
            if desired[id]?.state == .held { desired.removeValue(forKey: id) }
        }
    }

    private func expectedCrc() -> Int {
        BtrxRc37Wire.sessionTableCrc(held.values.map { ($0.addr.type, $0.addr.mac) })
    }

    private func ttlMin(_ e: Entry, _ nowMs: Int64) -> Int {
        let remain = e.expiresAtMs - nowMs
        if remain >= Self.ttlMs - 1_000 { return BtrxRc37Wire.sessTtlMin }
        return max(1, Int(ceil(Double(remain) / 60_000.0)))
    }

    private func trimDesired() {
        while desired.count > BtrxRc37Wire.sessTableMax {
            guard let victim = desired.values.min(by: { ($0.expiresAtMs == 0 ? Int64.max : $0.expiresAtMs) < ($1.expiresAtMs == 0 ? Int64.max : $1.expiresAtMs) }) else { break }
            desired.removeValue(forKey: victim.srcId)
        }
    }

    private func takeSeq() -> Int {
        let s = nextSeq
        nextSeq = nextSeq >= 255 ? 1 : nextSeq + 1
        return s
    }
}
