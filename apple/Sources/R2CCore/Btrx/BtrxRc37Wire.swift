import Foundation

/// Build 0x0111 wire types. Parsers throw ``BtrxProtocol/PayloadError`` and the caller drops
/// the whole frame. Little-endian. Same layouts as Android `BtrxRc37Wire`.
public enum BtrxRc37Wire {
    public static let srcHdr = 14
    public static let srcRec = 6
    public static let srcMax = 33
    public static let ageNone = 255
    public static let yawNone = 0xFFFF
    public static let rssiNone = -128
    public static let nsHead = 12
    public static let nsMin = 12
    public static let nsMax = 214
    public static let elenShort = 11
    public static let sigMax = 54
    public static let muteAckLen = 7
    public static let gattqLen = 6
    /// Older ack: no protect_id.
    public static let gattqAckLen = 5
    public static let gattqAckWithId = 7
    /// protect_id 0xFFFF: the pod must not treat any src_id as protected.
    public static let protectNone = 0xFFFF

    public static let fAttOk = 0x01
    public static let fImuCal = 0x02
    public static let fYawOk = 0x04
    public static let fYawSettled = 0x08
    public static let fPortSilent = 0x10
    public static let fStbdGap = 0x20

    public static let metaAddr = 0x03
    public static let metaPdu = 0x0C
    public static let metaCoded = 0x10
    public static let metaFull = 0x20

    public static let tagAdv = 0x01
    public static let tagRsp = 0x02
    public static let tagDev = 0x10
    public static let opHave = 0
    public static let opNeed = 1
    public static let gattqAllowTarget = 0x01
    public static let gattqIncludeRpa = 0x02

    public struct SrcRecord: Equatable, Sendable {
        public let srcId: Int
        public let rssiPort: Int?
        public let rssiStbd: Int?
        public let age: Int
        /// Nibble counts, 0...15. 0 exactly when that side has no reading. 15 means 15 or more.
        public let nPort: Int
        public let nStbd: Int
        /// `nPort` / `nStbd` default to 1 on a heard side so an in-memory record stays a reading.
        /// Pass 0 to keep a count of 0 (the parser then treats that side as no reading).
        public init(srcId: Int, rssiPort: Int?, rssiStbd: Int?, age: Int, nPort: Int? = nil, nStbd: Int? = nil) {
            self.srcId = srcId; self.rssiPort = rssiPort; self.rssiStbd = rssiStbd; self.age = age
            self.nPort = nPort ?? (rssiPort == nil ? 0 : 1)
            self.nStbd = nStbd ?? (rssiStbd == nil ? 0 : 1)
        }
        public func readingMs(_ tMs: Int64) -> Int64 { tMs - Int64(age) * 20 }
        public var ageMs: Int { age * 20 }
    }

    public struct SrcReport: Equatable, Sendable {
        public let rseq: Int
        public let tMs: Int64
        public let flags: Int
        public let rollX2: Int
        public let pitchX2: Int
        public let yawX10: Int?
        public let attAge: Int
        public let muteCount: Int
        public let unsent: Int
        public let lost: Int
        public let records: [SrcRecord]
        public init(rseq: Int, tMs: Int64, flags: Int, rollX2: Int, pitchX2: Int, yawX10: Int?, attAge: Int,
                    muteCount: Int, unsent: Int, lost: Int, records: [SrcRecord]) {
            self.rseq = rseq; self.tMs = tMs; self.flags = flags; self.rollX2 = rollX2; self.pitchX2 = pitchX2
            self.yawX10 = yawX10; self.attAge = attAge; self.muteCount = muteCount; self.unsent = unsent
            self.lost = lost; self.records = records
        }
        public var attOk: Bool { flags & fAttOk != 0 }
        public var imuCal: Bool { flags & fImuCal != 0 }
        public var yawOk: Bool { flags & fYawOk != 0 }
        public var yawSettled: Bool { flags & fYawSettled != 0 }
        public var portSilent: Bool { flags & fPortSilent != 0 }
        public var stbdGap: Bool { flags & fStbdGap != 0 }
        public var yawEpoch: Int { (flags >> 6) & 0x03 }
        public var attitudeMs: Int64 { tMs - Int64(attAge) * 20 }
        public var n: Int { records.count }
    }

    public struct DevInfoStatus: Equatable, Sendable {
        public let status: Int, rflags: Int, denied: Int, attempts: Int
        public init(status: Int, rflags: Int, denied: Int, attempts: Int) {
            self.status = status; self.rflags = rflags; self.denied = denied; self.attempts = attempts
        }
    }

    public struct NewSignalEntry: Equatable, Sendable {
        public let srcId: Int, addrType: Int, pdu: Int, coded: Bool, full: Bool
        public let mac: [UInt8], infoHash: Int
        public let adv: [UInt8]?, rsp: [UInt8]?
        public let devInfoStatus: DevInfoStatus?
        public let manufacturer: String?, model: String?, serial: String?, firmware: String?, hardware: String?
        public let hasDevInfoTags: Bool
        public init(srcId: Int, addrType: Int, pdu: Int, coded: Bool, full: Bool, mac: [UInt8], infoHash: Int,
                    adv: [UInt8]?, rsp: [UInt8]?, devInfoStatus: DevInfoStatus?,
                    manufacturer: String?, model: String?, serial: String?, firmware: String?, hardware: String?,
                    hasDevInfoTags: Bool) {
            self.srcId = srcId; self.addrType = addrType; self.pdu = pdu; self.coded = coded; self.full = full
            self.mac = mac; self.infoHash = infoHash; self.adv = adv; self.rsp = rsp; self.devInfoStatus = devInfoStatus
            self.manufacturer = manufacturer; self.model = model; self.serial = serial; self.firmware = firmware
            self.hardware = hardware; self.hasDevInfoTags = hasDevInfoTags
        }
    }

    public struct NewSignal: Equatable, Sendable {
        public let entries: [NewSignalEntry]
        public let badTags: Int
        public init(entries: [NewSignalEntry], badTags: Int) {
            self.entries = entries; self.badTags = badTags
        }
    }

    public struct MuteAck: Equatable, Sendable {
        public let op: Int, srcId: Int, result: Int, evicted: Int, muteCount: Int
        public init(op: Int, srcId: Int, result: Int, evicted: Int, muteCount: Int) {
            self.op = op; self.srcId = srcId; self.result = result; self.evicted = evicted; self.muteCount = muteCount
        }
    }

    public struct SignalPair: Equatable, Sendable {
        public let srcId: Int, infoHash: Int
        public init(srcId: Int, infoHash: Int) { self.srcId = srcId; self.infoHash = infoHash }
    }

    public struct GattqCfg: Equatable, Sendable {
        public let on: Int, minRssi: Int, perMin: Int, flags: Int, ok: Int?
        /// Nil on a 5-byte ack (legacy, none). The 7-byte ack carries the id, including 0xFFFF.
        public let protectId: Int?
        public init(on: Int, minRssi: Int, perMin: Int, flags: Int, ok: Int?, protectId: Int? = nil) {
            self.on = on; self.minRssi = minRssi; self.perMin = perMin; self.flags = flags; self.ok = ok
            self.protectId = protectId
        }
    }

    /// Low nibble port, high nibble starboard. Each is already capped at 15.
    public static func counts(nPort: Int, nStbd: Int) -> Int {
        (nPort & 0x0F) | ((nStbd & 0x0F) << 4)
    }

    /// Debug line for a count of 0 beside a real RSSI. The app installs ``inconsistentLog``;
    /// each src id and side is logged once until ``resetInconsistentLog`` (a new link).
    nonisolated(unsafe) public static var inconsistentLog: ((String) -> Void)?
    nonisolated(unsafe) private static var inconsistentSeen = Set<Int>()
    private static let inconsistentLock = NSLock()

    public static func resetInconsistentLog() {
        inconsistentLock.lock()
        inconsistentSeen.removeAll()
        inconsistentLock.unlock()
    }

    public static func protectLog(_ id: Int?) -> String {
        switch id {
        case nil: return "protect=none"
        case protectNone: return "protect=0xFFFF"
        default: return String(format: "protect=0x%04x", id ?? 0)
        }
    }

    /// A count of 0 with a real RSSI is not a reading. RSSI −128 stays none; its count is kept.
    private static func sanitizeSide(srcId: Int, rssi raw: Int, count: Int, side: String) -> (Int?, Int) {
        if count == 0 && raw != rssiNone {
            noteInconsistent(srcId: srcId, side: side, rssi: raw)
            return (nil, 0)
        }
        if raw == rssiNone { return (nil, count) }
        return (raw, count)
    }

    private static func noteInconsistent(srcId: Int, side: String, rssi: Int) {
        let bit = side == "stbd" ? 1 : 0
        let key = ((srcId & 0xFFFF) << 1) | bit
        inconsistentLock.lock()
        let fresh = inconsistentSeen.insert(key).inserted
        let sink = inconsistentLog
        inconsistentLock.unlock()
        if fresh {
            sink?(String(format: "SRC_REPORT id=0x%04x %@ count 0 with rssi=%d: treated as no reading", srcId, side, rssi))
        }
    }

    public static func parseSrcReport(_ p: [UInt8]) throws -> SrcReport {
        if p.count < srcHdr || (p.count - srcHdr) % srcRec != 0 { throw BtrxProtocol.PayloadError(message: "SRC_REPORT length") }
        let n = (p.count - srcHdr) / srcRec
        if n > srcMax { throw BtrxProtocol.PayloadError(message: "SRC_REPORT n=\(n)") }
        let yaw = BtrxProtocol.u16(p, 8)
        let recs = (0..<n).map { i -> SrcRecord in
            let o = srcHdr + i * srcRec
            let srcId = BtrxProtocol.u16(p, o)
            let counts = Int(p[o + 5])
            let port = sanitizeSide(srcId: srcId, rssi: BtrxProtocol.i8(p, o + 2), count: counts & 0x0F, side: "port")
            let stbd = sanitizeSide(srcId: srcId, rssi: BtrxProtocol.i8(p, o + 3), count: (counts >> 4) & 0x0F, side: "stbd")
            return SrcRecord(srcId: srcId, rssiPort: port.0, rssiStbd: stbd.0, age: Int(p[o + 4]), nPort: port.1, nStbd: stbd.1)
        }
        return SrcReport(rseq: Int(p[0]), tMs: Int64(BtrxProtocol.u32(p, 1)), flags: Int(p[5]),
                         rollX2: BtrxProtocol.i8(p, 6), pitchX2: BtrxProtocol.i8(p, 7),
                         yawX10: yaw == yawNone ? nil : yaw, attAge: Int(p[10]), muteCount: Int(p[11]),
                         unsent: Int(p[12]), lost: Int(p[13]), records: recs)
    }

    /// UTF-8 with replacement, matching Java's `CodingErrorAction.REPLACE`.
    public static func utf8Strict(_ b: [UInt8]) -> String { String(decoding: b, as: UTF8.self) }

    public static func parseNewSignal(_ p: [UInt8]) throws -> NewSignal {
        if p.count < nsMin || p.count > nsMax { throw BtrxProtocol.PayloadError(message: "NEW_SIGNAL length \(p.count)") }
        var out: [NewSignalEntry] = []
        var bad = 0
        var o = 0
        while o < p.count {
            if o + nsHead > p.count { throw BtrxProtocol.PayloadError(message: "NEW_SIGNAL entry past payload") }
            let elen = Int(p[o])
            if elen < elenShort { throw BtrxProtocol.PayloadError(message: "NEW_SIGNAL elen \(elen)") }
            let entryEnd = o + 1 + elen
            if entryEnd > p.count { throw BtrxProtocol.PayloadError(message: "NEW_SIGNAL entry past payload") }
            let meta = Int(p[o + 3])
            let full = meta & metaFull != 0
            if !full && elen != elenShort { throw BtrxProtocol.PayloadError(message: "NEW_SIGNAL short length") }
            let mac = Array(p[(o + 4)..<(o + 10)])
            var adv: [UInt8]?
            var rsp: [UInt8]?
            var dev: DevInfoStatus?
            var manufacturer: String?
            var model: String?
            var serial: String?
            var firmware: String?
            var hardware: String?
            var hasDev = false
            if full {
                var t = o + nsHead
                let limit = entryEnd
                while t < limit {
                    if t + 2 > limit { throw BtrxProtocol.PayloadError(message: "NEW_SIGNAL TLV past elen") }
                    let tag = Int(p[t])
                    let ln = Int(p[t + 1])
                    if t + 2 + ln > limit { throw BtrxProtocol.PayloadError(message: "NEW_SIGNAL TLV past elen") }
                    let body = Array(p[(t + 2)..<(t + 2 + ln)])
                    let knownBad: Bool = {
                        switch tag {
                        case tagAdv, tagRsp: return ln > 31
                        case tagDev: return ln != 4
                        case 0x11...0x15: return ln == 0 || ln > 22
                        default: return false
                        }
                    }()
                    if knownBad { bad += 1 }
                    else {
                        switch tag {
                        case tagAdv: adv = body
                        case tagRsp: rsp = body
                        case tagDev:
                            let st = Int(body[0])
                            // 0..5 periodic query; 6..8 build 0x011E targeted one-shot result.
                            if st > 8 { bad += 1 }
                            else {
                                hasDev = true
                                dev = DevInfoStatus(status: st, rflags: Int(body[1]), denied: Int(body[2]), attempts: Int(body[3]))
                            }
                        case 0x11: hasDev = true; manufacturer = utf8Strict(body)
                        case 0x12: hasDev = true; model = utf8Strict(body)
                        case 0x13: hasDev = true; serial = utf8Strict(body)
                        case 0x14: hasDev = true; firmware = utf8Strict(body)
                        case 0x15: hasDev = true; hardware = utf8Strict(body)
                        default: break
                        }
                    }
                    t += 2 + ln
                }
            }
            out.append(NewSignalEntry(
                srcId: BtrxProtocol.u16(p, o + 1), addrType: meta & metaAddr, pdu: (meta & metaPdu) >> 2,
                coded: meta & metaCoded != 0, full: full, mac: mac, infoHash: BtrxProtocol.u16(p, o + 10),
                adv: adv, rsp: rsp, devInfoStatus: dev, manufacturer: manufacturer, model: model,
                serial: serial, firmware: firmware, hardware: hardware, hasDevInfoTags: hasDev))
            o = entryEnd
        }
        if out.isEmpty { throw BtrxProtocol.PayloadError(message: "NEW_SIGNAL empty") }
        return NewSignal(entries: out, badTags: bad)
    }

    /// First 7 bytes: op u8, id u16, result u8, evicted u16, mute_count u8. Shorter is malformed; a longer tail is ignored.
    public static func parseMuteAck(_ p: [UInt8]) throws -> MuteAck {
        if p.count < muteAckLen { throw BtrxProtocol.PayloadError(message: "MUTE_ACK length \(p.count)") }
        return MuteAck(op: Int(p[0]), srcId: BtrxProtocol.u16(p, 1), result: Int(p[3]), evicted: BtrxProtocol.u16(p, 4), muteCount: Int(p[6]))
    }

    public static func encodeSignalAck(op: Int, pairs: [SignalPair]) throws -> [UInt8] {
        if pairs.isEmpty || pairs.count > sigMax {
            throw BtrxProtocol.PayloadError(message: "SIGNAL_ACK pairs \(pairs.count)")
        }
        var out = [UInt8](repeating: 0, count: 1 + 4 * pairs.count)
        out[0] = UInt8(op & 0xFF)
        for (i, e) in pairs.enumerated() {
            let q = 1 + 4 * i
            out[q] = UInt8(e.srcId & 0xFF)
            out[q + 1] = UInt8((e.srcId >> 8) & 0xFF)
            out[q + 2] = UInt8(e.infoHash & 0xFF)
            out[q + 3] = UInt8((e.infoHash >> 8) & 0xFF)
        }
        return out
    }

    public static func signalAckFrame(seq: Int, podId: UInt32, op: Int, pairs: [SignalPair]) -> [UInt8] {
        let payload = (try? encodeSignalAck(op: op, pairs: pairs)) ?? []
        return BtrxProtocol.encodeFrame(BtrxProtocol.SIGNAL_ACK, seq: seq, podId: podId, payload: payload)
    }

    /// Always 6 bytes. A 4-byte cfg would clear protect_id; this app never sends one. 0xFFFF means none.
    public static func encodeGattqCfg(on: Bool, minRssi: Int, perMin: Int, flags: Int, protectId: Int = protectNone) -> [UInt8] {
        let id = protectId & 0xFFFF
        return [on ? 1 : 0, UInt8(bitPattern: Int8(truncatingIfNeeded: minRssi)), UInt8(truncatingIfNeeded: perMin),
                UInt8(flags & 0xFF), UInt8(id & 0xFF), UInt8((id >> 8) & 0xFF)]
    }

    public static func gattqCfgFrame(seq: Int, podId: UInt32, on: Bool, minRssi: Int, perMin: Int, flags: Int, protectId: Int = protectNone) -> [UInt8] {
        BtrxProtocol.encodeFrame(BtrxProtocol.GATTQ_CFG, seq: seq, podId: podId,
                                 payload: encodeGattqCfg(on: on, minRssi: minRssi, perMin: perMin, flags: flags, protectId: protectId))
    }

    /// GATTQ_CFG byte 0 = 2: build 0x011E targeted one-shot query of `srcId`. Bytes 4..5 are src_id, not protect_id.
    public static let gattqOnTargeted: UInt8 = 2

    public static func encodeGattqTargeted(srcId: Int, minRssi: Int = 0, flags: Int = 0) -> [UInt8] {
        let id = srcId & 0xFFFF
        return [gattqOnTargeted, UInt8(bitPattern: Int8(truncatingIfNeeded: minRssi)), 0,
                UInt8(flags & 0xFF), UInt8(id & 0xFF), UInt8((id >> 8) & 0xFF)]
    }

    public static func gattqTargetedFrame(seq: Int, podId: UInt32, srcId: Int, minRssi: Int = 0, flags: Int = 0) -> [UInt8] {
        BtrxProtocol.encodeFrame(BtrxProtocol.GATTQ_CFG, seq: seq, podId: podId,
                                 payload: encodeGattqTargeted(srcId: srcId, minRssi: minRssi, flags: flags))
    }

    /// 5 bytes: legacy, protect_id nil. 7 or more: protect_id at offset 5, tail ignored. 6, or shorter than 5, is malformed.
    public static func parseGattqCfgAck(_ p: [UInt8]) throws -> GattqCfg {
        if p.count != gattqAckLen && p.count < gattqAckWithId {
            throw BtrxProtocol.PayloadError(message: "GATTQ_CFG ack length \(p.count)")
        }
        let protect: Int? = p.count >= gattqAckWithId ? BtrxProtocol.u16(p, 5) : nil
        return GattqCfg(on: Int(p[0]), minRssi: BtrxProtocol.i8(p, 1), perMin: Int(p[2]), flags: Int(p[3]), ok: Int(p[4]), protectId: protect)
    }

    /// FNV-1a of addr type and the 6 address bytes, folded, never 0. The pod's hash id.
    public static func podSrcId(macLsbFirst: [UInt8], addrType: Int) -> Int {
        BtrxDetect2Fields.podSrcId(macLsbFirst: macLsbFirst, addrType: addrType)
    }

    public static func devInfoStatusName(_ status: Int) -> String {
        switch status {
        case 0: return "ok"
        case 1: return "partial"
        case 2: return "none"
        case 3: return "connect-failed"
        case 4: return "needs-pairing"
        case 5: return "link-lost"
        case 6: return "not-connectable"
        case 7: return "denylist"
        case 8: return "unknown-src"
        default: return String(status)
        }
    }

    public static func flagNames(_ flags: Int) -> String {
        var names: [String] = []
        if flags & fAttOk != 0 { names.append("ok") }
        if flags & fImuCal != 0 { names.append("cal") }
        if flags & fYawOk != 0 { names.append("yaw") }
        if flags & fYawSettled != 0 { names.append("settled") }
        if flags & fPortSilent != 0 { names.append("port_silent") }
        if flags & fStbdGap != 0 { names.append("stbd_gap") }
        return names.isEmpty ? "none" : names.joined(separator: ",")
    }

    /// Live SIGNAL_ACK split. The documented cap is 51 pairs: that frame, wrapped as a sparse
    /// ToRadio, fits ``BtrxClient/maxToRadioBLE`` with channel omitted (0) and on the pod key
    /// channel (1). 52 pairs may exceed the send cap. The encoder still accepts ``sigMax``.
    public static func maxSignalAckPairs(channel: Int = 1) -> Int {
        let cap = 51
        var best = 0
        for n in 1...cap {
            let pairs = (0..<n).map { SignalPair(srcId: $0 + 1, infoHash: 0) }
            let frame = signalAckFrame(seq: 1, podId: 1, op: opNeed, pairs: pairs)
            if frame.count > BtrxClient.maxSendFrame { break }
            let radio = MeshtasticPhoneAPI.toRadioPacket(to: 1, packetId: 1, portnum: BtrxProtocol.privateAppPort,
                                                         payload: frame, channel: channel, hopLimit: 0)
            if radio.count > BtrxClient.maxToRadioBLE { break }
            if radio.count > MeshtasticPhoneAPI.maxPacket { break }
            best = n
        }
        return best
    }

    public static let sessVersion = 1
    public static let sessOpClear = 0
    public static let sessOpAdd = 1
    public static let sessOpRemove = 2
    public static let sessOpReplace = 3
    public static let sessMaxIds = 100
    public static let sessAckLen = 12
    public static let sessTtlMin = 15
    public static let sessTableMax = 512

    public struct SessionIgnoreAck: Equatable, Sendable {
        public var version: Int, op: Int, batchSeq: Int, ok: Int
        public var applied: Int, skipped: Int, total: Int, crc16: Int, sessGen: Int
    }

    public static func encodeSessionIgnore(op: Int, batchSeq: Int, ttlMin: Int, ids: [Int]) throws -> [UInt8] {
        if ids.count > sessMaxIds { throw BtrxProtocol.PayloadError(message: "SESSION_IGNORE count \(ids.count) > \(sessMaxIds)") }
        if op == sessOpClear && !ids.isEmpty { throw BtrxProtocol.PayloadError(message: "SESSION_IGNORE CLEAR requires count 0") }
        var p = [UInt8](repeating: 0, count: 5 + 2 * ids.count)
        p[0] = UInt8(sessVersion)
        p[1] = UInt8(truncatingIfNeeded: op)
        p[2] = UInt8(truncatingIfNeeded: batchSeq)
        p[3] = UInt8(truncatingIfNeeded: ttlMin)
        p[4] = UInt8(ids.count)
        for i in ids.indices {
            let id = ids[i] & 0xFFFF
            p[5 + 2 * i] = UInt8(id & 0xFF)
            p[6 + 2 * i] = UInt8((id >> 8) & 0xFF)
        }
        return p
    }

    public static func parseSessionIgnoreAck(_ p: [UInt8]) throws -> SessionIgnoreAck {
        if p.count < sessAckLen { throw BtrxProtocol.PayloadError(message: "SESSION_IGNORE_ACK too short (\(p.count) < \(sessAckLen))") }
        func u16(_ i: Int) -> Int { Int(p[i]) | (Int(p[i + 1]) << 8) }
        return SessionIgnoreAck(version: Int(p[0]), op: Int(p[1]), batchSeq: Int(p[2]), ok: Int(p[3]),
                                applied: Int(p[4]), skipped: Int(p[5]), total: u16(6), crc16: u16(8), sessGen: u16(10))
    }

    public static func sessionTableCrc(_ entries: [(Int, [UInt8])]) -> Int {
        if entries.isEmpty { return 0xFFFF }
        let rows = entries.map { type, mac -> [UInt8] in
            var row = [UInt8](repeating: 0, count: 7)
            row[0] = UInt8(truncatingIfNeeded: type)
            for i in 0..<6 { row[1 + i] = i < mac.count ? mac[i] : 0 }
            return row
        }.sorted { a, b in
            for i in 0..<7 where a[i] != b[i] { return a[i] < b[i] }
            return false
        }
        var buf: [UInt8] = []
        buf.reserveCapacity(rows.count * 7)
        for row in rows { buf.append(contentsOf: row) }
        return BtrxProtocol.crc16(buf)
    }

    public static func maxSessionIgnoreIds(channel: Int = 1) -> Int {
        var best = 0
        for n in 0...sessMaxIds {
            let ids = n == 0 ? [Int]() : Array(1...n)
            let frame = BtrxProtocol.sessionIgnoreFrame(seq: 1, podId: 1, op: sessOpAdd, batchSeq: 1, ttlMin: sessTtlMin, ids: ids)
            if frame.count > BtrxClient.maxSendFrame { break }
            let radio = MeshtasticPhoneAPI.toRadioPacket(to: 1, packetId: 1, portnum: BtrxProtocol.privateAppPort,
                                                         payload: frame, channel: channel, hopLimit: 0)
            if radio.count > BtrxClient.maxToRadioBLE { break }
            best = n
        }
        return best
    }
}
