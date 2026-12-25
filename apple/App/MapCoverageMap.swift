import SwiftUI
import MapKit
import UIKit
import R2CCore

// Map coverage Phase 1 on iOS: live SEI feed, incident storage, gear-menu entry and map overlay.
// All coverage logic lives in R2CCore (MapCoverage.swift, MapCoverageController.swift).
// No coordinates are logged from this file.

/// One live SEI camera sample handed to coverage.
struct MapCoverageFeedSample {
    let streamKey: String
    let drone: String
    let pilot: String
    let telemetry: AppleDJICameraTelemetry
    /// DEM height above ground, metres; nil when the DEM height is not valid.
    let demAglMeters: Double?
}

@MainActor
final class MapCoverageRuntime: ObservableObject {
    static let shared = MapCoverageRuntime()

    let controller = MapCoverageController(prefs: UserDefaultsCoverageSettingsStore())
    @Published private(set) var revision = 0
    @Published private(set) var archiveSummary: String?
    @Published private(set) var seiAvailable = false
    /// Live status while coverage is enabled; nil when off.
    @Published private(set) var status: String?

    private var lastReceivedAt: [String: Date] = [:]
    private var directory: URL {
        let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return documents.appendingPathComponent("RID2Caltopo/FlightStorage", isDirectory: true)
    }
    private var saveTimer: Timer?
    private var dirty = false
    private var started = false
    /// Serial background queue for coverage disk I/O (incident load/save, archive, publish prep, restore).
    private let ioQueue = DispatchQueue(label: "org.ncssar.rid2caltopo.coverage.io", qos: .utility)
    /// True while an incident's stored grids are loading in the background.
    private var incidentLoading = false

    /// Runs blocking disk work on the coverage I/O queue.
    private func io<T: Sendable>(_ work: @escaping @Sendable () throws -> T) async throws -> T {
        try await withCheckedThrowingContinuation { cont in
            ioQueue.async { cont.resume(with: Result { try work() }) }
        }
    }

    private func ioRun(_ work: @escaping @Sendable () -> Void) {
        ioQueue.async(execute: work)
    }

    var settings: MapCoverageSettings { controller.settings }
    var toggleEnabled: Bool { controller.toggleEnabled }
    var unavailableReason: String? { controller.toggleUnavailableReason }

    /// Coverage storage lifecycle (gzip old incidents, delete long-archived ones) on a utility background task.
    func runStorageLifecycle() {
        let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        let directory = documents.appendingPathComponent("RID2Caltopo/FlightStorage", isDirectory: true)
        let archiveDays = MapCoverageStorageSettings.archiveAfterDays()
        let deleteDays = MapCoverageStorageSettings.deleteAfterDays()
        Task.detached(priority: .utility) {
            let active = await MainActor.run { MapCoverageRuntime.shared.controller.incidentID }
            MapCoverageStorageLifecycle.run(directory: directory, activeIncidentID: active.isEmpty ? nil : active,
                                            archiveAfterDays: archiveDays, deleteAfterDays: deleteDays)
        }
    }

    private func startIfNeeded() {
        guard !started else { return }
        started = true
        let timer = Timer(timeInterval: 10, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.saveIfDirty() }
        }
        let statusTimer = Timer(timeInterval: 1, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.refreshStatus() }
        }
        RunLoop.main.add(statusTimer, forMode: .common)
        RunLoop.main.add(timer, forMode: .common)
        saveTimer = timer
        NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.saveIfDirty() }
        }
    }

    /// Incident lifecycle: loads coverage-<incident>.json from the clues/FlightStorage folder.
    func openIncident(_ mapID: String) {
        startIfNeeded()
        let id = mapID.isEmpty ? "standalone" : mapID
        guard id != controller.incidentID else { return }
        let dir = directory
        // Save the previous incident's grids in the background (snapshot taken now, before switching).
        if controller.incidentToSaveBeforeOpening(id) {
            let previous = controller.makeSaveSnapshot()
            ioRun { try? previous.write(directory: dir) }
        }
        controller.beginOpenIncident(id)
        incidentLoading = true
        lastReceivedAt.removeAll()
        dirty = false
        refreshStatus()
        revision &+= 1
        Task { [weak self] in
            guard let self else { return }
            let loaded = try? await self.io { try MapCoverageController.loadIncidentData(id, directory: dir) }
            guard self.controller.incidentID == id else { return }
            if let loaded { self.controller.installLoadedIncident(id, loaded: loaded) }
            else { AppleLog.warning("MapCoverage", "coverage file could not be loaded") }
            await self.refreshArchiveIndex()
            self.incidentLoading = false
            self.refreshStatus()
            self.revision &+= 1
        }
    }

    /// Live SEI feed. `anySEI` is true while any stream carries fresh DJI SEI camera telemetry.
    func ingest(_ samples: [MapCoverageFeedSample], anySEI: Bool) {
        if anySEI != seiAvailable {
            seiAvailable = anySEI
            controller.setSEIAvailable(anySEI)
        }
        guard controller.active, anySEI else { refreshStatus(); return }
        var painted = false
        for s in samples {
            let t = s.telemetry
            guard lastReceivedAt[s.streamKey] != t.receivedAt else { continue }
            lastReceivedAt[s.streamKey] = t.receivedAt
            guard let lat = t.latitudeDegrees, let lon = t.longitudeDegrees, let heading = t.cameraAzimuthDegrees else { continue }
            let sample = MapCoverageSample(
                latitude: lat, longitude: lon, aglMeters: s.demAglMeters,
                headingDegrees: heading, pitchDegrees: t.tiltDegrees,
                horizontalFovDegrees: t.horizontalFovDegrees, verticalFovDegrees: t.verticalFovDegrees,
                sensor: MapCoverageSensorDetect.detect(horizontalFovDegrees: t.horizontalFovDegrees, verticalFovDegrees: t.verticalFovDegrees),
                sensorPackage: "DJI-SEI", hasSEI: true,
                pilot: s.pilot, drone: s.drone, timeMs: Int64(t.receivedAt.timeIntervalSince1970 * 1000))
            if controller.onSample(sample) == .paint { painted = true }
        }
        if painted { dirty = true; revision &+= 1 }
        refreshStatus()
    }

    func refreshStatus() {
        let next = controller.liveStatus()
        if next != status { status = next }
    }

    func setEnabled(_ on: Bool) {
        controller.setEnabled(on)
        refreshStatus()
        revision &+= 1
        objectWillChange.send()
    }

    func setPitchGate(_ degrees: Double) {
        controller.setPitchGateDegrees(degrees)
        revision &+= 1
    }

    func setBidirectional(_ on: Bool) {
        controller.setBidirectional(on)
        revision &+= 1
    }
    func setViewDepth(_ depth: Double) {
        controller.setViewDepth(depth)
        revision &+= 1
    }
    func setMinDwellSeconds(_ seconds: Double) {
        controller.setMinDwellSeconds(seconds)
        revision &+= 1
    }

    func setTargetPreset(_ preset: MapCoverageTargetPreset) {
        controller.setTargetPreset(preset)
        revision &+= 1
    }

    func setCustomTarget(_ mode: CoverageSensorMode, pxPerFoot: Double) {
        controller.setCustomTarget(mode: mode, pxPerFoot: pxPerFoot)
        revision &+= 1
    }

    func reset() {
        do { try controller.reset(directory: nil) } catch {
            AppleLog.warning("MapCoverage", "coverage reset could not be saved")
        }
        dirty = false
        revision &+= 1
        saveInBackground()
    }

    /// Reset Coverage: resets both Visual and IR.
    func resetAll() {
        do { try controller.resetAll(directory: nil) } catch {
            AppleLog.warning("MapCoverage", "coverage reset could not be saved")
        }
        dirty = false
        revision &+= 1
        saveInBackground()
    }

    func saveIfDirty() {
        guard dirty else { return }
        dirty = false
        saveInBackground()
    }

    /// Snapshots both grids on the main actor, then encodes and writes them on the coverage I/O queue.
    private func saveInBackground() {
        let snap = controller.makeSaveSnapshot()
        let dir = directory
        ioRun {
            do { try snap.write(directory: dir) } catch {
                AppleLog.warning("MapCoverage", "coverage file could not be saved")
            }
        }
    }

    /// Archive Coverage confirmation naming the snapshot scope, with both cell counts for combined snapshots.
    func archivedSummary(_ e: MapCoverageArchiveEntry) -> String {
        func n(_ v: Int) -> String { v.formatted(.number.locale(Locale(identifier: "en_US")).grouping(.automatic)) }
        func kb(_ b: Int64) -> Int64 { (b + 1023) / 1024 }
        if e.isBoth {
            let irURL = MapCoverageArchiveStore.geoTiffURL(cluesDirectory: directory, entry: e, mode: .ir)
            let irBytes = ((try? FileManager.default.attributesOfItem(atPath: irURL.path))?[.size] as? NSNumber)?.int64Value ?? 0
            let irDrone = e.irDroneDesignator ?? e.droneDesignator
            let drone = irDrone.isEmpty || irDrone == e.droneDesignator ? e.droneDesignator : "\(e.droneDesignator) + \(irDrone)"
            return "Archived \(drone) (\(n(e.cellCount)) Visual + \(n(e.irCellCount ?? 0)) IR cells, \(kb(e.geoTiffBytes + irBytes)) KB GeoTIFFs)"
        }
        return "Archived \(e.droneDesignator) (\(n(e.cellCount)) \(archiveMode(e).displayName) cells, \(kb(e.geoTiffBytes)) KB GeoTIFF)"
    }

    func archiveNow() throws -> MapCoverageArchiveEntry {
        let entry = try controller.archiveSnapshot(directory: directory)
        archiveSummary = archivedSummary(entry)
        revision &+= 1
        objectWillChange.send()
        return entry
    }

    /// Archive Coverage with the disk writes on the coverage I/O queue.
    func archiveNowAsync() async throws -> MapCoverageArchiveEntry {
        let job = controller.makeArchiveSnapshotJob(directory: directory)
        let entry = try await io { try job.run() }
        controller.finishArchive(job, entry: entry)
        await refreshArchiveIndex()
        archiveSummary = archivedSummary(entry)
        revision &+= 1
        objectWillChange.send()
        return entry
    }

    /// preparePublish for one mode with archive/GeoTIFF disk I/O on the coverage I/O queue.
    func preparePublishInBackground(mode: CoverageSensorMode) async throws -> MapCoveragePublishRequest {
        let dir = directory
        let settings = controller.currentSettings
        let plan = controller.publishPlan(mode: mode)
        switch try await io({ try MapCoverageController.publishStep(plan, directory: dir, settings: settings) }) {
        case .done(let req):
            return req
        case .archive:
            let job = controller.makeArchiveJob(mode: mode, directory: dir)
            let entry = try await io { try job.run() }
            controller.finishArchive(job, entry: entry)
            return try await io { try MapCoverageController.publishRequest(entry: entry, directory: dir, mode: mode, settings: settings) }
        }
    }

    func preparePublishNow() throws -> MapCoveragePublishRequest {
        let req = try controller.preparePublish(directory: directory)
        let kb = (req.byteCount + 1023) / 1024
        archiveSummary = "GeoTIFF ready: \(req.droneDesignator) (\(req.cellCount) cells, \(kb) KB)"
        objectWillChange.send()
        return req
    }

    @Published var publishStatus: String?

    @Published var publishBusy = false

    private func coverageDeviceID() -> String { AppleDeviceIdentity.installationID() }
    func coverageSheetTitle() -> String { coverageSheetTitle(controller.selectedMode) }
    func coverageSheetTitle(_ mode: CoverageSensorMode) -> String {
        MapCoveragePublisher.datedSheetTitle(deviceName: AppleDeviceIdentity.displayName, mode: mode)
    }

    /// Clears published marks for one mode's archives with the listing and meta writes on the coverage I/O queue.
    private func clearPublishedInBackground(mode: CoverageSensorMode) async {
        let dir = directory
        let incident = controller.incidentID
        let inc = incident.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "standalone" : incident
        let updated = (try? await io { () -> [MapCoverageArchiveEntry] in
            var out: [MapCoverageArchiveEntry] = []
            for e in MapCoverageArchiveStore.list(cluesDirectory: dir, incidentID: inc) where MapCoverageArchiveStore.sensorMode(of: e, cluesDirectory: dir) == mode {
                guard e.publishedAtMs != nil || e.publishedSheetID != nil else { continue }
                var u = e
                u.publishedAtMs = nil
                u.publishedSheetID = nil
                u.publishedMapID = nil
                let url = MapCoverageArchiveStore.metaURL(cluesDirectory: dir, entry: u)
                try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
                if let data = try? JSONEncoder().encode(u) { try? data.write(to: url, options: .atomic) }
                out.append(u)
            }
            return out
        }) ?? []
        if controller.incidentID == incident { updated.forEach { controller.noteArchiveUpdated($0) } }
        await refreshArchiveIndex()
    }

    /// Selects the Visual or IR coverage shown and acted on.
    func selectMode(_ mode: CoverageSensorMode) {
        controller.selectMode(mode)
        revision &+= 1
        objectWillChange.send()
    }


    /// Archive listing and per-archive legacy sensor modes, read on the coverage I/O queue so the main thread
    /// never lists directories or reads archive grids. Refreshed after incident open, archive, restore and publish.
    private var archiveIndex: ArchiveIndex?
    private var archiveIndexRefresh: Task<Void, Never>?

    private struct ArchiveIndex: Sendable {
        let incident: String
        let entries: [MapCoverageArchiveEntry]
        let modes: [String: CoverageSensorMode]
    }

    private nonisolated static func readArchiveIndex(incident: String, directory: URL) -> ArchiveIndex {
        let inc = incident.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "standalone" : incident
        let entries = MapCoverageArchiveStore.list(cluesDirectory: directory, incidentID: inc)
        var modes: [String: CoverageSensorMode] = [:]
        for e in entries where !e.isBoth {
            modes[e.archiveId] = MapCoverageArchiveStore.sensorMode(of: e, cluesDirectory: directory)
        }
        return ArchiveIndex(incident: incident, entries: entries, modes: modes)
    }

    private func refreshArchiveIndex() async {
        let id = controller.incidentID
        let dir = directory
        guard let idx = try? await io({ Self.readArchiveIndex(incident: id, directory: dir) }) else { return }
        guard controller.incidentID == id else { return }
        archiveIndex = idx
        objectWillChange.send()
    }

    /// Cached archives for the open incident. Before the first background read completes, schedules one.
    private var cachedArchives: [MapCoverageArchiveEntry] {
        if let idx = archiveIndex, idx.incident == controller.incidentID { return idx.entries }
        if archiveIndexRefresh == nil {
            archiveIndexRefresh = Task { [weak self] in
                await self?.refreshArchiveIndex()
                self?.archiveIndexRefresh = nil
            }
        }
        return []
    }

    private func cachedMode(_ e: MapCoverageArchiveEntry) -> CoverageSensorMode {
        if let m = CoverageSensorMode.fromKey(e.sensorMode) { return m }
        if let idx = archiveIndex, idx.incident == controller.incidentID, let m = idx.modes[e.archiveId] { return m }
        return .visual
    }

    /// Archive mode, resolving legacy archives without sensorMode from their grid.
    func archiveMode(_ entry: MapCoverageArchiveEntry) -> CoverageSensorMode {
        cachedMode(entry)
    }

    func archiveLabel(_ entry: MapCoverageArchiveEntry) -> String {
        MapCoverageArchiveLabel.format(entry, mode: archiveMode(entry))
    }

    func archiveCount(for mode: CoverageSensorMode) -> Int {
        cachedArchives.filter { archiveModes($0).contains(mode) }.count
    }

    /// Modes a snapshot restores: Visual and IR for a combined snapshot, otherwise its single mode.
    func archiveModes(_ entry: MapCoverageArchiveEntry) -> [CoverageSensorMode] {
        entry.isBoth ? [.visual, .ir] : [archiveMode(entry)]
    }

    /// True when any mode the snapshot restores already has active cells (prompt Merge or Replace).
    func restoreTargetHasCells(_ entry: MapCoverageArchiveEntry) -> Bool {
        restoreTargetHasCells(entry, modeFilter: nil)
    }

    /// True when any target mode being restored already has active cells (prompt Merge or Replace).
    func restoreTargetHasCells(_ entry: MapCoverageArchiveEntry, modeFilter: CoverageSensorMode?) -> Bool {
        archiveModes(entry).filter { modeFilter == nil || $0 == modeFilter }.contains { controller.cellCount(for: $0) > 0 }
    }

    private func mapSheets(_ client: CaltopoLiveClient) async -> [MapCoveragePublisher.MapSheet] {
        guard let snap = try? await client.fetchMapArtifacts(refresh: true) else { return [] }
        return snap.mapSheets.map { MapCoveragePublisher.MapSheet(id: $0.id, title: $0.title) }
    }

    private func storedSheetID(mapID: String, mode: CoverageSensorMode) -> String? {
        cachedArchives
            .first { !($0.publishedSheetID ?? "").isEmpty && $0.publishedMapID == mapID && archiveMode($0) == mode }?.publishedSheetID
    }

    /// The other mode's deterministic id, which must never be matched, replaced or removed by this mode.
    private func otherModeSheetID(mapID: String, mode: CoverageSensorMode) -> String {
        MapCoveragePublisher.datedDeterministicSheetID(deviceID: coverageDeviceID(), mapID: mapID, mode: mode == .ir ? .visual : .ir,
                                                       dayPrefix: MapCoveragePublisher.dayPrefix())
    }

    /// Candidate ids of this device's coverage sheet for `mode`, best first, plus whether a sheet was matched on the map.
    private func sheetTarget(_ client: CaltopoLiveClient, mapID: String, mode: CoverageSensorMode) async -> (target: String, matched: Bool, candidates: [String]) {
        let det = MapCoveragePublisher.datedDeterministicSheetID(deviceID: coverageDeviceID(), mapID: mapID, mode: mode,
                                                                 dayPrefix: MapCoveragePublisher.dayPrefix())
        let other = otherModeSheetID(mapID: mapID, mode: mode)
        let sheets = await mapSheets(client).filter { $0.id.caseInsensitiveCompare(other) != .orderedSame }
        // A stored id from an earlier day's sheet must not be updated or removed by today's publish/remove.
        let stored = MapCoveragePublisher.storedSheetIDForTitle(sheets, storedID: storedSheetID(mapID: mapID, mode: mode), title: coverageSheetTitle(mode))
            .flatMap { $0.caseInsensitiveCompare(other) == .orderedSame ? nil : $0 }
        let matched = MapCoveragePublisher.matchExistingSheet(sheets, deterministicID: det, storedID: stored, title: coverageSheetTitle(mode))
        var candidates = [matched, stored, det].compactMap { $0 }
        candidates = candidates.reduce(into: []) { if !$0.contains($1) { $0.append($1) } }
        return (matched ?? det, matched != nil, candidates)
    }

    private func makeClient(_ settings: AppleCaltopoSettings) -> (CaltopoLiveClient, String)? {
        guard let live = settings.configuration.liveConfiguration, let c = try? CaltopoLiveClient(configuration: live, snapshotReads: .shared) else { return nil }
        return (c, live.mapID)
    }

    /// Saves current coverage, then uploads its GeoTIFF to CalTopo and attaches/updates this device's
    /// single coverage Map Sheet. All status updates run in order on the main actor.
    func publishNow(settings: AppleCaltopoSettings) async {
        publishBusy = true
        defer { publishBusy = false }
        _ = await publishMode(controller.selectedMode, settings: settings, label: nil)
    }

    /// True when both Visual and IR have current cells or a saved archive.
    func bothModesAvailable() -> Bool {
        let archives = cachedArchives
        return CoverageSensorMode.allCases.allSatisfy { mode in
            controller.cellCount(for: mode) > 0 || archives.contains { $0.isBoth || cachedMode($0) == mode }
        }
    }

    /// Publishes Visual then IR sequentially, each to its own sheet, ending with a status naming successes and failures.
    func publishBothNow(settings: AppleCaltopoSettings) async {
        publishBusy = true
        defer { publishBusy = false }
        var failures: [CoverageSensorMode: String?] = [:]
        // One client for both modes, so the IR read reuses the Visual read's snapshot instead of a second full read.
        let sharedClient = settings.configuration.liveConfiguration.flatMap { try? CaltopoLiveClient(configuration: $0, snapshotReads: .shared) }
        for mode in [CoverageSensorMode.visual, CoverageSensorMode.ir] {
            publishStatus = "Publishing \(mode.displayName) to CalTopo…"
            let r = await publishMode(mode, settings: settings,
                                      label: "Publishing \(mode.displayName) to CalTopo", client: sharedClient)
            failures[mode] = r.ok ? nil : r.message
        }
        publishStatus = MapCoveragePublisher.publishBothSummary(failures)
        objectWillChange.send()
    }

    /// Publishes one mode. Returns success and the final status message.
    private func publishMode(_ mode: CoverageSensorMode, settings: AppleCaltopoSettings,
                             label: String?, client sharedClient: CaltopoLiveClient? = nil) async -> (ok: Bool, message: String) {
        let prefix = label.map { "\($0): " } ?? ""
        publishStatus = label.map { "\($0)…" } ?? "Saving coverage…"
        let req: MapCoveragePublishRequest
        do {
            req = try await preparePublishInBackground(mode: mode)
        } catch {
            let msg = (error as? MapCoveragePublishError) == .noCoverage
                ? "No coverage cells to publish."
                : "Publish failed while saving coverage: \(error.localizedDescription)"
            publishStatus = msg
            AppleLog.warning("MapCoveragePublish", "publish failed while saving coverage")
            return (false, msg)
        }
        let dir = directory
        let incident = controller.incidentID
        let coverageSettings = controller.settings
        let green = (try? await io { MapCoverageController.publishHasGreenCoverage(directory: dir, incidentID: incident, settings: coverageSettings, mode: mode, archiveId: req.archiveId) }) ?? true
        if !green {
            let msg = "No green coverage to publish."
            publishStatus = msg
            AppleLog.warning("MapCoveragePublish", "publish declined: no green coverage")
            return (false, msg)
        }
        guard let live = settings.configuration.liveConfiguration else {
            let msg = "Publish failed: no CalTopo map is connected. Coverage is saved locally."
            publishStatus = msg
            AppleLog.warning("MapCoveragePublish", "publish aborted: no map connected")
            return (false, msg)
        }
        let client: CaltopoLiveClient
        do {
            // Share the app-wide snapshot cache so later reads are deltas (since/<cursor>), not gated full reads.
            if let sharedClient { client = sharedClient } else { client = try CaltopoLiveClient(configuration: live, snapshotReads: .shared) }
        } catch {
            let msg = "Publish failed: CalTopo connection settings are incomplete. Coverage is saved locally."
            publishStatus = msg
            return (false, msg)
        }
        if cachedArchives.isEmpty { await refreshArchiveIndex() }
        let entry = cachedArchives.first { $0.archiveId == req.archiveId } ?? controller.lastArchiveEntry
        // Map Sheets are not filed in the Archive Directory; let CalTopo place them (folderID nil).
        let title = coverageSheetTitle(mode)
        let target = await sheetTarget(client, mapID: live.mapID, mode: mode)
        AppleLog.info("MapCoveragePublish", "publish start archive=\(req.archiveId) bytes=\(req.byteCount) folder=none")
        // Progress hops to the main actor in order through one stream; the publish result never waits on it.
        let (stream, continuation) = AsyncStream<String>.makeStream()
        let progressTask = Task { @MainActor [weak self] in
            for await text in stream { self?.applyProgress(prefix + text) }
        }
        let outcome = await MapCoveragePublisher.publish(
            mapID: live.mapID,
            geoTiffURL: req.geoTiffURL,
            title: title,
            folderID: nil,
            transport: client.coveragePublishTransport(),
            targetSheetID: target.target,
            allowNullIDFallback: !target.matched,
            replaceExisting: target.matched,
            onProgress: { text in continuation.yield(text) }
        )
        continuation.finish()
        await progressTask.value
        switch outcome {
        case let .published(publishedTitle, _, sheetID, _, inPlace):
            if let entry, entry.archiveId == req.archiveId {
                let dir = directory
                let mapID = live.mapID
                if let updated = try? await io({ try MapCoverageArchiveStore.markPublished(cluesDirectory: dir, entry: entry, sheetID: sheetID, mapID: mapID) }) {
                    controller.noteArchiveUpdated(updated)
                }
                await refreshArchiveIndex()
            }
            let msg = "Published to CalTopo: \(publishedTitle)" + (inPlace ? " (updated in place)" : "")
            publishStatus = msg
            archiveSummary = msg
            AppleLog.info("MapCoveragePublish", "publish ok archive=\(req.archiveId) inPlace=\(inPlace)")
            return (true, msg)
        case .failed(let step, let code, _):
            let msg = outcome.describe() + " Coverage is saved locally."
            publishStatus = msg
            AppleLog.warning("MapCoveragePublish", "publish failed step=\(step.rawValue) http=\(code)")
            return (false, msg)
        }
        objectWillChange.send()
    }

    private func applyProgress(_ text: String) {
        if publishBusy { publishStatus = text }
    }

    /// Deletes this device's coverage sheet from the connected CalTopo map.
    func removeFromCaltopoNow(settings: AppleCaltopoSettings) async {
        publishBusy = true
        defer { publishBusy = false }
        let mode = controller.selectedMode
        let title = coverageSheetTitle(mode)
        guard let (client, mapID) = makeClient(settings), !mapID.isEmpty else {
            publishStatus = "Remove failed: no CalTopo map is connected."
            return
        }
        publishStatus = "Removing from CalTopo…"
        let target = await sheetTarget(client, mapID: mapID, mode: mode)
        switch await MapCoveragePublisher.remove(mapID: mapID, candidateIDs: target.candidates, transport: client.coveragePublishTransport()) {
        case .removed:
            await clearPublishedInBackground(mode: mode)
            publishStatus = "Removed from CalTopo: \(title)"
            AppleLog.info("MapCoveragePublish", "remove ok")
        case .notFound:
            await clearPublishedInBackground(mode: mode)
            publishStatus = "No \(mode.displayName) coverage sheet for this device was found on the CalTopo map."
            AppleLog.info("MapCoveragePublish", "remove: sheet not found")
        case let .failed(code, message):
            publishStatus = "Remove failed" + (code > 0 ? " (HTTP \(code))" : "") + ": \(message)"
            AppleLog.warning("MapCoveragePublish", "remove failed http=\(code)")
        }
        objectWillChange.send()
    }

    func listArchives() -> [MapCoverageArchiveEntry] {
        cachedArchives
    }

    /// Restore with archive reads and the incident save on the coverage I/O queue.
    func restoreNowAsync(_ entry: MapCoverageArchiveEntry, merge: Bool, modeFilter: CoverageSensorMode?) async throws {
        let dir = directory
        let incident = controller.incidentID
        let loaded = try await io { () -> RestoreData in
            if entry.isBoth, let m = modeFilter {
                let g = MapCoverageGrid()
                guard try MapCoverageArchiveStore.loadModeGrid(g, cluesDirectory: dir, entry: entry, mode: m) else { throw MapCoverageArchiveError.missingGeoTiff }
                return RestoreData(mode: m, single: g, both: nil)
            }
            if entry.isBoth {
                var both: [CoverageSensorMode: MapCoverageGrid] = [:]
                for m in CoverageSensorMode.allCases {
                    let g = MapCoverageGrid()
                    guard try MapCoverageArchiveStore.loadModeGrid(g, cluesDirectory: dir, entry: entry, mode: m) else { throw MapCoverageArchiveError.missingGeoTiff }
                    both[m] = g
                }
                return RestoreData(mode: nil, single: nil, both: both)
            }
            let m = MapCoverageArchiveStore.sensorMode(of: entry, cluesDirectory: dir)
            if let modeFilter, m != modeFilter { throw MapCoverageArchiveError.missingGeoTiff }
            let g = MapCoverageGrid()
            guard try MapCoverageArchiveStore.loadGrid(g, cluesDirectory: dir, entry: entry, mode: m) else { throw MapCoverageArchiveError.missingGeoTiff }
            return RestoreData(mode: m, single: g, both: nil)
        }
        guard controller.incidentID == incident else { throw MapCoverageArchiveError.missingGeoTiff }
        guard controller.installRestored(entry, data: loaded, merge: merge) else { throw MapCoverageArchiveError.missingGeoTiff }
        dirty = false
        let snap = controller.makeSaveSnapshot()
        let markers: [(CoverageSensorMode, MapCoverageGrid)] = controller.restoredMarkerModes().map { ($0, controller.grid(for: $0).snapshotCopy()) }
        ioRun {
            try? snap.write(directory: dir)
            MapCoverageController.recordRestoredMarkers(directory: dir, incidentID: incident, markers: markers)
        }
        revision &+= 1
        await refreshArchiveIndex()
        archiveSummary = merge ? "Merged \(archiveLabel(entry))." : "Restored \(archiveLabel(entry))."
        objectWillChange.send()
    }

    func restore(_ entry: MapCoverageArchiveEntry, merge: Bool = false) throws {
        try restoreNow(entry, merge: merge, modeFilter: nil)
    }

    /// Restores a saved archive; with modeFilter, only that mode's coverage is restored.
    func restoreNow(_ entry: MapCoverageArchiveEntry, merge: Bool, modeFilter: CoverageSensorMode?) throws {
        guard try controller.restoreArchive(entry, directory: directory, merge: merge, modeFilter: modeFilter) else {
            throw MapCoverageArchiveError.missingGeoTiff
        }
        dirty = false
        revision &+= 1
        archiveSummary = merge ? "Merged \(archiveLabel(entry))." : "Restored \(archiveLabel(entry))."
        objectWillChange.send()
    }

    func archiveCount() -> Int {
        cachedArchives.count
    }

    /// Cells to draw, with shading colours. Empty when the toggle is off.
    func displayCells() -> [(MKPolygon, UIColor, Double?)] {
        guard controller.displayVisible, controller.grid.hasOrigin else { return [] }
        let grid = controller.grid
        let size = grid.cellSizeMeters
        let rad = Double.pi / 180, earth = 6378137.0
        let latScale = earth * rad
        let lonScale = earth * rad * cos(grid.originLatitude * rad)
        func coord(_ x: Double, _ y: Double) -> CLLocationCoordinate2D {
            CLLocationCoordinate2D(latitude: grid.originLatitude + y / latScale, longitude: grid.originLongitude + x / lonScale)
        }
        return grid.snapshotCells().compactMap { ix, iy, cell in
            let c = controller.shading(cell)
            guard c.a > 0 else { return nil }
            let x0 = Double(ix) * size, y0 = Double(iy) * size
            var corners = [coord(x0, y0), coord(x0 + size, y0), coord(x0 + size, y0 + size), coord(x0, y0 + size)]
            var arrow: Double? = nil
            if controller.settings.bidirectional, !cell.bidirectionalCovered {
                arrow = MapCoverageDirection.singleDirectionAzimuthDeg(directionMask: cell.sectorMask)
            }
            return (MKPolygon(coordinates: &corners, count: 4), UIColor(red: c.r, green: c.g, blue: c.b, alpha: c.a), arrow)
        }
    }
}

/// Coverage as one MapKit overlay so it can sit below the BTRX overlay.
final class MapCoverageOverlay: NSObject, MKOverlay {
    var coordinate: CLLocationCoordinate2D { CLLocationCoordinate2D(latitude: 0, longitude: 0) }
    var boundingMapRect: MKMapRect { .world }
}

final class MapCoverageOverlayRenderer: MKOverlayRenderer {
    var cells: [(MKPolygon, UIColor, Double?)] = []

    override func draw(_ mapRect: MKMapRect, zoomScale: MKZoomScale, in context: CGContext) {
        for (polygon, color, arrow) in cells {
            let points = polygon.points()
            let path = CGMutablePath()
            for i in 0..<polygon.pointCount {
                let p = point(for: points[i])
                if i == 0 { path.move(to: p) } else { path.addLine(to: p) }
            }
            path.closeSubpath()
            context.addPath(path)
            context.setFillColor(color.cgColor)
            context.fillPath()
            if let arrow, polygon.pointCount == 4 {
                let c0 = point(for: points[0]), c2 = point(for: points[2])
                // On-screen size in points = renderer units * zoomScale.
                let w = abs(c2.x - c0.x) * zoomScale, h = abs(c2.y - c0.y) * zoomScale
                if w >= 14, h >= 14 {
                    drawArrow(polygon, azimuth: arrow, cellUnits: min(abs(c2.x - c0.x), abs(c2.y - c0.y)), zoomScale: zoomScale, in: context)
                }
            }
        }
    }

    /// Faint arrow centred in the cell pointing along `azimuth` (clockwise from north), ~55% of the cell width.
    private func drawArrow(_ polygon: MKPolygon, azimuth: Double, cellUnits: CGFloat, zoomScale: MKZoomScale, in context: CGContext) {
        let pts = polygon.points()
        var mx = 0.0, my = 0.0
        for i in 0..<4 { mx += pts[i].x; my += pts[i].y }
        let centre = MKMapPoint(x: mx / 4, y: my / 4)
        // Metres per map point at this latitude, to offset geographically along the azimuth.
        let mpp = MKMetersPerMapPointAtLatitude(centre.coordinate.latitude)
        let cellMeters = Double(cellUnits) * mpp
        let half = cellMeters * 0.275
        let a = azimuth * .pi / 180
        func offset(_ d: Double, _ sign: Double) -> CGPoint {
            let e = sign * d * sin(a), n = sign * d * cos(a)
            return point(for: MKMapPoint(x: centre.x + e / mpp, y: centre.y - n / mpp))
        }
        let tail = offset(half, -1), tip = offset(half, 1)
        let vx = tip.x - tail.x, vy = tip.y - tail.y
        let len = hypot(vx, vy)
        guard len > 0 else { return }
        let ux = vx / len, uy = vy / len
        let head = len * 0.225
        let path = CGMutablePath()
        path.move(to: tail); path.addLine(to: tip)
        for side in [150.0, -150.0] {
            let r = side * .pi / 180
            let hx = ux * cos(r) - uy * sin(r), hy = ux * sin(r) + uy * cos(r)
            path.move(to: tip); path.addLine(to: CGPoint(x: tip.x + hx * head, y: tip.y + hy * head))
        }
        context.saveGState()
        context.setLineCap(.round)
        context.setLineJoin(.round)
        context.addPath(path)
        context.setStrokeColor(UIColor(white: 1, alpha: 0.4).cgColor)
        context.setLineWidth(cellUnits * 0.11)
        context.strokePath()
        context.addPath(path)
        context.setStrokeColor(UIColor(red: 0.19, green: 0.19, blue: 0.19, alpha: 0.45).cgColor)
        context.setLineWidth(cellUnits * 0.06)
        context.strokePath()
        context.restoreGState()
    }
}

/// Keeps the coverage overlay on the map, directly below the BTRX overlay.
@MainActor
final class MapCoverageMapAttachment {
    let overlay = MapCoverageOverlay()
    private(set) weak var renderer: MapCoverageOverlayRenderer?
    private var shownRevision = -1

    func makeRenderer() -> MKOverlayRenderer {
        let r = MapCoverageOverlayRenderer(overlay: overlay)
        renderer = r
        r.cells = MapCoverageRuntime.shared.displayCells()
        return r
    }

    func update(on map: MKMapView, below btrx: MKOverlay) {
        let runtime = MapCoverageRuntime.shared
        let show = runtime.controller.displayVisible && runtime.controller.grid.count > 0
        let present = map.overlays.contains { $0 === overlay }
        if show && !present {
            if map.overlays.contains(where: { $0 === btrx }) {
                map.insertOverlay(overlay, below: btrx)
            } else {
                map.addOverlay(overlay, level: .aboveLabels)
            }
        } else if !show && present {
            map.removeOverlay(overlay)
        }
        // Never remove and re-add the coverage overlay to reorder it: that made it flash. It is inserted below
        // BTRX when added, and later overlays are inserted below BTRX by the map view.
        if shownRevision != runtime.revision {
            shownRevision = runtime.revision
            if let renderer { renderer.cells = runtime.displayCells(); renderer.setNeedsDisplay() }
        }
    }
}

/// Gear menu → Coverage: toggle, pitch gate, bidirectional setting and Reset with confirmation.
struct MapCoverageSettingsView: View {
    @ObservedObject var runtime = MapCoverageRuntime.shared
    @ObservedObject var caltopoSettings: AppleCaltopoSettings
    @State private var publishing = false
    @State private var publishResult: String?
    @State private var confirmReset = false
    @State private var pitchText = ""
    @State private var actionMessage: String?
    @State private var saveMessage: String?
    @State private var exportedURL: URL?
    @State private var showRestore = false
    @State private var pendingRestore: MapCoverageArchiveEntry?
    /// Reset Coverage (both Visual and IR) vs Reset {mode} coverage (selected mode only).
    @State private var resetAllModes = false
    /// Restore Coverage (all archives, all modes) vs Restore {mode} coverage (archives with the selected mode, that mode only).
    @State private var restoreModeOnly = false

    var body: some View {
        Form {
            Section {
                let _ = runtime.revision
                Picker("Coverage sensor", selection: Binding(get: { runtime.controller.selectedMode },
                                                             set: { runtime.selectMode($0); actionMessage = nil; saveMessage = nil })) {
                    ForEach(CoverageSensorMode.allCases, id: \.self) { m in
                        Text("\(m.displayName) (\(runtime.controller.cellCount(for: m)))").tag(m)
                    }
                }
                .pickerStyle(.segmented)
                .disabled(publishing)
            }
            Section {
                if !runtime.seiAvailable {
                    Text("Coverage needs SEI telemetry from the drone's video stream.").font(.footnote).foregroundStyle(.secondary)
                } else {
                    Text("Status: \(runtime.status ?? "Waiting for drone telemetry")")
                }
            }
            Section("Gimbal pitch gate") {
                Text("Settings (apply to Visual & IR)").font(.footnote.weight(.semibold))
                HStack {
                    Text("Paint at or below")
                    Spacer()
                    TextField("-20", text: $pitchText)
                        .keyboardType(.numbersAndPunctuation)
                        .multilineTextAlignment(.trailing)
                        .frame(width: 70)
                        .onSubmit(commitPitch)
                    Text("°")
                }
                Stepper(value: Binding(get: { runtime.settings.pitchGateDegrees },
                                       set: { runtime.setPitchGate($0); pitchText = Self.format($0) }),
                        in: -90...0, step: 5) {
                    Text("\(Self.format(runtime.settings.pitchGateDegrees))°")
                }
            }
            Section {
                let depth = MapCoverageSettings.clampViewDepth(runtime.settings.viewDepth)
                let depthPct = Int((depth * 100).rounded())
                Stepper(value: Binding(get: { depth },
                                       set: { runtime.setViewDepth(($0 * 20).rounded() / 20) }),
                        in: MapCoverageSettings.minViewDepth...MapCoverageSettings.maxViewDepth,
                        step: MapCoverageSettings.viewDepthStep) {
                    HStack {
                        Text("View Depth")
                        Spacer()
                        Text("\(depthPct)%")
                    }
                }
            } footer: {
                let depthPct = Int((MapCoverageSettings.clampViewDepth(runtime.settings.viewDepth) * 100).rounded())
                Text("Lower \(depthPct)% of camera view is marked as scanned (default 75%).")
            }
            Section {
                let md = MapCoverageSettings.clampMinDwell(runtime.settings.minDwellSeconds)
                Stepper(value: Binding(get: { md },
                                       set: { runtime.setMinDwellSeconds(($0 * 2).rounded() / 2) }),
                        in: MapCoverageSettings.minMinDwellSeconds...MapCoverageSettings.maxMinDwellSeconds,
                        step: MapCoverageSettings.minDwellStepSeconds) {
                    HStack {
                        Text("Min Dwell")
                        Spacer()
                        Text(String(format: "%.1f s", md))
                    }
                }
            } footer: {
                Text(MapCoverageRuntime.minDwellHelperText(runtime.settings.minDwellSeconds))
            }
            Section {
                Toggle("Bidirectional requirement", isOn: Binding(get: { runtime.settings.bidirectional },
                                                                  set: { runtime.setBidirectional($0) }))
            } footer: {
                Text("High-foliage areas: a cell counts as fully searched only after looks from headings 135° or more apart.")
            }
            Section {
                let _ = runtime.revision
                let imperial = DisplayUnits.current == .imperial
                let mode = runtime.controller.selectedMode
                let settings = runtime.settings
                Picker("Target Size", selection: Binding(get: { settings.targetPresetEnum },
                                                        set: { runtime.setTargetPreset($0) })) {
                    ForEach(MapCoverageTargetPreset.allCases, id: \.self) { p in
                        Text(p.displayName).tag(p)
                    }
                }
                .pickerStyle(.segmented)
                if settings.targetPresetEnum == .custom {
                    MapCoverageCustomTargetField(runtime: runtime, mode: mode, imperial: imperial)
                }
                Text("Visual: \(MapCoverageTargetUnits.displayText(settings.requiredPixelsPerFoot, imperial: imperial)) • IR: \(MapCoverageTargetUnits.displayText(settings.requiredIRPixelsPerFoot, imperial: imperial))")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
            } header: {
                Text("Target Size")
            } footer: {
                Text("Pixels per \(DisplayUnits.current == .imperial ? "foot" : "meter") needed to count a cell as searched. Custom applies to the selected \(runtime.controller.selectedMode.displayName) sensor.")
            }
            Section("Archive & Publish") {
                let cells = runtime.controller.grid.count
                let anyCells = CoverageSensorMode.allCases.reduce(0) { $0 + runtime.controller.cellCount(for: $1) }
                let archived = runtime.archiveCount(for: runtime.controller.selectedMode)
                Text(coverageArchiveStatus(
                    visualCells: runtime.controller.cellCount(for: .visual),
                    irCells: runtime.controller.cellCount(for: .ir),
                    unarchived: CoverageSensorMode.allCases.contains {
                        runtime.controller.cellCount(for: $0) > 0 && runtime.controller.hasUnarchivedChanges(for: $0)
                    },
                    snapshots: runtime.listArchives().count
                ))
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                Button("Archive Coverage") {
                    Task {
                        do {
                        let e = try await runtime.archiveNowAsync()
                        saveMessage = runtime.archivedSummary(e) + "."
                        actionMessage = nil
                    } catch {
                        saveMessage = "Archive failed: \(error.localizedDescription)"
                        actionMessage = nil
                    }
                    }
                }
                .disabled(anyCells == 0)
                if let msg = saveMessage {
                    Text(msg)
                        .font(.callout.weight(.semibold))
                        .foregroundStyle(msg.hasPrefix("Archive failed") ? Color.red : Color.primary)
                        .accessibilityIdentifier("coverageSaveResult")
                }
                Button("Export \(runtime.controller.selectedMode.displayName) GeoTIFF…") {
                    Task {
                        do {
                        let req = try await runtime.preparePublishInBackground(mode: runtime.controller.selectedMode)
                        exportedURL = req.geoTiffURL
                        let kb = (req.byteCount + 1023) / 1024
                        actionMessage = "GeoTIFF ready (\(kb) KB, EPSG:3857). Use Share below to export."
                    } catch {
                        actionMessage = "Export failed: \(error.localizedDescription)"
                    }
                    }
                }
                .disabled(cells == 0)
                HStack {
                    Button("Publish \(runtime.controller.selectedMode.displayName) to CalTopo") {
                        publishing = true
                        actionMessage = nil
                        publishResult = nil
                        Task {
                            await runtime.publishNow(settings: caltopoSettings)
                            publishResult = runtime.publishStatus
                            publishing = false
                        }
                    }
                    .disabled((cells == 0 && archived == 0) || publishing)
                    Spacer()
                    if publishing {
                        ProgressView()
                        Text(runtime.publishStatus ?? "Working…").font(.footnote).foregroundStyle(.secondary)
                    }
                }
                .buttonStyle(.borderless)
                // Always shown; enabled only when both Visual and IR have coverage (cells or a saved archive).
                HStack {
                    Button("Publish Both to CalTopo") {
                            publishing = true
                            actionMessage = nil
                            publishResult = nil
                            Task {
                                await runtime.publishBothNow(settings: caltopoSettings)
                                publishResult = runtime.publishStatus
                                publishing = false
                            }
                        }
                        .disabled(!runtime.bothModesAvailable() || publishing)
                        Spacer()
                    }
                    .buttonStyle(.borderless)
                Button("Remove \(runtime.controller.selectedMode.displayName) from CalTopo", role: .destructive) {
                    publishing = true
                    actionMessage = nil
                    publishResult = nil
                    Task {
                        await runtime.removeFromCaltopoNow(settings: caltopoSettings)
                        publishResult = runtime.publishStatus
                        publishing = false
                    }
                }
                .buttonStyle(.borderless)
                .disabled(publishing || caltopoSettings.configuration.liveConfiguration == nil)
                if !publishing, let msg = publishResult {
                    Text(msg).font(.callout.weight(.semibold))
                }
                Button("Restore \(runtime.controller.selectedMode.displayName) coverage…") {
                    restoreModeOnly = true
                    pendingRestore = nil
                    showRestore = true
                }
                Button("Reset \(runtime.controller.selectedMode.displayName) coverage…", role: .destructive) {
                    resetAllModes = false
                    confirmReset = true
                }
                Button("Restore Coverage…") {
                    restoreModeOnly = false
                    pendingRestore = nil
                    showRestore = true
                }
                Button("Reset Coverage…", role: .destructive) {
                    resetAllModes = true
                    confirmReset = true
                }
                if let url = exportedURL {
                    ShareLink(item: url) {
                        Label("Share Coverage GeoTIFF", systemImage: "square.and.arrow.up")
                    }
                }
                if let msg = actionMessage ?? (publishResult == nil ? runtime.archiveSummary : nil) {
                    Text(msg).font(.footnote).foregroundStyle(.secondary)
                }
            }
        }
        .navigationTitle("Coverage")
        .onAppear { pitchText = Self.format(runtime.settings.pitchGateDegrees) }
        .alert(resetAlertTitle, isPresented: $confirmReset) {
            if resetNeedsWarning {
                Button("Archive & Reset") {
                    Task {
                        do {
                            let e = try await runtime.archiveNowAsync()
                            performReset()
                            actionMessage = "Archived \(e.droneDesignator) and reset coverage."
                        } catch {
                            actionMessage = "Archive failed: \(error.localizedDescription). Coverage was not reset."
                        }
                    }
                }
                Button("Discard & Reset", role: .destructive) {
                    performReset()
                    actionMessage = "Coverage reset without saving."
                }
            } else {
                Button("Reset", role: .destructive) { performReset() }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(resetAlertMessage)
        }
        .sheet(isPresented: $showRestore) {
            NavigationStack {
                // Read the archive list when the sheet is shown, not from a snapshot taken by the
                // button: a presented sheet can render with the state captured before the button
                // action's assignment, which showed "No saved coverage" while archives existed.
                let restoreFilter: CoverageSensorMode? = restoreModeOnly ? runtime.controller.selectedMode : nil
                let entries = runtime.listArchives().filter { e in restoreFilter.map { runtime.archiveModes(e).contains($0) } ?? true }
                List {
                    if let pending = pendingRestore {
                        Section {
                            Text("The current \(restoreFilter?.displayName ?? (pending.isBoth ? "Visual + IR" : runtime.archiveMode(pending).displayName)) coverage already has cells. Merge combines \(runtime.archiveLabel(pending)) with it; Replace substitutes it.")
                            Button("Merge") {
                                Task { await doRestore(pending, merge: true) }
                                pendingRestore = nil
                                showRestore = false
                            }
                            if restoreNeedsWarning(pending) {
                                Button("Archive & Replace") {
                                    Task {
                                        do {
                                            runtime.selectMode(runtime.archiveMode(pending))
                                            _ = try await runtime.archiveNowAsync()
                                            await doRestore(pending)
                                        } catch {
                                            actionMessage = "Archive failed: \(error.localizedDescription). Coverage was not replaced."
                                        }
                                    }
                                    pendingRestore = nil
                                    showRestore = false
                                }
                            }
                            Button("Replace", role: .destructive) {
                                Task { await doRestore(pending) }
                                pendingRestore = nil
                                showRestore = false
                            }
                            Button("Cancel", role: .cancel) { pendingRestore = nil }
                        }
                    } else if entries.isEmpty {
                        Text(restoreFilter.map { "No archived \($0.displayName) coverage for this incident." } ?? "No archived coverage for this incident.").foregroundStyle(.secondary)
                    } else {
                        ForEach(entries) { entry in
                            Button(runtime.archiveLabel(entry)) {
                                if runtime.restoreTargetHasCells(entry, modeFilter: restoreFilter) {
                                    pendingRestore = entry
                                } else {
                                    Task { await doRestore(entry) }
                                    showRestore = false
                                }
                            }
                        }
                    }
                }
                .navigationTitle(restoreModeOnly ? "Restore \(runtime.controller.selectedMode.displayName) coverage" : "Restore coverage")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Close") { showRestore = false }
                    }
                }
            }
        }
    }

    private var resetNeedsWarning: Bool {
        if resetAllModes {
            return CoverageSensorMode.allCases.contains {
                runtime.controller.cellCount(for: $0) > 0 && runtime.controller.hasUnarchivedChanges(for: $0)
            }
        }
        return runtime.controller.hasUnarchivedChanges && runtime.controller.grid.count > 0
    }

    private var resetAlertTitle: String {
        if resetNeedsWarning && !resetAllModes { return "Coverage not archived" }
        return resetAllModes ? "Reset Coverage…" : "Reset \(runtime.controller.selectedMode.displayName) coverage…"
    }

    private var resetAlertMessage: String {
        let mode = runtime.controller.selectedMode.displayName
        if resetAllModes {
            return resetNeedsWarning
                ? "Current coverage for this incident has not been archived yet. Resetting will delete Visual and IR coverage from the map."
                : "This will delete all recorded Visual and IR coverage for this incident. Archived coverage can still be restored."
        }
        return resetNeedsWarning
            ? "The current \(mode) coverage for this incident has not been archived yet. Resetting will delete it from the map."
            : "This will delete all recorded \(mode) coverage for this incident. Archived coverage can still be restored."
    }

    private func performReset() {
        if resetAllModes { runtime.resetAll() } else { runtime.reset() }
    }

    /// Restore replaces the archive's own mode, so warn only when that mode has unsaved coverage.
    private func restoreNeedsWarning(_ entry: MapCoverageArchiveEntry) -> Bool {
        let filter: CoverageSensorMode? = restoreModeOnly ? runtime.controller.selectedMode : nil
        return runtime.archiveModes(entry).filter { filter == nil || $0 == filter }.contains { m in
            runtime.controller.hasUnarchivedChanges(for: m) && runtime.controller.cellCount(for: m) > 0
        }
    }

    private func doRestore(_ entry: MapCoverageArchiveEntry, merge: Bool = false) async {
        do {
            try await runtime.restoreNowAsync(entry, merge: merge, modeFilter: restoreModeOnly ? runtime.controller.selectedMode : nil)
            actionMessage = merge ? "Merged \(runtime.archiveLabel(entry))." : "Restored \(runtime.archiveLabel(entry))."
        } catch {
            actionMessage = "Restore failed: \(error.localizedDescription)"
        }
    }

    private func commitPitch() {
        if let v = Double(pitchText.trimmingCharacters(in: .whitespaces)) { runtime.setPitchGate(v) }
        pitchText = Self.format(runtime.settings.pitchGateDegrees)
    }


    static func format(_ v: Double) -> String {
        v == v.rounded() ? String(Int(v)) : String(format: "%.1f", v)
    }
}

/// Compact status pill shown on the map while coverage is enabled.
struct MapCoverageStatusPill: View {
    @ObservedObject var runtime = MapCoverageRuntime.shared

    var body: some View {
        if runtime.controller.displayVisible, let status = runtime.status {
            Text("Coverage: \(status)")
                .font(.footnote.weight(.semibold))
                .foregroundStyle(.white)
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .background(Color.black.opacity(0.7), in: Capsule())
                .allowsHitTesting(false)
                .accessibilityLabel("Coverage status: \(status)")
        }
    }
}


/// Free-form Custom Target Size for the selected sensor mode, typed in preferred units.
private struct MapCoverageCustomTargetField: View {
    let runtime: MapCoverageRuntime
    let mode: CoverageSensorMode
    let imperial: Bool
    @State private var text = ""

    private var currentPxPerFoot: Double {
        mode == .ir ? runtime.settings.requiredIRPixelsPerFoot : runtime.settings.requiredPixelsPerFoot
    }

    var body: some View {
        HStack {
            Text("Custom \(mode.displayName) target")
            Spacer()
            TextField("Target", text: $text)
                .keyboardType(.decimalPad)
                .multilineTextAlignment(.trailing)
                .frame(width: 80)
                .onChange(of: text) { _, newValue in
                    let cleaned = newValue.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: ",", with: ".")
                    if let v = Double(cleaned), v.isFinite, v > 0 {
                        let ppf = MapCoverageTargetUnits.toPxPerFoot(v, imperial: imperial)
                        if abs(ppf - currentPxPerFoot) > 1e-9 { runtime.setCustomTarget(mode, pxPerFoot: ppf) }
                    }
                }
            Text(imperial ? "px/ft" : "px/m")
                .foregroundStyle(.secondary)
        }
        .onAppear { text = String(Int(MapCoverageTargetUnits.display(currentPxPerFoot, imperial: imperial))) }
        .onChange(of: mode) { _, _ in text = String(Int(MapCoverageTargetUnits.display(currentPxPerFoot, imperial: imperial))) }
    }
}

extension MapCoverageRuntime {
    /// Helper text under the Min Dwell knob.
    static func minDwellHelperText(_ minDwellSeconds: Double) -> String {
        let md = MapCoverageSettings.clampMinDwell(minDwellSeconds)
        return String(format: "Full credit at %.1f s; darker green up to %.1f s (<0.2 s not scored).", md, 2 * md)
    }
}
