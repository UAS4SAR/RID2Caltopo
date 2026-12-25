import XCTest
@testable import R2CCore

/// Dec 22 2026: refocus and a transient same-Desk-Pod reconnect keep the displayed BTRX state.
final class BtrxDisplaySessionTests: XCTestCase {
    typealias P = BtrxProtocol
    static let wallBaseMs: Int64 = 1_790_000_000_000
    static let podOffsetMs: Int64 = 5_000

    final class Clock: @unchecked Sendable { var us: Int64 = 100_000_000 }

    private func makeLayer(_ clock: Clock) -> BtrxBearingLayer {
        BtrxBearingLayer(monoUs: { clock.us }, wallMs: { Self.wallBaseMs + clock.us / 1000 },
                         log: { _ in }, traceLog: { _ in },
                         incidentKey: { [UInt8](repeating: 7, count: 16) })
    }

    private func meta(_ clock: Clock) -> BtrxRadioMeta {
        BtrxRadioMeta(fromNode: 2, toNode: 1, rxRssi: -60, rxSnr: 8, arrivalMs: Self.wallBaseMs + clock.us / 1000, backlog: false)
    }

    private func frame(_ type: Int, _ payload: [UInt8]) -> P.Frame {
        P.Frame(version: 1, type: type, seq: 1, podId: 0, flags: 0, payload: payload)
    }

    /// Runs the layer for `steps` of 100 ms, feeding one source.
    private func run(_ layer: BtrxBearingLayer, _ clock: Clock, steps: Int, seq: inout Int,
                     podRestartAt: Int? = nil) {
        var pinged: (Int, UInt32)?
        for step in 0..<steps {
            let wall = Self.wallBaseMs + clock.us / 1000
            let yaw = (Double(step) * 0.6).truncatingRemainder(dividingBy: 360)
            layer.onYaw(designator: "Drone 1", yawTrueDeg: yaw, decodedAtWallMs: wall)
            if step % 10 == 0 {
                layer.noteAgl(designator: "Drone 1", aglM: 40)
                layer.onPosition(designator: "Drone 1", lat: 37.0, lon: -122.0, fixWallMs: wall)
            }
            if step % 2 == 0 {
                layer.tick { s, t1 in pinged = (s, t1); return true }
                if let (s, t1) = pinged {
                    let podMs = UInt32(truncatingIfNeeded: Int64(t1) + 10 - Self.podOffsetMs)
                    layer.onFrame(frame(P.TIME_PONG, pong(seq: s, t1: t1, podMs: podMs)), meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
                    pinged = nil
                }
            }
            if step == 0 {
                layer.onFrame(frame(P.NEW_SIGNAL, BtrxRc37Fixtures.newSignalShort(srcId: 0x0101)), meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
            }
            if step % 5 == 4 {
                let rel = (90.0 - yaw) * .pi / 180
                let delta = -6 * sin(rel)
                seq += 1
                var tMs = clock.us / 1000 - Self.podOffsetMs
                if let r = podRestartAt, step >= r { tMs -= 60_000 } // pod_t went backwards
                let payload = BtrxRc37Fixtures.srcReport(rseq: seq, tMs: tMs, srcId: 0x0101,
                                                         port: Int(-70 + delta / 2), stbd: Int(-70 - delta / 2))
                layer.onFrame(frame(P.SRC_REPORT, payload), meta: meta(clock), fromPairedPod: true, fromDeskPod: false)
            }
            clock.us += 100_000
        }

    }

    private func pong(seq: Int, t1: UInt32, podMs: UInt32) -> [UInt8] {
        var p = [UInt8](repeating: 0, count: 16)
        p[0] = UInt8(seq)
        P.putU32(&p, 2, t1); P.putU32(&p, 6, podMs); P.putU32(&p, 10, podMs)
        return p
    }

    func testOncePerProcessClaimsOnlyOnce() {
        let once = BtrxDisplaySession.OncePerProcess()
        XCTAssertTrue(once.claim(), "first UI start in the process initializes")
        XCTAssertFalse(once.claim(), "refocus / repeated start does not initialize again")
        XCTAssertFalse(once.claim())
        XCTAssertTrue(BtrxDisplaySession.claimDeskPodStart())
        XCTAssertFalse(BtrxDisplaySession.claimDeskPodStart())
        XCTAssertTrue(BtrxDisplaySession.claimPanelReset(), "panel reset has its own claim")
        XCTAssertFalse(BtrxDisplaySession.claimPanelReset())
    }

    func testReconnectDecision() {
        let a: UInt32 = 0x66c8_42ca, b: UInt32 = 0x1234_5678
        XCTAssertFalse(BtrxDisplaySession.reconnectClearsDisplay(previousNode: nil, connectedNode: a), "first Desk Pod of the process")
        XCTAssertFalse(BtrxDisplaySession.reconnectClearsDisplay(previousNode: a, connectedNode: a), "same Desk Pod reconnect")
        XCTAssertTrue(BtrxDisplaySession.reconnectClearsDisplay(previousNode: a, connectedNode: b), "different Desk Pod")
    }

    func testSameDeskPodReconnectKeepsSourcesAndDifferentDeskPodClears() throws {
        let clock = Clock()
        let layer = makeLayer(clock)
        var last: BtrxBearingSnapshot?
        layer.onSnapshot = { last = $0 }
        layer.steeringDesignator = "Drone 1"
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(), trace: false, linkUp: true))
        var seq = 0
        run(layer, clock, steps: 600, seq: &seq)
        let before = try XCTUnwrap(last?.sources.count)
        XCTAssertEqual(before, 1)

        // Transient drop and reconnect to the same Desk Pod.
        layer.onConnected(clearDisplay: BtrxDisplaySession.reconnectClearsDisplay(previousNode: 0x66c8_42ca, connectedNode: 0x66c8_42ca))
        for _ in 0..<5 { layer.tick { _, _ in true }; clock.us += 200_000 }
        XCTAssertEqual(last?.sources.count, 1, "same Desk Pod reconnect keeps the displayed sources")

        // A different Desk Pod.
        layer.onConnected(clearDisplay: BtrxDisplaySession.reconnectClearsDisplay(previousNode: 0x66c8_42ca, connectedNode: 0x1234_5678))
        for _ in 0..<5 { layer.tick { _, _ in true }; clock.us += 200_000 }
        XCTAssertEqual(last?.sources.count, 0, "a different Desk Pod clears the displayed sources")
        layer.stop()
    }

    func testDronePodRestartStillClearsAfterSameDeskReconnect() throws {
        let clock = Clock()
        let layer = makeLayer(clock)
        var last: BtrxBearingSnapshot?
        layer.onSnapshot = { last = $0 }
        layer.steeringDesignator = "Drone 1"
        XCTAssertTrue(layer.start(settings: BtrxBearingSettings(), trace: false, linkUp: true))
        var seq = 0
        run(layer, clock, steps: 600, seq: &seq)
        XCTAssertEqual(last?.sources.count, 1)
        var restarts = 0
        layer.onPodRestart = { restarts += 1 }
        layer.onConnected(clearDisplay: false)
        XCTAssertEqual(restarts, 0)
        XCTAssertEqual(last?.sources.count, 1, "same Desk Pod reconnect keeps the sources")
        // Pod restart: pod time goes backwards.
        run(layer, clock, steps: 30, seq: &seq, podRestartAt: 0)
        XCTAssertEqual(restarts, 1, "Drone Pod restart is still detected and clears the signal book")
        layer.stop()
    }
}
