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
    /** Build 0x0111: SRC_REPORT, NEW_SIGNAL, SIGNAL_ACK, MUTE_ACK. Older pods are too old to use. */
    const val BUILD_SRC_REPORT = 0x0111
    fun speaksSrcReport(buildHash: Int?): Boolean = buildHash != null && buildHash >= BUILD_SRC_REPORT
    /** Build 0x0120: RAM session-ignore table, SESSION_IGNORE 0x81 / ACK 0x82, 78-byte HEALTH. */
    const val BUILD_SESSION_IGNORE = 0x0120
    fun sessionIgnoreSupported(buildHash: Int?): Boolean = buildHash != null && buildHash >= BUILD_SESSION_IGNORE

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
    /** Retired in 0x0111. Named so a log can say what was dropped. Do not send. */
    const val DETECT = 0x70
    const val IMU_SAMPLE = 0x71
    const val ADV_SAMPLE = 0x72
    /** Retired in 0x0111. Named so a log can say what was dropped. Do not send. */
    const val STEER = 0x73
    const val STEER_MUTE = 0x74
    const val IMU_CAL = 0x75
    const val IMU_CAL_ACK = 0x76
    /** Starboard board to R2C: orientation block (build 0x010D; from 0x0111 only while heading is trusted). */
    const val ORIENT = 0x77
    /** Retired in 0x0111. Named so a log can say what was dropped. Do not send. */
    const val DETECT2 = 0x78
    /** R2C to pod A: SIGNAL_ACK (0x79). Was DETECT_ACK; the layout changed in 0x0111. */
    const val SIGNAL_ACK = 0x79
    /** The old name of [SIGNAL_ACK], kept so a log of a pre-0x0111 frame can still say DETECT_ACK. */
    const val DETECT_ACK = SIGNAL_ACK
    /** R2C to pod A: Device Information query switch (build 0x0111). The ack is the same type. */
    const val GATTQ_CFG = 0x7A
    /** Retired, never released. Named so a log can say what was dropped. */
    const val GATTQ_GET = 0x7B
    /** Retired, never released. Named so a log can say what was dropped. */
    const val GATTQ_RES = 0x7C
    /** Pod A to R2C: every unmuted source's RSSI and one attitude (build 0x0111). */
    const val SRC_REPORT = 0x7D
    /** Pod A to R2C: which address and identity a source id stands for (build 0x0111). */
    const val NEW_SIGNAL = 0x7E
    /** Pod A to R2C: answer to STEER_MUTE ops 0-2 (build 0x0111). */
    const val MUTE_ACK = 0x7F
    const val HEALTH = 0x80
    /** R2C to Pod A: RAM session-ignore batch (build 0x0120). */
    const val SESSION_IGNORE = 0x81
    /** Pod A to R2C: SESSION_IGNORE answer (build 0x0120). */
    const val SESSION_IGNORE_ACK = 0x82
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
        DETECT2 to "DETECT2", SIGNAL_ACK to "SIGNAL_ACK", GATTQ_CFG to "GATTQ_CFG",
        GATTQ_GET to "GATTQ_GET", GATTQ_RES to "GATTQ_RES",
        SRC_REPORT to "SRC_REPORT", NEW_SIGNAL to "NEW_SIGNAL", MUTE_ACK to "MUTE_ACK",
        HEALTH to "HEALTH",
        SESSION_IGNORE to "SESSION_IGNORE", SESSION_IGNORE_ACK to "SESSION_IGNORE_ACK",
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

    /** Build 0x011D: the Drone Pod's IMU has no compass (a BMI160). HEALTH byte 61 and IMU_CAL_ACK byte 3. */
    const val IMUCAL_F_NO_COMPASS = 0x80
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
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol && org.ncssar.rid2caltopo.core.R2cNative.available) {
            val slice = if (from == 0 && to == data.size) data else data.copyOfRange(from, to)
            org.ncssar.rid2caltopo.core.R2cNative.btrxCrc16(slice)?.let { return it }
        }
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
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol && org.ncssar.rid2caltopo.core.R2cNative.available) {
            org.ncssar.rid2caltopo.core.R2cNative.btrxEncodeFrame(type, seq, podId, flags, payload)?.let { return it }
        }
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
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol && org.ncssar.rid2caltopo.core.R2cNative.available) {
            val decoded = org.ncssar.rid2caltopo.core.R2cNative.btrxDecodeFrame(buf)
            if (decoded != null) {
                if (!decoded.ok) {
                    val reason = Rejection.entries.firstOrNull { it.name == decoded.rejection } ?: Rejection.CRC_MISMATCH
                    val message = decoded.message.ifBlank { decoded.rejection }
                    throw FrameException(reason, message, decoded.version.toInt().takeIf { reason == Rejection.UNSUPPORTED_VERSION })
                }
                return Frame(
                    decoded.version.toInt(),
                    decoded.msgType.toInt(),
                    decoded.seq.toInt(),
                    decoded.podId.toLong(),
                    decoded.flags.toInt(),
                    decoded.payload,
                )
            }
        }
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

    data class TimeSync(
        val pingSeq: Int, val t1: Long, val t2: Long, val t3: Long,
        /** TIME_PONG flags bit 0. False from a ping, pod B, and builds before 0x0114. */
        val ppsOk: Boolean = false,
        /** Aircraft-second phase of t3, 0.1 ms units. 0 when [ppsOk] is clear. */
        val ppsX10: Int = 0,
    )

    fun parseTime(p: ByteArray): TimeSync {
        need(p, 16, "TIME")
        return TimeSync(u8(p, 0), u32(p, 2), u32(p, 6), u32(p, 10), (u8(p, 1) and 1) != 0, u16(p, 14))
    }

    data class CtrlAck(val ackedType: Int, val ackedSeq: Int, val ok: Int, val sessionId: Long, val actualMs: Long)

    fun parseCtrlAck(p: ByteArray): CtrlAck {
        need(p, 11, "CTRL_ACK")
        return CtrlAck(u8(p, 0), u8(p, 1), u8(p, 2), u32(p, 3), u32(p, 7))
    }

    /** START/STOP payload (0x40 / 0x41): session_id u32, time_ms u32, profile u8. */
    const val STOP_LEN = 9

    fun stopPayload(sessionId: Long, timeMs: Long, profile: Int): ByteArray {
        val out = ByteArray(STOP_LEN)
        putU32(out, 0, sessionId)
        putU32(out, 4, timeMs)
        out[8] = (profile and 0xFF).toByte()
        return out
    }

    /** START (0x40) to a pod. Header pod_id is the paired pod's for starboard, 0 for the Desk Pod. */
    fun startFrame(seq: Int, podId: Long, sessionId: Long, timeMs: Long, profile: Int): ByteArray =
        encodeFrame(START, seq = seq, podId = podId, payload = stopPayload(sessionId, timeMs, profile))

    /** STOP (0x41) to a pod. Header pod_id is the paired pod's for starboard, 0 for the Desk Pod. */
    fun stopFrame(seq: Int, podId: Long, sessionId: Long, timeMs: Long, profile: Int): ByteArray =
        encodeFrame(STOP, seq = seq, podId = podId, payload = stopPayload(sessionId, timeMs, profile))

    // DFU_REQ / DFU_ACK (build 0x0119). Target 1 port, 2 starboard, 3 Desk Pod. Op 1 arm, 2 go.
    const val DFU_REQ_LEN = 6
    const val DFU_ACK_LEN = 13
    const val DFU_T_PORT = 1
    const val DFU_T_STARBOARD = 2
    const val DFU_T_DESK = 3
    const val DFU_OP_ARM = 1
    const val DFU_OP_GO = 2
    const val DFU_S_ARMED = 0
    const val DFU_S_RESTARTING = 1
    const val DFU_S_BAD_REQUEST = 2
    const val DFU_S_BAD_TOKEN = 3
    const val DFU_S_BUSY = 4
    const val DFU_S_PORT_NOT_HEARD = 5

    fun dfuStatusName(status: Int): String = when (status) {
        DFU_S_ARMED -> "ARMED"
        DFU_S_RESTARTING -> "RESTARTING"
        DFU_S_BAD_REQUEST -> "BAD_REQUEST"
        DFU_S_BAD_TOKEN -> "BAD_TOKEN"
        DFU_S_BUSY -> "BUSY"
        DFU_S_PORT_NOT_HEARD -> "PORT_NOT_HEARD"
        else -> status.toString()
    }

    /** DFU_REQ payload, 6 bytes: target u8, op u8, token u32 LE. */
    fun dfuReqPayload(target: Int, op: Int, token: Long): ByteArray {
        val out = ByteArray(DFU_REQ_LEN)
        out[0] = (target and 0xFF).toByte()
        out[1] = (op and 0xFF).toByte()
        putU32(out, 2, token)
        return out
    }

    fun dfuReqFrame(seq: Int, podId: Long, target: Int, op: Int, token: Long): ByteArray =
        encodeFrame(DFU_REQ, seq = seq, podId = podId, payload = dfuReqPayload(target, op, token))

    /**
     * Bootloader address from DFU_ACK: 6 bytes, least significant first, shown most significant
     * first as `AA:BB:CC:DD:EE:FF`.
     */
    fun dfuAddressText(lsbFirst: ByteArray): String {
        require(lsbFirst.size == 6) { "dfu address is 6 bytes" }
        return (5 downTo 0).joinToString(":") { "%02X".format(lsbFirst[it].toInt() and 0xFF) }
    }

    /** DFU_ACK, exactly 13 bytes. A shorter payload is rejected. */
    data class DfuAck(val status: Int, val target: Int, val op: Int, val token: Long, val address: String)

    fun parseDfuAck(p: ByteArray): DfuAck {
        need(p, DFU_ACK_LEN, "DFU_ACK")
        return DfuAck(u8(p, 0), u8(p, 1), u8(p, 2), u32(p, 3), dfuAddressText(p.copyOfRange(7, 13)))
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
         * Offsets 60-62: chip calibration, IMU_CAL_ACK flags, heading quality.
         * A 63-byte HEALTH (0x010F BNO055) always parses them, including zeros.
         * A HEALTH of 69 bytes or more whose bytes 60-62 are all 0 is an LSM6DSOX with no BNO055 cal, so this is null.
         * Null on a 60-byte HEALTH: unknown, never 0.
         */
        val imuCal: HealthImuCal? = null,
        /** Bytes 63-64 (build 0x0111). Parsed on 69 bytes or more. A shorter payload is not a cable form. */
        val gattqState: Int? = null,
        val gattqAttempts: Int? = null,
        /**
         * Bytes 65-68 (build 0x0111), parsed on 69 bytes or more. Byte 69 ([uartState]) is optional.
         * [portScanLostPerS] null means the pod sent 0xFFFF (no PORT_STAT for 3 s).
         */
        val portScanLostPerS: Int? = null,
        val portUartLostPerS: Int? = null,
        val uartState: Int? = null,
        /**
         * Bytes 70-71, u16 LE (build 0x0119): the port board's build from PORT_STAT.
         * Null when the payload is shorter than 72 bytes. 0 = port not heard for 3 s, or port
         * is older than 0x0119. Starboard's own build stays in [buildHash].
         */
        val portBuild: Int? = null,
        /**
         * Bytes 72-77 (build 0x0120): session-ignore generation, count, and table CRC.
         * Null when the payload is shorter than 78 bytes.
         */
        val session: HealthSession? = null,
    )

    data class HealthSession(val gen: Int, val count: Int, val crc: Int)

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
    /**
     * 69-byte HEALTH (build 0x0111): bytes 63-64 are gattq and 65-68 are the cable counters.
     * Byte 69 ([uartState]) is optional ([HEALTH_UART_LEN]). A shorter payload is not a cable
     * form and is not an error. 0x0111 never sends 65 bytes.
     */
    const val HEALTH_CABLE_LEN = 69
    const val HEALTH_UART_LEN = 70
    /** 72-byte HEALTH (build 0x0119): bytes 70-71 are the port board's build. 0 = unknown. */
    const val HEALTH_PORT_BUILD_LEN = 72
    /** 78-byte HEALTH (build 0x0120): bytes 72-77 are sess_gen, sess_count, sess_crc. */
    const val HEALTH_SESS_LEN = 78
    const val GATTQ_ON = 0x01
    const val GATTQ_RUNNING = 0x02
    const val UART_POD_A_FAST = 0x01
    const val UART_FALLBACK_MASK = 0x0E
    const val UART_POD_B_FAST = 0x10
    const val UART_PORT_STAT_FRESH = 0x20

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
            imuCal = if (p.size >= HEALTH_CAL_LEN &&
                !(p.size >= HEALTH_CABLE_LEN && u8(p, 60) == 0 && u8(p, 61) == 0 && u8(p, 62) == 0)
            ) HealthImuCal(u8(p, 60), u8(p, 61), u8(p, 62)) else null,
            gattqState = if (p.size >= HEALTH_CABLE_LEN) u8(p, 63) else null,
            gattqAttempts = if (p.size >= HEALTH_CABLE_LEN) u8(p, 64) else null,
            portScanLostPerS = if (p.size >= HEALTH_CABLE_LEN) u16(p, 65).let { if (it == 0xFFFF) null else it } else null,
            portUartLostPerS = if (p.size >= HEALTH_CABLE_LEN) u16(p, 67) else null,
            uartState = if (p.size >= HEALTH_UART_LEN) u8(p, 69) else null,
            portBuild = if (p.size >= HEALTH_PORT_BUILD_LEN) u16(p, 70) else null,
            session = if (p.size >= HEALTH_SESS_LEN) HealthSession(u16(p, 72), u16(p, 74), u16(p, 76)) else null,
        )
    }

    /** True when a 69-byte or longer HEALTH carried port_scan_lost 0xFFFF (the field is null, the cable bytes are present). */
    fun healthPortScanStale(p: ByteArray): Boolean = p.size >= HEALTH_CABLE_LEN && u16(p, 65) == 0xFFFF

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

    // ---- build 0x0111 (RC-37). Layouts: PROTOCOL.md "Source reporting". ----
    // RC-37 types live on BtrxRc37Wire (SrcReport, NewSignal, MuteAck, SignalPair, GattqCfg).
    const val RSSI_NOT_HEARD = BtrxRc37Wire.RSSI_NONE
    const val SIGNAL_ACK_MAX = BtrxRc37Wire.SIG_MAX
    const val SACK_HAVE = BtrxRc37Wire.OP_HAVE
    const val SACK_NEED = BtrxRc37Wire.OP_NEED
    const val SRC_F_ATT_OK = BtrxRc37Wire.F_ATT_OK
    const val SRC_F_IMU_CAL = BtrxRc37Wire.F_IMU_CAL
    const val SRC_F_PORT_SILENT = BtrxRc37Wire.F_PORT_SILENT
    const val SRC_F_STBD_GAP = BtrxRc37Wire.F_STBD_GAP
    const val GATTQ_F_INCLUDE_RPA = BtrxRc37Wire.GATTQ_INCLUDE_RPA
    fun parseSrcReport(p: ByteArray) = BtrxRc37Wire.parseSrcReport(p)
    fun parseNewSignal(p: ByteArray) = BtrxRc37Wire.parseNewSignal(p)
    fun parseMuteAck(p: ByteArray) = BtrxRc37Wire.parseMuteAck(p)
    fun encodeSignalAck(op: Int, pairs: List<BtrxRc37Wire.SignalPair>) = BtrxRc37Wire.encodeSignalAck(op, pairs)
    fun signalAckFrame(seq: Int, podId: Long, op: Int, pairs: List<BtrxRc37Wire.SignalPair>) = BtrxRc37Wire.signalAckFrame(seq, podId, op, pairs)
    fun encodeGattqCfg(on: Boolean, minRssi: Int, perMin: Int, flags: Int, protectId: Int) =
        BtrxRc37Wire.encodeGattqCfg(on, minRssi, perMin, flags, protectId)
    fun gattqCfgFrame(seq: Int, podId: Long, on: Boolean, minRssi: Int, perMin: Int, flags: Int, protectId: Int) =
        BtrxRc37Wire.gattqCfgFrame(seq, podId, on, minRssi, perMin, flags, protectId)
    fun parseGattqCfgAck(p: ByteArray) = BtrxRc37Wire.parseGattqCfgAck(p)
    fun podSrcId(macLsbFirst: ByteArray, addrType: Int) = BtrxRc37Wire.podSrcId(macLsbFirst, addrType)
    fun maxSignalAckPairs(channel: Int = 1) = BtrxRc37Wire.maxSignalAckPairs(channel)
    fun srcFlagNames(flags: Int) = BtrxRc37Wire.flagNames(flags)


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
        if (flags and IMUCAL_F_NO_COMPASS != 0) add("no-compass")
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

    fun encodeSessionIgnore(op: Int, batchSeq: Int, ttlMin: Int, ids: List<Int>): ByteArray =
        BtrxRc37Wire.encodeSessionIgnore(op, batchSeq, ttlMin, ids)

    fun sessionIgnoreFrame(seq: Int, podId: Long, op: Int, batchSeq: Int, ttlMin: Int, ids: List<Int>): ByteArray =
        encodeFrame(SESSION_IGNORE, seq = seq, podId = podId, payload = encodeSessionIgnore(op, batchSeq, ttlMin, ids))

    fun parseSessionIgnoreAck(p: ByteArray) = BtrxRc37Wire.parseSessionIgnoreAck(p)

    fun sessionTableCrc(entries: List<Pair<Int, ByteArray>>) = BtrxRc37Wire.sessionTableCrc(entries)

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
