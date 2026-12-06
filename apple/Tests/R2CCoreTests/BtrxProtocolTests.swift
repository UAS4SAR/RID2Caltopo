import XCTest
@testable import R2CCore

/// Swift copy of Android's BtrxProtocolTest.kt: vectors from the btrx brief (section 5.3,
/// checked with protocol.py) and firmware/tools/r2c_sim/test_protocol.py.
final class BtrxProtocolTests: XCTestCase {
    typealias P = BtrxProtocol

    static let examples: [(String, String)] = [
        ("ROLE_GET", "b7520120010000000000005830"),
        ("DESK_PAIR", "b75201152500000000000401013c0090ff"),
        ("PAIR_REQ", "b7520110ee00000000001b000000005b128c4c71291c3500010001010201570b73e9475dfe3fbd48"),
        ("PAIR_CONFIRM", "b75201110600000000003d00000000570b73e9475dfe3f02010100000000000000000000000000000000" +
            "0000000000000000000000000000000000000000000000000000000000005f98"),
        ("PAIR_ACK", "b7520112f900000000020401010000e857"),
        ("TIME_PING", "b75201300200000000001001007856341200000000000000000000fa86"),
        ("START", "b75201400300000000000907000000000000000076b1"),
        ("DETECT", "b7520170c9000000000028aa70050004fa010002000152030c66554433221185b9c0094c005a0300044c00100500000000000090c5"),
        ("HEALTH", "b7520180af00000000001e4c010000000102020140000000011805000600e20c000000000000020001d190"),
        ("HELLO", "b752010101d4c3b2a1000c425452580102000144332211ccbb"),
    ]
    static func example(_ name: String) -> [UInt8] { P.fromHex(examples.first { $0.0 == name }!.1) }
    static let pairConfirmFirmware = "b75201110309000000003d" + "0900000001020304050607080201010110" +
        "abababababababababababababababab" + "00000000000000000000000000000000" + "627472780000000000000000" + "74fe"
    static let pairConfirmPodId = "b752011107f05ad345003df05ad345570b73e9475dfe3f0201010000000000000000000000000000" +
        "00000000000000000000000000000000000000000000000000000000000000009498"

    private func rejection(_ buf: [UInt8], file: StaticString = #filePath, line: UInt = #line) -> P.Rejection? {
        do { _ = try P.decodeFrame(buf); XCTFail("frame was accepted: \(P.hex(buf))", file: file, line: line); return nil } catch let e as P.FrameError { return e.reason } catch { return nil }
    }

    func testCrc16CcittFalseCheckValue() {
        XCTAssertEqual(0x29B1, P.crc16(Array("123456789".utf8)))
    }

    func testAllBriefExamplesDecodeAndReEncode() throws {
        for (name, hex) in Self.examples {
            let f = try P.decodeFrame(P.fromHex(hex))
            XCTAssertEqual(1, f.version, name)
            XCTAssertEqual(name, f.typeName)
            if name != "HELLO" { XCTAssertEqual(0, f.podId, name) }
            XCTAssertEqual(hex, P.hex(P.encodeFrame(f.type, seq: f.seq, podId: f.podId, flags: f.flags, payload: f.payload)), name)
        }
    }

    func testRoleGetEncodesToTheBriefExample() {
        XCTAssertEqual(P.hex(Self.example("ROLE_GET")), P.hex(P.roleGetFrame(seq: 1)))
    }

    func testAnyOneByteChangeIsRejected() {
        for (name, hex) in Self.examples {
            let good = P.fromHex(hex)
            for i in good.indices {
                var bad = good
                bad[i] ^= 0x01
                guard let reason = rejection(bad) else { continue }
                let allowed: Set<P.Rejection>
                switch i {
                case 0, 1: allowed = [.BAD_PREAMBLE]
                case 2: allowed = [.UNSUPPORTED_VERSION]
                case 10: allowed = [.CRC_MISMATCH, .TRUNCATED]
                default: allowed = [.CRC_MISMATCH]
                }
                XCTAssertTrue(allowed.contains(reason), "\(name) byte \(i) -> \(reason)")
            }
        }
    }

    func testVersionTwoIsRefusedEvenWithAValidCrc() {
        var frame = Self.example("DETECT")
        frame[2] = 2
        let len = Int(frame[10])
        let crc = P.crc16(frame, from: 2, to: 11 + len)
        frame[11 + len] = UInt8(crc & 0xFF); frame[12 + len] = UInt8(crc >> 8)
        do { _ = try P.decodeFrame(frame); XCTFail("version 2 accepted") } catch let e as P.FrameError {
            XCTAssertEqual(.UNSUPPORTED_VERSION, e.reason)
            XCTAssertEqual(2, e.version)
        } catch { XCTFail("\(error)") }
    }

    func testShortAndTruncatedFramesAreRejected() {
        XCTAssertEqual(.TOO_SHORT, rejection(P.fromHex("b75201200100000000")))
        let detect = Self.example("DETECT")
        XCTAssertEqual(.TRUNCATED, rejection(Array(detect.dropLast())))
        var tooLong = Self.example("ROLE_GET")
        tooLong[10] = 221
        XCTAssertEqual(.LENGTH_TOO_LARGE, rejection(tooLong))
    }

    func testPayloadExamples() throws {
        XCTAssertEqual(P.DeskPair(open: 1, source: 1, secondsLeft: 60), try P.parseDeskPair(try P.decodeFrame(Self.example("DESK_PAIR")).payload))
        let r = try P.parsePairReq(try P.decodeFrame(Self.example("PAIR_REQ")).payload)
        XCTAssertEqual(0x4C8C_125B, r.devA)
        XCTAssertEqual(0x351C_2971, r.devB)
        XCTAssertEqual(1, r.imuOk)
        XCTAssertEqual(P.roleStarboard, r.roleA)
        XCTAssertEqual(P.rolePort, r.roleB)
        XCTAssertEqual("570b73e9475dfe3f", P.hex(r.nonce))
        let ackFrame = try P.decodeFrame(Self.example("PAIR_ACK"))
        XCTAssertEqual(P.F_IS_ACK, ackFrame.flags)
        XCTAssertEqual(P.PairAck(aOk: 1, bOk: 1, flags: 0), try P.parsePairAck(ackFrame.payload))
        let t = try P.parseTime(try P.decodeFrame(Self.example("TIME_PING")).payload)
        XCTAssertEqual(0x1234_5678, t.t1)
        let hello = try P.decodeFrame(Self.example("HELLO"))
        XCTAssertEqual(0xA1B2_C3D4, hello.podId)
    }

    func testDetectExampleMatchesTheBrief() throws {
        let d = try P.parseDetect(try P.decodeFrame(Self.example("DETECT")).payload)
        XCTAssertEqual(356_522, d.windowEndMs)
        XCTAssertEqual(2.0, Double(d.rollX2) / 2)
        XCTAssertEqual(-3.0, Double(d.pitchX2) / 2)
        XCTAssertTrue(d.imuOk)
        XCTAssertFalse(d.tilted)
        let r = d.records[0]
        XCTAssertEqual("11:22:33:44:55:66", r.address)
        XCTAssertEqual("5566", r.addressTail)
        XCTAssertEqual(1, r.addressType)
        XCTAssertEqual(1, r.deviceClass)
        XCTAssertTrue(r.hasManufacturerData)
        XCTAssertEqual(-71, r.rssiPort)
        XCTAssertEqual(-64, r.rssiStbd)
        XCTAssertEqual(9, r.hits)
        XCTAssertEqual(850, r.ageMs)
        XCTAssertEqual(0x004C, r.companyId)
        // mfg raw, as on the wire (the brief's example is being regenerated in btrx PR #15).
        XCTAssertEqual(4, r.mfgLen)
        XCTAssertEqual("4c001005", P.hex(r.mfg))
        XCTAssertFalse(r.isRemoteID)
    }

    func testHealthExampleAndFirmwarePayloads() throws {
        let h = try P.parseHealth(try P.decodeFrame(Self.example("HEALTH")).payload)
        XCTAssertEqual(332, h.uptimeS)
        XCTAssertEqual(0x0100, h.buildHash)
        XCTAssertEqual(P.roleStarboard, h.role)
        XCTAssertEqual(1, h.confirmed)
        XCTAssertEqual(P.FLAG_SCANNING, h.flags)
        XCTAssertEqual(24, h.dieTempC)
        XCTAssertEqual(-30, h.loraRssi)
        XCTAssertEqual(12, h.loraSnr)
        XCTAssertEqual(1, h.scanning)
        let fw = try P.parseHealth(P.fromHex("0a00000000010300000000ffff00fc000000000000ecffffff0000000001"))
        XCTAssertEqual(P.roleDeskPod, fw.role)
        XCTAssertEqual(0xFFFF, fw.bLinkAgeS)
        XCTAssertEqual(-4, fw.dieTempC)
        XCTAssertEqual(-20, fw.clockOffsetMs)
        let role = try P.parseRoleReport(P.fromHex("020200080000015b128c4c71291c35000000000000"))
        XCTAssertEqual(P.roleStarboard, role.role)
        XCTAssertEqual(P.FLAG_TX_INHIBIT, role.flags)
        XCTAssertEqual(0x0100, role.buildHash)
        XCTAssertEqual(0x4C8C_125B, role.devId)
        let ack = try P.parseCtrlAck(P.fromHex("4001010300000004000000"))
        XCTAssertEqual(P.START, ack.ackedType)
        XCTAssertEqual(3, ack.sessionId)
        XCTAssertEqual(P.PairAck(aOk: 1, bOk: 0, flags: P.FLAG_PAIRING), try P.parsePairAck(P.fromHex("01001000")))
    }

    func testPayloadErrors() {
        XCTAssertThrowsError(try P.parseDeskPair([1, 1, 60]))
        var p = [UInt8](repeating: 0, count: 11)
        p[10] = 8
        XCTAssertThrowsError(try P.parseDetect(p))
    }

    func testFrameLogNeverPrintsTheFullAddress() throws {
        let line = BtrxFrameLog.format(try P.decodeFrame(Self.example("DETECT")))
        XCTAssertTrue(line.hasPrefix("DETECT seq=201 pod=00000000"), line)
        XCTAssertTrue(line.contains("..5566"), line)
        XCTAssertFalse(line.contains("11:22:33"))
        XCTAssertFalse(line.contains("112233"))
    }

    // MARK: PAIR_CONFIRM and pod_id

    func testPairConfirmEncodesToTheBriefExample() {
        XCTAssertEqual(P.hex(Self.example("PAIR_CONFIRM")), P.hex(P.pairConfirmFrame(seq: 6, podId: 0, nonce: P.fromHex("570b73e9475dfe3f"))))
    }

    func testPairConfirmWithAssignedPodIdMatchesProtocolPy() {
        XCTAssertEqual(Self.pairConfirmPodId, P.hex(P.pairConfirmFrame(seq: 7, podId: 0x45D3_5AF0, nonce: P.fromHex("570b73e9475dfe3f"))))
    }

    func testPairConfirmPayloadReproducesTheFirmwareVector() throws {
        let f = try P.decodeFrame(P.fromHex(Self.pairConfirmFirmware))
        XCTAssertEqual(3, f.seq)
        XCTAssertEqual(9, f.podId)
        let payload = P.pairConfirmPayload(podId: 9, nonce: P.fromHex("0102030405060708"), roleA: 2, roleB: 1, confirm: 1,
                                           channel: 1, psk: [UInt8](repeating: 0xAB, count: 16), name: "btrx")
        XCTAssertEqual(P.hex(f.payload), P.hex(payload))
    }

    func testPodIdIsFnv1aOfDevAAndNeverZero() {
        XCTAssertEqual(0x45D3_5AF0, P.podId(forDevA: 0x4C8C_125B))
        XCTAssertEqual(0xEBEE_7337, P.podId(forDevA: 2))
        XCTAssertEqual(0x4B95_F515, P.podId(forDevA: 0))
        for d: UInt32 in [0, 1, 0xFFFF_FFFF, 0x0189_68BE] { XCTAssertNotEqual(0, P.podId(forDevA: d)) }
    }

    // MARK: steering (firmware 0x0101; vectors from test_protocol.py)

    static let steerPayload = "0703040302014101efbec3bac603044c000102aa0000000055fa04"
    static let steerFrame = "b75201730134120000001b0703040302014101efbec3bac603044c000102aa0000000055fa04378f"
    static let steerMuteFrame = "b7520174020000000000030102017c69"

    func testSteerFrameFromFirmwareDecodes() throws {
        let f = try P.decodeFrame(P.fromHex(Self.steerFrame))
        XCTAssertEqual(P.STEER, f.type)
        XCTAssertEqual(1, f.seq)
        XCTAssertEqual(0x1234, f.podId)
        XCTAssertEqual(27, f.payload.count)
        let s = try P.parseSteer(f.payload)
        XCTAssertEqual(7, s.steerSeq)
        XCTAssertEqual(P.STEER_F_TARGET | P.STEER_F_NEW, s.flags)
        XCTAssertTrue(s.target && s.newSource && !s.gated && !s.muted && !s.imuOk && !s.linked)
        XCTAssertEqual(0x0102_0304, s.windowEndMs)
        XCTAssertEqual(321, s.ageMs)
        XCTAssertEqual(0xBEEF, s.srcId)
        XCTAssertEqual(-61, s.rssiPort)
        XCTAssertEqual(-70, s.rssiStbd)
        XCTAssertEqual(-58, s.peakRssi)
        XCTAssertEqual(3, s.hitsPort)
        XCTAssertEqual(4, s.hitsStbd)
        XCTAssertEqual(0x004C, s.companyId)
        XCTAssertEqual(P.DEV_PHONE, s.devClass)
        XCTAssertEqual(2, s.addrType)
        XCTAssertEqual("aa0000000055", P.hex(s.macLsbFirst))
        XCTAssertEqual("00AA", s.addressTail)
        XCTAssertEqual(-6, s.rollX2)
        XCTAssertEqual(4, s.pitchX2)
    }

    func testSteerEncodesToTheFirmwareVector() throws {
        let s = try P.parseSteer(P.fromHex(Self.steerPayload))
        XCTAssertEqual(Self.steerPayload, P.hex(P.steerPayload(s)))
        XCTAssertEqual(Self.steerFrame, P.hex(P.encodeFrame(P.STEER, seq: 1, podId: 0x1234, payload: P.steerPayload(s))))
    }

    func testSteerWithNoTargetIsAllNotHeard() throws {
        // pack_steer(1, 0, 5000, 0, 0, -128, -128, -128, 0, 0, 0, 0, 0, bytes(6)), roll/pitch 0
        let payload = P.fromHex("010088130000000000008080800000000000000000000000000000")
        let s = try P.parseSteer(payload)
        XCTAssertFalse(s.target)
        XCTAssertEqual(5000, s.windowEndMs)
        XCTAssertEqual(0, s.srcId)
        XCTAssertFalse(s.portHeard || s.stbdHeard)
        XCTAssertEqual(-128, s.peakRssi)
        XCTAssertEqual(P.hex(payload), P.hex(P.steerPayload(s)))
    }

    func testSteerMuteFrameMatchesTheFirmwareVector() throws {
        XCTAssertEqual(Self.steerMuteFrame, P.hex(P.steerMuteFrame(seq: 2, podId: 0, op: P.MUTE_ADD, srcId: 0x0102)))
        let f = try P.decodeFrame(P.fromHex(Self.steerMuteFrame))
        XCTAssertEqual(P.STEER_MUTE, f.type)
        XCTAssertEqual(P.SteerMute(op: P.MUTE_ADD, srcId: 0x0102), try P.parseSteerMute(f.payload))
    }

    func testSteerMuteCommandBytes() throws {
        XCTAssertEqual("000000", P.hex(P.steerMutePayload(op: P.MUTE_CLEAR, srcId: 0)))
        XCTAssertEqual("01efbe", P.hex(P.steerMutePayload(op: P.MUTE_ADD, srcId: 0xBEEF)))
        XCTAssertEqual("020700", P.hex(P.steerMutePayload(op: P.MUTE_REMOVE, srcId: 7)))
        let f = try P.decodeFrame(P.steerMuteFrame(seq: 9, podId: 0x45D3_5AF0, op: P.MUTE_CLEAR))
        XCTAssertEqual(0x45D3_5AF0, f.podId)
        XCTAssertEqual(0, f.flags)
        XCTAssertEqual("000000", P.hex(f.payload))
    }

    func testSteerTooShortIsAPayloadError() {
        XCTAssertThrowsError(try P.parseSteer([UInt8](repeating: 0, count: 26))) { XCTAssertTrue($0 is P.PayloadError) }
    }

    func testSteerFrameLogLine() throws {
        let line = BtrxFrameLog.format(try P.decodeFrame(P.fromHex(Self.steerFrame)))
        XCTAssertTrue(line.hasPrefix("STEER seq=1"), line)
        XCTAssertTrue(line.contains("steer_seq=7 steer_flags=target,new src=48879 kind=phone cid=0x004c rssi_port=-61 rssi_stbd=-70 peak=-58 hits_port=3 hits_stbd=4 age_ms=321 [..00AA] addr_type=2"), line)
        XCTAssertTrue(line.hasSuffix("window_end_ms=16909060 roll_x2=-6 pitch_x2=4"), line)
        let mute = BtrxFrameLog.format(try P.decodeFrame(P.fromHex(Self.steerMuteFrame)))
        XCTAssertTrue(mute.hasSuffix("op=add src=258"), mute)
    }

    // MARK: IMU_CAL / IMU_CAL_ACK (firmware 0x0102; protocol.py test vectors)

    static let imuCalFrame = "b75201750300000000000202071644"
    static let imuCalAckPayload = "0207000528ff2801010c00fbff0300"

    func testImuCalFrameMatchesTheFirmwareVector() throws {
        XCTAssertEqual(Self.imuCalFrame, P.hex(P.imuCalFrame(seq: 3, podId: 0, op: P.IMUCAL_OP_STBD, tag: 7)))
        let f = try P.decodeFrame(P.fromHex(Self.imuCalFrame))
        XCTAssertEqual(P.IMU_CAL, f.type)
        XCTAssertEqual(P.ImuCal(op: P.IMUCAL_OP_STBD, tag: 7), try P.parseImuCal(f.payload))
        let g = try P.decodeFrame(P.imuCalFrame(seq: 9, podId: 0x45D3_5AF0, op: P.IMUCAL_OP_LEVEL, tag: 255))
        XCTAssertEqual(0x45D3_5AF0, g.podId)
        XCTAssertEqual(0, g.flags)
        XCTAssertEqual("01ff", P.hex(g.payload))
        XCTAssertEqual("0001", P.hex(P.imuCalPayload(op: P.IMUCAL_OP_CLEAR, tag: 1)))
        XCTAssertEqual("0302", P.hex(P.imuCalPayload(op: P.IMUCAL_OP_QUERY, tag: 2)))
    }

    func testImuCalAckRoundTripsTheFirmwareVector() throws {
        let a = try P.parseImuCalAck(P.fromHex(Self.imuCalAckPayload))
        XCTAssertEqual(P.ImuCalAck(op: 2, tag: 7, status: 0, flags: 5, rollX2: 40, pitchX2: -1, tiltX2: 40, face: 1, yPoints: 1, gyroBiasX10: [12, -5, 3]), a)
        XCTAssertTrue(a.calibrated); XCTAssertFalse(a.levelHeld); XCTAssertTrue(a.imuOk)
        XCTAssertEqual("down", P.imuFaceName(a.face)); XCTAssertEqual("aft", P.imuYName(a.yPoints))
        XCTAssertEqual(Self.imuCalAckPayload, P.hex(P.imuCalAckPayload(a)))
        let unknown = P.ImuCalAck(op: 3, tag: 255, status: 9, flags: 0x06, rollX2: -128, pitchX2: 127, tiltX2: 255, face: 255, yPoints: 255, gyroBiasX10: [-32768, 32767, 0])
        XCTAssertEqual(unknown, try P.parseImuCalAck(P.imuCalAckPayload(unknown)))
        XCTAssertEqual("?", P.imuFaceName(255)); XCTAssertEqual("?", P.imuYName(255))
        let frame = P.encodeFrame(P.IMU_CAL_ACK, seq: 4, podId: 0x45D3_5AF0, flags: P.F_IS_ACK, payload: P.fromHex(Self.imuCalAckPayload))
        XCTAssertEqual(a, try P.parseImuCalAck(try P.decodeFrame(frame).payload))
    }

    func testImuCalPayloadsTooShortAreRejected() {
        XCTAssertThrowsError(try P.parseImuCal([1])) { XCTAssertTrue($0 is P.PayloadError) }
        XCTAssertThrowsError(try P.parseImuCalAck([UInt8](repeating: 0, count: 14))) { XCTAssertTrue($0 is P.PayloadError) }
    }

    func testImuCalFrameLogLines() throws {
        let req = BtrxFrameLog.format(try P.decodeFrame(P.fromHex(Self.imuCalFrame)))
        XCTAssertTrue(req.hasPrefix("IMU_CAL seq=3"), req)
        XCTAssertTrue(req.hasSuffix("op=starboard tag=7"), req)
        let ack = BtrxFrameLog.format(try P.decodeFrame(P.encodeFrame(P.IMU_CAL_ACK, seq: 4, flags: P.F_IS_ACK, payload: P.fromHex(Self.imuCalAckPayload))))
        XCTAssertTrue(ack.hasSuffix("op=starboard tag=7 status=ok cal_flags=calibrated,imu roll_x2=40 pitch_x2=-1 tilt_x2=40 face=down y=aft gyro_bias_x10=12,-5,3"), ack)
    }

    func testSteerBit6IsTheSavedCalibration() throws {
        let s = try P.parseSteer(P.fromHex(Self.steerPayload))
        XCTAssertFalse(s.imuCal)
        var p = P.steerPayload(s); p[1] |= UInt8(P.STEER_F_IMU_CAL)
        let c = try P.parseSteer(p)
        XCTAssertTrue(c.imuCal)
        XCTAssertTrue(P.steerFlagNames(c.flags).contains("cal"))
    }

    func testBuildsAtOrAboveTheMinimumAreSupported() {
        // Field, Nov 16: a 0x0104 Desk Pod was flagged "not in this app's supported list".
        for b in [0x0100, 0x0101, 0x0102, 0x0103, 0x0104, 0x0105, 0x0200] {
            XCTAssertTrue(P.buildSupported(b), String(format: "0x%04x", b))
            XCTAssertEqual("supported", P.buildSupportText(b))
        }
        XCTAssertFalse(P.buildSupported(0x00FF))
        XCTAssertFalse(P.buildSupported(0))
        XCTAssertEqual("older than this app supports; update to 0x0100 or newer", P.buildSupportText(0x00FF))
    }

    func testHealthToleratesTrailingBytesFromNewerBuilds() throws {
        var h40 = [UInt8](repeating: 0, count: 40)
        P.putU32(&h40, 0, 7); h40[6] = 3; P.putU32(&h40, 30, 12); h40[39] = 0x55
        let h = try P.parseHealth(h40)
        XCTAssertEqual(h.phoneLost, 12)
        XCTAssertEqual(h.uptimeS, 7)
        XCTAssertNil(try P.parseHealth([UInt8](repeating: 0, count: 33)).phoneLost)
    }

    func testFirmware0102IsSupported() {
        XCTAssertTrue(P.buildSupported(0x0102))
        XCTAssertEqual("IMU_CAL", P.typeName(0x75))
        XCTAssertEqual("IMU_CAL_ACK", P.typeName(0x76))
    }

    func testFirmware0101IsSupported() {
        XCTAssertTrue(P.buildSupported(0x0101))
        XCTAssertTrue(P.buildSupported(0x0100))
        XCTAssertEqual("STEER", P.typeName(0x73))
        XCTAssertEqual("STEER_MUTE", P.typeName(0x74))
    }

    // MARK: build 0x0106 (same as Android's BtrxProtocolTest)

    func testHealth44FromBuild0106() throws {
        var p = [UInt8](repeating: 0, count: 44)
        P.putU32(&p, 0, 120); p[4] = 0x06; p[5] = 0x01; p[6] = UInt8(P.roleStarboard)
        P.putU32(&p, 30, 3)
        P.putU32(&p, 34, 0x0001_0004)
        p[38] = UInt8(P.pairSrcApp)
        p[39] = 0x2C; p[40] = 0x01
        p[41] = 0x10; p[42] = 0x00
        p[43] = UInt8(P.EXCL_OWN | P.EXCL_OTHER_BOARD | P.EXCL_DJI)
        let h = try P.parseHealth(p)
        XCTAssertEqual(h.buildHash, 0x0106)
        XCTAssertEqual(h.phoneLost, 3)
        XCTAssertEqual(h.ext, P.HealthExt(resetReason: 0x0001_0004, pairSource: P.pairSrcApp, nodsIgnored: 300, excludedPerS: 16, excludeFlags: 0x0B))
        XCTAssertEqual(P.resetReasonNames(0x0001_0004), "soft-reset,wake-pin")
        XCTAssertEqual(P.resetReasonNames(0), "power-on")
        XCTAssertEqual(P.resetReasonNames(0x4000_0002), "watchdog,0x40000000")
        XCTAssertEqual(P.excludeFlagNames(0x0B), "own-board,other-board,dji")
        XCTAssertEqual(P.excludeFlagNames(0x10), "dji-own")
        XCTAssertEqual(P.excludeFlagNames(0x18), "dji,dji-own")
        XCTAssertEqual(P.excludeFlagNames(0x1F), "own-board,other-board,desk-pod,dji,dji-own")
        XCTAssertEqual(P.excludeFlagNames(0x20), "0x20")
        XCTAssertEqual(P.excludeFlagNames(0x30), "dji-own,0x20")
        XCTAssertEqual(P.pairSourceName(P.pairSrcApp), "app (PAIR_OPEN)")
        XCTAssertEqual(try P.parseHealth(p + [UInt8](repeating: 0, count: 6)).ext, h.ext)
        XCTAssertNil(try P.parseHealth(Array(p[0..<34])).ext)
        XCTAssertEqual(try P.parseHealth(Array(p[0..<34])).phoneLost, 3)
        XCTAssertNil(try P.parseHealth(Array(p[0..<43])).ext)
        let line = try BtrxFrameLog.describe(P.HEALTH, p)
        XCTAssertTrue(line.contains(" phone_lost=3 reset_reason=0x10004(soft-reset,wake-pin) pair_source=app (PAIR_OPEN) nods_ignored=300 excluded_per_s=16 exclude_flags=own-board,other-board,dji"), line)
        // Desk Pod HEALTH: bytes 38-43 are always 0; only phone_lost and reset_reason are shown
        var desk = p; desk[6] = UInt8(P.roleDeskPod)
        let deskLine = try BtrxFrameLog.describe(P.HEALTH, desk)
        XCTAssertTrue(deskLine.hasSuffix(" phone_lost=3 reset_reason=0x10004(soft-reset,wake-pin)"), deskLine)
        XCTAssertFalse(deskLine.contains("pair_source"), deskLine)
        XCTAssertEqual(P.deskPairSourceName(2), "phone/USB-opened"); XCTAssertEqual(P.deskPairSourceName(3), "app-opened")
        XCTAssertTrue(try BtrxFrameLog.describe(P.DESK_PAIR, [1, 3, 60, 0]).contains("source=app-opened"))
        XCTAssertEqual(P.pairSourceName(P.pairSrcAppNod), "app and a nod (PAIR_OPEN)")
        XCTAssertTrue(P.statusFlagNames(P.FLAG_WAIT_NOD | P.FLAG_SCANNING).contains("waiting-for-nod"))
        XCTAssertEqual(BtrxDeskPodText.pairSourceText(P.pairSrcAppNod), "this app and a nod (Re-pair)")
        // The app's own DESK_PAIR request has no payload: valid in the tx log, not "payload too short".
        XCTAssertEqual(try BtrxFrameLog.describe(P.DESK_PAIR, []), "request (opens the Desk Pod pairing window)")
        XCTAssertFalse(BtrxFrameLog.format(try P.decodeFrame(P.deskPairOpenFrame(seq: 1))).contains("too short"))
        XCTAssertTrue(BtrxFrameLog.format(try P.decodeFrame(P.encodeFrame(P.DESK_PAIR, seq: 2, payload: [1, 3]))).contains("decode-error"))
        XCTAssertEqual(try BtrxFrameLog.describe(P.PAIR_OPEN, [90]), "seconds=90")
        XCTAssertEqual(try BtrxFrameLog.describe(P.PAIR_OPEN, []), "seconds=default")
    }

    func testPairOpenAndSavedIgnoreFrames() throws {
        XCTAssertEqual(P.PAIR_OPEN, 0x16)
        XCTAssertEqual(P.typeName(P.PAIR_OPEN), "PAIR_OPEN")
        XCTAssertEqual(P.pairOpenPayload(seconds: nil), [])
        XCTAssertEqual(P.pairOpenPayload(seconds: 30), [30])
        let f = try P.decodeFrame(P.pairOpenFrame(seq: 7, podId: 0x45D3_5AF0, seconds: 90))
        XCTAssertEqual(f.type, P.PAIR_OPEN); XCTAssertEqual(f.podId, 0x45D3_5AF0); XCTAssertEqual(f.payload, [90])
        XCTAssertEqual(try P.decodeFrame(P.pairOpenFrame(seq: 8, podId: 1)).payload.count, 0)
        let d = try P.decodeFrame(P.deskPairOpenFrame(seq: 9))
        XCTAssertEqual(d.type, P.DESK_PAIR); XCTAssertEqual(d.podId, 0); XCTAssertTrue(d.payload.isEmpty)
        let m = try P.decodeFrame(P.steerMuteFrame(seq: 10, podId: 1, op: P.MUTE_IGNORE, srcId: 0xF1A3))
        XCTAssertEqual(m.payload, [3, 0xA3, 0xF1])
        XCTAssertEqual(P.muteOpName(P.MUTE_IGNORE), "ignore"); XCTAssertEqual(P.muteOpName(P.MUTE_UNIGNORE), "unignore")
        XCTAssertEqual(try P.parseFilterAck(P.fromHex("010101efbe03")), P.FilterAck(version: 1, op: P.FILTER_OP_ADD, ok: 1, listCrc: 0xBEEF, stored: 3))
        XCTAssertNil(try P.parseFilterAck(P.fromHex("010101efbe03")).srcId)
        XCTAssertNil(try P.parseFilterAck(P.fromHex("010101efbe0300")).srcId, "7 bytes: no src_id")
        XCTAssertEqual(try P.parseFilterAck(P.fromHex("010200efbe03a3f1")),
                       P.FilterAck(version: 1, op: P.FILTER_OP_REMOVE, ok: 0, listCrc: 0xBEEF, stored: 3, srcId: 0xF1A3))
        XCTAssertEqual(try P.parseFilterAck(P.fromHex("010001efbe030000")).srcId, 0)
        XCTAssertEqual(try BtrxFrameLog.describe(P.FILTER_ACK, P.fromHex("010101efbe03")), "version=1 op=1 ok=1 list_crc=0xbeef stored=3")
        XCTAssertEqual(try BtrxFrameLog.describe(P.FILTER_ACK, P.fromHex("010200efbe03a3f1")), "version=1 op=2 ok=0 list_crc=0xbeef stored=3 src_id=0xf1a3")
        XCTAssertEqual(try BtrxFrameLog.describe(P.FILTER_ACK, P.fromHex("010101efbe03")), "version=1 op=1 ok=1 list_crc=0xbeef stored=3")
        XCTAssertFalse(P.savedIgnoreSupported(nil)); XCTAssertFalse(P.savedIgnoreSupported(0x0105)); XCTAssertTrue(P.savedIgnoreSupported(0x0106))
    }

    func testConfirmFramesMatchR2cSim() throws {
        // Vectors from btrx ec1d105 tools/r2c_sim/protocol.py pack_confirm_req / pack_confirm_rsp.
        XCTAssertEqual(P.CONFIRM_REQ, 0x17); XCTAssertEqual(P.CONFIRM_RSP, 0x18)
        XCTAssertEqual(P.typeName(P.CONFIRM_REQ), "CONFIRM_REQ"); XCTAssertEqual(P.typeName(P.CONFIRM_RSP), "CONFIRM_RSP")
        XCTAssertEqual(try P.parseConfirmReq(P.fromHex("010234120f00")),
                       P.ConfirmReq(version: 1, action: P.CFM_ACTION_FACTORY_RESET, token: 0x1234, timeoutS: 15, state: P.CFM_ASK))
        XCTAssertEqual(try P.parseConfirmReq(P.fromHex("0101efbe0003")),
                       P.ConfirmReq(version: 1, action: P.CFM_ACTION_DESK_PAIR, token: 0xBEEF, timeoutS: 0, state: P.CFM_DONE_NO_APP))
        XCTAssertEqual(try P.parseConfirmReq(P.fromHex("020101000f00ff")), P.ConfirmReq(version: 2, action: 1, token: 1, timeoutS: 15, state: 0))
        XCTAssertThrowsError(try P.parseConfirmReq(P.fromHex("0101efbe00")))
        XCTAssertEqual(P.confirmRspPayload(token: 0x1234, answer: P.CFM_CONFIRM), P.fromHex("01341201"))
        XCTAssertEqual(P.confirmRspPayload(token: 0, answer: P.CFM_KEEPALIVE), P.fromHex("01000003"))
        let f = try P.decodeFrame(P.confirmRspFrame(seq: 5, token: 0xBEEF, answer: P.CFM_SHOWN))
        XCTAssertEqual(f.type, P.CONFIRM_RSP); XCTAssertEqual(f.podId, 0)
        XCTAssertEqual(try P.parseConfirmRsp(f.payload), P.ConfirmRsp(version: 1, token: 0xBEEF, answer: P.CFM_SHOWN))
        XCTAssertEqual(try BtrxFrameLog.describe(P.CONFIRM_REQ, P.fromHex("010234120f00")), "version=1 action=factory-reset token=4660 timeout_s=15 state=ask")
        XCTAssertEqual(try BtrxFrameLog.describe(P.CONFIRM_RSP, P.fromHex("01000003")), "version=1 token=0 answer=keepalive")
        XCTAssertFalse(P.buttonConfirmSupported(nil)); XCTAssertFalse(P.buttonConfirmSupported(0x0107)); XCTAssertTrue(P.buttonConfirmSupported(0x0108))
    }

    func testKeyAckParsesAndNames() throws {
        var p = [UInt8](repeating: 0, count: 6)
        p[0] = 3
        P.putU32(&p, 1, 0xA1B2_C3D4)
        p[5] = 1
        XCTAssertEqual(try P.parseKeyAck(p), P.KeyAck(status: 3, keyId: 0xA1B2_C3D4, channel: 1))
        XCTAssertEqual(P.keyAckStatusName(P.KEY_ACK_INSTALLED), "installed (saved)")
        XCTAssertEqual(P.keyAckStatusName(1), "reserved (retired)")
        XCTAssertEqual(P.keyAckStatusName(P.KEY_ACK_REFUSED), "refused or save failed")
        XCTAssertEqual(P.keyAckStatusName(3), "reserved (retired)")
        XCTAssertEqual(P.keyAckStatusName(4), "reserved (retired)")
        XCTAssertEqual(P.typeName(P.KEY_SET), "KEY_SET")
        XCTAssertEqual(P.typeName(P.KEY_ACK), "KEY_ACK")
        XCTAssertEqual(P.typeName(P.KEY_RESET), "KEY_RESET (retired)")
        XCTAssertEqual(P.typeName(P.B_CFG), "B_CFG (retired)")
        XCTAssertEqual(P.typeName(P.ROLE_SET), "ROLE_SET")
        XCTAssertEqual(P.buildPairOpenNod, 0x010F)
        XCTAssertEqual(try BtrxFrameLog.describe(P.KEY_ACK, p), "status=reserved (retired) key_id=a1b2c3d4 channel=1")
        var key = [UInt8](repeating: 0, count: 39)
        key[0] = 1
        key[1] = 1
        P.putU32(&key, 2, 0x0102_0304)
        key[6] = 32
        for i in 7..<key.count { key[i] = 0xEE }
        let set = try BtrxFrameLog.describe(P.KEY_SET, key)
        XCTAssertEqual(set, "ver=1 index=1 key_id=01020304")
        XCTAssertFalse(set.contains("ee"))
    }

    func testRetiredTypesDecodeAndAreNotBuilt() throws {
        XCTAssertEqual(try BtrxFrameLog.describe(P.KEY_RESET, []), "request, default 60 s")
        XCTAssertEqual(try BtrxFrameLog.describe(P.KEY_RESET, [45]), "seconds=45")
        XCTAssertEqual(P.statusFlagNames(P.FLAG_PAIRING_HELD), "pairing-held")
        XCTAssertFalse(P.statusFlagNames(P.FLAG_PAIRING_HELD).contains("role-mismatch"))
        XCTAssertEqual(P.roleSourceName(P.roleSrcI2C), "own IMU, cable peer has none (port board)")
        XCTAssertEqual(P.roleSourceName(P.roleSrcUart), "cable peer has the IMU (starboard board), or a fault with a peer heard")
        XCTAssertEqual(P.roleSourceName(P.roleSrcDefault), "no cable peer heard (Desk Pod, or fault 'no peer')")
        XCTAssertEqual(P.roleSourceName(P.roleSrcStored), "stored (retired)")
        XCTAssertEqual(P.roleSourceName(9), "9")
        let role = P.RoleReport(role: P.roleDeskPod, source: P.roleSrcDefault, confirmed: 0, flags: P.FLAG_PAIRING_HELD,
                                buildHash: 0x010F, devId: 1, peerId: 0, podId: 0, imuWhoami: 0, txPolicy: 2)
        let roleLine = try BtrxFrameLog.describe(P.ROLE_REPORT, rolePayload(role))
        XCTAssertTrue(roleLine.contains("source=no cable peer heard (Desk Pod, or fault 'no peer')") && roleLine.contains("pairing-held"), roleLine)
        var health = [UInt8](repeating: 0, count: 30)
        health[7] = UInt8(P.roleSrcUart)
        XCTAssertTrue(try BtrxFrameLog.describe(P.HEALTH, health).contains("source=cable"))
        var root = URL(fileURLWithPath: #filePath)
        for _ in 0..<3 { root.deleteLastPathComponent() }
        let src = try String(contentsOf: root.appendingPathComponent("Sources/R2CCore/Btrx/BtrxProtocol.swift"), encoding: .utf8)
        XCTAssertFalse(src.contains("func keyReset"))
        XCTAssertFalse(src.contains("func bCfg"))
        XCTAssertFalse(src.contains("keyResetFrame"))
    }

    private func rolePayload(_ r: P.RoleReport) -> [UInt8] {
        var p = [UInt8](repeating: 0, count: 21)
        p[0] = UInt8(r.role); p[1] = UInt8(r.source); p[2] = UInt8(r.confirmed)
        p[3] = UInt8(r.flags & 0xFF); p[4] = UInt8((r.flags >> 8) & 0xFF)
        p[5] = UInt8(r.buildHash & 0xFF); p[6] = UInt8((r.buildHash >> 8) & 0xFF)
        P.putU32(&p, 7, r.devId); P.putU32(&p, 11, r.peerId); P.putU32(&p, 15, r.podId)
        p[19] = UInt8(r.imuWhoami); p[20] = UInt8(r.txPolicy)
        return p
    }

    func testHealthKeyStateParsedByLength() throws {
        var short = [UInt8](repeating: 0, count: 59)
        short[58] = 7
        XCTAssertNil(try P.parseHealth(short).keyState)
        XCTAssertFalse(try BtrxFrameLog.describe(P.HEALTH, short).contains("key_state"))
        var full = [UInt8](repeating: 0, count: 60)
        full[59] = UInt8(P.KEY_STATE_RESERVED3 | P.KEY_STATE_PAIRING_KEY)
        let h = try P.parseHealth(full)
        XCTAssertEqual(h.keyState, P.KEY_STATE_RESERVED3 | P.KEY_STATE_PAIRING_KEY)
        XCTAssertNil(h.imuCal)
        let names = P.keyStateNames(h.keyState!)
        XCTAssertTrue(names.contains("reserved3"))
        XCTAssertTrue(names.contains("pairing-key"))
        XCTAssertFalse(names.contains("reset-wait"))
        let line = try BtrxFrameLog.describe(P.HEALTH, full)
        XCTAssertTrue(line.contains("key_state=") && line.contains("reserved3"), line)
        XCTAssertFalse(line.contains("imu_cal"), line)
        XCTAssertEqual(h.power, try P.parseHealth(Array(full.prefix(59))).power)
    }

    /// Golden payloads from firmware r2c_sim protocol.py at 80b42f2 (rc20-vectors.txt), used verbatim.
    func testRc20VectorsParseAndEncodersMatch() throws {
        XCTAssertEqual("04073412", P.hex(P.imuCalPayload(op: P.IMUCAL_OP_SESSION, tag: 7, airframe: 0x1234)))
        XCTAssertEqual("0407", P.hex(P.imuCalPayload(op: P.IMUCAL_OP_SESSION, tag: 7, airframe: nil)))
        XCTAssertEqual("0407", P.hex(P.imuCalPayload(op: P.IMUCAL_OP_SESSION, tag: 7, airframe: 0)))
        XCTAssertEqual("0508", P.hex(P.imuCalPayload(op: P.IMUCAL_OP_SESSION_END, tag: 8)))
        XCTAssertEqual("0001", P.hex(P.imuCalPayload(op: P.IMUCAL_OP_CLEAR, tag: 1)))
        let withAir = try P.parseImuCal(P.fromHex("04073412"))
        XCTAssertEqual(P.ImuCal(op: P.IMUCAL_OP_SESSION, tag: 7, airframe: 0x1234), withAir)
        XCTAssertEqual(P.ImuCal(op: P.IMUCAL_OP_SESSION, tag: 7, airframe: nil), try P.parseImuCal(P.fromHex("0407")))
        XCTAssertEqual(P.ImuCal(op: P.IMUCAL_OP_SESSION_END, tag: 8, airframe: nil), try P.parseImuCal(P.fromHex("0508")))
        XCTAssertEqual(P.ImuCal(op: P.IMUCAL_OP_CLEAR, tag: 1, airframe: nil), try P.parseImuCal(P.fromHex("0001")))
        XCTAssertTrue(try BtrxFrameLog.describe(P.IMU_CAL, P.fromHex("04073412")).contains("airframe=4660"))
        XCTAssertFalse(try BtrxFrameLog.describe(P.IMU_CAL, P.fromHex("0407")).contains("airframe"))

        let lsm = try P.parseImuCalAck(P.fromHex("0103000702ff0a00000100feff0300"))
        XCTAssertEqual(1, lsm.op); XCTAssertEqual(3, lsm.tag); XCTAssertEqual(0, lsm.status); XCTAssertEqual(0x07, lsm.flags)
        XCTAssertEqual(2, lsm.rollX2); XCTAssertEqual(-1, lsm.pitchX2); XCTAssertEqual(10, lsm.tiltX2)
        XCTAssertEqual([1, -2, 3], lsm.gyroBiasX10)
        XCTAssertNil(lsm.cal); XCTAssertNil(lsm.hdgQ); XCTAssertNil(lsm.airframe); XCTAssertNil(lsm.refUt)
        XCTAssertEqual("0103000702ff0a00000100feff0300", P.hex(P.imuCalAckPayload(lsm)))
        XCTAssertFalse(try BtrxFrameLog.describe(P.IMU_CAL_ACK, P.fromHex("0103000702ff0a00000100feff0300")).contains("hdg_q"))

        func ack20(_ hex: String, _ op: Int, _ tag: Int, _ status: Int, _ flags: Int, _ cal: Int, _ q: Int, _ air: Int, _ ref: Int) throws {
            let a = try P.parseImuCalAck(P.fromHex(hex))
            XCTAssertEqual(op, a.op); XCTAssertEqual(tag, a.tag); XCTAssertEqual(status, a.status); XCTAssertEqual(flags, a.flags)
            XCTAssertEqual(cal, a.cal); XCTAssertEqual(q, a.hdgQ); XCTAssertEqual(air, a.airframe); XCTAssertEqual(ref, a.refUt)
            XCTAssertEqual(hex, P.hex(P.imuCalAckPayload(a)))
        }
        try ack20("0407000d0000000000000000000000f401341200", 4, 7, 0, 0x0D, 0xF4, 1, 0x1234, 0)
        try ack20("040700350000000000000000000000f703341230", 4, 7, 0, 0x35, 0xF7, 3, 0x1234, 48)
        try ack20("04070b050000000000000000000000d100341200", 4, 7, 11, 0x05, 0xD1, 0, 0x1234, 0)
        try ack20("04070c0500000000000000000000005000000000", 4, 7, 12, 0x05, 0x50, 0, 0, 0)
        try ack20("05090d050000000000000000000000f703000030", 5, 9, 13, 0x05, 0xF7, 3, 0, 48)
        try ack20("030400750402000000000000000000f703341230", 3, 4, 0, 0x75, 0xF7, 3, 0x1234, 48)
        let noCompass = try P.parseImuCalAck(P.fromHex("04020a05000000ffff000000000000"))
        XCTAssertEqual(10, noCompass.status); XCTAssertNil(noCompass.cal); XCTAssertEqual(255, noCompass.face)
        let savedLine = try BtrxFrameLog.describe(P.IMU_CAL_ACK, P.fromHex("040700350000000000000000000000f703341230"))
        XCTAssertTrue(savedLine.contains("cal=3/3/1/3") && savedLine.contains("hdg_q=good") &&
            savedLine.contains("airframe=4660") && savedLine.contains("ref_ut=48") &&
            savedLine.contains("compass-saved") && savedLine.contains("trusted"), savedLine)
        XCTAssertEqual("no compass", P.imuCalStatusName(10))
        XCTAssertEqual("field disturbed or chip error", P.imuCalStatusName(11))
        XCTAssertEqual("session timed out", P.imuCalStatusName(12))
        XCTAssertEqual("no session", P.imuCalStatusName(13))
        XCTAssertEqual("compass session", P.imuCalOpName(4))
        XCTAssertEqual("end compass session", P.imuCalOpName(5))
        XCTAssertEqual("session,compass-saved,trusted,recheck-mount", P.imuCalFlagNames(0x08 | 0x10 | 0x20 | 0x40))
        XCTAssertTrue(try P.parseImuCalAck(P.fromHex("0407000d0000000000000000000000f401341200")).sessionOpen)
        XCTAssertTrue(try P.parseImuCalAck(P.fromHex("040700350000000000000000000000f703341230")).compassSaved)
        XCTAssertTrue(try P.parseImuCalAck(P.fromHex("030400750402000000000000000000f703341230")).repeatPartA)
        XCTAssertEqual(3, P.calSys(0xF7)); XCTAssertEqual(3, P.calGyro(0xF7)); XCTAssertEqual(1, P.calAccel(0xF7)); XCTAssertEqual(3, P.calMag(0xF7))
        XCTAssertEqual("none", P.hdgQName(0)); XCTAssertEqual("poor", P.hdgQName(1)); XCTAssertEqual("fair", P.hdgQName(2)); XCTAssertEqual("good", P.hdgQName(3))
        XCTAssertEqual("9", P.hdgQName(9))

        let o1 = try P.parseOrient(P.fromHex("40e2010087f730d2040040000000000000"))
        XCTAssertEqual(123456, o1.tMs); XCTAssertEqual(0x87, o1.flags); XCTAssertEqual(0xF7, o1.cal); XCTAssertEqual(48, o1.magUt)
        XCTAssertEqual(1234, o1.headingX10); XCTAssertEqual(123.4, o1.headingDeg!, accuracy: 0.001)
        XCTAssertEqual([16384, 0, 0, 0], o1.q)
        XCTAssertTrue(o1.ok && o1.magnetic && o1.magCal3 && o1.trusted)
        XCTAssertFalse(o1.fieldOff); XCTAssertFalse(o1.fullCal3)
        XCTAssertEqual("40e2010087f730d2040040000000000000", P.hex(P.orientPayload(o1)))
        let o2 = try P.parseOrient(P.fromHex("88130000435182ffff0000000000000000"))
        XCTAssertEqual(5000, o2.tMs); XCTAssertNil(o2.headingX10); XCTAssertNil(o2.headingDeg)
        XCTAssertTrue(o2.ok && o2.magnetic && o2.fieldOff); XCTAssertEqual(130, o2.magUt); XCTAssertEqual(0x51, o2.cal)
        XCTAssertEqual("88130000435182ffff0000000000000000", P.hex(P.orientPayload(o2)))
        XCTAssertEqual(
            "t_ms=123456 flags=ok,magnetic,mag-cal,trusted cal=3/3/1/3 mag_ut=48 heading=123.4 q=16384,0,0,0",
            try BtrxFrameLog.describe(P.ORIENT, P.fromHex("40e2010087f730d2040040000000000000")))
        XCTAssertEqual(
            "t_ms=5000 flags=ok,magnetic,field-off cal=1/1/0/1 mag_ut=130 heading=none q=0,0,0,0",
            try BtrxFrameLog.describe(P.ORIENT, P.fromHex("88130000435182ffff0000000000000000")))
        XCTAssertEqual("ORIENT", P.typeName(P.ORIENT))
        XCTAssertFalse(BtrxClient.alwaysLogged.contains(P.ORIENT))
        XCTAssertTrue(BtrxClient.alwaysLogged.contains(P.POD_KEYS))

        let h63hex = "640000000f01020201000001000100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003f73d03"
        let h63 = try P.parseHealth(P.fromHex(h63hex))
        XCTAssertEqual(UInt32(100), h63.uptimeS); XCTAssertEqual(0x010F, h63.buildHash); XCTAssertEqual(2, h63.role); XCTAssertEqual(2, h63.source)
        XCTAssertEqual(1, h63.confirmed); XCTAssertEqual(0x03, h63.keyState)
        XCTAssertEqual(P.HealthImuCal(cal: 0xF7, flags: 0x3D, hdgQ: 3), h63.imuCal)
        let h60 = try P.parseHealth(P.fromHex("640000000f01020201000001000100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003"))
        XCTAssertEqual(0x03, h60.keyState); XCTAssertNil(h60.imuCal)
        let healthLine = try BtrxFrameLog.describe(P.HEALTH, P.fromHex(h63hex))
        XCTAssertTrue(healthLine.contains("imu_cal=3/3/1/3") && healthLine.contains("imu_cal_flags=calibrated,imu,session,compass-saved,trusted") &&
            healthLine.contains("hdg_q=good") && healthLine.contains("role=starboard") && !healthLine.contains("fault="), healthLine)
        XCTAssertFalse(try BtrxFrameLog.describe(P.HEALTH, P.fromHex("640000000f01020201000001000100000000000000000000000000000000000000000000000000000000000000000000000000000000000000000003")).contains("imu_cal"))

        XCTAssertEqual("drone-imu-fault", P.roleName(4))
        XCTAssertEqual("drone-imu-fault", P.roleName(P.roleDroneImuFault))
        let noPeer = try P.parseRoleReport(P.fromHex("04030009020f01ddccbbaa0000000000000000a000"))
        XCTAssertEqual(4, noPeer.role); XCTAssertEqual(3, noPeer.source); XCTAssertEqual(0x0209, noPeer.flags)
        XCTAssertEqual(UInt32(0xAABBCCDD), noPeer.devId); XCTAssertEqual(0xA0, noPeer.imuWhoami)
        XCTAssertEqual("IMU but no cable peer", P.droneFaultKind(noPeer.flags))
        let neither = try P.parseRoleReport(P.fromHex("0402000d000f010100000002000000000000000000"))
        XCTAssertEqual(0x000D, neither.flags); XCTAssertEqual("no IMU on either board", P.droneFaultKind(neither.flags))
        let both = try P.parseRoleReport(P.fromHex("04020009010f01010000000200000000000000a000"))
        XCTAssertEqual(0x0109, both.flags); XCTAssertEqual("IMU on both boards", P.droneFaultKind(both.flags))
        XCTAssertNil(P.droneFaultKind(0))
        XCTAssertEqual("imu-missing", P.statusFlagNames(P.FLAG_IMU_MISSING))
        XCTAssertEqual("imu-on-both-boards", P.statusFlagNames(P.FLAG_IMU_BOTH))
        XCTAssertEqual("imu-no-peer", P.statusFlagNames(P.FLAG_NO_PEER))
        let faultLine = try BtrxFrameLog.describe(P.ROLE_REPORT, P.fromHex("04030009020f01ddccbbaa0000000000000000a000"))
        XCTAssertTrue(faultLine.contains("role=4(drone-imu-fault)") && faultLine.contains("imu-no-peer") &&
            faultLine.contains("fault=IMU but no cable peer"), faultLine)
        XCTAssertTrue(try BtrxFrameLog.describe(P.ROLE_REPORT, P.fromHex("0402000d000f010100000002000000000000000000")).contains("fault=no IMU on either board"))
        XCTAssertTrue(try BtrxFrameLog.describe(P.ROLE_REPORT, P.fromHex("04020009010f01010000000200000000000000a000")).contains("fault=IMU on both boards"))
        XCTAssertEqual("request, default 60 s", try BtrxFrameLog.describe(P.KEY_RESET, []))
        XCTAssertEqual("KEY_RESET (retired)", P.typeName(P.KEY_RESET))
        var root = URL(fileURLWithPath: #filePath)
        for _ in 0..<3 { root.deleteLastPathComponent() }
        let src = try String(contentsOf: root.appendingPathComponent("Sources/R2CCore/Btrx/BtrxProtocol.swift"), encoding: .utf8)
        XCTAssertFalse(src.contains("func keyReset"))
        XCTAssertFalse(src.contains("keyResetFrame"))
    }

    func testPodKeysAndPodForgetMatchTheFirmwareBytes() throws {
        XCTAssertEqual(P.POD_KEYS, 0x1C)
        XCTAssertEqual(P.POD_FORGET, 0x1D)
        XCTAssertEqual(P.typeName(P.POD_KEYS), "POD_KEYS")
        XCTAssertEqual(P.typeName(P.POD_FORGET), "POD_FORGET")
        XCTAssertEqual(P.hex(P.podKeysRequestFrame(seq: 1)), "b752011c010000000000003367")
        XCTAssertEqual(P.hex(P.podForgetFrame(seq: 2, node: 0x0A0B_0C0D)), "b752011d020000000000040d0c0b0ad457")

        let two = P.fromHex("0100060000000000000000020d0c0b0a01c5cbd2a900004433221100000000000202")
        let parsed = try P.parsePodKeys(two)
        XCTAssertEqual(parsed, P.PodKeys(flags: 0, max: 6, legacyKeyId: 0, pods: [
            P.PodKey(node: 0x0A0B_0C0D, ch: 1, keyId: 0xA9D2_CBC5, pendCh: 0, state: 0),
            P.PodKey(node: 0x1122_3344, ch: 0, keyId: 0, pendCh: 2, state: 2),
        ]))
        XCTAssertFalse(parsed.legacy)
        XCTAssertEqual(try BtrxFrameLog.describe(P.POD_KEYS, two),
                       "ver=1 flags=0x00 max=6 legacy=00000000 n=2 !0a0b0c0d ch1 st0 key=a9d2cbc5 pend0 !11223344 ch0 st2 key=00000000 pend2")

        let legacy = P.fromHex("010106c5cbd2a900000000020d0c0b0a03c5cbd2a900004433221100000000000202")
        let legacyTable = try P.parsePodKeys(legacy)
        XCTAssertTrue(legacyTable.legacy)
        XCTAssertEqual(legacyTable.flags, P.POD_KEYS_LEGACY)
        XCTAssertEqual(legacyTable.legacyKeyId, 0xA9D2_CBC5)
        XCTAssertEqual(legacyTable.pods[0], P.PodKey(node: 0x0A0B_0C0D, ch: 3, keyId: 0xA9D2_CBC5, pendCh: 0, state: 0))
        XCTAssertEqual(legacyTable.pods[1].node, 0x1122_3344)
        XCTAssertEqual(legacyTable.pods[1].pendCh, 2)
        XCTAssertEqual(legacyTable.pods[1].state, 2)
        XCTAssertTrue(try BtrxFrameLog.describe(P.POD_KEYS, legacy).hasPrefix("ver=1 flags=0x01 max=6 legacy=a9d2cbc5 n=2 !0a0b0c0d ch3 st0 key=a9d2cbc5 pend0"))

        let empty = P.fromHex("010006000000000000000000")
        XCTAssertEqual(try P.parsePodKeys(empty), P.PodKeys(flags: 0, max: 6, legacyKeyId: 0, pods: []))
        XCTAssertEqual(try BtrxFrameLog.describe(P.POD_KEYS, empty), "ver=1 flags=0x00 max=6 legacy=00000000 n=0")
        XCTAssertEqual(try BtrxFrameLog.describe(P.POD_KEYS, []), "request")

        // Bit 1 is reserved. Non-zero reserved bytes (7..10) are skipped.
        var bit1 = [UInt8](empty)
        bit1[1] = 0x02
        bit1[7] = 0xFF
        bit1[8] = 0xFF
        bit1[9] = 0xFF
        bit1[10] = 0xFF
        let ignored = try P.parsePodKeys(bit1)
        XCTAssertEqual(ignored.flags, 0x02)
        XCTAssertFalse(ignored.legacy)
        XCTAssertTrue(ignored.pods.isEmpty)

        var seven = [UInt8](repeating: 0, count: 12 + 11 * 7)
        seven[0] = 1
        seven[2] = 6
        seven[11] = 7
        for i in 0..<7 {
            let o = 12 + 11 * i
            P.putU32(&seven, o, UInt32(i + 1))
            seven[o + 4] = UInt8(i + 1)
            seven[o + 10] = 0
        }
        XCTAssertEqual(try P.parsePodKeys(seven).pods.count, 7)

        XCTAssertThrowsError(try P.parsePodKeys(P.fromHex("020006000000000000000000")))
        XCTAssertThrowsError(try P.parsePodKeys(P.fromHex("0100060000000000000000")))
        XCTAssertThrowsError(try P.parsePodKeys(P.fromHex("010006000000000000000001")))

        let frame = try P.decodeFrame(P.fromHex("b752011c05ca42c86600220100060000000000000000020d0c0b0a01c5cbd2a900004433221100000000000202b79d"))
        XCTAssertEqual(frame.type, P.POD_KEYS)
        XCTAssertEqual(frame.seq, 5)
        XCTAssertEqual(frame.podId, 0x66C8_42CA)
        XCTAssertEqual(try P.parsePodKeys(frame.payload), parsed)
        let logged = BtrxFrameLog.format(frame)
        XCTAssertTrue(logged.hasPrefix("POD_KEYS "), logged)
        XCTAssertFalse(logged.contains("key bytes") || logged.contains("psk"), logged)

        XCTAssertEqual(try BtrxFrameLog.describe(P.POD_FORGET, P.fromHex("0d0c0b0a")), "!0a0b0c0d")
        XCTAssertEqual(try BtrxFrameLog.describe(P.POD_FORGET, P.fromHex("ffffffff")), "legacy")
        XCTAssertEqual(try BtrxFrameLog.describe(P.POD_FORGET, []), "request")
        XCTAssertThrowsError(try BtrxFrameLog.describe(P.POD_FORGET, [1, 2, 3]))
        let forgetLine = BtrxFrameLog.format(try P.decodeFrame(P.podForgetFrame(seq: 2, node: 0x0A0B_0C0D)))
        XCTAssertTrue(forgetLine.contains("POD_FORGET") && forgetLine.contains("!0a0b0c0d"), forgetLine)

        let ping = P.timePingFrame(seq: 7, podId: 0x6C00_1001, pingSeq: 3, t1Ms: 1000)
        let ch0 = MeshtasticPhoneAPI.toRadioPacket(to: 0x0A0B_0C0D, packetId: 0x1234_5678, portnum: 256, payload: ping, channel: 0)
        let ch1 = MeshtasticPhoneAPI.toRadioPacket(to: 0x0A0B_0C0D, packetId: 0x1234_5678, portnum: 256, payload: ping, channel: 1)
        XCTAssertEqual(P.hex(ch0), "0a2e150d0c0b0a2222088002121db7520130070110006c00100300e803000000000000000000000000e6813578563412")
        XCTAssertEqual(P.hex(ch1), "0a30150d0c0b0a18012222088002121db7520130070110006c00100300e803000000000000000000000000e6813578563412")
    }

    func testExcludeFlagsNameDjiOwnAndUnknownBits() throws {
        func line(_ flags: Int) throws -> String {
            var p = [UInt8](repeating: 0, count: 44)
            p[4] = 0x0F; p[5] = 0x01; p[6] = UInt8(P.roleStarboard)
            p[43] = UInt8(flags)
            return try BtrxFrameLog.describe(P.HEALTH, p)
        }
        XCTAssertTrue(try line(0x10).contains("exclude_flags=dji-own"))
        XCTAssertTrue(try line(0x18).contains("exclude_flags=dji,dji-own"))
        XCTAssertTrue(try line(0x1F).contains("exclude_flags=own-board,other-board,desk-pod,dji,dji-own"))
        XCTAssertTrue(try line(0x20).contains("exclude_flags=0x20"))
        XCTAssertEqual(BtrxDeskPodText.excludeText(0x10), "an own aircraft (not yet: its own board, the other board, the Desk Pod, DJI)")
    }
}
