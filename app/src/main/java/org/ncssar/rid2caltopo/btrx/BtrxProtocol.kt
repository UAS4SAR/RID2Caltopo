package org.ncssar.rid2caltopo.btrx

/**
 * btrx frame codec, byte for byte with the btrx firmware (btrx_protocol.cpp) and
 * its reference, firmware/tools/r2c_sim/protocol.py. The frame rides inside a
 * Meshtastic PRIVATE_APP (port 256) payload. Little-endian throughout:
 *
 *   B7 52 | version | type | seq | pod_id u32 | flags | len | payload | crc u16
 *
 * The CRC is CRC-16/CCITT-FALSE over version .. end of payload, low byte first.
 * Pure Kotlin with no Android types, so it is unit tested on the JVM.
 */
object BtrxProtocol {
    const val PREAMBLE_0 = 0xB7
    const val PREAMBLE_1 = 0x52
    const val PROTO_VERSION = 1
    const val HEADER_LEN = 11
    const val FRAME_MIN = 13
    const val FRAME_MAX = 233
    const val PAYLOAD_MAX = 220
    const val NONCE_LEN = 8
    const val PRIVATE_APP_PORT = 256

    /**
     * Oldest board build this app supports. Builds are sequential (btrx PROTOCOL.md "Build
     * number"; 0x0103 multi-source STEER, 0x0104 34-byte HEALTH) and newer builds only append
     * fields, so any build at or above this is accepted; only older ones get a notice (M2).
     */
    const val MIN_SUPPORTED_BUILD = 0x0100
    fun buildSupported(buildHash: Int): Boolean = buildHash >= MIN_SUPPORTED_BUILD
    /** Notice text for a build below [MIN_SUPPORTED_BUILD]. */
    fun buildSupportText(buildHash: Int): String =
        if (buildSupported(buildHash)) "supported" else "older than this app supports; update to 0x%04x or newer".format(MIN_SUPPORTED_BUILD)
    /** Firmware that sends STEER (btrx PR #18, steering-report). */
    const val BUILD_STEER = 0x0101
    /** Firmware that answers IMU_CAL (btrx PR #18, af2549e). */
    const val BUILD_IMU_CAL = 0x0102
    /**
     * Firmware 0x0106 (btrx 74ed238): 44-byte HEALTH, PAIR_OPEN, STEER_MUTE ops 3/4 (saved
     * ignore list, answered with FILTER_ACK), src_id = 16-bit hash of the address (stable
     * across restarts), own boards / Desk Pod / DJI left out.
     */
    const val BUILD_STABLE_IDS = 0x0106
    fun savedIgnoreSupported(buildHash: Int?): Boolean = buildHash != null && buildHash >= BUILD_STABLE_IDS
    /**
     * Build 0x0107 (btrx de212c2): FILTER_ACK is 8 bytes with the STEER_MUTE src_id echoed, op 4
     * also removes saved entries by the id they were ignored under (works after the source left
     * the pod's table), op 3 for an already-saved id answers ok, and the Desk Pod opens its
     * window on PAIR_OPEN from its app (DESK_PAIR source 3). The app keeps working with 0x0106.
     */
    const val BUILD_FILTER_SRC_ID = 0x0107
    /**
     * Build 0x0108 (btrx ec1d105): with a responsive app the Desk Pod button asks it first
     * (CONFIRM_REQ / CONFIRM_RSP). Older Desk Pods ignore CONFIRM_RSP but still record the
     * frame's RSSI / SNR (0 from the phone link) as their own lora_rssi / lora_snr, so the
     * keepalive goes only to a Desk Pod reporting 0x0108 or later.
     */
    const val BUILD_BUTTON_CONFIRM = 0x0108
    fun buttonConfirmSupported(buildHash: Int?): Boolean = buildHash != null && buildHash >= BUILD_BUTTON_CONFIRM
    /**
     * Build 0x010C (btrx 0b604f8): STEER extension format 2 carries a 10-byte gyro yaw
     * block. Format 1 (28+6n bytes) is unchanged; the pod falls back to it when the yaw
     * is more than 1 s old. Parsing is by format and length, not by this constant.
     */
    const val BUILD_GYRO_YAW = 0x010C
    /**
     * Build 0x010F (btrx 15f29bc, key commit at 48bcd40): after PAIR_OPEN the starboard board waits
     * for a nod (HEALTH flags bit 7) and only then sends PAIR_REQ; pair_source 3 is PAIR_OPEN plus a nod.
     * The Desk Pod extends its window so at least 30 s remain after it hears a PAIR_REQ.
     * PAIR_ACK only stages the new pairing; it is committed by KEY_ACK status 0, which the pod sends
     * only after the key is saved. KEY_RESET is retired: decode old logs, never send it.
     */
    const val BUILD_PAIR_OPEN_NOD = 0x010F

    // Message types (section 5 of the R2C integration brief).
    const val HELLO = 0x01
    const val HELLO_ACK = 0x02
    const val PAIR_REQ = 0x10
    const val PAIR_CONFIRM = 0x11
    const val PAIR_ACK = 0x12
    /**
     * Retired in build 0x010F: reserved, do not reuse, and do not send. Kept so frame logs of
     * older builds still name 0x13. Decode only.
     */
    const val B_CFG = 0x13
    const val GESTURE = 0x14
    const val DESK_PAIR = 0x15
    /** App to the paired starboard board (relayed by the Desk Pod): open a pairing window (build 0x0106). */
    const val PAIR_OPEN = 0x16
    /** Desk Pod to its app: confirm a button action (build 0x0108). */
    const val CONFIRM_REQ = 0x17
    /** Its app to the Desk Pod's own node: the answer, or a keepalive (build 0x0108). */
    const val CONFIRM_RSP = 0x18
    /** Desk Pod to pod A over LoRa: the pairing channel key (build 0x010E). The Desk Pod sends this; the app never does. */
    const val KEY_SET = 0x19
    /** Pod A (relayed) or the Desk Pod to its app: key saved, or a refusal (build 0x010E). Status 0 is sent only after the save. */
    const val KEY_ACK = 0x1A
    /**
     * Retired: the firmware will retire KEY_RESET. Reserved, do not reuse, and do not send.
     * Kept so old logs still decode (empty payload "request, default 60 s"; one byte "seconds=N").
     */
    const val KEY_RESET = 0x1B
    /** App asks the Desk Pod for the per-pod key table; the Desk Pod answers with the table (build 0x010F). */
    const val POD_KEYS = 0x1C
    /** App to the Desk Pod: forget one pod's key, or the legacy shared key (node 0xFFFFFFFF). Nothing in the app sends it. */
    const val POD_FORGET = 0x1D
    /** POD_KEYS flags bit 0: a shared key from older firmware is on channel 1. Bit 1 is reserved and ignored. */
    const val POD_KEYS_LEGACY = 0x01
    const val ROLE_GET = 0x20
    const val ROLE_REPORT = 0x21
    /**
     * Retired in build 0x010F: reserved, do not reuse, and do not send. It used to set a board's role,
     * pairing flag and pod_id with no nod. Kept so frame logs of older builds still name 0x22.
     */
    const val ROLE_SET = 0x22
    const val TIME_PING = 0x30
    const val TIME_PONG = 0x31
    const val START = 0x40
    const val STOP = 0x41
    const val CTRL_ACK = 0x42
    const val SCAN_CFG = 0x50
    const val SCAN_CFG_ACK = 0x51
    const val FILTER_LIST = 0x60
    const val FILTER_ACK = 0x61
    const val DETECT = 0x70
    const val IMU_SAMPLE = 0x71
    const val ADV_SAMPLE = 0x72
    const val STEER = 0x73
    const val STEER_MUTE = 0x74
    const val IMU_CAL = 0x75
    const val IMU_CAL_ACK = 0x76
    /** Starboard board to R2C: orientation block (build 0x010D; every 1.5 s during a compass session). */
    const val ORIENT = 0x77
    /** Pod A to R2C: raw advertising, full or digest records (build 0x010E). */
    const val DETECT2 = 0x78
    /** R2C to pod A: full records received, or a request to send them again (build 0x010E). */
    const val DETECT_ACK = 0x79
    const val HEALTH = 0x80
    const val DFU_REQ = 0x90
    const val DFU_ACK = 0x91

    private val MSG_NAME = mapOf(
        HELLO to "HELLO", HELLO_ACK to "HELLO_ACK", PAIR_REQ to "PAIR_REQ",
        PAIR_CONFIRM to "PAIR_CONFIRM", PAIR_ACK to "PAIR_ACK", B_CFG to "B_CFG (retired)",
        GESTURE to "GESTURE", DESK_PAIR to "DESK_PAIR", PAIR_OPEN to "PAIR_OPEN",
        CONFIRM_REQ to "CONFIRM_REQ", CONFIRM_RSP to "CONFIRM_RSP",
        KEY_SET to "KEY_SET", KEY_ACK to "KEY_ACK", KEY_RESET to "KEY_RESET (retired)",
        POD_KEYS to "POD_KEYS", POD_FORGET to "POD_FORGET", ROLE_GET to "ROLE_GET",
        ROLE_REPORT to "ROLE_REPORT", ROLE_SET to "ROLE_SET", TIME_PING to "TIME_PING",
        TIME_PONG to "TIME_PONG", START to "START", STOP to "STOP", CTRL_ACK to "CTRL_ACK",
        SCAN_CFG to "SCAN_CFG", SCAN_CFG_ACK to "SCAN_CFG_ACK", FILTER_LIST to "FILTER_LIST",
        FILTER_ACK to "FILTER_ACK", DETECT to "DETECT", IMU_SAMPLE to "IMU_SAMPLE",
        ADV_SAMPLE to "ADV_SAMPLE", STEER to "STEER", STEER_MUTE to "STEER_MUTE",
        IMU_CAL to "IMU_CAL", IMU_CAL_ACK to "IMU_CAL_ACK", ORIENT to "ORIENT",
        DETECT2 to "DETECT2", DETECT_ACK to "DETECT_ACK", HEALTH to "HEALTH",
        DFU_REQ to "DFU_REQ", DFU_ACK to "DFU_ACK",
    )

    fun typeName(type: Int): String = MSG_NAME[type] ?: "0x%02x".format(type)

    // Roles: 1 port (pod-b), 2 starboard (pod-a), 3 Desk Pod (tablet).
    const val ROLE_UNKNOWN = 0
    const val ROLE_PORT = 1
    const val ROLE_STARBOARD = 2
    const val ROLE_DESK_POD = 3
    /** Drone pod IMU fault (build 0x010F). Decode only: the board is not transmitting, and this app never sends it. */
    const val ROLE_DRONE_IMU_FAULT = 4

    // HEALTH / ROLE_REPORT source. 5 ("stored") is retired in 0x010F and never sent.
    const val ROLE_SRC_I2C = 1
    const val ROLE_SRC_UART = 2
    const val ROLE_SRC_DEFAULT = 3
    /** Retired in 0x010F, never sent. */
    const val ROLE_SRC_STORED = 5

    fun roleSourceName(source: Int): String = when (source) {
        ROLE_SRC_I2C -> "own IMU, cable peer has none (port board)"
        ROLE_SRC_UART -> "cable peer has the IMU (starboard board), or a fault with a peer heard"
        ROLE_SRC_DEFAULT -> "no cable peer heard (Desk Pod, or fault 'no peer')"
        ROLE_SRC_STORED -> "stored (retired)"
        else -> source.toString()
    }

    /**
     * A starboard board with a cable or IMU fault boots as a Desk Pod (role 3) with pod_id 0,
     * LoRa on, and [FLAG_PAIRING_HELD]. It is not a new Desk Pod: keep the link, do not reject it,
     * do not remember it as the saved Desk Pod, and do not start pairing.
     */
    fun isFaultedDronePodAppearingAsDesk(report: RoleReport): Boolean =
        report.role == ROLE_DESK_POD && report.flags and FLAG_PAIRING_HELD != 0

    /**
     * Why a link drops a board that is not a Desk Pod. Role 4 adds the fault kind.
     * The text still starts with "not a Desk Pod" so the link layer's check keeps working.
     */
    fun notDeskPodReason(report: RoleReport): String {
        val extra = if (report.role == ROLE_DRONE_IMU_FAULT) {
            " (${roleName(report.role)}, fault=${droneFaultKind(report.flags) ?: "unknown"})"
        } else ""
        return "not a Desk Pod (role=${report.role}$extra)"
    }

    fun roleName(role: Int): String = when (role) {
        ROLE_UNKNOWN -> "unknown"
        ROLE_PORT -> "port"
        ROLE_STARBOARD -> "starboard"
        ROLE_DESK_POD -> "desk-pod"
        ROLE_DRONE_IMU_FAULT -> "drone-imu-fault"
        else -> "0x%x".format(role)
    }

    fun txName(policy: Int): String = when (policy) {
        0 -> "off"
        1 -> "pairing"
        2 -> "on"
        else -> "0x%x".format(policy)
    }

    // Frame flags.
    const val F_ACK_REQ = 0x01
    const val F_IS_ACK = 0x02
    const val F_TO_B = 0x04
    const val F_ERROR = 0x80
    private val FRAME_FLAGS = listOf(F_ACK_REQ to "ack-req", F_IS_ACK to "is-ack", F_TO_B to "to-b", F_ERROR to "error")

    // Status flags (HEALTH, ROLE_REPORT, PAIR_ACK).
    /** The board detected a role its saved pairing does not apply to. The pairing is held, not cleared (build 0x010F). */
    const val FLAG_PAIRING_HELD = 0x01
    const val FLAG_B_MISSING = 0x02
    /** With role 4 (build 0x010F): no IMU on either board. The machine-readable name stays "imu-missing". */
    const val FLAG_IMU_MISSING = 0x04
    const val FLAG_TX_INHIBIT = 0x08
    /** Pairing request going, or a confirmed pairing staged and waiting for KEY_SET (build 0x010F). */
    const val FLAG_PAIRING = 0x10
    const val FLAG_CLOCK_UNSYNCED = 0x20
    const val FLAG_SCANNING = 0x40
    /** After PAIR_OPEN, the starboard board is in its nod window and has not sent PAIR_REQ yet (build 0x010F). */
    const val FLAG_WAIT_NOD = 0x80
    /** Role 4: an IMU answered on both boards (build 0x010F). */
    const val FLAG_IMU_BOTH = 0x100
    /** Role 4: this board's IMU answered and no cable peer was heard (build 0x010F). */
    const val FLAG_NO_PEER = 0x200
    private val STATUS_FLAGS = listOf(
        FLAG_PAIRING_HELD to "pairing-held", FLAG_B_MISSING to "port-missing",
        FLAG_IMU_MISSING to "imu-missing", FLAG_TX_INHIBIT to "tx-held-off",
        FLAG_PAIRING to "pairing", FLAG_CLOCK_UNSYNCED to "clock-unsynced",
        FLAG_SCANNING to "listening", FLAG_WAIT_NOD to "waiting-for-nod",
        FLAG_IMU_BOTH to "imu-on-both-boards", FLAG_NO_PEER to "imu-no-peer",
    )

    /**
     * Which role-4 hardware fault [flags] names, or null when none of the three bits is set.
     * Bit 2 wins over bit 8, then bit 9: the firmware sets only one.
     */
    fun droneFaultKind(flags: Int): String? = when {
        flags and FLAG_IMU_MISSING != 0 -> "no IMU on either board"
        flags and FLAG_IMU_BOTH != 0 -> "IMU on both boards"
        flags and FLAG_NO_PEER != 0 -> "IMU but no cable peer"
        else -> null
    }

    // STEER flags (btrx_types.h BTRX_STEER_F_*; names as protocol.py STEER_FLAGS).
    const val STEER_F_TARGET = 0x01
    const val STEER_F_NEW = 0x02
    const val STEER_F_LINKED = 0x04
    const val STEER_F_GATED = 0x08
    const val STEER_F_IMU_OK = 0x10
    const val STEER_F_MUTED = 0x20
    /** Pod B uses a saved IMU calibration (firmware 0x0102). */
    const val STEER_F_IMU_CAL = 0x40
    private val STEER_FLAGS = listOf(
        STEER_F_TARGET to "target", STEER_F_NEW to "new", STEER_F_LINKED to "linked",
        STEER_F_GATED to "gated", STEER_F_IMU_OK to "imu", STEER_F_MUTED to "muted",
        STEER_F_IMU_CAL to "cal",
    )

    // IMU_CAL ops and IMU_CAL_ACK status and flags (btrx_imucal.h; protocol.py IMUCAL_*).
    const val IMUCAL_OP_CLEAR = 0
    const val IMUCAL_OP_LEVEL = 1
    const val IMUCAL_OP_STBD = 2
    const val IMUCAL_OP_QUERY = 3
    /** Open a compass session (build 0x010F, BNO055). Optional u16 airframe follows the tag. */
    const val IMUCAL_OP_SESSION = 4
    /** End a compass session early. Saves nothing. */
    const val IMUCAL_OP_SESSION_END = 5
    const val IMUCAL_OK = 0
    const val IMUCAL_MOTION = 1
    const val IMUCAL_TILT_SMALL = 2
    const val IMUCAL_NOT_LEVEL = 3
    const val IMUCAL_NEED_LEVEL = 4
    const val IMUCAL_NO_IMU = 5
    const val IMUCAL_NOT_ROLL = 6
    const val IMUCAL_BAD_OP = 7
    const val IMUCAL_SAVE_FAIL = 8
    const val IMUCAL_BUSY = 9
    /** Op 4 on an LSM6DSOX build, or the chip is not in NDOF mode. */
    const val IMUCAL_NO_COMPASS = 10
    /** The compass session ended; nothing was saved. */
    const val IMUCAL_FIELD_DISTURBED = 11
    /** Five minutes without finishing; nothing was saved. */
    const val IMUCAL_SESSION_TIMEOUT = 12
    /** Op 5 with no session open. */
    const val IMUCAL_NO_SESSION = 13
    const val IMUCAL_F_CALIBRATED = 0x01
    const val IMUCAL_F_LEVEL_HELD = 0x02
    const val IMUCAL_F_IMU_OK = 0x04
    /** A compass session is open. */
    const val IMUCAL_F_SESSION = 0x08
    /** A compass profile is saved. */
    const val IMUCAL_F_COMPASS_SAVED = 0x10
    /** Heading quality 3. */
    const val IMUCAL_F_TRUSTED = 0x20
    /** The chip's accelerometer offsets moved since the level step. */
    const val IMUCAL_F_REPEAT_PART_A = 0x40
    /** face / y_points value for "not known". */
    const val IMU_UNKNOWN = 0xFF

    // STEER_MUTE ops (BTRX_MUTE_*).
    const val MUTE_CLEAR = 0
    const val MUTE_ADD = 1
    const val MUTE_REMOVE = 2
    /** Put the address behind src_id on the pod's saved ignore list (build 0x0106); answered with FILTER_ACK op 1. */
    const val MUTE_IGNORE = 3
    /** Take it off the saved ignore list (build 0x0106); answered with FILTER_ACK op 2. */
    const val MUTE_UNIGNORE = 4
    // FILTER_ACK op (FILTER_LIST ops; STEER_MUTE 3 answers 1, 4 answers 2).
    const val FILTER_OP_ADD = 1
    const val FILTER_OP_REMOVE = 2
    /** FILTER_ACK op 0: a FILTER_LIST replace (never an answer to STEER_MUTE). */
    const val FILTER_OP_REPLACE = 0

    // DESK_PAIR source: what opened the Desk Pod's window.
    const val DESK_SRC_BUTTON = 1
    /** DESK_PAIR sent to the Desk Pod from its USB or phone link (this app's Re-pair, or a bench test). */
    const val DESK_SRC_LINK = 2
    /** PAIR_OPEN from the app to the Desk Pod (build 0x0107). */
    const val DESK_SRC_PAIR_OPEN = 3
    fun deskPairSourceName(src: Int): String = when (src) {
        DESK_SRC_BUTTON -> "button"
        DESK_SRC_LINK -> "phone/USB-opened"
        DESK_SRC_PAIR_OPEN -> "app-opened"
        else -> src.toString()
    }

    // STEER device kind (BTRX_DEV_*).
    const val DEV_UNKNOWN = 0
    const val DEV_PHONE = 1
    const val DEV_WEARABLE = 2
    const val DEV_TRACKER = 3
    const val DEV_AUDIO = 4
    const val DEV_COMPUTER = 5

    fun devClassName(kind: Int): String = when (kind) {
        DEV_UNKNOWN -> "unknown"
        DEV_PHONE -> "phone"
        DEV_WEARABLE -> "wearable"
        DEV_TRACKER -> "tracker"
        DEV_AUDIO -> "audio"
        DEV_COMPUTER -> "computer"
        else -> kind.toString()
    }

    fun steerFlagNames(value: Int): String = flagNames(value, STEER_FLAGS)
    fun frameFlagNames(value: Int): String = flagNames(value, FRAME_FLAGS)
    fun statusFlagNames(value: Int): String = flagNames(value, STATUS_FLAGS)

    private fun flagNames(value: Int, table: List<Pair<Int, String>>): String {
        val names = table.filter { value and it.first != 0 }.map { it.second }.toMutableList()
        val unknown = value and table.fold(0) { acc, p -> acc or p.first }.inv()
        if (unknown != 0) names += "0x%x".format(unknown)
        return if (names.isEmpty()) "none" else names.joinToString(",")
    }

    /** CRC-16/CCITT-FALSE: init 0xFFFF, poly 0x1021, no reflection, no final xor. */
    fun crc16(data: ByteArray, from: Int = 0, to: Int = data.size): Int {
        var crc = 0xFFFF
        for (i in from until to) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF
            }
        }
        return crc
    }

    class Frame(
        val version: Int,
        val type: Int,
        val seq: Int,
        val podId: Long,
        val flags: Int,
        val payload: ByteArray,
    ) {
        val typeName: String get() = typeName(type)
    }

    enum class Rejection { TOO_SHORT, BAD_PREAMBLE, UNSUPPORTED_VERSION, LENGTH_TOO_LARGE, TRUNCATED, CRC_MISMATCH }

    class FrameException(val reason: Rejection, message: String, val version: Int? = null) : Exception(message)

    fun encodeFrame(type: Int, seq: Int = 1, podId: Long = 0, flags: Int = 0, payload: ByteArray = ByteArray(0)): ByteArray {
        require(payload.size <= PAYLOAD_MAX) { "payload too long: ${payload.size}" }
        val out = ByteArray(FRAME_MIN + payload.size)
        out[0] = PREAMBLE_0.toByte()
        out[1] = PREAMBLE_1.toByte()
        out[2] = PROTO_VERSION.toByte()
        out[3] = type.toByte()
        out[4] = seq.toByte()
        putU32(out, 5, podId)
        out[9] = flags.toByte()
        out[10] = payload.size.toByte()
        payload.copyInto(out, HEADER_LEN)
        val crc = crc16(out, 2, HEADER_LEN + payload.size)
        out[HEADER_LEN + payload.size] = (crc and 0xFF).toByte()
        out[HEADER_LEN + payload.size + 1] = (crc ushr 8).toByte()
        return out
    }

    /** Decodes one frame or throws [FrameException]. Mirrors protocol.py decode_frame. */
    fun decodeFrame(buf: ByteArray): Frame {
        if (buf.size < FRAME_MIN) throw FrameException(Rejection.TOO_SHORT, "frame too short (${buf.size} bytes)")
        if (u8(buf, 0) != PREAMBLE_0 || u8(buf, 1) != PREAMBLE_1) throw FrameException(Rejection.BAD_PREAMBLE, "bad preamble")
        val version = u8(buf, 2)
        if (version != PROTO_VERSION) {
            throw FrameException(Rejection.UNSUPPORTED_VERSION, "unsupported version $version", version)
        }
        val len = u8(buf, 10)
        if (len > PAYLOAD_MAX) throw FrameException(Rejection.LENGTH_TOO_LARGE, "payload length $len too large")
        if (buf.size < FRAME_MIN + len) throw FrameException(Rejection.TRUNCATED, "truncated frame")
        val expect = crc16(buf, 2, HEADER_LEN + len)
        val got = u16(buf, HEADER_LEN + len)
        if (expect != got) {
            throw FrameException(Rejection.CRC_MISMATCH, "crc mismatch expect=0x%04x got=0x%04x".format(expect, got))
        }
        return Frame(version, u8(buf, 3), u8(buf, 4), u32(buf, 5), u8(buf, 9), buf.copyOfRange(HEADER_LEN, HEADER_LEN + len))
    }

    // ---- payloads R2C receives ----

    class PayloadException(message: String) : Exception(message)

    private fun need(payload: ByteArray, size: Int, name: String) {
        if (payload.size < size) throw PayloadException("$name payload too short (${payload.size} < $size)")
    }

    data class DeskPair(val open: Int, val source: Int, val secondsLeft: Int)

    fun parseDeskPair(p: ByteArray): DeskPair {
        need(p, 4, "DESK_PAIR")
        return DeskPair(u8(p, 0), u8(p, 1), u16(p, 2))
    }

    class PairReq(
        val podId: Long, val devA: Long, val devB: Long, val buildA: Int, val buildB: Int,
        val imuOk: Int, val roleA: Int, val roleB: Int, val nonce: ByteArray,
    )

    fun parsePairReq(p: ByteArray): PairReq {
        need(p, 27, "PAIR_REQ")
        return PairReq(u32(p, 0), u32(p, 4), u32(p, 8), u16(p, 12), u16(p, 14), u8(p, 16), u8(p, 17), u8(p, 18), p.copyOfRange(19, 27))
    }

    data class PairAck(val aOk: Int, val bOk: Int, val flags: Int)

    fun parsePairAck(p: ByteArray): PairAck {
        need(p, 4, "PAIR_ACK")
        return PairAck(u8(p, 0), u8(p, 1), u16(p, 2))
    }

    data class RoleReport(
        val role: Int, val source: Int, val confirmed: Int, val flags: Int, val buildHash: Int,
        val devId: Long, val peerId: Long, val podId: Long, val imuWhoami: Int, val txPolicy: Int,
    )

    fun parseRoleReport(p: ByteArray): RoleReport {
        need(p, 21, "ROLE_REPORT")
        return RoleReport(u8(p, 0), u8(p, 1), u8(p, 2), u16(p, 3), u16(p, 5), u32(p, 7), u32(p, 11), u32(p, 15), u8(p, 19), u8(p, 20))
    }

    data class TimeSync(val pingSeq: Int, val t1: Long, val t2: Long, val t3: Long)

    fun parseTime(p: ByteArray): TimeSync {
        need(p, 16, "TIME")
        return TimeSync(u8(p, 0), u32(p, 2), u32(p, 6), u32(p, 10))
    }

    data class CtrlAck(val ackedType: Int, val ackedSeq: Int, val ok: Int, val sessionId: Long, val actualMs: Long)

    fun parseCtrlAck(p: ByteArray): CtrlAck {
        need(p, 11, "CTRL_ACK")
        return CtrlAck(u8(p, 0), u8(p, 1), u8(p, 2), u32(p, 3), u32(p, 7))
    }

    data class ScanCfg(
        val interval625us: Int, val window625us: Int, val phy: Int, val rssiFloor: Int, val reportMs: Int,
        val dedupMs: Int, val channelMask: Int, val profileId: Int, val activeScan: Int, val result: Int?,
    )

    fun parseScanCfg(p: ByteArray): ScanCfg {
        need(p, 13, "SCAN_CFG")
        return ScanCfg(
            u16(p, 0), u16(p, 2), u8(p, 4), i8(p, 5), u16(p, 6), u16(p, 8), u8(p, 10), u8(p, 11), u8(p, 12),
            if (p.size >= 14) u8(p, 13) else null,
        )
    }

    /**
     * SCAN_CFG (0x50) to the paired Drone Pod, the same way as STEER_MUTE: header pod_id is
     * the paired pod's, flags 0. [active] selects scan_mode 1 or 2; the other fields are the
     * firmware defaults ([BtrxScan.cfgPayload]).
     */
    fun scanCfgFrame(seq: Int, podId: Long, active: Boolean): ByteArray =
        encodeFrame(SCAN_CFG, seq = seq, podId = podId, payload = BtrxScan.cfgPayload(active))

    /** SCAN_CFG_ACK with the ERROR flag: the pod refused the change. */
    fun scanCfgAckRefused(flags: Int): Boolean = flags and F_ERROR != 0

    /**
     * FILTER_ACK (0x61). 6 bytes from build 0x0106; 8 from 0x0107, where bytes 6-7 echo the
     * STEER_MUTE src_id ([srcId], 0 for a FILTER_LIST answer). [srcId] is null for the 6-byte form.
     */
    data class FilterAck(val version: Int, val op: Int, val ok: Int, val listCrc: Int, val stored: Int, val srcId: Int? = null)

    const val FILTER_ACK_LEN = 6
    const val FILTER_ACK_SRC_LEN = 8

    fun parseFilterAck(p: ByteArray): FilterAck {
        need(p, FILTER_ACK_LEN, "FILTER_ACK")
        return FilterAck(u8(p, 0), u8(p, 1), u8(p, 2), u16(p, 3), u8(p, 5), if (p.size >= FILTER_ACK_SRC_LEN) u16(p, 6) else null)
    }

    data class Health(
        val uptimeS: Long, val buildHash: Int, val role: Int, val source: Int, val confirmed: Int,
        val flags: Int, val bLinkAgeS: Int, val imuOk: Int, val dieTempC: Int,
        val advPerSPort: Int, val advPerSStbd: Int, val loraRssi: Int, val loraSnr: Int,
        val clockOffsetMs: Int, val cfgVersion: Int, val filterVersion: Int, val txPolicy: Int,
        val errorFlags: Int, val scanning: Int,
        /**
         * Offset 30, u32 LE (build 0x0104, btrx e116ac6): messages this board dropped from its
         * full app queue since it started (saturates at 0xFFFFFFFF). Null for 30-byte HEALTH
         * from older firmware: unknown, never 0.
         */
        val phoneLost: Long? = null,
        /** Offsets 34-43 (build 0x0106); null for 30- and 34-byte HEALTH. */
        val ext: HealthExt? = null,
        /**
         * Offset 44, u16 LE (build 0x010A, btrx d74aaec): scan reports this board lost per
         * second. Parsed by length: null for 44-byte (0x0106-0x0109) HEALTH, never assumed.
         */
        val scanLostPerS: Int? = null,
        /** Offsets 46-58 (build 0x010B, btrx 9d8928f): supply fields. Parsed by length: null for shorter HEALTH. */
        val power: HealthPower? = null,
        /** Offset 59, u8 (build 0x010E). Bit 3 is reserved (it was the retired KEY_RESET wait) and stays in the log as "reserved3". */
        val keyState: Int? = null,
        /**
         * Offsets 60-62 (build 0x010F, 63-byte HEALTH from a BNO055 starboard board): chip calibration,
         * IMU_CAL_ACK flags, heading quality. Null on a 60-byte HEALTH: unknown, never 0.
         */
        val imuCal: HealthImuCal? = null,
    )

    /** HEALTH bytes 60-62 (build 0x010F). Absent on shorter HEALTH. */
    data class HealthImuCal(val cal: Int, val flags: Int, val hdgQ: Int)

    /**
     * HEALTH offsets 46-58 (build 0x010B, PROTOCOL.md "Supply fields"): vdd_mv, vdd_min_mv,
     * vddh_mv, vddh_min_mv, vbat_mv (u16 LE), power_flags, boot_cause, vbus_drops (u8).
     */
    data class HealthPower(
        val vddMv: Int, val vddMinMv: Int, val vddhMv: Int, val vddhMinMv: Int, val vbatMv: Int,
        val powerFlags: Int, val bootCause: Int, val vbusDrops: Int,
    )

    /**
     * HEALTH offsets 34-43 (build 0x0106, PROTOCOL.md "HEALTH"): reset_reason u32 (nRF52
     * RESETREAS at boot), pair_source u8, nods_ignored u16, excluded_per_s u16, exclude_flags u8.
     */
    data class HealthExt(val resetReason: Long, val pairSource: Int, val nodsIgnored: Int, val excludedPerS: Int, val excludeFlags: Int)

    const val HEALTH_LEN = 30
    const val HEALTH_LOST_LEN = 34
    const val HEALTH_EXT_LEN = 44
    const val HEALTH_SCAN_LOST_LEN = 46
    const val HEALTH_POWER_LEN = 59
    const val HEALTH_KEY_LEN = 60
    /** 63-byte HEALTH (build 0x010F): bytes 60-62 are the IMU calibration tail. */
    const val HEALTH_CAL_LEN = 63

    // HEALTH key_state (build 0x010E). Bit 3 is reserved as of 0x010F (it was the KEY_RESET wait).
    const val KEY_STATE_BTRX_KEY = 0x01
    const val KEY_STATE_PAIRING_KEY = 0x02
    const val KEY_STATE_SCANNING = 0x04
    /** Reserved, always 0 on current firmware. Named so a stray bit is visible in the log. */
    const val KEY_STATE_RESERVED3 = 0x08
    private val KEY_STATES = listOf(
        KEY_STATE_BTRX_KEY to "btrx-key", KEY_STATE_PAIRING_KEY to "pairing-key",
        KEY_STATE_SCANNING to "active-scan", KEY_STATE_RESERVED3 to "reserved3",
    )
    fun keyStateNames(value: Int): String = flagNames(value, KEY_STATES)

    // HEALTH power_flags (build 0x010B).
    const val PWR_VBUS = 0x01
    const val PWR_USB_READY = 0x02
    const val PWR_BATTERY = 0x04
    const val PWR_VDD_LOW = 0x08
    const val PWR_POF = 0x10
    const val PWR_VBUS_LOST = 0x20
    const val PWR_PREV_POF = 0x40
    const val PWR_PREV_VBUS_LOST = 0x80
    private val POWER_FLAGS = listOf(
        PWR_VBUS to "vbus", PWR_USB_READY to "usb_ready", PWR_BATTERY to "battery", PWR_VDD_LOW to "vdd_low",
        PWR_POF to "pof", PWR_VBUS_LOST to "vbus_lost", PWR_PREV_POF to "prev_pof", PWR_PREV_VBUS_LOST to "prev_vbus_lost",
    )
    fun powerFlagNames(value: Int): String = flagNames(value, POWER_FLAGS)

    // HEALTH boot_cause (build 0x010B).
    private val BOOT_CAUSES = listOf("unknown", "power-on", "brown-out", "reset-pin", "watchdog", "soft-reset", "lockup", "wake")
    fun bootCauseName(value: Int): String = BOOT_CAUSES.getOrNull(value) ?: value.toString()

    // HEALTH pair_source (build 0x0106).
    const val PAIR_SRC_NONE = 0
    const val PAIR_SRC_NOD = 1
    const val PAIR_SRC_APP = 2
    /** PAIR_OPEN from the app, then a nod (build 0x010F). */
    const val PAIR_SRC_APP_NOD = 3
    fun pairSourceName(src: Int): String = when (src) {
        PAIR_SRC_NONE -> "none"
        PAIR_SRC_NOD -> "nod"
        PAIR_SRC_APP -> "app (PAIR_OPEN)"
        PAIR_SRC_APP_NOD -> "app and a nod (PAIR_OPEN)"
        else -> src.toString()
    }

    // HEALTH exclude_flags (build 0x0106; starboard board only, 0 on the Desk Pod).
    const val EXCL_OWN = 0x01
    const val EXCL_OTHER_BOARD = 0x02
    const val EXCL_DESK_POD = 0x04
    const val EXCL_DJI = 0x08
    /** Own-aircraft address learned this boot (after build 0x010F). */
    const val EXCL_DJI_OWN = 0x10
    private val EXCLUDE_FLAGS = listOf(
        EXCL_OWN to "own-board", EXCL_OTHER_BOARD to "other-board", EXCL_DESK_POD to "desk-pod",
        EXCL_DJI to "dji", EXCL_DJI_OWN to "dji-own",
    )
    fun excludeFlagNames(value: Int): String = flagNames(value, EXCLUDE_FLAGS)

    // HEALTH reset_reason: nRF52 RESETREAS bits; 0 = power-on or brown-out.
    private val RESET_REASONS = listOf(
        0x1L to "reset-pin", 0x2L to "watchdog", 0x4L to "soft-reset", 0x8L to "lockup",
        0x10000L to "wake-pin", 0x20000L to "wake-lpcomp", 0x40000L to "wake-debug", 0x80000L to "wake-nfc", 0x100000L to "wake-usb",
    )
    fun resetReasonNames(value: Long): String {
        if (value == 0L) return "power-on"
        val names = RESET_REASONS.filter { value and it.first != 0L }.map { it.second }.toMutableList()
        val rest = value and RESET_REASONS.fold(0L) { a, b -> a or b.first }.inv()
        if (rest != 0L) names += "0x%x".format(rest)
        return names.joinToString(",")
    }

    fun parseHealth(p: ByteArray): Health {
        need(p, HEALTH_LEN, "HEALTH")
        return Health(
            u32(p, 0), u16(p, 4), u8(p, 6), u8(p, 7), u8(p, 8), u16(p, 9), u16(p, 11), u8(p, 13), i8(p, 14),
            u16(p, 15), u16(p, 17), i8(p, 19), i8(p, 20), i32(p, 21), u8(p, 25), u8(p, 26), u8(p, 27),
            u8(p, 28), u8(p, 29),
            phoneLost = if (p.size >= HEALTH_LOST_LEN) u32(p, 30) else null,
            ext = if (p.size >= HEALTH_EXT_LEN) HealthExt(u32(p, 34), u8(p, 38), u16(p, 39), u16(p, 41), u8(p, 43)) else null,
            scanLostPerS = if (p.size >= HEALTH_SCAN_LOST_LEN) u16(p, 44) else null,
            power = if (p.size >= HEALTH_POWER_LEN)
                HealthPower(u16(p, 46), u16(p, 48), u16(p, 50), u16(p, 52), u16(p, 54), u8(p, 56), u8(p, 57), u8(p, 58)) else null,
            keyState = if (p.size >= HEALTH_KEY_LEN) u8(p, 59) else null,
            imuCal = if (p.size >= HEALTH_CAL_LEN) HealthImuCal(u8(p, 60), u8(p, 61), u8(p, 62)) else null,
        )
    }

    // KEY_ACK status (build 0x010E). Status 0 is installed (sent only after the key is saved).
    // Status 2 is refused or the save failed. 1, 3 and 4 are reserved (retired); log only.
    const val KEY_ACK_INSTALLED = 0
    const val KEY_ACK_REFUSED = 2
    const val KEY_ACK_LEN = 6

    data class KeyAck(val status: Int, val keyId: Long, val channel: Int)

    /** KEY_ACK (0x1A), 6 bytes: status u8, key_id u32 LE, channel u8. */
    fun parseKeyAck(p: ByteArray): KeyAck {
        need(p, KEY_ACK_LEN, "KEY_ACK")
        return KeyAck(u8(p, 0), u32(p, 1), u8(p, 5))
    }

    /**
     * One row of a POD_KEYS table. [ch] is the channel to use for this pod (0 = none yet).
     * [state] 0 ok, 1 rotating, 2 new (pending key only). [pendCh] is information only.
     */
    data class PodKey(val node: Long, val ch: Int, val keyId: Long, val pendCh: Int, val state: Int)

    /**
     * POD_KEYS table. Bytes 7..10 are reserved and not stored. [legacy] is flags bit 0;
     * flags bit 1 is reserved and ignored. There is no refused field.
     */
    data class PodKeys(val flags: Int, val max: Int, val legacyKeyId: Long, val pods: List<PodKey>) {
        val legacy: Boolean get() = flags and POD_KEYS_LEGACY != 0
    }

    /**
     * POD_KEYS payload. Rejects a payload shorter than 12 bytes, a version other than 1,
     * or a payload shorter than 12 + 11*n. n above 6 is parsed when the bytes are present.
     */
    fun parsePodKeys(p: ByteArray): PodKeys {
        need(p, 12, "POD_KEYS")
        val ver = u8(p, 0)
        if (ver != 1) throw PayloadException("POD_KEYS version $ver")
        val n = u8(p, 11)
        val needLen = 12 + 11 * n
        if (p.size < needLen) throw PayloadException("POD_KEYS payload too short (${p.size} < $needLen)")
        val pods = (0 until n).map { i ->
            val o = 12 + 11 * i
            PodKey(u32(p, o), u8(p, o + 4), u32(p, o + 5), u8(p, o + 9), u8(p, o + 10))
        }
        return PodKeys(u8(p, 1), u8(p, 2), u32(p, 3), pods)
    }

    /** POD_KEYS request: pod_id 0, empty payload. The Desk Pod answers with the table. */
    fun podKeysRequestFrame(seq: Int): ByteArray = encodeFrame(POD_KEYS, seq = seq, podId = 0L)

    /** POD_FORGET: pod_id 0, u32 LE node. 0xFFFFFFFF forgets the legacy shared key. */
    fun podForgetFrame(seq: Int, node: Long): ByteArray {
        val payload = ByteArray(4)
        putU32(payload, 0, node)
        return encodeFrame(POD_FORGET, seq = seq, podId = 0L, payload = payload)
    }

    fun keyAckStatusName(status: Int): String = when (status) {
        KEY_ACK_INSTALLED -> "installed (saved)"
        KEY_ACK_REFUSED -> "refused or save failed"
        1, 3, 4 -> "reserved (retired)"
        else -> status.toString()
    }

    /** KEY_SET header only (ver, index, key_id). The key bytes are never read into a log. */
    data class KeySet(val ver: Int, val index: Int, val keyId: Long)

    fun parseKeySet(p: ByteArray): KeySet {
        need(p, 6, "KEY_SET")
        return KeySet(u8(p, 0), u8(p, 1), u32(p, 2))
    }

    /** TIME_PING payload (protocol.py pack_time): ping_seq, 0, t1, t2 = 0, t3 = 0, u16 0. */
    fun timePingPayload(pingSeq: Int, t1Ms: Long): ByteArray {
        val out = ByteArray(16)
        out[0] = pingSeq.toByte()
        putU32(out, 2, t1Ms and 0xFFFFFFFFL)
        return out
    }

    fun timePingFrame(seq: Int, podId: Long, pingSeq: Int, t1Ms: Long): ByteArray =
        encodeFrame(TIME_PING, seq = seq, podId = podId, payload = timePingPayload(pingSeq, t1Ms))

    const val DETECT_HEADER_LEN = 11
    const val DETECT_RECORD_LEN = 29
    const val DETECT_MAX_RECORDS = 7
    const val UUID16_REMOTE_ID = 0xFFFA

    class DetectRecord(
        val ageMs: Int, val windowDs: Int,
        /** Bluetooth address, least significant byte first as on the wire. */
        val macLsbFirst: ByteArray,
        val meta: Int, val rssiPort: Int, val rssiStbd: Int, val hits: Int, val companyId: Int,
        val fpHash: Int, val rxMask: Int, val pduType: Int, val mfgLen: Int, val mfg: ByteArray, val uuid16: Int,
    ) {
        val addressType: Int get() = meta and 0x03
        val deviceClass: Int get() = (meta ushr 2) and 0x0F
        val longRange: Boolean get() = meta and 0x40 != 0
        val hasManufacturerData: Boolean get() = meta and 0x80 != 0
        val isRemoteId: Boolean get() = uuid16 == UUID16_REMOTE_ID
        /** Printed address, most significant byte first, e.g. 11:22:33:44:55:66. */
        val address: String get() = macLsbFirst.reversed().joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
        /** Last 4 characters of the address (decision 3): never log or show the full address. */
        val addressTail: String get() = address.replace(":", "").takeLast(4)
    }

    class Detect(
        val windowEndMs: Long, val rollX2: Int, val pitchX2: Int, val rollRateDps: Int,
        val attitudeFlags: Int, val tiltCode: Int, val records: List<DetectRecord>,
    ) {
        val tilted: Boolean get() = attitudeFlags and 0x01 != 0
        val imuOk: Boolean get() = attitudeFlags and 0x02 != 0
        val imuMissing: Boolean get() = attitudeFlags and 0x04 != 0
    }

    fun parseDetect(p: ByteArray): Detect {
        need(p, DETECT_HEADER_LEN, "DETECT")
        val n = u8(p, 10)
        if (n > DETECT_MAX_RECORDS || p.size < DETECT_HEADER_LEN + n * DETECT_RECORD_LEN) {
            throw PayloadException("DETECT payload truncated")
        }
        val records = (0 until n).map { i ->
            val o = DETECT_HEADER_LEN + i * DETECT_RECORD_LEN
            val mfgLen = u8(p, o + 18)
            DetectRecord(
                ageMs = u16(p, o), windowDs = u8(p, o + 2), macLsbFirst = p.copyOfRange(o + 3, o + 9),
                meta = u8(p, o + 9), rssiPort = i8(p, o + 10), rssiStbd = i8(p, o + 11), hits = u8(p, o + 12),
                companyId = u16(p, o + 13), fpHash = u8(p, o + 15), rxMask = u8(p, o + 16), pduType = u8(p, o + 17),
                mfgLen = mfgLen, mfg = p.copyOfRange(o + 19, o + 19 + minOf(mfgLen, 8)), uuid16 = u16(p, o + 27),
            )
        }
        return Detect(u32(p, 0), i8(p, 4), i8(p, 5), i16(p, 6), u8(p, 8), u8(p, 9), records)
    }

    const val DETECT2_HDR_LEN = 12
    const val DETECT2_DIGEST_LEN = 18
    const val DETECT2_FULL_MIN = 20
    const val DETECT2_MAX_REC = 11
    const val DETECT_ACK_MAX = 24
    const val DETECT_ACK_ENT = 9
    const val ADV_CAP = 31
    const val DACK_HAVE = 0
    const val DACK_NEED_FULL = 1
    const val D2_ADDR_MASK = 0x03
    const val D2_PDU_MASK = 0x0C
    const val D2_CODED = 0x10
    const val D2_VARIED = 0x20
    const val D2_FULL = 0x80

    class Detect2Record(
        val addrType: Int, val pdu: Int, val coded: Boolean, val varied: Boolean, val full: Boolean,
        /** Bluetooth address, least significant byte first as on the wire. Not for logs or the screen. */
        val macLsbFirst: ByteArray,
        val infoHash: Int, val ageMs: Int, val spanDs: Int,
        val rssiPort: Int, val rssiStbd: Int, val peakRssi: Int, val hitsPort: Int, val hitsStbd: Int,
        val adv: ByteArray, val rsp: ByteArray,
    )

    class Detect2(
        val windowEndMs: Long, val rollX2: Int, val pitchX2: Int, val rollRateDps: Int,
        val attitudeFlags: Int, val tiltCode: Int, val n: Int, val nSeen: Int,
        val records: List<Detect2Record>,
    )

    /**
     * DETECT2 (0x78). A record is skipped when it is shorter than a digest, a full record is
     * shorter than 20 bytes, or adv_len/rsp_len exceed 31 or their own record. Bytes after the
     * known fields are skipped by the record's own length. Stops at [n] records or the payload end.
     */
    fun parseDetect2(p: ByteArray): Detect2 {
        need(p, DETECT2_HDR_LEN, "DETECT2")
        val n = u8(p, 10)
        val records = ArrayList<Detect2Record>()
        var o = DETECT2_HDR_LEN
        var got = 0
        while (got < n && o < p.size) {
            val size = u8(p, o) + 1
            if (o + size > p.size) break
            parseDetect2Record(p, o, size)?.let { records += it }
            o += size
            got++
        }
        return Detect2(u32(p, 0), i8(p, 4), i8(p, 5), i16(p, 6), u8(p, 8), u8(p, 9), n, u8(p, 11), records)
    }

    private fun parseDetect2Record(p: ByteArray, o: Int, size: Int): Detect2Record? {
        if (size < DETECT2_DIGEST_LEN) return null
        val meta = u8(p, o + 1)
        val full = meta and D2_FULL != 0
        if (full && size < DETECT2_FULL_MIN) return null
        var adv = ByteArray(0)
        var rsp = ByteArray(0)
        if (full) {
            val advLen = u8(p, o + 18)
            if (advLen > ADV_CAP || 19 + advLen + 1 > size) return null
            val rspLen = u8(p, o + 19 + advLen)
            if (rspLen > ADV_CAP || 20 + advLen + rspLen > size) return null
            adv = p.copyOfRange(o + 19, o + 19 + advLen)
            rsp = p.copyOfRange(o + 20 + advLen, o + 20 + advLen + rspLen)
        }
        return Detect2Record(
            addrType = meta and D2_ADDR_MASK, pdu = (meta and D2_PDU_MASK) ushr 2,
            coded = meta and D2_CODED != 0, varied = meta and D2_VARIED != 0, full = full,
            macLsbFirst = p.copyOfRange(o + 2, o + 8), infoHash = u16(p, o + 8), ageMs = u16(p, o + 10),
            spanDs = u8(p, o + 12), rssiPort = i8(p, o + 13), rssiStbd = i8(p, o + 14), peakRssi = i8(p, o + 15),
            hitsPort = u8(p, o + 16), hitsStbd = u8(p, o + 17), adv = adv, rsp = rsp,
        )
    }

    class DetectAck(val op: Int, val entries: List<DetectAckEntry>) {
        val n: Int get() = entries.size
    }

    /** One DETECT_ACK entry. The address is for the frame only. */
    class DetectAckEntry(val addrType: Int, val macLsbFirst: ByteArray, val infoHash: Int)

    fun parseDetectAck(p: ByteArray): DetectAck {
        need(p, 2, "DETECT_ACK")
        val n = u8(p, 1)
        if (n > DETECT_ACK_MAX || p.size < 2 + n * DETECT_ACK_ENT) throw PayloadException("DETECT_ACK payload truncated")
        val entries = (0 until n).map { i ->
            val q = 2 + i * DETECT_ACK_ENT
            DetectAckEntry(u8(p, q), p.copyOfRange(q + 1, q + 7), u16(p, q + 7))
        }
        return DetectAck(u8(p, 0), entries)
    }

    fun detectAckPayload(op: Int, entries: List<DetectAckEntry>): ByteArray {
        val n = minOf(entries.size, DETECT_ACK_MAX)
        val out = ByteArray(2 + n * DETECT_ACK_ENT)
        out[0] = op.toByte()
        out[1] = n.toByte()
        for (i in 0 until n) {
            val e = entries[i]
            val q = 2 + i * DETECT_ACK_ENT
            out[q] = e.addrType.toByte()
            e.macLsbFirst.copyInto(out, q + 1, 0, minOf(6, e.macLsbFirst.size))
            out[q + 7] = (e.infoHash and 0xFF).toByte()
            out[q + 8] = ((e.infoHash ushr 8) and 0xFF).toByte()
        }
        return out
    }

    fun detectAckFrame(seq: Int, podId: Long, op: Int, entries: List<DetectAckEntry>): ByteArray =
        encodeFrame(DETECT_ACK, seq = seq, podId = podId, payload = detectAckPayload(op, entries))

    const val STEER_LEN = 27
    /** STEER RSSI value for "not heard on this patch". */
    const val RSSI_NOT_HEARD = -128

    /**
     * STEER (0x73), 27 bytes, firmware/PROTOCOL.md "STEER": the single strongest source
     * in the pod's last 1 s window. Port is pod B (the IMU board), starboard pod A; port
     * stronger means the source is to the left.
     */
    class Steer(
        val steerSeq: Int, val flags: Int, val windowEndMs: Long, val ageMs: Int, val srcId: Int,
        val rssiPort: Int, val rssiStbd: Int, val peakRssi: Int, val hitsPort: Int, val hitsStbd: Int,
        val companyId: Int, val devClass: Int, val addrType: Int,
        /** Address as received, least significant byte first (as in DETECT). */
        val macLsbFirst: ByteArray,
        val rollX2: Int, val pitchX2: Int,
        /** Build 0x0103 multi-source records (byte 27 count 1-2); empty for 27-byte frames. */
        val extras: List<SteerExtra> = emptyList(),
        /** Byte 27 bits 4-7 (record format); 0 for 27-byte frames. */
        val extFormat: Int = 0,
        /** The extension was present but unreadable: only bytes 0-26 were used. */
        val extTruncated: Boolean = false,
        /** Format 2 gyro yaw (firmware 0x010C); null when the format is not 2 or the length does not fit. */
        val yaw: GyroYaw? = null,
    ) {
        val target: Boolean get() = flags and STEER_F_TARGET != 0
        val newSource: Boolean get() = flags and STEER_F_NEW != 0
        val linked: Boolean get() = flags and STEER_F_LINKED != 0
        val gated: Boolean get() = flags and STEER_F_GATED != 0
        val imuOk: Boolean get() = flags and STEER_F_IMU_OK != 0
        val muted: Boolean get() = flags and STEER_F_MUTED != 0
        /** Bit 6: pod B uses a saved IMU calibration (set only with the IMU ok). */
        val imuCal: Boolean get() = flags and STEER_F_IMU_CAL != 0
        val portHeard: Boolean get() = rssiPort != RSSI_NOT_HEARD
        /**
         * Pod B (the port patch and the IMU) is missing from this report: port not heard and
         * the IMU-ok flag clear. That is the board-to-board link, not a direction: a source
         * heard at -20 dBm on starboard is not inaudible on port 10 cm away.
         */
        val portBoardSilent: Boolean get() = !portHeard && !imuOk
        val stbdHeard: Boolean get() = rssiStbd != RSSI_NOT_HEARD
        /** Last 4 characters of the address: never log or show the full address. */
        val addressTail: String get() = macLsbFirst.reversed().joinToString("") { "%02X".format(it.toInt() and 0xFF) }.takeLast(4)
    }

    /**
     * One extra STEER source record (build 0x0103, PROTOCOL.md "STEER" multi-source): 6 bytes
     * src_id u16, rssi_port i8, rssi_stbd i8, hits nibbles (port low, stbd high), rflags
     * (bit 0 new, bit 1 linked, bits 2-4 class). No address. Ellipse rays join DETECT2 by src_id only.
     */
    data class SteerExtra(
        val srcId: Int, val rssiPort: Int, val rssiStbd: Int, val hitsPort: Int, val hitsStbd: Int,
        val newSource: Boolean, val linked: Boolean, val devClass: Int,
    )

    const val STEER_EXTRA_LEN = 6
    const val STEER_MAX_EXTRAS = 2
    const val STEER_YAW_LEN = 10
    /** t_off_ms in a format-2 yaw block: cable clock sync not ready. */
    const val YAW_T_OFF_UNKNOWN = -32768
    const val YAW_F_RUNNING = 0x01
    const val YAW_F_BIAS = 0x02
    const val YAW_F_STILL = 0x04
    const val YAW_F_REG = 0x08
    const val YAW_F_LOST = 0x10
    const val YAW_EPOCH_SHIFT = 5

    /**
     * 10-byte STEER format-2 gyro yaw (PROTOCOL.md "Gyro yaw"), little-endian.
     * yaw grows as the nose turns right (DJI sense). Unwrapped = turns * 360 + yawX10 / 10.
     */
    class GyroYaw(
        val yawX10: Int, val yawFixedX10: Int, val biasZMdps: Int,
        val tOffMs: Int, val turns: Int, val yflags: Int,
    ) {
        val sampleReady: Boolean get() = tOffMs != YAW_T_OFF_UNKNOWN
        /** window_end_ms + t_off_ms on pod A's clock; null when [tOffMs] is unknown. */
        fun sampleMs(windowEndMs: Long): Long? = if (sampleReady) windowEndMs + tOffMs.toLong() else null
        val unwrappedDeg: Double get() = turns * 360.0 + yawX10 / 10.0
        val epoch: Int get() = (yflags ushr YAW_EPOCH_SHIFT) and 0x07
    }

    /**
     * Format 2 yaw: count 0 and len 38, or record tails summing to exactly 10 bytes
     * (rec_len 16 with one extra, 11 with two). Any other length means no yaw.
     */
    fun extractSteerYaw(p: ByteArray, format: Int, count: Int): GyroYaw? {
        if (format != 2) return null
        val yaw = ByteArray(STEER_YAW_LEN)
        if (count == 0) {
            if (p.size != STEER_LEN + 1 + STEER_YAW_LEN) return null
            p.copyInto(yaw, 0, STEER_LEN + 1, STEER_LEN + 1 + STEER_YAW_LEN)
        } else {
            if (count > STEER_MAX_EXTRAS) return null
            val recLen = (p.size - (STEER_LEN + 1)) / count
            if (recLen < STEER_EXTRA_LEN || (recLen - STEER_EXTRA_LEN) * count != STEER_YAW_LEN) return null
            val tail = recLen - STEER_EXTRA_LEN
            var o = 0
            for (i in 0 until count) {
                val start = STEER_LEN + 1 + i * recLen + STEER_EXTRA_LEN
                p.copyInto(yaw, o, start, start + tail)
                o += tail
            }
        }
        return GyroYaw(
            yawX10 = u16(yaw, 0), yawFixedX10 = u16(yaw, 2), biasZMdps = i16(yaw, 4),
            tOffMs = i16(yaw, 6), turns = i8(yaw, 8), yflags = u8(yaw, 9),
        )
    }

    fun parseSteer(p: ByteArray): Steer {
        need(p, STEER_LEN, "STEER")
        var extras = emptyList<SteerExtra>()
        var format = 0
        var truncated = false
        var count = 0
        if (p.size > STEER_LEN) {
            val ext = u8(p, STEER_LEN)
            count = ext and 0x0F
            format = ext ushr 4
            // Same rules as btrx_bearing_parse_steer: extras only with a target and format >= 1.
            if (u8(p, 1) and STEER_F_TARGET != 0 && format != 0 && count > 0) {
                val recLen = (p.size - (STEER_LEN + 1)) / count
                if (count > STEER_MAX_EXTRAS || recLen < STEER_EXTRA_LEN) {
                    truncated = true
                } else {
                    extras = (0 until count).map { i ->
                        val o = STEER_LEN + 1 + i * recLen
                        val hits = u8(p, o + 4)
                        val rf = u8(p, o + 5)
                        SteerExtra(
                            srcId = u16(p, o), rssiPort = i8(p, o + 2), rssiStbd = i8(p, o + 3),
                            hitsPort = hits and 0x0F, hitsStbd = hits ushr 4,
                            newSource = rf and 0x01 != 0, linked = rf and 0x02 != 0, devClass = (rf ushr 2) and 0x07,
                        )
                    }
                }
            }
        }
        val yaw = if (format == 2 && !truncated) extractSteerYaw(p, format, count) else null
        return Steer(
            steerSeq = u8(p, 0), flags = u8(p, 1), windowEndMs = u32(p, 2), ageMs = u16(p, 6), srcId = u16(p, 8),
            rssiPort = i8(p, 10), rssiStbd = i8(p, 11), peakRssi = i8(p, 12), hitsPort = u8(p, 13), hitsStbd = u8(p, 14),
            companyId = u16(p, 15), devClass = u8(p, 17), addrType = u8(p, 18), macLsbFirst = p.copyOfRange(19, 25),
            rollX2 = i8(p, 25), pitchX2 = i8(p, 26),
            extras = extras, extFormat = format, extTruncated = truncated, yaw = yaw,
        )
    }

    /** STEER encoder (protocol.py pack_steer), for tests and the bench simulator. */
    fun steerPayload(s: Steer): ByteArray {
        val out = ByteArray(STEER_LEN)
        out[0] = s.steerSeq.toByte(); out[1] = s.flags.toByte()
        putU32(out, 2, s.windowEndMs)
        out[6] = s.ageMs.toByte(); out[7] = (s.ageMs ushr 8).toByte()
        out[8] = s.srcId.toByte(); out[9] = (s.srcId ushr 8).toByte()
        out[10] = s.rssiPort.toByte(); out[11] = s.rssiStbd.toByte(); out[12] = s.peakRssi.toByte()
        out[13] = s.hitsPort.toByte(); out[14] = s.hitsStbd.toByte()
        out[15] = s.companyId.toByte(); out[16] = (s.companyId ushr 8).toByte()
        out[17] = s.devClass.toByte(); out[18] = s.addrType.toByte()
        s.macLsbFirst.copyInto(out, 19, 0, minOf(6, s.macLsbFirst.size))
        out[25] = s.rollX2.toByte(); out[26] = s.pitchX2.toByte()
        return out
    }

    data class SteerMute(val op: Int, val srcId: Int)

    fun parseSteerMute(p: ByteArray): SteerMute {
        need(p, 3, "STEER_MUTE")
        return SteerMute(u8(p, 0), u16(p, 1))
    }

    fun muteOpName(op: Int): String = when (op) {
        MUTE_CLEAR -> "clear"
        MUTE_ADD -> "add"
        MUTE_REMOVE -> "remove"
        MUTE_IGNORE -> "ignore"
        MUTE_UNIGNORE -> "unignore"
        else -> op.toString()
    }

    fun imuCalOpName(op: Int): String = when (op) {
        IMUCAL_OP_CLEAR -> "clear"
        IMUCAL_OP_LEVEL -> "level"
        IMUCAL_OP_STBD -> "starboard"
        IMUCAL_OP_QUERY -> "status"
        IMUCAL_OP_SESSION -> "compass session"
        IMUCAL_OP_SESSION_END -> "end compass session"
        else -> op.toString()
    }

    /** Short status names, as protocol.py IMUCAL_STATUS_NAME (logs; the screen uses BtrxImuCal.statusText). */
    fun imuCalStatusName(status: Int): String = when (status) {
        IMUCAL_OK -> "ok"
        IMUCAL_MOTION -> "too much motion"
        IMUCAL_TILT_SMALL -> "tilt too small"
        IMUCAL_NOT_LEVEL -> "not level"
        IMUCAL_NEED_LEVEL -> "needs level first"
        IMUCAL_NO_IMU -> "no IMU"
        IMUCAL_NOT_ROLL -> "not a roll"
        IMUCAL_BAD_OP -> "bad op"
        IMUCAL_SAVE_FAIL -> "worked out but not saved"
        IMUCAL_BUSY -> "still measuring"
        IMUCAL_NO_COMPASS -> "no compass"
        IMUCAL_FIELD_DISTURBED -> "field disturbed or chip error"
        IMUCAL_SESSION_TIMEOUT -> "session timed out"
        IMUCAL_NO_SESSION -> "no session"
        else -> status.toString()
    }

    const val IMU_CAL_LEN = 2
    /** Op 4 with an airframe tag: op, tag, airframe u16 LE. */
    const val IMU_CAL_AIRFRAME_LEN = 4
    const val IMU_CAL_ACK_LEN = 15
    /** BNO055 IMU_CAL_ACK (build 0x010F): the 15-byte form plus cal, hdg_q, airframe, ref_ut. */
    const val IMU_CAL_ACK2_LEN = 20

    /** [airframe] is set only when the payload is at least 4 bytes (0 means none, and is still present). */
    data class ImuCal(val op: Int, val tag: Int, val airframe: Int? = null)

    /** IMU_CAL (0x75), 2 bytes: op, tag; 4 when op 4 carries an airframe tag. Logged when the app sends it. */
    fun parseImuCal(p: ByteArray): ImuCal {
        need(p, IMU_CAL_LEN, "IMU_CAL")
        return ImuCal(u8(p, 0), u8(p, 1), if (p.size >= IMU_CAL_AIRFRAME_LEN) u16(p, 2) else null)
    }

    /**
     * IMU_CAL_ACK (0x76), 15 bytes little-endian (PROTOCOL.md "IMU_CAL"): pod B's answer,
     * relayed by pod A (which makes up "no IMU" itself after 6 s). The frame has the ack
     * flag, and the error flag when status is not 0.
     */
    data class ImuCalAck(
        val op: Int, val tag: Int, val status: Int, val flags: Int,
        /** Roll now, 0.5 deg, + starboard down, as the calibration in use reads it. */
        val rollX2: Int,
        /** Pitch now, 0.5 deg, + nose up. */
        val pitchX2: Int,
        /** Level: the board's tilt from flat; starboard down: how far it was tipped. 0.5 deg. */
        val tiltX2: Int,
        /** Mounting in use: 0 component side up, 1 down, 255 not known. */
        val face: Int,
        /** Board Y arrow: 0 forward, 1 aft, 2 port, 3 starboard, 255 not known. */
        val yPoints: Int,
        /** Gyro offset in board axes, 0.1 deg/s (x, y, z). */
        val gyroBiasX10: List<Int>,
        /** Chip calibration (build 0x010F, 20-byte form). Null on the 15-byte form: unknown, never 0. */
        val cal: Int? = null,
        /** Heading quality 0-3. Null on the 15-byte form. */
        val hdgQ: Int? = null,
        /** Airframe tag of the open session, else of the saved calibration. 0 means none. Null on the 15-byte form. */
        val airframe: Int? = null,
        /** Reference field, microtesla. 0 means none. Null on the 15-byte form. */
        val refUt: Int? = null,
    ) {
        val calibrated: Boolean get() = flags and IMUCAL_F_CALIBRATED != 0
        val levelHeld: Boolean get() = flags and IMUCAL_F_LEVEL_HELD != 0
        val imuOk: Boolean get() = flags and IMUCAL_F_IMU_OK != 0
        val sessionOpen: Boolean get() = flags and IMUCAL_F_SESSION != 0
        val compassSaved: Boolean get() = flags and IMUCAL_F_COMPASS_SAVED != 0
        val trusted: Boolean get() = flags and IMUCAL_F_TRUSTED != 0
        val repeatPartA: Boolean get() = flags and IMUCAL_F_REPEAT_PART_A != 0
    }

    fun parseImuCalAck(p: ByteArray): ImuCalAck {
        need(p, IMU_CAL_ACK_LEN, "IMU_CAL_ACK")
        val ext = p.size >= IMU_CAL_ACK2_LEN
        return ImuCalAck(
            op = u8(p, 0), tag = u8(p, 1), status = u8(p, 2), flags = u8(p, 3), rollX2 = i8(p, 4), pitchX2 = i8(p, 5),
            tiltX2 = u8(p, 6), face = u8(p, 7), yPoints = u8(p, 8), gyroBiasX10 = listOf(i16(p, 9), i16(p, 11), i16(p, 13)),
            cal = if (ext) u8(p, 15) else null,
            hdgQ = if (ext) u8(p, 16) else null,
            airframe = if (ext) u16(p, 17) else null,
            refUt = if (ext) u8(p, 19) else null,
        )
    }

    /** IMU_CAL_ACK encoder (protocol.py pack_imu_cal_ack), for tests. 20 bytes when any extended field is present. */
    fun imuCalAckPayload(a: ImuCalAck): ByteArray {
        val ext = a.cal != null || a.hdgQ != null || a.airframe != null || a.refUt != null
        val out = ByteArray(if (ext) IMU_CAL_ACK2_LEN else IMU_CAL_ACK_LEN)
        out[0] = a.op.toByte(); out[1] = a.tag.toByte(); out[2] = a.status.toByte(); out[3] = a.flags.toByte()
        out[4] = a.rollX2.toByte(); out[5] = a.pitchX2.toByte(); out[6] = a.tiltX2.toByte()
        out[7] = a.face.toByte(); out[8] = a.yPoints.toByte()
        for (i in 0 until 3) {
            val v = a.gyroBiasX10.getOrElse(i) { 0 }
            out[9 + 2 * i] = v.toByte(); out[10 + 2 * i] = (v ushr 8).toByte()
        }
        if (ext) {
            out[15] = (a.cal ?: 0).toByte()
            out[16] = (a.hdgQ ?: 0).toByte()
            val air = a.airframe ?: 0
            out[17] = air.toByte(); out[18] = (air ushr 8).toByte()
            out[19] = (a.refUt ?: 0).toByte()
        }
        return out
    }

    fun imuFaceName(face: Int): String = when (face) { 0 -> "up"; 1 -> "down"; else -> "?" }
    fun imuYName(y: Int): String = when (y) { 0 -> "fwd"; 1 -> "aft"; 2 -> "port"; 3 -> "stbd"; else -> "?" }
    fun imuCalFlagNames(flags: Int): String = buildList {
        if (flags and IMUCAL_F_CALIBRATED != 0) add("calibrated")
        if (flags and IMUCAL_F_LEVEL_HELD != 0) add("level-held")
        if (flags and IMUCAL_F_IMU_OK != 0) add("imu")
        if (flags and IMUCAL_F_SESSION != 0) add("session")
        if (flags and IMUCAL_F_COMPASS_SAVED != 0) add("compass-saved")
        if (flags and IMUCAL_F_TRUSTED != 0) add("trusted")
        if (flags and IMUCAL_F_REPEAT_PART_A != 0) add("recheck-mount")
    }.joinToString(",").ifEmpty { "none" }

    /** BNO055 calibration nibbles: bits 6-7 system, 4-5 gyro, 2-3 accelerometer, 0-1 magnetometer. */
    fun calSys(cal: Int): Int = (cal shr 6) and 3
    fun calGyro(cal: Int): Int = (cal shr 4) and 3
    fun calAccel(cal: Int): Int = (cal shr 2) and 3
    fun calMag(cal: Int): Int = cal and 3
    fun calQuad(cal: Int): String = "${calSys(cal)}/${calGyro(cal)}/${calAccel(cal)}/${calMag(cal)}"

    /** Heading quality 0-3. Anything else is the number, so a stray value stays visible. */
    fun hdgQName(q: Int): String = when (q) {
        0 -> "none"
        1 -> "poor"
        2 -> "fair"
        3 -> "good"
        else -> q.toString()
    }

    // ---- ORIENT (0x77), 17 bytes: t_ms u32 LE, then the 13-byte orientation block ----

    const val ORIENT_LEN = 17
    const val ORI_HEADING_NONE = 0xFFFF
    const val ORI_F_OK = 0x01
    const val ORI_F_MAGNETIC = 0x02
    const val ORI_F_MAG_CAL = 0x04
    const val ORI_F_FULL_CAL = 0x08
    const val ORI_F_RESTORED = 0x10
    const val ORI_F_SYS_ERROR = 0x20
    const val ORI_F_FIELD_OFF = 0x40
    const val ORI_F_TRUSTED = 0x80
    private val ORIENT_FLAGS = listOf(
        ORI_F_OK to "ok", ORI_F_MAGNETIC to "magnetic", ORI_F_MAG_CAL to "mag-cal", ORI_F_FULL_CAL to "full-cal",
        ORI_F_RESTORED to "restored", ORI_F_SYS_ERROR to "sys-error", ORI_F_FIELD_OFF to "field-off", ORI_F_TRUSTED to "trusted",
    )
    fun orientFlagNames(flags: Int): String = flagNames(flags, ORIENT_FLAGS)

    data class Orient(
        val tMs: Long,
        val flags: Int,
        val cal: Int,
        val magUt: Int,
        /** Null when the pod sends 0xFFFF (no heading yet). */
        val headingX10: Int?,
        /** Quaternion w, x, y, z, 16384 per unit. */
        val q: List<Int>,
    ) {
        val ok: Boolean get() = flags and ORI_F_OK != 0
        val magnetic: Boolean get() = flags and ORI_F_MAGNETIC != 0
        val magCal3: Boolean get() = flags and ORI_F_MAG_CAL != 0
        val fullCal3: Boolean get() = flags and ORI_F_FULL_CAL != 0
        val restored: Boolean get() = flags and ORI_F_RESTORED != 0
        val sysError: Boolean get() = flags and ORI_F_SYS_ERROR != 0
        val fieldOff: Boolean get() = flags and ORI_F_FIELD_OFF != 0
        val trusted: Boolean get() = flags and ORI_F_TRUSTED != 0
        val headingDeg: Double? get() = headingX10?.div(10.0)
    }

    fun parseOrient(p: ByteArray): Orient {
        need(p, ORIENT_LEN, "ORIENT")
        val heading = u16(p, 7)
        return Orient(
            tMs = u32(p, 0), flags = u8(p, 4), cal = u8(p, 5), magUt = u8(p, 6),
            headingX10 = if (heading == ORI_HEADING_NONE) null else heading,
            q = listOf(i16(p, 9), i16(p, 11), i16(p, 13), i16(p, 15)),
        )
    }

    /** ORIENT encoder, for tests. */
    fun orientPayload(o: Orient): ByteArray {
        val out = ByteArray(ORIENT_LEN)
        putU32(out, 0, o.tMs)
        out[4] = o.flags.toByte(); out[5] = o.cal.toByte(); out[6] = o.magUt.toByte()
        val heading = o.headingX10 ?: ORI_HEADING_NONE
        out[7] = heading.toByte(); out[8] = (heading ushr 8).toByte()
        for (i in 0 until 4) {
            val v = o.q.getOrElse(i) { 0 }
            out[9 + 2 * i] = v.toByte(); out[10 + 2 * i] = (v ushr 8).toByte()
        }
        return out
    }

    // ---- payloads R2C sends ----

    /**
     * IMU_CAL (0x75) payload: op, tag. Four bytes (u16 LE airframe) only for op 4 when [airframe]
     * is present and not 0. 0 or absent means none, and the 2-byte form is sent.
     */
    fun imuCalPayload(op: Int, tag: Int, airframe: Int? = null): ByteArray {
        val base = byteArrayOf(op.toByte(), tag.toByte())
        if (airframe == null || op != IMUCAL_OP_SESSION || airframe == 0) return base
        return byteArrayOf(op.toByte(), tag.toByte(), (airframe and 0xFF).toByte(), ((airframe ushr 8) and 0xFF).toByte())
    }

    /**
     * A complete IMU_CAL frame, sent like STEER_MUTE: to the paired Drone Pod's node (pod
     * A, which passes it to pod B over the cable), header pod_id = the paired pod's.
     */
    fun imuCalFrame(seq: Int, podId: Long, op: Int, tag: Int, airframe: Int? = null): ByteArray =
        encodeFrame(IMU_CAL, seq = seq, podId = podId, payload = imuCalPayload(op, tag, airframe))

    /** STEER_MUTE (0x74) payload: op u8, src_id u16 (protocol.py pack_steer_mute). */
    fun steerMutePayload(op: Int, srcId: Int = 0): ByteArray = byteArrayOf(op.toByte(), srcId.toByte(), (srcId ushr 8).toByte())

    /**
     * A complete STEER_MUTE frame. R2C sends it to the paired Drone Pod's node (the
     * starboard board, which builds STEER); the header carries that pod's pod_id.
     */
    fun steerMuteFrame(seq: Int, podId: Long, op: Int, srcId: Int = 0): ByteArray =
        encodeFrame(STEER_MUTE, seq = seq, podId = podId, payload = steerMutePayload(op, srcId))

    fun roleGetFrame(seq: Int): ByteArray = encodeFrame(ROLE_GET, seq = seq)

    // ---- Desk Pod button confirmation (build 0x0108, PROTOCOL.md "Desk Pod button confirmation") ----

    const val CONFIRM_VERSION = 1
    const val CONFIRM_REQ_LEN = 6
    const val CONFIRM_RSP_LEN = 4
    // CONFIRM_REQ action
    const val CFM_ACTION_DESK_PAIR = 1
    const val CFM_ACTION_FACTORY_RESET = 2
    // CONFIRM_REQ state
    const val CFM_ASK = 0
    const val CFM_DONE = 1
    const val CFM_DROPPED = 2
    const val CFM_DONE_NO_APP = 3
    // CONFIRM_RSP answer
    const val CFM_CANCEL = 0
    const val CFM_CONFIRM = 1
    const val CFM_SHOWN = 2
    const val CFM_KEEPALIVE = 3
    /** The Desk Pod's keepalive cadence for a responsive app (it waits 10 s). */
    const val CONFIRM_KEEPALIVE_MS = 5_000L
    /** The Desk Pod acts without asking when nothing answers a token this soon. */
    const val CONFIRM_SHOWN_MS = 3_000L
    const val CONFIRM_TIMEOUT_S = 15

    data class ConfirmReq(val version: Int, val action: Int, val token: Int, val timeoutS: Int, val state: Int)

    /** CONFIRM_REQ (0x17): 6 bytes; a version other than 1 is parsed and left to the caller to drop. */
    fun parseConfirmReq(p: ByteArray): ConfirmReq {
        need(p, CONFIRM_REQ_LEN, "CONFIRM_REQ")
        return ConfirmReq(u8(p, 0), u8(p, 1), u16(p, 2), u8(p, 4), u8(p, 5))
    }

    data class ConfirmRsp(val version: Int, val token: Int, val answer: Int)

    fun parseConfirmRsp(p: ByteArray): ConfirmRsp {
        need(p, CONFIRM_RSP_LEN, "CONFIRM_RSP")
        return ConfirmRsp(u8(p, 0), u16(p, 1), u8(p, 3))
    }

    fun confirmRspPayload(token: Int, answer: Int): ByteArray =
        byteArrayOf(CONFIRM_VERSION.toByte(), token.toByte(), (token shr 8).toByte(), answer.toByte())

    /** CONFIRM_RSP to the Desk Pod's own node (pod_id 0). */
    fun confirmRspFrame(seq: Int, token: Int, answer: Int): ByteArray =
        encodeFrame(CONFIRM_RSP, seq = seq, payload = confirmRspPayload(token, answer))

    fun confirmActionName(a: Int): String = when (a) { CFM_ACTION_DESK_PAIR -> "desk-pair"; CFM_ACTION_FACTORY_RESET -> "factory-reset"; else -> a.toString() }
    fun confirmStateName(s: Int): String = when (s) { CFM_ASK -> "ask"; CFM_DONE -> "done"; CFM_DROPPED -> "dropped"; CFM_DONE_NO_APP -> "done-no-app"; else -> s.toString() }
    fun confirmAnswerName(a: Int): String = when (a) { CFM_CANCEL -> "cancel"; CFM_CONFIRM -> "confirm"; CFM_SHOWN -> "shown"; CFM_KEEPALIVE -> "keepalive"; else -> a.toString() }

    /** PAIR_OPEN seconds outside 10..120 (or none) mean 60 on the pod. */
    const val PAIR_OPEN_DEFAULT_S = 60

    /** PAIR_OPEN (0x16) payload: 0 bytes, or seconds u8 (10..120; anything else means 60). */
    fun pairOpenPayload(seconds: Int? = null): ByteArray = seconds?.let { byteArrayOf(it.coerceIn(0, 255).toByte()) } ?: ByteArray(0)

    /** PAIR_OPEN to the paired pod's node (pod A), header pod_id = the paired pod's, like STEER_MUTE. */
    fun pairOpenFrame(seq: Int, podId: Long, seconds: Int? = null): ByteArray =
        encodeFrame(PAIR_OPEN, seq = seq, podId = podId, payload = pairOpenPayload(seconds))

    /**
     * DESK_PAIR to the Desk Pod's own node from its phone link: the firmware's bench-test path
     * opens the Desk Pod window as if its button were tapped (answered by DESK_PAIR open=1 source 2).
     */
    fun deskPairOpenFrame(seq: Int): ByteArray = encodeFrame(DESK_PAIR, seq = seq)

    const val PAIR_CONFIRM_LEN = 61
    const val PSK_MAX = 32
    const val NAME_LEN = 12

    /**
     * PAIR_CONFIRM (0x11), 61 bytes: pod_id u32, nonce 8, role_a, role_b, confirm,
     * channel, psk_len, psk 32, name 12 (protocol.py pack_pair_confirm). Version 1
     * always sends channel 0 with no key: the Desk Pod sends the pairing key itself
     * (KEY_SET) after PAIR_ACK. confirm 0 is declined by the pod and does not unpair it;
     * this app never sends confirm 0. [channel] and [psk] exist only so the firmware
     * test vector can be reproduced.
     */
    fun pairConfirmPayload(
        podId: Long, nonce: ByteArray, roleA: Int = ROLE_STARBOARD, roleB: Int = ROLE_PORT,
        confirm: Int = 1, channel: Int = 0, psk: ByteArray = ByteArray(0), name: String = "",
    ): ByteArray {
        require(nonce.size == NONCE_LEN) { "nonce must be $NONCE_LEN bytes" }
        require(psk.size == 0 || psk.size == 16 || psk.size == PSK_MAX) { "psk must be empty, 16 or 32 bytes" }
        val out = ByteArray(PAIR_CONFIRM_LEN)
        putU32(out, 0, podId)
        nonce.copyInto(out, 4)
        out[12] = roleA.toByte(); out[13] = roleB.toByte(); out[14] = confirm.toByte()
        out[15] = channel.toByte(); out[16] = psk.size.toByte()
        psk.copyInto(out, 17)
        val ascii = name.map { if (it.code in 0x20..0x7E) it.code.toByte() else '?'.code.toByte() }.take(NAME_LEN)
        ascii.forEachIndexed { i, b -> out[49 + i] = b }
        return out
    }

    /** A complete PAIR_CONFIRM frame; the header carries the pod_id being assigned, as r2c_sim does. */
    fun pairConfirmFrame(seq: Int, podId: Long, nonce: ByteArray, roleA: Int = ROLE_STARBOARD, roleB: Int = ROLE_PORT, confirm: Int = 1): ByteArray =
        encodeFrame(PAIR_CONFIRM, seq = seq, podId = podId, payload = pairConfirmPayload(podId, nonce, roleA, roleB, confirm))

    /**
     * The pod_id R2C gives a Drone Pod at pairing: FNV-1a (32 bit) over dev_a's four
     * little-endian bytes, never 0 (0 means "keep the current id" and marks unpaired
     * frames). The same on iPad (BtrxProtocol.podId(forDevA:)), so both tablets name a
     * pod the same way. Brief section 6 suggests "the low 32 bits of a hash of dev_a".
     */
    fun podIdFor(devA: Long): Long {
        var h = 0x811C9DC5L
        for (i in 0 until 4) {
            h = h xor ((devA ushr (8 * i)) and 0xFF)
            h = (h * 0x01000193L) and 0xFFFFFFFFL
        }
        return if (h == 0L) 1L else h
    }

    // ---- little-endian helpers ----

    fun u8(b: ByteArray, o: Int): Int = b[o].toInt() and 0xFF
    fun i8(b: ByteArray, o: Int): Int = b[o].toInt()
    fun u16(b: ByteArray, o: Int): Int = u8(b, o) or (u8(b, o + 1) shl 8)
    fun i16(b: ByteArray, o: Int): Int = u16(b, o).toShort().toInt()
    fun u32(b: ByteArray, o: Int): Long = (u16(b, o).toLong() or (u16(b, o + 2).toLong() shl 16))
    fun i32(b: ByteArray, o: Int): Int = u32(b, o).toInt()

    fun putU32(b: ByteArray, o: Int, v: Long) {
        b[o] = v.toByte(); b[o + 1] = (v ushr 8).toByte(); b[o + 2] = (v ushr 16).toByte(); b[o + 3] = (v ushr 24).toByte()
    }

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    fun fromHex(s: String): ByteArray {
        val clean = s.filterNot { it.isWhitespace() }
        require(clean.length % 2 == 0) { "odd hex length" }
        return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
