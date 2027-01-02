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

    public static func coverageLonToMercX(_ lonDeg: Double) -> Double? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.coverageLonToMercX(lonDeg: lonDeg)
        #else
        return nil
        #endif
    }

    public static func coverageLatToMercY(_ latDeg: Double) -> Double? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.coverageLatToMercY(latDeg: latDeg)
        #else
        return nil
        #endif
    }

    public static func coverageCellShade(visiblePpf: Double, irPpf: Double, requiredPpf: Double, requiredIrPpf: Double, minDwellSeconds: Double, bidirectional: Bool, bidirectionalCovered: Bool, passes: [(Double, Double?)]) -> (shaded: Bool, ratio: Double, r: UInt8, g: UInt8, b: UInt8, a: UInt8)? {
        #if canImport(R2CCoreFFI)
        let shade = R2CCoreFFI.coverageCellShade(visiblePpf: visiblePpf, irPpf: irPpf, requiredPpf: requiredPpf, requiredIrPpf: requiredIrPpf, minDwellSeconds: minDwellSeconds, bidirectional: bidirectional, bidirectionalCovered: bidirectionalCovered, passes: passes.map { CoveragePass(pxPerFoot: $0.0, dwellMs: $0.1) })
        return (shade.shaded, shade.ratio, shade.r, shade.g, shade.b, shade.a)
        #else
        return nil
        #endif
    }

    public static func coverageTiffDescription(drones: [String], pilots: [String], startStamp: String, finishStamp: String, cellSize: String, cellCount: Int, pitchGate: Double, sensorTarget: String, bidirectional: Bool, minDwellSeconds: Double) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.coverageTiffDescription(drones: drones, pilots: pilots, startStamp: startStamp, finishStamp: finishStamp, cellSize: cellSize, cellCount: Int32(cellCount), pitchGate: pitchGate, sensorTarget: sensorTarget, bidirectional: bidirectional, minDwellSeconds: minDwellSeconds)
        #else
        return nil
        #endif
    }

    public static func coverageCellSizeText(meters: Double, imperial: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.coverageCellSizeText(meters: meters, imperial: imperial)
        #else
        return nil
        #endif
    }

    public static func coverageSensorTargetText(mode: String, targetName: String, pxPerFoot: Double, imperial: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.coverageSensorTargetText(mode: mode, targetName: targetName, pxPerFoot: pxPerFoot, imperial: imperial)
        #else
        return nil
        #endif
    }

    public static func coverageSoftwareName(_ version: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.coverageSoftwareName(version: version)
        #else
        return nil
        #endif
    }

    public static func publisherSheetTitle(deviceName: String?, mode: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.publisherSheetTitle(deviceName: deviceName, mode: mode)
        #else
        return nil
        #endif
    }

    public static func publisherDatedSheetTitle(deviceName: String?, mode: String, dayPrefix: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.publisherDatedSheetTitle(deviceName: deviceName, mode: mode, dayPrefix: dayPrefix)
        #else
        return nil
        #endif
    }

    public static func publisherDeterministicSheetId(deviceId: String, mapId: String, mode: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.publisherDeterministicSheetId(deviceId: deviceId, mapId: mapId, mode: mode)
        #else
        return nil
        #endif
    }

    public static func publisherDatedSheetId(deviceId: String, mapId: String, mode: String, dayPrefix: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.publisherDatedSheetId(deviceId: deviceId, mapId: mapId, mode: mode, dayPrefix: dayPrefix)
        #else
        return nil
        #endif
    }

    public static func publisherMatchSheet(sheets: [(String, String)], deterministicId: String, storedId: String?, title: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.publisherMatchSheet(sheets: sheets.map { PublisherSheet(id: $0.0, title: $0.1) }, deterministicId: deterministicId, storedId: storedId, title: title)
        #else
        return nil
        #endif
    }

    public static func publisherIsPublishPath(_ path: String?) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.publisherIsPublishPath(path: path)
        #else
        return nil
        #endif
    }

    public static func publisherParseProgress(present: Bool, state: String, error: String?, imageId: String?, maxZoom: Int?, downloadableSize: Int64?) -> (kind: String, message: String, backendImageId: String, maxZoom: Int?, downloadableSize: Int64?)? {
        #if canImport(R2CCoreFFI)
        let out = R2CCoreFFI.publisherParseProgress(present: present, state: state, error: error, imageId: imageId, maxZoom: maxZoom.map { Int32($0) }, downloadableSize: downloadableSize)
        return (out.kind, out.message, out.backendImageId, out.maxZoom.map { Int($0) }, out.downloadableSize)
        #else
        return nil
        #endif
    }

    public static func publisherMapGeoImageJson(backendImageId: String, title: String, folderId: String?, id: String?, maxZoom: Int?, downloadableSize: Int64?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.publisherMapGeoImageJson(backendImageId: backendImageId, title: title, folderId: folderId, id: id, maxZoom: maxZoom.map { Int32($0) }, downloadableSize: downloadableSize)
        #else
        return nil
        #endif
    }

    public static func tileDefaultLimit(_ free: Int64) -> Int64? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.tileDefaultLimit(free: free)
        #else
        return nil
        #endif
    }

    public static func tileBudgetFits(used: Int64, reserved: Int64, incoming: Int64, limit: Int64) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.tileBudgetFits(used: used, reserved: reserved, incoming: incoming, limit: limit)
        #else
        return nil
        #endif
    }

    public static func tileTrimBytes(_ maxBytes: Int64) -> Int64? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.tileTrimBytes(maxBytes: maxBytes)
        #else
        return nil
        #endif
    }

    public static func tileCacheAgeDays(_ configured: Int64) -> Int64? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.tileCacheAgeDays(configured: configured)
        #else
        return nil
        #endif
    }

    public static func tileFetchConcurrency(_ sourceId: String) -> Int? {
        #if canImport(R2CCoreFFI)
        return Int(R2CCoreFFI.tileFetchConcurrency(sourceId: sourceId))
        #else
        return nil
        #endif
    }

    public static func tileAllowsPackageExport(_ sourceId: String) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.tileAllowsPackageExport(sourceId: sourceId)
        #else
        return nil
        #endif
    }

    public static func tileAllowsOfflineDownload(sourceId: String, url: String) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.tileAllowsOfflineDownload(sourceId: sourceId, url: url)
        #else
        return nil
        #endif
    }

    public static func tileClampZoom(sourceId: String, minZoom: Int, maxZoom: Int) -> (Int, Int)? {
        #if canImport(R2CCoreFFI)
        guard let range = R2CCoreFFI.tileClampZoom(sourceId: sourceId, minZoom: Int32(minZoom), maxZoom: Int32(maxZoom)) else { return nil }
        return (Int(range.minZoom), Int(range.maxZoom))
        #else
        return nil
        #endif
    }

    public static func tileOverzoom(requestedZoom: Int, requestedX: Int, requestedY: Int, sourceMaxZoom: Int) -> (sourceZoom: Int, sourceX: Int, sourceY: Int, zoomDelta: Int, childX: Int, childY: Int)? {
        #if canImport(R2CCoreFFI)
        guard let tile = R2CCoreFFI.tileOverzoom(requestedZoom: Int32(requestedZoom), requestedX: Int32(requestedX), requestedY: Int32(requestedY), sourceMaxZoom: Int32(sourceMaxZoom)) else { return nil }
        return (Int(tile.sourceZoom), Int(tile.sourceX), Int(tile.sourceY), Int(tile.zoomDelta), Int(tile.childX), Int(tile.childY))
        #else
        return nil
        #endif
    }

    public static func tileHashBlocked(hash: String, blocked: [String]) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.tileHashBlocked(hash: hash, blocked: blocked)
        #else
        return nil
        #endif
    }

    public static func tileEvictVictims(entries: [(key: String, sizeBytes: Int64, accessedAtMs: Int64, createdAtMs: Int64, reserved: Bool)], createdBeforeMs: Int64, trimToBytes: Int64, usedBytes: Int64) -> [String]? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.tileEvictVictims(entries: entries.map { CacheEntry(key: $0.key, sizeBytes: $0.sizeBytes, accessedAtMs: $0.accessedAtMs, createdAtMs: $0.createdAtMs, reserved: $0.reserved) }, createdBeforeMs: createdBeforeMs, trimToBytes: trimToBytes, usedBytes: usedBytes)
        #else
        return nil
        #endif
    }

    public static func tileOfflineCount(north: Double, south: Double, west: Double, east: Double, minZoom: Int, maxZoom: Int) -> Int? {
        #if canImport(R2CCoreFFI)
        return Int(R2CCoreFFI.tileOfflineCount(north: north, south: south, west: west, east: east, minZoom: Int32(minZoom), maxZoom: Int32(maxZoom)))
        #else
        return nil
        #endif
    }

    public static func trackerEqualJitterMs(delayMs: Int64, randomUnit: Double) -> Int64? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerEqualJitterMs(delayMs: delayMs, randomUnit: randomUnit)
        #else
        return nil
        #endif
    }

    public static func trackerRetryDelay(nextDelayMs: Int64, ackTimeout: Bool, legacyImmediateAckRetry: Bool, commit: Bool) -> (delayMs: Int64, nextDelayMs: Int64)? {
        #if canImport(R2CCoreFFI)
        let delay = R2CCoreFFI.trackerRetryDelay(nextDelayMs: nextDelayMs, ackTimeout: ackTimeout, legacyImmediateAckRetry: legacyImmediateAckRetry, commit: commit)
        return (delay.delayMs, delay.nextDelayMs)
        #else
        return nil
        #endif
    }

    public static func trackerDelayAfterOpen(nextDelayMs: Int64, legacyImmediateAckRetry: Bool) -> Int64? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerDelayAfterOpen(nextDelayMs: nextDelayMs, legacyImmediateAckRetry: legacyImmediateAckRetry)
        #else
        return nil
        #endif
    }

    public static func trackerHelloAckTimeoutMs(socketOpen: Bool, legacyImmediateAckRetry: Bool) -> Int64? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerHelloAckTimeoutMs(socketOpen: socketOpen, legacyImmediateAckRetry: legacyImmediateAckRetry)
        #else
        return nil
        #endif
    }

    public static func trackerHelloAckTimedOut(sentAtMs: Int64, nowMs: Int64, socketOpen: Bool, legacyImmediateAckRetry: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerHelloAckTimedOut(sentAtMs: sentAtMs, nowMs: nowMs, socketOpen: socketOpen, legacyImmediateAckRetry: legacyImmediateAckRetry)
        #else
        return nil
        #endif
    }

    public static func trackerOwnershipScore(distM: Double, caltopoRttMs: Int64) -> Double? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerOwnershipScore(distM: distM, caltopoRttMs: caltopoRttMs)
        #else
        return nil
        #endif
    }

    public static func trackerTabletCode(organization: String, tabletName: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerTabletCode(organization: organization, tabletName: tabletName)
        #else
        return nil
        #endif
    }

    public static func trackerStreamCode(organization: String, tabletName: String, videoStream: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerStreamCode(organization: organization, tabletName: tabletName, videoStream: videoStream)
        #else
        return nil
        #endif
    }

    public static func trackerRecordingCode(organization: String, tabletName: String, sessionId: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerRecordingCode(organization: organization, tabletName: tabletName, sessionId: sessionId)
        #else
        return nil
        #endif
    }

    public static func trackerOrganizationDesignator(_ trackerUrlPrefix: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerOrganizationDesignator(trackerUrlPrefix: trackerUrlPrefix)
        #else
        return nil
        #endif
    }

    public static func trackerWebsocketUrl(_ trackerUrlPrefix: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerWebsocketUrl(trackerUrlPrefix: trackerUrlPrefix)
        #else
        return nil
        #endif
    }

    public static func trackerStandbyDelayMs(_ advertisedSeconds: Int64) -> Int64? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerStandbyDelayMs(advertisedSeconds: advertisedSeconds)
        #else
        return nil
        #endif
    }

    public static func trackerStartupBlockReason(_ state: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerStartupBlockReason(state: state)
        #else
        return nil
        #endif
    }

    public static func trackerMessageType(_ json: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerMessageType(json: json)
        #else
        return nil
        #endif
    }

    public static func trackerEncodeHello(mapId: String, zoneId: String, name: String, deviceModel: String, platform: String, lat: Double?, lon: Double?, appVersion: String, appVersionCode: Int64, functionalityRelease: Int64, caltopoRttMs: Int64, btrxActive: Bool?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerEncodeHello(mapId: mapId, zoneId: zoneId, name: name, deviceModel: deviceModel, platform: platform, lat: lat, lon: lon, appVersion: appVersion, appVersionCode: appVersionCode, functionalityRelease: functionalityRelease, caltopoRttMs: caltopoRttMs, btrxActive: btrxActive)
        #else
        return nil
        #endif
    }

    public static func trackerEncodeHeartbeat(seq: Int64, mapId: String, zoneId: String, name: String, lat: Double?, lon: Double?, caltopoRttMs: Int64, btrxActive: Bool?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerEncodeHeartbeat(seq: seq, mapId: mapId, zoneId: zoneId, name: name, lat: lat, lon: lon, caltopoRttMs: caltopoRttMs, btrxActive: btrxActive)
        #else
        return nil
        #endif
    }

    public static func trackerEncodeSighting(first: Bool, mapId: String, zoneId: String, name: String, remoteId: String, mappedId: String, trackLabel: String, droneTs: Int64, lat: Double?, lon: Double?, altM: Double?, distanceM: Double?, headingDeg: Double?, groundSpeedKnots: Double?, verticalRateFpm: Double?, org: String, model: String, ownerName: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerEncodeSighting(fields: SightingEncode(
            first: first,
            mapId: mapId,
            zoneId: zoneId,
            name: name,
            remoteId: remoteId,
            mappedId: mappedId,
            trackLabel: trackLabel,
            droneTs: droneTs,
            lat: lat,
            lon: lon,
            altM: altM,
            distanceM: distanceM,
            headingDeg: headingDeg,
            groundSpeedKnots: groundSpeedKnots,
            verticalRateFpm: verticalRateFpm,
            org: org,
            model: model,
            ownerName: ownerName
        ))
        #else
        return nil
        #endif
    }

    public static func trackerLeaseIsStale(incoming: Int64, previous: Int64?) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerLeaseIsStale(incoming: incoming, previous: previous)
        #else
        return nil
        #endif
    }

    public static func trackerHeartbeatAckDecision(clientSeq: Int64, lastSent: Int64, lastAcked: Int64) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerHeartbeatAckDecision(clientSeq: clientSeq, lastSent: lastSent, lastAcked: lastAcked)
        #else
        return nil
        #endif
    }

    public static func trackerSightingThrottled(localOwner: Bool, lastSentMs: Int64?, nowMs: Int64, intervalMs: Int64) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerSightingThrottled(localOwner: localOwner, lastSentMs: lastSentMs, nowMs: nowMs, intervalMs: intervalMs)
        #else
        return nil
        #endif
    }

    public static func trackerTrustedReauthUrl(_ url: String) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerTrustedReauthUrl(url: url)
        #else
        return nil
        #endif
    }

    public static func trackerIsEnrollmentUrl(_ url: String) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerIsEnrollmentUrl(url: url)
        #else
        return nil
        #endif
    }

    public static func trackerNormalizedEnrollmentUrl(_ value: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerNormalizedEnrollmentUrl(value: value)
        #else
        return nil
        #endif
    }

    public static func trackerEnrollmentReauthUrl(_ body: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerEnrollmentReauthUrl(body: body)
        #else
        return nil
        #endif
    }

    public static func trackerHttpErrorReauthUrl(status: Int64, body: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.trackerHttpErrorReauthUrl(status: status, body: body)
        #else
        return nil
        #endif
    }

    public static func cluePhotoTimeoutSeconds(_ jpegBytes: Int32) -> Int32? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.cluePhotoTimeoutSeconds(jpegBytes: jpegBytes)
        #else
        return nil
        #endif
    }

    public static func clueAttemptBudgetSeconds(_ jpegBytes: Int32) -> Int32? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueAttemptBudgetSeconds(jpegBytes: jpegBytes)
        #else
        return nil
        #endif
    }

    public static func clueStopsAutoRetry(_ lastUploadError: String?) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueStopsAutoRetry(lastUploadError: lastUploadError)
        #else
        return nil
        #endif
    }

    public static func clueIsPhotoMissing(_ lastUploadError: String?) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueIsPhotoMissing(lastUploadError: lastUploadError)
        #else
        return nil
        #endif
    }

    public static func clueDescriptionWithLostPhoto(_ description: String?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueDescriptionWithLostPhoto(description: description)
        #else
        return nil
        #endif
    }

    public static func clueExistingBackendMedia(status: Int32, message: String?) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueExistingBackendMedia(status: status, message: message)
        #else
        return nil
        #endif
    }

    public static func clueAmbiguousMediaState(status: Int32, message: String?) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueAmbiguousMediaState(status: status, message: message)
        #else
        return nil
        #endif
    }

    public static func cluePermanentClientFailure(_ status: Int32) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.cluePermanentClientFailure(status: status)
        #else
        return nil
        #endif
    }

    public static func cluePlainUploadError(_ raw: String?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.cluePlainUploadError(raw: raw)
        #else
        return nil
        #endif
    }

    public static func clueBackoffDelayMs(_ attemptIndex: Int32) -> Int64? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueBackoffDelayMs(attemptIndex: attemptIndex)
        #else
        return nil
        #endif
    }

    public static func clueIsConfirmed(uploadState: String, partsReconciled: Bool, hasLegacyIds: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueIsConfirmed(uploadState: uploadState, partsReconciled: partsReconciled, hasLegacyIds: hasLegacyIds)
        #else
        return nil
        #endif
    }

    public static func clueMayAutoUpload(uploadState: String, confirmed: Bool, remotelyDeleted: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueMayAutoUpload(uploadState: uploadState, confirmed: confirmed, remotelyDeleted: remotelyDeleted)
        #else
        return nil
        #endif
    }

    public static func clueDecideProbe(confirmed: Bool, marker: Bool, media: Bool, link: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueDecideProbe(confirmed: confirmed, marker: marker, media: media, link: link)
        #else
        return nil
        #endif
    }

    public static func clueNeedsAutoReverify(uploadState: String, partsReconciled: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueNeedsAutoReverify(uploadState: uploadState, partsReconciled: partsReconciled)
        #else
        return nil
        #endif
    }

    public static func clueWakeStartOwner(_ ownerActive: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueWakeStartOwner(ownerActive: ownerActive)
        #else
        return nil
        #endif
    }

    public static func clueFolderIdForSend(initialReadCompleted: Bool, cached: String?, ensured: String?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueFolderIdForSend(initialReadCompleted: initialReadCompleted, cached: cached, ensured: ensured)
        #else
        return nil
        #endif
    }

    public static func clueNormalizedFolderName(_ name: String?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueNormalizedFolderName(name: name)
        #else
        return nil
        #endif
    }

    public static func clueFolderTitlesMatch(title: String?, expected: String?) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueFolderTitlesMatch(title: title, expected: expected)
        #else
        return nil
        #endif
    }

    public static func clueArchiveFolderName(trackFolderName: String?, dayStamp: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueArchiveFolderName(trackFolderName: trackFolderName, dayStamp: dayStamp)
        #else
        return nil
        #endif
    }

    public static func clueMarkerJson(markerId: String, title: String, description: String, createdMs: Int64, lat: Double, lon: Double, folderId: String?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueMarkerJson(markerId: markerId, title: title, description: description, createdMs: createdMs, lat: lat, lon: lon, folderId: folderId)
        #else
        return nil
        #endif
    }

    public static func clueMediaJson(_ creator: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueMediaJson(creator: creator)
        #else
        return nil
        #endif
    }

    public static func clueMediaDataJson(creator: String, base64Jpeg: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueMediaDataJson(creator: creator, base64Jpeg: base64Jpeg)
        #else
        return nil
        #endif
    }

    public static func clueLinkJson(linkId: String, markerId: String, mediaId: String, title: String, description: String, createdMs: Int64, lat: Double, lon: Double) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueLinkJson(linkId: linkId, markerId: markerId, mediaId: mediaId, title: title, description: description, createdMs: createdMs, lat: lat, lon: lon)
        #else
        return nil
        #endif
    }

    public static func clueLiveTrackJson(liveTrackId: String, label: String, folderId: String?, description: String?, deviceId: String, zoneId: String?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueLiveTrackJson(liveTrackId: liveTrackId, label: label, folderId: folderId, description: description, deviceId: deviceId, zoneId: zoneId)
        #else
        return nil
        #endif
    }

    public static func clueFolderJson(title: String, visible: Bool, labelVisible: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueFolderJson(title: title, visible: visible, labelVisible: labelVisible)
        #else
        return nil
        #endif
    }

    public static func clueFlightAlreadyStarted(publicationStarted: Bool, interruptedPresent: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueFlightAlreadyStarted(publicationStarted: publicationStarted, interruptedPresent: interruptedPresent)
        #else
        return nil
        #endif
    }

    public static func clueRestartShouldRecover(startedOnMap: Bool, journalPointCount: Int32, liveTrackId: String) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueRestartShouldRecover(startedOnMap: startedOnMap, journalPointCount: journalPointCount, liveTrackId: liveTrackId)
        #else
        return nil
        #endif
    }

    public static func clueRestartUploadOnce(mayAutoPublish: Bool, requiresHold: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueRestartUploadOnce(mayAutoPublish: mayAutoPublish, requiresHold: requiresHold)
        #else
        return nil
        #endif
    }

    public static func clueShapeArchiveJson(shapeId: String, title: String, folderId: String, updated: String, coordinatesJson: String, pointCount: Int32, description: String?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueShapeArchiveJson(shapeId: shapeId, title: title, folderId: folderId, updated: updated, coordinatesJson: coordinatesJson, pointCount: pointCount, description: description)
        #else
        return nil
        #endif
    }

    public static func clueAwaitingInitialDecision(mapNonempty: Bool, automaticBlocked: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueAwaitingInitialDecision(mapNonempty: mapNonempty, automaticBlocked: automaticBlocked)
        #else
        return nil
        #endif
    }

    public static func clueAwaitingColdLoadDecision(decision: String, publicationStarted: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueAwaitingColdLoadDecision(decision: decision, publicationStarted: publicationStarted)
        #else
        return nil
        #endif
    }

    public static func clueAwaitingCanBindOpenReview(finished: Bool, decision: String, mapEmpty: Bool, ownershipReview: Bool, automaticBlocked: Bool, connectedMapNonempty: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueAwaitingCanBindOpenReview(finished: finished, decision: decision, mapEmpty: mapEmpty, ownershipReview: ownershipReview, automaticBlocked: automaticBlocked, connectedMapNonempty: connectedMapNonempty)
        #else
        return nil
        #endif
    }

    public static func clueAwaitingFinishDecision(decision: String, mapNonempty: Bool, publicationStarted: Bool, ownershipReview: Bool, automaticBlocked: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueAwaitingFinishDecision(decision: decision, mapNonempty: mapNonempty, publicationStarted: publicationStarted, ownershipReview: ownershipReview, automaticBlocked: automaticBlocked)
        #else
        return nil
        #endif
    }

    public static func clueAwaitingOperatorDecision(_ mapPresent: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.clueAwaitingOperatorDecision(mapPresent: mapPresent)
        #else
        return nil
        #endif
    }

    public static func caltopoTeamUsable(teamCredentialsPresent: Bool, teamAccessRefused: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoTeamUsable(teamCredentialsPresent: teamCredentialsPresent, teamAccessRefused: teamAccessRefused)
        #else
        return nil
        #endif
    }

    public static func caltopoInitialUsesPersonal(stored: Bool, teamCredentialsPresent: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoInitialUsesPersonal(stored: stored, teamCredentialsPresent: teamCredentialsPresent)
        #else
        return nil
        #endif
    }

    public static func caltopoResolveRestoredProfileId(lastSelected: String, personalAvailable: Bool, defaultTeam: String, knownTeams: [String]) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoResolveRestoredProfileId(lastSelected: lastSelected, personalAvailable: personalAvailable, defaultTeam: defaultTeam, knownTeams: knownTeams)
        #else
        return nil
        #endif
    }

    public static func caltopoResolveOpenProfileId(lastSelected: String, personalAvailable: Bool, defaultTeam: String, knownTeams: [String], teamUsable: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoResolveOpenProfileId(lastSelected: lastSelected, personalAvailable: personalAvailable, defaultTeam: defaultTeam, knownTeams: knownTeams, teamUsable: teamUsable)
        #else
        return nil
        #endif
    }

    public static func caltopoIsUnavailable(code: Int32, timedOut: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoIsUnavailable(code: code, timedOut: timedOut)
        #else
        return nil
        #endif
    }

    public static func caltopoErrorMessage(code: Int32, personal: Bool, timedOut: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoErrorMessage(code: code, personal: personal, timedOut: timedOut)
        #else
        return nil
        #endif
    }

    public static func caltopoIsGoogleSignIn(_ raw: String) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoIsGoogleSignIn(raw: raw)
        #else
        return nil
        #endif
    }

    public static func caltopoAllowsEmbedded(_ raw: String) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoAllowsEmbedded(raw: raw)
        #else
        return nil
        #endif
    }

    public static func caltopoIsFullMapRead(method: String, path: String) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoIsFullMapRead(method: method, path: path)
        #else
        return nil
        #endif
    }

    public static func caltopoMapKey(origin: String, path: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoMapKey(origin: origin, path: path)
        #else
        return nil
        #endif
    }

    public static func caltopoMarkerAfterDelete(deleteCode: Int32, deleteAcceptedAsHttpSuccess: Bool) -> (terminal: Bool, success: Bool, needsVerify: Bool, terminalAuth: Bool)? {
        #if canImport(R2CCoreFFI)
        let plan = R2CCoreFFI.caltopoMarkerAfterDelete(deleteCode: deleteCode, deleteAcceptedAsHttpSuccess: deleteAcceptedAsHttpSuccess)
        return (plan.terminal, plan.success, plan.needsVerify, plan.terminalAuth)
        #else
        return nil
        #endif
    }

    public static func caltopoMarkerAfterVerify(_ absent: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoMarkerAfterVerify(absent: absent)
        #else
        return nil
        #endif
    }

    public static func caltopoCleanupDelayMs(_ attempts: Int32) -> Int64? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoCleanupDelayMs(attempts: attempts)
        #else
        return nil
        #endif
    }

    public static func caltopoCleanupClearJournal(httpStatus: Int32, verifiedSuccess: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoCleanupClearJournal(httpStatus: httpStatus, verifiedSuccess: verifiedSuccess)
        #else
        return nil
        #endif
    }

    public static func caltopoCleanupIdPrefix(_ id: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoCleanupIdPrefix(id: id)
        #else
        return nil
        #endif
    }

    public static func caltopoPhotoMediaReady(idMatches: Bool, ownerMatches: Bool, mediaIsReady: Bool, filesize: Int64) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoPhotoMediaReady(idMatches: idMatches, ownerMatches: ownerMatches, mediaIsReady: mediaIsReady, filesize: filesize)
        #else
        return nil
        #endif
    }

    public static func caltopoFullArtifactRefreshRequired(lastSync: Int64, manualReload: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoFullArtifactRefreshRequired(lastSync: lastSync, manualReload: manualReload)
        #else
        return nil
        #endif
    }

    public static func caltopoDestinationScope(personalAccountId: String?, teamId: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.caltopoDestinationScope(personalAccountId: personalAccountId, teamId: teamId)
        #else
        return nil
        #endif
    }

    public static func notamIsStale(lastSuccessfulAtMs: Int64, nowMs: Int64, refreshIntervalSeconds: Int32) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.notamIsStale(lastSuccessfulAtMs: lastSuccessfulAtMs, nowMs: nowMs, refreshIntervalSeconds: refreshIntervalSeconds)
        #else
        return nil
        #endif
    }

    public static func notamSeverityRank(_ severity: String) -> Int32? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.notamSeverityRank(severity: severity)
        #else
        return nil
        #endif
    }

    public static func notamKeepInRadius(intersects: Bool, distanceNm: Double?, radiusStatuteMiles: Int32) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.notamKeepInRadius(intersects: intersects, distanceNm: distanceNm, radiusStatuteMiles: radiusStatuteMiles)
        #else
        return nil
        #endif
    }

    public static func notamChipSeverity(hasDanger: Bool, hasCautionOrIntersect: Bool, configured: Bool, hasError: Bool, empty: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.notamChipSeverity(hasDanger: hasDanger, hasCautionOrIntersect: hasCautionOrIntersect, configured: configured, hasError: hasError, empty: empty)
        #else
        return nil
        #endif
    }

    public static func notamChipLabel(loading: Bool, configured: Bool, hasError: Bool, noticeCount: Int32, restrictedDistance: String?, noticeDistance: String?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.notamChipLabel(loading: loading, configured: configured, hasError: hasError, noticeCount: noticeCount, restrictedDistance: restrictedDistance, noticeDistance: noticeDistance)
        #else
        return nil
        #endif
    }

    public static func notamInferSeverity(title: String, rawText: String, intersectsPilotBubble: Bool, horizontalIntersects: Bool, verticallyIntersects: Bool?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.notamInferSeverity(title: title, rawText: rawText, intersectsPilotBubble: intersectsPilotBubble, horizontalIntersects: horizontalIntersects, verticallyIntersects: verticallyIntersects)
        #else
        return nil
        #endif
    }

    public static func landSeverity(waitingForLocation: Bool, containsRestricted: Bool, intersects: Bool, hasError: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.landSeverity(waitingForLocation: waitingForLocation, containsRestricted: containsRestricted, intersects: intersects, hasError: hasError)
        #else
        return nil
        #endif
    }

    public static func landChipLabel(loading: Bool, waitingForLocation: Bool, containsRestricted: Bool, nearbyCount: Int32, hasError: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.landChipLabel(loading: loading, waitingForLocation: waitingForLocation, containsRestricted: containsRestricted, nearbyCount: nearbyCount, hasError: hasError)
        #else
        return nil
        #endif
    }

    public static func airspaceRetryDelayMs(_ failuresAfter: Int32) -> Int64? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.airspaceRetryDelayMs(failuresAfter: failuresAfter)
        #else
        return nil
        #endif
    }

    public static func configNeedsApply(remoteVersionMs: Int64, localVersionMs: Int64, readinessSchemaVersion: Int32, hasTeamCredentials: Bool, appliedByAppVersion: String?, currentAppVersion: String) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.configNeedsApply(remoteVersionMs: remoteVersionMs, localVersionMs: localVersionMs, readinessSchemaVersion: readinessSchemaVersion, hasTeamCredentials: hasTeamCredentials, appliedByAppVersion: appliedByAppVersion, currentAppVersion: currentAppVersion)
        #else
        return nil
        #endif
    }

    public static func configAppVersionLabel(shortVersion: String, build: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.configAppVersionLabel(shortVersion: shortVersion, build: build)
        #else
        return nil
        #endif
    }

    public static func alertsAltitudeColor(aglFt: Double?, limitFt: Double) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.alertsAltitudeColor(aglFt: aglFt, limitFt: limitFt)
        #else
        return nil
        #endif
    }

    public static func alertsDistanceColor(rangeFt: Double?, limitFt: Double) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.alertsDistanceColor(rangeFt: rangeFt, limitFt: limitFt)
        #else
        return nil
        #endif
    }

    public static func alertsProximityColor(separationFt: Double?, thresholdFt: Double, activelyAlerting: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.alertsProximityColor(separationFt: separationFt, thresholdFt: thresholdFt, activelyAlerting: activelyAlerting)
        #else
        return nil
        #endif
    }

    public static func alertsProximityAlarmAnnounced(activeId: Int64?, announcedId: Int64?, suspended: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.alertsProximityAlarmAnnounced(activeId: activeId, announcedId: announcedId, suspended: suspended)
        #else
        return nil
        #endif
    }

    public static func alertsWifiColor(signalPercent: Int32?, weakThresholdPercent: Int32) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.alertsWifiColor(signalPercent: signalPercent, weakThresholdPercent: weakThresholdPercent)
        #else
        return nil
        #endif
    }

    public static func alertsBridgeColor(secondsSinceLastPing: Double?, monitoringActive: Bool, lossThresholdSeconds: Double) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.alertsBridgeColor(secondsSinceLastPing: secondsSinceLastPing, monitoringActive: monitoringActive, lossThresholdSeconds: lossThresholdSeconds)
        #else
        return nil
        #endif
    }

    public static func alertsDroneSignalLossColor(_ isAlerting: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.alertsDroneSignalLossColor(isAlerting: isAlerting)
        #else
        return nil
        #endif
    }

    public static func alertsVideoColor(_ pendingRequest: Bool) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.alertsVideoColor(pendingRequest: pendingRequest)
        #else
        return nil
        #endif
    }

    public static func ridParseMessage(_ data: Data) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.ridParseMessage(data: data)
        #else
        return nil
        #endif
    }

    public static func mediamtxDesiredRecord(captureEnabled: Bool, storageBlocked: Bool, rootPresent: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.mediamtxDesiredRecord(captureEnabled: captureEnabled, storageBlocked: storageBlocked, rootPresent: rootPresent)
        #else
        return nil
        #endif
    }

    public static func mediamtxRecordingMatches(currentRecord: Bool, targetRecord: Bool, rootsEqual: Bool) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.mediamtxRecordingMatches(currentRecord: currentRecord, targetRecord: targetRecord, rootsEqual: rootsEqual)
        #else
        return nil
        #endif
    }

    public static func mediamtxRetryDelayMs(_ index: Int32) -> Int64? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.mediamtxRetryDelayMs(index: index)
        #else
        return nil
        #endif
    }

    public static func mediamtxPatchBody(record: Bool, recordPath: String?) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.mediamtxPatchBody(record: record, recordPath: recordPath)
        #else
        return nil
        #endif
    }

    public static func mediamtxShouldApplyLifecycle(eventType: String, publisherConnId: String?) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.mediamtxShouldApplyLifecycle(eventType: eventType, publisherConnId: publisherConnId)
        #else
        return nil
        #endif
    }

    public static func mediamtxShouldStopForRtmpDiagnostic(phase: String, publisherConnId: String?) -> Bool? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.mediamtxShouldStopForRtmpDiagnostic(phase: phase, publisherConnId: publisherConnId)
        #else
        return nil
        #endif
    }

    public static func mediamtxParseLine(stateJson: String, line: String) -> String? {
        #if canImport(R2CCoreFFI)
        return R2CCoreFFI.mediamtxParseLine(stateJson: stateJson, line: line)
        #else
        return nil
        #endif
    }
}
