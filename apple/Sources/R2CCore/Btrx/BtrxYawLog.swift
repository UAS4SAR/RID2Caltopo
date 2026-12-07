import Foundation

/// Machine-readable gyro-yaw and SEI yaw lines for the session / BTRX log
/// (firmware 0x010C STEER format 2, PROTOCOL.md "Gyro yaw" and "Drift test").
/// Nothing here is sent to CalTopo. Same text as Android `BtrxYawLog`.
public enum BtrxYawLog {
    /// Minimum gap between `Btrx sei_yaw` lines (10 Hz is enough for interpolation).
    public static let seiLogIntervalMs: Int64 = 100

    public struct SeiSample: Sendable, Equatable {
        public let tMs: Int64, yawTrueDeg: Double, stream: String
        public init(tMs: Int64, yawTrueDeg: Double, stream: String = "") {
            self.tMs = tMs; self.yawTrueDeg = yawTrueDeg; self.stream = stream
        }
    }

    private final class State: @unchecked Sendable {
        let lock = NSLock()
        var sink: (@Sendable (String) -> Void)?
        var latestSei: SeiSample?
        var lastSeiLogMs: Int64?
    }
    private static let state = State()

    public static var sink: (@Sendable (String) -> Void)? {
        get { state.lock.lock(); defer { state.lock.unlock() }; return state.sink }
        set { state.lock.lock(); defer { state.lock.unlock() }; state.sink = newValue }
    }

    public static var latestSei: SeiSample? {
        state.lock.lock(); defer { state.lock.unlock() }
        return state.latestSei
    }

    public static func resetForTest() {
        state.lock.lock(); defer { state.lock.unlock() }
        state.latestSei = nil
        state.lastSeiLogMs = nil
    }

    /// Same `Btrx gyro_yaw` prefix as the old STEER format-2 line so existing log tools keep matching.
    /// SRC_REPORT has no yaw_fixed, turns, or bias; those words are omitted. sample_ms is the attitude time.
    public static func srcLine(arrivalMs: Int64, _ st: BtrxRc37Wire.SrcReport, backlog: Bool = false) -> String? {
        guard let yaw = st.yawX10, st.yawOk else { return nil }
        let yflags = ((st.yawEpoch & 3) << 5) | (st.yawOk ? 0x01 : 0) | (st.yawSettled ? 0x02 : 0)
        var line = String(format: "Btrx gyro_yaw arrival_ms=%lld window_end_ms=%lld sample_ms=%lld yaw_x10=%d yflags=0x%02x epoch=%d backlog=%d",
                          arrivalMs, st.tMs, st.attitudeMs, yaw, yflags, st.yawEpoch, backlog ? 1 : 0)
        if let sei = latestSei {
            line += String(format: " sei_t_ms=%lld sei_yaw_true_deg=%.3f", sei.tMs, sei.yawTrueDeg)
            if !sei.stream.isEmpty { line += " sei_stream=\(sei.stream)" }
        }
        return line
    }

    public static func seiLine(_ sample: SeiSample) -> String {
        var line = String(format: "Btrx sei_yaw t_ms=%lld yaw_true_deg=%.3f", sample.tMs, sample.yawTrueDeg)
        if !sample.stream.isEmpty { line += " stream=\(sample.stream)" }
        return line
    }

    public static func noteSei(tMs: Int64, yawTrueDeg: Double, stream: String = "") {
        guard yawTrueDeg.isFinite else { return }
        let sample = SeiSample(tMs: tMs, yawTrueDeg: yawTrueDeg, stream: stream)
        let emit: String? = {
            state.lock.lock(); defer { state.lock.unlock() }
            state.latestSei = sample
            let age = BtrxTime.ageMs(now: tMs, at: state.lastSeiLogMs)
            if age == nil || age! >= seiLogIntervalMs || tMs < (state.lastSeiLogMs ?? 0) {
                state.lastSeiLogMs = tMs
                return seiLine(sample)
            }
            return nil
        }()
        if let emit { sink?(emit) }
    }

    public static func logSrc(arrivalMs: Int64, _ st: BtrxRc37Wire.SrcReport, backlog: Bool = false) {
        if let line = srcLine(arrivalMs: arrivalMs, st, backlog: backlog) { sink?(line) }
    }
}
