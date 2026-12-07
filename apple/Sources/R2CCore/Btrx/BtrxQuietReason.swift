import Foundation

/// Why the watched (focused) source went quiet. Nil when it was heard less than ``quietMs`` ago.
/// Times are one clock, in milliseconds. The text never names a platform.
public enum BtrxQuietReason {
    public static let quietMs: Int64 = 10_000
    public static let quietS: Float = 10
    public static let healthMaxMs: Int64 = 90_000

    /// The reason without its times and counts: changes only when the kind of reason does (for logging once per change).
    public static func kind(_ reason: String) -> String {
        reason.replacingOccurrences(of: "[0-9]+(:[0-9]{2})*", with: "#", options: .regularExpression)
    }

    /// `m:ss`, or `h:mm:ss` from an hour.
    public static func clockMs(_ ms: Int64) -> String {
        let s = max(0, ms / 1000)
        let h = s / 3600
        let m = (s % 3600) / 60
        let sec = s % 60
        let loc = Locale(identifier: "en_US_POSIX")
        if h > 0 { return String(format: "%d:%02d:%02d", locale: loc, h, m, sec) }
        return String(format: "%d:%02d", locale: loc, m, sec)
    }

    public static func clockSeconds(_ seconds: Float) -> String { clockMs(Int64(seconds * 1000)) }

    /// - Parameters:
    ///   - lastPodFrameMs: arrival of the latest frame from the Drone Pod, any type; nil if none
    ///   - lastOtherHeardMs: latest hear of any other source, including muted and ignored
    ///   - othersIgnored: "Ignore all except this" is holding the other sources
    ///   - healthAdvSum: latest HEALTH adv_port + adv_stbd; nil if no HEALTH
    ///   - healthAgeMs: age of that HEALTH
    ///   - newSince: sources first heard after the watched source's last report
    public static func reason(nowMs: Int64, watchedLastMs: Int64, lastPodFrameMs: Int64?, lastOtherHeardMs: Int64?,
                              othersIgnored: Bool, healthAdvSum: Int?, healthAgeMs: Int64?, newSince: Int,
                              deskConnected: Bool = false, droneConnected: Bool = false, reportsIgnored: Bool = false) -> String? {
        let quiet = nowMs - watchedLastMs
        if quiet < quietMs { return nil }
        let q = clockMs(quiet)
        let podGap = lastPodFrameMs == nil ? quiet : nowMs - lastPodFrameMs!
        if podGap >= quietMs {
            let text = "No reports from the Drone Pod for \(clockMs(podGap)) (radio link)"
            return BtrxRc39Display.omitQuietBanner(text, deskConnected: deskConnected, droneConnected: droneConnected, reportsIgnored: reportsIgnored)
        }
        let otherGap = lastOtherHeardMs == nil ? Int64.max : nowMs - lastOtherHeardMs!
        if otherGap <= quietMs {
            let base = "Only this one is quiet (\(q)); others still heard: it may have changed address or stopped"
            return newSince > 0 ? "\(base) · \(newSince) new since" : base
        }
        let healthHears = healthAdvSum != nil && healthAgeMs != nil && healthAgeMs! <= healthMaxMs && healthAdvSum! > 0
        if othersIgnored && healthHears {
            return "Only this one is quiet (\(q)); the Drone Pod still hears others: it may have changed address or stopped"
        }
        if othersIgnored { return "Quiet for \(q); the others are ignored, so the cause is unknown" }
        return "Nothing heard for \(q): likely reception (range, height or blocking)"
    }

    /// Watched source from a snapshot, times converted onto the wall clock.
    public static func fromSnapshots(_ sources: [BtrxBearingSource], focusKey: UInt64, nowMonoUs: Int64, nowWallMs: Int64,
                                     lastPodFrameWallMs: Int64, healthAdvSum: Int?, healthAtWallMs: Int64?,
                                     othersIgnored: Bool, deskConnected: Bool = false, droneConnected: Bool = false,
                                     reportsIgnored: Bool = false) -> String? {
        guard let src = BtrxBearingView.focusedSource(sources, focusKey: focusKey) else { return nil }
        func wall(_ us: Int64) -> Int64 { nowWallMs - (nowMonoUs - us) / 1000 }
        let others = sources.filter { $0.key != src.key }
        return reason(nowMs: nowWallMs, watchedLastMs: wall(src.lastHeardUs),
                      lastPodFrameMs: lastPodFrameWallMs > 0 ? lastPodFrameWallMs : nil,
                      lastOtherHeardMs: others.map(\.lastHeardUs).max().map(wall),
                      othersIgnored: othersIgnored, healthAdvSum: healthAdvSum,
                      healthAgeMs: healthAtWallMs.map { max(0, nowWallMs - $0) },
                      newSince: others.filter { $0.firstHeardUs > src.lastHeardUs }.count,
                      deskConnected: deskConnected, droneConnected: droneConnected, reportsIgnored: reportsIgnored)
    }
}
