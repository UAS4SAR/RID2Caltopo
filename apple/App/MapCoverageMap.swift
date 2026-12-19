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
                sensor: .wide, sensorPackage: "DJI-SEI", hasSEI: true,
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

    /// Cells to draw, with shading colours. Empty when the toggle is off.
    func displayCells() -> [(MKPolygon, UIColor)] {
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
            return (MKPolygon(coordinates: &corners, count: 4), UIColor(red: c.r, green: c.g, blue: c.b, alpha: c.a))
        }
    }
}

/// Coverage as one MapKit overlay so it can sit below the BTRX overlay.
final class MapCoverageOverlay: NSObject, MKOverlay {
    var coordinate: CLLocationCoordinate2D { CLLocationCoordinate2D(latitude: 0, longitude: 0) }
    var boundingMapRect: MKMapRect { .world }
}

final class MapCoverageOverlayRenderer: MKOverlayRenderer {
    var cells: [(MKPolygon, UIColor)] = []

    override func draw(_ mapRect: MKMapRect, zoomScale: MKZoomScale, in context: CGContext) {
        for (polygon, color) in cells {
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
        }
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
    @State private var confirmReset = false
    @State private var pitchText = ""

    var body: some View {
        Form {
            Section {
                Toggle("Coverage", isOn: Binding(get: { runtime.settings.enabled && runtime.seiAvailable }, set: { runtime.setEnabled($0) }))
                    .disabled(!runtime.toggleEnabled && !runtime.settings.enabled)
                if !runtime.seiAvailable {
                    Text("Coverage needs SEI telemetry from the drone's video stream.").font(.footnote).foregroundStyle(.secondary)
                } else if runtime.settings.enabled {
                    Text("Status: \(runtime.status ?? "Waiting for drone telemetry")")
                } else {
                    Text("Coverage is off.").foregroundStyle(.secondary)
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
                Button("Reset coverage…", role: .destructive) { confirmReset = true }
            }
        }
        .navigationTitle("Coverage")
        .onAppear { pitchText = Self.format(runtime.settings.pitchGateDegrees) }
        .confirmationDialog("Reset coverage for this incident?", isPresented: $confirmReset, titleVisibility: .visible) {
            Button("Reset", role: .destructive) { runtime.reset() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("All recorded coverage for this incident is deleted.")
        }
    }

    private func commitPitch() {
        if let v = Double(pitchText.trimmingCharacters(in: .whitespaces)) { runtime.setPitchGate(v) }
        pitchText = Self.format(runtime.settings.pitchGateDegrees)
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
