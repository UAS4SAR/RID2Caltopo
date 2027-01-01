import CBtrxBearing
import Foundation
#if canImport(R2CCoreFFI)
import R2CCoreFFI
#endif

/// Fade settings and the rotation-confirmation window (spec section 2.4, RC-29): Developer Tools > BTRX,
/// saved in the iPad settings. Same ranges, defaults and readouts as Android's BtrxBearingSettings.
public struct BtrxBearingSettings: Sendable, Equatable, Codable {
    public var fadeTotalS: Float
    public var fadeShapeP: Float
    /// How long a tentative address rotation must stay silent on the old address before it is confirmed. Seconds.
    public var linkConfirmS: Float

    public static let minTotalS: Float = 60, maxTotalS: Float = 1800, defaultTotalS: Float = 600
    public static let minShapeP: Float = 1, maxShapeP: Float = 4, defaultShapeP: Float = 1
    public static let minLinkConfirmS: Float = 10, maxLinkConfirmS: Float = 120, defaultLinkConfirmS: Float = 20
    public static let linkConfirmStepS: Float = 5

    public init(fadeTotalS: Float = BtrxBearingSettings.defaultTotalS,
                fadeShapeP: Float = BtrxBearingSettings.defaultShapeP,
                linkConfirmS: Float = BtrxBearingSettings.defaultLinkConfirmS) {
        self.fadeTotalS = fadeTotalS
        self.fadeShapeP = fadeShapeP
        self.linkConfirmS = linkConfirmS
    }

    public var fadeMinutes: Int { Int((fadeTotalS / 60).rounded()) }

    public func clamped() -> BtrxBearingSettings {
        BtrxBearingSettings(fadeTotalS: min(Self.maxTotalS, max(Self.minTotalS, fadeTotalS)),
                            fadeShapeP: min(Self.maxShapeP, max(Self.minShapeP, fadeShapeP)),
                            linkConfirmS: Self.snapLinkConfirm(linkConfirmS))
    }

    /// Nearest 5 s (midpoints round up), then clamped to 10...120. A non-finite value becomes 20.
    private static func snapLinkConfirm(_ seconds: Float) -> Float {
        guard seconds.isFinite else { return defaultLinkConfirmS }
        let snapped = (seconds / linkConfirmStepS).rounded() * linkConfirmStepS
        return min(maxLinkConfirmS, max(minLinkConfirmS, snapped))
    }

    private enum CodingKeys: String, CodingKey {
        case fadeTotalS, fadeShapeP, linkConfirmS
    }

    /// An older `btrx.bearing.fade` blob has only the two fade fields; the confirmation window stays 20 s.
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        fadeTotalS = try c.decode(Float.self, forKey: .fadeTotalS)
        fadeShapeP = try c.decode(Float.self, forKey: .fadeShapeP)
        linkConfirmS = try c.decodeIfPresent(Float.self, forKey: .linkConfirmS) ?? Self.defaultLinkConfirmS
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(fadeTotalS, forKey: .fadeTotalS)
        try c.encode(fadeShapeP, forKey: .fadeShapeP)
        try c.encode(linkConfirmS, forKey: .linkConfirmS)
    }

    /// The age at half strength, from the library (weight 1 - (a/N)^p).
    public var halfStrengthS: Float {
        let c = clamped()
        return btrx_bearing_half_strength_s(c.fadeTotalS, c.fadeShapeP)
    }

    /// "m:ss".
    public static func minSec(_ seconds: Float) -> String {
        let s = max(0, Int(seconds.rounded()))
        return String(format: "%d:%02d", s / 60, s % 60)
    }

    public static func shapeLabel(_ p: Float) -> String {
        if p < 1.05 { return "Linear" }
        if p > 3.95 { return "Accelerating" }
        return String(format: "p = %.1f", p)
    }
}

public struct BtrxBearingEstimate: Sendable, Equatable {
    public let lat: Double, lon: Double
    public let axisMajor1sM: Float, axisMinor1sM: Float, axisMajorDeg: Float
    public let ambiguous: Bool, secondLat: Double, secondLon: Double, secondMass: Float
    /// 2 sigma long axis, the "± m" of the label.
    public var plusMinus2sM: Float { 2 * axisMajor1sM }
}

public struct BtrxBearingRay: Sendable, Equatable {
    /// lengthM: the RSSI range estimate times a margin, up to the 400 m footprint (Nov 16).
    public let apexLat: Double, apexLon: Double, centreTrueDeg: Float, halfWidthDeg: Float, lengthM: Float
    public let mirrorTrueDeg: Float?
    public let tUs: Int64
    /// Front and back about equally likely: draw both lobes alike (centre = the front one).
    public var ambiguous: Bool = false
    /// RSSI slant range estimate, nil when unknown.
    public var rangeM: Float? = nil
}

/// Strength trail point of the focused source: drone position and strongest-patch RSSI.
public struct BtrxBearingTrailPoint: Sendable, Equatable {
    public let lat: Double, lon: Double, rssiDbm: Int
}

/// Fine layer (2.5 m cells; reports while low and slow, or strong), drawn over the coarse raster.
public struct BtrxBearingFine: Sendable, Equatable {
    public let cells: Int
    public let north: Double, south: Double, east: Double, west: Double
    /// cells * cells * 4, premultiplied RGBA, row 0 north.
    public let rgba: Data
}

public struct BtrxBearingSource: Sendable, Equatable, Identifiable {
    public var id: UInt64 { key }
    public let index: Int
    public let key: UInt64
    public let shortID: String
    public let provisional: Bool
    public let devClass: Int
    /// 0xRRGGBB. A carried track keeps the old colour on the new address.
    public var rgb: UInt32
    public var flags: UInt32
    public let firstHeardUs: Int64, lastHeardUs: Int64
    public let reportsIn: Int, reportsUsed: Int, reportsInWindow: Int
    public let peakAlpha: Float
    public let estimate: BtrxBearingEstimate?
    public let latestRay: BtrxBearingRay?
    /// The Drone Pod's src_id in the latest report of this source (0 = none). Opaque 16-bit key.
    public var srcId: Int = 0
    /// Build 0x0106+: seen only as an extra so far, keyed by its stable src_id.
    public var srcKeyed: Bool = false
    /// Strongest-patch mean RSSI of the latest report / strongest in the fade window; nil = none.
    public var lastRssiDbm: Int? = nil
    public var maxRssiDbm: Int? = nil
    /// "Strongest here": where the drone heard it strongest (fade window).
    public var strongestLat: Double? = nil
    public var strongestLon: Double? = nil
    /// Label point inside the shaded area.
    public var labelLat: Double? = nil
    public var labelLon: Double? = nil
    /// Estimate valid and tight (2 sigma <= 30 m): drawn as a distinct "pinned" marker.
    public var pinned: Bool = false
    /// Bluetooth SIG company id from the Drone Pod (0 = unknown).
    public var companyId: Int = 0
    /// A focus (source, class or maker) is active and this source is in it.
    public var focusMatch: Bool = false
    /// ABI 4: company id used for the display name (0 unknown).
    public var make: Int = 0
    public var modelKind: Int = 0
    public var model: Int = 0
    public var addrType: Int = 0xFF
    public var instance: Int = 0
    public var linkState: Int = BtrxIdentText.linkNone
    public var linkConfidence: Float = 0
    public var logicalId: Int = 0
    public var logicalReportsInWindow: Int = 0
    /// Resolved company short name from the bundled table, or nil.
    public var makeName: String? = nil
    /// Effective reports the engine counted toward an estimate (ABI 6).
    public var effectiveReports: Float = 0
    /// RC-30 label once the layer has stamped it. Empty until then.
    public var shortLabel: String = ""
    /// Chip, dialog, banner and log name. ``shortLabel`` once the layer has stamped it.
    public var uiName: String { shortLabel.isEmpty ? displayName : shortLabel }
    /// Strong at the launch point before takeoff (Nov 20). A tag only: the engine never mutes it.
    public var launch: Bool { flags & UInt32(BTRX_BEARING_SRC_LAUNCH) != 0 }
    /// Short maker name, "0x1234" when not in ``BtrxMakers``, nil when unknown.
    public var maker: String? { BtrxMakers.maker(companyId) }
    /// Map / panel name: make/model-instance, never from the address.
    public var displayName: String {
        BtrxIdentText.formatName(make: make, modelKind: modelKind, model: model, instance: instance,
                                 tentative: linkState == BtrxIdentText.linkTentative, makeName: makeName,
                                 srcId: srcId, shortId: shortID.isEmpty ? nil : shortID)
    }
    public var superseded: Bool { linkState == BtrxIdentText.linkSuperseded }
    public var muted: Bool { flags & UInt32(BTRX_BEARING_SRC_MUTED) != 0 }
    /// Looks like it rides on the drone (a suggestion; Ken decides).
    public var ownSuspect: Bool { flags & UInt32(BTRX_BEARING_SRC_OWN_SUSPECT) != 0 }
    public var ignored: Bool { flags & UInt32(BTRX_BEARING_SRC_IGNORED) != 0 }
    /// "Not mine": the suggestion was cleared. Not an own-aircraft mute.
    public var ownCleared: Bool { flags & UInt32(BTRX_BEARING_SRC_OWN_CLEARED) != 0 }
    public var className: String { BtrxBearingText.className(devClass) }
}

public struct BtrxBearingLag: Sendable, Equatable {
    public let count: Int, p50Ms: Int, p90Ms: Int, p99Ms: Int, maxMs: Int, lateDrops: Int
}

public struct BtrxBearingStats: Sendable, Equatable {
    public let reportsIn: Int, entriesIn: Int, used: Int, gated: Int, noHeading: Int, noPosition: Int
    public let lateDropped: Int, ringDropped: Int, bucketsExpiredEarly: Int, ignored: Int, backlogHistory: Int
    public let steerTruncated: Int, extrasUnresolved: Int, provisionalMerges: Int
    public let deskLostKnown: Bool, deskLost: UInt32, deskLostSinceConnect: UInt32, podALost: UInt32
    public let tilesInUse: Int, tilesTotal: Int, fadeTotalS: Float, fadeShapeP: Float
    public let podOffsetMs: Int, podOffsetErrMs: Int, offsetSource: Int, podSession: UInt32, displayLagMs: Int
    /// By btrx_bearing_stage_t.
    public let lag: [BtrxBearingLag]
    /// ABI 6: IMU-ok reports whose roll was saturated or implausible. Default so existing call sites compile.
    public var rollImplausible: Int = 0
    /// ABI 6: the roll-trust window is at or above the distrust fraction.
    public var rollDistrusted: Bool = false
}

public struct BtrxBearingSnapshot: Sendable, Equatable {
    public let seq: UInt64, tUs: Int64, width: Int, height: Int
    public let north: Double, south: Double, east: Double, west: Double
    /// width * height * 4, premultiplied RGBA, row 0 north.
    public let rgba: Data
    public var sources: [BtrxBearingSource]
    public let stats: BtrxBearingStats
    /// Focused source key, 0 = none.
    public var focusKey: UInt64 = 0
    public var fine: BtrxBearingFine? = nil
    /// Strength trail of the focused source, oldest first.
    public var trail: [BtrxBearingTrailPoint] = []
    /// Focus filter in effect (Nov 20): by class bits and/or maker, the others hidden or dimmed.
    public var focusFilter = BtrxBearingFocusFilter()
    /// A focus (key or filter) is active: ``BtrxBearingSource/focusMatch`` says who is in it.
    public var focusActive: Bool = false
    /// C snapshot launch point. Nil when the engine has none. Wrapper-only; ABI 8 unchanged.
    public var launchLat: Double? = nil
    public var launchLon: Double? = nil
}

/// Why the layer draws nothing (field test, Nov 13): `line` is the short map status, nil
/// while shading is on screen; `stats` are the library counters (also before the first
/// snapshot, when no drone pose exists yet). Same as Android.
public struct BtrxBearingStatus: Sendable, Equatable {
    public let line: String?
    public let stats: BtrxBearingStats?
}

/// Inputs of `BtrxBearingText.statusLine`, the same on Android. Ages in seconds, nil = never.
public struct BtrxBearingStatusInput: Sendable, Equatable {
    public var stats: BtrxBearingStats?
    public var designator: String?
    public var liveStreams: Int
    public var steerAgeS: Float?
    public var yawAgeS: Float?
    public var positionAgeS: Float?
    /// Unmuted shading is on screen.
    public var drawing: Bool
    /// Shading exists but every source with it is hidden (muted or ignored).
    public var allHidden: Bool
    /// Pod-mute warnings and any other line appended after the reason (RC-30).
    public var notices: [String] = []
    /// Freshest mount-calibration evidence (Desk Pod model). Nil when not known.
    public var mountCalibrated: Bool?
    /// In-flight roll advisory, from the position feed's AGL.
    public var airborne = false
    public init(stats: BtrxBearingStats?, designator: String?, liveStreams: Int, steerAgeS: Float?, yawAgeS: Float?,
                positionAgeS: Float?, drawing: Bool, allHidden: Bool, notices: [String] = [],
                mountCalibrated: Bool? = nil, airborne: Bool = false) {
        self.stats = stats; self.designator = designator; self.liveStreams = liveStreams; self.steerAgeS = steerAgeS
        self.yawAgeS = yawAgeS; self.positionAgeS = positionAgeS; self.drawing = drawing; self.allHidden = allHidden
        self.notices = notices; self.mountCalibrated = mountCalibrated; self.airborne = airborne
    }
}

/// Where the video and RID code hand yaw, position and AGL to a running bearing layer
/// without depending on the Desk Pod center: nil while the layer is off. Same as Android.
public enum BtrxBearingFeed {
    private static let lock = NSLock()
    nonisolated(unsafe) private static var current: BtrxBearingLayer?
    public static var sink: BtrxBearingLayer? {
        get { lock.lock(); defer { lock.unlock() }; return current }
        set { lock.lock(); current = newValue; lock.unlock() }
    }
}

/// iPad boundary of the BTRX bearing layer (docs/btrx/BEARING-LAYER-spec.md sections 3
/// and 7): owns the `btrx_bearing` handle (deinit destroys), stamps and pushes inputs,
/// is ticked every 200 ms on the BTRX serial queue, schedules TIME_PING and publishes
/// snapshots. Same surface and behaviour as Android's BtrxBearingLayer.kt.
///
/// Threads: `start`, `stop`, `onFrame`, `onConnected` and `tick` on the BTRX queue;
/// `onYaw`, `onPosition`, `noteAgl` from any thread; `setMuted`, `sourcesAt`,
/// `noteRendered` from the main thread. Every C call holds a read lock; only `stop`
/// takes the write lock, so the UI never waits on grid work.
public final class BtrxBearingLayer: @unchecked Sendable {
    /// Build 493: lowercase hex, "-" when empty.
    static func hexBytes(_ b: [UInt8]) -> String { b.isEmpty ? "-" : b.map { String(format: "%02x", $0) }.joined() }

    public static let tickMs = 200
    public static let pingBurst = 3
    public static let pingBurstSpacingUs: Int64 = 1_000_000
    public static let pingIntervalUs: Int64 = 30_000_000
    static let maxPongRttUs: Int64 = 10_000_000
    static let maxArrivalBackMs: Int64 = 2_000, maxYawBackMs: Int64 = 2_000, maxPosBackMs: Int64 = 3_000
    static let aglMaxAgeUs: Int64 = 10_000_000
    static let rayFadeUs: Int64 = 5_000_000

    private let monoUs: () -> Int64
    private let wallMs: () -> Int64
    private let log: (String) -> Void
    private let traceLog: (String) -> Void
    /// Name lines only. Debug, like the DETECT2 frame line. No address.
    private let debugLog: (String) -> Void
    private let incidentKey: () -> [UInt8]

    private var rw = pthread_rwlock_t()
    private var handle: OpaquePointer?
    private var lagTrace = false
    /// Last rotation-confirmation window written to the log, so a slider release of the same value is quiet.
    private var loggedLinkConfirmS: Float?
    private let stateLock = NSLock()
    private var _steeringDesignator: String?
    private var aglByDesignator: [String: (Float, Int64)] = [:]
    public var steeringDesignator: String? {
        get { stateLock.lock(); defer { stateLock.unlock() }; return _steeringDesignator }
        set { stateLock.lock(); _steeringDesignator = newValue; stateLock.unlock() }
    }

    /// Called on the BTRX queue with each new snapshot (nil when the layer stops).
    public var onSnapshot: ((BtrxBearingSnapshot?) -> Void)?
    /// Called on the BTRX queue after each published snapshot, for the pod-mute planner.
    public var onPublished: ((BtrxBearingSnapshot) -> Void)?
    /// Pinpoint state for the open source, and any BBPIN lines due. The caller logs them. BTRX queue only.
    public let pinpoint = BtrxPinpoint.Session()
    /// User mutes and the Pinpoint temp set. Read on the bearing queue before a snapshot copy.
    public var muteContext: () -> BtrxRc476.MuteContext = { BtrxRc476.MuteContext() }
    private let continuity = BtrxRc476.Book()
    /// Carry counts for the live keys, replaced after each continuity pass. Read from the UI.
    private var addressChangeByKey: [UInt64: Int] = [:]
    private var pendingContinuity: BtrxRc476.Step?

    /// The continuity step from the latest snapshot, if it logged or merged. Cleared on read.
    public func takeContinuity() -> BtrxRc476.Step? {
        let step = pendingContinuity
        pendingContinuity = nil
        return step
    }
    public var onReportFed: ((BtrxPinpoint.View?, [String]) -> Void)?
    /// Called on the BTRX queue about once a second with the map status (nil when the layer stops).
    public var onStatus: ((BtrxBearingStatus?) -> Void)?
    public static let statusIntervalUs: Int64 = 1_000_000
    /// Live (non-playback) stream count, for the status line.
    public var liveStreamCount: Int {
        get { stateLock.lock(); defer { stateLock.unlock() }; return _liveStreamCount }
        set { stateLock.lock(); _liveStreamCount = newValue; stateLock.unlock() }
    }
    private var _liveStreamCount = 0
    // Host times (us) of the last STEER from the paired pod, yaw and position accepted; 0 = never.
    private var lastSteerUs: Int64 = 0, lastYawUs: Int64 = 0, lastPositionUs: Int64 = 0
    private var nextStatusUs: Int64 = 0
    public private(set) var lastStatus: BtrxBearingStatus?
    public private(set) var lastError: String?

    /// Advertised name / TX power / appearance.
    private let deviceInfo = BtrxDeviceInfoStore()
    private var pairedIdentity: (UInt32, UInt32) = (0, 0)
    private var podBuild = BtrxPodBuild()
    /// True only while fresh evidence says the paired pod is older than 0x0111. Not a latch.
    public var firmwareTooOld: Bool { podBuild.tooOld(nowMs: wallMs()) }
    private var droneBuild: Int?
    private var lastTMs: Int64?
    private var lastRseq: Int?
    private var prevLost: Int?
    public private(set) var reportUnsent = 0
    public private(set) var reportLost = 0
    public private(set) var reportMissed = 0
    public private(set) var sawSrcReport = false
    private let signals = BtrxSignalBook()
    private let backlogBurst = BtrxBacklogBurst()
    private let srcTarget = BtrxSrcTarget()
    public var onPodRestart: (() -> Void)?
    public var onSrcSample: ((BtrxSteerSample, BtrxRc37Wire.SrcReport, Int64) -> Void)?
    public var onDeviceLink: ((Int, Int) -> Void)?
    /// Fingerprint match even when the old id has no Decision. `(newId, oldId)`.
    public var onFingerprintLink: ((Int, Int) -> Void)?
    public var onSrcRemapped: ((Int) -> Void)?
    /// Pre-takeoff RSSI while listen mode is Ignore (`feedPinpoint` still runs).
    public var onGroundRssi: ((Int, Int) -> Void)?
    /// A live NEW_SIGNAL src id. Pinpoint's temporary mute uses it. Nil RSSI.
    public var onFreshSrcId: ((Int) -> Void)?
    /// Live (not backlog) NEW_SIGNAL entries, for the targeted Query Details result.
    public var onDevInfoResult: (([BtrxRc37Wire.NewSignalEntry]) -> Void)?
    /// Sends SIGNAL_ACK (op, pairs). True when it went out.
    public var sendSignalAck: (Int, [BtrxRc37Wire.SignalPair]) -> Bool = { _, _ in false }
    private var ownOp3 = Set<Int>()
    public func ownSrcIds() -> Set<Int> { ownOp3 }
    public func signalMapping(_ srcId: Int) -> BtrxSignalBook.Addr? { signals.mapping(srcId) }
    private var appIgnored = Set<Int>()
    /// Test hook. The app leaves this nil. Called with each advert about to be pushed, name included.
    var onPushAdvert: ((btrx_bearing_advert_t) -> Void)?

    // Snapshot copy (the BTRX queue is the library's one reader) and the copy the UI queries.
    private let snapLock = NSLock()
    private var snapCopy = btrx_bearing_snapshot_t()
    private var haveSnap = false
    private var rgbaBuf: UnsafeMutablePointer<UInt8>?
    private var alphaBuf: UnsafeMutablePointer<UInt8>?
    private var bufCells = 0
    private var fineBuf: UnsafeMutablePointer<UInt8>?
    private var fineBufBytes = 0
    private let trailBuf = UnsafeMutablePointer<btrx_bearing_trail_point_t>.allocate(capacity: Int(BTRX_BEARING_TRAIL_MAX))
    private var current: BtrxBearingSnapshot?

    // TIME_PING (spec 3.2): every 30 s, plus a burst of 3 at start, pod restart and reconnect.
    private var pingSeq = 0
    private var pingT1Us = [Int64](repeating: 0, count: 256)
    private var pingT1Ms = [Int64](repeating: -1, count: 256)
    /// Last TIME_PONG pps_ok bit, so a change (and the first 1) logs once.
    private var ppsOkSeen = false
    private var ppsOkLatched = false
    private var burstLeft = 0
    private var nextPingUs = Int64.max
    private var lastPodSession: Int64 = -1
    private var lastRenderedSeq: UInt64 = .max

    /// Log lines from the library's callback (tick thread), drained after each tick.
    final class LogSink: @unchecked Sendable {
        let lock = NSLock()
        var lines: [String] = []
    }
    private let logSink = LogSink()

    public init(monoUs: @escaping () -> Int64 = { Int64(clock_gettime_nsec_np(CLOCK_UPTIME_RAW) / 1000) },
                wallMs: @escaping () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) },
                log: @escaping (String) -> Void = { _ in },
                traceLog: @escaping (String) -> Void = { _ in },
                debugLog: @escaping (String) -> Void = { _ in },
                incidentKey: @escaping () -> [UInt8] = { (0..<16).map { _ in UInt8.random(in: 0...255) } }) {
        self.monoUs = monoUs; self.wallMs = wallMs; self.log = log; self.traceLog = traceLog
        self.debugLog = debugLog; self.incidentKey = incidentKey
        pthread_rwlock_init(&rw, nil)
    }

    deinit {
        if let h = handle { btrx_bearing_destroy(h) }
        rgbaBuf?.deallocate(); alphaBuf?.deallocate(); fineBuf?.deallocate(); trailBuf.deallocate()
        pthread_rwlock_destroy(&rw)
    }

    public var isRunning: Bool { withHandle(false) { _ in true } }

    private func withHandle<T>(_ fallback: T, _ body: (OpaquePointer) -> T) -> T {
        pthread_rwlock_rdlock(&rw)
        defer { pthread_rwlock_unlock(&rw) }
        guard let h = handle else { return fallback }
        return body(h)
    }

    // MARK: lifecycle

    /// BTRX queue. Creates the native layer; false (and `lastError`) when create fails.
    @discardableResult
    public func start(settings: BtrxBearingSettings, trace: Bool, linkUp: Bool) -> Bool {
        if isRunning { return true }
        let s = settings.clamped()
        var cfg = btrx_bearing_config_t()
        btrx_bearing_config_default(&cfg)
        cfg.fade_total_s = s.fadeTotalS
        cfg.fade_shape_p = s.fadeShapeP
        cfg.link_confirm_s = s.linkConfirmS
        cfg.lag_trace = trace
        cfg.stale_fade_start_s = Float(BTRX_BEARING_STALE_FADE_START_S)   // Nov 23: same as Android
        cfg.stale_hide_s = Float(BTRX_BEARING_STALE_HIDE_S)
        cfg.callback_ctx = Unmanaged.passUnretained(logSink).toOpaque()
        cfg.log = { ctx, _, msg in
            guard let ctx, let msg else { return }
            let sink = Unmanaged<BtrxBearingLayer.LogSink>.fromOpaque(ctx).takeUnretainedValue()
            let line = String(cString: msg)
            sink.lock.lock(); if sink.lines.count < 4096 { sink.lines.append(line) }; sink.lock.unlock()
        }
        let key = incidentKey()
        var h: OpaquePointer?
        let st = key.withUnsafeBufferPointer { btrx_bearing_create(&cfg, $0.baseAddress, &h) }
        guard st == BTRX_BEARING_OK, let h else {
            lastError = "The bearing layer could not start."
            log("bearing: create failed (\(st.rawValue)); layer stays off")
            return false
        }
        let cells = Int(cfg.grid_cells) * Int(cfg.grid_cells)
        if bufCells != cells {
            rgbaBuf?.deallocate(); alphaBuf?.deallocate()
            rgbaBuf = .allocate(capacity: cells * 4)
            alphaBuf = .allocate(capacity: cells * Int(BTRX_BEARING_MAX_SOURCES))
            bufCells = cells
        }
        let fineCells = Int(btrx_bearing_fine_cells(&cfg))
        let fineBytes = fineCells * fineCells * 4
        if fineBufBytes != fineBytes {
            fineBuf?.deallocate()
            fineBuf = fineBytes > 0 ? .allocate(capacity: fineBytes) : nil
            fineBufBytes = fineBytes
        }
        lastError = nil
        lagTrace = trace
        pthread_rwlock_wrlock(&rw); handle = h; pthread_rwlock_unlock(&rw)
        snapLock.lock(); haveSnap = false; current = nil; snapLock.unlock()
        lastPodSession = -1
        stableSrcIds = false
        lastRenderedSeq = .max
        pingT1Ms = [Int64](repeating: -1, count: 256)
        ppsOkSeen = false
        ppsOkLatched = false
        stateLock.lock()
        lastSteerUs = 0; lastYawUs = 0; lastPositionUs = 0
        resetAttitudeLocked()
        stateLock.unlock()
        BtrxReadinessFlightFeed.publish(BtrxReadinessFlight())
        nextStatusUs = 0
        lastStatus = nil
        let now = monoUs()
        podBuild.reset()
        if linkUp { btrx_bearing_note_connected(h, now) }
        startBurst(now)
        log("bearing: layer on (fade \(BtrxBearingSettings.minSec(s.fadeTotalS)), p \(String(format: "%.1f", s.fadeShapeP))\(trace ? ", lag trace" : ""))")
        logLinkConfirm(s.linkConfirmS, always: true)
        if trace { traceLog("BBv1 F \(now) \(s.fadeTotalS) \(s.fadeShapeP)") }
        return true
    }

    /// BTRX queue. Destroys the native layer and clears the overlay.
    public func stop() {
        pthread_rwlock_wrlock(&rw)
        let h = handle
        handle = nil
        pthread_rwlock_unlock(&rw)
        guard let h else { return }
        deviceInfo.clear()
        signals.clear()
        btrx_bearing_destroy(h)
        snapLock.lock(); haveSnap = false; current = nil; snapLock.unlock()
        onSnapshot?(nil)
        lastStatus = nil
        onStatus?(nil)
        stateLock.lock(); resetAttitudeLocked(); stateLock.unlock()
        BtrxReadinessFlightFeed.publish(BtrxReadinessFlight())
        burstLeft = 0
        nextPingUs = .max
        ppsOkSeen = false
        ppsOkLatched = false
        log("bearing: layer off")
    }

    private func startBurst(_ nowUs: Int64) {
        burstLeft = Self.pingBurst
        nextPingUs = nowUs
    }

    /// Host time of a wall-clock stamp; never in the future, at most `maxBackMs` back.
    private func hostUs(ofWall stampMs: Int64, now: Int64, maxBackMs: Int64) -> Int64 {
        now - min(maxBackMs, max(0, wallMs() - stampMs)) * 1000
    }

    // MARK: inputs

    /// The paired Drone Pod changed, or there is none: drop cached addresses.
    public func notePairedPod(node: UInt32, podId: UInt32) {
        let next = (node, podId)
        if next == pairedIdentity { return }
        pairedIdentity = next
        podBuild.reset()
        deviceInfo.clear()
        signals.clear()
        ownOp3.removeAll()
        appIgnored.removeAll()
        withHandle(()) { _ = btrx_bearing_signal_unmap_all($0) }
    }

    public func noteOwnOp3(_ srcId: Int) {
        if srcId != 0 { ownOp3.insert(srcId) }
    }

    /// Address carries from the 476 book that landed on `key`. Zero when this device did not continue.
    public func addressChanges(_ key: UInt64) -> Int {
        stateLock.lock(); defer { stateLock.unlock() }
        return addressChangeByKey[key] ?? 0
    }

    /// Name, TX power and appearance for `source`, also from rotation partners that share its
    /// non-zero logical id. Safe to call from the UI thread: the store lock is memory only.
    public func deviceInfoFor(source: BtrxBearingSource, sources: [BtrxBearingSource]) -> BtrxDeviceInfo? {
        deviceInfo.lookup(srcIds: BtrxDeviceInfoStore.srcIds(for: source, among: sources))
    }

    /// Last-known DETECT2 RSSI, hit count and `seenMs` for `source` and its rotation partners.
    /// The same merged record as ``deviceInfoFor``. Not shown; the panel still uses STEER RSSI.
    /// Safe to call from the UI thread: the store lock is memory only.
    public func signalFor(source: BtrxBearingSource, sources: [BtrxBearingSource]) -> BtrxDeviceInfo? {
        deviceInfo.lookup(srcIds: BtrxDeviceInfoStore.srcIds(for: source, among: sources))
    }

    /// Src ids the signal store or NEW_SIGNAL book has seen, including ones the bearing
    /// snapshot no longer lists. The pod mute list is not here; the caller adds that.
    public func seenSignals() -> [BtrxPinpoint.SeenSignal] {
        var out: [BtrxPinpoint.SeenSignal] = []
        var seen = Set<Int>()
        for row in deviceInfo.known() {
            if row.srcId == 0 || !seen.insert(row.srcId).inserted { continue }
            let book = signals.devInfo(row.srcId)
            let maker = keptSignalText(row.info.manufacturerName) ?? keptSignalText(book?.manufacturer)
            out.append(BtrxPinpoint.SeenSignal(
                srcId: row.srcId, name: row.info.name, deviceInfoLine: BtrxPinpoint.deviceInfoLine(row.info),
                maker: maker, rssiPortDbm: row.info.rssiPortDbm, rssiStbdDbm: row.info.rssiStbdDbm,
                peakRssiDbm: row.info.peakRssiDbm, hits: row.info.hits, seenMs: row.info.seenMs,
                appMuted: signals.decision(row.srcId)?.muted == true))
        }
        for w in signals.watched() {
            if w.srcId == 0 || !seen.insert(w.srcId).inserted { continue }
            let joined = [w.manufacturer, w.model].compactMap { keptSignalText($0) }.joined(separator: " ")
            out.append(BtrxPinpoint.SeenSignal(
                srcId: w.srcId, name: joined.isEmpty ? nil : joined, deviceInfoLine: nil,
                maker: keptSignalText(w.manufacturer), rssiPortDbm: nil, rssiStbdDbm: nil,
                peakRssiDbm: nil, hits: nil, seenMs: 0, appMuted: w.muted))
        }
        return out
    }

    private func keptSignalText(_ value: String?) -> String? {
        guard let trimmed = value?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else { return nil }
        return trimmed
    }

    /// The latest published snapshot, for the quiet-reason line. Nil before the first publish and after stop.
    public func currentSnapshot() -> BtrxBearingSnapshot? {
        snapLock.lock(); defer { snapLock.unlock() }
        return current
    }

    /// BTRX queue (BtrxClientListener.onFrame). STEER, DETECT, TIME_PONG, HEALTH and DETECT2.
    /// DETECT 0x70 is unchanged.
    public func onFrame(_ frame: BtrxProtocol.Frame, meta: BtrxRadioMeta, fromPairedPod: Bool, fromDeskPod: Bool) {
        guard isRunning else { return }
        applyListenReset()
        let now = monoUs()
        let arrival = hostUs(ofWall: meta.arrivalMs, now: now, maxBackMs: Self.maxArrivalBackMs)
        let dropReports = BtrxListenSession.shared.mode == .ignore
        switch frame.type {
        case BtrxProtocol.SRC_REPORT where fromPairedPod:
            onSrcReport(frame, meta: meta, arrivalUs: arrival, nowUs: now, dropReports: dropReports)
        case BtrxProtocol.NEW_SIGNAL where fromPairedPod:
            onNewSignal(frame, arrivalUs: arrival, backlog: meta.backlog)
        case BtrxProtocol.STEER, BtrxProtocol.DETECT2:
            if fromPairedPod { podBuild.onRetired(type: frame.type, nowMs: wallMs()) }
        case BtrxProtocol.TIME_PONG where fromPairedPod:
            onPong(frame.payload, t4Us: arrival)
        case BtrxProtocol.HEALTH where fromPairedPod || fromDeskPod:
            withHandle(()) { h in
                if fromPairedPod && frame.payload.count >= 6 {
                    let build = Int(frame.payload[4]) | (Int(frame.payload[5]) << 8)
                    droneBuild = build
                    let stable = build >= BtrxProtocol.buildStableIds && build < BtrxProtocol.buildSrcReport
                    applyStableIds(h, stable)
                    podBuild.onHealth(build: build, nowMs: wallMs())
                }
                var hl = btrx_bearing_health_t()
                let st = frame.payload.withUnsafeBufferPointer { btrx_bearing_parse_health($0.baseAddress, $0.count, &hl) }
                guard st == BTRX_BEARING_OK else { return }
                _ = btrx_bearing_push_health(h, arrival, hl.role, hl.uptime_s, hl.lost_known, hl.phone_lost)
                if lagTrace { traceLog("BBv1 H \(arrival) \(hl.role) \(hl.uptime_s) \(hl.lost_known ? String(hl.phone_lost) : "unknown")") }
            }
        default:
            break
        }
    }

    /// UTF-8 of the sanitized name, already within the engine's 29-byte cap. Longer than that is
    /// left off (the engine drops a name that does not fit). Digests pass no name.
    private func writeAdvertName(_ a: inout btrx_bearing_advert_t, name: String?, shortened: Bool) {
        guard let name else { return }
        let bytes = Array(name.utf8)
        guard !bytes.isEmpty, bytes.count <= Int(BTRX_BEARING_ADV_NAME_MAX) else { return }
        a.name_len = UInt8(bytes.count)
        a.name_flags = shortened ? UInt8(BTRX_BEARING_ADV_NAME_SHORT) : 0
        withUnsafeMutableBytes(of: &a.name) { dst in
            for i in 0..<bytes.count { dst[i] = bytes[i] }
        }
    }

    private func pushAdvert(_ h: OpaquePointer, _ a: inout btrx_bearing_advert_t) {
        onPushAdvert?(a)
        _ = btrx_bearing_push_advert(h, &a)
    }

    private func onSrcReport(_ frame: BtrxProtocol.Frame, meta: BtrxRadioMeta, arrivalUs: Int64, nowUs: Int64, dropReports: Bool) {
        guard let st = try? BtrxProtocol.parseSrcReport(frame.payload) else {
            podBuild.onSrcReportOrNewSignal(nowMs: wallMs())
            return
        }
        if meta.backlog { backlogBurst.note(podTMs: Int64(st.tMs), recordCount: st.records.count) }
        else { finishBacklog() }
        if st.flags & BtrxProtocol.srcFStbdGap != 0 {
            log("SRC_REPORT stbd_gap: starboard readings thin")
        }
        var restarted = false
        if let last = lastTMs, st.tMs < last {
            lastRseq = nil
            prevLost = nil
            reportLost = 0
            reportMissed = 0
            srcTarget.reset()
            attitudeHold.reset()
            signals.clear()
            ownOp3.removeAll()
            appIgnored.removeAll()
            pinpoint.onPodRestart()
            withHandle(()) { _ = btrx_bearing_signal_unmap_all($0) }
            restarted = true
            podBuild.reset()
        }
        podBuild.onSrcReportOrNewSignal(nowMs: wallMs())
        lastTMs = st.tMs
        sawSrcReport = true
        reportUnsent = st.unsent
        if let prev = prevLost { reportLost += (st.lost - prev) & 0xFF }
        prevLost = st.lost
        if st.n > 0 {
            if let prev = lastRseq {
                let gap = (st.rseq - prev - 1) & 0xFF
                if (1...50).contains(gap) { reportMissed += gap }
            }
            lastRseq = st.rseq
        }
        if !meta.backlog {
            let shown = attitudeHold.apply(report: st, arrivalMs: meta.arrivalMs, readingMs: st.tMs)
            stateLock.lock()
            lastSteerUs = nowUs
            attRollX2 = shown.rollX2
            attPitchX2 = shown.pitchX2
            attSteerMs = shown.arrivalMs
            stateLock.unlock()
        }
        if restarted { onPodRestart?() }
        feedPinpoint(st, live: !meta.backlog)
        if dropReports {
            for r in st.records { noteListenDrop(r.srcId) }
            return
        }
        let target = pickTarget(st)
        if !meta.backlog {
            let sample = BtrxSteerSample.fromReport(st, targetId: target, hold: attitudeHold, arrivalMs: meta.arrivalMs)
            stateLock.lock()
            attGated = sample.gated
            stateLock.unlock()
            noteSteerKeep(sample)
            onSrcSample?(sample, st, meta.arrivalMs)
        }
        var unmapped = [UInt16](repeating: 0, count: 40)
        var nUnmapped: Int32 = 0
        let payload = frame.payload
        let stCode: btrx_bearing_status_t = unmapped.withUnsafeMutableBufferPointer { buf in
            payload.withUnsafeBufferPointer { bytes in
                withHandle(BTRX_BEARING_E_INVALID) { h in
                    btrx_bearing_push_src_report(h, bytes.baseAddress, bytes.count, arrivalUs, nowUs, meta.backlog,
                                                 UInt16(truncatingIfNeeded: target), buf.baseAddress, Int32(buf.count), &nUnmapped)
                }
            }
        }
        if stCode != BTRX_BEARING_OK && stCode != BTRX_BEARING_E_LATE && stCode != BTRX_BEARING_W_DROPPED {
            log("bearing: SRC_REPORT not used (status \(stCode))")
        }
        if nUnmapped > 0 && !meta.backlog { askNeedFull(Array(unmapped.prefix(Int(nUnmapped)))) }
        if lagTrace { traceLog("BBv1 R \(arrivalUs) \(st.tMs) \(st.rseq) n=\(st.n)") }
    }

    private func pickTarget(_ st: BtrxRc37Wire.SrcReport) -> Int {
        let snap = currentSnapshot()
        let focus: Int = {
            guard let snap, snap.focusKey != 0, let s = snap.sources.first(where: { $0.key == snap.focusKey }) else { return 0 }
            return s.srcId
        }()
        var cands: [BtrxSrcTarget.Cand] = []
        for r in st.records {
            if r.age == 255 { continue }
            if signals.mapping(r.srcId) == nil { continue }
            if let d = signals.decision(r.srcId), d.muted || d.ignored || d.own { continue }
            if let snap, let s = snap.sources.first(where: { $0.srcId == r.srcId }) {
                if s.ignored || s.muted || s.superseded { continue }
                if s.ownSuspect && s.muted { continue }
                if ownAnswers.answered(s) && !s.ownCleared { continue }
            }
            guard let best = BtrxSrcTarget.bestRssi(port: r.rssiPort, stbd: r.rssiStbd) else { continue }
            cands.append(BtrxSrcTarget.Cand(srcId: r.srcId, bestRssi: best, readingMs: r.readingMs(st.tMs)))
        }
        return srcTarget.pick(cands, focusedSrcId: focus, reportMs: st.tMs)
    }

    private func askNeedFull(_ ids: [UInt16]) {
        let chunks = signals.needFull(ids.map { Int($0) }, nowMs: wallMs(), maxPairs: BtrxProtocol.maxSignalAckPairs(channel: 1))
        for pairs in chunks where sendSignalAck(BtrxProtocol.sackNeed, pairs) {
            signals.noteAsked(pairs, nowMs: wallMs())
        }
    }

    private func onNewSignal(_ frame: BtrxProtocol.Frame, arrivalUs: Int64, backlog: Bool) {
        podBuild.onSrcReportOrNewSignal(nowMs: wallMs())
        guard let msg = try? BtrxProtocol.parseNewSignal(frame.payload) else { return }
        let result = signals.onNewSignal(msg, nowMs: wallMs())
        log(result.log)
        if !backlog { onDevInfoResult?(msg.entries) }
        if !backlog {
            for e in msg.entries where e.srcId != 0 { onFreshSrcId?(e.srcId) }
        }
        for id in result.remapped {
            d2Obs.removeValue(forKey: id)
            stateLock.lock()
            rayObs.removeValue(forKey: id)
            stateLock.unlock()
            deviceInfo.drop(srcId: id)
            onSrcRemapped?(id)
            log(String(format: "BBSIG id=0x%04x remapped: old address gone, per-id state cleared", id))
        }
        for link in result.links {
            log(String(format: "BBLINK devinfo id=0x%04x same device as id=0x%04x", link.newId, link.oldId))
            for op in link.decision.wireOps() {
                if op == BtrxProtocol.MUTE_ADD { stateLock.lock(); userMutedSrc.insert(link.newId); stateLock.unlock() }
                if op == BtrxProtocol.MUTE_IGNORE { ownOp3.insert(link.newId) }
                onDeviceLink?(op, link.newId)
            }
        }
        for link in result.fingerprintLinks { onFingerprintLink?(link.0, link.1) }
        refreshSignalDecisions()
        for e in msg.entries where e.full {
            let advBytes = e.adv ?? []
            let rspBytes = e.rsp ?? []
            let parsedAdv = BtrxDetect2Fields.advertFromAd(adv: advBytes, rsp: rspBytes, infoHash: e.infoHash)
            // Build 493: one diagnostic line per full record (no coordinates).
            log(String(format: "BBSIGFULL src=0x%04x company=0x%04x adv=%@ rsp=%@", e.srcId, parsedAdv.companyId,
                       Self.hexBytes(advBytes), Self.hexBytes(rspBytes)))
            var info = BtrxDeviceInfoParser.parse(adv: advBytes, rsp: rspBytes)
            info.manufacturerName = e.manufacturer
            info.modelNumber = e.model
            info.serialNumber = e.serial
            info.firmwareRevision = e.firmware
            info.hardwareRevision = e.hardware
            if !backlog && (e.hasDevInfoTags || info.name != nil) {
                let changed = deviceInfo.update(srcId: e.srcId, info: info, nowMs: wallMs())
                if changed, let stored = deviceInfo.lookup(srcIds: [e.srcId]) {
                    log(BtrxDeviceInfoText.logLine(srcId: e.srcId, info: stored))
                }
            }
            if !advBytes.isEmpty {
                withHandle(()) { h in
                    var a = btrx_bearing_advert_t()
                    a.arrival_us = arrivalUs
                    a.age_ms = 0
                    withUnsafeMutableBytes(of: &a.addr_lsb_first) { dst in
                        for i in 0..<min(6, e.mac.count) { dst[i] = e.mac[i] }
                    }
                    a.addr_type = UInt8(clamping: e.addrType)
                    a.company_id = UInt16(clamping: parsedAdv.companyId)
                    a.uuid16 = UInt16(clamping: parsedAdv.uuid16)
                    let mfgN = min(8, parsedAdv.mfg.count)
                    a.mfg_len = UInt8(mfgN)
                    withUnsafeMutableBytes(of: &a.mfg) { dst in for i in 0..<mfgN { dst[i] = parsedAdv.mfg[i] } }
                    a.fp_hash = UInt8(clamping: parsedAdv.fpHash)
                    a.rssi_port = Int8(clamping: BtrxProtocol.RSSI_NOT_HEARD)
                    a.rssi_stbd = Int8(clamping: BtrxProtocol.RSSI_NOT_HEARD)
                    let name = Array((info.name ?? "").utf8.prefix(31))
                    a.name_len = UInt8(name.count)
                    withUnsafeMutableBytes(of: &a.name) { dst in for i in 0..<name.count { dst[i] = name[i] } }
                    pushAdvert(h, &a)
                }
            }
        }
        for e in msg.entries {
            let mac = e.mac
            mac.withUnsafeBufferPointer { buf in
                _ = withHandle(BTRX_BEARING_E_INVALID) { h in
                    btrx_bearing_signal_map(h, UInt16(truncatingIfNeeded: e.srcId), buf.baseAddress, UInt8(truncatingIfNeeded: e.addrType))
                }
            }
        }
        if !result.have.isEmpty && sendSignalAck(BtrxProtocol.sackHave, result.have) {
            signals.noteAsked(result.have, nowMs: wallMs())
        }
    }

    private func refreshSignalDecisions() {
        let snap = currentSnapshot()
        for id in signals.srcIds() {
            let s = snap?.sources.first { $0.srcId == id }
            let muted = userMutedSrc.contains(id) || (s?.muted ?? false)
            let ignored = appIgnored.contains(id) || (s?.ignored ?? false)
            let own = ownOp3.contains(id) || (s?.ownSuspect == true && s?.muted == true)
            signals.noteDecision(id, BtrxSignalBook.Decision(muted: muted, ignored: ignored, own: own))
        }
    }

    /// ``stateLock`` is held. One pushPose sample. Only the fields that call carried are stored.
    private func recordPoseLocked(tUs: Int64, lat: Double?, lon: Double?, yaw: Double?) {
        poseRing.append(PoseFix(tUs: tUs, lat: lat, lon: lon, yaw: yaw))
        let keep = tUs - 30_000_000
        if poseRing.count > 64 { poseRing.removeAll { $0.tUs < keep } }
        if poseRing.count > 256 { poseRing.removeFirst(poseRing.count - 256) }
    }

    private static let companyNameLock = NSLock()
    nonisolated(unsafe) private static var companyNameCache: [Int: String?] = [:]
    private static func companyName(_ id: Int) -> String? {
        if id == 0 { return nil }
        companyNameLock.lock(); defer { companyNameLock.unlock() }
        if let hit = companyNameCache[id] { return hit }
        let name = btrx_bearing_company_name(UInt16(clamping: id)).map { String(cString: $0) }
        companyNameCache[id] = name
        return name
    }

    private func onPong(_ payload: [UInt8], t4Us: Int64) {
        guard let t = try? BtrxProtocol.parseTime(payload) else { return }
        let i = t.pingSeq & 0xFF
        if pingT1Ms[i] < 0 {
            debugLog(Self.clockIgnored(reason: "unknown_seq", pingSeq: t.pingSeq))
            return
        }
        if pingT1Ms[i] != Int64(t.t1) {
            debugLog(Self.clockIgnored(reason: "stale", pingSeq: t.pingSeq))
            return
        }
        let t1Us = pingT1Us[i]
        pingT1Ms[i] = -1
        guard t4Us >= t1Us, t4Us - t1Us <= Self.maxPongRttUs else {
            debugLog(Self.clockIgnored(reason: "rtt", pingSeq: t.pingSeq))
            return
        }
        let x10 = UInt16(clamping: t.ppsX10)
        withHandle(()) { h in _ = btrx_bearing_push_time_sync_pps(h, t1Us, t.t2, t.t3, t4Us, t.ppsOk, x10) }
        debugLog(Self.clockAccepted(t1Us: t1Us, t2: t.t2, t3: t.t3, t4Us: t4Us))
        let rttUs = t4Us - t1Us
        let usable = t.ppsOk && t.ppsX10 <= BtrxBearingText.ppsX10Max && rttUs / 2000 < BtrxBearingText.ppsMaxUncertMs
        let changed = (!ppsOkSeen && t.ppsOk) || (ppsOkSeen && t.ppsOk != ppsOkLatched)
        if changed {
            debugLog(BtrxBearingText.ppsChangeLog(fromOk: ppsOkLatched, toOk: t.ppsOk, ppsX10: t.ppsX10,
                                                 t1Us: t1Us, t4Us: t4Us, source: usable ? "pps" : "pong"))
        }
        ppsOkSeen = true
        ppsOkLatched = t.ppsOk
        if lagTrace { traceLog("BBv1 S \(t1Us) \(t.t2) \(t.t3) \(t4Us)") }
    }

    /// Accepted TIME_PONG. `t1`/`t4` are host microseconds; `t2`/`t3` are pod milliseconds.
    static func clockAccepted(t1Us: Int64, t2: UInt32, t3: UInt32, t4Us: Int64) -> String {
        let rttMs = (t4Us - t1Us) / 1_000
        let offUs = ((t1Us - Int64(t2) * 1_000) + (t4Us - Int64(t3) * 1_000)) / 2
        return "BBCLOCK src=pong t1=\(t1Us) t2=\(t2) t3=\(t3) t4=\(t4Us) rtt_ms=\(rttMs) offset_ms=\(offUs / 1_000)"
    }

    static func clockIgnored(reason: String, pingSeq: Int) -> String {
        "BBCLOCK src=pong ignored reason=\(reason) src_id=- ping_seq=\(pingSeq)"
    }

    /// Log the connect backlog once, when the queued SRC_REPORT burst ends.
    public func finishBacklog() {
        if let line = backlogBurst.finish() { log(line) }
    }

    /// BTRX queue: the app (re)connected to the Desk Pod. `clearDisplay` only for a different
    /// Desk Pod (Dec 22 2026): a reconnect to the same Desk Pod keeps the displayed sources,
    /// signal book, pinpoint and ignores.
    public func onConnected(clearDisplay: Bool = false) {
        finishBacklog()
        if clearDisplay { clearDisplayedSession() }
        guard isRunning else { return }
        podBuild.reset()
        let now = monoUs()
        withHandle(()) { h in _ = btrx_bearing_note_connected(h, now) }
        startBurst(now)
    }

    /// Drop in-memory sources, the signal book, device-info rows, pinpoint, and session mutes.
    /// Paired pod, saved keys, and own-aircraft answers stay.
    public func clearDisplayedSession() {
        signals.clear()
        deviceInfo.clear()
        srcTarget.reset()
        pinpoint.close()
        appIgnored.removeAll()
        userMutedKeys.removeAll()
        userMutedSrc.removeAll()
        userMutedLogical.removeAll()
        rc33Hidden.removeAll()
        stateLock.lock()
        _ignoredByAll.removeAll()
        rayObs.removeAll()
        explicitFocusKey = 0
        d2Obs.removeAll()
        d2Seen.removeAll()
        d2UncMs.removeAll()
        stateLock.unlock()
        rayObsAddr.removeAll()
        rayStamp.removeAll()
        ellLogAt.removeAll()
        ellLogLine.removeAll()
        BtrxEllipseCache.shared.clear()
        BtrxTrendCache.shared.clear()
        backlogBurst.reset()
        if isRunning { reset() }
        // Build 493: also forget the engine's src_id map, so SRC_REPORT ids look unmapped and the
        // existing needFull path asks the pod (SIGNAL_ACK op=need) to resend full NEW_SIGNAL records.
        withHandle(()) { _ = btrx_bearing_signal_unmap_all($0) }
        snapLock.lock()
        var published: BtrxBearingSnapshot?
        if var snap = current {
            snap.sources = []
            snap.focusKey = 0
            snap.focusActive = false
            snap.trail = []
            current = snap
            published = snap
        }
        snapLock.unlock()
        if let published {
            onSnapshot?(published)
            onPublished?(published)
        }
    }

    private func sameDrone(_ designator: String) -> Bool {
        guard let chosen = steeringDesignator else { return false }
        return chosen.trimmingCharacters(in: .whitespaces).caseInsensitiveCompare(designator.trimmingCharacters(in: .whitespaces)) == .orderedSame
    }

    /// Gimbal pitch/roll from the same SEI pose as yaw. There is no airframe roll or pitch in that
    /// payload; `gimbalRollDeg` is `attitudeAnglesDeg[1]` before the signed conversion.
    /// Logs `BBATT` (1 Hz) for the drone carrying the pod, and one note the first time each stream
    /// is seen and again when the stream changes.
    public func onStreamPose(designator: String, atMs: Int64, gimbalPitchDeg: Double?, gimbalRollDeg: Double?) {
        guard isRunning else { return }
        let key = designator.trimmingCharacters(in: .whitespaces)
        snapLock.lock()
        let distrusted = current?.stats.rollDistrusted == true
        snapLock.unlock()
        stateLock.lock()
        var streamChanged = attNotedStreams.insert(key).inserted
        let mine = sameDroneLocked(key)
        if mine, attNotedDesignator != _steeringDesignator {
            attNotedDesignator = _steeringDesignator
            streamChanged = true
        }
        if mine {
            if let gimbalPitchDeg, gimbalPitchDeg.isFinite { attGimbalPitch = gimbalPitchDeg }
            if let gimbalRollDeg, gimbalRollDeg.isFinite { attGimbalRollRaw = gimbalRollDeg }
        }
        let due = BtrxTime.ageMs(now: atMs, at: lastAttLogMs).map { $0 >= 1_000 } ?? true
        if mine && due { lastAttLogMs = atMs }
        let attLine = (mine && due) ? attitudeLineLocked(tMs: atMs, stream: key, rollDistrusted: distrusted) : nil
        stateLock.unlock()
        if streamChanged { debugLog(BtrxAttLog.note(stream: key)) }
        if let attLine { debugLog(attLine) }
    }

    /// DJI aircraft yaw, true north (`djiAircraftYawTrueNorthDegrees`), for stream `designator`
    /// decoded at `decodedAtWallMs`. Only the "Drone Pod is on this drone" stream feeds the layer.
    /// `rawCamYawDeg` is the SEI azimuth before the minus-90 rule (BBHDG, 1 Hz).
    public func onYaw(designator: String, yawTrueDeg: Double, decodedAtWallMs: Int64, rawCamYawDeg: Double? = nil,
                      gimbalPitchDeg: Double? = nil, gimbalRollDeg: Double? = nil) {
        if gimbalPitchDeg != nil || gimbalRollDeg != nil {
            onStreamPose(designator: designator, atMs: decodedAtWallMs, gimbalPitchDeg: gimbalPitchDeg, gimbalRollDeg: gimbalRollDeg)
        }
        if yawTrueDeg.isFinite && sameDrone(designator) {
            stateLock.lock(); _latestYawTrueDeg = yawTrueDeg; stateLock.unlock()
        }
        guard yawTrueDeg.isFinite, isRunning, sameDrone(designator) else { return }
        if let rawCamYawDeg, rawCamYawDeg.isFinite {
            stateLock.lock()
            let age = BtrxTime.ageMs(now: decodedAtWallMs, at: lastHdgLogMs)
            let due = age == nil || age! >= 1_000 || (lastHdgLogMs ?? 0) > decodedAtWallMs
            if due { lastHdgLogMs = decodedAtWallMs }
            stateLock.unlock()
            if due { log(BtrxHeadingLog.line(tMs: decodedAtWallMs, rawCamYawDeg: rawCamYawDeg, yawTrueDeg: yawTrueDeg, stream: designator)) }
        }
        let now = monoUs()
        let t = hostUs(ofWall: decodedAtWallMs, now: now, maxBackMs: Self.maxYawBackMs)
        var p = btrx_bearing_pose_t()
        p.t_us = t; p.push_us = now; p.mask = UInt32(BTRX_BEARING_POSE_YAW); p.yaw_true_deg = Float(yawTrueDeg)
        withHandle(()) { h in _ = btrx_bearing_push_pose(h, &p) }
        stateLock.lock()
        poseYaw = yawTrueDeg
        recordPoseLocked(tUs: t, lat: nil, lon: nil, yaw: yawTrueDeg)
        lastYawUs = now
        stateLock.unlock()
        if lagTrace { traceLog("BBv1 P \(t) \(p.mask) 0 0 0 \(String(format: "%.3f", yawTrueDeg)) 0 0") }
    }

    /// The latest height above ground for `designator` (nil = unknown).
    public func noteAgl(designator: String, aglM: Double?) {
        let key = designator.trimmingCharacters(in: .whitespaces).uppercased()
        let mine = sameDrone(designator)
        stateLock.lock()
        if let aglM, aglM.isFinite {
            aglByDesignator[key] = (Float(aglM), monoUs())
            if mine { podAglM = aglM; podAglWallMs = wallMs() }
        } else {
            aglByDesignator.removeValue(forKey: key)
            if mine { podAglM = nil; podAglWallMs = nil }
        }
        refreshAirborneLocked(nowMs: wallMs())
        stateLock.unlock()
    }

    /// In flight from the position feed (AGL ≥ 3 m, with the landing and stale holds).
    public var airborne: Bool {
        stateLock.lock(); defer { stateLock.unlock() }
        return airborneTracker.airborne
    }

    /// ``stateLock`` is already held.
    private func sameDroneLocked(_ designator: String) -> Bool {
        guard let chosen = _steeringDesignator else { return false }
        return chosen.trimmingCharacters(in: .whitespaces).caseInsensitiveCompare(
            designator.trimmingCharacters(in: .whitespaces)) == .orderedSame
    }

    private func resetAttitudeLocked() {
        airborneTracker = BtrxAirborne()
        posWallMs = nil
        podAglM = nil
        podAglWallMs = nil
        attRollX2 = nil
        attPitchX2 = nil
        attGated = false
        attSteerMs = nil
        attGimbalPitch = nil
        attGimbalRollRaw = nil
        attNotedStreams = []
        attNotedDesignator = nil
        lastAttLogMs = nil
        attitudeHold.reset()
        lastHdgLogMs = nil
        lastBbheadLogMs = nil
        drawThrottle = BtrxDrawLogThrottle()
        countLog = BtrxRc41.CountThrottle()
    }

    private func refreshAirborneLocked(nowMs: Int64) {
        let aglAge = BtrxTime.ageMs(now: nowMs, at: podAglWallMs)
        let agl = (aglAge != nil && aglAge! >= 0 && aglAge! <= BtrxAirborne.freshMs) ? podAglM : nil
        airborneTracker.update(aglM: agl, positionAtMs: posWallMs, nowMs: nowMs)
    }

    private func attitudeLineLocked(tMs: Int64, stream: String, rollDistrusted: Bool) -> String {
        let age = BtrxTime.ageMs(now: tMs, at: attSteerMs)
        let sat = attRollX2 == 127 || attRollX2 == -128
        let aglAge = BtrxTime.ageMs(now: tMs, at: podAglWallMs)
        let agl = (aglAge != nil && aglAge! >= 0 && aglAge! <= BtrxAirborne.lostMs) ? podAglM : nil
        return BtrxAttLog.line(
            tMs: tMs,
            podRollDeg: attRollX2.map { Double($0) / 2 },
            podPitchDeg: attPitchX2.map { Double($0) / 2 },
            podAgeMs: age,
            podSat: sat,
            podGated: attGated && attRollX2 != nil,
            rollDistrusted: rollDistrusted,
            gimbalPitchDeg: attGimbalPitch,
            gimbalRollDeg: BtrxAttLog.signedGimbalRoll(attGimbalRollRaw),
            aglM: agl,
            stream: stream)
    }

    /// A RID track point for `designator` with its fix time (epoch ms).
    public func onPosition(designator: String, lat: Double, lon: Double, fixWallMs: Int64) {
        guard lat.isFinite, lon.isFinite, !(lat == 0 && lon == 0), isRunning, sameDrone(designator) else { return }
        let now = monoUs()
        let t = hostUs(ofWall: fixWallMs > 0 ? fixWallMs : wallMs(), now: now, maxBackMs: Self.maxPosBackMs)
        stateLock.lock()
        let agl = aglByDesignator[designator.trimmingCharacters(in: .whitespaces).uppercased()].flatMap { now - $0.1 <= Self.aglMaxAgeUs ? $0.0 : nil }
        stateLock.unlock()
        var p = btrx_bearing_pose_t()
        p.t_us = t; p.push_us = now; p.lat_deg = lat; p.lon_deg = lon
        p.mask = UInt32(BTRX_BEARING_POSE_POSITION)
        if let agl { p.mask |= UInt32(BTRX_BEARING_POSE_AGL); p.agl_m = agl }
        withHandle(()) { h in _ = btrx_bearing_push_pose(h, &p) }
        stateLock.lock()
        poseLat = lat
        poseLon = lon
        recordPoseLocked(tUs: t, lat: lat, lon: lon, yaw: nil)
        posWallMs = fixWallMs > 0 ? fixWallMs : wallMs()
        refreshAirborneLocked(nowMs: wallMs())
        lastPositionUs = now
        stateLock.unlock()
        if lagTrace { traceLog(BtrxPoseTrace.position(tUs: t, mask: p.mask, lat: lat, lon: lon, agl: agl ?? 0)) }
    }

    // MARK: work

    /// BTRX queue, every 200 ms: library tick, snapshot copy when one was published, log
    /// drain, and any due TIME_PING through `sendPing(pingSeq, t1Ms)` (false = no link).
    public func tick(sendPing: (Int, UInt32) -> Bool) {
        guard isRunning else { return }
        applyListenReset()
        let now = monoUs()
        let published = withHandle(false) { h -> Bool in
            var pub = false
            let st = btrx_bearing_tick(h, now, &pub)
            return st.rawValue >= 0 && pub
        }
        if published { copySnapshot() }
        if pinpoint.isOpen {
            let fed = pinpoint.poll(wallMs())
            onReportFed?(fed.view, fed.logs)
        }
        if now >= nextStatusUs {
            nextStatusUs = now + Self.statusIntervalUs
            updateStatus(now)
        }
        logSink.lock.lock(); let lines = logSink.lines; logSink.lines.removeAll(keepingCapacity: true); logSink.lock.unlock()
        lines.forEach(traceLog)
        if now >= nextPingUs {
            let seq = pingSeq
            let t1Ms = UInt32(truncatingIfNeeded: now / 1000)
            if sendPing(seq, t1Ms) {
                pingT1Us[seq] = now
                pingT1Ms[seq] = Int64(t1Ms)
                pingSeq = (pingSeq + 1) & 0xFF
            }
            // A ping that could not go out is not retried early: the schedule keeps its pace.
            burstLeft = max(0, burstLeft - 1)
            nextPingUs = now + (burstLeft > 0 ? Self.pingBurstSpacingUs : Self.pingIntervalUs)
        }
    }

    /// Test hook: the next TIME_PING time (host us), Int64.max when none is scheduled.
    var nextPingAtUs: Int64 { nextPingUs }

    private static func ageS(_ t: Int64, _ now: Int64) -> Float? { t == 0 ? nil : Float(max(0, now - t)) / 1e6 }

    /// Seconds since ``onYaw`` last accepted an SEI yaw and stored it on the host clock.
    /// Nil when no yaw has been accepted. Same age as the status line's yaw age.
    public func headingAgeS(nowUs: Int64? = nil) -> Float? {
        stateLock.lock()
        let t = lastYawUs
        stateLock.unlock()
        return Self.ageS(t, nowUs ?? monoUs())
    }

    /// STEER ellipse-book rays for `srcId`, oldest first. Empty when that source has none.
    public func ellipseRays(srcId: Int) -> [BtrxRayFit.Obs] {
        stateLock.lock()
        defer { stateLock.unlock() }
        return rayObs[srcId] ?? []
    }

    /// About 1 Hz, debug. Cue yaw stays DJI SEI (`onYaw`). Logs `imu=trusted` or `imu=untrusted`.
    /// `podHeadingUsed` stays false: no app path steers from the pod compass.
    private func logHeadingSource() {
        let now = wallMs()
        let age = BtrxTime.ageMs(now: now, at: lastBbheadLogMs)
        guard age == nil || age! >= BtrxRc35.headLogMs || (lastBbheadLogMs ?? 0) > now else { return }
        let trust = BtrxImuTrustFeed.read()
        let src = trust.decision(podHeadingUsed: false).source
        lastBbheadLogMs = now
        debugLog(BtrxRc35.bbhead(src: src, trust: trust))
    }

    /// BTRX queue, about once a second: the map status line from the stats and the pose feeds.
    private func updateStatus(_ now: Int64) {
        let fresh: BtrxBearingStats? = withHandle(nil) { h in
            var t = btrx_bearing_stats_t()
            return btrx_bearing_stats_copy(h, &t) == BTRX_BEARING_OK ? Self.decodeStats(t) : nil
        }
        snapLock.lock(); let snap = current; snapLock.unlock()
        let stats = fresh ?? snap?.stats
        let shaded = snap?.sources.filter { $0.peakAlpha > 0 } ?? []
        let drawing = shaded.contains { !$0.muted && !$0.ignored }
        let mount = BtrxMountCalFeed.read()
        stateLock.lock()
        refreshAirborneLocked(nowMs: wallMs())
        let input = BtrxBearingStatusInput(stats: stats, designator: _steeringDesignator, liveStreams: _liveStreamCount,
            steerAgeS: Self.ageS(lastSteerUs, now), yawAgeS: Self.ageS(lastYawUs, now), positionAgeS: Self.ageS(lastPositionUs, now),
            drawing: drawing, allHidden: !shaded.isEmpty && !drawing, notices: statusNotices,
            mountCalibrated: mount, airborne: airborneTracker.airborne)
        stateLock.unlock()
        BtrxReadinessFlightFeed.publish(BtrxReadinessFlight(
            yawAgeS: input.yawAgeS.map(Double.init),
            hasDesignator: !(input.designator ?? "").isEmpty,
            liveStreams: input.liveStreams,
            rollDistrusted: stats?.rollDistrusted == true,
            airborne: input.airborne))
        let next = BtrxBearingStatus(line: BtrxBearingText.statusLine(input), stats: stats)
        logHeadingSource()
        if lastStatus?.line != next.line { log("bearing: status \(next.line?.replacingOccurrences(of: "\n", with: " ") ?? "drawing")") }
        lastStatus = next
        onStatus?(next)
    }

    private func copySnapshot() {
        BtrxSigTables.loadBundled()
        guard let rgbaBuf, let alphaBuf else { return }
        let snap: BtrxBearingSnapshot? = withHandle(nil) { h in
            guard let s = btrx_bearing_snapshot_acquire(h) else { return nil }
            defer { btrx_bearing_snapshot_release(h, s) }
            snapLock.lock()
            defer { snapLock.unlock() }
            let st = btrx_bearing_snapshot_copy(s, &snapCopy, rgbaBuf, bufCells * 4, alphaBuf, bufCells * Int(BTRX_BEARING_MAX_SOURCES),
                                                fineBuf, fineBufBytes, trailBuf, Int32(BTRX_BEARING_TRAIL_MAX))
            haveSnap = st == BTRX_BEARING_OK
            guard haveSnap else { return nil }
            return Self.decode(snapCopy)
        }
        guard var snap else { return }
        if lastPodSession >= 0 && Int64(snap.stats.podSession) != lastPodSession {
            log("bearing: Drone Pod session \(snap.stats.podSession) (pod restart); TIME_PING burst")
            startBurst(monoUs())
        }
        lastPodSession = Int64(snap.stats.podSession)
        snap = stampLabels(snap)
        snap = noteContinuity(snap)
        snap = noteEllipses(snap)
        snap = guardFocus(snap)
        applySessionReleases(snap)
        snap = applyRc33(snap)
        snap = releaseUnaskedMutes(snap)
        snap = noteAppLinks(snap)
        snap = migrateIgnoresToMutes(snap)
        logDrawn(snap)
        snapLock.lock(); current = snap; haveSnap = true; snapLock.unlock()
        onSnapshot?(snap)
        onPublished?(snap)
    }

    /// STEER bit 5 is pod-wide. Do not copy it onto this target. Log when the target stays visible.
    private func noteSteerKeep(_ st: BtrxSteerSample) {
        guard st.muted, st.target, st.srcId != 0 else { return }
        if steerTargetAsked(st.srcId) { return }
        if steerKeepLogged.insert(st.srcId).inserted {
            debugLog(BtrxRc34.keepLog(srcId: st.srcId))
        }
    }

    private func steerTargetAsked(_ srcId: Int) -> Bool {
        stateLock.lock()
        let user = userMutedSrc.contains(srcId)
        let own = _ownAnswers.srcIds.contains(srcId)
        stateLock.unlock()
        if user || own { return true }
        snapLock.lock()
        let snap = current
        snapLock.unlock()
        guard let snap, let s = snap.sources.first(where: { $0.srcId == srcId }) else { return false }
        return askedKeys(snap).contains(s.key)
    }

    /// A muted flag the app did not ask for (user-confirmed own, row, user, rule) is cleared, including on
    /// the engine, so a full pod mute table cannot hide a new detection. A launch tag and an own-suspect
    /// suggestion are not asked mutes.
    private func releaseUnaskedMutes(_ snap: BtrxBearingSnapshot) -> BtrxBearingSnapshot {
        var snap = snap
        let asked = askedKeys(snap)
        let mask = UInt32(BTRX_BEARING_SRC_MUTED)
        var clear: [UInt64] = []
        for i in snap.sources.indices where snap.sources[i].muted && !asked.contains(snap.sources[i].key) {
            snap.sources[i].flags &= ~mask
            clear.append(snap.sources[i].key)
        }
        if !clear.isEmpty { setMuted(clear, muted: false) }
        return snap
    }

    private func askedKeys(_ snap: BtrxBearingSnapshot) -> Set<UInt64> {
        stateLock.lock()
        let userKeys = userMutedKeys
        let userSrc = userMutedSrc
        let userLogical = userMutedLogical
        let answers = _ownAnswers
        stateLock.unlock()
        let subjects = snap.sources.map { BtrxIgnoreSubject(source: $0, info: deviceInfoFor(source: $0, sources: snap.sources)) }
        let groups = BtrxIgnoreStore.shared.groups(subjects, focusKey: snap.focusKey)
        var out = Set<UInt64>()
        for s in snap.sources {
            let user = userKeys.contains(s.key) || (s.srcId != 0 && userSrc.contains(s.srcId))
                || (s.logicalId != 0 && userLogical.contains(s.logicalId))
            let row = groups.rowKeys.contains(s.key) || (s.srcId != 0 && groups.rowSrc.contains(s.srcId))
                || (s.logicalId != 0 && groups.rowLogical.contains(s.logicalId))
            let rule = groups.ruleKeys.contains(s.key) || (s.srcId != 0 && groups.ruleSrc.contains(s.srcId))
                || (s.logicalId != 0 && groups.ruleLogical.contains(s.logicalId))
            let own = answers.answered(s) && s.ignored && !s.ownCleared
            if BtrxRc34.appAsked(own: own, row: row, user: user, rule: rule, launch: false) { out.insert(s.key) }
        }
        return out
    }

    /// Confirmed app-side Samsung/0x42 links: one debug line, and mute/ignore follow the old source.
    private func noteAppLinks(_ snap: BtrxBearingSnapshot) -> BtrxBearingSnapshot {
        var snap = snap
        let links = BtrxRc34.rotationLinks(snap.sources, nowUs: snap.tUs) { deviceInfoFor(source: $0, sources: snap.sources) }
        let muted = UInt32(BTRX_BEARING_SRC_MUTED)
        let ignored = UInt32(BTRX_BEARING_SRC_IGNORED)
        for link in links where link.confirmed {
            if appLinkLogged.insert(link.log).inserted { debugLog(link.log) }
            guard let i = snap.sources.firstIndex(where: { $0.key == link.newKey }) else { continue }
            if link.followMute && !snap.sources[i].muted {
                snap.sources[i].flags |= muted
                setMuted([link.newKey], muted: true)
            }
            if link.followIgnore && !snap.sources[i].ignored {
                snap.sources[i].flags |= ignored
                setIgnored(link.newKey, ignored: true)
            }
        }
        return snap
    }

    static func decodeStats(_ t: btrx_bearing_stats_t) -> BtrxBearingStats {
        let lag: [BtrxBearingLag] = withUnsafeBytes(of: t.lag) { raw in
            raw.bindMemory(to: btrx_bearing_lag_t.self).map {
                BtrxBearingLag(count: Int($0.count), p50Ms: Int($0.p50_ms), p90Ms: Int($0.p90_ms), p99Ms: Int($0.p99_ms),
                               maxMs: Int($0.max_ms), lateDrops: Int($0.late_drops))
            }
        }
        return BtrxBearingStats(
            reportsIn: Int(t.reports_in), entriesIn: Int(t.entries_in), used: Int(t.used), gated: Int(t.gated),
            noHeading: Int(t.no_heading), noPosition: Int(t.no_position), lateDropped: Int(t.late_dropped),
            ringDropped: Int(t.ring_dropped), bucketsExpiredEarly: Int(t.buckets_expired_early), ignored: Int(t.ignored),
            backlogHistory: Int(t.backlog_history), steerTruncated: Int(t.steer_truncated),
            extrasUnresolved: Int(t.extras_unresolved), provisionalMerges: Int(t.provisional_merges),
            deskLostKnown: t.desk_queue_lost_known, deskLost: t.desk_queue_lost, deskLostSinceConnect: t.desk_queue_lost_since_connect,
            podALost: t.pod_a_queue_lost, tilesInUse: Int(t.tiles_in_use), tilesTotal: Int(t.tiles_total),
            fadeTotalS: t.fade_total_s, fadeShapeP: t.fade_shape_p, podOffsetMs: Int(t.pod_offset_ms),
            podOffsetErrMs: Int(t.pod_offset_err_ms), offsetSource: Int(t.offset_source), podSession: t.pod_session,
            displayLagMs: Int(t.display_lag_ms), lag: lag,
            rollImplausible: Int(t.roll_implausible), rollDistrusted: t.roll_distrusted)
    }

    static func decode(_ s: btrx_bearing_snapshot_t) -> BtrxBearingSnapshot {
        let n = Int(s.width) * Int(s.height)
        let rgba = s.rgba.map { Data(bytes: $0, count: n * 4) } ?? Data()
        let stats = decodeStats(s.stats)
        let sources: [BtrxBearingSource] = withUnsafeBytes(of: s.sources) { raw in
            let all = raw.bindMemory(to: btrx_bearing_source_t.self)
            return (0..<min(Int(s.source_count), Int(BTRX_BEARING_MAX_SOURCES))).map { i in
                let src = all[i]
                let id = withUnsafeBytes(of: src.short_id) { b in
                    String(decoding: b.prefix(while: { $0 != 0 }), as: UTF8.self)
                }
                let e = src.estimate
                let r = src.latest_ray
                let est: BtrxBearingEstimate?
                if e.valid {
                    let range = r.valid ? BtrxEllipseFloor.rangeM(apexLat: r.apex_lat_deg, apexLon: r.apex_lon_deg,
                                                                  fixLat: e.lat_deg, fixLon: e.lon_deg) : nil
                    let axes = BtrxEllipseFloor.apply1s(major1sM: Double(e.axis_major_1s_m),
                                                        minor1sM: Double(e.axis_minor_1s_m), rangeM: range)
                    est = BtrxBearingEstimate(lat: e.lat_deg, lon: e.lon_deg,
                        axisMajor1sM: Float(axes.major1sM), axisMinor1sM: Float(axes.minor1sM),
                        axisMajorDeg: e.axis_major_deg, ambiguous: e.ambiguous,
                        secondLat: e.second_lat_deg, secondLon: e.second_lon_deg, secondMass: e.second_mass)
                } else {
                    est = nil
                }
                let ray = r.valid ? BtrxBearingRay(apexLat: r.apex_lat_deg, apexLon: r.apex_lon_deg, centreTrueDeg: r.centre_true_deg,
                    halfWidthDeg: r.half_width_deg, lengthM: r.length_m, mirrorTrueDeg: r.mirror_true_deg.isFinite ? r.mirror_true_deg : nil,
                    tUs: r.t_us, ambiguous: r.ambiguous, rangeM: r.range_m.isFinite ? r.range_m : nil) : nil
                let rgb = withUnsafeBytes(of: src.rgb) { b in (UInt32(b[0]) << 16) | (UInt32(b[1]) << 8) | UInt32(b[2]) }
                var row = BtrxBearingSource(index: i, key: src.key, shortID: id, provisional: src.provisional,
                    devClass: Int(src.dev_class.rawValue), rgb: rgb, flags: src.flags, firstHeardUs: src.first_heard_us,
                    lastHeardUs: src.last_heard_us, reportsIn: Int(src.reports_in), reportsUsed: Int(src.reports_used),
                    reportsInWindow: Int(src.reports_in_window), peakAlpha: src.peak_alpha, estimate: est, latestRay: ray,
                    srcId: Int(src.src_id), srcKeyed: src.src_keyed,
                    lastRssiDbm: src.last_rssi_dbm == -128 ? nil : Int(src.last_rssi_dbm),
                    maxRssiDbm: src.max_rssi_dbm == -128 ? nil : Int(src.max_rssi_dbm),
                    strongestLat: src.strongest_valid ? src.strongest_lat_deg : nil,
                    strongestLon: src.strongest_valid ? src.strongest_lon_deg : nil,
                    labelLat: src.label_valid ? src.label_lat_deg : nil,
                    labelLon: src.label_valid ? src.label_lon_deg : nil,
                    pinned: src.pinned, companyId: Int(src.company_id), focusMatch: src.focus_match,
                    make: Int(src.make), modelKind: Int(src.model_kind), model: Int(src.model),
                    addrType: Int(src.addr_type), instance: Int(src.instance), linkState: Int(src.link_state),
                    linkConfidence: src.link_confidence, logicalId: Int(src.logical_id),
                    logicalReportsInWindow: Int(src.logical_reports_in_window),
                    makeName: Self.companyName(Int(src.make)))
                row.effectiveReports = src.effective_reports
                return row
            }
        }
        var fine: BtrxBearingFine?
        if s.fine_valid, let f = s.fine_rgba, s.fine_width > 0, s.fine_width == s.fine_height {
            fine = BtrxBearingFine(cells: Int(s.fine_width), north: s.fine_north_deg, south: s.fine_south_deg,
                                   east: s.fine_east_deg, west: s.fine_west_deg,
                                   rgba: Data(bytes: f, count: Int(s.fine_width) * Int(s.fine_height) * 4))
        }
        var trail: [BtrxBearingTrailPoint] = []
        if let t = s.trail, s.trail_count > 0 {
            trail = (0..<Int(s.trail_count)).map { BtrxBearingTrailPoint(lat: t[$0].lat_deg, lon: t[$0].lon_deg, rssiDbm: Int(t[$0].rssi_dbm)) }
        }
        return BtrxBearingSnapshot(seq: s.seq, tUs: s.t_us, width: Int(s.width), height: Int(s.height),
                                   north: s.north_deg, south: s.south_deg, east: s.east_deg, west: s.west_deg,
                                   rgba: rgba, sources: sources, stats: stats,
                                   focusKey: s.focus_key, fine: fine, trail: trail,
                                   focusFilter: BtrxBearingFocusFilter(classMask: Int(s.focus_class_mask), companyId: Int(s.focus_company_id),
                                                                       hideOthers: s.focus_hide_others),
                                   focusActive: s.focus_active,
                                   launchLat: s.launch_valid ? s.launch_lat_deg : nil,
                                   launchLon: s.launch_valid ? s.launch_lon_deg : nil)
    }

    private func stampLabels(_ snap: BtrxBearingSnapshot) -> BtrxBearingSnapshot {
        var snap = snap
        let names = BtrxSourceLabel.assign(snap.sources, unlabeled: {
            BtrxCategory.logLabel($0, info: self.deviceInfoFor(source: $0, sources: snap.sources))
        }) { deviceInfoFor(source: $0, sources: snap.sources)?.name }
        if names.isEmpty { return snap }
        for i in snap.sources.indices {
            snap.sources[i].shortLabel = names[snap.sources[i].key] ?? snap.sources[i].uiName
        }
        return snap
    }

    /// Carry a quiet source onto one clear new address. The central moves Pinpoint and the frozen list.
    private func noteContinuity(_ snap: BtrxBearingSnapshot) -> BtrxBearingSnapshot {
        var snap = snap
        let mute = muteContext()
        var audible = Set<UInt64>()
        var blocked = Set<UInt64>()
        for s in snap.sources {
            if s.srcId != 0 && (mute.tempAudibleSrc.contains(s.srcId) || s.srcId == mute.pinpointSrc) { audible.insert(s.key) }
            if s.ignored || (s.muted && !audible.contains(s.key)) { blocked.insert(s.key) }
        }
        var info: [UInt64: BtrxRc476.MatchInfo] = [:]
        for s in snap.sources { info[s.key] = BtrxRc476.info(s, device: deviceInfoFor(source: s, sources: snap.sources)) }
        let step = continuity.tick(
            sources: snap.sources, nowUs: snap.tUs, focusKey: snap.focusKey, pinpointSrc: mute.pinpointSrc,
            userMutedSrc: mute.userMutedSrc, tempAudibleKeys: audible, blockedKeys: blocked, info: info
        )
        let counts = BtrxRc477.addressChangeCounts(step.carries.map { ($0.oldKey, $0.newKey) })
        stateLock.lock()
        addressChangeByKey = counts
        stateLock.unlock()
        if !step.logs.isEmpty || !step.fresh.isEmpty { pendingContinuity = step }
        for line in step.logs { log(line) }
        for c in step.fresh { carryRays(from: c.oldSrc, to: c.newSrc) }
        BtrxRc476.apply(&snap.sources, carries: step.carries, revived: step.revived)
        if step.focusKey != snap.focusKey {
            pinFocus(step.focusKey)
            snap.focusKey = step.focusKey
            snap.focusActive = step.focusKey != 0 || snap.focusActive
        }
        return snap
    }

    private func carryRays(from: Int, to: Int) {
        if from == 0 || to == 0 || from == to { return }
        stateLock.lock()
        defer { stateLock.unlock() }
        guard let old = rayObs[from] else { return }
        var merged = old
        merged.append(contentsOf: rayObs[to] ?? [])
        if merged.count > 64 { merged.removeFirst(merged.count - 64) }
        rayObs[to] = merged
    }

    /// Own aircraft and own-suspect sources never become the focus unless the user focused that device.
    private func guardFocus(_ snap: BtrxBearingSnapshot) -> BtrxBearingSnapshot {
        var snap = snap
        stateLock.lock()
        let explicit = explicitFocusKey
        let answers = _ownAnswers
        stateLock.unlock()
        if let focused = snap.sources.first(where: { $0.key == snap.focusKey }),
           (focused.ownSuspect || answers.answered(focused)), !userFocused(focused, snap.sources, explicit: explicit) {
            log("bearing: own aircraft is not focused automatically (\(focused.shortID))")
            pinFocus(0)
            snap.focusKey = 0
            snap.focusActive = snap.focusFilter.active
        }
        return snap
    }

    private func userFocused(_ source: BtrxBearingSource, _ sources: [BtrxBearingSource], explicit: UInt64) -> Bool {
        if explicit == 0 { return false }
        if source.key == explicit { return true }
        guard let other = sources.first(where: { $0.key == explicit }) else { return false }
        return other.logicalId != 0 && other.logicalId == source.logicalId
    }

    private func pinFocus(_ key: UInt64) {
        withHandle(()) { h in _ = btrx_bearing_set_focus(h, key) }
    }

    private func logDrawn(_ snap: BtrxBearingSnapshot) {
        let now = wallMs()
        let yaw = latestYawTrueDeg
        for s in snap.sources {
            guard BtrxBearingDrawLog.included(s, focusKey: snap.focusKey, nowUs: snap.tUs, forLog: true) else { continue }
            let line = BtrxBearingDrawLog.line(s, label: s.uiName, focused: s.key == snap.focusKey && snap.focusKey != 0,
                                               yawDeg: yaw, rollDistrusted: snap.stats.rollDistrusted, nowUs: snap.tUs)
            if drawThrottle.allow(source: s.srcId, line: line, nowMs: now) { log(line) }
        }
        logCounts(snap, nowMs: now)
    }

    /// Worker. Focused source, and sources whose ellipse label is shown. At most once per 5 s.
    private func logCounts(_ snap: BtrxBearingSnapshot, nowMs: Int64) {
        let listen = BtrxListenSession.shared.mode
        for s in snap.sources {
            let focused = BtrxBearingView.keyFocused(s, focusKey: snap.focusKey)
            if !BtrxRc41.countLogged(focused: focused, labelShown: BtrxRc41.showsEllipseReports(s, snap: snap, listen: listen)) {
                continue
            }
            if !countLog.allow(key: s.key, nowMs: nowMs) { continue }
            log(BtrxRc41.countLine(srcId: s.srcId, reportsIn: s.reportsIn, reportsUsed: s.reportsUsed,
                                   reportsInWindow: s.reportsInWindow,
                                   heardAgeS: BtrxRc41.heardAgeS(nowUs: snap.tUs, lastHeardUs: s.lastHeardUs)))
        }
    }

    // MARK: UI

    /// Main thread, microseconds: sources with shading within `radiusM` (muted included), by contribution.
    public func sourcesAt(lat: Double, lon: Double, radiusM: Float) -> [BtrxBearingSource] {
        snapLock.lock()
        defer { snapLock.unlock() }
        guard haveSnap, let snap = current else { return [] }
        var hits = [btrx_bearing_hit_t](repeating: btrx_bearing_hit_t(), count: Int(BTRX_BEARING_MAX_SOURCES))
        let n = withUnsafePointer(to: &snapCopy) { p in
            Int(btrx_bearing_snapshot_sources_at(p, lat, lon, radiusM, &hits, BTRX_BEARING_MAX_SOURCES))
        }
        return (0..<n).compactMap { i in
            let idx = Int(hits[i].source_index)
            return idx < snap.sources.count ? snap.sources[idx] : nil
        }
    }

    /// Panel checkboxes and "Mute all"/"Unmute all" (shown at the next tick).
    public func setMuted(_ keys: [UInt64], muted: Bool) {
        guard !keys.isEmpty else { return }
        let now = monoUs()
        let mask = UInt32(BTRX_BEARING_SRC_MUTED)
        withHandle(()) { h in _ = keys.withUnsafeBufferPointer { btrx_bearing_set_source_flags(h, $0.baseAddress, $0.count, mask, muted ? mask : 0) } }
        rememberUserMute(keys, muted: muted)
        if lagTrace { keys.forEach { traceLog("BBv1 M \(now) \(String(format: "%016llx", $0)) \(muted ? 1 : 0)") } }
    }

    private func rememberUserMute(_ keys: [UInt64], muted: Bool) {
        snapLock.lock(); let known = current?.sources.filter { keys.contains($0.key) } ?? []; snapLock.unlock()
        stateLock.lock()
        if muted {
            userMutedKeys.formUnion(keys)
            for s in known {
                if s.srcId != 0 { userMutedSrc.insert(s.srcId) }
                if s.logicalId != 0 { userMutedLogical.insert(s.logicalId) }
            }
        } else {
            userMutedKeys.subtract(keys)
            for s in known {
                userMutedSrc.remove(s.srcId)
                userMutedLogical.remove(s.logicalId)
            }
        }
        stateLock.unlock()
    }

    /// Build 492: keys hidden by a session mute (Nearby "Mute", "Mute all except this").
    public var sessionMutedKeys: Set<UInt64> { stateLock.lock(); defer { stateLock.unlock() }; return rc33Hidden }

    /// Build 492: keys whose session mute the UI asked to release; applied at the next publish.
    private var sessionRelease = Set<UInt64>()

    /// Build 492: "Unmute" on a source muted for this session. Same as Android.
    public func releaseSessionMute(_ key: UInt64) {
        stateLock.lock(); sessionRelease.insert(key); stateLock.unlock()
    }

    /// Worker, before the session hides are applied: drop released keys from the store.
    private func applySessionReleases(_ snap: BtrxBearingSnapshot) {
        stateLock.lock(); let keys = sessionRelease; sessionRelease = []; stateLock.unlock()
        guard !keys.isEmpty else { return }
        let subjects = snap.sources.map { BtrxIgnoreSubject(source: $0, info: deviceInfoFor(source: $0, sources: snap.sources)) }
        let linked = Set(subjects.filter { s in
            keys.contains(s.key) || subjects.contains { keys.contains($0.key) && s.logicalId != 0 && s.logicalId == $0.logicalId }
        }.map(\.key))
        BtrxIgnoreStore.shared.release(subjects.filter { linked.contains($0.key) })
    }

    /// Build 492: Focus on a muted source unmutes it, so the focused source is drawn.
    /// A session-muted source is released as well.
    private func unmuteForFocus(_ key: UInt64) {
        guard let src = currentSnapshot()?.sources.first(where: { $0.key == key }) else { return }
        if src.muted { setMuted([key], muted: false) }
        if sessionMutedKeys.contains(key) { releaseSessionMute(key) }
    }

    /// Build 492: no ignore in the UI. Any source the app ignored becomes a reversible mute, so it shows
    /// again, muted, and can be unmuted. Same as Android.
    private func migrateIgnoresToMutes(_ snap: BtrxBearingSnapshot) -> BtrxBearingSnapshot {
        stateLock.lock(); let carried = appIgnored; stateLock.unlock()
        // Session mutes also set SRC_IGNORED in the engine; they are reversible mutes and stay as they are.
        stateLock.lock(); let session = rc33Hidden; stateLock.unlock()
        let ignored = snap.sources.filter { ($0.ignored && !session.contains($0.key)) || ($0.srcId != 0 && carried.contains($0.srcId)) }
        let plan = BtrxIgnoreMigration.plan(ignored.map { BtrxIgnoreMigration.Source(key: $0.key, srcId: $0.srcId, ignored: true) })
        guard !plan.keys.isEmpty else { return snap }
        let mutedMask = UInt32(BTRX_BEARING_SRC_MUTED)
        let ignoredMask = UInt32(BTRX_BEARING_SRC_IGNORED)
        withHandle(()) { h in
            plan.keys.withUnsafeBufferPointer { _ = btrx_bearing_set_source_flags(h, $0.baseAddress, $0.count, mutedMask, mutedMask) }
            plan.keys.withUnsafeBufferPointer { _ = btrx_bearing_set_source_flags(h, $0.baseAddress, $0.count, ignoredMask, 0) }
        }
        rememberUserMute(plan.keys, muted: true)
        stateLock.lock()
        appIgnored.subtract(plan.srcIds)
        ownOp3.subtract(plan.srcIds)
        _ignoredByAll = []
        stateLock.unlock()
        log("BBIGN migrated \(plan.keys.count) ignored source(s) to muted")
        var out = snap
        let keys = Set(plan.keys)
        out.sources = snap.sources.map { s in
            guard keys.contains(s.key) else { return s }
            var c = s
            c.flags = (s.flags | mutedMask) & ~ignoredMask
            return c
        }
        return out
    }

    /// BTRX pane: own aircraft (never accumulated).
    public func setIgnored(_ key: UInt64, ignored: Bool) {
        let mask = UInt32(BTRX_BEARING_SRC_IGNORED)
        var k = key
        withHandle(()) { h in _ = btrx_bearing_set_source_flags(h, &k, 1, mask, ignored ? mask : 0) }
        if let src = currentSnapshot()?.sources.first(where: { $0.key == key })?.srcId, src != 0 {
            if ignored { appIgnored.insert(src) } else { appIgnored.remove(src) }
        }
    }

    /// The paired Drone Pod's build decides how extras are keyed (stable src_id from 0x0106). Same as Android.
    public private(set) var stableSrcIds = false

    private func applyStableIds(_ h: OpaquePointer, _ stable: Bool) {
        guard stable != stableSrcIds else { return }
        if btrx_bearing_set_stable_src_ids(h, stable) == BTRX_BEARING_OK {
            stableSrcIds = stable
            log("bearing: src_id " + (stable ? "stable (build 0x0106+): extras keyed by src_id" : "per pod session (older build)"))
        }
    }

    /// Main thread: "Focus this source" (0 = clear). Applied at the next tick, which publishes.
    public func setFocus(_ key: UInt64) {
        stateLock.lock(); explicitFocusKey = key; stateLock.unlock()
        if key != 0 { unmuteForFocus(key) }
        withHandle(()) { h in _ = btrx_bearing_set_focus(h, key) }
    }

    /// Main thread: focus by class and/or maker (Nov 20); `.none` clears. Next tick.
    public func setFocusFilter(_ filter: BtrxBearingFocusFilter) {
        withHandle(()) { h in _ = btrx_bearing_set_focus_filter(h, UInt32(filter.classMask), Int32(filter.companyId), filter.hideOthers) }
        log("bearing: focus filter \(filter.logText)")
    }

    /// "Clear focus": the focused source and the class/maker filter.
    public func clearFocus() {
        stateLock.lock(); explicitFocusKey = 0; stateLock.unlock()
        withHandle(()) { h in
            _ = btrx_bearing_set_focus(h, 0)
            _ = btrx_bearing_set_focus_filter(h, 0, -1, false)
        }
    }

    /// Sources for the pod-mute planner: user-confirmed own, row ignores, rule hides, then user mutes.
    public func podMuteSources(_ snap: BtrxBearingSnapshot) -> [BtrxPodMuteSync.Source] {
        stateLock.lock()
        let answers = _ownAnswers
        let keys = userMutedKeys, srcs = userMutedSrc, logical = userMutedLogical
        stateLock.unlock()
        let subjects = snap.sources.map { BtrxIgnoreSubject(source: $0, info: deviceInfoFor(source: $0, sources: snap.sources)) }
        let groups = BtrxIgnoreStore.shared.groups(subjects, focusKey: snap.focusKey)
        return BtrxPodMuteSync.classify(snap.sources, nowUs: snap.tUs, answers: answers, userKeys: keys, userSrc: srcs, userLogical: logical,
                                        rowKeys: groups.rowKeys, rowSrc: groups.rowSrc, rowLogical: groups.rowLogical,
                                        ruleKeys: groups.ruleKeys, ruleSrc: groups.ruleSrc, ruleLogical: groups.ruleLogical)
    }

    /// Debug line for RC-33 UI (the bearing logger is already debug).
    public func logDebug(_ line: String) { debugLog(line) }

    /// Writes Pinpoint lines on the bearing log.
    public func logPinpoint(_ lines: [String]) { lines.forEach(self.log) }

    /// SRC_REPORT RSSI for pinpoint and the per-side store. Runs in Scan and Ignore, before
    /// Ignore drops the report. Mutes do not gate this.
    private func feedPinpoint(_ st: BtrxRc37Wire.SrcReport, live: Bool) {
        let now = wallMs()
        if live {
            for r in st.records where r.srcId != 0 {
                let peak = [r.rssiPort, r.rssiStbd].compactMap { $0 }.max()
                deviceInfo.updateSignal(srcId: r.srcId, rssiPortDbm: r.rssiPort, rssiStbdDbm: r.rssiStbd,
                                        peakRssiDbm: peak, hits: r.nPort + r.nStbd, nowMs: now, live: true)
                if let peak, !airborne { onGroundRssi?(r.srcId, peak) }
            }
        }
        let fed = pinpoint.ingest(BtrxPinpoint.Report(st), nowMs: now, live: live)
        onReportFed?(pinpoint.isOpen ? fed.view : nil, fed.logs)
    }

    private var rc33Hidden = Set<UInt64>()
    /// STEER rays by src_id. Extras have no MAC; this is never a zero or invented address.
    private var rayObs: [Int: [BtrxRayFit.Obs]] = [:]
    /// Sources the engine has not given a src_id yet, still keyed by their address key.
    private var rayObsAddr: [UInt64: [BtrxRayFit.Obs]] = [:]
    private var rayStamp: [String: Int64] = [:]
    private var d2Obs: [Int: [BtrxRayFit.Obs]] = [:]
    private var d2UncMs: [Int: Int64] = [:]
    private var d2Seen = Set<String>()
    private struct PoseFix { var tUs: Int64; var lat: Double?; var lon: Double?; var yaw: Double? }
    private var poseRing: [PoseFix] = []
    private var poseLat: Double?
    private var poseLon: Double?
    private var poseYaw: Double?
    private var ellLogAt: [Int: Int64] = [:]
    private var ellLogLine: [Int: String] = [:]

    private func noteListenDrop(_ src: Int) {
        let before = BtrxListenSession.shared.droppedSources
        if let line = BtrxListenSession.shared.noteDrop(src: src) { debugLog(line) }
        guard BtrxListenSession.shared.droppedSources != before else { return }
        snapLock.lock(); let snap = current; snapLock.unlock()
        if let snap { onPublished?(snap) }
    }

    /// Ignore→Scan: drop everything the engine learned while Scan was on.
    /// Pose and own-aircraft answers stay. Session hides are cleared by ``clearSessionHides``;
    /// the pod mute list is cleared by STEER_MUTE op 0, not here.
    /// The listen-session epoch makes a second caller (the next tick) a no-op.
    public func resetForScan() {
        guard BtrxListenSession.shared.takeScanReset() else { return }
        clearDisplayedSession()
    }

    private func applyListenReset() {
        resetForScan()
    }

    /// Accumulate rays while Scan is on and publish a provisional ellipse when the gates pass.
    /// An engine estimate wins (`kind=est`). Ignore adds nothing.
    private func noteEllipses(_ snap: BtrxBearingSnapshot) -> BtrxBearingSnapshot {
        guard BtrxListenSession.shared.mode == .scan else { return snap }
        var fits: [UInt64: BtrxEllipseCache.Fit] = [:]
        let nowMs = wallMs()
        stateLock.lock()
        let answers = _ownAnswers
        let detect2 = d2Obs
        let uncBySrc = d2UncMs
        stateLock.unlock()
        var displayKey: [Int: UInt64] = [:]
        for s in snap.sources where !s.superseded {
            if let ray = s.latestRay {
                let stamp = "\(s.srcId):\(s.key)"
                if rayStamp[stamp] != ray.tUs {
                    rayStamp[stamp] = ray.tUs
                    let obs = BtrxRayFit.Obs(lat: ray.apexLat, lon: ray.apexLon, bearingDeg: Double(ray.centreTrueDeg))
                    if s.srcId != 0 {
                        stateLock.lock()
                        BtrxEllipseBook.add(&rayObs, srcId: s.srcId, obs)
                        stateLock.unlock()
                    } else {
                        var list = rayObsAddr[s.key] ?? []
                        list.append(obs)
                        if list.count > 64 { list.removeFirst(list.count - 64) }
                        rayObsAddr[s.key] = list
                    }
                }
            }
            if s.srcId != 0 {
                // An address-backed source wins over an extra that is still keyed only by src_id.
                if s.srcKeyed {
                    if displayKey[s.srcId] == nil { displayKey[s.srcId] = s.key }
                } else {
                    displayKey[s.srcId] = s.key
                }
            }
        }
        var loggedSrc = Set<Int>()
        for s in snap.sources where !s.superseded {
            let own = s.ignored || (answers.answered(s) && !s.ownCleared)
            let steer: [BtrxRayFit.Obs]
            let extra: [BtrxRayFit.Obs]
            let drawKey: UInt64
            if s.srcId != 0 {
                guard displayKey[s.srcId] == s.key, loggedSrc.insert(s.srcId).inserted else { continue }
                stateLock.lock()
                steer = rayObs[s.srcId] ?? []
                stateLock.unlock()
                extra = own ? [] : (detect2[s.srcId] ?? [])
                drawKey = s.key
            } else {
                steer = rayObsAddr[s.key] ?? []
                extra = []
                drawKey = s.key
            }
            let combined = steer + extra
            let fitted: BtrxRayFit.Ellipse?
            if CoreFlags.btrxFits {
                let obs = combined.map { FitRay(lat: $0.lat, lon: $0.lon, bearingDeg: $0.bearingDeg, tMs: 0, sigmaDeg: $0.sigmaDeg, detect2: $0.detect2) }
                if let rust = R2cNative.fitProvisional(srcId: UInt32(max(s.srcId, 0)), rays: obs, apexLat: s.latestRay?.apexLat, apexLon: s.latestRay?.apexLon, nowMs: nowMs, focused: true) {
                    fitted = BtrxRayFit.Ellipse(lat: rust.lat, lon: rust.lon, majorM: rust.majorM, minorM: rust.minorM, axisDeg: rust.axisDeg, spreadDeg: rust.spreadDeg, rays: Int(rust.rays), d2: combined.filter(\.detect2).count)
                } else {
                    fitted = nil
                }
            } else {
                fitted = BtrxRayFit.fit(combined)
            }
            let unc = extra.isEmpty ? nil : uncBySrc[s.srcId]
            if let e = s.estimate {
                logEllipse(src: s.srcId, rays: max(combined.count, 1), spread: fitted?.spreadDeg ?? 0,
                           major: Double(e.axisMajor1sM) * 2, minor: Double(e.axisMinor1sM) * 2, kind: "est",
                           d2: extra.count, lat: e.lat, lon: e.lon, uncMs: unc, nowMs: nowMs)
            } else if let fitted,
                      let drawn = BtrxRayFit.provisionalEllipse(fitted, apexLat: s.latestRay?.apexLat, apexLon: s.latestRay?.apexLon) {
                fits[drawKey] = BtrxEllipseCache.Fit(lat: drawn.lat, lon: drawn.lon, majorM: drawn.majorM,
                                                     minorM: drawn.minorM, axisDeg: drawn.axisDeg)
                logEllipse(src: s.srcId, rays: drawn.rays, spread: drawn.spreadDeg, major: drawn.majorM,
                           minor: drawn.minorM, kind: "prov", d2: drawn.d2, lat: drawn.lat, lon: drawn.lon,
                           uncMs: unc, nowMs: nowMs)
            }
        }
        BtrxEllipseCache.shared.replace(fits)
        return snap
    }

    private func logEllipse(src: Int, rays: Int, spread: Double, major: Double, minor: Double, kind: String, d2: Int, lat: Double, lon: Double, uncMs: Int64?, nowMs: Int64) {
        var line = BtrxRayFit.logLine(src: src, rays: rays, spread: spread, major: major, minor: minor, kind: kind, d2: d2, lat: lat, lon: lon)
        if d2 > 0, let uncMs { line += " unc_ms=\(uncMs)" }
        if ellLogLine[src] == line { return }
        if let at = ellLogAt[src], nowMs - at < 5_000 { return }
        ellLogLine[src] = line
        ellLogAt[src] = nowMs
        debugLog(line)
    }

    /// App-enforced row ignores and hide-rules: off the shading, including future rotation partners.
    private func applyRc33(_ snap: BtrxBearingSnapshot) -> BtrxBearingSnapshot {
        var snap = snap
        let subjects = snap.sources.map { BtrxIgnoreSubject(source: $0, info: deviceInfoFor(source: $0, sources: snap.sources)) }
        let plan = BtrxIgnoreStore.shared.plan(subjects, focusKey: snap.focusKey)
        for line in plan.logs { debugLog(line) }
        let mask = UInt32(BTRX_BEARING_SRC_IGNORED)
        stateLock.lock(); let keptByAll = _ignoredByAll; stateLock.unlock()
        var add: [UInt64] = []
        var remove: [UInt64] = []
        for i in snap.sources.indices {
            let key = snap.sources[i].key
            let should = plan.hideKeys.contains(key)
            let applied = rc33Hidden.contains(key)
            if should {
                if !applied { add.append(key) }
                snap.sources[i].flags |= mask
            } else if applied {
                rc33Hidden.remove(key)
                if !keptByAll.contains(key) {
                    remove.append(key)
                    snap.sources[i].flags &= ~mask
                }
            }
        }
        if !add.isEmpty {
            withHandle(()) { h in _ = add.withUnsafeBufferPointer { btrx_bearing_set_source_flags(h, $0.baseAddress, $0.count, mask, mask) } }
        }
        if !remove.isEmpty {
            withHandle(()) { h in _ = remove.withUnsafeBufferPointer { btrx_bearing_set_source_flags(h, $0.baseAddress, $0.count, mask, 0) } }
        }
        rc33Hidden.formUnion(add)
        return snap
    }

    /// Apply the current session-mute hides to the published snapshot. Same flags as the next tick.
    public func applySessionHides() {
        guard var snap = currentSnapshot() else { return }
        snap = applyRc33(snap)
        snapLock.lock(); current = snap; snapLock.unlock()
    }

    /// Scan dropped session mutes: clear the bearing hides those rows, keys, and rules produced.
    /// Own-aircraft ignores stay. Signal-book ignored bits are cleared so the next snapshot does not put the hide back.
    public func clearSessionHides() {
        snapLock.lock(); let snap = current; snapLock.unlock()
        stateLock.lock()
        let own = _ownAnswers
        let hidden = rc33Hidden.union(_ignoredByAll)
        stateLock.unlock()
        var clear: [UInt64] = []
        var srcIds: [Int] = []
        for key in hidden {
            let source = snap?.sources.first { $0.key == key }
            if let source, own.answered(source), !source.ownCleared { continue }
            clear.append(key)
            if let source, source.srcId != 0, !ownOp3.contains(source.srcId) {
                appIgnored.remove(source.srcId)
                srcIds.append(source.srcId)
            }
        }
        if !clear.isEmpty {
            let mask = UInt32(BTRX_BEARING_SRC_IGNORED)
            withHandle(()) { h in
                _ = clear.withUnsafeBufferPointer { btrx_bearing_set_source_flags(h, $0.baseAddress, $0.count, mask, 0) }
            }
        }
        let dropped = Set(clear)
        rc33Hidden.subtract(dropped)
        stateLock.lock(); _ignoredByAll.removeAll(); stateLock.unlock()
        signals.dropIgnored(srcIds)
        if var snap, !dropped.isEmpty {
            let mask = UInt32(BTRX_BEARING_SRC_IGNORED)
            for i in snap.sources.indices where dropped.contains(snap.sources[i].key) {
                snap.sources[i].flags &= ~mask
            }
            snapLock.lock(); current = snap; snapLock.unlock()
        }
    }

    /// Pod-mute warnings for the map status line. BTRX queue.
    public func setStatusNotices(_ lines: [String]) {
        stateLock.lock()
        let same = statusNotices == lines
        if !same { statusNotices = lines }
        stateLock.unlock()
        if !same && isRunning { updateStatus(monoUs()) }
    }

    /// Latest true-north yaw fed for the Drone Pod's stream.
    public var latestYawTrueDeg: Double? { stateLock.lock(); defer { stateLock.unlock() }; return _latestYawTrueDeg }
    private var _latestYawTrueDeg: Double?

    /// Banner × hides that source's suggestion for this session, without answering.
    public var ownDismissed: BtrxOwnAnswers { stateLock.lock(); defer { stateLock.unlock() }; return _ownDismissed }

    public func dismissOwnSuggestion(_ src: BtrxBearingSource) {
        stateLock.lock(); _ownDismissed = _ownDismissed.plus(key: src.key, srcId: src.srcId); stateLock.unlock()
        log(BtrxOwnResolve.dismissed(src.shortID))
    }

    public var newChipDismissed: Set<UInt64> { stateLock.lock(); defer { stateLock.unlock() }; return _newChipDismissed }

    public func dismissNewChip(_ key: UInt64) {
        stateLock.lock(); _newChipDismissed.insert(key); stateLock.unlock()
    }

    public func newSourceChip(in sources: [BtrxBearingSource], nowUs: Int64, focusKey: UInt64) -> BtrxNewSourceChip.Chip? {
        let dismissed = newChipDismissed
        return BtrxNewSourceChip.pick(sources, nowUs: nowUs, dismissed: dismissed, focusKey: focusKey, labelOf: { $0.uiName })
    }

    // Own-aircraft suggestion answers (Nov 17 watch test): "Own aircraft (saved)" went to the
    // pod's saved list only, so the layer's source stayed own-suspect and not ignored and the
    // card never closed. Answers are kept here, by address key and src_id, for the life of the
    // app (across layer restarts), and the card reads them, so it closes at once and never
    // comes back for that source. Same as Android.
    private var _ownAnswers = BtrxOwnAnswers()
    public var ownAnswers: BtrxOwnAnswers { stateLock.lock(); defer { stateLock.unlock() }; return _ownAnswers }
    private var _ownDismissed = BtrxOwnAnswers()
    private var userMutedKeys = Set<UInt64>()
    private var userMutedSrc = Set<Int>()
    private var userMutedLogical = Set<Int>()
    private var explicitFocusKey: UInt64 = 0
    private var _newChipDismissed = Set<UInt64>()
    private var statusNotices: [String] = []
    private var lastHdgLogMs: Int64?
    private var lastBbheadLogMs: Int64?
    private var drawThrottle = BtrxDrawLogThrottle()
    private var countLog = BtrxRc41.CountThrottle()
    private var airborneTracker = BtrxAirborne()
    private var posWallMs: Int64?
    private var podAglM: Double?
    private var podAglWallMs: Int64?
    /// Last ATT_OK roll and pitch. Shared with the steering sample built from the same report.
    private let attitudeHold = BtrxAttitudeHold()
    private var attRollX2: Int?
    private var attPitchX2: Int?
    private var attGated = false
    private var attSteerMs: Int64?
    private var attGimbalPitch: Double?
    private var attGimbalRollRaw: Double?
    private var attNotedStreams: Set<String> = []
    private var attNotedDesignator: String?
    private var lastAttLogMs: Int64?
    /// STEER targets already logged as kept visible despite bit 5. One line per src id.
    private var steerKeepLogged = Set<Int>()
    private var appLinkLogged = Set<String>()

    /// Main thread: the own-aircraft suggestion answered. `own` = "Own aircraft": ignored on this
    /// device at once (the caller also saves it on the pod when the firmware keeps a list);
    /// otherwise "Not mine": the suspect flag cleared. A flag write and a set update; never waits
    /// on grid work.
    public func answerOwnSuggestion(_ src: BtrxBearingSource, own: Bool) {
        stateLock.lock(); _ownAnswers = _ownAnswers.plus(key: src.key, srcId: src.srcId); stateLock.unlock()
        // Build 492: own aircraft is a reversible Mute, not an ignore.
        if own { setMuted([src.key], muted: true) } else { clearOwnSuspect(src.key) }
        log("BBOWN \(src.shortID) answered \(own ? "own aircraft" : "not mine")" + (src.srcId != 0 ? " (id \(src.srcId))" : ""))
    }

    // "Mute all except this": keys muted here for this session. Same as Android.
    private var _ignoredByAll = Set<UInt64>()
    public var ignoredByAll: Set<UInt64> { stateLock.lock(); defer { stateLock.unlock() }; return _ignoredByAll }

    /// "Mute all except this": mute every key in `plan` here (one flag write) and record them.
    public func applyIgnoreAll(_ plan: BtrxIgnoreAllPlan) {
        guard !plan.localKeys.isEmpty else { return }
        let mask = UInt32(BTRX_BEARING_SRC_IGNORED)
        withHandle(()) { h in _ = plan.localKeys.withUnsafeBufferPointer { btrx_bearing_set_source_flags(h, $0.baseAddress, $0.count, mask, mask) } }
        stateLock.lock(); _ignoredByAll.formUnion(plan.localKeys); stateLock.unlock()
        log("BBIGN all except \(plan.keepId): \(plan.localKeys.count) muted here, \(plan.podSrcIds.count) to the Drone Pod "
            + "(room \(plan.podRoom), \(plan.overLimit) over its list)")
    }

    /// Stop ignoring only what "Mute all except this" ignored here. Returns how many.
    @discardableResult
    public func restoreIgnoreAll() -> Int {
        stateLock.lock(); let keys = Array(_ignoredByAll).sorted(); _ignoredByAll.removeAll(); stateLock.unlock()
        guard !keys.isEmpty else { return 0 }
        let mask = UInt32(BTRX_BEARING_SRC_IGNORED)
        withHandle(()) { h in _ = keys.withUnsafeBufferPointer { btrx_bearing_set_source_flags(h, $0.baseAddress, $0.count, mask, 0) } }
        log("BBIGN restore: \(keys.count) no longer ignored here")
        return keys.count
    }

    /// Main thread: the own-aircraft suggestion answered "not on the drone".
    public func clearOwnSuspect(_ key: UInt64) {
        let cleared = UInt32(BTRX_BEARING_SRC_OWN_CLEARED)
        let mask = cleared | UInt32(BTRX_BEARING_SRC_OWN_SUSPECT)
        var k = key
        withHandle(()) { h in _ = btrx_bearing_set_source_flags(h, &k, 1, mask, cleared) }
    }

    public func setFade(_ settings: BtrxBearingSettings) {
        let s = settings.clamped()
        withHandle(()) { h in _ = btrx_bearing_set_fade(h, s.fadeTotalS, s.fadeShapeP) }
        if lagTrace { traceLog("BBv1 F \(monoUs()) \(s.fadeTotalS) \(s.fadeShapeP)") }
    }

    /// Rotation confirmation window. Applied on the next tick; a tentative link already open keeps its state.
    /// Logs `bearing: rotation confirmation N s` only when the clamped value changes.
    public func setLinkConfirm(_ confirmS: Float) {
        let s = BtrxBearingSettings(linkConfirmS: confirmS).clamped().linkConfirmS
        withHandle(()) { h in _ = btrx_bearing_set_link_confirm(h, s) }
        logLinkConfirm(s, always: false)
    }

    private func logLinkConfirm(_ seconds: Float, always: Bool) {
        if !always, loggedLinkConfirmS == seconds { return }
        loggedLinkConfirmS = seconds
        log("bearing: rotation confirmation \(Int(seconds.rounded())) s")
    }

    public func reset() { withHandle(()) { h in _ = btrx_bearing_reset(h, Int32(BTRX_BEARING_RESET_ALL), 0) } }

    /// Main thread: the overlay showing snapshot `seq` is on screen (T7).
    public func noteRendered(_ seq: UInt64) {
        snapLock.lock()
        let fresh = seq != lastRenderedSeq
        lastRenderedSeq = seq
        snapLock.unlock()
        guard fresh else { return }
        let now = monoUs()
        withHandle(()) { h in _ = btrx_bearing_note_rendered(h, seq, now) }
    }

    /// Host monotonic microseconds (the layer's clock), for the ray fade.
    public func nowUs() -> Int64 { monoUs() }
}

/// Own-aircraft suggestion answers, by address key and by src_id (an address that rotates keeps its src_id). Same as Android.
public struct BtrxOwnAnswers: Equatable, Sendable {
    public var keys: Set<UInt64> = []
    public var srcIds: Set<Int> = []
    public init(keys: Set<UInt64> = [], srcIds: Set<Int> = []) { self.keys = keys; self.srcIds = srcIds }
    public func plus(key: UInt64, srcId: Int) -> BtrxOwnAnswers {
        var out = self
        out.keys.insert(key)
        if srcId != 0 { out.srcIds.insert(srcId) }
        return out
    }
    public func minus(key: UInt64, srcId: Int) -> BtrxOwnAnswers {
        var out = self
        out.keys.remove(key)
        if srcId != 0 { out.srcIds.remove(srcId) }
        return out
    }
    public func answered(_ s: BtrxBearingSource) -> Bool { keys.contains(s.key) || (s.srcId != 0 && srcIds.contains(s.srcId)) }
}

/// Which source the own-aircraft card shows: the first suspect not ignored, not answered and not dismissed. Same as Android.
public enum BtrxOwnSuggestion {
    public static func pick(_ sources: [BtrxBearingSource], answers: BtrxOwnAnswers, dismissed: BtrxOwnAnswers = .init()) -> BtrxBearingSource? {
        sources.first { $0.ownSuspect && !$0.ignored && !answers.answered($0) && !dismissed.answered($0) }
    }
}

/// "Mute all except this": `localKeys` = every other tracked source, muted for this session.
/// `podSrcIds` = those with a src id (STEER_MUTE op 1 through the mute planner, not FILTER_LIST).
/// The planner enforces the pod cap; `podRoom` and `overLimit` stay 0.
public struct BtrxIgnoreAllPlan: Sendable, Equatable {
    public let keepKey: UInt64, keepId: String, localKeys: [UInt64], podSrcIds: [Int], podRoom: Int, overLimit: Int
    public init(keepKey: UInt64, keepId: String, localKeys: [UInt64], podSrcIds: [Int], podRoom: Int, overLimit: Int) {
        self.keepKey = keepKey; self.keepId = keepId; self.localKeys = localKeys; self.podSrcIds = podSrcIds
        self.podRoom = podRoom; self.overLimit = overLimit
    }
    public var count: Int { localKeys.count }
}

public enum BtrxIgnoreAllExcept {
    /// The pod saves only a source heard in the last 60 s; leave a margin for the relay.
    public static let podHeardUs: Int64 = 50_000_000
    public static let podListMax = 32

    /// Never the kept source (nor another address with its src id or logical id); skips sources
    /// already ignored here (own aircraft) and suspected own aircraft. Saved-list support and
    /// how full that list is are ignored: this is a session mute, not FILTER_LIST.
    public static func plan(_ sources: [BtrxBearingSource], nowUs: Int64, keep: BtrxBearingSource, savedSrcIds: [Int],
                            podStored: Int?, podSupported: Bool) -> BtrxIgnoreAllPlan {
        _ = nowUs
        _ = savedSrcIds
        _ = podStored
        _ = podSupported
        let others = sources.filter { s in
            s.key != keep.key
                && !(keep.logicalId != 0 && s.logicalId == keep.logicalId)
                && !(keep.srcId != 0 && s.srcId == keep.srcId) && !s.ignored && !s.ownSuspect
        }.enumerated().sorted { a, b in
            let ra = a.element.maxRssiDbm ?? Int.min, rb = b.element.maxRssiDbm ?? Int.min
            if ra != rb { return ra > rb }
            if a.element.reportsIn != b.element.reportsIn { return a.element.reportsIn > b.element.reportsIn }
            return a.offset < b.offset
        }.map(\.element)
        var pod: [Int] = []
        for s in others where s.srcId != 0 && !pod.contains(s.srcId) { pod.append(s.srcId) }
        return BtrxIgnoreAllPlan(keepKey: keep.key, keepId: keep.displayName, localKeys: others.map(\.key), podSrcIds: pod,
                                 podRoom: 0, overLimit: 0)
    }
}

/// Lag-trace position line. Lat and lon are never written. Eight fields follow `P`.
public enum BtrxPoseTrace {
    public static func position(tUs: Int64, mask: UInt32, lat: Double, lon: Double, agl: Float) -> String {
        _ = (lat, lon)
        return "BBv1 P \(tUs) \(mask) <redacted> <redacted> \(agl) 0 0 0"
    }
}

/// Panel and pane wording, identical to Android's BtrxBearingText.
public enum BtrxBearingText {
    public static let panelTitle = "BTRX sources here"
    public static let muteAll = "Mute all"
    public static let unmuteAll = "Unmute all"
    /// Build 491: per-row shading toggle in the sources panel.
    public static let unmute = "Unmute"
    public static let muteRow = "Mute"
    public static let done = "Done"
    public static let section = "Bearing map layer"
    public static let layerTitle = "Bearing layer"
    public static let layerHint = "Always on while BTRX is enabled, with no switch; drawn on the map while the map is the primary view. Shades where each BTRX source is likely to be; tap the shading to show or hide sources."
    public static let layerRetry = "Try again"
    /// Nov 23: the panel's sources were all not heard for a minute (Show N older lists them).
    public static let panelSources = "Sources"
    public static let panelAllStale = "Not heard in the last minute."
    public static let hideOlder = "Hide older"
    public static func showOlder(_ n: Int) -> String { "Show \(n) older (not heard for 1 min)" }
    public static let fadeTime = "Fade time"
    public static let fadeShape = "Fade shape"
    public static let rotationConfirm = "Rotation confirmation"
    public static let rotationConfirmHint = "How long the old address must stay silent before the new one takes over its identity."
    public static let lagTrace = "Lag trace log (restarts the layer)"
    public static let sources = "Sources"
    public static let noSources = "No sources yet."
    public static let ignore = "Ignore (own aircraft)"
    public static let unignore = "Stop ignoring"
    public static let focus = "Focus this source"
    public static let clearFocus = "Clear focus"
    public static let ownSuggestSave = "Own aircraft"
    public static let ownSuggestKeep = "Not mine"
    public static let ownSuggestCollapse = "Collapse"
    public static let ignoreAllExcept = "Mute all except this"
    public static let ignoreAllConfirm = "Mute"
    public static let cancel = "Cancel"

    /// The confirmation title: "Mute 27 other sources?".
    public static func ignoreAllTitle(_ n: Int) -> String { "Mute \(n) other source\(n == 1 ? "" : "s")?" }

    /// Session mute only. `podSupported` is unused: this is not the saved FILTER_LIST.
    public static func ignoreAllDetail(_ p: BtrxIgnoreAllPlan, podSupported: Bool = false) -> String {
        _ = podSupported
        return "Keeps \(p.keepId). Mutes \(p.count) other source\(p.count == 1 ? "" : "s") for this session."
    }
    public static let ownSuspectTag = "own aircraft?"
    public static let strongestHere = "strongest here"
    public static let pinnedTitle = "BTRX source located"
    public static let close = "Close"
    /// The × at the top right of a map popup: hides the popup; focus and mutes stay as they are.
    public static let dismiss = "Dismiss"

    /// Own-aircraft suggestion banner (Nov 17: one line; it was a three-line card over the map).
    public static func ownSuggestion(_ s: BtrxBearingSource) -> String { "\(s.uiName) (\(s.className)) on the drone?" }

    /// The banner collapsed to a chip.
    public static func ownSuggestionCollapsed(_ s: BtrxBearingSource) -> String { "\(s.uiName) on drone?" }

    /// Why it is suggested (the banner's accessibility description).
    public static let ownSuggestWhy = "Stronger than -40 dBm for a minute while the drone moved. No estimate is drawn for it until you decide."

    /// Inspect card of a pinned source: one line per field. Same as Android.
    public static func inspectLines(_ s: BtrxBearingSource, nowUs: Int64) -> [String] {
        let makeHex = String(format: "0x%04X", s.make & 0xFFFF)
        let makePart = s.make == 0 ? "Make ?" : "Make \(makeHex)" + (s.makeName.map { " (\($0))" } ?? "")
        let ident = "\(makePart) · model \(BtrxIdentText.modelDesc(modelKind: s.modelKind, model: s.model)) · addr \(BtrxIdentText.addrTypeName(s.addrType)) · logical #\(s.logicalId)"
        var out = ["Source \(s.uiName)" + (s.srcId != 0 ? " (id \(s.srcId))" : "") + " · \(s.className)", ident]
        if s.linkState == BtrxIdentText.linkTentative {
            out.append(String(format: "continues an earlier address (confidence %.2f)", s.linkConfidence))
        }
        if s.launch { out.append("Heard strongly near the takeoff spot" + (s.muted ? " (muted)" : "")) }
        if let e = s.estimate {
            out.append(String(format: "Estimate %.6f, %.6f", e.lat, e.lon))
            out.append("Uncertainty ±\(Int(e.plusMinus2sM.rounded())) m (2σ)" + (e.ambiguous ? " · ambiguous" : ""))
        }
        out.append("Reports \(s.logicalReportsInWindow) in the fade window (\(s.reportsUsed) used of \(s.reportsIn))")
        out.append("Last heard \(lastHeard(nowUs: nowUs, lastUs: s.lastHeardUs))")
        if let peak = s.maxRssiDbm {
            out.append("Peak RSSI \(peak) dBm" + (s.lastRssiDbm.map { " (latest \($0) dBm)" } ?? ""))
        }
        return out
    }

    /// Distance and true bearing from the camera crosshair to a target: "42 m · 135°".
    /// Build 495: the distance follows the Display units setting (ft or mi when imperial).
    public static func crosshairToTarget(distanceM: Double, bearingDeg: Double, units: DisplayUnits = .current) -> String {
        let b = Int((bearingDeg.truncatingRemainder(dividingBy: 360) + 360).truncatingRemainder(dividingBy: 360).rounded()) % 360
        return "\(units.distance(distanceM)) · \(b)°"
    }

    public static func className(_ devClass: Int) -> String {
        switch devClass {
        case 1: return "phone"
        case 2: return "watch"
        case 3: return "hearing aid"
        case 4: return "tag"
        case 5: return "audio"
        case 6: return "computer"
        default: return "unknown"
        }
    }

    public static func minutes(_ m: Int) -> String { m == 1 ? "1 min" : "\(m) min" }
    public static func seconds(_ n: Int) -> String { "\(n) s" }
    public static func halfStrength(_ seconds: Float) -> String { "half strength at \(BtrxBearingSettings.minSec(seconds))" }

    public static func lastHeard(nowUs: Int64, lastUs: Int64) -> String {
        let s = max(0, (nowUs - lastUs) / 1_000_000)
        if s < 60 { return "\(s) s ago" }
        if s < 3600 { return "\(s / 60) min ago" }
        return "\(s / 3600) h ago"
    }

    public static func reports(_ n: Int) -> String { n == 1 ? "1 rpt" : "\(n) rpt" }

    /// Map label (ABI 4): `Apple/0x10-1 · 42 · -61 dBm · ±18 m`. No class word, no address hash.
    /// Superseded sources should not be labelled (``BtrxBearingView/labelShown``).
    public static func label(_ s: BtrxBearingSource, name: String? = nil) -> String {
        let rssi = s.lastRssiDbm.map { " · \($0) dBm" } ?? ""
        var base = "\(name ?? s.uiName) · \(s.logicalReportsInWindow)\(rssi)"
        if s.ownSuspect { base += " · \(ownSuspectTag)" }
        guard let est = s.estimate else { return base }
        return base + " · ±\(Int(est.plusMinus2sM.rounded())) m" + (est.ambiguous ? " · ambiguous" : "")
    }

    /// Status screen (spec 3.4).
    public static func lostLine(_ st: BtrxBearingStats) -> String {
        st.deskLostKnown
            ? "Reports lost while no app: \(st.deskLostSinceConnect) since connect (\(st.deskLost) since the Desk Pod started)"
            : "Reports lost while no app: unknown (older firmware)"
    }

    public static func lagLine(_ st: BtrxBearingStats) -> String {
        func f(_ l: BtrxBearingLag?) -> String { guard let l, l.count > 0 else { return "–" }; return "p50 \(l.p50Ms) / p99 \(l.p99Ms) ms" }
        let pod = st.lag.count > 0 ? st.lag[0] : nil, total = st.lag.count > 7 ? st.lag[7] : nil
        return "Lag: pod→arrival \(f(pod)); total \(f(total)); late \(st.lateDropped), history \(st.backlogHistory)"
    }

    public static func countsLine(_ st: BtrxBearingStats) -> String {
        "Reports \(st.reportsIn): used \(st.used), gated \(st.gated), no heading \(st.noHeading), no position \(st.noPosition)"
    }

    /// Older than this, the input counts as missing in the status line.
    public static let statusSteerStaleS: Float = 10, statusYawStaleS: Float = 3, statusPositionStaleS: Float = 5

    /// Map status while the layer is on and draws nothing (field test, Nov 13): the first
    /// missing input, then the report counts; nil while shading is on screen. Same as Android.
    public static func statusLine(_ i: BtrxBearingStatusInput) -> String? {
        func stale(_ age: Float?, _ limit: Float) -> Bool { age.map { $0 > limit } ?? true }
        let reason: String? = i.drawing ? nil : {
            if stale(i.steerAgeS, statusSteerStaleS) { return "Bearing layer: no reports from the paired Drone Pod" }
            if i.designator == nil && i.liveStreams == 0 {
                return "Bearing layer: no drone video. The heading comes from the live stream of the drone carrying the Drone Pod"
            }
            if i.designator == nil { return "Bearing layer: on the stream of the drone carrying the Drone Pod, tap \"Drone Pod is on this drone\"" }
            if stale(i.yawAgeS, statusYawStaleS) { return "Bearing layer: no heading from \(i.designator!) video (DJI SEI)" }
            if stale(i.positionAgeS, statusPositionStaleS) { return "Bearing layer: no Remote ID position for \(i.designator!)" }
            if i.allHidden { return "Bearing layer: every source with shading is hidden" }
            if (i.stats?.used ?? 0) == 0 { return "Bearing layer: no report placed yet" }
            return "Bearing layer: shading still too faint to show"
        }()
        let base: String?
        if reason == nil { base = nil }
        else if i.stats == nil || i.stats?.reportsIn == 0 { base = reason }
        else if let st = i.stats {
            base = reason! + "\nReports \(st.reportsIn): placed \(st.used), no heading \(st.noHeading), " +
                "no position \(st.noPosition), late \(st.lateDropped), gated \(st.gated)"
        } else { base = reason }
        var extras: [String] = []
        if i.stats?.rollDistrusted == true {
            extras.append(BtrxDirectionCue.rollWarning(mountCalibrated: i.mountCalibrated, airborne: i.airborne))
        }
        extras.append(contentsOf: i.notices.filter { !$0.isEmpty })
        if base == nil && extras.isEmpty { return nil }
        if base == nil { return extras.joined(separator: "\n") }
        if extras.isEmpty { return base }
        return base! + "\n" + extras.joined(separator: "\n")
    }

    /// pps_x10 above this is not a phase. Round-trip uncertainty at or above this stays on TIME_PONG.
    public static let ppsX10Max = 9999
    public static let ppsMaxUncertMs: Int64 = 450

    public static func clockLine(_ st: BtrxBearingStats) -> String {
        switch st.offsetSource {
        case 3: return "Pod clock: aircraft PPS, ±\(st.podOffsetErrMs) ms"
        case 2: return "Pod clock: TIME_PONG, ±\(st.podOffsetErrMs) ms"
        case 1: return "Pod clock: arrival minimum (no TIME_PONG yet)"
        default: return "Pod clock: not yet known"
        }
    }

    /// One line when pps_ok changes, and the first time it arrives set.
    /// diff is the PPS phase minus the phone sub-second of (t1+t4)/2, wrapped to [-500, 500) ms.
    public static func ppsChangeLog(fromOk: Bool, toOk: Bool, ppsX10: Int, t1Us: Int64, t4Us: Int64, source: String) -> String {
        let phaseUs = Int64(ppsX10) * 100
        let coarse = (t1Us + t4Us) / 2
        var sub = coarse % 1_000_000
        if sub < 0 { sub += 1_000_000 }
        var diff = phaseUs - sub
        diff %= 1_000_000
        if diff < 0 { diff += 1_000_000 }
        if diff >= 500_000 { diff -= 1_000_000 }
        return "BBCLOCK pps_ok=\(fromOk ? 1 : 0)->\(toOk ? 1 : 0) pps_x10=\(ppsX10) " +
            "phase_ms=\(ppsTenths(phaseUs)) host_subsec_ms=\(ppsTenths(sub)) diff_ms=\(ppsTenths(diff)) source=\(source)"
    }

    private static func ppsTenths(_ us: Int64) -> String {
        let neg = us < 0
        var t = us / 100
        if neg { t = -t }
        return "\(neg ? "-" : "")\(t / 10).\(t % 10)"
    }
}
