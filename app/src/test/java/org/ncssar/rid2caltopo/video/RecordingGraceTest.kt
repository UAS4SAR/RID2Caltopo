package org.ncssar.rid2caltopo.video

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Recorder preparation must not consume the 10 s start grace, and a recording
 * marker must clear that stream's "not recorded" prompt.
 */
class RecordingGraceTest {
    private var now = 1_000L
    private val ready = RecordingInputs(
        serverRunning = true,
        captureEnabled = true,
        storageBlocked = false,
        recorderReady = true,
        archiveWritable = true,
    )

    @Before fun setUp() {
        RecordingStatus.resetForTests()
        RecordingStatus.clock = { now }
    }

    @After fun tearDown() { RecordingStatus.resetForTests() }

    @Test fun graceRestartsWhenPreparationFinishes() {
        val waitStart = 1_000L
        val preparedAt = 25_000L
        val at = preparedAt + 1_000L
        assertEquals(1_000L, RecordingMarkerPolicy.waitingForMs(at, waitStart, preparedAt))
        assertEquals(25_000L, RecordingMarkerPolicy.waitingForMs(at, waitStart, null))
    }

    @Test fun noRecorderNotStartedWithin10sOfPrepare() {
        val preparedAt = 40_000L
        val waiting = RecordingMarkerPolicy.waitingForMs(preparedAt + RecordingMarkerPolicy.START_GRACE_MS - 1, 0L, preparedAt)
        val marker = RecordingMarkerPolicy.marker(live = true, localPlayback = false, recorderActive = false, ready, waiting)
        assertEquals(RecordingMarkerState.STARTING, marker.state)
    }

    @Test fun recorderNotStartedAfter10sWithoutRecording() {
        val preparedAt = 40_000L
        val waiting = RecordingMarkerPolicy.waitingForMs(preparedAt + RecordingMarkerPolicy.START_GRACE_MS, 0L, preparedAt)
        val marker = RecordingMarkerPolicy.marker(live = true, localPlayback = false, recorderActive = false, ready, waiting)
        assertEquals(RecordingMarkerState.NOT_RECORDING, marker.state)
        assertEquals(NotRecordingReason.RECORDER_NOT_STARTED, marker.reason)
    }

    @Test fun preparationFinishRestartsTheWaitingStreamsGrace() {
        now = 5_000L
        RecordingStatus.updateInputs {
            RecordingInputs(serverRunning = true, captureEnabled = true, recorderReady = false, recorderPreparing = true)
        }
        RecordingStatus.onStreamStarted("alpha")
        now = 40_000L
        assertEquals(
            NotRecordingReason.RECORDER_STARTING,
            RecordingStatus.state.value.marker("alpha", live = true, localPlayback = false, nowMs = now).reason,
        )
        RecordingStatus.updateInputs { it.copy(recorderPreparing = false, recorderReady = true) }
        assertEquals(
            RecordingMarkerState.STARTING,
            RecordingStatus.state.value.marker("alpha", live = true, localPlayback = false, nowMs = now).state,
        )
        now = 40_000L + RecordingMarkerPolicy.START_GRACE_MS - 1
        assertEquals(
            RecordingMarkerState.STARTING,
            RecordingStatus.state.value.marker("alpha", live = true, localPlayback = false, nowMs = now).state,
        )
        now = 40_000L + RecordingMarkerPolicy.START_GRACE_MS
        assertEquals(
            NotRecordingReason.RECORDER_NOT_STARTED,
            RecordingStatus.state.value.marker("alpha", live = true, localPlayback = false, nowMs = now).reason,
        )
    }

    @Test fun recordingMarkerClearsThatStreamsPromptOnly() {
        val alpha = RecordingPrompt("a#1", "Alpha", NotRecordingReason.RECORDER_NOT_STARTED)
        val bravo = RecordingPrompt("b#1", "Bravo", NotRecordingReason.RECORDER_NOT_STARTED)
        val streams = listOf(
            RecordingConnectWarningPolicy.Stream("a#1", "Alpha", RecordingMarker(RecordingMarkerState.RECORDING)),
            RecordingConnectWarningPolicy.Stream(
                "b#1",
                "Bravo",
                RecordingMarker(RecordingMarkerState.NOT_RECORDING, NotRecordingReason.RECORDER_NOT_STARTED),
            ),
        )
        assertEquals(listOf(bravo), RecordingConnectWarning.retainedPrompts(listOf(alpha, bravo), streams))
    }
}
