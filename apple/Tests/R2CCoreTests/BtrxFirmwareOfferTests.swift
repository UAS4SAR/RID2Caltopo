import XCTest
@testable import R2CCore

final class BtrxFirmwareOfferTests: XCTestCase {
    func testOlderDeskPodOffersTheBundledBuild() {
        XCTAssertEqual(
            BtrxFirmwareOffer.notice(ready: true, detected: true, deskBuild: 0x0115, bundledBuild: 0x0119),
            "Desk Pod firmware 0x0115 → 0x0119 update available")
    }

    func testEqualOrNewerOrUnknownOffersNothing() {
        XCTAssertNil(BtrxFirmwareOffer.notice(ready: true, detected: true, deskBuild: 0x0119, bundledBuild: 0x0119))
        XCTAssertNil(BtrxFirmwareOffer.notice(ready: true, detected: true, deskBuild: 0x0120, bundledBuild: 0x0119))
        XCTAssertNil(BtrxFirmwareOffer.notice(ready: true, detected: true, deskBuild: nil, bundledBuild: 0x0119))
        XCTAssertNil(BtrxFirmwareOffer.notice(ready: true, detected: true, deskBuild: 0x0115, bundledBuild: nil))
        XCTAssertNil(BtrxFirmwareOffer.notice(ready: false, detected: true, deskBuild: 0x0115, bundledBuild: 0x0119))
        XCTAssertNil(BtrxFirmwareOffer.notice(ready: true, detected: false, deskBuild: 0x0115, bundledBuild: 0x0119))
    }

    func testManifestBuildParsesHexAndRejectsGarbage() {
        XCTAssertEqual(BtrxFirmwareOffer.bundledBuild(manifestJSON: #"{"fwBuild": "0x0119", "tag": "fw-v0.1.5"}"#), 0x0119)
        XCTAssertEqual(BtrxFirmwareOffer.parseBuild("0x0115"), 0x0115)
        XCTAssertEqual(BtrxFirmwareOffer.parseBuild("0115"), 0x0115)
        XCTAssertNil(BtrxFirmwareOffer.parseBuild(nil))
        XCTAssertNil(BtrxFirmwareOffer.parseBuild(""))
        XCTAssertNil(BtrxFirmwareOffer.parseBuild("nope"))
        XCTAssertNil(BtrxFirmwareOffer.parseBuild("0x"))
        XCTAssertNil(BtrxFirmwareOffer.bundledBuild(manifestJSON: "{}"))
        XCTAssertNil(BtrxFirmwareOffer.bundledBuild(manifestJSON: nil))
        XCTAssertEqual(BtrxFirmwareOffer.logLine(desk: 0x0115, bundled: 0x0119, offer: true), "BBOTA desk=0x0115 bundled=0x0119 offer=1")
        XCTAssertEqual(BtrxFirmwareOffer.logLine(desk: 0x0119, bundled: 0x0119, offer: false), "BBOTA desk=0x0119 bundled=0x0119 offer=0")
    }
}
