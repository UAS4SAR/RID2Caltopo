import XCTest
@testable import R2CCore

/// Swift copy of Android's BtrxQueryDetailsTest.kt (build 0x011E targeted Query Details).
final class BtrxQueryDetailsTests: XCTestCase {
    typealias P = BtrxProtocol

    func testTargetedCfgIsSixBytesWithSrcIdLittleEndian() throws {
        XCTAssertEqual([0x02, 0x00, 0x00, 0x00, 0x34, 0x12], BtrxRc37Wire.encodeGattqTargeted(srcId: 0x1234))
        let f = try P.decodeFrame(BtrxRc37Wire.gattqTargetedFrame(seq: 7, podId: 0x01020304, srcId: 0xBEEF))
        XCTAssertEqual(P.GATTQ_CFG, f.type)
        XCTAssertEqual([0x02, 0x00, 0x00, 0x00, 0xEF, 0xBE], f.payload)
        XCTAssertEqual([0x01, 0xB5, 0x03, 0x01, 0x34, 0x12],
                       P.encodeGattqCfg(on: true, minRssi: -75, perMin: 3, flags: BtrxRc37Wire.gattqAllowTarget, protectId: 0x1234))
    }

    func testStatusesSixToEightAreKeptAndNineIsBad() throws {
        for st in 0...8 {
            let n = try P.parseNewSignal(P.fromHex("113412215544332211c00000" + "1004" + String(format: "%02x", st) + "000000"))
            XCTAssertEqual(0, n.badTags)
            XCTAssertEqual(st, n.entries[0].devInfoStatus?.status)
            XCTAssertTrue(n.entries[0].hasDevInfoTags)
        }
        let bad = try P.parseNewSignal(P.fromHex("113412215544332211c00000" + "1004" + "09000000"))
        XCTAssertEqual(1, bad.badTags)
        XCTAssertNil(bad.entries[0].devInfoStatus)
    }

    func testGates() {
        XCTAssertEqual(BtrxQueryDetails.notConnected, BtrxQueryDetails.gate(droneConnected: false, droneBuild: 0x011E, srcId: 0x1234, busy: false))
        XCTAssertEqual(BtrxQueryDetails.buildUnknown, BtrxQueryDetails.gate(droneConnected: true, droneBuild: nil, srcId: 0x1234, busy: false))
        XCTAssertEqual(BtrxQueryDetails.tooOld(0x011D), BtrxQueryDetails.gate(droneConnected: true, droneBuild: 0x011D, srcId: 0x1234, busy: false))
        XCTAssertTrue(BtrxQueryDetails.tooOld(0x011D).contains("0x011D"))
        XCTAssertEqual(BtrxQueryDetails.invalidSrc, BtrxQueryDetails.gate(droneConnected: true, droneBuild: 0x011E, srcId: 0, busy: false))
        XCTAssertEqual(BtrxQueryDetails.invalidSrc, BtrxQueryDetails.gate(droneConnected: true, droneBuild: 0x011E, srcId: 0xFFFF, busy: false))
        XCTAssertEqual(BtrxQueryDetails.already, BtrxQueryDetails.gate(droneConnected: true, droneBuild: 0x011F, srcId: 0x1234, busy: true))
        XCTAssertNil(BtrxQueryDetails.gate(droneConnected: true, droneBuild: 0x011E, srcId: 0x1234, busy: false))
    }

    func testResultTexts() {
        XCTAssertEqual("Details received: Acme X1, serial S9", BtrxQueryDetails.resultText(status: 0, details: "Acme X1, serial S9"))
        XCTAssertEqual("Partial details received.", BtrxQueryDetails.resultText(status: 1, details: nil))
        XCTAssertEqual("Acme X1, serial S9", BtrxQueryDetails.detailsText(manufacturer: "Acme", model: "X1", serial: "S9", firmware: nil, hardware: ""))
        XCTAssertNil(BtrxQueryDetails.detailsText(manufacturer: nil, model: "", serial: nil, firmware: nil, hardware: nil))
        let reasons = (2...8).map { BtrxQueryDetails.resultText(status: $0, details: nil) }
        XCTAssertEqual(7, Set(reasons).count)
        XCTAssertTrue(reasons.allSatisfy { !$0.contains("status") })
        XCTAssertTrue(BtrxQueryDetails.resultText(status: 6, details: nil).contains("not connectable"))
        XCTAssertTrue(BtrxQueryDetails.resultText(status: 7, details: nil).contains("denylist"))
        XCTAssertTrue(BtrxQueryDetails.resultText(status: 8, details: nil).contains("does not know"))
    }

    func testPendingMatchesAndTimesOut() {
        let p = BtrxQueryDetails.Pending()
        XCTAssertFalse(p.busy)
        p.start(0x1234, nowMs: 1_000)
        XCTAssertTrue(p.busy)
        XCTAssertFalse(p.matches(0x1235, hasStatus: true))
        XCTAssertFalse(p.matches(0x1234, hasStatus: false))
        XCTAssertTrue(p.matches(0x1234, hasStatus: true))
        XCTAssertNil(p.expire(nowMs: 1_000 + BtrxQueryDetails.timeoutMs - 1))
        XCTAssertEqual(BtrxQueryDetails.timedOut, p.expire(nowMs: 1_000 + BtrxQueryDetails.timeoutMs))
        XCTAssertFalse(p.busy)
        XCTAssertNil(p.expire(nowMs: 1_000_000))
    }
}
