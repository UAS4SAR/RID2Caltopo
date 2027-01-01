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
}
