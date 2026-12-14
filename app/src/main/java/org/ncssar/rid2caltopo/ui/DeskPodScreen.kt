package org.ncssar.rid2caltopo.ui

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodChoice
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.PairStep
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodText
import org.ncssar.rid2caltopo.btrx.BtrxImuCal
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodText.StepStatus
import org.ncssar.rid2caltopo.btrx.BtrxManager
import org.ncssar.rid2caltopo.btrx.BtrxTelemetryRoute

/**
 * Main menu > BTRX: the btrx Desk Pod link (Bluetooth, or USB for debugging),
 * its status and link health, and the "Pair drone pod" flow. Same sections, order
 * and wording as the iPad's DeskPodView. "Dismiss" only hides this panel; the link
 * keeps running (a calibration in progress too). "Cancel pairing" ends a pairing in
 * progress; "Cancel calibration" ends the IMU calibration flow. One Desk Pod and one
 * Drone Pod per app: "Replace Desk Pod" / "Replace Drone Pod" ask first, then forget or
 * unpair the current one; there is no "Pair another".
 */
@Composable
fun DeskPodScreen(onDismiss: () -> Unit) {
    val s by BtrxManager.snapshot.collectAsState()
    androidx.compose.runtime.DisposableEffect(Unit) {
        BtrxManager.setDeskPodScreenVisible(true)
        onDispose { BtrxManager.setDeskPodScreenVisible(false) }
    }
    val bluetoothOn by BtrxManager.bluetoothEnabled.collectAsState()
    val usbDebugOn by BtrxManager.usbDebugEnabled.collectAsState()
    val telemetryWindow by BtrxManager.telemetryWindow.collectAsState()
    val config = LocalConfiguration.current
    val scope = rememberCoroutineScope()
    val imuBring = remember { BringIntoViewRequester() }
    var replacing by remember { mutableStateOf<Replacing?>(null) }
    replacing?.let { r ->
        AlertDialog(
            onDismissRequest = { replacing = null },
            title = { Text(when (r) {
                Replacing.DRONE_POD -> BtrxDeskPodText.REPLACE_POD_TITLE
                Replacing.REPAIR_DRONE_POD, Replacing.REPAIR_HEARD_POD -> BtrxDeskPodText.REPAIR_POD_TITLE
                Replacing.DESK_POD -> BtrxDeskPodText.REPLACE_DESK_TITLE
            }) },
            text = { Text(when (r) {
                Replacing.DRONE_POD -> BtrxDeskPodText.replacePodMessage(s)
                Replacing.REPAIR_DRONE_POD -> BtrxDeskPodText.repairPodMessage(s)
                Replacing.REPAIR_HEARD_POD -> BtrxDeskPodText.repairPodMessage(s, nameHeardPod = true)
                Replacing.DESK_POD -> BtrxDeskPodText.replaceDeskMessage(s)
            }) },
            confirmButton = {
                Button(onClick = {
                    replacing = null
                    when (r) {
                        Replacing.DRONE_POD -> BtrxManager.replacePairedPod()
                        Replacing.REPAIR_DRONE_POD, Replacing.REPAIR_HEARD_POD -> BtrxManager.repairDronePod()
                        Replacing.DESK_POD -> BtrxManager.forgetDeskPod()
                    }
                }) { Text(when (r) {
                    Replacing.DRONE_POD -> BtrxDeskPodText.REPLACE_POD_OK
                    Replacing.REPAIR_DRONE_POD, Replacing.REPAIR_HEARD_POD -> BtrxDeskPodText.REPAIR_POD_OK
                    Replacing.DESK_POD -> BtrxDeskPodText.REPLACE_DESK_OK
                }) }
            },
            dismissButton = { TextButton(onClick = { replacing = null }) { Text(BtrxDeskPodText.REPLACE_KEEP) } },
        )
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.widthIn(max = minOf(720, config.screenWidthDp - 24).dp).heightIn(max = (config.screenHeightDp - 48).dp),
            shape = MaterialTheme.shapes.large,
        ) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(BtrxDeskPodText.TITLE, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = onDismiss) { Text("Dismiss") }
                }
                // The map's button panel is behind this dialog: show it here too.
                s.buttonConfirm?.let { BtrxButtonConfirmCard(it, Modifier.fillMaxWidth().padding(bottom = 8.dp)) }
                s.deskPodChoice?.let { BtrxDeskPodChoiceCard(it, Modifier.fillMaxWidth().padding(bottom = 8.dp)) }
                val compassBring = androidx.compose.runtime.remember { BringIntoViewRequester() }
                BtrxReadinessBanner(
                    Modifier.fillMaxWidth(),
                    dismissible = false,
                    onCalibrate = { scope.launch { imuBring.bringIntoView() } },
                    onCompass = { scope.launch { compassBring.bringIntoView() } },
                )
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LearnMoreLink()
                    SectionTitle("Connection")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(BtrxDeskPodText.BLUETOOTH_TOGGLE, Modifier.weight(1f))
                        Switch(checked = bluetoothOn, onCheckedChange = { BtrxManager.setBluetoothEnabled(it) })
                    }
                    if (s.bluetoothPausedForUsb) {
                        Text(BtrxDeskPodText.USB_PAUSED, color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.SemiBold)
                    }
                    Text(BtrxDeskPodText.linkLine(s), fontWeight = FontWeight.SemiBold)
                    if (s.link.detail.isNotEmpty()) Text(s.link.detail, style = MaterialTheme.typography.bodySmall)
                    BtrxDeskPodText.deviceLine(s)?.let { Text(it) }
                    Text(BtrxDeskPodText.PIN_HINT, style = MaterialTheme.typography.bodySmall)
                    if (bluetoothOn) {
                        OutlinedButton(onClick = { replacing = Replacing.DESK_POD }) { Text(BtrxDeskPodText.REPLACE_DESK) }
                    }
                    if (BtrxDeskPodChoice.showLookFor(s.link.phase)) {
                        OutlinedButton(onClick = { BtrxManager.lookForDeskPods() }) {
                            Text(BtrxDeskPodChoice.LOOK_FOR)
                        }
                    }
                    // Android only: the iPad has no USB link.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(BtrxDeskPodText.USB_DEBUG_TOGGLE, Modifier.weight(1f))
                        Switch(checked = usbDebugOn, onCheckedChange = { BtrxManager.setUsbDebugEnabled(it) })
                    }
                    Text(BtrxDeskPodText.USB_DEBUG_HINT, style = MaterialTheme.typography.bodySmall)

                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    SectionTitle("Desk Pod")
                    Text(BtrxDeskPodText.roleLine(s))
                    Text(BtrxDeskPodText.firmwareLine(s))
                    BtrxFirmwareUpdateRows()
                    Text(BtrxDeskPodText.buttonConfirmLine(s), style = MaterialTheme.typography.bodySmall)
                    s.buttonLastNotice?.let { Text(it.text, style = MaterialTheme.typography.bodySmall) }

                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    SectionTitle("Link health")
                    Text(BtrxDeskPodText.deskLinkDropLine(s))
                    BtrxDeskPodText.deskLinkDropRecent(s)?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall)
                    }
                    BtrxDeskPodText.healthLines(s).forEach { Text(it) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Read device info", Modifier.weight(1f))
                        Switch(checked = s.readDeviceInfo, onCheckedChange = { BtrxManager.setReadDeviceInfo(it) })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Include private addresses", Modifier.weight(1f))
                        Switch(checked = s.includePrivateAddresses, onCheckedChange = { BtrxManager.setIncludePrivateAddresses(it) })
                    }
                    Text(org.ncssar.rid2caltopo.btrx.BtrxAttLog.podAttitude(s.steerRollDeg, s.steerPitchDeg, s.steerAttitudeAgeS))
                    Text(s.scanStatusText)
                    Text(BtrxDeskPodText.liveFramesLine(s), style = MaterialTheme.typography.bodySmall)
                    Text(BtrxDeskPodText.countsLine("Backlog frames (old, display only)", s.backlogCounts), style = MaterialTheme.typography.bodySmall)
                    BtrxBearingStatusLines()

                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    SectionTitle("Pair drone pod")
                    if (s.deskResetAtMs != null) {
                        Text(BtrxDeskPodText.DESK_RESET_WARNING, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                    }
                    BtrxDeskPodText.pairedLine(s)?.let { line ->
                        Text(line)
                        BtrxDeskPodText.pairedPodWarnings(s).forEach {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        if (s.canPairHeardPod) {
                            OutlinedButton(onClick = { replacing = Replacing.REPAIR_HEARD_POD }) {
                                Text(BtrxDeskPodText.PAIR_HEARD_POD)
                            }
                        }
                    }
                    if (s.windowOpen && s.pairing.step == PairStep.IDLE) {
                        Text("The Desk Pod pairing window is open (${s.windowSecondsLeft} s left, ${BtrxDeskPodText.deskPairSourceText(s.windowSource)}).", style = MaterialTheme.typography.bodySmall)
                    }
                    PairingSection(s, onReplace = { replacing = it })

                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    SectionTitle(BtrxDeskPodText.IMU_CAL_TITLE)
                    Column(Modifier.bringIntoViewRequester(imuBring)) { ImuCalSection(s, compassBring) }

                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    SectionTitle("Steering")
                    // Ken, Nov 23: read only; telemetry follows the primary window and cannot be turned off.
                    Text(BtrxTelemetryRoute.shownOnLine(telemetryWindow), fontWeight = FontWeight.SemiBold)
                    Text(BtrxTelemetryRoute.HINT, style = MaterialTheme.typography.bodySmall)
                    val st = s.lastSteer
                    if (st == null) {
                        Text(BtrxDeskPodText.STEER_NONE, style = MaterialTheme.typography.bodySmall)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SteeringMark(st, 36.dp)
                            Text(BtrxDeskPodText.steerLine(st), Modifier.padding(start = 8.dp))
                        }
                        Text(st.clue, fontWeight = FontWeight.SemiBold)
                        if (st.muted) Text(BtrxDeskPodText.STEER_MUTED, fontWeight = FontWeight.SemiBold)
                    }
                    Text(BtrxDeskPodText.steerMuteHint(BtrxDeskPodText.steerMuteBuild(s)), style = MaterialTheme.typography.bodySmall)
                    if (s.pairedPod != null) {
                        OutlinedButton(onClick = { BtrxManager.clearSteeringMutes() }) { Text(BtrxDeskPodText.CLEAR_MUTES) }
                    }
                    val steeringChosen by BtrxManager.steeringStream.collectAsState()
                    Text(BtrxDeskPodText.steerTileLine(steeringChosen, BtrxManager.liveSteeringStreams().size), style = MaterialTheme.typography.bodySmall)
                    if (steeringChosen != null) {
                        OutlinedButton(onClick = { BtrxManager.chooseSteeringStream(null) }) { Text(BtrxDeskPodText.STEER_CHOOSE_AGAIN) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(BtrxDeskPodText.STEER_ROLL, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        Switch(checked = s.steeringRollCorrection, onCheckedChange = { BtrxManager.setSteeringRollCorrection(it) })
                    }

                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    SectionTitle(org.ncssar.rid2caltopo.btrx.BtrxBearingText.SECTION)
                    BtrxBearingSection()
                }
            }
        }
    }
    BtrxOtaSheetHost(enabled = true)
}

/**
 * Drone Pod IMU calibration (design doc section 29.3): Calibrate (level step at once),
 * then Start starboard step (countdown, then starboard down), results in plain words,
 * Retry starboard step after a failed one, Check and Clear saved calibration. Same as the
 * iPad's imuCalSection.
 */
@Composable
private fun ImuCalSection(
    s: org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.Snapshot,
    compassBring: BringIntoViewRequester,
) {
    val v = s.imuCal ?: return
    val gates = imuGates(s, v)
    Text(BtrxImuCal.calibratedLine(v), fontWeight = if (v.calibrated == true) FontWeight.SemiBold else FontWeight.Normal)
    Text(BtrxDeskPodText.IMU_CAL_HINT, style = MaterialTheme.typography.bodySmall)
    if (v.message.isNotEmpty()) {
        Text(
            v.message,
            color = if (v.step == BtrxImuCal.Step.FAILED) MaterialTheme.colorScheme.error else Color.Unspecified,
            fontWeight = if (v.step == BtrxImuCal.Step.CALIBRATED) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
    if (v.step == BtrxImuCal.Step.STBD_COUNTDOWN) {
        Text(BtrxDeskPodText.imuCalCountdown(v.countdownS), style = MaterialTheme.typography.headlineSmall)
    }
    val calReason = org.ncssar.rid2caltopo.btrx.BtrxUiGates.calibrate(gates)
    val showStarboard = v.canStartStarboard || v.step == BtrxImuCal.Step.STBD_READY ||
        v.step == BtrxImuCal.Step.STBD_COUNTDOWN || v.step == BtrxImuCal.Step.STBD
    val stbdReason = if (showStarboard) org.ncssar.rid2caltopo.btrx.BtrxUiGates.starboard(gates) else null
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (showStarboard) {
            Button(onClick = {
                BtrxManager.logUiTap(org.ncssar.rid2caltopo.btrx.BtrxUiLog.ID_IMU_STARBOARD, v.step.name.lowercase())
                BtrxManager.startImuCalStarboard()
            }, enabled = stbdReason == null) {
                Text(if (v.step == BtrxImuCal.Step.FAILED) BtrxDeskPodText.IMU_CAL_STBD_RETRY else BtrxDeskPodText.IMU_CAL_STBD)
            }
        }
        val first = v.step == BtrxImuCal.Step.IDLE
        val startLabel = if (first) BtrxDeskPodText.IMU_CAL_START else BtrxDeskPodText.IMU_CAL_START_AGAIN
        if (first && !showStarboard) {
            Button(onClick = {
                BtrxManager.logUiTap(org.ncssar.rid2caltopo.btrx.BtrxUiLog.ID_IMU_CALIBRATE, v.step.name.lowercase())
                BtrxManager.startImuCal()
            }, enabled = calReason == null) { Text(startLabel) }
        } else {
            OutlinedButton(onClick = {
                BtrxManager.logUiTap(org.ncssar.rid2caltopo.btrx.BtrxUiLog.ID_IMU_CALIBRATE, v.step.name.lowercase())
                BtrxManager.startImuCal()
            }, enabled = calReason == null) { Text(startLabel) }
        }
        if (v.canCancel) OutlinedButton(onClick = {
            BtrxManager.logUiTap(org.ncssar.rid2caltopo.btrx.BtrxUiLog.ID_IMU_CANCEL, v.step.name.lowercase())
            BtrxManager.cancelImuCal()
        }) { Text(BtrxDeskPodText.IMU_CAL_CANCEL) }
        if (v.canClose) TextButton(onClick = {
            BtrxManager.logUiTap(org.ncssar.rid2caltopo.btrx.BtrxUiLog.ID_IMU_CLOSE, v.step.name.lowercase())
            BtrxManager.closeImuCalResult()
        }) { Text(BtrxDeskPodText.IMU_CAL_CLOSE) }
    }
    DisabledReason(calReason ?: stbdReason)
    if (v.canCheckOrClear) {
        val checkReason = org.ncssar.rid2caltopo.btrx.BtrxUiGates.check(gates)
        val clearReason = org.ncssar.rid2caltopo.btrx.BtrxUiGates.clear(gates)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                BtrxManager.logUiTap(org.ncssar.rid2caltopo.btrx.BtrxUiLog.ID_IMU_CHECK, v.step.name.lowercase())
                BtrxManager.checkImuCal()
            }, enabled = checkReason == null) { Text(BtrxDeskPodText.IMU_CAL_CHECK) }
            OutlinedButton(onClick = {
                BtrxManager.logUiTap(org.ncssar.rid2caltopo.btrx.BtrxUiLog.ID_IMU_CLEAR, v.step.name.lowercase())
                BtrxManager.clearImuCal()
            }, enabled = clearReason == null) { Text(BtrxDeskPodText.IMU_CAL_CLEAR) }
        }
        DisabledReason(clearReason ?: checkReason)
    }
    CompassBlock(v.compass, gates, compassBring)
}

@Composable
private fun DisabledReason(text: String?) {
    if (text != null) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun imuGates(
    s: org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.Snapshot,
    v: org.ncssar.rid2caltopo.btrx.BtrxImuCal.View,
) = org.ncssar.rid2caltopo.btrx.BtrxUiGates.Input(
    paired = s.pairedPod != null,
    linkReady = s.link.phase == org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkPhase.READY && !s.bluetoothPausedForUsb,
    firmwareTooOld = s.podBuild is org.ncssar.rid2caltopo.btrx.BtrxPodBuild.Status.Old,
    step = v.step,
    waiting = v.waiting,
    compass = v.compass.state,
    canStart = v.canStart,
    canStartStarboard = v.canStartStarboard,
    canCheckOrClear = v.canCheckOrClear,
    canClear = v.canClear,
    canCompassStart = v.compass.canStart,
    canCompassEnd = v.compass.canEnd,
)

/**
 * Compass session on a BNO055 Drone Pod. No airframe field: this app has no airframe concept yet
 * (the request omits the tag). Every send is a tap on one of these buttons.
 */
@Composable
private fun CompassBlock(
    c: BtrxImuCal.CompassView,
    gates: org.ncssar.rid2caltopo.btrx.BtrxUiGates.Input,
    compassBring: BringIntoViewRequester,
) {
    val mag = c.calStatus?.let { org.ncssar.rid2caltopo.btrx.BtrxProtocol.calMag(it) } ?: 0
    val system = c.calStatus?.let { org.ncssar.rid2caltopo.btrx.BtrxProtocol.calSys(it) } ?: 0
    var confirmStop by remember { mutableStateOf(false) }
    Text(
        BtrxDeskPodText.IMU_COMPASS_TITLE,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 8.dp).bringIntoViewRequester(compassBring),
    )
    Text(BtrxDeskPodText.IMU_COMPASS_HINT, style = MaterialTheme.typography.bodySmall)
    val failed = c.state == BtrxImuCal.CompassState.NOT_SAVED || c.state == BtrxImuCal.CompassState.OVER_UNKNOWN
    if (c.message.isNotEmpty()) {
        Text(c.message, color = if (failed) MaterialTheme.colorScheme.error else Color.Unspecified)
    }
    if (c.state == BtrxImuCal.CompassState.OPEN) {
        LinearProgressIndicator(progress = { org.ncssar.rid2caltopo.btrx.BtrxRc32Text.progress(mag) }, modifier = Modifier.fillMaxWidth())
        Text(org.ncssar.rid2caltopo.btrx.BtrxRc32Text.guidance(mag, system))
        c.sessionElapsedS?.let { Text(BtrxDeskPodText.compassElapsed(it)) }
        c.calStatus?.let { Text(BtrxImuCal.calLine(it)) }
        BtrxImuCal.hdgLine(c.hdgQ, c.trusted)?.let { Text(it) }
        BtrxImuCal.fieldLine(c.magUt, c.fieldOff)?.let { Text(it) }
        if (c.fieldOff == true) Text(BtrxDeskPodText.IMU_FIELD_OFF, color = MaterialTheme.colorScheme.error)
        if (c.magUt == null && c.headingDeg == null && c.fieldOff == null) Text(BtrxDeskPodText.IMU_COMPASS_WAITING)
    } else if (c.state != BtrxImuCal.CompassState.STARTING && c.state != BtrxImuCal.CompassState.ENDING) {
        c.compassSaved?.let { Text(BtrxDeskPodText.compassSavedLine(it, c.hdgQ)) }
        if (c.repeatPartA == true) Text(BtrxDeskPodText.IMU_REPEAT_PART_A)
    }
    val startReason = org.ncssar.rid2caltopo.btrx.BtrxUiGates.compassStart(gates)
    val endReason = org.ncssar.rid2caltopo.btrx.BtrxUiGates.compassEnd(gates)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = {
            BtrxManager.logUiTap(org.ncssar.rid2caltopo.btrx.BtrxUiLog.ID_COMPASS_START, c.state.name.lowercase())
            BtrxManager.startImuCalCompass()
        }, enabled = startReason == null) { Text(BtrxDeskPodText.IMU_COMPASS_START) }
        OutlinedButton(onClick = {
            BtrxManager.logUiTap(org.ncssar.rid2caltopo.btrx.BtrxUiLog.ID_COMPASS_END, c.state.name.lowercase())
            if (org.ncssar.rid2caltopo.btrx.BtrxRc32Text.endNeedsConfirm(mag)) confirmStop = true
            else BtrxManager.endImuCalCompass()
        }, enabled = endReason == null) { Text(BtrxDeskPodText.IMU_COMPASS_END) }
        if (c.canClose) TextButton(onClick = { BtrxManager.closeImuCalCompass() }) { Text(BtrxDeskPodText.IMU_COMPASS_CLOSE) }
    }
    DisabledReason(startReason ?: endReason)
    if (c.canEnd) Text(BtrxDeskPodText.IMU_COMPASS_END_NOTE, style = MaterialTheme.typography.bodySmall)
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(org.ncssar.rid2caltopo.btrx.BtrxRc32Text.STOP_TITLE) },
            text = { Text(org.ncssar.rid2caltopo.btrx.BtrxRc32Text.STOP_BODY) },
            confirmButton = {
                TextButton(onClick = {
                    BtrxManager.logUiTap(org.ncssar.rid2caltopo.btrx.BtrxUiLog.ID_COMPASS_KEEP, c.state.name.lowercase())
                    confirmStop = false
                }) { Text(org.ncssar.rid2caltopo.btrx.BtrxRc32Text.KEEP) }
            },
            dismissButton = {
                TextButton(onClick = {
                    BtrxManager.logUiTap(org.ncssar.rid2caltopo.btrx.BtrxUiLog.ID_COMPASS_STOP, c.state.name.lowercase())
                    confirmStop = false
                    BtrxManager.endImuCalCompass()
                }) { Text(org.ncssar.rid2caltopo.btrx.BtrxRc32Text.STOP_ANYWAY) }
            },
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp))
}

private enum class Replacing { DESK_POD, DRONE_POD, REPAIR_DRONE_POD, REPAIR_HEARD_POD }

/**
 * "Pair drone pod" with none paired; "Re-pair Drone Pod" and "Replace Drone Pod" (both ask
 * first) once one is paired.
 */
@Composable
private fun PairOrReplaceButton(s: org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.Snapshot, onReplace: (Replacing) -> Unit, retry: Boolean = false) {
    if (s.pairedPod != null) {
        OutlinedButton(onClick = { onReplace(Replacing.REPAIR_DRONE_POD) }) { Text(BtrxDeskPodText.REPAIR_POD) }
        Button(onClick = { onReplace(Replacing.DRONE_POD) }) { Text(BtrxDeskPodText.REPLACE_POD) }
    } else Button(onClick = { BtrxManager.startPairing() }) { Text(if (retry) "Try again" else BtrxDeskPodText.PAIR_POD) }
}

@Composable
private fun PairingSection(s: org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.Snapshot, onReplace: (Replacing) -> Unit) {
    val p = s.pairing
    val active = p.step in org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.ACTIVE_STEPS
    if (p.step == PairStep.IDLE) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { PairOrReplaceButton(s, onReplace) }
        return
    }
    BtrxDeskPodText.steps(p, s.dronePodWaitingForNod, s.dronePodStaged).forEachIndexed { i, step ->
        val (mark, color) = when (step.status) {
            StepStatus.DONE -> "✓" to Color(0xFF2E7D32)
            StepStatus.FAILED -> "✗" to MaterialTheme.colorScheme.error
            StepStatus.ACTIVE -> "▶" to MaterialTheme.colorScheme.primary
            StepStatus.PENDING -> "○" to MaterialTheme.colorScheme.onSurfaceVariant
        }
        Row(verticalAlignment = Alignment.Top) {
            Text(mark, color = color, modifier = Modifier.width(24.dp), fontWeight = FontWeight.Bold)
            Column(Modifier.weight(1f)) {
                Text("${i + 1}. ${step.title}", fontWeight = if (step.status == StepStatus.ACTIVE) FontWeight.SemiBold else FontWeight.Normal)
                if (step.detail.isNotEmpty()) Text(step.detail, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    p.candidate?.warnings?.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    if (p.message.isNotEmpty()) {
        val color = when (p.step) {
            PairStep.FAILED -> MaterialTheme.colorScheme.error
            PairStep.PAIRED -> Color(0xFF2E7D32)
            else -> MaterialTheme.colorScheme.onSurface
        }
        Text(p.message, color = color, fontWeight = FontWeight.SemiBold)
    }
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (p.step == PairStep.POD_FOUND && !p.podStale) Button(onClick = { BtrxManager.confirmPod() }) { Text("Confirm pod") }
        if (active) OutlinedButton(onClick = { BtrxManager.cancelPairing() }) { Text("Cancel pairing") }
        if (!active) {
            PairOrReplaceButton(s, onReplace, retry = p.step == PairStep.FAILED)
            TextButton(onClick = { BtrxManager.clearPairingResult() }) { Text("Clear result") }
        }
    }
    Spacer(Modifier.fillMaxWidth().height(8.dp))
}

/** Top link of the BTRX pane (Developer Tools > BTRX): the BTRX page in the system browser (matches the iPad's Link). */
@Composable
private fun LearnMoreLink() {
    val context = LocalContext.current
    TextButton(
        onClick = {
            val intent = android.content.Intent(
                android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse(BtrxDeskPodText.LEARN_MORE_URL),
            ).addCategory(android.content.Intent.CATEGORY_BROWSABLE)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
                .onFailure { android.util.Log.w("DeskPodScreen", "No browser for ${BtrxDeskPodText.LEARN_MORE_URL}: $it") }
        },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp),
    ) { Text(BtrxDeskPodText.LEARN_MORE) }
}
