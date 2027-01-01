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

    public static func pinpointArrow(_ delta: Double?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.pinpointArrow(delta: delta)
        #else
        return nil
        #endif
    }

    public static func pinpointBars(_ best: Double?) -> Int? {
        #if canImport(R2CCoreFFI)
        return Int(R2CCoreFFI.pinpointBars(best: best))
        #else
        return nil
        #endif
    }

    public static func steeringDeltaDb(rssiPort: Int, rssiStbd: Int, rollCorrection: Bool, imuOk: Bool, rollX2: Int) -> Double? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.steeringDeltaDb(rssiPort: Int32(rssiPort), rssiStbd: Int32(rssiStbd), rollCorrection: rollCorrection, imuOk: imuOk, rollX2: Int32(rollX2))
        #else
        return nil
        #endif
    }

    public static func steeringLengthFor(_ sumDbm: Double) -> Double? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.steeringLengthFor(sumDbm: sumDbm)
        #else
        return nil
        #endif
    }

    public static func imuCanStart(busy: Bool, compassBlocks: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.imuCanStart(busy: busy, compassBlocks: compassBlocks)
        #else
        return nil
        #endif
    }

    public static func imuCanStartStarboard(busy: Bool, compassBlocks: Bool, stbdReady: Bool, failedWithLevel: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.imuCanStartStarboard(busy: busy, compassBlocks: compassBlocks, stbdReady: stbdReady, failedWithLevel: failedWithLevel)
        #else
        return nil
        #endif
    }

    public static func otaOrderedNodes(_ nodes: [UInt8]) -> [UInt8]? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.otaOrderedNodes(nodes: nodes)
        #else
        return nil
        #endif
    }

    public static func otaStarboardBlocked(nodes: [UInt8], portBuild: UInt16?, bundled: UInt16) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.otaStarboardBlocked(nodes: nodes, portBuild: portBuild, bundled: bundled)
        #else
        return nil
        #endif
    }

    public static func coverageGate(enabled: Bool, hasSei: Bool, lat: Double, lon: Double, heading: Double, pitch: Double, hfov: Double, agl: Double?, pitchGate: Double) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.coverageGate(enabled: enabled, hasSei: hasSei, lat: lat, lon: lon, heading: heading, pitch: pitch, hfov: hfov, agl: agl, pitchGate: pitchGate)
        #else
        return nil
        #endif
    }

    public static func coverageCellIndex(lat: Double, lon: Double, originLat: Double, originLon: Double, cellM: Double) -> (Int, Int)? {
        #if canImport(R2CCoreFFI)
        let c = R2CCoreFFI.coverageCellIndex(lat: lat, lon: lon, originLat: originLat, originLon: originLon, cellM: cellM)
        return (Int(c.ix), Int(c.iy))
        #else
        return nil
        #endif
    }

    public static func coveragePixelsPerFoot(slantM: Double, hfovDeg: Double, imageWidthPx: Double) -> Double? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.coveragePixelsPerFoot(slantM: slantM, hfovDeg: hfovDeg, imageWidthPx: imageWidthPx)
        #else
        return nil
        #endif
    }

    public static func coverageChooseCellPx(gridW: Int, gridH: Int, maxDim: Int) -> Int? {
        #if canImport(R2CCoreFFI)
        return Int(R2CCoreFFI.coverageChooseCellPx(gridW: Int32(gridW), gridH: Int32(gridH), maxDim: Int32(maxDim)))
        #else
        return nil
        #endif
    }

    public static func coverageClampViewDepth(_ depth: Double) -> Double? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.coverageClampViewDepth(depth: depth)
        #else
        return nil
        #endif
    }

    public static func coverageSectorForHeading(_ heading: Double) -> Int? {
        #if canImport(R2CCoreFFI)
        return Int(R2CCoreFFI.coverageSectorForHeading(heading: heading))
        #else
        return nil
        #endif
    }

    public static func readinessEvaluate(deskReady: Bool, paired: Bool, pairedAgeMs: Int64, droneBuild: UInt16?, deskBuild: UInt16?, steerAgeS: Float?, healthImuOk: Bool?, healthImuMissing: Bool, droneHealthAgeS: Float?) -> ReadinessOut? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.readinessEvaluate(deskReady: deskReady, paired: paired, pairedAgeMs: pairedAgeMs, droneBuild: droneBuild, deskBuild: deskBuild, steerAgeS: steerAgeS, healthImuOk: healthImuOk, healthImuMissing: healthImuMissing, droneHealthAgeS: droneHealthAgeS)
        #else
        return nil
        #endif
    }
}
