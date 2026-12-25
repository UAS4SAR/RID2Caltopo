package org.ncssar.rid2caltopo.btrx

import java.util.Locale
import org.ncssar.rid2caltopo.data.DisplayUnits
import org.ncssar.rid2caltopo.data.Units

/**
 * Build 477 display helpers. Category comes from [BtrxCategory] (appearance, then
 * hearing-aid UUIDs). Nothing here is guessed, and nothing is stored.
 */
object BtrxRc477 {
    /** HEALTH `b_link_age_s` 0xFFFF: no cable frame in the last 3 s. Numeric ages stay numbers. */
    const val LINK_AGE_NONE = "no cable frame in 3 s"

    enum class Icon { PHONE, TABLET, WATCH, HEARING, EARPHONES, UNKNOWN }

    /** phone 0, tablet 1, watch 2, hearing aid 3, earphones/headset 4, other 5, unknown 6. */
    fun categoryRank(category: String): Int = when (category) {
        BtrxCategory.PHONE -> 0
        BtrxCategory.TABLET -> 1
        BtrxCategory.WATCH -> 2
        BtrxCategory.HEARING -> 3
        BtrxCategory.EAR -> 4
        BtrxCategory.OTHER -> 5
        else -> 6
    }

    /** "other" and "unknown" share the question glyph. A category that is not known is never named. */
    fun iconKey(category: String): Icon = when (category) {
        BtrxCategory.PHONE -> Icon.PHONE
        BtrxCategory.TABLET -> Icon.TABLET
        BtrxCategory.WATCH -> Icon.WATCH
        BtrxCategory.HEARING -> Icon.HEARING
        BtrxCategory.EAR -> Icon.EARPHONES
        else -> Icon.UNKNOWN
    }

    /** Rank 0–4 (phone through earphones). Other and unknown stay plain. */
    fun highlighted(category: String): Boolean = categoryRank(category) in 0..4

    /** Added inside a label-priority tier: higher categories sort first, and it stays under one tier. */
    fun categorySlot(category: String): Int = (6 - categoryRank(category)) * 100_000

    /** Priority categories: light amber. Other and unknown stay white. Alpha matches the old label box. */
    fun labelBackground(category: String): Int = if (highlighted(category)) LABEL_BG_PRIORITY else LABEL_BG

    fun linkAgeText(ageS: Int): String = if (ageS == 0xFFFF) LINK_AGE_NONE else ageS.toString()

    fun categoryOf(source: BtrxBearingSource, info: BtrxDeviceInfo?): String =
        BtrxCategory.of(info?.appearance, BtrxCategory.uuids(info), source.devClass)

    /**
     * 50 ft. A leader is drawn only when [plusMinus2sM] is finite and at most this.
     * 50 × 0.3048 = 15.24.
     */
    const val LEADER_MAX_M = 15.24

    /** No leader when the label box is this close to the estimate dot, in dp. */
    const val LEADER_ON_DOT_DP = 6f

    /** An ellipse with no drawn estimate gets a leader only past this displacement, in dp. */
    const val ELLIPSE_LEADER_MIN_DP = 12f

    const val LABEL_BG = 0xD9FFFFFF.toInt()
    const val LABEL_BG_PRIORITY = 0xD9FFF3C4.toInt()

    /** True at 15.24 m. False above it, and false for NaN and infinities. */
    fun leaderShown(plusMinus2sM: Float): Boolean {
        val m = plusMinus2sM.toDouble()
        return m.isFinite() && m <= LEADER_MAX_M
    }

    /** Drawn estimate within 50 ft, and the label is not sitting on the centroid. */
    fun estimateLeader(plusMinus2sM: Float, distanceDp: Float): Boolean =
        leaderShown(plusMinus2sM) && distanceDp.isFinite() && distanceDp >= LEADER_ON_DOT_DP

    /** Search ellipse and no drawn estimate: leader only after the label is pushed out. */
    fun ellipseLeader(distanceDp: Float): Boolean = distanceDp.isFinite() && distanceDp > ELLIPSE_LEADER_MIN_DP

    /**
     * One map line: `name · -61 dBm ▲`. The dBm part is omitted when RSSI is unknown.
     * ▲ stronger, ▼ weaker, and no arrow for steady or unknown. No report count.
     */
    fun mapLabelText(name: String, rssiDbm: Int?, trend: BtrxRc35.Trend): String {
        val dbm = if (rssiDbm != null) " · $rssiDbm dBm" else ""
        val arrow = when (trend) {
            BtrxRc35.Trend.STRONGER -> " ▲"
            BtrxRc35.Trend.WEAKER -> " ▼"
            BtrxRc35.Trend.STEADY, BtrxRc35.Trend.UNKNOWN -> ""
        }
        return name + dbm + arrow
    }

    /**
     * Compact map name. Advertised LocalName, else maker and category (maker alone, or the
     * category alone), else [hashName]. No `/0x42` and no instance `-n`. A ` #n` uniqueness
     * suffix from the stamped label is kept. Logs stay on [BtrxCategory.logLabel].
     */
    fun labelName(source: BtrxBearingSource, info: BtrxDeviceInfo?): String {
        val base = advertised(source, info) ?: makerCategory(source, info) ?: hashName(source)
        return base + uniqueness(source, info, base)
    }

    /**
     * List row and dialog title. Same choice as [labelName], and the model suffix stays on the
     * maker/category form. A LocalName and the `@/#` form are unchanged.
     */
    fun shownLabel(source: BtrxBearingSource, info: BtrxDeviceInfo?): String {
        advertised(source, info)?.let { return it + uniqueness(source, info, it) }
        makerCategory(source, info)?.let { head ->
            val detail = head + "/" + BtrxCategory.modelSuffix(source)
            return detail + uniqueness(source, info, detail)
        }
        val hash = hashName(source)
        return hash + uniqueness(source, info, hash)
    }

    /**
     * `@shortId/#SRCID-n~` from [BtrxIdentText.formatName] with no maker. Used only when there
     * is no LocalName, no named maker, and no known category.
     */
    fun hashName(source: BtrxBearingSource): String = BtrxIdentText.formatName(
        make = 0,
        modelKind = BtrxIdentText.MODEL_NONE,
        model = 0,
        instance = source.instance,
        tentative = source.linkState == BtrxIdentText.LINK_TENTATIVE,
        srcId = source.srcId,
        shortId = source.shortId.ifEmpty { null },
    )

    /** CalTopo title. [label] is the dialog name ([shownLabel]): maker, category and model when known. */
    fun clueTitle(label: String): String = "BTRX: " + label.trim()

    const val NOT_A_GPS_FIX = "Estimated from BTRX bearings; not a GPS fix of the device"
    const val RING_MIN_M = 5.0
    const val RING_MAX_M = 2000.0

    /**
     * Fields the clue text may include. Null or unknown values are left out of [clueDescription].
     * No coordinates: the store writes the location into the clue's lat/lng.
     */
    data class ClueText(
        val maker: String? = null,
        val category: String? = null,
        val advertisedName: String? = null,
        val serviceUuids: List<Int> = emptyList(),
        val appearance: Int? = null,
        val addressChanges: Int? = null,
        val lastRssiDbm: Int? = null,
        val maxRssiDbm: Int? = null,
        val reports: Int? = null,
        val plusMinus2sM: Float? = null,
        val timeText: String = "",
    )

    /** Known fields from the source. An unknown category, a non-finite accuracy and a zero carry count are omitted. */
    fun clueText(
        source: BtrxBearingSource,
        info: BtrxDeviceInfo?,
        addressChanges: Int,
        plusMinus2sM: Float,
        timeText: String,
    ): ClueText {
        val company = if (source.companyId != 0) source.companyId else source.make
        val reports = maxOf(source.reportsUsed, source.reportsIn).takeIf { it > 0 }
        val pm = plusMinus2sM.takeIf { it.isFinite() && it >= 0f }
        return ClueText(
            maker = BtrxMakers.named(company),
            category = knownCategory(categoryOf(source, info)),
            advertisedName = knownName(info?.name),
            serviceUuids = BtrxCategory.uuids(info).sorted(),
            appearance = info?.appearance,
            addressChanges = addressChanges.takeIf { it > 0 },
            lastRssiDbm = source.lastRssiDbm,
            maxRssiDbm = source.maxRssiDbm,
            reports = reports,
            plusMinus2sM = pm,
            timeText = timeText,
        )
    }

    /**
     * Prefill body. Skips anything that is not known. Service names come from [BtrxSigTables],
     * otherwise `0x` hex. The accuracy ring uses [ringRadiusM]. Never a life-safety or proximity sentence.
     */
    fun clueDescription(text: ClueText, units: DisplayUnits = Units.current): String {
        val lines = ArrayList<String>()
        knownName(text.maker)?.let { lines += "Maker: $it" }
        knownCategory(text.category)?.let { lines += "Category: $it" }
        knownName(text.advertisedName)?.let { lines += "Advertised name: $it" }
        serviceLine(text.serviceUuids)?.let { lines += it }
        text.appearance?.let { lines += BtrxDeviceInfoText.appearance(it) }
        text.addressChanges?.takeIf { it > 0 }?.let {
            lines += "same device continued across $it address changes"
        }
        rssiLine(text.lastRssiDbm, text.maxRssiDbm, text.reports)?.let { lines += it }
        val raw = text.plusMinus2sM
        if (raw != null && raw.isFinite() && raw >= 0f) {
            lines += "estimated, accuracy about ±${units.length(raw.toDouble())} (2 sigma)"
            val ring = ringRadiusM(raw)
            if (ring.isFinite()) lines += "accuracy ring ±${units.length(ring)}"
        }
        lines += NOT_A_GPS_FIX
        text.timeText.trim().takeIf { it.isNotEmpty() }?.let { lines += "Time: $it" }
        return lines.joinToString("\n")
    }

    /**
     * Adds the pilot, drone designator and track label of the aircraft the clue is bound to,
     * ahead of the device fields. A blank or missing value is left out, so no empty label line
     * is written. Lines already present are not repeated.
     */
    fun withAircraftIdentity(description: String, pilot: String?, designator: String?, trackLabel: String?): String {
        val head = ArrayList<String>()
        pilot?.trim()?.takeIf { it.isNotEmpty() }?.let { head += "found by: $it" }
        designator?.trim()?.takeIf { it.isNotEmpty() }?.let { head += "Designator: $it" }
        trackLabel?.trim()?.takeIf { it.isNotEmpty() }?.let { head += "Track label: $it" }
        val existing = description.split("\n").map { it.trim() }.toSet()
        val fresh = head.filter { it !in existing }
        if (fresh.isEmpty()) return description
        val body = description.trim()
        return if (body.isEmpty()) fresh.joinToString("\n") else fresh.joinToString("\n") + "\n" + body
    }

    /** Drawn ring radius in metres. Below 5 becomes 5, above 2000 becomes 2000. NaN, infinite and negative stay NaN. */
    fun ringRadiusM(plusMinus2sM: Float): Double {
        val m = plusMinus2sM.toDouble()
        if (!m.isFinite() || m < 0.0) return Double.NaN
        return m.coerceIn(RING_MIN_M, RING_MAX_M)
    }

    /**
     * How many address carries land on each current key, following the chain.
     * [links] are old key to new key from the 476 book. Empty when nothing was carried.
     */
    fun addressChangeCounts(links: List<Pair<Long, Long>>): Map<Long, Int> {
        if (links.isEmpty()) return emptyMap()
        val alias = HashMap<Long, Long>(links.size)
        for ((old, new) in links) alias[old] = new
        fun land(start: Long): Long {
            var cur = start
            val seen = HashSet<Long>()
            repeat(8) {
                if (!seen.add(cur)) return cur
                cur = alias[cur] ?: return cur
            }
            return cur
        }
        val counts = HashMap<Long, Int>()
        for ((_, newKey) in links) {
            val key = land(newKey)
            counts[key] = (counts[key] ?: 0) + 1
        }
        return counts
    }

    private fun serviceLine(uuids: Collection<Int>): String? {
        val ids = uuids.filter { it != 0 }.distinct().sorted()
        if (ids.isEmpty()) return null
        val parts = ids.map { id ->
            BtrxSigTables.service(id) ?: "0x%04X".format(Locale.US, id and 0xFFFF)
        }
        return "Services: " + parts.joinToString(", ")
    }

    private fun rssiLine(last: Int?, max: Int?, reports: Int?): String? {
        val bits = ArrayList<String>(3)
        last?.let { bits += "last $it dBm" }
        max?.let { bits += "max $it dBm" }
        reports?.takeIf { it > 0 }?.let { bits += "$it reports" }
        if (bits.isEmpty()) return null
        return "RSSI " + bits.joinToString(", ")
    }

    private fun knownCategory(category: String?): String? {
        val c = category?.trim().orEmpty()
        if (c.isEmpty() || c.equals(BtrxCategory.UNKNOWN, ignoreCase = true)) return null
        return c
    }

    private fun knownName(raw: String?): String? {
        val cleaned = raw?.let { BtrxSourceLabel.sanitize(it) }?.trim().orEmpty()
        return cleaned.ifEmpty { null }
    }

    private fun advertised(source: BtrxBearingSource, info: BtrxDeviceInfo?): String? {
        info?.name?.let { BtrxSourceLabel.sanitize(it) }?.takeIf { it.isNotEmpty() }?.let { return it }
        val suffix = numberedSuffix(source.uiName)
        val base = stripNumber(source.uiName, suffix)
        if (base.isEmpty() || generated(source, info).any { it == base }) return null
        return base
    }

    /** ` #n` when the stamp is this base, or a generated label, plus that suffix. */
    private fun uniqueness(source: BtrxBearingSource, info: BtrxDeviceInfo?, base: String): String {
        val unique = numberedSuffix(source.uiName)
        if (unique.isEmpty()) return ""
        val stamped = stripNumber(source.uiName, unique)
        if (stamped == base || stamped == BtrxSourceLabel.sanitize(base)) return unique
        if (generated(source, info).any { it == stamped }) return unique
        return ""
    }

    private fun stripNumber(ui: String, suffix: String): String = if (suffix.isEmpty()) ui else ui.removeSuffix(suffix)

    private fun generated(source: BtrxBearingSource, info: BtrxDeviceInfo?): List<String> {
        val full = BtrxCategory.logLabel(source, info)
        val short = BtrxCategory.label(source, info)
        val display = source.displayName
        val names = ArrayList<String>(8)
        names += full; names += short; names += display
        names += BtrxSourceLabel.sanitize(full); names += BtrxSourceLabel.sanitize(short); names += BtrxSourceLabel.sanitize(display)
        val company = if (source.companyId != 0) source.companyId else source.make
        val maker = BtrxMakers.named(company)
        val suffix = BtrxCategory.modelSuffix(source)
        if (maker != null) names += "$maker/$suffix"
        makerCategory(source, info)?.let { names += "$it/$suffix" }
        return names
    }

    /** Maker plus category, maker alone, or category alone. Null when both are unknown. */
    private fun makerCategory(source: BtrxBearingSource, info: BtrxDeviceInfo?): String? {
        val cat = categoryOf(source, info)
        val company = if (source.companyId != 0) source.companyId else source.make
        val maker = BtrxMakers.named(company)
        return when {
            cat != BtrxCategory.UNKNOWN && maker != null -> "$maker $cat"
            cat != BtrxCategory.UNKNOWN -> cat
            maker != null -> maker
            else -> null
        }
    }

    private fun numberedSuffix(ui: String): String {
        val i = ui.lastIndexOf(" #")
        if (i <= 0) return ""
        val n = ui.substring(i + 2)
        if (n.isEmpty() || n.any { !it.isDigit() }) return ""
        return ui.substring(i)
    }
}

/**
 * In-memory path from the label dialog to the map's clue store. [StreamsViewModel] registers
 * [submitter] while it is alive. Rings are drawn by the BTRX overlay and die with the process.
 */
object BtrxDeviceClue {
    data class Draft(
        val title: String,
        val description: String,
        val lat: Double,
        val lon: Double,
        val ringRadiusM: Double,
        /** Raw ±2σ at submit. The CalTopo ring uses this; [ringRadiusM] is the clamped map ring. */
        val plusMinus2sM: Float = Float.NaN,
        val keepIgnored: Boolean = false,
        /** Map-label name (`labelName`) captured at submit. The ring title uses this, not the dialog name. */
        val mapLabel: String = "",
    )

    sealed class Result {
        data object Accepted : Result()
        data object NoFlight : Result()
        data class AskIgnored(val remoteId: String) : Result()
    }

    data class Ring(val lat: Double, val lon: Double, val radiusM: Double)

    @Volatile var submitter: ((Draft) -> Result)? = null

    /** Opens the existing Drone Confirmation path for an ignored flight. */
    @Volatile var reviewIgnored: ((String) -> Unit)? = null

    private val rings = ArrayList<Ring>()

    fun rememberRing(lat: Double, lon: Double, radiusM: Double) {
        if (!lat.isFinite() || !lon.isFinite() || !radiusM.isFinite() || radiusM <= 0.0) return
        synchronized(rings) { rings += Ring(lat, lon, radiusM) }
    }

    fun rings(): List<Ring> = synchronized(rings) { rings.toList() }
}
