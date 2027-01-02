package org.ncssar.rid2caltopo.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Regression for the macOS arm64 JNA crash in the old 18-buffer
 * `tracker_encode_sighting` ABI. The packed [uniffi.r2c_ffi.SightingEncode]
 * record keeps the call to one by-value buffer.
 */
class TrackerEncodeSightingFfiTest {
    @Test
    fun packedSightingEncodeSurvivesNullsNansAndEmptyStrings() {
        assumeTrue(R2cNative.available)
        val first = R2cNative.trackerEncodeSighting(
            first = true,
            mapId = "MAP1",
            zoneId = "zone-alpha",
            name = "Alpha",
            remoteId = "DRONE1",
            mappedId = "1sar7DjMn4Pr",
            trackLabel = "1sar7DjMn4Pr",
            droneTs = 1_710_000_001_000L,
            lat = Double.NaN,
            lon = null,
            altM = Double.POSITIVE_INFINITY,
            distanceM = 50.0,
            headingDeg = 92.0,
            groundSpeedKnots = null,
            verticalRateFpm = null,
            org = "NCSSAR",
            model = "DJI Mini 4 Pro",
            ownerName = "1sar7",
        )
        assertNotNull(first)
        assertTrue(first!!.contains("\"type\":\"first_sighting\""))
        assertFalse(first.contains("\"lat\""))
        assertFalse(first.contains("\"lng\""))
        assertFalse(first.contains("telemetry"))

        val update = R2cNative.trackerEncodeSighting(
            first = false,
            mapId = null,
            zoneId = null,
            name = null,
            remoteId = null,
            mappedId = null,
            trackLabel = null,
            droneTs = 0L,
            lat = 39.2,
            lon = -104.3,
            altM = null,
            distanceM = null,
            headingDeg = Double.NaN,
            groundSpeedKnots = 20.0,
            verticalRateFpm = null,
            org = null,
            model = null,
            ownerName = null,
        )
        assertNotNull(update)
        assertTrue(update!!.contains("\"type\":\"sighting\""))
        assertTrue(update.contains("\"lat\":39.2"))
        assertFalse(update.contains("headingDeg"))
        assertTrue(update.contains("\"groundSpeedKnots\":20"))
    }
}
