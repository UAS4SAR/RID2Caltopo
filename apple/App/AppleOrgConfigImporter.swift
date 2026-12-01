import Foundation
import R2CCore
import Security
import SwiftUI
import UniformTypeIdentifiers
import Vision
import VisionKit

struct AppleStoredOperationalProfile: Codable, Sendable {
    let profileID: String
    let displayName: String
    let profileType: String
    let enabled: Bool
    let organizationName: String
    let incident: String
    let operationalPeriod: String
    let trackFolder: String
    let teamID: String
    let trackerURLPrefix: String
    let trackerAPIKey: String
    let domainAndPort: String
    let mapID: String
    let mapTitle: String
    let credentialID: String
    let credentialSecret: String
    let autoConnect: Bool
    let expiresAtEpochMilliseconds: Int64
    let quietRemoveOnExpiry: Bool
    let connectKey: String?
}

struct AppleOperationalProfileOption: Identifiable, Equatable {
    let id: String
    let credentialLabel: String
    let description: String
    let expiresAt: Date?
    var isMutualAid: Bool = false
}

@MainActor
final class AppleCaltopoProfileLifecycle: ObservableObject {
    static let shared = AppleCaltopoProfileLifecycle()
    @Published private(set) var activeProfileID: String
    @Published private(set) var mutualAidDisplayName: String?
    @Published private(set) var mutualAidExpiresAt: Date?
    @Published private(set) var availableProfiles: [AppleOperationalProfileOption] = []

    private var operationRevision = 0
    private func beginOperation() -> Int { operationRevision += 1; return operationRevision }
    private func requireOperation(_ revision: Int) throws {
        guard operationRevision == revision else { throw CancellationError() }
    }

    private let defaults: UserDefaults
    private static let service = "org.ncssar.RID2CaltopoApple.caltopo-profiles"
    private static let homeAccount = "profile.home"
    private static let mutualAidAccount = "profile.mutual-aid"
    private static let activeKey = "caltopoProfiles.activeID"

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        activeProfileID = defaults.string(forKey: Self.activeKey) ?? ""
        if let profile = try? Self.load(account: Self.mutualAidAccount) {
            mutualAidDisplayName = profile.displayName
            mutualAidExpiresAt = profile.expiresAtEpochMilliseconds > 0
                ? Date(timeIntervalSince1970: Double(profile.expiresAtEpochMilliseconds) / 1_000)
                : nil
        }
        refreshPublishedProfiles()
    }

    func resetPersistedState() async {
        _ = try? await CredentialMutationGate.shared.run { [self] in
            let revision = beginOperation()
            try? await Self.delete(account: Self.homeAccount)
            guard revision == operationRevision else { return }
            try? await Self.delete(account: Self.mutualAidAccount)
            guard revision == operationRevision else { return }
            defaults.removeObject(forKey: Self.activeKey)
            activeProfileID = ""
            mutualAidDisplayName = nil
            mutualAidExpiresAt = nil
            availableProfiles = []

        }
    }

    var activeCredentialLabel: String {
        availableProfiles.first(where: { $0.id == activeProfileID })?.credentialLabel
            ?? "No Teams credentials"
    }

    func captureHome(
        org: AppleOrgConfigSettings,
        caltopo: AppleCaltopoSettings,
        expectedRevision: Int? = nil
    ) async throws {
        try await CredentialMutationGate.shared.run { [self] in
            let revision = expectedRevision ?? beginOperation()
            try requireOperation(revision)
            let configuration = caltopo.configuration
            let profile = AppleStoredOperationalProfile(
                profileID: "home",
                displayName: org.organizationName.isEmpty ? "Home" : org.organizationName,
                profileType: "HOME",
                enabled: configuration.enabled,
                organizationName: org.organizationName,
                incident: org.incident,
                operationalPeriod: org.operationalPeriod,
                trackFolder: org.trackFolder,
                teamID: configuration.teamID.isEmpty ? org.teamID : configuration.teamID,
                trackerURLPrefix: org.trackerURLPrefix,
                trackerAPIKey: org.trackerAPIKey,
                domainAndPort: configuration.domainAndPort,
                mapID: "",
                mapTitle: "",
                credentialID: configuration.credentialID,
                credentialSecret: configuration.credentialSecret,
                autoConnect: false,
                expiresAtEpochMilliseconds: 0,
                quietRemoveOnExpiry: false,
                connectKey: configuration.connectKey
            )
            let token = org.trackerAPIKey, prefix = org.trackerURLPrefix
            try await Self.store(profile, account: Self.homeAccount, isCurrent: {
                self.operationRevision == revision && org.trackerAPIKey == token &&
                    org.trackerURLPrefix == prefix && caltopo.configuration == configuration
            })
            try requireOperation(revision)
            setActive("home")
            refreshPublishedProfiles()

        }
    }

    func install(
        _ profile: MutualAidSharedProfile,
        org: AppleOrgConfigSettings,
        caltopo: AppleCaltopoSettings,
        expectedRevision: Int? = nil
    ) async throws -> Bool {
        return try await CredentialMutationGate.shared.run { [self] in
            let revision = expectedRevision ?? beginOperation()
            try requireOperation(revision)
            if (try? Self.load(account: Self.homeAccount)) == nil {
                try await captureHome(org: org, caltopo: caltopo, expectedRevision: revision)
            }
            let stored = AppleStoredOperationalProfile(
                profileID: profile.profileID,
                displayName: profile.displayName,
                profileType: "MUTUAL_AID",
                enabled: true,
                organizationName: profile.sourceLabel,
                incident: profile.incident,
                operationalPeriod: profile.operationalPeriod,
                trackFolder: profile.trackFolder,
                teamID: profile.teamID,
                trackerURLPrefix: profile.trackerURLPrefix,
                trackerAPIKey: profile.trackerAPIKey,
                domainAndPort: profile.domainAndPort,
                mapID: profile.targetMapID,
                mapTitle: profile.targetMapTitle.isEmpty ? profile.displayName : profile.targetMapTitle,
                credentialID: profile.credentialID,
                credentialSecret: profile.credentialSecret,
                autoConnect: profile.autoConnect,
                expiresAtEpochMilliseconds: profile.expiresAtEpochMilliseconds,
                quietRemoveOnExpiry: profile.quietRemoveOnExpiry,
                connectKey: profile.connectKey
            )
            try await Self.store(stored, account: Self.mutualAidAccount, isCurrent: { self.operationRevision == revision })
            try requireOperation(revision)
            mutualAidDisplayName = stored.displayName
            mutualAidExpiresAt = stored.expiresAtEpochMilliseconds > 0
                ? Date(timeIntervalSince1970: Double(stored.expiresAtEpochMilliseconds) / 1_000)
                : nil
            let unexpired = stored.expiresAtEpochMilliseconds <= 0
                || Int64(Date().timeIntervalSince1970 * 1_000) < stored.expiresAtEpochMilliseconds
            if unexpired {
                setActive(stored.profileID)
            }
            refreshPublishedProfiles()
            return unexpired

        }
    }

    @discardableResult
    func activate(
        profileID: String,
        org: AppleOrgConfigSettings,
        caltopo: AppleCaltopoSettings,
        now: Date = Date(),
        expectedRevision: Int? = nil
    ) async throws -> Bool {
        return try await CredentialMutationGate.shared.run { [self] in
            let revision = expectedRevision ?? beginOperation()
            try requireOperation(revision)
            let account = profileID == "home" ? Self.homeAccount : Self.mutualAidAccount
            let profile = try Self.load(account: account)
            guard profile.profileID == profileID else { return false }
            if profile.expiresAtEpochMilliseconds > 0,
               Int64(now.timeIntervalSince1970 * 1_000) >= profile.expiresAtEpochMilliseconds {
                _ = try await removeExpired(org: org, caltopo: caltopo, now: now, expectedRevision: revision)
                return false
            }
            try await applyProfile(profile, org: org, caltopo: caltopo,
                                   connectMap: profile.profileType == "MUTUAL_AID", revision: revision)
            setActive(profile.profileID)
            refreshPublishedProfiles(now: now)
            AppleLog.info(
                "OrgConfig",
                "Activated operational profile id='\(profile.profileID)' type='\(profile.profileType)'"
            )
            return true

        }
    }

    @discardableResult
    func restoreActive(
        org: AppleOrgConfigSettings,
        caltopo: AppleCaltopoSettings,
        now: Date = Date(),
        expectedRevision: Int? = nil
    ) async throws -> Bool {
        return try await CredentialMutationGate.shared.run { [self] in
            let revision = expectedRevision ?? beginOperation()
            try requireOperation(revision)
            guard !activeProfileID.isEmpty, activeProfileID != "home",
                  let mutualAid = try? Self.load(account: Self.mutualAidAccount),
                  mutualAid.profileID == activeProfileID
            else { return false }
            if mutualAid.expiresAtEpochMilliseconds > 0,
               Int64(now.timeIntervalSince1970 * 1_000) >= mutualAid.expiresAtEpochMilliseconds {
                return try await removeExpired(org: org, caltopo: caltopo, now: now, expectedRevision: revision)
            }
            try await applyProfile(mutualAid, org: org, caltopo: caltopo, connectMap: true, revision: revision)
            return true

        }
    }

    @discardableResult
    func removeExpired(
        org: AppleOrgConfigSettings,
        caltopo: AppleCaltopoSettings,
        now: Date = Date(),
        expectedRevision: Int? = nil
    ) async throws -> Bool {
        return try await CredentialMutationGate.shared.run { [self] in
            let revision = expectedRevision ?? beginOperation()
            try requireOperation(revision)
            guard let mutualAid = try? Self.load(account: Self.mutualAidAccount),
                  mutualAid.expiresAtEpochMilliseconds > 0,
                  Int64(now.timeIntervalSince1970 * 1_000) >= mutualAid.expiresAtEpochMilliseconds
            else { return false }
            if activeProfileID == mutualAid.profileID {
                // Expiry stops Teams publication even if Keychain is locked.
                caltopo.suspendExpiredTeamsPublication()
                guard let home = try? Self.load(account: Self.homeAccount) else {
                    throw NSError(domain: "OperationalProfile", code: 2,
                        userInfo: [NSLocalizedDescriptionKey: "Home credentials are unavailable. Expired access is disconnected and its saved profile has been preserved."])
                }
                try await applyProfile(home, org: org, caltopo: caltopo, connectMap: false, revision: revision)
                setActive(home.profileID)
            }
            try await Self.delete(account: Self.mutualAidAccount)
            try requireOperation(revision)
            mutualAidDisplayName = nil
            mutualAidExpiresAt = nil
            refreshPublishedProfiles(now: now)
            AppleLog.info(
                "OrgConfig",
                "Removed expired mutual-aid profile id='\(mutualAid.profileID)' quiet=\(mutualAid.quietRemoveOnExpiry)"
            )
            return true

        }
    }

    @discardableResult
    func removeMutualAid(profileID: String, org: AppleOrgConfigSettings,
                         caltopo: AppleCaltopoSettings, expectedRevision: Int? = nil) async throws -> Bool {
        return try await CredentialMutationGate.shared.run { [self] in
            let revision = expectedRevision ?? beginOperation()
            try requireOperation(revision)
            guard let profile = try? Self.load(account: Self.mutualAidAccount),
                  profile.profileID == profileID, profile.profileType == "MUTUAL_AID"
            else { return false }
            // Restore Home before deleting the active profile so a restore failure retains it.
            if activeProfileID == profileID {
                guard try await activate(profileID: "home", org: org, caltopo: caltopo, expectedRevision: revision) else { return false }
            }
            try await Self.delete(account: Self.mutualAidAccount)
            try requireOperation(revision)
            mutualAidDisplayName = nil
            mutualAidExpiresAt = nil
            refreshPublishedProfiles()
            AppleLog.info("OrgConfig", "Removed mutual-aid profile id='\(profileID)'")
            return true

        }
    }

    private func applyProfile(_ profile: AppleStoredOperationalProfile,
                              org: AppleOrgConfigSettings, caltopo: AppleCaltopoSettings,
                              connectMap: Bool, revision: Int) async throws {
        try requireOperation(revision)
        try await PrivateCredentialStore.live.storeBatch([
            (AppleOrgConfigSettings.trackerCredentialStoreKey,
             profile.trackerAPIKey.isEmpty ? nil : Data(profile.trackerAPIKey.utf8)),
            (AppleCaltopoSettings.credentialStoreKey,
             profile.credentialSecret.isEmpty ? nil : Data(profile.credentialSecret.utf8))])
        try requireOperation(revision)
        try await org.apply(storedProfile: profile, credentialsAlreadyStored: true)
        try await caltopo.apply(storedProfile: profile, connectMap: connectMap, credentialsAlreadyStored: true)
        try requireOperation(revision)
    }

    private func setActive(_ profileID: String) {
        activeProfileID = profileID
        defaults.set(profileID, forKey: Self.activeKey)
    }

    private func refreshPublishedProfiles(now: Date = Date()) {
        var options: [AppleOperationalProfileOption] = []
        if let home = try? Self.load(account: Self.homeAccount),
           !home.credentialID.isEmpty, !home.credentialSecret.isEmpty {
            options.append(Self.option(for: home))
        }
        if let mutualAid = try? Self.load(account: Self.mutualAidAccount),
           mutualAid.expiresAtEpochMilliseconds <= 0
            || Int64(now.timeIntervalSince1970 * 1_000) < mutualAid.expiresAtEpochMilliseconds {
            options.append(Self.option(for: mutualAid))
        }
        availableProfiles = options
    }

    private static func option(for profile: AppleStoredOperationalProfile) -> AppleOperationalProfileOption {
        let fallback = profile.profileType == "HOME" ? "Home" : "Organization"
        let base = [profile.organizationName, profile.displayName]
            .first(where: { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty })?
            .trimmingCharacters(in: .whitespacesAndNewlines) ?? fallback
        let label = profile.profileType == "MUTUAL_AID" && !base.uppercased().hasSuffix("-MA")
            ? "\(base)-MA"
            : base
        let expiry = profile.expiresAtEpochMilliseconds > 0
            ? Date(timeIntervalSince1970: Double(profile.expiresAtEpochMilliseconds) / 1_000)
            : nil
        return AppleOperationalProfileOption(
            id: profile.profileID,
            credentialLabel: label,
            description: profile.profileType == "MUTUAL_AID" ? "Organization" : "Home organization",
            expiresAt: expiry,
            isMutualAid: profile.profileType == "MUTUAL_AID"
        )
    }

    private static var profileMutationRevision = 0
    private static var profileKeyRevisions: [String: Int] = [:]
    private static var preparedProfiles: [String: AppleStoredOperationalProfile] = [:]

    static func prepareProfiles() async throws {
        let revision = profileMutationRevision
        let keys = [homeAccount, mutualAidAccount].map { PrivateCredentialStore.Key(service, $0) }
        let profiles = try await Task.detached(priority: .userInitiated) {
            var result: [String: AppleStoredOperationalProfile] = [:]
            for key in keys {
                if let data = PrivateCredentialStore.live.cached(key) {
                    result[key.account] = try JSONDecoder().decode(AppleStoredOperationalProfile.self, from: data)
                }
            }
            return result
        }.value
        guard revision == profileMutationRevision else { throw CancellationError() }
        preparedProfiles = profiles
    }

    private static func load(account: String) throws -> AppleStoredOperationalProfile {
        guard let profile = preparedProfiles[account] else {
            throw NSError(domain: NSOSStatusErrorDomain, code: Int(errSecItemNotFound))
        }
        return profile
    }

    private static func store(_ profile: AppleStoredOperationalProfile, account: String,
                              isCurrent: @MainActor () -> Bool) async throws {
        let data = try await Task.detached(priority: .utility) { try JSONEncoder().encode(profile) }.value
        try Task.checkCancellation()
        guard isCurrent() else { throw CancellationError() }
        profileMutationRevision += 1
        let revision = (profileKeyRevisions[account] ?? 0) + 1
        profileKeyRevisions[account] = revision
        try await PrivateCredentialStore.live.store(data, for: .init(service, account))
        guard revision == profileKeyRevisions[account] else { throw CancellationError() }
        preparedProfiles[account] = profile
    }

    private static func delete(account: String) async throws {
        profileMutationRevision += 1
        let revision = (profileKeyRevisions[account] ?? 0) + 1
        profileKeyRevisions[account] = revision
        try await PrivateCredentialStore.live.store(nil, for: .init(service, account))
        guard revision == profileKeyRevisions[account] else { throw CancellationError() }
        preparedProfiles.removeValue(forKey: account)
    }

}

@MainActor
final class AppleOrgConfigSettings: ObservableObject {
    @Published private(set) var organizationName: String
    @Published private(set) var droneOwnership: String
    private var ownershipRecords: [String: DroneOwnershipPolicy.Record] = [:]
    @Published private(set) var incident: String
    @Published private(set) var operationalPeriod: String
    @Published private(set) var trackFolder: String
    @Published private(set) var teamID: String
    @Published private(set) var trackerURLPrefix: String
    @Published private(set) var faaProxyURL: String
    @Published private(set) var trackerEnrollmentURL: String
    @Published private(set) var usePeers: Bool
    @Published private(set) var standaloneR2CCoordinationEnabled: Bool
    @Published private(set) var predictiveHeadEnabled: Bool
    @Published private(set) var proximityAlertSpacingFeet: Int
    @Published private(set) var minimumTrackDistanceFeet: Int
    @Published private(set) var newTrackDelaySeconds: Int
    @Published private(set) var bridgeCheckDistanceFeet: Int
    @Published private(set) var maximumIdleMinutes: Int
    @Published private(set) var maximumIdleNeverConfirmed: Bool
    @Published private(set) var sourceDescription: String

    var isConfirmedNeverAutoClose: Bool {
        maximumIdleMinutes == 0 && maximumIdleNeverConfirmed
    }

    private var credentialRevision = 0
    private func beginCredentialEdit() -> Int { credentialRevision += 1; return credentialRevision }
    private func requireCurrent(_ revision: Int) throws {
        guard revision == credentialRevision else { throw CancellationError() }
    }

    private let defaults: UserDefaults
    private static let keychainService = "org.ncssar.RID2CaltopoApple.org-config"
    private static let trackerAccount = "tracker-api-key"
    private static let managedStandaloneMigrationKey =
        "org.managedTrackerStandaloneMigration.v1"
    private static let idleTimeoutMigrationKey = "app.maximumIdleMinutesMigration.v1"
    private static let idleNeverMigrationKey = "app.maximumIdleNeverMigration.v1"
    private static let idleNeverConfirmedKey = "app.maximumIdleNeverConfirmed"
    private static let defaultMaximumIdleMinutes = MaximumIdlePolicy.defaultMinutes
    private static let legacyDefaultMaximumIdleMinutes = MaximumIdlePolicy.legacyDefaultMinutes
    private static let faaClientIDAccount = "faa-client-id"
    private static let faaClientSecretAccount = "faa-client-secret"
    private static let mutualAidCredentialIDAccount = "mutual-aid-credential-id"
    private static let mutualAidCredentialSecretAccount = "mutual-aid-credential-secret"

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        organizationName = defaults.string(forKey: "org.name") ?? ""
        ownershipRecords = Self.loadOwnershipRecords(defaults)
        if ownershipRecords.isEmpty, let legacy = defaults.string(forKey: "org.droneOwnership") {
            let mode = DroneOwnershipPolicy.normalize(legacy)
            ownershipRecords[Self.ownershipScope(defaults: defaults)] = .init(mode: mode, appliedMode: mode, staged: false)
        }
        droneOwnership = ownershipRecords[Self.ownershipScope(defaults: defaults)]?.mode ?? DroneOwnershipPolicy.all
        // Incident and operational period are session choices on Android.
        // Begin every process with Android's defaults instead of restoring the
        // previous operational session.
        incident = "Training"
        operationalPeriod = "1"
        trackFolder = Self.normalizedTrackFolder(defaults.string(forKey: "org.trackFolder"))
        teamID = defaults.string(forKey: "org.teamID") ?? ""
        trackerURLPrefix = defaults.string(forKey: "org.trackerURLPrefix") ?? ""
        faaProxyURL = defaults.string(forKey: "org.faaProxyURL") ?? ""
        trackerEnrollmentURL = defaults.string(forKey: "org.trackerEnrollmentURL") ?? ""
        usePeers = defaults.object(forKey: "org.usePeers") as? Bool ?? true
        standaloneR2CCoordinationEnabled = false
        predictiveHeadEnabled = false // Retired compatibility field.
        proximityAlertSpacingFeet = max(50, defaults.object(forKey: "org.proximityFeet") as? Int ?? 100)
        minimumTrackDistanceFeet = max(2, defaults.object(forKey: "track.minimumDistanceFeet") as? Int ?? 2)
        newTrackDelaySeconds = max(1, defaults.object(forKey: "track.newTrackDelaySeconds") as? Int ?? 30)
        bridgeCheckDistanceFeet = max(1, defaults.object(forKey: "track.bridgeCheckDistanceFeet") as? Int ?? 20)
        let storedMaximumIdleMinutes = defaults.object(forKey: "app.maximumIdleMinutes") as? Int
        let storedNeverConfirmed = defaults.bool(forKey: Self.idleNeverConfirmedKey)
        let shouldMigrateIdleTimeout =
            !defaults.bool(forKey: Self.idleTimeoutMigrationKey) &&
            storedMaximumIdleMinutes == Self.legacyDefaultMaximumIdleMinutes
        let shouldMigrateUnconfirmedZero =
            !defaults.bool(forKey: Self.idleNeverMigrationKey) &&
            storedMaximumIdleMinutes == 0 &&
            !storedNeverConfirmed
        let resolvedIdleMinutes = MaximumIdlePolicy.resolve(
            stored: storedMaximumIdleMinutes,
            neverConfirmed: storedNeverConfirmed,
            legacyMigrationPending: shouldMigrateIdleTimeout
        )
        maximumIdleMinutes = resolvedIdleMinutes
        maximumIdleNeverConfirmed = resolvedIdleMinutes == 0 && storedNeverConfirmed
        sourceDescription = defaults.string(forKey: "org.sourceDescription") ?? "Not loaded"
        if shouldMigrateIdleTimeout || shouldMigrateUnconfirmedZero ||
            resolvedIdleMinutes != (storedMaximumIdleMinutes ?? -1) {
            defaults.set(resolvedIdleMinutes, forKey: "app.maximumIdleMinutes")
        }
        defaults.set(maximumIdleNeverConfirmed, forKey: Self.idleNeverConfirmedKey)
        defaults.set(true, forKey: Self.idleTimeoutMigrationKey)
        defaults.set(true, forKey: Self.idleNeverMigrationKey)
        if sourceDescription == "Managed r2c-tracker enrollment" {
            let scopedPrefix = TrackerCoordinationEndpoint.organizationScopedPrefix(
                from: trackerURLPrefix,
                organization: organizationName
            )
            if scopedPrefix != trackerURLPrefix {
                trackerURLPrefix = scopedPrefix
                defaults.set(scopedPrefix, forKey: "org.trackerURLPrefix")
                AppleLog.info("TrackerPeer", "Migrated managed tracker prefix to organization scope")
            }
        }
        if sourceDescription == "Managed r2c-tracker enrollment",
           !defaults.bool(forKey: Self.managedStandaloneMigrationKey) {
            usePeers = true
            standaloneR2CCoordinationEnabled = false
            defaults.set(true, forKey: "org.usePeers")
            defaults.set(false, forKey: "org.standaloneR2CCoordination")
            defaults.set(true, forKey: Self.managedStandaloneMigrationKey)
        }
        defaults.set("Training", forKey: "org.incident")
        defaults.set("1", forKey: "org.operationalPeriod")
    }

    var trackerAPIKey: String { Self.loadTrackerAPIKey() ?? "" }

    func setDroneOwnership(_ value: String) {
        guard DroneOwnershipPolicy.canChange(
            belongsToOrganization: AppleAircraftOrganizationAccess.belongsToOrganization,
            configAdminVerified: AppleAircraftOrganizationAccess.canEdit
        ) else { return }
        let scope = Self.ownershipScope(defaults: defaults)
        let next = DroneOwnershipPolicy.edit(ownershipRecords[scope] ?? .initial, to: value)
        ownershipRecords[scope] = next
        droneOwnership = next.mode
        Self.saveOwnershipRecords(ownershipRecords, defaults: defaults)
    }

    func receivePublishedDroneOwnership(_ value: String) {
        let scope = Self.ownershipScope(defaults: defaults)
        let next = DroneOwnershipPolicy.receive(ownershipRecords[scope] ?? .initial, published: value)
        ownershipRecords[scope] = next
        if scope == Self.ownershipScope(defaults: defaults) { droneOwnership = next.mode }
        Self.saveOwnershipRecords(ownershipRecords, defaults: defaults)
    }

    func bindDroneOwnershipScope() {
        let scope = Self.ownershipScope(defaults: defaults)
        let record = ownershipRecords[scope] ?? .initial
        ownershipRecords[scope] = record
        droneOwnership = record.mode
    }

    private static func ownershipScope(defaults: UserDefaults) -> String {
        let key = loadTrackerAPIKey() ?? ""
        return DroneOwnershipPolicy.scope(
            enrolled: key.hasPrefix("r2c_dev_"),
            trackerPrefix: defaults.string(forKey: "org.trackerURLPrefix") ?? "")
    }

    private static func loadOwnershipRecords(_ defaults: UserDefaults) -> [String: DroneOwnershipPolicy.Record] {
        guard let data = defaults.data(forKey: "org.droneOwnershipRecords"),
              let root = try? JSONSerialization.jsonObject(with: data) as? [String: [String: Any]] else { return [:] }
        return root.mapValues { value in
            DroneOwnershipPolicy.Record(
                mode: DroneOwnershipPolicy.normalize(value["mode"] as? String),
                appliedMode: DroneOwnershipPolicy.normalize(value["applied"] as? String),
                staged: (value["staged"] as? Bool) == true || (value["staged"] as? NSNumber)?.boolValue == true)
        }
    }

    private static func saveOwnershipRecords(_ records: [String: DroneOwnershipPolicy.Record], defaults: UserDefaults) {
        let root = records.mapValues { ["mode": $0.mode, "applied": $0.appliedMode, "staged": $0.staged] as [String: Any] }
        if let data = try? JSONSerialization.data(withJSONObject: root) {
            defaults.set(data, forKey: "org.droneOwnershipRecords")
        }
        defaults.set(records[ownershipScope(defaults: defaults)]?.mode ?? DroneOwnershipPolicy.all, forKey: "org.droneOwnership")
    }

    var hasManagedTrackerEnrollment: Bool {
        sourceDescription == "Managed r2c-tracker enrollment" &&
            !trackerURLPrefix.isEmpty &&
            !trackerAPIKey.isEmpty &&
            !faaProxyURL.isEmpty
    }

    var hasNotamAdminConfiguration: Bool {
        !trackerURLPrefix.isEmpty && !trackerAPIKey.isEmpty && !faaProxyURL.isEmpty
    }

    func setOrganizationNameForRidMappings(_ organization: String) {
        organizationName = organization.trimmingCharacters(in: .whitespacesAndNewlines)
        defaults.set(organizationName, forKey: "org.name")
    }

    func setTrackFolder(_ value: String) {
        trackFolder = Self.normalizedTrackFolder(value)
        defaults.set(trackFolder, forKey: "org.trackFolder")
    }

    func applyManagedOrganization(
        organizationName: String,
        trackFolder: String,
        mutualAidTemplate: MutualAidTemplateCredentials?
    ) async throws {
        try await CredentialMutationGate.shared.run { [self] in
            let revision = beginCredentialEdit()
            try await persistMutualAidTemplate(mutualAidTemplate)
            try requireCurrent(revision)
            self.organizationName = organizationName.trimmingCharacters(in: .whitespacesAndNewlines)
            self.trackFolder = Self.normalizedTrackFolder(trackFolder)
            defaults.set(self.organizationName, forKey: "org.name")
            defaults.set(self.trackFolder, forKey: "org.trackFolder")
            objectWillChange.send()

        }
    }

    func applyManualTrackerConfiguration(
        trackerURLPrefix: String,
        trackerAPIKey: String
    ) async throws {
        try await CredentialMutationGate.shared.run { [self] in
            let revision = beginCredentialEdit()
            try await Self.storeTrackerAPIKey(trackerAPIKey.trimmingCharacters(in: .whitespacesAndNewlines))
            try requireCurrent(revision)
            self.trackerURLPrefix = trackerURLPrefix.trimmingCharacters(in: .whitespacesAndNewlines)
            faaProxyURL = ""
            trackerEnrollmentURL = ""
            sourceDescription = "Manual Settings"
            defaults.set(self.trackerURLPrefix, forKey: "org.trackerURLPrefix")
            bindDroneOwnershipScope()
            defaults.removeObject(forKey: "org.faaProxyURL")
            defaults.removeObject(forKey: "org.trackerEnrollmentURL")
            defaults.set(sourceDescription, forKey: "org.sourceDescription")
            objectWillChange.send()

        }
    }

    func applyTrackerEnrollment(
        organization: String,
        trackerURLPrefix: String,
        trackerAPIKey: String,
        faaProxyURL: String,
        enrollmentURL: String
    ) async throws {
        try await CredentialMutationGate.shared.run { [self] in
            let revision = beginCredentialEdit()
            try await Self.storeTrackerAPIKey(trackerAPIKey)
            try requireCurrent(revision)
            organizationName = organization.trimmingCharacters(in: .whitespacesAndNewlines)
            self.trackerURLPrefix = TrackerCoordinationEndpoint.organizationScopedPrefix(
                from: trackerURLPrefix,
                organization: organizationName
            )
            self.faaProxyURL = faaProxyURL.trimmingCharacters(in: .whitespacesAndNewlines)
            trackerEnrollmentURL = enrollmentURL.trimmingCharacters(in: .whitespacesAndNewlines)
            usePeers = true
            standaloneR2CCoordinationEnabled = false
            sourceDescription = "Managed r2c-tracker enrollment"
            defaults.set(organizationName, forKey: "org.name")
            defaults.set(self.trackerURLPrefix, forKey: "org.trackerURLPrefix")
            bindDroneOwnershipScope()
            defaults.set(self.faaProxyURL, forKey: "org.faaProxyURL")
            defaults.set(trackerEnrollmentURL, forKey: "org.trackerEnrollmentURL")
            defaults.set(usePeers, forKey: "org.usePeers")
            defaults.set(
                standaloneR2CCoordinationEnabled,
                forKey: "org.standaloneR2CCoordination"
            )
            defaults.set(true, forKey: Self.managedStandaloneMigrationKey)
            defaults.set(sourceDescription, forKey: "org.sourceDescription")


        }
    }

    var faaConfiguration: FaaSharedConfig? {
        let clientID = Self.loadSecret(account: Self.faaClientIDAccount) ?? ""
        let clientSecret = Self.loadSecret(account: Self.faaClientSecretAccount) ?? ""
        guard !clientID.isEmpty, !clientSecret.isEmpty else { return nil }
        return FaaSharedConfig(
            sourceLabel: defaults.string(forKey: "faa.sourceLabel") ?? "FAA NOTAM credentials",
            apiBaseURL: defaults.string(forKey: "faa.apiBaseURL") ?? "",
            tokenURL: defaults.string(forKey: "faa.tokenURL") ?? "",
            clientID: clientID,
            clientSecret: clientSecret,
            scope: defaults.string(forKey: "faa.scope") ?? ""
        )
    }

    var mutualAidTemplate: MutualAidTemplateCredentials? {
        let credentialID = Self.loadSecret(account: Self.mutualAidCredentialIDAccount) ?? ""
        let credentialSecret = Self.loadSecret(account: Self.mutualAidCredentialSecretAccount) ?? ""
        guard !credentialID.isEmpty, !credentialSecret.isEmpty else { return nil }
        return MutualAidTemplateCredentials(
            teamID: defaults.string(forKey: "mutualAid.template.teamID") ?? "",
            credentialID: credentialID,
            credentialSecret: credentialSecret,
            domainAndPort: defaults.string(forKey: "mutualAid.template.domainAndPort") ?? "caltopo.com",
            sourceLabel: defaults.string(forKey: "mutualAid.template.sourceLabel") ?? organizationName,
            targetFolderHint: defaults.string(forKey: "mutualAid.template.targetFolderHint") ?? "MAI",
            connectKey: defaults.string(forKey: "mutualAid.template.connectKey") ?? ""
        )
    }

    func apply(bundle: OrgConfigBundle, normalizedToken: String) async throws {
        try await CredentialMutationGate.shared.run { [self] in
            let revision = beginCredentialEdit()
            try await Self.storeTrackerAPIKey("")
            try requireCurrent(revision)
            let credentials = bundle.credentials
            organizationName = credentials?.organizationName.isEmpty == false
                ? credentials?.organizationName ?? bundle.organizationName
                : bundle.organizationName
            incident = credentials?.incident ?? ""
            operationalPeriod = credentials?.operationalPeriod ?? ""
            trackFolder = Self.normalizedTrackFolder(credentials?.trackFolder)
            teamID = credentials?.teamID ?? ""
            trackerURLPrefix = ""
            faaProxyURL = ""
            trackerEnrollmentURL = ""
            usePeers = credentials?.usePeers ?? true
            predictiveHeadEnabled = false // Retired compatibility field.
            proximityAlertSpacingFeet = max(50, credentials?.proximityAlertSpacingFeet ?? 100)
            sourceDescription = "R2C2 • \(organizationName.isEmpty ? "Unnamed org" : organizationName)"

            defaults.set(organizationName, forKey: "org.name")
            defaults.set(incident, forKey: "org.incident")
            defaults.set(operationalPeriod, forKey: "org.operationalPeriod")
            defaults.set(trackFolder, forKey: "org.trackFolder")
            defaults.set(teamID, forKey: "org.teamID")
            defaults.set(trackerURLPrefix, forKey: "org.trackerURLPrefix")
            defaults.removeObject(forKey: "org.trackerEnrollmentURL")
            if faaProxyURL.isEmpty {
                defaults.removeObject(forKey: "org.faaProxyURL")
            } else {
                defaults.set(faaProxyURL, forKey: "org.faaProxyURL")
            }
            defaults.set(usePeers, forKey: "org.usePeers")
            defaults.set(standaloneR2CCoordinationEnabled, forKey: "org.standaloneR2CCoordination")
            defaults.set(predictiveHeadEnabled, forKey: "org.predictiveHead")
            defaults.set(proximityAlertSpacingFeet, forKey: "org.proximityFeet")
            defaults.set(sourceDescription, forKey: "org.sourceDescription")
            defaults.set(normalizedToken, forKey: "org.joinToken")


        }
    }

    private static func resolvedFaaProxyURL(
        explicit: String,
        trackerURLPrefix: String
    ) -> String {
        let trimmed = explicit.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { return trimmed }
        guard var tracker = URLComponents(
            string: trackerURLPrefix.trimmingCharacters(in: .whitespacesAndNewlines)
        ),
        tracker.scheme?.lowercased() == "https",
        let host = tracker.host?.lowercased(),
        host == "r2c-tracker.com" || host.hasSuffix(".r2c-tracker.com")
        else { return "" }
        tracker.path = "/faa/notams"
        tracker.query = nil
        tracker.fragment = nil
        return tracker.url?.absoluteString ?? ""
    }

    func apply(mutualAid profile: MutualAidSharedProfile, normalizedToken: String) async throws {
        try await CredentialMutationGate.shared.run { [self] in
            let revision = beginCredentialEdit()
            try await Self.storeSecret(profile.trackerAPIKey, account: Self.trackerAccount)
            try requireCurrent(revision)
            organizationName = profile.sourceLabel
            incident = profile.incident
            operationalPeriod = profile.operationalPeriod
            trackFolder = Self.normalizedTrackFolder(profile.trackFolder)
            teamID = profile.teamID
            trackerURLPrefix = profile.trackerURLPrefix
            usePeers = true
            predictiveHeadEnabled = false // Retired compatibility field.
            sourceDescription = "Organization • \(profile.displayName)"
            defaults.set(organizationName, forKey: "org.name")
            defaults.set(incident, forKey: "org.incident")
            defaults.set(operationalPeriod, forKey: "org.operationalPeriod")
            defaults.set(trackFolder, forKey: "org.trackFolder")
            defaults.set(teamID, forKey: "org.teamID")
            defaults.set(trackerURLPrefix, forKey: "org.trackerURLPrefix")
            defaults.set(usePeers, forKey: "org.usePeers")
            defaults.set(predictiveHeadEnabled, forKey: "org.predictiveHead")
            defaults.set(sourceDescription, forKey: "org.sourceDescription")
            defaults.set(normalizedToken, forKey: "org.mutualAidToken")
            defaults.set(profile.expiresAtEpochMilliseconds, forKey: "org.mutualAidExpiresAt")


        }
    }

    static var trackerCredentialStoreKey: PrivateCredentialStore.Key { .init(keychainService, trackerAccount) }

    func apply(storedProfile profile: AppleStoredOperationalProfile, credentialsAlreadyStored: Bool = false) async throws {
        try await CredentialMutationGate.shared.run { [self] in
            let revision = beginCredentialEdit()
            if !credentialsAlreadyStored { try await Self.storeTrackerAPIKey(profile.trackerAPIKey) }
            try requireCurrent(revision)
            organizationName = profile.organizationName
            incident = profile.incident
            operationalPeriod = profile.operationalPeriod
            trackFolder = Self.normalizedTrackFolder(profile.trackFolder)
            teamID = profile.teamID
            trackerURLPrefix = profile.trackerURLPrefix
            sourceDescription = profile.profileType == "HOME"
                ? "Home organization • \(profile.displayName)"
                : "Organization • \(profile.displayName)"
            defaults.set(organizationName, forKey: "org.name")
            defaults.set(incident, forKey: "org.incident")
            defaults.set(operationalPeriod, forKey: "org.operationalPeriod")
            defaults.set(trackFolder, forKey: "org.trackFolder")
            defaults.set(teamID, forKey: "org.teamID")
            defaults.set(trackerURLPrefix, forKey: "org.trackerURLPrefix")
            defaults.set(sourceDescription, forKey: "org.sourceDescription")


        }
    }

    func setPredictiveHeadEnabled(_ enabled: Bool) {
        predictiveHeadEnabled = false // Retired compatibility field.
        defaults.set(false, forKey: "org.predictiveHead")
    }

    func setUsePeers(_ enabled: Bool) {
        usePeers = enabled
        defaults.set(enabled, forKey: "org.usePeers")
        AppleLog.info("TrackerPeer", "Peer coordination setting enabled=\(enabled)")
    }

    func setStandaloneR2CCoordinationEnabled(_ enabled: Bool) {
        standaloneR2CCoordinationEnabled = false
        defaults.set(false, forKey: "org.standaloneR2CCoordination")
        AppleLog.info("TrackerPeer", "Standalone flights remain independent")
    }

    func setProximityAlertSpacingFeet(_ value: Int) {
        proximityAlertSpacingFeet = max(50, value)
        defaults.set(proximityAlertSpacingFeet, forKey: "org.proximityFeet")
    }

    func setMinimumTrackDistanceFeet(_ value: Int) {
        minimumTrackDistanceFeet = max(2, value)
        defaults.set(minimumTrackDistanceFeet, forKey: "track.minimumDistanceFeet")
    }

    func setNewTrackDelaySeconds(_ value: Int) {
        newTrackDelaySeconds = max(1, value)
        defaults.set(newTrackDelaySeconds, forKey: "track.newTrackDelaySeconds")
    }

    func setBridgeCheckDistanceFeet(_ value: Int) {
        bridgeCheckDistanceFeet = max(1, value)
        defaults.set(bridgeCheckDistanceFeet, forKey: "track.bridgeCheckDistanceFeet")
    }

    func setMaximumIdleMinutes(_ value: Int, neverConfirmed: Bool = false) {
        let normalized = MaximumIdlePolicy.normalizeForStore(
            value: value,
            neverConfirmed: neverConfirmed
        )
        maximumIdleMinutes = normalized.minutes
        maximumIdleNeverConfirmed = normalized.neverConfirmed
        defaults.set(maximumIdleMinutes, forKey: "app.maximumIdleMinutes")
        defaults.set(maximumIdleNeverConfirmed, forKey: Self.idleNeverConfirmedKey)
    }

    func resetPersistedState() async {
        _ = try? await CredentialMutationGate.shared.run { [self] in
            let revision = beginCredentialEdit()
            await AppleCaltopoProfileLifecycle.shared.resetPersistedState()
            guard revision == credentialRevision else { return }
            AppleAircraftOrganizationAccess.resetRuntimeState()
            AppleDeviceIdentity.applyManagedDisplayName("")
            organizationName = ""
            incident = "Training"
            operationalPeriod = "1"
            trackFolder = "Drone Tracks"
            teamID = ""
            trackerURLPrefix = ""
            faaProxyURL = ""
            usePeers = true
            standaloneR2CCoordinationEnabled = false
            predictiveHeadEnabled = false // Retired compatibility field.
            proximityAlertSpacingFeet = 100
            minimumTrackDistanceFeet = 2
            newTrackDelaySeconds = 30
            bridgeCheckDistanceFeet = 20
            maximumIdleMinutes = Self.defaultMaximumIdleMinutes
            maximumIdleNeverConfirmed = false
            defaults.set(maximumIdleMinutes, forKey: "app.maximumIdleMinutes")
            defaults.set(false, forKey: Self.idleNeverConfirmedKey)
            sourceDescription = "Not loaded"
            trackerEnrollmentURL = ""
            for key in [
                "org.name", "org.teamID", "org.trackerURLPrefix", "org.faaProxyURL",
                "org.trackerEnrollmentURL", "org.sourceDescription", "org.joinToken",
                "org.mutualAidToken", "mutualAid.template.teamID",
                "mutualAid.template.domainAndPort", "mutualAid.template.sourceLabel",
                "mutualAid.template.targetFolderHint",
            ] {
                defaults.removeObject(forKey: key)
            }
            for account in [
                Self.trackerAccount,
                Self.faaClientIDAccount,
                Self.faaClientSecretAccount,
                Self.mutualAidCredentialIDAccount,
                Self.mutualAidCredentialSecretAccount,
            ] {
                try? await Self.storeSecret("", account: account)
            }

        }
    }

    private static func normalizedTrackFolder(_ value: String?) -> String {
        let trimmed = value?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return trimmed.isEmpty ? "Drone Tracks" : trimmed
    }

    func setIncidentMapTitle(_ title: String) {
        let value = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { return }
        incident = value
        defaults.set(value, forKey: "org.incident")
    }

    var standaloneIncidentName: String {
        OperationalIncidentSelection.name(mapID: "", mapTitle: "", standaloneName: defaults.string(forKey: "incident.standaloneName") ?? incident)
    }

    func setIncident(_ value: String) {
        incident = OperationalIncidentSelection.name(mapID: "", mapTitle: "", standaloneName: value)
        defaults.set(incident, forKey: "incident.standaloneName")
        defaults.set(incident, forKey: "org.incident")
    }

    func setOperationalPeriod(_ value: String) {
        operationalPeriod = value.trimmingCharacters(in: .whitespacesAndNewlines)
        defaults.set(operationalPeriod, forKey: "org.operationalPeriod")
    }

    func transferSnapshot() -> [String: Any] {
        ["proximity_feet": proximityAlertSpacingFeet, "minimum_track_distance_feet": minimumTrackDistanceFeet,
         "new_track_delay_seconds": newTrackDelaySeconds, "bridge_check_distance_feet": bridgeCheckDistanceFeet,
         "maximum_idle_minutes": maximumIdleMinutes,
         "maximum_idle_never_confirmed": maximumIdleNeverConfirmed]
    }

    func applyTransferSnapshot(_ object: [String: Any]) throws {
        // Deliberately do not change enrollment, credentials, endpoints, organization identity or access profiles.
        proximityAlertSpacingFeet = max(50, (object["proximity_feet"] as? NSNumber)?.intValue ?? 100)
        minimumTrackDistanceFeet = max(2, (object["minimum_track_distance_feet"] as? NSNumber)?.intValue ?? 2)
        newTrackDelaySeconds = max(1, (object["new_track_delay_seconds"] as? NSNumber)?.intValue ?? 30)
        bridgeCheckDistanceFeet = max(1, (object["bridge_check_distance_feet"] as? NSNumber)?.intValue ?? 20)
        let snapshotIdle = (object["maximum_idle_minutes"] as? NSNumber)?.intValue
        let snapshotConfirmed = (object["maximum_idle_never_confirmed"] as? NSNumber)?.boolValue ?? false
        maximumIdleMinutes = MaximumIdlePolicy.resolveTransferSnapshot(
            minutes: snapshotIdle,
            neverConfirmed: snapshotConfirmed
        )
        maximumIdleNeverConfirmed = maximumIdleMinutes == 0 && snapshotConfirmed
        defaults.set(proximityAlertSpacingFeet, forKey: "org.proximityFeet")
        defaults.set(minimumTrackDistanceFeet, forKey: "track.minimumDistanceFeet")
        defaults.set(newTrackDelaySeconds, forKey: "track.newTrackDelaySeconds")
        defaults.set(bridgeCheckDistanceFeet, forKey: "track.bridgeCheckDistanceFeet")
        defaults.set(maximumIdleMinutes, forKey: "app.maximumIdleMinutes")
        defaults.set(maximumIdleNeverConfirmed, forKey: Self.idleNeverConfirmedKey)
    }

    func apply(faa config: FaaSharedConfig, normalizedToken: String) async throws {
        try await CredentialMutationGate.shared.run { [self] in
            try await apply(faa: config, sourceToken: normalizedToken)

        }
    }

    func applyEmbedded(faa config: FaaSharedConfig) async throws {
        try await CredentialMutationGate.shared.run { [self] in
            try await apply(faa: config, sourceToken: nil)

        }
    }

    func apply(mutualAidTemplate template: MutualAidTemplateCredentials) async throws {
        try await CredentialMutationGate.shared.run { [self] in
            let revision = beginCredentialEdit()
            try await persistMutualAidTemplate(template)
            try requireCurrent(revision)

        }
    }

    private func persistMutualAidTemplate(_ template: MutualAidTemplateCredentials?) async throws {
        let revision = credentialRevision
        try await Self.storeSecrets([
            (Self.mutualAidCredentialIDAccount, template?.credentialID ?? ""),
            (Self.mutualAidCredentialSecretAccount, template?.credentialSecret ?? "")])
        try requireCurrent(revision)
        for (key, value) in [
            ("mutualAid.template.teamID", template?.teamID),
            ("mutualAid.template.domainAndPort", template?.domainAndPort),
            ("mutualAid.template.sourceLabel", template?.sourceLabel),
            ("mutualAid.template.targetFolderHint", template?.targetFolderHint),
            ("mutualAid.template.connectKey", template?.connectKey)] {
            if let value { defaults.set(value, forKey: key) } else { defaults.removeObject(forKey: key) }
        }
    }

    private func apply(faa config: FaaSharedConfig, sourceToken: String?) async throws {
        let revision = beginCredentialEdit()
        try await Self.storeSecrets([(Self.faaClientIDAccount, config.clientID), (Self.faaClientSecretAccount, config.clientSecret)])
        try requireCurrent(revision)
        defaults.set(config.sourceLabel, forKey: "faa.sourceLabel")
        defaults.set(config.apiBaseURL, forKey: "faa.apiBaseURL")
        defaults.set(config.tokenURL, forKey: "faa.tokenURL")
        defaults.set(config.scope, forKey: "faa.scope")
        if let sourceToken { defaults.set(sourceToken, forKey: "faa.joinToken") }
    }

    private static func storeSecrets(_ values: [(String, String)]) async throws {
        try await PrivateCredentialStore.live.storeBatch(values.map {
            (.init(keychainService, $0.0), $0.1.isEmpty ? nil : Data($0.1.utf8))
        })
    }

    static func loadTrackerAPIKey() -> String? {
        loadSecret(account: trackerAccount)
    }

    private static func loadSecret(account: String) -> String? {
        PrivateCredentialStore.live.cachedString(.init(keychainService, account))
    }

    private static func storeTrackerAPIKey(_ value: String) async throws {
        try await storeSecret(value, account: trackerAccount)
    }

    private static func storeSecret(_ value: String, account: String) async throws {
        try await PrivateCredentialStore.live.store(value.isEmpty ? nil : Data(value.utf8),
                                                    for: .init(keychainService, account))
    }

}

@MainActor
final class AppleOrgConfigImporter: ObservableObject {
    enum State: Equatable {
        case idle
        case downloading
        case importing(String, progress: Double?)
        case applied(String)
        case awaitingSignIn(String)
        case failed(String)
    }

    private let managedBootstrap = ManagedConfigurationBootstrap<AppleManagedOrganizationConfigResult>()
    @Published private(set) var state: State = .idle
    let profileLifecycle = AppleCaltopoProfileLifecycle.shared
    var caltopoConfigurationHandler: ((AppleCaltopoConfiguration) -> Void)?
    var notamEnrollmentAppliedHandler: ((String, String, String) -> Void)?
    var trackerReauthenticationRequiredHandler: ((URL) -> Void)?

    var statusText: String {
        switch state {
        case .idle: "No import in progress"
        case .downloading: "Downloading shared configuration…"
        case let .importing(message, _): message
        case let .applied(message), let .awaitingSignIn(message), let .failed(message): message
        }
    }

    var isBusy: Bool {
        switch state {
        case .downloading, .importing: true
        default: false
        }
    }

    func prepareForImport() {
        guard !isBusy else { return }
        state = .idle
    }

    /// Asks r2c-tracker whether this device is authorized, without applying the organization
    /// configuration (another profile is active, or an import is running).
    func authorizeWithTracker(orgSettings: AppleOrgConfigSettings) async -> TrackerCheckInOutcome {
        do {
            _ = try await AppleTrackerEnrollmentClient.fetchManagedOrganizationConfig(
                trackerBaseURL: orgSettings.trackerURLPrefix, deviceToken: orgSettings.trackerAPIKey)
            AppleLog.info("OrgConfig", "Tracker authorized this device (configuration not applied: profile or import active)")
            return .checkedIn
        } catch AppleTrackerEnrollmentClient.EnrollmentError.reauthenticationRequired {
            return .rejected
        } catch let AppleTrackerEnrollmentClient.EnrollmentError.httpStatus(status) where status == 401 || status == 403 {
            return .rejected
        } catch {
            return .unreachable(error.localizedDescription)
        }
    }

    /// Retry after browser sign-in and on reopening, even before selecting a map.
    /// Returns nil when this device has no Tracker check-in to make (not enrolled,
    /// another profile active, or an import in progress).
    @discardableResult
    func refreshManagedConfiguration(
        caltopoSettings: AppleCaltopoSettings,
        orgSettings: AppleOrgConfigSettings,
        identityStore: AppleDroneConfirmationStore,
        force: Bool = false,
        waitForInFlight: Bool = false
    ) async -> TrackerCheckInOutcome? {
        guard !isBusy, orgSettings.hasManagedTrackerEnrollment,
              profileLifecycle.activeProfileID == "home" || profileLifecycle.activeProfileID.isEmpty
        else { return nil }
        var outcome = TrackerCheckInOutcome.unreachable("not attempted")
        let prefix = orgSettings.trackerURLPrefix
        let credential = orgSettings.trackerAPIKey
        let profileID = profileLifecycle.activeProfileID
        let isCurrent = {
            orgSettings.trackerURLPrefix == prefix && orgSettings.trackerAPIKey == credential &&
                self.profileLifecycle.activeProfileID == profileID
        }
        do {
            let applied = try await managedBootstrap.refresh(
                scope: prefix + "\n" + credential, force: force, waitForInFlight: waitForInFlight,
                fetch: {
                    guard let managed = try await AppleTrackerEnrollmentClient.fetchManagedOrganizationConfig(
                        trackerBaseURL: prefix, deviceToken: credential) else {
                        AppleLog.info("OrgConfig", "Tracker check-in completed; no managed configuration published")
                        outcome = .checkedIn
                        return nil
                    }
                    AppleLog.info("OrgConfig", "Tracker check-in completed; organization configuration version=\(managed.versionMs)")
                    let defaults = UserDefaults.standard
                    let currentApp = AppleManagedOrganizationConfig.currentAppVersion
                    guard ManagedConfigurationRefreshPolicy.shouldApply(
                        remoteVersion: managed.versionMs,
                        localVersion: Int64(defaults.integer(forKey: AppleManagedOrganizationConfig.versionDefaultsKey)),
                        hasCredentials: !caltopoSettings.credentialID.isEmpty && !caltopoSettings.credentialSecret.isEmpty,
                        readinessSchemaVersion: defaults.integer(forKey: "org.managedReadinessSchemaVersion"),
                        appliedByAppVersion: defaults.string(forKey: ManagedConfigurationRefreshPolicy.appliedAppVersionDefaultsKey),
                        currentAppVersion: currentApp
                    ) else {
                        AppleLog.info("OrgConfig", "Organization configuration \(managed.versionMs) already applied by \(currentApp); skipped")
                        outcome = .checkedIn
                        return nil
                    }
                    return managed
                },
                isCurrent: isCurrent,
                apply: { managed in
                    try await AppleManagedOrganizationConfig.apply(
                        snapshot: managed.snapshot, versionMs: managed.versionMs,
                        caltopo: caltopoSettings, organization: orgSettings, identities: identityStore)
                    try await self.profileLifecycle.captureHome(org: orgSettings, caltopo: caltopoSettings)
                }
            )
            guard applied else {
                // Throttled or joined an in-flight check-in: nothing new was learned.
                if case .unreachable("not attempted") = outcome { return nil }
                return outcome
            }
            outcome = .checkedIn
            state = .applied("Organization configuration loaded. Choose a CalTopo map to connect.")
            caltopoConfigurationHandler?(caltopoSettings.configuration)
            notamEnrollmentAppliedHandler?(orgSettings.faaProxyURL, prefix, credential)
            AppleLog.info("OrgConfig", "Applied managed organization configuration without requiring an incident map; droneOwnership=\(orgSettings.droneOwnership)")
            return outcome
        } catch {
            guard isCurrent() else { return nil }
            if case let AppleTrackerEnrollmentClient.EnrollmentError.reauthenticationRequired(url) = error {
                state = .awaitingSignIn("Sign in to finish loading the organization's aircraft and CalTopo configuration.")
                trackerReauthenticationRequiredHandler?(url)
                return .rejected
            } else if case let AppleTrackerEnrollmentClient.EnrollmentError.httpStatus(status) = error,
                      status == 401 || status == 403 {
                state = .failed("The organization Tracker did not accept this device.")
                AppleLog.error("OrgConfig", "Managed configuration refresh rejected: HTTP \(status)")
                return .rejected
            } else {
                state = .failed("Organization configuration has not loaded. \(error.localizedDescription)")
                AppleLog.error("OrgConfig", "Managed configuration refresh failed: \(error.localizedDescription)")
                return .unreachable(error.localizedDescription)
            }
        }
    }

    func importTrackerEnrollment(
        _ rawURL: String,
        caltopoSettings: AppleCaltopoSettings,
        orgSettings: AppleOrgConfigSettings,
        identityStore: AppleDroneConfirmationStore
    ) async {
        state = .downloading
        let deviceName = AppleDeviceIdentity.displayName
        AppleLog.info("OrgConfig", "Redeeming managed tracker enrollment")
        do {
            let result = try await AppleTrackerEnrollmentClient.redeem(
                rawURL,
                deviceName: deviceName,
                previousDeviceToken: orgSettings.trackerAPIKey
            )
            try await orgSettings.applyTrackerEnrollment(
                organization: result.organization,
                trackerURLPrefix: result.trackerBaseURL,
                trackerAPIKey: result.deviceToken,
                faaProxyURL: result.faaProxyURL,
                enrollmentURL: rawURL
            )
            try await profileLifecycle.captureHome(org: orgSettings, caltopo: caltopoSettings)
            if let url = result.reauthenticationURL {
                state = .awaitingSignIn("Sign in to finish loading the organization’s aircraft and CalTopo configuration.")
                trackerReauthenticationRequiredHandler?(url)
                AppleLog.info(
                    "OrgConfig",
                    "Deferring protected configuration sync until tracker reauthentication completes"
                )
                return
            } else {
                AppleNotamCenter.shared.enabled = true
                notamEnrollmentAppliedHandler?(
                    orgSettings.faaProxyURL,
                    orgSettings.trackerURLPrefix,
                    orgSettings.trackerAPIKey
                )
                do {
                    if let managed = try await AppleTrackerEnrollmentClient.fetchManagedOrganizationConfig(
                        trackerBaseURL: result.trackerBaseURL,
                        deviceToken: result.deviceToken
                    ) {
                        try await AppleManagedOrganizationConfig.apply(
                            snapshot: managed.snapshot,
                            versionMs: managed.versionMs,
                            caltopo: caltopoSettings,
                            organization: orgSettings,
                            identities: identityStore
                        )
                        try await profileLifecycle.captureHome(org: orgSettings, caltopo: caltopoSettings)
                        caltopoConfigurationHandler?(caltopoSettings.configuration)
                    }
                } catch {
                    AppleLog.error(
                        "OrgConfig",
                        "Initial managed configuration sync failed; tracker will retry: \(error.localizedDescription)"
                    )
                    state = .failed("Joined the organization, but its configuration has not loaded. \(error.localizedDescription)")
                    return
                }
            }
            state = .applied("Joined \(result.organization) on r2c-tracker.")
            AppleLog.info(
                "OrgConfig",
                "Installed managed tracker enrollment org='\(result.organization)'"
            )
        } catch {
            state = .failed(error.localizedDescription)
            AppleLog.error(
                "OrgConfig",
                "Managed tracker enrollment failed: \(error.localizedDescription)"
            )
        }
    }

    func importToken(
        _ rawToken: String,
        caltopoSettings: AppleCaltopoSettings,
        orgSettings: AppleOrgConfigSettings,
        identityStore: AppleDroneConfirmationStore
    ) async {
        if AppleTrackerEnrollmentClient.isEnrollmentURL(rawToken) {
            await importTrackerEnrollment(rawToken, caltopoSettings: caltopoSettings, orgSettings: orgSettings, identityStore: identityStore)
            return
        }

        if let package = MutualAidPackageTransferToken.decode(rawToken) {
            state = .downloading
            do {
                let data = try await MutualAidPackageDownloader.download(package, receiverName: AppleDeviceIdentity.displayName)
                try await importMAPackageData(data, caltopoSettings: caltopoSettings, orgSettings: orgSettings)
            } catch let error as URLError {
                state = .failed("Could not download from the sharing device. Connect both devices to the same Wi-Fi or hotspot, allow Local Network access for RID2Caltopo in Settings, and keep the sender’s QR panel open. If sharing restarted, scan its new QR. \(error.localizedDescription)")
            } catch { state = .failed(error.localizedDescription) }
            return
        }
        state = .failed("Legacy credential transfers are no longer supported. Scan a tracker enrollment QR.")
    }

    private func importMAPackageData(
        _ data: Data,
        caltopoSettings: AppleCaltopoSettings,
        orgSettings: AppleOrgConfigSettings
    ) async throws {
        let manager = AppleConfigurationTransferManager()
        let changedProfile = try await manager.importMutualAidPackage(
            data,
            caltopo: caltopoSettings,
            organization: orgSettings,
            onProgress: { [weak self] message, progress in
                self?.state = .importing(message, progress: progress)
            }
        )
        if changedProfile { caltopoConfigurationHandler?(caltopoSettings.configuration) }
        state = .applied(manager.status)
    }

    func importFile(
        _ url: URL,
        caltopoSettings: AppleCaltopoSettings,
        orgSettings: AppleOrgConfigSettings,
        identityStore: AppleDroneConfirmationStore,
        onCaltopoLink: ((URL) -> Void)? = nil
    ) async {

        state = .downloading
        let importStartedAt = ProcessInfo.processInfo.systemUptime
        AppleLog.info(
            "OrgConfig",
            "Reading local config file name='\(url.lastPathComponent)'"
        )
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        do {
            let data = try await Task.detached(priority: .userInitiated) {
                try Data(contentsOf: url, options: .mappedIfSafe)
            }.value
            if url.pathExtension.lowercased() == "zip" || data.starts(with: [0x50, 0x4b]) {
                state = .importing("Opening map package…", progress: nil)
                try await importMAPackageData(data, caltopoSettings: caltopoSettings, orgSettings: orgSettings)
                return
            }
            if url.pathExtension.lowercased() == "aol" {
                let id = try await AppleSurfaceStore.shared.install(data)
                state = .applied("Surface prepared and pinned: \(id)")
                return
            }
            if Self.isQRCodeImageFile(url) {
                let decodeStartedAt = ProcessInfo.processInfo.systemUptime
                guard let payload = try await Self.decodeQRCodePayload(from: data, fileURL: url) else {
                    state = .failed("No readable QR code was found in that image.")
                    AppleLog.error("OrgConfig", "Selected image did not contain a readable QR code")
                    return
                }
                AppleLog.info(
                    "OrgConfig",
                    "Decoded local QR image bytes=\(data.count) durationMs=\(Int(((ProcessInfo.processInfo.systemUptime - decodeStartedAt) * 1_000).rounded()))"
                )
                if let linkURL = CaltopoPersonalProbe.caltopoLinkURL(payload), let onCaltopoLink {
                    state = .idle
                    onCaltopoLink(linkURL)
                    return
                }
                if let enrollmentURL = AppleTrackerEnrollmentClient.normalizedEnrollmentURL(payload) {
                    await importTrackerEnrollment(
                        enrollmentURL,
                        caltopoSettings: caltopoSettings,
                        orgSettings: orgSettings,
                        identityStore: identityStore
                    )
                } else if AndroidConfigTokenCodec.decode(payload) != nil || MutualAidPackageTransferToken.decode(payload) != nil {
                    await importToken(
                        payload,
                        caltopoSettings: caltopoSettings,
                        orgSettings: orgSettings,
                        identityStore: identityStore
                    )
                } else {
                    state = .failed("The QR code does not contain a supported configuration.")
                    AppleLog.error("OrgConfig", "Selected QR image contained an unsupported payload")
                }
                AppleLog.info(
                    "OrgConfig",
                    "Finished local QR import durationMs=\(Int(((ProcessInfo.processInfo.systemUptime - importStartedAt) * 1_000).rounded()))"
                )
                return
            }
            state = .failed("Legacy credential transfers are no longer supported. Scan a tracker enrollment QR.")
        } catch {
            state = .failed("Config file import failed: \(error.localizedDescription)")
            AppleLog.error("OrgConfig", "Local config import failed: \(error.localizedDescription)")
        }
    }

    private nonisolated static func isQRCodeImageFile(_ url: URL) -> Bool {
        if let type = UTType(filenameExtension: url.pathExtension), type.conforms(to: .image) {
            return true
        }
        return (try? url.resourceValues(forKeys: [.contentTypeKey]).contentType)?
            .conforms(to: .image) == true
    }

    private nonisolated static func decodeQRCodePayload(
        from data: Data,
        fileURL: URL
    ) async throws -> String? {
        try await Task.detached(priority: .userInitiated) {
            let request = VNDetectBarcodesRequest()
            request.symbologies = [.qr]
            let handler: VNImageRequestHandler
            if isSVGQRCodeFile(fileURL) {
                handler = VNImageRequestHandler(
                    cgImage: try TrackerQRSVG.rasterize(data),
                    options: [:]
                )
            } else {
                handler = VNImageRequestHandler(data: data, options: [:])
            }
            try handler.perform([request])
            return request.results?.compactMap(\.payloadStringValue).first { !$0.isEmpty }
        }.value
    }

    private nonisolated static func isSVGQRCodeFile(_ url: URL) -> Bool {
        if url.pathExtension.caseInsensitiveCompare("svg") == .orderedSame {
            return true
        }
        guard let type = try? url.resourceValues(forKeys: [.contentTypeKey]).contentType else {
            return false
        }
        return type == .svg || type.identifier == "public.svg-image"
    }

    @discardableResult
    func activateProfile(
        _ profileID: String,
        caltopoSettings: AppleCaltopoSettings,
        orgSettings: AppleOrgConfigSettings
    ) async -> Bool {
        do {
            let activated = try await profileLifecycle.activate(
                profileID: profileID,
                org: orgSettings,
                caltopo: caltopoSettings
            )
            if activated {
                caltopoConfigurationHandler?(caltopoSettings.configuration)
                state = .applied("Selected \(profileLifecycle.activeCredentialLabel) Teams credentials.")
            }
            return activated
        } catch {
            AppleLog.error("OrgConfig", "Profile activation failed: \(error.localizedDescription)")
            state = .failed("Could not switch Teams credentials: \(error.localizedDescription)")
            return false
        }
    }

    @discardableResult
    func removeExpiredProfiles(
        caltopoSettings: AppleCaltopoSettings,
        orgSettings: AppleOrgConfigSettings
    ) async -> Bool {
        do {
            let removed = try await profileLifecycle.removeExpired(
                org: orgSettings,
                caltopo: caltopoSettings
            )
            if removed {
                caltopoConfigurationHandler?(caltopoSettings.configuration)
                state = .applied("Expired organization access removed; home organization restored.")
            }
            return removed
        } catch {
            AppleLog.error("OrgConfig", "Mutual-aid expiry cleanup failed: \(error.localizedDescription)")
            return false
        }
    }

    @discardableResult
    func restoreActiveProfile(
        caltopoSettings: AppleCaltopoSettings,
        orgSettings: AppleOrgConfigSettings
    ) async -> Bool {
        do {
            return try await profileLifecycle.restoreActive(
                org: orgSettings,
                caltopo: caltopoSettings
            )
        } catch {
            AppleLog.error("OrgConfig", "Profile restoration failed: \(error.localizedDescription)")
            return false
        }
    }
}

struct ConfigImportNotice: Identifiable, Equatable {
    let id = UUID()
    let succeeded: Bool
    let message: String

    var title: String {
        succeeded ? "Configuration imported" : "Import failed"
    }
}

struct ConfigImportView: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject var importer: AppleOrgConfigImporter
    @ObservedObject var caltopoSettings: AppleCaltopoSettings
    @ObservedObject var orgSettings: AppleOrgConfigSettings
    @ObservedObject var identityStore: AppleDroneConfirmationStore
    let onFinished: (ConfigImportNotice) -> Void
    @State private var tokenText: String
    @State private var showScanner = false
    @State private var showFileImporter = false
    @State private var submitting = false
    @State private var prepared = false
    @State private var showCaltopoLink = false

    init(
        initialToken: String,
        importer: AppleOrgConfigImporter,
        caltopoSettings: AppleCaltopoSettings,
        orgSettings: AppleOrgConfigSettings,
        identityStore: AppleDroneConfirmationStore,
        onFinished: @escaping (ConfigImportNotice) -> Void = { _ in }
    ) {
        self.importer = importer
        self.caltopoSettings = caltopoSettings
        self.orgSettings = orgSettings
        self.identityStore = identityStore
        self.onFinished = onFinished
        _tokenText = State(initialValue: initialToken)
    }

    var body: some View {
        Form {
            Section {
                Text("Scan or choose a map package, R2C2 organization, r2c-tracker enrollment, or CalTopo link QR. R2C1 organization tokens are no longer accepted.")
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                HStack(alignment: .top, spacing: 10) {
                    TextField("Import token", text: $tokenText, axis: .vertical)
                        .font(.caption.monospaced())
                        .lineLimit(2 ... 4)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .textFieldStyle(.roundedBorder)
                        .disabled(submitting)
                    Button {
                        showScanner = true
                    } label: {
                        Image(systemName: "qrcode.viewfinder")
                            .frame(width: 28, height: 28)
                    }
                    .buttonStyle(.bordered)
                    .accessibilityLabel("Scan QR code")
                    .disabled(
                        submitting
                            || !DataScannerViewController.isSupported
                            || !DataScannerViewController.isAvailable
                    )
                }
                Text(recognitionText)
                    .font(.footnote)
                    .foregroundStyle(recognitionColor)
            }
            if submitting || isFailed {
                Section("Import status") {
                    if submitting {
                        switch importer.state {
                        case let .importing(message, progress):
                            if let progress { ProgressView(value: progress) { Text(message) } }
                            else { ProgressView(message) }
                        default:
                            ProgressView("Loading configuration…")
                        }
                    }
                    if isFailed {
                        Text(importer.statusText).foregroundStyle(.red)
                        Text("The configuration was not imported. If the enrollment campaign is inactive, renew its QR/token in Tracker before trying again.")
                            .font(.footnote)
                    }
                }
            }
            Section {
                // On iPhone the three buttons do not fit on one line; stack the file picker
                // above Cancel/Import instead of wrapping its label mid-word. (iPad sheets
                // report a compact size class even when the row fits, so use the idiom.)
                if UIDevice.current.userInterfaceIdiom == .phone {
                    VStack(alignment: .leading, spacing: 12) {
                        chooseFileButton
                        HStack(spacing: 12) {
                            Spacer()
                            cancelAndImportButtons
                        }
                    }
                } else {
                    HStack(spacing: 12) {
                        chooseFileButton
                        Spacer()
                        cancelAndImportButtons
                    }
                }
            }
        }
        .fullScreenCover(isPresented: $showCaltopoLink) {
            NavigationStack {
                AppleCaltopoPersonalProbeView(initialCaltopoLinkURL: caltopoLinkURL)
            }
        }
        .interactiveDismissDisabled(submitting)
        .navigationTitle("Import Config")
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            guard !prepared else { return }
            prepared = true
            importer.prepareForImport()
        }
        .sheet(isPresented: $showScanner) {
            QRCodeScannerView { value in
                tokenText = value
                showScanner = false
            }
            .ignoresSafeArea()
        }
        .fileImporter(
            isPresented: $showFileImporter,
            allowedContentTypes: [.image, .json, .zip, .plainText, .data]
        ) { result in
            guard case let .success(url) = result else { return }
            submitFile(url)
        }
    }

    private var chooseFileButton: some View {
        Button("Choose File", systemImage: "doc.badge.arrow.up") {
            showFileImporter = true
        }
        .buttonStyle(.bordered)
        .disabled(submitting)
    }

    @ViewBuilder
    private var cancelAndImportButtons: some View {
        Button("Cancel", role: .cancel) { dismiss() }
            .buttonStyle(.bordered)
            .disabled(submitting)

        Button(caltopoLinkURL != nil ? "Open CalTopo" : (isFailed ? "Retry" : "Import")) { submitToken() }
            .buttonStyle(.borderedProminent)
            .disabled(!canImport)
    }

    private var packageToken: MutualAidPackageTransferToken? { MutualAidPackageTransferToken.decode(tokenText) }
    private var isFailed: Bool {
        if case .failed = importer.state { return true }
        return false
    }
    private var decodedToken: AndroidConfigJoinToken? { AndroidConfigTokenCodec.decode(tokenText) }
    private var trackerEnrollmentURL: String? {
        AppleTrackerEnrollmentClient.normalizedEnrollmentURL(tokenText)
    }
    private var isTrackerEnrollment: Bool {
        trackerEnrollmentURL != nil
    }

    private var caltopoLinkURL: URL? {
        CaltopoPersonalProbe.caltopoLinkURL(tokenText)
    }

    private var canImport: Bool {
        !submitting
            && !importer.isBusy
            && (caltopoLinkURL != nil || isTrackerEnrollment || decodedToken != nil || packageToken != nil)
    }

    private var recognitionText: String {
        if tokenText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return "Scan QR, paste token, or choose a QR image, JSON config, MA ZIP, or prepared .aol surface package"
        }
        if caltopoLinkURL != nil { return "CalTopo link — opens in the embedded browser" }
        if let packageToken { return "map package: \(packageToken.packageName). Connect to the sender’s Wi-Fi or hotspot and keep its QR panel open." }
        if isTrackerEnrollment { return "Managed r2c-tracker enrollment identified"
        }
        if let decodedToken {
            let label = decodedToken.displayName.isEmpty ? "Unnamed" : decodedToken.displayName
            if decodedToken.kind == .organization {
                return "Organization Teams config: \(label) (tracker access verified after import)"
            }
            return "\(tokenKindName(decodedToken.kind)): \(label)"
        }
        return "Token not recognised"
    }

    private var recognitionColor: Color {
        tokenText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || canImport
            ? .secondary
            : .red
    }

    private func submitToken() {
        guard canImport else { return }
        if caltopoLinkURL != nil {
            showCaltopoLink = true
            return
        }
        submitting = true
        let value = tokenText
        let normalizedTrackerEnrollment = trackerEnrollmentURL
        Task { @MainActor in
            if let normalizedTrackerEnrollment {
                await importer.importTrackerEnrollment(
                    normalizedTrackerEnrollment,
                    caltopoSettings: caltopoSettings,
                    orgSettings: orgSettings,
                    identityStore: identityStore
                )
            } else {
                await importer.importToken(
                    value,
                    caltopoSettings: caltopoSettings,
                    orgSettings: orgSettings,
                    identityStore: identityStore
                )
            }
            submitting = false
            guard !isFailed else { return }
            reportResult()
            dismiss()
        }
    }

    private func submitFile(_ url: URL) {
        guard !submitting else { return }
        submitting = true
        Task { @MainActor in
            var openedCaltopoLink = false
            await importer.importFile(
                url,
                caltopoSettings: caltopoSettings,
                orgSettings: orgSettings,
                identityStore: identityStore,
                onCaltopoLink: { linkURL in
                    tokenText = linkURL.absoluteString
                    openedCaltopoLink = true
                    showCaltopoLink = true
                }
            )
            submitting = false
            if openedCaltopoLink { return }
            guard !isFailed else { return }
            reportResult()
            dismiss()
        }
    }

    private func reportResult() {
        switch importer.state {
        case let .applied(message):
            onFinished(.init(succeeded: true, message: message))
        case let .failed(message):
            onFinished(.init(succeeded: false, message: message))
        case .awaitingSignIn:
            break // The Tracker sign-in prompt owns this result; do not replace it with a success alert.
        case .idle, .downloading, .importing:
            onFinished(.init(succeeded: false, message: "The configuration import did not complete."))
        }
    }

    private func tokenKindName(_ kind: AndroidConfigTokenKind) -> String {
        switch kind {
        case .organization: "Organization"
        case .faa: "FAA"
        case .mutualAid: "Organization"
        }
    }

}

struct QRCodeScannerView: UIViewControllerRepresentable {
    let onScanned: (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onScanned: onScanned) }

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let controller = DataScannerViewController(
            recognizedDataTypes: [.barcode(symbologies: [.qr])],
            qualityLevel: .balanced,
            recognizesMultipleItems: false,
            isHighFrameRateTrackingEnabled: false,
            isPinchToZoomEnabled: true,
            isGuidanceEnabled: true,
            isHighlightingEnabled: true
        )
        controller.delegate = context.coordinator
        try? controller.startScanning()
        return controller
    }

    func updateUIViewController(_ uiViewController: DataScannerViewController, context: Context) {
        if !uiViewController.isScanning { try? uiViewController.startScanning() }
    }

    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let onScanned: (String) -> Void
        init(onScanned: @escaping (String) -> Void) { self.onScanned = onScanned }

        func dataScanner(
            _ dataScanner: DataScannerViewController,
            didAdd addedItems: [RecognizedItem],
            allItems: [RecognizedItem]
        ) {
            for item in addedItems {
                guard case let .barcode(barcode) = item,
                      let value = barcode.payloadStringValue
                else { continue }
                dataScanner.stopScanning()
                onScanned(value)
                return
            }
        }
    }
}
