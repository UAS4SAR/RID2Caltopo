import XCTest
@testable import R2CCore

/// Build 488: false OTA recovery notice.
final class BtrxOta488Tests: XCTestCase {
    let bundled = 0x011A

    func testDeskPodHealthWhileReadyClearsTheNotice() {
        XCTAssertTrue(BtrxOtaRecovery.backInNormalMode(node: .desk, linkReady: true, deskHealthSeen: true, deskBuild: 0x0119, portBuild: nil, starboardBuild: nil, bundled: bundled))
        XCTAssertFalse(BtrxOtaRecovery.backInNormalMode(node: .desk, linkReady: false, deskHealthSeen: true, deskBuild: 0x0119, portBuild: nil, starboardBuild: nil, bundled: bundled))
        XCTAssertTrue(BtrxOtaRecovery.backInNormalMode(node: .desk, linkReady: true, deskHealthSeen: false, deskBuild: bundled, portBuild: nil, starboardBuild: nil, bundled: bundled))
    }

    func testDronePodClearsOnlyWhenItsBuildIsAtLeastTheBundledBuild() {
        XCTAssertFalse(BtrxOtaRecovery.backInNormalMode(node: .port, linkReady: true, deskHealthSeen: true, deskBuild: bundled, portBuild: 0x0119, starboardBuild: bundled, bundled: bundled))
        XCTAssertTrue(BtrxOtaRecovery.backInNormalMode(node: .port, linkReady: true, deskHealthSeen: true, deskBuild: nil, portBuild: bundled, starboardBuild: nil, bundled: bundled))
        XCTAssertTrue(BtrxOtaRecovery.backInNormalMode(node: .starboard, linkReady: false, deskHealthSeen: false, deskBuild: nil, portBuild: nil, starboardBuild: bundled, bundled: bundled))
        XCTAssertFalse(BtrxOtaRecovery.backInNormalMode(node: nil, linkReady: true, deskHealthSeen: true, deskBuild: bundled, portBuild: nil, starboardBuild: bundled, bundled: bundled))
    }
}
