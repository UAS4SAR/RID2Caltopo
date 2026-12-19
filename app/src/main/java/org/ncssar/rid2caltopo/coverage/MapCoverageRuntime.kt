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
        controllerRef = MapCoverageController(
            SharedPreferencesCoverageSettingsStore(application.getSharedPreferences("map_coverage", Context.MODE_PRIVATE))
        )
        _settings.value = controllerRef.settings
        started = true
        registerActivityTracking(application)
        scope.launch { loop(application) }
    }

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
            override fun onActivityStopped(activity: android.app.Activity) { saveNow() }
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
                    withContext(Dispatchers.IO) { controllerRef.save(cluesDir()) }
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
                sensor = MapCoverageSensor.WIDE, sensorPackage = "DJI-SEI", hasSEI = true,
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

    fun reset() {
        controllerRef.reset(cluesDir())
        dirty = false
        _revision.value++
    }

    fun saveNow() {
        if (!started) return
        try { controllerRef.save(cluesDir()); dirty = false } catch (_: Throwable) {}
    }
}
