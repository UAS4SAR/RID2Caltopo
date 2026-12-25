import kotlinx.coroutines.ensureActive
import org.ncssar.rid2caltopo.video.clueStorage
import org.ncssar.rid2caltopo.video.publishFirstPendingClue
import org.ncssar.rid2caltopo.data.Units
import org.ncssar.rid2caltopo.data.DisplayUnits
import org.ncssar.rid2caltopo.notam.NearbyNotam
import org.ncssar.rid2caltopo.notam.NotamMapFocusRequest
import org.ncssar.rid2caltopo.notam.mapCoordinates
import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Debug
import android.os.Build
import android.os.Process
import android.os.PowerManager
import android.view.Surface
import org.osmdroid.api.IGeoPoint
import org.ncssar.rid2caltopo.video.sameMapDrone
import org.ncssar.rid2caltopo.video.MapViewportBounds
import org.ncssar.rid2caltopo.video.StreamFocusArrival
import org.ncssar.rid2caltopo.video.AndroidClueRecord
import org.ncssar.rid2caltopo.video.AndroidClueStore
import org.ncssar.rid2caltopo.video.ClueTerrainDiagnostics
import org.ncssar.rid2caltopo.video.folderHiddenAfterDefault
import org.ncssar.rid2caltopo.video.MapFolderVisibilityController
import org.ncssar.rid2caltopo.video.MapFolderVisibilityPreferences
import org.ncssar.rid2caltopo.video.mapFolderVisibilityKey
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import androidx.media3.exoplayer.ExoPlayer
import org.ncssar.rid2caltopo.video.StreamRenderRouter
import org.ncssar.rid2caltopo.video.StreamFlightActivityRegistry
import org.ncssar.rid2caltopo.video.SerializedTaskQueue
import org.ncssar.rid2caltopo.video.session.StreamSessionService
import androidx.core.graphics.scale
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import org.ncssar.rid2caltopo.app.StartupCoroutineSafety
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import org.ncssar.rid2caltopo.data.CaltopoClient
import org.ncssar.rid2caltopo.data.CaltopoClient.CTDebug
import org.ncssar.rid2caltopo.data.CaltopoClient.CTError
import org.ncssar.rid2caltopo.data.CaltopoClient.CTInfo
import org.ncssar.rid2caltopo.data.CaltopoClient.CTWarn
import org.ncssar.rid2caltopo.data.CaltopoMap
import org.ncssar.rid2caltopo.data.CaltopoMap.MapStatusListener.mapStatus
import org.ncssar.rid2caltopo.data.CaltopoNode
import org.ncssar.rid2caltopo.btrx.BtrxAccuracyRing
import org.ncssar.rid2caltopo.btrx.BtrxAccuracyRingFiles
import org.ncssar.rid2caltopo.btrx.BtrxDeviceClue
import org.ncssar.rid2caltopo.data.CtDroneSpec
import org.ncssar.rid2caltopo.data.DesignatorState
import org.ncssar.rid2caltopo.app.MediaMTXService
import org.ncssar.rid2caltopo.ui.ComplianceAlertCandidate
import org.ncssar.rid2caltopo.ui.ComplianceAlertCenter
import org.ncssar.rid2caltopo.video.anomaly.AnomalyAlgorithm
import org.ncssar.rid2caltopo.video.anomaly.AnomalyConfig
import org.ncssar.rid2caltopo.video.anomaly.AnomalyPrefs
import org.ncssar.rid2caltopo.video.anomaly.AnomalyDetectorMode
import org.ncssar.rid2caltopo.video.anomaly.AnomalyStrideMode
import org.ncssar.rid2caltopo.video.anomaly.AppearanceAnomalyMode
import org.ncssar.rid2caltopo.video.anomaly.AppearanceAnomalySelection
import org.ncssar.rid2caltopo.video.anomaly.MotionRegistrationMode
import org.ncssar.rid2caltopo.video.anomaly.MovementEstimatorMode
import org.ncssar.rid2caltopo.video.anomaly.PersonRelevanceMode
import org.ncssar.rid2caltopo.video.anomaly.TargetColorFamily
import org.ncssar.rid2caltopo.video.ffmpeg.FfmpegProbeService
import org.ncssar.rid2caltopo.video.ffmpeg.DjiCameraOrientation
import org.ncssar.rid2caltopo.video.ffmpeg.StreamCameraTelemetryRegistry
import org.ncssar.rid2caltopo.video.ffmpeg.StreamCameraTelemetrySample
import org.ncssar.rid2caltopo.video.ffmpeg.shouldBlockRidClueFallback
import org.ncssar.rid2caltopo.video.ffmpeg.StreamRuntimeSnapshot
import org.ncssar.rid2caltopo.video.ffmpeg.StreamTelemetrySnapshot
import org.ncssar.rid2caltopo.video.CoordinateDisplayFormat
import org.ncssar.rid2caltopo.video.MapArtifactRenderCache
import org.ncssar.rid2caltopo.video.CoordinateFormatter
import org.ncssar.rid2caltopo.video.STREAM_COORDINATE_DISPLAY_FORMAT_KEY
import org.ncssar.rid2caltopo.video.restoredCoordinateDisplayFormat
import org.ncssar.rid2caltopo.video.PlaybackIndicatorState
import org.ncssar.rid2caltopo.video.LocalPlaybackAnnotationType
import org.ncssar.rid2caltopo.video.LocalPlaybackAnnotationVerdict
import org.ncssar.rid2caltopo.video.LocalPlaybackFrameReview
import org.ncssar.rid2caltopo.video.LocalPlaybackPointAnnotation
import org.ncssar.rid2caltopo.video.LocalPlaybackReviewKind
import org.ncssar.rid2caltopo.video.LocalPlaybackReviewFile
import org.ncssar.rid2caltopo.video.LocalPlaybackScenario
import org.ncssar.rid2caltopo.video.PendingLocalPlaybackReviewExport
import org.ncssar.rid2caltopo.video.StreamInfo
import org.ncssar.rid2caltopo.video.StreamTelemetryBindingStatus
import org.ncssar.rid2caltopo.video.StreamTelemetryState
import org.ncssar.rid2caltopo.video.StreamTelemetryPairingWarning
import org.ncssar.rid2caltopo.video.StreamTelemetryPairingControlDecision
import org.ncssar.rid2caltopo.video.StreamAdmissionGuardResult
import org.ncssar.rid2caltopo.video.StreamAdmissionState
import org.ncssar.rid2caltopo.video.StreamRegistry
import org.ncssar.rid2caltopo.video.mapcache.MapCacheSettings
import org.ncssar.rid2caltopo.video.StreamState
import org.ncssar.rid2caltopo.video.automaticStreamTelemetryPairingTarget
import org.ncssar.rid2caltopo.video.bindStreamToRemoteId
import org.ncssar.rid2caltopo.video.buildLocalPlaybackFrameAnnotationSummary
import org.ncssar.rid2caltopo.video.clearStreamTelemetryBinding
import org.ncssar.rid2caltopo.video.closestStreamTelemetryRemoteId
import org.ncssar.rid2caltopo.video.configuredStreamTelemetryBindingMaps
import org.ncssar.rid2caltopo.video.localPlaybackReviewFromJson
import org.ncssar.rid2caltopo.video.resolveStreamTelemetryBinding
import org.ncssar.rid2caltopo.video.streamTelemetryPairingControlAction
import org.ncssar.rid2caltopo.video.streamTelemetryPairingWarning
import org.ncssar.rid2caltopo.video.toJson
import org.ncssar.rid2caltopo.video.mapcache.DemElevationService
import org.ncssar.rid2caltopo.video.mapcache.DemElevationSample

data class PendingClue(
    val droneSpec: CtDroneSpec,
    val designator: String,
    val droneLat: Double,
    val droneLng: Double,
    val droneAlt: Double,
    val lat: Double,
    val lng: Double,
    val alt: Double,
    val headingDeg: Double?,
    val headingSourceLabel: String?,
    val aglMeters: Double?,
    val atoMeters: Double?,
    val projectionHeightMeters: Double? = null,
    val projectionHeightSourceLabel: String? = null,
    val terrainReferenceLatitude: Double? = null,
    val terrainReferenceLongitude: Double? = null,
    val seiRelativeUpMeters: Double? = null,
    val demAltitudeReference: ClueDemAltitudeReference? = null,
    val gimbalAngleDeg: Double,
    val gimbalAngleConfirmed: Boolean = true,
    val timestamp: Long,
    val bitmap: Bitmap?,
    val showCrosshairCoordinates: Boolean = false,
    val preview: Bitmap?,
    val title: String,
    val description: String,
    val streamTelemetrySummary: String? = null,
    val aircraftPositionSourceLabel: String = "RID",
    val aglSourceLabel: String? = null,
    val terrainProjectionApplied: Boolean = false,
    val demSource: String? = null,
    val demResolutionMeters: Double? = null,
    val demSampleStale: Boolean = false,
    /** Last DEM ground elevation known for this capture; retained across interim flat recomputes. */
    val knownDemGroundMeters: Double? = null,
    /** Waypoint nearest in time to the frame capture (drone clock); re-bound while the form is open, fixed at Submit. */
    val binding: org.ncssar.rid2caltopo.data.ClueBinding? = null,
    /** The "Current flight ignored" panel is showing over the clue form. */
    val ignoredFlightPrompt: Boolean = false,
    /** The operator answered No: the flight stays ignored and Submit keeps the clue local only. */
    val ignoredFlightKept: Boolean = false,
)

internal data class ClueProjectionHeightSelection(
    val meters: Double,
    val sourceLabel: String,
)

internal fun clueProjectionIssue(heightMeters: Double?, headingDeg: Double?, gimbalAngleDeg: Double): String? {
    if (heightMeters == null || !heightMeters.isFinite() || heightMeters <= 0.0) {
        return "Clue projection needs fresh AGL or a valid relative altitude."
    }
    if (!gimbalAngleDeg.isFinite() || gimbalAngleDeg < -90.0 || gimbalAngleDeg >= -0.1) {
        return "Point the camera below the horizon to locate a ground clue."
    }
    if (gimbalAngleDeg > -89.9 && headingDeg?.isFinite() != true) {
        return "Camera heading unavailable. Set the camera heading to locate a tilted-camera clue."
    }
    return null
}

internal val PendingClue.projectionIssue: String?
    get() = clueProjectionIssue(projectionHeightMeters, headingDeg, gimbalAngleDeg)

internal fun selectClueProjectionHeight(
    freshAglMeters: Double?,
    atoMeters: Double?,
    validatedDjiRelativeUpMeters: Double? = null,
): ClueProjectionHeightSelection? {
    fun validHeight(value: Double?): Double? = value?.takeIf {
        it.isFinite() && it > 0.0 && it <= 10_000.0
    }
    validHeight(validatedDjiRelativeUpMeters)?.let {
        return ClueProjectionHeightSelection(it, "DJI SEI relative altitude")
    }
    validHeight(freshAglMeters)?.let {
        return ClueProjectionHeightSelection(it, "fresh AGL")
    }
    validHeight(atoMeters)?.let {
        return ClueProjectionHeightSelection(it, "ATO flat-ground fallback")
    }
    return null
}

internal data class CenterpointElevationSample(
    val latitude: Double,
    val longitude: Double,
    val elevationFeet: Int,
    val demResolutionMeters: Int?,
    val assumedNadir: Boolean = false,
    val pointAolFeet: Int? = null,
)

private data class CenterpointElevationInputKey(
    val latitudeE5: Long,
    val longitudeE5: Long,
    val altitudeHalfMeters: Long,
    val aglHalfMeters: Long,
    val bearingFifths: Long,
    val tiltFifths: Long,
)

data class LocalMapMarker(
    val id: String,
    val lat: Double,
    val lng: Double,
    val alt: Double,
    val title: String,
    val description: String,
    val createdAtMs: Long,
    val sourceDesignator: String,
    val uploadState: String = "legacy",
    val lastUploadError: String = "",
    val uploadAttempts: Int = 0,
)

/** Row for the tappable "N clue(s) pending" sheet. */
data class PendingClueUploadRow(
    val id: String,
    val title: String,
    val designator: String,
    val createdAtMs: Long,
    val uploadAttempts: Int,
    val lastErrorPlain: String,
    val mapName: String = "",
    val mapId: String = "",
    val credentialProfile: String = "",
    val photoMissing: Boolean = false,
)

data class ClueSnapshotRef(
    val title: String,
    val thumbnail: Bitmap?,
    val fullImage: Bitmap?,
    val fullImagePath: String? = null,
)

private fun AndroidClueRecord.toLocalMapMarker(): LocalMapMarker = LocalMapMarker(
    id = id,
    lat = lat,
    lng = lng,
    alt = alt,
    title = title,
    description = description,
    createdAtMs = createdAtMs,
    sourceDesignator = sourceDesignator,
    uploadState = uploadState,
    lastUploadError = lastUploadError,
    uploadAttempts = uploadAttempts,
)

private fun AndroidClueRecord.toPendingClueUploadRow(
    connectedMapName: String = "",
    credentialProfile: String = "",
): PendingClueUploadRow {
    val mapId = mapKey.removePrefix("map:")
    val ownTitle = destinationMapTitle.trim()
    // Prefer the clue's own stored destination title; never stamp every row with the connected map.
    val rowMapName = when {
        ownTitle.isNotEmpty() -> ownTitle
        mapId.isNotEmpty() && mapId == connectedMapName -> connectedMapName
        mapId.isNotEmpty() -> mapId
        else -> connectedMapName
    }
    return PendingClueUploadRow(
        id = id,
        title = title.ifBlank { "Untitled clue" },
        designator = sourceDesignator,
        createdAtMs = createdAtMs,
        uploadAttempts = uploadAttempts,
        lastErrorPlain = org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.plainUploadError(lastUploadError),
        mapName = rowMapName.ifBlank { mapId },
        mapId = mapId,
        credentialProfile = credentialProfile.ifBlank {
            if (destinationTeamId.startsWith("personal:")) "Personal" else "Team"
        },
        photoMissing = org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.isPhotoMissing(lastUploadError),
    )
}

fun removeLocalMapMarkerById(markers: MutableList<LocalMapMarker>, markerId: String): Boolean {
    val index = markers.indexOfFirst { it.id == markerId }
    if (index < 0) return false
    markers.removeAt(index)
    return true
}

fun localMapMarkerForArtifact(
    markers: List<LocalMapMarker>,
    artifactTitle: String,
    artifactLat: Double,
    artifactLng: Double,
    maxDistanceMeters: Double = 10.0,
): LocalMapMarker? {
    val normalizedTitle = artifactTitle.trim()
    if (normalizedTitle.isEmpty() || !artifactLat.isFinite() || !artifactLng.isFinite()) return null
    return markers
        .asSequence()
        .filter { it.title.trim().equals(normalizedTitle, ignoreCase = true) }
        .map { marker ->
            val meanLatitudeRadians = Math.toRadians((marker.lat + artifactLat) / 2.0)
            val northMeters = (marker.lat - artifactLat) * 111_320.0
            val eastMeters = (marker.lng - artifactLng) * 111_320.0 * cos(meanLatitudeRadians)
            marker to sqrt(northMeters * northMeters + eastMeters * eastMeters)
        }
        .filter { (_, distanceMeters) -> distanceMeters <= maxDistanceMeters }
        .minByOrNull { (_, distanceMeters) -> distanceMeters }
        ?.first
}

fun registerClueSnapshotByTitle(
    snapshots: MutableMap<String, ClueSnapshotRef>,
    title: String,
    thumbnail: Bitmap?,
    fullImage: Bitmap?,
    fullImagePath: String? = null,
): ClueSnapshotRef? {
    val key = title.trim()
    if (key.isBlank()) return null
    val snapshot = ClueSnapshotRef(
        title = key,
        thumbnail = thumbnail,
        fullImage = fullImage,
        fullImagePath = fullImagePath,
    )
    snapshots[key] = snapshot
    return snapshot
}

fun clueSnapshotForTitle(
    snapshots: Map<String, ClueSnapshotRef>,
    title: String
): ClueSnapshotRef? = snapshots[title.trim()]

data class MapViewportState(
    val latitude: Double,
    val longitude: Double,
    val zoom: Double,
    val widthPx: Int? = null,
    val heightPx: Int? = null,
    val bounds: MapViewportBounds? = null
)

private fun isUsablePersistedMapViewportState(latitude: Double, longitude: Double, zoom: Double): Boolean {
    if (!latitude.isFinite() || !longitude.isFinite() || !zoom.isFinite()) return false
    if (latitude !in -85.0..85.0 || longitude !in -180.0..180.0) return false
    return !(abs(latitude) < 0.000001 && abs(longitude) < 0.000001)
}

enum class StreamsLayoutMode {
    Both,
    Streams,
    Map
}

data class StreamPipUiState(
    val enabled: Boolean,
    val insetFraction: Float,
    val editorMode: Boolean = false
) {
    fun withEnabled(nextEnabled: Boolean): StreamPipUiState =
        copy(enabled = nextEnabled, editorMode = if (nextEnabled) editorMode else false)

    fun withEditorLongPress(): StreamPipUiState =
        copy(editorMode = enabled && !editorMode)

    companion object {
        fun fromPersisted(enabled: Boolean, insetFraction: Float): StreamPipUiState =
            StreamPipUiState(
                enabled = enabled,
                insetFraction = clampStreamPipInsetFraction(insetFraction),
                editorMode = false
            )
    }
}

internal const val STREAM_PIP_MIN_INSET_FRACTION = 0.22f
internal const val STREAM_PIP_DEFAULT_INSET_FRACTION = 0.33f
internal const val STREAM_PIP_MAX_INSET_FRACTION = 0.55f

internal fun clampStreamPipInsetFraction(value: Float): Float {
    if (!value.isFinite()) return STREAM_PIP_DEFAULT_INSET_FRACTION
    return value.coerceIn(STREAM_PIP_MIN_INSET_FRACTION, STREAM_PIP_MAX_INSET_FRACTION)
}

data class ProximityMapFocusTarget(
    val requestId: Long,
    val firstLat: Double,
    val firstLng: Double,
    val secondLat: Double,
    val secondLng: Double
)

private const val COMPLIANCE_ALERT_AGL_LIMIT_FT = 200.0
private const val LOCAL_PLAYBACK_STAGE_BUFFER_BYTES = 1024 * 1024

data class OverLimitDroneUiState(
    val remoteId: String,
    val mappedId: String,
    val aglFt: Double,
    val thresholdFt: Double,
    val muted: Boolean,
    val staleDem: Boolean,
    val usingDemAgl: Boolean,
    val atoFt: Double?,
    val telemetryTimestampMs: Long = 0L,
)

private data class ProcessLoadSnapshot(
    val observedAtMs: Long,
    val sampleWindowMs: Long,
    val processCpuFraction: Double,
    val mainThreadCpuFraction: Double,
    val javaHeapUsedMb: Long,
    val javaHeapMaxMb: Long,
    val nativeHeapUsedMb: Long,
    val mediaMtxPid: Int,
    val mediaMtxCpuFraction: Double,
    val liveStreamCount: Int,
    val ffmpegStreamCount: Int,
    val anomalyEnabledCount: Int,
    val thermalStatusLabel: String,
    val anomalyHeadroomLabel: String,
)

private data class RealtimeStatus(
    val factor: Double,
    val descriptor: String,
)

private fun realtimeStatus(factor: Double?): RealtimeStatus? {
    val value = factor?.takeIf { it.isFinite() && it > 0.0 } ?: return null
    val descriptor = when {
        value > 1.02 -> "faster than realtime"
        value < 0.98 -> "slower than realtime"
        else -> "equal to realtime"
    }
    return RealtimeStatus(factor = value, descriptor = descriptor)
}

internal fun chooseResyncSnapshot(
    lastSyncedStreams: Map<String, StreamInfo>,
    latestFlowValue: Map<String, StreamInfo>,
): Map<String, StreamInfo> {
    return if (lastSyncedStreams.isNotEmpty() && latestFlowValue.isEmpty()) {
        lastSyncedStreams
    } else {
        latestFlowValue
    }
}

internal fun focusAfterStreamSync(
    currentFocus: String?,
    liveDesignators: Set<String>,
    newlyVisibleLiveDesignators: Set<String>,
): String? {
    if (currentFocus == null) return null
    if (currentFocus !in liveDesignators) return null
    if (newlyVisibleLiveDesignators.isNotEmpty()) return null
    return currentFocus
}

internal data class CapturedVideoPlaybackPlan(
    val designator: String,
    val localPlaybackDesignatorsToClose: Set<String>,
)

internal fun capturedVideoPlaybackPlan(
    normalizedName: String,
    activeStreams: Map<String, StreamInfo>,
    localPlaybackEntries: Map<String, StreamInfo>,
): CapturedVideoPlaybackPlan {
    val localPlaybackDesignatorsToClose = localPlaybackEntries.keys.toSet()
    val activeNames = activeStreams.keys
    var designator = normalizedName
    var suffix = 2
    while (designator in activeNames) {
        designator = "$normalizedName ($suffix)"
        suffix += 1
    }
    return CapturedVideoPlaybackPlan(
        designator = designator,
        localPlaybackDesignatorsToClose = localPlaybackDesignatorsToClose,
    )
}

private const val DEFAULT_CLUE_GIMBAL_ANGLE_DEG = -90.0
/** Operator-entered / SEI gimbal pitch allowed range (matches capture clamp). */
internal const val CLUE_GIMBAL_PITCH_MIN_DEG = -90.0
internal const val CLUE_GIMBAL_PITCH_MAX_DEG = 90.0
/** Shown when a second snapshot is requested while a clue form is open (same wording as Apple). */
private const val METERS_TO_FEET = 3.28084
private const val RID_INVALID_ALTITUDE_METERS = -1000.0

internal fun clampClueGimbalPitchDeg(value: Double): Double =
    value.coerceIn(CLUE_GIMBAL_PITCH_MIN_DEG, CLUE_GIMBAL_PITCH_MAX_DEG)

internal data class ClueProjection(
    val lat: Double,
    val lng: Double,
    val alt: Double,
    val terrainProjectionApplied: Boolean = false,
    val demSource: String? = null,
    val demResolutionMeters: Double? = null,
    val demSampleStale: Boolean = false,
    /** Set when returning a flat-surface estimate; null when terrain was applied. */
    val flatFallbackReason: String? = null,
)

internal fun buildClueDescriptionTemplate(
    timestampMs: Long,
    zoneId: ZoneId = ZoneId.systemDefault(),
    pilot: String = "",
): String {
    val localTime = org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.formatClueMarkerTime(timestampMs, zoneId)
    return "time: $localTime\nfound by: ${pilot.trim()}\nreported to IC: yes|no\n"
}

internal fun buildClueCaptureSummary(
    clue: PendingClue,
    coordinateDisplayFormat: CoordinateDisplayFormat,
): String {
    val lines = mutableListOf<String>()
    lines += "Projected clue location:"
    val primaryPosition = CoordinateFormatter.format(
        clue.lat,
        clue.lng,
        coordinateDisplayFormat,
    ).removePrefix("loc:")
    lines += String.format(
        Locale.US,
        "  Position (%s): %s alt %s",
        coordinateDisplayFormat.label,
        primaryPosition,
        Units.current.length(clue.alt),
    )
    if (coordinateDisplayFormat != CoordinateDisplayFormat.DECIMAL) {
        lines += String.format(Locale.US, "  Decimal: %.6f, %.6f", clue.lat, clue.lng)
    }
    lines += formatClueHeading(clue.headingDeg)?.let {
        "  Camera Azimuth: $it\u00b0"
    } ?: "  Camera Azimuth: N/A"
    lines += "  Heading source: ${clue.headingSourceLabel ?: "N/A"}"
    lines += String.format(Locale.US, "  Gimbal angle at capture: %.1f\u00b0", clue.gimbalAngleDeg)
    lines += clue.aglMeters?.let {
        "  AGL: ${Units.current.length(it)}"
    } ?: "  AGL: N/A"
    clue.aglSourceLabel?.let { lines += "  AGL source: $it" }
    clue.projectionHeightMeters?.let {
        lines += String.format(
            Locale.US,
            "  Projection height: %s (%s)",
            Units.current.length(it),
            clue.projectionHeightSourceLabel ?: "unspecified",
        )
    }
    lines += "  Aircraft position source: ${clue.aircraftPositionSourceLabel}"
    lines += formatClueDemSummary(
        terrainProjectionApplied = clue.terrainProjectionApplied,
        demSource = clue.demSource,
        demResolutionMeters = clue.demResolutionMeters,
        demSampleStale = clue.demSampleStale,
    )
    lines += clue.atoMeters?.let {
        "  ATO: ${Units.current.length(it)}"
    } ?: "  ATO: N/A"
    lines += "  Distance to clue: ${Units.current.length(clueDistanceMeters(clue))}"
    return lines.joinToString("\n")
}

internal fun formatClueDemSummary(
    terrainProjectionApplied: Boolean,
    demSource: String?,
    demResolutionMeters: Double?,
    demSampleStale: Boolean,
): String {
    if (!terrainProjectionApplied) return "  DEM used: none (flat-ground estimate)"
    val sourceLabel = when {
        demSource?.startsWith("usgs-geotiff-local-") == true -> "local USGS GeoTIFF"
        demSource == "usgs-epqs" -> "USGS elevation service"
        demSource.isNullOrBlank() -> "USGS elevation data"
        else -> demSource
    }
    val resolutionLabel = demResolutionMeters
        ?.takeIf { it.isFinite() && it > 0.0 }
        ?.let { " (${Units.current.length(it)} grid)" }
        ?: " (resolution not reported)"
    val staleLabel = if (demSampleStale) ", cached" else ""
    return "  DEM used: $sourceLabel$resolutionLabel$staleLabel"
}

private fun clueDistanceMeters(clue: PendingClue): Double {
    val latitude1 = Math.toRadians(clue.droneLat)
    val latitude2 = Math.toRadians(clue.lat)
    val latitudeDelta = latitude2 - latitude1
    val longitudeDelta = Math.toRadians(clue.lng - clue.droneLng)
    val haversine = sin(latitudeDelta / 2).let { it * it } +
        cos(latitude1) * cos(latitude2) *
        sin(longitudeDelta / 2).let { it * it }
    val angularDistance = 2 * atan2(sqrt(haversine), sqrt(maxOf(0.0, 1 - haversine)))
    return 6_371_000.0 * angularDistance
}

internal data class HeadingSelection(
    val headingDeg: Double?,
    val sourceLabel: String?,
)

internal fun normalizeClueHeading(value: Double?): Double? {
    val finite = value?.takeIf { it.isFinite() } ?: return null
    return ((finite % 360.0) + 360.0) % 360.0
}

internal fun formatClueHeading(value: Double?): String? {
    val normalized = normalizeClueHeading(value) ?: return null
    val roundedTenths = kotlin.math.round(normalized * 10.0).toInt() % 3_600
    return String.format(Locale.US, "%.1f", roundedTenths / 10.0)
}

internal fun videoMslAglMeters(mslAltitudeMeters: Double?, groundElevationMeters: Double?): Double? {
    val msl = mslAltitudeMeters?.takeIf { it.isFinite() } ?: return null
    val ground = groundElevationMeters?.takeIf { it.isFinite() } ?: return null
    return (msl - ground).takeIf { it.isFinite() && it in 0.0..10_000.0 }
}

internal fun selectClueHeading(
    djiCameraAzimuthDeg: Double? = null,
    djiVideoCourseDeg: Double?,
    telemetry: StreamTelemetrySnapshot?,
    derivedHeadingDeg: Double?,
    ridTrackDeg: Double?,
): HeadingSelection {
    val djiCameraAzimuth = normalizeClueHeading(djiCameraAzimuthDeg)
    if (djiCameraAzimuth != null) {
        return HeadingSelection(djiCameraAzimuth, "DJI camera azimuth")
    }

    val djiVideoCourse = normalizeClueHeading(djiVideoCourseDeg)
    if (djiVideoCourse != null) {
        return HeadingSelection(djiVideoCourse, "DJI video-derived course")
    }

    val derivedHeading = normalizeClueHeading(derivedHeadingDeg)
    if (derivedHeading != null) {
        return HeadingSelection(derivedHeading, "Derived drone heading")
    }

    val cameraYaw = normalizeClueHeading(
        telemetry?.takeUnless { it.sourceTag == "dji-sei-245" }?.cameraYawDeg
    )
    if (cameraYaw != null) return HeadingSelection(cameraYaw, "Camera yaw")

    val streamHeading = normalizeClueHeading(telemetry?.headingDeg)
    if (streamHeading != null) return HeadingSelection(streamHeading, "Stream heading")

    val ridTrack = normalizeClueHeading(ridTrackDeg)
    if (ridTrack != null) return HeadingSelection(ridTrack, "RID aircraft track")

    return HeadingSelection(null, null)
}

internal fun projectClueLocation(
    droneLat: Double,
    droneLng: Double,
    droneAlt: Double,
    headingDeg: Double?,
    aglMeters: Double?,
    gimbalAngleDeg: Double,
    knownGroundElevationMeters: Double? = null,
): ClueProjection {
    val validHeading = headingDeg?.takeIf { it.isFinite() }
    val validAgl = aglMeters?.takeIf { it.isFinite() && it >= 0.0 }
    val demGround = knownGroundElevationMeters?.takeIf { it.isFinite() }
    val projectedAlt = demGround
        ?: if (droneAlt.isFinite() && droneAlt > RID_INVALID_ALTITUDE_METERS && validAgl != null) {
            droneAlt - validAgl
        } else {
            droneAlt
        }
    if (validHeading == null || validAgl == null) {
        return ClueProjection(droneLat, droneLng, projectedAlt)
    }

    val clampedAngle = gimbalAngleDeg
        .takeIf { it.isFinite() }
        ?.coerceIn(-90.0, 90.0)
        ?: DEFAULT_CLUE_GIMBAL_ANGLE_DEG
    if (clampedAngle >= -0.1) {
        return ClueProjection(droneLat, droneLng, projectedAlt)
    }
    val tiltFromHorizonDeg = abs(clampedAngle).coerceIn(0.1, 90.0)
    val horizontalDistanceM = if (tiltFromHorizonDeg >= 89.9) {
        0.0
    } else {
        validAgl / tan(Math.toRadians(tiltFromHorizonDeg))
    }
    if (!horizontalDistanceM.isFinite() || horizontalDistanceM <= 0.0) {
        return ClueProjection(droneLat, droneLng, projectedAlt)
    }

    val destination = destinationPoint(
        startLat = droneLat,
        startLng = droneLng,
        bearingDeg = validHeading,
        distanceM = horizontalDistanceM,
    )
    return ClueProjection(destination.first, destination.second, projectedAlt)
}

internal suspend fun projectClueLocationWithDem(
    demElevationService: DemElevationService,
    droneLat: Double,
    droneLng: Double,
    droneAlt: Double,
    headingDeg: Double?,
    aglMeters: Double?,
    gimbalAngleDeg: Double,
    terrainReferenceLatitude: Double? = null,
    terrainReferenceLongitude: Double? = null,
    seiRelativeUpMeters: Double? = null,
): ClueProjection {
    return projectClueLocationWithDemSamples(
        droneLat = droneLat,
        droneLng = droneLng,
        droneAlt = droneAlt,
        headingDeg = headingDeg,
        aglMeters = aglMeters,
        gimbalAngleDeg = gimbalAngleDeg,
        terrainReferenceLatitude = terrainReferenceLatitude,
        terrainReferenceLongitude = terrainReferenceLongitude,
        seiRelativeUpMeters = seiRelativeUpMeters,
        sampleElevationMeters = { lat, lng ->
            demElevationService.sampleElevationMeters(lat, lng)
        },
    )
}

internal suspend fun projectClueLocationWithDemSamples(
    droneLat: Double,
    droneLng: Double,
    droneAlt: Double,
    headingDeg: Double?,
    aglMeters: Double?,
    gimbalAngleDeg: Double,
    terrainReferenceLatitude: Double? = null,
    terrainReferenceLongitude: Double? = null,
    seiRelativeUpMeters: Double? = null,
    sampleElevationMeters: suspend (Double, Double) -> DemElevationSample?,
    /**
     * Local-raster-only sampler used once the aircraft sample is known to be a GeoTIFF.
     * Must not fall through to network EPQS; a null means end of local coverage.
     * Defaults to [sampleElevationMeters] for unit tests that inject a single fake DEM.
     */
    sampleLocalElevationMeters: suspend (Double, Double) -> DemElevationSample? = sampleElevationMeters,
    rayMarchTiming: ClueRayMarchTiming? = null,
): ClueProjection {
    val walkStartedNs = System.nanoTime()
    try {
        return projectClueLocationWithDemSamplesBody(
            droneLat = droneLat,
            droneLng = droneLng,
            droneAlt = droneAlt,
            headingDeg = headingDeg,
            aglMeters = aglMeters,
            gimbalAngleDeg = gimbalAngleDeg,
            terrainReferenceLatitude = terrainReferenceLatitude,
            terrainReferenceLongitude = terrainReferenceLongitude,
            seiRelativeUpMeters = seiRelativeUpMeters,
            sampleElevationMeters = sampleElevationMeters,
            sampleLocalElevationMeters = sampleLocalElevationMeters,
            rayMarchTiming = rayMarchTiming,
        )
    } finally {
        rayMarchTiming?.totalMs = (System.nanoTime() - walkStartedNs) / 1_000_000.0
    }
}

private suspend fun projectClueLocationWithDemSamplesBody(
    droneLat: Double,
    droneLng: Double,
    droneAlt: Double,
    headingDeg: Double?,
    aglMeters: Double?,
    gimbalAngleDeg: Double,
    terrainReferenceLatitude: Double?,
    terrainReferenceLongitude: Double?,
    seiRelativeUpMeters: Double?,
    sampleElevationMeters: suspend (Double, Double) -> DemElevationSample?,
    sampleLocalElevationMeters: suspend (Double, Double) -> DemElevationSample?,
    rayMarchTiming: ClueRayMarchTiming?,
): ClueProjection {
    suspend fun checkedSample(lat: Double, lng: Double): DemElevationSample? {
        currentCoroutineContext().ensureActive()
        val result = sampleElevationMeters(lat, lng)
        currentCoroutineContext().ensureActive()
        return result
    }

    suspend fun checkedLocalSample(lat: Double, lng: Double): DemElevationSample? {
        currentCoroutineContext().ensureActive()
        val result = sampleLocalElevationMeters(lat, lng)
        currentCoroutineContext().ensureActive()
        return result
    }

    val referenceDemSample = if (
        terrainReferenceLatitude?.isFinite() == true && terrainReferenceLatitude in -90.0..90.0 &&
        terrainReferenceLongitude?.isFinite() == true && terrainReferenceLongitude in -180.0..180.0
    ) {
        checkedSample(terrainReferenceLatitude, terrainReferenceLongitude)
    } else null
    val anchoredRelativeUp = seiRelativeUpMeters?.takeIf { it.isFinite() && it > 0.0 }
    val referenceGround = referenceDemSample?.elevationMeters?.takeIf { it.isFinite() }
    // SEI relative-up only anchors when the home/reference DEM sample hits. A miss must not
    // abort ray-march: fall through with AGL/ATO so local S1M at the aircraft can still run.
    val useRelativeUpAnchor = anchoredRelativeUp != null && referenceGround != null
    val effectiveDroneAlt = if (useRelativeUpAnchor) {
        referenceGround!! + anchoredRelativeUp!!
    } else droneAlt
    val effectiveAgl = if (useRelativeUpAnchor) anchoredRelativeUp else aglMeters
    // A vertical sightline needs neither heading nor AGL: terrain directly below is the target.
    if (gimbalAngleDeg.isFinite() && gimbalAngleDeg <= -89.9 &&
        droneLat.isFinite() && droneLng.isFinite() && droneLat in -90.0..90.0 && droneLng in -180.0..180.0
    ) {
        val ground = checkedSample(droneLat, droneLng)
        if (ground != null && ground.elevationMeters.isFinite()) {
            return ClueProjection(
                lat = droneLat, lng = droneLng, alt = ground.elevationMeters,
                terrainProjectionApplied = true, demSource = ground.source,
                demResolutionMeters = ground.horizontalResolutionMeters, demSampleStale = ground.stale,
            )
        }
        return projectClueLocation(
            droneLat = droneLat, droneLng = droneLng, droneAlt = effectiveDroneAlt,
            headingDeg = headingDeg, aglMeters = effectiveAgl, gimbalAngleDeg = gimbalAngleDeg,
            knownGroundElevationMeters = referenceGround,
        ).copy(
            demSource = referenceDemSample?.source,
            demResolutionMeters = referenceDemSample?.horizontalResolutionMeters,
            demSampleStale = referenceDemSample?.stale == true,
            flatFallbackReason = "nadir DEM sample unavailable",
        )
    }
    val validHeading = headingDeg?.takeIf { it.isFinite() }
        ?: return projectClueLocation(
            droneLat = droneLat, droneLng = droneLng, droneAlt = effectiveDroneAlt,
            headingDeg = headingDeg, aglMeters = effectiveAgl, gimbalAngleDeg = gimbalAngleDeg,
            knownGroundElevationMeters = referenceGround,
        ).copy(
            demSource = referenceDemSample?.source,
            demResolutionMeters = referenceDemSample?.horizontalResolutionMeters,
            demSampleStale = referenceDemSample?.stale == true,
            flatFallbackReason = "heading unavailable",
        )
    val validAgl = effectiveAgl?.takeIf { it.isFinite() && it > 0.0 }
        ?: return projectClueLocation(
            droneLat = droneLat, droneLng = droneLng, droneAlt = effectiveDroneAlt,
            headingDeg = headingDeg, aglMeters = effectiveAgl, gimbalAngleDeg = gimbalAngleDeg,
            knownGroundElevationMeters = referenceGround,
        ).copy(
            demSource = referenceDemSample?.source,
            demResolutionMeters = referenceDemSample?.horizontalResolutionMeters,
            demSampleStale = referenceDemSample?.stale == true,
            flatFallbackReason = "AGL unavailable",
        )
    val clampedAngle = gimbalAngleDeg
        .takeIf { it.isFinite() }
        ?.coerceIn(-90.0, 90.0)
        ?: DEFAULT_CLUE_GIMBAL_ANGLE_DEG
    if (clampedAngle >= -0.1) {
        return projectClueLocation(
            droneLat = droneLat, droneLng = droneLng, droneAlt = effectiveDroneAlt,
            headingDeg = headingDeg, aglMeters = effectiveAgl, gimbalAngleDeg = gimbalAngleDeg,
            knownGroundElevationMeters = referenceGround,
        ).copy(
            demSource = referenceDemSample?.source,
            demResolutionMeters = referenceDemSample?.horizontalResolutionMeters,
            demSampleStale = referenceDemSample?.stale == true,
            flatFallbackReason = "gimbal at or above horizon",
        )
    }
    val tiltFromHorizonDeg = abs(clampedAngle).coerceIn(0.1, 90.0)
    if (tiltFromHorizonDeg >= 89.9) {
        return projectClueLocation(
            droneLat = droneLat, droneLng = droneLng, droneAlt = effectiveDroneAlt,
            headingDeg = headingDeg, aglMeters = effectiveAgl, gimbalAngleDeg = gimbalAngleDeg,
            knownGroundElevationMeters = referenceGround,
        ).copy(
            demSource = referenceDemSample?.source,
            demResolutionMeters = referenceDemSample?.horizontalResolutionMeters,
            demSampleStale = referenceDemSample?.stale == true,
            flatFallbackReason = "gimbal treated as nadir without DEM",
        )
    }

    val slopeDown = tan(Math.toRadians(tiltFromHorizonDeg))
    if (!slopeDown.isFinite() || slopeDown <= 0.0) {
        return projectClueLocation(
            droneLat = droneLat, droneLng = droneLng, droneAlt = effectiveDroneAlt,
            headingDeg = headingDeg, aglMeters = effectiveAgl, gimbalAngleDeg = gimbalAngleDeg,
            knownGroundElevationMeters = referenceGround,
        ).copy(
            demSource = referenceDemSample?.source,
            demResolutionMeters = referenceDemSample?.horizontalResolutionMeters,
            demSampleStale = referenceDemSample?.stale == true,
            flatFallbackReason = "invalid sightline slope",
        )
    }

    val flatDistanceM = validAgl / slopeDown
    if (!flatDistanceM.isFinite() || flatDistanceM <= 0.0) {
        return projectClueLocation(
            droneLat = droneLat, droneLng = droneLng, droneAlt = effectiveDroneAlt,
            headingDeg = headingDeg, aglMeters = effectiveAgl, gimbalAngleDeg = gimbalAngleDeg,
            knownGroundElevationMeters = referenceGround,
        ).copy(
            demSource = referenceDemSample?.source,
            demResolutionMeters = referenceDemSample?.horizontalResolutionMeters,
            demSampleStale = referenceDemSample?.stale == true,
            flatFallbackReason = "non-positive flat distance",
        )
    }

    // Only reuse the home/reference sample when the SEI altitude anchor is active.
    val droneDemSample = if (useRelativeUpAnchor) referenceDemSample else checkedSample(droneLat, droneLng)
    val droneDemRaw = (if (useRelativeUpAnchor) referenceGround else null)
        ?: droneDemSample?.elevationMeters?.takeIf { it.isFinite() }
    // ATO/AGL flat ground anchors foot-vs-metre DEM scale detection; do not feed raw DEM
    // elevations here or a feet-encoded GeoTIFF looks like metres and the ray walk breaks.
    val atoFlatGroundM = (if (useRelativeUpAnchor) referenceGround else null) ?: (effectiveDroneAlt - validAgl)
    val demScaleToMeters = if (useRelativeUpAnchor) 1.0 else inferDemScaleToMeters(
        droneAltMeters = effectiveDroneAlt,
        knownGroundMeters = atoFlatGroundM,
        droneDemRaw = droneDemRaw,
    )
    val knownDemGroundM = (if (useRelativeUpAnchor) referenceGround else null)
        ?: droneDemRaw?.let { it * demScaleToMeters }
    val flatGroundM = knownDemGroundM ?: atoFlatGroundM

    fun flatWithKnownGround(reason: String): ClueProjection {
        val base = projectClueLocation(
            droneLat = droneLat,
            droneLng = droneLng,
            droneAlt = effectiveDroneAlt,
            headingDeg = headingDeg,
            aglMeters = effectiveAgl,
            gimbalAngleDeg = gimbalAngleDeg,
            knownGroundElevationMeters = knownDemGroundM,
        )
        return base.copy(
            demSource = droneDemSample?.source,
            demResolutionMeters = droneDemSample?.horizontalResolutionMeters,
            demSampleStale = droneDemSample?.stale == true,
            flatFallbackReason = reason,
        )
    }

    if (droneDemSample == null && knownDemGroundM == null) {
        return flatWithKnownGround("DEM sample unavailable at aircraft")
    }

    // DEM under the aircraft + AGL puts the ray in the DEM vertical datum by construction.
    // Telemetry/RID altitudes may be ellipsoidal or takeoff-relative (geoid offset ~tens of m).
    val demUnderDroneM = knownDemGroundM
    val startAltitudeM: Double
    val startDatum: String
    if (demUnderDroneM != null) {
        startAltitudeM = demUnderDroneM + validAgl
        startDatum = "dem+agl"
    } else if (useRelativeUpAnchor) {
        startAltitudeM = referenceGround!! + anchoredRelativeUp!!
        startDatum = "sei-dem+relative-up"
    } else {
        startAltitudeM = effectiveDroneAlt
        startDatum = "telemetry-altitude"
    }
    rayMarchTiming?.startAltM = startAltitudeM
    rayMarchTiming?.demUnderDroneM = demUnderDroneM ?: Double.NaN
    rayMarchTiming?.aglM = validAgl
    rayMarchTiming?.startDatum = startDatum
    if (demUnderDroneM != null && startAltitudeM - demUnderDroneM < 1.0) {
        return flatWithKnownGround("implausible-terrain-hit")
    }

    // Fine steps near the aircraft, then grow to a coarse step. Cap range from the
    // flat-ground estimate so shallow sightlines still reach distant rising terrain.
    val usingLocalDem = droneDemSample?.source?.startsWith("usgs-geotiff-local-") == true
    val absoluteCapM = if (usingLocalDem) 5_000.0 else 2_500.0
    val minimumSearchM = if (usingLocalDem) 1_500.0 else 800.0
    val maxDistanceM = minOf(absoluteCapM, maxOf(flatDistanceM * 12.0, minimumSearchM))
    val coarseStepM = if (usingLocalDem) 200.0 else 100.0
    val fineStepM = maxOf(2.0, validAgl / 4.0)
    val fineZoneM = maxOf(fineStepM * 4.0, validAgl * 4.0)
    rayMarchTiming?.maxRangeM = maxDistanceM
    rayMarchTiming?.coarseStepM = coarseStepM
    val stepStartedNs = System.nanoTime()

    var previousDistanceM = 0.0
    var previousGroundM = knownDemGroundM ?: flatGroundM
    var coverageEnded = false
    var currentStepM = fineStepM
    var distanceM = fineStepM
    var sampleIndex = 0

    while (distanceM <= maxDistanceM + 0.001) {
        val candidate = destinationPoint(
            startLat = droneLat,
            startLng = droneLng,
            bearingDeg = validHeading,
            distanceM = distanceM,
        )
        val sampledCandidate = if (usingLocalDem) {
            checkedLocalSample(candidate.first, candidate.second)
        } else {
            checkedSample(candidate.first, candidate.second)
        }
        rayMarchTiming?.sampleCount = (rayMarchTiming?.sampleCount ?: 0) + 1
        sampleIndex += 1
        if (usingLocalDem && sampledCandidate?.source?.startsWith("usgs-geotiff-local-") != true) {
            coverageEnded = true
            break
        }
        fun advanceStep() {
            if (distanceM < fineZoneM) {
                currentStepM = minOf(coarseStepM, maxOf(fineStepM, currentStepM * 1.5))
            } else {
                currentStepM = coarseStepM
            }
            distanceM += currentStepM
        }
        if (sampledCandidate == null) {
            advanceStep()
            continue
        }
        val candidateDemSample = sampledCandidate
        val candidateDemRaw = candidateDemSample.elevationMeters
        val sampledGroundM = normalizeDemGroundMeters(
            candidateDemRaw = candidateDemRaw,
            droneDemRaw = droneDemRaw,
            flatGroundM = flatGroundM,
            demScaleToMeters = demScaleToMeters,
        )
        if (sampledGroundM == null) {
            advanceStep()
            continue
        }
        val groundM = checkNotNull(sampledGroundM)
        val rayAltitudeM = startAltitudeM - (slopeDown * distanceM)
        if (rayAltitudeM <= groundM) {
            // First sample already underground: datum/start error, not a real near-field hit.
            if (sampleIndex <= 1 || previousDistanceM <= 0.001) {
                rayMarchTiming?.stepMs = (System.nanoTime() - stepStartedNs) / 1_000_000.0
                return flatWithKnownGround("implausible-terrain-hit")
            }
            var lowDistanceM = previousDistanceM
            var lowGroundM = previousGroundM
            var highDistanceM = distanceM
            var highPoint = candidate
            var highGroundM = groundM

            // Bisect between last-above and first-below.
            repeat(8) {
                val midDistanceM = (lowDistanceM + highDistanceM) / 2.0
                val midPoint = destinationPoint(
                    startLat = droneLat,
                    startLng = droneLng,
                    bearingDeg = validHeading,
                    distanceM = midDistanceM,
                )
                val midDemSample = if (usingLocalDem) {
                    checkedLocalSample(midPoint.first, midPoint.second)
                } else {
                    checkedSample(midPoint.first, midPoint.second)
                }
                rayMarchTiming?.sampleCount = (rayMarchTiming?.sampleCount ?: 0) + 1
                val midGroundM = normalizeDemGroundMeters(
                    candidateDemRaw = midDemSample?.elevationMeters,
                    droneDemRaw = droneDemRaw,
                    flatGroundM = flatGroundM,
                    demScaleToMeters = demScaleToMeters,
                ) ?: ((lowGroundM + highGroundM) / 2.0)
                val midRayAltitudeM = startAltitudeM - (slopeDown * midDistanceM)
                if (midRayAltitudeM <= midGroundM) {
                    highDistanceM = midDistanceM
                    highPoint = midPoint
                    highGroundM = midGroundM
                } else {
                    lowDistanceM = midDistanceM
                    lowGroundM = midGroundM
                }
            }

            rayMarchTiming?.stepMs = (System.nanoTime() - stepStartedNs) / 1_000_000.0
            if (highDistanceM < flatDistanceM * 0.3) {
                return flatWithKnownGround("implausible-terrain-hit")
            }
            rayMarchTiming?.hit = true
            return ClueProjection(
                lat = highPoint.first,
                lng = highPoint.second,
                alt = highGroundM,
                terrainProjectionApplied = true,
                demSource = candidateDemSample.source,
                demResolutionMeters = candidateDemSample.horizontalResolutionMeters,
                demSampleStale = candidateDemSample.stale,
            )
        }
        previousDistanceM = distanceM
        previousGroundM = groundM
        advanceStep()
    }

    rayMarchTiming?.stepMs = (System.nanoTime() - stepStartedNs) / 1_000_000.0
    return flatWithKnownGround(
        if (coverageEnded) "local DEM coverage ended before ray intersection"
        else "ray did not intersect DEM within search distance",
    )
}

internal fun inferDemScaleToMeters(
    droneAltMeters: Double,
    knownGroundMeters: Double,
    droneDemRaw: Double?,
): Double {
    val raw = droneDemRaw?.takeIf { it.isFinite() } ?: return 1.0
    val directGroundErrorM = abs(raw - knownGroundMeters)
    val feetGroundErrorM = abs((raw * 0.3048) - knownGroundMeters)
    val directAltitudeErrorM = abs(raw - droneAltMeters)
    val feetAltitudeErrorM = abs((raw * 0.3048) - droneAltMeters)

    return if (feetGroundErrorM + feetAltitudeErrorM < directGroundErrorM + directAltitudeErrorM) {
        0.3048
    } else {
        1.0
    }
}

internal fun normalizeDemGroundMeters(
    candidateDemRaw: Double?,
    droneDemRaw: Double?,
    flatGroundM: Double,
    demScaleToMeters: Double,
): Double? {
    val candidate = candidateDemRaw?.takeIf { it.isFinite() } ?: return null
    val droneRaw = droneDemRaw?.takeIf { it.isFinite() } ?: return candidate * demScaleToMeters
    return flatGroundM + ((candidate - droneRaw) * demScaleToMeters)
}

private fun destinationPoint(
    startLat: Double,
    startLng: Double,
    bearingDeg: Double,
    distanceM: Double,
): Pair<Double, Double> {
    val earthRadiusM = 6_371_000.0
    val angularDistance = distanceM / earthRadiusM
    val bearing = Math.toRadians(bearingDeg)
    val lat1 = Math.toRadians(startLat)
    val lon1 = Math.toRadians(startLng)

    val lat2 = asin(
        sin(lat1) * cos(angularDistance) +
            cos(lat1) * sin(angularDistance) * cos(bearing)
    )
    val lon2 = lon1 + atan2(
        sin(bearing) * sin(angularDistance) * cos(lat1),
        cos(angularDistance) - sin(lat1) * sin(lat2)
    )
    return Pair(Math.toDegrees(lat2), Math.toDegrees(lon2))
}

@Stable
class DroneSpecState(
    val source: CtDroneSpec
) {
    val remoteId = source.remoteId
    var flightStartMsec by mutableStateOf(source.startMsecTimestamp)
        private set
    var lastLat by mutableStateOf(source.lastLat)
        private set
    var lastLng by mutableStateOf(source.lastLng)
        private set
    var lastAlt by mutableStateOf(source.lastAlt)
        private set
    var lastTimestamp by mutableStateOf(source.durationInSecAsString)
        private set
    var mappedId by mutableStateOf(source.mappedId)
        private set
    var pilotCallsign by mutableStateOf(source.owner)
        private set

    fun updateFrom(spec: CtDroneSpec) {
        flightStartMsec = spec.startMsecTimestamp
        lastLat = spec.lastLat
        lastLng = spec.lastLng
        lastAlt = spec.lastAlt
        lastTimestamp = spec.durationInSecAsString
        mappedId = spec.mappedId
        pilotCallsign = spec.owner
    }
}

/** Display-ready values computed by [DroneAltitudeCoordinator] for use in labels and clues. */
data class DroneDisplayState(
    val positionStale: Boolean = false,
    val atoStatus: org.ncssar.rid2caltopo.video.surface.MeasurementStatus = org.ncssar.rid2caltopo.video.surface.MeasurementStatus.Available,
    val aglStatus: org.ncssar.rid2caltopo.video.surface.MeasurementStatus = org.ncssar.rid2caltopo.video.surface.MeasurementStatus.Available,
    val aol: org.ncssar.rid2caltopo.video.surface.AolState = org.ncssar.rid2caltopo.video.surface.AolState(),
    val headingDeg: Double?,
    val derivedHeadingDeg: Double? = null,
    val aglFt: Double?,
    /** True when the AGL value is DEM-sourced but the DEM data is stale or the drone has moved. */
    val aglStale: Boolean = false,
    /** True when aglFt is DEM-backed; false means we are falling back to ATO / flat-earth estimate. */
    val aglUsesDem: Boolean = false,
    val atoFt: Double?,
    val rangeFt: Double? = null,
    val telemetryTimestampMs: Long = 0L,
)

data class AutomaticStreamPairingRequest(
    val generation: Long,
    val streamDesignator: String,
    val remoteId: String,
)

internal fun streamTelemetryDisplayState(
    streamDesignator: String,
    pairedMappedId: String?,
    displayStateByDesignator: Map<String, DroneDisplayState>
): DroneDisplayState? {
    val pairedDisplay = pairedMappedId
        ?.takeIf { it.isNotBlank() }
        ?.let { displayStateByDesignator[it] }
    return pairedDisplay ?: displayStateByDesignator[streamDesignator]
}

internal fun streamTelemetrySummaryDesignatorLabel(
    streamDesignator: String,
    droneSpec: CtDroneSpec
): String = droneSpec.mappedId
    ?.takeIf { it.isNotBlank() }
    ?: streamDesignator

internal data class AnomalyPolicyUpdate(
    val designator: String,
    val thermalPaused: Boolean,
    val personRelevanceMode: PersonRelevanceMode,
    val config: org.ncssar.rid2caltopo.video.anomaly.NativeAnomalyConfig,
)

internal fun anomalyPolicyChanged(
    previous: AnomalyPolicyUpdate?,
    next: AnomalyPolicyUpdate,
): Boolean = previous != next

internal fun shouldKeepFfmpegRender(
    streamsUiActive: Boolean,
    normalRenderSelected: Boolean,
    managedVideoSourceRequired: Boolean,
): Boolean = managedVideoSourceRequired || (streamsUiActive && normalRenderSelected)

internal fun managedVideoRequiredSources(
    requestSources: Set<String>,
    previewSources: Set<String>,
): Set<String> = requestSources + previewSources

internal fun shouldEnsureManagedVideoRenderSession(
    managedVideoSourceRequired: Boolean,
    activeRenderSessionId: Long?,
): Boolean = managedVideoSourceRequired && activeRenderSessionId == null

class StreamsViewModel(
    application: Application
) : AndroidViewModel(application),
    CtDroneSpec.DroneSpecsChangedListener,
    CaltopoMap.MapStatusListener {

    fun confirmationMediaDiagnostics(): String = streams.value.values
        .filter { it.state == StreamState.LIVE && !it.isLocalPlayback }
        .joinToString("; ") { stream ->
            "publisherConnId=${stream.publisherConnId} " +
                (ffmpegProbeService?.confirmationDiagnostic(stream.designator) ?: "decoder=unavailable")
        }

    private val tag = "StreamsViewModel"
    private val processLoadSampleIntervalMs = 1_000L
    private val hotProcessCpuFractionForSecondStream = 0.85
    private val hotProcessCpuFractionForThirdOrFourthStream = 0.55
    private val hotMainThreadCpuFractionForThirdOrFourthStream = 0.30
    private val processLoadLogIntervalMs = 5_000L
    private val ffmpegProbeService: FfmpegProbeService? = try {
        FfmpegProbeService(
            onLiveFrame = { designator, observedAtMs ->
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    notePairedLiveVideoFrame(designator, observedAtMs)
                }
            },
            onCameraTelemetry = { designator, sample ->
                viewModelScope.launch(Dispatchers.Main.immediate) {
                    cameraTelemetryExpiryJobs.remove(designator)?.cancel()
                    if (sample == null) {
                        _streamCameraTelemetryByDesignator.remove(designator)
                    } else {
                        _streamCameraTelemetryByDesignator[designator] = sample
                        if (!isLocalPlayback(designator)) ingestEmbeddedAircraftPosition(designator, sample)
                        cameraTelemetryExpiryJobs[designator] = viewModelScope.launch(Dispatchers.Main.immediate) {
                            kotlinx.coroutines.delay(StreamCameraTelemetryRegistry.DEFAULT_MAX_AGE_MS + 1L)
                            if (_streamCameraTelemetryByDesignator[designator]?.receivedAtMs == sample.receivedAtMs) {
                                _streamCameraTelemetryByDesignator.remove(designator)
                            }
                            cameraTelemetryExpiryJobs.remove(designator)
                        }
                    }
                }
            },
            onLocalPlaybackEof = { designator ->
                viewModelScope.launch {
                    handleLocalPlaybackEof(designator)
                }
            },
            onLocalPlaybackEnded = { designator ->
                viewModelScope.launch {
                    val localInfo = streamInfoByDesignator[designator]
                    val exoPlayerActive = streamSessionService.playerFor(designator) != null
                    val ffmpegStillOwnsPlayback = renderRouteByDesignator[designator] == true
                    if (localInfo?.isLocalPlayback == true && !exoPlayerActive && ffmpegStillOwnsPlayback) {
                        closeStream(designator)
                    } else {
                        CTDebug(
                            tag,
                            "Ignoring FFmpeg local-playback end for $designator " +
                                "local=${localInfo?.isLocalPlayback == true} " +
                                "exoActive=$exoPlayerActive ffmpegOwns=$ffmpegStillOwnsPlayback"
                        )
                    }
                }
            }
        )
    } catch (t: Throwable) {
        CTError(tag, "FFmpeg probe service unavailable; stream playback will remain unavailable.", Exception(t))
        null
    }
    private val streamSessionService = StreamSessionService(
        context = application.applicationContext,
        scope = viewModelScope,
        // Prefer RTSP for ExoPlayer tiles. The bundled MediaMTX SDP now uses a
        // non-empty session name so ExoPlayer's RtspMediaSource can parse it.
        // This avoids the HLS muxing/playlist churn that was adding large lag and
        // repeated stalls in multi-stream scenarios.
        preferredModeProvider = { StreamSessionService.ProtocolMode.RTSP },
        // All drone video is bursty: the controller batches H.264 NAL units and sends
        // them in tight clusters with gaps of 200–800 ms between bursts.  Enable the
        // bursty-HLS tuning (larger buffer headroom, faster stall recovery) for every
        // stream so ExoPlayer handles inter-burst silences without needless buffering.
        burstyHlsSourceProvider = { true },
        sourcePathProvider = { designator -> streamInfoByDesignator[designator]?.sourcePath ?: designator },
        localPlaybackUriProvider = { designator -> streamInfoByDesignator[designator]?.playbackUri },
        listener = object : StreamSessionService.Listener {
            override fun onBuffering(designator: String) {
                _playbackIndicatorStateByDesignator[designator] = PlaybackIndicatorState.BUFFERING
            }

            override fun onLive(designator: String) {
                if (_renderDelayMsByDesignator[designator] == null &&
                    renderRouteByDesignator[designator] == false
                ) {
                    _playbackIndicatorStateByDesignator[designator] = PlaybackIndicatorState.LIVE_UNMEASURED
                } else {
                    _playbackIndicatorStateByDesignator.remove(designator)
                }
            }

            override fun onEnded(designator: String) {
                _playbackIndicatorStateByDesignator.remove(designator)
            }

            override fun onError(designator: String, error: androidx.media3.common.PlaybackException) {
                _playbackIndicatorStateByDesignator.remove(designator)
            }

            override fun onPlaybackDelayChanged(designator: String, delayMs: Long?) {
                if (delayMs == null) {
                    _renderDelayMsByDesignator.remove(designator)
                } else {
                    _renderDelayMsByDesignator[designator] = delayMs
                    if (_playbackIndicatorStateByDesignator[designator] == PlaybackIndicatorState.LIVE_UNMEASURED) {
                        _playbackIndicatorStateByDesignator.remove(designator)
                    }
                }
            }
        },
        isLocalPlaybackProvider = { designator -> streamInfoByDesignator[designator]?.isLocalPlayback == true },
    )

    private val _localPlaybackEntries = MutableStateFlow<Map<String, StreamInfo>>(emptyMap())

    val streams: StateFlow<Map<String, StreamInfo>> =
        combine(StreamRegistry.streams, _localPlaybackEntries) { liveStreams, localPlaybackEntries ->
            buildMap<String, StreamInfo> {
                putAll(liveStreams)
                putAll(localPlaybackEntries)
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = emptyMap()
        )

    // Map selection belongs to the aircraft, independently of video availability/focus.
    val inspectionRemoteId = MutableStateFlow<String?>(null)
    val droneActionRemoteId = MutableStateFlow<String?>(null)
    // [inspectionRemoteId] is a one-shot request consumed by the map pane.
    // This stays set until the inspector / details bubble is closed so the
    // confirmation panel can hide without being discarded (Ken, Nov 25).
    private val _activeInspectionRemoteId = MutableStateFlow<String?>(null)
    val activeInspectionRemoteId: StateFlow<String?> = _activeInspectionRemoteId.asStateFlow()
    fun inspectDrone(remoteId: String) {
        inspectionRemoteId.value = remoteId
        _activeInspectionRemoteId.value = remoteId
        setLayoutMode(StreamsLayoutMode.Both)
    }
    fun clearActiveInspection() { _activeInspectionRemoteId.value = null }

    private val _mapFocusedDesignator = MutableStateFlow<String?>(null)
    val mapFocusedDesignator: StateFlow<String?> = _mapFocusedDesignator.asStateFlow()

    fun focusMapDrone(designator: String) {
        _mapFocusedDesignator.value = designator
        // Video paths can use different capitalization from the aircraft display name.
        currentResyncSnapshot().keys.firstOrNull { sameMapDrone(it, designator) }?.let(::ensureFocus)
    }

    fun clearMapDroneFocus() {
        _mapFocusedDesignator.value = null
    }

    private val _focusedPath = MutableStateFlow<String?>(null)
    val focusedPath: StateFlow<String?> = _focusedPath.asStateFlow()
    private val localPlaybackPausedState = mutableStateMapOf<String, Boolean>()
    private var localPlaybackPauseOnOpenEnabled by mutableStateOf(false)
    private val localPlaybackReviewByDesignator = mutableStateMapOf<String, LocalPlaybackReviewFile>()
    private var pendingLocalPlaybackReviewExport by mutableStateOf<PendingLocalPlaybackReviewExport?>(null)
    private val dirtyLocalPlaybackReviews = mutableStateSetOf<String>()
    private val _streamsUiActive = MutableStateFlow(false)
    private val streamsUiConsumerLock = Any()
    private val streamsUiConsumers = mutableSetOf<Any>()
    private val managedVideoRequestSources = mutableSetOf<String>()
    private val managedVideoPreviewSources = mutableSetOf<String>()

    private val _droneStates = mutableStateMapOf<String, DroneSpecState>()
    val droneStates: Map<String, DroneSpecState> get() = _droneStates
    private val runtimeStreamTelemetryBindings = mutableStateMapOf<String, String>()
    private val _streamCameraTelemetryByDesignator =
        mutableStateMapOf<String, StreamCameraTelemetrySample>()
    private val cameraTelemetryExpiryJobs = mutableMapOf<String, Job>()
    private var automaticPairingGeneration = 0L
    var automaticStreamPairingRequest by mutableStateOf<AutomaticStreamPairingRequest?>(null)
        private set
    private var configuredStreamBindings by mutableStateOf<Map<String, String>>(emptyMap())
    private var configuredStreamDesignatorsByRemoteId by mutableStateOf<Map<String, String>>(emptyMap())
    private val _anomalyConfigByDesignator = mutableStateMapOf<String, AnomalyConfig>()
    private var defaultAnomalyConfig by mutableStateOf(AnomalyConfig())
    private var lastCapturedVideoSelectionUri: Uri? by mutableStateOf(null)
    private val capturedVideoOpenGeneration = AtomicLong(0L)
    private val _renderDelayMsByDesignator = mutableStateMapOf<String, Long>()
    private val _playbackIndicatorStateByDesignator = mutableStateMapOf<String, PlaybackIndicatorState>()
    private val renderRouteByDesignator = mutableStateMapOf<String, Boolean>()
    private val streamInfoByDesignator = mutableMapOf<String, StreamInfo>()
    private val dismissedStreamRevisions = mutableStateMapOf<String, Long>()
    private val lastAppliedAnomalyPolicyByDesignator = mutableMapOf<String, AnomalyPolicyUpdate>()
    private val anomalyPolicyApplyQueue = SerializedTaskQueue(viewModelScope, Dispatchers.Default)
    private var latestProcessLoadSnapshot by mutableStateOf<ProcessLoadSnapshot?>(null)
    private var lastProcessLoadLogAtMs = 0L
    /** Coordinator that owns all DEM / AGL / ATO / heading computation. */
    internal val altitudeCoordinator = DroneAltitudeCoordinator(
        scope = viewModelScope,
        appContext = application.applicationContext,
        droneStates = _droneStates,
    )
    private val centerpointElevationCache = mutableMapOf<
        String,
        Pair<CenterpointElevationInputKey, CenterpointElevationSample>
    >()

    /**
     * Register a UI consumer so the coordinator's update loop stays alive.
     * Call from a [DisposableEffect] and invoke the returned lambda from [onDispose].
     */
    fun addAltitudeConsumer(): () -> Unit = altitudeCoordinator.addConsumer()

    fun prefetchTerrainForLocation(latitude: Double, longitude: Double) {
        altitudeCoordinator.prefetchTerrainForLocation(latitude, longitude, org.ncssar.rid2caltopo.video.DEM_OPERATING_RADIUS_METERS)
    }

    fun droneDisplayStateFor(mappedId: String): DroneDisplayState? =
        altitudeCoordinator.displayStateByDesignator[mappedId]

    fun droneDisplayStateForStream(streamDesignator: String): DroneDisplayState? {
        val pairedMappedId = pairedDroneSpecStateFor(streamDesignator)?.mappedId
        return streamTelemetryDisplayState(
            streamDesignator = streamDesignator,
            pairedMappedId = pairedMappedId,
            displayStateByDesignator = altitudeCoordinator.displayStateByDesignator
        )
    }

    fun cameraAzimuthForStream(streamDesignator: String): Double? =
        _streamCameraTelemetryByDesignator[streamDesignator]
            ?.takeIf { System.currentTimeMillis() - it.receivedAtMs in 0..3000 }
            ?.azimuthDeg
            ?.takeIf { it.isFinite() }

    private val crosshairReadoutStreams = mutableSetOf<String>()
    fun setStreamCrosshairReadoutActive(designator: String, active: Boolean) {
        if (active) crosshairReadoutStreams.add(designator) else crosshairReadoutStreams.remove(designator)
    }

    internal suspend fun centerpointElevationForStream(
        streamDesignator: String,
        nowMs: Long = System.currentTimeMillis(),
    ): CenterpointElevationSample? {
        val spec = (pairedDroneSpecStateFor(streamDesignator) ?: droneStates[streamDesignator])?.source ?: return null
        if (nowMs - spec.mostRecentMsecTimestamp !in 0..4999) return null
        val latitude = spec.lastLat.takeIf { it.isFinite() && it in -90.0..90.0 } ?: return null
        val longitude = spec.lastLng.takeIf { it.isFinite() && it in -180.0..180.0 } ?: return null
        val camera = StreamCameraTelemetryRegistry.fresh(streamDesignator, nowMs)
        val reportedTilt = StreamCameraTelemetryRegistry.freshTilt(streamDesignator, nowMs)
        val tilt = reportedTilt?.takeIf { it.isFinite() } ?: -90.0
        if (tilt >= -0.1) return null
        val projected = if (tilt <= -89.9) {
            ClueProjection(latitude, longitude, 0.0)
        } else {
            val bearing = (camera?.fovAzimuthDeg ?: camera?.azimuthDeg)?.takeIf { it.isFinite() } ?: return null
            val display = streamTelemetryDisplayState(streamDesignator, spec.mappedId, altitudeCoordinator.displayStateByDesignator)
            if (display == null || display.positionStale || display.aglStatus != org.ncssar.rid2caltopo.video.surface.MeasurementStatus.Available) return null
            val agl = display.aglFt?.takeIf { it.isFinite() && it >= 0 }?.div(METERS_TO_FEET) ?: return null
            val altitude = spec.lastAlt.takeIf { it.isFinite() && it > -999 } ?: return null
            // Live crosshair must not run an unbounded S1M ray-march (38b387bb).
            withTimeoutOrNull(80L) {
                projectClueLocationWithDem(
                    altitudeCoordinator.demElevationService,
                    latitude,
                    longitude,
                    altitude,
                    bearing,
                    agl,
                    tilt,
                )
            } ?: projectClueLocation(
                droneLat = latitude,
                droneLng = longitude,
                droneAlt = altitude,
                headingDeg = bearing,
                aglMeters = agl,
                gimbalAngleDeg = tilt,
            )
        }
        val terrain = altitudeCoordinator.demElevationService.sampleElevationMeters(projected.lat, projected.lng) ?: return null
        if (!terrain.elevationMeters.isFinite() || System.currentTimeMillis() - spec.mostRecentMsecTimestamp !in 0..4999) return null
        val pointAol = altitudeCoordinator.pointAolFeet(spec.remoteId, projected.lat, projected.lng)
        if (System.currentTimeMillis() - nowMs !in 0..4999) return null
        return CenterpointElevationSample(projected.lat, projected.lng,
            kotlin.math.round(terrain.elevationMeters * METERS_TO_FEET).toInt(),
            terrain.horizontalResolutionMeters?.takeIf { it.isFinite() && it > 0 }?.let { kotlin.math.round(it).toInt().coerceAtLeast(1) },
            reportedTilt == null, pointAol?.let { kotlin.math.round(it).toInt() })
    }

    /**
     * No-op stub retained for any call sites not yet migrated.
     * @deprecated Coordinator now owns display state; callers should be removed.
     */
    @Suppress("UNUSED_PARAMETER")
    fun updateDroneDisplayState(designator: String, headingDeg: Double?, aglFt: Double?, atoFt: Double?) = Unit

    // --- Per-map Map Folders preferences ---
    internal val mapArtifactRenderCache = MapArtifactRenderCache()
    private val mapFolderVisibilityController = MapFolderVisibilityController(
        viewModelScope, MapFolderVisibilityPreferences.shared(application),
        onLoadFailure = { CTWarn(tag, "Could not restore Map Folders settings: ${it.message}") })
    internal val mapFolderVisibility get() = mapFolderVisibilityController.state
    val hiddenFolderIds get() = mapFolderVisibility.hiddenFolders
    val hiddenItemIds get() = mapFolderVisibility.hiddenItems
    val folderVisibilityOverrides get() = mapFolderVisibility.folderOverrides

    private fun restoreMapFolderVisibility(mapKey: String?) { mapFolderVisibilityController.restore(mapKey) }
    fun applyCaltopoFolderDefault(folderId: String, visible: Boolean) =
        mapFolderVisibilityController.applyFolderDefault(folderId, visible)
    fun setMapFolderVisibility(folderId: String, visible: Boolean) =
        mapFolderVisibilityController.setFolder(folderId, visible)
    fun setMapItemVisibility(itemId: String, visible: Boolean) =
        mapFolderVisibilityController.setItem(itemId, visible)
    fun setMapItemsVisibility(itemIds: Iterable<String>, visible: Boolean) {
        mapFolderVisibilityController.setItems(itemIds, visible)
    }
    fun resetFolderVisibility() = mapFolderVisibilityController.reset()

    private val _pendingClue = mutableStateOf<PendingClue?>(null)
    val pendingClue: PendingClue?
        get() = _pendingClue.value
    val localMapMarkers = mutableStateListOf<LocalMapMarker>()
    private val _pendingClueUploads = mutableStateOf<List<PendingClueUploadRow>>(emptyList())
    val pendingClueUploads: List<PendingClueUploadRow>
        get() = _pendingClueUploads.value
    val pendingClueUploadCount: Int
        get() = _pendingClueUploads.value.size
    private val clueSnapshotRefsByTitle = mutableStateMapOf<String, ClueSnapshotRef>()
    private val localClueStore by lazy { AndroidClueStore.shared(application.applicationContext) }
    private val clueDiskMutex = kotlinx.coroutines.sync.Mutex()
    private val localClueRecordsById = mutableMapOf<String, AndroidClueRecord>()
    private val localClueSnapshotsById = mutableMapOf<String, ClueSnapshotRef>()
    /** Local terrain refine landed while POST was in flight; edit CalTopo after publish. */
    private val pendingCaltopoTerrainEdits = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var clueHydrationGeneration = 0L
    var clueSaveInProgress by mutableStateOf(false)
        private set
    private var clueCaptureJob: Job? = null
    private var activeLocalClueMapKey: String? = null

    private val _mapName = mutableStateOf<String?>(null)
    val mapName: String? by _mapName
    private val _layoutMode = MutableStateFlow(StreamsLayoutMode.Both)
    val layoutMode: StateFlow<StreamsLayoutMode> = _layoutMode.asStateFlow()
    private val streamPipPrefs by lazy {
        getApplication<Application>()
            .applicationContext
            .getSharedPreferences("stream_pip_prefs", android.content.Context.MODE_PRIVATE)
    }
    private val _streamPipUiState = mutableStateOf(
        StreamPipUiState.fromPersisted(
            enabled = streamPipPrefs.getBoolean("enabled", false),
            insetFraction = streamPipPrefs.getFloat("inset_fraction", STREAM_PIP_DEFAULT_INSET_FRACTION)
        )
    )
    val streamPipUiState: StreamPipUiState
        get() = _streamPipUiState.value
    private val _followFocusedDroneEnabled = mutableStateOf(
        streamPipPrefs.getBoolean("follow_focused_drone_enabled", true)
    )
    val followFocusedDroneEnabled: Boolean
        get() = _followFocusedDroneEnabled.value
    private val _proximityMapFocusTarget = MutableStateFlow<ProximityMapFocusTarget?>(null)
    val proximityMapFocusTarget: StateFlow<ProximityMapFocusTarget?> = _proximityMapFocusTarget.asStateFlow()
    private val _coordinateDisplayFormat = mutableStateOf<CoordinateDisplayFormat>(
        restoredCoordinateDisplayFormat(
            streamPreference = streamPipPrefs.getString(STREAM_COORDINATE_DISPLAY_FORMAT_KEY, null),
            legacyConfigPreference = CaltopoClient.GetCoordinateDisplayFormat(),
        )
    )
    val coordinateDisplayFormat: CoordinateDisplayFormat
        get() = _coordinateDisplayFormat.value
    private val _baseLayer = mutableStateOf(
        MapCacheSettings.baseLayer(application.applicationContext)
    )
    internal val baseLayer: org.ncssar.rid2caltopo.video.BaseLayerOption
        get() = _baseLayer.value
    // Session state survives map recreation and incident-map reconnects.
    internal var mapInitialLocationApplied = false
    internal val mapOperatorAdjustedViewportState = mutableStateOf(false)
    internal val mapStreamFocusArrival = StreamFocusArrival()
    private var persistedMapViewportState: MapViewportState? = null
    private var clueProjectionJob: Job? = null
    private val mutedComplianceAlertDesignators = mutableStateSetOf<String>()
    private val _overLimitDrones = MutableStateFlow<List<OverLimitDroneUiState>>(emptyList())
    val overLimitDrones: StateFlow<List<OverLimitDroneUiState>> = _overLimitDrones.asStateFlow()
    private val _alertBellMaxAglFt = MutableStateFlow<Double?>(null)
    val alertBellMaxAglFt: StateFlow<Double?> = _alertBellMaxAglFt.asStateFlow()
    private val _alertBellMaxRangeFt = MutableStateFlow<Double?>(null)
    val alertBellMaxRangeFt: StateFlow<Double?> = _alertBellMaxRangeFt.asStateFlow()

    private var lastLiveRevisions: Map<String, Long> = emptyMap()
    private var lastLivePublisherConnIds: Map<String, String?> = emptyMap()

    /**
     * Received from CaltopoClient at a maximum rate of once per second if
     * there are any active dronespecs.
     */
    override fun onDroneSpecsChanged(currentDrones: List<CtDroneSpec>) {
        refreshConfiguredStreamBindings()
        val activeKeys = HashSet<String>(currentDrones.size)
        if (currentDrones.isNotEmpty()) {
            CTInfo(tag, "onDroneSpecsChanged(): received ${currentDrones.size} dronespecs.")
            currentDrones.forEach { spec ->
                val key = spec.mappedId
                activeKeys.add(key)
                val state = _droneStates.getOrPut(key) { DroneSpecState(spec) }
                state.updateFrom(spec)
                altitudeCoordinator.recomputeDisplayStateNow(key)
                altitudeCoordinator.prefetchTerrainForLocation(spec.lastLat, spec.lastLng)
            }
        }
        _droneStates.keys.toList().forEach { key ->
            if (!activeKeys.contains(key)) {
                _droneStates.remove(key)
            }
        }
        // RID often arrives after the publisher is already live. Re-check that arrival order.
        offerNewDronePairing()
        val complianceNowMs = System.currentTimeMillis()
        var maxAglFt: Double? = null
        var maxRangeFt: Double? = null
        val overLimit = _droneStates.mapNotNull { (designator, state) ->
            if (state.source.isLocalArchiveOnly) return@mapNotNull null
            val displayState = altitudeCoordinator.displayStateByDesignator[designator] ?: return@mapNotNull null
            val sampleTimestampMs = displayState.telemetryTimestampMs
            if (!ComplianceAlertCenter.isFreshAltitudeSample(
                    sampleTimestampMs,
                    complianceNowMs,
                )
            ) return@mapNotNull null
            val aglFt = displayState.aglFt
            if (aglFt != null && aglFt.isFinite()) {
                maxAglFt = maxOf(maxAglFt ?: aglFt, aglFt)
            }
            val rangeFt = displayState.rangeFt
            if (rangeFt != null && rangeFt.isFinite()) {
                maxRangeFt = maxOf(maxRangeFt ?: rangeFt, rangeFt)
            }
            if (aglFt == null || aglFt < COMPLIANCE_ALERT_AGL_LIMIT_FT) return@mapNotNull null
            OverLimitDroneUiState(
                remoteId = state.remoteId,
                mappedId = designator,
                aglFt = aglFt,
                thresholdFt = COMPLIANCE_ALERT_AGL_LIMIT_FT,
                muted = designator in mutedComplianceAlertDesignators,
                staleDem = displayState.aglStale,
                usingDemAgl = displayState.aglUsesDem,
                atoFt = displayState.atoFt,
                telemetryTimestampMs = sampleTimestampMs,
            )
        }.sortedByDescending { it.aglFt }
        _overLimitDrones.value = overLimit
        _alertBellMaxAglFt.value = maxAglFt
        _alertBellMaxRangeFt.value = maxRangeFt
        ComplianceAlertCenter.updateCandidates(
            overLimit
                .filterNot { it.muted }
                .map {
                    ComplianceAlertCandidate(
                        remoteId = it.remoteId,
                        mappedId = it.mappedId,
                        aglFt = it.aglFt,
                        thresholdFt = it.thresholdFt,
                        staleDem = it.staleDem,
                        telemetryTimestampMs = it.telemetryTimestampMs,
                    )
                },
            nowMs = complianceNowMs,
        )
    }

    fun setComplianceAlertMuted(mappedId: String, muted: Boolean) {
        if (muted) {
            mutedComplianceAlertDesignators.add(mappedId)
        } else {
            mutedComplianceAlertDesignators.remove(mappedId)
        }
        _overLimitDrones.value = _overLimitDrones.value.map { drone ->
            if (drone.mappedId == mappedId) drone.copy(muted = muted) else drone
        }
        ComplianceAlertCenter.updateCandidates(
            _overLimitDrones.value
                .filterNot { it.muted }
                .map {
                    ComplianceAlertCandidate(
                        remoteId = it.remoteId,
                        mappedId = it.mappedId,
                        aglFt = it.aglFt,
                        thresholdFt = it.thresholdFt,
                        staleDem = it.staleDem,
                        telemetryTimestampMs = it.telemetryTimestampMs,
                    )
                }
        )
    }

    fun clearAllComplianceAlertMutes() {
        if (mutedComplianceAlertDesignators.isEmpty()) return
        mutedComplianceAlertDesignators.clear()
        _overLimitDrones.value = _overLimitDrones.value.map { it.copy(muted = false) }
        ComplianceAlertCenter.updateCandidates(
            _overLimitDrones.value.map {
                ComplianceAlertCandidate(
                    remoteId = it.remoteId,
                    mappedId = it.mappedId,
                    aglFt = it.aglFt,
                    thresholdFt = it.thresholdFt,
                    staleDem = it.staleDem,
                    telemetryTimestampMs = it.telemetryTimestampMs,
                )
            }
        )
    }


    fun isStreamVisible(stream: StreamInfo): Boolean {
        return dismissedStreamRevisions[stream.designator] != stream.revision
    }

    fun isLocalPlayback(designator: String): Boolean {
        return streamInfoByDesignator[designator]?.isLocalPlayback == true
    }

    fun isLocalPlaybackPaused(designator: String): Boolean {
        return localPlaybackPausedState[designator]
            ?: (ffmpegProbeService?.isLocalPlaybackPaused(designator) == true)
    }

    fun pauseLocalPlaybackOnOpenEnabled(): Boolean = localPlaybackPauseOnOpenEnabled

    fun setPauseLocalPlaybackOnOpen(enabled: Boolean) {
        localPlaybackPauseOnOpenEnabled = enabled
    }

    fun toggleLocalPlaybackPaused(designator: String) {
        val probeService = ffmpegProbeService ?: return
        val paused = probeService.isLocalPlaybackPaused(designator)
        val nextPaused = !paused
        localPlaybackPausedState[designator] = nextPaused
        viewModelScope.launch(Dispatchers.Default) {
            probeService.setLocalPlaybackPaused(designator, nextPaused)
        }
    }

    fun stepLocalPlaybackFrame(designator: String, frameCount: Int = 1) {
        localPlaybackPausedState[designator] = true
        val probeService = ffmpegProbeService ?: return
        viewModelScope.launch(Dispatchers.Default) {
            probeService.stepLocalPlayback(designator, frameCount)
        }
    }

    fun stepLocalPlaybackBack(designator: String) {
        localPlaybackPausedState[designator] = true
        val probeService = ffmpegProbeService ?: return
        viewModelScope.launch(Dispatchers.Default) {
            probeService.stepLocalPlaybackBack(designator)
        }
    }

    private fun handleLocalPlaybackEof(designator: String) {
        localPlaybackPausedState[designator] = true
        val localInfo = streamInfoByDesignator[designator] ?: return
        if (!localInfo.isLocalPlayback) return
        queueLocalPlaybackReviewExportIfNeeded(localInfo)
        if (pendingLocalPlaybackReviewExport != null) {
            CaltopoClient.ShowToast("Reached end of ${localInfo.designator}. Save the review annotations when ready.")
        }
    }

    private var cameraFootprintPreferenceRevision by mutableStateOf(0L)
    init {
        viewModelScope.launch {
            org.ncssar.rid2caltopo.data.CameraFootprintSettings.changes.collect {
                cameraFootprintPreferenceRevision++
            }
        }
    }

    internal fun cameraFootprintEnabled(remoteId: String): Boolean {
        cameraFootprintPreferenceRevision
        val key = org.ncssar.rid2caltopo.video.cameraFootprintPreferenceKey(remoteId) ?: return false
        return org.ncssar.rid2caltopo.data.CameraFootprintSettings.get(key).enabled
    }
    internal fun cameraFootprintSaveStatus(remoteId: String): String? {
        cameraFootprintPreferenceRevision
        val key = org.ncssar.rid2caltopo.video.cameraFootprintPreferenceKey(remoteId) ?: return null
        val state = org.ncssar.rid2caltopo.data.CameraFootprintSettings.get(key)
        return when {
            state.pending -> "Saving camera footprint setting…"
            state.failed -> "Could not save camera footprint setting. Change it again to retry."
            else -> null
        }
    }
    internal fun setCameraFootprintEnabled(remoteId: String, enabled: Boolean) {
        val key = org.ncssar.rid2caltopo.video.cameraFootprintPreferenceKey(remoteId) ?: return
        org.ncssar.rid2caltopo.data.CameraFootprintSettings.set(key, enabled)
        cameraFootprintPreferenceRevision++
    }

    /** Match footprint pose to native video when a rendered PTS is available. */
    internal fun cameraFootprintTelemetryFor(designator: String): org.ncssar.rid2caltopo.video.ffmpeg.StreamCameraTelemetrySample? {
        val pts = ffmpegProbeService?.renderedFrameSourceTimestampUs(designator)
        return StreamCameraTelemetryRegistry.freshForFootprint(designator, pts)
    }

    fun runtimeSnapshotFor(designator: String): StreamRuntimeSnapshot? {
        if (renderRouteByDesignator[designator] != true) return null
        return ffmpegProbeService?.runtimeSnapshot(designator)
    }

    fun anomalyPauseReasonFor(designator: String): String? {
        return ffmpegProbeService?.anomalyPauseReason(designator)
    }

    fun localPlaybackFrameCounterText(designator: String): String? {
        val timestampUs = runtimeSnapshotFor(designator)?.currentSourceTimestampUs ?: return null
        return "T ${formatPlaybackTimestampUs(timestampUs)}"
    }

    fun pendingLocalPlaybackReviewExport(): PendingLocalPlaybackReviewExport? {
        return pendingLocalPlaybackReviewExport
    }

    fun clearPendingLocalPlaybackReviewExport() {
        pendingLocalPlaybackReviewExport = null
    }

    fun completeLocalPlaybackReviewExport(targetUri: Uri?) {
        val pending = pendingLocalPlaybackReviewExport ?: return
        if (targetUri != null) {
            val context = getApplication<Application>().applicationContext
            runCatching {
                context.contentResolver.openOutputStream(targetUri, "wt")?.use { output ->
                    output.write(pending.jsonText.toByteArray(Charsets.UTF_8))
                } ?: error("Unable to open export destination")
            }.onFailure { error ->
                CaltopoClient.ShowToast("Review export failed: ${error.message ?: "unknown error"}")
                CTDebug(tag, "Review export failed for ${pending.designator}: ${error.message}")
            }.onSuccess {
                CaltopoClient.ShowToast("Saved review for ${pending.designator}.")
                dirtyLocalPlaybackReviews.remove(pending.designator)
            }
        }
        pendingLocalPlaybackReviewExport = null
    }

    fun localPlaybackFrameAnnotations(
        designator: String,
        sourceTimestampUs: Long?,
    ): List<LocalPlaybackPointAnnotation> {
        val timestampUs = sourceTimestampUs?.takeIf { it > 0L } ?: return emptyList()
        val review = localPlaybackReviewByDesignator[designator] ?: return emptyList()
        return review.frames.firstOrNull { it.sourceTimestampUs == timestampUs }?.annotations.orEmpty()
    }

    fun localPlaybackFrameAnnotationSummary(
        designator: String,
        sourceTimestampUs: Long?,
    ): String? {
        return buildLocalPlaybackFrameAnnotationSummary(localPlaybackFrameAnnotations(designator, sourceTimestampUs))
    }

    fun clearLocalPlaybackReviewAnnotations(designator: String) {
        val streamInfo = _localPlaybackEntries.value[designator] ?: return
        val sidecarPath = streamInfo.annotationSidecarPath
        localPlaybackReviewByDesignator[designator] = LocalPlaybackReviewFile(
            sourceDisplayName = streamInfo.designator,
            originalSourceUri = streamInfo.originalSourceUri?.toString(),
            playbackUri = streamInfo.playbackUri?.toString(),
            annotationSidecarPath = sidecarPath,
            updatedAtMs = System.currentTimeMillis(),
            frames = mutableListOf(),
        )
        dirtyLocalPlaybackReviews.remove(designator)
        pendingLocalPlaybackReviewExport =
            pendingLocalPlaybackReviewExport?.takeUnless { it.designator == designator }
        if (!sidecarPath.isNullOrBlank()) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { org.ncssar.rid2caltopo.storage.OperationalStorage.removeIfManaged(File(sidecarPath)) }
                    .onFailure { error ->
                        CTDebug(tag, "Failed clearing local playback review for $designator: ${error.message}")
                    }
            }
        }
    }

    fun addLocalPlaybackPointAnnotation(
        designator: String,
        sourceTimestampUs: Long,
        xNorm: Float,
        yNorm: Float,
        verdict: LocalPlaybackAnnotationVerdict,
        reviewKind: LocalPlaybackReviewKind,
        objectType: LocalPlaybackAnnotationType,
        scenario: LocalPlaybackScenario?,
        note: String,
        anomalyDebugSummary: String?,
    ) {
        val streamInfo = _localPlaybackEntries.value[designator] ?: return
        val sidecarPath = streamInfo.annotationSidecarPath ?: return
        if (streamInfo.state != StreamState.LIVE) return
        val nowMs = System.currentTimeMillis()
        val existing = localPlaybackReviewByDesignator[designator]
            ?: LocalPlaybackReviewFile(
                sourceDisplayName = streamInfo.designator,
                originalSourceUri = streamInfo.originalSourceUri?.toString(),
                playbackUri = streamInfo.playbackUri?.toString(),
                annotationSidecarPath = sidecarPath,
                updatedAtMs = nowMs,
            )
        val frameIndex = existing.frames.indexOfFirst { it.sourceTimestampUs == sourceTimestampUs }
        val annotation = LocalPlaybackPointAnnotation(
            xNorm = xNorm.coerceIn(0f, 1f),
            yNorm = yNorm.coerceIn(0f, 1f),
            verdict = verdict,
            reviewKind = reviewKind,
            objectType = objectType,
            scenario = scenario,
            note = note.trim(),
            createdAtMs = nowMs,
            anomalyDebugSummary = anomalyDebugSummary,
        )
        val updatedFrames = existing.frames.toMutableList()
        if (frameIndex >= 0) {
            val frame = updatedFrames[frameIndex]
            updatedFrames[frameIndex] = frame.copy(
                annotations = frame.annotations.toMutableList().apply { add(annotation) }
            )
        } else {
            updatedFrames += LocalPlaybackFrameReview(
                sourceTimestampUs = sourceTimestampUs,
                annotations = mutableListOf(annotation),
            )
        }
        val updated = existing.copy(
            updatedAtMs = nowMs,
            frames = updatedFrames.sortedBy { it.sourceTimestampUs }.toMutableList(),
        )
        localPlaybackReviewByDesignator[designator] = updated
        dirtyLocalPlaybackReviews += designator
        viewModelScope.launch(Dispatchers.IO) {
            writeLocalPlaybackReviewToDisk(updated, sidecarPath)
        }
    }

    fun useFfmpegRender(designator: String): Boolean {
        return renderRouteByDesignator[designator] == true
    }

    fun bindFfmpegRenderSurface(designator: String, surface: Surface): Boolean {
        return ffmpegProbeService?.bindRenderSurface(designator, surface) == true
    }

    fun unbindFfmpegRenderSurface(designator: String, surface: Surface?) {
        ffmpegProbeService?.unbindRenderSurface(designator, surface)
    }

    fun getExoPlayerFor(designator: String): ExoPlayer? = streamSessionService.playerFor(designator)

    fun capturedVideoPickerInitialUri(): Uri? {
        return lastCapturedVideoSelectionUri
            ?: CaltopoClient.GetTodaysTrackDir()?.uri
            ?: CaltopoClient.GetArchiveUri()
            ?: CaltopoClient.GetArchiveUriSelectionHint()
    }

    fun openCapturedVideo(uri: Uri, displayName: String) {
        lastCapturedVideoSelectionUri = uri
        val normalizedName = displayName.ifBlank { "Captured Video" }
        val openGeneration = capturedVideoOpenGeneration.incrementAndGet()
        val plan = capturedVideoPlaybackPlan(
            normalizedName = normalizedName,
            activeStreams = StreamRegistry.streams.value,
            localPlaybackEntries = _localPlaybackEntries.value,
        )
        plan.localPlaybackDesignatorsToClose.forEach { existingDesignator ->
            closeLocalPlaybackEntry(existingDesignator, showToast = false)
        }
        val designator = plan.designator

        val pendingInfo = StreamInfo(
            designator = designator,
            sourcePath = uri.toString(),
            playbackUri = uri,
            originalSourceUri = uri,
            isLocalPlayback = true,
            state = StreamState.CONNECTING,
            revision = 1L,
        )
        _localPlaybackEntries.value = _localPlaybackEntries.value.toMutableMap().apply {
            this[designator] = pendingInfo
        }
        if (!_anomalyConfigByDesignator.containsKey(designator)) {
            _anomalyConfigByDesignator[designator] = defaultAnomalyConfig.forLocalPlaybackReview()
        }
        localPlaybackPausedState[designator] = localPlaybackPauseOnOpenEnabled
        ffmpegProbeService?.setLocalPlaybackPaused(designator, localPlaybackPauseOnOpenEnabled)
        _focusedPath.value = designator
        syncStreamSessions(currentResyncSnapshot())
        viewModelScope.launch(Dispatchers.IO) {
            val resolvedInfo = try {
                val cachedUri = stageCapturedVideoForPlayback(designator, uri, displayName)
                val annotationSidecarPath = annotationSidecarPathForPlaybackUri(cachedUri)
                pendingInfo.copy(
                    sourcePath = cachedUri.toString(),
                    playbackUri = cachedUri,
                    originalSourceUri = uri,
                    annotationSidecarPath = annotationSidecarPath,
                    state = StreamState.LIVE,
                    revision = pendingInfo.revision + 1L,
                )
            } catch (t: Throwable) {
                pendingInfo.copy(
                    state = StreamState.ERROR,
                    errorDetail = t.message ?: "Unable to prepare captured video",
                    revision = pendingInfo.revision + 1L,
                )
            }
            val loadedReview = loadLocalPlaybackReviewFromDisk(resolvedInfo)
            if (capturedVideoOpenGeneration.get() != openGeneration) {
                resolvedInfo.playbackUri
                    ?.takeIf { it.scheme.equals("file", ignoreCase = true) }
                    ?.path?.let { path -> runCatching { File(path).delete() } }
                return@launch
            }
            withContext(Dispatchers.Main) {
                if (capturedVideoOpenGeneration.get() != openGeneration) return@withContext
                val current = _localPlaybackEntries.value[designator] ?: return@withContext
                localPlaybackReviewByDesignator[designator] = loadedReview
                    ?: LocalPlaybackReviewFile(
                        sourceDisplayName = resolvedInfo.designator,
                        originalSourceUri = resolvedInfo.originalSourceUri?.toString(),
                        playbackUri = resolvedInfo.playbackUri?.toString(),
                        annotationSidecarPath = resolvedInfo.annotationSidecarPath,
                        updatedAtMs = 0L,
                    )
                dirtyLocalPlaybackReviews.remove(designator)
                _localPlaybackEntries.value = _localPlaybackEntries.value.toMutableMap().apply {
                    this[designator] = resolvedInfo.copy(revision = maxOf(current.revision + 1L, resolvedInfo.revision))
                }
                syncStreamSessions(currentResyncSnapshot())
            }
        }
    }

    private fun closeLocalPlaybackEntry(designator: String, showToast: Boolean): Boolean {
        val localInfo = _localPlaybackEntries.value[designator] ?: return false
        queueLocalPlaybackReviewExportIfNeeded(localInfo)
        localPlaybackPausedState.remove(designator)
        dirtyLocalPlaybackReviews.remove(designator)
        localPlaybackReviewByDesignator.remove(designator)
        _localPlaybackEntries.value = _localPlaybackEntries.value.toMutableMap().apply {
            remove(designator)
        }
        localInfo.playbackUri
            ?.takeIf { it.scheme.equals("file", ignoreCase = true) }
            ?.path
            ?.let { path ->
                runCatching { File(path).delete() }
            }
        dismissedStreamRevisions.remove(designator)
        if (_focusedPath.value == designator) {
            _focusedPath.value = null
        }
        applyFocusedAnomalyPolicy(lastLiveRevisions.keys)
        syncStreamSessions(currentResyncSnapshot())
        if (showToast) {
            CaltopoClient.ShowToast("Closed $designator.")
        }
        return true
    }

    fun managedVideoRenderSessionId(designator: String): Long? =
        ffmpegProbeService?.activeRenderSessionId(designator)

    fun startManagedVideoRecordingSession(designator: String, inputUrl: String): Long? =
        ffmpegProbeService?.startAuxiliaryRenderSession(designator, inputUrl)

    fun managedVideoSourceInfo(designator: String) =
        ffmpegProbeService?.videoSourceInfo(designator)

    fun hasRecentManagedVideoFrame(designator: String, maxAgeMs: Long = 6_000L): Boolean =
        ffmpegProbeService?.hasRecentFrame(designator, maxAgeMs) == true

    fun closeStream(designator: String) {
        if (closeLocalPlaybackEntry(designator, showToast = true)) {
            return
        }
        if (_focusedPath.value != designator) {
            _focusedPath.value = designator
        }
        dismissFocusedStream()
    }

    fun toggleFocus(designator: String) {
        var fString = "has"
        _focusedPath.value =
            if (_focusedPath.value == designator) {
                fString = "does not have"
                null
            } else {
                designator
            }
        CTDebug(tag, "toggleFocus(): ${designator} ${fString} focus.")
        applyFocusedAnomalyPolicy(lastLiveRevisions.keys)
        syncStreamSessions(currentResyncSnapshot())
    }

    fun ensureFocus(designator: String) {
        if (_focusedPath.value == designator) return
        _focusedPath.value = designator
        CTDebug(tag, "ensureFocus(): $designator has focus.")
        applyFocusedAnomalyPolicy(lastLiveRevisions.keys)
        syncStreamSessions(currentResyncSnapshot())
    }

    fun addStreamsUiConsumer(): () -> Unit {
        val token = Any()
        var shouldSync = false
        synchronized(streamsUiConsumerLock) {
            streamsUiConsumers.add(token)
            if (!_streamsUiActive.value) {
                _streamsUiActive.value = true
                shouldSync = true
            }
            CTDebug(tag, "addStreamsUiConsumer(): count=${streamsUiConsumers.size}")
        }
        if (shouldSync) {
            syncStreamSessions(currentResyncSnapshot())
        }
        return {
            var becameInactive = false
            synchronized(streamsUiConsumerLock) {
                if (!streamsUiConsumers.remove(token)) return@synchronized
                CTDebug(tag, "removeStreamsUiConsumer(): count=${streamsUiConsumers.size}")
                if (streamsUiConsumers.isEmpty() && _streamsUiActive.value) {
                    _streamsUiActive.value = false
                    becameInactive = true
                }
            }
            if (becameInactive) {
                syncStreamSessions(currentResyncSnapshot())
            }
        }
    }

    fun setManagedVideoSourceRequired(designator: String, required: Boolean) {
        val normalized = designator.trim()
        if (normalized.isEmpty()) return
        val changed = synchronized(streamsUiConsumerLock) {
            if (required) {
                managedVideoRequestSources.add(normalized)
            } else {
                managedVideoRequestSources.remove(normalized)
            }
        }
        if (changed) {
            CTDebug(tag, "Managed video source $normalized required=$required")
            syncStreamSessions(currentResyncSnapshot())
        }
    }

    fun setManagedVideoPreviewSources(designators: Set<String>) {
        val normalized = designators
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        val changed = synchronized(streamsUiConsumerLock) {
            if (managedVideoPreviewSources == normalized) {
                false
            } else {
                managedVideoPreviewSources.clear()
                managedVideoPreviewSources.addAll(normalized)
                true
            }
        }
        if (changed) {
            CTDebug(tag, "Managed video preview sources=${normalized.sorted()}")
            syncStreamSessions(currentResyncSnapshot())
        }
    }

    override fun onCleared() {
        if (BtrxDeviceClue.submitter === btrxDeviceClueSubmitter) BtrxDeviceClue.submitter = null
        if (BtrxDeviceClue.reviewIgnored === btrxDeviceClueReview) BtrxDeviceClue.reviewIgnored = null
        StreamRegistry.setAdmissionGuard(null)
        CaltopoMap.RemoveMapStatusListener(this)
        CaltopoMap.setPendingClueFlushHandler(null)
        altitudeCoordinator.close()
        ffmpegProbeService?.close()
        streamSessionService.releaseAll()
        super.onCleared()
    }

    override fun mapStatusUpdate(status: mapStatus?, mapNode: CaltopoNode.MapNode?, optErrmsg: String?) {
        val newName = mapNode?.title
        val visibilityKey = if (status == mapStatus.up) mapFolderVisibilityKey(
            CaltopoClient.GetCaltopoDomainAndPort(), mapNode?.id ?: CaltopoMap.GetMapId()) else null
        viewModelScope.launch(Dispatchers.Main.immediate) {
            val oldName = _mapName.value
            if (status == mapStatus.up) {
                restoreMapFolderVisibility(visibilityKey)
                val mapKey = currentLocalClueMapKey()
                if (activeLocalClueMapKey != mapKey) {
                    hydrateLocalClues(mapKey)
                }
                retryPendingClues()
                if (!oldName.equals(newName)) {
                    CTDebug(tag, "Connected to ${newName}")
                    _mapName.value = newName
                }
            } else if (_mapName.value != null || mapFolderVisibility.mapKey != null) {
                _mapName.value = null
                CTDebug(tag, "Disconnected from ${oldName} map")
                resetFolderVisibility()
                // Local clues are display data, independent of CalTopo: keep the snapshots on
                // screen and rehydrate every local clue instead of clearing them.
                _pendingClueUploads.value = emptyList()
                activeLocalClueMapKey = null
                clueReverifySessionKey = null
                hydrateLocalClues(currentLocalClueMapKey())
            }
        }
    }

    private val lastEmbeddedPositionAt = mutableMapOf<String, Long>()

    private fun ingestEmbeddedAircraftPosition(designator: String, sample: StreamCameraTelemetrySample) {
        val position = StreamCameraTelemetryRegistry.freshOperationalPosition(designator) ?: return
        if (position.receivedAtMs != sample.receivedAtMs ||
            position.receivedAtMs <= (lastEmbeddedPositionAt[designator] ?: 0L)) return
        val remoteId = StreamFlightActivityRegistry.boundRemoteId(designator) ?: return
        val client = CaltopoClient.ClientForRemoteId(remoteId)
        val spec = CaltopoClient.GetDroneSpec(remoteId) ?: return
        val height = position.relativeUpMeters ?: return
        val reference = spec.impliedTakeoffAltM?.takeIf { it.isFinite() && it > -999 }
            ?: position.referenceAltitudeMeters ?: return
        val altitude = reference + height
        val lat = position.latitudeDeg ?: return
        val lng = position.longitudeDeg ?: return
        val now = position.receivedAtMs
        lastEmbeddedPositionAt[designator] = position.receivedAtMs
        if (!spec.checkNewWaypoint(lat, lng, altitude, position.receivedAtMs, now, null,
                CtDroneSpec.TransportTypeEnum.DJI_STREAM)) return
        StreamFlightActivityRegistry.noteAcceptedPosition(remoteId, position.receivedAtMs)
        spec.updateAltitudeContext(altitude, CtDroneSpec.AltSourceEnum.DJI_STREAM, height, true, position.receivedAtMs)
        spec.setLastPositionTelemetry(CtDroneSpec.PositionTelemetry(null, null, position.courseDeg))
        // The waypoint is timed on the drone clock (frame PTS via the stream drone clock); the
        // receive time remains only the freshness gate above and a diagnostic in the track.
        val droneTimeMs = position.droneTimeMs
        client.newWaypoint(lat, lng, altitude,
            droneTimeMs ?: position.receivedAtMs, CtDroneSpec.TransportTypeEnum.DJI_STREAM, null, droneTimeMs != null)
    }

    fun designatorStateFor(designator: String): DesignatorState {
        if (isLocalPlayback(designator)) return DesignatorState.Red
        val resolution = resolveStreamTelemetryBinding(
            streamDesignator = designator,
            telemetryStates = streamTelemetryStates(),
            runtimeStreamBindings = runtimeStreamTelemetryBindings,
            configuredStreamBindings = configuredStreamBindings
        )
        if (resolution.status == StreamTelemetryBindingStatus.PAIRED) {
            val pairedState = pairedDroneSpecStateFor(designator)
            if (pairedState != null) return DesignatorState.Green(pairedState)
        }
        if (StreamCameraTelemetryRegistry.fresh(designator) != null) {
            return DesignatorState.Yellow(droneStates, embeddedTelemetry = true)
        }
        return if (resolution.status == StreamTelemetryBindingStatus.NO_TELEMETRY) {
            DesignatorState.Red
        } else {
            DesignatorState.Yellow(droneStates)
        }
    }

    fun streamTilePrimaryLabel(streamDesignator: String): String {
        if (isLocalPlayback(streamDesignator)) return streamDesignator
        val binding = resolveStreamTelemetryBinding(
            streamDesignator = streamDesignator,
            telemetryStates = streamTelemetryStates(),
            runtimeStreamBindings = runtimeStreamTelemetryBindings,
            configuredStreamBindings = configuredStreamBindings
        )
        return pairedDroneSpecStateFor(streamDesignator)
            ?.pilotCallsign
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?: binding.primaryLabel
    }

    var onNewDronePairingSetup: ((String, String) -> Boolean)? = null
    private val newDronePairingOffers = org.ncssar.rid2caltopo.video.NewDronePairingOffers()
    var onPairedDroneSetup: ((String, String) -> Unit)? = null

    private fun unknownFreshPairingCandidates(): List<StreamTelemetryState> {
        val savedIds = CaltopoClient.GetPersistedDroneSpecs().map { it.remoteId.uppercase(Locale.US) }.toSet()
        return _droneStates.values.filter {
            System.currentTimeMillis() - it.source.mostRecentMsecTimestamp in 0..14999 &&
                it.remoteId.uppercase(Locale.US) !in savedIds &&
                (it.mappedId.isBlank() || it.mappedId.equals(it.remoteId, true))
        }.map { StreamTelemetryState(it.remoteId, it.mappedId) }
    }

    /** Manual entry uses the same Add New Drone panel as the automatic offer. */
    fun offerDroneSetupForStream(designator: String): Boolean {
        val fresh = _droneStates.values.filter {
            System.currentTimeMillis() - it.source.mostRecentMsecTimestamp in 0..14999
        }
        val candidate = fresh.singleOrNull() ?: return false
        if (unknownFreshPairingCandidates().none { it.remoteId == candidate.remoteId }) return false
        return onNewDronePairingSetup?.invoke(candidate.remoteId, designator) == true
    }

    private fun offerNewDronePairing() {
        val live = streamInfoByDesignator.values.filter { it.state == StreamState.LIVE && !it.isLocalPlayback && isStreamVisible(it) }
        val fresh = _droneStates.values.filter {
            System.currentTimeMillis() - it.source.mostRecentMsecTimestamp in 0..14999
        }.map { StreamTelemetryState(it.remoteId, it.mappedId) }
        newDronePairingOffers.reconcile(
            liveStreams = live.map { it.designator },
            unpairedStreams = live.filter { !hasPairedTelemetry(it.designator) }.map { it.designator },
            freshTelemetry = fresh,
            unknownRemoteIds = unknownFreshPairingCandidates().map { it.remoteId }.toSet(),
        ) { remoteId, designator ->
            val presented = onNewDronePairingSetup?.invoke(remoteId, designator) == true
            if (presented) CTInfo(tag, "Add New Drone pairing offer stream=$designator remoteId=$remoteId")
            presented
        }
    }

    fun pairAndOfferSetup(streamDesignator: String, remoteId: String) {
        val live = CaltopoClient.GetDroneSpec(remoteId)
        val saved = CaltopoClient.GetPersistedDroneSpecs()
        if (live != null && (live.mappedId.isBlank() || live.mappedId.equals(remoteId, true)) &&
            saved.none { it.remoteId.equals(remoteId, true) || it.mappedId.equals(streamDesignator, true) }) {
            // Explicit selection of a new drone uses the same mapping-only form.
            // Cancellation must leave the stream unpaired and must not publish a flight.
            if (onNewDronePairingSetup?.invoke(remoteId, streamDesignator) != true) {
                CaltopoClient.ShowToast("Finish the current drone dialog, then try pairing again.")
            }
            return
        }
        bindStreamTelemetry(streamDesignator, remoteId)
    }

    fun bindStreamTelemetry(streamDesignator: String, remoteId: String) {
        bindStreamToRemoteId(runtimeStreamTelemetryBindings, streamDesignator, remoteId)
        StreamFlightActivityRegistry.bindRuntime(streamDesignator, remoteId)
    }

    fun clearStreamTelemetry(streamDesignator: String) {
        clearStreamTelemetryBinding(runtimeStreamTelemetryBindings, streamDesignator)
        StreamFlightActivityRegistry.clearRuntime(streamDesignator)
    }

    fun hasPairedTelemetry(streamDesignator: String): Boolean {
        return pairedDroneSpecStateFor(streamDesignator) != null
    }

    fun managedVideoDroneDesignator(streamDesignator: String): String =
        pairedDroneSpecStateFor(streamDesignator)
            ?.mappedId
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?: streamDesignator

    private fun notePairedLiveVideoFrame(streamDesignator: String, observedAtMs: Long) {
        val streamInfo = streamInfoByDesignator[streamDesignator] ?: return
        if (streamInfo.isLocalPlayback || streamInfo.state != StreamState.LIVE) return
        val remoteId = resolveStreamTelemetryBinding(
            streamDesignator = streamDesignator,
            telemetryStates = streamTelemetryStates(),
            runtimeStreamBindings = runtimeStreamTelemetryBindings,
            configuredStreamBindings = configuredStreamBindings,
        ).telemetry?.remoteId ?: return
        // A newly rendered frame from a stream that is paired to an active aircraft proves that
        // the controller/drone session is still alive. Preserve the flight and its takeoff
        // reference across a temporary RID receiver gap without making video a position update.
        CaltopoClient.NoteActiveAircraftMessageReceived(remoteId, observedAtMs)
    }

    fun streamPairingWarning(
        streamDesignator: String,
        remoteId: String,
        mappedId: String
    ): StreamTelemetryPairingWarning? {
        return streamTelemetryPairingWarning(
            streamDesignator = streamDesignator,
            selectedTelemetry = StreamTelemetryState(remoteId = remoteId, mappedId = mappedId),
            configuredStreamDesignatorByRemoteId = configuredStreamDesignatorsByRemoteId
        )
    }

    fun streamPairingControlDecision(streamDesignator: String): StreamTelemetryPairingControlDecision {
        return streamTelemetryPairingControlAction(
            streamDesignator = streamDesignator,
            candidateTelemetry = streamTelemetryStates(),
            configuredStreamDesignatorByRemoteId = configuredStreamDesignatorsByRemoteId
        )
    }

    fun closestTelemetryRemoteId(streamDesignator: String): String? =
        closestStreamTelemetryRemoteId(streamDesignator, streamTelemetryStates())

    fun requestAutomaticStreamPairingAfterConfirmation(remoteId: String) {
        val liveUnpairedStreams = streamInfoByDesignator.values
            .filter { info ->
                info.state == StreamState.LIVE &&
                    !info.isLocalPlayback &&
                    isStreamVisible(info) &&
                    !hasPairedTelemetry(info.designator)
            }
            .map { it.designator }
        val target = automaticStreamTelemetryPairingTarget(
            confirmedRemoteId = remoteId,
            candidateTelemetry = streamTelemetryStates(),
            liveUnpairedStreamDesignators = liveUnpairedStreams,
        )
        if (target == null) {
            CTDebug(
                tag,
                "Automatic telemetry pairing prompt skipped after confirmation remoteId=$remoteId " +
                    "activeTelemetry=${_droneStates.size} liveUnpaired=${liveUnpairedStreams.size}",
            )
            automaticStreamPairingRequest = null
            return
        }
        automaticPairingGeneration += 1
        automaticStreamPairingRequest = AutomaticStreamPairingRequest(
            generation = automaticPairingGeneration,
            streamDesignator = target,
            remoteId = remoteId.trim(),
        )
        CTDebug(
            tag,
            "Automatic telemetry pairing prompt queued stream=$target remoteId=$remoteId",
        )
    }

    fun consumeAutomaticStreamPairingRequest(request: AutomaticStreamPairingRequest) {
        if (automaticStreamPairingRequest == request) {
            automaticStreamPairingRequest = null
        }
    }

    internal fun mapDesignatorForStream(streamDesignator: String): String? =
        pairedDroneSpecStateFor(streamDesignator)?.mappedId

    private fun pairedDroneSpecStateFor(streamDesignator: String): DroneSpecState? {
        val remoteId = resolveStreamTelemetryBinding(
            streamDesignator = streamDesignator,
            telemetryStates = streamTelemetryStates(),
            runtimeStreamBindings = runtimeStreamTelemetryBindings,
            configuredStreamBindings = configuredStreamBindings
        ).telemetry?.remoteId ?: return null
        return _droneStates.values.firstOrNull { it.remoteId == remoteId }
    }

    internal fun cameraTelemetryDesignatorsFor(remoteId: String, mappedId: String): List<String> =
        buildList {
            runtimeStreamTelemetryBindings
                .filterValues { it == remoteId }
                .keys
                .forEach(::add)
            configuredStreamDesignatorsByRemoteId[remoteId]?.let(::add)
            mappedId.takeIf { it.isNotBlank() }?.let(::add)
        }.distinct()

    private fun streamTelemetryStates(): List<StreamTelemetryState> =
        _droneStates.values.map { state ->
            StreamTelemetryState(remoteId = state.remoteId, mappedId = state.mappedId)
        }

    private fun refreshConfiguredStreamBindings() {
        val maps = configuredStreamTelemetryBindingMaps(
            CaltopoClient.GetPersistedDroneSpecs().map { spec ->
                StreamTelemetryState(
                    remoteId = spec.remoteId?.trim().orEmpty(),
                    mappedId = spec.mappedId?.trim().orEmpty()
                )
            }
        )
        configuredStreamBindings = maps.streamDesignatorToRemoteId
        configuredStreamDesignatorsByRemoteId = maps.remoteIdToStreamDesignator
        StreamFlightActivityRegistry.replaceConfigured(maps.streamDesignatorToRemoteId)
    }

    fun renderDelayMsFor(designator: String): Long? {
        return _renderDelayMsByDesignator[designator]
    }

    fun playbackIndicatorStateFor(designator: String): PlaybackIndicatorState? {
        return _playbackIndicatorStateByDesignator[designator]
    }

    fun setCoordinateDisplayFormat(format: CoordinateDisplayFormat) {
        if (_coordinateDisplayFormat.value == format) return
        _coordinateDisplayFormat.value = format
        streamPipPrefs.edit()
            .putString(STREAM_COORDINATE_DISPLAY_FORMAT_KEY, format.storageValue)
            .apply()
        CaltopoClient.SetCoordinateDisplayFormat(format.storageValue)
    }

    internal fun setBaseLayer(baseLayer: org.ncssar.rid2caltopo.video.BaseLayerOption) {
        if (_baseLayer.value == baseLayer) return
        _baseLayer.value = baseLayer
        MapCacheSettings.setBaseLayer(getApplication<Application>().applicationContext, baseLayer)
    }

    fun setLayoutMode(layoutMode: StreamsLayoutMode) {
        _layoutMode.value = layoutMode
    }

    fun setStreamPipEnabled(enabled: Boolean) {
        val next = _streamPipUiState.value.withEnabled(enabled)
        _streamPipUiState.value = next
        streamPipPrefs.edit().putBoolean("enabled", next.enabled).apply()
    }

    fun setStreamPipEditorMode(editorMode: Boolean) {
        _streamPipUiState.value = _streamPipUiState.value.copy(
            editorMode = editorMode && _streamPipUiState.value.enabled
        )
    }

    fun toggleStreamPipEditorModeFromLongPress() {
        _streamPipUiState.value = _streamPipUiState.value.withEditorLongPress()
    }

    fun setStreamPipInsetFraction(insetFraction: Float) {
        val clamped = clampStreamPipInsetFraction(insetFraction)
        _streamPipUiState.value = _streamPipUiState.value.copy(insetFraction = clamped)
        streamPipPrefs.edit().putFloat("inset_fraction", clamped).apply()
    }

    fun setFollowFocusedDroneEnabled(enabled: Boolean) {
        if (_followFocusedDroneEnabled.value == enabled) return
        _followFocusedDroneEnabled.value = enabled
        streamPipPrefs.edit().putBoolean("follow_focused_drone_enabled", enabled).apply()
    }

    private val _notamMapFocusRequest = MutableStateFlow<NotamMapFocusRequest?>(null)
    val notamMapFocusRequest = _notamMapFocusRequest.asStateFlow()

    fun showNotamOnMap(notice: NearbyNotam) {
        val coordinates = notice.mapCoordinates()
        if (coordinates.isEmpty()) return
        clearMapDroneFocus()
        _notamMapFocusRequest.value = NotamMapFocusRequest(coordinates = coordinates)
        showMapOnly()
    }

    fun consumeNotamMapFocus(id: java.util.UUID) {
        if (_notamMapFocusRequest.value?.id == id) _notamMapFocusRequest.value = null
    }

    fun showMapOnly() {
        _layoutMode.value = StreamsLayoutMode.Map
    }

    fun requestProximityMapFocus(firstLat: Double, firstLng: Double, secondLat: Double, secondLng: Double) {
        _proximityMapFocusTarget.value = ProximityMapFocusTarget(
            requestId = System.currentTimeMillis(),
            firstLat = firstLat,
            firstLng = firstLng,
            secondLat = secondLat,
            secondLng = secondLng
        )
    }

    fun clearProximityMapFocus(requestId: Long) {
        if (_proximityMapFocusTarget.value?.requestId == requestId) {
            _proximityMapFocusTarget.value = null
        }
    }

    fun mapViewportState(): MapViewportState? = persistedMapViewportState

    fun persistMapViewportState(
        center: IGeoPoint?,
        zoom: Double,
        widthPx: Int? = null,
        heightPx: Int? = null,
        bounds: MapViewportBounds? = null
    ) {
        val lat = center?.latitude ?: return
        val lng = center.longitude
        if (!isUsablePersistedMapViewportState(lat, lng, zoom)) return
        persistedMapViewportState = MapViewportState(
            latitude = lat,
            longitude = lng,
            zoom = zoom,
            widthPx = widthPx?.takeIf { it > 0 },
            heightPx = heightPx?.takeIf { it > 0 },
            bounds = bounds?.takeIf { it.isUsable }
        )
    }

    fun captureClueFrame(designator: String) = ffmpegProbeService?.captureClueFrame(designator)

    fun onSnapshotCaptured(
        designator: String,
        bitmap: Bitmap,
        capturedCamera: StreamCameraTelemetrySample? = null,
        captureDroneTimeMs: Long? = null,
    ) {
        val startedAtMs = System.currentTimeMillis()
        if (_pendingClue.value != null || clueCaptureJob?.isActive == true) {
            // Defensive: the camera control is disabled while a clue is pending.
            CTDebug(tag, "onSnapshotCaptured(${designator}): ignored, a clue is pending.")
            return
        }
        clueCaptureJob = viewModelScope.launch {
            preparePendingClue(designator, bitmap, capturedCamera, captureDroneTimeMs, startedAtMs)
        }
    }

    private suspend fun preparePendingClue(
        designator: String,
        bitmap: Bitmap,
        capturedCamera: StreamCameraTelemetrySample?,
        captureDroneTimeMs: Long?,
        startedAtMs: Long,
    ) {
        fun logSnapshotIfSlow(step: String, elapsedMs: Long) {
            if (elapsedMs < 250L) return
            CaltopoClient.CTWarn(
                tag,
                String.format(
                    Locale.US,
                    "onSnapshotCaptured slow step=%s elapsedMs=%d designator=%s bitmap=%dx%d thread=%s",
                    step,
                    elapsedMs,
                    designator,
                    bitmap.width,
                    bitmap.height,
                    Thread.currentThread().name
                )
            )
        }
        val pairedDroneState = pairedDroneSpecStateFor(designator) ?: droneStates[designator]
        val droneSpec = pairedDroneState?.source

        if (droneSpec == null) {
            CTDebug(tag, "onSnapshotCaptured(${designator}): No associated dronespec.")
            logSnapshotIfSlow("total.noDrone", System.currentTimeMillis() - startedAtMs)
            return
        }

        val telemetryStartedAtMs = System.currentTimeMillis()
        val telemetry = capturedCamera?.let { camera ->
            StreamTelemetrySnapshot(
                sourceTag = "dji-sei-245", confidence = 0.95,
                sourceTimestampUs = camera.sourceTimestampUs,
                latitude = camera.referenceLatitudeDeg, longitude = camera.referenceLongitudeDeg,
                altitudeMeters = camera.referenceAltitudeMeters,
                gimbalPitchDeg = camera.rawTiltDeg, cameraYawDeg = camera.rawCameraAzimuthDeg,
                horizontalFovDeg = camera.horizontalFovDeg, verticalFovDeg = camera.verticalFovDeg,
                djiAttitudeAnglesDeg = camera.attitudeAnglesDeg,
            )
        }
        logSnapshotIfSlow("telemetrySnapshot", System.currentTimeMillis() - telemetryStartedAtMs)
        val freshDjiCamera = capturedCamera?.takeIf {
            it.latitudeDeg != null && it.longitudeDeg != null &&
                it.relativeUpMeters?.isFinite() == true &&
                it.referenceLatitudeDeg != null && it.referenceLongitudeDeg != null
        }
        val nonDjiTelemetry = telemetry?.takeUnless { it.sourceTag == "dji-sei-245" }
        // Bind to the waypoint nearest in time to the frame capture, on the drone clock (frame PTS
        // via the stream drone clock; the app receive time only when the stream has no anchored clock).
        val captureTimeMs = captureDroneTimeMs ?: startedAtMs
        val framePosition = freshDjiCamera?.let { camera ->
            val lat = camera.latitudeDeg
            val lng = camera.longitudeDeg
            if (lat != null && lng != null) org.ncssar.rid2caltopo.data.ClueBindingFramePosition(lat, lng) else null
        }
        val captureFlightId = org.ncssar.rid2caltopo.data.WaypointTrack.GetLiveFlightId(droneSpec)
        // Provisional bind from the already-captured waypoint snapshot only — open the form
        // before any slow store scan. Live refresh continues via startPendingBindingRefresh.
        val bindingPoints = org.ncssar.rid2caltopo.data.WaypointTrack.GetBindingPointsSnapshot(droneSpec)
        val initialBinding = withContext(Dispatchers.Default) { org.ncssar.rid2caltopo.data.ClueBinder.bind(
            aircraftId = droneSpec.remoteId,
            flightId = captureFlightId,
            captureTimeMs = captureTimeMs,
            captureTimeSource = if (captureDroneTimeMs != null) "stream-pts" else "app-receive",
            captureReceivedAtMs = startedAtMs,
            points = bindingPoints,
            framePosition = framePosition,
            originIsWaypoint = false,
        ) }
        // Projection origin: the frame's own drone position (SEI) when present, else the waypoint
        // nearest the capture, else the latest RID fix.
        val waypointOrigin = initialBinding.nearest.takeIf { freshDjiCamera?.latitudeDeg == null && nonDjiTelemetry?.latitude == null }
        val binding = initialBinding.copy(originIsWaypoint = waypointOrigin != null)
        android.util.Log.i(tag, "Clue capture stage=bind elapsedMs=${System.currentTimeMillis() - startedAtMs} designator=$designator")
        val clueLat = freshDjiCamera?.latitudeDeg ?: nonDjiTelemetry?.latitude ?: waypointOrigin?.latitude ?: droneSpec.lastLat
        val clueLng = freshDjiCamera?.longitudeDeg ?: nonDjiTelemetry?.longitude ?: waypointOrigin?.longitude ?: droneSpec.lastLng
        // The SEI altitude datum is opaque. The DEM refinement anchors relative-up at
        // the SEI home coordinate; this provisional altitude is only a flat fallback.
        val seiRelativeAltitude = freshDjiCamera?.let {
            (it.referenceAltitudeMeters ?: 0.0) + checkNotNull(it.relativeUpMeters)
        }
        val clueAlt = seiRelativeAltitude ?: nonDjiTelemetry?.altitudeMeters ?: waypointOrigin?.altitudeMeters ?: droneSpec.lastAlt
        // Capture time (drone clock); never the submission time.
        val clueTimestamp = captureTimeMs
        CTDebug(tag, "Snapshot bound designator=$designator capture=${binding.captureTimeSource} " +
            org.ncssar.rid2caltopo.data.ClueBindingText.formSummary(binding))
        val displayState = streamTelemetryDisplayState(
            streamDesignator = designator,
            pairedMappedId = droneSpec.mappedId,
            displayStateByDesignator = altitudeCoordinator.displayStateByDesignator
        )
        val headingSelection = selectClueHeading(
            djiCameraAzimuthDeg = capturedCamera?.azimuthDeg,
            djiVideoCourseDeg = capturedCamera?.courseDeg,
            telemetry = nonDjiTelemetry,
            derivedHeadingDeg = displayState?.derivedHeadingDeg,
            ridTrackDeg = droneSpec.lastPositionTelemetry?.aircraftTrackDeg,
        )
        val clueBearing = headingSelection.headingDeg
        val clueAglMeters = displayState?.aglFt?.div(METERS_TO_FEET)
        val clueAtoMeters = displayState?.atoFt?.div(METERS_TO_FEET)
        val projectionHeight = selectClueProjectionHeight(
            freshAglMeters = clueAglMeters?.takeUnless { displayState.aglStale },
            atoMeters = clueAtoMeters,
            validatedDjiRelativeUpMeters = freshDjiCamera?.relativeUpMeters,
        )
        val capturedGimbalAngle = capturedCamera?.tiltDeg?.takeIf { it.isFinite() }
        // A manual angle is required when no frame-associated camera sample exists.
        val clueGimbalAngle = capturedGimbalAngle ?: DEFAULT_CLUE_GIMBAL_ANGLE_DEG
        val projectionStartedAtMs = System.currentTimeMillis()
        val projectedLocation = projectClueLocation(
            droneLat = clueLat,
            droneLng = clueLng,
            droneAlt = clueAlt,
            headingDeg = clueBearing,
            aglMeters = projectionHeight?.meters,
            gimbalAngleDeg = clueGimbalAngle,
        )
        logSnapshotIfSlow("projection", System.currentTimeMillis() - projectionStartedAtMs)
        CTDebug(tag, String.format(
            Locale.US,
            "onSnapshotCaptured(%s): projection inputs source=%s droneAlt=%.1f bearingDeg=%s aglM=%s gimbalDeg=%s projectedAlt=%.1f",
            designator,
            when {
                freshDjiCamera?.latitudeDeg != null -> "dji-sei-position"
                nonDjiTelemetry?.latitude != null -> "stream"
                else -> "rid"
            },
            clueAlt,
            clueBearing?.let { String.format(Locale.US, "%.1f", it) } ?: "null",
            clueAglMeters?.let { String.format(Locale.US, "%.1f", it) } ?: "null",
            String.format(Locale.US, "%.1f", clueGimbalAngle),
            projectedLocation.alt,
        ))
        val summaryStartedAtMs = System.currentTimeMillis()
        val summary = buildTelemetrySummary(
            designator,
            droneSpec,
            telemetry,
            coordinateDisplayFormat,
            freshDjiCamera,
        )
        logSnapshotIfSlow("buildTelemetrySummary", System.currentTimeMillis() - summaryStartedAtMs)

        _pendingClue.value = PendingClue(
            droneSpec = droneSpec,
            designator = designator,
            droneLat = clueLat,
            droneLng = clueLng,
            droneAlt = clueAlt,
            lat = projectedLocation.lat,
            lng = projectedLocation.lng,
            alt = projectedLocation.alt,
            headingDeg = clueBearing,
            headingSourceLabel = headingSelection.sourceLabel,
            aglMeters = clueAglMeters,
            atoMeters = clueAtoMeters,
            projectionHeightMeters = projectionHeight?.meters,
            projectionHeightSourceLabel = projectionHeight?.sourceLabel,
            terrainReferenceLatitude = freshDjiCamera?.referenceLatitudeDeg,
            terrainReferenceLongitude = freshDjiCamera?.referenceLongitudeDeg,
            seiRelativeUpMeters = freshDjiCamera?.relativeUpMeters,
            demAltitudeReference = if (freshDjiCamera == null && nonDjiTelemetry == null)
                altitudeCoordinator.clueDemAltitudeReference(droneSpec.remoteId) else null,
            gimbalAngleDeg = clueGimbalAngle,
            gimbalAngleConfirmed = capturedGimbalAngle != null,
            timestamp = clueTimestamp,
            bitmap = bitmap,
            preview = null,
            title = "",
            description = buildClueDescriptionTemplate(clueTimestamp, pilot = droneSpec.owner),
            showCrosshairCoordinates = designator in crosshairReadoutStreams && freshDjiCamera != null,
            streamTelemetrySummary = summary,
            aircraftPositionSourceLabel = when {
                freshDjiCamera?.latitudeDeg != null -> "DJI SEI local displacement"
                nonDjiTelemetry?.latitude != null -> "stream"
                waypointOrigin != null -> "bound waypoint"
                else -> "RID"
            },
            binding = binding,
            ignoredFlightPrompt = isFlightIgnored(droneSpec),
        )
        android.util.Log.i(
            tag,
            "Clue capture stage=form-open elapsedMs=${System.currentTimeMillis() - startedAtMs} " +
                "designator=$designator imageReady=bitmap demRef=${_pendingClue.value?.demAltitudeReference != null}"
        )
        android.util.Log.i(
            tag,
            clueProjectionMethodLogLine(
                clueLat = projectedLocation.lat,
                clueLng = projectedLocation.lng,
                droneLat = clueLat,
                droneLng = clueLng,
                gimbalPitchDeg = clueGimbalAngle,
                gimbalYawDeg = clueBearing,
                terrainProjectionApplied = false,
                demSource = null,
                tileHit = false,
            ) + " stage=form-open-flat"
        )
        if (isFlightIgnored(droneSpec)) CTDebug(tag, "Clue captured on an ignored flight remoteId=${droneSpec.remoteId}; asking to publish it")
        startPendingBindingRefresh()

        // SEI pitch is authoritative: project once immediately. Manual pitch waits for form commit.
        if (capturedGimbalAngle != null) {
            android.util.Log.i(
                tag,
                String.format(
                    Locale.US,
                    "Clue gimbal committed designator=%s gimbalSource=sei pitch=%.1f",
                    designator,
                    clueGimbalAngle,
                ),
            )
            // ~300 ms local S1M try off main before the unbounded async refine. Flat only if tiles miss/timeout.
            requestDemClueProjectionRefresh(designator, bindTimeoutMs = CLUE_BIND_TERRAIN_TIMEOUT_MS)
        }

        viewModelScope.launch(Dispatchers.Default) {
            val width = 600
            val height = (width * bitmap.height / bitmap.width)
            val preview = bitmap.scale(width, height)

            withContext(Dispatchers.Main) {
                val clue = _pendingClue.value
                if (clue != null && clue.designator == designator && clue.timestamp == clueTimestamp) {
                    _pendingClue.value = clue.copy(
                        bitmap = bitmap,
                        preview = preview,
                    )
                }
            }
        }

        CTDebug(tag, "onSnapshotCaptured(${designator}): clue started for ${bitmap.width}x${bitmap.height} snapshot.")
        logSnapshotIfSlow("total", System.currentTimeMillis() - startedAtMs)
    }

    fun updateClueTitle(title: String) {
        if (clueSaveInProgress) return
        _pendingClue.value = _pendingClue.value?.copy(title = title)
    }

    fun updateClueDescription(description: String) {
        if (clueSaveInProgress) return
        _pendingClue.value = _pendingClue.value?.copy(description = description)
    }

    // Rendering and info-window callbacks only consult prepared memory snapshots.
    fun clueShareImagePath(id: String): String? = localClueSnapshotsById[id]?.fullImagePath

    fun clueShareText(id: String): String? = localClueRecordsById[id]?.let {
        org.ncssar.rid2caltopo.video.clueShareReport(it, coordinateDisplayFormat)
    }

    fun clueSnapshotForId(id: String): ClueSnapshotRef? = localClueSnapshotsById[id]

    fun clueSnapshotForTitle(title: String): ClueSnapshotRef? =
        clueSnapshotForTitle(clueSnapshotRefsByTitle, title)

    private fun registerClueSnapshot(
        title: String,
        fullImage: Bitmap?,
        preview: Bitmap?,
        fullImagePath: String? = null,
    ): ClueSnapshotRef? {
        val image = fullImage ?: preview
        val thumbnail = makeClueSnapshotThumbnail(preview ?: fullImage)
        return registerClueSnapshotByTitle(
            snapshots = clueSnapshotRefsByTitle,
            title = title,
            thumbnail = thumbnail,
            fullImage = image,
            fullImagePath = fullImagePath,
        )
    }

    private fun currentLocalClueMapKey(): String {
        val mapId = CaltopoMap.GetMapId().trim()
        if (mapId.isNotEmpty()) return "map:$mapId"
        // A display name such as Training is not a destination map. Pending clues
        // saved as unassigned must survive hydration in this same local view.
        return "unassigned"
    }

    private var clueHydrationJob: kotlinx.coroutines.Job? = null

    private fun hydrateLocalClues(mapKey: String) {
        clueHydrationJob?.cancel()
        val generation = ++clueHydrationGeneration
        clueHydrationJob = viewModelScope.launch {
            val prepareBusy = org.ncssar.rid2caltopo.storage.OperationalStorage.cluesPrepareInProgress()
            val loaded = clueStorage {
                val workerContext = kotlinx.coroutines.currentCoroutineContext()
                clueDiskMutex.withLock {
                    // Display every local clue regardless of the connected map (no CalTopo calls);
                    // only the pending-upload list below stays scoped to mapKey.
                    localClueStore.allRecords().sortedByDescending { it.createdAtMs }.map { record ->
                        workerContext.ensureActive()
                        record to ClueSnapshotRef(record.title, localClueStore.loadThumbnail(record), null,
                            localClueStore.imageFile(record).absolutePath)
                    }
                }
            }
            .getOrElse { error ->
                CTError(tag, "Local clues remain on disk; loading will retry", Exception(error))
                return@launch
            }
            if (generation != clueHydrationGeneration || mapKey != currentLocalClueMapKey()) return@launch
            // Drop user-deleted ids even if a stale prepare/merge briefly resurrects them.
            val deletedIds = clueStorage {
                clueDiskMutex.withLock { localClueStore.userDeletedIds() }
            }.getOrDefault(emptySet())
            val filtered = loaded.filter { (record, _) -> record.id !in deletedIds }
            if (deletedIds.isNotEmpty()) {
                deletedIds.forEach { id ->
                    removeLocalMapMarkerById(localMapMarkers, id)
                    localClueRecordsById.remove(id)
                    localClueSnapshotsById.remove(id)
                }
                _pendingClueUploads.value = _pendingClueUploads.value.filter { it.id !in deletedIds }
            }
            val observedPrevious = localMapMarkers.size
            if (!org.ncssar.rid2caltopo.storage.ClueIndexObservation.shouldPublish(
                    previousCount = observedPrevious,
                    newCount = filtered.size,
                    prepareInProgress = prepareBusy,
                )
            ) {
                CTDebug(
                    tag,
                    "Keeping ${observedPrevious} local clue(s) for $mapKey during storage prepare (read=${filtered.size})",
                )
                return@launch
            }
            localMapMarkers.clear()
            clueSnapshotRefsByTitle.clear()
            localClueRecordsById.clear()
            localClueSnapshotsById.clear()
            filtered.forEach { (record, snapshot) ->
                localMapMarkers.add(record.toLocalMapMarker())
                localClueRecordsById[record.id] = record
                localClueSnapshotsById[record.id] = snapshot
                clueSnapshotRefsByTitle[record.title.trim()] = snapshot
            }
            val connectedMapName = _mapName.value.orEmpty()
            val credential = publicationTeamId().let {
                if (it.startsWith("personal:")) "Personal" else "Team"
            }
            // Pending across ALL maps (including photo-missing). Local-only / Don't Publish never listed.
            val markerRows = filtered
                .map { it.first }
                .filter {
                    it.publishToCaltopo &&
                        !it.caltopoRemotelyDeleted &&
                        !it.uploadConfirmed() &&
                        (it.uploadState == "pending" || it.uploadState == "uploading" || it.uploadState == "failed")
                }
                .sortedByDescending { it.createdAtMs }
                .map {
                    it.toPendingClueUploadRow(
                        connectedMapName = connectedMapName,
                        credentialProfile = credential,
                    )
                }
            val markerIds = markerRows.map { it.id }.toSet()
            val ringRows = accuracyRingRows(filtered.map { it.first }, connectedMapName, credential)
                .filter { it.id !in markerIds }
            _pendingClueUploads.value = (markerRows + ringRows).sortedByDescending { it.createdAtMs }
            activeLocalClueMapKey = mapKey
            CTDebug(tag, "Loaded ${localMapMarkers.size} local clue(s) for $mapKey")
        }
    }

    private val _pendingClueActionFeedback = mutableStateOf<String?>(null)
    val pendingClueActionFeedback: String? by _pendingClueActionFeedback
    private val permanentClueFailureStreak =
        java.util.concurrent.ConcurrentHashMap<String, Pair<String, Int>>()
    /** Missing-photo ERROR is logged once per clue id until Retry clears it. */
    private val missingCluePhotoLogged = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Clears backoff and wakes pending uploads immediately (not throttled). */
    fun retryPendingClueUploadsNow() {
        _pendingClueActionFeedback.value = "Retrying…"
        for (row in _pendingClueUploads.value) {
            clueUploadBackoff.reset(row.id)
            clueUploadBackoff.markDelayedUntil(row.id, 0L)
            clueUploadBackoff.reset(BtrxAccuracyRing.backoffKey(row.id))
            clueUploadBackoff.markDelayedUntil(BtrxAccuracyRing.backoffKey(row.id), 0L)
            permanentClueFailureStreak.remove(row.id)
            missingCluePhotoLogged.remove(row.id)
        }
        viewModelScope.launch {
            // Operator Retry clears terminal photo-missing / needs-attention so recovery can run again,
            // and allows one more published-parts re-verify for this map connect.
            clueReverifySessionKey = null
            clueStorage {
                clueDiskMutex.withLock {
                    val retryIds = _pendingClueUploads.value.map { it.id }.toMutableSet()
                    localClueStore.allRecords()
                        .filter { it.uploadState == "published" && it.caltopoPartsReconciled }
                        .forEach { retryIds.add(it.id) }
                    localClueStore.clearPartsReconciledForRetry(retryIds)
                    for (row in _pendingClueUploads.value) {
                        val record = localClueStore.record(row.id) ?: continue
                        if (org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.stopsAutoRetry(record.lastUploadError)) {
                            localClueStore.recordUploadResult(record.id, false, "", terminal = false)
                        }
                    }
                }
            }
            hydrateLocalClues(currentLocalClueMapKey())
            retryPendingClues()
            delay(2_000)
            _pendingClueActionFeedback.value = when {
                pendingClueUploadCount == 0 -> "Uploaded"
                else -> _pendingClueUploads.value.firstOrNull()?.lastErrorPlain
            }
        }
    }

    /** Upload as a brand-new CalTopo marker; local record id and photo stay. Marker-only when photo missing. */
    fun uploadPendingClueAsNewMarker(id: String) {
        _pendingClueActionFeedback.value = "Retrying…"
        viewModelScope.launch {
            clueUploadBackoff.reset(id)
            clueUploadBackoff.markDelayedUntil(id, 0L)
            permanentClueFailureStreak.remove(id)
            missingCluePhotoLogged.remove(id)
            val mediaId = java.util.UUID.randomUUID().toString()
            val linkId = java.util.UUID.randomUUID().toString()
            // New marker id: persist as media/link regeneration plus a marker-id override in media slot
            // is insufficient — rewrite the record id used for CalTopo by saving a publish override.
            val photoMissing = clueStorage {
                clueDiskMutex.withLock {
                    localClueStore.markUploadAsNewMarker(id, mediaId, linkId)
                    val record = localClueStore.record(id)
                    record != null && (
                        org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.isPhotoMissing(record.lastUploadError) ||
                            !localClueStore.imageFile(record).isFile
                        )
                }
            }.getOrDefault(false)
            hydrateLocalClues(currentLocalClueMapKey())
            if (photoMissing) {
                // Clear terminal Photo missing so handleMissingCluePhoto can upload marker-only.
                clueStorage {
                    clueDiskMutex.withLock {
                        localClueStore.recordUploadResult(id, false, "", terminal = false)
                        localClueStore.record(id)?.let { latest ->
                            if (!org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.descriptionNotesLostPhoto(latest.description)) {
                                localClueStore.update(
                                    listOf(
                                        latest.copy(
                                            description = org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy
                                                .descriptionWithLostPhotoNote(latest.description),
                                            uploadState = "pending",
                                            lastUploadError = "",
                                        ),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            retryPendingClues()
        }
    }

    /** Stop auto-upload; keep the local photo (Don't Publish / keep-local path). */
    fun dismissPendingClueKeepLocal(id: String) {
        viewModelScope.launch {
            clueUploadBackoff.reset(id)
            permanentClueFailureStreak.remove(id)
            clueStorage {
                clueDiskMutex.withLock {
                    localClueStore.markLocalOnly(id)
                }
            }
            hydrateLocalClues(currentLocalClueMapKey())
        }
    }

    /** Permanent discard from the pending sheet; tombstone survives restart. */
    fun discardPendingClue(id: String) {
        viewModelScope.launch {
            clueUploadBackoff.reset(id)
            permanentClueFailureStreak.remove(id)
            missingCluePhotoLogged.remove(id)
            clueStorage {
                clueDiskMutex.withLock {
                    localClueStore.delete(id)
                }
            }
            removeLocalMapMarkerById(localMapMarkers, id)
            localClueRecordsById.remove(id)
            localClueSnapshotsById.remove(id)
            _pendingClueUploads.value = _pendingClueUploads.value.filter { it.id != id }
            hydrateLocalClues(currentLocalClueMapKey())
        }
    }

    private data class ClueSaveContext(
        val personalDestination: Pair<String, String>?,
        val fallbackMapKey: String,
        val fallbackTeam: String,
        val format: CoordinateDisplayFormat,
        val acceptedDestination: Pair<String, String>? = null,
    )

    /** Same identity stored at Submit and used to find that clue after the map connects. */
    private fun publicationTeamId(): String = org.ncssar.rid2caltopo.data.CluePublicationIdentity.publicationTeamId()

    private fun captureClueSaveContext(): ClueSaveContext {
        val personal = org.ncssar.rid2caltopo.data.CaltopoPersonalSession.capture("")
        val teamId = publicationTeamId()
        val personalMapId = personal?.mapID?.trim().orEmpty()
        return ClueSaveContext(
            if (personal != null && personalMapId.isNotEmpty() && teamId.isNotBlank()) personalMapId to teamId else null,
            currentLocalClueMapKey(),
            teamId,
            coordinateDisplayFormat,
        )
    }

    private suspend fun freezeClueDestination(
        context: ClueSaveContext, clue: PendingClue, publish: Boolean,
    ): ClueSaveContext = withContext(Dispatchers.IO) {
        // A connected map publishes immediately. Awaiting-map review is only for clues
        // saved while no map is connected.
        val connectedMapId = context.fallbackMapKey.removePrefix("map:")
            .takeIf { context.fallbackMapKey.startsWith("map:") && it.isNotBlank() }
        val connected = context.personalDestination
            ?: connectedMapId?.takeIf { context.fallbackTeam.isNotBlank() }?.let { it to context.fallbackTeam }
        val flightId = clue.binding?.flightId
        val destination = if (!publish) null
        else connected ?: (flightId?.takeIf { org.ncssar.rid2caltopo.data.AwaitingMapFlights.hasEntry(it) }
            ?.let { org.ncssar.rid2caltopo.data.AwaitingMapFlights.clueDestinationForFlight(it) }
            ?: org.ncssar.rid2caltopo.data.AwaitingMapFlights.clueDestination(clue.droneSpec.remoteId))
        context.copy(acceptedDestination = destination)
    }

    private suspend fun persistClueLocally(clue: PendingClue, title: String, description: String,
                                         publish: Boolean, context: ClueSaveContext): AndroidClueRecord? {
        val source = clue.bitmap ?: run {
            CaltopoClient.ShowToast("Clue image is not ready; local copy was not saved.")
            return null
        }
        val startedAt = android.os.SystemClock.elapsedRealtime()
        return try {
            org.ncssar.rid2caltopo.video.CrosshairPreferences.load(getApplication())
            val coordinates = if (clue.showCrosshairCoordinates)
                org.ncssar.rid2caltopo.video.CoordinateFormatter.format(clue.lat, clue.lng, context.format) else null
            // Stamp off the disk mutex with a hard timeout; fall back to the capture bitmap.
            val stampStarted = android.os.SystemClock.elapsedRealtime()
            val bitmap = withContext(Dispatchers.Default) {
                kotlinx.coroutines.withTimeoutOrNull(400L) {
                    org.ncssar.rid2caltopo.video.stampClueCrosshair(source, coordinates)
                } ?: source.also {
                    CTDebug(tag, "Clue save stage=image-stamp-timeout elapsedMs=${android.os.SystemClock.elapsedRealtime() - stampStarted}")
                }
            }
            CTDebug(tag, "Clue save stage=image-prepared elapsedMs=${android.os.SystemClock.elapsedRealtime() - startedAt}")
            val (record, prepared) = withContext(Dispatchers.IO) {
                clueDiskMutex.withLock {
                    CTDebug(tag, "Clue save stage=worker-ready elapsedMs=${android.os.SystemClock.elapsedRealtime() - startedAt}")
                    // Flight ownership is fixed by the submit-time binding; fallback
                    // credentials/map are captured before dispatch, not read later from UI state.
                    val destination = context.acceptedDestination
                    val destinationMapKey = destination?.first?.let { if (it.isBlank()) "unassigned" else "map:$it" } ?: context.fallbackMapKey
                    val connectedTitle = _mapName.value.orEmpty().trim()
                    val destinationId = destinationMapKey.removePrefix("map:")
                    val mapTitleForRecord = when {
                        !publish -> ""
                        connectedTitle.isNotEmpty() &&
                            (destination == null || destination.first == destinationId ||
                                context.fallbackMapKey == destinationMapKey) -> connectedTitle
                        else -> ""
                    }
                    val record = localClueStore.save(
                        mapKey = destinationMapKey, lat = clue.lat, lng = clue.lng, alt = clue.alt,
                        title = title, description = description, createdAtMs = clue.timestamp,
                        sourceDesignator = clue.designator, bitmap = bitmap, publishToCaltopo = publish,
                        destinationTeamId = destination?.second ?: context.fallbackTeam,
                        destinationMapTitle = mapTitleForRecord,
                        binding = clue.binding,
                    )
                    CTDebug(tag, "Clue save stage=durable id=${record.id} elapsedMs=${android.os.SystemClock.elapsedRealtime() - startedAt}")
                    record to ClueSnapshotRef(record.title, makeClueSnapshotThumbnail(bitmap), bitmap,
                        localClueStore.imageFile(record).absolutePath)
                }
            }
            // Always display a saved clue, whichever map key it was filed under.
            ++clueHydrationGeneration
            localClueRecordsById[record.id] = record
            localClueSnapshotsById[record.id] = prepared
            clueSnapshotRefsByTitle[record.title.trim()] = prepared
            localMapMarkers.add(record.toLocalMapMarker())
            CTDebug(tag, "Clue saved id=${record.id} " +
                (record.binding?.let { org.ncssar.rid2caltopo.data.ClueBindingText.formSummary(it) } ?: "no binding"))
            scheduleArchiveRewrite(record)
            record
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: IllegalArgumentException) {
            if (error.message == AndroidClueStore.NO_FLIGHT_MESSAGE) {
                CTWarn(tag, "Clue save refused: no flight binding")
                CaltopoClient.ShowToast("Clue needs a flight; it was not saved or submitted.")
            } else {
                CTError(tag, "Unable to save local clue copy", error)
                CaltopoClient.ShowToast("Clue could not be saved locally; it was not submitted.")
            }
            null
        } catch (error: Exception) {
            CTError(tag, "Unable to save local clue copy", error)
            CaltopoClient.ShowToast("Clue could not be saved locally; it was not submitted.")
            null
        }
    }

    private fun makeClueSnapshotThumbnail(bitmap: Bitmap?): Bitmap? {
        if (bitmap == null) return null
        val maxSide = 180
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxSide) return bitmap
        val scaleFactor = maxSide.toFloat() / longest.toFloat()
        val width = (bitmap.width * scaleFactor).toInt().coerceAtLeast(1)
        val height = (bitmap.height * scaleFactor).toInt().coerceAtLeast(1)
        return bitmap.scale(width, height)
    }

    fun updateClueGimbalAngle(gimbalAngleDeg: Double) {
        if (clueSaveInProgress) return
        val clamped = clampClueGimbalPitchDeg(gimbalAngleDeg)
        if (!clamped.isFinite()) return
        _pendingClue.value = _pendingClue.value?.let { clue ->
            val knownGround = clue.knownDemGroundMeters
                ?: clue.alt.takeIf { clue.terrainProjectionApplied || clue.demSource != null }
            val projection = projectClueLocation(
                droneLat = clue.droneLat,
                droneLng = clue.droneLng,
                droneAlt = clue.droneAlt,
                headingDeg = clue.headingDeg,
                aglMeters = clue.projectionHeightMeters,
                gimbalAngleDeg = clamped,
                knownGroundElevationMeters = knownGround,
            )
            CTDebug(tag, String.format(
                Locale.US,
                "updateClueGimbalAngle(): designator=%s bearingDeg=%s aglM=%s gimbalDeg=%.1f projectedAlt=%.1f knownDemGround=%s",
                clue.designator,
                clue.headingDeg?.let { String.format(Locale.US, "%.1f", it) } ?: "null",
                clue.projectionHeightMeters?.let { String.format(Locale.US, "%.1f", it) } ?: "null",
                clamped,
                projection.alt,
                knownGround?.let { String.format(Locale.US, "%.1f", it) } ?: "null",
            ))
            android.util.Log.i(
                tag,
                String.format(
                    Locale.US,
                    "Clue gimbal committed designator=%s gimbalSource=manual pitch=%.1f",
                    clue.designator,
                    clamped,
                ),
            )
            clue.copy(
                lat = projection.lat,
                lng = projection.lng,
                alt = projection.alt,
                gimbalAngleDeg = clamped,
                gimbalAngleConfirmed = true,
                terrainProjectionApplied = false,
                demSource = null,
                demResolutionMeters = null,
                demSampleStale = false,
                knownDemGroundMeters = knownGround,
            )
        }?.also {
            // Commit-only: one DEM walk per accepted pitch (no slider debounce).
            requestDemClueProjectionRefresh(it.designator)
        }
    }

    fun updateClueCameraHeading(headingDeg: Double) {
        if (clueSaveInProgress) return
        val normalizedHeading = normalizeClueHeading(headingDeg) ?: return
        _pendingClue.value = _pendingClue.value?.let { clue ->
            val knownGround = clue.knownDemGroundMeters
                ?: clue.alt.takeIf { clue.terrainProjectionApplied || clue.demSource != null }
            val projection = projectClueLocation(
                droneLat = clue.droneLat,
                droneLng = clue.droneLng,
                droneAlt = clue.droneAlt,
                headingDeg = normalizedHeading,
                aglMeters = clue.projectionHeightMeters,
                gimbalAngleDeg = clue.gimbalAngleDeg,
                knownGroundElevationMeters = knownGround,
            )
            clue.copy(
                lat = projection.lat,
                lng = projection.lng,
                alt = projection.alt,
                headingDeg = normalizedHeading,
                headingSourceLabel = "Operator adjusted",
                terrainProjectionApplied = false,
                demSource = null,
                demResolutionMeters = null,
                demSampleStale = false,
                knownDemGroundMeters = knownGround,
            )
        }?.also { updated ->
            // Terrain only after SEI pitch or a committed manual pitch.
            if (updated.gimbalAngleConfirmed) {
                requestDemClueProjectionRefresh(updated.designator)
            }
        }
    }

    private val clueUploadStartedAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val clueUploadAttemptCounts = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
    private val clueUploadStaleAfterMs = 180_000L
    private val clueRetryLoggedAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val clueUploadBackoff = org.ncssar.rid2caltopo.data.ClueUploadBackoffTable()
    /** Folder the clue marker was sent with, or landed in after the move. Blank means settled with none. */
    private val settledClueFolders = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val loggedAccuracyRingSkips = HashSet<String>()

    private fun logAccuracyRingSkip(clueId: String, reason: String) {
        if (!loggedAccuracyRingSkips.add("$clueId|$reason")) return
        android.util.Log.i(tag, org.ncssar.rid2caltopo.btrx.BtrxAccuracyRing.ringSkipped(clueId, reason))
    }
    private var clueUploadOwner: kotlinx.coroutines.Job? = null
    private val clueUploadWakeRequested = java.util.concurrent.atomic.AtomicBoolean(false)
    /** One auto re-verify pass per map+team connect; Retry clears this. */
    private var clueReverifySessionKey: String? = null
    private val maxConcurrentClueUploads = 3

    /** Default logging is Debug. Info is Ludicrous, so skip lines must not use CTInfo. */
    private fun logClueRetry(reason: String, message: String, warn: Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        val previous = clueRetryLoggedAtMs[reason]
        if (previous != null && now - previous < 60_000L) return
        clueRetryLoggedAtMs[reason] = now
        if (warn) CTWarn(tag, message) else CTDebug(tag, message)
    }

    private fun endClueUpload(id: String) {
        clueUploadStartedAtMs.remove(id)
    }

    private fun beginClueUpload(id: String): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val startedAt = clueUploadStartedAtMs.putIfAbsent(id, now)
        if (startedAt == null) {
            viewModelScope.launch(Dispatchers.IO) {
                clueStorage {
                    clueDiskMutex.withLock { localClueStore.markUploading(id) }
                }.onSuccess {
                    hydrateLocalClues(currentLocalClueMapKey())
                }
            }
            return true
        }
        if (now - startedAt < clueUploadStaleAfterMs) return false
        if (!clueUploadStartedAtMs.replace(id, startedAt, now)) return false
        CTWarn(tag, "retryPendingClues: cleared stale in-flight clue id=$id ageMs=${now - startedAt}")
        return true
    }

    /**
     * One-shot published-parts re-verify for this map connect. Runs off the upload owner so
     * Submit never waits on ReconcileStoredPhoto of already-published clues.
     */
    private fun schedulePublishedClueReverifyOnce(mapId: String, teamId: String) {
        val key = "$mapId|$teamId"
        if (clueReverifySessionKey == key) return
        clueReverifySessionKey = key
        viewModelScope.launch(Dispatchers.IO) {
            val folderHint = CaltopoMap.GetFolderId()
            if (!folderHint.isNullOrBlank()) {
                reverifyRecentPublishedClues(mapId, teamId, folderHint)
            }
        }
    }

    /**
     * Confirmed clues with a pending accuracy ring, for the pending-uploads list.
     * The row uses the sidecar error. Coordinates stay in the sidecar.
     */
    private suspend fun accuracyRingRows(
        records: List<AndroidClueRecord>,
        connectedMapName: String,
        credential: String,
    ): List<PendingClueUploadRow> {
        val images = records.map { it to localClueStore.imageFile(it) }
        return withContext(Dispatchers.IO) {
            images.mapNotNull { (record, image) ->
                if (!record.publishToCaltopo || record.caltopoRemotelyDeleted || !record.uploadConfirmed()) {
                    return@mapNotNull null
                }
                val side = BtrxAccuracyRingFiles.read(image, record.id) ?: return@mapNotNull null
                if (side.state == BtrxAccuracyRing.PUBLISHED) return@mapNotNull null
                record.toPendingClueUploadRow(connectedMapName, credential).copy(
                    uploadAttempts = side.attempts,
                    lastErrorPlain = side.displayError(),
                    photoMissing = false,
                )
            }
        }
    }

    /**
     * Posts pending accuracy-ring Shapes for clues already confirmed on this map.
     * Same backoff table as clue markers, keyed per clue. Returns how long to wait when
     * every remaining ring is in backoff. Failures stay visible on the pending-uploads list.
     */
    private suspend fun drainAccuracyRings(mapId: String, teamId: String): Long = withContext(Dispatchers.IO) {
        val jobs = runCatching {
            localClueStore.allRecords().mapNotNull { record ->
                val image = localClueStore.imageFile(record)
                val request = BtrxAccuracyRingFiles.read(image, record.id) ?: return@mapNotNull null
                if (request.state == BtrxAccuracyRing.PUBLISHED) return@mapNotNull null
                if (!record.publishToCaltopo || record.caltopoRemotelyDeleted || localClueStore.isUserDeleted(record.id)) {
                    BtrxAccuracyRingFiles.delete(image, record.id)
                    return@mapNotNull null
                }
                if (!record.uploadConfirmed()) return@mapNotNull null
                if (record.mapKey != "map:$mapId") {
                    logAccuracyRingSkip(record.id, org.ncssar.rid2caltopo.btrx.BtrxAccuracyRing.SKIP_MAP)
                    return@mapNotNull null
                }
                if (!org.ncssar.rid2caltopo.data.CluePublicationIdentity.sameTeam(record.destinationTeamId, teamId)) {
                    logAccuracyRingSkip(record.id, org.ncssar.rid2caltopo.btrx.BtrxAccuracyRing.SKIP_TEAM)
                    return@mapNotNull null
                }
                Triple(record, image, request)
            }
        }.getOrElse { error ->
            CTWarn(tag, "Accuracy ring scan failed: ${error.javaClass.simpleName}")
            emptyList()
        }
        if (jobs.isEmpty()) return@withContext 0L
        val now = android.os.SystemClock.elapsedRealtime()
        var changed = false
        for (job in jobs) {
            val record = job.first
            val image = job.second
            val request = job.third
            val key = BtrxAccuracyRing.backoffKey(record.id)
            if (!clueUploadBackoff.isReady(key, now)) continue
            if (localClueStore.isUserDeleted(record.id)) {
                BtrxAccuracyRingFiles.delete(image, record.id)
                changed = true
                continue
            }
            try {
                val folder = settledClueFolders[record.id] ?: clueTrackFolderForSend()
                val clueTitle = BtrxAccuracyRing.clueTitleForRing(request.clueTitle, record.title)
                val label = BtrxAccuracyRing.mapLabel(request.labelName, clueTitle, record.title)
                val feature = BtrxAccuracyRing.feature(
                    request.ringId,
                    request.lat,
                    request.lon,
                    request.radiusM,
                    label,
                    clueTitle,
                    record.resolvedMarkerId(),
                    folder,
                )
                val result = org.ncssar.rid2caltopo.data.CaltopoSession.PostAccuracyRing(
                    mapId, teamId, request.ringId, feature,
                )
                if (result.success()) {
                    if (localClueStore.isUserDeleted(record.id)) {
                        BtrxAccuracyRingFiles.delete(image, record.id)
                    } else {
                        BtrxAccuracyRingFiles.write(
                            image,
                            request.copy(state = BtrxAccuracyRing.PUBLISHED, lastError = ""),
                        )
                    }
                    clueUploadBackoff.reset(key)
                    changed = true
                    android.util.Log.i(
                        tag,
                        "Accuracy ring upload success id=${record.id} ring=${request.ringId} status=${result.responseCode} radiusM=${request.radiusM}",
                    )
                } else {
                    val text = BtrxAccuracyRing.failureText(result.responseCode)
                    BtrxAccuracyRingFiles.write(
                        image,
                        request.copy(
                            state = BtrxAccuracyRing.PENDING,
                            lastError = text,
                            attempts = request.attempts + 1,
                        ),
                    )
                    val delayMs = clueUploadBackoff.nextDelayMs(key)
                    clueUploadBackoff.markDelayedUntil(key, android.os.SystemClock.elapsedRealtime() + delayMs)
                    changed = true
                    android.util.Log.w(
                        tag,
                        "Accuracy ring upload failed id=${record.id} ring=${request.ringId} status=${result.responseCode} radiusM=${request.radiusM} retry=${delayMs / 1000}s",
                    )
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val delayMs = clueUploadBackoff.nextDelayMs(key)
                clueUploadBackoff.markDelayedUntil(key, android.os.SystemClock.elapsedRealtime() + delayMs)
                runCatching {
                    BtrxAccuracyRingFiles.write(
                        image,
                        request.copy(
                            state = BtrxAccuracyRing.PENDING,
                            lastError = BtrxAccuracyRing.failureText(0),
                            attempts = request.attempts + 1,
                        ),
                    )
                }
                changed = true
                android.util.Log.w(
                    tag,
                    "Accuracy ring upload failed id=${record.id} ring=${request.ringId} status=0 radiusM=${request.radiusM} retry=${delayMs / 1000}s error=${error.javaClass.simpleName}",
                )
            }
        }
        if (changed) hydrateLocalClues(currentLocalClueMapKey())
        val still = jobs.mapNotNull { job ->
            val latest = BtrxAccuracyRingFiles.read(job.second, job.first.id) ?: return@mapNotNull null
            if (latest.state == BtrxAccuracyRing.PUBLISHED) null else BtrxAccuracyRing.backoffKey(job.first.id)
        }
        if (still.isEmpty()) return@withContext 0L
        val after = android.os.SystemClock.elapsedRealtime()
        val wakeAt = still.minOf { clueUploadBackoff.readyAt(it) }
        if (wakeAt <= after) return@withContext 0L
        (wakeAt - after).coerceIn(50L, 60_000L)
    }

    private fun retryPendingClues() {
        val status = CaltopoMap.GetMapStatus()
        if (status != mapStatus.up) {
            logClueRetry("map-not-up", "retryPendingClues: skip reason=map-not-up status=$status")
            return
        }
        if (!org.ncssar.rid2caltopo.data.CaltopoNetworkReachability.hasValidatedInternet()) {
            logClueRetry("deferred-offline", "retryPendingClues: deferred offline")
            return
        }
        val mapId = CaltopoMap.GetMapId().trim()
        if (mapId.isEmpty()) {
            logClueRetry("map-id-blank", "retryPendingClues: skip reason=map-id-blank")
            return
        }
        val teamId = publicationTeamId()
        if (teamId.isBlank()) {
            logClueRetry("publication-team-blank", "retryPendingClues: skip reason=publication-team-blank")
            return
        }
        // Submit and periodic wakes always set the flag first. An active owner with real
        // in-flight ids logs those ids; an owner with ids={} must not claim upload-in-flight.
        clueUploadWakeRequested.set(true)
        val wake = org.ncssar.rid2caltopo.data.ClueUploadWakeGate.decide(
            ownerActive = clueUploadOwner?.isActive == true,
            inFlightIds = clueUploadStartedAtMs.keys,
        )
        wake.skipLogIds?.let { ids ->
            logClueRetry(
                "upload-in-flight",
                "retryPendingClues: skip reason=upload-in-flight ids=$ids",
            )
            return
        }
        if (!wake.startOwner) return
        val mapKey = currentLocalClueMapKey()
        clueUploadOwner = viewModelScope.launch {
            val owner = coroutineContext[kotlinx.coroutines.Job]
            try {
                // Re-verify published parts in parallel — never ahead of pending Submit uploads.
                schedulePublishedClueReverifyOnce(mapId, teamId)
                while (isActive) {
                    clueUploadWakeRequested.set(false)
                    if (CaltopoMap.GetMapStatus() != mapStatus.up || CaltopoMap.GetMapId().trim() != mapId) {
                        logClueRetry("map-not-up", "retryPendingClues: skip reason=map-not-up status=${CaltopoMap.GetMapStatus()}")
                        return@launch
                    }
                    if (publicationTeamId() != teamId) {
                        logClueRetry("publication-team-blank", "retryPendingClues: skip reason=publication-team-changed")
                        return@launch
                    }
                    val (pending, visibleIds, pendingSummary) = clueStorage {
                        clueDiskMutex.withLock {
                            Triple(
                                localClueStore.pendingForMap(mapId, teamId),
                                localClueStore.allRecords().map { it.id }.toSet(),
                                localClueStore.pendingPublishSummary(),
                            )
                        }
                    }.getOrElse { error ->
                        CTError(tag, "retryPendingClues: skip reason=storage-unavailable", Exception(error))
                        return@launch
                    }
                    if (mapKey != currentLocalClueMapKey()) {
                        logClueRetry("map-changed", "retryPendingClues: skip reason=map-changed")
                        return@launch
                    }
                    if (visibleIds != localMapMarkers.map { it.id }.toSet()) hydrateLocalClues(mapKey)
                    val ringWaitMs = drainAccuracyRings(mapId, teamId)
                    if (pending.isEmpty()) {
                        // Geometry edits deferred while upload was in flight, or failed edits.
                        flushPendingPublishedClueTerrainEdits(mapKey)
                        if (clueUploadWakeRequested.get()) continue
                        if (ringWaitMs > 0L) {
                            kotlinx.coroutines.delay(ringWaitMs)
                            continue
                        }
                        clueUploadBackoff.clearAll()
                        val queryTeam = org.ncssar.rid2caltopo.data.CluePublicationIdentity.normalizeTeamId(teamId)
                        val message = "retryPendingClues: skip reason=no-matching-pending queryMap=map:$mapId queryTeam=$queryTeam pending=$pendingSummary"
                        logClueRetry("no-matching-pending", message, warn = pendingSummary != "none")
                        return@launch
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    val slots = (maxConcurrentClueUploads - clueUploadStartedAtMs.size).coerceAtLeast(0)
                    val ready = pending
                        .filter { clueUploadBackoff.isReady(it.id, now) && !clueUploadStartedAtMs.containsKey(it.id) }
                        .sortedByDescending { it.createdAtMs }
                        .take(slots)
                    if (ready.isEmpty()) {
                        if (clueUploadStartedAtMs.isNotEmpty()) {
                            kotlinx.coroutines.delay(200L)
                            continue
                        }
                        val wakeAt = pending.minOf { clueUploadBackoff.readyAt(it.id) }
                        val waitMs = (wakeAt - now).coerceAtLeast(50L).coerceAtMost(60_000L)
                        kotlinx.coroutines.delay(waitMs)
                        continue
                    }
                    val batch = ready.mapNotNull { record ->
                        if (!beginClueUpload(record.id)) {
                            logClueRetry(
                                "already-in-flight:${record.id}",
                                "retryPendingClues: skip reason=already-in-flight id=${record.id}",
                            )
                            return@mapNotNull null
                        }
                        logClueRetry(
                            "uploading:${record.id}",
                            "retryPendingClues: uploading id=${record.id} mapId=$mapId teamId=$teamId",
                        )
                        async(Dispatchers.IO) { uploadPendingClue(mapId, teamId, record) }
                    }
                    if (batch.isEmpty()) {
                        kotlinx.coroutines.delay(50L)
                        continue
                    }
                    batch.awaitAll()
                }
            } finally {
                if (clueUploadOwner === owner) clueUploadOwner = null
            }
        }
    }

    private suspend fun uploadPendingClue(
        mapId: String,
        teamId: String,
        record: AndroidClueRecord,
    ) {
        if (localClueStore.isUserDeleted(record.id)) {
            endClueUpload(record.id)
            return
        }
        if (record.uploadConfirmed() || record.caltopoRemotelyDeleted) {
            android.util.Log.i(
                tag,
                "Clue upload skipped confirmed/remotely-deleted id=${record.id}",
            )
            endClueUpload(record.id)
            return
        }
        val attempt = clueUploadAttemptCounts
            .getOrPut(record.id) { java.util.concurrent.atomic.AtomicInteger(0) }
            .incrementAndGet()
        val attemptStartedAt = android.os.SystemClock.elapsedRealtime()
        try {
            val jpeg = loadClueJpegForUpload(record) ?: run {
                handleMissingCluePhoto(mapId, teamId, record)
                return
            }
            val submitDeadlineSeconds =
                org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.submitDeadlineSeconds(jpeg.size)
            val sendBudgetSeconds =
                org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.attemptBudgetSeconds(jpeg.size)
            android.util.Log.i(
                tag,
                "Clue upload start id=${record.id} attempt=$attempt mapId=$mapId teamId=$teamId " +
                    "submitDeadline=${submitDeadlineSeconds}s sendBudget=${sendBudgetSeconds}s",
            )
            // Prefer the latest local projection (post-save terrain may have landed during image I/O).
            var latest = clueStorage {
                clueDiskMutex.withLock {
                    localClueStore.recordsForMap(record.mapKey).firstOrNull { it.id == record.id } ?: record
                }
            }.getOrDefault(record)
            android.util.Log.i(tag, clueUploadPositionLogLineForRecord(latest))
            // Wait for connect adoption (bounded), then use/create Drone Tracks folders.
            // Timed-out wait without a folder still sends; movePublishedClue repairs later.
            val folder = clueTrackFolderForSend()
            // Startup and retries: complete any partial prior POST (marker/media/link).
            if (reconcilePendingClue(mapId, teamId, folder, latest, jpeg)) {
                endClueUpload(record.id)
                clueUploadBackoff.reset(record.id)
                permanentClueFailureStreak.remove(record.id)
                flushPendingClueTerrainMarkerEdit(latest.id, latest.mapKey)
                if (folder.isNotBlank()) settledClueFolders[record.id] = folder
                movePublishedClueToTrackFolderIfNeeded(mapId, teamId, latest)
                return
            }
            val remainingOverallMs =
                submitDeadlineSeconds * 1000L - (android.os.SystemClock.elapsedRealtime() - attemptStartedAt)
            if (remainingOverallMs <= 0L) {
                markClueUploadTimeout(record.id, attempt, "send", sendBudgetSeconds)
                latest = regenerateClueMediaIds(latest)
                return
            }
            val sendTimeoutMs = minOf(sendBudgetSeconds * 1000L, remainingOverallMs)
            android.util.Log.i(
                tag,
                "Clue upload send id=${record.id} attempt=$attempt folder=${folder.ifBlank { "none" }} sendTimeout=${sendTimeoutMs / 1000}s",
            )
            var result = publishStoredPhotoWithSendTimeout(
                mapId = mapId,
                teamId = teamId,
                folder = folder,
                record = latest,
                jpeg = jpeg,
                sendTimeoutMs = sendTimeoutMs,
            )
            if (result == null) {
                // Timeout during media/data is ambiguous — mint a new media id before retry.
                latest = regenerateClueMediaIds(latest)
                markClueUploadTimeout(record.id, attempt, "send", sendBudgetSeconds)
                if (reconcilePendingClue(mapId, teamId, folder, latest, jpeg)) {
                    clueUploadBackoff.reset(record.id)
                    permanentClueFailureStreak.remove(record.id)
                    flushPendingClueTerrainMarkerEdit(latest.id, latest.mapKey)
                }
                return
            }
            if (!result.success() &&
                org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.isAmbiguousMediaState(
                    result.responseCode,
                    clueOpBody(result),
                )
            ) {
                latest = regenerateClueMediaIds(latest)
                result = publishStoredPhotoWithSendTimeout(
                    mapId = mapId,
                    teamId = teamId,
                    folder = folder,
                    record = latest,
                    jpeg = jpeg,
                    sendTimeoutMs = sendTimeoutMs,
                )
                if (result == null) {
                    markClueUploadTimeout(record.id, attempt, "send", sendBudgetSeconds)
                    return
                }
            }
            if (!result.success() &&
                org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.isPermanentClientFailure(result.responseCode)
            ) {
                android.util.Log.w(
                    tag,
                    "Clue upload failed id=${record.id} attempt=$attempt reason=http-${result.responseCode} " +
                        "error=${clueOpBody(result).take(300)}",
                )
                if (reconcilePendingClue(mapId, teamId, folder, latest, jpeg)) {
                    endClueUpload(record.id)
                    clueUploadBackoff.reset(record.id)
                    permanentClueFailureStreak.remove(record.id)
                    return
                }
                if (notePermanentClueFailure(record.id, result.responseCode, clueOpBody(result))) {
                    endClueUpload(record.id)
                    return
                }
            }
            // Never terminal on 4xx alone — only reconcile-proven presence clears pending.
            val plainError = org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.plainUploadError(
                clueOpBody(result),
            )
            clueStorage {
                clueDiskMutex.withLock {
                    localClueStore.recordUploadResult(
                        record.id,
                        result.success(),
                        if (result.success()) "" else plainError,
                        terminal = false,
                    )
                }
            }.onSuccess {
                hydrateLocalClues(currentLocalClueMapKey())
            }.onFailure { error ->
                CTError(tag, "Clue upload result could not be saved; retained for retry", Exception(error))
                CaltopoClient.ShowToast("Clue upload status could not be saved. Local photo retained; check storage. R2C will retry.")
            }
            endClueUpload(record.id)
            if (result.success()) {
                clueUploadBackoff.reset(record.id)
                permanentClueFailureStreak.remove(record.id)
                android.util.Log.i(
                    tag,
                    "Clue upload success id=${record.id} attempt=$attempt status=${result.responseCode}",
                )
                flushPendingClueTerrainMarkerEdit(record.id, record.mapKey)
                if (folder.isNotBlank()) settledClueFolders[record.id] = folder
                movePublishedClueToTrackFolderIfNeeded(mapId, teamId, latest)
                return
            }
            val delayMs = clueUploadBackoff.nextDelayMs(record.id)
            clueUploadBackoff.markDelayedUntil(
                record.id,
                android.os.SystemClock.elapsedRealtime() + delayMs,
            )
            android.util.Log.w(
                tag,
                "Clue upload failed id=${record.id} attempt=$attempt status=${result.responseCode} retry=${delayMs / 1000}s",
            )
            logClueRetry(
                "backoff:${record.id}",
                "retryPendingClues: backoffMs=$delayMs id=${record.id} code=${result.responseCode}",
                warn = true,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            endClueUpload(record.id)
            throw cancelled
        } catch (error: Exception) {
            endClueUpload(record.id)
            if (error is java.io.FileNotFoundException ||
                (error is java.io.IOException && error.message?.contains("No such file", ignoreCase = true) == true)
            ) {
                handleMissingCluePhoto(mapId, teamId, record)
                return
            }
            CTError(tag, "Pending clue remains local", error)
            val delayMs = clueUploadBackoff.nextDelayMs(record.id)
            clueUploadBackoff.markDelayedUntil(
                record.id,
                android.os.SystemClock.elapsedRealtime() + delayMs,
            )
        }
    }

    private suspend fun loadClueJpegForUpload(record: AndroidClueRecord): ByteArray? {
        val primary = localClueStore.imageFile(record)
        if (primary.isFile && primary.length() > 0L) {
            return runCatching { primary.readBytes() }.getOrNull()?.takeIf { it.isNotEmpty() }
        }
        return withContext(Dispatchers.IO) {
            val adopted = clueStorage {
                clueDiskMutex.withLock { localClueStore.adoptMissingPhoto(record) }
            }.getOrNull()
            adopted?.takeIf { it.isFile && it.length() > 0L }?.readBytes()?.takeIf { it.isNotEmpty() }
        }
    }

    /**
     * Photo gone after prior-location recovery: upload a marker with a lost-photo note, or
     * mark Needs attention / Photo missing once. Never FileNotFound-retry forever.
     */
    private suspend fun handleMissingCluePhoto(
        mapId: String,
        teamId: String,
        record: AndroidClueRecord,
    ) {
        endClueUpload(record.id)
        clueUploadBackoff.reset(record.id)
        val latest = clueStorage {
            clueDiskMutex.withLock {
                localClueStore.record(record.id) ?: record
            }
        }.getOrDefault(record)
        val alreadyNoted = org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.descriptionNotesLostPhoto(
            latest.description,
        )
        if (alreadyNoted ||
            org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.stopsAutoRetry(latest.lastUploadError)
        ) {
            logMissingCluePhotoOnce(latest.id)
            clueStorage {
                clueDiskMutex.withLock {
                    localClueStore.recordUploadResult(
                        latest.id,
                        false,
                        org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.PHOTO_MISSING_MESSAGE,
                        terminal = true,
                    )
                }
            }.onSuccess { hydrateLocalClues(currentLocalClueMapKey()) }
            return
        }
        logMissingCluePhotoOnce(latest.id)
        val notedDescription = org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.descriptionWithLostPhotoNote(
            latest.publishedDescription,
        )
        val folder = withContext(Dispatchers.IO) {
            CaltopoMap.GetFolderId().orEmpty()
        }
        val outcome = kotlinx.coroutines.CompletableDeferred<org.ncssar.rid2caltopo.data.CaltopoOp>()
        org.ncssar.rid2caltopo.data.CaltopoSession.UpdateStoredPhotoMarker(
            mapId,
            teamId,
            latest.resolvedMarkerId(),
            latest.lat,
            latest.lng,
            latest.title,
            notedDescription,
            folder,
            latest.createdAtMs,
        ) { result -> outcome.complete(result) }
        val result = try {
            kotlinx.coroutines.withTimeout(30_000L) { outcome.await() }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            null
        }
        if (result != null && result.success()) {
            clueStorage {
                clueDiskMutex.withLock {
                    localClueStore.update(
                        listOf(
                            latest.copy(
                                description = org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy
                                    .descriptionWithLostPhotoNote(latest.description),
                                uploadState = "published",
                                lastUploadError = "",
                            ),
                        ),
                    )
                }
            }.onSuccess { hydrateLocalClues(currentLocalClueMapKey()) }
            android.util.Log.w(
                tag,
                "Clue uploaded as marker without photo id=${latest.id}",
            )
            return
        }
        clueStorage {
            clueDiskMutex.withLock {
                val withNote = latest.copy(
                    description = org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy
                        .descriptionWithLostPhotoNote(latest.description),
                )
                localClueStore.update(listOf(withNote))
                localClueStore.recordUploadResult(
                    latest.id,
                    false,
                    org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.PHOTO_MISSING_MESSAGE,
                    terminal = true,
                )
            }
        }.onSuccess { hydrateLocalClues(currentLocalClueMapKey()) }
    }

    private fun logMissingCluePhotoOnce(id: String) {
        if (!missingCluePhotoLogged.add(id)) return
        CTError(tag, "Pending clue photo missing; stopping automatic photo retry id=$id")
    }

    private suspend fun resolveClueFolderUnderDeadline(
        clueId: String,
        attempt: Int,
        attemptStartedAt: Long,
        submitDeadlineSeconds: Int,
    ): String? {
        val remainingMs =
            submitDeadlineSeconds * 1000L - (android.os.SystemClock.elapsedRealtime() - attemptStartedAt)
        if (remainingMs <= 0L) return null
        val cached = CaltopoMap.GetFolderId()
        if (!cached.isNullOrBlank()) return cached
        return try {
            kotlinx.coroutines.withTimeout(remainingMs) {
                withContext(Dispatchers.IO) { CaltopoMap.resolveTrackFolderIdForClue() }
            }?.takeIf { it.isNotBlank() }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            android.util.Log.w(
                tag,
                "Clue upload folder resolve timed out id=$clueId attempt=$attempt",
            )
            null
        }
    }

    private suspend fun publishStoredPhotoWithSendTimeout(
        mapId: String,
        teamId: String,
        folder: String,
        record: AndroidClueRecord,
        jpeg: ByteArray,
        sendTimeoutMs: Long,
    ): org.ncssar.rid2caltopo.data.CaltopoOp? {
        val outcome = kotlinx.coroutines.CompletableDeferred<org.ncssar.rid2caltopo.data.CaltopoOp>()
        org.ncssar.rid2caltopo.data.CaltopoSession.PublishStoredPhoto(
            mapId, teamId, record.resolvedMarkerId(), record.lat, record.lng, record.title,
            record.publishedDescription, folder, record.createdAtMs,
            jpeg,
            record.caltopoMediaId.ifBlank { null },
            record.caltopoLinkId.ifBlank { null },
        ) { result -> outcome.complete(result) }
        return try {
            kotlinx.coroutines.withTimeout(sendTimeoutMs) { outcome.await() }
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            null
        }
    }

    private fun notePermanentClueFailure(id: String, statusCode: Int, message: String?): Boolean {
        val fingerprint = org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.permanentFailureFingerprint(
            statusCode,
            message,
        )
        val prior = permanentClueFailureStreak[id]
        val next = if (prior != null && prior.first == fingerprint) {
            fingerprint to (prior.second + 1)
        } else {
            fingerprint to 1
        }
        permanentClueFailureStreak[id] = next
        if (next.second < org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.PERMANENT_FAILURE_LIMIT) {
            return false
        }
        viewModelScope.launch {
            clueStorage {
                clueDiskMutex.withLock {
                    localClueStore.recordUploadResult(
                        id,
                        false,
                        org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.NEEDS_ATTENTION_MESSAGE,
                        terminal = false,
                    )
                }
            }.onSuccess { hydrateLocalClues(currentLocalClueMapKey()) }
        }
        android.util.Log.w(tag, "Clue upload needs attention id=$id fingerprint=$fingerprint count=${next.second}")
        return true
    }

    /**
     * Best-effort folder move after a folder-less send. Never fails the clue.
     * Awaited so the accuracy-ring drain on the next pass sees the settled folder.
     */
    private suspend fun movePublishedClueToTrackFolderIfNeeded(
        mapId: String,
        teamId: String,
        record: AndroidClueRecord,
    ) {
        withContext(Dispatchers.IO) {
            try {
                var folder = CaltopoMap.GetFolderId()
                if (folder.isNullOrBlank()) {
                    folder = CaltopoMap.ensureMapArtifacts("first-track")
                }
                if (folder.isNullOrBlank()) {
                    settledClueFolders.putIfAbsent(record.id, "")
                    return@withContext
                }
                val done = kotlinx.coroutines.CompletableDeferred<org.ncssar.rid2caltopo.data.CaltopoOp>()
                org.ncssar.rid2caltopo.data.CaltopoSession.UpdateStoredPhotoMarker(
                    mapId, teamId, record.resolvedMarkerId(), record.lat, record.lng, record.title,
                    record.publishedDescription, folder, record.createdAtMs,
                ) { result -> done.complete(result) }
                val result = done.await()
                if (result.success()) {
                    settledClueFolders[record.id] = folder
                } else {
                    settledClueFolders.putIfAbsent(record.id, "")
                    android.util.Log.w(
                        tag,
                        "Clue folder move failed id=${record.id} status=${result.responseCode}",
                    )
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                settledClueFolders.putIfAbsent(record.id, "")
                android.util.Log.w(tag, "Clue folder move skipped id=${record.id}: ${error.message}")
            }
        }
    }

    /** Same folder lookup the clue marker POST uses. Blank means send the ring with no folderId. */
    private suspend fun clueTrackFolderForSend(): String = withContext(Dispatchers.IO) {
        val readDone = CaltopoMap.awaitInitialFullReadForClue(
            org.ncssar.rid2caltopo.data.ClueTrackFolderSend.INITIAL_READ_WAIT_MS,
        )
        org.ncssar.rid2caltopo.data.ClueTrackFolderSend.folderIdForSend(
            initialReadCompleted = readDone,
            cachedFolderId = CaltopoMap.GetFolderId(),
            ensureFolderId = { CaltopoMap.ensureMapArtifacts("clue") },
        ).orEmpty()
    }

    private suspend fun markClueUploadTimeout(
        clueId: String,
        attempt: Int,
        kind: String,
        budgetSeconds: Int,
    ) {
        val delayMs = clueUploadBackoff.nextDelayMs(clueId)
        clueUploadBackoff.markDelayedUntil(
            clueId,
            android.os.SystemClock.elapsedRealtime() + delayMs,
        )
        clueStorage {
            clueDiskMutex.withLock {
                localClueStore.recordUploadResult(
                    clueId,
                    false,
                    "Upload timed out after ${budgetSeconds}s; will retry.",
                    terminal = false,
                )
            }
        }.onSuccess { hydrateLocalClues(currentLocalClueMapKey()) }
        endClueUpload(clueId)
        android.util.Log.w(
            tag,
            "Clue upload failed id=$clueId attempt=$attempt retry=${delayMs / 1000}s error=timeout-$kind-${budgetSeconds}s",
        )
    }

    /**
     * One-shot probe of published clues that are not yet durably reconciled.
     * Confirmed uploads are never re-POSTed: all-present backfills reconciled; marker
     * absence marks remotely-deleted (media may still exist in the personal library).
     */
    private suspend fun reverifyRecentPublishedClues(mapId: String, teamId: String, @Suppress("UNUSED_PARAMETER") folder: String) {
        val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        val recent = clueStorage {
            clueDiskMutex.withLock {
                localClueStore.recentlyPublishedForMap(mapId, teamId, cutoff)
            }
        }.getOrElse { emptyList() }
        for (record in recent) {
            if (localClueStore.isUserDeleted(record.id)) continue
            val probe = kotlinx.coroutines.CompletableDeferred<org.ncssar.rid2caltopo.data.CaltopoOp>()
            org.ncssar.rid2caltopo.data.CaltopoSession.ReconcileStoredPhoto(
                mapId, teamId, record.resolvedMarkerId(), record.resolvedLinkId(),
                record.caltopoMediaId.ifBlank { null },
            ) { result -> probe.complete(result) }
            val probed = probe.await()
            if (localClueStore.isUserDeleted(record.id)) continue
            val parts = clueOpBody(probed)
            val markerPresent = parts.contains("marker=ok")
            val mediaPresent = parts.contains("media=ok")
            val linkPresent = parts.contains("link=ok")
            val decision = org.ncssar.rid2caltopo.data.ClueUploadConfirmation.decideProbe(
                confirmed = record.uploadConfirmed(),
                markerPresent = markerPresent,
                mediaPresent = mediaPresent,
                linkPresent = linkPresent,
            )
            when (decision) {
                org.ncssar.rid2caltopo.data.ClueUploadConfirmation.ProbeDecision.ConfirmReconciled -> {
                    clueStorage {
                        clueDiskMutex.withLock {
                            localClueStore.recordUploadResult(record.id, true, "", terminal = false)
                        }
                    }
                    // One-time repair: Marker was refined but MapMediaObject stayed behind.
                    repairDriftedCluePhotoGeometry(record, mapId, teamId)
                }
                org.ncssar.rid2caltopo.data.ClueUploadConfirmation.ProbeDecision.MarkRemotelyDeleted -> {
                    clueStorage {
                        clueDiskMutex.withLock {
                            localClueStore.markRemotelyDeleted(record.id)
                        }
                    }
                    android.util.Log.i(
                        tag,
                        "Clue map-deleted id=${record.id} — not re-uploading confirmed clue",
                    )
                }
                org.ncssar.rid2caltopo.data.ClueUploadConfirmation.ProbeDecision.LeaveAlone,
                org.ncssar.rid2caltopo.data.ClueUploadConfirmation.ProbeDecision.MayAutoUpload,
                org.ncssar.rid2caltopo.data.ClueUploadConfirmation.ProbeDecision.RepairPartial -> {
                    // Confirmed clues never auto-POST from re-verify, even when media/link remain.
                    android.util.Log.i(
                        tag,
                        "Clue re-verify leave-alone id=${record.id} decision=$decision",
                    )
                }
            }
        }
    }

    private fun clueUploadPositionLogLineForRecord(record: AndroidClueRecord): String {
        val drone = record.binding?.waypoint ?: record.binding?.nearest
        val offset = drone?.let {
            clueUploadOffsetMeters(record.lat, record.lng, it.latitude, it.longitude)
        }
        val terrainApplied = descriptionIndicatesTerrainApplied(record.description)
        val source = when {
            record.description.contains(FLAT_SURFACE_LOCATION_NOTE) -> "flat"
            terrainApplied && (offset == null || offset < 1.0) -> "nadir"
            terrainApplied -> "terrain-raymarch"
            offset == null || offset < 1.0 -> "nadir"
            else -> "flat"
        }
        return clueUploadPositionLogLine(record.id, source, offset)
    }

    /**
     * Probe marker/media/link. When all present, clear pending. When partial, complete missing
     * parts via PublishStoredPhoto before clearing. Marker-only must not mark published.
     * Never re-POSTs existing media as a blind create — PublishStoredPhoto recovers 400-existing.
     */
    private suspend fun reconcilePendingClue(
        mapId: String,
        teamId: String,
        folder: String,
        record: AndroidClueRecord,
        jpeg: ByteArray,
    ): Boolean {
        if (localClueStore.isUserDeleted(record.id)) return true
        var working = record
        // Confirmed / remotely-deleted clues must never be completed via PublishStoredPhoto.
        if (working.uploadConfirmed() || working.caltopoRemotelyDeleted) {
            val probeOnly = kotlinx.coroutines.CompletableDeferred<org.ncssar.rid2caltopo.data.CaltopoOp>()
            org.ncssar.rid2caltopo.data.CaltopoSession.ReconcileStoredPhoto(
                mapId,
                teamId,
                working.resolvedMarkerId(),
                working.resolvedLinkId(),
                working.caltopoMediaId.ifBlank { null },
            ) { result -> probeOnly.complete(result) }
            val probedOnly = probeOnly.await()
            if (localClueStore.isUserDeleted(working.id)) return true
            val partsOnly = clueOpBody(probedOnly)
            val decision = org.ncssar.rid2caltopo.data.ClueUploadConfirmation.decideProbe(
                confirmed = true,
                markerPresent = partsOnly.contains("marker=ok"),
                mediaPresent = partsOnly.contains("media=ok"),
                linkPresent = partsOnly.contains("link=ok"),
            )
            when (decision) {
                org.ncssar.rid2caltopo.data.ClueUploadConfirmation.ProbeDecision.ConfirmReconciled -> {
                    clueStorage {
                        clueDiskMutex.withLock {
                            localClueStore.recordUploadResult(working.id, true, "", terminal = false)
                        }
                    }.onSuccess { hydrateLocalClues(currentLocalClueMapKey()) }
                    repairDriftedCluePhotoGeometry(working, mapId, teamId)
                    return true
                }
                org.ncssar.rid2caltopo.data.ClueUploadConfirmation.ProbeDecision.MarkRemotelyDeleted -> {
                    clueStorage {
                        clueDiskMutex.withLock {
                            localClueStore.markRemotelyDeleted(working.id)
                        }
                    }.onSuccess { hydrateLocalClues(currentLocalClueMapKey()) }
                    android.util.Log.i(
                        tag,
                        "Clue map-deleted id=${working.id} — not re-uploading confirmed clue",
                    )
                    return true
                }
                else -> return true
            }
        }
        val probe = kotlinx.coroutines.CompletableDeferred<org.ncssar.rid2caltopo.data.CaltopoOp>()
        org.ncssar.rid2caltopo.data.CaltopoSession.ReconcileStoredPhoto(
            mapId,
            teamId,
            working.resolvedMarkerId(),
            working.resolvedLinkId(),
            working.caltopoMediaId.ifBlank { null },
        ) { result -> probe.complete(result) }
        val probed = probe.await()
        if (localClueStore.isUserDeleted(working.id)) return true
        val partsBefore = clueOpBody(probed)
        if (probed.success()) {
            clueStorage {
                clueDiskMutex.withLock {
                    localClueStore.recordUploadResult(working.id, true, "", terminal = false)
                }
            }.onSuccess {
                hydrateLocalClues(currentLocalClueMapKey())
            }
            android.util.Log.i(tag, "Clue reconcile parts ${partsBefore.ifBlank { "marker=ok media=ok link=ok" }}")
            android.util.Log.i(
                tag,
                "Clue upload reconciled id=${working.id} featureId=${working.id}",
            )
            repairDriftedCluePhotoGeometry(working, mapId, teamId)
            return true
        }
        // 409 = partial presence: complete missing media/link (or marker) idempotently.
        // Never treat media-only (marker missing) as repair for a never-confirmed row when
        // decideProbe says MayAutoUpload — fall through to full publish below via false.
        val decision = org.ncssar.rid2caltopo.data.ClueUploadConfirmation.decideProbe(
            confirmed = false,
            markerPresent = partsBefore.contains("marker=ok"),
            mediaPresent = partsBefore.contains("media=ok"),
            linkPresent = partsBefore.contains("link=ok"),
        )
        if (decision != org.ncssar.rid2caltopo.data.ClueUploadConfirmation.ProbeDecision.RepairPartial &&
            probed.responseCode != 409 &&
            !partsBefore.contains("ok")
        ) {
            return false
        }
        if (decision == org.ncssar.rid2caltopo.data.ClueUploadConfirmation.ProbeDecision.MayAutoUpload) {
            return false
        }
        if (localClueStore.isUserDeleted(working.id)) return true
        val publish = kotlinx.coroutines.CompletableDeferred<org.ncssar.rid2caltopo.data.CaltopoOp>()
        org.ncssar.rid2caltopo.data.CaltopoSession.PublishStoredPhoto(
            mapId, teamId, working.resolvedMarkerId(), working.lat, working.lng, working.title,
            working.publishedDescription, folder, working.createdAtMs, jpeg,
            working.caltopoMediaId.ifBlank { null },
            working.caltopoLinkId.ifBlank { null },
        ) { result -> publish.complete(result) }
        var published = publish.await()
        if (localClueStore.isUserDeleted(working.id)) return true
        if (!published.success() &&
            org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.isAmbiguousMediaState(
                published.responseCode,
                clueOpBody(published),
            )
        ) {
            working = regenerateClueMediaIds(working)
            if (localClueStore.isUserDeleted(working.id)) return true
            val retry = kotlinx.coroutines.CompletableDeferred<org.ncssar.rid2caltopo.data.CaltopoOp>()
            org.ncssar.rid2caltopo.data.CaltopoSession.PublishStoredPhoto(
                mapId, teamId, working.resolvedMarkerId(), working.lat, working.lng, working.title,
                working.publishedDescription, folder, working.createdAtMs, jpeg,
                working.caltopoMediaId.ifBlank { null },
                working.caltopoLinkId.ifBlank { null },
            ) { result -> retry.complete(result) }
            published = retry.await()
            if (localClueStore.isUserDeleted(working.id)) return true
        }
        val after = kotlinx.coroutines.CompletableDeferred<org.ncssar.rid2caltopo.data.CaltopoOp>()
        org.ncssar.rid2caltopo.data.CaltopoSession.ReconcileStoredPhoto(
            mapId, teamId, working.resolvedMarkerId(), working.resolvedLinkId(),
            working.caltopoMediaId.ifBlank { null },
        ) { result -> after.complete(result) }
        val verified = after.await()
        if (localClueStore.isUserDeleted(working.id)) return true
        val partsAfter = clueOpBody(verified)
        val mediaToken = reconcilePartTransition(partsBefore, partsAfter, "media", "uploaded")
        val linkToken = reconcilePartTransition(partsBefore, partsAfter, "link", "linked")
        val markerToken = reconcilePartTransition(partsBefore, partsAfter, "marker", "created")
        android.util.Log.i(
            tag,
            "Clue reconcile parts marker=$markerToken media=$mediaToken link=$linkToken",
        )
        if (!verified.success()) return false
        clueStorage {
            clueDiskMutex.withLock {
                localClueStore.recordUploadResult(working.id, true, "", terminal = false)
            }
        }.onSuccess {
            hydrateLocalClues(currentLocalClueMapKey())
        }
        android.util.Log.i(
            tag,
            "Clue upload reconciled id=${working.id} featureId=${working.id}",
        )
        repairDriftedCluePhotoGeometry(working, mapId, teamId)
        return published.success() || verified.success()
    }

    private fun clueOpBody(op: org.ncssar.rid2caltopo.data.CaltopoOp): String {
        val server = op.serverResponseBody?.trim().orEmpty()
        if (server.isNotEmpty()) return server
        return op.response?.trim().orEmpty()
    }

    private suspend fun regenerateClueMediaIds(record: AndroidClueRecord): AndroidClueRecord {
        val mediaId = java.util.UUID.randomUUID().toString()
        val linkId = java.util.UUID.randomUUID().toString()
        clueStorage {
            clueDiskMutex.withLock {
                localClueStore.updateCaltopoMediaIds(record.id, mediaId, linkId)
            }
        }.onSuccess {
            hydrateLocalClues(currentLocalClueMapKey())
        }
        android.util.Log.i(tag, "Clue media ids regenerated id=${record.id}")
        return record.copy(caltopoMediaId = mediaId, caltopoLinkId = linkId)
    }

    private fun reconcilePartTransition(
        before: String,
        after: String,
        key: String,
        createdLabel: String,
    ): String {
        val beforeOk = before.contains("$key=ok")
        val afterOk = after.contains("$key=ok")
        return when {
            beforeOk && afterOk -> "ok"
            !beforeOk && afterOk -> "missing->$createdLabel"
            beforeOk && !afterOk -> "ok->missing"
            else -> "missing"
        }
    }

    /** Opens the Drone Confirmation Panel for a drone (set by the activity). */
    var onReviewIgnoredFlight: ((String) -> Unit)? = null

    /** The drone's current flight was ignored ("Don't publish") in the Drone Confirmation Panel. */
    private fun isFlightIgnored(droneSpec: CtDroneSpec): Boolean =
        droneSpec.remoteId.isNotBlank() && CaltopoClient.IsSessionUnknownDrone(droneSpec.remoteId)

    /**
     * Answer to "Current flight ignored. Do you want to publish it?". Yes reopens the Drone
     * Confirmation Panel for the clue's drone; the clue form stays open underneath and is back in
     * front when the panel closes. No keeps the flight ignored and returns to the clue form.
     */
    fun answerIgnoredFlightPrompt(publish: Boolean) {
        val clue = _pendingClue.value ?: return
        _pendingClue.value = clue.copy(ignoredFlightPrompt = false, ignoredFlightKept = clue.ignoredFlightKept || !publish)
        CTDebug(tag, "Ignored flight prompt answered publish=$publish remoteId=${clue.droneSpec.remoteId}")
        if (publish) onReviewIgnoredFlight?.invoke(clue.droneSpec.remoteId)
    }

    private val btrxDeviceClueSubmitter: (BtrxDeviceClue.Draft) -> BtrxDeviceClue.Result = { draft ->
        submitBtrxDeviceClue(draft)
    }
    private val btrxDeviceClueReview: (String) -> Unit = { remoteId ->
        onReviewIgnoredFlight?.invoke(remoteId)
    }

    /**
     * BTRX label "Submit clue". Binds the active aircraft's live flight the way a normal clue
     * does, and refuses when that flight id is missing. The estimate centroid stays the clue
     * location. The generated card is the clue image. Publication matches a normal Submit.
     */
    private fun submitBtrxDeviceClue(draft: BtrxDeviceClue.Draft): BtrxDeviceClue.Result {
        if (!draft.lat.isFinite() || !draft.lon.isFinite()) {
            CaltopoClient.ShowToast("Clue could not be saved locally; it was not submitted.")
            return BtrxDeviceClue.Result.NoFlight
        }
        val spec = btrxClueAircraft()
        val flightId = spec?.let { org.ncssar.rid2caltopo.data.WaypointTrack.GetLiveFlightId(it) }?.trim().orEmpty()
        if (spec == null || flightId.isEmpty()) {
            CaltopoClient.ShowToast(AndroidClueStore.NO_FLIGHT_MESSAGE)
            return BtrxDeviceClue.Result.NoFlight
        }
        when (org.ncssar.rid2caltopo.data.IgnoredFlightClue.submitAction(isFlightIgnored(spec), draft.keepIgnored)) {
            org.ncssar.rid2caltopo.data.IgnoredFlightClue.SubmitAction.ASK ->
                return BtrxDeviceClue.Result.AskIgnored(spec.remoteId)
            org.ncssar.rid2caltopo.data.IgnoredFlightClue.SubmitAction.LOCAL_ONLY ->
                enqueueBtrxDeviceClue(spec, draft, publish = false)
            org.ncssar.rid2caltopo.data.IgnoredFlightClue.SubmitAction.UPLOAD ->
                enqueueBtrxDeviceClue(spec, draft, publish = true)
        }
        return BtrxDeviceClue.Result.Accepted
    }

    /** The focused aircraft when it has a live flight, otherwise the only live flight. Never a guessed one. */
    private fun btrxClueAircraft(): CtDroneSpec? {
        fun live(spec: CtDroneSpec) =
            !org.ncssar.rid2caltopo.data.WaypointTrack.GetLiveFlightId(spec).isNullOrBlank()
        val focused = _mapFocusedDesignator.value?.let { pairedDroneSpecStateFor(it)?.source }
        if (focused != null && live(focused)) return focused
        return _droneStates.values.map { it.source }.filter { live(it) }.distinctBy { it.remoteId }.singleOrNull()
    }

    private fun enqueueBtrxDeviceClue(spec: CtDroneSpec, draft: BtrxDeviceClue.Draft, publish: Boolean) {
        if (clueSaveInProgress) {
            CaltopoClient.ShowToast("Clue could not be saved locally; it was not submitted.")
            return
        }
        clueSaveInProgress = true
        viewModelScope.launch {
            try {
                val accepted = captureClueSaveContext()
                val now = System.currentTimeMillis()
                val points = withContext(Dispatchers.Default) {
                    org.ncssar.rid2caltopo.data.WaypointTrack.GetBindingPointsSnapshot(spec)
                }
                val flightId = org.ncssar.rid2caltopo.data.WaypointTrack.GetLiveFlightId(spec)?.trim().orEmpty()
                if (flightId.isEmpty()) {
                    CaltopoClient.ShowToast(AndroidClueStore.NO_FLIGHT_MESSAGE)
                    return@launch
                }
                val binding = withContext(Dispatchers.Default) {
                    val bound = org.ncssar.rid2caltopo.data.ClueBinder.bind(
                        aircraftId = spec.remoteId,
                        flightId = flightId,
                        captureTimeMs = now,
                        captureTimeSource = "app-receive",
                        captureReceivedAtMs = now,
                        points = points,
                        framePosition = null,
                        originIsWaypoint = false,
                    )
                    org.ncssar.rid2caltopo.data.ClueBinder.refresh(bound, points)
                }
                if (binding.flightId.isNullOrBlank()) {
                    CaltopoClient.ShowToast(AndroidClueStore.NO_FLIGHT_MESSAGE)
                    return@launch
                }
                val mapped = spec.mappedId?.trim().orEmpty()
                // Pilot, drone designator and track label of the bound aircraft, as normal clues record them.
                val description = org.ncssar.rid2caltopo.btrx.BtrxRc477.withAircraftIdentity(
                    draft.description,
                    pilot = spec.owner,
                    designator = if (mapped.isEmpty()) spec.remoteId else mapped,
                    trackLabel = spec.trackLabel(),
                )
                val bitmap = withContext(Dispatchers.Default) { btrxClueCard(draft.title, description) }
                val clue = PendingClue(
                    droneSpec = spec,
                    designator = if (mapped.isEmpty()) spec.remoteId else mapped,
                    droneLat = spec.lastLat,
                    droneLng = spec.lastLng,
                    droneAlt = spec.lastAlt,
                    lat = draft.lat,
                    lng = draft.lon,
                    alt = 0.0,
                    headingDeg = null,
                    headingSourceLabel = null,
                    aglMeters = null,
                    atoMeters = null,
                    gimbalAngleDeg = -90.0,
                    timestamp = now,
                    bitmap = bitmap,
                    showCrosshairCoordinates = false,
                    preview = null,
                    title = draft.title,
                    description = description,
                    binding = binding,
                )
                val context = freezeClueDestination(accepted, clue, publish)
                val saved = persistClueLocally(clue, draft.title, description, publish, context) ?: return@launch
                android.util.Log.i(
                    tag,
                    org.ncssar.rid2caltopo.btrx.BtrxAccuracyRing.ringLine(
                        saved.id, publish, draft.plusMinus2sM.toDouble(), btrxClue = true,
                    ),
                )
                if (BtrxAccuracyRing.shouldQueue(draft.plusMinus2sM.toDouble(), publish)) {
                    val image = localClueStore.imageFile(saved)
                    withContext(Dispatchers.IO) {
                        runCatching {
                            BtrxAccuracyRingFiles.write(
                                image,
                                BtrxAccuracyRing.Request.pending(
                                    saved.id,
                                    draft.lat,
                                    draft.lon,
                                    draft.plusMinus2sM.toDouble(),
                                    saved.title,
                                    draft.mapLabel,
                                ),
                            )
                        }.onFailure { error ->
                            android.util.Log.w(tag, "Accuracy ring sidecar failed id=${saved.id} error=${error.javaClass.simpleName}")
                        }
                    }
                }
                BtrxDeviceClue.rememberRing(draft.lat, draft.lon, draft.ringRadiusM)
                if (publish) {
                    retryPendingClues()
                    CaltopoClient.ShowToast("Clue saved locally; map publication is pending.")
                } else {
                    CaltopoClient.ShowToast(org.ncssar.rid2caltopo.data.IgnoredFlightClue.LOCAL_ONLY_SAVED)
                }
                android.util.Log.i(tag, "BTRX clue saved id=${saved.id} publish=$publish")
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                CTError(tag, "BTRX clue could not be saved", error)
                CaltopoClient.ShowToast("Clue could not be saved locally; it was not submitted.")
            } finally {
                clueSaveInProgress = false
            }
        }
    }

    /** Plain card for the clue JPEG. No map tiles and no coordinates. */
    private fun btrxClueCard(title: String, description: String): Bitmap {
        val bitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(0xFF1C1C1C.toInt())
        val titlePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 28f
            isFakeBoldText = true
        }
        val bodyPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 20f
        }
        val shownTitle = if (title.length > 48) title.take(47) + "…" else title
        canvas.drawText(shownTitle, 24f, 48f, titlePaint)
        var y = 88f
        for (line in description.split('\n')) {
            if (y > 330f) break
            val shown = if (line.length > 62) line.take(61) + "…" else line
            canvas.drawText(shown, 24f, y, bodyPaint)
            y += 26f
        }
        return bitmap
    }

    fun submitClue() {
        if (clueSaveInProgress) return
        val clue = pendingClue ?: return
        clue.projectionIssue?.let { issue ->
            CaltopoClient.ShowToast(issue)
            CTWarn(tag, "Clue submission blocked: $issue")
            return
        }
        when (org.ncssar.rid2caltopo.data.IgnoredFlightClue.submitAction(isFlightIgnored(clue.droneSpec), clue.ignoredFlightKept)) {
            org.ncssar.rid2caltopo.data.IgnoredFlightClue.SubmitAction.ASK -> {
                _pendingClue.value = clue.copy(ignoredFlightPrompt = true)
                CTDebug(tag, "Clue submit on an ignored flight remoteId=${clue.droneSpec.remoteId}; asking to publish it")
                return
            }
            org.ncssar.rid2caltopo.data.IgnoredFlightClue.SubmitAction.LOCAL_ONLY -> {
                startClueSave(clue, ClueSaveMode.IGNORED_LOCAL)
                return
            }
            org.ncssar.rid2caltopo.data.IgnoredFlightClue.SubmitAction.UPLOAD -> Unit
        }
        CTDebug(tag, String.format(
            Locale.US,
            "submitting clue: '%s' for '%s' clueAlt=%.1f droneAlt=%.1f headingDeg=%s aglM=%s atoM=%s gimbalDeg=%.1f",
            clue.title,
            clue.droneSpec.trackLabel(),
            clue.alt,
            clue.droneAlt,
            clue.headingDeg?.let { String.format(Locale.US, "%.1f", it) } ?: "null",
            clue.aglMeters?.let { String.format(Locale.US, "%.1f", it) } ?: "null",
            clue.atoMeters?.let { String.format(Locale.US, "%.1f", it) } ?: "null",
            clue.gimbalAngleDeg,
        ))
        startClueSave(clue, ClueSaveMode.PUBLISH)
    }

    fun submitLocalMarkerOnly() {
        if (clueSaveInProgress) return
        val clue = pendingClue ?: return
        clue.projectionIssue?.let { issue ->
            CaltopoClient.ShowToast(issue)
            CTWarn(tag, "Local clue submission blocked: $issue")
            return
        }
        startClueSave(clue, ClueSaveMode.MARKER_LOCAL)
    }

    private enum class ClueSaveMode { PUBLISH, IGNORED_LOCAL, MARKER_LOCAL }

    private fun startClueSave(clue: PendingClue, mode: ClueSaveMode) {
        if (clueSaveInProgress) return
        // Acknowledge before any suspension, track scan or image/disk work. Freeze the accepted
        // report so edits and waypoint refreshes cannot change it during the save.
        // Submit publishes the nearest-waypoint position immediately. DEM refinement stays on the preview.
        clueSaveInProgress = true
        clueProjectionJob?.cancel()
        pendingBindingJob?.cancel()
        viewModelScope.launch {
            try {
                val startedAt = android.os.SystemClock.elapsedRealtime()
                val acceptedContext = captureClueSaveContext()
                val contextAt = android.os.SystemClock.elapsedRealtime()
                val bound = withContext(Dispatchers.Default) { bindAtSubmit(clue) }
                val bindAt = android.os.SystemClock.elapsedRealtime()
                val context = freezeClueDestination(acceptedContext, bound, mode == ClueSaveMode.PUBLISH)
                val destinationAt = android.os.SystemClock.elapsedRealtime()
                val contextMs = contextAt - startedAt
                val bindMs = bindAt - contextAt
                val destinationMs = destinationAt - bindAt
                val wait = when {
                    destinationMs >= bindMs && destinationMs >= contextMs -> "destination"
                    bindMs >= contextMs -> "waypoint-bind"
                    else -> "capture-context"
                }
                // Nearest-waypoint position is final at Submit. Do not wait on the DEM worker
                // or on Archive Dir hydration.
                android.util.Log.i(tag, "Clue save stage=bound elapsedMs=${destinationAt - startedAt} " +
                    "wait=$wait contextMs=$contextMs bindMs=$bindMs destinationMs=$destinationMs " +
                    "storageReady=${org.ncssar.rid2caltopo.storage.OperationalStorage.ready()} " +
                    "terrainApplied=${bound.terrainProjectionApplied} demSource=${bound.demSource ?: "none"} " +
                    "publishWithoutTerrainWait=true")
                android.util.Log.i(
                    tag,
                    clueProjectionMethodLogLine(
                        clueLat = bound.lat,
                        clueLng = bound.lng,
                        droneLat = bound.droneLat,
                        droneLng = bound.droneLng,
                        gimbalPitchDeg = bound.gimbalAngleDeg,
                        gimbalYawDeg = bound.headingDeg,
                        terrainProjectionApplied = bound.terrainProjectionApplied,
                        demSource = bound.demSource,
                    ) + " stage=submit"
                )
                val (title, description) = withContext(Dispatchers.Default) {
                    val title = if (mode == ClueSaveMode.MARKER_LOCAL) bound.title.ifBlank { "Local marker" } else bound.title
                    val captureSummary = appendTelemetrySummary(bound.description,
                        buildClueCaptureSummary(bound, context.format))
                    val description = if (mode == ClueSaveMode.MARKER_LOCAL) captureSummary
                        else appendTelemetrySummary(captureSummary, bound.streamTelemetrySummary)
                    title to description
                }
                val publishedDescription = if (mode == ClueSaveMode.PUBLISH) {
                    appendFlatSurfaceLocationNote(description, bound.terrainProjectionApplied, bound.gimbalAngleDeg)
                } else description
                val saved = persistClueLocally(bound, title, publishedDescription, mode == ClueSaveMode.PUBLISH, context)
                    ?: return@launch
                android.util.Log.i(
                    tag,
                    org.ncssar.rid2caltopo.btrx.BtrxAccuracyRing.ringLine(
                        saved.id, mode == ClueSaveMode.PUBLISH, Double.NaN, btrxClue = false,
                    ),
                )
                if (!bound.terrainProjectionApplied && !isNadirGimbal(bound.gimbalAngleDeg)) {
                    schedulePostSaveClueTerrainRefine(saved, bound, mode == ClueSaveMode.PUBLISH)
                }
                when (mode) {
                    ClueSaveMode.PUBLISH -> {
                        retryPendingClues()
                        CaltopoClient.ShowToast("Clue saved locally; map publication is pending.")
                    }
                    ClueSaveMode.IGNORED_LOCAL -> {
                        CTDebug(tag, "Clue on ignored flight kept local only remoteId=${bound.droneSpec.remoteId}")
                        CaltopoClient.ShowToast(org.ncssar.rid2caltopo.data.IgnoredFlightClue.LOCAL_ONLY_SAVED)
                    }
                    ClueSaveMode.MARKER_LOCAL -> CaltopoClient.ShowToast("Local marker added to R2C Map Pane.")
                }
                android.util.Log.i(tag, "Clue save stage=queued-upload elapsedMs=${android.os.SystemClock.elapsedRealtime() - startedAt} mode=$mode " +
                    "flatSurfaceNote=${publishedDescription.contains(FLAT_SURFACE_LOCATION_NOTE)}")
                if (pendingClue?.timestamp == clue.timestamp && pendingClue?.designator == clue.designator) clearPendingClue()
            } catch (error: ClueTerrainUnavailable) {
                CTWarn(tag, "Clue save awaiting terrain: ${error.message}")
                CaltopoClient.ShowToast(error.message ?: "Terrain is unavailable; your clue is still open.")
            } catch (error: kotlinx.coroutines.CancellationException) {
                throw error
            } catch (error: Exception) {
                CTError(tag, "Unable to prepare clue submission", error)
                CaltopoClient.ShowToast("Clue could not be saved locally; it was not submitted.")
            } finally {
                clueSaveInProgress = false
                // Failure keeps the form and allows a retry. Success clears only this report.
                val stillOpen = pendingClue?.timestamp == clue.timestamp &&
                    pendingClue?.designator == clue.designator
                if (stillOpen) {
                    startPendingBindingRefresh()
                    if (pendingClue?.gimbalAngleConfirmed == true) {
                        requestDemClueProjectionRefresh(clue.designator)
                    }
                }
            }
        }
    }

    private val _unpublishedClueDelete = MutableStateFlow<String?>(null)
    val unpublishedClueDelete: StateFlow<String?> = _unpublishedClueDelete.asStateFlow()
    private var unpublishedClueDeleteAction: (() -> Unit)? = null

    /**
     * Pending and failed clues are not on the map yet. Deleting them is permanent, so confirm first.
     * The "marker remains" toast is only for a clue CalTopo already accepted.
     */
    fun deleteLocalMapMarker(markerId: String, onDeleted: () -> Unit = {}) {
        val record = localClueRecordsById[markerId]
        if (record != null && record.publishToCaltopo && record.uploadState != "published") {
            unpublishedClueDeleteAction = { performDeleteLocalMapMarker(markerId, onDeleted) }
            _unpublishedClueDelete.value = record.title.ifBlank { "This clue" }
            return
        }
        performDeleteLocalMapMarker(markerId, onDeleted)
    }

    fun confirmUnpublishedClueDelete() {
        val action = unpublishedClueDeleteAction
        dismissUnpublishedClueDelete()
        action?.invoke()
    }

    fun dismissUnpublishedClueDelete() {
        unpublishedClueDeleteAction = null
        _unpublishedClueDelete.value = null
    }

    private fun performDeleteLocalMapMarker(markerId: String, onDeleted: () -> Unit) {
        viewModelScope.launch {
            val marker = localMapMarkers.firstOrNull { it.id == markerId } ?: return@launch
            val deletedRecord = localClueRecordsById[markerId]
            // Cancel / ignore in-flight upload for this id immediately so a late success
            // cannot rewrite clues.json after the tombstone lands.
            endClueUpload(markerId)
            clueUploadBackoff.reset(markerId)
            permanentClueFailureStreak.remove(markerId)
            missingCluePhotoLogged.remove(markerId)
            // Optimistic UI: remove from the list before storage prepare finishes.
            ++clueHydrationGeneration
            removeLocalMapMarkerById(localMapMarkers, markerId)
            localClueRecordsById.remove(markerId)
            localClueSnapshotsById.remove(markerId)
            _pendingClueUploads.value = _pendingClueUploads.value.filter { it.id != markerId }
            val replacement = localMapMarkers.lastOrNull { it.title.trim() == marker.title.trim() }
            val replacementSnapshot = replacement?.let { localClueSnapshotsById[it.id] }
            if (replacementSnapshot == null) clueSnapshotRefsByTitle.remove(marker.title.trim())
            else clueSnapshotRefsByTitle[marker.title.trim()] = replacementSnapshot
            // Clue storage is session-cached after the first verify/prepare. Only announce when
            // a genuine first-time open is still running after ~1s; never toast on later deletes.
            val openingToast = launch {
                if (org.ncssar.rid2caltopo.storage.OperationalStorage.cluesReady()) return@launch
                delay(1_000L)
                if (!isActive) return@launch
                CaltopoClient.ShowToast("Opening clue storage…")
            }
            val removed = try {
                withContext(Dispatchers.IO) {
                    clueDiskMutex.withLock { localClueStore.delete(markerId) }
                }
            } catch (error: Exception) {
                CTError(tag, "deleteLocalMapMarker: unable to delete id=$markerId", error)
                CaltopoClient.ShowToast("Local clue copy could not be deleted.")
                false
            } finally {
                openingToast.cancel()
            }
            if (!removed) {
                // Tombstone/write failed — restore UI from disk on next hydrate.
                hydrateLocalClues(currentLocalClueMapKey())
                return@launch
            }
            deletedRecord?.let { scheduleArchiveRewrite(it) }
            val toast = if (deletedRecord?.uploadState == "published")
                "Local clue copy deleted; its CalTopo marker remains."
            else "Local clue copy deleted."
            CaltopoClient.ShowToast(toast)
            CTDebug(tag, "deleteLocalMapMarker: deleted local copy id=$markerId state=${deletedRecord?.uploadState}")
            onDeleted()
        }
    }

    fun cancelPendingClue() {
        if (!clueSaveInProgress) clearPendingClue()
    }

    private fun clearPendingClue() {
        clueCaptureJob?.cancel()
        clueCaptureJob = null
        clueProjectionJob?.cancel()
        clueProjectionJob = null
        pendingBindingJob?.cancel()
        pendingBindingJob = null
        _pendingClue.value = null
    }

    private var pendingBindingJob: Job? = null
    private var archiveRewriteJob: Job? = null
    @Volatile private var archiveRewriteAgain = false

    /** Waypoints of the clue's flight available right now (empty once that flight is over). */
    private fun bindingPointsFor(binding: org.ncssar.rid2caltopo.data.ClueBinding, droneSpec: CtDroneSpec?):
        List<org.ncssar.rid2caltopo.data.ClueBindingPoint> {
        val flightId = binding.flightId
        if (flightId != null) return org.ncssar.rid2caltopo.data.WaypointTrack.GetBindingPointsForFlight(flightId).orEmpty()
        // No track existed at capture: a track that started since may still bind it.
        return droneSpec?.let { org.ncssar.rid2caltopo.data.WaypointTrack.GetBindingPointsSnapshot(it) }.orEmpty()
    }

    /** The pending clue's binding against the waypoints available now. */
    private fun currentBinding(clue: PendingClue): org.ncssar.rid2caltopo.data.ClueBinding? {
        val binding = clue.binding ?: return null
        val points = bindingPointsFor(binding, clue.droneSpec)
        val withFlight = if (binding.flightId == null && points.isNotEmpty())
            binding.copy(flightId = org.ncssar.rid2caltopo.data.WaypointTrack.GetLiveFlightId(clue.droneSpec)) else binding
        return org.ncssar.rid2caltopo.data.ClueBinder.refresh(withFlight, points)
    }

    /**
     * Submit binds once more to the waypoint nearest the capture among those available now; that
     * binding is final (never revisited after Submit). A clue projected from its waypoint
     * recomputes the projection from the new origin (same gimbal/heading); never translates an old
     * hit and never substitutes the drone/waypoint as the clue position.
     */
    private fun bindAtSubmit(clue: PendingClue): PendingClue {
        val submitted = currentBinding(clue) ?: return clue
        val shift = org.ncssar.rid2caltopo.data.ClueBinder.originShift(clue.binding, submitted)
            ?: return clue.copy(binding = submitted)
        val (_, to) = shift
        val knownGround = clue.knownDemGroundMeters
            ?: clue.alt.takeIf { clue.terrainProjectionApplied || clue.demSource != null }
        val projection = projectClueLocation(
            droneLat = to.latitude,
            droneLng = to.longitude,
            droneAlt = to.altitudeMeters ?: clue.droneAlt,
            headingDeg = clue.headingDeg,
            aglMeters = clue.projectionHeightMeters,
            gimbalAngleDeg = clue.gimbalAngleDeg,
            knownGroundElevationMeters = knownGround,
        )
        CTDebug(tag, "Submit re-bound to a nearer waypoint " + org.ncssar.rid2caltopo.data.ClueBindingText.formSummary(submitted))
        return clue.copy(
            binding = submitted,
            lat = projection.lat,
            lng = projection.lng,
            alt = projection.alt,
            droneLat = to.latitude,
            droneLng = to.longitude,
            droneAlt = to.altitudeMeters ?: clue.droneAlt,
            // Flat recompute keeps Submit unblocked; post-save DEM refine updates from this origin.
            terrainProjectionApplied = false,
            demSource = null,
            demResolutionMeters = null,
            demSampleStale = false,
            knownDemGroundMeters = knownGround,
        )
    }

    /** While the form is open, re-binds as waypoints arrive and re-projects from a nearer waypoint origin. */
    private fun startPendingBindingRefresh() {
        pendingBindingJob?.cancel()
        pendingBindingJob = viewModelScope.launch {
            while (true) {
                val clue = _pendingClue.value ?: break
                val binding = clue.binding ?: break
                if (clueSaveInProgress) break
                val next = withContext(Dispatchers.Default) { currentBinding(clue) } ?: break
                // A new edit/capture may have arrived while the worker scanned the flight.
                if (_pendingClue.value !== clue) continue
                if (next != binding) {
                    val origin = next.nearest
                    val moveOrigin = binding.originIsWaypoint && origin != null && origin != binding.nearest
                    _pendingClue.value = if (moveOrigin && origin != null) {
                        val knownGround = clue.knownDemGroundMeters
                            ?: clue.alt.takeIf { clue.terrainProjectionApplied || clue.demSource != null }
                        val projection = projectClueLocation(
                            droneLat = origin.latitude,
                            droneLng = origin.longitude,
                            droneAlt = origin.altitudeMeters ?: clue.droneAlt,
                            headingDeg = clue.headingDeg,
                            aglMeters = clue.projectionHeightMeters,
                            gimbalAngleDeg = clue.gimbalAngleDeg,
                            knownGroundElevationMeters = knownGround,
                        )
                        CTDebug(tag, "Pending clue origin moved to nearer waypoint " +
                            org.ncssar.rid2caltopo.data.ClueBindingText.formSummary(next))
                        clue.copy(binding = next, droneLat = origin.latitude, droneLng = origin.longitude,
                            droneAlt = origin.altitudeMeters ?: clue.droneAlt,
                            lat = projection.lat, lng = projection.lng, alt = projection.alt,
                            terrainProjectionApplied = false, demSource = null, demResolutionMeters = null, demSampleStale = false,
                            knownDemGroundMeters = knownGround)
                    } else {
                        clue.copy(binding = next)
                    }
                    // Origin moves get a hard-capped local bind try only; never an unbounded EPQS walk.
                    // Wait for SEI pitch or a committed manual pitch before terrain.
                    if (moveOrigin && clue.gimbalAngleConfirmed) {
                        requestDemClueProjectionRefresh(
                            clue.designator,
                            bindTimeoutMs = CLUE_BIND_TERRAIN_TIMEOUT_MS,
                        )
                    }
                }
                kotlinx.coroutines.delay(500L)
            }
        }
    }

    /** Queues a durable KMZ rewrite when [record]'s flight has already been archived, then runs the queue. */
    private fun scheduleArchiveRewrite(record: AndroidClueRecord?) {
        if (archiveRewriteJob?.isActive == true) {
            archiveRewriteAgain = true
            if (record == null) return
        }
        val previous = archiveRewriteJob
        archiveRewriteJob = viewModelScope.launch(Dispatchers.IO) {
            previous?.join()
            try {
                val flightId = record?.binding?.flightId
                if (flightId != null && org.ncssar.rid2caltopo.data.WaypointTrack.IsLiveFlight(flightId)) return@launch
                if (record != null) org.ncssar.rid2caltopo.data.FlightArchiveStore.enqueueRewrite(record)
                do {
                    archiveRewriteAgain = false
                    val changed = org.ncssar.rid2caltopo.data.FlightArchiveStore.processRewrites()
                    if (changed.isNotEmpty()) withContext(Dispatchers.Main) {
                        changed.forEach { changedRecord ->
                            val index = localMapMarkers.indexOfFirst { it.id == changedRecord.id }
                            if (index >= 0) localMapMarkers[index] = changedRecord.toLocalMapMarker()
                        }
                    }
                } while (archiveRewriteAgain)
            } catch (error: Exception) {
                CTError(tag, "Flight KMZ rewrite failed; it stays queued", error)
            }
        }
    }

    private fun requestDemClueProjectionRefresh(
        designator: String,
        bindTimeoutMs: Long? = null,
    ) {
        val clue = _pendingClue.value ?: return
        if (clue.designator != designator) return
        clueProjectionJob?.cancel()
        val snapshotGimbal = clue.gimbalAngleDeg
        val snapshotHeading = clue.headingDeg
        clueProjectionJob = viewModelScope.launch(Dispatchers.Default) {
            ClueTerrainDiagnostics.beginClueTerrainTask()
            try {
                val dem = altitudeCoordinator.demElevationService
                // One catalog rebuild for this form walk — never per ray-march step.
                val catalogStartedNs = System.nanoTime()
                dem.prepareLocalCatalogForClueSampling()
                val catalogMs = (System.nanoTime() - catalogStartedNs) / 1_000_000.0
                ensureActive()
                val quickTimeout = bindTimeoutMs ?: CLUE_BIND_TERRAIN_TIMEOUT_MS
                val quickTiming = ClueRayMarchTiming(catalogMs = catalogMs)
                val quick = withTimeoutOrNull(quickTimeout) {
                    refineCapturedClueTerrainLocalSession(clue, dem, quickTiming)
                }
                android.util.Log.i(tag, quickTiming.infoLine() + " stage=bind-${quickTimeout}ms")
                if (quick != null && quick.terrainProjectionApplied) {
                    applyPendingClueTerrainRefine(
                        designator = designator,
                        original = clue,
                        refined = quick,
                        snapshotGimbal = snapshotGimbal,
                        snapshotHeading = snapshotHeading,
                        stage = "bind-${quickTimeout}ms",
                    )
                }
                ensureActive()
                // Longer local-only pass still hard-capped; Submit never waits on this job.
                val asyncTiming = ClueRayMarchTiming(catalogMs = catalogMs)
                val refined = withTimeoutOrNull(CLUE_FORM_TERRAIN_TIMEOUT_MS) {
                    refineCapturedClueTerrainLocalSession(
                        clue = _pendingClue.value?.takeIf {
                            it.designator == clue.designator && it.timestamp == clue.timestamp
                        } ?: clue,
                        dem = dem,
                        rayMarchTiming = asyncTiming,
                    )
                }
                android.util.Log.i(tag, asyncTiming.infoLine() + " stage=async")
                if (refined == null) {
                    android.util.Log.i(
                        tag,
                        clueProjectionMethodLogLine(
                            clueLat = clue.lat,
                            clueLng = clue.lng,
                            droneLat = clue.droneLat,
                            droneLng = clue.droneLng,
                            gimbalPitchDeg = clue.gimbalAngleDeg,
                            gimbalYawDeg = clue.headingDeg,
                            terrainProjectionApplied = false,
                            demSource = null,
                            flatFallbackReason = "terrain refine timed out",
                        ) + " stage=async",
                    )
                    return@launch
                }
                applyPendingClueTerrainRefine(
                    designator = designator,
                    original = clue,
                    refined = refined,
                    snapshotGimbal = snapshotGimbal,
                    snapshotHeading = snapshotHeading,
                    stage = "async",
                )
            } finally {
                ClueTerrainDiagnostics.endClueTerrainTask()
            }
        }
    }

    private suspend fun applyPendingClueTerrainRefine(
        designator: String,
        original: PendingClue,
        refined: PendingClue,
        snapshotGimbal: Double,
        snapshotHeading: Double?,
        stage: String,
    ) {
        withContext(Dispatchers.Main) {
            val current = _pendingClue.value ?: return@withContext
            // Height may change after DEM recovery; do not treat that as stale. Gimbal/heading/origin still must match.
            if (current.designator != original.designator ||
                current.timestamp != original.timestamp ||
                current.droneLat != original.droneLat ||
                current.droneLng != original.droneLng ||
                current.droneAlt != original.droneAlt ||
                current.headingDeg != snapshotHeading ||
                current.gimbalAngleDeg != snapshotGimbal) {
                CTDebug(tag, "requestDemClueProjectionRefresh($designator): discarded stale refinement stage=$stage")
                return@withContext
            }
            _pendingClue.value = current.copy(
                lat = refined.lat, lng = refined.lng, alt = refined.alt,
                aglMeters = refined.aglMeters, aglSourceLabel = refined.aglSourceLabel,
                projectionHeightMeters = refined.projectionHeightMeters,
                projectionHeightSourceLabel = refined.projectionHeightSourceLabel,
                terrainProjectionApplied = refined.terrainProjectionApplied,
                demSource = refined.demSource, demResolutionMeters = refined.demResolutionMeters,
                demSampleStale = refined.demSampleStale,
                knownDemGroundMeters = refined.knownDemGroundMeters
                    ?: refined.alt.takeIf { refined.terrainProjectionApplied }
                    ?: current.knownDemGroundMeters,
            )
            android.util.Log.i(
                tag,
                clueProjectionMethodLogLine(
                    clueLat = refined.lat,
                    clueLng = refined.lng,
                    droneLat = refined.droneLat,
                    droneLng = refined.droneLng,
                    gimbalPitchDeg = refined.gimbalAngleDeg,
                    gimbalYawDeg = refined.headingDeg,
                    terrainProjectionApplied = refined.terrainProjectionApplied,
                    demSource = refined.demSource,
                ) + " stage=$stage"
            )
            CTDebug(tag, String.format(
                Locale.US,
                "requestDemClueProjectionRefresh(%s): refined projectedAlt=%.1f headingDeg=%s aglM=%s gimbalDeg=%.1f terrainApplied=%s demSource=%s demResolutionM=%s stage=%s",
                designator,
                refined.alt,
                refined.headingDeg?.let { String.format(Locale.US, "%.1f", it) } ?: "null",
                refined.aglMeters?.let { String.format(Locale.US, "%.1f", it) } ?: "null",
                refined.gimbalAngleDeg,
                refined.terrainProjectionApplied,
                refined.demSource ?: "none",
                refined.demResolutionMeters?.let { String.format(Locale.US, "%.1f", it) } ?: "unknown",
                stage,
            ))
        }
    }

    private fun schedulePostSaveClueTerrainRefine(
        record: AndroidClueRecord,
        clue: PendingClue,
        publishToCaltopo: Boolean,
    ) {
        viewModelScope.launch(Dispatchers.Default) {
            ClueTerrainDiagnostics.beginClueTerrainTask()
            try {
                val dem = altitudeCoordinator.demElevationService
                val catalogStartedNs = System.nanoTime()
                dem.prepareLocalCatalogForClueSampling()
                val catalogMs = (System.nanoTime() - catalogStartedNs) / 1_000_000.0
                ensureActive()
                val timing = ClueRayMarchTiming(catalogMs = catalogMs)
                val refined = withTimeoutOrNull(CLUE_POST_SAVE_TERRAIN_TIMEOUT_MS) {
                    refineCapturedClueTerrainLocalSession(clue, dem, timing)
                } ?: run {
                    android.util.Log.i(tag, timing.infoLine() + " stage=post-save id=${record.id}")
                    android.util.Log.i(
                        tag,
                        clueProjectionMethodLogLine(
                            clueLat = clue.lat,
                            clueLng = clue.lng,
                            droneLat = clue.droneLat,
                            droneLng = clue.droneLng,
                            gimbalPitchDeg = clue.gimbalAngleDeg,
                            gimbalYawDeg = clue.headingDeg,
                            terrainProjectionApplied = false,
                            demSource = null,
                            flatFallbackReason = "terrain refine timed out",
                        ) + " stage=post-save id=${record.id}",
                    )
                    android.util.Log.i(
                        tag,
                        "Clue terrain refine timed out stage=post-save id=${record.id} timeoutMs=$CLUE_POST_SAVE_TERRAIN_TIMEOUT_MS",
                    )
                    return@launch
                }
                android.util.Log.i(tag, timing.infoLine() + " stage=post-save id=${record.id}")
                android.util.Log.i(
                    tag,
                    clueProjectionMethodLogLine(
                        clueLat = refined.lat,
                        clueLng = refined.lng,
                        droneLat = refined.droneLat,
                        droneLng = refined.droneLng,
                        gimbalPitchDeg = refined.gimbalAngleDeg,
                        gimbalYawDeg = refined.headingDeg,
                        terrainProjectionApplied = refined.terrainProjectionApplied,
                        demSource = refined.demSource,
                        flatFallbackReason = null,
                    ) + " stage=post-save id=${record.id}"
                )
                if (!refined.terrainProjectionApplied) return@launch
                val baseline = clueStorage {
                    clueDiskMutex.withLock {
                        localClueStore.recordsForMap(record.mapKey).firstOrNull { it.id == record.id } ?: record
                    }
                }.getOrDefault(record)
                val moved = cluePositionMoved(baseline.lat, baseline.lng, refined.lat, refined.lng)
                val updatedDescription = applyingTerrainProjectionDescription(
                    description = baseline.description,
                    demSource = refined.demSource,
                    demResolutionMeters = refined.demResolutionMeters,
                    demSampleStale = refined.demSampleStale,
                )
                // Preserve uploadState from the live store so a concurrent publish is not rolled back.
                val updated = baseline.copy(
                    lat = refined.lat,
                    lng = refined.lng,
                    alt = refined.alt,
                    description = updatedDescription,
                )
                clueStorage {
                    clueDiskMutex.withLock { localClueStore.update(listOf(updated)) }
                }.onSuccess {
                    withContext(Dispatchers.Main) {
                        localClueRecordsById[updated.id] = updated
                        val index = localMapMarkers.indexOfFirst { it.id == updated.id }
                        if (index >= 0) localMapMarkers[index] = updated.toLocalMapMarker()
                    }
                    val offset = clueUploadOffsetMeters(
                        updated.lat,
                        updated.lng,
                        refined.droneLat,
                        refined.droneLng,
                    )
                    android.util.Log.i(
                        tag,
                        clueTerrainRefineAppliedLogLine(updated.id, offset),
                    )
                    if (moved && publishToCaltopo) {
                        // Marker may not exist yet if upload is still in flight.
                        if (updated.uploadState.equals("published", ignoreCase = true)) {
                            pendingCaltopoTerrainEdits.remove(updated.id)
                            editPublishedClueMarkerPosition(updated)
                        } else {
                            pendingCaltopoTerrainEdits.add(updated.id)
                        }
                    }
                }.onFailure { error ->
                    CTError(tag, "Clue terrain refine could not update local record id=${record.id}", Exception(error))
                }
            } finally {
                ClueTerrainDiagnostics.endClueTerrainTask()
            }
        }
    }

    private suspend fun flushPendingClueTerrainMarkerEdit(clueId: String, mapKey: String) {
        if (!pendingCaltopoTerrainEdits.remove(clueId)) return
        val latest = localClueRecordsById[clueId] ?: clueStorage {
            clueDiskMutex.withLock {
                localClueStore.recordsForMap(mapKey).firstOrNull { it.id == clueId }
            }
        }.getOrNull() ?: return
        // Deferred refine must wait until publish created the MapMediaObject link.
        if (!latest.uploadState.equals("published", ignoreCase = true)) {
            pendingCaltopoTerrainEdits.add(clueId)
            return
        }
        editPublishedClueMarkerPosition(latest)
    }

    private suspend fun flushPendingPublishedClueTerrainEdits(mapKey: String) {
        val pendingIds = pendingCaltopoTerrainEdits.toList()
        for (clueId in pendingIds) {
            flushPendingClueTerrainMarkerEdit(clueId, mapKey)
        }
    }

    private suspend fun editPublishedClueMarkerPosition(record: AndroidClueRecord) {
        val mapId = record.mapKey.removePrefix("map:").takeIf { record.mapKey.startsWith("map:") && it.isNotBlank() }
            ?: return
        val teamId = record.destinationTeamId.takeIf { it.isNotBlank() } ?: return
        val folder = withContext(Dispatchers.IO) {
            org.ncssar.rid2caltopo.data.CaltopoMap.resolveTrackFolderIdForClue()
        } ?: return
        val outcome = kotlinx.coroutines.CompletableDeferred<org.ncssar.rid2caltopo.data.CaltopoOp>()
        org.ncssar.rid2caltopo.data.CaltopoSession.UpdateStoredPhotoGeometry(
            mapId,
            teamId,
            record.resolvedMarkerId(),
            record.resolvedLinkId(),
            record.lat,
            record.lng,
            record.title,
            record.publishedDescription,
            folder,
            record.createdAtMs,
        ) { result -> outcome.complete(result) }
        val result = outcome.await()
        if (result.success()) {
            android.util.Log.i(tag, "CalTopo clue geometry edited id=${record.id}")
        } else {
            // Retry via the pending-upload wake queue once the media link exists.
            pendingCaltopoTerrainEdits.add(record.id)
            CTWarn(
                tag,
                "CalTopo clue geometry edit failed id=${record.id} code=${result.responseCode}",
            )
        }
    }

    private suspend fun repairDriftedCluePhotoGeometry(record: AndroidClueRecord, mapId: String, teamId: String) {
        val outcome = kotlinx.coroutines.CompletableDeferred<org.ncssar.rid2caltopo.data.CaltopoOp>()
        org.ncssar.rid2caltopo.data.CaltopoSession.RepairDriftedStoredPhotoLink(
            mapId,
            teamId,
            record.resolvedMarkerId(),
            record.resolvedLinkId(),
        ) { result -> outcome.complete(result) }
        val result = outcome.await()
        if (!result.success()) {
            CTWarn(tag, "Clue photo geometry repair failed id=${record.id} code=${result.responseCode}")
        }
    }

    fun anomalyConfigFor(designator: String): AnomalyConfig {
        return effectiveAnomalyConfigFor(designator)
    }

    fun resolvedAppearanceModeFor(designator: String): AppearanceAnomalyMode {
        return anomalyConfigFor(designator).resolvedAppearanceMode()
    }

    fun setAnomalyDetectorMode(designator: String, mode: AnomalyDetectorMode) {
        updateAnomalyConfig(designator) { current ->
            current.withDetectorMode(mode)
        }
    }

    fun resetAnomalyRealtimeDefaults(designator: String) {
        updateAnomalyConfig(designator) { current ->
            current.resetToRealtimeDefaults(
            )
        }
    }

    fun toggleAnomalyAlgorithm(designator: String, algorithm: AnomalyAlgorithm) {
        updateAnomalyConfig(designator) { current ->
            current.toggledAlgorithm(algorithm)
        }
    }

    fun toggleShowHotOverlay(designator: String) {
        updateAnomalyConfig(designator) { current ->
            current.copy(showHotOverlay = !current.showHotOverlay)
        }
    }

    fun toggleShowGuideBoxes(designator: String) {
        updateAnomalyConfig(designator) { current ->
            current.copy(showGuideBoxes = !current.showGuideBoxes)
        }
    }

    fun toggleShowCandidateBlobs(designator: String) {
        updateAnomalyConfig(designator) { current ->
            current.copy(showCandidateBlobs = !current.showCandidateBlobs)
        }
    }

    fun toggleAnomalyTroubleshootingDebug(designator: String) {
        updateAnomalyConfig(designator) { current ->
            current.copy(troubleshootingDebug = !current.troubleshootingDebug)
        }
    }

    fun setPersonRelevanceMode(designator: String, mode: PersonRelevanceMode) {
        updateAnomalyConfig(designator) { current ->
            current.copy(personRelevanceMode = mode)
        }
    }

    fun toggleSaliencyEnabled(designator: String) {
        updateAnomalyConfig(designator) { current ->
            current.copy(saliencyEnabled = !current.saliencyEnabled)
        }
    }

    fun setAppearanceAnomalySelection(designator: String, selection: AppearanceAnomalySelection) {
        updateAnomalyConfig(designator) { current ->
            current.withAppearanceSelection(selection)
        }
    }

    fun cycleAnomalyFrameStride(designator: String) {
        val frameStrideSteps = listOf(1, 2, 3, 4, 6, 8, 10)
        updateAnomalyConfig(designator) { current ->
            val idx = frameStrideSteps.indexOf(current.frameStride)
            val next = if (idx < 0) frameStrideSteps[0] else frameStrideSteps[(idx + 1) % frameStrideSteps.size]
            current.copy(frameStride = next)
        }
    }

    fun setAnomalyStrideMode(designator: String, strideMode: AnomalyStrideMode) {
        updateAnomalyConfig(designator) { current ->
            current.copy(strideMode = strideMode)
        }
    }

    fun setAnomalyFrameStride(designator: String, frameStride: Int) {
        updateAnomalyConfig(designator) { current ->
            current.copy(frameStride = frameStride.coerceIn(1, 33))
        }
    }

    fun setAnomalyAdaptiveStride(
        designator: String,
        minStrideFrames: Int,
        maxStrideSeconds: Float,
    ) {
        updateAnomalyConfig(designator) { current ->
            current.copy(
                adaptiveMinStrideFrames = minStrideFrames.coerceIn(2, 33),
                adaptiveMaxStrideSeconds = maxStrideSeconds.coerceIn(0.1f, 10.0f),
            )
        }
    }

    fun cycleAnomalyPixelStep(designator: String) {
        val pixelStepSteps = listOf(0, 1, 2, 3, 4)
        updateAnomalyConfig(designator) { current ->
            val idx = pixelStepSteps.indexOf(current.pixelStep.coerceIn(0, 4))
            val next = if (idx < 0) pixelStepSteps[0] else pixelStepSteps[(idx + 1) % pixelStepSteps.size]
            current.copy(pixelStep = next)
        }
    }

    fun setAnomalyPixelStep(designator: String, pixelStep: Int) {
        updateAnomalyConfig(designator) { current ->
            current.copy(pixelStep = pixelStep.coerceIn(0, 8))
        }
    }

    fun cycleAnomalySensitivity(designator: String) {
        val sensitivitySteps = listOf(0.25f, 0.60f, 0.90f)
        updateAnomalyConfig(designator) { current ->
            val currentClamped = current.sensitivity.coerceIn(0f, 1f)
            val idx = sensitivitySteps.indexOfFirst { kotlin.math.abs(it - currentClamped) < 0.01f }
            val next = if (idx < 0) sensitivitySteps[1] else sensitivitySteps[(idx + 1) % sensitivitySteps.size]
            current.copy(sensitivity = next)
        }
    }

    fun setAnomalySensitivity(designator: String, sensitivity: Float) {
        updateAnomalyConfig(designator) { current ->
            current.copy(sensitivity = sensitivity.coerceIn(0f, 1f))
        }
    }

    fun setMotionEvidenceSensitivity(designator: String, sensitivity: Float) {
        updateAnomalyConfig(designator) { current ->
            current.copy(motionEvidenceSensitivity = sensitivity.coerceIn(0f, 1f))
        }
    }

    fun cycleMotionEvidenceSensitivity(designator: String) {
        val sensitivitySteps = listOf(0.25f, 0.60f, 0.90f)
        updateAnomalyConfig(designator) { current ->
            val currentClamped = current.motionEvidenceSensitivity.coerceIn(0f, 1f)
            val idx = sensitivitySteps.indexOfFirst { kotlin.math.abs(it - currentClamped) < 0.01f }
            val next = if (idx < 0) sensitivitySteps[1] else sensitivitySteps[(idx + 1) % sensitivitySteps.size]
            current.copy(motionEvidenceSensitivity = next)
        }
    }

    fun setScanZone(designator: String, scanZone: Float) {
        updateAnomalyConfig(designator) { current ->
            current.copy(scanZone = scanZone.coerceIn(0.5f, 1.0f))
        }
    }

    fun cycleMinHits(designator: String) {
        updateAnomalyConfig(designator) { current ->
            val next = if (current.minHits >= 5) 1 else current.minHits + 1
            current.copy(minHits = next)
        }
    }

    fun setMinHits(designator: String, minHits: Int) {
        updateAnomalyConfig(designator) { current ->
            current.copy(minHits = minHits.coerceIn(1, 10))
        }
    }

    fun setColorTargetCandidateLimit(designator: String, limit: Int) {
        updateAnomalyConfig(designator) { current ->
            current.copy(colorTargetCandidateLimit = limit.coerceIn(1, 4))
        }
    }

    fun setTargetColorFamilyMask(designator: String, mask: Int) {
        updateAnomalyConfig(designator) { current ->
            current.copy(targetColorFamilyMask = mask and TargetColorFamily.allowedMask)
        }
    }

    fun cycleAnomalyThermalPolarity(designator: String) {
        updateAnomalyConfig(designator) { current ->
            current.copy(thermalPolarity = current.thermalPolarity.next())
        }
    }

    fun cycleAnomalyRegistrationMode(designator: String) {
        updateAnomalyConfig(designator) { current ->
            val next = when (current.registrationMode) {
                MotionRegistrationMode.Gmv -> MotionRegistrationMode.Affine
                MotionRegistrationMode.Affine -> MotionRegistrationMode.Gmv
            }
            current.copy(registrationMode = next)
        }
    }

    fun cycleAnomalyMovementEstimatorMode(designator: String) {
        updateAnomalyConfig(designator) { current ->
            current.copy(movementEstimatorMode = current.movementEstimatorMode.next())
        }
    }

    fun setAnomalyMovementEstimatorMode(designator: String, mode: MovementEstimatorMode) {
        updateAnomalyConfig(designator) { current ->
            current.copy(movementEstimatorMode = mode)
        }
    }

    fun setAnomalyThermalMinDelta(designator: String, thermalMinDelta: Float) {
        updateAnomalyConfig(designator) { current ->
            current.copy(thermalMinDelta = thermalMinDelta.coerceIn(1.0f, 64.0f))
        }
    }

    fun setAnomalySmallTargetScreenFraction(designator: String, fraction: Float) {
        updateAnomalyConfig(designator) { current ->
            current.copy(smallTargetScreenFraction = fraction.coerceIn(0.0015f, 0.03f))
        }
    }

    private fun buildTelemetrySummary(
        designator: String,
        droneSpec: CtDroneSpec,
        telemetry: StreamTelemetrySnapshot?,
        coordinateDisplayFormat: CoordinateDisplayFormat,
        djiCameraSample: StreamCameraTelemetrySample? = null,
    ): String? {
        val ridTelemetry = droneSpec.lastPositionTelemetry
        if (telemetry == null && ridTelemetry == null) return null

        val lines = mutableListOf<String>()
        lines += "Designator: ${streamTelemetrySummaryDesignatorLabel(designator, droneSpec)}"
        lines += "Telemetry:"
        val primaryDronePosition = CoordinateFormatter.format(
            droneSpec.lastLat,
            droneSpec.lastLng,
            coordinateDisplayFormat,
        ).removePrefix("loc:")
        lines += String.format(
            Locale.US,
            "  Drone position (%s): %s alt %s",
            coordinateDisplayFormat.label,
            primaryDronePosition,
            Units.current.length(droneSpec.lastAlt),
        )
        if (coordinateDisplayFormat != CoordinateDisplayFormat.DECIMAL) {
            lines += String.format(
                Locale.US,
                "  Drone position (Decimal): %.6f, %.6f",
                droneSpec.lastLat,
                droneSpec.lastLng,
            )
        }

        // First three: Heading, AGL, ATO — use values computed by DroneAltitudeCoordinator
        val display = streamTelemetryDisplayState(
            streamDesignator = designator,
            pairedMappedId = droneSpec.mappedId,
            displayStateByDesignator = altitudeCoordinator.displayStateByDesignator
        )
        lines += if (display?.headingDeg != null)
            String.format(Locale.US, "  Heading: %.1f\u00b0", display.headingDeg)
        else
            "  Heading: N/A"
        lines += if (display?.aglFt != null)
            "  AGL: ${Units.current.feet(display.aglFt)}"
        else
            "  AGL: N/A"
        lines += if (display?.atoFt != null)
            "  ATO: ${Units.current.feet(display.atoFt)}"
        else
            "  ATO: N/A"

        // Remaining RID telemetry
        ridTelemetry?.let { rid ->
            rid.aircraftAltitudeRateFpm?.let { lines += "  Vertical rate: ${Units.current.climb(it * 0.3048 / 60)}" }
            rid.aircraftGsKnots?.let { lines += "  Ground speed: ${Units.current.speed(it / 1.9438444924406)}" }
            rid.aircraftTrackDeg?.let { lines += String.format(Locale.US, "  Track: %.1f\u00b0", it) }
        }

        // Stream telemetry
        telemetry?.let {
            telemetry.latestRemoteId?.let { lines += "  RID (stream): $it" }
            if (telemetry.remoteIdCandidates.isNotEmpty()) {
                lines += "  RID candidates: ${telemetry.remoteIdCandidates.joinToString(",")}"
            }
            if (telemetry.sourceTag != "dji-sei-245" &&
                telemetry.latitude != null && telemetry.longitude != null) {
                val altText = telemetry.altitudeMeters?.let {
                    ", alt=${Units.current.length(it)}"
                } ?: ""
                lines += String.format(Locale.US, "  Stream position: %.6f, %.6f%s", telemetry.latitude, telemetry.longitude, altText)
            }
            val diagnosticTilt = if (telemetry.sourceTag == "dji-sei-245") {
                djiCameraSample?.rawTiltDeg
            } else {
                telemetry.gimbalPitchDeg
            }
            diagnosticTilt?.let { raw ->
                val calibrated = if (telemetry.sourceTag == "dji-sei-245") {
                    DjiCameraOrientation.calibratedTiltDeg(raw)
                } else null
                lines += calibrated?.let {
                    String.format(Locale.US, "  Camera tilt: %.1f\u00b0 (raw %.1f\u00b0)", it, raw)
                } ?: String.format(Locale.US, "  Gimbal pitch: %.1f\u00b0", raw)
            }
            val diagnosticYaw = if (telemetry.sourceTag == "dji-sei-245") {
                djiCameraSample?.rawCameraAzimuthDeg
            } else {
                telemetry.cameraYawDeg
            }
            diagnosticYaw?.let { raw ->
                lines += if (telemetry.sourceTag == "dji-sei-245") {
                    String.format(Locale.US, "  DJI raw azimuth encoder: %.1f\u00b0", raw)
                } else {
                    String.format(Locale.US, "  Camera yaw: %.1f\u00b0", raw)
                }
            }
            telemetry.horizontalFovDeg?.let { lines += String.format(Locale.US, "  Horizontal FOV: %.2f\u00b0", it) }
            telemetry.verticalFovDeg?.let { lines += String.format(Locale.US, "  Vertical FOV: %.2f\u00b0", it) }
            telemetry.sourceTag?.let { src ->
                val confidenceText = telemetry.confidence?.let { String.format(Locale.US, "%.2f", it) } ?: "n/a"
                lines += "  Telemetry source: $src (confidence=$confidenceText)"
            }
            (djiCameraSample?.sourceTimestampUs ?: telemetry.sourceTimestampUs)
                ?.let { lines += "  Telemetry timestamp(us): $it" }
        }
        djiCameraSample?.let { sample ->
            if (sample.latitudeDeg != null && sample.longitudeDeg != null) {
                lines += String.format(
                    Locale.US,
                    "  DJI SEI aircraft position: %.7f, %.7f relative-up %s",
                    sample.latitudeDeg,
                    sample.longitudeDeg,
                    Units.current.length(sample.relativeUpMeters ?: 0.0, 1),
                )
                lines += "  Clue aircraft position source: DJI SEI local displacement"
            }
            if (sample.referenceLatitudeDeg != null && sample.referenceLongitudeDeg != null) {
                lines += String.format(
                    Locale.US,
                    "  DJI SEI home/reference: %.7f, %.7f datum alt %s",
                    sample.referenceLatitudeDeg,
                    sample.referenceLongitudeDeg,
                    sample.referenceAltitudeMeters?.let { Units.current.length(it, 1) }
                        ?: "N/A",
                )
            }
        }
        return lines.joinToString("\n")
    }

    private fun appendTelemetrySummary(description: String, summary: String?): String {
        if (summary.isNullOrBlank()) return description
        if (description.trim() == summary.trim()) return description
        if (description.contains("Telemetry:")) return description
        val trimmedDescription = description.trimEnd()
        if (trimmedDescription.isBlank()) return summary
        return "$trimmedDescription\n\n$summary"
    }

    private fun shouldUseFfmpegRender(designator: String): Boolean {
        return StreamRenderRouter.useFfmpeg(
            designator = designator,
            liveStreams = streamInfoByDesignator,
            focusedDesignator = _focusedPath.value,
            ffmpegAvailable = ffmpegProbeService != null,
            displayedTileCount = displayedTileCountForCurrentLayout(),
        )
    }

    private fun displayedTileCountForCurrentLayout(): Int {
        if (!_streamsUiActive.value) return 0
        if (_layoutMode.value == StreamsLayoutMode.Map) return 0
        val visibleLiveCount = streamInfoByDesignator.values.count { info ->
            info.state == StreamState.LIVE && isStreamVisible(info)
        }
        if (visibleLiveCount <= 0) return 0
        return if (_focusedPath.value != null) 1 else visibleLiveCount
    }

    private fun syncStreamSessions(streamsMap: Map<String, StreamInfo>) {
        streamInfoByDesignator.clear()
        streamInfoByDesignator.putAll(streamsMap)
        offerNewDronePairing()

        val focused = _focusedPath.value
        if (focused != null && !streamsMap.containsKey(focused)) {
            CTDebug(tag, "Focused stream $focused is no longer present -> clearing focus")
            _focusedPath.value = null
        }

        val liveStreams = streamsMap.values
            .filter { it.state == StreamState.LIVE }
        val liveRevisions = liveStreams.associate { it.designator to it.revision }
        val livePublisherConnIds = liveStreams.associate { it.designator to it.publisherConnId }
        dismissedStreamRevisions.entries.toList().forEach { (designator, dismissedRevision) ->
            val liveRevision = liveRevisions[designator]
            if (liveRevision == null || liveRevision != dismissedRevision) {
                dismissedStreamRevisions.remove(designator)
            }
        }
        val dismissedLiveDesignators = liveStreams
            .filterNot(::isStreamVisible)
            .map { it.designator }
            .toSet()
        val activeLiveStreams = liveStreams.filter(::isStreamVisible)
        val liveDesignators = liveRevisions.keys
        val streamsUiActive = _streamsUiActive.value
        val managedVideoSources = synchronized(streamsUiConsumerLock) {
            managedVideoRequiredSources(
                requestSources = managedVideoRequestSources,
                previewSources = managedVideoPreviewSources,
            )
        }
        val added = activeLiveStreams.map { it.designator }.toSet() - lastLiveRevisions.keys
        val republished = activeLiveStreams
            .filter { info ->
                val previousRevision = lastLiveRevisions[info.designator]
                val revisionChanged = previousRevision != null && info.revision != previousRevision
                val previousPublisherConnId = lastLivePublisherConnIds[info.designator]
                val publisherChanged =
                    previousPublisherConnId != null &&
                    info.publisherConnId != null &&
                    info.publisherConnId != previousPublisherConnId
                revisionChanged || publisherChanged
            }
            .map { it.designator }
            .toSet()
        val focusAfterSync = focusAfterStreamSync(
            currentFocus = _focusedPath.value,
            liveDesignators = liveDesignators,
            newlyVisibleLiveDesignators = added,
        )
        if (focusAfterSync != _focusedPath.value) {
            val previousFocus = _focusedPath.value
            _focusedPath.value = focusAfterSync
            if (previousFocus != null && added.isNotEmpty()) {
                CTInfo(
                    tag,
                    "Live stream set changed while $previousFocus had focus -> clearing focus to show ${activeLiveStreams.size} streams"
                )
            }
        }

        val removed = lastLiveRevisions.keys - liveDesignators
        removed.forEach { designator ->
            CTDebug(tag, "Stream $designator no longer live -> stop render")
            renderRouteByDesignator.remove(designator)
            _playbackIndicatorStateByDesignator.remove(designator)
            ffmpegProbeService?.setRenderEnabled(designator, false)
            ffmpegProbeService?.onStreamStopped(designator)
            streamSessionService.onStreamStopped(designator)
        }

        dismissedLiveDesignators.forEach { designator ->
            renderRouteByDesignator[designator] = false
            _playbackIndicatorStateByDesignator.remove(designator)
            ffmpegProbeService?.setRenderEnabled(designator, false)
            ffmpegProbeService?.onStreamStopped(designator)
            streamSessionService.onStreamStopped(designator)
        }

        activeLiveStreams.forEach { info ->
            val designator = info.designator
            val newlyLive = designator in added
            val previousPublisherConnId = lastLivePublisherConnIds[designator]
            val publisherChanged =
                previousPublisherConnId != null &&
                info.publisherConnId != null &&
                info.publisherConnId != previousPublisherConnId
            val republishDetected = designator in republished
            val keepForManagedVideo = designator in managedVideoSources
            val useFfmpeg = shouldKeepFfmpegRender(
                streamsUiActive = streamsUiActive,
                normalRenderSelected = shouldUseFfmpegRender(designator),
                managedVideoSourceRequired = keepForManagedVideo,
            )
            val wasUsingFfmpeg = renderRouteByDesignator[designator] == true
            if (info.isLocalPlayback && (newlyLive || wasUsingFfmpeg != useFfmpeg)) {
                CTDebug(
                    tag,
                    "Local playback route $designator state=${info.state} focused=${_focusedPath.value} " +
                        "useFfmpeg=$useFfmpeg ffmpegAvailable=${ffmpegProbeService != null} " +
                        "streamsUiActive=$streamsUiActive displayedTiles=${displayedTileCountForCurrentLayout()}"
                )
            }
            ffmpegProbeService?.updateSourcePath(designator, info.sourcePath)
            ffmpegProbeService?.ensureTelemetryProbeSession(designator)
            renderRouteByDesignator[designator] = useFfmpeg
            ffmpegProbeService?.setRenderEnabled(designator, useFfmpeg)
            if (
                shouldEnsureManagedVideoRenderSession(
                    managedVideoSourceRequired = keepForManagedVideo,
                    activeRenderSessionId = ffmpegProbeService?.activeRenderSessionId(designator),
                )
            ) {
                ffmpegProbeService?.ensureManagedVideoRenderSession(designator)
            }
            if (!streamsUiActive && !keepForManagedVideo) {
                ffmpegProbeService?.suspendRender(designator)
                streamSessionService.onStreamStopped(designator)
                CTDebug(tag, "Stream $designator live -> streams UI inactive, retaining telemetry probe")
                return@forEach
            }
            if (useFfmpeg) {
                _playbackIndicatorStateByDesignator.remove(designator)
                streamSessionService.onStreamStopped(designator)
                if (republishDetected) {
                    if (publisherChanged) {
                        CTDebug(
                            tag,
                            "Stream $designator publisherConn=${previousPublisherConnId} -> ${info.publisherConnId} -> evaluating FFmpeg render session"
                        )
                    } else {
                        CTDebug(tag, "Stream $designator live revision=${info.revision} -> tolerating controller republish")
                    }
                    ffmpegProbeService?.onStreamRepublished(
                        designator,
                        publisherChanged = publisherChanged,
                        previousPublisherConnId = previousPublisherConnId,
                        publisherConnId = info.publisherConnId,
                    )
                    CTDebug(tag, "Stream $designator live -> using FFmpeg render path")
                } else if (newlyLive || !wasUsingFfmpeg) {
                    ffmpegProbeService?.onStreamBecameLive(designator)
                    CTDebug(tag, "Stream $designator live -> using FFmpeg render path")
                }
            } else {
                if (wasUsingFfmpeg) {
                    ffmpegProbeService?.suspendRender(designator)
                }
                // If another stream is focused, suspend this one's ExoPlayer to save CPU.
                // Re-read _focusedPath.value here in case it was cleared above (e.g. a new
                // off-focus stream arriving auto-dismissed focus and returned to grid view).
                val currentFocus = _focusedPath.value
                if (currentFocus != null && currentFocus != designator) {
                    if (streamSessionService.playerFor(designator) != null) {
                        _playbackIndicatorStateByDesignator.remove(designator)
                        streamSessionService.onStreamStopped(designator)
                        CTDebug(tag, "Stream $designator -> ExoPlayer suspended (focus is on $currentFocus)")
                    }
                } else {
                    if (republishDetected) {
                        streamSessionService.onStreamRepublished(designator)
                        CTDebug(tag, "Stream $designator live -> using ExoPlayer render path (republished)")
                    } else if (newlyLive || wasUsingFfmpeg || streamSessionService.playerFor(designator) == null) {
                        streamSessionService.onStreamBecameLive(designator)
                        CTDebug(tag, "Stream $designator live -> using ExoPlayer render path")
                    }
                }
            }
        }

        applyFocusedAnomalyPolicy(liveDesignators)
        lastLiveRevisions = liveRevisions
        lastLivePublisherConnIds = livePublisherConnIds
    }

    fun clearFocus() {
        _focusedPath.value = null
        applyFocusedAnomalyPolicy(lastLiveRevisions.keys)
        syncStreamSessions(currentResyncSnapshot())
    }

    fun dismissFocusedStream() {
        val designator = _focusedPath.value ?: return
        if (_localPlaybackEntries.value.containsKey(designator)) {
            closeStream(designator)
            return
        }
        val info = streams.value[designator] ?: return
        dismissedStreamRevisions[designator] = info.revision
        CTDebug(tag, "dismissFocusedStream(): hiding $designator at revision=${info.revision}")
        _focusedPath.value = null
        applyFocusedAnomalyPolicy(lastLiveRevisions.keys)
        syncStreamSessions(currentResyncSnapshot())
        CaltopoClient.ShowToast("Closed $designator until it republishes.")
    }

    private fun updateAnomalyConfig(
        designator: String,
        reducer: (AnomalyConfig) -> AnomalyConfig,
    ) {
        val current = _anomalyConfigByDesignator[designator] ?: defaultAnomalyConfig
        val updated = reducer(current)
        _anomalyConfigByDesignator[designator] = updated
        defaultAnomalyConfig = updated
        applyFocusedAnomalyPolicy(lastLiveRevisions.keys)
    }

    private fun effectiveAnomalyConfigFor(designator: String): AnomalyConfig {
        return _anomalyConfigByDesignator[designator] ?: defaultAnomalyConfig
    }

    private fun currentResyncSnapshot(): Map<String, StreamInfo> {
        val latestDirectSnapshot = buildMap<String, StreamInfo> {
            putAll(StreamRegistry.streams.value)
            putAll(_localPlaybackEntries.value)
        }
        return chooseResyncSnapshot(
            lastSyncedStreams = streamInfoByDesignator.toMap(),
            latestFlowValue = latestDirectSnapshot,
        )
    }

    private fun startProcessLoadMonitor() {
        viewModelScope.launch {
            var lastObservedAtMs = 0L
            var lastProcessCpuMs = 0L
            var lastMainThreadCpuNs = 0L
            var lastMediaMtxPid = 0
            var lastMediaMtxCpuTicks = 0L
            var smoothedProcessCpuFraction = 0.0
            var smoothedMainThreadCpuFraction = 0.0
            var smoothedMediaMtxCpuFraction = 0.0
            val cpuCount = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
            while (true) {
                kotlinx.coroutines.delay(processLoadSampleIntervalMs)
                val nowMs = System.currentTimeMillis()
                val processCpuMs = Process.getElapsedCpuTime()
                val mainThreadCpuNs = Debug.threadCpuTimeNanos()
                // Keep the UI CPU clock above on Main, but scan/read /proc entirely on IO.
                val (mediaMtxPid, mediaMtxCpuTicks) = withContext(Dispatchers.IO) {
                    val pid = if (MediaMTXService.IsRunning()) MediaMTXService.findNativeServerPid() else 0
                    pid to if (pid > 0) readProcCpuTicks(pid) else null
                }
                if (lastObservedAtMs != 0L) {
                    val windowMs = nowMs - lastObservedAtMs
                    if (windowMs > 0L) {
                        val rawProcessCpuFraction =
                            ((processCpuMs - lastProcessCpuMs).toDouble() / windowMs.toDouble() / cpuCount.toDouble())
                                .coerceIn(0.0, 1.0)
                        val rawMainThreadCpuFraction =
                            (((mainThreadCpuNs - lastMainThreadCpuNs) / 1_000_000.0) / windowMs.toDouble())
                                .coerceIn(0.0, 1.0)
                        smoothedProcessCpuFraction = if (smoothedProcessCpuFraction == 0.0) {
                            rawProcessCpuFraction
                        } else {
                            (smoothedProcessCpuFraction * 0.7) + (rawProcessCpuFraction * 0.3)
                        }
                        smoothedMainThreadCpuFraction = if (smoothedMainThreadCpuFraction == 0.0) {
                            rawMainThreadCpuFraction
                        } else {
                            (smoothedMainThreadCpuFraction * 0.7) + (rawMainThreadCpuFraction * 0.3)
                        }
                        val rawMediaMtxCpuFraction = if (mediaMtxPid > 0 &&
                            mediaMtxPid == lastMediaMtxPid &&
                            mediaMtxCpuTicks != null &&
                            lastMediaMtxCpuTicks > 0L) {
                            (((mediaMtxCpuTicks - lastMediaMtxCpuTicks).toDouble() * 10.0) /
                                windowMs.toDouble() / cpuCount.toDouble()).coerceIn(0.0, 1.0)
                        } else {
                            0.0
                        }
                        smoothedMediaMtxCpuFraction = if (smoothedMediaMtxCpuFraction == 0.0) {
                            rawMediaMtxCpuFraction
                        } else {
                            (smoothedMediaMtxCpuFraction * 0.7) + (rawMediaMtxCpuFraction * 0.3)
                        }
                        val runtime = Runtime.getRuntime()
                        val javaHeapUsedMb =
                            ((runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)).coerceAtLeast(0L)
                        val javaHeapMaxMb = (runtime.maxMemory() / (1024L * 1024L)).coerceAtLeast(1L)
                        val nativeHeapUsedMb =
                            (Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)).coerceAtLeast(0L)
                        val liveStreamCount = streamInfoByDesignator.values.count { it.state == StreamState.LIVE }
                        val ffmpegStreamCount = streamInfoByDesignator.values.count { info ->
                            info.state == StreamState.LIVE && shouldUseFfmpegRender(info.designator)
                        }
                        val anomalyEnabledCount = streamInfoByDesignator.values.count { info ->
                            effectiveAnomalyConfigFor(info.designator).enabled
                        }
                        val thermalStatusLabel = currentThermalStatusLabel()
                        val anomalyHeadroomLabel = estimateAnomalyHeadroom(
                            processCpuFraction = smoothedProcessCpuFraction,
                            mainThreadCpuFraction = smoothedMainThreadCpuFraction,
                            thermalStatusLabel = thermalStatusLabel,
                            liveStreamCount = liveStreamCount,
                            ffmpegStreamCount = ffmpegStreamCount,
                            anomalyEnabledCount = anomalyEnabledCount,
                        )
                        latestProcessLoadSnapshot = ProcessLoadSnapshot(
                            observedAtMs = nowMs,
                            sampleWindowMs = windowMs,
                            processCpuFraction = smoothedProcessCpuFraction,
                            mainThreadCpuFraction = smoothedMainThreadCpuFraction,
                            javaHeapUsedMb = javaHeapUsedMb,
                            javaHeapMaxMb = javaHeapMaxMb,
                            nativeHeapUsedMb = nativeHeapUsedMb,
                            mediaMtxPid = mediaMtxPid,
                            mediaMtxCpuFraction = smoothedMediaMtxCpuFraction,
                            liveStreamCount = liveStreamCount,
                            ffmpegStreamCount = ffmpegStreamCount,
                            anomalyEnabledCount = anomalyEnabledCount,
                            thermalStatusLabel = thermalStatusLabel,
                            anomalyHeadroomLabel = anomalyHeadroomLabel,
                        )
                        if (liveStreamCount > 0 && nowMs - lastProcessLoadLogAtMs >= processLoadLogIntervalMs) {
                            lastProcessLoadLogAtMs = nowMs
                            CTDebug(
                                tag,
                                String.format(
                                    Locale.US,
                                    "Device load: cpu=%d%% mediamtx=%d%% ui=%d%% java=%d/%dMB native=%dMB live=%d ffmpeg=%d anomaly=%d thermal=%s headroom=%s windowMs=%d",
                                    (smoothedProcessCpuFraction * 100.0).toInt(),
                                    (smoothedMediaMtxCpuFraction * 100.0).toInt(),
                                    (smoothedMainThreadCpuFraction * 100.0).toInt(),
                                    javaHeapUsedMb,
                                    javaHeapMaxMb,
                                    nativeHeapUsedMb,
                                    liveStreamCount,
                                    ffmpegStreamCount,
                                    anomalyEnabledCount,
                                    thermalStatusLabel,
                                    anomalyHeadroomLabel,
                                    windowMs,
                                )
                            )
                        }
                    }
                }
                lastObservedAtMs = nowMs
                lastProcessCpuMs = processCpuMs
                lastMainThreadCpuNs = mainThreadCpuNs
                lastMediaMtxPid = mediaMtxPid
                lastMediaMtxCpuTicks = mediaMtxCpuTicks ?: 0L
            }
        }
    }

    private fun admissionGuardDecision(
        state: StreamAdmissionState,
        designator: String,
        targetState: StreamState,
    ): StreamAdmissionGuardResult {
        if (targetState != StreamState.CONNECTING && targetState != StreamState.LIVE) {
            return StreamAdmissionGuardResult(allow = true)
        }
        val activeCount = state.active.size
        val projectedCount = activeCount + 1
        val snapshot = latestProcessLoadSnapshot ?: return StreamAdmissionGuardResult(allow = true)
        val sampleAgeMs = System.currentTimeMillis() - snapshot.observedAtMs
        if (sampleAgeMs > processLoadSampleIntervalMs * 2) {
            return StreamAdmissionGuardResult(allow = true)
        }
        if (projectedCount >= 3 &&
            (snapshot.processCpuFraction >= hotProcessCpuFractionForThirdOrFourthStream ||
                snapshot.mainThreadCpuFraction >= hotMainThreadCpuFractionForThirdOrFourthStream)
        ) {
            val processPct = (snapshot.processCpuFraction * 100.0).toInt()
            return StreamAdmissionGuardResult(
                allow = false,
                reason = "load_guard",
                toastMessage = "Rejected stream $designator (device load ${processPct}% too high for stream $projectedCount).",
            )
        }
        if (projectedCount == 2 && snapshot.processCpuFraction >= hotProcessCpuFractionForSecondStream) {
            val processPct = (snapshot.processCpuFraction * 100.0).toInt()
            return StreamAdmissionGuardResult(
                allow = false,
                reason = "load_guard",
                toastMessage = "Rejected stream $designator (device load ${processPct}% too high for a second stream).",
            )
        }
        return StreamAdmissionGuardResult(allow = true)
    }

    fun deviceLoadOverlayText(): String? {
        val snapshot = latestProcessLoadSnapshot ?: return null
        val ageMs = System.currentTimeMillis() - snapshot.observedAtMs
        if (ageMs > processLoadSampleIntervalMs * 3) return null
        return String.format(
            Locale.US,
            "CPU %d%% MX %d%% UI %d%% MEM %d/%dM N %dM S%d F%d A%d T%s H%s",
            (snapshot.processCpuFraction * 100.0).toInt(),
            (snapshot.mediaMtxCpuFraction * 100.0).toInt(),
            (snapshot.mainThreadCpuFraction * 100.0).toInt(),
            snapshot.javaHeapUsedMb,
            snapshot.javaHeapMaxMb,
            snapshot.nativeHeapUsedMb,
            snapshot.liveStreamCount,
            snapshot.ffmpegStreamCount,
            snapshot.anomalyEnabledCount,
            snapshot.thermalStatusLabel,
            snapshot.anomalyHeadroomLabel,
        )
    }

    fun streamPerformanceOverlayText(designator: String): String? {
        val runtime = runtimeSnapshotFor(designator) ?: return null
        val anomalyText = runtime.anomalyAvgProcessMs?.let {
            String.format(Locale.US, " ANO %.1fms", it)
        } ?: ""
        val realtimeText = realtimeStatus(runtime.localPlaybackRealtimeFactor)?.let {
            val shortDescriptor = when (it.descriptor) {
                "faster than realtime" -> "fast"
                "slower than realtime" -> "slow"
                else -> "even"
            }
            String.format(Locale.US, " RT %.2fx %s", it.factor, shortDescriptor)
        } ?: ""
        return String.format(
            Locale.US,
                "FPS d/r %.1f/%.1f FR %d/%d AGE %dms%s%s%s",
            runtime.avgDecodedFps,
            runtime.avgRenderedFps,
            runtime.decodedFrameCount,
            runtime.renderedFrameCount,
            runtime.lastFrameAgeMs,
            runtime.renderDelayMs?.let { " LAT ${it}ms" } ?: "",
            anomalyText,
            realtimeText,
        )
    }

    private fun currentRendererLabel(designator: String): String =
        if (renderRouteByDesignator[designator] == true) "FFmpeg" else "ExoPlayer"

    fun performancePanelText(focusedDesignator: String?): String {
        val lines = mutableListOf<String>()
        val snapshot = latestProcessLoadSnapshot
        if (snapshot == null) {
            lines += "Performance sample: not available yet."
        } else {
            val ageMs = System.currentTimeMillis() - snapshot.observedAtMs
            lines += "Device load"
            lines += "  Estimated anomaly headroom: ${snapshot.anomalyHeadroomLabel}"
            lines += String.format(Locale.US, "  App CPU load: %d%% of available core capacity", (snapshot.processCpuFraction * 100.0).toInt())
            lines += if (snapshot.mediaMtxPid > 0) {
                String.format(
                    Locale.US,
                    "  MediaMTX CPU load: %d%% of available core capacity (pid %d)",
                    (snapshot.mediaMtxCpuFraction * 100.0).toInt(),
                    snapshot.mediaMtxPid,
                )
            } else {
                "  MediaMTX CPU load: not available"
            }
            lines += String.format(Locale.US, "  Main-thread CPU load: %d%%", (snapshot.mainThreadCpuFraction * 100.0).toInt())
            lines += String.format(Locale.US, "  Java heap: %d MB used of %d MB max", snapshot.javaHeapUsedMb, snapshot.javaHeapMaxMb)
            lines += String.format(Locale.US, "  Native heap: %d MB", snapshot.nativeHeapUsedMb)
            lines += String.format(Locale.US, "  Live streams: %d", snapshot.liveStreamCount)
            lines += String.format(Locale.US, "  FFmpeg streams: %d", snapshot.ffmpegStreamCount)
            lines += String.format(Locale.US, "  Anomaly-enabled streams: %d", snapshot.anomalyEnabledCount)
            lines += "  Thermal status: ${snapshot.thermalStatusLabel}"
            lines += String.format(Locale.US, "  Sample age: %d ms over a %d ms window", ageMs, snapshot.sampleWindowMs)
        }

        if (!focusedDesignator.isNullOrBlank()) {
            lines += ""
            lines += "Focused stream: $focusedDesignator"
            val runtime = runtimeSnapshotFor(focusedDesignator)
            if (runtime == null) {
                lines += "  Stream runtime stats: not available for current renderer (${currentRendererLabel(focusedDesignator)})."
            } else {
                lines += String.format(Locale.US, "  Average decoded FPS: %.1f", runtime.avgDecodedFps)
                lines += String.format(Locale.US, "  Average rendered FPS: %.1f", runtime.avgRenderedFps)
                lines += String.format(Locale.US, "  Decoded frames: %d", runtime.decodedFrameCount)
                lines += String.format(Locale.US, "  Rendered frames: %d", runtime.renderedFrameCount)
                lines += String.format(Locale.US, "  Last frame age: %d ms", runtime.lastFrameAgeMs)
                runtime.renderDelayMs?.let {
                    lines += String.format(Locale.US, "  Render latency: %d ms", it)
                }
                runtime.anomalyAvgProcessMs?.let {
                    lines += String.format(
                        Locale.US,
                        "  Anomaly processing: avg %.2f ms max %.2f ms last %.2f ms",
                        it,
                        runtime.anomalyMaxProcessMs ?: 0.0,
                        runtime.anomalyLastProcessMs ?: 0.0,
                    )
                    lines += String.format(
                        Locale.US,
                        "  Anomaly analyzed frames: %d (%d annotated)",
                        runtime.anomalyAnalyzedFrameCount,
                        runtime.anomalyAnnotatedFrameCount,
                    )
                }
                realtimeStatus(runtime.localPlaybackRealtimeFactor)?.let { status ->
                    lines += String.format(
                        Locale.US,
                        "  Playback realtime: %.2fx realtime recent (%s)",
                        status.factor,
                        status.descriptor,
                    )
                }
                val mediaSpanMs = runtime.localPlaybackMediaSpanMs
                val wallSpanMs = runtime.localPlaybackWallSpanMs
                if (mediaSpanMs != null && wallSpanMs != null) {
                    val sessionRealtimeStatus = realtimeStatus(runtime.localPlaybackSessionRealtimeFactor)
                    lines += if (sessionRealtimeStatus != null) {
                        String.format(
                            Locale.US,
                            "  Playback span: %.1f s media over %.1f s wall time (session avg %.2fx)",
                            mediaSpanMs / 1000.0,
                            wallSpanMs / 1000.0,
                            sessionRealtimeStatus.factor,
                        )
                    } else {
                        String.format(
                            Locale.US,
                            "  Playback span: %.1f s media over %.1f s wall time",
                            mediaSpanMs / 1000.0,
                            wallSpanMs / 1000.0,
                        )
                    }
                }
                runtime.anomalyDebugSummary?.takeIf { it.isNotBlank() }?.let {
                    lines += "  Anomaly debug: $it"
                }
                val adRuntimeModeLabel =
                    when (runtime.adRuntimeMode) {
                        2 -> "threaded"
                        1 -> "inline"
                        else -> "bypassed"
                    }
                lines += "  AD mode: $adRuntimeModeLabel"
                lines += String.format(
                    Locale.US,
                    "  AD queue: depth %d max %d forwarded %d overload-disables %d",
                    runtime.adInputQueueDepth,
                    runtime.adInputQueueDepthMax,
                    runtime.adForwardedWithoutAnalysisCount,
                    runtime.adFullQueueDisableCount,
                )
                lines += String.format(
                    Locale.US,
                    "  AD render mix: analyzed %d bypassed %d",
                    runtime.adAnalyzedRenderedFrameCount,
                    runtime.adBypassedRenderedFrameCount,
                )
                if (anomalyConfigFor(focusedDesignator).troubleshootingDebug) {
                    lines += String.format(
                        Locale.US,
                        "  AD worker: processed %d annotated %d overlay-enqueued %d",
                        runtime.adWorkerProcessedFrameCount,
                        runtime.adWorkerAnnotatedFrameCount,
                        runtime.adWorkerOverlayEnqueuedCount,
                    )
                }
                lines += String.format(Locale.US, "  Idle poll count: %d", runtime.idlePollCount)
            }
        }

        lines += ""
        lines += "Headroom guide"
        lines += "  ok: device appears to have room for anomaly work."
        lines += "  limit: usable, but additional streams or anomaly load may cause lag."
        lines += "  hot: thermal or CPU pressure is high; anomaly work may be risky."
        return lines.joinToString("\n")
    }

    private fun currentThermalStatusLabel(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "n/a"
        val pm = getApplication<Application>().getSystemService(PowerManager::class.java) ?: return "n/a"
        return when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "cool"
            PowerManager.THERMAL_STATUS_LIGHT -> "light"
            PowerManager.THERMAL_STATUS_MODERATE -> "mod"
            PowerManager.THERMAL_STATUS_SEVERE -> "sev"
            PowerManager.THERMAL_STATUS_CRITICAL -> "crit"
            PowerManager.THERMAL_STATUS_EMERGENCY -> "emrg"
            PowerManager.THERMAL_STATUS_SHUTDOWN -> "sdwn"
            else -> "unk"
        }
    }

    private fun estimateAnomalyHeadroom(
        processCpuFraction: Double,
        mainThreadCpuFraction: Double,
        thermalStatusLabel: String,
        liveStreamCount: Int,
        ffmpegStreamCount: Int,
        anomalyEnabledCount: Int,
    ): String {
        if (thermalStatusLabel == "sev" || thermalStatusLabel == "crit" ||
            thermalStatusLabel == "emrg" || thermalStatusLabel == "sdwn") {
            return "hot"
        }
        if (processCpuFraction >= 0.85 || mainThreadCpuFraction >= 0.40) {
            return "hot"
        }
        if (processCpuFraction >= 0.65 || mainThreadCpuFraction >= 0.25 ||
            ffmpegStreamCount >= 2 || anomalyEnabledCount >= 1 || liveStreamCount >= 3 ||
            thermalStatusLabel == "mod") {
            return "limit"
        }
        return "ok"
    }

    private fun readProcCpuTicks(pid: Int): Long? {
        if (pid <= 0) return null
        return try {
            val stat = java.io.File("/proc/$pid/stat").readText()
            val closingParen = stat.lastIndexOf(')')
            if (closingParen < 0 || closingParen + 2 >= stat.length) return null
            val parts = stat.substring(closingParen + 2).trim().split(Regex("\\s+"))
            if (parts.size <= 12) return null
            val utimeTicks = parts[11].toLongOrNull() ?: return null
            val stimeTicks = parts[12].toLongOrNull() ?: return null
            utimeTicks + stimeTicks
        } catch (_: Exception) {
            null
        }
    }

    private fun applyFocusedAnomalyPolicy(liveDesignators: Set<String>) {
        val focused = _focusedPath.value
        val thermalPause = currentThermalStatusLabel() in setOf("sev", "crit", "emrg", "sdwn")
        val desiredDesignators = liveDesignators + _localPlaybackEntries.value.keys
        val updates = mutableListOf<AnomalyPolicyUpdate>()
        desiredDesignators.forEach { designator ->
            val config = effectiveAnomalyConfigFor(designator)
            val isLocalPlayback = _localPlaybackEntries.value.containsKey(designator)
            val enableForDesignator = StreamRenderRouter.shouldEnableNativeAnomaly(
                designator = designator,
                focusedDesignator = focused,
                isLocalPlayback = isLocalPlayback,
                configEnabled = config.enabled,
            )
            val update = AnomalyPolicyUpdate(
                designator = designator,
                thermalPaused = enableForDesignator && thermalPause,
                personRelevanceMode = config.personRelevanceMode,
                config = config.toNativeConfig(
                    enabledOverride = enableForDesignator
                )
            )
            if (anomalyPolicyChanged(lastAppliedAnomalyPolicyByDesignator[designator], update)) {
                updates += update
                lastAppliedAnomalyPolicyByDesignator[designator] = update
            }
        }
        lastAppliedAnomalyPolicyByDesignator.keys.retainAll(desiredDesignators)
        if (updates.isEmpty()) return
        anomalyPolicyApplyQueue.submit {
            // The policy is cached above, so every queued value must reach the native service.
            // Local playback startup can resync several times in quick succession.
            val probeService = ffmpegProbeService ?: return@submit
            updates.forEach { update ->
                probeService.setAnomalyThermalPaused(
                    designator = update.designator,
                    paused = update.thermalPaused
                )
                probeService.setAnomalyPolicy(
                    designator = update.designator,
                    config = update.config,
                    personRelevanceMode = update.personRelevanceMode,
                )
            }
        }
    }

    private fun stageCapturedVideoForPlayback(designator: String, sourceUri: Uri, displayName: String): Uri {
        val context = getApplication<Application>().applicationContext
        val startedAtMs = System.currentTimeMillis()
        val sanitizedBase = displayName
            .substringBeforeLast('.', displayName)
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .ifBlank { "captured_video" }
        val extension = displayName.substringAfterLast('.', "").takeIf { it.isNotBlank() } ?: "mp4"
        val targetFile = File(
            org.ncssar.rid2caltopo.storage.TemporaryStorage.directory(context, "captured-video"),
            "${sanitizedBase}_${designator.hashCode().toUInt().toString(16)}.$extension"
        )
        context.contentResolver.openInputStream(sourceUri)?.use { input ->
            targetFile.outputStream().use { output ->
                input.copyTo(output, LOCAL_PLAYBACK_STAGE_BUFFER_BYTES)
            }
        } ?: error("Unable to read selected video")
        val elapsedMs = System.currentTimeMillis() - startedAtMs
        val sizeMb = targetFile.length().toDouble() / (1024.0 * 1024.0)
        CTDebug(
            tag,
            String.format(
                Locale.US,
                "Staged captured video for %s: %.1f MB in %d ms uri=%s",
                designator,
                sizeMb,
                elapsedMs,
                targetFile.toURI(),
            )
        )
        return Uri.fromFile(targetFile)
    }

    private fun annotationSidecarPathForPlaybackUri(playbackUri: Uri): String? {
        val playbackPath = playbackUri.path ?: return null
        val playbackFile = File(playbackPath)
        val baseName = playbackFile.name.substringBeforeLast('.', playbackFile.name)
        return File(getApplication<Application>().filesDir, "review-annotations/$baseName.review.json").absolutePath
    }

    private fun loadLocalPlaybackReviewFromDisk(streamInfo: StreamInfo): LocalPlaybackReviewFile? {
        val sidecarPath = streamInfo.annotationSidecarPath ?: return null
        val reviewFile = File(sidecarPath)
        if (!reviewFile.exists()) return null
        return runCatching {
            localPlaybackReviewFromJson(JSONObject(reviewFile.readText()))
        }.getOrElse { error ->
            CTDebug(tag, "Local playback review read failed for $sidecarPath: ${error.message}")
            null
        }
    }

    private fun writeLocalPlaybackReviewToDisk(review: LocalPlaybackReviewFile, sidecarPath: String) {
        runCatching {
            val reviewFile = File(sidecarPath)
            reviewFile.parentFile?.mkdirs()
            org.ncssar.rid2caltopo.data.PlainFileSafeWriter.replace(reviewFile, review.toJson().toString(2).toByteArray()) { it.isNotEmpty() }
        }.onFailure { error ->
            CTDebug(tag, "Local playback review write failed for $sidecarPath: ${error.message}")
        }
    }

    private fun queueLocalPlaybackReviewExportIfNeeded(streamInfo: StreamInfo) {
        val review = localPlaybackReviewByDesignator[streamInfo.designator] ?: return
        if (streamInfo.designator !in dirtyLocalPlaybackReviews) return
        if (review.frames.isEmpty()) return
        val baseName = streamInfo.designator.substringBeforeLast('.', streamInfo.designator)
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .ifBlank { "captured_video" }
        pendingLocalPlaybackReviewExport = PendingLocalPlaybackReviewExport(
            designator = streamInfo.designator,
            suggestedFileName = "$baseName.review.json",
            jsonText = review.copy(updatedAtMs = System.currentTimeMillis()).toJson().toString(2),
        )
    }

    private fun formatPlaybackTimestampUs(timestampUs: Long): String {
        val totalMs = (timestampUs / 1000L).coerceAtLeast(0L)
        val minutes = totalMs / 60_000L
        val seconds = (totalMs % 60_000L) / 1000L
        val millis = totalMs % 1000L
        return String.format(Locale.US, "%02d:%02d.%03d", minutes, seconds, millis)
    }

    init {
        BtrxDeviceClue.submitter = btrxDeviceClueSubmitter
        BtrxDeviceClue.reviewIgnored = btrxDeviceClueReview
        // Finish or roll back interrupted archive writes, retry queued KMZ rewrites, and resume
        // binding clues saved before the app stopped.
        viewModelScope.launch(Dispatchers.IO + StartupCoroutineSafety.handler) {
            val changed = runCatching { org.ncssar.rid2caltopo.data.FlightArchiveStore.launchSweep() }.getOrElse {
                CTError(tag, "Archive launch sweep failed", it as? Exception ?: Exception(it)); emptyList()
            }
            withContext(Dispatchers.Main) {
                changed.forEach { record ->
                    val index = localMapMarkers.indexOfFirst { it.id == record.id }
                    if (index >= 0) localMapMarkers[index] = record.toLocalMapMarker()
                }
            }
        }
        viewModelScope.launch(StartupCoroutineSafety.handler) {
            while (true) {
                retryPendingClues()
                kotlinx.coroutines.delay(30_000L)
            }
        }
        viewModelScope.launch(StartupCoroutineSafety.handler) {
            org.ncssar.rid2caltopo.app.FlightStorage.changes.collect { generation ->
                if (generation > 0) hydrateLocalClues(currentLocalClueMapKey())
            }
        }
        defaultAnomalyConfig = AnomalyPrefs.sessionStartConfig()
        refreshConfiguredStreamBindings()
        CaltopoMap.AddMapStatusListener(this)
        CaltopoMap.setPendingClueFlushHandler { retryPendingClues() }
        if (CaltopoMap.GetMapId().isNotBlank()) {
            restoreMapFolderVisibility(mapFolderVisibilityKey(
                CaltopoClient.GetCaltopoDomainAndPort(), CaltopoMap.GetMapId()))
            _mapName.value = CaltopoMap.GetMapName()
        }
        // Local clues are shown even with no map connected.
        hydrateLocalClues(currentLocalClueMapKey())
        CaltopoClient.AddDroneSpecsChangedListener(this)
        StreamRegistry.setAdmissionGuard(::admissionGuardDecision)
        startProcessLoadMonitor()

        viewModelScope.launch {
            combine(StreamRegistry.streams, _localPlaybackEntries) { liveStreams, localPlaybackEntries ->
                buildMap<String, StreamInfo> {
                    putAll(liveStreams)
                    putAll(localPlaybackEntries)
                }
            }.collect { map ->
                syncStreamSessions(map)
            }
        }
        ffmpegProbeService?.let { service ->
            viewModelScope.launch {
                service.renderDelayMsByDesignatorFlow.collect { delays ->
                    _renderDelayMsByDesignator.clear()
                    _renderDelayMsByDesignator.putAll(delays)
                }
            }
        }
    }

}
