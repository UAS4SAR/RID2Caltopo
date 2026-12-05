import Foundation

/// In-memory DETECT2 full-record cache and the ack decision. Addresses stay in this object
/// only: nothing here logs, displays or writes them. At most ``cap`` entries; the one heard
/// least recently is dropped. Cleared when the paired Drone Pod changes or BTRX stops.
/// An op-1 ask for a key is offered at most once per ``askMs`` after ``noteAsked``.
public final class BtrxDetect2Cache {
    public struct AckEntry: Sendable {
        public let addrType: Int
        public let macLsbFirst: [UInt8]
        public let infoHash: Int
        public init(addrType: Int, macLsbFirst: [UInt8], infoHash: Int) {
            self.addrType = addrType; self.macLsbFirst = macLsbFirst; self.infoHash = infoHash
        }
    }

    public struct Push: Sendable {
        public let macLsbFirst: [UInt8]
        public let addrType: Int
        public let ageMs: Int
        public let companyId: Int
        public let uuid16: Int
        public let mfg: [UInt8]
        public let fpHash: Int
        public let rssiPort: Int
        public let rssiStbd: Int
        /// Parsed local name of a verified full record. Digests carry none.
        public let name: String?
        public let nameShortened: Bool
    }

    public struct Result: Sendable {
        public let pushes: [Push]
        public let have: [AckEntry]
        public let need: [AckEntry]
        /// Full records whose computed info_hash did not match. Not pushed and not acked.
        public let rejected: Int
    }

    private struct Key: Hashable {
        let addrType: Int
        let mac: String
    }

    private final class Entry {
        var infoHash: Int
        var companyId: Int
        var uuid16: Int
        var mfg: [UInt8]
        var fpHash: Int
        var lastHeardMs: Int64
        init(infoHash: Int, companyId: Int, uuid16: Int, mfg: [UInt8], fpHash: Int, lastHeardMs: Int64) {
            self.infoHash = infoHash; self.companyId = companyId; self.uuid16 = uuid16
            self.mfg = mfg; self.fpHash = fpHash; self.lastHeardMs = lastHeardMs
        }
    }

    private var entries: [Key: Entry] = [:]
    private var askedAt: [Key: Int64] = [:]

    public init() {}

    public static let cap = 256
    public static let askMs: Int64 = 30_000

    public func clear() {
        entries.removeAll()
        askedAt.removeAll()
    }

    public func plan(_ records: [BtrxProtocol.Detect2Record], _ nowMs: Int64,
                     infoHash: ([UInt8], [UInt8]) -> Int = BtrxDetect2Fields.infoHash,
                     advert: ([UInt8], [UInt8], Int) -> BtrxDetect2Fields.Advert = BtrxDetect2Fields.advertFromAd) -> Result {
        var pushes: [Push] = []
        var have: [AckEntry] = []
        var need: [AckEntry] = []
        var rejected = 0
        for r in records {
            let key = key(r.addrType, r.macLsbFirst)
            if r.full {
                let hash = infoHash(r.adv, r.rsp)
                if hash != r.infoHash {
                    rejected += 1
                    continue
                }
                let ad = advert(r.adv, r.rsp, r.infoHash)
                entries[key] = Entry(infoHash: r.infoHash, companyId: ad.companyId, uuid16: ad.uuid16, mfg: ad.mfg, fpHash: ad.fpHash, lastHeardMs: nowMs)
                let parsed = BtrxDeviceInfoParser.parse(adv: r.adv, rsp: r.rsp)
                pushes.append(push(r, ad.companyId, ad.uuid16, ad.mfg, ad.fpHash, name: parsed.name, nameShortened: parsed.nameShortened))
                if have.count < BtrxProtocol.DETECT2_MAX_REC {
                    have.append(AckEntry(addrType: r.addrType, macLsbFirst: r.macLsbFirst, infoHash: r.infoHash))
                }
            } else {
                let hit = entries[key]
                if let hit, hit.infoHash == r.infoHash {
                    hit.lastHeardMs = nowMs
                    pushes.append(push(r, hit.companyId, hit.uuid16, hit.mfg, hit.fpHash))
                } else {
                    if let hit { hit.lastHeardMs = nowMs }
                    pushes.append(push(r, 0, 0, [], BtrxDetect2Fields.fpHash(infoHash: r.infoHash)))
                    let asked = askedAt[key]
                    if (asked == nil || nowMs - asked! >= Self.askMs) && need.count < BtrxProtocol.DETECT2_MAX_REC {
                        need.append(AckEntry(addrType: r.addrType, macLsbFirst: r.macLsbFirst, infoHash: r.infoHash))
                    }
                }
            }
        }
        evict()
        return Result(pushes: pushes, have: have, need: need, rejected: rejected)
    }

    /// A digest may refresh signal when this address has no cached full record, or the cached
    /// info_hash is the one on the digest. A digest that disagrees with a cached full record does not.
    public func digestUpdatesSignal(addrType: Int, macLsbFirst: [UInt8], infoHash: Int) -> Bool {
        guard let hit = entries[key(addrType, macLsbFirst)] else { return true }
        return hit.infoHash == infoHash
    }

    /// Call after an op-1 DETECT_ACK for these entries actually went out.
    public func noteAsked(_ entries: [AckEntry], _ nowMs: Int64) {
        for e in entries { askedAt[key(e.addrType, e.macLsbFirst)] = nowMs }
        while askedAt.count > Self.cap {
            guard let oldest = askedAt.min(by: { $0.value < $1.value }) else { break }
            askedAt.removeValue(forKey: oldest.key)
        }
    }

    private func evict() {
        while entries.count > Self.cap {
            guard let oldest = entries.min(by: { $0.value.lastHeardMs < $1.value.lastHeardMs }) else { break }
            entries.removeValue(forKey: oldest.key)
        }
    }

    private func push(_ r: BtrxProtocol.Detect2Record, _ company: Int, _ uuid: Int, _ mfg: [UInt8], _ fp: Int,
                      name: String? = nil, nameShortened: Bool = false) -> Push {
        Push(macLsbFirst: r.macLsbFirst, addrType: r.addrType, ageMs: r.ageMs, companyId: company, uuid16: uuid,
             mfg: mfg, fpHash: fp, rssiPort: r.rssiPort, rssiStbd: r.rssiStbd, name: name, nameShortened: nameShortened)
    }

    private func key(_ addrType: Int, _ mac: [UInt8]) -> Key {
        Key(addrType: addrType & 0x03, mac: mac.map { String(format: "%02x", $0) }.joined())
    }
}
