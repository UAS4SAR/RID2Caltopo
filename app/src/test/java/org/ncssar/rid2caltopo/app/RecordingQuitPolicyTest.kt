package org.ncssar.rid2caltopo.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.data.RecordingFinalizationActivity
import org.ncssar.rid2caltopo.data.RecordingSaveProgress

/** Field 2026-11-23: Close 11 s into a 1.1 GB copy let Android freeze the app mid-copy. */
class RecordingQuitPolicyTest {
    @Test fun closeWaitsWhileARecordingIsFinishingOrCanStillBeOpen() {
        assertTrue(RecordingQuitPolicy.mustFinishBeforeQuit(relayRunning = false, captureEnabled = false, finalizationActive = true))
        assertTrue(RecordingQuitPolicy.mustFinishBeforeQuit(relayRunning = true, captureEnabled = true, finalizationActive = false))
        assertFalse(RecordingQuitPolicy.mustFinishBeforeQuit(relayRunning = true, captureEnabled = false, finalizationActive = false))
        assertFalse(RecordingQuitPolicy.mustFinishBeforeQuit(relayRunning = false, captureEnabled = true, finalizationActive = false))
    }

    @Test fun savingDialogWording() {
        assertEquals("Saving video…", RecordingQuitPolicy.SAVING_TITLE)
        assertEquals("Close now", RecordingQuitPolicy.CLOSE_NOW)
        assertTrue(activity.contains("RecordingQuitPolicy.CLOSE_NOW"))
        assertTrue(activity.contains("savingPanelText("))
    }

    @Test fun progressShowsTheStepAndElapsedTime() {
        val preparing = RecordingQuitPolicy.savingPanelText(
            step = RecordingSaveProgress.Step.PREPARING,
            bytesDone = null,
            bytesTotal = null,
            elapsedMs = 42_000,
        )
        assertTrue(preparing.contains(RecordingQuitPolicy.SAVING_MESSAGE))
        assertTrue(preparing.contains("Preparing video"))
        assertTrue(preparing.contains("0:42"))
        assertFalse(preparing.contains("taking longer than usual"))

        val copying = RecordingQuitPolicy.savingPanelText(
            step = RecordingSaveProgress.Step.COPYING,
            bytesDone = 5L * 1024 * 1024,
            bytesTotal = 20L * 1024 * 1024,
            elapsedMs = 83_000,
        )
        assertTrue(copying.contains("Copying to archive 5 MB of 20 MB"))
        assertTrue(copying.contains("1:23"))
        assertEquals("0:00", RecordingQuitPolicy.formatElapsed(0))
        assertEquals("14:08", RecordingQuitPolicy.formatElapsed(14 * 60_000L + 8_000L))
    }

    @Test fun longerThanUsualLineAppearsOnlyAfterTheLimit() {
        val before = RecordingQuitPolicy.savingPanelText(
            step = RecordingSaveProgress.Step.CHECKING_STORAGE,
            bytesDone = null,
            bytesTotal = null,
            elapsedMs = RecordingQuitPolicy.LONGER_THAN_USUAL_AFTER_MS - 1,
        )
        val after = RecordingQuitPolicy.savingPanelText(
            step = RecordingSaveProgress.Step.CHECKING_STORAGE,
            bytesDone = null,
            bytesTotal = null,
            elapsedMs = RecordingQuitPolicy.LONGER_THAN_USUAL_AFTER_MS,
        )
        assertFalse(before.contains("taking longer than usual"))
        assertTrue(before.contains("Checking storage"))
        assertTrue(before.contains("0:59"))
        assertTrue(after.contains(RecordingQuitPolicy.LONGER_THAN_USUAL))
        assertTrue(after.contains("1:00"))
        assertTrue(after.contains("Close now"))
    }

    @Test fun finalizationActivityReportsAnyActiveLease() {
        val activity = RecordingFinalizationActivity.shared
        assertFalse(activity.isAnyActive())
        val lease = activity.begin("1sar7djmtrc4td")
        assertTrue(activity.isAnyActive())
        lease.close()
        assertFalse(activity.isAnyActive())
    }

    private val service = File("src/main/java/org/ncssar/rid2caltopo/app/MediaMTXService.java").readText()
    private val activity = File("src/main/java/org/ncssar/rid2caltopo/app/R2CActivity.kt").readText()

    @Test fun confirmedCloseFinishesRecordingsBeforeQuitting() {
        val confirm = activity.substringAfter("val confirmAppExit = {").substringBefore("val closeBeforeVideoSaved")
        val gate = confirm.indexOf("NeedsToFinishRecordingsBeforeQuit()")
        val finish = confirm.indexOf("FinishRecordingsBeforeQuit(applicationContext)")
        assertTrue(gate >= 0 && finish > gate)
        // The only Quit inside the waiting branch runs from the completion callback.
        val waiting = confirm.substring(gate, confirm.indexOf("} else {", finish))
        assertTrue(waiting.substringBefore("MediaMTXService.FinishRecordingsBeforeQuit(").contains("savingVideoBeforeQuit = true"))
        assertFalse(waiting.substringBefore("MediaMTXService.FinishRecordingsBeforeQuit(").contains("quitNow("))
    }

    @Test fun serverStopAndSyncRunWhileTheServiceIsStillInTheForeground() {
        val body = service.substringAfter("private boolean finishRecordingsForQuit(").substringBefore("static void awaitRecordingFinalization()")
        assertTrue(body.contains("MediaMTXNative.stop()"))
        assertTrue(body.contains("MediaMTXRecordingSync.syncAll(appContext, null)"))
        assertTrue(body.contains("awaitRecordingFinalization()"))
        assertFalse("foreground is kept until Quit", body.contains("stopForeground"))
        assertTrue(body.contains("finishingForQuit = true"))
    }

    @Test fun relayDoesNotRestartWhileFinishingForQuit() {
        val enqueue = service.substringAfter("private void enqueueNativeControl(").substringBefore("private void drainNativeControlRequests(")
        assertTrue(enqueue.contains("finishingForQuit"))
    }

    @Test fun everyLaunchRecoversLeftoverRecordings() {
        assertTrue(activity.contains("MediaMTXService.RecoverLeftoverRecordingsAtAppStart(applicationContext)"))
        val recover = service.substringAfter("public static void RecoverLeftoverRecordingsAtAppStart(").substringBefore("private void updateForegroundText(")
        assertTrue(recover.contains("syncSettledStagedRecordings"))
        assertTrue("Close waits for the recovery too", recover.contains("RecordingFinalizationActivity.shared.begin("))
    }
}
