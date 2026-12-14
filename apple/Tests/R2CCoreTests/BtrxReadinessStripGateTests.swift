import XCTest
@testable import R2CCore

final class BtrxReadinessStripGateTests: XCTestCase {
    func testStripStaysHiddenUntilADeskPodIsSetUpAndDetected() {
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: false, detected: true))
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: true, detected: false))
        var session = BtrxDeskPodDetection()
        XCTAssertFalse(session.foundThisSession)
        session.noteDetected()
        XCTAssertTrue(BtrxReadinessStripGate.show(setUp: true, detected: session.foundThisSession))
        session.forget()
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: true, detected: session.foundThisSession))

        // Build 483: a phase change alone does not count.
        XCTAssertFalse(session.foundThisSession)
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: true, detected: session.foundThisSession))
        session.forget()
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: true, detected: session.foundThisSession))
    }
}
