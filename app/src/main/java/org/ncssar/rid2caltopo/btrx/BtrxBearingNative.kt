package org.ncssar.rid2caltopo.btrx

import java.nio.ByteBuffer

/**
 * The calls [BtrxBearingLayer] makes into the shared C library `btrx_bearing`
 * (docs/btrx/BEARING-LAYER-spec.md section 7). [BtrxBearingNative] is the JNI binding;
 * JVM tests pass a fake. Handles are opaque; 0 = none. Status codes are the library's
 * (`btrx_bearing_status_t`: 0 ok, 1 accepted with a ring drop, negative errors).
 */
interface BtrxBearingEngine {
    val available: Boolean
    fun create(incidentKey: ByteArray, fadeTotalS: Float, fadeShapeP: Float, lagTrace: Boolean): Long
    fun destroy(handle: Long)
    fun pushPose(handle: Long, tUs: Long, pushUs: Long, mask: Int, lat: Double, lon: Double, aglM: Float, yawTrueDeg: Float): Int
    fun pushSteer(handle: Long, payload: ByteArray, arrivalUs: Long, pushUs: Long, backlog: Boolean, logInput: Boolean): Int
    /** ABI 7: NEW_SIGNAL is authoritative for src_id -> address (LSB first). */
    fun signalMap(handle: Long, srcId: Int, macLsbFirst: ByteArray, addrType: Int): Int = 0
    /** ABI 7: drop every src_id mapping (pod restart, pod change, unpair). */
    fun signalUnmapAll(handle: Long): Int = 0
    /**
     * ABI 7: push a SRC_REPORT. [unmappedOut] receives deduplicated ids with no mapping.
     * [countOut] length 1 receives the unmapped count. Returns the engine status.
     */
    fun pushSrcReport(
        handle: Long, payload: ByteArray, arrivalUs: Long, pushUs: Long, backlog: Boolean,
        targetSrcId: Int, unmappedOut: IntArray, countOut: IntArray,
    ): Int = 0
    /** DETECT record → btrx_bearing_push_advert (ABI 5). Defaults so JVM fakes and older callers still compile.
     *  [name] is sanitized UTF-8, or null when the record has none. [nameShortened] is the 0x08 local name. */
    fun pushAdvert(
        handle: Long, arrivalUs: Long, windowEndMs: Int, ageMs: Int, macLsbFirst: ByteArray,
        addrType: Int, podClass: Int, companyId: Int, uuid16: Int, mfg: ByteArray, fpHash: Int,
        rssiPort: Int, rssiStbd: Int,
        name: ByteArray? = null,
        nameShortened: Boolean = false,
    ): Int = 0
    /** Bundled company short name, or null. Default null for JVM fakes. */
    fun companyName(id: Int): String? = null
    /** DETECT2 info_hash. The native engine calls the C function; the default is the Kotlin twin. */
    fun infoHash(adv: ByteArray, rsp: ByteArray): Int = BtrxDetect2Fields.infoHash(adv, rsp)
    /** Advertising data to company, uuid, manufacturer bytes and fp_hash. */
    fun advertFromAd(adv: ByteArray, rsp: ByteArray, infoHash: Int): BtrxDetect2Fields.Advert =
        BtrxDetect2Fields.advertFromAd(adv, rsp, infoHash)
    fun pushTimeSync(handle: Long, t1HostUs: Long, t2PodMs: Long, t3PodMs: Long, t4HostUs: Long): Int
    /** SYNC_PPS on TIME_PONG. Default keeps old fakes on [pushTimeSync]. */
    fun pushTimeSyncPps(
        handle: Long, t1HostUs: Long, t2PodMs: Long, t3PodMs: Long, t4HostUs: Long, ppsOk: Boolean, ppsX10: Int,
    ): Int = pushTimeSync(handle, t1HostUs, t2PodMs, t3PodMs, t4HostUs)
    /** [out]: role, uptime_s, lost_known (0/1), phone_lost. */
    fun pushHealth(handle: Long, hostUs: Long, payload: ByteArray, out: LongArray): Int
    fun noteConnected(handle: Long, hostUs: Long): Int
    fun noteRendered(handle: Long, seq: Long, hostUs: Long): Int
    fun setSourceFlags(handle: Long, keys: LongArray, mask: Int, value: Int): Int
    fun setFade(handle: Long, totalS: Float, shapeP: Float): Int
    /** Rotation confirmation window in seconds (10..120). Default 0 so JVM fakes still compile. */
    fun setLinkConfirm(handle: Long, confirmS: Float): Int = 0
    /** Pod build 0x0106+: src_id is a stable hash of the address (btrx_bearing_set_stable_src_ids). */
    fun setStableSrcIds(handle: Long, stable: Boolean): Int
    fun reset(handle: Long, what: Int, key: Long): Int
    /** Focus one source (0 = none): the others dimmed, its strength trail in the snapshot. */
    fun setFocus(handle: Long, key: Long): Int
    /**
     * Focus filter (ABI 3, Nov 20): sources whose class bit (1 shl class) is in [classMask], or
     * whose company id is [companyId] (-1 none), are focused with the focus key; [hideOthers]
     * draws the rest not at all. Focused sources are never evicted. 0, -1, false clears.
     */
    fun setFocusFilter(handle: Long, classMask: Int, companyId: Int, hideOthers: Boolean): Int = 0
    /** 1 = a snapshot was published, 0 = not, negative = error. */
    fun tick(handle: Long, nowUs: Long): Int
    /**
     * Source count, or a negative status (-6 before the first publish). Layout: [BtrxBearingNative] META_*.
     * [fine]: the fine layer raster (FINE_CELLS^2 * 4 bytes) when meta[META_FINE_VALID] != 0;
     * [trail]: lat, lon, rssi per point of the focused source (meta[META_TRAIL_COUNT] points).
     */
    fun copySnapshot(handle: Long, rgba: ByteBuffer, fine: ByteBuffer?, trail: DoubleArray?, keys: LongArray, shortIds: ByteArray, meta: DoubleArray): Int
    /**
     * The latest stats into [out] (size [BtrxBearingNative.STATS_SIZE], the layout of meta at
     * META_STATS), refreshed by tick about once a second even before the first snapshot.
     * 0, or -6 before the first tick.
     */
    fun copyStats(handle: Long, out: DoubleArray): Int
    /** Indexes into the last copied snapshot's sources, by contribution; returns the count. */
    fun sourcesAt(handle: Long, lat: Double, lon: Double, radiusM: Float, out: IntArray): Int
    fun halfStrengthS(totalS: Float, shapeP: Float): Float
    fun drainLog(handle: Long): String?
    fun logInput(handle: Long, line: String)
}

object BtrxBearingNative : BtrxBearingEngine {
    const val ABI_VERSION = 8
    const val MAX_SOURCES = 32
    const val TRAIL_MAX = 600
    /** Fine layer raster side (btrx_bearing_config_t.fine_grid_cells default). */
    const val FINE_CELLS = 160
    const val META_FOCUS_INDEX = 9
    const val META_FINE_VALID = 10
    const val META_FINE_CELLS = 11
    const val META_FINE_NORTH = 12
    const val META_STATS = 16
    const val META_TRAIL_COUNT = 112
    /** Wrapper-only: C snapshot launch point. ABI 8 unchanged. */
    const val META_LAUNCH_VALID = 105
    const val META_LAUNCH_LAT = 106
    const val META_LAUNCH_LON = 107
    /** ABI 3: bits 1 = focus active, 2 = hide others; then the class mask and company id (-1 none). */
    const val META_FOCUS_BITS = 113
    const val META_FOCUS_CLASS_MASK = 114
    const val META_FOCUS_COMPANY = 115
    const val META_SOURCES = 116
    const val META_PER_SOURCE = 56
    const val META_SIZE = META_SOURCES + META_PER_SOURCE * MAX_SOURCES
    const val STATS_SIZE = META_SOURCES - META_STATS
    const val STAGE_COUNT = 10
    /* Per-source meta offsets inside each META_PER_SOURCE block (ABI 4 identity). */
    const val META_SRC_MAKE = 47
    const val META_SRC_MODEL_KIND = 48
    const val META_SRC_MODEL = 49
    const val META_SRC_ADDR_TYPE = 50
    const val META_SRC_INSTANCE = 51
    const val META_SRC_LINK_STATE = 52
    const val META_SRC_LINK_CONF = 53
    const val META_SRC_LOGICAL_ID = 54
    const val META_SRC_LOGICAL_REPORTS = 55

    const val POSE_POSITION = 1
    const val POSE_AGL = 2
    const val POSE_YAW = 4

    const val SRC_IGNORED = 1
    const val SRC_MUTED = 2
    /** Set by the layer: looks like it rides on the drone (a suggestion; estimate hidden). */
    const val SRC_OWN_SUSPECT = 4
    /** Set by the app: "not on the drone", no more suggestions. */
    const val SRC_OWN_CLEARED = 8
    /** Set by the layer (ABI 3): strong at the launch point before takeoff. A tag only; never a mute. */
    const val SRC_LAUNCH = 16

    const val RESET_ALL = 0

    const val E_NO_SNAPSHOT = -6

    /** Loaded on first use (the layer switch or the fade readout), not at app start. */
    override val available: Boolean by lazy {
        runCatching { System.loadLibrary("btrx_bearing") }.isSuccess &&
            runCatching { nativeAbiVersion() == ABI_VERSION }.getOrDefault(false)
    }

    override fun create(incidentKey: ByteArray, fadeTotalS: Float, fadeShapeP: Float, lagTrace: Boolean): Long =
        if (available) nativeCreate(incidentKey, fadeTotalS, fadeShapeP, lagTrace) else 0L
    override fun destroy(handle: Long) = nativeDestroy(handle)
    override fun pushPose(handle: Long, tUs: Long, pushUs: Long, mask: Int, lat: Double, lon: Double, aglM: Float, yawTrueDeg: Float) =
        nativePushPose(handle, tUs, pushUs, mask, lat, lon, aglM, yawTrueDeg)
    override fun pushSteer(handle: Long, payload: ByteArray, arrivalUs: Long, pushUs: Long, backlog: Boolean, logInput: Boolean) =
        nativePushSteer(handle, payload, arrivalUs, pushUs, backlog, logInput)
    override fun signalMap(handle: Long, srcId: Int, macLsbFirst: ByteArray, addrType: Int) =
        nativeSignalMap(handle, srcId, macLsbFirst, addrType)
    override fun signalUnmapAll(handle: Long) = nativeSignalUnmapAll(handle)
    override fun pushSrcReport(
        handle: Long, payload: ByteArray, arrivalUs: Long, pushUs: Long, backlog: Boolean,
        targetSrcId: Int, unmappedOut: IntArray, countOut: IntArray,
    ) = nativePushSrcReport(handle, payload, arrivalUs, pushUs, backlog, targetSrcId, unmappedOut, countOut)
    override fun pushAdvert(
        handle: Long, arrivalUs: Long, windowEndMs: Int, ageMs: Int, macLsbFirst: ByteArray,
        addrType: Int, podClass: Int, companyId: Int, uuid16: Int, mfg: ByteArray, fpHash: Int,
        rssiPort: Int, rssiStbd: Int,
        name: ByteArray?,
        nameShortened: Boolean,
    ) = nativePushAdvert(
        handle, arrivalUs, windowEndMs, ageMs, macLsbFirst, addrType, podClass, companyId, uuid16,
        mfg, fpHash, rssiPort, rssiStbd, name, nameShortened,
    )
    override fun companyName(id: Int): String? = if (available) nativeCompanyName(id) else null
    override fun infoHash(adv: ByteArray, rsp: ByteArray): Int =
        if (available) nativeInfoHash(adv, adv.size, rsp, rsp.size) else BtrxDetect2Fields.infoHash(adv, rsp)
    override fun advertFromAd(adv: ByteArray, rsp: ByteArray, infoHash: Int): BtrxDetect2Fields.Advert {
        if (!available) return BtrxDetect2Fields.advertFromAd(adv, rsp, infoHash)
        val out = IntArray(12)
        if (nativeAdvertFromAd(adv, adv.size, rsp, rsp.size, infoHash, out) < 0) {
            return BtrxDetect2Fields.advertFromAd(adv, rsp, infoHash)
        }
        val n = out[2].coerceIn(0, 8)
        val twin = BtrxDetect2Fields.advertFromAd(adv, rsp, infoHash)
        return BtrxDetect2Fields.Advert(
            out[0], out[1], ByteArray(n) { out[4 + it].toByte() }, out[3], twin.name, twin.nameShortened,
        )
    }
    override fun pushTimeSync(handle: Long, t1HostUs: Long, t2PodMs: Long, t3PodMs: Long, t4HostUs: Long) =
        nativePushTimeSync(handle, t1HostUs, t2PodMs, t3PodMs, t4HostUs)
    override fun pushTimeSyncPps(
        handle: Long, t1HostUs: Long, t2PodMs: Long, t3PodMs: Long, t4HostUs: Long, ppsOk: Boolean, ppsX10: Int,
    ) = nativePushTimeSyncPps(handle, t1HostUs, t2PodMs, t3PodMs, t4HostUs, ppsOk, ppsX10)
    override fun pushHealth(handle: Long, hostUs: Long, payload: ByteArray, out: LongArray) = nativePushHealth(handle, hostUs, payload, out)
    override fun noteConnected(handle: Long, hostUs: Long) = nativeNoteConnected(handle, hostUs)
    override fun noteRendered(handle: Long, seq: Long, hostUs: Long) = nativeNoteRendered(handle, seq, hostUs)
    override fun setSourceFlags(handle: Long, keys: LongArray, mask: Int, value: Int) = nativeSetSourceFlags(handle, keys, mask, value)
    override fun setFade(handle: Long, totalS: Float, shapeP: Float) = nativeSetFade(handle, totalS, shapeP)
    override fun setLinkConfirm(handle: Long, confirmS: Float) = nativeSetLinkConfirm(handle, confirmS)
    override fun setStableSrcIds(handle: Long, stable: Boolean) = nativeSetStableSrcIds(handle, stable)
    override fun reset(handle: Long, what: Int, key: Long) = nativeReset(handle, what, key)
    override fun setFocus(handle: Long, key: Long) = nativeSetFocus(handle, key)
    override fun setFocusFilter(handle: Long, classMask: Int, companyId: Int, hideOthers: Boolean) =
        nativeSetFocusFilter(handle, classMask, companyId, hideOthers)
    override fun tick(handle: Long, nowUs: Long) = nativeTick(handle, nowUs)
    override fun copySnapshot(handle: Long, rgba: ByteBuffer, fine: ByteBuffer?, trail: DoubleArray?, keys: LongArray, shortIds: ByteArray, meta: DoubleArray) =
        nativeCopySnapshot(handle, rgba, fine, trail, keys, shortIds, meta)
    override fun copyStats(handle: Long, out: DoubleArray) = nativeCopyStats(handle, out)
    override fun sourcesAt(handle: Long, lat: Double, lon: Double, radiusM: Float, out: IntArray) = nativeSourcesAt(handle, lat, lon, radiusM, out)
    override fun halfStrengthS(totalS: Float, shapeP: Float): Float =
        if (available) nativeHalfStrengthS(totalS, shapeP) else BtrxBearingSettings.halfStrengthFallbackS(totalS, shapeP)
    override fun drainLog(handle: Long): String? = nativeDrainLog(handle)
    override fun logInput(handle: Long, line: String) = nativeLogInput(handle, line)

    private external fun nativeAbiVersion(): Int
    private external fun nativeCreate(key: ByteArray, fadeTotalS: Float, fadeShapeP: Float, lagTrace: Boolean): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativePushPose(handle: Long, tUs: Long, pushUs: Long, mask: Int, lat: Double, lon: Double, agl: Float, yaw: Float): Int
    private external fun nativePushSteer(handle: Long, payload: ByteArray, arrivalUs: Long, pushUs: Long, backlog: Boolean, logInput: Boolean): Int
    private external fun nativeSignalMap(handle: Long, srcId: Int, macLsbFirst: ByteArray, addrType: Int): Int
    private external fun nativeSignalUnmapAll(handle: Long): Int
    private external fun nativePushSrcReport(
        handle: Long, payload: ByteArray, arrivalUs: Long, pushUs: Long, backlog: Boolean,
        targetSrcId: Int, unmappedOut: IntArray, countOut: IntArray,
    ): Int
    private external fun nativePushAdvert(
        handle: Long, arrivalUs: Long, windowEndMs: Int, ageMs: Int, macLsbFirst: ByteArray,
        addrType: Int, podClass: Int, companyId: Int, uuid16: Int, mfg: ByteArray, fpHash: Int,
        rssiPort: Int, rssiStbd: Int, name: ByteArray?, nameShortened: Boolean,
    ): Int
    private external fun nativeCompanyName(id: Int): String?
    private external fun nativeInfoHash(adv: ByteArray, advLen: Int, rsp: ByteArray, rspLen: Int): Int
    private external fun nativeAdvertFromAd(adv: ByteArray, advLen: Int, rsp: ByteArray, rspLen: Int, infoHash: Int, out: IntArray): Int
    private external fun nativePushTimeSync(handle: Long, t1: Long, t2: Long, t3: Long, t4: Long): Int
    private external fun nativePushTimeSyncPps(
        handle: Long, t1: Long, t2: Long, t3: Long, t4: Long, ppsOk: Boolean, ppsX10: Int,
    ): Int
    private external fun nativePushHealth(handle: Long, hostUs: Long, payload: ByteArray, out: LongArray): Int
    private external fun nativeNoteConnected(handle: Long, hostUs: Long): Int
    private external fun nativeNoteRendered(handle: Long, seq: Long, hostUs: Long): Int
    private external fun nativeSetSourceFlags(handle: Long, keys: LongArray, mask: Int, value: Int): Int
    private external fun nativeSetFade(handle: Long, totalS: Float, shapeP: Float): Int
    private external fun nativeSetLinkConfirm(handle: Long, confirmS: Float): Int
    private external fun nativeSetStableSrcIds(handle: Long, stable: Boolean): Int
    private external fun nativeReset(handle: Long, what: Int, key: Long): Int
    private external fun nativeSetFocus(handle: Long, key: Long): Int
    private external fun nativeSetFocusFilter(handle: Long, classMask: Int, companyId: Int, hideOthers: Boolean): Int
    private external fun nativeTick(handle: Long, nowUs: Long): Int
    private external fun nativeCopySnapshot(handle: Long, rgba: ByteBuffer, fine: ByteBuffer?, trail: DoubleArray?, keys: LongArray, shortIds: ByteArray, meta: DoubleArray): Int
    private external fun nativeCopyStats(handle: Long, out: DoubleArray): Int
    private external fun nativeSourcesAt(handle: Long, lat: Double, lon: Double, radiusM: Float, out: IntArray): Int
    private external fun nativeHalfStrengthS(totalS: Float, shapeP: Float): Float
    private external fun nativeDrainLog(handle: Long): String?
    private external fun nativeLogInput(handle: Long, line: String)
}
