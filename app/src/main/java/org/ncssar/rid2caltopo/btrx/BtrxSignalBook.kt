package org.ncssar.rid2caltopo.btrx

import java.util.Locale

/**
 * src_id → address for one paired pod. NEW_SIGNAL replaces the mapping. A different address
 * on the same id clears per-id state. Device Information stays with the address. A fingerprint
 * of manufacturer, model and serial carries Ignore / mute / own onto a new id.
 */
class BtrxSignalBook {
    data class Addr(val mac: ByteArray, val type: Int) {
        fun same(other: Addr): Boolean = type == other.type && mac.contentEquals(other.mac)
        override fun equals(other: Any?): Boolean = other is Addr && same(other)
        override fun hashCode(): Int = type * 31 + mac.contentHashCode()
    }

    class DevInfo(
        var status: BtrxRc37Wire.DevInfoStatus? = null,
        var manufacturer: String? = null,
        var model: String? = null,
        var serial: String? = null,
        var firmware: String? = null,
        var hardware: String? = null,
    )

    class Decision(val muted: Boolean, val ignored: Boolean, val own: Boolean) {
        /**
         * Pod ops to repeat for a new src id. User mute is STEER_MUTE op 1. Own aircraft is
         * op 3. Ignore is not a pod op; it stays on the decision the book copies.
         */
        fun wireOps(): List<Int> = buildList {
            if (muted) add(BtrxProtocol.MUTE_ADD)
            if (own) add(BtrxProtocol.MUTE_IGNORE)
        }
    }

    class Link(val newId: Int, val oldId: Int, val decision: Decision)

    class Result(
        val have: List<BtrxRc37Wire.SignalPair>,
        val remapped: List<Int>,
        val links: List<Link>,
        val log: String,
        /** Fingerprint matches even when the old id has no Decision. newId to oldId. */
        val fingerprintLinks: List<Pair<Int, Int>> = emptyList(),
    )

    private class MapRow(val addr: Addr, val pdu: Int, val coded: Boolean, var infoHash: Int, var full: Boolean)

    private val byId = HashMap<Int, MapRow>()
    private val devByAddr = HashMap<Addr, DevInfo>()
    private val decisionById = HashMap<Int, Decision>()
    private val fingerprintOf = HashMap<Int, Int>()
    private val idByFingerprint = HashMap<Int, Int>()
    private val unmappedSince = HashMap<Int, Long>()
    private val askedAt = HashMap<Int, Long>()

    fun clear() {
        byId.clear(); devByAddr.clear(); decisionById.clear(); fingerprintOf.clear()
        idByFingerprint.clear(); unmappedSince.clear(); askedAt.clear()
    }

    class Watched(
        val srcId: Int,
        val manufacturer: String?,
        val model: String?,
        val serial: String?,
        val muted: Boolean,
    )

    /** Src ids NEW_SIGNAL has mapped, with device-info text and the carried mute bit. */
    fun watched(): List<Watched> {
        val ids = byId.keys.toList()
        return ids.map { id ->
            val info = devInfo(id)
            Watched(id, info?.manufacturer, info?.model, info?.serial, decision(id)?.muted == true)
        }
    }

    fun mapping(srcId: Int): Addr? = byId[srcId]?.addr

    fun devInfo(srcId: Int): DevInfo? = byId[srcId]?.let { devByAddr[it.addr] }

    fun decision(srcId: Int): Decision? = decisionById[srcId]

    fun noteDecision(srcId: Int, decision: Decision) {
        decisionById[srcId] = decision
    }

    /** Clear the ignored bit for these src ids. A user mute or own-aircraft flag on the same id stays. */
    fun dropIgnored(srcIds: Collection<Int>) {
        for (id in srcIds) {
            val d = decisionById[id] ?: continue
            if (d.ignored) decisionById[id] = Decision(d.muted, false, d.own)
        }
    }

    fun onNewSignal(frame: BtrxRc37Wire.NewSignal, nowMs: Long): Result {
        val have = ArrayList<BtrxRc37Wire.SignalPair>(frame.entries.size)
        val remapped = ArrayList<Int>()
        val links = ArrayList<Link>()
        val fingerprintLinks = ArrayList<Pair<Int, Int>>()
        val parts = ArrayList<String>()
        for (e in frame.entries) {
            val addr = Addr(e.mac.copyOf(), e.addrType)
            val prev = byId[e.srcId]
            if (prev != null && !prev.addr.same(addr)) {
                remapped += e.srcId
                decisionById.remove(e.srcId)
                fingerprintOf.remove(e.srcId)?.let { idByFingerprint.remove(it) }
            }
            byId[e.srcId] = MapRow(addr, e.pdu, e.coded, e.infoHash, e.full)
            unmappedSince.remove(e.srcId)
            if (e.full) {
                val info = devByAddr.getOrPut(addr) { DevInfo() }
                if (e.hasDevInfoTags) {
                    info.status = e.devInfoStatus
                    info.manufacturer = e.manufacturer
                    info.model = e.model
                    info.serial = e.serial
                    info.firmware = e.firmware
                    info.hardware = e.hardware
                }
                fingerprint(e.srcId, info)?.let { fp ->
                    val old = idByFingerprint[fp]
                    fingerprintOf[e.srcId] = fp
                    idByFingerprint[fp] = e.srcId
                    if (old != null && old != e.srcId) {
                        fingerprintLinks += e.srcId to old
                        decisionById[old]?.let { d ->
                            decisionById[e.srcId] = d
                            links += Link(e.srcId, old, d)
                        }
                    }
                }
            }
            have += BtrxRc37Wire.SignalPair(e.srcId, if (e.full) e.infoHash else 0)
            parts += entryLog(e)
        }
        val bad = if (frame.badTags > 0) " badTags=${frame.badTags}" else " badTags=0"
        return Result(have, remapped, links, "NEW_SIGNAL n=${frame.entries.size}$bad recs=[${parts.joinToString(", ")}]", fingerprintLinks)
    }

    /**
     * Ids seen in SRC_REPORT with no mapping. Op 1 goes out only after [UNMAPPED_MS]
     * and at most once per id per [ASK_MS]. [maxPairs] chunks the list.
     */
    fun needFull(ids: List<Int>, nowMs: Long, maxPairs: Int): List<List<BtrxRc37Wire.SignalPair>> {
        val due = ArrayList<BtrxRc37Wire.SignalPair>()
        val seen = HashSet<Int>()
        for (id in ids) {
            if (id == 0 || id in seen || byId.containsKey(id)) {
                unmappedSince.remove(id)
                continue
            }
            seen += id
            val since = unmappedSince.getOrPut(id) { nowMs }
            val asked = askedAt[id]
            if (nowMs - since >= UNMAPPED_MS && (asked == null || nowMs - asked >= ASK_MS)) {
                due += BtrxRc37Wire.SignalPair(id, 0)
            }
        }
        if (due.isEmpty() || maxPairs < 1) return emptyList()
        return due.chunked(maxPairs)
    }

    fun noteAsked(pairs: List<BtrxRc37Wire.SignalPair>, nowMs: Long) {
        for (p in pairs) askedAt[p.srcId] = nowMs
    }

    private fun fingerprint(srcId: Int, info: DevInfo): Int? {
        val serial = info.serial ?: return null
        if (info.manufacturer == null && info.model == null) return null
        val text = "${info.manufacturer.orEmpty()}|${info.model.orEmpty()}|$serial"
        return text.hashCode()
    }

    private fun entryLog(e: BtrxRc37Wire.NewSignalEntry): String {
        val kind = if (e.full) "full" else "short"
        val fields = buildList {
            if (e.manufacturer != null) add("manufacturer")
            if (e.model != null) add("model")
            if (e.serial != null) add("serial")
            if (e.firmware != null) add("firmware")
            if (e.hardware != null) add("hardware")
        }
        val dev = e.devInfoStatus?.let { BtrxRc37Wire.devInfoStatusName(it.status) } ?: "-"
        val present = if (fields.isEmpty()) "-" else fields.joinToString("+")
        return "id=0x%04x %s at=%d pdu=%d coded=%d hash=0x%04x adv=%d rsp=%d devinfo=%s fields=%s".format(
            Locale.US, e.srcId, kind, e.addrType, e.pdu, if (e.coded) 1 else 0, e.infoHash,
            e.adv?.size ?: 0, e.rsp?.size ?: 0, dev, present,
        )
    }

    companion object {
        const val UNMAPPED_MS = 12_000L
        const val ASK_MS = 30_000L
    }
}
