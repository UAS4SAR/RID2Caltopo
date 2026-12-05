import CBtrxBearing
import Foundation

/// DETECT2 advertising-data fields. Swift calls ``btrx_bearing_info_hash`` and
/// ``btrx_bearing_advert_from_ad`` directly. Addresses are not formatted here.
public enum BtrxDetect2Fields {
    public struct Advert: Sendable, Equatable {
        public let companyId: Int
        public let uuid16: Int
        public let mfg: [UInt8]
        public let fpHash: Int
        public init(companyId: Int, uuid16: Int, mfg: [UInt8], fpHash: Int) {
            self.companyId = companyId; self.uuid16 = uuid16; self.mfg = mfg; self.fpHash = fpHash
        }
    }

    public static func infoHash(adv: [UInt8], rsp: [UInt8]) -> Int {
        adv.withUnsafeBufferPointer { a in
            rsp.withUnsafeBufferPointer { r in
                Int(btrx_bearing_info_hash(a.baseAddress, UInt8(min(a.count, 255)),
                                           r.baseAddress, UInt8(min(r.count, 255))))
            }
        }
    }

    public static func fpHash(infoHash: Int) -> Int { (infoHash ^ (infoHash >> 8)) & 0xFF }

    /// FNV-1a of the address type and the 6 address bytes, folded, never 0. Same as the pod's src_id.
    public static func podSrcId(macLsbFirst: [UInt8], addrType: Int) -> Int {
        var mac = [UInt8](repeating: 0, count: 6)
        for i in 0..<min(6, macLsbFirst.count) { mac[i] = macLsbFirst[i] }
        return Int(btrx_bearing_pod_src_id(mac, UInt8(addrType & 0xFF)))
    }

    public static func advertFromAd(adv: [UInt8], rsp: [UInt8], infoHash: Int) -> Advert {
        adv.withUnsafeBufferPointer { a in
            rsp.withUnsafeBufferPointer { r in
                var out = btrx_bearing_advert_t()
                btrx_bearing_advert_from_ad(a.baseAddress, UInt8(min(a.count, 255)),
                                            r.baseAddress, UInt8(min(r.count, 255)),
                                            UInt16(truncatingIfNeeded: infoHash), &out)
                let n = min(8, Int(out.mfg_len))
                let mfg: [UInt8] = withUnsafeBytes(of: out.mfg) { raw in
                    Array(raw.prefix(n))
                }
                return Advert(companyId: Int(out.company_id), uuid16: Int(out.uuid16), mfg: mfg, fpHash: Int(out.fp_hash))
            }
        }
    }
}
