package org.ncssar.rid2caltopo.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DroneSignalLossAlertCenterTest {
    @Test
    fun spokenWarningGate_doesNotReplayInitialRetainedAlert() {
        val gate = DroneSignalLossSpokenWarningGate(initialFlightKey = "flight-a")

        assertEquals(false, gate.shouldRequestWarning("flight-a"))
    }

    @Test
    fun spokenWarningGate_requestsWarningForNewAlertAfterHostStarts() {
        val gate = DroneSignalLossSpokenWarningGate(initialFlightKey = null)

        assertEquals(true, gate.shouldRequestWarning("flight-a"))
    }

    @Test
    fun spokenWarningGate_allowsAlertAfterClearingPreviousAlert() {
        val gate = DroneSignalLossSpokenWarningGate(initialFlightKey = "flight-a")

        assertEquals(false, gate.shouldRequestWarning(null))
        assertEquals(true, gate.shouldRequestWarning("flight-b"))
    }

    @Test
    fun effectiveIdleThreshold_keepsBootstrapFloorAfterCadenceIsLearned() {
        val thresholdMs = DroneSignalLossAlertCenter.effectiveIdleThresholdMsForTests(
            learnedIntervalMs = 2_231L,
            learnedSamples = 57,
            maxTrackDelayMs = 30_000L
        )

        assertEquals(10_000L, thresholdMs)
    }

    @Test
    fun effectiveIdleThreshold_usesDynamicThresholdWhenAboveBootstrapFloor() {
        val thresholdMs = DroneSignalLossAlertCenter.effectiveIdleThresholdMsForTests(
            learnedIntervalMs = 6_000L,
            learnedSamples = 3,
            maxTrackDelayMs = 30_000L
        )

        assertEquals(15_000L, thresholdMs)
    }

    @Test
    fun peerVisibleTelemetry_suppressesLocalSignalGap() {
        assertEquals(
            true,
            DroneSignalLossAlertCenter.shouldSuppressForPeerVisibleTelemetryForTests(
                signalIdleMs = 15_000L,
                trackTelemetryIdleMs = 1_000L,
                thresholdMs = 10_000L
            )
        )
    }

    @Test
    fun peerVisibleTelemetry_keepsTrueMeshSilenceEligible() {
        assertEquals(
            false,
            DroneSignalLossAlertCenter.shouldSuppressForPeerVisibleTelemetryForTests(
                signalIdleMs = 15_000L,
                trackTelemetryIdleMs = 15_000L,
                thresholdMs = 10_000L
            )
        )
    }

    @Test
    fun peerVisibleTelemetry_suppressesAtPeerTelemetryThresholdBoundary() {
        assertEquals(
            true,
            DroneSignalLossAlertCenter.shouldSuppressForPeerVisibleTelemetryForTests(
                signalIdleMs = 15_000L,
                trackTelemetryIdleMs = 10_000L,
                thresholdMs = 10_000L
            )
        )
    }

    @Test
    fun peerVisibleTelemetry_doesNotSuppressWhenLocalSignalIsAtThresholdBoundary() {
        assertEquals(
            false,
            DroneSignalLossAlertCenter.shouldSuppressForPeerVisibleTelemetryForTests(
                signalIdleMs = 10_000L,
                trackTelemetryIdleMs = 1_000L,
                thresholdMs = 10_000L
            )
        )
    }

    @Test
    fun returnedToBridge_requiresPriorBridgeVerification() {
        assertEquals(
            false,
            DroneSignalLossAlertCenter.isReturnedToBridgeForTests(
                bridgeVerified = false,
                distanceFt = 10.0,
                bridgeCheckDistanceFt = 20.0
            )
        )
    }

    @Test
    fun returnedToBridge_detectsVerifiedDroneInsideBridgeRadius() {
        assertEquals(
            true,
            DroneSignalLossAlertCenter.isReturnedToBridgeForTests(
                bridgeVerified = true,
                distanceFt = 20.0,
                bridgeCheckDistanceFt = 20.0
            )
        )
    }

    @Test
    fun returnedToBridge_keepsVerifiedDroneEligibleOutsideBridgeRadius() {
        assertEquals(
            false,
            DroneSignalLossAlertCenter.isReturnedToBridgeForTests(
                bridgeVerified = true,
                distanceFt = 20.1,
                bridgeCheckDistanceFt = 20.0
            )
        )
    }

    @Test
    fun stationaryNearBridge_requiresBridgeVerification() {
        assertEquals(
            false,
            DroneSignalLossAlertCenter.isStationaryNearBridgeForTests(
                bridgeVerified = false,
                stationaryRidReports = true,
                referenceDistanceFt = 20.0,
                bridgeCheckDistanceFt = 20.0
            )
        )
    }

    @Test
    fun stationaryNearBridge_suppressesVerifiedStationaryDroneInsideBridgeRadius() {
        assertEquals(
            true,
            DroneSignalLossAlertCenter.isStationaryNearBridgeForTests(
                bridgeVerified = true,
                stationaryRidReports = true,
                referenceDistanceFt = 20.0,
                bridgeCheckDistanceFt = 20.0
            )
        )
    }

    @Test
    fun stationaryNearBridge_keepsStationaryDroneEligibleOutsideBridgeRadius() {
        assertEquals(
            false,
            DroneSignalLossAlertCenter.isStationaryNearBridgeForTests(
                bridgeVerified = true,
                stationaryRidReports = true,
                referenceDistanceFt = 56.7,
                bridgeCheckDistanceFt = 20.0
            )
        )
    }

    @Test
    fun stationaryNearBridge_keepsMovingDroneEligible() {
        assertEquals(
            false,
            DroneSignalLossAlertCenter.isStationaryNearBridgeForTests(
                bridgeVerified = true,
                stationaryRidReports = false,
                referenceDistanceFt = 20.0,
                bridgeCheckDistanceFt = 20.0
            )
        )
    }

    @Test
    fun returnedToTakeoff_requiresBridgeVerification() {
        assertEquals(
            false,
            DroneSignalLossAlertCenter.isReturnedToTakeoffForTests(
                bridgeVerified = false,
                takeoffDistanceFt = 10.0,
                returnToTakeoffDistanceFt = 30.0
            )
        )
    }

    @Test
    fun returnedToTakeoff_detectsVerifiedDroneInsideTakeoffRadius() {
        assertEquals(
            true,
            DroneSignalLossAlertCenter.isReturnedToTakeoffForTests(
                bridgeVerified = true,
                takeoffDistanceFt = 30.0,
                returnToTakeoffDistanceFt = 30.0
            )
        )
    }

    @Test
    fun returnedToTakeoff_keepsVerifiedDroneEligibleOutsideTakeoffRadius() {
        assertEquals(
            false,
            DroneSignalLossAlertCenter.isReturnedToTakeoffForTests(
                bridgeVerified = true,
                takeoffDistanceFt = 30.1,
                returnToTakeoffDistanceFt = 30.0
            )
        )
    }

    @Test
    fun bridgeRecentlySeen_remainsTrueThroughFreshnessBoundary() {
        assertEquals(
            true,
            DroneSignalLossAlertCenter.isBridgeRecentlySeenForTests(
                lastSeenMonotonicMs = 1_000L,
                nowMonotonicMs = 33_000L,
                freshnessMs = 32_000L
            )
        )
    }

    @Test
    fun bridgeRecentlySeen_turnsFalseAfterFreshnessBoundary() {
        assertEquals(
            false,
            DroneSignalLossAlertCenter.isBridgeRecentlySeenForTests(
                lastSeenMonotonicMs = 1_000L,
                nowMonotonicMs = 33_001L,
                freshnessMs = 32_000L
            )
        )
    }

    @Test
    fun isLandedOnGround_suppressesExplicitGroundOrLowStationary() {
        assertEquals(
            true,
            DroneSignalLossAlertCenter.isLandedOnGround(
                reportedAirborne = false,
                ridHeightMeters = 15.0,
                stationaryRidReports = false
            )
        )
        assertEquals(
            true,
            DroneSignalLossAlertCenter.isLandedOnGround(
                reportedAirborne = null,
                ridHeightMeters = 1.5,
                stationaryRidReports = true
            )
        )
        assertEquals(
            false,
            DroneSignalLossAlertCenter.isLandedOnGround(
                reportedAirborne = true,
                ridHeightMeters = 1.0,
                stationaryRidReports = true
            )
        )
        assertEquals(
            false,
            DroneSignalLossAlertCenter.isLandedOnGround(
                reportedAirborne = null,
                ridHeightMeters = 25.0,
                stationaryRidReports = true
            )
        )
    }

    @Test
    fun recentVideoStop_suppressesDuringGraceWindowAndExpiresAfterward() {
        val stoppedAt = 100_000L
        assertEquals(
            true,
            DroneSignalLossAlertCenter.shouldSuppressForRecentVideoStop(
                videoStoppedAtMs = stoppedAt,
                nowMs = stoppedAt + 12_000L
            )
        )
        assertEquals(
            true,
            DroneSignalLossAlertCenter.shouldSuppressForRecentVideoStop(
                videoStoppedAtMs = stoppedAt,
                nowMs = stoppedAt + DroneSignalLossAlertCenter.VIDEO_STOP_GRACE_MS
            )
        )
        assertEquals(
            false,
            DroneSignalLossAlertCenter.shouldSuppressForRecentVideoStop(
                videoStoppedAtMs = stoppedAt,
                nowMs = stoppedAt + DroneSignalLossAlertCenter.VIDEO_STOP_GRACE_MS + 1L
            )
        )
        assertEquals(
            false,
            DroneSignalLossAlertCenter.shouldSuppressForRecentVideoStop(
                videoStoppedAtMs = 0L,
                nowMs = stoppedAt + 1_000L
            )
        )
    }

    @Test
    fun streamFlightActivityRegistry_recordsVideoStopAndClearsOnRestart() {
        org.ncssar.rid2caltopo.video.StreamFlightActivityRegistry.resetForTests()
        try {
            org.ncssar.rid2caltopo.video.StreamFlightActivityRegistry.bindRuntime("1sar7djmtrc4td", "DRONE1")
            org.ncssar.rid2caltopo.video.StreamFlightActivityRegistry.replaceLivePublishers(listOf("1sar7djmtrc4td"), 10_000L)
            assertEquals(0L, org.ncssar.rid2caltopo.video.StreamFlightActivityRegistry.lastVideoStoppedAtMsForRemoteId("DRONE1"))

            org.ncssar.rid2caltopo.video.StreamFlightActivityRegistry.replaceLivePublishers(emptyList(), 20_000L)
            assertEquals(20_000L, org.ncssar.rid2caltopo.video.StreamFlightActivityRegistry.lastVideoStoppedAtMsForRemoteId("DRONE1"))

            org.ncssar.rid2caltopo.video.StreamFlightActivityRegistry.replaceLivePublishers(listOf("1sar7djmtrc4td"), 25_000L)
            assertEquals(0L, org.ncssar.rid2caltopo.video.StreamFlightActivityRegistry.lastVideoStoppedAtMsForRemoteId("DRONE1"))
        } finally {
            org.ncssar.rid2caltopo.video.StreamFlightActivityRegistry.resetForTests()
        }
    }
}
