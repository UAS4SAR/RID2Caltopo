import Foundation

/// Resolves Max Idle Time so missing/invalid/unconfirmed-0 values never silently disable auto-close.
public enum MaximumIdlePolicy {
    public static let defaultMinutes = 30
    public static let legacyDefaultMinutes = 120

    /// Load resolution: absent/negative/legacy-120/unconfirmed-0 -> 30; confirmed 0 stays 0.
    public static func resolve(
        stored: Int?,
        neverConfirmed: Bool,
        legacyMigrationPending: Bool
    ) -> Int {
        guard let stored else { return defaultMinutes }
        if stored < 0 { return defaultMinutes }
        if legacyMigrationPending && stored == legacyDefaultMinutes {
            return defaultMinutes
        }
        if stored == 0 && !neverConfirmed {
            return defaultMinutes
        }
        return stored
    }

    /// Persist normalization: 0 is stored only when neverConfirmed is true.
    public static func normalizeForStore(value: Int, neverConfirmed: Bool) -> (minutes: Int, neverConfirmed: Bool) {
        if value < 0 {
            return (defaultMinutes, false)
        }
        if value == 0 {
            return neverConfirmed ? (0, true) : (defaultMinutes, false)
        }
        return (value, false)
    }

    /// Transfer snapshot: missing/negative -> 30; 0 only when the snapshot confirmed flag is true.
    public static func resolveTransferSnapshot(minutes: Int?, neverConfirmed: Bool) -> Int {
        guard let minutes else { return defaultMinutes }
        if minutes < 0 { return defaultMinutes }
        if minutes == 0 {
            return neverConfirmed ? 0 : defaultMinutes
        }
        return minutes
    }
}
