import XCTest
@testable import R2CCore

/// Build 474: imu_ok follows Drone Pod HEALTH, not a stale attitude sample.
final class BtrxRc474Tests: XCTestCase {
    private func ready() -> BtrxReadiness.Input {
        var i = BtrxReadiness.Input()
        i.nowMs = 10_000
        i.deskReady = true
        i.paired = true
        i.pairedAgeMs = 60_000
        i.droneBuild = 0x0111
        i.deskBuild = 0x010F
        i.steerAgeS = 1
        i.steerImuOk = false
        i.steerImuCal = true
        i.mountCalibrated = true
        i.yawAgeS = 1
        i.hasDesignator = true
        i.liveStreams = 1
        i.activeScanRequested = true
        i.healthScanMode = .ACTIVE
        i.scanAckedActive = true
        i.deskLoraRssi = -80
        i.deskLoraSnr = 8
        i.bLinkAgeS = 1
        i.droneHealthAgeS = 30
        i.healthImuOk = true
        i.healthImuMissing = false
        return i
    }

    private func report(ageUnits: Int, attAge: Int, attOk: Bool) -> BtrxRc37Wire.SrcReport {
        BtrxRc37Wire.SrcReport(
            rseq: 1, tMs: 50_000, flags: attOk ? BtrxRc37Wire.fAttOk : 0, rollX2: 0, pitchX2: 0, yawX10: nil,
            attAge: attAge, muteCount: 0, unsent: 0, lost: 0,
            records: [BtrxRc37Wire.SrcRecord(srcId: 7, rssiPort: -40, rssiStbd: -42, age: ageUnits)])
    }

    private func imu(_ input: BtrxReadiness.Input) -> String {
        BtrxReadiness.evaluate(input).checks.first { $0.id == "imu_ok" }!.result
    }

    private func imuLine(_ report: BtrxReadiness.Report) -> String {
        let lines = report.logTransitions
        let at = lines.firstIndex { $0.hasPrefix("BBREADY check=imu_ok ") }
        XCTAssertNotNil(at)
        XCTAssertTrue(lines[at! + 1].hasPrefix("BBREADY imu_ok="))
        return lines[at! + 1]
    }

    func testStaleAttitudeStillPassesWhenHealthSaysTheImuIsOk() {
        for ageUnits in [75, 100, 125] {
            let sample = BtrxSteerSample.fromReport(report(ageUnits: ageUnits, attAge: 0, attOk: true), targetId: 7)
            XCTAssertFalse(sample.imuOk)
            XCTAssertEqual(Int64(ageUnits * 20), sample.recAgeMs)
            XCTAssertEqual(Int64(-ageUnits * 20), sample.attGapMs)
            var input = ready()
            input.steerImuOk = sample.imuOk
            input.recAgeMs = sample.recAgeMs
            input.attGapMs = sample.attGapMs
            XCTAssertEqual("pass", imu(input))
        }
        let none = BtrxSteerSample.fromReport(report(ageUnits: 100, attAge: 0, attOk: true), targetId: 0)
        XCTAssertNil(none.recAgeMs)
        XCTAssertNil(none.attGapMs)
        let noAttitude = BtrxSteerSample.fromReport(report(ageUnits: 100, attAge: 255, attOk: false), targetId: 7)
        XCTAssertEqual(Int64(2_000), noAttitude.recAgeMs)
        XCTAssertNil(noAttitude.attGapMs)
    }

    func testHealthImuNotOkOrMissingFailsAndStaleHealthIsUnknown() {
        var bad = ready()
        bad.healthImuOk = false
        XCTAssertEqual("fail", imu(bad))
        var missing = ready()
        missing.healthImuMissing = true
        XCTAssertEqual("fail", imu(missing))
        var stale = ready()
        stale.droneHealthAgeS = 151
        stale.healthImuOk = false
        XCTAssertEqual("unknown", imu(stale))
        var fresh = ready()
        fresh.droneHealthAgeS = 150
        XCTAssertEqual("pass", imu(fresh))
        var grace = ready()
        grace.pairedAgeMs = 1_000
        grace.steerAgeS = nil
        grace.healthImuOk = false
        XCTAssertEqual("unknown", imu(grace))
    }

    func testImuTextDoesNotMentionTheCableAndACableFaultLeavesImuPassing() {
        XCTAssertFalse(BtrxReadiness.imuOkText.contains("cable"))
        XCTAssertTrue(BtrxReadiness.cableText.contains("cable"))
        var cableOnly = ready()
        cableOnly.podBMissing = true
        let cableReport = BtrxReadiness.evaluate(cableOnly)
        XCTAssertEqual("pass", cableReport.checks.first { $0.id == "imu_ok" }?.result)
        XCTAssertEqual(["cable"], cableReport.fails.map(\.id))

        var bothInput = ready()
        bothInput.healthImuOk = false
        bothInput.podBMissing = true
        let both = BtrxReadiness.evaluate(bothInput)
        XCTAssertEqual(["imu_ok", "cable"], both.fails.map(\.id))
        XCTAssertFalse(both.fails.first { $0.id == "imu_ok" }!.text.contains("cable"))
        XCTAssertTrue(both.fails.first { $0.id == "cable" }!.text.contains("cable"))
        XCTAssertEqual("BTRX: \(BtrxReadiness.imuOkShort)", both.badge)
        let strip = BtrxFailStrip.display(
            state: .init(),
            fails: both.fails.map { ($0.id, $0.text) },
            nowMs: 0)
        XCTAssertEqual(["imu_ok", "cable"], strip.ids)
    }

    func testImuOkLogIsChangeOnlyAndHasNoCoordinate() {
        var input = ready()
        input.recAgeMs = 2_000
        input.attGapMs = -2_000
        let first = BtrxReadiness.evaluate(input)
        let line = imuLine(first)
        XCTAssertEqual(
            "BBREADY imu_ok=pass health_imu_ok=1 imu_missing=0 health_age_s=30 rec_age_ms=2000 att_gap_ms=-2000",
            line)
        XCTAssertFalse(line.contains("."))
        XCTAssertFalse(line.contains(","))
        XCTAssertNil(line.range(of: #"-?\d+\.\d+"#, options: .regularExpression))
        let again = BtrxReadiness.evaluate(input, previous: first)
        XCTAssertFalse(again.logTransitions.contains { $0.hasPrefix("BBREADY imu_ok=") })
        input.recAgeMs = 2_200
        input.attGapMs = -2_200
        let aged = BtrxReadiness.evaluate(input, previous: first)
        XCTAssertFalse(aged.logTransitions.contains { $0.hasPrefix("BBREADY imu_ok=") })
        input.recAgeMs = 2_000
        input.attGapMs = -2_000
        input.healthImuOk = false
        let failed = BtrxReadiness.evaluate(input, previous: first)
        XCTAssertEqual(
            "BBREADY imu_ok=fail health_imu_ok=0 imu_missing=0 health_age_s=30 rec_age_ms=2000 att_gap_ms=-2000",
            imuLine(failed))
        let held = BtrxReadiness.evaluate(input, previous: failed)
        XCTAssertFalse(held.logTransitions.contains { $0.hasPrefix("BBREADY imu_ok=") })
    }
}
