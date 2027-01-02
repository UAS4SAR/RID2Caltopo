import Foundation

/// Downloads organization settings independently of incident-map coordination.
@MainActor
public final class ManagedConfigurationBootstrap<Snapshot> {
    private var inFlight = Set<String>()
    private var completionWaiters: [String: [CheckedContinuation<Void, Never>]] = [:]
    private var lastAttempt: (scope: String, time: TimeInterval)?

    public init() {}

    @discardableResult
    public func refresh(
        scope: String,
        force: Bool = false,
        waitForInFlight: Bool = false,
        now: TimeInterval = ProcessInfo.processInfo.systemUptime,
        fetch: () async throws -> Snapshot?,
        isCurrent: () -> Bool,
        apply: (Snapshot) async throws -> Void
    ) async throws -> Bool {
        guard !scope.isEmpty else { return false }
        // A restored path must get a fresh attempt after an offline request finishes.
        while waitForInFlight && inFlight.contains(scope) {
            await withCheckedContinuation { completionWaiters[scope, default: []].append($0) }
        }
        try Task.checkCancellation()
        guard !inFlight.contains(scope), isCurrent() else { return false }
        if !force, let lastAttempt, lastAttempt.scope == scope,
           now - lastAttempt.time < 30 { return false }
        inFlight.insert(scope)
        lastAttempt = (scope, now)
        defer {
            inFlight.remove(scope)
            let waiters = completionWaiters.removeValue(forKey: scope) ?? []
            for waiter in waiters { waiter.resume() }
        }
        guard let snapshot = try await fetch(), isCurrent() else { return false }
        try await apply(snapshot)
        return true
    }
}

public enum ManagedConfigurationRefreshPolicy {
    public static let appliedAppVersionDefaultsKey = "org.managedConfigAppliedAppVersion"

    /// Matches Android `ManagedConfigApplyPolicy.needsApply`. A stored version applied by a
    /// different app version is applied again, so an upgraded app reads fields its
    /// predecessor ignored (such as Drone Ownership) without a new organization publish.
    public static func shouldApply(
        remoteVersion: Int64,
        localVersion: Int64,
        hasCredentials: Bool,
        readinessSchemaVersion: Int = 1,
        appliedByAppVersion: String? = nil,
        currentAppVersion: String? = nil
    ) -> Bool {
        if CoreFlags.config {
            // Callers that omit the current app version keep the iPad skip for that
            // check. Android always supplies BuildConfig, so a provided version still
            // uses the Rust/Android comparison.
            let rustCurrent = currentAppVersion ?? ""
            let rustApplied = currentAppVersion == nil ? (appliedByAppVersion ?? "") : appliedByAppVersion
            if let rust = R2cNative.configNeedsApply(
                remoteVersionMs: remoteVersion,
                localVersionMs: localVersion,
                readinessSchemaVersion: Int32(readinessSchemaVersion),
                hasTeamCredentials: hasCredentials,
                appliedByAppVersion: rustApplied,
                currentAppVersion: rustCurrent
            ) {
                return rust
            }
        }
        return remoteVersion != localVersion || !hasCredentials || readinessSchemaVersion < 1
            || (currentAppVersion != nil && appliedByAppVersion != currentAppVersion)
    }

    public static func appVersionLabel(shortVersion: String, build: String) -> String {
        if CoreFlags.config, let rust = R2cNative.configAppVersionLabel(shortVersion: shortVersion, build: build) {
            return rust
        }
        return "\(shortVersion)(\(build))"
    }
}
