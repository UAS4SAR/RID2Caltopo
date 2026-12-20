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
        return s
    }

    public func save(_ settings: MapCoverageSettings) {
        defaults.set(settings.enabled, forKey: "coverage_enabled")
        defaults.set(settings.pitchGateDegrees, forKey: "coverage_pitch_gate_deg")
        defaults.set(settings.bidirectional, forKey: "coverage_bidirectional")
        defaults.set(settings.requiredPixelsPerFoot, forKey: "coverage_required_ppf")
        defaults.set(settings.requiredIRPixelsPerFoot, forKey: "coverage_required_ir_ppf")
        defaults.set(settings.targetPreset, forKey: "coverage_target_preset")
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
        try MapCoverageStore.loadModes(visual: visualGrid, ir: irGrid, from: directory, incidentID: id)
        let archives = MapCoverageArchiveStore.list(cluesDirectory: directory, incidentID: id)
        for m in CoverageSensorMode.allCases {
            let g = grid(for: m)
            let state = st(m)
            let latest = archives.first(where: { MapCoverageArchiveStore.sensorMode(of: $0, cluesDirectory: directory) == m })
            let matches = latest != nil && g.count > 0
                && MapCoverageArchiveState.matchesArchive(directory: directory, incidentID: id, mode: m, grid: g, latest: latest!)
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
                guard MapCoverageArchiveStore.sensorMode(of: entry, cluesDirectory: directory) == mode else { return false }
                let url = MapCoverageArchiveStore.geoTiffURL(cluesDirectory: directory, entry: entry)
                let size = ((try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? NSNumber)?.int64Value ?? 0
                return size > 0
            }
            guard let saved else { throw MapCoveragePublishError.noCoverage }
            return try MapCoveragePublishRequest.build(entry: saved, geoTiffURL: MapCoverageArchiveStore.refreshGeoTiff(cluesDirectory: directory, entry: saved, settings: settings))
        }
        let entry: MapCoverageArchiveEntry
        let state = st(mode)
        let last = state.lastArchiveEntry.flatMap { MapCoverageArchiveStore.sensorMode(of: $0, cluesDirectory: directory) == mode ? $0 : nil }
        if state.hasUnarchivedChanges || last == nil {
            entry = try archiveMode(mode, directory: directory, nowMs: nowMs)
        } else if let existing = last, FileManager.default.fileExists(atPath: MapCoverageArchiveStore.geoTiffURL(cluesDirectory: directory, entry: existing).path) {
            entry = existing
        } else {
            entry = try archiveMode(mode, directory: directory, nowMs: nowMs)
        }
        return try MapCoveragePublishRequest.build(entry: entry, geoTiffURL: MapCoverageArchiveStore.refreshGeoTiff(cluesDirectory: directory, entry: entry, settings: settings))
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
            grid(for: mode).count > 0 || archives.contains { MapCoverageArchiveStore.sensorMode(of: $0, cluesDirectory: directory) == mode }
        }
    }

    public func listArchives(directory: URL) -> [MapCoverageArchiveEntry] {
        let inc = incidentID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "standalone" : incidentID
        return MapCoverageArchiveStore.list(cluesDirectory: directory, incidentID: inc)
    }

    @discardableResult
    public func restoreArchive(_ entry: MapCoverageArchiveEntry, directory: URL) throws -> Bool {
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
        let passes = cell.scoringPasses()
        let pod = max(visible > 0 ? MapCoveragePod.cumulative(passes, target: settings.requiredPixelsPerFoot) : 0,
                      ir > 0 ? MapCoveragePod.cumulative(passes, target: settings.requiredIRPixelsPerFoot) : 0)
        let scored = MapCoveragePod.colorRatio(pod)
        // Only passes below the resolvability floor: still show the cell as weak (red).
        let ratio = scored > 0 ? scored : 0.01
        // Bidirectional on: cells seen from one direction only are dimmed, as in the GeoTIFF.
        let maxAlpha = (settings.bidirectional && !cell.bidirectionalCovered) ? MapCoverageGeoTiff.singleDirectionAlpha : 0.45
        let minAlpha = min(Self.minShadingAlpha, maxAlpha)
        let alpha = scored > 0 ? minAlpha + (maxAlpha - minAlpha) * min(1, ratio) : minAlpha
        return MapCoverageColor.rgba(pixelsPerFoot: ratio, required: 1, alpha: alpha)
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
        if let data = try? Data(contentsOf: marker) {
            let recorded = MapCoverageGrid()
            if (try? recorded.load(data)) != nil { return sameContent(recorded, grid) }
        }
        let archived = MapCoverageGrid()
        let loaded = (try? MapCoverageArchiveStore.loadGrid(archived, cluesDirectory: directory, entry: latest, mode: mode)) ?? false
        return loaded && sameContent(archived, grid)
    }
}
