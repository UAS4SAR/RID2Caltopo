package org.ncssar.rid2caltopo.btrx

import java.util.Locale

/**
 * Why the watched (focused) source went quiet. Null when it was heard less than [QUIET_MS] ago.
 * Times are one clock, in milliseconds. The text never names a platform.
 */
object BtrxQuietReason {
    const val QUIET_MS = 10_000L
    const val QUIET_S = 10f
    const val HEALTH_MAX_MS = 90_000L

    /** The reason without its times and counts: changes only when the kind of reason does (for logging once per change). */
    fun kind(reason: String): String = reason.replace(Regex("[0-9]+(:[0-9]{2})*"), "#")

    /** `m:ss`, or `h:mm:ss` from an hour. */
    fun clockMs(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
            else String.format(Locale.US, "%d:%02d", m, sec)
    }

    fun clockSeconds(seconds: Float): String = clockMs((seconds * 1000f).toLong())

    /**
     * @param lastPodFrameMs arrival of the latest frame from the Drone Pod, any type; null if none
     * @param lastOtherHeardMs latest hear of any other source, including muted and ignored
     * @param othersIgnored "Ignore all except this" is holding the other sources
     * @param healthAdvSum latest HEALTH adv_port + adv_stbd; null if no HEALTH
     * @param healthAgeMs age of that HEALTH
     * @param newSince sources first heard after the watched source's last report
     */
    fun reason(
        nowMs: Long,
        watchedLastMs: Long,
        lastPodFrameMs: Long?,
        lastOtherHeardMs: Long?,
        othersIgnored: Boolean,
        healthAdvSum: Int?,
        healthAgeMs: Long?,
        newSince: Int,
        deskConnected: Boolean = false,
        droneConnected: Boolean = false,
        reportsIgnored: Boolean = false,
    ): String? {
        val quiet = nowMs - watchedLastMs
        if (quiet < QUIET_MS) return null
        val q = clockMs(quiet)
        val podGap = if (lastPodFrameMs == null) quiet else nowMs - lastPodFrameMs
        if (podGap >= QUIET_MS) {
            val text = "No reports from the Drone Pod for ${clockMs(podGap)} (radio link)"
            return BtrxRc39Display.omitQuietBanner(text, deskConnected, droneConnected, reportsIgnored)
        }
        val otherGap = if (lastOtherHeardMs == null) Long.MAX_VALUE else nowMs - lastOtherHeardMs
        if (otherGap <= QUIET_MS) {
            val base = "Only this one is quiet ($q); others still heard: it may have changed address or stopped"
            return if (newSince > 0) "$base · $newSince new since" else base
        }
        val healthHears = healthAdvSum != null && healthAgeMs != null && healthAgeMs <= HEALTH_MAX_MS && healthAdvSum > 0
        if (othersIgnored && healthHears) {
            return "Only this one is quiet ($q); the Drone Pod still hears others: it may have changed address or stopped"
        }
        if (othersIgnored) return "Quiet for $q; the others are ignored, so the cause is unknown"
        return "Nothing heard for $q: likely reception (range, height or blocking)"
    }

    /** Watched source from a snapshot, times converted onto the wall clock. */
    fun fromSnapshots(
        sources: List<BtrxBearingSource>,
        focusKey: Long,
        nowMonoUs: Long,
        nowWallMs: Long,
        lastPodFrameWallMs: Long,
        healthAdvSum: Int?,
        healthAtWallMs: Long?,
        othersIgnored: Boolean,
        deskConnected: Boolean = false,
        droneConnected: Boolean = false,
        reportsIgnored: Boolean = false,
    ): String? {
        val src = BtrxBearingView.focusedSource(sources, focusKey) ?: return null
        fun wall(us: Long) = nowWallMs - (nowMonoUs - us) / 1000L
        val others = sources.filter { it.key != src.key }
        return reason(
            nowMs = nowWallMs,
            watchedLastMs = wall(src.lastHeardUs),
            lastPodFrameMs = lastPodFrameWallMs.takeIf { it > 0L },
            lastOtherHeardMs = others.maxOfOrNull { it.lastHeardUs }?.let { wall(it) },
            othersIgnored = othersIgnored,
            healthAdvSum = healthAdvSum,
            healthAgeMs = healthAtWallMs?.let { (nowWallMs - it).coerceAtLeast(0L) },
            newSince = others.count { it.firstHeardUs > src.lastHeardUs },
            deskConnected = deskConnected,
            droneConnected = droneConnected,
            reportsIgnored = reportsIgnored,
        )
    }
}
