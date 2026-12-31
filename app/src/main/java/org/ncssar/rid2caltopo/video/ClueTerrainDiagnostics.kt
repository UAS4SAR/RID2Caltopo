package org.ncssar.rid2caltopo.video

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Counts clue terrain jobs (including losers still winding down after timeout) and main-thread hitches.
 * Emits a single log line every 30 s once any clue terrain work has started.
 */
internal object ClueTerrainDiagnostics {
    private data class RecentWork(val uptimeMs: Long, val tag: String, val durationMs: Double)

    private val activeClueTerrainTasks = AtomicInteger(0)
    private val mainHitchCount = AtomicLong(0)
    private val mapOverlayAttachCount = AtomicLong(0)
    private val lastMapOverlayAttachMs = AtomicLong(0)
    private val lastHitchSourceLogAtMs = AtomicLong(0)
    private val monitorStarted = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recentLock = Any()
    private val recentMainWork = ArrayDeque<RecentWork>()

    fun beginClueTerrainTask() {
        activeClueTerrainTasks.incrementAndGet()
        startMonitorIfNeeded()
    }

    fun endClueTerrainTask() {
        activeClueTerrainTasks.updateAndGet { current -> (current - 1).coerceAtLeast(0) }
    }

    fun noteMapOverlayAttach(elapsedMs: Long) {
        mapOverlayAttachCount.incrementAndGet()
        lastMapOverlayAttachMs.set(elapsedMs)
        noteMainWork("map.overlay", elapsedMs.toDouble())
    }

    fun noteMainWork(tag: String, durationMs: Double = 0.0) {
        val now = SystemClock.uptimeMillis()
        synchronized(recentLock) {
            recentMainWork.addLast(RecentWork(now, tag, durationMs))
            while (recentMainWork.size > 32) recentMainWork.removeFirst()
        }
        startMonitorIfNeeded()
    }

    private fun recentSummary(nowMs: Long): String {
        val parts = synchronized(recentLock) {
            recentMainWork.mapNotNull { item ->
                val age = nowMs - item.uptimeMs
                if (age < 0L || age > 5_000L) null
                else if (item.durationMs > 0.0) {
                    "%s@%dms/%.1fms".format(java.util.Locale.US, item.tag, age, item.durationMs)
                } else {
                    "%s@%dms".format(java.util.Locale.US, item.tag, age)
                }
            }.takeLast(8)
        }
        return if (parts.isEmpty()) "none" else parts.joinToString(",")
    }

    private fun startMonitorIfNeeded() {
        if (!monitorStarted.compareAndSet(false, true)) return
        mainHandler.post {
            var lastFrameAtMs = SystemClock.uptimeMillis()
            val hitchProbe = object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastFrameAtMs > 50L) {
                        val hitches = mainHitchCount.incrementAndGet()
                        val previousLog = lastHitchSourceLogAtMs.get()
                        if (now - previousLog >= 1_000L &&
                            lastHitchSourceLogAtMs.compareAndSet(previousLog, now)
                        ) {
                            android.util.Log.i(
                                "ClueTerrain",
                                "hitch sources mainHitchCount=$hitches " +
                                    "activeClueTerrainTasks=${activeClueTerrainTasks.get()} " +
                                    "mapOverlayAttaches=${mapOverlayAttachCount.get()} " +
                                    "lastMapOverlayMs=${lastMapOverlayAttachMs.get()} " +
                                    "recent=${recentSummary(now)}",
                            )
                        }
                    }
                    lastFrameAtMs = now
                    Choreographer.getInstance().postFrameCallback(this)
                }
            }
            Choreographer.getInstance().postFrameCallback(hitchProbe)
            val report = object : Runnable {
                override fun run() {
                    android.util.Log.i(
                        "ClueTerrain",
                        "diag activeClueTerrainTasks=${activeClueTerrainTasks.get()} " +
                            "mainHitchCount=${mainHitchCount.get()} " +
                            "mapOverlayAttaches=${mapOverlayAttachCount.get()}",
                    )
                    mainHandler.postDelayed(this, 30_000L)
                }
            }
            report.run()
        }
    }
}
