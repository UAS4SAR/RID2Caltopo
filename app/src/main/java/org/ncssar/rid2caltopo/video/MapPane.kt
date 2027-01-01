package org.ncssar.rid2caltopo.video

import org.ncssar.rid2caltopo.video.mapcache.EsriImageryAttribution
import org.ncssar.rid2caltopo.video.mapcache.EsriImageryAttributionProvider
import org.ncssar.rid2caltopo.video.mapcache.EsriImageryViewport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import org.ncssar.rid2caltopo.data.Units
import org.ncssar.rid2caltopo.data.DisplayUnits

import StreamsViewModel
import LocalMapMarker
import localMapMarkerForArtifact
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.Point
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.location.Location
import android.text.method.ScrollingMovementMethod
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import org.ncssar.rid2caltopo.ui.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import org.ncssar.rid2caltopo.ui.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import org.ncssar.rid2caltopo.ui.MapFoldersDialog
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.ncssar.rid2caltopo.video.ffmpeg.StreamCameraTelemetryRegistry
import org.ncssar.rid2caltopo.video.ffmpeg.StreamCameraTelemetrySample
import org.ncssar.rid2caltopo.data.R2cRuntimeRegistry
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import androidx.documentfile.provider.DocumentFile
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.hypot
import kotlin.math.roundToInt
import org.json.JSONObject
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapListener
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.MapTileIndex
import org.osmdroid.util.TileSystem
import org.osmdroid.views.MapView
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import org.osmdroid.views.overlay.infowindow.InfoWindow
import org.ncssar.rid2caltopo.R
import org.ncssar.rid2caltopo.airspace.AirspaceCenter
import org.ncssar.rid2caltopo.airspace.AirspaceMapOverlayAdapter
import org.ncssar.rid2caltopo.app.R2CActivity
import org.ncssar.rid2caltopo.data.CtDroneSpec
import org.ncssar.rid2caltopo.data.CaltopoClient.CTDebug
import org.ncssar.rid2caltopo.data.CaltopoClient.CTError
import org.ncssar.rid2caltopo.data.CaltopoClient.CTInfo
import org.ncssar.rid2caltopo.data.CaltopoClient
import org.ncssar.rid2caltopo.data.PeerTrafficAltitudeNormalizer
import org.ncssar.rid2caltopo.data.CaltopoClient.CTDebugEnabled
import org.ncssar.rid2caltopo.util.LogThrottle
import org.ncssar.rid2caltopo.data.CaltopoLiveTrack
import org.ncssar.rid2caltopo.data.CaltopoMap
import org.ncssar.rid2caltopo.data.WaypointTrack
import org.ncssar.rid2caltopo.data.MutualAidPackageManager
import org.ncssar.rid2caltopo.data.MutualAidPackageTransferManager
import org.ncssar.rid2caltopo.data.MutualAidProfileManager
import org.ncssar.rid2caltopo.data.DEFAULT_ACTIVE_TRACK_COLOR
import org.ncssar.rid2caltopo.data.DEFAULT_ARCHIVE_TRACK_COLOR
import org.ncssar.rid2caltopo.data.PilotDisplayPreference
import org.ncssar.rid2caltopo.data.PilotDisplayPrefs
import org.ncssar.rid2caltopo.data.normalizePilotCallsign
import org.ncssar.rid2caltopo.data.sanitizeTrackColor
import org.ncssar.rid2caltopo.notam.NearbyNotam
import org.ncssar.rid2caltopo.notam.NotamCenter
import org.ncssar.rid2caltopo.landrestrictions.LandRestrictionCenter
import org.ncssar.rid2caltopo.landrestrictions.LandRestrictionMapOverlayAdapter
import org.ncssar.rid2caltopo.notam.NotamMapOverlayAdapter
import org.ncssar.rid2caltopo.notam.NotamMapOverlayState
import org.ncssar.rid2caltopo.video.mapcache.CaltopoIconCacheService
import org.ncssar.rid2caltopo.video.mapcache.BadTilePolicy
import org.ncssar.rid2caltopo.video.mapcache.MapCacheDebug
import org.ncssar.rid2caltopo.video.mapcache.UnifiedMapCache
import org.ncssar.rid2caltopo.video.mapcache.MapCacheUsage
import org.ncssar.rid2caltopo.video.mapcache.MapCachePolicy
import org.ncssar.rid2caltopo.video.mapcache.MapCacheSettings
import org.ncssar.rid2caltopo.video.mapcache.MapTileUsagePolicy
import org.ncssar.rid2caltopo.video.mapcache.TileCacheMapProvider
import org.ncssar.rid2caltopo.video.mapcache.TileDiskCacheWriter
import org.ncssar.rid2caltopo.video.mapcache.TileFetchPriorityScheduler

internal fun cachedArtifactOverlayState(overlayState: Any?): ArtifactOverlayState =
    overlayState as? ArtifactOverlayState ?: ArtifactOverlayState()

internal fun demSamplingSummary(stepMeters: Double): String {
    if (stepMeters <= 0.0) return "DEM sampling disabled"
    val units = Units.current
    val metric = units == DisplayUnits.METRIC
    val areaMeters = if (metric) 1_000_000.0 else 1609.344 * 1609.344
    val density = areaMeters / (stepMeters * stepMeters)
    return "DEM sample spacing ~${units.length(stepMeters)}, ~${units.number(density)} samples/${if (metric) "km²" else "sq mi"}"
}

// DroneAglState, AtoSeedSource, DroneAltitudeCalibration — defined in DroneAltitudeModels.kt

internal enum class PilotDisplayColorSlot {
    Active,
    Archive,
    Bearing,
}

internal data class PilotColorPickerTarget(
    val settings: PilotDisplaySettingsState,
    val slot: PilotDisplayColorSlot
)

private const val LOCAL_TRACK_RECENT_POINT_LIMIT = 500
private const val LOCAL_TRACK_FLIGHT_POINT_LIMIT = 10_000
private const val LOCAL_TRACK_DUPLICATE_COORD_EPSILON = 0.000001
private const val LOCAL_TRACK_DUPLICATE_ALT_EPSILON_METERS = 0.5
internal fun seedLocalTrackPointsFromSnapshot(
    mappedId: String,
    snapshot: List<WaypointTrack.TrackPoint>,
    receivedAtMsec: Long,
    recentPoints: MutableList<LocalTrackPoint>,
    flightPoints: MutableList<LocalTrackPoint>
): Boolean {
    val key = localTrackDesignator(mappedId)
    val snapshotPoints = snapshot.mapNotNull { point ->
        if (!point.lat.isFinite() || !point.lng.isFinite()) return@mapNotNull null
        if (point.lat == 0.0 && point.lng == 0.0) return@mapNotNull null
        LocalTrackPoint(
            mappedId = key,
            lat = point.lat,
            lng = point.lng,
            altitudeM = point.ele,
            timestampMsec = point.timestampMsec,
            receivedAtMsec = point.receivedAtMsec
        )
    }
    if (snapshotPoints.isEmpty()) return false

    var changed = false
    // Only equal timestamps can be duplicates. Avoid comparing the entire
    // growing flight history with every snapshot point on the UI thread.
    val pointsByTimestamp = flightPoints.groupByTo(HashMap()) { it.timestampMsec }
    snapshotPoints.forEach { point ->
        val candidates = pointsByTimestamp.getOrPut(point.timestampMsec) { mutableListOf() }
        if (candidates.none { existing -> existing.isSameTrackPoint(point) }) {
            flightPoints.add(point)
            candidates.add(point)
            changed = true
        }
    }
    // Snapshots backfill history behind the live RID/video head. Their original
    // receipt times share the video clock; drone timestamps need not do so.
    if (changed) flightPoints.sortBy { it.receivedAtMsec }
    while (flightPoints.size > LOCAL_TRACK_FLIGHT_POINT_LIMIT) {
        flightPoints.removeAt(0)
        changed = true
    }

    if (recentPoints.isEmpty()) {
        recentPoints.add(snapshotPoints.maxBy { it.receivedAtMsec }.copy(receivedAtMsec = receivedAtMsec))
        changed = true
    }
    while (recentPoints.size > LOCAL_TRACK_RECENT_POINT_LIMIT) {
        recentPoints.removeAt(0)
        changed = true
    }

    return changed
}

internal fun shouldSeedLocalTrackSnapshotForDesignator(
    mappedId: String,
    snapshot: List<WaypointTrack.TrackPoint>,
    lastSeededTimestampByMappedId: MutableMap<String, Long>
): Boolean {
    val key = localTrackDesignator(mappedId)
    val newestTimestamp = snapshot.asSequence()
        .filter { point ->
            point.lat.isFinite() &&
                point.lng.isFinite() &&
                !(point.lat == 0.0 && point.lng == 0.0)
        }
        .map { it.timestampMsec }
        .maxOrNull()
        ?: return false
    val lastSeededTimestamp = lastSeededTimestampByMappedId[key]
    if (lastSeededTimestamp != null && newestTimestamp <= lastSeededTimestamp) {
        return false
    }
    lastSeededTimestampByMappedId[key] = newestTimestamp
    return true
}

private fun LocalTrackPoint.isSameTrackPoint(other: LocalTrackPoint): Boolean {
    if (timestampMsec != other.timestampMsec) return false
    if (kotlin.math.abs(lat - other.lat) > LOCAL_TRACK_DUPLICATE_COORD_EPSILON) return false
    if (kotlin.math.abs(lng - other.lng) > LOCAL_TRACK_DUPLICATE_COORD_EPSILON) return false
    return kotlin.math.abs(altitudeM - other.altitudeM) <= LOCAL_TRACK_DUPLICATE_ALT_EPSILON_METERS
}

internal fun trackColorInt(rawColor: String?, fallback: String): Int =
    AndroidColor.parseColor(sanitizeTrackColor(rawColor, fallback))

private fun closedPolylinePoints(points: List<GeoPoint>): List<GeoPoint> {
    if (points.isEmpty()) return points
    val first = points.first()
    val last = points.last()
    return if (
        first.latitude == last.latitude &&
        first.longitude == last.longitude
    ) {
        points
    } else {
        points + GeoPoint(first.latitude, first.longitude)
    }
}

@Suppress("DEPRECATION")
private fun applyPolygonStyle(
    polygon: Polygon,
    strokeColor: Int,
    fillColor: Int,
    strokeWidth: Float
) {
    polygon.strokeColor = strokeColor
    polygon.fillColor = fillColor
    polygon.strokeWidth = strokeWidth
}

@Suppress("DEPRECATION")
private fun applyPolylineStyle(
    polyline: Polyline,
    color: Int,
    width: Float
) {
    polyline.color = color
    polyline.width = width
}

private data class LocalMarkerInfoContent(
    val titleText: String,
    val descriptionText: String,
    val thumbnail: Bitmap?,
    val onOpenSnapshot: (() -> Unit)?,
    val markerId: String?,
    val onDelete: ((String) -> Unit)?,
    val onShare: (() -> Unit)? = null,
)

internal class MapOwnedReusable<T : Any> {
    private var owner: Any? = null
    private var value: T? = null

    fun getOrCreate(owner: Any, factory: () -> T): T {
        if (this.owner !== owner || value == null) {
            this.owner = owner
            value = factory()
        }
        return checkNotNull(value)
    }
}

private class LocalMarkerInfoWindow(
    mapView: MapView,
) : InfoWindow(R.layout.map_local_marker_info_window, mapView) {
    private var content: LocalMarkerInfoContent? = null

    fun bind(content: LocalMarkerInfoContent) {
        this.content = content
    }

    fun isOpenFor(marker: Marker): Boolean = isOpen && relatedObject === marker

    override fun onOpen(item: Any?) {
        val content = content ?: return
        mView.findViewById<TextView>(R.id.local_marker_title)?.text = content.titleText
        mView.findViewById<View>(R.id.local_marker_close)?.setOnClickListener { close() }
        mView.findViewById<TextView>(R.id.local_marker_description)?.apply {
            text = content.descriptionText
            visibility = if (content.descriptionText.isBlank()) View.GONE else View.VISIBLE
            movementMethod = ScrollingMovementMethod.getInstance()
            scrollTo(0, 0)
            setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                        view.parent?.requestDisallowInterceptTouchEvent(true)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        view.parent?.requestDisallowInterceptTouchEvent(false)
                }
                false
            }
        }
        mView.findViewById<ImageView>(R.id.local_marker_snapshot)?.apply {
            if (content.thumbnail != null) {
                setImageBitmap(content.thumbnail)
                visibility = View.VISIBLE
                isClickable = content.onOpenSnapshot != null
                setOnClickListener {
                    content.onOpenSnapshot?.invoke()
                }
            } else {
                setImageDrawable(null)
                visibility = View.GONE
                setOnClickListener(null)
            }
        }
        mView.findViewById<Button>(R.id.local_marker_share)?.apply {
            visibility = if (content.onShare != null) View.VISIBLE else View.GONE
            setOnClickListener { close(); content.onShare?.invoke() }
        }
        mView.findViewById<Button>(R.id.local_marker_delete)?.apply {
            if (content.markerId != null && content.onDelete != null) {
                visibility = View.VISIBLE
                setOnClickListener {
                    close()
                    content.onDelete.invoke(content.markerId)
                }
            } else {
                visibility = View.GONE
                setOnClickListener(null)
            }
        }
    }

    override fun onClose() {
        mView.findViewById<View>(R.id.local_marker_close)?.setOnClickListener(null)
        mView.findViewById<TextView>(R.id.local_marker_description)?.apply {
            parent?.requestDisallowInterceptTouchEvent(false)
            setOnTouchListener(null)
        }
        mView.findViewById<ImageView>(R.id.local_marker_snapshot)?.setOnClickListener(null)
        mView.findViewById<Button>(R.id.local_marker_delete)?.setOnClickListener(null)
        mView.findViewById<Button>(R.id.local_marker_share)?.setOnClickListener(null)
        content = null
    }

    override fun onDetach() {
        content = null
        super.onDetach()
    }
}

internal enum class MarkerInfoWindowTapAction {
    Show,
    Close
}

internal fun markerInfoWindowTapAction(isInfoWindowShown: Boolean): MarkerInfoWindowTapAction =
    if (isInfoWindowShown) MarkerInfoWindowTapAction.Close else MarkerInfoWindowTapAction.Show

private fun consumeInsetMarkerTaps(marker: Marker, isInsetMode: Boolean) {
    if (!isInsetMode) return
    marker.infoWindow = null
    marker.setOnMarkerClickListener { _, _ -> true }
}

internal fun mapPaneAttributionText(contoursEnabled: Boolean, baseLayer: BaseLayerOption = BaseLayerOption.OpenStreetMap,
                                    imagerySources: String = EsriImageryAttribution.FALLBACK_SOURCES): String =
    buildString {
        append(
            when (baseLayer) {
                BaseLayerOption.Imagery ->
                    "Powered by Esri · Sources: $imagerySources · DEM: USGS"
                BaseLayerOption.UsgsScannedTopo ->
                    "USGS Historical Topographic Map Collection · DEM: USGS"
                BaseLayerOption.UsfsTopo ->
                    "USGS The National Map (USGSTopo) · DEM: USGS"
                BaseLayerOption.OpenStreetMap ->
                    "© OpenStreetMap contributors · DEM: USGS"
            }
        )
        if (contoursEnabled) append(" · Contours: USGS")
    }

private fun shareClueSnapshot(context: Context, scope: kotlinx.coroutines.CoroutineScope, title: String, report: String, bitmap: Bitmap?, imagePath: String?) {
    scope.launch {
        try {
            val photo = withContext(Dispatchers.IO) {
                val directory = File(org.ncssar.rid2caltopo.storage.TemporaryStorage.directory(context, "shared-clues"), java.util.UUID.randomUUID().toString()).apply { mkdirs() }
                val photo = File(directory, sanitizeClueSnapshotFileName(title))
                val source = imagePath?.let(::File)?.takeIf { it.isFile }
                if (source != null) source.copyTo(photo)
                else if (bitmap != null) FileOutputStream(photo).use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
                else { return@withContext null }
                photo
            } ?: run { CaltopoClient.ShowToast("No clue photo available to share."); return@launch }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", photo)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, report)
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = android.content.ClipData.newRawUri("Clue photo", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(send, "Share Clue…"))
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            CTError(MAP_PANE_TAG, "Unable to share clue", error)
            CaltopoClient.ShowToast("Clue could not be shared.")
        }
    }
}

private fun openClueSnapshotInExternalViewer(
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    title: String,
    bitmap: Bitmap?,
    imagePath: String? = null,
) {
    scope.launch {
        try {
            val snapshotFile = withContext(Dispatchers.IO) {
                val sourceFile = imagePath?.let(::File)?.takeIf { it.isFile }
                if (bitmap == null && sourceFile == null) return@withContext null
                val snapshotDir = org.ncssar.rid2caltopo.storage.TemporaryStorage.directory(context, "clue-snapshots")
                val fileName = sanitizeClueSnapshotFileName(title)
                val snapshotFile = File(snapshotDir, fileName)
                if (sourceFile != null) {
                    sourceFile.copyTo(snapshotFile, overwrite = true)
                } else {
                    FileOutputStream(snapshotFile).use { output ->
                        bitmap?.compress(Bitmap.CompressFormat.JPEG, 90, output)
                    }
                }
                snapshotFile
            } ?: run { CaltopoClient.ShowToast("No clue snapshot available."); return@launch }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                snapshotFile
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "image/jpeg")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (e: Exception) {
            CTError(MAP_PANE_TAG, "openClueSnapshotInExternalViewer(): failed", e)
            CaltopoClient.ShowToast("No app found to open clue snapshot.")
        }
    }
}

private fun sanitizeClueSnapshotFileName(title: String): String {
    val safeTitle = title.trim()
        .replace(Regex("[^A-Za-z0-9._-]+"), "_")
        .trim('_')
        .ifBlank { "clue_snapshot" }
    return "$safeTitle.jpg"
}

private val localClueCapturedFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d, yyyy HH:mm:ss", Locale.US)

private fun localClueDetailText(marker: LocalMapMarker): String = buildString {
    append("Aircraft: ")
    append(marker.sourceDesignator.ifBlank { "Unknown" })
    append("\nCaptured: ")
    append(
        Instant.ofEpochMilli(marker.createdAtMs)
            .atZone(ZoneId.systemDefault())
            .format(localClueCapturedFormatter)
    )
    append("\nLocation: ")
    append(String.format(Locale.US, "%.5f, %.5f", marker.lat, marker.lng))
    when (marker.uploadState) {
        "pending", "uploading" -> append("\nUpload: ${marker.uploadState}")
        "failed" -> {
            append("\nUpload: failed")
            if (marker.lastUploadError.isNotBlank()) {
                append(" — ")
                append(marker.lastUploadError.take(120))
            }
        }
    }
    if (marker.description.isNotBlank()) {
        append("\n\n")
        append(marker.description.trim())
    }
}

internal fun prepareOsmdroid(context: Context) {
    check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
    val base = java.io.File(context.filesDir, "map-archives")
    val cfg = PreparedOsmdroidConfiguration(base, java.io.File(base, "tiles"))
    val tileCacheMaxBytes = MapCachePolicy.tileCacheMaxBytes(context)
    // Our provider owns storage. Loading osmdroid's default paths can create an
    // independent SQLite cache and performs filesystem work during UI setup.
    cfg.userAgentValue = osmUserAgent()
    cfg.tileDownloadThreads = OSM_TILE_DOWNLOAD_THREADS
    cfg.tileDownloadMaxQueueSize = OSM_TILE_DOWNLOAD_MAX_QUEUE
    cfg.tileFileSystemThreads = TILE_FS_THREADS
    cfg.tileFileSystemMaxQueueSize = TILE_FS_MAX_QUEUE
    cfg.isDebugMapTileDownloader = MapCacheDebug.isLudicrousEnabled()
    cfg.tileFileSystemCacheMaxBytes = tileCacheMaxBytes
    cfg.tileFileSystemCacheTrimBytes = (tileCacheMaxBytes * 9L) / 10L
    cfg.expirationOverrideDuration = MapCachePolicy.TILE_TTL_MS
    Configuration.setConfigurationProvider(cfg)
}

internal fun configureOsmdroid(context: Context) {
    // Startup prepares paths/preferences before the settings-ready UI gate.
    // No Context.filesDir, path creation, or default SDK mkdirs on Main.
    check(Configuration.getInstance() is PreparedOsmdroidConfiguration)
}

private fun buildTileMapProvider(
    context: Context,
    tileSource: ITileSource,
    tileWriter: TileDiskCacheWriter
): TileCacheMapProvider {
    configureOsmdroid(context)
    return TileCacheMapProvider(
        context = context,
        tileSource = tileSource,
        tileWriter = tileWriter,
        downloadThreads = MapTileUsagePolicy.liveFetchConcurrency(tileSource.name())
    ).apply {
        setUseDataConnection(true)
        setOfflineFirst(false)
    }
}

internal fun <T> replaceTileCompletionCallback(callbacks: MutableCollection<T>, callback: T) {
    callbacks.clear()
    callbacks.add(callback)
}

private fun restartTileProviderForViewportIntent(
    mapView: MapView,
    context: Context,
    tileSource: ITileSource,
    tileWriter: TileDiskCacheWriter,
    reason: String,
    zoom: Int
): TileCacheMapProvider {
    val nextProvider = buildTileMapProvider(context, tileSource, tileWriter)
    mapView.setTileProvider(nextProvider)
    mapView.setUseDataConnection(true)
    nextProvider.setUseDataConnection(true)
    MapCacheDebug.debug(
        MapCacheDebug.TAG_TILE,
        "tile provider restarted reason=$reason zoom=$zoom source=${tileSource.name()}"
    )
    return nextProvider
}

// SplitMapPane composable - extracted from StreamsScreen.kt (lines 648-2466)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SplitMapPane(
    viewModel: StreamsViewModel,
    modifier: Modifier = Modifier,
    onSingleTapFocus: (() -> Unit)? = null,
    presentationMode: MapPanePresentationMode = MapPanePresentationMode.Full
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val uiScope = rememberCoroutineScope()
    var lastQuietBtrxInvalidateAtMs by remember { mutableLongStateOf(0L) }
    val lastManagedOverlayRebuildAtMs = remember { longArrayOf(0L) }
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    LaunchedEffect(imeVisible) {
        OperationalModalQuiet.setKeyboardVisible(imeVisible)
    }
    val isInsetMode = presentationMode == MapPanePresentationMode.Inset
    val markerScale = mapPaneMarkerScale(presentationMode)
    val lineScale = mapPaneLineScale(presentationMode)
    val restoredViewport = viewModel.mapViewportState()?.takeIf {
        isUsableMapViewportState(it.latitude, it.longitude, it.zoom)
    }
    val followFocusedDroneEnabled = viewModel.followFocusedDroneEnabled
    fun persistFullMapViewport(mapView: MapView) {
        if (isInsetMode) return
        if (mapView.width <= 0 || mapView.height <= 0) return
        val bounds = mapView.boundingBox
        viewModel.persistMapViewportState(
            center = mapView.mapCenter,
            zoom = mapView.zoomLevelDouble,
            widthPx = mapView.width,
            heightPx = mapView.height,
            bounds = MapViewportBounds(
                north = bounds.latNorth,
                east = bounds.lonEast,
                south = bounds.latSouth,
                west = bounds.lonWest
            )
        )
    }
    val baseLayer = viewModel.baseLayer
    var settingsMenuExpanded by remember { mutableStateOf(false) }
    var mapManagementMenuExpanded by remember { mutableStateOf(false) }
    var baseLayerMenuExpanded by remember { mutableStateOf(false) }
    var badTilesMenuExpanded by remember { mutableStateOf(false) }
    var currentMapView by remember { mutableStateOf<MapView?>(null) }
    var mapReloadInFlight by remember { mutableStateOf(false) }
    var showMapFoldersDialog by remember { mutableStateOf(false) }
    var surfaceBriefing by remember { mutableStateOf<org.ncssar.rid2caltopo.video.surface.SurfaceBriefing?>(null) }
    var surfaceBriefingRequest by remember { mutableStateOf(0L) }
    var localMappingPreview by remember { mutableStateOf<org.ncssar.rid2caltopo.mapping.MappingLayer?>(null) }
    var mappingLayers by remember { mutableStateOf(emptyList<org.ncssar.rid2caltopo.mapping.MappingLayer>()) }
    var mappingRefreshRevision by remember { mutableStateOf(0L) }
    val mappingLayerChanges by org.ncssar.rid2caltopo.mapping.MappingWorkspaceState.layerChanges.collectAsState()
    val mappingZoomToken by org.ncssar.rid2caltopo.mapping.MappingWorkspaceState.localPreviewZoomToken.collectAsState()
    var consumedMappingZoomToken by remember { mutableStateOf<Long?>(null) }
    val deviceGpsRecenterToken by MapCameraRequests.deviceGpsRecenterToken.collectAsState()
    var consumedDeviceGpsRecenterToken by remember { mutableStateOf(0L) }
    var pendingDeviceGpsRecenter by remember { mutableStateOf(false) }
    LaunchedEffect(viewModel.mapName,mappingLayerChanges,mappingRefreshRevision,mappingZoomToken) {
        val incidentId=CaltopoMap.GetMapId()
        data class Loaded(val layers:List<org.ncssar.rid2caltopo.mapping.MappingLayer>,val selected:org.ncssar.rid2caltopo.mapping.MappingLayer?,val bounds:List<Double>?,val reason:String?,val selectedId:String?)
        val loaded=withContext(Dispatchers.IO) {
            val layers=org.ncssar.rid2caltopo.mapping.MappingLayer.load(context,incidentId)
            val preferences=context.getSharedPreferences("mapping_layers",0)
            val selectedId=org.ncssar.rid2caltopo.mapping.PreferenceTypeSafety.string(preferences,"selectedLocalLayer")
            val selected=org.ncssar.rid2caltopo.mapping.MappingLayer.selectedLocal(context)
            when {
                selectedId==null -> Loaded(layers,null,null,null,null)
                selected==null -> {
                    val registered=preferences.all.filterKeys{!it.startsWith("hidden:")&&!it.startsWith("selected")}
                        .values.filterIsInstance<String>().any{it.contains(selectedId)}
                    val reason=when {
                        !registered -> "unregistered"
                        !org.ncssar.rid2caltopo.mapping.MappingLayer.hasTileManifest(context,selectedId) -> "no-tiles"
                        else -> "unregistered"
                    }
                    Loaded(layers,null,null,reason,selectedId)
                }
                // Other-incident layers may still draw; zoom bounds are used only when a one-shot token is pending.
                selected.incidentId!=incidentId -> Loaded(layers,selected,selected.takeIf{it.bounds.size==4}?.displayBounds(context),"other-incident",selected.id)
                selected.bounds.size!=4 -> Loaded(layers,selected,null,"no-bounds",selected.id)
                else -> {
                    var tiles=0
                    val root=org.ncssar.rid2caltopo.mapping.LocalMappingTiles.directory(context,selected.id)
                    root.listFiles()?.filter{it.isDirectory&&it.name.toIntOrNull()!=null}?.forEach{z->
                        z.listFiles()?.filter{it.isDirectory}?.forEach{x->
                            tiles+=x.listFiles()?.count{it.isFile&&it.extension.equals("png",true)}?:0
                        }
                    }
                    CTDebug(MAP_PANE_TAG,"MapLayer show id=${selected.id.take(8)} tiles=$tiles z=${selected.minZoom}-${selected.maxZoom}")
                    Loaded(layers,selected,selected.displayBounds(context),null,selected.id)
                }
            }
        }
        if(incidentId!=CaltopoMap.GetMapId())return@LaunchedEffect
        mappingLayers=loaded.layers
        localMappingPreview=loaded.selected
        loaded.reason?.let{reason->
            CTDebug(MAP_PANE_TAG,"MapLayer show id=${loaded.selectedId.orEmpty().take(8)} reason=$reason")
        }
        LogThrottle.emit(
            "mappane.layers.ready",
            "Mapping layers ready incident=$incidentId count=${loaded.layers.size} selected=${loaded.selected?.id?.take(8) ?: "none"}",
            onChangeOnly = true,
        )?.let { CTDebug(MAP_PANE_TAG, it) }
        // One-shot zoom from View 2D / Local Maps selectLocal only — never cold start or recomposition.
        val zoomPlan = org.ncssar.rid2caltopo.mapping.planMappingLocalLayerZoom(
            zoomToken = mappingZoomToken,
            lastConsumedToken = consumedMappingZoomToken,
            hasUsableBounds = loaded.bounds != null && loaded.bounds.size == 4,
            mapReady = currentMapView != null,
        )
        if (zoomPlan.consumeToken) {
            consumedMappingZoomToken = mappingZoomToken
            org.ncssar.rid2caltopo.mapping.MappingWorkspaceState.clearLocalPreviewZoom()
        }
        if (zoomPlan.shouldZoom) {
            val bounds = loaded.bounds ?: return@LaunchedEffect
            currentMapView?.zoomToBoundingBox(
                org.osmdroid.util.BoundingBox(bounds[3], bounds[2], bounds[1], bounds[0]),
                true,
                48,
            )
        }
    }
    LaunchedEffect(deviceGpsRecenterToken) {
        val deviceFix = CaltopoMap.GetDeviceLocation()?.takeIf {
            it.latitude.isFinite() && it.longitude.isFinite()
        }
        val plan = planDeviceGpsRecenter(
            requestToken = deviceGpsRecenterToken,
            lastConsumedToken = consumedDeviceGpsRecenterToken,
            hasDeviceFix = deviceFix != null,
        )
        if (!plan.consumeRequest) return@LaunchedEffect
        consumedDeviceGpsRecenterToken = deviceGpsRecenterToken
        if (plan.centerNow && deviceFix != null) {
            pendingDeviceGpsRecenter = false
            currentMapView?.controller?.setCenter(GeoPoint(deviceFix.latitude, deviceFix.longitude))
            CTDebug(MAP_PANE_TAG, "Map recentered on device GPS after clearing location override")
        } else {
            pendingDeviceGpsRecenter = plan.pendingUntilFix
        }
    }
    LaunchedEffect(pendingDeviceGpsRecenter) {
        if (!pendingDeviceGpsRecenter) return@LaunchedEffect
        while (pendingDeviceGpsRecenter) {
            val deviceFix = CaltopoMap.GetDeviceLocation()?.takeIf {
                it.latitude.isFinite() && it.longitude.isFinite()
            }
            if (shouldApplyPendingDeviceGpsRecenter(true, deviceFix != null) && deviceFix != null) {
                pendingDeviceGpsRecenter = false
                currentMapView?.controller?.setCenter(GeoPoint(deviceFix.latitude, deviceFix.longitude))
                CTDebug(MAP_PANE_TAG, "Map recentered on next device GPS fix after clearing location override")
                break
            }
            delay(500L)
        }
    }
    val displayedMappingLayers=(mappingLayers+listOfNotNull(localMappingPreview)).distinctBy{it.id}
    val mappingDisplayChanges by org.ncssar.rid2caltopo.mapping.MappingWorkspaceState.displayChanges.collectAsState()
    val mappingOverlayStore=remember(context) { org.ncssar.rid2caltopo.mapping.MappingLayerOverlays(context) {
        currentMapView?.postInvalidateOnAnimation()
    } }
    val mappingLayerOverlays by mappingOverlayStore.overlays.collectAsState()
    LaunchedEffect(displayedMappingLayers,mappingDisplayChanges) { mappingOverlayStore.update(displayedMappingLayers) }
    DisposableEffect(mappingOverlayStore) { onDispose {
        mappingOverlayStore.close { overlay -> currentMapView?.overlays?.remove(overlay);Unit }
    } }
    var pendingArtifactZoomFeatureId by remember { mutableStateOf<String?>(null) }
    val mapFolderVisibility = viewModel.mapFolderVisibility
    val hiddenFolderIds = mapFolderVisibility.hiddenFolders
    val hiddenItemIds = mapFolderVisibility.hiddenItems
    var showBadTilesHowToDialog by remember { mutableStateOf(false) }
    val offlinePrepCoordinator = AndroidMapOfflinePrepCoordinator
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { offlinePrepCoordinator.ensurePreferencesLoaded(context) }
    }
    var showOfflinePrepDialog by offlinePrepCoordinator.showDialog
    var showMutualAidPackageDialog by remember { mutableStateOf(false) }
    var offlinePrepInFlight by offlinePrepCoordinator.inFlight
    var offlinePrepIncludeUsgsScannedTopo by offlinePrepCoordinator.includeUsgsScannedTopo
    var offlinePrepIncludeUsfsTopo by offlinePrepCoordinator.includeUsfsTopo
    var offlinePrepIncludeDem by offlinePrepCoordinator.includeDem
    var offlinePrepIncludeAol by offlinePrepCoordinator.includeAol
    var offlinePrepAolReport by offlinePrepCoordinator.aolReport
    var offlinePrepFailureNotice by offlinePrepCoordinator.failureNotice
    var offlinePrepFailureNoticeNeutral by offlinePrepCoordinator.failureNoticeNeutral
    var offlinePrepAolPlan by remember { mutableStateOf<org.ncssar.rid2caltopo.video.surface.SurfacePreparationPlan?>(null) }
    var offlinePrepAolPlanText by remember { mutableStateOf("") }
    var offlinePrepAolCatalogFailed by remember { mutableStateOf(false) }
    var offlinePrepAolCatalogChecking by remember { mutableStateOf(false) }
    var offlinePrepAolCatalogAttempt by remember { mutableIntStateOf(0) }
    var offlinePrepRetryJob by remember { mutableStateOf<Job?>(null) }
    // Start-time check is separate from the background AOL catalog check so neither can hide or end the other.
    var offlinePrepStartChecking by remember { mutableStateOf(false) }
    val offlinePrepAolWorkingBytes = if(offlinePrepIncludeAol) offlinePrepAolPlan?.let { if(it.reused) 0L else it.advertisedBytes*3/2+it.tiles*16_000_000L } ?: 0L else 0L
    var offlinePrepDemResolution by offlinePrepCoordinator.demResolution
    var offlinePrepIncludeContours by offlinePrepCoordinator.includeContours
    var offlinePrepLayerSelectionInitialized by offlinePrepCoordinator.layerSelectionInitialized
    var offlinePrepUsgsMinZoom by offlinePrepCoordinator.usgsScannedTopoMinZoom
    var offlinePrepUsgsMaxZoom by offlinePrepCoordinator.usgsScannedTopoMaxZoom
    var offlinePrepUsfsMinZoom by offlinePrepCoordinator.usfsTopoMinZoom
    var offlinePrepUsfsMaxZoom by offlinePrepCoordinator.usfsTopoMaxZoom
    var offlinePrepContoursMinZoom by offlinePrepCoordinator.contoursMinZoom
    var offlinePrepContoursMaxZoom by offlinePrepCoordinator.contoursMaxZoom
    var offlinePrepAreaMode by offlinePrepCoordinator.areaMode
    var offlinePrepBoundaryId by offlinePrepCoordinator.boundaryId
    var offlinePrepProgress by offlinePrepCoordinator.progress
    var offlinePrepCancelRequested by offlinePrepCoordinator.cancelRequested
    var offlinePrepEstimate by remember { mutableStateOf(OfflinePrepEstimate()) }
    var offlinePrepEstimateRunning by remember { mutableStateOf(false) }
    var offlinePrepCacheStatus by remember { mutableStateOf(OfflinePrepCacheStatus()) }
    var offlinePrepCompletedSelectionKey by offlinePrepCoordinator.completedSelectionKey
    var offlinePrepAvailableBytes by remember { mutableStateOf<Long?>(null) }
    var offlinePrepCurrentTileCacheBytes by remember { mutableStateOf(0L) }
    var combinedCacheUsage by remember { mutableStateOf(MapCacheUsage(0, 0, 0, 0, 0)) }
    LaunchedEffect(context) {
        while (isActive) {
            runCatching { withContext(Dispatchers.IO) { UnifiedMapCache.usage(context) } }.getOrNull()?.let {
                combinedCacheUsage = it
                offlinePrepCurrentTileCacheBytes = it.total
            }
            delay(10_000)
        }
    }
    var offlinePrepTileCacheCapBytes by remember { mutableStateOf(10_000_000_000L) }
    var offlinePrepJob by offlinePrepCoordinator.job
    var offlinePrepAutoCloseJob by offlinePrepCoordinator.autoCloseJob
    val offlinePrepActiveCalls = offlinePrepCoordinator.activeCalls
    val viewportSnapshot=remember { MapPaneViewportSnapshot() }
    val imageryViewport = remember { MutableStateFlow<EsriImageryViewport?>(null) }
    var imagerySources by remember { mutableStateOf(EsriImageryAttribution.FALLBACK_SOURCES) }
    LaunchedEffect(context, baseLayer) {
        if (baseLayer != BaseLayerOption.Imagery) return@LaunchedEffect
        imageryViewport.collectLatest { region ->
            if (region == null) return@collectLatest
            delay(180)
            imagerySources = EsriImageryAttributionProvider.sources(context.applicationContext, region)
            imagerySources = EsriImageryAttributionProvider.sources(context.applicationContext, region, refresh = true)
        }
    }
    // "Current visible map" is frozen while Download Map is open, so keyboard/layout resizes cannot change the selection.
    var offlinePrepViewportBounds by remember { mutableStateOf<BoundingBox?>(null) }
    fun offlinePrepMapBounds(): BoundingBox? = if (showOfflinePrepDialog) offlinePrepViewportBounds ?: viewportSnapshot.bounds else viewportSnapshot.bounds
    LaunchedEffect(showOfflinePrepDialog, viewportSnapshot.available.value) {
        offlinePrepViewportBounds = if (showOfflinePrepDialog) offlinePrepViewportBounds ?: viewportSnapshot.bounds else null
        if (showOfflinePrepDialog) offlinePrepTileCacheCapBytes = withContext(Dispatchers.IO) { MapCachePolicy.tileCacheMaxBytes(context) }
    }
    val mapScaleBar=remember { mutableStateOf<MapScaleBarState?>(null) }
    fun updateMapScaleBar(mapView: MapView) {
        val bounds = mapView.boundingBox
        imageryViewport.value = EsriImageryViewport(bounds.latSouth, bounds.lonWest, bounds.latNorth, bounds.lonEast, mapView.zoomLevelDouble)
        val density = mapView.resources.displayMetrics.density
        val samplePx = minOf(180f * density, mapView.width * 0.35f).toInt()
        if (samplePx <= 0 || mapView.height <= 0) { mapScaleBar.value = null; return }
        val x = (12 * density).toInt()
        val y = (mapView.height - 16 * density).toInt()
        val start = mapView.projection.fromPixels(x, y)
        val end = mapView.projection.fromPixels(x + samplePx, y)
        val distance = FloatArray(1)
        Location.distanceBetween(start.latitude, start.longitude, end.latitude, end.longitude, distance)
        mapScaleBar.value = mapScaleBarState(distance[0].toDouble() / samplePx, samplePx.toDouble())
    }

    var maPackageTiles by remember { mutableStateOf(mapPackageTileLabels.toSet()) }
    val activeShareSession by MutualAidPackageTransferManager.shareSession.collectAsState()
    var preparingMutualAidShare by remember { mutableStateOf(false) }
    // Offline download concurrency is deliberately conservative for all suppliers.
    var contourOverlayEnabled by remember { mutableStateOf(MapCacheSettings.contourOverlayEnabled(context)) }
    var autoRemoveBadTiles by remember { mutableStateOf(BadTilePolicy.isAutoRemoveEnabled(context)) }
    var badTileDialogState by remember { mutableStateOf<BadTileDialogState?>(null) }
    var quarantineMatchingHash by remember { mutableStateOf(true) }
    val mapName = viewModel.mapName
    val artifactRenderCache = viewModel.mapArtifactRenderCache
    val artifactStoreById = artifactRenderCache.featuresById
    fun cachedOverlayState(): ArtifactOverlayState = cachedArtifactOverlayState(artifactRenderCache.overlayState)
    val localTrackPointsByMappedId = remember { mutableStateMapOf<String, SnapshotStateList<LocalTrackPoint>>() }
    val currentFlightTrackPointsByMappedId = remember { mutableStateMapOf<String, SnapshotStateList<LocalTrackPoint>>() }
    val seiTelemetryByMappedId = remember { mutableStateMapOf<String, StreamCameraTelemetrySample>() }
    val localTrackMappedIdsByRemoteId = remember { mutableStateMapOf<String, MutableSet<String>>() }
    val localTrackLastSeededTimestampByMappedId = remember { mutableMapOf<String, Long>() }
    val localTrackLastSeededRevision = remember { mutableMapOf<String, Any>() }
    var trackOverlayRefreshToken by remember { mutableIntStateOf(0) }
    var localTrackEpoch by remember { mutableIntStateOf(0) }
    val pilotDisplayPrefsByKey = remember { mutableStateMapOf<String, PilotDisplayPreference>() }
    var pilotDisplayRefreshToken by remember { mutableIntStateOf(0) }
    var colorPickerTarget by remember { mutableStateOf<PilotColorPickerTarget?>(null) }
    var localDeviceRefreshToken by remember { mutableIntStateOf(0) }
    var positionFreshnessRefreshToken by remember { mutableIntStateOf(0) }
    val managedOverlays = remember { mutableListOf<Overlay>() }
    // BTRX bearing layer (Developer Tools > BTRX; docs/btrx/BEARING-LAYER-spec.md section 5).
    val btrxEngineOn by org.ncssar.rid2caltopo.btrx.BtrxManager.bearingOn.collectAsState()
    val btrxTelemetryWindow by org.ncssar.rid2caltopo.btrx.BtrxManager.telemetryWindow.collectAsState()
    val btrxMapStatus by org.ncssar.rid2caltopo.btrx.BtrxManager.mapStatus.collectAsState()
    // Ken, Nov 23: BTRX telemetry is drawn in the primary window only. While the stream is primary
    // the map (full, split or inset) draws no bearing layer and its popups close; the engine keeps
    // running, so nothing is lost when the map becomes primary again.
    // Ken, Nov 25: the layer and its "no reports" notice stay off until the Desk Pod link is READY.
    val btrxBearingOn = org.ncssar.rid2caltopo.btrx.BtrxTelemetryRoute.mapShows(
        btrxEngineOn, btrxTelemetryWindow, btrxMapStatus?.active == true)
    // Same desk / drone / Ignore signals as the status sheet's Ignore/Scan row (RC-38).
    val btrxPod by org.ncssar.rid2caltopo.btrx.BtrxManager.snapshot.collectAsState()
    val btrxListen by org.ncssar.rid2caltopo.btrx.BtrxManager.listenUi.collectAsState()
    val btrxDeskConnected = btrxPod.link.phase == org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkPhase.READY &&
        !btrxPod.bluetoothPausedForUsb
    val btrxDroneConnected = btrxPod.pairedPod != null && btrxPod.podReporting
    val btrxReportsIgnored = btrxListen.mode == org.ncssar.rid2caltopo.btrx.BtrxRc35.ListenMode.IGNORE
    // NOTAM polygons, lines, and markers stay up unless this map is showing BTRX and RC-39 hides them.
    val btrxDrawNotams = !btrxBearingOn || org.ncssar.rid2caltopo.btrx.BtrxRc39Display.showNotamWhileBtrx
    var btrxPanel by remember { mutableStateOf<Pair<List<Long>, androidx.compose.ui.unit.IntOffset>?>(null) }
    // Pinned-source inspect card (Nov 16): the tapped source key, null = closed.
    var btrxInspect by remember { mutableStateOf<Long?>(null) }
    // Ellipse or make/model label tap: the source's bearing-layer key for the actions sheet. Null = closed.
    var btrxSourceActions by remember { mutableStateOf<String?>(null) }
    var btrxEnableReports by remember { mutableStateOf(false) }
    // Top of the attribution strip (root coordinates): BTRX popups stay above it (Ken, Nov 23).
    var btrxAttributionTopInRoot by remember { mutableStateOf<Float?>(null) }
    val closeBtrxPopups: () -> Boolean = {
        val open = btrxPanel != null || btrxInspect != null || btrxSourceActions != null
        btrxPanel = null
        btrxInspect = null
        btrxSourceActions = null
        open
    }
    // Back closes an open BTRX popup instead of offering Quit (Ken, Nov 23 field test).
    androidx.activity.compose.BackHandler(enabled = btrxPanel != null || btrxInspect != null || btrxSourceActions != null) { closeBtrxPopups() }
    DisposableEffect(Unit) {
        val registration = org.ncssar.rid2caltopo.ui.BtrxPopupBack.register { closeBtrxPopups() }
        onDispose { registration.close() }
    }
    // While a popup is open a map tap only closes it: no new panel, no marker or checkbox changes.
    val btrxPopupDismissOverlay = remember {
        BtrxPopupDismissOverlay(
            popupOpen = { btrxPanel != null || btrxInspect != null || btrxSourceActions != null },
            dismiss = { closeBtrxPopups() },
        )
    }
    val btrxOverlay = remember {
        BtrxBearingMapOverlay(
            density = context.resources.displayMetrics.density,
            sourcesAt = { lat, lon, r -> org.ncssar.rid2caltopo.btrx.BtrxManager.bearing.sourcesAt(lat, lon, r) },
            onSourcesTapped = { keys, x, y ->
                btrxInspect = null
                val only = keys.singleOrNull()
                if (only != null) {
                    // One source under the finger: its ellipse or the make/model label in that shading.
                    btrxPanel = null
                    // RC-40: the bearing-layer source key, not srcId, so the sheet shows the tapped source.
                    btrxSourceActions = only.toString()
                } else {
                    btrxSourceActions = null
                    btrxPanel = keys to androidx.compose.ui.unit.IntOffset(x.toInt(), y.toInt())
                }
            },
            onPinnedTapped = { key -> btrxPanel = null; btrxSourceActions = null; btrxInspect = key },
        )
    }
    // "Focus this source": the layer dims the others at its next tick; the map zooms to the source now.
    val btrxFocus: (org.ncssar.rid2caltopo.btrx.BtrxBearingSource) -> Unit = { src ->
        org.ncssar.rid2caltopo.btrx.BtrxManager.bearing.setFocus(src.key)
        btrxPanel = null
        BtrxBearingMapOverlay.focusBounds(src)?.let { box ->
            currentMapView?.let { map ->
                val pad = (48 * context.resources.displayMetrics.density).toInt()
                if (map.width > 0 && map.height > 0) map.zoomToBoundingBox(box, true, pad)
            }
        }
    }
    val btrxDoubleTapOverlay = remember {
        object : Overlay() {
            override fun onDoubleTap(e: MotionEvent?, mapView: MapView?): Boolean =
                org.ncssar.rid2caltopo.btrx.BtrxManager.openDeskPodScreenFromMap()
        }
    }
    val btrxBearingStatus by org.ncssar.rid2caltopo.btrx.BtrxManager.bearing.status.collectAsState()
    val btrxDisplay by org.ncssar.rid2caltopo.btrx.BtrxManager.bearingDisplay.collectAsState()
    val btrxSearcher by org.ncssar.rid2caltopo.btrx.BtrxManager.searcherState.collectAsState()
    LaunchedEffect(btrxSearcher) {
        btrxOverlay.searcher = btrxSearcher
        currentMapView?.invalidate()
    }
    LaunchedEffect(btrxDisplay) {
        btrxOverlay.display = btrxDisplay
        currentMapView?.invalidate()
    }
    LaunchedEffect(btrxBearingOn) {
        if (!btrxBearingOn) {
            btrxOverlay.show(null, null)
            btrxPanel = null
            btrxInspect = null
            btrxSourceActions = null
            currentMapView?.invalidate()
            return@LaunchedEffect
        }
        launch {
            // Snapshots change at most once a second (sooner after a mute); the bitmap is built off the main thread.
            org.ncssar.rid2caltopo.btrx.BtrxManager.bearing.snapshot.collect { snap ->
                val bmps = snap?.let {
                    withContext(Dispatchers.Default) { BtrxBearingMapOverlay.bitmapOf(it) to BtrxBearingMapOverlay.fineBitmapOf(it) }
                }
                btrxOverlay.show(snap, bmps?.first, bmps?.second)
                val map = currentMapView
                if (OperationalModalQuiet.isQuiet) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastQuietBtrxInvalidateAtMs >= OperationalModalQuiet.QUIET_OVERLAY_INTERVAL_MS) {
                        lastQuietBtrxInvalidateAtMs = now
                        map?.invalidate()
                    }
                } else {
                    map?.invalidate()
                }
                if (snap != null) map?.post { org.ncssar.rid2caltopo.btrx.BtrxManager.bearing.noteRendered(snap.seq) }
            }
        }
        // Step the latest-ray fade (5 s) a few times a second while one is visible.
        while (true) {
            delay(if (OperationalModalQuiet.isQuiet) OperationalModalQuiet.QUIET_OVERLAY_INTERVAL_MS else OperationalModalQuiet.NORMAL_OVERLAY_INTERVAL_MS)
            if (btrxOverlay.hasFadingRay(android.os.SystemClock.elapsedRealtimeNanos() / 1000L)) currentMapView?.invalidate()
        }
    }
    var preparedFlightLines by remember { mutableStateOf(emptyMap<String, PreparedTrackRender<Polyline>>()) }
    var preparedRecentLines by remember { mutableStateOf(emptyMap<String, PreparedTrackRender<Polyline>>()) }
    val markerInfoWindow = remember { MapOwnedReusable<LocalMarkerInfoWindow>() }
    var artifactOverlayState: ArtifactOverlayState by remember {
        mutableStateOf(cachedOverlayState())
    }
    var mapBackgroundWorkStatus by remember { mutableStateOf<MapPaneBackgroundWorkStatus?>(null) }
    var artifactHydrationJob by remember { mutableStateOf<Job?>(null) }
    var artifactHydrationRunId by remember { mutableIntStateOf(0) }
    var artifactOverlayRebuildJob by remember { mutableStateOf<Job?>(null) }
    var artifactOverlayRebuildRunId by remember { mutableIntStateOf(0) }
    var lastRenderStats by remember { mutableStateOf("") }
    var lastAlignmentStats by remember { mutableStateOf("") }
    var initialViewportApplied by remember { mutableStateOf(restoredViewport != null) }
    val viewportRestoreTracker = remember(presentationMode) { MapViewportRestoreTracker() }
    var initialViewportArtifactCount by remember { mutableStateOf(-1) }
    var restoredViewportStartupCheckComplete by remember { mutableStateOf(true) }
    var restoredViewportStartupWaitLogged by remember { mutableStateOf(false) }
    var restoredViewportStartupCheckStartedAtMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var operatorAdjustedViewport by remember(viewModel, isInsetMode) {
        if (isInsetMode) mutableStateOf(false) else viewModel.mapOperatorAdjustedViewportState
    }
    var lastLocalDeviceMarkerStats by remember { mutableStateOf("") }
    var localDeviceLocationMissingLogged by remember { mutableStateOf(false) }
    val droneMarkerIcon = remember(context) { ContextCompat.getDrawable(context, R.drawable.ic_drone_marker) }
    val symbolMarkerCache = remember { LinkedHashMap<String, Drawable>() }
    val caltopoMarkerCache = remember { mutableStateMapOf<String, Drawable>() }
    val scaledRemoteMarkerCache = remember { mutableStateMapOf<String, Drawable>() }
    val localDeviceOutlinedMarkerCache = remember { mutableStateMapOf<String, Drawable>() }
    val caltopoMarkerPending = remember { HashSet<String>() }
    val unknownSymbolsSeen = remember { LinkedHashSet<String>() }
    val iconCacheService = remember(context) { CaltopoIconCacheService(context) }
    // DemElevationService is owned by the coordinator (created once at ViewModel init).
    val demElevationService = viewModel.altitudeCoordinator.demElevationService
    val liveTilePriorityJobRef = remember { AtomicReference<Job?>(null) }
    val liveTilePriorityGeneration = remember { AtomicLong(0L) }
    // Register MapPane as an altitude consumer so the coordinator's update loop stays active.
    DisposableEffect(viewModel) {
        val removeConsumer = viewModel.addAltitudeConsumer()
        onDispose { removeConsumer() }
    }
    DisposableEffect(Unit) {
        onDispose {
            liveTilePriorityJobRef.getAndSet(null)?.cancel()
        }
    }
    val tileCacheWriter = remember(context) { TileDiskCacheWriter(context) }
    val tileFetchPriorityScheduler = remember { TileFetchPriorityScheduler() }
    val baseTileSource = tileSourceForBaseLayer(baseLayer)
    val latestBaseTileSource by rememberUpdatedState(baseTileSource)
    var tileMapProvider by remember(context) {
        mutableStateOf(buildTileMapProvider(context, baseTileSource, tileCacheWriter))
    }
    val contourTileMapProvider = remember(context) {
        buildTileMapProvider(context, UsgsContoursTileSource, tileCacheWriter)
    }
    val latestTileMapProvider by rememberUpdatedState(tileMapProvider)
    val latestTileFetchPriorityScheduler by rememberUpdatedState(tileFetchPriorityScheduler)
    val offlineHttpClient = remember {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(14, TimeUnit.SECONDS)
            .build()
    }
    var lastCacheStats by remember { mutableStateOf("") }
    var nextCacheStatsLogAtMs by remember { mutableStateOf(0L) }
    var cacheStatsQueryInFlight by remember { mutableStateOf(false) }
    var prevIconHits by remember { mutableStateOf(0L) }
    var prevIconMisses by remember { mutableStateOf(0L) }
    var prevTileHits by remember { mutableStateOf(0L) }
    var prevTileMisses by remember { mutableStateOf(0L) }
    var prevDemHits by remember { mutableStateOf(0L) }
    var prevDemMisses by remember { mutableStateOf(0L) }
    var tileIoActiveUntilMs by remember { mutableStateOf(System.currentTimeMillis() + 12_000L) }
    var visibleTileZoom by remember { mutableIntStateOf(14) }
    var firstLiveTilePriorityPassComplete by remember { mutableStateOf(false) }
    var lastViewportSignature by remember { mutableStateOf<String?>(null) }
    val autoPrefetchedMapTiles = remember { Collections.synchronizedSet(HashSet<String>()) }
    val demAutoFetchClient = remember {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.MINUTES)
            .build()
    }
    val renderLatencyKeyByDesignator = remember { mutableStateMapOf<String, String>() }
    val complianceByDesignator = remember { mutableStateMapOf<String, DroneComplianceState>() }
    var fullArtifactHydrationQueued by remember { mutableStateOf(false) }
    // Tracks which drone's info-window bubble is open so it can be restored after each overlay rebuild.
    var openBubbleDesignator by remember { mutableStateOf<String?>(null) }
    val mapFocusedPath by viewModel.mapFocusedDesignator.collectAsStateWithLifecycle()
    val focusedVideoPath by viewModel.focusedPath.collectAsStateWithLifecycle()
    val focusedPath = mapPaneFocusedDesignator(
        presentationMode, mapFocusedPath, focusedVideoPath,
        focusedVideoPath?.let(viewModel::mapDesignatorForStream)
    )
    LaunchedEffect(isInsetMode, focusedVideoPath != null, focusedPath != null, followFocusedDroneEnabled) {
        if (isInsetMode) CTDebug(MAP_PANE_TAG,
            "PiP follow enabled=$followFocusedDroneEnabled videoFocused=${focusedVideoPath != null} aircraftResolved=${focusedPath != null}")
    }
    val latestFocusedPath by rememberUpdatedState(focusedPath)
    var lastInsetFollowAtMs by remember { mutableStateOf(0L) }
    var lastInsetFollowDesignator by remember { mutableStateOf<String?>(null) }
    var lastInsetFollowPoint by remember { mutableStateOf<GeoPoint?>(null) }
    val notamUiState by NotamCenter.uiState.collectAsStateWithLifecycle()
    val airspaceUiState by AirspaceCenter.uiState.collectAsStateWithLifecycle()
    val landRestrictionUiState by LandRestrictionCenter.uiState.collectAsStateWithLifecycle()
    val notamMapFocusRequest by viewModel.notamMapFocusRequest.collectAsStateWithLifecycle()
    val workspaceProximityPairs by org.ncssar.rid2caltopo.ui.ProximityAlertCenter.debugPairs.collectAsStateWithLifecycle()
    val proximityMapFocusTarget by viewModel.proximityMapFocusTarget.collectAsStateWithLifecycle()
    val peerTrafficMapPoints by PeerTrafficMapRegistry.points.collectAsStateWithLifecycle()
    val staleTrackCutoffMs = System.currentTimeMillis() - (CaltopoClient.GetNewTrackDelayInSeconds() * 1000L)
    val peerTrafficStaleCutoffMs = System.currentTimeMillis() - 30_000L
    var selectedNotam by remember { mutableStateOf<NearbyNotam?>(null) }
    var selectedNotamGroup by remember { mutableStateOf<List<NearbyNotam>?>(null) }
    var selectedArtifact by remember { mutableStateOf<ArtifactInspection?>(null) }
    LaunchedEffect(viewModel) {
        while (isActive) {
            val nowMs = System.currentTimeMillis()
            val activeMappedIds = linkedSetOf<String>()
            viewModel.droneStates.forEach { (designator, state) ->
                activeMappedIds.add(designator)
                val seiSample = viewModel.cameraTelemetryDesignatorsFor(state.remoteId, state.mappedId)
                    .firstNotNullOfOrNull { streamDesignator ->
                        StreamCameraTelemetryRegistry.freshOperationalPosition(streamDesignator, nowMs)
                    }
                if (seiSample == null) {
                    seiTelemetryByMappedId.remove(designator)
                    return@forEach
                }
                seiTelemetryByMappedId[designator] = seiSample

                val seiLat = seiSample.latitudeDeg
                val seiLng = seiSample.longitudeDeg
                if (seiLat != null && seiLng != null &&
                    seiLat.isFinite() && seiLng.isFinite() &&
                    !(seiLat == 0.0 && seiLng == 0.0)
                ) {
                    val list = localTrackPointsByMappedId.getOrPut(designator) { mutableStateListOf() }
                    if (list.lastOrNull()?.receivedAtMsec != seiSample.receivedAtMs) {
                        val seiReportedAltitude = PeerTrafficAltitudeNormalizer
                            .reportedAltitudeForRelativeUp(state.remoteId, seiSample.relativeUpMeters)
                        val trafficAltitude = seiReportedAltitude ?: state.lastAlt
                        val trafficAltitudeTimestamp = if (seiReportedAltitude != null) {
                            seiSample.receivedAtMs
                        } else {
                            state.source.mostRecentMsecTimestamp
                        }
                        val flightList = currentFlightTrackPointsByMappedId.getOrPut(designator) {
                            mutableStateListOf()
                        }
                        val point = LocalTrackPoint(
                            mappedId = designator,
                            lat = seiLat,
                            lng = seiLng,
                            altitudeM = trafficAltitude,
                            timestampMsec = seiSample.receivedAtMs,
                            receivedAtMsec = seiSample.receivedAtMs,
                        )
                        list.add(point)
                        flightList.add(point)
                        R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator.onSEIPositionReceived(
                            state.remoteId,
                            designator,
                            seiLat,
                            seiLng,
                            trafficAltitude,
                            seiSample.receivedAtMs,
                            trafficAltitudeTimestamp,
                            seiSample.courseDeg,
                        )
                        trackOverlayRefreshToken++
                        if (list.size > LOCAL_TRACK_RECENT_POINT_LIMIT) list.removeAt(0)
                        if (flightList.size > LOCAL_TRACK_FLIGHT_POINT_LIMIT) flightList.removeAt(0)
                    }
                }
            }
            seiTelemetryByMappedId.keys
                .filter { it !in activeMappedIds }
                .forEach { seiTelemetryByMappedId.remove(it) }
            delay(250L)
        }
    }
    val localDronePointEntries = viewModel.droneStates.mapNotNull { (designator, state) ->
        val stateTs = state.source.mostRecentMsecTimestamp
        var lat = state.lastLat
        var lng = state.lastLng
        var altitudeM = state.lastAlt
        var timestampMsec = stateTs
        var receivedAtMsec: Long? = null
        var usingLocalTail = false

        localTrackPointsByMappedId[designator]?.lastOrNull()?.let { localTail ->
            val localTailIsUsable =
                localTail.receivedAtMsec >= staleTrackCutoffMs &&
                    localTail.lat.isFinite() &&
                    localTail.lng.isFinite() &&
                    !(localTail.lat == 0.0 && localTail.lng == 0.0)
            if (localTailIsUsable) {
                lat = localTail.lat
                lng = localTail.lng
                altitudeM = localTail.altitudeM
                timestampMsec = localTail.timestampMsec
                receivedAtMsec = localTail.receivedAtMsec
                usingLocalTail = true
            }
        }

        if ((lat == 0.0 && lng == 0.0) || timestampMsec <= staleTrackCutoffMs) {
            null
        } else {
            val cameraTelemetry = seiTelemetryByMappedId[designator]
            val cameraAzimuthDeg = cameraTelemetry?.fovAzimuthDeg?.takeIf { it.isFinite() }
            val horizontalCameraFovDeg = cameraTelemetry?.horizontalFovDeg
                ?.takeIf { it.isFinite() && it > 0.0 && it <= 180.0 }
            // Preserve the pre-FOV status-label heading selection. The marker arrow and
            // optional long bearing line are both derived from recent movement below.
            val headingDeg = cameraTelemetry?.azimuthDeg?.takeIf { it.isFinite() }
                ?: viewModel.droneDisplayStateFor(designator)?.headingDeg?.takeIf { it.isFinite() }
            Pair(
                DroneMapPoint(
                    designator = designator,
                    remoteId = state.source?.remoteId ?: designator,
                    lat = lat,
                    lng = lng,
                    altitudeM = altitudeM,
                    timestampMsec = timestampMsec,
                    receivedAtMsec = receivedAtMsec,
                    headingDeg = headingDeg,
                    cameraAzimuthDeg = cameraAzimuthDeg,
                    horizontalCameraFovDeg = horizontalCameraFovDeg,
                    droneSpec = state.source
                ),
                usingLocalTail
            )
        }
    }
    val peerDronePointEntries = peerTrafficMapPoints.values
        .filter { it.sampleTimestampMsec >= peerTrafficStaleCutoffMs }
        .groupBy { it.remoteId }
        .values
        .mapNotNull { candidates ->
            val point = candidates.maxWithOrNull(
                compareBy<PeerTrafficMapPoint> { it.sampleTimestampMsec }
                    .thenBy { it.receivedAtMsec }
                    .thenBy { it.sequence }
            ) ?: return@mapNotNull null
            Pair(
                DroneMapPoint(
                    designator = point.mappedId,
                    remoteId = point.remoteId,
                    lat = point.latitude,
                    lng = point.longitude,
                    altitudeM = point.altitudeMslMeters ?: 0.0,
                    timestampMsec = point.sampleTimestampMsec,
                    receivedAtMsec = point.receivedAtMsec,
                    headingDeg = point.headingDeg,
                    speedKnots = point.speedKnots,
                ),
                false
            )
        }
    val dronePointEntries = selectFreshestDroneMapEntries(
        localEntries = localDronePointEntries,
        peerEntries = peerDronePointEntries,
    )
    val unpublishedClueDelete by viewModel.unpublishedClueDelete.collectAsStateWithLifecycle()
    unpublishedClueDelete?.let { title ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissUnpublishedClueDelete() },
            title = { Text("Delete unpublished clue?") },
            text = { Text("$title has not been published. Deleting it removes it permanently.") },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmUnpublishedClueDelete() }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissUnpublishedClueDelete() }) { Text("Cancel") }
            },
        )
    }

    surfaceBriefing?.let { briefing ->
        AlertDialog(onDismissRequest = { surfaceBriefing = null }, title = { Text("Surface high-point briefing") },
            text = { androidx.compose.foundation.layout.Column(Modifier.verticalScroll(rememberScrollState())) { Text(briefing.text) } },
            confirmButton = { TextButton(onClick = { surfaceBriefing = null }) { Text("Done") } },
            dismissButton = { briefing.peak?.let { peak -> TextButton(onClick = {
                currentMapView?.let { map ->
                    val marker = org.osmdroid.views.overlay.Marker(map).apply {
                        position = GeoPoint(peak.latitude, peak.longitude); title = "Mapped surface high point"
                        snippet = briefing.text
                    }
                    map.overlays.add(marker); map.controller.setCenter(marker.position); map.invalidate()
                }
                surfaceBriefing = null
            }) { Text("Show high point") } } })
    }
    if (btrxDrawNotams) {
        MapPaneNotamDialogs(
            selectedNotam = selectedNotam,
            onSelectedNotamChange = { selectedNotam = it },
            selectedNotamGroup = selectedNotamGroup,
            onSelectedNotamGroupChange = { selectedNotamGroup = it },
            onShowOnMap = { notice ->
                selectedNotam = null
                selectedNotamGroup = null
                viewModel.showNotamOnMap(notice)
            }
        )
    }
    selectedArtifact?.let { artifact ->
        AlertDialog(
            onDismissRequest = { selectedArtifact = null },
            title = { Text(artifact.title) },
            text = {
                Text(
                    text = artifact.description.ifBlank { "No description is available for this map item." },
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = { selectedArtifact = null }) { Text("Close") }
            }
        )
    }
    val dronePoints = dronePointEntries.map { it.first }
    val footprintDEM = remember(context) { org.ncssar.rid2caltopo.video.mapcache.GeoTiffDemSource(context) }
    val footprintTerrain = remember { CameraFootprintTerrainCache() }
    val footprintProjection = remember { CameraFootprintProjectionClock() }
    // One worker reads the newest pose every half second. Results live outside Compose state
    // so a finished pass does not rebuild every map overlay. An empty or cancelled pass keeps
    // the previous outline while the aircraft is still inside the reuse tolerance.
    LaunchedEffect(footprintDEM) {
        while (isActive) {
            val snapshot = currentCameraFootprintInputs(viewModel)
            if (snapshot.isEmpty()) {
                footprintTerrain.value = emptyMap()
                delay(500L)
                continue
            }
            val previous = footprintTerrain.value
            val computed = withContext(Dispatchers.IO) {
                val workerContext = coroutineContext
                footprintDEM.withS1mSamplingSession { sample ->
                    snapshot.mapValues { (designator, input) ->
                        val deadline = android.os.SystemClock.elapsedRealtime() + 100L
                        input to CameraFootprintGeometry.project(input, elevation = sample,
                            cancelled = { !workerContext.isActive ||
                                android.os.SystemClock.elapsedRealtime() >= deadline },
                            edgeSubdivisions = 1)
                    }
                }
            }
            ensureActive()
            footprintTerrain.value = mergeCameraFootprintTerrain(previous, computed, snapshot)
            delay(500L)
        }
    }
    val mapStreams by viewModel.streams.collectAsStateWithLifecycle()
    val streamFocusArrival = viewModel.mapStreamFocusArrival
    val droneDesignatorByMappedId = mapStreams.values
        .filter { it.state == StreamState.LIVE && !it.isLocalPlayback }
        .mapNotNull { stream ->
            viewModel.mapDesignatorForStream(stream.designator)?.let { mappedId ->
                mappedId to stream.designator
            }
        }
        .toMap()
    val liveStreamMapDesignators = mapStreams.values
        .filter { it.state == StreamState.LIVE && !it.isLocalPlayback }
        .map { stream ->
            val mapped = viewModel.mapDesignatorForStream(stream.designator)
            dronePoints.singleOrNull { sameMapDrone(it.designator, mapped) }?.designator
        }
    LaunchedEffect(followFocusedDroneEnabled, focusedPath, operatorAdjustedViewport, liveStreamMapDesignators) {
        if (!isInsetMode && notamMapFocusRequest == null) {
            val arrivingDrone = streamFocusArrival.observe(liveStreamMapDesignators)
            if (arrivingDrone != null) {
                viewModel.focusMapDrone(arrivingDrone)
                initialViewportApplied = true
                initialViewportArtifactCount = artifactOverlayState.totalFeatures
                if (followFocusedDroneEnabled) operatorAdjustedViewport = false
                return@LaunchedEffect
            }
            initialStreamMapFocus(
                followFocusedDroneEnabled, focusedPath, operatorAdjustedViewport, liveStreamMapDesignators
            )?.let(viewModel::focusMapDrone)
        }
    }
    val localTailHeadOverrideCount = dronePointEntries.count { it.second }
    var offlineBoundaryOptions by remember { mutableStateOf<List<OfflineBoundaryOption>>(emptyList()) }
    LaunchedEffect(artifactOverlayState) {
        if (artifactOverlayState.totalFeatures == 0) {
            offlineBoundaryOptions = emptyList()
            return@LaunchedEffect
        }
        mapBackgroundWorkStatus = MapPaneBackgroundWorkStatus("Preparing map boundaries")
        val computed = withContext(Dispatchers.Default) {
            buildOfflineBoundaryOptions(artifactOverlayState)
        }
        offlineBoundaryOptions = computed
        if (mapBackgroundWorkStatus?.label == "Preparing map boundaries") {
            mapBackgroundWorkStatus = null
        }
    }
    LaunchedEffect(offlineBoundaryOptions) {
        val selectedStillExists = offlineBoundaryOptions.any { it.id == offlinePrepBoundaryId }
        if (!selectedStillExists) {
            offlinePrepBoundaryId = offlineBoundaryOptions.firstOrNull()?.id
        }
        if (offlineBoundaryOptions.isEmpty() && offlinePrepAreaMode == OfflinePrepAreaMode.MapBoundary) {
            offlinePrepAreaMode = OfflinePrepAreaMode.Viewport
        }
    }
    LaunchedEffect(baseLayer) {
        tileIoActiveUntilMs = System.currentTimeMillis() + TILE_IO_ACTIVE_GRACE_MS
    }
    LaunchedEffect(autoRemoveBadTiles) {
        BadTilePolicy.setAutoRemoveEnabled(context, autoRemoveBadTiles)
    }
    LaunchedEffect(context, firstLiveTilePriorityPassComplete) {
        if (!firstLiveTilePriorityPassComplete) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            try {
                val appContext = context.applicationContext
                val prefs = appContext.getSharedPreferences(MAP_CACHE_PREFS_NAME, 0)
                val signature =
                    "tile=${MapCachePolicy.TILE_CACHE_VERSION}|icon=${MapCachePolicy.ICON_CACHE_VERSION}|dem=v1|safIndex=2|root=${mapCacheRootSignature(appContext)}"
                if (prefs.getString(MAP_CACHE_PREWARM_SIG_KEY, null) == signature) return@withContext
                val startMs = System.currentTimeMillis()
                tileCacheWriter.prewarm()
                iconCacheService.prewarm()
                prefs.edit().putString(MAP_CACHE_PREWARM_SIG_KEY, signature).apply()
                val elapsedMs = System.currentTimeMillis() - startMs
                MapCacheDebug.log("prewarm auto complete elapsedMs=$elapsedMs sig=$signature")
            } catch (e: Exception) {
                MapCacheDebug.log("prewarm auto failed err=${e.javaClass.simpleName}:${e.message}")
            }
        }
    }
    LaunchedEffect(baseLayer, visibleTileZoom, localDeviceRefreshToken, dronePoints, offlinePrepInFlight) {
        val generation = liveTilePriorityGeneration.incrementAndGet()
        val passZoom = visibleTileZoom
        val passBaseLayer = baseLayer
        val passDronePoints = dronePoints
        val previousJob = liveTilePriorityJobRef.getAndSet(
            uiScope.launch(Dispatchers.IO) {
                val source = tileSourceForBaseLayer(passBaseLayer)
                val tabletLocation = CaltopoMap.GetMyLocation()?.takeIf {
                    it.latitude.isFinite() && it.longitude.isFinite()
                }?.let { GeoPoint(it.latitude, it.longitude) }
                val requests = liveTilePriorityRequests(
                    tabletLocation = tabletLocation,
                    dronePoints = passDronePoints.map { TilePriorityPoint(it.lat, it.lng, it.headingDeg) },
                    visibleZoom = passZoom
                )
                if (requests.isEmpty()) {
                    withContext(Dispatchers.Main.immediate) {
                        if (liveTilePriorityGeneration.get() == generation) {
                            firstLiveTilePriorityPassComplete = true
                        }
                    }
                    return@launch
                }
                val passStartMs = System.currentTimeMillis()
                val attemptedRequests = AtomicInteger(0)
                val availableRequests = AtomicInteger(0)
                val fetchConcurrency = MapTileUsagePolicy.liveFetchConcurrency(source.name())
                // Skip routine start for trivial single-request passes; slow/cancelled still logged below.
                if (requests.size > 1) {
                    LogThrottle.summarize("mapcache.live-priority", 60_000L)?.let { count ->
                        MapCacheDebug.debug(
                            MapCacheDebug.TAG_TILE,
                            "live-priority pass start count=$count zoom=$passZoom requests=${requests.size} " +
                                "source=${source.name()} concurrency=$fetchConcurrency"
                        )
                    }
                }
                try {
                    suspend fun fetchOne(request: LiveTileRequest): Boolean {
                        if (request.requiresCurrentCached && !tileCacheWriter.exists(source, request.currentTileIndex)) {
                            return false
                        }
                        val key = "${source.name()}:${request.tileIndex}"
                        if (key in autoPrefetchedMapTiles) return false
                        attemptedRequests.incrementAndGet()
                        val taskStartMs = System.currentTimeMillis()
                        val available = if (fetchConcurrency <= 1) {
                            tileFetchPriorityScheduler.highPriority {
                                prefetchMapTileIfMissing(
                                    source,
                                    request.tileIndex,
                                    tileCacheWriter,
                                    offlineHttpClient,
                                    reason = "live-priority"
                                )
                            }
                        } else {
                            // USGS/USFS: fetch on IO so the single-thread high pool cannot serialize them.
                            withContext(Dispatchers.IO) {
                                prefetchMapTileIfMissing(
                                    source,
                                    request.tileIndex,
                                    tileCacheWriter,
                                    offlineHttpClient,
                                    reason = "live-priority"
                                )
                            }
                        }
                        val taskElapsedMs = System.currentTimeMillis() - taskStartMs
                        if (taskElapsedMs >= 1_000L) {
                            MapCacheDebug.warn(
                                MapCacheDebug.TAG_TILE,
                                "live-priority tile slow zoom=$passZoom source=${source.name()} " +
                                    "tile=${request.tileIndex} elapsedMs=$taskElapsedMs"
                            )
                        }
                        if (available) {
                            autoPrefetchedMapTiles.add(key)
                            availableRequests.incrementAndGet()
                        }
                        return available
                    }
                    if (fetchConcurrency <= 1) {
                        for (request in requests) {
                            currentCoroutineContext().ensureActive()
                            fetchOne(request)
                        }
                    } else {
                        val gate = Semaphore(fetchConcurrency)
                        coroutineScope {
                            requests.map { request ->
                                async {
                                    gate.withPermit {
                                        currentCoroutineContext().ensureActive()
                                        fetchOne(request)
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                } catch (e: CancellationException) {
                    val elapsedMs = System.currentTimeMillis() - passStartMs
                    MapCacheDebug.debug(
                        MapCacheDebug.TAG_TILE,
                        "live-priority pass cancelled zoom=$passZoom requests=${requests.size} " +
                            "attempted=${attemptedRequests.get()} elapsedMs=$elapsedMs"
                    )
                    throw e
                } finally {
                    val elapsedMs = System.currentTimeMillis() - passStartMs
                    if (elapsedMs >= 1_000L) {
                        MapCacheDebug.warn(
                            MapCacheDebug.TAG_TILE,
                            "live-priority pass slow zoom=$passZoom requests=${requests.size} " +
                                "attempted=${attemptedRequests.get()} available=${availableRequests.get()} elapsedMs=$elapsedMs"
                        )
                    } else if (elapsedMs > 0L && attemptedRequests.get() > 0) {
                        // Suppress no-op passes (e.g. requests=1 elapsedMs=0).
                        MapCacheDebug.debug(
                            MapCacheDebug.TAG_TILE,
                            "live-priority pass done zoom=$passZoom requests=${requests.size} " +
                                "attempted=${attemptedRequests.get()} available=${availableRequests.get()} elapsedMs=$elapsedMs"
                        )
                    }
                    if (currentCoroutineContext().isActive) {
                        withContext(Dispatchers.Main.immediate) {
                            if (liveTilePriorityGeneration.get() == generation) {
                                firstLiveTilePriorityPassComplete = true
                            }
                        }
                    }
                }
            }
        )
        previousJob?.cancel()
    }
    LaunchedEffect(
        showOfflinePrepDialog,
        offlinePrepAreaMode,
        offlinePrepBoundaryId,
        offlinePrepIncludeDem,
        offlinePrepIncludeAol,
        offlinePrepDemResolution,
        offlinePrepIncludeUsgsScannedTopo,
        offlinePrepIncludeUsfsTopo,
        offlinePrepIncludeContours,
        offlinePrepUsgsMinZoom,
        offlinePrepUsgsMaxZoom,
        offlinePrepUsfsMinZoom,
        offlinePrepUsfsMaxZoom,
        offlinePrepContoursMinZoom,
        offlinePrepContoursMaxZoom,
        offlinePrepMapBounds(),
        offlineBoundaryOptions
    ) {
        if (!showOfflinePrepDialog) return@LaunchedEffect
        offlinePrepEstimateRunning = true
        offlinePrepEstimate = OfflinePrepEstimate(ready = false)
        val selectedBoundary =
            if (offlinePrepAreaMode == OfflinePrepAreaMode.MapBoundary) {
                offlineBoundaryOptions.firstOrNull { it.id == offlinePrepBoundaryId }?.boundary
            } else {
                null
            }
        val estimateBounds = selectedBoundary?.bounds ?: offlinePrepMapBounds()
        if (estimateBounds == null) {
            offlinePrepEstimateRunning = false
            offlinePrepEstimate = OfflinePrepEstimate(ready = false)
            return@LaunchedEffect
        }
        val includeUsgs = offlinePrepIncludeUsgsScannedTopo
        val includeUsfs = offlinePrepIncludeUsfsTopo
        val includeContours = offlinePrepIncludeContours
        val usgsZoom = offlinePrepZoomRange(UsgsScannedTopoTileSource, offlinePrepUsgsMinZoom, offlinePrepUsgsMaxZoom)
        val usfsZoom = offlinePrepZoomRange(UsfsTopoTileSource, offlinePrepUsfsMinZoom, offlinePrepUsfsMaxZoom)
        val contoursZoom = offlinePrepZoomRange(UsgsContoursTileSource, offlinePrepContoursMinZoom, offlinePrepContoursMaxZoom)
        val computed = withContext(Dispatchers.Default) {
            var tileEstimate = 0
            if (includeUsgs && !usgsZoom.isEmpty()) {
                tileEstimate += estimateTileCountApproximate(
                    bounds = estimateBounds,
                    minZoom = usgsZoom.first,
                    maxZoom = usgsZoom.last,
                    clipBoundary = selectedBoundary
                )
            }
            if (includeUsfs && !usfsZoom.isEmpty()) {
                tileEstimate += estimateTileCountApproximate(
                    bounds = estimateBounds,
                    minZoom = usfsZoom.first,
                    maxZoom = usfsZoom.last,
                    clipBoundary = selectedBoundary
                )
            }
            if (includeContours && !contoursZoom.isEmpty()) {
                tileEstimate += estimateTileCountApproximate(
                    bounds = estimateBounds,
                    minZoom = contoursZoom.first,
                    maxZoom = contoursZoom.last,
                    clipBoundary = selectedBoundary
                )
            }
            val demEstimate = if (offlinePrepIncludeDem) {
                estimateDemDownloadCount(estimateBounds, offlinePrepDemResolution)
            } else 0
            val tileCacheMb = (tileEstimate.toLong() * 20_000L) / (1024.0 * 1024.0)
            val demCacheMb = if (offlinePrepIncludeDem) {
                conservativeDemBytes(estimateBounds, offlinePrepDemResolution) / (1024.0 * 1024.0)
            } else 0.0
            OfflinePrepEstimate(
                tileEstimate = tileEstimate,
                demEstimate = demEstimate,
                estimatedTileCacheMb = tileCacheMb,
                estimatedDemCacheMb = demCacheMb,
                ready = true
            )
        }
        offlinePrepEstimate = computed
        offlinePrepEstimateRunning = false
        offlinePrepAvailableBytes = withContext(Dispatchers.IO) {
            queryAvailableCacheBytes(context)
        }
        offlinePrepCurrentTileCacheBytes = withContext(Dispatchers.IO) {
            UnifiedMapCache.usage(context).total
        }
        offlinePrepTileCacheCapBytes = withContext(Dispatchers.IO) {
            MapCachePolicy.tileCacheMaxBytes(context)
        }
    }
    LaunchedEffect(
        showOfflinePrepDialog,
        offlinePrepAreaMode,
        offlinePrepBoundaryId,
        offlinePrepIncludeDem,
        offlinePrepIncludeAol,
        offlinePrepDemResolution,
        offlinePrepIncludeUsgsScannedTopo,
        offlinePrepIncludeUsfsTopo,
        offlinePrepIncludeContours,
        offlinePrepUsgsMinZoom,
        offlinePrepUsgsMaxZoom,
        offlinePrepUsfsMinZoom,
        offlinePrepUsfsMaxZoom,
        offlinePrepContoursMinZoom,
        offlinePrepContoursMaxZoom,
        offlinePrepMapBounds(),
        offlineBoundaryOptions,
        offlinePrepInFlight,
        offlinePrepProgress.phase
    ) {
        if (!showOfflinePrepDialog) {
            offlinePrepCacheStatus = OfflinePrepCacheStatus()
            return@LaunchedEffect
        }
        if (offlinePrepInFlight) {
            offlinePrepCacheStatus = OfflinePrepCacheStatus(checked = false)
            return@LaunchedEffect
        }
        val selectedBoundary =
            if (offlinePrepAreaMode == OfflinePrepAreaMode.MapBoundary) {
                offlineBoundaryOptions.firstOrNull { it.id == offlinePrepBoundaryId }?.boundary
            } else {
                null
            }
        val prepBounds = selectedBoundary?.bounds ?: offlinePrepMapBounds()
        if (prepBounds == null) {
            offlinePrepCacheStatus = OfflinePrepCacheStatus()
            return@LaunchedEffect
        }
        offlinePrepCacheStatus = OfflinePrepCacheStatus(checked = false)
        val tileSources = offlinePrepTileSources(
            includeUsgsScannedTopo = offlinePrepIncludeUsgsScannedTopo,
            includeUsfsTopo = offlinePrepIncludeUsfsTopo,
            includeContours = offlinePrepIncludeContours
        )
        val usgsZoom = offlinePrepZoomRange(UsgsScannedTopoTileSource, offlinePrepUsgsMinZoom, offlinePrepUsgsMaxZoom)
        val usfsZoom = offlinePrepZoomRange(UsfsTopoTileSource, offlinePrepUsfsMinZoom, offlinePrepUsfsMaxZoom)
        val contoursZoom = offlinePrepZoomRange(UsgsContoursTileSource, offlinePrepContoursMinZoom, offlinePrepContoursMaxZoom)
        val includeDem = offlinePrepIncludeDem
        val computed = withContext(Dispatchers.IO) {
            var tileMissing = 0
            for (tileSource in tileSources) {
                ensureActive()
                val zoom = when (tileSource.name()) {
                    UsgsScannedTopoTileSource.name() -> usgsZoom
                    UsfsTopoTileSource.name() -> usfsZoom
                    else -> contoursZoom
                }
                if (zoom.isEmpty()) continue
                forEachTileIndexForBounds(
                    bounds = prepBounds,
                    minZoom = zoom.first,
                    maxZoom = zoom.last,
                    clipBoundary = selectedBoundary
                ) { tileIndex ->
                    ensureActive()
                    if (!tileCacheWriter.exists(tileSource, tileIndex)) {
                        tileMissing++
                    }
                }
            }
            var demMissing = 0
            if (includeDem) {
                ensureActive()
                val archiveRoot = CaltopoClient.GetArchiveDir()
                val demDir = archiveRoot?.findFile("cache")?.findFile("dem")
                val downloads = runCatching {
                    resolveDemDownloads(prepBounds, offlinePrepDemResolution, demAutoFetchClient)
                }.getOrDefault(emptyList())
                for (download in downloads) {
                    ensureActive()
                    val demFile = demDir?.findFile(download.fileName)
                    if (demFile?.isFile != true && !hasCachedS1mPieces(download, demDir, context)) {
                        demMissing++
                    }
                }
            }
            OfflinePrepCacheStatus(
                checked = true,
                tileMissing = tileMissing,
                demMissing = demMissing
            )
        }
        offlinePrepCacheStatus = computed
    }

    fun selectedTileSource(): org.osmdroid.tileprovider.tilesource.ITileSource {
        return tileSourceForBaseLayer(baseLayer)
    }

    fun currentOfflinePrepSelectionKey(): String? {
        val boundary =
            if (offlinePrepAreaMode == OfflinePrepAreaMode.MapBoundary) {
                offlineBoundaryOptions.firstOrNull { it.id == offlinePrepBoundaryId }?.boundary
            } else {
                null
            }
        val bounds = boundary?.bounds ?: offlinePrepMapBounds() ?: return null
        val areaKey =
            if (offlinePrepAreaMode == OfflinePrepAreaMode.MapBoundary) {
                "boundary:${offlinePrepBoundaryId ?: "none"}"
            } else {
                "viewport"
            }
        return listOf(
            "usgs=$offlinePrepIncludeUsgsScannedTopo",
            "usgsZoom=$offlinePrepUsgsMinZoom-$offlinePrepUsgsMaxZoom",
            "usfs=$offlinePrepIncludeUsfsTopo",
            "usfsZoom=$offlinePrepUsfsMinZoom-$offlinePrepUsfsMaxZoom",
            "dem=$offlinePrepIncludeDem",
            "aol=$offlinePrepIncludeAol",
            "demResolution=${offlinePrepDemResolution.meters}m",
            "contours=$offlinePrepIncludeContours",
            "contoursZoom=$offlinePrepContoursMinZoom-$offlinePrepContoursMaxZoom",
            areaKey,
            "n=${"%.5f".format(Locale.US, bounds.latNorth)}",
            "s=${"%.5f".format(Locale.US, bounds.latSouth)}",
            "w=${"%.5f".format(Locale.US, bounds.lonWest)}",
            "e=${"%.5f".format(Locale.US, bounds.lonEast)}"
        ).joinToString("|")
    }

    LaunchedEffect(showOfflinePrepDialog,offlinePrepIncludeAol,offlinePrepAreaMode,offlinePrepBoundaryId,offlinePrepMapBounds(),offlineBoundaryOptions,offlinePrepAolCatalogAttempt,offlinePrepInFlight) {
        if(offlinePrepStartChecking) return@LaunchedEffect // The Start check owns the plan and status until it finishes.
        val selectedBounds=if(offlinePrepAreaMode==OfflinePrepAreaMode.MapBoundary) offlineBoundaryOptions.firstOrNull { it.id==offlinePrepBoundaryId }?.boundary?.bounds else offlinePrepMapBounds()
        val selectedSurfaceBounds=selectedBounds?.let { org.ncssar.rid2caltopo.video.surface.SurfaceBounds(it.lonWest,it.latSouth,it.lonEast,it.latNorth) }
        if(org.ncssar.rid2caltopo.video.surface.surfaceCatalogAction(offlinePrepInFlight,showOfflinePrepDialog,offlinePrepIncludeAol,offlinePrepAolPlan?.bounds,selectedSurfaceBounds)==org.ncssar.rid2caltopo.video.surface.SurfaceCatalogAction.Preserve) return@LaunchedEffect
        offlinePrepAolPlan=null;offlinePrepAolPlanText="";offlinePrepAolCatalogFailed=false;offlinePrepAolCatalogChecking=false
        if(showOfflinePrepDialog && offlinePrepIncludeAol && !offlinePrepInFlight) {
            val selected=if(offlinePrepAreaMode==OfflinePrepAreaMode.MapBoundary) offlineBoundaryOptions.firstOrNull { it.id==offlinePrepBoundaryId }?.boundary?.bounds else offlinePrepMapBounds()
            if(selected!=null) {
                offlinePrepAolCatalogChecking=true
                offlinePrepAolPlanText="Checking USGS lidar coverage and file sizes…"
                try {
                    val b=org.ncssar.rid2caltopo.video.surface.SurfaceBounds(selected.lonWest,selected.latSouth,selected.lonEast,selected.latNorth)
                    val plan=org.ncssar.rid2caltopo.video.surface.SurfacePreparation.plan(b,demAutoFetchClient,context=context)
                    offlinePrepAolPlan=plan
                    offlinePrepAolPlanText=if(plan.reused) "AOL already prepared — using cached tiles" else "AOL: ${plan.sources.size} lidar files, ${plan.advertisedBytes/1_000_000} MB advertised; ${plan.tiles} local 1 m tiles. Source sizes may differ."
                } catch(e: CancellationException) { throw e }
                catch(e: Exception) { offlinePrepAolCatalogFailed=true;offlinePrepAolPlanText=e.message ?: "AOL catalog unavailable" }
                finally { if(kotlinx.coroutines.currentCoroutineContext().isActive) offlinePrepAolCatalogChecking=false }
            }
        }
    }
    /**
     * Deletes raw AOL lidar work off the main thread. The files live for one Download Map session, which ends on
     * Close, Cancel ([sessionEnded]), auto-close, a dismiss while idle, or a download ending while the window is
     * hidden. After a failure with the window showing they stay for Retry. Never runs while a download is active.
     */
    fun discardAolWorkIfDialogClosed(sessionEnded: Boolean = false) {
        if(offlinePrepInFlight || (showOfflinePrepDialog && !sessionEnded)) return
        if(offlinePrepAolReport.startsWith("AOL failed")) offlinePrepAolReport=""
        val appContext=context.applicationContext
        offlinePrepCoordinator.scope.launch(Dispatchers.IO) {
            org.ncssar.rid2caltopo.video.surface.SurfacePreparation.discardRetained(appContext)
        }
    }

    // Kept lidar files only survive while the dialog stays open for a Retry of the same AOL selection:
    // drop them when the dialog closes (any way), AOL is turned off, or the selection's plan changes.
    LaunchedEffect(showOfflinePrepDialog,offlinePrepIncludeAol,offlinePrepAolPlan,offlinePrepInFlight,offlinePrepStartChecking) {
        if(offlinePrepInFlight) return@LaunchedEffect
        if(!showOfflinePrepDialog) { discardAolWorkIfDialogClosed();return@LaunchedEffect }
        if(offlinePrepStartChecking) return@LaunchedEffect
        val plan=offlinePrepAolPlan
        if(offlinePrepIncludeAol && plan==null) return@LaunchedEffect // Still checking; decide once the plan is known.
        withContext(Dispatchers.IO) {
            org.ncssar.rid2caltopo.video.surface.SurfacePreparation.discardRetained(context,plan?.takeIf { offlinePrepIncludeAol && !it.reused })
        }
    }
    if(showOfflinePrepDialog && offlinePrepAolCatalogChecking) {
        AlertDialog(
            onDismissRequest={ offlinePrepIncludeAol=false;offlinePrepAolCatalogChecking=false },
            title={ Text("Checking download requirements…") },
            text={ Column(verticalArrangement=Arrangement.spacedBy(16.dp)) {
                androidx.compose.material3.CircularProgressIndicator()
                Text("Checking coverage, file sizes, and available storage for the selected area. Temporary service failures are retried automatically.")
            } },
            confirmButton={ TextButton(onClick={ offlinePrepIncludeAol=false;offlinePrepAolCatalogChecking=false }) { Text("Cancel") } }
        )
    }
    val offlinePrepReadyByCompletion = remember(
        offlinePrepInFlight,
        offlinePrepCompletedSelectionKey,
        offlinePrepAreaMode,
        offlinePrepBoundaryId,
        offlinePrepIncludeDem,
        offlinePrepIncludeAol,
        offlinePrepDemResolution,
        offlinePrepIncludeUsgsScannedTopo,
        offlinePrepIncludeUsfsTopo,
        offlinePrepIncludeContours,
        offlinePrepUsgsMinZoom,
        offlinePrepUsgsMaxZoom,
        offlinePrepUsfsMinZoom,
        offlinePrepUsfsMaxZoom,
        offlinePrepContoursMinZoom,
        offlinePrepContoursMaxZoom,
        offlinePrepMapBounds(),
        offlineBoundaryOptions
    ) {
        !offlinePrepInFlight && offlinePrepCompletedSelectionKey != null &&
            offlinePrepCompletedSelectionKey == currentOfflinePrepSelectionKey()
    }
    val offlinePackageReady = offlinePrepCacheStatus.readyForPackage || offlinePrepReadyByCompletion

    fun startMutualAidShare() {
        val prepBounds = viewportSnapshot.bounds
        if (prepBounds == null) {
            CaltopoClient.ShowToast("Map package export needs visible map bounds.")
            return
        }
        val selectedTiles = maPackageTiles.toSet()
        val mappingLayers = displayedMappingLayers.toList()
        preparingMutualAidShare = true
        uiScope.launch(Dispatchers.IO) {
            val packageName = "Map_Package_${System.currentTimeMillis()}"
            val exportResult = MutualAidPackageManager.exportPackageToTempFile(
                context = context,
                packageName = packageName,
                bounds = prepBounds,
                tileSources = mapPackageSources(selectedTiles),
                includeDem = "DEM" in selectedTiles,
                includeAol = "AOL" in selectedTiles,
                mappingLayers = if ("R2C Mapping layers" in selectedTiles) mappingLayers else emptyList(),
            )
            val result = if (exportResult.first && exportResult.second != null) {
                MutualAidPackageTransferManager.startShareSession(context, exportResult.second!!, packageName)
            } else {
                false to "Failed to build map package."
            }
            withContext(Dispatchers.Main.immediate) {
                preparingMutualAidShare = false
                CaltopoClient.ShowToast(result.second)
            }
        }
    }

    fun openMutualAidPackageDialog() {
        maPackageTiles = mapPackageTileLabels.toSet() +
            if (displayedMappingLayers.isNotEmpty()) setOf("R2C Mapping layers") else emptySet()
        showMutualAidPackageDialog = true
    }

    fun startOfflinePrep(bounds: BoundingBox, clipBoundary: GeoBoundary?) {
        if (offlinePrepInFlight) return
        val includeAol=offlinePrepIncludeAol
        val aolPlan=if(includeAol) offlinePrepAolPlan else null
        if(includeAol && (aolPlan==null || aolPlan.bounds!=org.ncssar.rid2caltopo.video.surface.SurfaceBounds(bounds.lonWest,bounds.latSouth,bounds.lonEast,bounds.latNorth))) {
            CaltopoClient.ShowToast("Wait for the AOL coverage and size check for this region.");return
        }
        offlinePrepAolReport=""
        offlinePrepFailureNotice=null
        offlinePrepCompletedSelectionKey=null
        offlinePrepAutoCloseJob?.cancel()
        offlinePrepAutoCloseJob = null
        offlinePrepActiveCalls.clear()
        offlinePrepCancelRequested = false
        offlinePrepInFlight = true
        val tileSources = offlinePrepTileSources(
            includeUsgsScannedTopo = offlinePrepIncludeUsgsScannedTopo,
            includeUsfsTopo = offlinePrepIncludeUsfsTopo,
            includeContours = offlinePrepIncludeContours
        )
        val sourceZoomByName = tileSources.associate { source ->
            val zoom = when (source.name()) {
                UsgsScannedTopoTileSource.name() ->
                    offlinePrepZoomRange(source, offlinePrepUsgsMinZoom, offlinePrepUsgsMaxZoom)
                UsfsTopoTileSource.name() ->
                    offlinePrepZoomRange(source, offlinePrepUsfsMinZoom, offlinePrepUsfsMaxZoom)
                else ->
                    offlinePrepZoomRange(source, offlinePrepContoursMinZoom, offlinePrepContoursMaxZoom)
            }
            source.name() to zoom
        }
        val tileLayerLabels = buildList {
            for (source in tileSources) {
                when (source.name()) {
                    UsgsScannedTopoTileSource.name() -> add("USGS Scanned Topo")
                    UsfsTopoTileSource.name() -> add("USFS Topo")
                    UsgsContoursTileSource.name() -> add("Contours")
                    else -> add(source.name())
                }
            }
        }
        offlinePrepProgress = OfflinePrepProgress(
            phase = "Preparing", total = 0, completed = 0, includesAol = aolPlan != null,
            tileLayers = tileLayerLabels, includesDem = offlinePrepIncludeDem,
            aolFilesTotal = aolPlan?.sources?.size ?: 0, aolTilesTotal = aolPlan?.tiles ?: 0
        )
        val offlinePrepTileFetchScheduler = offlinePrepCoordinator.begin(context)
        val includeDem = offlinePrepIncludeDem
        val demResolution = offlinePrepDemResolution
        val includeContours = offlinePrepIncludeContours
        // Field trials returned supplier abuse tiles. High concurrency does not appear
        // supported by tile suppliers; retain the implementation disabled for investigation.
        val maximizeThroughput = false
        val estimatedTileOps = offlinePrepEstimate.tileEstimate
        var estimatedDemOps = if (includeDem) estimateDemDownloadCount(bounds, demResolution) else 0
        var estimatedTotalOps = (estimatedTileOps + estimatedDemOps + (aolPlan?.tiles ?: 0)).coerceAtLeast(1)
        val selectionKey = currentOfflinePrepSelectionKey()
        val tabletLocation = CaltopoMap.GetMyLocation()?.takeIf {
            it.latitude.isFinite() && it.longitude.isFinite()
        }?.let { GeoPoint(it.latitude, it.longitude) }
        val dronePathPoints = dronePoints.mapNotNull { point ->
            if (point.lat.isFinite() && point.lng.isFinite()) GeoPoint(point.lat, point.lng) else null
        }
        offlinePrepJob = offlinePrepCoordinator.scope.launch(Dispatchers.IO) {
            if (tileSources.isEmpty() && !includeDem && aolPlan == null) {
                withContext(Dispatchers.Main.immediate) {
                    offlinePrepInFlight = false
                    offlinePrepJob = null
                    offlinePrepCoordinator.finish()
                    CaltopoClient.ShowToast("Select at least one map layer or elevation data type.")
                }
                return@launch
            }
            tileCacheWriter.prewarm()
            val demDownloads = if (includeDem) {
                try {
                    resolveDemDownloads(bounds, demResolution, demAutoFetchClient)
                } catch (e: Exception) {
                    withContext(Dispatchers.Main.immediate) {
                        offlinePrepInFlight = false
                        offlinePrepJob = null
                        offlinePrepCoordinator.finish()
                        offlinePrepProgress = offlinePrepProgress.copy(
                            phase = "Failed: ${e.message ?: e.javaClass.simpleName}",
                            failure = "terrain catalog check failed: " + OfflinePrepProgressText.describeFailure(e, "USGS")
                        )
                    offlinePrepFailureNoticeNeutral=false
                    discardAolWorkIfDialogClosed()
                    offlinePrepFailureNotice="${e.message ?: "Download interrupted"}. Completed map and terrain files are still available, along with any lidar files already downloaded. Retry reuses them and fetches only what is missing."
                    CaltopoClient.CTError("OfflinePreparation", "Download failed: ${e.message ?: e.javaClass.simpleName}")
                        CaltopoClient.ShowToast("DEM planning failed: ${e.message ?: e.javaClass.simpleName}")
                    }
                    return@launch
                }
            } else emptyList()
            estimatedDemOps = demDownloads.size
            estimatedTotalOps = (estimatedTileOps + estimatedDemOps + (aolPlan?.tiles ?: 0)).coerceAtLeast(1)
            val estimatedTileBytes = estimatedTileOps.toLong() * 20_000L
            val demEstimatedBytes = demDownloads.associateWith {
                estimatedDemDownloadBytes(it, demResolution)
            }
            val estimatedTotalBytes = (
                estimatedTileBytes + demEstimatedBytes.values.sum() + (aolPlan?.let { it.advertisedBytes+it.tiles*8_000_000L } ?: 0)
            ).coerceAtLeast(1L)
            // Resolve the GeoTIFF DEM storage directory once for this download job.
            // archiveDemDir is null when no archive directory is configured.
            val archiveDemDir: DocumentFile? = if (includeDem) {
                val archiveRoot = CaltopoClient.GetArchiveDir()
                val cacheDir = archiveRoot?.findFile("cache")
                cacheDir?.findFile("dem") ?: cacheDir?.createDirectory("dem")
            } else null
            // Dedicated HTTP client for large USGS GeoTIFF downloads.
            val geoTiffHttpClient = OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.MINUTES)
                .build()
            val completed = AtomicInteger(0)
            val tileCompleted = AtomicInteger(0)
            val demCompleted = AtomicInteger(0)
            val hits = AtomicInteger(0)
            val fetched = AtomicInteger(0)
            val tileFailed = AtomicInteger(0)
            val demFailed = AtomicInteger(0)
            val demHits = AtomicInteger(0)
            val demFetched = AtomicInteger(0)
            val totalFailed = AtomicInteger(0)
            val completedEstimatedBytes = AtomicLong(0L)
            val activeDemBytes = ConcurrentHashMap<String, Long>()
            val tileFailureLogCount = AtomicInteger(0)
            val demFailureLogCount = AtomicInteger(0)
            val startedAt = System.currentTimeMillis()
            var lastUiUpdateMs = 0L
            var phase = "Downloading map tiles"
            val aolStage = java.util.concurrent.atomic.AtomicReference(OfflinePrepAolStage.Waiting)
            val aolFilesDone = AtomicInteger(0)
            val aolTilesDone = AtomicInteger(0)
            val aolFilesKept = AtomicInteger(0)
            val aolFailure = java.util.concurrent.atomic.AtomicReference<String?>(null)
            suspend fun pushProgress(force: Boolean = false) {
                val now = System.currentTimeMillis()
                if (!force && now - lastUiUpdateMs < 400L) return
                lastUiUpdateMs = now
                val done = completed.get()
                val tileDone = tileCompleted.get()
                val demDone = demCompleted.get()
                val demHit = demHits.get()
                val demFetch = demFetched.get()
                val hit = hits.get()
                val fetch = fetched.get()
                val tileFail = tileFailed.get()
                val demFail = demFailed.get()
                val failTotal = totalFailed.get()
                val elapsedSec = ((now - startedAt).coerceAtLeast(1L)).toDouble() / 1000.0
                val byteDone = (completedEstimatedBytes.get() + activeDemBytes.values.sum())
                    .coerceIn(0L, estimatedTotalBytes)
                val rate = byteDone.toDouble() / elapsedSec
                val displayTotal = maxOf(estimatedTotalOps, done)
                val displayTileTotal = maxOf(estimatedTileOps, tileDone)
                val displayDemTotal = maxOf(estimatedDemOps, demDone)
                val remainingBytes = (estimatedTotalBytes - byteDone).coerceAtLeast(0L)
                val eta = if (aolPlan == null && rate > 1.0) kotlin.math.ceil(remainingBytes / rate).toLong() else null
                withContext(Dispatchers.Main.immediate) {
                    offlinePrepProgress = OfflinePrepProgress(
                        phase = phase,
                        total = displayTotal,
                        completed = done,
                        tileTotal = displayTileTotal,
                        tileCompleted = tileDone,
                        demTotal = displayDemTotal,
                        demCompleted = demDone,
                        demHits = demHit,
                        demFetched = demFetch,
                        hits = hit,
                        fetched = fetch,
                        failed = tileFail,
                        demFailed = demFail,
                        totalFailed = failTotal,
                        completedBytes = byteDone,
                        totalBytes = estimatedTotalBytes,
                        bytesPerSec = rate,
                        etaSeconds = eta,
                        includesAol = aolPlan != null,
                        tileLayers = tileLayerLabels,
                        includesDem = includeDem,
                        aolStage = aolStage.get(),
                        aolFilesCompleted = aolFilesDone.get(),
                        aolFilesTotal = aolPlan?.sources?.size ?: 0,
                        aolTilesCompleted = aolTilesDone.get(),
                        aolFilesKept = aolFilesKept.get(),
                        aolTilesTotal = aolPlan?.tiles ?: 0,
                        aolFailure = aolFailure.get()
                    )
                }
            }

            try {
                coroutineScope {
                    val progressTicker = launch {
                        while (isActive) {
                            pushProgress(force = true)
                            delay(500L)
                        }
                    }
                    suspend fun processTile(tileSource: OnlineTileSourceBase, tileIndex: Long) {
                        require(tileSource.name() != OsmStandardTileSource.name()) { "OSM offline download is not permitted." }
                        ensureActive()
                        val z = MapTileIndex.getZoom(tileIndex)
                        // Past the supplier's native max zoom, live display overzooms a parent tile.
                        if (z > tileSource.maximumZoomLevel) {
                            hits.incrementAndGet()
                            tileCompleted.incrementAndGet()
                            completed.incrementAndGet()
                            completedEstimatedBytes.addAndGet(20_000L)
                            MapOfflinePrepRuntime.noteProgress()
                            return
                        }
                        val exists = tileCacheWriter.exists(tileSource, tileIndex)
                        if (exists) {
                            hits.incrementAndGet()
                        } else {
                            val x = MapTileIndex.getX(tileIndex)
                            val y = MapTileIndex.getY(tileIndex)
                            var failureDetail = ""
                            var ok = false
                            var absentCoverage = false
                            for (attempt in 1..OFFLINE_TILE_FETCH_MAX_ATTEMPTS) {
                                var retryable = false
                                ok = try {
                                    val url = tileSource.getTileURLString(tileIndex)
                                    val req = buildOfflineTileRequest(tileSource, url)
                                    val call = offlineHttpClient.newCall(req)
                                    offlinePrepActiveCalls += call
                                    try {
                                        offlinePrepTileFetchScheduler.lowPriority {
                                            call.execute().use { resp ->
                                                if (resp.code == 404) {
                                                    // Outside coverage / no-data: blank at display time.
                                                    absentCoverage = true
                                                    return@use true
                                                }
                                                if (!resp.isSuccessful) {
                                                    retryable = resp.code == 408 || resp.code == 429 || resp.code >= 500
                                                    failureDetail = "http=${resp.code} z=$z x=$x y=$y source=${tileSource.name()}"
                                                    return@use false
                                                }
                                                val body = resp.body ?: run {
                                                    retryable = true
                                                    return@use false
                                                }
                                                val bytes = body.bytes()
                                                val saved = tileCacheWriter.saveFile(
                                                    tileSource,
                                                    tileIndex,
                                                    ByteArrayInputStream(bytes),
                                                    null
                                                )
                                                if (!saved && failureDetail.isBlank()) {
                                                    val rejection = tileCacheWriter.describeRejectedWrite(tileSource, tileIndex, bytes)
                                                    failureDetail =
                                                        (rejection ?: "save-rejected") + " z=$z x=$x y=$y source=${tileSource.name()}"
                                                }
                                                saved
                                            }
                                        }
                                    } finally {
                                        offlinePrepActiveCalls.remove(call)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    retryable = true
                                    failureDetail = "ex=${e.javaClass.simpleName} z=$z x=$x y=$y source=${tileSource.name()}"
                                    false
                                }
                                if (ok || !retryable || attempt == OFFLINE_TILE_FETCH_MAX_ATTEMPTS) break
                                ensureActive()
                                delay(OFFLINE_TILE_FETCH_RETRY_DELAY_MSEC)
                            }
                            if (tileSource.name() == OsmStandardTileSource.name()) {
                                delay(OSM_OFFLINE_PREP_REQUEST_DELAY_MS)
                            }
                            if (ok) {
                                if (absentCoverage) hits.incrementAndGet() else fetched.incrementAndGet()
                            } else {
                                tileFailed.incrementAndGet()
                                totalFailed.incrementAndGet()
                                val n = tileFailureLogCount.incrementAndGet()
                                if (n <= 12 || (n % 50) == 0) {
                                    if (CTDebugEnabled(MAP_PANE_TAG))  CTDebug(MAP_PANE_TAG, "DownloadMap tile failure#$n $failureDetail")
                                    MapCacheDebug.log("download tile failure#$n $failureDetail")
                                }
                            }
                        }
                        tileCompleted.incrementAndGet()
                        completed.incrementAndGet()
                        completedEstimatedBytes.addAndGet(20_000L)
                        MapOfflinePrepRuntime.noteProgress()
                    }
                    suspend fun processDem(lat: Double, lng: Double) {
                        ensureActive()
                        val wasCached = demElevationService.hasCachedSample(lat, lng)
                        var failureDetail = "no-sample"
                        val sample = try {
                            demElevationService.sampleElevationMeters(lat, lng)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failureDetail = "ex=${e.javaClass.simpleName}:${e.message}"
                            null
                        }
                        if (sample == null) {
                            demFailed.incrementAndGet()
                            totalFailed.incrementAndGet()
                            val n = demFailureLogCount.incrementAndGet()
                            if (n <= 12 || (n % 50) == 0) {
                                MapCacheDebug.warnSummary(
                                    MapCacheDebug.TAG_DEM,
                                    reason = "download-dem-failure",
                                    detail = "count=$n detail=$failureDetail",
                                )
                                CTError(MAP_PANE_TAG, "DownloadMap DEM failure#$n reason=$failureDetail")
                            }
                        }
                        if (sample != null) {
                            if (wasCached) demHits.incrementAndGet() else demFetched.incrementAndGet()
                        }
                        demCompleted.incrementAndGet()
                        completed.incrementAndGet()
                        MapOfflinePrepRuntime.noteProgress()
                    }

                    // Downloads one planner-selected USGS GeoTIFF to archiveDir/cache/dem/.
                    // The descriptor covers geographic 30/10 m tiles and catalog-resolved 1 m tiles.
                    // Stream directly to disk because the finer products can be hundreds of MB.
                    suspend fun processGeoTiffTile(download: DemDownload) {
                        ensureActive()
                        val estimatedBytes = demEstimatedBytes.getValue(download)
                        val demDir = archiveDemDir
                        if (demDir == null) {
                            demFailed.incrementAndGet()
                            totalFailed.incrementAndGet()
                            demCompleted.incrementAndGet()
                            completed.incrementAndGet()
                            completedEstimatedBytes.addAndGet(estimatedBytes)
                            MapOfflinePrepRuntime.noteProgress()
                            return
                        }
                        val fileName = download.fileName
                        val existing = demDir.findFile(fileName)
                        val minimumCompleteBytes = download.expectedBytes?.let { maxOf(100_000L, it * 95L / 100L) } ?: 5_000_000L
                        if ((existing != null && existing.isFile && existing.length() >= minimumCompleteBytes) || hasCachedS1mPieces(download, demDir, context)) {
                            demHits.incrementAndGet()
                            demCompleted.incrementAndGet()
                            completed.incrementAndGet()
                            completedEstimatedBytes.addAndGet(estimatedBytes)
                            MapOfflinePrepRuntime.noteProgress()
                            MapCacheDebug.log("geotiff dem hit file=$fileName bytes=${existing?.length() ?: 0}")
                            return
                        }
                        var failureDetail = "unknown"
                        val ok = downloadAutomaticDem(download, context, geoTiffHttpClient, demElevationService,
                            onProgress = { transferred, expected ->
                                activeDemBytes[fileName] = weightedTransferredBytes(estimatedBytes, transferred, expected)
                                MapOfflinePrepRuntime.noteProgress()
                            },
                            onCall = { call, active ->
                                if (active) offlinePrepActiveCalls += call else offlinePrepActiveCalls -= call
                            },
                        )
                        if (!ok) failureDetail = "Download failed or combined map cache limit reached"
                        if (ok) {
                            demFetched.incrementAndGet()
                        } else {
                            demFailed.incrementAndGet()
                            totalFailed.incrementAndGet()
                            val n = demFailureLogCount.incrementAndGet()
                            if (n <= 12 || (n % 50) == 0) {
                                val msg = "GeoTIFF download failure#$n file=$fileName reason=$failureDetail"
                                CTError(MAP_PANE_TAG, "DownloadMap DEM $msg")
                                MapCacheDebug.warn(MapCacheDebug.TAG_DEM, msg)
                            }
                        }
                        demCompleted.incrementAndGet()
                        completed.incrementAndGet()
                        activeDemBytes.remove(fileName)
                        completedEstimatedBytes.addAndGet(estimatedBytes)
                        MapOfflinePrepRuntime.noteProgress()
                    }

                    if (!maximizeThroughput) {
                        // Per-source concurrency: OSM/Esri/contours stay serial; USGS/USFS may use a bound.
                        // Independent suppliers can still progress together. Pool sized for both + contours.
                        tileSources.map { source ->
                            launch {
                                val zoom = sourceZoomByName[source.name()] ?: return@launch
                                if (zoom.isEmpty()) return@launch
                                val orderedTileIndexes = orderedTileIndexesForOfflinePrep(
                                    bounds = bounds,
                                    minZoom = zoom.first,
                                    maxZoom = zoom.last,
                                    clipBoundary = clipBoundary,
                                    tabletLocation = tabletLocation,
                                    dronePathPoints = dronePathPoints
                                )
                                val concurrency = MapTileUsagePolicy.offlineFetchConcurrency(source.name())
                                if (concurrency <= 1) {
                                    for (tileIndex in orderedTileIndexes) {
                                        currentCoroutineContext().ensureActive()
                                        processTile(source, tileIndex)
                                    }
                                } else {
                                    val queue = Channel<Long>(capacity = concurrency * 4)
                                    coroutineScope {
                                        repeat(concurrency) {
                                            launch {
                                                for (tileIndex in queue) {
                                                    currentCoroutineContext().ensureActive()
                                                    processTile(source, tileIndex)
                                                }
                                            }
                                        }
                                        for (tileIndex in orderedTileIndexes) {
                                            currentCoroutineContext().ensureActive()
                                            queue.send(tileIndex)
                                        }
                                        queue.close()
                                    }
                                }
                            }
                        }.joinAll()

                        if (includeDem) {
                            if (archiveDemDir == null) {
                                withContext(Dispatchers.Main.immediate) {
                                    CaltopoClient.ShowToast("DEM tile download requires a configured archive directory.")
                                }
                            } else {
                                phase = "Downloading DEM tiles"
                                for (download in demDownloads) {
                                    currentCoroutineContext().ensureActive()
                                    processGeoTiffTile(download)
                                }
                                if (demFetched.get() > 0) demElevationService.refreshGeoTiffCatalog()
                            }
                        }
                    } else {
                        val maxWorkers = 16
                        val minWorkers = 2
                        val tileQueue = Channel<Pair<OnlineTileSourceBase, Long>>(capacity = maxWorkers * 4)
                        val demQueue = Channel<DemDownload>(capacity = maxWorkers * 3)
                        val tileWorkers = mutableListOf<Job>()
                        val demWorkers = mutableListOf<Job>()

                        val tileProducer = launch {
                            for (source in tileSources) {
                                val zoom = sourceZoomByName[source.name()] ?: continue
                                if (zoom.isEmpty()) continue
                                val orderedTileIndexes = orderedTileIndexesForOfflinePrep(
                                    bounds = bounds,
                                    minZoom = zoom.first,
                                    maxZoom = zoom.last,
                                    clipBoundary = clipBoundary,
                                    tabletLocation = tabletLocation,
                                    dronePathPoints = dronePathPoints
                                )
                                for (tileIndex in orderedTileIndexes) {
                                    currentCoroutineContext().ensureActive()
                                    tileQueue.send(source to tileIndex)
                                }
                            }
                            tileQueue.close()
                        }
                        val demProducer = if (includeDem && archiveDemDir != null) {
                            launch {
                                for (download in demDownloads) {
                                    currentCoroutineContext().ensureActive()
                                    demQueue.send(download)
                                }
                                demQueue.close()
                            }
                        } else {
                            if (includeDem && archiveDemDir == null) {
                                withContext(Dispatchers.Main.immediate) {
                                    CaltopoClient.ShowToast("DEM tile download requires a configured archive directory.")
                                }
                            }
                            demQueue.close()
                            null
                        }

                        fun addTileWorker() {
                            tileWorkers += launch {
                                for ((source, tileIndex) in tileQueue) {
                                    processTile(source, tileIndex)
                                }
                            }
                        }
                        fun addDemWorker() {
                            demWorkers += launch {
                                for (download in demQueue) {
                                    processGeoTiffTile(download)
                                }
                            }
                        }
                        fun removeTileWorker() {
                            val worker = tileWorkers.removeLastOrNull() ?: return
                            worker.cancel()
                        }
                        fun removeDemWorker() {
                            val worker = demWorkers.removeLastOrNull() ?: return
                            worker.cancel()
                        }

                        var initialTileWorkers = if (includeDem) 6 else 10
                        // Fine-resolution GeoTIFFs can be hundreds of MB; two concurrent downloads is plenty.
                        var initialDemWorkers = if (includeDem && archiveDemDir != null) 2 else 0
                        if (initialTileWorkers + initialDemWorkers > maxWorkers) {
                            initialTileWorkers = maxWorkers - initialDemWorkers
                        }
                        repeat(initialTileWorkers) { addTileWorker() }
                        repeat(initialDemWorkers) { addDemWorker() }

                        var priorRate = 0.0
                        var priorCompleted = 0
                        var ramping = true
                        val adaptiveManager = launch {
                            while (isActive) {
                                delay(8_000L)
                                val done = completed.get()
                                val delta = (done - priorCompleted).coerceAtLeast(0)
                                priorCompleted = done
                                val currentRate = delta / 8.0
                                val totalWorkers = tileWorkers.size + demWorkers.size
                                val demRemaining = (estimatedDemOps - demCompleted.get()).coerceAtLeast(0)
                                val tileRemaining = (estimatedTileOps - tileCompleted.get()).coerceAtLeast(0)

                                if (demRemaining <= 0) {
                                    while (demWorkers.isNotEmpty()) removeDemWorker()
                                    while (tileWorkers.size < maxWorkers) addTileWorker()
                                    phase = "Downloading map tiles"
                                    continue
                                }

                                phase = if (demRemaining > 0) "Downloading map + DEM" else "Downloading map tiles"
                                if (totalWorkers < minWorkers) {
                                    if (tileWorkers.isEmpty()) addTileWorker()
                                    else if (includeDem && demWorkers.isEmpty()) addDemWorker()
                                }

                                if (ramping && totalWorkers < maxWorkers) {
                                    if (priorRate > 0.0 && currentRate < priorRate * 1.03) {
                                        ramping = false
                                        if (demWorkers.size > 1) removeDemWorker() else if (tileWorkers.size > 1) removeTileWorker()
                                    } else {
                                        if (tileRemaining >= demRemaining) addTileWorker() else addDemWorker()
                                    }
                                } else if (!ramping && totalWorkers > minWorkers) {
                                    if (priorRate > 0.0 && currentRate < priorRate * 0.92) {
                                        if (demWorkers.size > 1) removeDemWorker() else if (tileWorkers.size > 1) removeTileWorker()
                                    }
                                }
                                priorRate = currentRate
                            }
                        }

                        tileProducer.join()
                        tileWorkers.toList().forEach { it.join() }
                        if (includeDem && demProducer != null) {
                            phase = "Downloading DEM tiles"
                            demProducer.join()
                            demWorkers.toList().forEach { it.join() }
                            if (demFetched.get() > 0) demElevationService.refreshGeoTiffCatalog()
                        }
                        adaptiveManager.cancel()
                    }
                    progressTicker.cancel()
                }

                if(aolPlan!=null) {
                    aolStage.set(OfflinePrepAolStage.Files)
                    pushProgress(force=true)
                    // AOL runs last; its failure must not hide completed map and terrain results.
                    try {
                        val report=org.ncssar.rid2caltopo.video.surface.SurfacePreparation.prepare(
                            context,aolPlan,geoTiffHttpClient,
                            onCall={ call, active -> if(active) offlinePrepActiveCalls.add(call) else offlinePrepActiveCalls.remove(call) },
                            onActivity=MapOfflinePrepRuntime::noteProgress,
                            onCounts={ files, tiles, kept ->
                                aolFilesDone.set(files);aolTilesDone.set(tiles);aolFilesKept.set(kept)
                                aolStage.set(if(files>=aolPlan.sources.size) OfflinePrepAolStage.Tiles else OfflinePrepAolStage.Files)
                                pushProgress(force=true)
                            },
                            progress={ message -> phase=message;pushProgress(force=true) }
                        )
                        if(report==org.ncssar.rid2caltopo.video.surface.SurfacePreparation.REUSED_REPORT) {
                            aolStage.set(OfflinePrepAolStage.Reused)
                        } else {
                            aolFilesDone.set(aolPlan.sources.size);aolTilesDone.set(aolPlan.tiles)
                            aolStage.set(OfflinePrepAolStage.Complete)
                        }
                        completed.addAndGet(aolPlan.tiles)
                        completedEstimatedBytes.addAndGet(aolPlan.advertisedBytes+aolPlan.tiles*8_000_000L)
                        withContext(Dispatchers.Main.immediate) { offlinePrepAolReport=report }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ensureActive()
                        val plain = OfflinePrepProgressText.describeFailure(e, "USGS")
                        aolFailure.set(plain)
                        aolStage.set(OfflinePrepAolStage.Failed)
                        CTError(MAP_PANE_TAG, "DownloadMap AOL preparation failed: ${e.javaClass.simpleName}: ${e.message}")
                        MapCacheDebug.log("download map aol failed err=${e.javaClass.simpleName}:${e.message}")
                        withContext(Dispatchers.Main.immediate) {
                            offlinePrepAolReport="AOL failed: $plain. Map and terrain results are kept. Retry before closing this window to reuse lidar files already downloaded."
                        }
                    }
                }
                val elapsedMs = System.currentTimeMillis() - startedAt
                val failTotal = totalFailed.get()
                val aolFailed = aolFailure.get() != null
                phase = when {
                    aolFailed -> OfflinePrepProgressText.FAILED_AOL_PHASE
                    failTotal > 0 -> "Complete with failures"
                    else -> "Complete"
                }
                pushProgress(force = true)
                val hit = hits.get()
                val fetch = fetched.get()
                val tileFail = tileFailed.get()
                val demFail = demFailed.get()
                withContext(Dispatchers.Main.immediate) {
                    offlinePrepInFlight = false
                    offlinePrepJob = null
                    offlinePrepCompletedSelectionKey = if(failTotal==0 && !aolFailed) selectionKey else null
                    discardAolWorkIfDialogClosed()
                    offlinePrepActiveCalls.clear()
                    offlinePrepCancelRequested = false
                    offlinePrepCoordinator.finish()
                    val doneMsg =
                        if (aolFailed) {
                            "Download map finished; AOL failed: ${aolFailure.get()}. hit=$hit fetched=$fetch tileFail=$tileFail demFail=$demFail totalFail=$failTotal in ${elapsedMs}ms"
                        } else if (failTotal > 0) {
                            "Download map finished with failures: hit=$hit fetched=$fetch tileFail=$tileFail demFail=$demFail totalFail=$failTotal in ${elapsedMs}ms"
                        } else {
                            "Download map done: hit=$hit fetched=$fetch tileFail=$tileFail demFail=$demFail totalFail=$failTotal in ${elapsedMs}ms"
                        }
                    CaltopoClient.ShowToast(doneMsg)
                    MapCacheDebug.log(doneMsg)
                    offlinePrepAutoCloseJob?.cancel()
                    // Also applies when the window was reopened during the run; a hidden window stays hidden.
                    if (OfflinePrepProgressText.shouldAutoClose(phase, failTotal, aolFailed, showOfflinePrepDialog)) {
                        offlinePrepAutoCloseJob = offlinePrepCoordinator.scope.launch {
                            delay(OfflinePrepProgressText.AUTO_CLOSE_DELAY_MSEC)
                            if (!offlinePrepInFlight && offlinePrepProgress.phase == "Complete") {
                                showOfflinePrepDialog = false
                            }
                            offlinePrepAutoCloseJob = null
                        }
                    } else {
                        offlinePrepAutoCloseJob = null
                    }
                }
            } catch (_: CancellationException) {
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    phase = "Cancelled"
                    offlinePrepInFlight = false
                    offlinePrepJob = null
                    offlinePrepActiveCalls.clear()
                    offlinePrepCancelRequested = false
                    offlinePrepCoordinator.finish()
                    offlinePrepAutoCloseJob?.cancel()
                    offlinePrepAutoCloseJob = null
                    offlinePrepProgress = offlinePrepProgress.copy(phase = "Cancelled")
                    // Cancel ends the session: delete raw lidar files now that nothing is running.
                    discardAolWorkIfDialogClosed(sessionEnded = true)
                    CaltopoClient.ShowToast("Download map cancelled.")
                }
                MapCacheDebug.log("download map cancelled at completed=${completed.get()}")
            } catch (e: Throwable) {
                // Errors (e.g. UnsatisfiedLinkError) must clear inFlight the same way Exceptions do.
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    phase = "Failed"
                    offlinePrepInFlight = false
                    offlinePrepJob = null
                    offlinePrepActiveCalls.clear()
                    offlinePrepCancelRequested = false
                    offlinePrepCoordinator.finish()
                    offlinePrepAutoCloseJob?.cancel()
                    offlinePrepAutoCloseJob = null
                    offlinePrepProgress = offlinePrepProgress.copy(
                        phase = "Failed: ${e.message ?: e.javaClass.simpleName}",
                        failure = OfflinePrepProgressText.describeFailure(e, "the download server"),
                    )
                    discardAolWorkIfDialogClosed()
                    CaltopoClient.ShowToast("Download map failed: ${e.javaClass.simpleName}")
                }
                MapCacheDebug.log("download map failed err=${e.javaClass.simpleName}:${e.message}")
            }
        }
    }

    fun startArtifactHydration(
        reason: String,
        replaceWhenSnapshotEmpty: Boolean = false,
        onComplete: (() -> Unit)? = null
    ) {
        if (mapFolderVisibility.loading || viewModel.mapFolderVisibility !== mapFolderVisibility) return
        artifactHydrationJob?.cancel()
        val runId = artifactHydrationRunId + 1
        artifactHydrationRunId = runId
        val replaceIfEmpty = artifactStoreById.isEmpty()
        val hydrationStartVersion = artifactRenderCache.featureVersion
        val hiddenFoldersSnapshot = hiddenFolderIds.toSet()
        val hiddenItemsSnapshot = hiddenItemIds.toSet()
        val folderVisibilityOverridesSnapshot = viewModel.folderVisibilityOverrides.toMap()
        val appContext = context.applicationContext
        mapBackgroundWorkStatus = MapPaneBackgroundWorkStatus("Reading map items")
        artifactHydrationJob = uiScope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    val snapshot = CaltopoMap.GetArtifactFeatureSnapshot()
                    val shouldReplace = snapshot.isNotEmpty() || replaceIfEmpty || replaceWhenSnapshotEmpty
                    if (!shouldReplace) {
                        return@withContext null
                    }
                    buildArtifactHydrationResult(
                        snapshot = snapshot,
                        hiddenFolderIds = hiddenFoldersSnapshot,
                        hiddenItemIds = hiddenItemsSnapshot,
                        folderVisibilityOverrides = folderVisibilityOverridesSnapshot,
                        pilotArchiveTrackColorForCallsign = { pilotKey ->
                            PilotDisplayPrefs.load(appContext, pilotKey).archiveTrackColor
                        }
                    ) { progress ->
                        uiScope.launch(Dispatchers.Main.immediate) {
                            if (artifactHydrationRunId == runId) {
                                mapBackgroundWorkStatus = MapPaneBackgroundWorkStatus(
                                    label = "Hydrating map items",
                                    completed = progress.completed,
                                    total = progress.total
                                )
                            }
                        }
                    }
                }
                if (artifactHydrationRunId != runId || viewModel.mapFolderVisibility !== mapFolderVisibility) return@launch
                if (result != null) {
                    val autoHiddenMovedMarkerIds = movedDroneFolderMarkerIds(
                        previousFeatures = artifactStoreById,
                        incomingFeatures = result.featuresById,
                        expectedDroneFolderId = CaltopoMap.GetFolderId()
                    )
                    if (autoHiddenMovedMarkerIds.isNotEmpty()) {
                        hiddenItemIds.addAll(autoHiddenMovedMarkerIds)
                        if (CTDebugEnabled(MAP_PANE_TAG)) CTDebug(
                            MAP_PANE_TAG,
                            "Auto-hid moved Drone Tracks marker(s) from full snapshot: $autoHiddenMovedMarkerIds"
                        )
                    }
                    val currentHiddenFolders = hiddenFolderIds.toSet()
                    val currentHiddenItems = hiddenItemIds.toSet()
                    val currentFolderVisibilityOverrides = viewModel.folderVisibilityOverrides.toMap()
                    val overlayHiddenFolderIds = resolveHiddenFolderIds(
                        localHiddenFolderIds = currentHiddenFolders,
                        defaultHiddenFolderIds = result.serverHiddenFolderIds,
                        operatorVisibilityOverrides = currentFolderVisibilityOverrides
                    )
                    val overlayHiddenItemIds = currentHiddenItems + autoHiddenMovedMarkerIds
                    val cacheChangedDuringHydration = artifactRenderCache.featureVersion != hydrationStartVersion
                    val visibilityChangedDuringHydration =
                        currentHiddenFolders != hiddenFoldersSnapshot ||
                            currentHiddenItems != hiddenItemsSnapshot ||
                            currentFolderVisibilityOverrides != folderVisibilityOverridesSnapshot
                    val mergedFeatures = artifactRenderCache.mergedHydrationFeatures(
                        hydratedFeatures = result.featuresById,
                        hydrationStartVersion = hydrationStartVersion
                    )
                    val mergedOverlayState = if (
                        cacheChangedDuringHydration ||
                        visibilityChangedDuringHydration ||
                        autoHiddenMovedMarkerIds.isNotEmpty()
                    ) {
                        withContext(Dispatchers.Default) {
                            buildArtifactOverlayState(
                                mergedFeatures.values.toList(),
                                overlayHiddenFolderIds,
                                overlayHiddenItemIds,
                                pilotArchiveTrackColorForCallsign = { pilotKey ->
                                    PilotDisplayPrefs.load(appContext, pilotKey).archiveTrackColor
                                }
                            )
                        }
                    } else {
                        result.overlayState
                    }
                    if (viewModel.mapFolderVisibility !== mapFolderVisibility) return@launch
                    artifactRenderCache.replace(mergedFeatures, mergedOverlayState)
                    result.folderDefaults.forEach { folderDefault ->
                        viewModel.applyCaltopoFolderDefault(
                            folderDefault.folderId,
                            folderDefault.initiallyVisible
                        )
                    }
                    artifactOverlayState = mergedOverlayState
                    if (MAP_PANE_VERBOSE_LOGS || mergedFeatures.isNotEmpty() || artifactOverlayState.totalFeatures > 0) {
                        if (CTDebugEnabled(MAP_PANE_TAG)) CTDebug(
                            MAP_PANE_TAG,
                            "Hydrated artifacts from snapshot ($reason): cached=${mergedFeatures.size}, " +
                                "renderable=${artifactOverlayState.totalFeatures} mergedDeltas=$cacheChangedDuringHydration"
                        )
                    }
                    if (mergedFeatures.values.any {
                            it.optJSONObject("properties")?.optString("class") == "Assignment"
                        }
                    ) {
                        CTInfo(
                            MAP_PANE_TAG,
                            "Assignment hydration ($reason): " + assignmentDiagnosticSummary(
                                features = mergedFeatures,
                                hiddenFolderIds = overlayHiddenFolderIds,
                                hiddenItemIds = overlayHiddenItemIds,
                            ),
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MapCacheDebug.log("artifact hydration failed reason=$reason err=${e.javaClass.simpleName}:${e.message}")
            } finally {
                if (artifactHydrationRunId == runId && mapBackgroundWorkStatus?.label?.contains("map items") == true) {
                    mapBackgroundWorkStatus = null
                }
                if (artifactHydrationRunId == runId) {
                    artifactHydrationJob = null
                    onComplete?.invoke()
                    artifactHydrationRunId = runId + 1
                }
            }
        }
    }

    fun startArtifactOverlayRebuild(reason: String) {
        if (mapFolderVisibility.loading || viewModel.mapFolderVisibility !== mapFolderVisibility) return
        artifactOverlayRebuildJob?.cancel()
        val runId = artifactOverlayRebuildRunId + 1
        artifactOverlayRebuildRunId = runId
        val featuresSnapshot = artifactStoreById.values.toList()
        val hiddenFoldersSnapshot = hiddenFolderIds.toSet()
        val hiddenItemsSnapshot = hiddenItemIds.toSet()
        val appContext = context.applicationContext
        mapBackgroundWorkStatus = MapPaneBackgroundWorkStatus("Updating map display")
        artifactOverlayRebuildJob = uiScope.launch {
            try {
                val computed = withContext(Dispatchers.Default) {
                    buildArtifactOverlayState(
                        featuresSnapshot,
                        hiddenFoldersSnapshot,
                        hiddenItemsSnapshot,
                        pilotArchiveTrackColorForCallsign = { pilotKey ->
                            PilotDisplayPrefs.load(appContext, pilotKey).archiveTrackColor
                        }
                    )
                }
                if (artifactOverlayRebuildRunId != runId || viewModel.mapFolderVisibility !== mapFolderVisibility) return@launch
                artifactRenderCache.updateOverlay(computed)
                artifactOverlayState = computed
                if (CaltopoClient.DebugLevel >= CaltopoClient.DebugLevelInfo) CTInfo(
                    MAP_PANE_TAG,
                    "Artifact overlay rebuilt reason=$reason total=${artifactOverlayState.totalFeatures} " +
                        "points=${artifactOverlayState.points.size} lines=${artifactOverlayState.lines.size} " +
                        "polygons=${artifactOverlayState.polygons.size} ignoredTrackLike=${artifactOverlayState.ignoredTrackLikeFeatures}"
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MapCacheDebug.log("artifact overlay rebuild failed reason=$reason err=${e.javaClass.simpleName}:${e.message}")
            } finally {
                if (artifactOverlayRebuildRunId == runId && mapBackgroundWorkStatus?.label == "Updating map display") {
                    mapBackgroundWorkStatus = null
                }
                if (artifactOverlayRebuildRunId == runId) {
                    artifactOverlayRebuildJob = null
                }
            }
        }
    }

    LaunchedEffect(mapName, mapFolderVisibility.session) {
        if (artifactRenderCache.resetIfMapChanged(mapFolderVisibility.mapKey ?: mapName)) {
            artifactOverlayState = cachedOverlayState()
        } else {
            val cached = cachedOverlayState()
            if (artifactOverlayState.totalFeatures == 0 && cached.totalFeatures > 0) {
                artifactOverlayState = cached
            }
        }
        val persistedViewport = viewModel.mapViewportState()?.takeIf {
            isUsableMapViewportState(it.latitude, it.longitude, it.zoom)
        }
        localTrackEpoch++
        preparedFlightLines = emptyMap()
        preparedRecentLines = emptyMap()
        localTrackPointsByMappedId.clear()
        currentFlightTrackPointsByMappedId.clear()
        localTrackMappedIdsByRemoteId.clear()
        localTrackLastSeededTimestampByMappedId.clear()
        localTrackLastSeededRevision.clear()
        trackOverlayRefreshToken++
        lastRenderStats = ""
        lastAlignmentStats = ""
        lastCacheStats = ""
        lastLocalDeviceMarkerStats = ""
        viewportRestoreTracker.reset()
        viewModel.altitudeCoordinator.onMapReconnect()
        renderLatencyKeyByDesignator.clear()
        complianceByDesignator.clear()
        initialViewportApplied = persistedViewport != null
        initialViewportArtifactCount = -1
        restoredViewportStartupCheckComplete = true
        restoredViewportStartupWaitLogged = false
        restoredViewportStartupCheckStartedAtMs = System.currentTimeMillis()
        localDeviceLocationMissingLogged = false
    }

    LaunchedEffect(mapName, mapFolderVisibility) {
        artifactHydrationJob?.cancel()
        artifactOverlayRebuildJob?.cancel()
        artifactHydrationRunId++
        artifactOverlayRebuildRunId++
        fullArtifactHydrationQueued = false
        startArtifactHydration("map visibility restored/updated mapName=$mapName")
    }

    LaunchedEffect(mapName, CaltopoClient.GetTrackerUrlPfx()) {
        val incidentId=CaltopoMap.GetMapId()
        while(isActive && incidentId.isNotBlank()) {
            val enabled=withContext(Dispatchers.IO) {
                runCatching { org.ncssar.rid2caltopo.mapping.MappingLayer.refreshShared(context,incidentId) }.getOrDefault(true)
            }
            if(incidentId==CaltopoMap.GetMapId())mappingRefreshRevision++
            if(!enabled)break
            delay(60_000)
        }
    }
    LaunchedEffect(Unit) {
        while (isActive) {
            delay(2_000L)
            localDeviceRefreshToken++
        }
    }
    LaunchedEffect(dronePoints) {
        while (isActive) {
            val nowWallMsec = System.currentTimeMillis()
            val nextStaleAtMsec = dronePoints
                .flatMap { point ->
                    point.receivedAtMsec?.let { receivedAtMsec ->
                        listOf(
                            receivedAtMsec + DISPLAYED_POSITION_STALE_AFTER_MSEC,
                            receivedAtMsec + DISPLAYED_POSITION_VERY_STALE_AFTER_MSEC,
                        )
                    }.orEmpty()
                }
                .filter { staleAtMsec -> staleAtMsec > nowWallMsec }
                .minOrNull()
                ?: break
            delay((nextStaleAtMsec - nowWallMsec).coerceAtLeast(1L))
            positionFreshnessRefreshToken++
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            artifactHydrationJob?.cancel()
            artifactOverlayRebuildJob?.cancel()
            currentMapView?.let(::persistFullMapViewport)
            currentMapView = null
            latestTileMapProvider.detach()
            latestTileFetchPriorityScheduler.close()
        }
    }

    fun pilotDisplayPreferenceFor(pilotKey: String?): PilotDisplayPreference {
        val normalized = normalizePilotCallsign(pilotKey) ?: return PilotDisplayPreference()
        return pilotDisplayPrefsByKey[normalized] ?: PilotDisplayPrefs.load(context, normalized).also {
            pilotDisplayPrefsByKey[normalized] = it
        }
    }

    fun updatePilotDisplayPreference(
        settings: PilotDisplaySettingsState,
        preference: PilotDisplayPreference
    ) {
        val normalized = normalizePilotCallsign(settings.pilotKey) ?: return
        val sanitized = preference.copy(
            activeTrackColor = sanitizeTrackColor(preference.activeTrackColor, DEFAULT_ACTIVE_TRACK_COLOR),
            archiveTrackColor = sanitizeTrackColor(preference.archiveTrackColor, DEFAULT_ARCHIVE_TRACK_COLOR)
        )
        if (PilotDisplayPrefs.save(context, normalized, sanitized)) {
            pilotDisplayPrefsByKey[normalized] = sanitized
            colorPickerTarget = colorPickerTarget?.takeIf { it.settings.pilotKey == normalized }
                ?.copy(settings = settings.copy(preference = sanitized))
            pilotDisplayRefreshToken++
            startArtifactOverlayRebuild("pilot-display-preference")
        }
    }

    fun resetPilotDisplayPreference(settings: PilotDisplaySettingsState) {
        val normalized = normalizePilotCallsign(settings.pilotKey) ?: return
        if (PilotDisplayPrefs.reset(context, normalized)) {
            val defaults = PilotDisplayPreference()
            pilotDisplayPrefsByKey[normalized] = defaults
            colorPickerTarget = null
            pilotDisplayRefreshToken++
            startArtifactOverlayRebuild("pilot-display-reset")
        }
    }

    MapPaneManagementDialogs(
        context = context,
        badTileDialogState = badTileDialogState,
        quarantineMatchingHash = quarantineMatchingHash,
        onQuarantineMatchingHashChange = { quarantineMatchingHash = it },
        onBadTileDialogStateChange = { badTileDialogState = it },
        onRemoveBadTile = { dlg, quarantine ->
            val source = tileMapProvider.tileSource
            tileCacheWriter.remove(source, dlg.tileIndex)
            if (quarantine) {
                BadTilePolicy.addBlockedHash(context, dlg.hash)
                CaltopoClient.ShowToast("Tile removed and hash quarantined.")
            } else {
                CaltopoClient.ShowToast("Tile removed from cache.")
            }
            badTileDialogState = null
        },
        showMapFoldersDialog = showMapFoldersDialog,
        onShowMapFoldersDialogChange = { showMapFoldersDialog = it },
        artifactStoreById = artifactStoreById,
        mapFoldersLoading = mapFolderVisibility.loading,
        mapFoldersLoadError = mapFolderVisibility.loadError,
        hiddenFolderIds = hiddenFolderIds,
        hiddenItemIds = hiddenItemIds,
        onFolderVisibilityChanged = { folderId, visible ->
            viewModel.setMapFolderVisibility(folderId, visible)
            startArtifactOverlayRebuild("folder-visibility")
        },
        onItemVisibilityChanged = { itemId, visible ->
            viewModel.setMapItemVisibility(itemId, visible)
            startArtifactOverlayRebuild("item-visibility")
        },
        onAllItemsToggled = { itemIds, visible ->
            viewModel.setMapItemsVisibility(itemIds, visible)
        },
        onMapAssignment = { itemId ->
            runCatching {
                val feature = requireNotNull(artifactStoreById[itemId]) { "Assignment is no longer available. Refresh the incident map." }
                val fix = CaltopoMap.GetMyLocation()?.takeIf { System.currentTimeMillis()-it.time in 0..30_000 && it.hasAccuracy() && it.accuracy<=100f }
                val launch = fix?.let { org.ncssar.rid2caltopo.mapping.MappingLaunchLocation(it.latitude,it.longitude,it.accuracy,it.time) }
                val mission = org.ncssar.rid2caltopo.mapping.MappingMission(JSONObject(feature.toString()),CaltopoMap.GetMapId(),launch,CaltopoMap.GetMapName())
                org.ncssar.rid2caltopo.mapping.MappingWorkspaceState.close()
                org.ncssar.rid2caltopo.mapping.MappingWorkspaceState.open(mission)
            }.onFailure { android.widget.Toast.makeText(context,it.message ?: "Unable to prepare mapping mission.",android.widget.Toast.LENGTH_LONG).show() }
        },
        onSurfaceBriefing = { itemId ->
            val feature = artifactStoreById[itemId]
            val points = feature?.let(::artifactGeoPoints).orEmpty().map { it.latitude to it.longitude }
            val geometryType = feature?.optJSONObject("geometry")?.optString("type")
            val request = ++surfaceBriefingRequest
            uiScope.launch {
                val result = withContext(Dispatchers.IO) {
                    if (geometryType !in listOf("Polygon", "LineString") || points.size < 2)
                        org.ncssar.rid2caltopo.video.surface.SurfaceBriefing("Select a single assignment polygon or route line. Multipart geometry needs separate preparation.", null)
                    else runCatching { org.ncssar.rid2caltopo.video.surface.SurfaceBriefings.analyze(context, points, geometryType == "Polygon") }
                        .getOrElse { org.ncssar.rid2caltopo.video.surface.SurfaceBriefing("Surface briefing unavailable: ${it.message}", null) }
                }
                if (surfaceBriefingRequest == request) surfaceBriefing = result
            }
        },
        onZoomToItem = { itemId ->
            pendingArtifactZoomFeatureId = itemId
            operatorAdjustedViewport = true
            viewModel.clearMapDroneFocus()
        },
        showBadTilesHowToDialog = showBadTilesHowToDialog,
        onShowBadTilesHowToDialogChange = { showBadTilesHowToDialog = it },

    )

    colorPickerTarget?.let { target ->
        PilotTrackColorPickerDialog(
            target = target,
            onDismiss = { colorPickerTarget = null },
            onColorSelected = { selectedColor ->
                val updatedPreference = when (target.slot) {
                    PilotDisplayColorSlot.Active -> target.settings.preference.copy(activeTrackColor = selectedColor)
                    PilotDisplayColorSlot.Archive -> target.settings.preference.copy(archiveTrackColor = selectedColor)
                    PilotDisplayColorSlot.Bearing -> target.settings.preference.copy(bearingColor = selectedColor)
                }
                updatePilotDisplayPreference(target.settings, updatedPreference)
                colorPickerTarget = null
            }
        )
    }

    var calibrationDesignator by remember { mutableStateOf<String?>(null) }
    calibrationDesignator?.let { target ->
        val altitude = viewModel.droneDisplayStateFor(target)
        AltitudeCalibrationDialog(altitude != null && !altitude.positionStale && viewModel.altitudeCoordinator.canCalibrateOverLaunch(target), {
            if (viewModel.altitudeCoordinator.manualCalibrateOverLaunch(target)) calibrationDesignator = null
            else CaltopoClient.ShowToast("Fresh aircraft position and altitude are required")
        }, { calibrationDesignator = null })
    }
    var unavailableInspection by remember { mutableStateOf<String?>(null) }
    val requestedInspection by viewModel.inspectionRemoteId.collectAsState()
    LaunchedEffect(requestedInspection, dronePoints) {
        if (isInsetMode) return@LaunchedEffect
        requestedInspection?.let { remoteId ->
            val point = dronePoints.firstOrNull { it.remoteId == remoteId }
            if (point != null) {
                operatorAdjustedViewport = viewportAdjustedAfterDroneSelection(followFocusedDroneEnabled, operatorAdjustedViewport)
                if (followFocusedDroneEnabled) {
                    lastInsetFollowDesignator = null
                    lastInsetFollowPoint = null
                    lastInsetFollowAtMs = 0L
                }
                viewModel.focusMapDrone(point.designator)
                openBubbleDesignator = point.designator
                viewModel.inspectionRemoteId.value = null
            } else {
                unavailableInspection = remoteId
                viewModel.inspectionRemoteId.value = null
            }
        }
    }
    unavailableInspection?.let { remoteId ->
        AlertDialog(onDismissRequest = { unavailableInspection = null; viewModel.clearActiveInspection() }, title = { Text("Drone Inspector") },
            text = { Column { Text(remoteId); Text("Position unavailable. A bearing line needs a valid position and direction of travel.") } },
            confirmButton = { TextButton(onClick = { unavailableInspection = null; viewModel.clearActiveInspection() }) { Text("Close") } })
    }
    openBubbleDesignator?.takeIf { colorPickerTarget == null }?.let { designator ->
        val point = dronePoints.firstOrNull { it.designator == designator }
        if (point != null) {
            val coordinateDisplayFormat = viewModel.coordinateDisplayFormat
            var coordinateMenuExpanded by remember(designator, coordinateDisplayFormat) { mutableStateOf(false) }
            var showAolDetails by remember(designator) { mutableStateOf(false) }
            // AGL, ATO — read from coordinator (same values shown in the map label).
            val bubbleDisplayState = viewModel.droneDisplayStateFor(point.designator)
            val aglFeet  = bubbleDisplayState?.aglFt
            val aglStale = bubbleDisplayState?.aglStale ?: false
            val atoFeet  = bubbleDisplayState?.atoFt
            val rangeFeet = distanceFeetFromTakeoff(point)
            val telemetry = point.droneSpec?.lastPositionTelemetry
            val headingDeg = point.headingDeg ?: bubbleDisplayState?.headingDeg ?: telemetry?.aircraftTrackDeg
            val detailLines = droneDetailLines(
                aol = bubbleDisplayState?.aol,
                positionStale = bubbleDisplayState?.positionStale == true,
                atoStatus = bubbleDisplayState?.atoStatus ?: org.ncssar.rid2caltopo.video.surface.MeasurementStatus.Unknown,
                aglStatus = bubbleDisplayState?.aglStatus ?: org.ncssar.rid2caltopo.video.surface.MeasurementStatus.Unknown,
                locationText = CoordinateFormatter.format(point.lat, point.lng, coordinateDisplayFormat),
                coordinateFormatLabel = coordinateDisplayFormat.label,
                atoFeet = atoFeet,
                aglFeet = aglFeet,
                aglStale = aglStale,
                rangeFeet = rangeFeet,
                headingDeg = headingDeg,
                speedKnots = point.speedKnots ?: telemetry?.aircraftGsKnots,
                climbFpm = telemetry?.aircraftAltitudeRateFpm
            )
            val pilotKey = normalizePilotCallsign(point.droneSpec?.owner?.takeIf { it.isNotBlank() } ?: point.remoteId)
            val pilotSettings = pilotKey?.let {
                PilotDisplaySettingsState(
                    pilotKey = it,
                    displayName = point.droneSpec?.owner?.trim()?.takeIf { owner -> owner.isNotBlank() } ?: it,
                    preference = pilotDisplayPreferenceFor(it)
                )
            }
            AlertDialog(
                onDismissRequest = { openBubbleDesignator = null; viewModel.clearActiveInspection() },
                title = { Text(point.droneSpec?.displayLabel ?: point.designator) },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        Text(
                            text = detailLines.first(),
                            modifier = Modifier.clickable { coordinateMenuExpanded = true }
                        )
                        DropdownMenu(
                            expanded = coordinateMenuExpanded,
                            onDismissRequest = { coordinateMenuExpanded = false }
                        ) {
                            CoordinateDisplayFormat.values().forEach { format ->
                                DropdownMenuItem(
                                    text = { Text(format.label) },
                                    onClick = {
                                        coordinateMenuExpanded = false
                                        viewModel.setCoordinateDisplayFormat(format)
                                    }
                                )
                            }
                        }
                        detailLines.drop(1).forEach { line ->
                            val negativeAol = line.startsWith("AOL · ") &&
                                bubbleDisplayState?.positionStale != true &&
                                bubbleDisplayState?.aol?.status == org.ncssar.rid2caltopo.video.surface.MeasurementStatus.Available &&
                                (bubbleDisplayState.aol.feet ?: 0.0) < 0
                            Text(androidx.compose.ui.text.buildAnnotatedString {
                                append(line)
                                if (line.contains("CAL")) addStyle(androidx.compose.ui.text.SpanStyle(color = androidx.compose.ui.graphics.Color(0xFFFF9800)), line.indexOf("CAL"), line.indexOf("CAL") + 3)
                                if (negativeAol) addStyle(
                                    androidx.compose.ui.text.SpanStyle(color = androidx.compose.ui.graphics.Color.Red),
                                    line.indexOf(": ") + 2, line.length
                                )
                            }, modifier = Modifier.clickable(enabled = line.contains("CAL")) { calibrationDesignator = point.designator })
                        }
                        Text("Only calibrate while hovering at an independently established ${Units.current.feet(50.0, 2)} directly above the launch point. This also supplies the AOL launch reference.",fontSize=12.sp)
                        TextButton(enabled=bubbleDisplayState != null && !bubbleDisplayState.positionStale,onClick={
                            calibrationDesignator = point.designator
                        }) { Text("Calibrate 50' ATO") }
                        TextButton(onClick = { showAolDetails = true }) { Text("AOL details") }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = followFocusedDroneEnabled,
                                onCheckedChange = { enabled ->
                                    if (enabled) {
                                        operatorAdjustedViewport = false
                                        lastInsetFollowDesignator = null
                                        lastInsetFollowPoint = null
                                        lastInsetFollowAtMs = 0L
                                    }
                                    viewModel.setFollowFocusedDroneEnabled(enabled)
                                }
                            )
                            Text("Follow focused drone")
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = viewModel.cameraFootprintEnabled(point.remoteId),
                                onCheckedChange = { viewModel.setCameraFootprintEnabled(point.remoteId, it) }
                            )
                            Text("Camera footprint")
                        }
                        viewModel.cameraFootprintSaveStatus(point.remoteId)?.let { status ->
                            Text(status, style = MaterialTheme.typography.bodySmall)
                        }
                        pilotSettings?.let { settings ->
                            Spacer(Modifier.height(12.dp))
                            PilotDisplaySettingsContent(
                                settings = settings,
                                onPreferenceChange = ::updatePilotDisplayPreference,
                                onPickColor = { slot ->
                                    colorPickerTarget = PilotColorPickerTarget(settings, slot)
                                },
                                onReset = {
                                    resetPilotDisplayPreference(settings)
                                }
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { openBubbleDesignator = null; viewModel.clearActiveInspection() }) { Text("Close") }
                },
                dismissButton = {}
            )
            if (showAolDetails) {
                AlertDialog(
                    onDismissRequest = { showAolDetails = false },
                    title = { Text("AOL details") },
                    text = {
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(
                                bubbleDisplayState?.aol?.details ?: "Surface package not prepared",
                                modifier = Modifier.verticalScroll(rememberScrollState())
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showAolDetails = false }) { Text("Close") }
                    }
                )
            }
        }
    }

    DisposableEffect(mapFolderVisibility) {
        val listener = CaltopoMap.ArtifactListener { feature, source, _ ->
            if (source == "full") {
                uiScope.launch(Dispatchers.Main.immediate) {
                    if (mapFolderVisibility.loading || viewModel.mapFolderVisibility !== mapFolderVisibility) return@launch
                    if (fullArtifactHydrationQueued) {
                        return@launch
                    }
                    fullArtifactHydrationQueued = true
                    startArtifactHydration("ingest-full", replaceWhenSnapshotEmpty = true) {
                        fullArtifactHydrationQueued = false
                    }
                }
                return@ArtifactListener
            }
            uiScope.launch(Dispatchers.Main.immediate) {
                if (mapFolderVisibility.loading || viewModel.mapFolderVisibility !== mapFolderVisibility) return@launch
                val featureId = feature.optString("id")
                if (featureId.isBlank()) {
                    return@launch
                }

                if (isArtifactDelete(feature)) {
                    artifactRenderCache.removeFeature(featureId)
                } else {
                    val previousFeature = artifactRenderCache.featuresById[featureId]
                    val autoHiddenMovedMarkerIds = movedDroneFolderMarkerIds(
                        previousFeatures = if (previousFeature == null) emptyMap() else mapOf(featureId to previousFeature),
                        incomingFeatures = mapOf(featureId to feature),
                        expectedDroneFolderId = CaltopoMap.GetFolderId()
                    )
                    if (autoHiddenMovedMarkerIds.isNotEmpty()) {
                        hiddenItemIds.addAll(autoHiddenMovedMarkerIds)
                        if (CTDebugEnabled(MAP_PANE_TAG)) CTDebug(
                            MAP_PANE_TAG,
                            "Auto-hid moved Drone Tracks marker(s) from artifact delta: $autoHiddenMovedMarkerIds"
                        )
                    }
                    artifactRenderCache.putFeature(featureId, feature)
                    // Auto-hide folders the server marks as not visible, on first encounter.
                    // Delegates to ViewModel so the choice persists across navigation.
                    val props = feature.optJSONObject("properties")
                    if (props?.optString("class") == "Folder") {
                        viewModel.applyCaltopoFolderDefault(featureId, props.optBoolean("visible", true))
                    } else {
                        applySyntheticArtifactFolderDefault(props, viewModel::applyCaltopoFolderDefault)
                    }
                }

                startArtifactOverlayRebuild("ingest-$source")
                if (CaltopoClient.DebugLevel >= CaltopoClient.DebugLevelInfo) CTInfo(
                    MAP_PANE_TAG,
                    "Artifact ingest source=$source ${artifactLogSummary(feature)} queued overlay rebuild"
                )
            }
        }

        val cachedFeatureCount = artifactRenderCache.featuresById.size
        val replayCachedArtifacts = mapPaneShouldReplayCachedArtifacts(
            presentationMode = presentationMode,
            cachedFeatureCount = cachedFeatureCount
        )
        CaltopoMap.AddArtifactListener(listener, replayCachedArtifacts)
        CaltopoMap.SetMapArtifactForegroundVisible(true)
        if (mapPaneShouldRequestArtifactRefreshOnMount(presentationMode, cachedFeatureCount)) {
            CaltopoMap.RequestMapRefreshNow()
        }
        onDispose {
            CaltopoMap.RemoveArtifactListener(listener)
            CaltopoMap.SetMapArtifactForegroundVisible(false)
        }
    }

    LaunchedEffect(Unit) {
        // Full recreate only when the flight set/epoch changes. Otherwise append points on Main
        // (osmdroid Polyline.addPoint) so we never tear down every track on each RID update.
        var lastPreparedEpoch = localTrackEpoch
        snapshotFlow { Triple(trackOverlayRefreshToken, positionFreshnessRefreshToken, localTrackEpoch) }
            .conflate().collect {
                val epoch = localTrackEpoch
                val flightSetChanged = epoch != lastPreparedEpoch
                val flightInputs = currentFlightTrackPointsByMappedId.mapValues { it.value.toList() }
                val recentInputs = localTrackPointsByMappedId.mapValues { it.value.toList() }
                val cutoff = System.currentTimeMillis() - CaltopoClient.GetNewTrackDelayInSeconds() * 1000L
                val density = context.resources.displayMetrics.density
                val recent = recentInputs.mapValues { (_, points) -> points.filter { it.receivedAtMsec > cutoff } }
                if (flightSetChanged || preparedFlightLines.isEmpty()) {
                    lastPreparedEpoch = epoch
                    val oldFlight = preparedFlightLines
                    val oldRecent = preparedRecentLines
                    val attachStartedNs = System.nanoTime()
                    val prepared = withContext(Dispatchers.Default) {
                        val create: (List<LocalTrackPoint>) -> Polyline = { points ->
                            WorkerPreparedPolyline(density).apply { setPoints(points.map { GeoPoint(it.lat, it.lng) }) }
                        }
                        prepareTrackRenders(flightInputs, oldFlight, create) to
                            prepareTrackRenders(recent, oldRecent, create)
                    }
                    if (epoch == localTrackEpoch) {
                        preparedFlightLines = prepared.first
                        preparedRecentLines = prepared.second
                        ClueTerrainDiagnostics.noteMapOverlayAttach(
                            (System.nanoTime() - attachStartedNs) / 1_000_000L,
                        )
                    }
                } else {
                    // Mutate attached polylines only on Main; never from Default.
                    withContext(Dispatchers.Main.immediate) {
                        if (epoch != localTrackEpoch) return@withContext
                        fun appendExisting(
                            inputs: Map<String, List<LocalTrackPoint>>,
                            previous: Map<String, PreparedTrackRender<Polyline>>,
                        ): Map<String, PreparedTrackRender<Polyline>> = buildMap {
                            for ((key, points) in inputs) {
                                if (points.size < 2) continue
                                val cached = previous[key]
                                when {
                                    cached == null -> {
                                        val line = WorkerPreparedPolyline(density).apply {
                                            setPoints(points.map { GeoPoint(it.lat, it.lng) })
                                        }
                                        put(key, PreparedTrackRender(points, line))
                                    }
                                    cached.points === points -> put(key, cached)
                                    cached.points.size < points.size &&
                                        cached.points.indices.all { idx -> cached.points[idx] == points[idx] } -> {
                                        for (i in cached.points.size until points.size) {
                                            cached.render.addPoint(GeoPoint(points[i].lat, points[i].lng))
                                        }
                                        put(key, PreparedTrackRender(points, cached.render))
                                    }
                                    else -> {
                                        val line = WorkerPreparedPolyline(density).apply {
                                            setPoints(points.map { GeoPoint(it.lat, it.lng) })
                                        }
                                        put(key, PreparedTrackRender(points, line))
                                    }
                                }
                            }
                        }
                        preparedFlightLines = appendExisting(flightInputs, preparedFlightLines)
                        preparedRecentLines = appendExisting(recent, preparedRecentLines)
                    }
                }
            }
    }

    suspend fun seedActiveLocalTrackSnapshots() {
        val epoch = localTrackEpoch
        // SnapshotStateList.toList is an immutable O(1) snapshot. The worker owns
        // all JSON parsing, copying, merging, sorting and new state-list creation.
        val requests = viewModel.droneStates.mapNotNull { (key, state) ->
            val label = state.source.trackLabel()
            val revision = WaypointTrack.GetTrackRenderRevision(label)
            if (revision != null && localTrackLastSeededRevision[key] === revision) return@mapNotNull null
            LocalTrackSeedRequest(key, label,
                localTrackPointsByMappedId[key]?.toList().orEmpty(),
                currentFlightTrackPointsByMappedId[key]?.toList().orEmpty(),
                localTrackLastSeededTimestampByMappedId[key], System.currentTimeMillis(), revision)
        }
        for (request in requests) {
            val prepared = withContext(Dispatchers.Default) {
                prepareLocalTrackSeed(request)?.let { seed ->
                    Triple(seed, seed.recent.toMutableStateList(), seed.flight.toMutableStateList())
                }
            } ?: continue
            if (epoch != localTrackEpoch || !localTrackSeedStillCurrent(request,
                    viewModel.droneStates[request.designator]?.source?.trackLabel(),
                    localTrackPointsByMappedId[request.designator]?.toList().orEmpty(),
                    currentFlightTrackPointsByMappedId[request.designator]?.toList().orEmpty())) continue
            localTrackPointsByMappedId[request.designator] = prepared.second
            currentFlightTrackPointsByMappedId[request.designator] = prepared.third
            localTrackLastSeededTimestampByMappedId[request.designator] = prepared.first.lastSeededTime
            request.sourceRevision?.let { localTrackLastSeededRevision[request.designator] = it }
            trackOverlayRefreshToken++
            if (CTDebugEnabled(ICON_LATENCY_TAG)) {
                LogThrottle.emit(
                    "rid.track_seed.${request.designator}",
                    "track_seed_prepared designator=${request.designator} points=${prepared.first.snapshotSize} worker=true",
                    minIntervalMs = 30_000L,
                    onChangeOnly = true,
                )?.let { CTDebug(ICON_LATENCY_TAG, it) }
            }
        }
    }

    LaunchedEffect(Unit) {
        snapshotFlow {
            localTrackEpoch to viewModel.droneStates.map { (key, state) ->
                listOf(key, state.source.trackLabel(), state.lastTimestamp,
                    state.lastLat.toString(), state.lastLng.toString()).joinToString(":")
            }.sorted()
        }.conflate().collect {
            seedActiveLocalTrackSnapshots()
        }
    }

    DisposableEffect(Unit) {
        val localTrackListener = CaltopoLiveTrack.LocalTrackListener { remoteId, mappedId, lat, lng, altitudeMeters, timestampMsec ->
            uiScope.launch(Dispatchers.Main.immediate) {
                if (!lat.isFinite() || !lng.isFinite()) return@launch
                if (lat == 0.0 && lng == 0.0) return@launch
                val nowWallMsec = System.currentTimeMillis()
                val key = localTrackDesignator(mappedId)
                localTrackMappedIdsByRemoteId.getOrPut(remoteId) { mutableSetOf() }.add(key)
                val list = localTrackPointsByMappedId.getOrPut(key) { mutableStateListOf() }
                val flightList = currentFlightTrackPointsByMappedId.getOrPut(key) { mutableStateListOf() }
                val point = LocalTrackPoint(
                    mappedId = key,
                    lat = lat,
                    lng = lng,
                    altitudeM = altitudeMeters,
                    timestampMsec = timestampMsec,
                    receivedAtMsec = nowWallMsec
                )
                list.add(point)
                flightList.add(point)
                trackOverlayRefreshToken++
                if (CTDebugEnabled(ICON_LATENCY_TAG)) {
                    LogThrottle.summarize("rid.track_ingest", 60_000L)?.let { count ->
                        CTDebug(ICON_LATENCY_TAG, "track_ingest count=$count designator=$key altM=${"%.1f".format(Locale.US, altitudeMeters)}")
                    }
                }
                if (list.size > LOCAL_TRACK_RECENT_POINT_LIMIT) {
                    list.removeAt(0)
                }
                if (flightList.size > LOCAL_TRACK_FLIGHT_POINT_LIMIT) {
                    flightList.removeAt(0)
                }
            }
        }
        val localTrackFinishedListener = CaltopoLiveTrack.LocalTrackFinishedListener { remoteId, mappedId, _ ->
            uiScope.launch(Dispatchers.Main.immediate) {
                localTrackEpoch++
                val mappedIds = localTrackMappedIdsByRemoteId.remove(remoteId).orEmpty() +
                    localTrackDesignator(mappedId)
                mappedIds.forEach { key ->
                    localTrackPointsByMappedId.remove(key)
                    currentFlightTrackPointsByMappedId.remove(key)
                    localTrackLastSeededTimestampByMappedId.remove(key)
                    localTrackLastSeededRevision.remove(key)
                }
                trackOverlayRefreshToken++
            }
        }
        // The coalesced worker backfills full history. A constant-size current
        // position keeps a newly mounted map useful until that result is ready.
        viewModel.droneStates.forEach { (key, state) ->
            // Fall back to the current drone state if no active local track snapshot exists yet.
            val seedLat = state.lastLat
            val seedLng = state.lastLng
            if (seedLat.isFinite() && seedLng.isFinite() && !(seedLat == 0.0 && seedLng == 0.0)
                    && state.source.mostRecentMsecTimestamp > 0) {
                val list = localTrackPointsByMappedId.getOrPut(key) { mutableStateListOf() }
                val flightList = currentFlightTrackPointsByMappedId.getOrPut(key) { mutableStateListOf() }
                if (list.isEmpty()) {
                    val point = LocalTrackPoint(
                        mappedId = key,
                        lat = seedLat,
                        lng = seedLng,
                        altitudeM = state.lastAlt,
                        timestampMsec = state.source.mostRecentMsecTimestamp,
                        receivedAtMsec = System.currentTimeMillis()
                    )
                    list.add(point)
                    if (flightList.isEmpty()) {
                        flightList.add(point)
                    }
                    trackOverlayRefreshToken++
                }
            }
        }
        CaltopoLiveTrack.AddLocalTrackListener(localTrackListener)
        CaltopoLiveTrack.AddLocalTrackFinishedListener(localTrackFinishedListener)
        onDispose {
            CaltopoLiveTrack.RemoveLocalTrackListener(localTrackListener)
            CaltopoLiveTrack.RemoveLocalTrackFinishedListener(localTrackFinishedListener)
        }
    }

    Box(
        modifier = modifier
            .background(Color(0xFF1E222A))
            .clipToBounds()
    ) {
        val operatorMapGestureHandler by rememberUpdatedState<(OperatorMapGesture) -> Unit> { gesture ->
            if (isInsetMode) return@rememberUpdatedState
            if (!shouldSuspendMapFollow(gesture)) return@rememberUpdatedState
            if (!operatorAdjustedViewport) {
                operatorAdjustedViewport = true
                CTDebug(MAP_PANE_TAG, "Map viewport operator-adjusted by ${gesture.name.lowercase()}")
            }
            val focus = latestFocusedPath
            if (shouldReleaseFocusedDroneForMapGesture(
                    presentationMode = presentationMode,
                    hasFocusedDrone = focus != null,
                    gesture = gesture
                )
            ) {
                viewModel.clearMapDroneFocus()
                CTInfo(MAP_PANE_TAG, "Map ${gesture.name.lowercase()} released focused drone $focus")
            }
        }
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds(),
            factory = {
                configureOsmdroid(context)
                MapView(context, tileMapProvider).apply {
                    currentMapView = this
                    footprintProjection.mapView = this
                    addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateMapScaleBar(this) }
                    setMultiTouchControls(!isInsetMode)
                    // This provider is rendered by a separate TilesOverlay, so MapView does not
                    // register its invalidation handler automatically as it does for the base
                    // provider. Redraw when an asynchronously downloaded contour tile arrives.
                    replaceTileCompletionCallback(
                        contourTileMapProvider.tileRequestCompleteHandlers,
                        tileRequestCompleteHandler
                    )
                    setUseDataConnection(true)
                    tileMapProvider.setUseDataConnection(true)
                    setMaxZoomLevel(MAP_DISPLAY_MAX_ZOOM)
                    val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
                    var touchDownX = 0f
                    var touchDownY = 0f
                    var panGestureStarted = false
                    var multiTouchGesture = false
                    val doubleTapDetector = GestureDetector(
                        context,
                        object : GestureDetector.SimpleOnGestureListener() {
                            override fun onDown(event: MotionEvent): Boolean = true

                            override fun onDoubleTap(event: MotionEvent): Boolean {
                                // A double tap that opens the Desk Pod screen does not zoom.
                                if (isInsetMode || !org.ncssar.rid2caltopo.btrx.BtrxManager.deskPodTalking()) {
                                    operatorMapGestureHandler(OperatorMapGesture.Zoom)
                                }
                                return false
                            }
                        }
                    )
                    setOnTouchListener { _, event ->
                        if (event == null) return@setOnTouchListener false
                        doubleTapDetector.onTouchEvent(event)
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                touchDownX = event.x
                                touchDownY = event.y
                                panGestureStarted = false
                                multiTouchGesture = false
                            }
                            MotionEvent.ACTION_POINTER_DOWN -> {
                                multiTouchGesture = true
                                operatorMapGestureHandler(OperatorMapGesture.Zoom)
                            }
                            MotionEvent.ACTION_MOVE -> {
                                if (!multiTouchGesture && !panGestureStarted &&
                                    hypot(event.x - touchDownX, event.y - touchDownY) >= touchSlop
                                ) {
                                    panGestureStarted = true
                                    operatorMapGestureHandler(OperatorMapGesture.Pan)
                                }
                            }
                            MotionEvent.ACTION_UP,
                            MotionEvent.ACTION_CANCEL -> panGestureStarted = false
                        }
                        false
                    }
                    val initialViewport = restoredViewport
                    if (initialViewport != null) {
                        controller.setCenter(GeoPoint(initialViewport.latitude, initialViewport.longitude))
                        controller.setZoom(
                            mapPaneInitialViewportZoom(
                                presentationMode = presentationMode,
                                restoredZoom = initialViewport.zoom,
                                maxZoom = tileMapProvider.tileSource.maximumZoomLevel.toDouble()
                            )
                        )
                    } else {
                        controller.setZoom(STARTUP_MY_LOCATION_MIN_ZOOM)
                    }
                    addMapListener(
                        object : MapListener {
                            override fun onScroll(event: ScrollEvent?): Boolean {
                                viewportSnapshot.bounds=this@apply.boundingBox
                                footprintProjection.bump()
                                if (!isInsetMode) {
                                    persistFullMapViewport(this@apply)
                                }
                                updateMapScaleBar(this@apply)
                                return false
                            }

                            override fun onZoom(event: ZoomEvent?): Boolean {
                                viewportSnapshot.bounds=this@apply.boundingBox
                                footprintProjection.bump()
                                if (!isInsetMode) {
                                    persistFullMapViewport(this@apply)
                                }
                                updateMapScaleBar(this@apply)
                                val eventZoom = event?.zoomLevel ?: zoomLevelDouble
                                val eventTileZoom = TileSystem.getInputTileZoomLevel(eventZoom)
                                if (visibleTileZoom != eventTileZoom) {
                                    val previousTileZoom = visibleTileZoom
                                    visibleTileZoom = eventTileZoom
                                    if (needsViewportTileProviderRestart(
                                            previousTileZoom = previousTileZoom,
                                            currentTileZoom = eventTileZoom,
                                            baseSourceChanged = false
                                        )
                                    ) {
                                        tileMapProvider = restartTileProviderForViewportIntent(
                                            mapView = this@apply,
                                            context = context,
                                            tileSource = latestBaseTileSource,
                                            tileWriter = tileCacheWriter,
                                            reason = "zoom-change",
                                            zoom = eventTileZoom
                                        )
                                    }
                                }
                                return false
                            }
                        }
                    )
                }
            },
            update = { mapView ->
                trackOverlayRefreshToken
                pilotDisplayRefreshToken
                localDeviceRefreshToken
                positionFreshnessRefreshToken
                val sharedMarkerInfoWindow = if (isInsetMode) {
                    null
                } else {
                    markerInfoWindow.getOrCreate(mapView) { LocalMarkerInfoWindow(mapView) }
                }
                val uiNowWallMsec = System.currentTimeMillis()
                viewportSnapshot.bounds = mapView.boundingBox
                updateMapScaleBar(mapView)
                val tileSource = baseTileSource
                val maxZoom = if (displayedMappingLayers.isNotEmpty()) 25.0 else MAP_DISPLAY_MAX_ZOOM
                if (mapView.maxZoomLevel != maxZoom) {
                    mapView.setMaxZoomLevel(maxZoom)
                }
                if (viewportRestoreTracker.needsRestore(mapView) && restoredViewport != null) {
                    val viewportWidth = mapView.width
                    val viewportHeight = mapView.height
                    if (viewportWidth > 0 && viewportHeight > 0) {
                        val bounds = restoredViewport.bounds
                        if (bounds?.isUsable == true) {
                            mapView.zoomToBoundingBox(
                                BoundingBox(bounds.north, bounds.east, bounds.south, bounds.west),
                                false,
                                0
                            )
                        } else {
                            mapView.controller.setCenter(
                                GeoPoint(restoredViewport.latitude, restoredViewport.longitude)
                            )
                            mapView.controller.setZoom(
                                if (isInsetMode) {
                                    mapPaneInsetViewportZoom(
                                        fullWidthPx = restoredViewport.widthPx,
                                        fullHeightPx = restoredViewport.heightPx,
                                        insetWidthPx = viewportWidth,
                                        insetHeightPx = viewportHeight,
                                        fullZoom = restoredViewport.zoom,
                                        maxZoom = baseTileSource.maximumZoomLevel.toDouble()
                                    )
                                } else {
                                    restoredViewport.zoom
                                }
                            )
                        }
                        viewportRestoreTracker.markRestored(mapView)
                        CTDebug(
                            MAP_PANE_TAG,
                            String.format(
                                Locale.US,
                                "Restored viewport bounds mode=%s measured=%dx%d zoom=%.2f bounds=%s",
                                presentationMode.name,
                                viewportWidth,
                                viewportHeight,
                                mapView.zoomLevelDouble,
                                bounds?.isUsable == true
                            )
                        )
                    }
                }
                val currentTileZoom = TileSystem.getInputTileZoomLevel(mapView.zoomLevelDouble)
                val baseSourceChanged = needsBaseTileProviderRestart(
                    currentSourceName = mapView.tileProvider.tileSource.name(),
                    desiredTileSource = tileSource
                )
                if (baseSourceChanged) {
                    tileMapProvider = restartTileProviderForViewportIntent(
                        mapView = mapView,
                        context = context,
                        tileSource = tileSource,
                        tileWriter = tileCacheWriter,
                        reason = "base-layer-change",
                        zoom = currentTileZoom
                    )
                    tileIoActiveUntilMs = uiNowWallMsec + TILE_IO_ACTIVE_GRACE_MS
                }
                if (visibleTileZoom != currentTileZoom) {
                    val previousTileZoom = visibleTileZoom
                    visibleTileZoom = currentTileZoom
                    if (needsViewportTileProviderRestart(
                            previousTileZoom = previousTileZoom,
                            currentTileZoom = currentTileZoom,
                            baseSourceChanged = baseSourceChanged
                        )
                    ) {
                        tileMapProvider = restartTileProviderForViewportIntent(
                            mapView = mapView,
                            context = context,
                            tileSource = tileSource,
                            tileWriter = tileCacheWriter,
                            reason = "viewport-update",
                            zoom = currentTileZoom
                        )
                    }
                }

                val center = mapView.mapCenter
                val viewportSignature = String.format(
                    Locale.US,
                    "%.5f|%.5f|%.3f|%d|%d|%s|contours=%s",
                    center.latitude,
                    center.longitude,
                    mapView.zoomLevelDouble,
                    mapView.width,
                    mapView.height,
                    tileSource.name(),
                    contourOverlayEnabled
                )
                if (lastViewportSignature != viewportSignature) {
                    lastViewportSignature = viewportSignature
                    tileIoActiveUntilMs = uiNowWallMsec + TILE_IO_ACTIVE_GRACE_MS
                }
                val suppressLiveMapNetwork = offlinePrepInFlight
                val tileNetworkActive = visibleTileNetworkActive(suppressLiveMapNetwork)
                if (mapView.useDataConnection() != tileNetworkActive) {
                    mapView.setUseDataConnection(tileNetworkActive)
                }
                if (tileMapProvider.useDataConnection() != tileNetworkActive) {
                    tileMapProvider.setUseDataConnection(tileNetworkActive)
                }
                tileMapProvider.setOfflineFirst(offlineFirstForVisibleTiles(tileNetworkActive))
                tileMapProvider.setCacheLookupEnabled(true)
                contourTileMapProvider.setUseDataConnection(tileNetworkActive)
                contourTileMapProvider.setOfflineFirst(offlineFirstForVisibleTiles(tileNetworkActive))
                contourTileMapProvider.setCacheLookupEnabled(true)

                val overlayIntervalMs = if (OperationalModalQuiet.isQuiet) {
                    OperationalModalQuiet.QUIET_OVERLAY_INTERVAL_MS
                } else {
                    OperationalModalQuiet.NORMAL_OVERLAY_INTERVAL_MS
                }
                val skipManagedOverlayRebuild = lastManagedOverlayRebuildAtMs[0] > 0L &&
                    uiNowWallMsec - lastManagedOverlayRebuildAtMs[0] < overlayIntervalMs
                if (!skipManagedOverlayRebuild) {
                lastManagedOverlayRebuildAtMs[0] = uiNowWallMsec
                val overlayRebuildStartedNs = System.nanoTime()
                if (managedOverlays.isNotEmpty()) {
                    mapView.overlays.removeAll(managedOverlays)
                    managedOverlays.clear()
                }

                val tapOverlay = MapEventsOverlay(
                    object : MapEventsReceiver {
                        override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                            btrxPanel = null
                            btrxInspect = null
                            btrxSourceActions = null
                            InfoWindow.closeAllInfoWindowsOn(mapView)
                            if (!isInsetMode) {
                                onSingleTapFocus?.invoke()
                            }
                            return false
                        }

                        override fun longPressHelper(p: GeoPoint?): Boolean {
                            val press = p ?: return false
                            val zoom = TileSystem.getInputTileZoomLevel(mapView.zoomLevelDouble)
                            val tx = lonToTileX(press.longitude, zoom)
                            val ty = latToTileY(press.latitude, zoom)
                            val tileIndex = MapTileIndex.getTileIndex(zoom, tx, ty)
                            val source = tileMapProvider.tileSource
                            val hash = tileCacheWriter.tileHash(source, tileIndex)
                            if (hash == null) {
                                CaltopoClient.ShowToast("Selected tile is not cached yet.")
                                return false
                            }
                            quarantineMatchingHash = true
                            badTileDialogState = BadTileDialogState(
                                tileIndex = tileIndex,
                                zoom = zoom,
                                x = tx,
                                y = ty,
                                hash = hash
                            )
                            return true
                        }
                    }
                )
                mapView.overlays.add(tapOverlay)
                managedOverlays.add(tapOverlay)
                // Double tap opens the Desk Pod screen while the Desk Pod is talking; otherwise
                // it falls through to osmdroid's zoom. Single taps are untouched.
                if (!isInsetMode) {
                    mapView.overlays.add(btrxDoubleTapOverlay)
                    managedOverlays.add(btrxDoubleTapOverlay)
                }

                if (contourOverlayEnabled) {
                    val contourOverlay = TilesOverlay(contourTileMapProvider, context).apply {
                        setLoadingDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
                        setUseDataConnection(tileNetworkActive)
                    }
                    mapView.overlays.add(contourOverlay)
                    managedOverlays.add(contourOverlay)
                }

                mappingLayerOverlays.forEach { (provider, overlay) ->
                    provider.setUseDataConnection(tileNetworkActive)
                    mapView.overlays.add(overlay)
                    managedOverlays.add(overlay)
                }
                mappingOverlayStore.applied(mappingLayerOverlays.map{it.first}.toSet())

                artifactOverlayState.polygons.forEach { polygonSpec ->
                    val polygonFill = Polygon(mapView).apply {
                        points = polygonSpec.points
                        title = ""
                        applyPolygonStyle(
                            polygon = this,
                            strokeColor = AndroidColor.TRANSPARENT,
                            fillColor = polygonSpec.fillColor,
                            strokeWidth = 0f
                        )
                        if (!isInsetMode) {
                            setOnClickListener { _, _, _ ->
                                selectedArtifact = ArtifactInspection(polygonSpec.title, polygonSpec.description)
                                true
                            }
                        } else {
                            setOnClickListener { _, _, _ -> false }
                        }
                    }
                    mapView.overlays.add(polygonFill)
                    managedOverlays.add(polygonFill)

                    val polygonBoundary = Polyline(mapView).apply {
                        setPoints(closedPolylinePoints(polygonSpec.points))
                        title = polygonSpec.title
                        applyPolylineStyle(this, polygonSpec.strokeColor, polygonSpec.strokeWidth * lineScale)
                        if (!isInsetMode) {
                            setOnClickListener { _, _, _ ->
                                selectedArtifact = ArtifactInspection(polygonSpec.title, polygonSpec.description)
                                true
                            }
                        }
                    }
                    mapView.overlays.add(polygonBoundary)
                    managedOverlays.add(polygonBoundary)
                }

                val notamOverlayState = if (btrxDrawNotams) {
                    NotamMapOverlayAdapter.build(notamUiState, CaltopoMap.GetMyLocation())
                } else {
                    NotamMapOverlayState()
                }
                val airspaceOverlays = AirspaceMapOverlayAdapter.build(airspaceUiState)
                val landRestrictionOverlays = LandRestrictionMapOverlayAdapter.build(
                    landRestrictionUiState,
                    CaltopoClient.GetLandRestrictionsShowOnMap()
                )
                airspaceOverlays.forEach { polygonSpec ->
                    val polygonFill = Polygon(mapView).apply {
                        points = polygonSpec.points
                        title = ""
                        applyPolygonStyle(
                            polygon = this,
                            strokeColor = AndroidColor.TRANSPARENT,
                            fillColor = polygonSpec.fillColor,
                            strokeWidth = 0f
                        )
                        setOnClickListener { _, _, _ -> false }
                    }
                    mapView.overlays.add(polygonFill)
                    managedOverlays.add(polygonFill)

                    val polygonBoundary = Polyline(mapView).apply {
                        setPoints(closedPolylinePoints(polygonSpec.points))
                        title = polygonSpec.title
                        applyPolylineStyle(this, polygonSpec.strokeColor, polygonSpec.strokeWidth * lineScale)
                    }
                    mapView.overlays.add(polygonBoundary)
                    managedOverlays.add(polygonBoundary)
                }
                landRestrictionOverlays.forEach { polygonSpec ->
                    val polygonFill = Polygon(mapView).apply {
                        points = polygonSpec.points
                        title = ""
                        applyPolygonStyle(
                            polygon = this,
                            strokeColor = AndroidColor.TRANSPARENT,
                            fillColor = polygonSpec.fillColor,
                            strokeWidth = 0f
                        )
                        setOnClickListener { _, _, _ -> false }
                    }
                    mapView.overlays.add(polygonFill)
                    managedOverlays.add(polygonFill)

                    val polygonBoundary = Polyline(mapView).apply {
                        setPoints(closedPolylinePoints(polygonSpec.points))
                        title = polygonSpec.title
                        applyPolylineStyle(this, polygonSpec.strokeColor, polygonSpec.strokeWidth * lineScale)
                    }
                    mapView.overlays.add(polygonBoundary)
                    managedOverlays.add(polygonBoundary)
                }
                notamOverlayState.polygons.forEach { polygonSpec ->
                    val polygonFill = Polygon(mapView).apply {
                        points = polygonSpec.points
                        title = ""
                        applyPolygonStyle(
                            polygon = this,
                            strokeColor = AndroidColor.TRANSPARENT,
                            fillColor = polygonSpec.fillColor,
                            strokeWidth = 0f
                        )
                        setOnClickListener { _, _, _ ->
                            val notice = polygonSpec.notice
                            if (!isInsetMode && notice != null) {
                                selectedNotamGroup = null
                                selectedNotam = notice
                                true
                            } else {
                                // The pilot-range ring has no notice; inset taps retain
                                // their existing navigation/focus behavior.
                                false
                            }
                        }
                    }
                    mapView.overlays.add(polygonFill)
                    managedOverlays.add(polygonFill)

                    val polygonBoundary = Polyline(mapView).apply {
                        setPoints(closedPolylinePoints(polygonSpec.points))
                        title = polygonSpec.title
                        applyPolylineStyle(this, polygonSpec.strokeColor, polygonSpec.strokeWidth * lineScale)
                        polygonSpec.notice?.let { notice ->
                            if (!isInsetMode) {
                                setOnClickListener { _, _, _ ->
                                    selectedNotam = notice
                                    true
                                }
                            }
                        }
                    }
                    mapView.overlays.add(polygonBoundary)
                    managedOverlays.add(polygonBoundary)
                }

                artifactOverlayState.lines.forEach { lineSpec ->
                    val line = Polyline(mapView).apply {
                        setPoints(lineSpec.points)
                        title = lineSpec.title
                        applyPolylineStyle(this, lineSpec.color, lineSpec.width * lineScale)
                        if (!isInsetMode) {
                            setOnClickListener { _, _, _ ->
                                selectedArtifact = ArtifactInspection(lineSpec.title, lineSpec.description)
                                true
                            }
                        }
                    }
                    mapView.overlays.add(line)
                    managedOverlays.add(line)
                }

                notamOverlayState.lines.forEach { lineSpec ->
                    val line = Polyline(mapView).apply {
                        setPoints(lineSpec.points)
                        title = lineSpec.title
                        applyPolylineStyle(this, lineSpec.color, lineSpec.width * lineScale)
                        if (!isInsetMode) {
                            setOnClickListener { _, _, _ ->
                                selectedNotam = lineSpec.notice
                                true
                            }
                        }
                    }
                    mapView.overlays.add(line)
                    managedOverlays.add(line)
                }

                val confirmedCurrentFlightMappedIds = confirmedCurrentFlightMappedIds(dronePoints)
                val fullFlightTrackMappedIds = fullFlightTrackMappedIds(
                    dronePoints = dronePoints,
                    eligibleMappedIds = confirmedCurrentFlightMappedIds,
                    mappedIdsByRemoteId = localTrackMappedIdsByRemoteId
                )
                val pilotPreferencesByMappedId = pilotDisplayPreferencesByMappedId(
                    dronePoints = dronePoints,
                    mappedIdsByRemoteId = localTrackMappedIdsByRemoteId,
                    preferenceForPilotKey = ::pilotDisplayPreferenceFor
                )
                preparedFlightLines.forEach { (mappedId, prepared) ->
                    if (mappedId !in fullFlightTrackMappedIds || mappedId !in currentFlightTrackPointsByMappedId) return@forEach
                    val points = prepared.points
                    val trackColor = trackColorInt(
                        pilotPreferencesByMappedId[mappedId]?.archiveTrackColor,
                        DEFAULT_ARCHIVE_TRACK_COLOR
                    )
                    val line = prepared.render.apply {
                        infoWindow = mapView.repository.defaultPolylineInfoWindow
                        title = "Flight track: $mappedId (${points.size})"
                        applyPolylineStyle(this, trackColor, 2.0f * lineScale)
                    }
                    mapView.overlays.add(line)
                    managedOverlays.add(line)
                }

                preparedRecentLines.forEach { (mappedId, prepared) ->
                    if (mappedId !in localTrackPointsByMappedId) return@forEach
                    val points = prepared.points
                    val trackColor = trackColorInt(
                        pilotPreferencesByMappedId[mappedId]?.activeTrackColor,
                        DEFAULT_ACTIVE_TRACK_COLOR
                    )
                    val line = prepared.render.apply {
                        infoWindow = mapView.repository.defaultPolylineInfoWindow
                        title = "Local track: $mappedId (${points.size})"
                        applyPolylineStyle(this, trackColor, 4.0f * lineScale)
                    }
                    mapView.overlays.add(line)
                    managedOverlays.add(line)
                }

                // BTRX bearing layer: above the assignment polygons/lines and the tap overlay,
                // below every Marker (drone, waypoint, clue), so markers win single taps.
                if (btrxBearingOn) {
                    btrxOverlay.tapsEnabled = !isInsetMode
                    mapView.overlays.add(btrxOverlay)
                    managedOverlays.add(btrxOverlay)
                }
                org.ncssar.rid2caltopo.coverage.MapCoverageOverlayInstaller.sync(
                    mapView,
                    if (btrxBearingOn) btrxOverlay else null,
                )

                viewModel.localMapMarkers.forEach { point ->
                    val markerTitle = when (point.uploadState) {
                        "pending", "uploading" -> "Local: ${point.title} (${point.uploadState})"
                        "failed" -> "Local: ${point.title} (failed)"
                        else -> "Local: ${point.title}"
                    }
                    val markerSnippet = localClueDetailText(point)
                    val snapshot = viewModel.clueSnapshotForId(point.id) ?: viewModel.clueSnapshotForTitle(point.title)
                    val marker = Marker(mapView).apply {
                        position = GeoPoint(point.lat, point.lng)
                        icon = markerIconForArtifactSymbol(
                            resources = context.resources,
                            symbol = "clue",
                            colorHex = "#F9A825",
                            cache = symbolMarkerCache,
                            scale = markerScale
                        )
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                        title = markerTitle
                        snippet = markerSnippet
                        if (!isInsetMode && sharedMarkerInfoWindow != null) {
                            infoWindow = sharedMarkerInfoWindow
                            setOnMarkerClickListener { tappedMarker, _ ->
                                when (markerInfoWindowTapAction(sharedMarkerInfoWindow.isOpenFor(tappedMarker))) {
                                    MarkerInfoWindowTapAction.Close -> tappedMarker.closeInfoWindow()
                                    MarkerInfoWindowTapAction.Show -> {
                                        sharedMarkerInfoWindow.close()
                                        sharedMarkerInfoWindow.bind(
                                            LocalMarkerInfoContent(
                                                titleText = markerTitle,
                                                descriptionText = markerSnippet,
                                                thumbnail = snapshot?.thumbnail,
                                                onOpenSnapshot = snapshot?.takeIf {
                                                    it.fullImage != null || it.fullImagePath != null
                                                }?.let {
                                                    {
                                                        openClueSnapshotInExternalViewer(
                                                            context,
                                                            uiScope,
                                                            it.title,
                                                            it.fullImage,
                                                            it.fullImagePath,
                                                        )
                                                    }
                                                },
                                                onShare = snapshot?.takeIf { it.fullImage != null || it.fullImagePath != null }?.let { captured ->
                                                    { shareClueSnapshot(context, uiScope, markerTitle,
                                                        viewModel.clueShareText(point.id) ?: "$markerTitle\n\n$markerSnippet",
                                                        captured.fullImage, viewModel.clueShareImagePath(point.id) ?: captured.fullImagePath) }
                                                },
                                                markerId = point.id,
                                                onDelete = { markerId ->
                                                    viewModel.deleteLocalMapMarker(markerId) { mapView.invalidate() }
                                                },
                                            )
                                        )
                                        tappedMarker.showInfoWindow()
                                    }
                                }
                                true
                            }
                        }
                    }
                    consumeInsetMarkerTaps(marker, isInsetMode)
                    mapView.overlays.add(marker)
                    managedOverlays.add(marker)
                }

                artifactOverlayState.points.forEach { point ->
                    val remoteCacheKey = iconCacheService.cacheKey(point.markerSymbol, point.markerColor)
                    val remoteIcon = caltopoMarkerCache[remoteCacheKey]
                    if (remoteIcon == null && !caltopoMarkerPending.contains(remoteCacheKey)) {
                        caltopoMarkerPending.add(remoteCacheKey)
                        uiScope.launch(Dispatchers.IO) {
                            val loaded = iconCacheService.loadBestAvailableDrawable(
                                resources = context.resources,
                                markerSymbol = point.markerSymbol,
                                markerColor = point.markerColor
                            )
                            withContext(Dispatchers.Main.immediate) {
                                if (loaded != null) {
                                    caltopoMarkerCache[remoteCacheKey] = loaded
                                }
                                caltopoMarkerPending.remove(remoteCacheKey)
                            }
                        }
                    }
                    val marker = Marker(mapView).apply {
                        position = GeoPoint(point.lat, point.lng)
                        icon = remoteIcon?.let { icon ->
                            cachedScaledRemoteMarkerDrawable(
                                resources = context.resources,
                                source = icon,
                                cache = scaledRemoteMarkerCache,
                                cacheKey = remoteCacheKey,
                                scale = markerScale
                            )
                        }
                            ?: markerIconForArtifactSymbol(
                                resources = context.resources,
                                symbol = point.markerSymbol,
                                colorHex = point.markerColor,
                                cache = symbolMarkerCache,
                                scale = markerScale
                            )
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                        title = point.title
                        snippet = point.description
                    }
                    if (!isInsetMode && sharedMarkerInfoWindow != null) {
                        val localCopy = localMapMarkerForArtifact(
                            markers = viewModel.localMapMarkers,
                            artifactTitle = point.title,
                            artifactLat = point.lat,
                            artifactLng = point.lng,
                        )
                        val snapshot = localCopy?.let { viewModel.clueSnapshotForId(it.id) }
                            ?: viewModel.clueSnapshotForTitle(point.title)
                        val viewableSnapshot = snapshot?.takeIf {
                            it.fullImage != null || it.fullImagePath != null
                        }
                        marker.infoWindow = sharedMarkerInfoWindow
                        marker.setOnMarkerClickListener { tappedMarker, _ ->
                            when (markerInfoWindowTapAction(sharedMarkerInfoWindow.isOpenFor(tappedMarker))) {
                                MarkerInfoWindowTapAction.Close -> tappedMarker.closeInfoWindow()
                                MarkerInfoWindowTapAction.Show -> {
                                    sharedMarkerInfoWindow.close()
                                    sharedMarkerInfoWindow.bind(
                                        LocalMarkerInfoContent(
                                            titleText = point.title,
                                            descriptionText = point.description,
                                            thumbnail = snapshot?.thumbnail,
                                            onOpenSnapshot = viewableSnapshot?.let { captured ->
                                                {
                                                    openClueSnapshotInExternalViewer(
                                                        context,
                                                        uiScope,
                                                        captured.title,
                                                        captured.fullImage,
                                                        captured.fullImagePath,
                                                    )
                                                }
                                            },
                                            onShare = viewableSnapshot?.let { captured ->
                                                { shareClueSnapshot(context, uiScope, point.title,
                                                    localCopy?.id?.let(viewModel::clueShareText) ?: "${point.title}\nLocation: ${CoordinateFormatter.format(point.lat, point.lng, viewModel.coordinateDisplayFormat)}\n\n${point.description}",
                                                    captured.fullImage, localCopy?.id?.let(viewModel::clueShareImagePath) ?: captured.fullImagePath) }
                                            },
                                            markerId = localCopy?.id,
                                            onDelete = localCopy?.let {
                                                { markerId ->
                                                    viewModel.deleteLocalMapMarker(markerId) { mapView.invalidate() }
                                                }
                                            },
                                        )
                                    )
                                    tappedMarker.showInfoWindow()
                                }
                            }
                            true
                        }
                    }
                    consumeInsetMarkerTaps(marker, isInsetMode)
                    if (!isKnownArtifactSymbol(point.markerSymbol) && unknownSymbolsSeen.add(point.markerSymbol)) {
                        if (CTDebugEnabled(MAP_PANE_TAG))  CTDebug(MAP_PANE_TAG, "Unknown marker-symbol encountered: '${point.markerSymbol}'")
                    }
                    mapView.overlays.add(marker)
                    managedOverlays.add(marker)
                }

                notamOverlayState.points.forEach { point ->
                    val marker = Marker(mapView).apply {
                        position = point.point
                        icon = scaleDrawableBitmap(
                            resources = context.resources,
                            drawable = buildNotamMarkerIcon(context, point.color),
                            scale = markerScale
                        )
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                        title = point.title
                        if (!isInsetMode) {
                            setOnMarkerClickListener { _, _ ->
                                if (point.notices.size == 1) {
                                    selectedNotamGroup = null
                                    selectedNotam = point.notices.first()
                                } else {
                                    selectedNotam = null
                                    selectedNotamGroup = point.notices
                                }
                                true
                            }
                        }
                    }
                    consumeInsetMarkerTaps(marker, isInsetMode)
                    mapView.overlays.add(marker)
                    managedOverlays.add(marker)
                }

                val myLocation = CaltopoMap.GetMyLocation()
                if (myLocation != null && myLocation.latitude.isFinite() && myLocation.longitude.isFinite()) {
                    CaltopoMap.EnsureStandaloneTrackerCoordinationStarted()
                    val localDeviceColor = localDeviceMarkerColor()
                    val localCacheKey = iconCacheService.cacheKey(LOCAL_DEVICE_SYMBOL, localDeviceColor)
                    val localRemoteIcon = caltopoMarkerCache[localCacheKey]
                    if (localRemoteIcon == null && !caltopoMarkerPending.contains(localCacheKey)) {
                        caltopoMarkerPending.add(localCacheKey)
                        uiScope.launch(Dispatchers.IO) {
                            val loaded = iconCacheService.loadBestAvailableDrawable(
                                resources = context.resources,
                                markerSymbol = LOCAL_DEVICE_SYMBOL,
                                markerColor = localDeviceColor
                            )
                            withContext(Dispatchers.Main.immediate) {
                                if (loaded != null) {
                                    caltopoMarkerCache[localCacheKey] = loaded
                                }
                                caltopoMarkerPending.remove(localCacheKey)
                            }
                        }
                    }
                    val localMarker = Marker(mapView).apply {
                        position = GeoPoint(myLocation.latitude, myLocation.longitude)
                        val baseIcon = localRemoteIcon?.let { icon ->
                            cachedScaledRemoteMarkerDrawable(
                                resources = context.resources,
                                source = icon,
                                cache = scaledRemoteMarkerCache,
                                cacheKey = localCacheKey,
                                scale = markerScale
                            )
                        }
                            ?: markerIconForArtifactSymbol(
                                resources = context.resources,
                                symbol = LOCAL_DEVICE_SYMBOL,
                                colorHex = localDeviceColor,
                                cache = symbolMarkerCache,
                                scale = markerScale
                            )
                        icon = cachedWhiteOutlinedMarkerDrawable(
                            resources = context.resources,
                            source = baseIcon,
                            cache = localDeviceOutlinedMarkerCache,
                            cacheKey = "$localCacheKey|$markerScale"
                        )
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                        val localDeviceName = R2CActivity.MyDeviceName
                        title = if (localDeviceName.isBlank() || localDeviceName == "<unknown>") {
                            "RID2Caltopo Device"
                        } else {
                            localDeviceName
                        }
                        val statusLines = localDeviceStatusLines()
                        snippet = statusLines.firstOrNull().orEmpty()
                        setSubDescription(statusLines.drop(1).joinToString("<br/>"))
                    }
                    consumeInsetMarkerTaps(localMarker, isInsetMode)
                    mapView.overlays.add(localMarker)
                    managedOverlays.add(localMarker)
                    if (!isInsetMode && !operatorAdjustedViewport && focusedPath == null &&
                        !viewModel.mapInitialLocationApplied &&
                        mapView.width > 0 && mapView.height > 0
                    ) {
                        viewModel.mapInitialLocationApplied = true
                        mapView.controller.setCenter(GeoPoint(myLocation.latitude, myLocation.longitude))
                        mapView.controller.setZoom(STARTUP_MY_LOCATION_MIN_ZOOM)
                        if (!isInsetMode) {
                            persistFullMapViewport(mapView)
                        }
                        initialViewportApplied = true
                        restoredViewportStartupCheckComplete = true
                        CTDebug(
                            MAP_PANE_TAG,
                            String.format(
                                Locale.US,
                                "Local device viewport rescue: zoom=%.2f",
                                mapView.zoomLevelDouble
                            )
                        )
                    }
                    // Coarse presence only — never log precise coordinates.
                    // Bucket age so onChangeOnly is not defeated by per-frame ageMs churn
                    // (that path previously flooded SAF session-log flushes via binder).
                    val ageBucketSec = (locationAgeMs(myLocation, uiNowWallMsec) / 5_000L)
                    val localDeviceMarkerStats = String.format(
                        Locale.US,
                        "present=true zoom=%.1f contains=%s ageBucket=%d",
                        mapView.zoomLevelDouble,
                        mapView.boundingBox.containsLocation(myLocation),
                        ageBucketSec
                    )
                    if (localDeviceMarkerStats != lastLocalDeviceMarkerStats) {
                        lastLocalDeviceMarkerStats = localDeviceMarkerStats
                        localDeviceLocationMissingLogged = false
                    }
                    if (CTDebugEnabled(MAP_PANE_TAG)) {
                        LogThrottle.summarize("mappane.localDeviceMarker", 60_000L)?.let { count ->
                            CTDebug(MAP_PANE_TAG, "Local device marker count=$count $localDeviceMarkerStats")
                        }
                    }
                } else if (!localDeviceLocationMissingLogged) {
                    localDeviceLocationMissingLogged = true
                    CTDebug(MAP_PANE_TAG, "Local device marker skipped: CaltopoMap.GetMyLocation() unavailable.")
                }

                val iconLimitAglM = AGL_LIMIT_FT * FT_TO_METERS
                val nearIconAglM = (AGL_LIMIT_FT - AGL_ICON_NEAR_DELTA_FT) * FT_TO_METERS
                val droneLabelSpecs = mutableListOf<DroneLabelDrawSpec>()
                val cameraFovSpecs = mutableListOf<CameraFovDrawSpec>()
                dronePoints.forEach { point ->
                    val positionStale = isDisplayedPositionStale(
                        nowWallMsec = uiNowWallMsec,
                        receivedAtMsec = point.receivedAtMsec,
                    )
                    val positionIconAlpha = displayedPositionIconAlpha(
                        nowWallMsec = uiNowWallMsec,
                        receivedAtMsec = point.receivedAtMsec,
                    )
                    val pointLatencyKey =
                        "${point.timestampMsec}|${"%.1f".format(Locale.US, point.altitudeM)}|${point.headingDeg?.let { "%.1f".format(Locale.US, it) } ?: "n/a"}|${point.cameraAzimuthDeg?.let { "%.1f".format(Locale.US, it) } ?: "n/a"}|${point.horizontalCameraFovDeg?.let { "%.1f".format(Locale.US, it) } ?: "n/a"}"
                    if (renderLatencyKeyByDesignator[point.designator] != pointLatencyKey) {
                        val renderWallMsec = System.currentTimeMillis()
                        val ingestToRenderMs = point.receivedAtMsec?.let { renderWallMsec - it }
                        if (CTDebugEnabled(ICON_LATENCY_TAG)) {
                            LogThrottle.summarize("rid.icon_render", 60_000L)?.let { count ->
                                CTDebug(
                                    ICON_LATENCY_TAG,
                                    "icon_render count=$count designator=${point.designator} " +
                                        "trackToRenderMs=${ingestToRenderMs?.toString() ?: "n/a"}",
                                )
                            }
                        }
                        renderLatencyKeyByDesignator[point.designator] = pointLatencyKey
                    }
                    val renderLat = point.lat
                    val renderLng = point.lng
                    val cameraFov = cameraFovBoundaryBearings(
                        point.cameraAzimuthDeg,
                        point.horizontalCameraFovDeg
                    )
                    if (cameraFov != null) {
                        cameraFovSpecs.add(
                            CameraFovDrawSpec(
                                position = GeoPoint(renderLat, renderLng),
                                leftBearingDeg = cameraFov.leftBearingDeg,
                                rightBearingDeg = cameraFov.rightBearingDeg,
                                scale = markerScale
                            )
                        )
                    }
                    // AGL, ATO, heading — all computed by DroneAltitudeCoordinator.
                    val displayState = viewModel.droneDisplayStateFor(point.designator)
                    val headingDeg  = point.headingDeg ?: displayState?.headingDeg
                    val labelAglFeet = displayState?.aglFt
                    val labelAglStale = displayState?.aglStale ?: false
                    val labelAtoFeet = displayState?.atoFt
                    val labelRangeFeet = distanceFeetFromTakeoff(point, renderLat, renderLng)
                    val pilotKey = normalizePilotCallsign(point.droneSpec?.owner?.takeIf { it.isNotBlank() } ?: point.remoteId)
                    val pilotPreference = pilotDisplayPreferenceFor(pilotKey)
                    // Always compute the short marker arrow from recent visible movement.
                    // The optional long bearing line uses this exact same value.
                    val travelBearingDeg = travelBearingDegrees(
                        localTrackPointsByMappedId[localTrackDesignator(point.designator)].orEmpty()
                    )
                    if (pilotPreference.bearingEnabled) {
                        val markerGeoPoint = GeoPoint(renderLat, renderLng)
                        val startPoint = Point()
                        mapView.projection.toPixels(markerGeoPoint, startPoint)
                        if (startPoint.x in 0..mapView.width && startPoint.y in 0..mapView.height) {
                            val bearingLine = bearingLineToViewportEdge(
                                startX = startPoint.x.toDouble(),
                                startY = startPoint.y.toDouble(),
                                headingDeg = travelBearingDeg,
                                viewportWidth = mapView.width,
                                viewportHeight = mapView.height
                            )
                            val endPoint = bearingLine?.let {
                                mapView.projection.fromPixels(
                                    it.endX.roundToInt(),
                                    it.endY.roundToInt()
                                )
                            }
                            if (endPoint != null &&
                                endPoint.latitude.isFinite() &&
                                endPoint.longitude.isFinite()
                            ) {
                                val bearingOverlay = Polyline(mapView).apply {
                                    setPoints(
                                        listOf(
                                            markerGeoPoint,
                                            GeoPoint(endPoint.latitude, endPoint.longitude)
                                        )
                                    )
                                    title = "Bearing: ${point.designator}"
                                    applyPolylineStyle(
                                        this,
                                        trackColorInt(pilotPreference.resolvedBearingColor, DEFAULT_ACTIVE_TRACK_COLOR),
                                        2.0f * lineScale
                                    )
                                }
                                mapView.overlays.add(bearingOverlay)
                                managedOverlays.add(bearingOverlay)
                            }
                        }
                    }
                    val marker = Marker(mapView).apply {
                        position = GeoPoint(renderLat, renderLng)
                        val effectiveAglM = labelAglFeet?.let { it / METERS_TO_FEET }
                            ?: Double.NEGATIVE_INFINITY
                        val matchingPairs = workspaceProximityPairs.filter { it.firstMappedId == point.designator || it.secondMappedId == point.designator }
                        val markerTint = when {
                            matchingPairs.any { it.alerting } -> AndroidColor.RED
                            matchingPairs.any { org.ncssar.rid2caltopo.ui.workspaceSeparationCaution(it.horizontalSeparationFt, it.verticalSeparationFt.takeIf { _ -> it.verticalSeparationKnown }, CaltopoClient.GetProximityAlertSpacingFeet().toDouble()) } -> AndroidColor.parseColor("#FF9800")
                            effectiveAglM >= iconLimitAglM -> AndroidColor.parseColor("#D32F2F")
                            effectiveAglM >= nearIconAglM -> AndroidColor.parseColor("#FF9800")
                            point.droneSpec?.mappedId == point.remoteId -> AndroidColor.GRAY
                            else -> null
                        }
                        icon = buildDroneMarkerDrawable(
                            resources = context.resources,
                            baseIcon = droneMarkerIcon,
                            tint = markerTint,
                            headingDeg = travelBearingDeg,
                            scale = markerScale,
                            positionIconAlpha = positionIconAlpha,
                            focused = sameMapDrone(focusedPath, point.designator),
                        )
                        setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                        if (!isInsetMode) {
                            setOnMarkerClickListener { _, _ ->
                                operatorAdjustedViewport = viewportAdjustedAfterDroneSelection(followFocusedDroneEnabled, operatorAdjustedViewport)
                                if (followFocusedDroneEnabled) {
                                    lastInsetFollowDesignator = null
                                    lastInsetFollowPoint = null
                                    lastInsetFollowAtMs = 0L
                                }
                                viewModel.focusMapDrone(point.designator)
                                if (org.ncssar.rid2caltopo.ui.workspaceDroneAction(point.droneSpec?.mappedId != point.remoteId, CaltopoClient.IsCurrentPeerDroneConfirmed(point.remoteId)) != org.ncssar.rid2caltopo.ui.WorkspaceDroneAction.Inspect) {
                                    viewModel.droneActionRemoteId.value = point.remoteId
                                } else {
                                    openBubbleDesignator = point.designator
                                }
                                true
                            }
                        }
                    }
                    consumeInsetMarkerTaps(marker, isInsetMode)
                    mapView.overlays.add(marker)
                    managedOverlays.add(marker)

                    if (!isInsetMode) {
                        val labelText = droneHeaderStatusText(point.designator,
                            aol = displayState?.aol,
                            atoFeet = labelAtoFeet,
                            aglFeet = labelAglFeet,
                            aglStale = labelAglStale,
                            rangeFeet = labelRangeFeet,
                            headingDeg = headingDeg,
                            positionStale = positionStale || displayState?.positionStale == true,
                            atoStatus = displayState?.atoStatus ?: org.ncssar.rid2caltopo.video.surface.MeasurementStatus.Unknown,
                            aglStatus = displayState?.aglStatus ?: org.ncssar.rid2caltopo.video.surface.MeasurementStatus.Unknown,
                        )
                        val nameDrawable = buildDroneNameLabelDrawable(
                            context.resources,
                            droneDesignatorByMappedId[point.designator] ?: point.designator
                        )
                        val statusDrawable = buildDroneStatusLabelDrawable(context.resources, labelText)
                        droneLabelSpecs.add(
                            DroneLabelDrawSpec(
                                designator = point.designator,
                                position = GeoPoint(renderLat, renderLng),
                                nameDrawable = nameDrawable,
                                statusDrawable = statusDrawable
                            )
                        )
                    }
                }
                if (cameraFovSpecs.isNotEmpty()) {
                    val cameraFovOverlay = CameraFovOverlay(cameraFovSpecs, context.resources)
                    mapView.overlays.add(cameraFovOverlay)
                    managedOverlays.add(cameraFovOverlay)
                }
                if (droneLabelSpecs.isNotEmpty()) {
                    val labelOverlay = DroneLabelOverlay(droneLabelSpecs)
                    mapView.overlays.add(labelOverlay)
                    managedOverlays.add(labelOverlay)
                }
                // Last, so osmdroid offers it every single tap first.
                if (btrxBearingOn && !isInsetMode) {
                    mapView.overlays.add(btrxPopupDismissOverlay)
                    managedOverlays.add(btrxPopupDismissOverlay)
                }

                val limitAglM = AGL_LIMIT_FT * FT_TO_METERS
                val limitRangeM = RANGE_LIMIT_FT * FT_TO_METERS
                val nearAglM = limitAglM * NEAR_LIMIT_RATIO
                val nearRangeM = limitRangeM * NEAR_LIMIT_RATIO

                val activeDesignators = dronePoints.map { it.designator }.toSet()
                complianceByDesignator.keys.toList().forEach { key ->
                    if (!activeDesignators.contains(key)) {
                        complianceByDesignator.remove(key)
                    }
                }
                dronePoints.forEach { point ->
                    val compDisplayState = viewModel.droneDisplayStateFor(point.designator)
                    val aglM    = compDisplayState?.aglFt?.let { it / METERS_TO_FEET }
                    val staleDem = compDisplayState?.aglStale ?: false
                    val rangeM = distanceFeetFromTakeoff(point)?.let { it * FT_TO_METERS }
                    val altitudeAlarmEnabled = point.droneSpec?.isLocalArchiveOnly != true
                    val nearAgl = altitudeAlarmEnabled && aglM != null && aglM >= nearAglM
                    val overAgl = altitudeAlarmEnabled && aglM != null && aglM >= limitAglM
                    val nearRange = rangeM != null && rangeM >= nearRangeM
                    val overRange = rangeM != null && rangeM >= limitRangeM
                    complianceByDesignator[point.designator] = DroneComplianceState(
                        aglM = aglM,
                        rangeFromTakeoffM = rangeM,
                        nearAgl = nearAgl,
                        nearRange = nearRange,
                        overAgl = overAgl,
                        overRange = overRange,
                        staleDem = staleDem
                    )
                }

                val focusedCompliance = complianceByDesignator.entries.firstOrNull { sameMapDrone(it.key, focusedPath) }?.value
                val anyOver = complianceByDesignator.values.any { it.overAgl || it.overRange }
                val anyNear = complianceByDesignator.values.any { it.nearAgl || it.nearRange }
                val severity = when {
                    focusedCompliance != null && (focusedCompliance.overAgl || focusedCompliance.overRange) -> AlertSeverity.Over
                    focusedCompliance != null && (focusedCompliance.nearAgl || focusedCompliance.nearRange) -> AlertSeverity.Near
                    anyOver -> AlertSeverity.Over
                    anyNear -> AlertSeverity.Near
                    else -> AlertSeverity.None
                }

                val renderStats =
                    "features=${artifactOverlayState.totalFeatures} points=${artifactOverlayState.points.size} " +
                        "lines=${artifactOverlayState.lines.size} polygons=${artifactOverlayState.polygons.size} " +
                        "ignoredTrackLike=${artifactOverlayState.ignoredTrackLikeFeatures} " +
                        "localTracks=${localTrackPointsByMappedId.size} drones=${dronePoints.size} " +
                        "localHeadOverrides=$localTailHeadOverrideCount"
                if (MAP_PANE_VERBOSE_LOGS && renderStats != lastRenderStats) {
                    lastRenderStats = renderStats
                    if (CTDebugEnabled(MAP_PANE_TAG)) CTDebug(MAP_PANE_TAG, "Artifact render stats: $renderStats")
                }

                val focusPoint = dronePoints.firstOrNull { sameMapDrone(it.designator, focusedPath) }
                    ?: dronePoints.firstOrNull()
                if (focusPoint != null) {
                    val nearestArtifactMeters =
                        nearestDistanceMeters(focusPoint, allArtifactGeoPoints(artifactOverlayState))
                    val tailDeltaMeters = nearestLocalTrackTailDistanceMeters(focusPoint, localTrackPointsByMappedId)
                    val alignStats = if (nearestArtifactMeters != null) {
                        "focus=${focusPoint.designator} nearestArtifactM=${"%.1f".format(nearestArtifactMeters)} " +
                            "localTailDeltaM=${tailDeltaMeters?.let { "%.1f".format(it) } ?: "n/a"} " +
                            "artifactFeatures=${artifactOverlayState.totalFeatures}"
                    } else {
                        "focus=${focusPoint.designator} nearestArtifactM=n/a " +
                            "localTailDeltaM=${tailDeltaMeters?.let { "%.1f".format(it) } ?: "n/a"} " +
                            "artifactFeatures=${artifactOverlayState.totalFeatures}"
                    }
                    if (MAP_PANE_VERBOSE_LOGS && alignStats != lastAlignmentStats) {
                        lastAlignmentStats = alignStats
                        if (CTDebugEnabled(MAP_PANE_TAG)) CTDebug(MAP_PANE_TAG, "Drone alignment: $alignStats")
                    }
                }

                val restoredStartupViewport = restoredViewport
                if (!isInsetMode && !restoredViewportStartupCheckComplete && restoredStartupViewport != null) {
                    val startupMyLocation = CaltopoMap.GetMyLocation()
                    val startupLocationValid =
                        startupMyLocation != null &&
                            startupMyLocation.latitude.isFinite() &&
                            startupMyLocation.longitude.isFinite()
                    val startupLocationAgeMs =
                        startupMyLocation?.let { locationAgeMs(it, uiNowWallMsec) } ?: Long.MAX_VALUE
                    val startupLocationFresh =
                        startupLocationValid && startupLocationAgeMs <= STARTUP_MY_LOCATION_FRESH_MS
                    val operationalContentPresent =
                        dronePoints.isNotEmpty() || artifactOverlayState.totalFeatures > 0
                    val viewportContainsMyLocation =
                        startupMyLocation?.let { mapView.boundingBox.containsLocation(it) } ?: false
                    val restoredViewportUsefulForMyLocation =
                        viewportContainsMyLocation && mapView.zoomLevelDouble >= STARTUP_MY_LOCATION_MIN_ZOOM
                    val timedOut =
                        uiNowWallMsec - restoredViewportStartupCheckStartedAtMs >= STARTUP_MY_LOCATION_WAIT_MS
                    var action: String? = null

                    when {
                        operationalContentPresent -> {
                            action = "kept-operational-content"
                            restoredViewportStartupCheckComplete = true
                        }

                        startupLocationFresh && restoredViewportUsefulForMyLocation -> {
                            action = "kept-my-location-visible"
                            restoredViewportStartupCheckComplete = true
                        }

                        operatorAdjustedViewport -> {
                            action = "kept-operator-adjusted-viewport"
                            restoredViewportStartupCheckComplete = true
                        }

                        startupLocationValid && !restoredViewportUsefulForMyLocation -> {
                            mapView.controller.setCenter(GeoPoint(startupMyLocation.latitude, startupMyLocation.longitude))
                            mapView.controller.setZoom(STARTUP_MY_LOCATION_MIN_ZOOM)
                            if (!isInsetMode) {
                                persistFullMapViewport(mapView)
                            }
                            initialViewportApplied = true
                            initialViewportArtifactCount = artifactOverlayState.totalFeatures
                            action = if (startupLocationFresh) {
                                "centered-on-my-location"
                            } else {
                                "centered-on-stale-my-location"
                            }
                            restoredViewportStartupCheckComplete = true
                        }

                        timedOut -> {
                            action = "kept-restored-no-fresh-location"
                            restoredViewportStartupCheckComplete = true
                        }

                        !restoredViewportStartupWaitLogged -> {
                            action = "waiting-for-fresh-location"
                            restoredViewportStartupWaitLogged = true
                        }
                    }

                    action?.let {
                        LogThrottle.emit(
                            "mappane.startupViewport",
                            String.format(
                                Locale.US,
                                "Startup viewport check: restoredZoom=%.2f hasMyLocation=%s " +
                                    "locationAgeMs=%d locationFresh=%s operationalContent=%s " +
                                    "viewportContainsMyLocation=%s restoredUseful=%s currentZoom=%.2f action=%s",
                                restoredStartupViewport.zoom,
                                startupMyLocation != null,
                                startupLocationAgeMs,
                                startupLocationFresh,
                                operationalContentPresent,
                                viewportContainsMyLocation,
                                restoredViewportUsefulForMyLocation,
                                mapView.zoomLevelDouble,
                                it
                            ),
                            onChangeOnly = true,
                        )?.let { msg -> CTDebug(MAP_PANE_TAG, msg) }
                    }
                }

                val shouldApplyInitialViewport =
                    !isInsetMode && !operatorAdjustedViewport && (
                        !initialViewportApplied ||
                        (
                            initialViewportArtifactCount == 0 &&
                                artifactOverlayState.totalFeatures > 0 &&
                                viewModel.mapViewportState() == null
                        )
                    )
                if (shouldApplyInitialViewport) {
                    val myLocation = CaltopoMap.GetMyLocation()
                    val artifactPoints = allArtifactGeoPoints(artifactOverlayState)
                    val viewportPoints = ArrayList<GeoPoint>(artifactPoints.size + 1).apply {
                        addAll(artifactPoints)
                        if (myLocation != null) add(GeoPoint(myLocation.latitude, myLocation.longitude))
                    }
                    var appliedInitialViewportThisUpdate = false
                    when {
                        mapPaneCanZoomToBoundingBox(
                            mapWidthPx = mapView.width,
                            mapHeightPx = mapView.height,
                            pointCount = viewportPoints.size
                        ) -> {
                            val bounds = boundingBoxFromPoints(viewportPoints)
                            mapView.zoomToBoundingBox(bounds, true, 96)
                            if (!isInsetMode) {
                                persistFullMapViewport(mapView)
                            }
                            LogThrottle.emit(
                                "mappane.initialViewport",
                                String.format(
                                    Locale.US,
                                    "Initial viewport: mode=bounds hasMyLocation=%s artifactPts=%d zoom=%.2f",
                                    myLocation != null,
                                    artifactPoints.size,
                                    mapView.zoomLevelDouble
                                ),
                                onChangeOnly = true,
                            )?.let { CTDebug(MAP_PANE_TAG, it) }
                            appliedInitialViewportThisUpdate = true
                        }

                        viewportPoints.isNotEmpty() -> {
                            val point = viewportPoints.first()
                            mapView.controller.setCenter(point)
                            mapView.controller.setZoom(STARTUP_MY_LOCATION_MIN_ZOOM)
                            if (!isInsetMode) {
                                persistFullMapViewport(mapView)
                            }
                            LogThrottle.emit(
                                "mappane.initialViewport",
                                String.format(
                                    Locale.US,
                                    "Initial viewport: mode=single-point pointCount=%d measured=%sx%s zoom=%.2f",
                                    viewportPoints.size,
                                    mapView.width,
                                    mapView.height,
                                    mapView.zoomLevelDouble
                                ),
                                onChangeOnly = true,
                            )?.let { CTDebug(MAP_PANE_TAG, it) }
                            appliedInitialViewportThisUpdate = mapView.width > 0 && mapView.height > 0
                        }

                        myLocation != null -> {
                            mapView.controller.setCenter(GeoPoint(myLocation.latitude, myLocation.longitude))
                            mapView.controller.setZoom(15.0)
                            if (!isInsetMode) {
                                persistFullMapViewport(mapView)
                            }
                            LogThrottle.emit(
                                "mappane.initialViewport",
                                String.format(
                                    Locale.US,
                                    "Initial viewport: mode=my-location ageMs=%d zoom=%.2f",
                                    locationAgeMs(myLocation, uiNowWallMsec),
                                    mapView.zoomLevelDouble
                                ),
                                onChangeOnly = true,
                            )?.let { CTDebug(MAP_PANE_TAG, it) }
                            appliedInitialViewportThisUpdate = true
                        }

                        focusPoint != null -> {
                            mapView.controller.setCenter(GeoPoint(focusPoint.lat, focusPoint.lng))
                            mapView.controller.setZoom(STARTUP_MY_LOCATION_MIN_ZOOM)
                            if (!isInsetMode) {
                                persistFullMapViewport(mapView)
                            }
                            LogThrottle.emit(
                                "mappane.initialViewport",
                                String.format(
                                    Locale.US,
                                    "Initial viewport: mode=focused-drone zoom=%.2f",
                                    mapView.zoomLevelDouble
                                ),
                                onChangeOnly = true,
                            )?.let { CTDebug(MAP_PANE_TAG, it) }
                            appliedInitialViewportThisUpdate = true
                        }
                    }
                    initialViewportApplied = appliedInitialViewportThisUpdate
                    initialViewportArtifactCount = artifactOverlayState.totalFeatures
                }

                if (!isInsetMode) proximityMapFocusTarget?.let { focusTarget ->
                    val focusPoints = listOf(
                        GeoPoint(focusTarget.firstLat, focusTarget.firstLng),
                        GeoPoint(focusTarget.secondLat, focusTarget.secondLng)
                    )
                    val samePoint =
                        kotlin.math.abs(focusTarget.firstLat - focusTarget.secondLat) < 1e-7 &&
                            kotlin.math.abs(focusTarget.firstLng - focusTarget.secondLng) < 1e-7
                    if (samePoint || !mapPaneCanZoomToBoundingBox(mapView.width, mapView.height, focusPoints.size)) {
                        mapView.controller.setCenter(focusPoints.first())
                        mapView.controller.setZoom(MAP_DISPLAY_MAX_ZOOM)
                    } else {
                        mapView.zoomToBoundingBox(boundingBoxFromPoints(focusPoints), true, 96)
                    }
                    if (mapView.width > 0 && mapView.height > 0) {
                        if (!isInsetMode) {
                            persistFullMapViewport(mapView)
                        }
                        initialViewportApplied = true
                        viewModel.clearProximityMapFocus(focusTarget.requestId)
                    }
                }

                if (!isInsetMode) notamMapFocusRequest?.let { request ->
                    // Wait for a measured full map, then consume once so reopening cannot replay it.
                    if (mapView.width > 0 && mapView.height > 0) {
                        val points = request.coordinates.map { GeoPoint(it.latitude, it.longitude) }
                        operatorAdjustedViewport = true
                        viewModel.clearMapDroneFocus()
                        if (points.size == 1) {
                            mapView.controller.setCenter(points.first())
                            mapView.controller.setZoom(15.0)
                        } else {
                            mapView.zoomToBoundingBox(boundingBoxFromPoints(points), false, 96, 15.0, null)
                        }
                        persistFullMapViewport(mapView)
                        initialViewportApplied = true
                        pendingArtifactZoomFeatureId = null
                        viewModel.consumeNotamMapFocus(request.id)
                    }
                }

                pendingArtifactZoomFeatureId?.let { featureId ->
                    val points = artifactStoreById[featureId]?.let(::artifactGeoPoints).orEmpty()
                    if (points.isNotEmpty() && mapView.width > 0 && mapView.height > 0) {
                        if (points.size == 1) {
                            mapView.controller.animateTo(points.first(), MAP_DISPLAY_MAX_ZOOM, 500L)
                        } else {
                            mapView.zoomToBoundingBox(boundingBoxFromPoints(points), true, 96)
                        }
                        if (!isInsetMode) persistFullMapViewport(mapView)
                        CTInfo(MAP_PANE_TAG, "Zoomed to assignment featureId=$featureId points=${points.size}")
                        pendingArtifactZoomFeatureId = null
                        initialViewportApplied = true
                    }
                }

                val now = System.currentTimeMillis()
                if (!cacheStatsQueryInFlight && now >= nextCacheStatsLogAtMs) {
                    cacheStatsQueryInFlight = true
                    nextCacheStatsLogAtMs = now + 15_000L
                    uiScope.launch(Dispatchers.IO) {
                        val iconStats = iconCacheService.statsSnapshot()
                        val tileStats = tileCacheWriter.statsSnapshot()
                        val demStats = demElevationService.statsSnapshot()
                        val statsLine =
                            "CacheStats icon(hit=${iconStats.hits} miss=${iconStats.misses} stale=${iconStats.staleServed} " +
                                "evict=${iconStats.evictions} bytes=${iconStats.bytesUsed}) " +
                                "tile(hit=${tileStats.hits} miss=${tileStats.misses} stale=${tileStats.staleServed} " +
                                "evict=${tileStats.evictions} bytes=${tileStats.bytesUsed}) " +
                                "dem(hit=${demStats.hits} miss=${demStats.misses} stale=${demStats.staleServed} " +
                                "evict=${demStats.evictions} bytes=${demStats.bytesUsed})"
                        withContext(Dispatchers.Main.immediate) {
                            if (statsLine != lastCacheStats) {
                                lastCacheStats = statsLine
                                CTDebug(MAP_PANE_TAG, statsLine)
                            }
                            if (MapCacheDebug.isLudicrousEnabled()) {
                                val iconDeltaHits = (iconStats.hits - prevIconHits).coerceAtLeast(0L)
                                val iconDeltaMisses = (iconStats.misses - prevIconMisses).coerceAtLeast(0L)
                                val tileDeltaHits = (tileStats.hits - prevTileHits).coerceAtLeast(0L)
                                val tileDeltaMisses = (tileStats.misses - prevTileMisses).coerceAtLeast(0L)
                                val demDeltaHits = (demStats.hits - prevDemHits).coerceAtLeast(0L)
                                val demDeltaMisses = (demStats.misses - prevDemMisses).coerceAtLeast(0L)

                                fun formatHitRate(hits: Long, misses: Long): String {
                                    val total = hits + misses
                                    if (total <= 0L) return "--"
                                    val pct = (hits.toDouble() * 100.0) / total.toDouble()
                                    return "%.1f%%".format(Locale.US, pct)
                                }

                                MapCacheDebug.log(
                                    "summary/15s tile(hit=$tileDeltaHits miss=$tileDeltaMisses rate=${formatHitRate(tileDeltaHits, tileDeltaMisses)}) " +
                                        "icon(hit=$iconDeltaHits miss=$iconDeltaMisses rate=${formatHitRate(iconDeltaHits, iconDeltaMisses)}) " +
                                        "dem(hit=$demDeltaHits miss=$demDeltaMisses rate=${formatHitRate(demDeltaHits, demDeltaMisses)})"
                                )
                            }
                            prevIconHits = iconStats.hits
                            prevIconMisses = iconStats.misses
                            prevTileHits = tileStats.hits
                            prevTileMisses = tileStats.misses
                            prevDemHits = demStats.hits
                            prevDemMisses = demStats.misses
                            cacheStatsQueryInFlight = false
                        }
                    }
                }
                val focusDesignator = focusedPath
                val followFocusPoint = focusDesignator?.let { focus ->
                    dronePoints.firstOrNull { sameMapDrone(it.designator, focus) }
                }
                val shouldFollowFocusedDrone = shouldFollowFocusedDrone(
                    presentationMode = presentationMode,
                    followFocusedDroneEnabled = followFocusedDroneEnabled,
                    hasFocusedDroneTelemetry = followFocusPoint != null,
                    operatorAdjustedViewport = operatorAdjustedViewport
                )
                if (!shouldFollowFocusedDrone) {
                    lastInsetFollowDesignator = null
                    lastInsetFollowPoint = null
                }
                if (shouldFollowFocusedDrone && followFocusPoint != null) {
                    val nowMs = System.currentTimeMillis()
                    val focusChanged = lastInsetFollowDesignator != focusDesignator
                    if (focusChanged || nowMs - lastInsetFollowAtMs >= INSET_FOLLOW_INTERVAL_MS) {
                        val target = GeoPoint(followFocusPoint.lat, followFocusPoint.lng)
                        val previous = lastInsetFollowPoint.takeUnless { focusChanged }
                        val movedEnough = previous == null ||
                            previous.distanceToAsDouble(target) >= INSET_FOLLOW_MIN_MOVE_METERS
                        if (movedEnough) {
                            mapView.controller.setCenter(target)
                            if (!isInsetMode) {
                                persistFullMapViewport(mapView)
                            }
                            if (focusChanged || lastInsetFollowDesignator == null) {
                                CTInfo(
                                    MAP_PANE_TAG,
                                    "Centered focused aircraft=$focusDesignator inset=$isInsetMode"
                                )
                            }
                            lastInsetFollowDesignator = focusDesignator
                            lastInsetFollowPoint = target
                        }
                        lastInsetFollowAtMs = nowMs
                    }
                }
                ClueTerrainDiagnostics.noteMainWork(
                    "map.annot",
                    durationMs = (System.nanoTime() - overlayRebuildStartedNs) / 1_000_000.0,
                )
                }
                mapView.invalidate()
            }
        )

        // Why the bearing layer draws nothing (no drone pose, no reports, ...); hidden while it
        // draws, and hidden until the Desk Pod link is READY (btrxBearingOn already requires that).
        if (btrxBearingOn && !isInsetMode) btrxBearingStatus?.line?.let { line ->
            val chipLabel = org.ncssar.rid2caltopo.btrx.BtrxRc39Display.chipText(
                btrxDeskConnected, btrxDroneConnected, btrxReportsIgnored, line,
            )
            val quietReports = btrxQuietReportLine(line) &&
                org.ncssar.rid2caltopo.btrx.BtrxRc39Display.suppressQuietBanner(
                    btrxDeskConnected, btrxDroneConnected, btrxReportsIgnored,
                )
            val chipMod = Modifier.align(Alignment.TopCenter).padding(top = 8.dp, start = 56.dp, end = 56.dp)
            if (chipLabel == "BTRX: Ignoring reports") {
                Text(
                    chipLabel,
                    modifier = chipMod
                        .background(Color(0xE6202020), RoundedCornerShape(8.dp))
                        .clickable { btrxEnableReports = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    color = Color.White,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            } else if (!quietReports) {
                org.ncssar.rid2caltopo.ui.BtrxBearingStatusChip(line = line, modifier = chipMod)
            }
        }
        if (btrxEnableReports) {
            org.ncssar.rid2caltopo.ui.BtrxEnableReportsDialog(onDismiss = { btrxEnableReports = false })
        }

        // Popups stay on the map and clear of the stream PiP (Ken, Nov 20 A5 test).
        val btrxPipObstacle = if (isInsetMode) null else LocalStreamPipBoundsInRoot.current?.value
        btrxPanel?.let { (keys, at) ->
            org.ncssar.rid2caltopo.ui.BtrxPopupHost(obstacleInRoot = btrxPipObstacle, tapAt = at, keepAboveInRoot = btrxAttributionTopInRoot) {
                org.ncssar.rid2caltopo.ui.BtrxBearingPanel(
                    rows = keys,
                    onDismiss = { btrxPanel = null },
                    onFocus = btrxFocus,
                )
            }
        }
        if (btrxBearingOn && !isInsetMode) {
            btrxInspect?.let { key ->
                org.ncssar.rid2caltopo.ui.BtrxPopupHost(obstacleInRoot = btrxPipObstacle, bottomStart = 8.dp to 72.dp, keepAboveInRoot = btrxAttributionTopInRoot) {
                    org.ncssar.rid2caltopo.ui.BtrxPinnedInspectCard(
                        key = key,
                        onFocus = btrxFocus,
                        onDismiss = { btrxInspect = null },
                    )
                }
            }
            btrxSourceActions?.let { sourceKey ->
                org.ncssar.rid2caltopo.ui.BtrxSourceActionsSheet(
                    sourceKey = sourceKey,
                    onDismiss = { btrxSourceActions = null },
                )
            }
            org.ncssar.rid2caltopo.ui.BtrxOwnAircraftSuggestion(
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 120.dp, start = 56.dp, end = 56.dp),
            )
            org.ncssar.rid2caltopo.ui.BtrxFocusChip(
                onClear = { org.ncssar.rid2caltopo.btrx.BtrxManager.bearing.clearFocus() },
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 48.dp),
            )
        }

        CameraFootprintHudWithBtrxTarget(
            viewModel = viewModel,
            terrain = footprintTerrain,
            projectionClock = footprintProjection,
            modifier = Modifier.align(Alignment.TopStart),
            inspectKey = btrxInspect,
            bearingOn = btrxBearingOn,
        )

        mapBackgroundWorkStatus?.let { status ->
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .fillMaxWidth(0.58f)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.82f))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val countText = if (status.total > 0) {
                    " ${status.completed}/${status.total}"
                } else {
                    ""
                }
                Text(
                    text = status.label + countText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val progress = status.progress
                if (progress == null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        MapScaleBarHud(mapScaleBar,Modifier.align(Alignment.BottomStart).padding(start=12.dp,bottom=44.dp))

        if (!isInsetMode) {
            MapPaneSettingsMenus(
                context = context,
                settingsMenuExpanded = settingsMenuExpanded,
                onSettingsMenuExpandedChange = { settingsMenuExpanded = it },
                mapManagementMenuExpanded = mapManagementMenuExpanded,
                onMapManagementMenuExpandedChange = { mapManagementMenuExpanded = it },
                baseLayerMenuExpanded = baseLayerMenuExpanded,
                onBaseLayerMenuExpandedChange = { baseLayerMenuExpanded = it },
                badTilesMenuExpanded = badTilesMenuExpanded,
                onBadTilesMenuExpandedChange = { badTilesMenuExpanded = it },
                baseLayer = baseLayer,
                followFocusedDroneEnabled = followFocusedDroneEnabled,
                mapReloadInFlight = mapReloadInFlight,
                downloadMapStatus = offlinePrepMenuStatus(offlinePrepInFlight, offlinePrepProgress),
                mapName = mapName,
                autoRemoveBadTiles = autoRemoveBadTiles,
                contourOverlayEnabled = contourOverlayEnabled,
                hasMapFolders = buildMapFolderUiStates(artifactStoreById).isNotEmpty(),
                onDownloadMap = {
                    // Reopening during a download shows that download's live progress; keep its selection.
                    if (!offlinePrepInFlight) {
                        offlinePrepIncludeContours = contourOverlayEnabled
                        offlinePrepViewportBounds = viewportSnapshot.bounds
                        if (!offlinePrepLayerSelectionInitialized) {
                            offlinePrepIncludeUsgsScannedTopo = baseLayer == BaseLayerOption.UsgsScannedTopo
                            offlinePrepIncludeUsfsTopo = baseLayer == BaseLayerOption.UsfsTopo
                            offlinePrepLayerSelectionInitialized = true
                        }
                        offlinePrepCoordinator.persistSourceSelection(context)
                    }
                    settingsMenuExpanded = false
                    showOfflinePrepDialog = true
                },
                onOpenMapFolders = {
                    CTInfo(
                        MAP_PANE_TAG,
                        "Map Folders opened: " + mapFolderUiDebugSummary(
                            folders = buildMapFolderUiStates(artifactStoreById),
                            hiddenFolderIds = hiddenFolderIds,
                            hiddenItemIds = hiddenItemIds
                        ) + " | " + assignmentDiagnosticSummary(
                            features = artifactStoreById,
                            hiddenFolderIds = hiddenFolderIds,
                            hiddenItemIds = hiddenItemIds,
                            viewport = currentMapView?.boundingBox,
                        )
                    )
                    settingsMenuExpanded = false
                    showMapFoldersDialog = true
                },
                onOpenLocalMappingLayers = {
                    settingsMenuExpanded=false
                    val deviceFix=CaltopoMap.GetMyLocation()?.takeIf { System.currentTimeMillis()-it.time in 0..30_000 && it.hasAccuracy() && it.accuracy<=100f }
                    val launch=deviceFix?.let { org.ncssar.rid2caltopo.mapping.MappingLaunchLocation(it.latitude,it.longitude,it.accuracy,it.time) }
                    val assignments=buildMapFolderUiStates(artifactStoreById).flatMap{it.items}.filter{it.zoomableAssignment}.distinctBy{it.featureId}.mapNotNull{item->
                        artifactStoreById[item.featureId]?.let { feature -> runCatching {
                            org.ncssar.rid2caltopo.mapping.MappingMission(JSONObject(feature.toString()),CaltopoMap.GetMapId(),launch,CaltopoMap.GetMapName())
                        }.getOrNull() }
                    }
                    org.ncssar.rid2caltopo.mapping.MappingWorkspaceState.openLibrary(assignments)
                },
                onToggleFollowFocusedDrone = {
                    val enabled = !followFocusedDroneEnabled
                    if (enabled) {
                        operatorAdjustedViewport = false
                        lastInsetFollowDesignator = null
                        lastInsetFollowPoint = null
                        lastInsetFollowAtMs = 0L
                    }
                    viewModel.setFollowFocusedDroneEnabled(enabled)
                },
                onReloadMap = {
                    mapManagementMenuExpanded = false
                    if (!mapReloadInFlight) {
                        mapReloadInFlight = true
                        CaltopoClient.ShowToast("Reloading map artifacts...")
                        CaltopoMap.ReloadMapArtifactsNow(
                            Runnable {
                                uiScope.launch(Dispatchers.Main.immediate) {
                                    startArtifactHydration("manual-reload") {
                                        mapReloadInFlight = false
                                        CaltopoClient.ShowToast("Map reloaded.")
                                    }
                                }
                            }
                        )
                        uiScope.launch {
                            delay(15_000L)
                            if (mapReloadInFlight) {
                                mapReloadInFlight = false
                            }
                        }
                    }
                },
                onOpenBadTiles = {
                    mapManagementMenuExpanded = false
                    badTilesMenuExpanded = true
                },
                onOpenBadTilesHowTo = {
                    badTilesMenuExpanded = false
                    showBadTilesHowToDialog = true
                },
                onOpenMutualAidPackage = {
                    mapManagementMenuExpanded = false
                    openMutualAidPackageDialog()
                },
                onToggleAutoRemoveBadTiles = {
                    autoRemoveBadTiles = !autoRemoveBadTiles
                    badTilesMenuExpanded = false
                },
                onClearBadTileFlags = {
                    BadTilePolicy.clearBlockedHashes(context)
                    CaltopoClient.ShowToast("Bad tile flags cleared.")
                    badTilesMenuExpanded = false
                },
                onExportBadTileHashes = {
                    val exportedTo = exportBadTileHashes(context)
                    if (exportedTo != null) {
                        CaltopoClient.ShowToast("Exported bad tile hashes to $exportedTo")
                    } else {
                        CaltopoClient.ShowToast("Bad tile hash export failed.")
                    }
                    badTilesMenuExpanded = false
                },
                onBaseLayerSelected = { option ->
                    viewModel.setBaseLayer(option)
                    baseLayerMenuExpanded = false
                },
                onToggleContours = {
                    contourOverlayEnabled = !contourOverlayEnabled
                    MapCacheSettings.setContourOverlayEnabled(context, contourOverlayEnabled)
                    currentMapView?.postInvalidate()
                    baseLayerMenuExpanded = false
                }
            )
        }

        MapPaneMutualAidDialogs(
            showPackageDialog = showMutualAidPackageDialog,
            onShowPackageDialogChange = { showMutualAidPackageDialog = it },
            selectedTiles = maPackageTiles,
            availableMappingLayers = displayedMappingLayers.size,
            onSelectedTilesChange = { maPackageTiles = it },
            preparingShare = preparingMutualAidShare,
            onStartShare = { startMutualAidShare() },
            activeShareSession = activeShareSession,
            onShareDone = { MutualAidPackageTransferManager.stopShareSession() }
        )

        if (showOfflinePrepDialog && !isInsetMode) {
            val selectedBoundary =
                if (offlinePrepAreaMode == OfflinePrepAreaMode.MapBoundary) {
                    offlineBoundaryOptions.firstOrNull { it.id == offlinePrepBoundaryId }?.boundary
                } else {
                    null
                }
            val effectiveBoundary = selectedBoundary
            val bounds = effectiveBoundary?.bounds ?: offlinePrepMapBounds()
            AlertDialog(
                // Dismiss (back/outside tap) only hides the window while a download runs; it continues in the
                // background and nothing is deleted (notification and Settings > Download Map lead back here).
                // When idle, dismiss ends the session like Close. Only "Cancel download" stops a download.
                onDismissRequest = {
                    if (!offlinePrepInFlight) {
                        offlinePrepRetryJob?.cancel()
                        offlinePrepAutoCloseJob?.cancel()
                        offlinePrepAutoCloseJob = null
                    }
                    offlinePrepCoordinator.persistSourceSelection(context)
                    showOfflinePrepDialog = false
                },
                title = { Text("Download Map") },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (offlinePrepInFlight || offlinePrepProgress.phase != "Idle") {
                            val progressState = OfflinePrepProgressText.runState(offlinePrepProgress, offlinePrepInFlight, offlinePrepCancelRequested)
                            val progressFraction = OfflinePrepProgressText.percent(offlinePrepProgress, progressState) / 100f
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    OfflinePrepProgressText.headline(offlinePrepProgress, progressState),
                                    color = if (OfflinePrepProgressText.hasFailure(offlinePrepProgress, progressState)) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                    fontSize = 18.sp
                                )
                                if (offlinePrepInFlight && (offlinePrepProgress.includesAol || offlinePrepProgress.totalBytes <= 0L)) {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                } else {
                                    LinearProgressIndicator(
                                        progress = { progressFraction },
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                OfflinePrepProgressText.partLines(offlinePrepProgress, progressState).forEach { line ->
                                    Text(line, fontSize = 12.sp)
                                }
                                OfflinePrepProgressText.noteLine(offlinePrepProgress, progressState)?.let { Text(it, fontSize = 12.sp) }
                                Text(
                                    OfflinePrepProgressText.overallLine(offlinePrepProgress, progressState, ::formatStorageBytes),
                                    fontSize = 12.sp
                                )
                                if (!offlinePrepInFlight && offlinePrepProgress.phase == "Complete" && offlinePrepAutoCloseJob != null) {
                                    Text(
                                        "Closing automatically...",
                                        fontSize = 11.sp
                                    )
                                }
                                if (!offlinePrepInFlight && offlinePrepProgress.phase == "Complete with failures") {
                                    Text(
                                        "Download finished with failures. Review the counts above before retrying.",
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                        // Outside the options scroll so the Start check stays visible wherever the list is scrolled.
                        if (offlinePrepStartChecking) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                androidx.compose.material3.CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                Text("Checking coverage, file sizes, and available storage for the selected area. Temporary service failures are retried automatically.", fontSize = 12.sp, modifier = Modifier.weight(1f))
                                TextButton(onClick = { offlinePrepRetryJob?.cancel() }) { Text("Cancel") }
                            }
                        }
                        val offlinePrepOptionsScrollState = rememberScrollState()
                        var offlinePrepOptionsViewportHeightPx by remember { mutableIntStateOf(0) }
                        Box(
                            modifier = Modifier
                                .heightIn(max = 420.dp)
                                .fillMaxWidth()
                                .clipToBounds()
                                .onSizeChanged { offlinePrepOptionsViewportHeightPx = it.height }
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(offlinePrepOptionsScrollState)
                                    .padding(end = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                        Text("Scope", style = MaterialTheme.typography.titleSmall)
                        OfflinePrepAreaMode.entries.forEach { area ->
                            val enabled = area != OfflinePrepAreaMode.MapBoundary || offlineBoundaryOptions.isNotEmpty()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = enabled && !offlinePrepInFlight) {
                                        if (area == OfflinePrepAreaMode.Viewport && offlinePrepAreaMode != area) offlinePrepViewportBounds = viewportSnapshot.bounds
                                        offlinePrepAreaMode = area
                                    },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = offlinePrepAreaMode == area,
                                    onCheckedChange = {
                                        if (enabled && !offlinePrepInFlight && it == true) {
                                            if (area == OfflinePrepAreaMode.Viewport && offlinePrepAreaMode != area) offlinePrepViewportBounds = viewportSnapshot.bounds
                                            offlinePrepAreaMode = area
                                        }
                                    },
                                    enabled = enabled && !offlinePrepInFlight
                                )
                                val label = if (area == OfflinePrepAreaMode.MapBoundary && offlineBoundaryOptions.isEmpty()) {
                                    "${area.label} (no polygons/lines in map)"
                                } else {
                                    area.label
                                }
                                Text(label)
                            }
                        }
                        if (offlinePrepAreaMode == OfflinePrepAreaMode.MapBoundary && offlineBoundaryOptions.isNotEmpty()) {
                            Text("Boundary shape", fontSize = 12.sp)
                            offlineBoundaryOptions.forEach { option ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = !offlinePrepInFlight) {
                                            offlinePrepBoundaryId = option.id
                                        },
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = offlinePrepBoundaryId == option.id,
                                        onCheckedChange = {
                                            if (!offlinePrepInFlight && it == true) {
                                                offlinePrepBoundaryId = option.id
                                            }
                                        },
                                        enabled = !offlinePrepInFlight
                                    )
                                    Text(option.label, fontSize = 12.sp)
                                }
                            }
                        }
                        HorizontalDivider()
                        Text("Map layers", style = MaterialTheme.typography.titleSmall)
                        DownloadMapCheckbox("USGS Scanned Topo", offlinePrepIncludeUsgsScannedTopo, !offlinePrepInFlight) {
                            offlinePrepIncludeUsgsScannedTopo = it
                            offlinePrepLayerSelectionInitialized = true
                        }
                        if (offlinePrepIncludeUsgsScannedTopo) {
                            val usgs = org.ncssar.rid2caltopo.video.mapcache.MapTileSourceRegistry.descriptor("USGS-ScannedTopo")!!
                            DownloadMapZoomRow(
                                label = "USGS Scanned Topo zoom",
                                minZoom = offlinePrepUsgsMinZoom,
                                maxZoom = offlinePrepUsgsMaxZoom,
                                sourceMin = usgs.minZoom,
                                sourceMax = usgs.maxZoom,
                                enabled = !offlinePrepInFlight,
                                onMinChange = { offlinePrepUsgsMinZoom = it },
                                onMaxChange = { offlinePrepUsgsMaxZoom = it },
                            )
                        }
                        DownloadMapCheckbox("USFS Topo", offlinePrepIncludeUsfsTopo, !offlinePrepInFlight) {
                            offlinePrepIncludeUsfsTopo = it
                            offlinePrepLayerSelectionInitialized = true
                        }
                        if (offlinePrepIncludeUsfsTopo) {
                            val usfs = org.ncssar.rid2caltopo.video.mapcache.MapTileSourceRegistry.descriptor("USFS-Topo")!!
                            DownloadMapZoomRow(
                                label = "USFS Topo zoom",
                                minZoom = offlinePrepUsfsMinZoom,
                                maxZoom = offlinePrepUsfsMaxZoom,
                                sourceMin = usfs.minZoom,
                                sourceMax = usfs.maxZoom,
                                enabled = !offlinePrepInFlight,
                                onMinChange = { offlinePrepUsfsMinZoom = it },
                                onMaxChange = { offlinePrepUsfsMaxZoom = it },
                            )
                        }
                        DownloadMapCheckbox("Contours", offlinePrepIncludeContours, !offlinePrepInFlight) { offlinePrepIncludeContours = it }
                        if (offlinePrepIncludeContours) {
                            val contours = org.ncssar.rid2caltopo.video.mapcache.MapTileSourceRegistry.descriptor("USGS-Contours")!!
                            DownloadMapZoomRow(
                                label = "Contours zoom",
                                minZoom = offlinePrepContoursMinZoom,
                                maxZoom = offlinePrepContoursMaxZoom,
                                sourceMin = contours.minZoom,
                                sourceMax = contours.maxZoom,
                                enabled = !offlinePrepInFlight,
                                onMinChange = { offlinePrepContoursMinZoom = it },
                                onMaxChange = { offlinePrepContoursMaxZoom = it },
                            )
                        }
                        HorizontalDivider()
                        Text("Elevation data", style = MaterialTheme.typography.titleSmall)
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            DownloadMapCheckbox("DEM", offlinePrepIncludeDem, !offlinePrepInFlight, modifier = Modifier.weight(1f)) { offlinePrepIncludeDem = it }
                            DownloadMapChoice(Units.current.length(offlinePrepDemResolution.meters.toDouble(), 1), DemResolutionOption.values().map { Units.current.length(it.meters.toDouble(), 1) }, !offlinePrepInFlight && offlinePrepIncludeDem, modifier = Modifier.width(120.dp)) { label ->
                                offlinePrepDemResolution = DemResolutionOption.values().first { Units.current.length(it.meters.toDouble(), 1) == label }
                            }
                        }
                        DownloadMapCheckbox("AOL (1 m)", offlinePrepIncludeAol, !offlinePrepInFlight) { offlinePrepIncludeAol = it }
                        if (offlinePrepIncludeDem) Text(offlinePrepDemResolution.explanation, fontSize = 11.sp)
                        if (offlinePrepIncludeAol) Text("AOL obstacle tiles are prepared at 1 m; DEM resolution does not change AOL detail.", fontSize = 11.sp)
                        if(offlinePrepIncludeAol) {
                            Text("Downloads USGS lidar and builds obstacle tiles on this device after map and terrain downloads. Prepare before flight. Uses the selected region's bounding rectangle plus a ${Units.current.feet(200.0)} margin. Prepared tiles are used automatically for AOL calculations.",fontSize=11.sp)
                            Text(offlinePrepAolPlanText,fontSize=12.sp)
                            if(offlinePrepAolCatalogFailed) {
                                TextButton(onClick={ offlinePrepAolCatalogAttempt++ },enabled=!offlinePrepInFlight) { Text("Retry AOL check") }
                                TextButton(onClick={ offlinePrepIncludeAol=false },enabled=!offlinePrepInFlight) { Text("Continue without AOL") }
                            }
                            if(offlinePrepAolWorkingBytes>0) Text("AOL temporary-space allowance: ${formatStorageBytes(offlinePrepAolWorkingBytes)}. Raw files are removed after assembly; existing prepared areas are retained.",fontSize=11.sp)
                            if(offlinePrepAolReport.isNotBlank()) Text(offlinePrepAolReport,fontSize=12.sp)
                        }
                        HorizontalDivider()
                        Text("Estimated download", style = MaterialTheme.typography.titleSmall)
                        bounds?.let {
                            val area = DownloadAreaSummary(it.latNorth, it.latSouth, it.lonWest, it.lonEast)
                            DownloadMapSummaryRow("Width × height", "${Units.current.miles(area.widthMiles, 2)} × ${Units.current.miles(area.heightMiles, 2)}")
                            DownloadMapSummaryRow("Area", Units.current.area(area.squareMiles))
                            DownloadMapSummaryRow("Centroid", String.format(Locale.US, "%.5f°, %.5f°", area.latitude, area.longitude))
                            Text("Measurements describe the download bounding rectangle; centroid is latitude, longitude.", style = MaterialTheme.typography.bodySmall)
                        }
                        if (offlinePrepEstimateRunning || !offlinePrepEstimate.ready) {
                            Text("Calculating estimate…", style = MaterialTheme.typography.bodyMedium)
                        }
                        if (offlinePrepEstimate.ready) {
                            val estimatedTileBytes = (offlinePrepEstimate.estimatedTileCacheMb * 1024.0 * 1024.0).toLong()
                            val estimatedDemBytes = (offlinePrepEstimate.estimatedDemCacheMb * 1024.0 * 1024.0).toLong()
                            val capacity = OfflinePrepCapacity(
                                currentTileCacheBytes = offlinePrepCurrentTileCacheBytes,
                                estimatedTileBytes = estimatedTileBytes+offlinePrepAolWorkingBytes,
                                estimatedDemBytes = estimatedDemBytes,
                                maximumTileCacheBytes = offlinePrepTileCacheCapBytes,
                                availableVolumeBytes = offlinePrepAvailableBytes
                            )
                            if (!offlinePrepEstimateRunning) {
                                DownloadMapSummaryRow("Map tiles", String.format(Locale.US, "%,d", offlinePrepEstimate.tileEstimate))
                                DownloadMapSummaryRow("DEM tiles", String.format(Locale.US, "%,d", offlinePrepEstimate.demEstimate))
                                DownloadMapSummaryRow("Map-tile download", formatStorageBytes(estimatedTileBytes))
                                if (offlinePrepIncludeDem) DownloadMapSummaryRow("DEM download", formatStorageBytes(estimatedDemBytes))
                                DownloadMapSummaryRow("Conservative total", formatStorageBytes(estimatedTileBytes + estimatedDemBytes + offlinePrepAolWorkingBytes))
                                Text("The estimate is conservative. One-metre availability is resolved from the USGS catalog when preparation starts.", style = MaterialTheme.typography.bodySmall)
                            }
                            HorizontalDivider()
                            Text("Capacity", style = MaterialTheme.typography.titleSmall)
                            DownloadMapSummaryRow("Current map cache", formatStorageBytes(capacity.currentTileCacheBytes))
                            DownloadMapSummaryRow("Estimated after download", formatStorageBytes(capacity.projectedTileCacheBytes))
                            DownloadMapSummaryRow("Configured cache limit", formatStorageBytes(capacity.maximumTileCacheBytes))
                            capacity.availableVolumeBytes?.let { DownloadMapSummaryRow("Cache storage free", formatStorageBytes(it)) }
                            Text("Map layers and elevation data share the configured limit. Estimated usage assumes selected files are not already cached and includes temporary AOL space, before cleanup. Older entries may be removed to stay within the limit or when they exceed the maximum tile age.", style = MaterialTheme.typography.bodySmall)
                            if (capacity.exceedsCacheLimit) {
                                Text(
                                    "This download is expected to exceed the map-cache limit. Increase the limit or reduce the selection before starting.",
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            Text("Change cache size and age in Manage Storage > Map Cache Management.", fontSize = 11.sp)
                            if (capacity.availableVolumeBytes != null) {
                                if (capacity.exceedsAvailableVolume) {
                                    Text(
                                        "Warning: estimated download may exceed available storage.",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                        Text(
                            when {
                                !offlinePrepCacheStatus.checked -> "Offline package readiness: checking cached tiles..."
                                offlinePrepCacheStatus.readyForPackage -> "Offline package readiness: selected map data is fully cached."
                                offlinePrepReadyByCompletion -> buildString {
                                    append("Offline package readiness: enabled from latest Start run")
                                    if (offlinePrepCacheStatus.tileMissing > 0 || offlinePrepCacheStatus.demMissing > 0) {
                                        append(" (still missing ")
                                        if (offlinePrepCacheStatus.tileMissing > 0) {
                                            append("${offlinePrepCacheStatus.tileMissing} tile")
                                            if (offlinePrepCacheStatus.tileMissing != 1) append("s")
                                        }
                                        if (offlinePrepCacheStatus.tileMissing > 0 && offlinePrepCacheStatus.demMissing > 0) {
                                            append(", ")
                                        }
                                        if (offlinePrepCacheStatus.demMissing > 0) {
                                            append("${offlinePrepCacheStatus.demMissing} DEM")
                                            if (offlinePrepCacheStatus.demMissing != 1) append("s")
                                        }
                                        append(")")
                                    }
                                }
                                else -> buildString {
                                    append("Offline package readiness: run Start first")
                                    if (offlinePrepCacheStatus.tileMissing > 0 || offlinePrepCacheStatus.demMissing > 0) {
                                        append(" (missing ")
                                        if (offlinePrepCacheStatus.tileMissing > 0) {
                                            append("${offlinePrepCacheStatus.tileMissing} tile")
                                            if (offlinePrepCacheStatus.tileMissing != 1) append("s")
                                        }
                                        if (offlinePrepCacheStatus.tileMissing > 0 && offlinePrepCacheStatus.demMissing > 0) {
                                            append(", ")
                                        }
                                        if (offlinePrepCacheStatus.demMissing > 0) {
                                            append("${offlinePrepCacheStatus.demMissing} DEM")
                                            if (offlinePrepCacheStatus.demMissing != 1) append("s")
                                        }
                                        append(")")
                                    }
                                }
                            },
                            fontSize = 11.sp,
                            color = if (offlinePrepCacheStatus.checked && !offlinePackageReady) {
                                MaterialTheme.colorScheme.error
                            } else if (offlinePrepReadyByCompletion && !offlinePrepCacheStatus.readyForPackage) {
                                MaterialTheme.colorScheme.tertiary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                            }
                            val maxScroll = offlinePrepOptionsScrollState.maxValue
                            if (maxScroll > 0 && offlinePrepOptionsViewportHeightPx > 0) {
                                val density = LocalDensity.current
                                val viewportDp = with(density) { offlinePrepOptionsViewportHeightPx.toDp() }
                                val surfaceColor = MaterialTheme.colorScheme.surface
                                if (offlinePrepOptionsScrollState.value > 0) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .fillMaxWidth()
                                            .height(18.dp)
                                            .background(
                                                Brush.verticalGradient(
                                                    colors = listOf(
                                                        surfaceColor,
                                                        Color.Transparent
                                                    )
                                                )
                                            )
                                    )
                                }
                                if (offlinePrepOptionsScrollState.value < maxScroll) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .fillMaxWidth()
                                            .height(22.dp)
                                            .background(
                                                Brush.verticalGradient(
                                                    colors = listOf(
                                                        Color.Transparent,
                                                        surfaceColor
                                                    )
                                                )
                                            )
                                    )
                                }
                                val estimatedContentHeightPx = offlinePrepOptionsViewportHeightPx + maxScroll
                                val thumbHeightPx = (
                                    offlinePrepOptionsViewportHeightPx.toFloat() *
                                        offlinePrepOptionsViewportHeightPx.toFloat() /
                                        estimatedContentHeightPx.toFloat()
                                    ).toInt().coerceAtLeast(with(density) { 36.dp.roundToPx() })
                                    .coerceAtMost(offlinePrepOptionsViewportHeightPx)
                                val thumbOffsetPx = if (maxScroll <= 0) {
                                    0
                                } else {
                                    ((offlinePrepOptionsViewportHeightPx - thumbHeightPx).toFloat() *
                                        offlinePrepOptionsScrollState.value.toFloat() /
                                        maxScroll.toFloat()).toInt()
                                }
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .width(6.dp)
                                        .height(viewportDp)
                                        .background(
                                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f),
                                            CircleShape
                                        )
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(y = with(density) { thumbOffsetPx.toDp() })
                                        .width(6.dp)
                                        .height(with(density) { thumbHeightPx.toDp() })
                                        .background(
                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.82f),
                                            CircleShape
                                        )
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    // Read inside the dialog window so Start clears the Max cache field's focus there.
                    val focusManager = LocalFocusManager.current
                    val keyboardController = LocalSoftwareKeyboardController.current
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (offlinePrepInFlight) {
                            TextButton(
                                onClick = { if (!offlinePrepCancelRequested) offlinePrepCoordinator.requestCancel() },
                                enabled = !offlinePrepCancelRequested
                            ) {
                                Text(
                                    if (offlinePrepCancelRequested) "Cancelling..." else OfflinePrepProgressText.CANCEL_DOWNLOAD_LABEL,
                                    color = if (offlinePrepCancelRequested) Color.Unspecified else MaterialTheme.colorScheme.error
                                )
                            }
                        } else TextButton(
                            onClick = {
                                focusManager.clearFocus()
                                keyboardController?.hide()
                                val currentBounds = offlinePrepMapBounds()
                                val boundary =
                                    if (offlinePrepAreaMode == OfflinePrepAreaMode.MapBoundary) {
                                        offlineBoundaryOptions.firstOrNull { it.id == offlinePrepBoundaryId }?.boundary
                                    } else {
                                        null
                                    }
                                val prepBounds = boundary?.bounds ?: currentBounds
                                if (prepBounds == null) {
                                    CaltopoClient.ShowToast("Offline prep needs visible map bounds.")
                                    return@TextButton
                                }
                                val selectionKey = currentOfflinePrepSelectionKey()
                                val includeAol = offlinePrepIncludeAol
                                val surfaceBounds = org.ncssar.rid2caltopo.video.surface.SurfaceBounds(
                                    prepBounds.lonWest, prepBounds.latSouth, prepBounds.lonEast, prepBounds.latNorth
                                )
                                val matchingPlan = offlinePrepAolPlan?.takeIf { it.bounds == surfaceBounds }
                                // Retry is an action, even when the pane has lost its local AOL plan.
                                offlinePrepStartChecking = true
                                offlinePrepAolCatalogFailed = false
                                offlinePrepRetryJob = uiScope.launch {
                                    try {
                                        val outcome = recoverOfflinePrep(
                                            includeAol = includeAol,
                                            matchingPlan = matchingPlan,
                                            resolvePlan = {
                                                offlinePrepAolPlanText = "Checking USGS lidar coverage and file sizes…"
                                                try {
                                                    org.ncssar.rid2caltopo.video.surface.SurfacePreparation.plan(
                                                        surfaceBounds, demAutoFetchClient, context = context
                                                    )
                                                } catch (e: CancellationException) { throw e }
                                                catch (e: Exception) {
                                                    offlinePrepAolCatalogFailed = true
                                                    offlinePrepAolPlanText = e.message ?: "AOL catalog unavailable"
                                                    throw e
                                                }
                                            },
                                            isCurrent = {
                                                showOfflinePrepDialog && !offlinePrepInFlight &&
                                                    selectionKey == currentOfflinePrepSelectionKey()
                                            },
                                            checkCapacity = { plan ->
                                                offlinePrepAolPlan = plan
                                                if (plan != null) offlinePrepAolPlanText = if (plan.reused) {
                                                    "AOL already prepared — using cached tiles"
                                                } else {
                                                    "AOL: ${plan.sources.size} lidar files, ${plan.advertisedBytes / 1_000_000} MB advertised; ${plan.tiles} local 1 m tiles. Source sizes may differ."
                                                }
                                                // Read the applied setting again, including after an asynchronous lookup.
                                                offlinePrepTileCacheCapBytes = MapCachePolicy.tileCacheMaxBytes(context)
                                                offlinePrepAvailableBytes = withContext(Dispatchers.IO) { queryAvailableCacheBytes(context) }
                                                val workingBytes = plan?.let {
                                                    if (it.reused) 0L else it.advertisedBytes * 3 / 2 + it.tiles * 16_000_000L
                                                } ?: 0L
                                                val capacity = OfflinePrepCapacity(
                                                    currentTileCacheBytes = offlinePrepCurrentTileCacheBytes,
                                                    estimatedTileBytes = (offlinePrepEstimate.estimatedTileCacheMb * 1024.0 * 1024.0).toLong() + workingBytes,
                                                    estimatedDemBytes = (offlinePrepEstimate.estimatedDemCacheMb * 1024.0 * 1024.0).toLong(),
                                                    maximumTileCacheBytes = offlinePrepTileCacheCapBytes,
                                                    availableVolumeBytes = offlinePrepAvailableBytes
                                                )
                                                check(!capacity.exceedsCacheLimit) { "Increase the map-cache limit or choose a smaller download." }
                                                check(!capacity.exceedsAvailableVolume) { "Estimated download exceeds available storage. Pick a smaller area/zoom." }
                                            },
                                            start = { startOfflinePrep(prepBounds, boundary) }
                                        )
                                        // Never end silently; closing the dialog yourself needs no message.
                                        if (outcome == OfflinePrepRetryOutcome.SelectionChanged && showOfflinePrepDialog) {
                                            offlinePrepFailureNoticeNeutral = true
                                            offlinePrepFailureNotice = if (offlinePrepInFlight) {
                                                "A download is already in progress."
                                            } else {
                                                "Download selection changed while checking. Review and tap Start again."
                                            }
                                            CaltopoClient.ShowToast(offlinePrepFailureNotice!!)
                                        }
                                    } catch (e: CancellationException) { throw e }
                                    catch (e: Exception) {
                                        offlinePrepFailureNoticeNeutral = false
                                        offlinePrepFailureNotice = e.message ?: "Download preparation failed. Try again."
                                        CaltopoClient.ShowToast(offlinePrepFailureNotice!!)
                                    } finally {
                                        offlinePrepStartChecking = false
                                        offlinePrepRetryJob = null
                                    }
                                }
                            },
                            enabled = !offlinePrepInFlight && !offlinePrepAolCatalogChecking && !offlinePrepStartChecking && (offlinePrepIncludeUsgsScannedTopo || offlinePrepIncludeUsfsTopo || offlinePrepIncludeContours || offlinePrepIncludeDem || offlinePrepIncludeAol) && offlinePrepEstimate.ready &&
                                (offlinePrepMapBounds() != null || selectedBoundary != null)
                        ) { Text(if(offlinePrepProgress.phase.startsWith("Failed") || offlinePrepProgress.phase == "Complete with failures") "Retry" else "Start") }
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            if (offlinePrepInFlight) {
                                // Hide only: the download keeps running in the background.
                                showOfflinePrepDialog = false
                            } else {
                                offlinePrepAutoCloseJob?.cancel()
                                offlinePrepAutoCloseJob = null
                                offlinePrepRetryJob?.cancel()
                                offlinePrepCancelRequested = false
                                showOfflinePrepDialog = false
                            }
                        }
                    ) {
                        Text(if (offlinePrepInFlight) OfflinePrepProgressText.HIDE_LABEL else "Close")
                    }
                }
            )
        }

        if(showOfflinePrepDialog && !isInsetMode && offlinePrepFailureNotice!=null) {
            AlertDialog(
                onDismissRequest={ offlinePrepFailureNotice=null },
                title={
                    Text(
                        offlinePrepNoticeTitle(offlinePrepFailureNoticeNeutral),
                        color=if(offlinePrepFailureNoticeNeutral) androidx.compose.ui.graphics.Color.Unspecified else MaterialTheme.colorScheme.error
                    )
                },
                text={ Text(offlinePrepFailureNotice.orEmpty()) },
                confirmButton={ TextButton(onClick={ offlinePrepFailureNotice=null }) { Text(if(offlinePrepFailureNoticeNeutral) "OK" else "Review and retry") } }
            )
        }

        Column(
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .then(if (isInsetMode) Modifier else Modifier.navigationBarsPadding())
                .onGloballyPositioned { if (!isInsetMode) btrxAttributionTopInRoot = it.positionInRoot().y }
                .padding(if (isInsetMode) 3.dp else 6.dp)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.80f))
                .padding(horizontal = 4.dp, vertical = 2.dp)
        ) {
            if (baseLayer == BaseLayerOption.Imagery) {
                Text("Powered by Esri", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.clickable { uriHandler.openUri("https://www.esri.com/") })
            }
            Text(
                text = mapPaneAttributionText(contourOverlayEnabled, baseLayer, imagerySources).removePrefix("Powered by Esri · "),
                fontSize = 10.sp,
                lineHeight = 12.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.clickable {
                    uriHandler.openUri(
                        when (baseLayer) {
                            BaseLayerOption.Imagery -> EsriImageryAttribution.SOURCE_URL
                            BaseLayerOption.UsgsScannedTopo ->
                                "https://www.usgs.gov/programs/national-geospatial-program/historical-topographic-maps"
                            BaseLayerOption.UsfsTopo ->
                                "https://basemap.nationalmap.gov/arcgis/rest/services/USGSTopo/MapServer"
                            BaseLayerOption.OpenStreetMap ->
                                "https://www.openstreetmap.org/copyright"
                        }
                    )
                }
            )
        }
    }
}

/** Quiet "no Drone Pod reports" copy. Hidden while RC-39 says those banners are the Ignore mode, not a dead pod. */
private fun btrxQuietReportLine(line: String): Boolean {
    val text = line.lowercase()
    return "no drone pod report" in text || "no reports from the drone" in text ||
        ("no reports" in text && "drone pod" in text)
}

private fun BoundingBox.containsLocation(location: Location): Boolean {
    val minLat = minOf(latNorth, latSouth)
    val maxLat = maxOf(latNorth, latSouth)
    val minLon = minOf(lonWest, lonEast)
    val maxLon = maxOf(lonWest, lonEast)
    return location.latitude in minLat..maxLat && location.longitude in minLon..maxLon
}

private fun locationAgeMs(location: Location, nowMs: Long): Long {
    val locationTimeMs = location.time
    return if (locationTimeMs > 0L) {
        (nowMs - locationTimeMs).coerceAtLeast(0L)
    } else {
        Long.MAX_VALUE
    }
}

private fun nearestDistanceMeters(dronePoint: DroneMapPoint, artifactPoints: List<GeoPoint>): Double? {
    if (artifactPoints.isEmpty()) return null
    var best = Double.POSITIVE_INFINITY
    val result = FloatArray(1)
    for (artifactPoint in artifactPoints) {
        Location.distanceBetween(
            dronePoint.lat,
            dronePoint.lng,
            artifactPoint.latitude,
            artifactPoint.longitude,
            result
        )
        if (result[0].isFinite()) {
            best = minOf(best, result[0].toDouble())
        }
    }
    return if (best.isFinite()) best else null
}

private fun nearestLocalTrackTailDistanceMeters(
    dronePoint: DroneMapPoint,
    tracksByMappedId: Map<String, List<LocalTrackPoint>>
): Double? {
    var best: Double? = null
    tracksByMappedId.values.forEach { points ->
        val tail = points.lastOrNull() ?: return@forEach
        val result = FloatArray(1)
        Location.distanceBetween(
            dronePoint.lat,
            dronePoint.lng,
            tail.lat,
            tail.lng,
            result
        )
        if (result[0].isFinite()) {
            val value = result[0].toDouble()
            best = if (best == null) value else minOf(best!!, value)
        }
    }
    return best
}
