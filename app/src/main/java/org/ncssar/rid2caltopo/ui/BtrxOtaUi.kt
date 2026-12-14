package org.ncssar.rid2caltopo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import org.ncssar.rid2caltopo.btrx.BtrxManager
import org.ncssar.rid2caltopo.btrx.BtrxOtaSheet
import org.ncssar.rid2caltopo.btrx.BtrxOtaText

/**
 * Compact firmware rows under the map readiness strip, and the same rows on the Desk Pod
 * screen and the BTRX status sheet. Shown whenever the rows exist, including while the
 * readiness fail strip is up.
 */
@Composable
fun BtrxFirmwareUpdateStrip(modifier: Modifier = Modifier) {
    val rows by BtrxManager.firmwareRows.collectAsState()
    val recovery by BtrxManager.firmwareRecovery.collectAsState()
    if (rows.isEmpty() && !recovery) return
    Surface(
        modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        BtrxFirmwareUpdateRows(Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

@Composable
fun BtrxFirmwareUpdateRows(modifier: Modifier = Modifier) {
    val rows by BtrxManager.firmwareRows.collectAsState()
    val recovery by BtrxManager.firmwareRecovery.collectAsState()
    if (rows.isEmpty() && !recovery) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        rows.forEach { row ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    row.text,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (row.canUpdate) {
                    TextButton(onClick = {
                        BtrxManager.logUiTap("btrx_fw_update", row.node.logName)
                        BtrxManager.openFirmwareUpdate()
                    }) { Text(BtrxOtaText.UPDATE) }
                }
            }
        }
        if (recovery) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    BtrxOtaText.RECOVERY,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = {
                    BtrxManager.logUiTap("btrx_fw_finish", "adadfu")
                    BtrxManager.openFirmwareRecovery()
                }) { Text(BtrxOtaText.FINISH) }
            }
        }
    }
}

/** One update sheet. [enabled] is false on the map while the Desk Pod screen is open. */
@Composable
fun BtrxOtaSheetHost(enabled: Boolean) {
    if (!enabled) return
    val sheet by BtrxManager.otaSheet.collectAsState()
    if (sheet == BtrxOtaSheet.NONE) return
    val run by BtrxManager.otaRun.collectAsState()
    val airborne by BtrxManager.otaAirborne.collectAsState()
    val rows by BtrxManager.firmwareRows.collectAsState()
    val recoveryIntent by BtrxManager.firmwareRecoveryIntent.collectAsState()
    if (sheet == BtrxOtaSheet.CONFIRM) {
        var ground by remember { mutableStateOf(false) }
        val startEnabled = ground && !airborne
        AlertDialog(
            onDismissRequest = { BtrxManager.dismissFirmwareUpdate() },
            title = { Text(BtrxOtaText.SHEET) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    rows.forEach { Text(it.text, style = MaterialTheme.typography.bodyMedium) }
                    if (recoveryIntent) Text(BtrxOtaText.RECOVERY, style = MaterialTheme.typography.bodyMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = ground, onCheckedChange = { ground = it })
                        Text(BtrxOtaText.GROUND, Modifier.weight(1f))
                    }
                    if (airborne) Text(BtrxOtaText.AIRBORNE, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                Button(enabled = startEnabled, onClick = {
                    BtrxManager.logUiTap("btrx_fw_start", "ground")
                    BtrxManager.startFirmwareUpdate()
                }) { Text(BtrxOtaText.START) }
            },
            dismissButton = {
                TextButton(onClick = { BtrxManager.dismissFirmwareUpdate() }) { Text(BtrxOtaText.CANCEL) }
            },
        )
        return
    }
    val finished = run.finished
    AlertDialog(
        onDismissRequest = { if (finished) BtrxManager.closeFirmwareUpdate() },
        properties = DialogProperties(dismissOnClickOutside = finished, dismissOnBackPress = true),
        title = { Text(BtrxOtaText.SHEET) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (run.step.isNotEmpty()) Text(run.step)
                run.progressLine?.takeIf { it != run.step }?.let { Text(it) }
                run.overall?.let { Text(it) }
                if (!finished && run.phase == org.ncssar.rid2caltopo.btrx.BtrxOtaUpdate.Phase.TRANSFER) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                run.message?.takeIf { it != run.step }?.let { Text(it) }
                run.results.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                run.detail?.let { Text(it) }
            }
        },
        confirmButton = {
            if (finished) {
                TextButton(onClick = { BtrxManager.closeFirmwareUpdate() }) { Text(BtrxOtaText.CLOSE) }
            } else {
                TextButton(onClick = {
                    BtrxManager.logUiTap("btrx_fw_cancel", run.phase.name)
                    BtrxManager.cancelFirmwareUpdate()
                }) { Text(BtrxOtaText.CANCEL) }
            }
        },
    )
}
