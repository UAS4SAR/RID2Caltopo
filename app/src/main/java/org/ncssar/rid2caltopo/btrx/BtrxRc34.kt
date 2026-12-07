package org.ncssar.rid2caltopo.btrx

import kotlin.math.abs

/**
 * RC-34 live cues, mute-table overflow, Samsung 0x42 app links, and honest device labels.
 * Pure: no radio, clock, or UI. Android and iOS share the numbers, strings, and log lines.
 *
 * Device-type confidence (do not widen this):
 * Verified from the Dec 5 and RC-30 logs, plus the ident code already in the app:
 * company 0x0075, mfg subtype 0x42, public address, no name, class unknown is
 * "Samsung device" (60811, 48121, 16663, 48653). 0x42 is not a phone. Apple Continuity
 * types 0x10, 0x0C, 0x05, and 0x0F are phones and 0x09 is a computer (same as bb_ident.c).
 * GAP appearance category phone (value ushr 6 == 1, 0x0040) is a phone. Bearing class 1
 * is phone and class 6 is computer (pod kind 5 maps to class 6). Company 0x02E1, or an
 * advertised or UI name containing victron, connie, or rngssl, is
 * "Victron Energy, likely charger or battery". Company 0x03B1, or a name containing
 * otodata, is "Otodata, likely appliance". Another known maker (makeName or the company
 * catalog) with no further evidence is "<maker> device". Another appliance-name keyword
 * is "<maker>, likely appliance", or "<advertised name>, likely appliance" when only an
 * advertised name is known. Service UUIDs 0xFE2C, 0xFEF3, and 0xFCF1 with company 0 and
 * no advertised name and no makeName are "device with an Android service id" (not checked
 * against a SIG table). A generated UI label does not count as a name.
 * Guessed, and not used to invent a phone: TX power, rotation cadence, and GAP categories
 * clock, display, and remote control (appearance ushr 6 in {4, 5, 6}) as appliance evidence.
 * Find My 0x12's phone/tag nibble is not on [BtrxBearingSource] (only the first manufacturer
 * byte is), so 0x12 alone is not a phone.
 */
object BtrxRc34 {
    const val LIVE_MS = 5_000L
    const val DROP_MS = 8_000L
    const val LIVE_US = LIVE_MS * 1_000L
    const val DROP_US = DROP_MS * 1_000L
    const val LINK_QUIET_MIN_MS = 2_000L
    const val LINK_QUIET_MAX_MS = 30_000L
    const val LINK_RSSI_DB = 10
    const val LINK_CONFIRM_REPORTS = 3
    const val LINK_CONFIRM_MS = 3_000L
    const val OVERLAP_MS = 1_000L
    const val NEW_SINCE_MAX = 3

    const val HEARD_NO_DIRECTION = "Heard, no direction yet"
    const val SAMSUNG_DEVICE = "Samsung device"
    const val APPLE_DEVICE = "Apple device"
    const val VICTRON_DEVICE = "Victron Energy device"
    const val SAMSUNG_PHONE = "Samsung, likely phone"
    const val APPLE_PHONE = "Apple, likely phone"
    const val APPLE_COMPUTER = "Apple, likely computer"
    const val SAMSUNG_APPLIANCE = "Samsung, likely appliance"
    const val VICTRON_CHARGER = "Victron Energy, likely charger or battery"
    const val OTODATA_APPLIANCE = "Otodata, likely appliance"
    const val ANDROID_SERVICE = "device with an Android service id"
    const val UNKNOWN_DEVICE = "unknown device"

    /** Apple Continuity types bb_ident.c already treats as a phone. Not Samsung 0x42. */
    val APPLE_PHONE_TYPES = setOf(0x10, 0x0C, 0x05, 0x0F)
    const val APPLE_COMPUTER_TYPE = 0x09

    /** GAP appearance category (`value ushr 6`). Phone is verified. Clock, display, and remote control are a guess. */
    const val APPEARANCE_PHONE = 1
    const val APPEARANCE_COMPUTER = 2
    private val GUESSED_APPLIANCE_APPEARANCE = setOf(4, 5, 6)

    enum class DeviceKind {
        SAMSUNG,
        APPLE,
        VICTRON,
        SAMSUNG_PHONE,
        APPLE_PHONE,
        APPLE_COMPUTER,
        SAMSUNG_APPLIANCE,
        VICTRON_CHARGER,
        OTODATA_APPLIANCE,
        ANDROID_SERVICE,
        UNKNOWN,
    }

    /**
     * Hide a source only when the app asked to mute or ignore it. STEER bit 5 means some
     * source is muted on the pod. A full 8-slot table does not mute a source the app did
     * not ask to hide. [appOnly] is an overflow of a mute the app did ask for: still hidden,
     * and the existing overflow warning still applies.
     */
    data class MuteHide(val hidden: Boolean, val appOnly: Boolean, val keepLog: String?)

    fun appRequestedMute(appAsked: Boolean, steerBit5: Boolean, muteTableFull: Boolean, srcId: Int = 0): MuteHide {
        if (!appAsked) {
            val log = if (steerBit5) "BBMUTE keep src=$srcId bit5=1 asked=0" else null
            return MuteHide(hidden = false, appOnly = false, keepLog = log)
        }
        return MuteHide(hidden = true, appOnly = muteTableFull, keepLog = null)
    }

    fun treatSteerMutedBit(appAsked: Boolean, steerBit5: Boolean, muteTableFull: Boolean, srcId: Int = 0): MuteHide =
        appRequestedMute(appAsked, steerBit5, muteTableFull, srcId)

    fun ageMs(nowUs: Long, thenUs: Long): Long = ((nowUs - thenUs) / 1_000L).coerceAtLeast(0L)

    /** Live ray / strongest marker / current list row. Age is milliseconds. */
    fun live(ageMs: Long): Boolean = ageMs in 0..LIVE_MS

    /** Still a current direction or a grey ray. After this, the live ray is dropped. */
    fun current(ageMs: Long): Boolean = ageMs in 0..DROP_MS

    enum class RayStyle { LIVE, GREY, DROPPED }

    fun rayStyle(ageMs: Long): RayStyle = when {
        ageMs < 0 -> RayStyle.DROPPED
        ageMs <= LIVE_MS -> RayStyle.LIVE
        ageMs <= DROP_MS -> RayStyle.GREY
        else -> RayStyle.DROPPED
    }

    /**
     * Loudest source heard in the last [LIVE_MS]. Tie: most recent last hear, then key.
     * A source last heard 25–60 s ago does not keep the marker.
     */
    fun strongestSource(sources: List<BtrxBearingSource>, nowUs: Long): BtrxBearingSource? =
        sources.filter { s ->
            !s.ignored && !s.superseded && !s.ownSuspect &&
                !appRequestedMute(s.muted, steerBit5 = false, muteTableFull = false, s.srcId).hidden &&
                ageMs(nowUs, s.lastHeardUs) <= LIVE_MS &&
                s.lastRssiDbm != null
        }.maxWithOrNull(
            compareBy<BtrxBearingSource> { it.lastRssiDbm!! }.thenBy { it.lastHeardUs }.thenBy { it.key },
        )

    data class DeviceProfile(
        val companyId: Int = 0,
        val makeName: String? = null,
        val uiName: String = "",
        val advertisedName: String? = null,
        val modelKind: Int = 0,
        val model: Int = 0,
        val serviceUuids: Set<Int> = emptySet(),
        val appearance: Int? = null,
        val txPower: Int? = null,
        val addrType: Int = 0xFF,
        /** Bearing class (0 unknown, 1 phone, 6 computer). */
        val devClass: Int = 0,
        /** Public and stable versus random. Not enough, by itself, to call it a phone. */
        val rotating: Boolean = false,
    )

    fun profile(source: BtrxBearingSource, info: BtrxDeviceInfo? = null) = DeviceProfile(
        companyId = if (source.companyId != 0) source.companyId else source.make,
        makeName = source.makeName,
        uiName = source.uiName,
        advertisedName = info?.name,
        modelKind = source.modelKind,
        model = source.model,
        serviceUuids = info?.serviceData?.map { it.uuid16 }?.filter { it != 0 }?.toSet() ?: emptySet(),
        appearance = info?.appearance,
        txPower = info?.txPower,
        addrType = source.addrType,
        devClass = source.devClass,
        rotating = randomAddr(source.addrType),
    )

    fun deviceKind(profile: DeviceProfile): String {
        val ui = profile.uiName.takeIf { it.isNotEmpty() }
        val advertised = profile.advertisedName?.takeIf { it.isNotEmpty() }
        val hay = listOfNotNull(ui, advertised).joinToString("\n")
        fun has(needle: String) = hay.contains(needle, ignoreCase = true)
        if (profile.companyId == BtrxRc33.COMPANY_VICTRON || has("victron") || has("connie") || has("rngssl")) {
            return VICTRON_CHARGER
        }
        val maker = resolvedMaker(profile)
        val category = profile.appearance?.ushr(6)
        val guessedAppliance = category != null && category in GUESSED_APPLIANCE_APPEARANCE
        val applianceWord = BtrxRc33.APPLIANCE_WORDS.any { has(it) }
        val otodata = profile.companyId == BtrxRc33.COMPANY_OTODATA || has("otodata")
        val appliance = otodata || applianceWord || guessedAppliance
        val samsung = maker == "Samsung" || profile.companyId == BtrxRc33.COMPANY_SAMSUNG
        val apple = maker == "Apple" || profile.companyId == BtrxRc33.COMPANY_APPLE
        if (appliance && samsung) return SAMSUNG_APPLIANCE
        if (otodata) return OTODATA_APPLIANCE
        if (appliance && !maker.isNullOrEmpty() && maker != "Samsung" && maker != "Victron Energy") {
            return "$maker, likely appliance"
        }
        if (appliance && advertised != null) return "$advertised, likely appliance"
        val appleMfg = apple && profile.modelKind == BtrxIdentText.MODEL_MFG_TYPE
        val applePhone = appleMfg && (profile.model and 0xFF) in APPLE_PHONE_TYPES
        val appleComputer = appleMfg && (profile.model and 0xFF) == APPLE_COMPUTER_TYPE
        val phone = category == APPEARANCE_PHONE || applePhone || profile.devClass == 1
        val computer = category == APPEARANCE_COMPUTER || appleComputer || profile.devClass == 6
        if (computer && apple) return APPLE_COMPUTER
        if (phone && samsung) return SAMSUNG_PHONE
        if (phone && apple) return APPLE_PHONE
        if (samsung) return SAMSUNG_DEVICE
        if (apple) return APPLE_DEVICE
        if (maker == "Victron Energy") return VICTRON_DEVICE
        if (!maker.isNullOrEmpty()) return "$maker device"
        // uiName is not a name here: a generated label (@J0hLX-/0xFCF1-5) or a placeholder must not block this.
        val androidService = profile.companyId == 0 && advertised == null && profile.makeName.isNullOrEmpty() &&
            profile.serviceUuids.any { it in BtrxRc33.GOOGLE_SERVICE_UUIDS }
        if (androidService) return ANDROID_SERVICE
        return UNKNOWN_DEVICE
    }

    fun classify(profile: DeviceProfile): DeviceKind = when (deviceKind(profile)) {
        SAMSUNG_DEVICE -> DeviceKind.SAMSUNG
        APPLE_DEVICE -> DeviceKind.APPLE
        VICTRON_DEVICE -> DeviceKind.VICTRON
        SAMSUNG_PHONE -> DeviceKind.SAMSUNG_PHONE
        APPLE_PHONE -> DeviceKind.APPLE_PHONE
        APPLE_COMPUTER -> DeviceKind.APPLE_COMPUTER
        SAMSUNG_APPLIANCE -> DeviceKind.SAMSUNG_APPLIANCE
        VICTRON_CHARGER -> DeviceKind.VICTRON_CHARGER
        OTODATA_APPLIANCE -> DeviceKind.OTODATA_APPLIANCE
        ANDROID_SERVICE -> DeviceKind.ANDROID_SERVICE
        else -> DeviceKind.UNKNOWN
    }

    fun deviceLabel(kind: DeviceKind): String = when (kind) {
        DeviceKind.SAMSUNG -> SAMSUNG_DEVICE
        DeviceKind.APPLE -> APPLE_DEVICE
        DeviceKind.VICTRON -> VICTRON_DEVICE
        DeviceKind.SAMSUNG_PHONE -> SAMSUNG_PHONE
        DeviceKind.APPLE_PHONE -> APPLE_PHONE
        DeviceKind.APPLE_COMPUTER -> APPLE_COMPUTER
        DeviceKind.SAMSUNG_APPLIANCE -> SAMSUNG_APPLIANCE
        DeviceKind.VICTRON_CHARGER -> VICTRON_CHARGER
        DeviceKind.OTODATA_APPLIANCE -> OTODATA_APPLIANCE
        DeviceKind.ANDROID_SERVICE -> ANDROID_SERVICE
        DeviceKind.UNKNOWN -> UNKNOWN_DEVICE
    }

    /** makeName, else the company catalog (short name, or "0x1234" when the id is not in the table). */
    private fun resolvedMaker(profile: DeviceProfile): String? {
        val advertised = profile.advertisedName
        if (profile.companyId == BtrxRc33.COMPANY_SAMSUNG ||
            profile.makeName.equals("Samsung", ignoreCase = true) ||
            profile.uiName.startsWith("Samsung", ignoreCase = true) ||
            advertised?.startsWith("Samsung", ignoreCase = true) == true
        ) return "Samsung"
        if (profile.companyId == BtrxRc33.COMPANY_APPLE ||
            profile.makeName.equals("Apple", ignoreCase = true) ||
            profile.uiName.startsWith("Apple", ignoreCase = true) ||
            advertised?.startsWith("Apple", ignoreCase = true) == true
        ) return "Apple"
        if (profile.companyId == BtrxRc33.COMPANY_VICTRON) return "Victron Energy"
        if (!profile.makeName.isNullOrEmpty()) return profile.makeName
        if (profile.companyId != 0) return BtrxMakers.maker(profile.companyId)
        return null
    }

    /** Toast label with the device-kind suffix. An unknown kind adds nothing. */
    fun toastName(label: String, kind: String): String =
        if (kind.isEmpty() || kind == UNKNOWN_DEVICE) label else "$label · $kind"

    /**
     * One end of an app-side Samsung 0x42 rotation check. Times are milliseconds.
     * [reports] is the hear times used for the 1 s overlap test. [reportCount] confirms the link.
     */
    data class LinkEnd(
        val srcId: Int,
        val key: Long = srcId.toLong(),
        val companyId: Int = 0,
        val modelKind: Int = 0,
        val model: Int = 0,
        val addrType: Int = 0xFF,
        val serviceUuid: Int = 0,
        val appearance: Int? = null,
        val names: List<String> = emptyList(),
        val firstMs: Long = 0L,
        val lastMs: Long = 0L,
        val rssi: Int? = null,
        val reportCount: Int = 1,
        val reportsMs: List<Long> = emptyList(),
        val short: String = srcId.toString(),
    )

    data class RotationLink(
        val id: Int,
        val oldKey: Long,
        val newKey: Long,
        val oldSrc: Int,
        val newSrc: Int,
        val oldShort: String,
        val newShort: String,
        val confidence: Int,
        val confirmed: Boolean,
        val log: String,
    )

    fun linkLog(id: Int, oldShort: String, newShort: String, confidence: Int) =
        "BBLINK app L=$id Samsung/0x42 old=$oldShort new=$newShort conf=$confidence reason=short_burst"

    /**
     * App-side only. Public addresses with different src ids never link (the C linker
     * already refuses addr_type 0). Overlapping hears never link. A quiet gap of 2–30 s,
     * RSSI within 10 dB, and a random address on at least one side may link. Confirmed
     * after 3 reports or 3 s on the new source, whichever comes first.
     */
    fun rotationLink(a: LinkEnd, b: LinkEnd): RotationLink? {
        if (a.srcId == 0 || b.srcId == 0 || a.srcId == b.srcId) return null
        if (!linkCandidate(a, b)) return null
        if (publicAddr(a.addrType) && publicAddr(b.addrType)) return null
        if (overlaps(a, b)) return null
        val forward = linkDirection(a, b)
        val backward = linkDirection(b, a)
        return forward ?: backward
    }

    fun confirmedLinks(sources: List<BtrxBearingSource>, nowUs: Long): List<RotationLink> {
        val ends = sources.filter { !it.superseded && it.srcId != 0 }.map { linkEnd(it, nowUs) }
        val out = ArrayList<RotationLink>()
        for (i in ends.indices) {
            for (j in i + 1 until ends.size) {
                val link = rotationLink(ends[i], ends[j]) ?: continue
                if (link.confirmed) out += link
            }
        }
        return out
    }

    /** Keys of a confirmed successor whose predecessor the app muted or ignored. A focused successor stays. */
    fun muteFollowKeys(sources: List<BtrxBearingSource>, nowUs: Long, focusKey: Long = 0L): Set<Long> {
        val byKey = sources.associateBy { it.key }
        val hide = LinkedHashSet<Long>()
        for (link in confirmedLinks(sources, nowUs)) {
            val old = byKey[link.oldKey] ?: continue
            if (link.newKey == focusKey) continue
            val asked = old.ignored || appRequestedMute(old.muted, false, false, old.srcId).hidden
            if (asked) hide += link.newKey
        }
        return hide
    }

    /** Place each confirmed successor immediately after its predecessor. */
    fun groupLinked(ranked: List<BtrxBearingSource>, nowUs: Long): List<BtrxBearingSource> {
        val links = confirmedLinks(ranked, nowUs)
        if (links.isEmpty()) return ranked
        val out = ranked.toMutableList()
        for (link in links) {
            val newIdx = out.indexOfFirst { it.key == link.newKey }
            val oldIdx = out.indexOfFirst { it.key == link.oldKey }
            if (newIdx < 0 || oldIdx < 0 || newIdx == oldIdx + 1) continue
            val item = out.removeAt(newIdx)
            val at = out.indexOfFirst { it.key == link.oldKey }
            if (at >= 0) out.add(at + 1, item)
        }
        return out
    }

    /**
     * Radio-link and "others are ignored" quiet reasons win over the short RC-34 sentence.
     * The longer "others still heard" sentence does not: the focus line uses the short form.
     */
    fun priorityQuiet(
        reason: String?,
        deskConnected: Boolean = false,
        droneConnected: Boolean = false,
        reportsIgnored: Boolean = false,
    ): String? {
        if (reason == null) return null
        if (reason.startsWith("No reports from the Drone Pod")) {
            return BtrxRc39Display.omitQuietBanner(reason, deskConnected, droneConnected, reportsIgnored)
        }
        if (reason.startsWith("Quiet for ")) return reason
        if (reason.startsWith("Only this one is quiet") && reason.contains("the Drone Pod still hears")) return reason
        return null
    }

    fun quietLine(label: String, quietMs: Long, othersLive: Boolean, newSince: List<String>): String {
        val q = BtrxQuietReason.clockMs(quietMs)
        if (!othersLive) return "$label went quiet ($q). Nothing else is being heard."
        val base = "$label went quiet ($q). Others are still heard — it may have changed address."
        val extra = newSince.distinct().take(NEW_SINCE_MAX)
        if (extra.isEmpty()) return base
        return base + " New since: " + extra.joinToString(", ")
    }

    /**
     * Focused where-next line. After [DROP_MS] the direction and the estimate sentence
     * give way to the short quiet cue. A winning radio or ignored reason is passed in
     * already worded by [BtrxQuietReason].
     */
    fun focusLine(
        source: BtrxBearingSource,
        sources: List<BtrxBearingSource>,
        yawDeg: Double?,
        nowUs: Long,
        priority: String? = null,
    ): String? {
        val quietMs = ageMs(nowUs, source.lastHeardUs)
        if (quietMs > DROP_MS) {
            if (priority != null) return priority
            return quietLine(
                source.uiName,
                quietMs,
                othersLive(source, sources, nowUs),
                newSinceLabels(source, sources, nowUs),
            )
        }
        return BtrxRc33.whereNext(source, yawDeg, nowUs)
    }

    fun othersLive(source: BtrxBearingSource, sources: List<BtrxBearingSource>, nowUs: Long): Boolean =
        sources.any {
            it.key != source.key && !it.superseded && !it.ignored &&
                ageMs(nowUs, it.lastHeardUs) <= LIVE_MS
        }

    fun newSinceLabels(source: BtrxBearingSource, sources: List<BtrxBearingSource>, nowUs: Long): List<String> {
        val linked = confirmedLinks(sources, nowUs).filter { it.oldKey == source.key }.map { it.newKey }.toSet()
        val labels = ArrayList<String>()
        for (s in sources.sortedBy { it.firstHeardUs }) {
            if (s.key == source.key || s.superseded) continue
            if (s.firstHeardUs <= source.lastHeardUs) continue
            val engine = source.logicalId != 0 && s.logicalId == source.logicalId
            val same = sameMake(source, s) || samsung42(linkEnd(s, nowUs))
            if (s.key in linked || engine || same) labels += s.uiName
        }
        return labels.distinct().take(NEW_SINCE_MAX)
    }

    /**
     * What the UI would show for one instant. [headingDeg] is the aircraft heading used
     * when a sample does not carry its own. Sector text comes from that heading.
     */
    data class ReplaySample(
        val tMs: Long,
        val srcId: Int,
        val label: String,
        val company: Int,
        val mfg0: Int,
        val addrType: Int,
        val rssi: Int?,
        val rayDeg: Double?,
        val halfWidth: Double?,
        val lastHeardAgeMs: Long,
        val appAskedMute: Boolean,
        val steerBit5: Boolean,
        val muteTableFull: Boolean,
        val headingDeg: Double? = null,
        val effectiveReports: Float = 1f,
        val ambiguous: Boolean = false,
        val serviceUuid: Int = 0,
        val appearance: Int? = null,
        val advertisedName: String? = null,
        val devClass: Int = 0,
        val hearTimesMs: List<Long> = emptyList(),
    )

    data class ReplayView(
        val srcId: Int,
        val hidden: Boolean,
        val cue: String?,
        val strongest: Boolean,
        val kind: String,
        val toastEligible: Boolean,
        val appLink: Boolean,
        val keepDespiteBit5: Boolean,
    )

    fun replay(samples: List<ReplaySample>, headingDeg: Double? = null): List<ReplayView> {
        val hides = samples.map { s ->
            appRequestedMute(s.appAskedMute, s.steerBit5, s.muteTableFull, s.srcId)
        }
        val ends = samples.map { sampleEnd(it) }
        val linked = HashSet<Int>()
        for (i in ends.indices) {
            for (j in i + 1 until ends.size) {
                val link = rotationLink(ends[i], ends[j]) ?: continue
                if (!link.confirmed) continue
                linked += link.oldSrc
                linked += link.newSrc
            }
        }
        val strongestIndex = samples.indices.filter { i ->
            !hides[i].hidden && samples[i].lastHeardAgeMs <= LIVE_MS && samples[i].rssi != null
        }.maxWithOrNull(
            compareBy<Int> { samples[it].rssi!! }.thenBy { -samples[it].lastHeardAgeMs }.thenBy { samples[it].srcId },
        )
        return samples.mapIndexed { index, s ->
            val hide = hides[index]
            val heading = s.headingDeg ?: headingDeg
            val cue = if (hide.hidden) null else replayCue(s, heading)
            ReplayView(
                srcId = s.srcId,
                hidden = hide.hidden,
                cue = cue,
                strongest = index == strongestIndex,
                kind = deviceKind(sampleProfile(s)),
                toastEligible = !hide.hidden && s.lastHeardAgeMs <= LIVE_MS,
                appLink = s.srcId in linked,
                keepDespiteBit5 = hide.keepLog != null,
            )
        }
    }

    private fun replayCue(s: ReplaySample, heading: Double?): String? {
        val nowUs = s.lastHeardAgeMs * 1_000L
        val ray = s.rayDeg?.let { deg ->
            BtrxBearingRay(0.0, 0.0, deg.toFloat(), (s.halfWidth ?: 10.0).toFloat(), 400f, null, 0L, s.ambiguous)
        }
        val source = BtrxBearingSource(
            index = 0, key = s.srcId.toLong(), shortId = s.label, provisional = false, devClass = s.devClass,
            rgb = 0, flags = 0, firstHeardUs = 0L, lastHeardUs = 0L, reportsIn = 1, reportsUsed = 1,
            reportsInWindow = 1, peakAlpha = 1f, estimate = null, latestRay = ray, srcId = s.srcId,
            companyId = s.company, modelKind = BtrxIdentText.MODEL_MFG_TYPE, model = s.mfg0,
            effectiveReports = s.effectiveReports, shortLabel = s.label,
        )
        return BtrxDirectionCue.line(source, heading, nowUs)
    }

    private fun sampleProfile(s: ReplaySample) = DeviceProfile(
        companyId = s.company,
        uiName = s.label,
        advertisedName = s.advertisedName,
        modelKind = if (s.mfg0 != 0) BtrxIdentText.MODEL_MFG_TYPE else 0,
        model = s.mfg0,
        serviceUuids = if (s.serviceUuid == 0) emptySet() else setOf(s.serviceUuid),
        appearance = s.appearance,
        addrType = s.addrType,
        devClass = s.devClass,
        rotating = randomAddr(s.addrType),
    )

    private fun sampleEnd(s: ReplaySample): LinkEnd {
        val heard = s.tMs - s.lastHeardAgeMs
        return LinkEnd(
            srcId = s.srcId, companyId = s.company, modelKind = BtrxIdentText.MODEL_MFG_TYPE, model = s.mfg0,
            addrType = s.addrType, serviceUuid = s.serviceUuid, appearance = s.appearance,
            names = listOfNotNull(s.label, s.advertisedName), firstMs = heard, lastMs = heard, rssi = s.rssi,
            reportCount = 1, reportsMs = s.hearTimesMs.ifEmpty { listOf(heard) }, short = s.label,
        )
    }

    private fun linkEnd(s: BtrxBearingSource, nowUs: Long) = LinkEnd(
        srcId = s.srcId,
        key = s.key,
        companyId = if (s.companyId != 0) s.companyId else s.make,
        modelKind = s.modelKind,
        model = s.model,
        addrType = s.addrType,
        names = listOfNotNull(s.uiName.takeIf { it.isNotEmpty() }, s.makeName),
        firstMs = s.firstHeardUs / 1_000L,
        lastMs = s.lastHeardUs / 1_000L,
        rssi = s.lastRssiDbm,
        reportCount = maxOf(s.reportsUsed, s.reportsIn),
        reportsMs = listOf(s.firstHeardUs / 1_000L, s.lastHeardUs / 1_000L),
        short = s.shortId.ifEmpty { s.srcId.toString() },
    )

    private fun randomAddr(addrType: Int): Boolean = addrType == 1 || addrType == 2 || addrType == 3
    private fun publicAddr(addrType: Int): Boolean = addrType == 0

    private fun samsungish(e: LinkEnd): Boolean =
        e.companyId == BtrxRc33.COMPANY_SAMSUNG || e.names.any { it.startsWith("Samsung", true) }

    private fun has42(e: LinkEnd): Boolean =
        e.modelKind == BtrxIdentText.MODEL_MFG_TYPE && (e.model and 0xFF) == 0x42

    private fun samsung42(e: LinkEnd): Boolean = samsungish(e) && has42(e)

    private fun sameMake(a: BtrxBearingSource, b: BtrxBearingSource): Boolean {
        val ca = if (a.companyId != 0) a.companyId else a.make
        val cb = if (b.companyId != 0) b.companyId else b.make
        return ca != 0 && ca == cb
    }

    private fun linkCandidate(a: LinkEnd, b: LinkEnd): Boolean {
        if (!samsungish(a) || !samsungish(b)) return false
        val a42 = has42(a)
        val b42 = has42(b)
        if (a42 || b42) return a42 && b42
        return a.serviceUuid != 0 && a.serviceUuid == b.serviceUuid &&
            a.appearance != null && a.appearance == b.appearance
    }

    private fun overlaps(a: LinkEnd, b: LinkEnd): Boolean {
        val a0 = minOf(a.firstMs, a.lastMs)
        val a1 = maxOf(a.firstMs, a.lastMs)
        val b0 = minOf(b.firstMs, b.lastMs)
        val b1 = maxOf(b.firstMs, b.lastMs)
        val gap = when {
            a1 < b0 -> b0 - a1
            b1 < a0 -> a0 - b1
            else -> 0L
        }
        if (gap <= OVERLAP_MS) return true
        for (t in a.reportsMs) for (u in b.reportsMs) if (abs(t - u) <= OVERLAP_MS) return true
        return false
    }

    private fun linkDirection(old: LinkEnd, new: LinkEnd): RotationLink? {
        val gap = new.firstMs - old.lastMs
        if (gap < LINK_QUIET_MIN_MS || gap > LINK_QUIET_MAX_MS) return null
        val oldRssi = old.rssi ?: return null
        val newRssi = new.rssi ?: return null
        if (abs(newRssi - oldRssi) > LINK_RSSI_DB) return null
        if (!randomAddr(new.addrType) && !randomAddr(old.addrType)) return null
        val span = (new.lastMs - new.firstMs).coerceAtLeast(0L)
        val confirmed = new.reportCount >= LINK_CONFIRM_REPORTS || span >= LINK_CONFIRM_MS
        val conf = new.reportCount.coerceAtLeast(if (confirmed) 1 else 0)
        return RotationLink(
            id = old.srcId,
            oldKey = old.key,
            newKey = new.key,
            oldSrc = old.srcId,
            newSrc = new.srcId,
            oldShort = old.short,
            newShort = new.short,
            confidence = conf,
            confirmed = confirmed,
            log = linkLog(old.srcId, old.short, new.short, conf),
        )
    }
}
