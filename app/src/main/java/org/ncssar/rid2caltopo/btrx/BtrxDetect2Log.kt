package org.ncssar.rid2caltopo.btrx

import java.util.Locale
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** DETECT2 session-log body. No address and no address tail. */
object BtrxDetect2Log {
    fun describe(d: P.Detect2): String {
        val full = d.records.count { it.full }
        val digest = d.records.size - full
        val recs = d.records.joinToString(", ") { r ->
            val src = BtrxDetect2Fields.podSrcId(r.macLsbFirst, r.addrType)
            val ad = if (r.full) BtrxDetect2Fields.advertFromAd(r.adv, r.rsp, r.infoHash)
                else BtrxDetect2Fields.Advert(0, 0, ByteArray(0), 0)
            val kind = if (r.full) "full" else "digest"
            "src=$src at=${r.addrType} $kind hash=0x%04x rssi=%d/%d peak=%d hits=%d/%d cid=0x%04x uuid=0x%04x adv=%d rsp=%d".format(
                Locale.US, r.infoHash, r.rssiPort, r.rssiStbd, r.peakRssi, r.hitsPort, r.hitsStbd,
                ad.companyId, ad.uuid16, r.adv.size, r.rsp.size,
            )
        }
        return "DETECT2 window_end_ms=${d.windowEndMs} n=${d.n} n_seen=${d.nSeen} full=$full digest=$digest recs=[$recs]"
    }
}
