package org.ncssar.rid2caltopo.btrx

import java.util.Locale

/**
 * Pure Kotlin make/model display names (ABI 4). Matches [btrx_bearing_format_name] so JVM
 * unit tests run without the native library. Never includes an address or address hash.
 */
object BtrxIdentText {
    const val MODEL_NONE = 0
    const val MODEL_SERVICE = 1
    const val MODEL_MFG_TYPE = 2

    const val LINK_NONE = 0
    const val LINK_TENTATIVE = 1
    const val LINK_SUPERSEDED = 2

    fun formatName(
        make: Int,
        modelKind: Int,
        model: Int,
        instance: Int,
        tentative: Boolean,
        makeName: String? = null,
        srcId: Int = 0,
        shortId: String? = null,
    ): String {
        val makePart = when {
            make == 0 && !shortId.isNullOrEmpty() -> "@$shortId"
            make == 0 -> "?"
            !makeName.isNullOrEmpty() -> makeName
            else -> "0x%04X".format(Locale.US, make and 0xFFFF)
        }
        val modelPart = when (modelKind) {
            MODEL_SERVICE -> "0x%04X".format(Locale.US, model and 0xFFFF)
            MODEL_MFG_TYPE -> "0x%02X".format(Locale.US, model and 0xFF)
            else -> if (srcId != 0) "#%04X".format(Locale.US, srcId and 0xFFFF) else "?"
        }
        val inst = if (instance > 0) "-$instance" else ""
        val tilde = if (tentative) "~" else ""
        return "$makePart/$modelPart$inst$tilde"
    }

    fun addrTypeName(addrType: Int): String = when (addrType) {
        0 -> "public (0)"
        1 -> "random static (1)"
        2 -> "random (2)"
        3 -> "non-resolvable (3)"
        else -> "?"
    }

    fun modelDesc(modelKind: Int, model: Int): String = when (modelKind) {
        MODEL_SERVICE -> "svc 0x%04X".format(Locale.US, model and 0xFFFF)
        MODEL_MFG_TYPE -> "mfg 0x%02X".format(Locale.US, model and 0xFF)
        else -> "?"
    }
}
