import Foundation

// Map coverage Phase 1 (docs/design/MAP_COVERAGE.md): brush, gate, SEI requirement, per-cell storage.
// Coordinates live only in the incident data file, never in logs.

public enum MapCoverageSensor: Int, CaseIterable, Sendable, Codable {
    case wide = 0, zoom = 1, ir = 2
}

/// Separate coverage databases and CalTopo Map Sheets per camera sensor group: Visual (wide/zoom) and IR.
/// `key` is stored in archive metadata and used in the deterministic sheet id.
public enum CoverageSensorMode: String, CaseIterable, Sendable, Codable {
    case visual
    case ir

    public var key: String { rawValue }
    public var displayName: String { self == .ir ? "IR" : "Visual" }

    public static func of(_ sensor: MapCoverageSensor) -> CoverageSensorMode { sensor == .ir ? .ir : .visual }
    public static func fromKey(_ key: String?) -> CoverageSensorMode? {
        guard let k = key?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() else { return nil }
        return CoverageSensorMode(rawValue: k)
    }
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
    /// Target Size preset key: person, backpack, cellphone or custom.
    public var targetPreset: String
    /// View Depth: fraction of the camera view (image height, bottom edge upward) painted as coverage.
    public var viewDepth: Double
    /// Min Dwell (seconds): dwell at which a pass gets full credit; darker green up to 2x this.
    public var minDwellSeconds: Double

    public static let defaultPitchGateDegrees = -20.0
    public static let defaultViewDepth = 0.75
    public static let minViewDepth = 0.25
    public static let maxViewDepth = 1.0
    public static let viewDepthStep = 0.05

    /// Keeps View Depth finite and within [25%, 100%]; non-finite values fall back to the 75% default.
    public static func clampViewDepth(_ v: Double) -> Double {
        if CoreFlags.mapCoverage, let rust = R2cNative.coverageClampViewDepth(v) { return rust }
        guard v.isFinite else { return defaultViewDepth }
        return min(maxViewDepth, max(minViewDepth, v))
    }

    /// Image y (in [-1, 1], -1 = near/bottom edge, +1 = far/top edge, 0 = centreline) of the far edge of the
    /// painted part of the view for View Depth `depth`. 50% -> 0 (the former centreline), 75% -> +0.5, 100% -> +1.
    public static func viewDepthImageY(_ depth: Double) -> Double { -1 + 2 * clampViewDepth(depth) }

    public static let defaultMinDwellSeconds = 1.5
    public static let minMinDwellSeconds = 0.5
    public static let maxMinDwellSeconds = 5.0
    public static let minDwellStepSeconds = 0.5

    /// Keeps Min Dwell finite and within [0.5 s, 5.0 s]; non-finite values fall back to the 1.5 s default.
    public static func clampMinDwell(_ v: Double) -> Double {
        guard v.isFinite else { return defaultMinDwellSeconds }
        return min(maxMinDwellSeconds, max(minMinDwellSeconds, v))
    }

    public init(enabled: Bool = false, pitchGateDegrees: Double = MapCoverageSettings.defaultPitchGateDegrees,
                bidirectional: Bool = false, cellSizeMeters: Double = 5,
                requiredPixelsPerFoot: Double = 10, requiredIRPixelsPerFoot: Double = 5,
                targetPreset: String = MapCoverageTargetPreset.person.rawValue,
                viewDepth: Double = MapCoverageSettings.defaultViewDepth,
                minDwellSeconds: Double = MapCoverageSettings.defaultMinDwellSeconds) {
        self.enabled = enabled
        self.pitchGateDegrees = pitchGateDegrees
        self.bidirectional = bidirectional
        self.cellSizeMeters = cellSizeMeters
        self.requiredPixelsPerFoot = requiredPixelsPerFoot
        self.requiredIRPixelsPerFoot = requiredIRPixelsPerFoot
        self.targetPreset = targetPreset
        self.viewDepth = viewDepth
        self.minDwellSeconds = minDwellSeconds
    }

    private enum CodingKeys: String, CodingKey {
        case enabled, pitchGateDegrees, bidirectional, cellSizeMeters, requiredPixelsPerFoot, requiredIRPixelsPerFoot, targetPreset, viewDepth, minDwellSeconds
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        enabled = try c.decodeIfPresent(Bool.self, forKey: .enabled) ?? false
        pitchGateDegrees = try c.decodeIfPresent(Double.self, forKey: .pitchGateDegrees) ?? MapCoverageSettings.defaultPitchGateDegrees
        bidirectional = try c.decodeIfPresent(Bool.self, forKey: .bidirectional) ?? false
        cellSizeMeters = try c.decodeIfPresent(Double.self, forKey: .cellSizeMeters) ?? 5
        requiredPixelsPerFoot = try c.decodeIfPresent(Double.self, forKey: .requiredPixelsPerFoot) ?? 10
        requiredIRPixelsPerFoot = try c.decodeIfPresent(Double.self, forKey: .requiredIRPixelsPerFoot) ?? 5
        targetPreset = try c.decodeIfPresent(String.self, forKey: .targetPreset) ?? MapCoverageTargetPreset.person.rawValue
        viewDepth = MapCoverageSettings.clampViewDepth(
            try c.decodeIfPresent(Double.self, forKey: .viewDepth) ?? MapCoverageSettings.defaultViewDepth)
        minDwellSeconds = MapCoverageSettings.clampMinDwell(
            try c.decodeIfPresent(Double.self, forKey: .minDwellSeconds) ?? MapCoverageSettings.defaultMinDwellSeconds)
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
        if CoreFlags.mapCoverage, let rust = R2cNative.coverageGate(enabled: settings.enabled, hasSei: s.hasSEI, lat: s.latitude, lon: s.longitude, heading: s.headingDegrees, pitch: s.pitchDegrees, hfov: s.horizontalFovDegrees, agl: s.aglMeters, pitchGate: settings.pitchGateDegrees) {
            switch rust {
            case "PAINT": return .paint
            case "DISABLED": return .disabled
            case "NO_SEI": return .noSEI
            case "PITCH_ABOVE_GATE": return .pitchAboveGate
            case "INVALID_HEIGHT": return .invalidHeight
            default: return .invalidSample
            }
        }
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
    /// Peak px/ft of each committed distinct pass (at most `maxPasses` highest). Nil in legacy files.
    public var passPeaks: [Double]?
    /// Active pass state (persisted so a restart does not invent passes).
    public var passLastSeenMs: Int64?
    public var passStartHeading: Double?
    public var passActivePeak: Double?
    public var passActive: Bool?
    /// Dwell (ms) of each committed pass, parallel to `passPeaks`. Nil when no dwell was recorded (legacy: full credit).
    public var passDwellMs: [Double]?
    /// Dwell (ms) of the active pass. `legacyDwellMs` (-1) marks a legacy pass without dwell data.
    public var passActiveDwellMs: Double?
    /// The active pass began on the first sample of a strip, whose frame interval is unknown; add it when known.
    public var passDwellPendingInterval: Bool?

    public static let maxPasses = 8
    public static let newPassGapMs: Int64 = 2_000
    /// Dwell value stored for passes recorded before dwell tracking (full 1x Min Dwell credit).
    public static let legacyDwellMs = -1.0
    public static let newPassAzimuthDegrees = 45.0

    public init() {
        bestPixelsPerFoot = [0, 0, 0]; sensorPackage = ""; sectorMask = 0; pilots = []; drones = []
    }

    public static func angleDiff(_ a: Double, _ b: Double) -> Double {
        let d = ((a - b).truncatingRemainder(dividingBy: 360) + 360).truncatingRemainder(dividingBy: 360)
        return min(d, 360 - d)
    }

    /// Distinct-pass peaks; legacy cells without pass data count as one pass at their best px/ft.
    public func passes() -> [Double] {
        // An empty (non-nil) list means a new cell whose only pass is still active.
        if let p = passPeaks { return p }
        let best = max(bestPixelsPerFoot[0], bestPixelsPerFoot[1], bestPixelsPerFoot[2])
        return best > 0 ? [best] : []
    }

    /// Records one observation into the active pass, or starts a new distinct pass.
    public mutating func recordPass(pixelsPerFoot: Double, headingDegrees: Double, timeMs: Int64) {
        recordPass(pixelsPerFoot: pixelsPerFoot, headingDegrees: headingDegrees, timeMs: timeMs, dwellMs: nil, unknownInterval: false)
    }

    /// Records one observation into the active pass, or starts a new distinct pass. `dwellMs` is the dwell this
    /// observation adds (nil: dwell not tracked, the pass stays legacy/full credit). `unknownInterval` is true when
    /// this observation is the first sample of a strip, so its frame interval is not known yet.
    public mutating func recordPass(pixelsPerFoot: Double, headingDegrees: Double, timeMs: Int64,
                                    dwellMs: Double?, unknownInterval: Bool) {
        guard pixelsPerFoot.isFinite, pixelsPerFoot > 0 else { return }
        var peaks = passPeaks ?? []
        var dwells = passDwellMs
        let active = passActive ?? false
        let lastSeen = passLastSeenMs ?? 0
        let gap = active && (timeMs - lastSeen >= Self.newPassGapMs || timeMs < lastSeen)
        let turned = active && Self.angleDiff(headingDegrees, passStartHeading ?? 0) >= Self.newPassAzimuthDegrees
        // A legacy cell (passes recorded without dwell) keeps legacy full credit on those passes.
        if dwellMs != nil, dwells == nil, !peaks.isEmpty || active {
            dwells = Array(repeating: Self.legacyDwellMs, count: peaks.count)
            if active { passActiveDwellMs = Self.legacyDwellMs }
        }
        if !active || gap || turned {
            if active {
                let r = Self.commit(peaks, dwells, passActivePeak ?? 0, passActiveDwellMs ?? 0)
                peaks = r.0; dwells = r.1
            }
            passActive = true
            passStartHeading = headingDegrees
            passActivePeak = pixelsPerFoot
            if let d = dwellMs {
                if dwells == nil { dwells = [] }
                passActiveDwellMs = d.isFinite ? max(0, d) : 0
                passDwellPendingInterval = unknownInterval
            }
        } else {
            if pixelsPerFoot > (passActivePeak ?? 0) { passActivePeak = pixelsPerFoot }
            if let d = dwellMs, (passActiveDwellMs ?? 0) >= 0, d.isFinite, d > 0 {
                passActiveDwellMs = (passActiveDwellMs ?? 0) + d
                if passDwellPendingInterval ?? false { passActiveDwellMs = (passActiveDwellMs ?? 0) + d; passDwellPendingInterval = false }
            }
        }
        passLastSeenMs = timeMs
        passPeaks = peaks
        passDwellMs = dwells
    }

    private static func commit(_ peaks: [Double], _ dwells: [Double]?, _ peak: Double, _ dwell: Double) -> ([Double], [Double]?) {
        var pairs: [(Double, Double)] = []
        for (i, p) in peaks.enumerated() { pairs.append((p, dwells.flatMap { i < $0.count ? $0[i] : nil } ?? legacyDwellMs)) }
        pairs.append((peak, dwell))
        pairs.sort { $0.0 > $1.0 }
        if pairs.count > maxPasses { pairs = Array(pairs.prefix(maxPasses)) }
        return (pairs.map { $0.0 }, dwells == nil ? nil : pairs.map { $0.1 })
    }

    /// Distinct passes with dwell for scoring: (peak px/ft, dwell ms or nil for legacy full credit),
    /// the `maxPasses` highest peaks.
    public func scoringPassDwells() -> [(peak: Double, dwellMs: Double?)] {
        let peaks = passes()
        var all: [(peak: Double, dwellMs: Double?)] = []
        for (i, p) in peaks.enumerated() {
            var d: Double? = nil
            if let ds = passDwellMs, i < ds.count, ds[i] >= 0 { d = ds[i] }
            all.append((p, d))
        }
        if passActive ?? false {
            let ad = passActiveDwellMs ?? 0
            all.append((passActivePeak ?? 0, (passDwellMs == nil || ad < 0) ? nil : ad))
        }
        all.sort { $0.peak > $1.peak }
        return all.count > Self.maxPasses ? Array(all.prefix(Self.maxPasses)) : all
    }

    /// Pass peaks including the active (not yet committed) pass, capped at the `maxPasses` highest.
    public func scoringPasses() -> [Double] {
        var all = passes()
        if passActive ?? false { all.append(passActivePeak ?? 0) }
        all.sort(by: >)
        return all.count > Self.maxPasses ? Array(all.prefix(Self.maxPasses)) : all
    }

    public static func sector(forHeading h: Double) -> Int {
        if CoreFlags.mapCoverage, let rust = R2cNative.coverageSectorForHeading(h) { return rust }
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
                        sensorPackage: String, pilot: String, drone: String, timeMs: Int64 = 0) {
        observe(ix: ix, iy: iy, sensor: sensor, pixelsPerFoot: pixelsPerFoot, headingDegrees: headingDegrees,
                sensorPackage: sensorPackage, pilot: pilot, drone: drone, timeMs: timeMs, dwellMs: nil, unknownInterval: false)
    }

    /// As `observe`, additionally adding `dwellMs` of dwell to the cell's active pass (nil: dwell not tracked).
    public func observe(ix: Int, iy: Int, sensor: MapCoverageSensor, pixelsPerFoot: Double, headingDegrees: Double,
                        sensorPackage: String, pilot: String, drone: String, timeMs: Int64, dwellMs: Double?, unknownInterval: Bool) {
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
        c.recordPass(pixelsPerFoot: pixelsPerFoot, headingDegrees: headingDegrees, timeMs: timeMs, dwellMs: dwellMs, unknownInterval: unknownInterval)
        cells[k] = c
    }

    public func cell(ix: Int, iy: Int) -> MapCoverageCell? {
        lock.lock(); defer { lock.unlock() }; return cells[Self.key(ix, iy)]
    }

    public func cellIndex(latitude: Double, longitude: Double) -> (Int, Int) {
        lock.lock(); defer { lock.unlock() }
        if CoreFlags.mapCoverage, let rust = R2cNative.coverageCellIndex(lat: latitude, lon: longitude, originLat: originLatitude, originLon: originLongitude, cellM: cellSizeMeters) {
            return rust
        }
        let (x, y) = localXY(latitude: latitude, longitude: longitude)
        return (Int(floor(x / cellSizeMeters)), Int(floor(y / cellSizeMeters)))
    }

    /// Reset: clears all cells and the origin.
    public func reset() {
        lock.lock(); defer { lock.unlock() }
        cells.removeAll(); hasOrigin = false
        firstSampleTimeMs = nil; lastSampleTimeMs = nil
    }

    /// Time range of the samples that painted this grid, persisted in the incident grid file so a restart
    /// keeps the coverage Start/Finish. Nil in files written before these fields existed.
    public var firstSampleTimeMs: Int64?
    public var lastSampleTimeMs: Int64?

    /// Oldest and newest cell passLastSeenMs (> 0), used when neither the grid file nor an archive has the range.
    public func passSeenRangeMs() -> (Int64, Int64)? {
        lock.lock(); defer { lock.unlock() }
        let seen = cells.values.compactMap { $0.passLastSeenMs }.filter { $0 > 0 }
        guard let a = seen.min(), let b = seen.max() else { return nil }
        return (a, b)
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
        /// Coverage time range; absent in files written before these fields existed.
        var firstSampleTimeMs: Int64?
        var lastSampleTimeMs: Int64?
    }

    public func encoded() throws -> Data {
        lock.lock(); defer { lock.unlock() }
        let stored = Stored(version: 1, cellSizeMeters: cellSizeMeters, originLatitude: originLatitude,
                            originLongitude: originLongitude, hasOrigin: hasOrigin,
                            cells: cells.map { k, v in let (x, y) = Self.index(k); return StoredCell(x: x, y: y, c: v) }
                                .sorted { $0.x != $1.x ? $0.x < $1.x : $0.y < $1.y },
                            firstSampleTimeMs: firstSampleTimeMs, lastSampleTimeMs: lastSampleTimeMs)
        // Sorted keys make the encoding deterministic, so byte comparison of re-encoded grids is reliable
        // (JSONEncoder otherwise does not guarantee key order).
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return try encoder.encode(stored)
    }

    public func load(_ data: Data) throws {
        let s = try JSONDecoder().decode(Stored.self, from: data)
        lock.lock(); defer { lock.unlock() }
        cellSizeMeters = s.cellSizeMeters
        originLatitude = s.originLatitude; originLongitude = s.originLongitude; hasOrigin = s.hasOrigin
        cells.removeAll()
        firstSampleTimeMs = s.firstSampleTimeMs
        lastSampleTimeMs = s.lastSampleTimeMs
        for c in s.cells {
            var cell = c.c
            // Legacy files have no pass arrays: one pass at the best px/ft.
            if cell.passPeaks == nil { cell.passPeaks = cell.passes() }
            else {
                let peaks = cell.passPeaks!
                if let ds = cell.passDwellMs {
                    // Keep each dwell with its pass while sorting by peak.
                    var pairs = peaks.enumerated().filter { $0.element.isFinite && $0.element > 0 }
                        .map { (peak: $0.element, dwell: $0.offset < ds.count ? ds[$0.offset] : MapCoverageCell.legacyDwellMs) }
                    pairs.sort { $0.peak > $1.peak }
                    pairs = Array(pairs.prefix(MapCoverageCell.maxPasses))
                    cell.passPeaks = pairs.map { $0.peak }
                    cell.passDwellMs = pairs.map { $0.dwell }
                } else {
                    cell.passPeaks = Array(peaks.filter { $0.isFinite && $0 > 0 }.sorted(by: >).prefix(MapCoverageCell.maxPasses))
                }
            }
            cells[Self.key(c.x, c.y)] = cell
        }
    }

    /// Merges `other` into this grid. Cells present in both take the per-sensor best px/ft maximum, the union of
    /// heading sectors, pilots and drones, and the highest distinct-pass peaks (at most 8). Origins that differ are
    /// handled by projecting each source cell centre into this grid. The time range is the union of both.
    public func merge(from other: MapCoverageGrid) {
        let source = other.snapshotCells()
        let oLat = other.originLatitude, oLon = other.originLongitude, oSize = other.cellSizeMeters
        let oHas = other.hasOrigin
        let oFirst = other.firstSampleTimeMs, oLast = other.lastSampleTimeMs
        lock.lock(); defer { lock.unlock() }
        let sameFrame = hasOrigin && oHas && abs(originLatitude - oLat) < 1e-9 && abs(originLongitude - oLon) < 1e-9
            && abs(cellSizeMeters - oSize) < 1e-9
        if !hasOrigin && oHas { originLatitude = oLat; originLongitude = oLon; hasOrigin = true }
        let rad = Double.pi / 180
        for (ix, iy, src) in source {
            var tx = ix, ty = iy
            if !sameFrame && oHas && hasOrigin {
                let x = (Double(ix) + 0.5) * oSize
                let y = (Double(iy) + 0.5) * oSize
                let lat = oLat + y / (Self.earthRadius * rad)
                let lon = oLon + x / (Self.earthRadius * rad * cos(oLat * rad))
                let (lx, ly) = localXY(latitude: lat, longitude: lon)
                tx = Int(floor(lx / cellSizeMeters))
                ty = Int(floor(ly / cellSizeMeters))
            }
            let k = Self.key(tx, ty)
            if let dst = cells[k] { cells[k] = Self.mergeCells(dst, src) } else { cells[k] = src }
        }
        if let b = oFirst { firstSampleTimeMs = firstSampleTimeMs.map { min($0, b) } ?? b }
        if let b = oLast { lastSampleTimeMs = lastSampleTimeMs.map { max($0, b) } ?? b }
    }


    private static func mergeCells(_ a: MapCoverageCell, _ b: MapCoverageCell) -> MapCoverageCell {
        var out = a
        let n = max(out.bestPixelsPerFoot.count, b.bestPixelsPerFoot.count)
        if out.bestPixelsPerFoot.count < n { out.bestPixelsPerFoot += Array(repeating: 0, count: n - out.bestPixelsPerFoot.count) }
        for i in 0..<b.bestPixelsPerFoot.count { out.bestPixelsPerFoot[i] = max(out.bestPixelsPerFoot[i], b.bestPixelsPerFoot[i]) }
        out.sectorMask |= b.sectorMask
        for p in b.pilots where !out.pilots.contains(p) { out.pilots.append(p) }
        for d in b.drones where !out.drones.contains(d) { out.drones.append(d) }
        if out.sensorPackage.isEmpty { out.sensorPackage = b.sensorPackage }
        var pairs = (a.scoringPassDwells() + b.scoringPassDwells()).filter { $0.peak.isFinite && $0.peak > 0 }
        pairs.sort { x, y in
            if x.peak != y.peak { return x.peak > y.peak }
            return (x.dwellMs ?? .infinity) > (y.dwellMs ?? .infinity)
        }
        pairs = Array(pairs.prefix(MapCoverageCell.maxPasses))
        out.passPeaks = pairs.map { $0.peak }
        out.passDwellMs = pairs.contains { $0.dwellMs != nil } ? pairs.map { $0.dwellMs ?? MapCoverageCell.legacyDwellMs } : nil
        out.passActive = false
        out.passActivePeak = 0
        out.passActiveDwellMs = 0
        out.passDwellPendingInterval = false
        out.passLastSeenMs = max(a.passLastSeenMs ?? 0, b.passLastSeenMs ?? 0)
        return out
    }

    /// Replaces this grid's contents with a copy of `other` (cells, origin and cell size).
    /// Independent copy of the grid (cells are value types), taken under the grid lock.
    public func snapshotCopy() -> MapCoverageGrid {
        lock.lock(); defer { lock.unlock() }
        let g = MapCoverageGrid(cellSizeMeters: cellSizeMeters)
        g.originLatitude = originLatitude; g.originLongitude = originLongitude; g.hasOrigin = hasOrigin
        g.cells = cells
        g.firstSampleTimeMs = firstSampleTimeMs
        g.lastSampleTimeMs = lastSampleTimeMs
        return g
    }

    public func copyFrom(_ other: MapCoverageGrid) {
        if let data = try? other.encoded() { try? load(data) }
    }

    /// Inserts or replaces one cell (used when splitting legacy mixed grids by sensor).
    public func putCell(ix: Int, iy: Int, _ cell: MapCoverageCell) {
        lock.lock(); defer { lock.unlock() }
        cells[Self.key(ix, iy)] = cell
    }

    public func setOrigin(latitude: Double, longitude: Double, present: Bool, cellSize: Double) {
        lock.lock(); defer { lock.unlock() }
        originLatitude = latitude; originLongitude = longitude; hasOrigin = present; cellSizeMeters = cellSize
    }

    private static func ppf(_ c: MapCoverageCell, _ i: Int) -> Double { i < c.bestPixelsPerFoot.count ? c.bestPixelsPerFoot[i] : 0 }

    /// Splits a legacy single grid holding both visible and IR observations into `visual` and `ir`.
    /// A cell with any visible (wide/zoom) observation goes to Visual; a cell with an IR observation goes to IR
    /// (a cell observed by both appears in both). A cell with no recorded resolution goes to Visual.
    public func splitLegacy(visual: MapCoverageGrid, ir: MapCoverageGrid) {
        for g in [visual, ir] {
            g.reset()
            g.setOrigin(latitude: originLatitude, longitude: originLongitude, present: hasOrigin, cellSize: cellSizeMeters)
        }
        for (ix, iy, c) in snapshotCells() {
            let visible = max(Self.ppf(c, 0), Self.ppf(c, 1)) > 0
            let hasIR = Self.ppf(c, 2) > 0
            if visible || !hasIR {
                var v = c
                if v.bestPixelsPerFoot.count > 2 { v.bestPixelsPerFoot[2] = 0 }
                visual.putCell(ix: ix, iy: iy, v)
            }
            if hasIR {
                var r = c
                if r.bestPixelsPerFoot.count > 0 { r.bestPixelsPerFoot[0] = 0 }
                if r.bestPixelsPerFoot.count > 1 { r.bestPixelsPerFoot[1] = 0 }
                ir.putCell(ix: ix, iy: iy, r)
            }
        }
    }

    /// Infers the sensor mode of a legacy grid/archive: IR when only IR observations were recorded.
    public func inferredSensorMode() -> CoverageSensorMode {
        let all = snapshotCells()
        let visible = all.contains { max(Self.ppf($0.2, 0), Self.ppf($0.2, 1)) > 0 }
        let hasIR = all.contains { Self.ppf($0.2, 2) > 0 }
        return hasIR && !visible ? .ir : .visual
    }

    /// Replaces the grid contents from another grid's snapshot (used by tests and loading).
    public func snapshotCells() -> [(Int, Int, MapCoverageCell)] {
        lock.lock(); defer { lock.unlock() }
        return cells.map { k, v in let (x, y) = Self.index(k); return (x, y, v) }
    }
}

/// File naming: one coverage file per incident, in the same folder area as clues.
public enum MapCoverageStore {
    public static func fileName(incidentID: String) -> String { fileName(incidentID: incidentID, mode: .visual) }

    /// Visual keeps the legacy file name so older incident files load as Visual (split if mixed).
    public static func fileName(incidentID: String, mode: CoverageSensorMode) -> String {
        let safe = String(incidentID.map { $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" ? $0 : "_" })
        return "coverage-\(safe.isEmpty ? "default" : safe)\(mode == .ir ? "-ir" : "").json"
    }

    public static func irFileExists(in directory: URL, incidentID: String) -> Bool {
        FileManager.default.fileExists(atPath: directory.appendingPathComponent(fileName(incidentID: incidentID, mode: .ir)).path)
    }

    public static func save(_ grid: MapCoverageGrid, to directory: URL, incidentID: String, mode: CoverageSensorMode) throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try grid.encoded().write(to: directory.appendingPathComponent(fileName(incidentID: incidentID, mode: mode)), options: .atomic)
    }

    /// Loads both sensor grids for an incident. Without an IR file, a legacy mixed file is split by sensor.
    @discardableResult
    public static func loadModes(visual: MapCoverageGrid, ir: MapCoverageGrid, from directory: URL, incidentID: String) throws -> Bool {
        visual.reset(); ir.reset()
        for m in CoverageSensorMode.allCases { MapCoverageStorageLifecycle.unarchiveLiveFile(directory: directory, incidentID: incidentID, mode: m) }
        let visualURL = directory.appendingPathComponent(fileName(incidentID: incidentID, mode: .visual))
        let hadVisual = FileManager.default.fileExists(atPath: visualURL.path)
        if hadVisual { try visual.load(Data(contentsOf: visualURL)) }
        if irFileExists(in: directory, incidentID: incidentID) {
            try ir.load(Data(contentsOf: directory.appendingPathComponent(fileName(incidentID: incidentID, mode: .ir))))
        } else if hadVisual {
            let mixed = MapCoverageGrid()
            mixed.copyFrom(visual)
            mixed.splitLegacy(visual: visual, ir: ir)
        }
        return hadVisual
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
    /// Dark forest green at full darkening (green depth 1).
    public static let darkGreen = (r: 0.0, g: 0.36, b: 0.06)
    /// Alpha added at full darkening so darker green reads clearly.
    public static let darkGreenAlphaBoost = 0.25

    public static func rgba(pixelsPerFoot: Double, required: Double, alpha: Double = 0.45)
        -> (r: Double, g: Double, b: Double, a: Double) {
        rgba(pixelsPerFoot: pixelsPerFoot, required: required, alpha: alpha, greenDepth: 0)
    }

    /// As `rgba(pixelsPerFoot:required:alpha:)`; `greenDepth` 0..1 darkens a green cell (ratio >= 1) toward dark forest green.
    public static func rgba(pixelsPerFoot: Double, required: Double, alpha: Double, greenDepth: Double)
        -> (r: Double, g: Double, b: Double, a: Double) {
        guard pixelsPerFoot > 0, required > 0 else { return (0, 0, 0, 0) }
        let t = min(1, pixelsPerFoot / required)          // 0 red .. 1 green
        // red -> orange -> yellow -> green
        var r = t < 0.5 ? 1.0 : 1.0 - (t - 0.5) * 2 * 0.8
        var g = t < 0.5 ? t * 2 * 0.85 : 0.85
        var b = 0.1
        var a = alpha
        if t >= 1, greenDepth > 0 {
            let d = min(1, greenDepth)
            r += (darkGreen.r - r) * d
            g += (darkGreen.g - g) * d
            b += (darkGreen.b - b) * d
            a = min(1.0, alpha + darkGreenAlphaBoost * d)
        }
        return (r, g, b, a)
    }
}

/// Brush: the lower part of the camera footprint on the ground, from the View Depth line (left edge to
/// right edge, MapCoverageSettings.viewDepth, default 75%) down to the bottom edge, using the same camera
/// basis and flat-ground ray intersection as the camera footprint polygon (image y = -1 is the near/bottom
/// edge). The area swept between the previous painted part and the current one is painted too, so fast
/// flight leaves no gaps.
public final class MapCoverageBrush: @unchecked Sendable {
    struct Quad {
        var centreLeft: (Double, Double)
        var centreRight: (Double, Double)
        var bottomRight: (Double, Double)
        var bottomLeft: (Double, Double)
        var timeMs: Int64
        var corners: [(Double, Double)] { [centreLeft, centreRight, bottomRight, bottomLeft] }
    }
    private var previous: [String: Quad] = [:]
    public var samplesAcross = 9
    /// A gap longer than this, or a jump, starts a new strip.
    public var maxGapMs: Int64 = 5_000
    public var maxJumpMeters = 300.0
    /// Rays that do not reach the ground within this range end here, as the footprint polygon does.
    public var maxRangeMeters = 3000.0
    /// True when the last painted sample could not be joined to the previous one (gap or jump).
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
        let d = rayDirection(s, sx: sx, sy: sy)
        guard d.2 < -1e-6 else { return nil }
        let slant = agl / -d.2
        guard slant <= maxRange else { return nil }
        return (d.0 * slant, d.1 * slant, slant)
    }

    /// Unit view ray at image position (sx, sy): east, north, up.
    static func rayDirection(_ s: MapCoverageSample, sx: Double, sy: Double) -> (Double, Double, Double) {
        let rad = Double.pi / 180
        let yaw = s.headingDegrees * rad, pitch = s.pitchDegrees * rad
        let fx = sin(yaw) * cos(pitch), fy = cos(yaw) * cos(pitch), fz = sin(pitch)
        let rx = cos(yaw), ry = -sin(yaw)
        let ux = -sin(yaw) * sin(pitch), uy = -cos(yaw) * sin(pitch), uz = cos(pitch)
        let h = tan(s.horizontalFovDegrees * rad / 2)
        let vf = s.verticalFovDegrees
        let vfov = (vf.isFinite && vf > 0 && vf < 180) ? vf : 0
        let v = tan(vfov * rad / 2)
        let x = sx * h, y = sy * v
        var dx = fx + rx * x + ux * y, dy = fy + ry * x + uy * y, dz = fz + uz * y
        let n = (dx * dx + dy * dy + dz * dz).squareRoot()
        dx /= n; dy /= n; dz /= n
        return (dx, dy, dz)
    }

    /// Ground point of the View Depth line at image x `sx`, east/north metres from the aircraft. The
    /// centreline keeps the former behaviour exactly: no ground hit within maxRange skips the sample. A
    /// View Depth line above the centreline that misses the ground (or lies beyond maxRange) is lowered
    /// until its ray hits, and finally falls back to the bottom-edge rule, so the sample still paints.
    private func farEdgePoint(_ s: MapCoverageSample, sx: Double, depthY: Double) -> (Double, Double)? {
        if let hit = Self.groundHit(s, sx: sx, sy: depthY, maxRange: maxRangeMeters) { return (hit.east, hit.north) }
        if depthY <= 0 { return nil }
        var y = depthY - 0.05
        while y > -1 {
            if let h = Self.groundHit(s, sx: sx, sy: y, maxRange: maxRangeMeters) { return (h.east, h.north) }
            y -= 0.05
        }
        return bottomPoint(s, sx: sx)
    }

    /// Ground point of a bottom-edge ray, east/north metres from the aircraft. Past nadir the bottom ray
    /// lands behind the aircraft and is used as is. A ray that misses the ground within maxRange ends at
    /// maxRange along its ground direction, like the footprint polygon.
    private func bottomPoint(_ s: MapCoverageSample, sx: Double) -> (Double, Double) {
        if let hit = Self.groundHit(s, sx: sx, sy: -1, maxRange: maxRangeMeters) { return (hit.east, hit.north) }
        let d = Self.rayDirection(s, sx: sx, sy: -1)
        let horiz = hypot(d.0, d.1)
        let (ex, ny): (Double, Double)
        if horiz > 1e-8 {
            (ex, ny) = (d.0 / horiz, d.1 / horiz)
        } else {
            let yaw = s.headingDegrees * .pi / 180
            (ex, ny) = (sin(yaw), cos(yaw))
        }
        return (ex * maxRangeMeters, ny * maxRangeMeters)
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
        let depthY = MapCoverageSettings.viewDepthImageY(settings.viewDepth)
        guard let l = farEdgePoint(s, sx: -1, depthY: depthY),
              let r = farEdgePoint(s, sx: 1, depthY: depthY) else {
            lock.lock(); previous[key] = nil; lock.unlock()
            return .invalidSample
        }
        grid.setOriginIfNeeded(latitude: s.latitude, longitude: s.longitude)
        let (ax, ay) = grid.localXY(latitude: s.latitude, longitude: s.longitude)
        let bl = bottomPoint(s, sx: -1), br = bottomPoint(s, sx: 1)
        let quad = Quad(centreLeft: (ax + l.0, ay + l.1), centreRight: (ax + r.0, ay + r.1),
                        bottomRight: (ax + br.0, ay + br.1), bottomLeft: (ax + bl.0, ay + bl.1), timeMs: s.timeMs)
        lock.lock()
        let prev = previous[key]
        previous[key] = quad
        lock.unlock()

        if let c = Self.groundHit(s, sx: 0, sy: 0) {
            lastCentrePixelsPerFoot = Self.pixelsPerFoot(slantMeters: c.slant, horizontalFovDegrees: s.horizontalFovDegrees,
                                                         imageWidthPixels: s.imageWidthPixels)
        } else {
            lastCentrePixelsPerFoot = 0
        }
        let size = grid.cellSizeMeters
        // The current painted part (bottom edge up to the View Depth line) is always painted.
        let current = quad.corners
        var polygons: [[(Double, Double)]] = [current]
        var broke = false
        var joined = false
        if let p = prev, s.timeMs - p.timeMs <= maxGapMs, s.timeMs >= p.timeMs,
           hypot(quad.centreLeft.0 - p.centreLeft.0, quad.centreLeft.1 - p.centreLeft.1) <= maxJumpMeters {
            // Swept area: convex hull of the previous and current painted parts.
            polygons.append(Self.convexHull(p.corners + current))
            joined = true
        } else if prev != nil {
            broke = true
        }
        lastStripBroken = broke
        // Frame interval credited as dwell. The first sample of a strip has no known interval (credited later,
        // see recordPass); an interval over maxDwellStepMs is a stream pause and adds no dwell.
        let rawDt = (prev != nil && s.timeMs >= prev!.timeMs) ? Double(s.timeMs - prev!.timeMs) : 0
        let dt = rawDt > maxDwellStepMs ? 0 : rawDt
        let unknownInterval = prev == nil
        // Current frame: each cell gets this frame's interval.
        let paintedNow = paint(polygon: current, cellSize: size, grid: grid, sample: s, aircraft: (ax, ay),
                               dwellMs: dt, unknownInterval: unknownInterval, skip: nil)
        if joined, polygons.count > 1, let p = prev {
            // Swept gap only: cells the footprint crossed between frames get the time it took to cross one cell.
            let moved = hypot(quad.centreLeft.0 - p.centreLeft.0, quad.centreLeft.1 - p.centreLeft.1)
            let transit = moved > 1e-6 ? dt * size / moved : dt
            _ = paint(polygon: polygons[1], cellSize: size, grid: grid, sample: s, aircraft: (ax, ay),
                      dwellMs: min(dt, transit), unknownInterval: false, skip: paintedNow)
        }
        return .paint
    }

    /// Frame intervals longer than this are stream pauses and add no dwell.
    public var maxDwellStepMs = 1_000.0

    private func paint(polygon: [(Double, Double)], cellSize: Double, grid: MapCoverageGrid, sample s: MapCoverageSample,
                       aircraft: (Double, Double), dwellMs: Double, unknownInterval: Bool,
                       skip: Set<Int64>?) -> Set<Int64> {
        var painted = Set<Int64>()
        let xs = polygon.map(\.0), ys = polygon.map(\.1)
        let minX = Int(floor(xs.min()! / cellSize)), maxX = Int(floor(xs.max()! / cellSize))
        let minY = Int(floor(ys.min()! / cellSize)), maxY = Int(floor(ys.max()! / cellSize))
        guard (maxX - minX) < 4000, (maxY - minY) < 4000 else { return painted }
        let degenerate = polygon.count < 3 || Self.polygonArea(polygon) < cellSize * cellSize * 0.01
        for ix in minX...maxX {
            for iy in minY...maxY {
                let cx = (Double(ix) + 0.5) * cellSize, cy = (Double(iy) + 0.5) * cellSize
                let tol = cellSize * 0.5
                var nearEdge = false
                for i in 0..<polygon.count where Self.distanceToSegment(cx, cy, polygon[i], polygon[(i + 1) % polygon.count]) <= tol {
                    nearEdge = true
                    break
                }
                let inside = nearEdge || (!degenerate && Self.pointInPolygon(cx, cy, polygon))
                guard inside else { continue }
                let ck = (Int64(ix) << 32) ^ (Int64(iy) & 0xffffffff)
                if let skip, skip.contains(ck) { continue }
                painted.insert(ck)
                // Resolution from the slant range to this cell: nearer cells (toward the bottom edge) score higher.
                let ground = hypot(cx - aircraft.0, cy - aircraft.1)
                let slant = hypot(ground, s.aglMeters ?? 0)
                let ppf = Self.pixelsPerFoot(slantMeters: slant, horizontalFovDegrees: s.horizontalFovDegrees,
                                             imageWidthPixels: s.imageWidthPixels)
                grid.observe(ix: ix, iy: iy, sensor: s.sensor, pixelsPerFoot: ppf, headingDegrees: s.headingDegrees,
                             sensorPackage: s.sensorPackage, pilot: s.pilot, drone: s.drone, timeMs: s.timeMs,
                             dwellMs: dwellMs, unknownInterval: unknownInterval)
            }
        }
        return painted
    }

    /// Pixels per foot: image width / ground width at the slant range, converted to feet.
    public static func pixelsPerFoot(slantMeters: Double, horizontalFovDegrees: Double, imageWidthPixels: Double) -> Double {
        if CoreFlags.mapCoverage, let rust = R2cNative.coveragePixelsPerFoot(slantM: slantMeters, hfovDeg: horizontalFovDegrees, imageWidthPx: imageWidthPixels) {
            return rust
        }
        let widthMeters = 2 * slantMeters * tan(horizontalFovDegrees * .pi / 360)
        guard widthMeters > 0, imageWidthPixels > 0 else { return 0 }
        return imageWidthPixels / widthMeters * 0.3048
    }

    static func polygonArea(_ p: [(Double, Double)]) -> Double {
        var a = 0.0
        for i in 0..<p.count {
            let (x1, y1) = p[i], (x2, y2) = p[(i + 1) % p.count]
            a += x1 * y2 - x2 * y1
        }
        return abs(a) / 2
    }

    /// Andrew's monotone chain convex hull.
    static func convexHull(_ points: [(Double, Double)]) -> [(Double, Double)] {
        var seen = Set<String>()
        let pts = points.filter { seen.insert("\($0.0),\($0.1)").inserted }
            .sorted { $0.0 != $1.0 ? $0.0 < $1.0 : $0.1 < $1.1 }
        if pts.count < 3 { return pts }
        func cross(_ o: (Double, Double), _ a: (Double, Double), _ b: (Double, Double)) -> Double {
            (a.0 - o.0) * (b.1 - o.1) - (a.1 - o.1) * (b.0 - o.0)
        }
        var lower: [(Double, Double)] = []
        for p in pts {
            while lower.count >= 2, cross(lower[lower.count - 2], lower[lower.count - 1], p) <= 0 { lower.removeLast() }
            lower.append(p)
        }
        var upper: [(Double, Double)] = []
        for p in pts.reversed() {
            while upper.count >= 2, cross(upper[upper.count - 2], upper[upper.count - 1], p) <= 0 { upper.removeLast() }
            upper.append(p)
        }
        return Array(lower.dropLast()) + Array(upper.dropLast())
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

/// SAR cumulative probability of detection across distinct passes.
public enum MapCoveragePod {
    public static let floorRatio = 0.25
    public static let redBelow = 0.45
    public static let orangeBelow = 0.675
    public static let greenFrom = 0.88

    public static func passPod(_ pxPerFoot: Double, target: Double) -> Double {
        guard target > 0, pxPerFoot > 0 else { return 0 }
        let r = pxPerFoot / target
        if r < floorRatio { return 0 }
        return min(0.95, 0.90 * r)
    }

    public static func cumulative(_ passes: [Double], target: Double) -> Double {
        var miss = 1.0
        for p in passes { miss *= 1.0 - passPod(p, target: target) }
        return 1.0 - miss
    }

    // MARK: Dwell-time scoring
    /// Passes with less dwell than this score nothing (brief whip-pans / blur).
    public static let minScoredDwellSeconds = 0.2
    /// passPod at exactly the target resolution (0.90), the reference for "full resolution".
    public static let fullResPod = 0.90

    /// Dwell (s) below which a scored pass is capped in the Orange band: minDwell / 3, at least 0.2 s.
    public static func orangeCutoffSeconds(_ minDwellSeconds: Double) -> Double {
        max(minScoredDwellSeconds, MapCoverageSettings.clampMinDwell(minDwellSeconds) / 3.0)
    }

    /// POD of one pass combining resolution and dwell. `dwellMs` nil = legacy pass (full 1x dwell credit).
    /// dwell < 0.2 s: 0. Below the orange cutoff: capped in the Orange band. Below Min Dwell: scaled through
    /// the Yellow band. At or above Min Dwell: the plain resolution POD.
    public static func dwellPassPod(_ pxPerFoot: Double, target: Double, dwellMs: Double?, minDwellSeconds: Double) -> Double {
        let res = passPod(pxPerFoot, target: target)
        guard let dms = dwellMs else { return res }
        let d = dms / 1000.0
        if !(d >= minScoredDwellSeconds) { return 0 }
        let md = MapCoverageSettings.clampMinDwell(minDwellSeconds)
        if d >= md { return res }
        if !(res > 0) { return 0 }
        let resFrac = min(1.0, res / fullResPod)
        let cut = orangeCutoffSeconds(md)
        if d < cut { return min(res, orangeBelow - 1e-6) * resFrac }
        let t = md > cut ? (d - cut) / (md - cut) : 1.0
        let yellow = orangeBelow + t * (greenFrom - orangeBelow)
        return min(res, yellow * resFrac)
    }

    /// Cumulative POD across passes, each pass combining its resolution and dwell.
    public static func cumulativeDwell(_ passes: [(peak: Double, dwellMs: Double?)], target: Double, minDwellSeconds: Double) -> Double {
        var miss = 1.0
        for p in passes { miss *= 1.0 - dwellPassPod(p.peak, target: target, dwellMs: p.dwellMs, minDwellSeconds: minDwellSeconds) }
        return 1.0 - miss
    }

    /// True when the cell was observed with dwell tracking but no pass reached 0.2 s of dwell (and no legacy
    /// pass): the cell is not scored and stays transparent.
    public static func dwellUnscored(_ passes: [(peak: Double, dwellMs: Double?)]) -> Bool {
        !passes.isEmpty && passes.allSatisfy { p in
            guard let d = p.dwellMs else { return false }
            return d / 1000.0 < minScoredDwellSeconds
        }
    }

    /// Total dwell (s) across qualifying passes (dwell >= 0.2 s; legacy passes count as 1x Min Dwell), used for
    /// green darkening.
    public static func qualifyingDwellSeconds(_ passes: [(peak: Double, dwellMs: Double?)], minDwellSeconds: Double) -> Double {
        let md = MapCoverageSettings.clampMinDwell(minDwellSeconds)
        var sum = 0.0
        for p in passes {
            guard let d = p.dwellMs else { sum += md; continue }
            if d / 1000.0 >= minScoredDwellSeconds { sum += d / 1000.0 }
        }
        return sum
    }

    /// Green darkening 0..1: 0 at 1x Min Dwell total qualifying dwell, 1 at 2x and beyond.
    public static func greenDepth(pod: Double, passes: [(peak: Double, dwellMs: Double?)], minDwellSeconds: Double) -> Double {
        guard pod >= greenFrom else { return 0 }
        // Legacy cells (no dwell recorded on any pass) render exactly as before: standard green.
        if !passes.contains(where: { $0.dwellMs != nil }) { return 0 }
        let md = MapCoverageSettings.clampMinDwell(minDwellSeconds)
        return max(0, min(1, (qualifyingDwellSeconds(passes, minDwellSeconds: md) - md) / md))
    }

    /// Maps POD onto the existing single-pass colour ratio scale (0.5 / 0.75 / 1.0 band edges).
    public static func colorRatio(_ pod: Double) -> Double {
        if !(pod > 0) { return 0 }
        if pod < redBelow { return pod / redBelow * 0.5 }
        if pod < orangeBelow { return 0.5 + (pod - redBelow) / (orangeBelow - redBelow) * 0.25 }
        if pod < greenFrom { return 0.75 + (pod - orangeBelow) / (greenFrom - orangeBelow) * 0.25 }
        return 1.0 + (pod - greenFrom)
    }
}

/// Direction of a single-direction cell, for the faint live-map arrow.
///
/// Sectors are bucketed by observe() as floor(heading / 22.5) on the camera azimuth, degrees clockwise
/// from true north (0 = north, 90 = east). Sector i is represented by its midpoint i * 22.5 + 11.25.
/// Returns the circular mean azimuth in [0, 360), or nil when the mask is empty or already bidirectional
/// (two sectors >= 135 degrees apart).
public enum MapCoverageDirection {
    public static func singleDirectionAzimuthDeg(directionMask: UInt16) -> Double? {
        let set = (0..<16).filter { directionMask & (1 << UInt16($0)) != 0 }
        if set.isEmpty { return nil }
        for a in set { for b in set where b > a {
            let d = Double(b - a) * 22.5
            if min(d, 360 - d) >= 135 { return nil }
        } }
        var sx = 0.0, sy = 0.0
        for i in set {
            let mid = (Double(i) * 22.5 + 11.25) * .pi / 180
            sx += sin(mid); sy += cos(mid)
        }
        if hypot(sx, sy) < 1e-9 { return nil }
        let deg = atan2(sx, sy) * 180 / .pi
        return (deg.truncatingRemainder(dividingBy: 360) + 360).truncatingRemainder(dividingBy: 360)
    }
}
