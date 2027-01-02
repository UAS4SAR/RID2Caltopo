import Foundation

/// Per-module shared-core flags. Every flag defaults to the existing Swift path.
///
/// Test-only: set environment variable `R2C_CORE_ALL_FLAGS=1` to run a suite with
/// every module flag on. `R2C_CORE_FLAGS` is a comma-separated list of module
/// names for a subset run. `resetToShippingDefaults` restores that same run mode.
public enum CoreFlags {
    nonisolated(unsafe) private static var pingStorage = false
    nonisolated(unsafe) private static var btrxDisplayGateStorage = false
    nonisolated(unsafe) private static var btrxFitsStorage = false
    nonisolated(unsafe) private static var btrxSearcherStorage = false
    nonisolated(unsafe) private static var btrxProtocolStorage = false
    nonisolated(unsafe) private static var mapCoverageStorage = false
    nonisolated(unsafe) private static var tileCacheStorage = false
    nonisolated(unsafe) private static var trackerStorage = false
    nonisolated(unsafe) private static var cluesStorage = false
    nonisolated(unsafe) private static var caltopoStorage = false
    nonisolated(unsafe) private static var remoteIdStorage = false
    nonisolated(unsafe) private static var notamStorage = false
    nonisolated(unsafe) private static var configStorage = false
    nonisolated(unsafe) private static var alertsStorage = false
    nonisolated(unsafe) private static var mediamtxStorage = false
    nonisolated(unsafe) private static var appliedLaunchOverrides = false

    public static var ping: Bool {
        get { applyLaunchOverridesIfNeeded(); return pingStorage }
        set { pingStorage = newValue }
    }
    public static var btrxDisplayGate: Bool {
        get { applyLaunchOverridesIfNeeded(); return btrxDisplayGateStorage }
        set { btrxDisplayGateStorage = newValue }
    }
    public static var btrxFits: Bool {
        get { applyLaunchOverridesIfNeeded(); return btrxFitsStorage }
        set { btrxFitsStorage = newValue }
    }
    public static var btrxSearcher: Bool {
        get { applyLaunchOverridesIfNeeded(); return btrxSearcherStorage }
        set { btrxSearcherStorage = newValue }
    }
    public static var btrxProtocol: Bool {
        get { applyLaunchOverridesIfNeeded(); return btrxProtocolStorage }
        set { btrxProtocolStorage = newValue }
    }
    public static var mapCoverage: Bool {
        get { applyLaunchOverridesIfNeeded(); return mapCoverageStorage }
        set { mapCoverageStorage = newValue }
    }
    public static var tileCache: Bool {
        get { applyLaunchOverridesIfNeeded(); return tileCacheStorage }
        set { tileCacheStorage = newValue }
    }
    public static var tracker: Bool {
        get { applyLaunchOverridesIfNeeded(); return trackerStorage }
        set { trackerStorage = newValue }
    }
    public static var clues: Bool {
        get { applyLaunchOverridesIfNeeded(); return cluesStorage }
        set { cluesStorage = newValue }
    }
    public static var caltopo: Bool {
        get { applyLaunchOverridesIfNeeded(); return caltopoStorage }
        set { caltopoStorage = newValue }
    }
    public static var remoteId: Bool {
        get { applyLaunchOverridesIfNeeded(); return remoteIdStorage }
        set { remoteIdStorage = newValue }
    }
    public static var notam: Bool {
        get { applyLaunchOverridesIfNeeded(); return notamStorage }
        set { notamStorage = newValue }
    }
    public static var config: Bool {
        get { applyLaunchOverridesIfNeeded(); return configStorage }
        set { configStorage = newValue }
    }
    public static var alerts: Bool {
        get { applyLaunchOverridesIfNeeded(); return alertsStorage }
        set { alertsStorage = newValue }
    }
    public static var mediamtx: Bool {
        get { applyLaunchOverridesIfNeeded(); return mediamtxStorage }
        set { mediamtxStorage = newValue }
    }

    public static func allFlagsRequested() -> Bool {
        ProcessInfo.processInfo.environment["R2C_CORE_ALL_FLAGS"] == "1"
    }

    public static func requestedFlagNames() -> Set<String> {
        if allFlagsRequested() {
            return [
                "ping", "btrxDisplayGate", "btrxFits", "btrxSearcher", "btrxProtocol",
                "mapCoverage", "tileCache", "tracker", "clues", "caltopo", "remoteId",
                "notam", "config", "alerts", "mediamtx",
            ]
        }
        let raw = ProcessInfo.processInfo.environment["R2C_CORE_FLAGS"] ?? ""
        return Set(raw.split { $0 == "," || $0 == " " || $0 == ";" }.map(String.init).filter { !$0.isEmpty })
    }

    public static func runModeEnables(_ name: String) -> Bool {
        requestedFlagNames().contains(name)
    }

    public static func enableAll() {
        pingStorage = true
        btrxDisplayGateStorage = true
        btrxFitsStorage = true
        btrxSearcherStorage = true
        btrxProtocolStorage = true
        mapCoverageStorage = true
        tileCacheStorage = true
        trackerStorage = true
        cluesStorage = true
        caltopoStorage = true
        remoteIdStorage = true
        notamStorage = true
        configStorage = true
        alertsStorage = true
        mediamtxStorage = true
    }

    public static func resetToShippingDefaults() {
        pingStorage = false
        btrxDisplayGateStorage = false
        btrxFitsStorage = false
        btrxSearcherStorage = false
        btrxProtocolStorage = false
        mapCoverageStorage = false
        tileCacheStorage = false
        trackerStorage = false
        cluesStorage = false
        caltopoStorage = false
        remoteIdStorage = false
        notamStorage = false
        configStorage = false
        alertsStorage = false
        mediamtxStorage = false
        appliedLaunchOverrides = true
        applyRequestedFlags()
    }

    private static func applyLaunchOverridesIfNeeded() {
        guard !appliedLaunchOverrides else { return }
        appliedLaunchOverrides = true
        applyRequestedFlags()
    }

    private static func applyRequestedFlags() {
        let names = requestedFlagNames()
        guard !names.isEmpty else { return }
        pingStorage = names.contains("ping")
        btrxDisplayGateStorage = names.contains("btrxDisplayGate")
        btrxFitsStorage = names.contains("btrxFits")
        btrxSearcherStorage = names.contains("btrxSearcher")
        btrxProtocolStorage = names.contains("btrxProtocol")
        mapCoverageStorage = names.contains("mapCoverage")
        tileCacheStorage = names.contains("tileCache")
        trackerStorage = names.contains("tracker")
        cluesStorage = names.contains("clues")
        caltopoStorage = names.contains("caltopo")
        remoteIdStorage = names.contains("remoteId")
        notamStorage = names.contains("notam")
        configStorage = names.contains("config")
        alertsStorage = names.contains("alerts")
        mediamtxStorage = names.contains("mediamtx")
    }
}
