package org.ncssar.rid2caltopo.btrx

/**
 * Notice when the Drone Pod does not confirm an ignore. [id] is [BtrxDeskPodText.srcIdText].
 * Kept until the user dismisses it, a later success for the same request clears it, or the
 * Drone Pod is forgotten. The existing filter-message text is a different line.
 */
object BtrxIgnoreWarning {
    const val KIND_NONE = 0
    const val KIND_SRC = 1
    const val KIND_BULK = 2
    const val KIND_LINK = 3

    /** The button that removes the notice. A notice is dismissed, not closed. */
    const val DISMISS = "Dismiss"

    fun unconfirmed(id: String) = "The Drone Pod did not confirm ignoring $id; it may still report it."

    fun refused(id: String) = "The Drone Pod refused to ignore $id (not heard in the last 60 s, or its list is full)."

    fun bulk(failed: Int, total: Int) = "The Drone Pod did not take $failed of $total ignores; they may still report."

    fun linkLost() = "No answer from the Drone Pod: the link to the Desk Pod was lost; ignores may not be saved."
}
