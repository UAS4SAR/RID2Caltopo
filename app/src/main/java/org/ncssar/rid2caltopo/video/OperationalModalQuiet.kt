package org.ncssar.rid2caltopo.video

/**
 * True while Submit Clue, or any other modal text entry, is on screen.
 * Thumbnail refresh pauses and map overlay updates slow down.
 */
object OperationalModalQuiet {
    @Volatile private var clueFormOpen = false
    @Volatile private var keyboardVisible = false

    val isQuiet: Boolean
        get() = clueFormOpen || keyboardVisible

    fun setClueFormOpen(open: Boolean) {
        clueFormOpen = open
    }

    fun setKeyboardVisible(visible: Boolean) {
        keyboardVisible = visible
    }

    const val QUIET_OVERLAY_INTERVAL_MS = 1_000L
    const val NORMAL_OVERLAY_INTERVAL_MS = 250L
}
