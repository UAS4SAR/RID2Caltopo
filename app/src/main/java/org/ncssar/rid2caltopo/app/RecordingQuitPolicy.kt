package org.ncssar.rid2caltopo.app

import java.util.Locale
import org.ncssar.rid2caltopo.data.RecordingSaveProgress

/** Whether Quit must first finish recordings (see MediaMTXService.FinishRecordingsBeforeQuit). */
object RecordingQuitPolicy {
    const val SAVING_TITLE = "Saving video…"
    const val SAVING_MESSAGE =
        "The app closes as soon as the recorded video is saved. Closing now leaves the video to be finished the next time the app opens."
    const val CLOSE_NOW = "Close now"
    const val LONGER_THAN_USUAL_AFTER_MS = 60_000L
    const val LONGER_THAN_USUAL =
        "This is taking longer than usual. You can tap Close now; the video will be finished the next time the app opens."

    private const val BYTES_PER_MB = 1024L * 1024L

    /**
     * A running relay with Capture Streams on can hold an open segment that is only closed
     * when the server stops; a finalization lease means a segment is being remuxed or copied.
     */
    @JvmStatic
    fun mustFinishBeforeQuit(relayRunning: Boolean, captureEnabled: Boolean, finalizationActive: Boolean): Boolean =
        finalizationActive || (relayRunning && captureEnabled)

    /** Elapsed time since the saving panel appeared, as `m:ss`. */
    fun formatElapsed(elapsedMs: Long): String {
        val totalSeconds = (elapsedMs.coerceAtLeast(0L) / 1000L).toInt()
        return String.format(Locale.US, "%d:%02d", totalSeconds / 60, totalSeconds % 60)
    }

    fun stepLabel(step: RecordingSaveProgress.Step?, bytesDone: Long?, bytesTotal: Long?): String? =
        when (step) {
            null -> null
            RecordingSaveProgress.Step.STOPPING_SERVER -> "Stopping video server"
            RecordingSaveProgress.Step.CHECKING_STORAGE -> "Checking storage"
            RecordingSaveProgress.Step.PREPARING -> "Preparing video"
            RecordingSaveProgress.Step.COPYING ->
                if (bytesDone != null && bytesTotal != null) {
                    "Copying to archive ${bytesDone / BYTES_PER_MB} MB of ${bytesTotal / BYTES_PER_MB} MB"
                } else {
                    "Copying to archive"
                }
            RecordingSaveProgress.Step.SAVING_TRACKER -> "Saving tracker copy"
        }

    /**
     * Body of the saving panel: the standing message, the current step, elapsed `m:ss`,
     * and [LONGER_THAN_USUAL] only after [longerAfterMs]. Does not stop the save.
     */
    fun savingPanelText(
        step: RecordingSaveProgress.Step?,
        bytesDone: Long?,
        bytesTotal: Long?,
        elapsedMs: Long,
        longerAfterMs: Long = LONGER_THAN_USUAL_AFTER_MS,
    ): String = buildString {
        append(SAVING_MESSAGE)
        append("\n\n")
        stepLabel(step, bytesDone, bytesTotal)?.let { label ->
            append(label)
            append('\n')
        }
        append(formatElapsed(elapsedMs))
        if (elapsedMs >= longerAfterMs) {
            append("\n\n")
            append(LONGER_THAN_USUAL)
        }
    }
}
