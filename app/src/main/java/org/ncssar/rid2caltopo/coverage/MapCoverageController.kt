package org.ncssar.rid2caltopo.coverage

import android.content.SharedPreferences

/**
 * Phase 1 coverage controller: toggle, Reset, settings and per-incident persistence.
 * UI-independent so the gear-menu entry can call it without owning coverage logic.
 */
class MapCoverageController(
    private val prefs: MapCoverageSettingsStore,
    val grid: MapCoverageGrid = MapCoverageGrid(),
    val brush: MapCoverageBrush = MapCoverageBrush(),
) {
    var settings: MapCoverageSettings = prefs.load()
        private set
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

    /**
     * Coverage is shown when the toggle is on and SEI has been seen (or cells exist, e.g. loaded from the incident
     * file). Painted coverage stays visible through telemetry dropouts; only the toggle off or Reset hides it.
     */
    val displayVisible: Boolean get() = settings.enabled && (seiAvailable || seiSeen || grid.count > 0)

    /** The toggle can be turned on only while SEI telemetry is available. */
    val toggleEnabled: Boolean get() = seiAvailable
    val toggleUnavailableReason: String?
        get() = if (seiAvailable) null else "Coverage needs SEI telemetry from the drone's video stream."

    fun updateSettings(transform: (MapCoverageSettings) -> MapCoverageSettings) {
        settings = transform(settings)
        prefs.save(settings)
    }

    private var userChoseEnabled = prefs.hasExplicitEnabled()

    fun setSeiAvailable(available: Boolean) {
        seiAvailable = available
        if (available) seiSeen = true
        // Default on when SEI is available, unless the user explicitly turned coverage off.
        if (available && !settings.enabled && !userChoseEnabled) updateSettings { it.copy(enabled = true) }
    }

    /** Toggle. Turning on fails (returns false) when SEI telemetry is unavailable. */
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

    /** Switches incident: saves the previous incident's grid, then loads the new one (survives restarts). */
    fun openIncident(id: String, directory: java.io.File) {
        if (incidentId.isNotEmpty() && incidentId != id) save(directory)
        incidentId = id
        grid.reset(); brush.reset()
        MapCoverageStore.load(grid, directory, id)
    }

    fun save(directory: java.io.File) {
        if (incidentId.isNotEmpty()) MapCoverageStore.save(grid, directory, incidentId)
    }

    /** Feeds one telemetry sample. Without SEI nothing is recorded. */
    fun onSample(s: MapCoverageSample): MapCoverageGateResult {
        val sample = if (seiAvailable) s else s.copy(hasSEI = false)
        val result = brush.process(sample, grid, settings)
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
        if (!seiAvailable) return "Waiting for telemetry"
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
        grid.reset(); brush.reset()
        if (directory != null) save(directory)
    }

    /** Shading for display: best visible or IR resolution of the cell against its threshold. */
    fun shadingArgb(cell: MapCoverageCell): Int {
        val visible = maxOf(cell.bestPixelsPerFoot[0], cell.bestPixelsPerFoot[1])
        val ir = cell.bestPixelsPerFoot[2]
        val vRatio = if (settings.requiredPixelsPerFoot > 0) visible / settings.requiredPixelsPerFoot else 0.0
        val irRatio = if (settings.requiredIRPixelsPerFoot > 0) ir / settings.requiredIRPixelsPerFoot else 0.0
        val ratio = maxOf(irRatio, vRatio)
        if (!(ratio > 0)) return 0
        // Searched cells never fade below MIN_ALPHA; the hue still runs red -> orange -> yellow -> green.
        val alpha = MIN_SHADING_ALPHA + (MapCoverageColor.DEFAULT_ALPHA - MIN_SHADING_ALPHA) * minOf(1.0, ratio)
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
        enabled = prefs.getBoolean("coverage_enabled", true),
        pitchGateDegrees = prefs.getFloat("coverage_pitch_gate_deg", MapCoverageSettings.DEFAULT_PITCH_GATE_DEGREES.toFloat()).toDouble(),
        bidirectional = prefs.getBoolean("coverage_bidirectional", false),
        cellSizeMeters = prefs.getFloat("coverage_cell_size_m", 5f).toDouble(),
        requiredPixelsPerFoot = prefs.getFloat("coverage_required_ppf", 10f).toDouble(),
        requiredIRPixelsPerFoot = prefs.getFloat("coverage_required_ir_ppf", 5f).toDouble(),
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
            .apply()
    }
}
