import Foundation

/// Display-only smoothing for a drawn source marker and its label. The solver state, the
/// ellipse math and Submit Clue coordinates are never changed: callers draw at the returned
/// point and keep reading the raw estimate everywhere else.
///
/// - First fix, or a jump over ``snapM``: snap to the computed location.
/// - Within ``deadbandM`` of the drawn point: the drawn point does not move.
/// - Otherwise ease toward the computed location by ``fraction`` of the distance per new
///   snapshot, at most ``maxStepM`` per snapshot, so the marker glides instead of jumping.
/// - One step per snapshot stamp, so a redraw of the same snapshot (pan, zoom, another tile)
///   does not move it.
/// - ``retain(_:)`` drops sources that are gone, so memory stays bounded.
public final class BtrxDisplaySmoother: @unchecked Sendable {
    public struct Point: Equatable, Sendable {
        public let lat: Double
        public let lon: Double
        public init(lat: Double, lon: Double) {
            self.lat = lat
            self.lon = lon
        }
    }

    public static let deadbandM = 2.5
    public static let snapM = 500.0
    public static let fraction = 0.35
    public static let maxStepM = 25.0

    private struct Track {
        var lat: Double
        var lon: Double
        var stamp: Int64
    }

    private let deadband: Double
    private let snap: Double
    private let fraction: Double
    private let maxStep: Double
    private var tracks: [UInt64: Track] = [:]
    private let lock = NSLock()

    public init(deadbandM: Double = BtrxDisplaySmoother.deadbandM, snapM: Double = BtrxDisplaySmoother.snapM,
                fraction: Double = BtrxDisplaySmoother.fraction, maxStepM: Double = BtrxDisplaySmoother.maxStepM) {
        self.deadband = deadbandM
        self.snap = snapM
        self.fraction = fraction
        self.maxStep = maxStepM
    }

    public var size: Int {
        lock.lock(); defer { lock.unlock() }
        return tracks.count
    }

    /// Drawn position for `key` given the computed (`lat`, `lon`) of snapshot `stamp`.
    public func position(key: UInt64, lat: Double, lon: Double, stamp: Int64) -> Point {
        guard lat.isFinite, lon.isFinite else { return Point(lat: lat, lon: lon) }
        lock.lock(); defer { lock.unlock() }
        guard var t = tracks[key] else {
            tracks[key] = Track(lat: lat, lon: lon, stamp: stamp)
            return Point(lat: lat, lon: lon)
        }
        if t.stamp == stamp { return Point(lat: t.lat, lon: t.lon) }
        t.stamp = stamp
        let dist = Self.distanceM(t.lat, t.lon, lat, lon)
        if dist > snap {
            t.lat = lat
            t.lon = lon
        } else if dist > deadband {
            let step = min(dist * fraction, maxStep)
            let f = step / dist
            t.lat += (lat - t.lat) * f
            t.lon += (lon - t.lon) * f
        }
        tracks[key] = t
        return Point(lat: t.lat, lon: t.lon)
    }

    /// Forget every source whose key is not in `live`.
    public func retain(_ live: Set<UInt64>) {
        lock.lock(); defer { lock.unlock() }
        tracks = tracks.filter { live.contains($0.key) }
    }

    public static func distanceM(_ lat1: Double, _ lon1: Double, _ lat2: Double, _ lon2: Double) -> Double {
        let dLat = (lat2 - lat1) * 111_320.0
        let dLon = (lon2 - lon1) * 111_320.0 * cos((lat1 + lat2) / 2.0 * .pi / 180.0)
        return (dLat * dLat + dLon * dLon).squareRoot()
    }
}
