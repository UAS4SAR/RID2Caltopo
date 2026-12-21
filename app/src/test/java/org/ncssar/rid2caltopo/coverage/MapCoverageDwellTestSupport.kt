package org.ncssar.rid2caltopo.coverage

/**
 * Feeds [s] preceded by a stationary 2 s hover (10 Hz frames ending at s.timeMs), so cells painted by [s]
 * get full dwell credit (>= Min Dwell 1.5 s). Tests that predate dwell scoring used single frames, which
 * dwell scoring now leaves unscored (< 0.2 s).
 */
internal fun MapCoverageController.onSampleWithDwell(s: MapCoverageSample): MapCoverageGateResult {
    for (k in 20 downTo 1) onSample(s.copy(timeMs = s.timeMs - k * 100L))
    return onSample(s)
}

/** As [onSampleWithDwell], for direct brush tests. */
internal fun MapCoverageBrush.processWithDwell(s: MapCoverageSample, grid: MapCoverageGrid, settings: MapCoverageSettings): MapCoverageGateResult {
    for (k in 20 downTo 1) process(s.copy(timeMs = s.timeMs - k * 100L), grid, settings)
    return process(s, grid, settings)
}
