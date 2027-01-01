package org.ncssar.rid2caltopo.core

/**
 * Per-module shared-core flags. Every flag defaults to the existing Kotlin path
 * so shipping behavior does not change. Developer Tools can override later.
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
    }
}
