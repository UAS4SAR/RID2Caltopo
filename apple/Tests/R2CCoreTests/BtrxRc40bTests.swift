import XCTest
@testable import R2CCore

/// RC-40 build 484: no readiness strip before pairing is accepted, and the Drone Pod firmware notice.
final class BtrxRc40bTests: XCTestCase {
    typealias P = BtrxProtocol
    typealias Model = BtrxDeskPodModel

    func test_gate_hidden_before_pairing_accepted() {
        let accepted = BtrxReadinessStripGate.accepted(choiceApproved: false, linkReady: false)
        XCTAssertFalse(accepted)
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: true, detected: true, accepted: accepted))
    }

    func test_gate_shown_after_yes() {
        let accepted = BtrxReadinessStripGate.accepted(choiceApproved: true, linkReady: false)
        XCTAssertTrue(BtrxReadinessStripGate.show(setUp: true, detected: true, accepted: accepted))
        XCTAssertTrue(BtrxReadinessStripGate.choiceApproved(choice: .approved("pod-a"), linkKind: .bluetooth))
    }

    func test_gate_shown_when_link_ready() {
        let accepted = BtrxReadinessStripGate.accepted(choiceApproved: false, linkReady: true)
        XCTAssertTrue(BtrxReadinessStripGate.show(setUp: true, detected: true, accepted: accepted))
        XCTAssertTrue(BtrxReadinessStripGate.linkReady(phase: .ready))
        XCTAssertTrue(BtrxReadinessStripGate.linkReady(phase: .pausedForUSB))
        XCTAssertFalse(BtrxReadinessStripGate.linkReady(phase: .scanning))
        XCTAssertTrue(BtrxReadinessStripGate.choiceApproved(choice: .notAsked, linkKind: .usb))
    }

    func test_gate_hidden_when_not_detected() {
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: true, detected: false, accepted: true))
        XCTAssertFalse(BtrxReadinessStripGate.show(setUp: false, detected: false, accepted: true))
    }

    func test_desk_link_text_after_drop_says_reconnecting() {
        var input = BtrxReadiness.Input()
        input.deskReady = false
        input.deskLinkLost = true
        let fail = BtrxReadiness.evaluate(input).fails.first { $0.id == "desk_link" }
        XCTAssertEqual(fail?.short, BtrxReadiness.deskLinkShort)
        XCTAssertEqual(fail?.text, "Desk Pod link lost. Reconnecting...")
        XCTAssertEqual(fail?.text, BtrxReadiness.deskLinkLostText)
        XCTAssertFalse(BtrxReadiness.deskLinkLostText.contains("\u{2026}"))

        let model = Model(log: BtrxTestLogger(), clock: { 5_000 })
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .ready))
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .retryWait))
        let dropped = model.snapshot().readiness.fails.first { $0.id == "desk_link" }
        XCTAssertEqual(dropped?.short, "Desk Pod not connected")
        XCTAssertEqual(dropped?.text, "Desk Pod link lost. Reconnecting...")
    }

    func test_desk_link_text_never_connected_unchanged() {
        var input = BtrxReadiness.Input()
        input.deskReady = false
        let fail = BtrxReadiness.evaluate(input).fails.first { $0.id == "desk_link" }
        XCTAssertEqual(fail?.short, BtrxReadiness.deskLinkShort)
        XCTAssertEqual(fail?.text, "Desk Pod not connected. Turn the Desk Pod on and wait until the link is ready.")
        XCTAssertEqual(fail?.text, BtrxReadiness.deskLinkText)

        let model = Model(log: BtrxTestLogger(), clock: { 5_000 })
        model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .scanning))
        let never = model.snapshot().readiness.fails.first { $0.id == "desk_link" }
        XCTAssertEqual(never?.text, BtrxReadiness.deskLinkText)
    }

    func test_drone_offer_when_older_than_bundled() {
        let text = BtrxFirmwareOffer.droneNotice(ready: true, paired: true, droneBuild: 0x0115, bundledBuild: 0x0119)
        XCTAssertEqual(text, "Drone Pod firmware 0x0115 – update to 0x0119 available")
        XCTAssertEqual(
            BtrxFirmwareOffer.logLine(drone: 0x0115, desk: 0x0115, bundled: 0x0119, offer: true, droneOffer: true),
            "BBOTA drone=0x0115 desk=0x0115 bundled=0x0119 offer=1 drone_offer=1")
        XCTAssertEqual(
            BtrxFirmwareOffer.logLine(drone: nil, desk: nil, bundled: nil, offer: false, droneOffer: false),
            "BBOTA drone=none desk=none bundled=none offer=0 drone_offer=0")
    }

    func test_drone_offer_none_when_equal_or_newer_or_unknown_or_unpaired() {
        XCTAssertNil(BtrxFirmwareOffer.droneNotice(ready: true, paired: true, droneBuild: 0x0119, bundledBuild: 0x0119))
        XCTAssertNil(BtrxFirmwareOffer.droneNotice(ready: true, paired: true, droneBuild: 0x0120, bundledBuild: 0x0119))
        XCTAssertNil(BtrxFirmwareOffer.droneNotice(ready: true, paired: true, droneBuild: nil, bundledBuild: 0x0119))
        XCTAssertNil(BtrxFirmwareOffer.droneNotice(ready: true, paired: true, droneBuild: 0x0115, bundledBuild: nil))
        XCTAssertNil(BtrxFirmwareOffer.droneNotice(ready: false, paired: true, droneBuild: 0x0115, bundledBuild: 0x0119))
        XCTAssertNil(BtrxFirmwareOffer.droneNotice(ready: true, paired: false, droneBuild: 0x0115, bundledBuild: 0x0119))
    }

    func test_drone_build_number_kept_from_backlog_health() throws {
        let rig = Rig()
        rig.model.restorePairedPod(Model.PairedPod(node: rig.pod, podId: rig.podId, devA: 1, devB: 2))
        rig.health(build: 0x0115, backlog: true)
        XCTAssertNil(rig.model.snapshot().pairedPod)
        XCTAssertNil(rig.model.snapshot().gateDroneBuild)
        rig.live(P.NEW_SIGNAL)
        rig.podKeys()
        let s = rig.model.snapshot()
        XCTAssertEqual(s.pairedPod?.node, rig.pod)
        XCTAssertEqual(s.podBuild, .OK(build: 0x0115))
        XCTAssertNotEqual(s.podBuild, .OK(build: nil))
        XCTAssertEqual(s.gateDroneBuild, 0x0115)
        XCTAssertTrue(rig.log.debugs.contains { $0.contains("build=0x0115") })
    }

    func test_too_old_below_0x0111_unchanged() {
        XCTAssertEqual(BtrxPodBuild.BUILD_SRC_REPORT, 0x0111)
        var build = BtrxPodBuild()
        build.onHealth(build: 0x0110, nowMs: 1_000)
        XCTAssertEqual(build.status(nowMs: 1_000), .OLD(build: 0x0110))
        XCTAssertTrue(build.tooOld(nowMs: 1_000))
        build.onHealth(build: 0x0111, nowMs: 2_000)
        XCTAssertEqual(build.status(nowMs: 2_000), .OK(build: 0x0111))
        XCTAssertFalse(build.tooOld(nowMs: 2_000))

        let rig = Rig()
        rig.model.restorePairedPod(Model.PairedPod(node: rig.pod, podId: rig.podId, devA: 1, devB: 2))
        rig.health(build: 0x010F, backlog: true)
        rig.live(P.STEER)
        rig.podKeys()
        let s = rig.model.snapshot()
        XCTAssertEqual(s.podBuild, .OLD(build: 0x010F))
        XCTAssertTrue(s.podBuildTooOld)
        XCTAssertEqual(s.gateDroneBuild, 0x010F)
    }

    private final class Rig {
        final class Sender: BtrxFrameSender {
            var isReady = true
            private var seq = 0
            func nextSeq() -> Int { seq += 1; return seq }
            func sendFrame(to: UInt32, frame: [UInt8], channel: Int) {}
        }

        let log = BtrxTestLogger()
        let model: Model
        let sender = Sender()
        let desk: UInt32 = 0x66C8_42CA
        let pod: UInt32 = 0x0189_68BE
        let podId: UInt32 = 0x45D3_5AF0
        private let now: Int64 = 1_700_000_000_000

        init() {
            let log = self.log
            let now = self.now
            let sender = self.sender
            model = Model(log: log, clock: { now })
            model.attach(sender)
            model.onConfigured(localNode: desk)
            model.setLink(Model.LinkStatus(kind: .bluetooth, phase: .ready))
        }

        func health(build: Int, backlog: Bool) {
            var p = [UInt8](repeating: 0, count: 44)
            P.putU32(&p, 0, 91)
            p[4] = UInt8(build & 0xFF)
            p[5] = UInt8((build >> 8) & 0xFF)
            p[6] = UInt8(P.roleStarboard)
            p[8] = 1
            let frame = try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: 1, podId: podId, payload: p))
            model.onFrame(frame, meta: BtrxRadioMeta(fromNode: pod, toNode: 0xFFFF_FFFF, rxRssi: -40, rxSnr: 8, arrivalMs: now, backlog: backlog))
        }

        /// The Desk Pod lists this pod as paired (state 1); only then is the saved hint adopted.
        func podKeys() {
            var k = [UInt8](repeating: 0, count: 12 + 11)
            k[0] = 1; k[2] = 6; k[11] = 1
            P.putU32(&k, 12, pod)
            k[16] = 1
            k[22] = 1
            model.onFrame(try! P.decodeFrame(P.encodeFrame(P.POD_KEYS, seq: 3, payload: k)),
                          meta: BtrxRadioMeta(fromNode: desk, toNode: desk, rxRssi: -40, rxSnr: 8, arrivalMs: now, backlog: false))
        }

        func live(_ type: Int) {
            let frame = try! P.decodeFrame(P.encodeFrame(type, seq: 2, podId: podId, payload: []))
            model.onFrame(frame, meta: BtrxRadioMeta(fromNode: pod, toNode: 0xFFFF_FFFF, rxRssi: -40, rxSnr: 8, arrivalMs: now, backlog: false))
        }
    }
}
