import Foundation

/// Visual vs IR auto-detection from DJI type-245 SEI tag-10 optics.
///
/// Tag 10 carries the active sensor readout width and height; the app receives the pinhole FOVs
/// computed from them: hfov = 2 atan(w / 2f), vfov = 2 atan(h / 2f), so
/// tan(hfov / 2) / tan(vfov / 2) = w / h exactly, independent of focal length / zoom.
///
/// Measured on the Matrice 4TD (2026-10-06 ground zoom sweep, native/tests/R2CDJICameraTelemetryTests.c):
/// wide 1x 9652/5429 = 1.778, medium 3x 1.778, tele 7x 1.778, tele 112x 1.779; IR 7680/6144 = 1.250.
/// IR is reported when the aspect is within `irAspectTolerance` of 5:4 (1.25). Anything else is Visual.
/// Invalid FOVs fall back to Visual.
public enum MapCoverageSensorDetect {
    public static let irAspect = 1.25
    public static let irAspectTolerance = 0.03

    public static func sensorAspect(horizontalFovDegrees h: Double, verticalFovDegrees v: Double) -> Double? {
        guard h.isFinite, v.isFinite, h > 0, h < 180, v > 0, v < 180 else { return nil }
        let tv = tan(v / 2 * .pi / 180)
        guard tv > 0 else { return nil }
        return tan(h / 2 * .pi / 180) / tv
    }

    public static func detect(horizontalFovDegrees h: Double?, verticalFovDegrees v: Double?) -> MapCoverageSensor {
        guard let h, let v, let aspect = sensorAspect(horizontalFovDegrees: h, verticalFovDegrees: v) else { return .wide }
        return abs(aspect - irAspect) <= irAspectTolerance ? .ir : .wide
    }
}

/// Target Size presets. Thresholds are stored internally in px/ft.
public enum MapCoverageTargetPreset: String, CaseIterable, Sendable {
    case person, backpack, cellphone, custom

    public var displayName: String {
        switch self {
        case .person: return "Person"
        case .backpack: return "Backpack"
        case .cellphone: return "Cellphone"
        case .custom: return "Custom"
        }
    }

    public var visualPxPerFoot: Double {
        switch self {
        case .person, .custom: return 10
        case .backpack: return 15
        case .cellphone: return 40
        }
    }

    public var irPxPerFoot: Double {
        switch self {
        case .person, .custom: return 5
        case .backpack: return 8
        case .cellphone: return 20
        }
    }

    public static func fromKey(_ key: String?) -> MapCoverageTargetPreset {
        guard let k = key?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() else { return .person }
        return MapCoverageTargetPreset(rawValue: k) ?? .person
    }
}

/// px/ft <-> px/m conversion for Target Size display/input in preferred units.
public enum MapCoverageTargetUnits {
    public static let feetPerMeter = 3.28084

    public static func display(_ pxPerFoot: Double, imperial: Bool) -> Double {
        (imperial ? pxPerFoot : pxPerFoot * feetPerMeter).rounded()
    }

    public static func displayText(_ pxPerFoot: Double, imperial: Bool) -> String {
        "\(Int(display(pxPerFoot, imperial: imperial))) \(imperial ? "px/ft" : "px/m")"
    }

    public static func toPxPerFoot(_ value: Double, imperial: Bool) -> Double {
        imperial ? value : value / feetPerMeter
    }
}

extension MapCoverageSettings {
    public var targetPresetEnum: MapCoverageTargetPreset { MapCoverageTargetPreset.fromKey(targetPreset) }
}

/// Legend / TIFF text, e.g. "Sensor: Visual - Target: Person (10 px/ft)".
public func mapCoverageSensorTargetText(_ settings: MapCoverageSettings, mode: CoverageSensorMode, imperial: Bool) -> String {
    let ppf = mode == .ir ? settings.requiredIRPixelsPerFoot : settings.requiredPixelsPerFoot
    if CoreFlags.mapCoverage, let rust = R2cNative.coverageSensorTargetText(mode: mode.displayName, targetName: settings.targetPresetEnum.displayName, pxPerFoot: ppf, imperial: imperial) {
        return rust
    }
    return "Sensor: \(mode.displayName) - Target: \(settings.targetPresetEnum.displayName) (\(MapCoverageTargetUnits.displayText(ppf, imperial: imperial)))"
}
