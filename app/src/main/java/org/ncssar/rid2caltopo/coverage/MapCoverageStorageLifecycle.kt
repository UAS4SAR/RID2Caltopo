package org.ncssar.rid2caltopo.coverage

import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Coverage storage lifecycle. Stage 1 gzips the live grid files of incidents untouched for
 * [archiveAfterDays] days; stage 2 deletes incidents still untouched [deleteAfterDays] days after they
 * were archived. The active incident is never touched. Opening an incident unarchives it transparently.
 * All functions do disk I/O and must run off the main thread.
 */
object MapCoverageStorageLifecycle {
    const val DEFAULT_ARCHIVE_AFTER_DAYS = 10
    const val DEFAULT_DELETE_AFTER_DAYS = 50
    const val MAX_DAYS = 3650
    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private val lock = Any()

    fun clampDays(days: Int): Int = days.coerceIn(1, MAX_DAYS)

    private fun liveFile(directory: File, incidentId: String, mode: CoverageSensorMode) =
        File(directory, MapCoverageStore.fileName(incidentId, mode))

    private fun gzOf(f: File) = File(f.parentFile, f.name + ".gz")

    private fun safeIncident(id: String): String {
        val cleaned = id.map { if (it.isLetterOrDigit() || it == '-' || it == '_') it else '_' }.joinToString("").trim('_')
        return cleaned.ifEmpty { "default" }
    }

    /** Restores gzip-archived live grid files of [incidentId] to plain `.json` and resets their modification time. */
    fun unarchiveLiveFile(directory: File, incidentId: String, mode: CoverageSensorMode) = synchronized(lock) {
        val plain = liveFile(directory, incidentId, mode)
        val gz = gzOf(plain)
        if (plain.exists() || !gz.isFile) return@synchronized
        try {
            val bytes = GZIPInputStream(gz.inputStream()).use { it.readBytes() }
            val tmp = File(directory, plain.name + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(plain)) { plain.writeBytes(bytes); tmp.delete() }
            plain.setLastModified(System.currentTimeMillis())
            gz.delete()
        } catch (_: Exception) {
            // Leave the archive in place if it cannot be read.
        }
    }

    private class Incident(val safe: String) {
        var newestLiveMs = 0L
        var newestArchivedMs = 0L
        var hasLive = false
        var hasGz = false
    }

    private val liveName = Regex("^coverage-(.+?)(-ir)?\\.json(\\.gz)?$")

    private fun incidents(directory: File): Map<String, Incident> {
        val map = LinkedHashMap<String, Incident>()
        for (f in directory.listFiles() ?: emptyArray()) {
            if (!f.isFile) continue
            val m = liveName.matchEntire(f.name) ?: continue
            val inc = map.getOrPut(m.groupValues[1]) { Incident(m.groupValues[1]) }
            if (f.name.endsWith(".gz")) { inc.hasGz = true; inc.newestArchivedMs = maxOf(inc.newestArchivedMs, f.lastModified()) }
            else { inc.hasLive = true; inc.newestLiveMs = maxOf(inc.newestLiveMs, f.lastModified()) }
        }
        val archives = File(directory, "coverage-archives")
        for (d in archives.listFiles() ?: emptyArray()) if (d.isDirectory) map.getOrPut(d.name) { Incident(d.name) }
        return map
    }

    private fun gzipFile(f: File) {
        val gz = gzOf(f)
        val tmp = File(f.parentFile, gz.name + ".tmp")
        tmp.writeBytes(MapCoverageArchiveStore.gzipBytes(f.readText()))
        if (!tmp.renameTo(gz)) { gz.writeBytes(tmp.readBytes()); tmp.delete() }
        gz.setLastModified(f.lastModified())
        f.delete()
    }

    data class Result(val archivedIncidents: Int, val deletedIncidents: Int)

    /** Runs both stages. [activeIncidentId] is skipped. */
    fun run(
        directory: File,
        activeIncidentId: String?,
        archiveAfterDays: Int = DEFAULT_ARCHIVE_AFTER_DAYS,
        deleteAfterDays: Int = DEFAULT_DELETE_AFTER_DAYS,
        nowMs: Long = System.currentTimeMillis(),
    ): Result = synchronized(lock) {
        if (!directory.isDirectory) return@synchronized Result(0, 0)
        val active = activeIncidentId?.let { safeIncident(it.ifBlank { "standalone" }) }
        val archiveMs = clampDays(archiveAfterDays) * DAY_MS
        val deleteMs = clampDays(deleteAfterDays) * DAY_MS
        var archived = 0
        var deleted = 0
        for (inc in incidents(directory).values) {
            if (inc.safe == active) continue
            // Stage 1: untouched live files -> gzip.
            if (inc.hasLive && nowMs - inc.newestLiveMs >= archiveMs) {
                var stamp = 0L
                for (suffix in listOf("", "-ir")) {
                    val plain = File(directory, "coverage-${inc.safe}$suffix.json")
                    if (plain.isFile) { stamp = maxOf(stamp, plain.lastModified()); gzipFile(plain) }
                }
                // Archive time is when stage 1 ran, so stage 2 counts from here.
                for (suffix in listOf("", "-ir")) {
                    val gz = File(directory, "coverage-${inc.safe}$suffix.json.gz")
                    if (gz.isFile) gz.setLastModified(nowMs)
                }
                archived++
            }
            // Gzip any plain archive grid snapshots of this incident.
            val adir = File(File(directory, "coverage-archives"), inc.safe)
            for (f in adir.listFiles() ?: emptyArray()) {
                if (f.isFile && f.name.endsWith(".grid.json")) gzipFile(f)
            }
            // Stage 2: archived and untouched for deleteAfterDays since archiving.
            val gzs = listOf("", "-ir").map { File(directory, "coverage-${inc.safe}$it.json.gz") }.filter { it.isFile }
            val liveNow = listOf("", "-ir").any { File(directory, "coverage-${inc.safe}$it.json").isFile }
            if (gzs.isNotEmpty() && !liveNow) {
                val archivedAt = gzs.maxOf { it.lastModified() }
                if (nowMs - archivedAt >= deleteMs) {
                    gzs.forEach { it.delete() }
                    for (suffix in listOf("", "-ir")) {
                        File(directory, "coverage-${inc.safe}$suffix.archived.grid.json").delete()
                        File(directory, "coverage-${inc.safe}$suffix.archived.grid.json.gz").delete()
                    }
                    adir.deleteRecursively()
                    deleted++
                }
            }
        }
        Result(archived, deleted)
    }

    /** Total bytes of all coverage data: live grid files (plain or gzip), unsaved markers and coverage-archives. */
    fun totalCoverageBytes(directory: File): Long {
        var total = 0L
        for (f in directory.listFiles() ?: emptyArray()) {
            if (f.isFile && f.name.startsWith("coverage-")) total += f.length()
        }
        val archives = File(directory, "coverage-archives")
        if (archives.isDirectory) archives.walkTopDown().forEach { if (it.isFile) total += it.length() }
        return total
    }

    fun formatBytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes bytes"
        bytes < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}

/** Persisted lifecycle settings (days). */
object MapCoverageStorageSettings {
    private const val KEY_ARCHIVE = "coverage_archive_after_days"
    private const val KEY_DELETE = "coverage_delete_after_days"

    fun archiveAfterDays(prefs: android.content.SharedPreferences): Int =
        MapCoverageStorageLifecycle.clampDays(prefs.getInt(KEY_ARCHIVE, MapCoverageStorageLifecycle.DEFAULT_ARCHIVE_AFTER_DAYS))

    fun deleteAfterDays(prefs: android.content.SharedPreferences): Int =
        MapCoverageStorageLifecycle.clampDays(prefs.getInt(KEY_DELETE, MapCoverageStorageLifecycle.DEFAULT_DELETE_AFTER_DAYS))

    fun save(prefs: android.content.SharedPreferences, archiveAfterDays: Int, deleteAfterDays: Int) {
        prefs.edit()
            .putInt(KEY_ARCHIVE, MapCoverageStorageLifecycle.clampDays(archiveAfterDays))
            .putInt(KEY_DELETE, MapCoverageStorageLifecycle.clampDays(deleteAfterDays))
            .apply()
    }
}
