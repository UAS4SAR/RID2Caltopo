import AVFoundation
import Combine
import CoreLocation
import CryptoKit
import Foundation
import R2CCore
import UIKit

private final class AppleRemoteControlPreference: @unchecked Sendable {
    private let defaults: UserDefaults
    init(_ defaults: UserDefaults) { self.defaults = defaults }
    var enabled: Bool { defaults.bool(forKey: "video.remoteControlEnabled") }
}

enum AppleTrackerCoordinationStatus: String, Sendable {
    case unconfigured = "Not configured"
    case unavailable = "Unavailable"
    case standalone = "Standalone"
    case connecting = "Connecting"
    case healthy = "Verified"
    case standby = "Standby"
    case degraded = "Degraded"
}

struct AppleVideoStreamViewRequest: Codable, Identifiable, Equatable, Sendable {
    let requestId: String
    let requesterEmail: String
    let streamSessionId: String
    let incidentName: String
    let droneDesignator: String
    let sourceWidth: Int?
    let sourceHeight: Int?
    let sourceFps: Double?
    let sourceBitrateBps: Int64?
    let sourceCodec: String?
    let expiresAt: String
    let consentRequired: Bool

    var id: String { requestId }
}

struct AppleRecordingDownloadRequest: Codable, Identifiable, Equatable, Sendable {
    let requestId: String
    let requesterEmail: String
    let streamSessionId: String
    let droneDesignator: String
    let uploadPath: String
    let expiresAt: String
    let consentRequired: Bool
    var id: String { requestId }
}

struct AppleVideoQualityChoice: Identifiable, Equatable, Sendable {
    let id: String
    let label: String
    let width: Int
    let height: Int
    let fps: Double
    let bitrateBps: Int64
    let capacity: String
}

/// One recording advertised by a peer tablet (recordings only; live streams are not linkable).
private struct ApplePeerVideoRecording: Equatable {
    let sessionId: String
    let droneDesignator: String
    let startedAt: Date
    let recordedAt: Date
}

private struct AppleManagedVideoStreamAdvertisement: Equatable, Sendable {
    let sessionId: String
    let droneDesignator: String
    let sourceWidth: Int
    let sourceHeight: Int
    let sourceFps: Double
    let sourceBitrateBps: Int64
    var sourceSizeBytes: Int64 = 0
    let sourceCodec: String
    let mediaKind: String
    let recordedAt: String?
    let durationMs: Int64
    let thumbnailRevision: String
    /// JPEG bytes kept off the wire until presence packaging (avoid large String on Main).
    let thumbnailJpegData: Data?

    func withThumbnail(revision: String, jpegData: Data) -> Self {
        .init(
            sessionId: sessionId,
            droneDesignator: droneDesignator,
            sourceWidth: sourceWidth,
            sourceHeight: sourceHeight,
            sourceFps: sourceFps,
            sourceBitrateBps: sourceBitrateBps,
            sourceSizeBytes: sourceSizeBytes,
            sourceCodec: sourceCodec,
            mediaKind: mediaKind,
            recordedAt: recordedAt,
            durationMs: durationMs,
            thumbnailRevision: revision,
            thumbnailJpegData: jpegData
        )
    }
}

/// Immutable presence snapshot built on Main, encoded off MainActor.
private struct AppleManagedVideoPresenceStreamSnapshot: Sendable {
    let sessionId: String
    let droneDesignator: String
    let sourceWidth: Int
    let sourceHeight: Int
    let sourceFps: Double
    let sourceBitrateBps: Int64
    let sourceSizeBytes: Int64
    let sourceCodec: String
    let mediaKind: String
    let recordedAt: String?
    let durationMs: Int64
    let thumbnailRevision: String
    let thumbnailJpegData: Data?
    let includeThumbnailJpeg: Bool
}

private struct AppleManagedVideoPresenceSnapshot: Sendable {
    let remoteControlEnabled: Bool
    let incidentName: String
    let deviceName: String
    let timeZone: String
    let streams: [AppleManagedVideoPresenceStreamSnapshot]
}

private struct AppleManagedVideoRecording: Equatable, Sendable {
    let sessionId: String
    let droneDesignator: String
    let url: URL
    let startedAt: Date
    let recordedAt: Date
    let durationMs: Int64
    let metadata: AppleRecordingMetadata?
    let sizeBytes: Int64
}

private struct AppleRecordingMetadata: Equatable, Sendable {
    let width: Int
    let height: Int
    let fps: Double
    let durationMs: Int64
    let bitrateBps: Int64
    let codec: String
    static func read(_ url: URL) async throws -> Self? {
        let asset = AVURLAsset(url: url)
        guard let track = try await asset.loadTracks(withMediaType: .video).first else {
            return nil
        }
        let size = try await track.load(.naturalSize)
        let transform = try await track.load(.preferredTransform)
        let displayed = size.applying(transform)
        let fps = Double(try await track.load(.nominalFrameRate))
        let duration = try await asset.load(.duration).seconds
        let bitrate = Double(try await track.load(.estimatedDataRate))
        let formats = try await track.load(.formatDescriptions)
        let subtype = formats.first.map { CMFormatDescriptionGetMediaSubType($0) } ?? 0
        let codec = subtype == kCMVideoCodecType_H264 ? "h264"
            : subtype == kCMVideoCodecType_HEVC ? "hevc" : ""
        guard displayed.width.isFinite, displayed.height.isFinite,
              abs(displayed.width) > 0, abs(displayed.height) > 0,
              duration.isFinite, duration > 0 else {
            return nil
        }
        return AppleRecordingMetadata(
            width: Int(abs(displayed.width).rounded()), height: Int(abs(displayed.height).rounded()),
            fps: fps.isFinite ? max(0, fps) : 0,
            durationMs: Int64(min(duration * 1000, Double(Int64.max / 2))),
            bitrateBps: bitrate.isFinite ? Int64(min(max(0, bitrate), 1_000_000_000)) : 0,
            codec: codec)
    }

}

@MainActor
private enum AppleManagedVideoRecordingCatalog {
    private struct Fingerprint: Hashable, Sendable {
        let url: URL
        let size: Int
        let modified: Date
    }
    private static var metadataCache: [Fingerprint: AppleRecordingMetadata] = [:]
    private static var pending: Set<Fingerprint> = []
    private static var retryAfter: [Fingerprint: Date] = [:]

    private static func metadata(for key: Fingerprint, now: Date) -> AppleRecordingMetadata? {
        if let value = metadataCache[key] { return value }
        guard pending.count < 2, !pending.contains(key),
              retryAfter[key].map({ $0 <= now }) ?? true else { return nil }
        pending.insert(key)
        Task {
            defer { pending.remove(key) }
            do {
                guard let loaded = try await AppleRecordingMetadata.read(key.url) else {
                    retryAfter[key] = Date().addingTimeInterval(30)
                    return
                }
                let unchanged = try await Task.detached(priority: .utility) {
                    let current = try key.url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
                    return current.fileSize == key.size && current.contentModificationDate == key.modified
                }.value
                guard unchanged else { return }
                metadataCache = metadataCache.filter { $0.key.url != key.url }
                metadataCache[key] = loaded
                retryAfter.removeValue(forKey: key)
                AppleLog.info("RecordingCatalog", "Read recording metadata file=\(key.url.lastPathComponent) sizeBytes=\(key.size)")
            } catch {
                retryAfter[key] = Date().addingTimeInterval(30)
                AppleLog.error("RecordingCatalog", "Unable to read recording metadata file=\(key.url.lastPathComponent): \(error.localizedDescription)")
            }
        }
        return nil
    }

    private static var cachedFiles: [AppleManagedVideoRecording] = []
    private static var scanTask: Task<Void, Never>?
    private static var lastScan = Date.distantPast
    static func snapshot(sessionStartedAt: Date, now: Date = Date()) -> [AppleManagedVideoRecording] {
        if scanTask == nil, now.timeIntervalSince(lastScan) >= 1 {
            lastScan = now
            scanTask = Task {
                let files = await Task.detached(priority: .utility) {
                    Self.scan(sessionStartedAt: sessionStartedAt, now: now)
                }.value
                cachedFiles = files
                scanTask = nil
            }
        }
        return cachedFiles.filter { $0.recordedAt >= sessionStartedAt }.map { recording in
            let key = Fingerprint(url: recording.url, size: Int(recording.sizeBytes), modified: recording.recordedAt)
            let details = metadata(for: key, now: now)
            return AppleManagedVideoRecording(sessionId: recording.sessionId, droneDesignator: recording.droneDesignator,
                url: recording.url, startedAt: recording.startedAt, recordedAt: recording.recordedAt,
                durationMs: details?.durationMs ?? recording.durationMs, metadata: details, sizeBytes: recording.sizeBytes)
        }
    }

    private nonisolated static func scan(sessionStartedAt: Date, now: Date) -> [AppleManagedVideoRecording] {
        guard (UserDefaults.standard.object(forKey: "video.captureStreams") as? Bool ?? true),
              let documents = try? FileManager.default.url(
                  for: .documentDirectory,
                  in: .userDomainMask,
                  appropriateFor: nil,
                  create: false
              )
        else { return [] }
        let root = documents.appendingPathComponent(
            "RID2Caltopo/FlightStorage",
            isDirectory: true
        )
        guard let enumerator = FileManager.default.enumerator(
            at: root,
            includingPropertiesForKeys: [
                .isRegularFileKey,
                .contentModificationDateKey,
                .fileSizeKey,
            ],
            options: [.skipsHiddenFiles]
        ) else { return [] }
        return enumerator.compactMap { element -> AppleManagedVideoRecording? in
            guard let url = element as? URL,
                  ["mp4", "fmp4"].contains(url.pathExtension.lowercased()),
                  let values = try? url.resourceValues(forKeys: [
                      .isRegularFileKey,
                      .contentModificationDateKey,
                      .fileSizeKey,
                  ]),
                  values.isRegularFile == true,
                  (values.fileSize ?? 0) > 0,
                  ManagedVideoRecordingIdentity.isCompletedRecordingPath(url.path),
                  let modified = values.contentModificationDate,
                  modified >= sessionStartedAt,
                  now.timeIntervalSince(modified) >= 3
            else { return nil }
            let metadata: AppleRecordingMetadata? = nil
            let designator = url.deletingLastPathComponent().lastPathComponent
            let startedAt = min(
                ManagedVideoRecordingIdentity.recordingStartedAt(forPath: url.path) ?? modified,
                modified
            )
            return AppleManagedVideoRecording(
                sessionId: ManagedVideoRecordingIdentity.sessionID(forPath: url.path),
                droneDesignator: designator.isEmpty ? "Recording" : designator,
                url: url,
                startedAt: startedAt,
                recordedAt: modified,
                durationMs: metadata?.durationMs ?? max(0, Int64(modified.timeIntervalSince(startedAt) * 1_000)),
                metadata: metadata,
                sizeBytes: Int64(values.fileSize ?? 0)
            )
        }
        .sorted { $0.recordedAt > $1.recordedAt }
        .prefix(20)
        .map { $0 }
    }

}

private struct AppleVideoPreflightOffer: Decodable {
    let requestId: String
    let sdp: String
    let iceServers: [AppleVideoICEServer]
}

private struct AppleVideoMediaOffer: Decodable {
    let requestId: String
    let streamSessionId: String
    let requesterEmail: String?
    let routeKind: String?
    let selectedWidth: Int?
    let selectedHeight: Int?
    let selectedFps: Double?
    let selectedBitrateBps: Int64?
    let sdp: String
    let iceServers: [AppleVideoICEServer]
}

private struct AppleApprovedVideoStream {
    let request: AppleVideoStreamViewRequest
    let quality: AppleVideoQualityChoice
}

@MainActor
private final class AppleBackgroundTransferLease {
    private var identifier = UIBackgroundTaskIdentifier.invalid

    init(name: String) {
        identifier = UIApplication.shared.beginBackgroundTask(withName: name) { [weak self] in
            Task { @MainActor [weak self] in self?.end() }
        }
    }

    func end() {
        guard identifier != .invalid else { return }
        UIApplication.shared.endBackgroundTask(identifier)
        identifier = .invalid
    }
}

struct ApplePreparedOrganizationSnapshot: Sendable {
    let bytes: Data
    let isCurrent: @MainActor @Sendable () -> Bool
}

@MainActor
enum AppleManagedOrganizationConfig {
    nonisolated static let versionDefaultsKey = "org.managedConfigVersionMs"

    /// Version label recorded with each applied organization configuration.
    nonisolated static var currentAppVersion: String {
        ManagedConfigurationRefreshPolicy.appVersionLabel(
            shortVersion: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "",
            build: Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "0")
    }

    /// True when the advertised or fetched version still has to be applied by this app version.
    nonisolated static func needsApply(version: Int64, defaults: UserDefaults) -> Bool {
        ManagedConfigurationRefreshPolicy.shouldApply(
            remoteVersion: version,
            localVersion: Int64(defaults.integer(forKey: versionDefaultsKey)),
            hasCredentials: true,
            readinessSchemaVersion: defaults.integer(forKey: "org.managedReadinessSchemaVersion"),
            appliedByAppVersion: defaults.string(forKey: ManagedConfigurationRefreshPolicy.appliedAppVersionDefaultsKey),
            currentAppVersion: currentAppVersion)
    }

    static func snapshot(
        caltopo: AppleCaltopoSettings,
        organization: AppleOrgConfigSettings,
        identities: AppleDroneConfirmationStore
    ) async throws -> ApplePreparedOrganizationSnapshot {
        guard !CredentialMutationGate.shared.isBusy else { throw CancellationError() }
        await AppleAircraftOrganizationAccess.prepareCachedState()
        guard !CredentialMutationGate.shared.isBusy, AppleAircraftOrganizationAccess.hasPreparedState else { throw CancellationError() }
        let sourceRevision = AppleAircraftOrganizationAccess.cachedStateRevision
        let credentialRevision = CredentialMutationGate.shared.revision
        let mappingRevision = identities.backupRevision
        let configuration = caltopo.configuration, teams = caltopo.teamsCredentialDraft
        let folder = organization.trackFolder
        let droneOwnership = organization.droneOwnership
        let templateSnapshot = organization.mutualAidTemplate
        let mappingSnapshot = identities.importedMappings
        let published = AppleAircraftOrganizationAccess.currentPreparedState
        let appVersion = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        let appBuild = Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "0") ?? 0
        let bytes = try await Task.detached(priority: .utility) {
            try ManagedOrganizationWireSnapshot.encode(teams: teams, trackFolder: folder,
                mutualAid: templateSnapshot, identities: mappingSnapshot, published: published,
                appVersion: appVersion, appBuild: appBuild, droneOwnership: droneOwnership)
        }.value
        try Task.checkCancellation()
        guard !CredentialMutationGate.shared.isBusy,
              credentialRevision == CredentialMutationGate.shared.revision,
              mappingRevision == identities.backupRevision,
              configuration == caltopo.configuration, teams == caltopo.teamsCredentialDraft, folder == organization.trackFolder,
              sourceRevision == AppleAircraftOrganizationAccess.cachedStateRevision else { throw CancellationError() }
        return ApplePreparedOrganizationSnapshot(bytes: bytes, isCurrent: {
            !CredentialMutationGate.shared.isBusy &&
                credentialRevision == CredentialMutationGate.shared.revision &&
                mappingRevision == identities.backupRevision && configuration == caltopo.configuration &&
                teams == caltopo.teamsCredentialDraft &&
                folder == organization.trackFolder && sourceRevision == AppleAircraftOrganizationAccess.cachedStateRevision
        })
    }

    // JSONSerialization supplies immutable Foundation values; never mutate this
    // input while a worker prepares the typed configuration.
    private struct SnapshotInput: @unchecked Sendable { let value: [String: Any] }
    private struct Prepared: Sendable {
        let credentials: [String: String]
        let mutualAid: MutualAidTemplateCredentials?
        let mappings: [OrgConfigRIDMapping]
        let aircraftSchema: Int
        let droneOwnership: String
    }

    nonisolated private static func prepare(_ input: SnapshotInput) throws -> Prepared {
        let snapshot = input.value
        guard (snapshot["configSchemaVersion"] as? NSNumber)?.intValue == 1,
              let orgEncoded = snapshot["organizationCaltopoEnc"] as? String,
              let orgData = try OrgConfigTokenCodec.decryptPayload(orgEncoded).data(using: .utf8),
              let credentials = try JSONSerialization.jsonObject(with: orgData) as? [String: Any],
              let droneSpecs = snapshot["droneSpecs"] as? [[String: Any]]
        else { throw OrgConfigInteropError.invalidBundle }
        let mutualAid: MutualAidTemplateCredentials?
        if let encoded = snapshot["mutualAidCaltopoEnc"] as? String, !encoded.isEmpty,
           let data = try OrgConfigTokenCodec.decryptPayload(encoded).data(using: .utf8),
           let value = try JSONSerialization.jsonObject(with: data) as? [String: Any] {
            mutualAid = .init(teamID: value["team_id"] as? String ?? "",
                credentialID: value["credential_id"] as? String ?? "",
                credentialSecret: value["credential_secret"] as? String ?? "",
                domainAndPort: value["domain_and_port"] as? String ?? "caltopo.com",
                sourceLabel: value["source_label"] as? String ?? "",
                targetFolderHint: value["target_folder_hint"] as? String ?? "MAI",
                connectKey: value["connect_key"] as? String ?? "")
        } else { mutualAid = nil }
        let mappings = droneSpecs.compactMap { value -> OrgConfigRIDMapping? in
            guard let remoteID = value["remoteId"] as? String, !remoteID.isEmpty else { return nil }
            return OrgConfigRIDMapping(remoteID: remoteID, mappedID: value["mappedId"] as? String ?? "",
                organization: value["org"] as? String ?? "", model: value["model"] as? String ?? "",
                owner: value["owner"] as? String ?? "", ownerName: value["ownerName"] as? String ?? "",
                ownerCallsign: value["ownerCallsign"] as? String ?? "",
                readiness: AircraftReadiness.decode(value["readiness"]))
        }
        // Reject conflicting imports before applying any settings or credentials.
        try AircraftMappingSnapshot(records: mappings.map {
            ["remoteID": $0.remoteID, "mappedID": $0.mappedID, "organization": $0.organization,
             "model": $0.model, "ownerName": $0.ownerName,
             "ownerCallsign": $0.ownerCallsign.isEmpty ? $0.owner : $0.ownerCallsign,
             "readiness": $0.readiness.jsonString]
        }).requireUnambiguous()
        var strings: [String: String] = [:]
        for key in ["team_id", "credential_id", "credential_secret", "domain_and_port", "connect_key", "track_folder"] {
            strings[key] = credentials[key] as? String ?? ""
        }
        return Prepared(credentials: strings, mutualAid: mutualAid, mappings: mappings,
                        aircraftSchema: (snapshot["aircraftSchemaVersion"] as? NSNumber)?.intValue ?? 0,
                        droneOwnership: snapshot["droneOwnership"] as? String ?? "all_detected")
    }

    static func apply(
        snapshot: [String: Any], versionMs: Int64,
        caltopo: AppleCaltopoSettings, organization: AppleOrgConfigSettings,
        identities: AppleDroneConfirmationStore, defaults: UserDefaults = .standard
    ) async throws {
        let requestedToken = organization.trackerAPIKey, requestedPrefix = organization.trackerURLPrefix
        try await CredentialMutationGate.shared.run {
                guard organization.trackerAPIKey == requestedToken, organization.trackerURLPrefix == requestedPrefix else { throw CancellationError() }

            guard versionMs > 0 else { throw OrgConfigInteropError.invalidBundle }
            let input = SnapshotInput(value: snapshot)
            let token = organization.trackerAPIKey, prefix = organization.trackerURLPrefix
            let revision = identities.backupRevision
            let prepared = try await Task.detached(priority: .utility) { try prepare(input) }.value
            try Task.checkCancellation()
            guard token == organization.trackerAPIKey, prefix == organization.trackerURLPrefix,
                  revision == identities.backupRevision else { throw CancellationError() }
            try await caltopo.applyManagedCredentials(prepared.credentials)
            guard token == organization.trackerAPIKey, prefix == organization.trackerURLPrefix else { throw CancellationError() }
            try await organization.applyManagedOrganization(
                organizationName: organization.organizationName,
                trackFolder: prepared.credentials["track_folder"]?.isEmpty == false
                    ? prepared.credentials["track_folder"]! : organization.trackFolder,
                mutualAidTemplate: prepared.mutualAid)
            guard token == organization.trackerAPIKey, prefix == organization.trackerURLPrefix,
                  revision == identities.backupRevision else { throw CancellationError() }
            try await identities.applyImportedMappings(prepared.mappings, managedDownload: true)
            guard token == organization.trackerAPIKey, prefix == organization.trackerURLPrefix else { throw CancellationError() }
            if snapshot["droneOwnership"] != nil {
                organization.receivePublishedDroneOwnership(prepared.droneOwnership)
            }
            defaults.set(versionMs, forKey: versionDefaultsKey)
            defaults.set(prepared.aircraftSchema, forKey: "org.managedReadinessSchemaVersion")
            defaults.set(currentAppVersion, forKey: ManagedConfigurationRefreshPolicy.appliedAppVersionDefaultsKey)
            AppleLog.info("OrgConfig", "Applied managed organization configuration \(versionMs)")
        }
    }

}

@MainActor
final class AppleTrackerCoordinator: ObservableObject {
    static let reenrollmentRequiredStatusDetail =
        "Tracker authorization rejected; re-enrollment required"

    nonisolated let events: AsyncStream<TrackerCoordinationEvent>
    private nonisolated let eventContinuation: AsyncStream<TrackerCoordinationEvent>.Continuation

    @Published private(set) var status: AppleTrackerCoordinationStatus = .unconfigured
    @Published private(set) var peers: [TrackerPeerZone] = []
    @Published private(set) var onlineIncidentPeer: Bool?
    private var peerPresenceRevision: UInt64 = 0
    private var peerPresenceScanTask: Task<Bool?, Never>?
    private var peerPresencePublishTask: Task<Void, Never>?
    @Published private(set) var statusDetail = "Tracker coordination not configured"
    @Published private(set) var helloAcknowledgedAtMilliseconds: Int64 = 0
    @Published private(set) var heartbeatAcknowledgedAtMilliseconds: Int64 = 0
    @Published private(set) var heartbeatSequenceAcknowledged: Int64 = 0
    @Published private(set) var trackerSilenceGeneration = 0
    @Published private(set) var recommendedAppVersionCode = 0
    @Published private(set) var reauthenticationRequiredGeneration = 0
    @Published private(set) var reauthenticationURL: URL?
    @Published private(set) var recommendedUpdateURL: URL?
    @Published private(set) var pendingVideoStreamRequest: AppleVideoStreamViewRequest?
    @Published private(set) var pendingRecordingDownloadRequest: AppleRecordingDownloadRequest?
    private let remoteMediaConsent = RemoteMediaConsent()
    private let remoteControlPreference: AppleRemoteControlPreference
    private var recordingUploadTasks: [String: Task<Void, Never>] = [:]
    private var recordingUploadGrants: [String: RemoteMediaConsent.Grant] = [:]
    private var approvedRecordingUploadsByRequestID: [String: AppleRecordingDownloadRequest] = [:]
    private var pendingVideoRequestExpiryTask: Task<Void, Never>?
    private var pendingRecordingRequestExpiryTask: Task<Void, Never>?
    @Published private(set) var videoPreflightRouteKind: String?
    @Published private(set) var videoPreflightEstimatedUplinkBps: Int64?
    @Published private(set) var videoPreflightFailure: String?
    @Published private(set) var selectedVideoQualityID: String?
    @Published private(set) var activeRemoteVideoConnectionCount = 0
    @Published private(set) var remoteVideoBytesSent: Int64 = 0
    @Published private(set) var remoteVideoEffectiveWidth = 0
    @Published private(set) var remoteVideoEffectiveHeight = 0
    @Published private(set) var remoteVideoEffectiveFPS = 0.0
    @Published private(set) var remoteVideoEffectiveBitrateBps: Int64 = 0
    @Published private(set) var remoteVideoMicrophoneEnabled = false
    @Published private(set) var remoteVideoMicrophoneError: String?
    @Published private(set) var remoteVideoAudioBytesSent: Int64 = 0
    @Published private(set) var remoteVideoAudioBytesReceived: Int64 = 0

    var videoQualityChoices: [AppleVideoQualityChoice] {
        guard let request = pendingVideoStreamRequest else { return [] }
        return ManagedVideoQualityPolicy.options(
            sourceWidth: request.sourceWidth ?? 0,
            sourceHeight: request.sourceHeight ?? 0,
            sourceFps: request.sourceFps ?? 0,
            sourceBitrateBps: request.sourceBitrateBps ?? 0,
            usableUplinkBps: videoPreflightEstimatedUplinkBps ?? 0
        ).map { option in
                let capacity = option.capacity.rawValue
                return AppleVideoQualityChoice(
                    id: option.id,
                    label: String(
                        format: "%@ • %d×%d • %.1f fps • est. %.1f Mbps • %@",
                        option.preset,
                        option.width,
                        option.height,
                        option.fps,
                        Double(option.estimatedBitrateBps) / 1_000_000,
                        capacity == "enough"
                            ? "enough bandwidth"
                            : capacity == "fallback"
                                ? "fallback — try lowest quality"
                                : capacity
                    ),
                    width: option.width,
                    height: option.height,
                    fps: option.fps,
                    bitrateBps: option.estimatedBitrateBps,
                    capacity: capacity
                )
            }
    }

    var selectedVideoQualityIsStartable: Bool {
        videoQualityChoices.contains {
            $0.id == selectedVideoQualityID && $0.capacity != "insufficient"
        }
    }

    var videoStreamRequestReadyForApproval: AppleVideoStreamViewRequest? {
        guard ManagedVideoQualityPolicy.shouldPresentApproval(
            routeKind: videoPreflightRouteKind,
            failure: videoPreflightFailure
        ) else {
            return nil
        }
        return pendingVideoStreamRequest
    }

    private var usePeers = false
    private var remoteControlledVideoRequests: [String: AppleVideoStreamViewRequest] = [:]
    private var standaloneR2CCoordinationEnabled = false
    private var trackerURLPrefix = ""
    private var trackerAPIKey = ""
    private let defaults: UserDefaults
    private var organizationSnapshotInFlight = false
    private var pendingOrganizationSnapshotRequests: [(id: String, connection: UUID, credentials: Int)] = []
    private var organizationConfigSnapshotProvider: (() async throws -> ApplePreparedOrganizationSnapshot)?
    private var organizationConfigApplyHandler: (([String: Any], Int64) async throws -> Void)?
    private var managedVideoThumbnailUpdatedHandler: ((String) -> Void)?
    private var mapID = ""
    private let zoneID: String
    private var zoneName: String
    private var client: TrackerCoordinationClient
    private var position = TrackerCoordinationPosition(latitude: nil, longitude: nil)
    weak var operatorLocationProvider: AppleLocationProvider?

    private var currentPosition: TrackerCoordinationPosition {
        let location = operatorLocationProvider?.lastLocation
        return TrackerCoordinationPosition(
            latitude: location?.coordinate.latitude,
            longitude: location?.coordinate.longitude,
            caltopoRTTMilliseconds: position.caltopoRTTMilliseconds
        )
    }
    private var protocolState: TrackerCoordinationProtocolState
    private var session: URLSession?
    private var socket: URLSessionWebSocketTask?
    private var socketDelegate: AppleTrackerWebSocketDelegate?
    private var generation = UUID()
    private var connected = false
    private var helloAcknowledged = false
    private var trackerKnownUnavailable = false
    private var reconnectPolicy = TrackerReconnectPolicy()
    private var receiveTask: Task<Void, Never>?
    private var receiveFailureTask: Task<Void, Never>?
    private var heartbeatTask: Task<Void, Never>?
    private var watchdogTask: Task<Void, Never>?
    private var trackerSilenceTask: Task<Void, Never>?
    private var reconnectTask: Task<Void, Never>?
    private var standbyTask: Task<Void, Never>?
    private var authorizationRecoveryTask: Task<Void, Never>?
    private var standaloneStandbyEligible = false
    private var coordinationAttemptStartedAtMilliseconds: Int64 = 0
    private var organizationConfigSyncInProgress = false
    private var standbyParkDelay: Duration = .seconds(30)
    private var observedSightings: [String: TrackerCoordinationSighting] = [:]
    private var firstSightingsSent: Set<String> = []
    private var seenVideoStreamRequestIDs: [String] = []
    private var pendingConfirmations: [String: TrackerCoordinationIdentity] = [:]
    private var pendingClaimReplacements: [String: TrackerCoordinationIdentity] = [:]
    /// Saves made before coordination starts, or while the current flight is still active.
    /// Flight end must clear these so a rediscovered aircraft cannot inherit the prior flight.
    private var rememberedConfirmations: [String: TrackerCoordinationIdentity] = [:]
    private var lastSightingSentAt: [String: Date] = [:]
    private let trafficSourceEpoch = UUID().uuidString
    private var trafficSequenceByKey: [String: Int64] = [:]
    private var lastTrafficSentAtByKey: [String: Date] = [:]
    private var trafficSendIntervalByKey: [String: TimeInterval] = [:]
    private var lastTrafficSentLogAtByKey: [String: Date] = [:]
    private var lastTrafficShadowLogAtByKey: [String: Date] = [:]
    private var trafficAltitudeCalibrationByRemoteID: [String: TrackerTrafficAltitudeCalibration] = [:]
    private var proximityAlertDistanceFeet: Double?
    private var fallbackTasks: [String: Task<Void, Never>] = [:]
    private var managedVideoIncidentName = ""
    private var managedVideoStreams: [AppleManagedVideoStreamAdvertisement] = []
    private var managedVideoSourcesBySessionID: [String: AppleVideoFrameSource] = [:]
    private var managedVideoIncidentScopeKey = ""
    private var managedVideoIncidentStartedAt = Date()
    private var managedVideoRecordingsBySessionID: [String: AppleManagedVideoRecording] = [:]
    /// Peer tablets' recording presence, keyed by deviceName. In-memory only; populated when a
    /// peer `video_stream_advertisement` is received. Small, bounded, never touches disk.
    private var peerManagedVideoRecordingsByDevice: [String: [ApplePeerVideoRecording]] = [:]
    private var lastOwnershipLogKey = ""
    private var lastManagedThumbnailLogAt = Date.distantPast
    private var managedVideoThumbnailTasks: [String: Task<Void, Never>] = [:]
    private var managedVideoThumbnailAttempts: [String: UUID] = [:]
    private var recordingThumbnailTaskIDs: Set<String> = []
    private var managedVideoThumbnailPreviewUntil = Date.distantPast
    private var managedVideoThumbnailPreviewTask: Task<Void, Never>?
    private var caltopoThumbnailRefreshTask: Task<Void, Never>?
    private var caltopoLiveTrackDesignators: Set<String> = []
    private var caltopoThumbnailRefreshGeneration = 0
    private var managedVideoRecordingSourceRequestIDs: Set<String> = []
    private var managedSessionIDBySourcePath: [String: String] = [:]
    private var lastVideoPreflightOfferByRequestID: [String: String] = [:]
    private var approvedVideoStreamRequests: [String: AppleApprovedVideoStream] = [:]
    private var mediaPeersByRequestID: [String: AppleManagedVideoMediaPeer] = [:]
    private var mediaOfferSDPByRequestID: [String: String] = [:]
    private var mediaAttemptIDByRequestID: [String: UUID] = [:]
    private var mediaSourcesByRequestID: [String: AppleVideoFrameSource] = [:]
    private var mediaRouteKindByRequestID: [String: String] = [:]
    private var sourceEndGraceTasks: [String: Task<Void, Never>] = [:]
    private var videoPreflightWatchdogTask: Task<Void, Never>?
    /// Last thumbnailRevision whose JPEG bytes were included in a presence send.
    private var lastSentThumbnailRevisionBySessionID: [String: String] = [:]
    private var presenceSendInFlight = false
    private var presenceSendDirty = false
    private var lastPresenceFingerprint = ""
    private var lastPresenceSentAt: TimeInterval = 0

    private final class PresenceSocketBox: @unchecked Sendable {
        let task: URLSessionWebSocketTask
        init(_ task: URLSessionWebSocketTask) { self.task = task }
    }
    private lazy var videoPreflightPeer = AppleManagedVideoPreflightPeer(
        answerSink: { [weak self] requestID, sdp in
            Task { @MainActor [weak self] in
                self?.sendVideoPreflightAnswer(requestID: requestID, sdp: sdp)
            }
        },
        resultSink: { [weak self] requestID, routeKind, estimatedUplinkBps in
            Task { @MainActor [weak self] in
                self?.recordVideoPreflightResult(
                    requestID: requestID,
                    routeKind: routeKind,
                    estimatedUplinkBps: estimatedUplinkBps
                )
            }
        },
        failureSink: { [weak self] requestID, reason in
            Task { @MainActor [weak self] in
                self?.recordVideoPreflightFailure(
                    requestID: requestID,
                    reason: reason
                )
            }
        }
    )

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        remoteControlPreference = AppleRemoteControlPreference(defaults)
        let pair = AsyncStream<TrackerCoordinationEvent>.makeStream(bufferingPolicy: .bufferingNewest(256))
        events = pair.stream
        eventContinuation = pair.continuation
        zoneID = AppleDeviceIdentity.installationID(defaults: defaults)
        zoneName = AppleDeviceIdentity.displayName
        client = Self.makeClient(mapID: "", zoneID: zoneID, zoneName: zoneName)
        protocolState = TrackerCoordinationProtocolState(localZoneID: zoneID)
        BtrxSearcherHub.zoneId = zoneID
        BtrxSearcherHub.sendDigest = { [weak self] payload in
            Task { @MainActor in
                guard let self, BtrxIncidentScope.hasIncidentMap(self.mapID), self.connected else { return }
                guard let data = try? JSONSerialization.data(withJSONObject: payload) else { return }
                self.send(data)
            }
        }
    }

    deinit {
        eventContinuation.finish()
    }

    func remoteVideoControlChanged() {
        refreshRemoteMediaConsent()
        sendManagedVideoPresence()
    }

    private func refreshRemoteMediaConsent() {
        remoteMediaConsent.update(enabled: remoteControlPreference.enabled)
    }

    private func receiveConsent(key: String, resource: String, requiresConsent: Bool) -> RemoteMediaConsent.Grant {
        refreshRemoteMediaConsent()
        return remoteMediaConsent.receive(key: key, resource: resource, serverRequiresConsent: requiresConsent)
    }

    private func watchAutomaticVideoGrant(_ grant: RemoteMediaConsent.Grant, requestID: String) {
        guard grant.automatic, grant.isAllowed else { return }
        grant.onRevocation { [weak self] in
            Task { @MainActor [weak self] in
                guard let self,
                      self.remoteMediaConsent.find(key: grant.key, resource: grant.resource) === grant
                else { return }
                self.remoteControlledVideoRequests.removeValue(forKey: requestID)
                self.terminateRemoteVideoRequest(requestID: requestID, reason: "consent_withdrawn")
            }
        }
    }

    var coordinationRequired: Bool {
        usePeers && !trackerURLPrefix.isEmpty && !trackerAPIKey.isEmpty
            && !mapID.isEmpty
    }

    var localZoneID: String { zoneID }

    var hasOperationalActivityPreventingIncidentDisconnect: Bool {
        let videoOrTransferActive = pendingVideoStreamRequest != nil ||
            pendingRecordingDownloadRequest != nil ||
            !approvedRecordingUploadsByRequestID.isEmpty ||
            hasLiveManagedVideoStream ||
            !mediaPeersByRequestID.isEmpty
        if videoOrTransferActive || hasTrackerAcknowledgementSilence {
            return videoOrTransferActive
        }
        return !pendingConfirmations.isEmpty || !observedSightings.isEmpty
    }

    var hasTrackerAcknowledgementSilence: Bool {
        guard coordinationRequired, status != .standby else { return false }
        let lastAcknowledgement = max(
            helloAcknowledgedAtMilliseconds,
            heartbeatAcknowledgedAtMilliseconds
        )
        let anchor = max(lastAcknowledgement, coordinationAttemptStartedAtMilliseconds)
        return anchor > 0 && Self.nowMilliseconds - anchor >= 60_000
    }

    func requireReauthentication(at url: URL) {
        reauthenticationURL = url
        reauthenticationRequiredGeneration &+= 1
        status = .unavailable
        statusDetail = "Tracker reauthentication required"
        stopTransport()
    }

    func configureOrganizationConfig(
        snapshotProvider: @escaping () async throws -> ApplePreparedOrganizationSnapshot,
        applyHandler: @escaping ([String: Any], Int64) async throws -> Void
    ) {
        organizationConfigSnapshotProvider = snapshotProvider
        organizationConfigApplyHandler = applyHandler
    }

    var activeRemoteVideoRequesterSummary: String {
        let emails = Set(mediaPeersByRequestID.keys.compactMap {
            approvedVideoStreamRequests[$0]?.request.requesterEmail
        }).sorted()
        return emails.isEmpty ? "Remote viewer" : emails.joined(separator: ", ")
    }

    var currentRemoteVideoRequesterEmail: String? {
        let activeRequestID = mediaPeersByRequestID.keys.sorted().first
        if let activeRequestID,
           let email = approvedVideoStreamRequests[activeRequestID]?
            .request.requesterEmail {
            return email
        }
        return approvedVideoStreamRequests.values
            .map(\.request)
            .sorted { $0.requestId < $1.requestId }
            .first?.requesterEmail
    }

    func activeRemoteVideoRequesterEmail(forStreamDesignator designator: String) -> String? {
        let normalizedDesignator = designator
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
        guard !normalizedDesignator.isEmpty else { return nil }
        return mediaPeersByRequestID.keys
            .sorted()
            .compactMap { approvedVideoStreamRequests[$0]?.request }
            .first { request in
                request.droneDesignator
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                    .lowercased() == normalizedDesignator
            }?
            .requesterEmail
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    var activeRemoteVideoRouteSummary: String {
        let routes = Set(mediaPeersByRequestID.keys.compactMap {
            mediaRouteKindByRequestID[$0]
        })
        if routes.count == 1, let route = routes.first {
            return route == "direct" ? "Direct" : "Routed"
        }
        return routes.isEmpty ? "Negotiating" : "Mixed routes"
    }

    var localDeviceStatusLines: [String] {
        var lines = [statusDetail]
        if coordinationRequired && status != .unavailable {
            lines.append(
                helloAcknowledgedAtMilliseconds > 0
                    ? "Hello ack \(Self.elapsedText(since: helloAcknowledgedAtMilliseconds)) ago"
                    : "Hello ack waiting"
            )
            lines.append(
                heartbeatAcknowledgedAtMilliseconds > 0
                    ? "Heartbeat ack \(Self.elapsedText(since: heartbeatAcknowledgedAtMilliseconds)) ago (seq \(heartbeatSequenceAcknowledged))"
                    : "Heartbeat ack waiting"
            )
        }
        lines.append(peers.isEmpty ? "Peers: none" : "Peers: \(peers.count)")
        return lines
    }

    func configure(
        usePeers: Bool,
        standaloneR2CCoordinationEnabled: Bool,
        trackerURLPrefix: String,
        trackerAPIKey: String,
        mapID: String,
        forceReconnect: Bool = false
    ) {
        let normalizedURL = trackerURLPrefix.trimmingCharacters(in: .whitespacesAndNewlines)
        let normalizedKey = trackerAPIKey.trimmingCharacters(in: .whitespacesAndNewlines)
        let normalizedMapID = mapID.trimmingCharacters(in: .whitespacesAndNewlines)
        let operatingScopeChanged = self.mapID != normalizedMapID || self.trackerURLPrefix != normalizedURL || self.trackerAPIKey != normalizedKey
        AppleAircraftOrganizationAccess.operatingIncidentID = normalizedMapID
        AppleAircraftOrganizationAccess.operatingAssignment.setScope(organization: normalizedURL, incident: normalizedMapID)
        let trackerConfigurationChanged = self.trackerURLPrefix != normalizedURL
            || self.trackerAPIKey != normalizedKey
        let previouslyConfigured = !self.trackerURLPrefix.isEmpty && !self.trackerAPIKey.isEmpty
        let unchanged = self.usePeers == usePeers
            && self.standaloneR2CCoordinationEnabled == standaloneR2CCoordinationEnabled
            && self.trackerURLPrefix == normalizedURL
            && self.trackerAPIKey == normalizedKey
            && self.mapID == normalizedMapID
        guard !unchanged || forceReconnect else { return }
        stopTransport()
        self.usePeers = usePeers
        self.standaloneR2CCoordinationEnabled = standaloneR2CCoordinationEnabled
        self.trackerURLPrefix = normalizedURL
        if self.trackerAPIKey != normalizedKey { AppleAircraftOrganizationAccess.operatingAssignment.end() }
        self.trackerAPIKey = normalizedKey
        self.mapID = normalizedMapID
        if operatingScopeChanged { NotificationCenter.default.post(name: Notification.Name("operatingProfileScopeChanged"), object: nil) }
        standaloneStandbyEligible = normalizedMapID.isEmpty
            && standaloneR2CCoordinationEnabled
        if (trackerConfigurationChanged || forceReconnect)
            && !normalizedURL.isEmpty && !normalizedKey.isEmpty {
            trackerKnownUnavailable = false
        } else if previouslyConfigured && (normalizedURL.isEmpty || normalizedKey.isEmpty) {
            trackerKnownUnavailable = true
        }
        client = Self.makeClient(mapID: normalizedMapID, zoneID: zoneID, zoneName: zoneName)
        reauthenticationURL = nil
        protocolState = TrackerCoordinationProtocolState(localZoneID: zoneID)
        resetAcknowledgements()
        observedSightings.removeAll()
        pendingConfirmations.removeAll()
        fallbackTasks.values.forEach { $0.cancel() }
        fallbackTasks.removeAll()
        replayRememberedConfirmations()

        guard usePeers else {
            status = .standalone
            statusDetail = "Peer coordination disabled by configuration"
            return
        }
        guard !normalizedMapID.isEmpty else {
            status = .standalone
            statusDetail = "Standalone flights stay independent"
            return
        }
        guard coordinationRequired else {
            if trackerKnownUnavailable || normalizedURL.isEmpty || normalizedKey.isEmpty {
                status = .unavailable
                statusDetail = trackerKnownUnavailable
                    ? "Tracker unavailable"
                    : "Tracker unavailable: URL or API key missing"
            } else {
                status = .unconfigured
                statusDetail = missingConfigurationDescription
            }
            return
        }
        if normalizedMapID.isEmpty {
            statusDetail = "Connecting to tracker without an active CalTopo map"
        }
        if forceReconnect {
            AppleLog.info("TrackerPeer", "Reconnecting tracker after credential refresh")
        }
        coordinationAttemptStartedAtMilliseconds = Self.nowMilliseconds
        startTrackerSilenceWatchdog()
        connect()
    }

    private func startTrackerSilenceWatchdog() {
        trackerSilenceTask?.cancel()
        trackerSilenceTask = Task { @MainActor [weak self] in
            while let self, !Task.isCancelled, self.coordinationRequired {
                try? await Task.sleep(for: .seconds(5))
                guard !Task.isCancelled else { return }
                if self.hasTrackerAcknowledgementSilence {
                    self.trackerSilenceGeneration &+= 1
                    try? await Task.sleep(for: .seconds(15))
                }
            }
        }
    }

    func updatePosition(_ location: CLLocation?) {
        let hadLocation = position.latitude != nil
        position = TrackerCoordinationPosition(
            latitude: location?.coordinate.latitude,
            longitude: location?.coordinate.longitude,
            caltopoRTTMilliseconds: position.caltopoRTTMilliseconds
        )
        if location == nil, hadLocation, connected {
            let sequence = protocolState.nextHeartbeatSequence(sentAtMilliseconds: Self.nowMilliseconds)
            if let data = try? TrackerCoordinationWire.heartbeat(client: client, position: currentPosition, sequence: sequence) {
                send(data)
            }
        }
    }

    func updateCaltopoRTT(milliseconds: Int64?) {
        guard let milliseconds, milliseconds >= 0 else { return }
        position = TrackerCoordinationPosition(
            latitude: position.latitude,
            longitude: position.longitude,
            caltopoRTTMilliseconds: milliseconds
        )
    }

    func updateProximityAlertDistanceFeet(_ value: Double) {
        proximityAlertDistanceFeet = value.isFinite && value > 0 ? value : nil
    }

    func beginPeerTrafficAltitudeCalibration(remoteID: String, flightEpoch: String) {
        trafficAltitudeCalibrationByRemoteID[remoteID] = TrackerTrafficAltitudeCalibration(
            flightEpoch: flightEpoch,
            state: "pending"
        )
    }

    func finishPeerTrafficAltitudeCalibration(
        remoteID: String,
        flightEpoch: String,
        calibration: TrackerTrafficAltitudeCalibration?
    ) {
        guard trafficAltitudeCalibrationByRemoteID[remoteID]?.flightEpoch == flightEpoch else { return }
        trafficAltitudeCalibrationByRemoteID[remoteID] = calibration
            ?? TrackerTrafficAltitudeCalibration(flightEpoch: flightEpoch, state: "unavailable")
    }

    func observe(track: RidAircraftTrack, identity: RidAircraftIdentity?) {
        guard coordinationRequired else { return }
        let resolved = identity.map(Self.trackerIdentity) ?? TrackerCoordinationIdentity(
            remoteID: track.aircraftID,
            mappedID: track.aircraftID,
            organization: "",
            model: "",
            ownerName: ""
        )
        let position = currentPosition
        let range: Double?
        if let latitude = position.latitude, let longitude = position.longitude {
            range = RidGeometry.relativePosition(
                fromLatitude: latitude, longitude: longitude,
                toLatitude: track.lastObservation.latitude,
                longitude: track.lastObservation.longitude
            )?.distanceMeters
        } else {
            range = nil
        }
        let sighting = TrackerCoordinationSighting(
            identity: resolved,
            droneTimestampMilliseconds: Int64(track.lastObservation.receivedAt.timeIntervalSince1970 * 1_000),
            latitude: track.lastObservation.latitude,
            longitude: track.lastObservation.longitude,
            altitudeMeters: track.lastObservation.altitudeMeters,
            distanceFromZoneMeters: range,
            headingDegrees: track.lastObservation.headingDegrees,
            groundSpeedKnots: track.lastObservation.speedMetersPerSecond.map { $0 * 1.943_844 }
        )
        let isFirst = observedSightings[track.aircraftID] == nil
        observedSightings[track.aircraftID] = sighting
        sendTrafficPositionIfEligible(sighting, source: "rid")
        if isFirst {
            if seedRememberedConfirmation(remoteID: track.aircraftID) {
                flushPendingConfirmations()
            }
            wakeForCoordinationActivity(reason: "first sighting")
            scheduleFallbackOwnership(remoteID: track.aircraftID)
            sendFirstSightingIfNeeded(remoteID: track.aircraftID)
        } else {
            sendSightingIfEligible(sighting)
        }
    }

    func confirm(_ identity: RidAircraftIdentity, replacing: TrackerCoordinationIdentity? = nil) {
        let trackerIdentity = Self.trackerIdentity(identity)
        let holder = SaveConfirmationSend.holder(
            explicit: replacing,
            ownerZoneID: protocolState.ownerZoneID(remoteID: identity.remoteID),
            localZoneID: zoneID,
            remoteID: identity.remoteID)
        if let pending = pendingConfirmations[identity.remoteID],
           pending.ownerName == trackerIdentity.ownerName,
           pending.mappedID == trackerIdentity.mappedID,
           pending.organization == trackerIdentity.organization,
           pending.model == trackerIdentity.model {
            if pendingClaimReplacements[identity.remoteID] == nil, let holder {
                pendingClaimReplacements[identity.remoteID] = holder
            }
            return
        }
        rememberedConfirmations[identity.remoteID] = trackerIdentity
        pendingConfirmations[identity.remoteID] = trackerIdentity
        pendingClaimReplacements[identity.remoteID] = holder
        claimedRemoteIDs.insert(identity.remoteID)
        ownershipContextChanged?(identity.remoteID)
        if !coordinationRequired, let event = protocolState.confirmLocally(remoteID: identity.remoteID) {
            publish(event)
        }
        guard coordinationRequired else {
            AppleLog.info(
                "TrackerPeer",
                "Queued confirmation until coordination starts remoteId=\(identity.remoteID)"
            )
            return
        }
        wakeForCoordinationActivity(reason: "drone confirmation")
        flushPendingConfirmations()
    }

    private func replayRememberedConfirmations() {
        guard coordinationRequired, !rememberedConfirmations.isEmpty else { return }
        for remoteID in rememberedConfirmations.keys.sorted() {
            seedRememberedConfirmation(remoteID: remoteID)
        }
        flushPendingConfirmations()
    }

    /// Reopens an unacknowledged Save so it is sent again. Returns false when the
    /// claim is already verified for this owner session, or ownership has moved
    /// away, so a later RID fix cannot put it back into `pendingConfirmations`.
    @discardableResult
    private func seedRememberedConfirmation(remoteID: String) -> Bool {
        guard let identity = rememberedConfirmations[remoteID] else { return false }
        switch RememberedConfirmationReplay.decide(
            alertEligible: protocolState.isLocalAlertEligible(remoteID: remoteID),
            ownerZoneID: protocolState.ownerZoneID(remoteID: remoteID),
            localZoneID: zoneID,
            claimOutcome: claimOutcomes[remoteID] ?? ""
        ) {
        case .alreadyVerified, .ownershipLost:
            return false
        case .resend:
            pendingConfirmations[remoteID] = identity
            if !coordinationRequired, let event = protocolState.confirmLocally(remoteID: remoteID) {
                publish(event)
            }
            AppleLog.info("TrackerPeer", "Replayed stored confirmation remoteId=\(remoteID)")
            return true
        }
    }

    /// Configuration resets transport state. Reapply only approvals that the
    /// app's current-flight lifecycle still considers valid, never saved history.
    func restoreCurrentFlightConfirmations(_ identities: [RidAircraftIdentity]) {
        guard coordinationRequired else { return }
        for identity in identities where !protocolState.isConfirmedLocally(remoteID: identity.remoteID) {
            confirm(identity)
            AppleLog.info("TrackerPeer", "Restored current-flight confirmation remoteId=\(identity.remoteID)")
        }
    }

    func droneLost(remoteID: String) {
        observedSightings.removeValue(forKey: remoteID)
        firstSightingsSent.remove(remoteID)
        pendingConfirmations.removeValue(forKey: remoteID)
        pendingClaimReplacements.removeValue(forKey: remoteID)
        // Prior-flight Save must not auto-confirm the next rediscovery.
        let forgotRemembered = rememberedConfirmations.removeValue(forKey: remoteID) != nil
        protocolState.clearLocalConfirmation(remoteID: remoteID)
        if forgotRemembered {
            AppleLog.info(
                "TrackerPeer",
                "Cleared remembered confirmation at flight end remoteId=\(remoteID)"
            )
        }
        lastSightingSentAt.removeValue(forKey: remoteID)
        trafficAltitudeCalibrationByRemoteID.removeValue(forKey: remoteID)
        trafficSequenceByKey = trafficSequenceByKey.filter { !$0.key.hasSuffix("|\(remoteID)") }
        lastTrafficSentAtByKey = lastTrafficSentAtByKey.filter { !$0.key.hasSuffix("|\(remoteID)") }
        trafficSendIntervalByKey = trafficSendIntervalByKey.filter { !$0.key.hasSuffix("|\(remoteID)") }
        lastTrafficSentLogAtByKey = lastTrafficSentLogAtByKey.filter { !$0.key.hasSuffix("|\(remoteID)") }
        fallbackTasks.removeValue(forKey: remoteID)?.cancel()
        scheduleStandbyIfEligible()
        guard coordinationRequired,
              let data = try? TrackerCoordinationWire.droneLost(client: client, remoteID: remoteID)
        else { return }
        send(data)
    }

    private var hasLiveManagedVideoStream: Bool {
        managedVideoStreams.contains { $0.mediaKind == "live" }
    }

    private var canEnterStandaloneStandby: Bool {
        let activeTrackerInteractions = (pendingVideoStreamRequest == nil ? 0 : 1)
            + (pendingRecordingDownloadRequest == nil ? 0 : 1)
            + remoteControlledVideoRequests.count
            + approvedVideoStreamRequests.count
            + approvedRecordingUploadsByRequestID.count
        return TrackerStandbyPolicy.isEligible(
            standalone: standaloneStandbyEligible,
            connected: connected,
            helloAcknowledged: helloAcknowledged,
            configurationSyncInProgress: organizationConfigSyncInProgress,
            activeSightings: observedSightings.count,
            pendingConfirmations: pendingConfirmations.count,
            hasLiveVideo: hasLiveManagedVideoStream,
            activeMediaConnections: mediaPeersByRequestID.count,
            activeTrackerInteractions: activeTrackerInteractions,
            btrxRelayHold: BtrxIncidentScope.hasIncidentMap(mapID) && (TrackerCoordinationWire.btrxActive || peers.contains(where: { $0.btrxActive && $0.online }))
        )
    }

    private func scheduleStandbyIfEligible() {
        guard canEnterStandaloneStandby else {
            standbyTask?.cancel()
            standbyTask = nil
            return
        }
        guard standbyTask == nil else { return }
        let delay = standbyParkDelay
        standbyTask = Task { @MainActor [weak self] in
            try? await Task.sleep(for: delay)
            guard !Task.isCancelled, let self, self.canEnterStandaloneStandby else { return }
            self.sendStandaloneStandbyNotice()
            try? await Task.sleep(for: .milliseconds(150))
            guard !Task.isCancelled, self.canEnterStandaloneStandby else { return }
            self.standbyTask = nil
            self.stopSocketOnly()
            self.peers = []
            self.status = .standby
            self.statusDetail = "Tracker standby"
            AppleLog.info("TrackerPeer", "Standalone tracker websocket entered standby")
        }
    }

    private func sendStandaloneStandbyNotice() {
        let payload: [String: Any] = [
            "type": "idle",
            "mapId": mapID,
            "zoneId": zoneID,
            "guid": zoneID,
            "reason": "standalone_standby",
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: payload) else { return }
        send(data)
    }

    private func wakeForCoordinationActivity(reason: String) {
        guard status == .standby else {
            standbyTask?.cancel()
            standbyTask = nil
            return
        }
        standbyTask?.cancel()
        standbyTask = nil
        AppleLog.info("TrackerPeer", "Waking tracker websocket for \(reason)")
        connect()
    }

    func publicationAllowed(remoteID: String) -> Bool {
        !coordinationRequired || protocolState.isLocalAlertEligible(remoteID: remoteID)
    }

    private var claimOutcomes: [String: String] = [:]
    private var claimOutcomeFlightStartedAtMs: [String: Int64] = [:]
    private var flightStartedAtMs: [String: Int64] = [:]
    private var claimedRemoteIDs: Set<String> = []

    /// A new flight start drops a claim that belonged to an earlier flight of this aircraft.
    func noteFlightStart(remoteID: String, startedAtMs: Int64) {
        let id = remoteID.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !id.isEmpty, startedAtMs > 0 else { return }
        flightStartedAtMs[id] = startedAtMs
        let tagged = claimOutcomeFlightStartedAtMs[id] ?? 0
        if claimOutcomes[id] != nil,
           !FlightOwnershipContext.claimApplies(storedFlightStartedAtMs: tagged, flightStartedAtMs: startedAtMs) {
            claimOutcomes.removeValue(forKey: id)
            claimOutcomeFlightStartedAtMs.removeValue(forKey: id)
            ownershipContextChanged?(id)
        }
    }

    func claimPending(remoteID: String) -> Bool {
        coordinationRequired && pendingConfirmations[remoteID] != nil
    }

    func ownershipClaimState(remoteID: String) -> String {
        let outcome = applicableClaimOutcome(remoteID)
        if claimPending(remoteID: remoteID) {
            if let outcome, ["rejected", "conflict", "expired"].contains(outcome) { return outcome }
            return FlightOwnershipContext.pending
        }
        if let outcome { return outcome }
        if isLocalOwner(remoteID: remoteID), protocolState.isConfirmedLocally(remoteID: remoteID) { return FlightOwnershipContext.verified }
        return FlightOwnershipContext.none
    }

    private func applicableClaimOutcome(_ remoteID: String) -> String? {
        guard let outcome = claimOutcomes[remoteID] else { return nil }
        let tagged = claimOutcomeFlightStartedAtMs[remoteID] ?? 0
        guard let current = flightStartedAtMs[remoteID] else { return outcome }
        guard FlightOwnershipContext.claimApplies(storedFlightStartedAtMs: tagged, flightStartedAtMs: current) else { return nil }
        return outcome
    }

    private func rememberClaimOutcome(remoteID: String, _ outcome: String) {
        let trimmed = remoteID.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        if outcome == FlightOwnershipContext.verified {
            claimOutcomes.removeValue(forKey: trimmed)
            claimOutcomeFlightStartedAtMs.removeValue(forKey: trimmed)
        } else {
            claimOutcomes[trimmed] = outcome
            claimOutcomeFlightStartedAtMs[trimmed] = flightStartedAtMs[trimmed] ?? 0
        }
        ownershipContextChanged?(trimmed)
    }

    var ownershipContextChanged: ((String) -> Void)?

    func isLocalAlertEligible(remoteID: String) -> Bool {
        coordinationRequired && protocolState.isLocalAlertEligible(remoteID: remoteID)
    }

    private func connect() {
        guard coordinationRequired,
              let url = try? TrackerCoordinationEndpoint.webSocketURL(from: trackerURLPrefix)
        else { return }
        stopSocketOnly()
        status = .connecting
        statusDetail = "Connecting to tracker"
        connected = false
        helloAcknowledged = false
        generation = UUID()
        let currentGeneration = generation
        let delegate = AppleTrackerWebSocketDelegate(
            onOpen: { [weak self] in
                Task { @MainActor [weak self] in self?.socketOpened(generation: currentGeneration) }
            },
            onClose: { [weak self] code, reason in
                Task { @MainActor [weak self] in
                    self?.socketClosed(generation: currentGeneration, detail: "Closed \(code): \(reason)")
                }
            },
            onFailure: { [weak self] responseCode, detail in
                Task { @MainActor [weak self] in
                    self?.socketFailed(
                        generation: currentGeneration,
                        responseCode: responseCode,
                        detail: detail
                    )
                }
            }
        )
        socketDelegate = delegate
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = 20
        let session = URLSession(configuration: configuration, delegate: delegate, delegateQueue: nil)
        self.session = session
        var request = URLRequest(url: url)
        request.timeoutInterval = 20
        request.setValue("RID2Caltopo/coordination", forHTTPHeaderField: "User-Agent")
        request.setValue(trackerAPIKey, forHTTPHeaderField: "X-SAR-Token")
        request.setValue(
            String(TrackerCoordinationClient.trackerFunctionalityRelease),
            forHTTPHeaderField: "X-R2C-Functionality-Release"
        )
        let socket = session.webSocketTask(with: request)
        self.socket = socket
        socket.resume()
        // Queue the first receive immediately. Tracker can accept, send a
        // reauthentication challenge, and close before URLSession delivers
        // didOpen; waiting for didOpen loses that device-specific challenge.
        startReceiveLoop(socket: socket, generation: currentGeneration)
    }

    private func startReceiveLoop(
        socket: URLSessionWebSocketTask,
        generation currentGeneration: UUID
    ) {
        receiveTask?.cancel()
        receiveTask = Task { [weak self, weak socket] in
            guard let socket else { return }
            do {
                while !Task.isCancelled {
                    let message = try await socket.receive()
                    guard let self else { return }
                    self.received(message, generation: currentGeneration)
                }
            } catch is CancellationError {
                return
            } catch {
                guard let self else { return }
                self.receiveFailed(error, generation: currentGeneration)
            }
        }
    }

    private func receiveFailed(_ error: Error, generation currentGeneration: UUID) {
        guard currentGeneration == generation, coordinationRequired else { return }
        let detail = "Receive failed: \(Self.errorDescription(error))"
        status = .degraded
        statusDetail = detail
        AppleLog.error("TrackerPeer", "\(detail); awaiting WebSocket close reason")
        receiveFailureTask?.cancel()
        receiveFailureTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(750))
            guard !Task.isCancelled, let self, currentGeneration == self.generation else { return }
            self.receiveFailureTask = nil
            self.socketClosed(generation: currentGeneration, detail: detail)
        }
    }

    private func socketOpened(generation: UUID) {
        guard generation == self.generation, socket != nil else { return }
        connected = true
        lastTrafficSentAtByKey.removeAll()
        trafficSendIntervalByKey.removeAll()
        lastTrafficSentLogAtByKey.removeAll()
        lastTrafficShadowLogAtByKey.removeAll()
        let now = Self.nowMilliseconds
        protocolState.transportOpened(helloSentAtMilliseconds: now)
        reconnectPolicy.onTransportOpened(legacyImmediateAckRetry: legacyImmediateAckRetryEnabled())
        firstSightingsSent.removeAll()
        status = .connecting
        statusDetail = "Waiting for tracker hello"
        if let hello = try? TrackerCoordinationWire.hello(client: client, position: currentPosition) {
            send(hello)
        }
        replayFirstSightings()
        flushPendingConfirmations()
        // New transport may not have prior JPEG bodies; force include on next presence.
        lastSentThumbnailRevisionBySessionID.removeAll(keepingCapacity: true)
        sendManagedVideoPresence()
        startLivenessTasks(generation: generation)
        AppleLog.info("TrackerPeer", "WebSocket opened mapId='\(mapID)' zoneId='\(zoneID)'")
    }

    private func received(_ message: URLSessionWebSocketTask.Message, generation: UUID) {
        guard generation == self.generation else { return }
        let data: Data
        switch message {
        case let .data(value): data = value
        case let .string(value): data = Data(value.utf8)
        @unknown default: return
        }
        if let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
           let type = object["type"] as? String {
            if type == "hello_ack" {
                if let canonicalName = (object["canonicalDeviceName"] as? String)?
                    .trimmingCharacters(in: .whitespacesAndNewlines), !canonicalName.isEmpty {
                    AppleDeviceIdentity.applyManagedDisplayName(canonicalName)
                    zoneName = canonicalName
                    client = Self.makeClient(mapID: mapID, zoneID: zoneID, zoneName: zoneName)
                }
                let seconds = (object["standbyParkSec"] as? NSNumber)?.intValue
                    ?? (object["idleParkSec"] as? NSNumber)?.intValue
                    ?? 30
                standbyParkDelay = .seconds(
                    TrackerStandbyPolicy.normalizedDelaySeconds(seconds)
                )
            }
            if type == "reauthentication_required" {
                if let url = (object["reauthenticationUrl"] as? String)
                    .flatMap(URL.init(string:)) {
                    requireReauthentication(at: url)
                }
                return
            }
            if type == "upgrade_required" {
                status = .unavailable
                statusDetail = object["message"] as? String
                    ?? "Tracker requires a newer functionality release"
                stopTransport()
                return
            }
        }
        if handleOrganizationConfigMessage(data) || handleManagedVideoMessage(data) {
            return
        }
        if let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
           object["type"] as? String == "drone_claim_unavailable",
           let remoteID = object["remoteId"] as? String {
            rememberClaimOutcome(remoteID: remoteID, FlightOwnershipContext.rejected)
            return
        }
        if let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
           object["type"] as? String == "drone_claim_conflict",
           let claim = object["claim"] as? [String: Any],
           let remoteID = claim["remoteId"] as? String {
            pendingConfirmations.removeValue(forKey: remoteID)
            pendingClaimReplacements.removeValue(forKey: remoteID)
            rememberedConfirmations.removeValue(forKey: remoteID)
            protocolState.clearLocalConfirmation(remoteID: remoteID)
            rememberClaimOutcome(remoteID: remoteID, FlightOwnershipContext.conflict)
            publish(.droneClaimConflict(identity: TrackerCoordinationIdentity(
                remoteID: remoteID, mappedID: claim["mappedId"] as? String ?? "",
                organization: claim["org"] as? String ?? "", model: claim["model"] as? String ?? "",
                ownerName: claim["ownerName"] as? String ?? "",
                confirmedByGuid: claim["confirmedByGuid"] as? String ?? "",
                confirmedAtMs: (claim["confirmedAtMs"] as? NSNumber)?.int64Value ?? 0,
                confirmedByDeviceName: claim["confirmedByDeviceName"] as? String ?? "")))
            return
        }
        do {
            let events = try protocolState.handleIncoming(data, receivedAtMilliseconds: Self.nowMilliseconds)
            for event in events {
                switch event {
                case let .helloAcknowledged(recommendedAppVersionCode, updateURL):
                    helloAcknowledged = true
                    reconnectPolicy.onHelloAcknowledged()
                    helloAcknowledgedAtMilliseconds = Self.nowMilliseconds
                    self.recommendedAppVersionCode = max(0, recommendedAppVersionCode ?? 0)
                    self.recommendedUpdateURL = updateURL.flatMap {
                        URL(string: $0.trimmingCharacters(in: .whitespacesAndNewlines))
                    }
                    status = .healthy
                    statusDetail = "Tracker verified"
                    flushPendingConfirmations()
                    scheduleStandbyIfEligible()
                case let .heartbeatAcknowledged(sequence, _):
                    heartbeatAcknowledgedAtMilliseconds = Self.nowMilliseconds
                    heartbeatSequenceAcknowledged = sequence
                case let .peerBtrxLobDigest(fromZoneID, payload):
                    if BtrxIncidentScope.hasIncidentMap(mapID),
                       let obj = (try? JSONSerialization.jsonObject(with: payload)) as? [String: Any] {
                        BtrxSearcherHub.runtime?.relay.ingestPeer(obj, nowMs: Self.nowMilliseconds)
                    }
                    _ = fromZoneID
                case let .peersUpdated(updatedPeers):
                    peers = updatedPeers
                    BtrxSearcherHub.onlinePeerBtrxCount = updatedPeers.filter { $0.online && $0.btrxActive }.count
                    for peer in updatedPeers where !peer.btrxActive {
                        BtrxSearcherHub.runtime?.relay.dropPeer(peer.zoneID)
                    }
                    peerPresenceRevision &+= 1
                    let presenceRevision = peerPresenceRevision
                    onlineIncidentPeer = nil
                    peerPresenceScanTask?.cancel()
                    peerPresencePublishTask?.cancel()
                    let scan = Task.detached(priority: .utility) { () -> Bool? in
                        for peer in updatedPeers {
                            guard !Task.isCancelled else { return nil }
                            if peer.online { return true }
                        }
                        return false
                    }
                    peerPresenceScanTask = scan
                    peerPresencePublishTask = Task { [weak self] in
                        let anyOnline = await scan.value
                        guard !Task.isCancelled, let anyOnline, let self,
                              self.peerPresenceRevision == presenceRevision else { return }
                        self.onlineIncidentPeer = anyOnline
                    }
                case let .reconnectRequired(reason):
                    reconnect(reason: reason)
                default:
                    break
                }
                if case let .droneConfirmed(_, confirmedByZoneID, confirmedLocally) = event,
                   confirmedLocally,
                   confirmedByZoneID == zoneID {
                    if case let .droneConfirmed(identity, _, _) = event {
                        pendingConfirmations.removeValue(forKey: identity.remoteID)
                        pendingClaimReplacements.removeValue(forKey: identity.remoteID)
                        rememberClaimOutcome(remoteID: identity.remoteID, FlightOwnershipContext.verified)
                    }
                }
                if case let .ownerExpired(remoteID) = event, claimedRemoteIDs.contains(remoteID) {
                    claimedRemoteIDs.remove(remoteID)
                    rememberClaimOutcome(remoteID: remoteID, FlightOwnershipContext.expired)
                }
                publish(event)
                scheduleStandbyIfEligible()
            }
        } catch {
            AppleLog.error("TrackerPeer", "Invalid tracker message: \(error.localizedDescription)")
        }
    }

    private func handleOrganizationConfigMessage(_ data: Data) -> Bool {
        guard let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = object["type"] as? String else { return false }
        if type == "aircraft_readiness_changed" {
            Task { _ = await AppleAircraftOrganizationAccess.refresh(baseURL: AppleAircraftOrganizationAccess.scope) }
            return true
        }
        if type == "organization_config_snapshot_request" {
            let requestID = (object["requestId"] as? String ?? "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            guard !requestID.isEmpty, requestID.utf8.count <= 256, let provider = organizationConfigSnapshotProvider else {
                return true
            }
            guard !organizationSnapshotInFlight else {
                if pendingOrganizationSnapshotRequests.count < 16,
                   !pendingOrganizationSnapshotRequests.contains(where: { $0.id == requestID && $0.connection == generation }) {
                    pendingOrganizationSnapshotRequests.append((requestID, generation, CredentialMutationGate.shared.revision))
                } else { AppleLog.warning("OrgConfig", "Configuration snapshot queue full or duplicate request") }
                return true
            }
            organizationSnapshotInFlight = true
            let requestGeneration = generation
            let credentialRevision = CredentialMutationGate.shared.revision
            Task { @MainActor [weak self] in
                defer { self?.finishOrganizationSnapshot() }
                do {
                    let prepared = try await provider()
                    let snapshot = prepared.bytes
                    let text = try await Task.detached(priority: .utility) {
                        let response: [String: Any] = [
                            "type": "organization_config_snapshot_response", "requestId": requestID,
                            "config": try JSONSerialization.jsonObject(with: snapshot)]
                        return String(decoding: try JSONSerialization.data(withJSONObject: response, options: [.sortedKeys]), as: UTF8.self)
                    }.value
                    guard let self, requestGeneration == self.generation, prepared.isCurrent(),
                          !CredentialMutationGate.shared.isBusy,
                          credentialRevision == CredentialMutationGate.shared.revision else { return }
                    self.sendText(text)
                } catch {
                    AppleLog.error("OrgConfig", "Could not return current organization configuration: \(error.localizedDescription)")
                }
            }
            return true
        }
        if type == "organization_config_snapshot_ack" {
            if object["accepted"] as? Bool != true {
                AppleLog.warning("OrgConfig", "Tracker rejected organization configuration snapshot")
            }
            return true
        }
        if (type == "hello_ack" || type == "organization_config_changed"),
           let version = (object["organizationConfigVersionMs"] as? NSNumber)?.int64Value {
            if version == 0 {
                AppleLog.info("OrgConfig", "Tracker advertised no managed organization configuration (\(type))")
            } else if AppleManagedOrganizationConfig.needsApply(version: version, defaults: defaults) {
                organizationConfigSyncInProgress = true
                synchronizeOrganizationConfig(advertisedVersionMs: version)
            } else {
                AppleLog.info("OrgConfig", "Skipped organization configuration \(version) from \(type): already applied by \(AppleManagedOrganizationConfig.currentAppVersion)")
            }
        }
        if type == "organization_config_changed" { return true }
        return false
    }

    private func finishOrganizationSnapshot() {
        organizationSnapshotInFlight = false
        while !pendingOrganizationSnapshotRequests.isEmpty {
            let next = pendingOrganizationSnapshotRequests.removeFirst()
            guard next.connection == generation,
                  next.credentials == CredentialMutationGate.shared.revision,
                  !CredentialMutationGate.shared.isBusy else { continue }
            if let request = try? JSONSerialization.data(withJSONObject: [
                "type": "organization_config_snapshot_request", "requestId": next.id]) {
                _ = handleOrganizationConfigMessage(request)
            }
            break
        }
    }

    private struct ManagedReply: @unchecked Sendable {
        let version: Int64
        let snapshot: [String: Any] // Immutable JSON values, consumed only by worker preparation.
    }

    private func synchronizeOrganizationConfig(advertisedVersionMs: Int64) {
        guard let baseURL = URL(string: trackerURLPrefix),
              !trackerAPIKey.isEmpty,
              let applyHandler = organizationConfigApplyHandler else { return }
        let url = baseURL.appendingPathComponent("api/v1/organization-config/current")
        var request = URLRequest(url: url)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.timeoutInterval = 60
        request.setValue(trackerAPIKey, forHTTPHeaderField: "X-SAR-Token")
        request.setValue(
            String(TrackerCoordinationClient.trackerFunctionalityRelease),
            forHTTPHeaderField: "X-R2C-Functionality-Release"
        )
        let requestedToken = trackerAPIKey, requestedPrefix = trackerURLPrefix
        Task { @MainActor [weak self] in
            defer {
                self?.organizationConfigSyncInProgress = false
                self?.scheduleStandbyIfEligible()
            }
            do {
                let (data, response) = try await URLSession.shared.data(for: request)
                guard let http = response as? HTTPURLResponse,
                      (200 ..< 300).contains(http.statusCode),
                      !data.isEmpty else { throw URLError(.badServerResponse) }
                let decoded = try await Task.detached(priority: .utility) {
                    guard let root = try JSONSerialization.jsonObject(with: data) as? [String: Any],
                          let version = (root["versionMs"] as? NSNumber)?.int64Value,
                          let snapshot = root["config"] as? [String: Any] else { throw URLError(.badServerResponse) }
                    return ManagedReply(version: version, snapshot: snapshot)
                }.value
                guard self?.trackerAPIKey == requestedToken, self?.trackerURLPrefix == requestedPrefix else { return }
                let version = decoded.version, snapshot = decoded.snapshot
                guard let defaults = self?.defaults,
                      AppleManagedOrganizationConfig.needsApply(version: version, defaults: defaults) else {
                    AppleLog.info("OrgConfig", "Skipped organization configuration \(version): already applied by \(AppleManagedOrganizationConfig.currentAppVersion)")
                    return
                }
                try await applyHandler(snapshot, version)
            } catch {
                AppleLog.error("OrgConfig", "Managed configuration sync failed: \(error.localizedDescription)")
            }
        }
    }

    func acknowledgeVideoStreamRequest() {
        guard videoPreflightRouteKind != nil || videoPreflightFailure != nil else {
            AppleLog.warning(
                "TrackerPeer",
                "Ignoring dismissal while video link preflight is still active"
            )
            return
        }
        clearVideoStreamRequest()
    }

    func selectVideoQuality(_ choiceID: String) {
        guard videoQualityChoices.contains(where: { $0.id == choiceID }) else {
            return
        }
        selectedVideoQualityID = choiceID
    }

    func approveVideoStreamRequest() {
        guard
            let request = pendingVideoStreamRequest,
            let choice = videoQualityChoices.first(where: {
                $0.id == selectedVideoQualityID && $0.capacity != "insufficient"
            })
        else { return }
        AppleLog.info(
            "VideoApproval",
            "Start selected request=\(request.requestId) "
                + "quality=\(choice.width)x\(choice.height)@\(choice.fps) "
                + "bitrate=\(choice.bitrateBps)"
        )
        guard remoteMediaConsent.approve(key: "video|" + request.requestId) != nil else { return }
        redirectRemoteVideoStreams(to: request.requesterEmail)
        sendVideoStreamDecision(
            requestID: request.requestId,
            approved: true,
            selectedWidth: choice.width,
            selectedHeight: choice.height,
            selectedFPS: choice.fps,
            selectedBitrateBps: choice.bitrateBps
        )
        approvedVideoStreamRequests[request.requestId] = AppleApprovedVideoStream(
            request: request,
            quality: choice
        )
        mediaRouteKindByRequestID[request.requestId] = videoPreflightRouteKind ?? "unknown"
        clearVideoStreamRequest()
    }

    func declineVideoStreamRequest() {
        guard let request = pendingVideoStreamRequest else { return }
        sendVideoStreamDecision(
            requestID: request.requestId,
            approved: false,
            selectedWidth: 0,
            selectedHeight: 0,
            selectedFPS: 0,
            selectedBitrateBps: 0
        )
        clearVideoStreamRequest()
    }

    func approveRecordingDownloadRequest() {
        guard let request = pendingRecordingDownloadRequest else { return }
        guard remoteMediaConsent.approve(key: "recording|" + request.requestId) != nil else { return }
        approvedRecordingUploadsByRequestID[request.requestId] = request
        sendRecordingDownloadDecision(requestID: request.requestId, approved: true)
        AppleLog.info(
            "TrackerPeer",
            "Starting operator-approved recording transfer request=\(request.requestId)"
        )
        // The authenticated upload endpoint atomically authorizes an
        // awaiting-approval request before accepting its first chunk.  Do not
        // make an already-approved transfer depend on a websocket ack.
        uploadRecording(request)
        pendingRecordingRequestExpiryTask?.cancel()
        pendingRecordingRequestExpiryTask = nil
        pendingRecordingDownloadRequest = nil
    }

    func declineRecordingDownloadRequest() {
        guard let request = pendingRecordingDownloadRequest else { return }
        remoteMediaConsent.cancel(key: "recording|" + request.requestId)
        sendRecordingDownloadDecision(requestID: request.requestId, approved: false)
        pendingRecordingRequestExpiryTask?.cancel()
        pendingRecordingRequestExpiryTask = nil
        pendingRecordingDownloadRequest = nil
    }

    private func sendRecordingDownloadDecision(requestID: String, approved: Bool) {
        let payload: [String: Any] = [
            "type": "recording_download_decision",
            "requestId": requestID,
            "decision": approved ? "approve" : "decline",
        ]
        if let data = try? JSONSerialization.data(withJSONObject: payload) { send(data) }
    }

    private func uploadRecording(_ request: AppleRecordingDownloadRequest) {
        refreshRemoteMediaConsent()
        guard recordingUploadTasks[request.requestId] == nil,
              let grant = remoteMediaConsent.find(
                key: "recording|" + request.requestId,
                resource: request.streamSessionId + "|" + request.uploadPath),
              grant.isAllowed else {
            AppleLog.warning("TrackerPeer", "Recording transfer lacks current local approval")
            return
        }
        guard let recording = managedVideoRecordingsBySessionID[request.streamSessionId] else {
            approvedRecordingUploadsByRequestID.removeValue(forKey: request.requestId)
            AppleLog.warning("TrackerPeer", "Unable to attach requested recording \(request.streamSessionId)")
            return
        }
        guard let configured = URL(string: trackerURLPrefix),
              var components = URLComponents(url: configured, resolvingAgainstBaseURL: false)
        else {
            approvedRecordingUploadsByRequestID.removeValue(forKey: request.requestId)
            AppleLog.error("TrackerPeer", "Recording transfer URL is invalid")
            return
        }
        if components.scheme?.lowercased() == "wss" { components.scheme = "https" }
        if components.scheme?.lowercased() == "ws" { components.scheme = "http" }
        components.path = request.uploadPath
        components.query = nil
        guard let url = components.url else { return }
        let apiKey = trackerAPIKey
        let fileURL = recording.url
        let backgroundLease = AppleBackgroundTransferLease(
            name: "Recording transfer \(request.requestId)"
        )
        let consent = remoteMediaConsent, preference = remoteControlPreference
        let uploadSession = URLSession(configuration: .default)
        grant.onRevocation { uploadSession.invalidateAndCancel() }
        if grant.automatic {
            grant.onRevocation { [weak self] in
                Task { @MainActor [weak self] in
                    guard let self,
                          self.remoteMediaConsent.find(key: grant.key, resource: grant.resource) === grant
                    else { return }
                    self.sendRecordingDownloadDecision(requestID: request.requestId, approved: false)
                }
            }
        }
        recordingUploadGrants[request.requestId] = grant
        recordingUploadTasks[request.requestId] = Task.detached(priority: .utility) { [weak self] in
            defer { uploadSession.finishTasksAndInvalidate() }
            do {
                consent.update(enabled: preference.enabled)
                guard grant.isAllowed else { throw CancellationError() }
                let values = try fileURL.resourceValues(forKeys: [.fileSizeKey])
                let total = Int64(values.fileSize ?? 0)
                guard total > 0 else { throw CocoaError(.fileReadCorruptFile) }
                let handle = try FileHandle(forReadingFrom: fileURL)
                defer { try? handle.close() }
                let chunkSize: Int64 = 8 * 1024 * 1024
                var start: Int64 = 0
                while start < total {
                    try Task.checkCancellation()
                    consent.update(enabled: preference.enabled)
                    guard grant.isAllowed else { throw CancellationError() }
                    try handle.seek(toOffset: UInt64(start))
                    let length = Int(min(chunkSize, total - start))
                    guard let data = try handle.read(upToCount: length), data.count == length else {
                        throw CocoaError(.fileReadCorruptFile)
                    }
                    var upload = URLRequest(url: url)
                    upload.httpMethod = "PUT"
                    upload.timeoutInterval = 60 * 60
                    upload.setValue(apiKey, forHTTPHeaderField: "X-SAR-Token")
                    upload.setValue(
                        String(TrackerCoordinationClient.trackerFunctionalityRelease),
                        forHTTPHeaderField: "X-R2C-Functionality-Release"
                    )
                    upload.setValue(fileURL.lastPathComponent, forHTTPHeaderField: "X-R2C-Filename")
                    upload.setValue("video/mp4", forHTTPHeaderField: "Content-Type")
                    upload.setValue(
                        "bytes \(start)-\(start + Int64(length) - 1)/\(total)",
                        forHTTPHeaderField: "Content-Range"
                    )
                    consent.update(enabled: preference.enabled)
                    guard grant.isAllowed else { throw CancellationError() }
                    let (_, response) = try await uploadSession.upload(for: upload, from: data)
                    let code = (response as? HTTPURLResponse)?.statusCode ?? 0
                    guard (200..<300).contains(code) else {
                        throw URLError(.badServerResponse, userInfo: ["status": code])
                    }
                    start += Int64(length)
                }
                AppleLog.info("TrackerPeer", "Recording transfer completed request=\(request.requestId)")
            } catch {
                AppleLog.error("TrackerPeer", "Recording transfer failed: \(error.localizedDescription)")
            }
            await MainActor.run {
                if let self, self.recordingUploadGrants[request.requestId] === grant {
                    self.recordingUploadTasks.removeValue(forKey: request.requestId)
                    self.recordingUploadGrants.removeValue(forKey: request.requestId)
                    self.approvedRecordingUploadsByRequestID.removeValue(forKey: request.requestId)
                    self.remoteMediaConsent.finish(key: "recording|" + request.requestId, grant: grant)
                }
                backgroundLease.end()
            }
        }
    }

    private func sendVideoStreamDecision(
        requestID: String,
        approved: Bool,
        selectedWidth: Int,
        selectedHeight: Int,
        selectedFPS: Double,
        selectedBitrateBps: Int64
    ) {
        let payload: [String: Any] = [
            "type": "video_stream_decision",
            "requestId": requestID,
            "decision": approved ? "approve" : "decline",
            "selectedWidth": selectedWidth,
            "selectedHeight": selectedHeight,
            "selectedFps": selectedFPS,
            "selectedBitrateBps": selectedBitrateBps,
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: payload) else {
            return
        }
        send(data)
    }

    private func clearVideoStreamRequest() {
        pendingVideoStreamRequest = nil
        pendingVideoRequestExpiryTask?.cancel()
        pendingVideoRequestExpiryTask = nil
        videoPreflightWatchdogTask?.cancel()
        videoPreflightWatchdogTask = nil
        videoPreflightPeer.cancel()
        resetVideoPreflightState()
    }

    private func trackerRequestExpiryDelay(_ value: String) -> TimeInterval {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        let deadline = formatter.date(from: value)
            ?? ISO8601DateFormatter().date(from: value)
        guard let deadline else {
            AppleLog.warning(
                "TrackerPeer",
                "Invalid tracker request expiry '\(value)'; applying 60-second bound"
            )
            return 60
        }
        return max(0, deadline.timeIntervalSinceNow)
    }

    private func scheduleVideoRequestExpiry(_ request: AppleVideoStreamViewRequest) {
        pendingVideoRequestExpiryTask?.cancel()
        let delay = trackerRequestExpiryDelay(request.expiresAt)
        pendingVideoRequestExpiryTask = Task { @MainActor [weak self] in
            do {
                try await Task.sleep(for: .seconds(delay))
            } catch {
                return
            }
            guard self?.pendingVideoStreamRequest?.requestId == request.requestId else {
                return
            }
            self?.clearVideoStreamRequest()
            AppleLog.info(
                "VideoApproval",
                "Video request timed out request=\(request.requestId)"
            )
        }
    }

    private func scheduleRecordingRequestExpiry(
        _ request: AppleRecordingDownloadRequest
    ) {
        pendingRecordingRequestExpiryTask?.cancel()
        let delay = trackerRequestExpiryDelay(request.expiresAt)
        pendingRecordingRequestExpiryTask = Task { @MainActor [weak self] in
            do {
                try await Task.sleep(for: .seconds(delay))
            } catch {
                return
            }
            guard self?.pendingRecordingDownloadRequest?.requestId == request.requestId else {
                return
            }
            self?.pendingRecordingDownloadRequest = nil
            self?.pendingRecordingRequestExpiryTask = nil
            AppleLog.info(
                "TrackerPeer",
                "Recording request timed out request=\(request.requestId)"
            )
        }
    }

    private func redirectRemoteVideoStreams(to replacementRequesterEmail: String) {
        let reason = "Stream redirected to \(replacementRequesterEmail)"
        let displacedRequestIDs = approvedVideoStreamRequests.keys.sorted()
        for requestID in displacedRequestIDs {
            terminateRemoteVideoRequest(requestID: requestID, reason: reason)
        }
    }

    private func updateManagedVideoIncidentScope(_ incidentKey: String) {
        let normalizedKey = incidentKey.trimmingCharacters(
            in: .whitespacesAndNewlines
        )
        guard normalizedKey != managedVideoIncidentScopeKey else { return }
        let defaults = UserDefaults.standard
        let scopesPreference = "managedVideo.incidentStartedAtByScope"
        let migrationPreference = "managedVideo.mapScopedIncidentStartMigrationV2"
        let startsByScope = defaults.dictionary(
            forKey: scopesPreference
        ) as? [String: TimeInterval] ?? [:]
        let resolution = ManagedVideoIncidentScopePolicy.resolve(
            scopeKey: normalizedKey,
            startsByScope: startsByScope,
            migrationCompleted: defaults.bool(forKey: migrationPreference),
            now: Date()
        )
        managedVideoIncidentStartedAt = resolution.startedAt
        defaults.set(resolution.startsByScope, forKey: scopesPreference)
        defaults.set(resolution.migrationCompleted, forKey: migrationPreference)
        managedVideoRecordingsBySessionID.removeAll()
        managedVideoIncidentScopeKey = normalizedKey
    }

    func updateManagedVideoStreams(
        incidentName: String,
        incidentKey: String,
        sessions: [AppleLiveStreamSession],
        droneDesignatorProvider: (AppleLiveStreamSession) -> String = { $0.id }
    ) {
        // Stream inventory is intentionally independent of telemetry binding. A camera
        // commonly starts publishing before its drone emits Remote ID; the tablet-level
        // R2C link must expose it immediately, while track metadata is added only after
        // a matching telemetry identity becomes available.
        let live = sessions
            .filter {
                $0.state == .live &&
                $0.id != "demo"
            }
            .sorted {
                $0.id.localizedCaseInsensitiveCompare($1.id) == .orderedAscending
            }
            .prefix(4)
        let livePaths = Set(live.map(\.sourcePath))
        let liveSessionIDs = Set(livePaths.compactMap { managedSessionIDBySourcePath[$0] })
        let approvedSessionIDs = Set(approvedVideoStreamRequests.values.map {
            $0.request.streamSessionId
        })
        var currentSources: [String: AppleVideoFrameSource] = [:]
        managedVideoIncidentName = incidentName.trimmingCharacters(
            in: .whitespacesAndNewlines
        )
        updateManagedVideoIncidentScope(incidentKey)
        var updatedStreams = live.map { session in
            let sessionID = managedSessionIDBySourcePath[session.sourcePath]
                ?? UUID().uuidString.lowercased()
            let sourceIsReady = ManagedVideoPresencePolicy.hasRecentDecodedFrame(
                frameCount: session.model.frameCount,
                decodedFrameAge: session.model.decodedFrameAgeSeconds
            )
            managedSessionIDBySourcePath[session.sourcePath] = sessionID
            currentSources[sessionID] = session.model
            sourceEndGraceTasks.removeValue(forKey: sessionID)?.cancel()
            for (requestID, approval) in approvedVideoStreamRequests
            where approval.request.streamSessionId == sessionID {
                guard let peer = mediaPeersByRequestID[requestID] else { continue }
                if let previousSource = mediaSourcesByRequestID[requestID],
                   previousSource !== session.model {
                    previousSource.setManagedVideoFrameConsumer(nil)
                    session.model.setManagedVideoFrameConsumer(peer)
                    mediaSourcesByRequestID[requestID] = session.model
                    AppleLog.info(
                        "TrackerPeer",
                        "Reattached active media sender after decoder source replacement request=\(requestID)"
                    )
                }
            }
            return AppleManagedVideoStreamAdvertisement(
                sessionId: sessionID,
                droneDesignator: {
                    let designator = droneDesignatorProvider(session)
                        .trimmingCharacters(in: .whitespacesAndNewlines)
                    return designator.isEmpty ? session.id : designator
                }(),
                sourceWidth: sourceIsReady ? session.model.sourceWidth : 0,
                sourceHeight: sourceIsReady ? session.model.sourceHeight : 0,
                sourceFps: sourceIsReady ? session.model.sourceFrameRate : 0,
                sourceBitrateBps: 0,
                sourceCodec: sourceIsReady && session.model.sourceWidth > 0 ? "H264" : "",
                mediaKind: "live",
                recordedAt: nil,
                durationMs: 0,
                thumbnailRevision: managedVideoStreams.first(where: {
                    $0.sessionId == sessionID
                })?.thumbnailRevision ?? "",
                thumbnailJpegData: managedVideoStreams.first(where: {
                    $0.sessionId == sessionID
                })?.thumbnailJpegData
            )
        }
        // Keep an actively viewed stream advertised during the same bounded
        // decoder-recovery grace. Otherwise the tracker could cancel the
        // preserved peer after observing a transient empty advertisement.
        for sessionID in approvedSessionIDs.subtracting(liveSessionIDs) {
            if let advertisement = managedVideoStreams.first(where: {
                $0.sessionId == sessionID
            }) {
                updatedStreams.append(advertisement)
            }
            if let source = mediaSourcesByRequestID.first(where: { requestID, _ in
                approvedVideoStreamRequests[requestID]?.request.streamSessionId == sessionID
            })?.value {
                currentSources[sessionID] = source
            }
        }
        var recordings = AppleManagedVideoRecordingCatalog.snapshot(
            sessionStartedAt: managedVideoIncidentStartedAt
        )
        let recordingIDs = Set(recordings.map(\.sessionId))
        let now = Date()
        recordings += managedVideoRecordingsBySessionID.values.filter { recording in
            !recordingIDs.contains(recording.sessionId) && recording.recordedAt >= managedVideoIncidentStartedAt
                && now.timeIntervalSince(recording.recordedAt) < 10
        }
        recordings.sort { $0.recordedAt > $1.recordedAt }
        recordings = Array(recordings.prefix(20))
        managedVideoRecordingsBySessionID = Dictionary(
            uniqueKeysWithValues: recordings.map { ($0.sessionId, $0) }
        )
        let unavailableApprovedSessionIDs = ManagedVideoPresencePolicy
            .unavailableApprovedSessionIDs(
                approvedSessionIDs: approvedSessionIDs,
                liveSessionIDs: liveSessionIDs,
                recordingSessionIDs: Set(managedVideoRecordingsBySessionID.keys)
            )
        for sessionID in approvedSessionIDs {
            if unavailableApprovedSessionIDs.contains(sessionID) {
                scheduleSourceEndAfterRecoveryGrace(sessionID: sessionID)
            } else {
                sourceEndGraceTasks.removeValue(forKey: sessionID)?.cancel()
            }
        }
        updatedStreams += recordings.map { recording in
            let previous = managedVideoStreams.first {
                $0.sessionId == recording.sessionId
            }
            return AppleManagedVideoStreamAdvertisement(
                sessionId: recording.sessionId,
                droneDesignator: recording.droneDesignator,
                sourceWidth: recording.metadata?.width ?? 0,
                sourceHeight: recording.metadata?.height ?? 0,
                sourceFps: recording.metadata?.fps ?? 0,
                sourceBitrateBps: recording.metadata?.bitrateBps ?? 0,
                sourceSizeBytes: recording.sizeBytes,
                sourceCodec: recording.metadata?.codec ?? "",
                mediaKind: "recording",
                recordedAt: ISO8601DateFormatter().string(from: recording.recordedAt),
                durationMs: recording.durationMs,
                thumbnailRevision: previous?.thumbnailRevision ?? "",
                thumbnailJpegData: previous?.thumbnailJpegData
            )
        }
        updatedStreams.sort {
            $0.sessionId.localizedCaseInsensitiveCompare($1.sessionId) == .orderedAscending
        }
        managedVideoSourcesBySessionID = currentSources
        let presenceChanged = managedVideoStreams != updatedStreams
        managedVideoStreams = updatedStreams
        if hasLiveManagedVideoStream {
            wakeForCoordinationActivity(reason: "live video")
        } else {
            scheduleStandbyIfEligible()
        }
        if presenceChanged
            || ProcessInfo.processInfo.systemUptime - lastPresenceSentAt
                >= ManagedVideoPresencePolicy.unchangedAdvertiseInterval {
            sendManagedVideoPresence()
        }
        refreshManagedVideoThumbnails()
    }

    private func refreshManagedVideoThumbnails(forceSessionIDs: Set<String> = []) {
        // Submit Clue and other modal text entry keep the main thread for typing.
        // Existing thumbnails stay on screen until the form closes.
        if OperationalModalQuiet.isQuiet {
            return
        }
        // Automatic catalog previews must not compete with a live flight for VideoToolbox,
        // storage or CPU. Existing thumbnails stay usable until idle work can resume.
        if hasLiveManagedVideoStream {
            for sessionID in recordingThumbnailTaskIDs {
                managedVideoThumbnailTasks[sessionID]?.cancel()
            }
        }
        let availableSlots = max(0, 2 - managedVideoThumbnailTasks.count)
        guard availableSlots > 0 else { return }
        let candidates = managedVideoStreams.filter { advertisement in
            (advertisement.thumbnailRevision.isEmpty ||
             (advertisement.mediaKind == "live" &&
              forceSessionIDs.contains(advertisement.sessionId))) &&
            managedVideoThumbnailTasks[advertisement.sessionId] == nil &&
            (advertisement.mediaKind == "live" || !hasLiveManagedVideoStream)
        }.sorted { left, right in
            let leftIsLive = left.mediaKind == "live"
            let rightIsLive = right.mediaKind == "live"
            if leftIsLive != rightIsLive { return leftIsLive }
            return left.sessionId.localizedCaseInsensitiveCompare(right.sessionId)
                == .orderedAscending
        }
        for advertisement in candidates.prefix(availableSlots) {
            let sessionID = advertisement.sessionId
            let attemptID = UUID()
            managedVideoThumbnailAttempts[sessionID] = attemptID
            if advertisement.mediaKind != "live" { recordingThumbnailTaskIDs.insert(sessionID) }
            managedVideoThumbnailTasks[sessionID] = Task { @MainActor [weak self] in
                guard let self else { return }
                var ownedSource: AppleVideoFrameSource?
                defer {
                    ownedSource?.stop()
                    if self.managedVideoThumbnailAttempts[sessionID] == attemptID {
                        self.managedVideoThumbnailAttempts.removeValue(forKey: sessionID)
                        self.recordingThumbnailTaskIDs.remove(sessionID)
                        self.managedVideoThumbnailTasks.removeValue(forKey: sessionID)
                    }
                }
                guard !Task.isCancelled else { return }
                let recording = self.managedVideoRecordingsBySessionID[sessionID]
                let source: AppleVideoFrameSource?
                if let recording {
                    guard !self.hasLiveManagedVideoStream else { return }
                    let playback = AppleVideoFrameSource()
                    playback.startPlayback(url: recording.url)
                    ownedSource = playback
                    source = playback
                    do { try await Task.sleep(for: .milliseconds(900)) }
                    catch { return }
                    guard !Task.isCancelled, !self.hasLiveManagedVideoStream else { return }
                } else {
                    source = self.managedVideoSourcesBySessionID[sessionID]
                }
                // Encode a small catalog JPEG off Main — never full clue-quality captureSnapshot.
                let encodeStarted = ProcessInfo.processInfo.systemUptime
                guard let jpeg = await source?.captureCatalogThumbnail(),
                      !jpeg.isEmpty,
                      jpeg.count <= 256 * 1024
                else { return }
                let encodeMs = (ProcessInfo.processInfo.systemUptime - encodeStarted) * 1_000
                guard !Task.isCancelled,
                      !OperationalModalQuiet.isQuiet,
                      self.managedVideoThumbnailAttempts[sessionID] == attemptID
                else { return }
                ClueTerrainDiagnostics.noteMainWork("thumb.await", bytes: jpeg.count, durationMs: encodeMs)
                // Keep JPEG as Data; base64 only when presence packaging includes it.
                let packaged = await Task.detached(priority: .utility) {
                    let revision = String(Int64(Date().timeIntervalSince1970 * 1_000))
                    return (revision: revision, jpeg: jpeg)
                }.value
                guard !Task.isCancelled,
                      !OperationalModalQuiet.isQuiet,
                      self.managedVideoThumbnailAttempts[sessionID] == attemptID,
                      let index = self.managedVideoStreams.firstIndex(where: {
                          $0.sessionId == sessionID
                      })
                else { return }
                let applyStarted = ProcessInfo.processInfo.systemUptime
                self.managedVideoStreams[index] = self.managedVideoStreams[index]
                    .withThumbnail(
                        revision: packaged.revision,
                        jpegData: packaged.jpeg
                    )
                ClueTerrainDiagnostics.noteMainWork(
                    "thumb.apply",
                    bytes: packaged.jpeg.count,
                    durationMs: (ProcessInfo.processInfo.systemUptime - applyStarted) * 1_000
                )
                let droneDesignator = self.managedVideoStreams[index].droneDesignator
                let now = Date()
                if now.timeIntervalSince(self.lastManagedThumbnailLogAt) >= 60 {
                    self.lastManagedThumbnailLogAt = now
                    AppleLog.debug(
                        "TrackerPeer",
                        "Managed video thumbnail captured session=\(sessionID) drone=\(droneDesignator) revision=\(packaged.revision)"
                    )
                }
                self.sendManagedVideoPresence()
                self.managedVideoThumbnailUpdatedHandler?(droneDesignator)
            }
        }
    }

    private var managedVideoThumbnailRefreshDuration: Duration {
        let defaults = UserDefaults.standard
        let storedSeconds: Double? = defaults.object(
            forKey: OperationalThumbnailRefreshInterval.storageKey
        ) == nil ? nil : defaults.double(
            forKey: OperationalThumbnailRefreshInterval.storageKey
        )
        let milliseconds = Int64(
            OperationalThumbnailRefreshInterval.normalized(storedSeconds) * 1_000
        )
        return .milliseconds(milliseconds)
    }

    private func startManagedVideoThumbnailPreviewTaskIfNeeded() {
        guard managedVideoThumbnailPreviewTask == nil else { return }
        managedVideoThumbnailPreviewTask = Task { @MainActor [weak self] in
            while let self,
                  !Task.isCancelled,
                  Date() < self.managedVideoThumbnailPreviewUntil {
                if self.mediaPeersByRequestID.isEmpty {
                    let liveSessionIDs = Set(self.managedVideoStreams.compactMap {
                        $0.mediaKind == "live" ? $0.sessionId : nil
                    })
                    self.refreshManagedVideoThumbnails(forceSessionIDs: liveSessionIDs)
                }
                try? await Task.sleep(for: self.managedVideoThumbnailRefreshDuration)
            }
            self?.managedVideoThumbnailPreviewTask = nil
        }
    }

    func setCaltopoLiveTrackDesignators(_ designators: Set<String>) {
        let normalized = Set(designators.compactMap { value -> String? in
            let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
            return trimmed.isEmpty ? nil : trimmed.lowercased()
        })
        guard normalized != caltopoLiveTrackDesignators else { return }
        caltopoLiveTrackDesignators = normalized
        caltopoThumbnailRefreshGeneration += 1
        let generation = caltopoThumbnailRefreshGeneration
        caltopoThumbnailRefreshTask?.cancel()
        caltopoThumbnailRefreshTask = nil
        guard !normalized.isEmpty else { return }
        caltopoThumbnailRefreshTask = Task { @MainActor [weak self] in
            while let self, !Task.isCancelled,
                  self.caltopoThumbnailRefreshGeneration == generation,
                  !self.caltopoLiveTrackDesignators.isEmpty {
                let sessionIDs = Set(self.managedVideoStreams.compactMap { stream -> String? in
                    guard stream.mediaKind == "live",
                          self.caltopoLiveTrackDesignators.contains(
                            stream.droneDesignator.trimmingCharacters(
                                in: .whitespacesAndNewlines
                            ).lowercased()
                          )
                    else { return nil }
                    return stream.sessionId
                })
                self.refreshManagedVideoThumbnails(forceSessionIDs: sessionIDs)
                try? await Task.sleep(for: self.managedVideoThumbnailRefreshDuration)
            }
            if self?.caltopoThumbnailRefreshGeneration == generation {
                self?.caltopoThumbnailRefreshTask = nil
            }
        }
    }

    func setManagedVideoThumbnailUpdatedHandler(_ handler: ((String) -> Void)?) {
        managedVideoThumbnailUpdatedHandler = handler
    }

    private func scheduleSourceEndAfterRecoveryGrace(sessionID: String) {
        guard sourceEndGraceTasks[sessionID] == nil else { return }
        AppleLog.warning(
            "TrackerPeer",
            "Managed video source temporarily unavailable session=\(sessionID); preserving active WebRTC for decoder recovery"
        )
        sourceEndGraceTasks[sessionID] = Task { @MainActor [weak self] in
            do {
                try await Task.sleep(for: .seconds(12))
            } catch {
                return
            }
            guard let self else { return }
            self.sourceEndGraceTasks.removeValue(forKey: sessionID)
            let endedRequestIDs = self.approvedVideoStreamRequests.compactMap {
                requestID, approval in
                approval.request.streamSessionId == sessionID ? requestID : nil
            }
            for requestID in endedRequestIDs {
                self.terminateRemoteVideoRequest(requestID: requestID, reason: "source_ended")
            }
            self.managedVideoStreams.removeAll { $0.sessionId == sessionID }
            self.managedVideoSourcesBySessionID.removeValue(forKey: sessionID)
            self.sendManagedVideoPresence()
        }
    }

    private func handleManagedVideoMessage(_ data: Data) -> Bool {
        guard
            let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            let type = object["type"] as? String
        else {
            return false
        }
        let resetsStandaloneTimer = [
            "video_preflight_offer",
            "video_media_offer",
            "recording_download_request",
            "recording_download_decision_ack",
            "video_stream_request_cancelled",
            "video_stream_request",
        ].contains(type)
        if resetsStandaloneTimer {
            standbyTask?.cancel()
            standbyTask = nil
        }
        defer {
            if resetsStandaloneTimer {
                scheduleStandbyIfEligible()
            }
        }
        if type == "video_preflight_offer" {
            handleVideoPreflightOffer(data)
            return true
        }
        if type == "video_thumbnail_preview" {
            let ttlSeconds = max(10, min(object["ttlSec"] as? Int ?? 25, 60))
            managedVideoThumbnailPreviewUntil = max(
                managedVideoThumbnailPreviewUntil,
                Date().addingTimeInterval(TimeInterval(ttlSeconds))
            )
            startManagedVideoThumbnailPreviewTaskIfNeeded()
            return true
        }
        if type == "video_media_offer" {
            handleVideoMediaOffer(data)
            return true
        }
        if type == "recording_download_request" {
            do {
                let request = try JSONDecoder().decode(AppleRecordingDownloadRequest.self, from: data)
                guard managedVideoRecordingsBySessionID[request.streamSessionId] != nil else {
                    AppleLog.warning("TrackerPeer", "Requested recording is unavailable")
                    return true
                }
                let grant = receiveConsent(
                    key: "recording|" + request.requestId,
                    resource: request.streamSessionId + "|" + request.uploadPath,
                    requiresConsent: request.consentRequired)
                if !grant.isAllowed {
                    pendingRecordingDownloadRequest = request
                    scheduleRecordingRequestExpiry(request)
                    AppleSpokenWarningCenter.shared.speak(
                        "Recording Download Request from, " + Self.spokenEmailAddress(request.requesterEmail)
                    )
                } else {
                    uploadRecording(request)
                }
            } catch {
                AppleLog.error("TrackerPeer", "Invalid recording download request")
            }
            return true
        }
        if type == "recording_download_decision_ack" {
            let requestID = (object["requestId"] as? String ?? "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            guard let request = approvedRecordingUploadsByRequestID.removeValue(forKey: requestID) else {
                return true
            }
            guard object["accepted"] as? Bool == true else {
                AppleLog.warning(
                    "TrackerPeer",
                    "Tracker rejected recording transfer request=\(requestID) error=\(object["error"] as? String ?? "unknown")"
                )
                return true
            }
            AppleLog.info("TrackerPeer", "Tracker confirmed recording transfer authorization request=\(requestID)")
            return true
        }
        if type == "video_stream_request_cancelled" {
            let requestID = (object["requestId"] as? String ?? "")
                .trimmingCharacters(in: .whitespacesAndNewlines)
            lastVideoPreflightOfferByRequestID.removeValue(forKey: requestID)
            approvedVideoStreamRequests.removeValue(forKey: requestID)
            remoteMediaConsent.cancel(key: "video|" + requestID)
            remoteControlledVideoRequests.removeValue(forKey: requestID)
            stopLocalMediaSession(requestID: requestID)
            if pendingVideoStreamRequest?.requestId == requestID {
                clearVideoStreamRequest()
                AppleLog.info(
                    "TrackerPeer",
                    "Video request cancelled by requester id=\(requestID)"
                )
            }
            return true
        }
        if type == "video_stream_advertisement" {
            notePeerVideoAdvertisement(object)
            return true
        }
        if type == "video_stream_advertisement_ack" {
            let accepted = object["accepted"] as? Bool ?? false
            let sessionIDs = object["sessionIds"] as? [String] ?? []
            if accepted {
                if let count = LogThrottle.summarize(key: "tracker.video.presence", intervalMs: 60_000) {
                    AppleLog.debug(
                        "TrackerPeer",
                        "Managed video presence accepted count=\(count) sessions=\(sessionIDs.count)"
                    )
                }
            } else {
                let error = object["error"] as? String ?? "Tracker rejected presence"
                AppleLog.warning("TrackerPeer", "Managed video presence rejected: \(error)")
            }
            return true
        }
        guard type == "video_stream_request" else { return false }
        do {
            let request = try JSONDecoder().decode(
                AppleVideoStreamViewRequest.self,
                from: data
            )
            guard
                !request.requestId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                !request.requesterEmail.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                !request.streamSessionId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            else {
                AppleLog.warning("TrackerPeer", "Ignoring incomplete video stream request")
                return true
            }
            if seenVideoStreamRequestIDs.contains(request.requestId) {
                AppleLog.debug(
                    "TrackerPeer",
                    "Ignoring replayed video stream request \(request.requestId)"
                )
                return true
            }
            seenVideoStreamRequestIDs.append(request.requestId)
            if seenVideoStreamRequestIDs.count > 50 {
                seenVideoStreamRequestIDs.removeFirst(
                    seenVideoStreamRequestIDs.count - 50
                )
            }
            guard managedVideoStreams.contains(where: {
                $0.sessionId == request.streamSessionId
            }), (
                managedVideoSourcesBySessionID[request.streamSessionId] != nil ||
                managedVideoRecordingsBySessionID[request.streamSessionId] != nil
            )
            else {
                sendVideoStreamUnavailable(
                    requestID: request.requestId,
                    streamSessionID: request.streamSessionId
                )
                AppleLog.warning(
                    "TrackerPeer",
                    "Rejected video request id=\(request.requestId) error=e_nosuch_stream session=\(request.streamSessionId)"
                )
                return true
            }
            let grant = receiveConsent(
                key: "video|" + request.requestId, resource: request.streamSessionId,
                requiresConsent: request.consentRequired)
            if grant.isAllowed {
                watchAutomaticVideoGrant(grant, requestID: request.requestId)
                remoteControlledVideoRequests[request.requestId] = request
                AppleLog.info(
                    "VideoApproval",
                    "Remote-controlled request=\(request.requestId); requester selects quality"
                )
                return true
            }
            pendingVideoStreamRequest = request
            scheduleVideoRequestExpiry(request)
            videoPreflightPeer.cancel()
            resetVideoPreflightState()
            startVideoPreflightWatchdog(requestID: request.requestId)
            if AppleAlertBellCenter.shared.allowSpeech(for: .videoRequest) {
                AppleSpokenWarningCenter.shared.speak(
                    "Video Stream Request from, "
                        + Self.spokenEmailAddress(request.requesterEmail), alertKind: .videoRequest
                )
            }
            AppleLog.info(
                "VideoApproval",
                "Preparing routed request=\(request.requestId); confirmation deferred"
            )
            AppleLog.info(
                "TrackerPeer",
                "Video request id=\(request.requestId) incident='\(request.incidentName)' drone='\(request.droneDesignator)'"
            )
        } catch {
            AppleLog.error(
                "TrackerPeer",
                "Invalid video stream request: \(error.localizedDescription)"
            )
        }
        return true
    }

    private func sendVideoStreamUnavailable(
        requestID: String,
        streamSessionID: String
    ) {
        let payload: [String: Any] = [
            "type": "video_stream_unavailable",
            "requestId": requestID,
            "streamSessionId": streamSessionID,
            "errorCode": "e_nosuch_stream",
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: payload) else {
            return
        }
        send(data)
    }

    private func handleVideoMediaOffer(_ data: Data) {
        do {
            let offer = try JSONDecoder().decode(AppleVideoMediaOffer.self, from: data)
            let offerDecision = ManagedVideoMediaOfferPolicy.decision(
                activeOfferSDP: mediaOfferSDPByRequestID[offer.requestId],
                incomingOfferSDP: offer.sdp
            )
            if offerDecision == .ignoreReplay {
                AppleLog.info(
                    "TrackerPeer",
                    "Ignoring replayed media offer for active request=\(offer.requestId)"
                )
                return
            }
            if offerDecision == .replaceActivePeer {
                AppleLog.info(
                    "TrackerPeer",
                    "Replacing media peer after browser reconnect request=\(offer.requestId)"
                )
            }
            refreshRemoteMediaConsent()
            guard let consentGrant = remoteMediaConsent.find(
                key: "video|" + offer.requestId, resource: offer.streamSessionId),
                  consentGrant.isAllowed else {
                terminateRemoteVideoRequest(requestID: offer.requestId, reason: "consent_required")
                return
            }
            let remoteApproval = remoteControlledVideoRequests[offer.requestId].flatMap {
                request -> AppleApprovedVideoStream? in
                let width = offer.selectedWidth ?? 0
                let height = offer.selectedHeight ?? 0
                let fps = offer.selectedFps ?? 0
                let bitrateBps = offer.selectedBitrateBps ?? 0
                guard request.streamSessionId == offer.streamSessionId,
                      width > 0, height > 0, fps > 0, bitrateBps > 0
                else { return nil }
                return AppleApprovedVideoStream(
                    request: request,
                    quality: AppleVideoQualityChoice(
                        id: "requester-selected",
                        label: "Requester selected",
                        width: width,
                        height: height,
                        fps: fps,
                        bitrateBps: bitrateBps,
                        capacity: "enough"
                    )
                )
            }
            guard let approval = approvedVideoStreamRequests[offer.requestId]
                    ?? remoteApproval,
                  approval.request.streamSessionId == offer.streamSessionId
            else {
                AppleLog.warning(
                    "TrackerPeer",
                    "Ignoring media offer without matching pilot approval request=\(offer.requestId)"
                )
                return
            }
            let recording = managedVideoRecordingsBySessionID[offer.streamSessionId]
            let liveSource = recording == nil
                ? managedVideoSourcesBySessionID[offer.streamSessionId]
                : nil
            guard recording != nil || liveSource != nil else {
                AppleLog.warning(
                    "TrackerPeer",
                    "Approved media source disappeared request=\(offer.requestId)"
                )
                return
            }
            // Remote Control skips the on-device approval sheet, so retain the
            // synthesized approval once media starts. This keeps requester
            // attribution available to the Stream Tile for the session's life.
            approvedVideoStreamRequests[offer.requestId] = approval
            let approvedRoute = mediaRouteKindByRequestID[offer.requestId]
                ?? offer.routeKind
                ?? "unknown"
            stopLocalMediaSession(requestID: offer.requestId)
            // A recording source is owned by one media attempt and is stopped
            // when that attempt is replaced. Always open a fresh decoder for
            // browser reconnects instead of reusing the just-stopped source
            // retained briefly by the presence snapshot.
            let source: AppleVideoFrameSource
            if recording != nil {
                let playback = AppleVideoFrameSource()
                source = playback
            } else if let liveSource {
                source = liveSource
            } else {
                return
            }
            let mediaAttemptID = UUID()
            let peer = AppleManagedVideoMediaPeer(
                answerSink: { [weak self] requestID, sdp in
                    Task { @MainActor [weak self] in
                        guard let self,
                              self.mediaAttemptIDByRequestID[requestID] == mediaAttemptID
                        else { return }
                        self.sendVideoMediaAnswer(requestID: requestID, sdp: sdp)
                    }
                },
                metricsSink: { [weak self] requestID, metrics in
                    Task { @MainActor [weak self] in
                        guard let self,
                              self.mediaAttemptIDByRequestID[requestID] == mediaAttemptID
                        else { return }
                        self.recordRemoteVideoMetrics(requestID: requestID, metrics: metrics)
                    }
                },
                failureSink: { [weak self] requestID, reason in
                    Task { @MainActor [weak self] in
                        guard let self,
                              self.mediaAttemptIDByRequestID[requestID] == mediaAttemptID
                        else { return }
                        self.terminateRemoteVideoRequest(requestID: requestID, reason: reason)
                    }
                },
                microphoneStateSink: { [weak self] requestID, enabled, error in
                    Task { @MainActor [weak self] in
                        guard let self,
                              self.mediaAttemptIDByRequestID[requestID] == mediaAttemptID
                        else { return }
                        self.remoteVideoMicrophoneEnabled = enabled
                        self.remoteVideoMicrophoneError = error
                    }
                },
                readySink: { [weak self] requestID in
                    Task { @MainActor [weak self] in
                        guard let self,
                              self.mediaAttemptIDByRequestID[requestID] == mediaAttemptID,
                              let recording,
                              let source = self.mediaSourcesByRequestID[requestID]
                        else { return }
                        source.startPlayback(url: recording.url)
                        AppleLog.info("TrackerPeer", "Recording playback started after media handshake request=\(requestID) file=\(recording.url.lastPathComponent)")
                    }
                }
            )
            mediaPeersByRequestID[offer.requestId] = peer
            mediaOfferSDPByRequestID[offer.requestId] = offer.sdp
            mediaAttemptIDByRequestID[offer.requestId] = mediaAttemptID
            mediaSourcesByRequestID[offer.requestId] = source
            if recording != nil {
                managedVideoRecordingSourceRequestIDs.insert(offer.requestId)
            }
            mediaRouteKindByRequestID[offer.requestId] = approvedRoute
            remoteControlledVideoRequests.removeValue(forKey: offer.requestId)
            source.setManagedVideoFrameConsumer(peer)
            AppleSpokenWarningCenter.shared.speak(
                "Now sharing video stream with "
                    + Self.spokenEmailAddress(approval.request.requesterEmail)
            )
            consentGrant.onRevocation { peer.close() }
            let consent = remoteMediaConsent, preference = remoteControlPreference
            peer.start(
                requestID: offer.requestId,
                offerSDP: offer.sdp,
                iceServers: offer.iceServers,
                width: approval.quality.width,
                height: approval.quality.height,
                fps: approval.quality.fps,
                bitrateBps: approval.quality.bitrateBps,
                authorization: {
                    consent.update(enabled: preference.enabled)
                    return consentGrant.isAllowed
                }
            )
            AppleLog.info(
                "TrackerPeer",
                "App-owned media sender starting request=\(offer.requestId) "
                    + "quality=\(approval.quality.width)x\(approval.quality.height) "
                    + "fps=\(approval.quality.fps) bitrate=\(approval.quality.bitrateBps)"
            )
        } catch {
            AppleLog.error("TrackerPeer", "Invalid video media offer: \(error.localizedDescription)")
        }
    }

    private func sendVideoMediaAnswer(requestID: String, sdp: String) {
        let payload: [String: Any] = [
            "type": "video_media_answer",
            "requestId": requestID,
            "sdp": sdp,
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: payload) else { return }
        send(data)
    }

    private func stopLocalMediaSession(requestID: String) {
        let peer = mediaPeersByRequestID.removeValue(forKey: requestID)
        mediaOfferSDPByRequestID.removeValue(forKey: requestID)
        mediaAttemptIDByRequestID.removeValue(forKey: requestID)
        let source = mediaSourcesByRequestID.removeValue(forKey: requestID)
        source?.setManagedVideoFrameConsumer(nil)
        if managedVideoRecordingSourceRequestIDs.remove(requestID) != nil {
            source?.stop()
        }
        peer?.close()
        mediaRouteKindByRequestID.removeValue(forKey: requestID)
        activeRemoteVideoConnectionCount = mediaPeersByRequestID.count
        if mediaPeersByRequestID.isEmpty {
            remoteVideoMicrophoneEnabled = false
            remoteVideoMicrophoneError = nil
            remoteVideoAudioBytesSent = 0
            remoteVideoAudioBytesReceived = 0
            remoteVideoBytesSent = 0
            remoteVideoEffectiveWidth = 0
            remoteVideoEffectiveHeight = 0
            remoteVideoEffectiveFPS = 0
            remoteVideoEffectiveBitrateBps = 0
        }
    }

    func terminateAllRemoteVideoStreams() {
        for requestID in Array(mediaPeersByRequestID.keys) {
            terminateRemoteVideoRequest(requestID: requestID, reason: "operator_terminated")
        }
    }

    func shutdown() async {
        terminateAllRemoteVideoStreams()
        managedVideoThumbnailPreviewTask?.cancel()
        managedVideoThumbnailPreviewTask = nil
        managedVideoThumbnailPreviewUntil = .distantPast
        caltopoThumbnailRefreshTask?.cancel()
        caltopoThumbnailRefreshTask = nil
        caltopoThumbnailRefreshGeneration += 1
        caltopoLiveTrackDesignators.removeAll()
        for task in sourceEndGraceTasks.values { task.cancel() }
        sourceEndGraceTasks.removeAll()
        for task in managedVideoThumbnailTasks.values { task.cancel() }
        managedVideoThumbnailTasks.removeAll()
        managedVideoStreams = []
        managedVideoSourcesBySessionID.removeAll()
        managedSessionIDBySourcePath.removeAll()
        sendManagedVideoPresence()
        if connected {
            try? await Task.sleep(for: .milliseconds(150))
        }
        stopTransport()
        status = .unconfigured
        statusDetail = "Application session closed"
    }

    func toggleRemoteVideoMicrophone() {
        guard !mediaPeersByRequestID.isEmpty else { return }
        let enabled = !remoteVideoMicrophoneEnabled
        remoteVideoMicrophoneError = nil
        for peer in mediaPeersByRequestID.values {
            peer.setMicrophoneEnabled(enabled)
        }
    }

    private func terminateRemoteVideoRequest(requestID: String, reason: String) {
        remoteMediaConsent.cancel(key: "video|" + requestID)
        remoteControlledVideoRequests.removeValue(forKey: requestID)
        stopLocalMediaSession(requestID: requestID)
        approvedVideoStreamRequests.removeValue(forKey: requestID)
        let payload: [String: Any] = [
            "type": "video_stream_terminated",
            "requestId": requestID,
            "reason": reason,
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: payload) else { return }
        send(data)
        AppleLog.info("TrackerPeer", "Remote video terminated request=\(requestID) reason=\(reason)")
    }

    private func recordRemoteVideoMetrics(
        requestID: String,
        metrics: AppleManagedVideoMediaMetrics
    ) {
        guard mediaPeersByRequestID[requestID] != nil else { return }
        activeRemoteVideoConnectionCount = metrics.connected ? mediaPeersByRequestID.count : 0
        remoteVideoBytesSent = metrics.bytesSent
        remoteVideoEffectiveWidth = metrics.width
        remoteVideoEffectiveHeight = metrics.height
        remoteVideoEffectiveFPS = metrics.framesPerSecond
        remoteVideoEffectiveBitrateBps = metrics.bitrateBps
        remoteVideoAudioBytesSent = metrics.audioBytesSent
        remoteVideoAudioBytesReceived = metrics.audioBytesReceived
        mediaRouteKindByRequestID[requestID] = metrics.routeKind
    }

    private func handleVideoPreflightOffer(_ data: Data) {
        do {
            let offer = try JSONDecoder().decode(
                AppleVideoPreflightOffer.self,
                from: data
            )
            guard
                !offer.requestId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                !offer.sdp.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            else {
                AppleLog.warning("TrackerPeer", "Ignoring incomplete video preflight offer")
                return
            }
            guard ManagedVideoPreflightRequestPolicy.shouldAcceptOffer(
                requestID: offer.requestId,
                pendingOperatorRequestID: pendingVideoStreamRequest?.requestId,
                remoteControlledRequestIDs: Set(remoteControlledVideoRequests.keys)
            ) else {
                AppleLog.warning(
                    "TrackerPeer",
                    "Ignoring video preflight offer without matching request="
                        + offer.requestId
                )
                return
            }
            if lastVideoPreflightOfferByRequestID[offer.requestId] == offer.sdp {
                AppleLog.debug(
                    "TrackerPeer",
                    "Ignoring replayed video preflight offer request=\(offer.requestId)"
                )
                return
            }
            lastVideoPreflightOfferByRequestID[offer.requestId] = offer.sdp
            if lastVideoPreflightOfferByRequestID.count > 32,
               let oldestRequestID = lastVideoPreflightOfferByRequestID.keys.first {
                lastVideoPreflightOfferByRequestID.removeValue(forKey: oldestRequestID)
            }
            if let pendingVideoStreamRequest,
               pendingVideoStreamRequest.requestId == offer.requestId {
                guard videoPreflightFailure == nil else {
                    AppleLog.warning(
                        "TrackerPeer",
                        "Ignoring late video preflight offer request=\(offer.requestId)"
                    )
                    return
                }
                resetVideoPreflightState()
            }
            videoPreflightPeer.start(
                requestID: offer.requestId,
                offerSDP: offer.sdp,
                iceServers: offer.iceServers
            )
            AppleLog.info(
                "TrackerPeer",
                "Starting consent-safe video link preflight request=\(offer.requestId)"
            )
        } catch {
            AppleLog.error(
                "TrackerPeer",
                "Invalid video preflight offer: \(error.localizedDescription)"
            )
        }
    }

    private func sendVideoPreflightAnswer(requestID: String, sdp: String) {
        let payload: [String: Any] = [
            "type": "video_preflight_answer",
            "requestId": requestID,
            "sdp": sdp,
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: payload) else {
            return
        }
        send(data)
    }

    private func recordVideoPreflightResult(
        requestID: String,
        routeKind: String,
        estimatedUplinkBps: Int64
    ) {
        videoPreflightWatchdogTask?.cancel()
        videoPreflightWatchdogTask = nil
        if pendingVideoStreamRequest?.requestId == requestID {
            videoPreflightRouteKind = routeKind
            videoPreflightEstimatedUplinkBps = estimatedUplinkBps
            videoPreflightFailure = nil
            selectedVideoQualityID = videoQualityChoices.first(where: {
                $0.capacity != "insufficient"
            })?.id
            AppleLog.info(
                "VideoApproval",
                "Approval ready request=\(requestID) route=\(routeKind) "
                    + "usableBps=\(estimatedUplinkBps) choices=\(videoQualityChoices.count) "
                    + "selected=\(selectedVideoQualityID ?? "none")"
            )
        }
        let payload: [String: Any] = [
            "type": "video_preflight_result",
            "requestId": requestID,
            "routeKind": routeKind,
            "estimatedUplinkBps": estimatedUplinkBps,
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: payload) else {
            return
        }
        send(data)
        AppleLog.info(
            "TrackerPeer",
            "Video preflight request=\(requestID) route=\(routeKind) usableBps=\(estimatedUplinkBps)"
        )
    }

    private func recordVideoPreflightFailure(requestID: String, reason: String) {
        videoPreflightWatchdogTask?.cancel()
        videoPreflightWatchdogTask = nil
        if pendingVideoStreamRequest?.requestId == requestID {
            videoPreflightFailure = reason
            videoPreflightRouteKind = nil
            videoPreflightEstimatedUplinkBps = nil
            selectedVideoQualityID = nil
        }
        AppleLog.warning(
            "TrackerPeer",
            "Video preflight failed request=\(requestID): \(reason)"
        )
    }

    private func resetVideoPreflightState() {
        videoPreflightRouteKind = nil
        videoPreflightEstimatedUplinkBps = nil
        videoPreflightFailure = nil
        selectedVideoQualityID = nil
    }

    private func startVideoPreflightWatchdog(requestID: String) {
        videoPreflightWatchdogTask?.cancel()
        videoPreflightWatchdogTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(12))
            guard
                !Task.isCancelled,
                let self,
                self.pendingVideoStreamRequest?.requestId == requestID,
                self.videoPreflightRouteKind == nil,
                self.videoPreflightFailure == nil
            else { return }
            self.videoPreflightPeer.cancel()
            self.recordVideoPreflightFailure(
                requestID: requestID,
                reason: "Link measurement did not start or complete within 12 seconds."
            )
        }
    }

    static func spokenEmailAddress(_ value: String) -> String {
        value.trimmingCharacters(in: .whitespacesAndNewlines).map { character in
            switch character {
            case "@": return "at"
            case ".": return "dot"
            case "-": return "dash"
            case "_": return "underscore"
            case "+": return "plus"
            default: return String(character).uppercased()
            }
        }.joined(separator: " ")
    }

    private func startLivenessTasks(generation: UUID) {
        heartbeatTask?.cancel()
        watchdogTask?.cancel()
        heartbeatTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(15))
                guard !Task.isCancelled, let self, generation == self.generation, self.connected else { return }
                let sequence = self.protocolState.nextHeartbeatSequence(sentAtMilliseconds: Self.nowMilliseconds)
                if let data = try? TrackerCoordinationWire.heartbeat(
                    client: self.client,
                    position: self.currentPosition,
                    sequence: sequence
                ) {
                    self.send(data)
                }
                self.sendManagedVideoPresence()
            }
        }
        watchdogTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(5))
                guard !Task.isCancelled, let self, generation == self.generation, self.connected else { return }
                let legacyImmediateAckRetry = self.legacyImmediateAckRetryEnabled()
                if let reason = self.protocolState.requiresReconnectForMissingAcknowledgement(
                    nowMilliseconds: Self.nowMilliseconds,
                    helloTimeoutMilliseconds: TrackerReconnectPolicy.helloAckTimeoutMilliseconds(
                        socketOpen: true,
                        legacyImmediateAckRetry: legacyImmediateAckRetry
                    ),
                    heartbeatTimeoutMilliseconds: TrackerReconnectPolicy.heartbeatAckTimeoutMilliseconds
                ) {
                    self.reconnect(reason: reason)
                    return
                }
            }
        }
    }

    private func socketClosed(generation: UUID, detail: String) {
        guard generation == self.generation, coordinationRequired else { return }
        receiveFailureTask?.cancel()
        receiveFailureTask = nil
        connected = false
        helloAcknowledged = false
        peerPresenceRevision &+= 1
        peerPresenceScanTask?.cancel()
        peerPresencePublishTask?.cancel()
        onlineIncidentPeer = nil
        heartbeatTask?.cancel()
        watchdogTask?.cancel()
        status = .degraded
        statusDetail = detail
        AppleLog.error("TrackerPeer", detail)
        scheduleReconnect(kind: .connectFailure)
    }

    private func socketFailed(generation: UUID, responseCode: Int?, detail: String) {
        guard generation == self.generation, coordinationRequired else { return }
        if responseCode == 401 || responseCode == 403 {
            trackerKnownUnavailable = true
            stopSocketOnly()
            status = .unavailable
            statusDetail = Self.reenrollmentRequiredStatusDetail
            AppleLog.error("TrackerPeer", statusDetail)
            recoverReauthenticationChallenge()
            return
        }
        socketClosed(generation: generation, detail: detail)
    }

    private func reconnect(reason: String) {
        guard coordinationRequired else { return }
        status = .degraded
        statusDetail = reason
        stopSocketOnly()
        scheduleReconnect(kind: .ackTimeout)
    }

    private func scheduleReconnect(kind: TrackerReconnectPolicy.RetryKind) {
        guard coordinationRequired, reconnectTask == nil else { return }
        let legacyImmediateAckRetry = legacyImmediateAckRetryEnabled()
        let jitterEnabled = TrackerReconnectPolicy.reconnectJitterEnabled(in: defaults)
        let delayMs = reconnectPolicy.takeRetryDelayMilliseconds(
            kind: kind,
            legacyImmediateAckRetry: legacyImmediateAckRetry,
            jitterEnabled: jitterEnabled,
            randomUnit: Double.random(in: 0..<1)
        )
        let delay = Duration.milliseconds(delayMs)
        AppleLog.info(
            "TrackerPeer",
            "Reconnecting in \(delayMs) ms kind=\(kind == .ackTimeout ? "ackTimeout" : "connectFailure") legacyImmediateAckRetry=\(legacyImmediateAckRetry) jitter=\(jitterEnabled) nextDelayMs=\(reconnectPolicy.nextDelayMilliseconds)"
        )
        reconnectTask = Task { [weak self] in
            try? await Task.sleep(for: delay)
            guard !Task.isCancelled, let self else { return }
            self.reconnectTask = nil
            self.connect()
        }
    }

    private func legacyImmediateAckRetryEnabled() -> Bool {
        defaults.bool(forKey: TrackerReconnectPolicy.legacyImmediateAckRetryDefaultsKey)
    }

    private func recoverReauthenticationChallenge() {
        authorizationRecoveryTask?.cancel()
        guard let baseURL = URL(string: trackerURLPrefix), !trackerAPIKey.isEmpty else { return }
        let url = baseURL.appendingPathComponent("api/v1/organization-config/current")
        var request = URLRequest(url: url)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.timeoutInterval = 20
        request.setValue(trackerAPIKey, forHTTPHeaderField: "X-SAR-Token")
        request.setValue(
            String(TrackerCoordinationClient.trackerFunctionalityRelease),
            forHTTPHeaderField: "X-R2C-Functionality-Release"
        )
        authorizationRecoveryTask = Task { @MainActor [weak self] in
            defer { self?.authorizationRecoveryTask = nil }
            do {
                let (data, response) = try await URLSession.shared.data(for: request)
                guard !Task.isCancelled,
                      let http = response as? HTTPURLResponse,
                      let url = TrackerReauthenticationChallenge.url(
                          fromHTTPError: data,
                          statusCode: http.statusCode
                      )
                else { return }
                self?.requireReauthentication(at: url)
                AppleLog.info(
                    "TrackerPeer",
                    "Recovered reauthentication challenge after HTTP \(http.statusCode) WebSocket rejection"
                )
            } catch {
                guard !Task.isCancelled else { return }
                AppleLog.error(
                    "TrackerPeer",
                    "Reauthentication challenge recovery failed: \(error.localizedDescription)"
                )
            }
        }
    }

    private func scheduleFallbackOwnership(remoteID: String) {
        fallbackTasks[remoteID]?.cancel()
        fallbackTasks[remoteID] = Task { [weak self] in
            try? await Task.sleep(for: .seconds(12))
            guard !Task.isCancelled, let self,
                  self.observedSightings[remoteID] != nil,
                  !self.helloAcknowledged
            else { return }
            if let event = self.protocolState.assignFallbackOwnership(remoteID: remoteID) {
                self.publish(event)
                AppleLog.info("TrackerPeer", "Fallback local ownership remoteId=\(remoteID)")
            }
        }
    }

    private func sendFirstSightingIfNeeded(remoteID: String) {
        guard connected, !firstSightingsSent.contains(remoteID),
              let sighting = observedSightings[remoteID],
              let data = try? TrackerCoordinationWire.firstSighting(client: client, sighting: sighting)
        else { return }
        send(data)
        firstSightingsSent.insert(remoteID)
    }

    private func replayFirstSightings() {
        for remoteID in observedSightings.keys.sorted() { sendFirstSightingIfNeeded(remoteID: remoteID) }
    }

    private func sendSightingIfEligible(_ sighting: TrackerCoordinationSighting) {
        guard connected else { return }
        let remoteID = sighting.identity.remoteID
        if !protocolState.isLocalOwner(remoteID: remoteID),
           let lastSent = lastSightingSentAt[remoteID],
           Date().timeIntervalSince(lastSent) < 3 {
            return
        }
        guard let data = try? TrackerCoordinationWire.sighting(client: client, sighting: sighting) else { return }
        send(data)
        lastSightingSentAt[remoteID] = Date()
    }

    func observeSEITraffic(
        remoteID: String,
        mappedID: String,
        latitude: Double,
        longitude: Double,
        altitudeMeters: Double?,
        relativeUpMeters: Double?,
        headingDegrees: Double?,
        sampledAt: Date,
        altitudeSampledAt: Date
    ) {
        guard coordinationRequired else { return }
        let identity = observedSightings[remoteID]?.identity ?? TrackerCoordinationIdentity(
            remoteID: remoteID,
            mappedID: mappedID,
            organization: "",
            model: "",
            ownerName: ""
        )
        let calibration = trafficAltitudeCalibrationByRemoteID[remoteID]
        let seiReportedAltitude = calibration?.reportedAltitudeMeters(
            relativeUpMeters: relativeUpMeters
        )
        sendTrafficPositionIfEligible(
            TrackerCoordinationSighting(
                identity: identity,
                droneTimestampMilliseconds: Int64(sampledAt.timeIntervalSince1970 * 1_000),
                latitude: latitude,
                longitude: longitude,
                altitudeMeters: seiReportedAltitude ?? altitudeMeters,
                headingDegrees: headingDegrees
            ),
            source: "sei",
            altitudeSampleTimestampMilliseconds: Int64(
                (seiReportedAltitude == nil ? altitudeSampledAt : sampledAt)
                    .timeIntervalSince1970 * 1_000
            )
        )
    }

    private func sendTrafficPositionIfEligible(
        _ sighting: TrackerCoordinationSighting,
        source: String,
        altitudeSampleTimestampMilliseconds: Int64? = nil
    ) {
        guard connected else { return }
        let key = "\(source)|\(sighting.identity.remoteID)"
        let now = Date()
        let sendInterval = trafficSendIntervalByKey[key] ?? 1
        if let lastSent = lastTrafficSentAtByKey[key], now.timeIntervalSince(lastSent) < sendInterval {
            return
        }
        let sequence = (trafficSequenceByKey[key] ?? 0) + 1
        guard let data = try? TrackerCoordinationWire.trafficPosition(
            client: client,
            sighting: sighting,
            source: source,
            sourceEpoch: trafficSourceEpoch,
            sequence: sequence,
            altitudeSampleTimestampMilliseconds: altitudeSampleTimestampMilliseconds,
            altitudeCalibration: trafficAltitudeCalibrationByRemoteID[sighting.identity.remoteID],
            proximityAlertDistanceFeet: proximityAlertDistanceFeet
        ) else { return }
        send(data)
        trafficSequenceByKey[key] = sequence
        lastTrafficSentAtByKey[key] = now
        let calibration = trafficAltitudeCalibrationByRemoteID[sighting.identity.remoteID]
        let mslAltitude = calibration?.normalizedMSLMeters(rawAltitudeMeters: sighting.altitudeMeters)
        let altitudeSample = altitudeSampleTimestampMilliseconds ?? sighting.droneTimestampMilliseconds
        let altitudeState = calibration?.state ?? "unconfirmed"
        let mslAltitudeText = mslAltitude.map { String($0) } ?? "null"
        let mslAltitudeAgeText = mslAltitude == nil
            ? "null"
            : String(max(0, Self.nowMilliseconds - altitudeSample))
        let correctionText = calibration?.correctionMeters.map { String($0) } ?? "null"
        let flightEpochText = calibration?.flightEpoch ?? "null"
        guard lastTrafficSentLogAtByKey[key].map({ now.timeIntervalSince($0) >= 5 }) ?? true else {
            return
        }
        lastTrafficSentLogAtByKey[key] = now
        let headingText = sighting.headingDegrees.map { String(format: "%.1f", $0) } ?? "null"
        let speedText = sighting.groundSpeedKnots.map { String($0) } ?? "null"
        AppleLog.info(
            "TrackerPeer",
            "Peer traffic sent remoteId=\(sighting.identity.remoteID) source=\(source) seq=\(sequence) sourceAgeMs=\(max(0, Self.nowMilliseconds - sighting.droneTimestampMilliseconds)) headingDeg=\(headingText) speedKt=\(speedText) altAgeMs=\(max(0, Self.nowMilliseconds - altitudeSample)) altState=\(altitudeState) mslAltM=\(mslAltitudeText) mslAltAgeMs=\(mslAltitudeAgeText) correctionM=\(correctionText) flightEpoch=\(flightEpochText) intervalMs=\(Int64(sendInterval * 1_000))"
        )
    }

    private func flushPendingConfirmations() {
        guard connected else { return }
        for (remoteID, identity) in pendingConfirmations {
            guard let data = try? TrackerCoordinationWire.droneConfirmed(client: client, identity: identity,
                replacing: pendingClaimReplacements[remoteID]) else { continue }
            send(data)
            let named = pendingClaimReplacements[remoteID]?.confirmedByGuid
            AppleLog.info(
                "TrackerPeer",
                "Sent pending drone confirmation remoteId=\(remoteID) replaceConfirmedBy=\(named?.isEmpty == false ? named! : "none")"
            )
        }
    }

    private func send(_ data: Data) {
        guard let text = String(data: data, encoding: .utf8) else { return }
        sendText(text)
    }

    private func sendText(_ text: String) {
        guard connected, let socket else { return }
        let currentGeneration = generation
        socket.send(.string(text)) { [weak self] error in
            guard let error else { return }
            Task { @MainActor [weak self] in
                guard let self, currentGeneration == self.generation else { return }
                self.socketClosed(
                    generation: currentGeneration,
                    detail: "Send failed: \(Self.errorDescription(error))"
                )
            }
        }
    }

    private func sendManagedVideoPresence(force: Bool = false) {
        guard
            connected,
            !managedVideoIncidentName.isEmpty
        else {
            return
        }
        let lastSent = lastSentThumbnailRevisionBySessionID
        let streamSnapshots: [AppleManagedVideoPresenceStreamSnapshot] = managedVideoStreams.map { stream in
            let source = managedVideoSourcesBySessionID[stream.sessionId]
            let width = source?.sourceWidth ?? stream.sourceWidth
            let height = source?.sourceHeight ?? stream.sourceHeight
            let frameRate = source?.sourceFrameRate ?? stream.sourceFps
            let includeThumbnail = ManagedVideoPresencePolicy.shouldIncludeThumbnailJpeg(
                revision: stream.thumbnailRevision,
                hasJpegBytes: stream.thumbnailJpegData.map { !$0.isEmpty } ?? false,
                lastSentRevision: lastSent[stream.sessionId]
            )
            return AppleManagedVideoPresenceStreamSnapshot(
                sessionId: stream.sessionId,
                droneDesignator: stream.droneDesignator,
                sourceWidth: width,
                sourceHeight: height,
                sourceFps: frameRate,
                sourceBitrateBps: stream.sourceBitrateBps,
                sourceSizeBytes: stream.sourceSizeBytes,
                sourceCodec: stream.mediaKind == "recording"
                    ? stream.sourceCodec
                    : (width > 0 ? "H264" : stream.sourceCodec),
                mediaKind: stream.mediaKind,
                recordedAt: stream.recordedAt,
                durationMs: stream.durationMs,
                thumbnailRevision: stream.thumbnailRevision,
                thumbnailJpegData: includeThumbnail ? stream.thumbnailJpegData : nil,
                includeThumbnailJpeg: includeThumbnail
            )
        }
        let snapshot = AppleManagedVideoPresenceSnapshot(
            remoteControlEnabled: remoteControlPreference.enabled,
            incidentName: managedVideoIncidentName,
            deviceName: AppleDeviceIdentity.displayName,
            timeZone: TimeZone.current.identifier,
            streams: streamSnapshots
        )
        let fingerprint = ManagedVideoPresencePolicy.fingerprint(
            remoteControlEnabled: snapshot.remoteControlEnabled,
            incidentName: snapshot.incidentName,
            streams: snapshot.streams.map {
                ManagedVideoPresencePolicy.StreamIdentity(
                    sessionId: $0.sessionId,
                    droneDesignator: $0.droneDesignator,
                    mediaKind: $0.mediaKind,
                    sourceWidth: $0.sourceWidth,
                    sourceHeight: $0.sourceHeight,
                    sourceFps: $0.sourceFps,
                    thumbnailRevision: $0.thumbnailRevision,
                    durationMs: $0.durationMs,
                    recordedAt: $0.recordedAt
                )
            }
        )
        let decision = ManagedVideoPresencePolicy.advertiseDecision(
            fingerprint: fingerprint,
            lastFingerprint: lastPresenceFingerprint,
            now: ProcessInfo.processInfo.systemUptime,
            lastSentAt: lastPresenceSentAt,
            inFlight: presenceSendInFlight,
            force: force
        )
        guard decision.startSend || decision.foldIntoInFlight else { return }
        if decision.foldIntoInFlight {
            presenceSendDirty = true
            return
        }
        presenceSendInFlight = true
        lastPresenceFingerprint = fingerprint
        lastPresenceSentAt = ProcessInfo.processInfo.systemUptime
        let socketBox = socket.map(PresenceSocketBox.init)
        let generation = generation
        let reportSendFailure: @Sendable (String) -> Void = { [weak self] description in
            Task { @MainActor [weak self] in
                guard let self, generation == self.generation else { return }
                self.socketClosed(
                    generation: generation,
                    detail: "Send failed: \(description)"
                )
            }
        }
        Task.detached(priority: .utility) { [weak self] in
            let prepared = Self.encodeManagedVideoPresence(snapshot)
            if let prepared, let socketBox {
                socketBox.task.send(.string(prepared.text)) { error in
                    guard let error else { return }
                    reportSendFailure(error.localizedDescription)
                }
            }
            let revisions = prepared?.sentRevisions ?? [:]
            let activeSessionIDs = Set(snapshot.streams.map(\.sessionId))
            await MainActor.run { [weak self] in
                guard let self else { return }
                if generation == self.generation {
                    for (sessionID, revision) in revisions {
                        self.lastSentThumbnailRevisionBySessionID[sessionID] = revision
                    }
                    self.lastSentThumbnailRevisionBySessionID = self.lastSentThumbnailRevisionBySessionID
                        .filter { activeSessionIDs.contains($0.key) }
                }
                self.presenceSendInFlight = false
                let dirty = self.presenceSendDirty
                self.presenceSendDirty = false
                if dirty {
                    self.sendManagedVideoPresence(force: true)
                }
            }
        }
    }

    private nonisolated static func encodeManagedVideoPresence(
        _ snapshot: AppleManagedVideoPresenceSnapshot
    ) -> (text: String, sentRevisions: [String: String])? {
        var streams: [[String: Any]] = []
        var sentRevisions: [String: String] = [:]
        for stream in snapshot.streams {
            var advertised: [String: Any] = [
                "sessionId": stream.sessionId,
                "droneDesignator": stream.droneDesignator,
                "sourceWidth": stream.sourceWidth,
                "sourceHeight": stream.sourceHeight,
                "sourceFps": stream.sourceFps,
                "sourceBitrateBps": stream.sourceBitrateBps,
                "sourceSizeBytes": stream.sourceSizeBytes,
                "sourceCodec": stream.sourceCodec,
                "mediaKind": stream.mediaKind,
                "durationMs": stream.durationMs,
                "thumbnailRevision": stream.thumbnailRevision,
            ]
            if let recordedAt = stream.recordedAt {
                advertised["recordedAt"] = recordedAt
            }
            if stream.includeThumbnailJpeg,
               let jpeg = stream.thumbnailJpegData,
               !jpeg.isEmpty {
                advertised["thumbnailJpegBase64"] = jpeg.base64EncodedString()
                sentRevisions[stream.sessionId] = stream.thumbnailRevision
            }
            streams.append(advertised)
        }
        let payload: [String: Any] = [
            "type": "video_stream_advertisement",
            "remoteControlEnabled": snapshot.remoteControlEnabled,
            "incidentName": snapshot.incidentName,
            "deviceName": snapshot.deviceName,
            "timeZone": snapshot.timeZone,
            "streams": streams,
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: payload),
              let text = String(data: data, encoding: .utf8)
        else { return nil }
        return (text, sentRevisions)
    }

    func caltopoCameraMetadata(droneDesignator: String) -> CaltopoCameraMetadata? {
        let normalized = droneDesignator.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty,
              let stream = managedVideoStreams.first(where: {
                  $0.mediaKind == "live" &&
                  $0.droneDesignator.trimmingCharacters(in: .whitespacesAndNewlines)
                      .localizedCaseInsensitiveCompare(normalized) == .orderedSame
              }),
              let tabletURL = TrackerTabletLink.shortURL(
                  trackerURLPrefix: trackerURLPrefix,
                  tabletName: AppleDeviceIdentity.displayName
              )
        else { return nil }
        let thumbnailURL = stream.thumbnailRevision.isEmpty ? nil :
            TrackerTabletLink.thumbnailURL(
                trackerURLPrefix: trackerURLPrefix,
                tabletName: AppleDeviceIdentity.displayName,
                streamSessionID: stream.sessionId,
                thumbnailRevision: stream.thumbnailRevision
            )
        let cameraTelemetry = managedVideoSourcesBySessionID[stream.sessionId]?
            .freshDJICameraTelemetry()
        return CaltopoCameraMetadata(
            externalURL: tabletURL,
            thumbnailURL: thumbnailURL,
            azimuthDegrees: cameraTelemetry?.cameraAzimuthDegrees,
            tiltDegrees: cameraTelemetry?.tiltDegrees,
            horizontalFovDegrees: cameraTelemetry?.horizontalFovDegrees,
            verticalFovDegrees: cameraTelemetry?.verticalFovDegrees
        )
    }

    func djiCameraTelemetry(droneDesignator: String) -> AppleDJICameraTelemetry? {
        let normalized = droneDesignator.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty,
              let stream = managedVideoStreams.first(where: {
                  $0.mediaKind == "live" &&
                  $0.droneDesignator.trimmingCharacters(in: .whitespacesAndNewlines)
                      .localizedCaseInsensitiveCompare(normalized) == .orderedSame
              })
        else { return nil }
        return managedVideoSourcesBySessionID[stream.sessionId]?.freshDJICameraTelemetry()
    }

    func capturedVideoURL(
        matching designators: [String],
        trackStartedAt: Date,
        trackEndedAt: Date
    ) -> URL? {
        var recordings = Array(managedVideoRecordingsBySessionID.values)
        let knownSessionIDs = Set(recordings.map(\.sessionId))
        recordings += AppleManagedVideoRecordingCatalog.snapshot(
            sessionStartedAt: managedVideoIncidentStartedAt
        ).filter { !knownSessionIDs.contains($0.sessionId) }
        guard let match = ManagedVideoRecordingIdentity.recording(
            matching: designators,
            trackStartedAt: trackStartedAt,
            trackEndedAt: trackEndedAt,
            candidates: recordings.map {
                ManagedVideoRecordingIdentity.Candidate(
                    sessionID: $0.sessionId,
                    designator: $0.droneDesignator,
                    startedAt: $0.startedAt,
                    endedAt: $0.recordedAt
                )
            }
        ) else { return nil }
        return TrackerTabletLink.recordingShortURL(
            trackerURLPrefix: trackerURLPrefix,
            tabletName: AppleDeviceIdentity.displayName,
            sessionID: match.sessionID
        )
    }

    /// Forwarded protocol state: true when this tablet owns the flight.
    func isLocalOwner(remoteID: String) -> Bool {
        protocolState.isLocalOwner(remoteID: remoteID)
    }

    private static let peerVideoDeviceLimit = 16
    private static let peerVideoRecordingsPerDeviceLimit = 64

    /// Stores a peer's recording presence (deviceName + streams). Replaces that device's entry.
    private func notePeerVideoAdvertisement(_ object: [String: Any]) {
        let deviceName = (object["deviceName"] as? String ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !deviceName.isEmpty,
              deviceName.localizedCaseInsensitiveCompare(AppleDeviceIdentity.displayName) != .orderedSame,
              let streams = object["streams"] as? [[String: Any]]
        else { return }
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        let plain = ISO8601DateFormatter()
        let recordings: [ApplePeerVideoRecording] = streams.compactMap { stream in
            guard (stream["mediaKind"] as? String) == "recording",
                  let sessionId = stream["sessionId"] as? String, !sessionId.isEmpty,
                  let recordedText = stream["recordedAt"] as? String,
                  let recordedAt = fractional.date(from: recordedText) ?? plain.date(from: recordedText)
            else { return nil }
            let durationMs = (stream["durationMs"] as? NSNumber)?.int64Value ?? 0
            return ApplePeerVideoRecording(
                sessionId: sessionId,
                droneDesignator: stream["droneDesignator"] as? String ?? "",
                startedAt: recordedAt.addingTimeInterval(-Double(max(0, durationMs)) / 1_000),
                recordedAt: recordedAt
            )
        }
        .suffix(Self.peerVideoRecordingsPerDeviceLimit).map { $0 }
        if recordings.isEmpty {
            peerManagedVideoRecordingsByDevice.removeValue(forKey: deviceName)
            return
        }
        if peerManagedVideoRecordingsByDevice[deviceName] == nil,
           peerManagedVideoRecordingsByDevice.count >= Self.peerVideoDeviceLimit,
           let oldest = peerManagedVideoRecordingsByDevice.min(by: {
               ($0.value.map(\.recordedAt).max() ?? .distantPast)
                   < ($1.value.map(\.recordedAt).max() ?? .distantPast)
           })?.key {
            peerManagedVideoRecordingsByDevice.removeValue(forKey: oldest)
        }
        peerManagedVideoRecordingsByDevice[deviceName] = recordings
    }

    /// Short recording URL for a peer-hosted recording of this flight, from in-memory presence only.
    func peerCapturedVideoURL(
        matching designators: [String],
        trackStartedAt: Date,
        trackEndedAt: Date
    ) -> URL? {
        for (deviceName, recordings) in peerManagedVideoRecordingsByDevice {
            guard let match = ManagedVideoRecordingIdentity.recording(
                matching: designators,
                trackStartedAt: trackStartedAt,
                trackEndedAt: trackEndedAt,
                candidates: recordings.map {
                    ManagedVideoRecordingIdentity.Candidate(
                        sessionID: $0.sessionId,
                        designator: $0.droneDesignator,
                        startedAt: $0.startedAt,
                        endedAt: $0.recordedAt
                    )
                }
            ) else { continue }
            if let url = TrackerTabletLink.recordingShortURL(
                trackerURLPrefix: trackerURLPrefix,
                tabletName: deviceName,
                sessionID: match.sessionID
            ) { return url }
        }
        return nil
    }

    private func publish(_ event: TrackerCoordinationEvent) {
        switch event {
        case let .ownershipChanged(remoteID, ownerZoneID, localOwner, alertEligible):
            let key = "\(remoteID)|\(ownerZoneID)|\(localOwner)|\(alertEligible)"
            if key != lastOwnershipLogKey {
                lastOwnershipLogKey = key
                AppleLog.info(
                    "TrackerPeer",
                    "Ownership remoteId=\(remoteID) ownerZoneId=\(ownerZoneID) local=\(localOwner) alertEligible=\(alertEligible)"
                )
            }
        case let .ownerExpired(remoteID):
            AppleLog.info("TrackerPeer", "Owner expired remoteId=\(remoteID)")
        case let .peersUpdated(peers):
            AppleLog.info("TrackerPeer", "Peer zones updated count=\(peers.count)")
        case let .relaySighting(relay):
            AppleLog.info(
                "TrackerPeer",
                "Relay sighting remoteId=\(relay.remoteID) fromZoneId=\(relay.sourceZoneID)"
            )
        case let .peerTrafficPosition(traffic):
            let now = Self.nowMilliseconds
            let logKey = "\(traffic.sourceZoneID)|\(traffic.source)|\(traffic.remoteID)"
            let logDate = Date()
            guard lastTrafficShadowLogAtByKey[logKey].map({ logDate.timeIntervalSince($0) >= 5 }) ?? true else {
                break
            }
            lastTrafficShadowLogAtByKey[logKey] = logDate
            let mslAltitudeText = traffic.mslAltitudeMeters.map { String($0) } ?? "null"
            let mslAltitudeAgeText = traffic.mslAltitudeSampleTimestampMilliseconds
                .map { String(max(0, now - $0)) } ?? "null"
            let correctionText = traffic.altitudeCorrectionMeters.map { String($0) } ?? "null"
            let demResolutionText = traffic.demResolutionMeters.map { String($0) } ?? "null"
            let incidentPadText = traffic.incidentPadFeet.map { String($0) } ?? "null"
            let nearestDistanceText = traffic.shadowNearestDistanceMeters.map { String($0) } ?? "null"
            let schedulingPadText = traffic.shadowSchedulingPadFeet.map { String($0) } ?? "null"
            let headingText = traffic.headingDegrees.map { String(format: "%.1f", $0) } ?? "null"
            let speedText = traffic.groundSpeedKnots.map { String($0) } ?? "null"
            AppleLog.info(
                "TrackerPeer",
                "Peer traffic shadow remoteId=\(traffic.remoteID) source=\(traffic.source) fromZoneId=\(traffic.sourceZoneID) seq=\(traffic.sequence) sourceAgeMs=\(max(0, now - traffic.sampleTimestampMilliseconds)) trackerAgeMs=\(max(0, now - traffic.trackerReceivedTimestampMilliseconds)) headingDeg=\(headingText) speedKt=\(speedText) altAgeMs=\(max(0, now - (traffic.altitudeSampleTimestampMilliseconds ?? traffic.sampleTimestampMilliseconds))) altState=\(traffic.altitudeCalibrationState) mslAltM=\(mslAltitudeText) mslAltAgeMs=\(mslAltitudeAgeText) correctionM=\(correctionText) demSource=\(traffic.demSource) demResolutionM=\(demResolutionText) incidentPadFt=\(incidentPadText) nearestDistanceM=\(nearestDistanceText) schedulingPadFt=\(schedulingPadText) shadowIntervalMs=\(traffic.shadowIntervalMilliseconds ?? 0)"
            )
        case let .trafficSchedule(schedule):
            guard schedule.sourceEpoch == trafficSourceEpoch else { break }
            let key = "\(schedule.source)|\(schedule.remoteID)"
            let previousInterval = trafficSendIntervalByKey[key]
            trafficSendIntervalByKey[key] = TimeInterval(schedule.intervalMilliseconds) / 1_000
            guard previousInterval != trafficSendIntervalByKey[key] else { break }
            let incidentPadText = schedule.incidentPadFeet.map { String($0) } ?? "null"
            let nearestDistanceText = schedule.nearestDistanceMeters.map { String($0) } ?? "null"
            let schedulingPadText = schedule.schedulingPadFeet.map { String($0) } ?? "null"
            AppleLog.info(
                "TrackerPeer",
                "Peer traffic schedule remoteId=\(schedule.remoteID) source=\(schedule.source) seq=\(schedule.sequence) intervalMs=\(schedule.intervalMilliseconds) incidentPadFt=\(incidentPadText) nearestDistanceM=\(nearestDistanceText) schedulingPadFt=\(schedulingPadText)"
            )
        default:
            break
        }
        eventContinuation.yield(event)
    }

    private func stopTransport() {
        remoteMediaConsent.reset()
        for task in recordingUploadTasks.values { task.cancel() }
        recordingUploadTasks.removeAll()
        recordingUploadGrants.removeAll()
        approvedRecordingUploadsByRequestID.removeAll()
        remoteControlledVideoRequests.removeAll()
        standbyTask?.cancel()
        standbyTask = nil
        reconnectTask?.cancel()
        reconnectTask = nil
        authorizationRecoveryTask?.cancel()
        authorizationRecoveryTask = nil
        trackerSilenceTask?.cancel()
        trackerSilenceTask = nil
        coordinationAttemptStartedAtMilliseconds = 0
        for requestID in Array(mediaPeersByRequestID.keys) {
            stopLocalMediaSession(requestID: requestID)
        }
        approvedVideoStreamRequests.removeAll()
        for task in sourceEndGraceTasks.values { task.cancel() }
        sourceEndGraceTasks.removeAll()
        stopSocketOnly()
        peers = []
        organizationConfigSyncInProgress = false
        reconnectPolicy.reset()
        resetAcknowledgements()
    }

    private func stopSocketOnly() {
        videoPreflightPeer.cancel()
        generation = UUID()
        connected = false
        helloAcknowledged = false
        peerPresenceRevision &+= 1
        peerPresenceScanTask?.cancel()
        peerPresencePublishTask?.cancel()
        onlineIncidentPeer = nil
        receiveTask?.cancel()
        receiveFailureTask?.cancel()
        heartbeatTask?.cancel()
        watchdogTask?.cancel()
        receiveTask = nil
        receiveFailureTask = nil
        heartbeatTask = nil
        watchdogTask = nil
        socket?.cancel(with: .goingAway, reason: nil)
        socket = nil
        session?.invalidateAndCancel()
        session = nil
        socketDelegate = nil
    }

    private var missingConfigurationDescription: String {
        if trackerURLPrefix.isEmpty || trackerAPIKey.isEmpty { return "Tracker URL or API key missing" }
        if mapID.isEmpty { return "Select the incident Map ID for coordination" }
        return "Tracker coordination not configured"
    }

    private func resetAcknowledgements() {
        helloAcknowledgedAtMilliseconds = 0
        heartbeatAcknowledgedAtMilliseconds = 0
        heartbeatSequenceAcknowledged = 0
    }

    private static func elapsedText(since milliseconds: Int64) -> String {
        let seconds = max(0, (nowMilliseconds - milliseconds) / 1_000)
        if seconds < 60 { return "\(seconds) sec" }
        let minutes = seconds / 60
        if minutes < 60 { return "\(minutes) min" }
        return "\(minutes / 60) hr"
    }

    private static func errorDescription(_ error: Error) -> String {
        let value = error as NSError
        return "\(value.localizedDescription) [\(value.domain) \(value.code)]"
    }

    private static var nowMilliseconds: Int64 { Int64(Date().timeIntervalSince1970 * 1_000) }

    private static func trackerIdentity(_ identity: RidAircraftIdentity) -> TrackerCoordinationIdentity {
        TrackerCoordinationIdentity(
            remoteID: identity.remoteID,
            mappedID: identity.mappedID,
            organization: identity.organization,
            model: identity.droneDescription,
            ownerName: identity.pilotCallsign
        )
    }

    private static func makeClient(mapID: String, zoneID: String, zoneName: String) -> TrackerCoordinationClient {
        let version = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0"
        let build = Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "0") ?? 0
        return TrackerCoordinationClient(
            mapID: mapID,
            zoneID: zoneID,
            name: zoneName,
            deviceModel: AppleDeviceIdentity.modelName,
            platform: "ios",
            appVersion: "\(version)(\(build))",
            appVersionCode: build
        )
    }
}

private final class AppleTrackerWebSocketDelegate: NSObject, URLSessionWebSocketDelegate, @unchecked Sendable {
    private let onOpen: @Sendable () -> Void
    private let onClose: @Sendable (Int, String) -> Void
    private let onFailure: @Sendable (Int?, String) -> Void
    private let terminalLock = NSLock()
    private var terminalDelivered = false

    init(
        onOpen: @escaping @Sendable () -> Void,
        onClose: @escaping @Sendable (Int, String) -> Void,
        onFailure: @escaping @Sendable (Int?, String) -> Void
    ) {
        self.onOpen = onOpen
        self.onClose = onClose
        self.onFailure = onFailure
    }

    func urlSession(
        _ session: URLSession,
        webSocketTask: URLSessionWebSocketTask,
        didOpenWithProtocol protocol: String?
    ) {
        onOpen()
    }

    func urlSession(
        _ session: URLSession,
        webSocketTask: URLSessionWebSocketTask,
        didCloseWith closeCode: URLSessionWebSocketTask.CloseCode,
        reason: Data?
    ) {
        guard claimTerminalCallback() else { return }
        onClose(Int(closeCode.rawValue), reason.flatMap { String(data: $0, encoding: .utf8) } ?? "")
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        didCompleteWithError error: Error?
    ) {
        let responseCode = (task.response as? HTTPURLResponse)?.statusCode
        guard error != nil || (responseCode != nil && responseCode != 101),
              claimTerminalCallback()
        else { return }
        let detail: String
        if let responseCode {
            let reason = HTTPURLResponse.localizedString(forStatusCode: responseCode)
            detail = "HTTP \(responseCode) \(reason)"
        } else if let error {
            let value = error as NSError
            detail = "\(value.localizedDescription) [\(value.domain) \(value.code)]"
        } else {
            detail = "Tracker connection failed"
        }
        onFailure(responseCode, detail)
    }

    private func claimTerminalCallback() -> Bool {
        terminalLock.lock()
        defer { terminalLock.unlock() }
        guard !terminalDelivered else { return false }
        terminalDelivered = true
        return true
    }
}
