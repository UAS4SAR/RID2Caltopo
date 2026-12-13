import Foundation

/// Name, TX power, appearance and 16-bit service data from one advertiser.
/// No address is stored. Service data is kept and not shown.
public struct BtrxDeviceInfo: Sendable, Equatable {
    public struct ServiceData: Sendable, Equatable {
        public let uuid16: Int
        public let data: [UInt8]
        public init(uuid16: Int, data: [UInt8]) {
            self.uuid16 = uuid16; self.data = data
        }
    }

    public var name: String?
    public var nameShortened: Bool
    public var txPower: Int?
    public var appearance: Int?
    public var serviceData: [ServiceData]
    public var updatedMs: Int64
    /// DETECT2 RSSI, dBm. Nil means this entry has no sample. Not shown; STEER still feeds the panel.
    public var rssiPortDbm: Int?
    public var rssiStbdDbm: Int?
    public var peakRssiDbm: Int?
    /// hits_port + hits_stbd from the DETECT2 record. Nil until a record sets it.
    public var hits: Int?
    /// Store clock when a digest or full record for this src id last arrived.
    public var seenMs: Int64
    /// Optional Device Information strings. Empty until a future pod query fills them. Omitted in the UI when empty.
    public var manufacturerName: String?
    public var modelNumber: String?
    public var serialNumber: String?
    public var firmwareRevision: String?
    public var hardwareRevision: String?
    public var uuid16: [Int]
    public var uuid32: [Int64]
    public var uuid128: [String]
    public var manufacturers: [Manufacturer]

    public struct Manufacturer: Sendable, Equatable {
        public var companyId: Int
        public var continuityType: Int?
        public var continuityLen: Int
        public init(companyId: Int, continuityType: Int?, continuityLen: Int) {
            self.companyId = companyId
            self.continuityType = continuityType
            self.continuityLen = continuityLen
        }
    }

    public init(name: String?, nameShortened: Bool, txPower: Int?, appearance: Int?, serviceData: [ServiceData], updatedMs: Int64,
                rssiPortDbm: Int? = nil, rssiStbdDbm: Int? = nil, peakRssiDbm: Int? = nil, hits: Int? = nil, seenMs: Int64 = 0,
                manufacturerName: String? = nil, modelNumber: String? = nil, serialNumber: String? = nil,
                firmwareRevision: String? = nil, hardwareRevision: String? = nil,
                uuid16: [Int] = [], uuid32: [Int64] = [], uuid128: [String] = [], manufacturers: [Manufacturer] = []) {
        self.name = name; self.nameShortened = nameShortened; self.txPower = txPower
        self.appearance = appearance; self.serviceData = serviceData; self.updatedMs = updatedMs
        self.rssiPortDbm = rssiPortDbm; self.rssiStbdDbm = rssiStbdDbm; self.peakRssiDbm = peakRssiDbm
        self.hits = hits; self.seenMs = seenMs
        self.manufacturerName = manufacturerName; self.modelNumber = modelNumber; self.serialNumber = serialNumber
        self.firmwareRevision = firmwareRevision; self.hardwareRevision = hardwareRevision
        self.uuid16 = uuid16; self.uuid32 = uuid32; self.uuid128 = uuid128; self.manufacturers = manufacturers
    }
}

/// Walks advertising and scan-response AD structures. A structure that runs past its
/// buffer, or a length of zero, ends that buffer. The other buffer is still walked.
public enum BtrxDeviceInfoParser {
    public static let maxServiceData = 4
    public static let maxServiceBytes = 24

    public static func parse(adv: [UInt8], rsp: [UInt8]) -> BtrxDeviceInfo {
        var found = Found()
        walk(adv, into: &found, response: false)
        walk(rsp, into: &found, response: true)
        let name: String?
        let shortened: Bool
        if let n = found.completeAdv.first ?? found.completeRsp.first {
            name = n; shortened = false
        } else if let n = found.shortAdv.first ?? found.shortRsp.first {
            name = n; shortened = true
        } else {
            name = nil; shortened = false
        }
        var uuid16: [Int] = []
        for u in found.uuid16 where !uuid16.contains(u) { uuid16.append(u) }
        return BtrxDeviceInfo(name: name, nameShortened: shortened, txPower: found.tx, appearance: found.appearance,
                              serviceData: found.service, updatedMs: 0, uuid16: uuid16, uuid32: found.uuid32,
                              uuid128: found.uuid128, manufacturers: found.manufacturers)
    }

    private struct Found {
        var completeAdv: [String] = []
        var completeRsp: [String] = []
        var shortAdv: [String] = []
        var shortRsp: [String] = []
        var tx: Int?
        var appearance: Int?
        var service: [BtrxDeviceInfo.ServiceData] = []
        var uuid16: [Int] = []
        var uuid32: [Int64] = []
        var uuid128: [String] = []
        var manufacturers: [BtrxDeviceInfo.Manufacturer] = []
    }

    private static func walk(_ buf: [UInt8], into found: inout Found, response: Bool) {
        var i = 0
        while i < buf.count {
            let len = Int(buf[i])
            if len == 0 { break }
            if i + 1 + len > buf.count { break }
            let type = buf[i + 1]
            let data = Array(buf[(i + 2)..<(i + 1 + len)])
            switch type {
            case 0x09:
                if let name = cleanName(data) {
                    if response { found.completeRsp.append(name) } else { found.completeAdv.append(name) }
                }
            case 0x08:
                if let name = cleanName(data) {
                    if response { found.shortRsp.append(name) } else { found.shortAdv.append(name) }
                }
            case 0x0A where found.tx == nil && !data.isEmpty:
                found.tx = Int(Int8(bitPattern: data[0]))
            case 0x19 where found.appearance == nil && data.count >= 2:
                found.appearance = Int(data[0]) | (Int(data[1]) << 8)
            case 0x02, 0x03:
                var n = 0
                while n + 1 < data.count {
                    found.uuid16.append(Int(data[n]) | (Int(data[n + 1]) << 8))
                    n += 2
                }
            case 0x04, 0x05:
                var n = 0
                while n + 3 < data.count {
                    var v: Int64 = 0
                    for k in 0..<4 { v |= Int64(data[n + k]) << (8 * k) }
                    found.uuid32.append(v)
                    n += 4
                }
            case 0x06, 0x07:
                var n = 0
                while n + 15 < data.count {
                    found.uuid128.append(data[n..<(n + 16)].map { String(format: "%02X", $0) }.joined())
                    n += 16
                }
            case 0x16 where data.count >= 2:
                let uuid = Int(data[0]) | (Int(data[1]) << 8)
                found.uuid16.append(uuid)
                if found.service.count < maxServiceData {
                    let payload = Array(data.dropFirst(2).prefix(maxServiceBytes))
                    found.service.append(BtrxDeviceInfo.ServiceData(uuid16: uuid, data: payload))
                }
            case 0x20 where data.count >= 4:
                var v: Int64 = 0
                for k in 0..<4 { v |= Int64(data[k]) << (8 * k) }
                found.uuid32.append(v)
            case 0x21 where data.count >= 16:
                found.uuid128.append(data.prefix(16).map { String(format: "%02X", $0) }.joined())
            case 0xFF where data.count >= 2:
                let company = Int(data[0]) | (Int(data[1]) << 8)
                let payload = data.count - 2
                let continuity = company == 0x004C && payload >= 1 ? Int(data[2]) : nil
                found.manufacturers.append(BtrxDeviceInfo.Manufacturer(companyId: company, continuityType: continuity, continuityLen: payload))
            default:
                break
            }
            i += 1 + len
        }
    }

    /// Strict UTF-8, then drop controls, then trim. Empty is no name.
    private static func cleanName(_ data: [UInt8]) -> String? {
        guard let s = String(bytes: data, encoding: .utf8) else { return nil }
        let kept = s.unicodeScalars.filter { $0.value >= 0x20 && $0.value != 0x7F }
        let trimmed = String(String.UnicodeScalarView(kept)).trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? nil : trimmed
    }
}

/// The one-line device row and the one-time name log. Service data is not shown.
public enum BtrxDeviceInfoText {
    /// Category base (`value >> 6`, shifted back) to the Bluetooth SIG name. Unknown categories
    /// print the raw value only.
    public static let appearanceCategories: [Int: String] = [
        0x0040: "phone", 0x0080: "computer", 0x00C0: "watch", 0x0100: "clock",
        0x0140: "display", 0x0180: "remote control", 0x01C0: "eye glasses", 0x0200: "tag",
        0x0240: "keyring", 0x0280: "media player", 0x0340: "heart rate sensor",
        0x03C0: "HID", 0x0480: "cycling",
    ]

    public static func line(_ info: BtrxDeviceInfo) -> String? {
        var parts: [String] = []
        if let name = info.name {
            parts.append("Name: \(name)" + (info.nameShortened ? "…" : ""))
        }
        if let tx = info.txPower { parts.append("TX power: \(tx) dBm") }
        if let appearance = info.appearance { parts.append(appearanceText(appearance)) }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    /// `BTRX name: src=<id> name="…" tx=<n> appearance=0xNNNN`, omitting whatever is absent.
    public static func logLine(srcId: Int, info: BtrxDeviceInfo) -> String {
        var parts = ["src=\(srcId)"]
        if let name = info.name { parts.append("name=\"\(name)\"") }
        if let tx = info.txPower { parts.append("tx=\(tx)") }
        if let appearance = info.appearance { parts.append(String(format: "appearance=0x%04X", appearance & 0xFFFF)) }
        return "BTRX name: " + parts.joined(separator: " ")
    }

    public static func appearance(_ value: Int) -> String { appearanceText(value) }

    private static func appearanceText(_ value: Int) -> String {
        let hex = String(format: "%04X", value & 0xFFFF)
        let category = (value >> 6) << 6
        if let name = appearanceCategories[category] { return "Appearance: \(name) (0x\(hex))" }
        return "Appearance: 0x\(hex)"
    }
}

/// In memory only, at most 256 src ids. The least recently updated is dropped.
/// Never written to disk or replay. Cleared with the DETECT2 cache.
/// A full record fills the fields it carries. A digest, through ``updateSignal``, fills signal
/// fields only. A field left out of an update keeps its last value.
public final class BtrxDeviceInfoStore {
    public static let cap = 256

    private let lock = NSLock()
    private var entries: [Int: BtrxDeviceInfo] = [:]

    public init() {}

    /// 127 and -128 are the DETECT2 "no sample" sentinels. Anything else is a dBm reading.
    public static func rssiDbm(_ raw: Int) -> Int? {
        if raw == 127 || raw == BtrxProtocol.RSSI_NOT_HEARD { return nil }
        return raw
    }

    /// True when the stored name string is new or changed. No stored name takes the incoming name.
    /// A complete incoming name always replaces the stored name, and that change is the one-time
    /// log. A shortened name does not replace a complete one. When both are shortened, the incoming
    /// name replaces only if it has more UTF-8 bytes. A missing name does not clear the stored one.
    /// A first sighting with no name is false.
    @discardableResult
    public func update(srcId: Int, info: BtrxDeviceInfo, nowMs: Int64) -> Bool {
        lock.lock(); defer { lock.unlock() }
        var next = entries[srcId] ?? Self.empty(nowMs)
        let previousName = next.name
        if let name = info.name,
           Self.acceptName(stored: next.name, storedShort: next.nameShortened, incoming: name, incomingShort: info.nameShortened) {
            next.name = name
            next.nameShortened = info.nameShortened
        }
        if let tx = info.txPower { next.txPower = tx }
        if let appearance = info.appearance { next.appearance = appearance }
        if !info.serviceData.isEmpty { next.serviceData = info.serviceData }
        if let v = Self.kept(info.manufacturerName) { next.manufacturerName = v }
        if let v = Self.kept(info.modelNumber) { next.modelNumber = v }
        if let v = Self.kept(info.serialNumber) { next.serialNumber = v }
        if let v = Self.kept(info.firmwareRevision) { next.firmwareRevision = v }
        if let v = Self.kept(info.hardwareRevision) { next.hardwareRevision = v }
        if !info.uuid16.isEmpty { next.uuid16 = info.uuid16 }
        if !info.uuid32.isEmpty { next.uuid32 = info.uuid32 }
        if !info.uuid128.isEmpty { next.uuid128 = info.uuid128 }
        if !info.manufacturers.isEmpty { next.manufacturers = info.manufacturers }
        Self.mergeSignal(&next, rssiPortDbm: info.rssiPortDbm, rssiStbdDbm: info.rssiStbdDbm,
                         peakRssiDbm: info.peakRssiDbm, hits: info.hits)
        next.updatedMs = nowMs
        next.seenMs = nowMs
        entries[srcId] = next
        evictLocked()
        return next.name != previousName
    }

    /// Digest, or the signal half of a full record. Nil RSSI or hits means that sample was absent
    /// (a sentinel, or not carried) and the last value stays. Does not touch name, TX power,
    /// appearance or service data. An unknown src id gets a signal-only row.
    public func updateSignal(srcId: Int, rssiPortDbm: Int?, rssiStbdDbm: Int?, peakRssiDbm: Int?, hits: Int?, nowMs: Int64, live: Bool = true) {
        if !live { return }
        lock.lock(); defer { lock.unlock() }
        let previous = entries[srcId]?.seenMs ?? 0
        let heard = BtrxFreshness.nextLastHeardHostMs(previousHostMs: previous, hostNowMs: nowMs, backlog: false)
        var next = entries[srcId] ?? Self.empty(heard)
        Self.mergeSignal(&next, rssiPortDbm: rssiPortDbm, rssiStbdDbm: rssiStbdDbm, peakRssiDbm: peakRssiDbm, hits: hits)
        next.updatedMs = heard
        next.seenMs = heard
        entries[srcId] = next
        evictLocked()
    }

    /// Per field, the entry updated most recently that has that field. Nil when none of the ids are stored.
    public func lookup(srcIds: [Int]) -> BtrxDeviceInfo? {
        if srcIds.isEmpty { return nil }
        lock.lock(); defer { lock.unlock() }
        let found = srcIds.compactMap { entries[$0] }
        if found.isEmpty { return nil }
        func newest(_ has: (BtrxDeviceInfo) -> Bool) -> BtrxDeviceInfo? {
            found.filter(has).max { $0.updatedMs < $1.updatedMs }
        }
        let nameEntry = newest { $0.name != nil }
        let txEntry = newest { $0.txPower != nil }
        let appearanceEntry = newest { $0.appearance != nil }
        let serviceEntry = newest { !$0.serviceData.isEmpty }
        let portEntry = newest { $0.rssiPortDbm != nil }
        let stbdEntry = newest { $0.rssiStbdDbm != nil }
        let peakEntry = newest { $0.peakRssiDbm != nil }
        let hitsEntry = newest { $0.hits != nil }
        let manufacturer = newest { Self.kept($0.manufacturerName) != nil }
        let model = newest { Self.kept($0.modelNumber) != nil }
        let serial = newest { Self.kept($0.serialNumber) != nil }
        let firmware = newest { Self.kept($0.firmwareRevision) != nil }
        let hardware = newest { Self.kept($0.hardwareRevision) != nil }
        return BtrxDeviceInfo(name: nameEntry?.name, nameShortened: nameEntry?.nameShortened ?? false,
                              txPower: txEntry?.txPower, appearance: appearanceEntry?.appearance,
                              serviceData: serviceEntry?.serviceData ?? [],
                              updatedMs: found.map(\.updatedMs).max() ?? 0,
                              rssiPortDbm: portEntry?.rssiPortDbm, rssiStbdDbm: stbdEntry?.rssiStbdDbm,
                              peakRssiDbm: peakEntry?.peakRssiDbm, hits: hitsEntry?.hits,
                              seenMs: found.map(\.seenMs).max() ?? 0,
                              manufacturerName: manufacturer?.manufacturerName, modelNumber: model?.modelNumber,
                              serialNumber: serial?.serialNumber, firmwareRevision: firmware?.firmwareRevision,
                              hardwareRevision: hardware?.hardwareRevision)
    }

    /// src_id was reused for a different address. The stored row belonged to the old device.
    public func drop(srcId: Int) { lock.lock(); entries.removeValue(forKey: srcId); lock.unlock() }

    public func clear() {
        lock.lock(); defer { lock.unlock() }
        entries.removeAll()
    }

    /// One stored src: advertised name, GATT text, and the last DETECT2 / SRC_REPORT signal.
    public struct Known: Sendable {
        public let srcId: Int
        public let info: BtrxDeviceInfo
        public init(srcId: Int, info: BtrxDeviceInfo) { self.srcId = srcId; self.info = info }
    }

    /// Every src this store has seen. Copy; the caller does not hold the store lock.
    public func known() -> [Known] {
        lock.lock(); defer { lock.unlock() }
        return entries.map { Known(srcId: $0.key, info: $0.value) }
    }

    private static func kept(_ text: String?) -> String? {
        guard let trimmed = text?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else { return nil }
        return trimmed
    }

    private static func empty(_ nowMs: Int64) -> BtrxDeviceInfo {
        BtrxDeviceInfo(name: nil, nameShortened: false, txPower: nil, appearance: nil, serviceData: [], updatedMs: nowMs)
    }

    /// No stored name takes the incoming name. A complete incoming name always replaces the stored
    /// name. A shortened incoming name keeps a stored complete name. When both are shortened, the
    /// incoming name replaces only if it has more UTF-8 bytes.
    private static func acceptName(stored: String?, storedShort: Bool, incoming: String, incomingShort: Bool) -> Bool {
        guard let stored else { return true }
        if !incomingShort { return true }
        if !storedShort { return false }
        return incoming.utf8.count > stored.utf8.count
    }

    private static func mergeSignal(_ row: inout BtrxDeviceInfo, rssiPortDbm: Int?, rssiStbdDbm: Int?, peakRssiDbm: Int?, hits: Int?) {
        if let rssiPortDbm { row.rssiPortDbm = rssiPortDbm }
        if let rssiStbdDbm { row.rssiStbdDbm = rssiStbdDbm }
        if let peakRssiDbm { row.peakRssiDbm = peakRssiDbm }
        if let hits { row.hits = hits }
    }

    private func evictLocked() {
        while entries.count > Self.cap {
            guard let oldest = entries.min(by: {
                $0.value.updatedMs != $1.value.updatedMs ? $0.value.updatedMs < $1.value.updatedMs : $0.key < $1.key
            }) else { break }
            entries.removeValue(forKey: oldest.key)
        }
    }

    /// The source's own src id, plus every src id in the snapshot that shares its non-zero logical id
    /// (a rotation: the device and its tentative or superseded partners).
    public static func srcIds(for source: BtrxBearingSource, among sources: [BtrxBearingSource]) -> [Int] {
        var ids: [Int] = []
        func add(_ id: Int) {
            if id != 0 && !ids.contains(id) { ids.append(id) }
        }
        add(source.srcId)
        if source.logicalId != 0 {
            for s in sources where s.logicalId == source.logicalId { add(s.srcId) }
        }
        return ids
    }
}
