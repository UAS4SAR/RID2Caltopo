import Foundation

/// Device category from data the source actually has. Appearance wins, then
/// hearing-aid service UUIDs. "unknown" when none of that is present. The
/// published engine class is not used: it is the engine's derived class
/// (UUIDs and Continuity, pod class only as a fallback), not a raw pod
/// classification. Never guessed from a Samsung 0x42 byte alone.
public enum BtrxCategory {
    public static let phone = "phone"
    public static let tablet = "tablet"
    public static let watch = "watch"
    public static let hearing = "hearing aid"
    public static let ear = "earphones/headset"
    public static let other = "other"
    public static let unknown = "unknown"
    public static let uuidHearingAccess = 0x1854
    public static let uuidAsha = 0xFDF0

    private static let otherAppearance: Set<Int> = [
        0x0080, 0x0100, 0x0140, 0x0180, 0x01C0, 0x0200, 0x0240, 0x0280, 0x0340, 0x03C0, 0x0480, 0x0940,
    ]

    public static func of(appearance: Int?, uuids: Set<Int>, devClass: Int) -> String {
        if let appearance, let named = fromAppearance(appearance) { return named }
        if uuids.contains(uuidHearingAccess) || uuids.contains(uuidAsha) { return hearing }
        return unknown
    }

    public static func head(companyId: Int, category: String) -> String? {
        if category == unknown { return nil }
        guard let maker = BtrxMakers.named(companyId) else { return category }
        return "\(maker) \(category)"
    }

    /// Visible make/model label. A known category omits the category word (the icon carries it).
    /// Unknown stays `displayName`. Logs use `logLabel`, which still includes the category word.
    public static func label(_ source: BtrxBearingSource, info: BtrxDeviceInfo?) -> String {
        let company = companyOf(source)
        let cat = of(appearance: info?.appearance, uuids: uuids(info), devClass: source.devClass)
        if cat == unknown { return source.displayName }
        let tail = modelSuffix(source)
        guard let maker = BtrxMakers.named(company) else { return tail }
        return "\(maker)/\(tail)"
    }

    /// `<maker> <category>/<model>` for logs and the stamped short label. Unknown stays `displayName`.
    public static func logLabel(_ source: BtrxBearingSource, info: BtrxDeviceInfo?) -> String {
        let company = companyOf(source)
        let cat = of(appearance: info?.appearance, uuids: uuids(info), devClass: source.devClass)
        guard let head = head(companyId: company, category: cat) else { return source.displayName }
        return "\(head)/\(modelSuffix(source))"
    }

    private static func companyOf(_ source: BtrxBearingSource) -> Int {
        source.companyId != 0 ? source.companyId : source.make
    }

    /// Model / source-id tail from `BtrxIdentText.formatName`: `0x10-1~`, `#0010`, never a maker.
    public static func modelSuffix(_ source: BtrxBearingSource) -> String {
        let modelPart: String
        switch source.modelKind {
        case BtrxIdentText.modelService:
            modelPart = String(format: "0x%04X", source.model & 0xFFFF)
        case BtrxIdentText.modelMfgType:
            modelPart = String(format: "0x%02X", source.model & 0xFF)
        default:
            modelPart = source.srcId != 0 ? String(format: "#%04X", source.srcId & 0xFFFF) : "?"
        }
        let inst = source.instance > 0 ? "-\(source.instance)" : ""
        let tilde = source.linkState == BtrxIdentText.linkTentative ? "~" : ""
        return "\(modelPart)\(inst)\(tilde)"
    }

    public static func uuids(_ info: BtrxDeviceInfo?) -> Set<Int> {
        guard let info else { return [] }
        var out = Set(info.uuid16)
        for item in info.serviceData where item.uuid16 != 0 { out.insert(item.uuid16) }
        out.remove(0)
        return out
    }

    public static func fromAppearance(_ value: Int) -> String? {
        let v = value & 0xFFFF
        if (0x0040...0x007F).contains(v) { return phone }
        if v == 0x00C0 || v == 0x00C1 { return watch }
        if (0x0F40...0x0F7F).contains(v) { return hearing }
        if v == 0x0941 || v == 0x0942 || v == 0x0943 { return ear }
        let base = (v >> 6) << 6
        if v == 0x0940 || otherAppearance.contains(base) { return other }
        return nil
    }
}
