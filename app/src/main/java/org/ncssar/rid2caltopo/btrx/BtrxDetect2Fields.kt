package org.ncssar.rid2caltopo.btrx

/**
 * DETECT2 advertising-data fields. The same rules as [btrx_bearing_info_hash] and
 * [btrx_bearing_advert_from_ad]. The bearing engine calls the C copies through JNI;
 * this object is the pure twin the cache and the JVM tests use, and the fallback when
 * the native library is not loaded. Addresses are not formatted here.
 */
object BtrxDetect2Fields {
    /** Longest sanitized advert name the engine accepts (`BTRX_BEARING_ADV_NAME_MAX`). */
    const val ADV_NAME_MAX = 29

    /**
     * DETECT2 RSSI bytes. 127, −128, and anything outside −127..20 dBm are "none"
     * (not heard or not a plausible level). A later record that omits a side keeps
     * the stored value.
     */
    fun rssiDbm(raw: Int): Int? = if (raw in -127..20) raw else null

    data class Advert(
        val companyId: Int,
        val uuid16: Int,
        val mfg: ByteArray,
        val fpHash: Int,
        /** Sanitized UTF-8, empty when the advert has no name. Not terminated. */
        val name: ByteArray = ByteArray(0),
        /** True when [name] came from a shortened (0x08) local name. */
        val nameShortened: Boolean = false,
    )

    fun infoHash(adv: ByteArray, rsp: ByteArray): Int {
        var h = 2166136261L
        fun mix(b: Int) {
            h = (h xor (b.toLong() and 0xFF)) and 0xFFFFFFFFL
            h = (h * 16777619L) and 0xFFFFFFFFL
        }
        mix(adv.size)
        for (b in adv) mix(b.toInt())
        mix(rsp.size)
        for (b in rsp) mix(b.toInt())
        h = h xor (h ushr 16)
        val v = (h and 0xFFFFL).toInt()
        return if (v == 0) 1 else v
    }

    fun fpHash(infoHash: Int): Int = (infoHash xor (infoHash ushr 8)) and 0xFF

    /** FNV-1a of the address type and the 6 address bytes, folded, never 0. Same as the pod's src_id. */
    fun podSrcId(macLsbFirst: ByteArray, addrType: Int): Int {
        var h = 2166136261L
        fun mix(b: Int) {
            h = (h xor (b.toLong() and 0xFF)) and 0xFFFFFFFFL
            h = (h * 16777619L) and 0xFFFFFFFFL
        }
        mix(addrType and 0xFF)
        for (i in 0 until 6) mix(if (i < macLsbFirst.size) macLsbFirst[i].toInt() else 0)
        h = h xor (h ushr 16)
        val v = (h and 0xFFFFL).toInt()
        return if (v == 0) 1 else v
    }

    fun advertFromAd(adv: ByteArray, rsp: ByteArray, infoHash: Int): Advert {
        var company = 0
        var haveCompany = false
        var uuid = 0
        var haveListUuid = false
        var mfg = ByteArray(0)
        fun walk(buf: ByteArray, listUuids: Boolean) {
            var i = 0
            while (i < buf.size) {
                val len = buf[i].toInt() and 0xFF
                if (len == 0) break
                if (i + 1 + len > buf.size) break
                val type = buf[i + 1].toInt() and 0xFF
                val dataLen = len - 1
                val at = i + 2
                if (!haveCompany && type == 0xFF && dataLen >= 2) {
                    company = (buf[at].toInt() and 0xFF) or ((buf[at + 1].toInt() and 0xFF) shl 8)
                    val n = minOf(8, dataLen - 2)
                    mfg = ByteArray(n) { k -> buf[at + 2 + k] }
                    haveCompany = true
                }
                if (listUuids && !haveListUuid && (type == 0x02 || type == 0x03) && dataLen >= 2) {
                    uuid = (buf[at].toInt() and 0xFF) or ((buf[at + 1].toInt() and 0xFF) shl 8)
                    haveListUuid = true
                }
                if (!listUuids && !haveListUuid && type == 0x16 && dataLen >= 2) {
                    uuid = (buf[at].toInt() and 0xFF) or ((buf[at + 1].toInt() and 0xFF) shl 8)
                    haveListUuid = true
                }
                i += len + 1
            }
        }
        walk(adv, true)
        walk(rsp, true)
        if (!haveListUuid) {
            walk(adv, false)
            walk(rsp, false)
        }
        val info = BtrxDeviceInfoParser.parse(adv, rsp)
        val name = BtrxDeviceInfoParser.engineName(info) ?: ByteArray(0)
        return Advert(company, uuid, mfg, fpHash(infoHash), name, name.isNotEmpty() && info.nameShortened)
    }
}
