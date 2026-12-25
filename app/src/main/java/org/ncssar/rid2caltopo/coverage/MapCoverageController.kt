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
        /** Counts content changes of this mode, so an archive finished later does not mark newer painting as archived. */
        var contentVersion = 0L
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
    @Synchronized
    fun selectMode(mode: CoverageSensorMode) {
        selectedMode = mode
        userChoseModeWithCells = gridFor(mode).count > 0
    }

    /**
     * Auto-switch: when the displayed mode has no cells and live telemetry arrives for the other mode,
     * show that mode, unless the user explicitly chose a mode that has cells.
     */
    @Synchronized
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

    @Synchronized
    fun setPitchGateDegrees(degrees: Double) {
        if (degrees.isFinite() && degrees in -90.0..0.0) updateSettings { it.copy(pitchGateDegrees = degrees) }
    }

    @Synchronized
    fun setBidirectional(on: Boolean) = updateSettings { it.copy(bidirectional = on) }

    /** View Depth: fraction of the camera view, from the bottom edge upward, painted as coverage (25%-100%). */
    @Synchronized
    fun setViewDepth(depth: Double) {
        if (depth.isFinite()) updateSettings { it.copy(viewDepth = MapCoverageSettings.clampViewDepth(depth)) }
    }

    /** Min Dwell in seconds (0.5-5.0): dwell at which a pass gets full credit. */
    @Synchronized
    fun setMinDwellSeconds(seconds: Double) {
        if (seconds.isFinite()) updateSettings { it.copy(minDwellSeconds = MapCoverageSettings.clampMinDwell(seconds)) }
    }

    /** Target Size preset. Named presets set both Visual and IR thresholds; Custom keeps the current thresholds. */
    @Synchronized
    fun setTargetPreset(preset: MapCoverageTargetPreset) = updateSettings {
        if (preset == MapCoverageTargetPreset.CUSTOM) it.copy(targetPreset = preset.key)
        else it.copy(targetPreset = preset.key, requiredPixelsPerFoot = preset.visualPxPerFoot, requiredIRPixelsPerFoot = preset.irPxPerFoot)
    }

    /** Custom Target Size for one mode, in px/ft. Switches the preset to Custom. */
    @Synchronized
    fun setCustomTarget(mode: CoverageSensorMode, pxPerFoot: Double) {
        if (!pxPerFoot.isFinite() || pxPerFoot <= 0) return
        updateSettings {
            if (mode == CoverageSensorMode.IR) it.copy(targetPreset = MapCoverageTargetPreset.CUSTOM.key, requiredIRPixelsPerFoot = pxPerFoot)
            else it.copy(targetPreset = MapCoverageTargetPreset.CUSTOM.key, requiredPixelsPerFoot = pxPerFoot)
        }
    }

    /** Switches incident: saves the previous incident's grid, then loads the new one (survives restarts). */
    fun openIncident(id: String, directory: java.io.File) {
        // Disk I/O (previous incident save, new incident load) runs outside the controller monitor.
        synchronized(this) { if (incidentId.isNotEmpty() && incidentId != id) saveSnapshot() else null }?.write(directory)
        val loadedVisual = MapCoverageGrid()
        val loadedIr = MapCoverageGrid()
        MapCoverageStore.loadModes(loadedVisual, loadedIr, directory, id)
        val archives = MapCoverageArchiveStore.list(directory, id)
        // Archive-match checks read archive/marker grids from disk: do them before taking the monitor, on the
        // loaded copies, so main-thread recording never waits on disk held by the background loader.
        val latestByMode = CoverageSensorMode.entries.associateWith { m -> archives.firstOrNull { MapCoverageArchiveStore.covers(directory, it, m) } }
        val matchesByMode = CoverageSensorMode.entries.associateWith { m ->
            val latest = latestByMode[m]
            val g = if (m == CoverageSensorMode.VISUAL) loadedVisual else loadedIr
            latest != null && g.count > 0 && MapCoverageArchiveState.matchesArchive(directory, id, m, g, latest)
        }
        synchronized(this) { installIncident(id, directory, loadedVisual, loadedIr, latestByMode, matchesByMode) }
    }

    @Synchronized
    private fun installIncident(
        id: String,
        directory: java.io.File,
        loadedVisual: MapCoverageGrid,
        loadedIr: MapCoverageGrid,
        latestByMode: Map<CoverageSensorMode, MapCoverageArchiveEntry?>,
        matchesByMode: Map<CoverageSensorMode, Boolean>,
    ) {
        incidentId = id
        visualGrid.reset(); irGrid.reset(); visualBrush.reset(); irBrush.reset()
        visualGrid.copyFrom(loadedVisual); irGrid.copyFrom(loadedIr)
        selectedMode = CoverageSensorMode.VISUAL
        userChoseModeWithCells = false
        lastLiveMode = null
        for (m in CoverageSensorMode.entries) st(m).clearSession()
        run {
        for (m in CoverageSensorMode.entries) {
            val g = gridFor(m)
            val state = st(m)
            val latest = latestByMode[m]
            val matches = matchesByMode[m] == true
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
    }

    fun save(directory: java.io.File) {
        val snap = synchronized(this) { saveSnapshot() } ?: return
        snap.write(directory)
    }

    private class SaveSnapshot(val incidentId: String, val visual: MapCoverageGrid, val ir: MapCoverageGrid) {
        fun write(directory: java.io.File) {
            MapCoverageStore.save(visual, directory, incidentId, CoverageSensorMode.VISUAL)
            MapCoverageStore.save(ir, directory, incidentId, CoverageSensorMode.IR)
        }
    }

    /** Caller holds the controller monitor. Independent copies of both grids, or null without an incident. */
    private fun saveSnapshot(): SaveSnapshot? {
        for (m in CoverageSensorMode.entries) {
            gridFor(m).firstSampleTimeMs = st(m).firstSampleTimeMs
            gridFor(m).lastSampleTimeMs = st(m).lastSampleTimeMs
        }
        if (incidentId.isEmpty()) return null
        return SaveSnapshot(incidentId, visualGrid.snapshotCopy(), irGrid.snapshotCopy())
    }

    /** Feeds one telemetry sample. Without SEI nothing is recorded. */
    @Synchronized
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
            state.contentVersion++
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
    @Synchronized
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
        resetInMemory()
        if (directory != null) save(directory)
    }

    @Synchronized
    private fun resetInMemory() {
        // Resets only the selected mode's coverage.
        grid.reset(); brush.reset()
        firstSampleTimeMs = null
        lastSampleTimeMs = null
        lastDroneDesignator = ""
        hasUnarchivedChanges = false
    }

    /** Reset Coverage: resets both Visual and IR coverage. Also rewrites the incident file so the reset survives a restart. */
    fun resetAll(directory: java.io.File?) {
        resetAllInMemory()
        if (directory != null) save(directory)
    }

    @Synchronized
    private fun resetAllInMemory() {
        for (m in CoverageSensorMode.entries) {
            gridFor(m).reset(); brushFor(m).reset()
            val state = st(m)
            state.firstSampleTimeMs = null
            state.lastSampleTimeMs = null
            state.lastDroneDesignator = ""
            state.hasUnarchivedChanges = false
        }
    }

    private fun modeRange(mode: CoverageSensorMode): Pair<Long?, Long?> {
        val state = st(mode)
        val g = gridFor(mode)
        return Pair(state.firstSampleTimeMs ?: g.firstSampleTimeMs, state.lastSampleTimeMs ?: g.lastSampleTimeMs)
    }

    /**
     * Archive Coverage: snapshots the current dataset of this incident, whichever modes have cells: Visual only,
     * IR only, or one combined "Visual + IR" snapshot. The snapshot is stamped with the latest coverage sample
     * time of the snapshotted mode(s), or the wall clock when no sample time is known.
     */
    fun archiveSnapshot(directory: java.io.File, nowMs: Long = System.currentTimeMillis()): MapCoverageArchiveEntry {
        val both = synchronized(this) { visualGrid.count > 0 && irGrid.count > 0 }
        if (!both) {
            val (mode, stamp) = synchronized(this) {
                val mode = if (irGrid.count > 0) CoverageSensorMode.IR else CoverageSensorMode.VISUAL
                val (first, last) = modeRange(mode)
                mode to (last ?: first ?: nowMs)
            }
            return archiveMode(directory, mode, stamp)
        }
        class Snap(val visual: MapCoverageGrid, val ir: MapCoverageGrid, val inc: String, val settings: MapCoverageSettings,
                   val vDrone: String, val iDrone: String, val vFirst: Long?, val vLast: Long?, val iFirst: Long?, val iLast: Long?,
                   val versions: Map<CoverageSensorMode, Long>)
        val snap = synchronized(this) {
            val (vFirst, vLast) = modeRange(CoverageSensorMode.VISUAL)
            val (iFirst, iLast) = modeRange(CoverageSensorMode.IR)
            Snap(visualGrid.snapshotCopy(), irGrid.snapshotCopy(), incidentId.ifBlank { "standalone" }, settings,
                st(CoverageSensorMode.VISUAL).lastDroneDesignator, st(CoverageSensorMode.IR).lastDroneDesignator,
                vFirst, vLast, iFirst, iLast, CoverageSensorMode.entries.associateWith { st(it).contentVersion })
        }
        val stamp = listOfNotNull(snap.vLast, snap.iLast).maxOrNull() ?: listOfNotNull(snap.vFirst, snap.iFirst).maxOrNull() ?: nowMs
        val entry = MapCoverageArchiveStore.archiveBoth(
            visual = snap.visual,
            ir = snap.ir,
            settings = snap.settings,
            cluesDirectory = directory,
            incidentId = snap.inc,
            visualDrone = snap.vDrone,
            irDrone = snap.iDrone,
            visualStartMs = snap.vFirst,
            visualEndMs = snap.vLast,
            irStartMs = snap.iFirst,
            irEndMs = snap.iLast,
            archivedAtMs = stamp,
        )
        for (m in CoverageSensorMode.entries) {
            MapCoverageArchiveState.record(directory, snap.inc, m, if (m == CoverageSensorMode.IR) snap.ir else snap.visual)
        }
        synchronized(this) {
            for (m in CoverageSensorMode.entries) {
                val state = st(m)
                if (state.contentVersion == snap.versions[m]) state.hasUnarchivedChanges = false
                state.lastArchivedAtMs = entry.archivedAtMs
                state.lastArchiveEntry = entry
            }
        }
        return entry
    }

    /** Modes a snapshot restores. */
    fun archiveModes(directory: java.io.File, entry: MapCoverageArchiveEntry): List<CoverageSensorMode> =
        MapCoverageArchiveStore.modesOf(directory, entry)

    /** Archives current coverage as a GeoTIFF + restorable grid snapshot + metadata. */
    fun archive(directory: java.io.File, nowMs: Long = System.currentTimeMillis()): MapCoverageArchiveEntry =
        archiveModeSnapshot(directory, synchronized(this) { selectedMode }, nowMs)

    /** Ensures current coverage is archived to GeoTIFF and builds a publish/export request. */
    fun preparePublish(directory: java.io.File, nowMs: Long = System.currentTimeMillis()): MapCoveragePublishRequest =
        preparePublish(directory, selectedMode, nowMs)

    /** Prepares the GeoTIFF for [mode] without changing the displayed mode. */
    fun preparePublish(directory: java.io.File, mode: CoverageSensorMode, nowMs: Long): MapCoveragePublishRequest {
        // Publishing does not need live telemetry: with no current cells, use the newest saved archive.
        // The GeoTIFF is always re-rendered from a grid snapshot so Export and Publish always carry the
        // bottom legend card, even when reusing an archive written by an older build.
        // Controller state is read under the monitor; archive/list disk I/O runs outside it.
        val (empty, lastEntry) = synchronized(this) { (gridFor(mode).count == 0) to st(mode).lastArchiveEntry }
        if (empty) {
            val saved = listArchives(directory).firstOrNull { MapCoverageArchiveStore.covers(directory, it, mode) && MapCoverageArchiveStore.geoTiffFile(directory, it, mode).let { f -> f.isFile && f.length() > 0L } }
            requireNotNull(saved) { "No coverage cells to publish." }
            return MapCoveragePublishRequest.build(saved, publishGeoTiff(directory, saved, mode))
        }
        val last = lastEntry?.takeIf { MapCoverageArchiveStore.covers(directory, it, mode) }
        val unarchived = synchronized(this) { st(mode).hasUnarchivedChanges }
        val entry = if (unarchived || last == null) {
            archiveMode(directory, mode, nowMs)
        } else {
            val existing = last
            val f = MapCoverageArchiveStore.geoTiffFile(directory, existing, mode)
            if (f.isFile && f.length() > 0L) existing else archiveMode(directory, mode, nowMs)
        }
        return MapCoveragePublishRequest.build(entry, publishGeoTiff(directory, entry, mode))
    }

    /**
     * Publish guard: true when the saved grid behind [archiveId] for [mode] has at least one green cell.
     * GeoTIFFs keep only green cells, so publishing without any would upload a blank sheet. Export is not guarded.
     * If the saved grid cannot be loaded, publishing proceeds as before.
     */
    fun publishHasGreenCoverage(directory: java.io.File, mode: CoverageSensorMode, archiveId: String): Boolean {
        val entry = listArchives(directory).firstOrNull { it.archiveId == archiveId } ?: return true
        val g = MapCoverageGrid()
        val loaded = runCatching { MapCoverageArchiveStore.loadModeGrid(g, directory, entry, mode) }.getOrDefault(false)
        if (!loaded) return true
        return MapCoverageGeoTiff.hasGreenCells(g, settings)
    }

    /**
     * GeoTIFF to publish for [mode]. A combined snapshot's IR half is written beside its IR archive grid
     * (`<id>-ir.publish.tif`) so the snapshot's own GeoTIFFs are left as archived.
     */
    private fun publishGeoTiff(directory: java.io.File, entry: MapCoverageArchiveEntry, mode: CoverageSensorMode): java.io.File {
        if (!(entry.isBoth && mode == CoverageSensorMode.IR)) return MapCoverageArchiveStore.refreshGeoTiff(directory, entry, settings)
        val g = MapCoverageGrid()
        val target = MapCoverageArchiveStore.geoTiffFile(directory, entry, mode)
        if (!runCatching { MapCoverageArchiveStore.loadModeGrid(g, directory, entry, mode) }.getOrDefault(false) || !g.hasOrigin || g.count == 0) return target
        val tmpDir = java.io.File(directory, "coverage-publish-tmp").also { it.mkdirs() }
        val tmp = try {
            MapCoverageArchiveStore.archive(
                grid = g, settings = settings, cluesDirectory = tmpDir, incidentId = entry.incidentId,
                droneDesignator = entry.irDroneDesignator ?: entry.droneDesignator,
                startTimeMs = entry.irStartTimeMs, endTimeMs = entry.irEndTimeMs, archivedAtMs = entry.archivedAtMs,
                sensorMode = CoverageSensorMode.IR,
            )
        } catch (e: Exception) { return target }
        MapCoverageArchiveStore.geoTiffFile(tmpDir, tmp).copyTo(target, overwrite = true)
        MapCoverageArchiveStore.archivesDirectory(tmpDir, entry.incidentId).parentFile?.deleteRecursively()
        return target
    }

    /** Archives [mode]'s current grid without changing the displayed mode. */
    private fun archiveMode(directory: java.io.File, mode: CoverageSensorMode, nowMs: Long): MapCoverageArchiveEntry =
        archiveModeSnapshot(directory, mode, nowMs)

    /** Archives one mode from an independent grid copy; disk writes run outside the controller monitor. */
    private fun archiveModeSnapshot(directory: java.io.File, mode: CoverageSensorMode, nowMs: Long): MapCoverageArchiveEntry {
        class Snap(val grid: MapCoverageGrid, val inc: String, val settings: MapCoverageSettings, val drone: String,
                   val first: Long?, val last: Long?, val version: Long)
        val snap = synchronized(this) {
            val state = st(mode)
            Snap(gridFor(mode).snapshotCopy(), incidentId.ifBlank { "standalone" }, settings, state.lastDroneDesignator,
                state.firstSampleTimeMs, state.lastSampleTimeMs, state.contentVersion)
        }
        val inc = snap.inc
        val entry = MapCoverageArchiveStore.archive(
            grid = snap.grid,
            settings = snap.settings,
            cluesDirectory = directory,
            incidentId = inc,
            droneDesignator = snap.drone,
            sensorMode = mode,
            startTimeMs = snap.first,
            endTimeMs = snap.last,
            archivedAtMs = nowMs,
        )
        MapCoverageArchiveState.record(directory, inc, mode, snap.grid)
        synchronized(this) {
            val state = st(mode)
            if (state.contentVersion == snap.version) state.hasUnarchivedChanges = false
            state.lastArchivedAtMs = entry.archivedAtMs
            state.lastArchiveEntry = entry
        }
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
        synchronized(this) {
            for (m in CoverageSensorMode.entries) if (st(m).lastArchiveEntry?.archiveId == updated.archiveId) st(m).lastArchiveEntry = updated
        }
        return updated
    }

    /** Clears published marks for this incident's archives after removing the sheet from CalTopo. */
    fun clearPublished(directory: java.io.File) {
        for (e in listArchives(directory)) {
            if (e.publishedAtMs != null || e.publishedSheetId != null) {
                val updated = MapCoverageArchiveStore.clearPublished(directory, e)
                synchronized(this) {
                    for (m in CoverageSensorMode.entries) if (st(m).lastArchiveEntry?.archiveId == updated.archiveId) st(m).lastArchiveEntry = updated
                }
            }
        }
    }

    /** Clears published marks for one mode's archives after removing that mode's sheet. */
    fun clearPublished(directory: java.io.File, mode: CoverageSensorMode) {
        for (e in listArchives(directory)) {
            if (MapCoverageArchiveStore.sensorModeOf(directory, e) != mode) continue
            if (e.publishedAtMs != null || e.publishedSheetId != null) {
                val updated = MapCoverageArchiveStore.clearPublished(directory, e)
                synchronized(this) {
                    for (m in CoverageSensorMode.entries) if (st(m).lastArchiveEntry?.archiveId == updated.archiveId) st(m).lastArchiveEntry = updated
                }
            }
        }
    }

    /** Lists archived coverage snapshots for the current incident, newest first. */
    fun listArchives(directory: java.io.File): List<MapCoverageArchiveEntry> {
        val inc = synchronized(this) { incidentId }.ifBlank { "standalone" }
        return MapCoverageArchiveStore.list(directory, inc)
    }

    /**
     * Restores an archived coverage snapshot into the live grid. With [merge] and an active grid that already
     * has cells, the archived cells are merged into it instead of replacing it.
     */
    fun restoreArchive(entry: MapCoverageArchiveEntry, directory: java.io.File, merge: Boolean = false): Boolean =
        restoreArchive(entry, directory, merge, null)

    /**
     * Restores an archived snapshot. With [modeFilter], only that mode's coverage is restored (from a combined
     * "Visual + IR" snapshot, or from a single-mode snapshot of that mode); the other mode is left untouched.
     */
    fun restoreArchive(entry: MapCoverageArchiveEntry, directory: java.io.File, merge: Boolean, modeFilter: CoverageSensorMode?): Boolean {
        if (entry.isBoth && modeFilter != null) return restoreBothMode(entry, directory, merge, modeFilter)
        if (entry.isBoth) return restoreBoth(entry, directory, merge)
        if (modeFilter != null && MapCoverageArchiveStore.sensorModeOf(directory, entry) != modeFilter) return false
        val targetMode = MapCoverageArchiveStore.sensorModeOf(directory, entry)
        if (merge && gridFor(targetMode).count > 0) return mergeArchive(entry, directory, targetMode)
        val mode = MapCoverageArchiveStore.sensorModeOf(directory, entry)
        val loaded = MapCoverageGrid()
        val ok = MapCoverageArchiveStore.loadGrid(loaded, directory, entry, mode)
        if (ok) {
            val rec = synchronized(this) {
                val g = gridFor(mode)
                g.copyFrom(loaded)
                selectedMode = mode
                userChoseModeWithCells = g.count > 0
                brushFor(mode).reset()
                val state = st(mode)
                state.firstSampleTimeMs = entry.startTimeMs
                state.lastSampleTimeMs = entry.endTimeMs
                g.firstSampleTimeMs = entry.startTimeMs
                g.lastSampleTimeMs = entry.endTimeMs
                state.lastDroneDesignator = entry.droneDesignator
                state.lastArchivedAtMs = entry.archivedAtMs
                state.lastArchiveEntry = entry
                state.hasUnarchivedChanges = false
                state.contentVersion++
                Triple(incidentId, mode, g.snapshotCopy())
            }
            MapCoverageArchiveState.record(directory, rec.first, rec.second, rec.third)
            save(directory)
        }
        return ok
    }

    /** Restores a combined "Visual + IR" snapshot into both modes (merging each mode that already has cells when [merge]). */
    private fun restoreBoth(entry: MapCoverageArchiveEntry, directory: java.io.File, merge: Boolean): Boolean {
        val loaded = LinkedHashMap<CoverageSensorMode, MapCoverageGrid>()
        for (m in CoverageSensorMode.entries) {
            val g = MapCoverageGrid()
            if (!runCatching { MapCoverageArchiveStore.loadModeGrid(g, directory, entry, m) }.getOrDefault(false)) return false
            loaded[m] = g
        }
        val ranges = CoverageSensorMode.entries.associateWith { MapCoverageArchiveStore.timeRangeOf(entry, it) }
        val records = ArrayList<Triple<String, CoverageSensorMode, MapCoverageGrid>>()
        synchronized(this) {
        var mergedAny = false
        for (m in CoverageSensorMode.entries) {
            val archived = loaded.getValue(m)
            val (start, end) = ranges.getValue(m)
            val target = gridFor(m)
            val state = st(m)
            brushFor(m).reset()
            if (merge && target.count > 0) {
                if (target.firstSampleTimeMs == null) target.firstSampleTimeMs = state.firstSampleTimeMs
                if (target.lastSampleTimeMs == null) target.lastSampleTimeMs = state.lastSampleTimeMs
                if (archived.firstSampleTimeMs == null) archived.firstSampleTimeMs = start
                if (archived.lastSampleTimeMs == null) archived.lastSampleTimeMs = end
                target.mergeFrom(archived)
                state.firstSampleTimeMs = target.firstSampleTimeMs
                state.lastSampleTimeMs = target.lastSampleTimeMs
                state.hasUnarchivedChanges = true
                mergedAny = true
            } else {
                target.copyFrom(archived)
                target.firstSampleTimeMs = start
                target.lastSampleTimeMs = end
                state.firstSampleTimeMs = start
                state.lastSampleTimeMs = end
                state.lastDroneDesignator = if (m == CoverageSensorMode.IR) (entry.irDroneDesignator ?: entry.droneDesignator) else entry.droneDesignator
                state.lastArchivedAtMs = entry.archivedAtMs
                state.lastArchiveEntry = entry
                state.hasUnarchivedChanges = false
                records.add(Triple(incidentId, m, target.snapshotCopy()))
            }
        }
        userChoseModeWithCells = gridFor(selectedMode).count > 0
        for (m in CoverageSensorMode.entries) st(m).contentVersion++
        }
        for ((inc, m, g) in records) MapCoverageArchiveState.record(directory, inc, m, g)
        save(directory)
        return true
    }

    /** Restores only [mode] from a combined "Visual + IR" snapshot; the other mode's grid and state are untouched. */
    private fun restoreBothMode(entry: MapCoverageArchiveEntry, directory: java.io.File, merge: Boolean, mode: CoverageSensorMode): Boolean {
        val archived = MapCoverageGrid()
        if (!runCatching { MapCoverageArchiveStore.loadModeGrid(archived, directory, entry, mode) }.getOrDefault(false)) return false
        val (start, end) = MapCoverageArchiveStore.timeRangeOf(entry, mode)
        var record: Triple<String, CoverageSensorMode, MapCoverageGrid>? = null
        synchronized(this) {
        val target = gridFor(mode)
        val state = st(mode)
        brushFor(mode).reset()
        if (merge && target.count > 0) {
            if (target.firstSampleTimeMs == null) target.firstSampleTimeMs = state.firstSampleTimeMs
            if (target.lastSampleTimeMs == null) target.lastSampleTimeMs = state.lastSampleTimeMs
            if (archived.firstSampleTimeMs == null) archived.firstSampleTimeMs = start
            if (archived.lastSampleTimeMs == null) archived.lastSampleTimeMs = end
            target.mergeFrom(archived)
            state.firstSampleTimeMs = target.firstSampleTimeMs
            state.lastSampleTimeMs = target.lastSampleTimeMs
            state.hasUnarchivedChanges = true
        } else {
            target.copyFrom(archived)
            target.firstSampleTimeMs = start
            target.lastSampleTimeMs = end
            state.firstSampleTimeMs = start
            state.lastSampleTimeMs = end
            state.lastDroneDesignator = if (mode == CoverageSensorMode.IR) (entry.irDroneDesignator ?: entry.droneDesignator) else entry.droneDesignator
            state.lastArchivedAtMs = entry.archivedAtMs
            state.lastArchiveEntry = entry
            state.hasUnarchivedChanges = false
            record = Triple(incidentId, mode, target.snapshotCopy())
        }
        userChoseModeWithCells = gridFor(selectedMode).count > 0
        state.contentVersion++
        }
        record?.let { MapCoverageArchiveState.record(directory, it.first, it.second, it.third) }
        save(directory)
        return true
    }

    private fun mergeArchive(entry: MapCoverageArchiveEntry, directory: java.io.File, mode: CoverageSensorMode): Boolean {
        val archived = MapCoverageGrid()
        val ok = MapCoverageArchiveStore.loadGrid(archived, directory, entry, mode)
        if (!ok) return false
        val applied = synchronized(this) {
        val target = gridFor(mode)
        val before = target.count
        // Carry the active range into the grid so the union includes it.
        if (target.firstSampleTimeMs == null) target.firstSampleTimeMs = st(mode).firstSampleTimeMs
        if (target.lastSampleTimeMs == null) target.lastSampleTimeMs = st(mode).lastSampleTimeMs
        if (archived.firstSampleTimeMs == null) archived.firstSampleTimeMs = entry.startTimeMs
        if (archived.lastSampleTimeMs == null) archived.lastSampleTimeMs = entry.endTimeMs
        target.mergeFrom(archived)
        val state = st(mode)
        state.firstSampleTimeMs = target.firstSampleTimeMs
        state.lastSampleTimeMs = target.lastSampleTimeMs
        selectedMode = mode
        userChoseModeWithCells = target.count > 0
        brushFor(mode).reset()
        state.hasUnarchivedChanges = true
        state.contentVersion++
        target.count >= before || before == 0
        }
        save(directory)
        return applied
    }

    /** Shading for display: best visible or IR resolution of the cell against its threshold. */
    @Synchronized
    fun shadingArgb(cell: MapCoverageCell): Int {
        val visible = maxOf(cell.bestPixelsPerFoot[0], cell.bestPixelsPerFoot[1])
        val ir = cell.bestPixelsPerFoot[2]
        val vRatio = if (settings.requiredPixelsPerFoot > 0) visible / settings.requiredPixelsPerFoot else 0.0
        val irRatio = if (settings.requiredIRPixelsPerFoot > 0) ir / settings.requiredIRPixelsPerFoot else 0.0
        if (!(maxOf(irRatio, vRatio) > 0)) return 0
        // Cumulative POD across distinct passes, against the target of the sensor that saw the cell.
        val passes = cell.scoringPassDwells()
        val md = settings.minDwellSeconds
        val pod = maxOf(
            if (visible > 0) MapCoveragePod.cumulativeDwell(passes, settings.requiredPixelsPerFoot, md) else 0.0,
            if (ir > 0) MapCoveragePod.cumulativeDwell(passes, settings.requiredIRPixelsPerFoot, md) else 0.0,
        )
        val ratio = MapCoveragePod.colorRatio(pod)
        if (!(ratio > 0)) {
            // Seen only in passes shorter than 0.2 s of dwell: not scored, transparent.
            if (MapCoveragePod.dwellUnscored(passes)) return 0
            // Only passes below the resolvability floor: still show the cell as weak (red).
            return MapCoverageColor.argb(0.01, 1.0, MIN_SHADING_ALPHA)
        }
        val greenDepth = MapCoveragePod.greenDepth(pod, passes, md)
        // Bidirectional on: cells seen from one direction only are dimmed, as in the GeoTIFF.
        val maxAlpha = if (settings.bidirectional && !cell.bidirectionalCovered) MapCoverageGeoTiff.SINGLE_DIRECTION_ALPHA
            else MapCoverageColor.DEFAULT_ALPHA
        val minAlpha = minOf(MIN_SHADING_ALPHA, maxAlpha)
        val alpha = minAlpha + (maxAlpha - minAlpha) * minOf(1.0, ratio)
        return MapCoverageColor.argb(ratio, 1.0, alpha, greenDepth)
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
        viewDepth = MapCoverageSettings.clampViewDepth(prefs.getFloat("coverage_view_depth", MapCoverageSettings.DEFAULT_VIEW_DEPTH.toFloat()).toDouble()),
        minDwellSeconds = MapCoverageSettings.clampMinDwell(prefs.getFloat("coverage_min_dwell_s", MapCoverageSettings.DEFAULT_MIN_DWELL_S.toFloat()).toDouble()),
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
            .putFloat("coverage_view_depth", MapCoverageSettings.clampViewDepth(settings.viewDepth).toFloat())
            .putFloat("coverage_min_dwell_s", MapCoverageSettings.clampMinDwell(settings.minDwellSeconds).toFloat())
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
            val ok = runCatching { recorded.load(MapCoverageArchiveStore.readGridText(m)); true }.getOrDefault(false)
            if (ok) return sameContent(recorded, grid)
        }
        val archived = MapCoverageGrid()
        val loaded = runCatching { MapCoverageArchiveStore.loadGrid(archived, directory, latest, mode) }.getOrDefault(false)
        return loaded && sameContent(archived, grid)
    }
}
