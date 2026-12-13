import Foundation

/// One steering sample. The pod no longer picks a target; ``BtrxSrcTarget`` does, and this is
/// what section 41's hint rules read. Time is the target record's reading time on pod A's clock.
public struct BtrxSteerSample: Equatable, Sendable {
    public let seq: Int
    public let windowEndMs: Int64
    public let srcId: Int
    public let rssiPort: Int
    public let rssiStbd: Int
    public let peakRssi: Int
    public let hitsPort: Int
    public let hitsStbd: Int
    public let rollX2: Int
    public let pitchX2: Int
    public let target: Bool
    public let gated: Bool
    public let imuOk: Bool
    public let imuCal: Bool
    public let muted: Bool
    public let portBoardSilent: Bool
    public let devClass: Int
    public let companyId: Int
    /// Age of the chosen target's SRC_REPORT record, ms. Nil when that record is absent.
    public let recAgeMs: Int64?
    /// Chosen-target record time minus the attitude sample time, ms. Nil when either is absent.
    public let attGapMs: Int64?
    /// SRC_REPORT pod clock (`tMs`). Restart detection uses this, not `windowEndMs`.
    public let podTMs: Int64

    public init(seq: Int, windowEndMs: Int64, srcId: Int, rssiPort: Int, rssiStbd: Int, peakRssi: Int,
                hitsPort: Int, hitsStbd: Int, rollX2: Int, pitchX2: Int, target: Bool, gated: Bool,
                imuOk: Bool, imuCal: Bool, muted: Bool, portBoardSilent: Bool, devClass: Int = 0, companyId: Int = 0,
                recAgeMs: Int64? = nil, attGapMs: Int64? = nil, podTMs: Int64? = nil) {
        self.seq = seq; self.windowEndMs = windowEndMs; self.srcId = srcId
        self.rssiPort = rssiPort; self.rssiStbd = rssiStbd; self.peakRssi = peakRssi
        self.hitsPort = hitsPort; self.hitsStbd = hitsStbd; self.rollX2 = rollX2; self.pitchX2 = pitchX2
        self.target = target; self.gated = gated; self.imuOk = imuOk; self.imuCal = imuCal
        self.muted = muted; self.portBoardSilent = portBoardSilent; self.devClass = devClass; self.companyId = companyId
        self.recAgeMs = recAgeMs; self.attGapMs = attGapMs
        self.podTMs = podTMs ?? windowEndMs
    }

    public var portHeard: Bool { rssiPort != BtrxProtocol.RSSI_NOT_HEARD }
    public var stbdHeard: Bool { rssiStbd != BtrxProtocol.RSSI_NOT_HEARD }

    /// No candidate this report: fade, keep the last hint.
    public static func none(seq: Int, readingMs: Int64, muted: Bool, imuOk: Bool, imuCal: Bool,
                            rollX2: Int, pitchX2: Int, portSilent: Bool, podTMs: Int64? = nil) -> BtrxSteerSample {
        BtrxSteerSample(seq: seq, windowEndMs: readingMs, srcId: 0,
                        rssiPort: BtrxProtocol.RSSI_NOT_HEARD, rssiStbd: BtrxProtocol.RSSI_NOT_HEARD,
                        peakRssi: BtrxProtocol.RSSI_NOT_HEARD, hitsPort: 0, hitsStbd: 0,
                        rollX2: rollX2, pitchX2: pitchX2, target: false, gated: false,
                        imuOk: imuOk, imuCal: imuCal, muted: muted, portBoardSilent: portSilent,
                        podTMs: podTMs ?? readingMs)
    }

    /// The sample for `targetId` in this report. `targetId` 0, or an id that is not in the
    /// report, is "no target". Attitude freshness uses that record's reading time.
    /// `hold` remembers the last ATT_OK sample across reports. Omit it for a one-off sample.
    public static func fromReport(_ report: BtrxRc37Wire.SrcReport, targetId: Int,
                                  hold: BtrxAttitudeHold? = nil, arrivalMs: Int64? = nil) -> BtrxSteerSample {
        let book = hold ?? BtrxAttitudeHold()
        let rec = report.records.first { targetId != 0 && $0.srcId == targetId }
        let priorAttitude = hold?.attitudeMs
        let reading = rec?.readingMs(report.tMs) ?? report.tMs
        let fix = book.apply(report: report, arrivalMs: arrivalMs ?? report.tMs, readingMs: reading)
        let ages = recordAges(report, rec, priorAttitude)
        if rec == nil {
            return none(seq: report.rseq, readingMs: reading, muted: report.muteCount > 0, imuOk: fix.trusted,
                        imuCal: report.imuCal, rollX2: fix.rollX2, pitchX2: fix.pitchX2, portSilent: report.portSilent,
                        podTMs: report.tMs)
        }
        return target(seq: report.rseq, readingMs: reading, srcId: rec!.srcId, rssiPort: rec!.rssiPort, rssiStbd: rec!.rssiStbd,
                      rollX2: fix.rollX2, pitchX2: fix.pitchX2, imuOk: fix.trusted, imuCal: report.imuCal,
                      muted: report.muteCount > 0, portSilent: report.portSilent,
                      recAgeMs: ages.rec, attGapMs: ages.gap, podTMs: report.tMs)
    }

    /// The app-picked target. `imuOk` means the attitude is trusted: ATT_OK and within 1 s of
    /// the reading, or a held sample still inside 3 s. Gated when that trusted attitude's
    /// |roll| is past 45° or |pitch| past 55°. Roll and pitch stay on the sample when `imuOk`
    /// is false. That is the untrusted-roll signal: ``BtrxSteering/deltaDb(_:rollCorrection:)``
    /// skips the correction, and the sample is not gated.
    public static func target(seq: Int, readingMs: Int64, srcId: Int, rssiPort: Int?, rssiStbd: Int?,
                              rollX2: Int, pitchX2: Int, imuOk: Bool, imuCal: Bool, muted: Bool, portSilent: Bool,
                              devClass: Int = 0, companyId: Int = 0,
                              recAgeMs: Int64? = nil, attGapMs: Int64? = nil, podTMs: Int64? = nil) -> BtrxSteerSample {
        let port = rssiPort ?? BtrxProtocol.RSSI_NOT_HEARD
        let stbd = rssiStbd ?? BtrxProtocol.RSSI_NOT_HEARD
        let peak = [rssiPort, rssiStbd].compactMap { $0 }.max() ?? BtrxProtocol.RSSI_NOT_HEARD
        let roll = Double(rollX2) / 2.0
        let pitch = Double(pitchX2) / 2.0
        let gated = imuOk && (abs(roll) > 45 || abs(pitch) > 55)
        return BtrxSteerSample(seq: seq, windowEndMs: readingMs, srcId: srcId, rssiPort: port, rssiStbd: stbd, peakRssi: peak,
                               hitsPort: rssiPort != nil ? 1 : 0, hitsStbd: rssiStbd != nil ? 1 : 0,
                               rollX2: rollX2, pitchX2: pitchX2,
                               target: true, gated: gated, imuOk: imuOk, imuCal: imuCal, muted: muted,
                               portBoardSilent: portSilent, devClass: devClass, companyId: companyId,
                               recAgeMs: recAgeMs, attGapMs: attGapMs, podTMs: podTMs ?? readingMs)
    }

    /// Record age, and record time minus attitude time. Either is nil when that time is absent.
    private static func recordAges(_ report: BtrxRc37Wire.SrcReport, _ rec: BtrxRc37Wire.SrcRecord?,
                                   _ priorAttitudeMs: Int64?) -> (rec: Int64?, gap: Int64?) {
        guard let rec, rec.age != BtrxRc37Wire.ageNone else { return (nil, nil) }
        let reading = rec.readingMs(report.tMs)
        let attitude = (report.attOk && report.attAge != BtrxRc37Wire.ageNone) ? report.attitudeMs : priorAttitudeMs
        return (Int64(rec.ageMs), attitude.map { reading - $0 })
    }
}
