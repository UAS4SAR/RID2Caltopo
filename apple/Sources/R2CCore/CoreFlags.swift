import Foundation

/// Per-module shared-core flags. Every flag defaults to the existing Swift path.
public enum CoreFlags {
    nonisolated(unsafe) public static var ping = false
    nonisolated(unsafe) public static var btrxDisplayGate = false
    nonisolated(unsafe) public static var btrxFits = false
    nonisolated(unsafe) public static var btrxSearcher = false
    nonisolated(unsafe) public static var btrxProtocol = false
    nonisolated(unsafe) public static var mapCoverage = false
    nonisolated(unsafe) public static var tileCache = false
    nonisolated(unsafe) public static var tracker = false
    nonisolated(unsafe) public static var clues = false
    nonisolated(unsafe) public static var caltopo = false
    nonisolated(unsafe) public static var remoteId = false
    nonisolated(unsafe) public static var notam = false
    nonisolated(unsafe) public static var config = false
    nonisolated(unsafe) public static var alerts = false
    nonisolated(unsafe) public static var mediamtx = false

    public static func resetToShippingDefaults() {
        ping = false
        btrxDisplayGate = false
        btrxFits = false
        btrxSearcher = false
        btrxProtocol = false
        mapCoverage = false
        tileCache = false
        tracker = false
        clues = false
        caltopo = false
        remoteId = false
        notam = false
        config = false
        alerts = false
        mediamtx = false
    }
}
