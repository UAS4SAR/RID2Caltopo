import Foundation

/// Process-wide searcher runtime so the map artifact poll can feed the BTRX queue without a new CalTopo request.
public enum BtrxSearcherHub {
    public static weak var runtime: BtrxSearcherRuntime?
    public static var apply: (([String: Data], [String], Bool, Int64) -> Void)?
    public static var clear: (() -> Void)?
    public static var setMapId: ((String) -> Void)?
    public static var sendDigest: (([String: Any]) -> Void)?
    public static var mapId = ""
    public static var zoneId = ""
    public static var onlinePeerBtrxCount = 0

    public static func noteMapId(_ id: String) {
        mapId = id
        setMapId?(id)
    }
}
