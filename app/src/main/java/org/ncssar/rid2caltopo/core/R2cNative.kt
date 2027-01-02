package org.ncssar.rid2caltopo.core

/**
 * Loads the UniFFI shared core when the native library is present.
 * Unit tests and flag-off shipping keep working if the library is absent.
 */
object R2cNative {
    @Volatile
    var available: Boolean = false
        private set

    init {
        available = tryLoad()
    }

    fun ping(nonce: String): String? {
        if (!available) return null
        return try {
            uniffi.r2c_ffi.r2cPing(nonce)
        } catch (_: Throwable) {
            available = false
            null
        }
    }

    fun fitProvisional(
        srcId: Int,
        rays: List<org.ncssar.rid2caltopo.btrx.BtrxRc35.RayObs>,
        apexLat: Double?,
        apexLon: Double?,
        nowMs: Long,
        focused: Boolean,
    ): uniffi.r2c_ffi.ProvisionalEllipse? {
        if (!available) return null
        return try {
            uniffi.r2c_ffi.fitProvisional(
                srcId.toUInt(),
                rays.map {
                    uniffi.r2c_ffi.FitRay(it.lat, it.lon, it.bearingDeg, it.tMs, it.sigmaDeg, it.detect2)
                },
                apexLat,
                apexLon,
                nowMs,
                focused,
            )
        } catch (_: Throwable) {
            available = false
            null
        }
    }

    fun isDroneFeature(hasR2cProp: Boolean, folderId: String, folderTitle: String, ownFolderId: String?): Boolean? {
        if (!available) return null
        return try {
            uniffi.r2c_ffi.isDroneFeature(hasR2cProp, folderId, folderTitle, ownFolderId)
        } catch (_: Throwable) {
            available = false
            null
        }
    }

    fun fuseWinner(srcId: Int, rays: List<org.ncssar.rid2caltopo.btrx.BtrxRc35.RayObs>, nowMs: Long): uniffi.r2c_ffi.ProvisionalEllipse? {
        if (!available) return null
        return try {
            uniffi.r2c_ffi.fuseWinner(
                srcId.toUInt(),
                rays.map { uniffi.r2c_ffi.FitRay(it.lat, it.lon, it.bearingDeg, it.tMs, it.sigmaDeg, it.detect2) },
                nowMs,
            )
        } catch (_: Throwable) {
            available = false
            null
        }
    }

    fun estimateDisplayAllows(plusMinus2sM: Double, previouslyShown: Boolean): Boolean? {
        if (!available) return null
        return try {
            uniffi.r2c_ffi.estimateDisplayAllows(plusMinus2sM, previouslyShown)
        } catch (_: Throwable) {
            available = false
            null
        }
    }

    fun btrxCrc16(data: ByteArray): Int? = call { uniffi.r2c_ffi.btrxCrc16(data).toInt() }

    fun btrxEncodeFrame(type: Int, seq: Int, podId: Long, flags: Int, payload: ByteArray): ByteArray? =
        call { uniffi.r2c_ffi.btrxEncodeFrame(type.toUByte(), seq.toUByte(), podId.toUInt(), flags.toUByte(), payload) }

    fun btrxDecodeFrame(buf: ByteArray): uniffi.r2c_ffi.DecodedFrame? = call { uniffi.r2c_ffi.btrxDecodeFrame(buf) }

    fun displayPresence(ageS: Float): Float? = call { uniffi.r2c_ffi.displayPresence(ageS) }

    fun searchEllipseStyle(thin: Boolean, faint: Boolean, dim: Boolean, ageS: Float): uniffi.r2c_ffi.EllipseStyle? =
        call { uniffi.r2c_ffi.searchEllipseStyle(thin, faint, dim, ageS) }

    fun muteLimitForBuild(buildHash: Int?): Int? = call { uniffi.r2c_ffi.muteLimitForBuild(buildHash?.toUShort()).toInt() }

    fun muteDesired(sources: List<org.ncssar.rid2caltopo.btrx.BtrxPodMuteSync.Source>, limit: Int): uniffi.r2c_ffi.MuteDesired? =
        call {
            uniffi.r2c_ffi.muteDesired(
                sources.map {
                    uniffi.r2c_ffi.MuteSource(it.srcId, it.firstHeardUs, it.prio, it.rssiDbm)
                },
                limit.toUInt(),
            )
        }

    fun deskAcceptPodTraffic(backlog: Boolean, pairedNode: Long?, pairedPodId: Long, fromNode: Long, framePodId: Long): String? =
        call {
            uniffi.r2c_ffi.deskAcceptPodTraffic(
                backlog,
                pairedNode?.toUInt(),
                pairedPodId.toUInt(),
                fromNode.toUInt(),
                framePodId.toUInt(),
            )
        }

    fun deskFromDesk(localNode: Long?, fromNode: Long): Boolean? =
        call { uniffi.r2c_ffi.deskFromDesk(localNode?.toUInt(), fromNode.toUInt()) }

    fun deskPairedQuiet(nowMs: Long, lastPairedHeardMs: Long, quietWatchSinceMs: Long): Boolean? =
        call { uniffi.r2c_ffi.deskPairedQuiet(nowMs, lastPairedHeardMs, quietWatchSinceMs) }

    fun newSessionIgnore(): uniffi.r2c_ffi.R2cSessionIgnore? = call { uniffi.r2c_ffi.R2cSessionIgnore() }

    fun pinpointArrow(delta: Double?): String? = call { uniffi.r2c_ffi.pinpointArrow(delta) }
    fun pinpointBars(best: Double?): Int? = call { uniffi.r2c_ffi.pinpointBars(best) }
    fun steeringDeltaDb(rssiPort: Int, rssiStbd: Int, rollCorrection: Boolean, imuOk: Boolean, rollX2: Int): Double? =
        call { uniffi.r2c_ffi.steeringDeltaDb(rssiPort, rssiStbd, rollCorrection, imuOk, rollX2) }
    fun steeringLengthFor(sumDbm: Double): Double? = call { uniffi.r2c_ffi.steeringLengthFor(sumDbm) }
    fun imuCanStart(busy: Boolean, compassBlocks: Boolean): Boolean? = call { uniffi.r2c_ffi.imuCanStart(busy, compassBlocks) }
    fun imuCanStartStarboard(busy: Boolean, compassBlocks: Boolean, stbdReady: Boolean, failedWithLevel: Boolean): Boolean? =
        call { uniffi.r2c_ffi.imuCanStartStarboard(busy, compassBlocks, stbdReady, failedWithLevel) }
    fun otaOrderedNodes(nodes: List<Int>): List<Int>? =
        call { uniffi.r2c_ffi.otaOrderedNodes(nodes.map { it.toUByte() }).map { it.toInt() } }
    fun otaStarboardBlocked(nodes: List<Int>, portBuild: Int?, bundled: Int): Boolean? =
        call { uniffi.r2c_ffi.otaStarboardBlocked(nodes.map { it.toUByte() }, portBuild?.toUShort(), bundled.toUShort()) }
    fun coverageGate(
        enabled: Boolean, hasSei: Boolean, lat: Double, lon: Double, heading: Double, pitch: Double,
        hfov: Double, agl: Double?, pitchGate: Double,
    ): String? = call { uniffi.r2c_ffi.coverageGate(enabled, hasSei, lat, lon, heading, pitch, hfov, agl, pitchGate) }
    fun coverageCellIndex(lat: Double, lon: Double, originLat: Double, originLon: Double, cellM: Double): Pair<Int, Int>? =
        call {
            val c = uniffi.r2c_ffi.coverageCellIndex(lat, lon, originLat, originLon, cellM)
            c.ix to c.iy
        }
    fun coveragePixelsPerFoot(slantM: Double, hfovDeg: Double, imageWidthPx: Double): Double? =
        call { uniffi.r2c_ffi.coveragePixelsPerFoot(slantM, hfovDeg, imageWidthPx) }
    fun coverageChooseCellPx(gridW: Int, gridH: Int, maxDim: Int): Int? =
        call { uniffi.r2c_ffi.coverageChooseCellPx(gridW, gridH, maxDim) }
    fun coverageClampViewDepth(depth: Double): Double? = call { uniffi.r2c_ffi.coverageClampViewDepth(depth) }
    fun coverageSectorForHeading(heading: Double): Int? = call { uniffi.r2c_ffi.coverageSectorForHeading(heading) }
    fun coverageLonToMercX(lonDeg: Double): Double? = call { uniffi.r2c_ffi.coverageLonToMercX(lonDeg) }
    fun coverageLatToMercY(latDeg: Double): Double? = call { uniffi.r2c_ffi.coverageLatToMercY(latDeg) }
    fun coverageCellShade(
        visiblePpf: Double, irPpf: Double, requiredPpf: Double, requiredIrPpf: Double,
        minDwellSeconds: Double, bidirectional: Boolean, bidirectionalCovered: Boolean,
        passes: List<Pair<Double, Double?>>,
    ): uniffi.r2c_ffi.CellShade? = call {
        uniffi.r2c_ffi.coverageCellShade(
            visiblePpf, irPpf, requiredPpf, requiredIrPpf, minDwellSeconds, bidirectional, bidirectionalCovered,
            passes.map { uniffi.r2c_ffi.CoveragePass(it.first, it.second) },
        )
    }
    fun coverageTiffDescription(
        drones: List<String>, pilots: List<String>, startStamp: String, finishStamp: String,
        cellSize: String, cellCount: Int, pitchGate: Double, sensorTarget: String,
        bidirectional: Boolean, minDwellSeconds: Double,
    ): String? = call {
        uniffi.r2c_ffi.coverageTiffDescription(
            drones, pilots, startStamp, finishStamp, cellSize, cellCount, pitchGate, sensorTarget,
            bidirectional, minDwellSeconds,
        )
    }
    fun coverageCellSizeText(meters: Double, imperial: Boolean): String? =
        call { uniffi.r2c_ffi.coverageCellSizeText(meters, imperial) }
    fun coverageSensorTargetText(mode: String, targetName: String, pxPerFoot: Double, imperial: Boolean): String? =
        call { uniffi.r2c_ffi.coverageSensorTargetText(mode, targetName, pxPerFoot, imperial) }
    fun coverageSoftwareName(version: String): String? = call { uniffi.r2c_ffi.coverageSoftwareName(version) }
    fun publisherSheetTitle(deviceName: String?, mode: String): String? =
        call { uniffi.r2c_ffi.publisherSheetTitle(deviceName, mode) }
    fun publisherDatedSheetTitle(deviceName: String?, mode: String, dayPrefix: String): String? =
        call { uniffi.r2c_ffi.publisherDatedSheetTitle(deviceName, mode, dayPrefix) }
    fun publisherDeterministicSheetId(deviceId: String, mapId: String, mode: String): String? =
        call { uniffi.r2c_ffi.publisherDeterministicSheetId(deviceId, mapId, mode) }
    fun publisherDatedSheetId(deviceId: String, mapId: String, mode: String, dayPrefix: String): String? =
        call { uniffi.r2c_ffi.publisherDatedSheetId(deviceId, mapId, mode, dayPrefix) }
    fun publisherMatchSheet(sheets: List<Pair<String, String>>, deterministicId: String, storedId: String?, title: String): String? =
        call {
            uniffi.r2c_ffi.publisherMatchSheet(
                sheets.map { uniffi.r2c_ffi.PublisherSheet(it.first, it.second) },
                deterministicId, storedId, title,
            )
        }
    fun publisherIsPublishPath(path: String?): Boolean? = call { uniffi.r2c_ffi.publisherIsPublishPath(path) }
    fun publisherParseProgress(
        present: Boolean, state: String, error: String?, imageId: String?, maxZoom: Int?, downloadableSize: Long?,
    ): uniffi.r2c_ffi.ProgressOut? = call {
        uniffi.r2c_ffi.publisherParseProgress(present, state, error, imageId, maxZoom, downloadableSize)
    }
    fun publisherMapGeoImageJson(
        backendImageId: String, title: String, folderId: String?, id: String?, maxZoom: Int?, downloadableSize: Long?,
    ): String? = call {
        uniffi.r2c_ffi.publisherMapGeoImageJson(backendImageId, title, folderId, id, maxZoom, downloadableSize)
    }
    fun tileDefaultLimit(free: Long): Long? = call { uniffi.r2c_ffi.tileDefaultLimit(free) }
    fun tileBudgetFits(used: Long, reserved: Long, incoming: Long, limit: Long): Boolean? =
        call { uniffi.r2c_ffi.tileBudgetFits(used, reserved, incoming, limit) }
    fun tileTrimBytes(maxBytes: Long): Long? = call { uniffi.r2c_ffi.tileTrimBytes(maxBytes) }
    fun tileCacheAgeDays(configured: Long): Long? = call { uniffi.r2c_ffi.tileCacheAgeDays(configured) }
    fun tileFetchConcurrency(sourceId: String): Int? = call { uniffi.r2c_ffi.tileFetchConcurrency(sourceId) }
    fun tileAllowsPackageExport(sourceId: String): Boolean? = call { uniffi.r2c_ffi.tileAllowsPackageExport(sourceId) }
    fun tileAllowsOfflineDownload(sourceId: String, url: String): Boolean? =
        call { uniffi.r2c_ffi.tileAllowsOfflineDownload(sourceId, url) }
    fun tileClampZoom(sourceId: String, minZoom: Int, maxZoom: Int): Pair<Int, Int>? = call {
        uniffi.r2c_ffi.tileClampZoom(sourceId, minZoom, maxZoom)?.let { it.minZoom to it.maxZoom }
    }
    fun tileOverzoom(requestedZoom: Int, requestedX: Int, requestedY: Int, sourceMaxZoom: Int): uniffi.r2c_ffi.OverzoomTile? =
        call { uniffi.r2c_ffi.tileOverzoom(requestedZoom, requestedX, requestedY, sourceMaxZoom) }
    fun tileHashBlocked(hash: String, blocked: List<String>): Boolean? =
        call { uniffi.r2c_ffi.tileHashBlocked(hash, blocked) }
    fun tileEvictVictims(
        entries: List<uniffi.r2c_ffi.CacheEntry>, createdBeforeMs: Long, trimToBytes: Long, usedBytes: Long,
    ): List<String>? = call { uniffi.r2c_ffi.tileEvictVictims(entries, createdBeforeMs, trimToBytes, usedBytes) }
    fun tileOfflineCount(north: Double, south: Double, west: Double, east: Double, minZoom: Int, maxZoom: Int): Int? =
        call { uniffi.r2c_ffi.tileOfflineCount(north, south, west, east, minZoom, maxZoom) }
    fun readinessEvaluate(
        deskReady: Boolean, paired: Boolean, pairedAgeMs: Long, droneBuild: Int?, deskBuild: Int?,
        steerAgeS: Float?, healthImuOk: Boolean?, healthImuMissing: Boolean, droneHealthAgeS: Float?,
    ): uniffi.r2c_ffi.ReadinessOut? = call {
        uniffi.r2c_ffi.readinessEvaluate(
            deskReady, paired, pairedAgeMs, droneBuild?.toUShort(), deskBuild?.toUShort(),
            steerAgeS, healthImuOk, healthImuMissing, droneHealthAgeS,
        )
    }

    fun trackerEqualJitterMs(delayMs: Long, randomUnit: Double): Long? =
        call { uniffi.r2c_ffi.trackerEqualJitterMs(delayMs, randomUnit) }
    fun trackerRetryDelay(nextDelayMs: Long, ackTimeout: Boolean, legacy: Boolean, commit: Boolean): uniffi.r2c_ffi.RetryDelay? =
        call { uniffi.r2c_ffi.trackerRetryDelay(nextDelayMs, ackTimeout, legacy, commit) }
    fun trackerDelayAfterOpen(nextDelayMs: Long, legacy: Boolean): Long? =
        call { uniffi.r2c_ffi.trackerDelayAfterOpen(nextDelayMs, legacy) }
    fun trackerHelloAckTimeoutMs(socketOpen: Boolean, legacy: Boolean): Long? =
        call { uniffi.r2c_ffi.trackerHelloAckTimeoutMs(socketOpen, legacy) }
    fun trackerHelloAckTimedOut(sentAtMs: Long, nowMs: Long, socketOpen: Boolean, legacy: Boolean): Boolean? =
        call { uniffi.r2c_ffi.trackerHelloAckTimedOut(sentAtMs, nowMs, socketOpen, legacy) }
    fun trackerOwnershipScore(distM: Double, caltopoRttMs: Long): Double? =
        call { uniffi.r2c_ffi.trackerOwnershipScore(distM, caltopoRttMs) }
    fun trackerSelectOwner(observations: List<uniffi.r2c_ffi.OwnershipObservation>): uniffi.r2c_ffi.OwnerPick? =
        call { uniffi.r2c_ffi.trackerSelectOwner(observations) }
    fun trackerTabletCode(organization: String, tabletName: String): String? =
        call { uniffi.r2c_ffi.trackerTabletCode(organization, tabletName) }
    fun trackerStreamCode(organization: String, tabletName: String, videoStream: String): String? =
        call { uniffi.r2c_ffi.trackerStreamCode(organization, tabletName, videoStream) }
    fun trackerRecordingCode(organization: String, tabletName: String, sessionId: String): String? =
        call { uniffi.r2c_ffi.trackerRecordingCode(organization, tabletName, sessionId) }
    fun trackerOrganizationDesignator(trackerUrlPrefix: String): String? =
        call { uniffi.r2c_ffi.trackerOrganizationDesignator(trackerUrlPrefix) }
    fun trackerWebsocketUrl(trackerUrlPrefix: String): String? =
        call { uniffi.r2c_ffi.trackerWebsocketUrl(trackerUrlPrefix) }
    fun trackerStandbyDelayMs(advertisedSeconds: Long): Long? =
        call { uniffi.r2c_ffi.trackerStandbyDelayMs(advertisedSeconds) }
    fun trackerStartupBlockReason(state: String): String? =
        call { uniffi.r2c_ffi.trackerStartupBlockReason(state) }
    fun trackerMessageType(json: String): String? =
        call { uniffi.r2c_ffi.trackerMessageType(json) }
    fun trackerEncodeHello(
        mapId: String, zoneId: String, name: String, deviceModel: String, platform: String,
        lat: Double?, lon: Double?, appVersion: String, appVersionCode: Long, functionalityRelease: Long,
        caltopoRttMs: Long, btrxActive: Boolean?,
    ): String? = call {
        uniffi.r2c_ffi.trackerEncodeHello(
            mapId, zoneId, name, deviceModel, platform, lat, lon, appVersion, appVersionCode,
            functionalityRelease, caltopoRttMs, btrxActive,
        )
    }
    fun trackerEncodeHeartbeat(
        seq: Long, mapId: String, zoneId: String, name: String, lat: Double?, lon: Double?,
        caltopoRttMs: Long, btrxActive: Boolean?,
    ): String? = call {
        uniffi.r2c_ffi.trackerEncodeHeartbeat(seq, mapId, zoneId, name, lat, lon, caltopoRttMs, btrxActive)
    }
    fun trackerEncodeSighting(
        first: Boolean, mapId: String?, zoneId: String?, name: String?, remoteId: String?, mappedId: String?,
        trackLabel: String?, droneTs: Long, lat: Double?, lon: Double?, altM: Double?, distanceM: Double?,
        headingDeg: Double?, groundSpeedKnots: Double?, verticalRateFpm: Double?,
        org: String?, model: String?, ownerName: String?,
    ): String? = call {
        uniffi.r2c_ffi.trackerEncodeSighting(
            uniffi.r2c_ffi.SightingEncode(
                first,
                mapId.orEmpty(),
                zoneId.orEmpty(),
                name.orEmpty(),
                remoteId.orEmpty(),
                mappedId.orEmpty(),
                trackLabel.orEmpty(),
                droneTs,
                lat,
                lon,
                altM,
                distanceM,
                headingDeg,
                groundSpeedKnots,
                verticalRateFpm,
                org.orEmpty(),
                model.orEmpty(),
                ownerName.orEmpty(),
            ),
        )
    }
    fun trackerDecodeHelloAck(json: String): uniffi.r2c_ffi.HelloAck? =
        call { uniffi.r2c_ffi.trackerDecodeHelloAck(json) }
    fun trackerLeaseIsStale(incoming: Long, previous: Long?): Boolean? =
        call { uniffi.r2c_ffi.trackerLeaseIsStale(incoming, previous) }
    fun trackerHeartbeatAckDecision(clientSeq: Long, lastSent: Long, lastAcked: Long): String? =
        call { uniffi.r2c_ffi.trackerHeartbeatAckDecision(clientSeq, lastSent, lastAcked) }
    fun trackerSightingThrottled(localOwner: Boolean, lastSentMs: Long?, nowMs: Long, intervalMs: Long): Boolean? =
        call { uniffi.r2c_ffi.trackerSightingThrottled(localOwner, lastSentMs, nowMs, intervalMs) }
    fun trackerTrustedReauthUrl(url: String): Boolean? =
        call { uniffi.r2c_ffi.trackerTrustedReauthUrl(url) }
    fun trackerIsEnrollmentUrl(url: String): Boolean? =
        call { uniffi.r2c_ffi.trackerIsEnrollmentUrl(url) }
    fun trackerNormalizedEnrollmentUrl(value: String): String? =
        call { uniffi.r2c_ffi.trackerNormalizedEnrollmentUrl(value) }
    fun trackerEnrollmentReauthUrl(body: String): String? =
        call { uniffi.r2c_ffi.trackerEnrollmentReauthUrl(body) }
    fun trackerHttpErrorReauthUrl(status: Long, body: String): String? =
        call { uniffi.r2c_ffi.trackerHttpErrorReauthUrl(status, body) }
    fun cluePhotoTimeoutSeconds(jpegBytes: Int): Int? = call { uniffi.r2c_ffi.cluePhotoTimeoutSeconds(jpegBytes) }
    fun clueAttemptBudgetSeconds(jpegBytes: Int): Int? = call { uniffi.r2c_ffi.clueAttemptBudgetSeconds(jpegBytes) }
    fun clueStopsAutoRetry(lastUploadError: String?): Boolean? = call { uniffi.r2c_ffi.clueStopsAutoRetry(lastUploadError) }
    fun clueIsPhotoMissing(lastUploadError: String?): Boolean? = call { uniffi.r2c_ffi.clueIsPhotoMissing(lastUploadError) }
    fun clueDescriptionWithLostPhoto(description: String?): String? = call { uniffi.r2c_ffi.clueDescriptionWithLostPhoto(description) }
    fun clueExistingBackendMedia(status: Int, message: String?): Boolean? = call { uniffi.r2c_ffi.clueExistingBackendMedia(status, message) }
    fun clueAmbiguousMediaState(status: Int, message: String?): Boolean? = call { uniffi.r2c_ffi.clueAmbiguousMediaState(status, message) }
    fun cluePermanentClientFailure(status: Int): Boolean? = call { uniffi.r2c_ffi.cluePermanentClientFailure(status) }
    fun cluePlainUploadError(raw: String?): String? = call { uniffi.r2c_ffi.cluePlainUploadError(raw) }
    fun clueFailureFingerprint(status: Int, message: String?): String? = call { uniffi.r2c_ffi.clueFailureFingerprint(status, message) }
    fun clueBackoffDelayMs(attemptIndex: Int): Long? = call { uniffi.r2c_ffi.clueBackoffDelayMs(attemptIndex) }
    fun clueIsConfirmed(uploadState: String, partsReconciled: Boolean, hasLegacyIds: Boolean): Boolean? =
        call { uniffi.r2c_ffi.clueIsConfirmed(uploadState, partsReconciled, hasLegacyIds) }
    fun clueMayAutoUpload(uploadState: String, confirmed: Boolean, remotelyDeleted: Boolean): Boolean? =
        call { uniffi.r2c_ffi.clueMayAutoUpload(uploadState, confirmed, remotelyDeleted) }
    fun clueDecideProbe(confirmed: Boolean, marker: Boolean, media: Boolean, link: Boolean): String? =
        call { uniffi.r2c_ffi.clueDecideProbe(confirmed, marker, media, link) }
    fun clueNeedsAutoReverify(uploadState: String, partsReconciled: Boolean): Boolean? =
        call { uniffi.r2c_ffi.clueNeedsAutoReverify(uploadState, partsReconciled) }
    fun clueWakeStartOwner(ownerActive: Boolean): Boolean? = call { uniffi.r2c_ffi.clueWakeStartOwner(ownerActive) }
    fun clueFolderIdForSend(initialReadCompleted: Boolean, cached: String?, ensured: String?): String? =
        call { uniffi.r2c_ffi.clueFolderIdForSend(initialReadCompleted, cached, ensured) }
    fun clueNormalizedFolderName(name: String?): String? = call { uniffi.r2c_ffi.clueNormalizedFolderName(name) }
    fun clueFolderTitlesMatch(title: String?, expected: String?): Boolean? = call { uniffi.r2c_ffi.clueFolderTitlesMatch(title, expected) }
    fun clueArchiveFolderName(trackFolderName: String?, dayStamp: String): String? =
        call { uniffi.r2c_ffi.clueArchiveFolderName(trackFolderName, dayStamp) }
    fun clueMediaId(markerId: String): String? = call { uniffi.r2c_ffi.clueMediaId(markerId) }
    fun clueLinkId(markerId: String): String? = call { uniffi.r2c_ffi.clueLinkId(markerId) }
    fun clueMarkerJson(markerId: String, title: String, description: String, createdMs: Long, lat: Double, lon: Double, folderId: String?): String? =
        call { uniffi.r2c_ffi.clueMarkerJson(markerId, title, description, createdMs, lat, lon, folderId) }
    fun clueMediaJson(creator: String): String? = call { uniffi.r2c_ffi.clueMediaJson(creator) }
    fun clueMediaDataJson(creator: String, base64Jpeg: String): String? = call { uniffi.r2c_ffi.clueMediaDataJson(creator, base64Jpeg) }
    fun clueLinkJson(linkId: String, markerId: String, mediaId: String, title: String, description: String, createdMs: Long, lat: Double, lon: Double): String? =
        call { uniffi.r2c_ffi.clueLinkJson(linkId, markerId, mediaId, title, description, createdMs, lat, lon) }
    fun clueLiveTrackJson(liveTrackId: String, label: String, folderId: String?, description: String?, deviceId: String, zoneId: String?): String? =
        call { uniffi.r2c_ffi.clueLiveTrackJson(liveTrackId, label, folderId, description, deviceId, zoneId) }
    fun clueFolderJson(title: String, visible: Boolean, labelVisible: Boolean): String? =
        call { uniffi.r2c_ffi.clueFolderJson(title, visible, labelVisible) }
    fun clueArchiveConfirmed(decision: String, archiveConfirmed: Boolean, hasArchiveId: Boolean): Boolean? =
        call { uniffi.r2c_ffi.clueArchiveConfirmed(decision, archiveConfirmed, hasArchiveId) }
    fun clueMayAutoArchive(confirmed: Boolean, remotelyDeleted: Boolean): Boolean? =
        call { uniffi.r2c_ffi.clueMayAutoArchive(confirmed, remotelyDeleted) }
    fun clueShowsInAwaitingInbox(decision: String, confirmed: Boolean): Boolean? =
        call { uniffi.r2c_ffi.clueShowsInAwaitingInbox(decision, confirmed) }
    fun clueMayAttachLiveTrack(id: String, createdByThisTablet: Boolean, alreadyArchived: Boolean): Boolean? =
        call { uniffi.r2c_ffi.clueMayAttachLiveTrack(id, createdByThisTablet, alreadyArchived) }
    fun clueShapeIdForArchive(currentId: String, createdByThisTablet: Boolean, alreadyArchived: Boolean, minted: String): String? =
        call { uniffi.r2c_ffi.clueShapeIdForArchive(currentId, createdByThisTablet, alreadyArchived, minted) }
    fun clueFlightAlreadyStarted(publicationStarted: Boolean, interruptedPresent: Boolean): Boolean? =
        call { uniffi.r2c_ffi.clueFlightAlreadyStarted(publicationStarted, interruptedPresent) }
    fun clueRestartShouldRecover(startedOnMap: Boolean, journalPointCount: Int, liveTrackId: String): Boolean? =
        call { uniffi.r2c_ffi.clueRestartShouldRecover(startedOnMap, journalPointCount, liveTrackId) }
    fun clueRestartUploadOnce(mayAutoPublish: Boolean, requiresHold: Boolean): Boolean? =
        call { uniffi.r2c_ffi.clueRestartUploadOnce(mayAutoPublish, requiresHold) }
    fun clueAwaitingFinishDecision(decision: String, mapNonempty: Boolean, publicationStarted: Boolean, ownershipReview: Boolean, automaticBlocked: Boolean): String? =
        call { uniffi.r2c_ffi.clueAwaitingFinishDecision(decision, mapNonempty, publicationStarted, ownershipReview, automaticBlocked) }
    fun clueShapeArchiveJson(shapeId: String, title: String, folderId: String, updated: String, coordinatesJson: String, pointCount: Int, description: String?): String? =
        call { uniffi.r2c_ffi.clueShapeArchiveJson(shapeId, title, folderId, updated, coordinatesJson, pointCount, description) }
    fun clueAwaitingInitialDecision(mapNonempty: Boolean, automaticBlocked: Boolean): String? =
        call { uniffi.r2c_ffi.clueAwaitingInitialDecision(mapNonempty, automaticBlocked) }
    fun clueAwaitingColdLoadDecision(decision: String, publicationStarted: Boolean): String? =
        call { uniffi.r2c_ffi.clueAwaitingColdLoadDecision(decision, publicationStarted) }
    fun clueAwaitingCanBindOpenReview(finished: Boolean, decision: String, mapEmpty: Boolean, ownershipReview: Boolean, automaticBlocked: Boolean, connectedMapNonempty: Boolean): Boolean? =
        call { uniffi.r2c_ffi.clueAwaitingCanBindOpenReview(finished, decision, mapEmpty, ownershipReview, automaticBlocked, connectedMapNonempty) }
    fun clueAwaitingOperatorDecision(mapPresent: Boolean): String? =
        call { uniffi.r2c_ffi.clueAwaitingOperatorDecision(mapPresent) }
    fun caltopoTeamUsable(teamCredentialsPresent: Boolean, teamAccessRefused: Boolean): Boolean? =
        call { uniffi.r2c_ffi.caltopoTeamUsable(teamCredentialsPresent, teamAccessRefused) }
    fun caltopoInitialUsesPersonal(stored: Boolean, teamCredentialsPresent: Boolean): Boolean? =
        call { uniffi.r2c_ffi.caltopoInitialUsesPersonal(stored, teamCredentialsPresent) }
    fun caltopoResolveRestoredProfileId(lastSelected: String, personalAvailable: Boolean, defaultTeam: String, knownTeams: List<String>): String? =
        call { uniffi.r2c_ffi.caltopoResolveRestoredProfileId(lastSelected, personalAvailable, defaultTeam, knownTeams) }
    fun caltopoResolveOpenProfileId(lastSelected: String, personalAvailable: Boolean, defaultTeam: String, knownTeams: List<String>, teamUsable: Boolean): String? =
        call { uniffi.r2c_ffi.caltopoResolveOpenProfileId(lastSelected, personalAvailable, defaultTeam, knownTeams, teamUsable) }
    fun caltopoIsUnavailable(code: Int, timedOut: Boolean): Boolean? =
        call { uniffi.r2c_ffi.caltopoIsUnavailable(code, timedOut) }
    fun caltopoErrorMessage(code: Int, personal: Boolean, timedOut: Boolean): String? =
        call { uniffi.r2c_ffi.caltopoErrorMessage(code, personal, timedOut) }
    fun caltopoIsGoogleSignIn(raw: String): Boolean? =
        call { uniffi.r2c_ffi.caltopoIsGoogleSignIn(raw) }
    fun caltopoAllowsEmbedded(raw: String): Boolean? =
        call { uniffi.r2c_ffi.caltopoAllowsEmbedded(raw) }
    fun caltopoIsFullMapRead(method: String, path: String): Boolean? =
        call { uniffi.r2c_ffi.caltopoIsFullMapRead(method, path) }
    fun caltopoMapKey(origin: String, path: String): String? =
        call { uniffi.r2c_ffi.caltopoMapKey(origin, path) }
    fun caltopoMarkerAfterDelete(deleteCode: Int, deleteAcceptedAsHttpSuccess: Boolean): uniffi.r2c_ffi.MarkerAfterDelete? =
        call { uniffi.r2c_ffi.caltopoMarkerAfterDelete(deleteCode, deleteAcceptedAsHttpSuccess) }
    fun caltopoMarkerAfterVerify(absent: Boolean): Boolean? =
        call { uniffi.r2c_ffi.caltopoMarkerAfterVerify(absent) }
    fun caltopoCleanupDelayMs(attempts: Int): Long? =
        call { uniffi.r2c_ffi.caltopoCleanupDelayMs(attempts) }
    fun caltopoCleanupClearJournal(httpStatus: Int, verifiedSuccess: Boolean): Boolean? =
        call { uniffi.r2c_ffi.caltopoCleanupClearJournal(httpStatus, verifiedSuccess) }
    fun caltopoCleanupIdPrefix(id: String): String? =
        call { uniffi.r2c_ffi.caltopoCleanupIdPrefix(id) }
    fun caltopoPhotoMediaReady(idMatches: Boolean, ownerMatches: Boolean, mediaIsReady: Boolean, filesize: Long): Boolean? =
        call { uniffi.r2c_ffi.caltopoPhotoMediaReady(idMatches, ownerMatches, mediaIsReady, filesize) }
    fun caltopoFullArtifactRefreshRequired(lastSync: Long, manualReload: Boolean): Boolean? =
        call { uniffi.r2c_ffi.caltopoFullArtifactRefreshRequired(lastSync, manualReload) }
    fun caltopoDestinationScope(personalAccountId: String?, teamId: String): String? =
        call { uniffi.r2c_ffi.caltopoDestinationScope(personalAccountId, teamId) }
    fun notamIsStale(lastSuccessfulAtMs: Long, nowMs: Long, refreshIntervalSeconds: Int): Boolean? =
        call { uniffi.r2c_ffi.notamIsStale(lastSuccessfulAtMs, nowMs, refreshIntervalSeconds) }
    fun notamSeverityRank(severity: String): Int? =
        call { uniffi.r2c_ffi.notamSeverityRank(severity) }
    fun notamKeepInRadius(intersects: Boolean, distanceNm: Double?, radiusStatuteMiles: Int): Boolean? =
        call { uniffi.r2c_ffi.notamKeepInRadius(intersects, distanceNm, radiusStatuteMiles) }
    fun notamChipSeverity(hasDanger: Boolean, hasCautionOrIntersect: Boolean, configured: Boolean, hasError: Boolean, empty: Boolean): String? =
        call { uniffi.r2c_ffi.notamChipSeverity(hasDanger, hasCautionOrIntersect, configured, hasError, empty) }
    fun notamChipLabel(loading: Boolean, configured: Boolean, hasError: Boolean, noticeCount: Int, restrictedDistance: String?, noticeDistance: String?): String? =
        call { uniffi.r2c_ffi.notamChipLabel(loading, configured, hasError, noticeCount, restrictedDistance, noticeDistance) }
    fun notamInferSeverity(title: String, rawText: String, intersectsPilotBubble: Boolean, horizontalIntersects: Boolean, verticallyIntersects: Boolean?): String? =
        call { uniffi.r2c_ffi.notamInferSeverity(title, rawText, intersectsPilotBubble, horizontalIntersects, verticallyIntersects) }
    fun landSeverity(waitingForLocation: Boolean, containsRestricted: Boolean, intersects: Boolean, hasError: Boolean): String? =
        call { uniffi.r2c_ffi.landSeverity(waitingForLocation, containsRestricted, intersects, hasError) }
    fun landChipLabel(loading: Boolean, waitingForLocation: Boolean, containsRestricted: Boolean, nearbyCount: Int, hasError: Boolean): String? =
        call { uniffi.r2c_ffi.landChipLabel(loading, waitingForLocation, containsRestricted, nearbyCount, hasError) }
    fun airspaceRetryDelayMs(failuresAfter: Int): Long? =
        call { uniffi.r2c_ffi.airspaceRetryDelayMs(failuresAfter) }
    fun configNeedsApply(remoteVersionMs: Long, localVersionMs: Long, readinessSchemaVersion: Int, hasTeamCredentials: Boolean, appliedByAppVersion: String?, currentAppVersion: String): Boolean? =
        call { uniffi.r2c_ffi.configNeedsApply(remoteVersionMs, localVersionMs, readinessSchemaVersion, hasTeamCredentials, appliedByAppVersion, currentAppVersion) }
    fun configAppVersionLabel(shortVersion: String, build: String): String? =
        call { uniffi.r2c_ffi.configAppVersionLabel(shortVersion, build) }
    fun alertsAltitudeColor(aglFt: Double?, limitFt: Double): String? =
        call { uniffi.r2c_ffi.alertsAltitudeColor(aglFt, limitFt) }
    fun alertsDistanceColor(rangeFt: Double?, limitFt: Double): String? =
        call { uniffi.r2c_ffi.alertsDistanceColor(rangeFt, limitFt) }
    fun alertsProximityColor(separationFt: Double?, thresholdFt: Double, activelyAlerting: Boolean): String? =
        call { uniffi.r2c_ffi.alertsProximityColor(separationFt, thresholdFt, activelyAlerting) }
    fun alertsProximityAlarmAnnounced(activeId: Long?, announcedId: Long?, suspended: Boolean): Boolean? =
        call { uniffi.r2c_ffi.alertsProximityAlarmAnnounced(activeId, announcedId, suspended) }
    fun alertsWifiColor(signalPercent: Int?, weakThresholdPercent: Int): String? =
        call { uniffi.r2c_ffi.alertsWifiColor(signalPercent, weakThresholdPercent) }
    fun alertsBridgeColor(secondsSinceLastPing: Double?, monitoringActive: Boolean, lossThresholdSeconds: Double): String? =
        call { uniffi.r2c_ffi.alertsBridgeColor(secondsSinceLastPing, monitoringActive, lossThresholdSeconds) }
    fun alertsDroneSignalLossColor(isAlerting: Boolean): String? =
        call { uniffi.r2c_ffi.alertsDroneSignalLossColor(isAlerting) }
    fun alertsVideoColor(pendingRequest: Boolean): String? =
        call { uniffi.r2c_ffi.alertsVideoColor(pendingRequest) }
    fun ridParseMessage(data: ByteArray): String? =
        call { uniffi.r2c_ffi.ridParseMessage(data) }
    fun mediamtxDesiredRecord(captureEnabled: Boolean, storageBlocked: Boolean, rootPresent: Boolean): Boolean? =
        call { uniffi.r2c_ffi.mediamtxDesiredRecord(captureEnabled, storageBlocked, rootPresent) }
    fun mediamtxRecordingMatches(currentRecord: Boolean, targetRecord: Boolean, rootsEqual: Boolean): Boolean? =
        call { uniffi.r2c_ffi.mediamtxRecordingMatches(currentRecord, targetRecord, rootsEqual) }
    fun mediamtxRetryDelayMs(index: Int): Long? =
        call { uniffi.r2c_ffi.mediamtxRetryDelayMs(index) }
    fun mediamtxPatchBody(record: Boolean, recordPath: String?): String? =
        call { uniffi.r2c_ffi.mediamtxPatchBody(record, recordPath) }
    fun mediamtxShouldApplyLifecycle(eventType: String, publisherConnId: String?): Boolean? =
        call { uniffi.r2c_ffi.mediamtxShouldApplyLifecycle(eventType, publisherConnId) }
    fun mediamtxShouldStopForRtmpDiagnostic(phase: String, publisherConnId: String?): Boolean? =
        call { uniffi.r2c_ffi.mediamtxShouldStopForRtmpDiagnostic(phase, publisherConnId) }
    fun mediamtxParseLine(stateJson: String, line: String): String? =
        call { uniffi.r2c_ffi.mediamtxParseLine(stateJson, line) }

    private inline fun <T> call(block: () -> T): T? {
        if (!available) return null
        return try {
            block()
        } catch (_: Throwable) {
            available = false
            null
        }
    }

    private fun tryLoad(): Boolean {
        return try {
            uniffi.r2c_ffi.r2cCoreVersion()
            true
        } catch (_: Throwable) {
            false
        }
    }
}
