package org.ncssar.rid2caltopo.data

import java.io.File

/**
 * Launch recovery can skip a remux when the finished archive copy is already
 * complete, and can drop hidden partial copies that are no longer the only
 * bytes of a segment. Neither decision guesses: an unknown size is recovered
 * or kept.
 */
internal object RecordingLaunchRecovery {
    /** Plain tracker restore stays under this size. Larger files are left for a later open. */
    const val CHEAP_RESTORE_MAX_BYTES = 32L * 1024L * 1024L
    const val STALE_PARTIAL_MS = 10L * 60L * 1000L

    sealed class Decision {
        data class Skip(val name: String, val bytes: Long, val fragments: Int) : Decision() {
            val logLine: String
                get() = "Skipped recovery; recording already in the archive file=$name bytes=$bytes fragments=$fragments"
        }

        data object Remux : Decision()
    }

    /**
     * Archive length is complete when it matches the retained tracker copy or
     * the size recorded as the archive copy finished. Otherwise null.
     */
    fun verifiedBytes(archiveBytes: Long?, trackerBytes: Long?, recordedBytes: Long?): Long? {
        if (archiveBytes == null || archiveBytes <= 0L) return null
        val matchesTracker = trackerBytes != null && trackerBytes > 0L && trackerBytes == archiveBytes
        val matchesRecorded = recordedBytes != null && recordedBytes > 0L && recordedBytes == archiveBytes
        return if (matchesTracker || matchesRecorded) archiveBytes else null
    }

    fun decide(
        archiveBytes: Long?,
        trackerBytes: Long?,
        recordedBytes: Long?,
        archiveName: String,
        fragmentCount: Int,
    ): Decision {
        val verified = verifiedBytes(archiveBytes, trackerBytes, recordedBytes) ?: return Decision.Remux
        return Decision.Skip(archiveName, verified, fragmentCount)
    }

    /** Runs [remux] only when the archive copy is not verified complete. */
    fun dispatch(decision: Decision, remux: () -> Unit, skip: (String) -> Unit) {
        when (decision) {
            is Decision.Skip -> skip(decision.logLine)
            Decision.Remux -> remux()
        }
    }

    /** True when a short or missing tracker copy can be replaced from the archive without a large copy. */
    fun trackerRestoreBytes(archiveBytes: Long, trackerBytes: Long?): Long? {
        if (archiveBytes <= 0L || archiveBytes > CHEAP_RESTORE_MAX_BYTES) return null
        if (trackerBytes != null && trackerBytes >= archiveBytes) return null
        return archiveBytes
    }

    fun isHiddenPartial(name: String): Boolean {
        if (!name.startsWith(".") || name == "." || name == "..") return false
        if (name.contains('/') || name.contains('\\')) return false
        return name.endsWith(".tmp") || name.endsWith(".partial")
    }

    /** File name with the leading dot and the trailing `.tmp` or `.partial` removed. */
    fun counterpartName(partialName: String): String {
        val stripped = partialName.removePrefix(".")
        return when {
            stripped.endsWith(".tmp") -> stripped.removeSuffix(".tmp")
            stripped.endsWith(".partial") -> stripped.removeSuffix(".partial")
            else -> stripped
        }
    }

    /**
     * `counterpart` or `archived` when [name] may be deleted, otherwise null.
     * A lease, a recent write, or an unproven archive copy keeps the file.
     */
    fun deletionReason(
        name: String,
        lastModifiedMs: Long,
        nowMs: Long,
        leaseActive: Boolean,
        counterpartNonEmpty: Boolean,
        archiveVerified: Boolean,
    ): String? {
        if (leaseActive || !isHiddenPartial(name)) return null
        if (lastModifiedMs <= 0L || nowMs - lastModifiedMs < STALE_PARTIAL_MS) return null
        return when {
            counterpartNonEmpty -> "counterpart"
            archiveVerified -> "archived"
            else -> null
        }
    }

    fun archiveNameForPartial(partialName: String): String? {
        val counterpart = counterpartName(partialName)
        if (counterpart.isBlank()) return null
        val embedded = org.ncssar.rid2caltopo.video.ManagedVideoSessionRecordingCatalog.downloadFileName(counterpart)
        return embedded.takeIf { it.endsWith(".mp4", ignoreCase = true) }
    }

    /**
     * Largest visible catalog file whose download name is [archiveName], or null
     * when no positive-length copy is present.
     */
    fun trackerBytes(roots: List<File>, archiveName: String): Long? {
        var largest: Long? = null
        val seen = HashSet<String>()
        for (root in roots) {
            if (!root.isDirectory) continue
            val pending = ArrayDeque<Pair<File, Int>>()
            pending.add(root to 0)
            while (pending.isNotEmpty()) {
                val (dir, depth) = pending.removeFirst()
                val children = dir.listFiles() ?: continue
                for (child in children) {
                    val key = runCatching { child.canonicalPath }.getOrNull() ?: continue
                    if (!seen.add(key)) continue
                    if (child.isDirectory) {
                        if (depth < 8) pending.add(child to depth + 1)
                    } else if (child.isFile && !child.name.startsWith(".")) {
                        if (org.ncssar.rid2caltopo.video.ManagedVideoSessionRecordingCatalog.downloadFileName(child.name) == archiveName) {
                            val length = child.length()
                            if (length > 0L) largest = maxOf(largest ?: 0L, length)
                        }
                    }
                }
            }
        }
        return largest
    }

    /**
     * Deletes stale hidden partials under [roots]. Returns the log line for each file removed.
     * Visible files, including tracker copies named `.tmp.mp4`, are left in place.
     */
    fun deleteStalePartialFiles(
        roots: List<File>,
        nowMs: Long,
        leaseActive: Boolean,
        archiveVerified: (String) -> Boolean,
    ): List<String> {
        if (leaseActive) return emptyList()
        val logs = ArrayList<String>()
        val seen = HashSet<String>()
        for (root in roots) {
            if (!root.isDirectory) continue
            val pending = ArrayDeque<File>()
            pending.add(root)
            val files = ArrayList<File>()
            while (pending.isNotEmpty()) {
                val dir = pending.removeFirst()
                val children = dir.listFiles() ?: continue
                for (child in children) {
                    val key = runCatching { child.canonicalPath }.getOrNull() ?: continue
                    if (!seen.add(key)) continue
                    if (child.isDirectory) pending.add(child)
                    else if (child.isFile && isHiddenPartial(child.name)) files.add(child)
                }
            }
            for (file in files) {
                val counterpart = File(file.parentFile, counterpartName(file.name))
                val counterpartNonEmpty = counterpart.isFile && counterpart.length() > 0L
                val archiveName = archiveNameForPartial(file.name)
                val archived = !counterpartNonEmpty && archiveName != null && archiveVerified(archiveName)
                val reason = deletionReason(
                    name = file.name,
                    lastModifiedMs = file.lastModified(),
                    nowMs = nowMs,
                    leaseActive = false,
                    counterpartNonEmpty = counterpartNonEmpty,
                    archiveVerified = archived,
                ) ?: continue
                val bytes = file.length()
                if (file.delete()) {
                    logs += "Deleted stale partial file=${file.name} bytes=$bytes reason=$reason"
                }
            }
        }
        return logs
    }
}

/** Sizes recorded when an archive copy of a recording finished. App-private, one small file. */
internal object RecordingFinishedSizes {
    const val FILE_NAME = "recording-finished-bytes.tsv"

    fun lookup(file: File, name: String): Long? = read(file)[name]

    fun remember(file: File, name: String, bytes: Long) {
        if (bytes <= 0L || name.isBlank() || name.contains('\t') || name.contains('\n')) return
        val current = read(file)
        if (current[name] == bytes) return
        val updated = LinkedHashMap(current)
        updated[name] = bytes
        val entries = if (updated.size > 200) updated.entries.toList().takeLast(200) else updated.entries
        val text = entries.joinToString("\n") { (entryName, entryBytes) -> "$entryBytes\t$entryName" } + "\n"
        val directory = file.parentFile ?: return
        val temporary = File(directory, ".${file.name}.${System.nanoTime()}.tmp")
        temporary.writeText(text)
        if (file.exists() && !file.delete()) {
            temporary.delete()
            return
        }
        if (!temporary.renameTo(file)) {
            file.writeText(text)
            temporary.delete()
        }
    }

    fun read(file: File): Map<String, Long> {
        if (!file.isFile) return emptyMap()
        val map = LinkedHashMap<String, Long>()
        for (line in runCatching { file.readLines() }.getOrDefault(emptyList())) {
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val bytes = line.substring(0, tab).toLongOrNull() ?: continue
            val name = line.substring(tab + 1)
            if (bytes > 0L && name.isNotBlank()) map[name] = bytes
        }
        return map
    }
}
