package org.ncssar.rid2caltopo.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.ncssar.rid2caltopo.btrx.BtrxBearingText
import org.ncssar.rid2caltopo.btrx.BtrxBearingView
import org.ncssar.rid2caltopo.btrx.BtrxDeviceClue
import org.ncssar.rid2caltopo.btrx.BtrxManager
import org.ncssar.rid2caltopo.btrx.BtrxQueryDetails
import org.ncssar.rid2caltopo.btrx.BtrxRc33
import org.ncssar.rid2caltopo.btrx.BtrxRc35
import org.ncssar.rid2caltopo.btrx.BtrxRc39Display
import org.ncssar.rid2caltopo.btrx.BtrxRc477
import org.ncssar.rid2caltopo.data.CaltopoClient
import org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy
import org.ncssar.rid2caltopo.data.IgnoredFlightClue

/** Tap on "BTRX: Ignoring reports". Confirm uses the status-sheet Scan/Ignore toggle. Not now hides only. */
@Composable
fun BtrxEnableReportsDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(BtrxRc39Display.REPORTS_IGNORED_TITLE) },
        text = { Text(BtrxRc39Display.REPORTS_IGNORED_BODY) },
        confirmButton = {
            TextButton(onClick = {
                BtrxManager.setListenMode(BtrxRc35.ListenMode.SCAN)
                onDismiss()
            }) { Text(BtrxRc39Display.ENABLE_REPORTS) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(BtrxRc39Display.NOT_NOW) }
        },
    )
}

/**
 * Tap on a source ellipse or make/model label. The argument is the bearing-layer source key
 * (decimal). Mute is the session mute. Focus selects the source. Cancel closes the sheet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BtrxSourceActionsSheet(sourceKey: String, onDismiss: () -> Unit) {
    val snap by BtrxManager.bearing.snapshot.collectAsState()
    val listen by BtrxManager.listenUi.collectAsState()
    val key = sourceKey.toLongOrNull()
    val src = snap?.sources?.firstOrNull { it.key == key && !it.superseded }
    if (src == null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(BtrxRc39Display.SOURCE_GONE) },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text(BtrxRc39Display.DISMISS) }
            },
        )
        return
    }
    val reports = maxOf(src.reportsUsed, src.reportsIn, 1)
    val nowUs = snap?.tUs ?: src.lastHeardUs
    val shot = snap
    val info = shot?.let { BtrxManager.bearing.deviceInfoFor(src, it.sources) }
    val display by BtrxManager.bearingDisplay.collectAsState()
    val focused = shot != null && BtrxBearingView.keyFocused(src, shot.focusKey)
    val estimateShown = shot != null && BtrxBearingView.estimateShown(src, display, shot.focusKey)
    var askIgnored by remember { mutableStateOf<String?>(null) }
    var pendingDraft by remember { mutableStateOf<BtrxDeviceClue.Draft?>(null) }
    val deskDetected = remember { BtrxManager.deskPodDetected() }
    var queryFeedback by remember { mutableStateOf<String?>(null) }
    val queryNotice by BtrxManager.queryDetailsNotice.collectAsState()
    LaunchedEffect(queryNotice) {
        val n = queryNotice ?: return@LaunchedEffect
        queryFeedback = n
        BtrxManager.clearQueryDetailsNotice()
    }
    val lines = BtrxRc35.ellipseLines(
        BtrxRc477.shownLabel(src, info),
        listen.trends[src.srcId] ?: BtrxRc35.Trend.UNKNOWN,
        src.lastRssiDbm,
        reports,
        nowUs,
        src.lastHeardUs,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                lines.forEach { Text(it) }
                queryFeedback?.let { feedback ->
                    if (feedback == BtrxQueryDetails.IN_FLIGHT) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text(feedback, Modifier.padding(start = 8.dp))
                        }
                    } else {
                        Text(feedback)
                    }
                }
            }
        },
        confirmButton = {
            // Wraps onto a second line when Query Details joins Mute, Focus, Submit clue and Cancel.
            FlowRow {
                // Build 492: a reversible Mute/Unmute (shading hidden), the same as the sources panel.
                val sessionMuted = src.key in BtrxManager.bearing.sessionMutedKeys
                TextButton(onClick = {
                    if (sessionMuted) BtrxManager.unmuteSession(src)
                    BtrxManager.bearing.setMuted(listOf(src.key), !(src.muted || sessionMuted))
                    onDismiss()
                }) { Text(if (src.muted || sessionMuted) BtrxBearingText.UNMUTE else BtrxRc39Display.MUTE) }
                TextButton(onClick = {
                    if (focused) BtrxManager.bearing.clearFocus() else BtrxManager.bearing.setFocus(src.key)
                    onDismiss()
                }) { Text(if (focused) BtrxRc39Display.UNFOCUS else BtrxRc39Display.FOCUS) }
                if (estimateShown) {
                    TextButton(onClick = {
                        val est = src.estimate
                        if (est == null || !est.lat.isFinite() || !est.lon.isFinite()) return@TextButton
                        val submitter = BtrxDeviceClue.submitter
                        if (submitter == null) {
                            CaltopoClient.ShowToast(BtrxRc39Display.CLUE_UNAVAILABLE)
                            return@TextButton
                        }
                        val text = BtrxRc477.clueText(
                            src, info, BtrxManager.bearing.addressChanges(src.key), est.plusMinus2sM,
                            CluePhotoUploadPolicy.formatClueMarkerTime(System.currentTimeMillis()),
                        )
                        val draft = BtrxDeviceClue.Draft(
                            title = BtrxRc477.clueTitle(BtrxRc477.shownLabel(src, info)),
                            description = BtrxRc477.clueDescription(text),
                            lat = est.lat,
                            lon = est.lon,
                            ringRadiusM = BtrxRc477.ringRadiusM(est.plusMinus2sM),
                            plusMinus2sM = est.plusMinus2sM,
                            mapLabel = BtrxRc477.labelName(src, info),
                        )
                        when (val result = submitter(draft)) {
                            is BtrxDeviceClue.Result.AskIgnored -> {
                                pendingDraft = draft
                                askIgnored = result.remoteId
                            }
                            else -> onDismiss()
                        }
                    }) { Text(BtrxRc39Display.SUBMIT_CLUE) }
                }
                // Same panel as Submit clue. Hidden until a Desk Pod is detected this session.
                if (deskDetected) {
                    val querying = queryFeedback == BtrxQueryDetails.IN_FLIGHT
                    TextButton(
                        enabled = !querying,
                        onClick = {
                            queryFeedback = BtrxQueryDetails.IN_FLIGHT
                            BtrxManager.queryDetails(src.srcId) { text -> queryFeedback = text }
                        },
                    ) { Text(BtrxQueryDetails.BUTTON) }
                }
                TextButton(onClick = onDismiss) { Text(BtrxRc39Display.CANCEL) }
            }
        },
    )
    val remoteId = askIgnored
    if (remoteId != null) {
        AlertDialog(
            onDismissRequest = { askIgnored = null },
            title = { Text(IgnoredFlightClue.TITLE) },
            text = { Text(IgnoredFlightClue.MESSAGE) },
            confirmButton = {
                TextButton(onClick = {
                    BtrxDeviceClue.reviewIgnored?.invoke(remoteId)
                    askIgnored = null
                    onDismiss()
                }) { Text(IgnoredFlightClue.YES) }
            },
            dismissButton = {
                TextButton(onClick = {
                    val draft = pendingDraft?.copy(keepIgnored = true)
                    askIgnored = null
                    if (draft != null) BtrxDeviceClue.submitter?.invoke(draft)
                    onDismiss()
                }) { Text(IgnoredFlightClue.NO) }
            },
        )
    }
}
