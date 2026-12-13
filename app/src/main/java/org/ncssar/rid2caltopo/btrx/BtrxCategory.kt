package org.ncssar.rid2caltopo.btrx

import java.util.Locale

/**
 * Device category from data the source actually has. Appearance wins, then
 * service UUIDs that the SIG defines as a hearing aid. "unknown" when none of
 * that is present. "other" when a defined appearance is not one of the named
 * categories. The published engine class is not used: it is the engine's
 * derived class (UUIDs and Continuity, pod class only as a fallback), not a
 * raw pod classification. Never guessed from a Samsung 0x42 byte alone.
 */
object BtrxCategory {
    const val PHONE = "phone"
    const val TABLET = "tablet"
    const val WATCH = "watch"
    const val HEARING = "hearing aid"
    const val EAR = "earphones/headset"
    const val OTHER = "other"
    const val UNKNOWN = "unknown"

    const val UUID_HEARING_ACCESS = 0x1854
    const val UUID_ASHA = 0xFDF0

    /** Appearance category bases the SIG names that are not phone, watch, hearing aid, or earphones. */
    private val OTHER_APPEARANCE = intArrayOf(
        0x0080, 0x0100, 0x0140, 0x0180, 0x01C0, 0x0200, 0x0240, 0x0280, 0x0340, 0x03C0, 0x0480, 0x0940,
    )

    fun of(appearance: Int?, uuids: Set<Int>, devClass: Int): String {
        appearance?.let { fromAppearance(it) }?.let { return it }
        if (UUID_HEARING_ACCESS in uuids || UUID_ASHA in uuids) return HEARING
        return UNKNOWN
    }

    /**
     * Maker (SIG name, or the short [BtrxMakers] override) plus the category.
     * A known category with no maker is the category alone. Unknown adds nothing.
     */
    fun head(companyId: Int, category: String): String? {
        if (category == UNKNOWN) return null
        val maker = BtrxMakers.named(companyId)
        return if (maker != null) "$maker $category" else category
    }

    /**
     * Visible make/model label. A known category omits the category word (the icon carries it):
     * `<maker>/<model>`, or just the model when the maker is unknown. Unknown stays [BtrxBearingSource.displayName].
     * Logs use [logLabel], which still includes the category word.
     */
    fun label(source: BtrxBearingSource, info: BtrxDeviceInfo?): String {
        val company = companyOf(source)
        val cat = of(info?.appearance, uuids(info), source.devClass)
        if (cat == UNKNOWN) return source.displayName
        val tail = modelSuffix(source)
        val maker = BtrxMakers.named(company)
        return if (maker != null) "$maker/$tail" else tail
    }

    /** `<maker> <category>/<model>` for logs and the stamped short label. Unknown stays [BtrxBearingSource.displayName]. */
    fun logLabel(source: BtrxBearingSource, info: BtrxDeviceInfo?): String {
        val company = companyOf(source)
        val cat = of(info?.appearance, uuids(info), source.devClass)
        val head = head(company, cat) ?: return source.displayName
        return "$head/${modelSuffix(source)}"
    }

    private fun companyOf(source: BtrxBearingSource): Int =
        if (source.companyId != 0) source.companyId else source.make

    /** Model / source-id tail from [BtrxIdentText.formatName]: `0x10-1~`, `#0010`, never a maker. */
    fun modelSuffix(source: BtrxBearingSource): String {
        val modelPart = when (source.modelKind) {
            BtrxIdentText.MODEL_SERVICE -> "0x%04X".format(Locale.US, source.model and 0xFFFF)
            BtrxIdentText.MODEL_MFG_TYPE -> "0x%02X".format(Locale.US, source.model and 0xFF)
            else -> if (source.srcId != 0) "#%04X".format(Locale.US, source.srcId and 0xFFFF) else "?"
        }
        val inst = if (source.instance > 0) "-${source.instance}" else ""
        val tilde = if (source.linkState == BtrxIdentText.LINK_TENTATIVE) "~" else ""
        return "$modelPart$inst$tilde"
    }

    fun uuids(info: BtrxDeviceInfo?): Set<Int> {
        if (info == null) return emptySet()
        val out = HashSet<Int>()
        for (id in info.uuid16) if (id != 0) out += id
        for (s in info.serviceData) if (s.uuid16 != 0) out += s.uuid16
        return out
    }

    /** Named category, [OTHER] for a defined non-matching appearance, null to fall through. */
    fun fromAppearance(value: Int): String? {
        val v = value and 0xFFFF
        if (v in 0x0040..0x007F) return PHONE
        if (v == 0x00C0 || v == 0x00C1) return WATCH
        if (v in 0x0F40..0x0F7F) return HEARING
        if (v == 0x0941 || v == 0x0942 || v == 0x0943) return EAR
        val base = (v ushr 6) shl 6
        if (v == 0x0940 || OTHER_APPEARANCE.any { it == base }) return OTHER
        return null
    }
}
