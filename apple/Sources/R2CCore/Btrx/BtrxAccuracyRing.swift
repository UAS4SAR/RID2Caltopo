import CryptoKit
import Foundation

/// CalTopo accuracy ring for one published BTRX clue. The radius is the raw ±2σ in metres
/// (not the on-map display clamp). Unknown accuracy produces no ring and no title.
/// Coordinates are only written into the Shape request and the sidecar, never into logs.
public enum BtrxAccuracyRing {
    public static let earthRadiusM = 6_371_008.8
    public static let metersToFeet = 3.280839895
    public static let pointCount = 73
    public static let pending = "pending"
    public static let published = "published"
    public static let pendingText = "Accuracy ring upload pending."

    public static func known(_ plusMinus2sM: Double) -> Bool {
        plusMinus2sM.isFinite && plusMinus2sM >= 0
    }

    public static func known(_ plusMinus2sM: Float) -> Bool { known(Double(plusMinus2sM)) }

    /// Publish a Shape only when the clue is going to CalTopo and ±2σ is known.
    public static func shouldQueue(plusMinus2sM: Double, publish: Bool) -> Bool {
        publish && known(plusMinus2sM)
    }

    public static let skipLocalOnly = "local_only"
    public static let skipNo2Sigma = "no_2sigma"
    public static let skipNotBtrx = "not_btrx_clue"
    public static let skipMap = "map_mismatch"
    public static let skipTeam = "team_mismatch"
    public static let skipSettledFolder = "settled_folder"

    /// Nil when a ring should be queued. `btrxClue` false is the ordinary video clue path.
    public static func skipReason(publish: Bool, plusMinus2sM: Double, btrxClue: Bool) -> String? {
        if !btrxClue { return skipNotBtrx }
        if !publish { return skipLocalOnly }
        if !known(plusMinus2sM) { return skipNo2Sigma }
        return nil
    }

    public static func ringLine(clueID: String, publish: Bool, plusMinus2sM: Double, btrxClue: Bool) -> String {
        let short = shortClueID(clueID)
        guard let reason = skipReason(publish: publish, plusMinus2sM: plusMinus2sM, btrxClue: btrxClue) else {
            return "BTRX ring queued clue=\(short)"
        }
        return "BTRX ring skipped clue=\(short) reason=\(reason)"
    }

    public static func ringSkipped(_ clueID: String, reason: String) -> String {
        "BTRX ring skipped clue=\(shortClueID(clueID)) reason=\(reason)"
    }

    /// `BTRX range: <label> 75'` or `BTRX range: <label> 23 m`.
    /// `units` is read by the caller at POST time. The stored radius stays metres.
    public static func title(_ labelName: String, radiusM: Double, units: DisplayUnits = .current) -> String {
        guard radiusM.isFinite else { return "" }
        return "BTRX range: \(labelName) \(radiusLabel(radiusM, units: units))"
    }

    public static func titleIfKnown(_ labelName: String, plusMinus2sM: Double, units: DisplayUnits = .current) -> String? {
        guard known(plusMinus2sM) else { return nil }
        return title(labelName, radiusM: plusMinus2sM, units: units)
    }

    /// Imperial whole feet with an apostrophe, metric whole metres from `DisplayUnits.length`.
    public static func radiusLabel(_ radiusM: Double, units: DisplayUnits) -> String {
        let shown = units.length(radiusM)
        if units == .metric { return shown }
        let number = shown.split(separator: " ").first.map(String.init) ?? shown
        return number + "'"
    }

    /// First 8 characters of the marker id sent as `r2c-clue-id`, lowercased.
    public static func shortClueID(_ markerID: String) -> String {
        String(markerID.trimmingCharacters(in: .whitespacesAndNewlines).prefix(8))
            .lowercased(with: Locale(identifier: "en_US_POSIX"))
    }

    public static func description(_ clueTitle: String, markerID: String) -> String {
        "Accuracy ring for clue \(clueTitle) (\(shortClueID(markerID)))"
    }

    /// Stored map label, else the clue title with a leading "BTRX: " removed.
    public static func mapLabel(_ storedLabel: String?, clueTitle: String, recordTitle: String) -> String {
        let stored = storedLabel?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if !stored.isEmpty { return stored }
        let picked = clueTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        let title = picked.isEmpty ? recordTitle.trimmingCharacters(in: .whitespacesAndNewlines) : picked
        let prefix = "BTRX: "
        if title.hasPrefix(prefix) { return String(title.dropFirst(prefix.count)) }
        return title
    }

    public static func clueTitleForRing(_ stored: String?, _ recordTitle: String) -> String {
        let trimmed = stored?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if !trimmed.isEmpty { return trimmed }
        return recordTitle.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    public static func failureText(statusCode: Int) -> String {
        statusCode > 0 ? "Accuracy ring upload failed (HTTP \(statusCode))." : "Accuracy ring upload failed."
    }

    /// Same Shape id on every retry. Lowercase, and not the clue id. Matches Java `UUID.nameUUIDFromBytes`.
    public static func ringID(_ clueID: String) -> String {
        nameUUID(Data("btrx-ring-\(clueID)".utf8))
    }

    /// Closed geodesic circle. 73 points, [lon, lat], first identical to last.
    /// Bearings are k * 5 degrees for k = 0..71, then the start point again.
    public static func circle(lat: Double, lon: Double, radiusM: Double) -> [[Double]] {
        var points: [[Double]] = []
        points.reserveCapacity(pointCount)
        for k in 0..<72 {
            points.append(destination(lat: lat, lon: lon, radiusM: radiusM, bearingDeg: Double(k * 5)))
        }
        if let first = points.first { points.append(first) }
        return points
    }

    /// Feature posted to `/api/v1/map/<mapId>/Shape/<ringId>`. No parent link. `folderId` only when known.
    public static func feature(
        ringID: String,
        lat: Double,
        lon: Double,
        radiusM: Double,
        labelName: String,
        clueTitle: String,
        markerID: String,
        folderID: String? = nil,
        units: DisplayUnits = .current
    ) -> [String: Any] {
        var properties: [String: Any] = [
            "class": "Shape",
            "title": title(labelName, radiusM: radiusM, units: units),
            "description": description(clueTitle, markerID: markerID),
            "stroke": "#000000",
            "stroke-width": 2,
            "stroke-opacity": 1,
        ]
        let folder = folderID?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if !folder.isEmpty { properties["folderId"] = folder }
        return [
            "id": ringID,
            "type": "Feature",
            "properties": properties,
            "geometry": [
                "type": "LineString",
                "coordinates": circle(lat: lat, lon: lon, radiusM: radiusM),
            ] as [String: Any],
        ]
    }

    private static func destination(lat: Double, lon: Double, radiusM: Double, bearingDeg: Double) -> [Double] {
        let phi1 = lat * .pi / 180
        let lambda1 = lon * .pi / 180
        let theta = bearingDeg * .pi / 180
        let delta = radiusM / earthRadiusM
        let sinPhi1 = sin(phi1)
        let cosPhi1 = cos(phi1)
        let sinDelta = sin(delta)
        let cosDelta = cos(delta)
        let phi2 = asin(sinPhi1 * cosDelta + cosPhi1 * sinDelta * cos(theta))
        let lambda2 = lambda1 + atan2(sin(theta) * sinDelta * cosPhi1, cosDelta - sinPhi1 * sin(phi2))
        return [wrapLon(lambda2 * 180 / .pi), phi2 * 180 / .pi]
    }

    private static func wrapLon(_ deg: Double) -> Double {
        let wrapped = ((deg + 180).truncatingRemainder(dividingBy: 360) + 360).truncatingRemainder(dividingBy: 360) - 180
        return wrapped == -180 ? 180 : wrapped
    }

    /// MD5 name-based UUID, version 3, IETF variant. Same bytes as `java.util.UUID.nameUUIDFromBytes`.
    private static func nameUUID(_ data: Data) -> String {
        var bytes = Array(Insecure.MD5.hash(data: data))
        bytes[6] = (bytes[6] & 0x0F) | 0x30
        bytes[8] = (bytes[8] & 0x3F) | 0x80
        let hex = bytes.map { String(format: "%02x", $0) }.joined()
        let s = hex
        return "\(s.prefix(8))-\(s.dropFirst(8).prefix(4))-\(s.dropFirst(12).prefix(4))-\(s.dropFirst(16).prefix(4))-\(s.dropFirst(20))"
    }
}

/// Sidecar kept beside the clue image so a restart can post the same Shape.
public struct BtrxAccuracyRingRequest: Codable, Equatable, Sendable {
    public var clueId: String
    public var ringId: String
    public var lat: Double
    public var lon: Double
    public var radiusM: Double
    public var title: String
    /// Clue marker title captured at submit. Missing on sidecars written before build 479.
    public var clueTitle: String?
    /// Map-label name captured at submit. Missing on sidecars written before build 479.
    public var labelName: String?
    public var state: String
    public var lastError: String
    public var attempts: Int

    public var displayError: String { lastError.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? BtrxAccuracyRing.pendingText : lastError }

    public func markedPublished() -> BtrxAccuracyRingRequest {
        var copy = self
        copy.state = BtrxAccuracyRing.published
        copy.lastError = ""
        return copy
    }

    public func markedFailed(_ text: String) -> BtrxAccuracyRingRequest {
        var copy = self
        copy.state = BtrxAccuracyRing.pending
        copy.lastError = text
        copy.attempts += 1
        return copy
    }

    public static func pending(
        clueId: String,
        lat: Double,
        lon: Double,
        radiusM: Double,
        clueTitle: String = "",
        labelName: String = ""
    ) -> BtrxAccuracyRingRequest {
        BtrxAccuracyRingRequest(
            clueId: clueId,
            ringId: BtrxAccuracyRing.ringID(clueId),
            lat: lat,
            lon: lon,
            radiusM: radiusM,
            title: "",
            clueTitle: clueTitle,
            labelName: labelName,
            state: BtrxAccuracyRing.pending,
            lastError: "",
            attempts: 0
        )
    }
}

public enum BtrxAccuracyRingFile {
    public static func url(beside imageURL: URL, clueId: String) -> URL {
        imageURL.deletingLastPathComponent().appendingPathComponent("btrx-ring-\(clueId).json")
    }

    public static func write(_ request: BtrxAccuracyRingRequest, to url: URL) throws {
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        let data = try JSONEncoder().encode(request)
        try data.write(to: url, options: .atomic)
    }

    public static func read(_ url: URL) -> BtrxAccuracyRingRequest? {
        guard FileManager.default.fileExists(atPath: url.path),
              let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(BtrxAccuracyRingRequest.self, from: data)
    }

    public static func delete(_ url: URL) {
        try? FileManager.default.removeItem(at: url)
    }
}
