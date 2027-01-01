package org.ncssar.rid2caltopo.core

/**
 * Loads the UniFFI shared core when the native library is present.
 * Unit tests and flag-off shipping keep working if the library is absent.
 */
object R2cNative {
    @Volatile
    var available: Boolean = false
        private set

    init {
        available = tryLoad()
    }

    fun ping(nonce: String): String? {
        if (!available) return null
        return try {
            uniffi.r2c_ffi.r2cPing(nonce)
        } catch (_: Throwable) {
            available = false
            null
        }
    }

    fun fitProvisional(
        srcId: Int,
        rays: List<org.ncssar.rid2caltopo.btrx.BtrxRc35.RayObs>,
        apexLat: Double?,
        apexLon: Double?,
        nowMs: Long,
        focused: Boolean,
    ): uniffi.r2c_ffi.ProvisionalEllipse? {
        if (!available) return null
        return try {
            uniffi.r2c_ffi.fitProvisional(
                srcId.toUInt(),
                rays.map {
                    uniffi.r2c_ffi.FitRay(it.lat, it.lon, it.bearingDeg, it.tMs, it.sigmaDeg, it.detect2)
                },
                apexLat,
                apexLon,
                nowMs,
                focused,
            )
        } catch (_: Throwable) {
            available = false
            null
        }
    }

    fun estimateDisplayAllows(plusMinus2sM: Double, previouslyShown: Boolean): Boolean? {
        if (!available) return null
        return try {
            uniffi.r2c_ffi.estimateDisplayAllows(plusMinus2sM, previouslyShown)
        } catch (_: Throwable) {
            available = false
            null
        }
    }

    private fun tryLoad(): Boolean {
        return try {
            uniffi.r2c_ffi.r2cCoreVersion()
            true
        } catch (_: Throwable) {
            false
        }
    }
}
