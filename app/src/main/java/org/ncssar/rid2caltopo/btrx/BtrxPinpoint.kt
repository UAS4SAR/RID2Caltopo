package org.ncssar.rid2caltopo.btrx

import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pinpoint (build 467). Pure: one selected source's port/starboard RSSI and the pod yaw
 * from SRC_REPORT, plus the picker order and the bulk-mute line. No radio and no UI.
 * Initial thresholds, to tune from field data. Unknown values are "—" on screen and "-" in the log.
 */
object BtrxPinpoint {
    /** Mean window for each patch. Initial value. */
    const val SMOOTH_S = 3.0

    /** Δ at or beyond this points left or right. Inside it, the arrow is ahead. Initial value, tune from field data. */
    const val AHEAD_DEADBAND_DB = 1.5

    /** Nominal yaw window. Samples are kept for [TURN_KEEP_S]; the rate uses that kept span. */
    const val TURN_WINDOW_S = 1.0

    /**
     * How long a yaw sample stays. SRC_REPORT is about 1 Hz, so a 1 s prune left a single
     * sample and the turn was always unknown. Initial value.
     */
    const val TURN_KEEP_S = 3.0

    /** Shortest span that yields a turn. A shorter pair is unknown. */
    const val TURN_MIN_DT_S = 0.5

    /** |rate| below this is steady. Yaw increasing is a right turn. Initial value. */
    const val TURN_DEADBAND_DPS = 3.0

    /** No SRC_REPORT record for the source in this long: not heard. */
    const val STALE_S = 5.0

    /** 0 bars. */
    const val BARS_LO_DBM = -100.0

    /** 10 bars. */
    const val BARS_HI_DBM = -40.0

    const val BAR_COUNT = 10

    const val CAPTION = "Initial values: ahead ±1.5 dB, 3 s smoothing"
    const val NOT_HEARD = "not heard"
    private const val LOG_MS = 1_000L
    private const val DASH = "—"

    enum class Arrow { LEFT, AHEAD, RIGHT, UNKNOWN }
    enum class Turn { LEFT, RIGHT, STEADY, UNKNOWN }

    /** One SRC_REPORT, pod clock [tMs]. A null RSSI is a side that was not heard. */
    data class Report(
        val tMs: Long,
        val yawX10: Int?,
        val yawOk: Boolean,
        val yawEpoch: Int,
        val records: List<Record>,
    ) {
        data class Record(val srcId: Int, val rssiPort: Int?, val rssiStbd: Int?)

        companion object {
            fun from(report: BtrxRc37Wire.SrcReport) = Report(
                tMs = report.tMs,
                yawX10 = report.yawX10,
                yawOk = report.yawOk,
                yawEpoch = report.yawEpoch,
                records = report.records.map { Record(it.srcId, it.rssiPort, it.rssiStbd) },
            )
        }
    }

    data class Feed(val view: View?, val logs: List<String>)

    /**
     * What the panel shows. [portDbm] and [stbdDbm] are the latest raw readings still inside
     * the smooth window. [deltaDb] is the smoothed difference. Null and [barsKnown] false show "—".
     */
    data class View(
        val srcId: Int,
        val heard: Boolean,
        val label: String,
        val arrow: Arrow,
        val turn: Turn,
        val bars: Int,
        val barsKnown: Boolean,
        val portDbm: Int?,
        val stbdDbm: Int?,
        val smoothedPort: Double?,
        val smoothedStbd: Double?,
        val deltaDb: Double?,
        val portText: String,
        val stbdText: String,
        val deltaText: String,
        val arrowText: String,
        val turnTag: String,
        val barsText: String,
        val caption: String,
        val logLine: String,
    )

    /** One snapshot source, plus the stored per-side RSSI. Muted and focused rows stay in the list. */
    data class RankSource(
        val key: Long,
        val srcId: Int,
        val uiName: String,
        val shortId: String,
        val className: String,
        val maker: String?,
        val deviceInfoLine: String?,
        val lastRssiDbm: Int?,
        val maxRssiDbm: Int?,
        val rssiPortDbm: Int?,
        val rssiStbdDbm: Int?,
        val lastHeardUs: Long,
        val reportsInWindow: Int,
        val muted: Boolean,
        val focused: Boolean,
        val own: Boolean,
        val fresh: Boolean,
        /** Launch-point tag from the bearing snapshot. Informational. */
        val launch: Boolean = false,
        /** False when this src is only in the signal, name, or pod-mute stores. */
        val inBearing: Boolean = true,
        /**
         * Seconds since the store last heard this src, when that clock is not [lastHeardUs].
         * Null uses [lastHeardUs]. Negative means the time was never measured ("—").
         */
        val heardAgoS: Long? = null,
    )

    data class PickerRow(
        val key: Long,
        val srcId: Int,
        val srcHex: String,
        val uiName: String,
        val shortId: String,
        val className: String,
        val maker: String?,
        val deviceInfoLine: String?,
        val lastRssiDbm: Int?,
        val maxRssiDbm: Int?,
        val rssiPortDbm: Int?,
        val rssiStbdDbm: Int?,
        val heardAgoS: Long,
        val reportsInWindow: Int,
        val tags: List<String>,
    )

    /** Rule names for the Nearby Signals line. Empty when no category rule is on. */
    data class BulkMuteSummary(
        val ruleNames: List<String>,
        val matched: Int,
        val appOnly: Int,
        val text: String?,
    ) {
        companion object {
            val EMPTY = BulkMuteSummary(emptyList(), 0, 0, null)
        }
    }

    fun srcHex(srcId: Int): String = "%04x".format(Locale.US, srcId and 0xFFFF)

    fun openLog(srcId: Int) = "BBPIN open src=${srcHex(srcId)}"
    fun closeLog(srcId: Int) = "BBPIN close src=${srcHex(srcId)}"
    fun unmuteLog(srcId: Int, podSent: Boolean) =
        "BBPIN unmute src=${srcHex(srcId)} pod=${if (podSent) "sent" else "none"}"

    /** Positive Δ is port louder: the target is to port, so the arrow points left. */
    fun arrowOf(delta: Double?): Arrow {
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            when (org.ncssar.rid2caltopo.core.R2cNative.pinpointArrow(delta)) {
                "LEFT" -> return Arrow.LEFT
                "RIGHT" -> return Arrow.RIGHT
                "AHEAD" -> return Arrow.AHEAD
                "UNKNOWN" -> return Arrow.UNKNOWN
            }
        }
        return when {
            delta == null -> Arrow.UNKNOWN
            delta >= AHEAD_DEADBAND_DB -> Arrow.LEFT
            delta <= -AHEAD_DEADBAND_DB -> Arrow.RIGHT
            else -> Arrow.AHEAD
        }
    }

    /** Linear from [BARS_LO_DBM] (0) to [BARS_HI_DBM] (10), clamped. Null is 0 and not a measurement. */
    fun barsOf(best: Double?): Int {
        if (org.ncssar.rid2caltopo.core.CoreFlags.btrxProtocol) {
            org.ncssar.rid2caltopo.core.R2cNative.pinpointBars(best)?.let { return it }
        }
        if (best == null) return 0
        val raw = (best - BARS_LO_DBM) / (BARS_HI_DBM - BARS_LO_DBM) * BAR_COUNT
        return raw.roundToInt().coerceIn(0, BAR_COUNT)
    }

    fun formatLog(
        srcId: Int,
        port: Int?,
        stbd: Int?,
        delta: Double?,
        arrow: Arrow,
        turn: Turn,
        bars: Int,
        barsKnown: Boolean,
    ): String {
        val deltaText = if (delta == null) "-" else "%+.1f".format(Locale.US, delta)
        val arrowText = when (arrow) {
            Arrow.LEFT -> "left"
            Arrow.AHEAD -> "ahead"
            Arrow.RIGHT -> "right"
            Arrow.UNKNOWN -> "-"
        }
        val turnText = when (turn) {
            Turn.LEFT -> "left"
            Turn.RIGHT -> "right"
            Turn.STEADY -> "steady"
            Turn.UNKNOWN -> "-"
        }
        val barsText = if (barsKnown) bars.toString() else "-"
        return "BBPIN src=${srcHex(srcId)} rssi_port=${port?.toString() ?: "-"} rssi_stbd=${stbd?.toString() ?: "-"}" +
            " delta=$deltaText arrow=$arrowText turn=$turnText bars=$barsText"
    }

    /**
     * One src id, one row. Bearing rows win. [outside] rows whose src id is already in
     * [bearing] are not repeated. A bearing row with src id 0 stays; it has no id to merge on.
     */
    fun unionBySrc(bearing: List<RankSource>, outside: List<RankSource>): List<RankSource> {
        val ids = HashSet<Int>()
        for (s in bearing) if (s.srcId != 0) ids += s.srcId
        if (outside.isEmpty()) return bearing
        val extra = outside.filter { it.srcId == 0 || it.srcId !in ids }
        return if (extra.isEmpty()) bearing else bearing + extra
    }

    /**
     * Seconds from a wall-clock [seenMs]. Never seen is -1, which the picker shows as "—".
     * A later [nowMs] makes a muted source go stale; the age is not held at zero.
     */
    fun heardAgoS(seenMs: Long, nowMs: Long): Long {
        if (seenMs <= 0L) return -1L
        if (nowMs <= seenMs) return 0L
        return (nowMs - seenMs) / 1_000L
    }

    /**
     * Order while the picker stays open. [previousKeys] is the order from open or Refresh.
     * Every previous key that [rows] still carries stays, in that order, with the current
     * row. Nothing in [previousKeys] is dropped for mute, staleness, or rank, and a key that
     * is only in [rows] is not appended. [rank] is for open and Refresh. Pass the last shown
     * row for a key the new rank no longer has so that key is not lost before Refresh.
     */
    fun frozenOrder(previousKeys: List<Long>, rows: List<PickerRow>): List<PickerRow> {
        if (previousKeys.isEmpty()) return emptyList()
        val byKey = HashMap<Long, PickerRow>(rows.size)
        for (row in rows) if (row.key !in byKey) byKey[row.key] = row
        val out = ArrayList<PickerRow>(previousKeys.size)
        val seen = HashSet<Long>()
        for (key in previousKeys) {
            if (!seen.add(key)) continue
            val row = byKey[key] ?: continue
            out += row
        }
        return out
    }

    /**
     * True when a report should rebuild the picker. Closed feeds do not.
     * Opening the picker, the pinpoint panel, or the Mute… menu builds once.
     */
    class ListGate {
        @Volatile var pickerOpen: Boolean = false
            private set
        @Volatile var panelOpen: Boolean = false
            private set
        @Volatile var muteMenuOpen: Boolean = false
            private set
        val open: Boolean get() = pickerOpen || panelOpen || muteMenuOpen
        var builds: Int = 0
            private set

        /** False when every surface is closed: the caller does no list work. */
        fun onReport(): Boolean {
            if (!open) return false
            builds++
            return true
        }

        /** True only on the transition to open, which is the one immediate build. */
        fun setPicker(open: Boolean): Boolean = setSurface(open, { pickerOpen }, { pickerOpen = it })

        fun setPanel(open: Boolean): Boolean = setSurface(open, { panelOpen }, { panelOpen = it })

        fun setMuteMenu(open: Boolean): Boolean = setSurface(open, { muteMenuOpen }, { muteMenuOpen = it })

        /** Refresh while the picker is open. Does not build when the picker is closed. */
        fun noteRefresh(): Boolean {
            if (!pickerOpen) return false
            builds++
            return true
        }

        private fun setSurface(open: Boolean, read: () -> Boolean, write: (Boolean) -> Unit): Boolean {
            if (read() == open) return false
            write(open)
            if (!open) return false
            builds++
            return true
        }
    }

    /**
     * Strongest first: max of the latest port, starboard, and [RankSource.lastRssiDbm],
     * then [RankSource.maxRssiDbm], then the most recently heard. Nothing is dropped for mute,
     * focus, ignore, launch, or own-aircraft. Tags, in order: muted, launch, own?, focused,
     * new, strongest, not in bearing.
     */
    fun rank(sources: List<RankSource>, nowUs: Long): List<PickerRow> {
        val sorted = sources.filter { listable(it, nowUs) }.sortedWith(
            compareByDescending<RankSource> { latestStrength(it) }
                .thenByDescending { it.maxRssiDbm ?: Int.MIN_VALUE }
                .thenByDescending { it.lastHeardUs }
                .thenBy { it.key },
        )
        val strongestAt = sorted.indexOfFirst { latestStrength(it) != Int.MIN_VALUE }
        return sorted.mapIndexed { index, s ->
            val tags = ArrayList<String>(7)
            if (s.muted) tags += "muted"
            if (s.launch) tags += "launch"
            if (s.own) tags += "own?"
            if (s.focused) tags += "focused"
            if (s.fresh) tags += "new"
            if (index == strongestAt) tags += "strongest"
            if (!s.inBearing) tags += "not in bearing"
            PickerRow(
                key = s.key,
                srcId = s.srcId,
                srcHex = srcHex(s.srcId),
                uiName = s.uiName,
                shortId = s.shortId,
                className = s.className,
                maker = s.maker,
                deviceInfoLine = s.deviceInfoLine,
                lastRssiDbm = s.lastRssiDbm,
                maxRssiDbm = s.maxRssiDbm,
                rssiPortDbm = s.rssiPortDbm,
                rssiStbdDbm = s.rssiStbdDbm,
                heardAgoS = s.heardAgoS ?: BtrxRc33.heardSeconds(nowUs, s.lastHeardUs),
                reportsInWindow = s.reportsInWindow,
                tags = tags,
            )
        }
    }

    /** Heard-ago is 0..60 s. An unknown age (`heard —`) is not a live report. */
    private fun listable(s: RankSource, nowUs: Long): Boolean {
        val age = s.heardAgoS
        if (age != null) return age in 0..BtrxFreshness.MAX_AGE_S
        if (s.lastHeardUs <= 0L) return nowUs == 0L
        return BtrxFreshness.freshUs(nowUs, s.lastHeardUs)
    }

    /**
     * Nearby Signals and the pinpoint picker when the bearing engine has no view.
     * Bearing rows are empty: only the signal store, name book, and pod-mute src ids.
     */
    fun rowsWithoutBearing(
        seen: List<SeenSignal>,
        podMuted: Set<Int>,
        sessionSrc: Set<Int>,
        wallMs: Long,
    ): List<PickerRow> = rank(withOutside(emptyList(), seen, podMuted, sessionSrc, wallMs), 0L)

    /** Bearing rows plus every src the signal store still has, then pod-mute src ids neither listed. */
    fun withOutside(
        bearing: List<RankSource>,
        seen: List<SeenSignal>,
        podMuted: Set<Int>,
        sessionSrc: Set<Int>,
        wallMs: Long,
    ): List<RankSource> {
        val bearingIds = HashSet<Int>()
        for (row in bearing) if (row.srcId != 0) bearingIds += row.srcId
        val outside = ArrayList<RankSource>()
        for (row in seen) {
            if (row.srcId == 0 || row.srcId in bearingIds) continue
            outside += outsideRank(row, wallMs, podMuted, sessionSrc)
        }
        val have = HashSet(bearingIds)
        for (row in outside) have += row.srcId
        for (id in podMuted) {
            if (id == 0 || id in have) continue
            outside += muteOnlyRank(id)
            have += id
        }
        return unionBySrc(bearing, outside)
    }

    /** A signal-store or name-book src that the bearing snapshot does not list. */
    fun outsideRank(seen: SeenSignal, wallMs: Long, podMuted: Set<Int>, sessionSrc: Set<Int>): RankSource {
        val ago = heardAgoS(seen.seenMs, wallMs)
        val hex = srcHex(seen.srcId)
        val name = seen.name?.takeIf { it.isNotBlank() }
            ?: seen.maker?.takeIf { it.isNotBlank() }
            ?: hex
        val peak = seen.peakRssiDbm ?: listOfNotNull(seen.rssiPortDbm, seen.rssiStbdDbm).maxOrNull()
        return RankSource(
            key = seen.srcId.toLong() and 0xFFFF,
            srcId = seen.srcId,
            uiName = name,
            shortId = hex,
            className = "—",
            maker = seen.maker,
            deviceInfoLine = seen.deviceInfoLine,
            lastRssiDbm = peak,
            maxRssiDbm = seen.peakRssiDbm,
            rssiPortDbm = seen.rssiPortDbm,
            rssiStbdDbm = seen.rssiStbdDbm,
            lastHeardUs = 0L,
            reportsInWindow = seen.hits ?: 0,
            muted = seen.srcId in podMuted || seen.appMuted || seen.srcId in sessionSrc,
            focused = false,
            own = false,
            fresh = ago in 0..BtrxStaleness.NEW_S.toLong(),
            inBearing = false,
            heardAgoS = ago,
        )
    }

    /** A src the app sent a mute for, with no bearing row and no signal-store row. */
    fun muteOnlyRank(srcId: Int): RankSource {
        val hex = srcHex(srcId)
        return RankSource(
            key = srcId.toLong() and 0xFFFF,
            srcId = srcId,
            uiName = hex,
            shortId = hex,
            className = "—",
            maker = null,
            deviceInfoLine = null,
            lastRssiDbm = null,
            maxRssiDbm = null,
            rssiPortDbm = null,
            rssiStbdDbm = null,
            lastHeardUs = 0L,
            reportsInWindow = 0,
            muted = true,
            focused = false,
            own = false,
            fresh = false,
            inBearing = false,
            heardAgoS = -1L,
        )
    }

    /** GATT device-info rows when the pod read them, otherwise the advertised name line. */
    fun deviceInfoLine(info: BtrxDeviceInfo?): String? {
        if (info == null) return null
        val gatt = BtrxRc35.deviceInfoRows(info)
        if (gatt.isNotEmpty()) return gatt.joinToString(" · ")
        return BtrxDeviceInfoText.line(info)
    }

    fun ruleNames(rulesOn: Set<String>): List<String> {
        val out = ArrayList<String>()
        for (preset in BtrxRc33.PRESETS) {
            if (preset.id !in rulesOn) continue
            val name = RULE_SHORT[preset.id] ?: preset.label
            if (name !in out) out += name
        }
        return out
    }

    /**
     * [matched] counts sources the rules match. [appOnly] counts those the app is muting that
     * are not both in the planner's kept set and acked. A focused or pinpoint source is not
     * app-muted. Never treats a mute as on the pod before MUTE_ACK.
     */
    fun bulkSummary(
        rulesOn: Set<String>,
        subjects: List<BtrxRc33.Subject>,
        focusKey: Long,
        exemptSrc: Set<Int>,
        keptSrc: Set<Int>,
        ackedSrc: Set<Int>,
    ): BulkMuteSummary {
        val names = ruleNames(rulesOn)
        if (names.isEmpty()) return BulkMuteSummary.EMPTY
        val matchedRows = subjects.filter { !it.superseded && BtrxRc33.matchesAny(rulesOn, it) }
        val onPod = keptSrc intersect ackedSrc
        val appOnly = matchedRows.count { s ->
            val focused = s.focused || s.key == focusKey
            val exempt = s.srcId != 0 && s.srcId in exemptSrc
            if (focused || exempt) false else s.srcId == 0 || s.srcId !in onPod
        }
        return BulkMuteSummary(names, matchedRows.size, appOnly, bulkLine(names, matchedRows.size, appOnly))
    }

    fun bulkLine(names: List<String>, matched: Int, appOnly: Int): String? {
        if (names.isEmpty()) return null
        val count = if (matched == 1) "1 source" else "$matched sources"
        val base = "Bulk mutes: ${names.joinToString(", ")} ($count)"
        return if (appOnly > 0) "$base · $appOnly app-only" else base
    }

    /**
     * A src the pod or the app has seen that is not in the bearing snapshot: DETECT2 / SRC_REPORT
     * signal store, NEW_SIGNAL name and device info, or a mute the app sent.
     */
    data class SeenSignal(
        val srcId: Int,
        val name: String?,
        val deviceInfoLine: String?,
        val maker: String?,
        val rssiPortDbm: Int?,
        val rssiStbdDbm: Int?,
        val peakRssiDbm: Int?,
        val hits: Int?,
        val seenMs: Long,
        val appMuted: Boolean,
    )

    /** Drops this source's session row and session key. Category rules stay. */
    fun dropSessionMute(state: BtrxRc33.IgnoreState, srcId: Int, logicalId: Int, key: Long): BtrxRc33.IgnoreState {
        val rows = state.rows.filterNot { token ->
            BtrxRc33.decodeRow(token)?.matches(srcId, logicalId) == true
        }.toSet()
        return state.copy(rows = rows, sessionKeys = state.sessionKeys - key)
    }

    /** Session row for this src id when the source is not in the bearing snapshot. Rules stay. */
    fun dropSessionMuteSrc(state: BtrxRc33.IgnoreState, srcId: Int): BtrxRc33.IgnoreState {
        if (srcId == 0) return state
        val rows = state.rows.filterNot { BtrxRc33.decodeRow(it)?.srcId == srcId }.toSet()
        return if (rows == state.rows) state else state.copy(rows = rows)
    }

    private fun latestStrength(s: RankSource): Int =
        listOfNotNull(s.rssiPortDbm, s.rssiStbdDbm, s.lastRssiDbm).maxOrNull() ?: Int.MIN_VALUE

    private val RULE_SHORT = mapOf(
        BtrxRc33.RULE_HIDE_APPLE to "Apple",
        BtrxRc33.RULE_HIDE_SAMSUNG to "Samsung",
        BtrxRc33.RULE_HIDE_APPLIANCES to "chargers, cameras and appliances",
        BtrxRc33.RULE_ANDROID_SEARCH to "Apple",
        BtrxRc33.RULE_IPHONE_SEARCH to "Android",
    )

    private fun dbmText(v: Int?) = v?.toString() ?: DASH

    private fun deltaUi(delta: Double?) = if (delta == null) DASH else "%+.1f".format(Locale.US, delta)

    private fun arrowUi(arrow: Arrow) = when (arrow) {
        Arrow.LEFT -> "left"
        Arrow.AHEAD -> "ahead"
        Arrow.RIGHT -> "right"
        Arrow.UNKNOWN -> DASH
    }

    private fun turnUi(turn: Turn) = when (turn) {
        Turn.LEFT -> "Turning left"
        Turn.RIGHT -> "Turning right"
        Turn.STEADY -> "Steady"
        Turn.UNKNOWN -> DASH
    }

    /**
     * Readings for the open source. Feed every SRC_REPORT while it is open; a closed session
     * keeps nothing. Times are the report's pod clock. [ingest]'s [nowMs] is the log throttle.
     */
    class Session {
        private data class Sample(val tMs: Long, val dbm: Int)
        private data class Yaw(val tMs: Long, val yawX10: Int?, val ok: Boolean, val epoch: Int)

        private val port = ArrayDeque<Sample>()
        private val stbd = ArrayDeque<Sample>()
        private val yaw = ArrayDeque<Yaw>()
        private var opened = false
        private var openSrc = 0
        private var lastHeard = Long.MIN_VALUE
        private var lastLogAt = Long.MIN_VALUE
        private var podT = 0L
        private var wallAtPod = 0L
        private var clocked = false

        val isOpen: Boolean get() = opened
        val srcId: Int get() = if (opened) openSrc else 0

        fun exemptSrc(): Set<Int> = if (opened && openSrc != 0) setOf(openSrc) else emptySet()

        fun open(srcId: Int): List<String> {
            if (srcId == 0) return emptyList()
            if (opened && openSrc == srcId) return emptyList()
            val lines = ArrayList<String>(2)
            if (opened) lines += BtrxPinpoint.closeLog(openSrc)
            clear()
            opened = true
            openSrc = srcId
            lines += BtrxPinpoint.openLog(srcId)
            return lines
        }

        fun close(): List<String> {
            if (!opened) return emptyList()
            val line = BtrxPinpoint.closeLog(openSrc)
            opened = false
            openSrc = 0
            clear()
            return listOf(line)
        }

        /** Pod time went backwards. The panel stays open; the window starts over. */
        fun onPodRestart() {
            port.clear()
            stbd.clear()
            yaw.clear()
            lastHeard = Long.MIN_VALUE
            clocked = false
            lastLogAt = Long.MIN_VALUE
        }

        fun ingest(report: Report, nowMs: Long, live: Boolean = true): Feed {
            if (!opened) return Feed(null, emptyList())
            if (!live) return Feed(evaluate(podNow(nowMs)), emptyList())
            podT = report.tMs
            wallAtPod = nowMs
            clocked = true
            yaw += Yaw(report.tMs, report.yawX10, report.yawOk && report.yawX10 != null, report.yawEpoch)
            val rec = report.records.firstOrNull { it.srcId == openSrc }
            if (rec != null) {
                lastHeard = report.tMs
                rec.rssiPort?.let { port += Sample(report.tMs, it) }
                rec.rssiStbd?.let { stbd += Sample(report.tMs, it) }
            }
            return publish(report.tMs, nowMs)
        }

        /** Advances not-heard and the 1 Hz line when reports pause. [nowMs] is wall time. */
        fun poll(nowMs: Long): Feed {
            if (!opened) return Feed(null, emptyList())
            return publish(podNow(nowMs), nowMs)
        }

        /** Current panel state. Does not emit a log line. */
        fun view(nowMs: Long): View? = if (!opened) null else evaluate(podNow(nowMs))

        private fun podNow(wallMs: Long): Long = if (clocked) podT + (wallMs - wallAtPod) else wallMs

        private fun publish(podNow: Long, wallMs: Long): Feed {
            val view = evaluate(podNow)
            if (lastLogAt != Long.MIN_VALUE && wallMs >= lastLogAt && wallMs - lastLogAt < BtrxPinpoint.LOG_MS) {
                return Feed(view, emptyList())
            }
            lastLogAt = wallMs
            return Feed(view, listOf(view.logLine))
        }

        private fun evaluate(now: Long): View {
            val smoothMs = (BtrxPinpoint.SMOOTH_S * 1000.0).toLong()
            val turnMs = (BtrxPinpoint.TURN_KEEP_S * 1000.0).toLong()
            val staleMs = (BtrxPinpoint.STALE_S * 1000.0).toLong()
            prune(port, now, smoothMs)
            prune(stbd, now, smoothMs)
            pruneYaw(now, turnMs)
            val heard = lastHeard != Long.MIN_VALUE && now - lastHeard < staleMs
            if (!heard) return blank(openSrc)
            val pMean = mean(port)
            val sMean = mean(stbd)
            val delta = if (pMean != null && sMean != null) pMean - sMean else null
            val best = listOfNotNull(pMean, sMean).maxOrNull()
            val arrow = BtrxPinpoint.arrowOf(delta)
            val turn = turnOf()
            val bars = BtrxPinpoint.barsOf(best)
            val known = best != null
            val portDbm = port.lastOrNull()?.dbm
            val stbdDbm = stbd.lastOrNull()?.dbm
            return View(
                srcId = openSrc,
                heard = true,
                label = "",
                arrow = arrow,
                turn = turn,
                bars = bars,
                barsKnown = known,
                portDbm = portDbm,
                stbdDbm = stbdDbm,
                smoothedPort = pMean,
                smoothedStbd = sMean,
                deltaDb = delta,
                portText = BtrxPinpoint.dbmText(portDbm),
                stbdText = BtrxPinpoint.dbmText(stbdDbm),
                deltaText = BtrxPinpoint.deltaUi(delta),
                arrowText = BtrxPinpoint.arrowUi(arrow),
                turnTag = BtrxPinpoint.turnUi(turn),
                barsText = if (known) bars.toString() else BtrxPinpoint.DASH,
                caption = BtrxPinpoint.CAPTION,
                logLine = BtrxPinpoint.formatLog(openSrc, portDbm, stbdDbm, delta, arrow, turn, bars, known),
            )
        }

        private fun blank(src: Int) = View(
            srcId = src,
            heard = false,
            label = BtrxPinpoint.NOT_HEARD,
            arrow = Arrow.UNKNOWN,
            turn = Turn.UNKNOWN,
            bars = 0,
            barsKnown = false,
            portDbm = null,
            stbdDbm = null,
            smoothedPort = null,
            smoothedStbd = null,
            deltaDb = null,
            portText = BtrxPinpoint.DASH,
            stbdText = BtrxPinpoint.DASH,
            deltaText = BtrxPinpoint.DASH,
            arrowText = BtrxPinpoint.DASH,
            turnTag = BtrxPinpoint.DASH,
            barsText = BtrxPinpoint.DASH,
            caption = BtrxPinpoint.CAPTION,
            logLine = BtrxPinpoint.formatLog(src, null, null, null, Arrow.UNKNOWN, Turn.UNKNOWN, 0, false),
        )

        /**
         * Sign of the unwrapped yaw change from the oldest kept sample to the newest.
         * Only the newest sample's yaw_ok gates the result. Older samples count while they
         * stay ok and in the same epoch, walking back from the newest until that run breaks.
         * The absolute heading is never used.
         */
        private fun turnOf(): Turn {
            if (yaw.isEmpty()) return Turn.UNKNOWN
            val newest = yaw.last()
            if (!newest.ok || newest.yawX10 == null) return Turn.UNKNOWN
            var oldest = newest
            var count = 1
            for (i in yaw.size - 2 downTo 0) {
                val s = yaw[i]
                if (!s.ok || s.yawX10 == null || s.epoch != newest.epoch) break
                oldest = s
                count++
            }
            if (count < 2) return Turn.UNKNOWN
            val dt = (newest.tMs - oldest.tMs) / 1000.0
            if (dt < BtrxPinpoint.TURN_MIN_DT_S) return Turn.UNKNOWN
            val tenths = BtrxPinpoint.unwrapTenths(oldest.yawX10!!, newest.yawX10!!)
            val rate = (tenths / 10.0) / dt
            return when {
                rate >= BtrxPinpoint.TURN_DEADBAND_DPS -> Turn.RIGHT
                rate <= -BtrxPinpoint.TURN_DEADBAND_DPS -> Turn.LEFT
                else -> Turn.STEADY
            }
        }

        private fun clear() {
            port.clear()
            stbd.clear()
            yaw.clear()
            lastHeard = Long.MIN_VALUE
            lastLogAt = Long.MIN_VALUE
            clocked = false
        }

        private fun prune(samples: ArrayDeque<Sample>, now: Long, windowMs: Long) {
            val cut = now - windowMs
            while (samples.isNotEmpty() && samples.first().tMs < cut) samples.removeFirst()
        }

        private fun pruneYaw(now: Long, windowMs: Long) {
            val cut = now - windowMs
            while (yaw.isNotEmpty() && yaw.first().tMs < cut) yaw.removeFirst()
        }

        private fun mean(samples: ArrayDeque<Sample>): Double? {
            if (samples.isEmpty()) return null
            var sum = 0.0
            for (s in samples) sum += s.dbm
            return sum / samples.size
        }
    }

    /** Shortest step in tenths of a degree, range (-1800, 1800]. 3599 → 0 is +1, not a full turn left. */
    internal fun unwrapTenths(from: Int, to: Int): Int {
        var d = to - from
        if (d > 1800) d -= 3600
        if (d <= -1800) d += 3600
        return d
    }
}
