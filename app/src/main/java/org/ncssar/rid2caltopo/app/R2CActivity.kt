/*
 * Copyright (C) 2025 Ken Taylor
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 */


package org.ncssar.rid2caltopo.app

import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.fillMaxSize
import StreamsLayoutMode
import StreamsViewModel
import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.hardware.biometrics.BiometricPrompt
import android.hardware.biometrics.BiometricManager
import android.app.KeyguardManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.CancellationSignal
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.saveable.rememberSaveable
import org.ncssar.rid2caltopo.video.OpenCapturedVideoDocument
import org.ncssar.rid2caltopo.video.resolveCapturedVideoDisplayName
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import org.ncssar.rid2caltopo.ui.AlertDialog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.ActivityCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.savedstate.SavedStateRegistryOwner
import com.google.android.material.snackbar.Snackbar
import org.ncssar.rid2caltopo.BuildConfig
import org.ncssar.rid2caltopo.btrx.BtrxManager
import org.ncssar.rid2caltopo.data.CaltopoClient
import org.ncssar.rid2caltopo.data.CaltopoPersonalSession
import org.ncssar.rid2caltopo.mapping.MappingWorkRuntime
import org.ncssar.rid2caltopo.data.CaltopoClient.CTDebug
import org.ncssar.rid2caltopo.data.CaltopoClient.CTError
import org.ncssar.rid2caltopo.data.MutualAidProfileManager
import org.ncssar.rid2caltopo.data.MutualAidPackageTransferManager
import org.ncssar.rid2caltopo.data.MutualAidPackageTransferToken
import org.ncssar.rid2caltopo.data.MutualAidToken
import org.ncssar.rid2caltopo.data.OrgConfigManager
import org.ncssar.rid2caltopo.data.OrgConfigToken
import org.ncssar.rid2caltopo.data.R2cRuntimeRegistry
import org.ncssar.rid2caltopo.data.CaltopoMap
import org.ncssar.rid2caltopo.data.CaltopoLiveTrack
import org.ncssar.rid2caltopo.data.ExternalDisplayAlertRouting
import org.ncssar.rid2caltopo.data.ExternalDisplayConfig
import org.ncssar.rid2caltopo.data.ExternalDisplayMode
import org.ncssar.rid2caltopo.data.ExternalDisplayPrefs
import org.ncssar.rid2caltopo.data.FaaConfigManager
import org.ncssar.rid2caltopo.data.FaaConfigToken
import org.ncssar.rid2caltopo.data.R2CMqttManager
import org.ncssar.rid2caltopo.data.TrackerEnrollmentClient
import org.ncssar.rid2caltopo.data.TrackerDeviceReplacementCandidate
import org.ncssar.rid2caltopo.data.AndroidDeviceIdentity
import org.ncssar.rid2caltopo.data.PeerCoordinator
import org.ncssar.rid2caltopo.data.VideoThumbnailRefreshPolicy
import org.ncssar.rid2caltopo.data.VideoThumbnailRefreshPrefs
import org.ncssar.rid2caltopo.data.VideoStreamViewRequest
import org.ncssar.rid2caltopo.data.VideoMediaOffer
import org.ncssar.rid2caltopo.data.RecordingDownloadRequest
import org.ncssar.rid2caltopo.data.ManagedVideoMediaPeer
import org.ncssar.rid2caltopo.data.ManagedVideoStreamAdvertisement
import org.ncssar.rid2caltopo.airspace.AirspaceCenter
import org.ncssar.rid2caltopo.landrestrictions.LandRestrictionCenter
import org.ncssar.rid2caltopo.notam.NotamCenter
import org.ncssar.rid2caltopo.ui.ActiveScreen
import org.ncssar.rid2caltopo.ui.CaltopoSettingsScreen
import org.ncssar.rid2caltopo.ui.ControllerSignalStrengthAlertHost
import org.ncssar.rid2caltopo.ui.DroneScoutBridgeAlertHost
import org.ncssar.rid2caltopo.ui.DroneSignalLossAlertHost
import org.ncssar.rid2caltopo.ui.DroneSpecConfirmationDialog
import org.ncssar.rid2caltopo.ui.shouldPresentDroneConfirmation
import org.ncssar.rid2caltopo.ui.ApplicationTerms
import org.ncssar.rid2caltopo.ui.TermsAcceptance
import org.ncssar.rid2caltopo.ui.TermsAcceptanceStore
import org.ncssar.rid2caltopo.ui.LAUNCH_DISCLAIMER_TEXT
import org.ncssar.rid2caltopo.ui.LaunchDisclaimerScreen
import org.ncssar.rid2caltopo.ui.MainScreen
import org.ncssar.rid2caltopo.ui.MutualAidPackageImportDialog
import org.ncssar.rid2caltopo.ui.ProximityAlertCenter
import org.ncssar.rid2caltopo.ui.ProximityAlertHost
import org.ncssar.rid2caltopo.ui.R2CViewModel
import org.ncssar.rid2caltopo.ui.R2CViewModelFactory
import org.ncssar.rid2caltopo.ui.ScannerScreen
import org.ncssar.rid2caltopo.ui.SpokenWarningAlertHost
import org.ncssar.rid2caltopo.ui.AlertSpeechCoordinator
import org.ncssar.rid2caltopo.ui.SpokenWarningCenter
import org.ncssar.rid2caltopo.ui.SpokenWarningKind
import org.ncssar.rid2caltopo.ui.theme.RID2CaltopoTheme
import org.ncssar.rid2caltopo.video.AndroidMapOfflinePrepCoordinator
import org.ncssar.rid2caltopo.video.StreamsScreen
import org.ncssar.rid2caltopo.video.ManagedVideoStreamPresence
import org.ncssar.rid2caltopo.data.RecordingSaveProgress
import org.ncssar.rid2caltopo.video.ManagedVideoSessionRecordingCatalog
import org.ncssar.rid2caltopo.video.ManagedVideoThumbnailStore
import org.ncssar.rid2caltopo.video.ffmpeg.FfmpegBridge
import org.ncssar.rid2caltopo.video.nominalManagedVideoSourceFps
import org.ncssar.rid2caltopo.video.StreamRegistry
import org.opendroneid.android.Constants
import org.opendroneid.android.bluetooth.BluetoothScanner
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private const val EXTRA_OPEN_STREAMS_QUALIFICATION =
    "org.ncssar.rid2caltopo.extra.OPEN_STREAMS_QUALIFICATION"

internal fun buildLogArchiveEntryName(rawName: String?): String {
    var baseName = rawName?.trim().orEmpty().ifBlank { "log_unknown" }
    while (baseName.lowercase(Locale.US).endsWith(".txt.txt")) {
        baseName = baseName.dropLast(4)
    }
    return if (baseName.lowercase(Locale.US).endsWith(".txt")) baseName else "$baseName.txt"
}

internal fun isDiagnosticBundleFile(rawName: String?, mimeType: String?): Boolean {
    val extension = rawName?.substringAfterLast('.', missingDelimiterValue = "")?.lowercase(Locale.US)
    return extension == "txt" || extension == "json" || mimeType == "text/plain"
}

internal fun buildDiagnosticArchiveEntryName(relativePath: String, mimeType: String?): String {
    val normalized = relativePath.trim('/').ifBlank { "log_unknown" }
    val parent = normalized.substringBeforeLast('/', missingDelimiterValue = "")
    val leaf = normalized.substringAfterLast('/')
    val extension = leaf.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.US)
    val archiveLeaf = if (extension == "json" || mimeType == "application/json") {
        leaf
    } else {
        buildLogArchiveEntryName(leaf)
    }
    return if (parent.isBlank()) archiveLeaf else "$parent/$archiveLeaf"
}

internal fun redactDiagnosticLogText(text: String): String =
    text.lineSequence().joinToString("\n") { line ->
        CaltopoClient.RedactLocationFromDiagnosticMessage(line)
    }

internal fun shouldShowBluetoothDisabledPanel(
    adapterPresent: Boolean,
    bluetoothEnabled: Boolean,
): Boolean = adapterPresent && !bluetoothEnabled

internal fun shouldClearTemporaryLocationOverrideOnCreate(
    hasSavedInstanceState: Boolean,
): Boolean = !hasSavedInstanceState

internal fun organizationAccessAuthenticationRequired(
    organizationName: String?,
    trackerOrganizationConfigured: Boolean,
    caltopoTeamsAccountConfigured: Boolean,
    personalCaltopoLoginConfigured: Boolean = false,
): Boolean = !organizationName.isNullOrBlank() ||
    trackerOrganizationConfigured ||
    caltopoTeamsAccountConfigured || personalCaltopoLoginConfigured

internal enum class OrganizationExternalFlow {
    ARCHIVE_DIRECTORY_PICKER,
    CONFIG_QR_SCANNER,
    CAPTURED_VIDEO_PICKER,
    TRACKER_REAUTHENTICATION_BROWSER,
}

/** What a protected-access request should do; see requestOrganizationAccessAuthentication(). */
internal enum class OrganizationAccessRequestAction { SHOW_UNLOCKED, ACCEPT_SYSTEM_UNLOCK, WAIT_FOR_SYSTEM_UNLOCK, PROMPT }

/**
 * A completed OS unlock after a screen lock is the device owner's authentication: accept it instead of
 * asking for the PIN again. Automatic requests wait for that unlock; only an explicit Unlock tap prompts
 * while the device still reports itself locked.
 */
internal fun organizationAccessRequestAction(
    sessionAuthenticated: Boolean,
    awaitingSystemUnlock: Boolean,
    deviceSecure: Boolean,
    deviceLocked: Boolean,
    userRequested: Boolean,
): OrganizationAccessRequestAction = when {
    sessionAuthenticated -> OrganizationAccessRequestAction.SHOW_UNLOCKED
    awaitingSystemUnlock && deviceSecure && !deviceLocked -> OrganizationAccessRequestAction.ACCEPT_SYSTEM_UNLOCK
    awaitingSystemUnlock && !userRequested -> OrganizationAccessRequestAction.WAIT_FOR_SYSTEM_UNLOCK
    else -> OrganizationAccessRequestAction.PROMPT
}

internal class OrganizationAccessSession {
    private var authenticated = false
    private var trustedExternalFlow: OrganizationExternalFlow? = null
    private var screenLockedAtElapsedRealtimeMs: Long? = null

    @Synchronized
    fun markAuthenticated() {
        authenticated = true
        screenLockedAtElapsedRealtimeMs = null
    }

    @Synchronized
    fun beginTrustedExternalFlow(flow: OrganizationExternalFlow): Boolean {
        if (!authenticated || trustedExternalFlow != null) return false
        trustedExternalFlow = flow
        return true
    }

    @Synchronized
    fun completeTrustedExternalFlow(flow: OrganizationExternalFlow) {
        if (trustedExternalFlow == flow) trustedExternalFlow = null
    }

    @Synchronized
    fun activityStopped(
        isChangingConfigurations: Boolean,
        screenOffElapsedRealtimeMs: Long? = null,
    ): Boolean {
        if (screenOffElapsedRealtimeMs != null && screenLockedAtElapsedRealtimeMs == null) {
            invalidateForScreenLock(screenOffElapsedRealtimeMs)
        }
        if (authenticated && (isChangingConfigurations || trustedExternalFlow != null)) {
            return true
        }
        if (screenLockedAtElapsedRealtimeMs != null) {
            authenticated = false
            return false
        }
        // The operating system already protects an unlocked device from access by a
        // non-owner. Keep the app session across ordinary backgrounding and invalidate it
        // only when the screen-lock receiver reports a real device lock.
        return authenticated
    }

    @Synchronized
    fun invalidateForScreenLock(screenOffElapsedRealtimeMs: Long) {
        // Retain the flow marker so its eventual result can still be consumed, but
        // require authentication before protected app content is shown again.
        // onStop and ACTION_SCREEN_OFF can report the same lock in either order.
        // Preserve the original handoff (and its timestamp) on repeated reports.
        val canResumeFromSystemUnlock = authenticated || screenLockedAtElapsedRealtimeMs != null
        authenticated = false
        screenLockedAtElapsedRealtimeMs = (screenLockedAtElapsedRealtimeMs ?: screenOffElapsedRealtimeMs).takeIf {
            canResumeFromSystemUnlock
        }
    }

    @Synchronized
    fun authenticateFromSystemUnlock(
        authenticationElapsedRealtimeMs: Long,
        deviceLocked: Boolean,
    ): Boolean {
        val screenLockTime = screenLockedAtElapsedRealtimeMs ?: return false
        if (deviceLocked || authenticationElapsedRealtimeMs < screenLockTime) return false
        authenticated = true
        screenLockedAtElapsedRealtimeMs = null
        return true
    }

    /**
     * Accepts the OS unlock that ended a screen lock, read directly from KeyguardManager so it does not
     * depend on USER_PRESENT delivery or Android 15 authentication-time reporting. Grants nothing beyond the
     * USER_PRESENT path: only a session that was authenticated when the screen locked, on a secure device
     * that the OS reports unlocked.
     */
    @Synchronized
    fun authenticateFromCompletedSystemUnlock(deviceSecure: Boolean, deviceLocked: Boolean): Boolean {
        if (screenLockedAtElapsedRealtimeMs == null || !deviceSecure || deviceLocked) return false
        authenticated = true
        screenLockedAtElapsedRealtimeMs = null
        return true
    }

    /** Accept a recent OS-verified credential, including a device unlock before app launch. */
    @Synchronized
    fun authenticateFromRecentSystemCredential(
        authenticationElapsedRealtimeMs: Long,
        nowElapsedRealtimeMs: Long,
        deviceSecure: Boolean,
        deviceLocked: Boolean,
    ): Boolean {
        if (!deviceSecure || deviceLocked ||
            nowElapsedRealtimeMs - authenticationElapsedRealtimeMs !in 0L..60_000L
        ) return false
        authenticated = true
        screenLockedAtElapsedRealtimeMs = null
        return true
    }

    /**
     * The in-app prompt ended without success. A prompt the screen-off handler cancelled keeps a pending
     * system-unlock handoff, so the device unlock that follows still counts.
     */
    @Synchronized
    fun authenticationPromptAbandoned(cancelledByScreenLock: Boolean) {
        if (cancelledByScreenLock) {
            authenticated = false
            return
        }
        invalidate()
    }

    @Synchronized
    fun authenticateFromUserPresent(): Boolean {
        if (screenLockedAtElapsedRealtimeMs == null) return false
        authenticated = true
        screenLockedAtElapsedRealtimeMs = null
        return true
    }

    @Synchronized
    fun isAuthenticated(): Boolean = authenticated

    @Synchronized
    fun isAwaitingSystemUnlock(): Boolean = screenLockedAtElapsedRealtimeMs != null

    @Synchronized
    fun invalidate() {
        authenticated = false
        trustedExternalFlow = null
        screenLockedAtElapsedRealtimeMs = null
    }
}

internal fun beginTrustedExternalFlowWhenRequired(
    authenticationRequired: Boolean,
    beginAuthenticatedFlow: () -> Boolean
): Boolean = !authenticationRequired || beginAuthenticatedFlow()

private val organizationAccessSession = OrganizationAccessSession()

private fun configuredAccessAuthenticationRequired(): Boolean =
    CaltopoClient.GetCaltopoCredentials().let { credentials ->
        organizationAccessAuthenticationRequired(
            CaltopoClient.GetHomeOrgName(),
            CaltopoClient.GetHomeTrackerApiKey().isNotBlank() &&
                CaltopoClient.GetHomeTrackerUrlPfx().isNotBlank(),
            !credentials.teamId.isNullOrBlank() &&
                !credentials.credentialId.isNullOrBlank() &&
                !credentials.credentialSecret.isNullOrBlank(),
            CaltopoPersonalSession.loginProtectionRequired,
        )
    }

private enum class OrganizationAccessState {
    LOCKED,
    WAITING_FOR_SYSTEM_UNLOCK,
    AUTHENTICATING,
    UNLOCKED,
    DEVICE_SECURITY_REQUIRED,
}

@Composable
private fun OrganizationAccessGate(
    protectedAccountName: String,
    state: OrganizationAccessState,
    errorMessage: String?,
    onUnlock: () -> Unit,
    onOpenSecuritySettings: () -> Unit,
    onQuit: () -> Unit,
) {
    if (state == OrganizationAccessState.WAITING_FOR_SYSTEM_UNLOCK) {
        // A separate opaque, modal window covers the retained page, including its
        // existing menus/dialogs, without disposing the page's remembered state.
        org.ncssar.rid2caltopo.ui.Dialog(
            onDismissRequest = {},
            properties = DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn,
            ),
        ) {
            androidx.compose.material3.Surface(modifier = Modifier.fillMaxSize()) {}
        }
        return
    }
    val deviceSecurityRequired = state == OrganizationAccessState.DEVICE_SECURITY_REQUIRED
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
        title = { Text("Protected access locked") },
        text = {
            Column {
                Text(
                    if (deviceSecurityRequired) {
                        "Set up a device PIN, pattern, password, or biometrics in system " +
                            "Settings before using the $protectedAccountName configuration."
                    } else {
                        "Authenticate with this device's biometric, PIN, pattern, or password " +
                            "to access $protectedAccountName maps and settings."
                    }
                )
                errorMessage?.takeIf { it.isNotBlank() }?.let { Text(it) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = state != OrganizationAccessState.AUTHENTICATING,
                onClick = if (deviceSecurityRequired) onOpenSecuritySettings else onUnlock,
            ) {
                Text(
                    when {
                        deviceSecurityRequired -> "Open security settings"
                        state == OrganizationAccessState.AUTHENTICATING -> "Authenticating…"
                        else -> "Unlock"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onQuit) { Text("Close app") }
        },
    )
}

/**
 * A finish without Quit (Recents swipe) hands the shutdown to the running ScanningService, which
 * keeps the process alive until it is done. Quit keeps its own path (services stopped first).
 */
internal fun shouldServiceOwnShutdown(exitRequested: Boolean, serviceRunning: Boolean): Boolean =
    !exitRequested && serviceRunning

internal fun shouldShutdownOnActivityDestroy(
    isPrimaryActivity: Boolean,
    isFinishing: Boolean,
    isChangingConfigurations: Boolean,
): Boolean = isPrimaryActivity && isFinishing && !isChangingConfigurations

internal enum class AppBackAction {
    REQUEST_EXIT_CONFIRMATION,
    RETURN_TO_MAIN,
}

internal fun appBackAction(activeScreen: ActiveScreen): AppBackAction =
    if (activeScreen == ActiveScreen.MAIN || activeScreen == ActiveScreen.STREAMS) {
        AppBackAction.REQUEST_EXIT_CONFIRMATION
    } else {
        AppBackAction.RETURN_TO_MAIN
    }

private enum class AppExitRequestSource(val logValue: String) {
    SYSTEM_BACK("system_back"),
    QUIT_MENU("quit_menu"),
    BLUETOOTH_DISABLED("bluetooth_disabled"),
    DISCLAIMER_DECLINED("disclaimer_declined"),
}

@Composable
private fun ConfirmAppExitDialog(
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
        title = { Text("Close RID2Caltopo?") },
        text = {
            Text(
                "Closing the app stops active tracking, Remote ID reception, and video. " +
                    "Keep it open during a flight."
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Close app")
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("Keep app open")
            }
        },
    )
}

/** Shown after Close is confirmed while a recording is still being saved. */
@Composable
private fun SavingVideoBeforeQuitDialog(onCloseNow: () -> Unit) {
    var tick by remember { mutableStateOf(0) }
    val appearedAt = remember { SystemClock.elapsedRealtime() }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            tick += 1
        }
    }
    val progress = RecordingSaveProgress.current
    // [tick] is read so this dialog recomposes about once a second while the save continues.
    val elapsedMs = SystemClock.elapsedRealtime() - appearedAt + if (tick < 0) 0L else 0L
    val body = RecordingQuitPolicy.savingPanelText(
        step = progress?.step,
        bytesDone = progress?.bytesDone,
        bytesTotal = progress?.bytesTotal,
        elapsedMs = elapsedMs,
    )
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
        title = { Text(RecordingQuitPolicy.SAVING_TITLE) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onCloseNow) {
                Text(RecordingQuitPolicy.CLOSE_NOW)
            }
        },
    )
}

@Composable
private fun BluetoothDisabledDialog(
    onOpenBluetoothSettings: () -> Unit,
    onContinue: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onContinue,
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
        title = { Text("Bluetooth is disabled") },
        text = {
            Text(
                "Bluetooth is disabled. Bluetooth Remote ID broadcasts, including those relayed by a bridge, will not be detected. Video and SEI telemetry can continue."
            )
        },
        confirmButton = {
            TextButton(onClick = onOpenBluetoothSettings) {
                Text("Open Bluetooth Settings")
            }
        },
        dismissButton = {
            TextButton(onClick = onContinue) {
                Text("Continue")
            }
        },
    )
}

@Composable
private fun TrackerReauthenticationDialog(
    onSignIn: () -> Unit,
    onContinueOffline: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onContinueOffline,
        title = { Text("Tracker sign-in required") },
        text = {
            Text(
                "Sign in with an authorized organization account to restore Tracker " +
                    "sharing and online organization services. RID, video, maps, and " +
                    "your existing CalTopo configuration remain available."
            )
        },
        confirmButton = {
            TextButton(onClick = onSignIn) {
                Text("Sign in")
            }
        },
        dismissButton = {
            TextButton(onClick = onContinueOffline) {
                Text("Continue offline")
            }
        },
    )
}

@Composable
private fun TrackerReenrollmentRequiredDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Tracker re-enrollment required") },
        text = {
            Text(
                "Tracker rejected this tablet's organization authorization. It may have " +
                    "been retired, expired, or replaced. In Import Config, scan a current " +
                    "organization enrollment QR to re-enroll this tablet. Saved flights stay " +
                    "on this tablet; use Resubmit Recent Tracks To Tracker after reconnecting. Offline RID and " +
                    "the incident map remain available."
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("OK")
            }
        },
    )
}

internal fun shouldOpenTrackerReauthentication(browserAlreadyOpen: Boolean): Boolean =
    !browserAlreadyOpen

internal fun shouldRetryTrackerReauthenticationAfterBrowserReturn(
    browserWasOpen: Boolean,
    pendingUrl: String?,
): Boolean = browserWasOpen && !pendingUrl.isNullOrBlank()

@Composable
private fun VideoStreamRequestDialog(
    request: VideoStreamViewRequest,
    activeRequesterEmail: String?,
    preflightRouteKind: String?,
    estimatedUplinkBps: Long?,
    preflightFailure: String?,
    onApprove: (VideoQualityChoice) -> Unit,
    onDecline: () -> Unit,
) {
    val sourceDescription = if (request.sourceWidth > 0 && request.sourceHeight > 0) {
        val displayedSourceFps = nominalManagedVideoSourceFps(request.sourceFps)
        buildString {
            append("${request.sourceWidth}×${request.sourceHeight}")
            if (displayedSourceFps > 0.0) {
                append(" at ${String.format(Locale.US, "%.1f", displayedSourceFps)} fps")
            }
            if (request.sourceBitrateBps > 0L) {
                append(
                    ", ${String.format(
                        Locale.US,
                        "%.1f",
                        request.sourceBitrateBps / 1_000_000.0,
                    )} Mbps"
                )
            }
        }
    } else {
        "Source details pending"
    }
    val activeViewerWarning = if (!activeRequesterEmail.isNullOrBlank()) {
        "The app is already streaming to $activeRequesterEmail. " +
            "Starting this request will redirect that viewer.\n\n"
    } else {
        ""
    }
    val qualityChoices = videoQualityChoices(request, estimatedUplinkBps)
    val emergencyFallback = qualityChoices.firstOrNull {
        it.capacity == LinkCapacity.FALLBACK
    }
    var selectedChoice by remember(request.requestId, estimatedUplinkBps) {
        mutableStateOf(qualityChoices.firstOrNull { it.capacity != LinkCapacity.INSUFFICIENT })
    }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
        title = { Text("Video Stream Request") },
        text = {
            Column(modifier = androidx.compose.ui.Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "From ${request.requesterEmail}\n\n" +
                    "Incident: ${request.incidentName.ifBlank { "Not specified" }}\n" +
                "Drone: ${request.droneDesignator.ifBlank { "Not specified" }}\n" +
                    "Source: $sourceDescription\n\n" +
                    activeViewerWarning +
                    when {
                        !preflightFailure.isNullOrBlank() ->
                            "Link test unavailable: $preflightFailure\n\n" +
                                "Remote video remains off."
                        !preflightRouteKind.isNullOrBlank() &&
                            estimatedUplinkBps != null &&
                            estimatedUplinkBps > 0L ->
                            "${preflightRouteKind.replaceFirstChar { it.uppercase() }} " +
                                "link: ${String.format(
                                    Locale.US,
                                    "%.1f",
                                    estimatedUplinkBps / 1_000_000.0,
                                )} Mbps usable.\n\n" +
                                "Remote video remains off. Choose a complete quality preset, " +
                                "then explicitly select Start."
                        else ->
                            "Measuring the routed browser-to-tablet link. " +
                                "Remote video remains off."
                    }
                )
                if (!preflightRouteKind.isNullOrBlank()) {
                    if (emergencyFallback != null) {
                        Text(
                            "The measurement is below every normal profile. " +
                                "The smallest stream is available as a cautious fallback.",
                            color = LinkCapacity.FALLBACK.color,
                        )
                    }
                    qualityChoices.forEach { choice ->
                        TextButton(onClick = { selectedChoice = choice }) {
                            Text(
                                (if (selectedChoice == choice) "✓ " else "") + choice.label,
                                color = choice.capacity.color,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !preflightRouteKind.isNullOrBlank() &&
                    selectedChoice != null &&
                    selectedChoice?.capacity != LinkCapacity.INSUFFICIENT,
                onClick = { selectedChoice?.let(onApprove) },
            ) {
                Text("Start")
            }
        },
        dismissButton = {
            TextButton(onClick = onDecline) { Text("Decline") }
        },
    )
}

internal enum class LinkCapacity(val color: Color) {
    ENOUGH(Color(0xFF2E7D32)),
    MARGINAL(Color(0xFFB26A00)),
    FALLBACK(Color(0xFFB26A00)),
    INSUFFICIENT(Color(0xFFC62828)),
}

internal data class VideoQualityChoice(
    val preset: String,
    val label: String,
    val width: Int,
    val height: Int,
    val fps: Double,
    val bitrateBps: Long,
    val capacity: LinkCapacity,
)

internal fun shouldPresentVideoApproval(
    routeKind: String?,
    failure: String?,
): Boolean = !routeKind.isNullOrBlank() || !failure.isNullOrBlank()

internal fun videoQualityChoices(
    request: VideoStreamViewRequest,
    usableUplinkBps: Long?,
): List<VideoQualityChoice> {
    val sourceWidth = request.sourceWidth.takeIf { it > 0 } ?: 1280
    val sourceHeight = request.sourceHeight.takeIf { it > 0 } ?: 720
    val sourceFps = nominalManagedVideoSourceFps(request.sourceFps).takeIf { it > 0.0 } ?: 30.0
    val sourceLongEdge = maxOf(sourceWidth, sourceHeight)
    data class Preset(val name: String, val longEdge: Int, val fps: Double, val bitrate: Long)
    val presets = listOf(
        Preset("High", 1280, 30.0, 2_500_000L),
        Preset("Balanced", 960, 15.0, 1_200_000L),
        Preset("Low", 640, 10.0, 500_000L),
        Preset("Emergency", 640, 5.0, 200_000L),
    )
    val usable = usableUplinkBps ?: 0L
    val choices = presets.map { preset ->
        val targetLongEdge = minOf(sourceLongEdge, preset.longEdge)
        val scale = targetLongEdge.toDouble() / sourceLongEdge
        val width = ((sourceWidth * scale).toInt().coerceAtLeast(2)) and -2
        val height = ((sourceHeight * scale).toInt().coerceAtLeast(2)) and -2
        val fps = minOf(sourceFps, preset.fps)
        val referencePixels = preset.longEdge.toDouble() * preset.longEdge *
            minOf(sourceWidth, sourceHeight) / sourceLongEdge.toDouble()
        val pixelScale = minOf(1.0, width.toDouble() * height / maxOf(1.0, referencePixels))
        val rateScale = minOf(1.0, fps / preset.fps)
        val minimumBitrate = if (preset.name == "Emergency") 100_000L else 150_000L
        val bitrate = (preset.bitrate * pixelScale * rateScale).toLong()
            .coerceIn(minimumBitrate, preset.bitrate)
        val capacity = when {
            usable * 100 >= bitrate * 135 -> LinkCapacity.ENOUGH
            usable >= bitrate -> LinkCapacity.MARGINAL
            else -> LinkCapacity.INSUFFICIENT
        }
        val assessment = when (capacity) {
            LinkCapacity.ENOUGH -> "enough bandwidth"
            LinkCapacity.MARGINAL -> "marginal"
            LinkCapacity.FALLBACK -> "fallback"
            LinkCapacity.INSUFFICIENT -> "insufficient"
        }
        VideoQualityChoice(
            preset = preset.name,
            label = "${preset.name} • ${width}×${height} • ${String.format(Locale.US, "%.1f", fps)} fps • " +
                "est. ${String.format(Locale.US, "%.1f", bitrate / 1_000_000.0)} Mbps • $assessment",
            width = width,
            height = height,
            fps = fps,
            bitrateBps = bitrate,
            capacity = capacity,
        )
    }
    if (choices.any { it.capacity != LinkCapacity.INSUFFICIENT }) return choices
    val fallback = choices.minWithOrNull(
        compareBy<VideoQualityChoice>(
            { it.bitrateBps },
            { maxOf(it.width, it.height) },
            { it.fps },
        )
    ) ?: return choices
    return choices.map { choice ->
        if (choice != fallback) choice else choice.copy(
            label = choice.label.replace(
                "insufficient",
                "fallback — try lowest quality",
            ),
            capacity = LinkCapacity.FALLBACK,
        )
    }
}

private data class ApprovedVideoSelection(
    val request: VideoStreamViewRequest,
    val quality: VideoQualityChoice,
)

private fun formatManagedVideoBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> String.format(Locale.US, "%.1f GB", bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
    bytes >= 1_000L -> String.format(Locale.US, "%.1f KB", bytes / 1_000.0)
    else -> "$bytes B"
}

data class LogArchiveDayOption(
    val directoryName: String,
    val logFileCount: Int,
    val lastModifiedMs: Long,
    val isToday: Boolean,
)

class R2CActivity :
    AppCompatActivity(),
    R2CMqttManager.PeerListChangedListener,
    PeerCoordinator.VideoStreamRequestListener {
    private var settingsReadyActivityCreated = false
    private val outstandingPermissionsList = ArrayList<String?>()
    private lateinit var localViewModel: R2CViewModel
    private lateinit var streamsViewModel: StreamsViewModel
    private var externalDisplayConfig by mutableStateOf(ExternalDisplayConfig())
    private var externalDisplayConnected by mutableStateOf(false)
    private var externalDisplayPresentation: ExternalDisplayPresentation? = null
    private var displayManager: DisplayManager? = null
    private var bluetoothDisabled by mutableStateOf(false)
    private var bluetoothDisabledAcknowledged by mutableStateOf(false)
    private var launchDisclaimerAccepted by mutableStateOf(false)
    private var termsAcceptanceSaving by mutableStateOf(false)
    private var termsAcceptanceError by mutableStateOf<String?>(null)
    private var organizationAccessState by mutableStateOf(OrganizationAccessState.LOCKED)
    /** Set when ACTION_SCREEN_OFF cancels an open prompt, so its error callback keeps the unlock handoff. */
    private var organizationPromptCancelledByScreenLock = false
    private var organizationAccessError by mutableStateOf<String?>(null)
    private var organizationAuthenticationCancellation: CancellationSignal? = null
    private var systemUnlockPresentationJob: Job? = null
    private var pendingOrganizationAccessIntent: Intent? = null
    private var trackerReauthenticationBrowserOpen = false
    private var pendingTrackerReauthenticationUrl by mutableStateOf<String?>(null)
    private var deviceReconciliationInFlight = false
    private var deviceReconciliationDialog: androidx.appcompat.app.AlertDialog? = null
    private var trackerReenrollmentRequired by mutableStateOf(false)
    private var lastRejectedTrackerCredential: String? = null
    private var pendingVideoStreamRequest by mutableStateOf<VideoStreamViewRequest?>(null)
    private var pendingRecordingDownloadRequest by mutableStateOf<RecordingDownloadRequest?>(null)
    private var pendingVideoPreflightRouteKind by mutableStateOf<String?>(null)
    private var pendingVideoPreflightBps by mutableStateOf<Long?>(null)
    private var pendingVideoPreflightFailure by mutableStateOf<String?>(null)
    private var pendingVideoRequestExpiryJob: Job? = null
    private var pendingRecordingRequestExpiryJob: Job? = null
    private val approvedVideoSelections = linkedMapOf<String, ApprovedVideoSelection>()
    private val remoteControlledVideoRequests = linkedMapOf<String, VideoStreamViewRequest>()
    private var managedVideoMediaPeer: ManagedVideoMediaPeer? = null
    private var managedVideoRecordingDecoderSessionId: Long? = null
    private val managedVideoLiveSourcesByRequestId = linkedMapOf<String, String>()
    private var activeRemoteVideoRequest by mutableStateOf<VideoStreamViewRequest?>(null)
    private var activeRemoteVideoSelection: ApprovedVideoSelection? = null
    private var activeRemoteVideoOfferSdp: String? = null
    private var activeRemoteVideoMetrics by mutableStateOf<ManagedVideoMediaPeer.Metrics?>(null)
    private var activeRemoteVideoFailure by mutableStateOf<String?>(null)
    private var activeRemoteVideoMicrophoneEnabled by mutableStateOf(false)
    private var activeRemoteVideoMicrophoneError by mutableStateOf<String?>(null)
    private var managedVideoSourceRecoveryJob: Job? = null
    private var pendingManagedVideoMicrophoneEnable = false
    private var bluetoothStateReceiverRegistered = false
    private var screenLockReceiverRegistered = false
    private val screenLockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    organizationAccessSession.invalidateForScreenLock(SystemClock.elapsedRealtime())
                    if (organizationAuthenticationCancellation != null) organizationPromptCancelledByScreenLock = true
                    organizationAuthenticationCancellation?.cancel()
                    organizationAuthenticationCancellation = null
                    CTDebug(TAG, "Organization access locked because the screen turned off")
                }
                Intent.ACTION_USER_PRESENT -> {
                    CTDebug(TAG, "Organization access received the system user-present notification")
                    if (organizationAccessSession.authenticateFromUserPresent()) {
                        organizationAuthenticationCancellation?.cancel()
                        organizationAuthenticationCancellation = null
                        grantOrganizationAccess("Organization access accepted the completed system unlock")
                    }
                }
            }
        }
    }
    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                bluetoothStateGeneration += 1
                bluetoothStateJob?.cancel()
                setBluetoothDisabledPanelVisible(true, "state changed: $state")
            } else if (state == BluetoothAdapter.STATE_ON || state == BluetoothAdapter.STATE_TURNING_ON) {
                setBluetoothDisabledPanelVisible(false, "state changed: $state")
                if (state == BluetoothAdapter.STATE_ON && ScanningService.IsRunning()) {
                    ScanningService.requestBluetoothRidTestRefresh(this@R2CActivity)
                }
            } else {
                refreshBluetoothDisabledState("state changed: $state")
            }
        }
    }
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            runOnUiThread { refreshExternalDisplay() }
        }

        override fun onDisplayRemoved(displayId: Int) {
            runOnUiThread { refreshExternalDisplay() }
        }

        override fun onDisplayChanged(displayId: Int) {
            runOnUiThread { refreshExternalDisplay() }
        }
    }

    private fun checkPermission(permission: String) {
        if (ActivityCompat.checkSelfPermission(
                this,
                permission
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            CTDebug(
                TAG,
                String.format(Locale.US, "checkPermission(): Requesting '%s'.", permission)
            )
            outstandingPermissionsList.add(permission)
        } else {
            CTDebug(
                TAG, String.format(
                    Locale.US, "checkPermission(): '%s' granted.",
                    permission
                )
            )
        }
    }

    override fun onPeerListChanged(peers: List<R2CMqttManager.PeerState>) {
        if (::localViewModel.isInitialized) localViewModel.onOwnershipPolicyChanged()
    }

    fun notifyDroneOwnershipChanged() {
        if (::localViewModel.isInitialized) localViewModel.onOwnershipPolicyChanged()
    }

    suspend fun listAvailableLogArchiveDays(): List<LogArchiveDayOption> = withContext(Dispatchers.IO) {
        val archiveDir = CaltopoClient.GetArchiveDir() ?: return@withContext emptyList()
        val todayDirName = todayArchiveDirectoryName()
        archiveDir.listFiles()
            .asSequence()
            .filter { it.isDirectory }
            .mapNotNull { dir ->
                val dirName = dir.name ?: return@mapNotNull null
                val logFileCount = dir.listFiles().count { it.type == "text/plain" }
                if (logFileCount <= 0) return@mapNotNull null
                LogArchiveDayOption(
                    directoryName = dirName,
                    logFileCount = logFileCount,
                    lastModifiedMs = dir.lastModified(),
                    isToday = dirName == todayDirName
                )
            }
            .sortedWith(
                compareByDescending<LogArchiveDayOption> { it.isToday }
                    .thenByDescending { it.lastModifiedMs }
                    .thenByDescending { it.directoryName }
            )
            .toList()
    }

    suspend fun listArchiveCleanupDirectories(): List<ArchiveCleanupDirectoryOption> = withContext(Dispatchers.IO) {
        val current = currentCoroutineContext()
        FlightStorage.directories(this@R2CActivity) { current.ensureActive() }
    }

    suspend fun deleteArchiveCleanupDirectories(directoryNames: List<String>): ArchiveCleanupDeleteResult = withContext(Dispatchers.IO) {
        FlightStorage.deleteDays(this@R2CActivity, directoryNames)
    }

    /**
     * Zip text log files from one or more archive subdirectories into a single archive and fire
     * a share intent so the user can email the bundle.
     */
    suspend fun zipAndEmailSelectedLogs(
        context: Context,
        selectedDirectoryNames: List<String>,
        includeTracks: Boolean = false,
    ) {
        val zipResult = withContext(Dispatchers.IO) {
            val archiveDir = CaltopoClient.GetArchiveDir() ?: run {
                CTError(TAG, "zipAndEmailSelectedLogs(): archive dir unavailable")
                return@withContext null
            }
            if (selectedDirectoryNames.isEmpty()) {
                CTError(TAG, "zipAndEmailSelectedLogs(): no archive days selected")
                return@withContext null
            }

            val selectedDirs = selectedDirectoryNames.distinct().mapNotNull { dirName ->
                archiveDir.findFile(dirName)?.takeIf { it.isDirectory }
            }
            data class DiagnosticDocument(
                val directoryName: String,
                val relativePath: String,
                val document: DocumentFile,
            )
            fun collectDiagnosticDocuments(
                directory: DocumentFile,
                directoryName: String,
                relativePrefix: String = "",
            ): List<DiagnosticDocument> = directory.listFiles().flatMap { child ->
                val name = child.name ?: return@flatMap emptyList()
                val relativePath = if (relativePrefix.isBlank()) name else "$relativePrefix/$name"
                when {
                    child.isDirectory -> collectDiagnosticDocuments(child, directoryName, relativePath)
                    isDiagnosticBundleFile(name, child.type) -> listOf(
                        DiagnosticDocument(directoryName, relativePath, child)
                    )
                    else -> emptyList()
                }
            }
            val diagnosticFiles = selectedDirs.flatMap { dir ->
                collectDiagnosticDocuments(dir, dir.name ?: "tracks")
            }.filter { diagnostic ->
                includeTracks || !diagnostic.relativePath.lowercase(Locale.US).endsWith(".json")
            }
            val logFileCount = diagnosticFiles.count {
                !it.relativePath.lowercase(Locale.US).endsWith(".json")
            }
            val trackFileCount = diagnosticFiles.count {
                it.relativePath.lowercase(Locale.US).endsWith(".json")
            }
            if (logFileCount == 0) {
                CTError(TAG, "zipAndEmailSelectedLogs(): no log files found in selected dirs")
                return@withContext null
            }

            val dateTag = SimpleDateFormat("ddMMMyyyy", Locale.US).format(Date())
            val zipFile = File(org.ncssar.rid2caltopo.storage.TemporaryStorage.directory(context,"diagnostics"), "R2C_Logs_$dateTag.zip")

            try {
                ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                    val resolver = context.contentResolver
                    for (diagnostic in diagnosticFiles) {
                        val entryName = "${diagnostic.directoryName}/${buildDiagnosticArchiveEntryName(diagnostic.relativePath, diagnostic.document.type)}"
                        resolver.openInputStream(diagnostic.document.uri)?.use { inputStream ->
                            val entry = ZipEntry(entryName)
                            val lastModified = diagnostic.document.lastModified()
                            if (lastModified > 0L) {
                                entry.time = lastModified
                            }
                            zos.putNextEntry(entry)
                            if (diagnostic.relativePath.lowercase(Locale.US).endsWith(".json")) {
                                inputStream.copyTo(zos)
                            } else {
                                val redacted = redactDiagnosticLogText(
                                    inputStream.bufferedReader().use { it.readText() }
                                )
                                zos.write(redacted.toByteArray(Charsets.UTF_8))
                            }
                            zos.closeEntry()
                        }
                    }
                    File(context.filesDir, ANR_TRACE_DIRECTORY)
                        .listFiles()
                        .orEmpty()
                        .filter { it.isFile }
                        .forEach { traceFile ->
                            val entry = ZipEntry("$ANR_TRACE_DIRECTORY/${traceFile.name}")
                            entry.time = traceFile.lastModified()
                            zos.putNextEntry(entry)
                            traceFile.inputStream().use { it.copyTo(zos) }
                            zos.closeEntry()
                        }
                }
                Triple(zipFile, selectedDirs.size, Pair(logFileCount, trackFileCount))
            } catch (e: Exception) {
                CTError(TAG, "zipAndEmailSelectedLogs(): failed to create/share zip", e)
                null
            }
        } ?: return

        val (zipFile, selectedDirCount, fileCounts) = zipResult
        val (logFileCount, trackFileCount) = fileCounts
        val dateTag = SimpleDateFormat("ddMMMyyyy", Locale.US).format(Date())
        val sharedUri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", zipFile
        )

        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_EMAIL, arrayOf("help@uas4sar.com"))
            putExtra(
                Intent.EXTRA_SUBJECT,
                "RID2Caltopo Diagnostics $dateTag (${selectedDirCount} day${if (selectedDirCount == 1) "" else "s"}, ${logFileCount} log${if (logFileCount == 1) "" else "s"}, ${trackFileCount} track${if (trackFileCount == 1) "" else "s"})"
            )
            putExtra(Intent.EXTRA_STREAM, sharedUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        startActivity(Intent.createChooser(intent, "Send diagnostics via..."))
    }

    /** Handle organization/configuration and tracker-enrollment links from the OS. */
    private fun handleR2cIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        if (uri.scheme == "r2creauth") {
            organizationAccessSession.completeTrustedExternalFlow(
                OrganizationExternalFlow.TRACKER_REAUTHENTICATION_BROWSER
            )
            trackerReauthenticationBrowserOpen = false
            pendingTrackerReauthenticationUrl = null
            // Consume the callback before acting on it. Keeping the VIEW intent attached to
            // the activity can replay it after a configuration change or activity restart.
            setIntent(Intent(this, R2CActivity::class.java).setAction(Intent.ACTION_MAIN))
            when (uri.host) {
                "complete" -> {
                    showToast("Tracker reauthentication succeeded. Configuration was preserved.")
                    reconcileDeviceAuthorizationAfterReauthentication()
                }
                "erase" -> {
                    CaltopoClient.RequireManagedReauthentication()
                    showToast("Managed RID map, Tracker, and CalTopo credentials were erased.")
                }
            }
            return
        }
        TrackerEnrollmentClient.normalizedEnrollmentUrl(uri.toString())?.let { enrollmentUrl ->
            CTDebug(TAG, "handleR2cIntent(): redeeming tracker enrollment app link")
            lifecycleScope.launch {
                runCatching {
                    TrackerEnrollmentClient.redeem(this@R2CActivity, enrollmentUrl).also {
                        TrackerEnrollmentClient.apply(it)
                    }
                }.onSuccess { result ->
                    showToast("Organization '${result.organization}' imported; tracker enrollment installed.")
                    lockOrganizationAccessAndAuthenticate()
                    NotamCenter.requestImmediateRefresh()
                    AirspaceCenter.requestImmediateRefresh()
                    CaltopoClient.CheckUnreportedFiles()
                }.onFailure { error ->
                    showToast(error.message ?: "Tracker enrollment failed.")
                    CTError(
                        TAG,
                        "handleR2cIntent(): tracker enrollment failed",
                        error as? Exception ?: RuntimeException(error)
                    )
                }
            }
            return
        }
        when (uri.scheme) {
            OrgConfigToken.QR_SCHEME -> {
                val token = OrgConfigToken.MAGIC_PREFIX +
                    uri.toString().removePrefix("${OrgConfigToken.QR_SCHEME}://")
                CTDebug(TAG, "handleR2cIntent(): joining R2C2 org from scanned QR")
                OrgConfigManager.joinFromToken(this, token) { success, message ->
                    Toast.makeText(applicationContext, message, Toast.LENGTH_LONG).show()
                    if (success) {
                        lockOrganizationAccessAndAuthenticate()
                        NotamCenter.requestImmediateRefresh()
                        AirspaceCenter.requestImmediateRefresh()
                    }
                }
            }
            "r2cma1" -> {
                val token = MutualAidToken.MAGIC_PREFIX + uri.toString().removePrefix("r2cma1://")
                CTDebug(TAG, "handleR2cIntent(): joining mutual aid from scanned QR")
                MutualAidProfileManager.joinFromToken(this, token) { _, message ->
                    showToast(message)
                }
            }
            "r2cmapkg1" -> {
                val token = MutualAidPackageTransferToken.MAGIC_PREFIX + uri.toString().removePrefix("r2cmapkg1://")
                CTDebug(TAG, "handleR2cIntent(): importing mutual aid package from scanned QR")
                MutualAidPackageTransferManager.importFromToken(this, token)
            }
            FaaConfigToken.QR_SCHEME -> {
                val token = FaaConfigToken.fromQrUri(uri.toString()) ?: return
                CTDebug(TAG, "handleR2cIntent(): importing FAA config from scanned QR")
                FaaConfigManager.importToken(this, token) { _, message ->
                    showToast(message)
                    NotamCenter.requestImmediateRefresh()
                }
            }
        }
    }

    private fun handleStreamsQualificationIntent(intent: Intent?) {
        if (!BuildConfig.DEBUG ||
            intent?.getBooleanExtra(EXTRA_OPEN_STREAMS_QUALIFICATION, false) != true
        ) {
            return
        }
        CTDebug(TAG, "Opening Streams screen for connected-stream qualification")
        localViewModel.showStreams()
    }

    /**
     * The offline-map notification reopens Download Map with the live progress. The extra is
     * consumed so a later onStart with the same Intent does not reopen a window the operator hid.
     */
    private fun handleOpenDownloadMapIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(MapOfflineDownloadService.EXTRA_OPEN_DOWNLOAD_MAP, false) != true) return
        intent.removeExtra(MapOfflineDownloadService.EXTRA_OPEN_DOWNLOAD_MAP)
        if (!AndroidMapOfflinePrepCoordinator.inFlight.value) return
        CTDebug(TAG, "Opening Download Map from the offline-map notification")
        // Download Map is drawn by the full map pane: Streams screen, map visible (not the PiP inset).
        if (streamsViewModel.layoutMode.value == StreamsLayoutMode.Streams) streamsViewModel.showMapOnly()
        localViewModel.showStreams()
        AndroidMapOfflinePrepCoordinator.showDialog.value = true
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (launchDisclaimerAccepted) {
            if (configuredAccessAuthenticationRequired() &&
                organizationAccessState != OrganizationAccessState.UNLOCKED
            ) {
                pendingOrganizationAccessIntent = Intent(intent)
                requestOrganizationAccessAuthentication()
                return
            }
            handleR2cIntent(intent)
            handleStreamsQualificationIntent(intent)
            handleOpenDownloadMapIntent(intent)
        }
    }

    override fun onStart() {
        super.onStart()
        if (!settingsReadyActivityCreated) return
        startReadyMonitors()
    }

    private fun startReadyMonitors() {
        // Application.onCreate does not run when a finished Activity reopens in
        // the same process. Restore monitors stopped by CaltopoClient.Shutdown.
        AirspaceCenter.initialize(applicationContext)
        NotamCenter.initialize(applicationContext)
        LandRestrictionCenter.initialize(applicationContext)
    }

    override fun onResume() {
        super.onResume()
        if (!settingsReadyActivityCreated) return
        resumeReadyActivity()
    }

    private fun resumeReadyActivity() {
        // Android 15 stops dataSync services after 6 background hours; reopening resumes video.
        MediaMTXService.restartAfterTimeLimitIfNeeded(applicationContext)
        CaltopoPersonalSession.refreshLoginProtection(this)
        org.ncssar.rid2caltopo.data.PlayAppUpdateCheck.check(this)
        val returnedFromTrackerReauthentication = trackerReauthenticationBrowserOpen
        if (returnedFromTrackerReauthentication) {
            trackerReauthenticationBrowserOpen = false
            organizationAccessSession.completeTrustedExternalFlow(
                OrganizationExternalFlow.TRACKER_REAUTHENTICATION_BROWSER
            )
        }
        if (launchDisclaimerAccepted) {
            if (configuredAccessAuthenticationRequired() &&
                organizationAccessState != OrganizationAccessState.AUTHENTICATING
            ) {
                acceptSystemAuthenticationAfterScreenUnlock()
                acceptCompletedSystemUnlock()
                organizationAccessState = if (organizationAccessSession.isAuthenticated()) {
                    organizationAccessError = null
                    OrganizationAccessState.UNLOCKED
                } else if (organizationAccessSession.isAwaitingSystemUnlock()) {
                    OrganizationAccessState.WAITING_FOR_SYSTEM_UNLOCK
                } else {
                    OrganizationAccessState.LOCKED
                }
            }
            if (organizationAccessSession.isAwaitingSystemUnlock()) {
                waitForSystemUnlock()
            } else {
                requestOrganizationAccessAuthentication()
            }
        }
        ScanningService.setDisplayActive(applicationContext, true, externalDisplayConnected)
        val retryTrackerReauthentication = shouldRetryTrackerReauthenticationAfterBrowserReturn(
            browserWasOpen = returnedFromTrackerReauthentication,
            pendingUrl = pendingTrackerReauthenticationUrl,
        )
        if (retryTrackerReauthentication) {
            pendingTrackerReauthenticationUrl = null
            CTDebug(
                TAG,
                "Returned from Tracker sign-in browser without an app callback; retrying Tracker access",
            )
            reconcileDeviceAuthorizationAfterReauthentication()
        } else if (
            pendingTrackerReauthenticationUrl == null &&
            TrackerEnrollmentClient.isDeviceReconciliationPending(this)
        ) {
            reconcileDeviceAuthorizationAfterReauthentication()
        }
        reloadExternalDisplayConfig()
        refreshBluetoothDisabledState("resume")
    }

    override fun onStop() {
        if (!settingsReadyActivityCreated) { super.onStop(); return }
        if (!isChangingConfigurations) BtrxManager.onAppBackground()
        systemUnlockPresentationJob?.cancel()
        ScanningService.setDisplayActive(applicationContext, false, externalDisplayConnected)
        // App stop: copy pending session log lines to the Archive Dir (background, no wait).
        CaltopoClient.RequestSessionLogCardSync()
        if (configuredAccessAuthenticationRequired() &&
            organizationAccessState != OrganizationAccessState.AUTHENTICATING
        ) {
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            val screenOffElapsedRealtimeMs = if (
                !isChangingConfigurations &&
                (!powerManager.isInteractive || keyguardManager.isDeviceLocked)
            ) {
                SystemClock.elapsedRealtime()
            } else {
                null
            }
            if (screenOffElapsedRealtimeMs != null || isFinishing || isChangingConfigurations) {
                val remainsAuthenticated = organizationAccessSession.activityStopped(
                    isChangingConfigurations = isChangingConfigurations,
                    screenOffElapsedRealtimeMs = screenOffElapsedRealtimeMs,
                )
                if (!remainsAuthenticated) {
                    organizationAccessState = if (organizationAccessSession.isAwaitingSystemUnlock()) {
                        OrganizationAccessState.WAITING_FOR_SYSTEM_UNLOCK
                    } else {
                        OrganizationAccessState.LOCKED
                    }
                }
            }
        }
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (SettingsStartup.isReady()) {
            createReadyActivity(savedInstanceState)
        } else {
            val loading = android.widget.TextView(this).apply {
                text = "Loading saved settings…"
                gravity = android.view.Gravity.CENTER
            }
            setContentView(loading)
            lifecycleScope.launch {
                try {
                    SettingsStartup.awaitReady()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    loading.text = "Saved settings could not be loaded. Restart the app to retry. Your saved data has been kept."
                    android.util.Log.e(TAG, "Saved settings startup failed", error)
                    return@launch
                }
                createReadyActivity(savedInstanceState)
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) startReadyMonitors()
                if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) resumeReadyActivity()
            }
        }
    }

    private fun createReadyActivity(savedInstanceState: Bundle?) {
        settingsReadyActivityCreated = true
        CaltopoPersonalSession.refreshLoginProtection(this)
        // A new task starts with bridge warnings enabled even if Android retained
        // the process after Quit. Rotation/restoration preserves the current session.
        if (savedInstanceState == null) {
            org.opendroneid.android.bluetooth.DroneScoutBridgeMonitor.setAudioMuted(false)
            // Recordings an earlier run left half-finished (frozen or killed mid-copy) are
            // finished at every launch, not only when the video relay starts.
            MediaMTXService.RecoverLeftoverRecordingsAtAppStart(applicationContext)
        }
        // Developer location simulation is deliberately process/task scoped.
        // Android can retain this process after the task is dismissed, so a
        // static-only override otherwise leaks into the next apparent launch.
        if (shouldClearTemporaryLocationOverrideOnCreate(savedInstanceState != null)) {
            CaltopoMap.SetMyLocationOverride(null)
        }
        setVolumeControlStream(AudioManager.STREAM_ALARM)
        // Preserve the process/session idle baseline across configuration-driven Activity
        // recreation. The scanning service can remain up while Android rebuilds this UI.
        CaltopoClient.MarkAppActive(savedInstanceState != null)
        CTDebug(TAG, "onCreate().")
        if (AppActivity != null) {
            CTDebug(TAG, "onCreate() with an existing activity.")
            if (AppActivity !== this) {
                RestartingFlag = true
                /* prevent ScanningService's PendingIntent tap from starting a new instance. */
                CTDebug(TAG, "onCreate() restarting with new activity.")
            }
        }
        AppActivity = this
        // Start the idle watchdog before the launch disclaimer is accepted. Otherwise a
        // device left overnight on the safety screen has no alarm, then exits immediately
        // when the user taps Agree because the stale session baseline has already expired.
        CaltopoClient.CheckIdle()
        lifecycleScope.launch {
            MappingWorkRuntime.state.collect { work -> window.decorView.keepScreenOn = work.active }
        }
        R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator.setPeerListChangedListener(this)
        R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
            .setVideoStreamRequestListener(this)
        localViewModel = ViewModelProvider(
            this,
            R2CViewModelFactory(
                ScanningService.ScannerUptime
            ))[R2CViewModel::class.java]
        streamsViewModel = ViewModelProvider(this)[StreamsViewModel::class.java]
        // Map coverage: direct, reliable source of live SEI camera telemetry.
        org.ncssar.rid2caltopo.coverage.MapCoverageRuntime.attachViewModel(this, streamsViewModel)
        streamsViewModel.onPairedDroneSetup = localViewModel::requestPairedDroneSetup
        streamsViewModel.onNewDronePairingSetup = localViewModel::requestNewDronePairing
        localViewModel.onAcceptStreamPairing = streamsViewModel::bindStreamTelemetry
        // "Current flight ignored" Yes: the same Drone Confirmation Panel as the Main Screen designator.
        streamsViewModel.onReviewIgnoredFlight = { remoteId ->
            CaltopoClient.GetDroneSpec(remoteId)?.let(localViewModel::requestDroneConfirmation)
        }
        CaltopoClient.AddDroneSpecsChangedListener(localViewModel)
        CaltopoClient.AddDroneConfirmationCandidateListener(localViewModel)
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        displayManager?.registerDisplayListener(displayListener, null)
        reloadExternalDisplayConfig()
        registerBluetoothStateReceiver()
        registerScreenLockReceiver()
        refreshBluetoothDisabledState("startup")

        setContent {
            RID2CaltopoTheme content@ {
                // Keep the registry callback mounted across the access gate and Live View
                // layout changes. A selection received while locked waits for authentication.
                var pendingCapturedVideoUri by rememberSaveable { mutableStateOf<String?>(null) }
                val capturedVideoLauncher = rememberLauncherForActivityResult(
                    contract = OpenCapturedVideoDocument(),
                ) { uri ->
                    organizationAccessSession.completeTrustedExternalFlow(
                        OrganizationExternalFlow.CAPTURED_VIDEO_PICKER
                    )
                    CTDebug(TAG, "Captured video picker returned: ${if (uri == null) "cancelled" else "selected"}")
                    if (uri != null) {
                        try {
                            contentResolver.takePersistableUriPermission(
                                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        } catch (_: SecurityException) {
                            // Some providers grant access only for the current Activity lifetime.
                        }
                        pendingCapturedVideoUri = uri.toString()
                    }
                }
                val playCapturedVideo: () -> Unit = {
                    if (beginTrustedExternalFlowWhenRequired(configuredAccessAuthenticationRequired()) {
                        organizationAccessSession.beginTrustedExternalFlow(
                            OrganizationExternalFlow.CAPTURED_VIDEO_PICKER
                        )
                    }) {
                        try {
                            CTDebug(TAG, "Opening captured video picker")
                            capturedVideoLauncher.launch(streamsViewModel.capturedVideoPickerInitialUri())
                        } catch (error: Exception) {
                            organizationAccessSession.completeTrustedExternalFlow(
                                OrganizationExternalFlow.CAPTURED_VIDEO_PICKER
                            )
                            CTError(TAG, "Unable to open captured video picker", error)
                            CaltopoClient.ShowToast("Unable to open the video picker. Please try again.")
                        }
                    }
                }
                var pendingAppExitSource by remember {
                    mutableStateOf<AppExitRequestSource?>(null)
                }
                val requestAppExit: (AppExitRequestSource) -> Unit = { source ->
                    if (pendingAppExitSource == null) {
                        pendingAppExitSource = source
                        CaltopoClient.CTEvent(
                            TAG,
                            "QuitConfirmationRequested source=${source.logValue}",
                            null,
                        )
                    }
                }
                val cancelAppExit = {
                    val source = pendingAppExitSource
                    pendingAppExitSource = null
                    CaltopoClient.CTEvent(
                        TAG,
                        "QuitCancelled source=${source?.logValue ?: "unknown"}",
                        null,
                    )
                }
                var savingVideoBeforeQuit by remember { mutableStateOf(false) }
                val quitNow: (String) -> Unit = { reason ->
                    savingVideoBeforeQuit = false
                    // Request Activity removal before archive logging. A stalled SAF-backed
                    // diagnostic stream must never prevent the operator from closing the app.
                    CaltopoClient.QuitApplication()
                    CaltopoClient.CTEventAsync(TAG, reason, null)
                }
                val confirmAppExit = {
                    val source = pendingAppExitSource
                    pendingAppExitSource = null
                    val confirmed = "QuitConfirmed source=${source?.logValue ?: "unknown"}"
                    if (savingVideoBeforeQuit) {
                        Unit
                    } else if (MediaMTXService.NeedsToFinishRecordingsBeforeQuit()) {
                        // Keep the activity and the relay's foreground service alive until the
                        // recording is remuxed and copied; Android freezes a cached app mid-copy.
                        savingVideoBeforeQuit = true
                        CaltopoClient.CTEventAsync(TAG, "$confirmed; saving video first", null)
                        MediaMTXService.FinishRecordingsBeforeQuit(applicationContext) {
                            if (savingVideoBeforeQuit) quitNow("QuitAfterVideoSaved")
                        }
                    } else {
                        quitNow(confirmed)
                    }
                }
                val closeBeforeVideoSaved = { quitNow("QuitBeforeVideoSaved (finished at next launch)") }
                if (!launchDisclaimerAccepted) {
                    LaunchDisclaimerScreen(
                        onAgree = ::acceptLaunchDisclaimer,
                        saving = termsAcceptanceSaving,
                        error = termsAcceptanceError,
                        onDisagree = {
                            requestAppExit(AppExitRequestSource.DISCLAIMER_DECLINED)
                        },
                    )
                    if (pendingAppExitSource != null) {
                        ConfirmAppExitDialog(
                            onCancel = cancelAppExit,
                            onConfirm = confirmAppExit,
                        )
                    }
                    if (savingVideoBeforeQuit) {
                        SavingVideoBeforeQuitDialog(onCloseNow = closeBeforeVideoSaved)
                    }
                    return@content
                }
                val personalLoginProtected = CaltopoPersonalSession.loginProtectionRequired
                LaunchedEffect(personalLoginProtected) {
                    if (personalLoginProtected && !organizationAccessSession.isAuthenticated() &&
                        organizationAccessState != OrganizationAccessState.AUTHENTICATING
                    ) {
                        organizationAccessState = OrganizationAccessState.LOCKED
                        requestOrganizationAccessAuthentication()
                    }
                }
                val organizationName = CaltopoClient.GetHomeOrgName().trim()
                val waitingForSystemUnlock = configuredAccessAuthenticationRequired() &&
                    organizationAccessState == OrganizationAccessState.WAITING_FOR_SYSTEM_UNLOCK
                if (configuredAccessAuthenticationRequired() &&
                    (organizationAccessState != OrganizationAccessState.UNLOCKED ||
                        (personalLoginProtected && !organizationAccessSession.isAuthenticated())) &&
                    !waitingForSystemUnlock
                ) {
                    OrganizationAccessGate(
                        protectedAccountName = organizationName.ifEmpty { "CalTopo" },
                        state = organizationAccessState,
                        errorMessage = organizationAccessError,
                        onUnlock = { requestOrganizationAccessAuthentication(userRequested = true) },
                        onOpenSecuritySettings = {
                            startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                        },
                        onQuit = { CaltopoClient.QuitApplication() },
                    )
                    return@content
                }
                val proximityReacknowledgmentPending by
                    org.ncssar.rid2caltopo.data.ProximityAlertConsent.reacknowledgmentPending.collectAsState()
                LaunchedEffect(proximityReacknowledgmentPending, waitingForSystemUnlock) {
                    // After a notice-version change, show the new notice once, over proximity settings.
                    if (!proximityReacknowledgmentPending || waitingForSystemUnlock) return@LaunchedEffect
                    localViewModel.showProximitySettings()
                    org.ncssar.rid2caltopo.data.ProximityAlertConsent.beginReacknowledgment()
                }
                LaunchedEffect(pendingCapturedVideoUri, waitingForSystemUnlock) {
                    if (waitingForSystemUnlock) return@LaunchedEffect
                    pendingCapturedVideoUri?.let { value ->
                        pendingCapturedVideoUri = null
                        val uri = Uri.parse(value)
                        CTDebug(TAG, "Opening selected captured video after access check")
                        streamsViewModel.openCapturedVideo(
                            uri, resolveCapturedVideoDisplayName(this@R2CActivity, uri)
                        )
                        localViewModel.showStreams()
                    }
                }
                val localContext = LocalContext.current
                val mappingJob by org.ncssar.rid2caltopo.mapping.MappingProcessingManager.state.collectAsState()
                val activeScreen by localViewModel
                    .activeScreen
                    .collectAsState()
                BackHandler(enabled = pendingAppExitSource == null && !waitingForSystemUnlock && mappingJob?.active != true) {
                    // An open BTRX map popup closes first (Ken, Nov 23); Quit is only offered after.
                    if (org.ncssar.rid2caltopo.ui.BtrxPopupBack.closeOpenPopup()) return@BackHandler
                    when (appBackAction(activeScreen)) {
                        AppBackAction.REQUEST_EXIT_CONFIRMATION ->
                            requestAppExit(AppExitRequestSource.SYSTEM_BACK)
                        AppBackAction.RETURN_TO_MAIN -> localViewModel.showMain()
                    }
                }
                var openDeveloperToolsWhenMainOpens by remember { mutableStateOf(false) }
                val pendingDroneConfirmation by localViewModel
                    .pendingDroneConfirmation
                    .collectAsState()
                val activeInspectionRemoteId by streamsViewModel
                    .activeInspectionRemoteId
                    .collectAsState()
                LaunchedEffect(Unit) {
                    streamsViewModel.streams.collect { streams ->
                        val livePublishers = streams.values.filter {
                            it.state == org.ncssar.rid2caltopo.video.StreamState.LIVE && !it.isLocalPlayback
                        }
                        localViewModel.onLiveStreamDesignatorsChanged(
                            livePublishers.map { it.designator }.toSet(),
                            publisherSessions = livePublishers.mapNotNull { stream ->
                                stream.publisherConnId?.let { stream.designator to it }
                            }.toMap(),
                            mediaDiagnostics = streamsViewModel::confirmationMediaDiagnostics,
                        )
                    }
                }
                val maPackageImportState by MutualAidPackageTransferManager.importState.collectAsState()
                val confirmationToneGenerator = remember(pendingDroneConfirmation?.remoteId) {
                    try {
                        ToneGenerator(AudioManager.STREAM_ALARM, CaltopoClient.GetToneGeneratorAlarmVolumePercent())
                    } catch (_: Exception) {
                        null
                    }
                }
                DisposableEffect(confirmationToneGenerator) {
                    onDispose { confirmationToneGenerator?.release() }
                }
                LaunchedEffect(pendingDroneConfirmation?.remoteId) {
                    if (pendingDroneConfirmation != null) {
                        confirmationToneGenerator?.startTone(ToneGenerator.TONE_PROP_ACK, 300)
                    }
                }
                LaunchedEffect(Unit) {
                    while (isActive) {
                        val presenceIncident = CaltopoClient.GetIncident()
                        val presenceMapId = CaltopoMap.GetMapId()
                        val streams = StreamRegistry.streams.value
                        maintainManagedVideoSource(streams)
                        val peerCoordinator = R2cRuntimeRegistry
                            .getDefaultRuntime()
                            .peerCoordinator
                        val forcePreviewRefresh = activeRemoteVideoRequest == null &&
                            peerCoordinator.shouldRefreshManagedVideoThumbnails()
                        val previewDesignators = if (forcePreviewRefresh) {
                            streams.values
                                .asSequence()
                                .filter {
                                    it.state == org.ncssar.rid2caltopo.video.StreamState.LIVE &&
                                        !it.isLocalPlayback
                                }
                                .sortedBy { it.designator.lowercase() }
                                .map { it.designator }
                                .take(4)
                                .toSet()
                        } else {
                            emptySet()
                        }
                        val caltopoDesignators = streams.values
                            .asSequence()
                            .filter {
                                it.state == org.ncssar.rid2caltopo.video.StreamState.LIVE &&
                                    !it.isLocalPlayback &&
                                    CaltopoLiveTrack.HasActiveLocalTrackForMappedId(
                                        streamsViewModel.managedVideoDroneDesignator(it.designator)
                                    )
                            }
                            .map { it.designator }
                            .toSet()
                        val thumbnailRefreshDesignators =
                            (previewDesignators + caltopoDesignators).take(4).toSet()
                        streamsViewModel.setManagedVideoPreviewSources(thumbnailRefreshDesignators)
                        val recordings = ManagedVideoSessionRecordingCatalog.refreshForPresence(
                            applicationContext
                        )
                        if (presenceIncident != CaltopoClient.GetIncident() || presenceMapId != CaltopoMap.GetMapId()) continue
                        val advertisements = withContext(Dispatchers.Default) {
                            ManagedVideoStreamPresence.snapshot(
                                streams = streams,
                                sourceInfoProvider = streamsViewModel::managedVideoSourceInfo,
                                hasRecentFrame = streamsViewModel::hasRecentManagedVideoFrame,
                                recordings = recordings,
                                thumbnailProvider = ManagedVideoThumbnailStore::get,
                            )
                        }
                        if (presenceIncident != CaltopoClient.GetIncident() || presenceMapId != CaltopoMap.GetMapId()) continue
                        // Presence is operational state; thumbnails are optional decoration.
                        // Publish the inventory before opening any recording decoder so a slow
                        // or malformed file cannot make otherwise valid recordings disappear
                        // from the Tracker. Apple follows the same publish-then-thumbnail order.
                        peerCoordinator.updateManagedVideoStreams(
                            CaltopoClient.GetIncident(),
                            advertisements,
                        )
                        refreshManagedVideoThumbnails(
                            advertisements,
                            forceDesignators = thumbnailRefreshDesignators,
                        )
                        if (presenceIncident != CaltopoClient.GetIncident() || presenceMapId != CaltopoMap.GetMapId()) continue
                        val advertisedDroneDesignators = streams.keys.associateWith(
                            streamsViewModel::managedVideoDroneDesignator
                        )
                        val advertisementsWithThumbnails = withContext(Dispatchers.Default) {
                            ManagedVideoStreamPresence.snapshot(
                                streams,
                                { advertisedDroneDesignators[it] ?: it },
                                streamsViewModel::managedVideoSourceInfo,
                                streamsViewModel::hasRecentManagedVideoFrame,
                                recordings,
                                ManagedVideoThumbnailStore::get,
                            )
                        }
                        if (presenceIncident != CaltopoClient.GetIncident() || presenceMapId != CaltopoMap.GetMapId()) continue
                        if (advertisementsWithThumbnails != advertisements) {
                            peerCoordinator.updateManagedVideoStreams(
                                CaltopoClient.GetIncident(),
                                advertisementsWithThumbnails,
                            )
                        }
                        withContext(Dispatchers.IO) {
                            CaltopoLiveTrack.RefreshActiveVideoCameraMetadata()
                        }
                        delay(
                            VideoThumbnailRefreshPolicy.milliseconds(
                                VideoThumbnailRefreshPrefs.getSeconds(applicationContext)
                            )
                        )
                    }
                }
                DisposableEffect(Unit) {
                    CTDebug(TAG, "Protected page composition mounted")
                    onDispose { CTDebug(TAG, "Protected page composition disposed") }
                }
                // Reserve space for operational status instead of drawing competing
                // overlays over page controls. Consume all safe drawing insets here so
                // settings, scanner, and live video also avoid navigation bars/cutouts.
                // Child app bars and scaffolds consume only the remaining insets.
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    if (!waitingForSystemUnlock) {
                        org.ncssar.rid2caltopo.ui.ShortFlightRecordingPanel()
                    }
                    androidx.compose.foundation.layout.Box(Modifier.weight(1f)) {
                if (mappingJob?.active != true) {
                org.ncssar.rid2caltopo.ui.PrimaryPageTransition(activeScreen) {
                if (localViewModel.proximitySettingsOpen) {
                    CaltopoSettingsScreen(
                        onSelectIncident = localViewModel::openIncidentSelectionFromSettings,
                        startAtProximity = true,
                        onPersonalAccountConnected = {
                            localViewModel.showMain()
                            localViewModel.onUIEvent(org.ncssar.rid2caltopo.ui.UIEvent.BrowseProfileSelected("personal"))
                        },
                        onPersonalCredentialLoggedOut = { localViewModel.returnToTeamCredential(openBrowser = false) },
                        onDismiss = {
                            reloadExternalDisplayConfig(forceRecreate = true)
                            localViewModel.dismissProximitySettings()
                        },
                        onShowDeveloperTools = {
                            reloadExternalDisplayConfig(forceRecreate = true)
                            localViewModel.dismissProximitySettings()
                            openDeveloperToolsWhenMainOpens = true
                            localViewModel.showMain()
                        }
                    )
                }
                when (activeScreen) {
                    ActiveScreen.MAIN, ActiveScreen.STREAMS -> {
                        MainScreen(
                            localViewModel = localViewModel,
                            streamsViewModel = streamsViewModel,
                            availableLogArchiveDaysProvider = {
                                listAvailableLogArchiveDays()
                            },
                            onEmailLog = { selectedDirectoryNames, includeTracks ->
                                zipAndEmailSelectedLogs(
                                    localContext,
                                    selectedDirectoryNames,
                                    includeTracks,
                                )
                            },
                            availableArchiveCleanupDirectoriesProvider = {
                                listArchiveCleanupDirectories()
                            },
                            onDeleteArchiveDirectories = { selectedDirectoryNames ->
                                deleteArchiveCleanupDirectories(selectedDirectoryNames)
                            },
                            openDeveloperToolsOnStart = openDeveloperToolsWhenMainOpens,
                            onDeveloperToolsOpened = {
                                openDeveloperToolsWhenMainOpens = false
                            },
                            onArchiveDirPickerStarted = ::beginArchiveDirectoryPicker,
                            onArchiveDirPickerFinished = ::finishArchiveDirectoryPicker,
                            onConfigQrScannerStarted = ::beginConfigQrScanner,
                            onConfigQrScannerFinished = ::finishConfigQrScanner,
                            onRequestExit = {
                                requestAppExit(AppExitRequestSource.QUIT_MENU)
                            },
                            workspace = { workspaceMenu, onAbout, onBluetoothStats ->
                        StreamsScreen(
                            onPlayCapturedVideo = playCapturedVideo,
                            onBack = {},
                            workspaceMenu = workspaceMenu,
                            onAbout = onAbout,
                            onBluetoothStats = onBluetoothStats,
                            onMapStatusTap = { localViewModel.openConnectionOverlayFromCurrentScreen() },
                            onProximitySettingsTap = { localViewModel.showProximitySettings() },
                            viewModel = streamsViewModel,
                            remoteVideoStatus = activeRemoteVideoRequest?.let { request ->
                                val metrics = activeRemoteVideoMetrics
                                buildString {
                                    append("Remote viewing: ${request.requesterEmail}")
                                    if (metrics != null) {
                                        append(" • ${metrics.routeKind.replaceFirstChar { it.uppercase() }}")
                                        append(" • ${formatManagedVideoBytes(metrics.bytesSent)} sent")
                                        if (metrics.width > 0 && metrics.height > 0) {
                                            append(" • ${metrics.width}×${metrics.height}")
                                        }
                                        if (metrics.framesPerSecond > 0.0) {
                                            append(" • ${String.format(Locale.US, "%.1f", metrics.framesPerSecond)} fps")
                                        }
                                        if (metrics.bitrateBps > 0L) {
                                            append(" • ${String.format(Locale.US, "%.1f", metrics.bitrateBps / 1_000_000.0)} Mbps actual")
                                        }
                                    } else {
                                        append(" • Connecting")
                                    }
                                }
                            } ?: activeRemoteVideoFailure,
                            remoteVideoActive = activeRemoteVideoRequest != null,
                            remoteVideoDesignator = activeRemoteVideoRequest?.droneDesignator,
                            remoteRequesterEmail = activeRemoteVideoRequest?.requesterEmail,
                            remoteVideoMicrophoneEnabled = activeRemoteVideoMicrophoneEnabled,
                            remoteVideoMicrophoneError = activeRemoteVideoMicrophoneError,
                            onToggleRemoteVideoMicrophone = { toggleManagedVideoMicrophone() },
                            onTerminateRemoteVideo = { terminateManagedVideo() },
                        )
                            },
                        )
                    }
                    ActiveScreen.SETTINGS -> {
                        CaltopoSettingsScreen(
                            onSelectIncident = localViewModel::openIncidentSelectionFromSettings,
                            onPersonalAccountConnected = {
                                localViewModel.showMain()
                                localViewModel.onUIEvent(org.ncssar.rid2caltopo.ui.UIEvent.BrowseProfileSelected("personal"))
                            },
                            onPersonalCredentialLoggedOut = { localViewModel.returnToTeamCredential(openBrowser = false) },
                            onDismiss = {
                                reloadExternalDisplayConfig(forceRecreate = true)
                                localViewModel.showMain()
                            },
                            onShowDeveloperTools = {
                                reloadExternalDisplayConfig(forceRecreate = true)
                                openDeveloperToolsWhenMainOpens = true
                                localViewModel.showMain()
                            },
                        )
                    }
                    ActiveScreen.SCANNER -> {
                        ScannerScreen(onDismiss = { localViewModel.showMain() })
                    }
                }
                }
                }
                    }
                    // One persistent host follows every page without covering video controls.
                    // Keep the review dialog mounted while navigating between pages.
                    if (!waitingForSystemUnlock && mappingJob?.active != true) {
                        // Choose Map opens the same incident-map selection as the Live View Incident Map chip.
                        org.ncssar.rid2caltopo.ui.AwaitingMapPublicationPanel(
                            onChooseMap = { localViewModel.openConnectionOverlayFromCurrentScreen() },
                        )
                    }
                }
                // Defer ordinary dialogs while reconstruction owns the workspace; preserve access gates.
                if (!waitingForSystemUnlock && mappingJob?.active != true) {
                org.ncssar.rid2caltopo.ui.MapConnectionOverlayHost(localViewModel)
                if (shouldPresentDroneConfirmation(
                        hasPendingConfirmation = pendingDroneConfirmation != null,
                        activeInspectionRemoteId = activeInspectionRemoteId,
                    )
                ) pendingDroneConfirmation?.let { confirmationState ->
                    DroneSpecConfirmationDialog(
                        state = confirmationState,
                        onFieldChange = { organization, pilotCallsign, droneDescription ->
                            localViewModel.updatePendingDroneConfirmation(
                                organization = organization,
                                pilotCallsign = pilotCallsign,
                                droneDescription = droneDescription
                            )
                        },
                        onSave = { prepared ->
                            CTDebug("R2CActivity", "Drone confirmation Save clicked: remoteId=${confirmationState.remoteId}")
                            localViewModel.savePendingDroneConfirmation(prepared = prepared)
                            if (localViewModel.pendingDroneConfirmation.value == null) {
                                streamsViewModel.requestAutomaticStreamPairingAfterConfirmation(
                                    confirmationState.remoteId
                                )
                            }
                        },
                        onPairSession = localViewModel::pairPendingDroneForSession,
                        onCancelPairing = localViewModel::dismissConfirmationForInspection,
                        onInspect = {
                            streamsViewModel.inspectDrone(confirmationState.remoteId)
                        },
                        onUnknown = {
                            CTDebug("R2CActivity", "Drone confirmation Ignore clicked: remoteId=${confirmationState.remoteId}")
                            localViewModel.markPendingDroneConfirmationUnknown()
                        },
                    )
                }
                // Desk Pod button Confirm/Cancel (BTRX 0x0108): a card over the map, below the alerts.
                org.ncssar.rid2caltopo.ui.BtrxButtonConfirmHost()
                // Which Desk Pod to connect to. A card at the bottom; nothing connects without a Yes.
                org.ncssar.rid2caltopo.ui.BtrxDeskPodChoiceHost()
                ProximityAlertHost(
                    onSuspend = { ProximityAlertCenter.suspendCurrentAlert() },
                    onMap = { alert ->
                        streamsViewModel.showMapOnly()
                        streamsViewModel.requestProximityMapFocus(
                            firstLat = alert.firstLat,
                            firstLng = alert.firstLng,
                            secondLat = alert.secondLat,
                            secondLng = alert.secondLng
                        )
                        if (shouldRouteAlertToPhone()) {
                            localViewModel.showStreams()
                        }
                        ProximityAlertCenter.suspendCurrentAlert()
                    }
                )
                DroneSignalLossAlertHost()
                ControllerSignalStrengthAlertHost()
                DroneScoutBridgeAlertHost()
                SpokenWarningAlertHost()
                pendingVideoStreamRequest?.takeIf {
                    shouldPresentVideoApproval(
                        pendingVideoPreflightRouteKind,
                        pendingVideoPreflightFailure,
                    )
                }?.let { request ->
                    VideoStreamRequestDialog(
                        request = request,
                        activeRequesterEmail = currentRemoteVideoRequesterEmail(),
                        preflightRouteKind = pendingVideoPreflightRouteKind,
                        estimatedUplinkBps = pendingVideoPreflightBps,
                        preflightFailure = pendingVideoPreflightFailure,
                        onApprove = { choice ->
                            CaltopoClient.CTDebug(
                                "ManagedVideoApproval",
                                "Start selected request=${request.requestId} " +
                                    "quality=${choice.width}x${choice.height}@${choice.fps} " +
                                    "bitrate=${choice.bitrateBps}",
                            )
                            redirectActiveManagedVideo(request.requesterEmail)
                            approvedVideoSelections[request.requestId] =
                                ApprovedVideoSelection(request, choice)
                            R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
                                .respondToVideoStreamRequest(
                                    request.requestId,
                                    true,
                                    choice.width,
                                    choice.height,
                                    choice.fps,
                                    choice.bitrateBps,
                                )
                            pendingVideoRequestExpiryJob?.cancel()
                            pendingVideoRequestExpiryJob = null
                            org.ncssar.rid2caltopo.ui.AlertBellCenter.setVideoRequestPending(false)
                            pendingVideoStreamRequest = null
                            pendingVideoPreflightRouteKind = null
                            pendingVideoPreflightBps = null
                            pendingVideoPreflightFailure = null
                        },
                        onDecline = {
                            R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
                                .respondToVideoStreamRequest(
                                    request.requestId, false, 0, 0, 0.0, 0L,
                                )
                            releaseManagedVideoLiveSource(request.requestId)
                            pendingVideoRequestExpiryJob?.cancel()
                            pendingVideoRequestExpiryJob = null
                            org.ncssar.rid2caltopo.ui.AlertBellCenter.setVideoRequestPending(false)
                            pendingVideoStreamRequest = null
                            pendingVideoPreflightRouteKind = null
                            pendingVideoPreflightBps = null
                            pendingVideoPreflightFailure = null
                        },
                    )
                }
                pendingRecordingDownloadRequest?.let { request ->
                    AlertDialog(
                        onDismissRequest = {},
                        title = { Text("Recording Download Request") },
                        text = {
                            Text(
                                "${request.requesterEmail} requested the recorded video for " +
                                    "${request.droneDesignator}. Approve transfer to the authorized tracker account?"
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
                                    .respondToRecordingDownloadRequest(request.requestId, true)
                                R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
                                    .uploadRecordingDownload(request)
                                pendingRecordingRequestExpiryJob?.cancel()
                                pendingRecordingRequestExpiryJob = null
                                pendingRecordingDownloadRequest = null
                            }) { Text("Approve transfer") }
                        },
                        dismissButton = {
                            TextButton(onClick = {
                                R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
                                    .respondToRecordingDownloadRequest(request.requestId, false)
                                pendingRecordingRequestExpiryJob?.cancel()
                                pendingRecordingRequestExpiryJob = null
                                pendingRecordingDownloadRequest = null
                            }) { Text("Decline") }
                        },
                        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                    )
                }
                if (maPackageImportState !is org.ncssar.rid2caltopo.data.MutualAidPackageImportState.Idle) {
                    MutualAidPackageImportDialog(
                        state = maPackageImportState,
                        onDismiss = { MutualAidPackageTransferManager.dismissImportState() },
                        onCancel = { MutualAidPackageTransferManager.cancelImport() },
                        onRetry = { MutualAidPackageTransferManager.retryImport(this@R2CActivity) }
                    )
                }
                if (bluetoothDisabled && !bluetoothDisabledAcknowledged) {
                    BluetoothDisabledDialog(
                        onOpenBluetoothSettings = { openBluetoothSettings() },
                        onContinue = { bluetoothDisabledAcknowledged = true },
                    )
                }
                pendingTrackerReauthenticationUrl?.let {
                    TrackerReauthenticationDialog(
                        onSignIn = ::openPendingTrackerReauthentication,
                        onContinueOffline = {
                            pendingTrackerReauthenticationUrl = null
                        },
                    )
                }
                if (trackerReenrollmentRequired) {
                    TrackerReenrollmentRequiredDialog(
                        onDismiss = { trackerReenrollmentRequired = false },
                    )
                }
                if (pendingAppExitSource != null) {
                    ConfirmAppExitDialog(
                        onCancel = cancelAppExit,
                        onConfirm = confirmAppExit,
                    )
                }
                if (savingVideoBeforeQuit) {
                    SavingVideoBeforeQuitDialog(onCloseNow = closeBeforeVideoSaved)
                }
                }
                // Outside adaptive map/video composition, after all ordinary dialogs, behind the access gate.
                if (!waitingForSystemUnlock) org.ncssar.rid2caltopo.mapping.MappingWorkspaceHost(onViewRequested={
                    streamsViewModel.showMapOnly()
                    localViewModel.showStreams()
                })
                if (waitingForSystemUnlock) {
                    OrganizationAccessGate(
                        protectedAccountName = organizationName.ifEmpty { "CalTopo" },
                        state = organizationAccessState,
                        errorMessage = null,
                        onUnlock = { requestOrganizationAccessAuthentication(userRequested = true) },
                        onOpenSecuritySettings = {},
                        onQuit = { CaltopoClient.QuitApplication() },
                    )
                }
            }
        }
        TermsAcceptanceStore(this).read()?.takeIf { it.isCurrent() }?.let { record ->
            lifecycleScope.launch(Dispatchers.IO) {
                CaltopoClient.CTLog("INFO", "Terms", record.logMessage("TermsAcceptanceRestored"))
            }
            continueAfterLaunchTerms()
        }
    }

    fun lockOrganizationAccessAndAuthenticate() {
        if (!configuredAccessAuthenticationRequired()) return
        organizationAccessSession.invalidate()
        organizationAccessState = OrganizationAccessState.LOCKED
        organizationAccessError = null
        requestOrganizationAccessAuthentication()
    }

    /**
     * Waits briefly for the OS unlock behind the opaque cover. USER_PRESENT and the direct KeyguardManager check
     * both end the wait; if neither arrives, the gate's Unlock button restores manual recovery. The timeout never
     * grants access or clears the pending handoff.
     */
    private fun waitForSystemUnlock() {
        organizationAccessState = OrganizationAccessState.WAITING_FOR_SYSTEM_UNLOCK
        systemUnlockPresentationJob?.cancel()
        systemUnlockPresentationJob = lifecycleScope.launch {
            delay(750L)
            if (organizationAccessState == OrganizationAccessState.WAITING_FOR_SYSTEM_UNLOCK &&
                !acceptCompletedSystemUnlock()
            ) {
                organizationAccessState = OrganizationAccessState.LOCKED
            }
        }
        CTDebug(TAG, "Organization access is waiting for the completed system unlock")
    }

    /** Accepts a completed OS unlock (secure device, now unlocked) that ended a screen lock. */
    private fun acceptCompletedSystemUnlock(): Boolean {
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!organizationAccessSession.authenticateFromCompletedSystemUnlock(
                deviceSecure = keyguardManager.isDeviceSecure,
                deviceLocked = keyguardManager.isDeviceLocked,
            )
        ) {
            return false
        }
        grantOrganizationAccess("Organization access accepted the completed device unlock")
        return true
    }

    /** Shows protected content and runs an intent that arrived while access was locked. */
    private fun grantOrganizationAccess(logMessage: String) {
        systemUnlockPresentationJob?.cancel()
        organizationAccessState = OrganizationAccessState.UNLOCKED
        organizationAccessError = null
        CTDebug(TAG, logMessage)
        pendingOrganizationAccessIntent?.let { pendingIntent ->
            pendingOrganizationAccessIntent = null
            setIntent(
                Intent(this@R2CActivity, R2CActivity::class.java)
                    .setAction(Intent.ACTION_MAIN)
            )
            handleR2cIntent(pendingIntent)
            handleOpenDownloadMapIntent(pendingIntent)
        }
    }

    private fun requestOrganizationAccessAuthentication(userRequested: Boolean = false) {
        if (!configuredAccessAuthenticationRequired()) {
            organizationAccessSession.invalidate()
            organizationAuthenticationCancellation?.cancel()
            organizationAuthenticationCancellation = null
            organizationAccessState = OrganizationAccessState.UNLOCKED
            organizationAccessError = null
            return
        }
        if (organizationAccessState == OrganizationAccessState.UNLOCKED ||
            organizationAccessState == OrganizationAccessState.AUTHENTICATING
        ) {
            return
        }

        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (acceptSystemAuthenticationAfterScreenUnlock()) {
            grantOrganizationAccess("Organization access accepted a recent device credential")
            return
        }
        when (
            organizationAccessRequestAction(
                sessionAuthenticated = organizationAccessSession.isAuthenticated(),
                awaitingSystemUnlock = organizationAccessSession.isAwaitingSystemUnlock(),
                deviceSecure = keyguardManager.isDeviceSecure,
                deviceLocked = keyguardManager.isDeviceLocked,
                userRequested = userRequested,
            )
        ) {
            OrganizationAccessRequestAction.SHOW_UNLOCKED -> {
                grantOrganizationAccess("Organization access is already authenticated; no prompt needed")
                return
            }
            OrganizationAccessRequestAction.ACCEPT_SYSTEM_UNLOCK -> {
                if (acceptCompletedSystemUnlock()) return
            }
            OrganizationAccessRequestAction.WAIT_FOR_SYSTEM_UNLOCK -> {
                waitForSystemUnlock()
                return
            }
            OrganizationAccessRequestAction.PROMPT -> Unit
        }
        if (!keyguardManager.isDeviceSecure) {
            organizationAccessState = OrganizationAccessState.DEVICE_SECURITY_REQUIRED
            organizationAccessError =
                "No secure device credential is configured. Set up a PIN, pattern, " +
                    "password, or biometrics in system Settings; protected access cannot be bypassed."
            CTError(TAG, "Organization access requires a secure device lock.")
            return
        }

        organizationAccessState = OrganizationAccessState.AUTHENTICATING
        organizationAccessError = null
        val cancellation = CancellationSignal()
        organizationAuthenticationCancellation = cancellation
        val prompt = BiometricPrompt.Builder(this)
            .setTitle("Unlock protected access")
            .setSubtitle("Use biometrics or your device PIN, pattern, or password")
            .setDeviceCredentialAllowed(true)
            .build()
        prompt.authenticate(
            cancellation,
            mainExecutor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    organizationAuthenticationCancellation = null
                    organizationPromptCancelledByScreenLock = false
                    organizationAccessSession.markAuthenticated()
                    grantOrganizationAccess("Device owner authenticated for organization access")
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    organizationAuthenticationCancellation = null
                    // The system may also dismiss the prompt itself as the screen turns off.
                    val cancelledByScreenLock = organizationPromptCancelledByScreenLock ||
                        !(getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
                    organizationPromptCancelledByScreenLock = false
                    if (organizationAccessSession.isAuthenticated()) {
                        organizationAccessState = OrganizationAccessState.UNLOCKED
                        organizationAccessError = null
                        return
                    }
                    organizationAccessSession.authenticationPromptAbandoned(cancelledByScreenLock)
                    if (organizationAccessSession.isAwaitingSystemUnlock()) {
                        // The device unlock that follows this screen lock still counts (onResume accepts it).
                        organizationAccessState = OrganizationAccessState.WAITING_FOR_SYSTEM_UNLOCK
                        organizationAccessError = null
                        CTDebug(TAG, "Organization prompt cancelled by screen lock; waiting for the device unlock")
                        return
                    }
                    organizationAccessState = OrganizationAccessState.LOCKED
                    organizationAccessError =
                        "Authentication was not completed. Organization maps remain locked."
                    CTDebug(
                        TAG,
                        "Organization authentication not completed code=$errorCode",
                    )
                }
            },
        )
    }

    private fun acceptSystemAuthenticationAfterScreenUnlock(): Boolean {
        if (Build.VERSION.SDK_INT < 35) return false
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        return try {
            val biometricManager = getSystemService(BiometricManager::class.java)
            val lastAuthenticationTime = biometricManager.getLastAuthenticationTime(
                BiometricManager.Authenticators.DEVICE_CREDENTIAL or
                    BiometricManager.Authenticators.BIOMETRIC_STRONG,
            )
            val accepted = lastAuthenticationTime != BiometricManager.BIOMETRIC_NO_AUTHENTICATION &&
                organizationAccessSession.authenticateFromSystemUnlock(
                    authenticationElapsedRealtimeMs = lastAuthenticationTime,
                    deviceLocked = keyguardManager.isDeviceLocked,
                ) || (lastAuthenticationTime != BiometricManager.BIOMETRIC_NO_AUTHENTICATION &&
                organizationAccessSession.authenticateFromRecentSystemCredential(
                    authenticationElapsedRealtimeMs = lastAuthenticationTime,
                    nowElapsedRealtimeMs = SystemClock.elapsedRealtime(),
                    deviceSecure = keyguardManager.isDeviceSecure,
                    deviceLocked = keyguardManager.isDeviceLocked,
                ))
            if (accepted) {
                organizationAccessError = null
                CTDebug(TAG, "Organization access accepted recent system authentication")
            }
            accepted
        } catch (e: RuntimeException) {
            CTDebug(TAG, "Recent system authentication query unavailable: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun acceptLaunchDisclaimer() {
        if (launchDisclaimerAccepted || termsAcceptanceSaving) return
        termsAcceptanceSaving = true
        termsAcceptanceError = null
        lifecycleScope.launch {
            val record = TermsAcceptance(ApplicationTerms.version, LAUNCH_DISCLAIMER_TEXT, System.currentTimeMillis())
            val saved = withContext(Dispatchers.IO) {
                val persisted = TermsAcceptanceStore(this@R2CActivity).save(record)
                if (persisted) CaltopoClient.CTLog("INFO", "Terms", record.logMessage("TermsAccepted"))
                persisted
            }
            termsAcceptanceSaving = false
            if (saved) continueAfterLaunchTerms()
            else termsAcceptanceError = "Unable to save acceptance. Please try again."
        }
    }

    private fun continueAfterLaunchTerms() {
        if (launchDisclaimerAccepted) return
        CaltopoClient.CheckIdle()
        if (CaltopoClient.IsExitRequested()) {
            CTDebug(TAG, "Launch acceptance idle check requested app exit")
            if (!isFinishing) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    finishAndRemoveTask()
                } else {
                    finish()
                }
            }
            return
        }
        launchDisclaimerAccepted = true
        if (configuredAccessAuthenticationRequired() &&
            organizationAccessState != OrganizationAccessState.UNLOCKED &&
            intent?.action == Intent.ACTION_VIEW
        ) {
            pendingOrganizationAccessIntent = Intent(intent)
        }
        requestOrganizationAccessAuthentication()
        refreshExternalDisplay()
        // Handle org-config QR scan that launched or re-launched this activity.
        if (pendingOrganizationAccessIntent == null) {
            handleR2cIntent(intent)
        }
        handleStreamsQualificationIntent(intent)
        handleOpenDownloadMapIntent(intent)
        if (!InitializedCalled) {


            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                checkPermission(Manifest.permission.NEARBY_WIFI_DEVICES)
                checkPermission(Manifest.permission.POST_NOTIFICATIONS)
            }

            checkPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
            checkPermission(Manifest.permission.ACCESS_FINE_LOCATION)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                checkPermission(Manifest.permission.BLUETOOTH_SCAN)
                checkPermission(Manifest.permission.BLUETOOTH_CONNECT)
            }

            if (!outstandingPermissionsList.isEmpty()) {
                val permArray = outstandingPermissionsList.toTypedArray<String?>()
                ActivityCompat.requestPermissions(
                    this,
                    permArray,
                    Constants.REQUEST_BULK_PERMISSIONS
                )
            } else {
                initialize()
            }
        }
    }

    fun openUri(uriString : String?, mimeType: String? = null) {
        val uri : Uri = uriString?.toUri() ?: "https://www.caltopo.com".toUri()
        val intent = Intent(Intent.ACTION_VIEW, uri)
        mimeType?.let {
            intent.setDataAndType(uri, it)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        if (intent.resolveActivity(packageManager) != null) {
            startActivity(intent)
        } else {
            showToast("No app found to open $uri")
        }
    }

    private fun checkBluetoothSupport() {
        MyDeviceName = AndroidDeviceIdentity.displayName(this)
        CTDebug(TAG, "Setting MyDeviceName to:$MyDeviceName")
        refreshBluetoothDisabledState("support check")
    }

    private fun registerBluetoothStateReceiver() {
        if (bluetoothStateReceiverRegistered) return
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(bluetoothStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(bluetoothStateReceiver, filter)
        }
        bluetoothStateReceiverRegistered = true
    }

    private fun unregisterBluetoothStateReceiver() {
        if (!bluetoothStateReceiverRegistered) return
        try {
            unregisterReceiver(bluetoothStateReceiver)
        } catch (e: Exception) {
            CTError(TAG, "unregisterBluetoothStateReceiver() raised:", e)
        } finally {
            bluetoothStateReceiverRegistered = false
        }
    }

    private fun registerScreenLockReceiver() {
        if (screenLockReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Samsung sends USER_PRESENT from System UI's privileged app UID, not
            // the system UID. NOT_EXPORTED silently excludes that unlock event.
            // Both actions in this filter are protected OS broadcasts: ordinary
            // apps cannot send them. Keep custom actions out of this receiver.
            registerReceiver(screenLockReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenLockReceiver, filter)
        }
        screenLockReceiverRegistered = true
    }

    private fun unregisterScreenLockReceiver() {
        if (!screenLockReceiverRegistered) return
        try {
            unregisterReceiver(screenLockReceiver)
        } catch (e: Exception) {
            CTError(TAG, "unregisterScreenLockReceiver() raised:", e)
        } finally {
            screenLockReceiverRegistered = false
        }
    }

    private fun beginArchiveDirectoryPicker(): Boolean {
        val started = beginTrustedExternalFlowWhenRequired(
            authenticationRequired = configuredAccessAuthenticationRequired()
        ) {
            organizationAccessSession.beginTrustedExternalFlow(
                OrganizationExternalFlow.ARCHIVE_DIRECTORY_PICKER
            )
        }
        if (!started) {
            CTError(TAG, "Archive directory picker could not begin a trusted external flow")
        }
        return started
    }

    private fun finishArchiveDirectoryPicker() {
        organizationAccessSession.completeTrustedExternalFlow(
            OrganizationExternalFlow.ARCHIVE_DIRECTORY_PICKER
        )
        CaltopoMap.GetMyLocation()?.let { location ->
            streamsViewModel.prefetchTerrainForLocation(
                location.latitude,
                location.longitude,
            )
        }
    }

    private fun beginConfigQrScanner(): Boolean {
        val started = beginTrustedExternalFlowWhenRequired(
            authenticationRequired = configuredAccessAuthenticationRequired()
        ) {
            organizationAccessSession.beginTrustedExternalFlow(
                OrganizationExternalFlow.CONFIG_QR_SCANNER
            )
        }
        if (!started) {
            CTError(TAG, "Config QR scanner could not begin a trusted external flow")
        }
        return started
    }

    private fun finishConfigQrScanner() {
        organizationAccessSession.completeTrustedExternalFlow(
            OrganizationExternalFlow.CONFIG_QR_SCANNER
        )
    }

    private var bluetoothStateGeneration = 0L
    private var bluetoothStateJob: kotlinx.coroutines.Job? = null
    private val bluetoothStateWorker = Dispatchers.IO.limitedParallelism(1)

    private data class BluetoothSupport(val present: Boolean, val enabled: Boolean, val coded: Boolean, val extended: Boolean)

    private fun refreshBluetoothDisabledState(reason: String) {
        val generation = ++bluetoothStateGeneration
        bluetoothStateJob?.cancel()
        bluetoothStateJob = lifecycleScope.launch {
            val support = withContext(bluetoothStateWorker) {
                try {
                    val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                        checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                    if (!permitted) BluetoothSupport(false, false, false, false)
                    else {
                        val adapter = BluetoothScanner.getBluetoothAdapter()
                        BluetoothSupport(adapter != null, adapter?.isEnabled == true,
                            adapter?.isLeCodedPhySupported == true, adapter?.isLeExtendedAdvertisingSupported == true)
                    }
                } catch (error: SecurityException) {
                    CTError(TAG, "Bluetooth permission changed during state query", error)
                    BluetoothSupport(false, false, false, false)
                } catch (error: IllegalStateException) {
                    CTError(TAG, "Bluetooth state changed during query", error)
                    BluetoothSupport(false, false, false, false)
                }
            }
            if (generation != bluetoothStateGeneration) return@launch
            legacyBluetoothSupported = support.enabled
            codedPhySupported = support.coded
            extendedAdvertisingSupported = support.extended
            setBluetoothDisabledPanelVisible(shouldShowBluetoothDisabledPanel(support.present, support.enabled), reason)
        }
    }

    private fun setBluetoothDisabledPanelVisible(visible: Boolean, reason: String) {
        if (!visible) bluetoothDisabledAcknowledged = false
        if (bluetoothDisabled != visible) {
            CTDebug(TAG, "bluetooth disabled panel visible=$visible ($reason)")
        }
        bluetoothDisabled = visible
    }

    private fun openBluetoothSettings() {
        try {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (e: Exception) {
            CTError(TAG, "openBluetoothSettings() raised:", e)
            showToast("Unable to open Bluetooth settings")
        }
    }

    private fun checkNaNSupport() {
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)) {
            nanSupported = true
        }
    }

    private fun checkWiFiSupport() {
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) {
            wifiSupported = true
        }
    }

    private fun reloadExternalDisplayConfig(forceRecreate: Boolean = false) {
        externalDisplayConfig = ExternalDisplayPrefs.load(this)
        refreshExternalDisplay(forceRecreate = forceRecreate)
    }

    private fun shouldRouteAlertToPhone(): Boolean {
        return when (externalDisplayConfig.alertRouting) {
            ExternalDisplayAlertRouting.PhoneOnly -> true
            ExternalDisplayAlertRouting.ExternalOnly ->
                !externalDisplayConnected || externalDisplayConfig.mode != ExternalDisplayMode.AppManaged
            ExternalDisplayAlertRouting.Both -> true
        }
    }

    private fun findPresentationDisplay(): Display? {
        val displays = displayManager?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            ?: return null
        val primaryDisplayId = display?.displayId
        return displays.firstOrNull { it.displayId != primaryDisplayId } ?: displays.firstOrNull()
    }

    private fun refreshExternalDisplay(forceRecreate: Boolean = false) {
        val targetDisplay = findPresentationDisplay()
        externalDisplayConnected = targetDisplay != null
        if (externalDisplayConfig.mode != ExternalDisplayMode.AppManaged ||
            !externalDisplayConfig.autoOpenOnConnect ||
            targetDisplay == null) {
            dismissExternalDisplay(returnPhoneToMain = targetDisplay == null)
            return
        }
        val existing = externalDisplayPresentation
        val sameDisplay = existing?.display?.displayId == targetDisplay.displayId
        if (!forceRecreate && sameDisplay && existing?.isShowing == true) return
        dismissExternalDisplay(returnPhoneToMain = false)
        externalDisplayPresentation = ExternalDisplayPresentation(
            outerContext = this,
            display = targetDisplay,
            streamsViewModel = streamsViewModel,
            config = externalDisplayConfig,
            lifecycleOwner = this,
            savedStateRegistryOwner = this as SavedStateRegistryOwner,
            viewModelStoreOwner = this
        ).also {
            try {
                it.show()
            } catch (e: Exception) {
                CTError(TAG, "Unable to show external display presentation.", e)
                externalDisplayPresentation = null
            }
        }
    }

    private fun dismissExternalDisplay(returnPhoneToMain: Boolean) {
        val hadPresentation = externalDisplayPresentation != null
        externalDisplayPresentation?.dismiss()
        externalDisplayPresentation = null
        if (hadPresentation) {
            CTDebug(
                TAG,
                "dismissExternalDisplay(returnPhoneToMain=$returnPhoneToMain, hadPresentation=$hadPresentation, " +
                    "returnToPhoneOnly=${externalDisplayConfig.returnToPhoneOnlyLayoutOnDisconnect}, activeScreen=${localViewModel.activeScreen.value})"
            )
        }
        if (returnPhoneToMain &&
            hadPresentation &&
            externalDisplayConfig.returnToPhoneOnlyLayoutOnDisconnect &&
            localViewModel.activeScreen.value == ActiveScreen.STREAMS) {
            CTDebug(TAG, "dismissExternalDisplay(): returning phone from Streams to Main after presentation dismissal.")
            localViewModel.showMain()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<String>,
        grantResults: IntArray
    ) {
        CTDebug(TAG,String.format(Locale.US,
            "onRequestPermissionsResult(%d)", requestCode))
        super.onRequestPermissionsResult(requestCode, permissions as Array<out String>, grantResults)
        if (requestCode == REQUEST_MANAGED_VIDEO_MICROPHONE) {
            val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
            pendingManagedVideoMicrophoneEnable = false
            if (granted) {
                managedVideoMediaPeer?.setMicrophoneEnabled(true)
            } else {
                activeRemoteVideoMicrophoneEnabled = false
                activeRemoteVideoMicrophoneError = "Microphone permission denied"
            }
            return
        }
        if (requestCode == Constants.REQUEST_BULK_PERMISSIONS) {
            for (i in permissions.indices) {
                outstandingPermissionsList.remove(permissions[i])
                if (grantResults[i] != PackageManager.PERMISSION_GRANTED) {
                    CTError(
                        TAG,
                        "onRequestPermissionsResult: Did not get " + permissions[i]
                    )
                } else {
                    CTDebug(
                        TAG,
                        "onRequestPermissionsResult(): Received " + permissions[i]
                    )
                }
            }
        }
        if (outstandingPermissionsList.isEmpty()) initialize()
    }


    private fun initialize() {
        if (InitializedCalled) return
        checkBluetoothSupport()
        checkNaNSupport()
        checkWiFiSupport()
        CTDebug(TAG, "initialize()")
        InitializedCalled = true
        CaltopoClient.InitArchiveDir()

        // The monitor follows visible app activities and performs GMS work on its worker.
        DeviceLocationMonitor.setLocationListener { location ->
            streamsViewModel.prefetchTerrainForLocation(location.latitude, location.longitude)
        }
        DeviceLocationMonitor.ensureStarted(applicationContext)
        CTDebug(
            TAG,
            String.format(
                Locale.US,
                "onCreate(): Requesting ScanningService start from activity 0x%x restarting=%s running=%s",
                this.hashCode(),
                RestartingFlag,
                ScanningService.IsRunning()
            )
        )
        ScanningService.requestStart(applicationContext)

        CTDebug(
            TAG,
            String.format(
                Locale.US,
                "onCreate(): Requesting MediaMTXService start restarting=%s running=%s",
                RestartingFlag,
                MediaMTXService.IsRunning()
            )
        )
        MediaMTXService.requestStart(applicationContext)
        RestartingFlag = false
    }

    private fun detachLocationListener() {
        DeviceLocationMonitor.setLocationListener(null)
    }

    private fun stopLocationUpdates() {
        detachLocationListener()
        // Disable the monitor for this app session without unbinding on the main thread.
        DeviceLocationMonitor.stop()
    }

    fun showToast(message: String) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.R) Toast.makeText(
            baseContext,
            message,
            Toast.LENGTH_LONG
        ).show()
        else {
            val view : View = findViewById<View>(android.R.id.content).rootView

            val snackbar: Snackbar = Snackbar.make(
                view,
                message,
                Snackbar.LENGTH_LONG
            )
            val snackView: View = snackbar.getView()
            val snackTextView: TextView =
                snackView.findViewById(com.google.android.material.R.id.snackbar_text)
            snackTextView.setTextIsSelectable(true)
            snackTextView.maxLines = 5
            snackbar.show()
        }
    }

    fun beginTrackerReauthentication(url: String) {
        runOnUiThread {
            TrackerEnrollmentClient.markDeviceReconciliationPending(this)
            pendingTrackerReauthenticationUrl = url
        }
    }

    private fun reconcileDeviceAuthorizationAfterReauthentication() {
        if (!TrackerEnrollmentClient.isDeviceReconciliationPending(this)) {
            resumeTrackerAfterReauthentication()
            return
        }
        if (deviceReconciliationInFlight) return
        deviceReconciliationInFlight = true
        lifecycleScope.launch {
            runCatching {
                TrackerEnrollmentClient.replacementCandidates()
            }.onSuccess { candidates ->
                if (candidates.isEmpty()) {
                    TrackerEnrollmentClient.clearDeviceReconciliationPending(this@R2CActivity)
                    deviceReconciliationInFlight = false
                    resumeTrackerAfterReauthentication()
                } else {
                    showDeviceReplacementQuestion(candidates)
                }
            }.onFailure { error ->
                deviceReconciliationInFlight = false
                CTError(
                    TAG,
                    "Unable to check whether this Android tablet replaces an earlier authorization",
                    error as? Exception ?: RuntimeException(error),
                )
                showToast("Tracker could not check this tablet's earlier authorization. It will try again later.")
                resumeTrackerAfterReauthentication()
            }
        }
    }

    private fun showDeviceReplacementQuestion(
        candidates: List<TrackerDeviceReplacementCandidate>,
    ) {
        if (isFinishing || isDestroyed) {
            deviceReconciliationInFlight = false
            return
        }
        val model = candidates.firstNotNullOfOrNull { candidate ->
            candidate.deviceModel.takeIf { it.isNotBlank() }
        } ?: AndroidDeviceIdentity.modelName()
        val singleCandidate = candidates.singleOrNull()
        deviceReconciliationDialog?.dismiss()
        deviceReconciliationDialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(
                singleCandidate?.let { "Is this ${it.deviceName}?" }
                    ?: "Is this an existing $model?"
            )
            .setMessage(
                if (singleCandidate != null) {
                    "Tracker already knows this tablet name. Is this the same physical tablet?"
                } else {
                    "Tracker already knows ${candidates.size} matching tablets. Is this one of them?"
                }
            )
            .setPositiveButton("Yes, same tablet") { _, _ ->
                if (singleCandidate != null) {
                    replaceEarlierDeviceAuthorization(singleCandidate)
                } else {
                    showEarlierDeviceChooser(candidates)
                }
            }
            .setNegativeButton("No, new tablet") { _, _ ->
                TrackerEnrollmentClient.clearDeviceReconciliationPending(this)
                deviceReconciliationInFlight = false
                resumeTrackerAfterReauthentication()
            }
            .setCancelable(false)
            .create()
        deviceReconciliationDialog?.show()
        deviceReconciliationDialog?.window?.let(UserInteractionTracker::observe)
    }

    private fun showEarlierDeviceChooser(
        candidates: List<TrackerDeviceReplacementCandidate>,
    ) {
        deviceReconciliationDialog?.dismiss()
        deviceReconciliationDialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Which tablet is this?")
            .setItems(candidates.map { it.deviceName }.toTypedArray()) { _, index ->
                replaceEarlierDeviceAuthorization(candidates[index])
            }
            .setNegativeButton("Back") { _, _ ->
                showDeviceReplacementQuestion(candidates)
            }
            .setCancelable(false)
            .create()
        deviceReconciliationDialog?.show()
        deviceReconciliationDialog?.window?.let(UserInteractionTracker::observe)
    }

    private fun replaceEarlierDeviceAuthorization(
        candidate: TrackerDeviceReplacementCandidate,
    ) {
        lifecycleScope.launch {
            runCatching {
                TrackerEnrollmentClient.replaceDeviceAuthorization(
                    candidate.credentialId,
                )
            }.onSuccess { canonicalName ->
                AndroidDeviceIdentity.applyManagedDisplayName(
                    this@R2CActivity,
                    canonicalName,
                )
                MyDeviceName = canonicalName
                TrackerEnrollmentClient.clearDeviceReconciliationPending(this@R2CActivity)
                deviceReconciliationInFlight = false
                showToast("Restored this tablet as $canonicalName.")
                resumeTrackerAfterReauthentication()
            }.onFailure { error ->
                deviceReconciliationInFlight = false
                CTError(
                    TAG,
                    "Unable to replace the earlier Android tablet authorization",
                    error as? Exception ?: RuntimeException(error),
                )
                showToast(error.message ?: "Tracker could not restore the earlier tablet authorization.")
                resumeTrackerAfterReauthentication()
            }
        }
    }

    private fun resumeTrackerAfterReauthentication() {
        TrackerEnrollmentClient.retryManagedConfigurationBootstrap(this)
        NotamCenter.requestImmediateRefresh()
        AirspaceCenter.requestImmediateRefresh()
        CaltopoClient.CheckUnreportedFiles()
        R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
            .resumeAfterReauthentication()
    }
    fun showTrackerReenrollmentRequired() {
        runOnUiThread {
            val credential = CaltopoClient.GetTrackerUploadApiKey()
            if (lastRejectedTrackerCredential == credential) return@runOnUiThread
            lastRejectedTrackerCredential = credential
            trackerReenrollmentRequired = true
        }
    }

    private fun openPendingTrackerReauthentication() {
        val url = pendingTrackerReauthenticationUrl ?: return
        if (!shouldOpenTrackerReauthentication(trackerReauthenticationBrowserOpen)) {
            CTDebug(TAG, "Tracker reauthentication browser is already open")
            return
        }
        organizationAccessSession.beginTrustedExternalFlow(
            OrganizationExternalFlow.TRACKER_REAUTHENTICATION_BROWSER
        )
        trackerReauthenticationBrowserOpen = true
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            trackerReauthenticationBrowserOpen = false
            organizationAccessSession.completeTrustedExternalFlow(
                OrganizationExternalFlow.TRACKER_REAUTHENTICATION_BROWSER
            )
            showToast("Unable to open Tracker sign-in. Tap Sign in to try again.")
        }
    }

    public override fun onDestroy() {
        if (!settingsReadyActivityCreated) { super.onDestroy(); return }
        deviceReconciliationDialog?.dismiss()
        deviceReconciliationDialog = null
        managedVideoMediaPeer?.close()
        managedVideoMediaPeer = null
        setVolumeControlStream(AudioManager.STREAM_ALARM)
        unregisterBluetoothStateReceiver()
        unregisterScreenLockReceiver()
        displayManager?.unregisterDisplayListener(displayListener)
        dismissExternalDisplay(returnPhoneToMain = false)
        val exitRequested = CaltopoClient.IsExitRequested()
        // Removing the task from Recents finishes the primary activity without
        // setting AppExitRequested. Every real primary-activity finish must run
        // shutdown so remote markers and active tracks are cleaned up.
        val shouldShutdown = shouldShutdownOnActivityDestroy(
            isPrimaryActivity = this === AppActivity,
            isFinishing = isFinishing,
            isChangingConfigurations = isChangingConfigurations,
        )

        if (shouldShutdown) {
            organizationAccessSession.invalidate()
            MappingWorkRuntime.onActivityFinished(explicitExit=exitRequested)
            try {
                stopLocationUpdates()
                R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator.setPeerListChangedListener(null)
                R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
                    .setVideoStreamRequestListener(null)
                val serviceOwnsShutdown = shouldServiceOwnShutdown(
                    exitRequested = exitRequested,
                    serviceRunning = ScanningService.IsRunning(),
                ) && ScanningService.BeginTaskRemovalShutdown("activity finished without Quit")
                AlertSpeechCoordinator.stop()
                if (serviceOwnsShutdown) {
                    // Recents swipe: ScanningService keeps the process alive until the shutdown
                    // (markers, map, tracks, state, session log, stream server) has finished.
                    CTDebug(TAG, "onDestroy() ScanningService runs the clean shutdown, then stops.")
                } else {
                    CTDebug(TAG,"onDestroy() shutting down streaming service..." )
                    MediaMTXService.requestStop(this)
                    CTDebug(TAG,"onDestroy() shutting down scanning service..." )
                    ScanningService.requestStop(this)
                    CaltopoClient.ShutdownAsync()
                    CTDebug(TAG, "onDestroy() archiving tracks...")
                }
                AppActivity = null
            } catch (e: Exception) {
                CTError(TAG, "onDestroy() raised:", e)
            }
        } else {
            detachLocationListener()
            CTDebug(
                TAG,
                String.format(
                    Locale.US,
                    "onDestroy() skipping app shutdown (thisIsApp=%s, isFinishing=%s, isChangingConfig=%s, exitRequested=%s)",
                    (this === AppActivity),
                    isFinishing,
                    isChangingConfigurations,
                    exitRequested
                )
            )
            if (isFinishing && !isChangingConfigurations) {
                if (this === AppActivity) AppActivity = null
            }
        }
        // Reset the one-shot initialization guard whenever the activity is truly
        // finishing (any path: Quit button, CheckIdle, or unexpected Shutdown call).
        // Without this reset, a cached process relaunch skips initialize() entirely
        // and the services never start.  Config-change rotations are excluded so that
        // a normal orientation change does not re-trigger service startup.
        if (isFinishing && !isChangingConfigurations) {
            CaltopoMap.SetMyLocationOverride(null)
            InitializedCalled = false
        }
        super.onDestroy()
    }

    override fun onVideoStreamRequest(request: VideoStreamViewRequest) {
        runOnUiThread {
            if (
                ManagedVideoSessionRecordingCatalog.findCached(
                    request.streamSessionId,
                ) == null
            ) {
                ManagedVideoStreamPresence.localLiveDesignator(request.streamSessionId)?.let {
                    requireManagedVideoLiveSource(request.requestId, it)
                }
            }
            if (!request.consentRequired &&
                org.ncssar.rid2caltopo.data.RemoteVideoControlPrefs.isEnabled(applicationContext)) {
                remoteControlledVideoRequests[request.requestId] = request
                CaltopoClient.CTDebug(
                    "ManagedVideoApproval",
                    "Remote-controlled request=${request.requestId}; requester selects quality",
                )
                return@runOnUiThread
            }
            pendingVideoStreamRequest = request
            org.ncssar.rid2caltopo.ui.AlertBellCenter.setVideoRequestPending(true)
            schedulePendingVideoRequestExpiry(request)
            pendingVideoPreflightRouteKind = null
            pendingVideoPreflightBps = null
            pendingVideoPreflightFailure = null
            SpokenWarningCenter.requestSpokenPhrase(
                kind = SpokenWarningKind.VideoStreamRequest,
                sourceKey = request.requestId,
                phrase = "Video Stream Request from ${request.requesterEmail}",
            )
            Toast.makeText(
                this,
                "Preparing routed video request from ${request.requesterEmail}",
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    override fun onRecordingDownloadRequest(request: RecordingDownloadRequest) {
        runOnUiThread {
            if (!request.consentRequired &&
                org.ncssar.rid2caltopo.data.RemoteVideoControlPrefs.isEnabled(applicationContext)) {
                R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
                    .uploadRecordingDownload(request)
                Toast.makeText(
                    this,
                    "Sending recording to ${request.requesterEmail}",
                    Toast.LENGTH_LONG,
                ).show()
                return@runOnUiThread
            }
            pendingRecordingDownloadRequest = request
            schedulePendingRecordingRequestExpiry(request)
            SpokenWarningCenter.requestSpokenPhrase(
                kind = SpokenWarningKind.VideoStreamRequest,
                sourceKey = "recording-${request.requestId}",
                phrase = "Recording Download Request from ${request.requesterEmail}",
            )
        }
    }

    private fun requestExpiryDelayMillis(expiresAt: String): Long {
        val deadlineMs = runCatching {
            Instant.parse(expiresAt).toEpochMilli()
        }.getOrElse {
            CaltopoClient.CTWarn(
                "ManagedVideoApproval",
                "Invalid tracker request expiry '$expiresAt'; applying 60-second bound",
            )
            System.currentTimeMillis() + 60_000L
        }
        return (deadlineMs - System.currentTimeMillis()).coerceAtLeast(0L)
    }

    private fun schedulePendingVideoRequestExpiry(request: VideoStreamViewRequest) {
        pendingVideoRequestExpiryJob?.cancel()
        pendingVideoRequestExpiryJob = lifecycleScope.launch {
            delay(requestExpiryDelayMillis(request.expiresAt))
            if (pendingVideoStreamRequest?.requestId != request.requestId) return@launch
            org.ncssar.rid2caltopo.ui.AlertBellCenter.setVideoRequestPending(false)
                            pendingVideoStreamRequest = null
            pendingVideoPreflightRouteKind = null
            pendingVideoPreflightBps = null
            pendingVideoPreflightFailure = null
            releaseManagedVideoLiveSource(request.requestId)
            CaltopoClient.CTDebug(
                "ManagedVideoApproval",
                "Video request timed out request=${request.requestId}",
            )
            Toast.makeText(
                this@R2CActivity,
                "Remote video request timed out",
                Toast.LENGTH_LONG,
            ).show()
            pendingVideoRequestExpiryJob = null
        }
    }

    private fun schedulePendingRecordingRequestExpiry(
        request: RecordingDownloadRequest,
    ) {
        pendingRecordingRequestExpiryJob?.cancel()
        pendingRecordingRequestExpiryJob = lifecycleScope.launch {
            delay(requestExpiryDelayMillis(request.expiresAt))
            if (pendingRecordingDownloadRequest?.requestId != request.requestId) {
                return@launch
            }
            pendingRecordingDownloadRequest = null
            CaltopoClient.CTDebug(
                "ManagedVideoApproval",
                "Recording request timed out request=${request.requestId}",
            )
            Toast.makeText(
                this@R2CActivity,
                "Recording transfer request timed out",
                Toast.LENGTH_LONG,
            ).show()
            pendingRecordingRequestExpiryJob = null
        }
    }

    override fun onVideoPreflightResult(
        requestId: String,
        routeKind: String,
        estimatedUplinkBps: Long,
    ) {
        runOnUiThread {
            if (pendingVideoStreamRequest?.requestId == requestId) {
                pendingVideoPreflightRouteKind = routeKind
                pendingVideoPreflightBps = estimatedUplinkBps
                pendingVideoPreflightFailure = null
                val choices = videoQualityChoices(
                    pendingVideoStreamRequest!!,
                    estimatedUplinkBps,
                )
                CaltopoClient.CTDebug(
                    "ManagedVideoApproval",
                    "Approval ready request=$requestId route=$routeKind " +
                        "usableBps=$estimatedUplinkBps choices=${choices.size} " +
                        "selected=${choices.firstOrNull {
                            it.capacity != LinkCapacity.INSUFFICIENT
                        }?.preset.orEmpty()}",
                )
            }
        }
    }

    override fun onVideoPreflightFailure(requestId: String, reason: String) {
        runOnUiThread {
            if (pendingVideoStreamRequest?.requestId == requestId) {
                pendingVideoPreflightFailure = reason
            }
        }
    }

    override fun onVideoStreamRequestCancelled(requestId: String) {
        runOnUiThread {
            if (pendingRecordingDownloadRequest?.requestId == requestId) {
                pendingRecordingDownloadRequest = null
                pendingRecordingRequestExpiryJob?.cancel()
            }
            if (pendingVideoStreamRequest?.requestId == requestId) {
                pendingVideoRequestExpiryJob?.cancel()
                pendingVideoRequestExpiryJob = null
                org.ncssar.rid2caltopo.ui.AlertBellCenter.setVideoRequestPending(false)
                            pendingVideoStreamRequest = null
                pendingVideoPreflightRouteKind = null
                pendingVideoPreflightBps = null
                pendingVideoPreflightFailure = null
            }
            approvedVideoSelections.remove(requestId)
            remoteControlledVideoRequests.remove(requestId)
            releaseManagedVideoLiveSource(requestId)
            if (activeRemoteVideoRequest?.requestId == requestId) {
                val retiredPeer = managedVideoMediaPeer
                managedVideoMediaPeer = null
                java.util.concurrent.CompletableFuture.runAsync { retiredPeer?.close() }
                stopManagedVideoRecordingDecoder()
                setVolumeControlStream(AudioManager.STREAM_ALARM)
                activeRemoteVideoRequest = null
                activeRemoteVideoSelection = null
                activeRemoteVideoOfferSdp = null
                activeRemoteVideoMicrophoneEnabled = false
                activeRemoteVideoMicrophoneError = null
                activeRemoteVideoMetrics = null
            }
        }
    }

    override fun onVideoMediaOffer(offer: VideoMediaOffer) {
        runOnUiThread {
            val mediaConsent = org.ncssar.rid2caltopo.data.RemoteVideoControlPrefs.refresh(applicationContext)
            val consentGrant = mediaConsent.find("video|" + offer.requestId, offer.streamSessionId)
            if (consentGrant?.isAllowed != true) {
                onVideoStreamRequestCancelled(offer.requestId)
                R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
                    .sendVideoStreamTerminated(offer.requestId, "consent_required")
                return@runOnUiThread
            }
            val remoteRequest = remoteControlledVideoRequests[offer.requestId]
            val remoteSelection = remoteRequest?.takeIf {
                it.streamSessionId == offer.streamSessionId &&
                    offer.selectedWidth > 0 && offer.selectedHeight > 0 &&
                    offer.selectedFps > 0.0 && offer.selectedBitrateBps > 0L
            }?.let { request ->
                ApprovedVideoSelection(
                    request,
                    VideoQualityChoice(
                        preset = "Requester selected",
                        label = "Requester selected",
                        width = offer.selectedWidth,
                        height = offer.selectedHeight,
                        fps = offer.selectedFps,
                        bitrateBps = offer.selectedBitrateBps,
                        capacity = LinkCapacity.ENOUGH,
                    ),
                )
            }
            val activeSelection = activeRemoteVideoSelection
                ?.takeIf { it.request.requestId == offer.requestId }
            if (activeSelection != null && activeRemoteVideoOfferSdp == offer.sdp) {
                CaltopoClient.CTDebug(
                    "ManagedVideoMedia",
                    "Ignoring replayed media offer for active request=${offer.requestId}",
                )
                return@runOnUiThread
            }
            // Keep the pilot's approval until an answer is actually ready.
            // The tracker can replay the same pending offer through its direct,
            // notification, and reconnect paths; consuming approval on receipt
            // lets a later replay incorrectly terminate a legitimate attempt.
            val approved = approvedVideoSelections[offer.requestId]
                ?: activeSelection
                ?: remoteSelection
            if (approved == null) {
                CaltopoClient.CTWarn(
                    "ManagedVideoMedia",
                    "Ignoring media offer without pilot approval request=${offer.requestId}",
                )
                return@runOnUiThread
            }
            if (activeSelection != null) {
                CaltopoClient.CTDebug(
                    "ManagedVideoMedia",
                    "Replacing media peer after browser reconnect request=${offer.requestId}",
                )
            }
            val recording = ManagedVideoSessionRecordingCatalog.findCached(
                approved.request.streamSessionId,
            )
            val liveSourceDesignator = if (recording == null) {
                ManagedVideoStreamPresence.localLiveDesignator(
                    approved.request.streamSessionId,
                )
            } else {
                null
            }
            stopManagedVideoRecordingDecoder()
            // Finite recordings must not advance while SDP/ICE/DTLS negotiates.
            // Attach their decoder from onReady after the media transport connects.
            val sessionId = if (recording != null) 0L else
                liveSourceDesignator?.let(streamsViewModel::managedVideoRenderSessionId)
            if (sessionId == null) {
                approvedVideoSelections.remove(offer.requestId)
                releaseManagedVideoLiveSource(offer.requestId)
                activeRemoteVideoFailure = "Remote video could not start: drone source unavailable."
                R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
                    .sendVideoStreamTerminated(offer.requestId, "Drone source unavailable")
                return@runOnUiThread
            }
            managedVideoMediaPeer?.close()
            activeRemoteVideoMetrics = null
            activeRemoteVideoFailure = null
            activeRemoteVideoMicrophoneEnabled = false
            activeRemoteVideoMicrophoneError = null
            activeRemoteVideoRequest = approved.request
            if (recording == null) {
                requireManagedVideoLiveSource(approved.request.requestId, liveSourceDesignator!!)
            } else {
                releaseManagedVideoLiveSource(approved.request.requestId)
            }
            remoteControlledVideoRequests.remove(offer.requestId)
            activeRemoteVideoSelection = approved
            activeRemoteVideoOfferSdp = offer.sdp
            setVolumeControlStream(AudioManager.STREAM_VOICE_CALL)
            SpokenWarningCenter.requestSpokenPhrase(
                kind = SpokenWarningKind.VideoStreamRequest,
                sourceKey = "sharing-${offer.requestId}",
                phrase = "Now sharing video stream with ${approved.request.requesterEmail}",
            )
            lateinit var peer: ManagedVideoMediaPeer
            peer = ManagedVideoMediaPeer(object : ManagedVideoMediaPeer.Sink {
                override fun onReady(requestId: String) {
                    runOnUiThread {
                        if (managedVideoMediaPeer !== peer ||
                            activeRemoteVideoRequest?.requestId != requestId || recording == null
                        ) return@runOnUiThread
                        val decoder = streamsViewModel.startManagedVideoRecordingSession(
                            recording.droneDesignator,
                            Uri.fromFile(recording.file).toString(),
                        )
                        managedVideoRecordingDecoderSessionId = decoder
                        if (decoder == null || !peer.rebindVideoSource(decoder)) {
                            onFailure(requestId, "Unable to start the selected recording.")
                            peer.close()
                            return@runOnUiThread
                        }
                        CaltopoClient.CTDebug("ManagedVideoMedia",
                            "Recording playback started after media handshake request=$requestId file=${recording.file.name}")
                    }
                }

                override fun sendAnswer(requestId: String, sdp: String) {
                    if (managedVideoMediaPeer !== peer) return
                    approvedVideoSelections.remove(requestId)
                    R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
                        .sendVideoMediaAnswer(requestId, sdp)
                }

                override fun onMetrics(metrics: ManagedVideoMediaPeer.Metrics) {
                    runOnUiThread {
                        if (
                            managedVideoMediaPeer === peer &&
                            activeRemoteVideoRequest?.requestId == metrics.requestId
                        ) {
                            activeRemoteVideoMetrics = metrics
                        }
                    }
                }

                override fun onFailure(requestId: String, reason: String) {
                    runOnUiThread {
                        if (
                            managedVideoMediaPeer === peer &&
                            activeRemoteVideoRequest?.requestId == requestId
                        ) {
                            val localSourceDesignator =
                                managedVideoLiveSourcesByRequestId[requestId]
                            val sourceEndedNormally =
                                recording == null &&
                                managedVideoRecordingDecoderSessionId == null &&
                                StreamRegistry.streams.value[localSourceDesignator]?.state !=
                                org.ncssar.rid2caltopo.video.StreamState.LIVE
                            val terminationReason = if (sourceEndedNormally) {
                                "source_ended"
                            } else {
                                reason
                            }
                            approvedVideoSelections.remove(requestId)
                            managedVideoMediaPeer = null
                            stopManagedVideoRecordingDecoder()
                            releaseManagedVideoLiveSource(requestId)
                            activeRemoteVideoRequest = null
                            activeRemoteVideoSelection = null
                            activeRemoteVideoOfferSdp = null
                            activeRemoteVideoMicrophoneEnabled = false
                            activeRemoteVideoMicrophoneError = null
                            activeRemoteVideoMetrics = null
                            activeRemoteVideoFailure = if (sourceEndedNormally) {
                                null
                            } else {
                                "Remote video stopped: $reason"
                            }
                            setVolumeControlStream(AudioManager.STREAM_ALARM)
                            R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
                                .sendVideoStreamTerminated(requestId, terminationReason)
                        }
                    }
                }

                override fun onMicrophoneState(requestId: String, enabled: Boolean, error: String?) {
                    runOnUiThread {
                        if (
                            managedVideoMediaPeer === peer &&
                            activeRemoteVideoRequest?.requestId == requestId
                        ) {
                            activeRemoteVideoMicrophoneEnabled = enabled
                            activeRemoteVideoMicrophoneError = error
                        }
                    }
                }
            })
            consentGrant.onRevocation {
                java.util.concurrent.CompletableFuture.runAsync { peer.close() }
            }
            managedVideoMediaPeer = peer
            // WebRTC factory/network-monitor creation can wait for Android
            // connectivity callbacks. Starting it on the UI thread can stall
            // before SDP callbacks are dispatched, leaving the browser without
            // an answer while the rest of the app appears responsive.
            lifecycleScope.launch(Dispatchers.IO) {
                val started = peer.start(
                        applicationContext,
                        offer,
                        sessionId,
                        approved.quality.width,
                        approved.quality.height,
                        approved.quality.fps,
                        approved.quality.bitrateBps,
                        recording != null,
                        {
                            org.ncssar.rid2caltopo.data.RemoteVideoControlPrefs.refresh(applicationContext)
                            consentGrant.isAllowed
                        },
                    )
                if (!started) {
                    withContext(Dispatchers.Main) {
                        if (managedVideoMediaPeer === peer) {
                            managedVideoMediaPeer = null
                            stopManagedVideoRecordingDecoder()
                            releaseManagedVideoLiveSource(offer.requestId)
                            activeRemoteVideoRequest = null
                            activeRemoteVideoSelection = null
                            activeRemoteVideoOfferSdp = null
                        }
                    }
                }
            }
        }
    }

    private fun stopManagedVideoRecordingDecoder() {
        managedVideoRecordingDecoderSessionId?.let(FfmpegBridge::stop)
        managedVideoRecordingDecoderSessionId = null
    }

    private fun requireManagedVideoLiveSource(requestId: String, designator: String) {
        val previous = managedVideoLiveSourcesByRequestId.put(requestId, designator)
        if (previous == designator) return
        if (previous != null && previous !in managedVideoLiveSourcesByRequestId.values) {
            streamsViewModel.setManagedVideoSourceRequired(previous, false)
        }
        streamsViewModel.setManagedVideoSourceRequired(designator, true)
    }

    private fun releaseManagedVideoLiveSource(requestId: String) {
        managedVideoLiveSourcesByRequestId.remove(requestId)?.let { designator ->
            if (designator in managedVideoLiveSourcesByRequestId.values) return@let
            streamsViewModel.setManagedVideoSourceRequired(designator, false)
        }
    }

    private fun terminateManagedVideo(reason: String = "Pilot terminated stream") {
        val requestId = activeRemoteVideoRequest?.requestId ?: return
        managedVideoSourceRecoveryJob?.cancel()
        managedVideoSourceRecoveryJob = null
        managedVideoMediaPeer?.close()
        managedVideoMediaPeer = null
        stopManagedVideoRecordingDecoder()
        releaseManagedVideoLiveSource(requestId)
        activeRemoteVideoRequest = null
        activeRemoteVideoSelection = null
        activeRemoteVideoOfferSdp = null
        activeRemoteVideoMetrics = null
        activeRemoteVideoFailure = null
        activeRemoteVideoMicrophoneEnabled = false
        activeRemoteVideoMicrophoneError = null
        setVolumeControlStream(AudioManager.STREAM_ALARM)
        R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
            .sendVideoStreamTerminated(requestId, reason)
    }

    private fun currentRemoteVideoRequesterEmail(): String? =
        activeRemoteVideoRequest?.requesterEmail
            ?: approvedVideoSelections.values.firstOrNull()?.request?.requesterEmail

    private fun redirectActiveManagedVideo(replacementRequesterEmail: String) {
        val reason = "Stream redirected to $replacementRequesterEmail"
        val activeRequestId = activeRemoteVideoRequest?.requestId
        if (activeRequestId != null) {
            terminateManagedVideo(reason)
        }
        val coordinator = R2cRuntimeRegistry.getDefaultRuntime().peerCoordinator
        val awaitingMedia = approvedVideoSelections.keys
            .filter { it != activeRequestId }
            .toList()
        awaitingMedia.forEach { requestId ->
            approvedVideoSelections.remove(requestId)
            coordinator.sendVideoStreamTerminated(requestId, reason)
        }
    }

    private suspend fun refreshManagedVideoThumbnails(
        advertisements: List<ManagedVideoStreamAdvertisement>,
        forceDesignators: Set<String> = emptySet(),
    ) {
        if (org.ncssar.rid2caltopo.video.OperationalModalQuiet.isQuiet || streamsViewModel.pendingClue != null) {
            return
        }
        val activeRemoteSessionId = activeRemoteVideoRequest?.streamSessionId
        val candidates = ManagedVideoStreamPresence.thumbnailCaptureCandidates(
            advertisements = advertisements,
            forceDesignators = forceDesignators,
            hasThumbnail = { ManagedVideoThumbnailStore.get(it) != null },
        ).filterNot { it.sessionId == activeRemoteSessionId }
        for (advertisement in candidates) {
            val recording = if (advertisement.mediaKind == "recording") {
                ManagedVideoSessionRecordingCatalog.findCached(
                    advertisement.sessionId,
                )
            } else {
                null
            }
            val ownedDecoder = recording?.let {
                streamsViewModel.startManagedVideoRecordingSession(
                    it.droneDesignator,
                    Uri.fromFile(it.file).toString(),
                )
            }
            val decoderSessionId = ownedDecoder
                ?: ManagedVideoStreamPresence.localLiveDesignator(advertisement.sessionId)
                    ?.let(streamsViewModel::managedVideoRenderSessionId)
                ?: continue
            try {
                ManagedVideoThumbnailStore.capture(
                    advertisement.sessionId,
                    decoderSessionId,
                )
            } finally {
                if (ownedDecoder != null) {
                    FfmpegBridge.stop(ownedDecoder)
                }
            }
        }
    }

    private fun maintainManagedVideoSource(
        streams: Map<String, org.ncssar.rid2caltopo.video.StreamInfo>,
    ) {
        val request = activeRemoteVideoRequest
        val peer = managedVideoMediaPeer
        if (request == null || peer == null) {
            managedVideoSourceRecoveryJob?.cancel()
            managedVideoSourceRecoveryJob = null
            return
        }
        if (managedVideoRecordingDecoderSessionId != null) {
            managedVideoSourceRecoveryJob?.cancel()
            managedVideoSourceRecoveryJob = null
            return
        }
        val localSourceDesignator = managedVideoLiveSourcesByRequestId[request.requestId]
            ?: ManagedVideoStreamPresence.localLiveDesignator(request.streamSessionId)
            ?: return
        val stream = streams[localSourceDesignator]
        if (stream?.state == org.ncssar.rid2caltopo.video.StreamState.LIVE) {
            managedVideoSourceRecoveryJob?.cancel()
            managedVideoSourceRecoveryJob = null
            streamsViewModel.managedVideoRenderSessionId(localSourceDesignator)?.let { sessionId ->
                peer.rebindVideoSource(sessionId)
            }
            return
        }
        if (managedVideoSourceRecoveryJob != null) return
        val requestId = request.requestId
        CaltopoClient.CTWarn(
            "ManagedVideoMedia",
            "Drone source interrupted; preserving WebRTC during decoder recovery request=$requestId",
        )
        managedVideoSourceRecoveryJob = lifecycleScope.launch {
            delay(MANAGED_VIDEO_SOURCE_RECOVERY_GRACE_MS)
            managedVideoSourceRecoveryJob = null
            if (
                activeRemoteVideoRequest?.requestId == requestId &&
                StreamRegistry.streams.value[localSourceDesignator]?.state !=
                org.ncssar.rid2caltopo.video.StreamState.LIVE
            ) {
                terminateManagedVideo("Drone video source did not recover")
            }
        }
    }

    private fun toggleManagedVideoMicrophone() {
        val peer = managedVideoMediaPeer ?: return
        activeRemoteVideoMicrophoneError = null
        if (activeRemoteVideoMicrophoneEnabled) {
            peer.setMicrophoneEnabled(false)
            return
        }
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            peer.setMicrophoneEnabled(true)
        } else if (!pendingManagedVideoMicrophoneEnable) {
            pendingManagedVideoMicrophoneEnable = true
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQUEST_MANAGED_VIDEO_MICROPHONE,
            )
        }
    }

    companion object {
        private const val MANAGED_VIDEO_SOURCE_RECOVERY_GRACE_MS = 30_000L
        const val TAG: String = "R2CActivity"
        private const val REQUEST_MANAGED_VIDEO_MICROPHONE = 7310
        private var AppActivity: R2CActivity? = null
        @JvmStatic
        fun getR2CActivity(): R2CActivity? {
            return AppActivity
        }

        private var RestartingFlag = false
        private var InitializedCalled = false
        @JvmField
        var MyDeviceName:String = "<unknown>"
        var legacyBluetoothSupported: Boolean = false
        var codedPhySupported: Boolean = false
        var extendedAdvertisingSupported: Boolean = false
        var nanSupported: Boolean = false
        var wifiSupported: Boolean = false

        @JvmStatic
        fun Shutdown() {
            // Route through QuitApplication() so that AppExitRequested is set before
            // finishAffinity() fires, services are stopped explicitly, and the log file
            // is flushed.  The old direct finishAffinity() call left AppExitRequested=false,
            // which caused onDestroy() to skip cleanup and left services running with no
            // way to restart them on the next launch.
            CaltopoClient.QuitApplication()
        }

        @JvmStatic
        fun getMyAppVersion(): String {
            return "${BuildConfig.BUILD_VERSION}(${BuildConfig.VERSION_CODE})"
        }
    }
}
