package org.ncssar.rid2caltopo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppConfigDefaultTest {
    @Test
    fun `proximity defaults to 100 and imported settings have a 50 foot floor`() {
        assertEquals(100L, ClientClassState().proximityAlertSpacingFeet)
        assertEquals(100L, AppConfigStore.resolveProximitySpacingFeet(AppConfig.getDefaultInstance()))
        for (schema in listOf(3, 5, AppConfigStore.SCHEMA_VERSION)) {
            for (feet in listOf(0L, 40L, 50L, 75L, 99L, 100L, 250L)) {
                val config = AppConfig.newBuilder().setSchemaVersion(schema)
                    .setProximityAlertSpacingConfigured(true).setProximityAlertSpacingFeet(feet).build()
                assertEquals(maxOf(50L, feet), AppConfigStore.resolveProximitySpacingFeet(config))
            }
        }
    }


    @Test
    fun `new installs use a thirty-minute RID idle timeout`() {
        assertEquals(
            CaltopoClient.DEFAULT_MAX_IDLE_TIME_MINUTES,
            AppConfigSerializer.defaultValue.maxIdleTimeMinutes,
        )
        assertFalse(AppConfigSerializer.defaultValue.maxIdleNeverConfirmed)
    }

    @Test
    fun `missing max idle field loads as thirty minutes`() {
        val config = AppConfig.newBuilder()
            .setSchemaVersion(AppConfigStore.SCHEMA_VERSION)
            .build()
        assertFalse(config.hasMaxIdleTimeMinutes())
        assertEquals(
            CaltopoClient.DEFAULT_MAX_IDLE_TIME_MINUTES,
            AppConfigStore.resolveMaximumIdleMinutes(config),
        )
    }

    @Test
    fun `schema 19 unconfirmed zero migrates to thirty minutes`() {
        val config = AppConfig.newBuilder()
            .setSchemaVersion(19)
            .setMaxIdleTimeMinutes(0)
            .build()
        assertEquals(
            CaltopoClient.DEFAULT_MAX_IDLE_TIME_MINUTES,
            AppConfigStore.resolveMaximumIdleMinutes(config),
        )
    }

    @Test
    fun `schema 20 confirmed zero stays disabled`() {
        val config = AppConfig.newBuilder()
            .setSchemaVersion(AppConfigStore.SCHEMA_VERSION)
            .setMaxIdleTimeMinutes(0)
            .setMaxIdleNeverConfirmed(true)
            .build()
        assertEquals(0L, AppConfigStore.resolveMaximumIdleMinutes(config))
    }

    @Test
    fun `schema 20 unconfirmed zero migrates to thirty minutes`() {
        val config = AppConfig.newBuilder()
            .setSchemaVersion(AppConfigStore.SCHEMA_VERSION)
            .setMaxIdleTimeMinutes(0)
            .setMaxIdleNeverConfirmed(false)
            .build()
        assertEquals(
            CaltopoClient.DEFAULT_MAX_IDLE_TIME_MINUTES,
            AppConfigStore.resolveMaximumIdleMinutes(config),
        )
    }

    @Test
    fun `legacy default timeout migrates to thirty minutes`() {
        val config = AppConfig.newBuilder()
            .setSchemaVersion(19)
            .setMaxIdleTimeMinutes(120)
            .build()

        assertEquals(
            CaltopoClient.DEFAULT_MAX_IDLE_TIME_MINUTES,
            AppConfigStore.resolveMaximumIdleMinutes(config),
        )
    }

    @Test
    fun `explicit nonlegacy timeout remains intact`() {
        for (schema in listOf(19, AppConfigStore.SCHEMA_VERSION)) {
            val config = AppConfig.newBuilder()
                .setSchemaVersion(schema)
                .setMaxIdleTimeMinutes(45)
                .build()
            assertEquals(45L, AppConfigStore.resolveMaximumIdleMinutes(config))
        }
    }

    @Test
    fun `negative max idle loads as thirty minutes`() {
        val config = AppConfig.newBuilder()
            .setSchemaVersion(AppConfigStore.SCHEMA_VERSION)
            .setMaxIdleTimeMinutes(-5)
            .build()
        assertEquals(
            CaltopoClient.DEFAULT_MAX_IDLE_TIME_MINUTES,
            AppConfigStore.resolveMaximumIdleMinutes(config),
        )
    }

    @Test
    fun `normalizeMaxIdleMinutes rejects unconfirmed zero and negatives`() {
        assertEquals(
            CaltopoClient.DEFAULT_MAX_IDLE_TIME_MINUTES,
            CaltopoClient.normalizeMaxIdleMinutes(-5, false),
        )
        assertEquals(
            CaltopoClient.DEFAULT_MAX_IDLE_TIME_MINUTES,
            CaltopoClient.normalizeMaxIdleMinutes(0, false),
        )
        assertEquals(0L, CaltopoClient.normalizeMaxIdleMinutes(0, true))
        assertEquals(45L, CaltopoClient.normalizeMaxIdleMinutes(45, false))
    }

    @Test
    fun `missing protected-land config uses safe one-mile defaults`() {
        val config = AppConfig.newBuilder()
            .setSchemaVersion(AppConfigStore.SCHEMA_VERSION)
            .build()

        val defaults = AppConfigStore.resolveLandRestrictionDefaults(config)

        assertTrue(defaults.enabled)
        assertTrue(defaults.showOnMap)
        assertTrue(defaults.autoRefresh)
        assertEquals(1, defaults.radiusStatuteMiles)
    }

    @Test
    fun `explicit protected-land choices remain intact`() {
        val config = AppConfig.newBuilder()
            .setSchemaVersion(AppConfigStore.SCHEMA_VERSION)
            .setLandRestrictions(
                AppConfig.LandRestrictionConfig.newBuilder()
                    .setEnabled(false)
                    .setShowOnMap(false)
                    .setAutoRefresh(false)
                    .setRadiusNm(7)
            )
            .build()

        val defaults = AppConfigStore.resolveLandRestrictionDefaults(config)

        assertFalse(defaults.enabled)
        assertFalse(defaults.showOnMap)
        assertFalse(defaults.autoRefresh)
        assertEquals(7, defaults.radiusStatuteMiles)
    }

    @Test
    fun `client state starts with one-mile safety defaults`() {
        val state = ClientClassState()

        assertTrue(state.landRestrictionsEnabled)
        assertTrue(state.landRestrictionsShowOnMap)
        assertEquals(1, state.landRestrictionsRadiusNm)
        assertEquals(1, state.notamRadiusNm)
    }
}
