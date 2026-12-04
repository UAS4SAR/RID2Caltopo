import Foundation

/// Which Desk Pod this app session may connect to. Pure: no Bluetooth, no storage.
/// The link keeps the approved id and calls these functions; it never picks a Desk Pod itself.
///
/// The Yes lasts until the process ends. It also ends when the user picks None, Forget Desk Pod,
/// Look for Desk Pods (a new choice, even of the same Desk Pod), or a different Desk Pod.
/// Turning the in-app Bluetooth link off does not clear it.
///
/// Identifier, before this tablet has connected (the label can change once, to the node
/// number learned at READY):
/// - Android has the BLE MAC. On these nRF52 boards the Meshtastic node number is the low
///   4 bytes of the BLE address, so the pre-connect id is those 4 bytes (`identifier(mac:)`).
/// - iOS has no MAC. Use the trailing hex of the advertised name when it ends in `_` plus
///   4 to 8 hex digits (zero-padded on the left to 8). Otherwise the first 8 hex digits of
///   the peripheral UUID.
/// After a session reaches READY the learned node number wins on both; it is the same id
/// on every tablet. "Paired" in the card text means connected.
public enum BtrxDeskPodChoice {
    public static let maxRows = 5
    public static let yes = "Yes"
    public static let no = "No"
    public static let none = "None"
    public static let whichTitle = "Pair with which BTRX?"
    public static let lookForDeskPods = "Look for Desk Pods"
    public static let awaitingChoiceDetail = "Waiting for you to choose a Desk Pod."
    public static let declinedDetail = "No Desk Pod chosen. Tap Look for Desk Pods to choose one."

    /// One Desk Pod the scan saw. `address` is what the link connects to (peripheral UUID
    /// string on iOS, BLE address on Android). `learnedNode` is set only after READY here.
    public struct Seen: Equatable, Sendable {
        public var address: String
        public var rssi: Int
        public var advertisedName: String?
        public var learnedNode: UInt32?
        public var lastConnectedMs: Int64?
        public init(address: String, rssi: Int, advertisedName: String? = nil, learnedNode: UInt32? = nil, lastConnectedMs: Int64? = nil) {
            self.address = address
            self.rssi = rssi
            self.advertisedName = advertisedName
            self.learnedNode = learnedNode
            self.lastConnectedMs = lastConnectedMs
        }
    }

    public struct Row: Equatable, Sendable {
        public var address: String
        public var identifier: String
        public var rssi: Int
        public var lastUsed: Bool
        public var text: String
        public init(address: String, identifier: String, rssi: Int, lastUsed: Bool, text: String) {
            self.address = address
            self.identifier = identifier
            self.rssi = rssi
            self.lastUsed = lastUsed
            self.text = text
        }
    }

    /// Snapshot of one scan. `singleLine` is the Yes/No card (exactly one Desk Pod).
    /// Several Desk Pods leave it nil and use ``whichTitle`` plus ``Row/text``.
    public struct Prompt: Equatable, Sendable {
        public var rows: [Row]
        public var singleLine: String?
        public init(rows: [Row], singleLine: String?) {
            self.rows = rows
            self.singleLine = singleLine
        }
    }

    public enum State: Equatable, Sendable {
        case notAsked
        case asking(Prompt)
        case approved(String)
        case declined
    }

    public enum Answer: Equatable, Sendable {
        case yes
        case no
        case pick(String)
    }

    /// `approved == nil` never connects. An approved id connects only to that address.
    public static func mayConnect(approved: String?, address: String) -> Bool {
        guard let approved else { return false }
        return approved == address
    }

    public static func showsLookForDeskPods(_ phase: BtrxDeskPodModel.LinkPhase) -> Bool {
        switch phase {
        case .awaitingChoice, .declined, .scanning, .retryWait: return true
        default: return false
        }
    }

    // MARK: identifier

    public static func hexID(_ node: UInt32) -> String { String(format: "0x%08x", node) }

    /// Last 4 bytes of a BLE MAC, as `0x` plus 8 lowercase hex.
    /// On these nRF52 boards the node number is the low 4 bytes of the BLE address.
    /// Android uses this before the first connection. iOS has no MAC and does not.
    public static func identifier(mac: String) -> String? {
        let hex = mac.lowercased().filter(\.isHexDigit)
        guard hex.count >= 8 else { return nil }
        return "0x" + hex.suffix(8)
    }

    /// Advertised name ending in `_` and 4...8 hex digits, zero-padded to 8. Else nil.
    public static func identifier(advertisedName name: String) -> String? {
        guard let us = name.lastIndex(of: "_") else { return nil }
        let tail = name[name.index(after: us)...]
        guard (4...8).contains(tail.count), tail.allSatisfy(\.isHexDigit) else { return nil }
        return "0x" + String(repeating: "0", count: 8 - tail.count) + tail.lowercased()
    }

    /// First 8 hex digits of the peripheral UUID (dashes ignored).
    public static func identifier(peripheralUUID uuid: String) -> String? {
        let hex = uuid.lowercased().filter(\.isHexDigit)
        guard hex.count >= 8 else { return nil }
        return "0x" + hex.prefix(8)
    }

    /// Learned node number wins. Otherwise the MAC (Android), otherwise the advertised
    /// name, otherwise the peripheral UUID (iOS).
    public static func identifier(learnedNode: UInt32?, mac: String? = nil, advertisedName: String? = nil, peripheralUUID: String? = nil) -> String {
        if let learnedNode { return hexID(learnedNode) }
        if let mac, let id = identifier(mac: mac) { return id }
        if let advertisedName, let id = identifier(advertisedName: advertisedName) { return id }
        if let peripheralUUID, let id = identifier(peripheralUUID: peripheralUUID) { return id }
        return "0x00000000"
    }

    // MARK: labels

    /// `(now - last) / 3_600_000`, one decimal, POSIX `"."`, never negative. Always call the unit "hours".
    public static func hoursText(nowMs: Int64, lastConnectedMs: Int64) -> String {
        let ms = max(Int64(0), nowMs - lastConnectedMs)
        // %.1f, half away from zero. Integer tenths so 131_040_000 ms is "36.4" on every platform.
        let tenths = (ms * 10 + 1_800_000) / 3_600_000
        return "\(tenths / 10).\(tenths % 10)"
    }

    public static func singleLine(identifier: String, lastConnectedMs: Int64?, nowMs: Int64) -> String {
        if let lastConnectedMs {
            return "Pair with BTRX \(identifier) - last paired \(hoursText(nowMs: nowMs, lastConnectedMs: lastConnectedMs)) hours ago"
        }
        return "Pair with BTRX \(identifier) - never paired"
    }

    public static func rowText(identifier: String, rssi: Int, lastUsed: Bool) -> String {
        let line = "\(identifier)  \(rssi) dBm"
        return lastUsed ? line + " (last used)" : line
    }

    /// Strongest RSSI first, ties by identifier ascending, at most ``maxRows``.
    /// Last used: the newest last-connected timestamp among the rows shown; if none have
    /// one, the persisted remembered address when it is in those rows. At most one mark.
    /// A Desk Pod that has never been connected is not marked.
    public static func makePrompt(seen: [Seen], rememberedAddress: String?, nowMs: Int64) -> Prompt {
        let ranked = seen.sorted { a, b in
            if a.rssi != b.rssi { return a.rssi > b.rssi }
            return identifier(of: a) < identifier(of: b)
        }
        let shown = Array(ranked.prefix(maxRows))
        let marked = lastUsedAddress(shown, rememberedAddress: rememberedAddress)
        let rows = shown.map { s -> Row in
            let id = identifier(of: s)
            let last = s.address == marked
            return Row(address: s.address, identifier: id, rssi: s.rssi, lastUsed: last,
                       text: rowText(identifier: id, rssi: s.rssi, lastUsed: last))
        }
        let single = rows.count == 1 ? singleLine(identifier: rows[0].identifier, lastConnectedMs: shown[0].lastConnectedMs, nowMs: nowMs) : nil
        return Prompt(rows: rows, singleLine: single)
    }

    private static func identifier(of s: Seen) -> String {
        identifier(learnedNode: s.learnedNode, advertisedName: s.advertisedName, peripheralUUID: s.address)
    }

    private static func lastUsedAddress(_ shown: [Seen], rememberedAddress: String?) -> String? {
        let stamped = shown.compactMap { s -> (String, Int64)? in
            guard let t = s.lastConnectedMs else { return nil }
            return (s.address, t)
        }
        if let newest = stamped.map(\.1).max() {
            let tied = shown.filter { $0.lastConnectedMs == newest }
            return tied.sorted { a, b in
                if a.rssi != b.rssi { return a.rssi > b.rssi }
                return identifier(of: a) < identifier(of: b)
            }.first?.address
        }
        guard let rememberedAddress, shown.contains(where: { $0.address == rememberedAddress }) else { return nil }
        return rememberedAddress
    }

    // MARK: state machine

    /// First scan that sees a Desk Pod asks once. Later scans do not change an answer,
    /// and do not replace the list already on screen.
    public static func offer(_ state: State, _ prompt: Prompt) -> State {
        guard case .notAsked = state, !prompt.rows.isEmpty else { return state }
        return .asking(prompt)
    }

    public static func answered(_ state: State, _ answer: Answer) -> State {
        guard case .asking(let prompt) = state else { return state }
        switch answer {
        case .no:
            return .declined
        case .yes:
            guard prompt.rows.count == 1 else { return state }
            return .approved(prompt.rows[0].address)
        case .pick(let address):
            guard prompt.rows.contains(where: { $0.address == address }) else { return state }
            return .approved(address)
        }
    }

    /// Look for Desk Pods, Forget Desk Pod, or No/None: a new ask.
    /// The in-app Bluetooth link switch does not call this. Acceptance lasts the process.
    public static func reset(_: State) -> State { .notAsked }

    // MARK: persisted maps (address -> value), one line `address<TAB>value`

    public static func serializeMap(_ map: [String: String]) -> String {
        map.keys.sorted().map { "\($0)\t\(map[$0] ?? "")" }.joined(separator: "\n")
    }

    public static func parseMap(_ raw: String?) -> [String: String] {
        guard let raw else { return [:] }
        var out: [String: String] = [:]
        for line in raw.split(separator: "\n", omittingEmptySubsequences: true) {
            let parts = line.split(separator: "\t", maxSplits: 1, omittingEmptySubsequences: false)
            guard parts.count == 2 else { continue }
            let key = String(parts[0])
            let value = String(parts[1])
            guard !key.isEmpty, !value.isEmpty, !value.contains("\t") else { continue }
            out[key] = value
        }
        return out
    }

    public static func serializeEpochMs(_ map: [String: Int64]) -> String {
        serializeMap(map.mapValues { String($0) })
    }

    /// Missing, blank, and non-numeric values are ignored. A negative stamp is ignored.
    public static func parseEpochMs(_ raw: String?) -> [String: Int64] {
        var out: [String: Int64] = [:]
        for (key, value) in parseMap(raw) {
            guard let n = Int64(value), n >= 0 else { continue }
            out[key] = n
        }
        return out
    }

    public static func forgetEpochMs(_ map: [String: Int64], address: String) -> [String: Int64] {
        var next = map
        next.removeValue(forKey: address)
        return next
    }

    public static func nodeNumber(_ hex: String) -> UInt32? {
        let s = hex.lowercased()
        guard (1...8).contains(s.count), s.allSatisfy(\.isHexDigit), let n = UInt32(s, radix: 16) else { return nil }
        return n
    }
}
