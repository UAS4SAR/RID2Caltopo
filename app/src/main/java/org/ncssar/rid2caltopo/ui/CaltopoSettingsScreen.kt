/*
 * Copyright (C) 2025 Ken Taylor
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 */
package org.ncssar.rid2caltopo.ui

import org.ncssar.rid2caltopo.data.Units
import org.ncssar.rid2caltopo.data.DisplayUnits

import org.ncssar.rid2caltopo.ui.AlertDialog

import org.opendroneid.android.bluetooth.DroneScoutBridgeMonitor
import org.ncssar.rid2caltopo.data.ProximityAlertConsent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ncssar.rid2caltopo.data.CaltopoPersonalCredentialSignIn
import org.ncssar.rid2caltopo.data.CaltopoPersonalLoginMode
import org.ncssar.rid2caltopo.data.CaltopoPersonalSession
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import kotlin.math.roundToInt
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.ncssar.rid2caltopo.ui.Dialog
import androidx.lifecycle.viewmodel.compose.viewModel
import org.ncssar.rid2caltopo.data.CaltopoClient
import org.ncssar.rid2caltopo.data.ExternalDisplayAlertRouting
import org.ncssar.rid2caltopo.data.ExternalDisplayContentMode
import org.ncssar.rid2caltopo.data.ExternalDisplayMode
import org.ncssar.rid2caltopo.data.RidLocationAccuracyPrefs
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import org.ncssar.rid2caltopo.data.OrgConfigManager

@Composable
fun CaltopoSettingsScreen(
    onDismiss: () -> Unit,
    onShowDeveloperTools: () -> Unit,
    onSelectIncident: () -> Unit,
    onPersonalAccountConnected: () -> Unit = {},
    onPersonalCredentialLoggedOut: () -> Unit = {},
    settingsViewModel: CaltopoSettingsViewModel = viewModel(),
    startAtProximity: Boolean = false
) {
    val initialUnits = remember { Units.current }
    var units by remember { mutableStateOf(initialUnits) }
    val savedBridgeWarningsMuted by DroneScoutBridgeMonitor.audioMuted.collectAsState()
    var bridgeWarningsMuted by remember { mutableStateOf(savedBridgeWarningsMuted) }
    val initialBridgeMuted = remember { savedBridgeWarningsMuted }
    var showRidMappingAdmin by remember { mutableStateOf(false) }
    val ridMappingCount = CaltopoClient.GetPersistedDroneSpecs().size
    val organizationName by settingsViewModel.organizationName.collectAsState()
    val droneOwnership by org.ncssar.rid2caltopo.data.OrgConfigManager.droneOwnership.collectAsState()
    val ownershipScope = rememberCoroutineScope()
    val appContext = LocalContext.current.applicationContext
    var ownershipDialog by remember { mutableStateOf(false) }
    var ownershipBusy by remember { mutableStateOf(false) }
    var ownershipMessage by remember { mutableStateOf("") }
    val trackFolder by settingsViewModel.trackFolder.collectAsState()
    val incident by settingsViewModel.incident.collectAsState()
    val opPeriod by settingsViewModel.opPeriod.collectAsState()
    val caltopoTeamId by settingsViewModel.caltopoTeamId.collectAsState()
    val caltopoCredentialId by settingsViewModel.caltopoCredentialId.collectAsState()
    val caltopoCredentialSecret by settingsViewModel.caltopoCredentialSecret.collectAsState()
    val caltopoConnectKey by settingsViewModel.caltopoConnectKey.collectAsState()
    val caltopoCredentialError by settingsViewModel.caltopoCredentialError.collectAsState()
    val trackerUrl by settingsViewModel.trackerUrl.collectAsState()
    val trackerApiKey by settingsViewModel.trackerApiKey.collectAsState()
    val usePeers by settingsViewModel.usePeers.collectAsState()
    val minDistance by settingsViewModel.minDistance.collectAsState()
    val newTrackDelay by settingsViewModel.newTrackDelay.collectAsState()
    val minimumLocationAccuracyCode by settingsViewModel.minimumLocationAccuracyCode.collectAsState()
    var showMinimumLocationAccuracyDialog by remember { mutableStateOf(false) }
    val bridgeCheckDistanceFeet by settingsViewModel.bridgeCheckDistanceFeet.collectAsState()
    val alarmVolumePercent by settingsViewModel.alarmVolumePercent.collectAsState()
    val maxIdleTimeInMinutes by settingsViewModel.maxIdleTimeInMinutes.collectAsState()
    val awaitingMaxIdleNeverConfirm by settingsViewModel.awaitingMaxIdleNeverConfirm.collectAsState()
    var pendingAfterMaxIdleConfirm by remember { mutableStateOf<(() -> Unit)?>(null) }
    val captureIncomingVideo by settingsViewModel.captureIncomingVideo.collectAsState()
    val mediaServerRestricted by settingsViewModel.mediaServerRestricted.collectAsState()
    val wifiRidScanningEnabled by settingsViewModel.wifiRidScanningEnabled.collectAsState()
    val remoteVideoControlEnabled by settingsViewModel.remoteVideoControlEnabled.collectAsState()
    val thumbnailRefreshSeconds by settingsViewModel.thumbnailRefreshSeconds.collectAsState()
    val proximityAlertSpacingFeet by settingsViewModel.proximityAlertSpacingFeet.collectAsState()
    val savedProximityConsent by ProximityAlertConsent.state.collectAsState()
    var proximityConsent by remember { mutableStateOf(savedProximityConsent) }
    val initialProximityEnabled = remember { savedProximityConsent.enabled }
    val savedAlertAllAircraft by ProximityAlertConsent.alertAllAircraft.collectAsState()
    var alertAllAircraft by remember { mutableStateOf(savedAlertAllAircraft) }
    val initialAlertAll = remember { savedAlertAllAircraft }
    DisposableEffect(Unit) {
        settingsViewModel.beginEditing()
        onDispose { settingsViewModel.discardEdits() }
    }
    val suspendedProximity by ProximityAlertCenter.isSuspended.collectAsState()
    val caltopoUrl by settingsViewModel.caltopoUrl.collectAsState()
    val notamEnabled by settingsViewModel.notamEnabled.collectAsState()
    val notamRadiusNm by settingsViewModel.notamRadiusNm.collectAsState()
    val notamRefreshIntervalSeconds by settingsViewModel.notamRefreshIntervalSeconds.collectAsState()
    val notamAutoRefresh by settingsViewModel.notamAutoRefresh.collectAsState()
    val notamStatus by settingsViewModel.notamStatus.collectAsState()
    val landRestrictionsEnabled by settingsViewModel.landRestrictionsEnabled.collectAsState()
    val landRestrictionsShowOnMap by settingsViewModel.landRestrictionsShowOnMap.collectAsState()
    val landRestrictionsAutoRefresh by settingsViewModel.landRestrictionsAutoRefresh.collectAsState()
    val landRestrictionsRadiusNm by settingsViewModel.landRestrictionsRadiusNm.collectAsState()
    val externalDisplayMode by settingsViewModel.externalDisplayMode.collectAsState()
    val externalDisplayContentMode by settingsViewModel.externalDisplayContentMode.collectAsState()
    val externalDisplayAutoOpen by settingsViewModel.externalDisplayAutoOpen.collectAsState()
    val externalDisplayReturnToPhoneOnly by settingsViewModel.externalDisplayReturnToPhoneOnly.collectAsState()
    val externalDisplayAllowInteraction by settingsViewModel.externalDisplayAllowInteraction.collectAsState()
    val externalDisplayAlertRouting by settingsViewModel.externalDisplayAlertRouting.collectAsState()
    var pendingExit by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun dirty() = units != initialUnits || settingsViewModel.hasUnsavedChanges() || bridgeWarningsMuted != initialBridgeMuted ||
        proximityConsent.enabled != initialProximityEnabled || alertAllAircraft != initialAlertAll
    fun saveAndContinue(action: () -> Unit, maxIdleNeverConfirmedByUser: Boolean = false) {
        pendingExit = null
        if (!settingsViewModel.saveSettings(maxIdleNeverConfirmedByUser)) {
            if (settingsViewModel.awaitingMaxIdleNeverConfirm.value) {
                pendingAfterMaxIdleConfirm = action
            }
            return
        }
        pendingAfterMaxIdleConfirm = null
        Units.save(units)
        if (bridgeWarningsMuted != initialBridgeMuted) DroneScoutBridgeMonitor.setAudioMuted(bridgeWarningsMuted)
        if (alertAllAircraft != initialAlertAll) ProximityAlertCenter.setAlertAllAircraft(alertAllAircraft)
        if (proximityConsent.enabled != initialProximityEnabled) {
            if (!proximityConsent.enabled) ProximityAlertCenter.disableAlerts()
            else {
                // Local draft confirmation already required every paragraph; persist only on Save.
                ProximityAlertConsent.requestEnable()
                ProximityAlertConsent.noticeParagraphs.indices.forEach { ProximityAlertConsent.toggleAcknowledgment(it) }
                ProximityAlertConsent.confirmEnable()
            }
        }
        pendingExit = null
        action()
    }
    val dismissAndSave = { saveAndContinue(onDismiss) }
    val discardAndClose = { settingsViewModel.discardEdits(); onDismiss() }
    fun requestExit(action: () -> Unit) {
        if (dirty()) pendingExit = action else action()
    }
    val showDeveloperTools = { requestExit(onShowDeveloperTools) }

    val settingsScroll = rememberScrollState()
    var proximityOffset by remember { mutableStateOf<Int?>(null) }
    var initialScrollDone by remember { mutableStateOf(false) }
    LaunchedEffect(startAtProximity, proximityOffset, settingsScroll.maxValue) {
        val offset = proximityOffset
        if (startAtProximity && !initialScrollDone && offset != null && settingsScroll.maxValue > 0) {
            settingsScroll.scrollTo(offset.coerceIn(0, settingsScroll.maxValue))
            initialScrollDone = true
        }
    }
    Dialog(onDismissRequest = { requestExit(onDismiss) }) {
        Card (modifier = Modifier.verticalScroll(settingsScroll)) {
            Column(
                modifier = Modifier.padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Settings", style = MaterialTheme.typography.headlineSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Units", modifier = Modifier.weight(1f))
                    DisplayUnits.entries.forEach { choice ->
                        Row(modifier = Modifier.selectable(selected = units == choice, onClick = { units = choice }, role = Role.RadioButton),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = units == choice, onClick = null)
                            Text(if (choice == DisplayUnits.IMPERIAL) "Imperial" else "Metric")
                        }
                    }
                }
                caltopoCredentialError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text("Changes apply only when you Save. Cancel discards edits. Map connection, sign-in, file deletion, and test actions are separate workflows.", style = MaterialTheme.typography.bodySmall)
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    "Administration",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "RID map entries are normally loaded from the organization QR code. " +
                        "Use this editor to review, add, or correct Remote ID mappings stored on this device.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = { showRidMappingAdmin = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("View or Edit RID Map Entries ($ridMappingCount)")
                }
                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    "Organization and operational defaults",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Drone Ownership", style = MaterialTheme.typography.labelLarge, modifier = Modifier.fillMaxWidth())
                OutlinedButton(onClick = {
                    ownershipBusy = true
                    ownershipScope.launch {
                        val editable = withContext(Dispatchers.IO) {
                            if (org.ncssar.rid2caltopo.data.AircraftOrganizationAccess.belongsToOrganization()) {
                                org.ncssar.rid2caltopo.data.AircraftOrganizationAccess.refresh()
                            }
                            org.ncssar.rid2caltopo.data.AircraftOrganizationAccess.canEdit()
                        }
                        ownershipBusy = false
                        if (editable) ownershipDialog = true
                        else ownershipMessage = "Read-only. This organization account cannot change Drone Ownership."
                    }
                }, enabled = !ownershipBusy, modifier = Modifier.fillMaxWidth()) { Text(when (droneOwnership) {
                    "streaming_device" -> "Drones streaming to this device"
                    "streaming_shared_incident" -> "Drones streaming to this device w/in same incident"
                    else -> "All detected drones"
                }) }
                Text(if (org.ncssar.rid2caltopo.data.AircraftOrganizationAccess.belongsToOrganization())
                    "Saved on this device. A config administrator distributes it by uploading organization configuration from System Admin."
                    else "Saved on this device.",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth())
                if (ownershipMessage.isNotEmpty()) Text(ownershipMessage, style = MaterialTheme.typography.bodySmall)
                SettingsHelpLabel("Organization designator")
                OutlinedTextField(
                    value = organizationName,
                    onValueChange = settingsViewModel::onOrganizationNameChanged,

                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Organization designator" }
                )
                SettingsHelpLabel("CalTopo track folder")
                OutlinedTextField(
                    value = trackFolder,
                    onValueChange = settingsViewModel::onTrackFolderChanged,

                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "CalTopo track folder" }
                )
                SettingsHelpLabel("Incident")
                StorageActionButton(onClick = onSelectIncident) { Text(incident) }
                SettingsHelpLabel("Operational period")
                OutlinedTextField(
                    value = opPeriod,
                    onValueChange = settingsViewModel::onOpPeriodChanged,

                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Operational period" }
                )

                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    "Personal Login Support",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth()
                )
                PersonalLoginSupportSetting(onPersonalAccountConnected, onPersonalCredentialLoggedOut)
                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    "CalTopo Teams Account",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth()
                )
                SettingsHelpLabel("Team ID")
                OutlinedTextField(
                    value = caltopoTeamId,
                    onValueChange = settingsViewModel::onCaltopoTeamIdChanged,

                    isError = caltopoCredentialError != null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Team ID" }
                )
                SettingsHelpLabel("Credential ID")
                OutlinedTextField(
                    value = caltopoCredentialId,
                    onValueChange = settingsViewModel::onCaltopoCredentialIdChanged,

                    isError = caltopoCredentialError != null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Credential ID" }
                )
                SettingsHelpLabel("Credential secret")
                OutlinedTextField(
                    value = caltopoCredentialSecret,
                    onValueChange = settingsViewModel::onCaltopoCredentialSecretChanged,

                    isError = caltopoCredentialError != null,
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Credential secret" }
                )
                SettingsHelpLabel("Connect Key")
                OutlinedTextField(
                    value = caltopoConnectKey,
                    onValueChange = settingsViewModel::onCaltopoConnectKeyChanged,

                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Connect Key" }
                )
                caltopoCredentialError?.let { error ->
                    Text(
                        text = error,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                SettingsHelpLabel("Domain and Port")
                OutlinedTextField(
                    value = caltopoUrl,
                    onValueChange = settingsViewModel::onCaltopoDomainAndPortChanged,

                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Domain and Port" }
                )

                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    "Tracker Coordination",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth()
                )
                SettingsHelpLabel("Tracker URL")
                OutlinedTextField(
                    value = trackerUrl,
                    onValueChange = settingsViewModel::onTrackerUrlChanged,

                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Tracker URL" }
                )
                SettingsHelpLabel("Tracker API key")
                OutlinedTextField(
                    value = trackerApiKey,
                    onValueChange = settingsViewModel::onTrackerApiKeyChanged,

                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Tracker API key" }
                )
                LabeledSwitch(
                    label = "Use tracker peers",
                    checked = usePeers,
                    onCheckedChange = settingsViewModel::onUsePeersChanged
                )
                Text(
                    "Manual tracker changes configure coordination only. FAA proxy access remains organization-QR-only and is cleared when these fields are manually changed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))
                Text("Bridge warnings", style = MaterialTheme.typography.titleMedium)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    SettingsHelpLabel("Bridge audio warnings", modifier = Modifier.weight(1f))
                    Switch(checked = !bridgeWarningsMuted,
                        onCheckedChange = { bridgeWarningsMuted = !it })
                }
                Text("Enabled when the app starts. Turning this off silences bridge warnings for this app session only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    "Traffic safety",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth()
                )
                LabeledSwitch(
                    label = "Wi-Fi RID scanning",
                    checked = wifiRidScanningEnabled,
                    onCheckedChange = settingsViewModel::onWifiRidScanningEnabledChanged
                )
                Text(
                    "Off by default to match Apple Bluetooth-only RID discovery. Controls Android Wi-Fi Beacon and Wi-Fi NAN RID discovery only. " +
                        "Bluetooth RID, DS100 bridge reception, and normal Wi-Fi remain active.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                UnitSettingField("Min Dist", minDistance, units, miles = false,
                    onChange = settingsViewModel::onMinDistanceChanged)
                SettingsHelpLabel("New Track Delay (s)")
                OutlinedTextField(
                    value = newTrackDelay,
                    onValueChange = { settingsViewModel.onNewTrackDelayChanged(it) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),

                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "New Track Delay (s)" }
                )
                SettingsHelpLabel("Minimum Location Accuracy", units = units)
                Button(
                    onClick = { showMinimumLocationAccuracyDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Minimum Location Accuracy: ${RidLocationAccuracyPrefs.labelForCode(minimumLocationAccuracyCode, units)}")
                }
                Text(
                    "RID positions less accurate than this threshold are retained as signal but are not added to the track.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )
                UnitSettingField("Bridge Check Distance", bridgeCheckDistanceFeet, units, miles = false,
                    onChange = settingsViewModel::onBridgeCheckDistanceFeetChanged)
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsHelpLabel("Audio Alarm Volume: $alarmVolumePercent%")
                    Slider(
                        value = alarmVolumePercent.toFloat(),
                        onValueChange = {
                            settingsViewModel.onAlarmVolumePercentChanged(it.toInt())
                        },
                        valueRange = 0f..100f,
                        steps = 19
                    )
                    Button(
                        onClick = { SpokenWarningCenter.requestAudioAlarmTest() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Audio Alarm Test (saved volume)")
                    }
                }
                SettingsHelpLabel("Max Idle Time (minutes)")
                OutlinedTextField(
                    value = maxIdleTimeInMinutes,
                    onValueChange = { settingsViewModel.onMaxIdleTimeInMinutesChanged(it) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),

                    supportingText = {
                        Text("RID messages and user interaction reset this timer. Default 30 minutes. Enter 0 to never close automatically (asks for confirmation).")
                    },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Max Idle Time (minutes)" }
                )
                Text("Standalone flights stay independent. Live aircraft coordination requires an incident map. Organization access and archive uploads remain available.")
                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    "Proximity Alerts",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth().onGloballyPositioned {
                        proximityOffset = it.positionInParent().y.roundToInt()
                    }
                )
                LabeledSwitch(
                    label = "Proximity alerts: ${if (!proximityConsent.enabled) "Off" else if (suspendedProximity) "Suspended" else "On"}",
                    checked = proximityConsent.enabled,
                    onCheckedChange = { enabled ->
                        proximityConsent = if (enabled) proximityConsent.requestEnable() else proximityConsent.disable()
                    }
                )
                Text("Optional alerts based on received telemetry. No alert does not mean the airspace is clear.")
                LabeledSwitch(
                    label = "Alert scope: ${if (alertAllAircraft) "All aircraft" else "Published only"}",
                    checked = alertAllAircraft,
                    onCheckedChange = { alertAllAircraft = it }
                )
                Text("Published only: pairs involving an aircraft claimed by this tablet. All aircraft: any received pair, including ignored or unconfirmed flights. This does not change recording or publishing.")
                UnitSettingField("Proximity Alert Spacing", proximityAlertSpacingFeet, units, miles = false,
                    onChange = settingsViewModel::onProximityAlertSpacingFeetChanged)

                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    "Video Streams",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth()
                )
                LabeledSwitch(
                    label = "Restrict media server access",
                    checked = mediaServerRestricted,
                    onCheckedChange = settingsViewModel::onMediaServerRestrictedChanged
                )
                Text("Accept controller RTMP streams while blocking direct media-server viewing from other devices. Playback and recording on this tablet and authorized R2C sharing remain available. Turn off only for trusted local viewers. Changing this setting restarts video.")
                var confirmCaptureOff by remember { mutableStateOf(false) }
                LabeledSwitch(
                    label = "Capture Streams",
                    checked = captureIncomingVideo,
                    onCheckedChange = { enabled ->
                        // Turning capture off loses flight video; ask first.
                        if (enabled) settingsViewModel.onCaptureIncomingVideoChanged(true) else confirmCaptureOff = true
                    }
                )
                if (confirmCaptureOff) {
                    AlertDialog(
                        onDismissRequest = { confirmCaptureOff = false },
                        title = { Text(CAPTURE_OFF_TITLE) },
                        text = { Text(CAPTURE_OFF_MESSAGE) },
                        confirmButton = {
                            TextButton(onClick = {
                                confirmCaptureOff = false
                                settingsViewModel.onCaptureIncomingVideoChanged(false)
                            }) { Text("Turn off") }
                        },
                        dismissButton = { TextButton(onClick = { confirmCaptureOff = false }) { Text("Keep on") } },
                    )
                }
                LabeledSwitch(
                    label = "Remote Video Control",
                    checked = remoteVideoControlEnabled,
                    onCheckedChange = settingsViewModel::onRemoteVideoControlEnabledChanged,
                )
                Text(
                    "When enabled, an authenticated requester chooses video quality after the link test without a per-request approval prompt. Only one viewer can use this tablet at a time.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                SettingsHelpLabel("Thumbnail & LiveTrack update interval")
                OutlinedTextField(
                    value = thumbnailRefreshSeconds,
                    onValueChange = { value ->
                        settingsViewModel.onThumbnailRefreshSecondsChanged(
                            value.filterIndexed { index, character ->
                                character.isDigit() || (character == '.' &&
                                    value.indexOf('.') == index)
                            }
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                        imeAction = ImeAction.Done,
                    ),

                    supportingText = {
                        Text("Thumbnail refresh interval: 0.5–60.0 seconds; default 5.0. CalTopo position updates use at least 1 second per aircraft, even with a lower setting. Lower values use more battery and data.")
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Thumbnail & LiveTrack update interval" },
                )

                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    "NOTAM / TFR",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = notamStatus,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))

                LabeledSwitch(
                    label = "FAA monitoring",
                    checked = notamEnabled,
                    onCheckedChange = settingsViewModel::onNotamEnabledChanged
                )

                UnitSettingField("NOTAM radius", notamRadiusNm, units, miles = true, enabled = notamEnabled,
                    onChange = settingsViewModel::onNotamRadiusNmChanged)

                SettingsHelpLabel("Refresh interval (seconds, minimum 1800)")
                OutlinedTextField(
                    value = notamRefreshIntervalSeconds,
                    onValueChange = { settingsViewModel.onNotamRefreshIntervalSecondsChanged(it.filter { ch -> ch.isDigit() }) },
                    enabled = notamEnabled && notamAutoRefresh,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),

                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Refresh interval (seconds, minimum 1800)" }
                )

                LabeledSwitch(
                    label = "Refresh automatically",
                    checked = notamAutoRefresh,
                    enabled = notamEnabled,
                    onCheckedChange = settingsViewModel::onNotamAutoRefreshChanged
                )

                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    "Land / Agency Restrictions",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    "Checks NPS units, National Wildlife Refuges, USFS wilderness, and Colorado parks and wildlife properties. Results distinguish land-use rules from FAA airspace restrictions and include agency follow-up links.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                )

                LabeledSwitch(
                    label = "Protected-land checks",
                    checked = landRestrictionsEnabled,
                    onCheckedChange = settingsViewModel::onLandRestrictionsEnabledChanged
                )
                LabeledSwitch(
                    label = "Show protected lands on map",
                    checked = landRestrictionsShowOnMap,
                    enabled = landRestrictionsEnabled,
                    onCheckedChange = settingsViewModel::onLandRestrictionsShowOnMapChanged
                )
                LabeledSwitch(
                    label = "Refresh protected lands automatically",
                    checked = landRestrictionsAutoRefresh,
                    enabled = landRestrictionsEnabled,
                    onCheckedChange = settingsViewModel::onLandRestrictionsAutoRefreshChanged
                )
                UnitSettingField("Boundary query radius", landRestrictionsRadiusNm, units, miles = true, enabled = landRestrictionsEnabled,
                    onChange = settingsViewModel::onLandRestrictionsRadiusNmChanged)

                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    "External Display",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(8.dp))

                SettingsHelpLabel("External display mode")
                SingleChoiceGroup(
                    options = ExternalDisplayMode.entries,
                    selected = externalDisplayMode,
                    label = { it.displayLabel },
                    onSelected = settingsViewModel::onExternalDisplayModeChanged
                )
                when (externalDisplayMode) {
                    ExternalDisplayMode.Off -> {
                        Text(
                            "RID2Caltopo will not manage the external display.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    ExternalDisplayMode.OsMirroring -> {
                        Text(
                            "RID2Caltopo will not open its own external window. Enable mirroring from Samsung/Android display controls.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    ExternalDisplayMode.AppManaged -> {
                        SettingsHelpLabel("Content")
                        SingleChoiceGroup(
                            options = ExternalDisplayContentMode.entries,
                            selected = externalDisplayContentMode,
                            label = { it.displayLabel },
                            onSelected = settingsViewModel::onExternalDisplayContentModeChanged
                        )
                        LabeledSwitch(
                            label = "Auto-open on connect",
                            checked = externalDisplayAutoOpen,
                            onCheckedChange = settingsViewModel::onExternalDisplayAutoOpenChanged
                        )
                        LabeledSwitch(
                            label = "Return to phone-only layout on disconnect",
                            checked = externalDisplayReturnToPhoneOnly,
                            onCheckedChange = settingsViewModel::onExternalDisplayReturnToPhoneOnlyChanged
                        )
                        LabeledSwitch(
                            label = "Allow external display interaction",
                            checked = externalDisplayAllowInteraction,
                            onCheckedChange = settingsViewModel::onExternalDisplayAllowInteractionChanged
                        )

                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "App-managed mode presents the selected streams/map layout independently on the attached display.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Spacer(modifier = Modifier.height(8.dp))
                        SettingsHelpLabel("Alert routing")
                        SingleChoiceGroup(
                            options = ExternalDisplayAlertRouting.entries,
                            selected = externalDisplayAlertRouting,
                            label = { it.displayLabel },
                            onSelected = settingsViewModel::onExternalDisplayAlertRoutingChanged
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))
                Row {
                    Button(onClick = dismissAndSave) {
                        Text("Save")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(onClick = discardAndClose) {
                        Text("Cancel")
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = showDeveloperTools,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Developer Tools")
                }
            }
        }
    }
    if (ownershipDialog) {
        AlertDialog(onDismissRequest = { ownershipDialog = false }, title = { Text("Drone Ownership") },
            text = {
                Column {
                    Text("Choose which detected drones prompt for ownership. This is saved on this device and takes effect immediately.")
                    listOf("all_detected" to "All detected drones", "streaming_device" to "Drones streaming to this device",
                        "streaming_shared_incident" to "Drones streaming to this device w/in same incident").forEach { (mode, label) ->
                        TextButton(onClick = {
                            ownershipDialog = false
                            val saved = org.ncssar.rid2caltopo.data.OrgConfigManager.setLocalDroneOwnership(appContext, mode)
                            if (saved) org.ncssar.rid2caltopo.app.R2CActivity.getR2CActivity()?.notifyDroneOwnershipChanged()
                            ownershipMessage = if (saved) {
                                if (org.ncssar.rid2caltopo.data.AircraftOrganizationAccess.belongsToOrganization())
                                    "Saved on this device. Upload organization configuration from System Admin to distribute it."
                                else "Saved on this device."
                            } else "Read-only. This organization account cannot change Drone Ownership."
                        }, enabled = !ownershipBusy) { Text(if (droneOwnership == mode) "✓ $label" else label) }
                    }
                }
            }, confirmButton = {}, dismissButton = { TextButton(onClick = { ownershipDialog = false }) { Text("Cancel") } })
    }
    pendingExit?.let { action ->
        AlertDialog(onDismissRequest = { pendingExit = null }, title = { Text("Unsaved Settings") },
            text = { Text("Save your changes, discard them, or keep editing?") },
            confirmButton = { TextButton(onClick = { saveAndContinue(action) }) { Text("Save Changes") } },
            dismissButton = {
                TextButton(onClick = { settingsViewModel.discardEdits(); pendingExit = null; action() }) { Text("Discard Changes") }
                TextButton(onClick = { pendingExit = null }) { Text("Keep Editing") }
            })
    }
    if (awaitingMaxIdleNeverConfirm) {
        AlertDialog(
            onDismissRequest = {
                settingsViewModel.cancelMaxIdleNeverConfirm()
                pendingAfterMaxIdleConfirm = null
            },
            title = { Text("Never auto-close?") },
            text = {
                Text("The app will keep running until you quit. It will keep the radio scanner and video relay running and drain the battery.")
            },
            confirmButton = {
                TextButton(onClick = {
                    val cont = pendingAfterMaxIdleConfirm ?: onDismiss
                    pendingAfterMaxIdleConfirm = null
                    saveAndContinue(cont, maxIdleNeverConfirmedByUser = true)
                }) { Text("Never auto-close") }
            },
            dismissButton = {
                TextButton(onClick = {
                    settingsViewModel.cancelMaxIdleNeverConfirm()
                    pendingAfterMaxIdleConfirm = null
                }) { Text("Cancel") }
            },
        )
    }
    if (showRidMappingAdmin) {
        RidMappingAdminDialog(onDismiss = { showRidMappingAdmin = false })
    }
    if (proximityConsent.noticePending) {
        AlertDialog(
            onDismissRequest = { proximityConsent = proximityConsent.cancel() },
            title = { Text(ProximityAlertConsent.TITLE) },
            text = {
                val consentScroll = rememberScrollState()
                val scrollbarColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                Column(
                    modifier = Modifier
                        .verticalScrollbar(consentScroll, scrollbarColor)
                        .verticalScroll(consentScroll)
                        .padding(end = 10.dp)
                ) {
                    ProximityAlertConsent.noticeParagraphs.forEachIndexed { index, paragraph ->
                        val checked = index in proximityConsent.acknowledged
                        // Whole row is one checkbox target; its accessibility label is the paragraph.
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .toggleable(
                                    value = checked,
                                    role = Role.Checkbox,
                                    onValueChange = { proximityConsent = proximityConsent.toggleAcknowledgment(index) }
                                )
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(paragraph, modifier = Modifier.weight(1f))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { proximityConsent = proximityConsent.confirmEnable() },
                    enabled = proximityConsent.canConfirm
                ) { Text(proximityConsent.confirmLabel) }
            },
            dismissButton = {
                TextButton(onClick = { proximityConsent = proximityConsent.cancel() }) { Text("Keep disabled") }
            }
        )
    }
    if (showMinimumLocationAccuracyDialog) {
        AlertDialog(
            onDismissRequest = { showMinimumLocationAccuracyDialog = false },
            title = { Text("Minimum Location Accuracy") },
            text = {
                Column {
                    listOf(9, 10, 11, 12).forEach { code ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = minimumLocationAccuracyCode == code,
                                onClick = {
                                    settingsViewModel.onMinimumLocationAccuracyCodeChanged(code)
                                    showMinimumLocationAccuracyDialog = false
                                }
                            )
                            Text(RidLocationAccuracyPrefs.labelForCode(code, units))
                        }
                    }
                }
            },
            confirmButton = {}
        )
    }
}

@Composable
private fun LabeledSwitch(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        SettingsHelpLabel(label, modifier = Modifier.weight(1f))
        Spacer(modifier = Modifier.width(16.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun <T> SingleChoiceGroup(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelected: (T) -> Unit
) {
    Column {
        options.forEach { option ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                RadioButton(
                    selected = option == selected,
                    onClick = { onSelected(option) }
                )
                Text(label(option))
            }
        }
    }
}

@Composable
private fun SettingsHelpLabel(title: String, modifier: Modifier = Modifier, units: DisplayUnits = Units.current) {
    var showing by remember { mutableStateOf(false) }
    TextButton(onClick = { showing = true }, modifier = modifier) {
        Text(title + "  ⓘ", textAlign = androidx.compose.ui.text.style.TextAlign.Start)
    }
    if (showing) {
        AlertDialog(
            onDismissRequest = { showing = false },
            title = { Text(title.substringBefore(":")) },
            text = { Text(SettingsFieldHelp.description(title, units), modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { showing = false }) { Text("Done") } }
        )
    }
}

/** Always-visible thumb so long or large-text dialog content is obviously scrollable. */
private fun Modifier.verticalScrollbar(state: ScrollState, color: Color): Modifier = drawWithContent {
    drawContent()
    if (state.maxValue <= 0 || state.maxValue == Int.MAX_VALUE) return@drawWithContent
    val width = 4.dp.toPx()
    val viewport = size.height
    val thumbHeight = (viewport * viewport / (viewport + state.maxValue)).coerceAtLeast(24.dp.toPx())
    val thumbTop = (viewport - thumbHeight) * state.value / state.maxValue
    drawRoundRect(
        color = color,
        topLeft = Offset(size.width - width, thumbTop),
        size = Size(width, thumbHeight),
        cornerRadius = CornerRadius(width / 2)
    )
}

@Composable
private fun PersonalLoginSupportSetting(
    onPersonalAccountConnected: () -> Unit,
    onPersonalCredentialLoggedOut: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(org.ncssar.rid2caltopo.data.CaltopoPersonalAccountConnection.loginMode) }
    var summary by remember { mutableStateOf("Not connected") }
    var busy by remember { mutableStateOf(false) }
    var showSyncPrompt by remember { mutableStateOf(false) }
    var showLogOutPrompt by remember { mutableStateOf(false) }
    var credentialRevision by remember { mutableStateOf(0L) }
    LaunchedEffect(mode) {
        if (mode != CaltopoPersonalLoginMode.CREDENTIALS) return@LaunchedEffect
        val revision = credentialRevision
        val prepared = withContext(Dispatchers.IO) {
            val status = org.ncssar.rid2caltopo.data.CaltopoPersonalAccountConnection.status("caltopo.com")
            if (status != null && !status.revoked) "Connected as ${status.displayName}" else "Not connected"
        }
        if (revision == credentialRevision) summary = prepared
    }
    Text(
        "Choose how this device signs in to a personal CalTopo account. Teams credentials are unchanged.",
        style = MaterialTheme.typography.bodySmall
    )
    listOf(
        CaltopoPersonalLoginMode.CREDENTIALS to "Credentials",
        CaltopoPersonalLoginMode.SESSION_COOKIES to "Session Cookies"
    ).forEach { (value, label) ->
        Row(
            modifier = Modifier.fillMaxWidth().selectable(
                selected = mode == value,
                onClick = {
                    if (mode == value || busy) return@selectable
                    credentialRevision++
                    busy = true
                    scope.launch {
                        withContext(Dispatchers.IO) { CaltopoPersonalCredentialSignIn.switchMode(context, value) }
                        CaltopoPersonalSession.suspendPersonalSelection()
                        mode = value
                        busy = false
                    }
                },
                role = Role.RadioButton
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = mode == value, onClick = null)
            Text(label, modifier = Modifier.padding(start = 8.dp))
        }
    }
    if (mode == CaltopoPersonalLoginMode.CREDENTIALS) {
        Text(summary, style = MaterialTheme.typography.bodyMedium)
        CaltopoSyncAccountPrompt(
            visible = showSyncPrompt,
            onContinue = {
                showSyncPrompt = false
                credentialRevision++
                busy = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) { runCatching { CaltopoPersonalCredentialSignIn.connect(context) } }
                    result.onSuccess {
                        CaltopoPersonalCredentialSignIn.publishCatalog(it.catalog)
                        onPersonalAccountConnected()
                    }
                    summary = result.fold(
                        onSuccess = { "Connected as ${it.status.displayName}" },
                        onFailure = { it.message ?: "CalTopo sign-in failed." }
                    )
                    busy = false
                }
            },
            onDismiss = { showSyncPrompt = false }
        )
        Button(
            onClick = { showSyncPrompt = true },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (busy) "Waiting for CalTopo…" else "Sign in") }
        if (showLogOutPrompt) {
            AlertDialog(
                onDismissRequest = { showLogOutPrompt = false },
                title = { Text("Log out") },
                text = { Text(org.ncssar.rid2caltopo.data.CaltopoPersonalAccountConnection.LOG_OUT_PROMPT) },
                confirmButton = {
                    TextButton(onClick = {
                        showLogOutPrompt = false
                        credentialRevision++
                        busy = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { runCatching { CaltopoPersonalCredentialSignIn.logOut() } }
                                CaltopoPersonalSession.suspendPersonalSelection()
                                onPersonalCredentialLoggedOut()
                                summary = "Not connected"
                            } finally {
                                busy = false
                            }
                        }
                    }) { Text("Log out") }
                },
                dismissButton = { TextButton(onClick = { showLogOutPrompt = false }) { Text("Cancel") } }
            )
        }
        if (summary != "Not connected") {
            TextButton(
                onClick = { showLogOutPrompt = true },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) { Text("Log out") }
        }
        Text(
            "Log out removes the account credential from this device and returns to the team account.",
            style = MaterialTheme.typography.bodySmall
        )
        Text(
            "Switching to Session Cookies stops using this credential. A saved browser session is not used while Credentials is selected.",
            style = MaterialTheme.typography.bodySmall
        )
    } else {
        Text(
            "Personal maps use the existing browser sign-in. The account credential, if any, stays on this device until you log out and is not used.",
            style = MaterialTheme.typography.bodySmall
        )
    }
}

/** Keep partially typed decimals in the field; round only the native integer configuration. */
@Composable
private fun UnitSettingField(label: String, native: String, units: DisplayUnits, miles: Boolean = false,
    enabled: Boolean = true, onChange: (String) -> Unit) {
    val factor = if (miles) (if (units == DisplayUnits.METRIC) 1.609344 else 1.0)
        else (if (units == DisplayUnits.METRIC) 0.3048 else 1.0)
    var text by remember(units) { mutableStateOf(native.toDoubleOrNull()?.let { units.number(it * factor, 2).trimEnd('0').trimEnd('.') } ?: native) }
    var lastNative by remember(units) { mutableStateOf(native) }
    LaunchedEffect(native) {
        if (native != lastNative) {
            text = native.toDoubleOrNull()?.let { units.number(it * factor, 2).trimEnd('0').trimEnd('.') } ?: native
            lastNative = native
        }
    }
    SettingsHelpLabel(label, units = units)
    OutlinedTextField(value = text, onValueChange = {
        text = it
        lastNative = it.toDoubleOrNull()?.takeIf { n -> n.isFinite() && n >= 0 }?.let { n -> kotlin.math.round(n / factor).toLong().toString() } ?: ""
        onChange(lastNative)
    }, label = { Text("$label (${if (miles) units.distanceUnit else units.lengthUnit})") },
        enabled = enabled, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "$label (${if (miles) units.distanceUnit else units.lengthUnit})" })
}

internal const val CAPTURE_OFF_TITLE = "Turn off Capture Streams?"
internal const val CAPTURE_OFF_MESSAGE =
    "Live video still works, but incoming drone streams will not be recorded on this tablet until you turn capture back on."
