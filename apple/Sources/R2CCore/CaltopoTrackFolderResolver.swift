import Foundation

public enum CaltopoMapArtifactReason: String, Sendable, Equatable {
    case firstTrack = "first-track"
    case clue = "clue"
}

public struct CaltopoTrackFolderIDs: Sendable, Equatable {
    public let active: String
    public let archive: String
    /// True when this resolution POSTed at least one new folder.
    public let created: Bool

    public init(active: String, archive: String, created: Bool = false) {
        self.active = active
        self.archive = archive
        self.created = created
    }
}

public actor CaltopoTrackFolderResolver {
    public typealias FetchSnapshot = @Sendable () async throws -> CaltopoArtifactSnapshot
    public typealias CreateFolder = @Sendable (
        _ title: String,
        _ visible: Bool,
        _ labelVisible: Bool
    ) async throws -> String
    public typealias DeleteFolder = @Sendable (_ folderID: String) async throws -> Void

    private var resolutionTask: Task<CaltopoTrackFolderIDs, Error>?
    private var resolutionID: UUID?

    public init() {}

    public func reset() {
        resolutionTask?.cancel()
        resolutionTask = nil
        resolutionID = nil
    }

    public func resolve(
        trackFolderName: String,
        date: Date = Date(),
        timeZone: TimeZone = .current,
        settleDelay: Duration = .zero,
        existingActiveID: String? = nil,
        existingArchiveID: String? = nil,
        fetchSnapshot: @escaping FetchSnapshot,
        createFolder: @escaping CreateFolder,
        deleteFolder: @escaping DeleteFolder = { _ in }
    ) async throws -> CaltopoTrackFolderIDs {
        if let resolutionTask {
            return try await resolutionTask.value
        }

        let activeName = Self.normalizedTrackFolderName(trackFolderName)
        let archiveName = Self.archiveFolderName(
            trackFolderName: activeName,
            date: date,
            timeZone: timeZone
        )
        let knownActive: String? = {
            let trimmed = existingActiveID?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return trimmed.isEmpty ? nil : trimmed
        }()
        let knownArchive: String? = {
            let trimmed = existingArchiveID?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return trimmed.isEmpty ? nil : trimmed
        }()
        let taskID = UUID()
        let task = Task {
            let snapshot = try await fetchSnapshot()
            var activeID = knownActive ?? Self.preferredFolderID(
                named: activeName,
                in: snapshot
            )
            var archiveID = knownArchive ?? Self.preferredFolderID(
                named: archiveName,
                in: snapshot
            )
            var createdFolder = false
            var createdActiveID: String?
            var createdArchiveID: String?

            // Create returns the GUID; that response is the acknowledgement — do not
            // re-read the map to confirm. Optional settleDelay / deleteFolder are unused.
            // Check adopted / snapshot ids first; create only what is still missing.
            _ = settleDelay
            _ = deleteFolder
            if activeID == nil {
                let created = try await createFolder(activeName, true, true)
                createdActiveID = created
                activeID = created
                createdFolder = true
            }
            if archiveID == nil {
                let created = try await createFolder(archiveName, false, false)
                createdArchiveID = created
                archiveID = created
                createdFolder = true
            }
            _ = createdActiveID
            _ = createdArchiveID

            return CaltopoTrackFolderIDs(
                active: activeID!,
                archive: archiveID!,
                created: createdFolder
            )
        }
        resolutionID = taskID
        resolutionTask = task

        do {
            return try await task.value
        } catch {
            if resolutionID == taskID {
                resolutionTask = nil
                resolutionID = nil
            }
            throw error
        }
    }

    public static func archiveFolderName(
        trackFolderName: String,
        date: Date = Date(),
        timeZone: TimeZone = .current
    ) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = timeZone
        formatter.dateFormat = "ddMMM"
        let day = formatter.string(from: date)
        if CoreFlags.clues, let rust = R2cNative.clueArchiveFolderName(trackFolderName: trackFolderName, dayStamp: day) {
            return rust
        }
        return normalizedTrackFolderName(trackFolderName) + " " + day
    }

    /// Calendar day used for "Drone Tracks &lt;ddMMM&gt;": earliest observation, else fallback.
    public static func flightArchiveDate(
        observations: [RidObservation],
        fallback: Date = Date()
    ) -> Date {
        observations.map(\.receivedAt).min() ?? fallback
    }

    /// Adopt an existing dated archive folder from a connect/full-read snapshot, or create it.
    /// Never returns a blank id (map root). Does not create the active "Drone Tracks" folder.
    public static func adoptOrCreateArchiveFolderID(
        trackFolderName: String,
        flightDate: Date,
        timeZone: TimeZone = .current,
        existingArchiveID: String? = nil,
        snapshot: CaltopoArtifactSnapshot,
        createFolder: (String, Bool, Bool) async throws -> String
    ) async throws -> String {
        let archiveName = archiveFolderName(
            trackFolderName: trackFolderName,
            date: flightDate,
            timeZone: timeZone
        )
        let known: String? = {
            let trimmed = existingArchiveID?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return trimmed.isEmpty ? nil : trimmed
        }()
        // Prefer a same-title match from the full read over creating a duplicate.
        if let adopted = preferredFolderID(named: archiveName, in: snapshot) {
            return adopted
        }
        // Caller may pass a session-cached id only when it already names this flight day.
        if let known { return known }
        return try await createFolder(archiveName, false, false)
    }

    public static func normalizedTrackFolderNameForAdoption(_ value: String) -> String {
        normalizedTrackFolderName(value)
    }

    /// Match CalTopo folder titles by trimmed, case-insensitive comparison.
    public static func folderTitlesMatch(_ title: String, expected: String) -> Bool {
        if CoreFlags.clues, let rust = R2cNative.clueFolderTitlesMatch(title: title, expected: expected) {
            return rust
        }
        let left = title.trimmingCharacters(in: .whitespacesAndNewlines)
        let right = expected.trimmingCharacters(in: .whitespacesAndNewlines)
        return left.compare(right, options: [.caseInsensitive, .diacriticInsensitive]) == .orderedSame
    }

    /// Folder id already adopted for this flight's dated folder. Flight-end archive
    /// uses it immediately and does not wait on another full map read.
    public static func immediateArchiveFolderID(
        flightFolderName: String,
        todayFolderName: String,
        knownID: String?
    ) -> String? {
        let known = knownID?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !known.isEmpty, folderTitlesMatch(flightFolderName, expected: todayFolderName) else { return nil }
        return known
    }

    /// First matching folder id in a connect snapshot (trimmed, case-insensitive).
    public static func adoptedFolderID(named expectedTitle: String, in snapshot: CaltopoArtifactSnapshot) -> String? {
        let expected = normalizedTrackFolderName(expectedTitle)
        return snapshot.folders.first { folderTitlesMatch($0.title, expected: expected) }?.id
    }

    private static func normalizedTrackFolderName(_ value: String) -> String {
        if CoreFlags.clues, let rust = R2cNative.clueNormalizedFolderName(value) {
            return rust
        }
        let trimmed = value.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? "Drone Tracks" : trimmed
    }

    private static func folderTitle(_ title: String, matches expected: String) -> Bool {
        folderTitlesMatch(title, expected: expected)
    }

    private static func preferredFolderID(
        named expectedTitle: String,
        in snapshot: CaltopoArtifactSnapshot,
        excluding excludedID: String? = nil
    ) -> String? {
        let occupied = occupiedFolderIDs(in: snapshot)
        return snapshot.folders
            .filter {
                $0.id != excludedID
                    && folderTitle($0.title, matches: expectedTitle)
            }
            .sorted {
                let lhsOccupied = occupied.contains($0.id)
                let rhsOccupied = occupied.contains($1.id)
                if lhsOccupied != rhsOccupied { return lhsOccupied }
                return $0.id < $1.id
            }
            .first?
            .id
    }

    private static func occupiedFolderIDs(in snapshot: CaltopoArtifactSnapshot) -> Set<String> {
        var occupied = Set(snapshot.items.map(\.folderID))
        occupied.formUnion(snapshot.folders.compactMap(\.parentID))
        var changed = true
        while changed {
            changed = false
            for folder in snapshot.folders {
                guard occupied.contains(folder.id),
                      let parentID = folder.parentID,
                      occupied.insert(parentID).inserted
                else { continue }
                changed = true
            }
        }
        return occupied
    }
}
