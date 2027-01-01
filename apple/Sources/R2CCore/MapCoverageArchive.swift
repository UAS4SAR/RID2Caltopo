import Foundation
import zlib

// Pure-Swift classic RGBA GeoTIFF writer (EPSG:3857 Web Mercator, Deflate compression) + per-incident
// archive store + publish request model for map coverage.
// Swift twin of app/src/main/java/org/ncssar/rid2caltopo/coverage/MapCoverageArchive.kt.
// Contains coverage shading only: unsearched pixels are fully transparent; no labels or artifacts.
// No coordinates are logged.

public enum MapCoverageArchiveError: Error, LocalizedError {
    case emptyCoverage
    case invalidCellSize
    case compressionFailed
    case missingGeoTiff

    public var errorDescription: String? {
        switch self {
        case .emptyCoverage: return "No coverage cells to archive or export."
        case .invalidCellSize: return "Invalid coverage cell size."
        case .compressionFailed: return "Failed to compress GeoTIFF strip."
        case .missingGeoTiff: return "Archived GeoTIFF file is missing."
        }
    }
}

public enum MapCoverageGeoTiff {
    public static let epsgWebMercator = 3857
    public static let maxDimension = 8192
    public static let rowsPerStrip = 64
    public static let singleDirectionAlpha = 0.27
    private static let earthRadius = 6378137.0
    private static let maxMercatorLat = 85.05112878

    public struct EncodedGeoTiff: Sendable {
        public let data: Data
        public let width: Int
        public let height: Int
        public let pixelScaleMeters: Double
        public let minMercX: Double
        public let minMercY: Double
        public let maxMercX: Double
        public let maxMercY: Double
        public let cellCount: Int
    }

    static func lonToMercX(_ lonDeg: Double) -> Double {
        if CoreFlags.mapCoverage, let rust = R2cNative.coverageLonToMercX(lonDeg) { return rust }
        return earthRadius * lonDeg * .pi / 180.0
    }

    static func latToMercY(_ latDeg: Double) -> Double {
        if CoreFlags.mapCoverage, let rust = R2cNative.coverageLatToMercY(latDeg) { return rust }
        let clamped = max(-maxMercatorLat, min(maxMercatorLat, latDeg))
        return earthRadius * log(tan(.pi / 4.0 + (clamped * .pi / 180.0) / 2.0))
    }

    private static func rustShade(_ cell: MapCoverageCell, settings: MapCoverageSettings) -> (shaded: Bool, ratio: Double, r: UInt8, g: UInt8, b: UInt8, a: UInt8)? {
        guard CoreFlags.mapCoverage else { return nil }
        let passes = cell.scoringPassDwells().map { ($0.peak, $0.dwellMs) }
        return R2cNative.coverageCellShade(
            visiblePpf: max(cell.bestPixelsPerFoot[0], cell.bestPixelsPerFoot[1]),
            irPpf: cell.bestPixelsPerFoot[2],
            requiredPpf: settings.requiredPixelsPerFoot,
            requiredIrPpf: settings.requiredIRPixelsPerFoot,
            minDwellSeconds: settings.minDwellSeconds,
            bidirectional: settings.bidirectional,
            bidirectionalCovered: cell.bidirectionalCovered,
            passes: passes
        )
    }

    /// Computes straight RGBA bytes (0...255) for one cell, or nil when unsearched.
    public static func cellRgbaBytes(_ cell: MapCoverageCell, settings: MapCoverageSettings) -> (UInt8, UInt8, UInt8, UInt8)? {
        if let shade = rustShade(cell, settings: settings) {
            return shade.shaded ? (shade.r, shade.g, shade.b, shade.a) : nil
        }
        let visible = max(cell.bestPixelsPerFoot[0], cell.bestPixelsPerFoot[1])
        let ir = cell.bestPixelsPerFoot[2]
        let vRatio = settings.requiredPixelsPerFoot > 0 ? visible / settings.requiredPixelsPerFoot : 0
        let irRatio = settings.requiredIRPixelsPerFoot > 0 ? ir / settings.requiredIRPixelsPerFoot : 0
        guard max(vRatio, irRatio) > 0 else { return nil }
        let passes = cell.scoringPassDwells()
        let md = settings.minDwellSeconds
        let pod = max(visible > 0 ? MapCoveragePod.cumulativeDwell(passes, target: settings.requiredPixelsPerFoot, minDwellSeconds: md) : 0,
                      ir > 0 ? MapCoveragePod.cumulativeDwell(passes, target: settings.requiredIRPixelsPerFoot, minDwellSeconds: md) : 0)
        let scored = MapCoveragePod.colorRatio(pod)
        // Seen only in passes shorter than 0.2 s of dwell: not scored, transparent.
        if !(scored > 0), MapCoveragePod.dwellUnscored(passes) { return nil }
        let ratio = scored > 0 ? scored : 0.01
        let greenDepth = MapCoveragePod.greenDepth(pod: pod, passes: passes, minDwellSeconds: md)
        let maxAlpha = (settings.bidirectional && !cell.bidirectionalCovered)
            ? singleDirectionAlpha
            : 0.45
        let minAlpha = min(MapCoverageController.minShadingAlpha, maxAlpha)
        let alpha = minAlpha + (maxAlpha - minAlpha) * min(1.0, ratio)
        let c = MapCoverageColor.rgba(pixelsPerFoot: ratio, required: 1, alpha: alpha, greenDepth: greenDepth)
        func ch(_ v: Double) -> UInt8 { UInt8(max(0, min(255, Int(v * 255.0)))) }
        return (ch(c.r), ch(c.g), ch(c.b), ch(c.a))
    }

    /// Colour ratio of a shaded cell (same scale as the live overlay: green starts at 1.0), or nil when unshaded.
    public static func cellColorRatio(_ cell: MapCoverageCell, settings: MapCoverageSettings) -> Double? {
        if let shade = rustShade(cell, settings: settings) { return shade.shaded ? shade.ratio : nil }
        let visible = max(cell.bestPixelsPerFoot[0], cell.bestPixelsPerFoot[1])
        let ir = cell.bestPixelsPerFoot[2]
        let vRatio = settings.requiredPixelsPerFoot > 0 ? visible / settings.requiredPixelsPerFoot : 0
        let irRatio = settings.requiredIRPixelsPerFoot > 0 ? ir / settings.requiredIRPixelsPerFoot : 0
        guard max(vRatio, irRatio) > 0 else { return nil }
        let passes = cell.scoringPassDwells()
        let md = settings.minDwellSeconds
        let pod = max(visible > 0 ? MapCoveragePod.cumulativeDwell(passes, target: settings.requiredPixelsPerFoot, minDwellSeconds: md) : 0,
                      ir > 0 ? MapCoveragePod.cumulativeDwell(passes, target: settings.requiredIRPixelsPerFoot, minDwellSeconds: md) : 0)
        let scored = MapCoveragePod.colorRatio(pod)
        if !(scored > 0), MapCoveragePod.dwellUnscored(passes) { return nil }
        return scored > 0 ? scored : 0.01
    }

    /// True when `grid` has at least one shaded cell at or above the green threshold (kept in GeoTIFFs).
    public static func hasGreenCells(_ grid: MapCoverageGrid, settings: MapCoverageSettings) -> Bool {
        grid.snapshotCells().contains { (cellColorRatio($0.2, settings: settings) ?? 0) >= exportMinRatio }
    }

    /// GeoTIFFs (Map Sheets and exports) keep only cells at or above the green threshold.
    public static let exportMinRatio = 1.0

    /// Encodes the coverage grid into a classic little-endian RGBA Deflate GeoTIFF in EPSG:3857.
    public static func encode(
        grid: MapCoverageGrid,
        settings: MapCoverageSettings,
        description: String = "R2C map coverage",
        metadata: MapCoverageTiffMetadata? = nil,
        legend: MapCoverageLegendInfo? = nil
    ) throws -> EncodedGeoTiff {
        let snapshot = grid.snapshotCells()
        guard grid.hasOrigin, !snapshot.isEmpty else { throw MapCoverageArchiveError.emptyCoverage }
        let size = grid.cellSizeMeters
        guard size > 0, size.isFinite else { throw MapCoverageArchiveError.invalidCellSize }

        let rad = Double.pi / 180.0
        let latScale = earthRadius * rad
        let cosOrigin = max(1e-6, cos(grid.originLatitude * rad))
        let lonScale = earthRadius * rad * cosOrigin

        func cellMercBounds(_ ix: Int, _ iy: Int) -> (Double, Double, Double, Double) {
            let x0 = Double(ix) * size
            let y0 = Double(iy) * size
            let latS = grid.originLatitude + y0 / latScale
            let latN = grid.originLatitude + (y0 + size) / latScale
            let lonW = grid.originLongitude + x0 / lonScale
            let lonE = grid.originLongitude + (x0 + size) / lonScale
            return (lonToMercX(lonW), latToMercY(latS), lonToMercX(lonE), latToMercY(latN))
        }

        var minMx = Double.infinity
        var minMy = Double.infinity
        var maxMx = -Double.infinity
        var maxMy = -Double.infinity
        var shaded: [((Double, Double, Double, Double), (UInt8, UInt8, UInt8, UInt8))] = []
        shaded.reserveCapacity(snapshot.count)
        var subThresholdCount = 0

        for (ix, iy, cell) in snapshot {
            guard let rgba = cellRgbaBytes(cell, settings: settings) else { continue }
            guard let ratio = cellColorRatio(cell, settings: settings) else { continue }
            if ratio < exportMinRatio {
                subThresholdCount += 1
                continue
            }
            let b = cellMercBounds(ix, iy)
            if b.0 < minMx { minMx = b.0 }
            if b.1 < minMy { minMy = b.1 }
            if b.2 > maxMx { maxMx = b.2 }
            if b.3 > maxMy { maxMy = b.3 }
            shaded.append((b, rgba))
        }
        if shaded.isEmpty, subThresholdCount > 0 {
            // Only red/orange/yellow cells: still write a valid, fully transparent GeoTIFF (legend included when
            // requested) so archiving an in-progress search succeeds; it is fully transparent, so nothing shows.
            minMx = 0.0; minMy = 0.0; maxMx = size / cosOrigin; maxMy = size / cosOrigin
            shaded.append(((minMx, minMy, maxMx, maxMy), (0, 0, 0, 0)))
        }
        guard !shaded.isEmpty else { throw MapCoverageArchiveError.emptyCoverage }

        var pixelScale = size / cosOrigin
        let spanX = max(pixelScale, maxMx - minMx)
        let spanY = max(pixelScale, maxMy - minMy)
        var width = max(1, Int(ceil(spanX / pixelScale)))
        var height = max(1, Int(ceil(spanY / pixelScale)))
        if width > maxDimension || height > maxDimension {
            let factor = max(Double(width) / Double(maxDimension), Double(height) / Double(maxDimension))
            pixelScale *= factor
            width = max(1, min(maxDimension, Int(ceil(spanX / pixelScale))))
            height = max(1, min(maxDimension, Int(ceil(spanY / pixelScale))))
        }

        let originMx = minMx
        let originMy = maxMy
        var pixels = [UInt8](repeating: 0, count: width * height * 4)

        for (b, rgba) in shaded {
            let px0 = max(0, min(width - 1, Int(floor((b.0 - originMx) / pixelScale))))
            let px1 = max(px0, min(width - 1, Int(ceil((b.2 - originMx) / pixelScale)) - 1))
            let py0 = max(0, min(height - 1, Int(floor((originMy - b.3) / pixelScale))))
            let py1 = max(py0, min(height - 1, Int(ceil((originMy - b.1) / pixelScale)) - 1))
            for py in py0...py1 {
                let rowOff = py * width * 4
                for px in px0...px1 {
                    let o = rowOff + px * 4
                    pixels[o] = rgba.0
                    pixels[o + 1] = rgba.1
                    pixels[o + 2] = rgba.2
                    pixels[o + 3] = rgba.3
                }
            }
        }

        var outPixels = pixels
        var outWidth = width
        var outHeight = height
        var outScale = pixelScale
        if let legend {
            let cellPx = MapCoverageLegend.chooseCellPx(gridW: width, gridH: height, maxDim: maxDimension)
            let composed = MapCoverageLegend.compose(src: pixels, gridW: width, gridH: height, cellPx: cellPx, info: legend, maxDim: maxDimension)
            outPixels = composed.pixels
            outWidth = composed.width
            outHeight = composed.height
            outScale = pixelScale / Double(cellPx)
        }

        let tiffData = try buildClassicRgbaGeoTiff(
            pixels: outPixels,
            width: outWidth,
            height: outHeight,
            pixelScaleMeters: outScale,
            originMercX: originMx,
            originMercY: originMy,
            description: description,
            metadata: metadata
        )
        return EncodedGeoTiff(
            data: tiffData,
            width: outWidth,
            height: outHeight,
            pixelScaleMeters: outScale,
            minMercX: originMx,
            minMercY: originMy - Double(outHeight) * outScale,
            maxMercX: originMx + Double(outWidth) * outScale,
            maxMercY: originMy,
            cellCount: shaded.count
        )
    }

    public static func write(_ encoded: EncodedGeoTiff, to url: URL) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try encoded.data.write(to: url, options: .atomic)
    }

    private static func deflate(_ input: UnsafeBufferPointer<UInt8>) throws -> Data {
        var length = compressBound(uLong(input.count))
        var output = Data(count: Int(length))
        let status = output.withUnsafeMutableBytes { dst -> Int32 in
            compress2(
                dst.bindMemory(to: UInt8.self).baseAddress!,
                &length,
                input.baseAddress!,
                uLong(input.count),
                Z_DEFAULT_COMPRESSION
            )
        }
        guard status == Z_OK else { throw MapCoverageArchiveError.compressionFailed }
        output.count = Int(length)
        return output
    }

    private static func buildClassicRgbaGeoTiff(
        pixels: [UInt8],
        width: Int,
        height: Int,
        pixelScaleMeters: Double,
        originMercX: Double,
        originMercY: Double,
        description: String?,
        metadata: MapCoverageTiffMetadata? = nil
    ) throws -> Data {
        let rps = max(1, min(rowsPerStrip, height))
        let stripCount = (height + rps - 1) / rps
        let rowBytes = width * 4
        var compressedStrips: [Data] = []
        compressedStrips.reserveCapacity(stripCount)
        try pixels.withUnsafeBufferPointer { buf in
            for s in 0..<stripCount {
                let startRow = s * rps
                let rows = min(rps, height - startRow)
                let slice = UnsafeBufferPointer(rebasing: buf[(startRow * rowBytes)..<((startRow + rows) * rowBytes)])
                compressedStrips.append(try deflate(slice))
            }
        }

        func shorts(_ v: [UInt16]) -> Data {
            var d = Data(capacity: v.count * 2)
            for x in v { d.appendLE(x) }
            return d
        }
        func longs(_ v: [UInt32]) -> Data {
            var d = Data(capacity: v.count * 4)
            for x in v { d.appendLE(x) }
            return d
        }
        func doubles(_ v: [Double]) -> Data {
            var d = Data(capacity: v.count * 8)
            for x in v { d.appendLE(x.bitPattern) }
            return d
        }

        var entries: [UInt16: (UInt16, Data)] = [:]
        entries[256] = (4, longs([UInt32(width)]))
        entries[257] = (4, longs([UInt32(height)]))
        entries[258] = (3, shorts([8, 8, 8, 8]))
        entries[259] = (3, shorts([8]))       // Compression = Deflate (zlib)
        entries[262] = (3, shorts([2]))       // PhotometricInterpretation = RGB
        func asciiTag(_ text: String, maxChars: Int) -> Data {
            let filtered = String(text.unicodeScalars.filter { $0.value >= 32 && $0.value <= 126 }.prefix(maxChars))
            var ascii = Data(filtered.utf8)
            ascii.append(0)
            // Odd-length values get a second NUL so the next value stays word-aligned.
            if ascii.count % 2 != 0 { ascii.append(0) }
            return ascii
        }
        if let desc = metadata?.imageDescription ?? description, !desc.isEmpty {
            entries[270] = (2, asciiTag(desc, maxChars: 900))
        }
        if let m = metadata {
            if !m.software.isEmpty { entries[305] = (2, asciiTag(m.software, maxChars: 100)) }
            if m.dateTimeLocal.utf8.count == 19 { entries[306] = (2, Data(m.dateTimeLocal.utf8) + Data([0])) }
            if !m.artist.isEmpty { entries[315] = (2, asciiTag(m.artist, maxChars: 200)) }
        }
        entries[273] = (4, longs([UInt32](repeating: 0, count: stripCount)))
        entries[274] = (3, shorts([1]))       // Orientation = TopLeft
        entries[277] = (3, shorts([4]))       // SamplesPerPixel = 4
        entries[278] = (4, longs([UInt32(rps)]))
        entries[279] = (4, longs([UInt32](repeating: 0, count: stripCount)))
        entries[284] = (3, shorts([1]))       // PlanarConfiguration = Chunky
        entries[338] = (3, shorts([2]))       // ExtraSamples = Unassociated Alpha
        entries[33550] = (12, doubles([pixelScaleMeters, pixelScaleMeters, 0.0]))
        entries[33922] = (12, doubles([0.0, 0.0, 0.0, originMercX, originMercY, 0.0]))
        entries[34735] = (3, shorts([
            1, 1, 0, 3,
            1024, 0, 1, 1,
            1025, 0, 1, 1,
            3072, 0, 1, UInt16(epsgWebMercator),
        ]))

        let sortedIDs = entries.keys.sorted()
        let ifdBase = 8 + 2 + sortedIDs.count * 12 + 4
        let extraSize = sortedIDs.reduce(0) { acc, id in
            let len = entries[id]!.1.count
            return acc + (len > 4 ? len : 0)
        }
        var dataOffset = ifdBase + extraSize
        if dataOffset % 2 != 0 { dataOffset += 1 }

        var stripOffsets = [UInt32](repeating: 0, count: stripCount)
        var stripCounts = [UInt32](repeating: 0, count: stripCount)
        var cursor = dataOffset
        for i in 0..<stripCount {
            stripOffsets[i] = UInt32(cursor)
            stripCounts[i] = UInt32(compressedStrips[i].count)
            cursor += compressedStrips[i].count
            if cursor % 2 != 0 { cursor += 1 }
        }
        entries[273] = (4, longs(stripOffsets))
        entries[279] = (4, longs(stripCounts))

        var out = Data(capacity: cursor)
        out.append(contentsOf: [0x49, 0x49]) // "II"
        out.appendLE(UInt16(42))
        out.appendLE(UInt32(8))
        out.appendLE(UInt16(sortedIDs.count))

        var extra = Data(capacity: extraSize)
        for id in sortedIDs {
            let (type, data) = entries[id]!
            let unitBytes = (type == 2) ? 1 : (type == 3 ? 2 : (type == 12 ? 8 : 4))
            let count = UInt32(data.count / unitBytes)
            out.appendLE(id)
            out.appendLE(type)
            out.appendLE(count)
            if data.count <= 4 {
                out.append(data)
                if data.count < 4 { out.append(Data(count: 4 - data.count)) }
            } else {
                out.appendLE(UInt32(ifdBase + extra.count))
                extra.append(data)
            }
        }
        out.appendLE(UInt32(0)) // next IFD = 0
        out.append(extra)
        if out.count < dataOffset { out.append(Data(count: dataOffset - out.count)) }

        for i in 0..<stripCount {
            let target = Int(stripOffsets[i])
            if out.count < target { out.append(Data(count: target - out.count)) }
            out.append(compressedStrips[i])
        }
        if out.count < cursor { out.append(Data(count: cursor - out.count)) }
        return out
    }
}

private extension Data {
    mutating func appendLE<T: FixedWidthInteger>(_ value: T) {
        var v = value.littleEndian
        Swift.withUnsafeBytes(of: &v) { append(contentsOf: $0) }
    }
}

/// Standard TIFF metadata written into archived coverage GeoTIFFs. No coordinates.
public struct MapCoverageTiffMetadata: Equatable, Sendable {
    public var imageDescription: String
    public var software: String
    /// TIFF DateTime, "YYYY:MM:DD HH:MM:SS", local time (TIFF convention).
    public var dateTimeLocal: String
    public var artist: String

    public init(imageDescription: String, software: String, dateTimeLocal: String, artist: String) {
        self.imageDescription = imageDescription
        self.software = software
        self.dateTimeLocal = dateTimeLocal
        self.artist = artist
    }
}

public enum MapCoverageTiffTags {
    public static func softwareName(version: String? = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String) -> String {
        let v = (version ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        if CoreFlags.mapCoverage, let rust = R2cNative.coverageSoftwareName(v) { return rust }
        return v.isEmpty ? "RID2Caltopo" : "RID2Caltopo \(v)"
    }

    static func num(_ v: Double) -> String {
        v == v.rounded() ? String(Int(v)) : String(format: "%.1f", v)
    }

    static func local(_ ms: Int64, _ pattern: String, _ zone: TimeZone) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = zone
        f.dateFormat = pattern
        return f.string(from: Date(timeIntervalSince1970: Double(ms) / 1000.0))
    }

    /// Single local timestamp with zone, e.g. "19Dec 9:24 AM PST".
    public static func localStamp(_ ms: Int64, timeZone: TimeZone = .current) -> String {
        let abbrev = timeZone.abbreviation(for: Date(timeIntervalSince1970: Double(ms) / 1000.0)) ?? timeZone.identifier
        return "\(local(ms, "ddMMM h:mm a", timeZone)) \(abbrev)"
    }

    /// Local time range for titles and descriptions, e.g. "19Dec 9:24 AM PST" or "19Dec 9:24\u{2013}9:31 AM PST".
    public static func localRange(startMs: Int64, endMs: Int64, timeZone: TimeZone = .current) -> String {
        let startDay = local(startMs, "ddMMM", timeZone)
        let sameDay = startDay == local(endMs, "ddMMM", timeZone)
        let startPat = (sameDay && local(startMs, "a", timeZone) == local(endMs, "a", timeZone)) ? "h:mm" : "h:mm a"
        let start = "\(startDay) \(local(startMs, startPat, timeZone))"
        let end = sameDay ? local(endMs, "h:mm a", timeZone) : "\(local(endMs, "ddMMM", timeZone)) \(local(endMs, "h:mm a", timeZone))"
        let endDate = Date(timeIntervalSince1970: Double(endMs) / 1000.0)
        let abbrev = timeZone.abbreviation(for: endDate) ?? timeZone.identifier
        return "\(start)\u{2013}\(end) \(abbrev)"
    }

    public static func build(
        droneDesignator: String,
        drones: [String],
        pilots: [String],
        startTimeMs: Int64,
        endTimeMs: Int64,
        cellSizeMeters: Double,
        cellCount: Int,
        settings: MapCoverageSettings,
        imperial: Bool = DisplayUnits.current == .imperial,
        software: String = softwareName(),
        timeZone: TimeZone = .current,
        sensorMode: CoverageSensorMode = .visual
    ) -> MapCoverageTiffMetadata {
        func clean(_ list: [String]) -> [String] {
            var seen = Set<String>()
            return list.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty && seen.insert($0).inserted }
        }
        let droneList = clean([droneDesignator] + drones)
        let pilotList = clean(pilots)
        if CoreFlags.mapCoverage, let rust = R2cNative.coverageTiffDescription(
            drones: droneList,
            pilots: pilotList,
            startStamp: localStamp(startTimeMs, timeZone: timeZone),
            finishStamp: localStamp(endTimeMs, timeZone: timeZone),
            cellSize: MapCoverageUnits.cellSize(cellSizeMeters, imperial: imperial),
            cellCount: cellCount,
            pitchGate: settings.pitchGateDegrees,
            sensorTarget: mapCoverageSensorTargetText(settings, mode: sensorMode, imperial: imperial),
            bidirectional: settings.bidirectional,
            minDwellSeconds: settings.minDwellSeconds
        ) {
            return MapCoverageTiffMetadata(
                imageDescription: rust,
                software: software,
                dateTimeLocal: local(endTimeMs, "yyyy:MM:dd HH:mm:ss", timeZone),
                artist: pilotList.isEmpty ? "RID2Caltopo" : pilotList.joined(separator: ", ")
            )
        }
        var desc = "R2C map coverage. Drone: " + (droneList.isEmpty ? "unknown" : droneList.joined(separator: ", "))
        if !pilotList.isEmpty { desc += ". Pilot: " + pilotList.joined(separator: ", ") }
        desc += ". Start: \(localStamp(startTimeMs, timeZone: timeZone))"
        desc += ". Finish: \(localStamp(endTimeMs, timeZone: timeZone))"
        desc += ". Cell size: \(MapCoverageUnits.cellSize(cellSizeMeters, imperial: imperial)). Cells: \(cellCount)"
        desc += ". Min gimbal pitch: \(num(settings.pitchGateDegrees)) deg"
        desc += ". " + mapCoverageSensorTargetText(settings, mode: sensorMode, imperial: imperial)
        desc += ". Bidirectional: " + (settings.bidirectional ? "on" : "off")
        let mdText = num(MapCoverageSettings.clampMinDwell(settings.minDwellSeconds))
        desc += ". Scoring: Cumulative POD across distinct passes, scaled by dwell time (passes under 0.2 s not scored; full credit at Min Dwell \(mdText) s)"
        desc += ". Color scale: red <50%, orange 50-75%, yellow 75-100%, green >=100%, darkening green from \(mdText) s to \(num(2 * MapCoverageSettings.clampMinDwell(settings.minDwellSeconds))) s total dwell"
        if settings.bidirectional { desc += "; lighter hatched = one direction only" }
        desc += "."
        return MapCoverageTiffMetadata(
            imageDescription: desc,
            software: software,
            dateTimeLocal: local(endTimeMs, "yyyy:MM:dd HH:mm:ss", timeZone),
            artist: pilotList.isEmpty ? "RID2Caltopo" : pilotList.joined(separator: ", ")
        )
    }
}

/// Metadata for one archived coverage snapshot. Associates coverage with its droneDesignator and
/// date/time range so Reset can warn about unarchived work and Restore can list archives per incident.
public struct MapCoverageArchiveEntry: Codable, Equatable, Sendable, Identifiable {
    public var id: String { archiveId }
    public let archiveId: String
    public let incidentId: String
    public let droneDesignator: String
    public let drones: [String]
    public let pilots: [String]
    public let startTimeMs: Int64
    public let endTimeMs: Int64
    public let archivedAtMs: Int64
    public let cellCount: Int
    public let geoTiffFileName: String
    public let gridFileName: String
    public let geoTiffBytes: Int64
    public var publishedAtMs: Int64?
    /// CalTopo MapGeoImage id of this device's coverage sheet, and the map it was published to.
    public var publishedSheetID: String?
    public var publishedMapID: String?
    /// "visual" or "ir"; nil in archives saved before separate Visual/IR coverage (inferred from the grid).
    /// "both" for a combined Visual + IR snapshot.
    public var sensorMode: String?
    /// Combined "Visual + IR" snapshot: IR grid snapshot (`<id>-ir.grid.json.gz`); nil for single-mode archives.
    public var irGridFileName: String? = nil
    public var irGeoTiffFileName: String? = nil
    public var irStartTimeMs: Int64? = nil
    public var irEndTimeMs: Int64? = nil
    public var irDroneDesignator: String? = nil
    public var irCellCount: Int? = nil

    /// True for a combined snapshot holding both Visual and IR grids.
    public var isBoth: Bool { sensorMode == MapCoverageArchiveStore.bothKey && !(irGridFileName ?? "").isEmpty }
}

/// Per-incident archive store under `<cluesDir>/coverage-archives/<safe-incident>/`.
public enum MapCoverageArchiveStore {
    private static func safeName(_ raw: String, fallback: String) -> String {
        let mapped = String(raw.map { ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") ? $0 : "_" })
            .trimmingCharacters(in: CharacterSet(charactersIn: "_"))
        return mapped.isEmpty ? fallback : mapped
    }

    public static func archivesDirectory(cluesDirectory: URL, incidentID: String) -> URL {
        cluesDirectory
            .appendingPathComponent("coverage-archives", isDirectory: true)
            .appendingPathComponent(safeName(incidentID, fallback: "default"), isDirectory: true)
    }

    public static func geoTiffURL(cluesDirectory: URL, entry: MapCoverageArchiveEntry) -> URL {
        archivesDirectory(cluesDirectory: cluesDirectory, incidentID: entry.incidentId)
            .appendingPathComponent(entry.geoTiffFileName)
    }

    public static let bothKey = "both"

    /// Modes a snapshot covers: both for a combined snapshot, otherwise its single mode.
    public static func modes(of entry: MapCoverageArchiveEntry, cluesDirectory: URL) -> [CoverageSensorMode] {
        entry.isBoth ? [.visual, .ir] : [sensorMode(of: entry, cluesDirectory: cluesDirectory)]
    }

    public static func covers(_ entry: MapCoverageArchiveEntry, mode: CoverageSensorMode, cluesDirectory: URL) -> Bool {
        entry.isBoth || sensorMode(of: entry, cluesDirectory: cluesDirectory) == mode
    }

    private struct StateKey: Equatable {
        let mode: String
        let start: Int64
        let end: Int64
        let cells: Int
        let irStart: Int64?
        let irEnd: Int64?
        let irCells: Int?
    }

    private static func stateKey(_ e: MapCoverageArchiveEntry, cluesDirectory: URL) -> StateKey {
        if e.isBoth {
            return StateKey(mode: bothKey, start: e.startTimeMs, end: e.endTimeMs, cells: e.cellCount,
                            irStart: e.irStartTimeMs, irEnd: e.irEndTimeMs, irCells: e.irCellCount)
        }
        return StateKey(mode: sensorMode(of: e, cluesDirectory: cluesDirectory).key, start: e.startTimeMs, end: e.endTimeMs,
                        cells: e.cellCount, irStart: nil, irEnd: nil, irCells: nil)
    }

    private static func deleteEntryFiles(cluesDirectory: URL, entry e: MapCoverageArchiveEntry) {
        let fm = FileManager.default
        let dir = archivesDirectory(cluesDirectory: cluesDirectory, incidentID: e.incidentId)
        try? fm.removeItem(at: metaURL(cluesDirectory: cluesDirectory, entry: e))
        for name in [e.gridFileName, e.geoTiffFileName, e.irGridFileName, e.irGeoTiffFileName].compactMap({ $0 }) where !name.isEmpty {
            try? fm.removeItem(at: dir.appendingPathComponent(name))
            let alt = name.hasSuffix(".gz") ? String(name.dropLast(3)) : name + ".gz"
            try? fm.removeItem(at: dir.appendingPathComponent(alt))
        }
    }

    /// Archive-time deduplication: removes existing archives of this incident with the same coverage state
    /// (mode scope, time range(s) and cell count(s)), so a given coverage state has only one archive on disk.
    /// Returns the removed entry when one was published, so its published marks carry over to the replacement.
    private static func removeSameState(
        cluesDirectory: URL, incidentID: String, mode: String, start: Int64, end: Int64, cells: Int,
        irStart: Int64? = nil, irEnd: Int64? = nil, irCells: Int? = nil
    ) -> MapCoverageArchiveEntry? {
        let key = StateKey(mode: mode, start: start, end: end, cells: cells, irStart: irStart, irEnd: irEnd, irCells: irCells)
        var published: MapCoverageArchiveEntry?
        for e in list(cluesDirectory: cluesDirectory, incidentID: incidentID) where stateKey(e, cluesDirectory: cluesDirectory) == key {
            if published == nil, e.publishedAtMs != nil || e.publishedSheetID != nil { published = e }
            deleteEntryFiles(cluesDirectory: cluesDirectory, entry: e)
        }
        return published
    }

    /// A unique archive id: `base`, or `base_2`, `base_3` ... when any file of that stem already exists.
    static func uniqueID(dir: URL, base: String) -> String {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: dir.path)) ?? []
        func taken(_ id: String) -> Bool { names.contains { $0.hasPrefix("\(id).") || $0.hasPrefix("\(id)-") } }
        if !taken(base) { return base }
        var n = 2
        while taken("\(base)_\(n)") { n += 1 }
        return "\(base)_\(n)"
    }

    private static func existingOrAlt(dir: URL, name: String) -> URL {
        let named = dir.appendingPathComponent(name)
        if FileManager.default.fileExists(atPath: named.path) { return named }
        let alt = name.hasSuffix(".gz") ? dir.appendingPathComponent(String(name.dropLast(3))) : dir.appendingPathComponent(name + ".gz")
        return FileManager.default.fileExists(atPath: alt.path) ? alt : named
    }

    /// Grid snapshot of a combined entry's IR half (plain or gzip).
    public static func irGridURL(cluesDirectory: URL, entry: MapCoverageArchiveEntry) -> URL? {
        guard let name = entry.irGridFileName else { return nil }
        return existingOrAlt(dir: archivesDirectory(cluesDirectory: cluesDirectory, incidentID: entry.incidentId), name: name)
    }

    /// GeoTIFF of `mode` within `entry`: the IR GeoTIFF of a combined snapshot when `mode` is IR.
    public static func geoTiffURL(cluesDirectory: URL, entry: MapCoverageArchiveEntry, mode: CoverageSensorMode) -> URL {
        if entry.isBoth, mode == .ir, let name = entry.irGeoTiffFileName, !name.isEmpty {
            return archivesDirectory(cluesDirectory: cluesDirectory, incidentID: entry.incidentId).appendingPathComponent(name)
        }
        return geoTiffURL(cluesDirectory: cluesDirectory, entry: entry)
    }

    /// Existing grid snapshot file: the recorded name, else the same name with `.gz` added or removed
    /// (older archives are plain `.grid.json`; the storage lifecycle may gzip them later).
    public static func gridURL(cluesDirectory: URL, entry: MapCoverageArchiveEntry) -> URL {
        let dir = archivesDirectory(cluesDirectory: cluesDirectory, incidentID: entry.incidentId)
        let named = dir.appendingPathComponent(entry.gridFileName)
        if FileManager.default.fileExists(atPath: named.path) { return named }
        let alt = entry.gridFileName.hasSuffix(".gz")
            ? dir.appendingPathComponent(String(entry.gridFileName.dropLast(3)))
            : dir.appendingPathComponent(entry.gridFileName + ".gz")
        return FileManager.default.fileExists(atPath: alt.path) ? alt : named
    }

    public static func metaURL(cluesDirectory: URL, entry: MapCoverageArchiveEntry) -> URL {
        archivesDirectory(cluesDirectory: cluesDirectory, incidentID: entry.incidentId)
            .appendingPathComponent("\(entry.archiveId).meta.json")
    }

    private static func utcStamp(_ ms: Int64) -> String {
        let fmt = DateFormatter()
        fmt.locale = Locale(identifier: "en_US_POSIX")
        fmt.timeZone = TimeZone(secondsFromGMT: 0)
        fmt.dateFormat = "yyyyMMdd-HHmmss"
        return fmt.string(from: Date(timeIntervalSince1970: Double(ms) / 1000.0))
    }

    /// Archives the grid as a GeoTIFF (.tif), restorable grid (.grid.json), and metadata (.meta.json).
    @discardableResult
    public static func archive(
        grid: MapCoverageGrid,
        settings: MapCoverageSettings,
        cluesDirectory: URL,
        incidentID: String,
        droneDesignator: String,
        startTimeMs: Int64?,
        endTimeMs: Int64?,
        archivedAtMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        sensorMode: CoverageSensorMode = .visual
    ) throws -> MapCoverageArchiveEntry {
        let cells = grid.snapshotCells()
        guard grid.hasOrigin, !cells.isEmpty else { throw MapCoverageArchiveError.emptyCoverage }

        let drones = Array(Set(cells.flatMap { $0.2.drones }.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty })).sorted()
        let pilots = Array(Set(cells.flatMap { $0.2.pilots }.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty })).sorted()
        let trimmedDrone = droneDesignator.trimmingCharacters(in: .whitespacesAndNewlines)
        let primaryDrone = trimmedDrone.isEmpty ? (drones.first ?? "unknown") : trimmedDrone
        let effectiveStart = startTimeMs ?? archivedAtMs
        let effectiveEnd = max(effectiveStart, endTimeMs ?? archivedAtMs)

        let dir = archivesDirectory(cluesDirectory: cluesDirectory, incidentID: incidentID)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)

        let superseded = removeSameState(cluesDirectory: cluesDirectory, incidentID: incidentID, mode: sensorMode.key,
                                         start: effectiveStart, end: effectiveEnd, cells: grid.count)
        let id = uniqueID(dir: dir, base: "\(safeName(primaryDrone, fallback: "drone"))_\(utcStamp(effectiveStart))_\(utcStamp(effectiveEnd))_\(archivedAtMs)" + (sensorMode == .ir ? "_ir" : ""))
        let tifName = "\(id).tif"
        let gridName = "\(id).grid.json.gz"

        let encoded = try MapCoverageGeoTiff.encode(
            grid: grid,
            settings: settings,
            description: "R2C map coverage \(primaryDrone)",
            metadata: MapCoverageTiffTags.build(
                droneDesignator: primaryDrone,
                drones: drones,
                pilots: pilots,
                startTimeMs: effectiveStart,
                endTimeMs: effectiveEnd,
                cellSizeMeters: grid.cellSizeMeters,
                cellCount: grid.count,
                settings: settings,
                sensorMode: sensorMode
            ),
            legend: MapCoverageLegendInfo.build(
                deviceName: MapCoverageLegendInfo.storedDeviceName(),
                droneDesignator: primaryDrone,
                drones: drones,
                pilots: pilots,
                startTimeMs: effectiveStart,
                endTimeMs: effectiveEnd,
                cellSizeMeters: grid.cellSizeMeters,
                grid: grid,
                settings: settings,
                sensorMode: sensorMode
            )
        )
        try MapCoverageGeoTiff.write(encoded, to: dir.appendingPathComponent(tifName))
        try MapCoverageGzip.compress(grid.encoded()).write(to: dir.appendingPathComponent(gridName), options: .atomic)

        var entry = MapCoverageArchiveEntry(
            archiveId: id,
            incidentId: incidentID,
            droneDesignator: primaryDrone,
            drones: drones.isEmpty ? [primaryDrone] : drones,
            pilots: pilots,
            startTimeMs: effectiveStart,
            endTimeMs: effectiveEnd,
            archivedAtMs: archivedAtMs,
            cellCount: grid.count,
            geoTiffFileName: tifName,
            gridFileName: gridName,
            geoTiffBytes: Int64(encoded.data.count),
            publishedAtMs: nil,
            sensorMode: sensorMode.key
        )
        if let superseded {
            entry.publishedAtMs = superseded.publishedAtMs
            entry.publishedSheetID = superseded.publishedSheetID
            entry.publishedMapID = superseded.publishedMapID
        }
        try JSONEncoder().encode(entry).write(to: dir.appendingPathComponent("\(id).meta.json"), options: .atomic)
        return entry
    }

    private static func writeGeoTiff(
        dir: URL, name: String, grid: MapCoverageGrid, settings: MapCoverageSettings, drone: String,
        drones: [String], pilots: [String], start: Int64, end: Int64, mode: CoverageSensorMode
    ) throws -> Int64 {
        let encoded = try MapCoverageGeoTiff.encode(
            grid: grid,
            settings: settings,
            description: "R2C map coverage \(drone)",
            metadata: MapCoverageTiffTags.build(
                droneDesignator: drone, drones: drones, pilots: pilots, startTimeMs: start, endTimeMs: end,
                cellSizeMeters: grid.cellSizeMeters, cellCount: grid.count, settings: settings, sensorMode: mode
            ),
            legend: MapCoverageLegendInfo.build(
                deviceName: MapCoverageLegendInfo.storedDeviceName(),
                droneDesignator: drone, drones: drones, pilots: pilots, startTimeMs: start, endTimeMs: end,
                cellSizeMeters: grid.cellSizeMeters, grid: grid, settings: settings, sensorMode: mode
            )
        )
        try MapCoverageGeoTiff.write(encoded, to: dir.appendingPathComponent(name))
        return Int64(encoded.data.count)
    }

    /// Combined "Visual + IR" snapshot: one metadata entry holding the Visual grid (`gridFileName`) and the IR grid
    /// (`irGridFileName`), with a GeoTIFF for each. The entry's start/end are the Visual range; the IR range is kept
    /// in irStartTimeMs/irEndTimeMs. `archivedAtMs` is the snapshot timestamp.
    @discardableResult
    public static func archiveBoth(
        visual: MapCoverageGrid,
        ir: MapCoverageGrid,
        settings: MapCoverageSettings,
        cluesDirectory: URL,
        incidentID: String,
        visualDrone: String,
        irDrone: String,
        visualStartMs: Int64?,
        visualEndMs: Int64?,
        irStartMs: Int64?,
        irEndMs: Int64?,
        archivedAtMs: Int64
    ) throws -> MapCoverageArchiveEntry {
        guard visual.hasOrigin, visual.count > 0, ir.hasOrigin, ir.count > 0 else { throw MapCoverageArchiveError.emptyCoverage }
        func names(_ g: MapCoverageGrid, _ pick: (MapCoverageCell) -> [String]) -> [String] {
            Array(Set(g.snapshotCells().flatMap { pick($0.2) }.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty })).sorted()
        }
        let vDrones = names(visual) { $0.drones }
        let iDrones = names(ir) { $0.drones }
        let drones = Array(Set(vDrones + iDrones)).sorted()
        let pilots = Array(Set(names(visual) { $0.pilots } + names(ir) { $0.pilots })).sorted()
        let vt = visualDrone.trimmingCharacters(in: .whitespacesAndNewlines)
        let vDrone = vt.isEmpty ? (vDrones.first ?? iDrones.first ?? "unknown") : vt
        let it = irDrone.trimmingCharacters(in: .whitespacesAndNewlines)
        let iDrone = it.isEmpty ? (iDrones.first ?? vDrone) : it
        let vStart = visualStartMs ?? archivedAtMs
        let vEnd = max(vStart, visualEndMs ?? archivedAtMs)
        let iStart = irStartMs ?? archivedAtMs
        let iEnd = max(iStart, irEndMs ?? archivedAtMs)
        let start = min(vStart, iStart)
        let end = max(vEnd, iEnd)

        let dir = archivesDirectory(cluesDirectory: cluesDirectory, incidentID: incidentID)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let superseded = removeSameState(cluesDirectory: cluesDirectory, incidentID: incidentID, mode: bothKey,
                                         start: vStart, end: vEnd, cells: visual.count, irStart: iStart, irEnd: iEnd, irCells: ir.count)
        let id = uniqueID(dir: dir, base: "\(safeName(vDrone, fallback: "drone"))_\(utcStamp(start))_\(utcStamp(end))_\(archivedAtMs)_both")
        let tifName = "\(id).tif"
        let gridName = "\(id).grid.json.gz"
        let irTifName = "\(id)-ir.tif"
        let irGridName = "\(id)-ir.grid.json.gz"
        let tifBytes = try writeGeoTiff(dir: dir, name: tifName, grid: visual, settings: settings, drone: vDrone, drones: vDrones, pilots: pilots, start: vStart, end: vEnd, mode: .visual)
        _ = try writeGeoTiff(dir: dir, name: irTifName, grid: ir, settings: settings, drone: iDrone, drones: iDrones, pilots: pilots, start: iStart, end: iEnd, mode: .ir)
        try MapCoverageGzip.compress(visual.encoded()).write(to: dir.appendingPathComponent(gridName), options: .atomic)
        try MapCoverageGzip.compress(ir.encoded()).write(to: dir.appendingPathComponent(irGridName), options: .atomic)
        var entry = MapCoverageArchiveEntry(
            archiveId: id,
            incidentId: incidentID,
            droneDesignator: vDrone,
            drones: drones.isEmpty ? [vDrone] : drones,
            pilots: pilots,
            startTimeMs: vStart,
            endTimeMs: vEnd,
            archivedAtMs: archivedAtMs,
            cellCount: visual.count,
            geoTiffFileName: tifName,
            gridFileName: gridName,
            geoTiffBytes: tifBytes,
            publishedAtMs: nil,
            sensorMode: bothKey,
            irGridFileName: irGridName,
            irGeoTiffFileName: irTifName,
            irStartTimeMs: iStart,
            irEndTimeMs: iEnd,
            irDroneDesignator: iDrone,
            irCellCount: ir.count
        )
        if let superseded {
            entry.publishedAtMs = superseded.publishedAtMs
            entry.publishedSheetID = superseded.publishedSheetID
            entry.publishedMapID = superseded.publishedMapID
        }
        try JSONEncoder().encode(entry).write(to: dir.appendingPathComponent("\(id).meta.json"), options: .atomic)
        return entry
    }

    /// Loads the grid snapshot of `mode` from `entry` (the IR half of a combined snapshot when mode is IR).
    @discardableResult
    public static func loadModeGrid(_ grid: MapCoverageGrid, cluesDirectory: URL, entry: MapCoverageArchiveEntry, mode: CoverageSensorMode) throws -> Bool {
        if entry.isBoth, mode == .ir {
            guard let url = irGridURL(cluesDirectory: cluesDirectory, entry: entry), FileManager.default.fileExists(atPath: url.path) else { return false }
            try grid.load(MapCoverageGzip.readJSON(url))
            return true
        }
        return try loadGrid(grid, cluesDirectory: cluesDirectory, entry: entry, mode: mode)
    }

    /// Start/end time range of `mode` within `entry`.
    public static func timeRange(of entry: MapCoverageArchiveEntry, mode: CoverageSensorMode) -> (Int64, Int64) {
        if entry.isBoth, mode == .ir { return (entry.irStartTimeMs ?? entry.startTimeMs, entry.irEndTimeMs ?? entry.endTimeMs) }
        return (entry.startTimeMs, entry.endTimeMs)
    }

    /// Lists archived coverage snapshots for an incident, newest first.
    public static func list(cluesDirectory: URL, incidentID: String) -> [MapCoverageArchiveEntry] {
        let dir = archivesDirectory(cluesDirectory: cluesDirectory, incidentID: incidentID)
        guard let urls = try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil) else {
            return []
        }
        let decoder = JSONDecoder()
        return urls
            .filter { $0.lastPathComponent.hasSuffix(".meta.json") }
            .compactMap { url -> MapCoverageArchiveEntry? in
                guard let data = try? Data(contentsOf: url) else { return nil }
                return try? decoder.decode(MapCoverageArchiveEntry.self, from: data)
            }
            .sorted { a, b in
                a.archivedAtMs != b.archivedAtMs ? a.archivedAtMs > b.archivedAtMs : a.endTimeMs > b.endTimeMs
            }
    }

    /// Re-renders an archived entry's GeoTIFF from its saved grid snapshot so the current writer (including
    /// the bottom legend card) is always used, even for archives saved by older builds. Archive id and file
    /// name are unchanged. Returns the GeoTIFF URL, or the existing file if the snapshot cannot be loaded.
    @discardableResult
    public static func refreshGeoTiff(cluesDirectory: URL, entry: MapCoverageArchiveEntry, settings: MapCoverageSettings) -> URL {
        let tif = geoTiffURL(cluesDirectory: cluesDirectory, entry: entry)
        let g = MapCoverageGrid()
        guard (try? loadGrid(g, cluesDirectory: cluesDirectory, entry: entry)) == true, g.hasOrigin, g.count > 0 else { return tif }
        if let encoded = try? MapCoverageGeoTiff.encode(
            grid: g,
            settings: settings,
            description: "R2C map coverage \(entry.droneDesignator)",
            metadata: MapCoverageTiffTags.build(
                droneDesignator: entry.droneDesignator,
                drones: entry.drones,
                pilots: entry.pilots,
                startTimeMs: entry.startTimeMs,
                endTimeMs: entry.endTimeMs,
                cellSizeMeters: g.cellSizeMeters,
                cellCount: g.count,
                settings: settings,
                sensorMode: sensorMode(of: entry, cluesDirectory: cluesDirectory)
            ),
            legend: MapCoverageLegendInfo.build(
                deviceName: MapCoverageLegendInfo.storedDeviceName(),
                droneDesignator: entry.droneDesignator,
                drones: entry.drones,
                pilots: entry.pilots,
                startTimeMs: entry.startTimeMs,
                endTimeMs: entry.endTimeMs,
                cellSizeMeters: g.cellSizeMeters,
                grid: g,
                settings: settings,
                sensorMode: sensorMode(of: entry, cluesDirectory: cluesDirectory)
            )
        ) {
            try? MapCoverageGeoTiff.write(encoded, to: tif)
        }
        return tif
    }

    @discardableResult
    public static func loadGrid(_ grid: MapCoverageGrid, cluesDirectory: URL, entry: MapCoverageArchiveEntry) throws -> Bool {
        try loadGrid(grid, cluesDirectory: cluesDirectory, entry: entry, mode: nil)
    }

    /// Loads an archived grid. For a legacy archive without sensorMode that mixes visible and IR cells, only the
    /// cells of `mode` are loaded.
    @discardableResult
    public static func loadGrid(_ grid: MapCoverageGrid, cluesDirectory: URL, entry: MapCoverageArchiveEntry, mode: CoverageSensorMode?) throws -> Bool {
        let url = gridURL(cluesDirectory: cluesDirectory, entry: entry)
        guard FileManager.default.fileExists(atPath: url.path) else { return false }
        try grid.load(MapCoverageGzip.readJSON(url))
        if let mode, (entry.sensorMode ?? "").trimmingCharacters(in: .whitespaces).isEmpty {
            let v = MapCoverageGrid(), ir = MapCoverageGrid()
            grid.splitLegacy(visual: v, ir: ir)
            grid.copyFrom(mode == .ir ? ir : v)
        }
        return true
    }

    /// Archive sensor mode: stored sensorMode, else inferred from the grid (IR only if only IR cells were recorded).
    public static func sensorMode(of entry: MapCoverageArchiveEntry, cluesDirectory: URL) -> CoverageSensorMode {
        if let m = CoverageSensorMode.fromKey(entry.sensorMode) { return m }
        let g = MapCoverageGrid()
        let url = gridURL(cluesDirectory: cluesDirectory, entry: entry)
        guard let data = try? MapCoverageGzip.readJSON(url), (try? g.load(data)) != nil else { return .visual }
        return g.inferredSensorMode()
    }

    @discardableResult
    public static func markPublished(
        cluesDirectory: URL,
        entry: MapCoverageArchiveEntry,
        publishedAtMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000),
        sheetID: String?? = nil,
        mapID: String?? = nil
    ) throws -> MapCoverageArchiveEntry {
        var updated = entry
        updated.publishedAtMs = publishedAtMs
        if let sheetID { updated.publishedSheetID = sheetID }
        if let mapID { updated.publishedMapID = mapID }
        let url = metaURL(cluesDirectory: cluesDirectory, entry: updated)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try JSONEncoder().encode(updated).write(to: url, options: .atomic)
        return updated
    }
}

/// Display label for the Restore picker: droneDesignator + local date/time range + cell count. No coordinates.
public enum MapCoverageArchiveLabel {
    public static func format(_ entry: MapCoverageArchiveEntry, timeZone: TimeZone = .current, now: Date = Date(),
                              locale: Locale = Locale(identifier: "en_US_POSIX")) -> String {
        format(entry, mode: CoverageSensorMode.fromKey(entry.sensorMode) ?? .visual, timeZone: timeZone, now: now, locale: locale)
    }

    public static func format(_ entry: MapCoverageArchiveEntry, mode: CoverageSensorMode, timeZone: TimeZone = .current, now: Date = Date(),
                              locale: Locale = Locale(identifier: "en_US_POSIX")) -> String {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = timeZone
        let startMs = entry.isBoth ? min(entry.startTimeMs, entry.irStartTimeMs ?? entry.startTimeMs) : entry.startTimeMs
        let endMs = entry.isBoth ? max(entry.endTimeMs, entry.irEndTimeMs ?? entry.endTimeMs) : entry.endTimeMs
        let start = Date(timeIntervalSince1970: Double(startMs) / 1000)
        let end = Date(timeIntervalSince1970: Double(endMs) / 1000)
        func fmt(_ pattern: String, _ d: Date) -> String {
            let f = DateFormatter()
            f.locale = locale
            f.timeZone = timeZone
            f.dateFormat = pattern
            return f.string(from: d)
        }
        let day: String
        if cal.isDate(start, inSameDayAs: now) {
            day = ""
        } else {
            day = fmt(cal.component(.year, from: start) == cal.component(.year, from: now) ? "MMM d, " : "MMM d, yyyy, ", start)
        }
        let range: String
        if cal.isDate(start, inSameDayAs: end) {
            range = day + fmt("h:mm", start) + "\u{2013}" + fmt("h:mm a", end)
        } else {
            range = day + fmt("h:mm a", start) + " \u{2013} " + fmt("MMM d, h:mm a", end)
        }
        if entry.isBoth {
            let ir = entry.irDroneDesignator ?? entry.droneDesignator
            let drones = ir == entry.droneDesignator ? entry.droneDesignator : "\(entry.droneDesignator) + \(ir)"
            return "\(drones) \u{00b7} \(range) (\(entry.cellCount + (entry.irCellCount ?? 0)) cells) \u{00b7} Visual + IR"
        }
        return "\(entry.droneDesignator) \u{00b7} \(range) (\(entry.cellCount) cells) \u{00b7} \(mode.displayName)"
    }
}

/// Ready-to-publish coverage GeoTIFF package. Used for local share/export now and structured to plug
/// directly into a future CalTopo MapSheet upload endpoint once verified.
public struct MapCoveragePublishRequest: Sendable, Equatable {
    public let incidentId: String
    public let archiveId: String
    public let droneDesignator: String
    public let title: String
    public let startTimeMs: Int64
    public let endTimeMs: Int64
    public let geoTiffURL: URL
    public let byteCount: Int64
    public let cellCount: Int
    public let contentType: String
    public let epsg: Int

    public static func build(entry: MapCoverageArchiveEntry, geoTiffURL: URL) throws -> MapCoveragePublishRequest {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: geoTiffURL.path),
              let size = attrs[.size] as? NSNumber, size.int64Value > 0 else {
            throw MapCoverageArchiveError.missingGeoTiff
        }
        let range = MapCoverageTiffTags.localRange(startMs: entry.startTimeMs, endMs: entry.endTimeMs)
        return MapCoveragePublishRequest(
            incidentId: entry.incidentId,
            archiveId: entry.archiveId,
            droneDesignator: entry.droneDesignator,
            title: "Coverage - \(entry.droneDesignator) (\(range))",
            startTimeMs: entry.startTimeMs,
            endTimeMs: entry.endTimeMs,
            geoTiffURL: geoTiffURL,
            byteCount: size.int64Value,
            cellCount: entry.cellCount,
            contentType: "image/tiff",
            epsg: MapCoverageGeoTiff.epsgWebMercator
        )
    }
}

/// Archive & Publish status: active cells of both modes, unarchived state, and snapshot count.
public func coverageArchiveStatus(visualCells: Int, irCells: Int, unarchived: Bool, snapshots: Int) -> String {
    func n(_ v: Int) -> String { v.formatted(.number.locale(Locale(identifier: "en_US")).grouping(.automatic)) }
    let active: String
    if visualCells > 0 && irCells > 0 {
        active = "\(n(visualCells)) Visual + \(n(irCells)) IR cells"
    } else if visualCells > 0 {
        active = "\(n(visualCells)) Visual cells"
    } else if irCells > 0 {
        active = "\(n(irCells)) IR cells"
    } else {
        active = "No active cells"
    }
    let state = (visualCells == 0 && irCells == 0) ? "" : (unarchived ? " (unarchived changes)" : " (up to date)")
    let snaps = snapshots > 0 ? " • \(snapshots) " + (snapshots == 1 ? "snapshot" : "snapshots") : ""
    return active + state + snaps
}

