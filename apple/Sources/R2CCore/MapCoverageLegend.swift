import Foundation

/// Bottom legend card for archived coverage GeoTIFFs. Pure Swift with a built-in 5x7 bitmap font, so it
/// renders identically in `swift test` on macOS and on iOS devices. No coordinates are drawn or logged.
public struct MapCoverageLegendInfo: Equatable, Sendable {
    public var deviceName: String?
    public var drones: [String]
    public var pilots: [String]
    public var startLocal: String
    public var finishLocal: String
    public var minPitchDegrees: Double
    public var imperial: Bool
    public var sensors: String
    public var target: String
    public var cellSizeMeters: Double
    public var cellCount: Int
    public var bidirectional: Bool
    /// Min Dwell (seconds) used for dwell scoring when this sheet was rendered.
    public var minDwellSeconds: Double = MapCoverageSettings.defaultMinDwellSeconds

    public init(deviceName: String?, drones: [String], pilots: [String], startLocal: String, finishLocal: String,
                minPitchDegrees: Double, imperial: Bool, sensors: String,
                target: String, cellSizeMeters: Double, cellCount: Int, bidirectional: Bool,
                sensorMode: CoverageSensorMode = .visual) {
        self.deviceName = deviceName; self.drones = drones; self.pilots = pilots
        self.startLocal = startLocal; self.finishLocal = finishLocal
        self.minPitchDegrees = minPitchDegrees; self.imperial = imperial
        self.sensors = sensors; self.target = target; self.cellSizeMeters = cellSizeMeters; self.cellCount = cellCount
        self.bidirectional = bidirectional
        self.sensorMode = sensorMode
    }
    public var sensorMode: CoverageSensorMode = .visual

    /// R2C device name as stored by the app (managed name, else the stable display name).
    public static func storedDeviceName(defaults: UserDefaults = .standard) -> String? {
        for key in ["device.managedDisplayName", "device.stableDisplayName"] {
            if let v = defaults.string(forKey: key)?.trimmingCharacters(in: .whitespacesAndNewlines), !v.isEmpty { return v }
        }
        return nil
    }

    static func num(_ v: Double) -> String { v == v.rounded() ? String(Int(v)) : String(format: "%.1f", v) }

    public static func build(
        deviceName: String?,
        droneDesignator: String,
        drones: [String],
        pilots: [String],
        startTimeMs: Int64,
        endTimeMs: Int64,
        cellSizeMeters: Double,
        grid: MapCoverageGrid,
        settings: MapCoverageSettings,
        sensorMode: CoverageSensorMode = .visual
    ) -> MapCoverageLegendInfo {
        let sensors = sensorMode.displayName
        func distinct(_ xs: [String]) -> [String] {
            var seen = Set<String>(); var out: [String] = []
            for x in xs.map({ $0.trimmingCharacters(in: .whitespacesAndNewlines) }) where !x.isEmpty {
                if seen.insert(x).inserted { out.append(x) }
            }
            return out
        }
        let info = MapCoverageLegendInfo(
            deviceName: deviceName,
            drones: distinct([droneDesignator] + drones),
            pilots: distinct(pilots),
            startLocal: MapCoverageTiffTags.localStamp(startTimeMs),
            finishLocal: MapCoverageTiffTags.localStamp(endTimeMs),
            minPitchDegrees: settings.pitchGateDegrees,
            imperial: DisplayUnits.current == .imperial,
            sensors: sensors,
            target: mapCoverageSensorTargetText(settings, mode: sensorMode, imperial: DisplayUnits.current == .imperial)
                .components(separatedBy: " - ").dropFirst().joined(separator: " - "),
            cellSizeMeters: cellSizeMeters,
            cellCount: grid.count,
            bidirectional: settings.bidirectional,
            sensorMode: sensorMode
        )
        var built = info
        built.minDwellSeconds = MapCoverageSettings.clampMinDwell(settings.minDwellSeconds)
        return built
    }
}

/// Preferred display units for coverage text. Grid storage stays in meters.
public enum MapCoverageUnits {
    /// Cell size in preferred units, matching the app's length formatting (whole units), e.g. "16 ft" or "5 m".
    public static func cellSize(_ meters: Double, imperial: Bool) -> String {
        if CoreFlags.mapCoverage, let rust = R2cNative.coverageCellSizeText(meters: meters, imperial: imperial) { return rust }
        let v = imperial ? meters / 0.3048 : meters
        return "\(Int(v.rounded())) \(imperial ? "ft" : "m")"
    }
}

public enum MapCoverageLegend {
    public static let gapPx = 20
    public static let maxCellPx = 32
    public static let targetGridPx = 2048

    public struct Raster {
        public var width: Int
        public var height: Int
        public var pixels: [UInt8]
    }

    /// Picks an integer upscale so small grids become legible, keeping the image within `maxDim`.
    public static func chooseCellPx(gridW: Int, gridH: Int, maxDim: Int) -> Int {
        if CoreFlags.mapCoverage, let rust = R2cNative.coverageChooseCellPx(gridW: gridW, gridH: gridH, maxDim: maxDim) { return rust }
        var k = 1
        let largest = max(gridW, gridH)
        while k < maxCellPx && largest * (k + 1) <= targetGridPx { k += 1 }
        while k > 1 && (gridW * k > maxDim || gridH * k > maxDim) { k -= 1 }
        return k
    }

    public static func title(_ info: MapCoverageLegendInfo) -> String {
        let n = (info.deviceName ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let base = (n.isEmpty || n == "<unknown>") ? "RID2Caltopo" : n
        return "\(base) \(info.sensorMode.displayName) Coverage"
    }

    public static func pitchText(_ deg: Double) -> String { "\(MapCoverageLegendInfo.num(deg)) deg" }

    /// Two-column body rows: left column and right column.
    public static func rows(_ info: MapCoverageLegendInfo) -> [(String, String)] {
        let area = Double(info.cellCount) * info.cellSizeMeters * info.cellSizeMeters
        let areaText = info.imperial ? String(format: "%.1f ac", area / 4046.8564224) : String(format: "%.2f ha", area / 10000.0)
        let cellText = MapCoverageUnits.cellSize(info.cellSizeMeters, imperial: info.imperial)
        return [
            ("Start: \(info.startLocal)", info.target.hasPrefix("Target:") ? "Sensor: \(info.sensors) - \(info.target)" : "Sensor: \(info.sensors) (\(info.target))"),
            ("Finish: \(info.finishLocal)", ""),
            ("Drone: " + (info.drones.isEmpty ? "unknown" : info.drones.joined(separator: ", ")), "Min Gimbal Pitch: \(pitchText(info.minPitchDegrees))"),
            (info.pilots.isEmpty ? "" : "Pilot: " + info.pilots.joined(separator: ", "), "Bidirectional: \(info.bidirectional ? "On" : "Off")"),
            ("\(cellText) cells - \(info.cellCount) cells (\(areaText))", "Scoring: Cumulative POD"),
            (minDwellText(info.minDwellSeconds), darkerGreenText(info.minDwellSeconds)),
        ]
    }

    /// Seconds without trailing ".0" noise: 1.5 -> "1.5", 2.0 -> "2".
    public static func minDwellText(_ seconds: Double) -> String {
        "Min Dwell: \(MapCoverageLegendInfo.num(MapCoverageSettings.clampMinDwell(seconds))) s"
    }

    public static func darkerGreenText(_ seconds: Double) -> String {
        "Darker green up to \(MapCoverageLegendInfo.num(2 * MapCoverageSettings.clampMinDwell(seconds))) s"
    }

    /// Colour-bar entries: the score bands plus the dark green reached at 2x Min Dwell total dwell.
    static func swatchEntries(_ info: MapCoverageLegendInfo) -> [([Int], String)] {
        let dark = MapCoverageColor.rgba(pixelsPerFoot: 1, required: 1, alpha: 1, greenDepth: 1)
        func ch(_ v: Double) -> Int { max(0, min(255, Int(v * 255.0))) }
        return swatches.map { (swatchRGB($0.0), $0.1) } +
            [([ch(dark.r), ch(dark.g), ch(dark.b)], "darker >=\(MapCoverageLegendInfo.num(2 * MapCoverageSettings.clampMinDwell(info.minDwellSeconds))) s dwell")]
    }

    /// Flat list of all legend text, for tests.
    public static func lines(_ info: MapCoverageLegendInfo) -> [String] {
        [title(info)] + rows(info).flatMap { [$0.0, $0.1] }.filter { !$0.isEmpty }
    }

    static let swatches: [(Double, String)] = [(0.25, "<50%"), (0.6, "50-75%"), (0.85, "75-100%"), (1.0, ">=100%")]

    static func swatchRGB(_ ratio: Double) -> [Int] {
        let c = MapCoverageColor.rgba(pixelsPerFoot: ratio, required: 1, alpha: 1)
        func ch(_ v: Double) -> Int { max(0, min(255, Int(v * 255.0))) }
        return [ch(c.r), ch(c.g), ch(c.b)]
    }

    /// Composes the upscaled coverage raster with a compact two-column legend card below it.
    public static func compose(src: [UInt8], gridW: Int, gridH: Int, cellPx: Int, info: MapCoverageLegendInfo, maxDim: Int) -> Raster {
        let scaledW = gridW * cellPx
        let scaledH = gridH * cellPx
        let body = rows(info)
        let titleText = title(info)
        let colGap = 3

        var ls = max(2, min(6, Int((Double(max(scaledW, 700)) / 450.0).rounded())))
        func colWidths(_ sc: Int) -> (Int, Int) {
            (body.map { Font.width($0.0, sc) }.max() ?? 0, body.map { Font.width($0.1, sc) }.max() ?? 0)
        }
        func swatchRowWidth(_ sc: Int) -> Int {
            var w = 0
            for (_, label) in swatchEntries(info) { w += 10 * sc + 4 * sc + Font.width(label, sc) + 8 * sc }
            if info.bidirectional { w += Font.width("Single-pass: lighter", sc) }
            return w
        }
        func cardWidth(_ sc: Int) -> Int {
            let (l, r) = colWidths(sc)
            let b = l + (r > 0 ? colGap * sc + r : 0)
            return max(max(b, swatchRowWidth(sc)), Font.width(titleText, sc + 1)) + 2 * 6 * sc + 4
        }
        func cardHeight(_ sc: Int) -> Int { (9 * sc + 2 * sc) + body.count * 9 * sc + 3 * sc + 10 * sc + 2 * 6 * sc + 4 }
        while ls > 2 && Double(cardWidth(ls)) > Double(max(scaledW, 700)) * 1.6 { ls -= 1 }
        while ls > 1 && scaledH + gapPx + cardHeight(ls) > maxDim { ls -= 1 }

        let cardW = min(cardWidth(ls), maxDim)
        let cardH = cardHeight(ls)
        let outW = min(maxDim, max(scaledW, cardW))
        let top = scaledH + gapPx
        let outH = min(maxDim, top + cardH)
        var px = [UInt8](repeating: 0, count: outW * outH * 4)

        for y in 0..<gridH {
            for x in 0..<gridW {
                let s = (y * gridW + x) * 4
                if src[s] == 0 && src[s + 1] == 0 && src[s + 2] == 0 && src[s + 3] == 0 { continue }
                for dy in 0..<cellPx {
                    let oy = y * cellPx + dy
                    if oy >= outH { break }
                    for dx in 0..<cellPx {
                        let ox = x * cellPx + dx
                        if ox >= outW { break }
                        let d = (oy * outW + ox) * 4
                        px[d] = src[s]; px[d + 1] = src[s + 1]; px[d + 2] = src[s + 2]; px[d + 3] = src[s + 3]
                    }
                }
            }
        }

        func put(_ x: Int, _ y: Int, _ r: Int, _ g: Int, _ b: Int) {
            guard x >= 0, y >= 0, x < outW, y < outH else { return }
            let d = (y * outW + x) * 4
            px[d] = UInt8(r); px[d + 1] = UInt8(g); px[d + 2] = UInt8(b); px[d + 3] = 255
        }
        func rect(_ x0: Int, _ y0: Int, _ w: Int, _ h: Int, _ c: [Int]) {
            for y in y0..<(y0 + h) { for x in x0..<(x0 + w) { put(x, y, c[0], c[1], c[2]) } }
        }

        let border = max(2, ls)
        let dark = [30, 30, 30]
        rect(0, top, cardW, outH - top, dark)
        rect(border, top + border, cardW - 2 * border, outH - top - 2 * border, [255, 255, 255])

        let pad = 6 * ls
        var y = top + pad
        Font.draw(titleText, pad, y, ls + 1) { x, yy in put(x, yy, 20, 20, 20) }
        y += 9 * ls + 2 * ls
        let col2 = pad + colWidths(ls).0 + colGap * ls
        for (l, r) in body {
            if !l.isEmpty { Font.draw(l, pad, y, ls) { x, yy in put(x, yy, 20, 20, 20) } }
            if !r.isEmpty { Font.draw(r, col2, y, ls) { x, yy in put(x, yy, 20, 20, 20) } }
            y += 9 * ls
        }
        y += 3 * ls
        let swatch = 8 * ls
        var x = pad
        for (c, label) in swatchEntries(info) {
            rect(x - 1, y - 1, swatch + 2, swatch + 2, dark)
            rect(x, y, swatch, swatch, c)
            x += swatch + 4 * ls
            Font.draw(label, x, y + (swatch - 7 * ls) / 2, ls) { xx, yy in put(xx, yy, 20, 20, 20) }
            x += Font.width(label, ls) + 8 * ls
        }
        if info.bidirectional {
            Font.draw("Single-pass: lighter", x, y + (swatch - 7 * ls) / 2, ls) { xx, yy in put(xx, yy, 90, 90, 90) }
        }
        return Raster(width: outW, height: outH, pixels: px)
    }

    /// Built-in 5x7 bitmap font. Each glyph is 7 rows; the low 5 bits of each row are pixels, MSB left.
    enum Font {
        static let glyphs: [Character: [UInt8]] = [
        " ": [0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00],
        "'": [0x04, 0x04, 0x08, 0x00, 0x00, 0x00, 0x00],
        "\"": [0x0A, 0x0A, 0x00, 0x00, 0x00, 0x00, 0x00],
        "!": [0x04, 0x04, 0x04, 0x04, 0x00, 0x04, 0x00],
        "%": [0x19, 0x19, 0x02, 0x04, 0x08, 0x13, 0x13],
        "(": [0x02, 0x04, 0x04, 0x04, 0x04, 0x04, 0x02],
        ")": [0x08, 0x04, 0x04, 0x04, 0x04, 0x04, 0x08],
        "+": [0x00, 0x04, 0x04, 0x1F, 0x04, 0x04, 0x00],
        ",": [0x00, 0x00, 0x00, 0x00, 0x00, 0x04, 0x08],
        "-": [0x00, 0x00, 0x00, 0x1F, 0x00, 0x00, 0x00],
        ".": [0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x04],
        "/": [0x01, 0x01, 0x02, 0x04, 0x08, 0x08, 0x10],
        "0": [0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E],
        "1": [0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E],
        "2": [0x0E, 0x11, 0x01, 0x02, 0x04, 0x08, 0x1F],
        "3": [0x1F, 0x02, 0x04, 0x02, 0x01, 0x11, 0x0E],
        "4": [0x02, 0x06, 0x0A, 0x12, 0x1F, 0x02, 0x02],
        "5": [0x1F, 0x10, 0x1E, 0x01, 0x01, 0x11, 0x0E],
        "6": [0x06, 0x08, 0x10, 0x1E, 0x11, 0x11, 0x0E],
        "7": [0x1F, 0x01, 0x02, 0x04, 0x08, 0x08, 0x08],
        "8": [0x0E, 0x11, 0x11, 0x0E, 0x11, 0x11, 0x0E],
        "9": [0x0E, 0x11, 0x11, 0x0F, 0x01, 0x02, 0x0C],
        ":": [0x00, 0x00, 0x04, 0x00, 0x00, 0x04, 0x00],
        ";": [0x00, 0x00, 0x04, 0x00, 0x00, 0x04, 0x08],
        "<": [0x02, 0x04, 0x08, 0x10, 0x08, 0x04, 0x02],
        "=": [0x00, 0x00, 0x1F, 0x00, 0x1F, 0x00, 0x00],
        ">": [0x08, 0x04, 0x02, 0x01, 0x02, 0x04, 0x08],
        "?": [0x0E, 0x11, 0x01, 0x02, 0x04, 0x00, 0x04],
        "A": [0x0E, 0x11, 0x11, 0x11, 0x1F, 0x11, 0x11],
        "B": [0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E],
        "C": [0x0E, 0x11, 0x10, 0x10, 0x10, 0x11, 0x0E],
        "D": [0x1E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x1E],
        "E": [0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F],
        "F": [0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x10],
        "G": [0x0E, 0x11, 0x10, 0x10, 0x13, 0x11, 0x0F],
        "H": [0x11, 0x11, 0x11, 0x1F, 0x11, 0x11, 0x11],
        "I": [0x0E, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E],
        "J": [0x07, 0x02, 0x02, 0x02, 0x02, 0x12, 0x0C],
        "K": [0x11, 0x12, 0x14, 0x18, 0x14, 0x12, 0x11],
        "L": [0x10, 0x10, 0x10, 0x10, 0x10, 0x10, 0x1F],
        "M": [0x11, 0x1B, 0x15, 0x15, 0x11, 0x11, 0x11],
        "N": [0x11, 0x19, 0x15, 0x13, 0x11, 0x11, 0x11],
        "O": [0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E],
        "P": [0x1E, 0x11, 0x11, 0x1E, 0x10, 0x10, 0x10],
        "Q": [0x0E, 0x11, 0x11, 0x11, 0x15, 0x12, 0x0D],
        "R": [0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11],
        "S": [0x0F, 0x10, 0x10, 0x0E, 0x01, 0x01, 0x1E],
        "T": [0x1F, 0x04, 0x04, 0x04, 0x04, 0x04, 0x04],
        "U": [0x11, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E],
        "V": [0x11, 0x11, 0x11, 0x11, 0x11, 0x0A, 0x04],
        "W": [0x11, 0x11, 0x11, 0x15, 0x15, 0x15, 0x0A],
        "X": [0x11, 0x11, 0x0A, 0x04, 0x0A, 0x11, 0x11],
        "Y": [0x11, 0x11, 0x0A, 0x04, 0x04, 0x04, 0x04],
        "Z": [0x1F, 0x01, 0x02, 0x04, 0x08, 0x10, 0x1F],
        "[": [0x07, 0x04, 0x04, 0x04, 0x04, 0x04, 0x07],
        "]": [0x1C, 0x04, 0x04, 0x04, 0x04, 0x04, 0x1C],
        "_": [0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x1F],
        "a": [0x00, 0x00, 0x0E, 0x01, 0x0F, 0x11, 0x0F],
        "b": [0x10, 0x10, 0x1E, 0x11, 0x11, 0x11, 0x1E],
        "c": [0x00, 0x00, 0x0E, 0x10, 0x10, 0x10, 0x0E],
        "d": [0x01, 0x01, 0x0F, 0x11, 0x11, 0x11, 0x0F],
        "e": [0x00, 0x00, 0x0E, 0x11, 0x1F, 0x10, 0x0E],
        "f": [0x06, 0x09, 0x09, 0x1C, 0x08, 0x08, 0x08],
        "g": [0x00, 0x0F, 0x11, 0x11, 0x0F, 0x01, 0x0E],
        "h": [0x10, 0x10, 0x1E, 0x11, 0x11, 0x11, 0x11],
        "i": [0x04, 0x00, 0x04, 0x04, 0x04, 0x04, 0x04],
        "j": [0x02, 0x00, 0x02, 0x02, 0x02, 0x12, 0x0C],
        "k": [0x10, 0x10, 0x12, 0x14, 0x18, 0x14, 0x12],
        "l": [0x0C, 0x04, 0x04, 0x04, 0x04, 0x04, 0x0E],
        "m": [0x00, 0x00, 0x1A, 0x15, 0x15, 0x15, 0x15],
        "n": [0x00, 0x00, 0x1E, 0x11, 0x11, 0x11, 0x11],
        "o": [0x00, 0x00, 0x0E, 0x11, 0x11, 0x11, 0x0E],
        "p": [0x00, 0x00, 0x1E, 0x11, 0x11, 0x1E, 0x10],
        "q": [0x00, 0x00, 0x0F, 0x11, 0x11, 0x0F, 0x01],
        "r": [0x00, 0x00, 0x16, 0x19, 0x10, 0x10, 0x10],
        "s": [0x00, 0x00, 0x0F, 0x10, 0x0E, 0x01, 0x1E],
        "t": [0x08, 0x08, 0x1C, 0x08, 0x08, 0x09, 0x06],
        "u": [0x00, 0x00, 0x11, 0x11, 0x11, 0x13, 0x0D],
        "v": [0x00, 0x00, 0x11, 0x11, 0x11, 0x0A, 0x04],
        "w": [0x00, 0x00, 0x11, 0x11, 0x15, 0x15, 0x0A],
        "x": [0x00, 0x00, 0x11, 0x0A, 0x04, 0x0A, 0x11],
        "y": [0x00, 0x11, 0x11, 0x11, 0x0F, 0x01, 0x0E],
        "z": [0x00, 0x00, 0x1F, 0x02, 0x04, 0x08, 0x1F],
        ]

        static func normalize(_ c: Character) -> Character {
            switch c {
            case "\u{00b7}", "\u{2022}", "\u{2013}", "\u{2014}", "\u{2015}": return "-"
            case "\u{2018}", "\u{2019}", "\u{201A}", "\u{201B}", "\u{02BC}", "\u{2032}": return "'"
            case "\u{201C}", "\u{201D}", "\u{201E}", "\u{2033}": return "\""
            case "\u{00A0}", "\u{2007}", "\u{202F}", "\u{2009}": return " "
            case "\u{2265}": return ">"
            default:
                if let a = c.asciiValue, a >= 32, a <= 126 { return c }
                return "?"
            }
        }

        static func glyph(_ c: Character) -> [UInt8] { glyphs[normalize(c)] ?? glyphs["?"]! }

        static func width(_ text: String, _ scale: Int) -> Int { text.isEmpty ? 0 : text.count * 6 * scale - scale }

        static func draw(_ text: String, _ x0: Int, _ y0: Int, _ scale: Int, _ plot: (Int, Int) -> Void) {
            var cx = x0
            for raw in text {
                let g = glyph(raw)
                for row in 0..<7 {
                    let bits = g[row]
                    for col in 0..<5 where (bits >> UInt8(4 - col)) & 1 == 1 {
                        for dy in 0..<scale { for dx in 0..<scale { plot(cx + col * scale + dx, y0 + row * scale + dy) } }
                    }
                }
                cx += 6 * scale
            }
        }
    }
}
