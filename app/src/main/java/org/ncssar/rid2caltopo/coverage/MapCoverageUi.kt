package org.ncssar.rid2caltopo.coverage

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import kotlin.math.cos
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
fun MapCoverageSettingsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    remember { MapCoverageRuntime.noteContext(context); MapCoverageRuntime.ensureStarted(context); true }
    val settings by MapCoverageRuntime.settings.collectAsState()
    val sei by MapCoverageRuntime.seiAvailable.collectAsState()
    var confirmReset by remember { mutableStateOf(false) }
    var pitchText by remember { mutableStateOf(formatDeg(settings.pitchGateDegrees)) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Coverage") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Coverage", modifier = Modifier.weight(1f))
                    Switch(
                        checked = settings.enabled && sei,
                        enabled = sei || settings.enabled,
                        onCheckedChange = { MapCoverageRuntime.setEnabled(it) },
                    )
                }
                val status by MapCoverageRuntime.status.collectAsState()
                Text(
                    when {
                        !sei -> "Coverage needs SEI telemetry from the drone's video stream."
                        settings.enabled -> "Status: ${status ?: "Waiting for drone telemetry"}"
                        else -> "Coverage is off."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.width(8.dp))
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Bidirectional requirement", modifier = Modifier.weight(1f))
                    Switch(checked = settings.bidirectional, onCheckedChange = { MapCoverageRuntime.setBidirectional(it) })
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = { TextButton(onClick = { confirmReset = true }) { Text("Reset…") } },
    )
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Reset coverage?") },
            text = { Text("All recorded coverage for this incident is deleted.") },
            confirmButton = {
                TextButton(onClick = { MapCoverageRuntime.reset(); confirmReset = false }) { Text("Reset") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancel") } },
        )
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
