import Foundation

/// RC-35 pure helpers. Same numbers, sentences, and log lines the Android BtrxRc35 is expected to share.
/// No radio, disk, or UI. The listen mode is not `BtrxScan` (that remains active Bluetooth scanning).
///
/// Scan / Ignore: Ignore never writes an app-ignore or a pod mute. It only suppresses cues while it
/// is on. The next report after Scan is turned on is shown, including a source first heard during Ignore.
///
/// RSSI trend: latest sample versus the mean of samples aged 3–8 s. Times are milliseconds.
/// Hysteresis is ±``trendDb`` (3 dB), so a 1 dB flicker is Steady. One sample, or no sample old enough, is Unknown.
///
/// Search ellipse: a filled ellipse for every visible source. An engine estimate is used even when it
/// is wider than the ±50 m display gate and before 8 effective reports. With no estimate, a provisional
/// ellipse starts large (semi-major at least 120 m, or the along-ray length, times 1/sqrt(reports))
/// and the minor axis is at least 80 m, until a real estimate replaces it. The drawn estimate is 2σ.
/// Semi-minor comes from the ray half-width (`sin` of that angle, at least 25% of the semi-major, at least 40 m).
/// Centre is the estimate, else the mid-point of the latest ray, else the last-heard / label point as a circle.
/// Quieter than LIVE_MS (5 s) and still inside DROP_MS (8 s): a faint ellipse. Older than DROP_MS: none,
/// unless the source is focused.
///
/// Heading: cue yaw is DJI SEI camera yaw (true north, camera azimuth minus 90), already pushed as pose yaw.
/// This file never treats a pod compass heading as the cue. `heading_src=pod_imu` only when the caller
/// says a trusted pod heading is actually used. Untrusted IMU (roll, dropout, uncalibrated mount, compass)
/// keeps `heading_src=dji_sei_cam` and makes the primary cue the trend.
public enum BtrxListenMode: String, Sendable, Equatable {
    case scan
    case ignore
}

public enum BtrxTrend: String, Sendable, Equatable {
    case stronger
    case weaker
    case steady
    case unknown

    /// Arrow token. Steady and unknown draw nothing next to the name.
    public var token: String {
        switch self {
        case .stronger: return "↑"
        case .weaker: return "↓"
        case .steady, .unknown: return ""
        }
    }

    public var logDir: String? {
        switch self {
        case .stronger: return "up"
        case .weaker: return "down"
        case .steady: return "flat"
        case .unknown: return nil
        }
    }

    /// Primary words when the pod IMU cannot be trusted. Unknown has no trend phrase.
    public var phrase: String? {
        switch self {
        case .stronger: return BtrxRc35.gettingStronger
        case .weaker: return BtrxRc35.gettingWeaker
        case .steady: return BtrxRc35.aboutTheSame
        case .unknown: return nil
        }
    }
}

public enum BtrxRc35 {
    public static let scan = "Scan"
    public static let ignore = "Ignore"
    public static let focus = "Focus"
    public static let dismiss = "Dismiss"
    /// Visible new-signal control. Accessibility stays ``dismiss``.
    public static let closeMark = "×"
    public static let next = "Next"
    public static let ignoringTitle = "BTRX IGNORING"
    public static let gettingStronger = "Getting stronger"
    public static let gettingWeaker = "Getting weaker"
    public static let aboutTheSame = "About the same"
    public static let headingDji = "dji_sei_cam"
    public static let headingPod = "pod_imu"
    public static let manufacturer = "Manufacturer"
    public static let model = "Model"
    public static let serial = "Serial"
    public static let firmware = "Firmware"
    public static let hardware = "Hardware"
    public static let addressPublic = "public"
    public static let addressRandom = "random"

    /// How long the visible new-signal card keeps the screen before a newer arrival may replace it.
    public static let panelLookMs: Int64 = 3_000
    /// Phone layout below this map width. Tablet at 600 pt and wider.
    public static let compactWidthPt: CGFloat = 600
    /// Trend window, milliseconds: samples at least this old and at most ``trendWindowMs``.
    public static let trendMinMs: Int64 = 3_000
    public static let trendWindowMs: Int64 = 8_000
    public static let trendDb = 3
    public static let suppressLogEvery = 16
    public static let headLogMs: Int64 = 1_000
    public static let watchingStrength = "Heard, watching strength"
    public static let headingDjiWords = "Heading: drone camera"
    public static let headingPodWords = "Heading: pod IMU"

    /// Provisional semi-axes. shrink is 1/sqrt(reports), never below 0.25.
    public static let provisionalMinMajorM = 120.0
    public static let provisionalMinMinorM = 80.0
    public static let noRayRadiusM = 400.0
    /// Display cap for a drawn search ellipse or estimate ring, 2-sigma semi-major metres.
    /// The engine may still publish an estimate up to `est_max_axis_2s_m` (160).
    public static let ellipseMaxEstimateMajorM = 100.0
    /// A drawn estimate stays visible until its 2-sigma semi-major exceeds this.
    public static let ellipseEstimateHysteresisMajorM = 110.0
    /// Provisional (non-engine) 2-sigma semi-major above this is not drawn.
    public static let ellipseMaxProvisionalMajorM = ellipseMaxEstimateMajorM
    public static let shrinkFloor = 0.25
    public static let ellipseFillAlpha = 0.28
    public static let ellipseFaintFillAlpha = 0.08

    public static let listenIgnoreLog = "BBUI listen mode=ignore reason=user"
    public static let listenScanLog = "BBUI listen mode=scan reason=user"
    public static let listenLaunchLog = "BBUI listen mode=ignore reason=launch"
    public static let newSourceIgnore = "BBUI tap id=new_source_ignore"
    /// Unfocused ellipses dim after this, and leave after ``ellipseGoneMs``.
    public static let ellipseDimMs: Int64 = 60_000
    public static let ellipseGoneMs: Int64 = 600_000

    public static func listenDrop(src: Int, n: Int) -> String {
        "BBUI listen drop src=\(src) n=\(n)"
    }

    /// Compact Scan / Ignore chip. `IGNORE · N` counts distinct sources dropped this Ignore period.
    public static func listenChip(mode: BtrxListenMode, droppedSources: Int, focused: Bool, queued: Int) -> String {
        switch mode {
        case .ignore:
            return droppedSources > 0 ? "IGNORE · \(droppedSources)" : "IGNORE"
        case .scan:
            return focused && queued > 0 ? "SCAN · +\(queued) new" : "SCAN"
        }
    }

    public static func panelLog(key: UInt64, label: String) -> String { "BBUI panel new_source key=\(key) label=\(label)" }

    public static func trendLog(src: Int, dir: String, rssi: Int) -> String {
        "BBTREND src=\(src) dir=\(dir) rssi=\(rssi) dBm"
    }

    public static func headLog(src: String, reason: String) -> String {
        "BBHEAD src=\(src) imu=untrusted reason=\(reason)"
    }

    /// Wide: `BTRX IGNORING · 128 broadcasts from 14 sources`. Narrow: `IGNORING 128 / 14`.
    public static func ignoringLine(broadcasts: Int, sources: Int, compact: Bool) -> String {
        if compact { return "IGNORING \(broadcasts) / \(sources)" }
        return "\(ignoringTitle) · \(broadcasts) broadcasts from \(sources) sources"
    }

    public static func panelPosition(_ index: Int, _ count: Int) -> String { "\(index) of \(count)" }

    public static func headingCaption(_ src: String) -> String {
        if src == headingPod { return "\(headingPodWords) (heading_src=\(headingPod))" }
        return "\(headingDjiWords) (heading_src=\(headingDji))"
    }

    public static func bbhead(src: String, trust: ImuTrust) -> String {
        if trust.decision(podHeadingUsed: false).imuTrusted {
            return "BBHEAD src=\(src) imu=trusted"
        }
        return "BBHEAD src=\(src) imu=untrusted reason=\(trust.decision(podHeadingUsed: false).reason ?? "dropout")"
    }

    /// Show map, list, rays, panel, and focus cues. Ignore hides every source without writing a mute.
    /// In Scan, only an app-asked mute hides. STEER bit 5 and a full mute table do not.
    public static func showCues(mode: BtrxListenMode, own: Bool, row: Bool, user: Bool, rule: Bool, launch: Bool,
                                steerBit5: Bool, muteTableFull: Bool) -> Bool {
        if mode == .ignore { return false }
        let asked = BtrxRc34.appAsked(own: own, row: row, user: user, rule: rule, launch: launch)
        return !BtrxRc34.treatSteerMutedBit(appAsked: asked, steerBit5: steerBit5, muteTableFull: muteTableFull)
    }

    /// The listen toggle never takes a pod mute slot.
    public static func podMute(forListenMode mode: BtrxListenMode) -> Bool {
        _ = mode
        return false
    }

    /// Times are milliseconds. Mean of samples in [3 s, 8 s] before the latest. ±3 dB hysteresis.
    public static func trend(samples: [(Int64, Int)]) -> BtrxTrend {
        guard samples.count >= 2, let last = samples.last else { return .unknown }
        let window = samples.dropLast().filter { sample in
            let age = last.0 - sample.0
            return age >= trendMinMs && age <= trendWindowMs
        }
        guard !window.isEmpty else { return .unknown }
        let base = Double(window.reduce(0) { $0 + $1.1 }) / Double(window.count)
        let delta = Double(last.1) - base
        if delta >= Double(trendDb) { return .stronger }
        if delta <= -Double(trendDb) { return .weaker }
        return .steady
    }

    public struct WhereNext: Equatable, Sendable {
        public var primary: String
        public var secondary: String?
        public init(primary: String, secondary: String?) {
            self.primary = primary; self.secondary = secondary
        }
    }

    public static func trendSentence(_ trend: BtrxTrend, rssi: Int?) -> String {
        let words = trend.phrase ?? watchingStrength
        guard let rssi else { return words }
        return "\(words) · \(rssi) dBm"
    }

    /// Untrusted IMU: the trend sentence is primary. A direction or where-next line stays secondary.
    /// A went-quiet sentence stays primary either way.
    public static func whereNext(classic: String?, imuTrusted: Bool, trend: BtrxTrend, rssi: Int?) -> WhereNext {
        if !imuTrusted, let classic, classic.contains("went quiet") { return WhereNext(primary: classic, secondary: nil) }
        if imuTrusted { return WhereNext(primary: classic ?? trendSentence(trend, rssi: rssi), secondary: nil) }
        let secondary = classic.flatMap { text in
            (text.contains("Direction:") || text.hasPrefix("Where next:")) ? text : nil
        }
        return WhereNext(primary: trendSentence(trend, rssi: rssi), secondary: secondary)
    }

    public struct HeadingDecision: Equatable, Sendable {
        public var source: String
        public var imuTrusted: Bool
        public var reason: String?
        /// `BBHEAD …` while the IMU is untrusted. Nil when it is trusted.
        public var logLine: String?
        public init(source: String, imuTrusted: Bool, reason: String?, logLine: String?) {
            self.source = source; self.imuTrusted = imuTrusted; self.reason = reason; self.logLine = logLine
        }
    }

    /// `podHeadingUsed` is true only when the caller really steers from a trusted pod heading.
    /// This app does not: cue yaw is DJI SEI. Untrusted reasons win in the order roll, dropout, uncal, compass.
    public static func heading(rollDistrusted: Bool, dropout: Bool, uncalibrated: Bool, compassUntrusted: Bool,
                               podHeadingUsed: Bool) -> HeadingDecision {
        let reason: String?
        if rollDistrusted { reason = "roll_distrusted" }
        else if dropout { reason = "dropout" }
        else if uncalibrated { reason = "uncal" }
        else if compassUntrusted { reason = "compass" }
        else { reason = nil }
        let trusted = reason == nil
        let source = (trusted && podHeadingUsed) ? headingPod : headingDji
        let log = reason.map { headLog(src: source, reason: $0) }
        return HeadingDecision(source: source, imuTrusted: trusted, reason: reason, logLine: log)
    }

    /// Same readiness ids RC-32 / RC-33 already surface. The caller applies the 10 s dropout hold first.
    public static func imuTrust(_ input: BtrxReadiness.Input, report: BtrxReadiness.Report) -> ImuTrust {
        let ids = Set((report.fails + report.advisories).map(\.id))
        let fails = Set(report.fails.map(\.id))
        return ImuTrust(
            rollDistrusted: input.rollDistrusted || ids.contains("imu_roll"),
            dropout: fails.contains("imu_ok"),
            uncalibrated: fails.contains("imu_mount"),
            compassUntrusted: ids.contains("imu_compass") || ids.contains("imu_compass_live"))
    }

    public struct ImuTrust: Equatable, Sendable {
        public var rollDistrusted: Bool
        public var dropout: Bool
        public var uncalibrated: Bool
        public var compassUntrusted: Bool
        public init(rollDistrusted: Bool = false, dropout: Bool = false, uncalibrated: Bool = false, compassUntrusted: Bool = false) {
            self.rollDistrusted = rollDistrusted; self.dropout = dropout
            self.uncalibrated = uncalibrated; self.compassUntrusted = compassUntrusted
        }

        public func decision(podHeadingUsed: Bool) -> HeadingDecision {
            BtrxRc35.heading(rollDistrusted: rollDistrusted, dropout: dropout, uncalibrated: uncalibrated,
                             compassUntrusted: compassUntrusted, podHeadingUsed: podHeadingUsed)
        }
    }

    /// Blank and whitespace-only strings are omitted.
    public static func deviceInfoRows(manufacturer: String?, model: String?, serial: String?,
                                      firmware: String?, hardware: String?) -> [String] {
        var rows: [String] = []
        func add(_ title: String, _ value: String?) {
            guard let text = value?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty else { return }
            rows.append("\(title): \(text)")
        }
        add(Self.manufacturer, manufacturer)
        add(Self.model, model)
        add(Self.serial, serial)
        add(Self.firmware, firmware)
        add(Self.hardware, hardware)
        return rows
    }

    public static func deviceInfoRows(_ info: BtrxDeviceInfo?) -> [String] {
        guard let info else { return [] }
        return deviceInfoRows(manufacturer: info.manufacturerName, model: info.modelNumber, serial: info.serialNumber,
                              firmware: info.firmwareRevision, hardware: info.hardwareRevision)
    }

    /// `First seen N s ago`.
    public static func firstSeen(ageS: Int64) -> String { "First seen \(ageS) s ago" }

    /// Named maker, else `0x` company id. Zero and blank are omitted.
    public static func companyText(maker: String?, companyId: Int) -> String? {
        if let maker = maker?.trimmingCharacters(in: .whitespacesAndNewlines), !maker.isEmpty { return maker }
        if companyId == 0 { return nil }
        return String(format: "0x%04X", companyId)
    }

    /// `public` or `random`. No raw address.
    public static func addressWords(_ addrType: Int) -> String? {
        switch addrType {
        case 0: return addressPublic
        case 1, 2, 3: return addressRandom
        default: return nil
        }
    }

    /// Same order as Android: drop 0, keep the first of each id.
    public static func servicesLine(_ ids: [Int]) -> String? {
        var seen = Set<Int>()
        var unique: [Int] = []
        for id in ids where id != 0 {
            if seen.insert(id).inserted { unique.append(id) }
        }
        guard !unique.isEmpty else { return nil }
        let text = unique.map { String(format: "0x%04X", $0 & 0xFFFF) }.joined(separator: ", ")
        return "Services: \(text)"
    }

    public static func distanceLine(meters: Double?) -> String? {
        guard let meters else { return nil }
        return String(format: "%.1f m from the drone", locale: Locale(identifier: "en_US_POSIX"), meters)
    }

    public static func destination(lat: Double, lon: Double, bearingDeg: Double, meters: Double) -> (lat: Double, lon: Double) {
        let r = 6_371_008.8
        let d = meters / r
        let br = bearingDeg * .pi / 180
        let p1 = lat * .pi / 180
        let l1 = lon * .pi / 180
        let p2 = asin(sin(p1) * cos(d) + cos(p1) * sin(d) * cos(br))
        let l2 = l1 + atan2(sin(br) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
        return (p2 * 180 / .pi, l2 * 180 / .pi)
    }

    /// 1/sqrt(reports), never below 0.25. One report does not shrink.
    public static func shrink(reports: Int) -> Double {
        max(shrinkFloor, 1.0 / sqrt(Double(max(reports, 1))))
    }

    public struct SearchEllipse: Equatable, Sendable {
        public var lat: Double
        public var lon: Double
        public var majorM: Double
        public var minorM: Double
        public var axisDeg: Double
        public var rgb: UInt32
        public var lines: [String]
        public var provisional: Bool
        /// `provisional large` or `estimate`.
        public var kind: String
        public var faint: Bool
        public var fillAlpha: Double
        public init(lat: Double, lon: Double, majorM: Double, minorM: Double, axisDeg: Double, rgb: UInt32,
                    lines: [String], provisional: Bool, kind: String, faint: Bool, fillAlpha: Double) {
            self.lat = lat; self.lon = lon; self.majorM = majorM; self.minorM = minorM; self.axisDeg = axisDeg
            self.rgb = rgb; self.lines = lines; self.provisional = provisional; self.kind = kind
            self.faint = faint; self.fillAlpha = fillAlpha
        }
    }

    public struct EllipseRequest: Equatable, Sendable {
        public var show: Bool
        public var focused: Bool
        public var ageUs: Int64
        public var reports: Int
        public var rgb: UInt32
        public var lines: [String]
        public var estimateLat: Double?
        public var estimateLon: Double?
        public var estimateMajorM: Double?
        public var estimateMinorM: Double?
        public var estimateAxisDeg: Double?
        public var rayLat: Double?
        public var rayLon: Double?
        public var rayBearingDeg: Double?
        public var rayLengthM: Double?
        public var rayHalfWidthDeg: Double?
        public var fallbackLat: Double?
        public var fallbackLon: Double?
        public init(show: Bool, focused: Bool = false, ageUs: Int64, reports: Int, rgb: UInt32 = 0, lines: [String] = [],
                    estimateLat: Double? = nil, estimateLon: Double? = nil, estimateMajorM: Double? = nil,
                    estimateMinorM: Double? = nil, estimateAxisDeg: Double? = nil, rayLat: Double? = nil,
                    rayLon: Double? = nil, rayBearingDeg: Double? = nil, rayLengthM: Double? = nil,
                    rayHalfWidthDeg: Double? = nil, fallbackLat: Double? = nil, fallbackLon: Double? = nil) {
            self.show = show; self.focused = focused; self.ageUs = ageUs; self.reports = reports; self.rgb = rgb
            self.lines = lines; self.estimateLat = estimateLat; self.estimateLon = estimateLon
            self.estimateMajorM = estimateMajorM; self.estimateMinorM = estimateMinorM
            self.estimateAxisDeg = estimateAxisDeg; self.rayLat = rayLat; self.rayLon = rayLon
            self.rayBearingDeg = rayBearingDeg; self.rayLengthM = rayLengthM; self.rayHalfWidthDeg = rayHalfWidthDeg
            self.fallbackLat = fallbackLat; self.fallbackLon = fallbackLon
        }
    }

    /// `estimateMajorM` / `estimateMinorM` are 1σ semi-axes. The drawable ellipse is 2σ.
    /// A request with no engine estimate draws nothing: a single ray is a direction cue, not an area.
    /// `displayCapM` is the 2-sigma semi-major above which an engine estimate is not drawn.
    public static func searchEllipse(_ request: EllipseRequest, displayCapM: Double = ellipseMaxEstimateMajorM) -> SearchEllipse? {
        if !request.show && !request.focused { return nil }
        let ageMs = request.ageUs / 1_000
        if !request.focused && ageMs >= ellipseGoneMs { return nil }
        let faint = ageMs > ellipseDimMs
        let fill = faint ? ellipseFaintFillAlpha : ellipseFillAlpha
        if let lat = request.estimateLat, let lon = request.estimateLon,
           let major1 = request.estimateMajorM, let minor1 = request.estimateMinorM, major1 > 0, minor1 > 0 {
            let major2s = 2 * major1
            guard major2s <= displayCapM else { return nil }
            return SearchEllipse(lat: lat, lon: lon, majorM: major2s, minorM: 2 * minor1,
                                 axisDeg: request.estimateAxisDeg ?? 0, rgb: request.rgb, lines: request.lines,
                                 provisional: false, kind: "estimate", faint: faint, fillAlpha: fill)
        }
        return nil
    }

    /// "N reports", plus " · last heard m:ss ago" once `lastHeardUs` is more than
    /// `BtrxQuietReason.quietS` old. The phrase matches `BtrxBearingView.panelHeard`.
    public static func reportsLine(_ reports: Int, nowUs: Int64, lastHeardUs: Int64) -> String {
        let base = "\(reports) reports"
        let ageS = BtrxStaleness.ageS(nowUs: nowUs, thenUs: lastHeardUs)
        if ageS <= BtrxQuietReason.quietS { return base }
        return "\(base) · last heard \(BtrxQuietReason.clockSeconds(ageS)) ago"
    }

    public static func ellipseLines(name: String, trend: BtrxTrend, rssi: Int?, reports: Int,
                                    nowUs: Int64? = nil, lastHeardUs: Int64? = nil) -> [String] {
        let word: String
        switch trend {
        case .stronger: word = "stronger"
        case .weaker: word = "weaker"
        case .steady: word = "steady"
        case .unknown: word = "rssi"
        }
        let rssiBit = rssi.map { "\($0) dBm" } ?? ""
        let reportsText: String
        if let nowUs, let lastHeardUs {
            reportsText = reportsLine(reports, nowUs: nowUs, lastHeardUs: lastHeardUs)
        } else {
            reportsText = "\(reports) reports"
        }
        return [name, "\(word) \(rssiBit)".trimmingCharacters(in: .whitespaces), reportsText]
    }

    public static func searchEllipse(_ source: BtrxBearingSource, nowUs: Int64, trend: BtrxTrend, focused: Bool, show: Bool, name: String? = nil, displayGate: Bool = true) -> SearchEllipse? {
        let rssi = source.lastRssiDbm.map { "\($0) dBm" } ?? ""
        let word: String
        switch trend {
        case .stronger: word = "stronger"
        case .weaker: word = "weaker"
        case .steady: word = "steady"
        case .unknown: word = "rssi"
        }
        let lines = [name ?? source.uiName, "\(word) \(rssi)".trimmingCharacters(in: .whitespaces),
                     reportsLine(max(source.reportsIn, source.reportsUsed), nowUs: nowUs, lastHeardUs: source.lastHeardUs)]
        var request = EllipseRequest(show: show, focused: focused, ageUs: max(Int64(0), nowUs - source.lastHeardUs),
                                     reports: max(source.reportsIn, source.reportsUsed, 1), rgb: source.rgb, lines: lines)
        var displayCapM = ellipseMaxEstimateMajorM
        if let e = source.estimate {
            let major2s = Double(e.axisMajor1sM) * 2
            if displayGate {
                let previously = BtrxEstimateDisplayState.shared.previouslyShown(key: source.key)
                guard BtrxEstimateDisplayState.shared.allows(key: source.key, plusMinus2sM: major2s) else { return nil }
                displayCapM = BtrxEstimateDisplayGate.capM(previouslyShown: previously)
            } else {
                displayCapM = .infinity
            }
            request.estimateLat = e.lat
            request.estimateLon = e.lon
            request.estimateMajorM = Double(e.axisMajor1sM)
            request.estimateMinorM = Double(e.axisMinor1sM)
            request.estimateAxisDeg = Double(e.axisMajorDeg)
        }
        if let estimated = searchEllipse(request, displayCapM: displayCapM) { return estimated }
        guard source.estimate == nil, request.show || request.focused else { return nil }
        let ageMs = request.ageUs / 1_000
        if !request.focused && ageMs >= ellipseGoneMs { return nil }
        guard let fit = BtrxEllipseCache.shared.get(source.key),
              fit.majorM <= ellipseMaxProvisionalMajorM else { return nil }
        let faint = ageMs > ellipseDimMs
        return SearchEllipse(lat: fit.lat, lon: fit.lon, majorM: fit.majorM, minorM: fit.minorM,
                             axisDeg: fit.axisDeg, rgb: source.rgb, lines: lines, provisional: true,
                             kind: "provisional", faint: faint,
                             fillAlpha: faint ? ellipseFaintFillAlpha : ellipseFillAlpha)
    }
}

/// In-memory Scan / Ignore for this process. Not written to disk.
/// The app calls ``beginLaunch`` so every launch starts at Ignore. Tests leave the default at Scan
/// until they opt in, so a bearing-layer test still feeds the engine.
public final class BtrxListenSession: @unchecked Sendable {
    public static let shared = BtrxListenSession()
    private let lock = NSLock()
    private var value = BtrxListenMode.scan
    private var launched = false
    private var scanEpoch = 0
    private var consumedEpoch = 0
    private var broadcasts = 0
    private var sources = Set<Int>()
    private var per: [Int: Int] = [:]
    public init() {}
    public var mode: BtrxListenMode {
        lock.lock(); defer { lock.unlock() }; return value
    }
    public var droppedSources: Int {
        lock.lock(); defer { lock.unlock() }; return sources.count
    }
    public var droppedBroadcasts: Int {
        lock.lock(); defer { lock.unlock() }; return broadcasts
    }

    /// First call in a process: Ignore, and the launch log line. Later calls do nothing.
    public func beginLaunch() -> String? {
        lock.lock(); defer { lock.unlock() }
        guard !launched else { return nil }
        launched = true
        value = .ignore
        broadcasts = 0
        sources = []
        per = [:]
        return BtrxRc35.listenLaunchLog
    }

    /// User toggle. Ignore→Scan bumps the epoch the bearing layer consumes to reset the engine.
    public func setUserMode(_ mode: BtrxListenMode) {
        lock.lock()
        if value != mode {
            if value == .ignore && mode == .scan { scanEpoch += 1 }
            if mode == .ignore {
                broadcasts = 0
                sources = []
                per = [:]
            }
            value = mode
        }
        lock.unlock()
    }

    /// One dropped source report while Ignore is on. The line is every 16th drop of that source.
    public func noteDrop(src: Int) -> String? {
        lock.lock(); defer { lock.unlock() }
        guard value == .ignore, src != 0 else { return nil }
        broadcasts += 1
        sources.insert(src)
        let n = (per[src] ?? 0) + 1
        per[src] = n
        if n % BtrxRc35.suppressLogEvery == 0 { return BtrxRc35.listenDrop(src: src, n: n) }
        return nil
    }

    /// True once after each user switch to Scan. The bearing queue resets the engine on that edge.
    public func takeScanReset() -> Bool {
        lock.lock(); defer { lock.unlock() }
        guard scanEpoch != consumedEpoch else { return false }
        consumedEpoch = scanEpoch
        return true
    }

    public func resetForTest() {
        lock.lock()
        value = .scan
        launched = false
        scanEpoch = 0
        consumedEpoch = 0
        broadcasts = 0
        sources = []
        per = [:]
        lock.unlock()
    }
}

/// Latest trend per source, so the map overlay can label an ellipse without owning the RSSI history.
public final class BtrxTrendCache: @unchecked Sendable {
    public static let shared = BtrxTrendCache()
    private let lock = NSLock()
    private var values: [UInt64: BtrxTrend] = [:]
    public init() {}
    public func set(_ key: UInt64, _ trend: BtrxTrend) {
        lock.lock(); values[key] = trend; lock.unlock()
    }
    public func get(_ key: UInt64) -> BtrxTrend {
        lock.lock(); defer { lock.unlock() }; return values[key] ?? .unknown
    }
    public func clear() {
        lock.lock(); values.removeAll(); lock.unlock()
    }
}

/// IMU trust the bearing layer reads when it logs BBHEAD. The Desk Pod model publishes it.
public enum BtrxImuTrustFeed {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var sample = BtrxRc35.ImuTrust()
    public static func publish(_ trust: BtrxRc35.ImuTrust) {
        lock.lock(); sample = trust; lock.unlock()
    }
    public static func read() -> BtrxRc35.ImuTrust {
        lock.lock(); defer { lock.unlock() }; return sample
    }
}

/// Counts while Ignore is on. Reset on entry to Ignore. Does not mute.
public enum BtrxListenGate {
    public struct State: Equatable, Sendable {
        public var mode = BtrxListenMode.scan
        public var broadcasts = 0
        public var sourceIds = Set<Int>()
        public var perSource: [Int: Int] = [:]
        public var lastUs: [UInt64: Int64] = [:]
        public init() {}
    }

    public struct Noted: Equatable, Sendable {
        public var state: State
        public var logs: [String]
        public init(state: State, logs: [String]) { self.state = state; self.logs = logs }
    }

    public static func setMode(_ state: State, to mode: BtrxListenMode) -> Noted {
        var state = state
        guard state.mode != mode else { return Noted(state: state, logs: []) }
        state.mode = mode
        if mode == .ignore {
            state.broadcasts = 0
            state.sourceIds = []
            state.perSource = [:]
        }
        let log = mode == .ignore ? BtrxRc35.listenIgnoreLog : BtrxRc35.listenScanLog
        return Noted(state: state, logs: [log])
    }

    /// One new `tUs` while Ignore is on counts as one suppressed broadcast.
    public static func note(_ state: State, sightings: [BtrxNewSignalPanel.Sighting]) -> Noted {
        var state = state
        var logs: [String] = []
        if state.mode != .ignore {
            for s in sightings { state.lastUs[s.key] = s.tUs }
            return Noted(state: state, logs: logs)
        }
        for s in sightings {
            if state.lastUs[s.key] == s.tUs { continue }
            state.lastUs[s.key] = s.tUs
            let id = s.srcId != 0 ? s.srcId : Int(truncatingIfNeeded: s.key)
            state.broadcasts += 1
            state.sourceIds.insert(id)
            let n = (state.perSource[id] ?? 0) + 1
            state.perSource[id] = n
            if n % BtrxRc35.suppressLogEvery == 0 {
                logs.append(BtrxRc35.listenDrop(src: id, n: n))
            }
        }
        return Noted(state: state, logs: logs)
    }
}

/// New-signal panel. One card stays until Focus, Ignore, or Dismiss. No timer. Newest is shown when
/// the current card has had ``BtrxRc35/panelLookMs``; otherwise the arrival waits and N grows.
/// The first snapshot a view seeds is not a dump. A source heard during Ignore is offered on its
/// first report after Scan, not as a stack of cards at the moment of the switch.
public enum BtrxNewSignalPanel {
    public struct Sighting: Equatable, Sendable {
        public var key: UInt64
        public var srcId: Int
        public var label: String
        public var tUs: Int64
        public var cues: Bool
        public var distanceM: Double?
        public var firstHeardUs: Int64
        public init(key: UInt64, srcId: Int, label: String, tUs: Int64, cues: Bool, distanceM: Double? = nil, firstHeardUs: Int64? = nil) {
            self.key = key; self.srcId = srcId; self.label = label; self.tUs = tUs; self.cues = cues
            self.distanceM = distanceM
            self.firstHeardUs = firstHeardUs ?? tUs
        }
    }

    public struct Item: Equatable, Sendable {
        public var key: UInt64
        public var srcId: Int
        public var label: String
        public var enqueuedMs: Int64
        public var distanceM: Double?
        public init(key: UInt64, srcId: Int, label: String, enqueuedMs: Int64, distanceM: Double?) {
            self.key = key; self.srcId = srcId; self.label = label; self.enqueuedMs = enqueuedMs
            self.distanceM = distanceM
        }
    }

    public enum Action: Sendable { case focus, ignore, dismiss, next }

    public struct State: Equatable, Sendable {
        public var seeded = false
        public var items: [Item] = []
        public var cursor = 0
        public var visibleSinceMs: Int64 = 0
        public var closed = Set<UInt64>()
        public var offered = Set<UInt64>()
        public var seen = Set<UInt64>()
        public var heardDuringIgnore = Set<UInt64>()
        public var logged = Set<UInt64>()
        public var lastUs: [UInt64: Int64] = [:]
        public init() {}

        public var visible: Item? {
            guard !items.isEmpty else { return nil }
            return items[min(cursor, items.count - 1)]
        }
    }

    public struct Step: Equatable, Sendable {
        public var state: State
        public var visible: Item?
        public var index: Int
        public var count: Int
        public var actions: [String]
        public var logs: [String]
        public init(state: State, visible: Item?, index: Int, count: Int, actions: [String], logs: [String]) {
            self.state = state; self.visible = visible; self.index = index; self.count = count
            self.actions = actions; self.logs = logs
        }
    }

    /// Sources already older than the live window are not announced when the map opens.
    /// A source first heard inside that window can still open the panel.
    public static func seed(_ state: State, sightings: [Sighting], mode: BtrxListenMode, nowUs: Int64 = 0) -> State {
        var state = state
        state.seeded = true
        for s in sightings {
            if max(Int64(0), nowUs - s.firstHeardUs) <= BtrxRc34.liveUs { continue }
            state.seen.insert(s.key)
            state.lastUs[s.key] = s.tUs
            if mode == .ignore { state.heardDuringIgnore.insert(s.key) }
        }
        return state
    }

    public static func step(state: State, nowMs: Int64, mode: BtrxListenMode, sightings: [Sighting], focused: Bool = false) -> Step {
        var state = state
        for s in sightings {
            let fresh = state.lastUs[s.key] != s.tUs
            state.lastUs[s.key] = s.tUs
            if mode == .ignore {
                state.heardDuringIgnore.insert(s.key)
                state.seen.insert(s.key)
                continue
            }
            let eligible = s.cues && !state.closed.contains(s.key) && !state.offered.contains(s.key)
            let brandNew = !state.seen.contains(s.key)
            let firstShown = state.heardDuringIgnore.contains(s.key) && fresh
            if eligible && (brandNew || firstShown) {
                enqueue(&state, sighting: s, nowMs: nowMs)
            }
            state.seen.insert(s.key)
        }
        if focused { state.cursor = 0 }
        return finish(state, mode: mode, focused: focused)
    }

    /// Ignore→Scan: the queue starts empty. Sources the user already dismissed stay dismissed.
    public static func clearForScan(_ state: State) -> State {
        var state = state
        state.items = []
        state.cursor = 0
        state.heardDuringIgnore = []
        state.seen = state.closed
        state.offered = state.closed
        return state
    }

    public static func act(_ state: State, _ action: Action, nowMs: Int64, mode: BtrxListenMode) -> Step {
        var state = state
        guard !state.items.isEmpty else { return finish(state, mode: mode) }
        let cursor = min(state.cursor, state.items.count - 1)
        let item = state.items[cursor]
        var log: String?
        switch action {
        case .next:
            guard state.items.count > 1 else { return finish(state, mode: mode) }
            state.cursor = (cursor + 1) % state.items.count
            state.visibleSinceMs = nowMs
        case .focus, .ignore, .dismiss:
            state.closed.insert(item.key)
            state.items.remove(at: cursor)
            state.cursor = state.items.isEmpty ? 0 : min(cursor, state.items.count - 1)
            state.visibleSinceMs = nowMs
            switch action {
            case .focus: log = BtrxRc33.toastFocus
            case .ignore: log = BtrxRc35.newSourceIgnore
            case .dismiss: log = BtrxRc33.toastDismiss
            case .next: break
            }
        }
        var step = finish(state, mode: mode)
        if let log { step = Step(state: step.state, visible: step.visible, index: step.index, count: step.count, actions: step.actions, logs: [log] + step.logs) }
        return step
    }

    private static func enqueue(_ state: inout State, sighting: Sighting, nowMs: Int64) {
        if state.items.contains(where: { $0.key == sighting.key }) || state.offered.contains(sighting.key) { return }
        let item = Item(key: sighting.key, srcId: sighting.srcId, label: sighting.label, enqueuedMs: nowMs, distanceM: sighting.distanceM)
        if state.items.isEmpty {
            state.items = [item]
            state.cursor = 0
            state.visibleSinceMs = nowMs
        } else if nowMs - state.visibleSinceMs >= BtrxRc35.panelLookMs {
            state.items.insert(item, at: 0)
            state.cursor = 0
            state.visibleSinceMs = nowMs
        } else {
            state.items.insert(item, at: 0)
            state.cursor += 1
        }
        state.offered.insert(sighting.key)
    }

    private static func finish(_ state: State, mode: BtrxListenMode, focused: Bool = false) -> Step {
        var state = state
        let count = state.items.count
        let visible = mode == .scan && !focused ? state.visible : nil
        var logs: [String] = []
        if let visible, !state.logged.contains(visible.key) {
            state.logged.insert(visible.key)
            logs.append(BtrxRc35.panelLog(key: visible.key, label: visible.label))
        }
        let index = visible == nil || count == 0 ? 0 : min(state.cursor, count - 1) + 1
        var actions: [String] = []
        if visible != nil {
            actions = [BtrxRc35.focus, BtrxRc35.ignore, BtrxRc35.closeMark]
        }
        return Step(state: state, visible: visible, index: index, count: count, actions: actions, logs: logs)
    }
}

public struct BtrxNewSignalContent: Equatable, Sendable {
    public var title: String
    public var rows: [String]
    public var trend: BtrxTrend
    public init(title: String, rows: [String], trend: BtrxTrend) {
        self.title = title; self.rows = rows; self.trend = trend
    }
}

extension BtrxRc35 {
    /// Rows the new-signal panel and the inspect card can show. Empty optionals are left out.
    public static func signalContent(label: String, company: String?, kind: String?, addrType: Int, rssi: Int?,
                                     trend: BtrxTrend, firstSeenAgeS: Int64?, distanceM: Double?, reports: Int?,
                                     serviceIds: [Int], info: BtrxDeviceInfo?) -> BtrxNewSignalContent {
        var rows: [String] = []
        if let company, !company.isEmpty { rows.append("Company: \(company)") }
        if let kind, !kind.isEmpty, kind != BtrxRc34.kindUnknown { rows.append(kind) }
        if let address = addressWords(addrType) { rows.append("Address: \(address)") }
        rows.append(trendSentence(trend, rssi: rssi))
        if let firstSeenAgeS { rows.append(firstSeen(ageS: firstSeenAgeS)) }
        if let line = distanceLine(meters: distanceM) { rows.append(line) }
        if let reports { rows.append("\(reports) reports") }
        if let services = servicesLine(serviceIds) { rows.append(services) }
        rows.append(contentsOf: deviceInfoRows(info))
        return BtrxNewSignalContent(title: label, rows: rows, trend: trend)
    }

    public static func replay(_ rows: [BtrxRc35Replay.Row]) -> [BtrxRc35Replay.Result] {
        BtrxRc35Replay.replay(rows)
    }
}

/// What the UI would show for a script of sightings. Replay starts unseeded, so the first Scan sighting can open the panel.
public enum BtrxRc35Replay {
    public struct Row: Equatable, Sendable {
        public var tMs: Int64
        public var mode: BtrxListenMode
        public var key: UInt64
        public var srcId: Int
        public var label: String
        public var rssi: Int
        public var own = false
        public var rowIgnore = false
        public var userMute = false
        public var rule = false
        public var launch = false
        public var steerBit5 = false
        public var muteTableFull = false
        public var rollDistrusted = false
        public var dropout = false
        public var uncalibrated = false
        public var compassUntrusted = false
        public var headingDeg: Double?
        public var rayDeg: Double?
        public var rayAgeMs: Int64 = 0
        public var rayLengthM: Double = 400
        public var rayHalfWidthDeg: Double = 3
        public var report = true
        public var rayLat: Double = 39.153069
        public var rayLon: Double = -121.131366
        public var reports: Int = 1
        public var effectiveReports: Float = 1
        public var ambiguous = false
        public var hasEstimate = false
        public var estLat: Double = 0
        public var estLon: Double = 0
        public var estMajorM: Double = 0
        public var estMinorM: Double = 0
        public var estAxisDeg: Double = 0
        public var distanceM: Double?
        public init(tMs: Int64, mode: BtrxListenMode, key: UInt64, srcId: Int, label: String, rssi: Int) {
            self.tMs = tMs; self.mode = mode; self.key = key; self.srcId = srcId; self.label = label; self.rssi = rssi
        }
    }

    public struct Result: Equatable, Sendable {
        public var mode: BtrxListenMode
        public var cueSuppressed: Bool
        public var panelVisible: Bool
        public var panelActions: [String]
        public var trend: String
        public var headingSrc: String
        public var primaryCue: String
        public var ellipseMajor: Double?
        public var ellipseMinor: Double?
        public var ellipseKind: String?
        public var listShown: Bool
        public var podMuted: Bool
        public var broadcasts: Int
        public var distinctSources: Int
        public var distance: String?
        public var provisionalLarge: Bool
        public init(mode: BtrxListenMode, cueSuppressed: Bool, panelVisible: Bool, panelActions: [String], trend: String,
                    headingSrc: String, primaryCue: String, ellipseMajor: Double?, ellipseMinor: Double?, ellipseKind: String?,
                    listShown: Bool, podMuted: Bool, broadcasts: Int, distinctSources: Int, distance: String?,
                    provisionalLarge: Bool) {
            self.mode = mode; self.cueSuppressed = cueSuppressed; self.panelVisible = panelVisible
            self.panelActions = panelActions; self.trend = trend; self.headingSrc = headingSrc
            self.primaryCue = primaryCue; self.ellipseMajor = ellipseMajor; self.ellipseMinor = ellipseMinor
            self.ellipseKind = ellipseKind; self.listShown = listShown; self.podMuted = podMuted
            self.broadcasts = broadcasts; self.distinctSources = distinctSources
            self.distance = distance; self.provisionalLarge = provisionalLarge
        }
    }

    public static func replay(_ rows: [Row]) -> [Result] {
        var panel = BtrxNewSignalPanel.State()
        var samples: [UInt64: [(Int64, Int)]] = [:]
        var mode = BtrxListenMode.scan
        var broadcasts = 0
        var sources = Set<Int>()
        return rows.map { row in
            if row.mode != mode {
                mode = row.mode
                if mode == .ignore {
                    broadcasts = 0
                    sources = []
                }
            }
            let decision = BtrxRc35.heading(rollDistrusted: row.rollDistrusted, dropout: row.dropout, uncalibrated: row.uncalibrated,
                                           compassUntrusted: row.compassUntrusted, podHeadingUsed: false)
            guard row.report else {
                return Result(mode: mode, cueSuppressed: true, panelVisible: false, panelActions: [], trend: "unknown",
                              headingSrc: decision.source, primaryCue: "", ellipseMajor: nil, ellipseMinor: nil, ellipseKind: nil,
                              listShown: false, podMuted: false, broadcasts: broadcasts, distinctSources: sources.count,
                              distance: nil, provisionalLarge: false)
            }
            var history = samples[row.key] ?? []
            history.append((row.tMs, row.rssi))
            samples[row.key] = history
            let trend = BtrxRc35.trend(samples: history)
            let explicit = row.own || row.rowIgnore || row.userMute || row.rule || row.launch
            if mode == .ignore && !explicit {
                broadcasts += 1
                if row.srcId != 0 { sources.insert(row.srcId) }
            }
            let cues = BtrxRc35.showCues(mode: mode, own: row.own, row: row.rowIgnore, user: row.userMute, rule: row.rule,
                                        launch: row.launch, steerBit5: row.steerBit5, muteTableFull: row.muteTableFull)
            let sighting = BtrxNewSignalPanel.Sighting(key: row.key, srcId: row.srcId, label: row.label,
                                                       tUs: row.tMs * 1_000, cues: cues, distanceM: row.distanceM)
            let step = BtrxNewSignalPanel.step(state: panel, nowMs: row.tMs, mode: mode, sightings: cues ? [sighting] : [])
            panel = step.state
            let direction = BtrxRc34.directionLine(rayCentreDeg: row.rayDeg, rayAgeMs: row.rayAgeMs, headingDeg: row.headingDeg,
                                                   ambiguous: row.ambiguous, effectiveReports: row.effectiveReports,
                                                   hasEstimate: row.hasEstimate, heardAgeMs: row.rayAgeMs)
            let classic = direction.map { BtrxRc33.whereNext($0) }
            let primary = cues
                ? BtrxRc35.whereNext(classic: classic, imuTrusted: decision.imuTrusted, trend: trend, rssi: row.rssi).primary
                : ""
            let ellipse = BtrxRc35.searchEllipse(BtrxRc35.EllipseRequest(
                show: cues, focused: false, ageUs: row.rayAgeMs * 1_000, reports: row.reports,
                estimateLat: row.hasEstimate ? row.estLat : nil, estimateLon: row.hasEstimate ? row.estLon : nil,
                estimateMajorM: row.hasEstimate ? row.estMajorM : nil, estimateMinorM: row.hasEstimate ? row.estMinorM : nil,
                estimateAxisDeg: row.hasEstimate ? row.estAxisDeg : nil,
                rayLat: row.rayDeg == nil ? nil : row.rayLat, rayLon: row.rayDeg == nil ? nil : row.rayLon,
                rayBearingDeg: row.rayDeg, rayLengthM: row.rayDeg == nil ? nil : row.rayLengthM,
                rayHalfWidthDeg: row.rayHalfWidthDeg))
            let panelUp = step.visible?.key == row.key
            let large = ellipse?.provisional == true && (ellipse?.majorM ?? 0) >= 200
            return Result(mode: mode, cueSuppressed: !cues, panelVisible: panelUp, panelActions: panelUp ? step.actions : [],
                          trend: trend.rawValue, headingSrc: decision.source, primaryCue: primary,
                          ellipseMajor: ellipse?.majorM, ellipseMinor: ellipse?.minorM, ellipseKind: ellipse?.kind,
                          listShown: cues, podMuted: false, broadcasts: broadcasts, distinctSources: sources.count,
                          distance: panelUp ? BtrxRc35.distanceLine(meters: row.distanceM) : nil, provisionalLarge: large)
        }
    }
}

/// Heading-error floor for both semi-axes of the 2-sigma search ellipse.
public enum BtrxEllipseFloor {
    /// Assumed, not measured; conservative until a measured estimate exists.
    public static let HEADING_SIGMA_DEG = 8.0

    /// `rangeM` metres times tan of ``HEADING_SIGMA_DEG``.
    public static func floorM(_ rangeM: Double) -> Double {
        rangeM * tan(HEADING_SIGMA_DEG * .pi / 180)
    }

    /// Great-circle metres from a ray apex to the fix. Nil when any coordinate is non-finite.
    public static func rangeM(apexLat: Double, apexLon: Double, fixLat: Double, fixLon: Double) -> Double? {
        guard apexLat.isFinite, apexLon.isFinite, fixLat.isFinite, fixLon.isFinite else { return nil }
        let earth = 6_371_008.8
        let p1 = apexLat * .pi / 180
        let p2 = fixLat * .pi / 180
        let dp = (fixLat - apexLat) * .pi / 180
        let dl = (fixLon - apexLon) * .pi / 180
        let h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        let d = 2 * earth * asin(min(1, sqrt(max(0, h))))
        return d.isFinite ? d : nil
    }

    /// Raises both 2-sigma semi-axes to at least ``floorM``. Major stays >= minor.
    /// A nil, negative, or non-finite range applies no floor.
    public static func apply(majorM: Double, minorM: Double, rangeM: Double?) -> (majorM: Double, minorM: Double) {
        guard let rangeM, rangeM.isFinite, rangeM >= 0 else { return (majorM, minorM) }
        let floor = floorM(rangeM)
        guard floor.isFinite else { return (majorM, minorM) }
        let major = max(majorM, floor)
        let minor = max(minorM, floor)
        if major < minor { return (minor, minor) }
        return (major, minor)
    }

    /// 1-sigma axes: half of the floored 2-sigma axes (`floor / 2` when the floor binds).
    public static func apply1s(major1sM: Double, minor1sM: Double, rangeM: Double?) -> (major1sM: Double, minor1sM: Double) {
        guard let rangeM, rangeM.isFinite, rangeM >= 0 else { return (major1sM, minor1sM) }
        let two = apply(majorM: major1sM * 2, minorM: minor1sM * 2, rangeM: rangeM)
        return (two.majorM / 2, two.minorM / 2)
    }
}

/// App-side ellipse from rays the engine already published. The C engine is unchanged.
/// A fit needs at least 3 rays, 50 m between aircraft positions, and 20° of bearing spread.
public enum BtrxRayFit {
    public struct Obs: Equatable, Sendable {
        public var lat: Double
        public var lon: Double
        public var bearingDeg: Double
        /// Bearing uncertainty in degrees. STEER rays use 1 so today's equal weight is unchanged.
        /// DETECT2 uses max(2 × the engine half-width, 25).
        public var sigmaDeg: Double
        /// How this observation counts toward the >= 3 ray gate. STEER is 1, DETECT2 is 0.5.
        public var rayCount: Double
        public var detect2: Bool
        public init(lat: Double, lon: Double, bearingDeg: Double, sigmaDeg: Double = 1, rayCount: Double = 1, detect2: Bool = false) {
            self.lat = lat; self.lon = lon; self.bearingDeg = bearingDeg
            self.sigmaDeg = sigmaDeg; self.rayCount = rayCount; self.detect2 = detect2
        }
    }

    public struct Ellipse: Equatable, Sendable {
        public var lat: Double
        public var lon: Double
        public var majorM: Double
        public var minorM: Double
        public var axisDeg: Double
        public var spreadDeg: Double
        public var rays: Int
        public var d2: Int
        public init(lat: Double, lon: Double, majorM: Double, minorM: Double, axisDeg: Double, spreadDeg: Double, rays: Int, d2: Int = 0) {
            self.lat = lat; self.lon = lon; self.majorM = majorM; self.minorM = minorM
            self.axisDeg = axisDeg; self.spreadDeg = spreadDeg; self.rays = rays; self.d2 = d2
        }
    }

    public static let minRays = 3
    public static let minBaselineM = 50.0
    public static let minSpreadDeg = 20.0

    public static func fit(_ obs: [Obs]) -> Ellipse? {
        let credit = obs.reduce(0.0) { $0 + $1.rayCount }
        guard credit >= Double(minRays) - 1e-9 else { return nil }
        let lat0 = obs.reduce(0.0) { $0 + $1.lat } / Double(obs.count)
        let lon0 = obs.reduce(0.0) { $0 + $1.lon } / Double(obs.count)
        let mPerDegLat = 111_320.0
        let mPerDegLon = 111_320.0 * cos(lat0 * .pi / 180)
        guard mPerDegLon.isFinite, abs(mPerDegLon) > 1 else { return nil }
        struct P { var e, n, theta: Double }
        let pts: [P] = obs.map { o in
            P(e: (o.lon - lon0) * mPerDegLon, n: (o.lat - lat0) * mPerDegLat, theta: o.bearingDeg * .pi / 180)
        }
        var maxD = 0.0
        for i in pts.indices {
            for j in pts.indices where j > i {
                maxD = max(maxD, hypot(pts[i].e - pts[j].e, pts[i].n - pts[j].n))
            }
        }
        guard maxD >= minBaselineM else { return nil }
        let spread = bearingSpread(obs.map(\.bearingDeg))
        guard spread >= minSpreadDeg else { return nil }
        var a00 = 0.0, a01 = 0.0, a11 = 0.0, b0 = 0.0, b1 = 0.0
        for (i, p) in pts.enumerated() {
            let sig = obs[i].sigmaDeg > 0 ? obs[i].sigmaDeg : 1
            let w = 1.0 / (sig * sig)
            let nE = cos(p.theta)
            let nN = -sin(p.theta)
            let np = nE * p.e + nN * p.n
            a00 += w * nE * nE
            a01 += w * nE * nN
            a11 += w * nN * nN
            b0 += w * nE * np
            b1 += w * nN * np
        }
        let det = a00 * a11 - a01 * a01
        guard abs(det) > 1e-8 else { return nil }
        let e = (b0 * a11 - b1 * a01) / det
        let n = (b1 * a00 - b0 * a01) / det
        let sigma = 250.0 * (minSpreadDeg / max(spread, minSpreadDeg))
        let s2 = sigma * sigma
        let m00 = s2 * a11 / det
        let m01 = s2 * -a01 / det
        let m11 = s2 * a00 / det
        let tr = m00 + m11
        let disc = sqrt(max(0, tr * tr / 4 - (m00 * m11 - m01 * m01)))
        let major = min(2_000, max(15, 2 * sqrt(max(1, tr / 2 + disc))))
        let minor = min(major, max(15, 2 * sqrt(max(1, tr / 2 - disc))))
        let axis = 0.5 * atan2(2 * m01, m00 - m11) * 180 / .pi
        return Ellipse(lat: lat0 + n / mPerDegLat, lon: lon0 + e / mPerDegLon,
                       majorM: major, minorM: minor, axisDeg: axis, spreadDeg: spread, rays: obs.count,
                       d2: obs.filter(\.detect2).count)
    }

    /// Fitted ellipse after the heading-error floor. `apexLat`/`apexLon` are the latest ray apex.
    /// Range is the great-circle distance from that apex to the fix. No apex, or a non-finite range, leaves the axes unchanged.
    public static func provisionalEllipse(_ fit: Ellipse, apexLat: Double?, apexLon: Double?) -> Ellipse? {
        let range: Double?
        if let apexLat, let apexLon {
            range = BtrxEllipseFloor.rangeM(apexLat: apexLat, apexLon: apexLon, fixLat: fit.lat, fixLon: fit.lon)
        } else {
            range = nil
        }
        let axes = BtrxEllipseFloor.apply(majorM: fit.majorM, minorM: fit.minorM, rangeM: range)
        guard axes.majorM <= BtrxRc35.ellipseMaxProvisionalMajorM else { return nil }
        var out = fit
        out.majorM = axes.majorM
        out.minorM = axes.minorM
        return out
    }

    public static func bearingSpread(_ deg: [Double]) -> Double {
        let a = deg.map { d -> Double in
            let m = d.truncatingRemainder(dividingBy: 360)
            return m < 0 ? m + 360 : m
        }.sorted()
        guard a.count >= 2 else { return 0 }
        var maxGap = 0.0
        for i in 0..<a.count - 1 { maxGap = max(maxGap, a[i + 1] - a[i]) }
        maxGap = max(maxGap, a[0] + 360 - a[a.count - 1])
        return 360 - maxGap
    }

    /// Center is the search-ellipse lat/lon actually drawn. It is not logged. `ctr=<redacted>` sits after `d2` and before any `unc_ms`.
    public static func logLine(src: Int, rays: Int, spread: Double, major: Double, minor: Double, kind: String, d2: Int = 0, lat: Double, lon: Double) -> String {
        _ = (lat, lon)
        return String(format: "BBELL src=%d rays=%d spread=%.0f maj2s=%.0f min2s=%.0f kind=%@ d2=%d ctr=<redacted>",
               locale: Locale(identifier: "en_US_POSIX"),
               src, rays, spread, major, minor, kind, d2)
    }
}

/// Provisional ellipses the map reads. The bearing queue writes; the renderer reads.
public final class BtrxEllipseCache: @unchecked Sendable {
    public static let shared = BtrxEllipseCache()
    public struct Fit: Equatable, Sendable {
        public var lat: Double
        public var lon: Double
        public var majorM: Double
        public var minorM: Double
        public var axisDeg: Double
        public init(lat: Double, lon: Double, majorM: Double, minorM: Double, axisDeg: Double) {
            self.lat = lat; self.lon = lon; self.majorM = majorM; self.minorM = minorM; self.axisDeg = axisDeg
        }
    }
    private let lock = NSLock()
    private var fits: [UInt64: Fit] = [:]
    public init() {}
    public func replace(_ next: [UInt64: Fit]) {
        lock.lock(); fits = next; lock.unlock()
    }
    public func get(_ key: UInt64) -> Fit? {
        lock.lock(); defer { lock.unlock() }; return fits[key]
    }
    public func clear() {
        lock.lock(); fits = [:]; lock.unlock()
    }
}
