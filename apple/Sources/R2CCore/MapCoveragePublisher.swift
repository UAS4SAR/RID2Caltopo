import CryptoKit
import Foundation

/// Publishes an archived coverage GeoTIFF to CalTopo as a Map Sheet, mirroring Android
/// MapCoveragePublisher: POST /api/v1/rendergeo (GeoTIFF as a base64 data URL inside the single
/// `json` form field), poll GET /api/v1/geoprogress/<job>, then attach with a single-object
/// POST /api/v1/map/<mapId>/MapGeoImage. The whole-map CollaborativeMap save is never used.
/// No coordinates, credentials or signatures are logged.
public enum MapCoveragePublisher {
    public static let renderGeoPath = "/api/v1/rendergeo"
    public static let geoProgressPrefix = "/api/v1/geoprogress/"
    public static let pollIntervalMs: Int64 = 1_500
    public static let pollTimeoutMs: Int64 = 90_000

    public enum Step: String, Sendable {
        case save, upload, process, attach
    }

    public struct Response: @unchecked Sendable {
        public var ok: Bool
        public var httpCode: Int
        public var result: [String: Any]?
        public var error: String?
        public init(ok: Bool, httpCode: Int, result: [String: Any]?, error: String?) {
            self.ok = ok; self.httpCode = httpCode; self.result = result; self.error = error
        }
    }

    public protocol Transport: Sendable {
        func post(path: String, json: String) async -> Response
        func get(path: String) async -> Response
        func delete(path: String) async -> Response
    }

    public struct RenderedImage: Equatable, Sendable {
        public var backendImageID: String
        public var maxZoom: Int?
        public var downloadableSize: Int64?
    }

    public enum Outcome: Sendable {
        case published(title: String, backendImageID: String, mapGeoImageID: String?, folderID: String?, updatedInPlace: Bool)
        case failed(step: Step, httpCode: Int, message: String)

        public func describe() -> String {
            guard case let .failed(step, code, message) = self else { return "" }
            let what: String
            switch step {
            case .save: what = "saving coverage"
            case .upload: what = "uploading the GeoTIFF"
            case .process: what = "processing the map sheet"
            case .attach: what = "attaching to the map"
            }
            return "Publish failed while \(what)" + (code > 0 ? " (HTTP \(code))" : "") + ": " + message
        }
    }

    public static func mapGeoImagePath(_ mapID: String) -> String { "/api/v1/map/\(mapID)/MapGeoImage" }
    public static func mapGeoImagePath(_ mapID: String, sheetID: String) -> String { "/api/v1/map/\(mapID)/MapGeoImage/\(sheetID)" }

    /// Repeatable name-based UUID (v3 / MD5) per device + map, distinct from the R2C device marker id.
    public static func deterministicSheetID(deviceID: String, mapID: String) -> String {
        deterministicSheetID(deviceID: deviceID, mapID: mapID, mode: .visual)
    }

    /// Repeatable name-based UUID (v3 / MD5) per device + map + sensor mode; Visual and IR ids differ, and neither is
    /// the R2C device marker id. Same algorithm as Android.
    public static func deterministicSheetID(deviceID: String, mapID: String, mode: CoverageSensorMode) -> String {
        if CoreFlags.mapCoverage, let rust = R2cNative.publisherDeterministicSheetId(deviceId: deviceID, mapId: mapID, mode: mode.key) { return rust }
        var b = Array(Insecure.MD5.hash(data: Data("rid2caltopo:coverage-sheet:\(deviceID):\(mapID):\(mode.key)".utf8)))
        b[6] = (b[6] & 0x0F) | 0x30
        b[8] = (b[8] & 0x3F) | 0x80
        let u = UUID(uuid: (b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7], b[8], b[9], b[10], b[11], b[12], b[13], b[14], b[15]))
        return u.uuidString.lowercased()
    }

    /// Local-time day prefix "ddMMM" (e.g. "25Dec"), English month abbreviation, never UTC.
    public static func dayPrefix(now: Date = Date(), timeZone: TimeZone = .current) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = timeZone
        f.dateFormat = "ddMMM"
        return f.string(from: now)
    }

    /// "<ddMMM> <deviceName> Visual Coverage" / "<ddMMM> <deviceName> IR Coverage". Idempotent: an existing day prefix is replaced.
    public static func datedSheetTitle(deviceName: String?, mode: CoverageSensorMode, now: Date = Date(), timeZone: TimeZone = .current) -> String {
        if CoreFlags.mapCoverage, let rust = R2cNative.publisherDatedSheetTitle(deviceName: deviceName, mode: mode.key, dayPrefix: dayPrefix(now: now, timeZone: timeZone)) {
            return rust
        }
        let n = (deviceName ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        // Already a dated sheet title: replace its day prefix rather than appending "<mode> Coverage" again.
        if let r = n.range(of: #"^\d{2}[A-Z][a-z]{2} "#, options: .regularExpression), n.hasSuffix(" Coverage") {
            var rest = n
            rest.removeSubrange(r)
            return "\(dayPrefix(now: now, timeZone: timeZone)) \(rest)"
        }
        return "\(dayPrefix(now: now, timeZone: timeZone)) \(sheetTitle(deviceName: deviceName, mode: mode))"
    }

    /// Repeatable sheet id per device + map + sensor mode + local day ("ddMMM"), so each day's sheet is separate
    /// and same-day republishes update that day's sheet.
    public static func datedDeterministicSheetID(deviceID: String, mapID: String, mode: CoverageSensorMode, dayPrefix: String) -> String {
        if CoreFlags.mapCoverage, let rust = R2cNative.publisherDatedSheetId(deviceId: deviceID, mapId: mapID, mode: mode.key, dayPrefix: dayPrefix) { return rust }
        var b = Array(Insecure.MD5.hash(data: Data("rid2caltopo:coverage-sheet:\(deviceID):\(mapID):\(mode.key):\(dayPrefix)".utf8)))
        b[6] = (b[6] & 0x0F) | 0x30
        b[8] = (b[8] & 0x3F) | 0x80
        let u = UUID(uuid: (b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7], b[8], b[9], b[10], b[11], b[12], b[13], b[14], b[15]))
        return u.uuidString.lowercased()
    }

    /// Stored published id only if that sheet is still on the map with `title` (i.e. it is this day's sheet).
    public static func storedSheetIDForTitle(_ sheets: [MapSheet], storedID: String?, title: String) -> String? {
        guard let stored = storedID?.trimmingCharacters(in: .whitespacesAndNewlines), !stored.isEmpty else { return nil }
        return sheets.first { $0.id.caseInsensitiveCompare(stored) == .orderedSame && $0.title.trimmingCharacters(in: .whitespacesAndNewlines) == title }?.id
    }

    public static func sheetTitle(deviceName: String?) -> String { sheetTitle(deviceName: deviceName, mode: .visual) }

    /// "<deviceName> Visual Coverage" / "<deviceName> IR Coverage" (fallback "RID2Caltopo Visual Coverage" / "RID2Caltopo IR Coverage").
    public static func sheetTitle(deviceName: String?, mode: CoverageSensorMode) -> String {
        if CoreFlags.mapCoverage, let rust = R2cNative.publisherSheetTitle(deviceName: deviceName, mode: mode.key) { return rust }
        let n = (deviceName ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let base = (n.isEmpty || n == "<unknown>") ? "RID2Caltopo" : n
        return "\(base) \(mode.displayName) Coverage"
    }

    public struct MapSheet: Equatable, Sendable {
        public var id: String
        public var title: String
        public init(id: String, title: String) { self.id = id; self.title = title }
    }

    /// Deterministic id match, else a stored published id still on the map, else a sheet titled like ours.
    public static func matchExistingSheet(_ sheets: [MapSheet], deterministicID: String, storedID: String?, title: String) -> String? {
        if CoreFlags.mapCoverage, R2cNative.publisherSheetTitle(deviceName: nil, mode: "visual") != nil {
            return R2cNative.publisherMatchSheet(sheets: sheets.map { ($0.id, $0.title) }, deterministicId: deterministicID, storedId: storedID, title: title)
        }
        if let m = sheets.first(where: { $0.id.caseInsensitiveCompare(deterministicID) == .orderedSame }) { return m.id }
        if let stored = storedID?.trimmingCharacters(in: .whitespacesAndNewlines), !stored.isEmpty,
           let m = sheets.first(where: { $0.id.caseInsensitiveCompare(stored) == .orderedSame }) { return m.id }
        return sheets.first(where: { $0.title.trimmingCharacters(in: .whitespacesAndNewlines) == title })?.id
    }

    public enum RemoveOutcome: Equatable, Sendable {
        case removed(sheetID: String)
        case notFound
        case failed(httpCode: Int, message: String)
    }

    /// Deletes this device's coverage sheet, trying candidate ids in order; 404 moves to the next.
    public static func remove(mapID: String, candidateIDs: [String], transport: Transport) async -> RemoveOutcome {
        if mapID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return .failed(httpCode: 0, message: "No CalTopo map is connected.") }
        var seen = Set<String>()
        let ids = candidateIDs.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && seen.insert($0.lowercased()).inserted }
        if ids.isEmpty { return .notFound }
        for id in ids {
            let r = await transport.delete(path: mapGeoImagePath(mapID, sheetID: id))
            if r.ok { return .removed(sheetID: id) }
            if r.httpCode == 404 { continue }
            let msg = (r.error?.isEmpty == false ? r.error! : "CalTopo rejected the request.")
            return .failed(httpCode: r.httpCode, message: String(msg.prefix(200)))
        }
        return .notFound
    }

    /// Concise step timing for the operational log (no ids, coordinates or secrets).
    static func logTiming(_ message: String) {
        OperationalBridgePacketLog.write?("INFO", "MapCoveragePublish", "timing " + message)
    }

    static func isSheetIDPath(_ path: String) -> Bool {
        let parts = path.split(separator: "/", omittingEmptySubsequences: false).map(String.init)
        // "", "api", "v1", "map", <mapId>, "MapGeoImage", <sheetId>
        guard parts.count == 7, parts[0].isEmpty, parts[1] == "api", parts[2] == "v1", parts[3] == "map",
              !parts[4].isEmpty, parts[5] == "MapGeoImage", !parts[6].isEmpty else { return false }
        return parts[6].allSatisfy { $0.isLetter || $0.isNumber || $0 == "-" }
    }

    /// True for the CalTopo paths a personal session may use for coverage publishing.
    public static func isCoveragePublishPath(_ path: String?) -> Bool {
        if CoreFlags.mapCoverage, let rust = R2cNative.publisherIsPublishPath(path) { return rust }
        guard let path else { return false }
        if path == renderGeoPath { return true }
        if isSheetIDPath(path) { return true }
        guard path.hasPrefix(geoProgressPrefix) else { return false }
        let id = path.dropFirst(geoProgressPrefix.count)
        return !id.isEmpty && id.allSatisfy { $0.isLetter || $0.isNumber || $0 == "-" }
    }

    static func jsonString(_ object: [String: Any]) -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys]) else { return "{}" }
        return String(decoding: data, as: UTF8.self)
    }

    public static func renderGeoJSON(tifBytes: Data, title: String) -> String {
        jsonString([
            "url": "data:image/tiff;base64," + tifBytes.base64EncodedString(),
            "title": title,
            "shared": false,
            "accountId": NSNull(),
        ])
    }

    public static func parseJobID(_ result: [String: Any]?) -> String? {
        let id = ((result?["id"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return id.isEmpty ? nil : id
    }

    public enum Progress: Equatable, Sendable {
        case pending
        case done(RenderedImage)
        case error(String)
    }

    static func intValue(_ v: Any?) -> Int64? {
        if let n = v as? NSNumber { return n.int64Value }
        if let i = v as? Int { return Int64(i) }
        return nil
    }

    public static func parseProgress(_ result: [String: Any]?) -> Progress {
        if CoreFlags.mapCoverage {
            let image = result?["image"] as? [String: Any]
            let props = image?["properties"] as? [String: Any]
            if let parsed = R2cNative.publisherParseProgress(
                present: result != nil,
                state: (result?["state"] as? String) ?? "",
                error: result?["error"] == nil ? nil : ((result?["error"] as? String) ?? ""),
                imageId: image == nil ? nil : ((image?["id"] as? String) ?? ""),
                maxZoom: intValue(props?["maxZoom"]).map { Int($0) },
                downloadableSize: intValue(props?["downloadableSize"])
            ) {
                switch parsed.kind {
                case "done":
                    return .done(RenderedImage(backendImageID: parsed.backendImageId, maxZoom: parsed.maxZoom, downloadableSize: parsed.downloadableSize))
                case "pending":
                    return .pending
                default:
                    return .error(parsed.message)
                }
            }
        }
        guard let result else { return .error("CalTopo returned no progress information.") }
        let state = ((result["state"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let lower = state.lowercased()
        if lower.hasPrefix("error") || lower.hasPrefix("fail") || result["error"] != nil {
            let err = (result["error"] as? String) ?? ""
            let detail = !err.isEmpty ? err : (!state.isEmpty ? state : "unknown error")
            return .error("CalTopo could not process the GeoTIFF: \(detail)")
        }
        if lower != "done" { return .pending }
        guard let image = result["image"] as? [String: Any] else {
            return .error("CalTopo finished processing but returned no map sheet.")
        }
        let id = ((image["id"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !id.isEmpty else { return .error("CalTopo finished processing but returned no map sheet id.") }
        let props = image["properties"] as? [String: Any]
        let maxZoom = intValue(props?["maxZoom"]).map { Int($0) }
        let size = intValue(props?["downloadableSize"])
        return .done(RenderedImage(backendImageID: id, maxZoom: maxZoom, downloadableSize: size))
    }

    public static func mapGeoImageJSON(image: RenderedImage, title: String, folderID: String?, id: String? = nil) -> String {
        if CoreFlags.mapCoverage, let rust = R2cNative.publisherMapGeoImageJson(backendImageId: image.backendImageID, title: title, folderId: folderID, id: id, maxZoom: image.maxZoom, downloadableSize: image.downloadableSize) {
            return rust
        }
        var props: [String: Any] = [
            "class": "MapGeoImage",
            "backendImageId": image.backendImageID,
            "title": title,
            "croppable": false,
        ]
        let folder = (folderID ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        props["folderId"] = folder.isEmpty ? NSNull() : folder
        if let size = image.downloadableSize { props["downloadableSize"] = size }
        if let z = image.maxZoom { props["maxZoom"] = z }
        return jsonString([
            "type": "Feature",
            "id": (id?.isEmpty == false) ? id! : NSNull(),
            "geometry": NSNull(),
            "properties": props,
        ])
    }

    struct Failure: Error { let step: Step; let code: Int; let message: String }

    static func checkOK(_ step: Step, _ r: Response) throws {
        if !r.ok {
            let msg = (r.error?.isEmpty == false) ? r.error! : "CalTopo rejected the request."
            throw Failure(step: step, code: r.httpCode, message: String(msg.prefix(200)))
        }
        if let status = r.result?["status"] as? String, !status.isEmpty, status != "ok" {
            throw Failure(step: step, code: r.httpCode, message: "CalTopo status: \(status)")
        }
    }

    /// Runs upload, processing and attach.
    public static func publish(
        mapID: String,
        geoTiffURL: URL,
        title: String,
        folderID: String?,
        transport: Transport,
        targetSheetID: String? = nil,
        allowNullIDFallback: Bool = true,
        replaceExisting: Bool = false,
        onProgress: @Sendable (String) -> Void = { _ in },
        pollIntervalMs: Int64 = pollIntervalMs,
        pollTimeoutMs: Int64 = pollTimeoutMs,
        clock: @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) },
        sleep: @Sendable (Int64) async -> Void = { ms in try? await Task.sleep(nanoseconds: UInt64(max(0, ms)) * 1_000_000) }
    ) async -> Outcome {
        var publishStartedAt = clock()
        do {
            if mapID.trimmingCharacters(in: .whitespaces).isEmpty {
                throw Failure(step: .upload, code: 0, message: "No CalTopo map is connected.")
            }
            guard let bytes = try? Data(contentsOf: geoTiffURL), !bytes.isEmpty else {
                throw Failure(step: .save, code: 0, message: "Archived GeoTIFF file is missing.")
            }
            onProgress("Uploading GeoTIFF…")
            publishStartedAt = clock()
            let publishStart = publishStartedAt
            var stepStart = publishStart
            let upload = await transport.post(path: renderGeoPath, json: renderGeoJSON(tifBytes: bytes, title: title))
            logTiming("upload http=\(upload.httpCode) stepMs=\(clock() - stepStart)")
            stepStart = clock()
            try checkOK(.upload, upload)
            guard let jobID = parseJobID(upload.result) else {
                throw Failure(step: .upload, code: 200, message: "CalTopo did not return a processing job id.")
            }

            onProgress("Processing map sheet…")
            var polls = 0
            let deadline = clock() + pollTimeoutMs
            var rendered: RenderedImage?
            while rendered == nil {
                await sleep(pollIntervalMs)
                let p = await transport.get(path: geoProgressPrefix + jobID)
                polls += 1
                try checkOK(.process, p)
                switch parseProgress(p.result) {
                case let .done(image): rendered = image
                case let .error(message): throw Failure(step: .process, code: p.httpCode, message: message)
                case .pending:
                    if clock() >= deadline {
                        throw Failure(step: .process, code: p.httpCode,
                                      message: "Timed out after \(pollTimeoutMs / 1000) s waiting for CalTopo to process the GeoTIFF.")
                    }
                }
            }

            logTiming("process polls=\(polls) stepMs=\(clock() - stepStart)")
            stepStart = clock()
            onProgress("Attaching to map…")
            let image = rendered!
            let folder = folderID?.trimmingCharacters(in: .whitespacesAndNewlines)
            let folderOut: String? = (folder?.isEmpty ?? true) ? nil : folder
            if let target = targetSheetID?.trimmingCharacters(in: .whitespacesAndNewlines), !target.isEmpty {
                if replaceExisting {
                    // Updating an existing sheet in place keeps CalTopo's previous backendImageId (the old
                    // raster stays visible), so delete the old sheet and recreate it with the same id.
                    onProgress("Replacing existing map sheet…")
                    let del = await transport.delete(path: mapGeoImagePath(mapID, sheetID: target))
                    if !del.ok && del.httpCode != 404 {
                        let msg = (del.error?.isEmpty == false) ? del.error! : "Could not remove the previous map sheet."
                        throw Failure(step: .attach, code: del.httpCode, message: String(msg.prefix(200)))
                    }
                }
                let up = await transport.post(path: mapGeoImagePath(mapID, sheetID: target),
                                              json: mapGeoImageJSON(image: image, title: title, folderID: folderID, id: target))
                var rejected = false
                do { try checkOK(.attach, up) } catch {
                    if allowNullIDFallback && up.httpCode >= 400 { rejected = true } else { throw error }
                }
                if !rejected {
                    let got = (up.result?["id"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? target
                    logTiming("attach http=\(up.httpCode) stepMs=\(clock() - stepStart) totalMs=\(clock() - publishStart)")
                    return .published(title: title, backendImageID: image.backendImageID, mapGeoImageID: got,
                                      folderID: folderOut, updatedInPlace: true)
                }
            }
            let attach = await transport.post(path: mapGeoImagePath(mapID), json: mapGeoImageJSON(image: image, title: title, folderID: folderID))
            try checkOK(.attach, attach)
            let attached = (attach.result?["id"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            logTiming("attach http=\(attach.httpCode) stepMs=\(clock() - stepStart) totalMs=\(clock() - publishStart)")
            return .published(title: title, backendImageID: image.backendImageID, mapGeoImageID: attached,
                              folderID: folderOut, updatedInPlace: false)
        } catch let f as Failure {
            logTiming("failed step=\(f.step.rawValue) http=\(f.code) totalMs=\(clock() - publishStartedAt)")
            return .failed(step: f.step, httpCode: f.code, message: f.message)
        } catch {
            return .failed(step: .upload, httpCode: 0, message: error.localizedDescription)
        }
    }
}

public enum MapCoveragePublishError: Error, Equatable, LocalizedError {
    case noCoverage
    public var errorDescription: String? { "No coverage cells to publish." }
}

public extension MapCoveragePublisher {
    /// Summary for Publish Both. Values are nil on success, otherwise the failure message.
    static func publishBothSummary(_ failures: [CoverageSensorMode: String?]) -> String {
        let order: [CoverageSensorMode] = [.visual, .ir]
        let ok = order.filter { failures[$0] != nil && failures[$0]! == nil }
        let bad = order.filter { (failures[$0] ?? nil) != nil }
        if bad.isEmpty && ok.count == 2 { return "Published Visual and IR to CalTopo" }
        var parts: [String] = []
        if !ok.isEmpty { parts.append("Published " + ok.map(\.displayName).joined(separator: " and ") + " to CalTopo") }
        for m in bad { parts.append("\(m.displayName) failed: \((failures[m] ?? nil) ?? "unknown error")") }
        return parts.isEmpty ? "Publish failed." : parts.joined(separator: ". ")
    }
}
