import Foundation

/// Last ATT_OK roll and pitch. Firmware 0x0113 clears ATT_OK once the IMU sample is more than 1 s
/// old. The last good angles stay in use, with that sample's timestamp, until 3 s after it. Past
/// that they are still the angles passed on, with `trusted == false`. The steering engine treats
/// that the way it treats an untrusted roll: `imuOk` is false, so it does not correct for roll and
/// does not gate. The angles are not replaced with zero.
public final class BtrxAttitudeHold {
    public struct Fix: Equatable, Sendable {
        public let rollX2: Int
        public let pitchX2: Int
        /// Pod-clock time of the IMU sample these angles came from.
        public let attitudeMs: Int64
        /// Host arrival of the report that carried that sample.
        public let arrivalMs: Int64
        public let trusted: Bool
    }

    private struct Good {
        let rollX2: Int
        let pitchX2: Int
        let attitudeMs: Int64
        let arrivalMs: Int64
    }

    private var good: Good?

    /// Pod-clock time of the held sample. Nil until the first ATT_OK report. Stays put while ATT_OK is clear.
    public var attitudeMs: Int64? { good?.attitudeMs }

    /// Host arrival of the held sample. Nil until the first ATT_OK report.
    public var arrivalMs: Int64? { good?.arrivalMs }

    public init() {}

    public func reset() {
        good = nil
    }

    /// Angles to use for `readingMs` on the pod clock. An ATT_OK sample replaces the held one.
    /// Otherwise the held sample stays trusted while `readingMs` is less than 3 s after it
    /// (and not more than 1 s before it).
    public func apply(report: BtrxRc37Wire.SrcReport, arrivalMs: Int64, readingMs: Int64) -> Fix {
        if report.attOk && report.attAge != BtrxRc37Wire.ageNone {
            let next = Good(rollX2: report.rollX2, pitchX2: report.pitchX2, attitudeMs: report.attitudeMs, arrivalMs: arrivalMs)
            good = next
            return Fix(rollX2: next.rollX2, pitchX2: next.pitchX2, attitudeMs: next.attitudeMs, arrivalMs: next.arrivalMs,
                       trusted: Self.fresh(readingMs: readingMs, attitudeMs: next.attitudeMs))
        }
        guard let held = good else {
            return Fix(rollX2: report.rollX2, pitchX2: report.pitchX2, attitudeMs: report.attitudeMs, arrivalMs: arrivalMs, trusted: false)
        }
        let age = readingMs - held.attitudeMs
        let trusted = age < Self.holdMs && age >= -Self.freshMs
        return Fix(rollX2: held.rollX2, pitchX2: held.pitchX2, attitudeMs: held.attitudeMs, arrivalMs: held.arrivalMs, trusted: trusted)
    }

    private static func fresh(readingMs: Int64, attitudeMs: Int64) -> Bool {
        let age = readingMs - attitudeMs
        return age <= freshMs && age >= -freshMs
    }

    /// ATT_OK window already used by the sample: |attitude − reading| ≤ 1 s.
    public static let freshMs: Int64 = 1_000

    /// Stop trusting the last good sample once the reading is this long after it.
    public static let holdMs: Int64 = 3_000
}
