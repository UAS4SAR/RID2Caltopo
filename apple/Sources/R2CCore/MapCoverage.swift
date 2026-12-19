import Foundation

// Map coverage Phase 1 (docs/design/MAP_COVERAGE.md): brush, gate, SEI requirement, per-cell storage.
// Coordinates live only in the incident data file, never in logs.

public enum MapCoverageSensor: Int, CaseIterable, Sendable, Codable {
    case wide = 0, zoom = 1, ir = 2
}

/// Coverage settings. The pitch gate defaults to -20° and is configurable.
public struct MapCoverageSettings: Sendable, Equatable, Codable {
    public var enabled: Bool
    /// Paint only when the gimbal pitch is at or below this angle (looking down).
    public var pitchGateDegrees: Double
    /// High-foliage areas: a cell is fully searched only after looks from two headings >= 135° apart.
    public var bidirectional: Bool
    public var cellSizeMeters: Double
    /// Required pixels per foot for visible sensors and for IR.
    public var requiredPixelsPerFoot: Double
    public var requiredIRPixelsPerFoot: Double

    public static let defaultPitchGateDegrees = -20.0

    public init(enabled: Bool = false, pitchGateDegrees: Double = MapCoverageSettings.defaultPitchGateDegrees,
                bidirectional: Bool = false, cellSizeMeters: Double = 5,
                requiredPixelsPerFoot: Double = 10, requiredIRPixelsPerFoot: Double = 5) {
        self.enabled = enabled
        self.pitchGateDegrees = pitchGateDegrees
        self.bidirectional = bidirectional
        self.cellSizeMeters = cellSizeMeters
        self.requiredPixelsPerFoot = requiredPixelsPerFoot
        self.requiredIRPixelsPerFoot = requiredIRPixelsPerFoot
    }
}

/// One telemetry update from the video stream.
public struct MapCoverageSample: Sendable {
    public var latitude, longitude: Double
    /// DEM height above ground at the aircraft, metres. Nil when the DEM height is not valid.
    public var aglMeters: Double?
    public var headingDegrees, pitchDegrees: Double
    public var horizontalFovDegrees, verticalFovDegrees: Double
    /// Horizontal image width in pixels, for pixels per foot.
    public var imageWidthPixels: Double
    public var sensor: MapCoverageSensor
    public var sensorPackage: String
    /// True only when the sample came from SEI telemetry in the video stream.
    public var hasSEI: Bool
    public var pilot, drone: String
    public var timeMs: Int64

    public init(latitude: Double, longitude: Double, aglMeters: Double?, headingDegrees: Double, pitchDegrees: Double,
                horizontalFovDegrees: Double, verticalFovDegrees: Double, imageWidthPixels: Double = 1920,
                sensor: MapCoverageSensor = .wide, sensorPackage: String = "", hasSEI: Bool,
                pilot: String = "", drone: String = "", timeMs: Int64) {
        self.latitude = latitude; self.longitude = longitude; self.aglMeters = aglMeters
        self.headingDegrees = headingDegrees; self.pitchDegrees = pitchDegrees
        self.horizontalFovDegrees = horizontalFovDegrees; self.verticalFovDegrees = verticalFovDegrees
        self.imageWidthPixels = imageWidthPixels; self.sensor = sensor; self.sensorPackage = sensorPackage
        self.hasSEI = hasSEI; self.pilot = pilot; self.drone = drone; self.timeMs = timeMs
    }
}

public enum MapCoverageGateResult: String, Sendable {
    case paint, disabled, noSEI, pitchAboveGate, invalidHeight, invalidSample
}

public enum MapCoverageGate {
    /// Coverage is supported only for drones that stream SEI telemetry (gimbal attitude, zoom, position).
    public static func evaluate(_ s: MapCoverageSample, settings: MapCoverageSettings) -> MapCoverageGateResult {
        if !settings.enabled { return .disabled }
        if !s.hasSEI { return .noSEI }
        guard s.latitude.isFinite, s.longitude.isFinite, s.headingDegrees.isFinite, s.pitchDegrees.isFinite,
              s.horizontalFovDegrees > 0, s.horizontalFovDegrees < 180 else { return .invalidSample }
        guard let agl = s.aglMeters, agl.isFinite, agl > 0 else { return .invalidHeight }
        if s.pitchDegrees > settings.pitchGateDegrees { return .pitchAboveGate }
        return .paint
    }
}

/// Per-cell record. Best values are kept, so a repeat pass can improve a cell.
public struct MapCoverageCell: Sendable, Equatable, Codable {
    public var bestPixelsPerFoot: [Double]   // wide, zoom, ir
    public var sensorPackage: String
    /// Bit i set: viewed while the camera heading was in sector i (16 sectors of 22.5°).
    public var sectorMask: UInt16
    public var pilots: [String]
    public var drones: [String]

    public init() {
        bestPixelsPerFoot = [0, 0, 0]; sensorPackage = ""; sectorMask = 0; pilots = []; drones = []
    }

    public static func sector(forHeading h: Double) -> Int {
        let n = (h.truncatingRemainder(dividingBy: 360) + 360).truncatingRemainder(dividingBy: 360)
        return Int(n / 22.5) % 16
    }

    /// True when two recorded sectors are at least 135° apart.
    public var bidirectionalCovered: Bool {
        let set = (0..<16).filter { sectorMask & (1 << UInt16($0)) != 0 }
        for a in set { for b in set where b > a {
            let d = Double(b - a) * 22.5
            if min(d, 360 - d) >= 135 { return true }
        } }
        return false
    }
}

/// Ground grid of square cells in a local equirectangular frame fixed at the first painted sample.
public final class MapCoverageGrid: @unchecked Sendable {
    public private(set) var cellSizeMeters: Double
    public private(set) var originLatitude = 0.0
    public private(set) var originLongitude = 0.0
    public private(set) var hasOrigin = false
    public private(set) var cells: [Int64: MapCoverageCell] = [:]
    private let lock = NSLock()
    static let earthRadius = 6378137.0

    public init(cellSizeMeters: Double = 5) { self.cellSizeMeters = cellSizeMeters }

    public var count: Int { lock.lock(); defer { lock.unlock() }; return cells.count }

    func localXY(latitude: Double, longitude: Double) -> (Double, Double) {
        let rad = Double.pi / 180
        let x = (longitude - originLongitude) * rad * Self.earthRadius * cos(originLatitude * rad)
        let y = (latitude - originLatitude) * rad * Self.earthRadius
        return (x, y)
    }

    static func key(_ ix: Int, _ iy: Int) -> Int64 { (Int64(ix) << 32) | Int64(UInt32(bitPattern: Int32(iy))) }
    static func index(_ key: Int64) -> (Int, Int) { (Int(key >> 32), Int(Int32(truncatingIfNeeded: key))) }

    public func setOriginIfNeeded(latitude: Double, longitude: Double) {
        lock.lock(); defer { lock.unlock() }
        if !hasOrigin { originLatitude = latitude; originLongitude = longitude; hasOrigin = true }
    }

    /// Records one observation of a cell. Best pixels-per-foot per sensor is kept.
    public func observe(ix: Int, iy: Int, sensor: MapCoverageSensor, pixelsPerFoot: Double, headingDegrees: Double,
                        sensorPackage: String, pilot: String, drone: String) {
        lock.lock(); defer { lock.unlock() }
        let k = Self.key(ix, iy)
        var c = cells[k] ?? MapCoverageCell()
        if pixelsPerFoot.isFinite, pixelsPerFoot > c.bestPixelsPerFoot[sensor.rawValue] {
            c.bestPixelsPerFoot[sensor.rawValue] = pixelsPerFoot
        }
        if c.sensorPackage.isEmpty { c.sensorPackage = sensorPackage }
        c.sectorMask |= UInt16(1) << UInt16(MapCoverageCell.sector(forHeading: headingDegrees))
        if !pilot.isEmpty, !c.pilots.contains(pilot) { c.pilots.append(pilot) }
        if !drone.isEmpty, !c.drones.contains(drone) { c.drones.append(drone) }
        cells[k] = c
    }

    public func cell(ix: Int, iy: Int) -> MapCoverageCell? {
        lock.lock(); defer { lock.unlock() }; return cells[Self.key(ix, iy)]
    }

    public func cellIndex(latitude: Double, longitude: Double) -> (Int, Int) {
        lock.lock(); defer { lock.unlock() }
        let (x, y) = localXY(latitude: latitude, longitude: longitude)
        return (Int(floor(x / cellSizeMeters)), Int(floor(y / cellSizeMeters)))
    }

    /// Reset: clears all cells and the origin.
    public func reset() {
        lock.lock(); defer { lock.unlock() }
        cells.removeAll(); hasOrigin = false
    }

    // MARK: Persistence (one JSON file per incident)

    struct StoredCell: Codable {
        var x: Int, y: Int
        var c: MapCoverageCell
    }
    struct Stored: Codable {
        var version: Int
        var cellSizeMeters: Double
        var originLatitude: Double
        var originLongitude: Double
        var hasOrigin: Bool
        var cells: [StoredCell]
    }

    public func encoded() throws -> Data {
        lock.lock(); defer { lock.unlock() }
        let stored = Stored(version: 1, cellSizeMeters: cellSizeMeters, originLatitude: originLatitude,
                            originLongitude: originLongitude, hasOrigin: hasOrigin,
                            cells: cells.map { k, v in let (x, y) = Self.index(k); return StoredCell(x: x, y: y, c: v) }
                                .sorted { $0.x != $1.x ? $0.x < $1.x : $0.y < $1.y })
        return try JSONEncoder().encode(stored)
    }

    public func load(_ data: Data) throws {
        let s = try JSONDecoder().decode(Stored.self, from: data)
        lock.lock(); defer { lock.unlock() }
        cellSizeMeters = s.cellSizeMeters
        originLatitude = s.originLatitude; originLongitude = s.originLongitude; hasOrigin = s.hasOrigin
        cells.removeAll()
        for c in s.cells { cells[Self.key(c.x, c.y)] = c.c }
    }

    /// Replaces the grid contents from another grid's snapshot (used by tests and loading).
    public func snapshotCells() -> [(Int, Int, MapCoverageCell)] {
        lock.lock(); defer { lock.unlock() }
        return cells.map { k, v in let (x, y) = Self.index(k); return (x, y, v) }
    }
}

/// File naming: one coverage file per incident, in the same folder area as clues.
public enum MapCoverageStore {
    public static func fileName(incidentID: String) -> String {
        let safe = String(incidentID.map { $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" ? $0 : "_" })
        return "coverage-\(safe.isEmpty ? "default" : safe).json"
    }

    public static func save(_ grid: MapCoverageGrid, to directory: URL, incidentID: String) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try grid.encoded().write(to: directory.appendingPathComponent(fileName(incidentID: incidentID)), options: .atomic)
    }

    /// Returns false when no file exists for the incident.
    @discardableResult
    public static func load(_ grid: MapCoverageGrid, from directory: URL, incidentID: String) throws -> Bool {
        let url = directory.appendingPathComponent(fileName(incidentID: incidentID))
        guard FileManager.default.fileExists(atPath: url.path) else { return false }
        try grid.load(Data(contentsOf: url))
        return true
    }
}

/// Resolution colour: green when the threshold is met, shading toward red below it. Alpha keeps the map readable.
public enum MapCoverageColor {
    public static func rgba(pixelsPerFoot: Double, required: Double, alpha: Double = 0.45)
        -> (r: Double, g: Double, b: Double, a: Double) {
        guard pixelsPerFoot > 0, required > 0 else { return (0, 0, 0, 0) }
        let t = min(1, pixelsPerFoot / required)          // 0 red .. 1 green
        // red -> orange -> yellow -> green
        let r = t < 0.5 ? 1.0 : 1.0 - (t - 0.5) * 2 * 0.8
        let g = t < 0.5 ? t * 2 * 0.85 : 0.85
        return (r, g, 0.1, alpha)
    }
}

/// Brush: the ground line from the left edge of the view, through the centre, to the right edge,
/// using flat-ground ray intersection at the DEM height above ground. The strip between the previous
/// line and the current line is painted.
public final class MapCoverageBrush: @unchecked Sendable {
    struct Line { var left: (Double, Double); var right: (Double, Double); var timeMs: Int64; var slant: (Double, Double) }
    private var previous: [String: Line] = [:]
    public var samplesAcross = 9
    /// A gap longer than this, or a jump, starts a new strip.
    public var maxGapMs: Int64 = 5_000
    public var maxJumpMeters = 300.0
    /// True when the last painted sample could not be joined to the previous line (gap or jump).
    public private(set) var lastStripBroken = false
    /// Pixels per foot at the view centre of the last painted sample.
    public private(set) var lastCentrePixelsPerFoot = 0.0
    private let lock = NSLock()

    public init() {}

    public func reset() { lock.lock(); previous.removeAll(); lock.unlock() }

    /// Ground hit of the view ray at image position (sx, sy) in [-1, 1]. Returns local east/north metres
    /// from the aircraft and the slant range, or nil when the ray does not reach the ground within maxRange.
    static func groundHit(_ s: MapCoverageSample, sx: Double, sy: Double, maxRange: Double = 3000)
        -> (east: Double, north: Double, slant: Double)? {
        guard let agl = s.aglMeters, agl > 0 else { return nil }
        let rad = Double.pi / 180
        let yaw = s.headingDegrees * rad, pitch = s.pitchDegrees * rad
        let fx = sin(yaw) * cos(pitch), fy = cos(yaw) * cos(pitch), fz = sin(pitch)
        let rx = cos(yaw), ry = -sin(yaw)
        let ux = -sin(yaw) * sin(pitch), uy = -cos(yaw) * sin(pitch), uz = cos(pitch)
        let h = tan(s.horizontalFovDegrees * rad / 2), v = tan(s.verticalFovDegrees * rad / 2)
        let x = sx * h, y = sy * v
        var dx = fx + rx * x + ux * y, dy = fy + ry * x + uy * y, dz = fz + uz * y
        let n = (dx * dx + dy * dy + dz * dz).squareRoot()
        dx /= n; dy /= n; dz /= n
        guard dz < -1e-6 else { return nil }
        let slant = agl / -dz
        guard slant <= maxRange else { return nil }
        return (dx * slant, dy * slant, slant)
    }

    /// Processes one sample. Returns the gate result; cells are painted only for `.paint`.
    @discardableResult
    public func process(_ s: MapCoverageSample, grid: MapCoverageGrid, settings: MapCoverageSettings) -> MapCoverageGateResult {
        let gate = MapCoverageGate.evaluate(s, settings: settings)
        let key = s.drone
        guard gate == .paint else {
            if gate != .disabled { lock.lock(); previous[key] = nil; lock.unlock() }
            return gate
        }
        guard let l = Self.groundHit(s, sx: -1, sy: 0), let r = Self.groundHit(s, sx: 1, sy: 0) else {
            lock.lock(); previous[key] = nil; lock.unlock()
            return .invalidSample
        }
        grid.setOriginIfNeeded(latitude: s.latitude, longitude: s.longitude)
        let (ax, ay) = grid.localXY(latitude: s.latitude, longitude: s.longitude)
        let line = Line(left: (ax + l.east, ay + l.north), right: (ax + r.east, ay + r.north), timeMs: s.timeMs,
                        slant: (l.slant, r.slant))
        lock.lock()
        let prev = previous[key]
        previous[key] = line
        lock.unlock()

        // The current line is always painted; the strip to the previous line is added when continuous.
        var polygons: [[(Double, Double)]] = [[line.left, line.right]]
        var broke = false
        if let p = prev, s.timeMs - p.timeMs <= maxGapMs, s.timeMs >= p.timeMs,
           hypot(line.left.0 - p.left.0, line.left.1 - p.left.1) <= maxJumpMeters {
            polygons.append([p.left, p.right, line.right, line.left])
        } else if prev != nil {
            broke = true
        }
        lastStripBroken = broke
        if let c = Self.groundHit(s, sx: 0, sy: 0) {
            lastCentrePixelsPerFoot = Self.pixelsPerFoot(slantMeters: c.slant, horizontalFovDegrees: s.horizontalFovDegrees,
                                                         imageWidthPixels: s.imageWidthPixels)
        } else {
            lastCentrePixelsPerFoot = 0
        }
        let size = grid.cellSizeMeters
        for poly in polygons {
            paint(polygon: poly, cellSize: size, grid: grid, sample: s, aircraft: (ax, ay), line: line)
        }
        return .paint
    }

    private func paint(polygon: [(Double, Double)], cellSize: Double, grid: MapCoverageGrid, sample s: MapCoverageSample,
                       aircraft: (Double, Double), line: Line) {
        let xs = polygon.map(\.0), ys = polygon.map(\.1)
        let minX = Int(floor(xs.min()! / cellSize)), maxX = Int(floor(xs.max()! / cellSize))
        let minY = Int(floor(ys.min()! / cellSize)), maxY = Int(floor(ys.max()! / cellSize))
        guard (maxX - minX) < 4000, (maxY - minY) < 4000 else { return }
        let isStrip = polygon.count == 4
        for ix in minX...maxX {
            for iy in minY...maxY {
                let cx = (Double(ix) + 0.5) * cellSize, cy = (Double(iy) + 0.5) * cellSize
                let inside = isStrip ? Self.pointInPolygon(cx, cy, polygon)
                    : Self.distanceToSegment(cx, cy, polygon[0], polygon[1]) <= cellSize * 0.5
                guard inside else { continue }
                let ground = hypot(cx - aircraft.0, cy - aircraft.1)
                let slant = hypot(ground, s.aglMeters ?? 0)
                let ppf = Self.pixelsPerFoot(slantMeters: slant, horizontalFovDegrees: s.horizontalFovDegrees,
                                             imageWidthPixels: s.imageWidthPixels)
                grid.observe(ix: ix, iy: iy, sensor: s.sensor, pixelsPerFoot: ppf, headingDegrees: s.headingDegrees,
                             sensorPackage: s.sensorPackage, pilot: s.pilot, drone: s.drone)
            }
        }
    }

    /// Pixels per foot: image width / ground width at the slant range, converted to feet.
    public static func pixelsPerFoot(slantMeters: Double, horizontalFovDegrees: Double, imageWidthPixels: Double) -> Double {
        let widthMeters = 2 * slantMeters * tan(horizontalFovDegrees * .pi / 360)
        guard widthMeters > 0, imageWidthPixels > 0 else { return 0 }
        return imageWidthPixels / widthMeters * 0.3048
    }

    static func pointInPolygon(_ x: Double, _ y: Double, _ p: [(Double, Double)]) -> Bool {
        var inside = false
        var j = p.count - 1
        for i in 0..<p.count {
            let (xi, yi) = p[i], (xj, yj) = p[j]
            if (yi > y) != (yj > y), x < (xj - xi) * (y - yi) / (yj - yi) + xi { inside.toggle() }
            j = i
        }
        return inside
    }

    static func distanceToSegment(_ x: Double, _ y: Double, _ a: (Double, Double), _ b: (Double, Double)) -> Double {
        let dx = b.0 - a.0, dy = b.1 - a.1
        let len2 = dx * dx + dy * dy
        let t = len2 > 0 ? max(0, min(1, ((x - a.0) * dx + (y - a.1) * dy) / len2)) : 0
        return hypot(x - (a.0 + t * dx), y - (a.1 + t * dy))
    }
}
