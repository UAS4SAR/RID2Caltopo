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
        session.note(phase: .scanning)
        XCTAssertFalse(session.foundThisSession)
        session.note(phase: .ready)
        XCTAssertTrue(session.foundThisSession)
        XCTAssertTrue(BtrxReadinessStripGate.show(setUp: true, detected: session.foundThisSession))
        session.forget()
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: true, detected: session.foundThisSession))
    }
}
