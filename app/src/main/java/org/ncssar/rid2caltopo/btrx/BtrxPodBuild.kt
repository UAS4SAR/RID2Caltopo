package org.ncssar.rid2caltopo.btrx

import java.util.Locale

/**
 * Paired Drone Pod build evidence (RC-38). No clock and no radio: every call takes [nowMs].
 * The latest evidence wins. Evidence older than [FRESH_MS] reads [Status.Unknown]. Nothing
 * is remembered once it is superseded or stale. Desk Pod HEALTH is not an input.
 */
class BtrxPodBuild {
    sealed class Status {
        data object Unknown : Status()
        data class Old(val build: Int?) : Status()
        data class Ok(val build: Int?) : Status()
    }

    private data class Evidence(val status: Status, val atMs: Long)

    @Volatile private var evidence: Evidence? = null

    fun onHealth(build: Int, nowMs: Long) {
        evidence = Evidence(
            if (build >= BtrxProtocol.BUILD_SRC_REPORT) Status.Ok(build) else Status.Old(build),
            nowMs,
        )
    }

    /** SRC_REPORT and NEW_SIGNAL are only sent by a 0x0111 pod. Clears [Status.Old]. */
    fun onSrcReportOrNewSignal(nowMs: Long) {
        val keep = when (val prior = fresh(nowMs)) {
            is Status.Ok -> prior.build
            is Status.Old -> prior.build
            else -> null
        }
        evidence = Evidence(Status.Ok(keep), nowMs)
    }

    /**
     * STEER 0x73 or DETECT2 0x78 while the fresh status is [Status.Unknown] proves an older pod.
     * DETECT, GATTQ_GET, and GATTQ_RES do not. A retired frame never overrides fresh [Status.Ok].
     */
    fun onRetired(type: Int, nowMs: Long) {
        if (type != BtrxProtocol.STEER && type != BtrxProtocol.DETECT2) return
        if (status(nowMs) !is Status.Unknown) return
        evidence = Evidence(Status.Old(null), nowMs)
    }

    fun reset() {
        evidence = null
    }

    fun status(nowMs: Long): Status = fresh(nowMs) ?: Status.Unknown

    fun tooOld(nowMs: Long): Boolean = status(nowMs) is Status.Old

    fun waiting(nowMs: Long): Boolean = status(nowMs) is Status.Unknown

    private fun fresh(nowMs: Long): Status? {
        val e = evidence ?: return null
        val age = nowMs - e.atMs
        if (age < 0L || age <= FRESH_MS) return e.status
        return null
    }

    companion object {
        /** Five HEALTH periods. HEALTH arrives about every 30 s. */
        const val FRESH_MS = 150_000L

        const val WAITING_FOR_POD = "Waiting for Drone Pod"

        fun oldText(build: Int?): String = if (build == null) {
            "Drone Pod firmware too old (older than build 0x0111). This app needs build 0x0111 or later."
        } else {
            "Drone Pod firmware too old (build 0x%04X). This app needs build 0x0111 or later.".format(Locale.US, build)
        }

        /** Used when a caller still has only a build number (older readiness tests). */
        fun inferred(build: Int?): Status = when {
            build == null -> Status.Unknown
            build < BtrxProtocol.BUILD_SRC_REPORT -> Status.Old(build)
            else -> Status.Ok(build)
        }
    }
}
