import Foundation
#if canImport(R2CCoreFFI)
import R2CCoreFFI
#endif

/// Thin wrapper around the UniFFI shared core. Flag-off shipping never requires the library.
public enum R2cNative {
    public static func ping(_ nonce: String) -> String? {
        #if canImport(R2CCoreFFI)
        return r2cPing(nonce: nonce)
        #else
        return nil
        #endif
    }

    public static func fitProvisional(srcId: UInt32, rays: [FitRay], apexLat: Double?, apexLon: Double?, nowMs: Int64, focused: Bool) -> ProvisionalEllipse? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.fitProvisional(srcId: srcId, rays: rays, apexLat: apexLat, apexLon: apexLon, nowMs: nowMs, focused: focused)
        #else
        return nil
        #endif
    }

    public static func isDroneFeature(hasR2cProp: Bool, folderId: String, folderTitle: String, ownFolderId: String?) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.isDroneFeature(hasR2cProp: hasR2cProp, folderId: folderId, folderTitle: folderTitle, ownFolderId: ownFolderId)
        #else
        return nil
        #endif
    }

    public static func fuseWinner(srcId: UInt32, rays: [FitRay], nowMs: Int64) -> ProvisionalEllipse? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.fuseWinner(srcId: srcId, rays: rays, nowMs: nowMs)
        #else
        return nil
        #endif
    }

    public static func estimateDisplayAllows(plusMinus2sM: Double, previouslyShown: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.estimateDisplayAllows(plusMinus2sM: plusMinus2sM, previouslyShown: previouslyShown)
        #else
        return nil
        #endif
    }

    public static func btrxCrc16(_ data: [UInt8]) -> Int? {
        #if canImport(R2CCoreFFI)
        return Int(R2CCoreFFI.btrxCrc16(data: Data(data)))
        #else
        return nil
        #endif
    }

    public static func btrxEncodeFrame(type: Int, seq: Int, podId: UInt32, flags: Int, payload: [UInt8]) -> [UInt8]? {
        #if canImport(R2CCoreFFI)
        guard let encoded = R2CCoreFFI.btrxEncodeFrame(msgType: UInt8(truncatingIfNeeded: type), seq: UInt8(truncatingIfNeeded: seq), podId: podId, flags: UInt8(truncatingIfNeeded: flags), payload: Data(payload)) else { return nil }
        return Array(encoded)
        #else
        return nil
        #endif
    }

    public static func btrxDecodeFrame(_ buf: [UInt8]) -> DecodedFrame? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.btrxDecodeFrame(buf: Data(buf))
        #else
        return nil
        #endif
    }

    public static func displayPresence(ageS: Float) -> Float? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.displayPresence(ageS: ageS)
        #else
        return nil
        #endif
    }

    public static func searchEllipseStyle(thin: Bool, faint: Bool, dim: Bool, ageS: Float) -> EllipseStyle? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.searchEllipseStyle(thin: thin, faint: faint, dim: dim, ageS: ageS)
        #else
        return nil
        #endif
    }

    public static func muteLimitForBuild(_ buildHash: Int?) -> Int? {
        #if canImport(R2CCoreFFI)
        return Int(R2CCoreFFI.muteLimitForBuild(buildHash: buildHash.map { UInt16(truncatingIfNeeded: $0) }))
        #else
        return nil
        #endif
    }

    public static func muteDesired(sources: [MuteSource], limit: Int) -> MuteDesired? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.muteDesired(sources: sources, limit: UInt32(limit))
        #else
        return nil
        #endif
    }

    public static func deskAcceptPodTraffic(backlog: Bool, pairedNode: UInt32?, pairedPodId: UInt32, fromNode: UInt32, framePodId: UInt32) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.deskAcceptPodTraffic(backlog: backlog, pairedNode: pairedNode, pairedPodId: pairedPodId, fromNode: fromNode, framePodId: framePodId)
        #else
        return nil
        #endif
    }

    public static func deskFromDesk(localNode: UInt32?, fromNode: UInt32) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.deskFromDesk(localNode: localNode, fromNode: fromNode)
        #else
        return nil
        #endif
    }

    public static func deskPairedQuiet(nowMs: Int64, lastPairedHeardMs: Int64, quietWatchSinceMs: Int64) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.deskPairedQuiet(nowMs: nowMs, lastPairedHeardMs: lastPairedHeardMs, quietWatchSinceMs: quietWatchSinceMs)
        #else
        return nil
        #endif
    }

    public static func newSessionIgnore() -> R2cSessionIgnore? {
        #if canImport(R2CCoreFFI)
        return R2cSessionIgnore()
        #else
        return nil
        #endif
    }
}
