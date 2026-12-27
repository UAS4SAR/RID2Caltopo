import Foundation

/// Targeted per-source Device Information query (Drone Pod build 0x011E, fw-v0.1.9).
/// GATTQ_CFG 0x7A with byte 0 = 2 and src_id in bytes 4..5. The pod answers with one
/// NEW_SIGNAL carrying TLV 0x10 (status 0..8) and then turns gattq off by itself.
/// Pure logic, no clock and no radio: every call takes `nowMs`.
public enum BtrxQueryDetails {
    /// First Drone Pod build that accepts GATTQ_CFG on = 2.
    public static let buildTargeted = 0x011E
    /// No TLV 0x10 for the queried src id within this time ends the query.
    public static let timeoutMs: Int64 = 30_000

    public static let button = "Query Details"
    public static let inFlight = "Querying details from the Drone Pod…"
    public static let notConnected = "Drone Pod is not connected. Details were not queried."
    public static let buildUnknown = "Drone Pod firmware version is not known yet. Try again in a moment."
    public static let already = "A details query is already in progress."
    public static let invalidSrc = "This source has no Drone Pod id yet, so its details cannot be queried."
    public static let timedOut = "No details answer from the Drone Pod. Try again."
    public static let sendFailed = "Could not send the details query to the Drone Pod."

    public static func tooOld(_ build: Int) -> String {
        String(format: "Drone Pod firmware (build 0x%04X) is older than 0x011E. Update the Drone Pod to query details.", build)
    }

    public static func validSrc(_ srcId: Int) -> Bool { srcId >= 1 && srcId <= 0xFFFE }

    /// Why a query cannot start, or nil when it can.
    public static func gate(droneConnected: Bool, droneBuild: Int?, srcId: Int, busy: Bool) -> String? {
        if !droneConnected { return notConnected }
        guard let build = droneBuild else { return buildUnknown }
        if build < buildTargeted { return tooOld(build) }
        if !validSrc(srcId) { return invalidSrc }
        if busy { return already }
        return nil
    }

    /// Plain-English result for TLV 0x10 `status`. `details` is the identity text the answer carried, if any.
    public static func resultText(status: Int, details: String?) -> String {
        let trimmed = details?.trimmingCharacters(in: .whitespaces) ?? ""
        let tail = trimmed.isEmpty ? "" : ": \(trimmed)"
        switch status {
        case 0: return tail.isEmpty ? "Details received." : "Details received\(tail)"
        case 1: return tail.isEmpty ? "Partial details received." : "Partial details received\(tail)"
        case 2: return "The device has no Device Information service."
        case 3: return "The Drone Pod could not connect to the device."
        case 4: return "The device refused the details request."
        case 5: return "The connection to the device was lost or timed out."
        case 6: return "The device is not connectable."
        case 7: return "The Drone Pod does not query this device (denylist)."
        case 8: return "The Drone Pod does not know this source."
        default: return "Details query finished with status \(status)."
        }
    }

    /// "Maker Model, serial S, firmware F" from the DIS strings in the answer, or nil.
    public static func detailsText(manufacturer: String?, model: String?, serial: String?, firmware: String?, hardware: String?) -> String? {
        func clean(_ s: String?) -> String? {
            guard let t = s?.trimmingCharacters(in: .whitespaces), !t.isEmpty else { return nil }
            return t
        }
        var parts: [String] = []
        let head = [clean(manufacturer), clean(model)].compactMap { $0 }.joined(separator: " ")
        if !head.isEmpty { parts.append(head) }
        if let s = clean(serial) { parts.append("serial \(s)") }
        if let s = clean(firmware) { parts.append("firmware \(s)") }
        if let s = clean(hardware) { parts.append("hardware \(s)") }
        return parts.isEmpty ? nil : parts.joined(separator: ", ")
    }

    /// One query in flight.
    public final class Pending {
        public private(set) var srcId: Int?
        private var sentAtMs: Int64 = 0
        public init() {}
        public var busy: Bool { srcId != nil }
        public func start(_ srcId: Int, nowMs: Int64) {
            self.srcId = srcId
            sentAtMs = nowMs
        }
        public func clear() { srcId = nil }
        /// True when `entrySrcId` is the queried source and it carried TLV 0x10.
        public func matches(_ entrySrcId: Int, hasStatus: Bool) -> Bool { srcId != nil && srcId == entrySrcId && hasStatus }
        /// Timeout text once, when the answer is overdue.
        public func expire(nowMs: Int64) -> String? {
            guard srcId != nil, nowMs - sentAtMs >= timeoutMs else { return nil }
            srcId = nil
            return timedOut
        }
    }
}
