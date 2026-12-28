package org.ncssar.rid2caltopo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.draw.alpha
import org.ncssar.rid2caltopo.btrx.BtrxStaleness
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import org.ncssar.rid2caltopo.btrx.BtrxPopupPlacement
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.QuestionMark
import androidx.compose.material.icons.filled.Tablet
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import org.ncssar.rid2caltopo.ui.theme.RID2CaltopoTheme
import org.ncssar.rid2caltopo.btrx.BtrxBearingSettings
import org.ncssar.rid2caltopo.btrx.BtrxBearingSource
import org.ncssar.rid2caltopo.btrx.BtrxBearingText
import org.ncssar.rid2caltopo.btrx.BtrxBearingView
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodText
import org.ncssar.rid2caltopo.btrx.BtrxIgnoreAllExcept
import org.ncssar.rid2caltopo.btrx.BtrxIgnoreAllPlan
import org.ncssar.rid2caltopo.btrx.BtrxDeviceInfoText
import org.ncssar.rid2caltopo.btrx.BtrxFixQuality
import org.ncssar.rid2caltopo.btrx.BtrxIdentText
import org.ncssar.rid2caltopo.btrx.BtrxIgnoreWarning
import org.ncssar.rid2caltopo.btrx.BtrxPinpoint
import org.ncssar.rid2caltopo.btrx.BtrxOwnSuggestion
import org.ncssar.rid2caltopo.btrx.BtrxRecentSources
import org.ncssar.rid2caltopo.btrx.BtrxManager
import org.ncssar.rid2caltopo.btrx.BtrxPodMuteSync
import org.ncssar.rid2caltopo.btrx.BtrxRc33
import org.ncssar.rid2caltopo.btrx.BtrxRc34
import org.ncssar.rid2caltopo.btrx.BtrxRc39Display
import org.ncssar.rid2caltopo.btrx.BtrxRc35
import org.ncssar.rid2caltopo.btrx.BtrxQuietReason
import org.ncssar.rid2caltopo.btrx.BtrxReadiness
import org.ncssar.rid2caltopo.btrx.BtrxScan
/**
 * Developer Tools > BTRX > "Bearing map layer" (docs/btrx/BEARING-LAYER-spec.md sections
 * 2.4, 3.4, 5.2, 7): where telemetry is shown (no switch, Nov 23), fade time and shape and
 * rotation-confirmation sliders with the live "half strength at m:ss" readout, lost-count and lag lines, and every source's row.
 * Same controls, labels and order as the iPad's DeskPodView bearing section.
 */
@Composable
fun BtrxBearingSection() {
    val on by BtrxManager.bearingOn.collectAsState()
    val settings by BtrxManager.bearingSettings.collectAsState()
    val trace by BtrxManager.bearingLagTrace.collectAsState()
    val snap by BtrxManager.bearing.snapshot.collectAsState()
    val status by BtrxManager.bearing.status.collectAsState()
    val pod by BtrxManager.snapshot.collectAsState()
    // Ken, Nov 23: no on/off; the layer runs while BTRX is enabled and the map shows it while primary.
    Text(BtrxBearingText.LAYER_TITLE, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
    Text(BtrxBearingText.LAYER_HINT, style = MaterialTheme.typography.bodySmall)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(BtrxScan.TITLE, Modifier.weight(1f))
        Switch(checked = pod.activeScanRequested, onCheckedChange = { BtrxManager.setActiveScan(it) })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Searcher filtering", Modifier.weight(1f))
        Switch(checked = BtrxManager.searcherFilteringEnabled(), onCheckedChange = { BtrxManager.setSearcherFiltering(it) })
    }
    Text(
        BtrxScan.EXPLANATION,
        Modifier.horizontalScroll(rememberScrollState()),
        maxLines = 1, softWrap = false, style = MaterialTheme.typography.bodySmall,
    )
    pod.scanWarning?.let { BtrxIgnoreWarningRow(it, onDismiss = { BtrxManager.dismissScanWarning() }) }
    BtrxManager.bearing.lastError?.takeIf { !on }?.let {
        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { BtrxManager.retryBearingLayer() }) { Text(BtrxBearingText.LAYER_RETRY) }
    }

    // Sliders keep a local value while dragging; the layer gets the value on release.
    var minutes by remember(settings.fadeTotalS) { mutableFloatStateOf(settings.fadeMinutes.toFloat()) }
    var shape by remember(settings.fadeShapeP) { mutableFloatStateOf(settings.fadeShapeP) }
    var confirmS by remember(settings.linkConfirmS) { mutableFloatStateOf(settings.linkConfirmS) }
    val draft = BtrxBearingSettings(minutes.roundToInt() * 60f, shape, confirmS)
    Text("${BtrxBearingText.FADE_TIME}: ${BtrxBearingText.minutes(minutes.roundToInt())}")
    Slider(
        value = minutes, onValueChange = { minutes = it }, valueRange = 1f..30f, steps = 28,
        onValueChangeFinished = { BtrxManager.setBearingSettings(draft) },
    )
    Text("${BtrxBearingText.FADE_SHAPE}: ${BtrxBearingSettings.shapeLabel(shape)} (${BtrxBearingText.halfStrength(BtrxManager.bearing.halfStrengthS(draft))})")
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Linear", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = shape, onValueChange = { shape = it }, valueRange = 1f..4f, modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            onValueChangeFinished = { BtrxManager.setBearingSettings(draft) },
        )
        Text("Accelerating", style = MaterialTheme.typography.bodySmall)
    }
    Text("${BtrxBearingText.ROTATION_CONFIRM}: ${BtrxBearingText.seconds(confirmS.roundToInt())}")
    Slider(
        value = confirmS, onValueChange = { confirmS = it }, valueRange = 10f..120f, steps = 21,
        onValueChangeFinished = { BtrxManager.setBearingSettings(draft) },
    )
    Text(
        BtrxBearingText.ROTATION_CONFIRM_HINT,
        Modifier.horizontalScroll(rememberScrollState()),
        maxLines = 1, softWrap = false, style = MaterialTheme.typography.bodySmall,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(BtrxBearingText.LAG_TRACE, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Switch(checked = trace, onCheckedChange = { BtrxManager.setBearingLagTrace(it) })
    }
    BtrxBearingDisplaySettings()
    if (on) status?.line?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    val s = snap
    // Counters also before the first snapshot (no drone pose yet), from the status copy.
    if (on && s == null) status?.stats?.let { st ->
        Text(BtrxBearingText.countsLine(st), style = MaterialTheme.typography.bodySmall)
        Text(BtrxBearingText.clockLine(st), style = MaterialTheme.typography.bodySmall)
    }
    if (on && s != null) {
        Text(BtrxBearingText.countsLine(s.stats), style = MaterialTheme.typography.bodySmall)
        Text(BtrxBearingText.clockLine(s.stats), style = MaterialTheme.typography.bodySmall)
        Text(BtrxBearingText.SOURCES, fontWeight = FontWeight.SemiBold)
        val listed = s.sources.filter { !it.superseded }
        if (listed.isEmpty()) Text(BtrxBearingText.NO_SOURCES, style = MaterialTheme.typography.bodySmall)
        listed.forEach { src ->
            BtrxBearingSourceRow(src, s.tUs, s.focusKey, onShownChange = { shown -> BtrxManager.bearing.setMuted(listOf(src.key), !shown) })
        }
    }
}

/**
 * Nov 20: hide estimates wider than ±N m (2 sigma; the top of the slider = no limit) and hide
 * labels of sources with fewer reports. Same as the iPad.
 */
@Composable
private fun BtrxBearingDisplaySettings() {
    val V = org.ncssar.rid2caltopo.btrx.BtrxBearingView
    val D = org.ncssar.rid2caltopo.btrx.BtrxBearingDisplay
    val d by BtrxManager.bearingDisplay.collectAsState()
    val noLimit = V.sliderFromMaxPm(0)
    var pm by remember(d.maxPlusMinusM) { mutableFloatStateOf(V.sliderFromMaxPm(d.maxPlusMinusM)) }
    var minRpt by remember(d.minReports) { mutableFloatStateOf(d.minReports.toFloat()) }
    fun pmValue(v: Float): Int = V.maxPmFromSlider(v)
    Text("${V.SETTING_MAX_PM}: ${V.maxPlusMinusText(pmValue(pm))}")
    Slider(
        value = pm, onValueChange = { pm = it }, valueRange = D.MIN_PLUS_MINUS_M.toFloat()..noLimit, steps = ((noLimit - D.MIN_PLUS_MINUS_M) / 10f).roundToInt() - 1,
        onValueChangeFinished = { BtrxManager.setBearingDisplay(d.copy(maxPlusMinusM = pmValue(pm))) },
    )
    Text("${V.SETTING_MIN_REPORTS}: ${V.minReportsText(minRpt.roundToInt())}")
    Slider(
        value = minRpt, onValueChange = { minRpt = it }, valueRange = 1f..D.MAX_MIN_REPORTS.toFloat(), steps = D.MAX_MIN_REPORTS - 2,
        onValueChangeFinished = { BtrxManager.setBearingDisplay(d.copy(minReports = minRpt.roundToInt())) },
    )
}

/** Status lines for "Link health" (spec 3.4): reports lost while no app, and the lag stats. */
@Composable
fun BtrxBearingStatusLines() {
    val on by BtrxManager.bearingOn.collectAsState()
    val snap by BtrxManager.bearing.snapshot.collectAsState()
    val status by BtrxManager.bearing.status.collectAsState()
    val st = snap?.stats ?: status?.stats
    if (on && st != null) {
        Text(BtrxBearingText.lostLine(st))
        Text(BtrxBearingText.lagLine(st), style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * Places one map popup (the tap panel at [tapAt], or the inspect card [bottomStart] insets from
 * the bottom-left) with [BtrxPopupPlacement]: inside this host (fill the map), clear of
 * [obstacleInRoot] (the stream PiP, root coordinates), flipped left or up, height capped so the
 * popup scrolls (Ken, Nov 20). The host itself takes no touches.
 */
@Composable
fun BtrxPopupHost(
    obstacleInRoot: androidx.compose.ui.geometry.Rect?,
    modifier: Modifier = Modifier,
    tapAt: androidx.compose.ui.unit.IntOffset? = null,
    bottomStart: Pair<androidx.compose.ui.unit.Dp, androidx.compose.ui.unit.Dp>? = null,
    /** Top of the map attribution strip in root coordinates: popups stay above it (Ken, Nov 23). */
    keepAboveInRoot: Float? = null,
    content: @Composable () -> Unit,
) {
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    androidx.compose.ui.layout.Layout(
        content,
        modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() },
    ) { measurables, c ->
        val w = c.maxWidth
        val fullH = c.maxHeight
        val child = measurables.firstOrNull()
        if (child == null || !c.hasBoundedWidth || !c.hasBoundedHeight) {
            val p = child?.measure(c.copy(minWidth = 0, minHeight = 0))
            return@Layout layout(c.minWidth, c.minHeight) { p?.place(tapAt ?: androidx.compose.ui.unit.IntOffset.Zero) }
        }
        val reserved = keepAboveInRoot?.let { origin.y + fullH - it } ?: 0f
        val h = BtrxPopupPlacement.usableHeight(fullH.toFloat(), reserved).roundToInt()
        val m = 8.dp.toPx()
        val obs = obstacleInRoot?.let { BtrxPopupPlacement.Box(it.left - origin.x, it.top - origin.y, it.right - origin.x, it.bottom - origin.y) }
        fun plan(pw: Float, ph: Float): BtrxPopupPlacement.Plan =
            if (bottomStart != null) BtrxPopupPlacement.atBottomStart(w.toFloat(), h.toFloat(), pw, ph, bottomStart.first.toPx(), BtrxPopupPlacement.bottomAboveReserved(bottomStart.second.toPx(), reserved), obs, m)
            else BtrxPopupPlacement.atPoint(w.toFloat(), h.toFloat(), pw, ph, (tapAt?.x ?: 0).toFloat(), (tapAt?.y ?: 0).toFloat(), obs, m)
        val maxW = (w - 2 * m).toInt().coerceAtLeast(1)
        // Natural size first (intrinsics), so a popup squeezed above the PiP is measured at the capped height.
        val natural = runCatching {
            val nw = child.maxIntrinsicWidth(androidx.compose.ui.unit.Constraints.Infinity).coerceAtMost(maxW)
            nw to child.maxIntrinsicHeight(nw)
        }.getOrNull()
        val cap = natural?.let { plan(it.first.toFloat(), it.second.toFloat()).maxHeight } ?: (h - 2 * m)
        val p = child.measure(androidx.compose.ui.unit.Constraints(maxWidth = maxW, maxHeight = cap.toInt().coerceIn(1, h)))
        val fin = plan(p.width.toFloat(), p.height.toFloat())
        layout(w, fullH) { p.place(fin.x.roundToInt(), fin.y.roundToInt()) }
    }
}

/** Recent sources at the top of the Focus picker and the sources dialog (RC-30). */
@Composable
private fun BtrxRecentList(
    sources: List<BtrxBearingSource>,
    nowUs: Long,
    focusKey: Long,
    onFocus: (BtrxBearingSource) -> Unit,
) {
    val ranked = BtrxRecentSources.list(sources, nowUs)
    // Build 489: keep a remembered order so rows do not jump; Refresh re-sorts by most recent.
    val order = remember { org.ncssar.rid2caltopo.btrx.BtrxRecentOrder() }
    val byKey = ranked.associateBy { it.key }
    var refreshTick by remember { mutableStateOf(0) }
    val recent = (if (refreshTick >= 0) order.merge(ranked.map { it.key }) else emptyList()).mapNotNull { byKey[it] }
    if (recent.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(BtrxBearingText.RECENT, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        TextButton(onClick = { order.requestRefresh(); refreshTick++ }) {
            Text(BtrxRc39Display.REFRESH, style = MaterialTheme.typography.bodySmall)
        }
    }
    recent.forEach { src ->
        val (heard, dim) = BtrxRecentSources.heard(nowUs, src.lastHeardUs)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).alpha(if (dim) 0.55f else 1f)) {
                Text(src.uiName, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                Text(
                    "$heard · ${BtrxBearingText.reports(src.reportsInWindow)}",
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false,
                )
            }
            // Build 492: Focus and Mute are toggles, the same as the sources panel.
            val rowFocused = org.ncssar.rid2caltopo.btrx.BtrxBearingView.keyFocused(src, focusKey)
            TextButton(onClick = { if (rowFocused) BtrxManager.bearing.clearFocus() else onFocus(src) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (rowFocused) BtrxRc39Display.UNFOCUS else BtrxBearingText.FOCUS)
            }
            val sessionMuted = src.key in BtrxManager.bearing.sessionMutedKeys
            TextButton(onClick = {
                if (sessionMuted) BtrxManager.unmuteSession(src)
                BtrxManager.bearing.setMuted(listOf(src.key), !(src.muted || sessionMuted))
            }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (src.muted || sessionMuted) BtrxBearingText.UNMUTE else BtrxBearingText.MUTE_ROW)
            }
        }
    }
}

/**
 * Map status (field test, Nov 13): why the bearing layer draws nothing. Not tappable.
 * RC-33: only the "Bearing layer: …" line, and only when the fail strip does not already
 * cover that cause. Roll, compass, and notice sentences stay on the status chip and sheet.
 */
@Composable
fun BtrxBearingStatusChip(line: String, modifier: Modifier = Modifier) {
    val report by BtrxManager.readiness.collectAsState()
    val shown = BtrxRc33.statusChipLine(line, report.fails.map { it.id }.toSet()) ?: return
    Surface(modifier.widthIn(max = 420.dp), shape = RoundedCornerShape(8.dp), color = Color(0xE6202020), contentColor = Color.White) {
        Text(
            shown, Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** One panel row: swatch, checkbox (checked = shown), display name, "new", class, last heard, reports, RSSI. */
@Composable
fun BtrxBearingSourceRow(src: BtrxBearingSource, nowUs: Long, focusKey: Long = 0L, onShownChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(
            Modifier.size(16.dp).background(Color(0xFF000000.toInt() or src.rgb), RoundedCornerShape(3.dp))
                .border(1.dp, Color.Black.copy(alpha = 0.4f), RoundedCornerShape(3.dp)),
        )
        Checkbox(checked = !src.muted, onCheckedChange = onShownChange)
        Text(src.uiName, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        // Nov 23: a source first heard in the last 10 s is tagged "new".
        if (BtrxStaleness.isNew(src, nowUs)) {
            Text(
                BtrxStaleness.NEW_TAG, color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelSmall,
                maxLines = 1, softWrap = false,
                modifier = Modifier.background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
            )
        }
        // Tags stay on one line and scroll sideways (RC-30). A narrow panel must not wrap one letter per line.
        Column(Modifier.weight(1f)) {
            Text(src.className, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            Text(
                BtrxBearingView.panelHeard(src, nowUs, focusKey) + " · " + BtrxBearingText.reports(src.reportsInWindow) +
                    (src.lastRssiDbm?.let { " · $it dBm" } ?: ""),
                style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            )
            BtrxDeviceInfoLine(src)
            if (src.ownSuspect) {
                Text(
                    BtrxBearingText.OWN_SUSPECT_TAG,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Visible,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                )
            }
        }
    }
}

/**
 * The tap panel (spec 5.2): "BTRX sources here", one row per source in sources_at order,
 * "Mute all" / "Unmute all" for the rows listed, "Done". Rows only show or hide shading.
 * [rows] are keys in tap order; the row content follows the live snapshot.
 */
@Composable
fun BtrxBearingPanel(
    rows: List<Long>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onFocus: (BtrxBearingSource) -> Unit = {},
) {
    val snap by BtrxManager.bearing.snapshot.collectAsState()
    val pod by BtrxManager.snapshot.collectAsState()
    val s = snap ?: return
    val byKey = s.sources.filter { !it.superseded }.associateBy { it.key }
    // Build 495: "Submit clue" per row, only when that source's estimate is drawn (same rule as the source menu).
    val display by BtrxManager.bearingDisplay.collectAsState()
    var askIgnored by remember { mutableStateOf<String?>(null) }
    var pendingDraft by remember { mutableStateOf<org.ncssar.rid2caltopo.btrx.BtrxDeviceClue.Draft?>(null) }
    // Build 490: a row the snapshot drops for a pass keeps its place (last-known copy).
    val pinned = remember { org.ncssar.rid2caltopo.btrx.BtrxPinnedRows() }
    // Build 491: one list, the tapped rows plus the Recent sources.
    val keys = org.ncssar.rid2caltopo.btrx.BtrxSourcesHereOrder.union(rows, BtrxRecentSources.list(s.sources, s.tUs).map { it.key })
    val here = pinned.resolve(keys, byKey).filter { !it.superseded }
    val order = remember { org.ncssar.rid2caltopo.btrx.BtrxSourcesHereOrder() }
    var refreshTick by remember { mutableStateOf(0) }
    val listed = if (refreshTick >= 0) order.arrange(here) else emptyList()
    Surface(modifier.widthIn(max = 420.dp), shape = MaterialTheme.shapes.medium, tonalElevation = 6.dp, shadowElevation = 6.dp) {
        Column(Modifier.padding(12.dp)) {
        // Title and × stay put while the rows scroll (Ken, Nov 23: Done was below the fold).
        BtrxPopupHeader(onDismiss = onDismiss) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(BtrxBearingText.PANEL_TITLE, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                val searcherUi by BtrxManager.searcherState.collectAsState()
                TextButton(onClick = { BtrxManager.searcher.setShowSearchers(!searcherUi.showSearchers) }) {
                    Text("Show searchers (${searcherUi.tier3Count})", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { BtrxManager.sweepLaunchIcp() }) {
                    Text("Sweep launch / ICP", style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { order.requestRefresh(); refreshTick++ }) {
                    Text(BtrxRc39Display.REFRESH, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (listed.isEmpty()) Text(BtrxBearingText.PANEL_ALL_STALE, style = MaterialTheme.typography.bodySmall)
            listed.forEach { src ->
                val presence = BtrxStaleness.presence(src, s.tUs)
                val (heard, _) = BtrxRecentSources.heard(s.tUs, src.lastHeardUs)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.alpha(0.4f + 0.6f * presence)) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(src.uiName, Modifier.weight(1f, fill = false), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            // Build 492: signal strength always shown, right after the name.
                            Text("  " + org.ncssar.rid2caltopo.btrx.BtrxSourcesHereOrder.rssiText(src), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false)
                        }
                        Text(
                            "$heard · ${BtrxBearingText.reports(src.reportsInWindow)}",
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // Build 492: Focus/Unfocus toggle.
                    val rowFocused = org.ncssar.rid2caltopo.btrx.BtrxBearingView.keyFocused(src, s.focusKey)
                    TextButton(onClick = { if (rowFocused) BtrxManager.bearing.clearFocus() else onFocus(src) }) {
                        Text(if (rowFocused) BtrxRc39Display.UNFOCUS else BtrxBearingText.FOCUS, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { BtrxManager.markSearcherSubject(src) }) {
                        Text("Mark Subject", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { BtrxManager.markSearcherTeam(src) }) {
                        Text("Mark Team", style = MaterialTheme.typography.bodySmall)
                    }
                    if (BtrxBearingView.estimateShown(src, display, s.focusKey)) {
                        TextButton(onClick = {
                            val est = src.estimate
                            if (est != null && est.lat.isFinite() && est.lon.isFinite()) {
                                val submitter = org.ncssar.rid2caltopo.btrx.BtrxDeviceClue.submitter
                                if (submitter == null) {
                                    org.ncssar.rid2caltopo.data.CaltopoClient.ShowToast(BtrxRc39Display.CLUE_UNAVAILABLE)
                                } else {
                                    val info = BtrxManager.bearing.deviceInfoFor(src, s.sources)
                                    val text = org.ncssar.rid2caltopo.btrx.BtrxRc477.clueText(
                                        src, info, BtrxManager.bearing.addressChanges(src.key), est.plusMinus2sM,
                                        org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy.formatClueMarkerTime(System.currentTimeMillis()),
                                    )
                                    val draft = org.ncssar.rid2caltopo.btrx.BtrxDeviceClue.Draft(
                                        title = org.ncssar.rid2caltopo.btrx.BtrxRc477.clueTitle(org.ncssar.rid2caltopo.btrx.BtrxRc477.shownLabel(src, info)),
                                        description = org.ncssar.rid2caltopo.btrx.BtrxRc477.clueDescription(text),
                                        lat = est.lat,
                                        lon = est.lon,
                                        ringRadiusM = org.ncssar.rid2caltopo.btrx.BtrxRc477.ringRadiusM(est.plusMinus2sM),
                                        plusMinus2sM = est.plusMinus2sM,
                                        mapLabel = org.ncssar.rid2caltopo.btrx.BtrxRc477.labelName(src, info),
                                    )
                                    when (val result = submitter(draft)) {
                                        is org.ncssar.rid2caltopo.btrx.BtrxDeviceClue.Result.AskIgnored -> {
                                            pendingDraft = draft
                                            askIgnored = result.remoteId
                                        }
                                        else -> onDismiss()
                                    }
                                }
                            }
                        }) { Text(BtrxRc39Display.SUBMIT_CLUE, style = MaterialTheme.typography.bodySmall) }
                    }
                    // Shading hidden reversibly, the same as Mute all / Unmute all.
                    val sessionMuted = src.key in BtrxManager.bearing.sessionMutedKeys
                    TextButton(onClick = {
                        if (sessionMuted) BtrxManager.unmuteSession(src)
                        BtrxManager.bearing.setMuted(listOf(src.key), !(src.muted || sessionMuted))
                    }) {
                        Text(if (src.muted || sessionMuted) BtrxBearingText.UNMUTE else BtrxBearingText.MUTE_ROW, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { BtrxManager.bearing.setMuted(listed.map { it.key }, true) }) { Text(BtrxBearingText.MUTE_ALL) }
                OutlinedButton(onClick = { BtrxManager.bearing.setMuted(listed.map { it.key }, false) }) { Text(BtrxBearingText.UNMUTE_ALL) }
                TextButton(onClick = onDismiss) { Text(BtrxBearingText.DONE) }
            }
        }
        }
    }
    askIgnored?.let { remoteId ->
        AlertDialog(
            onDismissRequest = { askIgnored = null },
            title = { Text(org.ncssar.rid2caltopo.data.IgnoredFlightClue.TITLE) },
            text = { Text(org.ncssar.rid2caltopo.data.IgnoredFlightClue.MESSAGE) },
            confirmButton = {
                TextButton(onClick = {
                    org.ncssar.rid2caltopo.btrx.BtrxDeviceClue.reviewIgnored?.invoke(remoteId)
                    askIgnored = null
                    onDismiss()
                }) { Text(org.ncssar.rid2caltopo.data.IgnoredFlightClue.YES) }
            },
            dismissButton = {
                TextButton(onClick = {
                    val draft = pendingDraft?.copy(keepIgnored = true)
                    askIgnored = null
                    if (draft != null) org.ncssar.rid2caltopo.btrx.BtrxDeviceClue.submitter?.invoke(draft)
                    onDismiss()
                }) { Text(org.ncssar.rid2caltopo.data.IgnoredFlightClue.NO) }
            },
        )
    }
}

/**
 * Popup header: the title, then × at the top right (Ken, Nov 23 watch test). × dismisses the
 * popup only: focus, mutes and ignores stay as they are. Same as the iPad.
 */
@Composable
private fun BtrxPopupHeader(onDismiss: () -> Unit, title: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { title() }
        TextButton(
            onClick = onDismiss,
            modifier = Modifier.semantics { contentDescription = BtrxBearingText.DISMISS },
        ) { Text("×", style = MaterialTheme.typography.titleLarge) }
    }
}

/**
 * "Save as own aircraft": ignored on this device at once, and on the pod by src_id too when
 * the firmware keeps a saved list (the pod then stops reporting it). Shared by the suggestion
 * banner and the Developer Tools rows. Nov 17: the pod save alone left the layer's source
 * not ignored, so the suggestion card stayed up.
 */
fun btrxSaveOwnAircraft(src: BtrxBearingSource) {
    // Build 492: no ignore in the UI. Own aircraft is a reversible Mute, and nothing is sent to the pod.
    BtrxManager.bearing.setMuted(listOf(src.key), true)
}

/** The own-aircraft suggestion answered: recorded (never shown again for this source), then saved when it is ours. */
fun btrxAnswerOwnAircraft(src: BtrxBearingSource, own: Boolean) {
    BtrxManager.bearing.answerOwnSuggestion(src, own)
    if (own) btrxSaveOwnAircraft(src)
}

/**
 * Own-aircraft suggestion (Nov 16 watch test): a source stronger than about -40 dBm for a
 * minute while the drone moved. A suggestion only: nothing is muted until Ken answers, and
 * the layer draws no estimate for it meanwhile. A one-line banner ("QBXFvg (unknown) on the
 * drone?  Own aircraft  Not mine  ×"); × collapses it to a chip, tap the chip to expand.
 * Closes at once on either answer and never comes back for that source. Same as the iPad.
 */
@Composable
fun BtrxOwnAircraftSuggestion(modifier: Modifier = Modifier) {
    val bearing = BtrxManager.bearing
    val snap by bearing.snapshot.collectAsState()
    val answers by bearing.ownAnswers.collectAsState()
    val dismissed by bearing.ownDismissed.collectAsState()
    val bg = Color(0xE6202020)
    val src = snap?.sources?.let { BtrxOwnSuggestion.pick(it, answers, dismissed) } ?: return
    Column(modifier) {
        Surface(modifier.semantics { contentDescription = BtrxBearingText.ownSuggestion(src) + " " + BtrxBearingText.OWN_SUGGEST_WHY },
            shape = RoundedCornerShape(20.dp), color = bg, contentColor = Color.White) {
            Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(BtrxBearingText.ownSuggestion(src), style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    softWrap = false, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 220.dp))
                TextButton(onClick = { btrxAnswerOwnAircraft(src, own = true) }) {
                    Text(BtrxBearingText.OWN_SUGGEST_SAVE, color = Color(0xFF8AB4F8), style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { btrxAnswerOwnAircraft(src, own = false) }) {
                    Text(BtrxBearingText.OWN_SUGGEST_KEEP, color = Color.White, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(
                    onClick = { bearing.dismissOwnSuggestion(src) },
                    modifier = Modifier.semantics { contentDescription = BtrxBearingText.OWN_SUGGEST_COLLAPSE },
                ) { Text("×", color = Color.White) }
            }
        }
    }
}

/** Inspect card of a pinned (triangulated) source: ID/type, estimate and radius, counts, last heard, peak RSSI. */
@Composable
fun BtrxPinnedInspectCard(
    key: Long,
    onFocus: (BtrxBearingSource) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snap by BtrxManager.bearing.snapshot.collectAsState()
    val s = snap ?: return
    val src = s.sources.firstOrNull { it.key == key } ?: return
    Surface(modifier.widthIn(max = 420.dp), shape = MaterialTheme.shapes.medium, tonalElevation = 6.dp, shadowElevation = 6.dp) {
        Column(Modifier.padding(12.dp)) {
        BtrxPopupHeader(onDismiss = onDismiss) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(16.dp).background(Color(0xFF000000.toInt() or src.rgb), RoundedCornerShape(3.dp)))
                Text(BtrxBearingText.PINNED_TITLE, style = MaterialTheme.typography.titleMedium)
            }
        }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BtrxBearingText.inspectLines(src, s.tUs).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text(btrxDeviceKind(src, s.sources), style = MaterialTheme.typography.bodySmall)
            BtrxDeviceInfoLine(src, s.sources)
            BtrxRc35.deviceInfoRows(BtrxManager.bearing.deviceInfoFor(src, s.sources)).forEach { line ->
                Text(line, style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // Build 492: Focus/Unfocus toggle.
                val rowFocused = org.ncssar.rid2caltopo.btrx.BtrxBearingView.keyFocused(src, s.focusKey)
                OutlinedButton(onClick = { if (rowFocused) BtrxManager.bearing.clearFocus() else onFocus(src) }) {
                    Text(if (rowFocused) BtrxRc39Display.UNFOCUS else BtrxBearingText.FOCUS)
                }
                BtrxIgnoreAllExceptButton(src)
                TextButton(onClick = onDismiss) { Text(BtrxBearingText.CLOSE) }
            }
        }
        }
    }
}

/**
 * Map slot composed last among the BTRX overlays (MapPane TopCenter, padding top 48 dp).
 * The signals list sits at the left edge. Focus is set from a list row or a label tap;
 * there is no top-center focus panel. "Mute all except this" stays on the pinned card
 * and in each signals-list row menu.
 */
@Composable
fun BtrxFocusChip(onClear: () -> Unit, modifier: Modifier = Modifier) {
    val snap by BtrxManager.bearing.snapshot.collectAsState()
    val nearby by BtrxManager.nearbyRows.collectAsState()
    val pod by BtrxManager.snapshot.collectAsState()
    val hidden by BtrxManager.signalsHidden.collectAsState()
    val ignores by BtrxManager.ignores.collectAsState()
    val s = snap
    val warning = pod.ignoreWarning
    val scanWarning = pod.scanWarning
    val listen by BtrxManager.listenUi.collectAsState()
    BoxWithConstraints(modifier.fillMaxSize()) {
        val cap = if (maxHeight != androidx.compose.ui.unit.Dp.Infinity) maxHeight * 0.5f else 360.dp
        val phone = maxWidth < BtrxRc35.BREAKPOINT_DP.dp
        val scanGate = org.ncssar.rid2caltopo.btrx.BtrxScanGate.fromSnapshot(pod)
        Row(
            Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            scanGate.hint?.let { hint ->
                Surface(
                    Modifier.padding(start = 4.dp).widthIn(max = 220.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(BtrxRc35.CHIP_IGNORE_RGB),
                    contentColor = Color(BtrxRc35.CHIP_AMBER_RGB),
                ) {
                    Text(
                        hint,
                        Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        val cardSrc = s?.let { snap ->
            listen.cardKey?.let { key -> snap.sources.firstOrNull { it.key == key && !it.superseded } }
        }
        if (s != null && cardSrc != null && org.ncssar.rid2caltopo.btrx.BtrxRc39Display.showAlertStack) {
            val panelMod = if (phone) {
                Modifier.align(Alignment.BottomCenter).padding(start = 8.dp, end = 8.dp, bottom = 8.dp).fillMaxWidth().heightIn(max = 120.dp)
            } else {
                Modifier.align(Alignment.TopEnd).padding(top = 56.dp, end = 8.dp).width(280.dp)
            }
            Box(panelMod) { BtrxNewSignalCard(cardSrc, s, listen) }
        }
        if (s != null && !hidden) {
            BtrxSignalsPanel(
                s, ignores, onClear,
                Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 40.dp).width(320.dp).heightIn(max = cap),
            )
        } else if (s != null && hidden) {
            val listenHidden = if (listen.mode == BtrxRc35.ListenMode.IGNORE) s.sources.map { it.key }.toSet() else emptySet()
            // Build 492: a muted source stays in the Nearby list (its Mute button reads Unmute).
    val hiddenKeys = emptySet<Long>()
            val active = BtrxRc33.rankSignals(s.sources, s.tUs, hiddenKeys).size
            val muted = BtrxRc39Display.mutedCount(ignores, btrxRc33Subjects(s), s.focusKey)
            BtrxSignalsSummaryChip(
                BtrxRc39Display.signalsSummary(active, muted),
                Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 40.dp),
            )
        } else if (s == null) {
            val nearbyWatch = remember { System.nanoTime() }
            LaunchedEffect(nearbyWatch) {
                BtrxManager.setNearbyPanelShown(true, nearbyWatch)
                try {
                    while (true) {
                        delay(1_000)
                        BtrxManager.tickNearbyRows()
                    }
                } finally {
                    BtrxManager.setNearbyPanelShown(false, nearbyWatch)
                }
            }
            if (!hidden) {
                BtrxNearbySignalsPanel(
                    nearby,
                    Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 40.dp).width(320.dp).heightIn(max = cap),
                )
            } else {
                val muted = nearby.count { "muted" in it.tags }
                BtrxSignalsSummaryChip(
                    BtrxRc39Display.signalsSummary(nearby.size - muted, muted),
                    Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 40.dp),
                )
            }
        }
        warning?.let {
            BtrxIgnoreWarningRow(it, onDismiss = { BtrxManager.dismissIgnoreWarning() }, modifier = Modifier.align(Alignment.TopCenter).padding(top = 80.dp))
        }
        scanWarning?.let {
            BtrxIgnoreWarningRow(it, onDismiss = { BtrxManager.dismissScanWarning() }, modifier = Modifier.align(Alignment.TopCenter).padding(top = 120.dp))
        }
        BtrxPinpointDialog()
    }
}

/**
 * One line of advertised name, TX power and appearance. Hidden when the source has none.
 * Scrolls sideways; it does not wrap or ellipsize.
 */
@Composable
private fun BtrxDeviceInfoLine(
    src: BtrxBearingSource,
    sources: List<BtrxBearingSource>? = null,
    color: Color = Color.Unspecified,
) {
    val snap by BtrxManager.bearing.snapshot.collectAsState()
    val list = sources ?: snap?.sources ?: return
    val info = BtrxManager.bearing.deviceInfoFor(src, list) ?: return
    val line = BtrxDeviceInfoText.line(info) ?: return
    Text(
        line, Modifier.horizontalScroll(rememberScrollState()),
        color = color, maxLines = 1, softWrap = false, style = MaterialTheme.typography.bodySmall,
    )
}

/**
 * One orange line under the focus chip and under the Desk Pod filter message, on a dark
 * background so it reads over the map. The text scrolls sideways (one line); "Dismiss" stays put.
 */
@Composable
fun BtrxIgnoreWarningRow(text: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(12.dp), color = Color(0xE6202020), contentColor = Color.White) {
        Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text, Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()), color = Color(0xFFFFA726),
                maxLines = 1, softWrap = false, style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = onDismiss) { Text(BtrxIgnoreWarning.DISMISS, color = Color(0xFF8AB4F8), style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** "Focus on": kinds and makers on the map with counts (tap toggles), "Mute the others", Clear, Done. */
@Composable
private fun BtrxFocusMenu(s: org.ncssar.rid2caltopo.btrx.BtrxBearingSnapshot, onClear: () -> Unit, onDismiss: () -> Unit) {
    val V = org.ncssar.rid2caltopo.btrx.BtrxBearingView
    val f = s.focusFilter
    val options = V.focusOptions(s.sources)
    fun apply(n: org.ncssar.rid2caltopo.btrx.BtrxBearingFocusFilter) = BtrxManager.bearing.setFocusFilter(n)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(V.FOCUS_MENU_TITLE) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                BtrxRecentList(s.sources, s.tUs, s.focusKey) { src ->
                    BtrxManager.bearing.setFocus(src.key)
                    onDismiss()
                }
                if (options.isEmpty()) Text(V.FOCUS_NONE_ON_MAP, style = MaterialTheme.typography.bodySmall)
                val kinds = options.filter { it.isClass }
                val makers = options.filter { !it.isClass }
                if (kinds.isNotEmpty()) Text(V.FOCUS_CLASSES, fontWeight = FontWeight.SemiBold)
                kinds.forEach { o ->
                    val on = f.classMask and (1 shl o.value) != 0
                    Row(Modifier.clickable { apply(f.withClass(o.value)) }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = on, onCheckedChange = { apply(f.withClass(o.value)) })
                        Text("${o.label} (${o.count})")
                    }
                }
                if (makers.isNotEmpty()) Text(V.FOCUS_MAKERS, fontWeight = FontWeight.SemiBold)
                makers.forEach { o ->
                    val on = f.companyId == o.value
                    Row(Modifier.clickable { apply(f.withCompany(o.value)) }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = on, onCheckedChange = { apply(f.withCompany(o.value)) })
                        Text("${o.label} (${o.count})")
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(V.FOCUS_HIDE_OTHERS, Modifier.weight(1f))
                    Switch(checked = f.hideOthers, onCheckedChange = { apply(f.copy(hideOthers = it)) })
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(BtrxBearingText.DONE) } },
        dismissButton = { TextButton(onClick = onClear) { Text(BtrxBearingText.CLEAR_FOCUS) } },
    )
}

/**
 * "Mute all except this": asks first with the count ("Mute 27 other sources?"), then mutes
 * every other tracked source for this session (app mute and STEER_MUTE op 1). Disabled when
 * there is nothing else to mute.
 */
@Composable
fun BtrxIgnoreAllExceptButton(src: BtrxBearingSource, color: Color = Color.Unspecified) {
    val snap by BtrxManager.bearing.snapshot.collectAsState()
    var plan by remember { mutableStateOf<BtrxIgnoreAllPlan?>(null) }
    val s = snap ?: return
    val preview = BtrxIgnoreAllExcept.plan(s.sources, s.tUs, src, emptyList(), null, false)
    TextButton(onClick = { plan = preview }, enabled = preview.count > 0) {
        Text(BtrxBearingText.IGNORE_ALL_EXCEPT, color = if (preview.count > 0) color else Color.Gray, style = MaterialTheme.typography.bodySmall)
    }
    plan?.let { p ->
        AlertDialog(
            onDismissRequest = { plan = null },
            title = { Text(BtrxBearingText.ignoreAllTitle(p.count)) },
            text = { Text(BtrxBearingText.ignoreAllDetail(p)) },
            confirmButton = { TextButton(onClick = { plan = null; BtrxManager.ignoreAllExcept(p) }) { Text(BtrxBearingText.IGNORE_ALL_CONFIRM) } },
            dismissButton = { TextButton(onClick = { plan = null }) { Text(BtrxBearingText.CANCEL) } },
        )
    }
}

private fun btrxCategoryIcon(key: org.ncssar.rid2caltopo.btrx.BtrxRc477.Icon): ImageVector = when (key) {
    org.ncssar.rid2caltopo.btrx.BtrxRc477.Icon.PHONE -> Icons.Filled.PhoneAndroid
    org.ncssar.rid2caltopo.btrx.BtrxRc477.Icon.TABLET -> Icons.Filled.Tablet
    org.ncssar.rid2caltopo.btrx.BtrxRc477.Icon.WATCH -> Icons.Filled.Watch
    org.ncssar.rid2caltopo.btrx.BtrxRc477.Icon.HEARING -> Icons.Filled.Hearing
    org.ncssar.rid2caltopo.btrx.BtrxRc477.Icon.EARPHONES -> Icons.Filled.Headphones
    org.ncssar.rid2caltopo.btrx.BtrxRc477.Icon.UNKNOWN -> Icons.Filled.QuestionMark
}

private fun btrxDeviceKind(src: BtrxBearingSource, sources: List<BtrxBearingSource>): String {
    val info = BtrxManager.bearing.deviceInfoFor(src, sources)
    return BtrxRc34.deviceKind(BtrxRc34.profile(src, info))
}

private fun btrxFocusLine(
    s: org.ncssar.rid2caltopo.btrx.BtrxBearingSnapshot,
    pod: org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.Snapshot,
    listen: BtrxRc35.ListenUi,
): BtrxRc35.WhereNext? {
    if (listen.mode == BtrxRc35.ListenMode.IGNORE) return null
    val src = BtrxBearingView.focusedSource(s.sources, s.focusKey) ?: return null
    val health = pod.dronePodHealth
    val (desk, drone, reportsIgnored) = org.ncssar.rid2caltopo.btrx.BtrxRc39Display.fromSnapshot(
        pod,
        listen.mode == BtrxRc35.ListenMode.IGNORE,
    )
    val reason = BtrxQuietReason.fromSnapshots(
        s.sources, s.focusKey,
        android.os.SystemClock.elapsedRealtimeNanos() / 1000L, System.currentTimeMillis(),
        pod.lastPairedHeardMs,
        health?.let { it.health.advPerSPort + it.health.advPerSStbd },
        health?.arrivalMs,
        BtrxManager.bearing.ignoredByAll.value.isNotEmpty(),
        deskConnected = desk,
        droneConnected = drone,
        reportsIgnored = reportsIgnored,
    )
    val classic = BtrxRc34.focusLine(
        src, s.sources, BtrxManager.bearing.latestYawTrueDeg, s.tUs,
        BtrxRc34.priorityQuiet(reason, desk, drone, reportsIgnored),
    )
    return BtrxRc35.whereNext(classic, listen.imuTrusted, listen.trends[src.srcId] ?: BtrxRc35.Trend.UNKNOWN, src.lastRssiDbm)
}

private fun btrxRc33Subjects(
    s: org.ncssar.rid2caltopo.btrx.BtrxBearingSnapshot,
): List<BtrxRc33.Subject> = s.sources.map { source ->
    val info = BtrxManager.bearing.deviceInfoFor(source, s.sources)
    BtrxRc33.subject(
        source, source.key == s.focusKey,
        BtrxRc33.Advertised(
            name = info?.name,
            serviceIds = info?.serviceData?.map { it.uuid16 }?.toSet() ?: emptySet(),
            appearance = info?.appearance,
        ),
    )
}

private fun btrxRc33HiddenKeys(
    s: org.ncssar.rid2caltopo.btrx.BtrxBearingSnapshot,
    ignores: BtrxRc33.IgnoreState,
): Set<Long> = BtrxRc33.decide(btrxRc33Subjects(s), ignores, s.focusKey).hideKeys

/** Not snapshot state: mutating it during composition does not schedule another frame. */
private class Rc40OrderHolder {
    var order = BtrxRc39Display.SignalsOrder(emptyList())
    var refresh = false
}

@Composable
private fun BtrxSignalsPanel(
    s: org.ncssar.rid2caltopo.btrx.BtrxBearingSnapshot,
    ignores: BtrxRc33.IgnoreState,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pod by BtrxManager.snapshot.collectAsState()
    val orderHolder = remember { Rc40OrderHolder() }
    var tick by remember { mutableStateOf(0) }
    var hideMenu by remember { mutableStateOf(false) }
    var pinpointPicker by remember { mutableStateOf(false) }
    LaunchedEffect(hideMenu) { BtrxManager.setMuteMenuOpen(hideMenu) }
    val bulk = BtrxManager.signalsBulkSummary(s, ignores)
    val listen by BtrxManager.listenUi.collectAsState()
    val trackAlias by BtrxManager.trackAlias.collectAsState()
    val listenHidden = if (listen.mode == BtrxRc35.ListenMode.IGNORE) s.sources.map { it.key }.toSet() else emptySet()
    // Build 492: a muted source stays in the Nearby list (its Mute button reads Unmute).
    val hiddenKeys = emptySet<Long>()
    val deviceInfo = s.sources.associate { it.key to BtrxManager.bearing.deviceInfoFor(it, s.sources) }
    val categories = s.sources.associate { it.key to org.ncssar.rid2caltopo.btrx.BtrxRc477.categoryOf(it, deviceInfo[it.key]) }
    val ranked = BtrxRc33.rankSignals(s.sources, s.tUs, hiddenKeys, categories)
    val currentIds = ranked.map { it.key }
    orderHolder.order = orderHolder.order.retarget(trackAlias)
    val merged = if (tick >= 0 && orderHolder.refresh) {
        orderHolder.refresh = false
        orderHolder.order.refresh(currentIds)
    } else {
        orderHolder.order.merge(currentIds)
    }
    orderHolder.order = merged
    val currentSet = currentIds.toHashSet()
    val byKey = s.sources.associateBy { it.key }
    val listed = orderHolder.order.keys.mapNotNull { byKey[it] }
    val strongest = if (listen.mode == BtrxRc35.ListenMode.IGNORE) null else BtrxRc33.strongestKey(listed, s.tUs)
    val focused = org.ncssar.rid2caltopo.btrx.BtrxBearingView.focusedSource(s.sources, s.focusKey)
    var ignoreAll by remember { mutableStateOf<org.ncssar.rid2caltopo.btrx.BtrxBearingSource?>(null) }
    // A row-body tap opens the same source actions (Mute / Focus / Query Details / Submit clue) as a map label tap.
    var rowActions by remember { mutableStateOf<Long?>(null) }
    // Hoisted above LazyColumn so 1 Hz list updates never drop an open ⋯ menu.
    var rowMenuKey by remember { mutableStateOf<Long?>(null) }
    BoxWithConstraints(modifier) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = Color(0xE6202020), contentColor = Color.White) {
        Column(Modifier.padding(8.dp).fillMaxWidth().heightIn(max = maxHeight)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(BtrxRc33.nearbyTitle(listed.size), Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                val searcherChip by BtrxManager.searcherState.collectAsState()
                Text("Searchers (${searcherChip.tier3Count})", style = MaterialTheme.typography.labelSmall)
                BtrxRc39Display.refreshHint(orderHolder.order.heldNew(currentIds))?.let { hint ->
                    Text(hint, color = Color(0xFFB0BEC5), style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                }
                TextButton(onClick = { orderHolder.refresh = true; tick++ }) {
                    Text(BtrxRc39Display.REFRESH, color = Color.White, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { BtrxManager.setSignalsHidden(true, null) }) { Text("×", color = Color.White) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { pinpointPicker = true }) {
                    Text(BtrxRc33.PINPOINT, color = Color(0xFF8AB4F8), style = MaterialTheme.typography.bodySmall)
                }
                Box {
                    TextButton(onClick = { hideMenu = true }) { Text(BtrxRc33.HIDE_MENU, color = Color(0xFF8AB4F8), style = MaterialTheme.typography.bodySmall) }
                    DropdownMenu(expanded = hideMenu, onDismissRequest = { hideMenu = false }) {
                        BtrxRc33.PRESETS.forEach { rule ->
                            DropdownMenuItem(
                                text = { Text(rule.label) },
                                trailingIcon = { if (rule.id in ignores.rules) Text("✓") },
                                onClick = { BtrxManager.toggleIgnoreRule(rule.id) },
                            )
                        }
                    }
                }
            }
            bulk.text?.let { line ->
                Text(
                    line,
                    Modifier.fillMaxWidth().clickable { hideMenu = true }.padding(vertical = 2.dp),
                    color = Color(0xFF8AB4F8),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            val focusSrc = focused
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                if (focusSrc != null) {
                    item(key = "focus-line") {
                        btrxFocusLine(s, pod, listen)?.let { where ->
                            Text(
                                where.primary,
                                style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis,
                            )
                            where.secondary?.let { secondary ->
                                Text(secondary, color = Color(0xFFB0BEC5), style = MaterialTheme.typography.labelSmall, maxLines = 2)
                            }
                        }
                    }
                }
                items(listed, key = { it.key }) { src ->
                    val dim = BtrxRc39Display.rowStale(src.key, currentSet, BtrxRc34.ageMs(s.tUs, src.lastHeardUs))
                    val rc35Trend = listen.trends[src.srcId] ?: BtrxRc35.Trend.UNKNOWN
                    val category = categories[src.key] ?: org.ncssar.rid2caltopo.btrx.BtrxCategory.UNKNOWN
                    val priorityRow = org.ncssar.rid2caltopo.btrx.BtrxRc477.highlighted(category)
                    val rowFocused = org.ncssar.rid2caltopo.btrx.BtrxBearingView.keyFocused(src, s.focusKey)
                    Column(Modifier.fillMaxWidth().alpha(if (dim) 0.55f else 1f)) {
                        Row(
                            Modifier.fillMaxWidth().height(IntrinsicSize.Min).clickable {
                                BtrxManager.logDebug("BBUI tap id=btrx_nearby_row")
                                rowActions = src.key
                            },
                            verticalAlignment = Alignment.Top,
                        ) {
                            if (priorityRow) {
                                Box(Modifier.padding(end = 4.dp).width(3.dp).fillMaxHeight().background(Color(0xFFFFC107)))
                            }
                            Box(Modifier.padding(top = 3.dp).size(12.dp).background(Color(0xFF000000.toInt() or src.rgb), RoundedCornerShape(2.dp)))
                            Column(Modifier.weight(1f).padding(start = 6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    BtrxTrendMark(rc35Trend)
                                    Icon(
                                        btrxCategoryIcon(org.ncssar.rid2caltopo.btrx.BtrxRc477.iconKey(category)),
                                        contentDescription = null,
                                        Modifier.padding(end = 4.dp).size(14.dp),
                                        tint = Color.White,
                                    )
                                    Text(
                                        org.ncssar.rid2caltopo.btrx.BtrxRc477.shownLabel(src, deviceInfo[src.key]),
                                        Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (priorityRow) FontWeight.SemiBold else FontWeight.Normal,
                                    )
                                    if (src.key == strongest) {
                                        Text(
                                            BtrxRc33.STRONGEST,
                                            Modifier.padding(start = 4.dp).background(Color(0xFF1565C0), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                                            style = MaterialTheme.typography.labelSmall, maxLines = 1,
                                        )
                                    }
                                }
                                Text(
                                    btrxDeviceKind(src, s.sources),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                                Text(
                                    BtrxRc33.rssiText(src.lastRssiDbm) + " · " + BtrxRc33.heardAgo(BtrxRc33.heardSeconds(s.tUs, src.lastHeardUs)),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                                if (focused != null && src.key == focused.key) {
                                    val rays = BtrxRc35.EllipseBook.rays(src.srcId)
                                    Text(
                                        BtrxFixQuality.line(
                                            effectiveReports = src.effectiveReports.toDouble(),
                                            bearingSpreadDeg = BtrxFixQuality.spreadDeg(rays),
                                            gatedFraction = BtrxFixQuality.gatedFraction(src.reportsUsed, src.reportsIn),
                                            headingAgeS = BtrxManager.bearing.headingAgeS()?.toDouble(),
                                            rays = rays.size,
                                            pm2sM = BtrxFixQuality.pm2sM(src.estimate),
                                            headingSource = listen.headingSrc,
                                        ),
                                        color = Color(0xFFB0BEC5),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                            val sessionMuted = src.key in BtrxManager.bearing.sessionMutedKeys
                            // Build 492: reversible Mute/Unmute, the same as the sources panel.
                            TextButton(onClick = {
                                if (sessionMuted) { BtrxManager.unmuteSession(src); BtrxManager.bearing.setMuted(listOf(src.key), false) }
                                else if (src.muted) BtrxManager.bearing.setMuted(listOf(src.key), false)
                                else { BtrxManager.bearing.setMuted(listOf(src.key), true); BtrxManager.ignoreSignalRow(src, s.sources) }
                            }) {
                                Text(if (src.muted || sessionMuted) BtrxBearingText.UNMUTE else BtrxRc39Display.MUTE, color = Color(0xFF8AB4F8), style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = {
                                if (rowFocused) onClear() else BtrxManager.bearing.setFocus(src.key)
                            }) {
                                Text(if (rowFocused) BtrxRc39Display.UNFOCUS else BtrxRc39Display.FOCUS, color = Color(0xFF8AB4F8), style = MaterialTheme.typography.bodySmall)
                            }
                            Box {
                                TextButton(
                                    onClick = { rowMenuKey = src.key },
                                    modifier = Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp),
                                ) {
                                    Text("⋯", color = Color.White, style = MaterialTheme.typography.titleMedium)
                                }
                                DropdownMenu(expanded = rowMenuKey == src.key, onDismissRequest = { rowMenuKey = null }) {
                                    DropdownMenuItem(
                                        text = { Text(BtrxRc33.PINPOINT_THIS) },
                                        enabled = src.srcId != 0,
                                        onClick = { rowMenuKey = null; openPinpointRow(src.key, src.srcId) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(BtrxBearingText.IGNORE_ALL_EXCEPT) },
                                        onClick = { rowMenuKey = null; ignoreAll = src },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }
    val ignoreTarget = ignoreAll
    if (ignoreTarget != null) {
        val plan = BtrxIgnoreAllExcept.plan(s.sources, s.tUs, ignoreTarget, emptyList(), null, false)
        AlertDialog(
            onDismissRequest = { ignoreAll = null },
            title = { Text(BtrxBearingText.ignoreAllTitle(plan.count)) },
            text = { Text(BtrxBearingText.ignoreAllDetail(plan)) },
            confirmButton = {
                TextButton(onClick = { ignoreAll = null; BtrxManager.ignoreAllExcept(plan) }, enabled = plan.count > 0) {
                    Text(BtrxBearingText.IGNORE_ALL_CONFIRM)
                }
            },
            dismissButton = { TextButton(onClick = { ignoreAll = null }) { Text(BtrxBearingText.CANCEL) } },
        )
    }
    if (pinpointPicker) {
        BtrxPinpointPicker(
            onDismiss = { pinpointPicker = false },
            onPick = { row ->
                pinpointPicker = false
                openPinpointRow(row.key, row.srcId)
            },
        )
    }
    rowActions?.let { key ->
        BtrxSourceActionsSheet(sourceKey = key.toString(), onDismiss = { rowActions = null })
    }
}

@Composable
private fun BtrxSignalsSummaryChip(text: String, modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(16.dp), color = Color(0xE6202020), contentColor = Color.White) {
        Text(
            text,
            Modifier.clickable { BtrxManager.setSignalsHidden(false, "summary") }.padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/**
 * Nearby Signals with no bearing view. Rows are [BtrxManager.nearbyRows]. Mute and Focus need a
 * bearing source, so they are omitted. Pinpoint uses the src id from SRC_REPORT.
 */
@Composable
private fun BtrxNearbySignalsPanel(rows: List<BtrxPinpoint.PickerRow>, modifier: Modifier = Modifier) {
    var pinpointPicker by remember { mutableStateOf(false) }
    BoxWithConstraints(modifier) {
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = Color(0xE6202020), contentColor = Color.White) {
            Column(Modifier.padding(8.dp).fillMaxWidth().heightIn(max = maxHeight)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(BtrxRc33.nearbyTitle(rows.size), Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                    val heldNew by BtrxManager.nearbyHeldNew.collectAsState()
                    BtrxRc39Display.refreshHint(heldNew)?.let { hint ->
                        Text(hint, color = Color(0xFFB0BEC5), style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                    }
                    TextButton(onClick = { BtrxManager.refreshNearbyRows() }) {
                        Text(BtrxRc39Display.REFRESH, color = Color.White, style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { BtrxManager.setSignalsHidden(true, null) }) { Text("×", color = Color.White) }
                }
                TextButton(onClick = { pinpointPicker = true }) {
                    Text(BtrxRc33.PINPOINT, color = Color(0xFF8AB4F8), style = MaterialTheme.typography.bodySmall)
                }
                if (rows.isEmpty()) {
                    Text("No sources", style = MaterialTheme.typography.bodySmall)
                }
                LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                    items(rows.size) { index ->
                        BtrxNearbySeenRow(rows[index])
                    }
                }
            }
        }
    }
    if (pinpointPicker) {
        BtrxPinpointPicker(
            onDismiss = { pinpointPicker = false },
            onPick = { row ->
                pinpointPicker = false
                openPinpointRow(row.key, row.srcId)
            },
        )
    }
}

@Composable
private fun BtrxNearbySeenRow(row: BtrxPinpoint.PickerRow) {
    val peak = row.maxRssiDbm ?: row.lastRssiDbm
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            "${row.uiName}  ${row.shortId} (${row.srcHex})",
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "port ${pinpointDbm(row.rssiPortDbm)} · stbd ${pinpointDbm(row.rssiStbdDbm)} · peak ${pinpointDbm(peak)}",
            style = MaterialTheme.typography.labelSmall,
        )
        Text(
            if (row.heardAgoS < 0) "heard —" else BtrxRc33.heardAgo(row.heardAgoS),
            style = MaterialTheme.typography.labelSmall,
        )
        if (row.tags.isNotEmpty()) {
            Text(row.tags.joinToString(", "), style = MaterialTheme.typography.labelSmall)
        }
        TextButton(onClick = { openPinpointRow(row.key, row.srcId) }, enabled = row.srcId != 0) {
            Text(BtrxRc33.PINPOINT_THIS, color = Color(0xFF8AB4F8), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Source list. Order freezes when this opens; Refresh re-ranks. A row opens the pinpoint panel. */
@Composable
private fun BtrxPinpointPicker(onDismiss: () -> Unit, onPick: (BtrxPinpoint.PickerRow) -> Unit) {
    val rows by BtrxManager.pickerRows.collectAsState()
    val pending by BtrxManager.pinpointPendingNew.collectAsState()
    DisposableEffect(Unit) {
        BtrxManager.setPinpointPickerOpen(true)
        onDispose { BtrxManager.setPinpointPickerOpen(false) }
    }
    val screen = LocalConfiguration.current.screenHeightDp.dp
    val listCap = (screen - 180.dp).coerceIn(120.dp, 420.dp)
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp).widthIn(min = 280.dp, max = 560.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(BtrxRc33.PINPOINT, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = { BtrxManager.refreshPinpointPicker() }) {
                        Text(BtrxRc39Display.REFRESH)
                    }
                }
                BtrxRc39Display.refreshHint(pending)?.let { hint ->
                    Text(hint, style = MaterialTheme.typography.labelSmall)
                }
                if (rows.isEmpty()) {
                    Text("No sources", style = MaterialTheme.typography.bodySmall)
                }
                Box(Modifier.fillMaxWidth().height(listCap)) {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(rows.size) { index ->
                            val row = rows[index]
                            BtrxPinpointPickerRow(row) { onPick(row) }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text(BtrxBearingText.CANCEL) }
                }
            }
        }
    }
}

@Composable
private fun BtrxPinpointPickerRow(row: BtrxPinpoint.PickerRow, onPick: () -> Unit) {
    val info = row.deviceInfoLine?.takeIf { it.isNotBlank() }
    val maker = row.maker?.takeIf { it.isNotBlank() && it != info }
    Column(
        Modifier.fillMaxWidth().clickable(enabled = row.srcId != 0, onClick = onPick).padding(vertical = 6.dp),
    ) {
        Text(
            "${row.uiName}  ${row.shortId} (${row.srcHex})",
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(row.className, style = MaterialTheme.typography.bodySmall)
        if (maker != null) Text(maker, style = MaterialTheme.typography.bodySmall)
        if (info != null) Text(info, style = MaterialTheme.typography.bodySmall)
        Text(
            "last ${pinpointDbm(row.lastRssiDbm)} · max ${pinpointDbm(row.maxRssiDbm)}",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "port ${pinpointDbm(row.rssiPortDbm)} · stbd ${pinpointDbm(row.rssiStbdDbm)}",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            "${if (row.heardAgoS < 0) "heard —" else BtrxRc33.heardAgo(row.heardAgoS)} · ${BtrxBearingText.reports(row.reportsInWindow)}",
            style = MaterialTheme.typography.bodySmall,
        )
        if (row.tags.isNotEmpty()) {
            Text(row.tags.joinToString(", "), style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Pinpoint panel. Close stops the BBPIN line and returns to the normal display. */
@Composable
private fun BtrxPinpointDialog() {
    val view by BtrxManager.pinpoint.collectAsState()
    val shown = view ?: return
    val snap by BtrxManager.bearing.snapshot.collectAsState()
    val src = snap?.sources?.firstOrNull { shown.srcId != 0 && it.srcId == shown.srcId }
    val title = if (src == null) BtrxPinpoint.srcHex(shown.srcId) else "${src.uiName} ${src.shortId}".trim()
    AlertDialog(
        onDismissRequest = { BtrxManager.closePinpoint() },
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    pinpointArrow(shown.arrow),
                    Modifier.fillMaxWidth().semantics { contentDescription = shown.arrowText },
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.displaySmall,
                )
                if (shown.label.isNotEmpty()) {
                    Text(shown.label, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                }
                Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.BottomCenter) {
                    PinpointBars(
                        bars = shown.bars,
                        modifier = Modifier.width(148.dp).height(56.dp),
                        known = shown.barsKnown,
                    )
                }
                Text(
                    "Port ${shown.portText} dBm  Stbd ${shown.stbdText} dBm  Δ ${shown.deltaText} dB",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(shown.turnTag, style = MaterialTheme.typography.bodyMedium)
                val othersMuted by BtrxManager.pinpointOthersMuted.collectAsState()
                if (othersMuted) {
                    Text(BtrxPodMuteSync.PINPOINT_TEMP_LINE, style = MaterialTheme.typography.bodyMedium)
                }
                Text(shown.caption, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            }
        },
        confirmButton = {
            TextButton(onClick = { BtrxManager.closePinpoint() }) { Text("Close") }
        },
    )
}

private fun pinpointArrow(arrow: BtrxPinpoint.Arrow): String = when (arrow) {
    BtrxPinpoint.Arrow.LEFT -> "←"
    BtrxPinpoint.Arrow.AHEAD -> "↑"
    BtrxPinpoint.Arrow.RIGHT -> "→"
    BtrxPinpoint.Arrow.UNKNOWN -> "—"
}

private fun pinpointDbm(v: Int?): String = if (v == null) "—" else "$v dBm"

/** Bearing key and src id both go through. A src that is only in the other stores still unmutes. */
private fun openPinpointRow(key: Long, srcId: Int) {
    BtrxManager.openPinpoint(key, srcId)
}

/**
 * The BTRX status chip in the status row at the top of the map (Ken, Nov 16): "BTRX: Active"
 * (green) or "BTRX: Inactive - <reason>" (orange). Hidden until BTRX is set up. Tap opens
 * the BTRX status sheet (RC-33), not the Desk Pod screen.
 */
@Composable
fun BtrxMapStatusChip(modifier: Modifier = Modifier) {
    val status by BtrxManager.mapStatus.collectAsState()
    val readiness by BtrxManager.readiness.collectAsState()
    val pod by BtrxManager.snapshot.collectAsState()
    val listen by BtrxManager.listenUi.collectAsState()
    val s = BtrxReadiness.chip(status, readiness) ?: return
    val (desk, drone, reportsIgnored) = org.ncssar.rid2caltopo.btrx.BtrxRc39Display.fromSnapshot(
        pod,
        listen.mode == BtrxRc35.ListenMode.IGNORE,
    )
    val text = org.ncssar.rid2caltopo.btrx.BtrxRc39Display.chipText(desk, drone, reportsIgnored, s.text)
    var enableReports by remember { mutableStateOf(false) }
    androidx.compose.material3.AssistChip(
        onClick = {
            BtrxManager.logDebug("BBUI tap id=btrx_chip state=$text")
            if (text == org.ncssar.rid2caltopo.btrx.BtrxRc39Display.CHIP_IGNORING) enableReports = true
            else BtrxManager.openStatusSheet()
        },
        label = {
            Text(
                text,
                maxLines = 1,
                softWrap = false,
                overflow = androidx.compose.ui.text.style.TextOverflow.Clip,
            )
        },
        colors = androidx.compose.material3.AssistChipDefaults.assistChipColors(
            // Green: link READY and the Drone Pod reporting. Orange: READY but no Drone Pod
            // reports (warning), or Inactive (unchanged).
            containerColor = if (s.active && !s.warning) Color(0xFF2E7D32) else Color(0xFFF57C00),
            labelColor = Color.White,
        ),
        modifier = modifier,
    )
    if (enableReports) BtrxEnableReportsDialog(onDismiss = { enableReports = false })
}

/**
 * RC-31 readiness. [dismissible] is the map banner (session ×). The Desk Pod screen passes
 * false: that card stays up, lists every fail and advisory, and can scroll to IMU calibration.
 * The map copy shows [BtrxReadiness.Report.bannerBody], at most about three lines, then "and N more".
 */
@Composable
fun BtrxReadinessBanner(
    modifier: Modifier = Modifier,
    dismissible: Boolean = false,
    onCalibrate: (() -> Unit)? = null,
    onCompass: (() -> Unit)? = null,
) {
    val report by BtrxManager.readiness.collectAsState()
    if (dismissible) {
        val strip by BtrxManager.failStripState.collectAsState()
        val showFail = strip != null
        if (showFail) {
            val shown = strip!!
            Surface(
                modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp).clickable { BtrxManager.openStatusSheet() },
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.error,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        shown.text,
                        Modifier.weight(1f).padding(start = 10.dp, top = 6.dp, bottom = 6.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(
                        onClick = { BtrxManager.dismissFailStrip() },
                        modifier = Modifier.semantics { contentDescription = "Dismiss" },
                    ) { Text("×", color = Color.White, style = MaterialTheme.typography.titleLarge) }
                }
            }
        }
        BtrxFirmwareUpdateStrip()
        val deskOpen by BtrxManager.deskPodScreenVisible.collectAsState()
        BtrxOtaSheetHost(enabled = !deskOpen)
        BtrxStatusSheetHost()
        return
    }
    val fails = report.fails.isNotEmpty()
    val advisoryOnly = !fails && report.advisories.isNotEmpty()
    val clean = report.ready && report.advisories.isEmpty()
    val titleColor = when {
        clean -> Color.White
        fails -> MaterialTheme.colorScheme.onErrorContainer
        else -> Color(0xFF6D4C00)
    }
    val cardButton = BtrxReadiness.cardButton(report)
    Surface(
        modifier.fillMaxWidth().padding(bottom = 8.dp),
        shape = RoundedCornerShape(8.dp),
        color = when {
            fails -> MaterialTheme.colorScheme.errorContainer
            advisoryOnly -> Color(0xFFFFF3E0)
            else -> Color(0xFF2E7D32)
        },
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(BtrxReadiness.BEFORE_FLIGHT, fontWeight = FontWeight.SemiBold, color = titleColor, style = MaterialTheme.typography.titleSmall)
            report.steps.forEach { step ->
                Row(verticalAlignment = Alignment.Top) {
                    Text(step.glyph, modifier = Modifier.width(24.dp), fontWeight = FontWeight.Bold, color = when {
                        clean -> Color.White
                        step.glyph == "✓" -> Color(0xFF2E7D32)
                        step.glyph == "✗" -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    })
                    Column(Modifier.weight(1f)) {
                        Text(step.line, color = if (clean) Color.White else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodyMedium)
                        step.detail?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            Text(
                report.bannerTitle ?: BtrxReadiness.BADGE_READY,
                color = titleColor,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleMedium,
            )
            if (fails) {
                report.fails.forEach { item ->
                    Text(item.text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (report.advisories.isNotEmpty()) {
                report.advisories.forEach { item ->
                    Text(item.text, color = Color(0xFFF57C00), style = MaterialTheme.typography.bodyMedium)
                }
            }
            when (cardButton) {
                BtrxReadiness.CardButton.CALIBRATE -> if (onCalibrate != null) {
                    Button(onClick = {
                        BtrxManager.logUiTap(org.ncssar.rid2caltopo.btrx.BtrxUiLog.ID_CARD_CALIBRATE, "shown")
                        onCalibrate()
                    }) { Text(BtrxReadiness.CALIBRATE) }
                }
                BtrxReadiness.CardButton.COMPASS -> if (onCompass != null) {
                    Button(onClick = {
                        BtrxManager.logUiTap(org.ncssar.rid2caltopo.btrx.BtrxUiLog.ID_CARD_COMPASS, "shown")
                        onCompass()
                    }) { Text(BtrxReadiness.START_COMPASS) }
                }
                null -> Unit
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BtrxStatusSheetHost() {
    val open by BtrxManager.statusSheetOpen.collectAsState()
    if (!open) return
    ModalBottomSheet(onDismissRequest = { BtrxManager.closeStatusSheet() }) {
        BtrxStatusSheet()
    }
}

@Composable
private fun BtrxStatusSheet() {
    val report by BtrxManager.readiness.collectAsState()
    val hidden by BtrxManager.signalsHidden.collectAsState()
    val listen by BtrxManager.listenUi.collectAsState()
    val pod by BtrxManager.snapshot.collectAsState()
    val scanRow = org.ncssar.rid2caltopo.btrx.BtrxScanGate.sheetRow(
        listen.mode,
        org.ncssar.rid2caltopo.btrx.BtrxScanGate.fromSnapshot(pod),
    )
    val nextListen = if (listen.mode == BtrxRc35.ListenMode.IGNORE) BtrxRc35.ListenMode.SCAN else BtrxRc35.ListenMode.IGNORE
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(BtrxRc33.SHEET_TITLE, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        BtrxFirmwareUpdateRows()
        report.fails.forEach { Text(it.text, color = MaterialTheme.colorScheme.error) }
        report.advisories.forEach { Text(it.text) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(BtrxRc33.SIGNALS_LIST, Modifier.weight(1f))
            Button(onClick = {
                BtrxManager.logDebug("BBUI tap id=btrx_sheet_signals")
                BtrxManager.setSignalsHidden(!hidden, "sheet")
            }) { Text(if (hidden) BtrxRc33.SHOW_SIGNALS else BtrxRc33.HIDE_SIGNALS) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(scanRow.title)
                Text(scanRow.mode, fontWeight = FontWeight.SemiBold)
            }
            Button(onClick = {
                BtrxManager.logDebug("BBUI tap id=btrx_sheet_listen")
                BtrxManager.setListenMode(nextListen)
            }) { Text(scanRow.button) }
        }
        scanRow.hint?.let { Text(it, color = Color(BtrxRc35.CHIP_AMBER_RGB)) }
        Button(onClick = {
            BtrxManager.logDebug("BBUI tap id=btrx_sheet_desk")
            BtrxManager.closeStatusSheet()
            BtrxManager.openDeskPodScreenFromStatus()
        }) { Text(BtrxRc33.OPEN_DESK) }
    }
}

@Composable
private fun BtrxTrendMark(trend: BtrxRc35.Trend) {
    val token = BtrxRc35.trendToken(trend)
    if (token.isEmpty()) return
    val color = if (trend == BtrxRc35.Trend.STRONGER) Color(0xFF00E676) else Color(0xFFFF5252)
    Text(token, color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun BtrxNewSignalCard(
    src: BtrxBearingSource,
    s: org.ncssar.rid2caltopo.btrx.BtrxBearingSnapshot,
    listen: BtrxRc35.ListenUi,
) {
    val trend = listen.trends[src.srcId] ?: BtrxRc35.Trend.UNKNOWN
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = Color(0xF0242424), contentColor = Color.White) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BtrxTrendMark(trend)
                Text(src.uiName, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                if (listen.cardTotal > 1) Text(BtrxRc35.ofN(listen.cardIndex, listen.cardTotal), style = MaterialTheme.typography.labelSmall)
                TextButton(
                    onClick = { BtrxManager.dismissNewSignal() },
                    modifier = Modifier.semantics { contentDescription = BtrxRc35.DISMISS },
                ) {
                    Text(BtrxRc35.CLOSE_MARK, style = MaterialTheme.typography.titleMedium)
                }
            }
            Text(
                BtrxRc35.panelStrength(trend, src.lastRssiDbm),
                style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { BtrxManager.focusNewSignal(src.key) },
                    modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                ) { Text(BtrxRc35.FOCUS) }
                Button(
                    onClick = { BtrxManager.ignoreNewSignal(src, s.sources) },
                    modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                ) { Text(BtrxRc35.IGNORE) }
            }
        }
    }
}

/** Layout check for the compact new-signal panel. The top-left Scan/Ignore chip is gone. */
@Composable
private fun BtrxRc35PreviewBody() {
    Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = Color(0xF0242424), contentColor = Color.White) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("↑", color = Color(0xFF00E676), fontWeight = FontWeight.Bold)
                    Text("Samsung/0x42-4", Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(BtrxRc35.ofN(1, 2), style = MaterialTheme.typography.labelSmall)
                    Text(BtrxRc35.DISMISS, style = MaterialTheme.typography.labelSmall)
                }
                BtrxRc35.panelDetailLines(
                    BtrxRc35.PanelDetail(
                        label = "Samsung/0x42-4",
                        company = "Samsung",
                        kind = "Samsung device",
                        address = "public",
                        rssi = -75,
                        trend = BtrxRc35.Trend.STRONGER,
                        firstSeen = BtrxRc35.firstSeen(4),
                        distance = BtrxRc35.distanceText(17.4),
                        reports = 4,
                    ),
                ).drop(1).forEach { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {}, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(BtrxRc35.FOCUS) }
                    Button(onClick = {}, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) { Text(BtrxRc35.IGNORE) }
                }
            }
        }
    }
}

@Preview(name = "RC-35 tablet landscape", widthDp = 1280, heightDp = 800, showBackground = true)
@Composable
private fun BtrxRc35TabletPreview() {
    RID2CaltopoTheme { BtrxRc35PreviewBody() }
}

@Preview(name = "RC-35 phone portrait", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
private fun BtrxRc35PhonePreview() {
    RID2CaltopoTheme { BtrxRc35PreviewBody() }
}
