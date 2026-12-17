import XCTest
@testable import R2CCore

/// Build 494: footprint hold through short gaps and crosshair hysteresis.
final class CameraFootprintHoldTests: XCTestCase {
    private let good = CameraFootprintInput(
        latitude: 39.0, longitude: -120.0, launchLatitude: 39.0, launchLongitude: -120.0,
        height: 5, azimuth: 75, tilt: 0, horizontalFov: 70, verticalFov: 40, heightSource: "dem_agl")

    private func valid() -> CameraFootprintAttempt {
        CameraFootprintAttempt(id: "A", input: good, hideReason: nil, aglMeters: 5, source: "dem_agl")
    }
    private func invalid(_ reason: String = "no_telemetry") -> CameraFootprintAttempt {
        CameraFootprintAttempt(id: "A", input: nil, hideReason: reason, aglMeters: nil, source: nil)
    }

    func testAlternatingValidAndInvalidSamplesDoNotToggle() {
        let hold = CameraFootprintHold()
        var shown: [Bool] = []
        // 12 Hz refresh, alternating valid/invalid for 2.5 s.
        for step in 0..<30 {
            let attempt = step % 2 == 0 ? valid() : invalid(step % 4 == 1 ? "no_telemetry" : "agl<=0")
            let out = hold.apply(nowMs: Int64(step) * 83, attempts: [attempt])
            shown.append(out.first?.input != nil)
        }
        XCTAssertTrue(shown.allSatisfy { $0 }, "footprint toggled: \(shown)")
        XCTAssertEqual(Set(shown).count, 1)
    }

    func testHidesOnlyAfterHoldExpiresAndResumesOnValid() {
        let hold = CameraFootprintHold()
        XCTAssertNotNil(hold.apply(nowMs: 0, attempts: [valid()]).first?.input)
        let held = hold.apply(nowMs: 2_000, attempts: [invalid()]).first
        XCTAssertNotNil(held?.input)
        XCTAssertEqual(held?.held, true)
        XCTAssertNotNil(hold.apply(nowMs: 3_000, attempts: [invalid("agl<=0")]).first?.input)
        XCTAssertNil(hold.apply(nowMs: 3_001, attempts: [invalid()]).first?.input)
        let back = hold.apply(nowMs: 3_100, attempts: [valid()]).first
        XCTAssertNotNil(back?.input)
        XCTAssertEqual(back?.held, false)
    }

    func testNoHoldBeforeAnyValidSampleOrAfterAircraftLeaves() {
        let hold = CameraFootprintHold()
        XCTAssertNil(hold.apply(nowMs: 0, attempts: [invalid()]).first?.input)
        _ = hold.apply(nowMs: 10, attempts: [valid()])
        XCTAssertTrue(hold.apply(nowMs: 20, attempts: []).isEmpty)
        XCTAssertNil(hold.apply(nowMs: 30, attempts: [invalid()]).first?.input)
    }

    private func outline(center: Bool) -> CameraFootprintOutline {
        let v = (0..<4).map { CameraFootprintVertex(latitude: Double($0), longitude: 0, clipped: false, corner: true) }
        return CameraFootprintOutline(vertices: v, closed: true,
                                      center: center ? CameraFootprintVertex(latitude: 0.5, longitude: 0.5, clipped: false, corner: false) : nil)
    }

    func testCrosshairAlternatingCentreAtMaxRangeDoesNotToggle() {
        let h = CameraFootprintCrosshairHysteresis()
        var states: [Bool] = []
        for step in 0..<40 {
            let out = h.apply(id: "A", nowMs: Int64(step) * 83, outline: outline(center: step % 2 == 0))
            states.append(out.center != nil)
        }
        XCTAssertEqual(Set(states).count, 1, "crosshair toggled: \(states)")
        XCTAssertTrue(states[0])
    }

    func testCrosshairFollowsSustainedChange() {
        let h = CameraFootprintCrosshairHysteresis()
        XCTAssertNotNil(h.apply(id: "A", nowMs: 0, outline: outline(center: true)).center)
        XCTAssertNotNil(h.apply(id: "A", nowMs: 100, outline: outline(center: false)).center)
        XCTAssertNotNil(h.apply(id: "A", nowMs: 1_500, outline: outline(center: false)).center)
        XCTAssertNil(h.apply(id: "A", nowMs: 1_600, outline: outline(center: false)).center)
        XCTAssertNil(h.apply(id: "A", nowMs: 2_000, outline: outline(center: true)).center)
        XCTAssertNotNil(h.apply(id: "A", nowMs: 3_500, outline: outline(center: true)).center)
    }
}

/// Build 495: label hit padding.
final class BtrxLabelHitPaddingTests: XCTestCase {
    func testPaddingAndNearestLabel() {
        let hits = BtrxRc39Display.LabelHits()
        hits.add(key: 1, left: 0, top: 0, right: 40, bottom: 20)
        hits.add(key: 2, left: 60, top: 0, right: 100, bottom: 20)
        XCTAssertEqual(hits.paddedHit(20, 10, padding: 10), 1)      // inside
        XCTAssertEqual(hits.paddedHit(47, 10, padding: 10), 1)      // 7 pt right of label 1
        XCTAssertNil(hits.paddedHit(47, 40, padding: 10))           // outside the padding
        XCTAssertEqual(hits.paddedHit(56, 10, padding: 10), 2)      // nearer label 2
        XCTAssertNil(hits.paddedHit(50, 10, padding: 5))            // gap of 20 pt, padding 5
        XCTAssertNil(hits.hit(47, 10))                             // exact hit unchanged
    }
}
