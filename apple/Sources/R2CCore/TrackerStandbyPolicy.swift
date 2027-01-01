public enum TrackerStandbyPolicy {
    public static func normalizedDelaySeconds(_ advertisedSeconds: Int?) -> Int {
        if CoreFlags.tracker, let rust = R2cNative.trackerStandbyDelayMs(Int64(advertisedSeconds ?? 30)) {
            return Int(rust / 1_000)
        }
        return max(5, min(advertisedSeconds ?? 30, 3_600))
    }

    public static func isEligible(
        standalone: Bool,
        connected: Bool,
        helloAcknowledged: Bool,
        configurationSyncInProgress: Bool,
        activeSightings: Int,
        pendingConfirmations: Int,
        hasLiveVideo: Bool,
        activeMediaConnections: Int,
        activeTrackerInteractions: Int = 0,
        btrxRelayHold: Bool = false
    ) -> Bool {
        standalone
            && connected
            && helloAcknowledged
            && !configurationSyncInProgress
            && activeSightings == 0
            && pendingConfirmations == 0
            && !hasLiveVideo
            && activeMediaConnections == 0
            && activeTrackerInteractions == 0
            && !btrxRelayHold
    }
}
