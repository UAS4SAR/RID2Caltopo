import Combine
import Foundation
import R2CCore

@MainActor
final class RIDTrackViewModel: ObservableObject {
    private static let deferredVideoLinkRetryNanoseconds: UInt64 = 2_000_000_000
    private static let caltopoFinishRetryNanoseconds: UInt64 = 5_000_000_000
    private static let caltopoFinishRetryCount = 3
    let shortFlightDecisions = ShortFlightRecordingGate()
    private let awaitingMapJournal = AwaitingMapFlightJournal(fileURL:
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("awaiting-map-flights.json"))
    private static var ownershipReleaseURL: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("ownership-review-releases.json")
    }

    private let waypointAppendJournal = WaypointTrackAppendJournal(directory:
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("waypoint-track-journals", isDirectory: true))
    private let publicationLedger = FlightPublicationLedger(fileURL:
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("flight-publication-ledger.json"))
    private var waypointJournalRecoveryDone = false
    private var waypointJournalRecoveryTask: Task<Void, Never>?
    @Published private(set) var awaitingMapFlights: [AwaitingMapFlight] = []
    @Published private(set) var awaitingMapJournalEntries: [AwaitingMapFlight] = []
    @Published private(set) var awaitingMapHistoryError: String?
    @Published private(set) var awaitingMapRevision = 0
    @Published private(set) var incidentCommandRevision = 0
    private var awaitingRefreshGeneration = 0
    private var awaitingOpenFlights: [String: AwaitingMapFlight] = [:]
    private var awaitingOpenCanonicalFlights: [String: AwaitingMapFlight] = [:]
    private var awaitingMapHistoryReady = false
    private func refreshAwaitingMapState() async {
        awaitingRefreshGeneration += 1
        let generation = awaitingRefreshGeneration
        if !waypointJournalRecoveryDone {
            waypointJournalRecoveryDone = true
            await recoverWaypointAppendJournals()
        }
        await awaitingMapJournal.ready()
        let entries = await awaitingMapJournal.entries
        let error = await awaitingMapJournal.loadError
        let prepared = await Task.detached(priority: .utility) {
            var open: [String: AwaitingMapFlight] = [:], canonical: [String: AwaitingMapFlight] = [:]
            for entry in entries where !entry.finished {
                open[entry.remoteID] = entry
                canonical[RidTrackStore.canonicalAircraftID(entry.remoteID)] = entry
            }
            return (entries.filter {
                TrackArchiveConfirmation.showsInAwaitingPublicationInbox(
                    decision: $0.decision,
                    finished: $0.finished,
                    archiveConfirmed: $0.archiveConfirmed == true,
                    hasArchiveId: !($0.caltopoArchiveId ?? "").isEmpty
                )
            }, open, canonical)
        }.value
        guard generation == awaitingRefreshGeneration, !Task.isCancelled else { return }
        awaitingMapJournalEntries = entries
        var visible: [AwaitingMapFlight] = []
        for flight in prepared.0 {
            let blocked = (try? await publicationLedger.blocksAwaitingMapPromotion(flightID: flight.id)) == true
            if TrackArchiveConfirmation.showsInAwaitingPublicationInbox(
                decision: flight.decision,
                finished: flight.finished,
                archiveConfirmed: flight.archiveConfirmed == true,
                hasArchiveId: !(flight.caltopoArchiveId ?? "").isEmpty,
                ledgerBlocksPromotion: blocked
            ) {
                visible.append(flight)
            }
        }
        awaitingMapFlights = visible
        awaitingOpenFlights = prepared.1; awaitingOpenCanonicalFlights = prepared.2
        awaitingMapHistoryReady = error == nil
        awaitingMapHistoryError = error
        awaitingMapRevision &+= 1
        if let error { archiveStatus = error }
    }
    func retryAwaitingMapHistory() async {
        await awaitingMapJournal.retryLoading()
        await refreshAwaitingMapState()
    }
    @Published private(set) var incidentCommandLocations: [MapCoordinate] = []
    func refreshIncidentCommandLocations() async {
        incidentCommandLocations = await caltopoPublisher.incidentCommandLocations()
        incidentCommandRevision &+= 1
    }
    private var publicationMapID = ""
    private var publicationTeamID = ""
    private var lastDeferredSnapshot: [String: Date] = [:]
    // Session confirmation can be retired before the asynchronous archive starts.
    // Bind it to a flight ID so a later flight of the same aircraft cannot inherit it.
    private var confirmedFlightIdentities: [String: RidAircraftIdentity] = [:]
    private var pendingConfirmedIdentities: [String: (identity: RidAircraftIdentity, confirmedAt: Date, endedAt: Date?)] = [:]

    func retirePendingConfirmation(remoteID: String) {
        guard var pending = pendingConfirmedIdentities[remoteID] else { return }
        pending.endedAt = Date()
        pendingConfirmedIdentities[remoteID] = pending
    }

    /// Confirm-time handoff: persist the team label, mark publicationStarted when a map is
    /// connected, and seed the publisher with the stable RidFlightID so finish cannot mint a
    /// second archive id. Chains onto `awaitingFlightWrites` so flight-end awaits this write.
    func capturePublicationIntent(remoteID: String, label: String? = nil, identity: RidAircraftIdentity? = nil) {
        noteOwnershipContext(remoteID: remoteID)
        lastDeferredSnapshot.removeValue(forKey: remoteID)
        let confirmedLabel = {
            let trimmed = label?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            if !trimmed.isEmpty { return trimmed }
            return identityProvider?(remoteID)?.displayLabel ?? remoteID
        }()
        let track = tracks.first(where: { $0.aircraftID == remoteID })
        if let identity {
            if let track {
                let id = RidFlightID.make(aircraftID: track.aircraftID, startedAt: track.flightStartedAt)
                confirmedFlightIdentities[id] = identity
                pendingConfirmedIdentities.removeValue(forKey: remoteID)
            } else {
                pendingConfirmedIdentities[remoteID] = (identity, Date(), nil)
            }
        }
        let previous = track.flatMap { recordAwaitingFlight($0) }
        let mapID = publicationMapID
        let flightID = track.map {
            RidFlightID.make(aircraftID: $0.aircraftID, startedAt: $0.flightStartedAt)
        }
        let task = Task {
            await previous?.value
            let context: FlightOwnershipContext? = ownershipContextProvider?(remoteID)
            let hold = context?.requiresHold == true
                || peerCoordinator?.claimPending(remoteID: remoteID) == true
            if !mapID.isEmpty && !hold {
                do {
                    try await awaitingMapJournal.notePublication(
                        remoteID: remoteID, mapID: mapID, label: confirmedLabel)
                } catch {
                    archiveStatus = "Publication handoff could not be saved"
                }
            }
            if let flightID {
                await caltopoPublisher.seedLiveTrackIdentity(
                    remoteID: remoteID, liveTrackID: flightID, label: confirmedLabel)
            }
            await refreshAwaitingMapState()
        }
        awaitingFlightWrites[remoteID] = task
    }

    private var awaitingFlightWrites: [String: Task<Void, Never>] = [:]

    private func recoverWaypointAppendJournals() async {
        if let existing = waypointJournalRecoveryTask {
            await existing.value
            return
        }
        let task = Task { @MainActor in
            await self.recoverWaypointAppendJournalsLocked()
        }
        waypointJournalRecoveryTask = task
        await task.value
        waypointJournalRecoveryTask = nil
    }

    private func recoverWaypointAppendJournalsLocked() async {
        do {
            let recovered = try await waypointAppendJournal.recoverUnfinished()
            // Disk rows, read before ready() rewrites every row to finished.
            // A finished flag is not proof the flight file was written.
            let storedEntries = (try? await awaitingMapJournal.storedEntries()) ?? []
            for flight in recovered {
                do {
                    if await self.retireJournalWhenSavedFlightCovers(flight) { continue }
                    let stored = storedEntries.last(where: { $0.id == flight.id })
                    let interruptedCount = await caltopoPublisher.interruptedObservationCount(liveTrackID: flight.id)
                    let startedOnMap = RestartFlightRecovery.flightAlreadyStarted(
                        publicationStarted: stored?.publicationStarted == true,
                        interruptedRecordPresent: interruptedCount != nil)
                    let ownership = flight.ownership
                    if let decision = RestartFlightRecovery.decide(
                        liveTrackID: flight.id,
                        journalPointCount: flight.observations.count,
                        interruptedPointCount: interruptedCount ?? 0,
                        existingShapeIDs: [],
                        ownership: ownership,
                        startedOnMap: startedOnMap
                    ) {
                        let startedAt = flight.startedAtMs > 0
                            ? Date(timeIntervalSince1970: Double(flight.startedAtMs) / 1_000)
                            : (flight.observations.first?.droneTimestamp ?? flight.observations.first?.receivedAt ?? Date())
                        do {
                            _ = try await archiveStore.archiveRecoveredFlight(
                                remoteID: flight.remoteID,
                                flightID: flight.id,
                                label: flight.label,
                                startedAt: startedAt,
                                observations: flight.observations,
                                metadata: RidTrackArchiveMetadata(
                                    mappedID: ownership.mappedID,
                                    owner: decision.pilot,
                                    model: ownership.model,
                                    organization: ownership.organization,
                                    mapID: flight.mapID,
                                    localArchiveOnly: !decision.uploadOnce,
                                    flightID: flight.id,
                                    trackerUploadAuthorized: decision.uploadOnce,
                                    trackerClaimPending: decision.heldForReview
                                )
                            )
                        } catch {
                            archiveStatus = "Kept recovered journal \(flight.label); flight file was not written"
                            continue
                        }
                        if interruptedCount != nil {
                            let expanded = await caltopoPublisher.replaceInterruptedPoints(
                                liveTrackID: flight.id, observations: flight.observations)
                            if !expanded {
                                archiveStatus = "Kept recovered journal \(flight.label); the shape snapshot was not expanded"
                                continue
                            }
                        }
                        try await self.commitRecoveredJournal(flight, ownership: ownership)
                        continue
                    }
                    if try await publicationLedger.blocksAwaitingMapPromotion(flightID: flight.id) {
                        try await waypointAppendJournal.acknowledgeRecovered(flightID: flight.id)
                        continue
                    }
                    if flight.startedAtMs > 0,
                       await archiveStore.archiveAlreadySaved(
                        remoteID: flight.remoteID,
                        startedAt: Date(timeIntervalSince1970: Double(flight.startedAtMs) / 1_000)
                       ) {
                        try await waypointAppendJournal.acknowledgeRecovered(flightID: flight.id)
                        continue
                    }
                    if let prior = stored, prior.finished {
                        if TrackArchiveConfirmation.isConfirmed(
                            decision: prior.decision,
                            archiveConfirmed: prior.archiveConfirmed == true,
                            hasArchiveId: !(prior.caltopoArchiveId ?? "").isEmpty
                        ) {
                            try await publicationLedger.remember(flightID: flight.id, disposition: .published)
                        } else if prior.decision == "local" {
                            try await publicationLedger.remember(flightID: flight.id, disposition: .declined)
                        }
                        try await waypointAppendJournal.acknowledgeRecovered(flightID: flight.id)
                        continue
                    }
                    try await self.commitRecoveredJournal(flight, ownership: ownership)
                } catch {
                    // Leave the .ndjson until awaiting-map commit succeeds on a later pass.
                    archiveStatus = "Could not commit recovered track \(flight.label): \(error.localizedDescription)"
                }
            }
        } catch {
            archiveStatus = "Could not recover unfinished tracks: \(error.localizedDescription)"
        }
    }

    /// Records the recovered row and retires the journal. Does not delete clue photos.
    private func commitRecoveredJournal(
        _ flight: WaypointTrackAppendJournal.RecoveredFlight,
        ownership: FlightOwnershipContext
    ) async throws {
        try await awaitingMapJournal.record(
                        remoteID: flight.remoteID,
                        label: flight.label,
                        observations: flight.observations,
                        mapID: flight.mapID,
                        teamID: flight.teamID,
                        finished: false,
                        flightID: flight.id,
                        ownershipReviewPending: ownership.requiresHold,
                        recordedPilot: ownership.recordedPilot,
                        claim: ownership.known ? ownership.claim : "",
                        ownershipContextKnown: ownership.known,
                        blockAutomaticPublication: ownership.blocksOperatorPublish)
        try await awaitingMapJournal.record(
            remoteID: flight.remoteID,
            label: flight.label,
            observations: flight.observations,
            mapID: flight.mapID,
            teamID: flight.teamID,
            finished: true,
            flightID: flight.id,
            ownershipReviewPending: ownership.requiresHold,
            recordedPilot: ownership.recordedPilot,
            claim: ownership.known ? ownership.claim : "",
            ownershipContextKnown: ownership.known,
            blockAutomaticPublication: ownership.blocksOperatorPublish)
        try await waypointAppendJournal.acknowledgeRecovered(flightID: flight.id)
    }

    /// True when a saved flight already covers this journal, so recovery must not write a second file.
    private func retireJournalWhenSavedFlightCovers(_ flight: WaypointTrackAppendJournal.RecoveredFlight) async -> Bool {
        let points: [[String]] = flight.observations.map { observation in
            let time = Int64(((observation.droneTimestamp ?? observation.receivedAt).timeIntervalSince1970 * 1_000).rounded())
            return [
                String(format: "%.6f", locale: Locale(identifier: "en_US_POSIX"), observation.longitude),
                String(format: "%.6f", locale: Locale(identifier: "en_US_POSIX"), observation.latitude),
                String(format: "%.0f", locale: Locale(identifier: "en_US_POSIX"), observation.altitudeMeters ?? -1_000),
                String(time),
            ]
        }
        let times = points.compactMap { Int64($0[3]) }
        guard !times.isEmpty, let root = await archiveStore.flightStorageRoot else { return false }
        let around = flight.observations.first?.droneTimestamp ?? flight.observations.first?.receivedAt ?? Date()
        let remoteID = flight.remoteID
        let decision = await Task.detached(priority: .utility) {
            let saved = SavedFlightIndex.flights(in: root, around: around)
            return RecoveredJournalDedup.decide(remoteID: remoteID, journalTimesMs: times, saved: saved)
        }.value
        switch decision {
        case .writeNew:
            return false
        case .retire:
            try? await waypointAppendJournal.acknowledgeRecovered(flightID: flight.id)
            return true
        case let .merge(day, name, _):
            let merged = await Task.detached(priority: .utility) {
                SavedFlightIndex.merge(
                    root: root, dayDirectory: day, fileName: name,
                    journalPoints: points, journalTimesMs: times)
            }.value
            if merged {
                try? await waypointAppendJournal.acknowledgeRecovered(flightID: flight.id)
            } else {
                archiveStatus = "Kept recovered journal \(flight.label); the saved flight does not yet hold every point"
            }
            return true
        }
    }

    private func appendWaypointJournal(track: RidAircraftTrack, observation: RidObservation) {
        let flightID = RidFlightID.make(aircraftID: track.aircraftID, startedAt: track.flightStartedAt)
        let label = identityProvider?(track.aircraftID)?.displayLabel ?? track.aircraftID
        let mapID = publicationMapID
        let teamID = publicationTeamID
        let startedAtMs = Int64((track.flightStartedAt.timeIntervalSince1970 * 1_000).rounded())
        peerCoordinator?.noteFlightStart(remoteID: track.aircraftID, startedAtMs: startedAtMs)
        Task(priority: .utility) {
            do {
                try await waypointAppendJournal.ensureOpen(
                    flightID: flightID, remoteID: track.aircraftID, label: label,
                    mapID: mapID, teamID: teamID,
                    startedAtMs: startedAtMs)
                if let context = ownershipContextProvider?(track.aircraftID) {
                    await noteOwnershipContextIfChanged(context, flightID: flightID)
                }
                try await waypointAppendJournal.append(observation: observation, flightID: flightID)
            } catch {
                archiveStatus = "Waypoint journal write failed: \(error.localizedDescription)"
            }
        }
    }

    @discardableResult
    private func recordAwaitingFlight(_ track: RidAircraftTrack, finished: Bool = false, labelOverride: String? = nil) -> Task<Void, Never>? {
        guard flightRecordingAllowed?(track.aircraftID) == true,
              publicationSuppressionProvider?(track.aircraftID) != true else { return nil }
        let now = Date()
        if !finished, now.timeIntervalSince(lastDeferredSnapshot[track.aircraftID] ?? .distantPast) < 5 { return nil }
        let points = track.points, fallbackSource = track.lastObservation.source, aircraftID = track.aircraftID
        let label = labelOverride ?? identityProvider?(track.aircraftID)?.displayLabel ?? track.aircraftID
        let mapID = publicationMapID, teamID = publicationTeamID
        peerCoordinator?.noteFlightStart(
            remoteID: track.aircraftID,
            startedAtMs: Int64((track.flightStartedAt.timeIntervalSince1970 * 1_000).rounded()))
        let ownership = ownershipContextProvider?(track.aircraftID)
        let ownershipReviewPending = ownership?.requiresHold ?? (peerCoordinator?.claimPending(remoteID: track.aircraftID) == true)
        let previous = awaitingFlightWrites[track.aircraftID]
        lastDeferredSnapshot[track.aircraftID] = now
        let task = Task {
            await previous?.value
            let samples = await Task.detached(priority: .utility) {
                points.map { RidObservation(source: $0.source ?? fallbackSource, aircraftId: aircraftID,
                    receivedAt: $0.receivedAt, latitude: $0.latitude, longitude: $0.longitude, altitudeMeters: $0.altitudeMeters,
                    droneTimestamp: $0.droneTime) }
            }.value
            guard !Task.isCancelled else { return }
            do {
                try await awaitingMapJournal.record(remoteID: track.aircraftID, label: label,
                    observations: samples, mapID: mapID, teamID: teamID, finished: finished,
                    flightID: RidFlightID.make(aircraftID: track.aircraftID, startedAt: track.flightStartedAt),
                    ownershipReviewPending: ownershipReviewPending,
                    recordedPilot: ownership?.recordedPilot,
                    claim: ownership?.claim,
                    ownershipContextKnown: ownership == nil ? nil : true)
                await refreshAwaitingMapState()
            } catch { archiveStatus = "Could not save pending publication: \(error.localizedDescription)" }
        }
        awaitingFlightWrites[track.aircraftID] = task
        return task
    }

    func configureOwnershipContext(_ provider: @escaping (String) -> FlightOwnershipContext) {
        ownershipContextProvider = provider
    }

    private var lastOwnershipContext: [String: String] = [:]

    func noteOwnershipContext(remoteID: String) {
        guard let context = ownershipContextProvider?(remoteID),
              let track = tracks.first(where: { $0.aircraftID == remoteID }) else { return }
        let flightID = RidFlightID.make(aircraftID: track.aircraftID, startedAt: track.flightStartedAt)
        Task(priority: .utility) {
            await self.noteOwnershipContextIfChanged(context, flightID: flightID)
        }
    }

    private func noteOwnershipContextIfChanged(_ context: FlightOwnershipContext, flightID: String) async {
        let signature = "\(context.known)|\(context.confirmation)|\(context.claim)|\(context.recordedPilot)|\(context.organization)|\(context.model)|\(context.mappedID)"
        if lastOwnershipContext[flightID] == signature { return }
        if (try? await waypointAppendJournal.noteContext(context, flightID: flightID)) == true {
            lastOwnershipContext[flightID] = signature
        }
    }

    func decideAwaitingFlight(_ id: String, mapID: String?, teamID: String, peerOverride: Bool = false) async -> Bool {
        do {
            if mapID != nil, try await awaitingMapJournal.authorizeOwnershipReview(id: id, peerOverride: peerOverride) {
                let releaseURL = Self.ownershipReleaseURL
                try? await Task.detached(priority: .utility) {
                    try OwnershipReviewReleaseFile.allowTrackerUpload(flightID: id, fileURL: releaseURL)
                }.value
            }
            try await awaitingMapJournal.decide(id: id, mapID: mapID, teamID: teamID)
            if mapID == nil {
                try? await publicationLedger.remember(flightID: id, disposition: .declined)
            }
            await refreshAwaitingMapState()
            await queueCompletedDeferredFlights()
            return true
        } catch {
            archiveStatus = "Publication choice was not saved: \(error.localizedDescription)"
            return false
        }
    }

    /// Every journal entry, including decided ones, so clue ownership can avoid neighbours.

    /// Permanently deletes a completed awaiting-map flight: its clue photos, its local track
    /// archive files, and its journal entry. Works without a connected map.
    @discardableResult
    func discardAwaitingFlight(_ flight: AwaitingMapFlight, clues: AppleClueStore) async -> Bool {
        // Prefer the live journal row; fall back to the UI snapshot so a mid-recovery
        // finished=false race cannot refuse Discard (Android device-log failure mode).
        let current = awaitingMapJournalEntries.first(where: { $0.id == flight.id }) ?? flight
        guard ["review", "bound", "local"].contains(current.decision) else {
            AppleLog.warning("AwaitingMap", "Discard refused id=\(flight.id) remoteId=\(flight.remoteID): flight not found or still in progress")
            // Still tombstone + drop leftover journal when the inbox row is already gone.
            try? await publicationLedger.remember(flightID: flight.id, disposition: .discarded)
            try? await waypointAppendJournal.acknowledgeRecovered(flightID: flight.id)
            return false
        }
        let records = clues.records, otherFlights = awaitingMapJournalEntries
        let owned = await Task.detached(priority: .utility) {
            AwaitingMapClueMatch.ownedClues(records, flight: current, otherFlights: otherFlights)
        }.value
        guard !Task.isCancelled else { return false }
        // Tombstone first so a crash mid-discard still blocks journal recovery / inbox.
        try? await publicationLedger.remember(flightID: current.id, disposition: .discarded)
        let result = await AwaitingMapFlightDiscarder.discard(
            flight: current,
            journal: awaitingMapJournal,
            clueIDs: owned.map(\.id),
            deleteClue: { await clues.delete($0) },
            deleteArchive: { [archiveStore] in await archiveStore.deleteFlightArchive(current) }
        )
        // Always finalize the crash-recovery journal so cold start cannot re-promote.
        try? await waypointAppendJournal.acknowledgeRecovered(flightID: current.id)
        await refreshAwaitingMapState()
        if result.succeeded {
            AppleLog.info("AwaitingMap", result.logSummary(for: current))
        } else {
            AppleLog.warning("AwaitingMap", result.logSummary(for: current))
            archiveStatus = "Flight log was not fully discarded; try again."
        }
        return result.succeeded
    }

    private func queueCompletedDeferredFlights() async {
        await awaitingMapJournal.ready()
        let entries = await awaitingMapJournal.entries
        let mapID = publicationMapID, teamID = publicationTeamID
        let publications = await Task.detached(priority: .utility) {
            entries.filter { $0.finished && $0.decision == "publish" && $0.mapID == mapID && $0.teamID == teamID }
                .map { (id: $0.id, publication: $0.publication) }
        }.value
        for entry in publications {
            guard !Task.isCancelled, mapID == publicationMapID, teamID == publicationTeamID else { return }
            do {
                try await caltopoPublisher.queueDeferredArchive(entry.publication)
                try await awaitingMapJournal.markQueued(id: entry.id)
            } catch { archiveStatus = "Publication remains pending: \(error.localizedDescription)" }
        }
    }
    @Published private(set) var tracks: [RidAircraftTrack] = []
    @Published private(set) var acceptedObservationCount = 0
    @Published private(set) var filteredObservationCount = 0
    @Published private(set) var duplicatePositionFilterCount = 0
    @Published private(set) var minimumDistanceFilterCount = 0
    @Published private(set) var implausibleSpeedFilterCount = 0
    @Published private(set) var horizontalAccuracyFilterCount = 0
    @Published private(set) var invalidObservationCount = 0
    @Published private(set) var archivedTrackCount = 0
    @Published private(set) var archiveStatus = "No archived tracks"
    @Published private(set) var trackerArchiveStatus = "Tracker archive not configured"
    @Published private(set) var latestArchiveURL: URL?
    @Published private(set) var caltopoStatus = "Publishing disabled"
    /// Non-nil while Map Options Disconnect finishes owned LiveTracks off the main actor.
    @Published private(set) var mapDisconnectProgress: String?
    @Published private(set) var caltopoRTTMilliseconds: Int64?
    private var aolLoggedReasons: [String:String] = [:]
    private var aolRequests: [String: UUID] = [:]
    private var aolRequestInputs: [String: OperationalAltitudeCoordinator.AOLInput] = [:]
    private var aolWorkGate = OperationalSurfaceWorkGate()
    @Published private(set) var altitudeDisplayByAircraftID: [String: OperationalAircraftAltitudeDisplay] = [:] {
        didSet {
            for (id, display) in altitudeDisplayByAircraftID {
                let old = oldValue[id]
                if old?.positionStale != display.positionStale || old?.aol.status != display.aol.status {
                    AppleLog.info("AOL", "Display transition: ATO=\(display.atoLabel) AGL=\(display.aglLabel) AOL=\(display.aolLabel) positionStale=\(display.positionStale) reason=\(display.aol.reason)")
                }
            }
        }
    }
    @Published private(set) var lastValidRIDUpdateAt: Date?
    @Published private(set) var lastRIDMessageAt: Date?
    @Published private(set) var peerTrafficTracks: [RidAircraftTrack] = []
    @Published private(set) var peerTrafficMappedIDByAircraftID: [String: String] = [:]

    private let store = RidTrackStore()
    private let peerTrafficStore = RidTrackStore(policy: RidTrackPolicy(activeTimeout: 30))
    private let archiveStore = AppleTrackArchiveStore()
    private let caltopoPublisher = AppleCaltopoPublisher()
    private let terrainService = AppleTerrainElevationService()
    private var altitudeCoordinatorByAircraftID: [String: OperationalAltitudeCoordinator] = [:]
    private var terrainTasks: [String: Task<Void, Never>] = [:]
    private var terrainRequestKeyByAircraftID: [String: String] = [:]
    private var terrainResolvedKeyByAircraftID: [String: String] = [:]
    private var centerpointElevationCache: [String: (inputKey: String, sample: OperationalCenterpointElevation.Sample)] = [:]
    private var lastHorizontalAccuracyCodeByAircraftID: [String: UInt8] = [:]
    private var observationTasks: [String: Task<Void, Never>] = [:]
    private var aircraftMessageTasks: [String: Task<Void, Never>] = [:]
    private var ridMessageTimeTasks: [String: Task<Void, Never>] = [:]
    private var agingTask: Task<Void, Never>?
    private var demoTask: Task<Void, Never>?
    private var caltopoEventTask: Task<Void, Never>?
    private var coordinationEventTask: Task<Void, Never>?
    private var peerCoordinator: AppleTrackerCoordinator?
    private var identityProvider: ((String) -> RidAircraftIdentity?)?
    private var publicationSuppressionProvider: ((String) -> Bool)? = { _ in true }
    private var ownershipContextProvider: ((String) -> FlightOwnershipContext)?
    private var flightRecordingAllowed: ((String) -> Bool)?
    private var peerConfirmationConsumer: ((TrackerCoordinationIdentity) -> Void)?
    private var foreignOwnerConsumer: ((String, String) -> Void)?
    private var peerConfirmationClearer: ((String) -> Void)?
    private var flightEndConsumer: ((String) -> Void)?
    /// Flight ids this tablet owned while they were flying. A later takeover still publishes them.
    private var ownedFlightIDs: Set<String> = []
    /// Verified Mine segments. Unverified Mine stays on the hold path and is not in this set.
    private var ownedFlightMayUpload: Set<String> = []
    /// Aircraft whose current points were recorded while another tablet held the lease.
    private var shadowedAircraft: Set<String> = []
    /// The grant time for the ownership we already split. A later event must not split again.
    private var ownershipGrantedAtByAircraft: [String: Date] = [:]
    private var peerTrafficLatestSampleAtByAircraftID: [String: Date] = [:]
    private var pairedVideoActivityProvider: (() -> [String: Date])?
    private var validatedSEIPositionProvider:
        (([RidAircraftTrack], Date) -> [String: AppleDJICameraTelemetry])?
    private var lastSEIPublicationAtByAircraftID: [String: Date] = [:]
    private var activeCaltopoRemoteIDs: Set<String> = []
    private var pendingPublication: [String: [RidAircraftTrack]] = [:]
    private var publicationChains: [String: Task<Void, Never>] = [:]
    private var thumbnailMetadataRefreshTasks: [String: Task<Void, Never>] = [:]
    private var ownershipActivationTasks: [String: Task<Void, Never>] = [:]
    private var archiveConfiguration: AppleTrackArchiveConfiguration?
    private var localDeviceMarker: CaltopoDeviceMarker?
    private var locationConsent = AppleLocationConsent()
    private var localDeviceMarkerPublishingEnabled = true
    private weak var clueStore: AppleClueStore?
    /// Clues saved, changed or deleted after their flight ended whose KMZ rebuild is not queued yet.
    private var lateClues: [UUID: OperationalClueRecord] = [:]
    private var rewriteTask: Task<Void, Never>?
    private var rewriteAgain = false
    private var tracksPublishDeadline: Date?
    private var tracksPublishTask: Task<Void, Never>?

    func bind(to observations: AsyncStream<RidObservation>, sourceID: String) {
        guard observationTasks[sourceID] == nil else { return }
        // Capture the store actor reference on MainActor, then ingest off-main so
        // radio bursts do not queue behind SwiftUI/MapKit work (receiveToStartMs).
        let trackStore = store
        observationTasks[sourceID] = Task.detached { [weak self] in
            for await observation in observations {
                guard !Task.isCancelled else { return }
                // SEI gate must run before store.ingest; it reads MainActor UI state only.
                let shouldIngest = await MainActor.run { [weak self] () -> Bool in
                    guard let self else { return false }
                    if observation.source != .djiVideo,
                       let accepted = self.lastAcceptedStreamAt[observation.aircraftId],
                       Date().timeIntervalSince(accepted) >= 0,
                       Date().timeIntervalSince(accepted) <= 3,
                       self.validatedSEIPositionProvider?(self.tracks, Date())[observation.aircraftId] != nil {
                        return false
                    }
                    return true
                }
                guard shouldIngest else { continue }
                let ingestStartedAt = Date()
                let result = await trackStore.ingest(observation)
                await self?.applyIngestResult(
                    observation,
                    result: result,
                    ingestStartedAt: ingestStartedAt
                )
            }
        }
        agingTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1))
                guard !Task.isCancelled, let self else { return }
                let inactive = await self.store.removeInactive(
                    pairedVideoLastActivityAt: self.pairedVideoActivityProvider?() ?? [:]
                )
                for track in inactive {
                    let recording = CaltopoRecordingAssociation(
                        track: track, identity: self.identityProvider?(track.aircraftID))
                    // Snapshot publish gate before archive's flightEndConsumer clears DCP.
                    let publicationDecision = self.publicationDecision(for: track.aircraftID)
                    let ownedDuringFlight = self.flightWasOwned(track)
                    await self.archive(track, publishFlightEnd: true, ownedDuringFlight: ownedDuringFlight)
                    self.pendingPublication.removeValue(forKey: track.aircraftID)
                    self.lastSEIPublicationAtByAircraftID.removeValue(
                        forKey: track.aircraftID
                    )
                    await self.finishPublication(
                        track: track,
                        recording: recording,
                        publicationDecision: publicationDecision,
                        ownedDuringFlight: ownedDuringFlight
                    )
                    self.terrainTasks.removeValue(forKey: track.aircraftID)?.cancel()
                    self.terrainRequestKeyByAircraftID.removeValue(forKey: track.aircraftID)
                    self.terrainResolvedKeyByAircraftID.removeValue(forKey: track.aircraftID)
                    self.lastHorizontalAccuracyCodeByAircraftID.removeValue(forKey: track.aircraftID)
                    self.aolRequests.removeValue(forKey: track.aircraftID)
                    self.aolRequestInputs.removeValue(forKey: track.aircraftID)
                    self.aolLoggedReasons.removeValue(forKey: track.aircraftID)
                    self.aolWorkGate.forget(aircraft: track.aircraftID)
                    self.altitudeCoordinatorByAircraftID.removeValue(forKey: track.aircraftID)
                    self.altitudeDisplayByAircraftID.removeValue(forKey: track.aircraftID)
                }
                await self.ingestFreshStreamPositions()
                // Give aircraft that have waited longest first access to the single worker.
                for (id, coordinator) in self.altitudeCoordinatorByAircraftID.sorted(by: {
                    self.aolWorkGate.lastStartedAt(aircraft: $0.key) < self.aolWorkGate.lastStartedAt(aircraft: $1.key)
                }) {
                    self.scheduleAOL(remoteID: id, coordinator: coordinator)
                    self.altitudeDisplayByAircraftID[id] = self.altitudeCoordinatorByAircraftID[id]?.display
                }
                let snapshot = await self.store.snapshot()
                self.publishFreshSEIPositions(from: snapshot)
                if snapshot != self.tracks {
                    self.tracks = snapshot
                }
                _ = await self.peerTrafficStore.removeInactive()
                let peerSnapshot = await self.peerTrafficStore.snapshot()
                if peerSnapshot != self.peerTrafficTracks {
                    self.peerTrafficTracks = peerSnapshot
                    let activeIDs = Set(peerSnapshot.map(\.aircraftID))
                    self.peerTrafficMappedIDByAircraftID = self.peerTrafficMappedIDByAircraftID
                        .filter { activeIDs.contains($0.key) }
                    self.peerTrafficLatestSampleAtByAircraftID = self.peerTrafficLatestSampleAtByAircraftID
                        .filter { activeIDs.contains($0.key) }
                }
            }
        }
        caltopoEventTask = Task { [weak self, caltopoPublisher] in
            for await event in caltopoPublisher.events {
                guard !Task.isCancelled, let self else { return }
                switch event {
                case .disabled:
                    self.activeCaltopoRemoteIDs.removeAll()
                    self.updateCaltopoThumbnailRefreshTargets()
                    self.caltopoStatus = "Publishing disabled"
                    self.caltopoRTTMilliseconds = nil
                case .ready:
                    self.activeCaltopoRemoteIDs.removeAll()
                    self.updateCaltopoThumbnailRefreshTargets()
                    self.caltopoStatus = "Ready"
                    self.caltopoRTTMilliseconds = nil
                case let .trackStarted(id):
                    self.activeCaltopoRemoteIDs.insert(id)
                    self.updateCaltopoThumbnailRefreshTargets()
                    self.caltopoStatus = "Started \(id)"
                    // First live track for this map session may now publish the device marker.
                    if let marker = self.localDeviceMarker {
                        self.publishLocalDeviceMarker(marker, force: true)
                    }
                case let .pointPublished(id, rttMilliseconds):
                    self.caltopoStatus = "Published \(id)"
                    self.caltopoRTTMilliseconds = rttMilliseconds
                case let .trackStopped(id):
                    self.activeCaltopoRemoteIDs.remove(id)
                    self.lastSEIPublicationAtByAircraftID.removeValue(forKey: id)
                    self.updateCaltopoThumbnailRefreshTargets()
                    self.caltopoStatus = "Stopped \(id)"
                case let .trackArchived(liveTrackID, remoteID, folderTitle):
                    Task { [weak self] in
                        guard let self else { return }
                        do {
                            _ = try await self.awaitingMapJournal.confirmArchive(
                                remoteID: remoteID,
                                flightID: nil,
                                archiveId: liveTrackID,
                                folderTitle: folderTitle
                            )
                            try await self.awaitingMapJournal.pruneConfirmedArchives()
                            await self.refreshAwaitingMapState()
                        } catch {
                            self.archiveStatus =
                                "Archive confirmation could not be saved: \(error.localizedDescription)"
                        }
                    }
                case let .failed(message):
                    self.caltopoStatus = message.hasPrefix("CalTopo server unavailable") ? message : "Error: \(message)"
                    self.caltopoRTTMilliseconds = nil
                }
            }
        }
    }

    func bindAircraftMessages(
        to messages: AsyncStream<RidAircraftMessage>,
        sourceID: String
    ) {
        guard aircraftMessageTasks[sourceID] == nil else { return }
        aircraftMessageTasks[sourceID] = Task { [weak self] in
            for await message in messages {
                guard !Task.isCancelled, let self else { return }
                if await self.store.noteAircraftMessage(message) {
                    self.tracks = await self.store.snapshot()
                }
            }
        }
    }

    func bindRIDMessageTimes(to messageTimes: AsyncStream<Date>, sourceID: String) {
        guard ridMessageTimeTasks[sourceID] == nil else { return }
        ridMessageTimeTasks[sourceID] = Task { [weak self] in
            for await receivedAt in messageTimes {
                guard !Task.isCancelled, let self else { return }
                self.noteRIDMessage(receivedAt: receivedAt)
            }
        }
    }

    func ingest(_ observation: RidObservation) async {
        let ingestStartedAt = Date()
        if observation.source != .djiVideo,
           let accepted = lastAcceptedStreamAt[observation.aircraftId],
           Date().timeIntervalSince(accepted) >= 0, Date().timeIntervalSince(accepted) <= 3,
           validatedSEIPositionProvider?(tracks, Date())[observation.aircraftId] != nil { return }
        let result = await store.ingest(observation)
        await applyIngestResult(observation, result: result, ingestStartedAt: ingestStartedAt)
    }

    /// UI-side apply after store ingest completed off-main (or on-main for SEI/local callers).
    private func applyIngestResult(
        _ observation: RidObservation,
        result: RidTrackIngestOutcome,
        ingestStartedAt: Date
    ) async {
        defer {
            // Coordinates are deliberately excluded so durable privacy filtering preserves the
            // receive/apply timing evidence needed to distinguish radio gaps from UI backlog.
            if let count = LogThrottle.summarize(key: "rid.track_ingest", intervalMs: 60_000) {
                AppleLog.info("RIDTiming", "stage=track_ingest count=\(count) aircraft=\(observation.aircraftId) transport=\(observation.source.rawValue) processingMs=\(Int(Date().timeIntervalSince(ingestStartedAt) * 1_000))")
            }
        }
        if observation.source != .djiVideo,
           let accepted = lastAcceptedStreamAt[observation.aircraftId],
           Date().timeIntervalSince(accepted) >= 0, Date().timeIntervalSince(accepted) <= 3,
           validatedSEIPositionProvider?(tracks, Date())[observation.aircraftId] != nil { return }
        switch result {
        case let .accepted(track):
            acceptedObservationCount += 1
            if let pending = pendingConfirmedIdentities[track.aircraftID],
               FlightConfirmationWindow.matches(confirmedAt: pending.confirmedAt, endedAt: pending.endedAt,
                   flightStartedAt: track.flightStartedAt, lastMessageAt: track.lastAircraftMessageAt) {
                let id = RidFlightID.make(aircraftID: track.aircraftID, startedAt: track.flightStartedAt)
                confirmedFlightIdentities[id] = pending.identity
                pendingConfirmedIdentities.removeValue(forKey: track.aircraftID)
            }
            if observation.source == .djiVideo {
                if lastAcceptedStreamAt[observation.aircraftId] == nil {
                    AppleLog.info("VideoTelemetry", "First accepted stream position aircraft=\(observation.aircraftId) height=\(observation.heightMeters.map(String.init(describing:)) ?? "unknown")")
                }
                lastAcceptedStreamAt[observation.aircraftId] = observation.receivedAt
            }
            if observation.source != .djiVideo {
                lastValidRIDUpdateAt = max(lastValidRIDUpdateAt ?? observation.receivedAt, observation.receivedAt)
            }
            if let code = observation.horizontalAccuracyCode {
                lastHorizontalAccuracyCodeByAircraftID[track.aircraftID] = code
            }
            if peerCoordinator?.isLocalOwner(remoteID: track.aircraftID) == true,
               peerCoordinator?.isLocalAlertEligible(remoteID: track.aircraftID) == true {
                rememberOwnedFlight(track)
            }
            recordAwaitingFlight(track)
            appendWaypointJournal(track: track, observation: observation)
            logAcceptedObservation(track)
            updateAltitude(for: track)
            if publicationSuppressionProvider?(track.aircraftID) == true {
                pendingPublication.removeValue(forKey: track.aircraftID)
            } else {
                peerCoordinator?.observe(track: track, identity: identityProvider?(track.aircraftID))
                if peerCoordinator?.publicationAllowed(remoteID: track.aircraftID) != false {
                    flushPendingPublication(remoteID: track.aircraftID)
                    publish(track)
                } else {
                    var queued = pendingPublication[track.aircraftID, default: []]
                    queued.append(track)
                    if queued.count > 500 { queued.removeFirst(queued.count - 500) }
                    pendingPublication[track.aircraftID] = queued
                }
            }
        case let .telemetryOnly(track, reason):
            acceptedObservationCount += 1
            if observation.source == .djiVideo {
                lastAcceptedStreamAt[observation.aircraftId] = observation.receivedAt
            } else {
                lastValidRIDUpdateAt = max(lastValidRIDUpdateAt ?? observation.receivedAt, observation.receivedAt)
            }
            if let code = observation.horizontalAccuracyCode {
                lastHorizontalAccuracyCodeByAircraftID[track.aircraftID] = code
            }
            updateAltitude(for: track)
            switch reason {
            case .duplicatePosition: duplicatePositionFilterCount += 1
            case .tooFrequentWaypoint: break
            case .belowMinimumDistance: minimumDistanceFilterCount += 1
            case .implausibleSpeed: break
            }
        // Rejected quality samples update signal presence only, never altitude/freshness.
        case let .signalOnly(track, reason):
            filteredObservationCount += 1
            switch reason {
            case .duplicatePosition:
                duplicatePositionFilterCount += 1
            case .tooFrequentWaypoint:
                break
            case .belowMinimumDistance:
                minimumDistanceFilterCount += 1
            case let .implausibleSpeed(metersPerSecond):
                implausibleSpeedFilterCount += 1
                AppleLog.warning(
                    "RemoteID",
                    String(
                        format: "rid_filter remoteId=%@ reason=implausible_speed speedMph=%.1f transport=%@ rssi=%@",
                        track.aircraftID,
                        metersPerSecond * 2.236936,
                        observation.source.rawValue,
                        observation.signalStrengthDbm.map(String.init) ?? "unknown"
                    )
                )
            }
            logFilterSummaryIfNeeded()
        case let .rejectedHorizontalAccuracy(code, track):
            filteredObservationCount += 1
            horizontalAccuracyFilterCount += 1
            // The location message was received and decoded, but rejected by the
            // configured quality threshold; include it in the operator-facing invalid total.
            invalidObservationCount += 1
            let remoteID = track?.aircraftID ?? RidTrackStore.canonicalAircraftID(observation.aircraftId)
            if lastHorizontalAccuracyCodeByAircraftID[remoteID] != code {
                AppleLog.warning(
                    "RemoteID",
                    "rid_filter remoteId=\(remoteID) reason=horizontal_accuracy code=\(code) requiredCode=\(await store.policy.minimumHorizontalAccuracyCode) transport=\(observation.source.rawValue)"
                )
            }
            lastHorizontalAccuracyCodeByAircraftID[remoteID] = code
            logFilterSummaryIfNeeded()
        case .rejectedInvalidObservation:
            filteredObservationCount += 1
            invalidObservationCount += 1
            AppleLog.warning(
                "RemoteID",
                "rid_reject remoteId=\(observation.aircraftId) reason=invalid_observation transport=\(observation.source.rawValue)"
            )
            logFilterSummaryIfNeeded()
        }
        // Coalesce UI track publishes so MapKit is not rebuilt on every radio packet.
        let now = Date()
        if tracksPublishDeadline == nil || now >= (tracksPublishDeadline ?? .distantPast) {
            tracksPublishDeadline = now.addingTimeInterval(0.08)
            tracks = await store.snapshot()
        } else {
            scheduleCoalescedTracksPublish()
        }
    }

    private func scheduleCoalescedTracksPublish() {
        guard tracksPublishTask == nil else { return }
        let deadline = tracksPublishDeadline ?? Date().addingTimeInterval(0.08)
        tracksPublishTask = Task { [weak self] in
            let delay = max(0, deadline.timeIntervalSinceNow)
            if delay > 0 { try? await Task.sleep(for: .seconds(delay)) }
            guard !Task.isCancelled, let self else { return }
            self.tracksPublishTask = nil
            self.tracksPublishDeadline = nil
            self.tracks = await self.store.snapshot()
        }
    }

    private func logFilterSummaryIfNeeded() {
        guard filteredObservationCount.isMultiple(of: 25) else { return }
        AppleLog.info(
            "RemoteID",
            "rid_filter_summary total=\(filteredObservationCount) duplicate=\(duplicatePositionFilterCount) " +
                "underMinimumDistance=\(minimumDistanceFilterCount) implausibleSpeed=\(implausibleSpeedFilterCount) " +
                "horizontalAccuracy=\(horizontalAccuracyFilterCount) invalid=\(invalidObservationCount)"
        )
    }

    func configureTrackPolicy(
        minimumDistanceFeet: Int,
        activeTimeoutSeconds: Int,
        minimumHorizontalAccuracyCode: UInt8 = 9
    ) {
        Task { [store, peerTrafficStore] in
            var policy = await store.policy
            policy.minimumDistanceMeters = Double(max(2, minimumDistanceFeet)) * 0.3048
            policy.activeTimeout = TimeInterval(max(1, activeTimeoutSeconds))
            policy.minimumHorizontalAccuracyCode = min(max(minimumHorizontalAccuracyCode, 9), 12)
            await store.updatePolicy(policy)
            await peerTrafficStore.updatePolicy(policy)
        }
    }

    func configurePairedVideoActivity(
        _ provider: @escaping () -> [String: Date],
        validatedSEIPositionProvider: @escaping
            ([RidAircraftTrack], Date) -> [String: AppleDJICameraTelemetry]
    ) {
        pairedVideoActivityProvider = provider
        self.validatedSEIPositionProvider = validatedSEIPositionProvider
    }

    private func noteRIDMessage(receivedAt: Date) {
        lastRIDMessageAt = max(lastRIDMessageAt ?? receivedAt, receivedAt)
        AppleApplicationCleanupCenter.shared.noteRIDMessage(receivedAt: receivedAt)
    }

    /// Connects the clue store: clues that change after their flight ended rebuild that flight's KMZ. Also runs the launch-time
    /// archive sweep and retries queued KMZ rebuilds.
    func attachClueStore(_ store: AppleClueStore) {
        clueStore = store
        store.clueChanged = { [weak self] record in self?.clueChangedAfterFlight(record) }
        store.ensureMapArtifacts = { [weak self] reason in
            guard let self else { throw CancellationError() }
            return try await self.ensureMapArtifacts(reason: reason)
        }
        store.cachedTrackFolderID = { [weak self] in
            guard let self else { return nil }
            return await self.caltopoPublisher.cachedTrackFolderID()
        }
        store.awaitInitialFullReadForClue = { [weak self] timeout in
            guard let self else { return true }
            return await self.caltopoPublisher.awaitInitialFullReadForClue(timeoutSeconds: timeout)
        }
        Task { [archiveStore] in
            // App-sandbox FlightStorage is durable without an Android-style Archive Dir
            // bookmark. Soft-unavailable Documents must not take down startup.
            if await archiveStore.documentsUnavailable {
                AppleLog.warning(
                    "Archive",
                    "Documents directory unavailable at launch; tracks stay in temporary FlightStorage until Documents returns"
                )
            }
            await archiveStore.launchSweep()
            self.scheduleArchiveRewrites()
        }
    }

    /// Waypoints of the live flight that owns `record`, or nil when that flight has ended.
    func bindingPoints(for record: OperationalClueRecord) async -> [ClueBindingPoint]? {
        await bindingPoints(aircraftID: record.aircraftID,
                      captureTimeMs: record.binding?.captureTimeMs ?? ClueBindingPoint.milliseconds(record.capturedAt))
    }

    /// Waypoints (drone clock) of the aircraft's live flight around `captureTimeMs`, or nil when
    /// that flight has ended.
    func bindingPoints(aircraftID: String, captureTimeMs captureMs: Int64) async -> [ClueBindingPoint]? {
        let canonical = RidTrackStore.canonicalAircraftID(aircraftID)
        guard let track = tracks.first(where: { RidTrackStore.canonicalAircraftID($0.aircraftID) == canonical })
        else { return nil }
        let snapshot = track.points
        return await Task.detached(priority: .utility) {
            let points = snapshot.map(ClueBindingPoint.init(trackPoint:))
            if let first = points.map(\.timeMs).min(),
               captureMs < first - Int64(AwaitingMapClueMatch.leadingSeconds * 1_000) { return nil }
            return points
        }.value
    }

    /// Id of the live flight a clue would bind to: the open journal entry's id when there is one
    /// (RidFlightID for entries created by this build), else the live track's RidFlightID.
    func liveFlightID(aircraftID: String) -> String? {
        let canonical = RidTrackStore.canonicalAircraftID(aircraftID)
        if let entry = awaitingOpenCanonicalFlights[canonical] { return entry.id }
        return tracks.first { RidTrackStore.canonicalAircraftID($0.aircraftID) == canonical }
            .map { RidFlightID.make(aircraftID: $0.aircraftID, startedAt: $0.flightStartedAt) }
    }

    private func clueChangedAfterFlight(_ record: OperationalClueRecord) {
        // A live flight writes its KMZ when it ends.
        Task {
            guard await bindingPoints(for: record) == nil, !Task.isCancelled else { return }
            lateClues[record.id] = record
            scheduleArchiveRewrites()
        }
    }

    /// Queues KMZ rebuilds for late clues and processes every queued rebuild (also after launch).
    private func scheduleArchiveRewrites() {
        guard rewriteTask == nil else { rewriteAgain = true; return }
        rewriteAgain = false
        rewriteTask = Task { [weak self, archiveStore] in
            guard let self else { return }
            for (id, record) in self.lateClues {
                // A clue not yet archivable stays queued; the next archive retries it.
                if await archiveStore.enqueueRewrite(for: record) { self.lateClues.removeValue(forKey: id) }
            }
            for job in await archiveStore.pendingRewrites() {
                let clues = self.clueStore?.clues(aircraftID: job.aircraftID) ?? []
                let updated = await archiveStore.performRewrite(job, clues: clues)
                await self.clueStore?.applyArchivedBindings(updated)
            }
            self.rewriteTask = nil
            if self.rewriteAgain { self.scheduleArchiveRewrites() }
        }
    }

    func configureFlightRecording(_ provider: @escaping (String) -> Bool) {
        flightRecordingAllowed = provider
    }

    func configurePublicationSuppression(_ provider: @escaping (String) -> Bool) {
        publicationSuppressionProvider = provider
    }

    func suppressCaltopoPublication(remoteID: String) {
        guard !remoteID.isEmpty else { return }
        pendingPublication.removeValue(forKey: remoteID)
        ownershipActivationTasks.removeValue(forKey: remoteID)?.cancel()
        let publication = publicationChains.removeValue(forKey: remoteID)
        publication?.cancel()
        let flightID = liveFlightID(aircraftID: remoteID)
        Task { [caltopoPublisher, publicationLedger, awaitingMapJournal] in
            _ = await publication?.value
            await caltopoPublisher.discard(remoteID: remoteID)
            if let flightID {
                try? await publicationLedger.remember(flightID: flightID, disposition: .declined)
                _ = try? await awaitingMapJournal.discard(id: flightID)
            }
        }
    }

    func cameraFootprintReference(remoteID: String) -> CameraFootprintHeightChoice {
        guard let coordinator = altitudeCoordinatorByAircraftID[remoteID] else { return .unavailable }
        let display = coordinator.display
        let anchor = coordinator.aolInput.takeoff
        let positionStale = display.positionStale || !coordinator.hasFreshAOLTelemetry
        let choice = selectCameraFootprintHeight(
            positionStale: positionStale,
            currentLatitude: coordinator.currentCoordinate?.latitude ?? .nan,
            currentLongitude: coordinator.currentCoordinate?.longitude ?? .nan,
            aglUsesDem: display.aglUsesTerrain,
            aglAvailable: display.aglStatus == .available,
            aglStale: display.aglStale,
            aglMeters: display.aglFeet.map { $0 * 0.3048 },
            atoAvailable: display.atoStatus == .available,
            anchorLatitude: anchor?.latitude,
            anchorLongitude: anchor?.longitude,
            atoMeters: coordinator.aolInput.height
        )
        // Build 490: hold the last good DEM height 3 s through stale or pending lookups, and smooth it.
        let filter = footprintHeightFilters[remoteID] ?? CameraFootprintHeightFilter()
        footprintHeightFilters[remoteID] = filter
        return filter.apply(nowMs: Int64(ProcessInfo.processInfo.systemUptime * 1000), choice: choice, positionStale: positionStale)
    }

    private var footprintHeightFilters: [String: CameraFootprintHeightFilter] = [:]

    func canCalibrateAltitude(remoteID: String) -> Bool {
        altitudeCoordinatorByAircraftID[remoteID]?.canManualCalibrate == true
    }

    func manualCalibrateAltitude(remoteID: String) {
        guard var coordinator = altitudeCoordinatorByAircraftID[remoteID], coordinator.canManualCalibrate else { return }
        coordinator.manualCalibrateAtFiftyFeet()
        altitudeCoordinatorByAircraftID[remoteID] = coordinator
        altitudeDisplayByAircraftID[remoteID] = coordinator.display
        scheduleTerrain(remoteID: remoteID, coordinator: coordinator)
        scheduleAOL(remoteID:remoteID,coordinator:coordinator)
        AppleLog.info("Terrain", "Manual ATO/AGL calibration remoteId=\(remoteID) targetFt=50")
    }

    /// Snapshot-only DEM datum for clue height recovery (matches Android `clueDemAltitudeReference`).
    func clueDemAltitudeReference(aircraftID: String) -> ClueDemAltitudeReference? {
        altitudeCoordinatorByAircraftID[aircraftID]?.clueDemAltitudeReference
    }

    /// Off-main DEM sample for clue height recovery; never blocks the UI thread.
    func sampleTerrainElevation(latitude: Double, longitude: Double) async -> OperationalTerrainSample? {
        await terrainService.sample(latitude: latitude, longitude: longitude)
    }

    /// Local S1M/GeoTIFF only — used for bind-time and ray-march steps so EPQS cannot poison `usingLocalDEM`.
    func sampleLocalTerrainElevation(latitude: Double, longitude: Double) async -> OperationalTerrainSample? {
        await terrainService.sampleLocal(latitude: latitude, longitude: longitude)
    }

    /// One catalog rebuild before a clue form/post-save walk. Never from RID/map/video paths.
    func prepareLocalCatalogForClueSampling() async {
        await terrainService.prepareLocalCatalogForClueSampling()
    }

    /// Prefer on-disk S1M for the aircraft sample so off-nadir walks ray-march local tiles, not EPQS.
    func projectClueWithTerrain(
        observation: RidObservation,
        headingDegrees: Double?,
        aglMeters: Double?,
        gimbalAngleDegrees: Double,
        terrainReferenceLatitude: Double? = nil,
        terrainReferenceLongitude: Double? = nil,
        relativeUpMeters: Double? = nil,
        localOnly: Bool = false
    ) async -> OperationalClueProjection {
        let terrainService = self.terrainService
        return await OperationalClueGeometry.projectWithTerrain(
            droneLatitude: observation.latitude,
            droneLongitude: observation.longitude,
            droneAltitudeMeters: observation.altitudeMeters,
            headingDegrees: headingDegrees,
            aglMeters: aglMeters,
            gimbalAngleDegrees: gimbalAngleDegrees,
            terrainReferenceLatitude: terrainReferenceLatitude,
            terrainReferenceLongitude: terrainReferenceLongitude,
            relativeUpMeters: relativeUpMeters,
            sampleElevationMeters: { latitude, longitude in
                if let local = await terrainService.sampleLocal(latitude: latitude, longitude: longitude) {
                    return local
                }
                if localOnly { return nil }
                return await terrainService.sample(latitude: latitude, longitude: longitude)
            },
            sampleLocalElevationMeters: { latitude, longitude in
                await terrainService.sampleLocal(latitude: latitude, longitude: longitude)
            }
        )
    }

    /// Post-save S1M refine for a flat-ground publish. Never blocks Submit; edits local + CalTopo when terrain hits.
    func schedulePostSaveClueTerrainRefine(
        recordID: UUID,
        draft: AppleClueDraft,
        store: AppleClueStore,
        format: OperationalCoordinateDisplayFormat
    ) {
        guard !draft.terrainProjectionApplied,
              !OperationalClueDescription.isNadirGimbal(draft.gimbalAngleDegrees)
        else { return }
        let terrainService = self.terrainService
        let height = draft.projectionHeightMeters ?? draft.aglMeters ?? draft.atoMeters
        Task.detached(priority: .utility) {
            let catalogStarted = ContinuousClock.now
            await terrainService.prepareLocalCatalogForClueSampling()
            guard !Task.isCancelled else { return }
            let catalogMs = clueElapsedMilliseconds(since: catalogStarted)
            let flat = OperationalClueGeometry.project(
                droneLatitude: draft.droneLatitude,
                droneLongitude: draft.droneLongitude,
                droneAltitudeMeters: draft.droneAltitudeMeters,
                headingDegrees: draft.headingDegrees,
                aglMeters: height,
                gimbalAngleDegrees: draft.gimbalAngleDegrees
            )
            let timedOutFlat = OperationalClueProjection(
                latitude: flat.latitude,
                longitude: flat.longitude,
                altitudeMeters: flat.altitudeMeters,
                flatFallbackReason: "terrain refine timed out"
            )
            // Hard wall-clock cap: cancellation alone cannot stop a stuck GeoTIFF decode.
            let (projection, timing) = await ClueHardTimeout.race(
                milliseconds: 8_000,
                operation: {
                    var result = await terrainService.projectLocalClueRayMarch(
                        droneLatitude: draft.droneLatitude,
                        droneLongitude: draft.droneLongitude,
                        droneAltitudeMeters: draft.droneAltitudeMeters,
                        headingDegrees: draft.headingDegrees,
                        aglMeters: height,
                        gimbalAngleDegrees: draft.gimbalAngleDegrees,
                        terrainReferenceLatitude: draft.terrainReferenceLatitude,
                        terrainReferenceLongitude: draft.terrainReferenceLongitude,
                        relativeUpMeters: draft.relativeUpMeters
                    )
                    result.1.catalogMs += catalogMs
                    return result
                },
                fallback: (timedOutFlat, OperationalClueRayMarchTiming())
            )
            AppleLog.info("Clue", timing.infoLine + " stage=post-save id=\(recordID)")
            AppleLog.info(
                "Clue",
                OperationalClueProjectionLog.line(
                    projection: projection,
                    aircraftLatitude: draft.droneLatitude,
                    aircraftLongitude: draft.droneLongitude,
                    gimbalPitchDegrees: draft.gimbalAngleDegrees,
                    gimbalYawDegrees: draft.headingDegrees
                ) + " stage=post-save id=\(recordID)"
            )
            if !projection.terrainProjectionApplied {
                let reason = projection.flatFallbackReason ?? "DEM terrain unavailable"
                AppleLog.info(
                    "Clue",
                    String(
                        format: "Clue DEM miss reason=%@ demSource=%@ stage=post-save id=%@",
                        locale: Locale(identifier: "en_US_POSIX"),
                        reason,
                        projection.demSource ?? "none",
                        recordID.uuidString
                    )
                )
                return
            }
            await store.applyTerrainProjectionRefine(id: recordID, projection: projection, format: format)
        }
    }

    /// Best-effort S1M ray-march with a short deadline. Flat only when tiles miss or the walk does not finish in time.
    /// Caller must have prepared the local catalog when this is a clue form/post-save walk.
    func projectClueWithTerrainBounded(
        observation: RidObservation,
        headingDegrees: Double?,
        aglMeters: Double?,
        gimbalAngleDegrees: Double,
        terrainReferenceLatitude: Double? = nil,
        terrainReferenceLongitude: Double? = nil,
        relativeUpMeters: Double? = nil,
        timeoutMilliseconds: UInt64 = 300,
        prepareCatalog: Bool = false
    ) async -> OperationalClueProjection {
        let flat = OperationalClueGeometry.project(
            droneLatitude: observation.latitude,
            droneLongitude: observation.longitude,
            droneAltitudeMeters: observation.altitudeMeters,
            headingDegrees: headingDegrees,
            aglMeters: aglMeters,
            gimbalAngleDegrees: gimbalAngleDegrees
        )
        let timedOutFlat = OperationalClueProjection(
            latitude: flat.latitude,
            longitude: flat.longitude,
            altitudeMeters: flat.altitudeMeters,
            flatFallbackReason: "terrain refine timed out"
        )
        let terrainService = self.terrainService
        let preparedCatalogMs: Double
        if prepareCatalog {
            let catalogStarted = ContinuousClock.now
            await terrainService.prepareLocalCatalogForClueSampling()
            preparedCatalogMs = clueElapsedMilliseconds(since: catalogStarted)
            if Task.isCancelled { return flat }
        } else {
            preparedCatalogMs = 0
        }
        // Detached race: MainActor-inherited task groups cannot wake the timeout while work is hopping back.
        let (projection, timing) = await ClueHardTimeout.race(
            milliseconds: timeoutMilliseconds,
            operation: {
                var result = await terrainService.projectLocalClueRayMarch(
                    droneLatitude: observation.latitude,
                    droneLongitude: observation.longitude,
                    droneAltitudeMeters: observation.altitudeMeters,
                    headingDegrees: headingDegrees,
                    aglMeters: aglMeters,
                    gimbalAngleDegrees: gimbalAngleDegrees,
                    terrainReferenceLatitude: terrainReferenceLatitude,
                    terrainReferenceLongitude: terrainReferenceLongitude,
                    relativeUpMeters: relativeUpMeters
                )
                result.1.catalogMs += preparedCatalogMs
                return result
            },
            fallback: (timedOutFlat, OperationalClueRayMarchTiming())
        )
        AppleLog.info("Clue", timing.infoLine + " stage=bounded-\(timeoutMilliseconds)ms")
        return projection
    }

    func prefetchTerrainForDeviceLocation(latitude: Double, longitude: Double) {
        let consent = locationConsent
        guard let generation = consent.currentGeneration else { return }
        let terrainService = self.terrainService
        Task(priority: .utility) {
            await terrainService.prefetch(
                latitude: latitude, longitude: longitude,
                radiusMeters: OperationalTerrainPrefetch.operatingRadiusMeters,
                isAllowed: { consent.allows(generation) }
            )
        }
    }

    private func prefetchTerrain(latitude: Double, longitude: Double) {
        let terrainService = self.terrainService
        Task(priority: .utility) {
            await terrainService.prefetch(latitude: latitude, longitude: longitude)
        }
    }

    func centerpointElevationFeet(
        streamID: String, observation: RidObservation,
        headingDegrees: Double?, aglMeters: Double?, gimbalAngleDegrees: Double?
    ) async -> OperationalCenterpointElevation.Sample? {
        func fresh() -> Bool { let age = Date().timeIntervalSince(observation.receivedAt); return age >= 0 && age < 5 }
        guard fresh(), observation.latitude.isFinite, observation.longitude.isFinite,
              abs(observation.latitude)<=90, abs(observation.longitude)<=180 else { return nil }
        let tilt = gimbalAngleDegrees ?? -90.0
        guard tilt.isFinite, tilt < -0.1 else { return nil }
        let latitude: Double, longitude: Double
        if tilt <= -89.9 {
            latitude = observation.latitude; longitude = observation.longitude
        } else {
            guard let headingDegrees, headingDegrees.isFinite, let aglMeters, aglMeters.isFinite, aglMeters>=0,
                  let altitude = observation.altitudeMeters, altitude.isFinite else { return nil }
            // Live crosshair must not run an unbounded S1M ray-march (38b387bb / ClueHardTimeout orphans).
            let projection = await projectClueWithTerrainBounded(
                observation: observation,
                headingDegrees: headingDegrees,
                aglMeters: aglMeters,
                gimbalAngleDegrees: tilt,
                timeoutMilliseconds: 80,
                prepareCatalog: false
            )
            latitude = projection.latitude; longitude = projection.longitude
        }
        guard let terrain = await terrainService.sample(latitude: latitude, longitude: longitude),
              terrain.elevationMeters.isFinite, fresh() else { return nil }
        var pointAol: Int?
        if let coordinator = altitudeCoordinatorByAircraftID[observation.aircraftId], coordinator.hasFreshAOLTelemetry {
            let input = coordinator.aolInput
            if let takeoff = input.takeoff, let height = input.height {
                let value = await AppleSurfaceStore.shared.calculate(position: .init(latitude: latitude, longitude: longitude),
                    takeoff: .init(latitude: takeoff.latitude, longitude: takeoff.longitude), height: height, pointOnly: true)
                if altitudeCoordinatorByAircraftID[observation.aircraftId]?.aolInput.reference == input.reference,
                   value.status == .available, let feet = value.feet, feet.isFinite { pointAol = Int(feet.rounded()) }
            }
        }
        guard fresh() else { return nil }
        return .init(elevationFeet: Int((terrain.elevationMeters * 3.28084).rounded()),
            demResolutionMeters: terrain.horizontalResolutionMeters.flatMap { $0.isFinite && $0>0 ? max(1,Int($0.rounded())) : nil },
            assumedNadir: gimbalAngleDegrees == nil, pointAolFeet: pointAol, latitude: latitude, longitude: longitude)
    }

    func terrainDerivedAglMeters(
        latitude: Double,
        longitude: Double,
        mslAltitudeMeters: Double
    ) async -> Double? {
        guard let ground = await terrainService.sample(
            latitude: latitude,
            longitude: longitude
        )?.elevationMeters else { return nil }
        return OperationalClueGeometry.djiVideoAglMeters(
            mslAltitudeMeters: mslAltitudeMeters,
            groundElevationMeters: ground
        )
    }

    func peerTrafficFlightEpoch(remoteID: String) -> String? {
        tracks.first(where: { $0.aircraftID == remoteID })?.points.first?.id.uuidString
    }

    func lockPeerTrafficAltitudeCalibration(
        remoteID: String,
        flightEpoch: String,
        now: Date = Date()
    ) async -> TrackerTrafficAltitudeCalibration? {
        guard let track = tracks.first(where: { $0.aircraftID == remoteID }),
              now.timeIntervalSince(track.lastObservation.receivedAt) >= 0,
              now.timeIntervalSince(track.lastObservation.receivedAt) <= 10,
              let reference = altitudeCoordinatorByAircraftID[remoteID]?.peerTrafficReference
        else { return nil }

        let terrain = await terrainService.sample(
            latitude: reference.takeoffCoordinate.latitude,
            longitude: reference.takeoffCoordinate.longitude
        )
        guard let terrain, !terrain.stale, terrain.elevationMeters.isFinite else { return nil }
        return TrackerTrafficAltitudeCalibration(
            flightEpoch: flightEpoch,
            state: "locked",
            reportedGroundAltitudeMeters: reference.reportedGroundAltitudeMeters,
            correctionMeters: terrain.elevationMeters - reference.reportedGroundAltitudeMeters,
            lockedAtMilliseconds: Int64(now.timeIntervalSince1970 * 1_000),
            demSource: terrain.source ?? "usgs-epqs-best-available",
            demResolutionMeters: terrain.horizontalResolutionMeters
        )
    }

    private func updateAltitude(for track: RidAircraftTrack) {
        prefetchTerrain(
            latitude: track.lastObservation.latitude,
            longitude: track.lastObservation.longitude
        )
        var coordinator = altitudeCoordinatorByAircraftID[track.aircraftID] ?? OperationalAltitudeCoordinator()
        let previousAOLReference = coordinator.aolTakeoffCoordinate
        coordinator.ingest(track.lastObservation)
        if track.lastObservation.source == .djiVideo,
           coordinator.aolTakeoffCoordinate != previousAOLReference,
           let reference = coordinator.aolTakeoffCoordinate {
            AppleLog.info("AOL", "Initialized from DJI altitude reference aircraft=\(track.aircraftID)")
        }
        if let requestKey = terrainRequestKey(for: coordinator),
           terrainResolvedKeyByAircraftID[track.aircraftID] != requestKey {
            coordinator.markCurrentTerrainPending()
        }
        altitudeCoordinatorByAircraftID[track.aircraftID] = coordinator
        altitudeDisplayByAircraftID[track.aircraftID] = coordinator.display
        scheduleTerrain(remoteID: track.aircraftID, coordinator: coordinator)
        scheduleAOL(remoteID: track.aircraftID, coordinator: coordinator)
    }

    private func logAOLState(_ reason: String, remoteID: String) {
        if aolLoggedReasons[remoteID] != reason {
            aolLoggedReasons[remoteID]=reason
            AppleLog.info("AOL", "State: \(reason)")
        }
    }
    private func scheduleAOL(remoteID: String, coordinator: OperationalAltitudeCoordinator) {
        let input = coordinator.aolInput
        if let requested = aolRequestInputs[remoteID], requested.reference != input.reference {
            aolRequests.removeValue(forKey: remoteID)
            aolRequestInputs.removeValue(forKey: remoteID)
        }
        guard aolRequests[remoteID] == nil else { return }
        guard coordinator.hasFreshAOLTelemetry, let c=coordinator.currentCoordinate else { return }
        guard let t=coordinator.aolTakeoffCoordinate else {
            var latest=altitudeCoordinatorByAircraftID[remoteID] ?? coordinator
            let reason="Takeoff ground reference not observed; receive ground status and near-zero height before flight"
            logAOLState(reason,remoteID:remoteID)
            latest.applyAOL(.init(reason:reason))
            altitudeCoordinatorByAircraftID[remoteID]=latest
            altitudeDisplayByAircraftID[remoteID]=latest.display
            return
        }
        guard aolWorkGate.begin(aircraft: remoteID, enabled: true, now: ProcessInfo.processInfo.systemUptime) else { return }
        let request=UUID(); aolRequests[remoteID]=request
        aolRequestInputs[remoteID]=input
        let height=coordinator.aolHeight
        let startedAt = Date()
        Task { [weak self] in
            let result=await Task.detached(priority:.utility) {
                return await AppleSurfaceStore.shared.calculate(
                    position:.init(latitude:c.latitude,longitude:c.longitude),
                    takeoff:.init(latitude:t.latitude,longitude:t.longitude),height:height)
            }.value
            guard let self else { return }
            self.aolWorkGate.finish()
            guard self.aolRequests[remoteID]==request else { return }
            self.aolRequests.removeValue(forKey: remoteID)
            self.aolRequestInputs.removeValue(forKey: remoteID)
            guard var latest=self.altitudeCoordinatorByAircraftID[remoteID],
                  latest.applyCompletedAOL(result, input: input, startedAt: startedAt, now: Date()) else { return }
            self.logAOLState(result.reason,remoteID:remoteID)
            self.altitudeCoordinatorByAircraftID[remoteID]=latest
            self.altitudeDisplayByAircraftID[remoteID]=latest.display
        }
    }

    private func scheduleTerrain(remoteID: String, coordinator: OperationalAltitudeCoordinator) {
        guard let current = coordinator.currentCoordinate, let takeoff = coordinator.takeoffCoordinate else { return }
        guard let requestKey = terrainRequestKey(for: coordinator) else { return }
        if terrainResolvedKeyByAircraftID[remoteID] == requestKey { return }
        if terrainTasks[remoteID] != nil, terrainRequestKeyByAircraftID[remoteID] == requestKey { return }
        terrainTasks.removeValue(forKey: remoteID)?.cancel()
        terrainRequestKeyByAircraftID[remoteID] = requestKey
        if var pending=altitudeCoordinatorByAircraftID[remoteID] {
            pending.setTerrainPending(true);altitudeCoordinatorByAircraftID[remoteID]=pending;altitudeDisplayByAircraftID[remoteID]=pending.display
        }
        terrainTasks[remoteID] = Task { [weak self, terrainService] in
            async let takeoffSample = terrainService.sample(latitude: takeoff.latitude, longitude: takeoff.longitude)
            async let currentSample = terrainService.sample(latitude: current.latitude, longitude: current.longitude)
            let samples = await (takeoffSample, currentSample)
            guard !Task.isCancelled, let self,
                  var latest = self.altitudeCoordinatorByAircraftID[remoteID]
            else { return }
            latest.setTerrainPending(false)
            latest.applyTakeoffTerrain(samples.0)
            latest.applyCurrentTerrain(samples.1, coordinate: current)
            self.altitudeCoordinatorByAircraftID[remoteID] = latest
            self.altitudeDisplayByAircraftID[remoteID] = latest.display
            if samples.0 != nil, samples.1 != nil {
                self.terrainResolvedKeyByAircraftID[remoteID] = requestKey
            }
            self.terrainTasks.removeValue(forKey: remoteID)
            self.terrainRequestKeyByAircraftID.removeValue(forKey: remoteID)
        }
    }

    private func terrainRequestKey(for coordinator: OperationalAltitudeCoordinator) -> String? {
        guard let current = coordinator.currentCoordinate, let takeoff = coordinator.takeoffCoordinate else { return nil }
        return "\(OperationalAltitudeCoordinator.terrainKey(takeoff))|\(OperationalAltitudeCoordinator.terrainKey(current))"
    }

    private func logAcceptedObservation(_ track: RidAircraftTrack) {
        let observation = track.lastObservation
        let receivedMilliseconds = Int64((observation.receivedAt.timeIntervalSince1970 * 1_000).rounded())
        let altitude = observation.altitudeMeters.map { String(format: "%.1f", $0) } ?? "unknown"
        let rssi = observation.signalStrengthDbm.map(String.init) ?? "unknown"
        guard let ridCount = LogThrottle.summarize(key: "rid.rx", intervalMs: 60_000) else { return }
        AppleLog.info(
            "RemoteID",
            String(
                format: "rid_rx count=%lld remoteId=%@ waypoint=%d wall=%lld altM=%@ transport=%@ rssi=%@ distanceFt=%.1f totalDistanceFt=%.1f",
                ridCount,
                track.aircraftID,
                track.points.count,
                receivedMilliseconds,
                altitude,
                observation.source.rawValue,
                rssi,
                track.points.count > 1 ? Self.distanceFeet(from: track.points[track.points.count - 2], to: track.points[track.points.count - 1]) : 0,
                track.distanceMeters * 3.28084
            )
        )
    }

    private static func distanceFeet(from: RidTrackPoint, to: RidTrackPoint) -> Double {
        (RidGeometry.relativePosition(
            fromLatitude: from.latitude,
            longitude: from.longitude,
            toLatitude: to.latitude,
            longitude: to.longitude
        )?.distanceMeters ?? 0) * 3.28084
    }

    func configureCaltopo(
        _ configuration: AppleCaltopoConfiguration,
        trackFolderName: String = "Drone Tracks"
    ) {
        publicationMapID = configuration.mapID
        publicationTeamID = configuration.publicationScope
        // Never await the publisher on MainActor — finish/archive can take seconds.
        Task { [caltopoPublisher] in
            await self.applyCaltopoConfiguration(
                configuration,
                trackFolderName: trackFolderName,
                publisher: caltopoPublisher
            )
        }
    }

    /// Network-path wake: resume interrupted LiveTrack archive recovery off MainActor.
    func retryInterruptedLiveTrackRecovery() {
        Task { [caltopoPublisher] in
            await caltopoPublisher.retryInterruptedPublications()
        }
    }

    /// Awaitable map configure/disconnect used by quit / scene teardown so owned LiveTracks
    /// finish before the CalTopo client and tracker websocket are torn down. UI Disconnect
    /// must use configureCaltopo so MainActor stays responsive.
    func configureCaltopoAwaiting(
        _ configuration: AppleCaltopoConfiguration,
        trackFolderName: String = "Drone Tracks"
    ) async {
        publicationMapID = configuration.mapID
        publicationTeamID = configuration.publicationScope
        await applyCaltopoConfiguration(
            configuration,
            trackFolderName: trackFolderName,
            publisher: caltopoPublisher
        )
    }

    private func applyCaltopoConfiguration(
        _ configuration: AppleCaltopoConfiguration,
        trackFolderName: String,
        publisher: AppleCaltopoPublisher
    ) async {
        let disconnecting = configuration.liveConfiguration == nil
        if disconnecting {
            await MainActor.run { self.mapDisconnectProgress = "Finishing live track…" }
        }
        defer {
            if disconnecting {
                Task { @MainActor in self.mapDisconnectProgress = nil }
            }
        }
        await awaitingMapJournal.ready()
        await refreshAwaitingMapState()
        do { try await awaitingMapJournal.pruneConfirmedArchives() }
        catch { /* inbox refresh still proceeds; prune retries on the next connect */ }
        await publisher.configure(
            configuration,
            trackFolderName: trackFolderName,
            deviceMarkerID: peerCoordinator?.localZoneID ?? ""
        )
        // Map connect after an empty-map review intent: bind in-progress flights so LiveTrack
        // archive at end is not diverted into the review inbox.
        if !configuration.mapID.isEmpty {
            for remoteID in Array(awaitingOpenFlights.keys) {
                await bindOpenReviewIfNeeded(remoteID: remoteID)
            }
        }
        await queueCompletedDeferredFlights()
        await MainActor.run {
            if let marker = self.localDeviceMarker { self.publishLocalDeviceMarker(marker, force: true) }
        }
    }

    func configureLocationConsent(_ consent: AppleLocationConsent) {
        locationConsent = consent
    }

    func clearLocalDeviceLocation() {
        localDeviceMarker = nil
        Task { [caltopoPublisher] in await caltopoPublisher.removeDeviceMarker() }
    }

    func publishLocalDeviceMarker(_ marker: CaltopoDeviceMarker, force: Bool = false) {
        let consent = locationConsent
        guard let generation = consent.currentGeneration else { return }
        localDeviceMarker = marker
        guard localDeviceMarkerPublishingEnabled else { return }
        Task { [caltopoPublisher] in
            await caltopoPublisher.publishDeviceMarker(marker, force: force, consent: consent, consentGeneration: generation)
        }
    }

    /// Shared lazy folder ensure for tracks and clues. Safe under concurrency.
    func ensureMapArtifacts(reason: CaltopoMapArtifactReason) async throws -> String {
        try await caltopoPublisher.ensureMapArtifacts(reason: reason).active
    }

    func setLocalDeviceMarkerPublishingEnabled(_ enabled: Bool) async {
        localDeviceMarkerPublishingEnabled = enabled
        if enabled {
            if let localDeviceMarker, let generation = locationConsent.currentGeneration {
                await caltopoPublisher.publishDeviceMarker(localDeviceMarker, force: true, consent: locationConsent, consentGeneration: generation)
            }
        } else {
            await caltopoPublisher.removeDeviceMarker()
        }
    }

    /// Launch / foreground journal reconcile even when not yet publishing to a map.
    func reconcileDeviceMarkerJournalOnForeground(using configuration: AppleCaltopoConfiguration) {
        Task { [caltopoPublisher] in
            await caltopoPublisher.reconcileDeviceMarkerJournalOnForeground(
                using: configuration,
                deviceMarkerID: peerCoordinator?.localZoneID ?? ""
            )
        }
    }

    func configureTrackArchive(
        trackerURLPrefix: String,
        trackerAPIKey: String,
        organization: String,
        incident: String,
        operationalPeriod: String,
        mapID: String,
        identities: [RidAircraftIdentity]
    ) {
        let configuration = AppleTrackArchiveConfiguration(
            tracker: TrackerArchiveUploadConfiguration(
                urlPrefix: trackerURLPrefix,
                apiKey: trackerAPIKey,
                organization: organization
            ),
            incident: incident,
            operationalPeriod: operationalPeriod,
            mapID: mapID,
            identities: Dictionary(uniqueKeysWithValues: identities.map { ($0.remoteID, $0) })
        )
        archiveConfiguration = configuration
        trackerArchiveStatus = configuration.tracker.isConfigured
            ? "Checking saved tracks…"
            : "Tracker archive not configured"
        Task { [weak self, archiveStore] in
            await archiveStore.configure(configuration)
            let replay = await archiveStore.replayUnreported()
            guard let self else { return }
            if replay.uploaded > 0 {
                self.trackerArchiveStatus = "Uploaded \(replay.uploaded) saved track\(replay.uploaded == 1 ? "" : "s")"
            } else if replay.pending > 0 {
                self.trackerArchiveStatus = "\(replay.pending) track upload pending"
            } else if configuration.tracker.isConfigured {
                self.trackerArchiveStatus = "Tracker archive ready"
            }
        }
    }

    func configurePeerCoordination(
        _ coordinator: AppleTrackerCoordinator,
        identityProvider: @escaping (String) -> RidAircraftIdentity?,
        peerConfirmationConsumer: @escaping (TrackerCoordinationIdentity) -> Void,
        foreignOwnerConsumer: @escaping (String, String) -> Void = { _, _ in },
        peerConfirmationClearer: @escaping (String) -> Void,
        flightEndConsumer: @escaping (String) -> Void
    ) {
        peerCoordinator = coordinator
        updateCaltopoThumbnailRefreshTargets()
        self.identityProvider = identityProvider
        self.peerConfirmationConsumer = peerConfirmationConsumer
        self.foreignOwnerConsumer = foreignOwnerConsumer
        self.peerConfirmationClearer = peerConfirmationClearer
        self.flightEndConsumer = flightEndConsumer
        coordinator.setManagedVideoThumbnailUpdatedHandler { [weak self] droneDesignator in
            self?.refreshCaltopoThumbnailMetadata(droneDesignator: droneDesignator)
        }
        guard coordinationEventTask == nil else { return }
        coordinationEventTask = Task { [weak self, coordinator] in
            for await event in coordinator.events {
                guard !Task.isCancelled, let self else { return }
                switch event {
                case let .ownershipChanged(remoteID, ownerZoneID, localOwner, alertEligible):
                    self.ownershipActivationTasks.removeValue(forKey: remoteID)?.cancel()
                    let aircraftID = RidTrackStore.canonicalAircraftID(remoteID)
                    if localOwner, alertEligible {
                        await self.store.markOwned(aircraftID: aircraftID, at: Date())
                        if self.shadowedAircraft.contains(aircraftID),
                           self.ownershipGrantedAtByAircraft[aircraftID] == nil {
                            let grantedAt = Date()
                            let before = await self.store.track(aircraftID: aircraftID)
                            self.ownershipGrantedAtByAircraft[aircraftID] = grantedAt
                            self.shadowedAircraft.remove(aircraftID)
                            await self.store.trimShadow(
                                aircraftID: aircraftID, ownershipGrantedAt: grantedAt)
                            if let owned = await self.store.track(aircraftID: aircraftID) {
                                self.rememberOwnedFlight(owned)
                                if let before, before.flightStartedAt < owned.flightStartedAt,
                                   let directory = await self.archiveStore.flightDayDirectory(for: before.flightStartedAt) {
                                    let aircraft = before.aircraftID
                                    let shadow = before.flightStartedAt
                                    let grant = owned.flightStartedAt
                                    await Task.detached(priority: .utility) {
                                        OwnedFlightFileName.adopt(
                                            directory: directory, aircraftID: aircraft,
                                            shadowStart: shadow, grant: grant, timeZone: .current)
                                    }.value
                                }
                            }
                        } else if let owned = await self.store.track(aircraftID: aircraftID) {
                            self.rememberOwnedFlight(owned)
                        }
                    } else if !localOwner {
                        self.foreignOwnerConsumer?(remoteID, ownerZoneID)
                        self.shadowedAircraft.insert(aircraftID)
                        self.ownershipGrantedAtByAircraft.removeValue(forKey: aircraftID)
                        await self.endOwnedFlightAtHandoff(aircraftID: aircraftID)
                        await self.store.clearOwned(aircraftID: aircraftID)
                    }
                    if localOwner, alertEligible,
                       self.publicationSuppressionProvider?(remoteID) != true {
                        // Start as soon as ownership is granted while the map is already up;
                        // keep the short delay only as a second chance after peer settle.
                        if coordinator.publicationAllowed(remoteID: remoteID) {
                            Task { [weak self] in
                                await self?.bindOpenReviewIfNeeded(remoteID: remoteID)
                                self?.flushPendingPublication(remoteID: remoteID)
                            }
                        }
                        self.ownershipActivationTasks[remoteID] = Task { [weak self, coordinator] in
                            try? await Task.sleep(for: .seconds(2))
                            guard !Task.isCancelled, let self,
                                  coordinator.publicationAllowed(remoteID: remoteID)
                            else { return }
                            await self.bindOpenReviewIfNeeded(remoteID: remoteID)
                            self.flushPendingPublication(remoteID: remoteID)
                            self.ownershipActivationTasks.removeValue(forKey: remoteID)
                        }
                    }
                case let .relaySighting(relay):
                    self.publishRelay(relay)
                case let .peerTrafficPosition(traffic):
                    await self.ingestPeerTraffic(traffic)
                case let .droneConfirmed(identity, _, confirmedLocally):
                    if confirmedLocally { self.peerConfirmationClearer?(identity.remoteID) }
                    else { self.peerConfirmationConsumer?(identity) }
                case let .droneClaimConflict(identity):
                    self.peerConfirmationConsumer?(identity)
                    NotificationCenter.default.post(name: Notification.Name("droneClaimConflict"), object: identity.remoteID)
                case let .ownerExpired(remoteID):
                    self.peerConfirmationClearer?(remoteID)
                default:
                    break
                }
            }
        }
    }

    func startSimulatorDemo(
        proximityAlert: Bool = false,
        predictiveAlert: Bool = false,
        altitudeAlert: Bool = false
    ) {
        guard demoTask == nil else { return }
        let routes = predictiveAlert ? [
            DemoAircraft(
                id: "DEMOALPHA01",
                latitude: 39.7392,
                longitude: -104.9903,
                latitudeStep: 0,
                longitudeStep: 0,
                altitude: 1_620,
                heading: 90
            ),
            DemoAircraft(
                id: "DEMOBRAVO02",
                latitude: 39.7392,
                longitude: -104.9900,
                latitudeStep: 0,
                longitudeStep: -0.0001,
                altitude: 1_620,
                heading: 270
            ),
        ] : proximityAlert ? [
            DemoAircraft(
                id: "DEMOALPHA01",
                latitude: 39.7392,
                longitude: -104.9903,
                latitudeStep: 0,
                longitudeStep: 0,
                altitude: 1_620,
                heading: 90
            ),
            DemoAircraft(
                id: "DEMOBRAVO02",
                latitude: 39.7392,
                longitude: -104.9900,
                latitudeStep: 0,
                longitudeStep: -0.00005,
                altitude: 1_620,
                heading: 270
            ),
        ] : [
            DemoAircraft(
                id: "DEMOALPHA01",
                latitude: 39.7392,
                longitude: -104.9903,
                latitudeStep: 0.00006,
                longitudeStep: 0.00009,
                altitude: 1_620,
                heading: 48
            ),
            DemoAircraft(
                id: "DEMOBRAVO02",
                latitude: 39.7368,
                longitude: -104.9868,
                latitudeStep: 0.00008,
                longitudeStep: -0.00004,
                altitude: 1_680,
                heading: 338
            ),
        ]
        demoTask = Task { [weak self] in
            var step = 0
            while !Task.isCancelled, let self {
                let routeStep = predictiveAlert ? min(step, 1) : proximityAlert ? min(step, 4) : step
                for route in routes {
                    let altitude = altitudeAlert && route.id == "DEMOALPHA01" ? 1_665.0 : route.altitude
                    let observation = RidObservation(
                        source: .bluetoothLegacy,
                        aircraftId: route.id,
                        receivedAt: Date(),
                        latitude: route.latitude + Double(routeStep) * route.latitudeStep,
                        longitude: route.longitude + Double(routeStep) * route.longitudeStep,
                        altitudeMeters: altitude,
                        heightMeters: max(0, altitude - 1_600),
                        heightReference: .takeoff,
                        headingDegrees: route.heading,
                        speedMetersPerSecond: 11,
                        signalStrengthDbm: -48 - step % 8
                    )
                    await self.ingest(observation)
                }
                step += 1
                try? await Task.sleep(for: .seconds(1))
            }
        }
    }

    func archiveActiveTracks() {
        Task { [weak self] in
            guard let self else { return }
            for track in await store.snapshot() {
                await archive(track)
            }
        }
    }

    func shutdown() async {
        shortFlightDecisions.setActive(false)
        demoTask?.cancel()
        demoTask = nil
        agingTask?.cancel()
        agingTask = nil
        observationTasks.values.forEach { $0.cancel() }
        observationTasks.removeAll()
        aircraftMessageTasks.values.forEach { $0.cancel() }
        aircraftMessageTasks.removeAll()
        ridMessageTimeTasks.values.forEach { $0.cancel() }
        ridMessageTimeTasks.removeAll()
        caltopoEventTask?.cancel()
        caltopoEventTask = nil
        coordinationEventTask?.cancel()
        coordinationEventTask = nil
        terrainTasks.values.forEach { $0.cancel() }
        terrainTasks.removeAll()
        ownershipActivationTasks.values.forEach { $0.cancel() }
        ownershipActivationTasks.removeAll()
        thumbnailMetadataRefreshTasks.values.forEach { $0.cancel() }
        thumbnailMetadataRefreshTasks.removeAll()
        peerCoordinator?.setManagedVideoThumbnailUpdatedHandler(nil)

        // Flush awaiting-map / waypoint journals before tearing down CalTopo so a
        // quit mid-write cannot lose the durable checkpoint recovery needs.
        let journalFlushes = Array(awaitingFlightWrites.values)
        awaitingFlightWrites.removeAll()
        for task in journalFlushes { await task.value }

        // Drop the CalTopo map first (finish owned LiveTracks, then close the client).
        await configureCaltopoAwaiting(
            AppleCaltopoConfiguration(
                enabled: false,
                domainAndPort: "",
                mapID: "",
                mapTitle: "",
                credentialID: "",
                credentialSecret: "",
                teamID: "",
                connectKey: ""
            ),
            trackFolderName: "Drone Tracks"
        )

        for track in await store.snapshot() {
            let recording = CaltopoRecordingAssociation(
                track: track, identity: identityProvider?(track.aircraftID))
            let publicationDecision = publicationDecision(for: track.aircraftID)
            let ownedDuringFlight = flightWasOwned(track)
            await archive(track, ownedDuringFlight: ownedDuringFlight)
            await finishPublication(
                track: track,
                recording: recording,
                publicationDecision: publicationDecision,
                ownedDuringFlight: ownedDuringFlight
            )
        }
    }

    /// A verified Mine is remembered for this flight start. A later takeover still publishes it.
    private func rememberOwnedFlight(_ track: RidAircraftTrack) {
        let flightID = RidFlightID.make(aircraftID: track.aircraftID, startedAt: track.flightStartedAt)
        ownedFlightIDs.insert(flightID)
        let suppressed = publicationSuppressionProvider?(track.aircraftID) == true
        let recordingAllowed = flightRecordingAllowed?(track.aircraftID) != false
        let ownership = ownershipContextProvider?(track.aircraftID)
        let claimPending = ownership?.requiresHold
            ?? (peerCoordinator?.claimPending(remoteID: track.aircraftID) == true)
        if !suppressed && recordingAllowed && !claimPending {
            ownedFlightMayUpload.insert(flightID)
        }
    }

    private func flightWasOwned(_ track: RidAircraftTrack) -> Bool {
        let flightID = RidFlightID.make(aircraftID: track.aircraftID, startedAt: track.flightStartedAt)
        return ownedFlightMayUpload.contains(flightID)
    }

    /// Ends the flight this tablet owned at the handoff, before the idle timeout.
    /// The next ingest starts a new flight and does not keep these points.
    private func endOwnedFlightAtHandoff(aircraftID: String) async {
        guard let current = await store.track(aircraftID: aircraftID) else { return }
        let flightID = RidFlightID.make(aircraftID: current.aircraftID, startedAt: current.flightStartedAt)
        guard ownedFlightMayUpload.contains(flightID) else { return }
        guard let track = await store.take(aircraftID: aircraftID) else { return }
        let takenID = RidFlightID.make(aircraftID: track.aircraftID, startedAt: track.flightStartedAt)
        guard takenID == flightID else {
            await store.restoreIfAbsent(track)
            return
        }
        let recording = CaltopoRecordingAssociation(
            track: track, identity: identityProvider?(track.aircraftID))
        let publicationDecision = publicationDecision(for: track.aircraftID)
        await archive(track, publishFlightEnd: true, ownedDuringFlight: true)
        pendingPublication.removeValue(forKey: track.aircraftID)
        lastSEIPublicationAtByAircraftID.removeValue(forKey: track.aircraftID)
        await finishPublication(
            track: track,
            recording: recording,
            publicationDecision: publicationDecision,
            ownedDuringFlight: true
        )
    }

    /// Captured before flight-end observers clear confirmation / Don't Publish state.
    private struct FlightPublicationDecision: Sendable {
        let allowsPublication: Bool
        let localOwner: Bool
        let claimPending: Bool
        let coordinatorAllowsPublication: Bool
    }

    private func publicationDecision(for remoteID: String) -> FlightPublicationDecision {
        let suppressed = publicationSuppressionProvider?(remoteID) == true
        let recordingAllowed = flightRecordingAllowed?(remoteID) != false
        let localOwner = peerCoordinator?.isLocalOwner(remoteID: remoteID) ?? true
        return FlightPublicationDecision(
            allowsPublication: !suppressed && recordingAllowed,
            localOwner: localOwner,
            claimPending: peerCoordinator?.claimPending(remoteID: remoteID) == true,
            coordinatorAllowsPublication: peerCoordinator?.publicationAllowed(remoteID: remoteID) != false
        )
    }

    func resubmitRecentTracks(days: Int) async -> String {
        trackerArchiveStatus = "Resubmitting recent tracks…"
        let summary = await archiveStore.resubmitRecent(days: days)
        trackerArchiveStatus = summary.description
        return summary.description
    }

    func localArchiveDirectories() async -> [AppleArchiveDirectoryOption] {
        await archiveStore.archiveDirectories()
    }

    func deleteLocalArchiveDirectories(_ names: Set<String>) async -> String {
        let failed = await archiveStore.deleteArchiveDirectories(names)
        let deleted = max(0, names.count - failed.count)
        let message = failed.isEmpty
            ? "Deleted \(deleted) archive folder\(deleted == 1 ? "" : "s")."
            : "Deleted \(deleted); failed: \(failed.joined(separator: ", "))."
        archiveStatus = message
        return message
    }

    private func archive(
        _ track: RidAircraftTrack,
        publishFlightEnd: Bool = false,
        ownedDuringFlight: Bool = false,
        retainingUnconfirmedShadow: Bool = false
    ) async {
        let original = track
        let flightKeyForOwnership = RidFlightID.make(aircraftID: original.aircraftID, startedAt: original.flightStartedAt)
        let wasOwned = ownedDuringFlight || ownedFlightMayUpload.contains(flightKeyForOwnership)
        guard let track = await store.recordForArchive(original, ownedDuringFlight: wasOwned && !retainingUnconfirmedShadow) else {
            let shadowID = RidFlightID.make(aircraftID: original.aircraftID, startedAt: original.flightStartedAt)
            try? await waypointAppendJournal.markFinishedAndRemove(flightID: shadowID)
            return
        }
        let flightID = liveFlightID(aircraftID: track.aircraftID)
            ?? RidFlightID.make(aircraftID: track.aircraftID, startedAt: track.flightStartedAt)
        let snapshotID = RidFlightID.make(aircraftID: track.aircraftID, startedAt: track.flightStartedAt)
        let pending = pendingConfirmedIdentities[track.aircraftID]
        let pendingForFlight = pending.flatMap {
            FlightConfirmationWindow.matches(confirmedAt: $0.confirmedAt, endedAt: $0.endedAt,
                flightStartedAt: track.flightStartedAt, lastMessageAt: track.lastAircraftMessageAt)
                ? $0.identity : nil
        }
        let flightIdentity = confirmedFlightIdentities[snapshotID] ?? pendingForFlight ?? identityProvider?(track.aircraftID)
        if pendingForFlight != nil { pendingConfirmedIdentities.removeValue(forKey: track.aircraftID) }
        if publishFlightEnd { confirmedFlightIdentities.removeValue(forKey: snapshotID) }
        // Snapshot publish gate before flight-end observers clear DCP state.
        let recordingAllowed = flightRecordingAllowed?(track.aircraftID) != false
        let publicationSuppressed = publicationSuppressionProvider?(track.aircraftID) == true
        let archiveDecision = publicationDecision(for: track.aircraftID)
        let alreadyDeclined =
            (try? await publicationLedger.isDeclinedOrSuppressed(flightID: flightID)) == true
        let ownership = ownershipContextProvider?(track.aircraftID)
        let claimPending = ownership?.requiresHold ?? (peerCoordinator?.claimPending(remoteID: track.aircraftID) == true)
        let flightKey = RidFlightID.make(aircraftID: track.aircraftID, startedAt: track.flightStartedAt)
        let ownedWhileFlying = !retainingUnconfirmedShadow
            && (ownedDuringFlight || ownedFlightMayUpload.contains(flightKey))
        if ownedWhileFlying { ownedFlightMayUpload.remove(flightKey) }
        if !retainingUnconfirmedShadow { ownedFlightIDs.remove(flightKey) }
        // A takeover must not downgrade a segment this tablet already owned into a peer file.
        let ownedForUpload = ownedWhileFlying || archiveDecision.localOwner
        let handedOff = ownedWhileFlying && !archiveDecision.localOwner
        let localOnly = retainingUnconfirmedShadow || (!ownedWhileFlying && (!recordingAllowed || publicationSuppressed || alreadyDeclined))
        let currentOwnerUpload = ownership.map {
            $0.mayAutoPublish && ownedForUpload && archiveDecision.allowsPublication && !alreadyDeclined
        } ?? (!claimPending && ownedForUpload && archiveDecision.allowsPublication && !alreadyDeclined)
        let trackerUploadAuthorized = !retainingUnconfirmedShadow
            && ((ownedWhileFlying && !alreadyDeclined) || currentOwnerUpload)
        if let ownership, !retainingUnconfirmedShadow {
            let flightID = RidFlightID.make(aircraftID: track.aircraftID, startedAt: track.flightStartedAt)
            try? await waypointAppendJournal.noteContext(ownership, flightID: flightID)
        }

        if track.points.isEmpty {
            let disposition: FlightPublicationLedger.Disposition =
                alreadyDeclined ? .declined : .suppressed
            try? await publicationLedger.remember(flightID: flightID, disposition: disposition)
            try? await waypointAppendJournal.markFinishedAndRemove(flightID: flightID)
            if publishFlightEnd {
                if !handedOff { peerCoordinator?.droneLost(remoteID: track.aircraftID) }
                flightEndConsumer?(track.aircraftID)
                tracks.removeAll { $0.aircraftID == track.aircraftID }
            }
            return
        }

        if localOnly {
            // Don't Publish / unanswered: durable local archive; never awaiting-map / CalTopo / tracker.
            let disposition: FlightPublicationLedger.Disposition =
                alreadyDeclined ? .declined : .suppressed
            try? await publicationLedger.remember(flightID: flightID, disposition: disposition)
            try? await waypointAppendJournal.markFinishedAndRemove(flightID: flightID)
            _ = try? await awaitingMapJournal.discard(id: flightID)
            let identity = flightIdentity
            let recording = CaltopoRecordingAssociation(track: track, identity: identity)
            let videoURL = peerCoordinator?.capturedVideoURL(
                matching: recording.designators,
                trackStartedAt: recording.startedAt,
                trackEndedAt: recording.endedAt
            )
            let archiveConfiguration = archiveConfiguration
            let metadata = RidTrackArchiveMetadata(
                mappedID: identity?.mappedID ?? track.aircraftID,
                owner: identity?.pilotCallsign ?? "",
                model: identity?.droneDescription ?? "",
                organization: identity?.organization ?? "",
                incident: archiveConfiguration?.incident ?? "",
                operationalPeriod: archiveConfiguration?.operationalPeriod ?? "",
                mapID: archiveConfiguration?.mapID ?? "",
                deviceName: AppleDeviceIdentity.displayName,
                buildVersion: AppleBuildMetadata.version,
                buildTime: AppleBuildMetadata.buildTime,
                localArchiveOnly: true,
                flightReadiness: identity?.flightReadiness,
                flightID: flightID,
                capturedVideoDescription: CaltopoArchiveDescription.build(capturedVideoURL: videoURL)
            )
            let start = track.points.first?.receivedAt ?? track.lastAircraftMessageAt
            let otherFlights = await archiveStore.archivedFlights(aircraftID: track.aircraftID, around: start)
                .map { OperationalFlightKMZ.candidate(id: $0.key, contents: $0.value) }
            let flightCandidate = AwaitingMapClueMatch.Candidate(
                id: flightID, remoteID: track.aircraftID, times: track.points.map(\.bindingTime))
            let clues = await clueStore?.archiveClues(flight: flightCandidate, otherFlights: otherFlights) ?? []
            if publishFlightEnd {
                if !handedOff { peerCoordinator?.droneLost(remoteID: track.aircraftID) }
                flightEndConsumer?(track.aircraftID)
                tracks.removeAll { $0.aircraftID == track.aircraftID }
            }
            await archiveRecorded(track, metadata: metadata, clues: clues)
            try? await publicationLedger.remember(flightID: flightID, disposition: .localArchived)
            AppleLog.info(
                "DroneConfirmation",
                "archive(): \(alreadyDeclined ? "declined" : "unanswered") flight retained locally only remoteId=\(track.aircraftID)"
            )
            return
        }

        await recordAwaitingFlight(track, finished: true, labelOverride: flightIdentity?.displayLabel)?.value
        try? await waypointAppendJournal.markFinishedAndRemove(flightID: flightID)
        await queueCompletedDeferredFlights()
        let identity = flightIdentity
        let recording = CaltopoRecordingAssociation(track: track, identity: identity)
        let videoURL = peerCoordinator?.capturedVideoURL(
            matching: recording.designators,
            trackStartedAt: recording.startedAt,
            trackEndedAt: recording.endedAt
        )
        let archiveConfiguration = archiveConfiguration
        let metadata = RidTrackArchiveMetadata(
            mappedID: identity?.mappedID ?? track.aircraftID,
            owner: identity?.pilotCallsign ?? "",
            model: identity?.droneDescription ?? "",
            organization: identity?.organization ?? "",
            incident: archiveConfiguration?.incident ?? "",
            operationalPeriod: archiveConfiguration?.operationalPeriod ?? "",
            mapID: archiveConfiguration?.mapID ?? "",
            deviceName: AppleDeviceIdentity.displayName,
            buildVersion: AppleBuildMetadata.version,
            buildTime: AppleBuildMetadata.buildTime,
            flightReadiness: identity?.flightReadiness,
            flightID: flightID,
            capturedVideoDescription: CaltopoArchiveDescription.build(capturedVideoURL: videoURL),
            trackerUploadAuthorized: trackerUploadAuthorized,
            trackerClaimPending: claimPending
        )
        let start = track.points.first?.receivedAt ?? track.lastAircraftMessageAt
        let otherFlights = await archiveStore.archivedFlights(aircraftID: track.aircraftID, around: start)
            .map { OperationalFlightKMZ.candidate(id: $0.key, contents: $0.value) }
        let flightCandidate = AwaitingMapClueMatch.Candidate(
            id: flightID, remoteID: track.aircraftID, times: track.points.map(\.bindingTime))
        let clues = await clueStore?.archiveClues(flight: flightCandidate, otherFlights: otherFlights) ?? []
        if publishFlightEnd {
            // Capture the completed flight's identity/readiness above before observers
            // clear its confirmation. Network archive retries must not delay that reset.
            // A handoff must not send drone_lost: the other tablet now holds the lease.
            if !handedOff { peerCoordinator?.droneLost(remoteID: track.aircraftID) }
            flightEndConsumer?(track.aircraftID)
            tracks.removeAll { $0.aircraftID == track.aircraftID }
            AppleLog.info("DroneConfirmation", "Published flight end before archive upload remoteId=\(track.aircraftID)")
        }
        let save: () -> Void = { [self] in
            Task { @MainActor in await self.archiveRecorded(track, metadata: metadata, clues: clues) }
        }
        if shortFlightDecisions.request(aircraft: metadata.mappedID,
            seconds: track.lastAircraftMessageAt.timeIntervalSince(start), meters: track.distanceMeters, keep: save, discard: { [weak self] in
                guard let self else { return }
                Task {
                do {
                    try await self.awaitingMapJournal.discard(remoteID: track.aircraftID, startedAt: start)
                    await self.refreshAwaitingMapState()
                } catch { self.archiveStatus = "Could not discard publication offer: \(error.localizedDescription)" }
                }
            }) { return }
        await archiveRecorded(track, metadata: metadata, clues: clues)
    }

    private func archiveRecorded(_ track: RidAircraftTrack, metadata: RidTrackArchiveMetadata, clues: [AppleTrackArchiveClue]) async {
        do {
            let outcome = try await archiveStore.archive(
                track: track,
                metadata: metadata,
                clues: clues
            )
            archivedTrackCount += 1
            latestArchiveURL = outcome.url
            // Clues saved while this flight was being archived now have a KMZ to rebuild.
            scheduleArchiveRewrites()
            switch outcome.trackerResult {
            case .alreadyReported:
                archiveStatus = "Saved locally • tracker upload already processed"
            case .notConfigured:
                archiveStatus = "Saved locally • tracker not configured"
                trackerArchiveStatus = "Tracker archive not configured"
            case let .uploaded(code):
                archiveStatus = "Saved locally • uploaded to tracker"
                trackerArchiveStatus = "Last upload succeeded (\(code))"
            case let .rejected(code):
                archiveStatus = "Saved locally • tracker rejected upload (\(code))"
                trackerArchiveStatus = "Tracker rejected last upload (\(code))"
            case let .pending(code):
                archiveStatus = "Saved locally • tracker upload pending"
                trackerArchiveStatus = "Retry pending (\(code))"
            case let .skipped(reason):
                archiveStatus = "Saved locally • tracker skipped"
                trackerArchiveStatus = "Last track not eligible: \(Self.archiveEligibilityText(reason))"
            }
        } catch {
            archiveStatus = "Archive failed: \(error.localizedDescription)"
        }
    }

    private static func archiveEligibilityText(_ reason: TrackerArchiveEligibility) -> String {
        switch reason {
        case .eligible: "eligible"
        case .malformedArchive: "invalid archive"
        case .localArchiveOnly: "local only"
        case .notUploadAuthorized: "not flight owner"
        case .claimPending: "ownership review pending"
        case .missingOrganization: "organization missing"
        case .organizationMismatch: "organization mismatch"
        case .unknownTeamAircraft: "aircraft not in team config"
        }
    }

    private var lastAcceptedStreamAt: [String: Date] = [:]
    private var lastStreamObservationAt: [String: Date] = [:]

    private func ingestFreshStreamPositions() async {
        guard let provider = validatedSEIPositionProvider else { return }
        for (aircraftID, sample) in provider(tracks, Date()) {
            guard sample.receivedAt > (lastStreamObservationAt[aircraftID] ?? .distantPast),
                  let lat = sample.latitudeDegrees, let lng = sample.longitudeDegrees,
                  let height = sample.relativeUpMeters
            else { continue }
            // Preserve an established altitude frame when RID preceded the stream.
            let reference = altitudeCoordinatorByAircraftID[aircraftID]?.peerTrafficReference?.reportedGroundAltitudeMeters
                ?? sample.referenceAltitudeMeters
            guard let reference, reference.isFinite else { continue }
            lastStreamObservationAt[aircraftID] = sample.receivedAt
            await ingest(RidObservation(source: .djiVideo, aircraftId: aircraftID,
                receivedAt: sample.receivedAt, latitude: lat, longitude: lng,
                altitudeMeters: reference + height, heightMeters: height, heightReference: .takeoff,
                headingDegrees: sample.courseDegrees,
                videoReferenceLatitude: sample.referenceLatitudeDegrees,
                videoReferenceLongitude: sample.referenceLongitudeDegrees,
                droneTimestamp: sample.droneTime))
        }
    }

    private func publish(_ track: RidAircraftTrack) {
        let label = identityProvider?(track.aircraftID)?.displayLabel ?? track.aircraftID
        if let telemetry = validatedSEIPositionProvider?([track], Date())[track.aircraftID] {
            _ = enqueueSEIPublication(track: track, label: label, telemetry: telemetry)
            return
        }
        enqueuePublication(
            remoteID: track.aircraftID,
            label: label,
            observation: track.lastObservation
        )
    }

    private func publishFreshSEIPositions(
        from tracks: [RidAircraftTrack],
        now: Date = Date()
    ) {
        guard let validatedSEIPositionProvider else { return }
        let telemetryByAircraftID = validatedSEIPositionProvider(tracks, now)
        for track in tracks {
            guard publicationSuppressionProvider?(track.aircraftID) != true,
                  peerCoordinator?.publicationAllowed(remoteID: track.aircraftID) != false,
                  let telemetry = telemetryByAircraftID[track.aircraftID]
            else { continue }
            let label = identityProvider?(track.aircraftID)?.displayLabel ?? track.aircraftID
            _ = enqueueSEIPublication(track: track, label: label, telemetry: telemetry)
        }
    }

    @discardableResult
    private func enqueueSEIPublication(
        track: RidAircraftTrack,
        label: String,
        telemetry: AppleDJICameraTelemetry
    ) -> Bool {
        guard let latitude = telemetry.latitudeDegrees,
              let longitude = telemetry.longitudeDegrees,
              latitude.isFinite, longitude.isFinite,
              (-90 ... 90).contains(latitude), (-180 ... 180).contains(longitude),
              !(latitude == 0 && longitude == 0)
        else { return false }
        if let lastPublished = lastSEIPublicationAtByAircraftID[track.aircraftID],
           telemetry.receivedAt <= lastPublished {
            return false
        }
        lastSEIPublicationAtByAircraftID[track.aircraftID] = telemetry.receivedAt
        let rid = track.lastObservation
        let takeoffAltitude = altitudeCoordinatorByAircraftID[track.aircraftID]?.peerTrafficReference?.reportedGroundAltitudeMeters
        let altitude = if let takeoffAltitude,
                          let relativeUp = telemetry.relativeUpMeters,
                          takeoffAltitude.isFinite,
                          relativeUp.isFinite {
            takeoffAltitude + relativeUp
        } else {
            rid.altitudeMeters
        }
        enqueuePublication(
            remoteID: track.aircraftID,
            label: label,
            observation: RidObservation(
                source: rid.source,
                aircraftId: track.aircraftID,
                receivedAt: telemetry.receivedAt,
                latitude: latitude,
                longitude: longitude,
                altitudeMeters: altitude,
                heightMeters: telemetry.relativeUpMeters ?? rid.heightMeters,
                heightReference: rid.heightReference,
                horizontalAccuracyCode: rid.horizontalAccuracyCode,
                headingDegrees: telemetry.courseDegrees ?? rid.headingDegrees,
                speedMetersPerSecond: nil,
                operatorLatitude: rid.operatorLatitude,
                operatorLongitude: rid.operatorLongitude,
                signalStrengthDbm: nil,
                droneScoutRelay: nil
            )
        )
        return true
    }

    private func updateCaltopoThumbnailRefreshTargets() {
        var designators = activeCaltopoRemoteIDs
        for remoteID in activeCaltopoRemoteIDs {
            if let mappedID = identityProvider?(remoteID)?.mappedID
                .trimmingCharacters(in: .whitespacesAndNewlines),
               !mappedID.isEmpty {
                designators.insert(mappedID)
            }
        }
        peerCoordinator?.setCaltopoLiveTrackDesignators(designators)
    }

    private func refreshCaltopoThumbnailMetadata(droneDesignator: String) {
        let normalizedDesignator = droneDesignator
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
        guard !normalizedDesignator.isEmpty,
              thumbnailMetadataRefreshTasks[normalizedDesignator] == nil
        else { return }

        thumbnailMetadataRefreshTasks[normalizedDesignator] = Task { @MainActor [weak self] in
            // Give the tracker presence message a short head start so CalTopo
            // does not request the new revision before the image is available.
            try? await Task.sleep(for: .milliseconds(150))
            guard !Task.isCancelled, let self else { return }
            let tracks = await self.store.snapshot()
            var publications: [Task<Void, Never>] = []
            for track in tracks where self.activeCaltopoRemoteIDs.contains(track.aircraftID) {
                guard self.publicationSuppressionProvider?(track.aircraftID) != true,
                      self.peerCoordinator?.publicationAllowed(remoteID: track.aircraftID) != false
                else { continue }
                let identity = self.identityProvider?(track.aircraftID)
                let routingDesignator = identity?.mappedID ?? track.aircraftID
                guard routingDesignator.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                    == normalizedDesignator
                else { continue }
                let label = identity?.displayLabel ?? track.aircraftID
                publications.append(self.enqueuePublication(
                    remoteID: track.aircraftID,
                    label: label,
                    observation: track.lastObservation
                ))
            }
            for publication in publications {
                await publication.value
            }
            self.thumbnailMetadataRefreshTasks.removeValue(forKey: normalizedDesignator)
        }
    }

    /// Empty-map review intents captured before connect must bind once owner+map are ready.
    private func bindOpenReviewIfNeeded(remoteID: String) async {
        guard !publicationMapID.isEmpty else { return }
        let deferred = awaitingOpenFlights[remoteID]
        guard let deferred, deferred.decision == "review", deferred.mapID.isEmpty else { return }
        do {
            _ = try await awaitingMapJournal.bindOpenReviewToConnectedMap(
                remoteID: remoteID, mapID: publicationMapID, teamID: publicationTeamID)
            await refreshAwaitingMapState()
        } catch {
            archiveStatus = "Publication intent could not bind to the connected map"
        }
    }

    @discardableResult
    private func enqueuePublication(
        remoteID: String,
        label: String,
        observation: RidObservation
    ) -> Task<Void, Never> {
        // LiveTrack must publish even when awaiting-map history is corrupt/unloadable.
        // Review UI stays degraded via awaitingMapHistoryError; clues already upload without it.
        let deferred = (awaitingMapHistoryReady && awaitingMapHistoryError == nil)
            ? awaitingOpenFlights[remoteID]
            : nil
        if let deferred, deferred.decision == "review", deferred.mapID.isEmpty, !publicationMapID.isEmpty {
            return Task { [weak self] in
                await self?.bindOpenReviewIfNeeded(remoteID: remoteID)
                guard let self else { return }
                _ = self.enqueuePublication(remoteID: remoteID, label: label, observation: observation)
            }
        }
        if let deferred, !["publish", "bound"].contains(deferred.decision) || deferred.mapID != publicationMapID || deferred.teamID != publicationTeamID {
            return Task { }
        }
        // Defense in depth: never POST LiveTrack create/update without publicationAllowed.
        // Callers also gate, but ownership can flip while a chain is queued.
        if peerCoordinator?.publicationAllowed(remoteID: remoteID) == false {
            return Task { }
        }
        let previous = publicationChains[remoteID]
        let publicationObservation = RidObservation(
            source: observation.source,
            aircraftId: observation.aircraftId,
            receivedAt: observation.receivedAt,
            // The selected sample is either fresh validated SEI or the RID fallback.
            latitude: observation.latitude,
            longitude: observation.longitude,
            altitudeMeters: observation.altitudeMeters,
            heightMeters: observation.heightMeters,
            heightReference: observation.heightReference,
            horizontalAccuracyCode: observation.horizontalAccuracyCode,
            headingDegrees: observation.headingDegrees,
            speedMetersPerSecond: observation.speedMetersPerSecond,
            operatorLatitude: observation.operatorLatitude,
            operatorLongitude: observation.operatorLongitude,
            signalStrengthDbm: observation.signalStrengthDbm,
            droneScoutRelay: observation.droneScoutRelay
        )
        let routingDesignator = identityProvider?(remoteID)?.mappedID ?? remoteID
        let cameraMetadata = peerCoordinator?.caltopoCameraMetadata(droneDesignator: routingDesignator)
        let task = Task { [weak self, caltopoPublisher] in
            _ = await previous?.value
            guard !Task.isCancelled, let self else { return }
            // Re-check after prior chain work: peer may have taken ownership mid-queue.
            guard self.peerCoordinator?.publicationAllowed(remoteID: remoteID) != false else { return }
            // Seed RidFlightID for bound as well as publish so finish never mints a random UUID.
            if let deferred, deferred.decision == "publish" || deferred.decision == "bound" {
                let prepared = await Task.detached(priority: .utility) { deferred.publication }.value
                guard !Task.isCancelled else { return }
                await caltopoPublisher.seedDeferredFlight(prepared)
            }
            await caltopoPublisher.publish(
                remoteID: remoteID,
                label: label,
                observation: publicationObservation,
                cameraMetadata: cameraMetadata
            )
            if await caltopoPublisher.hasBufferedPublication(remoteID: remoteID, mapID: self.publicationMapID) {
                do {
                    try await self.awaitingMapJournal.notePublication(
                        remoteID: remoteID, mapID: self.publicationMapID, label: label)
                } catch { self.archiveStatus = "Publication handoff could not be saved" }
            }
        }
        publicationChains[remoteID] = task
        return task
    }

    private func flushPendingPublication(remoteID: String) {
        guard publicationSuppressionProvider?(remoteID) != true else {
            pendingPublication.removeValue(forKey: remoteID)
            return
        }
        let queued = pendingPublication.removeValue(forKey: remoteID) ?? []
        for track in queued { publish(track) }
    }

    private func publishRelay(_ relay: TrackerRelaySighting) {
        guard publicationSuppressionProvider?(relay.remoteID) != true else { return }
        guard peerCoordinator?.publicationAllowed(remoteID: relay.remoteID) == true else { return }
        let observation = RidObservation(
            source: .trackerRelay,
            aircraftId: relay.remoteID,
            receivedAt: relay.droneTimestampMilliseconds > 0
                ? Date(timeIntervalSince1970: Double(relay.droneTimestampMilliseconds) / 1_000)
                : Date(),
            latitude: relay.latitude,
            longitude: relay.longitude,
            altitudeMeters: relay.altitudeMeters,
            headingDegrees: relay.headingDegrees,
            speedMetersPerSecond: relay.groundSpeedKnots.map { $0 / 1.943_844 }
        )
        let label = identityProvider?(relay.remoteID)?.displayLabel ?? relay.remoteID
        enqueuePublication(remoteID: relay.remoteID, label: label, observation: observation)
    }

    private func ingestPeerTraffic(_ traffic: TrackerPeerTrafficPosition) async {
        let receivedAt = Date(
            timeIntervalSince1970: Double(traffic.sampleTimestampMilliseconds) / 1_000
        )
        guard abs(receivedAt.timeIntervalSinceNow) <= 30 else { return }
        let aircraftID = RidTrackStore.canonicalAircraftID(traffic.remoteID)
        guard !aircraftID.isEmpty,
              peerTrafficLatestSampleAtByAircraftID[aircraftID].map({ receivedAt >= $0 }) ?? true
        else { return }
        let observation = RidObservation(
            source: .trackerRelay,
            aircraftId: traffic.remoteID,
            receivedAt: receivedAt,
            latitude: traffic.latitude,
            longitude: traffic.longitude,
            altitudeMeters: traffic.mslAltitudeMeters ?? traffic.altitudeMeters,
            headingDegrees: traffic.headingDegrees,
            speedMetersPerSecond: traffic.groundSpeedKnots.map { $0 / 1.943_844 }
        )
        _ = await peerTrafficStore.ingest(observation)
        peerTrafficLatestSampleAtByAircraftID[aircraftID] = receivedAt
        peerTrafficMappedIDByAircraftID[aircraftID] = traffic.mappedID
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .isEmpty ? traffic.remoteID : traffic.mappedID
        peerTrafficTracks = await peerTrafficStore.snapshot()
    }

    private func finishPublication(
        track: RidAircraftTrack,
        recording: CaltopoRecordingAssociation,
        publicationDecision: FlightPublicationDecision,
        ownedDuringFlight: Bool = false
    ) async {
        let remoteID = track.aircraftID
        ownershipActivationTasks.removeValue(forKey: remoteID)?.cancel()
        let publication = publicationChains.removeValue(forKey: remoteID)
        _ = await publication?.value
        let flightID = liveFlightID(aircraftID: remoteID)
            ?? RidFlightID.make(aircraftID: track.aircraftID, startedAt: track.flightStartedAt)
        // Use the pre-flightEnd snapshot. Re-reading live confirmation after endFlight
        // would discard a confirmed flight as gated_unconfirmed.
        let blockedByLedger =
            (try? await publicationLedger.isDeclinedOrSuppressed(flightID: flightID)) == true
        if FlightEndPublication.decide(
            allowsPublication: publicationDecision.allowsPublication || ownedDuringFlight,
            coordinatorAllowsPublication: publicationDecision.coordinatorAllowsPublication,
            claimPending: publicationDecision.claimPending && !ownedDuringFlight,
            blockedByLedger: blockedByLedger,
            ownedDuringFlight: ownedDuringFlight
        ).discardsLiveTrack {
            await caltopoPublisher.discard(remoteID: remoteID)
            return
        }
        let fallbackObservations = track.points.map {
            RidObservation(
                source: $0.source ?? track.lastObservation.source,
                aircraftId: remoteID,
                receivedAt: $0.receivedAt,
                latitude: $0.latitude,
                longitude: $0.longitude,
                altitudeMeters: $0.altitudeMeters,
                droneTimestamp: $0.droneTime
            )
        }
        let videoURL = peerCoordinator?.capturedVideoURL(
            matching: recording.designators,
            trackStartedAt: recording.startedAt,
            trackEndedAt: recording.endedAt
        ) ?? peerCoordinator?.peerCapturedVideoURL(
            matching: recording.designators,
            trackStartedAt: recording.startedAt,
            trackEndedAt: recording.endedAt
        )
        let description = CaltopoArchiveDescription.build(capturedVideoURL: videoURL)
        var archivedTrack: AppleArchivedCaltopoTrack?
        for attempt in 0..<Self.caltopoFinishRetryCount {
            archivedTrack = await caltopoPublisher.finish(
                remoteID: remoteID,
                description: description,
                fallbackObservations: fallbackObservations
            )
            if archivedTrack != nil { break }
            guard attempt + 1 < Self.caltopoFinishRetryCount else { break }
            AppleLog.warning(
                "CalTopo",
                "Retrying LiveTrack archive remoteId=\(remoteID) attempt=\(attempt + 2)"
            )
            try? await Task.sleep(nanoseconds: Self.caltopoFinishRetryNanoseconds)
        }
        if let archivedTrack {
            do {
                _ = try await awaitingMapJournal.confirmArchive(
                    remoteID: remoteID,
                    flightID: flightID,
                    archiveId: archivedTrack.liveTrackID,
                    folderTitle: archivedTrack.folderTitle
                )
                try await awaitingMapJournal.pruneConfirmedArchives()
                await refreshAwaitingMapState()
            } catch {
                archiveStatus = "Archive confirmation could not be saved: \(error.localizedDescription)"
            }
        }
        // Confirmed flights always schedule deferred /v/ attach when description is empty.
        guard description.isEmpty else { return }
        let remoteIDForLink = remoteID
        Task { [weak self] in
            await self?.attachDeferredVideoLink(
                remoteID: remoteIDForLink,
                archivedTrack: archivedTrack,
                designators: recording.designators,
                trackStartedAt: recording.startedAt,
                trackEndedAt: recording.endedAt
            )
        }
    }

    private func attachDeferredVideoLink(
        remoteID: String,
        archivedTrack: AppleArchivedCaltopoTrack?,
        designators: [String],
        trackStartedAt: Date,
        trackEndedAt: Date
    ) async {
        var retryWindow = RecordingLinkRetryWindow(
            now: ProcessInfo.processInfo.systemUptime,
            grace: 30,
            absoluteLimit: 10 * 60
        )
        while retryWindow.shouldRetry(
            now: ProcessInfo.processInfo.systemUptime,
            finalizing: RecordingFinalizationActivity.shared.isActive(matching: designators)
                || RecordingFinalizationActivity.shared.hasPending
        ) {
            guard !Task.isCancelled else { return }
            do {
                try await Task.sleep(nanoseconds: Self.deferredVideoLinkRetryNanoseconds)
            } catch { return }
            let videoURL = peerCoordinator?.capturedVideoURL(
                matching: designators,
                trackStartedAt: trackStartedAt,
                trackEndedAt: trackEndedAt
            ) ?? peerCoordinator?.peerCapturedVideoURL(
                matching: designators,
                trackStartedAt: trackStartedAt,
                trackEndedAt: trackEndedAt
            )
            guard let videoURL else { continue }
            let description = CaltopoArchiveDescription.build(capturedVideoURL: videoURL)
            guard !description.isEmpty else { continue }
            if let archivedTrack {
                guard await caltopoPublisher.acceptsDeferredUpdate(for: archivedTrack) else { return }
                if CaltopoArchiveDescription.alreadyContainsVideoLink(archivedTrack.description) {
                    return
                }
                if await caltopoPublisher.updateArchivedDescription(
                    archivedTrack,
                    description: description
                ) {
                    return
                }
            } else if await caltopoPublisher.patchArchivedDescriptionByFlight(
                remoteID: remoteID,
                trackStartedAt: trackStartedAt,
                trackEndedAt: trackEndedAt,
                description: description
            ) {
                return
            }
        }
        AppleLog.warning(
            "CalTopo",
            "Recording did not become linkable before the deferred CalTopo link deadline. videoLink=false"
        )
    }
}

/// Counts clue terrain races (including losers still winding down) and main-thread hitches.
enum ClueTerrainDiagnostics {
    private struct RecentWork {
        let uptime: TimeInterval
        let tag: String
        let bytes: Int
        let durationMs: Double
    }

    private final class State: @unchecked Sendable {
        let lock = NSLock()
        var activeClueTerrainTasks = 0
        var mainHitchCount: UInt64 = 0
        var mapOverlayRebuildCount: UInt64 = 0
        var lastMapOverlayRebuildMs: Double = 0
        var lastMapOverlayPointCount: Int = 0
        var lastHitchSourceLogAt: TimeInterval = 0
        var monitorStarted = false
        var recentMainWork: [RecentWork] = []
        var thumbPresenceCount: UInt64 = 0
        var peerRecvCount: UInt64 = 0
        var mapAnnotCount: UInt64 = 0
    }

    private static let state = State()

    static func beginClueTerrainTask() {
        state.lock.lock()
        state.activeClueTerrainTasks += 1
        state.lock.unlock()
        startMonitorIfNeeded()
    }

    static func endClueTerrainTask() {
        state.lock.lock()
        state.activeClueTerrainTasks = max(0, state.activeClueTerrainTasks - 1)
        state.lock.unlock()
    }

    /// Tag recent MainActor work so hitch source logs can attribute stalls.
    static func noteMainWork(_ tag: String, bytes: Int = 0, durationMs: Double = 0) {
        let now = ProcessInfo.processInfo.systemUptime
        state.lock.lock()
        state.recentMainWork.append(RecentWork(uptime: now, tag: tag, bytes: bytes, durationMs: durationMs))
        if state.recentMainWork.count > 32 {
            state.recentMainWork.removeFirst(state.recentMainWork.count - 32)
        }
        switch tag {
        case let t where t.hasPrefix("thumb") || t.hasPrefix("presence"):
            state.thumbPresenceCount &+= 1
        case let t where t.hasPrefix("peer"):
            state.peerRecvCount &+= 1
        case let t where t.hasPrefix("map"):
            state.mapAnnotCount &+= 1
        default:
            break
        }
        state.lock.unlock()
        startMonitorIfNeeded()
    }

    static func noteMainHitch() {
        state.lock.lock()
        state.mainHitchCount &+= 1
        let hitches = state.mainHitchCount
        let tasks = state.activeClueTerrainTasks
        let mapRebuilds = state.mapOverlayRebuildCount
        let mapMs = state.lastMapOverlayRebuildMs
        let mapPoints = state.lastMapOverlayPointCount
        let thumbs = state.thumbPresenceCount
        let peers = state.peerRecvCount
        let annots = state.mapAnnotCount
        let now = ProcessInfo.processInfo.systemUptime
        let recent = Self.recentLabels(from: state.recentMainWork, now: now, maxAge: 5)
        let shouldLogSources = now - state.lastHitchSourceLogAt >= 1.0 && !recent.isEmpty
        if shouldLogSources { state.lastHitchSourceLogAt = now }
        state.lock.unlock()
        guard shouldLogSources else { return }
        let recentText = recent.joined(separator: ",")
        AppleLog.info(
            "ClueTerrain",
            String(
                format: "hitch sources mainHitchCount=%llu activeClueTerrainTasks=%d mapOverlayRebuilds=%llu lastMapOverlayMs=%.1f lastMapOverlayPoints=%d thumbPresence=%llu peerRecv=%llu mapAnnot=%llu recent=%@",
                locale: Locale(identifier: "en_US_POSIX"),
                hitches, tasks, mapRebuilds, mapMs, mapPoints, thumbs, peers, annots, recentText
            )
        )
    }

    /// Tags from the last few seconds, for hitch and live-video gap lines.
    static func recentMainWorkSummary(maxAge: TimeInterval = 5) -> String {
        let now = ProcessInfo.processInfo.systemUptime
        state.lock.lock()
        let recent = recentLabels(from: state.recentMainWork, now: now, maxAge: maxAge)
        state.lock.unlock()
        return recent.isEmpty ? "none" : recent.joined(separator: ",")
    }

    private static func recentLabels(
        from work: [RecentWork],
        now: TimeInterval,
        maxAge: TimeInterval
    ) -> [String] {
        work.suffix(8).compactMap { item in
            let age = now - item.uptime
            guard age >= 0, age <= maxAge else { return nil }
            let ageMs = Int(age * 1_000)
            let took = item.durationMs > 0 ? String(format: "/%.1fms", locale: Locale(identifier: "en_US_POSIX"), item.durationMs) : ""
            if item.bytes > 0 { return "\(item.tag)@\(ageMs)ms\(took)/\(item.bytes)B" }
            return "\(item.tag)@\(ageMs)ms\(took)"
        }
    }

    static func noteMapOverlayRebuild(elapsedMs: Double, pointCount: Int) {
        state.lock.lock()
        state.mapOverlayRebuildCount &+= 1
        state.lastMapOverlayRebuildMs = elapsedMs
        state.lastMapOverlayPointCount = pointCount
        state.lock.unlock()
        noteMainWork("map.overlay", bytes: pointCount, durationMs: elapsedMs)
    }

    private static func snapshot() -> (tasks: Int, hitches: UInt64, mapRebuilds: UInt64) {
        state.lock.lock()
        let value = (state.activeClueTerrainTasks, state.mainHitchCount, state.mapOverlayRebuildCount)
        state.lock.unlock()
        return value
    }

    static func startMonitorIfNeeded() {
        state.lock.lock()
        let already = state.monitorStarted
        if !already { state.monitorStarted = true }
        state.lock.unlock()
        guard !already else { return }
        DispatchQueue.main.async {
            var lastTick = ProcessInfo.processInfo.systemUptime
            // ~60 Hz probe on the main run loop; gaps >50 ms count as hitches.
            let hitchProbe = Timer(timeInterval: 1.0 / 60.0, repeats: true) { _ in
                let now = ProcessInfo.processInfo.systemUptime
                if now - lastTick > 0.050 {
                    noteMainHitch()
                }
                lastTick = now
            }
            RunLoop.main.add(hitchProbe, forMode: .common)
            let report = Timer(timeInterval: 30, repeats: true) { _ in
                let snap = snapshot()
                AppleLog.info(
                    "ClueTerrain",
                    "diag activeClueTerrainTasks=\(snap.tasks) mainHitchCount=\(snap.hitches) mapOverlayRebuilds=\(snap.mapRebuilds)"
                )
            }
            RunLoop.main.add(report, forMode: .common)
            let snap = snapshot()
            AppleLog.info(
                "ClueTerrain",
                "diag activeClueTerrainTasks=\(snap.tasks) mainHitchCount=\(snap.hitches) mapOverlayRebuilds=\(snap.mapRebuilds)"
            )
        }
    }
}

private func clueElapsedMilliseconds(since start: ContinuousClock.Instant) -> Double {
    let duration = start.duration(to: .now)
    return Double(duration.components.seconds) * 1_000
        + Double(duration.components.attoseconds) / 1e15
}

/// Wall-clock timeout race that does not inherit caller actor isolation (see 980e4a00).
/// Unlike `withTaskGroup` + `cancelAll`, this returns as soon as either side finishes and does
/// **not** wait for the loser (group exit would otherwise await a cancelled GeoTIFF walk).
/// Loser work is cancelled at utility priority and must honor Task cancellation in ray-march / GeoTIFF loops.
enum ClueHardTimeout {
    private final class ResumeGate<T: Sendable>: @unchecked Sendable {
        private let lock = NSLock()
        private var resumed = false
        private let continuation: CheckedContinuation<T, Never>
        private let work: Task<T, Never>
        private let timer: Task<Void, any Error>

        init(
            continuation: CheckedContinuation<T, Never>,
            work: Task<T, Never>,
            timer: Task<Void, any Error>
        ) {
            self.continuation = continuation
            self.work = work
            self.timer = timer
        }

        func finish(_ value: T) {
            lock.lock()
            let shouldResume = !resumed
            resumed = true
            lock.unlock()
            guard shouldResume else { return }
            work.cancel()
            timer.cancel()
            continuation.resume(returning: value)
        }
    }

    static func race<T: Sendable>(
        milliseconds: UInt64,
        operation: @escaping @Sendable () async -> T,
        fallback: T
    ) async -> T {
        ClueTerrainDiagnostics.startMonitorIfNeeded()
        // Utility — never compete with live video / UI (userInitiated orphans starved the feed).
        let work = Task.detached(priority: .utility) {
            ClueTerrainDiagnostics.beginClueTerrainTask()
            defer { ClueTerrainDiagnostics.endClueTerrainTask() }
            return await operation()
        }
        let timer = Task.detached(priority: .utility) {
            try await Task.sleep(for: .milliseconds(milliseconds))
        }
        return await withTaskCancellationHandler {
            await withCheckedContinuation { (continuation: CheckedContinuation<T, Never>) in
                let resumeGate = ResumeGate(continuation: continuation, work: work, timer: timer)
                Task.detached(priority: .utility) {
                    let result = await work.result
                    if case .success(let value) = result {
                        resumeGate.finish(value)
                    }
                }
                Task.detached(priority: .utility) {
                    _ = await timer.result
                    resumeGate.finish(fallback)
                }
            }
        } onCancel: {
            work.cancel()
            timer.cancel()
        }
    }
}

private struct DemoAircraft: Sendable {
    let id: String
    let latitude: Double
    let longitude: Double
    let latitudeStep: Double
    let longitudeStep: Double
    let altitude: Double
    let heading: Double
}
