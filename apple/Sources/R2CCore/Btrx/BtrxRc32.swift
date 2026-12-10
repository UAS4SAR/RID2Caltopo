import Foundation

/// RC-32 pure helpers. Same numbers, ids, and sentences as Android's BtrxRc32.kt.
/// No radio, disk, or UI.

/// Age in milliseconds. Nil when `at` is missing or ``Int64.min`` (subtracting that traps).
public enum BtrxTime {
    public static func ageMs(now: Int64, at: Int64?) -> Int64? {
        guard let at, at != Int64.min else { return nil }
        let diff = now.subtractingReportingOverflow(at)
        if diff.overflow { return nil }
        return diff.partialValue
    }

    /// True while a mute-session reset must wait. A nil or ``Int64.min`` `at` (never reset) is not blocked.
    public static func muteResetBlocked(now: Int64, at: Int64?) -> Bool {
        guard let age = ageMs(now: now, at: at) else { return false }
        return age < 2_000
    }
}

/// One timed boolean (an ACK, a HEALTH, or a STEER bit) for freshest-wins checks.
public struct BtrxTimedFlag: Equatable, Sendable {
    public var value: Bool
    public var atMs: Int64
    public init(value: Bool, atMs: Int64) {
        self.value = value
        self.atMs = atMs
    }
}

public enum BtrxFlagFreshness {
    /// Newest sample by arrival time. Equal times keep the later argument.
    public static func newest(_ samples: [BtrxTimedFlag?]) -> Bool? {
        var best: BtrxTimedFlag?
        for sample in samples {
            guard let sample else { continue }
            if best == nil || sample.atMs >= best!.atMs { best = sample }
        }
        return best?.value
    }
}

/// Airborne from the position feed the bearing layer already has.
/// Airborne when a sample no older than 5 s has AGL ≥ 3.0 m. It stays airborne until
/// AGL < 1.0 m has held for 10 s, or no position for 60 s.
public struct BtrxAirborne: Equatable, Sendable {
    public static let upM = 3.0
    public static let downM = 1.0
    public static let freshMs: Int64 = 5_000
    public static let landHoldMs: Int64 = 10_000
    public static let lostMs: Int64 = 60_000

    public private(set) var airborne = false
    private var lowSinceMs: Int64?

    public init() {}

    public mutating func update(aglM: Double?, positionAtMs: Int64?, nowMs: Int64) {
        guard let positionAtMs, let age = BtrxTime.ageMs(now: nowMs, at: positionAtMs), age >= 0 else {
            airborne = false
            lowSinceMs = nil
            return
        }
        if age >= Self.lostMs {
            airborne = false
            lowSinceMs = nil
            return
        }
        if age <= Self.freshMs, let agl = aglM, agl.isFinite {
            if agl >= Self.upM {
                airborne = true
                lowSinceMs = nil
            } else if airborne && agl < Self.downM {
                if lowSinceMs == nil { lowSinceMs = nowMs }
            } else if airborne {
                lowSinceMs = nil
            }
        }
        if airborne, let low = lowSinceMs, let held = BtrxTime.ageMs(now: nowMs, at: low), held >= Self.landHoldMs {
            airborne = false
            lowSinceMs = nil
        }
    }
}

/// `BBATT` lines and the Desk Pod link-health sentence. `air_att` is always `none`:
/// the DJI SEI has no airframe roll or pitch.
public enum BtrxAttLog {
    public static func signedGimbalRoll(_ degrees: Double?) -> Double? {
        guard let degrees, degrees.isFinite else { return nil }
        return degrees > 180 ? degrees - 360 : degrees
    }

    public static func line(tMs: Int64, podRollDeg: Double?, podPitchDeg: Double?, podAgeMs: Int64?,
                            podSat: Bool, podGated: Bool, rollDistrusted: Bool,
                            gimbalPitchDeg: Double?, gimbalRollDeg: Double?, aglM: Double?,
                            stream: String) -> String {
        let roll = fmt1(podRollDeg)
        let pitch = fmt1(podPitchDeg)
        let age = podAgeMs.map(String.init) ?? "-"
        let trust = rollDistrusted ? "distrusted" : "trusted"
        let gPitch = fmt1(gimbalPitchDeg)
        let gRoll = fmt3(gimbalRollDeg)
        let agl = fmt1(aglM)
        return "BBATT t_ms=\(tMs) pod_roll=\(roll) pod_pitch=\(pitch) pod_age_ms=\(age) pod_sat=\(podSat ? 1 : 0) pod_gated=\(podGated ? 1 : 0) roll_trust=\(trust) air_att=none gimbal_pitch=\(gPitch) gimbal_roll=\(gRoll) agl=\(agl) stream=\(stream)"
    }

    public static func note(stream: String) -> String {
        "BBATT note stream=\(stream) airframe_roll_pitch=absent source=dji-sei-245 (tag 4: yaw, gimbal pitch, gimbal roll word, position; tags 6/9/10 constant or optics)"
    }

    /// Link health. Roll and pitch are nil when no report has arrived.
    public static func linkHealth(rollDeg: Double?, pitchDeg: Double?, ageS: Int?) -> String {
        guard let rollDeg, let pitchDeg, let ageS else { return noReport }
        return "Pod attitude: roll \(fmt1(rollDeg))° pitch \(fmt1(pitchDeg))° (age \(ageS) s). The DJI stream carries no aircraft roll or pitch to compare."
    }

    public static let noReport = "Pod attitude: no report yet."

    private static func fmt1(_ v: Double?) -> String {
        guard let v, v.isFinite else { return "-" }
        return String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), v)
    }

    private static func fmt3(_ v: Double?) -> String {
        guard let v, v.isFinite else { return "-" }
        return String(format: "%.3f", locale: Locale(identifier: "en_US_POSIX"), v)
    }
}

/// Live compass trust from ORIENT only. HEALTH `hdg_q` and ACK `trusted` do not feed it.
public final class BtrxCompassTrust {
    public enum Live: String, Sendable, Equatable {
        case unknown, good, disturbed
    }

    public static let fieldFraction = 0.40
    public static let badMs: Int64 = 10_000
    public static let goodMs: Int64 = 5_000
    public static let lostMs: Int64 = 30_000

    public private(set) var live: Live = .unknown
    private let clock: () -> Int64
    private var refUt: Double?
    private var lastOrientMs: Int64?
    private var badSinceMs: Int64?
    private var goodSinceMs: Int64?

    public init(clock: @escaping () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }) {
        self.clock = clock
    }

    /// Newest ACK `ref_ut`. Zero is ignored (no saved reference).
    public func noteRefUt(_ ut: Double?) {
        if let ut, ut > 0 { refUt = ut }
    }

    /// `true` when `|mag − ref| / ref > 0.40`. Unknown `ref` falls back to the firmware `field-off` bit.
    public static func fieldDisturbed(magUt: Double?, refUt: Double?, firmwareFieldOff: Bool) -> Bool {
        if let ref = refUt, ref > 0, let mag = magUt, mag.isFinite {
            return abs(mag - ref) / ref > fieldFraction
        }
        return firmwareFieldOff
    }

    public static func sampleGood(ok: Bool, magCal: Bool, magUt: Double?, refUt: Double?, firmwareFieldOff: Bool) -> Bool {
        ok && magCal && !fieldDisturbed(magUt: magUt, refUt: refUt, firmwareFieldOff: firmwareFieldOff)
    }

    /// HEALTH heading quality is shown on the Desk Pod screen and does not change live trust.
    public func noteHealthHdgQ(_ hdgQ: Int) { _ = hdgQ }

    public func noteOrient(atMs: Int64, ok: Bool, magCal: Bool, magUt: Double?, firmwareFieldOff: Bool) {
        expire(nowMs: atMs)
        lastOrientMs = atMs
        let good = Self.sampleGood(ok: ok, magCal: magCal, magUt: magUt, refUt: refUt, firmwareFieldOff: firmwareFieldOff)
        if good {
            badSinceMs = nil
            if live == .unknown {
                live = .good
                goodSinceMs = nil
            } else if live == .disturbed {
                if goodSinceMs == nil { goodSinceMs = atMs }
                if let since = goodSinceMs, let held = BtrxTime.ageMs(now: atMs, at: since), held >= Self.goodMs {
                    live = .good
                    goodSinceMs = nil
                }
            } else {
                goodSinceMs = nil
            }
        } else {
            goodSinceMs = nil
            if live == .disturbed {
                badSinceMs = nil
            } else {
                if badSinceMs == nil { badSinceMs = atMs }
                if let since = badSinceMs, let held = BtrxTime.ageMs(now: atMs, at: since), held >= Self.badMs {
                    live = .disturbed
                    badSinceMs = nil
                }
            }
        }
    }

    public func tick(nowMs: Int64? = nil) {
        expire(nowMs: nowMs ?? clock())
    }

    public func reset() {
        live = .unknown
        refUt = nil
        lastOrientMs = nil
        badSinceMs = nil
        goodSinceMs = nil
    }

    private func expire(nowMs: Int64) {
        guard let last = lastOrientMs, let age = BtrxTime.ageMs(now: nowMs, at: last), age >= Self.lostMs else { return }
        live = .unknown
        badSinceMs = nil
        goodSinceMs = nil
        lastOrientMs = nil
    }
}

/// `BBUI` lines. Identical disabled lines are not repeated by the caller.
public enum BtrxUiLog {
    public static func tap(id: String, state: String) -> String { "BBUI tap id=\(id) state=\(state)" }
    public static func disabled(id: String, reason: String) -> String { "BBUI disabled id=\(id) reason=\"\(reason)\"" }
    public static func enabled(id: String) -> String { "BBUI enabled id=\(id)" }
}

public struct BtrxUiGate: Equatable, Sendable {
    public var enabled: Bool
    public var reason: String
    public init(enabled: Bool, reason: String) {
        self.enabled = enabled
        self.reason = enabled ? "" : reason
    }
}

/// Why an IMU or compass button is enabled. The reason is the grey line under a disabled button.
public enum BtrxUiGates {
    public static let ids = ["imu_calibrate", "imu_starboard", "imu_cancel", "imu_check", "imu_clear", "imu_close", "compass_start", "compass_end"]

    public static func evaluate(paired: Bool, linkReady: Bool, droneBuild: Int?, view: BtrxImuCal.View, firmwareTooOld: Bool = false) -> [String: BtrxUiGate] {
        let block = common(paired: paired, linkReady: linkReady, droneBuild: droneBuild, firmwareTooOld: firmwareTooOld)
        let session = view.compass.state == .STARTING || view.compass.state == .OPEN || view.compass.state == .ENDING
        func gate(_ on: Bool, _ why: String) -> BtrxUiGate { BtrxUiGate(enabled: on, reason: why) }
        return [
            "imu_calibrate": gate(block == nil && view.canStart, block ?? calibrateReason(view, session: session)),
            "imu_starboard": gate(block == nil && view.canStartStarboard, block ?? starboardReason(view, session: session)),
            "imu_cancel": gate(view.canCancel, BtrxDeskPodText.uiNoCalInProgress),
            "imu_check": gate(block == nil && view.canCheckOrClear, block ?? checkReason(view)),
            "imu_clear": gate(block == nil && view.canClear, block ?? clearReason(view, session: session)),
            "imu_close": gate(view.canClose, BtrxDeskPodText.uiNoResult),
            "compass_start": gate(block == nil && view.compass.canStart, block ?? compassStartReason(view, session: session)),
            "compass_end": gate(block == nil && view.compass.canEnd, block ?? compassEndReason(view)),
        ]
    }

    private static func common(paired: Bool, linkReady: Bool, droneBuild: Int?, firmwareTooOld: Bool) -> String? {
        if !paired { return BtrxDeskPodText.uiNoPod }
        if !linkReady { return BtrxDeskPodText.uiLinkNotReady }
        if firmwareTooOld { return BtrxDeskPodText.uiFirmwareOld }
        _ = droneBuild
        return nil
    }

    private static func calibrateReason(_ v: BtrxImuCal.View, session: Bool) -> String {
        if v.step == .STBD_COUNTDOWN { return BtrxDeskPodText.uiCountdown }
        if v.waiting { return BtrxDeskPodText.uiBusy }
        if session { return BtrxDeskPodText.uiCompassOpen }
        if BtrxImuCal.flowSteps.contains(v.step) || v.step == .CLEARING || v.step == .CHECKING { return BtrxDeskPodText.uiMountBusy }
        return BtrxDeskPodText.uiNotNow
    }

    private static func starboardReason(_ v: BtrxImuCal.View, session: Bool) -> String {
        if v.step == .STBD_COUNTDOWN { return BtrxDeskPodText.uiCountdown }
        if v.waiting { return BtrxDeskPodText.uiBusy }
        if session { return BtrxDeskPodText.uiCompassOpen }
        if BtrxImuCal.flowSteps.contains(v.step) || v.step == .CLEARING || v.step == .CHECKING { return BtrxDeskPodText.uiMountBusy }
        return BtrxDeskPodText.uiNeedLevel
    }

    private static func checkReason(_ v: BtrxImuCal.View) -> String {
        if v.waiting { return BtrxDeskPodText.uiBusy }
        if v.step == .STBD_COUNTDOWN { return BtrxDeskPodText.uiCountdown }
        if BtrxImuCal.flowSteps.contains(v.step) || v.step == .CLEARING || v.step == .CHECKING { return BtrxDeskPodText.uiFinishStep }
        return BtrxDeskPodText.uiNotNow
    }

    private static func clearReason(_ v: BtrxImuCal.View, session: Bool) -> String {
        if session || v.compass.state == .OPEN { return BtrxDeskPodText.uiEndCompassFirst }
        if v.waiting { return BtrxDeskPodText.uiBusy }
        if v.step == .STBD_COUNTDOWN || BtrxImuCal.flowSteps.contains(v.step) { return BtrxDeskPodText.uiFinishStep }
        return BtrxDeskPodText.uiNotNow
    }

    private static func compassStartReason(_ v: BtrxImuCal.View, session: Bool) -> String {
        if session { return BtrxDeskPodText.uiCompassOpen }
        if v.waiting { return BtrxDeskPodText.uiBusy }
        if v.step == .STBD_COUNTDOWN || BtrxImuCal.flowSteps.contains(v.step) || v.step == .CLEARING || v.step == .CHECKING {
            return BtrxDeskPodText.uiFinishStep
        }
        return BtrxDeskPodText.uiNotNow
    }

    private static func compassEndReason(_ v: BtrxImuCal.View) -> String {
        if v.compass.state == .OPEN && v.waiting { return BtrxDeskPodText.uiBusy }
        return BtrxDeskPodText.uiNoCompassOpen
    }
}

/// BBDRAW throttle. The first line for a source prints. An identical line stays quiet.
/// A changed line inside 1000 ms stays quiet; after 1000 ms it prints. Unset and
/// ``Int64.min`` both count as "never", so a wall-clock `now` cannot overflow the gap.
public struct BtrxDrawLogThrottle: Equatable, Sendable {
    public static let gapMs: Int64 = 1_000
    private var lastLine: [Int: String] = [:]
    private var lastMs: [Int: Int64] = [:]

    public init() {}

    public mutating func allow(source: Int, line: String, nowMs: Int64) -> Bool {
        if lastLine[source] == line { return false }
        if let at = lastMs[source], let age = BtrxTime.ageMs(now: nowMs, at: at), age >= 0, age < Self.gapMs {
            return false
        }
        lastLine[source] = line
        lastMs[source] = nowMs
        return true
    }
}
