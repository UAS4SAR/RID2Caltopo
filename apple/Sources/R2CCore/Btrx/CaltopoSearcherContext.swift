import Foundation

/// Searcher context extracted from the existing CalTopo artifact cache. No extra network calls.
public final class CaltopoSearcherContext: @unchecked Sendable {
    public enum ZoneKind: String, Sendable { case icp, staging, launch }

    public struct TrackSample: Equatable, Sendable {
        public var trackId: String
        public var lat: Double
        public var lon: Double
        public var updatedTs: Int64
        public init(trackId: String, lat: Double, lon: Double, updatedTs: Int64) {
            self.trackId = trackId; self.lat = lat; self.lon = lon; self.updatedTs = updatedTs
        }
    }

    public struct SearcherTrack: Equatable, Sendable {
        public var trackId: String
        public var title: String
        public var samples: [TrackSample]
        public var lastReceivedMs: Int64
        public var last: TrackSample? { samples.last }
    }

    public struct IcpZone: Equatable, Sendable {
        public var id: String
        public var kind: ZoneKind
        public var lat: Double
        public var lon: Double
        public var radiusM: Double
        public var label: String
    }

    public struct AssignmentArea: Equatable, Sendable {
        public var id: String
        public var title: String
        public var status: String
        public var polygon: [BtrxSearcherGeo.LatLon]?
        public var line: [BtrxSearcherGeo.LatLon]?
        public var bbox: BtrxSearcherGeo.BBox
    }

    public struct Corridor: Equatable, Sendable {
        public var id: String
        public var title: String
        public var points: [BtrxSearcherGeo.LatLon]
        public var halfWidthM: Double
        public var bbox: BtrxSearcherGeo.BBox
    }

    public struct Snapshot: Equatable, Sendable {
        public var mapId: String
        public var revision: Int64
        public var builtAtMs: Int64
        public var tracks: [String: SearcherTrack]
        public var icpZones: [IcpZone]
        public var assignments: [AssignmentArea]
        public var corridors: [Corridor]
        public var launchLat: Double?
        public var launchLon: Double?

        public func trackSpeedMps(_ track: SearcherTrack) -> Double {
            guard track.samples.count >= 2 else { return CaltopoSearcherContext.walkSpeedMps }
            let a = track.samples[track.samples.count - 2]
            let b = track.samples[track.samples.count - 1]
            let dt = Double(b.updatedTs - a.updatedTs) / 1000
            guard dt > 0.2 else { return CaltopoSearcherContext.walkSpeedMps }
            let speed = BtrxSearcherGeo.metersBetween(a.lat, a.lon, b.lat, b.lon) / dt
            return speed > 3 ? min(speed, 15) : CaltopoSearcherContext.walkSpeedMps
        }

        public func coneRadiusM(_ track: SearcherTrack, nowMs: Int64) -> Double {
            guard let last = track.last else { return CaltopoSearcherContext.trackBaseM }
            let ageS = max(0, Double(nowMs - last.updatedTs) / 1000)
            return BtrxSearcherGeo.coneRadiusM(ageS: ageS, speedMps: trackSpeedMps(track))
        }
    }

    public static let trackBaseM = 30.0
    public static let walkSpeedMps = 1.2
    public static let trackCapM = 400.0
    public static let trackLiveMaxAgeS = 60
    public static let trackStaleMaxAgeS = 1800
    public static let icpRadiusM = 100.0
    public static let stagingRadiusM = 75.0
    public static let launchRadiusM = 50.0
    public static let assignmentLineHalfWidthM = 50.0
    public static let corridorHalfWidthM = 30.0
    public static let trackSamples = 32
    public static let trackLimit = 256
    public static let trackRetainMs: Int64 = 30 * 60_000
    public static let assignmentLimit = 128
    public static let assignmentVertices = 256
    public static let corridorLimit = 128
    public static let corridorVertices = 512

    private struct TrackBuf {
        var title: String
        var samples: [TrackSample]
        var lastReceivedMs: Int64
    }

    private let lock = NSLock()
    private var mapId = ""
    private var revision: Int64 = 0
    private var tracks: [String: TrackBuf] = [:]
    private var markers: [String: IcpZone] = [:]
    private var shapeZones: [String: IcpZone] = [:]
    private var assignments: [String: AssignmentArea] = [:]
    private var corridors: [String: Corridor] = [:]
    private var folders: [String: String] = [:]
    private var droneFolderTitle = "Drone Tracks"
    private var launchLat: Double?
    private var launchLon: Double?

    public init() {}

    public func setMapId(_ id: String) {
        lock.lock(); defer { lock.unlock() }
        if mapId != id { clearLocked(); mapId = id }
    }

    public func setLaunch(lat: Double?, lon: Double?) {
        lock.lock(); defer { lock.unlock() }
        launchLat = lat; launchLon = lon; revision += 1
    }

    public func clear() {
        lock.lock(); defer { lock.unlock() }
        clearLocked()
    }

    public func ingest(featureJSON: Data, source: String, receivedAtMs: Int64) {
        guard let obj = (try? JSONSerialization.jsonObject(with: featureJSON)) as? [String: Any] else { return }
        lock.lock(); defer { lock.unlock() }
        ingestLocked(obj, source: source, receivedAtMs: receivedAtMs)
        revision += 1
    }

    public func ingest(feature: [String: Any], source: String, receivedAtMs: Int64) {
        lock.lock(); defer { lock.unlock() }
        ingestLocked(feature, source: source, receivedAtMs: receivedAtMs)
        revision += 1
    }

    public func reconcile(featuresByID: [String: Data], receivedAtMs: Int64) {
        lock.lock(); defer { lock.unlock() }
        var keep = Set<String>()
        for (id, data) in featuresByID {
            keep.insert(id)
            if let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
                ingestLocked(obj, source: "full", receivedAtMs: receivedAtMs)
            }
        }
        tracks = tracks.filter { keep.contains($0.key) }
        markers = markers.filter { keep.contains($0.key) }
        shapeZones = shapeZones.filter { keep.contains($0.key) }
        assignments = assignments.filter { keep.contains($0.key) }
        corridors = corridors.filter { keep.contains($0.key) }
        folders = folders.filter { keep.contains($0.key) }
        revision += 1
    }

    public func applyDelta(featuresByID: [String: Data], deletedFeatureIDs: [String], receivedAtMs: Int64, full: Bool) {
        if full {
            reconcile(featuresByID: featuresByID, receivedAtMs: receivedAtMs)
            return
        }
        lock.lock(); defer { lock.unlock() }
        for id in deletedFeatureIDs {
            tracks.removeValue(forKey: id); markers.removeValue(forKey: id); shapeZones.removeValue(forKey: id)
            assignments.removeValue(forKey: id); corridors.removeValue(forKey: id); folders.removeValue(forKey: id)
        }
        for (_, data) in featuresByID {
            if let obj = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
                ingestLocked(obj, source: "delta", receivedAtMs: receivedAtMs)
            }
        }
        revision += 1
    }

    public func snapshot(nowMs: Int64) -> Snapshot {
        lock.lock(); defer { lock.unlock() }
        pruneTracksLocked(nowMs)
        var trackMap: [String: SearcherTrack] = [:]
        for (id, buf) in tracks {
            trackMap[id] = SearcherTrack(trackId: id, title: buf.title, samples: buf.samples, lastReceivedMs: buf.lastReceivedMs)
        }
        var zones = Array(markers.values) + Array(shapeZones.values)
        if let lat = launchLat, let lon = launchLon {
            zones.append(IcpZone(id: "launch", kind: .launch, lat: lat, lon: lon, radiusM: Self.launchRadiusM, label: "Launch"))
        }
        return Snapshot(mapId: mapId, revision: revision, builtAtMs: nowMs, tracks: trackMap, icpZones: zones,
                        assignments: Array(assignments.values), corridors: Array(corridors.values),
                        launchLat: launchLat, launchLon: launchLon)
    }

    private func clearLocked() {
        tracks.removeAll(); markers.removeAll(); shapeZones.removeAll(); assignments.removeAll(); corridors.removeAll(); folders.removeAll()
        launchLat = nil; launchLon = nil
        revision += 1
    }

    private func ingestLocked(_ feature: [String: Any], source: String, receivedAtMs: Int64) {
        guard let id = Self.featureId(feature) else { return }
        if Self.isDelete(feature) || source == "ids-prune" {
            tracks.removeValue(forKey: id); markers.removeValue(forKey: id); shapeZones.removeValue(forKey: id)
            assignments.removeValue(forKey: id); corridors.removeValue(forKey: id); folders.removeValue(forKey: id)
            return
        }
        let props = feature["properties"] as? [String: Any] ?? [:]
        let cls = props["class"] as? String ?? ""
        if cls == "Folder" {
            folders[id] = props["title"] as? String ?? ""
            return
        }
        if isDroneFeature(props) {
            tracks.removeValue(forKey: id); corridors.removeValue(forKey: id)
            return
        }
        switch cls {
        case "AppTrack": ingestTrack(id, props, feature, receivedAtMs)
        case "Marker": ingestMarker(id, props, feature)
        case "Assignment": ingestAssignment(id, props, feature)
        case "Shape": ingestShape(id, props, feature)
        default: break
        }
    }

    private func ingestTrack(_ id: String, _ props: [String: Any], _ feature: [String: Any], _ receivedAtMs: Int64) {
        guard let coord = Self.lastCoordinate(feature["geometry"] as? [String: Any]) else { return }
        let ts = Self.updatedTs(coord, props, receivedAtMs)
        let sample = TrackSample(trackId: id, lat: coord.lat, lon: coord.lon, updatedTs: ts)
        var buf = tracks[id] ?? TrackBuf(title: props["title"] as? String ?? id, samples: [], lastReceivedMs: receivedAtMs)
        buf.lastReceivedMs = receivedAtMs
        if let last = buf.samples.last {
            if ts > last.updatedTs { buf.samples.append(sample) }
            else if ts == last.updatedTs && (sample.lat != last.lat || sample.lon != last.lon) {
                buf.samples[buf.samples.count - 1] = sample
            }
        } else {
            buf.samples.append(sample)
        }
        if buf.samples.count > Self.trackSamples { buf.samples.removeFirst(buf.samples.count - Self.trackSamples) }
        tracks[id] = buf
        pruneTracksLocked(receivedAtMs)
        trimTrackLimitLocked()
    }

    private func ingestMarker(_ id: String, _ props: [String: Any], _ feature: [String: Any]) {
        if Self.isR2cMarker(props) { markers.removeValue(forKey: id); return }
        guard let geom = feature["geometry"] as? [String: Any], (geom["type"] as? String) == "Point",
              let coord = Self.point(geom["coordinates"]) else { return }
        guard let kind = Self.markerKind(props) else { markers.removeValue(forKey: id); return }
        let radius = kind == .icp ? Self.icpRadiusM : Self.stagingRadiusM
        markers[id] = IcpZone(id: id, kind: kind, lat: coord.lat, lon: coord.lon, radiusM: radius, label: props["title"] as? String ?? id)
    }

    private func ingestAssignment(_ id: String, _ props: [String: Any], _ feature: [String: Any]) {
        let status = ((props["status"] as? String) ?? "").uppercased()
        guard status == "INPROGRESS" || status == "PREPARING" else { assignments.removeValue(forKey: id); return }
        guard let geom = feature["geometry"] as? [String: Any] else { return }
        let type = geom["type"] as? String ?? ""
        let title = props["title"] as? String ?? id
        if type == "Polygon" || type == "MultiPolygon", let ring = Self.outerRing(geom) {
            let simple = BtrxSearcherGeo.simplify(ring, maxVertices: Self.assignmentVertices)
            guard let box = BtrxSearcherGeo.bboxOf(simple) else { return }
            assignments[id] = AssignmentArea(id: id, title: title, status: status, polygon: simple, line: nil, bbox: box)
        } else if type == "LineString" || type == "MultiLineString", let line = Self.linePoints(geom) {
            let simple = BtrxSearcherGeo.simplify(line, maxVertices: Self.assignmentVertices)
            guard let box = BtrxSearcherGeo.bboxOf(simple)?.padded(Self.assignmentLineHalfWidthM, atLat: simple[0].lat) else { return }
            assignments[id] = AssignmentArea(id: id, title: title, status: status, polygon: nil, line: simple, bbox: box)
        } else {
            assignments.removeValue(forKey: id)
        }
        trimAssignmentsLocked()
    }

    private func ingestShape(_ id: String, _ props: [String: Any], _ feature: [String: Any]) {
        guard let geom = feature["geometry"] as? [String: Any] else { return }
        let type = geom["type"] as? String ?? ""
        let title = props["title"] as? String ?? ""
        let folderTitle = folders[props["folderId"] as? String ?? ""] ?? ""
        let kind = Self.zoneKindFromText("\(title) \(folderTitle) \(props["marker-symbol"] as? String ?? "")")
        if (type == "Polygon" || type == "MultiPolygon"), let kind, let ring = Self.outerRing(geom),
           let center = BtrxSearcherGeo.centroid(ring) {
            let radius = min(250, max(Self.icpRadiusM, BtrxSearcherGeo.boundingRadiusM(center: center, points: ring)))
            shapeZones[id] = IcpZone(id: id, kind: kind, lat: center.lat, lon: center.lon, radiusM: radius, label: title.isEmpty ? id : title)
            corridors.removeValue(forKey: id)
            return
        }
        shapeZones.removeValue(forKey: id)
        guard type == "LineString" || type == "MultiLineString" else { corridors.removeValue(forKey: id); return }
        if Self.isArchivedCorridor(props, folderTitle) { corridors.removeValue(forKey: id); return }
        guard Self.corridorTitle("\(title) \(folderTitle)"), let line = Self.linePoints(geom) else {
            corridors.removeValue(forKey: id); return
        }
        let simple = BtrxSearcherGeo.simplify(line, maxVertices: Self.corridorVertices)
        guard let box = BtrxSearcherGeo.bboxOf(simple)?.padded(Self.corridorHalfWidthM, atLat: simple[0].lat) else { return }
        corridors[id] = Corridor(id: id, title: title.isEmpty ? id : title, points: simple, halfWidthM: Self.corridorHalfWidthM, bbox: box)
        trimCorridorsLocked()
    }

    private func pruneTracksLocked(_ nowMs: Int64) {
        let cutoff = nowMs - Self.trackRetainMs
        for (id, var buf) in tracks {
            while let first = buf.samples.first, first.updatedTs < cutoff { buf.samples.removeFirst() }
            if buf.samples.isEmpty || buf.lastReceivedMs < cutoff { tracks.removeValue(forKey: id) }
            else { tracks[id] = buf }
        }
    }

    private func trimTrackLimitLocked() {
        guard tracks.count > Self.trackLimit else { return }
        let ordered = tracks.sorted { ($0.value.samples.last?.updatedTs ?? 0) < ($1.value.samples.last?.updatedTs ?? 0) }
        for i in 0..<(tracks.count - Self.trackLimit) { tracks.removeValue(forKey: ordered[i].key) }
    }

    private func trimAssignmentsLocked() {
        guard assignments.count > Self.assignmentLimit else { return }
        for key in assignments.keys.prefix(assignments.count - Self.assignmentLimit) { assignments.removeValue(forKey: key) }
    }

    private func trimCorridorsLocked() {
        guard corridors.count > Self.corridorLimit else { return }
        for key in corridors.keys.prefix(corridors.count - Self.corridorLimit) { corridors.removeValue(forKey: key) }
    }

    private func isDroneFeature(_ props: [String: Any]) -> Bool {
        if props["r2c_prop"] != nil && !(props["r2c_prop"] is NSNull) { return true }
        let folderId = props["folderId"] as? String ?? ""
        let folderTitle = folders[folderId] ?? ""
        return folderTitle.caseInsensitiveCompare(droneFolderTitle) == .orderedSame
    }

    public static func isDelete(_ feature: [String: Any]) -> Bool {
        if bool(feature["deleted"]) { return true }
        guard let props = feature["properties"] as? [String: Any] else {
            return feature["id"] != nil && feature["geometry"] == nil
        }
        if bool(props["deleted"]) { return true }
        let action = (props["action"] as? String ?? "").lowercased()
        return action == "delete" || action == "removed"
    }

    public static func featureId(_ feature: [String: Any]) -> String? {
        if let id = feature["id"] as? String, !id.isEmpty { return id }
        if let id = (feature["properties"] as? [String: Any])?["id"] as? String, !id.isEmpty { return id }
        return nil
    }

    public static func tokens(_ text: String) -> [String] {
        text.lowercased().split { !$0.isLetter && !$0.isNumber }.map(String.init).filter { !$0.isEmpty }
    }

    public static func markerKind(_ props: [String: Any]) -> ZoneKind? {
        let title = props["title"] as? String ?? ""
        let symbol = props["marker-symbol"] as? String ?? ""
        if let kind = zoneKindFromText("\(title) \(symbol)") { return kind }
        let joined = tokens("\(title) \(symbol)").joined(separator: " ")
        if ["icp", "command", "staging", "helispot", "parking"].contains(where: { joined.contains($0) }) {
            return joined.contains("icp") || joined.contains("command") ? .icp : .staging
        }
        return nil
    }

    public static func zoneKindFromText(_ text: String) -> ZoneKind? {
        let lower = text.lowercased()
        let toks = Set(tokens(text))
        let icp = ["icp", "command", "command post", "incident command", "base camp", "basecamp"]
        let staging = ["staging", "stage area", "helispot", "helibase", "lz", "landing zone", "launch", "parking"]
        if icp.contains(where: { $0.contains(" ") ? lower.contains($0) : toks.contains($0) }) { return .icp }
        if staging.contains(where: { $0.contains(" ") ? lower.contains($0) : toks.contains($0) }) { return .staging }
        return nil
    }

    public static func corridorTitle(_ text: String) -> Bool {
        let lower = text.lowercased()
        let toks = Set(tokens(text))
        let words = ["road", "rd", "trail", "route", "corridor", "highway", "hwy", "drive", "access", "fire road", "path"]
        return words.contains { $0.contains(" ") ? lower.contains($0) : toks.contains($0) }
    }

    struct Coord { var lat: Double; var lon: Double; var ts: Int64? }

    public static func lastCoordinate(_ geometry: [String: Any]?) -> (lat: Double, lon: Double, ts: Int64?)? {
        guard let geometry, let type = geometry["type"] as? String else { return nil }
        let c: Coord?
        switch type {
        case "Point": c = point(geometry["coordinates"])
        case "LineString": c = lastOfLine(geometry["coordinates"])
        case "MultiLineString":
            let lines = geometry["coordinates"] as? [Any] ?? []
            c = lastOfLine(lines.last)
        default: c = nil
        }
        return c.map { ($0.lat, $0.lon, $0.ts) }
    }

    static func updatedTs(_ coord: Coord, _ props: [String: Any], _ receivedAtMs: Int64) -> Int64 {
        let chosen: Int64
        if let ts = coord.ts, plausibleEpochMs(ts) { chosen = ts }
        else { chosen = propertyUpdated(props) ?? receivedAtMs }
        return chosen > receivedAtMs + 60_000 ? receivedAtMs : chosen
    }

    private static func lastCoordinate(_ geometry: [String: Any]?) -> Coord? {
        guard let geometry else { return nil }
        switch geometry["type"] as? String ?? "" {
        case "Point": return point(geometry["coordinates"])
        case "LineString": return lastOfLine(geometry["coordinates"])
        case "MultiLineString":
            guard let lines = geometry["coordinates"] as? [Any], let last = lines.last else { return nil }
            return lastOfLine(last)
        default: return nil
        }
    }

    private static func plausibleEpochMs(_ v: Int64) -> Bool { v > 1_000_000_000_000 && v < 10_000_000_000_000 }

    private static func propertyUpdated(_ props: [String: Any]) -> Int64? {
        let raw = props["updated"]
        let n: Int64?
        if let v = raw as? Int64 { n = v }
        else if let v = raw as? Int { n = Int64(v) }
        else if let v = raw as? Double { n = Int64(v) }
        else if let v = raw as? String { n = Int64(v) }
        else { n = nil }
        guard let n, plausibleEpochMs(n) else { return nil }
        return n
    }

    private static func point(_ any: Any?) -> Coord? {
        let arr: [Any]
        if let a = any as? [Any] { arr = a }
        else { return nil }
        guard arr.count >= 2, let lon = double(arr[0]), let lat = double(arr[1]) else { return nil }
        let ts = arr.count >= 4 ? int64(arr[3]) : nil
        return Coord(lat: lat, lon: lon, ts: ts)
    }

    private static func lastOfLine(_ any: Any?) -> Coord? {
        guard let arr = any as? [Any], let last = arr.last else { return nil }
        return point(last)
    }

    private static func linePoints(_ geom: [String: Any]) -> [BtrxSearcherGeo.LatLon]? {
        let type = geom["type"] as? String ?? ""
        var out: [BtrxSearcherGeo.LatLon] = []
        if type == "LineString", let coords = geom["coordinates"] as? [Any] {
            for c in coords { if let p = point(c) { out.append(.init(lat: p.lat, lon: p.lon)) } }
        } else if let lines = geom["coordinates"] as? [Any] {
            for line in lines {
                guard let pts = line as? [Any] else { continue }
                for c in pts { if let p = point(c) { out.append(.init(lat: p.lat, lon: p.lon)) } }
            }
        }
        return out.count >= 2 ? out : nil
    }

    private static func outerRing(_ geom: [String: Any]) -> [BtrxSearcherGeo.LatLon]? {
        guard let coords = geom["coordinates"] as? [Any] else { return nil }
        let ringAny: Any?
        if (geom["type"] as? String) == "Polygon" { ringAny = coords.first }
        else { ringAny = (coords.first as? [Any])?.first }
        guard let ring = ringAny as? [Any] else { return nil }
        var out: [BtrxSearcherGeo.LatLon] = []
        for c in ring { if let p = point(c) { out.append(.init(lat: p.lat, lon: p.lon)) } }
        return out.count >= 3 ? out : nil
    }

    private static func isR2cMarker(_ props: [String: Any]) -> Bool {
        if props["r2c-guid"] != nil && !(props["r2c-guid"] is NSNull) { return true }
        if props["r2c_prop"] != nil && !(props["r2c_prop"] is NSNull) { return true }
        return (props["marker-symbol"] as? String) == "Drone"
    }

    private static func isArchivedCorridor(_ props: [String: Any], _ folderTitle: String) -> Bool {
        if props["r2c_prop"] != nil && !(props["r2c_prop"] is NSNull) { return true }
        if folderTitle.caseInsensitiveCompare("Drone Tracks") == .orderedSame { return true }
        return (props["description"] as? String ?? "").contains("/v/")
    }

    private static func bool(_ any: Any?) -> Bool {
        if let b = any as? Bool { return b }
        if let n = any as? NSNumber { return n.boolValue }
        return false
    }

    private static func double(_ any: Any?) -> Double? {
        if let d = any as? Double { return d }
        if let n = any as? NSNumber { return n.doubleValue }
        if let i = any as? Int { return Double(i) }
        return nil
    }

    private static func int64(_ any: Any?) -> Int64? {
        if let i = any as? Int64 { return i }
        if let i = any as? Int { return Int64(i) }
        if let d = any as? Double { return Int64(d) }
        if let n = any as? NSNumber { return n.int64Value }
        if let s = any as? String { return Int64(s) }
        return nil
    }
}
