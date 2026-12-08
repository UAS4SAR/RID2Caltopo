package org.ncssar.rid2caltopo.data

/**
 * Latest recording-save step for the quit panel. Writers are the recording
 * sync thread; the panel reads [current] about once a second. Bytes stay null
 * until a copy knows them.
 */
object RecordingSaveProgress {
    enum class Step {
        STOPPING_SERVER,
        CHECKING_STORAGE,
        PREPARING,
        COPYING,
        SAVING_TRACKER,
    }

    data class Snapshot(val step: Step, val bytesDone: Long?, val bytesTotal: Long?)

    @Volatile
    var current: Snapshot? = null
        private set

    @JvmStatic
    @JvmOverloads
    fun update(step: Step, bytesDone: Long? = null, bytesTotal: Long? = null) {
        current = Snapshot(step, bytesDone, bytesTotal)
    }
}
