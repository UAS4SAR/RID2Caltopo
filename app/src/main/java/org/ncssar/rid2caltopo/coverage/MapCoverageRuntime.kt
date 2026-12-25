package org.ncssar.rid2caltopo.coverage

import android.app.Application
import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ncssar.rid2caltopo.data.CaltopoMap
import org.ncssar.rid2caltopo.video.CameraFootprintHeightChoice
import org.ncssar.rid2caltopo.video.CameraFootprintHeightSource
import StreamsViewModel
import org.ncssar.rid2caltopo.video.ffmpeg.StreamCameraTelemetryRegistry

/**
 * Android runtime for map coverage Phase 1: finds the activity's StreamsViewModel, feeds live SEI
 * camera telemetry with DEM height above ground into MapCoverageController, and follows the incident
 * (filesDir/clues/coverage-<incident>.json). Started by the coverage overlay/menu helpers, so
 * MapPane.kt does not own coverage state. No coordinates are logged.
 */
object MapCoverageRuntime {
    private const val POLL_MS = 250L
    private const val SAVE_EVERY_MS = 10_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val saveLock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false
    private var app: Application? = null
    private lateinit var controllerRef: MapCoverageController
    private var dirty = false
    private val lastReceivedAt = HashMap<String, Long>()

    private val _revision = MutableStateFlow(0)
    /** Bumped whenever coverage cells or settings change, so the overlay redraws. */
    val revision: StateFlow<Int> = _revision
    private val _seiAvailable = MutableStateFlow(false)
    val seiAvailable: StateFlow<Boolean> = _seiAvailable
    private val _status = MutableStateFlow<String?>(null)
    /** Live coverage status while enabled (null when off). */
    val status: StateFlow<String?> = _status
    private val _settings = MutableStateFlow(MapCoverageSettings())
    val settings: StateFlow<MapCoverageSettings> = _settings
    private val _archiveSummary = MutableStateFlow<String?>(null)
    val archiveSummary: StateFlow<String?> = _archiveSummary

    val controller: MapCoverageController get() = controllerRef

    private fun cluesDir() = MapCoverageStore.cluesDirectory(app!!.filesDir)

    /** Notes the hosting activity so its StreamsViewModel can be found (callbacks miss earlier activities). */
    fun noteContext(context: Context) {
        var c: Context? = context
        while (c is android.content.ContextWrapper) {
            if (c is android.app.Activity) { synchronized(activities) { activities.add(c) }; return }
            c = c.baseContext
        }
    }

    @Synchronized
    fun ensureStarted(context: Context) {
        if (started) return
        val application = context.applicationContext as Application
        app = application
        // Stored settings are read on Dispatchers.IO, never on the main thread (StrictMode startup check).
        controllerRef = MapCoverageController(
            SharedPreferencesCoverageSettingsStore(application.getSharedPreferences("map_coverage", Context.MODE_PRIVATE)),
            loadSettingsNow = false,
        )
        _settings.value = controllerRef.settings
        started = true
        scheduleStorageLifecycle(application)
        registerActivityTracking(application)
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { controllerRef.loadStoredSettings() } }
            changed()
            loop(application)
        }
    }

    /** Once per process: coverage storage lifecycle on a low-priority background thread (never the main thread). */
    private fun scheduleStorageLifecycle(application: Application) {
        Thread({
            runCatching {
                val prefs = application.getSharedPreferences("map_coverage", Context.MODE_PRIVATE)
                val active = if (::controllerRef.isInitialized) controllerRef.incidentId.ifEmpty { null } else null
                MapCoverageStorageLifecycle.run(
                    MapCoverageStore.cluesDirectory(application.filesDir),
                    active,
                    MapCoverageStorageSettings.archiveAfterDays(prefs),
                    MapCoverageStorageSettings.deleteAfterDays(prefs),
                )
            }
        }, "coverage-storage-lifecycle").apply { priority = Thread.MIN_PRIORITY; isDaemon = true }.start()
    }

    /** Directory holding coverage files (for Manage Storage). */
    fun coverageDirectory(context: Context): java.io.File = MapCoverageStore.cluesDirectory(context.applicationContext.filesDir)

    // Activities seen through Application lifecycle callbacks (no hidden-API reflection).
    private val activities = java.util.Collections.newSetFromMap(java.util.WeakHashMap<android.app.Activity, Boolean>())
    private var callbacksRegistered = false

    private fun registerActivityTracking(application: Application) {
        if (callbacksRegistered) return
        callbacksRegistered = true
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) {
                synchronized(activities) { activities.add(activity) }
            }
            override fun onActivityStarted(activity: android.app.Activity) { synchronized(activities) { activities.add(activity) } }
            override fun onActivityResumed(activity: android.app.Activity) { synchronized(activities) { activities.add(activity) } }
            override fun onActivityPaused(activity: android.app.Activity) {}
            override fun onActivityStopped(activity: android.app.Activity) { saveNowAsync() }
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: android.app.Activity) { synchronized(activities) { activities.remove(activity) } }
        })
    }

    @Volatile private var attached: java.lang.ref.WeakReference<StreamsViewModel>? = null

    /** Direct hook from R2CActivity: the reliable source of the StreamsViewModel. */
    fun attachViewModel(context: Context, viewModel: StreamsViewModel) {
        attached = java.lang.ref.WeakReference(viewModel)
        ensureStarted(context)
    }

    private fun findViewModel(): StreamsViewModel? {
        attached?.get()?.let { return it }
        val snapshot = synchronized(activities) { activities.toList() }
        for (a in snapshot) {
            val owner = a as? ViewModelStoreOwner ?: continue
            val store = owner.viewModelStore
            for (k in store.keys()) {
                val vm = store[k]
                if (vm is StreamsViewModel) return vm
            }
        }
        return null
    }

    private suspend fun loop(application: Application) {
        var viewModel: StreamsViewModel? = null
        var lastSave = 0L
        var lastIncidentCheck = 0L
        while (scope.isActive) {
            try {
                if (viewModel == null) viewModel = findViewModel()
                val now = System.currentTimeMillis()
                if (now - lastIncidentCheck >= 2_000L) {
                    lastIncidentCheck = now
                    val incident = CaltopoMap.GetMapId()?.trim().orEmpty().ifEmpty { "standalone" }
                    if (incident != controllerRef.incidentId) {
                        withContext(Dispatchers.IO) { controllerRef.openIncident(incident, cluesDir()) }
                        lastReceivedAt.clear()
                        dirty = false
                        _revision.value++
                    }
                }
                viewModel?.let { poll(it, now) }
                _status.value = controllerRef.liveStatus(now)
                if (viewModel == null && controllerRef.displayVisible && controllerRef.seiAvailable) _status.value = "Waiting for drone telemetry"
                if (dirty && now - lastSave >= SAVE_EVERY_MS) {
                    lastSave = now
                    withContext(Dispatchers.IO) { synchronized(saveLock) { controllerRef.save(cluesDir()) } }
                    dirty = false
                }
            } catch (_: Throwable) {
                // Coverage must never disturb the map; details are not logged to avoid coordinates.
            }
            delay(POLL_MS)
        }
    }

    private fun poll(vm: StreamsViewModel, nowMs: Long) {
        var anySEI = false
        var painted = false
        for ((designator, state) in vm.droneStates.toMap()) {
            val designators = vm.cameraTelemetryDesignatorsFor(state.remoteId, state.mappedId)
            val camera = designators.firstNotNullOfOrNull { vm.cameraFootprintTelemetryFor(it) }
                ?: designators.firstNotNullOfOrNull { StreamCameraTelemetryRegistry.freshOperationalPosition(it, nowMs) }
                ?: continue
            anySEI = true
            val key = designator
            if (lastReceivedAt[key] == camera.receivedAtMs) continue
            lastReceivedAt[key] = camera.receivedAtMs
            val lat = camera.latitudeDeg ?: continue
            val lon = camera.longitudeDeg ?: continue
            val heading = camera.fovAzimuthDeg ?: camera.azimuthDeg ?: continue
            val choice = vm.altitudeCoordinator.cameraFootprintReference(designator)
            val demAgl = if (choice is CameraFootprintHeightChoice.Ready && choice.source == CameraFootprintHeightSource.DEM_AGL)
                choice.heightMeters else null
            if (!controllerRef.active) continue
            val sample = MapCoverageSample(
                latitude = lat, longitude = lon, aglMeters = demAgl,
                headingDegrees = heading, pitchDegrees = camera.tiltDeg,
                horizontalFovDegrees = camera.horizontalFovDeg, verticalFovDegrees = camera.verticalFovDeg,
                sensor = MapCoverageSensorDetect.detect(camera.horizontalFovDeg, camera.verticalFovDeg), sensorPackage = "DJI-SEI", hasSEI = true,
                pilot = state.pilotCallsign ?: "", drone = state.mappedId.ifBlank { designator },
                timeMs = camera.receivedAtMs,
            )
            if (controllerRef.onSample(sample) == MapCoverageGateResult.PAINT) painted = true
        }
        if (anySEI != _seiAvailable.value) {
            _seiAvailable.value = anySEI
            controllerRef.setSeiAvailable(anySEI)
        }
        if (painted) { dirty = true; _revision.value++ }
    }

    private fun changed() {
        _settings.value = controllerRef.settings
        _revision.value++
    }

    fun setEnabled(on: Boolean): Boolean {
        val ok = controllerRef.setEnabled(on)
        changed()
        return ok
    }

    fun setPitchGateDegrees(deg: Double) { controllerRef.setPitchGateDegrees(deg); changed() }
    fun setBidirectional(on: Boolean) { controllerRef.setBidirectional(on); changed() }
    fun setViewDepth(depth: Double) { controllerRef.setViewDepth(depth); changed() }
    fun setMinDwellSeconds(seconds: Double) { controllerRef.setMinDwellSeconds(seconds); changed() }
    fun setTargetPreset(preset: MapCoverageTargetPreset) { controllerRef.setTargetPreset(preset); changed() }
    fun setCustomTarget(mode: CoverageSensorMode, pxPerFoot: Double) { controllerRef.setCustomTarget(mode, pxPerFoot); changed() }

    fun resetAll() {
        controllerRef.resetAll(null)
        dirty = false
        _revision.value++
    }

    fun reset() {
        controllerRef.reset(null)
        dirty = false
        _revision.value++
    }

    fun saveNow() {
        if (!started) return
        try { synchronized(saveLock) { controllerRef.save(cluesDir()) }; dirty = false } catch (_: Throwable) {}
    }

    /** Lifecycle save (onActivityStopped): writes on Dispatchers.IO so the main thread does no disk I/O. */
    fun saveNowAsync() {
        if (!started) return
        ioScope.launch { saveNow() }
    }

    /** Reset after the user confirms; the incident file rewrite runs on Dispatchers.IO. */
    fun resetAsync() {
        if (!started) return
        controllerRef.reset(null)
        dirty = false
        _revision.value++
        ioScope.launch { saveNow() }
    }

    /** Reset Coverage after the user confirms: resets both Visual and IR; the incident file rewrite runs on Dispatchers.IO. */
    fun resetAllAsync() {
        if (!started) return
        controllerRef.resetAll(null)
        dirty = false
        _revision.value++
        ioScope.launch { saveNow() }
    }

    /** Archives current coverage as a GeoTIFF + restorable snapshot on IO dispatcher. */
    suspend fun archiveNow(): Result<MapCoverageArchiveEntry> = withContext(Dispatchers.IO) {
        runCatching {
            val entry = controllerRef.archiveSnapshot(cluesDir())
            _archiveSummary.value = MapCoverageArchiveSummary.archived(cluesDir(), entry, archiveMode(entry))
            entry
        }
    }

    /** Ensures current coverage is archived as GeoTIFF and returns a ready-to-share publish request. */
    suspend fun preparePublishNow(): Result<MapCoveragePublishRequest> = withContext(Dispatchers.IO) {
        runCatching {
            val req = controllerRef.preparePublish(cluesDir())
            val kb = (req.byteCount + 1023L) / 1024L
            _archiveSummary.value = "GeoTIFF ready: ${req.droneDesignator} (${req.cellCount} cells, ${kb} KB)"
            req
        }
    }

    private val _publishStatus = MutableStateFlow<String?>(null)
    /** Live publish progress / result shown in the Coverage dialog. */
    val publishStatus: StateFlow<String?> = _publishStatus
    fun clearPublishStatus() { _publishStatus.value = null }

    private val publishTransport = object : MapCoveragePublisher.Transport {
        private fun run(method: org.ncssar.rid2caltopo.data.CaltopoSession.CtsMethod_t, path: String, json: org.json.JSONObject?): MapCoveragePublisher.Response {
            val op = org.ncssar.rid2caltopo.data.CaltopoSession.BgCoverageRequest(method, path, json)
            return MapCoveragePublisher.Response(op.goodResponse && op.responseCode in 200..299, op.responseCode, op.responseJson, op.response)
        }
        override fun post(path: String, json: org.json.JSONObject) =
            run(org.ncssar.rid2caltopo.data.CaltopoSession.CtsMethod_t.POST, path, json)
        override fun get(path: String) =
            run(org.ncssar.rid2caltopo.data.CaltopoSession.CtsMethod_t.GET, path, null)
        override fun delete(path: String) =
            run(org.ncssar.rid2caltopo.data.CaltopoSession.CtsMethod_t.DELETE, path, null)
    }

    private fun deviceName(): String = runCatching { org.ncssar.rid2caltopo.app.R2CActivity.MyDeviceName }.getOrDefault("")
    private fun deviceId(): String = runCatching { CaltopoMap.GetMyUUID() }.getOrDefault("")

    fun coverageSheetTitle(): String = coverageSheetTitle(controllerRef.selectedMode)
    fun coverageSheetTitle(mode: CoverageSensorMode): String = MapCoveragePublisher.datedSheetTitle(deviceName(), mode)

    /** Selects the Visual or IR coverage shown and acted on. */
    fun selectMode(mode: CoverageSensorMode) {
        controllerRef.selectMode(mode)
        changed()
    }

    /** Archive modes resolved on Dispatchers.IO, so UI reads never touch disk. */
    private val archiveModes = java.util.concurrent.ConcurrentHashMap<String, CoverageSensorMode>()

    /** Archive mode, resolving legacy archives without sensorMode from their grid. */
    fun archiveMode(entry: MapCoverageArchiveEntry): CoverageSensorMode {
        CoverageSensorMode.fromKey(entry.sensorMode)?.let { return it }
        return archiveModes[entry.archiveId] ?: CoverageSensorMode.VISUAL
    }

    /** Resolves and caches archive modes; disk reads happen here, so call on an I/O thread. */
    private fun cacheArchiveModes(entries: List<MapCoverageArchiveEntry>) {
        for (e in entries) {
            if (CoverageSensorMode.fromKey(e.sensorMode) != null || archiveModes.containsKey(e.archiveId)) continue
            archiveModes[e.archiveId] = runCatching { MapCoverageArchiveStore.sensorModeOf(cluesDir(), e) }.getOrDefault(CoverageSensorMode.VISUAL)
        }
    }

    fun archiveLabel(entry: MapCoverageArchiveEntry): String = MapCoverageArchiveLabel.format(entry, archiveMode(entry))

    /** Modes a snapshot restores: Visual and IR for a combined snapshot, otherwise its single mode. */
    fun archiveModes(entry: MapCoverageArchiveEntry): List<CoverageSensorMode> =
        if (entry.isBoth) listOf(CoverageSensorMode.VISUAL, CoverageSensorMode.IR) else listOf(archiveMode(entry))

    /** True when any mode the snapshot restores already has active cells (prompt Merge or Replace). */
    fun restoreTargetHasCells(entry: MapCoverageArchiveEntry): Boolean = restoreTargetHasCells(entry, null)

    /** True when any target mode being restored already has active cells (prompt Merge or Replace). */
    fun restoreTargetHasCells(entry: MapCoverageArchiveEntry, modeFilter: CoverageSensorMode?): Boolean =
        archiveModes(entry).filter { modeFilter == null || it == modeFilter }.any { controllerRef.cellCount(it) > 0 }

    /** MapGeoImage features currently on the connected map (id + title). */
    private fun mapSheets(): List<MapCoveragePublisher.MapSheet> = runCatching {
        CaltopoMap.GetArtifactFeatureSnapshot().mapNotNull { f ->
            val p = f.optJSONObject("properties") ?: return@mapNotNull null
            if (p.optString("class") != "MapGeoImage") return@mapNotNull null
            val id = f.optString("id", "").trim()
            if (id.isEmpty()) null else MapCoveragePublisher.MapSheet(id, p.optString("title", ""))
        }
    }.getOrDefault(emptyList())

    /** Stored sheet id for this map from any archive of this incident. */
    private fun storedSheetId(mapId: String, mode: CoverageSensorMode): String? = runCatching {
        controllerRef.listArchives(cluesDir()).firstOrNull {
            !it.publishedSheetId.isNullOrBlank() && it.publishedMapId == mapId && archiveMode(it) == mode
        }?.publishedSheetId
    }.getOrNull()

    /** Other mode's deterministic id; the legacy (pre-split) sheet id is never a candidate for either mode. */
    private fun otherModeId(mapId: String, mode: CoverageSensorMode) =
        MapCoveragePublisher.datedDeterministicSheetId(deviceId(), mapId, if (mode == CoverageSensorMode.IR) CoverageSensorMode.VISUAL else CoverageSensorMode.IR,
            MapCoveragePublisher.dayPrefix())

    /** Candidate ids of this device's coverage sheet, best first. */
    private fun sheetCandidates(mapId: String, mode: CoverageSensorMode): List<String> {
        val det = MapCoveragePublisher.datedDeterministicSheetId(deviceId(), mapId, mode, MapCoveragePublisher.dayPrefix())
        // A stored id from an earlier day's sheet must not be updated or removed by today's publish/remove.
        val stored = MapCoveragePublisher.storedSheetIdForTitle(mapSheets(), storedSheetId(mapId, mode), coverageSheetTitle(mode))
        val matched = MapCoveragePublisher.matchExistingSheet(
            mapSheets().filterNot { it.id.equals(otherModeId(mapId, mode), true) }, det, stored, coverageSheetTitle(mode))
        return listOfNotNull(matched, stored, det).filterNot { it.equals(otherModeId(mapId, mode), true) }
    }

    /** True when a coverage sheet for this device+map is known or present. */
    suspend fun hasRemovableSheetNow(): Boolean = withContext(Dispatchers.IO) {
        val mapId = runCatching { CaltopoMap.GetMapId() }.getOrDefault("")
        mapId.isNotBlank()
    }

    /** Deletes this device's coverage sheet from the connected CalTopo map. */
    suspend fun removeFromCaltopoNow(): Result<String> = withContext(Dispatchers.IO) {
        val tag = "MapCoveragePublish"
        val mode = controllerRef.selectedMode
        val title = coverageSheetTitle(mode)
        val mapId = runCatching { CaltopoMap.GetMapId() }.getOrDefault("")
        if (mapId.isBlank()) {
            val msg = "Remove failed: no CalTopo map is connected."
            _publishStatus.value = msg
            return@withContext Result.failure(Exception(msg))
        }
        _publishStatus.value = "Removing from CalTopo…"
        when (val r = MapCoveragePublisher.remove(mapId, sheetCandidates(mapId, mode), publishTransport)) {
            is MapCoveragePublisher.RemoveOutcome.Removed -> {
                runCatching { controllerRef.clearPublished(cluesDir(), mode) }
                val msg = "Removed from CalTopo: $title"
                _publishStatus.value = msg
                org.ncssar.rid2caltopo.data.CaltopoClient.CTInfo(tag, "remove ok")
                Result.success(msg)
            }
            MapCoveragePublisher.RemoveOutcome.NotFound -> {
                runCatching { controllerRef.clearPublished(cluesDir(), mode) }
                val msg = "No ${mode.displayName} coverage sheet for this device was found on the CalTopo map."
                _publishStatus.value = msg
                org.ncssar.rid2caltopo.data.CaltopoClient.CTInfo(tag, "remove: sheet not found")
                Result.failure(Exception(msg))
            }
            is MapCoveragePublisher.RemoveOutcome.Failed -> {
                val msg = "Remove failed" + (if (r.httpCode > 0) " (HTTP ${r.httpCode})" else "") + ": ${r.message}"
                _publishStatus.value = msg
                org.ncssar.rid2caltopo.data.CaltopoClient.CTWarn(tag, "remove failed http=${r.httpCode}")
                Result.failure(Exception(msg))
            }
        }
    }

    /**
     * Saves current coverage, then uploads its GeoTIFF to CalTopo and attaches it as a Map Sheet in
     * the dated archive folder. Progress and the result are published on [publishStatus].
     */
    /**
     * Runs publish on the runtime's own scope so closing the Coverage dialog cannot cancel it and leave the
     * status stuck on a progress label. Always ends with a final status.
     */
    suspend fun publishNow(): Result<MapCoveragePublisher.Outcome.Published> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { kotlinx.coroutines.withContext(publishScope.coroutineContext) { publishNowInternal() } }

    /** True when both Visual and IR have current cells or a saved archive. Reads archives on Dispatchers.IO. */
    suspend fun bothModesAvailableNow(): Boolean = withContext(Dispatchers.IO) {
        val archives = runCatching { controllerRef.listArchives(cluesDir()) }.getOrDefault(emptyList()).also { cacheArchiveModes(it) }
        CoverageSensorMode.entries.all { m ->
            controllerRef.cellCount(m) > 0 || archives.any { m in archiveModes(it) }
        }
    }

    /**
     * Publishes Visual then IR sequentially, each to its own sheet. Ends with a final status that names
     * which modes succeeded and which failed.
     */
    suspend fun publishBothNow(): Boolean =
        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
            kotlinx.coroutines.withContext(publishScope.coroutineContext) {
                val results = LinkedHashMap<CoverageSensorMode, Result<MapCoveragePublisher.Outcome.Published>>()
                try {
                    for (mode in listOf(CoverageSensorMode.VISUAL, CoverageSensorMode.IR)) {
                        _publishStatus.value = "Publishing ${mode.displayName} to CalTopo…"
                        results[mode] = try {
                            publishModeInternal(mode, "Publishing ${mode.displayName} to CalTopo")
                        } catch (e: Throwable) {
                            Result.failure(Exception(e.message ?: "unknown error"))
                        }
                    }
                } finally {
                    _publishStatus.value = publishBothSummary(results.mapValues { (_, r) -> r.exceptionOrNull()?.message })
                }
                results.values.all { it.isSuccess }
            }
        }

    /** Summary for Publish Both. [failures] maps each attempted mode to its error message, or null on success. */
    fun publishBothSummary(failures: Map<CoverageSensorMode, String?>): String {
        val ok = failures.filterValues { it == null }.keys
        val bad = failures.filterValues { it != null }
        if (bad.isEmpty() && ok.size == 2) return "Published Visual and IR to CalTopo"
        val parts = ArrayList<String>()
        if (ok.isNotEmpty()) parts.add("Published " + ok.joinToString(" and ") { it.displayName } + " to CalTopo")
        for ((mode, msg) in bad) parts.add("${mode.displayName} failed: ${msg ?: "unknown error"}")
        return parts.joinToString(". ").ifEmpty { "Publish failed." }
    }

    private val publishScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    private suspend fun publishNowInternal(): Result<MapCoveragePublisher.Outcome.Published> =
        publishModeInternal(controllerRef.selectedMode, null)

    /** Publishes one mode. [label] prefixes progress text (Publish Both); null keeps the single-publish wording. */
    private suspend fun publishModeInternal(mode: CoverageSensorMode, label: String?): Result<MapCoveragePublisher.Outcome.Published> = withContext(Dispatchers.IO) {
        val tag = "MapCoveragePublish"
        val prefix = if (label != null) "$label: " else ""
        _publishStatus.value = if (label != null) "$label…" else "Saving coverage…"
        val req = try {
            controllerRef.preparePublish(cluesDir(), mode, System.currentTimeMillis())
        } catch (e: Throwable) {
            val reason = e.message ?: "unknown error"
            val msg = if (reason.startsWith("No coverage")) "No coverage cells to publish." else "Publish failed while saving coverage: $reason"
            _publishStatus.value = msg
            org.ncssar.rid2caltopo.data.CaltopoClient.CTWarn(tag, msg)
            return@withContext Result.failure(Exception(msg))
        }
        if (!controllerRef.publishHasGreenCoverage(cluesDir(), mode, req.archiveId)) {
            val msg = "No green coverage to publish."
            _publishStatus.value = msg
            org.ncssar.rid2caltopo.data.CaltopoClient.CTWarn(tag, msg)
            return@withContext Result.failure(Exception(msg))
        }
        val entry = controllerRef.listArchives(cluesDir()).firstOrNull { it.archiveId == req.archiveId } ?: controllerRef.lastArchiveEntry
        val mapId = runCatching { CaltopoMap.GetMapId() }.getOrDefault("")
        if (mapId.isBlank()) {
            val msg = "Publish failed: no CalTopo map is connected. Coverage is saved locally."
            _publishStatus.value = msg
            org.ncssar.rid2caltopo.data.CaltopoClient.CTWarn(tag, "publish aborted: no map connected")
            return@withContext Result.failure(Exception(msg))
        }
        // Map Sheets are not filed in the Archive Directory; let CalTopo place them (folderId null).
        org.ncssar.rid2caltopo.data.CaltopoClient.CTInfo(tag,
            "publish start archive=${req.archiveId} bytes=${req.byteCount} folder=none")
        val title = coverageSheetTitle(mode)
        val det = MapCoveragePublisher.datedDeterministicSheetId(deviceId(), mapId, mode, MapCoveragePublisher.dayPrefix())
        val matched = MapCoveragePublisher.matchExistingSheet(
            mapSheets().filterNot { it.id.equals(otherModeId(mapId, mode), true) }, det, MapCoveragePublisher.storedSheetIdForTitle(mapSheets(), storedSheetId(mapId, mode), title), title)
        val outcome = MapCoveragePublisher.publish(
            mapId = mapId,
            geoTiff = req.geoTiffFile,
            title = title,
            folderId = null,
            transport = publishTransport,
            targetSheetId = matched ?: det,
            allowNullIdFallback = matched == null,
            replaceExisting = matched != null,
            onProgress = { _publishStatus.value = prefix + it },
        )
        when (outcome) {
            is MapCoveragePublisher.Outcome.Published -> {
                if (entry != null && entry.archiveId == req.archiveId) runCatching { controllerRef.markPublished(cluesDir(), entry, sheetId = outcome.mapGeoImageId, mapId = mapId) }
                val msg = "Published to CalTopo: ${outcome.title}" + if (outcome.updatedInPlace) " (updated in place)" else ""
                _publishStatus.value = msg
                _archiveSummary.value = msg
                org.ncssar.rid2caltopo.data.CaltopoClient.CTInfo(tag, "publish ok archive=${req.archiveId} folder=${if (outcome.folderId != null) "set" else "none"}")
                Result.success(outcome)
            }
            is MapCoveragePublisher.Outcome.Failed -> {
                val msg = outcome.describe() + " Coverage is saved locally."
                _publishStatus.value = msg
                org.ncssar.rid2caltopo.data.CaltopoClient.CTWarn(tag, "publish failed step=${outcome.step} http=${outcome.httpCode}")
                Result.failure(Exception(msg))
            }
        }
    }

    /** Saved coverage archives for the current incident, newest first. */
    suspend fun listArchivesNow(): List<MapCoverageArchiveEntry> = withContext(Dispatchers.IO) {
        runCatching { controllerRef.listArchives(cluesDir()) }.getOrDefault(emptyList()).also { cacheArchiveModes(it) }
    }

    /** Restores a saved archive onto the map. */
    suspend fun restoreNow(entry: MapCoverageArchiveEntry, merge: Boolean = false): Result<MapCoverageArchiveEntry> =
        restoreNow(entry, merge, null)

    /** Restores a saved archive; with [modeFilter], only that mode's coverage is restored. */
    suspend fun restoreNow(entry: MapCoverageArchiveEntry, merge: Boolean, modeFilter: CoverageSensorMode?): Result<MapCoverageArchiveEntry> = withContext(Dispatchers.IO) {
        runCatching {
            check(controllerRef.restoreArchive(entry, cluesDir(), merge, modeFilter)) { "Saved coverage file is missing." }
            dirty = false
            _revision.value++
            _archiveSummary.value = "Restored ${archiveLabel(entry)}."
            entry
        }
    }

    suspend fun archiveCountNow(): Int = withContext(Dispatchers.IO) {
        runCatching { controllerRef.listArchives(cluesDir()).size }.getOrDefault(0)
    }
}
