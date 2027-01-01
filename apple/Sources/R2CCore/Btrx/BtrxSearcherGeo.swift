import Foundation

/// Local equirectangular geometry for searcher classification. Distances are metres.
public enum BtrxSearcherGeo {
    public static let mPerDegLat = 111_320.0

    public struct LatLon: Equatable, Sendable {
        public var lat: Double
        public var lon: Double
        public init(lat: Double, lon: Double) { self.lat = lat; self.lon = lon }
    }

    public struct BBox: Equatable, Sendable {
        public var south: Double, west: Double, north: Double, east: Double
        public init(south: Double, west: Double, north: Double, east: Double) {
            self.south = south; self.west = west; self.north = north; self.east = east
        }
        public func padded(_ metres: Double, atLat: Double) -> BBox {
            let dLat = metres / mPerDegLat
            let dLon = metres / (mPerDegLat * max(0.01, cos(atLat * .pi / 180)))
            return BBox(south: south - dLat, west: west - dLon, north: north + dLat, east: east + dLon)
        }
        public func contains(lat: Double, lon: Double) -> Bool {
            lat >= south && lat <= north && lon >= west && lon <= east
        }
    }

    public static func metersBetween(_ aLat: Double, _ aLon: Double, _ bLat: Double, _ bLon: Double) -> Double {
        let mid = (aLat + bLat) * 0.5
        let dN = (bLat - aLat) * mPerDegLat
        let dE = (bLon - aLon) * mPerDegLat * cos(mid * .pi / 180)
        return hypot(dE, dN)
    }

    public static func headingDeg(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double) -> Double {
        let mid = (fromLat + toLat) * 0.5
        let dN = (toLat - fromLat) * mPerDegLat
        let dE = (toLon - fromLon) * mPerDegLat * cos(mid * .pi / 180)
        var deg = atan2(dE, dN) * 180 / .pi
        if deg < 0 { deg += 360 }
        return deg
    }

    public static func headingDeltaDeg(_ a: Double, _ b: Double) -> Double {
        var d = abs(a - b).truncatingRemainder(dividingBy: 360)
        if d > 180 { d = 360 - d }
        return d
    }

    public static func bboxOf(_ points: [LatLon]) -> BBox? {
        guard let first = points.first else { return nil }
        var south = first.lat, north = first.lat, west = first.lon, east = first.lon
        for p in points {
            south = min(south, p.lat); north = max(north, p.lat)
            west = min(west, p.lon); east = max(east, p.lon)
        }
        return BBox(south: south, west: west, north: north, east: east)
    }

    public static func centroid(_ points: [LatLon]) -> LatLon? {
        guard !points.isEmpty else { return nil }
        return LatLon(lat: points.map(\.lat).reduce(0, +) / Double(points.count),
                      lon: points.map(\.lon).reduce(0, +) / Double(points.count))
    }

    public static func boundingRadiusM(center: LatLon, points: [LatLon]) -> Double {
        points.map { metersBetween(center.lat, center.lon, $0.lat, $0.lon) }.max() ?? 0
    }

    public static func pointInPolygon(lat: Double, lon: Double, ring: [LatLon]) -> Bool {
        guard ring.count >= 3 else { return false }
        var inside = false
        var j = ring.count - 1
        for i in ring.indices {
            let yi = ring[i].lat, xi = ring[i].lon
            let yj = ring[j].lat, xj = ring[j].lon
            let denom = abs(yj - yi) > 1e-15 ? (yj - yi) : 1e-15
            let intersect = ((yi > lat) != (yj > lat)) && (lon < (xj - xi) * (lat - yi) / denom + xi)
            if intersect { inside.toggle() }
            j = i
        }
        return inside
    }

    public static func distanceToPolylineM(lat: Double, lon: Double, points: [LatLon]) -> Double {
        guard let first = points.first else { return .infinity }
        if points.count == 1 { return metersBetween(lat, lon, first.lat, first.lon) }
        var best = Double.infinity
        for i in 0..<(points.count - 1) {
            best = min(best, distanceToSegmentM(lat: lat, lon: lon, a: points[i], b: points[i + 1]))
        }
        return best
    }

    public static func distanceToSegmentM(lat: Double, lon: Double, a: LatLon, b: LatLon) -> Double {
        let mid = (a.lat + b.lat + lat) / 3
        let mLon = mPerDegLat * max(0.01, cos(mid * .pi / 180))
        let ax = a.lon * mLon, ay = a.lat * mPerDegLat
        let bx = b.lon * mLon, by = b.lat * mPerDegLat
        let px = lon * mLon, py = lat * mPerDegLat
        let dx = bx - ax, dy = by - ay
        let len2 = dx * dx + dy * dy
        let t = len2 <= 1e-9 ? 0.0 : ((px - ax) * dx + (py - ay) * dy) / len2
        let u = min(1, max(0, t))
        return hypot(px - (ax + u * dx), py - (ay + u * dy))
    }

    public static func simplify(_ points: [LatLon], maxVertices: Int) -> [LatLon] {
        guard points.count > maxVertices, maxVertices >= 2 else { return points }
        let step = Double(points.count - 1) / Double(maxVertices - 1)
        var out: [LatLon] = []
        for i in 0..<maxVertices {
            let idx = min(points.count - 1, Int(Double(i) * step))
            let p = points[idx]
            if out.last != p { out.append(p) }
        }
        if out.last != points.last { out[out.count - 1] = points[points.count - 1] }
        return out
    }

    public static func coneRadiusM(ageS: Double, speedMps: Double) -> Double {
        let age = max(0, ageS)
        return min(CaltopoSearcherContext.trackCapM, CaltopoSearcherContext.trackBaseM + speedMps * age)
    }
}
