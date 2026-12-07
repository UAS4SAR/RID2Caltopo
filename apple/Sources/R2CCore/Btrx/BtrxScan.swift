import Foundation

/// How the paired Drone Pod is scanning, from HEALTH. `ACTIVE` / `PASSIVE` only while
/// `scanning == 1`. `NOT_SCANNING` is idle. `UNKNOWN` means a field was missing.
public enum BtrxScanMode: Sendable, Equatable {
    case ACTIVE, PASSIVE, NOT_SCANNING, UNKNOWN
}

/// SCAN_CFG payload, HEALTH scan mode, and the Active Bluetooth scanning strings.
/// The strings are the fixture `texts` section (RC-28). Default is on.
public enum BtrxScan {
    public static let defaultsKey = "btrx.activeScan"
    /// Default on. GATTQ_CFG on=1 while paired to build 0x0111 or later.
    public static let readDeviceInfoKey = "btrx_read_device_info"
    /// Default off. Sets GATTQ_CFG INCLUDE_RPA. ALLOW_TARGET is never set.
    public static let includePrivateKey = "btrx_include_private_addresses"

    /// Nothing stored reads as on (`object(forKey:) as? Bool ?? true`).
    public static func readActiveScan(_ defaults: UserDefaults) -> Bool {
        defaults.object(forKey: defaultsKey) as? Bool ?? true
    }

    public static func readDeviceInfo(_ defaults: UserDefaults) -> Bool {
        defaults.object(forKey: readDeviceInfoKey) as? Bool ?? true
    }

    public static func readIncludePrivate(_ defaults: UserDefaults) -> Bool {
        defaults.object(forKey: includePrivateKey) as? Bool ?? false
    }

    /// 13-byte SCAN_CFG body. Firmware defaults for every field except scan_mode: 1 on, 2 off.
    public static func cfgPayload(active: Bool) -> [UInt8] {
        var p = [UInt8](repeating: 0, count: 13)
        p[0] = 160 & 0xFF; p[1] = 160 >> 8
        p[2] = 160 & 0xFF; p[3] = 160 >> 8
        p[4] = 0
        p[5] = UInt8(bitPattern: Int8(-127))
        let report = 2000
        p[6] = UInt8(report & 0xFF); p[7] = UInt8(report >> 8)
        p[8] = UInt8(report & 0xFF); p[9] = UInt8(report >> 8)
        p[10] = 7
        p[11] = 0
        p[12] = active ? 1 : 2
        return p
    }

    /// `scanning == 1` and key_state bit 2 set is active; bit 2 clear is passive.
    /// `scanning == 0` is not scanning. A missing field, or any other `scanning` value, is unknown.
    public static func modeFromHealth(scanning: Int?, keyState: Int?) -> BtrxScanMode {
        guard let scanning, let keyState else { return .UNKNOWN }
        if scanning == 0 { return .NOT_SCANNING }
        if scanning == 1 {
            return keyState & BtrxProtocol.KEY_STATE_SCANNING != 0 ? .ACTIVE : .PASSIVE
        }
        return .UNKNOWN
    }

    public static func modeLogName(_ mode: BtrxScanMode) -> String {
        switch mode {
        case .ACTIVE: return "active"
        case .PASSIVE: return "passive"
        case .NOT_SCANNING: return "not scanning"
        case .UNKNOWN: return "unknown"
        }
    }

    /// Link-health line. A send that has not gone out yet is ``waitingForLink``.
    public static func statusText(activeRequested: Bool, mode: BtrxScanMode, waitingForLink: Bool) -> String {
        if waitingForLink { return Self.waitingForLink }
        switch mode {
        case .ACTIVE: return activeRequested ? modeActive : modeMismatchPassiveAsked
        case .PASSIVE: return activeRequested ? modeMismatchActiveAsked : modePassive
        case .NOT_SCANNING: return modeNotScanning
        case .UNKNOWN: return modeUnknown
        }
    }

    public static let title = "Active Bluetooth scanning"
    public static let explanation = "Makes the Drone Pod send scan requests to nearby devices to get their names and extra info."
    public static let modeActive = "Drone Pod scanning: active"
    public static let modePassive = "Drone Pod scanning: passive"
    public static let modeNotScanning = "Drone Pod scanning: not scanning"
    public static let modeUnknown = "Drone Pod scanning: unknown (no status yet)"
    public static let modeMismatchActiveAsked = "Drone Pod scanning: passive (active requested)"
    public static let modeMismatchPassiveAsked = "Drone Pod scanning: active (passive requested)"
    public static let waitingForLink = "Scanning change waits for the Drone Pod link"
    public static let warnNoAck = "The Drone Pod did not confirm the scanning change; it may still scan the other way."
    public static let warnRefused = "The Drone Pod refused the scanning change."
    public static let warnMismatchPassive = "The Drone Pod reports passive scanning, not the active scanning you chose."
    public static let warnMismatchActive = "The Drone Pod reports active scanning, not the passive scanning you chose."
}
