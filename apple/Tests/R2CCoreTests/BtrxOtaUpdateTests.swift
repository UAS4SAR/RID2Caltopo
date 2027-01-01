import XCTest
@testable import R2CCore

final class BtrxOtaUpdateTests: XCTestCase {
    private let bundled = 0x0119

    func testDfuReqAndAckCodec() throws {
        let payload = BtrxProtocol.dfuReqPayload(target: 1, op: 2, token: 0x0102_0304)
        XCTAssertEqual(payload, [1, 2, 0x04, 0x03, 0x02, 0x01])
        let frame = BtrxProtocol.dfuReqFrame(seq: 3, podId: 0x11, target: 2, op: 1, token: 0)
        let decoded = try BtrxProtocol.decodeFrame(frame)
        XCTAssertEqual(decoded.type, BtrxProtocol.DFU_REQ)
        XCTAssertEqual(decoded.payload.count, 6)
        XCTAssertEqual(Array(decoded.payload[2..<6]), [0, 0, 0, 0])

        var ack = [UInt8](repeating: 0, count: 13)
        ack[0] = UInt8(BtrxProtocol.dfuRestarting)
        ack[1] = 1
        ack[2] = 2
        BtrxProtocol.putU32(&ack, 3, 0xAABB_CCDD)
        ack.replaceSubrange(7..<13, with: [0x11, 0x22, 0x33, 0x44, 0x55, 0x66])
        let parsed = try BtrxProtocol.parseDfuAck(ack)
        XCTAssertEqual(parsed.status, BtrxProtocol.dfuRestarting)
        XCTAssertEqual(parsed.target, 1)
        XCTAssertEqual(parsed.op, 2)
        XCTAssertEqual(parsed.token, 0xAABB_CCDD)
        XCTAssertEqual(parsed.addr, [0x11, 0x22, 0x33, 0x44, 0x55, 0x66])
        XCTAssertEqual(parsed.addressText, "66:55:44:33:22:11")
        XCTAssertThrowsError(try BtrxProtocol.parseDfuAck(Array(ack.prefix(12))))
    }

    func testStopPayloadIsNineBytes() {
        let p = BtrxProtocol.stopPayload(sessionId: 0x1122_3344, timeMs: 0x5566_7788, profile: 3)
        XCTAssertEqual(p.count, 9)
        XCTAssertEqual(BtrxProtocol.u32(p, 0), 0x1122_3344)
        XCTAssertEqual(BtrxProtocol.u32(p, 4), 0x5566_7788)
        XCTAssertEqual(p[8], 3)
    }

    func testPortBuildFrom72ByteHealth() throws {
        var p = [UInt8](repeating: 0, count: 72)
        p[4] = 0x19
        p[5] = 0x01
        p[6] = UInt8(BtrxProtocol.roleStarboard)
        p[70] = 0x18
        p[71] = 0x01
        let h = try BtrxProtocol.parseHealth(p)
        XCTAssertEqual(h.portBuild, 0x0118)
        XCTAssertNil(try BtrxProtocol.parseHealth(Array(p.prefix(70))).portBuild)
        let line = try BtrxFrameLog.describe(BtrxProtocol.HEALTH, p)
        XCTAssertTrue(line.contains("port_build=0x0118"), line)
    }

    func testOfferRowsMatchTheSpec() {
        let rows = BtrxFirmwareOffer.rows(linkReady: true, pairingAccepted: true, portBuild: 0x0118, starboardBuild: 0x0119,
                                          deskBuild: 0x0115, bundledBuild: 0x0120, readinessFailing: true)
        XCTAssertEqual(rows.map(\.node), [.port, .starboard, .desk])
        XCTAssertEqual(rows[0].text, "Port firmware 0x0118: update over USB required (build >= 0x0119 needed for over-the-air)")
        XCTAssertFalse(rows[0].showsUpdate)
        XCTAssertEqual(rows[1].text, "Starboard firmware 0x0119 -> 0x0120")
        XCTAssertTrue(rows[1].showsUpdate)
        XCTAssertEqual(rows[2].text, "Desk Pod firmware 0x0115: update over USB required (build >= 0x0119 needed for over-the-air)")
        XCTAssertFalse(rows[2].showsUpdate)
        XCTAssertTrue(rows.contains { $0.showsUpdate })
        XCTAssertNil(BtrxFirmwareOffer.rows(linkReady: true, pairingAccepted: true, portBuild: 0, starboardBuild: nil,
                                            deskBuild: bundled, bundledBuild: bundled).first)
        XCTAssertTrue(BtrxFirmwareOffer.rows(linkReady: true, pairingAccepted: true, portBuild: 0x0120, starboardBuild: bundled,
                                             deskBuild: nil, bundledBuild: bundled).isEmpty)
        XCTAssertTrue(BtrxFirmwareOffer.rows(linkReady: false, pairingAccepted: true, portBuild: 0x0110, starboardBuild: 0x0110,
                                             deskBuild: 0x0110, bundledBuild: bundled).isEmpty)
        XCTAssertTrue(BtrxFirmwareOffer.rows(linkReady: true, pairingAccepted: false, portBuild: 0x0110, starboardBuild: 0x0110,
                                             deskBuild: 0x0110, bundledBuild: bundled).isEmpty)
    }

    func testZipShaAndSize() {
        let zip = Data("firmware-bytes".utf8)
        let sha = BtrxOtaZip.sha256Hex(zip)
        let ok = #"{"sha256":"\#(sha)","size":\#(zip.count)}"#
        XCTAssertTrue(BtrxOtaZip.matches(zip: zip, manifestJSON: ok))
        XCTAssertFalse(BtrxOtaZip.matches(zip: zip, manifestJSON: #"{"sha256":"\#(sha)","size":1}"#))
        XCTAssertFalse(BtrxOtaZip.matches(zip: zip, manifestJSON: #"{"sha256":"dead"}"#))
        XCTAssertFalse(BtrxOtaZip.matches(zip: zip, manifestJSON: nil))
    }

    func testStatusPaths() {
        var rig = Rig(rows: [.update(.port, 0x0115)])
        rig.reachArm()
        var bad = rig
        let refused = bad.m.ack(ack(BtrxProtocol.dfuBadRequest, target: 1, op: 1), nowMs: bad.now)
        XCTAssertTrue(logs(refused).contains("BBOTA port ack status=BAD_REQ"))
        XCTAssertEqual(bad.m.sheet.lines.first, "The Port refused the update request.")
        XCTAssertEqual(bad.m.sheet.mode, .finished)

        var other = rig
        _ = other.m.ack(ack(BtrxProtocol.dfuBadRequest, target: 2, op: 1), nowMs: other.now)
        XCTAssertEqual(other.m.sheet.mode, .progress)
        _ = other.m.ack(ack(BtrxProtocol.dfuArmed, target: 1, op: 2), nowMs: other.now)
        XCTAssertEqual(other.m.sheet.step, BtrxOtaText.stepArm("Port"))

        var silent = rig
        _ = silent.m.ack(ack(BtrxProtocol.dfuPortSilent, target: 1, op: 1), nowMs: silent.now)
        silent.now += BtrxOtaUpdate.portRetryMs
        _ = silent.m.tick(nowMs: silent.now)
        _ = silent.m.ack(ack(BtrxProtocol.dfuPortSilent, target: 1, op: 1), nowMs: silent.now)
        silent.now += BtrxOtaUpdate.portRetryMs
        _ = silent.m.tick(nowMs: silent.now)
        let port = silent.m.ack(ack(BtrxProtocol.dfuPortSilent, target: 1, op: 1), nowMs: silent.now)
        XCTAssertEqual(silent.m.sheet.lines.first, BtrxOtaText.portSilent)
        XCTAssertTrue(logs(port).contains { $0.contains("fail=port") })

        var armed = rig
        let go = armed.m.ack(ack(BtrxProtocol.dfuArmed, target: 1, op: 1, token: 0x42), nowMs: armed.now)
        XCTAssertTrue(go.contains(.sendDfu(target: 1, op: 2, token: 0x42)))
        XCTAssertTrue(logs(go).contains("BBOTA port arm token=0x00000042"))
        XCTAssertTrue(logs(go).contains("BBOTA port ack status=ARMED"))

        let restart = armed.m.ack(ack(BtrxProtocol.dfuRestarting, target: 1, op: 2, addr: [1, 2, 3, 4, 5, 6]), nowMs: armed.now)
        XCTAssertTrue(logs(restart).contains("BBOTA port ack status=RESTARTING"))
        armed.now += BtrxOtaUpdate.bootloaderPauseMs
        XCTAssertEqual(armed.m.tick(nowMs: armed.now), [.findBootloader])
    }

    func testTokenAndBusyRetriesThenSuccess() {
        var token = Rig(rows: [.update(.starboard, 0x0115)])
        token.reachArm()
        for _ in 0..<2 {
            let again = token.m.ack(ack(BtrxProtocol.dfuBadToken, target: 2, op: 1), nowMs: token.now)
            XCTAssertTrue(again.contains(.sendDfu(target: 2, op: 1, token: 0)))
        }
        let go = token.m.ack(ack(BtrxProtocol.dfuArmed, target: 2, op: 1, token: 7), nowMs: token.now)
        XCTAssertTrue(go.contains(.sendDfu(target: 2, op: 2, token: 7)))
        token.passNode(.starboard)

        var capped = Rig(rows: [.update(.port, 0x0115)])
        capped.reachArm()
        for _ in 0..<2 {
            _ = capped.m.ack(ack(BtrxProtocol.dfuBadToken, target: 1, op: 1), nowMs: capped.now)
        }
        _ = capped.m.ack(ack(BtrxProtocol.dfuBadToken, target: 1, op: 1), nowMs: capped.now)
        XCTAssertEqual(capped.m.sheet.lines.first, "The Port rejected the update token.")

        var busy = Rig(rows: [.update(.port, 0x0115)])
        busy.reachArm()
        let wait = busy.m.ack(ack(BtrxProtocol.dfuBusy, target: 1, op: 1), nowMs: busy.now)
        XCTAssertFalse(wait.contains(.sendDfu(target: 1, op: 1, token: 0)))
        XCTAssertEqual(busy.m.sheet.step, BtrxOtaText.busy("Port"))
        busy.now += BtrxOtaUpdate.busyWaitMs
        let retry = busy.m.tick(nowMs: busy.now)
        XCTAssertTrue(retry.contains(.sendDfu(target: 1, op: 1, token: 0)))
        busy.passNode(.port)
        XCTAssertEqual(busy.m.sheet.lines.first, "Update finished.")
    }

    func testBusyIsCapped() {
        var busy = Rig(rows: [.update(.desk, 0x0115)])
        busy.reachArm()
        for _ in 0..<10 {
            _ = busy.m.ack(ack(BtrxProtocol.dfuBusy, target: 3, op: 1), nowMs: busy.now)
            XCTAssertEqual(busy.m.sheet.mode, .progress)
            busy.now += BtrxOtaUpdate.busyWaitMs
            _ = busy.m.tick(nowMs: busy.now)
        }
        _ = busy.m.ack(ack(BtrxProtocol.dfuBusy, target: 3, op: 1), nowMs: busy.now)
        XCTAssertEqual(busy.m.sheet.lines.first, "The Desk Pod is busy (scanning, pairing or calibration).")
    }

    func testTimeoutRetriesOnce() {
        var rig = Rig(rows: [.update(.port, 0x0115)])
        rig.reachArm()
        rig.now += BtrxOtaUpdate.ackTimeoutMs
        let again = rig.m.tick(nowMs: rig.now)
        XCTAssertTrue(again.contains(.sendDfu(target: 1, op: 1, token: 0)))
        rig.now += BtrxOtaUpdate.ackTimeoutMs
        XCTAssertTrue(rig.m.tick(nowMs: rig.now).contains(.sendDfu(target: 1, op: 1, token: 0)))
        rig.now += BtrxOtaUpdate.ackTimeoutMs
        _ = rig.m.tick(nowMs: rig.now)
        XCTAssertEqual(rig.m.sheet.lines.first, "No answer from the Port.")
    }

    func testReversedRowsStillFlashPortBeforeStarboard() {
        var rig = Rig(rows: [.update(.starboard, 0x0115), .update(.port, 0x0115), .update(.desk, 0x0116)])
        _ = rig.m.setGround(true)
        let started = rig.m.start(nowMs: rig.now, health: rig.health)
        XCTAssertTrue(logs(started).contains("BBOTA start nodes=port,starboard,desk bundled=0x0119"))
    }

    func testStarboardAloneIsRefusedWhilePortIsOlder() {
        var rig = Rig(rows: [.update(.starboard, 0x0115)])
        rig.health.portBuild = 0x0115
        _ = rig.m.setGround(true)
        let started = rig.m.start(nowMs: rig.now, health: rig.health)
        XCTAssertTrue(logs(started).contains("BBOTA start refused: port before starboard"))
        XCTAssertEqual(rig.m.sheet.lines.first, BtrxOtaText.portBeforeStarboard)
        XCTAssertFalse(started.contains(.sendDfu(target: 2, op: 1, token: 0)))
    }

    func testHappyPathThreeNodesAndSingleNode() {
        var rig = Rig(rows: [.update(.port, 0x0115), .usb(.starboard, 0x0100), .update(.desk, 0x0116)])
        XCTAssertEqual(rig.m.sheet.lines.count, 3)
        XCTAssertFalse(rig.m.sheet.startEnabled)
        _ = rig.m.setGround(true)
        XCTAssertTrue(rig.m.sheet.startEnabled)
        _ = rig.m.setAirborne(true)
        XCTAssertFalse(rig.m.sheet.startEnabled)
        XCTAssertEqual(rig.m.sheet.airborneReason, BtrxOtaText.airborne)
        _ = rig.m.setAirborne(false)
        let started = rig.m.start(nowMs: rig.now, health: rig.health)
        XCTAssertTrue(logs(started).contains("BBOTA start nodes=port,desk bundled=0x0119"))
        XCTAssertTrue(started.contains(.verifyZip))
        rig.health.starboardScanning = 1
        rig.health.starboardPresent = true
        _ = rig.m.health(rig.health, nowMs: rig.now)
        let stopped = rig.m.zip(ok: true, nowMs: rig.now)
        XCTAssertTrue(logs(stopped).contains("BBOTA sha256 ok"))
        XCTAssertTrue(stopped.contains(.setListenIgnore))
        XCTAssertTrue(stopped.contains(.sendStop(desk: false)))
        XCTAssertTrue(logs(stopped).contains("BBOTA stop_scan sent"))
        XCTAssertFalse(logs(stopped).contains { $0.contains("BBOTA port arm") && !$0.contains("token") })
        rig.now += BtrxOtaUpdate.stopSettleMs
        let arm = rig.m.tick(nowMs: rig.now)
        XCTAssertTrue(arm.contains(.sendDfu(target: 1, op: 1, token: 0)))
        rig.health.deskScanning = 1
        rig.passNode(.port)
        XCTAssertEqual(rig.m.sheet.mode, .progress)
        XCTAssertEqual(rig.m.sheet.step, BtrxOtaText.stepStop("Desk Pod", 2, 2))
        rig.health.starboardScanning = 0
        let deskStop = rig.m.health(rig.health, nowMs: rig.now)
        XCTAssertTrue(deskStop.contains(.sendStop(desk: true)) || rig.m.sheet.step.contains("Stopping"))
        rig.health.deskScanning = 0
        let deskArm = rig.m.health(rig.health, nowMs: rig.now)
        XCTAssertTrue(deskArm.contains(.sendDfu(target: 3, op: 1, token: 0)) || rig.lastCommands.contains(.sendDfu(target: 3, op: 1, token: 0)))
        if !deskArm.contains(.sendDfu(target: 3, op: 1, token: 0)) {
            let again = rig.m.health(rig.health, nowMs: rig.now)
            XCTAssertTrue(again.contains(.sendDfu(target: 3, op: 1, token: 0)))
        }
        rig.passNode(.desk, linkCycle: true)
        XCTAssertEqual(rig.m.sheet.mode, .finished)
        XCTAssertEqual(rig.m.sheet.lines, [
            "Update finished.",
            "Port updated to 0x0119.",
            "Desk Pod updated to 0x0119.",
        ])
        XCTAssertTrue(rig.allLogs.contains { $0 == "BBOTA done ok=port,desk" })

        var one = Rig(rows: [.update(.starboard, 0x0118)])
        one.reachArm()
        one.passNode(.starboard)
        XCTAssertEqual(one.m.sheet.lines.first, "Update finished.")
        XCTAssertTrue(one.allLogs.contains("BBOTA starboard rejoined build=0x0119"))
    }

    func testShaMismatchAndScanTimeout() {
        var sha = Rig(rows: [.update(.port, 0x0115)])
        sha.reachVerify()
        let bad = sha.m.zip(ok: false, nowMs: sha.now)
        XCTAssertFalse(bad.contains(.setListenIgnore))
        XCTAssertEqual(sha.m.sheet.lines, [BtrxOtaText.checksum])

        var scan = Rig(rows: [.update(.port, 0x0115)])
        scan.reachVerify()
        scan.health.starboardPresent = true
        scan.health.starboardScanning = 1
        _ = scan.m.health(scan.health, nowMs: scan.now)
        _ = scan.m.zip(ok: true, nowMs: scan.now)
        scan.now += BtrxOtaUpdate.stopTimeoutMs
        let continued = scan.m.tick(nowMs: scan.now)
        XCTAssertTrue(logs(continued).contains("BBOTA stop_scan unconfirmed; continuing"))
        XCTAssertTrue(continued.contains(.sendDfu(target: 1, op: 1, token: 0)))
        XCTAssertEqual(scan.m.sheet.step, BtrxOtaText.stepArm("Port"))
    }

    func testPortScanWaitsForCtrlAck() {
        var rig = Rig(rows: [.update(.port, 0x0115)])
        rig.reachVerify()
        rig.health.starboardPresent = true
        rig.health.starboardScanning = 0
        rig.health.portScanning = 1
        _ = rig.m.health(rig.health, nowMs: rig.now)
        let waiting = rig.m.zip(ok: true, nowMs: rig.now)
        XCTAssertFalse(waiting.contains(.sendDfu(target: 1, op: 1, token: 0)))
        let go = rig.m.stopAck(nowMs: rig.now)
        XCTAssertTrue(go.contains(.sendDfu(target: 1, op: 1, token: 0)))
    }

    func testDfuFailureStopsTheSequence() {
        var rig = Rig(rows: [.update(.port, 0x0115), .update(.starboard, 0x0115)])
        rig.reachArm()
        rig.enterTransfer(.port)
        _ = rig.m.dfuFailed("link lost", nowMs: rig.now)
        XCTAssertEqual(rig.m.sheet.mode, .progress)
        _ = rig.m.dfuFailed("link lost", nowMs: rig.now)
        let fail = rig.m.dfuFailed("link lost", nowMs: rig.now)
        XCTAssertTrue(fail.contains(.releaseBootloader))
        XCTAssertEqual(rig.m.sheet.lines.first, "link lost")
        XCTAssertFalse(rig.allLogs.contains { $0.contains("BBOTA starboard arm") })
        XCTAssertEqual(rig.m.sheet.mode, .finished)
    }

    func testRejoinTimeoutAndWrongBuild() {
        var late = Rig(rows: [.update(.port, 0x0115)])
        late.reachArm()
        late.enterRejoin(.port)
        late.now += BtrxOtaUpdate.rejoinTimeoutMs
        _ = late.m.tick(nowMs: late.now)
        XCTAssertEqual(late.m.sheet.lines.first, "The Port did not report back after the update.")

        var wrong = Rig(rows: [.update(.starboard, 0x0115)])
        wrong.reachArm()
        wrong.enterRejoin(.starboard)
        wrong.health.droneHealthAtMs += 5
        wrong.health.starboardBuild = 0x0110
        wrong.health.starboardScanning = 0
        _ = wrong.m.health(wrong.health, nowMs: wrong.now)
        XCTAssertEqual(wrong.m.sheet.lines.first, "The Starboard reports 0x0110 after the update.")

        var stale = Rig(rows: [.update(.port, 0x0115)])
        stale.reachArm()
        stale.enterRejoin(.port)
        stale.health.droneHealthAtMs += 5
        stale.health.portBuild = 0x0115
        stale.health.starboardScanning = 0
        _ = stale.m.health(stale.health, nowMs: stale.now)
        XCTAssertEqual(stale.m.sheet.mode, .progress)
        stale.health.droneHealthAtMs += 5
        stale.health.portBuild = bundled
        _ = stale.m.health(stale.health, nowMs: stale.now)
        XCTAssertEqual(stale.m.sheet.mode, .finished)
    }

    func testCancelBeforeGoAndDuringTransfer() {
        var before = Rig(rows: [.update(.port, 0x0115)])
        before.reachArm()
        let hide = before.m.cancel()
        XCTAssertFalse(hide.contains { if case .sendDfu(_, let op, _) = $0 { return op == 2 } else { return false } })
        XCTAssertFalse(hide.contains(.abortTransfer))
        XCTAssertEqual(before.m.sheet.lines.first, BtrxOtaText.cancelled)
        XCTAssertFalse(before.m.sheet.lines.contains { $0.contains("power-cycle") })

        var confirm = Rig(rows: [.update(.port, 0x0115)])
        _ = confirm.m.cancel()
        XCTAssertEqual(confirm.m.sheet.mode, .hidden)

        var during = Rig(rows: [.update(.desk, 0x0115)])
        during.reachArm()
        during.enterTransfer(.desk)
        let abort = during.m.cancel()
        XCTAssertTrue(abort.contains(.abortTransfer))
        XCTAssertTrue(abort.contains(.releaseBootloader))
        XCTAssertTrue(during.m.sheet.lines.contains(BtrxOtaText.cancelled))
        XCTAssertTrue(during.m.sheet.lines.contains("Desk Pod may be in update mode; power-cycle it if it does not come back. Use Finish update if it stays in update mode."))
    }

    func testDeskLinkDropThenReconnect() {
        var rig = Rig(rows: [.update(.desk, 0x0115)])
        rig.reachArm()
        rig.enterRejoin(.desk)
        rig.health.deskHealthAtMs += 10
        rig.health.deskBuild = 0x0115
        rig.health.deskLinkReady = true
        _ = rig.m.health(rig.health, nowMs: rig.now)
        XCTAssertEqual(rig.m.sheet.mode, .progress, "the old build does not count")
        // A fast reconnect can hide the drop: a fresh HEALTH reporting the bundled build counts.
        rig.health.deskHealthAtMs += 10
        rig.health.deskBuild = bundled
        var fast = rig
        _ = fast.m.health(fast.health, nowMs: fast.now)
        XCTAssertEqual(fast.m.sheet.lines.first, "Update finished.")
        rig.health.deskBuild = 0x0115
        rig.health.deskLinkReady = false
        _ = rig.m.health(rig.health, nowMs: rig.now)
        XCTAssertEqual(rig.m.sheet.step, BtrxOtaText.stepDeskLink())
        rig.health.deskLinkReady = true
        rig.health.deskHealthAtMs += 10
        rig.health.deskBuild = bundled
        _ = rig.m.health(rig.health, nowMs: rig.now)
        XCTAssertEqual(rig.m.sheet.lines.first, "Update finished.")
        XCTAssertTrue(rig.m.sheet.lines.contains("Desk Pod updated to 0x0119."))
    }

    func testStopTimeoutContinues() {
        var rig = Rig(rows: [.update(.port, 0x0115)])
        rig.reachVerify()
        rig.health.starboardPresent = true
        rig.health.starboardScanning = 1
        _ = rig.m.health(rig.health, nowMs: rig.now)
        _ = rig.m.zip(ok: true, nowMs: rig.now)
        rig.now += BtrxOtaUpdate.stopTimeoutMs
        let continued = rig.m.tick(nowMs: rig.now)
        XCTAssertTrue(logs(continued).contains("BBOTA stop_scan unconfirmed; continuing"))
        XCTAssertTrue(continued.contains(.sendDfu(target: 1, op: 1, token: 0)))
        XCTAssertEqual(rig.m.sheet.step, BtrxOtaText.stepArm("Port"))
        XCTAssertFalse(rig.m.sheet.lines.contains(BtrxOtaText.scan))
    }

    func testTransferStallFails() {
        var rig = Rig(rows: [.update(.starboard, 0x0115)])
        rig.reachArm()
        rig.enterTransfer(.starboard)
        rig.now += 44_999
        XCTAssertTrue(rig.m.tick(nowMs: rig.now).isEmpty)
        _ = rig.m.dfuProgress(10, nowMs: rig.now)
        rig.now += 44_999
        XCTAssertTrue(rig.m.tick(nowMs: rig.now).isEmpty)
        rig.now += 1
        var stalled = rig.m.tick(nowMs: rig.now)
        XCTAssertEqual(rig.m.sheet.mode, .progress)
        rig.now += BtrxOtaUpdate.transferStallMs
        stalled = rig.m.tick(nowMs: rig.now)
        rig.now += BtrxOtaUpdate.transferStallMs
        stalled = rig.m.tick(nowMs: rig.now)
        XCTAssertTrue(logs(stalled).contains { $0.contains("BBOTA starboard transfer stall") })
        XCTAssertTrue(stalled.contains(.abortTransfer))
        XCTAssertEqual(rig.m.sheet.lines.first, "The Starboard update stopped making progress.")
        XCTAssertTrue(rig.m.sheet.lines.contains { $0.contains("Finish update") && $0.contains("power-cycle") })
    }

    func testCtrlAckIsDebugLogged() {
        XCTAssertTrue(BtrxClient.alwaysLogged.contains(BtrxProtocol.CTRL_ACK))
    }

    func testUnknownRecoveryDoesNotSayDeskPod() {
        var m = BtrxOtaUpdate()
        _ = m.startRecovery(node: nil, fromBuild: 0x0119, bundled: 0x011A, nowMs: 0)
        let transfer = m.zip(ok: true, nowMs: 0)
        XCTAssertTrue(transfer.contains(.startTransfer))
        XCTAssertTrue(m.sheet.step.hasPrefix("Updating the board ("))
        XCTAssertFalse(m.sheet.step.contains("Desk Pod"))
    }

    func testUnattendedRunInjectsTheFieldFailures() {
        var rig = Rig(rows: [.update(.port, 0x0118), .update(.starboard, 0x0118), .update(.desk, 0x0118)])
        _ = rig.run(rig.m.setGround(true))
        _ = rig.run(rig.m.start(nowMs: rig.now, health: rig.health))
        let stopped = rig.run(rig.m.zip(ok: true, nowMs: rig.now))
        XCTAssertTrue(stopped.contains(.sendStop(desk: false)))
        XCTAssertEqual(rig.m.sheet.step, BtrxOtaText.stepStop("Port", 1, 3))
        rig.now += BtrxOtaUpdate.stopSettleMs
        _ = rig.run(rig.m.tick(nowMs: rig.now))
        let busy = rig.run(rig.m.ack(ack(BtrxProtocol.dfuBusy, target: 1, op: 1), nowMs: rig.now))
        XCTAssertTrue(busy.contains(.sendStop(desk: false)))
        XCTAssertTrue(logs(busy).contains { $0.contains("port arm busy retry=1") })
        rig.now += BtrxOtaUpdate.busyWaitMs
        _ = rig.run(rig.m.tick(nowMs: rig.now))
        rig.passNode(.port)
        XCTAssertEqual(rig.m.sheet.step, BtrxOtaText.stepStop("Starboard", 2, 3))
        rig.now += BtrxOtaUpdate.stopSettleMs
        _ = rig.run(rig.m.tick(nowMs: rig.now))
        rig.now += BtrxOtaUpdate.ackTimeoutMs
        let lost = rig.run(rig.m.tick(nowMs: rig.now))
        XCTAssertTrue(lost.contains(.sendDfu(target: 2, op: 1, token: 0)))
        XCTAssertTrue(logs(lost).contains { $0.contains("starboard arm timeout retry=") })
        rig.enterTransfer(.starboard)
        rig.now += BtrxOtaUpdate.transferStallMs
        let stall = rig.run(rig.m.tick(nowMs: rig.now))
        XCTAssertTrue(stall.contains(.startTransfer))
        XCTAssertTrue(logs(stall).contains { $0.contains("starboard transfer stall retry=1") })
        _ = rig.run(rig.m.dfuProgress(36, nowMs: rig.now))
        XCTAssertEqual(rig.m.sheet.step, BtrxOtaText.progress("Starboard", 36, 2, 3))
        _ = rig.run(rig.m.dfuFinished(nowMs: rig.now))
        rig.health.droneHealthAtMs += 20
        rig.health.starboardBuild = 0x0119
        rig.health.portBuild = 0x0119
        _ = rig.run(rig.m.health(rig.health, nowMs: rig.now))
        XCTAssertEqual(rig.m.sheet.step, BtrxOtaText.stepArm("Desk Pod", 3, 3))
        rig.health.deskLinkReady = false
        let dropped = rig.run(rig.m.health(rig.health, nowMs: rig.now))
        XCTAssertTrue(logs(dropped).contains { $0.contains("link wait") })
        rig.health.deskLinkReady = true
        _ = rig.run(rig.m.health(rig.health, nowMs: rig.now))
        if rig.m.sheet.step.contains("Stopping") {
            rig.now += BtrxOtaUpdate.stopSettleMs
            _ = rig.run(rig.m.tick(nowMs: rig.now))
        }
        rig.enterTransfer(.desk)
        let connect = rig.run(rig.m.dfuFailed("connect failed", nowMs: rig.now))
        XCTAssertTrue(connect.contains(.startTransfer))
        XCTAssertEqual(rig.m.sheet.mode, .progress)
        _ = rig.run(rig.m.dfuFinished(nowMs: rig.now))
        rig.health.deskHealthAtMs += 20
        rig.health.deskBuild = 0x0119
        rig.health.deskLinkReady = true
        _ = rig.run(rig.m.health(rig.health, nowMs: rig.now))
        XCTAssertEqual(rig.m.sheet.mode, .finished)
        XCTAssertEqual(rig.m.sheet.lines.first, "All pods updated to 0x0119.")
        XCTAssertTrue(rig.m.sheet.lines.contains("Port updated to 0x0119."))
        XCTAssertTrue(rig.m.sheet.lines.contains("Starboard updated to 0x0119."))
        XCTAssertTrue(rig.m.sheet.lines.contains("Desk Pod updated to 0x0119."))
        XCTAssertEqual(rig.allLogs.filter { $0.hasPrefix("BBOTA start ") }.count, 1)
    }

    func testPartialRunHeadline() {
        var current = Rig(rows: [.update(.starboard, 0x0118)])
        current.health.portBuild = 0x0119
        current.health.deskBuild = 0x0120
        current.reachArm()
        current.passNode(.starboard)
        XCTAssertEqual(current.m.sheet.lines, [
            "All pods updated to 0x0119.",
            "Starboard updated to 0x0119.",
        ])

        var usb = Rig(rows: [.update(.port, 0x0115)])
        usb.health.starboardBuild = 0x0119
        usb.health.deskBuild = 0x0100
        usb.reachArm()
        usb.passNode(.port)
        XCTAssertEqual(usb.m.sheet.lines.first, "Update finished.")
        XCTAssertEqual(usb.m.sheet.lines, [
            "Update finished.",
            "Port updated to 0x0119.",
        ])

        var unknown = Rig(rows: [.update(.port, 0x0115)])
        unknown.health.starboardBuild = 0x0119
        unknown.health.deskBuild = 0
        unknown.reachArm()
        unknown.passNode(.port)
        XCTAssertEqual(unknown.m.sheet.lines.first, "Update finished.")

        var named = BtrxOtaUpdate()
        var health = BtrxOtaHealth()
        health.portBuild = 0x0119
        health.starboardBuild = 0x0119
        health.deskBuild = 0x0119
        health.deskLinkReady = true
        _ = named.startRecovery(node: nil, fromBuild: 0x0115, bundled: 0x0119, nowMs: 1_000)
        _ = named.zip(ok: true, nowMs: 1_000)
        _ = named.dfuFinished(nowMs: 1_000)
        health.droneHealthAtMs = 50
        _ = named.health(health, nowMs: 1_000)
        XCTAssertEqual(named.sheet.lines.first, "All pods updated to 0x0119.")
    }

    func testAirborneBeforeArmStopsTheRun() {
        var rig = Rig(rows: [.update(.port, 0x0119)])
        rig.reachVerify()
        _ = rig.m.zip(ok: true, nowMs: rig.now)
        let stopped = rig.m.setAirborne(true)
        XCTAssertEqual(rig.m.sheet.lines.first, BtrxOtaText.airborne)
        XCTAssertFalse(stopped.contains { if case .sendDfu = $0 { return true } else { return false } })
    }

    func testRecoveryStartsTransferWithoutArmOrGo() {
        var rig = Rig(rows: [.update(.desk, 0x0115)])
        let started = rig.m.startRecovery(node: .desk, fromBuild: 0x0115, bundled: 0x0119, nowMs: rig.now)
        XCTAssertTrue(logs(started).contains("BBOTA recovery start"))
        let transfer = rig.m.zip(ok: true, nowMs: rig.now)
        XCTAssertTrue(transfer.contains(.startTransfer))
        XCTAssertTrue(logs(transfer).contains("BBOTA desk link hold"))
        XCTAssertFalse(transfer.contains { if case .sendDfu = $0 { return true } else { return false } })
        XCTAssertFalse(transfer.contains { if case .sendStop = $0 { return true } else { return false } })
        XCTAssertEqual(rig.m.sheet.step, BtrxOtaText.progress("Desk Pod", 0))
    }

    private func ack(_ status: Int, target: Int, op: Int, token: UInt32 = 0, addr: [UInt8] = [UInt8](repeating: 0, count: 6)) -> BtrxProtocol.DfuAck {
        var p = [UInt8](repeating: 0, count: 13)
        p[0] = UInt8(status)
        p[1] = UInt8(target)
        p[2] = UInt8(op)
        BtrxProtocol.putU32(&p, 3, token)
        p.replaceSubrange(7..<13, with: addr)
        return try! BtrxProtocol.parseDfuAck(p)
    }

    private func logs(_ commands: [BtrxOtaCommand]) -> [String] {
        commands.compactMap { if case .log(let line) = $0 { return line } else { return nil } }
    }
}

private struct Plan {
    enum Kind { case update, usb }
    let kind: Kind
    let node: BtrxOtaNode
    let build: Int
    static func update(_ node: BtrxOtaNode, _ build: Int) -> Plan { Plan(kind: .update, node: node, build: build) }
    static func usb(_ node: BtrxOtaNode, _ build: Int) -> Plan { Plan(kind: .usb, node: node, build: build) }
    var row: BtrxFirmwareOffer.Row {
        BtrxFirmwareOffer.Row(node: node, build: build, bundled: 0x0119, action: kind == .update ? .update : .usb)
    }
}

private struct Rig {
    var m = BtrxOtaUpdate()
    var now: Int64 = 10_000
    var health = BtrxOtaHealth()
    var allLogs: [String] = []
    var lastCommands: [BtrxOtaCommand] = []

    init(rows: [Plan]) {
        health.starboardPresent = true
        health.starboardScanning = 0
        health.deskScanning = 0
        health.deskLinkReady = true
        health.portBuild = 0x0119
        health.droneHealthAtMs = 100
        health.deskHealthAtMs = 100
        _ = run(m.open(rows: rows.map(\.row), bundled: 0x0119, airborne: false))
    }

    mutating func reachVerify() {
        _ = run(m.setGround(true))
        _ = run(m.start(nowMs: now, health: health))
    }

    mutating func reachArm() {
        reachVerify()
        let cmds = run(m.zip(ok: true, nowMs: now))
        if !cmds.contains(where: { if case .sendDfu = $0 { return true }; return false }) {
            now += BtrxOtaUpdate.stopSettleMs
            _ = run(m.tick(nowMs: now))
        }
    }

    mutating func enterTransfer(_ node: BtrxOtaNode) {
        _ = run(m.ack(Self.makeAck(BtrxProtocol.dfuArmed, node: node, op: 1, token: 9), nowMs: now))
        _ = run(m.ack(Self.makeAck(BtrxProtocol.dfuRestarting, node: node, op: 2, token: 9), nowMs: now))
        now += BtrxOtaUpdate.bootloaderPauseMs
        _ = run(m.tick(nowMs: now))
        _ = run(m.bootloaderFound(nowMs: now))
    }

    mutating func enterRejoin(_ node: BtrxOtaNode) {
        enterTransfer(node)
        _ = run(m.dfuProgress(40, nowMs: now))
        _ = run(m.dfuFinished(nowMs: now))
    }

    @discardableResult
    mutating func passNode(_ node: BtrxOtaNode, linkCycle: Bool = false) -> [BtrxOtaCommand] {
        if m.sheet.step.contains("Stopping"),
           !lastCommands.contains(.sendDfu(target: node.rawValue, op: 1, token: 0)) {
            now += BtrxOtaUpdate.stopSettleMs
            _ = run(m.tick(nowMs: now))
            if m.sheet.step.contains("Stopping") {
                now += BtrxOtaUpdate.deskStopTimeoutMs
                _ = run(m.tick(nowMs: now))
            }
        }
        enterRejoin(node)
        if node == .desk || linkCycle {
            health.deskLinkReady = false
            _ = run(m.health(health, nowMs: now))
            health.deskLinkReady = true
        }
        if node == .desk { health.deskHealthAtMs += 20 } else { health.droneHealthAtMs += 20 }
        switch node {
        case .port: health.portBuild = 0x0119
        case .starboard: health.starboardBuild = 0x0119
        case .desk: health.deskBuild = 0x0119
        }
        return run(m.health(health, nowMs: now))
    }

    @discardableResult
    mutating func run(_ commands: [BtrxOtaCommand]) -> [BtrxOtaCommand] {
        lastCommands = commands
        allLogs.append(contentsOf: commands.compactMap { if case .log(let line) = $0 { return line } else { return nil } })
        return commands
    }

    static func makeAck(_ status: Int, node: BtrxOtaNode, op: Int, token: UInt32) -> BtrxProtocol.DfuAck {
        var p = [UInt8](repeating: 0, count: 13)
        p[0] = UInt8(status)
        p[1] = UInt8(node.rawValue)
        p[2] = UInt8(op)
        BtrxProtocol.putU32(&p, 3, token)
        return try! BtrxProtocol.parseDfuAck(p)
    }
}

extension BtrxOtaUpdateTests {
    func testPortOnlyOtaSendsStartWhenPortRejoins() {
        var rig = Rig(rows: [.update(.port, 0x0115)])
        rig.reachArm()
        let done = rig.passNode(.port)
        XCTAssertEqual(rig.m.sheet.mode, .finished)
        XCTAssertTrue(done.contains(.sendStart))
        XCTAssertTrue(rig.allLogs.contains("BBOTA start_scan sent"))
    }

    func testStarboardOtaDoesNotSendRedundantStartAfterStarboardReboots() {
        var rig = Rig(rows: [.update(.starboard, 0x0115)])
        rig.reachArm()
        let done = rig.passNode(.starboard)
        XCTAssertEqual(rig.m.sheet.mode, .finished)
        XCTAssertFalse(done.contains(.sendStart))
    }

    func testCancelAfterStopSendsStart() {
        var rig = Rig(rows: [.update(.port, 0x0115)])
        rig.reachArm()
        let cancelled = rig.run(rig.m.cancel())
        XCTAssertEqual(rig.m.sheet.mode, .finished)
        XCTAssertTrue(cancelled.contains(.sendStart))
    }
}
