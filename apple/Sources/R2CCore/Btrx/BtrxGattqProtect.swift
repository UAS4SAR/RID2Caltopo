import Foundation

/// Which protect_id a GATTQ_CFG should carry, and when a target change is allowed to send.
/// 0xFFFF is none. A change inside ``debounceMs`` of the last send is held until that time
/// has passed, or until ``flush`` on reconnect or pod restart. An unchanged id does not send.
/// Same rules as Android `BtrxGattqProtect`.
public final class BtrxGattqProtect {
    public static let none = BtrxRc37Wire.protectNone
    public static let debounceMs: Int64 = 2_000

    private var lastSent: Int?
    private var pending: Int?
    private var sentAt: Int64 = 0

    public init() {}

    /// The id to put on the wire. 0 and any other "no target" is ``none``.
    public func protectId(_ targetSrcId: Int) -> Int {
        targetSrcId == 0 ? Self.none : targetSrcId & 0xFFFF
    }

    /// A new target. Returns the id to send now, or nil when nothing should go out for the id.
    /// Does not count as sent until ``commit``.
    public func onTarget(_ targetSrcId: Int, nowMs: Int64) -> Int? {
        let id = protectId(targetSrcId)
        if id == (lastSent ?? Self.none) {
            pending = nil
            return nil
        }
        pending = id
        if lastSent != nil && nowMs - sentAt < Self.debounceMs { return nil }
        return id
    }

    /// A held change whose debounce has elapsed, or nil.
    public func poll(nowMs: Int64) -> Int? {
        guard let id = pending else { return nil }
        if lastSent != nil && nowMs - sentAt < Self.debounceMs { return nil }
        return id
    }

    /// The held id, ignoring the debounce. Nil when nothing is waiting.
    public func flush() -> Int? { pending }

    /// The cfg with `id` went out.
    public func commit(_ id: Int, nowMs: Int64) {
        lastSent = id & 0xFFFF
        sentAt = nowMs
        if pending == lastSent { pending = nil }
    }
}
