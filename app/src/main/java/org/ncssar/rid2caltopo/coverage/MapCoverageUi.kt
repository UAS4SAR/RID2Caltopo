package org.ncssar.rid2caltopo.coverage

import android.content.Intent
import android.graphics.Canvas
import androidx.core.content.FileProvider
import android.graphics.Paint
import android.graphics.Point
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.launch

// Map coverage Phase 1 UI helpers for Android. Nothing here touches MapPane.kt; see the hook spec
// for the two MapPane.kt call sites. No coordinates are logged.

/** Dialog open state lives outside the DropdownMenu, which leaves composition when it closes. */
object MapCoverageDialogState {
    val open = mutableStateOf(false)
}

/**
 * Gear menu item (placed in MapPaneMenus.kt). Opens the Coverage dialog, which is hosted by
 * [MapCoverageDialogHost] outside the menu so closing the menu does not dismiss the dialog.
 */
@Composable
fun MapCoverageGearMenuItem(onMenuDismiss: () -> Unit) {
    val context = LocalContext.current
    remember { MapCoverageRuntime.noteContext(context); MapCoverageRuntime.ensureStarted(context); true }
    DropdownMenuItem(
        text = { Text("Coverage…") },
        onClick = { MapCoverageDialogState.open.value = true; onMenuDismiss() },
    )
}

/** Host placed beside the gear menu, outside the DropdownMenu (MapPaneMenus.kt). */
@Composable
fun MapCoverageDialogHost() {
    if (MapCoverageDialogState.open.value) {
        MapCoverageSettingsDialog(onDismiss = { MapCoverageDialogState.open.value = false })
    }
}

/** Coverage dialog: on/off toggle (disabled without SEI), pitch gate, bidirectional, Reset with confirmation. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun MapCoverageSettingsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    remember { MapCoverageRuntime.noteContext(context); MapCoverageRuntime.ensureStarted(context); true }
    val settings by MapCoverageRuntime.settings.collectAsState()
    val sei by MapCoverageRuntime.seiAvailable.collectAsState()
    var confirmReset by remember { mutableStateOf(false) }
    // Reset Coverage (both Visual and IR) vs Reset {mode} coverage (selected mode only).
    var resetAllModes by remember { mutableStateOf(false) }
    // Restore Coverage (all archives, all modes) vs Restore {mode} coverage (archives with the selected mode, that mode only).
    var restoreModeOnly by remember { mutableStateOf(false) }
    var showRestore by remember { mutableStateOf(false) }
    var restoreEntries by remember { mutableStateOf<List<MapCoverageArchiveEntry>>(emptyList()) }
    var pendingRestore by remember { mutableStateOf<MapCoverageArchiveEntry?>(null) }
    var archivesVersion by remember { mutableStateOf(0) }
    var pitchText by remember { mutableStateOf(formatDeg(settings.pitchGateDegrees)) }
    val revision by MapCoverageRuntime.revision.collectAsState()
    val archiveSummary by MapCoverageRuntime.archiveSummary.collectAsState()
    var actionMessage by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // Progress text for non-publish actions (publish progress comes from MapCoverageRuntime.publishStatus).
    var busyLabel by remember { mutableStateOf<String?>(null) }
    var archiveCount by remember { mutableStateOf(0) }
    val uiScope = rememberCoroutineScope()
    LaunchedEffect(revision, archiveSummary, archivesVersion) {
        val list = MapCoverageRuntime.listArchivesNow()
        archiveCount = list.size
        restoreEntries = list
    }
    fun doRestore(entry: MapCoverageArchiveEntry, merge: Boolean = false, modeFilter: CoverageSensorMode? = null) {
        busy = true
        busyLabel = "Restoring coverage…"
        uiScope.launch {
            val res = MapCoverageRuntime.restoreNow(entry, merge, modeFilter)
            busy = false
            actionMessage = res.fold(
                onSuccess = { e -> (if (merge) "Merged " else "Restored ") + "${MapCoverageRuntime.archiveLabel(e)}." },
                onFailure = { err -> "Restore failed: ${err.message ?: "unknown error"}" },
            )
        }
    }
    val cellCount = remember(revision) { MapCoverageRuntime.controller.grid.count }
    val anyModeCells = remember(revision) { CoverageSensorMode.entries.sumOf { MapCoverageRuntime.controller.cellCount(it) } }
    val selectedMode = remember(revision) { MapCoverageRuntime.controller.selectedMode }
    val visualCount = remember(revision) { MapCoverageRuntime.controller.cellCount(CoverageSensorMode.VISUAL) }
    val irCount = remember(revision) { MapCoverageRuntime.controller.cellCount(CoverageSensorMode.IR) }
    val modeArchiveCount = remember(revision, archiveSummary, archivesVersion, selectedMode) {
        restoreEntries.count { selectedMode in MapCoverageRuntime.archiveModes(it) }
    }
    val unarchived = remember(revision, archiveSummary) { MapCoverageRuntime.controller.hasUnarchivedChanges }
    val anyUnarchived = remember(revision, archiveSummary) {
        CoverageSensorMode.entries.any { m ->
            MapCoverageRuntime.controller.cellCount(m) > 0 && MapCoverageRuntime.controller.hasUnarchivedChanges(m)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Coverage") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    CoverageSensorMode.entries.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = selectedMode == m,
                            onClick = { MapCoverageRuntime.selectMode(m); actionMessage = null },
                            shape = SegmentedButtonDefaults.itemShape(index = i, count = CoverageSensorMode.entries.size),
                            enabled = !busy,
                        ) { Text("${m.displayName} (${if (m == CoverageSensorMode.VISUAL) visualCount else irCount})") }
                    }
                }
                Spacer(Modifier.height(6.dp))
                val status by MapCoverageRuntime.status.collectAsState()
                Text(
                    when {
                        !sei -> "Coverage needs SEI telemetry from the drone's video stream."
                        else -> "Status: ${status ?: "Waiting for drone telemetry"}"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                Text("Settings (apply to Visual & IR)", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = pitchText,
                    onValueChange = { v ->
                        pitchText = v
                        v.trim().toDoubleOrNull()?.let { MapCoverageRuntime.setPitchGateDegrees(it) }
                    },
                    label = { Text("Gimbal pitch gate (°, default -20)") },
                    singleLine = true,
                )
                Text("Paints only when the gimbal is at or below this pitch.", style = MaterialTheme.typography.bodySmall)
                val viewDepth = MapCoverageSettings.clampViewDepth(settings.viewDepth)
                val viewDepthPct = Math.round(viewDepth * 100).toInt()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("View Depth", modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = { MapCoverageRuntime.setViewDepth(viewDepth - MapCoverageSettings.VIEW_DEPTH_STEP) },
                        enabled = viewDepth > MapCoverageSettings.MIN_VIEW_DEPTH + 1e-6,
                    ) { Text("−") }
                    Text("$viewDepthPct%", modifier = Modifier.width(48.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    TextButton(
                        onClick = { MapCoverageRuntime.setViewDepth(viewDepth + MapCoverageSettings.VIEW_DEPTH_STEP) },
                        enabled = viewDepth < MapCoverageSettings.MAX_VIEW_DEPTH - 1e-6,
                    ) { Text("+") }
                }
                Text("Lower $viewDepthPct% of camera view is marked as scanned (default 75%).", style = MaterialTheme.typography.bodySmall)
                val minDwell = MapCoverageSettings.clampMinDwell(settings.minDwellSeconds)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Min Dwell", modifier = Modifier.weight(1f))
                    TextButton(
                        onClick = { MapCoverageRuntime.setMinDwellSeconds(Math.round((minDwell - MapCoverageSettings.MIN_DWELL_STEP_S) * 2) / 2.0) },
                        enabled = minDwell > MapCoverageSettings.MIN_MIN_DWELL_S + 1e-6,
                    ) { Text("−") }
                    Text(String.format(java.util.Locale.US, "%.1f s", minDwell), modifier = Modifier.width(48.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    TextButton(
                        onClick = { MapCoverageRuntime.setMinDwellSeconds(Math.round((minDwell + MapCoverageSettings.MIN_DWELL_STEP_S) * 2) / 2.0) },
                        enabled = minDwell < MapCoverageSettings.MAX_MIN_DWELL_S - 1e-6,
                    ) { Text("+") }
                }
                Text(minDwellHelperText(minDwell), style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Bidirectional requirement", modifier = Modifier.weight(1f))
                    Switch(checked = settings.bidirectional, onCheckedChange = { MapCoverageRuntime.setBidirectional(it) })
                }
                Spacer(Modifier.height(8.dp))
                Text("Target Size", style = MaterialTheme.typography.bodyMedium)
                val targetPreset = settings.targetPresetEnum
                val imperialTargets = MapCoverageUnits.imperialPreferred()
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    MapCoverageTargetPreset.entries.forEachIndexed { i, preset ->
                        SegmentedButton(
                            selected = targetPreset == preset,
                            onClick = { MapCoverageRuntime.setTargetPreset(preset) },
                            shape = SegmentedButtonDefaults.itemShape(index = i, count = MapCoverageTargetPreset.entries.size),
                        ) { Text(preset.displayName, style = MaterialTheme.typography.labelSmall) }
                    }
                }
                val activeTargetPpf = if (selectedMode == CoverageSensorMode.IR) settings.requiredIRPixelsPerFoot else settings.requiredPixelsPerFoot
                if (targetPreset == MapCoverageTargetPreset.CUSTOM) {
                    val targetKey = "$selectedMode-$imperialTargets-$targetPreset"
                    var customText by remember(targetKey) {
                        mutableStateOf(MapCoverageTargetUnits.display(activeTargetPpf, imperialTargets).toInt().toString())
                    }
                    OutlinedTextField(
                        value = customText,
                        onValueChange = { v ->
                            customText = v
                            v.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 }?.let {
                                MapCoverageRuntime.setCustomTarget(selectedMode, MapCoverageTargetUnits.toPxPerFoot(it, imperialTargets))
                            }
                        },
                        label = { Text("Custom ${selectedMode.displayName} target (${if (imperialTargets) "px/ft" else "px/m"})") },
                        singleLine = true,
                    )
                }
                Text(
                    "Custom target size applies to the selected " + selectedMode.displayName + " sensor.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Visual: ${MapCoverageTargetUnits.displayText(settings.requiredPixelsPerFoot, imperialTargets)} • " +
                        "IR: ${MapCoverageTargetUnits.displayText(settings.requiredIRPixelsPerFoot, imperialTargets)}",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    coverageArchiveStatus(
                        visualCells = visualCount,
                        irCells = irCount,
                        unarchived = anyUnarchived,
                        snapshots = restoreEntries.size,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            busy = true
                            busyLabel = "Archiving coverage…"
                            actionMessage = null
                            uiScope.launch {
                                val res = MapCoverageRuntime.archiveNow()
                                busy = false
                                actionMessage = res.fold(
                                    onSuccess = { null },
                                    onFailure = { err -> "Archive failed: ${err.message ?: "unknown error"}" },
                                )
                            }
                        },
                        enabled = !busy && anyModeCells > 0,
                        modifier = Modifier.weight(1f),
                    ) { Text("Archive Coverage", maxLines = 2) }
                    OutlinedButton(
                        onClick = {
                            busy = true
                            busyLabel = "Preparing GeoTIFF…"
                            actionMessage = null
                            uiScope.launch {
                                val res = MapCoverageRuntime.preparePublishNow()
                                busy = false
                                res.fold(
                                    onSuccess = { req ->
                                        runCatching {
                                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", req.geoTiffFile)
                                            val intent = Intent(Intent.ACTION_SEND).apply {
                                                type = req.contentType
                                                putExtra(Intent.EXTRA_STREAM, uri)
                                                putExtra(Intent.EXTRA_SUBJECT, req.title)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            context.startActivity(Intent.createChooser(intent, "Publish / Export Coverage GeoTIFF"))
                                        }.onFailure { err ->
                                            actionMessage = "Export failed: ${err.message ?: "cannot share GeoTIFF"}"
                                        }.onSuccess {
                                            actionMessage = "GeoTIFF exported (${(req.byteCount + 1023L) / 1024L} KB, EPSG:3857)."
                                        }
                                    },
                                    onFailure = { err ->
                                        actionMessage = "Publish failed: ${err.message ?: "unknown error"}"
                                    },
                                )
                            }
                        },
                        enabled = !busy && cellCount > 0,
                        modifier = Modifier.weight(1f),
                    ) { Text("Export " + selectedMode.displayName + " GeoTIFF", maxLines = 2) }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { restoreModeOnly = true; pendingRestore = null; showRestore = true },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) { Text("Restore " + selectedMode.displayName + " coverage\u2026", maxLines = 2) }
                    OutlinedButton(
                        onClick = { resetAllModes = false; confirmReset = true },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) { Text("Reset " + selectedMode.displayName + " coverage\u2026", maxLines = 2) }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedButton(
                    onClick = {
                        busy = true
                        busyLabel = null
                        actionMessage = null
                        MapCoverageRuntime.clearPublishStatus()
                        uiScope.launch {
                            val res = MapCoverageRuntime.publishNow()
                            busy = false
                            actionMessage = null
                            archivesVersion++
                        }
                    },
                    enabled = !busy && (cellCount > 0 || modeArchiveCount > 0),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Publish ${selectedMode.displayName} to CalTopo") }
                var bothAvailable by remember { mutableStateOf(false) }
                LaunchedEffect(revision, archiveSummary, archivesVersion) { bothAvailable = MapCoverageRuntime.bothModesAvailableNow() }
                if (bothAvailable) {
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = {
                            busy = true
                            busyLabel = null
                            actionMessage = null
                            MapCoverageRuntime.clearPublishStatus()
                            uiScope.launch {
                                MapCoverageRuntime.publishBothNow()
                                busy = false
                                actionMessage = null
                                archivesVersion++
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Publish Both to CalTopo") }
                }
                val publishStatus by MapCoverageRuntime.publishStatus.collectAsState()
                OutlinedButton(
                    onClick = {
                        busy = true
                        busyLabel = "Removing from CalTopo…"
                        actionMessage = null
                        MapCoverageRuntime.clearPublishStatus()
                        uiScope.launch {
                            val res = MapCoverageRuntime.removeFromCaltopoNow()
                            busy = false
                            actionMessage = res.fold(onSuccess = { null }, onFailure = { err -> err.message ?: "Remove failed." })
                            archivesVersion++
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Remove ${selectedMode.displayName} from CalTopo") }
                // Live progress right under the Publish buttons (like the iOS spinner + status), so it is visible
                // without scrolling to the status line at the bottom of the dialog.
                val livePublishStatus by MapCoverageRuntime.publishStatus.collectAsState()
                if (busy) {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            (if (busyLabel == null) livePublishStatus else null) ?: busyLabel ?: "Working…",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { restoreModeOnly = false; pendingRestore = null; showRestore = true },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) { Text("Restore Coverage\u2026", maxLines = 2) }
                    OutlinedButton(
                        onClick = { resetAllModes = true; confirmReset = true },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) { Text("Reset Coverage\u2026", maxLines = 2) }
                }
                (actionMessage ?: publishStatus ?: archiveSummary)?.let { msg ->
                    Spacer(Modifier.height(4.dp))
                    Text(msg, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
    if (confirmReset) {
        val resetUnarchived = if (resetAllModes) anyUnarchived
            else MapCoverageRuntime.controller.hasUnarchivedChanges && MapCoverageRuntime.controller.grid.count > 0
        val doReset: () -> Unit = { if (resetAllModes) MapCoverageRuntime.resetAllAsync() else MapCoverageRuntime.resetAsync() }
        if (resetUnarchived) {
            AlertDialog(
                onDismissRequest = { confirmReset = false },
                title = { Text(if (resetAllModes) "Reset Coverage\u2026" else "Reset " + selectedMode.displayName + " coverage\u2026") },
                text = {
                    Column {
                        if (resetAllModes) Text("Current coverage for this incident has not been archived yet. Resetting will delete Visual and IR coverage from the map.")
                        else Text("The current ${selectedMode.displayName} coverage for this incident has not been archived yet. Resetting will delete it from the map.")
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = {
                            busy = true
                            busyLabel = "Archiving coverage…"
                            uiScope.launch {
                                val res = MapCoverageRuntime.archiveNow()
                                busy = false
                                res.fold(
                                    onSuccess = { e ->
                                        doReset()
                                        archivesVersion++
                                        actionMessage = "Archived ${e.droneDesignator} and reset coverage."
                                    },
                                    onFailure = { err -> actionMessage = "Archive failed: ${err.message ?: "unknown error"}. Coverage was not reset." },
                                )
                            }
                            confirmReset = false
                        }) { Text("Archive & Reset") }
                        TextButton(onClick = { doReset(); confirmReset = false; actionMessage = "Coverage reset without saving." }) {
                            Text("Discard & Reset")
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
            )
        } else {
            AlertDialog(
                onDismissRequest = { confirmReset = false },
                title = { Text(if (resetAllModes) "Reset Coverage\u2026" else "Reset ${selectedMode.displayName} coverage?") },
                text = { Text(if (resetAllModes) "This will delete all recorded Visual and IR coverage for this incident. Archived coverage can still be restored."
                    else "This will delete all recorded ${selectedMode.displayName} coverage for this incident. Archived coverage can still be restored.") },
                confirmButton = {
                    TextButton(onClick = { doReset(); confirmReset = false }) { Text("Reset") }
                },
                dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
            )
        }
    }
    if (showRestore) {
        val pending = pendingRestore
        if (pending == null) {
            AlertDialog(
                onDismissRequest = { showRestore = false },
                title = { Text(if (restoreModeOnly) "Restore " + selectedMode.displayName + " coverage" else "Restore coverage") },
                text = {
                    val restoreFilter = if (restoreModeOnly) selectedMode else null
                    val shownEntries = restoreEntries.filter { restoreFilter == null || restoreFilter in MapCoverageRuntime.archiveModes(it) }
                    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                        if (shownEntries.isEmpty()) {
                            Text(if (restoreModeOnly) "No archived " + selectedMode.displayName + " coverage for this incident." else "No archived coverage for this incident.")
                        } else {
                            shownEntries.forEach { entry ->
                                TextButton(
                                    onClick = {
                                        if (MapCoverageRuntime.restoreTargetHasCells(entry, restoreFilter)) pendingRestore = entry else { doRestore(entry, modeFilter = restoreFilter); showRestore = false }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(MapCoverageRuntime.archiveLabel(entry), modifier = Modifier.fillMaxWidth()) }
                                HorizontalDivider()
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { showRestore = false }) { Text("Close") } },
            )
        } else {
            AlertDialog(
                onDismissRequest = { pendingRestore = null },
                title = { Text("Merge or replace coverage?") },
                text = {
                    Column {
                        Text("The current coverage already has cells. Merge combines ${MapCoverageRuntime.archiveLabel(pending)} with it; Replace substitutes it.")
                        Spacer(Modifier.height(8.dp))
                        TextButton(onClick = {
                            busy = true
                            busyLabel = "Archiving coverage…"
                            uiScope.launch {
                                val res = MapCoverageRuntime.archiveNow()
                                busy = false
                                res.fold(
                                    onSuccess = { doRestore(pending, modeFilter = if (restoreModeOnly) selectedMode else null); archivesVersion++ },
                                    onFailure = { err -> actionMessage = "Archive failed: ${err.message ?: "unknown error"}. Coverage was not replaced." },
                                )
                            }
                            pendingRestore = null; showRestore = false
                        }) { Text("Archive & Replace") }
                        TextButton(onClick = { doRestore(pending, merge = true, modeFilter = if (restoreModeOnly) selectedMode else null); pendingRestore = null; showRestore = false }) { Text("Merge") }
                        TextButton(onClick = { doRestore(pending, modeFilter = if (restoreModeOnly) selectedMode else null); pendingRestore = null; showRestore = false }) { Text("Replace") }
                    }
                },
                confirmButton = { TextButton(onClick = { pendingRestore = null }) { Text("Cancel") } },
            )
        }
    }
}

private fun formatDeg(v: Double) = if (v == Math.rint(v)) v.toInt().toString() else String.format(java.util.Locale.US, "%.1f", v)

/** Transparent coverage cell overlay. Cells are drawn only while the coverage toggle is on. */
class MapCoverageMapOverlay : Overlay() {
    private val paint = Paint().apply { style = Paint.Style.FILL; isAntiAlias = false }
    private val p0 = Point()
    private val p1 = Point()

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow) return
        val rt = MapCoverageRuntime
        val controller = try { rt.controller } catch (_: Throwable) { return }
        if (!controller.displayVisible) return
        drawCells(canvas, mapView, controller)
        drawStatusPill(canvas, mapView)
    }

    private val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE; textSize = 0f
    }
    private val pillBack = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCC202020.toInt() }

    /** Compact status pill at the bottom centre, shown while coverage is enabled. */
    private fun drawStatusPill(canvas: Canvas, mapView: MapView) {
        val status = MapCoverageRuntime.status.value ?: return
        val d = mapView.resources.displayMetrics.density
        pillText.textSize = 13f * d
        val text = "Coverage: $status"
        val w = pillText.measureText(text)
        val padX = 10f * d; val h = 26f * d
        val cx = mapView.width / 2f
        val bottom = mapView.height - 12f * d
        val rect = android.graphics.RectF(cx - w / 2 - padX, bottom - h, cx + w / 2 + padX, bottom)
        canvas.drawRoundRect(rect, h / 2, h / 2, pillBack)
        val fm = pillText.fontMetrics
        canvas.drawText(text, cx - w / 2, bottom - h / 2 - (fm.ascent + fm.descent) / 2, pillText)
    }

    private fun drawCells(canvas: Canvas, mapView: MapView, controller: MapCoverageController) {
        val grid = controller.grid
        if (!grid.hasOrigin) return
        val size = grid.cellSizeMeters
        val rad = Math.PI / 180
        val earth = 6378137.0
        val latScale = earth * rad
        val lonScale = earth * rad * cos(grid.originLatitude * rad)
        val proj = mapView.projection
        for ((ix, iy, cell) in grid.snapshotCells()) {
            val argb = controller.shadingArgb(cell)
            if (argb ushr 24 == 0) continue
            val x0 = ix * size; val y0 = iy * size
            proj.toPixels(GeoPoint(grid.originLatitude + (y0 + size) / latScale, grid.originLongitude + x0 / lonScale), p0)
            proj.toPixels(GeoPoint(grid.originLatitude + y0 / latScale, grid.originLongitude + (x0 + size) / lonScale), p1)
            if (p1.x < 0 || p0.x > mapView.width || p1.y < 0 || p0.y > mapView.height) continue
            paint.color = argb
            canvas.drawRect(p0.x.toFloat(), p0.y.toFloat(), p1.x.toFloat() + 1f, p1.y.toFloat() + 1f, paint)
            if (controller.settings.bidirectional && !cell.bidirectionalCovered) {
                val w = abs(p1.x - p0.x).toFloat()
                val h = abs(p1.y - p0.y).toFloat()
                val minPx = 14f * mapView.context.resources.displayMetrics.density
                if (w >= minPx && h >= minPx) {
                    val az = MapCoverageDirection.singleDirectionAzimuthDeg(cell.sectorMask)
                    if (az != null) drawArrow(canvas, grid, proj, ix, iy, size, latScale, lonScale, minOf(w, h), az)
                }
            }
        }
    }

    private val arrowHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0x66FFFFFF; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val arrowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = 0x73303030; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val arrowPts = Array(3) { Point() }

    /** Faint arrow centred in the cell, pointing along [azimuthDeg] (clockwise from north), ~55% of the cell width. */
    private fun drawArrow(canvas: Canvas, grid: MapCoverageGrid, proj: org.osmdroid.views.Projection,
                          ix: Int, iy: Int, size: Double, latScale: Double, lonScale: Double, cellPx: Float, azimuthDeg: Double) {
        val cx = (ix + 0.5) * size; val cy = (iy + 0.5) * size
        val half = size * 0.275
        val a = Math.toRadians(azimuthDeg)
        val dx = sin(a); val dy = cos(a)
        fun px(ex: Double, ny: Double, out: Point) =
            proj.toPixels(GeoPoint(grid.originLatitude + ny / latScale, grid.originLongitude + ex / lonScale), out)
        px(cx - dx * half, cy - dy * half, arrowPts[0])
        px(cx + dx * half, cy + dy * half, arrowPts[1])
        // Arrowhead: two short segments back from the tip, +/- 150 degrees.
        val head = half * 0.45
        for ((k, paint) in listOf(arrowHalo, arrowStroke).withIndex()) {
            paint.strokeWidth = cellPx * (if (k == 0) 0.11f else 0.06f)
            val x0 = arrowPts[0].x.toFloat(); val y0 = arrowPts[0].y.toFloat()
            val x1 = arrowPts[1].x.toFloat(); val y1 = arrowPts[1].y.toFloat()
            canvas.drawLine(x0, y0, x1, y1, paint)
            val vx = (x1 - x0); val vy = (y1 - y0)
            val len = hypot(vx, vy)
            if (len <= 0f) continue
            val ux = vx / len; val uy = vy / len
            val hl = (head / size * cellPx)
            for (side in listOf(150.0, -150.0)) {
                val r = Math.toRadians(side)
                val hx = ux * cos(r) - uy * sin(r)
                val hy = ux * sin(r) + uy * cos(r)
                canvas.drawLine(x1, y1, x1 + (hx * hl).toFloat(), y1 + (hy * hl).toFloat(), paint)
            }
        }
    }
}

object MapCoverageOverlayInstaller {
    private val overlays = java.util.WeakHashMap<MapView, MapCoverageMapOverlay>()
    private val watched = java.util.WeakHashMap<MapView, Boolean>()
    private val scope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)

    /** Redraws the map whenever coverage cells, settings or status change, independent of map recomposition. */
    private fun watch(mapView: MapView) {
        if (watched.put(mapView, true) != null) return
        val ref = java.lang.ref.WeakReference(mapView)
        scope.launch {
            kotlinx.coroutines.flow.combine(MapCoverageRuntime.revision, MapCoverageRuntime.status) { r, s -> r to s }
                .collect {
                    val m = ref.get() ?: return@collect
                    sync(m, lastBtrx[m])
                }
        }
    }
    private val lastBtrx = java.util.WeakHashMap<MapView, Overlay>()

    /**
     * Hook 2 (overlay): call in the MapView update block in MapPane.kt, after the BTRX overlay is added.
     * Keeps one coverage overlay below [btrxOverlay] and below every drone marker, camera FOV and
     * drone label overlay, so coverage shading never tints the drone icon, name or telemetry bar.
     * Coverage is moved only when it sits above one of those; otherwise it is left in place (no churn).
     */
    @JvmStatic
    fun sync(mapView: MapView, btrxOverlay: Overlay?) {
        MapCoverageRuntime.noteContext(mapView.context)
        MapCoverageRuntime.ensureStarted(mapView.context)
        watch(mapView)
        if (btrxOverlay != null) lastBtrx[mapView] = btrxOverlay else lastBtrx.remove(mapView)
        val overlay = overlays.getOrPut(mapView) { MapCoverageMapOverlay() }
        val list = mapView.overlays
        val enabled = MapCoverageRuntime.controller.displayVisible
        var index = list.indexOfFirst { it === overlay }
        if (!enabled) {
            if (index >= 0) list.removeAt(index)
            return
        }
        // Lowest overlay that coverage must stay under: BTRX, markers, camera FOV rays, drone labels.
        fun ceiling(): Int = list.indexOfFirst {
            it !== overlay && (
                (btrxOverlay != null && it === btrxOverlay) ||
                    it is org.osmdroid.views.overlay.Marker ||
                    it is org.ncssar.rid2caltopo.video.CameraFovOverlay ||
                    it is org.ncssar.rid2caltopo.video.DroneLabelOverlay
                )
        }
        if (index < 0) {
            val c = ceiling()
            list.add(if (c >= 0) c else list.size, overlay)
        } else {
            val c = ceiling()
            if (c >= 0 && index > c) {
                list.removeAt(index)
                val c2 = ceiling()
                list.add(if (c2 >= 0) c2 else list.size, overlay)
            }
        }
        mapView.postInvalidate()
    }
}

/** Archive & Publish status: active cells of both modes, unarchived state, and snapshot count. */
internal fun coverageArchiveStatus(visualCells: Int, irCells: Int, unarchived: Boolean, snapshots: Int): String {
    fun n(v: Int) = String.format(java.util.Locale.US, "%,d", v)
    val active = when {
        visualCells > 0 && irCells > 0 -> "${n(visualCells)} Visual + ${n(irCells)} IR cells"
        visualCells > 0 -> "${n(visualCells)} Visual cells"
        irCells > 0 -> "${n(irCells)} IR cells"
        else -> "No active cells"
    }
    val state = when {
        visualCells == 0 && irCells == 0 -> ""
        unarchived -> " (unarchived changes)"
        else -> " (up to date)"
    }
    val snaps = if (snapshots > 0) " • $snapshots " + if (snapshots == 1) "snapshot" else "snapshots" else ""
    return active + state + snaps
}

/** Helper text under the Min Dwell knob. */
internal fun minDwellHelperText(minDwellSeconds: Double): String {
    val md = MapCoverageSettings.clampMinDwell(minDwellSeconds)
    return String.format(java.util.Locale.US, "Full credit at %.1f s; darker green up to %.1f s (<0.2 s not scored).", md, 2 * md)
}
