package org.ncssar.rid2caltopo.btrx

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.CharsetDecoder
import java.nio.charset.StandardCharsets

/**
 * Build 0x0111 wire types. Parsers throw [BtrxProtocol.PayloadException] and the caller
 * drops the whole frame. Little-endian. Lives beside [BtrxProtocol]; the functions are
 * members via the extensions below so call sites stay `BtrxProtocol.parseSrcReport`.
 */
object BtrxRc37Wire {
    const val SRC_HDR = 14
    const val SRC_REC = 6
    const val SRC_MAX = 33
    const val AGE_NONE = 255
    const val YAW_NONE = 0xFFFF
    const val RSSI_NONE = -128
    const val NS_HEAD = 12
    const val NS_MIN = 12
    const val NS_MAX = 214
    const val ELEN_SHORT = 11
    const val SIG_MAX = 54
    const val MUTE_ACK_LEN = 7
    const val GATTQ_LEN = 6
    const val GATTQ_ACK_LEN = 5
    const val GATTQ_ACK_WITH_ID = 7
    const val PROTECT_NONE = 0xFFFF

    const val F_ATT_OK = 0x01
    const val F_IMU_CAL = 0x02
    const val F_YAW_OK = 0x04
    const val F_YAW_SETTLED = 0x08
    const val F_PORT_SILENT = 0x10
    const val F_STBD_GAP = 0x20

    const val META_ADDR = 0x03
    const val META_PDU = 0x0C
    const val META_CODED = 0x10
    const val META_FULL = 0x20

    const val TAG_ADV = 0x01
    const val TAG_RSP = 0x02
    const val TAG_DEV = 0x10
    const val OP_HAVE = 0
    const val OP_NEED = 1
    const val GATTQ_ALLOW_TARGET = 0x01
    const val GATTQ_INCLUDE_RPA = 0x02

    class SrcRecord(
        val srcId: Int, val rssiPort: Int?, val rssiStbd: Int?, val age: Int,
        val nPort: Int = if (rssiPort != null) 1 else 0,
        val nStbd: Int = if (rssiStbd != null) 1 else 0,
    ) {
        fun readingMs(tMs: Long): Long = tMs - age.toLong() * 20L
        val ageMs: Int get() = age * 20
    }

    class SrcReport(
        val rseq: Int, val tMs: Long, val flags: Int, val rollX2: Int, val pitchX2: Int,
        val yawX10: Int?, val attAge: Int, val muteCount: Int, val unsent: Int, val lost: Int,
        val records: List<SrcRecord>,
    ) {
        val attOk: Boolean get() = flags and F_ATT_OK != 0
        val imuCal: Boolean get() = flags and F_IMU_CAL != 0
        val yawOk: Boolean get() = flags and F_YAW_OK != 0
        val yawSettled: Boolean get() = flags and F_YAW_SETTLED != 0
        val portSilent: Boolean get() = flags and F_PORT_SILENT != 0
        val stbdGap: Boolean get() = flags and F_STBD_GAP != 0
        val yawEpoch: Int get() = (flags ushr 6) and 0x03
        val attitudeMs: Long get() = tMs - attAge.toLong() * 20L
        val n: Int get() = records.size
    }

    class DevInfoStatus(val status: Int, val rflags: Int, val denied: Int, val attempts: Int)

    class NewSignalEntry(
        val srcId: Int, val addrType: Int, val pdu: Int, val coded: Boolean, val full: Boolean,
        val mac: ByteArray, val infoHash: Int,
        val adv: ByteArray?, val rsp: ByteArray?,
        val devInfoStatus: DevInfoStatus?,
        val manufacturer: String?, val model: String?, val serial: String?,
        val firmware: String?, val hardware: String?,
        val hasDevInfoTags: Boolean,
    )

    class NewSignal(val entries: List<NewSignalEntry>, val badTags: Int)

    class MuteAck(val op: Int, val srcId: Int, val result: Int, val evicted: Int, val muteCount: Int)

    class SignalPair(val srcId: Int, val infoHash: Int)

    class GattqCfg(
        val on: Int, val minRssi: Int, val perMin: Int, val flags: Int, val ok: Int?,
        val protectId: Int? = null,
    )

    /** Low nibble port, high nibble starboard. Each is already capped at 15. */
    fun counts(nPort: Int, nStbd: Int): Int = (nPort and 0x0F) or ((nStbd and 0x0F) shl 4)

    /**
     * Debug line for a count of 0 beside a real RSSI. The app installs [inconsistentLog];
     * each src id and side is logged once until [resetInconsistentLog] (a new link).
     */
    var inconsistentLog: ((String) -> Unit)? = null

    private val inconsistentSeen = HashSet<Long>()

    fun resetInconsistentLog() {
        synchronized(inconsistentSeen) { inconsistentSeen.clear() }
    }

    private fun noteInconsistent(srcId: Int, side: String, rssi: Int) {
        val bit = if (side == "stbd") 1L else 0L
        val key = (srcId.toLong() and 0xFFFFL) shl 1 or bit
        val fresh = synchronized(inconsistentSeen) { inconsistentSeen.add(key) }
        if (!fresh) return
        inconsistentLog?.invoke("SRC_REPORT id=0x%04x %s count 0 with rssi=%d: treated as no reading".format(srcId, side, rssi))
    }

    /** A count of 0 with a real RSSI is not a reading. RSSI −128 stays none; its count is kept. */
    private fun sanitizeSide(srcId: Int, rssi: Int, count: Int, side: String): Pair<Int?, Int> {
        if (count == 0 && rssi != RSSI_NONE) {
            noteInconsistent(srcId, side, rssi)
            return null to 0
        }
        if (rssi == RSSI_NONE) return null to count
        return rssi to count
    }

    fun protectLog(id: Int?): String = when (id) {
        null -> "protect=none"
        PROTECT_NONE -> "protect=0xFFFF"
        else -> "protect=0x%04x".format(id)
    }

    fun parseSrcReport(p: ByteArray): SrcReport {
        if (p.size < SRC_HDR || (p.size - SRC_HDR) % SRC_REC != 0) throw BtrxProtocol.PayloadException("SRC_REPORT length")
        val n = (p.size - SRC_HDR) / SRC_REC
        if (n > SRC_MAX) throw BtrxProtocol.PayloadException("SRC_REPORT n=$n")
        val yaw = BtrxProtocol.u16(p, 8)
        val recs = (0 until n).map { i ->
            val o = SRC_HDR + i * SRC_REC
            val srcId = BtrxProtocol.u16(p, o)
            val counts = BtrxProtocol.u8(p, o + 5)
            val port = sanitizeSide(srcId, BtrxProtocol.i8(p, o + 2), counts and 0x0F, "port")
            val stbd = sanitizeSide(srcId, BtrxProtocol.i8(p, o + 3), counts ushr 4, "stbd")
            SrcRecord(srcId, port.first, stbd.first, BtrxProtocol.u8(p, o + 4), port.second, stbd.second)
        }
        return SrcReport(
            BtrxProtocol.u8(p, 0), BtrxProtocol.u32(p, 1), BtrxProtocol.u8(p, 5),
            BtrxProtocol.i8(p, 6), BtrxProtocol.i8(p, 7), if (yaw == YAW_NONE) null else yaw,
            BtrxProtocol.u8(p, 10), BtrxProtocol.u8(p, 11), BtrxProtocol.u8(p, 12), BtrxProtocol.u8(p, 13), recs,
        )
    }

    private val utf8: CharsetDecoder get() = StandardCharsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)

    fun utf8Strict(b: ByteArray): String = utf8.decode(ByteBuffer.wrap(b)).toString()

    fun parseNewSignal(p: ByteArray): NewSignal {
        if (p.size < NS_MIN || p.size > NS_MAX) throw BtrxProtocol.PayloadException("NEW_SIGNAL length ${p.size}")
        val out = ArrayList<NewSignalEntry>()
        var bad = 0
        var o = 0
        while (o < p.size) {
            if (o + NS_HEAD > p.size) throw BtrxProtocol.PayloadException("NEW_SIGNAL entry past payload")
            val elen = BtrxProtocol.u8(p, o)
            if (elen < ELEN_SHORT) throw BtrxProtocol.PayloadException("NEW_SIGNAL elen $elen")
            val entryEnd = o + 1 + elen
            if (entryEnd > p.size) throw BtrxProtocol.PayloadException("NEW_SIGNAL entry past payload")
            val meta = BtrxProtocol.u8(p, o + 3)
            val full = meta and META_FULL != 0
            if (!full && elen != ELEN_SHORT) throw BtrxProtocol.PayloadException("NEW_SIGNAL short length")
            val mac = p.copyOfRange(o + 4, o + 10)
            var adv: ByteArray? = null
            var rsp: ByteArray? = null
            var dev: DevInfoStatus? = null
            var manufacturer: String? = null
            var model: String? = null
            var serial: String? = null
            var firmware: String? = null
            var hardware: String? = null
            var hasDev = false
            if (full) {
                var t = o + NS_HEAD
                val limit = entryEnd
                while (t < limit) {
                    if (t + 2 > limit) throw BtrxProtocol.PayloadException("NEW_SIGNAL TLV past elen")
                    val tag = BtrxProtocol.u8(p, t)
                    val ln = BtrxProtocol.u8(p, t + 1)
                    if (t + 2 + ln > limit) throw BtrxProtocol.PayloadException("NEW_SIGNAL TLV past elen")
                    val body = p.copyOfRange(t + 2, t + 2 + ln)
                    val knownBad = when (tag) {
                        TAG_ADV, TAG_RSP -> ln > 31
                        TAG_DEV -> ln != 4
                        in 0x11..0x15 -> ln == 0 || ln > 22
                        else -> false
                    }
                    if (knownBad) bad++
                    else when (tag) {
                        TAG_ADV -> adv = body
                        TAG_RSP -> rsp = body
                        TAG_DEV -> {
                            val st = body[0].toInt() and 0xFF
                            // 0..5 periodic query; 6..8 build 0x011E targeted one-shot result.
                            if (st > 8) bad++
                            else {
                                hasDev = true
                                dev = DevInfoStatus(st, body[1].toInt() and 0xFF, body[2].toInt() and 0xFF, body[3].toInt() and 0xFF)
                            }
                        }
                        0x11 -> { hasDev = true; manufacturer = utf8Strict(body) }
                        0x12 -> { hasDev = true; model = utf8Strict(body) }
                        0x13 -> { hasDev = true; serial = utf8Strict(body) }
                        0x14 -> { hasDev = true; firmware = utf8Strict(body) }
                        0x15 -> { hasDev = true; hardware = utf8Strict(body) }
                    }
                    t += 2 + ln
                }
            }
            out += NewSignalEntry(
                BtrxProtocol.u16(p, o + 1), meta and META_ADDR, (meta and META_PDU) ushr 2,
                meta and META_CODED != 0, full, mac, BtrxProtocol.u16(p, o + 10),
                adv, rsp, dev, manufacturer, model, serial, firmware, hardware, hasDev,
            )
            o = entryEnd
        }
        if (out.isEmpty()) throw BtrxProtocol.PayloadException("NEW_SIGNAL empty")
        return NewSignal(out, bad)
    }

    /** First 7 bytes: op u8, id u16, result u8, evicted u16, mute_count u8. Shorter is malformed; a longer tail is ignored. */
    fun parseMuteAck(p: ByteArray): MuteAck {
        if (p.size < MUTE_ACK_LEN) throw BtrxProtocol.PayloadException("MUTE_ACK length ${p.size}")
        return MuteAck(BtrxProtocol.u8(p, 0), BtrxProtocol.u16(p, 1), BtrxProtocol.u8(p, 3), BtrxProtocol.u16(p, 4), BtrxProtocol.u8(p, 6))
    }

    fun encodeSignalAck(op: Int, pairs: List<SignalPair>): ByteArray {
        if (pairs.isEmpty() || pairs.size > SIG_MAX) throw IllegalArgumentException("SIGNAL_ACK pairs ${pairs.size}")
        val out = ByteArray(1 + 4 * pairs.size)
        out[0] = op.toByte()
        for (i in pairs.indices) {
            val q = 1 + 4 * i
            val e = pairs[i]
            out[q] = (e.srcId and 0xFF).toByte()
            out[q + 1] = ((e.srcId ushr 8) and 0xFF).toByte()
            out[q + 2] = (e.infoHash and 0xFF).toByte()
            out[q + 3] = ((e.infoHash ushr 8) and 0xFF).toByte()
        }
        return out
    }

    fun signalAckFrame(seq: Int, podId: Long, op: Int, pairs: List<SignalPair>): ByteArray =
        BtrxProtocol.encodeFrame(BtrxProtocol.SIGNAL_ACK, seq = seq, podId = podId, payload = encodeSignalAck(op, pairs))

    /** Always 6 bytes. A 4-byte cfg would clear protect_id; this app never sends one. 0xFFFF = none. */
    fun encodeGattqCfg(on: Boolean, minRssi: Int, perMin: Int, flags: Int, protectId: Int): ByteArray =
        byteArrayOf(
            if (on) 1 else 0, minRssi.toByte(), perMin.toByte(), (flags and 0xFF).toByte(),
            (protectId and 0xFF).toByte(), ((protectId ushr 8) and 0xFF).toByte(),
        )

    fun gattqCfgFrame(seq: Int, podId: Long, on: Boolean, minRssi: Int, perMin: Int, flags: Int, protectId: Int): ByteArray =
        BtrxProtocol.encodeFrame(BtrxProtocol.GATTQ_CFG, seq = seq, podId = podId, payload = encodeGattqCfg(on, minRssi, perMin, flags, protectId))

    /** GATTQ_CFG byte 0 = 2: build 0x011E targeted one-shot query of [srcId]. Bytes 4..5 are src_id, not protect_id. */
    const val GATTQ_ON_TARGETED = 2

    fun encodeGattqTargeted(srcId: Int, minRssi: Int = 0, flags: Int = 0): ByteArray =
        byteArrayOf(
            GATTQ_ON_TARGETED.toByte(), minRssi.toByte(), 0, (flags and 0xFF).toByte(),
            (srcId and 0xFF).toByte(), ((srcId ushr 8) and 0xFF).toByte(),
        )

    fun gattqTargetedFrame(seq: Int, podId: Long, srcId: Int, minRssi: Int = 0, flags: Int = 0): ByteArray =
        BtrxProtocol.encodeFrame(BtrxProtocol.GATTQ_CFG, seq = seq, podId = podId, payload = encodeGattqTargeted(srcId, minRssi, flags))

    /**
     * 5 bytes: legacy ack, [GattqCfg.protectId] null. 7 or more: protect_id at offset 5, tail ignored.
     * 6 bytes, or shorter than 5, is malformed.
     */
    fun parseGattqCfgAck(p: ByteArray): GattqCfg {
        if (p.size != GATTQ_ACK_LEN && p.size < GATTQ_ACK_WITH_ID) throw BtrxProtocol.PayloadException("GATTQ_CFG ack length ${p.size}")
        val protect = if (p.size >= GATTQ_ACK_WITH_ID) BtrxProtocol.u16(p, 5) else null
        return GattqCfg(
            BtrxProtocol.u8(p, 0), BtrxProtocol.i8(p, 1), BtrxProtocol.u8(p, 2), BtrxProtocol.u8(p, 3),
            BtrxProtocol.u8(p, 4), protect,
        )
    }

    /** FNV-1a of addr type and the 6 address bytes, folded, never 0. The pod's hash id. */
    fun podSrcId(macLsbFirst: ByteArray, addrType: Int): Int = BtrxDetect2Fields.podSrcId(macLsbFirst, addrType)

    fun devInfoStatusName(status: Int): String = when (status) {
        0 -> "ok"
        1 -> "partial"
        2 -> "none"
        3 -> "connect-failed"
        4 -> "needs-pairing"
        5 -> "link-lost"
        6 -> "not-connectable"
        7 -> "denylist"
        8 -> "unknown-src"
        else -> status.toString()
    }

    fun flagNames(flags: Int): String {
        val names = ArrayList<String>(6)
        if (flags and F_ATT_OK != 0) names += "ok"
        if (flags and F_IMU_CAL != 0) names += "cal"
        if (flags and F_YAW_OK != 0) names += "yaw"
        if (flags and F_YAW_SETTLED != 0) names += "settled"
        if (flags and F_PORT_SILENT != 0) names += "port_silent"
        if (flags and F_STBD_GAP != 0) names += "stbd_gap"
        return if (names.isEmpty()) "none" else names.joinToString(",")
    }

    /**
     * Live SIGNAL_ACK split. The documented cap is 51 pairs: that frame, wrapped as a sparse
     * ToRadio, fits [BtrxClient.MAX_TO_RADIO_BLE] with channel omitted (0) and on the pod key
     * channel (1). 52 pairs may exceed the send cap. The encoder still accepts [SIG_MAX].
     */
    fun maxSignalAckPairs(channel: Int = 1): Int {
        val cap = 51
        var best = 0
        for (n in 1..cap) {
            val frame = signalAckFrame(1, 1L, OP_NEED, List(n) { SignalPair(it + 1, 0) })
            if (frame.size > BtrxClient.MAX_SEND_FRAME) break
            val radio = MeshtasticSerial.toRadioPacket(1L, 1L, BtrxProtocol.PRIVATE_APP_PORT, frame, channel, hopLimit = 0)
            if (radio.size > BtrxClient.MAX_TO_RADIO_BLE) break
            if (runCatching { MeshtasticSerial.frame(radio) }.isFailure) break
            best = n
        }
        return best
    }

    const val SESS_VERSION = 1
    const val SESS_OP_CLEAR = 0
    const val SESS_OP_ADD = 1
    const val SESS_OP_REMOVE = 2
    const val SESS_OP_REPLACE = 3
    const val SESS_MAX_IDS = 100
    const val SESS_ACK_LEN = 12
    const val SESS_TTL_MIN = 15
    const val SESS_TABLE_MAX = 512

    class SessionIgnoreAck(
        val version: Int, val op: Int, val batchSeq: Int, val ok: Int,
        val applied: Int, val skipped: Int, val total: Int, val crc16: Int, val sessGen: Int,
    )

    fun encodeSessionIgnore(op: Int, batchSeq: Int, ttlMin: Int, ids: List<Int>): ByteArray {
        if (ids.size > SESS_MAX_IDS) throw BtrxProtocol.PayloadException("SESSION_IGNORE count ${ids.size} > $SESS_MAX_IDS")
        if (op == SESS_OP_CLEAR && ids.isNotEmpty()) throw BtrxProtocol.PayloadException("SESSION_IGNORE CLEAR requires count 0")
        val p = ByteArray(5 + 2 * ids.size)
        p[0] = SESS_VERSION.toByte()
        p[1] = op.toByte()
        p[2] = batchSeq.toByte()
        p[3] = ttlMin.toByte()
        p[4] = ids.size.toByte()
        for (i in ids.indices) {
            val id = ids[i] and 0xFFFF
            p[5 + 2 * i] = id.toByte()
            p[6 + 2 * i] = (id ushr 8).toByte()
        }
        return p
    }

    fun parseSessionIgnoreAck(p: ByteArray): SessionIgnoreAck {
        if (p.size < SESS_ACK_LEN) throw BtrxProtocol.PayloadException("SESSION_IGNORE_ACK too short (${p.size} < $SESS_ACK_LEN)")
        fun u8(i: Int) = p[i].toInt() and 0xFF
        fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
        return SessionIgnoreAck(u8(0), u8(1), u8(2), u8(3), u8(4), u8(5), u16(6), u16(8), u16(10))
    }

    /** CRC-16/CCITT-FALSE over used entries as addr_type, mac[0..5], sorted unsigned. Empty = 0xFFFF. */
    fun sessionTableCrc(entries: List<Pair<Int, ByteArray>>): Int {
        if (entries.isEmpty()) return 0xFFFF
        val rows = entries.map { (type, mac) ->
            ByteArray(7).also { row ->
                row[0] = type.toByte()
                for (i in 0 until 6) row[1 + i] = mac.getOrElse(i) { 0 }
            }
        }.sortedWith { a, b ->
            for (i in 0 until 7) {
                val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
                if (d != 0) return@sortedWith d
            }
            0
        }
        val buf = ByteArray(rows.size * 7)
        for (i in rows.indices) System.arraycopy(rows[i], 0, buf, i * 7, 7)
        return BtrxProtocol.crc16(buf)
    }

    fun maxSessionIgnoreIds(channel: Int = 1): Int {
        var best = 0
        for (n in 0..SESS_MAX_IDS) {
            val frame = BtrxProtocol.sessionIgnoreFrame(1, 1L, SESS_OP_ADD, 1, SESS_TTL_MIN, List(n) { it + 1 })
            if (frame.size > BtrxClient.MAX_SEND_FRAME) break
            val radio = MeshtasticSerial.toRadioPacket(1L, 1L, BtrxProtocol.PRIVATE_APP_PORT, frame, channel, hopLimit = 0)
            if (radio.size > BtrxClient.MAX_TO_RADIO_BLE) break
            best = n
        }
        return best
    }
}
