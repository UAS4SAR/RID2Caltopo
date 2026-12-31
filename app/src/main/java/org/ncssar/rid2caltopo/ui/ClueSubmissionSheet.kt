package org.ncssar.rid2caltopo.ui

import org.ncssar.rid2caltopo.data.Units
import org.ncssar.rid2caltopo.data.DisplayUnits

import PendingClue
import clueProjectionIssue
import formatClueHeading
import projectionIssue
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import CLUE_GIMBAL_PITCH_MAX_DEG
import CLUE_GIMBAL_PITCH_MIN_DEG
import clampClueGimbalPitchDeg
import androidx.compose.material3.SheetValue
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.window.DialogProperties
import org.ncssar.rid2caltopo.data.IgnoredFlightClue
import org.ncssar.rid2caltopo.data.ClueBindingQuality
import org.ncssar.rid2caltopo.data.ClueBindingText
import org.ncssar.rid2caltopo.video.CoordinateDisplayFormat
import org.ncssar.rid2caltopo.video.CoordinateFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClueSubmissionSheet(
    pendingClue: PendingClue,
    coordinateDisplayFormat: CoordinateDisplayFormat,
    onTitleChanged: (String) -> Unit,
    onDescriptionChanged: (String) -> Unit,
    onCameraHeadingChanged: (Double) -> Unit,
    onGimbalAngleChanged: (Double) -> Unit,
    onCancel: () -> Unit,
    onSubmitLocalMarkerOnly: () -> Unit,
    onSubmit: () -> Unit,
    onIgnoredFlightAnswer: (Boolean) -> Unit = {},
    saving: Boolean = false,
) {
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { newValue ->
            // Prevent swipe-down dismissal
            newValue != SheetValue.Hidden
        }
    )
    DisposableEffect(Unit) {
        org.ncssar.rid2caltopo.video.OperationalModalQuiet.setClueFormOpen(true)
        onDispose { org.ncssar.rid2caltopo.video.OperationalModalQuiet.setClueFormOpen(false) }
    }


    ModalBottomSheet(
        modifier = Modifier.observeUserInput(),
        onDismissRequest = { if (!saving) onCancel() },
        sheetState = sheetState,
        dragHandle = null
    ) {
        ObserveSheetInput()
        ClueSheetContent(
            clue = pendingClue,
            coordinateDisplayFormat = coordinateDisplayFormat,
            onTitleChange = onTitleChanged,
            onDescriptionChange = onDescriptionChanged,
            onCameraHeadingChange = onCameraHeadingChanged,
            onGimbalAngleChange = onGimbalAngleChanged,
            onSubmitLocalMarkerOnly = onSubmitLocalMarkerOnly,
            onSubmit = onSubmit,
            onCancel = onCancel,
            saving = saving,
        )
        if (pendingClue.ignoredFlightPrompt) {
            // Over the clue form; Yes opens the Drone Confirmation Panel, No returns to the form.
            AlertDialog(
                onDismissRequest = {},
                properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
                title = { Text(IgnoredFlightClue.TITLE) },
                text = { Text(IgnoredFlightClue.MESSAGE) },
                confirmButton = { TextButton(onClick = { onIgnoredFlightAnswer(true) }) { Text(IgnoredFlightClue.YES) } },
                dismissButton = { TextButton(onClick = { onIgnoredFlightAnswer(false) }) { Text(IgnoredFlightClue.NO) } },
                modifier = Modifier.testTag("ignored-flight-prompt"),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClueSheetContent (
    clue : PendingClue,
    coordinateDisplayFormat: CoordinateDisplayFormat,
    onTitleChange: (String) -> Unit,
    onDescriptionChange: (String) -> Unit,
    onCameraHeadingChange: (Double) -> Unit,
    onGimbalAngleChange: (Double) -> Unit,
    onSubmitLocalMarkerOnly: () -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
    saving: Boolean = false,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val descriptionFocusRequester = remember { FocusRequester() }
    val titleFocusRequester = remember { FocusRequester() }
    val gimbalFocusRequester = remember { FocusRequester() }
    val configuration = LocalConfiguration.current
    val maxSheetHeight = configuration.screenHeightDp.dp * 0.7f
    // Capture-time SEI presence; do not flip UI mode after a manual pitch commit.
    val gimbalFromSei = remember(clue.designator) { clue.gimbalAngleConfirmed }
    var descriptionFieldValue by remember(clue.designator) {
        mutableStateOf(
            TextFieldValue(
                text = clue.description,
                selection = TextRange(clue.description.length)
            )
        )
    }
    var submissionFeedback by remember(clue.designator) { mutableStateOf<String?>(null) }
    var gimbalPitchFieldValue by remember(clue.designator) {
        val text = formatClueGimbalPitchText(clue.gimbalAngleDeg)
        mutableStateOf(TextFieldValue(text = text, selection = TextRange(text.length)))
    }
    var gimbalFieldSeenFocus by remember(clue.designator) { mutableStateOf(false) }
    var headingDraft by remember(clue.designator) {
        mutableFloatStateOf((clue.headingDeg ?: 0.0).toFloat())
    }
    var headingDragging by remember(clue.designator) { mutableStateOf(false) }

    fun setGimbalPitchText(text: String, cursorAtEnd: Boolean = true) {
        gimbalPitchFieldValue = TextFieldValue(
            text = text,
            selection = if (cursorAtEnd) TextRange(text.length) else TextRange(0),
        )
    }

    fun commitGimbalPitch(advanceToTitle: Boolean, force: Boolean): Boolean {
        if (saving || gimbalFromSei) return true
        val parsed = gimbalPitchFieldValue.text.trim().toDoubleOrNull()
        if (parsed == null || !parsed.isFinite()) {
            setGimbalPitchText(formatClueGimbalPitchText(clue.gimbalAngleDeg))
            return false
        }
        val clamped = clampClueGimbalPitchDeg(parsed)
        setGimbalPitchText(formatClueGimbalPitchText(clamped))
        if (force || clamped != clue.gimbalAngleDeg || !clue.gimbalAngleConfirmed) {
            onGimbalAngleChange(clamped)
        }
        if (advanceToTitle) {
            titleFocusRequester.requestFocus()
        }
        return true
    }

    fun submitWhenValid(action: () -> Unit) {
        if (saving) return
        var pitchForIssue = clue.gimbalAngleDeg
        if (!gimbalFromSei) {
            val parsed = gimbalPitchFieldValue.text.trim().toDoubleOrNull()
            if (parsed == null || !parsed.isFinite()) {
                submissionFeedback =
                    "Enter a gimbal pitch between ${CLUE_GIMBAL_PITCH_MIN_DEG.toInt()}° and ${CLUE_GIMBAL_PITCH_MAX_DEG.toInt()}°."
                gimbalFocusRequester.requestFocus()
                keyboardController?.show()
                return
            }
            pitchForIssue = clampClueGimbalPitchDeg(parsed)
            setGimbalPitchText(formatClueGimbalPitchText(pitchForIssue))
            onGimbalAngleChange(pitchForIssue)
        }
        if (clue.title.isBlank()) {
            submissionFeedback = "Title required."
            titleFocusRequester.requestFocus()
            keyboardController?.show()
            return
        }
        clueProjectionIssue(clue.projectionHeightMeters, clue.headingDeg, pitchForIssue)?.let { issue ->
            submissionFeedback = issue
            return
        }
        submissionFeedback = null
        focusManager.clearFocus()
        keyboardController?.hide()
        action()
    }

    LaunchedEffect(Unit) {
        if (gimbalFromSei) {
            titleFocusRequester.requestFocus()
        } else {
            gimbalFocusRequester.requestFocus()
        }
    }

    LaunchedEffect(clue.headingDeg) {
        if (!headingDragging) {
            headingDraft = (clue.headingDeg ?: 0.0).toFloat()
        }
    }

    LaunchedEffect(clue.gimbalAngleDeg) {
        if (gimbalFromSei || !gimbalFieldSeenFocus) {
            setGimbalPitchText(formatClueGimbalPitchText(clue.gimbalAngleDeg))
        }
    }

    LaunchedEffect(clue.description) {
        if (clue.description != descriptionFieldValue.text) {
            descriptionFieldValue = TextFieldValue(
                text = clue.description,
                selection = TextRange(clue.description.length)
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = maxSheetHeight)
            .imePadding()
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { focusManager.clearFocus() }
                )
            }
    ) {
        val configuration = LocalConfiguration.current
        val maxHeight = configuration.screenHeightDp.dp * 0.7f
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .padding(4.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {

            Text(
                text = "Submit Clue",
                style = MaterialTheme.typography.titleLarge
            )

            // Image preview
            BoxWithConstraints{
                val maxPreviewWidth = maxWidth * 0.5f

                clue.preview?.let { bitmap ->
                    val config by org.ncssar.rid2caltopo.video.CrosshairPreferences.configuration.collectAsState()
                    // Stamp once per preview bitmap/config. Re-stamping on every DEM/binding
                    // lat/lng change copied full bitmaps on the composition thread (main hitches).
                    val marked = remember(bitmap, clue.showCrosshairCoordinates, coordinateDisplayFormat, config) {
                        org.ncssar.rid2caltopo.video.stampClueCrosshair(bitmap,
                            if (clue.showCrosshairCoordinates) org.ncssar.rid2caltopo.video.CoordinateFormatter.format(clue.lat, clue.lng, coordinateDisplayFormat) else null)
                    }
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Image(
                            bitmap = marked.asImageBitmap(),
                            contentDescription = "Clue preview",
                            modifier = Modifier
                                .widthIn(max = maxPreviewWidth)
                                .aspectRatio(bitmap.width.toFloat() / bitmap.height)
                                .clip(MaterialTheme.shapes.medium)
                        )
                    }
                }
            }

            // Telemetry (read-only)
            Text(
                text = String.format(
                    Locale.US,
                    "Clue location (%s): %s, alt %s",
                    coordinateDisplayFormat.label,
                    CoordinateFormatter.format(clue.lat, clue.lng, coordinateDisplayFormat)
                        .removePrefix("loc:"),
                    Units.current.length(clue.alt)
                ),
                style = MaterialTheme.typography.bodySmall
            )

            clue.projectionIssue?.let { issue ->
                Text(
                    text = issue,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (clue.projectionHeightMeters != null) {
                Text(
                    text = String.format(
                        Locale.US,
                        "Projection height %s (%s)",
                        Units.current.length(clue.projectionHeightMeters),
                        clue.projectionHeightSourceLabel ?: "unspecified",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Text(
                text = String.format(
                    Locale.US,
                    "Drone location (%s): %s, alt %s (%s)",
                    coordinateDisplayFormat.label,
                    CoordinateFormatter.format(clue.droneLat, clue.droneLng, coordinateDisplayFormat)
                        .removePrefix("loc:"),
                    Units.current.length(clue.droneAlt),
                    clue.aircraftPositionSourceLabel,
                ),
                style = MaterialTheme.typography.bodySmall
            )

            // Bound waypoint: signed offset (waypoint minus capture, drone clock) and quality.
            clue.binding?.let { binding ->
                Text(
                    text = "Waypoint offset: " + ClueBindingText.formSummary(binding),
                    color = when (binding.quality) {
                        ClueBindingQuality.EXACT -> Color.Unspecified
                        ClueBindingQuality.APPROXIMATE -> Color(0xFFB26A00)
                        ClueBindingQuality.APPROXIMATE_WARNING, ClueBindingQuality.UNBOUND -> MaterialTheme.colorScheme.error
                    },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.testTag("clue-binding-offset"),
                )
            }

            Text(
                text = buildString {
                    append(
                        formatClueHeading(clue.headingDeg)?.let {
                            "Heading $it°"
                        } ?: "Heading unavailable"
                    )
                    clue.headingSourceLabel?.let {
                        append(" (")
                        append(it)
                        append(")")
                    }
                    append("  |  ")
                    append(
                        clue.aglMeters?.let {
                            "AGL ${Units.current.length(it)}"
                        } ?: "AGL unavailable"
                    )
                    clue.aglSourceLabel?.let {
                        append(" (")
                        append(it)
                        append(")")
                    }
                },
                style = MaterialTheme.typography.bodySmall
            )

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = formatClueHeading(headingDraft.toDouble())?.let { "Camera heading: $it°" }
                        ?: "Camera heading unavailable",
                    style = MaterialTheme.typography.bodyLarge
                )
                Slider(
                    enabled = !saving,
                    value = headingDraft,
                    onValueChange = {
                        headingDragging = true
                        headingDraft = it
                    },
                    onValueChangeFinished = {
                        headingDragging = false
                        onCameraHeadingChange(headingDraft.toDouble())
                    },
                    valueRange = 0f..359f,
                    steps = 358,
                    modifier = Modifier.fillMaxWidth()
                )
                if (gimbalFromSei) {
                    Text(
                        text = "Gimbal pitch: ${formatClueGimbalPitchText(clue.gimbalAngleDeg)}° (from camera)",
                        style = MaterialTheme.typography.bodyLarge
                    )
                } else {
                    OutlinedTextField(
                        enabled = !saving,
                        value = gimbalPitchFieldValue,
                        onValueChange = { gimbalPitchFieldValue = it },
                        label = { Text("Gimbal pitch (°)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(gimbalFocusRequester)
                            .onFocusChanged { focusState ->
                                if (focusState.isFocused) {
                                    gimbalFieldSeenFocus = true
                                    // Match iOS: cursor lands after pre-filled "-90".
                                    val text = gimbalPitchFieldValue.text
                                    if (gimbalPitchFieldValue.selection.start == 0 && text.isNotEmpty()) {
                                        gimbalPitchFieldValue = TextFieldValue(
                                            text = text,
                                            selection = TextRange(text.length),
                                        )
                                    }
                                } else if (gimbalFieldSeenFocus) {
                                    commitGimbalPitch(advanceToTitle = false, force = false)
                                }
                            },
                        keyboardOptions = KeyboardOptions(
                            // Ascii keeps '-' available; Number/Decimal keyboards often omit the sign.
                            keyboardType = KeyboardType.Ascii,
                            imeAction = ImeAction.Next,
                        ),
                        keyboardActions = KeyboardActions(
                            onNext = { commitGimbalPitch(advanceToTitle = true, force = true) },
                        ),
                    )
                }
                Text(
                    text = "-90° = straight down. 0° = horizon. Positive angles look upward. Allowed range ${CLUE_GIMBAL_PITCH_MIN_DEG.toInt()}° to ${CLUE_GIMBAL_PITCH_MAX_DEG.toInt()}°.",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            // Title
            OutlinedTextField(
                enabled = !saving,
                value = clue.title,
                onValueChange = {
                    if (it.isNotBlank()) submissionFeedback = null
                    onTitleChange(it)
                },
                label = { Text("Title") },
                isError = submissionFeedback != null,
                supportingText = submissionFeedback?.let { feedback ->
                    { Text(feedback) }
                },
                singleLine = true,
                modifier = Modifier
                    .focusRequester(titleFocusRequester)
                    .fillMaxWidth(),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(
                    onNext = { descriptionFocusRequester.requestFocus() },
                )
            )

            // Description
            OutlinedTextField(
                enabled = !saving,
                value = descriptionFieldValue,
                onValueChange = {
                    descriptionFieldValue = it
                    onDescriptionChange(it.text)
                },
                label = { Text("Description") },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(descriptionFocusRequester)
                    .heightIn(min = 120.dp),
                singleLine = false,
                maxLines = 5,
                keyboardOptions = KeyboardOptions(
                    imeAction = ImeAction.Default
                ),
                keyboardActions = KeyboardActions(
                    onNext = { titleFocusRequester.requestFocus() },
                )
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TextButton(
                    enabled = !saving,
                    onClick = {
                        val current = descriptionFieldValue
                        val start = current.selection.min
                        val end = current.selection.max
                        val updatedText = buildString {
                            append(current.text.substring(0, start))
                            append('\n')
                            append(current.text.substring(end))
                        }
                        val updatedValue = TextFieldValue(
                            text = updatedText,
                            selection = TextRange(start + 1)
                        )
                        descriptionFieldValue = updatedValue
                        onDescriptionChange(updatedText)
                    }
                ) {
                    Text("New line")
                }

                TextButton(
                    onClick = {
                        focusManager.clearFocus()
                        keyboardController?.hide()
                    }
                ) {
                    Text("Hide keyboard")
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (clue.ignoredFlightKept) {
                    Text(
                        text = IgnoredFlightClue.LOCAL_ONLY_NOTE,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFF9800),
                        modifier = Modifier.testTag("ignored-flight-local-only"),
                    )
                }
                if (!gimbalFromSei) {
                    Text(
                        text = "No current camera angle telemetry. Enter gimbal pitch (preset −90° straight down), then Next.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFFF9800)
                    )
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving,
                    onClick = onCancel
                ) {
                    Text("Close")
                }
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving && clue.projectionIssue == null,
                    onClick = { submitWhenValid(onSubmit) }
                ) {
                    Text(if (saving) "Saving…" else "Submit")
                }
                if (saving) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().testTag("clue-save-progress"))
                    Text("Saving clue on this device…", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !saving && clue.projectionIssue == null,
                    onClick = { submitWhenValid(onSubmitLocalMarkerOnly) }
                ) {
                    Text("Mark Local Only")
                }
                Text(
                    text = "Close discards this report. Submit sends it to the Incident Map. Mark Local Only saves it on this device without uploading it.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun ObserveSheetInput() {
    val root = androidx.compose.ui.platform.LocalView.current.rootView
    androidx.compose.runtime.DisposableEffect(root) {
        val remove = org.ncssar.rid2caltopo.app.UserInteractionTracker.observeAccessibilityRoot(root)
        onDispose { remove() }
    }
}

private fun formatClueGimbalPitchText(degrees: Double): String =
    if (degrees == degrees.toInt().toDouble()) {
        degrees.toInt().toString()
    } else {
        String.format(Locale.US, "%.1f", degrees)
    }
