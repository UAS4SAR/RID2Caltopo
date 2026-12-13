package org.ncssar.rid2caltopo.btrx

import kotlin.math.roundToInt

/**
 * RC-33 flight-screen and IMU-dropout policy. Pure: no radio, clock, prefs, or UI.
 * Android and iOS share the ids, numbers, strings, and log lines. Recording policy
 * itself stays in [org.ncssar.rid2caltopo.video.RecordingMarkerPolicy].
 *
 * Google 16-bit service UUIDs 0xFE2C, 0xFEF3, and 0xFCF1 are the values in the RC-33
 * contract. This repo has no Bluetooth SIG assigned-number table to check them against.
 */
object BtrxRc33 {
    const val HOLD_MS = 10_000L
    const val STRIP_SUPPRESS_MS = 300_000L
    const val NEW_TOAST_MS = 4_000L
    const val NEW_TOAST_GAP_MS = 20_000L
    const val STRONG_US = 10_000_000L
    const val FRESH_US = 30_000_000L
    const val OLD_US = BtrxFreshness.MAX_AGE_US
    /** Unused. Nearby order no longer re-sorts on a timer (build 472). */
    const val RESORT_US = 3_000_000L
    const val TREND_GAP_US = 10_000_000L
    const val TREND_DB = 3

    const val SHEET_TITLE = "BTRX status"
    const val SIGNALS_LIST = "Signals list"
    const val SHOW_SIGNALS = "Show signals list"
    const val HIDE_SIGNALS = "Hide signals list"
    const val OPEN_DESK = "Open Desk Pod screen"
    const val HIDE_MENU = "Mute…"
    const val PINPOINT = "Pinpoint"
    const val PINPOINT_THIS = "Pinpoint this"
    const val FOCUS = "Focus"
    /** Nearby row mute. The Scan/Ignore listen toggle uses its own labels. */
    const val IGNORE = "Mute"
    const val STRONGEST = "strongest"
    const val CLEAR_FOCUS = "Clear focus"
    const val NEW_SIGNAL = "New signal: "

    const val RULE_HIDE_APPLE = "hide_apple"
    const val RULE_HIDE_SAMSUNG = "hide_samsung"
    const val RULE_HIDE_APPLIANCES = "hide_appliances"
    const val RULE_ANDROID_SEARCH = "android_search"
    const val RULE_IPHONE_SEARCH = "iphone_search"

    const val LABEL_HIDE_APPLE = "Mute Apple"
    const val LABEL_HIDE_SAMSUNG = "Mute Samsung"
    const val LABEL_HIDE_APPLIANCES = "Mute chargers, cameras and appliances"
    const val LABEL_ANDROID_SEARCH = "Searching for an Android: hide Apple"
    const val LABEL_IPHONE_SEARCH = "Searching for an iPhone: hide Android"

    const val COMPANY_APPLE = 0x004C
    const val COMPANY_SAMSUNG = 0x0075
    const val COMPANY_GOOGLE = 0x00E0
    const val COMPANY_VICTRON = 0x02E1
    const val COMPANY_OTODATA = 0x03B1

    /** Not checked against a SIG table in this repo. */
    val GOOGLE_SERVICE_UUIDS = setOf(0xFE2C, 0xFEF3, 0xFCF1)

    /** Stale prefs from before build 466. Deleted on launch; nothing writes them. */
    const val STALE_KEY_RULES = "btrx.ignore.rules"
    const val STALE_KEY_ROWS = "btrx.ignore.rows"

    val APPLIANCE_WORDS = listOf(
        "charger", "connie", "ring", "rngssl", "camera", "cam-", "doorbell", "refrigerator",
        "fridge", "washer", "dryer", "oven", "dishwasher", "tv", "roku", "victron", "otodata",
        "mocreo", "thermostat",
    )

    data class HideRule(
        val id: String,
        val label: String,
        val companies: Set<Int> = emptySet(),
        val namePrefixes: List<String> = emptyList(),
        val nameContains: List<String> = emptyList(),
        val serviceIds: Set<Int> = emptySet(),
        /** GAP appearance category (`value ushr 6`). No preset sets one. */
        val appearanceCategory: Int? = null,
    )

    val PRESETS = listOf(
        HideRule(RULE_HIDE_APPLE, LABEL_HIDE_APPLE, companies = setOf(COMPANY_APPLE), namePrefixes = listOf("Apple")),
        HideRule(RULE_HIDE_SAMSUNG, LABEL_HIDE_SAMSUNG, companies = setOf(COMPANY_SAMSUNG), namePrefixes = listOf("Samsung")),
        HideRule(
            RULE_HIDE_APPLIANCES, LABEL_HIDE_APPLIANCES,
            companies = setOf(COMPANY_VICTRON, COMPANY_OTODATA),
            nameContains = APPLIANCE_WORDS,
        ),
        HideRule(RULE_ANDROID_SEARCH, LABEL_ANDROID_SEARCH, companies = setOf(COMPANY_APPLE), namePrefixes = listOf("Apple")),
        HideRule(
            RULE_IPHONE_SEARCH, LABEL_IPHONE_SEARCH,
            companies = setOf(COMPANY_SAMSUNG, COMPANY_GOOGLE),
            serviceIds = GOOGLE_SERVICE_UUIDS,
        ),
    )

    fun preset(id: String): HideRule? = PRESETS.firstOrNull { it.id == id }

    data class Advertised(val name: String? = null, val serviceIds: Set<Int> = emptySet(), val appearance: Int? = null)

    data class Subject(
        val key: Long,
        val srcId: Int,
        val logicalId: Int,
        val shortId: String,
        val uiName: String,
        val companyIds: Set<Int>,
        val advertisedName: String?,
        val serviceIds: Set<Int>,
        val appearance: Int?,
        val focused: Boolean,
        val lastRssiDbm: Int?,
        val ignored: Boolean,
        val superseded: Boolean,
    )

    fun subject(source: BtrxBearingSource, focused: Boolean, advertised: Advertised = Advertised()): Subject {
        val companies = LinkedHashSet<Int>()
        if (source.companyId != 0) companies += source.companyId
        if (source.make != 0) companies += source.make
        return Subject(
            key = source.key, srcId = source.srcId, logicalId = source.logicalId, shortId = source.shortId,
            uiName = source.uiName, companyIds = companies, advertisedName = advertised.name,
            serviceIds = advertised.serviceIds, appearance = advertised.appearance, focused = focused,
            lastRssiDbm = source.lastRssiDbm, ignored = source.ignored, superseded = source.superseded,
        )
    }

    fun matches(rule: HideRule, subject: Subject): Boolean {
        if (subject.companyIds.any { it in rule.companies }) return true
        val names = listOfNotNull(subject.uiName.takeIf { it.isNotEmpty() }, subject.advertisedName?.takeIf { it.isNotEmpty() })
        if (rule.namePrefixes.any { prefix -> names.any { it.startsWith(prefix, ignoreCase = true) } }) return true
        if (rule.nameContains.any { word -> names.any { it.contains(word, ignoreCase = true) } }) return true
        if (subject.serviceIds.any { it in rule.serviceIds }) return true
        val category = rule.appearanceCategory ?: return false
        val appearance = subject.appearance ?: return false
        return (appearance ushr 6) == category
    }

    fun matchesAny(rulesOn: Set<String>, subject: Subject, extra: List<HideRule> = emptyList()): Boolean {
        val rules = PRESETS.filter { it.id in rulesOn } + extra
        return rules.any { matches(it, subject) }
    }

    data class RowIgnore(val srcId: Int, val logicalId: Int) {
        /** Src is required. A stored logical id must also match. Logical-only rows (src 0) never match. */
        fun matches(srcId: Int, logicalId: Int): Boolean {
            if (this.srcId == 0 || this.srcId != srcId) return false
            if (this.logicalId != 0 && this.logicalId != logicalId) return false
            return true
        }

        fun encode(): String = when {
            srcId != 0 && logicalId != 0 -> "src:$srcId+logical:$logicalId"
            srcId != 0 -> "src:$srcId"
            else -> "logical:$logicalId"
        }
    }

    fun decodeRow(token: String): RowIgnore? {
        val src = token.substringAfter("src:", "").substringBefore("+").toIntOrNull()
        val logical = token.substringAfter("logical:", "").substringBefore("+").toIntOrNull()
        if (token.startsWith("src:") && src != null && token.contains("+logical:") && logical != null) {
            return RowIgnore(src, logical)
        }
        if (token.startsWith("src:") && src != null && !token.contains("logical:")) return RowIgnore(src, 0)
        if (token.startsWith("logical:") && logical != null) return RowIgnore(0, logical)
        return null
    }

    fun rowToken(srcId: Int, logicalId: Int): String? =
        if (srcId == 0 && logicalId == 0) null else RowIgnore(srcId, logicalId).encode()

    data class IgnoreState(val rules: Set<String> = emptySet(), val rows: Set<String> = emptySet(), val sessionKeys: Set<Long> = emptySet()) {
        /**
         * Always 0. Session mutes are not restored; Scan clears them, and Clear mutes is the pod undo.
         */
        val restoreCount: Int get() = 0
        fun rowMatches(srcId: Int, logicalId: Int, key: Long): Boolean {
            if (key in sessionKeys) return true
            return rows.any { decodeRow(it)?.matches(srcId, logicalId) == true }
        }
    }

    data class HideDecision(val hideKeys: Set<Long>, val rowSrc: Set<Int>, val rowLogical: Set<Int>, val ruleSrc: Set<Int>, val ruleLogical: Set<Int>, val logs: List<String>)

    /**
     * Keys to drop from map shading. A focused source that a rule would hide stays
     * drawn; that case logs once per focus key.
     */
    fun decide(
        subjects: List<Subject>,
        state: IgnoreState,
        focusKey: Long,
        exemptSrc: Set<Int> = emptySet(),
    ): HideDecision {
        val hide = LinkedHashSet<Long>()
        val rowSrc = LinkedHashSet<Int>()
        val rowLogical = LinkedHashSet<Int>()
        val ruleSrc = LinkedHashSet<Int>()
        val ruleLogical = LinkedHashSet<Int>()
        var skip: Subject? = null
        var pinpoint: Subject? = null
        val logs = ArrayList<String>()
        for (s in subjects) {
            if (s.superseded) continue
            val savedRow = state.rows.sorted().firstOrNull { decodeRow(it)?.matches(s.srcId, s.logicalId) == true }
            val rowToken = savedRow ?: if (s.key in state.sessionKeys) "session" else null
            val ruleId = PRESETS.firstOrNull { it.id in state.rules && matches(it, s) }?.id
            if (rowToken != null) {
                hide += s.key
                if (s.srcId != 0) rowSrc += s.srcId
                if (s.logicalId != 0) rowLogical += s.logicalId
                logs += hiddenLog(s.srcId, s.logicalId, "row:$rowToken")
            }
            if (ruleId != null) {
                if (s.focused || s.key == focusKey) skip = s
                else if (s.srcId != 0 && s.srcId in exemptSrc) pinpoint = s
                else {
                    hide += s.key
                    if (s.srcId != 0) ruleSrc += s.srcId
                    if (s.logicalId != 0) ruleLogical += s.logicalId
                    logs += hiddenLog(s.srcId, s.logicalId, "rule:$ruleId")
                }
            }
        }
        skip?.let {
            logs += "BBIGN rule skip src=${it.shortId.ifEmpty { "-" }} logical=${it.logicalId} reason=focus"
        }
        pinpoint?.let {
            logs += "BBIGN rule skip src=${it.shortId.ifEmpty { "-" }} logical=${it.logicalId} reason=pinpoint"
        }
        return HideDecision(hide, rowSrc, rowLogical, ruleSrc, ruleLogical, logs)
    }

    fun hiddenLog(srcId: Int, logicalId: Int, by: String) = "BBIGN hidden src=$srcId logical=$logicalId by=$by"

    /** Logs the focused-source rule skip once per focus key, and each hide once per line. */
    class HideSession {
        private var loggedFocus = 0L
        private var loggedPinpoint: String? = null
        private val loggedHide = HashSet<String>()

        fun decide(
            subjects: List<Subject>,
            state: IgnoreState,
            focusKey: Long,
            exemptSrc: Set<Int> = emptySet(),
        ): HideDecision {
            val raw = BtrxRc33.decide(subjects, state, focusKey, exemptSrc)
            val out = ArrayList<String>()
            val active = HashSet<String>()
            var skip: String? = null
            var pinpoint: String? = null
            for (line in raw.logs) {
                if (line.startsWith("BBIGN hidden ")) {
                    active += line
                    if (loggedHide.add(line)) out += line
                } else if (line.contains("reason=focus")) {
                    skip = line
                } else if (line.contains("reason=pinpoint")) {
                    pinpoint = line
                } else {
                    out += line
                }
            }
            loggedHide.retainAll(active)
            if (skip != null && loggedFocus != focusKey) {
                loggedFocus = focusKey
                out += skip
            } else if (skip == null) {
                loggedFocus = 0L
            }
            if (pinpoint != null && loggedPinpoint != pinpoint) {
                loggedPinpoint = pinpoint
                out += pinpoint
            } else if (pinpoint == null) {
                loggedPinpoint = null
            }
            return raw.copy(logs = out)
        }
    }

    fun nearbyTitle(n: Int) = "Nearby signals ($n)"
    fun signalsPill(n: Int) = "Signals ($n)"
    fun heardAgo(seconds: Long) = "heard $seconds s ago"
    fun rssiText(dbm: Int?) = if (dbm == null) "- dBm" else "$dbm dBm"
    fun toastText(label: String) = "New signal: $label"
    fun whereNextEstimate(bearingDeg: Int, meters: Int) = "Where next: $bearingDeg° $meters m from the drone"
    fun whereNextCue(cue: String) = "Where next: $cue"
    fun stripMore(n: Int) = " (+$n more)"

    fun rowLog(shortId: String, logicalId: Int, pod: Boolean) =
        "BBIGN row src=${shortId.ifEmpty { "-" }} logical=$logicalId pod=${if (pod) 1 else 0}"

    fun ruleOn(id: String) = "BBIGN rule on=$id"
    fun ruleOff(id: String) = "BBIGN rule off=$id"
    fun restoreLog(rows: Int, rules: Int) = "BBIGN restore rows=$rows rules=$rules"
    fun holdLog(ms: Long) = "BBREADY hold imu_ok dropout $ms ms"
    fun toastLog(key: Long, label: String) = "BBUI toast new_source key=$key label=$label"
    fun stripShow(ids: List<String>) = "BBUI strip show ids=${if (ids.isEmpty()) "-" else ids.joinToString(",")}"
    fun stripSuppress(id: String, leftS: Long) = "BBUI strip suppress id=$id left_s=$leftS"

    fun heardSeconds(nowUs: Long, lastUs: Long): Long = ((nowUs - lastUs) / 1_000_000L).coerceAtLeast(0L)

    /**
     * Current (last [BtrxRc34.LIVE_MS]) before older sources (up to 60 s). Inside each group,
     * category rank (phone first), then RSSI for fresh or last heard for older. A missing
     * category is unknown and does not move a row. Ignored, superseded, and rule-hidden keys stay out.
     * The frozen list ([BtrxRc39Display.SignalsOrder]) keeps this order until Refresh.
     */
    fun rankSignals(
        sources: List<BtrxBearingSource>,
        nowUs: Long,
        hiddenKeys: Set<Long> = emptySet(),
        categories: Map<Long, String> = emptyMap(),
    ): List<BtrxBearingSource> {
        fun rank(s: BtrxBearingSource) = BtrxRc477.categoryRank(categories[s.key] ?: BtrxCategory.UNKNOWN)
        val eligible = sources.filter { s ->
            !s.ignored && !s.superseded && s.key !in hiddenKeys && heardSeconds(nowUs, s.lastHeardUs) * 1_000_000L <= OLD_US
        }
        val fresh = eligible.filter { BtrxRc34.ageMs(nowUs, it.lastHeardUs) <= BtrxRc34.LIVE_MS }
            .sortedWith(
                compareBy<BtrxBearingSource> { rank(it) }
                    .thenByDescending { it.lastRssiDbm ?: Int.MIN_VALUE }
                    .thenBy { it.key },
            )
        val older = eligible.filter { BtrxRc34.ageMs(nowUs, it.lastHeardUs) > BtrxRc34.LIVE_MS }
            .sortedWith(
                compareBy<BtrxBearingSource> { rank(it) }
                    .thenByDescending { it.lastHeardUs }
                    .thenBy { it.key },
            )
        return fresh + older
    }

    /** Same source as the map "strongest here" marker: loudest hear in the last [BtrxRc34.LIVE_MS]. */
    fun strongestKey(sources: List<BtrxBearingSource>, nowUs: Long): Long? =
        BtrxRc34.strongestSource(sources, nowUs)?.key

    /**
     * Bearing and distance from the drone when an estimate exists and the source was heard
     * within [BtrxRc34.DROP_MS]. Otherwise the direction cue. Older than that, the focus
     * line is [BtrxRc34.focusLine].
     */
    fun whereNext(source: BtrxBearingSource, yawDeg: Double?, nowUs: Long): String? {
        if (BtrxRc34.ageMs(nowUs, source.lastHeardUs) > BtrxRc34.DROP_MS) return null
        if (source.estimate != null) {
            val ray = source.latestRay
            val meters = ray?.rangeM?.roundToInt()
            val bearing = ray?.centreTrueDeg?.let { bearingDeg(it) }
            if (bearing != null && meters != null) return whereNextEstimate(bearing, meters)
        }
        val cue = BtrxDirectionCue.line(source, yawDeg, nowUs) ?: return null
        return whereNextCue(cue)
    }

    fun bearingDeg(deg: Float): Int {
        val wrapped = ((deg % 360f) + 360f) % 360f
        return wrapped.roundToInt() % 360
    }

    /**
     * Grey map chip: only the "Bearing layer: …" reason, and only when the fail strip's
     * current fails do not already cover that cause. Roll, compass, and notice lines are
     * dropped (they already live on the status chip and the sheet).
     */
    fun statusChipLine(raw: String, failIds: Set<String>): String? {
        val bearing = raw.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("Bearing layer:") } ?: return null
        val heading = BtrxReadiness.ID_HEADING in failIds
        val covered = when {
            "no reports" in bearing && BtrxReadiness.ID_LINK in failIds -> true
            "no drone video" in bearing && heading -> true
            "Drone Pod is on this drone" in bearing && heading -> true
            "no heading" in bearing && heading -> true
            else -> false
        }
        return if (covered) null else bearing
    }

    data class Strip(val text: String, val ids: List<String>)

    class FailStrip {
        private val suppressUntil = HashMap<String, Long>()
        private val loggedSuppress = HashSet<String>()
        private var showing = emptyList<String>()
        private var lastShowKey = ""

        fun update(fails: List<BtrxReadiness.Item>, nowMs: Long): Pair<Strip?, List<String>> {
            val logs = ArrayList<String>()
            val active = fails.map { it.id }.toSet()
            for (id in showing) if (id !in active) suppressUntil[id] = nowMs + STRIP_SUPPRESS_MS
            val visible = ArrayList<BtrxReadiness.Item>()
            val seenSkip = HashSet<String>()
            for (item in fails) {
                val until = suppressUntil[item.id]
                if (until != null && nowMs < until) {
                    if (seenSkip.add(item.id) && loggedSuppress.add(item.id)) {
                        logs += stripSuppress(item.id, ((until - nowMs) / 1000L).coerceAtLeast(0L))
                    }
                    continue
                }
                if (until != null && nowMs >= until) {
                    suppressUntil.remove(item.id)
                    loggedSuppress.remove(item.id)
                }
                visible += item
            }
            val ids = visible.map { it.id }.distinct()
            val key = ids.joinToString(",")
            if (ids.isNotEmpty() && key != lastShowKey) {
                logs += stripShow(ids)
                lastShowKey = key
            }
            if (ids.isEmpty()) lastShowKey = ""
            showing = ids
            if (visible.isEmpty()) return null to logs
            val extra = visible.size - 1
            val text = visible.first().text + if (extra > 0) stripMore(extra) else ""
            return Strip(text, ids) to logs
        }

        fun dismiss(nowMs: Long): List<String> {
            for (id in showing) {
                suppressUntil[id] = nowMs + STRIP_SUPPRESS_MS
                loggedSuppress.remove(id)
            }
            showing = emptyList()
            lastShowKey = ""
            return listOf("BBUI tap id=strip_dismiss")
        }
    }

    class NewSourceToasts {
        var silenced: Boolean = false
            private set
        private var shownKey = 0L
        private var shownLabel = ""
        private var shownAt = Long.MIN_VALUE

        fun dismiss(): String? {
            if (silenced) return null
            silenced = true
            return "BBUI tap id=new_source_dismiss scope=session"
        }

        data class Display(val key: Long, val label: String, val text: String, val log: String?)

        /** [candidate] is [BtrxNewSourceChip.pick] (same eligibility). Null when none. */
        fun tick(nowMs: Long, candidateKey: Long?, candidateLabel: String?): Display? {
            if (silenced) return null
            val visible = shownAt != Long.MIN_VALUE && nowMs - shownAt < NEW_TOAST_MS
            if (visible) return Display(shownKey, shownLabel, toastText(shownLabel), null)
            if (candidateKey == null || candidateLabel == null) return null
            if (shownAt != Long.MIN_VALUE && nowMs - shownAt < NEW_TOAST_GAP_MS) return null
            shownKey = candidateKey
            shownLabel = candidateLabel
            shownAt = nowMs
            return Display(shownKey, shownLabel, toastText(shownLabel), toastLog(shownKey, shownLabel))
        }
    }
}

/**
 * Nearby-signals order. Frozen at the first arrange (panel open) until [refresh].
 * Rows that age out drop in place. New sources are counted in [heldNewCount], not inserted.
 */
class BtrxSignalsOrder {
    private var keys: List<Long> = emptyList()
    private var sortedAtUs: Long? = null
    var heldNewCount: Int = 0
        private set

    fun arrange(sources: List<BtrxBearingSource>, nowUs: Long, holding: Boolean, hiddenKeys: Set<Long> = emptySet()): List<BtrxBearingSource> {
        val ranked = BtrxRc33.rankSignals(sources, nowUs, hiddenKeys)
        val byKey = ranked.associateBy { it.key }
        if (sortedAtUs == null) {
            keys = ranked.map { it.key }
            sortedAtUs = nowUs
            heldNewCount = 0
        } else {
            val fresh = byKey.keys
            keys = keys.filter { it in fresh }
            val have = keys.toHashSet()
            heldNewCount = ranked.count { it.key !in have }
        }
        return BtrxRc34.groupLinked(keys.mapNotNull { byKey[it] }, nowUs)
    }

    fun reset() {
        keys = emptyList()
        sortedAtUs = null
        heldNewCount = 0
    }

    /** Refresh: adopt the current rank. [holding] is ignored; the list does not re-sort on a timer. */
    fun refresh(sources: List<BtrxBearingSource>, nowUs: Long, holding: Boolean = false, hiddenKeys: Set<Long> = emptySet()): List<BtrxBearingSource> {
        sortedAtUs = null
        heldNewCount = 0
        return arrange(sources, nowUs, holding, hiddenKeys)
    }
}

/** Per-source RSSI samples. The arrow compares the latest value with one at least 10 s older. */
class BtrxRssiTrend {
    private class Sample(val tUs: Long, val rssi: Int)
    private val samples = HashMap<Long, ArrayDeque<Sample>>()

    fun arrow(key: Long, tUs: Long, rssi: Int?): String {
        if (rssi == null) return "·"
        val q = samples.getOrPut(key) { ArrayDeque() }
        val last = q.lastOrNull()
        if (last == null || tUs > last.tUs) {
            q.addLast(Sample(tUs, rssi))
            while (q.size > 24) q.removeFirst()
        }
        val prior = q.lastOrNull { tUs - it.tUs >= BtrxRc33.TREND_GAP_US } ?: return "·"
        val delta = rssi - prior.rssi
        return when {
            delta >= BtrxRc33.TREND_DB -> "↑"
            delta <= -BtrxRc33.TREND_DB -> "↓"
            else -> "→"
        }
    }
}

/**
 * Holds `imu_ok` / mount-calibration fails for [BtrxRc33.HOLD_MS] after a dropout from a
 * known-good IMU and a known-true mount. An explicit "not calibrated" is never held.
 */
class BtrxImuDropoutHold {
    private var armed = false
    private var holdStartMs: Long? = null

    fun apply(input: BtrxReadiness.Input): Pair<BtrxReadiness.Input, String?> {
        if (explicitUncalibrated(input)) {
            armed = false
            holdStartMs = null
            return input to null
        }
        val healthy = imuOk(input) && input.mountCalibrated == true
        if (healthy) {
            armed = true
            val start = holdStartMs
            holdStartMs = null
            val log = if (start != null && input.nowMs - start < BtrxRc33.HOLD_MS) BtrxRc33.holdLog(input.nowMs - start) else null
            return input to log
        }
        val mountMissing = input.mountCalibrated == null
        val dropping = armed && (imuNotAnswering(input) || mountMissing)
        if (!dropping) return input to null
        if (holdStartMs == null) holdStartMs = input.nowMs
        val elapsed = input.nowMs - holdStartMs!!
        if (elapsed >= BtrxRc33.HOLD_MS) return input to null
        return input.copy(
            steerImuOk = if (input.steerImuOk == false) true else input.steerImuOk,
            healthImuOk = if (input.healthImuOk == false || input.healthImuMissing) true else input.healthImuOk,
            healthImuMissing = false,
            mountCalibrated = true,
            rollDistrusted = false,
        ) to null
    }

    private fun explicitUncalibrated(input: BtrxReadiness.Input): Boolean {
        if (input.mountCalibrated == false) return true
        val bit6Usable = input.droneBuild == null || input.droneBuild >= BtrxReadiness.BUILD_MOUNT
        return bit6Usable && input.steerAgeS != null && input.steerImuCal == false
    }

    private fun imuNotAnswering(input: BtrxReadiness.Input): Boolean {
        if (!healthFresh(input)) return false
        return input.healthImuOk == false || input.healthImuMissing
    }

    private fun imuOk(input: BtrxReadiness.Input): Boolean {
        if (!healthFresh(input)) return false
        return input.healthImuOk == true && !input.healthImuMissing
    }

    private fun healthFresh(input: BtrxReadiness.Input): Boolean {
        val age = input.droneHealthAgeS ?: return false
        return age.isFinite() && age <= BtrxReadiness.HEALTH_STALE_S
    }
}
