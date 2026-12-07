import Foundation

/// STEER_MUTE ops 0-2 wait for MUTE_ACK on build 0x0111. Ops are idempotent.
/// Result 0 or 1 is success. Result 2 is refused. An evicted id is not held on the pod.
public final class BtrxMuteAckTrack {
    public struct Send: Equatable, Sendable {
        public let op: Int
        public let srcId: Int
        public init(op: Int, srcId: Int) { self.op = op; self.srcId = srcId }
    }

    final class Inflight {
        let op: Int
        let srcId: Int
        var sends: Int
        var sentAtMs: Int64
        init(op: Int, srcId: Int, sends: Int, sentAtMs: Int64) {
            self.op = op; self.srcId = srcId; self.sends = sends; self.sentAtMs = sentAtMs
        }
    }

    public static let retryMs: Int64 = 2_000
    public static let maxSends = 3

    private var inflight: [Inflight] = []
    private var held = Set<Int>()
    private var lowStreak = 0

    public init() {}

    public func heldIds() -> Set<Int> { held }
    public func inFlight() -> Bool { !inflight.isEmpty }

    public func resetHeld() {
        held.removeAll()
        inflight.removeAll()
        lowStreak = 0
    }

    public func noteSend(op: Int, srcId: Int, nowMs: Int64) {
        if let row = inflight.first(where: { $0.op == op && $0.srcId == srcId }) {
            row.sends += 1
            row.sentAtMs = nowMs
        } else {
            inflight.append(Inflight(op: op, srcId: srcId, sends: 1, sentAtMs: nowMs))
        }
    }

    /// Resends due now, and ops that have had 3 sends with no ack.
    public func due(nowMs: Int64) -> (resend: [Send], gaveUp: [Send]) {
        var resend: [Send] = []
        var gaveUp: [Send] = []
        var keep: [Inflight] = []
        for row in inflight {
            if nowMs - row.sentAtMs < Self.retryMs {
                keep.append(row)
                continue
            }
            if row.sends >= Self.maxSends { gaveUp.append(Send(op: row.op, srcId: row.srcId)) }
            else {
                resend.append(Send(op: row.op, srcId: row.srcId))
                keep.append(row)
            }
        }
        inflight = keep
        return (resend, gaveUp)
    }

    public func onAck(_ ack: BtrxRc37Wire.MuteAck) -> String? {
        inflight.removeAll { $0.op == ack.op && $0.srcId == ack.srcId }
        var log: String?
        switch ack.result {
        case 0, 1:
            switch ack.op {
            case BtrxProtocol.MUTE_CLEAR: held.removeAll()
            case BtrxProtocol.MUTE_ADD: if ack.srcId != 0 { held.insert(ack.srcId) }
            case BtrxProtocol.MUTE_REMOVE: held.remove(ack.srcId)
            default: break
            }
        case 2:
            if ack.op == BtrxProtocol.MUTE_ADD { held.remove(ack.srcId) }
            log = String(format: "BBMUTE refused op=%@ id=0x%04x", Self.opName(ack.op), ack.srcId)
        default: break
        }
        if ack.evicted != 0 {
            held.remove(ack.evicted)
            let ev = String(format: "BBMUTE evicted id=0x%04x (pod holds %d)", ack.evicted, ack.muteCount)
            log = log == nil ? ev : "\(log!); \(ev)"
        }
        return log
    }

    /// Pod mute_count below the number the app believes the pod holds, with nothing in flight,
    /// on two SRC_REPORTs in a row: the pod cleared mutes. Returns true once, on the second report.
    public func noteMuteCount(_ count: Int, nowMs: Int64) -> Bool {
        if !inflight.isEmpty || count >= held.count {
            lowStreak = 0
            return false
        }
        lowStreak += 1
        if lowStreak < 2 { return false }
        lowStreak = 0
        return true
    }

    public func markNotHeld(_ srcId: Int) { held.remove(srcId) }

    public static func opName(_ op: Int) -> String {
        switch op {
        case BtrxProtocol.MUTE_CLEAR: return "clear"
        case BtrxProtocol.MUTE_ADD: return "add"
        case BtrxProtocol.MUTE_REMOVE: return "remove"
        default: return String(op)
        }
    }

    public static func giveUpLine(op: Int, srcId: Int) -> String {
        String(format: "BBMUTE no answer op=%@ id=0x%04x after 3 sends", opName(op), srcId)
    }

    public static func clearedLine(podCount: Int, held: Int) -> String {
        "BBMUTE pod mute_count \(podCount) < \(held) held: pod cleared mutes; re-sending"
    }
}
