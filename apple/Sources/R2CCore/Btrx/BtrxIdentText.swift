import Foundation

/// Pure Swift make/model display names (ABI 4). Matches `btrx_bearing_format_name` and
/// Android's `BtrxIdentText` so unit tests run without calling into C. Never includes an
/// address or address hash.
public enum BtrxIdentText {
    public static let modelNone = 0
    public static let modelService = 1
    public static let modelMfgType = 2

    public static let linkNone = 0
    public static let linkTentative = 1
    public static let linkSuperseded = 2

    public static func formatName(make: Int, modelKind: Int, model: Int, instance: Int,
                                  tentative: Bool, makeName: String? = nil) -> String {
        let makePart: String
        if make == 0 { makePart = "?" }
        else if let makeName, !makeName.isEmpty { makePart = makeName }
        else { makePart = String(format: "0x%04X", make & 0xFFFF) }
        let modelPart: String
        switch modelKind {
        case modelService: modelPart = String(format: "0x%04X", model & 0xFFFF)
        case modelMfgType: modelPart = String(format: "0x%02X", model & 0xFF)
        default: modelPart = "?"
        }
        let inst = instance > 0 ? "-\(instance)" : ""
        let tilde = tentative ? "~" : ""
        return "\(makePart)/\(modelPart)\(inst)\(tilde)"
    }

    public static func addrTypeName(_ addrType: Int) -> String {
        switch addrType {
        case 0: return "public (0)"
        case 1: return "random static (1)"
        case 2: return "random (2)"
        case 3: return "non-resolvable (3)"
        default: return "?"
        }
    }

    public static func modelDesc(modelKind: Int, model: Int) -> String {
        switch modelKind {
        case modelService: return String(format: "svc 0x%04X", model & 0xFFFF)
        case modelMfgType: return String(format: "mfg 0x%02X", model & 0xFF)
        default: return "?"
        }
    }
}
