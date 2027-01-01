import Foundation

/// True while Submit Clue, or any other modal text entry, is on screen.
/// Thumbnail refresh pauses and map annotation / BTRX overlay updates slow down.
public enum OperationalModalQuiet {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var clueFormOpen = false
    nonisolated(unsafe) private static var keyboardVisible = false

    public static var isQuiet: Bool {
        lock.lock(); defer { lock.unlock() }
        return clueFormOpen || keyboardVisible
    }

    public static func setClueFormOpen(_ open: Bool) {
        lock.lock(); clueFormOpen = open; lock.unlock()
    }

    public static func setKeyboardVisible(_ visible: Bool) {
        lock.lock(); keyboardVisible = visible; lock.unlock()
    }

    /// Overlay and ray-fade redraw interval while quiet.
    public static let quietOverlayInterval: TimeInterval = 1.0
    /// Ray-fade redraw interval while the operator is not typing.
    public static let normalOverlayInterval: TimeInterval = 0.25
}
