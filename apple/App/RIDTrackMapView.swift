import AVKit
import Combine
import CryptoKit
import MapKit
import R2CAppleRadios
import R2CCore
import SwiftUI
import UIKit

private let unresolvedAppleMapRegion = MKCoordinateRegion(
    center: CLLocationCoordinate2D(latitude: 0, longitude: 0),
    span: MKCoordinateSpan(latitudeDelta: 160, longitudeDelta: 360)
)

private struct ArtifactZoomRequest: Equatable {
    let id = UUID()
    let title: String
    let coordinates: [MapCoordinate]
}

private struct ArtifactInspection: Identifiable {
    let id = UUID()
    let title: String
    let description: String?
    var notice: OperationalNotam? = nil
}

private struct ClueSelectionCandidates: Identifiable {
    let id = UUID()
    let clueIDs: [UUID]
}

private struct ClueSelectionDialogModifier: ViewModifier {
    @Binding var selection: ClueSelectionCandidates?
    let clues: [OperationalClueRecord]
    let onSelect: (UUID) -> Void

    func body(content: Content) -> some View {
        content.confirmationDialog(
            "Select Clue",
            isPresented: Binding(
                get: { selection != nil },
                set: { if !$0 { selection = nil } }
            ),
            titleVisibility: .visible
        ) {
            if let selection {
                ForEach(selection.clueIDs, id: \.self) { clueID in
                    if let clue = clues.first(where: { $0.id == clueID }) {
                        Button(clue.title.isEmpty ? "Clue" : clue.title) {
                            onSelect(clueID)
                        }
                    }
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("More than one clue is at this map location.")
        }
    }
}

enum AppleOperationalStatusChipTone {
    case accent
    case danger
    case caution
    case normal
    case neutral

    var backgroundColor: Color {
        switch self {
        case .accent: Color.accentColor
        case .danger: Color(red: 0.827, green: 0.184, blue: 0.184)
        case .caution: Color(red: 0.961, green: 0.486, blue: 0)
        case .normal: Color(red: 0.180, green: 0.490, blue: 0.196)
        case .neutral: Color.secondary.opacity(0.18)
        }
    }

    var foregroundColor: Color {
        self == .neutral ? .primary : .white
    }
}

struct AppleOperationalStatusChipLabel: View {
    @AppStorage(DisplayUnits.storageKey) private var displayUnitsPreference = DisplayUnits.imperial.rawValue
    let title: String
    let tone: AppleOperationalStatusChipTone

    var body: some View {
        Text(title)
            .fontWeight(.medium)
            .foregroundStyle(tone.foregroundColor)
            .lineLimit(1)
            .fixedSize(horizontal: true, vertical: false)
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
            .background(
                tone.backgroundColor,
                in: RoundedRectangle(cornerRadius: 8, style: .continuous)
            )
            .overlay {
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .stroke(
                        tone == .neutral ? Color.secondary.opacity(0.35) : Color.clear,
                        lineWidth: 1
                    )
            }
    }
}

struct PendingClueUploadsSheet: View {
    let rows: [PendingClueUploadRow]
    let actionFeedback: String?
    let onRetryNow: () -> Void
    let onUploadAsNewMarker: (UUID) -> Void
    let onDiscard: (UUID) -> Void
    let onClose: () -> Void
    @State private var confirmDiscardID: UUID?

    var body: some View {
        NavigationStack {
            List {
                if let actionFeedback, !actionFeedback.isEmpty {
                    Section {
                        Text(actionFeedback)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                    }
                }
                Section {
                    ForEach(rows) { row in
                        VStack(alignment: .leading, spacing: 6) {
                            HStack(alignment: .firstTextBaseline, spacing: 8) {
                                Text(row.title)
                                    .font(.headline)
                                if row.photoMissing {
                                    Text("Photo missing")
                                        .font(.caption.weight(.semibold))
                                        .padding(.horizontal, 8)
                                        .padding(.vertical, 2)
                                        .background(Color.orange.opacity(0.2))
                                        .foregroundStyle(.orange)
                                        .clipShape(Capsule())
                                        .accessibilityLabel("Photo missing")
                                }
                            }
                            Text(row.designator.isEmpty ? "Captured \(row.capturedAt.formatted(date: .abbreviated, time: .shortened))" : "\(row.designator) · \(row.capturedAt.formatted(date: .abbreviated, time: .shortened))")
                                .font(.subheadline)
                                .foregroundStyle(.secondary)
                            Text("Map \(row.mapName.isEmpty ? row.mapID : "\(row.mapName) (\(row.mapID))")")
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                            Text("Credential \(row.credentialProfile)")
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                            Text("Attempts \(row.uploadAttempts) · \(row.lastErrorPlain)")
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                            HStack(spacing: 12) {
                                Button(row.photoMissing ? "Upload as new marker (marker only)" : "Upload as new marker") {
                                    onUploadAsNewMarker(row.id)
                                }
                                .font(.footnote)
                                Button("Discard", role: .destructive) {
                                    confirmDiscardID = row.id
                                }
                                .font(.footnote)
                            }
                        }
                        .padding(.vertical, 2)
                    }
                } footer: {
                    Text("Clue Submit still uploads immediately. Retry wakes pending uploads without waiting for the next automatic attempt. Discard permanently deletes the local clue.")
                }
            }
            .navigationTitle(rows.count == 1 ? "1 clue pending" : "\(rows.count) clues pending")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close", action: onClose)
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Retry now", action: onRetryNow)
                }
            }
            .confirmationDialog(
                "Permanently discard this clue?",
                isPresented: Binding(
                    get: { confirmDiscardID != nil },
                    set: { if !$0 { confirmDiscardID = nil } }
                ),
                titleVisibility: .visible
            ) {
                Button("Discard", role: .destructive) {
                    if let id = confirmDiscardID {
                        onDiscard(id)
                    }
                    confirmDiscardID = nil
                }
                Button("Cancel", role: .cancel) {
                    confirmDiscardID = nil
                }
            } message: {
                Text("This permanently deletes the photo and clue details from this device. It cannot be undone.")
            }
        }
    }
}

@MainActor
final class AppleMapViewportMemory: ObservableObject {
    var streamFocusArrival = OperationalStreamFocusArrival()
    // Owned by ContentView so navigation cannot discard the operator's view.
    @Published var operatorAdjustedViewport = false
    @Published var inspectionRemoteID: String?
    /// Stays set until the inspector / pilot-settings sheet is closed, unlike
    /// [inspectionRemoteID] which is a one-shot request (Ken, Nov 25).
    @Published var inspectionSessionRemoteID: String?
    var hasCenteredOnLocation = false
    var region = unresolvedAppleMapRegion
    var visibleMapRect: MKMapRect?
    var hasOperationalViewport = false
}

@MainActor
private final class ApplePilotDisplayStore: ObservableObject {
    @Published private(set) var revision = 0
    private let defaults = UserDefaults.standard

    func cameraFootprintEnabled(for remoteID: String) -> Bool {
        _ = revision
        guard let key = cameraFootprintPreferenceKey(remoteID) else { return false }
        return defaults.bool(forKey: "camera-footprint.drone." + key)
    }
    func setCameraFootprintEnabled(_ enabled: Bool, for remoteID: String) {
        guard let key = cameraFootprintPreferenceKey(remoteID) else { return }
        defaults.set(enabled, forKey: "camera-footprint.drone." + key)
        revision += 1
    }

    func preference(for pilotCallsign: String?) -> PilotDisplayPreference {
        guard let pilotKey = PilotDisplayPreference.normalizePilotCallsign(pilotCallsign) else {
            return PilotDisplayPreference()
        }
        let key = storageKey(pilotKey)
        return PilotDisplayPreference(
            activeTrackColor: defaults.string(forKey: key + ".active") ?? defaultActiveTrackColor,
            archiveTrackColor: defaults.string(forKey: key + ".archive") ?? defaultArchiveTrackColor,
            bearingEnabled: defaults.bool(forKey: key + ".bearing"),
            bearingColor: defaults.string(forKey: key + ".bearingColor")
        )
    }

    func save(_ preference: PilotDisplayPreference, for pilotCallsign: String) {
        guard let pilotKey = PilotDisplayPreference.normalizePilotCallsign(pilotCallsign) else { return }
        let sanitized = PilotDisplayPreference(
            activeTrackColor: preference.activeTrackColor,
            archiveTrackColor: preference.archiveTrackColor,
            bearingEnabled: preference.bearingEnabled,
            bearingColor: preference.bearingColor
        )
        let key = storageKey(pilotKey)
        defaults.set(sanitized.activeTrackColor, forKey: key + ".active")
        defaults.set(sanitized.archiveTrackColor, forKey: key + ".archive")
        defaults.set(sanitized.bearingEnabled, forKey: key + ".bearing")
        defaults.set(sanitized.bearingColor, forKey: key + ".bearingColor")
        revision += 1
    }

    func reset(_ pilotCallsign: String) {
        guard let pilotKey = PilotDisplayPreference.normalizePilotCallsign(pilotCallsign) else { return }
        let key = storageKey(pilotKey)
        defaults.removeObject(forKey: key + ".active")
        defaults.removeObject(forKey: key + ".archive")
        defaults.removeObject(forKey: key + ".bearing")
        defaults.removeObject(forKey: key + ".bearingColor")
        revision += 1
    }

    private func storageKey(_ pilotKey: String) -> String {
        let safe = pilotKey.unicodeScalars.filter {
            CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "-_")).contains($0)
        }.map(String.init).joined()
        return "map.pilotDisplay.\(safe.isEmpty ? "pilot" : safe)"
    }
}

@MainActor
private final class AppleMapArtifactModel: ObservableObject {
    @Published private(set) var snapshot = CaltopoArtifactSnapshot()
    @Published private(set) var status = "Map artifacts not configured"
    @Published private(set) var isRefreshing = false
    @Published private(set) var visibilityReady = true
    @Published var hiddenFolderIDs: Set<String> = []
    @Published var hiddenItemIDs: Set<String> = []
    @Published private(set) var zoomRequest: ArtifactZoomRequest?

    private var refreshTask: Task<Void, Never>?
    private var configurationFingerprint = ""
    private var configuredMapID = ""
    private var configuredVisibilityScope: MapFolderVisibilityScope?
    private var configuredSource: AppleCaltopoConfiguration?
    private var visibilityInitialized = false
    private var folderVisibilityOverrides: [String: Bool] = [:]
    private var persistedHiddenFolderIDs: Set<String> = []
    private var persistedHiddenItemIDs: Set<String> = []
    private var lastPollAtByMapID: [String: Date] = [:]
    private var featureStore = CaltopoArtifactFeatureStore()
    private var lastSuccessfulCursorMilliseconds: Int64 = 0
    private var fullReloadRequested = false
    private var foregroundActive = false

    private static let minimumPollInterval: TimeInterval = 20
    private static let foregroundPollInterval: Duration = .seconds(20)
    private static let backgroundPollInterval: Duration = .seconds(20)
    private static let visibilityPreferences = MapFolderVisibilityPreferences(
        onWriteFailure: { AppleLog.error("Map", "Could not save Map Folders settings: \($0)") })

    var visibleSnapshot: CaltopoArtifactSnapshot {
        snapshot.hiding(folderIDs: hiddenFolderIDs, itemIDs: hiddenItemIDs)
    }

    func mappingMission(for item: CaltopoArtifactItem, launchLocation: CLLocation?) throws -> MappingMission {
        guard let feature = featureStore.featuresByID[item.id] else {
            throw MappingMission.Failure("Refresh the incident map to load the original assignment boundary before export.")
        }
        let fix = launchLocation.flatMap { location -> MappingLaunchLocation? in
            guard location.horizontalAccuracy >= 0, location.horizontalAccuracy <= 100,
                  abs(location.timestamp.timeIntervalSinceNow) <= 30 else { return nil }
            return MappingLaunchLocation(latitude:location.coordinate.latitude,longitude:location.coordinate.longitude,
                horizontalAccuracyMeters:location.horizontalAccuracy,capturedAt:ISO8601DateFormatter().string(from:location.timestamp))
        }
        return try MappingMission(feature:feature,incidentID:configuredMapID,launchLocation:fix)
    }

    func configure(_ configuration: AppleCaltopoConfiguration) {
        let fingerprint = [
            String(configuration.enabled),
            configuration.personalSessionID?.uuidString ?? "",
            configuration.personalAccountID,
            configuration.domainAndPort,
            configuration.mapID,
            configuration.credentialID,
            String(configuration.credentialSecret.hashValue),
        ].joined(separator: "|")
        guard fingerprint != configurationFingerprint else { return }
        let scope = configuration.mapID.isEmpty ? nil : MapFolderVisibilityScope(
            domainAndPort: configuration.domainAndPort, mapID: configuration.mapID)
        let mapSessionChanged = configuredVisibilityScope != scope
        Self.visibilityPreferences.prepareLegacyMigration(domainAndPort: configuration.domainAndPort)
        configurationFingerprint = fingerprint
        configuredMapID = configuration.mapID
        BtrxSearcherHub.noteMapId(configuration.mapID)
        configuredVisibilityScope = scope
        configuredSource = configuration
        refreshTask?.cancel()
        if mapSessionChanged {
            visibilityReady = scope == nil
            persistedHiddenFolderIDs = []
            persistedHiddenItemIDs = []
            folderVisibilityOverrides = [:]
            hiddenFolderIDs = []
            hiddenItemIDs = []
            snapshot = CaltopoArtifactSnapshot()
            featureStore = CaltopoArtifactFeatureStore()
            BtrxSearcherHub.clear?()
            lastSuccessfulCursorMilliseconds = 0
            fullReloadRequested = false
        }
        visibilityInitialized = false
        guard let live = configuration.liveConfiguration
        else {
            snapshot = CaltopoArtifactSnapshot()
            status = "Map artifacts not configured"
            return
        }
        refreshTask = Task { [weak self] in
            guard let self else { return }
            if !visibilityReady, let scope {
                do {
                    let persisted = try await Self.visibilityPreferences.load(scope)
                    guard !Task.isCancelled, configurationFingerprint == fingerprint else { return }
                    persistedHiddenFolderIDs = persisted.hiddenFolderIDs
                    persistedHiddenItemIDs = persisted.hiddenItemIDs
                    folderVisibilityOverrides = persisted.folderVisibilityOverrides
                    hiddenFolderIDs = persistedHiddenFolderIDs
                    hiddenItemIDs = persistedHiddenItemIDs
                    visibilityReady = true
                } catch {
                    guard !Task.isCancelled, configurationFingerprint == fingerprint else { return }
                    status = "Could not restore Map Folders settings: \(error.localizedDescription)"
                    AppleLog.error("Map", status)
                    return
                }
            }
            let cached = await Task.detached(priority: .userInitiated) {
                Self.loadCachedSnapshot(mapID: configuration.mapID)
            }.value
            guard !Task.isCancelled, configurationFingerprint == fingerprint else { return }
            if let cached {
                snapshot = cached
                initializeVisibility(fallbackFolders: cached.folders)
                status = "Cached: \(cached.points.count) markers, \(cached.lines.count) lines, \(cached.polygons.count) areas"
            } else {
                initializeVisibility(fallbackFolders: [])
            }
            do {
                let client = try CaltopoLiveClient(configuration: live)
                while !Task.isCancelled {
                    await self.refresh(using: client)
                    let interval = self.foregroundActive
                        ? Self.foregroundPollInterval
                        : Self.backgroundPollInterval
                    try? await Task.sleep(for: interval)
                }
            } catch {
                status = "Map artifacts: \(error.localizedDescription)"
            }
        }
    }

    func refresh(_ configuration: AppleCaltopoConfiguration) {
        AppleLog.info("Map", "Manual CalTopo artifact reload requested map=\(configuration.mapID)")
        // Operator-requested reloads are immediate. The minimum interval only
        // protects the automatic poller from unnecessary requests.
        fullReloadRequested = true
        lastPollAtByMapID[configuration.mapID] = nil
        configurationFingerprint = ""
        configure(configuration)
    }

    func setForegroundActive(_ active: Bool) {
        guard foregroundActive != active else { return }
        foregroundActive = active
        guard active, let configuredSource else { return }
        // Resume promptly while retaining the automatic polling rate limit.
        configurationFingerprint = ""
        configure(configuredSource)
    }

    func toggleFolder(_ folder: CaltopoArtifactFolder) {
        guard visibilityReady else { return }
        if isFolderEffectivelyVisible(folder) {
            hiddenFolderIDs.insert(folder.id)
            folderVisibilityOverrides[folder.id] = false
            persistedHiddenFolderIDs.insert(folder.id)
        } else {
            unhideFolderAndAncestors(folder.id, recordOperatorOverride: true)
        }
        persistVisibility()
    }

    func toggleItem(_ item: CaltopoArtifactItem) {
        guard visibilityReady else { return }
        if isItemEffectivelyVisible(item) {
            hiddenItemIDs.insert(item.id)
            persistedHiddenItemIDs.insert(item.id)
        } else {
            hiddenItemIDs.remove(item.id)
            persistedHiddenItemIDs.remove(item.id)
            unhideFolderAndAncestors(item.folderID, recordOperatorOverride: true)
        }
        persistVisibility()
    }

    func setItems(_ items: [CaltopoArtifactItem], visible: Bool) {
        guard visibilityReady else { return }
        let ids = Set(items.map(\.id))
        if visible {
            hiddenItemIDs.subtract(ids)
            persistedHiddenItemIDs.subtract(ids)
            if let folderID = items.first?.folderID {
                unhideFolderAndAncestors(folderID, recordOperatorOverride: true)
            }
        }
        else {
            hiddenItemIDs.formUnion(ids)
            persistedHiddenItemIDs.formUnion(ids)
        }
        persistVisibility()
    }

    func requestSurfacePeak(_ peak: OperationalSurfacePackage.Peak) {
        zoomRequest = ArtifactZoomRequest(title:"Mapped surface high point",coordinates:[MapCoordinate(latitude:peak.latitude,longitude:peak.longitude)])
    }

    func requestZoom(to item: CaltopoArtifactItem) {
        let coordinates = snapshot.coordinates(forItemID: item.id)
        guard !coordinates.isEmpty else { return }
        zoomRequest = ArtifactZoomRequest(title: item.title, coordinates: coordinates)
    }

    func isFolderEffectivelyVisible(_ folder: CaltopoArtifactFolder) -> Bool {
        var current: CaltopoArtifactFolder? = folder
        var visited: Set<String> = []
        while let value = current, visited.insert(value.id).inserted {
            if hiddenFolderIDs.contains(value.id) { return false }
            current = value.parentID.flatMap { parentID in snapshot.folders.first { $0.id == parentID } }
        }
        return true
    }

    func isItemEffectivelyVisible(_ item: CaltopoArtifactItem) -> Bool {
        guard !hiddenItemIDs.contains(item.id),
              let folder = snapshot.folders.first(where: { $0.id == item.folderID })
        else { return false }
        return isFolderEffectivelyVisible(folder)
    }

    private func unhideFolderAndAncestors(_ folderID: String, recordOperatorOverride: Bool = false) {
        var currentID: String? = folderID
        var visited: Set<String> = []
        while let id = currentID, visited.insert(id).inserted {
            hiddenFolderIDs.remove(id)
            if recordOperatorOverride {
                folderVisibilityOverrides[id] = true
                persistedHiddenFolderIDs.remove(id)
            }
            currentID = snapshot.folders.first { $0.id == id }?.parentID
        }
    }

    private func refresh(using client: CaltopoLiveClient) async {
        let mapID = configuredMapID
        if let lastPollAt = lastPollAtByMapID[mapID] {
            let remaining = Self.minimumPollInterval - Date().timeIntervalSince(lastPollAt)
            if remaining > 0 {
                status = "CalTopo refresh available in \(Int(remaining.rounded(.up)))s"
                do {
                    try await Task.sleep(for: .milliseconds(Int(remaining * 1_000)))
                } catch {
                    return
                }
            }
        }
        guard !Task.isCancelled, mapID == configuredMapID else { return }
        let requestStartedAt = Date()
        lastPollAtByMapID[mapID] = requestStartedAt
        isRefreshing = true
        defer { isRefreshing = false }
        status = "Refreshing CalTopo artifacts…"
        do {
            let fullReconciliation = CaltopoArtifactSyncPolicy.fullRefreshRequired(
                lastSuccessfulCursorMilliseconds: lastSuccessfulCursorMilliseconds,
                manualReload: fullReloadRequested)
            let changes = try await client.fetchMapArtifactChanges(
                sinceMilliseconds: fullReconciliation ? 0 : lastSuccessfulCursorMilliseconds,
                now: requestStartedAt,
                forceFullRead: fullReloadRequested
            )
            let previousStore = featureStore
            let (updatedStore, value) = try await Task.detached(priority: .userInitiated) {
                var updatedStore = previousStore
                updatedStore.apply(changes, replacing: fullReconciliation)
                let nowMs = Int64(requestStartedAt.timeIntervalSince1970 * 1_000)
                if fullReconciliation {
                    BtrxSearcherHub.apply?(updatedStore.featuresByID, [], true, nowMs)
                } else {
                    BtrxSearcherHub.apply?(changes.featuresByID, Array(changes.deletedFeatureIDs), false, nowMs)
                }
                return (updatedStore, try updatedStore.snapshot())
            }.value
            guard !Task.isCancelled, mapID == configuredMapID else { return }
            featureStore = updatedStore
            snapshot = value
            lastSuccessfulCursorMilliseconds = max(
                lastSuccessfulCursorMilliseconds,
                changes.serverTimestampMilliseconds ?? Int64(requestStartedAt.timeIntervalSince1970 * 1_000)
            )
            if fullReconciliation { fullReloadRequested = false }
            let serverHiddenFolders = Set(value.folders.filter { !$0.initiallyVisible }.map(\.id))
            if !visibilityInitialized {
                visibilityInitialized = true
            }
            // Match Android: folders hidden by CalTopo (notably the dated
            // completed-track archive) stay hidden after reconnects, while
            // local hides of otherwise-visible folders are preserved.
            hiddenFolderIDs = CaltopoArtifactVisibilityPolicy.hiddenFolderIDs(
                localHidden: hiddenFolderIDs,
                defaultHidden: serverHiddenFolders,
                operatorVisibilityOverrides: folderVisibilityOverrides
            )
            status = "\(value.points.count) markers, \(value.lines.count) lines, \(value.polygons.count) areas"
            await Task.detached(priority: .utility) {
                Self.saveCachedSnapshot(value, mapID: mapID)
            }.value
            AppleLog.info(
                "Map",
                "CalTopo artifact refresh mode=\(fullReconciliation ? "full" : "delta") " +
                    "received=\(changes.receivedFeatureCount) features=\(value.totalFeatureCount) " +
                    "ignoredTracks=\(value.ignoredTrackCount) \(status)"
            )
        } catch {
            status = "Map artifact refresh failed: \(error.localizedDescription)"
            AppleLog.error("Map", status)
        }
    }

    private nonisolated static func cacheURL(mapID: String) -> URL {
        let root = (FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory)
            .appendingPathComponent("RID2Caltopo/MapArtifacts", isDirectory: true)
        let safeMapID = mapID.filter { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") }
        return root.appendingPathComponent("\(safeMapID.isEmpty ? "map" : safeMapID).json")
    }

    private func initializeVisibility(fallbackFolders: [CaltopoArtifactFolder]) {
        let defaultHiddenFolderIDs = Set(fallbackFolders.filter { !$0.initiallyVisible }.map(\.id))
        hiddenFolderIDs = persistedHiddenFolderIDs.union(defaultHiddenFolderIDs)
        hiddenItemIDs = persistedHiddenItemIDs
        visibilityInitialized = !fallbackFolders.isEmpty
        hiddenFolderIDs = CaltopoArtifactVisibilityPolicy.hiddenFolderIDs(
            localHidden: hiddenFolderIDs,
            defaultHidden: [],
            operatorVisibilityOverrides: folderVisibilityOverrides
        )
    }

    private func persistVisibility() {
        guard visibilityReady, let scope = configuredVisibilityScope else { return }
        persistedHiddenFolderIDs = hiddenFolderIDs
        persistedHiddenItemIDs = hiddenItemIDs
        // Swift collections are copy-on-write: preparation and encoding remain on the worker.
        Self.visibilityPreferences.save(MapFolderVisibilitySelection(
            hiddenFolderIDs: persistedHiddenFolderIDs,
            hiddenItemIDs: persistedHiddenItemIDs,
            folderVisibilityOverrides: folderVisibilityOverrides), for: scope)
    }

    private nonisolated static func loadCachedSnapshot(mapID: String) -> CaltopoArtifactSnapshot? {
        guard let data = try? Data(contentsOf: cacheURL(mapID: mapID)) else { return nil }
        return try? JSONDecoder().decode(CaltopoArtifactSnapshot.self, from: data)
    }

    private nonisolated static func saveCachedSnapshot(_ snapshot: CaltopoArtifactSnapshot, mapID: String) {
        let destination = cacheURL(mapID: mapID)
        do {
            try FileManager.default.createDirectory(at: destination.deletingLastPathComponent(), withIntermediateDirectories: true)
            try JSONEncoder().encode(snapshot).write(to: destination, options: .atomic)
        } catch {
            AppleLog.warning("Map", "Artifact cache write failed: \(error.localizedDescription)")
        }
    }
}

private struct CalTopoArtifactRefreshLifecycleModifier: ViewModifier {
    @Environment(\.scenePhase) private var scenePhase
    @ObservedObject var artifacts: AppleMapArtifactModel
    @State private var isVisible = false

    func body(content: Content) -> some View {
        content
            .onChange(of: scenePhase) { _, phase in
                artifacts.setForegroundActive(isVisible && phase == .active)
            }
            .onAppear {
                isVisible = true
                artifacts.setForegroundActive(scenePhase == .active)
            }
            .onDisappear {
                isVisible = false
                artifacts.setForegroundActive(false)
            }
    }
}

/// Publishes mapShows so the live view can mount Nearby Signals without watching the primary window.
private struct BtrxMapShowsWatch: View {
    @ObservedObject var center: BtrxDeskPodCenter
    var onShows: (Bool) -> Void

    var body: some View {
        let shown = BtrxTelemetryRoute.mapShows(
            bearingOn: center.bearingOn, window: center.telemetryWindow,
            deskPodReady: center.mapStatus?.active == true)
        Color.clear
            .frame(width: 0, height: 0)
            .accessibilityHidden(true)
            .onChange(of: shown, initial: true) { _, value in onShows(value) }
    }
}

/// Clue prefill held while Submit runs or the ignored-flight question is open. Not persisted.
private struct BtrxClueBox {
    var aircraftID: String
    var title: String
    var body: String
    var lat: Double
    var lon: Double
    var ringM: Double
    /// Raw ±2σ. The CalTopo ring uses this; `ringM` is the clamped in-session ring.
    var plusMinus2sM: Float
    /// Map-label name (`labelName`) captured at submit. The ring title uses this, not the dialog name.
    var mapLabel: String
    var captured = Date()
}

/// In-session accuracy rings for BTRX clues. Cleared when the process ends. Not uploaded.
/// The lock covers every read and write, so the shared instance is safe to use from the map draw.
final class BtrxClueRings: @unchecked Sendable {
    static let shared = BtrxClueRings()
    private let lock = NSLock()
    private var items: [(lat: Double, lon: Double, radiusM: Double)] = []

    func add(lat: Double, lon: Double, radiusM: Double) {
        guard lat.isFinite, lon.isFinite, radiusM.isFinite, radiusM > 0 else { return }
        lock.lock()
        items.append((lat, lon, radiusM))
        lock.unlock()
    }

    func snapshot() -> [(lat: Double, lon: Double, radiusM: Double)] {
        lock.lock()
        defer { lock.unlock() }
        return items
    }
}

/// Dark card JPEG for a BTRX clue. No map tiles and no coordinates.
private func btrxClueJPEG(title: String, body: String) -> Data {
    let renderer = UIGraphicsImageRenderer(size: CGSize(width: 640, height: 360))
    let image = renderer.image { context in
        UIColor(white: 0.11, alpha: 1).setFill()
        context.fill(CGRect(x: 0, y: 0, width: 640, height: 360))
        let titleAttrs: [NSAttributedString.Key: Any] = [
            .font: UIFont.boldSystemFont(ofSize: 28),
            .foregroundColor: UIColor.white,
        ]
        let shownTitle = title.count > 48 ? String(title.prefix(47)) + "…" : title
        (shownTitle as NSString).draw(in: CGRect(x: 24, y: 20, width: 592, height: 40), withAttributes: titleAttrs)
        let bodyAttrs: [NSAttributedString.Key: Any] = [
            .font: UIFont.systemFont(ofSize: 18),
            .foregroundColor: UIColor.white,
        ]
        (body as NSString).draw(in: CGRect(x: 24, y: 72, width: 592, height: 260), withAttributes: bodyAttrs)
    }
    return image.jpegData(compressionQuality: 0.9) ?? Data()
}

struct RIDTrackMapView: View {
    @AppStorage(DisplayUnits.storageKey) private var displayUnitsPreference = DisplayUnits.imperial.rawValue
    private static let splitDividerTouchThickness: CGFloat = 88
    nonisolated private static let mapVideoSpace = "r2c.mapVideoLayout"
    private static let splitDividerTouchLength: CGFloat = 96

    @ObservedObject var model: RIDTrackViewModel
    @ObservedObject var locationProvider: AppleLocationProvider
    @ObservedObject var caltopoSettings: AppleCaltopoSettings

    // Observe the shared settings so retained navigation destinations stay current.
    private var caltopoConfiguration: AppleCaltopoConfiguration {
        caltopoSettings.configuration
    }
    @ObservedObject var streamRegistry: AppleStreamRegistry
    @ObservedObject var mediaServer: MediaMTXViewModel
    @ObservedObject var videoModel: AppleVideoFrameSource
    @ObservedObject var clueStore: AppleClueStore
    @ObservedObject var identityStore: AppleDroneConfirmationStore
    @ObservedObject var orgSettings: AppleOrgConfigSettings
    @ObservedObject var notams: AppleNotamCenter
    @ObservedObject var proximityAlerts: AppleProximityAlertCenter
    @ObservedObject private var alertBell = AppleAlertBellCenter.shared
    @ObservedObject var peerCoordinator: AppleTrackerCoordinator
    @ObservedObject private var airspace = AppleAirspaceCenter.shared
    @ObservedObject private var landRestrictions = AppleLandRestrictionCenter.shared
    let streamURL: URL?
    let bridgeSignalStrengthDbm: Int?
    @Binding var automaticStreamPairingAircraftID: String?
    @Environment(\.dismiss) private var dismissLiveView
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    /// BTRX bearing layer (not observed here: the map follows its snapshot directly).
    @Environment(\.btrxDeskPod) private var btrxCenter
    @State private var btrxPanel: BtrxBearingPanelRequest?
    /// Ellipse or make/model label tap: the bearing-layer source key. Nil = closed.
    @State private var btrxSourceAction: UInt64?
    /// Clue built from a label tap, held while the ignored-flight question is open.
    @State private var btrxClueBox: BtrxClueBox?
    @State private var btrxIgnoredAsk = false
    @State private var btrxIgnoredReview: ClueDroneConfirmationRequest?
    /// Query Details feedback: in flight, a gate reason, or the TLV 0x10 result.
    @State private var btrxQueryNotice: String?
    /// A Query Details request is waiting for the Drone Pod. Shows the spinner HUD and disables the button.
    @State private var btrxQueryInFlight = false
    private var btrxActionSource: BtrxBearingSource? {
        guard let key = btrxSourceAction else { return nil }
        return btrxCenter?.bearingSnapshot?.sources.first { $0.key == key && !$0.superseded }
    }
    private var btrxActionLines: [String] {
        guard let src = btrxActionSource else { return [] }
        let reports = max(src.reportsUsed, src.reportsIn, 1)
        let nowUs = btrxCenter?.bearingSnapshot?.tUs ?? src.lastHeardUs
        let snap = btrxCenter?.bearingSnapshot
        let info = snap.flatMap { btrxCenter?.bearing.deviceInfoFor(source: src, sources: $0.sources) }
        return BtrxRc35.ellipseLines(name: BtrxRc477.shownLabel(src, info: info), trend: BtrxTrendCache.shared.get(src.key), rssi: src.lastRssiDbm,
                                     reports: reports, nowUs: nowUs, lastHeardUs: src.lastHeardUs)
    }

    private var btrxActionFocused: Bool {
        guard let src = btrxActionSource, let key = btrxCenter?.bearingSnapshot?.focusKey else { return false }
        return BtrxBearingView.keyFocused(src, focusKey: key)
    }

    /// Submit clue is offered only when this source's estimate is actually drawn.
    private var btrxCanSubmitClue: Bool {
        guard let src = btrxActionSource, let center = btrxCenter, let snap = center.bearingSnapshot else { return false }
        return BtrxBearingView.estimateShown(src, center.bearingDisplay, focusKey: snap.focusKey)
    }

    /// Focused aircraft when it has a live flight, otherwise the only live flight. Never a guessed one.
    private func btrxClueAircraftID() -> String? {
        if let id = focusedAircraftID, let flight = model.liveFlightID(aircraftID: id), !flight.isEmpty { return id }
        let live = model.tracks.map(\.aircraftID).filter { id in
            guard let flight = model.liveFlightID(aircraftID: id) else { return false }
            return !flight.isEmpty
        }
        return live.count == 1 ? live[0] : nil
    }

    private func beginBtrxClue() {
        guard let src = btrxActionSource, let center = btrxCenter, let snap = center.bearingSnapshot,
              let est = src.estimate, est.lat.isFinite, est.lon.isFinite,
              BtrxBearingView.estimateShown(src, center.bearingDisplay, focusKey: snap.focusKey) else { return }
        let info = center.bearing.deviceInfoFor(source: src, sources: snap.sources)
        let text = BtrxRc477.clueText(
            src, info: info, addressChanges: center.bearing.addressChanges(src.key),
            plusMinus2sM: est.plusMinus2sM, timeText: CluePhotoUploadPolicy.formatClueMarkerTime(Date()))
        let box = BtrxClueBox(
            aircraftID: "",
            title: BtrxRc477.clueTitle(BtrxRc477.shownLabel(src, info: info)),
            body: BtrxRc477.clueDescription(text),
            lat: est.lat, lon: est.lon, ringM: BtrxRc477.ringRadiusM(est.plusMinus2sM),
            plusMinus2sM: est.plusMinus2sM, mapLabel: BtrxRc477.labelName(src, info: info))
        guard let aircraftID = btrxClueAircraftID() else {
            clueError = AppleClueSaveError.flightRequired.errorDescription
            btrxSourceAction = nil
            return
        }
        var ready = box
        ready.aircraftID = aircraftID
        btrxSourceAction = nil
        switch IgnoredFlightClue.submitAction(flightIgnored: identityStore.isIgnored(aircraftID), keptIgnored: false) {
        case .ask:
            btrxClueBox = ready
            btrxIgnoredAsk = true
        case .localOnly:
            Task { await saveBtrxClue(ready, publish: false) }
        case .upload:
            Task { await saveBtrxClue(ready, publish: true) }
        }
    }

    /// Existing clue store. The estimate centroid is the clue location. No flight means nothing is written.
    private func saveBtrxClue(_ box: BtrxClueBox, publish: Bool) async {
        let aircraftID = box.aircraftID
        let captureMs = Int64((box.captured.timeIntervalSince1970 * 1_000).rounded())
        let flightID = model.liveFlightID(aircraftID: aircraftID)
        let points = await model.bindingPoints(aircraftID: aircraftID, captureTimeMs: captureMs) ?? []
        let binding = await Task.detached {
            let bound = ClueBinder.bind(
                aircraftID: aircraftID, flightID: flightID, captureTimeMs: captureMs,
                captureTimeSource: "app-receive", captureReceivedAtMs: captureMs,
                points: points, framePosition: nil, originIsWaypoint: false)
            return ClueBinder.refresh(bound, points: points)
        }.value
        let flight = binding.flightID?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !flight.isEmpty else {
            clueError = AppleClueSaveError.flightRequired.errorDescription
            return
        }
        let canonical = RidTrackStore.canonicalAircraftID(aircraftID)
        guard let track = model.tracks.first(where: { RidTrackStore.canonicalAircraftID($0.aircraftID) == canonical }),
              track.lastObservation.latitude.isFinite, track.lastObservation.longitude.isFinite else {
            clueError = AppleClueSaveError.flightRequired.errorDescription
            return
        }
        let observation = track.lastObservation
        // Pilot, drone designator and track label of the bound aircraft, as normal clues record them.
        let identity = identityStore.identity(for: aircraftID)
        let designator = identity?.mappedID ?? aircraftID
        let trackLabel = CaltopoTrackLabel.androidCompatible(
            baseLabel: identity?.displayLabel ?? aircraftID, firstWaypointAt: track.flightStartedAt)
        let body = BtrxRc477.withAircraftIdentity(
            box.body, pilot: identity?.pilotCallsign, designator: designator, trackLabel: trackLabel)
        let jpeg = await Task.detached { btrxClueJPEG(title: box.title, body: body) }.value
        guard !jpeg.isEmpty else {
            clueError = "Clue could not be saved locally; it was not submitted."
            return
        }
        let draft = AppleClueDraft(
            capturedAt: box.captured,
            aircraftID: aircraftID,
            designator: designator,
            droneLatitude: observation.latitude,
            droneLongitude: observation.longitude,
            droneAltitudeMeters: observation.altitudeMeters,
            clueLatitude: box.lat,
            clueLongitude: box.lon,
            clueAltitudeMeters: nil,
            headingDegrees: observation.headingDegrees,
            aglMeters: nil,
            atoMeters: nil,
            gimbalAngleDegrees: -90,
            title: box.title,
            description: body,
            binding: binding
        )
        do {
            let saved = try await clueStore.save(draft, jpegData: jpeg, publishToCaltopo: publish)
            let radius = Double(box.plusMinus2sM)
            AppleLog.info("Clue", BtrxAccuracyRing.ringLine(
                clueID: saved.id.uuidString, publish: publish, plusMinus2sM: radius, btrxClue: true))
            if BtrxAccuracyRing.shouldQueue(plusMinus2sM: radius, publish: publish) {
                await clueStore.noteBtrxAccuracyRing(
                    record: saved, lat: box.lat, lon: box.lon, plusMinus2sM: box.plusMinus2sM,
                    clueTitle: box.title, labelName: box.mapLabel)
            }
            if box.ringM.isFinite { BtrxClueRings.shared.add(lat: box.lat, lon: box.lon, radiusM: box.ringM) }
            AppleLog.info("Clue", "BTRX clue saved publish=\(publish)")
            if !publish { clueError = IgnoredFlightClue.localOnlySaved }
        } catch {
            let refused = (error as? AppleClueSaveError)?.errorDescription
            clueError = refused ?? "Clue could not be saved locally: \(error.localizedDescription)"
        }
    }
    /// The video PiP over the map, in `Self.mapVideoSpace` (nil = none), so BTRX popups open clear of it (Nov 20).
    @State private var videoPipFrame: CGRect?
    /// Pinned-source inspect card (Nov 16): the tapped source key, nil = closed.
    @State private var btrxInspect: UInt64?
    /// Main map attribution strip height: BTRX popups stay above it (Ken, Nov 23).
    @State private var mapAttributionHeight: CGFloat = 0
    /// "Focus this source": handed to the map once (zoom).
    @State private var btrxFocusRequest: BtrxFocusRequest?
    @State private var showDeskPodFromMap = false
    let onReturnToMain: () -> Void
    let onConfirmPairedDrone: (RidAircraftIdentity) -> Void
    @State private var mapSettingsOpen = false
    @State private var showMapCoverage = false
    @State private var pendingMapSettingsAction: (() -> Void)?
    @State private var showRegisteredDesignators = false
    @State private var showAddAircraft = false
    let onMapStatusTap: () -> Void
    let onProximitySettings: () -> Void
    let onSwitchMap: () -> Void
    let onDisconnectMap: () -> Void
    var teamCredentialLabel: String = ""
    let onRestartStreams: () -> Void

    @StateObject private var artifacts = AppleMapArtifactModel()
    @ObservedObject private var mappingLayers = AppleMappingLayerStore.shared
    @StateObject private var pilotDisplay = ApplePilotDisplayStore()
    @ObservedObject private var offlineMaps = AppleMapOfflineManager.shared
    @ObservedObject var viewportMemory: AppleMapViewportMemory
    var workspaceMenu: AnyView = AnyView(EmptyView())
    var onAbout: () -> Void = {}
    var onDroneAction: (String) -> Void = { _ in }
    @ObservedObject var operationalAlerts: AppleOperationalAlertCenter
    @AppStorage("map.baseLayer") private var storedBaseLayer = OperationalMapBaseLayer.openStreetMap.rawValue
    // Match Android's session-scoped StreamsLayoutMode: every app process starts
    // in Split, while changes remain local to the current Live View session.
    @State private var storedLayout = OperationalMapVideoLayout.split.rawValue
    @AppStorage("map.showContours") private var showContours = false
    @AppStorage("map.followFocusedDrone") private var followFocusedDrone = true
    @AppStorage("map.videoPipEnabled") private var videoPipEnabled = false
    @AppStorage("map.videoPipInsetFraction")
    private var videoPipInsetFraction = OperationalPipSizing.defaultInsetFraction
    @AppStorage("video.coordinateDisplayFormat")
    private var coordinateDisplayFormatRaw = OperationalCoordinateDisplayFormat.decimal.rawValue
    @State private var imageryViewports: [Bool: EsriImageryViewport] = [:]
    @State private var imagerySources: [Bool: String] = [:]
    @State private var viewport = unresolvedAppleMapRegion
    @State private var showLocalMapping = false
    @State private var showMapItems = false
    @State private var showOfflinePreparation = false
    @State private var showMapManagement = false
    @State private var selectedBadTile: AppleCachedMapTileSelection?
    @State private var mapTileNotice: String?
    @State private var selectedPilotSettings: PilotDisplaySelection?
    @State private var focusedAircraftID: String?
    /// Bumped when the operator re-selects a drone or re-enables follow so full-screen map recenters immediately.
    @State private var followResumeEpoch = 0
    private var operatorAdjustedViewport: Bool {
        get { viewportMemory.operatorAdjustedViewport }
        nonmutating set { viewportMemory.operatorAdjustedViewport = newValue }
    }
    @State private var pendingSnapshot: PendingClueSnapshot?
    @State private var selectedClueID: UUID?
    @State private var showTakeoffCalibration = false
    @State private var calibrationRemoteID: String?
    @State private var clueSelectionCandidates: ClueSelectionCandidates?
    @State private var selectedArtifactInspection: ArtifactInspection?
    @State private var capturingSnapshot = false
    @State private var clueError: String?
    @State private var showNotams = false
    @State private var showAirspace = false
    @State private var showPendingClueUploads = false
    @State private var showLandRestrictions = false
    @State private var showMapOptions = false
    @State private var showMutualAidExport = false
    @State private var splitFraction: CGFloat = 0.5
    @State private var splitDragStartFraction: CGFloat?
    @State private var streamsFullScreen = false
    @State private var fullScreenDividerAdjusted = false
    @State private var automaticallyExpandedStreamID: String?
    @State private var pipEditorMode = false
    @State private var pipResizeDragStartFraction: Double?
    @State private var expandedStreamID: String?
    @State private var automaticSetupAircraftID: String?
    @State private var pairingStreamID: String?
    @State private var cameraTelemetryRefreshToken = 0
    @State private var seiTrackPointsByAircraftID: [String: [AppleSEIMapPoint]] = [:]

    private var baseLayer: OperationalMapBaseLayer {
        get { OperationalMapBaseLayer(rawValue: storedBaseLayer) ?? .openStreetMap }
        nonmutating set { storedBaseLayer = newValue.rawValue }
    }

    private var layout: OperationalMapVideoLayout {
        get { OperationalMapVideoLayout(rawValue: storedLayout) ?? .map }
        nonmutating set { storedLayout = newValue.rawValue }
    }

    @State private var headerWidth: CGFloat = 0

    /// Map chips, Nearby Signals, and Pinpoint. True while BTRX is on and the Desk Pod is READY
    /// (`BtrxTelemetryRoute.mapShows`). The primary window is not a condition. Each call site
    /// also requires `!inset`, so the picture-in-picture map stays clear.
    @State private var btrxOnMap = false

    private func reportBtrxPaneAreas() {
        let a = BtrxTelemetryRoute.paneAreas(presentedLayout, videoFraction: Double(effectiveSplitFraction(for: presentedLayout)))
        guard let btrxCenter else { return }
        btrxCenter.reportPaneAreas(mapArea: a.map, streamArea: a.stream)
    }

    private var presentedLayout: OperationalMapVideoLayout {
        streamsFullScreen && !fullScreenDividerAdjusted
            ? layout.fullScreenPresentation(pictureInPictureEnabled: videoPipEnabled) : layout
    }

    private var mapContentWithSheets: some View {
        GeometryReader { geometry in
            ZStack(alignment: .top) {
                layoutContent(
                    size: geometry.size,
                    presentation: presentedLayout
                )
            }
            .onAppear { headerWidth = geometry.size.width }
            .onChange(of: geometry.size.width) { _, width in headerWidth = width }
            // The stream steering overlay follows the primary window. Report the panes' areas on
            // every layout change and divider drag. The map layer does not use that window.
            .onChange(of: presentedLayout, initial: true) { _, _ in reportBtrxPaneAreas() }
            .onChange(of: splitFraction) { _, _ in reportBtrxPaneAreas() }
            .background {
                if let btrxCenter {
                    BtrxMapShowsWatch(center: btrxCenter) { shown in
                        if btrxOnMap != shown {
                            btrxOnMap = shown
                            if !shown {
                                btrxPanel = nil
                                btrxInspect = nil
                                btrxSourceAction = nil
                            }
                        }
                    }
                }
            }
        }
        .safeAreaInset(edge: .top) {
            VStack(spacing: 0) {
                if streamsFullScreen { fullScreenControlBar } else { workspaceTopBar }
                if !streamsFullScreen { androidLiveViewStatusBar }
            }
        }
        .safeAreaInset(edge: .bottom) {
            if peerCoordinator.activeRemoteVideoConnectionCount > 0 {
                remoteVideoStatusBar
            }
        }
        .statusBarHidden(streamsFullScreen)
        .navigationTitle("")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar(.hidden, for: .navigationBar)
        .onReceive(viewportMemory.$inspectionRemoteID) { request in
            guard let remoteID = request else { return }
            viewportMemory.inspectionRemoteID = nil
            if followFocusedDrone {
                operatorAdjustedViewport = false
                followResumeEpoch &+= 1
            }
            focusedAircraftID = remoteID
            let identity = identityStore.identity(for: remoteID)
            selectedPilotSettings = PilotDisplaySelection(id: remoteID, remoteID: remoteID,
                displayName: identity?.displayLabel ?? remoteID,
                pilotCallsign: identity?.pilotCallsign.isEmpty == false ? identity!.pilotCallsign : remoteID)
        }
        .sheet(isPresented: $alertBell.showPanel) {
            AppleAlertStatusPanel(center: alertBell)
        }
        .sheet(isPresented: $showRegisteredDesignators) {
            RegisteredDroneDesignatorsView(
                values: identityStore.importedMappings.map(\.mappedID),
                onAddAircraft: {
                    showRegisteredDesignators = false
                    showAddAircraft = true
                }
            )
        }
        .sheet(isPresented: $showAddAircraft) {
            RidMappingAdminView(
                organization: orgSettings,
                identities: identityStore,
                startWithAddAircraft: true
            )
        }
        .sheet(isPresented: $showMapItems) {
            MapItemsVisibilityView(
                model: artifacts,
                mapName: liveViewMapTitle,
                launchLocation: locationProvider.lastLocation,
                onZoomToItem: { item in
                    focusedAircraftID = nil
                    operatorAdjustedViewport = true
                    artifacts.requestZoom(to: item)
                }
            )
        }
        .sheet(isPresented: $showOfflinePreparation) {
            AppleOfflineMapPreparationView(
                manager: offlineMaps,
                viewportBounds: viewport.offlineBounds,
                boundaries: offlineBoundaryOptions,
                baseLayer: baseLayer,
                contoursInitiallyEnabled: showContours
            )
            .onAppear { AppleLog.info("MapDownload", "Download Map presented") }
        }
        .sheet(isPresented: $showMapManagement) {
            AppleMapCacheManagementView(
                manager: offlineMaps,
                followFocusedDrone: followFocusedDroneBinding(),
                canReloadMap: caltopoConfiguration.liveConfiguration != nil,
                mapReloadInFlight: artifacts.isRefreshing,
                mapReloadStatus: artifacts.status,
                onReloadMap: { artifacts.refresh(caltopoConfiguration) },
                onExportMutualAid: {
                    showMapManagement = false
                    Task { @MainActor in showMutualAidExport = true }
                }
            )
        }
        .sheet(item: $selectedBadTile) { selection in
            BadTileRemovalView(
                selection: selection,
                onRemove: { quarantine in
                    offlineMaps.removeCachedTile(selection, quarantineMatchingHash: quarantine)
                    selectedBadTile = nil
                }
            )
        }
        .alert(
            "Bad Tile",
            isPresented: Binding(
                get: { mapTileNotice != nil },
                set: { if !$0 { mapTileNotice = nil } }
            )
        ) {
            Button("OK") { mapTileNotice = nil }
        } message: {
            Text(mapTileNotice ?? "")
        }
        .alert(item: $selectedArtifactInspection) { artifact in
            if let notice = artifact.notice, !notice.mapCoordinates.isEmpty {
                return Alert(
                    title: Text("NOTAM Detail"),
                    message: Text(notice.title + "\n\n" + notice.details),
                    primaryButton: .default(Text("Show on map")) { notams.showOnMap(notice) },
                    secondaryButton: .cancel(Text("Close"))
                )
            }
            return Alert(
                title: Text(artifact.title),
                message: Text(artifact.description ?? "No description is available for this map item."),
                dismissButton: .default(Text("Close"))
            )
        }
        .modifier(ClueSelectionDialogModifier(
            selection: $clueSelectionCandidates,
            clues: clueStore.records,
            onSelect: { selectedClueID = $0 }
        ))
        .sheet(isPresented: pairingSheetPresented, onDismiss: { automaticSetupAircraftID = nil }) {
            if let pairingStreamID {
                if let remoteID = automaticSetupAircraftID {
                    DroneConfirmationView(remoteID: remoteID, existing: nil, identityStore: identityStore,
                        onConfirm: { _ in
                            streamRegistry.pair(streamID: pairingStreamID, aircraftID: remoteID)
                            self.pairingStreamID = nil
                        }, onIgnore: {
                            streamRegistry.pair(streamID: pairingStreamID, aircraftID: remoteID)
                            self.pairingStreamID = nil
                        }, bootstrapDesignator: pairingStreamID, pairingOnly: true)
                } else {
                StreamAircraftPairingView(
                    streamID: pairingStreamID,
                    tracks: model.tracks,
                    identityStore: identityStore,
                    selectedAircraftID: streamRegistry.boundAircraftID(for: pairingStreamID),
                    onConfirm: onConfirmPairedDrone,
                    onSelect: { aircraftID in
                        streamRegistry.pair(streamID: pairingStreamID, aircraftID: aircraftID)
                        self.pairingStreamID = nil
                    },
                    onUnpair: {
                        streamRegistry.unpair(streamID: pairingStreamID)
                        self.pairingStreamID = nil
                    }
                )
                }
            }
        }
        .onChange(of: automaticStreamPairingAircraftID, initial: true) { _, aircraftID in
            handleAutomaticStreamPairing(aircraftID)
        }
        .sheet(isPresented: $showPendingClueUploads) {
            PendingClueUploadsSheet(
                rows: clueStore.pendingUploadRows,
                actionFeedback: clueStore.pendingUploadActionFeedback,
                onRetryNow: {
                    clueStore.retryPendingUploadsNow()
                },
                onUploadAsNewMarker: { id in
                    clueStore.uploadPendingClueAsNewMarker(id)
                },
                onDiscard: { id in
                    clueStore.discardPendingClue(id)
                },
                onClose: { showPendingClueUploads = false }
            )
        }
        .sheet(isPresented: Binding(
            get: { showNotams && (BtrxRc39Display.showNotamWhileBtrx || btrxCenter?.bearingOn != true) },
            set: { showNotams = $0 }
        )) { AppleNotamPanel(center: notams, location: locationProvider.lastLocation) }
        .sheet(isPresented: $showAirspace) {
            AppleAirspacePanel(
                center: airspace,
                notams: notams,
                location: locationProvider.lastLocation
            )
        }
        .sheet(isPresented: $showLandRestrictions) {
            AppleLandRestrictionPanel(center: landRestrictions, location: locationProvider.lastLocation)
        }
        .confirmationDialog(
            "Map Options",
            isPresented: $showMapOptions,
            titleVisibility: .visible
        ) {
            Button("Switch Map", action: onSwitchMap)
            Button("Disconnect", role: .destructive, action: onDisconnectMap)
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(caltopoSettings.mapOptionsText(teamLabel: teamCredentialLabel))
        }
        .sheet(isPresented: $showMapCoverage) {
            NavigationStack {
                MapCoverageSettingsView(caltopoSettings: caltopoSettings)
                    .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { showMapCoverage = false } } }
            }
        }
        .sheet(isPresented: $showLocalMapping) { AppleLocalMappingView(incidentID:caltopoConfiguration.mapID,location:locationProvider.lastLocation,assignments:artifacts.snapshot.items.compactMap{try? artifacts.mappingMission(for:$0,launchLocation:locationProvider.lastLocation)},mapName:liveViewMapTitle) }
        .sheet(isPresented: $showMutualAidExport) {
            AppleMutualAidExportView(
                bounds: viewport.offlineBounds,
                incidentID: caltopoConfiguration.mapID
            )
        }
        .takeoffCalibrationPanel(isPresented: $showTakeoffCalibration,
            enabled: calibrationRemoteID.map { model.canCalibrateAltitude(remoteID: $0) } ?? false) {
                if let id = calibrationRemoteID { model.manualCalibrateAltitude(remoteID: id) }
            }
        .sheet(item: $selectedPilotSettings, onDismiss: {
            viewportMemory.inspectionSessionRemoteID = nil
        }) { selection in
            PilotDisplaySettingsView(
                selection: selection,
                track: model.tracks.first { $0.aircraftID == selection.remoteID },
                altitudeDisplay: model.altitudeDisplayByAircraftID[selection.remoteID],
                followFocusedDrone: followFocusedDroneBinding(aircraftID: selection.remoteID),
                onCalibrateAltitude: { model.manualCalibrateAltitude(remoteID: selection.remoteID) },
                store: pilotDisplay
            )
        }
        .sheet(item: $pendingSnapshot) { pending in
            ClueSubmissionView(
                pending: pending,
                model: model,
                tracks: pending.tracksAtCapture,
                altitudeDisplay: pending.altitudeDisplaysAtCapture,
                identityStore: identityStore,
                coordinateDisplayFormat: coordinateDisplayFormat,
                onSubmit: { draft, jpeg, publish in
                    do {
                        let record = try await clueStore.save(draft, jpegData: jpeg, publishToCaltopo: publish)
                        AppleLog.info("Clue", BtrxAccuracyRing.ringLine(
                            clueID: record.id.uuidString, publish: publish, plusMinus2sM: .nan, btrxClue: false))
                        model.schedulePostSaveClueTerrainRefine(
                            recordID: record.id,
                            draft: draft,
                            store: clueStore,
                            format: coordinateDisplayFormat
                        )
                        pendingSnapshot = nil
                        return true
                    } catch {
                        clueError = "Clue could not be saved locally: \(error.localizedDescription)"
                        return false
                    }
                },
                onCancel: { pendingSnapshot = nil },
                // Same actions as the Main Screen Drone Confirmation Panel.
                onConfirmDrone: onConfirmPairedDrone,
                onIgnoreDrone: { remoteID in
                    identityStore.ignore(remoteID)
                    model.suppressCaltopoPublication(remoteID: remoteID)
                }
            )
        }
        .sheet(item: Binding(
            get: { selectedClueID.flatMap { id in clueStore.records.first { $0.id == id } } },
            set: { selectedClueID = $0?.id }
        )) { clue in
            ClueDetailView(
                clue: clue,
                store: clueStore,
                coordinateDisplayFormat: coordinateDisplayFormat,
                onClose: { selectedClueID = nil }
            )
        }
        .alert("Clue Snapshot", isPresented: Binding(
            get: { clueError != nil },
            set: { if !$0 { clueError = nil } }
        )) { Button("OK") { clueError = nil } } message: { Text(clueError ?? "") }
        .alert(BtrxQueryDetails.button, isPresented: Binding(
            get: { btrxQueryNotice != nil },
            set: { if !$0 { btrxQueryNotice = nil } }
        )) { Button("OK") { btrxQueryNotice = nil } } message: { Text(btrxQueryNotice ?? "") }
        .onChange(of: btrxCenter?.queryDetailsNotice) { _, next in
            guard let next else { return }
            btrxQueryNotice = next
            btrxQueryInFlight = false
            btrxCenter?.queryDetailsNotice = nil
        }
    }

    var body: some View {
        mapContentWithSheets
        .onChange(of: notams.mapFocusRequest?.id, initial: true) { _, id in
            guard id != nil else { return }
            focusedAircraftID = nil
            operatorAdjustedViewport = true
            streamsFullScreen = false
            layout = .map
        }
        .onChange(of: initialStreamFocusState, initial: true) { _, state in
            handleInitialStreamFocus(state)
        }
        .task { artifacts.configure(caltopoConfiguration) }
        .task(id:caltopoConfiguration.mapID + "|" + orgSettings.trackerURLPrefix + "|" + String(orgSettings.trackerAPIKey.hashValue)) {
            let incident=caltopoConfiguration.mapID, prefix=orgSettings.trackerURLPrefix, token=orgSettings.trackerAPIKey
            while !Task.isCancelled {
                guard await mappingLayers.refreshShared(prefix:prefix,token:token,incidentID:incident) else { break }
                try? await Task.sleep(for:.seconds(60))
            }
        }
        .task {
            // 1 Hz: SEI map tails / FOV refresh. 250 ms previously forced MapKit full-track
            // rebuilds during follow-mode and dominated mainHitchCount while streaming.
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(1_000))
                guard !Task.isCancelled else { break }
                streamRegistry.reconcileStaleSessions(activePublisherPaths: mediaServer.activePublisherPaths)
                refreshSEIMapTails()
                cameraTelemetryRefreshToken &+= 1
            }
        }
        .task {
            guard ProcessInfo.processInfo.arguments.contains("--demo-focus-first-drone") else { return }
            try? await Task.sleep(for: .seconds(2))
            focusedAircraftID = model.tracks.first?.aircraftID
            followFocusedDrone = true
            operatorAdjustedViewport = false
        }
        .task {
            let arguments = ProcessInfo.processInfo.arguments
            guard arguments.contains("--demo-clue-sheet") || arguments.contains("--demo-local-clue") else { return }
            try? await Task.sleep(for: .seconds(2))
            guard let track = model.tracks.first, let snapshot = Self.demoClueSnapshot() else { return }
            if arguments.contains("--demo-clue-sheet") {
                pendingSnapshot = PendingClueSnapshot(
                    snapshot: snapshot,
                    defaultAircraftID: track.aircraftID,
                    gimbalAngleDegrees: -60,
                    observation: track.lastObservation,
                    altitudeDisplay: model.altitudeDisplayByAircraftID[track.aircraftID],
                    heading: OperationalClueGeometry.selectedHeading(
                        cameraYawDegrees: nil,
                        streamHeadingDegrees: nil,
                        ridHeadingDegrees: track.lastObservation.headingDegrees
                    ),
                    tracksAtCapture: model.tracks,
                    altitudeDisplaysAtCapture: model.altitudeDisplayByAircraftID
                )
            }
            if arguments.contains("--demo-local-clue"),
               !clueStore.records.contains(where: { $0.title == "Simulator clue" }) {
                let observation = track.lastObservation
                let display = model.altitudeDisplayByAircraftID[track.aircraftID]
                let aglMeters = display?.aglFeet.map { $0 * 0.3048 }
                let projection = OperationalClueGeometry.project(
                    droneLatitude: observation.latitude,
                    droneLongitude: observation.longitude,
                    droneAltitudeMeters: observation.altitudeMeters,
                    headingDegrees: observation.headingDegrees,
                    aglMeters: aglMeters,
                    gimbalAngleDegrees: -60
                )
                let identity = identityStore.identity(for: track.aircraftID)
                // Every clue belongs to a flight: the demo clue binds to this aircraft's current flight.
                let demoFlightStart = track.flightStartedAt
                let demoMs = Int64((snapshot.capturedAt.timeIntervalSince1970 * 1_000).rounded())
                let demoBinding = ClueBinder.bind(
                    aircraftID: track.aircraftID,
                    flightID: RidFlightID.make(aircraftID: track.aircraftID, startedAt: demoFlightStart),
                    captureTimeMs: demoMs, captureTimeSource: "app-receive", captureReceivedAtMs: demoMs,
                    points: [], framePosition: nil, originIsWaypoint: false)
                _ = try? await clueStore.save(AppleClueDraft(
                    capturedAt: snapshot.capturedAt,
                    aircraftID: track.aircraftID,
                    designator: identity?.mappedID ?? track.aircraftID,
                    droneLatitude: observation.latitude,
                    droneLongitude: observation.longitude,
                    droneAltitudeMeters: observation.altitudeMeters,
                    clueLatitude: projection.latitude,
                    clueLongitude: projection.longitude,
                    clueAltitudeMeters: projection.altitudeMeters,
                    headingDegrees: observation.headingDegrees,
                    aglMeters: aglMeters,
                    atoMeters: display?.atoFeet.map { $0 * 0.3048 },
                    gimbalAngleDegrees: -60,
                    title: "Simulator clue",
                    description: "Deterministic local clue used for Apple MapPane qualification.",
                    binding: demoBinding
                ), jpegData: snapshot.jpegData, publishToCaltopo: false)
            }
        }
        .onChange(of: caltopoConfiguration) { _, configuration in
            artifacts.configure(configuration)
        }
        .modifier(CalTopoArtifactRefreshLifecycleModifier(artifacts: artifacts))
        .onChange(of: pendingSnapshot != nil) { _, open in
            OperationalModalQuiet.setClueFormOpen(open)
        }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillShowNotification)) { _ in
            OperationalModalQuiet.setKeyboardVisible(true)
        }
        .onReceive(NotificationCenter.default.publisher(for: UIResponder.keyboardWillHideNotification)) { _ in
            OperationalModalQuiet.setKeyboardVisible(false)
        }
        .onAppear {
            // Restore Download Map for a running download unless the operator hid it (Android keeps
            // the same shown/hidden state in its coordinator).
            if offlineMaps.isRunning && !offlineMaps.preparationSheetHiddenWhileRunning {
                showOfflinePreparation = true
            }
            if notams.mapFocusRequest != nil {
                layout = .map
            } else if ProcessInfo.processInfo.arguments.contains("--show-anomaly")
                || ProcessInfo.processInfo.arguments.contains("--show-streams") {
                layout = .video
            } else {
                applyPipPreference()
            }
        }
    }

    private func handleAutomaticStreamPairing(_ aircraftID: String?) {
        guard let aircraftID else { return }
        let liveUnpairedStreamIDs: [String] = streamRegistry.sessions.compactMap {
            (session: AppleLiveStreamSession) -> String? in
            guard session.id != "demo",
                  session.state == .live,
                  streamRegistry.boundAircraftID(for: session.id) == nil
            else { return nil }
            return session.id
        }
        let target = OperationalStreamDesignatorMatch.automaticPairingStreamID(
            confirmedCandidateID: aircraftID,
            activeCandidateIDs: model.tracks.filter { Date().timeIntervalSince($0.lastObservation.receivedAt) < 15 }.map(\.aircraftID),
            liveUnpairedStreamIDs: liveUnpairedStreamIDs
        )
        automaticStreamPairingAircraftID = nil
        if let target {
            AppleLog.info(
                "Streams",
                "Presenting automatic telemetry pairing prompt stream=\(target) remoteID=\(aircraftID)"
            )
            automaticSetupAircraftID = identityStore.isUnassociated(aircraftID) ? aircraftID : nil
            pairingStreamID = target
        } else {
            AppleLog.info(
                "Streams",
                "Automatic telemetry pairing prompt skipped after confirmation remoteID=\(aircraftID) "
                    + "activeTelemetry=\(model.tracks.count) liveUnpaired=\(liveUnpairedStreamIDs.count)"
            )
        }
    }

    private var remoteVideoStatusBar: some View {
        HStack(spacing: 12) {
            Image(systemName: "dot.radiowaves.left.and.right")
                .foregroundStyle(.green)
            VStack(alignment: .leading, spacing: 2) {
                Text(
                    "Remote viewing: \(peerCoordinator.activeRemoteVideoConnectionCount) " +
                    (peerCoordinator.activeRemoteVideoConnectionCount == 1 ? "connection" : "connections")
                )
                .font(.headline)
                Text(
                    "\(peerCoordinator.activeRemoteVideoRequesterSummary) • " +
                    "\(peerCoordinator.activeRemoteVideoRouteSummary) • " +
                    "\(remoteVideoByteText(peerCoordinator.remoteVideoBytesSent)) sent"
                )
                .font(.caption)
                .foregroundStyle(.secondary)
                .lineLimit(1)
                if peerCoordinator.remoteVideoEffectiveWidth > 0 {
                    Text(String(
                        format: "%d×%d • %.1f fps • %.2f Mbps actual",
                        peerCoordinator.remoteVideoEffectiveWidth,
                        peerCoordinator.remoteVideoEffectiveHeight,
                        peerCoordinator.remoteVideoEffectiveFPS,
                        Double(peerCoordinator.remoteVideoEffectiveBitrateBps) / 1_000_000
                    ))
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                }
                if let microphoneError = peerCoordinator.remoteVideoMicrophoneError {
                    Text(microphoneError)
                        .font(.caption2)
                        .foregroundStyle(.red)
                        .lineLimit(1)
                }
                Text(
                    "VoIP: \(remoteVideoByteText(peerCoordinator.remoteVideoAudioBytesSent)) sent • " +
                    "\(remoteVideoByteText(peerCoordinator.remoteVideoAudioBytesReceived)) received"
                )
                .font(.caption2)
                .foregroundStyle(.secondary)
                .lineLimit(1)
            }
            Spacer(minLength: 8)
            Button {
                peerCoordinator.toggleRemoteVideoMicrophone()
            } label: {
                ZStack {
                    Image(systemName: "mic.fill")
                        .font(.title2)
                    if peerCoordinator.remoteVideoMicrophoneEnabled {
                        Image(systemName: "megaphone.fill")
                            .font(.caption)
                            .foregroundStyle(.green)
                            .offset(x: 16, y: -13)
                    } else {
                        Rectangle()
                            .fill(.red)
                            .frame(width: 30, height: 3)
                            .rotationEffect(.degrees(-45))
                    }
                }
                .frame(width: 40, height: 40)
            }
            .buttonStyle(.bordered)
            .accessibilityLabel(
                peerCoordinator.remoteVideoMicrophoneEnabled
                    ? "Turn microphone off"
                    : "Turn microphone on"
            )
            Button("Terminate", role: .destructive) {
                peerCoordinator.terminateAllRemoteVideoStreams()
            }
            .buttonStyle(.borderedProminent)
            .tint(.red)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 9)
        .background(.regularMaterial)
        .overlay(alignment: .top) { Divider() }
    }

    private func remoteVideoByteText(_ bytes: Int64) -> String {
        let count = Double(max(0, bytes))
        if count >= 1_000_000_000 { return String(format: "%.2f GB", count / 1_000_000_000) }
        if count >= 1_000_000 { return String(format: "%.1f MB", count / 1_000_000) }
        if count >= 1_000 { return String(format: "%.1f KB", count / 1_000) }
        return "\(Int64(count)) B"
    }

    @ViewBuilder
    private func layoutContent(
        size: CGSize,
        presentation: OperationalMapVideoLayout? = nil
    ) -> some View {
        let activeLayout = presentation ?? layout
        return ZStack {
            switch activeLayout {
            case .map:
                mapPane(inset: false)
            case .video:
                videoPane
            case .split:
                splitLayout(size: size)
            case .mapPrimary:
                ZStack(alignment: .bottomTrailing) {
                    mapPane(inset: false)
                    insetFrame(size: size, reportsFrame: true, onTap: { layout = .videoPrimary }) { videoPaneView(compact: true) }
                }
            case .videoPrimary:
                ZStack(alignment: .bottomTrailing) {
                    videoPane
                    insetFrame(size: size, onTap: { layout = .mapPrimary }) { mapPane(inset: true) }
                }
            }
            do {
                let vertical = size.width > size.height
                let fraction = effectiveSplitFraction(for: activeLayout)
                splitDivider(vertical: vertical, available: vertical ? size.width : size.height)
                    .frame(
                        width: vertical ? Self.splitDividerTouchThickness : size.width,
                        height: vertical ? size.height : Self.splitDividerTouchThickness
                    )
                    .position(
                        x: vertical ? size.width * fraction : size.width / 2,
                        y: vertical ? size.height / 2 : size.height * fraction
                    )
            }
        }
        .coordinateSpace(.named(Self.mapVideoSpace))
    }

    @ViewBuilder
    private func splitLayout(size: CGSize) -> some View {
        if size.width > size.height {
            HStack(spacing: 0) {
                if splitFraction > 0 {
                    videoPane
                        .frame(width: size.width * splitFraction)
                        .contentShape(Rectangle())
                        .gesture(TapGesture().onEnded {
                            splitFraction = 1
                            layout = OperationalMapVideoLayout.video.withPictureInPicture(videoPipEnabled)
                        })
                }
                if splitFraction < 1 {
                    mapPane(inset: false, onMapTap: {
                            splitFraction = 0
                            layout = OperationalMapVideoLayout.map.withPictureInPicture(videoPipEnabled)
                        })
                        .frame(width: size.width * (1 - splitFraction))
                }
            }
        } else {
            VStack(spacing: 0) {
                if splitFraction > 0 {
                    videoPane
                        .frame(height: size.height * splitFraction)
                        .contentShape(Rectangle())
                        .gesture(TapGesture().onEnded {
                            splitFraction = 1
                            layout = OperationalMapVideoLayout.video.withPictureInPicture(videoPipEnabled)
                        })
                }
                if splitFraction < 1 {
                    mapPane(inset: false, onMapTap: {
                            splitFraction = 0
                            layout = OperationalMapVideoLayout.map.withPictureInPicture(videoPipEnabled)
                        })
                        .frame(height: size.height * (1 - splitFraction))
                }
            }
        }
    }

    private func effectiveSplitFraction(for layout: OperationalMapVideoLayout) -> CGFloat {
        switch layout {
        case .map, .mapPrimary: 0
        case .video, .videoPrimary: 1
        case .split: splitFraction
        }
    }

    private func applySplitFraction(_ fraction: CGFloat) {
        if streamsFullScreen { fullScreenDividerAdjusted = true }
        splitFraction = fraction
        if fraction <= CGFloat(OperationalSplitSizing.minimumFraction) {
            layout = OperationalMapVideoLayout.map.withPictureInPicture(videoPipEnabled)
        } else if fraction >= CGFloat(OperationalSplitSizing.maximumFraction) {
            layout = OperationalMapVideoLayout.video.withPictureInPicture(videoPipEnabled)
        } else {
            // Split view temporarily has no inset; retain the operator's saved PiP preference.
            pipEditorMode = false
            layout = .split
        }
    }

    private func splitDivider(vertical: Bool, available: CGFloat) -> some View {
        ZStack {
            Rectangle()
                .fill(Color.accentColor.opacity(0.75))
                .frame(
                    width: vertical ? 4 : nil,
                    height: vertical ? nil : 4
                )
                .allowsHitTesting(false)
            ZStack {
                Color.clear
                Capsule()
                    .fill(Color.accentColor)
                    .frame(
                        width: vertical ? 28 : 48,
                        height: vertical ? 48 : 28
                    )
                    .overlay {
                        HStack(spacing: 5) {
                            ForEach(0..<3) { _ in
                                Circle().fill(.white).frame(width: 4, height: 4)
                            }
                        }
                        .rotationEffect(vertical ? .degrees(90) : .zero)
                    }
            }
            .frame(
                width: vertical
                    ? Self.splitDividerTouchThickness
                    : Self.splitDividerTouchLength,
                height: vertical
                    ? Self.splitDividerTouchLength
                    : Self.splitDividerTouchThickness
            )
            .contentShape(Rectangle())
            .gesture(
                // Measure against the fixed screen coordinate space. Measuring in the
                // divider's local space makes its own movement alter the reported
                // translation, which produces visible jitter during a long drag.
                DragGesture(coordinateSpace: .global)
                    .onChanged { value in
                        guard available > 0 else { return }
                        let start = splitDragStartFraction ?? effectiveSplitFraction(for: presentedLayout)
                        if splitDragStartFraction == nil { splitDragStartFraction = start }
                        let delta = vertical ? value.translation.width : value.translation.height
                        let adjusted = OperationalSplitSizing.adjustedFraction(
                            current: Double(start),
                            dragDelta: Double(delta),
                            available: Double(available)
                        )
                        applySplitFraction(CGFloat(OperationalSplitSizing.snappedFraction(
                            adjusted,
                            available: Double(available),
                            handleWidth: 44
                        )))
                    }
                    .onEnded { _ in splitDragStartFraction = nil }
            )
            .accessibilityLabel("Resize video and map panes")
            .accessibilityValue("\(Int((effectiveSplitFraction(for: presentedLayout) * 100).rounded())) percent video")
            .accessibilityAdjustableAction { direction in
                let delta: Double = direction == .increment ? 0.05 : -0.05
                applySplitFraction(CGFloat(OperationalSplitSizing.adjustedFraction(
                    current: Double(effectiveSplitFraction(for: presentedLayout)),
                    dragDelta: delta,
                    available: 1
                )))
            }
        }
    }

    private func mapPane(inset: Bool, onMapTap: (() -> Void)? = nil) -> some View {
        let localClueArtifactIDs = Set(clueStore.records.flatMap { clue in
            [
                clue.caltopoMarkerID,
                clue.caltopoMediaID.uuidString,
            ].compactMap { $0 }
        })
        let renderedArtifacts = artifacts.visibleSnapshot.excludingRenderedPointIDs(
            localClueArtifactIDs.union([peerCoordinator.localZoneID])
        )
        let cameraFovByAircraftID = self.cameraFovByAircraftID
        let activeSEITrackPointsByAircraftID = self.activeSEITrackPointsByAircraftID
        let videoID = streamRegistry.focusedID == "demo" ? nil : streamRegistry.focusedID
        let presentationFocus = OperationalMapFocusPolicy.presentationFocus(
            inset: inset, mapAircraftID: focusedAircraftID,
            focusedVideoID: videoID, videoAircraftID: videoID.flatMap { aircraftID(for: $0) })
        return ZStack(alignment: .bottomTrailing) {
            OperationalMKMapView(
                tracks: mapTracks,
                seiTrackPointsByAircraftID: activeSEITrackPointsByAircraftID,
                positionFreshnessRefreshToken: cameraTelemetryRefreshToken,
                aircraftDisplay: aircraftDisplay,
                altitudeDisplay: model.altitudeDisplayByAircraftID,
                cameraFovByAircraftID: cameraFovByAircraftID,
                cameraFootprintInputProvider: { currentCameraFootprintAttempts() },
                mapCoverageFeedProvider: { mapCoverageFeed() },
                mapCoverageIncidentID: caltopoConfiguration.mapID,
                mapCoverageRefreshToken: cameraTelemetryRefreshToken,
                clues: clueStore.records,
                artifacts: renderedArtifacts,
                airspaceState: airspace.enabled ? airspace.state : OperationalAirspaceState(),
                notamState: notams.showOnMap ? notams.state : AppleNotamState(),
                landRestrictionState: landRestrictions.showOnMap
                    ? landRestrictions.state
                    : AppleLandRestrictionState(),
                baseLayer: baseLayer,
                mappingLayers: mappingLayers.layers.filter { ($0.incidentId==caltopoConfiguration.mapID || $0.id==mappingLayers.localPreviewID) && mappingLayers.isVisible($0.id) },
                showContours: showContours,
                tileCacheRevision: offlineMaps.cacheStats.files,
                operatorCoordinate: locationProvider.lastLocation?.coordinate,
                deviceGpsRecenterToken: locationProvider.deviceGpsRecenterToken,
                operatorStatusLines: peerCoordinator.localDeviceStatusLines,
                viewport: $viewport,
                viewportMemory: viewportMemory,
                inset: inset,
                predictiveHeadEnabled: orgSettings.predictiveHeadEnabled,
                focusedAircraftID: presentationFocus,
                followFocusedDrone: followFocusedDrone,
                followResumeEpoch: followResumeEpoch,
                artifactZoomRequest: artifacts.zoomRequest,
                notamZoomRequest: notams.mapFocusRequest,
                onNotamZoomConsumed: { notams.consumeMapFocus($0) },
                operatorAdjustedViewport: $viewportMemory.operatorAdjustedViewport,
                onSelectClue: { clueIDs in
                    let available = clueIDs.filter { clueID in
                        clueStore.records.contains { $0.id == clueID }
                    }
                    if available.count == 1 {
                        selectedClueID = available[0]
                    } else if !available.isEmpty {
                        clueSelectionCandidates = ClueSelectionCandidates(clueIDs: available)
                    }
                },
                onSelectArtifact: { title, description, notice in
                    guard !inset else { return }
                    selectedArtifactInspection = ArtifactInspection(title: title, description: description, notice: notice)
                },
                onSelectAircraft: { remoteID in
                    if followFocusedDrone {
                        operatorAdjustedViewport = false
                        followResumeEpoch &+= 1
                    }
                    if OperationalWorkspacePolicy.droneAction(known: !identityStore.isUnassociated(remoteID), publishing: identityStore.isCurrentFlightConfirmed(remoteID)) != .inspect, !inset {
                        focusedAircraftID = remoteID
                        onDroneAction(remoteID)
                        return
                    }
                    focusedAircraftID = remoteID
                    guard !inset else { return }
                    let identity = identityStore.identity(for: remoteID)
                    selectedPilotSettings = PilotDisplaySelection(
                        id: remoteID,
                        remoteID: remoteID,
                        displayName: identity?.displayLabel ?? remoteID,
                        pilotCallsign: identity?.pilotCallsign.isEmpty == false ? identity!.pilotCallsign : remoteID
                    )
                },
                onOperatorViewportGesture: {
                    guard focusedAircraftID != nil else { return }
                    focusedAircraftID = nil
                    AppleLog.info("MapViewport", "Operator pan released focused drone")
                },
                onAttributionViewportChanged: { value in
                    // MapKit can report during updateUIView; publish on the next UI turn.
                    DispatchQueue.main.async { imageryViewports[inset] = value }
                },
                onLongPressTile: { zoom, x, y in
                    Task {
                        if let selection = await offlineMaps.cachedTileSelection(
                            zoom: zoom,
                            x: x,
                            y: y,
                            baseLayer: baseLayer
                        ) {
                            selectedBadTile = selection
                        } else {
                            mapTileNotice = "Selected tile z=\(zoom) x=\(x) y=\(y) is not cached yet."
                        }
                    }
                },
                btrx: btrxCenter,
                onSelectBtrx: inset ? nil : { point, keys in
                    btrxInspect = nil
                    if keys.count == 1, let key = keys.first {
                        btrxPanel = nil
                        btrxSourceAction = key
                    } else {
                        btrxSourceAction = nil
                        btrxPanel = BtrxBearingPanelRequest(point: point, keys: keys)
                    }
                },
                btrxPopupOpen: !inset && (btrxPanel != nil || btrxInspect != nil),
                onDismissBtrxPopup: inset ? nil : { btrxPanel = nil; btrxInspect = nil },
                onDeskPodDoubleTap: inset ? nil : { showDeskPodFromMap = true },
                onPinnedBtrx: inset ? nil : { key in btrxPanel = nil; btrxInspect = key },
                btrxFocusRequest: inset ? nil : btrxFocusRequest,
                btrxCrosshairKey: inset ? nil : btrxInspect
            )
            // Why the bearing layer draws nothing (main map only). Readiness fails use the strip under the chips.
            .overlay(alignment: .top) {
                if !inset, btrxOnMap, let btrxCenter { BtrxBearingStatusChip(center: btrxCenter) }
            }
            // Double tap while the Desk Pod is talking opens its view (Ken, Nov 13).
            .sheet(isPresented: $showDeskPodFromMap) {
                if let btrxCenter { DeskPodView(center: btrxCenter, onDismiss: { showDeskPodFromMap = false }) }
            }
            // "BTRX sources here" at the tap point (main map only).
            // Stays on the map and clear of the video PiP, flipping left or up (Ken, Nov 20 A5 test).
            .overlay {
                if !inset, btrxOnMap, let request = btrxPanel, let btrxCenter {
                    GeometryReader { g in
                        BtrxPopupLayout(tapAt: request.point, obstacle: btrxPipObstacle(in: g), reservedBottom: mapAttributionHeight) {
                            BtrxBearingPanel(center: btrxCenter, rows: request.keys, onDismiss: { btrxPanel = nil },
                                             onFocus: { src in btrxPanel = nil; btrxFocusRequest = BtrxFocusRequest(source: src) },
                                             canSubmitClue: { src in
                                                 BtrxBearingView.estimateShown(src, btrxCenter.bearingDisplay, focusKey: btrxCenter.bearingSnapshot?.focusKey ?? 0)
                                             },
                                             onSubmitClue: { src in
                                                 // Same path as the source menu's Submit clue.
                                                 btrxSourceAction = src.key
                                                 beginBtrxClue()
                                                 btrxPanel = nil
                                             })
                        }
                    }
                    .id(request.id)
                }
            }
            // Pinned-source inspect card, own-aircraft suggestion and the focus chip (Nov 16; main map only).
            .overlay {
                if !inset, btrxOnMap, let key = btrxInspect, let btrxCenter {
                    GeometryReader { g in
                        BtrxPopupLayout(bottomStart: CGSize(width: 8, height: 72), obstacle: btrxPipObstacle(in: g), reservedBottom: mapAttributionHeight) {
                            BtrxPinnedInspectCard(center: btrxCenter, key: key,
                                                  onFocus: { src in btrxFocusRequest = BtrxFocusRequest(source: src) },
                                                  onDismiss: { btrxInspect = nil })
                        }
                    }
                }
            }
            .overlay(alignment: .bottom) {
                if !inset, btrxOnMap, let btrxCenter { BtrxOwnAircraftSuggestion(center: btrxCenter).padding(.bottom, 120).padding(.horizontal, 56) }
            }
            // Query Details in flight: spinner beside the in-flight text until the result, a refusal, or the 30 s timeout.
            .overlay(alignment: .bottom) {
                if !inset, btrxOnMap, btrxQueryInFlight {
                    HStack(spacing: 8) {
                        ProgressView()
                        Text(BtrxQueryDetails.inFlight)
                    }
                    .font(.footnote)
                    .padding(.horizontal, 12).padding(.vertical, 8)
                    .background(.regularMaterial, in: Capsule())
                    .padding(.bottom, 150)
                    .allowsHitTesting(false)
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("btrx-query-details-progress")
                }
            }
            .overlay(alignment: .top) {
                VStack(spacing: 6) {
                    // Compact: a live stream is not recorded because Capture Streams is off (Nov 18).
                    if !inset { NotCapturingStreamBanner() }
                    if !inset, btrxOnMap, let btrxCenter {
                        BtrxFocusChip(center: btrxCenter, onFocus: { src in btrxFocusRequest = BtrxFocusRequest(source: src) },
                                      onOpenSource: { key in btrxInspect = nil; btrxPanel = nil; btrxSourceAction = key })
                            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                    }
                }
                .padding(.top, 48)
                .padding(.horizontal, 8)
            }
            .confirmationDialog(
                btrxActionLines.first ?? BtrxRc39Display.sourceGone,
                isPresented: Binding(get: { btrxSourceAction != nil }, set: { if !$0 { btrxSourceAction = nil } }),
                titleVisibility: .visible
            ) {
                if btrxActionSource != nil {
                    // Build 492: a reversible Mute/Unmute (shading hidden), the same as the sources panel.
                    let sessionMuted = btrxActionSource.map { btrxCenter?.bearing.sessionMutedKeys.contains($0.key) == true } ?? false
                    let actionMuted = btrxActionSource?.muted == true || sessionMuted
                    Button(actionMuted ? BtrxBearingText.unmute : BtrxRc39Display.mute) {
                        guard let src = btrxActionSource, let center = btrxCenter else { return }
                        if sessionMuted { center.bearing.releaseSessionMute(src.key) }
                        center.bearing.setMuted([src.key], muted: !actionMuted)
                        btrxSourceAction = nil
                    }
                    if btrxCenter?.searcher.enabled == true, let src = btrxActionSource {
                        Button("Mark Subject") { btrxCenter?.markSearcherSubject(src); btrxSourceAction = nil }
                        Button("Mark Team") { btrxCenter?.markSearcherTeam(src); btrxSourceAction = nil }
                    }
                    Button(btrxActionFocused ? BtrxRc39Display.unfocus : BtrxRc39Display.focus) {
                        if btrxActionFocused {
                            btrxCenter?.bearing.clearFocus()
                        } else if let src = btrxActionSource {
                            btrxFocusRequest = BtrxFocusRequest(source: src)
                        }
                        btrxSourceAction = nil
                    }
                    if btrxCanSubmitClue {
                        Button(BtrxRc39Display.submitClue) { beginBtrxClue() }
                    }
                    // Same panel as Submit clue. Hidden until a Desk Pod is detected this session.
                    if btrxCenter?.deskPodDetected == true, let src = btrxActionSource {
                        Button(BtrxQueryDetails.button) {
                            btrxSourceAction = nil
                            btrxQueryInFlight = true
                            btrxCenter?.queryDetails(srcId: src.srcId) { text in
                                if text == BtrxQueryDetails.inFlight {
                                    btrxQueryInFlight = true
                                } else {
                                    btrxQueryInFlight = false
                                    btrxQueryNotice = text
                                }
                            }
                        }
                        .disabled(btrxQueryInFlight)
                    }
                    Button(BtrxRc39Display.cancel, role: .cancel) { btrxSourceAction = nil }
                } else {
                    Button(BtrxRc39Display.dismiss, role: .cancel) { btrxSourceAction = nil }
                }
            } message: {
                if btrxActionLines.count > 1 {
                    Text(btrxActionLines.dropFirst().joined(separator: "\n"))
                }
            }
            .alert(IgnoredFlightClue.title, isPresented: $btrxIgnoredAsk) {
                Button(IgnoredFlightClue.yes) {
                    if let id = btrxClueBox?.aircraftID {
                        btrxIgnoredReview = ClueDroneConfirmationRequest(id: id)
                    }
                    btrxClueBox = nil
                }
                Button(IgnoredFlightClue.no, role: .cancel) {
                    if let box = btrxClueBox {
                        Task { await saveBtrxClue(box, publish: false) }
                    }
                    btrxClueBox = nil
                }
            } message: {
                Text(IgnoredFlightClue.message)
            }
            .sheet(item: $btrxIgnoredReview) { request in
                DroneConfirmationView(
                    remoteID: request.id,
                    existing: identityStore.identity(for: request.id),
                    identityStore: identityStore,
                    onConfirm: onConfirmPairedDrone,
                    onIgnore: { identityStore.ignore(request.id) }
                )
            }
            // Only map-content taps expand a split pane. Settings controls must
            // not also change the layout and destroy their presenting view.
            // A tap that closes a BTRX popup does nothing else (Ken, Nov 23).
            .simultaneousGesture(TapGesture().onEnded { if btrxPanel == nil && btrxInspect == nil { onMapTap?() } },
                                 including: onMapTap == nil ? .none : .all)
            Group {
                if baseLayer == .imagery {
                    VStack(alignment: .leading, spacing: 1) {
                        HStack(spacing: 8) {
                            Link("Powered by Esri", destination: EsriImageryAttribution.esriURL)
                            Link("World Imagery", destination: EsriImageryAttribution.sourceURL)
                        }
                        Text("Sources: \(imagerySources[inset] ?? EsriImageryAttribution.fallbackSources)" +
                             (showContours && !inset ? " · Contours: USGS" : ""))
                            .fixedSize(horizontal: false, vertical: true)
                    }
                } else {
                    Link(mapAttribution(inset: inset), destination: baseLayer.attributionURL)
                }
            }
                .font(.system(size: inset ? 10 : 11))
                .frame(maxWidth: .infinity, alignment: .leading)
                .foregroundStyle(.primary)
                .padding(.horizontal, 5)
                .padding(.vertical, 3)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 4))
                .padding(5)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { height in
                    if !inset { mapAttributionHeight = height }
                }
                .task(id: baseLayer == .imagery ? imageryViewports[inset] : nil) {
                    guard baseLayer == .imagery, let region = imageryViewports[inset] else { return }
                    do { try await Task.sleep(for: .milliseconds(180)) } catch { return }
                    let bundled = await EsriImageryAttributionProvider.shared.sources(in: region)
                    guard !Task.isCancelled else { return }
                    imagerySources[inset] = bundled
                    let refreshed = await EsriImageryAttributionProvider.shared.sources(in: region, refresh: true)
                    guard !Task.isCancelled else { return }
                    imagerySources[inset] = refreshed
                }
            if !inset {
                VStack {
                    HStack {
                        Spacer()
                        mapSettingsMenu
                    }
                    Spacer()
                    MapCoverageStatusPill()
                        .padding(.bottom, 28)
                }
                .padding(6)
            }
        }
    }

    private var mapSettingsMenu: some View {
        Button { mapSettingsOpen = true } label: {
            Image(systemName: "gearshape.fill")
                .font(.title3)
                .frame(width: 44, height: 44)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 8))
        }
        .accessibilityLabel("Map settings")
        .popover(isPresented: $mapSettingsOpen) {
            VStack(alignment: .leading, spacing: 16) {
                SettingsHelpLabel("Map layer", centered: true).font(.headline).foregroundStyle(.tint)
                ForEach(OperationalMapBaseLayer.allCases, id: \.self) { option in
                    Button {
                        baseLayer = option
                    } label: {
                        Label(option.label, systemImage: option == baseLayer ? "checkmark.circle.fill" : "circle")
                    }
                }
                SettingsToggle("Contours", isOn: $showContours)
                Button("Local maps…") { selectMapSettingsAction { showLocalMapping = true } }
                Divider()
                Button(offlineMaps.downloadMenuStatus.map { "Download Map: \($0)" } ?? "Download Map…") {
                    selectMapSettingsAction { showOfflinePreparation = true }
                }
                Button("Map Folders…") { selectMapSettingsAction { showMapItems = true } }
                    .disabled(artifacts.snapshot.folders.isEmpty || !artifacts.visibilityReady)
                Button("Map Management…") { selectMapSettingsAction { showMapManagement = true } }
                Divider()
                Button("Coverage…") { selectMapSettingsAction { showMapCoverage = true } }
            }
            .buttonStyle(.plain)
            .padding(20)
            .frame(width: 300)
            .presentationCompactAdaptation(.popover)
            .onDisappear {
                let action = pendingMapSettingsAction
                pendingMapSettingsAction = nil
                action?()
            }
        }
    }

    private func selectMapSettingsAction(_ action: @escaping () -> Void) {
        pendingMapSettingsAction = action
        mapSettingsOpen = false
    }

    private func mapAttribution(inset: Bool) -> String {
        let base = "\(baseLayer.attribution) · DEM: USGS"
        return showContours && !inset ? "\(base) · Contours: USGS" : base
    }

    private var aircraftDisplay: [String: AircraftMapDisplay] {
        _ = pilotDisplay.revision
        return Dictionary(uniqueKeysWithValues: mapTracks.map { track in
            let identity = identityStore.identity(for: track.aircraftID)
            let pairs = proximityAlerts.pairs.filter { $0.firstRemoteID == track.aircraftID || $0.secondRemoteID == track.aircraftID }
            let tone = OperationalWorkspacePolicy.alertTone(hasPlayed: true, active: pairs.contains { $0.alerting }, caution: pairs.contains { OperationalWorkspacePolicy.separationCaution(horizontal: $0.horizontalFeet, vertical: $0.verticalFeet, threshold: Double(orgSettings.proximityAlertSpacingFeet)) })
            return (
                track.aircraftID,
                AircraftMapDisplay(
                    title: identity?.displayLabel
                        ?? model.peerTrafficMappedIDByAircraftID[track.aircraftID]
                        ?? track.aircraftID,
                    preference: pilotDisplay.preference(for: identity?.pilotCallsign.isEmpty == false ? identity!.pilotCallsign : track.aircraftID),
                    showFullFlightTrack: identityStore.isCurrentFlightConfirmed(track.aircraftID),
                    unknown: identityStore.isUnassociated(track.aircraftID), proximityTone: tone
                )
            )
        })
    }

    private var mapTracks: [RidAircraftTrack] {
        let localByID = Dictionary(uniqueKeysWithValues: model.tracks.map { ($0.aircraftID, $0) })
        let latestPeerByID = Dictionary(
            model.peerTrafficTracks.map { ($0.aircraftID, $0) },
            uniquingKeysWith: { current, candidate in
                candidate.lastObservation.receivedAt > current.lastObservation.receivedAt
                    ? candidate
                    : current
            }
        )
        let peerPreferredIDs = Set(latestPeerByID.compactMap { aircraftID, peerTrack in
            OperationalMapTrackFreshness.prefersPeer(
                localSampleAt: localByID[aircraftID]?.lastObservation.receivedAt,
                peerSampleAt: peerTrack.lastObservation.receivedAt
            ) ? aircraftID : nil
        })
        return model.tracks.filter { !peerPreferredIDs.contains($0.aircraftID) } +
            model.peerTrafficTracks.filter { peerPreferredIDs.contains($0.aircraftID) }
    }

    private var offlineBoundaryOptions: [AppleOfflineMapPreparationView.BoundaryOption] {
        artifacts.visibleSnapshot.polygons.map {
            .init(id: "polygon:\($0.id)", title: $0.title, coordinates: $0.coordinates)
        } + artifacts.visibleSnapshot.lines.map {
            .init(id: "line:\($0.id)", title: $0.title, coordinates: $0.coordinates)
        }
    }

    private var videoPane: some View { videoPaneView(compact: false) }

    /// `compact`: the video PiP over the map shows the "Observation only" badge, a short
    /// "Waiting for stream" label when empty, the recording marker, and the video (Ken, Nov 20 / Nov 25).
    private func videoPaneView(compact: Bool) -> some View {
        ZStack {
            Color.black
            AppleStreamsGridView(
                registry: streamRegistry,
                incidentMapTitle: liveViewMapTitle,
                onIncidentMapTap: openLiveViewMapActions,
                showsSetupHeader: false,
                showsNavigationTitle: false,
                expandedSessionID: expandedStreamID,
                onSelectSession: toggleExpandedStream,
                onLongPressSession: { streamID in
                    AppleLog.info("Streams", "Manual telemetry pairing requested stream=\(streamID)")
                    pairingStreamID = streamID
                },
                onDoubleTapSession: { _, _, _ in
                    // Clue capture is the camera icon (Ken, Nov 25). A double tap
                    // opens the Desk Pod panel when BTRX is connected; never on the PiP.
                    guard !compact, btrxCenter?.openDeskPodScreenFromMap() == true else { return }
                    showDeskPodFromMap = true
                },
                onCloseSession: { streamID in
                    streamRegistry.close(streamID)
                    if expandedStreamID == streamID { expandedStreamID = nil }
                },
                onRestartStreams: onRestartStreams,
                primaryLabel: streamPrimaryLabel,
                telemetryText: streamTelemetryText,
                onCalibrationRequested: { streamID in
                    calibrationRemoteID = aircraftID(for: streamID)
                    showTakeoffCalibration = calibrationRemoteID != nil
                },
                coordinateText: streamCoordinateText,
                remoteRequesterEmail: peerCoordinator.activeRemoteVideoRequesterEmail,
                coordinateDisplayFormat: coordinateDisplayFormat,
                onCoordinateDisplayFormatChange: { coordinateDisplayFormat = $0 },
                telemetryPairingState: streamTelemetryPairingState,
                centerpointElevationFeet: centerpointElevationFeet,
                registeredDroneDesignators: identityStore.importedMappings.map(\.mappedID),
                aircraftDetailsView: {
                    AnyView(RidMappingAdminView(
                        organization: orgSettings,
                        identities: identityStore,
                        startWithAddAircraft: true
                    ))
                },
                operationalAlertOverlay: AnyView(OperationalAlertPopup(center: operationalAlerts, onMap: { layout = .map })),
                compactPip: compact
            )
            // Without video the control is always disabled; hiding it then keeps it off the
            // "Waiting for controller" placeholder on narrow screens. Not in the compact PiP.
            if videoModel.frameCount > 0, StreamTileChrome.shows(.clueButton, compactPip: compact) {
                VStack {
                    Spacer()
                    HStack {
                        Spacer()
                        Button(action: { beginSnapshotCapture() }) {
                            if capturingSnapshot {
                                ProgressView().tint(.white)
                            } else {
                                Image(systemName: "camera.fill")
                            }
                        }
                        .buttonStyle(.borderedProminent)
                        .buttonBorderShape(.circle)
                        .controlSize(.large)
                        // Greyed and not tappable while a clue is pending (until it is submitted or canceled).
                        .disabled(capturingSnapshot || model.tracks.isEmpty || pendingSnapshot != nil)
                        .accessibilityLabel("Capture clue snapshot")
                        // Keep the camera control clear of the divider in both display modes.
                        .padding(.trailing, Self.splitDividerTouchThickness + 12)
                    }
                    Spacer()
                }
                .padding(10)
            }
        }
        .onAppear {
            if videoModel.state == .idle, let streamURL { videoModel.start(url: streamURL) }
            reconcileOperationalStreamSelection()
        }
        .onChange(of: operationalStreamIDs) { _, _ in
            reconcileOperationalStreamSelection()
        }
    }

    private var operationalStreamIDs: [String] {
        streamRegistry.sessions.filter { $0.id != "demo" }.map(\.id)
    }

    private func toggleExpandedStream(_ id: String) {
        automaticallyExpandedStreamID = nil
        if expandedStreamID == id {
            expandedStreamID = nil
        } else {
            expandedStreamID = id
        }
    }

    private func reconcileOperationalStreamSelection() {
        let ids = operationalStreamIDs
        if ids.isEmpty {
            expandedStreamID = nil
            automaticallyExpandedStreamID = nil
        } else if ids.count == 1 {
            let streamID = ids[0]
            if expandedStreamID != streamID || automaticallyExpandedStreamID != nil {
                expandedStreamID = streamID
                automaticallyExpandedStreamID = streamID
            }
        } else {
            if automaticallyExpandedStreamID != nil {
                expandedStreamID = nil
                automaticallyExpandedStreamID = nil
            } else if let expandedStreamID, !ids.contains(expandedStreamID) {
                self.expandedStreamID = nil
            }
        }
    }

    private var pairingSheetPresented: Binding<Bool> {
        Binding(
            get: { pairingStreamID != nil },
            set: { if !$0 { pairingStreamID = nil } }
        )
    }

    // Every Follow control must resume the manual-viewport gate consistently.
    private func followFocusedDroneBinding(aircraftID: String? = nil) -> Binding<Bool> {
        Binding(
            get: { followFocusedDrone },
            set: { enabled in
                followFocusedDrone = enabled
                guard enabled else { return }
                // Clear the pan gate before focus so full-screen shouldFollow sees adjusted=false.
                operatorAdjustedViewport = false
                followResumeEpoch &+= 1
                if let aircraftID { focusedAircraftID = aircraftID }
                AppleLog.info("MapFocus", "Operator enabled follow aircraft=\(focusedAircraftID ?? "automatic")")
            }
        )
    }

    private func handleInitialStreamFocus(_ state: OperationalInitialStreamFocusState) {
        guard notams.mapFocusRequest == nil else { return }
        if let arrivingAircraft = viewportMemory.streamFocusArrival.observe(
            resolvedAircraftIDs: state.liveStreamAircraftIDs, flightIDs: state.liveStreamFlightIDs) {
            // Clear adjusted before assigning focus so the first full-screen update can center.
            if state.followEnabled {
                operatorAdjustedViewport = false
                followResumeEpoch &+= 1
            }
            focusedAircraftID = arrivingAircraft
            AppleLog.info("MapFocus", "Live video gained telemetry aircraft=\(arrivingAircraft)")
            return
        }
        let streams = state.liveStreamAircraftIDs.map { $0 ?? "unresolved" }.joined(separator: ",")
        let focus = state.focusedAircraftID ?? "none"
        AppleLog.info("MapFocus", "Automatic focus evaluation follow=\(state.followEnabled) adjusted=\(state.operatorAdjustedViewport) focused=\(focus) streams=\(streams)")
        if let candidate = state.candidate {
            if state.followEnabled {
                operatorAdjustedViewport = false
                followResumeEpoch &+= 1
            }
            focusedAircraftID = candidate
            AppleLog.info("MapFocus", "Selected sole live stream aircraft=\(candidate)")
        }
    }

    // Resolve from the current rendered view, including preference and binding changes.
    // A long-running task retains the view value from when that task started.
    private var initialStreamFocusState: OperationalInitialStreamFocusState {
        let tracks = streamRegistry.sessions
            .filter { $0.id != "demo" && $0.state == .live }
            .map { aircraftTrack(for: $0.id) }
        return OperationalInitialStreamFocusState(
            followEnabled: followFocusedDrone,
            focusedAircraftID: focusedAircraftID,
            operatorAdjustedViewport: operatorAdjustedViewport,
            liveStreamAircraftIDs: tracks.map { $0?.aircraftID },
            liveStreamFlightIDs: tracks.map { track in
                track.map { RidFlightID.make(aircraftID: $0.aircraftID, startedAt: $0.flightStartedAt) }
            }
        )
    }

    private func aircraftID(for streamID: String) -> String? {
        aircraftTrack(for: streamID)?.aircraftID
    }

    private func aircraftTrack(for streamID: String) -> RidAircraftTrack? {
        if let bound = streamRegistry.boundAircraftID(for: streamID),
           let track = model.tracks.first(where: { $0.aircraftID == bound }) {
            return track
        }
        let normalizedStream = streamID.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        let exact = model.tracks.filter { track in
            let identity = identityStore.identity(for: track.aircraftID)
            return track.aircraftID.uppercased() == normalizedStream
                || identity?.mappedID.uppercased() == normalizedStream
        }
        if exact.count == 1 { return exact[0] }
        return nil
    }

    private var cameraFovByAircraftID: [String: CameraFovBoundaryBearings] {
        _ = cameraTelemetryRefreshToken
        var result: [String: CameraFovBoundaryBearings] = [:]
        for session in streamRegistry.sessions {
            guard let aircraftID = aircraftID(for: session.id),
                  let telemetry = session.model.freshDJICameraTelemetry(),
                  let azimuth = telemetry.cameraAzimuthDegrees,
                  let boundaries = OperationalMapGeometry.cameraFovBoundaryBearings(
                    cameraAzimuthDegrees: azimuth,
                    horizontalFovDegrees: telemetry.horizontalFovDegrees
                  )
            else { continue }
            result[aircraftID] = boundaries
        }
        return result
    }

    private func currentCameraFootprintAttempts() -> [CameraFootprintAttempt] {
        var result: [CameraFootprintAttempt] = []
        for session in streamRegistry.sessions {
            guard let id = aircraftID(for: session.id), pilotDisplay.cameraFootprintEnabled(for: id) else { continue }
            let mapped = identityStore.identity(for: id)?.mappedID
                .trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            let designator = mapped.isEmpty ? id : mapped
            let choice = model.cameraFootprintReference(remoteID: id)
            let current = session.model.freshDJICameraTelemetry()
            let telemetry = session.model.freshCameraFootprintTelemetry()
            let position = activeSEITrackPointsByAircraftID[id]?.last
            let freshPosition = position.map { Date().timeIntervalSince($0.receivedAt) < 3 } == true
            let azimuth = telemetry?.cameraAzimuthDegrees
            let latitude = telemetry?.latitudeDegrees
            let longitude = telemetry?.longitudeDegrees
            let frameHeight = telemetry?.relativeUpMeters
            let currentHeight = current?.relativeUpMeters
            let hasTelemetry = freshPosition && azimuth != nil && latitude != nil && longitude != nil
                && frameHeight != nil && currentHeight != nil
            let scanZone = session.model.anomalyMode == .off ? nil : session.model.anomalyConfiguration.scanZone
            result.append(cameraFootprintAttempt(
                id: designator, choice: choice, hasTelemetry: hasTelemetry,
                latitude: latitude ?? 0, longitude: longitude ?? 0,
                frameHeight: frameHeight ?? 0, currentHeight: currentHeight ?? 0,
                azimuth: azimuth ?? 0, tilt: telemetry?.tiltDegrees ?? 0,
                horizontalFov: telemetry?.horizontalFovDegrees ?? 0, verticalFov: telemetry?.verticalFovDegrees ?? 0,
                scanZone: scanZone))
        }
        return result
    }

    /// Map coverage: fresh SEI camera telemetry per stream, with DEM height above ground only.
    private func mapCoverageFeed() -> (samples: [MapCoverageFeedSample], anySEI: Bool) {
        var samples: [MapCoverageFeedSample] = []
        var anySEI = false
        for session in streamRegistry.sessions {
            guard let telemetry = session.model.freshCameraFootprintTelemetry() else { continue }
            anySEI = true
            guard let id = aircraftID(for: session.id) else { continue }
            let choice = model.cameraFootprintReference(remoteID: id)
            var demAgl: Double? = nil
            if case let .ready(_, _, height, source) = choice, source == .demAgl { demAgl = height }
            let identity = identityStore.identity(for: id)
            let mapped = identity?.mappedID.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            samples.append(MapCoverageFeedSample(
                streamKey: session.id, drone: mapped.isEmpty ? id : mapped,
                pilot: identity?.pilotCallsign ?? "", telemetry: telemetry, demAglMeters: demAgl))
        }
        return (samples, anySEI)
    }

    private var activeSEITrackPointsByAircraftID: [String: [AppleSEIMapPoint]] {
        _ = cameraTelemetryRefreshToken
        let cutoff = Date().addingTimeInterval(-30)
        return seiTrackPointsByAircraftID.filter { _, points in
            points.last?.receivedAt ?? .distantPast >= cutoff
        }
    }

    private func refreshSEIMapTails(now: Date = Date()) {
        let activeAircraftIDs = Set(model.tracks.map(\.aircraftID))
        seiTrackPointsByAircraftID = seiTrackPointsByAircraftID.filter {
            activeAircraftIDs.contains($0.key)
        }
        let telemetryByAircraftID = streamRegistry.freshOperationalDJIPositionByAircraftID(
            tracks: model.tracks,
            at: now
        )
        for (aircraftID, telemetry) in telemetryByAircraftID {
            guard let latitude = telemetry.latitudeDegrees,
                  let longitude = telemetry.longitudeDegrees,
                  let track = model.tracks.first(where: { $0.aircraftID == aircraftID })
            else { continue }
            var points = seiTrackPointsByAircraftID[aircraftID, default: []]
            guard points.last?.receivedAt != telemetry.receivedAt else { continue }
            points.append(AppleSEIMapPoint(
                latitude: latitude,
                longitude: longitude,
                altitudeMeters: track.lastObservation.altitudeMeters,
                courseDegrees: telemetry.courseDegrees,
                receivedAt: telemetry.receivedAt
            ))
            peerCoordinator.observeSEITraffic(
                remoteID: aircraftID,
                mappedID: aircraftID,
                latitude: latitude,
                longitude: longitude,
                altitudeMeters: track.lastObservation.altitudeMeters,
                relativeUpMeters: telemetry.relativeUpMeters,
                headingDegrees: telemetry.courseDegrees,
                sampledAt: telemetry.receivedAt,
                altitudeSampledAt: track.lastObservation.receivedAt
            )
            if points.count > 10_000 {
                points.removeFirst(points.count - 10_000)
            }
            seiTrackPointsByAircraftID[aircraftID] = points
        }
    }

    private func streamTelemetryText(_ streamID: String) -> String? {
        guard let aircraftID = aircraftID(for: streamID),
              model.tracks.contains(where: { $0.aircraftID == aircraftID })
        else {
            return model.tracks.isEmpty ? nil : "Long-press to pair"
        }
        let identity = identityStore.identity(for: aircraftID)
        let label = identity?.displayLabel ?? aircraftID
        let altitude = model.altitudeDisplayByAircraftID[aircraftID]
        let heading = model.tracks
            .first(where: { $0.aircraftID == aircraftID })?
            .lastObservation.headingDegrees
        return OperationalAircraftDisplay.streamHeader(
            designator: label,
            atoFeet: altitude?.atoFeet,
            aglFeet: altitude?.aglFeet,
            aglStale: altitude?.aglStale == true,
            rangeFeet: altitude?.rangeFeet,
            headingDegrees: heading,
            aol: altitude?.aol,atoStatus:altitude?.atoStatus ?? .unknown,aglStatus:altitude?.aglStatus ?? .unknown,telemetryStale:altitude?.positionStale == true,
            droneKey: aircraftID
        )
    }

    private func streamPrimaryLabel(_ streamID: String) -> String? {
        guard let aircraftID = aircraftID(for: streamID) else { return nil }
        return identityStore.identity(for: aircraftID)?.displayLabel ?? aircraftID
    }

    private var coordinateDisplayFormat: OperationalCoordinateDisplayFormat {
        get { OperationalCoordinateDisplayFormat.restored(from: coordinateDisplayFormatRaw) }
        nonmutating set { coordinateDisplayFormatRaw = newValue.rawValue }
    }

    private func streamCoordinateText(_ streamID: String) -> String? {
        guard let aircraftID = aircraftID(for: streamID),
              let observation = model.tracks.first(where: { $0.aircraftID == aircraftID })?.lastObservation
        else { return nil }
        return OperationalCoordinateFormatter.format(
            latitude: observation.latitude,
            longitude: observation.longitude,
            as: coordinateDisplayFormat
        )
    }

    private func streamTelemetryPairingState(_ streamID: String) -> AppleStreamTelemetryPairingState {
        if aircraftID(for: streamID) != nil { return .paired }
        let embedded = streamRegistry.sessions.first { $0.id == streamID }?.model.freshDJICameraTelemetry() != nil
        return model.tracks.isEmpty && !embedded ? .noTelemetry : .available
    }

    private func centerpointElevationFeet(_ streamID: String) async -> OperationalCenterpointElevation.Sample? {
        guard let aircraftID = aircraftID(for: streamID),
              let observation = model.tracks.first(where: { $0.aircraftID == aircraftID })?.lastObservation
        else { return nil }
        let camera = streamRegistry.sessions.first(where: { $0.id == streamID })?.model.freshDJICameraTelemetry()
        let altitude = model.altitudeDisplayByAircraftID[aircraftID]
        return await model.centerpointElevationFeet(streamID: streamID, observation: observation,
            headingDegrees: camera?.cameraAzimuthDegrees,
            aglMeters: altitude?.aglStatus == .available ? altitude?.aglFeet.map { $0 / 3.28084 } : nil,
            gimbalAngleDegrees: camera?.tiltDegrees)
    }

    private func beginSnapshotCapture(
        streamID requestedStreamID: String? = nil,
        zoomScale: Double = 1,
        normalizedPan: CGPoint = .zero
    ) {
        // One snapshot at a time: the camera control is disabled while a clue is pending; a
        // double tap meanwhile is ignored.
        guard !capturingSnapshot, pendingSnapshot == nil else {
            AppleLog.info("Clue", "Snapshot ignored: a clue is pending")
            return
        }
        let session = requestedStreamID.flatMap { requested in
            streamRegistry.sessions.first(where: { $0.id == requested })
        } ?? streamRegistry.focusedSession
        guard !model.tracks.isEmpty else {
            clueError = "No active aircraft is available to associate with this snapshot."
            return
        }
        let streamID = session.id
        guard let defaultAircraftID = aircraftID(for: streamID) else {
            clueError = "Long-press stream \(streamID) and pair it with a drone before capturing a clue."
            return
        }
        guard let captureTrack = model.tracks.first(where: { $0.aircraftID == defaultAircraftID }) else {
            clueError = "The paired aircraft telemetry is no longer available."
            return
        }
        let ridCaptureObservation = captureTrack.lastObservation
        let captureAltitudeDisplay = model.altitudeDisplayByAircraftID[defaultAircraftID]
        // Telemetry as of the capture; the form never reads live aircraft state.
        let tracksAtCapture = model.tracks
        let altitudeDisplaysAtCapture = model.altitudeDisplayByAircraftID
        // Copy points off the live track before leaving Main — do not map the full history here.
        let captureTrackPoints = captureTrack.points
        let captureStarted = Date()
        AppleLog.info("Clue", "Clue capture stage=tap aircraft=\(defaultAircraftID) stream=\(streamID)")
        capturingSnapshot = true
        Task {
            defer { capturingSnapshot = false }
            do {
                // JPEG encode has a hard timeout; never wait on decoder recovery/bind for form open.
                let snapshot = try await session.model.captureSnapshot(
                    zoomScale: zoomScale,
                    normalizedPan: normalizedPan,
                    encodeTimeoutSeconds: 0.45
                )
                let frameTelemetry = snapshot.djiCameraTelemetry.flatMap { telemetry in
                    let age = snapshot.capturedAt.timeIntervalSince(telemetry.receivedAt)
                    return age >= 0 && age <= 3 ? telemetry : nil
                }
                let completeSEITelemetry = frameTelemetry.flatMap { telemetry -> AppleDJICameraTelemetry? in
                    guard telemetry.latitudeDegrees != nil,
                          telemetry.longitudeDegrees != nil,
                          telemetry.relativeUpMeters?.isFinite == true,
                          telemetry.referenceLatitudeDegrees != nil,
                          telemetry.referenceLongitudeDegrees != nil
                    else { return nil }
                    return telemetry
                }
                let seiRelativeAltitude = completeSEITelemetry.map {
                    ($0.referenceAltitudeMeters ?? 0) + ($0.relativeUpMeters ?? 0)
                }
                let captureReceivedMs = ClueBindingPoint.milliseconds(snapshot.capturedAt)
                let captureTimeMs = snapshot.droneCapturedAtMs ?? captureReceivedMs
                let framePosition = completeSEITelemetry.flatMap { telemetry -> ClueBindingFramePosition? in
                    guard let latitude = telemetry.latitudeDegrees, let longitude = telemetry.longitudeDegrees else { return nil }
                    return ClueBindingFramePosition(latitude: latitude, longitude: longitude)
                }
                let flightID = model.liveFlightID(aircraftID: defaultAircraftID)
                // Bind entirely off MainActor. ClueHardTimeout.race takes an eager fallback value —
                // evaluating it on Main under MapKit/video load delayed form-open by seconds.
                let bindAircraftID = defaultAircraftID
                let bindCaptureSource: String = snapshot.droneCapturedAtMs == nil ? "app-receive" : "stream-pts"
                let provisionalBinding = await Task.detached(priority: .userInitiated) {
                    let fallbackPoints = captureTrackPoints.map(ClueBindingPoint.init(trackPoint:))
                    let quickFallbackPoints = Array(fallbackPoints.suffix(32))
                    return await ClueHardTimeout.race(
                        milliseconds: 100,
                        operation: {
                            ClueBinder.bind(
                                aircraftID: bindAircraftID,
                                flightID: flightID,
                                captureTimeMs: captureTimeMs,
                                captureTimeSource: bindCaptureSource,
                                captureReceivedAtMs: captureReceivedMs,
                                points: fallbackPoints,
                                framePosition: framePosition,
                                originIsWaypoint: framePosition == nil
                            )
                        },
                        fallback: ClueBinder.bind(
                            aircraftID: bindAircraftID,
                            flightID: flightID,
                            captureTimeMs: captureTimeMs,
                            captureTimeSource: bindCaptureSource,
                            captureReceivedAtMs: captureReceivedMs,
                            points: quickFallbackPoints,
                            framePosition: framePosition,
                            originIsWaypoint: framePosition == nil
                        )
                    )
                }.value
                let waypointOrigin = framePosition == nil ? provisionalBinding.nearest : nil
                let captureObservation = RidObservation(
                    source: ridCaptureObservation.source,
                    aircraftId: ridCaptureObservation.aircraftId,
                    receivedAt: ridCaptureObservation.receivedAt,
                    latitude: completeSEITelemetry?.latitudeDegrees ?? waypointOrigin?.latitude ?? ridCaptureObservation.latitude,
                    longitude: completeSEITelemetry?.longitudeDegrees ?? waypointOrigin?.longitude ?? ridCaptureObservation.longitude,
                    altitudeMeters: seiRelativeAltitude ?? waypointOrigin?.altitudeMeters ?? ridCaptureObservation.altitudeMeters,
                    heightMeters: ridCaptureObservation.heightMeters,
                    heightReference: ridCaptureObservation.heightReference,
                    horizontalAccuracyCode: ridCaptureObservation.horizontalAccuracyCode,
                    headingDegrees: ridCaptureObservation.headingDegrees,
                    speedMetersPerSecond: ridCaptureObservation.speedMetersPerSecond,
                    operatorLatitude: ridCaptureObservation.operatorLatitude,
                    operatorLongitude: ridCaptureObservation.operatorLongitude,
                    signalStrengthDbm: ridCaptureObservation.signalStrengthDbm,
                    droneScoutRelay: ridCaptureObservation.droneScoutRelay
                )
                let captureGimbalPitch = frameTelemetry?.tiltDegrees
                let captureHeading = OperationalClueGeometry.selectedHeading(
                    cameraAzimuthDegrees: frameTelemetry?.cameraAzimuthDegrees,
                    videoCourseDegrees: frameTelemetry?.courseDegrees,
                    cameraYawDegrees: nil,
                    streamHeadingDegrees: nil,
                    ridHeadingDegrees: captureObservation.headingDegrees,
                    derivedHeadingDegrees: OperationalMapGeometry.travelBearingDegrees(
                        points: captureTrackPoints
                    )
                )
                var reportTelemetry = OperationalClueReportTelemetry(
                    observation: ridCaptureObservation,
                    aglMeters: captureAltitudeDisplay?.aglFeet.map { $0 * 0.3048 },
                    atoMeters: captureAltitudeDisplay?.atoFeet.map { $0 * 0.3048 }
                )
                reportTelemetry.headingDegrees = ridCaptureObservation.headingDegrees
                    ?? OperationalMapGeometry.travelBearingDegrees(points: captureTrackPoints)
                if let frameTelemetry {
                    reportTelemetry.rawTiltDegrees = frameTelemetry.rawTiltDegrees
                    reportTelemetry.calibratedTiltDegrees = frameTelemetry.tiltDegrees
                    reportTelemetry.rawAzimuthDegrees = frameTelemetry.rawAzimuthCandidateDegrees
                    reportTelemetry.horizontalFovDegrees = frameTelemetry.horizontalFovDegrees
                    reportTelemetry.verticalFovDegrees = frameTelemetry.verticalFovDegrees
                    reportTelemetry.source = "dji-sei-245"
                    reportTelemetry.confidence = 0.95
                    reportTelemetry.timestampMicroseconds = frameTelemetry.sourceTimestampMicroseconds
                }
                if let completeSEITelemetry {
                    reportTelemetry.seiLatitude = completeSEITelemetry.latitudeDegrees
                    reportTelemetry.seiLongitude = completeSEITelemetry.longitudeDegrees
                    reportTelemetry.relativeUpMeters = completeSEITelemetry.relativeUpMeters
                    reportTelemetry.referenceLatitude = completeSEITelemetry.referenceLatitudeDegrees
                    reportTelemetry.referenceLongitude = completeSEITelemetry.referenceLongitudeDegrees
                    reportTelemetry.referenceAltitudeMeters = completeSEITelemetry.referenceAltitudeMeters
                }
                let captureAGLMeters = captureAltitudeDisplay?.aglStale == true
                    ? nil
                    : captureAltitudeDisplay?.aglFeet.map { $0 * 0.3048 }
                let captureATOMeters = captureAltitudeDisplay?.atoFeet.map { $0 * 0.3048 }
                    ?? (ridCaptureObservation.heightReference == .takeoff
                        ? ridCaptureObservation.heightMeters : nil)
                let frozenProjectionHeight = OperationalClueGeometry.selectedProjectionHeight(
                    freshAGLMeters: captureAGLMeters,
                    atoMeters: captureATOMeters,
                    validatedDJIRelativeUpMeters: completeSEITelemetry?.relativeUpMeters
                )
                let demAltitudeReference = completeSEITelemetry == nil
                    ? model.clueDemAltitudeReference(aircraftID: defaultAircraftID)
                    : nil
                pendingSnapshot = PendingClueSnapshot(
                    snapshot: snapshot,
                    defaultAircraftID: defaultAircraftID,
                    gimbalAngleDegrees: OperationalClueGeometry.selectedGimbalAngleDegrees(
                        streamPitchDegrees: captureGimbalPitch
                    ),
                    gimbalAngleConfirmed: captureGimbalPitch != nil,
                    observation: captureObservation,
                    altitudeDisplay: captureAltitudeDisplay,
                    heading: captureHeading,
                    djiCameraTelemetry: completeSEITelemetry,
                    reportTelemetry: reportTelemetry,
                    binding: provisionalBinding,
                    tracksAtCapture: tracksAtCapture,
                    altitudeDisplaysAtCapture: altitudeDisplaysAtCapture,
                    frozenProjectionHeight: frozenProjectionHeight,
                    demAltitudeReference: demAltitudeReference,
                    showCrosshairCoordinates: session.model.crosshairReadoutActive && frameTelemetry != nil
                )
                AppleLog.info(
                    "Clue",
                    "Clue capture stage=form-open elapsedMs=\(Int(Date().timeIntervalSince(captureStarted) * 1_000)) " +
                        "aircraft=\(defaultAircraftID) imageReady=jpeg " +
                        "height=\(frozenProjectionHeight.map { String(format: "%.1f(%@)", $0.meters, $0.sourceLabel) } ?? "nil") " +
                        "demRef=\(demAltitudeReference != nil)"
                )
                AppleLog.info("Clue", "Snapshot bound aircraft=\(defaultAircraftID) \(ClueBindingText.formSummary(provisionalBinding)) " +
                    "captureSource=\(provisionalBinding.captureTimeSource) origin=\(framePosition == nil ? "waypoint" : "frame") " +
                    "height=\(frozenProjectionHeight.map { String(format: "%.1f(%@)", $0.meters, $0.sourceLabel) } ?? "nil") " +
                    "demRef=\(demAltitudeReference != nil)")
                // Refine binding off the form-open path; ClueSubmissionView refreshes while open.
                Task {
                    _ = await model.bindingPoints(aircraftID: defaultAircraftID, captureTimeMs: captureTimeMs)
                    AppleLog.info(
                        "Clue",
                        "Clue capture stage=bind elapsedMs=\(Int(Date().timeIntervalSince(captureStarted) * 1_000)) aircraft=\(defaultAircraftID)"
                    )
                }
            } catch {
                clueError = error.localizedDescription
                AppleLog.error(
                    "Clue",
                    "Clue capture stage=failed elapsedMs=\(Int(Date().timeIntervalSince(captureStarted) * 1_000)) error=\(error.localizedDescription)"
                )
            }
        }
    }

    private static func demoClueSnapshot() -> AppleVideoSnapshot? {
        let renderer = UIGraphicsImageRenderer(size: CGSize(width: 960, height: 540))
        let image = renderer.image { context in
            UIColor(red: 0.05, green: 0.12, blue: 0.20, alpha: 1).setFill()
            context.fill(CGRect(x: 0, y: 0, width: 960, height: 540))
            UIColor.systemOrange.setFill()
            context.cgContext.fillEllipse(in: CGRect(x: 385, y: 175, width: 190, height: 190))
            let text = "RID2Caltopo Snapshot"
            text.draw(
                at: CGPoint(x: 310, y: 390),
                withAttributes: [
                    .font: UIFont.boldSystemFont(ofSize: 32),
                    .foregroundColor: UIColor.white,
                ]
            )
        }
        guard let jpeg = image.jpegData(compressionQuality: 0.85) else { return nil }
        return AppleVideoSnapshot(
            jpegData: jpeg,
            capturedAt: Date(),
            width: 960,
            height: 540,
            frameSequence: 0,
            sourceTimestampMicroseconds: nil,
            djiCameraTelemetry: nil
        )
    }

    /// The video PiP in the coordinates of the map overlay `g` (nil when no PiP is over the map).
    private func btrxPipObstacle(in g: GeometryProxy) -> CGRect? {
        guard layout == .mapPrimary, let videoPipFrame else { return nil }
        let origin = g.frame(in: .named(Self.mapVideoSpace)).origin
        return videoPipFrame.offsetBy(dx: -origin.x, dy: -origin.y)
    }

    private func insetFrame<Content: View>(
        size: CGSize,
        reportsFrame: Bool = false,
        onTap: @escaping () -> Void,
        @ViewBuilder content: () -> Content
    ) -> some View {
        let fullFrameAspectRatio = size.height > 0
            ? Double(size.width / size.height)
            : OperationalPipSizing.aspectRatio
        let insetSize = OperationalPipSizing.insetSize(
            containerWidth: size.width,
            containerHeight: size.height,
            insetFraction: videoPipInsetFraction,
            aspectRatio: fullFrameAspectRatio
        )
        let maximumInsetWidth = max(1, Double(size.width) - OperationalPipSizing.framePadding)

        return ZStack(alignment: .topLeading) {
            content()
            Color.clear
                .contentShape(Rectangle())
                .onTapGesture(perform: onTap)
                .simultaneousGesture(
                    LongPressGesture(minimumDuration: 0.5)
                        .onEnded { _ in pipEditorMode.toggle() }
                )
            if pipEditorMode {
                ZStack {
                    Color.accentColor.opacity(0.85)
                    Image(systemName: "arrow.up.left.and.arrow.down.right")
                        .font(.headline)
                        .foregroundStyle(.white)
                }
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
                .gesture(
                    DragGesture()
                        .onChanged { value in
                            if pipResizeDragStartFraction == nil {
                                pipResizeDragStartFraction = videoPipInsetFraction
                            }
                            let start = pipResizeDragStartFraction
                                ?? OperationalPipSizing.defaultInsetFraction
                            let delta = (-Double(value.translation.width) - Double(value.translation.height))
                                / maximumInsetWidth
                            videoPipInsetFraction = OperationalPipSizing.clampInsetFraction(start + delta)
                        }
                        .onEnded { _ in pipResizeDragStartFraction = nil }
                )
                .accessibilityLabel("Resize picture in picture")
                .accessibilityHint("Drag diagonally to resize")
            }
        }
            .frame(width: insetSize.width, height: insetSize.height)
            .background(.black)
            .clipShape(RoundedRectangle(cornerRadius: 10))
            .overlay(
                RoundedRectangle(cornerRadius: 10)
                    .stroke(pipEditorMode ? Color.accentColor : .white.opacity(0.8), lineWidth: 2)
            )
            .shadow(radius: 5)
            .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.mapVideoSpace)) } action: { frame in
                if reportsFrame { videoPipFrame = frame }
            }
            .onDisappear { if reportsFrame { videoPipFrame = nil } }
            .padding(12)
    }

    private var androidLiveViewStatusBar: some View {
        VStack(spacing: 0) {
            ScrollView(.horizontal) {
                HStack(spacing: 10) { liveViewStatusItems }
            }
            .scrollIndicators(.visible)
            .scrollIndicatorsFlash(onAppear: true)
            .font(.caption.monospacedDigit())
            .padding(.horizontal)
            .padding(.vertical, 6)
            if let btrxCenter { BtrxFailStripView(center: btrxCenter) }
            if let btrxCenter { BtrxFirmwareRows(center: btrxCenter, session: btrxCenter.ota, place: .map) }
        }
        .background(.regularMaterial)
    }

    @ViewBuilder
    private var liveViewStatusItems: some View {
        // Ken, Nov 25: no status-row REC chip; the marker on the stream tile (and the
        // compact PiP) is adequate. Left off even if the map is full screen with the PiP
        // hidden: prefer no second chrome location.
        if let btrxCenter { BtrxMapStatusChip(center: btrxCenter) }
        AppleProximityStatusChip(center: proximityAlerts, onSettings: onProximitySettings)
        operationalStatusChip(conciseAirspaceOrNotamChipLabel, tone: usesAirspaceRestrictionStatus ? airspaceTone : notamTone) {
            if usesAirspaceRestrictionStatus { showAirspace = true }
            else if btrxCenter?.bearingOn == true && !BtrxRc39Display.showNotamWhileBtrx { return }
            else { showNotams = true }
        }
        operationalStatusChip(OperationalStatusChipText.land(severity: landRestrictions.state.severity, detailedLabel: landRestrictions.state.chipLabel), tone: landRestrictionTone) {
            showLandRestrictions = true
        }
        Button(action: openLiveViewMapActions) {
            AppleOperationalStatusChipLabel(
                title: liveViewMapTitle,
                tone: .accent
            )
        }
        .buttonStyle(.plain)
        .contentShape(Rectangle())
        .accessibilityLabel("Incident map")
        .accessibilityValue(liveViewMapTitle)
        if clueStore.pendingUploadCount > 0 {
            operationalStatusChip(
                "\(clueStore.pendingUploadCount) clue\(clueStore.pendingUploadCount == 1 ? "" : "s") pending",
                tone: .caution
            ) {
                showPendingClueUploads = true
            }
            .accessibilityLabel("Pending clue uploads")
            .accessibilityValue("\(clueStore.pendingUploadCount)")
        }
    }

    private var usesAirspaceRestrictionStatus: Bool {
        !notams.state.visible || airspace.state.severity != .normal
    }

    private var liveViewMapTitle: String {
        let name = OperationalIncidentSelection.name(mapID: caltopoConfiguration.mapID,
            mapTitle: caltopoSettings.displayMapTitle, standaloneName: orgSettings.standaloneIncidentName)
        return caltopoConfiguration.mapID.isEmpty ? "No map" : name
    }

    private func openLiveViewMapActions() { onMapStatusTap() }

    private var conciseAirspaceOrNotamChipLabel: String {
        if usesAirspaceRestrictionStatus {
            return OperationalStatusChipText.airspace(
                severity: airspace.state.severity,
                detailedLabel: airspace.state.chipLabel
            )
        }
        return OperationalStatusChipText.notam(
            severity: notams.state.chipSeverity,
            detailedLabel: notams.state.chipLabel
        )
    }

    private func operationalStatusChip(
        _ title: String,
        tone: AppleOperationalStatusChipTone,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            AppleOperationalStatusChipLabel(title: title, tone: tone)
        }
        .buttonStyle(.plain)
    }

    private var notamTone: AppleOperationalStatusChipTone {
        switch notams.state.chipSeverity {
        case .danger: .danger
        case .caution: .caution
        case .normal: .neutral
        case .neutral: .neutral
        }
    }

    private var airspaceTone: AppleOperationalStatusChipTone {
        switch airspace.state.severity {
        case .danger: .danger
        case .caution: .caution
        case .normal: .neutral
        case .neutral: .neutral
        }
    }

    private var landRestrictionTone: AppleOperationalStatusChipTone {
        switch landRestrictions.state.severity {
        case .danger: .danger
        case .caution: .caution
        case .normal: .neutral
        case .neutral: .neutral
        }
    }

    private var workspaceAboutChip: some View {
        Button(action: onAbout) {
            Text("RID2Caltopo").font(.subheadline).lineLimit(1)
                .fixedSize(horizontal: true, vertical: false)
                .padding(.horizontal, 10).padding(.vertical, 7)
                .overlay(Capsule().stroke(.secondary, lineWidth: 1))
        }
        .buttonStyle(.plain)
        .frame(minHeight: 44)
        .accessibilityLabel("About RID2Caltopo")
    }

    private var workspaceTopBarActions: some View {
        HStack(spacing: 4) {
            fullScreenButton(entering: true)
            pipToggleButton.tint(videoPipEnabled ? Color.accentColor : Color.secondary)
            AppleAlertStatusBell(center: alertBell)
            bridgeNavigationButton
            workspaceMenu
        }
        .fixedSize(horizontal: true, vertical: false)
    }

    private var workspaceTopBar: some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                workspaceAboutChip
                Spacer(minLength: 8)
                workspaceTopBarActions
            }
            VStack(alignment: .leading, spacing: 0) {
                workspaceAboutChip
                ViewThatFits(in: .horizontal) {
                    workspaceTopBarActions.frame(maxWidth: .infinity, alignment: .trailing)
                    ScrollView(.horizontal) { workspaceTopBarActions }
                        .defaultScrollAnchor(.trailing)
                }
            }
        }
        .padding(.horizontal, 8)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(.regularMaterial)
    }

    /// Full-screen controls occupy their own strip above the video instead of floating
    /// over it, so they can never cover the observation-only safety notice at the top
    /// of each stream tile, at any width, orientation, or multitasking size.
    private var fullScreenControlBar: some View {
        HStack(spacing: 8) {
            workspaceAboutChip
            Spacer(minLength: 8)
            HStack(spacing: 4) {
                fullScreenButton(entering: false)
                pipToggleButton.tint(videoPipEnabled ? Color.accentColor : Color.secondary)
                AppleAlertStatusBell(center: alertBell)
                bridgeNavigationButton
            }
            .fixedSize(horizontal: true, vertical: false)
        }
        .padding(.horizontal, 8)
        .frame(maxWidth: .infinity)
        .background(.regularMaterial)
    }

    // Icon toggles shared by the toolbar and the full-screen strip. Android shows the text
    // chips "Enter FS"/"Exit FS" and "PiP:On"/"PiP:Off" (StreamsScreen.kt) with no icons.
    private func fullScreenButton(entering: Bool) -> some View {
        let title = entering ? "Enter full screen" : "Exit full screen"
        return Button { fullScreenDividerAdjusted = false; streamsFullScreen = entering } label: {
            Label(
                title,
                systemImage: entering
                    ? "arrow.up.left.and.arrow.down.right"
                    : "arrow.down.right.and.arrow.up.left"
            )
            .labelStyle(.iconOnly)
            .frame(minWidth: 24, minHeight: 24)
        }
        .frame(minWidth: 44, minHeight: 44)
        .contentShape(Rectangle())
        .accessibilityLabel(title)
        .help(title)
    }

    /// Filled symbol and accent tint when the picture-in-picture map is on; outline and
    /// neutral tint when it is off.
    private var pipToggleButton: some View {
        Button {
            videoPipEnabled.toggle()
            if !videoPipEnabled { pipEditorMode = false }
            applyPipPreference()
        } label: {
            Label("Picture-in-picture map", systemImage: videoPipEnabled ? "pip.fill" : "pip")
                .labelStyle(.iconOnly)
                .frame(minWidth: 24, minHeight: 24)
        }
        .frame(minWidth: 44, minHeight: 44)
        .contentShape(Rectangle())
        .accessibilityLabel("Picture-in-picture map")
        .accessibilityValue(videoPipEnabled ? "On" : "Off")
        .accessibilityHint(videoPipEnabled ? "Turns picture in picture off" : "Turns picture in picture on")
        .accessibilityAddTraits(videoPipEnabled ? .isSelected : [])
        .help(videoPipEnabled ? "Turn picture-in-picture map off" : "Turn picture-in-picture map on")
    }

    private var bridgeNavigationButton: some View {
        HStack(spacing: 0) {
        Button {
            onReturnToMain()
        } label: {
            BridgeSignalIndicator(rssi: bridgeSignalStrengthDbm)
                .fixedSize(horizontal: true, vertical: false)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Aircraft and Reception; bridge \(bridgeSignalStrengthDbm.map(String.init) ?? "unavailable")")
        .accessibilityIdentifier("bridge-bluetooth-stats")
        }
    }

    private func applyPipPreference() {
        if !videoPipEnabled { pipEditorMode = false }
        layout = layout.withPictureInPicture(videoPipEnabled)
    }

}

struct BridgeSignalIndicator: View {
    @AppStorage(DisplayUnits.storageKey) private var displayUnitsPreference = DisplayUnits.imperial.rawValue
    let rssi: Int?

    var body: some View {
        HStack(spacing: 5) {
            ZStack {
                Text("Bridge -100").hidden().accessibilityHidden(true)
                Text("Bridge \(rssi.map(String.init) ?? "—")")
            }
            .font(.caption2.monospacedDigit())
            .fixedSize(horizontal: true, vertical: false)
            HStack(alignment: .bottom, spacing: 2) {
                ForEach(0 ..< 4, id: \.self) { index in
                    RoundedRectangle(cornerRadius: 1)
                        .fill(index < filledBarCount ? filledColor : Color.secondary.opacity(0.2))
                        .frame(width: 4, height: CGFloat(5 + index * 4))
                }
            }
            .frame(height: 18, alignment: .bottom)
        }
        .padding(.horizontal, 7)
        .padding(.vertical, 5)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 9))
        .frame(minHeight: 44)
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Bridge signal strength")
        .accessibilityValue(rssi.map { "\($0) decibels milliwatt" } ?? "not detected")
    }

    private var filledBarCount: Int {
        guard let rssi else { return 0 }
        if rssi >= -60 { return 4 }
        if rssi >= -70 { return 3 }
        if rssi >= -80 { return 2 }
        if rssi >= -90 { return 1 }
        return 0
    }

    private var filledColor: Color {
        switch filledBarCount {
        case 1: .red
        case 2: .yellow
        default: .green
        }
    }
}

private struct BadTileRemovalView: View {
    @AppStorage(DisplayUnits.storageKey) private var displayUnitsPreference = DisplayUnits.imperial.rawValue
    let selection: AppleCachedMapTileSelection
    let onRemove: (Bool) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var quarantineMatchingHash = true

    var body: some View {
        NavigationStack {
            Form {
                Section("Remove Bad Tile?") {
                    LabeledContent("Tile", value: "z=\(selection.zoom) x=\(selection.x) y=\(selection.y)")
                    LabeledContent("Hash", value: String(selection.hash.prefix(12)) + "…")
                    Toggle("Also quarantine same-hash tiles", isOn: $quarantineMatchingHash)
                }
                Section {
                    Button("Remove", role: .destructive) {
                        onRemove(quarantineMatchingHash)
                    }
                }
            }
            .navigationTitle("Remove Bad Tile")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium])
    }
}

private struct StreamAircraftPairingView: View {
    @AppStorage(DisplayUnits.storageKey) private var displayUnitsPreference = DisplayUnits.imperial.rawValue
    let streamID: String
    let tracks: [RidAircraftTrack]
    @ObservedObject var identityStore: AppleDroneConfirmationStore
    let selectedAircraftID: String?
    let onConfirm: (RidAircraftIdentity) -> Void
    let onSelect: (String) -> Void
    let onUnpair: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var pendingMismatchedTrack: RidAircraftTrack?
    @State private var setupRemoteID: String?

    var body: some View {
        NavigationStack {
            List {
                Section("Stream \(streamID)") {
                    if tracks.isEmpty {
                        ContentUnavailableView(
                            "No drones available",
                            systemImage: "airplane.slash",
                            description: Text("Wait for a Remote ID update, then try again.")
                        )
                    } else {
                        ForEach(orderedTracks) { track in
                            let isClosestMatch = track.aircraftID == closestMatchAircraftID
                            Button {
                                if identityStore.isUnassociated(track.aircraftID) &&
                                    !identityStore.importedMappings.contains(where: { $0.remoteID == track.aircraftID || $0.mappedID.caseInsensitiveCompare(streamID) == .orderedSame }) {
                                    setupRemoteID = track.aircraftID
                                } else if pairingMatchesStream(track) {
                                    onSelect(track.aircraftID)
                                } else {
                                    pendingMismatchedTrack = track
                                }
                            } label: {
                                HStack {
                                    VStack(alignment: .leading) {
                                        Text(identityStore.identity(for: track.aircraftID)?.mappedID ?? track.aircraftID)
                                        Text(track.aircraftID)
                                            .font(.caption.monospaced())
                                            .foregroundStyle(.secondary)
                                    }
                                    Spacer()
                                    if isClosestMatch {
                                        Text("Closest match")
                                            .font(.caption)
                                            .fontWeight(.semibold)
                                            .foregroundStyle(Color.accentColor)
                                    }
                                    if selectedAircraftID == track.aircraftID {
                                        Image(systemName: "checkmark")
                                    }
                                }
                                .padding(.vertical, 6)
                                .overlay {
                                    if isClosestMatch {
                                        RoundedRectangle(cornerRadius: 8)
                                            .stroke(Color.accentColor, lineWidth: 2)
                                    }
                                }
                            }
                        }
                    }
                }
                if selectedAircraftID != nil {
                    Section {
                        Button("Unpair Stream", role: .destructive, action: onUnpair)
                    }
                }
                CrosshairConfigurationSection()
                Section {
                    Text("Pairing lasts for the current app session. Use the stream designator configured in the aircraft profile whenever possible so RID2Caltopo can match it automatically.")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            }
            .navigationDestination(item: $setupRemoteID) { remoteID in
                DroneConfirmationView(remoteID: remoteID, existing: identityStore.identity(for: remoteID), identityStore: identityStore,
                    onConfirm: { identity in onSelect(remoteID); onConfirm(identity) },
                    onIgnore: { identityStore.ignore(remoteID); onSelect(remoteID) }, bootstrapDesignator: streamID)
            }
            .onChange(of: tracks.map(\.aircraftID)) { _, activeIDs in
                if let setupRemoteID, !activeIDs.contains(setupRemoteID) { self.setupRemoteID = nil }
            }
            .navigationTitle("Pair Stream")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
            .alert(
                "Stream Designator Mismatch",
                isPresented: Binding(
                    get: { pendingMismatchedTrack != nil },
                    set: { if !$0 { pendingMismatchedTrack = nil } }
                ),
                presenting: pendingMismatchedTrack
            ) { track in
                Button("Cancel", role: .cancel) { pendingMismatchedTrack = nil }
                Button("Pair Anyway") {
                    pendingMismatchedTrack = nil
                    onSelect(track.aircraftID)
                }
            } message: { track in
                Text(
                    "Stream “\(streamID)” does not match the drone designator “\(displayName(for: track))”. "
                    + "Change the controller's RTMP stream designator to “\(displayName(for: track))” "
                    + "so other tablets can match it automatically. Pair anyway only if you have "
                    + "positively identified this video source."
                )
            }
        }
    }

    private var closestMatchAircraftID: String? {
        OperationalStreamDesignatorMatch.closestCandidateID(
            streamDesignator: streamID,
            candidates: tracks.map { track in
                OperationalStreamDesignatorCandidate(
                    id: track.aircraftID,
                    designator: displayName(for: track)
                )
            }
        )
    }

    private var orderedTracks: [RidAircraftTrack] {
        let closestAircraftID = closestMatchAircraftID
        return tracks.sorted { left, right in
            let leftIsClosest = left.aircraftID == closestAircraftID
            let rightIsClosest = right.aircraftID == closestAircraftID
            if leftIsClosest != rightIsClosest { return leftIsClosest }
            return displayName(for: left).localizedCaseInsensitiveCompare(displayName(for: right))
                == .orderedAscending
        }
    }

    private func pairingMatchesStream(_ track: RidAircraftTrack) -> Bool {
        let stream = normalized(streamID)
        return stream == normalized(track.aircraftID)
            || stream == normalized(identityStore.identity(for: track.aircraftID)?.mappedID ?? "")
    }

    private func displayName(for track: RidAircraftTrack) -> String {
        identityStore.identity(for: track.aircraftID)?.mappedID ?? track.aircraftID
    }

    private func normalized(_ value: String) -> String {
        value.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
    }
}

private struct PendingClueSnapshot: Identifiable {
    let id = UUID()
    let snapshot: AppleVideoSnapshot
    let showCrosshairCoordinates: Bool
    let defaultAircraftID: String
    let gimbalAngleDegrees: Double
    let gimbalAngleConfirmed: Bool
    let observation: RidObservation
    let altitudeDisplay: OperationalAircraftAltitudeDisplay?
    let heading: OperationalClueHeadingSelection
    let djiCameraTelemetry: AppleDJICameraTelemetry?
    let reportTelemetry: OperationalClueReportTelemetry
    /// Binding of the default aircraft computed at capture.
    let binding: ClueBinding?
    let tracksAtCapture: [RidAircraftTrack]
    let altitudeDisplaysAtCapture: [String: OperationalAircraftAltitudeDisplay]
    /// Capture-time projection height (may be nil when AGL/ATO are pending).
    let frozenProjectionHeight: OperationalClueProjectionHeightSelection?
    /// DEM datum for recovering height when SEI/AGL are absent (Android parity).
    let demAltitudeReference: ClueDemAltitudeReference?

    init(
        snapshot: AppleVideoSnapshot,
        defaultAircraftID: String,
        gimbalAngleDegrees: Double,
        gimbalAngleConfirmed: Bool = true,
        observation: RidObservation,
        altitudeDisplay: OperationalAircraftAltitudeDisplay?,
        heading: OperationalClueHeadingSelection,
        djiCameraTelemetry: AppleDJICameraTelemetry? = nil,
        reportTelemetry: OperationalClueReportTelemetry? = nil,
        binding: ClueBinding? = nil,
        tracksAtCapture: [RidAircraftTrack],
        altitudeDisplaysAtCapture: [String: OperationalAircraftAltitudeDisplay],
        frozenProjectionHeight: OperationalClueProjectionHeightSelection? = nil,
        demAltitudeReference: ClueDemAltitudeReference? = nil,
        showCrosshairCoordinates: Bool = false
    ) {
        self.binding = binding
        self.tracksAtCapture = tracksAtCapture
        self.altitudeDisplaysAtCapture = altitudeDisplaysAtCapture
        self.frozenProjectionHeight = frozenProjectionHeight
        self.demAltitudeReference = demAltitudeReference
        self.snapshot = snapshot
        self.showCrosshairCoordinates = showCrosshairCoordinates
        self.defaultAircraftID = defaultAircraftID
        self.gimbalAngleDegrees = gimbalAngleDegrees
        self.gimbalAngleConfirmed = gimbalAngleConfirmed
        self.observation = observation
        self.altitudeDisplay = altitudeDisplay
        self.heading = heading
        self.djiCameraTelemetry = djiCameraTelemetry
        self.reportTelemetry = reportTelemetry ?? OperationalClueReportTelemetry(
            observation: observation,
            aglMeters: altitudeDisplay?.aglFeet.map { $0 * 0.3048 },
            atoMeters: altitudeDisplay?.atoFeet.map { $0 * 0.3048 }
        )
    }
}

/// Drone Confirmation Panel opened from the clue form ("Current flight ignored" → Yes).
private struct ClueDroneConfirmationRequest: Identifiable {
    let id: String
}

private struct ClueSubmissionView: View {
    @AppStorage(DisplayUnits.storageKey) private var displayUnitsPreference = DisplayUnits.imperial.rawValue
    private enum FocusedField: Hashable {
        case gimbal
        case title
        case description
    }

    /// Operator / SEI gimbal pitch allowed range (matches OperationalClueGeometry clamp).
    private static let gimbalPitchMinDegrees = -90.0
    private static let gimbalPitchMaxDegrees = 90.0

    let pending: PendingClueSnapshot
    let model: RIDTrackViewModel
    let tracks: [RidAircraftTrack]
    let altitudeDisplay: [String: OperationalAircraftAltitudeDisplay]
    @ObservedObject var identityStore: AppleDroneConfirmationStore
    let coordinateDisplayFormat: OperationalCoordinateDisplayFormat
    let onSubmit: (AppleClueDraft, Data, Bool) async -> Bool
    let onCancel: () -> Void
    let onConfirmDrone: (RidAircraftIdentity) -> Void
    let onIgnoreDrone: (String) -> Void

    @State private var selectedAircraftID: String
    @State private var title: String
    @State private var description: String
    @State private var gimbalAngle: Double
    @State private var gimbalAngleConfirmed: Bool
    /// False until SEI pitch is accepted at open, or the operator commits the manual pitch field.
    @State private var gimbalPitchCommitted: Bool
    @State private var gimbalPitchText: String
    @State private var gimbalFieldSeenFocus = false
    @State private var cameraHeadingDegrees: Double
    @State private var cameraHeadingSource: String
    @State private var headingDraft: Double
    @State private var headingEditing = false
    @State private var terrainProjection: OperationalClueProjection?
    @State private var knownDemGroundMeters: Double?
    @State private var terrainProjectionPending = false
    /// DEM-recovered height when capture-time AGL/ATO were unavailable (Android refine parity).
    @State private var recoveredProjectionHeight: OperationalClueProjectionHeightSelection?
    @State private var submissionFeedback: String?
    @State private var submitting = false
    @State private var stampedPreview: UIImage?
    /// Waypoint binding of the selected aircraft; re-bound while the form is open as waypoints
    /// arrive, once more on Submit, and never after.
    @State private var binding: ClueBinding?
    /// "Current flight ignored" panel over this form.
    @State private var showIgnoredFlightPrompt = false
    /// Aircraft whose ignored flight the operator chose to keep ignored (No): Submit stays local.
    @State private var keptIgnoredAircraftIDs: Set<String> = []
    @State private var droneConfirmation: ClueDroneConfirmationRequest?
    @FocusState private var focusedField: FocusedField?

    /// Capture-time SEI presence; do not flip the form mode after a manual pitch commit.
    private var gimbalFromSei: Bool { pending.gimbalAngleConfirmed }

    init(
        pending: PendingClueSnapshot,
        model: RIDTrackViewModel,
        tracks: [RidAircraftTrack],
        altitudeDisplay: [String: OperationalAircraftAltitudeDisplay],
        identityStore: AppleDroneConfirmationStore,
        coordinateDisplayFormat: OperationalCoordinateDisplayFormat,
        onSubmit: @escaping (AppleClueDraft, Data, Bool) async -> Bool,
        onCancel: @escaping () -> Void,
        onConfirmDrone: @escaping (RidAircraftIdentity) -> Void,
        onIgnoreDrone: @escaping (String) -> Void
    ) {
        self.pending = pending
        self.model = model
        self.tracks = tracks
        self.altitudeDisplay = altitudeDisplay
        self.identityStore = identityStore
        self.coordinateDisplayFormat = coordinateDisplayFormat
        self.onSubmit = onSubmit
        self.onCancel = onCancel
        self.onConfirmDrone = onConfirmDrone
        self.onIgnoreDrone = onIgnoreDrone
        _selectedAircraftID = State(initialValue: pending.defaultAircraftID)
        _gimbalAngle = State(initialValue: pending.gimbalAngleDegrees)
        _gimbalAngleConfirmed = State(initialValue: pending.gimbalAngleConfirmed)
        _gimbalPitchCommitted = State(initialValue: pending.gimbalAngleConfirmed)
        _gimbalPitchText = State(initialValue: Self.formatGimbalPitchText(pending.gimbalAngleDegrees))
        _cameraHeadingDegrees = State(initialValue: pending.heading.degrees ?? 0)
        _cameraHeadingSource = State(initialValue: Self.headingSourceLabel(pending.heading))
        _headingDraft = State(initialValue: pending.heading.degrees ?? 0)
        // Android: SEI → focused title; manual pitch → focused gimbal field first.
        // Title still opens empty so the operator types the clue name without clearing a generated value.
        _title = State(initialValue: "")
        _description = State(initialValue: Self.clueDescriptionTemplate(pending.snapshot.capturedAt, pilot: identityStore.identity(for: pending.defaultAircraftID)?.pilotCallsign ?? ""))
        _binding = State(initialValue: pending.binding)
    }

    /// The selected aircraft's track as captured (never live telemetry).
    private var track: RidAircraftTrack? { tracks.first { $0.aircraftID == selectedAircraftID } }
    private var usesCaptureTelemetry: Bool { selectedAircraftID == pending.defaultAircraftID }
    /// Projection origin: the frame's own drone position (DJI SEI) when present, else the bound waypoint.
    private var observation: RidObservation? {
        if usesCaptureTelemetry, pending.djiCameraTelemetry != nil { return pending.observation }
        guard let base = usesCaptureTelemetry ? pending.observation : track?.lastObservation else { return nil }
        guard let origin = binding?.nearest else { return base }
        return base.relocated(latitude: origin.latitude, longitude: origin.longitude, altitudeMeters: origin.altitudeMeters)
    }
    private var captureTimeMs: Int64 {
        pending.binding?.captureTimeMs ?? pending.snapshot.droneCapturedAtMs
            ?? ClueBindingPoint.milliseconds(pending.snapshot.capturedAt)
    }

    /// Binding of the selected aircraft against the waypoints available right now.
    private func currentBinding() async -> ClueBinding {
        let aircraftID = selectedAircraftID, capture = captureTimeMs
        let existing = binding, original = pending.binding
        let useCapture = usesCaptureTelemetry
        let fallback = track?.points ?? []
        let received = ClueBindingPoint.milliseconds(pending.snapshot.capturedAt)
        let flightID = model.liveFlightID(aircraftID: aircraftID)
        let live = await model.bindingPoints(aircraftID: aircraftID, captureTimeMs: capture)
        return await Task.detached(priority: .utility) {
            if let existing, existing.aircraftID == aircraftID { return ClueBinder.refresh(existing, points: live ?? []) }
            let frame = useCapture ? original?.framePosition : nil
            return ClueBinder.bind(aircraftID: aircraftID, flightID: flightID, captureTimeMs: capture,
                captureTimeSource: original?.captureTimeSource ?? "app-receive", captureReceivedAtMs: received,
                points: live ?? fallback.map(ClueBindingPoint.init(trackPoint:)), framePosition: frame, originIsWaypoint: frame == nil)
        }.value
    }

    private func refreshBinding() async {
        let aircraftID = selectedAircraftID
        let next = await currentBinding()
        guard !Task.isCancelled, aircraftID == selectedAircraftID else { return }
        if next != binding { binding = next }
    }

    private var bindingColor: Color {
        switch binding?.quality {
        case .exact?: return .primary
        case .approximate?: return .orange
        case .approximateWarning?, .unbound?, nil: return .red
        }
    }
    private var display: OperationalAircraftAltitudeDisplay? {
        usesCaptureTelemetry ? pending.altitudeDisplay : altitudeDisplay[selectedAircraftID]
    }
    private var heading: OperationalClueHeadingSelection {
        OperationalClueHeadingSelection(
            degrees: cameraHeadingDegrees,
            sourceLabel: cameraHeadingSource
        )
    }
    private var designator: String {
        identityStore.identity(for: selectedAircraftID)?.mappedID ?? selectedAircraftID
    }
    private var aglMeters: Double? {
        return display?.aglFeet.map { $0 * 0.3048 }
    }
    private var atoMeters: Double? { display?.atoFeet.map { $0 * 0.3048 } }
    private var projectionHeight: OperationalClueProjectionHeightSelection? {
        if let recoveredProjectionHeight { return recoveredProjectionHeight }
        if usesCaptureTelemetry, let frozen = pending.frozenProjectionHeight { return frozen }
        return OperationalClueGeometry.selectedProjectionHeight(
            freshAGLMeters: display?.aglStale == true ? nil : aglMeters,
            atoMeters: atoMeters,
            validatedDJIRelativeUpMeters: usesCaptureTelemetry
                ? pending.djiCameraTelemetry?.relativeUpMeters : nil
        )
    }
    private var flatProjection: OperationalClueProjection? {
        guard let observation else { return nil }
        return OperationalClueGeometry.project(
            droneLatitude: observation.latitude,
            droneLongitude: observation.longitude,
            droneAltitudeMeters: observation.altitudeMeters,
            headingDegrees: heading.degrees,
            aglMeters: projectionHeight?.meters,
            gimbalAngleDegrees: gimbalAngle,
            knownGroundElevationMeters: knownDemGroundMeters
        )
    }
    private var projection: OperationalClueProjection? { terrainProjection ?? flatProjection }
    /// DEM origin: SEI/frame-positioned clues stay on the photograph; waypoint-origin clues follow
    /// the bound waypoint so a nearer rebind recomputes instead of translating an old hit.
    private var terrainOriginObservation: RidObservation? {
        if binding?.originIsWaypoint == true { return observation }
        return pending.observation
    }

    /// DEM-task identity. Waypoint-origin rebinds restart the walk; SEI stays capture-frozen.
    /// Manual pitch: nil until the operator commits the gimbal field (SEI commits at open).
    private var terrainTaskKey: ClueTerrainTaskKey? {
        guard gimbalPitchCommitted else { return nil }
        let origin = terrainOriginObservation ?? pending.observation
        return ClueTerrainTaskKey(
            aircraftID: selectedAircraftID,
            latitudeE5: Int((origin.latitude * 100_000).rounded()),
            longitudeE5: Int((origin.longitude * 100_000).rounded()),
            altitudeDm: origin.altitudeMeters.map { Int(($0 * 10).rounded()) },
            headingDeg: heading.degrees.map { Int($0.rounded()) } ?? Int.min,
            gimbalDeg: Int(gimbalAngle.rounded()),
            frozenHeightCm: pending.frozenProjectionHeight.map { Int(($0.meters * 100).rounded()) }
        )
    }
    private var projectionInput: ClueProjectionInput? {
        guard let observation else { return nil }
        return ClueProjectionInput(
            aircraftID: selectedAircraftID,
            latitude: observation.latitude,
            longitude: observation.longitude,
            altitudeMeters: observation.altitudeMeters,
            headingDegrees: heading.degrees,
            projectionHeightMeters: projectionHeight?.meters,
            gimbalAngleDegrees: gimbalAngle,
            terrainReferenceLatitude: usesCaptureTelemetry
                ? pending.djiCameraTelemetry?.referenceLatitudeDegrees : nil,
            terrainReferenceLongitude: usesCaptureTelemetry
                ? pending.djiCameraTelemetry?.referenceLongitudeDegrees : nil,
            relativeUpMeters: usesCaptureTelemetry
                ? pending.djiCameraTelemetry?.relativeUpMeters : nil,
            demAltitudeReference: usesCaptureTelemetry ? pending.demAltitudeReference : nil
        )
    }
    private var clueDistanceFeet: Double? {
        guard let observation, let projection else { return nil }
        return CLLocation(
            latitude: observation.latitude,
            longitude: observation.longitude
        ).distance(from: CLLocation(
            latitude: projection.latitude,
            longitude: projection.longitude
        )) * 3.28084
    }

    private var clueImageCoordinates: String? {
        guard pending.showCrosshairCoordinates, let projection else { return nil }
        return OperationalCoordinateFormatter.format(latitude: projection.latitude, longitude: projection.longitude, as: coordinateDisplayFormat)
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if let image = stampedPreview {
                        Image(uiImage: image)
                            .resizable()
                            .scaledToFit()
                            .frame(maxHeight: 240)
                            .frame(maxWidth: .infinity)
                    }
                }
                Section("Aircraft") {
                    Picker("Source aircraft", selection: $selectedAircraftID) {
                        ForEach(tracks) { track in
                            Text(identityStore.identity(for: track.aircraftID)?.mappedID ?? track.aircraftID)
                                .tag(track.aircraftID)
                        }
                    }
                    if let binding {
                        LabeledContent("Waypoint offset") {
                            Text(ClueBindingText.formSummary(binding))
                                .foregroundStyle(bindingColor)
                                .multilineTextAlignment(.trailing)
                        }
                        .accessibilityIdentifier("clue-binding-offset")
                    }
                    if let observation, let projection {
                        LabeledContent("Drone", value: coordinate(observation.latitude, observation.longitude))
                        LabeledContent("Clue", value: coordinate(projection.latitude, projection.longitude))
                        LabeledContent("Heading", value: headingMeasurement(heading.degrees))
                        LabeledContent("Heading source", value: heading.sourceLabel ?? "Unavailable")
                        LabeledContent("AGL", value: display?.aglLabel ?? "Unk")
                        LabeledContent("ATO", value: display?.atoLabel ?? "Unk")
                        LabeledContent("AOL · \(DisplayUnits.current.feet(200)) radius") {
                            Text(display?.aolLabel ?? "Unk").foregroundStyle(display?.positionStale != true && display?.aol.status == .available && (display?.aol.feet ?? 0) < 0 ? .red : .primary)
                        }
                        AircraftAOLDetailsLink(details: display?.aol.details ?? OperationalAOLState.explanation)
                        LabeledContent("Distance", value: clueDistanceFeet.map { DisplayUnits.current.feet($0) } ?? "Unk")
                    }
                }
                Section("Camera projection") {
                    LabeledContent(
                        "Camera heading",
                        value: headingMeasurement(headingEditing ? headingDraft : cameraHeadingDegrees)
                    )
                    Slider(
                        value: $headingDraft,
                        in: 0 ... 359,
                        step: 1,
                        onEditingChanged: { editing in
                            headingEditing = editing
                            guard !editing else { return }
                            commitCameraHeading(headingDraft)
                        }
                    )
                    if gimbalFromSei {
                        LabeledContent("Gimbal pitch", value: "\(Self.formatGimbalPitchText(gimbalAngle))° (from camera)")
                    } else {
                        TextField("Gimbal pitch (°)", text: $gimbalPitchText)
                            .keyboardType(.numbersAndPunctuation)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .focused($focusedField, equals: .gimbal)
                            .submitLabel(.next)
                            .onSubmit { commitGimbalPitch(advanceToTitle: true, force: true) }
                    }
                    Text("-90° is straight down; 0° is the horizon; positive angles look upward. Allowed range \(Int(Self.gimbalPitchMinDegrees))° to \(Int(Self.gimbalPitchMaxDegrees))°.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    if let terrainProjection, terrainProjection.terrainProjectionApplied {
                        Label(demProjectionLabel(terrainProjection), systemImage: "mountain.2")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    } else if terrainProjection != nil || projectionHeight != nil {
                        Label(
                            terrainProjectionPending
                                ? "Refining with DEM in background…"
                                : "Flat-ground estimate; no DEM intersection",
                            systemImage: "exclamationmark.triangle"
                        )
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    } else if terrainProjectionPending {
                        Label("Recovering projection height from DEM…", systemImage: "mountain.2")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    } else {
                        Label(
                            "No AGL yet — clue will be placed at the aircraft position (approximate).",
                            systemImage: "exclamationmark.triangle"
                        )
                        .font(.caption)
                        .foregroundStyle(.orange)
                    }
                }
                Section("Report") {
                    TextField("Title", text: $title)
                        .focused($focusedField, equals: .title)
                        .submitLabel(.next)
                        .onSubmit { focusedField = .description }
                        .onChange(of: title) {
                            if !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                                submissionFeedback = nil
                            }
                        }
                    TextField("Description", text: $description, axis: .vertical)
                        .lineLimit(3 ... 8)
                        .focused($focusedField, equals: .description)
                    if let submissionFeedback {
                        Label(submissionFeedback, systemImage: "exclamationmark.circle.fill")
                            .font(.callout)
                            .foregroundStyle(.red)
                            .accessibilityIdentifier("clue-submission-feedback")
                    }
                }
                Section {
                    if keptIgnoredAircraftIDs.contains(selectedAircraftID) && identityStore.isIgnored(selectedAircraftID) {
                        Label(IgnoredFlightClue.localOnlyNote, systemImage: "exclamationmark.triangle")
                            .font(.caption)
                            .foregroundStyle(.orange)
                            .accessibilityIdentifier("ignored-flight-local-only")
                    }
                    if !gimbalFromSei {
                        Label("No current camera angle telemetry. Enter gimbal pitch (preset −90° straight down), then Next.", systemImage: "exclamationmark.triangle")
                            .font(.caption)
                            .foregroundStyle(.orange)
                    }
                    Button("Close", action: onCancel)
                    Button {
                        Task { await submit(publish: true) }
                    } label: {
                        Label("Submit", systemImage: "icloud.and.arrow.up")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                    Button("Mark Local Only", systemImage: "mappin.and.ellipse") {
                        Task { await submit(publish: false) }
                    }
                } footer: {
                    Text("Close discards this report. Submit sends it to the Incident Map. Mark Local Only saves it on this device without uploading it.")
                }
            }
            .task(id: pending.snapshot.capturedAt) {
                // Decode+downsample once per capture. Re-stamping on every projection/binding
                // update was decoding full-res JPEGs on the form and driving mainHitchCount.
                let data = pending.snapshot.jpegData
                let coordinates = clueImageCoordinates
                let preview = await Task.detached(priority: .userInitiated) {
                    clueFormPreviewImage(jpegData: data, coordinates: coordinates)
                }.value
                if !Task.isCancelled { stampedPreview = preview }
            }
            .disabled(submitting)
            .navigationTitle("Submit Clue")
            .navigationBarTitleDisplayMode(.inline)
            .interactiveDismissDisabled()
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Close", action: onCancel) }
            }
            .onAppear {
                OperationalModalQuiet.setClueFormOpen(true)
                DispatchQueue.main.async {
                    focusedField = gimbalFromSei ? .title : .gimbal
                }
                if gimbalFromSei {
                    AppleLog.info(
                        "Clue",
                        String(
                            format: "Clue gimbal committed gimbalSource=sei pitch=%.1f aircraft=%@",
                            locale: Locale(identifier: "en_US_POSIX"),
                            gimbalAngle,
                            selectedAircraftID
                        )
                    )
                }
                if identityStore.isIgnored(selectedAircraftID) {
                    AppleLog.info("Clue", "Clue captured on an ignored flight remoteId=\(selectedAircraftID); asking to publish it")
                    showIgnoredFlightPrompt = true
                }
            }
            .onDisappear {
                OperationalModalQuiet.setClueFormOpen(false)
            }
            .onChange(of: focusedField) {
                if focusedField == .gimbal {
                    gimbalFieldSeenFocus = true
                } else if gimbalFieldSeenFocus && !gimbalFromSei {
                    commitGimbalPitch(advanceToTitle: false, force: false)
                }
            }
            .alert(IgnoredFlightClue.title, isPresented: $showIgnoredFlightPrompt) {
                // Yes opens the Drone Confirmation Panel over this form; the form is back in
                // front, with the same clue, when the panel closes. No returns to the form.
                Button(IgnoredFlightClue.yes) {
                    AppleLog.info("Clue", "Ignored flight prompt answered publish=true remoteId=\(selectedAircraftID)")
                    let remoteID = selectedAircraftID
                    // Present after the alert has gone.
                    DispatchQueue.main.async { droneConfirmation = ClueDroneConfirmationRequest(id: remoteID) }
                }
                Button(IgnoredFlightClue.no, role: .cancel) {
                    AppleLog.info("Clue", "Ignored flight prompt answered publish=false remoteId=\(selectedAircraftID)")
                    keptIgnoredAircraftIDs.insert(selectedAircraftID)
                }
            } message: {
                Text(IgnoredFlightClue.message)
            }
            .sheet(item: $droneConfirmation) { request in
                DroneConfirmationView(
                    remoteID: request.id,
                    existing: identityStore.identity(for: request.id),
                    identityStore: identityStore,
                    onConfirm: onConfirmDrone,
                    onIgnore: { onIgnoreDrone(request.id) }
                )
                .interactiveDismissDisabled()
            }
            .task(id: selectedAircraftID) {
                // Waypoints keep arriving after the capture: follow them while the form is open.
                while !Task.isCancelled {
                    await refreshBinding()
                    try? await Task.sleep(for: .milliseconds(500))
                }
            }
            .onChange(of: selectedAircraftID) {
                if usesCaptureTelemetry { binding = pending.binding }
                let selection = usesCaptureTelemetry
                    ? pending.heading
                    : OperationalClueGeometry.selectedHeading(
                        cameraYawDegrees: nil,
                        streamHeadingDegrees: nil,
                        ridHeadingDegrees: observation?.headingDegrees,
                        derivedHeadingDegrees: track.flatMap {
                            OperationalMapGeometry.travelBearingDegrees(points: $0.points)
                        }
                )
                cameraHeadingDegrees = selection.degrees ?? 0
                cameraHeadingSource = Self.headingSourceLabel(selection)
                headingDraft = cameraHeadingDegrees
                headingEditing = false
            }
            .task(id: terrainTaskKey) {
                // Form path is local-S1M only with hard timeouts. EPQS belongs in post-save refine.
                // Projection runs once per committed gimbal/heading (no per-tick / debounce).
                guard let key = terrainTaskKey, let input = projectionInput else {
                    terrainProjectionPending = false
                    // Keep any prior DEM result until a committed pose replaces it.
                    if !gimbalPitchCommitted { terrainProjection = nil }
                    return
                }
                guard !Task.isCancelled, terrainTaskKey == key else { return }
                // Submit owns the critical path; do not compete with durable save/upload.
                guard !submitting else {
                    terrainProjectionPending = false
                    return
                }
                guard let originObservation = terrainOriginObservation else {
                    terrainProjectionPending = false
                    return
                }
                terrainProjectionPending = true
                defer {
                    if terrainTaskKey == key { terrainProjectionPending = false }
                }
                let demRef = input.demAltitudeReference
                let aircraftID = input.aircraftID

                // One catalog rebuild for this form walk — never per ray-march step.
                await model.prepareLocalCatalogForClueSampling()
                guard !Task.isCancelled, !submitting, terrainTaskKey == key else { return }

                var heightMeters = input.projectionHeightMeters
                var recoveredHeight: OperationalClueProjectionHeightSelection?
                if let demRef, let droneAlt = originObservation.altitudeMeters {
                    let localSample = await model.sampleLocalTerrainElevation(
                        latitude: originObservation.latitude,
                        longitude: originObservation.longitude
                    )
                    if let localSample, !localSample.stale,
                       let recovered = demRef.heightMeters(
                        droneAltitudeMeters: droneAlt,
                        groundRaw: localSample.elevationMeters
                       ) {
                        heightMeters = recovered
                        recoveredHeight = OperationalClueProjectionHeightSelection(
                            meters: recovered,
                            sourceLabel: "DEM at captured position"
                        )
                        // Publish immediately so Submit can use the height even if ray-march is cancelled.
                        recoveredProjectionHeight = recoveredHeight
                        AppleLog.info(
                            "Clue",
                            String(format: "DEM recovered projection height=%.1f m aircraft=%@", recovered, aircraftID)
                        )
                    }
                }
                guard !Task.isCancelled, !submitting, terrainTaskKey == key else { return }

                // ~300 ms hard wall-clock local bind try (detached race, not cooperative-only).
                let quick = await model.projectClueWithTerrainBounded(
                    observation: originObservation,
                    headingDegrees: input.headingDegrees,
                    aglMeters: heightMeters,
                    gimbalAngleDegrees: input.gimbalAngleDegrees,
                    terrainReferenceLatitude: input.terrainReferenceLatitude,
                    terrainReferenceLongitude: input.terrainReferenceLongitude,
                    relativeUpMeters: input.relativeUpMeters,
                    timeoutMilliseconds: 300
                )
                guard !Task.isCancelled, terrainTaskKey == key else { return }
                if quick.terrainProjectionApplied {
                    terrainProjection = quick
                    if let alt = quick.altitudeMeters, alt.isFinite { knownDemGroundMeters = alt }
                    AppleLog.info(
                        "Clue",
                        OperationalClueProjectionLog.line(
                            projection: quick,
                            aircraftLatitude: originObservation.latitude,
                            aircraftLongitude: originObservation.longitude,
                            gimbalPitchDegrees: input.gimbalAngleDegrees,
                            gimbalYawDegrees: input.headingDegrees,
                            tileHit: true
                        )
                    )
                }

                try? await Task.sleep(for: .milliseconds(200))
                guard !Task.isCancelled, !submitting, terrainTaskKey == key else { return }
                // Longer local-only pass still hard-capped; Submit never waits on this task.
                let refined = await model.projectClueWithTerrainBounded(
                    observation: originObservation,
                    headingDegrees: input.headingDegrees,
                    aglMeters: heightMeters,
                    gimbalAngleDegrees: input.gimbalAngleDegrees,
                    terrainReferenceLatitude: input.terrainReferenceLatitude,
                    terrainReferenceLongitude: input.terrainReferenceLongitude,
                    relativeUpMeters: input.relativeUpMeters,
                    timeoutMilliseconds: 2_000
                )
                guard !Task.isCancelled, terrainTaskKey == key else { return }
                terrainProjection = refined
                if refined.terrainProjectionApplied, let alt = refined.altitudeMeters, alt.isFinite {
                    knownDemGroundMeters = alt
                } else if let alt = refined.altitudeMeters, alt.isFinite, refined.demSource != nil {
                    knownDemGroundMeters = alt
                }
                if !refined.terrainProjectionApplied {
                    let reason = refined.flatFallbackReason ?? "DEM terrain unavailable"
                    AppleLog.info(
                        "Clue",
                        "DEM projection flat fallback reason=\(reason) aircraft=\(aircraftID)"
                    )
                    AppleLog.info(
                        "Clue",
                        String(
                            format: "Clue DEM miss reason=%@ demSource=%@",
                            locale: Locale(identifier: "en_US_POSIX"),
                            reason,
                            refined.demSource ?? "none"
                        )
                    )
                }
                AppleLog.info(
                    "Clue",
                    OperationalClueProjectionLog.line(
                        projection: refined,
                        aircraftLatitude: originObservation.latitude,
                        aircraftLongitude: originObservation.longitude,
                        gimbalPitchDegrees: input.gimbalAngleDegrees,
                        gimbalYawDegrees: input.headingDegrees
                    )
                )
                AppleLog.info(
                    "Clue",
                    String(
                        format: "DEM projection aircraft=%@ heading=%@ aglM=%@ gimbal=%.1f terrainApplied=%@ demSource=%@ demResolutionM=%@",
                        aircraftID,
                        input.headingDegrees.map { String(format: "%.1f", $0) } ?? "nil",
                        heightMeters.map { String(format: "%.1f", $0) } ?? "nil",
                        input.gimbalAngleDegrees,
                        refined.terrainProjectionApplied ? "true" : "false",
                        refined.demSource ?? "none",
                        refined.demResolutionMeters.map { String(format: "%.1f", $0) } ?? "unknown"
                    )
                )
            }
        }
    }

    private func commitCameraHeading(_ value: Double) {
        let normalized = RidHeading.normalized(value) ?? 0
        cameraHeadingDegrees = normalized
        cameraHeadingSource = "Operator adjusted"
        headingDraft = normalized
    }

    @discardableResult
    private func commitGimbalPitch(advanceToTitle: Bool, force: Bool) -> Bool {
        guard !gimbalFromSei else { return true }
        let trimmed = gimbalPitchText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let parsed = Double(trimmed), parsed.isFinite else {
            gimbalPitchText = Self.formatGimbalPitchText(gimbalAngle)
            return false
        }
        let clamped = min(Self.gimbalPitchMaxDegrees, max(Self.gimbalPitchMinDegrees, parsed))
        gimbalPitchText = Self.formatGimbalPitchText(clamped)
        let changed = !gimbalPitchCommitted || abs(clamped - gimbalAngle) > 0.05
        if force || changed {
            gimbalAngle = clamped
            gimbalAngleConfirmed = true
            gimbalPitchCommitted = true
            AppleLog.info(
                "Clue",
                String(
                    format: "Clue gimbal committed gimbalSource=manual pitch=%.1f aircraft=%@",
                    locale: Locale(identifier: "en_US_POSIX"),
                    clamped,
                    selectedAircraftID
                )
            )
        }
        if advanceToTitle {
            focusedField = .title
        }
        return true
    }

    private func submit(publish: Bool) async {
        guard !submitting else { return }
        if !gimbalFromSei {
            guard commitGimbalPitch(advanceToTitle: false, force: true) else {
                submissionFeedback =
                    "Enter a gimbal pitch between \(Int(Self.gimbalPitchMinDegrees))° and \(Int(Self.gimbalPitchMaxDegrees))°."
                focusedField = .gimbal
                AppleLog.warning("Clue", "Clue form submission needs a valid gimbal pitch")
                return
            }
        }
        if headingEditing {
            commitCameraHeading(headingDraft)
            headingEditing = false
        }
        let trimmedTitle = title.trimmingCharacters(in: .whitespacesAndNewlines)
        AppleLog.info(
            "Clue",
            "Clue form action publish=\(publish) aircraft=\(selectedAircraftID) titleLength=\(trimmedTitle.count)"
        )
        guard !trimmedTitle.isEmpty else {
            submissionFeedback = "Title required."
            focusedField = .title
            AppleLog.warning("Clue", "Clue form submission needs a title")
            return
        }
        // Submit (not Local Marker Only) on an ignored flight asks first; after No it stays local.
        var upload = publish
        if publish {
            switch IgnoredFlightClue.submitAction(flightIgnored: identityStore.isIgnored(selectedAircraftID),
                                                  keptIgnored: keptIgnoredAircraftIDs.contains(selectedAircraftID)) {
            case .ask:
                AppleLog.info("Clue", "Clue submit on an ignored flight remoteId=\(selectedAircraftID); asking to publish it")
                showIgnoredFlightPrompt = true
                return
            case .localOnly:
                AppleLog.info("Clue", "Clue on ignored flight kept local only remoteId=\(selectedAircraftID)")
                upload = false
            case .upload:
                break
            }
        }
        guard let shownObservation = observation else {
            submissionFeedback = "Aircraft telemetry is unavailable. Select an active aircraft and try again."
            AppleLog.error(
                "Clue",
                "Clue form submission blocked because aircraft telemetry is no longer available aircraft=\(selectedAircraftID)"
            )
            return
        }
        // Best available location immediately: DEM/flat when height exists, otherwise the
        // aircraft/waypoint position flagged approximate. Never refuse Submit for lack of AGL.
        let resolvedHeight = projectionHeight ?? OperationalClueProjectionHeightSelection(
            meters: 1,
            sourceLabel: "aircraft position (approximate)"
        )
        let shownProjection = projection ?? OperationalClueGeometry.project(
            droneLatitude: shownObservation.latitude,
            droneLongitude: shownObservation.longitude,
            droneAltitudeMeters: shownObservation.altitudeMeters,
            headingDegrees: heading.degrees,
            aglMeters: projectionHeight?.meters,
            gimbalAngleDegrees: gimbalAngle,
            knownGroundElevationMeters: knownDemGroundMeters
        )
        if projectionHeight == nil {
            AppleLog.warning(
                "Clue",
                "Clue submit using aircraft position approximate (no AGL/ATO/DEM height) aircraft=\(selectedAircraftID)"
            )
        }
        submissionFeedback = nil
        // Bind once more with a hard timeout; never wait on DEM/decoder. Durable save + upload start at once.
        submitting = true
        defer { submitting = false }
        let saveStarted = Date()
        let submittedAircraftID = selectedAircraftID
        let existingBinding = binding ?? pending.binding
        let captureMs = captureTimeMs
        let receivedMs = ClueBindingPoint.milliseconds(pending.snapshot.capturedAt)
        let captureSource = pending.binding?.captureTimeSource ?? "app-receive"
        let framePosition = usesCaptureTelemetry ? pending.binding?.framePosition : nil
        let flightID = model.liveFlightID(aircraftID: submittedAircraftID)
        let inMemoryPoints = (track?.points ?? []).map(ClueBindingPoint.init(trackPoint:))
        let submittedBinding: ClueBinding = await Task.detached(priority: .userInitiated) {
            let fallback = existingBinding ?? ClueBinder.bind(
                aircraftID: submittedAircraftID,
                flightID: flightID,
                captureTimeMs: captureMs,
                captureTimeSource: captureSource,
                captureReceivedAtMs: receivedMs,
                points: Array(inMemoryPoints.suffix(32)),
                framePosition: framePosition,
                originIsWaypoint: framePosition == nil
            )
            return await ClueHardTimeout.race(
                milliseconds: 200,
                operation: {
                    if let existingBinding, existingBinding.aircraftID == submittedAircraftID {
                        return ClueBinder.refresh(existingBinding, points: inMemoryPoints)
                    }
                    return ClueBinder.bind(
                        aircraftID: submittedAircraftID,
                        flightID: flightID,
                        captureTimeMs: captureMs,
                        captureTimeSource: captureSource,
                        captureReceivedAtMs: receivedMs,
                        points: inMemoryPoints,
                        framePosition: framePosition,
                        originIsWaypoint: framePosition == nil
                    )
                },
                fallback: fallback
            )
        }.value
        AppleLog.info(
            "Clue",
            "Clue save stage=bound elapsedMs=\(Int(Date().timeIntervalSince(saveStarted) * 1_000)) publishWithoutTerrainWait=true"
        )
        guard !Task.isCancelled, submittedAircraftID == selectedAircraftID else { return }
        var observation = shownObservation
        var projection = shownProjection
        if let shift = ClueBinder.originShift(shown: binding, submitted: submittedBinding) {
            // Recompute from the new waypoint (same gimbal/heading). Never translate an old hit and
            // never substitute the drone/waypoint as the clue — that collapsed C6 onto the aircraft.
            observation = observation.relocated(
                latitude: shift.to.latitude,
                longitude: shift.to.longitude,
                altitudeMeters: shift.to.altitudeMeters ?? observation.altitudeMeters
            )
            projection = OperationalClueGeometry.project(
                droneLatitude: observation.latitude,
                droneLongitude: observation.longitude,
                droneAltitudeMeters: observation.altitudeMeters,
                headingDegrees: heading.degrees,
                aglMeters: projectionHeight?.meters,
                gimbalAngleDegrees: gimbalAngle,
                knownGroundElevationMeters: knownDemGroundMeters
            )
            AppleLog.info("Clue", "Submit re-bound to a nearer waypoint \(ClueBindingText.formSummary(submittedBinding))")
        }
        AppleLog.info(
            "Clue",
            OperationalClueProjectionLog.line(
                projection: projection,
                aircraftLatitude: observation.latitude,
                aircraftLongitude: observation.longitude,
                gimbalPitchDegrees: gimbalAngle,
                gimbalYawDegrees: heading.degrees
            )
        )
        binding = submittedBinding
        let reportTelemetry = usesCaptureTelemetry ? pending.reportTelemetry : OperationalClueReportTelemetry(
            observation: observation, aglMeters: aglMeters, atoMeters: atoMeters
        )
        var descriptionForPublish = description
        if projectionHeight == nil {
            let note = "Location approximate: placed at aircraft/waypoint position (no AGL or relative altitude)."
            let trimmed = descriptionForPublish.trimmingCharacters(in: .whitespacesAndNewlines)
            descriptionForPublish = trimmed.isEmpty ? note : "\(trimmed)\n\n\(note)"
        }
        let finalDescription = OperationalClueDescription.build(
            description: descriptionForPublish, designator: designator,
            projection: projection, format: coordinateDisplayFormat,
            heading: heading, gimbalAngleDegrees: gimbalAngle,
            aglMeters: aglMeters, atoMeters: atoMeters,
            projectionHeight: resolvedHeight,
            aircraftPositionSource: usesCaptureTelemetry && pending.djiCameraTelemetry != nil
                ? "DJI SEI local displacement" : (observation.source == .djiVideo ? "stream" : "RID"),
            distanceMeters: clueDistanceFeet.map { $0 * 0.3048 },
            telemetry: publish ? reportTelemetry : nil
        )
        let draft = AppleClueDraft(
            capturedAt: pending.snapshot.capturedAt,
            aircraftID: selectedAircraftID,
            designator: designator,
            droneLatitude: observation.latitude,
            droneLongitude: observation.longitude,
            droneAltitudeMeters: observation.altitudeMeters,
            clueLatitude: projection.latitude,
            clueLongitude: projection.longitude,
            clueAltitudeMeters: projection.altitudeMeters,
            headingDegrees: heading.degrees,
            aglMeters: aglMeters,
            atoMeters: atoMeters,
            gimbalAngleDegrees: gimbalAngle,
            title: trimmedTitle,
            description: finalDescription,
            binding: submittedBinding,
            terrainProjectionApplied: projection.terrainProjectionApplied,
            // Never invent a 1 m AGL for post-save; only a real capture/DEM height can ray-march.
            projectionHeightMeters: projectionHeight?.meters,
            terrainReferenceLatitude: usesCaptureTelemetry
                ? pending.djiCameraTelemetry?.referenceLatitudeDegrees : nil,
            terrainReferenceLongitude: usesCaptureTelemetry
                ? pending.djiCameraTelemetry?.referenceLongitudeDegrees : nil,
            relativeUpMeters: usesCaptureTelemetry
                ? pending.djiCameraTelemetry?.relativeUpMeters : nil
        )
        let data = pending.snapshot.jpegData
        let coordinates = pending.showCrosshairCoordinates ? OperationalCoordinateFormatter.format(latitude: projection.latitude, longitude: projection.longitude, as: coordinateDisplayFormat) : nil
        // Stamp with timeout; fall back to the already-available capture JPEG.
        let stamped: Data = await {
            let result = await withTaskGroup(of: Data?.self) { group in
                group.addTask {
                    await Task.detached(priority: .userInitiated) {
                        stampClueCrosshairJPEG(data, coordinates: coordinates, quality: 0.9) ?? data
                    }.value
                }
                group.addTask {
                    try? await Task.sleep(for: .milliseconds(400))
                    return nil
                }
                let first = await group.next() ?? nil
                group.cancelAll()
                return first
            }
            return result ?? data
        }()
        AppleLog.info(
            "Clue",
            "Clue save stage=image-prepared elapsedMs=\(Int(Date().timeIntervalSince(saveStarted) * 1_000)) bytes=\(stamped.count)"
        )
        guard !Task.isCancelled, submittedAircraftID == selectedAircraftID else { return }
        _ = await onSubmit(draft, stamped, upload)
    }

    private func coordinate(_ latitude: Double, _ longitude: Double) -> String {
        let value = OperationalCoordinateFormatter.format(
            latitude: latitude,
            longitude: longitude,
            as: coordinateDisplayFormat
        ).replacingOccurrences(of: "loc:", with: "")
        return "\(value) (\(coordinateDisplayFormat.label))"
    }

    private func measurement(_ value: Double?, suffix: String) -> String {
        guard let value, value.isFinite else { return "Unk" }
        return String(format: "%.0f%@", value, suffix)
    }

    private func demProjectionLabel(_ projection: OperationalClueProjection) -> String {
        guard let resolution = projection.demResolutionMeters,
              resolution.isFinite, resolution > 0
        else { return "DEM terrain projection applied" }
        return "DEM terrain projection applied (\(DisplayUnits.current.length(resolution)) grid)"
    }

    private func headingMeasurement(_ value: Double?) -> String {
        guard let heading = RidHeading.roundedWholeDegrees(value) else { return "--" }
        return "\(heading)°"
    }

    private static func headingSourceLabel(_ selection: OperationalClueHeadingSelection) -> String {
        switch selection.sourceLabel {
        case "RID aircraft track":
            return "RID aircraft track"
        case nil:
            return "Operator entry required"
        case let label?:
            return label
        }
    }

    private static func clueDescriptionTemplate(_ date: Date, pilot: String = "") -> String {
        "time: \(CluePhotoUploadPolicy.formatClueMarkerTime(date))\nfound by: \(pilot.trimmingCharacters(in: .whitespacesAndNewlines))\nreported to IC: yes|no\n"
    }

    private static func formatGimbalPitchText(_ degrees: Double) -> String {
        let rounded = (degrees * 10).rounded() / 10
        if abs(rounded - rounded.rounded()) < 0.05 {
            return String(Int(rounded.rounded()))
        }
        return String(format: "%.1f", locale: Locale(identifier: "en_US_POSIX"), rounded)
    }

}

/// Form preview only: downsample off the main thread so SwiftUI never holds a full-res UIImage.
private func clueFormPreviewImage(jpegData: Data, coordinates: String?) -> UIImage? {
    guard let stamped = stampClueCrosshairJPEG(
        jpegData,
        coordinates: coordinates,
        quality: 0.85,
        maxEdge: 1024
    ) else { return nil }
    return UIImage(data: stamped)
}

private struct ClueProjectionInput: Hashable {
    let aircraftID: String
    let latitude: Double
    let longitude: Double
    let altitudeMeters: Double?
    let headingDegrees: Double?
    let projectionHeightMeters: Double?
    let gimbalAngleDegrees: Double
    let terrainReferenceLatitude: Double?
    let terrainReferenceLongitude: Double?
    let relativeUpMeters: Double?
    let demAltitudeReference: ClueDemAltitudeReference?
}

/// DEM `.task` identity from capture-frozen aircraft pose + operator gimbal/heading.
/// Omits recovered height and live binding origin so neither can restart the walk.
private struct ClueTerrainTaskKey: Hashable {
    let aircraftID: String
    let latitudeE5: Int
    let longitudeE5: Int
    let altitudeDm: Int?
    let headingDeg: Int
    let gimbalDeg: Int
    let frozenHeightCm: Int?
}

private struct ClueDetailView: View {
    @AppStorage(DisplayUnits.storageKey) private var displayUnitsPreference = DisplayUnits.imperial.rawValue
    let clue: OperationalClueRecord
    @ObservedObject var store: AppleClueStore
    let coordinateDisplayFormat: OperationalCoordinateDisplayFormat
    let onClose: () -> Void
    @State private var share: ClueShareBundle?
    @State private var shareError: String?
    @State private var confirmClueDelete = false
    @State private var photo: UIImage?
    @State private var preparingShare = false

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    if let image = photo {
                        Image(uiImage: image)
                            .resizable()
                            .scaledToFit()
                            .frame(maxHeight: 360)
                            .frame(maxWidth: .infinity)
                    }
                    Button {
                        preparingShare = true
                        let source = store.imageURL(for: clue), id = clue.id
                        Task {
                            do {
                                let url = try await Task.detached(priority: .userInitiated) {
                                    let directory = TemporaryWorkspace.root.appendingPathComponent("ClueShares/\(UUID().uuidString)", isDirectory: true)
                                    try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                                    let photo = directory.appendingPathComponent("clue-\(id.uuidString).jpg")
                                    try FileManager.default.copyItem(at: source, to: photo)
                                    return photo
                                }.value
                                share = ClueShareBundle(title: clue.title, report: clue.shareReport(format: coordinateDisplayFormat), photo: url)
                            } catch { shareError = "The clue photo could not be prepared for sharing." }
                            preparingShare = false
                        }
                    } label: {
                        Label("Share Clue…", systemImage: "square.and.arrow.up")
                    }.disabled(preparingShare)
                }
                Section(clue.title) {
                    LabeledContent("Aircraft", value: clue.designator)
                    LabeledContent("Captured", value: clue.capturedAt.formatted(date: .abbreviated, time: .standard))
                    LabeledContent(
                        "Location",
                        value: OperationalCoordinateFormatter.format(
                            latitude: clue.clueLatitude,
                            longitude: clue.clueLongitude,
                            as: coordinateDisplayFormat
                        ).replacingOccurrences(of: "loc:", with: "") + " (\(coordinateDisplayFormat.label))"
                    )
                    if let binding = clue.binding {
                        LabeledContent("Waypoint offset", value: ClueBindingText.formSummary(binding))
                    }
                    LabeledContent("CalTopo", value: clue.uploadState.rawValue)
                    if let error = clue.lastUploadError { Text(error).foregroundStyle(.red) }
                    Text(clue.publishedDescription)
                }
                if clue.uploadState == .failed || clue.uploadState == .pending {
                    Section { Button("Retry CalTopo Upload") { Task { await store.retry(clue.id) } } }
                }
                Section {
                    Button("Delete Local Clue", role: .destructive) { confirmClueDelete = true }
                }
            }
            .task(id: clue.id) {
                let url = store.imageURL(for: clue)
                photo = await Task.detached(priority: .userInitiated) { UIImage(contentsOfFile: url.path)?.preparingForDisplay() }.value
            }
            .sheet(item: $share) { item in
                ClueShareSheet(bundle: item)
            }
            .alert("Unable to Share Clue", isPresented: Binding(get: { shareError != nil }, set: { if !$0 { shareError = nil } })) {
                Button("OK") { shareError = nil }
            } message: { Text(shareError ?? "") }
            .alert(clue.uploadState == .published ? "Delete local copy?" : "Delete unpublished clue?", isPresented: $confirmClueDelete) {
                Button("Delete", role: .destructive) { Task { await store.delete(clue.id); onClose() } }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(clue.uploadState == .published
                     ? "The local copy will be deleted. Its CalTopo marker remains."
                     : clue.uploadState == .localOnly
                     ? "This deletes the local clue from this device."
                     : "This clue has not been published. Deleting it removes it permanently.")
            }
            .navigationTitle("Clue")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done", action: onClose) } }
        }
    }
}

private struct MapVisibilityRow: Identifiable {
    enum Content {
        case folder(CaltopoArtifactFolder)
        case item(CaltopoArtifactItem)
    }

    let id: String
    let depth: Int
    let content: Content
}

private struct MapItemsVisibilityView: View {
    @AppStorage(DisplayUnits.storageKey) private var displayUnitsPreference = DisplayUnits.imperial.rawValue
    @ObservedObject var model: AppleMapArtifactModel
    let mapName: String
    let launchLocation: CLLocation?
    let onZoomToItem: (CaltopoArtifactItem) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var expandedFolderIDs: Set<String> = []
    @State private var searchText = ""

    @State private var surfaceBriefing: AppleSurfaceBriefing?
    @State private var surfaceBriefingRequest=UUID()
    @State private var mappingMission: MappingMission?
    @State private var mappingError: String?
    var body: some View {
        NavigationStack {
            List(rows) { row in
                switch row.content {
                case let .folder(folder): folderRow(folder, depth: row.depth)
                case let .item(item): itemRow(item, depth: row.depth)
                }
            }
            .overlay {
                if model.snapshot.folders.isEmpty {
                    ContentUnavailableView("No map items", systemImage: "folder", description: Text(model.status))
                }
            }
            .navigationTitle("Map Folders")
            .navigationBarTitleDisplayMode(.inline)
            .searchable(text: $searchText, prompt: "Folders and map items")
            .sheet(item:$mappingMission) { mission in AppleMappingMissionView(mission:mission,mapName:mapName) }
            .alert("Mapping mission", isPresented:Binding(get:{mappingError != nil},set:{if !$0 {mappingError=nil}})) {
                Button("Done") {mappingError=nil}
            } message: {Text(mappingError ?? "")}

            .sheet(item:$surfaceBriefing) { briefing in
                NavigationStack {
                    ScrollView { Text(briefing.text).textSelection(.enabled).padding() }
                        .navigationTitle("Surface briefing")
                        .toolbar {
                            ToolbarItem(placement:.confirmationAction) { Button("Done") { surfaceBriefing=nil } }
                            if let peak=briefing.peak {
                                ToolbarItem(placement:.bottomBar) { Button("Show high point") {
                                    model.requestSurfacePeak(peak)
                                    surfaceBriefing=nil
                                    dismiss()
                                } }
                            }
                        }
                }
            }
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
            .onAppear {
                if expandedFolderIDs.isEmpty {
                    expandedFolderIDs = Set(model.snapshot.folders.filter { $0.parentID == nil }.map(\.id))
                }
            }
        }
    }

    private var rows: [MapVisibilityRow] {
        let folders = model.snapshot.folders
        let folderIDs = Set(folders.map(\.id))
        let roots = folders.filter { $0.parentID == nil || !folderIDs.contains($0.parentID ?? "") }
            .sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
        var result: [MapVisibilityRow] = []
        var visited: Set<String> = []
        for folder in roots { append(folder: folder, depth: 0, into: &result, visited: &visited) }
        for folder in folders where !visited.contains(folder.id) {
            append(folder: folder, depth: 0, into: &result, visited: &visited)
        }
        if searchText.isEmpty { return result }
        let query = searchText.localizedLowercase
        return result.filter { row in
            switch row.content {
            case let .folder(folder): folder.title.localizedLowercase.contains(query)
            case let .item(item): item.title.localizedLowercase.contains(query)
            }
        }
    }

    private func append(
        folder: CaltopoArtifactFolder,
        depth: Int,
        into rows: inout [MapVisibilityRow],
        visited: inout Set<String>
    ) {
        guard visited.insert(folder.id).inserted else { return }
        rows.append(.init(id: "folder:\(folder.id)", depth: depth, content: .folder(folder)))
        guard expandedFolderIDs.contains(folder.id) || !searchText.isEmpty else { return }
        guard model.isFolderEffectivelyVisible(folder) || !searchText.isEmpty else { return }
        let children = model.snapshot.folders.filter { $0.parentID == folder.id }
            .sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
        for child in children { append(folder: child, depth: depth + 1, into: &rows, visited: &visited) }
        for item in model.snapshot.visibilityItems.filter({ $0.folderID == folder.id }) {
            rows.append(.init(id: "item:\(item.id)", depth: depth + 1, content: .item(item)))
        }
    }

    private func folderRow(_ folder: CaltopoArtifactFolder, depth: Int) -> some View {
        let items = model.snapshot.visibilityItems.filter { $0.folderID == folder.id }
        let hasChildren = !items.isEmpty || model.snapshot.folders.contains { $0.parentID == folder.id }
        return HStack(spacing: 10) {
            Button {
                if expandedFolderIDs.contains(folder.id) { expandedFolderIDs.remove(folder.id) }
                else { expandedFolderIDs.insert(folder.id) }
            } label: {
                Image(systemName: hasChildren ? (expandedFolderIDs.contains(folder.id) ? "chevron.down" : "chevron.right") : "minus")
                    .frame(width: 14)
            }
            .buttonStyle(.plain)
            Button { model.toggleFolder(folder) } label: {
                Label(folder.title, systemImage: model.isFolderEffectivelyVisible(folder) ? "checkmark.square.fill" : "square")
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .buttonStyle(.plain)
            if !items.isEmpty {
                Button {
                    let allVisible = items.allSatisfy(model.isItemEffectivelyVisible)
                    model.setItems(items, visible: !allVisible)
                } label: {
                    Image(systemName: items.allSatisfy(model.isItemEffectivelyVisible) ? "eye" : "eye.slash")
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Toggle all items in \(folder.title)")
            }
        }
        .padding(.leading, CGFloat(depth) * 18)
        .fontWeight(.semibold)
    }

    private func itemRow(_ item: CaltopoArtifactItem, depth: Int) -> some View {
        let visible = model.isItemEffectivelyVisible(item)
        let canZoom = visible
            && item.className == "Assignment"
            && !model.snapshot.coordinates(forItemID: item.id).isEmpty
        return HStack(spacing: 8) {
            Button { model.toggleItem(item) } label: {
                Label(item.title, systemImage: visible ? "checkmark.square.fill" : "square")
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .buttonStyle(.plain)
            if model.snapshot.coordinates(forItemID:item.id).count >= 2 {
                Button("AOL") {
                    let polygons=model.snapshot.polygons.filter{$0.itemID==item.id}
                    let lines=model.snapshot.lines.filter{$0.itemID==item.id}
                    guard polygons.count + lines.count == 1 else {
                        surfaceBriefing = .init(text:"Select a single assignment polygon or route line. Multipart geometry needs separate preparation.",peak:nil)
                        return
                    }
                    let points=model.snapshot.coordinates(forItemID:item.id).map { OperationalSurfacePackage.Point(latitude:$0.latitude,longitude:$0.longitude) }
                    let request=UUID();surfaceBriefingRequest=request
                    Task {
                        let result=await AppleSurfaceBriefings.shared.analyze(points:points,polygon:!polygons.isEmpty)
                        if surfaceBriefingRequest==request { surfaceBriefing=result }
                    }
                }.buttonStyle(.borderless).accessibilityLabel("Surface high-point briefing for \(item.title)")
            }
            if item.className == "Assignment", !model.snapshot.polygons.filter({$0.itemID==item.id}).isEmpty {
                Button("Map") {
                    do {mappingMission=try model.mappingMission(for:item,launchLocation:launchLocation)}
                    catch {mappingError=error.localizedDescription}
                }.buttonStyle(.borderless).accessibilityLabel("Create mapping mission for \(item.title)")
            }
            if canZoom {
                Button {
                    onZoomToItem(item)
                    dismiss()
                } label: {
                    Image(systemName: "magnifyingglass")
                        .frame(width: 32, height: 32)
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("Zoom to assignment \(item.title)")
            }
        }
        .padding(.leading, CGFloat(depth) * 18 + 24)
    }
}

private struct PilotDisplaySelection: Identifiable {
    let id: String
    let remoteID: String
    let displayName: String
    let pilotCallsign: String
}

private struct AircraftMapDisplay: Equatable {
    let title: String
    let preference: PilotDisplayPreference
    let showFullFlightTrack: Bool
    var unknown: Bool = false
    var proximityTone: OperationalWorkspacePolicy.AlertTone = .quiet
}

/// Screen-space footprint. Shape layers stay vector-sized; panning does not redraw a full-map bitmap.
private final class CameraFootprintMapView: UIView {
    private weak var map: MKMapView?
    private var inputs: [String: CameraFootprintInput] = [:]
    private var attempts: [CameraFootprintAttempt] = []
    private var terrain: [String: (CameraFootprintInput, CameraFootprintOutline)] = [:]
    private var inputProvider: () -> [CameraFootprintAttempt] = { [] }
    private let transitionLog = CameraFootprintTransitionLog { AppleLog.debug("CameraFootprint", $0) }
    private var worker: Task<Void, Never>?
    private var displayTimer: Timer?
    private var cacheGeneration = -1
    private var laidOutSize = CGSize.zero
    private let overlayBook = CameraFootprintOverlayBook()
    /// Build 494: hold the last good footprint through short gaps; crosshair hysteresis.
    private let footprintHold = CameraFootprintHold()
    private let crosshairHysteresis = CameraFootprintCrosshairHysteresis()
    private let debugThrottle = CameraFootprintDebugThrottle()
    private let solidHalo = CAShapeLayer()
    private let solidStroke = CAShapeLayer()
    /// Camera centre crosshair (Nov 16) and its distance/bearing label to the selected target.
    private let crossHalo = CAShapeLayer()
    private let crossStroke = CAShapeLayer()
    private var crossLabels: [CATextLayer] = []
    /// Selected target marker (BTRX inspected / focused source), nil = none.
    var target: () -> CLLocationCoordinate2D? = { nil }
    private let dem: GeoTiffElevationSource = {
        let root = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return GeoTiffElevationSource(
            directory: root.appendingPathComponent("RID2Caltopo/DEM", isDirectory: true),
            decodedBlockCacheDirectory: AppleMapCachePaths.decodedDemBlockRoot,
            onDecodedBlockPersisted: { url in AppleUnifiedMapCache.remember(url) }
        )
    }()

    init() {
        super.init(frame: .zero)
        isOpaque = false
        backgroundColor = .clear
        isUserInteractionEnabled = false
        autoresizingMask = [.flexibleWidth, .flexibleHeight]
        let halo = UIColor.black.withAlphaComponent(0.7).cgColor
        let stroke = UIColor(red: 0.5, green: 0.87, blue: 0.92, alpha: 1).cgColor
        solidHalo.fillColor = nil
        solidHalo.strokeColor = halo
        solidHalo.lineWidth = 3
        solidStroke.fillColor = nil
        solidStroke.strokeColor = stroke
        solidStroke.lineWidth = 1.25
        crossHalo.fillColor = nil
        crossHalo.strokeColor = halo
        crossHalo.lineWidth = 4
        crossStroke.fillColor = nil
        crossStroke.strokeColor = stroke
        crossStroke.lineWidth = 2
        for shape in [solidHalo, solidStroke, crossHalo, crossStroke] {
            layer.addSublayer(shape)
        }
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool { false }

    func stop() {
        worker?.cancel(); worker = nil
        displayTimer?.invalidate(); displayTimer = nil
        inputs = [:]; attempts = []; terrain = [:]; inputProvider = { [] }
        overlayBook.clear()
        clearPaths()
        removeFromSuperview()
    }

    func bind(on map: MKMapView, inputs provider: @escaping () -> [CameraFootprintAttempt]) {
        self.map = map
        inputProvider = provider
        if superview !== map {
            frame = map.bounds
            map.addSubview(self)
        }
        ensureTimer()
        refreshPose()
    }

    /// MapKit calls this on every pan/zoom frame. Updating a few shape-layer paths does not rasterize the map.
    func refreshForMapMovement() {
        rebuildPaths()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let scale = traitCollection.displayScale
        for shape in [solidHalo, solidStroke, crossHalo, crossStroke] {
            shape.frame = bounds
            shape.contentsScale = scale
        }
        if bounds.size != laidOutSize {
            laidOutSize = bounds.size
            rebuildPaths()
        }
    }

    private func ensureTimer() {
        guard displayTimer == nil else { return }
        let timer = Timer(timeInterval: 1.0 / 12.0, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.refreshPose() }
        }
        RunLoop.main.add(timer, forMode: .common)
        displayTimer = timer
    }

    private func refreshPose() {
        if cacheGeneration != AppleUnifiedMapCache.generation {
            cacheGeneration = AppleUnifiedMapCache.generation
            terrain = [:]
        }
        let nextAttempts = footprintHold.apply(
            nowMs: Int64(ProcessInfo.processInfo.systemUptime * 1000), attempts: inputProvider())
        attempts = nextAttempts
        var next: [String: CameraFootprintInput] = [:]
        for attempt in nextAttempts {
            if let input = attempt.input { next[attempt.id] = input }
        }
        if Set(inputs.keys) != Set(next.keys) {
            worker?.cancel(); worker = nil
        }
        inputs = next
        if next.isEmpty {
            worker?.cancel(); worker = nil; terrain = [:]; overlayBook.clear()
            logFootprintTransitions(outlines: [:])
            clearPaths(); return
        }
        ensureWorker()
        rebuildPaths()
    }

    private func ensureWorker() {
        guard worker == nil else { return }
        // One background worker. Live corners update from the timer without restarting it.
        worker = Task { [weak self] in
            var sampledGeneration = -1
            while !Task.isCancelled {
                guard let self else { return }
                let snapshot = self.inputs
                if snapshot.isEmpty { return }
                let generation = self.cacheGeneration
                let dem = self.dem
                let invalidate = sampledGeneration != generation
                sampledGeneration = generation
                let task = Task.detached(priority: .utility) {
                    if invalidate { dem.invalidateCatalog() }
                    return snapshot.mapValues { input in
                        let deadline = ProcessInfo.processInfo.systemUptime + 0.1
                        return CameraFootprintGeometry.project(input, elevation: { latitude, longitude in
                            dem.sample(
                                latitude: latitude,
                                longitude: longitude,
                                maximumHorizontalResolutionMeters: 1.5,
                                isCancelled: {
                                    Task.isCancelled || ProcessInfo.processInfo.systemUptime >= deadline
                                }
                            )?.elevationMeters
                        }, cancelled: { Task.isCancelled || ProcessInfo.processInfo.systemUptime >= deadline },
                        edgeSubdivisions: 1)
                    }
                }
                let result = await withTaskCancellationHandler(operation: { await task.value }, onCancel: { task.cancel() })
                guard !Task.isCancelled else { return }
                let computed = result.reduce(into: [String: (CameraFootprintInput, CameraFootprintOutline)]()) { values, entry in
                    if let input = snapshot[entry.key] { values[entry.key] = (input, entry.value) }
                }
                self.terrain = mergeCameraFootprintTerrain(previous: self.terrain, computed: computed, current: snapshot)
                self.rebuildPaths()
                do { try await Task.sleep(for: .milliseconds(500)) } catch { return }
            }
        }
    }

    private func logFootprintTransitions(outlines: [String: CameraFootprintOutline]?) {
        var active = Set<String>()
        for attempt in attempts {
            active.insert(attempt.id)
            if let input = attempt.input {
                guard let outlines else { continue }
                if let outline = outlines[attempt.id], outline.count >= 3 {
                    transitionLog.note(aircraft: attempt.id, shown: true, hideReason: nil,
                                       aglMeters: input.height, source: input.heightSource,
                                       crosshairShown: outline.center != nil)
                } else {
                    transitionLog.note(aircraft: attempt.id, shown: false, hideReason: "empty_outline",
                                       aglMeters: input.height, source: input.heightSource, crosshairShown: nil)
                }
            } else {
                transitionLog.note(aircraft: attempt.id, shown: false, hideReason: attempt.hideReason,
                                   aglMeters: attempt.aglMeters, source: attempt.source, crosshairShown: nil)
            }
        }
        transitionLog.retain(active)
    }

    private func rebuildPaths() {
        guard let map, bounds.width > 0, bounds.height > 0 else {
            logFootprintTransitions(outlines: nil)
            clearPaths(); return
        }
        let solid = UIBezierPath()
        func strokeOutline(_ outline: CameraFootprintOutline) {
            let vertices = outline.vertices
            guard vertices.count >= 3 else { return }
            let points = vertices.map {
                map.convert(CLLocationCoordinate2D(latitude: $0.latitude, longitude: $0.longitude), toPointTo: self)
            }
            let segmentCount = outline.closed ? vertices.count : vertices.count - 1
            for index in 0..<segmentCount {
                let next = outline.closed ? (index + 1) % vertices.count : index + 1
                solid.move(to: points[index])
                solid.addLine(to: points[next])
            }
        }
        let cross = UIBezierPath()
        var labels: [(CGPoint, String)] = []
        let targetCoordinate = target()
        func crosshair(_ outline: CameraFootprintOutline) {
            guard let c = outline.center else { return }
            let p = map.convert(CLLocationCoordinate2D(latitude: c.latitude, longitude: c.longitude), toPointTo: self)
            let r: CGFloat = 10, gap: CGFloat = 3
            cross.move(to: CGPoint(x: p.x - r, y: p.y)); cross.addLine(to: CGPoint(x: p.x - gap, y: p.y))
            cross.move(to: CGPoint(x: p.x + gap, y: p.y)); cross.addLine(to: CGPoint(x: p.x + r, y: p.y))
            cross.move(to: CGPoint(x: p.x, y: p.y - r)); cross.addLine(to: CGPoint(x: p.x, y: p.y - gap))
            cross.move(to: CGPoint(x: p.x, y: p.y + gap)); cross.addLine(to: CGPoint(x: p.x, y: p.y + r))
            if let t = targetCoordinate {
                let (d, b) = cameraCrosshairToTarget(c, t.latitude, t.longitude)
                labels.append((CGPoint(x: p.x + r + 4, y: p.y - r - 14), BtrxBearingText.crosshairToTarget(distanceM: d, bearingDeg: b)))
            }
        }
        defer {
            crossHalo.path = cross.cgPath
            crossStroke.path = cross.cgPath
            updateCrossLabels(labels)
        }
        // One outline per aircraft. Unbounded far edges stay open (no far segment, no dash).
        var outlines = overlayBook.sync(inputs: inputs, terrain: terrain)
        let hysteresisNowMs = Int64(ProcessInfo.processInfo.systemUptime * 1000)
        for (id, outline) in outlines {
            outlines[id] = crosshairHysteresis.apply(id: id, nowMs: hysteresisNowMs, outline: outline)
        }
        crosshairHysteresis.retain(Set(inputs.keys))
        let heldIDs = Set(attempts.filter { $0.held }.map(\.id))
        let allHeld = !inputs.isEmpty && inputs.keys.allSatisfy { heldIDs.contains($0) }
        solidStroke.opacity = allHeld ? 0.5 : 1
        solidHalo.opacity = allHeld ? 0.5 : 1
        let nowMs = Int64(Date().timeIntervalSince1970 * 1000)
        debugThrottle.retain(activeKeys: Set(inputs.keys))
        for (id, input) in inputs {
            if let outline = outlines[id] {
                if debugThrottle.shouldLog(droneKey: id, nowMs: nowMs) {
                    AppleLog.debug(
                        "CameraFootprint",
                        cameraFootprintDebugLine(
                            source: "SEI",
                            gimbalTiltDeg: input.tilt,
                            headingDeg: input.azimuth,
                            aglMeters: input.height,
                            nearGroundMeters: outline.nearGroundMeters,
                            farGroundMeters: outline.farGroundMeters,
                            clamped: outline.clamped,
                            heightSource: input.heightSource
                        )
                    )
                }
                strokeOutline(outline)
                crosshair(outline)
            }
        }
        logFootprintTransitions(outlines: outlines)
        solidHalo.path = solid.cgPath
        solidStroke.path = solid.cgPath
    }

    private func updateCrossLabels(_ labels: [(CGPoint, String)]) {
        while crossLabels.count < labels.count {
            let t = CATextLayer()
            t.fontSize = 12
            t.foregroundColor = UIColor.white.cgColor
            t.backgroundColor = UIColor(white: 0.125, alpha: 0.85).cgColor
            t.cornerRadius = 3
            t.alignmentMode = .center
            t.contentsScale = traitCollection.displayScale
            layer.addSublayer(t)
            crossLabels.append(t)
        }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        for (i, t) in crossLabels.enumerated() {
            if i < labels.count {
                let (p, text) = labels[i]
                t.string = text
                let w = (text as NSString).size(withAttributes: [.font: UIFont.systemFont(ofSize: 12)]).width + 8
                t.frame = CGRect(x: p.x, y: p.y, width: w, height: 16)
                t.isHidden = false
            } else {
                t.isHidden = true
            }
        }
        CATransaction.commit()
    }

    private func clearPaths() {
        solidHalo.path = nil
        solidStroke.path = nil
        crossHalo.path = nil
        crossStroke.path = nil
        updateCrossLabels([])
    }
}

private struct AppleSEIMapPoint: Equatable {
    let latitude: Double
    let longitude: Double
    let altitudeMeters: Double?
    let courseDegrees: Double?
    let receivedAt: Date
}

private struct AircraftMapPoint: Equatable {
    let latitude: Double
    let longitude: Double
    let altitudeMeters: Double?
    let headingDegrees: Double?
    let receivedAt: Date
}

private func aircraftTravelBearingDegrees(points: [AircraftMapPoint]) -> Double? {
    guard let latest = points.last else { return nil }
    for earlier in points.dropLast().reversed() {
        guard let relative = RidGeometry.relativePosition(
            fromLatitude: earlier.latitude,
            longitude: earlier.longitude,
            toLatitude: latest.latitude,
            longitude: latest.longitude
        ), relative.distanceMeters >= OperationalMapGeometry.minimumTravelBearingDisplacementMeters
        else { continue }
        return relative.bearingDegrees
    }
    return points.last?.headingDegrees
}

private struct StaticMapRenderState: Equatable {
    let artifacts: CaltopoArtifactSnapshot
    let airspaceRecords: [OperationalFacilityMapRecord]
    let notamsEnabled: Bool
    let notamsVisible: Bool
    let notices: [OperationalNotam]
    let landRestrictionsEnabled: Bool
    let landRestrictionsVisible: Bool
    let landAreas: [OperationalLandArea]
    let inset: Bool
}

private struct AircraftTrackRenderInput: Equatable {
    let aircraftID: String
    let points: [AircraftMapPoint]

    init(track: RidAircraftTrack, seiPoints: [AppleSEIMapPoint]) {
        aircraftID = track.aircraftID
        var accepted = track.points.map {
            AircraftMapPoint(
                latitude: $0.latitude,
                longitude: $0.longitude,
                altitudeMeters: $0.altitudeMeters,
                headingDegrees: $0.headingDegrees,
                receivedAt: $0.receivedAt
            )
        }
        // Add the live head for rendering only; it is not an archived/published waypoint.
        let live = track.lastObservation
        if accepted.last?.receivedAt != live.receivedAt {
            accepted.append(AircraftMapPoint(
                latitude: live.latitude,
                longitude: live.longitude,
                altitudeMeters: live.altitudeMeters,
                headingDegrees: live.headingDegrees,
                receivedAt: live.receivedAt
            ))
        }
        let streamed = seiPoints.map {
            AircraftMapPoint(
                latitude: $0.latitude,
                longitude: $0.longitude,
                altitudeMeters: $0.altitudeMeters,
                headingDegrees: $0.courseDegrees,
                receivedAt: $0.receivedAt
            )
        }
        points = OperationalTrackTimeline.merged(primary: accepted, supplementary: streamed, receivedAt: { $0.receivedAt })
    }
}

/// Flight-set fingerprint: full polyline rebuild only when this changes (or ≥1 s throttle).
private struct AircraftFlightSetState: Equatable {
    struct Entry: Equatable {
        let aircraftID: String
        let showFullFlightTrack: Bool
        let archiveTrackColor: String
        let activeTrackColor: String
    }
    let entries: [Entry]
    let inset: Bool
}

/// Annotation / live-head state — updates without tearing down polylines.
private struct AircraftAnnotationRenderState: Equatable {
    struct Head: Equatable {
        let aircraftID: String
        let latitude: Double
        let longitude: Double
        let pointCount: Int
        let lastReceivedAt: Date?

        static func == (lhs: Head, rhs: Head) -> Bool {
            guard lhs.aircraftID == rhs.aircraftID,
                  lhs.pointCount == rhs.pointCount
            else { return false }
            // Ignore lastReceivedAt: RID ticks with unchanged geometry must not
            // force a full annotation pass. Staleness uses positionIconAlpha.
            return abs(lhs.latitude - rhs.latitude)
                    <= AircraftMapAnnotationDiff.coordinateEpsilonDegrees
                && abs(lhs.longitude - rhs.longitude)
                    <= AircraftMapAnnotationDiff.coordinateEpsilonDegrees
        }
    }
    let heads: [Head]
    let display: [String: AircraftMapDisplay]
    let altitude: [String: OperationalAircraftAltitudeDisplay]
    let inset: Bool
    let predictiveHeadEnabled: Bool
    let focusedAircraftID: String?
    let followFocusedDrone: Bool
    let operatorAdjustedViewport: Bool
    let predictionSecond: Int?
    let positionIconAlphaByAircraftID: [String: Double]
}

private struct AircraftMapRenderState: Equatable {
    let flightSet: AircraftFlightSetState
    let annotations: AircraftAnnotationRenderState
    /// Full merged tracks — not part of Equatable; used only when rebuilding polylines.
    let tracks: [AircraftTrackRenderInput]

    static func == (lhs: AircraftMapRenderState, rhs: AircraftMapRenderState) -> Bool {
        lhs.flightSet == rhs.flightSet && lhs.annotations == rhs.annotations
    }
}

private struct AircraftAOLDetailsLink: View {
    @AppStorage(DisplayUnits.storageKey) private var displayUnitsPreference = DisplayUnits.imperial.rawValue
    let details: String

    var body: some View {
        NavigationLink("AOL details") {
            ScrollView {
                Text(details)
                    .foregroundStyle(.primary)
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding()
            }
            .navigationTitle("AOL details")
            .navigationBarTitleDisplayMode(.inline)
        }
    }
}

private struct PilotDisplaySettingsView: View {
    @AppStorage(DisplayUnits.storageKey) private var displayUnitsPreference = DisplayUnits.imperial.rawValue
    let selection: PilotDisplaySelection
    let track: RidAircraftTrack?
    let altitudeDisplay: OperationalAircraftAltitudeDisplay?
    @Binding var followFocusedDrone: Bool
    @State private var showTakeoffCalibration = false
    let onCalibrateAltitude: () -> Void
    @ObservedObject var store: ApplePilotDisplayStore
    @Environment(\.dismiss) private var dismiss

    private let palette = [
        defaultActiveTrackColor, defaultArchiveTrackColor, "#E53935", "#FB8C00",
        "#FDD835", "#43A047", "#00ACC1", "#3949AB", "#8E24AA",
        "#6D4C41", "#FFFFFF", "#212121",
    ]

    private var preference: PilotDisplayPreference {
        store.preference(for: selection.pilotCallsign)
    }

    var body: some View {
        NavigationStack {
            Form {
                if let observation = track?.lastObservation {
                    Section(selection.displayName) {
                        LabeledContent(
                            "Location",
                            value: String(format: "%.6f, %.6f", observation.latitude, observation.longitude)
                        )
                        LabeledContent("Altitude MSL", value: altitudeDisplay?.positionStale == true ? "POS?" : observation.altitudeMeters.map { DisplayUnits.current.length($0) } ?? "Unk")
                        LabeledContent("ATO", value: altitudeDisplay?.atoLabel ?? "Unk")
                        LabeledContent("AOL · \(DisplayUnits.current.feet(200)) radius") {
                            Button(altitudeDisplay?.aolLabel ?? "Unk") { showTakeoffCalibration = true }
                                .buttonStyle(.plain)
                                .disabled(altitudeDisplay?.aolLabel != "CAL")
                                .foregroundStyle(altitudeDisplay?.aolLabel == "CAL" ? Color.orange : altitudeDisplay?.positionStale != true && altitudeDisplay?.aol.status == .available && (altitudeDisplay?.aol.feet ?? 0) < 0 ? Color.red : Color.primary)
                        }
                        LabeledContent("AGL") {
                            Button(altitudeDisplay?.aglLabel ?? "Unk") { showTakeoffCalibration = true }
                                .buttonStyle(.plain)
                                .disabled(altitudeDisplay?.aglLabel != "CAL")
                                .foregroundStyle(altitudeDisplay?.aglLabel == "CAL" ? Color.orange : Color.primary)
                        }
                        LabeledContent("Range from takeoff", value: altitudeDisplay?.rangeLabel ?? "Unk")
                        LabeledContent("Heading", value: altitudeDisplay?.positionStale == true ? "POS?" : measurement(observation.headingDegrees, scale: 1, unit: "°"))
                        LabeledContent("Speed", value: altitudeDisplay?.positionStale == true ? "POS?" : observation.speedMetersPerSecond.map { DisplayUnits.current.speed($0) } ?? "Unk")
                        Text("Only calibrate while hovering at an independently established \(DisplayUnits.current.feet(50, decimals: 2)) directly above the launch point. This also supplies the AOL launch reference.").font(.caption)
                        Button("Calibrate 50' ATO") { showTakeoffCalibration = true }
                            .takeoffCalibrationPanel(isPresented: $showTakeoffCalibration,
                                enabled: observation.altitudeMeters != nil && altitudeDisplay?.positionStale == false,
                                calibrate: onCalibrateAltitude)
                            .disabled(observation.altitudeMeters == nil || altitudeDisplay?.positionStale != false)
                        AircraftAOLDetailsLink(details: altitudeDisplay?.aol.details ?? OperationalAOLState.explanation)
                    }
                }
                Section("Map") {
                    Toggle("Follow focused drone", isOn: $followFocusedDrone)
                    Toggle("Camera footprint", isOn: Binding(
                        get: { store.cameraFootprintEnabled(for: selection.remoteID) },
                        set: { store.setCameraFootprintEnabled($0,for:selection.remoteID) }
                    ))
                }
                if !selection.pilotCallsign.isEmpty {
                    Section(selection.pilotCallsign == selection.remoteID ? "Drone display" : "Pilot Display: \(selection.pilotCallsign)") {
                        colorRow("Active", selected: preference.activeTrackColor) { color in
                            var updated = preference
                            updated.activeTrackColor = color
                            store.save(updated, for: selection.pilotCallsign)
                        }
                        colorRow("Archive", selected: preference.archiveTrackColor) { color in
                            var updated = preference
                            updated.archiveTrackColor = color
                            store.save(updated, for: selection.pilotCallsign)
                        }
                        colorRow("Bearing Line Color", selected: preference.resolvedBearingColor) { color in
                            var updated = preference
                            updated.bearingColor = color
                            store.save(updated, for: selection.pilotCallsign)
                        }
                        Toggle("Bearing", isOn: Binding(
                            get: { preference.bearingEnabled },
                            set: { enabled in
                                var updated = preference
                                updated.bearingEnabled = enabled
                                store.save(updated, for: selection.pilotCallsign)
                            }
                        ))
                        Button("Reset", role: .destructive) { store.reset(selection.pilotCallsign) }
                    }
                }
            }
            .navigationTitle("Drone Inspector")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } }
            }
        }
    }

    private func measurement(_ value: Double?, scale: Double, unit: String) -> String {
        guard let value, value.isFinite else { return "Unk" }
        return String(format: "%.0f %@", value * scale, unit)
    }

    private func feet(_ value: Double?, stale: Bool = false) -> String {
        guard let value, value.isFinite else { return "Unk" }
        return DisplayUnits.current.feet(value) + (stale ? "?" : "")
    }

    private func colorRow(
        _ title: String,
        selected: String,
        onSelect: @escaping (String) -> Void
    ) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Circle().fill(Color(uiColor: UIColor(hex: selected) ?? .systemBlue)).frame(width: 28, height: 28)
                Text(title)
                Spacer()
                Text(selected).foregroundStyle(.secondary).monospaced()
            }
            LazyVGrid(columns: Array(repeating: GridItem(.flexible()), count: 6), spacing: 10) {
                ForEach(palette, id: \.self) { color in
                    Button { onSelect(color) } label: {
                        Circle()
                            .fill(Color(uiColor: UIColor(hex: color) ?? .systemBlue))
                            .frame(width: 36, height: 36)
                            .overlay(Circle().stroke(.primary, lineWidth: selected == color ? 3 : 1))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(title) \(color)")
                }
            }
        }
    }
}

private final class ViewportPreservingMKMapView: MKMapView {
    var onBoundsLayout: ((MKMapView) -> Void)?

    override func layoutSubviews() {
        super.layoutSubviews()
        onBoundsLayout?(self)
    }
}

private struct OperationalMKMapView: UIViewRepresentable {
    @AppStorage(DisplayUnits.storageKey) private var displayUnitsPreference = DisplayUnits.imperial.rawValue
    let tracks: [RidAircraftTrack]
    let seiTrackPointsByAircraftID: [String: [AppleSEIMapPoint]]
    let positionFreshnessRefreshToken: Int
    let aircraftDisplay: [String: AircraftMapDisplay]
    let altitudeDisplay: [String: OperationalAircraftAltitudeDisplay]
    let cameraFovByAircraftID: [String: CameraFovBoundaryBearings]
    let cameraFootprintInputProvider: () -> [CameraFootprintAttempt]
    var mapCoverageFeedProvider: () -> (samples: [MapCoverageFeedSample], anySEI: Bool) = { ([], false) }
    var mapCoverageIncidentID: String = ""
    var mapCoverageRefreshToken: Int = 0
    let clues: [OperationalClueRecord]
    let artifacts: CaltopoArtifactSnapshot
    let airspaceState: OperationalAirspaceState
    let notamState: AppleNotamState
    let landRestrictionState: AppleLandRestrictionState
    let baseLayer: OperationalMapBaseLayer
    let mappingLayers: [MappingLayer]
    let showContours: Bool
    let tileCacheRevision: Int
    let operatorCoordinate: CLLocationCoordinate2D?
    let deviceGpsRecenterToken: UUID?
    let operatorStatusLines: [String]
    @Binding var viewport: MKCoordinateRegion
    let viewportMemory: AppleMapViewportMemory
    let inset: Bool
    let predictiveHeadEnabled: Bool
    let focusedAircraftID: String?
    let followFocusedDrone: Bool
    let followResumeEpoch: Int
    let artifactZoomRequest: ArtifactZoomRequest?
    let notamZoomRequest: AppleNotamMapFocusRequest?
    let onNotamZoomConsumed: (UUID) -> Void
    @Binding var operatorAdjustedViewport: Bool
    let onSelectClue: ([UUID]) -> Void
    let onSelectArtifact: (String, String?, OperationalNotam?) -> Void
    let onSelectAircraft: (String) -> Void
    let onOperatorViewportGesture: () -> Void
    let onAttributionViewportChanged: (EsriImageryViewport) -> Void
    let onLongPressTile: (Int, Int, Int) -> Void
    /// BTRX bearing layer (Developer Tools); nil without a Desk Pod center.
    var btrx: BtrxDeskPodCenter? = nil
    var onSelectBtrx: ((CGPoint, [UInt64]) -> Void)? = nil
    /// A BTRX popup is open: the next map tap only closes it.
    var btrxPopupOpen = false
    var onDismissBtrxPopup: (() -> Void)? = nil
    var onDeskPodDoubleTap: (() -> Void)? = nil
    var onPinnedBtrx: ((UInt64) -> Void)? = nil
    var btrxFocusRequest: BtrxFocusRequest? = nil
    /// Inspected BTRX source: the camera crosshair's distance/bearing target (else the focused one).
    var btrxCrosshairKey: UInt64? = nil

    func makeCoordinator() -> Coordinator {
        Coordinator(
            viewport: $viewport,
            viewportMemory: viewportMemory,
            operatorAdjustedViewport: $operatorAdjustedViewport,
            onSelectClue: onSelectClue,
            onSelectArtifact: onSelectArtifact,
            onSelectAircraft: onSelectAircraft,
            onOperatorViewportGesture: onOperatorViewportGesture,
            onAttributionViewportChanged: onAttributionViewportChanged,
            onLongPressTile: onLongPressTile
        )
    }

    func makeUIView(context: Context) -> MKMapView {
        let map = ViewportPreservingMKMapView()
        map.delegate = context.coordinator
        map.showsCompass = false
        map.showsScale = false
        let scale = UnitMapScaleView()
        scale.refresh(on: map)
        scale.accessibilityIdentifier = "RID2CaltopoMapScale"
        scale.isHidden = false
        scale.alpha = 1
        scale.translatesAutoresizingMaskIntoConstraints = false
        scale.isUserInteractionEnabled = false
        map.addSubview(scale)
        NSLayoutConstraint.activate([
            scale.leadingAnchor.constraint(equalTo: map.safeAreaLayoutGuide.leadingAnchor, constant: 12),
            // Keep the legal attribution/link clear below the scale control.
            scale.bottomAnchor.constraint(equalTo: map.safeAreaLayoutGuide.bottomAnchor, constant: -48),
            scale.widthAnchor.constraint(equalToConstant: 180),
            scale.heightAnchor.constraint(equalToConstant: 32),
        ])
        map.pointOfInterestFilter = .excludingAll
        context.coordinator.beginProgrammaticViewportChangeForSetup()
        map.setRegion(viewportMemory.region, animated: false)
        context.coordinator.endProgrammaticViewportChangeForSetup()
        if !inset {
            let compass = MKCompassButton(mapView: map)
            compass.compassVisibility = .adaptive
            compass.translatesAutoresizingMaskIntoConstraints = false
            compass.accessibilityLabel = "Return map to north up"
            map.addSubview(compass)
            NSLayoutConstraint.activate([
                compass.trailingAnchor.constraint(equalTo: map.trailingAnchor, constant: -8),
                compass.topAnchor.constraint(equalTo: map.safeAreaLayoutGuide.topAnchor, constant: 58),
            ])
        }
        context.coordinator.installLongPress(on: map)
        context.coordinator.installArtifactTap(on: map)
        context.coordinator.btrxMap.onDeskPodDoubleTap = onDeskPodDoubleTap
        context.coordinator.btrxMap.attach(btrx, map: map, inset: inset)
        map.onBoundsLayout = { [weak coordinator = context.coordinator] map in
            coordinator?.restoreViewportBoundsIfNeeded(on: map)
            coordinator?.reportAttributionViewport(map)
        }
        return map
    }

    static func dismantleUIView(_ map: MKMapView, coordinator: Coordinator) {
        coordinator.footprintView.stop()
        MapCoverageRuntime.shared.saveIfDirty()
        // Capture synchronously into reference storage so a full/PiP replacement
        // cannot outrun SwiftUI binding delivery. Do not write a Binding here:
        // doing so re-enters StoredLocation teardown and can trigger an
        // exclusivity trap when leaving Live View.
        coordinator.captureViewportForTransition(from: map)
        (map as? ViewportPreservingMKMapView)?.onBoundsLayout = nil
        map.delegate = nil
    }

    func updateUIView(_ map: MKMapView, context: Context) {
        context.coordinator.onAttributionViewportChanged = onAttributionViewportChanged
        defer {
            context.coordinator.btrxMap.onSelect = onSelectBtrx
            context.coordinator.btrxMap.popupOpen = btrxPopupOpen
            context.coordinator.btrxMap.onDismissPopup = onDismissBtrxPopup
            context.coordinator.btrxMap.onPinned = onPinnedBtrx
            context.coordinator.btrxMap.onDeskPodDoubleTap = onDeskPodDoubleTap
            context.coordinator.btrxMap.attach(btrx, map: map, inset: inset)
            context.coordinator.btrxMap.crosshairKey = btrxCrosshairKey
            if let request = btrxFocusRequest, request.id != context.coordinator.btrxFocusHandled {
                context.coordinator.btrxFocusHandled = request.id
                context.coordinator.btrxMap.focus(request.source)
            }
        }
        context.coordinator.updateMappingLayers(on:map,layers:mappingLayers)
        context.coordinator.onSelectAircraft = onSelectAircraft
        if let scale = map.subviews.first(where: { $0.accessibilityIdentifier == "RID2CaltopoMapScale" }) {
            scale.isHidden = false
            scale.alpha = 1
            (scale as? UnitMapScaleView)?.refresh(on: map)
            map.bringSubviewToFront(scale)
        }
        context.coordinator.onSelectClue = onSelectClue
        context.coordinator.onSelectArtifact = onSelectArtifact
        context.coordinator.onOperatorViewportGesture = onOperatorViewportGesture
        context.coordinator.onLongPressTile = onLongPressTile
        map.showsUserLocation = false
        context.coordinator.applyDeviceGpsRecenterIfNeeded(
            on: map,
            token: deviceGpsRecenterToken,
            coordinate: operatorCoordinate,
            inset: inset
        )
        context.coordinator.updateOperatorLocation(
            on: map,
            coordinate: operatorCoordinate,
            inset: inset,
            statusLines: operatorStatusLines
        )
        let fallbackTrackCoordinates = tracks.flatMap { track -> [CLLocationCoordinate2D] in
            var coordinates: [CLLocationCoordinate2D] = []
            if let latitude = track.lastObservation.operatorLatitude,
               let longitude = track.lastObservation.operatorLongitude {
                let operatorCoordinate = CLLocationCoordinate2D(
                    latitude: latitude,
                    longitude: longitude
                )
                if CLLocationCoordinate2DIsValid(operatorCoordinate), latitude != 0, longitude != 0 {
                    coordinates.append(operatorCoordinate)
                }
            }
            let latestSEI = seiTrackPointsByAircraftID[track.aircraftID]?.last
            let aircraftCoordinate = CLLocationCoordinate2D(
                latitude: latestSEI?.latitude ?? track.lastObservation.latitude,
                longitude: latestSEI?.longitude ?? track.lastObservation.longitude
            )
            if CLLocationCoordinate2DIsValid(aircraftCoordinate) {
                coordinates.append(aircraftCoordinate)
            }
            return coordinates
        }
        let fallbackStartupCoordinates =
            fallbackTrackCoordinates
            + artifacts.points.map { $0.coordinate.clCoordinate }
            + artifacts.lines.flatMap { $0.coordinates.map(\.clCoordinate) }
            + artifacts.polygons.flatMap { $0.coordinates.map(\.clCoordinate) }
        context.coordinator.rescueInitialOperationalViewport(
            on: map,
            operatorCoordinate: operatorCoordinate,
            fallbackCoordinates: fallbackStartupCoordinates,
            allowed: !operatorAdjustedViewport
                && focusedAircraftID == nil
        )
        if map.userTrackingMode != .none {
            map.setUserTrackingMode(.none, animated: false)
        }

        context.coordinator.updateTiles(
            on: map,
            baseLayer: baseLayer,
            contours: showContours,
            revision: tileCacheRevision
        )
        context.coordinator.footprintView.target = { [weak btrxMap = context.coordinator.btrxMap] in btrxMap?.crosshairTarget() }
        context.coordinator.footprintView.bind(on: map, inputs: cameraFootprintInputProvider)
        _ = mapCoverageRefreshToken
        let coverageFeed = mapCoverageFeedProvider
        let coverageIncident = mapCoverageIncidentID
        Task { @MainActor in
            let feed = coverageFeed()
            MapCoverageRuntime.shared.openIncident(coverageIncident)
            MapCoverageRuntime.shared.ingest(feed.samples, anySEI: feed.anySEI)
            context.coordinator.coverageAttachment.update(on: map, below: context.coordinator.btrxMap.overlay)
        }
        context.coordinator.updateOperationalOverlays(
            on: map,
            tracks: tracks,
            seiTrackPointsByAircraftID: seiTrackPointsByAircraftID,
            positionFreshnessRefreshToken: positionFreshnessRefreshToken,
            aircraftDisplay: aircraftDisplay,
            altitudeDisplay: altitudeDisplay,
            cameraFovByAircraftID: cameraFovByAircraftID,
            clues: clues,
            artifacts: artifacts,
            airspaceState: airspaceState,
            notamState: notamState,
            landRestrictionState: landRestrictionState,
            inset: inset,
            predictiveHeadEnabled: predictiveHeadEnabled,
            focusedAircraftID: focusedAircraftID,
            followFocusedDrone: followFocusedDrone,
            followResumeEpoch: followResumeEpoch,
            operatorAdjustedViewportSnapshot: operatorAdjustedViewport
        )
        if let artifactZoomRequest {
            context.coordinator.zoomToArtifact(artifactZoomRequest, on: map)
        }
        if !inset, let request = notamZoomRequest, map.bounds.width > 0, map.bounds.height > 0 {
            context.coordinator.zoomToNotam(request, on: map)
            DispatchQueue.main.async { onNotamZoomConsumed(request.id) }
        }
        context.coordinator.reportAttributionViewport(map)
    }

    final class Coordinator: NSObject, MKMapViewDelegate, UIGestureRecognizerDelegate {
        @Binding private var viewport: MKCoordinateRegion
        private let viewportMemory: AppleMapViewportMemory
        @Binding private var operatorAdjustedViewport: Bool
        let footprintView = CameraFootprintMapView()
        let coverageAttachment = MapCoverageMapAttachment()
        let btrxMap = BtrxBearingMapController()
        var btrxFocusHandled: UUID?
        /// Build 495: static overlays from the previous state, removed once the new ones are added.
        private var staleStaticOverlays: [MKOverlay] = []

        /// Build 495: add an .aboveLabels overlay below the BTRX overlay when that is on the map, so the
        /// BTRX overlay stays on top without being removed and re-added (which blinked the layers under it).
        fileprivate func addAboveLabels(_ overlay: MKOverlay, on map: MKMapView) {
            let btrx = btrxMap.overlay
            if map.overlays(in: .aboveLabels).contains(where: { $0 === btrx }) {
                map.insertOverlay(overlay, below: btrx)
            } else {
                map.addOverlay(overlay, level: .aboveLabels)
            }
        }
        private var tileFingerprint = ""
        private var mappingLayerFingerprint: [MappingLayer] = []
        private var mappingBoundaryFingerprint: [Bool] = []
        private var lastMappingZoomToken: UUID?
        private var lastDeviceGpsRecenterToken: UUID?
        private var pendingDeviceGpsRecenter = false
        private var lastMappingReadySignature = ""
        private var staticRenderState: StaticMapRenderState?
        private var aircraftRenderState: AircraftMapRenderState?
        /// Full-flight + active polylines keyed by aircraft; swapped individually on append.
        private var aircraftFlightPolylinesByID: [String: StyledPolyline] = [:]
        private var aircraftActivePolylinesByID: [String: StyledPolyline] = [:]
        private var aircraftBearingPolylinesByID: [String: StyledPolyline] = [:]
        private var aircraftAnnotationsByRemoteID: [String: AircraftAnnotation] = [:]
        private var lastAircraftAnnotationApplyAt: TimeInterval = 0
        private var clueAnnotationsByID: [UUID: ClueAnnotation] = [:]
        private var positionTimingByAircraftID: [String: Date] = [:]
        private var operatorCoordinate: CLLocationCoordinate2D?
        private var operatorCircle: MKCircle?
        private var operatorAnnotation: OperatorDeviceAnnotation?
        private var lastArtifactZoomRequestID: UUID?
        private var lastNotamZoomRequestID: UUID?
        private enum InitialViewportSource {
            case none
            case fallbackOperationalData
            case operatorLocation
            case preservedTransition
        }
        private var initialViewportSource: InitialViewportSource
        private var updating = false
        /// Nested programmatic region changes must not be treated as operator pans.
        private var programmaticViewportChangeDepth = 0
        private var currentInset = false
        private var lastCenteredFocusedAircraftID: String?
        private var lastFollowCenterAt: TimeInterval = 0
        private var lastFollowCenterCoordinate: CLLocationCoordinate2D?
        private var appliedFollowResumeEpoch = -1
        private var currentFocusedAircraftID: String?
        private let pendingVisibleMapRect: MKMapRect?
        private var restoredViewportBounds = false
        private var regionChangeWasUserGesture = false
        private static let followCenterMinInterval: TimeInterval = 0.5
        private static let followCenterMinMoveMeters: CLLocationDistance = 1.0
        var onSelectClue: ([UUID]) -> Void
        var onSelectArtifact: (String, String?, OperationalNotam?) -> Void
        var onSelectAircraft: (String) -> Void
        var onOperatorViewportGesture: () -> Void
        var onAttributionViewportChanged: (EsriImageryViewport) -> Void
        private var lastAttributionViewport: EsriImageryViewport?
        var onLongPressTile: (Int, Int, Int) -> Void

        private var isProgrammaticViewportChange: Bool { programmaticViewportChangeDepth > 0 }

        private func beginProgrammaticViewportChange() {
            programmaticViewportChangeDepth += 1
        }

        private func endProgrammaticViewportChange() {
            programmaticViewportChangeDepth = max(0, programmaticViewportChangeDepth - 1)
        }

        /// makeUIView initial region must not look like an operator pan.
        func beginProgrammaticViewportChangeForSetup() { beginProgrammaticViewportChange() }
        func endProgrammaticViewportChangeForSetup() { endProgrammaticViewportChange() }

        init(
            viewport: Binding<MKCoordinateRegion>,
            viewportMemory: AppleMapViewportMemory,
            operatorAdjustedViewport: Binding<Bool>,
            onSelectClue: @escaping ([UUID]) -> Void,
            onSelectArtifact: @escaping (String, String?, OperationalNotam?) -> Void,
            onSelectAircraft: @escaping (String) -> Void,
            onOperatorViewportGesture: @escaping () -> Void,
            onAttributionViewportChanged: @escaping (EsriImageryViewport) -> Void,
            onLongPressTile: @escaping (Int, Int, Int) -> Void
        ) {
            _viewport = viewport
            self.viewportMemory = viewportMemory
            _operatorAdjustedViewport = operatorAdjustedViewport
            pendingVisibleMapRect = viewportMemory.hasOperationalViewport
                ? viewportMemory.visibleMapRect
                : nil
            initialViewportSource = pendingVisibleMapRect == nil ? .none : .preservedTransition
            self.onSelectClue = onSelectClue
            self.onSelectArtifact = onSelectArtifact
            self.onSelectAircraft = onSelectAircraft
            self.onOperatorViewportGesture = onOperatorViewportGesture
            self.onAttributionViewportChanged = onAttributionViewportChanged
            self.onLongPressTile = onLongPressTile
        }

        func installLongPress(on map: MKMapView) {
            let gesture = UILongPressGestureRecognizer(target: self, action: #selector(handleLongPress(_:)))
            gesture.minimumPressDuration = 0.5
            map.addGestureRecognizer(gesture)
        }

        @objc private func handleLongPress(_ gesture: UILongPressGestureRecognizer) {
            guard gesture.state == .began,
                  let map = gesture.view as? MKMapView,
                  map.bounds.width > 0,
                  map.visibleMapRect.width > 0
            else { return }
            let coordinate = map.convert(gesture.location(in: map), toCoordinateFrom: map)
            let zoom = OperationalVisibleMapTile.zoomLevel(
                worldMapWidth: MKMapSize.world.width,
                visibleMapWidth: map.visibleMapRect.width,
                viewportWidth: map.bounds.width
            )
            let tile = OperationalVisibleMapTile.tile(
                latitude: coordinate.latitude,
                longitude: coordinate.longitude,
                zoom: zoom
            )
            onLongPressTile(tile.zoom, tile.x, tile.y)
        }

        func updateMappingLayers(on map:MKMapView,layers:[MappingLayer]) {
            let boundaries=layers.map{UserDefaults.standard.object(forKey:"mapping.soft.\($0.id)") as? Bool ?? true}
            let previewID = AppleMappingLayerStore.shared.localPreviewID
            let zoomToken = AppleMappingLayerStore.shared.localPreviewZoomToken
            let signature = layers.map(\.id).joined(separator: ",") + "|" + boundaries.map { $0 ? "1" : "0" }.joined()
            if layers != mappingLayerFingerprint || boundaries != mappingBoundaryFingerprint {
                mappingLayerFingerprint=layers;mappingBoundaryFingerprint=boundaries
                map.removeOverlays(map.overlays.filter { $0 is MappingLayerTileOverlay })
                for layer in layers { map.addOverlay(MappingLayerTileOverlay(layer),level:.aboveRoads) }
                if signature != lastMappingReadySignature {
                    lastMappingReadySignature = signature
                    AppleLog.debug("MapPane", "Mapping layers ready count=\(layers.count) selected=\(previewID.map { String($0.prefix(8)) } ?? "none")")
                }
            }
            let preview = previewID.flatMap { id in layers.first(where: { $0.id == id }) }
            let hasBounds = preview?.bounds?.count == 4
            // Token set only by selectLocal; cold start has nil token so this never zooms.
            if MappingLocalPreviewZoom.shouldZoom(
                token: zoomToken,
                lastConsumed: lastMappingZoomToken,
                hasUsableBounds: hasBounds
            ), let preview, let bounds = preview.bounds, bounds.count == 4 {
                lastMappingZoomToken = zoomToken
                let region = MKCoordinateRegion(
                    center: CLLocationCoordinate2D(latitude: (bounds[1] + bounds[3]) / 2, longitude: (bounds[0] + bounds[2]) / 2),
                    span: MKCoordinateSpan(latitudeDelta: max(0.001, (bounds[3] - bounds[1]) * 1.2), longitudeDelta: max(0.001, (bounds[2] - bounds[0]) * 1.2))
                )
                map.setRegion(region, animated: true)
                AppleLog.debug("MapPane", "MapLayer show id=\(preview.id.prefix(8)) tiles=1 z=\(preview.minZoom)-\(preview.maxZoom)")
            } else if MappingLocalPreviewZoom.shouldConsume(token: zoomToken, lastConsumed: lastMappingZoomToken) {
                lastMappingZoomToken = zoomToken
                let reason: String
                if previewID == nil { reason = "none" }
                else if preview == nil { reason = "unregistered" }
                else if !hasBounds { reason = "no-bounds" }
                else { reason = "other" }
                AppleLog.warning("MapPane", "MapLayer show id=\(previewID.map { String($0.prefix(8)) } ?? "none") reason=\(reason)")
            }
        }

        func applyDeviceGpsRecenterIfNeeded(
            on map: MKMapView,
            token: UUID?,
            coordinate: CLLocationCoordinate2D?,
            inset: Bool
        ) {
            guard !inset else { return }
            let hasFix = coordinate.map(CLLocationCoordinate2DIsValid) ?? false
            let plan = DeviceGpsRecenter.plan(
                token: token,
                lastConsumed: lastDeviceGpsRecenterToken,
                hasDeviceFix: hasFix
            )
            if plan.consumeRequest {
                lastDeviceGpsRecenterToken = token
                pendingDeviceGpsRecenter = plan.pendingUntilFix
                if plan.centerNow, let coordinate {
                    centerOnDeviceGps(map, coordinate: coordinate)
                }
            }
            if DeviceGpsRecenter.shouldApplyPending(pending: pendingDeviceGpsRecenter, hasDeviceFix: hasFix),
               let coordinate {
                pendingDeviceGpsRecenter = false
                centerOnDeviceGps(map, coordinate: coordinate)
            }
        }

        private func centerOnDeviceGps(_ map: MKMapView, coordinate: CLLocationCoordinate2D) {
            beginProgrammaticViewportChange()
            var region = map.region
            if region.span.latitudeDelta <= 0 || region.span.longitudeDelta <= 0 {
                region.span = MKCoordinateSpan(latitudeDelta: 0.08, longitudeDelta: 0.08)
            }
            region.center = coordinate
            map.setRegion(region, animated: true)
            endProgrammaticViewportChange()
            viewport = region
            viewportMemory.region = region
            viewportMemory.visibleMapRect = validVisibleMapRect(from: map)
            viewportMemory.hasOperationalViewport = true
            AppleLog.debug("MapPane", "Map recentered on device GPS after clearing location override")
        }

        func updateTiles(
            on map: MKMapView,
            baseLayer: OperationalMapBaseLayer,
            contours: Bool,
            revision: Int
        ) {
            let fingerprint = OperationalMapTileLayerState.fingerprint(
                baseLayer: baseLayer,
                contours: contours,
                offlineOnly: false,
                revision: revision
            )
            guard fingerprint != tileFingerprint else { return }
            tileFingerprint = fingerprint
            map.removeOverlays(map.overlays.filter { $0 is CachedMapTileOverlay })
            let base = CachedMapTileOverlay(baseLayer: baseLayer)
            base.canReplaceMapContent = true
            map.insertOverlay(base, at: 0, level: .aboveRoads)
            if contours {
                addAboveLabels(CachedMapTileOverlay(contours: true), on: map)
            }
        }

        @MainActor
        func updateOperatorLocation(
            on map: MKMapView,
            coordinate: CLLocationCoordinate2D?,
            inset: Bool,
            statusLines: [String]
        ) {
            currentInset = inset
            guard let coordinate, CLLocationCoordinate2DIsValid(coordinate) else {
                if let operatorCircle { map.removeOverlay(operatorCircle) }
                if let operatorAnnotation { map.removeAnnotation(operatorAnnotation) }
                operatorCircle = nil
                operatorAnnotation = nil
                operatorCoordinate = nil
                return
            }

            let movementMeters = self.operatorCoordinate.map {
                CLLocation(latitude: $0.latitude, longitude: $0.longitude).distance(
                    from: CLLocation(latitude: coordinate.latitude, longitude: coordinate.longitude)
                )
            } ?? .greatestFiniteMagnitude
            let insetChanged = operatorAnnotation?.inset != inset
            operatorAnnotation?.coordinate = coordinate
            operatorAnnotation?.statusLines = statusLines
            if let operatorAnnotation,
               let view = map.view(for: operatorAnnotation) as? MKMarkerAnnotationView {
                configureOperatorCallout(view, annotation: operatorAnnotation)
            }
            if movementMeters <= 5, !insetChanged, operatorCircle != nil, operatorAnnotation != nil {
                return
            }

            if let operatorCircle { map.removeOverlay(operatorCircle) }
            operatorCircle = MKCircle(
                center: coordinate,
                radius: OperationalFacilityMap.operatingRadiusStatuteMiles * 1_609.344
            )
            self.operatorCoordinate = coordinate
            if let operatorCircle { addAboveLabels(operatorCircle, on: map) }

            if operatorAnnotation == nil || insetChanged {
                if let operatorAnnotation { map.removeAnnotation(operatorAnnotation) }
                let annotation = OperatorDeviceAnnotation(
                    coordinate: coordinate,
                    inset: inset,
                    statusLines: statusLines
                )
                operatorAnnotation = annotation
                map.addAnnotation(annotation)
            }
        }

        func rescueInitialOperationalViewport(
            on map: MKMapView,
            operatorCoordinate: CLLocationCoordinate2D?,
            fallbackCoordinates: [CLLocationCoordinate2D],
            allowed: Bool
        ) {
            guard allowed, !currentInset,
                  map.bounds.width >= 32,
                  map.bounds.height >= 32
            else { return }

            // The operator's current position is the authoritative Live View
            // startup center. If Remote ID or CalTopo coordinates arrive first,
            // they may supply a temporary fallback, but a later location fix
            // gets one chance to replace it. A user gesture, focused drone, or
            // previous location center prevents repeating this startup correction.
            if let operatorCoordinate,
               CLLocationCoordinate2DIsValid(operatorCoordinate),
               !viewportMemory.hasCenteredOnLocation {
                viewportMemory.hasCenteredOnLocation = true
                initialViewportSource = .operatorLocation
                let region = MKCoordinateRegion(
                    center: operatorCoordinate,
                    span: MKCoordinateSpan(latitudeDelta: 0.08, longitudeDelta: 0.08)
                )
                beginProgrammaticViewportChange()
                map.setRegion(region, animated: false)
                endProgrammaticViewportChange()
                viewport = region
                viewportMemory.region = region
                viewportMemory.visibleMapRect = validVisibleMapRect(from: map)
                viewportMemory.hasOperationalViewport = true
                AppleLog.info(
                    "MapViewport",
                    "Initial center set from operator location"
                )
                return
            }

            guard initialViewportSource == .none else { return }
            let valid = fallbackCoordinates.filter(CLLocationCoordinate2DIsValid)
            guard let first = valid.first else { return }
            initialViewportSource = .fallbackOperationalData
            let points = valid.map(MKMapPoint.init)
            var rect = points.dropFirst().reduce(
                MKMapRect(origin: points[0], size: MKMapSize(width: 0, height: 0))
            ) { partial, point in
                partial.union(MKMapRect(origin: point, size: MKMapSize(width: 0, height: 0)))
            }
            beginProgrammaticViewportChange()
            if points.count > 1, rect.width > 0 || rect.height > 0 {
                if rect.width == 0 { rect = rect.insetBy(dx: -max(1, rect.height * 0.05), dy: 0) }
                if rect.height == 0 { rect = rect.insetBy(dx: 0, dy: -max(1, rect.width * 0.05)) }
                map.setVisibleMapRect(
                    rect,
                    edgePadding: UIEdgeInsets(top: 48, left: 48, bottom: 48, right: 48),
                    animated: false
                )
                viewport = map.region
                viewportMemory.region = map.region
                viewportMemory.visibleMapRect = validVisibleMapRect(from: map)
                viewportMemory.hasOperationalViewport = true
            } else {
                let span = MKCoordinateSpan(latitudeDelta: 0.08, longitudeDelta: 0.08)
                let region = MKCoordinateRegion(center: first, span: span)
                map.setRegion(region, animated: false)
                viewport = region
                viewportMemory.region = region
                viewportMemory.visibleMapRect = validVisibleMapRect(from: map)
                viewportMemory.hasOperationalViewport = true
            }
            endProgrammaticViewportChange()
            AppleLog.info("MapViewport", "Initial center set from available operational coordinates")
        }

        func updateOperationalOverlays(
            on map: MKMapView,
            tracks: [RidAircraftTrack],
            seiTrackPointsByAircraftID: [String: [AppleSEIMapPoint]],
            positionFreshnessRefreshToken: Int,
            aircraftDisplay: [String: AircraftMapDisplay],
            altitudeDisplay: [String: OperationalAircraftAltitudeDisplay],
            cameraFovByAircraftID: [String: CameraFovBoundaryBearings],
            clues: [OperationalClueRecord],
            artifacts: CaltopoArtifactSnapshot,
            airspaceState: OperationalAirspaceState,
            notamState: AppleNotamState,
            landRestrictionState: AppleLandRestrictionState,
            inset: Bool,
            predictiveHeadEnabled: Bool,
            focusedAircraftID: String?,
            followFocusedDrone: Bool,
            followResumeEpoch: Int,
            operatorAdjustedViewportSnapshot: Bool
        ) {
            updating = true
            currentInset = inset
            currentFocusedAircraftID = focusedAircraftID
            defer { updating = false }
            let nextStaticState = StaticMapRenderState(
                artifacts: artifacts,
                airspaceRecords: airspaceState.records,
                notamsEnabled: notamState.enabled,
                notamsVisible: notamState.visible,
                notices: notamState.notices,
                landRestrictionsEnabled: landRestrictionState.enabled,
                landRestrictionsVisible: landRestrictionState.visible,
                landAreas: landRestrictionState.areas,
                inset: inset
            )
            let staticChanged = nextStaticState != staticRenderState
            if staticChanged {
                staticRenderState = nextStaticState
                // Build 495: old static overlays are removed after the new ones are added (no gap).
                staleStaticOverlays = map.overlays.filter { overlay in
                    guard !(overlay is CachedMapTileOverlay) else { return false }
                    return (overlay as? StyledPolyline)?.layer == .staticMap
                        || (overlay as? StyledPolygon)?.layer == .staticMap
                }
                map.removeAnnotations(map.annotations.filter { annotation in
                    annotation is ClueAnnotation ? false :
                        (annotation as? MapLayerAnnotation)?.mapLayer == .staticMap
                })
            }

            let now = Date()
            let renderInputs = tracks.map { track in
                AircraftTrackRenderInput(
                    track: track,
                    seiPoints: seiTrackPointsByAircraftID[track.aircraftID] ?? []
                )
            }
            let renderInputByAircraftID = Dictionary(
                uniqueKeysWithValues: renderInputs.map { ($0.aircraftID, $0) }
            )
            _ = positionFreshnessRefreshToken
            let positionIconAlphaByAircraftID = Dictionary(uniqueKeysWithValues: tracks.map { track in
                let receivedAt = renderInputByAircraftID[track.aircraftID]?.points.last?.receivedAt
                return (
                    track.aircraftID,
                    OperationalAircraftDisplay.positionIconAlpha(
                        lastAcceptedPositionAt: receivedAt,
                        now: now
                    )
                )
            })
            // Camera FOV is intentionally excluded from this state. SEI changes
            // several times per second and is updated on the existing annotation
            // below so the aircraft icon and labels do not flash.
            let nextFlightSet = AircraftFlightSetState(
                entries: tracks.map { track in
                    let display = aircraftDisplay[track.aircraftID]
                        ?? AircraftMapDisplay(title: track.aircraftID, preference: PilotDisplayPreference(), showFullFlightTrack: false)
                    return AircraftFlightSetState.Entry(
                        aircraftID: track.aircraftID,
                        showFullFlightTrack: display.showFullFlightTrack,
                        archiveTrackColor: display.preference.archiveTrackColor,
                        activeTrackColor: display.preference.activeTrackColor
                    )
                },
                inset: inset
            )
            let nextAnnotations = AircraftAnnotationRenderState(
                heads: renderInputs.map { input in
                    let last = input.points.last
                    return AircraftAnnotationRenderState.Head(
                        aircraftID: input.aircraftID,
                        latitude: last?.latitude ?? 0,
                        longitude: last?.longitude ?? 0,
                        pointCount: input.points.count,
                        lastReceivedAt: last?.receivedAt
                    )
                },
                display: aircraftDisplay,
                altitude: altitudeDisplay,
                inset: inset,
                predictiveHeadEnabled: predictiveHeadEnabled,
                focusedAircraftID: focusedAircraftID,
                followFocusedDrone: followFocusedDrone,
                operatorAdjustedViewport: operatorAdjustedViewportSnapshot,
                predictionSecond: nil,
                positionIconAlphaByAircraftID: positionIconAlphaByAircraftID
            )
            let nextAircraftState = AircraftMapRenderState(
                flightSet: nextFlightSet,
                annotations: nextAnnotations,
                tracks: renderInputs
            )
            let previous = aircraftRenderState
            let flightSetChanged = previous?.flightSet != nextFlightSet
            let annotationsChanged = previous?.annotations != nextAnnotations
            // Full tear-down only when the flight set changes (or first paint). Point growth
            // replaces individual aircraft polylines below without rebuilding the whole layer.
            let shouldRebuildPolylines = flightSetChanged || previous == nil
            let previousIDs = Set(previous?.annotations.heads.map(\.aircraftID) ?? [])
            let nextIDs = Set(nextAnnotations.heads.map(\.aircraftID))
            let structuralAnnotationChange = shouldRebuildPolylines
                || previousIDs != nextIDs
                || previous?.annotations.focusedAircraftID != nextAnnotations.focusedAircraftID
                || previous?.annotations.inset != nextAnnotations.inset
                || previous?.annotations.followFocusedDrone != nextAnnotations.followFocusedDrone
            let annotationApplyDue = AircraftMapAnnotationUpdatePolicy.shouldApply(
                now: ProcessInfo.processInfo.systemUptime,
                lastAppliedAt: lastAircraftAnnotationApplyAt > 0 ? lastAircraftAnnotationApplyAt : nil,
                structuralChange: structuralAnnotationChange,
                quiet: OperationalModalQuiet.isQuiet
            )
            // RID position ticks must not reconfigure every annotation on every MainActor pass.
            let aircraftChanged = structuralAnnotationChange || (annotationsChanged && annotationApplyDue)
            if shouldRebuildPolylines {
                let rebuildStarted = ProcessInfo.processInfo.systemUptime
                map.removeOverlays(map.overlays.filter { overlay in
                    (overlay as? StyledPolyline)?.layer == .aircraft
                        || (overlay as? StyledPolygon)?.layer == .aircraft
                })
                aircraftFlightPolylinesByID.removeAll()
                aircraftActivePolylinesByID.removeAll()
                aircraftBearingPolylinesByID.removeAll()
                ClueTerrainDiagnostics.noteMapOverlayRebuild(
                    elapsedMs: (ProcessInfo.processInfo.systemUptime - rebuildStarted) * 1_000,
                    pointCount: renderInputs.reduce(0) { $0 + $1.points.count }
                )
            }
            if aircraftChanged {
                aircraftRenderState = nextAircraftState
                lastAircraftAnnotationApplyAt = ProcessInfo.processInfo.systemUptime
            }

            if aircraftChanged {
            let annotationApplyStarted = ProcessInfo.processInfo.systemUptime
            var pendingAnnotationAdds: [AircraftAnnotation] = []
            let renderCoordinates = Dictionary(uniqueKeysWithValues: tracks.compactMap { track -> (String, CLLocationCoordinate2D)? in
                guard let points = renderInputByAircraftID[track.aircraftID]?.points,
                      let latest = points.last else { return nil }
                let actual = MapCoordinate(latitude: latest.latitude, longitude: latest.longitude)
                return (track.aircraftID, actual.clCoordinate)
            })
            let statusLabels = Dictionary(uniqueKeysWithValues: tracks.map { track in
                let altitude = altitudeDisplay[track.aircraftID]
                // Fixed digit slots (Ken, Nov 23: the label jittered as ATO/AGL digits came and went).
                return (
                    track.aircraftID,
                    OperationalAircraftDisplay.headerStatus(
                        droneKey: track.aircraftID,
                        atoFeet: altitude?.atoFeet,
                        aglFeet: altitude?.aglFeet,
                        aglStale: altitude?.aglStale == true,
                        rangeFeet: altitude?.rangeFeet,
                        headingDegrees: renderInputByAircraftID[track.aircraftID].flatMap {
                            aircraftTravelBearingDegrees(points: $0.points)
                        },
                        positionStale: (positionIconAlphaByAircraftID[track.aircraftID] ?? 1) < 1,
                        aol: altitude?.aol,atoStatus:altitude?.atoStatus ?? .unknown,aglStatus:altitude?.aglStatus ?? .unknown,telemetryStale:altitude?.positionStale == true
                    )
                )
            })
            let labelLayouts: [String: MapAircraftLabelLayout]
            if inset {
                labelLayouts = [:]
            } else {
                let nameFont = UIFont.boldSystemFont(ofSize: 16)
                let statusFont = UIFont.monospacedDigitSystemFont(ofSize: 13, weight: .bold)
                // As wide as the usual widest values, so the strip does not resize as digits change.
                let statusReserve = max(
                    (fixedWidthStatusLabel(statusLabelReserve) as NSString).size(withAttributes: [.font: statusFont]).width,
                    ("ATO:POS? AGL:POS? AOL:POS? RNG:POS? HDG:POS?" as NSString).size(withAttributes: [.font: statusFont]).width)
                let inputs = tracks.compactMap { track -> MapAircraftLabelInput? in
                    guard let coordinate = renderCoordinates[track.aircraftID] else { return nil }
                    let anchor = map.convert(coordinate, toPointTo: map)
                    let title = aircraftDisplay[track.aircraftID]?.title ?? track.aircraftID
                    let status = statusLabels[track.aircraftID] ?? ""
                    let nameSize = (title as NSString).size(withAttributes: [.font: nameFont])
                    let statusSize = (status as NSString).size(withAttributes: [.font: statusFont])
                    return MapAircraftLabelInput(
                        id: track.aircraftID,
                        anchor: MapScreenPoint(x: anchor.x, y: anchor.y),
                        nameWidth: nameSize.width + 12,
                        nameHeight: nameSize.height + 6,
                        statusWidth: max(statusSize.width, statusReserve) + 10,
                        statusHeight: statusSize.height + 5
                    )
                }
                labelLayouts = Dictionary(uniqueKeysWithValues: OperationalAircraftDisplay.layoutLabels(
                    inputs,
                    viewportWidth: map.bounds.width,
                    viewportHeight: map.bounds.height
                ).map { ($0.id, $0) })
            }
            var renderedAircraftIDs = Set<String>()
            for (index, track) in tracks.enumerated() {
                let display = aircraftDisplay[track.aircraftID]
                    ?? AircraftMapDisplay(title: track.aircraftID, preference: PilotDisplayPreference(), showFullFlightTrack: false)
                let activeColor = UIColor(hex: display.preference.activeTrackColor) ?? .systemBlue
                let archiveColor = UIColor(hex: display.preference.archiveTrackColor) ?? .systemPink
                let iconColor: UIColor = {
                    if display.proximityTone == .active { return .systemRed }
                    if display.proximityTone == .caution { return .systemOrange }
                    guard let aglFeet = altitudeDisplay[track.aircraftID]?.aglFeet else { return display.unknown ? .gray : .white }
                    if aglFeet >= 200 { return UIColor(hex: "#D32F2F") ?? .systemRed }
                    if aglFeet >= 180 { return .systemOrange }
                    return display.unknown ? .gray : .white
                }()
                let renderedPoints = renderInputByAircraftID[track.aircraftID]?.points ?? []
                let coordinates = renderedPoints.map {
                    CLLocationCoordinate2D(latitude: $0.latitude, longitude: $0.longitude)
                }
                let previousTrackPoints = previous?.tracks.first(where: { $0.aircraftID == track.aircraftID })?.points
                let trackGrew = (previousTrackPoints?.count ?? 0) < renderedPoints.count
                // MKPolyline is immutable: replace one aircraft's line when its point count grows.
                // Do not tear down the whole aircraft layer on every RID tick (see mapOverlayRebuilds).
                let shouldRefreshTrackPolylines = shouldRebuildPolylines || trackGrew
                if shouldRefreshTrackPolylines {
                    if let oldFlight = aircraftFlightPolylinesByID.removeValue(forKey: track.aircraftID) {
                        map.removeOverlay(oldFlight)
                    }
                    if let oldActive = aircraftActivePolylinesByID.removeValue(forKey: track.aircraftID) {
                        map.removeOverlay(oldActive)
                    }
                    if display.showFullFlightTrack, coordinates.count > 1 {
                        let flightLine = StyledPolyline(
                            coordinates: coordinates,
                            count: coordinates.count,
                            color: archiveColor,
                            width: inset ? 1 : 2,
                            layer: .aircraft
                        )
                        aircraftFlightPolylinesByID[track.aircraftID] = flightLine
                        addAboveLabels(flightLine, on: map)
                    }
                    let cutoff = Date().addingTimeInterval(-30)
                    let firstRecentIndex = renderedPoints.firstIndex { $0.receivedAt >= cutoff }
                    let activeStartIndex = max((firstRecentIndex ?? max(renderedPoints.count - 1, 0)) - 1, 0)
                    let activeCoordinates = Array(coordinates.dropFirst(activeStartIndex))
                    if activeCoordinates.count > 1 {
                        let activeLine = StyledPolyline(
                            coordinates: activeCoordinates,
                            count: activeCoordinates.count,
                            color: activeColor,
                            width: inset ? 2 : 4,
                            layer: .aircraft
                        )
                        aircraftActivePolylinesByID[track.aircraftID] = activeLine
                        addAboveLabels(activeLine, on: map)
                    }
                }
                if !renderedPoints.isEmpty,
                   let aircraftCoordinate = renderCoordinates[track.aircraftID] {
                    let travelBearingDegrees = aircraftTravelBearingDegrees(points: renderedPoints)
                    if shouldRefreshTrackPolylines || shouldRebuildPolylines {
                        if let oldBearing = aircraftBearingPolylinesByID.removeValue(forKey: track.aircraftID) {
                            map.removeOverlay(oldBearing)
                        }
                        if display.preference.bearingEnabled,
                           let end = bearingEndpoint(on: map, from: aircraftCoordinate, headingDegrees: travelBearingDegrees) {
                            let bearingLine = StyledPolyline(
                                coordinates: [aircraftCoordinate, end],
                                count: 2,
                                color: UIColor(hex: display.preference.resolvedBearingColor) ?? activeColor,
                                width: inset ? 1 : 2,
                                layer: .aircraft
                            )
                            aircraftBearingPolylinesByID[track.aircraftID] = bearingLine
                            addAboveLabels(bearingLine, on: map)
                        }
                    }
                    let anchorPoint = map.convert(aircraftCoordinate, toPointTo: map)
                    let annotation = aircraftAnnotationsByRemoteID[track.aircraftID]
                        ?? AircraftAnnotation(remoteID: track.aircraftID)
                    let nextVisual = AircraftMapAnnotationVisualKey(
                        latitude: aircraftCoordinate.latitude,
                        longitude: aircraftCoordinate.longitude,
                        headingDegrees: travelBearingDegrees,
                        title: display.title,
                        statusText: statusLabels[track.aircraftID] ?? "",
                        focused: focusedAircraftID == track.aircraftID,
                        positionIconAlpha: positionIconAlphaByAircraftID[track.aircraftID] ?? 1,
                        inset: inset,
                        labelSide: index.isMultiple(of: 2) ? -1 : 1
                    )
                    let colorChanged = annotation.color != iconColor
                    let visuallyUnchanged = !colorChanged
                        && AircraftMapAnnotationDiff.isVisuallyUnchanged(
                            annotation.lastVisualKey,
                            nextVisual
                        )
                    let alreadyOnMap = aircraftAnnotationsByRemoteID[track.aircraftID] != nil
                    if alreadyOnMap && visuallyUnchanged {
                        // Keep label placement current after a pan without touching the MapKit coordinate.
                        annotation.cameraFov = cameraFovByAircraftID[track.aircraftID]
                        annotation.labelLayout = labelLayouts[track.aircraftID]
                        annotation.anchorScreen = MapScreenPoint(x: anchorPoint.x, y: anchorPoint.y)
                    } else {
                        annotation.update(
                            coordinate: aircraftCoordinate,
                            title: display.title,
                            heading: travelBearingDegrees,
                            cameraFov: cameraFovByAircraftID[track.aircraftID],
                            color: iconColor,
                            inset: inset,
                            labelSide: nextVisual.labelSide,
                            statusText: nextVisual.statusText,
                            labelLayout: labelLayouts[track.aircraftID],
                            anchorScreen: MapScreenPoint(x: anchorPoint.x, y: anchorPoint.y),
                            focused: nextVisual.focused,
                            positionIconAlpha: nextVisual.positionIconAlpha
                        )
                        annotation.lastVisualKey = nextVisual
                    }
                    if !alreadyOnMap {
                        aircraftAnnotationsByRemoteID[track.aircraftID] = annotation
                        pendingAnnotationAdds.append(annotation)
                    } else if !visuallyUnchanged,
                              let view = map.view(for: annotation) as? AircraftAnnotationView {
                        view.configure(annotation)
                    }
                    if let receivedAt = renderedPoints.last?.receivedAt,
                       positionTimingByAircraftID[track.aircraftID] != receivedAt {
                        positionTimingByAircraftID[track.aircraftID] = receivedAt
                        if !visuallyUnchanged,
                           LogThrottle.shouldLog(key: "rid.annotation_update", intervalMs: 60_000) {
                            let receivedMs = Int64(receivedAt.timeIntervalSince1970 * 1_000)
                            AppleLog.debug(
                                "RIDTiming",
                                "stage=annotation_update aircraft=\(track.aircraftID) inset=\(inset) receivedMs=\(receivedMs) receiveToAnnotationMs=\(Int(Date().timeIntervalSince(receivedAt) * 1_000))"
                            )
                        }
                    }
                    renderedAircraftIDs.insert(track.aircraftID)
                }
            }
            if !pendingAnnotationAdds.isEmpty {
                map.addAnnotations(pendingAnnotationAdds)
            }
            let retiredAircraftIDs = Set(aircraftAnnotationsByRemoteID.keys)
                .subtracting(renderedAircraftIDs)
            var pendingAnnotationRemoves: [AircraftAnnotation] = []
            for remoteID in retiredAircraftIDs {
                positionTimingByAircraftID.removeValue(forKey: remoteID)
                guard let annotation = aircraftAnnotationsByRemoteID.removeValue(forKey: remoteID) else {
                    continue
                }
                pendingAnnotationRemoves.append(annotation)
            }
            if !pendingAnnotationRemoves.isEmpty {
                map.removeAnnotations(pendingAnnotationRemoves)
            }
            ClueTerrainDiagnostics.noteMainWork(
                "map.annot",
                durationMs: (ProcessInfo.processInfo.systemUptime - annotationApplyStarted) * 1_000
            )
            }

            // Follow centering is independent of annotation Equatable so resume-epoch /
            // adjusted clears still recentre the full-screen map.
            let followCoordinate: CLLocationCoordinate2D? = focusedAircraftID.flatMap { focusID in
                guard let latest = renderInputByAircraftID[focusID]?.points.last else { return nil }
                return CLLocationCoordinate2D(latitude: latest.latitude, longitude: latest.longitude)
            }
            centerFollowedAircraftIfNeeded(
                on: map,
                inset: inset,
                focusedAircraftID: focusedAircraftID,
                followFocusedDrone: followFocusedDrone,
                operatorAdjusted: operatorAdjustedViewportSnapshot,
                coordinate: followCoordinate,
                followResumeEpoch: followResumeEpoch
            )

            updateCameraFov(
                on: map,
                cameraFovByAircraftID: cameraFovByAircraftID
            )

            if staticChanged {
            for artifact in artifacts.points {
                map.addAnnotation(ArtifactAnnotation(
                    coordinate: artifact.coordinate.clCoordinate,
                    title: artifact.title,
                    description: artifact.description,
                    symbol: artifact.symbol,
                    color: UIColor(hex: artifact.colorHex) ?? ArtifactAnnotation.defaultColor(for: artifact.symbol),
                    colorHex: artifact.colorHex
                ))
            }
            for artifact in artifacts.lines {
                let coordinates = artifact.coordinates.map(\.clCoordinate)
                addAboveLabels(
                    StyledPolyline(
                        coordinates: coordinates,
                        count: coordinates.count,
                        color: UIColor(hex: artifact.colorHex) ?? .systemOrange,
                        width: artifact.width,
                        artifactTitle: artifact.title,
                        artifactDescription: artifact.description
                    ),
                    on: map
                )
            }
            for artifact in artifacts.polygons {
                let coordinates = artifact.coordinates.map(\.clCoordinate)
                addAboveLabels(
                    StyledPolygon(
                        coordinates: coordinates,
                        count: coordinates.count,
                        stroke: UIColor(hex: artifact.strokeHex) ?? .systemOrange,
                        fill: UIColor(hex: artifact.fillHex) ?? .systemOrange.withAlphaComponent(0.2),
                        width: artifact.width,
                        artifactTitle: artifact.title,
                        artifactDescription: artifact.description
                    ),
                    on: map
                )
            }
            for record in airspaceState.records {
                addFacilityMapRecord(record, to: map)
            }
            if notamState.enabled, notamState.visible {
                for notice in notamState.notices {
                    addNotam(notice, to: map)
                }
            }
            if landRestrictionState.enabled, landRestrictionState.visible {
                for area in landRestrictionState.areas {
                    addLandRestriction(area, to: map)
                }
            }
            if !staleStaticOverlays.isEmpty {
                map.removeOverlays(staleStaticOverlays)
                staleStaticOverlays = []
            }
            }
            syncClueAnnotations(on: map, clues: clues)
        }

        private func syncClueAnnotations(on map: MKMapView, clues: [OperationalClueRecord]) {
            var seen = Set<UUID>()
            for clue in clues {
                seen.insert(clue.id)
                let next = ClueAnnotation(clue: clue)
                if let existing = clueAnnotationsByID[clue.id] {
                    let moved = abs(existing.coordinate.latitude - next.coordinate.latitude) > 1e-7
                        || abs(existing.coordinate.longitude - next.coordinate.longitude) > 1e-7
                    if moved || existing.published != next.published || existing.title != next.title {
                        map.removeAnnotation(existing)
                        clueAnnotationsByID[clue.id] = next
                        map.addAnnotation(next)
                    }
                } else {
                    clueAnnotationsByID[clue.id] = next
                    map.addAnnotation(next)
                }
            }
            for (id, annotation) in clueAnnotationsByID where !seen.contains(id) {
                map.removeAnnotation(annotation)
                clueAnnotationsByID[id] = nil
            }
        }

        private func updateCameraFov(
            on map: MKMapView,
            cameraFovByAircraftID: [String: CameraFovBoundaryBearings]
        ) {
            for annotation in map.annotations.compactMap({ $0 as? AircraftAnnotation }) {
                let next = cameraFovByAircraftID[annotation.remoteID]
                guard annotation.cameraFov != next else { continue }
                annotation.cameraFov = next
                (map.view(for: annotation) as? AircraftAnnotationView)?
                    .updateCameraFov(next)
            }
        }

        private func addFacilityMapRecord(_ record: OperationalFacilityMapRecord, to map: MKMapView) {
            let stroke: UIColor = record.ceilingFeet == 0 ? .systemRed : .systemOrange
            let fill = stroke.withAlphaComponent(record.ceilingFeet == 0 ? 0.22 : 0.12)
            for ring in record.rings {
                let coordinates = ring.map {
                    CLLocationCoordinate2D(latitude: $0.latitude, longitude: $0.longitude)
                }
                guard coordinates.count >= 3 else { continue }
                addAboveLabels(
                    StyledPolygon(
                        coordinates: coordinates,
                        count: coordinates.count,
                        stroke: stroke,
                        fill: fill,
                        width: record.ceilingFeet == 0 ? 4 : 2
                    ),
                    on: map
                )
            }
        }

        private func addNotam(_ notice: OperationalNotam, to map: MKMapView) {
            let style: (UIColor, UIColor) = switch notice.severity {
            case .danger: (.systemRed, UIColor.systemRed.withAlphaComponent(0.2))
            case .caution: (.systemOrange, UIColor.systemOrange.withAlphaComponent(0.2))
            case .normal: (.systemGreen, UIColor.systemGreen.withAlphaComponent(0.2))
            case .neutral: (.systemGray, UIColor.systemGray.withAlphaComponent(0.15))
            }
            func add(_ geometry: OperationalNotamGeometry) {
                switch geometry {
                case let .point(coordinate):
                    map.addAnnotation(NotamAnnotation(notice: notice, coordinate: coordinate.clCoordinate))
                case let .line(values):
                    let coordinates = values.map(\.clCoordinate)
                    if coordinates.count >= 2 {
                        addAboveLabels(StyledPolyline(coordinates: coordinates, count: coordinates.count, color: style.0, width: 5, artifactTitle: notice.title, artifactDescription: notice.details, notice: notice), on: map)
                    }
                case let .polygon(rings):
                    guard let outer = rings.first else { return }
                    let coordinates = outer.map(\.clCoordinate)
                    if coordinates.count >= 3 {
                        addAboveLabels(StyledPolygon(coordinates: coordinates, count: coordinates.count, stroke: style.0, fill: style.1, width: 4, artifactTitle: notice.title, artifactDescription: notice.details, notice: notice), on: map)
                    }
                case let .collection(values): values.forEach(add)
                }
            }
            notice.geometries.forEach(add)
        }

        private func addLandRestriction(_ area: OperationalLandArea, to map: MKMapView) {
            let stroke: UIColor = switch area.agency {
            case .nationalParkService: .systemBrown
            case .fishAndWildlifeService: .systemPurple
            case .forestService: .systemGreen
            case .coloradoParksAndWildlife: .systemTeal
            }
            let fill = stroke.withAlphaComponent(area.containsOperator ? 0.22 : 0.12)
            for polygon in area.polygons {
                guard let outer = polygon.first else { continue }
                let coordinates = outer.map(\.clCoordinate)
                guard coordinates.count >= 3 else { continue }
                addAboveLabels(
                    StyledPolygon(
                        coordinates: coordinates,
                        count: coordinates.count,
                        stroke: stroke,
                        fill: fill,
                        width: area.containsOperator ? 4 : 2
                    ),
                    on: map
                )
            }
        }

        private func bearingEndpoint(
            on map: MKMapView,
            from coordinate: CLLocationCoordinate2D,
            headingDegrees: Double?
        ) -> CLLocationCoordinate2D? {
            let start = map.convert(coordinate, toPointTo: map)
            guard let end = OperationalMapGeometry.bearingLineToViewportEdge(
                start: MapScreenPoint(x: start.x, y: start.y),
                headingDegrees: headingDegrees,
                viewportWidth: map.bounds.width,
                viewportHeight: map.bounds.height
            ) else { return nil }
            let coordinate = map.convert(CGPoint(x: end.x, y: end.y), toCoordinateFrom: map)
            guard CLLocationCoordinate2DIsValid(coordinate) else { return nil }
            return coordinate
        }

        func reportAttributionViewport(_ map: MKMapView) {
            guard map.bounds.width > 0, map.visibleMapRect.width > 0 else { return }
            let region = map.region
            let span = region.span.longitudeDelta
            func wrapped(_ longitude: Double) -> Double {
                let value = (longitude + 180).truncatingRemainder(dividingBy: 360)
                return (value < 0 ? value + 360 : value) - 180
            }
            let next = EsriImageryViewport(
                south: max(-90, region.center.latitude - region.span.latitudeDelta / 2),
                west: span >= 360 ? -180 : wrapped(region.center.longitude - span / 2),
                north: min(90, region.center.latitude + region.span.latitudeDelta / 2),
                east: span >= 360 ? 180 : wrapped(region.center.longitude + span / 2),
                zoom: max(0, min(23, log2(MKMapSize.world.width / map.visibleMapRect.width * Double(map.bounds.width) / 256)))
            )
            guard next != lastAttributionViewport else { return }
            lastAttributionViewport = next
            onAttributionViewportChanged(next)
        }

        func mapView(_ mapView: MKMapView, regionDidChangeAnimated animated: Bool) {
            reportAttributionViewport(mapView)
            footprintView.refreshForMapMovement()
            guard !updating, !isProgrammaticViewportChange else { return }
            persistViewport(from: mapView)
            regionChangeWasUserGesture = false
        }

        func mapViewDidChangeVisibleRegion(_ mapView: MKMapView) {
            reportAttributionViewport(mapView)
            (mapView.subviews.first { $0 is UnitMapScaleView } as? UnitMapScaleView)?.refresh(on: mapView)
            footprintView.refreshForMapMovement()
            guard !updating, !isProgrammaticViewportChange, hasActiveViewportGesture(in: mapView) else { return }
            if !currentInset {
                releaseFocusedAircraftForOperatorGesture()
                operatorAdjustedViewport = true
            }
            regionChangeWasUserGesture = true
            persistViewport(from: mapView)
        }

        func centerFollowedAircraftIfNeeded(
            on map: MKMapView,
            inset: Bool,
            focusedAircraftID: String?,
            followFocusedDrone: Bool,
            operatorAdjusted: Bool,
            coordinate: CLLocationCoordinate2D?,
            followResumeEpoch: Int
        ) {
            guard OperationalMapFocusPolicy.shouldFollow(
                inset: inset,
                enabled: followFocusedDrone,
                operatorAdjustedViewport: operatorAdjusted
            ),
            let focusedAircraftID,
            let coordinate,
            CLLocationCoordinate2DIsValid(coordinate)
            else {
                lastCenteredFocusedAircraftID = nil
                return
            }
            let force = followResumeEpoch != appliedFollowResumeEpoch
            let now = ProcessInfo.processInfo.systemUptime
            let movedEnough: Bool = {
                guard let previous = lastFollowCenterCoordinate else { return true }
                let from = CLLocation(latitude: previous.latitude, longitude: previous.longitude)
                let to = CLLocation(latitude: coordinate.latitude, longitude: coordinate.longitude)
                return from.distance(from: to) >= Self.followCenterMinMoveMeters
            }()
            let intervalElapsed = now - lastFollowCenterAt >= Self.followCenterMinInterval
            guard force || (intervalElapsed && movedEnough) else { return }
            if !hasActiveViewportGesture(in: map) {
                if inset {
                    beginProgrammaticViewportChange()
                    map.setCenter(coordinate, animated: false)
                    endProgrammaticViewportChange()
                } else {
                    setCenterAndPersist(coordinate, on: map)
                }
            }
            if force || lastCenteredFocusedAircraftID != focusedAircraftID {
                AppleLog.info("MapFocus", "Centered focused aircraft=\(focusedAircraftID) inset=\(inset)")
                lastCenteredFocusedAircraftID = focusedAircraftID
            }
            appliedFollowResumeEpoch = followResumeEpoch
            lastFollowCenterAt = now
            lastFollowCenterCoordinate = coordinate
        }

        func setCenterAndPersist(_ coordinate: CLLocationCoordinate2D, on map: MKMapView) {
            guard CLLocationCoordinate2DIsValid(coordinate) else { return }
            // Preserve outer `updating` — clearing it mid-overlay update lets MapKit
            // region callbacks mis-detect programmatic follow centers as operator pans.
            beginProgrammaticViewportChange()
            let wasUpdating = updating
            updating = true
            map.setCenter(coordinate, animated: false)
            updating = wasUpdating
            endProgrammaticViewportChange()
            guard !currentInset, restoredViewportBounds, map.bounds.width >= 32, map.bounds.height >= 32 else { return }
            // Update memory only. Writing the SwiftUI viewport Binding every RID tick
            // re-enters updateUIView and can hitch the main thread.
            viewportMemory.region.center = coordinate
            viewportMemory.visibleMapRect = validVisibleMapRect(from: map)
            viewportMemory.hasOperationalViewport = true
        }

        func zoomToNotam(_ request: AppleNotamMapFocusRequest, on map: MKMapView) {
            guard lastNotamZoomRequestID != request.id else { return }
            lastNotamZoomRequestID = request.id
            let previousArtifactRequestID = lastArtifactZoomRequestID
            defer { lastArtifactZoomRequestID = previousArtifactRequestID }
            zoomToArtifact(ArtifactZoomRequest(
                title: request.title,
                coordinates: request.coordinates.map { MapCoordinate(latitude: $0.latitude, longitude: $0.longitude) }
            ), on: map)
        }

        func zoomToArtifact(_ request: ArtifactZoomRequest, on map: MKMapView) {
            guard lastArtifactZoomRequestID != request.id else { return }
            let coordinates = request.coordinates.map(\.clCoordinate).filter(CLLocationCoordinate2DIsValid)
            guard let first = coordinates.first else { return }
            lastArtifactZoomRequestID = request.id
            beginProgrammaticViewportChange()
            updating = true
            if coordinates.count == 1 {
                map.setRegion(
                    MKCoordinateRegion(
                        center: first,
                        span: MKCoordinateSpan(latitudeDelta: 0.01, longitudeDelta: 0.01)
                    ),
                    animated: true
                )
            } else {
                let points = coordinates.map(MKMapPoint.init)
                var rect = points.dropFirst().reduce(
                    MKMapRect(origin: points[0], size: MKMapSize(width: 0, height: 0))
                ) { partial, point in
                    partial.union(MKMapRect(origin: point, size: MKMapSize(width: 0, height: 0)))
                }
                let minimumSpan = 1_000.0
                if rect.width < minimumSpan {
                    rect = rect.insetBy(dx: -(minimumSpan - rect.width) / 2, dy: 0)
                }
                if rect.height < minimumSpan {
                    rect = rect.insetBy(dx: 0, dy: -(minimumSpan - rect.height) / 2)
                }
                map.setVisibleMapRect(
                    rect,
                    edgePadding: UIEdgeInsets(top: 48, left: 48, bottom: 48, right: 48),
                    animated: true
                )
            }
            updating = false
            endProgrammaticViewportChange()
            guard !currentInset, restoredViewportBounds else { return }
            viewport = map.region
            viewportMemory.region = map.region
            viewportMemory.visibleMapRect = validVisibleMapRect(from: map)
            viewportMemory.hasOperationalViewport = true
            if request.title == "Mapped surface high point", let coordinate=coordinates.first {
                let annotation=MKPointAnnotation()
                annotation.title=request.title
                annotation.coordinate=coordinate
                map.addAnnotation(annotation)
            }
            AppleLog.info("MapViewport", "Zoomed to assignment '\(request.title)' points=\(coordinates.count)")
        }

        func persistViewport(from map: MKMapView) {
            guard !currentInset, restoredViewportBounds,
                  map.bounds.width >= 32,
                  map.bounds.height >= 32
            else { return }
            let region = map.region
            guard CLLocationCoordinate2DIsValid(region.center),
                  region.span.latitudeDelta.isFinite,
                  region.span.longitudeDelta.isFinite,
                  region.span.latitudeDelta > 0,
                  region.span.longitudeDelta > 0
            else { return }
            viewport = region
            viewportMemory.region = region
            viewportMemory.visibleMapRect = validVisibleMapRect(from: map)
        }

        func captureViewportForTransition(from map: MKMapView) {
            guard OperationalMapFocusPolicy.shouldCaptureViewport(inset: currentInset, restored: restoredViewportBounds, width: map.bounds.width, height: map.bounds.height)
            else { return }
            let region = map.region
            guard CLLocationCoordinate2DIsValid(region.center),
                  region.span.latitudeDelta.isFinite,
                  region.span.longitudeDelta.isFinite,
                  region.span.latitudeDelta > 0,
                  region.span.longitudeDelta > 0
            else { return }
            viewportMemory.region = region
            viewportMemory.visibleMapRect = validVisibleMapRect(from: map)
            if operatorAdjustedViewport {
                viewportMemory.hasOperationalViewport = true
            }
        }

        func restoreViewportBoundsIfNeeded(on map: MKMapView) {
            guard !restoredViewportBounds,
                  map.bounds.width >= 32,
                  map.bounds.height >= 32
            else { return }
            guard let rect = pendingVisibleMapRect,
                  rect.width.isFinite,
                  rect.height.isFinite,
                  rect.width > 0,
                  rect.height > 0
            else {
                restoredViewportBounds = true
                persistViewport(from: map)
                return
            }
            restoredViewportBounds = true
            beginProgrammaticViewportChange()
            updating = true
            map.setVisibleMapRect(rect, animated: false)
            updating = false
            endProgrammaticViewportChange()
            persistViewport(from: map)
        }

        private func validVisibleMapRect(from map: MKMapView) -> MKMapRect? {
            let rect = map.visibleMapRect
            guard rect.width.isFinite,
                  rect.height.isFinite,
                  rect.width > 0,
                  rect.height > 0
            else { return nil }
            return rect
        }

        func mapView(_ mapView: MKMapView, regionWillChangeAnimated animated: Bool) {
            if isProgrammaticViewportChange {
                regionChangeWasUserGesture = false
                return
            }
            let userGesture = hasActiveViewportGesture(in: mapView)
            regionChangeWasUserGesture = userGesture
            guard userGesture, !currentInset else { return }
            if !operatorAdjustedViewport {
                AppleLog.info("MapFocus", "Operator pan or zoom suspends automatic follow")
            }
            releaseFocusedAircraftForOperatorGesture()
            operatorAdjustedViewport = true
            viewportMemory.hasOperationalViewport = true
        }

        private func releaseFocusedAircraftForOperatorGesture() {
            guard OperationalMapFocusPolicy.shouldReleaseFocus(
                hasFocusedAircraft: currentFocusedAircraftID != nil,
                isOperatorGesture: true
            ) else { return }
            currentFocusedAircraftID = nil
            onOperatorViewportGesture()
        }

        private func hasActiveViewportGesture(in view: UIView) -> Bool {
            if view.gestureRecognizers?.contains(where: { gesture in
                switch gesture {
                case is UIPanGestureRecognizer, is UIPinchGestureRecognizer:
                    return gesture.state == .began || gesture.state == .changed
                case let tap as UITapGestureRecognizer:
                    return tap.numberOfTapsRequired >= 2 && gesture.state == .ended
                default:
                    return false
                }
            }) == true {
                return true
            }
            return view.subviews.contains(where: hasActiveViewportGesture)
        }

        func mapView(_ mapView: MKMapView, rendererFor overlay: MKOverlay) -> MKOverlayRenderer {
            if let tiles = overlay as? MKTileOverlay { return MKTileOverlayRenderer(tileOverlay: tiles) }
            if let bearing = btrxMap.renderer(for: overlay) { return bearing }
            if overlay is MapCoverageOverlay { return coverageAttachment.makeRenderer() }
            if let circle = overlay as? MKCircle, circle === operatorCircle {
                let renderer = MKCircleRenderer(circle: circle)
                renderer.strokeColor = .systemBlue
                renderer.fillColor = UIColor.systemBlue.withAlphaComponent(0.07)
                renderer.lineWidth = currentInset ? 1 : 2
                return renderer
            }
            if let line = overlay as? StyledPolyline {
                let renderer = MKPolylineRenderer(polyline: line)
                renderer.strokeColor = line.color
                renderer.lineWidth = line.width
                return renderer
            }
            if let polygon = overlay as? StyledPolygon {
                let renderer = MKPolygonRenderer(polygon: polygon)
                renderer.strokeColor = polygon.stroke
                renderer.fillColor = polygon.fill
                renderer.lineWidth = polygon.width
                return renderer
            }
            return MKOverlayRenderer(overlay: overlay)
        }

        func mapView(_ mapView: MKMapView, viewFor annotation: MKAnnotation) -> MKAnnotationView? {
            if annotation is MKUserLocation { return nil }
            if let operatorDevice = annotation as? OperatorDeviceAnnotation {
                let identifier = "operator-device"
                let view = (mapView.dequeueReusableAnnotationView(withIdentifier: identifier) as? MKMarkerAnnotationView)
                    ?? MKMarkerAnnotationView(annotation: operatorDevice, reuseIdentifier: identifier)
                view.annotation = operatorDevice
                view.markerTintColor = .systemBlue
                view.glyphTintColor = .white
                view.glyphImage = UIImage(systemName: "antenna.radiowaves.left.and.right")
                view.canShowCallout = true
                // Match Android: keep the tablet marker icon-only until the
                // operator selects it, then reveal the device name in the
                // standard MapKit callout.
                view.titleVisibility = .hidden
                view.subtitleVisibility = .hidden
                view.displayPriority = .required
                view.accessibilityLabel = operatorDevice.title
                configureOperatorCallout(view, annotation: operatorDevice)
                return view
            }
            if let aircraft = annotation as? AircraftAnnotation {
                let identifier = "aircraft"
                let view = (mapView.dequeueReusableAnnotationView(withIdentifier: identifier) as? AircraftAnnotationView)
                    ?? AircraftAnnotationView(annotation: aircraft, reuseIdentifier: identifier)
                view.configure(aircraft)
                view.displayPriority = .required
                view.zPriority = .max
                view.selectedZPriority = .max
                return view
            }
            if let clue = annotation as? ClueAnnotation {
                let identifier = "local-clue"
                let view = (mapView.dequeueReusableAnnotationView(withIdentifier: identifier) as? MKMarkerAnnotationView)
                    ?? MKMarkerAnnotationView(annotation: clue, reuseIdentifier: identifier)
                view.annotation = clue
                view.markerTintColor = clue.published ? UIColor.systemGreen : UIColor.systemPink
                view.glyphImage = UIImage(systemName: "camera.fill")
                view.canShowCallout = true
                return view
            }
            if let notam = annotation as? NotamAnnotation {
                let identifier = "notam"
                let view = (mapView.dequeueReusableAnnotationView(withIdentifier: identifier) as? MKMarkerAnnotationView)
                    ?? MKMarkerAnnotationView(annotation: notam, reuseIdentifier: identifier)
                view.annotation = notam
                view.markerTintColor = notam.color
                view.glyphImage = UIImage(systemName: "exclamationmark.triangle.fill")
                view.canShowCallout = true
                return view
            }
            guard let artifact = annotation as? ArtifactAnnotation else { return nil }
            let identifier = "artifact"
            let view = (mapView.dequeueReusableAnnotationView(withIdentifier: identifier) as? ArtifactAnnotationView)
                ?? ArtifactAnnotationView(annotation: artifact, reuseIdentifier: identifier)
            view.configure(artifact)
            view.zPriority = .defaultUnselected
            view.selectedZPriority = .defaultUnselected
            return view
        }

        private func configureOperatorCallout(
            _ view: MKMarkerAnnotationView,
            annotation: OperatorDeviceAnnotation
        ) {
            let stack = UIStackView()
            stack.axis = .vertical
            stack.alignment = .leading
            stack.spacing = 2
            for line in annotation.statusLines {
                let label = UILabel()
                label.font = .preferredFont(forTextStyle: .footnote)
                label.textColor = .label
                label.numberOfLines = 0
                label.text = line
                stack.addArrangedSubview(label)
            }
            stack.widthAnchor.constraint(lessThanOrEqualToConstant: 320).isActive = true
            view.detailCalloutAccessoryView = stack
        }

        func mapView(_ mapView: MKMapView, didSelect view: MKAnnotationView) {
            if let clue = view.annotation as? ClueAnnotation {
                let tappedPoint = mapView.convert(clue.coordinate, toPointTo: mapView)
                let candidates = mapView.annotations
                    .compactMap { $0 as? ClueAnnotation }
                    .compactMap { candidate -> (clue: ClueAnnotation, distance: CGFloat)? in
                        let point = mapView.convert(candidate.coordinate, toPointTo: mapView)
                        let distance = hypot(point.x - tappedPoint.x, point.y - tappedPoint.y)
                        return distance <= 44 ? (candidate, distance) : nil
                    }
                    .sorted { lhs, rhs in
                        if lhs.distance != rhs.distance { return lhs.distance < rhs.distance }
                        return (lhs.clue.title ?? "").localizedCaseInsensitiveCompare(
                            rhs.clue.title ?? ""
                        ) == .orderedAscending
                    }
                    .map { $0.clue.clueID }
                mapView.deselectAnnotation(clue, animated: false)
                onSelectClue(candidates.isEmpty ? [clue.clueID] : candidates)
                return
            }
            if let notam = view.annotation as? NotamAnnotation {
                guard !currentInset else { return }
                mapView.deselectAnnotation(notam, animated: false)
                onSelectArtifact("NOTAM Detail", notam.details, notam.notice)
                return
            }
            if let artifact = view.annotation as? ArtifactAnnotation {
                guard !currentInset else { return }
                onSelectArtifact(artifact.title ?? "Map item", artifact.subtitle ?? nil, nil)
                return
            }
            guard let aircraft = view.annotation as? AircraftAnnotation else { return }
            // Keep subsequent taps available; focus is rendered from aircraft state.
            mapView.deselectAnnotation(aircraft, animated: false)
            onSelectAircraft(aircraft.remoteID)
        }

        func installArtifactTap(on map: MKMapView) {
            let tap = UITapGestureRecognizer(target: self, action: #selector(handleArtifactTap(_:)))
            tap.cancelsTouchesInView = false
            tap.delegate = self
            map.addGestureRecognizer(tap)
            btrxMap.annotationHit = { [weak self] location, map in self?.annotationHit(at: location, in: map) ?? false }
            btrxMap.installTap(on: map)
        }

        /// Drone, waypoint and clue markers win every tap.
        private func annotationHit(at location: CGPoint, in map: MKMapView) -> Bool {
            map.annotations.contains(where: { annotation in
                guard !(annotation is MKUserLocation),
                      let view = map.view(for: annotation),
                      !view.isHidden
                else { return false }
                if view is AircraftAnnotationView {
                    return view.point(inside: view.convert(location, from: map), with: nil)
                }
                return view.frame.insetBy(dx: -8, dy: -8).contains(location)
            })
        }

        @objc private func handleArtifactTap(_ gesture: UITapGestureRecognizer) {
            guard gesture.state == .ended,
                  !currentInset,
                  let map = gesture.view as? MKMapView
            else { return }
            // A tap that closes a BTRX popup opens nothing else (Ken, Nov 23).
            if btrxMap.popupOpen { return }
            let location = gesture.location(in: map)
            if annotationHit(at: location, in: map) {
                return
            }
            // BTRX shading wins over assignments, lines and areas (its own tap opens the panel
            // once a double tap is ruled out).
            if btrxMap.hasSources(at: location, in: map) {
                return
            }
            let mapPoint = MKMapPoint(map.convert(location, toCoordinateFrom: map))
            for overlay in map.overlays.reversed() {
                if let polygon = overlay as? StyledPolygon,
                   let title = polygon.artifactTitle,
                   let renderer = map.renderer(for: polygon) as? MKPolygonRenderer,
                   renderer.path?.contains(renderer.point(for: mapPoint)) == true {
                    onSelectArtifact(title, polygon.artifactDescription, polygon.notice)
                    return
                }
                if let line = overlay as? StyledPolyline,
                   let title = line.artifactTitle,
                   let renderer = map.renderer(for: line) as? MKPolylineRenderer,
                   let path = renderer.path {
                    let hitPath = path.copy(
                        strokingWithWidth: max(renderer.lineWidth, 22),
                        lineCap: .round,
                        lineJoin: .round,
                        miterLimit: 0
                    )
                    if hitPath.contains(renderer.point(for: mapPoint)) {
                        onSelectArtifact(title, line.artifactDescription, line.notice)
                        return
                    }
                }
            }
        }

        func gestureRecognizer(
            _ gestureRecognizer: UIGestureRecognizer,
            shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer
        ) -> Bool {
            true
        }
    }
}

private final class AircraftAnnotationView: MKAnnotationView {
    private let nameLabel = UILabel()
    private let statusLabel = UILabel()
    private let leaderLayer = CAShapeLayer()
    private let cameraFovHaloLayer = CAShapeLayer()
    private let cameraFovRayLayer = CAShapeLayer()

    override init(annotation: (any MKAnnotation)?, reuseIdentifier: String?) {
        super.init(annotation: annotation, reuseIdentifier: reuseIdentifier)
        // MapKit should position/cull the actual marker, not an oversized label canvas.
        frame = CGRect(x: 0, y: 0, width: 50, height: 50)
        clipsToBounds = false
        centerOffset = .zero
        canShowCallout = false
        cameraFovHaloLayer.strokeColor = UIColor.black.withAlphaComponent(0.7).cgColor
        cameraFovHaloLayer.fillColor = UIColor.clear.cgColor
        cameraFovHaloLayer.lineWidth = 3
        cameraFovHaloLayer.lineCap = .round
        layer.addSublayer(cameraFovHaloLayer)
        cameraFovRayLayer.strokeColor = UIColor(red: 0.50, green: 0.87, blue: 0.92, alpha: 1).cgColor
        cameraFovRayLayer.fillColor = UIColor.clear.cgColor
        cameraFovRayLayer.lineWidth = 1.25
        cameraFovRayLayer.lineCap = .round
        layer.addSublayer(cameraFovRayLayer)
        leaderLayer.strokeColor = UIColor.white.cgColor
        leaderLayer.lineWidth = 2
        leaderLayer.lineCap = .round
        leaderLayer.shadowColor = UIColor.black.cgColor
        leaderLayer.shadowOpacity = 0.8
        leaderLayer.shadowRadius = 1
        layer.addSublayer(leaderLayer)
        configureLabel(nameLabel, fontSize: 16, cornerRadius: 6)
        configureLabel(statusLabel, fontSize: 13, cornerRadius: 5)
        statusLabel.font = .monospacedDigitSystemFont(ofSize: 13, weight: .bold)
        addSubview(nameLabel)
        addSubview(statusLabel)
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    /// The visible name and telemetry labels in `view`'s coordinates (BTRX label obstacles).
    func labelRects(in view: UIView) -> [CGRect] {
        [nameLabel, statusLabel].filter { !$0.isHidden && !$0.frame.isEmpty }.map { convert($0.frame, to: view) }
    }

    private func configureLabel(_ label: UILabel, fontSize: CGFloat, cornerRadius: CGFloat) {
        label.font = .boldSystemFont(ofSize: fontSize)
        label.textAlignment = .center
        label.textColor = .white
        label.backgroundColor = UIColor.black.withAlphaComponent(0.58)
        label.layer.cornerRadius = cornerRadius
        label.clipsToBounds = true
    }

    func configure(_ aircraft: AircraftAnnotation) {
        annotation = aircraft
        let iconSize: CGFloat = aircraft.inset ? 34 : 50
        image = AircraftMarkerRenderer.image(
            size: iconSize,
            color: aircraft.color,
            headingDegrees: aircraft.heading,
            focused: aircraft.focused,
            positionIconAlpha: aircraft.positionIconAlpha
        )
        bounds = CGRect(x: 0, y: 0, width: iconSize, height: iconSize)
        configureCameraFov(aircraft.cameraFov, iconSize: iconSize)
        nameLabel.isHidden = aircraft.inset
        statusLabel.isHidden = aircraft.inset
        leaderLayer.isHidden = aircraft.inset
        nameLabel.text = aircraft.title
        let status = NSMutableAttributedString(
            string: aircraft.statusText, attributes: [.foregroundColor: UIColor.white]
        )
        if let range = OperationalAircraftDisplay.negativeAOLRange(in: aircraft.statusText) {
            status.addAttribute(.foregroundColor, value: UIColor.systemRed,
                                range: NSRange(range, in: aircraft.statusText))
        }
        for match in (try? NSRegularExpression(pattern: "\\bCAL\\b"))?.matches(in: aircraft.statusText, range: NSRange(aircraft.statusText.startIndex..., in: aircraft.statusText)) ?? [] {
            status.addAttribute(.foregroundColor, value: UIColor.systemOrange, range: match.range)
        }
        statusLabel.attributedText = status
        if let layout = aircraft.labelLayout {
            nameLabel.frame = localRect(layout.nameBounds, anchor: aircraft.anchorScreen)
            statusLabel.frame = localRect(layout.statusBounds, anchor: aircraft.anchorScreen)
        } else {
            let labelX = aircraft.labelSide < 0 ? bounds.midX - 125 : bounds.midX + 25
            nameLabel.frame = CGRect(x: labelX, y: bounds.midY + 28, width: 100, height: 25)
            statusLabel.frame = CGRect(x: labelX - 55, y: bounds.midY + 56, width: 210, height: 23)
        }
        let path = UIBezierPath()
        path.move(to: CGPoint(x: bounds.midX, y: bounds.midY))
        if let end = aircraft.labelLayout?.leaderEnd {
            path.addLine(to: CGPoint(
                x: bounds.midX + end.x - aircraft.anchorScreen.x,
                y: bounds.midY + end.y - aircraft.anchorScreen.y
            ))
            leaderLayer.isHidden = aircraft.inset
        } else {
            leaderLayer.isHidden = true
        }
        leaderLayer.path = path.cgPath
    }

    func updateCameraFov(_ cameraFov: CameraFovBoundaryBearings?) {
        configureCameraFov(cameraFov, iconSize: bounds.width)
    }

    private func configureCameraFov(
        _ cameraFov: CameraFovBoundaryBearings?,
        iconSize: CGFloat
    ) {
        guard let cameraFov else {
            cameraFovHaloLayer.path = nil
            cameraFovRayLayer.path = nil
            return
        }
        let scale = iconSize / 50
        let startRadius = 14 * scale
        let endRadius = startRadius + 36 * scale
        let center = CGPoint(x: bounds.midX, y: bounds.midY)
        let path = UIBezierPath()
        for bearing in [cameraFov.leftDegrees, cameraFov.rightDegrees] {
            let radians = CGFloat(bearing * .pi / 180)
            let direction = CGVector(dx: sin(radians), dy: -cos(radians))
            path.move(to: CGPoint(
                x: center.x + direction.dx * startRadius,
                y: center.y + direction.dy * startRadius
            ))
            path.addLine(to: CGPoint(
                x: center.x + direction.dx * endRadius,
                y: center.y + direction.dy * endRadius
            ))
        }
        cameraFovHaloLayer.path = path.cgPath
        cameraFovRayLayer.path = path.cgPath
    }

    private func localRect(_ rect: MapLabelRect, anchor: MapScreenPoint) -> CGRect {
        CGRect(
            x: bounds.midX + rect.left - anchor.x,
            y: bounds.midY + rect.top - anchor.y,
            width: rect.width,
            height: rect.height
        )
    }

    override func point(inside point: CGPoint, with event: UIEvent?) -> Bool {
        bounds.insetBy(dx: -10, dy: -10).contains(point)
            || (!nameLabel.isHidden && nameLabel.frame.contains(point))
            || (!statusLabel.isHidden && statusLabel.frame.contains(point))
    }
}

/// Renders the marker as one immutable bitmap, matching Android's osmdroid
/// marker strategy. This avoids transform/clipping artifacts when MapKit reuses
/// annotation views and leaves the symmetric drone icon useful even when no
/// confident course can be derived yet.
private enum AircraftMarkerRenderer {
    static func image(
        size: CGFloat,
        color: UIColor,
        headingDegrees: Double?,
        focused: Bool,
        positionIconAlpha: Double
    ) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.opaque = false
        let renderer = UIGraphicsImageRenderer(size: CGSize(width: size, height: size), format: format)
        return renderer.image { rendererContext in
            let context = rendererContext.cgContext
            let center = CGPoint(x: size / 2, y: size / 2)
            let scale = size / 50
            let circleRadius = 14 * scale

            if let headingDegrees, headingDegrees.isFinite {
                drawCoursePointer(
                    context: context,
                    center: center,
                    startRadius: circleRadius + 1 * scale,
                    tipRadius: 23 * scale,
                    headingDegrees: headingDegrees,
                    scale: scale
                )
            }

            context.setFillColor(color.withAlphaComponent(0.92).cgColor)
            context.setStrokeColor(UIColor.black.withAlphaComponent(0.65).cgColor)
            context.setLineWidth(1.5 * scale)
            if positionIconAlpha < 1 { context.setLineDash(phase: 0, lengths: [3 * scale, 2 * scale]) }
            context.addArc(center: center, radius: circleRadius, startAngle: 0, endAngle: 2 * .pi, clockwise: false)
            context.drawPath(using: .fillStroke)
            context.setLineDash(phase: 0, lengths: [])

            if focused {
                context.setStrokeColor(UIColor.systemYellow.cgColor)
                context.setLineWidth(3 * scale)
                context.addArc(
                    center: center,
                    radius: circleRadius + 1.5 * scale,
                    startAngle: 0,
                    endAngle: 2 * .pi,
                    clockwise: false
                )
                context.strokePath()
            }

            context.saveGState()
            context.setAlpha(CGFloat(positionIconAlpha))
            drawDrone(context: context, center: center, color: color, scale: scale)
            context.restoreGState()
        }
    }

    private static func drawCoursePointer(
        context: CGContext,
        center: CGPoint,
        startRadius: CGFloat,
        tipRadius: CGFloat,
        headingDegrees: Double,
        scale: CGFloat
    ) {
        let radians = CGFloat(headingDegrees * .pi / 180)
        let direction = CGVector(dx: sin(radians), dy: -cos(radians))
        let start = CGPoint(
            x: center.x + direction.dx * startRadius,
            y: center.y + direction.dy * startRadius
        )
        let tip = CGPoint(
            x: center.x + direction.dx * tipRadius,
            y: center.y + direction.dy * tipRadius
        )
        let perpendicular = CGVector(dx: -direction.dy, dy: direction.dx)
        let arrowLength = 4 * scale
        let arrowWidth = 3 * scale
        let left = CGPoint(
            x: tip.x - direction.dx * arrowLength + perpendicular.dx * arrowWidth,
            y: tip.y - direction.dy * arrowLength + perpendicular.dy * arrowWidth
        )
        let right = CGPoint(
            x: tip.x - direction.dx * arrowLength - perpendicular.dx * arrowWidth,
            y: tip.y - direction.dy * arrowLength - perpendicular.dy * arrowWidth
        )

        for (strokeColor, lineWidth) in [
            (UIColor.black.withAlphaComponent(0.7), 4 * scale),
            (UIColor(red: 1, green: 0.97, blue: 0.88, alpha: 1), 2 * scale)
        ] {
            context.setStrokeColor(strokeColor.cgColor)
            context.setLineWidth(lineWidth)
            context.setLineCap(.round)
            context.setLineJoin(.round)
            context.beginPath()
            context.move(to: start)
            context.addLine(to: tip)
            context.move(to: left)
            context.addLine(to: tip)
            context.addLine(to: right)
            context.strokePath()
        }
    }

    private static func drawDrone(
        context: CGContext,
        center: CGPoint,
        color: UIColor,
        scale: CGFloat
    ) {
        context.setStrokeColor(color.cgColor)
        context.setFillColor(color.cgColor)
        context.setLineWidth(2.2 * scale)
        context.setLineCap(.round)

        let arm = 7 * scale
        context.beginPath()
        context.move(to: CGPoint(x: center.x - arm, y: center.y - arm))
        context.addLine(to: CGPoint(x: center.x + arm, y: center.y + arm))
        context.move(to: CGPoint(x: center.x + arm, y: center.y - arm))
        context.addLine(to: CGPoint(x: center.x - arm, y: center.y + arm))
        context.strokePath()

        let rotorOffset = 8 * scale
        let rotorRadius = 2.8 * scale
        for xSign: CGFloat in [-1, 1] {
            for ySign: CGFloat in [-1, 1] {
                context.addArc(
                    center: CGPoint(
                        x: center.x + xSign * rotorOffset,
                        y: center.y + ySign * rotorOffset
                    ),
                    radius: rotorRadius,
                    startAngle: 0,
                    endAngle: 2 * .pi,
                    clockwise: false
                )
                context.strokePath()
            }
        }

        context.addArc(center: center, radius: 4 * scale, startAngle: 0, endAngle: 2 * .pi, clockwise: false)
        context.fillPath()
        context.setFillColor(UIColor.systemCyan.cgColor)
        context.addArc(center: center, radius: 1.3 * scale, startAngle: 0, endAngle: 2 * .pi, clockwise: false)
        context.fillPath()
    }
}

private final class CachedMapTileOverlay: MKTileOverlay {
    private static let displayMaximumZ = 22
    private let baseLayer: OperationalMapBaseLayer?
    private let contours: Bool
    private let cacheRoot: URL
    private let sourceMaximumZ: Int

    init(baseLayer: OperationalMapBaseLayer) {
        self.baseLayer = baseLayer
        contours = false
        sourceMaximumZ = baseLayer.sourceMaximumZoom
        cacheRoot = AppleMapCachePaths.root.appendingPathComponent(baseLayer.cacheKey, isDirectory: true)
        super.init(urlTemplate: nil)
        minimumZ = 0
        maximumZ = Self.displayMaximumZ
        tileSize = CGSize(width: 256, height: 256)
    }

    init(contours: Bool) {
        baseLayer = nil
        self.contours = contours
        sourceMaximumZ = Self.displayMaximumZ
        cacheRoot = AppleMapCachePaths.root.appendingPathComponent("usgsContours", isDirectory: true)
        super.init(urlTemplate: nil)
        minimumZ = 0
        maximumZ = Self.displayMaximumZ
        tileSize = CGSize(width: 256, height: 256)
    }

    override func url(forTilePath path: MKTileOverlayPath) -> URL {
        if let baseLayer, let url = baseLayer.tileURL(zoom: path.z, x: path.x, y: path.y) { return url }
        return AppleMapTileRequest.contourURL(zoom: path.z, x: path.x, y: path.y)
    }

    override func loadTile(at path: MKTileOverlayPath, result: @escaping (Data?, Error?) -> Void) {
        let completion = TileResultTransfer(result: result)
        let ext = contours ? "png" : (baseLayer?.fileExtension ?? "tile")
        let requestedDestination = cacheDestination(for: path, fileExtension: ext)
        let overzoom = contours ? nil : OperationalOverzoomTile.resolve(
            requestedZoom: path.z,
            requestedX: path.x,
            requestedY: path.y,
            sourceMaximumZoom: sourceMaximumZ
        )
        let sourcePath = overzoom.map {
            MKTileOverlayPath(
                x: $0.sourceX,
                y: $0.sourceY,
                z: $0.sourceZoom,
                contentScaleFactor: path.contentScaleFactor
            )
        } ?? path
        let sourceDestination = cacheDestination(for: sourcePath, fileExtension: ext)
        let requestURL = url(forTilePath: sourcePath)
        var request = URLRequest(url: requestURL)
        request.setValue("RID2Caltopo/Apple (contact: kjt@uas4sar.com)", forHTTPHeaderField: "User-Agent")
        let transfer = TileLoadTransfer(
            request: request,
            sourceDestination: sourceDestination,
            requestedDestination: requestedDestination,
            overzoom: overzoom,
            fileExtension: ext,
            blockedHashes: AppleBadTilePolicy.hashes(),
            completion: completion
        )
        Self.downloadAndComplete(transfer)
    }

    private nonisolated static func downloadAndComplete(_ transfer: TileLoadTransfer) {
        Task.detached(priority: .userInitiated) {
            AppleMapCachePaths.prepare()
            if let data = Self.usableCachedTile(at: transfer.requestedDestination) {
                transfer.completion.result(data, nil); return
            }
            if let sourceData = Self.usableCachedTile(at: transfer.sourceDestination) {
                guard let output = Self.displayTileData(sourceData: sourceData, overzoom: transfer.overzoom, fileExtension: transfer.fileExtension) else {
                    transfer.completion.result(nil, CocoaError(.fileReadCorruptFile)); return
                }
                if transfer.requestedDestination != transfer.sourceDestination { Self.cache(output, at: transfer.requestedDestination) }
                transfer.completion.result(output, nil); return
            }

            do {
                let downloaded = try await AppleMapTileDownloadCoordinator.shared.download(
                    request: transfer.request,
                    destination: transfer.sourceDestination,
                    blockedHashes: transfer.blockedHashes
                )
                AppleMapOfflineManager.noteTileCached(bytes: Int(downloaded.bytesAdded))
                guard let output = Self.displayTileData(
                    sourceData: downloaded.data,
                    overzoom: transfer.overzoom,
                    fileExtension: transfer.fileExtension
                ) else {
                    transfer.completion.result(nil, CocoaError(.fileReadCorruptFile))
                    return
                }
                if transfer.requestedDestination != transfer.sourceDestination {
                    Self.cache(output, at: transfer.requestedDestination)
                }
                transfer.completion.result(output, nil)
            } catch {
                transfer.completion.result(nil, error)
            }
        }
    }

    private func cacheDestination(for path: MKTileOverlayPath, fileExtension: String) -> URL {
        cacheRoot
            .appendingPathComponent(String(path.z), isDirectory: true)
            .appendingPathComponent(String(path.x), isDirectory: true)
            .appendingPathComponent("\(path.y).\(fileExtension)")
    }

    private nonisolated static func usableCachedTile(at destination: URL) -> Data? {
        AppleMapCacheAccess.synchronized {
            // The byte cache does not retain HTTP cache headers. Apply OSM's
            // supported fallback of at least seven days, including old settings.
            let maximumAgeDays = OperationalMapTilePolicy.cacheAgeDays(
                UserDefaults.standard.object(forKey: "map.maximumTileAgeDays") as? Int ?? 365
            )
            let cutoff = Date().addingTimeInterval(-Double(maximumAgeDays) * 86_400)
            let modified = try? destination.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
            if OperationalCacheFreshness.isFresh(modifiedAt: modified, cutoff: cutoff),
               let data = try? Data(contentsOf: destination),
               AppleMapOfflineManager.dataIsUsableTile(data),
               !AppleBadTilePolicy.isBlocked(data) {
                return data
            }
            if FileManager.default.fileExists(atPath: destination.path) {
                if UserDefaults.standard.object(forKey: "map.autoRemoveBadTiles") as? Bool ?? true {
                    try? FileManager.default.removeItem(at: destination)
                }
            }
            return nil
        }
    }

    private static func displayTileData(
        sourceData: Data,
        overzoom: OperationalOverzoomTile?,
        fileExtension: String
    ) -> Data? {
        guard let overzoom else { return sourceData }
        guard let sourceImage = UIImage(data: sourceData) else { return nil }
        let scale = CGFloat(1 << overzoom.zoomDelta)
        let sourceSize = sourceImage.size
        let cropWidth = sourceSize.width / scale
        let cropHeight = sourceSize.height / scale
        let cropOrigin = CGPoint(
            x: CGFloat(overzoom.childX) * cropWidth,
            y: CGFloat(overzoom.childY) * cropHeight
        )
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = fileExtension == "jpg"
        let renderer = UIGraphicsImageRenderer(
            size: CGSize(width: 256, height: 256),
            format: format
        )
        let tile = renderer.image { _ in
            sourceImage.draw(in: CGRect(
                x: -cropOrigin.x * scale,
                y: -cropOrigin.y * scale,
                width: sourceSize.width * scale,
                height: sourceSize.height * scale
            ))
        }
        return fileExtension == "jpg"
            ? tile.jpegData(compressionQuality: 0.9)
            : tile.pngData()
    }

    private func cache(_ data: Data, at destination: URL) {
        Self.cache(data, at: destination)
    }

    private static func cache(_ data: Data, at destination: URL) {
        do {
            let bytesAdded = try AppleMapCacheAccess.write(data, to: destination)
            AppleMapOfflineManager.noteTileCached(bytes: Int(bytesAdded))
        } catch {
            AppleLog.warning("MapTiles", "Tile cache write failed: \(error.localizedDescription)")
        }
    }

}

private struct TileResultTransfer: @unchecked Sendable {
    let result: (Data?, Error?) -> Void
}

private struct TileLoadTransfer: @unchecked Sendable {
    let request: URLRequest
    let sourceDestination: URL
    let requestedDestination: URL
    let overzoom: OperationalOverzoomTile?
    let fileExtension: String
    let blockedHashes: Set<String>
    let completion: TileResultTransfer
}

private enum OperationalMapRenderLayer {
    case staticMap
    case aircraft
    case operatorDevice
}

private protocol MapLayerAnnotation: AnyObject {
    var mapLayer: OperationalMapRenderLayer { get }
}

private final class StyledPolyline: MKPolyline {
    var color: UIColor = .systemBlue
    var width: CGFloat = 3
    var layer: OperationalMapRenderLayer = .staticMap
    var artifactTitle: String?
    var artifactDescription: String?
    var notice: OperationalNotam?

    convenience init(
        coordinates: [CLLocationCoordinate2D],
        count: Int,
        color: UIColor,
        width: Double,
        artifactTitle: String? = nil,
        artifactDescription: String? = nil,
        notice: OperationalNotam? = nil,
        layer: OperationalMapRenderLayer = .staticMap
    ) {
        self.init(coordinates: coordinates, count: count)
        self.color = color
        self.width = width
        self.artifactTitle = artifactTitle
        self.artifactDescription = artifactDescription
        self.notice = notice
        self.layer = layer
    }
}

private final class StyledPolygon: MKPolygon {
    var stroke: UIColor = .systemOrange
    var fill: UIColor = .systemOrange.withAlphaComponent(0.2)
    var width: CGFloat = 3
    var layer: OperationalMapRenderLayer = .staticMap
    var artifactTitle: String?
    var artifactDescription: String?
    var notice: OperationalNotam?

    convenience init(
        coordinates: [CLLocationCoordinate2D],
        count: Int,
        stroke: UIColor,
        fill: UIColor,
        width: Double,
        artifactTitle: String? = nil,
        artifactDescription: String? = nil,
        notice: OperationalNotam? = nil,
        layer: OperationalMapRenderLayer = .staticMap
    ) {
        self.init(coordinates: coordinates, count: count)
        self.stroke = stroke
        self.fill = fill
        self.width = width
        self.artifactTitle = artifactTitle
        self.artifactDescription = artifactDescription
        self.notice = notice
        self.layer = layer
    }
}

private final class AircraftAnnotation: NSObject, MKAnnotation, MapLayerAnnotation {
    let mapLayer = OperationalMapRenderLayer.aircraft
    let remoteID: String
    @objc dynamic var coordinate = CLLocationCoordinate2D()
    var title: String?
    var heading: Double?
    var cameraFov: CameraFovBoundaryBearings?
    var color = UIColor.systemBlue
    var inset = false
    var labelSide = 1
    var statusText = ""
    var labelLayout: MapAircraftLabelLayout?
    var anchorScreen = MapScreenPoint(x: 0, y: 0)
    var focused = false
    var positionIconAlpha = 1.0
    var lastVisualKey = AircraftMapAnnotationVisualKey(
        latitude: 0,
        longitude: 0,
        headingDegrees: nil,
        title: "",
        statusText: "",
        focused: false,
        positionIconAlpha: 1,
        inset: false,
        labelSide: 1
    )

    init(remoteID: String) {
        self.remoteID = remoteID
        super.init()
    }

    func update(
        coordinate: CLLocationCoordinate2D,
        title: String,
        heading: Double?,
        cameraFov: CameraFovBoundaryBearings?,
        color: UIColor,
        inset: Bool,
        labelSide: Int,
        statusText: String,
        labelLayout: MapAircraftLabelLayout?,
        anchorScreen: MapScreenPoint,
        focused: Bool,
        positionIconAlpha: Double
    ) {
        self.coordinate = coordinate
        self.title = title
        self.heading = heading
        self.cameraFov = cameraFov
        self.color = color
        self.inset = inset
        self.labelSide = labelSide
        self.statusText = statusText
        self.labelLayout = labelLayout
        self.anchorScreen = anchorScreen
        self.focused = focused
        self.positionIconAlpha = positionIconAlpha
    }
}

private final class OperatorDeviceAnnotation: NSObject, MKAnnotation, MapLayerAnnotation {
    let mapLayer = OperationalMapRenderLayer.operatorDevice
    @objc dynamic var coordinate: CLLocationCoordinate2D
    let title: String?
    let subtitle: String? = OperationalFacilityMap.operatingAreaLabel
    let inset: Bool
    var statusLines: [String]

    @MainActor
    init(coordinate: CLLocationCoordinate2D, inset: Bool, statusLines: [String]) {
        self.coordinate = coordinate
        self.inset = inset
        self.statusLines = statusLines
        self.title = "R2C: \(AppleDeviceIdentity.displayName)"
        super.init()
    }
}

private final class ClueAnnotation: NSObject, MKAnnotation, MapLayerAnnotation {
    let mapLayer = OperationalMapRenderLayer.staticMap
    let clueID: UUID
    dynamic let coordinate: CLLocationCoordinate2D
    let title: String?
    let subtitle: String?
    let published: Bool

    init(clue: OperationalClueRecord) {
        clueID = clue.id
        coordinate = CLLocationCoordinate2D(latitude: clue.clueLatitude, longitude: clue.clueLongitude)
        title = clue.title
        subtitle = clue.uploadState == .published ? "Published to CalTopo" : "Local R2C clue"
        published = clue.uploadState == .published
        super.init()
    }
}

private final class NotamAnnotation: NSObject, MKAnnotation, MapLayerAnnotation {
    let mapLayer = OperationalMapRenderLayer.staticMap
    dynamic let coordinate: CLLocationCoordinate2D
    let title: String?
    let subtitle: String?
    let color: UIColor

    let details: String
    let notice: OperationalNotam

    init(notice: OperationalNotam, coordinate: CLLocationCoordinate2D) {
        self.notice = notice
        details = notice.details
        self.coordinate = coordinate
        title = notice.title
        subtitle = notice.summary
        color = switch notice.severity {
        case .danger: .systemRed
        case .caution: .systemOrange
        case .normal: .systemGreen
        case .neutral: .systemGray
        }
        super.init()
    }
}

private extension OperationalNotamCoordinate {
    var clCoordinate: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
    }
}

private extension OperationalLandCoordinate {
    var clCoordinate: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
    }
}

private final class ArtifactAnnotation: NSObject, MKAnnotation, MapLayerAnnotation {
    let mapLayer: OperationalMapRenderLayer
    dynamic let coordinate: CLLocationCoordinate2D
    let title: String?
    let subtitle: String?
    let systemSymbol: String
    let caltopoSymbol: String
    let color: UIColor
    let colorHex: String?

    init(
        coordinate: CLLocationCoordinate2D,
        title: String,
        description: String? = nil,
        symbol: String,
        color: UIColor,
        colorHex: String?,
        mapLayer: OperationalMapRenderLayer = .staticMap
    ) {
        self.mapLayer = mapLayer
        self.coordinate = coordinate
        self.title = title
        subtitle = description
        caltopoSymbol = symbol
        systemSymbol = Self.systemSymbol(for: symbol)
        self.color = color
        self.colorHex = colorHex
        super.init()
    }

    private static func systemSymbol(for caltopoSymbol: String) -> String {
        switch caltopoSymbol.lowercased() {
        case "aperture", "camera": "camera.fill"
        case "radiotower": "antenna.radiowaves.left.and.right"
        case "drone": "airplane"
        case "person", "rescue": "figure.walk"
        case "fuel": "fuelpump.fill"
        case "automobile", "4wd": "car.fill"
        case "camping": "tent.fill"
        case "hut": "house.fill"
        case "waterfalls": "water.waves"
        case "medevac-site": "cross.fill"
        default: "mappin.circle.fill"
        }
    }

    static func defaultColor(for caltopoSymbol: String) -> UIColor {
        switch caltopoSymbol.lowercased() {
        case "cp", "clue", "medevac-site": UIColor(red: 0.18, green: 0.31, blue: 0.68, alpha: 1)
        case "heatsource", "fire-hotspot", "c:ring", "c:target1", "c:target2", "c:target3", "point": .systemRed
        default: .label
        }
    }
}

private final class ArtifactAnnotationView: MKAnnotationView {
    private static let iconLoader = CaltopoMarkerIconDataLoader()
    private let background = UIView()
    private let imageView = UIImageView()
    private let glyphLabel = UILabel()
    private var iconTask: Task<Void, Never>?
    private var representedIconURL: URL?

    override init(annotation: (any MKAnnotation)?, reuseIdentifier: String?) {
        super.init(annotation: annotation, reuseIdentifier: reuseIdentifier)
        frame = CGRect(x: 0, y: 0, width: 38, height: 38)
        centerOffset = CGPoint(x: 0, y: -19)
        canShowCallout = true
        collisionMode = .circle
        background.frame = CGRect(x: 3, y: 3, width: 32, height: 32)
        background.layer.cornerRadius = 16
        background.layer.borderWidth = 2
        background.layer.borderColor = UIColor.white.cgColor
        background.layer.shadowOpacity = 0.35
        background.layer.shadowRadius = 2
        background.layer.shadowOffset = .zero
        addSubview(background)
        imageView.frame = CGRect(x: 8, y: 8, width: 22, height: 22)
        imageView.contentMode = .scaleAspectFit
        imageView.tintColor = .white
        addSubview(imageView)
        glyphLabel.frame = bounds
        glyphLabel.textAlignment = .center
        glyphLabel.font = .boldSystemFont(ofSize: 13)
        glyphLabel.textColor = .white
        addSubview(glyphLabel)
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }

    override func prepareForReuse() {
        super.prepareForReuse()
        iconTask?.cancel()
        iconTask = nil
        representedIconURL = nil
        detailCalloutAccessoryView = nil
    }

    func configure(_ artifact: ArtifactAnnotation) {
        annotation = artifact
        iconTask?.cancel()
        configureDescriptionCallout(artifact.subtitle ?? nil)
        background.backgroundColor = artifact.color
        let style = Self.style(for: artifact.caltopoSymbol)
        showFallback(style)

        guard case .staticMap = artifact.mapLayer else { return }
        guard let iconURL = CaltopoMarkerIcon.url(
            symbol: artifact.caltopoSymbol,
            colorHex: artifact.colorHex
        ) else { return }
        representedIconURL = iconURL
        iconTask = Task { [weak self] in
            guard let image = await Self.iconLoader.image(for: iconURL),
                  !Task.isCancelled,
                  let self,
                  self.representedIconURL == iconURL
            else { return }
            self.background.isHidden = true
            self.glyphLabel.isHidden = true
            self.imageView.frame = self.bounds
            self.imageView.tintColor = nil
            self.imageView.image = image
            self.imageView.isHidden = false
        }
    }

    private func configureDescriptionCallout(_ description: String?) {
        guard let description,
              !description.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else {
            detailCalloutAccessoryView = nil
            return
        }

        let textView = UITextView()
        textView.text = description
        textView.font = .preferredFont(forTextStyle: .footnote)
        textView.textColor = .label
        textView.backgroundColor = .clear
        textView.isEditable = false
        textView.isSelectable = true
        textView.isScrollEnabled = true
        textView.adjustsFontForContentSizeCategory = true
        textView.textContainerInset = .zero
        textView.textContainer.lineFragmentPadding = 0

        let width: CGFloat = 300
        let measured = textView.sizeThatFits(
            CGSize(width: width, height: CGFloat.greatestFiniteMagnitude)
        ).height
        textView.frame = CGRect(x: 0, y: 0, width: width, height: min(max(measured, 36), 180))
        detailCalloutAccessoryView = textView
    }

    private func showFallback(_ style: (systemImage: String?, glyph: String?)) {
        background.isHidden = false
        imageView.frame = CGRect(x: 8, y: 8, width: 22, height: 22)
        imageView.tintColor = .white
        imageView.image = style.systemImage.flatMap(UIImage.init(systemName:))
        imageView.isHidden = style.systemImage == nil
        glyphLabel.text = style.glyph
        glyphLabel.isHidden = style.glyph == nil
    }

    private static func style(for raw: String) -> (systemImage: String?, glyph: String?) {
        let symbol = raw.lowercased()
        switch symbol {
        case "aperture", "camera": return ("camera.fill", nil)
        case "radiotower": return ("antenna.radiowaves.left.and.right", nil)
        case "drone": return ("airplane", nil)
        case "person", "rescue": return ("figure.walk", nil)
        case "fuel": return ("fuelpump.fill", nil)
        case "automobile", "4wd": return ("car.fill", nil)
        case "camping": return ("tent.fill", nil)
        case "hut": return ("house.fill", nil)
        case "waterfalls": return ("water.waves", nil)
        case "medevac-site": return ("cross.fill", nil)
        case "point": return (nil, "•")
        case "c:ring": return (nil, "○")
        case "c:target1": return (nil, "1")
        case "c:target2": return (nil, "2")
        case "c:target3": return (nil, "3")
        case "cp": return (nil, "CP")
        case "clue": return (nil, "?")
        case "heatsource": return (nil, "×")
        case "fire-hotspot": return (nil, "⊙")
        default: return ("mappin.circle.fill", nil)
        }
    }
}

private actor CaltopoMarkerIconDataLoader {
    private let memoryCache = NSCache<NSURL, UIImage>()
    private let session: URLSession
    private let cacheDirectory: URL
    private var inFlight: [URL: Task<Data?, Never>] = [:]

    init() {
        let root = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        cacheDirectory = root.appendingPathComponent(
            "RID2Caltopo/CalTopoMarkerIcons",
            isDirectory: true
        )
        try? FileManager.default.createDirectory(
            at: cacheDirectory,
            withIntermediateDirectories: true
        )
        let configuration = URLSessionConfiguration.default
        configuration.requestCachePolicy = .returnCacheDataElseLoad
        configuration.urlCache = URLCache(
            memoryCapacity: 8 * 1_024 * 1_024,
            diskCapacity: 0
        )
        session = URLSession(configuration: configuration)
    }

    func image(for url: URL) async -> UIImage? {
        if let cached = memoryCache.object(forKey: url as NSURL) {
            return cached
        }
        let diskURL = cacheURL(for: url)
        if let data = try? Data(contentsOf: diskURL, options: .mappedIfSafe),
           let image = UIImage(data: data) {
            memoryCache.setObject(image, forKey: url as NSURL)
            return image
        }

        let task: Task<Data?, Never>
        if let existing = inFlight[url] {
            task = existing
        } else {
            let session = self.session
            task = Task {
                do {
                    let (data, response) = try await session.data(from: url)
                    guard let http = response as? HTTPURLResponse,
                          (200 ..< 300).contains(http.statusCode),
                          !data.isEmpty
                    else { return nil }
                    return data
                } catch {
                    return nil
                }
            }
            inFlight[url] = task
        }
        let data = await task.value
        inFlight[url] = nil
        guard let data, let image = UIImage(data: data) else { return nil }
        _ = try? AppleMapCacheAccess.write(data, to: diskURL)
        memoryCache.setObject(image, forKey: url as NSURL)
        return image
    }

    private func cacheURL(for url: URL) -> URL {
        let digest = SHA256.hash(data: Data(url.absoluteString.utf8))
            .map { String(format: "%02x", $0) }
            .joined()
        return cacheDirectory.appendingPathComponent("\(digest).png")
    }
}

private extension MapCoordinate {
    var clCoordinate: CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: latitude, longitude: longitude)
    }
}

private extension MKCoordinateRegion {
    var offlineBounds: OperationalMapBounds {
        OperationalMapBounds(
            north: center.latitude + span.latitudeDelta / 2,
            south: center.latitude - span.latitudeDelta / 2,
            west: center.longitude - span.longitudeDelta / 2,
            east: center.longitude + span.longitudeDelta / 2
        )
    }
}

private extension UIColor {
    convenience init?(hex: String?) {
        guard var value = hex?.trimmingCharacters(in: .whitespacesAndNewlines), !value.isEmpty else { return nil }
        value.removeAll(where: { $0 == "#" })
        guard let raw = UInt64(value, radix: 16) else { return nil }
        switch value.count {
        case 6:
            self.init(red: CGFloat((raw >> 16) & 0xff) / 255, green: CGFloat((raw >> 8) & 0xff) / 255, blue: CGFloat(raw & 0xff) / 255, alpha: 1)
        case 8:
            // CalTopo and Android use #AARRGGBB, not CSS #RRGGBBAA.
            self.init(
                red: CGFloat((raw >> 16) & 0xff) / 255,
                green: CGFloat((raw >> 8) & 0xff) / 255,
                blue: CGFloat(raw & 0xff) / 255,
                alpha: CGFloat((raw >> 24) & 0xff) / 255
            )
        default:
            return nil
        }
    }
}

private extension View {
    func takeoffCalibrationPanel(isPresented: Binding<Bool>, enabled: Bool, calibrate: @escaping () -> Void) -> some View {
        alert("Altitude calibration", isPresented: isPresented) {
            Button("Calibrate 50' ATO", action: calibrate).disabled(!enabled)
            Button("Disregard", role: .cancel) {}
        } message: {
            Text("Take-off coordinates not established at launch. Please hover 50' above take-off and press:")
        }
    }
}

private struct ClueShareBundle: Identifiable {
    let id = UUID()
    let title: String
    let report: String
    let photo: URL
}

private struct ClueShareSheet: UIViewControllerRepresentable {
    let bundle: ClueShareBundle
    func makeUIViewController(context: Context) -> UIActivityViewController {
        let controller = UIActivityViewController(activityItems: [bundle.report, bundle.photo], applicationActivities: nil)
        controller.setValue(bundle.title, forKey: "subject")
        return controller
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}


/// Uses the same map projection for the bar length and its unit label.
private final class UnitMapScaleView: UIView {
    private let label = UILabel()
    private let bar = CAShapeLayer()
    override init(frame: CGRect) {
        super.init(frame: frame)
        label.font = .boldSystemFont(ofSize: 11)
        label.textColor = .label
        label.backgroundColor = UIColor.systemBackground.withAlphaComponent(0.85)
        label.layer.cornerRadius = 3
        label.clipsToBounds = true
        addSubview(label)
        bar.strokeColor = UIColor.label.cgColor
        bar.lineWidth = 2
        bar.fillColor = nil
        layer.addSublayer(bar)
    }
    required init?(coder: NSCoder) { fatalError("init(coder:) has not been implemented") }
    func refresh(on map: MKMapView) {
        let sample = min(180.0, Double(map.bounds.width) * 0.35)
        guard sample > 0, map.bounds.height > 0 else { return }
        let origin = CGPoint(x: 12, y: map.bounds.midY)
        let a = map.convert(origin, toCoordinateFrom: map)
        let b = map.convert(CGPoint(x: origin.x + sample, y: origin.y), toCoordinateFrom: map)
        let meters = CLLocation(latitude: a.latitude, longitude: a.longitude).distance(from: CLLocation(latitude: b.latitude, longitude: b.longitude))
        guard meters.isFinite, meters > 0 else { return }
        let metric = DisplayUnits.current == .metric
        let large = meters >= (metric ? 1000 : 1609.344)
        let metersPerUnit = metric ? (large ? 1000.0 : 1.0) : (large ? 1609.344 : 0.3048)
        let maximum = meters / metersPerUnit
        let magnitude = pow(10.0, floor(log10(maximum)))
        let value = ([1.0, 2.0, 5.0].last { $0 * magnitude <= maximum } ?? 1) * magnitude
        let unit = metric ? (large ? "km" : "m") : (large ? "mi" : "ft")
        let text = "\(value >= 1 ? String(format: "%.0f", value) : String(value)) \(unit)"
        label.text = text
        label.sizeToFit()
        label.frame.origin = .zero
        let width = value * metersPerUnit / meters * sample
        let path = UIBezierPath()
        path.move(to: CGPoint(x: 1, y: 23)); path.addLine(to: CGPoint(x: 1, y: 29))
        path.addLine(to: CGPoint(x: width + 1, y: 29)); path.addLine(to: CGPoint(x: width + 1, y: 23))
        bar.path = path.cgPath
        accessibilityLabel = text
    }
}

// MARK: - BTRX bearing map layer (docs/btrx/BEARING-LAYER-spec.md section 5)

/// One world-sized overlay for the whole layer; the renderer draws the raster, each shown
/// source's fading latest-ray outline (5 s, dashed mirror), the estimate with its 1 sigma /
/// 2 sigma ellipses, and the label. Same drawing as Android's BtrxBearingMapOverlay.
///
/// Nov 20 (back-deck test, 40 devices at takeoff): focus by class or maker dims or hides the
/// rest; estimates wider than the Developer Tools limit and labels of thin sources are not
/// drawn; labels are placed around their anchor (``BtrxLabelLayout``) so they overlap neither
/// each other nor the drone labels (`obstacles`, set by the controller with each snapshot); a
/// label with no free spot is left out.
final class BtrxBearingMapOverlay: NSObject, MKOverlay {
    let coordinate = CLLocationCoordinate2D(latitude: 0, longitude: 0)
    let boundingMapRect = MKMapRect.world
    func canReplaceMapContent() -> Bool { false }
}

final class BtrxBearingMapRenderer: MKOverlayRenderer, @unchecked Sendable {
    static let rayFadeUs: Int64 = 5_000_000
    private let lock = NSLock()
    private var snapshot: BtrxBearingSnapshot?
    private var image: CGImage?
    private var fineImage: CGImage?
    /// Visible label names and categories, computed once per snapshot off the draw loop.
    private var labelNames: [UInt64: String] = [:]
    private var labelCategories: [UInt64: String] = [:]
    private let nowUs: () -> Int64
    static let pinRadiusPt: CGFloat = 9
    private var display = BtrxBearingDisplay()
    private var lastDisplayAt: TimeInterval = 0
    private var displayScheduled = false
    private let labelHits = BtrxRc39Display.LabelHits()
    /// Display-only smoothing of the drawn estimate marker, its ellipses and its label.
    private let displaySmoother = BtrxDisplaySmoother()
    /// Drone name/telemetry label boxes as map rects (main thread sets; draw reads).
    private var obstacles: [MKMapRect] = []
    private var searcher = BtrxSearcherUiState()

    /// Main thread: Developer Tools thresholds and the drone label boxes; redraws.
    func setLayout(display: BtrxBearingDisplay, obstacles: [MKMapRect]) {
        lock.lock()
        let changed = display != self.display || !obstacles.elementsEqual(self.obstacles, by: MKMapRectEqualToRect)
        self.display = display; self.obstacles = obstacles
        lock.unlock()
        if changed { requestDisplay() }
    }

    func setSearcher(_ state: BtrxSearcherUiState) {
        lock.lock()
        searcher = state
        lock.unlock()
        requestDisplay()
    }

    init(overlay: MKOverlay, nowUs: @escaping () -> Int64) {
        self.nowUs = nowUs
        super.init(overlay: overlay)
    }

    /// Main thread: show `snap` (nil clears). `names` and `categories` are precomputed per source.
    func show(_ snap: BtrxBearingSnapshot?, names: [UInt64: String] = [:], categories: [UInt64: String] = [:]) {
        let img = snap.flatMap(Self.image(of:))
        let fine = snap.flatMap(Self.fineImage(of:))
        lock.lock()
        snapshot = snap
        image = img
        fineImage = fine
        labelNames = names
        labelCategories = categories
        lock.unlock()
        requestDisplay()
    }

    /// Redraw now, or at most once a second while modal text entry is open.
    private func requestDisplay() {
        let quiet = OperationalModalQuiet.isQuiet
        let interval = quiet ? OperationalModalQuiet.quietOverlayInterval : 0
        let now = ProcessInfo.processInfo.systemUptime
        if interval <= 0 || now - lastDisplayAt >= interval {
            lastDisplayAt = now
            setNeedsDisplay()
            return
        }
        guard !displayScheduled else { return }
        displayScheduled = true
        let delay = max(0, interval - (now - lastDisplayAt))
        DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
            guard let self else { return }
            self.displayScheduled = false
            self.lastDisplayAt = ProcessInfo.processInfo.systemUptime
            self.setNeedsDisplay()
        }
    }

    static func image(of snap: BtrxBearingSnapshot) -> CGImage? {
        guard snap.width > 0, snap.height > 0, snap.rgba.count >= snap.width * snap.height * 4,
              let provider = CGDataProvider(data: snap.rgba as CFData)
        else { return nil }
        return CGImage(width: snap.width, height: snap.height, bitsPerComponent: 8, bitsPerPixel: 32,
                       bytesPerRow: snap.width * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!,
                       bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
                       provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    }

    /// Fine layer (2.5 m cells) raster, nil when there is none.
    static func fineImage(of snap: BtrxBearingSnapshot) -> CGImage? {
        guard let f = snap.fine, f.cells > 0, f.rgba.count >= f.cells * f.cells * 4,
              let provider = CGDataProvider(data: f.rgba as CFData)
        else { return nil }
        return CGImage(width: f.cells, height: f.cells, bitsPerComponent: 8, bitsPerPixel: 32,
                       bytesPerRow: f.cells * 4, space: CGColorSpace(name: CGColorSpace.sRGB)!,
                       bitmapInfo: CGBitmapInfo(rawValue: CGImageAlphaInfo.premultipliedLast.rawValue),
                       provider: provider, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    }

    private func drawRaster(_ img: CGImage, north: Double, south: Double, east: Double, west: Double,
                            mapRect: MKMapRect, in ctx: CGContext) {
        let nw = point(for: MKMapPoint(CLLocationCoordinate2D(latitude: north, longitude: west)))
        let se = point(for: MKMapPoint(CLLocationCoordinate2D(latitude: south, longitude: east)))
        let rect = CGRect(x: nw.x, y: nw.y, width: se.x - nw.x, height: se.y - nw.y)
        guard rect.intersects(self.rect(for: mapRect)) else { return }
        ctx.saveGState()
        ctx.interpolationQuality = .medium
        ctx.translateBy(x: rect.minX, y: rect.maxY)
        ctx.scaleBy(x: 1, y: -1) // row 0 north
        ctx.draw(img, in: CGRect(origin: .zero, size: rect.size))
        ctx.restoreGState()
    }

    /// Main thread: the pinned source whose marker is within the touch radius of `p` (map points of this renderer).
    func pinnedSource(near coordinate: CLLocationCoordinate2D, radiusM: Double) -> BtrxBearingSource? {
        lock.lock(); let snap = snapshot; let display = self.display; lock.unlock()
        let here = CLLocation(latitude: coordinate.latitude, longitude: coordinate.longitude)
        return snap?.sources
            .filter { s in
                guard let snap else { return false }
                return s.pinned && BtrxBearingView.drawMode(s, snap) != .hidden && BtrxBearingView.estimateShown(s, display, focusKey: snap.focusKey)
            }
            .map { s in (s, here.distance(from: CLLocation(latitude: s.estimate!.lat, longitude: s.estimate!.lon))) }
            .filter { $0.1 <= radiusM }
            .min { $0.1 < $1.1 }?.0
    }

    func hasFadingRay(nowUs: Int64) -> Bool {
        lock.lock(); defer { lock.unlock() }
        return snapshot?.sources.contains { s in
            guard !s.muted, let ray = s.latestRay else { return false }
            return BtrxRc34.rayVisible(ageUs: nowUs - ray.tUs)
        } ?? false
    }

    /// Source key of the topmost label box at this map-view point, or nil.
    func labelHit(at location: CGPoint, in map: MKMapView) -> UInt64? {
        let coord = map.convert(location, toCoordinateFrom: map)
        let p = point(for: MKMapPoint(coord))
        return labelHits.hit(Float(p.x), Float(p.y))
    }

    /// Build 495: about 10 pt of hit padding around each label box; the nearest padded label wins.
    static let labelHitPaddingPt: CGFloat = 10

    func paddedLabelHit(at location: CGPoint, in map: MKMapView) -> UInt64? {
        let coord = map.convert(location, toCoordinateFrom: map)
        let p = point(for: MKMapPoint(coord))
        let one = map.convert(CGPoint(x: location.x + 1, y: location.y), toCoordinateFrom: map)
        let q = point(for: MKMapPoint(one))
        let mapPointsPerPt = max(hypot(q.x - p.x, q.y - p.y), 1e-9)
        return labelHits.paddedHit(Float(p.x), Float(p.y), padding: Float(Self.labelHitPaddingPt * mapPointsPerPt))
    }

    override func draw(_ mapRect: MKMapRect, zoomScale: MKZoomScale, in ctx: CGContext) {
        labelHits.clear()
        lock.lock(); let snap = snapshot; let img = image; lock.unlock()
        guard let snap else { return }
        lock.lock()
        let fineImg = fineImage
        let display = self.display
        let obstacleRects = obstacles
        let names = labelNames
        let categories = labelCategories
        lock.unlock()
        let px = 1 / zoomScale // one screen point in map points
        if let img { drawRaster(img, north: snap.north, south: snap.south, east: snap.east, west: snap.west, mapRect: mapRect, in: ctx) }
        if let fineImg, let f = snap.fine {
            drawRaster(fineImg, north: f.north, south: f.south, east: f.east, west: f.west, mapRect: mapRect, in: ctx)
        }
        let now = nowUs()
        UIGraphicsPushContext(ctx)
        defer { UIGraphicsPopContext() }
        var obstacleBoxes = obstacleRects.map { r -> BtrxLabelLayout.Box in
            let b = rect(for: r)
            return BtrxLabelLayout.Box(left: Float(b.minX), top: Float(b.minY), right: Float(b.maxX), bottom: Float(b.maxY))
        }
        let listen = BtrxListenSession.shared.mode
        if listen != .ignore, BtrxRc39Display.showFocusTrail, snap.focusKey != 0, let box = drawTrail(snap, px: px, in: ctx) {
            obstacleBoxes.append(box)
        }
        var items: [BtrxLabelLayout.Item] = []
        var labelMeta: [Int64: LabelMeta] = [:]
        var ellipseAreas: [(UInt64, Double, Bool)] = []
        displaySmoother.retain(Set(snap.sources.map(\.key)))
        for s in snap.sources {
            let mode = BtrxBearingView.drawMode(s, snap, listen: listen)
            if mode == .hidden || mode == .lastHeard { continue }
            if searcher.enabled, let view = searcher.byKey[s.key], BtrxTierStyle.hiddenFromMap(tier: view.tier, showSearchers: searcher.showSearchers) { continue }
            let focused = BtrxBearingView.keyFocused(s, focusKey: snap.focusKey)
            let area: Double
            if let e = s.estimate {
                area = Double(e.axisMajor1sM) * Double(e.axisMinor1sM)
            } else if let fit = BtrxEllipseCache.shared.get(s.key), fit.majorM <= BtrxRc35.ellipseMaxProvisionalMajorM {
                area = fit.majorM * fit.minorM
            } else {
                continue
            }
            ellipseAreas.append((s.key, area, focused))
        }
        let ellipseLabels: Set<UInt64>
        if searcher.enabled {
            ellipseLabels = BtrxTierStyle.ellipseLabelKeys(candidates: ellipseAreas.map { key, area, focused in
                let view = searcher.byKey[key]
                return .init(key: key, tier: view?.tier ?? .t1Priority, labelShown: true, area: area, focused: focused)
            }, showSearchers: searcher.showSearchers)
        } else {
            ellipseLabels = Set(ellipseAreas.filter { $0.2 }.map { $0.0 })
                .union(ellipseAreas.filter { !$0.2 }.sorted { $0.1 < $1.1 }.prefix(3).map { $0.0 })
        }
        func addLabel(_ s: BtrxBearingSource, _ text: String, _ a: CGPoint, estimate: Bool, ellipseOnly: Bool, plusMinus: Float) {
            let size = Self.labelSize(text, px: px, icon: true)
            let id = Int64(bitPattern: s.key)
            items.append(BtrxLabelLayout.Item(id: id, anchorX: Float(a.x), anchorY: Float(a.y), width: Float(size.width),
                                              height: Float(size.height), priority: {
                                                  let base = BtrxBearingView.labelPriority(s, snap, category: categories[s.key] ?? BtrxCategory.unknown)
                                                  guard searcher.enabled, let view = searcher.byKey[s.key] else { return base }
                                                  return BtrxTierStyle.labelPriority(base: base, tier: view.tier, override: view.override, focused: BtrxBearingView.keyFocused(s, focusKey: snap.focusKey))
                                              }()))
            labelMeta[id] = LabelMeta(text: text, category: categories[s.key] ?? BtrxCategory.unknown, rgb: s.rgb, anchor: a,
                                      estimate: estimate, ellipseOnly: ellipseOnly, plusMinus: plusMinus)
        }
        for s in snap.sources {
            let mode = BtrxBearingView.drawMode(s, snap, listen: listen)
            if mode == .hidden { continue }
            if searcher.enabled, let view = searcher.byKey[s.key], BtrxTierStyle.hiddenFromMap(tier: view.tier, showSearchers: searcher.showSearchers) { continue }
            if mode == .lastHeard {
                drawLastHeard(s, snap: snap, px: px, name: names[s.key], in: ctx) { source, text, at in
                    addLabel(source, text, at, estimate: false, ellipseOnly: false, plusMinus: .nan)
                }
                continue
            }
            let dim = mode == .dim
            // Nov 23: not heard for 25 s fades out by 60 s (the engine fades the shading alike).
            let presence = BtrxStaleness.presence(s, nowUs: snap.tUs)
            let focused = BtrxBearingView.keyFocused(s, focusKey: snap.focusKey)
            let suffix = searcher.enabled ? (searcher.byKey[s.key].map { BtrxTierStyle.paint(tier: $0.tier, sourceRgb: Int(s.rgb), override: $0.override).suffix } ?? "") : ""
            let labelText = BtrxRc477.mapLabelText(name: names[s.key] ?? s.uiName, rssiDbm: s.lastRssiDbm, trend: BtrxTrendCache.shared.get(s.key)) + suffix
            ctx.saveGState()
            defer { ctx.restoreGState() }
            ctx.setAlpha(CGFloat(presence))
            let color = UIColor(red: CGFloat((s.rgb >> 16) & 0xFF) / 255, green: CGFloat((s.rgb >> 8) & 0xFF) / 255,
                                blue: CGFloat(s.rgb & 0xFF) / 255, alpha: 1)
            let search = BtrxRc35.searchEllipse(s, nowUs: snap.tUs, trend: BtrxTrendCache.shared.get(s.key),
                                                 focused: focused, show: mode == .full || mode == .dim, name: names[s.key])
            if let search, mode != .lastHeard {
                let path = ellipsePath(search.lat, search.lon, Float(search.majorM), Float(search.minorM), Float(search.axisDeg))
                let thin = !focused
                let view = searcher.enabled ? searcher.byKey[s.key] : nil
                let paint = view.map { BtrxTierStyle.paint(tier: $0.tier, sourceRgb: Int(s.rgb), override: $0.override) }
                let drawColor: UIColor
                if let paint {
                    drawColor = UIColor(red: CGFloat((paint.rgb >> 16) & 0xFF) / 255, green: CGFloat((paint.rgb >> 8) & 0xFF) / 255,
                                        blue: CGFloat(paint.rgb & 0xFF) / 255, alpha: 1)
                } else {
                    drawColor = color
                }
                ctx.addPath(path)
                let style = CoreFlags.btrxProtocol ? R2cNative.searchEllipseStyle(thin: thin, faint: search.faint, dim: dim, ageS: 0) : nil
                let fill = paint.map { CGFloat($0.fillAlpha) / 255 } ?? (search.fillAlpha * (thin ? 0.55 : 1))
                let dimMul = CGFloat(style.map { Double($0.dimMul) } ?? (dim ? 0.45 : 1))
                ctx.setFillColor(drawColor.withAlphaComponent(fill * dimMul).cgColor)
                ctx.fillPath()
                ctx.addPath(path)
                let stroke = paint.map { CGFloat($0.strokeAlpha) / 255 } ?? ((search.faint ? 0.35 : (thin ? 0.55 : 0.9)))
                ctx.setStrokeColor(drawColor.withAlphaComponent(stroke * dimMul).cgColor)
                ctx.setLineWidth(CGFloat(paint.map { Double($0.strokeWidthPt) } ?? style.map { Double($0.strokeWidth) } ?? (thin ? 1.5 : 2.5)) * px)
                if paint?.dashed == true { ctx.setLineDash(phase: 0, lengths: [4 * px, 4 * px]) }
                ctx.strokePath()
                ctx.setLineDash(phase: 0, lengths: [])
            }
            if BtrxRc39Display.showBearingRays, BtrxBearingDrawLog.included(s, focusKey: snap.focusKey, nowUs: now, listen: listen), let ray = s.latestRay {
                let age = now - ray.tUs
                if BtrxRc34.rayVisible(ageUs: age) {
                    let a = BtrxRc34.rayAlpha(ageUs: age) * (dim ? 0.35 : 1)
                    let apex = point(for: MKMapPoint(CLLocationCoordinate2D(latitude: ray.apexLat, longitude: ray.apexLon)))
                    ctx.setStrokeColor(color.withAlphaComponent(a).cgColor)
                    ctx.setLineWidth(2.5 * px)
                    ctx.setLineDash(phase: 0, lengths: [])
                    for b in [ray.centreTrueDeg - ray.halfWidthDeg, ray.centreTrueDeg, ray.centreTrueDeg + ray.halfWidthDeg] {
                        ctx.move(to: apex)
                        ctx.addLine(to: point(for: MKMapPoint(Self.destination(ray.apexLat, ray.apexLon, Double(b), Double(ray.lengthM)))))
                    }
                    ctx.strokePath()
                    if let m = ray.mirrorTrueDeg, ray.ambiguous {
                        // Front and back about equally likely: the same full wedge both ways.
                        for b in [m - ray.halfWidthDeg, m, m + ray.halfWidthDeg] {
                            ctx.move(to: apex)
                            ctx.addLine(to: point(for: MKMapPoint(Self.destination(ray.apexLat, ray.apexLon, Double(b), Double(ray.lengthM)))))
                        }
                        ctx.strokePath()
                    } else if let m = ray.mirrorTrueDeg {
                        ctx.setLineWidth(1.5 * px)
                        ctx.setLineDash(phase: 0, lengths: [8 * px, 6 * px])
                        ctx.move(to: apex)
                        ctx.addLine(to: point(for: MKMapPoint(Self.destination(ray.apexLat, ray.apexLon, Double(m), Double(ray.lengthM)))))
                        ctx.strokePath()
                        ctx.setLineDash(phase: 0, lengths: [])
                    }
                }
            }
            let drawnEstimate = s.estimate != nil && BtrxBearingView.estimateShown(s, display, focusKey: snap.focusKey)
            // Draw the marker, its ellipses and its label at the smoothed point. The source's own
            // estimate (solver, clue coordinates) is untouched.
            let drawnPoint: BtrxDisplaySmoother.Point? = drawnEstimate ? s.estimate.map {
                displaySmoother.position(key: s.key, lat: $0.lat, lon: $0.lon, stamp: snap.tUs)
            } : nil
            if drawnEstimate, let est = s.estimate, let at = drawnPoint {
                let ring = (focused ? 2 : 1.5) * px
                for k: Float in [1, 2] {
                    let path = ellipsePath(at.lat, at.lon, k * est.axisMajor1sM, k * est.axisMinor1sM, est.axisMajorDeg)
                    ctx.addPath(path); ctx.setStrokeColor(UIColor.white.withAlphaComponent(focused ? 0.8 : 0.4).cgColor); ctx.setLineWidth((focused ? 4 : 1.5) * px); ctx.strokePath()
                    ctx.addPath(path); ctx.setStrokeColor(color.withAlphaComponent((k == 1 ? 1 : 0.67) * (dim ? 0.33 : 1) * (focused ? 1 : 0.55)).cgColor); ctx.setLineWidth(ring); ctx.strokePath()
                }
                let c = point(for: MKMapPoint(CLLocationCoordinate2D(latitude: at.lat, longitude: at.lon)))
                if s.pinned {
                    drawPin(at: c, color: color.withAlphaComponent(dim ? 0.5 : 1), px: px, in: ctx)
                } else {
                    let dot = CGRect(x: c.x - 4 * px, y: c.y - 4 * px, width: 8 * px, height: 8 * px)
                    ctx.setFillColor(color.cgColor); ctx.fillEllipse(in: dot)
                    ctx.setStrokeColor(UIColor.white.withAlphaComponent(0.8).cgColor); ctx.setLineWidth(2 * px); ctx.strokeEllipse(in: dot)
                }
            }
            // Own-suspect sources never get a map label. Ellipse-only labels stay capped.
            let ellipseOnly = !drawnEstimate && search != nil
            let wantLabel = !s.ownSuspect && !dim && (focused || presence >= 0.5) && BtrxBearingView.labelShown(s, display, focusKey: snap.focusKey)
                && (!ellipseOnly || ellipseLabels.contains(s.key))
            if wantLabel {
                let anchor: CGPoint?
                if drawnEstimate, let at = drawnPoint {
                    anchor = point(for: MKMapPoint(CLLocationCoordinate2D(latitude: at.lat, longitude: at.lon)))
                } else if let search {
                    anchor = point(for: MKMapPoint(CLLocationCoordinate2D(latitude: search.lat, longitude: search.lon)))
                } else if let lat = s.labelLat, let lon = s.labelLon {
                    anchor = point(for: MKMapPoint(CLLocationCoordinate2D(latitude: lat, longitude: lon)))
                } else if let ray = s.latestRay {
                    anchor = point(for: MKMapPoint(Self.destination(ray.apexLat, ray.apexLon, Double(ray.centreTrueDeg), Double(ray.lengthM) * 0.6)))
                } else {
                    anchor = nil
                }
                if let anchor {
                    let pm = drawnEstimate ? (s.estimate?.plusMinus2sM ?? .nan) : Float.nan
                    addLabel(s, labelText, anchor, estimate: drawnEstimate, ellipseOnly: ellipseOnly, plusMinus: pm)
                }
            }
        }
        // In-session clue accuracy rings. Not a CalTopo shape and not stored.
        for ring in BtrxClueRings.shared.snapshot() {
            let path = ellipsePath(ring.lat, ring.lon, Float(ring.radiusM), Float(ring.radiusM), 0)
            ctx.addPath(path)
            ctx.setStrokeColor(UIColor(red: 0.42, green: 0.29, blue: 0.07, alpha: 0.8).cgColor)
            ctx.setLineWidth(1.25 * px)
            ctx.strokePath()
        }
        // One label style, placed clear of each other and of the drone labels. Each map tile
        // places them the same way.
        let placed = BtrxLabelLayout.place(items, obstacles: obstacleBoxes, gap: Float(8 * px), margin: Float(2 * px))
        for (id, p) in placed {
            guard let meta = labelMeta[id] else { continue }
            let distance = p.box.distance(Float(meta.anchor.x), Float(meta.anchor.y)) / Float(px)
            let lead = meta.estimate
                ? BtrxRc477.estimateLeader(plusMinus2sM: meta.plusMinus, distancePt: distance)
                : (meta.ellipseOnly && BtrxRc477.ellipseLeader(distance))
            if lead {
                let (nx, ny) = p.box.nearest(Float(meta.anchor.x), Float(meta.anchor.y))
                let rgb = meta.rgb
                let line = UIColor(red: CGFloat((rgb >> 16) & 0xFF) / 255, green: CGFloat((rgb >> 8) & 0xFF) / 255,
                                   blue: CGFloat(rgb & 0xFF) / 255, alpha: 0.6)
                ctx.setStrokeColor(line.cgColor)
                ctx.setLineWidth(px)
                ctx.move(to: CGPoint(x: CGFloat(nx), y: CGFloat(ny)))
                ctx.addLine(to: meta.anchor)
                ctx.strokePath()
            }
            drawLabelBox(meta.text, category: meta.category, at: CGPoint(x: CGFloat(p.box.left), y: CGFloat(p.box.top)), px: px)
            labelHits.add(key: UInt64(bitPattern: id), left: p.box.left, top: p.box.top, right: p.box.right, bottom: p.box.bottom)
        }
    }

    /// Hollow ring at the strongest point. No ray and no change to the shading.
    private func drawLastHeard(_ s: BtrxBearingSource, snap: BtrxBearingSnapshot, px: CGFloat, name: String?, in ctx: CGContext,
                               addLabel: (BtrxBearingSource, String, CGPoint) -> Void) {
        guard let (lat, lon) = BtrxBearingView.lastHeardPoint(s) else { return }
        let c = point(for: MKMapPoint(CLLocationCoordinate2D(latitude: lat, longitude: lon)))
        let color = UIColor(red: CGFloat((s.rgb >> 16) & 0xFF) / 255, green: CGFloat((s.rgb >> 8) & 0xFF) / 255,
                            blue: CGFloat(s.rgb & 0xFF) / 255, alpha: 0.6)
        let r = 14 * px
        ctx.setStrokeColor(color.cgColor)
        ctx.setLineWidth(2.5 * px)
        ctx.strokeEllipse(in: CGRect(x: c.x - r, y: c.y - r, width: 2 * r, height: 2 * r))
        addLabel(s, BtrxBearingView.lastHeardLabel(s, nowUs: snap.tUs, name: name), c)
    }

    /// Build 495: BTRX source label text size (was 12 pt), scaled with Dynamic Type. The label box and
    /// category icon use the same size.
    static let labelPointSize: CGFloat = 20
    static func labelFont(px: CGFloat) -> UIFont {
        UIFontMetrics(forTextStyle: .headline).scaledFont(for: UIFont.systemFont(ofSize: labelPointSize * px))
    }
    /// Category icon side: matches the label text size.
    static func labelIconSide(px: CGFloat) -> CGFloat { labelFont(px: px).pointSize }

    /// A label's box: the text plus padding, as `drawLabelBox` draws it. Map labels add a category icon.
    static func labelSize(_ text: String, px: CGFloat, icon: Bool = false) -> CGSize {
        let font = Self.labelFont(px: px)
        let size = (text as NSString).size(withAttributes: [.font: font])
        let pad = 3 * px
        let iconSide = labelIconSide(px: px)
        let extra = icon ? (iconSide + 2 * px) : 0
        return CGSize(width: size.width + extra + 2 * pad, height: max(size.height, icon ? iconSide : 0) + pad)
    }

    /// `at` is the top-left of the label box. Priority categories use the amber box.
    private func drawLabelBox(_ text: String, category: String, at o: CGPoint, px: CGFloat) {
        let font = Self.labelFont(px: px)
        let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: UIColor.black]
        let size = Self.labelSize(text, px: px, icon: true)
        let pad = 3 * px
        let icon = Self.labelIconSide(px: px)
        let bg = BtrxRc477.labelBackground(category)
        UIColor(red: CGFloat((bg >> 16) & 0xFF) / 255, green: CGFloat((bg >> 8) & 0xFF) / 255,
                blue: CGFloat(bg & 0xFF) / 255, alpha: CGFloat((bg >> 24) & 0xFF) / 255).setFill()
        UIBezierPath(roundedRect: CGRect(origin: o, size: size), cornerRadius: pad).fill()
        let symbol = BtrxRc477.symbol(BtrxRc477.iconKey(category))
        let iconRect = CGRect(x: o.x + pad, y: o.y + (size.height - icon) / 2, width: icon, height: icon)
        if let image = UIImage(systemName: symbol, withConfiguration: UIImage.SymbolConfiguration(pointSize: icon, weight: .regular))?
            .withTintColor(.black, renderingMode: .alwaysOriginal) {
            image.draw(in: iconRect)
        }
        (text as NSString).draw(at: CGPoint(x: o.x + pad + icon + 2 * px, y: o.y + pad / 2), withAttributes: attrs)
    }

    private struct LabelMeta {
        let text: String
        let category: String
        let rgb: UInt32
        let anchor: CGPoint
        let estimate: Bool
        let ellipseOnly: Bool
        let plusMinus: Float
    }

    /// Pinned source: a bold ring with a cross and a centre dot, distinct from the estimate dot. Same as Android.
    private func drawPin(at c: CGPoint, color: UIColor, px: CGFloat, in ctx: CGContext) {
        let r = Self.pinRadiusPt * px
        let ring = CGRect(x: c.x - r, y: c.y - r, width: 2 * r, height: 2 * r)
        ctx.setStrokeColor(UIColor.white.withAlphaComponent(0.8).cgColor); ctx.setLineWidth(5 * px); ctx.strokeEllipse(in: ring)
        ctx.setStrokeColor(color.cgColor); ctx.setLineWidth(3 * px); ctx.strokeEllipse(in: ring)
        for (a, b) in [(CGPoint(x: c.x - 1.6 * r, y: c.y), CGPoint(x: c.x - 0.5 * r, y: c.y)), (CGPoint(x: c.x + 0.5 * r, y: c.y), CGPoint(x: c.x + 1.6 * r, y: c.y)),
                       (CGPoint(x: c.x, y: c.y - 1.6 * r), CGPoint(x: c.x, y: c.y - 0.5 * r)), (CGPoint(x: c.x, y: c.y + 0.5 * r), CGPoint(x: c.x, y: c.y + 1.6 * r))] {
            ctx.move(to: a); ctx.addLine(to: b)
        }
        ctx.strokePath()
        ctx.setFillColor(color.cgColor)
        ctx.fillEllipse(in: CGRect(x: c.x - 3 * px, y: c.y - 3 * px, width: 6 * px, height: 6 * px))
    }

    /// Focused source: dots along the flight path, blue (weak) to red (strong), and "strongest here". Same as Android.
    /// Returns the "strongest here" label box (a label obstacle), nil when not drawn.
    @discardableResult
    private func drawTrail(_ snap: BtrxBearingSnapshot, px: CGFloat, in ctx: CGContext) -> BtrxLabelLayout.Box? {
        if !snap.trail.isEmpty {
            let lo = snap.trail.map(\.rssiDbm).min()!, hi = snap.trail.map(\.rssiDbm).max()!
            let span = CGFloat(max(1, hi - lo))
            for t in snap.trail {
                let p = point(for: MKMapPoint(CLLocationCoordinate2D(latitude: t.lat, longitude: t.lon)))
                let f = CGFloat(t.rssiDbm - lo) / span
                let r = (2.5 + 2.5 * f) * px
                ctx.setFillColor(UIColor(red: f, green: 0.24 * (1 - f), blue: 1 - f, alpha: 0.9).cgColor)
                ctx.fillEllipse(in: CGRect(x: p.x - r, y: p.y - r, width: 2 * r, height: 2 * r))
            }
        }
        guard BtrxRc39Display.showStrongestHere else { return nil }
        guard let key = BtrxRc34.strongestKey(snap.sources, nowUs: snap.tUs),
              let f = snap.sources.first(where: { $0.key == key }),
              BtrxBearingView.drawMode(f, snap) != .lastHeard,
              let lat = f.strongestLat, let lon = f.strongestLon else { return nil }
        let p = point(for: MKMapPoint(CLLocationCoordinate2D(latitude: lat, longitude: lon)))
        let r = 9 * px
        for (w, c) in [(5 * px, UIColor.white.withAlphaComponent(0.8)), (3 * px, UIColor(red: 0.84, green: 0, blue: 0, alpha: 1))] {
            ctx.setStrokeColor(c.cgColor); ctx.setLineWidth(w)
            ctx.move(to: CGPoint(x: p.x - r, y: p.y - r)); ctx.addLine(to: CGPoint(x: p.x + r, y: p.y + r))
            ctx.move(to: CGPoint(x: p.x - r, y: p.y + r)); ctx.addLine(to: CGPoint(x: p.x + r, y: p.y - r))
            ctx.strokePath()
        }
        let text = BtrxBearingText.strongestHere + (f.maxRssiDbm.map { " \($0) dBm" } ?? "")
        let at = CGPoint(x: p.x + r + 4 * px, y: p.y + 4 * px)
        drawLabel(text, at: at, px: px)
        let size = Self.labelSize(text, px: px)
        let top = at.y - Self.labelFont(px: px).ascender - 1.5 * px
        return BtrxLabelLayout.Box(left: Float(at.x - 3 * px), top: Float(top), right: Float(at.x - 3 * px + size.width), bottom: Float(top + size.height))
    }

    /// `at` is the text baseline start, as on Android.
    private func drawLabel(_ text: String, at p: CGPoint, px: CGFloat) {
        let font = Self.labelFont(px: px)
        let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: UIColor.black]
        let size = (text as NSString).size(withAttributes: attrs)
        let pad = 3 * px
        let origin = CGPoint(x: p.x, y: p.y - font.ascender)
        UIColor.white.withAlphaComponent(0.85).setFill()
        UIBezierPath(roundedRect: CGRect(x: origin.x - pad, y: origin.y - pad / 2, width: size.width + 2 * pad, height: size.height + pad),
                     cornerRadius: pad).fill()
        (text as NSString).draw(at: origin, withAttributes: attrs)
    }

    private func ellipsePath(_ lat: Double, _ lon: Double, _ a: Float, _ b: Float, _ majorDeg: Float) -> CGPath {
        let path = CGMutablePath()
        let th = Double(majorDeg) * .pi / 180
        let mPerDegLat = 111_320.0, mPerDegLon = 111_320.0 * cos(lat * .pi / 180)
        for i in 0...36 {
            let t = 2 * Double.pi * Double(i) / 36
            let u = Double(a) * cos(t), v = Double(b) * sin(t)
            // Major axis along true bearing th.
            let n = u * cos(th) - v * sin(th), e = u * sin(th) + v * cos(th)
            let pt = point(for: MKMapPoint(CLLocationCoordinate2D(latitude: lat + n / mPerDegLat, longitude: lon + e / mPerDegLon)))
            if i == 0 { path.move(to: pt) } else { path.addLine(to: pt) }
        }
        path.closeSubpath()
        return path
    }

    static func destination(_ lat: Double, _ lon: Double, _ bearingDeg: Double, _ distM: Double) -> CLLocationCoordinate2D {
        let r = 6_371_008.8, d = distM / r, br = bearingDeg * .pi / 180
        let p1 = lat * .pi / 180, l1 = lon * .pi / 180
        let p2 = asin(sin(p1) * cos(d) + cos(p1) * sin(d) * cos(br))
        let l2 = l1 + atan2(sin(br) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
        return CLLocationCoordinate2D(latitude: p2 * 180 / .pi, longitude: l2 * 180 / .pi)
    }
}

/// Main thread. Follows the Desk Pod center's snapshot without re-rendering SwiftUI, keeps
/// the overlay above the other overlays (below every marker), redraws fading rays, and
/// handles the BTRX tap: drone/waypoint/clue markers win; a double tap stays a zoom (the
/// single tap waits for it to fail, passively); inset maps draw but take no taps.
@MainActor
final class BtrxBearingMapController: NSObject, UIGestureRecognizerDelegate {
    /// Spec 5.2: a 24 pt touch radius, converted to metres at the current zoom.
    static let touchRadiusPt: CGFloat = 24
    let overlay = BtrxBearingMapOverlay()
    private var renderer: BtrxBearingMapRenderer?
    private weak var center: BtrxDeskPodCenter?
    private weak var map: MKMapView?
    private var cancellable: AnyCancellable?
    private var displayCancellable: AnyCancellable?
    private var snapshot: BtrxBearingSnapshot?
    private var inset = false
    private var fadeTimer: Timer?
    var onSelect: ((CGPoint, [UInt64]) -> Void)?
    /// A BTRX popup is open: a map tap only closes it, never re-opens one (Ken, Nov 23).
    var popupOpen = false
    var onDismissPopup: (() -> Void)?
    /// Tap on a pinned-source marker: the inspect card (Nov 16).
    var onPinned: ((UInt64) -> Void)?
    /// The inspected source; the camera crosshair measures to it, else to the focused one.
    var crosshairKey: UInt64?

    /// Camera crosshair target: the inspected source, else the focused one (its estimate, else strongest-here). Same as Android.
    func crosshairTarget() -> CLLocationCoordinate2D? {
        guard let snap = snapshot, let center,
              BtrxTelemetryRoute.mapShows(bearingOn: center.bearingOn, window: center.telemetryWindow,
                                          deskPodReady: center.mapStatus?.active == true) else { return nil }
        let s: BtrxBearingSource?
        if let key = crosshairKey {
            s = snap.sources.first(where: { $0.key == key })
        } else {
            s = BtrxBearingView.focusedSource(snap.sources, focusKey: snap.focusKey)
        }
        guard let s else { return nil }
        if let e = s.estimate { return CLLocationCoordinate2D(latitude: e.lat, longitude: e.lon) }
        if let a = s.strongestLat, let b = s.strongestLon { return CLLocationCoordinate2D(latitude: a, longitude: b) }
        return nil
    }
    var annotationHit: ((CGPoint, MKMapView) -> Bool)?
    /// Map double tap while the Desk Pod is talking (Ken, Nov 13); nil on inset maps.
    var onDeskPodDoubleTap: (() -> Void)?
    private var deskPodDouble: UITapGestureRecognizer?
    private var mapDoubleTapsWaiting = Set<ObjectIdentifier>()

    func attach(_ center: BtrxDeskPodCenter?, map: MKMapView, inset: Bool) {
        let insetChanged = self.inset != inset
        self.inset = inset
        self.map = map
        if center !== self.center {
            self.center = center
            // The non-inset map draws the layer whenever BTRX is on and the Desk Pod is READY.
            // The primary window is not a condition. An inset map draws none.
            cancellable = center.map { c in
                c.$bearingSnapshot.combineLatest(c.$bearingOn, c.$mapStatus).sink { [weak self] snap, on, status in
                    // @Published fires before the value is stored; apply on the next main turn.
                    DispatchQueue.main.async {
                        self?.applyLayer(snap, bearingOn: on, deskReady: status?.active == true)
                    }
                }
            }
            displayCancellable = center?.$bearingDisplay.sink { [weak self] d in
                DispatchQueue.main.async {
                    guard let self, let map = self.map else { return }
                    self.renderer?.setLayout(display: d, obstacles: self.droneLabelRects(map))
                }
            }
            if center == nil { show(nil) }
        } else if insetChanged, let center {
            applyLayer(center.bearingSnapshot, bearingOn: center.bearingOn, deskReady: center.mapStatus?.active == true)
        }
        ensureOnTop()
        makeMapDoubleTapsWait(on: map)
    }

    /// Bearing layer on the main map only, and only while mapShows is true.
    private func applyLayer(_ snap: BtrxBearingSnapshot?, bearingOn: Bool, deskReady: Bool) {
        let drawn = !inset && BtrxTelemetryRoute.mapShows(bearingOn: bearingOn, window: .map, deskPodReady: deskReady)
        show(drawn ? snap : nil)
    }

    func renderer(for overlay: MKOverlay) -> MKOverlayRenderer? {
        guard overlay === self.overlay else { return nil }
        let layer = center?.bearing
        let r = BtrxBearingMapRenderer(overlay: overlay, nowUs: { layer?.nowUs() ?? 0 })
        if let map { r.setLayout(display: center?.bearingDisplay ?? BtrxBearingDisplay(), obstacles: droneLabelRects(map)) }
        if let snapshot { let maps = labelMaps(snapshot); r.show(snapshot, names: maps.names, categories: maps.categories) }
        renderer = r
        return r
    }

    /// One pass over the snapshot. The renderer draws from these maps and does not look up device info.
    private func labelMaps(_ snap: BtrxBearingSnapshot) -> (names: [UInt64: String], categories: [UInt64: String]) {
        guard let bearing = center?.bearing else { return ([:], [:]) }
        var names: [UInt64: String] = [:]
        var categories: [UInt64: String] = [:]
        for s in snap.sources {
            let info = bearing.deviceInfoFor(source: s, sources: snap.sources)
            categories[s.key] = BtrxCategory.of(appearance: info?.appearance, uuids: BtrxCategory.uuids(info), devClass: s.devClass)
            names[s.key] = BtrxRc477.labelName(s, info: info)
        }
        return (names, categories)
    }

    private func show(_ snap: BtrxBearingSnapshot?) {
        snapshot = snap
        guard let map else { return }
        guard let snap else {
            if map.overlays.contains(where: { $0 === overlay }) { map.removeOverlay(overlay) }
            renderer = nil
            fadeTimer?.invalidate(); fadeTimer = nil
            return
        }
        ensureOnTop()
        renderer?.setLayout(display: center?.bearingDisplay ?? BtrxBearingDisplay(), obstacles: droneLabelRects(map))
        let maps = labelMaps(snap)
        renderer?.show(snap, names: maps.names, categories: maps.categories)
        if let center { renderer?.setSearcher(center.searcher) }
        center?.bearing.noteRendered(snap.seq)
        updateFadeTimer()
    }

    /// Drone name and telemetry labels on screen, as map rects (label obstacles, Nov 20).
    private func droneLabelRects(_ map: MKMapView) -> [MKMapRect] {
        guard !inset else { return [] }
        return map.annotations.compactMap { $0 as? AircraftAnnotation }
            .compactMap { map.view(for: $0) as? AircraftAnnotationView }
            .flatMap { $0.labelRects(in: map) }
            .map { r in
                let a = MKMapPoint(map.convert(CGPoint(x: r.minX, y: r.minY), toCoordinateFrom: map))
                let b = MKMapPoint(map.convert(CGPoint(x: r.maxX, y: r.maxY), toCoordinateFrom: map))
                return MKMapRect(x: min(a.x, b.x), y: min(a.y, b.y), width: abs(b.x - a.x), height: abs(b.y - a.y))
            }
    }

    /// Above assignments, lines and areas; markers are views and stay on top.
    private func ensureOnTop() {
        guard snapshot != nil, let map else { return }
        let above = map.overlays(in: .aboveLabels)
        guard above.last !== overlay else { return }
        if above.contains(where: { $0 === overlay }) { map.removeOverlay(overlay) }
        map.addOverlay(overlay, level: .aboveLabels)
    }

    private func updateFadeTimer() {
        let fading = renderer?.hasFadingRay(nowUs: center?.bearing.nowUs() ?? 0) ?? false
        if fading, fadeTimer == nil {
            let interval = OperationalModalQuiet.isQuiet
                ? OperationalModalQuiet.quietOverlayInterval
                : OperationalModalQuiet.normalOverlayInterval
            fadeTimer = Timer.scheduledTimer(withTimeInterval: interval, repeats: true) { [weak self] _ in
                MainActor.assumeIsolated {
                    guard let self else { return }
                    self.renderer?.setNeedsDisplay()
                    self.updateFadeTimer()
                }
            }
        } else if !fading {
            fadeTimer?.invalidate(); fadeTimer = nil
        }
    }

    // MARK: taps

    func installTap(on map: MKMapView) {
        let double = UITapGestureRecognizer(target: self, action: #selector(ignoreDoubleTap(_:)))
        double.numberOfTapsRequired = 2
        double.cancelsTouchesInView = false
        double.delaysTouchesEnded = false
        double.delegate = self
        let single = UITapGestureRecognizer(target: self, action: #selector(handleTap(_:)))
        single.cancelsTouchesInView = false
        single.delegate = self
        single.require(toFail: double)
        map.addGestureRecognizer(double)
        map.addGestureRecognizer(single)
        // Double tap opens the Desk Pod view while it is talking; otherwise it fails at once
        // (gestureRecognizerShouldBegin) and MapKit's own double tap zooms as before.
        let deskPod = UITapGestureRecognizer(target: self, action: #selector(handleDeskPodDoubleTap(_:)))
        deskPod.numberOfTapsRequired = 2
        deskPod.cancelsTouchesInView = false
        deskPod.delaysTouchesEnded = false
        deskPod.delegate = self
        map.addGestureRecognizer(deskPod)
        deskPodDouble = deskPod
        makeMapDoubleTapsWait(on: map)
    }

    /// MapKit's double-tap zoom waits for the Desk Pod double tap to fail (idempotent;
    /// MapKit may add its recognizers late, so attach calls this again).
    private func makeMapDoubleTapsWait(on map: MKMapView) {
        guard let deskPod = deskPodDouble else { return }
        func visit(_ view: UIView) {
            for g in view.gestureRecognizers ?? [] {
                guard g !== deskPod, let tap = g as? UITapGestureRecognizer, tap.numberOfTapsRequired == 2,
                      tap.delegate !== self, !mapDoubleTapsWaiting.contains(ObjectIdentifier(tap)) else { continue }
                tap.require(toFail: deskPod)
                mapDoubleTapsWaiting.insert(ObjectIdentifier(tap))
            }
            view.subviews.forEach(visit)
        }
        visit(map)
    }

    @objc private func ignoreDoubleTap(_ gesture: UITapGestureRecognizer) {}

    @objc private func handleDeskPodDoubleTap(_ gesture: UITapGestureRecognizer) {
        guard gesture.state == .ended else { return }
        onDeskPodDoubleTap?()
    }

    func gestureRecognizerShouldBegin(_ gestureRecognizer: UIGestureRecognizer) -> Bool {
        guard gestureRecognizer === deskPodDouble else { return true }
        guard !inset, onDeskPodDoubleTap != nil, let center else { return false }
        return center.openDeskPodScreenFromMap()
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                           shouldBeRequiredToFailBy otherGestureRecognizer: UIGestureRecognizer) -> Bool {
        // Any other double tap on the map (MapKit's zoom) waits for this one to fail.
        guard gestureRecognizer === deskPodDouble, let tap = otherGestureRecognizer as? UITapGestureRecognizer else { return false }
        return tap.numberOfTapsRequired == 2 && tap.delegate !== self
    }

    @objc private func handleTap(_ gesture: UITapGestureRecognizer) {
        guard gesture.state == .ended, let map = gesture.view as? MKMapView else { return }
        if popupOpen { onDismissPopup?(); return }
        let location = gesture.location(in: map)
        if annotationHit?(location, map) == true { return }
        if !inset, let renderer, let key = renderer.labelHit(at: location, in: map) {
            onSelect?(location, [key])
            return
        }
        // Build 495: a tap just outside a label counts as that label (single source, opens the source menu).
        if !inset, let renderer, let key = renderer.paddedLabelHit(at: location, in: map) {
            onSelect?(location, [key])
            return
        }
        if !inset, let renderer {
            let here = map.convert(location, toCoordinateFrom: map)
            let edge = map.convert(CGPoint(x: location.x + BtrxBearingMapRenderer.pinRadiusPt * 2.2, y: location.y), toCoordinateFrom: map)
            let r = CLLocation(latitude: here.latitude, longitude: here.longitude).distance(from: CLLocation(latitude: edge.latitude, longitude: edge.longitude))
            if let pin = renderer.pinnedSource(near: here, radiusM: r) { onPinned?(pin.key); return }
        }
        let hits = sources(at: location, in: map)
        guard !hits.isEmpty else { return }
        onSelect?(location, hits.map(\.key))
    }

    func hasSources(at location: CGPoint, in map: MKMapView) -> Bool { !sources(at: location, in: map).isEmpty }

    /// "Focus this source": the layer dims the others at its next tick; the map zooms to the
    /// source now (2 sigma ellipse, strongest-here, label point, latest ray apex; at least 150 m).
    func focus(_ s: BtrxBearingSource) {
        center?.bearing.setFocus(s.key)
        guard let map, let region = Self.focusRegion(s) else { return }
        map.setRegion(region, animated: true)
    }

    nonisolated static func focusRegion(_ s: BtrxBearingSource, minSpanM: Double = 150) -> MKCoordinateRegion? {
        var pts: [CLLocationCoordinate2D] = []
        if let e = s.estimate {
            let r = 2 * Double(e.axisMajor1sM)
            let dLat = r / 111_320, dLon = r / (111_320 * cos(e.lat * .pi / 180))
            pts += [CLLocationCoordinate2D(latitude: e.lat + dLat, longitude: e.lon + dLon), CLLocationCoordinate2D(latitude: e.lat - dLat, longitude: e.lon - dLon)]
        }
        if let a = s.strongestLat, let b = s.strongestLon { pts.append(CLLocationCoordinate2D(latitude: a, longitude: b)) }
        if let a = s.labelLat, let b = s.labelLon { pts.append(CLLocationCoordinate2D(latitude: a, longitude: b)) }
        if let r = s.latestRay { pts.append(CLLocationCoordinate2D(latitude: r.apexLat, longitude: r.apexLon)) }
        guard !pts.isEmpty else { return nil }
        let n = pts.map(\.latitude).max()!, so = pts.map(\.latitude).min()!
        let e = pts.map(\.longitude).max()!, w = pts.map(\.longitude).min()!
        let cLat = (n + so) / 2, cLon = (e + w) / 2
        // 20 % margin each side, like Android's 48 dp border.
        let spanLat = max(n - so, minSpanM / 111_320) * 1.4
        let spanLon = max(e - w, minSpanM / (111_320 * cos(cLat * .pi / 180))) * 1.4
        return MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: cLat, longitude: cLon),
                                  span: MKCoordinateSpan(latitudeDelta: spanLat, longitudeDelta: spanLon))
    }

    private func sources(at location: CGPoint, in map: MKMapView) -> [BtrxBearingSource] {
        guard !inset, snapshot != nil, let layer = center?.bearing else { return [] }
        let here = map.convert(location, toCoordinateFrom: map)
        let edge = map.convert(CGPoint(x: location.x + Self.touchRadiusPt, y: location.y), toCoordinateFrom: map)
        let radiusM = CLLocation(latitude: here.latitude, longitude: here.longitude)
            .distance(from: CLLocation(latitude: edge.latitude, longitude: edge.longitude))
        // Nov 23: shading of sources not heard for a minute is gone from the map: not tappable either.
        let nowUs = snapshot?.tUs ?? 0
        return layer.sourcesAt(lat: here.latitude, lon: here.longitude, radiusM: Float(radiusM))
            .filter { !BtrxStaleness.stale($0, nowUs: nowUs) }
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                           shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer) -> Bool {
        // The Desk Pod double tap replaces the zoom; everything else stays passive.
        if gestureRecognizer === deskPodDouble, let tap = otherGestureRecognizer as? UITapGestureRecognizer,
           tap.numberOfTapsRequired == 2 { return false }
        return true
    }
}

/// Dismissible RC-31 banner on the map's top overlay. Tap opens the Desk Pod screen. × hides it
/// until a new fail id appears. The Desk Pod card is a separate, non-dismissible copy.
struct BtrxReadinessMapBanner: View {
    @ObservedObject var center: BtrxDeskPodCenter
    @Binding var dismiss: BtrxReadiness.BannerDismiss
    let onOpen: () -> Void

    var body: some View {
        let report = center.snapshot.readiness
        let ids = Set(report.bannerIds)
        let conn = BtrxRc39Display.fromSnapshot(center.snapshot, reportsIgnored: BtrxListenSession.shared.mode == .ignore)
        let bodyText = BtrxRc39Display.omitQuietBanner(report.bannerBody, deskConnected: conn.desk, droneConnected: conn.drone, reportsIgnored: conn.ignored)
        Group {
            if center.readinessStripVisible, center.mapStatus != nil, !dismiss.hidden(ids), let body = bodyText {
                banner(report, body: body, ids: ids, desk: conn.desk, drone: conn.drone, ignored: conn.ignored)
            }
        }
        .onChange(of: report.bannerIds, initial: true) { _, next in
            dismiss.observe(failIds: Set(next))
        }
    }

    private func banner(_ report: BtrxReadiness.Report, body: String, ids: Set<String>, desk: Bool, drone: Bool, ignored: Bool) -> some View {
        let rows = (report.fails.isEmpty ? report.advisories : report.fails).filter {
            BtrxRc39Display.omitQuietBanner($0.text, deskConnected: desk, droneConnected: drone, reportsIgnored: ignored) != nil
        }
        let shown = rows.prefix(3).map(\.text).joined(separator: "\n")
        let extra = max(0, rows.count - 3)
        return HStack(alignment: .top, spacing: 8) {
            VStack(alignment: .leading, spacing: 2) {
                Text(report.bannerTitle ?? BtrxReadiness.notReadyTitle)
                    .font(.caption.weight(.semibold))
                Text(shown.isEmpty ? body : shown)
                    .font(.caption2)
                    .lineLimit(3)
                    .fixedSize(horizontal: false, vertical: true)
                if extra > 0 {
                    Text("and \(extra) more").font(.caption2.weight(.semibold))
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
            .onTapGesture(perform: onOpen)
            Button {
                center.logUiTap("banner_dismiss")
                dismiss.dismiss(ids)
            } label: {
                Image(systemName: "xmark").font(.caption.weight(.bold))
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Dismiss")
        }
        .padding(.horizontal, 10).padding(.vertical, 6)
        .background(Color(white: 0.125).opacity(0.92), in: RoundedRectangle(cornerRadius: 8))
        .foregroundStyle(.white)
        .frame(maxWidth: 560)
        .padding(.top, 8).padding(.horizontal, 56)
    }
}

/// Map status (field test, Nov 13): why the bearing layer draws nothing. Not tappable. Same as Android.
struct BtrxBearingStatusChip: View {
    @ObservedObject var center: BtrxDeskPodCenter
    @ObservedObject private var ui = BtrxRc33Model.shared
    var body: some View {
        // Hidden until the Desk Pod link is READY (mapShows requires that).
        let report = center.snapshot.readiness
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        let strip = Set(BtrxFailStrip.display(state: ui.strip, fails: report.fails.map { (id: $0.id, text: $0.text) }, nowMs: now).ids)
        let texts = Set((report.fails + report.advisories).map(\.text))
        if BtrxTelemetryRoute.mapShows(bearingOn: center.bearingOn, window: center.telemetryWindow,
                                       deskPodReady: center.mapStatus?.active == true),
           let line = BtrxBearingChipLine.line(statusLine: center.bearingStatus?.line, stripIds: strip, readinessTexts: texts) {
            Text(line)
                .font(.footnote)
                .foregroundStyle(.white)
                .lineLimit(1)
                .truncationMode(.tail)
                .padding(.horizontal, 10).padding(.vertical, 6)
                .background(Color(white: 0.125).opacity(0.9), in: RoundedRectangle(cornerRadius: 8))
                .frame(maxWidth: BtrxRc33.bearingWidthPt)
                .padding(.top, 8).padding(.horizontal, 56)
                .allowsHitTesting(false)
        }
    }
}

/// The BTRX status chip in the status row at the top of the map (Ken, Nov 16): "BTRX: Active"
/// (green), "BTRX: Active - No Drone Pod reports" (orange) or "BTRX: Inactive - <reason>" (orange). Hidden until BTRX is set up. Tap: the
/// Desk Pod view. Same as Android.
struct BtrxMapStatusChip: View {
    @ObservedObject var center: BtrxDeskPodCenter
    @ObservedObject private var ui = BtrxRc33Model.shared
    @State private var showDeskPod = false
    @State private var enableReports = false
    var body: some View {
        let conn = BtrxRc39Display.fromSnapshot(center.snapshot, reportsIgnored: ui.listen == .ignore)
        Group {
            if let status = BtrxReadiness.chip(existing: center.mapStatus, report: center.snapshot.readiness) {
                let text = BtrxRc39Display.chipText(deskConnected: conn.desk, droneConnected: conn.drone, reportsIgnored: conn.ignored, fallback: status.text)
                Button {
                    center.bearing.logDebug(BtrxRc33.chipTap(text))
                    if text == BtrxRc39Display.chipIgnoring { enableReports = true }
                    else { ui.statusSheet = true }
                } label: {
                    AppleOperationalStatusChipLabel(title: text, tone: status.active && !status.warning ? .normal : .caution)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(text)
            }
        }
        .alert(BtrxRc39Display.reportsIgnoredTitle, isPresented: $enableReports) {
            Button(BtrxRc39Display.enableReports) {
                if let log = ui.setListen(.scan) { center.bearing.logDebug(log) }
                center.resumePodScanningIfStopped()
            }
            Button(BtrxRc39Display.notNow, role: .cancel) {}
        } message: {
            Text(BtrxRc39Display.reportsIgnoredBody)
        }
        .sheet(isPresented: $ui.statusSheet) {
            BtrxStatusSheet(center: center) {
                ui.statusSheet = false
                center.openDeskPodScreenFromStatus()
                showDeskPod = true
            }
        }
        .sheet(isPresented: $showDeskPod) {
            DeskPodView(center: center, onDismiss: { showDeskPod = false })
        }
    }
}

/// "Focus this source" from the panel or the inspect card; the map zooms once per request.
struct BtrxFocusRequest: Identifiable, Equatable {
    let id = UUID()
    let source: BtrxBearingSource
}

struct BtrxBearingPanelRequest: Identifiable, Equatable {
    let id = UUID()
    let point: CGPoint
    let keys: [UInt64]
}
