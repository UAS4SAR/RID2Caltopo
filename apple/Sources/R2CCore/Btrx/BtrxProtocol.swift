import Foundation

/// btrx frame codec, byte for byte with the btrx firmware (btrx_protocol.cpp) and its
/// reference, firmware/tools/r2c_sim/protocol.py. Same as Android's BtrxProtocol.kt;
/// keep them matching. The frame rides inside a Meshtastic PRIVATE_APP (port 256)
/// payload. Little-endian throughout:
///
///     B7 52 | version | type | seq | pod_id u32 | flags | len | payload | crc u16
///
/// The CRC is CRC-16/CCITT-FALSE over version .. end of payload, low byte first.
public enum BtrxProtocol {
    public static let preamble0: UInt8 = 0xB7
    public static let preamble1: UInt8 = 0x52
    public static let protoVersion = 1
    public static let headerLen = 11
    public static let frameMin = 13
    public static let frameMax = 233
    public static let payloadMax = 220
    public static let nonceLen = 8
    public static let privateAppPort = 256

    /// Oldest board build this app supports. Builds are sequential (btrx PROTOCOL.md "Build
    /// number"; 0x0103 multi-source STEER, 0x0104 34-byte HEALTH) and newer builds only append
    /// fields, so any build at or above this is accepted; only older ones get a notice (M2).
    public static let minSupportedBuild = 0x0100
    public static func buildSupported(_ buildHash: Int) -> Bool { buildHash >= minSupportedBuild }
    /// Notice text for a build below `minSupportedBuild`.
    public static func buildSupportText(_ buildHash: Int) -> String {
        buildSupported(buildHash) ? "supported" : String(format: "older than this app supports; update to 0x%04x or newer", minSupportedBuild)
    }
    /// First build that sends STEER (DETECT every 5 s from this build).
    public static let buildSteer = 0x0101
    /// Firmware that answers IMU_CAL (btrx PR #18, af2549e).
    public static let buildImuCal = 0x0102
    /// Build 0x0106 (btrx 74ed238): 44-byte HEALTH, PAIR_OPEN, STEER_MUTE ops 3 / 4 (saved ignore
    /// list, answered with FILTER_ACK), src_id = 16-bit hash of the address (stable across
    /// restarts), and a paired pod ignores nods. Same as Android.
    public static let buildStableIds = 0x0106
    public static func savedIgnoreSupported(_ buildHash: Int?) -> Bool { (buildHash ?? 0) >= buildStableIds }
    /// Build 0x0107 (btrx de212c2): FILTER_ACK is 8 bytes with the STEER_MUTE src_id echoed, op 4
    /// also removes saved entries by the id they were ignored under (works after the source left
    /// the pod's table), op 3 for an already-saved id answers ok, and the Desk Pod opens its
    /// window on PAIR_OPEN from its app (DESK_PAIR source 3). The app keeps working with 0x0106.
    /// Same as Android.
    public static let buildFilterSrcId = 0x0107
    /// Build 0x0108 (btrx ec1d105): with a responsive app the Desk Pod button asks it first
    /// (CONFIRM_REQ / CONFIRM_RSP). Older Desk Pods ignore CONFIRM_RSP but still record the
    /// frame's RSSI / SNR (0 from the phone link) as their own lora_rssi / lora_snr, so the
    /// keepalive goes only to a Desk Pod reporting 0x0108 or later. Same as Android.
    public static let buildButtonConfirm = 0x0108
    public static func buttonConfirmSupported(_ buildHash: Int?) -> Bool { (buildHash ?? 0) >= buildButtonConfirm }
    /// Build 0x010C (btrx 0b604f8): STEER extension format 2 carries a 10-byte gyro yaw
    /// block. Format 1 (28+6n bytes) is unchanged; the pod falls back to it when the yaw
    /// is more than 1 s old. Parsing is by format and length, not by this constant.
    public static let buildGyroYaw = 0x010C
    /// Build 0x010F (btrx 15f29bc, key commit at 48bcd40): after PAIR_OPEN the starboard board waits
    /// for a nod (HEALTH flags bit 7) and only then sends PAIR_REQ; pair_source 3 is PAIR_OPEN plus a nod.
    /// The Desk Pod extends its window so at least 30 s remain after it hears a PAIR_REQ.
    /// PAIR_ACK only stages the new pairing; it is committed by KEY_ACK status 0, which the pod sends
    /// only after the key is saved. KEY_RESET is retired: decode old logs, never send it.
    public static let buildPairOpenNod = 0x010F

    public static let HELLO = 0x01, HELLO_ACK = 0x02, PAIR_REQ = 0x10, PAIR_CONFIRM = 0x11, PAIR_ACK = 0x12
    /// Retired in build 0x010F: reserved, do not reuse, and do not send. Kept so frame logs of
    /// older builds still name 0x13. Decode only.
    public static let B_CFG = 0x13
    public static let GESTURE = 0x14, DESK_PAIR = 0x15, PAIR_OPEN = 0x16, CONFIRM_REQ = 0x17, CONFIRM_RSP = 0x18
    /// Desk Pod to pod A over LoRa: the pairing channel key (build 0x010E). The Desk Pod sends this; the app never does.
    public static let KEY_SET = 0x19
    /// Pod A (relayed) or the Desk Pod to its app: key saved, or a refusal (build 0x010E). Status 0 is sent only after the save.
    public static let KEY_ACK = 0x1A
    /// Retired: the firmware will retire KEY_RESET. Reserved, do not reuse, and do not send.
    /// Kept so old logs still decode (empty payload "request, default 60 s"; one byte "seconds=N").
    public static let KEY_RESET = 0x1B
    /// Desk Pod → app: the per-pod channel table (build 0x010F). App → Desk Pod with an empty payload asks for it.
    public static let POD_KEYS = 0x1C
    /// App → Desk Pod: forget one pod at the Desk Pod (u32 LE node, or 0xFFFFFFFF for the legacy shared key). Nothing sends it except tests.
    public static let POD_FORGET = 0x1D
    public static let ROLE_GET = 0x20, ROLE_REPORT = 0x21
    /// Retired in build 0x010F: reserved, do not reuse, and do not send. It used to set a board's role,
    /// pairing flag and pod_id with no nod. Kept so frame logs of older builds still name 0x22.
    public static let ROLE_SET = 0x22
    public static let TIME_PING = 0x30, TIME_PONG = 0x31, START = 0x40, STOP = 0x41
    public static let CTRL_ACK = 0x42, SCAN_CFG = 0x50, SCAN_CFG_ACK = 0x51, FILTER_LIST = 0x60
    public static let FILTER_ACK = 0x61, DETECT = 0x70, IMU_SAMPLE = 0x71, ADV_SAMPLE = 0x72, HEALTH = 0x80
    public static let DFU_REQ = 0x90, DFU_ACK = 0x91
    public static let STEER = 0x73, STEER_MUTE = 0x74
    public static let IMU_CAL = 0x75, IMU_CAL_ACK = 0x76
    /// Starboard board to R2C: orientation block (build 0x010D; every 1.5 s during a compass session).
    public static let ORIENT = 0x77
    /// Pod A to R2C: raw advertising, full or digest records (build 0x010E).
    public static let DETECT2 = 0x78
    /// R2C to pod A: full records received, or a request to send them again (build 0x010E).
    public static let DETECT_ACK = 0x79

    private static let msgNames: [Int: String] = [
        HELLO: "HELLO", HELLO_ACK: "HELLO_ACK", PAIR_REQ: "PAIR_REQ", PAIR_CONFIRM: "PAIR_CONFIRM",
        PAIR_ACK: "PAIR_ACK", B_CFG: "B_CFG (retired)", GESTURE: "GESTURE", DESK_PAIR: "DESK_PAIR", PAIR_OPEN: "PAIR_OPEN",
        CONFIRM_REQ: "CONFIRM_REQ", CONFIRM_RSP: "CONFIRM_RSP",
        KEY_SET: "KEY_SET", KEY_ACK: "KEY_ACK", KEY_RESET: "KEY_RESET (retired)",
        POD_KEYS: "POD_KEYS", POD_FORGET: "POD_FORGET", ROLE_GET: "ROLE_GET",
        ROLE_REPORT: "ROLE_REPORT", ROLE_SET: "ROLE_SET", TIME_PING: "TIME_PING", TIME_PONG: "TIME_PONG",
        START: "START", STOP: "STOP", CTRL_ACK: "CTRL_ACK", SCAN_CFG: "SCAN_CFG", SCAN_CFG_ACK: "SCAN_CFG_ACK",
        FILTER_LIST: "FILTER_LIST", FILTER_ACK: "FILTER_ACK", DETECT: "DETECT", IMU_SAMPLE: "IMU_SAMPLE",
        ADV_SAMPLE: "ADV_SAMPLE", HEALTH: "HEALTH", DFU_REQ: "DFU_REQ", DFU_ACK: "DFU_ACK",
        STEER: "STEER", STEER_MUTE: "STEER_MUTE", IMU_CAL: "IMU_CAL", IMU_CAL_ACK: "IMU_CAL_ACK",
        ORIENT: "ORIENT", DETECT2: "DETECT2", DETECT_ACK: "DETECT_ACK",
    ]

    public static func typeName(_ type: Int) -> String { msgNames[type] ?? String(format: "0x%02x", type) }

    public static let roleUnknown = 0, rolePort = 1, roleStarboard = 2, roleDeskPod = 3
    /// Drone pod IMU fault (build 0x010F). Decode only: the board is not transmitting, and this app never sends it.
    public static let roleDroneImuFault = 4

    // HEALTH / ROLE_REPORT source. 5 ("stored") is retired in 0x010F and never sent.
    public static let roleSrcI2C = 1
    public static let roleSrcUart = 2
    public static let roleSrcDefault = 3
    /// Retired in 0x010F, never sent.
    public static let roleSrcStored = 5

    public static func roleSourceName(_ source: Int) -> String {
        switch source {
        case roleSrcI2C: return "own IMU, cable peer has none (port board)"
        case roleSrcUart: return "cable peer has the IMU (starboard board), or a fault with a peer heard"
        case roleSrcDefault: return "no cable peer heard (Desk Pod, or fault 'no peer')"
        case roleSrcStored: return "stored (retired)"
        default: return String(source)
        }
    }

    /// A starboard board with a cable or IMU fault boots as a Desk Pod (role 3) with pod_id 0,
    /// LoRa on, and ``FLAG_PAIRING_HELD``. It is not a new Desk Pod: keep the link, do not reject it,
    /// do not remember it as the saved Desk Pod, and do not start pairing.
    public static func isFaultedDronePodAppearingAsDesk(_ report: RoleReport) -> Bool {
        report.role == roleDeskPod && report.flags & FLAG_PAIRING_HELD != 0
    }

    /// Why a link drops a board that is not a Desk Pod. Role 4 adds the fault kind.
    /// The text still starts with "not a Desk Pod" so the link layer's check keeps working.
    public static func notDeskPodReason(_ report: RoleReport) -> String {
        let extra = report.role == roleDroneImuFault
            ? " (\(roleName(report.role)), fault=\(droneFaultKind(report.flags) ?? "unknown"))"
            : ""
        return "not a Desk Pod (role=\(report.role)\(extra))"
    }

    public static func roleName(_ role: Int) -> String {
        switch role {
        case roleUnknown: return "unknown"
        case rolePort: return "port"
        case roleStarboard: return "starboard"
        case roleDeskPod: return "desk-pod"
        case roleDroneImuFault: return "drone-imu-fault"
        default: return String(format: "0x%x", role)
        }
    }

    public static func txName(_ policy: Int) -> String {
        switch policy {
        case 0: return "off"
        case 1: return "pairing"
        case 2: return "on"
        default: return String(format: "0x%x", policy)
        }
    }

    public static let F_ACK_REQ = 0x01, F_IS_ACK = 0x02, F_TO_B = 0x04, F_ERROR = 0x80
    private static let frameFlags: [(Int, String)] = [(F_ACK_REQ, "ack-req"), (F_IS_ACK, "is-ack"), (F_TO_B, "to-b"), (F_ERROR, "error")]

    /// The board detected a role its saved pairing does not apply to. The pairing is held, not cleared (build 0x010F).
    public static let FLAG_PAIRING_HELD = 0x01
    public static let FLAG_B_MISSING = 0x02
    /// With role 4 (build 0x010F): no IMU on either board. The machine-readable name stays "imu-missing".
    public static let FLAG_IMU_MISSING = 0x04
    public static let FLAG_TX_INHIBIT = 0x08
    /// Pairing request going, or a confirmed pairing staged and waiting for KEY_SET (build 0x010F).
    public static let FLAG_PAIRING = 0x10
    public static let FLAG_CLOCK_UNSYNCED = 0x20, FLAG_SCANNING = 0x40
    /// After PAIR_OPEN, the starboard board is in its nod window and has not sent PAIR_REQ yet (build 0x010F).
    public static let FLAG_WAIT_NOD = 0x80
    /// Role 4: an IMU answered on both boards (build 0x010F).
    public static let FLAG_IMU_BOTH = 0x100
    /// Role 4: this board's IMU answered and no cable peer was heard (build 0x010F).
    public static let FLAG_NO_PEER = 0x200
    private static let statusFlags: [(Int, String)] = [
        (FLAG_PAIRING_HELD, "pairing-held"), (FLAG_B_MISSING, "port-missing"), (FLAG_IMU_MISSING, "imu-missing"),
        (FLAG_TX_INHIBIT, "tx-held-off"), (FLAG_PAIRING, "pairing"), (FLAG_CLOCK_UNSYNCED, "clock-unsynced"),
        (FLAG_SCANNING, "listening"), (FLAG_WAIT_NOD, "waiting-for-nod"),
        (FLAG_IMU_BOTH, "imu-on-both-boards"), (FLAG_NO_PEER, "imu-no-peer"),
    ]

    /// Which role-4 hardware fault `flags` names, or nil when none of the three bits is set.
    /// Bit 2 wins over bit 8, then bit 9: the firmware sets only one.
    public static func droneFaultKind(_ flags: Int) -> String? {
        if flags & FLAG_IMU_MISSING != 0 { return "no IMU on either board" }
        if flags & FLAG_IMU_BOTH != 0 { return "IMU on both boards" }
        if flags & FLAG_NO_PEER != 0 { return "IMU but no cable peer" }
        return nil
    }

    // STEER flags (btrx_types.h BTRX_STEER_F_*; names as protocol.py STEER_FLAGS).
    public static let STEER_F_TARGET = 0x01, STEER_F_NEW = 0x02, STEER_F_LINKED = 0x04
    public static let STEER_F_GATED = 0x08, STEER_F_IMU_OK = 0x10, STEER_F_MUTED = 0x20
    /// Firmware 0x0102: pod B has a saved IMU calibration (set only while the IMU is ok).
    public static let STEER_F_IMU_CAL = 0x40
    private static let steerFlags: [(Int, String)] = [
        (STEER_F_TARGET, "target"), (STEER_F_NEW, "new"), (STEER_F_LINKED, "linked"),
        (STEER_F_GATED, "gated"), (STEER_F_IMU_OK, "imu"), (STEER_F_MUTED, "muted"),
        (STEER_F_IMU_CAL, "cal"),
    ]

    // IMU_CAL ops and IMU_CAL_ACK status and flags (btrx_imucal.h; protocol.py IMUCAL_*).
    public static let IMUCAL_OP_CLEAR = 0, IMUCAL_OP_LEVEL = 1, IMUCAL_OP_STBD = 2, IMUCAL_OP_QUERY = 3
    /// Open a compass session (build 0x010F, BNO055). Optional u16 airframe follows the tag.
    public static let IMUCAL_OP_SESSION = 4
    /// End a compass session early. Saves nothing.
    public static let IMUCAL_OP_SESSION_END = 5
    public static let IMUCAL_OK = 0, IMUCAL_MOTION = 1, IMUCAL_TILT_SMALL = 2, IMUCAL_NOT_LEVEL = 3, IMUCAL_NEED_LEVEL = 4
    public static let IMUCAL_NO_IMU = 5, IMUCAL_NOT_ROLL = 6, IMUCAL_BAD_OP = 7, IMUCAL_SAVE_FAIL = 8, IMUCAL_BUSY = 9
    /// Op 4 on an LSM6DSOX build, or the chip is not in NDOF mode.
    public static let IMUCAL_NO_COMPASS = 10
    /// The compass session ended; nothing was saved.
    public static let IMUCAL_FIELD_DISTURBED = 11
    /// Five minutes without finishing; nothing was saved.
    public static let IMUCAL_SESSION_TIMEOUT = 12
    /// Op 5 with no session open.
    public static let IMUCAL_NO_SESSION = 13
    public static let IMUCAL_F_CALIBRATED = 0x01, IMUCAL_F_LEVEL_HELD = 0x02, IMUCAL_F_IMU_OK = 0x04
    /// A compass session is open.
    public static let IMUCAL_F_SESSION = 0x08
    /// A compass profile is saved.
    public static let IMUCAL_F_COMPASS_SAVED = 0x10
    /// Heading quality 3.
    public static let IMUCAL_F_TRUSTED = 0x20
    /// The chip's accelerometer offsets moved since the level step.
    public static let IMUCAL_F_REPEAT_PART_A = 0x40
    /// IMU_CAL_ACK face / y_points value for "not known".
    public static let IMU_UNKNOWN = 0xFF

    // STEER_MUTE ops (BTRX_MUTE_*).
    public static let MUTE_CLEAR = 0, MUTE_ADD = 1, MUTE_REMOVE = 2
    /// Build 0x0106: put the address behind src_id on (3) / take it off (4) the pod's saved ignore
    /// list; answered with FILTER_ACK op 1 / 2.
    public static let MUTE_IGNORE = 3, MUTE_UNIGNORE = 4
    // FILTER_ACK op (FILTER_LIST ops; STEER_MUTE 3 answers 1, 4 answers 2).
    public static let FILTER_OP_ADD = 1, FILTER_OP_REMOVE = 2
    /// FILTER_ACK op 0: a FILTER_LIST replace (never an answer to STEER_MUTE).
    public static let FILTER_OP_REPLACE = 0

    // DESK_PAIR source: what opened the Desk Pod's window. 2: DESK_PAIR sent to the Desk Pod from
    // its USB or phone link (this app's Re-pair, or a bench test); 3: PAIR_OPEN from the app (0x0107).
    public static let deskSrcButton = 1, deskSrcLink = 2, deskSrcPairOpen = 3
    public static func deskPairSourceName(_ src: Int) -> String {
        switch src {
        case deskSrcButton: return "button"
        case deskSrcLink: return "phone/USB-opened"
        case deskSrcPairOpen: return "app-opened"
        default: return String(src)
        }
    }

    // STEER device kind (BTRX_DEV_*).
    public static let DEV_UNKNOWN = 0, DEV_PHONE = 1, DEV_WEARABLE = 2, DEV_TRACKER = 3, DEV_AUDIO = 4, DEV_COMPUTER = 5

    public static func devClassName(_ kind: Int) -> String {
        switch kind {
        case DEV_UNKNOWN: return "unknown"
        case DEV_PHONE: return "phone"
        case DEV_WEARABLE: return "wearable"
        case DEV_TRACKER: return "tracker"
        case DEV_AUDIO: return "audio"
        case DEV_COMPUTER: return "computer"
        default: return String(kind)
        }
    }

    public static func steerFlagNames(_ v: Int) -> String { flagNames(v, steerFlags) }
    public static func frameFlagNames(_ v: Int) -> String { flagNames(v, frameFlags) }
    public static func statusFlagNames(_ v: Int) -> String { flagNames(v, statusFlags) }

    private static func flagNames(_ value: Int, _ table: [(Int, String)]) -> String {
        var names = table.filter { value & $0.0 != 0 }.map { $0.1 }
        let known = table.reduce(0) { $0 | $1.0 }
        let unknown = value & ~known
        if unknown != 0 { names.append(String(format: "0x%x", unknown)) }
        return names.isEmpty ? "none" : names.joined(separator: ",")
    }

    /// CRC-16/CCITT-FALSE: init 0xFFFF, poly 0x1021, no reflection, no final xor.
    public static func crc16(_ data: [UInt8], from: Int = 0, to: Int? = nil) -> Int {
        var crc = 0xFFFF
        for i in from..<(to ?? data.count) {
            crc ^= Int(data[i]) << 8
            for _ in 0..<8 {
                crc = (crc & 0x8000) != 0 ? ((crc << 1) ^ 0x1021) & 0xFFFF : (crc << 1) & 0xFFFF
            }
        }
        return crc
    }

    public struct Frame: Sendable, Equatable {
        public let version: Int
        public let type: Int
        public let seq: Int
        public let podId: UInt32
        public let flags: Int
        public let payload: [UInt8]
        public var typeName: String { BtrxProtocol.typeName(type) }
    }

    public enum Rejection: String, Sendable { case TOO_SHORT, BAD_PREAMBLE, UNSUPPORTED_VERSION, LENGTH_TOO_LARGE, TRUNCATED, CRC_MISMATCH }

    public struct FrameError: Error, Sendable {
        public let reason: Rejection
        public let message: String
        public let version: Int?
    }

    public struct PayloadError: Error, Sendable { public let message: String }

    public static func encodeFrame(_ type: Int, seq: Int = 1, podId: UInt32 = 0, flags: Int = 0, payload: [UInt8] = []) -> [UInt8] {
        precondition(payload.count <= payloadMax, "payload too long: \(payload.count)")
        var out = [UInt8](repeating: 0, count: frameMin + payload.count)
        out[0] = preamble0; out[1] = preamble1; out[2] = UInt8(protoVersion); out[3] = UInt8(truncatingIfNeeded: type)
        out[4] = UInt8(truncatingIfNeeded: seq)
        putU32(&out, 5, podId)
        out[9] = UInt8(truncatingIfNeeded: flags); out[10] = UInt8(payload.count)
        out.replaceSubrange(headerLen..<(headerLen + payload.count), with: payload)
        let crc = crc16(out, from: 2, to: headerLen + payload.count)
        out[headerLen + payload.count] = UInt8(crc & 0xFF)
        out[headerLen + payload.count + 1] = UInt8(crc >> 8)
        return out
    }

    /// Decodes one frame or throws ``FrameError``. Mirrors protocol.py decode_frame.
    public static func decodeFrame(_ buf: [UInt8]) throws -> Frame {
        guard buf.count >= frameMin else { throw FrameError(reason: .TOO_SHORT, message: "frame too short (\(buf.count) bytes)", version: nil) }
        guard buf[0] == preamble0, buf[1] == preamble1 else { throw FrameError(reason: .BAD_PREAMBLE, message: "bad preamble", version: nil) }
        let version = Int(buf[2])
        guard version == protoVersion else { throw FrameError(reason: .UNSUPPORTED_VERSION, message: "unsupported version \(version)", version: version) }
        let len = Int(buf[10])
        guard len <= payloadMax else { throw FrameError(reason: .LENGTH_TOO_LARGE, message: "payload length \(len) too large", version: nil) }
        guard buf.count >= frameMin + len else { throw FrameError(reason: .TRUNCATED, message: "truncated frame", version: nil) }
        let expect = crc16(buf, from: 2, to: headerLen + len)
        let got = u16(buf, headerLen + len)
        guard expect == got else {
            throw FrameError(reason: .CRC_MISMATCH, message: String(format: "crc mismatch expect=0x%04x got=0x%04x", expect, got), version: nil)
        }
        return Frame(version: version, type: Int(buf[3]), seq: Int(buf[4]), podId: u32(buf, 5), flags: Int(buf[9]),
                     payload: Array(buf[headerLen..<(headerLen + len)]))
    }

    // MARK: payloads R2C receives

    private static func need(_ p: [UInt8], _ size: Int, _ name: String) throws {
        if p.count < size { throw PayloadError(message: "\(name) payload too short (\(p.count) < \(size))") }
    }

    public struct DeskPair: Sendable, Equatable {
        public let open: Int, source: Int, secondsLeft: Int
        public init(open: Int, source: Int, secondsLeft: Int) { self.open = open; self.source = source; self.secondsLeft = secondsLeft }
    }

    public static func parseDeskPair(_ p: [UInt8]) throws -> DeskPair {
        try need(p, 4, "DESK_PAIR")
        return DeskPair(open: Int(p[0]), source: Int(p[1]), secondsLeft: u16(p, 2))
    }

    public struct PairReq: Sendable, Equatable {
        public let podId: UInt32, devA: UInt32, devB: UInt32, buildA: Int, buildB: Int
        public let imuOk: Int, roleA: Int, roleB: Int, nonce: [UInt8]
    }

    public static func parsePairReq(_ p: [UInt8]) throws -> PairReq {
        try need(p, 27, "PAIR_REQ")
        return PairReq(podId: u32(p, 0), devA: u32(p, 4), devB: u32(p, 8), buildA: u16(p, 12), buildB: u16(p, 14),
                       imuOk: Int(p[16]), roleA: Int(p[17]), roleB: Int(p[18]), nonce: Array(p[19..<27]))
    }

    public struct PairAck: Sendable, Equatable {
        public let aOk: Int, bOk: Int, flags: Int
        public init(aOk: Int, bOk: Int, flags: Int) { self.aOk = aOk; self.bOk = bOk; self.flags = flags }
    }

    public static func parsePairAck(_ p: [UInt8]) throws -> PairAck {
        try need(p, 4, "PAIR_ACK")
        return PairAck(aOk: Int(p[0]), bOk: Int(p[1]), flags: u16(p, 2))
    }

    public struct RoleReport: Sendable, Equatable {
        public let role: Int, source: Int, confirmed: Int, flags: Int, buildHash: Int
        public let devId: UInt32, peerId: UInt32, podId: UInt32, imuWhoami: Int, txPolicy: Int
    }

    public static func parseRoleReport(_ p: [UInt8]) throws -> RoleReport {
        try need(p, 21, "ROLE_REPORT")
        return RoleReport(role: Int(p[0]), source: Int(p[1]), confirmed: Int(p[2]), flags: u16(p, 3), buildHash: u16(p, 5),
                          devId: u32(p, 7), peerId: u32(p, 11), podId: u32(p, 15), imuWhoami: Int(p[19]), txPolicy: Int(p[20]))
    }

    public struct TimeSync: Sendable, Equatable { public let pingSeq: Int, t1: UInt32, t2: UInt32, t3: UInt32 }

    public static func parseTime(_ p: [UInt8]) throws -> TimeSync {
        try need(p, 16, "TIME")
        return TimeSync(pingSeq: Int(p[0]), t1: u32(p, 2), t2: u32(p, 6), t3: u32(p, 10))
    }

    public struct CtrlAck: Sendable, Equatable { public let ackedType: Int, ackedSeq: Int, ok: Int, sessionId: UInt32, actualMs: UInt32 }

    public static func parseCtrlAck(_ p: [UInt8]) throws -> CtrlAck {
        try need(p, 11, "CTRL_ACK")
        return CtrlAck(ackedType: Int(p[0]), ackedSeq: Int(p[1]), ok: Int(p[2]), sessionId: u32(p, 3), actualMs: u32(p, 7))
    }

    public struct ScanCfg: Sendable, Equatable {
        public let interval625us: Int, window625us: Int, phy: Int, rssiFloor: Int, reportMs: Int
        public let dedupMs: Int, channelMask: Int, profileId: Int, activeScan: Int, result: Int?
    }

    public static func parseScanCfg(_ p: [UInt8]) throws -> ScanCfg {
        try need(p, 13, "SCAN_CFG")
        return ScanCfg(interval625us: u16(p, 0), window625us: u16(p, 2), phy: Int(p[4]), rssiFloor: i8(p, 5), reportMs: u16(p, 6),
                       dedupMs: u16(p, 8), channelMask: Int(p[10]), profileId: Int(p[11]), activeScan: Int(p[12]),
                       result: p.count >= 14 ? Int(p[13]) : nil)
    }

    /// SCAN_CFG (0x50) to pod A: the firmware defaults, scan_mode 1 (active) or 2 (passive). Flags 0.
    public static func scanCfgFrame(seq: Int, podId: UInt32, active: Bool) -> [UInt8] {
        encodeFrame(SCAN_CFG, seq: seq, podId: podId, flags: 0, payload: BtrxScan.cfgPayload(active: active))
    }

    /// SCAN_CFG_ACK with the ERROR flag is a refusal. The payload is not consulted.
    public static func scanCfgAckRefused(flags: Int) -> Bool { flags & F_ERROR != 0 }

    /// FILTER_ACK (0x61). 6 bytes from build 0x0106; 8 from 0x0107, where bytes 6-7 echo the
    /// STEER_MUTE src_id (`srcId`, 0 for a FILTER_LIST answer). `srcId` is nil for the 6-byte form.
    public struct FilterAck: Sendable, Equatable {
        public let version: Int, op: Int, ok: Int, listCrc: Int, stored: Int
        public let srcId: Int?
        public init(version: Int, op: Int, ok: Int, listCrc: Int, stored: Int, srcId: Int? = nil) {
            self.version = version; self.op = op; self.ok = ok; self.listCrc = listCrc; self.stored = stored; self.srcId = srcId
        }
    }

    public static let filterAckLen = 6, filterAckSrcLen = 8

    public static func parseFilterAck(_ p: [UInt8]) throws -> FilterAck {
        try need(p, filterAckLen, "FILTER_ACK")
        return FilterAck(version: Int(p[0]), op: Int(p[1]), ok: Int(p[2]), listCrc: u16(p, 3), stored: Int(p[5]),
                         srcId: p.count >= filterAckSrcLen ? u16(p, 6) : nil)
    }

    public struct Health: Sendable, Equatable {
        public let uptimeS: UInt32, buildHash: Int, role: Int, source: Int, confirmed: Int
        public let flags: Int, bLinkAgeS: Int, imuOk: Int, dieTempC: Int
        public let advPerSPort: Int, advPerSStbd: Int, loraRssi: Int, loraSnr: Int
        public let clockOffsetMs: Int32, cfgVersion: Int, filterVersion: Int, txPolicy: Int
        public let errorFlags: Int, scanning: Int
        /// Offset 30, u32 LE (build 0x0104, btrx e116ac6): messages this board dropped from its
        /// full app queue since it started (saturates at 0xFFFFFFFF). Nil for 30-byte HEALTH
        /// from older firmware: unknown, never 0. Same as Android.
        public var phoneLost: UInt32? = nil
        /// Offsets 34-43 (build 0x0106); nil for shorter HEALTH.
        public var ext: HealthExt? = nil
        /// Offset 44, u16 LE (build 0x010A, btrx d74aaec): scan reports this board lost per
        /// second. Parsed by length: nil for 44-byte (0x0106-0x0109) HEALTH. Same as Android.
        public var scanLostPerS: Int? = nil
        /// Offsets 46-58 (build 0x010B, btrx 9d8928f): supply fields. Parsed by length: nil for
        /// shorter HEALTH. Same as Android.
        public var power: HealthPower? = nil
        /// Offset 59, u8 (build 0x010E). Bit 3 is reserved (it was the retired KEY_RESET wait) and stays in the log as "reserved3". Nil when the payload is shorter than 60.
        public var keyState: Int? = nil
        /// Offsets 60-62 (build 0x010F, 63-byte HEALTH from a BNO055 starboard board): chip calibration,
        /// IMU_CAL_ACK flags, heading quality. Nil on a 60-byte HEALTH: unknown, never 0.
        public var imuCal: HealthImuCal? = nil
    }

    /// HEALTH bytes 60-62 (build 0x010F). Absent on shorter HEALTH.
    public struct HealthImuCal: Sendable, Equatable {
        public let cal: Int, flags: Int, hdgQ: Int
        public init(cal: Int, flags: Int, hdgQ: Int) {
            self.cal = cal; self.flags = flags; self.hdgQ = hdgQ
        }
    }

    /// HEALTH offsets 46-58 (build 0x010B, PROTOCOL.md "Supply fields"): vdd_mv, vdd_min_mv,
    /// vddh_mv, vddh_min_mv, vbat_mv (u16 LE), power_flags, boot_cause, vbus_drops (u8).
    public struct HealthPower: Sendable, Equatable {
        public let vddMv: Int, vddMinMv: Int, vddhMv: Int, vddhMinMv: Int, vbatMv: Int
        public let powerFlags: Int, bootCause: Int, vbusDrops: Int
        public init(vddMv: Int, vddMinMv: Int, vddhMv: Int, vddhMinMv: Int, vbatMv: Int, powerFlags: Int, bootCause: Int, vbusDrops: Int) {
            self.vddMv = vddMv; self.vddMinMv = vddMinMv; self.vddhMv = vddhMv; self.vddhMinMv = vddhMinMv; self.vbatMv = vbatMv
            self.powerFlags = powerFlags; self.bootCause = bootCause; self.vbusDrops = vbusDrops
        }
    }

    /// HEALTH fields from build 0x0106 (PROTOCOL.md HEALTH offsets 34-43).
    public struct HealthExt: Sendable, Equatable {
        /// nRF52 RESETREAS at boot; 0 = power-on or brown-out.
        public let resetReason: UInt32
        /// What opened the last pairing window since boot: 0 none, 1 nod, 2 PAIR_OPEN, 3 PAIR_OPEN then a nod (0x010F).
        public let pairSource: Int
        public let nodsIgnored: Int
        public let excludedPerS: Int
        /// Bit 0 own address known, 1 other board, 2 Desk Pod, 3 DJI left out (starboard only).
        public let excludeFlags: Int
        public init(resetReason: UInt32, pairSource: Int, nodsIgnored: Int, excludedPerS: Int, excludeFlags: Int) {
            self.resetReason = resetReason; self.pairSource = pairSource; self.nodsIgnored = nodsIgnored
            self.excludedPerS = excludedPerS; self.excludeFlags = excludeFlags
        }
    }

    public static let healthLen = 30
    public static let healthLostLen = 34
    public static let healthExtLen = 44
    public static let healthScanLostLen = 46
    public static let healthPowerLen = 59
    public static let healthKeyLen = 60
    /// 63-byte HEALTH (build 0x010F): bytes 60-62 are the IMU calibration tail.
    public static let healthCalLen = 63

    // HEALTH key_state (build 0x010E). Bit 3 is reserved as of 0x010F (it was the KEY_RESET wait).
    public static let KEY_STATE_BTRX_KEY = 0x01
    public static let KEY_STATE_PAIRING_KEY = 0x02
    public static let KEY_STATE_SCANNING = 0x04
    /// Reserved, always 0 on current firmware. Named so a stray bit is visible in the log.
    public static let KEY_STATE_RESERVED3 = 0x08
    private static let keyStates: [(Int, String)] = [
        (KEY_STATE_BTRX_KEY, "btrx-key"), (KEY_STATE_PAIRING_KEY, "pairing-key"),
        (KEY_STATE_SCANNING, "active-scan"), (KEY_STATE_RESERVED3, "reserved3"),
    ]
    public static func keyStateNames(_ value: Int) -> String { flagNames(value, keyStates) }

    // HEALTH power_flags (build 0x010B). Same as Android.
    public static let PWR_VBUS = 0x01, PWR_USB_READY = 0x02, PWR_BATTERY = 0x04, PWR_VDD_LOW = 0x08
    public static let PWR_POF = 0x10, PWR_VBUS_LOST = 0x20, PWR_PREV_POF = 0x40, PWR_PREV_VBUS_LOST = 0x80
    private static let powerFlags: [(Int, String)] = [
        (PWR_VBUS, "vbus"), (PWR_USB_READY, "usb_ready"), (PWR_BATTERY, "battery"), (PWR_VDD_LOW, "vdd_low"),
        (PWR_POF, "pof"), (PWR_VBUS_LOST, "vbus_lost"), (PWR_PREV_POF, "prev_pof"), (PWR_PREV_VBUS_LOST, "prev_vbus_lost"),
    ]
    public static func powerFlagNames(_ v: Int) -> String { flagNames(v, powerFlags) }

    // HEALTH boot_cause (build 0x010B).
    private static let bootCauses = ["unknown", "power-on", "brown-out", "reset-pin", "watchdog", "soft-reset", "lockup", "wake"]
    public static func bootCauseName(_ v: Int) -> String { v >= 0 && v < bootCauses.count ? bootCauses[v] : String(v) }

    public static let pairSrcNone = 0, pairSrcNod = 1, pairSrcApp = 2
    /// PAIR_OPEN from the app, then a nod (build 0x010F).
    public static let pairSrcAppNod = 3
    public static func pairSourceName(_ src: Int) -> String {
        switch src {
        case pairSrcNone: return "none"
        case pairSrcNod: return "nod"
        case pairSrcApp: return "app (PAIR_OPEN)"
        case pairSrcAppNod: return "app and a nod (PAIR_OPEN)"
        default: return String(src)
        }
    }

    // HEALTH exclude_flags (build 0x0106; starboard board only, 0 on the Desk Pod).
    public static let EXCL_OWN = 0x01, EXCL_OTHER_BOARD = 0x02, EXCL_DESK_POD = 0x04, EXCL_DJI = 0x08, EXCL_DJI_OWN = 0x10
    private static let excludeFlags: [(Int, String)] = [(EXCL_OWN, "own-board"), (EXCL_OTHER_BOARD, "other-board"), (EXCL_DESK_POD, "desk-pod"), (EXCL_DJI, "dji"), (EXCL_DJI_OWN, "dji-own")]
    public static func excludeFlagNames(_ v: Int) -> String { flagNames(v, excludeFlags) }

    // HEALTH reset_reason: nRF52 RESETREAS bits; 0 = power-on or brown-out.
    private static let resetReasons: [(UInt32, String)] = [
        (0x1, "reset-pin"), (0x2, "watchdog"), (0x4, "soft-reset"), (0x8, "lockup"),
        (0x10000, "wake-pin"), (0x20000, "wake-lpcomp"), (0x40000, "wake-debug"), (0x80000, "wake-nfc"), (0x100000, "wake-usb"),
    ]
    public static func resetReasonNames(_ v: UInt32) -> String {
        if v == 0 { return "power-on" }
        var names = resetReasons.filter { v & $0.0 != 0 }.map { $0.1 }
        let rest = v & ~resetReasons.reduce(UInt32(0)) { $0 | $1.0 }
        if rest != 0 { names.append(String(format: "0x%x", rest)) }
        return names.joined(separator: ",")
    }

    public static func parseHealth(_ p: [UInt8]) throws -> Health {
        try need(p, healthLen, "HEALTH")
        return Health(uptimeS: u32(p, 0), buildHash: u16(p, 4), role: Int(p[6]), source: Int(p[7]), confirmed: Int(p[8]),
                      flags: u16(p, 9), bLinkAgeS: u16(p, 11), imuOk: Int(p[13]), dieTempC: i8(p, 14),
                      advPerSPort: u16(p, 15), advPerSStbd: u16(p, 17), loraRssi: i8(p, 19), loraSnr: i8(p, 20),
                      clockOffsetMs: Int32(bitPattern: u32(p, 21)), cfgVersion: Int(p[25]), filterVersion: Int(p[26]),
                      txPolicy: Int(p[27]), errorFlags: Int(p[28]), scanning: Int(p[29]),
                      phoneLost: p.count >= healthLostLen ? u32(p, 30) : nil,
                      ext: p.count >= healthExtLen ? HealthExt(resetReason: u32(p, 34), pairSource: Int(p[38]), nodsIgnored: u16(p, 39),
                                                               excludedPerS: u16(p, 41), excludeFlags: Int(p[43])) : nil,
                      scanLostPerS: p.count >= healthScanLostLen ? u16(p, 44) : nil,
                      power: p.count >= healthPowerLen
                        ? HealthPower(vddMv: u16(p, 46), vddMinMv: u16(p, 48), vddhMv: u16(p, 50), vddhMinMv: u16(p, 52), vbatMv: u16(p, 54),
                                      powerFlags: Int(p[56]), bootCause: Int(p[57]), vbusDrops: Int(p[58])) : nil,
                      keyState: p.count >= healthKeyLen ? Int(p[59]) : nil,
                      imuCal: p.count >= healthCalLen ? HealthImuCal(cal: Int(p[60]), flags: Int(p[61]), hdgQ: Int(p[62])) : nil)
    }

    // KEY_ACK status (build 0x010E). Status 0 is installed (sent only after the key is saved).
    // Status 2 is refused or the save failed. 1, 3 and 4 are reserved (retired); log only.
    public static let KEY_ACK_INSTALLED = 0
    public static let KEY_ACK_REFUSED = 2
    public static let KEY_ACK_LEN = 6

    public struct KeyAck: Sendable, Equatable {
        public let status: Int
        public let keyId: UInt32
        public let channel: Int
    }

    /// KEY_ACK (0x1A), 6 bytes: status u8, key_id u32 LE, channel u8.
    public static func parseKeyAck(_ p: [UInt8]) throws -> KeyAck {
        try need(p, KEY_ACK_LEN, "KEY_ACK")
        return KeyAck(status: Int(p[0]), keyId: u32(p, 1), channel: Int(p[5]))
    }

    /// POD_KEYS flags bit 0: a shared key from older firmware is on channel 1. Bit 1 is reserved and ignored.
    public static let POD_KEYS_LEGACY = 0x01
    public static let podKeysHeaderLen = 12
    public static let podKeyEntryLen = 11

    /// One Desk Pod channel table. Bytes 7..10 are reserved and not stored. `legacy` is flags bit 0.
    public struct PodKeys: Sendable, Equatable {
        public let flags: Int
        public let max: Int
        public let legacyKeyId: UInt32
        public let pods: [PodKey]
        public var legacy: Bool { flags & BtrxProtocol.POD_KEYS_LEGACY != 0 }
        public init(flags: Int, max: Int, legacyKeyId: UInt32, pods: [PodKey]) {
            self.flags = flags; self.max = max; self.legacyKeyId = legacyKeyId; self.pods = pods
        }
    }

    /// One pod in a POD_KEYS table. `ch` is the channel index to use when `state` is 0 or 1; 0 means no working key yet.
    public struct PodKey: Sendable, Equatable {
        public let node: UInt32
        public let ch: Int
        public let keyId: UInt32
        public let pendCh: Int
        public let state: Int
        public init(node: UInt32, ch: Int, keyId: UInt32, pendCh: Int, state: Int) {
            self.node = node; self.ch = ch; self.keyId = keyId; self.pendCh = pendCh; self.state = state
        }
    }

    /// POD_KEYS payload. Rejects a payload shorter than 12 bytes, ver other than 1, or shorter than 12 + 11·n.
    /// n above 6 is accepted when the bytes are all there. Bytes 7..10 are skipped.
    public static func parsePodKeys(_ p: [UInt8]) throws -> PodKeys {
        try need(p, podKeysHeaderLen, "POD_KEYS")
        let ver = Int(p[0])
        if ver != 1 { throw PayloadError(message: "POD_KEYS version \(ver)") }
        let n = Int(p[11])
        let needLen = podKeysHeaderLen + podKeyEntryLen * n
        if p.count < needLen { throw PayloadError(message: "POD_KEYS payload too short (\(p.count) < \(needLen))") }
        var pods: [PodKey] = []
        pods.reserveCapacity(n)
        for i in 0..<n {
            let o = podKeysHeaderLen + podKeyEntryLen * i
            pods.append(PodKey(node: u32(p, o), ch: Int(p[o + 4]), keyId: u32(p, o + 5), pendCh: Int(p[o + 9]), state: Int(p[o + 10])))
        }
        return PodKeys(flags: Int(p[1]), max: Int(p[2]), legacyKeyId: u32(p, 3), pods: pods)
    }

    /// App → Desk Pod: empty POD_KEYS, pod_id 0.
    public static func podKeysRequestFrame(seq: Int) -> [UInt8] { encodeFrame(POD_KEYS, seq: seq, podId: 0) }

    /// App → Desk Pod: POD_FORGET, pod_id 0, u32 LE node. `0xFFFFFFFF` forgets the legacy shared key.
    public static func podForgetFrame(seq: Int, node: UInt32) -> [UInt8] {
        var payload = [UInt8](repeating: 0, count: 4)
        putU32(&payload, 0, node)
        return encodeFrame(POD_FORGET, seq: seq, podId: 0, payload: payload)
    }

    public static func keyAckStatusName(_ status: Int) -> String {
        switch status {
        case KEY_ACK_INSTALLED: return "installed (saved)"
        case KEY_ACK_REFUSED: return "refused or save failed"
        case 1, 3, 4: return "reserved (retired)"
        default: return String(status)
        }
    }

    /// KEY_SET header only (ver, index, key_id). The key bytes are never read into a log.
    public struct KeySet: Sendable, Equatable {
        public let ver: Int
        public let index: Int
        public let keyId: UInt32
    }

    public static func parseKeySet(_ p: [UInt8]) throws -> KeySet {
        try need(p, 6, "KEY_SET")
        return KeySet(ver: Int(p[0]), index: Int(p[1]), keyId: u32(p, 2))
    }

    /// TIME_PING payload (protocol.py pack_time): ping_seq, 0, t1, t2 = 0, t3 = 0, u16 0.
    public static func timePingPayload(pingSeq: Int, t1Ms: UInt32) -> [UInt8] {
        var out = [UInt8](repeating: 0, count: 16)
        out[0] = UInt8(truncatingIfNeeded: pingSeq)
        putU32(&out, 2, t1Ms)
        return out
    }

    public static func timePingFrame(seq: Int, podId: UInt32, pingSeq: Int, t1Ms: UInt32) -> [UInt8] {
        encodeFrame(TIME_PING, seq: seq, podId: podId, payload: timePingPayload(pingSeq: pingSeq, t1Ms: t1Ms))
    }

    public static let detectHeaderLen = 11
    public static let detectRecordLen = 29
    public static let detectMaxRecords = 7
    public static let uuid16RemoteID = 0xFFFA

    public struct DetectRecord: Sendable, Equatable {
        public let ageMs: Int, windowDs: Int
        /// Bluetooth address, least significant byte first as on the wire.
        public let macLsbFirst: [UInt8]
        public let meta: Int, rssiPort: Int, rssiStbd: Int, hits: Int, companyId: Int
        public let fpHash: Int, rxMask: Int, pduType: Int, mfgLen: Int, mfg: [UInt8], uuid16: Int
        public var addressType: Int { meta & 0x03 }
        public var deviceClass: Int { (meta >> 2) & 0x0F }
        public var longRange: Bool { meta & 0x40 != 0 }
        public var hasManufacturerData: Bool { meta & 0x80 != 0 }
        public var isRemoteID: Bool { uuid16 == BtrxProtocol.uuid16RemoteID }
        public var address: String { macLsbFirst.reversed().map { String(format: "%02X", $0) }.joined(separator: ":") }
        /// Last 4 characters of the address (decision 3): never log or show the full address.
        public var addressTail: String { String(address.replacingOccurrences(of: ":", with: "").suffix(4)) }
    }

    public struct Detect: Sendable, Equatable {
        public let windowEndMs: UInt32, rollX2: Int, pitchX2: Int, rollRateDps: Int
        public let attitudeFlags: Int, tiltCode: Int, records: [DetectRecord]
        public var tilted: Bool { attitudeFlags & 0x01 != 0 }
        public var imuOk: Bool { attitudeFlags & 0x02 != 0 }
        public var imuMissing: Bool { attitudeFlags & 0x04 != 0 }
    }

    public static func parseDetect(_ p: [UInt8]) throws -> Detect {
        try need(p, detectHeaderLen, "DETECT")
        let n = Int(p[10])
        if n > detectMaxRecords || p.count < detectHeaderLen + n * detectRecordLen { throw PayloadError(message: "DETECT payload truncated") }
        let records = (0..<n).map { i -> DetectRecord in
            let o = detectHeaderLen + i * detectRecordLen
            let mfgLen = Int(p[o + 18])
            return DetectRecord(ageMs: u16(p, o), windowDs: Int(p[o + 2]), macLsbFirst: Array(p[(o + 3)..<(o + 9)]),
                                meta: Int(p[o + 9]), rssiPort: i8(p, o + 10), rssiStbd: i8(p, o + 11), hits: Int(p[o + 12]),
                                companyId: u16(p, o + 13), fpHash: Int(p[o + 15]), rxMask: Int(p[o + 16]), pduType: Int(p[o + 17]),
                                mfgLen: mfgLen, mfg: Array(p[(o + 19)..<(o + 19 + min(mfgLen, 8))]), uuid16: u16(p, o + 27))
        }
        return Detect(windowEndMs: u32(p, 0), rollX2: i8(p, 4), pitchX2: i8(p, 5), rollRateDps: i16(p, 6),
                      attitudeFlags: Int(p[8]), tiltCode: Int(p[9]), records: records)
    }

    public static let DETECT2_HDR_LEN = 12
    public static let DETECT2_DIGEST_LEN = 18
    public static let DETECT2_FULL_MIN = 20
    public static let DETECT2_MAX_REC = 11
    public static let DETECT_ACK_MAX = 24
    public static let DETECT_ACK_ENT = 9
    public static let ADV_CAP = 31
    public static let DACK_HAVE = 0
    public static let DACK_NEED_FULL = 1
    public static let D2_ADDR_MASK = 0x03
    public static let D2_PDU_MASK = 0x0C
    public static let D2_CODED = 0x10
    public static let D2_VARIED = 0x20
    public static let D2_FULL = 0x80

    public struct Detect2Record: Sendable {
        public let addrType: Int, pdu: Int, coded: Bool, varied: Bool, full: Bool
        /// Bluetooth address, least significant byte first as on the wire. Not for logs or the screen.
        public let macLsbFirst: [UInt8]
        public let infoHash: Int, ageMs: Int, spanDs: Int
        public let rssiPort: Int, rssiStbd: Int, peakRssi: Int, hitsPort: Int, hitsStbd: Int
        public let adv: [UInt8], rsp: [UInt8]

        public init(addrType: Int, pdu: Int, coded: Bool, varied: Bool, full: Bool, macLsbFirst: [UInt8],
                    infoHash: Int, ageMs: Int, spanDs: Int, rssiPort: Int, rssiStbd: Int, peakRssi: Int,
                    hitsPort: Int, hitsStbd: Int, adv: [UInt8], rsp: [UInt8]) {
            self.addrType = addrType; self.pdu = pdu; self.coded = coded; self.varied = varied; self.full = full
            self.macLsbFirst = macLsbFirst; self.infoHash = infoHash; self.ageMs = ageMs; self.spanDs = spanDs
            self.rssiPort = rssiPort; self.rssiStbd = rssiStbd; self.peakRssi = peakRssi
            self.hitsPort = hitsPort; self.hitsStbd = hitsStbd; self.adv = adv; self.rsp = rsp
        }
    }

    public struct Detect2: Sendable {
        public let windowEndMs: UInt32, rollX2: Int, pitchX2: Int, rollRateDps: Int
        public let attitudeFlags: Int, tiltCode: Int, n: Int, nSeen: Int
        public let records: [Detect2Record]
    }

    /// DETECT2 (0x78). A record is skipped when it is shorter than a digest, a full record is
    /// shorter than 20 bytes, or adv_len/rsp_len exceed 31 or their own record. Bytes after the
    /// known fields are skipped by the record's own length. Stops at `n` records or the payload end.
    public static func parseDetect2(_ p: [UInt8]) throws -> Detect2 {
        try need(p, DETECT2_HDR_LEN, "DETECT2")
        let n = Int(p[10])
        var records: [Detect2Record] = []
        var o = DETECT2_HDR_LEN
        var got = 0
        while got < n && o < p.count {
            let size = Int(p[o]) + 1
            if o + size > p.count { break }
            if let rec = parseDetect2Record(p, o, size) { records.append(rec) }
            o += size
            got += 1
        }
        return Detect2(windowEndMs: u32(p, 0), rollX2: i8(p, 4), pitchX2: i8(p, 5), rollRateDps: i16(p, 6),
                       attitudeFlags: Int(p[8]), tiltCode: Int(p[9]), n: n, nSeen: Int(p[11]), records: records)
    }

    private static func parseDetect2Record(_ p: [UInt8], _ o: Int, _ size: Int) -> Detect2Record? {
        if size < DETECT2_DIGEST_LEN { return nil }
        let meta = Int(p[o + 1])
        let full = meta & D2_FULL != 0
        if full && size < DETECT2_FULL_MIN { return nil }
        var adv: [UInt8] = []
        var rsp: [UInt8] = []
        if full {
            let advLen = Int(p[o + 18])
            if advLen > ADV_CAP || 19 + advLen + 1 > size { return nil }
            let rspLen = Int(p[o + 19 + advLen])
            if rspLen > ADV_CAP || 20 + advLen + rspLen > size { return nil }
            adv = Array(p[(o + 19)..<(o + 19 + advLen)])
            rsp = Array(p[(o + 20 + advLen)..<(o + 20 + advLen + rspLen)])
        }
        return Detect2Record(addrType: meta & D2_ADDR_MASK, pdu: (meta & D2_PDU_MASK) >> 2,
                             coded: meta & D2_CODED != 0, varied: meta & D2_VARIED != 0, full: full,
                             macLsbFirst: Array(p[(o + 2)..<(o + 8)]), infoHash: u16(p, o + 8), ageMs: u16(p, o + 10),
                             spanDs: Int(p[o + 12]), rssiPort: i8(p, o + 13), rssiStbd: i8(p, o + 14), peakRssi: i8(p, o + 15),
                             hitsPort: Int(p[o + 16]), hitsStbd: Int(p[o + 17]), adv: adv, rsp: rsp)
    }

    public struct DetectAck: Sendable {
        public let op: Int
        public let entries: [DetectAckEntry]
        public var n: Int { entries.count }
    }

    /// One DETECT_ACK entry. The address is for the frame only.
    public struct DetectAckEntry: Sendable {
        public let addrType: Int
        public let macLsbFirst: [UInt8]
        public let infoHash: Int
        public init(addrType: Int, macLsbFirst: [UInt8], infoHash: Int) {
            self.addrType = addrType; self.macLsbFirst = macLsbFirst; self.infoHash = infoHash
        }
    }

    public static func parseDetectAck(_ p: [UInt8]) throws -> DetectAck {
        try need(p, 2, "DETECT_ACK")
        let n = Int(p[1])
        if n > DETECT_ACK_MAX || p.count < 2 + n * DETECT_ACK_ENT { throw PayloadError(message: "DETECT_ACK payload truncated") }
        let entries = (0..<n).map { i -> DetectAckEntry in
            let q = 2 + i * DETECT_ACK_ENT
            return DetectAckEntry(addrType: Int(p[q]), macLsbFirst: Array(p[(q + 1)..<(q + 7)]), infoHash: u16(p, q + 7))
        }
        return DetectAck(op: Int(p[0]), entries: entries)
    }

    public static func detectAckPayload(op: Int, entries: [DetectAckEntry]) -> [UInt8] {
        let n = min(entries.count, DETECT_ACK_MAX)
        var out = [UInt8](repeating: 0, count: 2 + n * DETECT_ACK_ENT)
        out[0] = UInt8(truncatingIfNeeded: op)
        out[1] = UInt8(n)
        for i in 0..<n {
            let e = entries[i]
            let q = 2 + i * DETECT_ACK_ENT
            out[q] = UInt8(truncatingIfNeeded: e.addrType)
            for b in 0..<min(6, e.macLsbFirst.count) { out[q + 1 + b] = e.macLsbFirst[b] }
            out[q + 7] = UInt8(e.infoHash & 0xFF)
            out[q + 8] = UInt8((e.infoHash >> 8) & 0xFF)
        }
        return out
    }

    public static func detectAckFrame(seq: Int, podId: UInt32, op: Int, entries: [DetectAckEntry]) -> [UInt8] {
        encodeFrame(DETECT_ACK, seq: seq, podId: podId, payload: detectAckPayload(op: op, entries: entries))
    }

    public static let steerLen = 27
    /// STEER RSSI value for "not heard on this patch".
    public static let rssiNotHeard = -128

    /// STEER (0x73), 27 bytes, firmware/PROTOCOL.md "STEER": the single strongest source
    /// in the pod's last 1 s window. Port is pod B (the IMU board), starboard pod A; port
    /// stronger means the source is to the left.
    public struct Steer: Sendable, Equatable {
        public let steerSeq: Int, flags: Int, windowEndMs: UInt32, ageMs: Int, srcId: Int
        public let rssiPort: Int, rssiStbd: Int, peakRssi: Int, hitsPort: Int, hitsStbd: Int
        public let companyId: Int, devClass: Int, addrType: Int
        /// Address as received, least significant byte first (as in DETECT).
        public let macLsbFirst: [UInt8]
        public let rollX2: Int, pitchX2: Int
        /// Build 0x0103 multi-source records (byte 27 count 1-2); empty for 27-byte frames.
        public let extras: [SteerExtra]
        /// Byte 27 bits 4-7 (record format); 0 for 27-byte frames.
        public let extFormat: Int
        /// The extension was present but unreadable: only bytes 0-26 were used.
        public let extTruncated: Bool
        /// Format 2 gyro yaw (firmware 0x010C); nil when the format is not 2 or the length does not fit.
        public let yaw: GyroYaw?

        public init(steerSeq: Int, flags: Int, windowEndMs: UInt32, ageMs: Int, srcId: Int, rssiPort: Int, rssiStbd: Int,
                    peakRssi: Int, hitsPort: Int, hitsStbd: Int, companyId: Int, devClass: Int, addrType: Int,
                    macLsbFirst: [UInt8], rollX2: Int, pitchX2: Int,
                    extras: [SteerExtra] = [], extFormat: Int = 0, extTruncated: Bool = false, yaw: GyroYaw? = nil) {
            self.extras = extras; self.extFormat = extFormat; self.extTruncated = extTruncated; self.yaw = yaw
            self.steerSeq = steerSeq; self.flags = flags; self.windowEndMs = windowEndMs; self.ageMs = ageMs; self.srcId = srcId
            self.rssiPort = rssiPort; self.rssiStbd = rssiStbd; self.peakRssi = peakRssi; self.hitsPort = hitsPort; self.hitsStbd = hitsStbd
            self.companyId = companyId; self.devClass = devClass; self.addrType = addrType; self.macLsbFirst = macLsbFirst
            self.rollX2 = rollX2; self.pitchX2 = pitchX2
        }

        public var target: Bool { flags & BtrxProtocol.STEER_F_TARGET != 0 }
        public var newSource: Bool { flags & BtrxProtocol.STEER_F_NEW != 0 }
        public var linked: Bool { flags & BtrxProtocol.STEER_F_LINKED != 0 }
        public var gated: Bool { flags & BtrxProtocol.STEER_F_GATED != 0 }
        public var imuOk: Bool { flags & BtrxProtocol.STEER_F_IMU_OK != 0 }
        public var muted: Bool { flags & BtrxProtocol.STEER_F_MUTED != 0 }
        /// Bit 6 (firmware 0x0102): a saved IMU calibration is in use.
        public var imuCal: Bool { flags & BtrxProtocol.STEER_F_IMU_CAL != 0 }
        public var portHeard: Bool { rssiPort != BtrxProtocol.rssiNotHeard }
        public var stbdHeard: Bool { rssiStbd != BtrxProtocol.rssiNotHeard }
        /// Pod B (the port patch and the IMU) is missing from this report: port not heard and
        /// the IMU-ok flag clear. That is the board-to-board link, not a direction. Same as Android.
        public var portBoardSilent: Bool { !portHeard && !imuOk }
        /// Last 4 characters of the address: never log or show the full address.
        public var addressTail: String { String(macLsbFirst.reversed().map { String(format: "%02X", $0) }.joined().suffix(4)) }
    }

    /// One extra STEER source record (build 0x0103, PROTOCOL.md "STEER" multi-source): 6 bytes
    /// src_id u16, rssi_port i8, rssi_stbd i8, hits nibbles (port low, stbd high), rflags
    /// (bit 0 new, bit 1 linked, bits 2-4 class). No address. Same as Android.
    public struct SteerExtra: Sendable, Equatable {
        public let srcId: Int, rssiPort: Int, rssiStbd: Int, hitsPort: Int, hitsStbd: Int
        public let newSource: Bool, linked: Bool, devClass: Int
    }

    public static let steerExtraLen = 6
    public static let steerMaxExtras = 2
    public static let steerYawLen = 10
    /// t_off_ms in a format-2 yaw block: cable clock sync not ready.
    public static let yawTOffUnknown = -32768
    public static let YAW_F_RUNNING = 0x01, YAW_F_BIAS = 0x02, YAW_F_STILL = 0x04
    public static let YAW_F_REG = 0x08, YAW_F_LOST = 0x10, YAW_EPOCH_SHIFT = 5

    /// 10-byte STEER format-2 gyro yaw (PROTOCOL.md "Gyro yaw"), little-endian.
    /// Yaw grows as the nose turns right (DJI sense). Unwrapped = turns * 360 + yawX10 / 10.
    public struct GyroYaw: Sendable, Equatable {
        public let yawX10: Int, yawFixedX10: Int, biasZMdps: Int
        public let tOffMs: Int, turns: Int, yflags: Int
        public var sampleReady: Bool { tOffMs != BtrxProtocol.yawTOffUnknown }
        /// window_end_ms + t_off_ms on pod A's clock; nil when `tOffMs` is unknown.
        public func sampleMs(_ windowEndMs: UInt32) -> Int64? {
            sampleReady ? Int64(windowEndMs) + Int64(tOffMs) : nil
        }
        public var unwrappedDeg: Double { Double(turns) * 360.0 + Double(yawX10) / 10.0 }
        public var epoch: Int { (yflags >> BtrxProtocol.YAW_EPOCH_SHIFT) & 0x07 }
        public init(yawX10: Int, yawFixedX10: Int, biasZMdps: Int, tOffMs: Int, turns: Int, yflags: Int) {
            self.yawX10 = yawX10; self.yawFixedX10 = yawFixedX10; self.biasZMdps = biasZMdps
            self.tOffMs = tOffMs; self.turns = turns; self.yflags = yflags
        }
    }

    /// Format 2 yaw: count 0 and len 38, or record tails summing to exactly 10 bytes
    /// (rec_len 16 with one extra, 11 with two). Any other length means no yaw.
    public static func extractSteerYaw(_ p: [UInt8], format: Int, count: Int) -> GyroYaw? {
        guard format == 2 else { return nil }
        var yaw = [UInt8](repeating: 0, count: steerYawLen)
        if count == 0 {
            guard p.count == steerLen + 1 + steerYawLen else { return nil }
            yaw = Array(p[(steerLen + 1)..<(steerLen + 1 + steerYawLen)])
        } else {
            guard count <= steerMaxExtras else { return nil }
            let recLen = (p.count - (steerLen + 1)) / count
            guard recLen >= steerExtraLen, (recLen - steerExtraLen) * count == steerYawLen else { return nil }
            let tail = recLen - steerExtraLen
            var o = 0
            for i in 0..<count {
                let start = steerLen + 1 + i * recLen + steerExtraLen
                yaw.replaceSubrange(o..<(o + tail), with: p[start..<(start + tail)])
                o += tail
            }
        }
        return GyroYaw(yawX10: u16(yaw, 0), yawFixedX10: u16(yaw, 2), biasZMdps: i16(yaw, 4),
                       tOffMs: i16(yaw, 6), turns: i8(yaw, 8), yflags: Int(yaw[9]))
    }

    public static func parseSteer(_ p: [UInt8]) throws -> Steer {
        try need(p, steerLen, "STEER")
        var extras: [SteerExtra] = []
        var format = 0
        var truncated = false
        var count = 0
        if p.count > steerLen {
            let ext = Int(p[steerLen])
            count = ext & 0x0F
            format = ext >> 4
            // Same rules as btrx_bearing_parse_steer: extras only with a target and format >= 1.
            if Int(p[1]) & STEER_F_TARGET != 0 && format != 0 && count > 0 {
                let recLen = (p.count - (steerLen + 1)) / count
                if count > steerMaxExtras || recLen < steerExtraLen {
                    truncated = true
                } else {
                    extras = (0..<count).map { i in
                        let o = steerLen + 1 + i * recLen
                        let hits = Int(p[o + 4]), rf = Int(p[o + 5])
                        return SteerExtra(srcId: u16(p, o), rssiPort: i8(p, o + 2), rssiStbd: i8(p, o + 3),
                                          hitsPort: hits & 0x0F, hitsStbd: hits >> 4,
                                          newSource: rf & 0x01 != 0, linked: rf & 0x02 != 0, devClass: (rf >> 2) & 0x07)
                    }
                }
            }
        }
        let yaw = (format == 2 && !truncated) ? extractSteerYaw(p, format: format, count: count) : nil
        return Steer(steerSeq: Int(p[0]), flags: Int(p[1]), windowEndMs: u32(p, 2), ageMs: u16(p, 6), srcId: u16(p, 8),
                     rssiPort: i8(p, 10), rssiStbd: i8(p, 11), peakRssi: i8(p, 12), hitsPort: Int(p[13]), hitsStbd: Int(p[14]),
                     companyId: u16(p, 15), devClass: Int(p[17]), addrType: Int(p[18]), macLsbFirst: Array(p[19..<25]),
                     rollX2: i8(p, 25), pitchX2: i8(p, 26), extras: extras, extFormat: format, extTruncated: truncated, yaw: yaw)
    }

    /// STEER encoder (protocol.py pack_steer), for tests and the bench simulator.
    public static func steerPayload(_ s: Steer) -> [UInt8] {
        var out = [UInt8](repeating: 0, count: steerLen)
        func b(_ v: Int) -> UInt8 { UInt8(truncatingIfNeeded: v) }
        out[0] = b(s.steerSeq); out[1] = b(s.flags)
        putU32(&out, 2, s.windowEndMs)
        out[6] = b(s.ageMs); out[7] = b(s.ageMs >> 8)
        out[8] = b(s.srcId); out[9] = b(s.srcId >> 8)
        out[10] = b(s.rssiPort); out[11] = b(s.rssiStbd); out[12] = b(s.peakRssi)
        out[13] = b(s.hitsPort); out[14] = b(s.hitsStbd)
        out[15] = b(s.companyId); out[16] = b(s.companyId >> 8)
        out[17] = b(s.devClass); out[18] = b(s.addrType)
        for (i, v) in s.macLsbFirst.prefix(6).enumerated() { out[19 + i] = v }
        out[25] = b(s.rollX2); out[26] = b(s.pitchX2)
        return out
    }

    public struct SteerMute: Sendable, Equatable {
        public let op: Int, srcId: Int
        public init(op: Int, srcId: Int) { self.op = op; self.srcId = srcId }
    }

    public static func parseSteerMute(_ p: [UInt8]) throws -> SteerMute {
        try need(p, 3, "STEER_MUTE")
        return SteerMute(op: Int(p[0]), srcId: u16(p, 1))
    }

    public static func muteOpName(_ op: Int) -> String {
        switch op {
        case MUTE_CLEAR: return "clear"
        case MUTE_ADD: return "add"
        case MUTE_REMOVE: return "remove"
        case MUTE_IGNORE: return "ignore"
        case MUTE_UNIGNORE: return "unignore"
        default: return String(op)
        }
    }

    public static func imuCalOpName(_ op: Int) -> String {
        switch op {
        case IMUCAL_OP_CLEAR: return "clear"
        case IMUCAL_OP_LEVEL: return "level"
        case IMUCAL_OP_STBD: return "starboard"
        case IMUCAL_OP_QUERY: return "status"
        case IMUCAL_OP_SESSION: return "compass session"
        case IMUCAL_OP_SESSION_END: return "end compass session"
        default: return String(op)
        }
    }

    /// Short status names, as protocol.py IMUCAL_STATUS_NAME (logs; the screen uses BtrxImuCal.statusText).
    public static func imuCalStatusName(_ status: Int) -> String {
        switch status {
        case IMUCAL_OK: return "ok"
        case IMUCAL_MOTION: return "too much motion"
        case IMUCAL_TILT_SMALL: return "tilt too small"
        case IMUCAL_NOT_LEVEL: return "not level"
        case IMUCAL_NEED_LEVEL: return "needs level first"
        case IMUCAL_NO_IMU: return "no IMU"
        case IMUCAL_NOT_ROLL: return "not a roll"
        case IMUCAL_BAD_OP: return "bad op"
        case IMUCAL_SAVE_FAIL: return "worked out but not saved"
        case IMUCAL_BUSY: return "still measuring"
        case IMUCAL_NO_COMPASS: return "no compass"
        case IMUCAL_FIELD_DISTURBED: return "field disturbed or chip error"
        case IMUCAL_SESSION_TIMEOUT: return "session timed out"
        case IMUCAL_NO_SESSION: return "no session"
        default: return String(status)
        }
    }

    public static let imuCalLen = 2
    /// Op 4 with an airframe tag: op, tag, airframe u16 LE.
    public static let imuCalAirframeLen = 4
    public static let imuCalAckLen = 15
    /// BNO055 IMU_CAL_ACK (build 0x010F): the 15-byte form plus cal, hdg_q, airframe, ref_ut.
    public static let imuCalAck2Len = 20

    /// `airframe` is set only when the payload is at least 4 bytes (0 means none, and is still present).
    public struct ImuCal: Sendable, Equatable {
        public let op: Int, tag: Int
        public let airframe: Int?
        public init(op: Int, tag: Int, airframe: Int? = nil) {
            self.op = op; self.tag = tag; self.airframe = airframe
        }
    }

    /// IMU_CAL (0x75), 2 bytes: op, tag; 4 when op 4 carries an airframe tag. Logged when the app sends it.
    public static func parseImuCal(_ p: [UInt8]) throws -> ImuCal {
        try need(p, imuCalLen, "IMU_CAL")
        return ImuCal(op: Int(p[0]), tag: Int(p[1]), airframe: p.count >= imuCalAirframeLen ? u16(p, 2) : nil)
    }

    /// IMU_CAL_ACK (0x76), 15 bytes little-endian (PROTOCOL.md "IMU_CAL"): pod B's answer,
    /// relayed by pod A (or pod A's own "no IMU"). `<BBBBbbBBBhhh`: op, tag, status, flags,
    /// roll_x2, pitch_x2, tilt_x2, face, y_points, gyro_bias_x10[3].
    public struct ImuCalAck: Sendable, Equatable {
        public let op: Int, tag: Int, status: Int, flags: Int
        public let rollX2: Int, pitchX2: Int, tiltX2: Int, face: Int, yPoints: Int
        public let gyroBiasX10: [Int]
        /// Chip calibration (build 0x010F, 20-byte form). Nil on the 15-byte form: unknown, never 0.
        public let cal: Int?
        /// Heading quality 0-3. Nil on the 15-byte form.
        public let hdgQ: Int?
        /// Airframe tag of the open session, else of the saved calibration. 0 means none. Nil on the 15-byte form.
        public let airframe: Int?
        /// Reference field, microtesla. 0 means none. Nil on the 15-byte form.
        public let refUt: Int?

        public init(op: Int, tag: Int, status: Int, flags: Int, rollX2: Int, pitchX2: Int, tiltX2: Int, face: Int, yPoints: Int, gyroBiasX10: [Int],
                    cal: Int? = nil, hdgQ: Int? = nil, airframe: Int? = nil, refUt: Int? = nil) {
            self.op = op; self.tag = tag; self.status = status; self.flags = flags
            self.rollX2 = rollX2; self.pitchX2 = pitchX2; self.tiltX2 = tiltX2; self.face = face; self.yPoints = yPoints
            self.gyroBiasX10 = gyroBiasX10
            self.cal = cal; self.hdgQ = hdgQ; self.airframe = airframe; self.refUt = refUt
        }

        public var calibrated: Bool { flags & BtrxProtocol.IMUCAL_F_CALIBRATED != 0 }
        public var levelHeld: Bool { flags & BtrxProtocol.IMUCAL_F_LEVEL_HELD != 0 }
        public var imuOk: Bool { flags & BtrxProtocol.IMUCAL_F_IMU_OK != 0 }
        public var sessionOpen: Bool { flags & BtrxProtocol.IMUCAL_F_SESSION != 0 }
        public var compassSaved: Bool { flags & BtrxProtocol.IMUCAL_F_COMPASS_SAVED != 0 }
        public var trusted: Bool { flags & BtrxProtocol.IMUCAL_F_TRUSTED != 0 }
        public var repeatPartA: Bool { flags & BtrxProtocol.IMUCAL_F_REPEAT_PART_A != 0 }
    }

    public static func parseImuCalAck(_ p: [UInt8]) throws -> ImuCalAck {
        try need(p, imuCalAckLen, "IMU_CAL_ACK")
        let ext = p.count >= imuCalAck2Len
        return ImuCalAck(op: Int(p[0]), tag: Int(p[1]), status: Int(p[2]), flags: Int(p[3]),
                         rollX2: i8(p, 4), pitchX2: i8(p, 5), tiltX2: Int(p[6]), face: Int(p[7]), yPoints: Int(p[8]),
                         gyroBiasX10: [i16(p, 9), i16(p, 11), i16(p, 13)],
                         cal: ext ? Int(p[15]) : nil, hdgQ: ext ? Int(p[16]) : nil,
                         airframe: ext ? u16(p, 17) : nil, refUt: ext ? Int(p[19]) : nil)
    }

    /// IMU_CAL_ACK encoder (protocol.py pack_imu_cal_ack), for tests. 20 bytes when any extended field is present.
    public static func imuCalAckPayload(_ a: ImuCalAck) -> [UInt8] {
        func b(_ v: Int) -> UInt8 { UInt8(truncatingIfNeeded: v) }
        var out: [UInt8] = [b(a.op), b(a.tag), b(a.status), b(a.flags), b(a.rollX2), b(a.pitchX2), b(a.tiltX2), b(a.face), b(a.yPoints)]
        for i in 0..<3 {
            let g = i < a.gyroBiasX10.count ? a.gyroBiasX10[i] : 0
            out.append(b(g)); out.append(b(g >> 8))
        }
        let ext = a.cal != nil || a.hdgQ != nil || a.airframe != nil || a.refUt != nil
        if ext {
            let air = a.airframe ?? 0
            out.append(b(a.cal ?? 0)); out.append(b(a.hdgQ ?? 0))
            out.append(b(air)); out.append(b(air >> 8)); out.append(b(a.refUt ?? 0))
        }
        return out
    }

    public static func imuFaceName(_ face: Int) -> String {
        switch face { case 0: return "up"; case 1: return "down"; default: return "?" }
    }

    public static func imuYName(_ y: Int) -> String {
        switch y { case 0: return "fwd"; case 1: return "aft"; case 2: return "port"; case 3: return "stbd"; default: return "?" }
    }

    public static func imuCalFlagNames(_ flags: Int) -> String {
        var names: [String] = []
        if flags & IMUCAL_F_CALIBRATED != 0 { names.append("calibrated") }
        if flags & IMUCAL_F_LEVEL_HELD != 0 { names.append("level-held") }
        if flags & IMUCAL_F_IMU_OK != 0 { names.append("imu") }
        if flags & IMUCAL_F_SESSION != 0 { names.append("session") }
        if flags & IMUCAL_F_COMPASS_SAVED != 0 { names.append("compass-saved") }
        if flags & IMUCAL_F_TRUSTED != 0 { names.append("trusted") }
        if flags & IMUCAL_F_REPEAT_PART_A != 0 { names.append("recheck-mount") }
        return names.isEmpty ? "none" : names.joined(separator: ",")
    }

    /// BNO055 calibration nibbles: bits 6-7 system, 4-5 gyro, 2-3 accelerometer, 0-1 magnetometer.
    public static func calSys(_ cal: Int) -> Int { (cal >> 6) & 3 }
    public static func calGyro(_ cal: Int) -> Int { (cal >> 4) & 3 }
    public static func calAccel(_ cal: Int) -> Int { (cal >> 2) & 3 }
    public static func calMag(_ cal: Int) -> Int { cal & 3 }
    public static func calQuad(_ cal: Int) -> String { "\(calSys(cal))/\(calGyro(cal))/\(calAccel(cal))/\(calMag(cal))" }

    /// Heading quality 0-3. Anything else is the number, so a stray value stays visible.
    public static func hdgQName(_ q: Int) -> String {
        switch q {
        case 0: return "none"
        case 1: return "poor"
        case 2: return "fair"
        case 3: return "good"
        default: return String(q)
        }
    }

    // MARK: ORIENT (0x77), 17 bytes: t_ms u32 LE, then the 13-byte orientation block

    public static let orientLen = 17
    public static let ORI_HEADING_NONE = 0xFFFF
    public static let ORI_F_OK = 0x01
    public static let ORI_F_MAGNETIC = 0x02
    public static let ORI_F_MAG_CAL = 0x04
    public static let ORI_F_FULL_CAL = 0x08
    public static let ORI_F_RESTORED = 0x10
    public static let ORI_F_SYS_ERROR = 0x20
    public static let ORI_F_FIELD_OFF = 0x40
    public static let ORI_F_TRUSTED = 0x80
    private static let orientFlags: [(Int, String)] = [
        (ORI_F_OK, "ok"), (ORI_F_MAGNETIC, "magnetic"), (ORI_F_MAG_CAL, "mag-cal"), (ORI_F_FULL_CAL, "full-cal"),
        (ORI_F_RESTORED, "restored"), (ORI_F_SYS_ERROR, "sys-error"), (ORI_F_FIELD_OFF, "field-off"), (ORI_F_TRUSTED, "trusted"),
    ]
    public static func orientFlagNames(_ flags: Int) -> String { flagNames(flags, orientFlags) }

    public struct Orient: Sendable, Equatable {
        public let tMs: Int64
        public let flags: Int
        public let cal: Int
        public let magUt: Int
        /// Nil when the pod sends 0xFFFF (no heading yet).
        public let headingX10: Int?
        /// Quaternion w, x, y, z, 16384 per unit.
        public let q: [Int]

        public init(tMs: Int64, flags: Int, cal: Int, magUt: Int, headingX10: Int?, q: [Int]) {
            self.tMs = tMs; self.flags = flags; self.cal = cal; self.magUt = magUt; self.headingX10 = headingX10; self.q = q
        }

        public var ok: Bool { flags & BtrxProtocol.ORI_F_OK != 0 }
        public var magnetic: Bool { flags & BtrxProtocol.ORI_F_MAGNETIC != 0 }
        public var magCal3: Bool { flags & BtrxProtocol.ORI_F_MAG_CAL != 0 }
        public var fullCal3: Bool { flags & BtrxProtocol.ORI_F_FULL_CAL != 0 }
        public var restored: Bool { flags & BtrxProtocol.ORI_F_RESTORED != 0 }
        public var sysError: Bool { flags & BtrxProtocol.ORI_F_SYS_ERROR != 0 }
        public var fieldOff: Bool { flags & BtrxProtocol.ORI_F_FIELD_OFF != 0 }
        public var trusted: Bool { flags & BtrxProtocol.ORI_F_TRUSTED != 0 }
        public var headingDeg: Double? { headingX10.map { Double($0) / 10.0 } }
    }

    public static func parseOrient(_ p: [UInt8]) throws -> Orient {
        try need(p, orientLen, "ORIENT")
        let heading = u16(p, 7)
        return Orient(tMs: Int64(u32(p, 0)), flags: Int(p[4]), cal: Int(p[5]), magUt: Int(p[6]),
                      headingX10: heading == ORI_HEADING_NONE ? nil : heading,
                      q: [i16(p, 9), i16(p, 11), i16(p, 13), i16(p, 15)])
    }

    /// ORIENT encoder, for tests.
    public static func orientPayload(_ o: Orient) -> [UInt8] {
        func b(_ v: Int) -> UInt8 { UInt8(truncatingIfNeeded: v) }
        var out = [UInt8](repeating: 0, count: orientLen)
        putU32(&out, 0, UInt32(truncatingIfNeeded: o.tMs))
        out[4] = b(o.flags); out[5] = b(o.cal); out[6] = b(o.magUt)
        let heading = o.headingX10 ?? ORI_HEADING_NONE
        out[7] = b(heading); out[8] = b(heading >> 8)
        for i in 0..<4 {
            let v = i < o.q.count ? o.q[i] : 0
            out[9 + 2 * i] = b(v); out[10 + 2 * i] = b(v >> 8)
        }
        return out
    }

    // MARK: payloads R2C sends

    /// IMU_CAL (0x75) payload: op, tag. Four bytes (u16 LE airframe) only for op 4 when `airframe`
    /// is present and not 0. 0 or absent means none, and the 2-byte form is sent.
    public static func imuCalPayload(op: Int, tag: Int, airframe: Int? = nil) -> [UInt8] {
        let base = [UInt8(truncatingIfNeeded: op), UInt8(truncatingIfNeeded: tag)]
        guard let airframe, op == IMUCAL_OP_SESSION, airframe != 0 else { return base }
        return base + [UInt8(truncatingIfNeeded: airframe), UInt8(truncatingIfNeeded: airframe >> 8)]
    }

    /// A complete IMU_CAL frame, sent like STEER_MUTE: to the paired Drone Pod's node (pod
    /// A relays it to pod B), with that pod's pod_id in the header.
    public static func imuCalFrame(seq: Int, podId: UInt32, op: Int, tag: Int, airframe: Int? = nil) -> [UInt8] {
        encodeFrame(IMU_CAL, seq: seq, podId: podId, payload: imuCalPayload(op: op, tag: tag, airframe: airframe))
    }

    /// STEER_MUTE (0x74) payload: op u8, src_id u16 (protocol.py pack_steer_mute).
    public static func steerMutePayload(op: Int, srcId: Int = 0) -> [UInt8] {
        [UInt8(truncatingIfNeeded: op), UInt8(truncatingIfNeeded: srcId), UInt8(truncatingIfNeeded: srcId >> 8)]
    }

    /// A complete STEER_MUTE frame. R2C sends it to the paired Drone Pod's node (the
    /// starboard board, which builds STEER); the header carries that pod's pod_id.
    public static func steerMuteFrame(seq: Int, podId: UInt32, op: Int, srcId: Int = 0) -> [UInt8] {
        encodeFrame(STEER_MUTE, seq: seq, podId: podId, payload: steerMutePayload(op: op, srcId: srcId))
    }

    public static func roleGetFrame(seq: Int) -> [UInt8] { encodeFrame(ROLE_GET, seq: seq) }

    // MARK: Desk Pod button confirmation (build 0x0108, PROTOCOL.md "Desk Pod button confirmation")

    public static let CONFIRM_VERSION = 1, CONFIRM_REQ_LEN = 6, CONFIRM_RSP_LEN = 4
    /// CONFIRM_REQ action.
    public static let CFM_ACTION_DESK_PAIR = 1, CFM_ACTION_FACTORY_RESET = 2
    /// CONFIRM_REQ state.
    public static let CFM_ASK = 0, CFM_DONE = 1, CFM_DROPPED = 2, CFM_DONE_NO_APP = 3
    /// CONFIRM_RSP answer.
    public static let CFM_CANCEL = 0, CFM_CONFIRM = 1, CFM_SHOWN = 2, CFM_KEEPALIVE = 3
    /// The keepalive cadence for a responsive app (the Desk Pod waits 10 s).
    public static let confirmKeepaliveMs: Int64 = 5_000
    /// The Desk Pod acts without asking when nothing answers a token this soon.
    public static let confirmShownMs: Int64 = 3_000
    public static let confirmTimeoutS = 15

    public struct ConfirmReq: Sendable, Equatable {
        public let version: Int, action: Int, token: Int, timeoutS: Int, state: Int
        public init(version: Int, action: Int, token: Int, timeoutS: Int, state: Int) {
            self.version = version; self.action = action; self.token = token; self.timeoutS = timeoutS; self.state = state
        }
    }

    /// CONFIRM_REQ (0x17): 6 bytes; a version other than 1 is parsed and left to the caller to drop.
    public static func parseConfirmReq(_ p: [UInt8]) throws -> ConfirmReq {
        try need(p, CONFIRM_REQ_LEN, "CONFIRM_REQ")
        return ConfirmReq(version: Int(p[0]), action: Int(p[1]), token: u16(p, 2), timeoutS: Int(p[4]), state: Int(p[5]))
    }

    public struct ConfirmRsp: Sendable, Equatable {
        public let version: Int, token: Int, answer: Int
        public init(version: Int, token: Int, answer: Int) { self.version = version; self.token = token; self.answer = answer }
    }

    public static func parseConfirmRsp(_ p: [UInt8]) throws -> ConfirmRsp {
        try need(p, CONFIRM_RSP_LEN, "CONFIRM_RSP")
        return ConfirmRsp(version: Int(p[0]), token: u16(p, 1), answer: Int(p[3]))
    }

    public static func confirmRspPayload(token: Int, answer: Int) -> [UInt8] {
        [UInt8(CONFIRM_VERSION), UInt8(token & 0xFF), UInt8((token >> 8) & 0xFF), UInt8(answer & 0xFF)]
    }

    /// CONFIRM_RSP to the Desk Pod's own node (pod_id 0).
    public static func confirmRspFrame(seq: Int, token: Int, answer: Int) -> [UInt8] {
        encodeFrame(CONFIRM_RSP, seq: seq, payload: confirmRspPayload(token: token, answer: answer))
    }

    public static func confirmActionName(_ a: Int) -> String {
        switch a { case CFM_ACTION_DESK_PAIR: return "desk-pair"; case CFM_ACTION_FACTORY_RESET: return "factory-reset"; default: return String(a) }
    }
    public static func confirmStateName(_ s: Int) -> String {
        switch s { case CFM_ASK: return "ask"; case CFM_DONE: return "done"; case CFM_DROPPED: return "dropped"; case CFM_DONE_NO_APP: return "done-no-app"; default: return String(s) }
    }
    public static func confirmAnswerName(_ a: Int) -> String {
        switch a { case CFM_CANCEL: return "cancel"; case CFM_CONFIRM: return "confirm"; case CFM_SHOWN: return "shown"; case CFM_KEEPALIVE: return "keepalive"; default: return String(a) }
    }

    /// PAIR_OPEN (0x16, build 0x0106) payload: seconds (10...120) or none for the pod's 60 s.
    public static let pairOpenDefaultS = 60
    public static func pairOpenPayload(seconds: Int?) -> [UInt8] {
        guard let s = seconds else { return [] }
        return [UInt8(clamping: s)]
    }

    /// PAIR_OPEN to the paired Drone Pod's node: the only way a paired pod (0x0106) opens a
    /// pairing window. No reply; its PAIR_REQ with a new nonce is the answer.
    public static func pairOpenFrame(seq: Int, podId: UInt32, seconds: Int? = nil) -> [UInt8] {
        encodeFrame(PAIR_OPEN, seq: seq, podId: podId, payload: pairOpenPayload(seconds: seconds))
    }

    /// DESK_PAIR to the Desk Pod's own node from its phone link: the firmware's bench-test path
    /// opens the Desk Pod window as if its button were tapped (answered by DESK_PAIR open=1 source 2).
    public static func deskPairOpenFrame(seq: Int) -> [UInt8] { encodeFrame(DESK_PAIR, seq: seq) }

    public static let pairConfirmLen = 61
    public static let nameLen = 12

    /// PAIR_CONFIRM (0x11), 61 bytes (protocol.py pack_pair_confirm). Version 1 always sends
    /// channel 0 with no key: the Desk Pod sends the pairing key itself (KEY_SET) after PAIR_ACK.
    /// confirm 0 is declined by the pod and does not unpair it; this app never sends confirm 0.
    /// `channel` and `psk` exist only to reproduce the firmware vector.
    public static func pairConfirmPayload(podId: UInt32, nonce: [UInt8], roleA: Int = roleStarboard, roleB: Int = rolePort,
                                          confirm: Int = 1, channel: Int = 0, psk: [UInt8] = [], name: String = "") -> [UInt8] {
        precondition(nonce.count == nonceLen, "nonce must be 8 bytes")
        precondition(psk.isEmpty || psk.count == 16 || psk.count == 32, "psk must be empty, 16 or 32 bytes")
        var out = [UInt8](repeating: 0, count: pairConfirmLen)
        putU32(&out, 0, podId)
        out.replaceSubrange(4..<12, with: nonce)
        out[12] = UInt8(truncatingIfNeeded: roleA); out[13] = UInt8(truncatingIfNeeded: roleB); out[14] = UInt8(truncatingIfNeeded: confirm)
        out[15] = UInt8(truncatingIfNeeded: channel); out[16] = UInt8(psk.count)
        out.replaceSubrange(17..<(17 + psk.count), with: psk)
        let ascii = name.unicodeScalars.map { (0x20...0x7E).contains($0.value) ? UInt8($0.value) : UInt8(ascii: "?") }.prefix(nameLen)
        for (i, b) in ascii.enumerated() { out[49 + i] = b }
        return out
    }

    /// A complete PAIR_CONFIRM frame; the header carries the pod_id being assigned, as r2c_sim does.
    public static func pairConfirmFrame(seq: Int, podId: UInt32, nonce: [UInt8], roleA: Int = roleStarboard, roleB: Int = rolePort, confirm: Int = 1) -> [UInt8] {
        encodeFrame(PAIR_CONFIRM, seq: seq, podId: podId, payload: pairConfirmPayload(podId: podId, nonce: nonce, roleA: roleA, roleB: roleB, confirm: confirm))
    }

    /// The pod_id R2C gives a Drone Pod at pairing: FNV-1a (32 bit) over dev_a's four
    /// little-endian bytes, never 0. Same as Android's BtrxProtocol.podIdFor.
    public static func podId(forDevA devA: UInt32) -> UInt32 {
        var h: UInt32 = 0x811C_9DC5
        for i in 0..<4 {
            h ^= (devA >> (8 * UInt32(i))) & 0xFF
            h = h &* 0x0100_0193
        }
        return h == 0 ? 1 : h
    }

    // MARK: little-endian helpers

    public static func u16(_ b: [UInt8], _ o: Int) -> Int { Int(b[o]) | (Int(b[o + 1]) << 8) }
    public static func i8(_ b: [UInt8], _ o: Int) -> Int { Int(Int8(bitPattern: b[o])) }
    public static func i16(_ b: [UInt8], _ o: Int) -> Int { Int(Int16(bitPattern: UInt16(u16(b, o)))) }
    public static func u32(_ b: [UInt8], _ o: Int) -> UInt32 {
        UInt32(b[o]) | (UInt32(b[o + 1]) << 8) | (UInt32(b[o + 2]) << 16) | (UInt32(b[o + 3]) << 24)
    }
    public static func putU32(_ b: inout [UInt8], _ o: Int, _ v: UInt32) {
        b[o] = UInt8(v & 0xFF); b[o + 1] = UInt8((v >> 8) & 0xFF); b[o + 2] = UInt8((v >> 16) & 0xFF); b[o + 3] = UInt8(v >> 24)
    }

    public static func hex(_ b: [UInt8]) -> String { b.map { String(format: "%02x", $0) }.joined() }

    public static func fromHex(_ s: String) -> [UInt8] {
        let clean = s.filter { !$0.isWhitespace }
        precondition(clean.count % 2 == 0, "odd hex length")
        var out = [UInt8]()
        out.reserveCapacity(clean.count / 2)
        var i = clean.startIndex
        while i < clean.endIndex {
            let j = clean.index(i, offsetBy: 2)
            out.append(UInt8(clean[i..<j], radix: 16)!)
            i = j
        }
        return out
    }
}
