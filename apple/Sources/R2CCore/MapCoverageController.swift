import Foundation

// Phase 1 coverage controller: toggle, Reset, settings and per-incident persistence.
// Swift twin of app/src/main/java/org/ncssar/rid2caltopo/coverage/MapCoverageController.kt.

public protocol MapCoverageSettingsStore: AnyObject {
    func load() -> MapCoverageSettings
    func save(_ settings: MapCoverageSettings)
    /// True when the user has explicitly set the coverage toggle.
    func hasExplicitEnabled() -> Bool
}

public extension MapCoverageSettingsStore {
    func hasExplicitEnabled() -> Bool { true }
}

public final class UserDefaultsCoverageSettingsStore: MapCoverageSettingsStore {
    private let defaults: UserDefaults
    public init(defaults: UserDefaults = .standard) { self.defaults = defaults }

    public func hasExplicitEnabled() -> Bool { defaults.object(forKey: "coverage_enabled") != nil }

    public func load() -> MapCoverageSettings {
        var s = MapCoverageSettings()
        // Default on; coverage is active only while SEI telemetry is available.
        s.enabled = defaults.object(forKey: "coverage_enabled") == nil ? true : defaults.bool(forKey: "coverage_enabled")
        if defaults.object(forKey: "coverage_pitch_gate_deg") != nil {
            s.pitchGateDegrees = defaults.double(forKey: "coverage_pitch_gate_deg")
        }
        s.bidirectional = defaults.bool(forKey: "coverage_bidirectional")
        return s
    }

    public func save(_ settings: MapCoverageSettings) {
        defaults.set(settings.enabled, forKey: "coverage_enabled")
        defaults.set(settings.pitchGateDegrees, forKey: "coverage_pitch_gate_deg")
        defaults.set(settings.bidirectional, forKey: "coverage_bidirectional")
    }
}

/// UI-independent so the gear-menu Coverage entry can call it without owning coverage logic.
public final class MapCoverageController {
    private let prefs: MapCoverageSettingsStore
    public let grid: MapCoverageGrid
    public let brush: MapCoverageBrush
    public private(set) var settings: MapCoverageSettings
    public private(set) var incidentID = ""
    /// True when the current stream carries SEI telemetry; without it coverage is unsupported.
    public private(set) var seiAvailable = false

    private var userChoseEnabled: Bool

    public init(prefs: MapCoverageSettingsStore, grid: MapCoverageGrid = MapCoverageGrid(), brush: MapCoverageBrush = MapCoverageBrush()) {
        self.prefs = prefs; self.grid = grid; self.brush = brush
        settings = prefs.load()
        userChoseEnabled = prefs.hasExplicitEnabled()
    }

    /// The toggle can be turned on only while SEI telemetry is available.
    public var toggleEnabled: Bool { seiAvailable }
    public var toggleUnavailableReason: String? {
        seiAvailable ? nil : "Coverage needs SEI telemetry from the drone's video stream."
    }

    public func updateSettings(_ transform: (inout MapCoverageSettings) -> Void) {
        transform(&settings)
        prefs.save(settings)
    }


    /// Coverage is actually recording/showing only when the user setting is on AND SEI telemetry is available.
    public var active: Bool { settings.enabled && seiAvailable }

    /// True once SEI telemetry has been seen since start. Latched, so a telemetry dropout does not hide coverage.
    public private(set) var seiSeen = false

    /// Shown when the toggle is on and SEI has been seen (or cells exist, e.g. loaded from the incident file).
    /// Painted coverage stays visible through telemetry dropouts; only the toggle off or Reset hides it.
    public var displayVisible: Bool { settings.enabled && (seiAvailable || seiSeen || grid.count > 0) }

    public func setSEIAvailable(_ available: Bool) {
        seiAvailable = available
        if available { seiSeen = true }
        // Default on when SEI is available, unless the user explicitly turned coverage off.
        if available && !settings.enabled && !userChoseEnabled { updateSettings { $0.enabled = true } }
    }

    /// Toggle. Turning on fails (returns false) when SEI telemetry is unavailable.
    @discardableResult
    public func setEnabled(_ enabled: Bool) -> Bool {
        if enabled && !seiAvailable { return false }
        updateSettings { $0.enabled = enabled }
        userChoseEnabled = true
        if !enabled { brush.reset() }
        return true
    }

    public func setPitchGateDegrees(_ degrees: Double) {
        guard degrees.isFinite, degrees >= -90, degrees <= 0 else { return }
        updateSettings { $0.pitchGateDegrees = degrees }
    }

    public func setBidirectional(_ on: Bool) { updateSettings { $0.bidirectional = on } }

    /// Switches incident: saves the previous incident's grid, then loads the new one (survives restarts).
    public func openIncident(_ id: String, directory: URL) throws {
        if !incidentID.isEmpty, incidentID != id { try save(directory: directory) }
        incidentID = id
        grid.reset(); brush.reset()
        try MapCoverageStore.load(grid, from: directory, incidentID: id)
    }

    public func save(directory: URL) throws {
        if !incidentID.isEmpty { try MapCoverageStore.save(grid, to: directory, incidentID: incidentID) }
    }

    private var lastSample: MapCoverageSample?
    private var lastResult: MapCoverageGateResult?
    private var lastSampleAtMs: Int64 = 0
    /// Samples older than this no longer describe the live state.
    public var statusStaleMs: Int64 = 5_000

    /// Feeds one telemetry sample. Without SEI nothing is recorded.
    @discardableResult
    public func onSample(_ s: MapCoverageSample) -> MapCoverageGateResult {
        var sample = s
        if !seiAvailable { sample.hasSEI = false }
        let result = brush.process(sample, grid: grid, settings: settings)
        lastSample = sample
        lastResult = result
        lastSampleAtMs = Int64(Date().timeIntervalSince1970 * 1000)
        return result
    }

    /// Live status text while coverage is enabled; nil when coverage is off.
    public func liveStatus(nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> String? {
        // Quiet unless coverage is on and SEI telemetry is present: no pill for non-SEI drones.
        if !displayVisible { return nil }
        if !seiAvailable { return "Waiting for telemetry" }
        guard let s = lastSample, let r = lastResult, nowMs - lastSampleAtMs <= statusStaleMs else {
            return "Waiting for drone telemetry"
        }
        func deg(_ v: Double) -> String { String(format: "%.0f", locale: Locale(identifier: "en_US_POSIX"), v) }
        switch r {
        // A sample recorded before coverage became active says nothing about the live state.
        case .disabled, .noSEI: return "Waiting for drone telemetry"
        case .invalidHeight: return "No terrain AGL"
        case .invalidSample: return "Camera view does not reach the ground"
        case .pitchAboveGate:
            return "Gimbal too shallow (\(deg(s.pitchDegrees))°, need ≤ \(deg(settings.pitchGateDegrees))°)"
        case .paint:
            let required = s.sensor == .ir ? settings.requiredIRPixelsPerFoot : settings.requiredPixelsPerFoot
            let ppf = brush.lastCentrePixelsPerFoot
            if brush.lastStripBroken { return "Active / Painting (moving too fast or gap: strip restarted)" }
            if required > 0, ppf > 0, ppf < required {
                return "Active / Painting, resolution low (\(deg(ppf)) of \(deg(required)) px/ft)"
            }
            return "Active / Painting"
        }
    }

    public static let minShadingAlpha = 0.30

    /// Reset after the user confirms. Also rewrites the incident file so the reset survives a restart.
    public func reset(directory: URL?) throws {
        grid.reset(); brush.reset()
        if let directory { try save(directory: directory) }
    }

    /// Shading for display: best visible or IR resolution of the cell against its threshold.
    public func shading(_ cell: MapCoverageCell) -> (r: Double, g: Double, b: Double, a: Double) {
        let visible = max(cell.bestPixelsPerFoot[0], cell.bestPixelsPerFoot[1])
        let ir = cell.bestPixelsPerFoot[2]
        let vRatio = settings.requiredPixelsPerFoot > 0 ? visible / settings.requiredPixelsPerFoot : 0
        let irRatio = settings.requiredIRPixelsPerFoot > 0 ? ir / settings.requiredIRPixelsPerFoot : 0
        let ratio = max(vRatio, irRatio)
        guard ratio > 0 else { return (0, 0, 0, 0) }
        // Searched cells never fade below minShadingAlpha; the hue still runs red -> orange -> yellow -> green.
        let alpha = Self.minShadingAlpha + (0.45 - Self.minShadingAlpha) * min(1, ratio)
        return MapCoverageColor.rgba(pixelsPerFoot: ratio, required: 1, alpha: alpha)
    }
}
