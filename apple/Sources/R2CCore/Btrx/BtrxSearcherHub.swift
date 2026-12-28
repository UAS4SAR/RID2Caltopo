import Foundation

/// Process-wide searcher runtime so the map artifact poll can feed the BTRX queue without a new CalTopo request.
/// Shared mutable state is lock-protected: Swift 6 rejects unsynchronized `static var` storage.
public enum BtrxSearcherHub {
    private static let lock = NSLock()
    nonisolated(unsafe) private static weak var runtimeStorage: BtrxSearcherRuntime?
    nonisolated(unsafe) private static var applyStorage: (([String: Data], [String], Bool, Int64) -> Void)?
    nonisolated(unsafe) private static var clearStorage: (() -> Void)?
    nonisolated(unsafe) private static var setMapIdStorage: ((String) -> Void)?
    nonisolated(unsafe) private static var sendDigestStorage: (([String: Any]) -> Void)?
    nonisolated(unsafe) private static var mapIdStorage = ""
    nonisolated(unsafe) private static var zoneIdStorage = ""
    nonisolated(unsafe) private static var onlinePeerBtrxCountStorage = 0

    public static var runtime: BtrxSearcherRuntime? {
        get { lock.lock(); defer { lock.unlock() }; return runtimeStorage }
        set { lock.lock(); runtimeStorage = newValue; lock.unlock() }
    }

    public static var apply: (([String: Data], [String], Bool, Int64) -> Void)? {
        get { lock.lock(); defer { lock.unlock() }; return applyStorage }
        set { lock.lock(); applyStorage = newValue; lock.unlock() }
    }

    public static var clear: (() -> Void)? {
        get { lock.lock(); defer { lock.unlock() }; return clearStorage }
        set { lock.lock(); clearStorage = newValue; lock.unlock() }
    }

    public static var setMapId: ((String) -> Void)? {
        get { lock.lock(); defer { lock.unlock() }; return setMapIdStorage }
        set { lock.lock(); setMapIdStorage = newValue; lock.unlock() }
    }

    public static var sendDigest: (([String: Any]) -> Void)? {
        get { lock.lock(); defer { lock.unlock() }; return sendDigestStorage }
        set { lock.lock(); sendDigestStorage = newValue; lock.unlock() }
    }

    public static var mapId: String {
        get { lock.lock(); defer { lock.unlock() }; return mapIdStorage }
        set { lock.lock(); mapIdStorage = newValue; lock.unlock() }
    }

    public static var zoneId: String {
        get { lock.lock(); defer { lock.unlock() }; return zoneIdStorage }
        set { lock.lock(); zoneIdStorage = newValue; lock.unlock() }
    }

    public static var onlinePeerBtrxCount: Int {
        get { lock.lock(); defer { lock.unlock() }; return onlinePeerBtrxCountStorage }
        set { lock.lock(); onlinePeerBtrxCountStorage = newValue; lock.unlock() }
    }

    public static func noteMapId(_ id: String) {
        mapId = id
        setMapId?(id)
    }
}
