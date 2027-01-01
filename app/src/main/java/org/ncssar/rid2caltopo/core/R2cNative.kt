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

    fun isDroneFeature(hasR2cProp: Boolean, folderId: String, folderTitle: String, ownFolderId: String?): Boolean? {
        if (!available) return null
        return try {
            uniffi.r2c_ffi.isDroneFeature(hasR2cProp, folderId, folderTitle, ownFolderId)
        } catch (_: Throwable) {
            available = false
            null
        }
    }

    fun fuseWinner(srcId: Int, rays: List<org.ncssar.rid2caltopo.btrx.BtrxRc35.RayObs>, nowMs: Long): uniffi.r2c_ffi.ProvisionalEllipse? {
        if (!available) return null
        return try {
            uniffi.r2c_ffi.fuseWinner(
                srcId.toUInt(),
                rays.map { uniffi.r2c_ffi.FitRay(it.lat, it.lon, it.bearingDeg, it.tMs, it.sigmaDeg, it.detect2) },
                nowMs,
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

    fun btrxCrc16(data: ByteArray): Int? = call { uniffi.r2c_ffi.btrxCrc16(data).toInt() }

    fun btrxEncodeFrame(type: Int, seq: Int, podId: Long, flags: Int, payload: ByteArray): ByteArray? =
        call { uniffi.r2c_ffi.btrxEncodeFrame(type.toUByte(), seq.toUByte(), podId.toUInt(), flags.toUByte(), payload) }

    fun btrxDecodeFrame(buf: ByteArray): uniffi.r2c_ffi.DecodedFrame? = call { uniffi.r2c_ffi.btrxDecodeFrame(buf) }

    fun displayPresence(ageS: Float): Float? = call { uniffi.r2c_ffi.displayPresence(ageS) }

    fun searchEllipseStyle(thin: Boolean, faint: Boolean, dim: Boolean, ageS: Float): uniffi.r2c_ffi.EllipseStyle? =
        call { uniffi.r2c_ffi.searchEllipseStyle(thin, faint, dim, ageS) }

    fun muteLimitForBuild(buildHash: Int?): Int? = call { uniffi.r2c_ffi.muteLimitForBuild(buildHash?.toUShort()).toInt() }

    fun muteDesired(sources: List<org.ncssar.rid2caltopo.btrx.BtrxPodMuteSync.Source>, limit: Int): uniffi.r2c_ffi.MuteDesired? =
        call {
            uniffi.r2c_ffi.muteDesired(
                sources.map {
                    uniffi.r2c_ffi.MuteSource(it.srcId, it.firstHeardUs, it.prio, it.rssiDbm)
                },
                limit.toUInt(),
            )
        }

    fun deskAcceptPodTraffic(backlog: Boolean, pairedNode: Long?, pairedPodId: Long, fromNode: Long, framePodId: Long): String? =
        call {
            uniffi.r2c_ffi.deskAcceptPodTraffic(
                backlog,
                pairedNode?.toUInt(),
                pairedPodId.toUInt(),
                fromNode.toUInt(),
                framePodId.toUInt(),
            )
        }

    fun deskFromDesk(localNode: Long?, fromNode: Long): Boolean? =
        call { uniffi.r2c_ffi.deskFromDesk(localNode?.toUInt(), fromNode.toUInt()) }

    fun deskPairedQuiet(nowMs: Long, lastPairedHeardMs: Long, quietWatchSinceMs: Long): Boolean? =
        call { uniffi.r2c_ffi.deskPairedQuiet(nowMs, lastPairedHeardMs, quietWatchSinceMs) }

    fun newSessionIgnore(): uniffi.r2c_ffi.R2cSessionIgnore? = call { uniffi.r2c_ffi.R2cSessionIgnore() }

    private inline fun <T> call(block: () -> T): T? {
        if (!available) return null
        return try {
            block()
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
