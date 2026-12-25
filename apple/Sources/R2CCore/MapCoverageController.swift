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
        // The Coverage on/off toggle was removed: coverage is always on and active while SEI telemetry is available.
        s.enabled = true
        if defaults.object(forKey: "coverage_pitch_gate_deg") != nil {
            s.pitchGateDegrees = defaults.double(forKey: "coverage_pitch_gate_deg")
        }
        s.bidirectional = defaults.bool(forKey: "coverage_bidirectional")
        if defaults.object(forKey: "coverage_required_ppf") != nil {
            s.requiredPixelsPerFoot = defaults.double(forKey: "coverage_required_ppf")
        }
        if defaults.object(forKey: "coverage_required_ir_ppf") != nil {
            s.requiredIRPixelsPerFoot = defaults.double(forKey: "coverage_required_ir_ppf")
        }
        if let preset = defaults.string(forKey: "coverage_target_preset") {
            s.targetPreset = MapCoverageTargetPreset.fromKey(preset).rawValue
        }
        if defaults.object(forKey: "coverage_view_depth") != nil {
            s.viewDepth = MapCoverageSettings.clampViewDepth(defaults.double(forKey: "coverage_view_depth"))
        }
        if defaults.object(forKey: "coverage_min_dwell_s") != nil {
            s.minDwellSeconds = MapCoverageSettings.clampMinDwell(defaults.double(forKey: "coverage_min_dwell_s"))
        }
        return s
    }

    public func save(_ settings: MapCoverageSettings) {
        defaults.set(settings.enabled, forKey: "coverage_enabled")
        defaults.set(settings.pitchGateDegrees, forKey: "coverage_pitch_gate_deg")
        defaults.set(settings.bidirectional, forKey: "coverage_bidirectional")
        defaults.set(settings.requiredPixelsPerFoot, forKey: "coverage_required_ppf")
        defaults.set(settings.requiredIRPixelsPerFoot, forKey: "coverage_required_ir_ppf")
        defaults.set(settings.targetPreset, forKey: "coverage_target_preset")
        defaults.set(MapCoverageSettings.clampViewDepth(settings.viewDepth), forKey: "coverage_view_depth")
        defaults.set(MapCoverageSettings.clampMinDwell(settings.minDwellSeconds), forKey: "coverage_min_dwell_s")
    }
}

/// UI-independent so the gear-menu Coverage entry can call it without owning coverage logic.
public final class MapCoverageController {
    private let prefs: MapCoverageSettingsStore
    private let visualGrid: MapCoverageGrid
    private let visualBrush: MapCoverageBrush
    private let irGrid = MapCoverageGrid()
    private let irBrush = MapCoverageBrush()

    private final class ModeState {
        var firstSampleTimeMs: Int64?
        var lastSampleTimeMs: Int64?
        var lastDroneDesignator = ""
        var hasUnarchivedChanges = false
        var lastArchivedAtMs: Int64?
        var lastArchiveEntry: MapCoverageArchiveEntry?
        /// Counts content changes of this mode, so an archive finished later does not mark newer painting as archived.
        var contentVersion = 0
        func clearSession() {
            firstSampleTimeMs = nil; lastSampleTimeMs = nil; lastDroneDesignator = ""
            lastArchivedAtMs = nil; lastArchiveEntry = nil
        }
    }
    private let modeStates: [CoverageSensorMode: ModeState] = [.visual: ModeState(), .ir: ModeState()]
    private func st(_ mode: CoverageSensorMode? = nil) -> ModeState { modeStates[mode ?? selectedMode]! }

    /// Mode shown on the map and acted on by Save/Export/Reset/Publish/Remove/Restore.
    public private(set) var selectedMode: CoverageSensorMode = .visual
    private var userChoseModeWithCells = false
    /// Detected sensor mode of the previous live SEI frame (camera transition tracking).
    private var lastLiveMode: CoverageSensorMode?

    public func grid(for mode: CoverageSensorMode) -> MapCoverageGrid { mode == .ir ? irGrid : visualGrid }
    private func brush(for mode: CoverageSensorMode) -> MapCoverageBrush { mode == .ir ? irBrush : visualBrush }
    /// The selected mode's grid (overlay, counts).
    public var grid: MapCoverageGrid { grid(for: selectedMode) }
    public var brush: MapCoverageBrush { brush(for: selectedMode) }
    public var totalCellCount: Int { visualGrid.count + irGrid.count }
    public func cellCount(for mode: CoverageSensorMode) -> Int { grid(for: mode).count }
    public func hasUnarchivedChanges(for mode: CoverageSensorMode) -> Bool { st(mode).hasUnarchivedChanges }

    /// User picked a mode in the selector.
    public func selectMode(_ mode: CoverageSensorMode) {
        selectedMode = mode
        userChoseModeWithCells = grid(for: mode).count > 0
    }

    /// Auto-switch: when the displayed mode has no cells and live telemetry arrives for the other mode,
    /// show that mode, unless the user explicitly chose a mode that has cells.
    private func maybeAutoSwitch(_ mode: CoverageSensorMode) {
        if mode == selectedMode { return }
        if grid.count > 0 { return }
        selectedMode = mode
        userChoseModeWithCells = false
    }
    public private(set) var settings: MapCoverageSettings
    public private(set) var incidentID = ""
    /// True when the current stream carries SEI telemetry; without it coverage is unsupported.
    public private(set) var seiAvailable = false

    private var userChoseEnabled: Bool

    public init(prefs: MapCoverageSettingsStore, grid: MapCoverageGrid = MapCoverageGrid(), brush: MapCoverageBrush = MapCoverageBrush()) {
        self.prefs = prefs; self.visualGrid = grid; self.visualBrush = brush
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

    /// Earliest/latest painted sample timestamps in the current coverage session (epoch ms).
    public var firstSampleTimeMs: Int64? {
        get { st().firstSampleTimeMs }
        set { st().firstSampleTimeMs = newValue }
    }
    public var lastSampleTimeMs: Int64? {
        get { st().lastSampleTimeMs }
        set { st().lastSampleTimeMs = newValue }
    }
    /// Most recent drone designator painted in this session.
    public var lastDroneDesignator: String {
        get { st().lastDroneDesignator }
        set { st().lastDroneDesignator = newValue }
    }
    /// True when painted cells exist that have not yet been archived (for Reset warning & Publish).
    public var hasUnarchivedChanges: Bool {
        get { st().hasUnarchivedChanges }
        set { st().hasUnarchivedChanges = newValue }
    }
    /// Timestamp of the most recent archive for this session, if any.
    public var lastArchivedAtMs: Int64? {
        get { st().lastArchivedAtMs }
        set { st().lastArchivedAtMs = newValue }
    }
    /// Most recent archive entry created or matched for this incident.
    public var lastArchiveEntry: MapCoverageArchiveEntry? {
        get { st().lastArchiveEntry }
        set { st().lastArchiveEntry = newValue }
    }

    /// Shown when the toggle is on and SEI has been seen (or cells exist, e.g. loaded from the incident file).
    /// Painted coverage stays visible through telemetry dropouts; only the toggle off or Reset hides it.
    public var displayVisible: Bool { settings.enabled && (seiAvailable || seiSeen || totalCellCount > 0) }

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

    /// View Depth: fraction of the camera view, from the bottom edge upward, painted as coverage (25%-100%).
    public func setViewDepth(_ depth: Double) {
        guard depth.isFinite else { return }
        updateSettings { $0.viewDepth = MapCoverageSettings.clampViewDepth(depth) }
    }

    /// Min Dwell in seconds (0.5-5.0): dwell at which a pass gets full credit.
    public func setMinDwellSeconds(_ seconds: Double) {
        guard seconds.isFinite else { return }
        updateSettings { $0.minDwellSeconds = MapCoverageSettings.clampMinDwell(seconds) }
    }

    /// Target Size preset. Named presets set both Visual and IR thresholds; Custom keeps the current thresholds.
    public func setTargetPreset(_ preset: MapCoverageTargetPreset) {
        updateSettings { s in
            s.targetPreset = preset.rawValue
            if preset != .custom {
                s.requiredPixelsPerFoot = preset.visualPxPerFoot
                s.requiredIRPixelsPerFoot = preset.irPxPerFoot
            }
        }
    }

    /// Custom Target Size for one mode, in px/ft. Switches the preset to Custom.
    public func setCustomTarget(mode: CoverageSensorMode, pxPerFoot: Double) {
        guard pxPerFoot.isFinite, pxPerFoot > 0 else { return }
        updateSettings { s in
            s.targetPreset = MapCoverageTargetPreset.custom.rawValue
            if mode == .ir { s.requiredIRPixelsPerFoot = pxPerFoot } else { s.requiredPixelsPerFoot = pxPerFoot }
        }
    }

    /// Switches incident: saves the previous incident's grid, then loads the new one (survives restarts).
    public func openIncident(_ id: String, directory: URL) throws {
        if !incidentID.isEmpty, incidentID != id { try save(directory: directory) }
        incidentID = id
        visualGrid.reset(); irGrid.reset(); visualBrush.reset(); irBrush.reset()
        selectedMode = .visual
        userChoseModeWithCells = false
        lastLiveMode = nil
        for m in CoverageSensorMode.allCases { st(m).clearSession() }
        let loaded = try Self.loadIncidentData(id, directory: directory)
        visualGrid.copyFrom(loaded.visual); irGrid.copyFrom(loaded.ir)
        installIncidentState(id, loaded: loaded)
    }

    /// Resets in-memory state for switching to an incident (no disk I/O).
    public func beginOpenIncident(_ id: String) {
        incidentID = id
        visualGrid.reset(); irGrid.reset(); visualBrush.reset(); irBrush.reset()
        selectedMode = .visual
        userChoseModeWithCells = false
        lastLiveMode = nil
        for m in CoverageSensorMode.allCases { st(m).clearSession(); st(m).contentVersion += 1 }
    }

    /// Installs incident data loaded off the main thread, merging anything painted while it loaded.
    public func installLoadedIncident(_ id: String, loaded: LoadedIncident) {
        guard incidentID == id else { return }
        var data = loaded
        for m in CoverageSensorMode.allCases {
            let g = grid(for: m)
            if g.count > 0 {
                let painted = g.snapshotCopy()
                let base = m == .ir ? loaded.ir : loaded.visual
                let merged = base.snapshotCopy()
                if merged.hasOrigin || !painted.hasOrigin { merged.merge(from: painted) } else { merged.copyFrom(painted) }
                data = m == .ir ? data.replacing(ir: merged) : data.replacing(visual: merged)
                data.paintedDuringLoad[m] = painted
            }
        }
        visualGrid.copyFrom(data.visual); irGrid.copyFrom(data.ir)
        visualBrush.reset(); irBrush.reset()
        installIncidentState(id, loaded: data)
    }

    private func installIncidentState(_ id: String, loaded: LoadedIncident) {
        for m in CoverageSensorMode.allCases {
            let g = grid(for: m)
            let state = st(m)
            let latest = loaded.latest[m]
            let matches = (loaded.matchesLatest[m] ?? false) && loaded.paintedDuringLoad[m] == nil
            if matches, let latest {
                state.lastArchiveEntry = latest
                state.lastArchivedAtMs = latest.archivedAtMs
                state.lastDroneDesignator = latest.droneDesignator
                state.hasUnarchivedChanges = false
            } else {
                state.hasUnarchivedChanges = g.count > 0
            }
            // Coverage time range: the grid file first, then the matching archive, then the cells' last-seen times.
            if g.count > 0 {
                if g.firstSampleTimeMs != nil || g.lastSampleTimeMs != nil {
                    state.firstSampleTimeMs = g.firstSampleTimeMs
                    state.lastSampleTimeMs = g.lastSampleTimeMs
                } else if matches, let latest {
                    state.firstSampleTimeMs = latest.startTimeMs
                    state.lastSampleTimeMs = latest.endTimeMs
                } else if let (a, b) = g.passSeenRangeMs() {
                    state.firstSampleTimeMs = a
                    state.lastSampleTimeMs = b
                }
                g.firstSampleTimeMs = state.firstSampleTimeMs
                g.lastSampleTimeMs = state.lastSampleTimeMs
            }
        }
        if visualGrid.count == 0 && irGrid.count > 0 { selectedMode = .ir }
    }

    public func save(directory: URL) throws {
        for m in CoverageSensorMode.allCases {
            grid(for: m).firstSampleTimeMs = st(m).firstSampleTimeMs
            grid(for: m).lastSampleTimeMs = st(m).lastSampleTimeMs
        }
        if !incidentID.isEmpty {
            try MapCoverageStore.save(visualGrid, to: directory, incidentID: incidentID, mode: .visual)
            try MapCoverageStore.save(irGrid, to: directory, incidentID: incidentID, mode: .ir)
        }
    }

    /// Independent copies of both grids for writing off the main thread.
    public struct SaveSnapshot: @unchecked Sendable {
        let incidentID: String
        let visual: MapCoverageGrid
        let ir: MapCoverageGrid
        public func write(directory: URL) throws {
            guard !incidentID.isEmpty else { return }
            try MapCoverageStore.save(visual, to: directory, incidentID: incidentID, mode: .visual)
            try MapCoverageStore.save(ir, to: directory, incidentID: incidentID, mode: .ir)
        }
    }

    public func makeSaveSnapshot() -> SaveSnapshot {
        for m in CoverageSensorMode.allCases {
            grid(for: m).firstSampleTimeMs = st(m).firstSampleTimeMs
            grid(for: m).lastSampleTimeMs = st(m).lastSampleTimeMs
        }
        return SaveSnapshot(incidentID: incidentID, visual: visualGrid.snapshotCopy(), ir: irGrid.snapshotCopy())
    }

    /// True when switching from a different open incident, whose grid is saved before the switch.
    public func incidentToSaveBeforeOpening(_ id: String) -> Bool {
        !incidentID.isEmpty && incidentID != id
    }

    public struct LoadedIncident: @unchecked Sendable {
        let visual: MapCoverageGrid
        let ir: MapCoverageGrid
        let archives: [MapCoverageArchiveEntry]
        /// Per mode: newest archive covering it, and whether the loaded grid equals that archive.
        var latest: [CoverageSensorMode: MapCoverageArchiveEntry] = [:]
        var matchesLatest: [CoverageSensorMode: Bool] = [:]
        /// Samples painted into a mode while its incident was loading (merged in on install).
        var paintedDuringLoad: [CoverageSensorMode: MapCoverageGrid] = [:]

        func replacing(visual g: MapCoverageGrid) -> LoadedIncident {
            LoadedIncident(visual: g, ir: ir, archives: archives, latest: latest, matchesLatest: matchesLatest, paintedDuringLoad: paintedDuringLoad)
        }
        func replacing(ir g: MapCoverageGrid) -> LoadedIncident {
            LoadedIncident(visual: visual, ir: g, archives: archives, latest: latest, matchesLatest: matchesLatest, paintedDuringLoad: paintedDuringLoad)
        }
    }

    /// Loads the stored grids and archive list for an incident (disk I/O; call off the main thread).
    public static func loadIncidentData(_ id: String, directory: URL) throws -> LoadedIncident {
        let visual = MapCoverageGrid()
        let ir = MapCoverageGrid()
        try MapCoverageStore.loadModes(visual: visual, ir: ir, from: directory, incidentID: id)
        let archives = MapCoverageArchiveStore.list(cluesDirectory: directory, incidentID: id)
        var loaded = LoadedIncident(visual: visual, ir: ir, archives: archives)
        for m in CoverageSensorMode.allCases {
            let g = m == .ir ? ir : visual
            let latest = archives.first(where: { MapCoverageArchiveStore.covers($0, mode: m, cluesDirectory: directory) })
            loaded.latest[m] = latest
            loaded.matchesLatest[m] = latest != nil && g.count > 0
                && MapCoverageArchiveState.matchesArchive(directory: directory, incidentID: id, mode: m, grid: g, latest: latest!)
        }
        return loaded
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
        let mode = CoverageSensorMode.of(sample.sensor)
        let state = st(mode)
        if sample.hasSEI && settings.enabled {
            // Camera transition (Visual <-> IR): follow it on the displayed layer, even if the user
            // manually picked the other mode earlier. Same-mode frames never override a manual choice.
            let previous = lastLiveMode
            lastLiveMode = mode
            if let previous, previous != mode {
                selectedMode = mode
                userChoseModeWithCells = false
            }
            maybeAutoSwitch(mode)
        }
        let result = brush(for: mode).process(sample, grid: grid(for: mode), settings: settings)
        if result == .paint {
            let t = sample.timeMs
            state.firstSampleTimeMs = state.firstSampleTimeMs.map { min($0, t) } ?? t
            state.lastSampleTimeMs = state.lastSampleTimeMs.map { max($0, t) } ?? t
            grid(for: mode).firstSampleTimeMs = state.firstSampleTimeMs
            grid(for: mode).lastSampleTimeMs = state.lastSampleTimeMs
            if !sample.drone.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                state.lastDroneDesignator = sample.drone
            }
            state.hasUnarchivedChanges = true
            state.contentVersion += 1
        }
        lastSample = sample
        lastResult = result
        lastSampleAtMs = Int64(Date().timeIntervalSince1970 * 1000)
        return result
    }

    /// Live status text while coverage is enabled; nil when coverage is off.
    public func liveStatus(nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> String? {
        // Quiet unless coverage is on and SEI telemetry is present: no pill for non-SEI drones.
        if !displayVisible { return nil }
        // Saved/restored coverage shown without any live SEI this session: no "waiting" pill.
        if !seiAvailable { return seiSeen ? "Waiting for telemetry" : nil }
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
        firstSampleTimeMs = nil
        lastSampleTimeMs = nil
        lastDroneDesignator = ""
        hasUnarchivedChanges = false
        if let directory { try save(directory: directory) }
    }

    /// Reset Coverage: resets both Visual and IR coverage. Also rewrites the incident file so the reset survives a restart.
    public func resetAll(directory: URL?) throws {
        for m in CoverageSensorMode.allCases {
            grid(for: m).reset(); brush(for: m).reset()
            let state = st(m)
            state.firstSampleTimeMs = nil
            state.lastSampleTimeMs = nil
            state.lastDroneDesignator = ""
            state.hasUnarchivedChanges = false
        }
        if let directory { try save(directory: directory) }
    }

    private func modeRange(_ mode: CoverageSensorMode) -> (Int64?, Int64?) {
        let state = st(mode)
        let g = grid(for: mode)
        return (state.firstSampleTimeMs ?? g.firstSampleTimeMs, state.lastSampleTimeMs ?? g.lastSampleTimeMs)
    }

    /// Archive Coverage: snapshots the current dataset of this incident, whichever modes have cells: Visual only,
    /// IR only, or one combined "Visual + IR" snapshot. The snapshot is stamped with the latest coverage sample
    /// time of the snapshotted mode(s), or the wall clock when no sample time is known.
    @discardableResult
    public func archiveSnapshot(directory: URL, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) throws -> MapCoverageArchiveEntry {
        let hasVisual = visualGrid.count > 0
        let hasIR = irGrid.count > 0
        if !(hasVisual && hasIR) {
            let mode: CoverageSensorMode = hasIR ? .ir : .visual
            let (first, last) = modeRange(mode)
            return try archiveMode(mode, directory: directory, nowMs: last ?? first ?? nowMs)
        }
        let inc = incidentID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "standalone" : incidentID
        let (vFirst, vLast) = modeRange(.visual)
        let (iFirst, iLast) = modeRange(.ir)
        let stamp = [vLast, iLast].compactMap { $0 }.max() ?? [vFirst, iFirst].compactMap { $0 }.max() ?? nowMs
        let entry = try MapCoverageArchiveStore.archiveBoth(
            visual: visualGrid,
            ir: irGrid,
            settings: settings,
            cluesDirectory: directory,
            incidentID: inc,
            visualDrone: st(.visual).lastDroneDesignator,
            irDrone: st(.ir).lastDroneDesignator,
            visualStartMs: vFirst,
            visualEndMs: vLast,
            irStartMs: iFirst,
            irEndMs: iLast,
            archivedAtMs: stamp
        )
        for m in CoverageSensorMode.allCases {
            let state = st(m)
            state.hasUnarchivedChanges = false
            MapCoverageArchiveState.record(directory: directory, incidentID: incidentID, mode: m, grid: grid(for: m))
            state.lastArchivedAtMs = entry.archivedAtMs
            state.lastArchiveEntry = entry
        }
        return entry
    }

    /// Archives current coverage as a GeoTIFF + restorable grid snapshot + metadata.
    @discardableResult
    public func archive(directory: URL, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) throws -> MapCoverageArchiveEntry {
        let inc = incidentID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "standalone" : incidentID
        let entry = try MapCoverageArchiveStore.archive(
            grid: grid,
            settings: settings,
            cluesDirectory: directory,
            incidentID: inc,
            droneDesignator: lastDroneDesignator,
            startTimeMs: firstSampleTimeMs,
            endTimeMs: lastSampleTimeMs,
            archivedAtMs: nowMs,
            sensorMode: selectedMode
        )
        hasUnarchivedChanges = false
        MapCoverageArchiveState.record(directory: directory, incidentID: incidentID, mode: selectedMode, grid: grid)
        lastArchivedAtMs = entry.archivedAtMs
        lastArchiveEntry = entry
        return entry
    }


    // MARK: - Background-I/O variants (snapshot on the main thread, disk work elsewhere, finish on the main thread)

    public struct ArchiveJob: @unchecked Sendable {
        enum Kind { case single(CoverageSensorMode), both }
        let kind: Kind
        let visual: MapCoverageGrid
        let ir: MapCoverageGrid
        let settings: MapCoverageSettings
        let incidentID: String
        let visualDrone: String
        let irDrone: String
        let visualStart: Int64?
        let visualEnd: Int64?
        let irStart: Int64?
        let irEnd: Int64?
        let stamp: Int64?
        let nowMs: Int64
        let versions: [CoverageSensorMode: Int]
        let directory: URL

        /// Disk I/O: writes the archive files. Call off the main thread.
        public func run() throws -> MapCoverageArchiveEntry {
            switch kind {
            case .both:
                let stamp = [visualEnd, irEnd].compactMap { $0 }.max() ?? [visualStart, irStart].compactMap { $0 }.max() ?? nowMs
                let entry = try MapCoverageArchiveStore.archiveBoth(
                    visual: visual, ir: ir, settings: settings, cluesDirectory: directory, incidentID: incidentID,
                    visualDrone: visualDrone, irDrone: irDrone,
                    visualStartMs: visualStart, visualEndMs: visualEnd, irStartMs: irStart, irEndMs: irEnd,
                    archivedAtMs: stamp)
                for m in CoverageSensorMode.allCases {
                    MapCoverageArchiveState.record(directory: directory, incidentID: incidentID, mode: m, grid: m == .ir ? ir : visual)
                }
                return entry
            case .single(let mode):
                let g = mode == .ir ? ir : visual
                let entry = try MapCoverageArchiveStore.archive(
                    grid: g, settings: settings, cluesDirectory: directory, incidentID: incidentID,
                    droneDesignator: mode == .ir ? irDrone : visualDrone,
                    startTimeMs: mode == .ir ? irStart : visualStart,
                    endTimeMs: mode == .ir ? irEnd : visualEnd,
                    archivedAtMs: stamp ?? nowMs,
                    sensorMode: mode)
                MapCoverageArchiveState.record(directory: directory, incidentID: incidentID, mode: mode, grid: g)
                return entry
            }
        }
    }

    private var standaloneIncidentID: String {
        incidentID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "standalone" : incidentID
    }

    private func makeArchiveJob(kind: ArchiveJob.Kind, stamp: Int64?, nowMs: Int64, directory: URL) -> ArchiveJob {
        let (vFirst, vLast) = modeRange(.visual)
        let (iFirst, iLast) = modeRange(.ir)
        return ArchiveJob(kind: kind, visual: visualGrid.snapshotCopy(), ir: irGrid.snapshotCopy(), settings: settings,
                          incidentID: standaloneIncidentID,
                          visualDrone: st(.visual).lastDroneDesignator, irDrone: st(.ir).lastDroneDesignator,
                          visualStart: vFirst, visualEnd: vLast, irStart: iFirst, irEnd: iLast,
                          stamp: stamp, nowMs: nowMs,
                          versions: Dictionary(uniqueKeysWithValues: CoverageSensorMode.allCases.map { ($0, st($0).contentVersion) }),
                          directory: directory)
    }

    /// Archive Coverage snapshot job (same scope rules as archiveSnapshot).
    public func makeArchiveSnapshotJob(directory: URL, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> ArchiveJob {
        if !(visualGrid.count > 0 && irGrid.count > 0) {
            let mode: CoverageSensorMode = irGrid.count > 0 ? .ir : .visual
            let (first, last) = modeRange(mode)
            return makeArchiveJob(kind: .single(mode), stamp: last ?? first ?? nowMs, nowMs: nowMs, directory: directory)
        }
        return makeArchiveJob(kind: .both, stamp: nil, nowMs: nowMs, directory: directory)
    }

    /// Archive job for one mode.
    public func makeArchiveJob(mode: CoverageSensorMode, directory: URL, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> ArchiveJob {
        makeArchiveJob(kind: .single(mode), stamp: nowMs, nowMs: nowMs, directory: directory)
    }

    /// Records a finished archive job; modes painted since the snapshot stay marked unarchived.
    public func finishArchive(_ job: ArchiveJob, entry: MapCoverageArchiveEntry) {
        let modes: [CoverageSensorMode]
        switch job.kind {
        case .both: modes = CoverageSensorMode.allCases
        case .single(let m): modes = [m]
        }
        for m in modes {
            let state = st(m)
            if state.contentVersion == job.versions[m] { state.hasUnarchivedChanges = false }
            state.lastArchivedAtMs = entry.archivedAtMs
            state.lastArchiveEntry = entry
        }
    }

    public struct PublishPlan: Sendable {
        public let mode: CoverageSensorMode
        public let empty: Bool
        public let last: MapCoverageArchiveEntry?
        public let unarchived: Bool
        public let incidentID: String
    }

    public func publishPlan(mode: CoverageSensorMode) -> PublishPlan {
        PublishPlan(mode: mode, empty: grid(for: mode).count == 0, last: st(mode).lastArchiveEntry,
                    unarchived: st(mode).hasUnarchivedChanges, incidentID: incidentID)
    }

    public enum PublishStep: @unchecked Sendable {
        case done(MapCoveragePublishRequest)
        case archive
    }

    /// Disk I/O for preparePublish that does not need the live grid. Call off the main thread.
    public static func publishStep(_ plan: PublishPlan, directory: URL, settings: MapCoverageSettings,
                                   nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) throws -> PublishStep {
        if plan.empty {
            let saved = listArchivesFor(plan, directory: directory).first { entry in
                guard MapCoverageArchiveStore.covers(entry, mode: plan.mode, cluesDirectory: directory) else { return false }
                let url = MapCoverageArchiveStore.geoTiffURL(cluesDirectory: directory, entry: entry, mode: plan.mode)
                let size = ((try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? NSNumber)?.int64Value ?? 0
                return size > 0
            }
            guard let saved else { throw MapCoveragePublishError.noCoverage }
            return .done(try MapCoveragePublishRequest.build(entry: saved, geoTiffURL: renderPublishGeoTiff(directory: directory, entry: saved, mode: plan.mode, settings: settings)))
        }
        let last = plan.last.flatMap { MapCoverageArchiveStore.covers($0, mode: plan.mode, cluesDirectory: directory) ? $0 : nil }
        if plan.unarchived || last == nil { return .archive }
        if let existing = last, FileManager.default.fileExists(atPath: MapCoverageArchiveStore.geoTiffURL(cluesDirectory: directory, entry: existing, mode: plan.mode).path) {
            return .done(try MapCoveragePublishRequest.build(entry: existing, geoTiffURL: renderPublishGeoTiff(directory: directory, entry: existing, mode: plan.mode, settings: settings)))
        }
        return .archive
    }

    private static func listArchivesFor(_ plan: PublishPlan, directory: URL) -> [MapCoverageArchiveEntry] {
        let inc = plan.incidentID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "standalone" : plan.incidentID
        return MapCoverageArchiveStore.list(cluesDirectory: directory, incidentID: inc)
    }

    /// Disk I/O: renders the GeoTIFF to publish and builds the request. Call off the main thread.
    public static func publishRequest(entry: MapCoverageArchiveEntry, directory: URL, mode: CoverageSensorMode,
                                      settings: MapCoverageSettings) throws -> MapCoveragePublishRequest {
        try MapCoveragePublishRequest.build(entry: entry, geoTiffURL: renderPublishGeoTiff(directory: directory, entry: entry, mode: mode, settings: settings))
    }

    /// Publish guard: true when the saved grid behind `archiveId` for `mode` has at least one green cell.
    /// GeoTIFFs keep only green cells, so publishing without any would upload a blank sheet. Export is not guarded.
    /// If the saved grid cannot be loaded, publishing proceeds as before. Disk I/O: call off the main thread.
    public func publishHasGreenCoverage(directory: URL, mode: CoverageSensorMode, archiveId: String) -> Bool {
        Self.publishHasGreenCoverage(directory: directory, incidentID: incidentID, settings: settings, mode: mode, archiveId: archiveId)
    }

    /// Same publish guard from Sendable values only, so callers can run it off the main actor without capturing the controller.
    public static func publishHasGreenCoverage(directory: URL, incidentID: String, settings: MapCoverageSettings, mode: CoverageSensorMode, archiveId: String) -> Bool {
        let inc = incidentID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "standalone" : incidentID
        guard let entry = MapCoverageArchiveStore.list(cluesDirectory: directory, incidentID: inc).first(where: { $0.archiveId == archiveId }) else { return true }
        let g = MapCoverageGrid()
        guard (try? MapCoverageArchiveStore.loadModeGrid(g, cluesDirectory: directory, entry: entry, mode: mode)) == true else { return true }
        return MapCoverageGeoTiff.hasGreenCells(g, settings: settings)
    }

    public var currentSettings: MapCoverageSettings { settings }

    /// Ensures current coverage is archived to GeoTIFF and builds a publish/export request.
    public func preparePublish(directory: URL, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) throws -> MapCoveragePublishRequest {
        try preparePublish(directory: directory, mode: selectedMode, nowMs: nowMs)
    }

    /// Archives [mode]'s current grid without changing the displayed mode.
    private func archiveMode(_ mode: CoverageSensorMode, directory: URL, nowMs: Int64) throws -> MapCoverageArchiveEntry {
        if mode == selectedMode { return try archive(directory: directory, nowMs: nowMs) }
        let state = st(mode)
        let inc = incidentID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "standalone" : incidentID
        let entry = try MapCoverageArchiveStore.archive(
            grid: grid(for: mode),
            settings: settings,
            cluesDirectory: directory,
            incidentID: inc,
            droneDesignator: state.lastDroneDesignator,
            startTimeMs: state.firstSampleTimeMs,
            endTimeMs: state.lastSampleTimeMs,
            archivedAtMs: nowMs,
            sensorMode: mode
        )
        state.hasUnarchivedChanges = false
        MapCoverageArchiveState.record(directory: directory, incidentID: incidentID, mode: mode, grid: grid(for: mode))
        state.lastArchivedAtMs = entry.archivedAtMs
        state.lastArchiveEntry = entry
        return entry
    }

    /// Prepares the GeoTIFF for [mode] without changing the displayed mode.
    public func preparePublish(directory: URL, mode: CoverageSensorMode, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) throws -> MapCoveragePublishRequest {
        // Publishing does not need live telemetry: with no current cells, use the newest saved archive.
        // The GeoTIFF is always re-rendered from a grid snapshot so Export and Publish always carry the
        // bottom legend card, even when reusing an archive written by an older build.
        if grid(for: mode).count == 0 {
            let saved = listArchives(directory: directory).first { entry in
                guard MapCoverageArchiveStore.covers(entry, mode: mode, cluesDirectory: directory) else { return false }
                let url = MapCoverageArchiveStore.geoTiffURL(cluesDirectory: directory, entry: entry, mode: mode)
                let size = ((try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? NSNumber)?.int64Value ?? 0
                return size > 0
            }
            guard let saved else { throw MapCoveragePublishError.noCoverage }
            return try MapCoveragePublishRequest.build(entry: saved, geoTiffURL: publishGeoTiff(directory: directory, entry: saved, mode: mode))
        }
        let entry: MapCoverageArchiveEntry
        let state = st(mode)
        let last = state.lastArchiveEntry.flatMap { MapCoverageArchiveStore.covers($0, mode: mode, cluesDirectory: directory) ? $0 : nil }
        if state.hasUnarchivedChanges || last == nil {
            entry = try archiveMode(mode, directory: directory, nowMs: nowMs)
        } else if let existing = last, FileManager.default.fileExists(atPath: MapCoverageArchiveStore.geoTiffURL(cluesDirectory: directory, entry: existing, mode: mode).path) {
            entry = existing
        } else {
            entry = try archiveMode(mode, directory: directory, nowMs: nowMs)
        }
        return try MapCoveragePublishRequest.build(entry: entry, geoTiffURL: publishGeoTiff(directory: directory, entry: entry, mode: mode))
    }

    /// GeoTIFF to publish for `mode`. A combined snapshot's IR half is written beside its IR archive grid so the
    /// snapshot's own GeoTIFFs are left as archived.
    static func renderPublishGeoTiff(directory: URL, entry: MapCoverageArchiveEntry, mode: CoverageSensorMode, settings: MapCoverageSettings) throws -> URL {
        guard entry.isBoth, mode == .ir else {
            return MapCoverageArchiveStore.refreshGeoTiff(cluesDirectory: directory, entry: entry, settings: settings)
        }
        let target = MapCoverageArchiveStore.geoTiffURL(cluesDirectory: directory, entry: entry, mode: mode)
        let g = MapCoverageGrid()
        guard (try? MapCoverageArchiveStore.loadModeGrid(g, cluesDirectory: directory, entry: entry, mode: mode)) == true, g.hasOrigin, g.count > 0 else { return target }
        let tmpDir = directory.appendingPathComponent("coverage-publish-tmp", isDirectory: true)
        let tmp = try MapCoverageArchiveStore.archive(
            grid: g, settings: settings, cluesDirectory: tmpDir, incidentID: entry.incidentId,
            droneDesignator: entry.irDroneDesignator ?? entry.droneDesignator,
            startTimeMs: entry.irStartTimeMs, endTimeMs: entry.irEndTimeMs, archivedAtMs: entry.archivedAtMs, sensorMode: .ir)
        let rendered = MapCoverageArchiveStore.geoTiffURL(cluesDirectory: tmpDir, entry: tmp)
        if FileManager.default.fileExists(atPath: target.path) { try? FileManager.default.removeItem(at: target) }
        try FileManager.default.copyItem(at: rendered, to: target)
        try? FileManager.default.removeItem(at: tmpDir)
        return target
    }

    private func publishGeoTiff(directory: URL, entry: MapCoverageArchiveEntry, mode: CoverageSensorMode) throws -> URL {
        guard entry.isBoth, mode == .ir else {
            return MapCoverageArchiveStore.refreshGeoTiff(cluesDirectory: directory, entry: entry, settings: settings)
        }
        let target = MapCoverageArchiveStore.geoTiffURL(cluesDirectory: directory, entry: entry, mode: mode)
        let g = MapCoverageGrid()
        guard (try? MapCoverageArchiveStore.loadModeGrid(g, cluesDirectory: directory, entry: entry, mode: mode)) == true, g.hasOrigin, g.count > 0 else { return target }
        let tmpDir = directory.appendingPathComponent("coverage-publish-tmp", isDirectory: true)
        let tmp = try MapCoverageArchiveStore.archive(
            grid: g, settings: settings, cluesDirectory: tmpDir, incidentID: entry.incidentId,
            droneDesignator: entry.irDroneDesignator ?? entry.droneDesignator,
            startTimeMs: entry.irStartTimeMs, endTimeMs: entry.irEndTimeMs, archivedAtMs: entry.archivedAtMs, sensorMode: .ir)
        let rendered = MapCoverageArchiveStore.geoTiffURL(cluesDirectory: tmpDir, entry: tmp)
        if FileManager.default.fileExists(atPath: target.path) { try? FileManager.default.removeItem(at: target) }
        try FileManager.default.copyItem(at: rendered, to: target)
        try? FileManager.default.removeItem(at: tmpDir)
        return target
    }

    @discardableResult
    public func markPublished(
        directory: URL,
        entry: MapCoverageArchiveEntry,
        nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        sheetID: String? = nil,
        mapID: String? = nil
    ) throws -> MapCoverageArchiveEntry {
        let updated = try MapCoverageArchiveStore.markPublished(
            cluesDirectory: directory, entry: entry, publishedAtMs: nowMs,
            sheetID: sheetID.map { Optional($0) } ?? nil, mapID: mapID.map { Optional($0) } ?? nil)
        for m in CoverageSensorMode.allCases where st(m).lastArchiveEntry?.archiveId == updated.archiveId { st(m).lastArchiveEntry = updated }
        return updated
    }

    /// Records an archive entry whose published marks were rewritten off the main thread.
    public func noteArchiveUpdated(_ updated: MapCoverageArchiveEntry) {
        for m in CoverageSensorMode.allCases where st(m).lastArchiveEntry?.archiveId == updated.archiveId { st(m).lastArchiveEntry = updated }
    }

    /// Clears published marks and stored sheet ids for this incident's archives after removal from CalTopo.
    public func clearPublished(directory: URL) {
        for e in listArchives(directory: directory) where e.publishedAtMs != nil || e.publishedSheetID != nil {
            var updated = e
            updated.publishedAtMs = nil
            updated.publishedSheetID = nil
            updated.publishedMapID = nil
            let url = MapCoverageArchiveStore.metaURL(cluesDirectory: directory, entry: updated)
            try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            if let data = try? JSONEncoder().encode(updated) { try? data.write(to: url, options: .atomic) }
            for m in CoverageSensorMode.allCases where st(m).lastArchiveEntry?.archiveId == updated.archiveId { st(m).lastArchiveEntry = updated }
        }
    }

    /// Clears published marks for one mode's archives after removing that mode's sheet.
    public func clearPublished(directory: URL, mode: CoverageSensorMode) {
        for e in listArchives(directory: directory) where MapCoverageArchiveStore.sensorMode(of: e, cluesDirectory: directory) == mode {
            guard e.publishedAtMs != nil || e.publishedSheetID != nil else { continue }
            var updated = e
            updated.publishedAtMs = nil
            updated.publishedSheetID = nil
            updated.publishedMapID = nil
            let url = MapCoverageArchiveStore.metaURL(cluesDirectory: directory, entry: updated)
            try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            if let data = try? JSONEncoder().encode(updated) { try? data.write(to: url, options: .atomic) }
            for m in CoverageSensorMode.allCases where st(m).lastArchiveEntry?.archiveId == updated.archiveId { st(m).lastArchiveEntry = updated }
        }
    }

    /// True when both Visual and IR can be published: each has current cells, or a saved archive for this incident.
    /// Independent of which mode is currently selected.
    public func bothModesPublishable(directory: URL) -> Bool {
        let archives = listArchives(directory: directory)
        return CoverageSensorMode.allCases.allSatisfy { mode in
            grid(for: mode).count > 0 || archives.contains { MapCoverageArchiveStore.covers($0, mode: mode, cluesDirectory: directory) }
        }
    }

    public func listArchives(directory: URL) -> [MapCoverageArchiveEntry] {
        let inc = incidentID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "standalone" : incidentID
        return MapCoverageArchiveStore.list(cluesDirectory: directory, incidentID: inc)
    }

    /// With `merge` and an active grid that already has cells, the archived cells are merged into it instead of replacing it.
    /// Writes restored archive-state markers. Disk I/O: call off the main thread.
    public static func recordRestoredMarkers(directory: URL, incidentID: String, markers: [(CoverageSensorMode, MapCoverageGrid)]) {
        for (m, g) in markers { MapCoverageArchiveState.record(directory: directory, incidentID: incidentID, mode: m, grid: g) }
    }

    /// Modes whose grid equals the archive just restored into them (not merged). Their archive-state marker is
    /// written off the main thread by the caller, matching the synchronous restore paths.
    public func restoredMarkerModes() -> [CoverageSensorMode] {
        CoverageSensorMode.allCases.filter { !st($0).hasUnarchivedChanges && grid(for: $0).count > 0 && st($0).lastArchiveEntry != nil }
    }

    /// Applies archive grids already read off the main thread, mirroring restoreArchive(_:directory:merge:modeFilter:).
    /// The incident save and archive-state records are left to the caller (background I/O).
    @discardableResult
    public func installRestored(_ entry: MapCoverageArchiveEntry, data: RestoreData, merge: Bool) -> Bool {
        func applyBothMode(_ archived: MapCoverageGrid, _ m: CoverageSensorMode) {
            let (start, end) = MapCoverageArchiveStore.timeRange(of: entry, mode: m)
            let target = grid(for: m)
            let state = st(m)
            brush(for: m).reset()
            if merge && target.count > 0 {
                if target.firstSampleTimeMs == nil { target.firstSampleTimeMs = state.firstSampleTimeMs }
                if target.lastSampleTimeMs == nil { target.lastSampleTimeMs = state.lastSampleTimeMs }
                if archived.firstSampleTimeMs == nil { archived.firstSampleTimeMs = start }
                if archived.lastSampleTimeMs == nil { archived.lastSampleTimeMs = end }
                target.merge(from: archived)
                state.firstSampleTimeMs = target.firstSampleTimeMs
                state.lastSampleTimeMs = target.lastSampleTimeMs
                state.hasUnarchivedChanges = true
            } else {
                target.copyFrom(archived)
                target.firstSampleTimeMs = start
                target.lastSampleTimeMs = end
                state.firstSampleTimeMs = start
                state.lastSampleTimeMs = end
                state.lastDroneDesignator = m == .ir ? (entry.irDroneDesignator ?? entry.droneDesignator) : entry.droneDesignator
                state.lastArchivedAtMs = entry.archivedAtMs
                state.lastArchiveEntry = entry
                state.hasUnarchivedChanges = false
                state.contentVersion &+= 1
            }
        }
        if let both = data.both {
            for m in CoverageSensorMode.allCases {
                guard let g = both[m] else { return false }
                applyBothMode(g, m)
            }
            userChoseModeWithCells = grid(for: selectedMode).count > 0
            return true
        }
        guard let archived = data.single, let m = data.mode else { return false }
        if entry.isBoth {
            applyBothMode(archived, m)
            userChoseModeWithCells = grid(for: selectedMode).count > 0
            return true
        }
        if merge && grid(for: m).count > 0 {
            let target = grid(for: m)
            if target.firstSampleTimeMs == nil { target.firstSampleTimeMs = st(m).firstSampleTimeMs }
            if target.lastSampleTimeMs == nil { target.lastSampleTimeMs = st(m).lastSampleTimeMs }
            if archived.firstSampleTimeMs == nil { archived.firstSampleTimeMs = entry.startTimeMs }
            if archived.lastSampleTimeMs == nil { archived.lastSampleTimeMs = entry.endTimeMs }
            target.merge(from: archived)
            let state = st(m)
            state.firstSampleTimeMs = target.firstSampleTimeMs
            state.lastSampleTimeMs = target.lastSampleTimeMs
            selectedMode = m
            userChoseModeWithCells = target.count > 0
            brush(for: m).reset()
            state.hasUnarchivedChanges = true
            return true
        }
        let target = grid(for: m)
        target.copyFrom(archived)
        selectedMode = m
        userChoseModeWithCells = target.count > 0
        brush(for: m).reset()
        firstSampleTimeMs = entry.startTimeMs
        lastSampleTimeMs = entry.endTimeMs
        target.firstSampleTimeMs = entry.startTimeMs
        target.lastSampleTimeMs = entry.endTimeMs
        lastDroneDesignator = entry.droneDesignator
        lastArchivedAtMs = entry.archivedAtMs
        lastArchiveEntry = entry
        hasUnarchivedChanges = false
        return true
    }

    public func restoreArchive(_ entry: MapCoverageArchiveEntry, directory: URL, merge: Bool) throws -> Bool {
        try restoreArchive(entry, directory: directory, merge: merge, modeFilter: nil)
    }

    /// Restores an archived snapshot. With `modeFilter`, only that mode's coverage is restored (from a combined
    /// "Visual + IR" snapshot, or from a single-mode snapshot of that mode); the other mode is left untouched.
    @discardableResult
    public func restoreArchive(_ entry: MapCoverageArchiveEntry, directory: URL, merge: Bool, modeFilter: CoverageSensorMode?) throws -> Bool {
        if entry.isBoth, let modeFilter { return try restoreBothMode(entry, directory: directory, merge: merge, mode: modeFilter) }
        if entry.isBoth { return try restoreBoth(entry, directory: directory, merge: merge) }
        if let modeFilter, MapCoverageArchiveStore.sensorMode(of: entry, cluesDirectory: directory) != modeFilter { return false }
        let mode = MapCoverageArchiveStore.sensorMode(of: entry, cluesDirectory: directory)
        if merge && grid(for: mode).count > 0 { return try mergeArchive(entry, directory: directory, mode: mode) }
        return try restoreArchive(entry, directory: directory)
    }

    private func mergeArchive(_ entry: MapCoverageArchiveEntry, directory: URL, mode: CoverageSensorMode) throws -> Bool {
        let archived = MapCoverageGrid()
        guard try MapCoverageArchiveStore.loadGrid(archived, cluesDirectory: directory, entry: entry, mode: mode) else { return false }
        let target = grid(for: mode)
        if target.firstSampleTimeMs == nil { target.firstSampleTimeMs = st(mode).firstSampleTimeMs }
        if target.lastSampleTimeMs == nil { target.lastSampleTimeMs = st(mode).lastSampleTimeMs }
        if archived.firstSampleTimeMs == nil { archived.firstSampleTimeMs = entry.startTimeMs }
        if archived.lastSampleTimeMs == nil { archived.lastSampleTimeMs = entry.endTimeMs }
        target.merge(from: archived)
        let state = st(mode)
        state.firstSampleTimeMs = target.firstSampleTimeMs
        state.lastSampleTimeMs = target.lastSampleTimeMs
        selectedMode = mode
        userChoseModeWithCells = target.count > 0
        brush(for: mode).reset()
        state.hasUnarchivedChanges = true
        try save(directory: directory)
        return true
    }

    /// Restores only `mode` from a combined "Visual + IR" snapshot; the other mode's grid and state are untouched.
    private func restoreBothMode(_ entry: MapCoverageArchiveEntry, directory: URL, merge: Bool, mode: CoverageSensorMode) throws -> Bool {
        let archived = MapCoverageGrid()
        guard try MapCoverageArchiveStore.loadModeGrid(archived, cluesDirectory: directory, entry: entry, mode: mode) else { return false }
        let (start, end) = MapCoverageArchiveStore.timeRange(of: entry, mode: mode)
        let target = grid(for: mode)
        let state = st(mode)
        brush(for: mode).reset()
        if merge && target.count > 0 {
            if target.firstSampleTimeMs == nil { target.firstSampleTimeMs = state.firstSampleTimeMs }
            if target.lastSampleTimeMs == nil { target.lastSampleTimeMs = state.lastSampleTimeMs }
            if archived.firstSampleTimeMs == nil { archived.firstSampleTimeMs = start }
            if archived.lastSampleTimeMs == nil { archived.lastSampleTimeMs = end }
            target.merge(from: archived)
            state.firstSampleTimeMs = target.firstSampleTimeMs
            state.lastSampleTimeMs = target.lastSampleTimeMs
            state.hasUnarchivedChanges = true
        } else {
            target.copyFrom(archived)
            target.firstSampleTimeMs = start
            target.lastSampleTimeMs = end
            state.firstSampleTimeMs = start
            state.lastSampleTimeMs = end
            state.lastDroneDesignator = mode == .ir ? (entry.irDroneDesignator ?? entry.droneDesignator) : entry.droneDesignator
            state.lastArchivedAtMs = entry.archivedAtMs
            state.lastArchiveEntry = entry
            state.hasUnarchivedChanges = false
            MapCoverageArchiveState.record(directory: directory, incidentID: incidentID, mode: mode, grid: target)
        }
        userChoseModeWithCells = grid(for: selectedMode).count > 0
        try save(directory: directory)
        return true
    }

    /// Restores a combined "Visual + IR" snapshot into both modes (merging each mode that already has cells when `merge`).
    private func restoreBoth(_ entry: MapCoverageArchiveEntry, directory: URL, merge: Bool) throws -> Bool {
        var loaded: [CoverageSensorMode: MapCoverageGrid] = [:]
        for m in CoverageSensorMode.allCases {
            let g = MapCoverageGrid()
            guard try MapCoverageArchiveStore.loadModeGrid(g, cluesDirectory: directory, entry: entry, mode: m) else { return false }
            loaded[m] = g
        }
        for m in CoverageSensorMode.allCases {
            guard let archived = loaded[m] else { return false }
            let (start, end) = MapCoverageArchiveStore.timeRange(of: entry, mode: m)
            let target = grid(for: m)
            let state = st(m)
            brush(for: m).reset()
            if merge && target.count > 0 {
                if target.firstSampleTimeMs == nil { target.firstSampleTimeMs = state.firstSampleTimeMs }
                if target.lastSampleTimeMs == nil { target.lastSampleTimeMs = state.lastSampleTimeMs }
                if archived.firstSampleTimeMs == nil { archived.firstSampleTimeMs = start }
                if archived.lastSampleTimeMs == nil { archived.lastSampleTimeMs = end }
                target.merge(from: archived)
                state.firstSampleTimeMs = target.firstSampleTimeMs
                state.lastSampleTimeMs = target.lastSampleTimeMs
                state.hasUnarchivedChanges = true
            } else {
                target.copyFrom(archived)
                target.firstSampleTimeMs = start
                target.lastSampleTimeMs = end
                state.firstSampleTimeMs = start
                state.lastSampleTimeMs = end
                state.lastDroneDesignator = m == .ir ? (entry.irDroneDesignator ?? entry.droneDesignator) : entry.droneDesignator
                state.lastArchivedAtMs = entry.archivedAtMs
                state.lastArchiveEntry = entry
                state.hasUnarchivedChanges = false
                MapCoverageArchiveState.record(directory: directory, incidentID: incidentID, mode: m, grid: target)
            }
        }
        userChoseModeWithCells = grid(for: selectedMode).count > 0
        try save(directory: directory)
        return true
    }

    @discardableResult
    public func restoreArchive(_ entry: MapCoverageArchiveEntry, directory: URL) throws -> Bool {
        if entry.isBoth { return try restoreBoth(entry, directory: directory, merge: false) }
        let mode = MapCoverageArchiveStore.sensorMode(of: entry, cluesDirectory: directory)
        let ok = try MapCoverageArchiveStore.loadGrid(grid(for: mode), cluesDirectory: directory, entry: entry, mode: mode)
        if ok {
            selectedMode = mode
            userChoseModeWithCells = grid(for: mode).count > 0
            brush(for: mode).reset()
            firstSampleTimeMs = entry.startTimeMs
            lastSampleTimeMs = entry.endTimeMs
            grid(for: mode).firstSampleTimeMs = entry.startTimeMs
            grid(for: mode).lastSampleTimeMs = entry.endTimeMs
            lastDroneDesignator = entry.droneDesignator
            lastArchivedAtMs = entry.archivedAtMs
            lastArchiveEntry = entry
            hasUnarchivedChanges = false
            MapCoverageArchiveState.record(directory: directory, incidentID: incidentID, mode: mode, grid: grid(for: mode))
            try save(directory: directory)
        }
        return ok
    }

    /// Shading for display: best visible or IR resolution of the cell against its threshold.
    public func shading(_ cell: MapCoverageCell) -> (r: Double, g: Double, b: Double, a: Double) {
        let visible = max(cell.bestPixelsPerFoot[0], cell.bestPixelsPerFoot[1])
        let ir = cell.bestPixelsPerFoot[2]
        let vRatio = settings.requiredPixelsPerFoot > 0 ? visible / settings.requiredPixelsPerFoot : 0
        let irRatio = settings.requiredIRPixelsPerFoot > 0 ? ir / settings.requiredIRPixelsPerFoot : 0
        guard max(vRatio, irRatio) > 0 else { return (0, 0, 0, 0) }
        // Cumulative POD across distinct passes, against the target of the sensor that saw the cell.
        let passes = cell.scoringPassDwells()
        let md = settings.minDwellSeconds
        let pod = max(visible > 0 ? MapCoveragePod.cumulativeDwell(passes, target: settings.requiredPixelsPerFoot, minDwellSeconds: md) : 0,
                      ir > 0 ? MapCoveragePod.cumulativeDwell(passes, target: settings.requiredIRPixelsPerFoot, minDwellSeconds: md) : 0)
        let scored = MapCoveragePod.colorRatio(pod)
        // Seen only in passes shorter than 0.2 s of dwell: not scored, transparent.
        if !(scored > 0), MapCoveragePod.dwellUnscored(passes) { return (0, 0, 0, 0) }
        // Only passes below the resolvability floor: still show the cell as weak (red).
        let ratio = scored > 0 ? scored : 0.01
        let greenDepth = MapCoveragePod.greenDepth(pod: pod, passes: passes, minDwellSeconds: md)
        // Bidirectional on: cells seen from one direction only are dimmed, as in the GeoTIFF.
        let maxAlpha = (settings.bidirectional && !cell.bidirectionalCovered) ? MapCoverageGeoTiff.singleDirectionAlpha : 0.45
        let minAlpha = min(Self.minShadingAlpha, maxAlpha)
        let alpha = scored > 0 ? minAlpha + (maxAlpha - minAlpha) * min(1, ratio) : minAlpha
        return MapCoverageColor.rgba(pixelsPerFoot: ratio, required: 1, alpha: alpha, greenDepth: greenDepth)
    }
}

/// Tracks whether a mode's grid changed since it was last archived, by content rather than cell count.
/// The archived grid snapshot is stored next to the incident file so the state survives restarts.
enum MapCoverageArchiveState {
    static func markerURL(directory: URL, incidentID: String, mode: CoverageSensorMode) -> URL {
        let base = MapCoverageStore.fileName(incidentID: incidentID, mode: mode)
        let stem = base.hasSuffix(".json") ? String(base.dropLast(5)) : base
        return directory.appendingPathComponent("\(stem).archived.grid.json")
    }

    static func record(directory: URL, incidentID: String, mode: CoverageSensorMode, grid: MapCoverageGrid) {
        guard let data = try? grid.encoded() else { return }
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try? data.write(to: markerURL(directory: directory, incidentID: incidentID, mode: mode), options: .atomic)
    }

    private static func sameContent(_ a: MapCoverageGrid, _ b: MapCoverageGrid) -> Bool {
        guard a.count == b.count, let da = try? a.encoded(), let db = try? b.encoded() else { return false }
        let ga = MapCoverageGrid(); let gb = MapCoverageGrid()
        guard (try? ga.load(da)) != nil, (try? gb.load(db)) != nil else { return false }
        // The coverage time range is metadata, not grid content.
        ga.firstSampleTimeMs = nil; ga.lastSampleTimeMs = nil
        gb.firstSampleTimeMs = nil; gb.lastSampleTimeMs = nil
        guard let na = try? ga.encoded(), let nb = try? gb.encoded() else { return false }
        return na == nb
    }

    /// True when `grid` is identical to the grid recorded at the last archive (or, for older data, to `latest`'s snapshot).
    static func matchesArchive(directory: URL, incidentID: String, mode: CoverageSensorMode, grid: MapCoverageGrid, latest: MapCoverageArchiveEntry) -> Bool {
        let marker = markerURL(directory: directory, incidentID: incidentID, mode: mode)
        if let data = try? MapCoverageGzip.readJSON(marker) {
            let recorded = MapCoverageGrid()
            if (try? recorded.load(data)) != nil { return sameContent(recorded, grid) }
        }
        let archived = MapCoverageGrid()
        let loaded = (try? MapCoverageArchiveStore.loadGrid(archived, cluesDirectory: directory, entry: latest, mode: mode)) ?? false
        return loaded && sameContent(archived, grid)
    }
}


/// Archive grids read off the main thread for a restore: "both" for a combined snapshot restored into both modes,
/// otherwise "single" with its "mode".
public struct RestoreData: @unchecked Sendable {
    public let mode: CoverageSensorMode?
    public let single: MapCoverageGrid?
    public let both: [CoverageSensorMode: MapCoverageGrid]?
    public init(mode: CoverageSensorMode?, single: MapCoverageGrid?, both: [CoverageSensorMode: MapCoverageGrid]?) {
        self.mode = mode
        self.single = single
        self.both = both
    }
}
