import Foundation

/// src_id → address for one paired pod. NEW_SIGNAL replaces the mapping. A different address
/// on the same id clears per-id state. Device Information stays with the address. A fingerprint
/// of manufacturer, model and serial carries Ignore / mute / own onto a new id.
public final class BtrxSignalBook {
    public struct Addr: Equatable, Hashable, Sendable {
        public let mac: [UInt8]
        public let type: Int
        public init(mac: [UInt8], type: Int) { self.mac = mac; self.type = type }
        public func same(_ other: Addr) -> Bool { type == other.type && mac == other.mac }
    }

    public struct DevInfo: Sendable {
        public var status: BtrxRc37Wire.DevInfoStatus?
        public var manufacturer: String?
        public var model: String?
        public var serial: String?
        public var firmware: String?
        public var hardware: String?
        public init() {}
    }

    public struct Decision: Equatable, Sendable {
        public let muted: Bool
        public let ignored: Bool
        public let own: Bool
        public init(muted: Bool, ignored: Bool, own: Bool) {
            self.muted = muted; self.ignored = ignored; self.own = own
        }
        /// Pod ops to repeat for a new src id. User mute is STEER_MUTE op 1. Own aircraft is
        /// op 3. Ignore is not a pod op; it stays on the decision the book copies.
        public func wireOps() -> [Int] {
            var ops: [Int] = []
            if muted { ops.append(BtrxProtocol.MUTE_ADD) }
            if own { ops.append(BtrxProtocol.MUTE_IGNORE) }
            return ops
        }
    }

    public struct Link: Sendable {
        public let newId: Int
        public let oldId: Int
        public let decision: Decision
        public init(newId: Int, oldId: Int, decision: Decision) {
            self.newId = newId; self.oldId = oldId; self.decision = decision
        }
    }

    public struct Result: Sendable {
        public let have: [BtrxRc37Wire.SignalPair]
        public let remapped: [Int]
        public let links: [Link]
        public let log: String
        /// Fingerprint matches even when the old id has no Decision. `(newId, oldId)`.
        public let fingerprintLinks: [(Int, Int)]
        public init(have: [BtrxRc37Wire.SignalPair], remapped: [Int], links: [Link], log: String, fingerprintLinks: [(Int, Int)] = []) {
            self.have = have; self.remapped = remapped; self.links = links; self.log = log; self.fingerprintLinks = fingerprintLinks
        }
    }

    private struct MapRow {
        var addr: Addr
        var pdu: Int
        var coded: Bool
        var infoHash: Int
        var full: Bool
    }

    public static let unmappedMs: Int64 = 12_000
    public static let askMs: Int64 = 30_000

    private var byId: [Int: MapRow] = [:]
    private var devByAddr: [Addr: DevInfo] = [:]
    private var decisionById: [Int: Decision] = [:]
    private var fingerprintOf: [Int: Int] = [:]
    private var idByFingerprint: [Int: Int] = [:]
    private var unmappedSince: [Int: Int64] = [:]
    private var askedAt: [Int: Int64] = [:]

    public init() {}

    public func clear() {
        byId.removeAll(); devByAddr.removeAll(); decisionById.removeAll(); fingerprintOf.removeAll()
        idByFingerprint.removeAll(); unmappedSince.removeAll(); askedAt.removeAll()
    }

    public func mapping(_ srcId: Int) -> Addr? { byId[srcId]?.addr }
    public func srcIds() -> [Int] { Array(byId.keys) }
    public func devInfo(_ srcId: Int) -> DevInfo? { byId[srcId].flatMap { devByAddr[$0.addr] } }
    public func decision(_ srcId: Int) -> Decision? { decisionById[srcId] }

    public struct Watched: Sendable {
        public let srcId: Int
        public let manufacturer: String?
        public let model: String?
        public let serial: String?
        public let muted: Bool
        public init(srcId: Int, manufacturer: String?, model: String?, serial: String?, muted: Bool) {
            self.srcId = srcId; self.manufacturer = manufacturer; self.model = model; self.serial = serial; self.muted = muted
        }
    }

    /// Src ids NEW_SIGNAL has mapped, with device-info text and the carried mute bit.
    public func watched() -> [Watched] {
        byId.keys.map { id in
            let info = devInfo(id)
            return Watched(srcId: id, manufacturer: info?.manufacturer, model: info?.model, serial: info?.serial,
                           muted: decision(id)?.muted == true)
        }
    }

    public func noteDecision(_ srcId: Int, _ decision: Decision) { decisionById[srcId] = decision }

    /// Clear the ignored bit for these src ids. A user mute or own-aircraft flag on the same id stays.
    public func dropIgnored(_ srcIds: [Int]) {
        for id in srcIds {
            guard let d = decisionById[id], d.ignored else { continue }
            decisionById[id] = Decision(muted: d.muted, ignored: false, own: d.own)
        }
    }

    public func onNewSignal(_ frame: BtrxRc37Wire.NewSignal, nowMs: Int64) -> Result {
        var have: [BtrxRc37Wire.SignalPair] = []
        var remapped: [Int] = []
        var links: [Link] = []
        var fingerprintLinks: [(Int, Int)] = []
        var parts: [String] = []
        for e in frame.entries {
            let addr = Addr(mac: e.mac, type: e.addrType)
            if let prev = byId[e.srcId], !prev.addr.same(addr) {
                remapped.append(e.srcId)
                decisionById.removeValue(forKey: e.srcId)
                if let fp = fingerprintOf.removeValue(forKey: e.srcId) { idByFingerprint.removeValue(forKey: fp) }
            }
            byId[e.srcId] = MapRow(addr: addr, pdu: e.pdu, coded: e.coded, infoHash: e.infoHash, full: e.full)
            unmappedSince.removeValue(forKey: e.srcId)
            if e.full {
                var info = devByAddr[addr] ?? DevInfo()
                if e.hasDevInfoTags {
                    info.status = e.devInfoStatus
                    info.manufacturer = e.manufacturer
                    info.model = e.model
                    info.serial = e.serial
                    info.firmware = e.firmware
                    info.hardware = e.hardware
                }
                devByAddr[addr] = info
                if let fp = fingerprint(e.srcId, info) {
                    let old = idByFingerprint[fp]
                    fingerprintOf[e.srcId] = fp
                    idByFingerprint[fp] = e.srcId
                    if let old, old != e.srcId {
                        fingerprintLinks.append((e.srcId, old))
                        if let d = decisionById[old] {
                            decisionById[e.srcId] = d
                            links.append(Link(newId: e.srcId, oldId: old, decision: d))
                        }
                    }
                }
            }
            have.append(BtrxRc37Wire.SignalPair(srcId: e.srcId, infoHash: e.full ? e.infoHash : 0))
            parts.append(entryLog(e))
        }
        let bad = frame.badTags > 0 ? " badTags=\(frame.badTags)" : " badTags=0"
        return Result(have: have, remapped: remapped, links: links,
                      log: "NEW_SIGNAL n=\(frame.entries.count)\(bad) recs=[\(parts.joined(separator: ", "))]",
                      fingerprintLinks: fingerprintLinks)
    }

    /// Ids seen in SRC_REPORT with no mapping. Op 1 goes out only after ``unmappedMs``
    /// and at most once per id per ``askMs``. `maxPairs` chunks the list.
    public func needFull(_ ids: [Int], nowMs: Int64, maxPairs: Int) -> [[BtrxRc37Wire.SignalPair]] {
        var due: [BtrxRc37Wire.SignalPair] = []
        var seen = Set<Int>()
        for id in ids {
            if id == 0 || seen.contains(id) || byId[id] != nil {
                unmappedSince.removeValue(forKey: id)
                continue
            }
            seen.insert(id)
            let since = unmappedSince[id] ?? nowMs
            if unmappedSince[id] == nil { unmappedSince[id] = nowMs }
            let asked = askedAt[id]
            if nowMs - since >= Self.unmappedMs && (asked == nil || nowMs - asked! >= Self.askMs) {
                due.append(BtrxRc37Wire.SignalPair(srcId: id, infoHash: 0))
            }
        }
        if due.isEmpty || maxPairs < 1 { return [] }
        var chunks: [[BtrxRc37Wire.SignalPair]] = []
        var i = 0
        while i < due.count {
            let end = min(i + maxPairs, due.count)
            chunks.append(Array(due[i..<end]))
            i = end
        }
        return chunks
    }

    public func noteAsked(_ pairs: [BtrxRc37Wire.SignalPair], nowMs: Int64) {
        for p in pairs { askedAt[p.srcId] = nowMs }
    }

    /// Java `String.hashCode` of `manufacturer|model|serial`. In memory only; never logged.
    private func fingerprint(_ srcId: Int, _ info: DevInfo) -> Int? {
        guard let serial = info.serial else { return nil }
        if info.manufacturer == nil && info.model == nil { return nil }
        let text = "\(info.manufacturer ?? "")|\(info.model ?? "")|\(serial)"
        return Self.javaHash(text)
    }

    static func javaHash(_ s: String) -> Int {
        var h: Int32 = 0
        for u in s.utf16 { h = h &* 31 &+ Int32(u) }
        return Int(h)
    }

    private func entryLog(_ e: BtrxRc37Wire.NewSignalEntry) -> String {
        let kind = e.full ? "full" : "short"
        var fields: [String] = []
        if e.manufacturer != nil { fields.append("manufacturer") }
        if e.model != nil { fields.append("model") }
        if e.serial != nil { fields.append("serial") }
        if e.firmware != nil { fields.append("firmware") }
        if e.hardware != nil { fields.append("hardware") }
        let dev = e.devInfoStatus.map { BtrxRc37Wire.devInfoStatusName($0.status) } ?? "-"
        let present = fields.isEmpty ? "-" : fields.joined(separator: "+")
        return String(format: "id=0x%04x %@ at=%d pdu=%d coded=%d hash=0x%04x adv=%d rsp=%d devinfo=%@ fields=%@",
                      e.srcId, kind, e.addrType, e.pdu, e.coded ? 1 : 0, e.infoHash,
                      e.adv?.count ?? 0, e.rsp?.count ?? 0, dev, present)
    }
}
