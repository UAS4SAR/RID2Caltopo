import Foundation
@testable import R2CCore

/// Feeds `s` preceded by a stationary 2 s hover (10 Hz frames ending at s.timeMs), so cells painted by `s`
/// get full dwell credit (>= Min Dwell 1.5 s). Tests that predate dwell scoring used single frames, which
/// dwell scoring now leaves unscored (< 0.2 s).
func onSampleWithDwell(_ c: MapCoverageController, _ s: MapCoverageSample) -> MapCoverageGateResult {
    for k in stride(from: 20, through: 1, by: -1) {
        var p = s; p.timeMs = s.timeMs - Int64(k) * 100
        _ = c.onSample(p)
    }
    return c.onSample(s)
}

/// As onSampleWithDwell, for direct brush tests.
@discardableResult
func processWithDwell(_ b: MapCoverageBrush, _ s: MapCoverageSample, grid: MapCoverageGrid, settings: MapCoverageSettings) -> MapCoverageGateResult {
    for k in stride(from: 20, through: 1, by: -1) {
        var p = s; p.timeMs = s.timeMs - Int64(k) * 100
        _ = b.process(p, grid: grid, settings: settings)
    }
    return b.process(s, grid: grid, settings: settings)
}
