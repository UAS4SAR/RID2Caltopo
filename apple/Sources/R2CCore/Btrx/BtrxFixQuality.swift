import Foundation

/// Quality line for the focused Nearby row (SPEC-465).
/// Grades use only the inputs that are present and finite. Fewer than ``MIN_KNOWN_GRADES``
/// known grades prints ``UNKNOWN``. The text never fills an unknown value with a default.
/// `plusMinus2sM` is the floored 2σ semi-major already stored on the estimate.
public enum BtrxFixQuality {
    public static let EFF_GOOD = 30.0
    public static let EFF_FAIR = 10.0
    public static let SPREAD_GOOD_DEG = 60.0
    public static let SPREAD_FAIR_DEG = 30.0
    public static let GATED_GOOD = 0.25
    public static let GATED_FAIR = 0.5
    public static let HEADING_GOOD_S = 1.0
    public static let HEADING_FAIR_S = 3.0
    public static let MIN_KNOWN_GRADES = 3

    public static let GRADE_GOOD = "Good"
    public static let GRADE_FAIR = "Fair"
    public static let GRADE_POOR = "Poor"
    public static let UNKNOWN = "—"
    /// Value of ``line``'s heading source when the cue yaw is DJI SEI camera yaw.
    public static let HEADING_VIDEO = "video"
    public static let VIDEO_HEADING = "video heading"
    public static let VIDEO_HEADING_STALE = "video heading (stale)"

    private enum Band: Int { case poor, fair, good }

    /// Share of reports that were not used. Nil when `reportsIn` is 0
    /// (no fraction) or the result is not finite.
    public static func gatedFraction(reportsUsed: Int, reportsIn: Int) -> Double? {
        if reportsIn == 0 { return nil }
        let fraction = 1.0 - Double(reportsUsed) / Double(reportsIn)
        return fraction.isFinite ? fraction : nil
    }

    /// Pairwise bearing spread of the book (same as Android `BtrxRc35.bearingSpreadDeg`).
    /// Nil when the book has no rays, or the spread is not finite.
    public static func spreadDeg(_ rays: [BtrxRayFit.Obs]) -> Double? {
        if rays.isEmpty { return nil }
        return finite(bearingSpreadDeg(rays))
    }

    /// Floored 2σ semi-major, metres. Nil when there is no estimate or the axis is not finite.
    public static func pm2sM(_ estimate: BtrxBearingEstimate?) -> Double? {
        guard let estimate else { return nil }
        return finite(Double(estimate.plusMinus2sM))
    }

    /// Worst of the known grades among effective reports, bearing spread, gated fraction,
    /// and heading age. ``UNKNOWN`` when fewer than ``MIN_KNOWN_GRADES`` of those are known.
    public static func grade(
        effectiveReports: Double?,
        bearingSpreadDeg: Double?,
        gatedFraction: Double?,
        headingAgeS: Double?
    ) -> String {
        let known = [bandEff(effectiveReports), bandSpread(bearingSpreadDeg), bandGated(gatedFraction), bandHeading(headingAgeS)].compactMap { $0 }
        guard known.count >= MIN_KNOWN_GRADES, let worst = known.min(by: { $0.rawValue < $1.rawValue }) else { return UNKNOWN }
        return label(worst)
    }

    /// `"<Grade> · <N> rays, <S>° spread, ±<M> m, <video heading|—>"`.
    /// A video heading older than ``HEADING_FAIR_S`` prints ``VIDEO_HEADING_STALE``.
    /// `headingSource` is ``HEADING_VIDEO`` or ``BtrxRc35/headingDji`` for video yaw.
    public static func line(
        effectiveReports: Double?,
        bearingSpreadDeg: Double?,
        gatedFraction: Double?,
        headingAgeS: Double?,
        rays: Int?,
        pm2sM: Double?,
        headingSource: String?
    ) -> String {
        let grade = grade(effectiveReports: effectiveReports, bearingSpreadDeg: bearingSpreadDeg, gatedFraction: gatedFraction, headingAgeS: headingAgeS)
        let count = rays.map(String.init) ?? UNKNOWN
        let spread = whole(bearingSpreadDeg)
        let metres = whole(pm2sM)
        let heading = headingWords(headingSource, headingAgeS)
        return "\(grade) · \(count) rays, \(spread)° spread, ±\(metres) m, \(heading)"
    }

    private static func finite(_ value: Double?) -> Double? {
        guard let value, value.isFinite else { return nil }
        return value
    }

    /// Maximum smallest-angle gap between any two bearings. Matches Android `bearingSpreadDeg`.
    /// A non-finite delta fails the whole spread, so ``spreadDeg`` returns nil.
    private static func bearingSpreadDeg(_ rays: [BtrxRayFit.Obs]) -> Double {
        var spread = 0.0
        for i in rays.indices {
            for j in (i + 1)..<rays.count {
                let delta = angleDeltaDeg(rays[i].bearingDeg, rays[j].bearingDeg)
                if !delta.isFinite { return delta }
                if delta > spread { spread = delta }
            }
        }
        return spread
    }

    private static func angleDeltaDeg(_ a: Double, _ b: Double) -> Double {
        var d = abs(a - b).truncatingRemainder(dividingBy: 360)
        if d > 180 { d = 360 - d }
        return d
    }

    private static func bandEff(_ value: Double?) -> Band? {
        guard let v = finite(value) else { return nil }
        if v >= EFF_GOOD { return .good }
        if v >= EFF_FAIR { return .fair }
        return .poor
    }

    private static func bandSpread(_ value: Double?) -> Band? {
        guard let v = finite(value) else { return nil }
        if v >= SPREAD_GOOD_DEG { return .good }
        if v >= SPREAD_FAIR_DEG { return .fair }
        return .poor
    }

    private static func bandGated(_ value: Double?) -> Band? {
        guard let v = finite(value) else { return nil }
        if v <= GATED_GOOD { return .good }
        if v <= GATED_FAIR { return .fair }
        return .poor
    }

    private static func bandHeading(_ value: Double?) -> Band? {
        guard let v = finite(value) else { return nil }
        if v <= HEADING_GOOD_S { return .good }
        if v <= HEADING_FAIR_S { return .fair }
        return .poor
    }

    private static func label(_ band: Band) -> String {
        switch band {
        case .good: return GRADE_GOOD
        case .fair: return GRADE_FAIR
        case .poor: return GRADE_POOR
        }
    }

    private static func videoHeading(_ headingSource: String?) -> Bool {
        headingSource == HEADING_VIDEO || headingSource == BtrxRc35.headingDji
    }

    private static func headingWords(_ headingSource: String?, _ headingAgeS: Double?) -> String {
        if !videoHeading(headingSource) { return UNKNOWN }
        guard let age = finite(headingAgeS) else { return UNKNOWN }
        return age > HEADING_FAIR_S ? VIDEO_HEADING_STALE : VIDEO_HEADING
    }

    private static func whole(_ value: Double?) -> String {
        guard let v = finite(value) else { return UNKNOWN }
        return String(Int(v.rounded()))
    }
}
