import XCTest
@testable import R2CCore

final class BtrxDeskPodIdentityTests: XCTestCase {
    let remembered = UUID()
    let other = UUID()

    func testScanResultCountsWhenItIsTheRememberedOrApprovedDeskPod() {
        XCTAssertTrue(BtrxDeskPodIdentity.scanResultIsDeskPod(id: remembered, name: "Meshtastic_1234", knownIds: [nil, remembered]))
        XCTAssertTrue(BtrxDeskPodIdentity.scanResultIsDeskPod(id: remembered, name: nil, knownIds: [remembered]))
    }

    func testScanResultCountsWhenTheNameStartsWithBtrxDesk() {
        XCTAssertTrue(BtrxDeskPodIdentity.scanResultIsDeskPod(id: other, name: "BTRXDesk_a1b2", knownIds: [remembered, nil]))
        XCTAssertTrue(BtrxDeskPodIdentity.nameIsDeskPod(" btrxdesk_ffff"))
    }

    func testAnyOtherMeshtasticRadioDoesNotCountFromTheScan() {
        XCTAssertFalse(BtrxDeskPodIdentity.scanResultIsDeskPod(id: other, name: "Meshtastic_9999", knownIds: [remembered, nil]))
        XCTAssertFalse(BtrxDeskPodIdentity.scanResultIsDeskPod(id: other, name: nil, knownIds: [nil]))
        XCTAssertFalse(BtrxDeskPodIdentity.nameIsDeskPod("My BTRXDesk_ radio"))
        XCTAssertFalse(BtrxDeskPodIdentity.nameIsDeskPod(""))
    }

    func testFrameConfirmsOnlyWhenReadyFromTheConnectedNodeWithRoleDeskPod() {
        let desk = BtrxProtocol.roleDeskPod
        XCTAssertEqual(desk, 3)
        XCTAssertTrue(BtrxDeskPodIdentity.confirmedByFrame(ready: true, fromConnectedNode: true, role: desk))
        XCTAssertFalse(BtrxDeskPodIdentity.confirmedByFrame(ready: false, fromConnectedNode: true, role: desk))
        XCTAssertFalse(BtrxDeskPodIdentity.confirmedByFrame(ready: true, fromConnectedNode: false, role: desk))
        XCTAssertFalse(BtrxDeskPodIdentity.confirmedByFrame(ready: true, fromConnectedNode: true, role: 1))
        XCTAssertFalse(BtrxDeskPodIdentity.confirmedByFrame(ready: true, fromConnectedNode: true, role: nil))
        XCTAssertFalse(BtrxDeskPodIdentity.confirmedByFrame(ready: true, fromConnectedNode: true, role: desk, faultedDronePod: true))
    }

    func testPhaseChangesDoNotCount() {
        var session = BtrxDeskPodDetection()
        XCTAssertFalse(session.foundThisSession)
        session.noteDetected()
        XCTAssertTrue(session.foundThisSession)
        session.forget()
        XCTAssertFalse(session.foundThisSession)
    }
}
