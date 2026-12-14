import XCTest
@testable import R2CCore

final class BtrxReadinessStripGateTests: XCTestCase {
    func testStripStaysHiddenUntilADeskPodIsSetUpAndDetected() {
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: false, detected: true, accepted: true))
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: true, detected: false, accepted: true))
        var session = BtrxDeskPodDetection()
        XCTAssertFalse(session.foundThisSession)
        session.noteDetected()
        XCTAssertTrue(BtrxReadinessStripGate.show(setUp: true, detected: session.foundThisSession, accepted: true))
        session.forget()
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: true, detected: session.foundThisSession, accepted: true))

        // Build 483: a phase change alone does not count.
        XCTAssertFalse(session.foundThisSession)
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: true, detected: session.foundThisSession, accepted: true))
        session.forget()
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: true, detected: session.foundThisSession, accepted: true))
    }
}
