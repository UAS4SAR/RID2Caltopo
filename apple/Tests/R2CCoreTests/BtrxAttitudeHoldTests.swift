import XCTest
@testable import R2CCore

/// Firmware 0x0113 clears ATT_OK after 1 s. The last good roll and pitch stay in use for 3 s.
final class BtrxAttitudeHoldTests: XCTestCase {
    func testHoldInsideThreeSecondsAndDistrustAfter() {
        let hold = BtrxAttitudeHold()
        let good = report(tMs: 10_000, attOk: true, roll: 100, pitch: -16, attAge: 1)
        let fresh = BtrxSteerSample.fromReport(good, targetId: 1, hold: hold, arrivalMs: 5_000)
        XCTAssertEqual(9_980, hold.attitudeMs)
        XCTAssertEqual(5_000, hold.arrivalMs)
        XCTAssertTrue(fresh.imuOk)
        XCTAssertTrue(fresh.gated)
        XCTAssertEqual(100, fresh.rollX2)
        XCTAssertEqual(-16, fresh.pitchX2)

        // Wire angles are zero and ATT_OK is clear. 2 s after the good sample: still trusted.
        let inside = report(tMs: 12_000, attOk: false, roll: 0, pitch: 0, attAge: 255)
        let held = BtrxSteerSample.fromReport(inside, targetId: 1, hold: hold, arrivalMs: 7_000)
        XCTAssertEqual(9_980, hold.attitudeMs)
        XCTAssertEqual(5_000, hold.arrivalMs)
        XCTAssertTrue(held.imuOk)
        XCTAssertTrue(held.gated)
        XCTAssertEqual(100, held.rollX2)
        XCTAssertEqual(-16, held.pitchX2)

        // 4 s after the good sample: same angles, untrusted. imuOk false is the engine's signal.
        let after = report(tMs: 14_000, attOk: false, roll: 0, pitch: 0, attAge: 255)
        let stale = BtrxSteerSample.fromReport(after, targetId: 1, hold: hold, arrivalMs: 9_000)
        XCTAssertEqual(9_980, hold.attitudeMs)
        XCTAssertEqual(5_000, hold.arrivalMs)
        XCTAssertFalse(stale.imuOk)
        XCTAssertFalse(stale.gated)
        XCTAssertEqual(100, stale.rollX2)
        XCTAssertEqual(-16, stale.pitchX2)
    }

    private func report(tMs: Int64, attOk: Bool, roll: Int, pitch: Int, attAge: Int) -> BtrxRc37Wire.SrcReport {
        BtrxRc37Wire.SrcReport(
            rseq: 1, tMs: tMs, flags: attOk ? BtrxRc37Wire.fAttOk : 0, rollX2: roll, pitchX2: pitch, yawX10: nil,
            attAge: attAge, muteCount: 0, unsent: 0, lost: 0,
            records: [BtrxRc37Wire.SrcRecord(srcId: 1, rssiPort: -60, rssiStbd: -62, age: 1)])
    }
}
