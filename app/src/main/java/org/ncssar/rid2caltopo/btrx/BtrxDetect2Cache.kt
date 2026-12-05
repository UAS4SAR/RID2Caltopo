package org.ncssar.rid2caltopo.btrx

import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/**
 * In-memory DETECT2 full-record cache and the ack decision. Addresses stay in this object
 * only: nothing here logs, displays or writes them. At most [CAP] entries; the one heard
 * least recently is dropped. Cleared when the paired Drone Pod changes or BTRX stops.
 * An op-1 ask for a key is offered at most once per [ASK_MS] after [noteAsked].
 */
class BtrxDetect2Cache {
    data class AckEntry(val addrType: Int, val macLsbFirst: ByteArray, val infoHash: Int)

    data class Push(
        val macLsbFirst: ByteArray,
        val addrType: Int,
        val ageMs: Int,
        val companyId: Int,
        val uuid16: Int,
        val mfg: ByteArray,
        val fpHash: Int,
        val rssiPort: Int,
        val rssiStbd: Int,
        /** Sanitized UTF-8 from a verified full record. Null on a digest (no name bytes). */
        val name: ByteArray? = null,
        val nameShortened: Boolean = false,
    )

    data class Result(
        val pushes: List<Push>,
        val have: List<AckEntry>,
        val need: List<AckEntry>,
        /** Full records whose computed info_hash did not match. Not pushed and not acked. */
        val rejected: Int,
    )

    private data class Key(val addrType: Int, val mac: String)

    private class Entry(
        var infoHash: Int,
        var companyId: Int,
        var uuid16: Int,
        var mfg: ByteArray,
        var fpHash: Int,
        var lastHeardMs: Long,
    )

    private val entries = HashMap<Key, Entry>()
    private val askedAt = HashMap<Key, Long>()

    fun clear() {
        entries.clear()
        askedAt.clear()
    }

    fun plan(
        records: List<P.Detect2Record>,
        nowMs: Long,
        infoHash: (ByteArray, ByteArray) -> Int = BtrxDetect2Fields::infoHash,
        advert: (ByteArray, ByteArray, Int) -> BtrxDetect2Fields.Advert = BtrxDetect2Fields::advertFromAd,
    ): Result {
        val pushes = ArrayList<Push>()
        val have = ArrayList<AckEntry>()
        val need = ArrayList<AckEntry>()
        var rejected = 0
        for (r in records) {
            val key = key(r.addrType, r.macLsbFirst)
            if (r.full) {
                val hash = infoHash(r.adv, r.rsp)
                if (hash != r.infoHash) {
                    rejected++
                    continue
                }
                val ad = advert(r.adv, r.rsp, r.infoHash)
                entries[key] = Entry(r.infoHash, ad.companyId, ad.uuid16, ad.mfg, ad.fpHash, nowMs)
                val parsed = BtrxDeviceInfoParser.parse(r.adv, r.rsp)
                pushes += push(
                    r, ad.companyId, ad.uuid16, ad.mfg, ad.fpHash,
                    BtrxDeviceInfoParser.engineName(parsed), parsed.nameShortened,
                )
                if (have.size < P.DETECT2_MAX_REC) have += AckEntry(r.addrType, r.macLsbFirst.copyOf(), r.infoHash)
            } else {
                val hit = entries[key]
                if (hit != null && hit.infoHash == r.infoHash) {
                    hit.lastHeardMs = nowMs
                    pushes += push(r, hit.companyId, hit.uuid16, hit.mfg, hit.fpHash)
                } else {
                    if (hit != null) hit.lastHeardMs = nowMs
                    pushes += push(r, 0, 0, ByteArray(0), BtrxDetect2Fields.fpHash(r.infoHash))
                    val asked = askedAt[key]
                    if ((asked == null || nowMs - asked >= ASK_MS) && need.size < P.DETECT2_MAX_REC) {
                        need += AckEntry(r.addrType, r.macLsbFirst.copyOf(), r.infoHash)
                    }
                }
            }
        }
        evict()
        return Result(pushes, have, need, rejected)
    }

    /** Call after an op-1 DETECT_ACK for these entries actually went out. */
    fun noteAsked(entries: List<AckEntry>, nowMs: Long) {
        for (e in entries) askedAt[key(e.addrType, e.macLsbFirst)] = nowMs
        while (askedAt.size > CAP) {
            val oldest = askedAt.minByOrNull { it.value } ?: break
            askedAt.remove(oldest.key)
        }
    }

    private fun evict() {
        while (entries.size > CAP) {
            val oldest = entries.minByOrNull { it.value.lastHeardMs } ?: break
            entries.remove(oldest.key)
        }
    }

    private fun push(
        r: P.Detect2Record, company: Int, uuid: Int, mfg: ByteArray, fp: Int,
        name: ByteArray? = null, nameShortened: Boolean = false,
    ) = Push(
        r.macLsbFirst.copyOf(), r.addrType, r.ageMs, company, uuid, mfg.copyOf(), fp, r.rssiPort, r.rssiStbd,
        name?.copyOf(), nameShortened && name != null,
    )

    private fun key(addrType: Int, mac: ByteArray) = Key(addrType and 0x03, mac.joinToString("") { "%02x".format(it.toInt() and 0xFF) })

    companion object {
        const val CAP = 256
        const val ASK_MS = 30_000L
    }
}
