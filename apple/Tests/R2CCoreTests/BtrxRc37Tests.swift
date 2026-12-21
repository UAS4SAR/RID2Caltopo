import XCTest
@testable import R2CCore

/// Swift copy of Android's BtrxRc37Test.kt. Same wire examples and the same decisions.
final class BtrxRc37Tests: XCTestCase {
    typealias P = BtrxProtocol

    func testSrcReportExample() throws {
        let s = try P.parseSrcReport(P.fromHex("0740e2010005fad87b00020000003412c3ba0832"))
        XCTAssertEqual(7, s.rseq)
        XCTAssertEqual(123456, s.tMs)
        XCTAssertEqual(0x05, s.flags)
        XCTAssertEqual(-6, s.rollX2)
        XCTAssertEqual(-40, s.pitchX2)
        XCTAssertEqual(123, s.yawX10)
        XCTAssertEqual(2, s.attAge)
        XCTAssertEqual(1, s.n)
        XCTAssertEqual(0x1234, s.records[0].srcId)
        XCTAssertEqual(-61, s.records[0].rssiPort)
        XCTAssertEqual(-70, s.records[0].rssiStbd)
        XCTAssertEqual(8, s.records[0].age)
        XCTAssertEqual(2, s.records[0].nPort)
        XCTAssertEqual(3, s.records[0].nStbd)
        XCTAssertEqual(123296, s.records[0].readingMs(s.tMs))
        XCTAssertEqual(123416, s.attitudeMs)
        XCTAssertEqual("ok,yaw", P.srcFlagNames(s.flags))
        let body = BtrxFrameLog.srcReportBody(s)
        XCTAssertTrue(body.contains("recs=[1234:-61x2/-70x3@160]"), body)
    }

    func testSrcReportRejectsABadLength() throws {
        for bad in [[UInt8](repeating: 0, count: 15), P.fromHex("0740e2010005fad87b00020000003412c3ba08"), [UInt8](repeating: 0, count: 14 + 6 * 34)] {
            XCTAssertThrowsError(try P.parseSrcReport(bad)) { error in
                XCTAssertTrue(String(describing: error).contains("SRC_REPORT"))
            }
        }
        let empty = try P.parseSrcReport([UInt8](repeating: 0, count: 14))
        XCTAssertEqual(0, empty.n)
        let full = try P.parseSrcReport(srcRecords(33))
        XCTAssertEqual(33, full.n)
        XCTAssertEqual(212, 14 + 33 * 6)
        let none = try P.parseSrcReport(P.fromHex("0740e2010005fad8ffff02000000341280ba0010"))
        XCTAssertNil(none.yawX10)
        XCTAssertNil(none.records[0].rssiPort)
        XCTAssertEqual(0, none.records[0].nPort)
        XCTAssertEqual(-70, none.records[0].rssiStbd)
        XCTAssertEqual(1, none.records[0].nStbd)
    }

    func testInconsistentCountIsSanitizedAndLoggedOnce() throws {
        BtrxRc37Wire.resetInconsistentLog()
        var lines: [String] = []
        let previous = BtrxRc37Wire.inconsistentLog
        BtrxRc37Wire.inconsistentLog = { lines.append($0) }
        defer {
            BtrxRc37Wire.inconsistentLog = previous
            BtrxRc37Wire.resetInconsistentLog()
        }
        let raw = P.fromHex("0740e2010005fad87b00020000003412c3ba0830")
        let once = try P.parseSrcReport(raw)
        _ = try P.parseSrcReport(raw)
        XCTAssertNil(once.records[0].rssiPort)
        XCTAssertEqual(0, once.records[0].nPort)
        XCTAssertEqual(-70, once.records[0].rssiStbd)
        XCTAssertEqual(3, once.records[0].nStbd)
        XCTAssertEqual(["SRC_REPORT id=0x1234 port count 0 with rssi=-61: treated as no reading"], lines)
    }

    func testGattqCfgIsSixBytesAndTheAckCarriesProtectId() throws {
        let req = P.encodeGattqCfg(on: true, minRssi: -75, perMin: 3, flags: BtrxRc37Wire.gattqAllowTarget, protectId: 0x1234)
        XCTAssertEqual(P.fromHex("01b503013412"), req)
        XCTAssertEqual(6, req.count)
        let ack = try P.parseGattqCfgAck(P.fromHex("01b50301003412"))
        XCTAssertEqual(1, ack.on)
        XCTAssertEqual(-75, ack.minRssi)
        XCTAssertEqual(3, ack.perMin)
        XCTAssertEqual(1, ack.flags)
        XCTAssertEqual(0, ack.ok)
        XCTAssertEqual(0x1234, ack.protectId)
        let none = P.encodeGattqCfg(on: true, minRssi: -75, perMin: 3, flags: BtrxRc37Wire.gattqAllowTarget, protectId: BtrxRc37Wire.protectNone)
        XCTAssertEqual(P.fromHex("01b50301ffff"), none)
        let noneAck = try P.parseGattqCfgAck(P.fromHex("01b5030100ffff"))
        XCTAssertEqual(0xFFFF, noneAck.protectId)
        XCTAssertEqual(0x1234, try P.parseGattqCfgAck(P.fromHex("01b50301003412aa")).protectId)
        let old = try P.parseGattqCfgAck(P.fromHex("01b0020001"))
        XCTAssertEqual(1, old.on)
        XCTAssertEqual(-80, old.minRssi)
        XCTAssertEqual(2, old.perMin)
        XCTAssertEqual(1, old.ok)
        XCTAssertNil(old.protectId)
        XCTAssertThrowsError(try P.parseGattqCfgAck(P.fromHex("01b503010034")))
        XCTAssertThrowsError(try P.parseGattqCfgAck([UInt8](repeating: 0, count: 4)))
    }

    func testProtectIdFollowsTheTargetAndDebounces() throws {
        let g = BtrxGattqProtect()
        XCTAssertEqual(BtrxGattqProtect.none, g.protectId(0))
        XCTAssertNil(g.onTarget(0, nowMs: 0))
        XCTAssertEqual(0x1234, g.onTarget(0x1234, nowMs: 0))
        g.commit(0x1234, nowMs: 0)
        XCTAssertNil(g.onTarget(0x1234, nowMs: 1_000))
        XCTAssertNil(g.onTarget(0x2222, nowMs: 1_000))
        XCTAssertNil(g.poll(nowMs: 1_999))
        XCTAssertEqual(0x2222, g.flush())
        XCTAssertEqual(0x2222, g.poll(nowMs: 2_000))
        g.commit(0x2222, nowMs: 2_000)
        XCTAssertNil(g.poll(nowMs: 3_000))
        XCTAssertNil(g.onTarget(0x2222, nowMs: 5_000))

        let rig = Rig()
        rig.model.setReadDeviceInfo(false)
        let off = try XCTUnwrap(rig.sent.last.map { try P.decodeFrame($0.1) })
        XCTAssertEqual(1, rig.sent.count)
        XCTAssertEqual(P.GATTQ_CFG, off.type)
        XCTAssertEqual(P.fromHex("00000000ffff"), off.payload)
        rig.sent.removeAll()
        rig.model.setReadDeviceInfo(true)
        XCTAssertTrue(rig.sent.isEmpty)
        rig.model.onSrcSample(BtrxSteerSample.fromReport(report(0x1234, tMs: 50_000), targetId: 0x1234), report(0x1234, tMs: 50_000), arrivalMs: rig.now)
        XCTAssertTrue(rig.sent.isEmpty)
        rig.now += BtrxGattqProtect.debounceMs
        rig.model.tick()
        let on = try XCTUnwrap(rig.sent.last.map { try P.decodeFrame($0.1) })
        XCTAssertEqual(1, rig.sent.count)
        XCTAssertEqual(6, on.payload.count)
        XCTAssertEqual(P.fromHex("010000003412"), on.payload)
        XCTAssertEqual(0, Int(on.payload[3]) & BtrxRc37Wire.gattqAllowTarget)
        rig.sent.removeAll()
        rig.model.onSrcSample(BtrxSteerSample.fromReport(report(0x2222, tMs: 60_000), targetId: 0x2222), report(0x2222, tMs: 60_000), arrivalMs: rig.now)
        XCTAssertTrue(rig.sent.isEmpty)
        rig.model.onSrcSample(BtrxSteerSample.fromReport(report(0x3333, tMs: 40_000), targetId: 0x3333), report(0x3333, tMs: 40_000), arrivalMs: rig.now)
        let frames = try rig.sent.map { try P.decodeFrame($0.1) }
        let cfgs = frames.filter { $0.type == P.GATTQ_CFG }
        XCTAssertEqual(1, cfgs.count)
        XCTAssertEqual(6, cfgs[0].payload.count)
        XCTAssertEqual(P.fromHex("010000003333"), cfgs[0].payload)
        XCTAssertFalse(frames.contains { $0.type == P.GATTQ_CFG && $0.payload.count != 6 })
        rig.sent.removeAll()
        rig.now += 5_000
        rig.model.onSrcSample(BtrxSteerSample.fromReport(report(0x3333, tMs: 70_000), targetId: 0x3333), report(0x3333, tMs: 70_000), arrivalMs: rig.now)
        rig.model.tick()
        XCTAssertTrue(rig.sent.isEmpty)
    }

    private func srcRecords(_ n: Int) -> [UInt8] {
        var p = [UInt8](repeating: 0, count: 14 + n * 6)
        for i in 0..<n {
            let o = 14 + i * 6
            p[o + 2] = 0x80
            p[o + 3] = 0x80
        }
        return p
    }

    private func report(_ id: Int, tMs: Int64) -> BtrxRc37Wire.SrcReport {
        BtrxRc37Wire.SrcReport(rseq: 1, tMs: tMs, flags: BtrxRc37Wire.fAttOk, rollX2: 0, pitchX2: 0, yawX10: nil,
                               attAge: 1, muteCount: 0, unsent: 0, lost: 0, records: [
                                BtrxRc37Wire.SrcRecord(srcId: id, rssiPort: -60, rssiStbd: -62, age: 1, nPort: 2, nStbd: 3),
                               ])
    }

    func testNewSignalShortExample() throws {
        let n = try P.parseNewSignal(P.fromHex("0b3412015544332211c00000"))
        XCTAssertEqual(1, n.entries.count)
        XCTAssertEqual(0x1234, n.entries[0].srcId)
        XCTAssertEqual(1, n.entries[0].addrType)
        XCTAssertEqual(0, n.entries[0].pdu)
        XCTAssertFalse(n.entries[0].full)
        XCTAssertEqual(0, n.entries[0].infoHash)
        XCTAssertEqual("55", String(format: "%02x", n.entries[0].mac[0]))
    }

    func testMuteAckExampleIsExactlySeven() throws {
        func same(_ a: BtrxRc37Wire.MuteAck) {
            XCTAssertEqual(1, a.op)
            XCTAssertEqual(0x1234, a.srcId)
            XCTAssertEqual(0, a.result)
            XCTAssertEqual(0x0042, a.evicted)
            XCTAssertEqual(32, a.muteCount)
        }
        same(try P.parseMuteAck(P.fromHex("01341200420020")))
        same(try P.parseMuteAck(P.fromHex("01341200420020AA")))
        same(try P.parseMuteAck(P.fromHex("01341200420020AABB")))
        XCTAssertThrowsError(try P.parseMuteAck([UInt8](repeating: 0, count: 6)))
    }

    func testSignalAckAndGattq() throws {
        let p = try P.encodeSignalAck(op: P.sackHave, pairs: [BtrxRc37Wire.SignalPair(srcId: 0x1234, infoHash: 0)])
        XCTAssertEqual(5, p.count)
        XCTAssertEqual(0, Int(p[0]))
        let ack = try P.parseGattqCfgAck(P.fromHex("01b0020001"))
        XCTAssertEqual(1, ack.on)
        XCTAssertEqual(-80, ack.minRssi)
        XCTAssertEqual(2, ack.perMin)
        XCTAssertEqual(1, ack.ok)
    }

    func testSignalAckPairsThatFitThePodChannel() {
        let n = P.maxSignalAckPairs(channel: 1)
        XCTAssertEqual(51, n, "pairs=\(n)")
        let frame = BtrxRc37Wire.signalAckFrame(seq: 1, podId: 1, op: 0, pairs: (0..<n).map { BtrxRc37Wire.SignalPair(srcId: $0 + 1, infoHash: 0) })
        let radio = MeshtasticPhoneAPI.toRadioPacket(to: 1, packetId: 2, portnum: P.privateAppPort, payload: frame, channel: 1)
        XCTAssertLessThanOrEqual(radio.count, BtrxClient.maxToRadioBLE)
        XCTAssertLessThanOrEqual(frame.count, BtrxClient.maxSendFrame)
        print("RC37 max SIGNAL_ACK pairs channel=1: \(n) frame=\(frame.count) toradio=\(radio.count)")
    }

    func testSignalAckFiftyOnePairsFitBothChannels() {
        let pairs = (0..<51).map { BtrxRc37Wire.SignalPair(srcId: $0 + 1, infoHash: $0) }
        let frame = BtrxRc37Wire.signalAckFrame(seq: 1, podId: 1, op: P.sackNeed, pairs: pairs)
        let ch0 = MeshtasticPhoneAPI.toRadioPacket(to: 1, packetId: 1, portnum: P.privateAppPort, payload: frame, channel: 0, hopLimit: 0)
        let ch1 = MeshtasticPhoneAPI.toRadioPacket(to: 1, packetId: 1, portnum: P.privateAppPort, payload: frame, channel: 1, hopLimit: 0)
        XCTAssertLessThanOrEqual(ch0.count, BtrxClient.maxToRadioBLE, "ch0=\(ch0.count)")
        XCTAssertLessThanOrEqual(ch1.count, BtrxClient.maxToRadioBLE, "ch1=\(ch1.count)")
        XCTAssertFalse(ch0.first == MeshtasticPhoneAPI.start1 && ch0.dropFirst().first == MeshtasticPhoneAPI.start2)
        print("RC37 51-pair ToRadio channel0=\(ch0.count) channel1=\(ch1.count)")
    }

    func testTargetTieGoesToTheLowerSrcId() {
        let t = BtrxSrcTarget()
        let hi = BtrxSrcTarget.Cand(srcId: 0x0200, bestRssi: -50, readingMs: 0)
        let lo = BtrxSrcTarget.Cand(srcId: 0x0100, bestRssi: -50, readingMs: 0)
        XCTAssertEqual(0x0100, t.pick([hi, lo], focusedSrcId: 0, reportMs: 0))
        let held = BtrxSrcTarget()
        XCTAssertEqual(0x0300, held.pick([BtrxSrcTarget.Cand(srcId: 0x0300, bestRssi: -60, readingMs: 0)], focusedSrcId: 0, reportMs: 0))
        let rivals = [
            BtrxSrcTarget.Cand(srcId: 0x0300, bestRssi: -60, readingMs: 1_000),
            BtrxSrcTarget.Cand(srcId: 0x0200, bestRssi: -57, readingMs: 1_000),
            BtrxSrcTarget.Cand(srcId: 0x0100, bestRssi: -57, readingMs: 1_000),
        ]
        XCTAssertEqual(0x0300, held.pick(rivals, focusedSrcId: 0, reportMs: 1_000))
        let later = rivals.map { BtrxSrcTarget.Cand(srcId: $0.srcId, bestRssi: $0.bestRssi, readingMs: 2_000) }
        XCTAssertEqual(0x0100, held.pick(later, focusedSrcId: 0, reportMs: 2_000))
    }

    func testFocusWinsAndTheOverlayUsesThatSameId() {
        let owner = BtrxSrcTarget()
        let loud = BtrxSrcTarget.Cand(srcId: 0x0200, bestRssi: -40, readingMs: 1_000)
        let focus = BtrxSrcTarget.Cand(srcId: 0x0100, bestRssi: -70, readingMs: 1_000)
        let id = owner.pick([loud, focus], focusedSrcId: 0x0100, reportMs: 1_000)
        XCTAssertEqual(0x0100, id)
        let report = BtrxRc37Wire.SrcReport(rseq: 1, tMs: 1_000, flags: BtrxRc37Wire.fAttOk, rollX2: 0, pitchX2: 0, yawX10: nil,
                                            attAge: 1, muteCount: 0, unsent: 0, lost: 0, records: [
                                                BtrxRc37Wire.SrcRecord(srcId: 0x0200, rssiPort: -40, rssiStbd: -42, age: 1),
                                                BtrxRc37Wire.SrcRecord(srcId: 0x0100, rssiPort: -70, rssiStbd: -72, age: 1),
                                            ])
        let sample = BtrxSteerSample.fromReport(report, targetId: id)
        XCTAssertEqual(id, sample.srcId)
        let rig = Rig()
        rig.model.enginePicksTarget = true
        rig.model.onFrame(rig.srcFrame(report), meta: rig.meta())
        XCTAssertNil(rig.model.snapshot().steerOverlay)
        rig.model.onSrcSample(sample, report, arrivalMs: rig.now)
        XCTAssertEqual(0x0100, rig.model.snapshot().steerOverlay?.srcId)
        rig.model.onFrame(rig.srcFrame(report), meta: rig.meta())
        XCTAssertEqual(0x0100, rig.model.snapshot().steerOverlay?.srcId)
    }

    func testFingerprintLinkSendsThePodOpTheOldIdHad() throws {
        let book = BtrxSignalBook()
        book.noteDecision(0x0100, BtrxSignalBook.Decision(muted: true, ignored: true, own: false))
        _ = book.onNewSignal(signal(0x0100, 1), nowMs: 0)
        let muted = try XCTUnwrap(book.onNewSignal(signal(0x0200, 2), nowMs: 0).links.first)
        XCTAssertEqual(0x0100, muted.oldId)
        XCTAssertEqual([P.MUTE_ADD], muted.decision.wireOps())
        let ownBook = BtrxSignalBook()
        ownBook.noteDecision(0x0100, BtrxSignalBook.Decision(muted: false, ignored: false, own: true))
        _ = ownBook.onNewSignal(signal(0x0100, 1), nowMs: 0)
        let own = try XCTUnwrap(ownBook.onNewSignal(signal(0x0200, 2), nowMs: 0).links.first)
        XCTAssertEqual([P.MUTE_IGNORE], own.decision.wireOps())
        let ignoreBook = BtrxSignalBook()
        ignoreBook.noteDecision(0x0100, BtrxSignalBook.Decision(muted: false, ignored: true, own: false))
        _ = ignoreBook.onNewSignal(signal(0x0100, 1), nowMs: 0)
        let ignored = try XCTUnwrap(ignoreBook.onNewSignal(signal(0x0200, 2), nowMs: 0).links.first)
        XCTAssertTrue(ignored.decision.wireOps().isEmpty)
        XCTAssertTrue(ignored.decision.ignored)

        let rig = Rig()
        rig.model.carryDeviceLink(op: P.MUTE_ADD, srcId: 0x0200)
        let add = try P.decodeFrame(rig.sent.last!.1)
        XCTAssertEqual(P.STEER_MUTE, add.type)
        XCTAssertEqual("010002", P.hex(add.payload))
        rig.now += BtrxMuteAckTrack.retryMs
        rig.model.onFrame(rig.srcFrame(BtrxRc37Wire.SrcReport(rseq: 1, tMs: 5_000, flags: 0, rollX2: 0, pitchX2: 0, yawX10: nil,
                                                              attAge: 255, muteCount: 0, unsent: 0, lost: 0, records: [])), meta: rig.meta())
        let resent = rig.sent.compactMap { try? P.decodeFrame($0.1) }.filter { $0.type == P.STEER_MUTE }
        XCTAssertEqual(2, resent.count)
        XCTAssertEqual("010002", P.hex(resent[1].payload))

        rig.sent.removeAll()
        rig.model.carryDeviceLink(op: P.MUTE_IGNORE, srcId: 0x0300)
        let op3 = try P.decodeFrame(rig.sent[0].1)
        XCTAssertEqual(P.STEER_MUTE, op3.type)
        XCTAssertEqual(P.MUTE_IGNORE, try P.parseSteerMute(op3.payload).op)
        XCTAssertEqual(0x0300, try P.parseSteerMute(op3.payload).srcId)
        rig.sent.removeAll()
        rig.model.carryDeviceLink(op: P.MUTE_IGNORE, srcId: 0x0300)
        XCTAssertTrue(rig.sent.isEmpty)
    }

    func testTargetHoldsThenYieldsToALouderSource() {
        let t = BtrxSrcTarget()
        let a = BtrxSrcTarget.Cand(srcId: 1, bestRssi: -60, readingMs: 0)
        XCTAssertEqual(1, t.pick([a], focusedSrcId: 0, reportMs: 0))
        let louder = BtrxSrcTarget.Cand(srcId: 2, bestRssi: -50, readingMs: 1000)
        XCTAssertEqual(1, t.pick([a, louder], focusedSrcId: 0, reportMs: 1000))
        let a2 = BtrxSrcTarget.Cand(srcId: 1, bestRssi: -60, readingMs: 2000)
        let louder2 = BtrxSrcTarget.Cand(srcId: 2, bestRssi: -50, readingMs: 2000)
        XCTAssertEqual(2, t.pick([a2, louder2], focusedSrcId: 0, reportMs: 2000))
    }

    func testMuteAckSuccessAndEviction() {
        let m = BtrxMuteAckTrack()
        m.noteSend(op: P.MUTE_ADD, srcId: 0x1234, nowMs: 0)
        let line = m.onAck(BtrxRc37Wire.MuteAck(op: P.MUTE_ADD, srcId: 0x1234, result: 0, evicted: 0x42, muteCount: 1))
        XCTAssertTrue(line?.contains("evicted") == true)
        XCTAssertTrue(m.heldIds().contains(0x1234))
        XCTAssertFalse(m.heldIds().contains(0x42))
    }

    func testHealthCableFields() throws {
        var p = [UInt8](repeating: 0, count: 70)
        p[63] = 0x03
        p[64] = 3
        p[65] = 12
        p[69] = UInt8(P.uartPodAFast | P.uartPodBFast | P.uartPortStatFresh)
        let h = try P.parseHealth(p)
        XCTAssertEqual(0x03, h.gattqState)
        XCTAssertEqual(3, h.gattqAttempts)
        XCTAssertEqual(12, h.portScanLostPerS)
        XCTAssertEqual(0, h.portUartLostPerS)
        let lines = try XCTUnwrap(BtrxDeskPodText.cableLines(h))
        XCTAssertEqual("Pod cable: 0 fallbacks, 0 frames lost/s", lines[0])
        XCTAssertEqual("Pod B scan lost: 12/s", lines[1])
        XCTAssertEqual("portScanLost=12/s cableLost=0/s fallbacks=0,fresh", BtrxFrameLog.cableLog(h.portScanLostPerS, 0, h.uartState))
        XCTAssertNil(h.imuCal)

        var stale = p
        stale[67] = 5
        stale[69] = 0x04
        let hs = try P.parseHealth(stale)
        XCTAssertEqual("Pod cable: no data, 2 fallbacks, 5 frames lost/s", try XCTUnwrap(BtrxDeskPodText.cableLines(hs))[0])
        XCTAssertEqual("portScanLost=12/s cableLost=5/s fallbacks=2,no-data,stale", BtrxFrameLog.cableLog(hs.portScanLostPerS, 5, hs.uartState))
    }

    func testHealthAcceptsSixtyNineBytesAndShorter() throws {
        var p69 = [UInt8](repeating: 0, count: 69)
        p69[63] = 0x03
        p69[64] = 4
        p69[65] = 7
        p69[67] = 0x34
        p69[68] = 0x12
        let h = try P.parseHealth(p69)
        XCTAssertEqual(0x03, h.gattqState)
        XCTAssertEqual(4, h.gattqAttempts)
        XCTAssertEqual(7, h.portScanLostPerS)
        XCTAssertEqual(0x1234, h.portUartLostPerS)
        XCTAssertNil(h.uartState)
        XCTAssertNil(h.imuCal)
        XCTAssertFalse(P.healthPortScanStale(p69))
        let lines = try XCTUnwrap(BtrxDeskPodText.cableLines(h))
        XCTAssertEqual("Pod cable: 4660 frames lost/s", lines[0])
        XCTAssertEqual("Pod B scan lost: 7/s", lines[1])
        let cable = BtrxFrameLog.cableLog(h.portScanLostPerS, h.portUartLostPerS ?? 0, h.uartState)
        XCTAssertEqual("portScanLost=7/s cableLost=4660/s", cable)
        XCTAssertFalse(cable.contains("baud"))
        XCTAssertFalse(cable.contains("uart="))
        XCTAssertFalse(cable.contains("unknown"))
        XCTAssertTrue(try BtrxFrameLog.describe(P.HEALTH, p69).contains(cable))

        var stale = [UInt8](repeating: 0, count: 69)
        stale[65] = 0xFF
        stale[66] = 0xFF
        stale[67] = 2
        let hs = try P.parseHealth(stale)
        XCTAssertNil(hs.portScanLostPerS)
        XCTAssertEqual(2, hs.portUartLostPerS)
        XCTAssertNil(hs.uartState)
        XCTAssertTrue(P.healthPortScanStale(stale))
        XCTAssertEqual("Pod B scan lost: no data", try XCTUnwrap(BtrxDeskPodText.cableLines(hs))[1])

        var shorter = [UInt8](repeating: 0, count: 68)
        shorter[63] = 0x03
        shorter[67] = 9
        let s = try P.parseHealth(shorter)
        XCTAssertEqual(P.HealthImuCal(cal: 0, flags: 0, hdgQ: 0), s.imuCal)
        XCTAssertNil(s.gattqState)
        XCTAssertNil(s.gattqAttempts)
        XCTAssertNil(s.portScanLostPerS)
        XCTAssertNil(s.portUartLostPerS)
        XCTAssertNil(s.uartState)
        XCTAssertNil(BtrxDeskPodText.cableLines(s))
        XCTAssertFalse(try BtrxFrameLog.describe(P.HEALTH, shorter).contains("cableLost"))
    }

    func testHealthSeventyByteZeroTailIsNotBno() throws {
        var zeros = [UInt8](repeating: 0, count: 70)
        zeros[63] = 0x03
        zeros[64] = 3
        zeros[65] = 12
        zeros[67] = 1
        zeros[69] = 0x21
        let z = try P.parseHealth(zeros)
        XCTAssertNil(z.imuCal)
        XCTAssertEqual(0x03, z.gattqState)
        XCTAssertEqual(3, z.gattqAttempts)
        XCTAssertEqual(12, z.portScanLostPerS)
        XCTAssertEqual(1, z.portUartLostPerS)
        XCTAssertEqual(0x21, z.uartState)
        let imu = BtrxImuCal()
        imu.onHealth(z.imuCal, nowMs: 1_000)
        XCTAssertFalse(imu.sawBno055())
        let compass = imu.view(nowMs: 1_000).compass
        XCTAssertNil(compass.calStatus)
        XCTAssertNil(compass.hdgQ)
        XCTAssertNil(BtrxImuCal.hdgLine(compass.hdgQ, compass.trusted))

        var kept = [UInt8](repeating: 0, count: 70)
        kept[60] = 0xFF
        kept[61] = 0x3D
        kept[62] = 3
        kept[63] = 0x01
        kept[64] = 2
        let k = try P.parseHealth(kept)
        XCTAssertEqual(P.HealthImuCal(cal: 0xFF, flags: 0x3D, hdgQ: 3), k.imuCal)
        XCTAssertEqual(1, k.gattqState)
        XCTAssertEqual(2, k.gattqAttempts)
        XCTAssertEqual(0, k.portScanLostPerS)
        XCTAssertEqual(0, k.portUartLostPerS)
        XCTAssertEqual(0, k.uartState)

        var sixtyFive = [UInt8](repeating: 0, count: 65)
        sixtyFive[60] = 0xFF
        sixtyFive[63] = 0x03
        sixtyFive[64] = 9
        let s65 = try P.parseHealth(sixtyFive)
        XCTAssertEqual(P.HealthImuCal(cal: 0xFF, flags: 0, hdgQ: 0), s65.imuCal)
        XCTAssertNil(s65.gattqState)
        XCTAssertNil(s65.gattqAttempts)
        XCTAssertNil(s65.portScanLostPerS)
        XCTAssertNil(s65.portUartLostPerS)
        XCTAssertNil(s65.uartState)

        XCTAssertEqual(P.HealthImuCal(cal: 0, flags: 0, hdgQ: 0), try P.parseHealth([UInt8](repeating: 0, count: 63)).imuCal)

        var sixty = [UInt8](repeating: 0, count: 60)
        sixty[59] = 0x03
        let s60 = try P.parseHealth(sixty)
        XCTAssertEqual(0x03, s60.keyState)
        XCTAssertNil(s60.imuCal)
        XCTAssertNil(s60.gattqState)
        XCTAssertNil(s60.gattqAttempts)
        XCTAssertNil(s60.portScanLostPerS)
        XCTAssertNil(s60.portUartLostPerS)
        XCTAssertNil(s60.uartState)
    }

    private func signal(_ id: Int, _ mac0: Int) -> BtrxRc37Wire.NewSignal {
        BtrxRc37Wire.NewSignal(entries: [
            BtrxRc37Wire.NewSignalEntry(srcId: id, addrType: 1, pdu: 0, coded: false, full: true,
                                        mac: [UInt8(mac0), 0, 0, 0, 0, 1], infoHash: 1,
                                        adv: nil, rsp: nil, devInfoStatus: nil,
                                        manufacturer: "Acme", model: "Pod", serial: "SN1", firmware: nil, hardware: nil,
                                        hasDevInfoTags: true),
        ], badTags: 0)
    }

    private final class ClockBox { var now: Int64 = 10_000 }

    private final class SentBox { var sent: [(UInt32, [UInt8], Int)] = [] }

    private final class Rig {
        let clock: ClockBox
        var now: Int64 {
            get { clock.now }
            set { clock.now = newValue }
        }
        let sentBox: SentBox
        var sent: [(UInt32, [UInt8], Int)] {
            get { sentBox.sent }
            set { sentBox.sent = newValue }
        }
        let node: UInt32 = 0x0189_68BE
        let podId: UInt32 = 0x45D3_5AF0
        let model: BtrxDeskPodModel
        let sender: CapturingSender

        init() {
            let box = ClockBox()
            let sentBox = SentBox()
            let sender = CapturingSender(sent: sentBox)
            clock = box
            self.sentBox = sentBox
            self.sender = sender
            model = BtrxDeskPodModel(log: BtrxTestLogger(), clock: { box.now })
            model.attach(sender)
            model.setLink(BtrxDeskPodModel.LinkStatus(kind: .bluetooth, phase: .ready))
            model.onConfigured(localNode: 0x66C8_42CA)
            model.restorePairedPod(BtrxDeskPodModel.PairedPod(node: node, podId: podId, devA: 0x4C8C_125B, devB: 0x351C_2971))
            var health = [UInt8](repeating: 0, count: 44)
            P.putU32(&health, 0, 500)
            health[4] = 0x11
            health[5] = 0x01
            health[6] = UInt8(P.roleStarboard)
            model.onFrame(try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: 1, podId: podId, payload: health)), meta: meta())
            // The Desk Pod lists the pod as paired (state 1); only then is the saved hint adopted.
            var k = [UInt8](repeating: 0, count: 12 + 11)
            k[0] = 1; k[2] = 6; k[11] = 1
            P.putU32(&k, 12, node)
            k[16] = 1
            k[22] = 1
            model.onFrame(try! P.decodeFrame(P.encodeFrame(P.POD_KEYS, seq: 2, payload: k)),
                          meta: BtrxRadioMeta(fromNode: 0x66C8_42CA, toNode: 0x66C8_42CA, rxRssi: -45, rxSnr: 9.5, arrivalMs: now, backlog: false))
            sent.removeAll()
        }

        func meta() -> BtrxRadioMeta {
            BtrxRadioMeta(fromNode: node, toNode: 0xFFFF_FFFF, rxRssi: -45, rxSnr: 9.5, arrivalMs: now, backlog: false)
        }

        func healthFrame(uptime: UInt32) -> BtrxProtocol.Frame {
            var health = [UInt8](repeating: 0, count: 44)
            P.putU32(&health, 0, uptime)
            health[4] = 0x11
            health[5] = 0x01
            health[6] = UInt8(P.roleStarboard)
            return try! P.decodeFrame(P.encodeFrame(P.HEALTH, seq: 1, podId: podId, payload: health))
        }

        func srcFrame(_ st: BtrxRc37Wire.SrcReport) -> BtrxProtocol.Frame {
            var p = [UInt8](repeating: 0, count: 14 + st.records.count * 6)
            p[0] = UInt8(st.rseq & 0xFF)
            P.putU32(&p, 1, UInt32(truncatingIfNeeded: st.tMs))
            p[5] = UInt8(st.flags & 0xFF)
            p[6] = UInt8(bitPattern: Int8(truncatingIfNeeded: st.rollX2))
            p[7] = UInt8(bitPattern: Int8(truncatingIfNeeded: st.pitchX2))
            let yaw = st.yawX10 ?? BtrxRc37Wire.yawNone
            p[8] = UInt8(yaw & 0xFF)
            p[9] = UInt8((yaw >> 8) & 0xFF)
            p[10] = UInt8(st.attAge & 0xFF)
            p[11] = UInt8(st.muteCount & 0xFF)
            for (i, r) in st.records.enumerated() {
                let o = 14 + i * 6
                p[o] = UInt8(r.srcId & 0xFF)
                p[o + 1] = UInt8((r.srcId >> 8) & 0xFF)
                p[o + 2] = UInt8(bitPattern: Int8(truncatingIfNeeded: r.rssiPort ?? BtrxRc37Wire.rssiNone))
                p[o + 3] = UInt8(bitPattern: Int8(truncatingIfNeeded: r.rssiStbd ?? BtrxRc37Wire.rssiNone))
                p[o + 4] = UInt8(r.age & 0xFF)
                p[o + 5] = UInt8(BtrxRc37Wire.counts(nPort: r.nPort, nStbd: r.nStbd))
            }
            return try! P.decodeFrame(P.encodeFrame(P.SRC_REPORT, seq: 2, podId: podId, payload: p))
        }
    }

    private final class CapturingSender: BtrxFrameSender {
        var isReady = true
        var seq = 0
        let sent: SentBox
        init(sent: SentBox) { self.sent = sent }
        func nextSeq() -> Int { seq += 1; return seq }
        func sendFrame(to: UInt32, frame: [UInt8], channel: Int) { sent.sent.append((to, frame, channel)) }
    }
}
