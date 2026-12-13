package org.ncssar.rid2caltopo.video

import StreamsViewModel
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.osmdroid.views.MapView

/** Visual updates inside the 10–15 Hz target. Terrain itself stays on the 500 ms worker. */
internal const val CAMERA_FOOTPRINT_FRAME_MS = 80L

/**
 * Latest terrain outlines. Not Compose state: publishing a pass must not rebuild every map overlay.
 */
internal class CameraFootprintTerrainCache {
    @Volatile var value: Map<String, Pair<CameraFootprintInput, CameraFootprintOutline>> = emptyMap()
}

/** Pan/zoom notifies only the footprint HUD. The listener is installed once on the MapView. */
internal class CameraFootprintProjectionClock {
    @Volatile var mapView: MapView? = null
    var onChange: (() -> Unit)? = null
    fun bump() { onChange?.invoke() }
}

internal fun cameraFootprintAttempts(
    viewModel: StreamsViewModel,
    nowMs: Long = System.currentTimeMillis(),
): List<CameraFootprintAttempt> {
    val result = ArrayList<CameraFootprintAttempt>()
    viewModel.droneStates.forEach { (designator, state) ->
        if (!viewModel.cameraFootprintEnabled(state.remoteId)) return@forEach
        val choice = viewModel.altitudeCoordinator.cameraFootprintReference(designator)
        val designators = viewModel.cameraTelemetryDesignatorsFor(state.remoteId, state.mappedId)
        val camera = designators.firstNotNullOfOrNull { viewModel.cameraFootprintTelemetryFor(it) }
        val current = designators.firstNotNullOfOrNull {
            org.ncssar.rid2caltopo.video.ffmpeg.StreamCameraTelemetryRegistry.freshOperationalPosition(it, nowMs)
        }
        val azimuth = camera?.fovAzimuthDeg
        val cameraLat = camera?.latitudeDeg
        val cameraLng = camera?.longitudeDeg
        val frameHeight = camera?.relativeUpMeters
        val currentHeight = current?.relativeUpMeters
        val hasTelemetry = azimuth != null && cameraLat != null && cameraLng != null &&
            frameHeight != null && currentHeight != null
        val scanZone = designators.firstNotNullOfOrNull { id ->
            viewModel.anomalyConfigFor(id).takeIf { it.enabled }?.scanZone?.toDouble()
        }
        result += cameraFootprintAttempt(
            designator, choice, hasTelemetry,
            cameraLat ?: 0.0, cameraLng ?: 0.0, frameHeight ?: 0.0, currentHeight ?: 0.0,
            azimuth ?: 0.0, camera?.tiltDeg ?: 0.0, camera?.horizontalFovDeg ?: 0.0, camera?.verticalFovDeg ?: 0.0,
            scanZone,
        )
    }
    return result
}

internal fun currentCameraFootprintInputs(
    viewModel: StreamsViewModel,
    nowMs: Long = System.currentTimeMillis(),
): Map<String, CameraFootprintInput> {
    val result = LinkedHashMap<String, CameraFootprintInput>()
    for (attempt in cameraFootprintAttempts(viewModel, nowMs)) {
        val input = attempt.input ?: continue
        result[attempt.id] = input
    }
    return result
}

/**
 * Draws the footprint in its own Compose layer. Invalidating this canvas does not remove and
 * rebuild the osmdroid overlay list, and the canvas has no pointer input so map gestures fall through.
 */
@Composable
internal fun CameraFootprintHud(
    viewModel: StreamsViewModel,
    terrain: CameraFootprintTerrainCache,
    projectionClock: CameraFootprintProjectionClock,
    modifier: Modifier = Modifier,
    /** Selected target marker (BTRX pinned / focused source), for the crosshair's distance and bearing. */
    target: Pair<Double, Double>? = null,
) {
    val drawingsState = remember { mutableStateOf<List<CameraFootprintDrawing>>(emptyList()) }
    val overlayBook = remember { CameraFootprintOverlayBook() }
    val debugThrottle = remember { CameraFootprintDebugThrottle() }
    val transitionLog = remember {
        CameraFootprintTransitionLog { line ->
            org.ncssar.rid2caltopo.data.CaltopoClient.CTDebug("CameraFootprint", line)
        }
    }
    var projectionTick by remember { mutableIntStateOf(0) }
    DisposableEffect(projectionClock) {
        projectionClock.onChange = {
            if (drawingsState.value.isNotEmpty()) projectionTick++
        }
        onDispose { projectionClock.onChange = null }
    }
    LaunchedEffect(viewModel, terrain) {
        while (isActive) {
            val attempts = cameraFootprintAttempts(viewModel)
            val inputs = LinkedHashMap<String, CameraFootprintInput>()
            for (attempt in attempts) {
                val input = attempt.input ?: continue
                inputs[attempt.id] = input
            }
            val cached = terrain.value
            // Replace-in-place per aircraft; empty inputs (toggle off / stream end) remove overlays.
            overlayBook.sync(inputs, cached)
            val nowMs = System.currentTimeMillis()
            debugThrottle.retain(inputs.keys)
            val active = attempts.map { it.id }.toSet()
            for (attempt in attempts) {
                if (attempt.input != null) continue
                transitionLog.note(attempt.id, false, attempt.hideReason, attempt.aglMeters, attempt.source, null)
            }
            drawingsState.value = inputs.mapNotNull { (id, input) ->
                val terrain = cameraFootprintTerrainForDisplay(cached[id], input)
                val drawing = cameraFootprintLiveDrawing(input, terrain)
                val outline = cameraFootprintDisplayOutline(drawing)
                val shown = outline.size >= 3
                transitionLog.note(
                    id, shown, if (shown) null else "empty_outline", input.height, input.heightSource,
                    if (shown) outline.center != null else null,
                )
                if (!shown) return@mapNotNull null
                if (debugThrottle.shouldLog(id, nowMs)) {
                    org.ncssar.rid2caltopo.data.CaltopoClient.CTDebug(
                        "CameraFootprint",
                        cameraFootprintDebugLine(
                            source = "SEI",
                            gimbalTiltDeg = input.tilt,
                            headingDeg = input.azimuth,
                            aglMeters = input.height,
                            nearGroundMeters = outline.nearGroundMeters,
                            farGroundMeters = outline.farGroundMeters,
                            clamped = outline.clamped,
                            heightSource = input.heightSource,
                        ),
                    )
                }
                drawing
            }
            transitionLog.retain(active)
            delay(CAMERA_FOOTPRINT_FRAME_MS)
        }
    }
    val density = LocalContext.current.resources.displayMetrics.density
    val paints = remember(density) { CameraFootprintStrokePaints(density) }
    // Read in composition so a pan or a new pose recomposes only this HUD.
    val frame = projectionTick
    val posed = drawingsState.value
    Canvas(modifier.fillMaxSize()) {
        if (frame < 0 || posed.isEmpty()) return@Canvas
        val map = projectionClock.mapView ?: return@Canvas
        drawIntoCanvas { canvas ->
            drawCameraFootprints(canvas.nativeCanvas, map, posed, paints, density, target)
        }
    }
}

/**
 * [CameraFootprintHud] with the crosshair target (Nov 16): the inspected BTRX source, else the
 * focused one (its estimate, else its strongest-here point). Collects the bearing snapshot in
 * its own scope so the map pane does not recompose once a second.
 */
@Composable
internal fun CameraFootprintHudWithBtrxTarget(
    viewModel: StreamsViewModel,
    terrain: CameraFootprintTerrainCache,
    projectionClock: CameraFootprintProjectionClock,
    modifier: Modifier = Modifier,
    inspectKey: Long?,
    bearingOn: Boolean,
) {
    val snap by org.ncssar.rid2caltopo.btrx.BtrxManager.bearing.snapshot.collectAsState()
    val target = btrxCrosshairTarget(if (bearingOn) snap else null, inspectKey)
    CameraFootprintHud(viewModel, terrain, projectionClock, modifier, target)
}

internal fun btrxCrosshairTarget(snap: org.ncssar.rid2caltopo.btrx.BtrxBearingSnapshot?, inspectKey: Long?): Pair<Double, Double>? {
    snap ?: return null
    val src = when {
        inspectKey != null -> snap.sources.firstOrNull { it.key == inspectKey }
        else -> org.ncssar.rid2caltopo.btrx.BtrxBearingView.focusedSource(snap.sources, snap.focusKey)
    } ?: return null
    src.estimate?.let { return it.lat to it.lon }
    val lat = src.strongestLat ?: return null
    val lon = src.strongestLon ?: return null
    return lat to lon
}
