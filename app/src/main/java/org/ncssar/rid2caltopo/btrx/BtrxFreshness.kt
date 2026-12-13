package org.ncssar.rid2caltopo.btrx

/**
 * One age for every BTRX list and count (build 472). Age is host-now minus the host time of
 * the last live report, clamped at zero. A backlog frame does not set that time.
 */
object BtrxFreshness {
    const val MAX_AGE_S = 60L
    const val MAX_AGE_MS = 60_000L
    const val MAX_AGE_US = 60_000_000L

    /** Seconds, `hostNow - lastHeardHost`, clamped at 0. Never heard is not a displayable age. */
    fun ageS(hostNow: Long, lastHeardHost: Long, unitUs: Boolean): Long {
        if (lastHeardHost <= 0L) return Long.MAX_VALUE
        val delta = (hostNow - lastHeardHost).coerceAtLeast(0L)
        return delta / if (unitUs) 1_000_000L else 1_000L
    }

    fun freshUs(hostNowUs: Long, lastHeardHostUs: Long): Boolean =
        lastHeardHostUs > 0L && (hostNowUs - lastHeardHostUs).coerceAtLeast(0L) <= MAX_AGE_US

    fun freshMs(hostNowMs: Long, lastHeardHostMs: Long): Boolean =
        lastHeardHostMs > 0L && (hostNowMs - lastHeardHostMs).coerceAtLeast(0L) <= MAX_AGE_MS

    /**
     * Live report stamps [hostNowMs]. A backlog report keeps [previousHostMs] (0 when none),
     * so a backlog-only source never becomes displayable.
     */
    fun nextLastHeardHostMs(previousHostMs: Long, hostNowMs: Long, backlog: Boolean): Long =
        if (backlog) previousHostMs else hostNowMs
}

/**
 * Nearby Signals and the Pinpoint picker. Order freezes at open or Refresh.
 * New ids are counted, not inserted. Ids that leave the fresh set drop in place.
 */
class BtrxListOrder {
    var frozenIds: List<Long> = emptyList()
        private set
    var heldNewCount: Int = 0
        private set
    var frozen: Boolean = false
        private set

    fun reset() {
        frozenIds = emptyList()
        heldNewCount = 0
        frozen = false
    }

    /** First open or Refresh. [rankedFresh] is strongest-first and already inside 60 s. */
    fun refresh(rankedFresh: List<Long>) {
        val seen = HashSet<Long>()
        val ids = ArrayList<Long>(rankedFresh.size)
        for (id in rankedFresh) if (seen.add(id)) ids += id
        frozenIds = ids
        heldNewCount = 0
        frozen = true
    }

    /** Live pass. Drops ids that are no longer fresh. Does not insert. */
    /** Keep a merged track in its frozen place: the old id becomes the new id. */
    fun retarget(alias: Map<Long, Long>) {
        if (alias.isEmpty()) return
        frozenIds = BtrxRc476.remapIds(frozenIds, alias)
    }

    fun update(freshIds: List<Long>): List<Long> {
        if (!frozen) {
            refresh(freshIds)
            return frozenIds
        }
        val fresh = freshIds.toHashSet()
        val kept = ArrayList<Long>(frozenIds.size)
        val keptSet = HashSet<Long>()
        for (id in frozenIds) if (id in fresh && keptSet.add(id)) kept += id
        frozenIds = kept
        val distinct = LinkedHashSet(freshIds)
        heldNewCount = distinct.count { it !in keptSet }
        return frozenIds
    }
}

/** One `BBBACKLOG` line per connect, after the queued SRC_REPORT burst. No coordinates. */
class BtrxBacklogBurst {
    private var frames = 0
    private var records = 0
    private var minMs = Long.MAX_VALUE
    private var maxMs = Long.MIN_VALUE
    private var emitted = false

    fun reset() {
        frames = 0
        records = 0
        minMs = Long.MAX_VALUE
        maxMs = Long.MIN_VALUE
        emitted = false
    }

    fun note(podTMs: Long, recordCount: Int) {
        if (emitted) return
        frames++
        records += recordCount.coerceAtLeast(0)
        if (podTMs < minMs) minMs = podTMs
        if (podTMs > maxMs) maxMs = podTMs
    }

    fun finish(): String? {
        if (emitted || frames == 0) return null
        emitted = true
        val span = if (maxMs >= minMs) (maxMs - minMs) / 1000L else 0L
        return "BBBACKLOG n=$frames span_s=$span dropped_stale=$records"
    }
}

/**
 * In-memory holders that survive a cached process. Cleared on service start, Desk Pod
 * connect, and Ignore to Scan. Paired pod, saved keys, and user preferences stay.
 */
object BtrxSessionReset {
    val holders = listOf(
        "BtrxBearingLayer.signals",
        "BtrxDeviceInfoStore",
        "BtrxPinpoint.Session",
        "BtrxSrcTarget",
        "BtrxListOrder",
        "BtrxRc33.IgnoreState",
        "BtrxRc33.HideSession",
        "BtrxRc35.CueSession",
        "BtrxRc35.EllipseBook",
        "BtrxBearingLayer.userMuted",
        "BtrxBearingLayer.appIgnored",
        "BtrxRecentSources",
    )

    fun clearStores(
        deviceInfo: BtrxDeviceInfoStore,
        signals: BtrxSignalBook,
        order: BtrxListOrder,
        pinpoint: BtrxPinpoint.Session,
    ) {
        signals.clear()
        deviceInfo.clear()
        order.reset()
        pinpoint.close()
    }
}
