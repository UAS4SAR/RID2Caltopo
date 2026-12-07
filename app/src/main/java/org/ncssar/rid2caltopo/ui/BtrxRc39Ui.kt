package org.ncssar.rid2caltopo.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
 * Tap on a source ellipse or make/model label. Ignore uses the signals-table row ignore.
 * Focus uses the signals-table focus. Cancel hides only.
 */
@Composable
fun BtrxSourceActionsSheet(sourceId: String, label: String, onDismiss: () -> Unit) {
    val snap by BtrxManager.bearing.snapshot.collectAsState()
    val key = sourceId.toLongOrNull()
    fun source() = snap?.sources?.firstOrNull { src ->
        src.key == key || src.key.toString() == sourceId || src.srcId.toString() == sourceId
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        confirmButton = {
            TextButton(onClick = {
                val shot = snap
                val src = source()
                if (shot != null && src != null) BtrxManager.ignoreSignalRow(src, shot.sources)
                onDismiss()
            }) { Text(BtrxRc39Display.IGNORE_MUTE) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    source()?.let { BtrxManager.bearing.setFocus(it.key) }
                    onDismiss()
                }) { Text(BtrxRc39Display.FOCUS) }
                TextButton(onClick = onDismiss) { Text(BtrxRc39Display.CANCEL) }
            }
        },
    )
}
