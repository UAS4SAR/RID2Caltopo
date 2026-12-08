package org.ncssar.rid2caltopo.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.Column
import org.ncssar.rid2caltopo.btrx.BtrxManager
import org.ncssar.rid2caltopo.btrx.BtrxRc35
import org.ncssar.rid2caltopo.btrx.BtrxRc39Display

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
 * (decimal). Dismiss hides that key for this session. Ignore (save) adds a saved row.
 * Cancel closes the sheet.
 */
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
    val lines = BtrxRc35.ellipseLines(
        src.uiName,
        listen.trends[src.srcId] ?: BtrxRc35.Trend.UNKNOWN,
        src.lastRssiDbm,
        reports,
        nowUs,
        src.lastHeardUs,
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Column { lines.forEach { Text(it) } } },
        confirmButton = {
            TextButton(onClick = {
                val shot = snap
                if (shot != null) BtrxManager.ignoreSignalRow(src, shot.sources)
                onDismiss()
            }) { Text(BtrxRc39Display.IGNORE_SAVE) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    BtrxManager.dismissSignalKey(src.key)
                    onDismiss()
                }) { Text(BtrxRc39Display.DISMISS) }
                TextButton(onClick = {
                    BtrxManager.bearing.setFocus(src.key)
                    onDismiss()
                }) { Text(BtrxRc39Display.FOCUS) }
                TextButton(onClick = onDismiss) { Text(BtrxRc39Display.CANCEL) }
            }
        },
    )
}
