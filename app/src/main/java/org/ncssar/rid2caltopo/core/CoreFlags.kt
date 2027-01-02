package org.ncssar.rid2caltopo.core

/**
 * Per-module shared-core flags. Every flag defaults to the existing Kotlin path
 * so shipping behavior does not change. Developer Tools can override later.
 *
 * Test-only:
 * - `R2C_CORE_ALL_FLAGS=1` turns every module flag on.
 * - `R2C_CORE_FLAGS=btrxDisplayGate,btrxFits,btrxSearcher,btrxProtocol` turns on
 *   only the named modules. [resetToShippingDefaults] restores that same run mode.
 */
object CoreFlags {
    @JvmField @Volatile var ping: Boolean = false
    @JvmField @Volatile var btrxDisplayGate: Boolean = false
    @JvmField @Volatile var btrxFits: Boolean = false
    @JvmField @Volatile var btrxSearcher: Boolean = false
    @JvmField @Volatile var btrxProtocol: Boolean = false
    @JvmField @Volatile var mapCoverage: Boolean = false
    @JvmField @Volatile var tileCache: Boolean = false
    @JvmField @Volatile var tracker: Boolean = false
    @JvmField @Volatile var clues: Boolean = false
    @JvmField @Volatile var caltopo: Boolean = false
    @JvmField @Volatile var remoteId: Boolean = false
    @JvmField @Volatile var notam: Boolean = false
    @JvmField @Volatile var config: Boolean = false
    @JvmField @Volatile var alerts: Boolean = false
    @JvmField @Volatile var mediamtx: Boolean = false

    init {
        applyRunMode()
    }

    @JvmStatic
    fun allFlagsRequested(): Boolean =
        System.getenv("R2C_CORE_ALL_FLAGS") == "1" || System.getProperty("r2c.core.allFlags") == "true"

    @JvmStatic
    fun requestedFlagNames(): Set<String> {
        if (allFlagsRequested()) {
            return setOf(
                "ping", "btrxDisplayGate", "btrxFits", "btrxSearcher", "btrxProtocol",
                "mapCoverage", "tileCache", "tracker", "clues", "caltopo", "remoteId",
                "notam", "config", "alerts", "mediamtx",
            )
        }
        val raw = System.getenv("R2C_CORE_FLAGS") ?: System.getProperty("r2c.core.flags") ?: ""
        return raw.split(',', ' ', ';')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    @JvmStatic
    fun runModeEnables(name: String): Boolean = requestedFlagNames().contains(name)

    @JvmStatic
    fun enableAll() {
        ping = true
        btrxDisplayGate = true
        btrxFits = true
        btrxSearcher = true
        btrxProtocol = true
        mapCoverage = true
        tileCache = true
        tracker = true
        clues = true
        caltopo = true
        remoteId = true
        notam = true
        config = true
        alerts = true
        mediamtx = true
    }

    fun resetToShippingDefaults() {
        ping = false
        btrxDisplayGate = false
        btrxFits = false
        btrxSearcher = false
        btrxProtocol = false
        mapCoverage = false
        tileCache = false
        tracker = false
        clues = false
        caltopo = false
        remoteId = false
        notam = false
        config = false
        alerts = false
        mediamtx = false
        applyRunMode()
    }

    private fun applyRunMode() {
        val names = requestedFlagNames()
        if (names.isEmpty()) return
        ping = names.contains("ping")
        btrxDisplayGate = names.contains("btrxDisplayGate")
        btrxFits = names.contains("btrxFits")
        btrxSearcher = names.contains("btrxSearcher")
        btrxProtocol = names.contains("btrxProtocol")
        mapCoverage = names.contains("mapCoverage")
        tileCache = names.contains("tileCache")
        tracker = names.contains("tracker")
        clues = names.contains("clues")
        caltopo = names.contains("caltopo")
        remoteId = names.contains("remoteId")
        notam = names.contains("notam")
        config = names.contains("config")
        alerts = names.contains("alerts")
        mediamtx = names.contains("mediamtx")
    }
}
