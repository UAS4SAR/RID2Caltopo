package org.ncssar.rid2caltopo.btrx

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max

/**
 * Build 475. When a focused or pinpointed source goes quiet, rank up to two likely
 * replacement addresses. Pure: the card calls [rank]; only a tap calls [Chooser.tap].
 * Android and iOS share the constants, scores, sentences, and log lines.
 */
object BtrxRc475 {
    const val BEFORE_S = 10
    const val AFTER_S = 20
    const val RSSI_TOL_DB = 6
    const val RATE_RATIO_MAX = 2.0
    const val MAX_CANDIDATES = 2
    const val MIN_SCORE = 0.35
    const val VIA_FOCUS = "focus"
    const val VIA_PINPOINT = "pinpoint"
    private const val RECENT = 10

    data class Candidate(
        val key: Long,
        val srcId: Int,
        val label: String,
        val rssiDbm: Int,
        val reports: Int,
        val score: Double,
        val dRssi: Double,
        val rateRatio: Double,
        val dtS: Double,
        val rank: Int,
    )

    data class QuietCard(
        val quietKey: Long,
        val quietSrc: Int,
        val quietLabel: String,
        val sentence: String,
        val candidates: List<Candidate>,
    )

    fun rowText(c: Candidate) = "${c.label} ${c.rssiDbm} dBm ${c.reports} reports"

    fun sentence(label: String, quietMs: Long, othersLive: Boolean, candidates: List<Candidate>): String {
        val q = BtrxQuietReason.clockMs(quietMs)
        if (!othersLive) return "$label went quiet ($q). Nothing else is being heard."
        return "$label went quiet ($q). Others are still heard — it may have changed address."
    }

    data class Rejects(
        val rejClass: Int = 0,
        val rejWindow: Int = 0,
        val rejRssi: Int = 0,
        val rejRate: Int = 0,
        val rejScore: Int = 0,
    ) {
        override fun toString() = "$rejClass,$rejWindow,$rejRssi,$rejRate,$rejScore"
    }

    data class Considered(val candidates: List<Candidate>, val rejects: Rejects, val line: String)

    fun logLine(quiet: String, ranked: List<Candidate>, rejects: Rejects = Rejects()): String {
        val best = ranked.firstOrNull()
        val body = if (best == null) {
            "BBROTATE quiet=$quiet n=0 best=- best_dt_s=- best_drssi=- best_rate_ratio=- best_score=-"
        } else {
            "BBROTATE quiet=$quiet n=${ranked.size} best=${best.label} best_dt_s=${fmt(best.dtS)} " +
                "best_drssi=${fmt(best.dRssi)} best_rate_ratio=${fmt(best.rateRatio)} best_score=${fmt(best.score)}"
        }
        return "$body rej_class=${rejects.rejClass} rej_window=${rejects.rejWindow} " +
            "rej_rssi=${rejects.rejRssi} rej_rate=${rejects.rejRate} rej_score=${rejects.rejScore}"
    }

    fun followLog(quiet: String, to: String, rank: Int, via: String) =
        "BBROTATE follow quiet=$quiet to=$to rank=$rank via=$via"

    /**
     * Likely replacements for [quiet]. [blockedKeys] are user mute, row ignore, and category
     * rule. [tempAudibleKeys] stay eligible: a Pinpoint temp mute is not a user mute.
     * [recentRssi] is the last up-to-10 readings; empty falls back to the current dBm.
     */
    fun rank(
        quiet: BtrxBearingSource,
        sources: List<BtrxBearingSource>,
        nowUs: Long,
        recentRssi: Map<Long, List<Int>> = emptyMap(),
        blockedKeys: Set<Long> = emptySet(),
        tempAudibleKeys: Set<Long> = emptySet(),
    ): List<Candidate> = consider(quiet, sources, nowUs, recentRssi, blockedKeys, tempAudibleKeys)
        .candidates.take(MAX_CANDIDATES)

    /**
     * Every candidate that passes the filters, plus reject counts. [conflicts] is
     * an extra class reject (category, name, appearance, identifying UUIDs).
     * The returned list is not truncated; [rank] keeps the top [MAX_CANDIDATES].
     */
    fun consider(
        quiet: BtrxBearingSource,
        sources: List<BtrxBearingSource>,
        nowUs: Long,
        recentRssi: Map<Long, List<Int>> = emptyMap(),
        blockedKeys: Set<Long> = emptySet(),
        tempAudibleKeys: Set<Long> = emptySet(),
        conflicts: (BtrxBearingSource, BtrxBearingSource) -> Boolean = { _, _ -> false },
    ): Considered {
        val quietRate = perSecond(quiet)
        val quietMed = median(readings(quiet, recentRssi))
        if (quietRate == null || quietMed == null) {
            val rejects = Rejects()
            return Considered(emptyList(), rejects, logLine(quiet.uiName, emptyList(), rejects))
        }
        val start = quiet.lastHeardUs - BEFORE_S * 1_000_000L
        val end = quiet.lastHeardUs + AFTER_S * 1_000_000L
        val windowS = max(BEFORE_S, AFTER_S).toDouble()
        val out = ArrayList<Candidate>()
        var rejClass = 0
        var rejWindow = 0
        var rejRssi = 0
        var rejRate = 0
        var rejScore = 0
        for (s in sources) {
            if (s.key == quiet.key || s.superseded) continue
            if (s.key in blockedKeys || s.ignored) continue
            if (s.muted && s.key !in tempAudibleKeys) continue
            if (!sameClass(quiet, s) || conflicts(quiet, s)) {
                rejClass++
                continue
            }
            if (s.firstHeardUs < start || s.firstHeardUs > end) {
                rejWindow++
                continue
            }
            if (!BtrxFreshness.freshUs(nowUs, s.lastHeardUs)) continue
            val rssi = s.lastRssiDbm
            val med = if (rssi == null) null else median(readings(s, recentRssi))
            if (rssi == null || med == null) {
                rejRssi++
                continue
            }
            val dRssi = med - quietMed
            if (abs(dRssi) > RSSI_TOL_DB) {
                rejRssi++
                continue
            }
            val rate = perSecond(s)
            if (rate == null) {
                rejRate++
                continue
            }
            val ratio = rate / quietRate
            if (ratio < 1.0 / RATE_RATIO_MAX || ratio > RATE_RATIO_MAX) {
                rejRate++
                continue
            }
            val dtS = (s.firstHeardUs - quiet.lastHeardUs) / 1_000_000.0
            val timeScore = clamp01(1.0 - abs(dtS) / windowS)
            val rssiScore = clamp01(1.0 - abs(dRssi) / RSSI_TOL_DB)
            val rateScore = clamp01(1.0 - abs(ln(ratio)) / ln(RATE_RATIO_MAX))
            val score = 0.4 * timeScore + 0.4 * rssiScore + 0.2 * rateScore
            if (score < MIN_SCORE) {
                rejScore++
                continue
            }
            val reports = if (s.reportsIn > 0) s.reportsIn else s.reportsUsed
            out += Candidate(
                s.key, s.srcId, s.uiName, rssi, reports, score, dRssi, ratio, dtS, rank = 0,
            )
        }
        out.sortWith(compareByDescending<Candidate> { it.score }.thenBy { abs(it.dRssi) }.thenBy { it.label })
        val ranked = out.mapIndexed { i, c -> c.copy(rank = i + 1) }
        val rejects = Rejects(rejClass, rejWindow, rejRssi, rejRate, rejScore)
        return Considered(ranked, rejects, logLine(quiet.uiName, ranked, rejects))
    }

    /** Last up-to-10 RSSI samples. Records one value when the report count moves forward. */
    class Recent {
        private val counts = HashMap<Long, Int>()
        private val samples = HashMap<Long, ArrayDeque<Int>>()

        fun clear() {
            counts.clear()
            samples.clear()
        }

        fun note(sources: List<BtrxBearingSource>) {
            val live = sources.mapTo(HashSet()) { it.key }
            counts.keys.retainAll(live)
            samples.keys.retainAll(live)
            for (s in sources) {
                val prev = counts[s.key]
                counts[s.key] = s.reportsIn
                val rssi = s.lastRssiDbm ?: continue
                if (prev != null && s.reportsIn <= prev) continue
                val q = samples.getOrPut(s.key) { ArrayDeque() }
                q.addLast(rssi)
                while (q.size > RECENT) q.removeFirst()
            }
        }

        fun of(key: Long): List<Int> = samples[key]?.toList() ?: emptyList()
    }

    /** Logs when the ranked labels change. A repeat of the same list returns null. */
    class Watch {
        private var sig: String? = null

        fun clear() { sig = null }

        fun note(quiet: String, ranked: List<Candidate>): String? {
            val next = quiet + "|" + ranked.joinToString(",") { it.label }
            if (next == sig) return null
            sig = next
            return logLine(quiet, ranked)
        }
    }

    /**
     * Holds focus and the pinpoint target. [tick] only ranks. [tap] is the only write.
     */
    class Chooser(var focusKey: Long, var pinpointSrc: Int = 0) {
        fun tick(
            quiet: BtrxBearingSource,
            sources: List<BtrxBearingSource>,
            nowUs: Long,
            recentRssi: Map<Long, List<Int>> = emptyMap(),
            blockedKeys: Set<Long> = emptySet(),
            tempAudibleKeys: Set<Long> = emptySet(),
        ) = rank(quiet, sources, nowUs, recentRssi, blockedKeys, tempAudibleKeys)

        fun tap(c: Candidate, quietLabel: String, via: String): String {
            if (via == VIA_PINPOINT) pinpointSrc = c.srcId else focusKey = c.key
            return followLog(quietLabel, c.label, c.rank, via)
        }
    }

    private fun readings(s: BtrxBearingSource, recent: Map<Long, List<Int>>): List<Int> {
        val saved = recent[s.key].orEmpty().takeLast(RECENT)
        if (saved.isNotEmpty()) return saved
        return listOfNotNull(s.lastRssiDbm)
    }

    private fun median(values: List<Int>): Double? {
        if (values.isEmpty()) return null
        val v = values.sorted()
        val n = v.size
        return if (n % 2 == 1) v[n / 2].toDouble() else (v[n / 2 - 1] + v[n / 2]) / 2.0
    }

    private fun perSecond(s: BtrxBearingSource): Double? {
        val n = if (s.reportsIn > 0) s.reportsIn else s.reportsUsed
        if (n <= 0) return null
        val span = (s.lastHeardUs - s.firstHeardUs).coerceAtLeast(0L) / 1_000_000.0
        if (span <= 0.0) return null
        return n / span
    }

    private fun company(s: BtrxBearingSource) = if (s.companyId != 0) s.companyId else s.make

    private fun samsung42(s: BtrxBearingSource): Boolean {
        val named = s.uiName.startsWith("Samsung", ignoreCase = true) ||
            s.makeName?.equals("Samsung", ignoreCase = true) == true
        val sam = company(s) == BtrxRc33.COMPANY_SAMSUNG || named
        return sam && s.modelKind == BtrxIdentText.MODEL_MFG_TYPE && (s.model and 0xFF) == 0x42
    }

    /**
     * Same company and model kind, both Samsung manufacturer type 0x42, or both
     * company/make 0 with the same known model kind and model value. No make and
     * no model never matches.
     */
    private fun sameClass(a: BtrxBearingSource, b: BtrxBearingSource): Boolean {
        if (samsung42(a) && samsung42(b)) return true
        val ca = company(a)
        val cb = company(b)
        if (ca == 0 && cb == 0) {
            if (!knownModel(a) || !knownModel(b) || a.modelKind != b.modelKind) return false
            val mask = if (a.modelKind == BtrxIdentText.MODEL_MFG_TYPE) 0xFF else 0xFFFF
            return (a.model and mask) == (b.model and mask)
        }
        if (ca == 0 || ca != cb || a.modelKind != b.modelKind) return false
        if (a.modelKind == BtrxIdentText.MODEL_MFG_TYPE && (a.model and 0xFF) != (b.model and 0xFF)) return false
        return true
    }

    private fun knownModel(s: BtrxBearingSource): Boolean =
        (s.modelKind == BtrxIdentText.MODEL_SERVICE || s.modelKind == BtrxIdentText.MODEL_MFG_TYPE) && s.model != 0

    private fun clamp01(v: Double) = v.coerceIn(0.0, 1.0)

    private fun fmt(v: Double): String {
        val text = String.format(Locale.US, "%.2f", v)
        return text.trimEnd('0').trimEnd('.')
    }
}
