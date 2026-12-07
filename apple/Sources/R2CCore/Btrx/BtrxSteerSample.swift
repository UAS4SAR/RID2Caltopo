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

    public init(seq: Int, windowEndMs: Int64, srcId: Int, rssiPort: Int, rssiStbd: Int, peakRssi: Int,
                hitsPort: Int, hitsStbd: Int, rollX2: Int, pitchX2: Int, target: Bool, gated: Bool,
                imuOk: Bool, imuCal: Bool, muted: Bool, portBoardSilent: Bool, devClass: Int = 0, companyId: Int = 0) {
        self.seq = seq; self.windowEndMs = windowEndMs; self.srcId = srcId
        self.rssiPort = rssiPort; self.rssiStbd = rssiStbd; self.peakRssi = peakRssi
        self.hitsPort = hitsPort; self.hitsStbd = hitsStbd; self.rollX2 = rollX2; self.pitchX2 = pitchX2
        self.target = target; self.gated = gated; self.imuOk = imuOk; self.imuCal = imuCal
        self.muted = muted; self.portBoardSilent = portBoardSilent; self.devClass = devClass; self.companyId = companyId
    }

    public var portHeard: Bool { rssiPort != BtrxProtocol.RSSI_NOT_HEARD }
    public var stbdHeard: Bool { rssiStbd != BtrxProtocol.RSSI_NOT_HEARD }

    /// No candidate this report: fade, keep the last hint.
    public static func none(seq: Int, readingMs: Int64, muted: Bool, imuOk: Bool, imuCal: Bool,
                            rollX2: Int, pitchX2: Int, portSilent: Bool) -> BtrxSteerSample {
        BtrxSteerSample(seq: seq, windowEndMs: readingMs, srcId: 0,
                        rssiPort: BtrxProtocol.RSSI_NOT_HEARD, rssiStbd: BtrxProtocol.RSSI_NOT_HEARD,
                        peakRssi: BtrxProtocol.RSSI_NOT_HEARD, hitsPort: 0, hitsStbd: 0,
                        rollX2: rollX2, pitchX2: pitchX2, target: false, gated: false,
                        imuOk: imuOk, imuCal: imuCal, muted: muted, portBoardSilent: portSilent)
    }

    /// The sample for `targetId` in this report. `targetId` 0, or an id that is not in the
    /// report, is "no target". Attitude freshness uses that record's reading time.
    public static func fromReport(_ report: BtrxRc37Wire.SrcReport, targetId: Int) -> BtrxSteerSample {
        let rec = report.records.first { targetId != 0 && $0.srcId == targetId }
        let reading = rec?.readingMs(report.tMs) ?? report.tMs
        let fresh = report.attOk && report.attAge != 255 && abs(report.attitudeMs - reading) <= 1000
        let roll = report.attOk ? report.rollX2 : 0
        let pitch = report.attOk ? report.pitchX2 : 0
        if rec == nil {
            return none(seq: report.rseq, readingMs: reading, muted: report.muteCount > 0, imuOk: fresh,
                        imuCal: report.imuCal, rollX2: report.rollX2, pitchX2: report.pitchX2, portSilent: report.portSilent)
        }
        return target(seq: report.rseq, readingMs: reading, srcId: rec!.srcId, rssiPort: rec!.rssiPort, rssiStbd: rec!.rssiStbd,
                      rollX2: roll, pitchX2: pitch, imuOk: fresh, imuCal: report.imuCal,
                      muted: report.muteCount > 0, portSilent: report.portSilent)
    }

    public static func target(seq: Int, readingMs: Int64, srcId: Int, rssiPort: Int?, rssiStbd: Int?,
                              rollX2: Int, pitchX2: Int, imuOk: Bool, imuCal: Bool, muted: Bool, portSilent: Bool,
                              devClass: Int = 0, companyId: Int = 0) -> BtrxSteerSample {
        let port = rssiPort ?? BtrxProtocol.RSSI_NOT_HEARD
        let stbd = rssiStbd ?? BtrxProtocol.RSSI_NOT_HEARD
        let peak = [rssiPort, rssiStbd].compactMap { $0 }.max() ?? BtrxProtocol.RSSI_NOT_HEARD
        let roll = imuOk ? Double(rollX2) / 2.0 : 0
        let pitch = imuOk ? Double(pitchX2) / 2.0 : 0
        let gated = imuOk && (abs(roll) > 45 || abs(pitch) > 55)
        return BtrxSteerSample(seq: seq, windowEndMs: readingMs, srcId: srcId, rssiPort: port, rssiStbd: stbd, peakRssi: peak,
                               hitsPort: rssiPort != nil ? 1 : 0, hitsStbd: rssiStbd != nil ? 1 : 0,
                               rollX2: imuOk ? rollX2 : 0, pitchX2: imuOk ? pitchX2 : 0,
                               target: true, gated: gated, imuOk: imuOk, imuCal: imuCal, muted: muted,
                               portBoardSilent: portSilent, devClass: devClass, companyId: companyId)
    }
}
