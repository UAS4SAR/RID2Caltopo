package org.ncssar.rid2caltopo.coverage

import android.content.SharedPreferences

/**
 * Phase 1 coverage controller: toggle, Reset, settings and per-incident persistence.
 * UI-independent so the gear-menu entry can call it without owning coverage logic.
 */
class MapCoverageController(
    private val prefs: MapCoverageSettingsStore,
    private val visualGrid: MapCoverageGrid = MapCoverageGrid(),
    private val visualBrush: MapCoverageBrush = MapCoverageBrush(),
    /** When false, stored settings are not read here (no disk I/O); call [loadStoredSettings] later, e.g. on an I/O thread. */
    loadSettingsNow: Boolean = true,
) {
    private val irGrid = MapCoverageGrid()
    private val irBrush = MapCoverageBrush()

    private class ModeState {
        var firstSampleTimeMs: Long? = null
        var lastSampleTimeMs: Long? = null
        var lastDroneDesignator: String = ""
        var hasUnarchivedChanges: Boolean = false
        var lastArchivedAtMs: Long? = null
        var lastArchiveEntry: MapCoverageArchiveEntry? = null
        fun clearSession() {
            firstSampleTimeMs = null; lastSampleTimeMs = null; lastDroneDesignator = ""
            lastArchivedAtMs = null; lastArchiveEntry = null
        }
    }
    private val modeStates = mapOf(CoverageSensorMode.VISUAL to ModeState(), CoverageSensorMode.IR to ModeState())
    private fun st(mode: CoverageSensorMode = selectedMode) = modeStates.getValue(mode)

    /** Mode shown on the map and acted on by Save/Export/Reset/Publish/Remove/Restore. */
    var selectedMode: CoverageSensorMode = CoverageSensorMode.VISUAL
        private set
    private var userChoseModeWithCells = false
    /** Detected sensor mode of the previous live SEI frame (camera transition tracking). */
    private var lastLiveMode: CoverageSensorMode? = null

    fun gridFor(mode: CoverageSensorMode): MapCoverageGrid = if (mode == CoverageSensorMode.IR) irGrid else visualGrid
    private fun brushFor(mode: CoverageSensorMode): MapCoverageBrush = if (mode == CoverageSensorMode.IR) irBrush else visualBrush

    /** The selected mode's grid (overlay, counts). */
    val grid: MapCoverageGrid get() = gridFor(selectedMode)
    val brush: MapCoverageBrush get() = brushFor(selectedMode)
    val totalCellCount: Int get() = visualGrid.count + irGrid.count

    fun cellCount(mode: CoverageSensorMode): Int = gridFor(mode).count
    fun hasUnarchivedChanges(mode: CoverageSensorMode): Boolean = st(mode).hasUnarchivedChanges

    /** User picked a mode in the selector. */
    fun selectMode(mode: CoverageSensorMode) {
        selectedMode = mode
        userChoseModeWithCells = gridFor(mode).count > 0
    }

    /**
     * Auto-switch: when the displayed mode has no cells and live telemetry arrives for the other mode,
     * show that mode, unless the user explicitly chose a mode that has cells.
     */
    private fun maybeAutoSwitch(mode: CoverageSensorMode) {
        if (mode == selectedMode) return
        if (grid.count > 0) return
        if (userChoseModeWithCells && grid.count > 0) return
        selectedMode = mode
        userChoseModeWithCells = false
    }
    @Volatile var settings: MapCoverageSettings = if (loadSettingsNow) prefs.load() else MapCoverageSettings(enabled = true)
        private set
    /** False until stored settings have been read (always true when loaded in the constructor). */
    @Volatile var storedSettingsLoaded: Boolean = loadSettingsNow
        private set
    private var settingsChangedBeforeLoad = false
    var incidentId: String = ""
        private set
    /** True when the current stream carries SEI telemetry; without it coverage is unsupported. */
    var seiAvailable: Boolean = false
        private set

    /**
     * Coverage is actually recording/showing only when the user setting is on AND SEI telemetry is available.
     * The setting defaults to on; without SEI, coverage stays inactive and quiet.
     */
    val active: Boolean get() = settings.enabled && seiAvailable

    /** True once SEI telemetry has been seen since start. Latched, so a telemetry dropout does not hide coverage. */
    var seiSeen: Boolean = false
        private set

    /** Earliest/latest painted sample timestamps in the current coverage session (epoch ms). */
    var firstSampleTimeMs: Long?
        get() = st().firstSampleTimeMs
        private set(v) { st().firstSampleTimeMs = v }
    var lastSampleTimeMs: Long?
        get() = st().lastSampleTimeMs
        private set(v) { st().lastSampleTimeMs = v }
    /** Most recent drone designator painted in this session. */
    var lastDroneDesignator: String
        get() = st().lastDroneDesignator
        private set(v) { st().lastDroneDesignator = v }
    /** True when painted cells exist that have not yet been archived (for Reset warning & Publish). */
    var hasUnarchivedChanges: Boolean
        get() = st().hasUnarchivedChanges
        private set(v) { st().hasUnarchivedChanges = v }
    /** Timestamp of the most recent archive for this session, if any. */
    var lastArchivedAtMs: Long?
        get() = st().lastArchivedAtMs
        private set(v) { st().lastArchivedAtMs = v }
    /** Most recent archive entry created or matched for this incident. */
    var lastArchiveEntry: MapCoverageArchiveEntry?
        get() = st().lastArchiveEntry
        private set(v) { st().lastArchiveEntry = v }

    /**
     * Coverage is shown when the toggle is on and SEI has been seen (or cells exist, e.g. loaded from the incident
     * file). Painted coverage stays visible through telemetry dropouts; only the toggle off or Reset hides it.
     */
    val displayVisible: Boolean get() = settings.enabled && (seiAvailable || seiSeen || totalCellCount > 0)

    /** The toggle can be turned on only while SEI telemetry is available. */
    val toggleEnabled: Boolean get() = seiAvailable
    val toggleUnavailableReason: String?
        get() = if (seiAvailable) null else "Coverage needs SEI telemetry from the drone's video stream."

    /**
     * Reads stored settings (disk I/O; call off the main thread) and applies them unless settings were
     * changed after construction, in which case the newer in-memory settings win and are saved.
     */
    @Synchronized
    fun loadStoredSettings() {
        if (storedSettingsLoaded) return
        val loaded = prefs.load()
        val explicit = prefs.hasExplicitEnabled()
        if (settingsChangedBeforeLoad) {
            prefs.save(settings)
        } else {
            settings = loaded
            userChoseEnabled = explicit
        }
        storedSettingsLoaded = true
    }

    @Synchronized
    fun updateSettings(transform: (MapCoverageSettings) -> MapCoverageSettings) {
        if (!storedSettingsLoaded) settingsChangedBeforeLoad = true
        settings = transform(settings)
        prefs.save(settings)
    }

    private var userChoseEnabled = if (loadSettingsNow) prefs.hasExplicitEnabled() else false

    @Synchronized
    fun setSeiAvailable(available: Boolean) {
        seiAvailable = available
        if (available) seiSeen = true
        // Default on when SEI is available, unless the user explicitly turned coverage off.
        if (available && !settings.enabled && !userChoseEnabled) updateSettings { it.copy(enabled = true) }
    }

    /** Toggle. Turning on fails (returns false) when SEI telemetry is unavailable. */
    @Synchronized
    fun setEnabled(enabled: Boolean): Boolean {
        if (enabled && !seiAvailable) return false
        updateSettings { it.copy(enabled = enabled) }
        userChoseEnabled = true
        if (!enabled) brush.reset()
        return true
    }

    fun setPitchGateDegrees(degrees: Double) {
        if (degrees.isFinite() && degrees in -90.0..0.0) updateSettings { it.copy(pitchGateDegrees = degrees) }
    }

    fun setBidirectional(on: Boolean) = updateSettings { it.copy(bidirectional = on) }

    /** Target Size preset. Named presets set both Visual and IR thresholds; Custom keeps the current thresholds. */
    fun setTargetPreset(preset: MapCoverageTargetPreset) = updateSettings {
        if (preset == MapCoverageTargetPreset.CUSTOM) it.copy(targetPreset = preset.key)
        else it.copy(targetPreset = preset.key, requiredPixelsPerFoot = preset.visualPxPerFoot, requiredIRPixelsPerFoot = preset.irPxPerFoot)
    }

    /** Custom Target Size for one mode, in px/ft. Switches the preset to Custom. */
    fun setCustomTarget(mode: CoverageSensorMode, pxPerFoot: Double) {
        if (!pxPerFoot.isFinite() || pxPerFoot <= 0) return
        updateSettings {
            if (mode == CoverageSensorMode.IR) it.copy(targetPreset = MapCoverageTargetPreset.CUSTOM.key, requiredIRPixelsPerFoot = pxPerFoot)
            else it.copy(targetPreset = MapCoverageTargetPreset.CUSTOM.key, requiredPixelsPerFoot = pxPerFoot)
        }
    }

    /** Switches incident: saves the previous incident's grid, then loads the new one (survives restarts). */
    fun openIncident(id: String, directory: java.io.File) {
        if (incidentId.isNotEmpty() && incidentId != id) save(directory)
        incidentId = id
        visualGrid.reset(); irGrid.reset(); visualBrush.reset(); irBrush.reset()
        selectedMode = CoverageSensorMode.VISUAL
        userChoseModeWithCells = false
        lastLiveMode = null
        for (m in CoverageSensorMode.entries) st(m).clearSession()
        MapCoverageStore.loadModes(visualGrid, irGrid, directory, id)
        val archives = MapCoverageArchiveStore.list(directory, id)
        for (m in CoverageSensorMode.entries) {
            val g = gridFor(m)
            val state = st(m)
            val latest = archives.firstOrNull { MapCoverageArchiveStore.sensorModeOf(directory, it) == m }
            val matches = latest != null && g.count > 0 && MapCoverageArchiveState.matchesArchive(directory, incidentId, m, g, latest)
            if (matches && latest != null) {
                state.lastArchiveEntry = latest
                state.lastArchivedAtMs = latest.archivedAtMs
                state.lastDroneDesignator = latest.droneDesignator
                state.hasUnarchivedChanges = false
            } else {
                state.hasUnarchivedChanges = g.count > 0
            }
            // Coverage time range: the grid file first, then the matching archive, then the cells' last-seen times.
            if (g.count > 0) {
                if (g.firstSampleTimeMs != null || g.lastSampleTimeMs != null) {
                    state.firstSampleTimeMs = g.firstSampleTimeMs
                    state.lastSampleTimeMs = g.lastSampleTimeMs
                } else if (matches && latest != null) {
                    state.firstSampleTimeMs = latest.startTimeMs
                    state.lastSampleTimeMs = latest.endTimeMs
                } else {
                    g.passSeenRangeMs()?.let { (a, b) -> state.firstSampleTimeMs = a; state.lastSampleTimeMs = b }
                }
                g.firstSampleTimeMs = state.firstSampleTimeMs
                g.lastSampleTimeMs = state.lastSampleTimeMs
            }
        }
        if (visualGrid.count == 0 && irGrid.count > 0) selectedMode = CoverageSensorMode.IR
    }

    fun save(directory: java.io.File) {
        for (m in CoverageSensorMode.entries) {
            gridFor(m).firstSampleTimeMs = st(m).firstSampleTimeMs
            gridFor(m).lastSampleTimeMs = st(m).lastSampleTimeMs
        }
        if (incidentId.isNotEmpty()) {
            MapCoverageStore.save(visualGrid, directory, incidentId, CoverageSensorMode.VISUAL)
            MapCoverageStore.save(irGrid, directory, incidentId, CoverageSensorMode.IR)
        }
    }

    /** Feeds one telemetry sample. Without SEI nothing is recorded. */
    fun onSample(s: MapCoverageSample): MapCoverageGateResult {
        val sample = if (seiAvailable) s else s.copy(hasSEI = false)
        val mode = CoverageSensorMode.of(sample.sensor)
        val state = st(mode)
        if (sample.hasSEI && settings.enabled) {
            // Camera transition (Visual <-> IR): follow it on the displayed layer, even if the user
            // manually picked the other mode earlier. Same-mode frames never override a manual choice.
            val previous = lastLiveMode
            lastLiveMode = mode
            if (previous != null && previous != mode) {
                selectedMode = mode
                userChoseModeWithCells = false
            }
            maybeAutoSwitch(mode)
        }
        val result = brushFor(mode).process(sample, gridFor(mode), settings)
        if (result == MapCoverageGateResult.PAINT) {
            val t = sample.timeMs
            state.firstSampleTimeMs = state.firstSampleTimeMs?.let { minOf(it, t) } ?: t
            state.lastSampleTimeMs = state.lastSampleTimeMs?.let { maxOf(it, t) } ?: t
            gridFor(mode).firstSampleTimeMs = state.firstSampleTimeMs
            gridFor(mode).lastSampleTimeMs = state.lastSampleTimeMs
            if (sample.drone.isNotBlank()) state.lastDroneDesignator = sample.drone
            state.hasUnarchivedChanges = true
        }
        lastSample = sample
        lastResult = result
        lastSampleAtMs = System.currentTimeMillis()
        return result
    }

    private var lastSample: MapCoverageSample? = null
    private var lastResult: MapCoverageGateResult? = null
    private var lastSampleAtMs = 0L
    /** Samples older than this no longer describe the live state. */
    var statusStaleMs = 5_000L

    /** Live status text while coverage is enabled; null when coverage is off. */
    fun liveStatus(nowMs: Long = System.currentTimeMillis()): String? {
        // Quiet unless coverage is on and SEI telemetry is present: no pill for non-SEI drones.
        if (!displayVisible) return null
        // Saved/restored coverage shown without any live SEI this session: no "waiting" pill.
        if (!seiAvailable) return if (seiSeen) "Waiting for telemetry" else null
        val s = lastSample
        val r = lastResult
        if (s == null || r == null || nowMs - lastSampleAtMs > statusStaleMs) return "Waiting for drone telemetry"
        fun deg(v: Double) = String.format(java.util.Locale.US, "%.0f", v)
        return when (r) {
            // A sample recorded before coverage became active says nothing about the live state.
            MapCoverageGateResult.DISABLED, MapCoverageGateResult.NO_SEI -> "Waiting for drone telemetry"
            MapCoverageGateResult.INVALID_HEIGHT -> "No terrain AGL"
            MapCoverageGateResult.INVALID_SAMPLE -> "Camera view does not reach the ground"
            MapCoverageGateResult.PITCH_ABOVE_GATE ->
                "Gimbal too shallow (${deg(s.pitchDegrees)}°, need ≤ ${deg(settings.pitchGateDegrees)}°)"
            MapCoverageGateResult.PAINT -> {
                val required = if (s.sensor == MapCoverageSensor.IR) settings.requiredIRPixelsPerFoot else settings.requiredPixelsPerFoot
                val ppf = brush.lastCentrePixelsPerFoot
                when {
                    brush.lastStripBroken -> "Active / Painting (moving too fast or gap: strip restarted)"
                    required > 0 && ppf > 0 && ppf < required ->
                        "Active / Painting, resolution low (${deg(ppf)} of ${deg(required)} px/ft)"
                    else -> "Active / Painting"
                }
            }
        }
    }

    /** Reset after the user confirms. Also rewrites the incident file so the reset survives a restart. */
    fun reset(directory: java.io.File?) {
        // Resets only the selected mode's coverage.
        grid.reset(); brush.reset()
        firstSampleTimeMs = null
        lastSampleTimeMs = null
        lastDroneDesignator = ""
        hasUnarchivedChanges = false
        if (directory != null) save(directory)
    }

    /** Archives current coverage as a GeoTIFF + restorable grid snapshot + metadata. */
    fun archive(directory: java.io.File, nowMs: Long = System.currentTimeMillis()): MapCoverageArchiveEntry {
        val inc = incidentId.ifBlank { "standalone" }
        val entry = MapCoverageArchiveStore.archive(
            grid = grid,
            settings = settings,
            cluesDirectory = directory,
            incidentId = inc,
            droneDesignator = lastDroneDesignator,
            sensorMode = selectedMode,
            startTimeMs = firstSampleTimeMs,
            endTimeMs = lastSampleTimeMs,
            archivedAtMs = nowMs,
        )
        hasUnarchivedChanges = false
        MapCoverageArchiveState.record(directory, incidentId, selectedMode, grid)
        lastArchivedAtMs = entry.archivedAtMs
        lastArchiveEntry = entry
        return entry
    }

    /** Ensures current coverage is archived to GeoTIFF and builds a publish/export request. */
    fun preparePublish(directory: java.io.File, nowMs: Long = System.currentTimeMillis()): MapCoveragePublishRequest =
        preparePublish(directory, selectedMode, nowMs)

    /** Prepares the GeoTIFF for [mode] without changing the displayed mode. */
    fun preparePublish(directory: java.io.File, mode: CoverageSensorMode, nowMs: Long): MapCoveragePublishRequest {
        // Publishing does not need live telemetry: with no current cells, use the newest saved archive.
        // The GeoTIFF is always re-rendered from a grid snapshot so Export and Publish always carry the
        // bottom legend card, even when reusing an archive written by an older build.
        val state = st(mode)
        if (gridFor(mode).count == 0) {
            val saved = listArchives(directory).firstOrNull { MapCoverageArchiveStore.sensorModeOf(directory, it) == mode && MapCoverageArchiveStore.geoTiffFile(directory, it).let { f -> f.isFile && f.length() > 0L } }
            requireNotNull(saved) { "No coverage cells to publish." }
            return MapCoveragePublishRequest.build(saved, MapCoverageArchiveStore.refreshGeoTiff(directory, saved, settings))
        }
        val last = state.lastArchiveEntry?.takeIf { MapCoverageArchiveStore.sensorModeOf(directory, it) == mode }
        val entry = if (state.hasUnarchivedChanges || last == null) {
            archiveMode(directory, mode, nowMs)
        } else {
            val existing = last
            val f = MapCoverageArchiveStore.geoTiffFile(directory, existing)
            if (f.isFile && f.length() > 0L) existing else archiveMode(directory, mode, nowMs)
        }
        return MapCoveragePublishRequest.build(entry, MapCoverageArchiveStore.refreshGeoTiff(directory, entry, settings))
    }

    /** Archives [mode]'s current grid without changing the displayed mode. */
    private fun archiveMode(directory: java.io.File, mode: CoverageSensorMode, nowMs: Long): MapCoverageArchiveEntry {
        if (mode == selectedMode) return archive(directory, nowMs)
        val state = st(mode)
        val inc = incidentId.ifBlank { "standalone" }
        val entry = MapCoverageArchiveStore.archive(
            grid = gridFor(mode),
            settings = settings,
            cluesDirectory = directory,
            incidentId = inc,
            droneDesignator = state.lastDroneDesignator,
            sensorMode = mode,
            startTimeMs = state.firstSampleTimeMs,
            endTimeMs = state.lastSampleTimeMs,
            archivedAtMs = nowMs,
        )
        state.hasUnarchivedChanges = false
        MapCoverageArchiveState.record(directory, incidentId, mode, gridFor(mode))
        state.lastArchivedAtMs = entry.archivedAtMs
        state.lastArchiveEntry = entry
        return entry
    }

    /** Marks the last archived entry as published/exported. */
    fun markPublished(
        directory: java.io.File,
        entry: MapCoverageArchiveEntry,
        nowMs: Long = System.currentTimeMillis(),
        sheetId: String? = entry.publishedSheetId,
        mapId: String? = entry.publishedMapId,
    ): MapCoverageArchiveEntry {
        val updated = MapCoverageArchiveStore.markPublished(directory, entry, nowMs, sheetId, mapId)
        for (m in CoverageSensorMode.entries) if (st(m).lastArchiveEntry?.archiveId == updated.archiveId) st(m).lastArchiveEntry = updated
        return updated
    }

    /** Clears published marks for this incident's archives after removing the sheet from CalTopo. */
    fun clearPublished(directory: java.io.File) {
        for (e in listArchives(directory)) {
            if (e.publishedAtMs != null || e.publishedSheetId != null) {
                val updated = MapCoverageArchiveStore.clearPublished(directory, e)
                for (m in CoverageSensorMode.entries) if (st(m).lastArchiveEntry?.archiveId == updated.archiveId) st(m).lastArchiveEntry = updated
            }
        }
    }

    /** Clears published marks for one mode's archives after removing that mode's sheet. */
    fun clearPublished(directory: java.io.File, mode: CoverageSensorMode) {
        for (e in listArchives(directory)) {
            if (MapCoverageArchiveStore.sensorModeOf(directory, e) != mode) continue
            if (e.publishedAtMs != null || e.publishedSheetId != null) {
                val updated = MapCoverageArchiveStore.clearPublished(directory, e)
                for (m in CoverageSensorMode.entries) if (st(m).lastArchiveEntry?.archiveId == updated.archiveId) st(m).lastArchiveEntry = updated
            }
        }
    }

    /** Lists archived coverage snapshots for the current incident, newest first. */
    fun listArchives(directory: java.io.File): List<MapCoverageArchiveEntry> {
        val inc = incidentId.ifBlank { "standalone" }
        return MapCoverageArchiveStore.list(directory, inc)
    }

    /** Restores an archived coverage snapshot into the live grid. */
    fun restoreArchive(entry: MapCoverageArchiveEntry, directory: java.io.File): Boolean {
        val mode = MapCoverageArchiveStore.sensorModeOf(directory, entry)
        val ok = MapCoverageArchiveStore.loadGrid(gridFor(mode), directory, entry, mode)
        if (ok) {
            selectedMode = mode
            userChoseModeWithCells = gridFor(mode).count > 0
            brushFor(mode).reset()
            firstSampleTimeMs = entry.startTimeMs
            lastSampleTimeMs = entry.endTimeMs
            gridFor(mode).firstSampleTimeMs = entry.startTimeMs
            gridFor(mode).lastSampleTimeMs = entry.endTimeMs
            lastDroneDesignator = entry.droneDesignator
            lastArchivedAtMs = entry.archivedAtMs
            lastArchiveEntry = entry
            hasUnarchivedChanges = false
            MapCoverageArchiveState.record(directory, incidentId, mode, gridFor(mode))
            save(directory)
        }
        return ok
    }

    /** Shading for display: best visible or IR resolution of the cell against its threshold. */
    fun shadingArgb(cell: MapCoverageCell): Int {
        val visible = maxOf(cell.bestPixelsPerFoot[0], cell.bestPixelsPerFoot[1])
        val ir = cell.bestPixelsPerFoot[2]
        val vRatio = if (settings.requiredPixelsPerFoot > 0) visible / settings.requiredPixelsPerFoot else 0.0
        val irRatio = if (settings.requiredIRPixelsPerFoot > 0) ir / settings.requiredIRPixelsPerFoot else 0.0
        if (!(maxOf(irRatio, vRatio) > 0)) return 0
        // Cumulative POD across distinct passes, against the target of the sensor that saw the cell.
        val passes = cell.scoringPasses()
        val pod = maxOf(
            if (visible > 0) MapCoveragePod.cumulative(passes, settings.requiredPixelsPerFoot) else 0.0,
            if (ir > 0) MapCoveragePod.cumulative(passes, settings.requiredIRPixelsPerFoot) else 0.0,
        )
        val ratio = MapCoveragePod.colorRatio(pod)
        if (!(ratio > 0)) {
            // Only passes below the resolvability floor: still show the cell as weak (red).
            return MapCoverageColor.argb(0.01, 1.0, MIN_SHADING_ALPHA)
        }
        // Bidirectional on: cells seen from one direction only are dimmed, as in the GeoTIFF.
        val maxAlpha = if (settings.bidirectional && !cell.bidirectionalCovered) MapCoverageGeoTiff.SINGLE_DIRECTION_ALPHA
            else MapCoverageColor.DEFAULT_ALPHA
        val minAlpha = minOf(MIN_SHADING_ALPHA, maxAlpha)
        val alpha = minAlpha + (maxAlpha - minAlpha) * minOf(1.0, ratio)
        return MapCoverageColor.argb(ratio, 1.0, alpha)
    }

    companion object {
        const val MIN_SHADING_ALPHA = 0.30
    }
}

interface MapCoverageSettingsStore {
    fun load(): MapCoverageSettings
    fun save(settings: MapCoverageSettings)
    /** True when the user has explicitly set the coverage toggle. Default stores treat saved settings as explicit. */
    fun hasExplicitEnabled(): Boolean = true
}

class SharedPreferencesCoverageSettingsStore(private val prefs: SharedPreferences) : MapCoverageSettingsStore {
    override fun load() = MapCoverageSettings(
        // Default on; coverage is active only while SEI telemetry is available.
        // The Coverage on/off toggle was removed: coverage is always on and active while SEI telemetry is available.
        enabled = true,
        pitchGateDegrees = prefs.getFloat("coverage_pitch_gate_deg", MapCoverageSettings.DEFAULT_PITCH_GATE_DEGREES.toFloat()).toDouble(),
        bidirectional = prefs.getBoolean("coverage_bidirectional", false),
        cellSizeMeters = prefs.getFloat("coverage_cell_size_m", 5f).toDouble(),
        requiredPixelsPerFoot = prefs.getFloat("coverage_required_ppf", 10f).toDouble(),
        requiredIRPixelsPerFoot = prefs.getFloat("coverage_required_ir_ppf", 5f).toDouble(),
        targetPreset = prefs.getString("coverage_target_preset", MapCoverageTargetPreset.PERSON.key) ?: MapCoverageTargetPreset.PERSON.key,
    )

    override fun hasExplicitEnabled(): Boolean = prefs.contains("coverage_enabled")

    override fun save(settings: MapCoverageSettings) {
        prefs.edit()
            .putBoolean("coverage_enabled", settings.enabled)
            .putFloat("coverage_pitch_gate_deg", settings.pitchGateDegrees.toFloat())
            .putBoolean("coverage_bidirectional", settings.bidirectional)
            .putFloat("coverage_cell_size_m", settings.cellSizeMeters.toFloat())
            .putFloat("coverage_required_ppf", settings.requiredPixelsPerFoot.toFloat())
            .putFloat("coverage_required_ir_ppf", settings.requiredIRPixelsPerFoot.toFloat())
            .putString("coverage_target_preset", settings.targetPreset)
            .apply()
    }
}

/**
 * Tracks whether a mode's grid changed since it was last archived, by content rather than cell count.
 * The archived grid snapshot is stored next to the incident file so the state survives restarts.
 */
internal object MapCoverageArchiveState {
    private fun marker(directory: java.io.File, incidentId: String, mode: CoverageSensorMode): java.io.File {
        val base = MapCoverageStore.fileName(incidentId, mode).removeSuffix(".json")
        return java.io.File(directory, "$base.archived.grid.json")
    }

    fun record(directory: java.io.File, incidentId: String, mode: CoverageSensorMode, grid: MapCoverageGrid) {
        runCatching {
            directory.mkdirs()
            marker(directory, incidentId, mode.let { it }).writeText(grid.encoded())
        }
    }

    private fun sameContent(a: MapCoverageGrid, b: MapCoverageGrid): Boolean {
        if (a.count != b.count) return false
        val ga = MapCoverageGrid(); ga.load(a.encoded())
        val gb = MapCoverageGrid(); gb.load(b.encoded())
        // The coverage time range is metadata, not grid content.
        ga.firstSampleTimeMs = null; ga.lastSampleTimeMs = null
        gb.firstSampleTimeMs = null; gb.lastSampleTimeMs = null
        return ga.encoded() == gb.encoded()
    }

    /** True when [grid] is identical to the grid recorded at the last archive (or, for older data, to [latest]'s snapshot). */
    fun matchesArchive(
        directory: java.io.File,
        incidentId: String,
        mode: CoverageSensorMode,
        grid: MapCoverageGrid,
        latest: MapCoverageArchiveEntry,
    ): Boolean {
        val m = marker(directory, incidentId, mode)
        if (m.isFile) {
            val recorded = MapCoverageGrid()
            val ok = runCatching { recorded.load(m.readText()); true }.getOrDefault(false)
            if (ok) return sameContent(recorded, grid)
        }
        val archived = MapCoverageGrid()
        val loaded = runCatching { MapCoverageArchiveStore.loadGrid(archived, directory, latest, mode) }.getOrDefault(false)
        return loaded && sameContent(archived, grid)
    }
}
