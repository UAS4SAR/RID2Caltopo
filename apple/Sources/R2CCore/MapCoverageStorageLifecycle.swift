import Foundation

/// Coverage storage lifecycle. Stage 1 gzips the live grid files of incidents untouched for
/// `archiveAfterDays` days; stage 2 deletes incidents still untouched `deleteAfterDays` days after they
/// were archived. The active incident is never touched. Opening an incident unarchives it transparently.
public enum MapCoverageStorageLifecycle {
    public static let defaultArchiveAfterDays = 10
    public static let defaultDeleteAfterDays = 50
    public static let maxDays = 3650
    static let dayMs: Int64 = 24 * 60 * 60 * 1000
    static let lock = NSLock()

    public static func clampDays(_ days: Int) -> Int { min(max(days, 1), maxDays) }

    static func liveURL(directory: URL, incidentID: String, mode: CoverageSensorMode) -> URL {
        directory.appendingPathComponent(MapCoverageStore.fileName(incidentID: incidentID, mode: mode))
    }

    static func gzURL(_ url: URL) -> URL { url.appendingPathExtension("gz") }

    static func safeIncident(_ id: String) -> String {
        let safe = String(id.map { $0.isLetter || $0.isNumber || $0 == "-" || $0 == "_" ? $0 : "_" })
            .trimmingCharacters(in: CharacterSet(charactersIn: "_"))
        return safe.isEmpty ? "default" : safe
    }

    static func modificationMs(_ url: URL) -> Int64 {
        let attrs = try? FileManager.default.attributesOfItem(atPath: url.path)
        guard let d = attrs?[.modificationDate] as? Date else { return 0 }
        return Int64(d.timeIntervalSince1970 * 1000)
    }

    static func setModification(_ url: URL, ms: Int64) {
        try? FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: Double(ms) / 1000)], ofItemAtPath: url.path)
    }

    /// Restores gzip-archived live grid files of `incidentID` to plain `.json` and resets their modification time.
    public static func unarchiveLiveFile(directory: URL, incidentID: String, mode: CoverageSensorMode) {
        lock.lock(); defer { lock.unlock() }
        let plain = liveURL(directory: directory, incidentID: incidentID, mode: mode)
        let gz = gzURL(plain)
        let fm = FileManager.default
        guard !fm.fileExists(atPath: plain.path), fm.fileExists(atPath: gz.path) else { return }
        guard let data = try? Data(contentsOf: gz), let json = try? MapCoverageGzip.decompress(data) else { return }
        do {
            try json.write(to: plain, options: .atomic)
            setModification(plain, ms: Int64(Date().timeIntervalSince1970 * 1000))
            try? fm.removeItem(at: gz)
        } catch {}
    }

    public struct Result { var archivedIncidents = 0; var deletedIncidents = 0 }

    private struct Incident {
        var newestLiveMs: Int64 = 0
        var hasLive = false
    }

    static func gzipFile(_ url: URL) {
        guard let data = try? Data(contentsOf: url), let gz = try? MapCoverageGzip.compress(data) else { return }
        let dest = gzURL(url)
        let mtime = modificationMs(url)
        guard (try? gz.write(to: dest, options: .atomic)) != nil else { return }
        setModification(dest, ms: mtime)
        try? FileManager.default.removeItem(at: url)
    }

    /// Runs both stages. `activeIncidentID` is skipped.
    @discardableResult
    public static func run(directory: URL, activeIncidentID: String?, archiveAfterDays: Int = defaultArchiveAfterDays,
                    deleteAfterDays: Int = defaultDeleteAfterDays, nowMs: Int64 = Int64(Date().timeIntervalSince1970 * 1000)) -> Result {
        lock.lock(); defer { lock.unlock() }
        var result = Result()
        let fm = FileManager.default
        guard let names = try? fm.contentsOfDirectory(atPath: directory.path) else { return result }
        let active = activeIncidentID.map { safeIncident($0.trimmingCharacters(in: .whitespaces).isEmpty ? "standalone" : $0) }
        var incidents: [String: Incident] = [:]
        let regex = try! NSRegularExpression(pattern: "^coverage-(.+?)(-ir)?\\.json(\\.gz)?$")
        for name in names {
            let ns = name as NSString
            guard let m = regex.firstMatch(in: name, range: NSRange(location: 0, length: ns.length)) else { continue }
            let inc = ns.substring(with: m.range(at: 1))
            var item = incidents[inc] ?? Incident()
            if !name.hasSuffix(".gz") {
                item.hasLive = true
                item.newestLiveMs = max(item.newestLiveMs, modificationMs(directory.appendingPathComponent(name)))
            }
            incidents[inc] = item
        }
        let archivesRoot = directory.appendingPathComponent("coverage-archives", isDirectory: true)
        for d in (try? fm.contentsOfDirectory(atPath: archivesRoot.path)) ?? [] {
            var isDir: ObjCBool = false
            if fm.fileExists(atPath: archivesRoot.appendingPathComponent(d).path, isDirectory: &isDir), isDir.boolValue, incidents[d] == nil {
                incidents[d] = Incident()
            }
        }
        let archiveMs = Int64(clampDays(archiveAfterDays)) * dayMs
        let deleteMs = Int64(clampDays(deleteAfterDays)) * dayMs
        for (safe, inc) in incidents {
            if safe == active { continue }
            if inc.hasLive && nowMs - inc.newestLiveMs >= archiveMs {
                for suffix in ["", "-ir"] {
                    let plain = directory.appendingPathComponent("coverage-\(safe)\(suffix).json")
                    if fm.fileExists(atPath: plain.path) { gzipFile(plain) }
                }
                for suffix in ["", "-ir"] {
                    let gz = directory.appendingPathComponent("coverage-\(safe)\(suffix).json.gz")
                    if fm.fileExists(atPath: gz.path) { setModification(gz, ms: nowMs) }
                }
                result.archivedIncidents += 1
            }
            let adir = archivesRoot.appendingPathComponent(safe, isDirectory: true)
            for f in (try? fm.contentsOfDirectory(atPath: adir.path)) ?? [] where f.hasSuffix(".grid.json") {
                gzipFile(adir.appendingPathComponent(f))
            }
            let gzs = ["", "-ir"].map { directory.appendingPathComponent("coverage-\(safe)\($0).json.gz") }
                .filter { fm.fileExists(atPath: $0.path) }
            let liveNow = ["", "-ir"].contains { fm.fileExists(atPath: directory.appendingPathComponent("coverage-\(safe)\($0).json").path) }
            if !gzs.isEmpty && !liveNow {
                let archivedAt = gzs.map { modificationMs($0) }.max() ?? 0
                if nowMs - archivedAt >= deleteMs {
                    for gz in gzs { try? fm.removeItem(at: gz) }
                    for suffix in ["", "-ir"] {
                        try? fm.removeItem(at: directory.appendingPathComponent("coverage-\(safe)\(suffix).archived.grid.json"))
                        try? fm.removeItem(at: directory.appendingPathComponent("coverage-\(safe)\(suffix).archived.grid.json.gz"))
                    }
                    try? fm.removeItem(at: adir)
                    result.deletedIncidents += 1
                }
            }
        }
        return result
    }

    /// Total bytes of all coverage data: live grid files (plain or gzip), unsaved markers and coverage-archives.
    public static func totalCoverageBytes(directory: URL) -> Int64 {
        let fm = FileManager.default
        var total: Int64 = 0
        for name in (try? fm.contentsOfDirectory(atPath: directory.path)) ?? [] where name.hasPrefix("coverage-") {
            let url = directory.appendingPathComponent(name)
            var isDir: ObjCBool = false
            guard fm.fileExists(atPath: url.path, isDirectory: &isDir) else { continue }
            if isDir.boolValue {
                if let e = fm.enumerator(at: url, includingPropertiesForKeys: [.isRegularFileKey, .fileSizeKey]) {
                    for case let f as URL in e {
                        let v = try? f.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey])
                        if v?.isRegularFile == true { total += Int64(v?.fileSize ?? 0) }
                    }
                }
            } else if let size = (try? fm.attributesOfItem(atPath: url.path))?[.size] as? NSNumber {
                total += size.int64Value
            }
        }
        return total
    }

    public static func formatBytes(_ bytes: Int64) -> String {
        if bytes < 1024 { return "\(bytes) bytes" }
        if bytes < 1024 * 1024 { return String(format: "%.1f KB", Double(bytes) / 1024) }
        return String(format: "%.1f MB", Double(bytes) / (1024 * 1024))
    }
}

/// Persisted lifecycle settings (days).
public enum MapCoverageStorageSettings {
    static let archiveKey = "coverage_archive_after_days"
    static let deleteKey = "coverage_delete_after_days"

    public static func archiveAfterDays(_ defaults: UserDefaults = .standard) -> Int {
        guard defaults.object(forKey: archiveKey) != nil else { return MapCoverageStorageLifecycle.defaultArchiveAfterDays }
        return MapCoverageStorageLifecycle.clampDays(defaults.integer(forKey: archiveKey))
    }

    public static func deleteAfterDays(_ defaults: UserDefaults = .standard) -> Int {
        guard defaults.object(forKey: deleteKey) != nil else { return MapCoverageStorageLifecycle.defaultDeleteAfterDays }
        return MapCoverageStorageLifecycle.clampDays(defaults.integer(forKey: deleteKey))
    }

    public static func save(archiveAfterDays: Int, deleteAfterDays: Int, defaults: UserDefaults = .standard) {
        defaults.set(MapCoverageStorageLifecycle.clampDays(archiveAfterDays), forKey: archiveKey)
        defaults.set(MapCoverageStorageLifecycle.clampDays(deleteAfterDays), forKey: deleteKey)
    }
}
