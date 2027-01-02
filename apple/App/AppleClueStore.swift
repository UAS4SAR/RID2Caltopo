import Foundation
import ImageIO
import R2CCore
import UIKit

private struct ClueUploadAttemptTimeout: Error {
    let kind: Kind
    enum Kind: String {
        case send
        case submit
    }
}

/// Save refusals that must reach the operator in plain words.
enum AppleClueSaveError: LocalizedError {
    /// Every clue belongs to a flight; there is no day-only save path.
    case flightRequired

    var errorDescription: String? {
        switch self {
        case .flightRequired: "Clue needs a flight; it was not saved."
        }
    }
}

struct PendingClueUploadRow: Identifiable, Equatable, Sendable {
    let id: UUID
    let title: String
    let designator: String
    let capturedAt: Date
    let uploadAttempts: Int
    let lastErrorPlain: String
    let mapName: String
    let mapID: String
    let credentialProfile: String
    /// True when lastUploadError means the JPEG is gone (badge + marker-only upload).
    let photoMissing: Bool
}

struct AppleClueDraft: Sendable {
    let capturedAt: Date
    let aircraftID: String
    let designator: String
    let droneLatitude: Double
    let droneLongitude: Double
    let droneAltitudeMeters: Double?
    let clueLatitude: Double
    let clueLongitude: Double
    let clueAltitudeMeters: Double?
    let headingDegrees: Double?
    let aglMeters: Double?
    let atoMeters: Double?
    let gimbalAngleDegrees: Double
    let title: String
    let description: String
    /// Waypoint binding computed by the clue form (nil only for demo clues).
    var binding: ClueBinding? = nil
    /// True when Submit already published a DEM ray-march / nadir-DEM point.
    var terrainProjectionApplied: Bool = false
    /// Projection height used at Submit (AGL/ATO/DEM-recovered); drives post-save refine.
    var projectionHeightMeters: Double? = nil
    var terrainReferenceLatitude: Double? = nil
    var terrainReferenceLongitude: Double? = nil
    var relativeUpMeters: Double? = nil
}

@MainActor
final class AppleClueStore: ObservableObject {
    @Published private(set) var records: [OperationalClueRecord] = [] {
        didSet { reviewRevision &+= 1 }
    }
    @Published private(set) var reviewRevision = 0
    @Published private(set) var status = "No local clues"
    @Published private(set) var pendingUploadCount = 0
    @Published private(set) var pendingUploadRows: [PendingClueUploadRow] = []
    /// Brief status for Retry now / Upload as new ("Retrying…", then success or plain error).
    @Published private(set) var pendingUploadActionFeedback: String?

    private let disk = OperationalWorkQueue(label: "org.ncssar.clues.disk")
    private var initialLoad: Task<Void, Never>?
    private var indexLoadFailed = false
    private var indexRevision = 0
    private let root: URL
    private var personalLogin = false
    private var client: CaltopoLiveClient?
    private var teamID = ""
    private var mapID = ""
    private var mapTitle = ""
    private var credentialProfile = ""
    private var configurationGeneration = 0
    private var trackFolderName = "Drone Tracks"
    private var trackFolderID: String?
    private var folderResolver = CaltopoTrackFolderResolver()
    private var uploadTasks: [UUID: Task<Void, Never>] = [:]
    /// Accuracy-ring Shape uploads, one task per clue. Ticket keeps a finished task from clearing a replacement.
    private var ringTasks: [UUID: Task<Void, Never>] = [:]
    private var ringTickets: [UUID: Int] = [:]
    /// Clue ids whose marker folder move has not finished. The ring waits, then posts into that folder.
    private var clueFolderMoves: Set<UUID> = []
    /// Folder the clue marker was sent with, or landed in after the move. Empty means settled with none.
    private var settledClueFolders: [UUID: String] = [:]
    private var loggedRingSkips = Set<String>()

    private func logRingSkip(_ clueID: String, _ reason: String) {
        let key = clueID + "|" + reason
        if loggedRingSkips.contains(key) { return }
        loggedRingSkips.insert(key)
        AppleLog.info("Clue", BtrxAccuracyRing.ringSkipped(clueID, reason: reason))
    }
    private var ringTicketSerial = 0
    /// Pending ring rows: attempts and the text shown in the pending-uploads list.
    private var accuracyRingNotes: [UUID: (attempts: Int, error: String)] = [:]
    private var integrityScanDone = false
    /// User-deleted ids — refuse resurrecting writes and drop them from reload/merge.
    private var deletedIds: Set<UUID> = []
    /// Consecutive identical permanent 4xx fingerprints per clue (auto-retry bound).
    private var permanentFailureStreak: [UUID: (fingerprint: String, count: Int)] = [:]
    /// Shared with the track publisher so clue and track folder creation stay one path.
    var ensureMapArtifacts: ((CaltopoMapArtifactReason) async throws -> String)?
    /// Cached folder id for clue send / later move (never blocks Submit).
    var cachedTrackFolderID: (() async -> String?)?
    /// Clue uploads only: wait for the connect full-map read (bounded).
    var awaitInitialFullReadForClue: ((TimeInterval) async -> Bool)?
    /// Called after a clue is saved or deleted, so a finished flight's KMZ can be rebuilt.
    var clueChanged: ((OperationalClueRecord) -> Void)?

    init(fileManager: FileManager = .default) {
        let documents = fileManager.urls(for: .documentDirectory, in: .userDomainMask).first
            ?? fileManager.temporaryDirectory
        root = documents.appendingPathComponent("RID2Caltopo/FlightStorage", isDirectory: true)
        let root = self.root, disk = self.disk
        initialLoad = Task { [weak self] in
            do {
                let loaded = try await disk.run { () -> (records: [OperationalClueRecord], deleted: Set<UUID>, migration: String?) in
                    // Day-level → per-flight folders (idempotent, worker only). A failed pass keeps
                    // the originals; the index loader reads both layouts, so loading still proceeds.
                    var migration: String?
                    do {
                        let result = try AppleClueFlightFolderMigration.migrateIfNeeded(root: root)
                        if result.records > 0 {
                            migration = "Migrated clues into flight folders count=\(result.records) flights=\(result.flights) recovered=\(result.recoveredFlightIDs)"
                        }
                    } catch {
                        migration = "Flight-folder migration deferred; originals retained: \(error.localizedDescription)"
                    }
                    let deleted = OperationalClueDeletionTombstone.load(root: root)
                    let records = OperationalClueDeletionTombstone.excludingDeleted(
                        try OperationalClueIndex.load(root: root),
                        deleted: deleted
                    )
                    return (records, deleted, migration)
                }
                guard let self else { return }
                if let message = loaded.migration { AppleLog.info("Clue", message) }
                self.deletedIds = loaded.deleted
                self.records = loaded.records
                self.accuracyRingNotes = await self.loadAccuracyRingNotes()
                self.updateStatus()
                // Integrity scan must not block clue Submit. Run it after the index is ready.
                Task { [weak self] in await self?.performDurabilityIntegrityScan() }
            } catch {
                guard let self else { return }
                self.indexLoadFailed = true
                self.status = "Saved clue history could not be read. Its files have been kept; reconnect storage and restart to retry."
                AppleLog.error("Clue", "Index loading failed; writes disabled: \(error)")
            }
        }
    }

    deinit {
        uploadTasks.values.forEach { $0.cancel() }
        ringTasks.values.forEach { $0.cancel() }
    }

    func configure(
        _ configuration: AppleCaltopoConfiguration,
        trackFolderName: String = "Drone Tracks",
        mapTitle: String = "",
        credentialProfile: String = ""
    ) {
        uploadTasks.values.forEach { $0.cancel() }
        uploadTasks.removeAll()
        cancelAccuracyRingUploads()
        permanentFailureStreak.removeAll()
        configurationGeneration += 1
        personalLogin = configuration.personalSessionID != nil
        mapID = configuration.mapID
        teamID = configuration.publicationScope
        self.mapTitle = mapTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        self.credentialProfile = credentialProfile.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? (personalLogin ? "Personal" : "Team")
            : credentialProfile.trimmingCharacters(in: .whitespacesAndNewlines)
        self.trackFolderName = trackFolderName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "Drone Tracks"
            : trackFolderName.trimmingCharacters(in: .whitespacesAndNewlines)
        trackFolderID = nil
        folderResolver = CaltopoTrackFolderResolver()
        guard let live = configuration.liveConfiguration, !teamID.isEmpty else {
            client = nil
            updateStatus()
            if !indexLoadFailed {
                status = records.isEmpty
                    ? "No local clues"
                    : "\(records.count) local clues; CalTopo upload not configured"
            }
            return
        }
        do {
            client = try CaltopoLiveClient(configuration: live)
            let generation = configurationGeneration
            Task { await self.resumePendingUploads(generation: generation) }

        } catch {
            client = nil
            status = "Clues local; CalTopo configuration failed"
        }
    }

    /// Network-path wake and startup: re-enqueue pending/failed uploads without reconfiguring.
    func resume() {
        guard client != nil, !teamID.isEmpty else { return }
        if !AppleNetworkDiagnosticCenter.shared.internetAvailable {
            AppleLog.info("Clue", "resumePendingUploads: deferred offline")
            return
        }
        let generation = configurationGeneration
        Task {
            await client?.cancelInFlightForConnectivityRestore()
            await resumePendingUploads(generation: generation)
        }
    }

    /// Best-effort pending-clue upload wake before map disconnect drops the client
    /// (matches Android `flushPendingCluesBestEffort`).
    func flushPendingBestEffort() {
        guard client != nil, !teamID.isEmpty else { return }
        AppleLog.info("Clue", "flushPendingBestEffort pending=\(pendingUploadCount)")
        resume()
    }

    /// Pending-chip Retry now: immediate, not throttled by backoff. Feedback is plain words.
    func retryPendingUploadsNow() {
        AppleLog.info("Clue", "retryPendingUploadsNow pending=\(pendingUploadCount)")
        cancelAccuracyRingUploads()
        pendingUploadActionFeedback = "Retrying…"
        let pendingIDs = records
            .filter { $0.uploadState == .pending || $0.uploadState == .failed || $0.uploadState == .uploading }
            .map(\.id)
        for id in pendingIDs {
            uploadTasks[id]?.cancel()
            uploadTasks.removeValue(forKey: id)
            permanentFailureStreak.removeValue(forKey: id)
            mutate(id) { value in
                if value.uploadState != .published && value.uploadState != .localOnly {
                    value.uploadState = .pending
                    if CluePhotoUploadPolicy.stopsAutoRetry(value.lastUploadError) {
                        value.lastUploadError = nil
                    }
                }
            }
        }
        // Allow one more published-parts re-verify for this connect.
        for record in records where record.uploadState == .published && (record.caltopoPartsReconciled == true) {
            mutate(record.id) { value in
                if CluePartsReconcilePolicy.clearReconciledOnRetry(partsReconciled: value.caltopoPartsReconciled == true) {
                    value.caltopoPartsReconciled = false
                }
            }
        }
        Task { try? await persistIndex() }
        updateStatus()
        // Force one more published-parts re-verify for this connect after clearing flags.
        configurationGeneration += 1
        let generation = configurationGeneration
        Task {
            await client?.cancelInFlightForConnectivityRestore()
            await resumePendingUploads(generation: generation)
        }
        Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(2))
            guard let self else { return }
            if self.pendingUploadCount == 0 {
                self.pendingUploadActionFeedback = "Uploaded"
            } else if let first = self.pendingUploadRows.first {
                self.pendingUploadActionFeedback = first.lastErrorPlain
            }
        }
    }

    /// Upload as a brand-new CalTopo marker (new marker + media ids); local record id unchanged.
    /// When the photo is missing, posts a marker-only update instead of a full photo upload.
    func uploadPendingClueAsNewMarker(_ id: UUID) {
        guard let record = records.first(where: { $0.id == id }),
              record.uploadState != .published, record.uploadState != .localOnly else { return }
        pendingUploadActionFeedback = "Retrying…"
        uploadTasks[id]?.cancel()
        uploadTasks.removeValue(forKey: id)
        permanentFailureStreak.removeValue(forKey: id)
        let freshMarker = UUID()
        let freshMedia = UUID()
        let photoMissingFlag = CluePhotoUploadPolicy.isPhotoMissing(record.lastUploadError)
        mutate(id) { value in
            value.caltopoMarkerID = freshMarker.uuidString.lowercased()
            value.caltopoMediaID = freshMedia
            value.uploadState = .pending
            if !photoMissingFlag {
                value.lastUploadError = nil
            }
        }
        Task { try? await persistIndex() }
        updateStatus()
        AppleLog.info("Clue", "Clue upload as new marker id=\(id) marker=\(freshMarker)")
        if photoMissingFlag {
            Task { [weak self] in
                guard let self else { return }
                guard let updated = self.records.first(where: { $0.id == id }) else { return }
                let result = await self.handleMissingCluePhoto(
                    id: id, record: updated, forceMarkerUpload: true)
                if result == "marker-without-photo" {
                    self.pendingUploadActionFeedback = "Uploaded"
                } else if let first = self.pendingUploadRows.first(where: { $0.id == id }) {
                    self.pendingUploadActionFeedback = first.lastErrorPlain
                } else {
                    self.pendingUploadActionFeedback = CluePhotoUploadPolicy.photoMissingMessage
                }
            }
            return
        }
        let imageURL = imageURL(for: record)
        Task { [weak self] in
            guard let self else { return }
            let exists = (try? await self.disk.run {
                FileManager.default.fileExists(atPath: imageURL.path)
            }) ?? false
            if exists {
                self.enqueueUpload(id)
                return
            }
            guard let updated = self.records.first(where: { $0.id == id }) else { return }
            let result = await self.handleMissingCluePhoto(
                id: id, record: updated, forceMarkerUpload: true)
            if result == "marker-without-photo" {
                self.pendingUploadActionFeedback = "Uploaded"
            } else if let first = self.pendingUploadRows.first(where: { $0.id == id }) {
                self.pendingUploadActionFeedback = first.lastErrorPlain
            } else {
                self.pendingUploadActionFeedback = CluePhotoUploadPolicy.photoMissingMessage
            }
        }
    }

    /// Don't Publish path: stop auto-upload; keep the local photo and metadata (never deletes).
    func dismissPendingClueKeepLocal(_ id: UUID) {
        uploadTasks[id]?.cancel()
        uploadTasks.removeValue(forKey: id)
        permanentFailureStreak.removeValue(forKey: id)
        mutate(id) { value in
            value.uploadState = .localOnly
            value.lastUploadError = nil
        }
        Task { try? await persistIndex() }
        updateStatus()
        AppleLog.info("Clue", "Clue dismiss keep local id=\(id)")
    }

    /// Permanent discard from the pending sheet: tombstone + delete local photo (survives restart).
    func discardPendingClue(_ id: UUID) {
        Task { _ = await delete(id) }
    }

    func resumePendingUploads(generation: Int) async {
        await initialLoad?.value
        guard generation == configurationGeneration else { return }
        // Pending Submit uploads first — never wait on re-verify of already-published clues.
        // Reconcile each pending id before enqueue so a prior client timeout that still landed
        // on CalTopo clears pending without risking a duplicate feature.
        let pendingIDs = ClueTrackDurabilityIntegrity.pendingUploadIDs(in: records)
        for id in pendingIDs {
            guard generation == configurationGeneration else { return }
            if await reconcileUploadedClue(id: id) { continue }
            enqueueUpload(id)
        }
        guard generation == configurationGeneration else { return }
        // One-shot published-parts repair for this connect; skips already-reconciled rows.
        await reverifyRecentPublishedClues()
        guard generation == configurationGeneration else { return }
        // Geometry edits deferred while upload was in flight, or failed edits.
        await flushPendingPublishedClueTerrainEdits()
        guard generation == configurationGeneration else { return }
        enqueueAccuracyRingUploads()
        let decisions: [AwaitingMapFlight]
        do {
            decisions = try await disk.run {
                let journalURL = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("awaiting-map-flights.json")
                return try AwaitingMapFlightJournal.readSavedEntries(fileURL: journalURL)
            }
        } catch {
            AppleLog.warning(
                "Clue",
                "Awaiting-map journal unavailable; connected-map clues still upload. \(error.localizedDescription)"
            )
            updateStatus()
            return
        }
        guard generation == configurationGeneration else { return }
        for flight in decisions where ["publish", "queued"].contains(flight.decision) && flight.mapID == mapID && flight.teamID == teamID {
            guard generation == configurationGeneration else { return }
            await bindAwaitingFlight(flight, mapID: mapID, teamID: teamID)
        }
        updateStatus()
    }

    @discardableResult
    func save(_ draft: AppleClueDraft, jpegData: Data, publishToCaltopo: Bool) async throws -> OperationalClueRecord {
        let saveStarted = Date()
        guard !jpegData.isEmpty else { throw CocoaError(.fileWriteUnknown) }
        // Every clue belongs to a flight; refuse before any file is written.
        guard let flightID = draft.binding?.flightID?.trimmingCharacters(in: .whitespacesAndNewlines),
              !flightID.isEmpty, AppleClueFlightFolder.folderName(flightID: flightID) != nil else {
            AppleLog.warning("Clue", "Clue save refused: no flight binding")
            throw AppleClueSaveError.flightRequired
        }
        // Index load only — never wait on the durability integrity scan.
        if let initialLoad {
            let loadFinished = await withTaskGroup(of: Bool.self) { group in
                group.addTask { await initialLoad.value; return true }
                group.addTask {
                    try? await Task.sleep(for: .milliseconds(250))
                    return false
                }
                let first = await group.next() ?? false
                group.cancelAll()
                return first
            }
            if !loadFinished {
                AppleLog.warning("Clue", "Clue save stage=index-load-timeout elapsedMs=\(Int(Date().timeIntervalSince(saveStarted) * 1_000)); continuing with in-memory index")
            }
        }
        guard !indexLoadFailed else { throw CocoaError(.fileReadUnknown) }
        AppleLog.info("Clue", "Clue save stage=bound elapsedMs=\(Int(Date().timeIntervalSince(saveStarted) * 1_000)) publishWithoutTerrainWait=true")
        let id = UUID()
        // Nest under the day that holds this flight's logs: `<day>/<flightId>/<id>.jpg`.
        let day = AppleClueFlightFolder.resolveDay(flightID: flightID, existing: records, now: Date())
        guard let imageFilename = AppleClueFlightFolder.relativePath(
                day: day, flightID: flightID, filename: "\(id.uuidString.lowercased()).jpg"),
              let thumbnailFilename = AppleClueFlightFolder.relativePath(
                day: day, flightID: flightID, filename: "\(id.uuidString.lowercased())-thumb.jpg")
        else { throw AppleClueSaveError.flightRequired }
        let flightDirectory = AppleClueFlightFolder.directory(ofRelativePath: imageFilename)
        let root = self.root
        // Prefer connected-map destination without disk journal when possible.
        let flightDestination: (map: String?, team: String?)
        if publishToCaltopo {
            if !mapID.isEmpty && !teamID.isEmpty {
                flightDestination = (mapID, teamID)
            } else {
                flightDestination = (try? await withTimeout(seconds: 0.2) {
                    try await self.publicationDestination(for: draft)
                }) ?? (nil, nil)
            }
        } else {
            flightDestination = (nil, nil)
        }
        AppleLog.info("Clue", "Clue save stage=image-prepared elapsedMs=\(Int(Date().timeIntervalSince(saveStarted) * 1_000)) bytes=\(jpegData.count)")
        // Durable image first. Thumbnail is filled after Local clue saved / upload enqueue.
        try await disk.run {
            try FileManager.default.createDirectory(at: root.appendingPathComponent(flightDirectory, isDirectory: true), withIntermediateDirectories: true)
            // Never wait on Flight Storage directory walks / purge (Android prepareAppPrivateWrite).
            AppleFlightStorage.prepareAppPrivateWrite(Int64(jpegData.count))
            try jpegData.write(to: root.appendingPathComponent(imageFilename), options: .atomic)
            // Placeholder thumb so the index row is valid; replaced asynchronously.
            try jpegData.write(to: root.appendingPathComponent(thumbnailFilename), options: .atomic)
        }
        let record = OperationalClueRecord(
            id: id,
            capturedAt: draft.capturedAt,
            aircraftID: draft.aircraftID,
            designator: draft.designator,
            droneLatitude: draft.droneLatitude,
            droneLongitude: draft.droneLongitude,
            droneAltitudeMeters: draft.droneAltitudeMeters,
            clueLatitude: draft.clueLatitude,
            clueLongitude: draft.clueLongitude,
            clueAltitudeMeters: draft.clueAltitudeMeters,
            headingDegrees: RidHeading.normalized(draft.headingDegrees),
            aglMeters: draft.aglMeters,
            atoMeters: draft.atoMeters,
            gimbalAngleDegrees: draft.gimbalAngleDegrees,
            title: draft.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "Local marker" : draft.title,
            clueDescription: draft.description,
            imageFilename: imageFilename,
            thumbnailFilename: thumbnailFilename,
            uploadState: publishToCaltopo ? .pending : .localOnly,
            destinationMapID: publishToCaltopo ? flightDestination.map : nil,
            destinationTeamID: publishToCaltopo ? flightDestination.team : nil,
            destinationMapTitle: publishToCaltopo ? Self.storedMapTitle(
                currentTitle: mapTitle,
                destinationMapID: flightDestination.map,
                connectedMapID: mapID
            ) : nil,
            binding: draft.binding
        )
        records.insert(record, at: 0)
        let mutationRevision = indexRevision + 1
        do { try await persistIndex() }
        catch {
            if indexRevision == mutationRevision { records.removeAll { $0.id == id } }
            throw error
        }
        AppleLog.info(
            "Clue",
            "Clue save stage=durable id=\(id) elapsedMs=\(Int(Date().timeIntervalSince(saveStarted) * 1_000))"
        )
        AppleLog.info(
            "Clue",
            "Local clue saved id=\(id) designator=\(draft.designator) bytes=\(jpegData.count) publish=\(publishToCaltopo) " +
                "binding=\(draft.binding.map { ClueBindingText.formSummary($0) } ?? "none")"
        )
        updateStatus()
        // The binding was fixed at Submit; the upload starts right away.
        if publishToCaltopo {
            enqueueUpload(id)
            AppleLog.info("Clue", "Clue save stage=queued-upload id=\(id) elapsedMs=\(Int(Date().timeIntervalSince(saveStarted) * 1_000))")
        }
        clueChanged?(record)
        // Thumbnail encode stays off the durable/upload critical path.
        let thumbJPEG = jpegData
        let thumbName = thumbnailFilename
        let diskQueue = disk
        Task.detached(priority: .utility) {
            guard let thumb = Self.thumbnailJPEG(from: thumbJPEG), thumb.count != thumbJPEG.count else { return }
            try? await diskQueue.run {
                try thumb.write(to: root.appendingPathComponent(thumbName), options: .atomic)
            }
            AppleLog.info("Clue", "Clue save stage=thumb id=\(id) bytes=\(thumb.count)")
        }
        return record
    }

    /// Clues whose local position was refined while a POST was in flight; edit CalTopo after publish.
    private var pendingCaltopoTerrainEdits: Set<UUID> = []

    /// After Submit published a flat-ground estimate, apply a later S1M ray-march to the local clue and CalTopo marker (edit, not duplicate).
    func applyTerrainProjectionRefine(
        id: UUID,
        projection: OperationalClueProjection,
        format: OperationalCoordinateDisplayFormat = .decimal
    ) async {
        guard projection.terrainProjectionApplied else { return }
        guard let index = records.firstIndex(where: { $0.id == id }) else { return }
        var record = records[index]
        let previousLat = record.clueLatitude
        let previousLon = record.clueLongitude
        let moved = abs(previousLat - projection.latitude) > 1e-7 || abs(previousLon - projection.longitude) > 1e-7
        record.clueLatitude = projection.latitude
        record.clueLongitude = projection.longitude
        record.clueAltitudeMeters = projection.altitudeMeters
        record.clueDescription = OperationalClueDescription.applyingTerrainProjection(
            record.clueDescription,
            projection: projection,
            format: format
        )
        records[index] = record
        try? await persistIndex()
        clueChanged?(record)
        let offset = ClueUploadPosition.offsetMeters(
            clueLatitude: projection.latitude,
            clueLongitude: projection.longitude,
            droneLatitude: record.droneLatitude,
            droneLongitude: record.droneLongitude
        )
        AppleLog.info(
            "Clue",
            ClueUploadPosition.terrainRefineAppliedLogLine(id: id.uuidString, offsetMeters: offset)
        )
        guard moved else { return }
        // Pending uploads re-read coords before POST. Published clues need Marker+MapMediaObject edit.
        // Deferred while upload is in flight so the media link exists before geometry sync.
        if record.uploadState == .published {
            pendingCaltopoTerrainEdits.remove(id)
            await updatePublishedClueGeometry(record)
        } else {
            pendingCaltopoTerrainEdits.insert(id)
        }
    }

    private func flushPendingPublishedClueTerrainEdits() async {
        let pendingIDs = Array(pendingCaltopoTerrainEdits)
        for id in pendingIDs {
            guard let record = records.first(where: { $0.id == id }) else {
                pendingCaltopoTerrainEdits.remove(id)
                continue
            }
            // Deferred refine must wait until publish created the MapMediaObject link.
            guard record.uploadState == .published else { continue }
            pendingCaltopoTerrainEdits.remove(id)
            await updatePublishedClueGeometry(record)
        }
    }

    private func updatePublishedClueGeometry(_ record: OperationalClueRecord) async {
        guard let client,
              let markerID = record.caltopoMarkerID ?? Optional(record.id.uuidString.lowercased()),
              !markerID.isEmpty
        else { return }
        let generation = configurationGeneration
        do {
            let folderID = try? await resolveTrackFolder(using: client)
            guard generation == configurationGeneration else { return }
            try await client.updatePhotoClueGeometry(
                markerID: markerID,
                mediaID: record.caltopoMediaID,
                latitude: record.clueLatitude,
                longitude: record.clueLongitude,
                title: record.title,
                description: record.publishedDescription,
                folderID: folderID,
                createdMilliseconds: Int64(record.capturedAt.timeIntervalSince1970 * 1_000)
            )
            AppleLog.info(
                "Clue",
                "CalTopo clue geometry edited id=\(record.id) marker=\(markerID)"
            )
        } catch {
            // Retry via the pending-upload wake queue once the media link exists.
            pendingCaltopoTerrainEdits.insert(record.id)
            AppleLog.warning(
                "Clue",
                "CalTopo clue geometry edit failed id=\(record.id) error=\(error.localizedDescription)"
            )
        }
    }

    private func repairDriftedCluePhotoGeometry(_ record: OperationalClueRecord) async {
        guard let client else { return }
        let markerID = Self.publishMarkerID(for: record)
        do {
            let repaired = try await client.repairDriftedPhotoClueLink(
                markerID: markerID,
                mediaID: record.caltopoMediaID
            )
            if repaired {
                AppleLog.info("Clue", "Clue photo geometry repaired id=\(record.id)")
            }
        } catch {
            AppleLog.warning(
                "Clue",
                "Clue photo geometry repair failed id=\(record.id) error=\(error.localizedDescription)"
            )
        }
    }

    private func withTimeout<T: Sendable>(
        seconds: Double,
        operation: @escaping @Sendable () async throws -> T
    ) async throws -> T {
        try await withThrowingTaskGroup(of: T.self) { group in
            group.addTask { try await operation() }
            group.addTask {
                try await Task.sleep(for: .seconds(seconds))
                throw CancellationError()
            }
            let value = try await group.next()!
            group.cancelAll()
            return value
        }
    }

    // MARK: Waypoint binding

    /// Stores bindings filled in from an archived flight (late clues saved without one).
    func applyArchivedBindings(_ updated: [OperationalClueRecord]) async {
        var changed: [OperationalClueRecord] = []
        for record in updated {
            guard let index = records.firstIndex(where: { $0.id == record.id }), records[index].binding != record.binding
            else { continue }
            records[index].binding = record.binding
            changed.append(records[index])
        }
        guard !changed.isEmpty else { return }
        try? await persistIndex()
    }

    /// A connected map publishes immediately. Awaiting-map review applies only while no map is connected.
    private func publicationDestination(for draft: AppleClueDraft) async throws -> (map: String?, team: String?) {
        let generation = configurationGeneration
        let selectedMap = mapID, selectedTeam = teamID
        if !selectedMap.isEmpty && !selectedTeam.isEmpty {
            return (selectedMap, selectedTeam)
        }
        let result: (map: String?, team: String?)
        do {
            result = try await disk.run {
                let url = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("awaiting-map-flights.json")
                let flights = try AwaitingMapFlightJournal.readSavedEntries(fileURL: url)
                let captured = draft.binding.map { Date(timeIntervalSince1970: Double($0.captureTimeMs) / 1_000) } ?? draft.capturedAt
                let owner = AwaitingMapClueMatch.owner(clueAircraftID: draft.aircraftID, capturedAt: captured,
                                                      boundFlightID: draft.binding?.flightID, flights: flights)
                if let flight = owner, !flight.finished || flight.id == draft.binding?.flightID, flight.decision != "local" {
                    return (map: flight.mapID.isEmpty ? nil : flight.mapID, team: flight.teamID.isEmpty ? nil : flight.teamID)
                }
                return (map: selectedMap.isEmpty ? nil : selectedMap, team: selectedTeam.isEmpty ? nil : selectedTeam)
            }
        } catch {
            AppleLog.warning(
                "Clue",
                "Awaiting-map destination unavailable; clue keeps the connected map. \(error.localizedDescription)"
            )
            return (selectedMap.isEmpty ? nil : selectedMap, selectedTeam.isEmpty ? nil : selectedTeam)
        }
        guard generation == configurationGeneration else { throw CancellationError() }
        return result
    }


    func bindAwaitingFlight(
        _ flight: AwaitingMapFlight,
        mapID: String,
        teamID: String,
        mapTitle: String? = nil
    ) async {
        await initialLoad?.value
        let trimmedBoundTitle = (mapTitle ?? self.mapTitle)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let boundTitle: String? = trimmedBoundTitle.isEmpty ? nil : trimmedBoundTitle
        // Ownership matching scans complete track geometry. Prepare a snapshot on the
        // worker and retry if another clue changed while it was being prepared.
        var previous: [OperationalClueRecord] = []
        while true {
            let snapshot = records, revision = reviewRevision
            let prepared = await Task.detached(priority: .utility) {
                var next = snapshot
                for index in next.indices where next[index].destinationMapID == nil &&
                        next[index].uploadState != .localOnly && next[index].uploadState != .published &&
                        AwaitingMapClueMatch.matches(next[index], flight: flight) {
                    next[index].destinationMapID = mapID
                    next[index].destinationTeamID = teamID
                    if let boundTitle, !boundTitle.isEmpty {
                        next[index].destinationMapTitle = boundTitle
                    }
                }
                return next
            }.value
            guard !Task.isCancelled else { return }
            guard revision == reviewRevision else { continue }
            previous = snapshot; records = prepared
            break
        }
        let mutationRevision = indexRevision + 1
        do { try await persistIndex() } catch {
            if indexRevision == mutationRevision { records = previous }
            status = "Clue destination could not be saved"; return
        }
        for record in records where record.canAutomaticallyPublish(mapID: self.mapID, teamID: self.teamID) && record.uploadState == .pending {
            enqueueUpload(record.id)
        }
    }

    /// Title known for the destination at save/bind; nil when blank or mismatched.
    private nonisolated static func storedMapTitle(
        currentTitle: String?,
        destinationMapID: String?,
        connectedMapID: String
    ) -> String? {
        let title = (currentTitle ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !title.isEmpty else { return nil }
        let dest = (destinationMapID ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        // Unknown destination yet (awaiting-map): leave title unset until bind.
        guard !dest.isEmpty else { return nil }
        let connected = connectedMapID.trimmingCharacters(in: .whitespacesAndNewlines)
        if connected.isEmpty || dest == connected { return title }
        return nil
    }

    func retry(_ id: UUID) async {
        mutate(id) { record in
            record.uploadState = .pending
            record.lastUploadError = nil
        }
        try? await persistIndex()
        enqueueUpload(id)
    }

    /// Returns true when the clue's photo is gone from this device afterwards.
    @discardableResult
    func delete(_ id: UUID) async -> Bool {
        await initialLoad?.value
        // Cancel in-flight upload first; tombstone before index rewrite so late success cannot resurrect.
        uploadTasks.removeValue(forKey: id)?.cancel()
        ringTasks.removeValue(forKey: id)?.cancel()
        ringTickets.removeValue(forKey: id)
        permanentFailureStreak.removeValue(forKey: id)
        deletedIds.insert(id)
        accuracyRingNotes.removeValue(forKey: id)
        let record = records.first(where: { $0.id == id })
        records.removeAll { $0.id == id }
        updateStatus()
        let image = record.map(imageURL(for:))
        let thumbnail = record.map(thumbnailURL(for:))
        let ringFile = image.map { BtrxAccuracyRingFile.url(beside: $0, clueId: id.uuidString.lowercased()) }
        let root = self.root
        let tombs = deletedIds
        let removed = (try? await disk.run {
            try OperationalClueDeletionTombstone.persist(tombs, root: root)
            if let image { try? FileManager.default.removeItem(at: image) }
            if let thumbnail { try? FileManager.default.removeItem(at: thumbnail) }
            if let ringFile { BtrxAccuracyRingFile.delete(ringFile) }
            return image.map { !FileManager.default.fileExists(atPath: $0.path) } ?? true
        }) ?? false
        try? await persistIndex()
        AppleLog.info("Clue", "Local clue deleted id=\(id)")
        if let record { clueChanged?(record) }
        return removed
    }

    /// Clue photos that belong to an awaiting-map flight (shared rule in AwaitingMapClueMatch).
    func awaitingFlightClues(_ flight: AwaitingMapFlight, otherFlights: [AwaitingMapFlight]) -> [OperationalClueRecord] {
        AwaitingMapClueMatch.ownedClues(records, flight: flight, otherFlights: otherFlights)
    }

    func imageURL(for record: OperationalClueRecord) -> URL {
        root.appendingPathComponent(record.imageFilename)
    }

    func thumbnailURL(for record: OperationalClueRecord) -> URL {
        root.appendingPathComponent(record.thumbnailFilename)
    }

    /// Clues and local markers owned by `flight` (shared ownership rule), oldest first, with photos.
    func archiveClues(
        flight: AwaitingMapClueMatch.Candidate,
        otherFlights: [AwaitingMapClueMatch.Candidate]
    ) async -> [AppleTrackArchiveClue] {
        let snapshot = records, root = self.root
        return (try? await disk.run {
            let candidates = [flight] + otherFlights.filter { $0.id != flight.id }
            let owned = snapshot.filter { AwaitingMapClueMatch.ownerID($0, candidates: candidates) == flight.id }
                .sorted { $0.capturedAt < $1.capturedAt }
            return owned.map { AppleTrackArchiveClue(record: $0, jpegData: try? Data(contentsOf: root.appendingPathComponent($0.imageFilename))) }
        }) ?? []
    }

    /// Every clue of an aircraft, for KMZ rebuilds.
    func clues(aircraftID: String) -> [OperationalClueRecord] {
        let canonical = RidTrackStore.canonicalAircraftID(aircraftID)
        return records.filter { RidTrackStore.canonicalAircraftID($0.aircraftID) == canonical }
    }

    private func enqueueUpload(_ id: UUID) {
        guard uploadTasks[id] == nil else { return }
        guard !deletedIds.contains(id) else { return }
        guard let record = records.first(where: { $0.id == id }) else { return }
        if record.uploadConfirmed || record.caltopoRemotelyDeleted == true {
            AppleLog.info("Clue", "Clue upload skipped confirmed/remotely-deleted id=\(id)")
            return
        }
        guard record.canAutomaticallyPublish(mapID: mapID, teamID: teamID) else {
            AppleLog.warning(
                "Clue",
                "Clue upload skipped id=\(id) reason=destination-mismatch mapId=\(mapID) teamId=\(teamID) storedMap=\(record.destinationMapID ?? "nil") storedTeam=\(record.destinationTeamID ?? "nil") state=\(record.uploadState.rawValue)"
            )
            mutate(id) { $0.lastUploadError = "Waiting for the original map, or review to choose a destination." }
            Task { try? await persistIndex() }
            updateStatus()
            return
        }
        let generation = configurationGeneration
        let destinationTeamID = teamID
        guard client != nil, !teamID.isEmpty else {
            AppleLog.warning(
                "Clue",
                "Clue upload skipped id=\(id) reason=caltopo-not-configured mapId=\(mapID) teamId=\(teamID)"
            )
            mutate(id) { record in
                record.uploadState = .pending
                record.lastUploadError = "CalTopo credentials, team ID, or map are not configured."
            }
            Task { try? await persistIndex() }
            updateStatus()
            return
        }
        uploadTasks[id] = Task { [weak self] in
            guard let self else { return }
            var terminalReason = "loop-exit"
            while !Task.isCancelled && generation == self.configurationGeneration {
                if self.deletedIds.contains(id) {
                    terminalReason = "user-deleted"
                    break
                }
                guard let record = self.records.first(where: { $0.id == id }) else {
                    terminalReason = "record-missing"
                    break
                }
                if record.uploadConfirmed || record.caltopoRemotelyDeleted == true {
                    terminalReason = "confirmed-or-remotely-deleted"
                    break
                }
                if record.uploadState == .published {
                    terminalReason = "already-published"
                    break
                }
                if record.uploadState == .localOnly {
                    terminalReason = "local-only"
                    break
                }
                guard let client = self.client else {
                    terminalReason = "client-nil"
                    break
                }
                let imageURL = self.imageURL(for: record)
                guard let jpeg = try? await self.disk.run({ try Data(contentsOf: imageURL) }) else {
                    terminalReason = await self.handleMissingCluePhoto(id: id, record: record)
                    break
                }
                guard !Task.isCancelled, generation == self.configurationGeneration,
                      self.records.contains(where: { $0.id == id }) else {
                    terminalReason = Task.isCancelled || generation != self.configurationGeneration
                        ? "cancelled-or-reconfigured"
                        : "record-removed"
                    break
                }
                self.mutate(id) { value in
                    value.uploadState = .uploading
                    value.uploadAttempts += 1
                    value.lastUploadError = nil
                }
                try? await self.persistIndex()
                self.updateStatus()
                let attempt = self.records.first(where: { $0.id == id })?.uploadAttempts ?? 1
                do {
                    // Prefer the latest local projection (post-save terrain may have landed during image I/O).
                    guard let latest = self.records.first(where: { $0.id == id }) else {
                        terminalReason = "record-missing"
                        break
                    }
                    // Submit / attempt wall-clock starts here. Folder ensure must not count against
                    // the send budget — that timer starts only when publishPhotoClue is invoked.
                    let attemptStartedAt = Date()
                    let submitDeadlineSeconds = CluePhotoUploadPolicy.submitDeadlineSeconds(jpegBytes: jpeg.count)
                    let sendBudgetSeconds = CluePhotoUploadPolicy.attemptBudgetSeconds(jpegBytes: jpeg.count)
                    AppleLog.info(
                        "Clue",
                        "Clue upload start id=\(id) attempt=\(attempt) mapId=\(self.mapID) teamId=\(destinationTeamID) " +
                            "submitDeadline=\(Int(submitDeadlineSeconds))s sendBudget=\(Int(sendBudgetSeconds))s"
                    )
                    let terrainApplied = ClueUploadPosition.descriptionIndicatesTerrainApplied(latest.clueDescription)
                    AppleLog.info(
                        "Clue",
                        ClueUploadPosition.logLine(
                            id: id.uuidString,
                            source: ClueUploadPosition.source(
                                terrainProjectionApplied: terrainApplied,
                                gimbalPitchDegrees: latest.gimbalAngleDegrees
                            ),
                            offsetMeters: ClueUploadPosition.offsetMeters(
                                clueLatitude: latest.clueLatitude,
                                clueLongitude: latest.clueLongitude,
                                droneLatitude: latest.droneLatitude,
                                droneLongitude: latest.droneLongitude
                            )
                        )
                    )
                    // Before a retry, reconcile: a prior timed-out POST may already be on the map.
                    if attempt > 1, await self.reconcileUploadedClue(id: id, jpeg: jpeg, teamID: destinationTeamID) {
                        terminalReason = "reconciled"
                        break
                    }
                    let publishLatitude = latest.clueLatitude
                    let publishLongitude = latest.clueLongitude
                    let publishTitle = latest.title
                    let publishDescription = latest.publishedDescription
                    let publishMediaID = latest.caltopoMediaID
                    let publishCreatedMs = Int64(latest.capturedAt.timeIntervalSince1970 * 1_000)
                    // Wait for connect adoption (bounded), then use/create Drone Tracks folders.
                    // Timed-out wait without a folder still sends; movePublishedClue repairs later.
                    let folderID = await self.resolveFolderIDForClueSend()
                    let publishMarkerID = Self.publishMarkerID(for: latest)
                    let remainingOverall = submitDeadlineSeconds - Date().timeIntervalSince(attemptStartedAt)
                    guard remainingOverall > 0 else { throw ClueUploadAttemptTimeout(kind: .send) }
                    let sendTimeout = min(sendBudgetSeconds, remainingOverall)
                    AppleLog.info(
                        "Clue",
                        "Clue upload send id=\(id) attempt=\(attempt) folder=\(folderID ?? "none") " +
                            "sendTimeout=\(Int(sendTimeout))s"
                    )
                    let markerID: String = try await withThrowingTaskGroup(of: String.self) { group in
                        group.addTask {
                            try await client.publishPhotoClue(CaltopoPhotoClue(
                                markerID: publishMarkerID,
                                mediaID: publishMediaID,
                                latitude: publishLatitude,
                                longitude: publishLongitude,
                                title: publishTitle,
                                description: publishDescription,
                                createdMilliseconds: publishCreatedMs,
                                jpegData: jpeg,
                                teamID: destinationTeamID,
                                folderID: folderID
                            ))
                        }
                        group.addTask {
                            try await Task.sleep(for: .seconds(sendTimeout))
                            throw ClueUploadAttemptTimeout(kind: .send)
                        }
                        let first = try await group.next()!
                        group.cancelAll()
                        return first
                    }
                    guard !Task.isCancelled, generation == self.configurationGeneration else {
                        terminalReason = "cancelled-after-publish-race"
                        break
                    }
                    self.permanentFailureStreak.removeValue(forKey: id)
                    self.clueFolderMoves.insert(id)
                    defer { self.clueFolderMoves.remove(id) }
                    if let folderID, !folderID.isEmpty { self.settledClueFolders[id] = folderID }
                    self.mutate(id) { value in
                        value.uploadState = .published
                        value.caltopoMarkerID = markerID
                        value.lastUploadError = nil
                        value.caltopoPartsReconciled = true
                    }
                    try? await self.persistIndex()
                    self.updateStatus()
                    AppleLog.info(
                        "Clue",
                        "Clue upload success id=\(id) attempt=\(attempt) status=200 marker=\(markerID)"
                    )
                    // Best-effort folder move when folders were created after a folder-less send.
                    // The ring is posted only after this returns, into the same folder.
                    await self.movePublishedClueToTrackFolderIfNeeded(id: id)
                    self.clueFolderMoves.remove(id)
                    self.enqueueAccuracyRingUploads()
                    // Terrain may have refined local coords while the flat POST was in flight.
                    // Link now exists; update Marker and MapMediaObject together.
                    if self.pendingCaltopoTerrainEdits.remove(id) != nil,
                       let published = self.records.first(where: { $0.id == id }) {
                        await self.updatePublishedClueGeometry(published)
                    }
                    terminalReason = "published"
                    break
                } catch let CaltopoLiveClientError.httpStatus(code, message)
                    where CluePhotoUploadPolicy.isAmbiguousMediaState(statusCode: code, message: message)
                        || (code == 409 && message.localizedCaseInsensitiveContains(
                            CluePhotoUploadPolicy.existingBackendMediaToken
                        ))
                {
                    // Ambiguous / unusable media: persist a NEW media id before the next send.
                    await self.regenerateMediaID(for: id, reason: "ambiguous-media")
                    terminalReason = "media-regenerated"
                    continue
                } catch let timeout as ClueUploadAttemptTimeout {
                    let attempts = self.records.first(where: { $0.id == id })?.uploadAttempts ?? 1
                    let budget = Int(CluePhotoUploadPolicy.attemptBudgetSeconds(jpegBytes: jpeg.count))
                    let token = "timeout-\(timeout.kind.rawValue)-\(budget)s"
                    // Timeout during media/data is ambiguous — mint a new media id before retry.
                    await self.regenerateMediaID(for: id, reason: "timeout")
                    self.mutate(id) { value in
                        value.uploadState = .failed
                        value.lastUploadError = "Upload timed out after \(budget)s; will retry."
                    }
                    try? await self.persistIndex()
                    self.updateStatus()
                    let delay: Double
                    if CoreFlags.clues, let rust = R2cNative.clueBackoffDelayMs(Int32(max(attempts - 1, 0))) {
                        delay = Double(rust) / 1_000.0
                    } else {
                        delay = min(60.0, 2.0 * pow(2.0, Double(max(attempts - 1, 0))))
                    }
                    AppleLog.warning(
                        "Clue",
                        "Clue upload failed id=\(id) attempt=\(attempts) retry=\(Int(delay))s error=\(token)"
                    )
                    if await self.reconcileUploadedClue(id: id, jpeg: jpeg, teamID: destinationTeamID) {
                        terminalReason = "reconciled-after-timeout"
                        break
                    }
                    terminalReason = "timeout-retrying"
                    try? await Task.sleep(for: .seconds(delay))
                } catch {
                    guard !Task.isCancelled, generation == self.configurationGeneration else {
                        terminalReason = "cancelled-or-reconfigured"
                        self.mutate(id) { value in
                            if value.uploadState == .uploading { value.uploadState = .pending }
                            value.lastUploadError = "Upload interrupted; will retry."
                        }
                        try? await self.persistIndex()
                        self.updateStatus()
                        AppleLog.warning(
                            "Clue",
                            "Clue upload interrupted id=\(id) attempt=\(attempt) reason=cancelled-or-reconfigured error=\(error.localizedDescription)"
                        )
                        break
                    }
                    let attempts = self.records.first(where: { $0.id == id })?.uploadAttempts ?? 1
                    if case let CaltopoLiveClientError.httpStatus(code, message) = error,
                       ClueTrackDurabilityIntegrity.isClientFailureNeedingReconcile(statusCode: code) {
                        AppleLog.warning(
                            "Clue",
                            "Clue upload failed id=\(id) attempt=\(attempts) reason=http-\(code) error=\(message)"
                        )
                        if await self.reconcileUploadedClue(id: id, jpeg: jpeg, teamID: destinationTeamID) {
                            terminalReason = "reconciled-after-http-\(code)"
                            break
                        }
                        if CluePhotoUploadPolicy.isPermanentClientFailure(statusCode: code),
                           await self.notePermanentFailure(id: id, statusCode: code, message: message) {
                            terminalReason = "needs-attention"
                            break
                        }
                        self.mutate(id) { value in
                            value.uploadState = .failed
                            value.lastUploadError = CluePhotoUploadPolicy.plainUploadError(message)
                        }
                        try? await self.persistIndex()
                        self.updateStatus()
                        let delay: Double
                        if CoreFlags.clues, let rust = R2cNative.clueBackoffDelayMs(Int32(max(attempts - 1, 0))) {
                            delay = Double(rust) / 1_000.0
                        } else {
                            delay = min(60.0, 2.0 * pow(2.0, Double(max(attempts - 1, 0))))
                        }
                        AppleLog.warning(
                            "Clue",
                            "Clue upload failed id=\(id) attempt=\(attempts) retry=\(Int(delay))s error=\(message)"
                        )
                        terminalReason = "failed-retrying"
                        try? await Task.sleep(for: .seconds(delay))
                        continue
                    }
                    self.mutate(id) { value in
                        value.uploadState = .failed
                        value.lastUploadError = CluePhotoUploadPolicy.plainUploadError(error.localizedDescription)
                    }
                    try? await self.persistIndex()
                    self.updateStatus()
                    let delay: Double
                    if CoreFlags.clues, let rust = R2cNative.clueBackoffDelayMs(Int32(max(attempts - 1, 0))) {
                        delay = Double(rust) / 1_000.0
                    } else {
                        delay = min(60.0, 2.0 * pow(2.0, Double(max(attempts - 1, 0))))
                    }
                    AppleLog.warning(
                        "Clue",
                        "Clue upload failed id=\(id) attempt=\(attempts) retry=\(Int(delay))s error=\(error.localizedDescription)"
                    )
                    terminalReason = "failed-retrying"
                    try? await Task.sleep(for: .seconds(delay))
                }
            }
            if terminalReason != "published" && terminalReason != "already-published" {
                AppleLog.info("Clue", "Clue upload end id=\(id) reason=\(terminalReason)")
            }
            if generation == self.configurationGeneration {
                self.uploadTasks.removeValue(forKey: id)
            }
        }
    }

    /// Returns true only when marker + media + link are all present (completing any missing part).
    @discardableResult
    private func reconcileUploadedClue(id: UUID, jpeg: Data? = nil, teamID: String? = nil) async -> Bool {
        guard !deletedIds.contains(id) else { return true }
        guard let client, let record = records.first(where: { $0.id == id }) else { return false }
        let destinationTeamID = teamID
            ?? record.destinationTeamID
            ?? self.teamID
        guard !destinationTeamID.isEmpty else { return false }
        // Confirmed / remotely-deleted clues: probe only — never publishPhotoClue.
        if record.uploadConfirmed || record.caltopoRemotelyDeleted == true {
            do {
                let parts = try await client.probePhotoClueParts(
                    markerID: Self.publishMarkerID(for: record),
                    mediaID: record.caltopoMediaID,
                    teamID: destinationTeamID
                )
                if deletedIds.contains(id) { return true }
                let decision = ClueUploadConfirmation.decideProbe(
                    confirmed: true,
                    markerPresent: parts.markerPresent,
                    mediaPresent: parts.mediaReady,
                    linkPresent: parts.linkPresent
                )
                switch decision {
                case .confirmReconciled:
                    mutate(id) { value in
                        value.uploadState = .published
                        value.caltopoPartsReconciled = true
                        value.caltopoRemotelyDeleted = false
                        value.lastUploadError = nil
                    }
                    try? await persistIndex()
                    updateStatus()
                    enqueueAccuracyRingUploads()
                    if let latest = records.first(where: { $0.id == id }) {
                        await repairDriftedCluePhotoGeometry(latest)
                    }
                    return true
                case .markRemotelyDeleted:
                    mutate(id) { value in
                        value.caltopoRemotelyDeleted = true
                        value.caltopoPartsReconciled = true
                        value.uploadState = .published
                    }
                    try? await persistIndex()
                    updateStatus()
                    AppleLog.info("Clue", "Clue map-deleted id=\(id) — not re-uploading confirmed clue")
                    return true
                case .leaveAlone, .mayAutoUpload, .repairPartial:
                    return true
                }
            } catch {
                AppleLog.warning(
                    "Clue",
                    "Clue upload reconcile probe failed id=\(id) error=\(error.localizedDescription)"
                )
                return true
            }
        }
        do {
            let jpegData: Data
            if let jpeg {
                jpegData = jpeg
            } else {
                let imageURL = self.imageURL(for: record)
                guard let loaded = try? await disk.run({ try Data(contentsOf: imageURL) }) else { return false }
                jpegData = loaded
            }
            if deletedIds.contains(id) { return true }
            // Cached folder only — reconcile must never wait on folder ensure / full-map reads.
            let folderID = await cachedFolderIDForClue()
            guard let result = try await client.reconcilePhotoClue(
                CaltopoPhotoClue(
                    markerID: Self.publishMarkerID(for: record),
                    mediaID: record.caltopoMediaID,
                    latitude: record.clueLatitude,
                    longitude: record.clueLongitude,
                    title: record.title,
                    description: record.publishedDescription,
                    createdMilliseconds: Int64(record.capturedAt.timeIntervalSince1970 * 1_000),
                    jpegData: jpegData,
                    teamID: destinationTeamID,
                    folderID: folderID
                )
            ) else { return false }
            if deletedIds.contains(id) { return true }
            permanentFailureStreak.removeValue(forKey: id)
            clueFolderMoves.insert(id)
            defer { clueFolderMoves.remove(id) }
            mutate(id) { value in
                value.uploadState = .published
                value.caltopoMarkerID = result.featureID
                value.lastUploadError = nil
                value.caltopoPartsReconciled = true
            }
            try? await persistIndex()
            updateStatus()
            AppleLog.info("Clue", result.partsLog)
            AppleLog.info(
                "Clue",
                "Clue upload reconciled id=\(id) featureId=\(result.featureID)"
            )
            if let sent = folderID, !sent.isEmpty { settledClueFolders[id] = sent }
            if let latest = records.first(where: { $0.id == id }) {
                await repairDriftedCluePhotoGeometry(latest)
            }
            await movePublishedClueToTrackFolderIfNeeded(id: id)
            clueFolderMoves.remove(id)
            enqueueAccuracyRingUploads()
            return true
        } catch let CaltopoLiveClientError.httpStatus(code, message)
            where CluePhotoUploadPolicy.isAmbiguousMediaState(statusCode: code, message: message)
        {
            await regenerateMediaID(for: id, reason: "reconcile-ambiguous")
            return false
        } catch {
            AppleLog.warning(
                "Clue",
                "Clue upload reconcile failed id=\(id) error=\(error.localizedDescription)"
            )
            return false
        }
    }

    private static func publishMarkerID(for record: OperationalClueRecord) -> UUID {
        if let raw = record.caltopoMarkerID?.trimmingCharacters(in: .whitespacesAndNewlines),
           let parsed = UUID(uuidString: raw) {
            return parsed
        }
        return record.id
    }

    private func cachedFolderIDForClue() async -> String? {
        if let trackFolderID, !trackFolderID.isEmpty { return trackFolderID }
        if let fromPublisher = await cachedTrackFolderID?(), !fromPublisher.isEmpty {
            trackFolderID = fromPublisher
            return fromPublisher
        }
        return nil
    }

    /// Wait for connect full-map adoption, then reuse or create Drone Tracks folders.
    /// On wait timeout without a folder, returns nil so the clue can send and move later.
    private func resolveFolderIDForClueSend() async -> String? {
        let readCompleted = await awaitInitialFullReadForClue?(CaltopoClueTrackFolderSend.initialReadWaitSeconds) ?? true
        let cached = await cachedFolderIDForClue()
        var ensured: String?
        if readCompleted, cached == nil, let ensureMapArtifacts {
            ensured = try? await ensureMapArtifacts(.firstTrack)
        }
        let folderID = CaltopoClueTrackFolderSend.folderIDForSendSync(
            initialReadCompleted: readCompleted,
            cachedFolderID: cached,
            ensuredFolderID: ensured
        )
        if let folderID { trackFolderID = folderID }
        return folderID
    }

    private func regenerateMediaID(for id: UUID, reason: String) async {
        let fresh = UUID()
        mutate(id) { value in
            value.caltopoMediaID = fresh
            if value.uploadState != .published && value.uploadState != .localOnly {
                value.uploadState = .pending
            }
            value.lastUploadError = "Replacing unusable CalTopo photo; retrying."
        }
        try? await persistIndex()
        updateStatus()
        AppleLog.warning("Clue", "Clue upload regenerating media id=\(id) reason=\(reason)")
    }

    /// Photo gone: upload marker-only with a lost-photo note, or stop on Photo missing. Log once.
    /// Operator "Upload as new marker" passes `forceMarkerUpload` to retry marker-only even after
    /// a prior Photo missing stop.
    private func handleMissingCluePhoto(
        id: UUID,
        record: OperationalClueRecord,
        forceMarkerUpload: Bool = false
    ) async -> String {
        let alreadyNoted = CluePhotoUploadPolicy.descriptionNotesLostPhoto(record.clueDescription)
            || CluePhotoUploadPolicy.stopsAutoRetry(record.lastUploadError)
        if alreadyNoted && !forceMarkerUpload {
            mutate(id) { value in
                value.uploadState = .failed
                value.lastUploadError = CluePhotoUploadPolicy.photoMissingMessage
            }
            try? await persistIndex()
            updateStatus()
            AppleLog.error("Clue", "Pending clue photo missing; stopping automatic photo retry id=\(id)")
            return "photo-missing"
        }
        AppleLog.error("Clue", "Pending clue photo missing; stopping automatic photo retry id=\(id)")
        let notedDescription = CluePhotoUploadPolicy.descriptionWithLostPhotoNote(record.publishedDescription)
        let markerID = Self.publishMarkerID(for: record)
        if let client {
            do {
                let folderID = await cachedFolderIDForClue()
                try await client.updatePhotoClueMarker(
                    markerID: markerID.uuidString.lowercased(),
                    latitude: record.clueLatitude,
                    longitude: record.clueLongitude,
                    title: record.title,
                    description: notedDescription,
                    folderID: folderID,
                    createdMilliseconds: Int64(record.capturedAt.timeIntervalSince1970 * 1_000)
                )
                mutate(id) { value in
                    value.clueDescription = CluePhotoUploadPolicy.descriptionWithLostPhotoNote(value.clueDescription)
                    value.uploadState = .published
                    value.lastUploadError = nil
                }
                try? await persistIndex()
                updateStatus()
                AppleLog.warning("Clue", "Clue uploaded as marker without photo id=\(id)")
                return "marker-without-photo"
            } catch {
                AppleLog.warning(
                    "Clue",
                    "Clue marker-without-photo failed id=\(id) error=\(error.localizedDescription)"
                )
            }
        }
        mutate(id) { value in
            value.clueDescription = CluePhotoUploadPolicy.descriptionWithLostPhotoNote(value.clueDescription)
            value.uploadState = .failed
            value.lastUploadError = CluePhotoUploadPolicy.photoMissingMessage
        }
        try? await persistIndex()
        updateStatus()
        return "photo-missing"
    }

    /// Returns true when the clue should stop auto-retry ("Needs attention").
    @discardableResult
    private func notePermanentFailure(id: UUID, statusCode: Int, message: String) async -> Bool {
        let fingerprint = CluePhotoUploadPolicy.permanentFailureFingerprint(
            statusCode: statusCode, message: message)
        var streak = permanentFailureStreak[id] ?? (fingerprint, 0)
        if streak.fingerprint == fingerprint {
            streak.count += 1
        } else {
            streak = (fingerprint, 1)
        }
        permanentFailureStreak[id] = streak
        if streak.count >= CluePhotoUploadPolicy.permanentFailureLimit {
            mutate(id) { value in
                value.uploadState = .failed
                value.lastUploadError = CluePhotoUploadPolicy.needsAttentionMessage
            }
            try? await persistIndex()
            updateStatus()
            AppleLog.warning(
                "Clue",
                "Clue upload needs attention id=\(id) fingerprint=\(fingerprint) count=\(streak.count)"
            )
            return true
        }
        return false
    }

    /// After a folder-less send, move the marker once Drone Tracks exists. Never fails the clue.
    private func movePublishedClueToTrackFolderIfNeeded(id: UUID) async {
        guard let client, let record = records.first(where: { $0.id == id }),
              record.uploadState == .published else { return }
        let folderID: String
        if let cached = await cachedFolderIDForClue() {
            folderID = cached
        } else if let ensureMapArtifacts {
            // First flight (or later) may create folders; clue move is best-effort only.
            do {
                folderID = try await ensureMapArtifacts(.firstTrack)
                trackFolderID = folderID
            } catch {
                AppleLog.warning(
                    "Clue",
                    "Clue folder move skipped id=\(id) error=\(error.localizedDescription)"
                )
                if settledClueFolders[id] == nil { settledClueFolders[id] = "" }
                return
            }
        } else {
            if settledClueFolders[id] == nil { settledClueFolders[id] = "" }
            return
        }
        do {
            try await client.updatePhotoClueMarker(
                markerID: record.caltopoMarkerID ?? record.id.uuidString.lowercased(),
                latitude: record.clueLatitude,
                longitude: record.clueLongitude,
                title: record.title,
                description: record.publishedDescription,
                folderID: folderID,
                createdMilliseconds: Int64(record.capturedAt.timeIntervalSince1970 * 1_000)
            )
            settledClueFolders[id] = folderID
            AppleLog.info("Clue", "Clue folder move ok id=\(id) folder=\(folderID)")
        } catch {
            if settledClueFolders[id] == nil { settledClueFolders[id] = "" }
            AppleLog.warning(
                "Clue",
                "Clue folder move failed id=\(id) error=\(error.localizedDescription)"
            )
        }
    }

    /// One-shot probe of published clues that are not yet durably reconciled.
    /// Confirmed uploads are never re-POSTed: all-present backfills reconciled; marker
    /// absence marks remotely-deleted (media may still exist in the personal library).
    func reverifyRecentPublishedClues() async {
        guard let client, !teamID.isEmpty else { return }
        await initialLoad?.value
        let cutoff = Date().addingTimeInterval(-24 * 60 * 60)
        let recent = records.filter {
            $0.caltopoRemotelyDeleted != true &&
            !deletedIds.contains($0.id) &&
            CluePartsReconcilePolicy.needsAutoReverify(
                uploadState: $0.uploadState,
                partsReconciled: $0.caltopoPartsReconciled == true
            ) && $0.capturedAt >= cutoff
        }
        for record in recent {
            if deletedIds.contains(record.id) { continue }
            do {
                let parts = try await client.probePhotoClueParts(
                    markerID: Self.publishMarkerID(for: record),
                    mediaID: record.caltopoMediaID,
                    teamID: record.destinationTeamID ?? teamID
                )
                if deletedIds.contains(record.id) { continue }
                let decision = ClueUploadConfirmation.decideProbe(
                    confirmed: record.uploadConfirmed,
                    markerPresent: parts.markerPresent,
                    mediaPresent: parts.mediaReady,
                    linkPresent: parts.linkPresent
                )
                switch decision {
                case .confirmReconciled:
                    mutate(record.id) { value in
                        value.caltopoPartsReconciled = true
                        value.caltopoRemotelyDeleted = false
                    }
                    try? await persistIndex()
                    // One-time repair: Marker was refined but MapMediaObject stayed behind.
                    await repairDriftedCluePhotoGeometry(record)
                case .markRemotelyDeleted:
                    mutate(record.id) { value in
                        value.caltopoRemotelyDeleted = true
                        value.caltopoPartsReconciled = true
                        value.uploadState = .published
                    }
                    try? await persistIndex()
                    AppleLog.info(
                        "Clue",
                        "Clue map-deleted id=\(record.id) — not re-uploading confirmed clue"
                    )
                case .leaveAlone, .mayAutoUpload, .repairPartial:
                    // Confirmed clues never auto-POST from re-verify, even when media/link remain.
                    AppleLog.info(
                        "Clue",
                        "Clue re-verify leave-alone id=\(record.id) decision=\(decision.rawValue)"
                    )
                }
            } catch {
                AppleLog.warning(
                    "Clue",
                    "Clue re-verify skipped id=\(record.id) error=\(error.localizedDescription)"
                )
            }
        }
        updateStatus()
    }

    /// First-flight / recovery only. Clue Submit never calls this before send.
    private func resolveTrackFolder(using client: CaltopoLiveClient) async throws -> String {
        if let trackFolderID { return trackFolderID }
        let generation = configurationGeneration
        if let ensureMapArtifacts {
            let folderID = try await ensureMapArtifacts(.firstTrack)
            if generation == configurationGeneration { trackFolderID = folderID }
            return folderID
        }
        // Fallback for unit tests that do not wire the shared publisher path.
        let folderName = trackFolderName
        let resolver = folderResolver
        let resolved = try await resolver.resolve(
            trackFolderName: folderName,
            settleDelay: .zero,
            existingActiveID: trackFolderID,
            existingArchiveID: nil,
            fetchSnapshot: {
                // Warm connect snapshot only — never force a gated full-map read.
                try await client.fetchMapArtifacts(refresh: false)
            },
            createFolder: { title, visible, labelVisible in
                try await client.createFolder(
                    title: title,
                    visible: visible,
                    labelVisible: labelVisible
                )
            }
        )
        if resolved.created {
            AppleLog.info(
                "CalTopo",
                "Created map artifacts reason=first-track active=\(resolved.active) archive=\(resolved.archive) folder='\(folderName)'"
            )
        }
        if generation == configurationGeneration { trackFolderID = resolved.active }
        return resolved.active
    }

    private func mutate(_ id: UUID, _ body: (inout OperationalClueRecord) -> Void) {
        guard !deletedIds.contains(id) else { return }
        guard let index = records.firstIndex(where: { $0.id == id }) else { return }
        body(&records[index])
    }

    private var pruning = false
    func pruneDeletedStorage() async {
        guard !pruning else { return }
        pruning = true
        defer { pruning = false }
        await initialLoad?.value
        guard !indexLoadFailed, !records.isEmpty else { return }
        let snapshot = records, root = self.root, revision = reviewRevision
        do {
            let prepared = try await disk.run {
                // A permission/protection/provider error is not proof of deletion.
                _ = try root.resourceValues(forKeys: [.isDirectoryKey])
                var missing: Set<UUID> = []
                for record in snapshot {
                    do {
                        let values = try root.appendingPathComponent(record.imageFilename)
                            .resourceValues(forKeys: [.isRegularFileKey])
                        if values.isRegularFile != true { missing.insert(record.id) }
                    } catch let error as CocoaError where error.code == .fileReadNoSuchFile {
                        missing.insert(record.id)
                    }
                }
                // Keep index rows; flag missing photos. Operator delete alone removes metadata.
                let flagged = ClueTrackDurabilityIntegrity.flagMissingPhotos(in: snapshot, missingIDs: missing)
                return (missing, flagged.records, flagged.flagged)
            }
            guard revision == reviewRevision, !Task.isCancelled else { return }
            if !prepared.0.isEmpty {
                for id in prepared.0 { uploadTasks.removeValue(forKey: id)?.cancel() }
                records = prepared.1
                if prepared.2 > 0 { try? await persistIndex() }
            }
            updateStatus()
        } catch {
            status = "Clue storage is unavailable; saved history has been kept."
        }
    }

    /// Startup scan: orphan photos → re-index; index without photo → keep + failed.
    func runDurabilityIntegrityScan() async {
        await initialLoad?.value
        await performDurabilityIntegrityScan()
    }

    private func performDurabilityIntegrityScan() async {
        guard !integrityScanDone, !indexLoadFailed else { return }
        integrityScanDone = true
        let snapshot = records, root = self.root
        do {
            let result = try await disk.run {
                try ClueTrackDurabilityIntegrity.scan(root: root, records: snapshot)
            }
            if result.summary.orphanPhotosReindexed > 0 || result.summary.missingPhotoFlagged > 0 {
                records = result.records
                try? await persistIndex()
            }
            updateStatus()
            AppleLog.info("Clue", result.summary.description)
        } catch {
            AppleLog.warning("Clue", "Durability integrity scan failed: \(error.localizedDescription)")
        }
    }

    private func persistIndex() async throws {
        guard !indexLoadFailed else { throw CocoaError(.fileReadUnknown) }
        // Capture before suspension. The serial worker commits snapshots in order.
        let snapshot = records, root = self.root
        indexRevision += 1
        try await disk.run {
            // One `clues.json` per directory holding clues: `<day>/<flightId>/` (and any legacy
            // `<day>/` not yet migrated). Existing indexes with no clues left are rewritten empty.
            let grouped = Dictionary(grouping: snapshot) { AppleClueFlightFolder.directory(ofRelativePath: $0.imageFilename) }
            var written = Set<String>()
            for (relativeDirectory, records) in grouped where !relativeDirectory.isEmpty {
                let directory = root.appendingPathComponent(relativeDirectory, isDirectory: true)
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                try JSONEncoder().encode(records).write(
                    to: directory.appendingPathComponent(AppleClueFlightFolder.indexFilename), options: .atomic)
                written.insert(relativeDirectory)
            }
            for directory in try AppleClueFlightFolder.indexDirectories(root: root) {
                let index = directory.appendingPathComponent(AppleClueFlightFolder.indexFilename)
                let relative = AppleFlightStorage.date(directory.lastPathComponent) != nil
                    ? directory.lastPathComponent
                    : "\(directory.deletingLastPathComponent().lastPathComponent)/\(directory.lastPathComponent)"
                guard !written.contains(relative), FileManager.default.fileExists(atPath: index.path) else { continue }
                do { try JSONEncoder().encode([OperationalClueRecord]()).write(to: index, options: .atomic) }
                catch { if FileManager.default.fileExists(atPath: directory.path) { throw error } }
            }
        }
    }

    /// Writes the ring sidecar for a BTRX clue that will be published. Unknown ±2σ and local-only clues are skipped.
    func noteBtrxAccuracyRing(
        record: OperationalClueRecord,
        lat: Double,
        lon: Double,
        plusMinus2sM: Float,
        clueTitle: String,
        labelName: String
    ) async {
        let radius = Double(plusMinus2sM)
        guard record.uploadState != .localOnly, BtrxAccuracyRing.shouldQueue(plusMinus2sM: radius, publish: true) else { return }
        let clueId = record.id.uuidString.lowercased()
        let request = BtrxAccuracyRingRequest.pending(
            clueId: clueId, lat: lat, lon: lon, radiusM: radius, clueTitle: clueTitle, labelName: labelName)
        let file = BtrxAccuracyRingFile.url(beside: imageURL(for: record), clueId: clueId)
        do {
            try await disk.run { try BtrxAccuracyRingFile.write(request, to: file) }
            accuracyRingNotes[record.id] = (0, BtrxAccuracyRing.pendingText)
            updateStatus()
        } catch {
            AppleLog.warning("Clue", "Accuracy ring sidecar failed id=\(record.id)")
            accuracyRingNotes[record.id] = (0, BtrxAccuracyRing.failureText(statusCode: 0))
            updateStatus()
        }
    }

    private func loadAccuracyRingNotes() async -> [UUID: (attempts: Int, error: String)] {
        let snapshot = records
        let root = self.root
        let found = (try? await disk.run { () -> [(UUID, Int, String)] in
            var rows: [(UUID, Int, String)] = []
            for record in snapshot {
                let clueId = record.id.uuidString.lowercased()
                let file = BtrxAccuracyRingFile.url(
                    beside: root.appendingPathComponent(record.imageFilename),
                    clueId: clueId
                )
                guard let side = BtrxAccuracyRingFile.read(file), side.state != BtrxAccuracyRing.published else { continue }
                rows.append((record.id, side.attempts, side.displayError))
            }
            return rows
        }) ?? []
        var notes: [UUID: (attempts: Int, error: String)] = [:]
        for row in found { notes[row.0] = (row.1, row.2) }
        return notes
    }

    private func cancelAccuracyRingUploads() {
        ringTasks.values.forEach { $0.cancel() }
        ringTasks.removeAll()
        ringTickets.removeAll()
    }

    private func enqueueAccuracyRingUploads() {
        let generation = configurationGeneration
        for id in accuracyRingNotes.keys {
            startAccuracyRingUpload(id, generation: generation)
        }
    }

    private func startAccuracyRingUpload(_ id: UUID, generation: Int) {
        guard ringTasks[id] == nil else { return }
        ringTicketSerial += 1
        let ticket = ringTicketSerial
        ringTickets[id] = ticket
        ringTasks[id] = Task { [weak self] in
            await self?.uploadAccuracyRing(id, generation: generation, ticket: ticket)
        }
    }

    /// Posts the sidecar Shape after the clue marker is confirmed. Retries with the marker backoff.
    private func uploadAccuracyRing(_ id: UUID, generation: Int, ticket: Int) async {
        defer {
            if ringTickets[id] == ticket {
                ringTasks[id] = nil
                ringTickets[id] = nil
            }
        }
        while !Task.isCancelled && generation == configurationGeneration && ringTickets[id] == ticket {
            if deletedIds.contains(id) { return }
            guard let record = records.first(where: { $0.id == id }) else { return }
            let clueId = id.uuidString.lowercased()
            if record.uploadState == .localOnly || record.caltopoRemotelyDeleted == true {
                let file = BtrxAccuracyRingFile.url(beside: imageURL(for: record), clueId: clueId)
                try? await disk.run { BtrxAccuracyRingFile.delete(file) }
                accuracyRingNotes[id] = nil
                updateStatus()
                return
            }
            guard record.uploadConfirmed else { return }
            if record.destinationMapID != mapID {
                logRingSkip(clueId, BtrxAccuracyRing.skipMap)
                return
            }
            if record.destinationTeamID != teamID {
                logRingSkip(clueId, BtrxAccuracyRing.skipTeam)
                return
            }
            guard let client else { return }
            let file = BtrxAccuracyRingFile.url(beside: imageURL(for: record), clueId: clueId)
            guard let side = (try? await disk.run { BtrxAccuracyRingFile.read(file) }) ?? nil else { return }
            if side.state == BtrxAccuracyRing.published {
                accuracyRingNotes[id] = nil
                updateStatus()
                return
            }
            if clueFolderMoves.contains(id) {
                try? await Task.sleep(for: .milliseconds(200))
                continue
            }
            let clueTitle = BtrxAccuracyRing.clueTitleForRing(side.clueTitle, record.title)
            let label = BtrxAccuracyRing.mapLabel(side.labelName, clueTitle: clueTitle, recordTitle: record.title)
            let markerID = Self.publishMarkerID(for: record).uuidString.lowercased()
            let folderID: String?
            if let settled = settledClueFolders[id] {
                folderID = settled.isEmpty ? nil : settled
            } else {
                folderID = await resolveFolderIDForClueSend()
            }
            if clueFolderMoves.contains(id) { continue }
            do {
                try await client.postAccuracyRing(
                    ringID: side.ringId,
                    latitude: side.lat,
                    longitude: side.lon,
                    radiusM: side.radiusM,
                    labelName: label,
                    clueTitle: clueTitle,
                    markerID: markerID,
                    folderID: folderID
                )
                if deletedIds.contains(id) || ringTickets[id] != ticket { return }
                let done = side.markedPublished()
                try? await disk.run { try BtrxAccuracyRingFile.write(done, to: file) }
                accuracyRingNotes[id] = nil
                updateStatus()
                AppleLog.info(
                    "Clue",
                    "Accuracy ring upload success id=\(id) ring=\(side.ringId) status=200 radiusM=\(side.radiusM)"
                )
                return
            } catch {
                let code: Int
                if case let CaltopoLiveClientError.httpStatus(status, _) = error { code = status } else { code = 0 }
                let text = BtrxAccuracyRing.failureText(statusCode: code)
                let failed = side.markedFailed(text)
                try? await disk.run { try BtrxAccuracyRingFile.write(failed, to: file) }
                accuracyRingNotes[id] = (failed.attempts, text)
                updateStatus()
                let delay = min(60.0, 2.0 * pow(2.0, Double(max(failed.attempts - 1, 0))))
                AppleLog.warning(
                    "Clue",
                    "Accuracy ring upload failed id=\(id) ring=\(side.ringId) status=\(code) radiusM=\(side.radiusM) retry=\(Int(delay))s"
                )
                try? await Task.sleep(for: .seconds(delay))
            }
        }
    }

    private func updateStatus() {
        guard !indexLoadFailed else { return }
        let pendingRecords = ClueTrackDurabilityIntegrity.pendingListRecords(in: records)
        let pendingIDs = Set(pendingRecords.map(\.id))
        // Each row keeps its own destination map name — never stamp the connected map onto every row.
        var rows = pendingRecords.map {
            let mapID = ($0.destinationMapID ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let mapName = ClueTrackDurabilityIntegrity.pendingRowMapName(
                destinationMapTitle: $0.destinationMapTitle,
                destinationMapID: mapID.isEmpty ? nil : mapID
            )
            return PendingClueUploadRow(
                id: $0.id,
                title: $0.title.isEmpty ? "Untitled clue" : $0.title,
                designator: $0.designator,
                capturedAt: $0.capturedAt,
                uploadAttempts: $0.uploadAttempts,
                lastErrorPlain: CluePhotoUploadPolicy.plainUploadError($0.lastUploadError),
                mapName: mapName,
                mapID: mapID,
                credentialProfile: credentialProfile,
                photoMissing: CluePhotoUploadPolicy.isPhotoMissing($0.lastUploadError)
            )
        }
        for (id, note) in accuracyRingNotes {
            guard !pendingIDs.contains(id),
                  let record = records.first(where: { $0.id == id }),
                  record.uploadConfirmed,
                  record.uploadState != .localOnly,
                  record.caltopoRemotelyDeleted != true else { continue }
            let mapID = (record.destinationMapID ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            let mapName = ClueTrackDurabilityIntegrity.pendingRowMapName(
                destinationMapTitle: record.destinationMapTitle,
                destinationMapID: mapID.isEmpty ? nil : mapID
            )
            rows.append(PendingClueUploadRow(
                id: record.id,
                title: record.title.isEmpty ? "Untitled clue" : record.title,
                designator: record.designator,
                capturedAt: record.capturedAt,
                uploadAttempts: note.attempts,
                lastErrorPlain: note.error,
                mapName: mapName,
                mapID: mapID,
                credentialProfile: credentialProfile,
                photoMissing: false
            ))
        }
        rows.sort { $0.capturedAt > $1.capturedAt }
        let pending = rows.count
        pendingUploadCount = pending
        pendingUploadRows = rows
        status = records.isEmpty ? "No local clues" : "\(records.count) local clues\(pending > 0 ? "; \(pending) awaiting CalTopo" : "")"
    }

    private nonisolated static func thumbnailJPEG(from data: Data) -> Data? {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceThumbnailMaxPixelSize: 180,
            kCGImageSourceCreateThumbnailWithTransform: true,
        ]
        guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
        let encoded = NSMutableData()
        guard let destination = CGImageDestinationCreateWithData(encoded, "public.jpeg" as CFString, 1, nil) else {
            return nil
        }
        CGImageDestinationAddImage(
            destination,
            image,
            [kCGImageDestinationLossyCompressionQuality: 0.75] as CFDictionary
        )
        guard CGImageDestinationFinalize(destination) else { return nil }
        return encoded as Data
    }
}
