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

    var settings: MapCoverageSettings { controller.settings }
    var toggleEnabled: Bool { controller.toggleEnabled }
    var unavailableReason: String? { controller.toggleUnavailableReason }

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
        do { try controller.openIncident(id, directory: directory) } catch {
            AppleLog.warning("MapCoverage", "coverage file could not be loaded")
        }
        lastReceivedAt.removeAll()
        dirty = false
        refreshStatus()
        revision &+= 1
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

    func setTargetPreset(_ preset: MapCoverageTargetPreset) {
        controller.setTargetPreset(preset)
        revision &+= 1
    }

    func setCustomTarget(_ mode: CoverageSensorMode, pxPerFoot: Double) {
        controller.setCustomTarget(mode: mode, pxPerFoot: pxPerFoot)
        revision &+= 1
    }

    func reset() {
        do { try controller.reset(directory: directory) } catch {
            AppleLog.warning("MapCoverage", "coverage reset could not be saved")
        }
        dirty = false
        revision &+= 1
    }

    func saveIfDirty() {
        guard dirty else { return }
        do { try controller.save(directory: directory); dirty = false } catch {
            AppleLog.warning("MapCoverage", "coverage file could not be saved")
        }
    }

    func archiveNow() throws -> MapCoverageArchiveEntry {
        let entry = try controller.archive(directory: directory)
        let kb = (entry.geoTiffBytes + 1023) / 1024
        archiveSummary = "Archived \(entry.droneDesignator) (\(entry.cellCount) cells, \(kb) KB GeoTIFF)"
        revision &+= 1
        objectWillChange.send()
        return entry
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
        MapCoveragePublisher.sheetTitle(deviceName: AppleDeviceIdentity.displayName, mode: mode)
    }

    /// Selects the Visual or IR coverage shown and acted on.
    func selectMode(_ mode: CoverageSensorMode) {
        controller.selectMode(mode)
        revision &+= 1
        objectWillChange.send()
    }

    /// Archive mode, resolving legacy archives without sensorMode from their grid.
    func archiveMode(_ entry: MapCoverageArchiveEntry) -> CoverageSensorMode {
        MapCoverageArchiveStore.sensorMode(of: entry, cluesDirectory: directory)
    }

    func archiveLabel(_ entry: MapCoverageArchiveEntry) -> String {
        MapCoverageArchiveLabel.format(entry, mode: archiveMode(entry))
    }

    func archiveCount(for mode: CoverageSensorMode) -> Int {
        controller.listArchives(directory: directory).filter { archiveMode($0) == mode }.count
    }

    private func mapSheets(_ client: CaltopoLiveClient) async -> [MapCoveragePublisher.MapSheet] {
        guard let snap = try? await client.fetchMapArtifacts(refresh: true) else { return [] }
        return snap.mapSheets.map { MapCoveragePublisher.MapSheet(id: $0.id, title: $0.title) }
    }

    private func storedSheetID(mapID: String, mode: CoverageSensorMode) -> String? {
        controller.listArchives(directory: directory)
            .first { !($0.publishedSheetID ?? "").isEmpty && $0.publishedMapID == mapID && archiveMode($0) == mode }?.publishedSheetID
    }

    /// The other mode's deterministic id, which must never be matched, replaced or removed by this mode.
    private func otherModeSheetID(mapID: String, mode: CoverageSensorMode) -> String {
        MapCoveragePublisher.deterministicSheetID(deviceID: coverageDeviceID(), mapID: mapID, mode: mode == .ir ? .visual : .ir)
    }

    /// Candidate ids of this device's coverage sheet for `mode`, best first, plus whether a sheet was matched on the map.
    private func sheetTarget(_ client: CaltopoLiveClient, mapID: String, mode: CoverageSensorMode) async -> (target: String, matched: Bool, candidates: [String]) {
        let det = MapCoveragePublisher.deterministicSheetID(deviceID: coverageDeviceID(), mapID: mapID, mode: mode)
        let other = otherModeSheetID(mapID: mapID, mode: mode)
        let stored = storedSheetID(mapID: mapID, mode: mode).flatMap { $0.caseInsensitiveCompare(other) == .orderedSame ? nil : $0 }
        let sheets = await mapSheets(client).filter { $0.id.caseInsensitiveCompare(other) != .orderedSame }
        let matched = MapCoveragePublisher.matchExistingSheet(sheets, deterministicID: det, storedID: stored, title: coverageSheetTitle(mode))
        var candidates = [matched, stored, det].compactMap { $0 }
        candidates = candidates.reduce(into: []) { if !$0.contains($1) { $0.append($1) } }
        return (matched ?? det, matched != nil, candidates)
    }

    private func makeClient(_ settings: AppleCaltopoSettings) -> (CaltopoLiveClient, String)? {
        guard let live = settings.configuration.liveConfiguration, let c = try? CaltopoLiveClient(configuration: live) else { return nil }
        return (c, live.mapID)
    }

    /// Saves current coverage, then uploads its GeoTIFF to CalTopo and attaches/updates this device's
    /// single coverage Map Sheet. All status updates run in order on the main actor.
    func publishNow(settings: AppleCaltopoSettings, trackFolderName: String) async {
        publishBusy = true
        defer { publishBusy = false }
        _ = await publishMode(controller.selectedMode, settings: settings, trackFolderName: trackFolderName, label: nil)
    }

    /// True when both Visual and IR have current cells or a saved archive.
    func bothModesAvailable() -> Bool {
        controller.bothModesPublishable(directory: directory)
    }

    /// Publishes Visual then IR sequentially, each to its own sheet, ending with a status naming successes and failures.
    func publishBothNow(settings: AppleCaltopoSettings, trackFolderName: String) async {
        publishBusy = true
        defer { publishBusy = false }
        var failures: [CoverageSensorMode: String?] = [:]
        for mode in [CoverageSensorMode.visual, CoverageSensorMode.ir] {
            publishStatus = "Publishing \(mode.displayName) to CalTopo…"
            let r = await publishMode(mode, settings: settings, trackFolderName: trackFolderName,
                                      label: "Publishing \(mode.displayName) to CalTopo")
            failures[mode] = r.ok ? nil : r.message
        }
        publishStatus = MapCoveragePublisher.publishBothSummary(failures)
        objectWillChange.send()
    }

    /// Publishes one mode. Returns success and the final status message.
    private func publishMode(_ mode: CoverageSensorMode, settings: AppleCaltopoSettings, trackFolderName: String,
                             label: String?) async -> (ok: Bool, message: String) {
        let prefix = label.map { "\($0): " } ?? ""
        publishStatus = label.map { "\($0)…" } ?? "Saving coverage…"
        let req: MapCoveragePublishRequest
        do {
            req = try controller.preparePublish(directory: directory, mode: mode)
        } catch {
            let msg = (error as? MapCoveragePublishError) == .noCoverage
                ? "No coverage cells to publish."
                : "Publish failed while saving coverage: \(error.localizedDescription)"
            publishStatus = msg
            AppleLog.warning("MapCoveragePublish", "publish failed while saving coverage")
            return (false, msg)
        }
        guard let live = settings.configuration.liveConfiguration else {
            let msg = "Publish failed: no CalTopo map is connected. Coverage is saved locally."
            publishStatus = msg
            AppleLog.warning("MapCoveragePublish", "publish aborted: no map connected")
            return (false, msg)
        }
        let client: CaltopoLiveClient
        do { client = try CaltopoLiveClient(configuration: live) } catch {
            let msg = "Publish failed: CalTopo connection settings are incomplete. Coverage is saved locally."
            publishStatus = msg
            return (false, msg)
        }
        let entry = controller.listArchives(directory: directory).first { $0.archiveId == req.archiveId } ?? controller.lastArchiveEntry
        let folderID = await client.coverageArchiveFolderID(trackFolderName: trackFolderName, flightStartMs: entry?.startTimeMs ?? 0)
        let title = coverageSheetTitle(mode)
        let target = await sheetTarget(client, mapID: live.mapID, mode: mode)
        AppleLog.info("MapCoveragePublish", "publish start archive=\(req.archiveId) bytes=\(req.byteCount) folder=\(folderID != nil ? "archive" : "none")")
        // Progress hops to the main actor in order through one stream; the publish result never waits on it.
        let (stream, continuation) = AsyncStream<String>.makeStream()
        let progressTask = Task { @MainActor [weak self] in
            for await text in stream { self?.applyProgress(prefix + text) }
        }
        let outcome = await MapCoveragePublisher.publish(
            mapID: live.mapID,
            geoTiffURL: req.geoTiffURL,
            title: title,
            folderID: folderID,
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
                _ = try? controller.markPublished(directory: directory, entry: entry, sheetID: sheetID, mapID: live.mapID)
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
            controller.clearPublished(directory: directory, mode: mode)
            publishStatus = "Removed from CalTopo: \(title)"
            AppleLog.info("MapCoveragePublish", "remove ok")
        case .notFound:
            controller.clearPublished(directory: directory, mode: mode)
            publishStatus = "No \(mode.displayName) coverage sheet for this device was found on the CalTopo map."
            AppleLog.info("MapCoveragePublish", "remove: sheet not found")
        case let .failed(code, message):
            publishStatus = "Remove failed" + (code > 0 ? " (HTTP \(code))" : "") + ": \(message)"
            AppleLog.warning("MapCoveragePublish", "remove failed http=\(code)")
        }
        objectWillChange.send()
    }

    func listArchives() -> [MapCoverageArchiveEntry] {
        controller.listArchives(directory: directory)
    }

    func restore(_ entry: MapCoverageArchiveEntry) throws {
        guard try controller.restoreArchive(entry, directory: directory) else {
            throw MapCoverageArchiveError.missingGeoTiff
        }
        dirty = false
        revision &+= 1
        archiveSummary = "Restored \(archiveLabel(entry))."
        objectWillChange.send()
    }

    func archiveCount() -> Int {
        controller.listArchives(directory: directory).count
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
    var trackFolderName: String = "Drone Tracks"
    @State private var publishing = false
    @State private var publishResult: String?
    @State private var confirmReset = false
    @State private var pitchText = ""
    @State private var actionMessage: String?
    @State private var saveMessage: String?
    @State private var exportedURL: URL?
    @State private var showRestore = false
    @State private var pendingRestore: MapCoverageArchiveEntry?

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
            Section("Save & Publish") {
                let cells = runtime.controller.grid.count
                let archived = runtime.archiveCount(for: runtime.controller.selectedMode)
                Text(archiveStatusText(cells: cells, archived: archived, unarchived: runtime.controller.hasUnarchivedChanges))
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                Button("Save Coverage") {
                    do {
                        let e = try runtime.archiveNow()
                        let kb = (e.geoTiffBytes + 1023) / 1024
                        saveMessage = "Saved \(e.droneDesignator) (\(e.cellCount) cells, \(kb) KB GeoTIFF)."
                        actionMessage = nil
                    } catch {
                        saveMessage = "Save failed: \(error.localizedDescription)"
                        actionMessage = nil
                    }
                }
                .disabled(cells == 0)
                if let msg = saveMessage {
                    Text(msg)
                        .font(.callout.weight(.semibold))
                        .foregroundStyle(msg.hasPrefix("Save failed") ? Color.red : Color.primary)
                        .accessibilityIdentifier("coverageSaveResult")
                }
                Button("Export GeoTIFF…") {
                    do {
                        let req = try runtime.preparePublishNow()
                        exportedURL = req.geoTiffURL
                        let kb = (req.byteCount + 1023) / 1024
                        actionMessage = "GeoTIFF ready (\(kb) KB, EPSG:3857). Use Share below to export."
                    } catch {
                        actionMessage = "Export failed: \(error.localizedDescription)"
                    }
                }
                .disabled(cells == 0)
                HStack {
                    Button("Publish \(runtime.controller.selectedMode.displayName) to CalTopo") {
                        publishing = true
                        actionMessage = nil
                        publishResult = nil
                        Task {
                            await runtime.publishNow(settings: caltopoSettings, trackFolderName: trackFolderName)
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
                                await runtime.publishBothNow(settings: caltopoSettings, trackFolderName: trackFolderName)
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
                Button("Restore Coverage…") {
                    pendingRestore = nil
                    showRestore = true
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
            Section {
                Button("Reset coverage…", role: .destructive) { confirmReset = true }
            }
        }
        .navigationTitle("Coverage")
        .onAppear { pitchText = Self.format(runtime.settings.pitchGateDegrees) }
        .alert(resetNeedsWarning ? "Coverage not saved"
                            : "Reset \(runtime.controller.selectedMode.displayName) coverage for this incident?",
                            isPresented: $confirmReset) {
            if resetNeedsWarning {
                Button("Save & Reset") {
                    do {
                        let e = try runtime.archiveNow()
                        runtime.reset()
                        actionMessage = "Saved \(e.droneDesignator) and reset coverage."
                    } catch {
                        actionMessage = "Save failed: \(error.localizedDescription). Coverage was not reset."
                    }
                }
                Button("Discard & Reset", role: .destructive) {
                    runtime.reset()
                    actionMessage = "Coverage reset without saving."
                }
            } else {
                Button("Reset", role: .destructive) { runtime.reset() }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(resetNeedsWarning
                 ? "The current \(runtime.controller.selectedMode.displayName) coverage for this incident has not been saved yet. Reset deletes it from the map."
                 : "All recorded \(runtime.controller.selectedMode.displayName) coverage for this incident is deleted. Saved coverage can still be restored.")
        }
        .sheet(isPresented: $showRestore) {
            NavigationStack {
                // Read the archive list when the sheet is shown, not from a snapshot taken by the
                // button: a presented sheet can render with the state captured before the button
                // action's assignment, which showed "No saved coverage" while archives existed.
                let entries = runtime.listArchives()
                List {
                    if let pending = pendingRestore {
                        Section {
                            Text("The current \(runtime.archiveMode(pending).displayName) coverage has not been saved yet. Restoring \(runtime.archiveLabel(pending)) replaces it.")
                            Button("Save & Restore") {
                                do {
                                    runtime.selectMode(runtime.archiveMode(pending))
                                    _ = try runtime.archiveNow()
                                    doRestore(pending)
                                } catch {
                                    actionMessage = "Save failed: \(error.localizedDescription). Coverage was not replaced."
                                }
                                pendingRestore = nil
                                showRestore = false
                            }
                            Button("Replace", role: .destructive) {
                                doRestore(pending)
                                pendingRestore = nil
                                showRestore = false
                            }
                            Button("Cancel", role: .cancel) { pendingRestore = nil }
                        }
                    } else if entries.isEmpty {
                        Text("No saved coverage for this incident.").foregroundStyle(.secondary)
                    } else {
                        ForEach(entries) { entry in
                            Button(runtime.archiveLabel(entry)) {
                                if restoreNeedsWarning(entry) {
                                    pendingRestore = entry
                                } else {
                                    doRestore(entry)
                                    showRestore = false
                                }
                            }
                        }
                    }
                }
                .navigationTitle("Restore coverage")
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Close") { showRestore = false }
                    }
                }
            }
        }
    }

    private var resetNeedsWarning: Bool {
        runtime.controller.hasUnarchivedChanges && runtime.controller.grid.count > 0
    }

    /// Restore replaces the archive's own mode, so warn only when that mode has unsaved coverage.
    private func restoreNeedsWarning(_ entry: MapCoverageArchiveEntry) -> Bool {
        let m = runtime.archiveMode(entry)
        return runtime.controller.hasUnarchivedChanges(for: m) && runtime.controller.cellCount(for: m) > 0
    }

    private func doRestore(_ entry: MapCoverageArchiveEntry) {
        do {
            try runtime.restore(entry)
            actionMessage = "Restored \(runtime.archiveLabel(entry))."
        } catch {
            actionMessage = "Restore failed: \(error.localizedDescription)"
        }
    }

    private func commitPitch() {
        if let v = Double(pitchText.trimmingCharacters(in: .whitespaces)) { runtime.setPitchGate(v) }
        pitchText = Self.format(runtime.settings.pitchGateDegrees)
    }

    private func archiveStatusText(cells: Int, archived: Int, unarchived: Bool) -> String {
        if cells == 0 && archived == 0 { return "No coverage recorded yet." }
        if cells == 0 { return "No active coverage (\(archived) archived)." }
        let state = unarchived ? "unarchived" : "archived"
        let suffix = archived > 0 ? " • \(archived) archived" : ""
        return "Active: \(cells) cells (\(state))\(suffix)"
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
