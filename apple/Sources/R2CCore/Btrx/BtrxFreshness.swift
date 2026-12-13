import Foundation

/// One age for every BTRX list and count (build 472). Age is host-now minus the host time of
/// the last live report, clamped at zero. A backlog frame does not set that time.
public enum BtrxFreshness {
    public static let maxAgeS: Int64 = 60
    public static let maxAgeMs: Int64 = 60_000
    public static let maxAgeUs: Int64 = 60_000_000

    /// Seconds, hostNow - lastHeardHost, clamped at 0. Never heard is not a displayable age.
    public static func ageS(hostNow: Int64, lastHeardHost: Int64, unitUs: Bool) -> Int64 {
        if lastHeardHost <= 0 { return Int64.max }
        let delta = max(Int64(0), hostNow - lastHeardHost)
        return delta / (unitUs ? 1_000_000 : 1_000)
    }

    public static func freshUs(hostNowUs: Int64, lastHeardHostUs: Int64) -> Bool {
        lastHeardHostUs > 0 && max(Int64(0), hostNowUs - lastHeardHostUs) <= maxAgeUs
    }

    public static func freshMs(hostNowMs: Int64, lastHeardHostMs: Int64) -> Bool {
        lastHeardHostMs > 0 && max(Int64(0), hostNowMs - lastHeardHostMs) <= maxAgeMs
    }

    /// Live report stamps `hostNowMs`. A backlog report keeps `previousHostMs` (0 when none).
    public static func nextLastHeardHostMs(previousHostMs: Int64, hostNowMs: Int64, backlog: Bool) -> Int64 {
        backlog ? previousHostMs : hostNowMs
    }
}

/// Nearby Signals and the Pinpoint picker. Order freezes at open or Refresh.
/// New ids are counted, not inserted. Ids that leave the fresh set drop in place.
public final class BtrxListOrder: @unchecked Sendable {
    public private(set) var frozenIds: [UInt64] = []
    public private(set) var heldNewCount: Int = 0
    public private(set) var frozen = false

    public init() {}

    public func reset() {
        frozenIds = []
        heldNewCount = 0
        frozen = false
    }

    /// Keep a merged track in its frozen place: the old id becomes the new id.
    public func retarget(_ alias: [UInt64: UInt64]) {
        if alias.isEmpty { return }
        frozenIds = BtrxRc476.remapIds(frozenIds, alias: alias)
    }

    /// First open or Refresh. `rankedFresh` is strongest-first and already inside 60 s.
    public func refresh(_ rankedFresh: [UInt64]) {
        var seen = Set<UInt64>()
        var ids: [UInt64] = []
        ids.reserveCapacity(rankedFresh.count)
        for id in rankedFresh where seen.insert(id).inserted { ids.append(id) }
        frozenIds = ids
        heldNewCount = 0
        frozen = true
    }

    /// Live pass. Drops ids that are no longer fresh. Does not insert.
    @discardableResult
    public func update(_ freshIds: [UInt64]) -> [UInt64] {
        if !frozen {
            refresh(freshIds)
            return frozenIds
        }
        let fresh = Set(freshIds)
        var kept: [UInt64] = []
        var keptSet = Set<UInt64>()
        for id in frozenIds where fresh.contains(id) && keptSet.insert(id).inserted { kept.append(id) }
        frozenIds = kept
        var distinct = Set<UInt64>()
        var extra = 0
        for id in freshIds where distinct.insert(id).inserted && !keptSet.contains(id) { extra += 1 }
        heldNewCount = extra
        return frozenIds
    }
}

/// One `BBBACKLOG` line per connect, after the queued SRC_REPORT burst. No coordinates.
public final class BtrxBacklogBurst: @unchecked Sendable {
    private var frames = 0
    private var records = 0
    private var minMs = Int64.max
    private var maxMs = Int64.min
    private var emitted = false

    public init() {}

    public func reset() {
        frames = 0
        records = 0
        minMs = Int64.max
        maxMs = Int64.min
        emitted = false
    }

    public func note(podTMs: Int64, recordCount: Int) {
        if emitted { return }
        frames += 1
        records += max(0, recordCount)
        if podTMs < minMs { minMs = podTMs }
        if podTMs > maxMs { maxMs = podTMs }
    }

    public func finish() -> String? {
        if emitted || frames == 0 { return nil }
        emitted = true
        let span = maxMs >= minMs ? (maxMs - minMs) / 1_000 : 0
        return "BBBACKLOG n=\(frames) span_s=\(span) dropped_stale=\(records)"
    }
}

/// In-memory holders that survive a cached process. Cleared on app start, Desk Pod
/// connect, and Ignore to Scan. Paired pod, saved keys, and user preferences stay.
public enum BtrxSessionReset {
    public static let holders = [
        "BtrxBearingLayer.signals",
        "BtrxDeviceInfoStore",
        "BtrxPinpoint.Session",
        "BtrxBleCentral",
        "BtrxListOrder",
        "BtrxIgnoreStore",
        "BtrxRc33Model",
        "BtrxListenSession",
        "BtrxEllipseCache",
        "BtrxBearingLayer.userMuted",
        "BtrxBearingLayer.appIgnored",
        "BtrxRecentSources",
    ]

    public static func clearStores(
        deviceInfo: BtrxDeviceInfoStore,
        signals: BtrxSignalBook,
        order: BtrxListOrder,
        pinpoint: BtrxPinpoint.Session
    ) {
        signals.clear()
        deviceInfo.clear()
        order.reset()
        _ = pinpoint.close()
    }
}
