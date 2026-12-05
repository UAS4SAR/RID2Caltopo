import Foundation

/// DETECT2 session-log body. No address and no address tail.
public enum BtrxDetect2Log {
    public static func describe(_ d: BtrxProtocol.Detect2) -> String {
        let full = d.records.filter(\.full).count
        let digest = d.records.count - full
        let recs = d.records.map { r -> String in
            let src = BtrxDetect2Fields.podSrcId(macLsbFirst: r.macLsbFirst, addrType: r.addrType)
            let ad = r.full ? BtrxDetect2Fields.advertFromAd(adv: r.adv, rsp: r.rsp, infoHash: r.infoHash)
                : BtrxDetect2Fields.Advert(companyId: 0, uuid16: 0, mfg: [], fpHash: 0)
            let kind = r.full ? "full" : "digest"
            return String(format: "src=%d at=%d %@ hash=0x%04x rssi=%d/%d peak=%d hits=%d/%d cid=0x%04x uuid=0x%04x adv=%d rsp=%d",
                          locale: Locale(identifier: "en_US_POSIX"),
                          src, r.addrType, kind, r.infoHash, r.rssiPort, r.rssiStbd, r.peakRssi, r.hitsPort, r.hitsStbd,
                          ad.companyId, ad.uuid16, r.adv.count, r.rsp.count)
        }.joined(separator: ", ")
        return "DETECT2 window_end_ms=\(d.windowEndMs) n=\(d.n) n_seen=\(d.nSeen) full=\(full) digest=\(digest) recs=[\(recs)]"
    }
}
