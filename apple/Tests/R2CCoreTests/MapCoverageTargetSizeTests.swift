import XCTest
@testable import R2CCore

final class MapCoverageTargetSizeTests: XCTestCase {
    private func memoryStore() -> MemoryCoverageSettingsStore {
        let store = MemoryCoverageSettingsStore()
        store.s = MapCoverageSettings(enabled: true)
        store.explicit = true
        return store
    }

    private func defaults() -> UserDefaults {
        let name = "covtarget-\(UUID().uuidString)"
        let d = UserDefaults(suiteName: name)!
        d.removePersistentDomain(forName: name)
        return d
    }

    private func detected(_ w: Double, _ h: Double, _ f: Double) -> MapCoverageSensor {
        let hfov = 2 * atan(w / (2 * f)) * 180 / .pi
        let vfov = 2 * atan(h / (2 * f)) * 180 / .pi
        return MapCoverageSensorDetect.detect(horizontalFovDegrees: hfov, verticalFovDegrees: vfov)
    }

    private func sample(lat: Double, t: Int64, sensor: MapCoverageSensor) -> MapCoverageSample {
        MapCoverageSample(latitude: lat, longitude: -121.0, aglMeters: 60, headingDegrees: 0, pitchDegrees: -45,
                          horizontalFovDegrees: 70, verticalFovDegrees: 40, imageWidthPixels: 1920, sensor: sensor,
                          sensorPackage: "DJI-SEI", hasSEI: true, pilot: "KJT", drone: "M4TD", timeMs: t)
    }

    func testDefaultIsPersonSoExistingBehaviorIsUnchanged() {
        let s = MapCoverageSettings()
        XCTAssertEqual(s.targetPresetEnum, .person)
        XCTAssertEqual(s.requiredPixelsPerFoot, 10)
        XCTAssertEqual(s.requiredIRPixelsPerFoot, 5)
    }

    func testPresetsSetSeparateVisualAndIRThresholds() {
        let c = MapCoverageController(prefs: memoryStore())
        c.setTargetPreset(.backpack)
        XCTAssertEqual(c.settings.targetPreset, "backpack")
        XCTAssertEqual(c.settings.requiredPixelsPerFoot, 15)
        XCTAssertEqual(c.settings.requiredIRPixelsPerFoot, 8)
        c.setTargetPreset(.cellphone)
        XCTAssertEqual(c.settings.requiredPixelsPerFoot, 40)
        XCTAssertEqual(c.settings.requiredIRPixelsPerFoot, 20)
        c.setTargetPreset(.person)
        XCTAssertEqual(c.settings.requiredPixelsPerFoot, 10)
        XCTAssertEqual(c.settings.requiredIRPixelsPerFoot, 5)
    }

    func testCustomAppliesOnlyToChosenModeAndRejectsNonPositive() {
        let c = MapCoverageController(prefs: memoryStore())
        c.setTargetPreset(.backpack)
        c.setCustomTarget(mode: .visual, pxPerFoot: 12)
        XCTAssertEqual(c.settings.targetPresetEnum, .custom)
        XCTAssertEqual(c.settings.requiredPixelsPerFoot, 12)
        XCTAssertEqual(c.settings.requiredIRPixelsPerFoot, 8)
        c.setCustomTarget(mode: .ir, pxPerFoot: MapCoverageTargetUnits.toPxPerFoot(20, imperial: false))
        XCTAssertEqual(c.settings.requiredIRPixelsPerFoot, 20 / 3.28084, accuracy: 1e-9)
        XCTAssertEqual(c.settings.requiredPixelsPerFoot, 12)
        c.setCustomTarget(mode: .ir, pxPerFoot: 0)
        c.setCustomTarget(mode: .ir, pxPerFoot: -3)
        c.setCustomTarget(mode: .ir, pxPerFoot: .nan)
        XCTAssertEqual(c.settings.requiredIRPixelsPerFoot, 20 / 3.28084, accuracy: 1e-9)
        c.setTargetPreset(.cellphone)
        c.setTargetPreset(.custom)
        XCTAssertEqual(c.settings.requiredPixelsPerFoot, 40)
        XCTAssertEqual(c.settings.requiredIRPixelsPerFoot, 20)
    }

    func testPreferredUnitsDisplayAndInput() {
        XCTAssertEqual(MapCoverageTargetUnits.displayText(10, imperial: true), "10 px/ft")
        XCTAssertEqual(MapCoverageTargetUnits.displayText(10, imperial: false), "33 px/m")
        XCTAssertEqual(MapCoverageTargetUnits.displayText(5, imperial: false), "16 px/m")
        XCTAssertEqual(MapCoverageTargetUnits.displayText(15, imperial: false), "49 px/m")
        XCTAssertEqual(MapCoverageTargetUnits.displayText(8, imperial: false), "26 px/m")
        XCTAssertEqual(MapCoverageTargetUnits.displayText(40, imperial: false), "131 px/m")
        XCTAssertEqual(MapCoverageTargetUnits.displayText(20, imperial: false), "66 px/m")
        XCTAssertEqual(MapCoverageTargetUnits.toPxPerFoot(12, imperial: true), 12)
        XCTAssertEqual(MapCoverageTargetUnits.display(MapCoverageTargetUnits.toPxPerFoot(12, imperial: false), imperial: false), 12)
    }

    func testPresetAndCustomValuesPersistInUserDefaults() {
        let d = defaults()
        XCTAssertEqual(UserDefaultsCoverageSettingsStore(defaults: d).load().targetPresetEnum, .person)
        let c = MapCoverageController(prefs: UserDefaultsCoverageSettingsStore(defaults: d))
        c.setTargetPreset(.cellphone)
        var reloaded = UserDefaultsCoverageSettingsStore(defaults: d).load()
        XCTAssertEqual(reloaded.targetPreset, "cellphone")
        XCTAssertEqual(reloaded.requiredPixelsPerFoot, 40)
        XCTAssertEqual(reloaded.requiredIRPixelsPerFoot, 20)
        let c2 = MapCoverageController(prefs: UserDefaultsCoverageSettingsStore(defaults: d))
        c2.setCustomTarget(mode: .ir, pxPerFoot: 7.5)
        reloaded = UserDefaultsCoverageSettingsStore(defaults: d).load()
        XCTAssertEqual(reloaded.targetPreset, "custom")
        XCTAssertEqual(reloaded.requiredPixelsPerFoot, 40)
        XCTAssertEqual(reloaded.requiredIRPixelsPerFoot, 7.5)
    }

    func testLegendAndTag270ShowPresetNameAndPreferredUnitThreshold() throws {
        let zone = TimeZone(identifier: "America/Los_Angeles")!
        func desc(_ s: MapCoverageSettings, _ mode: CoverageSensorMode, _ imperial: Bool) -> String {
            MapCoverageTiffTags.build(droneDesignator: "M4TD", drones: ["M4TD"], pilots: ["KJT"],
                                      startTimeMs: 1_700_000_000_000, endTimeMs: 1_700_000_060_000, cellSizeMeters: 5,
                                      cellCount: 12, settings: s, imperial: imperial,
                                      software: "RID2Caltopo", timeZone: zone, sensorMode: mode).imageDescription
        }
        func legendRow(_ s: MapCoverageSettings, _ mode: CoverageSensorMode) -> String {
            let g = MapCoverageGrid()
            let info = MapCoverageLegendInfo.build(deviceName: "iPad", droneDesignator: "M4TD", drones: ["M4TD"], pilots: ["KJT"],
                                                   startTimeMs: 1_000_000, endTimeMs: 1_000_000, cellSizeMeters: g.cellSizeMeters,
                                                   grid: g, settings: s, sensorMode: mode)
            return MapCoverageLegend.lines(info).first { $0.hasPrefix("Sensor:") } ?? ""
        }
        let person = MapCoverageSettings()
        XCTAssertEqual(mapCoverageSensorTargetText(person, mode: .visual, imperial: true), "Sensor: Visual - Target: Person (10 px/ft)")
        XCTAssertEqual(mapCoverageSensorTargetText(person, mode: .visual, imperial: false), "Sensor: Visual - Target: Person (33 px/m)")
        XCTAssertEqual(mapCoverageSensorTargetText(person, mode: .ir, imperial: true), "Sensor: IR - Target: Person (5 px/ft)")
        XCTAssertEqual(mapCoverageSensorTargetText(person, mode: .ir, imperial: false), "Sensor: IR - Target: Person (16 px/m)")

        let phone = MapCoverageSettings(requiredPixelsPerFoot: 40, requiredIRPixelsPerFoot: 20, targetPreset: "cellphone")
        XCTAssertEqual(mapCoverageSensorTargetText(phone, mode: .visual, imperial: false), "Sensor: Visual - Target: Cellphone (131 px/m)")
        XCTAssertTrue(desc(phone, .ir, true).contains(". Sensor: IR - Target: Cellphone (20 px/ft)."), desc(phone, .ir, true))
        XCTAssertTrue(desc(phone, .ir, false).contains(". Sensor: IR - Target: Cellphone (66 px/m)."))

        let custom = MapCoverageSettings(requiredPixelsPerFoot: 12, requiredIRPixelsPerFoot: 6, targetPreset: "custom")
        XCTAssertEqual(mapCoverageSensorTargetText(custom, mode: .visual, imperial: true), "Sensor: Visual - Target: Custom (12 px/ft)")
        XCTAssertEqual(mapCoverageSensorTargetText(custom, mode: .ir, imperial: false), "Sensor: IR - Target: Custom (20 px/m)")
        XCTAssertTrue(desc(custom, .visual, true).contains(". Sensor: Visual - Target: Custom (12 px/ft)."))
        XCTAssertTrue(desc(custom, .visual, false).contains(". Sensor: Visual - Target: Custom (39 px/m)."))

        // Legend row mirrors the tag text (tests run with the stored preferred units).
        let imperial = DisplayUnits.current == .imperial
        XCTAssertEqual(legendRow(custom, .visual), mapCoverageSensorTargetText(custom, mode: .visual, imperial: imperial))
        XCTAssertEqual(legendRow(phone, .ir), mapCoverageSensorTargetText(phone, mode: .ir, imperial: imperial))
    }

    func testAutoDetectsIRAndVisualFromM4TDSEIOptics() {
        // Real M4TD tag-10 optics (2026-10-06 sweep): width um, height um, focal um.
        XCTAssertEqual(detected(9652, 5429, 6720), .wide, "wide 1x")
        XCTAssertEqual(detected(7680, 6144, 12000), .ir, "IR")
        XCTAssertEqual(detected(8320, 4679, 19350), .wide, "medium 3x")
        XCTAssertEqual(detected(8055, 4530, 40000), .wide, "tele 7x")
        XCTAssertEqual(detected(516, 290, 40000), .wide, "tele 112x")
        XCTAssertEqual(MapCoverageSensorDetect.sensorAspect(horizontalFovDegrees: 35.489343, verticalFovDegrees: 28.718673) ?? 0, 1.25, accuracy: 1e-5)
        // 4:3 visual (aspect 1.333) is not IR.
        let vfov43 = 2 * atan(tan(30 * .pi / 180) / (4.0 / 3.0)) * 180 / .pi
        XCTAssertEqual(MapCoverageSensorDetect.detect(horizontalFovDegrees: 60, verticalFovDegrees: vfov43), .wide)
        // Invalid FOVs fall back to Visual.
        XCTAssertEqual(MapCoverageSensorDetect.detect(horizontalFovDegrees: 0, verticalFovDegrees: 0), .wide)
        XCTAssertEqual(MapCoverageSensorDetect.detect(horizontalFovDegrees: nil, verticalFovDegrees: 30), .wide)
        XCTAssertEqual(MapCoverageSensorDetect.detect(horizontalFovDegrees: Double.nan, verticalFovDegrees: 30), .wide)
        XCTAssertEqual(CoverageSensorMode.of(.ir), .ir)
    }

    func testDisplayedLayerFollowsCameraTransitionsButKeepsManualChoiceBetweenThem() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("covtrans-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let c = MapCoverageController(prefs: memoryStore())
        c.setSEIAvailable(true)
        try c.openIncident("INC-T", directory: dir)
        let visual = detected(9652, 5429, 6720)
        let ir = detected(7680, 6144, 12000)
        var lat = 39.0
        var t: Int64 = 1_000_000
        func feed(_ s: MapCoverageSensor) { lat += 0.0005; t += 1_000; _ = onSampleWithDwell(c, sample(lat: lat, t: t, sensor: s)) }

        feed(visual); feed(visual)
        XCTAssertGreaterThan(c.cellCount(for: .visual), 0)
        feed(ir)
        XCTAssertEqual(c.selectedMode, .ir, "first IR frame is a transition Visual -> IR")
        c.selectMode(.visual)
        feed(ir); feed(ir)
        XCTAssertEqual(c.selectedMode, .visual, "manual choice kept while camera stays IR")
        feed(visual)
        XCTAssertEqual(c.selectedMode, .visual)
        feed(ir)
        XCTAssertEqual(c.selectedMode, .ir, "transition to IR shows IR")
        feed(visual)
        XCTAssertEqual(c.selectedMode, .visual, "transition to Visual shows Visual")
        c.selectMode(.ir)
        feed(visual)
        XCTAssertEqual(c.selectedMode, .ir, "manual choice kept while camera stays Visual")
        feed(ir)
        XCTAssertEqual(c.selectedMode, .ir)
        XCTAssertGreaterThan(c.cellCount(for: .ir), 0)
    }
}
