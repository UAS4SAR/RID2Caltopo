import Foundation

/// Notice when the Drone Pod does not confirm an ignore. `id` is ``BtrxDeskPodText/srcIdText``.
/// Kept until the user dismisses it, a later success for the same request clears it, or the
/// Drone Pod is forgotten. The existing filter-message text is a different line.
public enum BtrxIgnoreWarning {
    public static let KIND_NONE = 0
    public static let KIND_SRC = 1
    public static let KIND_BULK = 2
    public static let KIND_LINK = 3

    /// The button that removes the notice. A notice is dismissed, not closed.
    public static let DISMISS = "Dismiss"

    public static func unconfirmed(_ id: String) -> String {
        "The Drone Pod did not confirm ignoring \(id); it may still report it."
    }

    public static func refused(_ id: String) -> String {
        "The Drone Pod refused to ignore \(id) (not heard in the last 60 s, or its list is full)."
    }

    public static func bulk(failed: Int, total: Int) -> String {
        "The Drone Pod did not take \(failed) of \(total) ignores; they may still report."
    }

    public static func linkLost() -> String {
        "No answer from the Drone Pod: the link to the Desk Pod was lost; ignores may not be saved."
    }
}
