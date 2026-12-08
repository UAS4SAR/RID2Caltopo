package org.ncssar.rid2caltopo.data

import android.content.ContentResolver
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import org.ncssar.rid2caltopo.video.ManagedVideoSessionRecordingCatalog

object MediaMTXRecordingSync {
    private const val TAG = "MediaMTXRecordingSync"
    private const val DEFAULT_SAMPLE_BUFFER_SIZE = 1024 * 1024

    @JvmStatic
    fun getRecordingStagingDir(context: Context): File {
        val durable = File(context.filesDir, "mediamtx-recordings")
        if (CaltopoClient.GetArchiveUri() == null) {
            return org.ncssar.rid2caltopo.storage.TemporaryStorage.directory(context, "recording-staging")
        }
        // A read-only or failing archive keeps recordings in durable tablet storage; they are
        // copied to the archive folder once it can be written again.
        if (!org.ncssar.rid2caltopo.app.ArchiveWritability.writable) return durable
        RecordingSaveProgress.update(RecordingSaveProgress.Step.CHECKING_STORAGE)
        val ready = try {
            org.ncssar.rid2caltopo.storage.OperationalStorage.tryRequireRecorderReady(context)
        } catch (error: Exception) {
            if (org.ncssar.rid2caltopo.app.ArchiveWritability.noteFailure(error, "recorder preparation")) return durable
            throw error
        }
        return if (ready) durable
        else org.ncssar.rid2caltopo.storage.TemporaryStorage.directory(context, "recording-staging")
    }

    /**
     * [getRecordingStagingDir] for callers on worker threads that must not fail: any error
     * (retained state on a missing card, a failed concurrent preparation, …) is logged and
     * recording stages in temporary storage instead.
     */
    @JvmStatic
    fun recordingStagingDirOrTemporary(context: Context): File = try {
        getRecordingStagingDir(context)
    } catch (error: Exception) {
        CaltopoClient.CTWarn(TAG, "Recorder preparation failed; staging recordings in temporary storage: ${error.message}")
        org.ncssar.rid2caltopo.storage.TemporaryStorage.directory(context, "recording-staging")
    }

    /**
     * The staging root [getRecordingStagingDir] will choose, without preparing recorder
     * state in Archive Dir. Used to write the MediaMTX config before the listener opens;
     * recording itself is only switched on once the recorder is ready.
     */
    @JvmStatic
    fun recordingStagingDirWithoutPreparing(context: Context): File =
        if (CaltopoClient.GetArchiveUri() == null) {
            org.ncssar.rid2caltopo.storage.TemporaryStorage.directory(context, "recording-staging")
        } else {
            File(context.filesDir, "mediamtx-recordings")
        }

    @JvmStatic
    @JvmOverloads
    @Synchronized
    fun syncAll(context: Context, streamPath: String? = null, completedFilePath: String? = null) {
        try {
            // Preparation can fail while recovering Archive Dir. This also runs during
            // service teardown, where an uncaught worker exception kills the whole app.
            val stagingRoot = getRecordingStagingDir(context)
            if (!stagingRoot.exists()) return
            check(completedFilePath == null || !streamPath.isNullOrBlank()) { "Recording completion is missing its stream path" }
            if (streamPath.isNullOrBlank()) {
                syncDirectoryTree(context, stagingRoot, "")
            } else {
                val source = File(stagingRoot, streamPath)
                check(source.canonicalFile.toPath().startsWith(stagingRoot.canonicalFile.toPath())) { "Invalid recording stream path" }
                syncStreamPath(context, source, streamPath, completedFilePath)
            }
            deleteEmptyDirectories(stagingRoot)
            CaltopoClient.CTDebug(TAG, "syncAll() completed path=$streamPath")
        } catch (e: Exception) {
            CaltopoClient.CTError(TAG, "syncAll() raised for path=$streamPath", e)
        }
    }

    /** Fragments one stream path left staged by an earlier run. */
    data class OrphanedRecording(val streamPath: String, val fragments: List<File>)

    /**
     * Lists staged fragments before MediaMTX launches. Anything staged then belongs to an
     * earlier run (for example the app was killed by an update mid-recording), so it can be
     * normalized after the RTMP listener is up instead of holding the server start.
     */
    @JvmStatic
    fun snapshotOrphanedRecordings(context: Context): List<OrphanedRecording> =
        try {
            // Never prepares Archive Dir state: this runs before the RTMP listener opens.
            // Temporary staging is per process, so only the app-private root can hold orphans.
            if (CaltopoClient.GetArchiveUri() == null) emptyList()
            else snapshotOrphanedRecordings(File(context.filesDir, "mediamtx-recordings"))
        } catch (e: Exception) {
            CaltopoClient.CTError(TAG, "snapshotOrphanedRecordings() raised", e)
            emptyList()
        }

    @JvmStatic
    fun snapshotOrphanedRecordings(stagingRoot: File): List<OrphanedRecording> {
        if (!stagingRoot.isDirectory) return emptyList()
        val found = ArrayList<OrphanedRecording>()
        fun walk(dir: File, relativePath: String) {
            val children = dir.listFiles()?.sortedBy { it.name } ?: return
            val fragments = children.filter { it.isFile && isMediaFragment(it) }
            if (fragments.isNotEmpty() && relativePath.isNotBlank()) {
                found += OrphanedRecording(relativePath, fragments)
            }
            children.filter { it.isDirectory }.forEach { child ->
                walk(child, if (relativePath.isBlank()) child.name else "$relativePath/${child.name}")
            }
        }
        walk(stagingRoot, "")
        return found
    }

    /** Normalizes only the fragments captured by [snapshotOrphanedRecordings]. */
    @JvmStatic
    @Synchronized
    fun syncOrphanedRecordings(context: Context, orphans: List<OrphanedRecording>) {
        orphans.forEach { orphan ->
            try {
                // Already-archived check uses the snapshot's fragment names and does not
                // prepare recorder storage. Remux runs only when that check cannot prove
                // the archive copy is complete.
                val fragments = orphan.fragments.filter { it.isFile && isMediaFragment(it) }.sortedBy { it.name }
                if (fragments.isEmpty()) {
                    CaltopoClient.CTDebug(TAG, "Orphaned recording already gone path=${orphan.streamPath}")
                    return@forEach
                }
                val archiveName = archiveRecordingFileName(orphan.streamPath, fragments.first())
                val archive = archiveCopy(context, orphan.streamPath, archiveName)
                val trackerBytes = RecordingLaunchRecovery.trackerBytes(catalogRoots(context), archiveName)
                val recordedBytes = RecordingFinishedSizes.lookup(finishedSizesFile(context), archiveName)
                val decision = RecordingLaunchRecovery.decide(
                    archiveBytes = archive?.length,
                    trackerBytes = trackerBytes,
                    recordedBytes = recordedBytes,
                    archiveName = archiveName,
                    fragmentCount = fragments.size,
                )
                RecordingLaunchRecovery.dispatch(
                    decision,
                    remux = {
                        val stagingRoot = getRecordingStagingDir(context)
                        val source = File(stagingRoot, orphan.streamPath)
                        check(source.canonicalFile.toPath().startsWith(stagingRoot.canonicalFile.toPath())) { "Invalid recording stream path" }
                        syncStreamPath(context, source, orphan.streamPath, onlyFragments = orphan.fragments)
                        CaltopoClient.CTDebug(TAG, "Synced orphaned recording path=${orphan.streamPath} fragments=${orphan.fragments.size}")
                    },
                    skip = { line ->
                        val skipped = decision as RecordingLaunchRecovery.Decision.Skip
                        CaltopoClient.CTInfo(TAG, line)
                        RecordingFinishedSizes.remember(finishedSizesFile(context), skipped.name, skipped.bytes)
                        fragments.forEach { fragment ->
                            if (!org.ncssar.rid2caltopo.storage.OperationalStorage.removeIfManaged(fragment)) {
                                CaltopoClient.CTWarn(TAG, "Unable to delete staged fragment ${fragment.absolutePath}")
                            }
                        }
                        if (archive != null) {
                            restoreTrackerFromArchiveIfCheap(context, orphan.streamPath, archive.document, skipped.bytes, trackerBytes)
                        }
                    },
                )
            } catch (e: Exception) {
                CaltopoClient.CTError(TAG, "syncOrphanedRecordings() raised for path=${orphan.streamPath}", e)
            }
        }
    }

    /**
     * Archive writable again: merges and copies recordings kept in tablet storage while it was
     * not. Skips fragments still being written (modified within [SETTLED_MS]).
     */
    @JvmStatic
    fun syncSettledStagedRecordings(context: Context) {
        val root = recordingStagingDirWithoutPreparing(context)
        val now = System.currentTimeMillis()
        val settled = settledRecordings(snapshotOrphanedRecordings(root), now)
        if (settled.isNotEmpty()) {
            CaltopoClient.CTDebug(TAG, "Copying ${settled.sumOf { it.fragments.size }} recording fragment(s) kept in tablet storage")
            syncOrphanedRecordings(context, settled)
        }
        deleteStalePartialCopies(context)
    }

    internal const val SETTLED_MS = 30_000L

    internal fun settledRecordings(found: List<OrphanedRecording>, nowMs: Long): List<OrphanedRecording> =
        found.mapNotNull { orphan ->
            val done = orphan.fragments.filter { nowMs - it.lastModified() >= SETTLED_MS }
            if (done.isEmpty()) null else OrphanedRecording(orphan.streamPath, done)
        }

    private fun syncDirectoryTree(
        context: Context,
        root: File,
        relativePath: String,
    ) {
        val children = root.listFiles()?.sortedBy { it.name } ?: return
        val mediaFiles = children.filter { it.isFile && isMediaFragment(it) }
        if (mediaFiles.isNotEmpty()) {
            syncStreamPath(context, root, relativePath)
        }
        children
            .filter { it.isDirectory }
            .forEach { child ->
                val childRelative = if (relativePath.isBlank()) child.name else "$relativePath/${child.name}"
                syncDirectoryTree(context, child, childRelative)
            }
    }

    private fun syncStreamPath(
        context: Context,
        sourceRoot: File,
        streamPath: String,
        completedFilePath: String? = null,
        onlyFragments: List<File>? = null,
    ) {
        if (!sourceRoot.exists()) return
        val fragments = (onlyFragments
            ?: completedFilePath?.let { completedRecordingFragment(sourceRoot, it) }
            ?: sourceRoot.listFiles().orEmpty().toList())
            .filter { it.isFile && isMediaFragment(it) }.sortedBy { it.name }
        if (fragments.isEmpty()) return
        if (CaltopoClient.GetArchiveUri() != null && !org.ncssar.rid2caltopo.app.ArchiveWritability.writable) {
            // Archive folder is read-only/failing: keep the fragments in tablet storage. They are
            // merged and copied by [syncSettledStagedRecordings] once the archive is writable again.
            CaltopoClient.CTWarn(TAG, "Archive not writable; recording kept in tablet storage path=$streamPath fragments=${fragments.size} bytes=${fragments.sumOf { it.length() }}")
            return
        }

        // File-age heuristics must not expire a finalizer that is actually running.
        // The source days are fixed before remuxing; today remains protected separately.
        val protections = (fragments.map { org.ncssar.rid2caltopo.app.todayArchiveDirectoryName(Date(it.lastModified())) } +
            org.ncssar.rid2caltopo.app.todayArchiveDirectoryName())
            .distinct().map { day ->
                val owner = "finalize-" + java.util.UUID.randomUUID()
                org.ncssar.rid2caltopo.app.FlightStorage.protect(day, owner)
                owner
            }
        try {
            RecordingSaveProgress.update(RecordingSaveProgress.Step.PREPARING)
            // Preserve the closed file's final tail/header before a catalog operation
            // can wait for bulk readiness, including when the app is shutting down.
            if (CaltopoClient.GetArchiveUri() != null) {
                fragments.forEach { org.ncssar.rid2caltopo.storage.OperationalStorage.retainGrowingRecording(it) }
            }
            val todaysTrackDir = CaltopoClient.GetTodaysTrackDir()
            val mergedFile = tempMergedRecordingFile(context, streamPath, fragments.first())

            try {
                if (org.ncssar.rid2caltopo.video.ffmpeg.FfmpegBridge.preserveSEIOriginals) {
                    // Retain original MediaMTX bytes before normalized remux/deletion.
                    val researchRoot = File(context.filesDir, "video-sei-originals")
                    val researchDir = File(researchRoot, streamPath.replace(Regex("[^A-Za-z0-9_-]"), "_"))
                    check(researchDir.isDirectory || researchDir.mkdirs()) { "Cannot preserve research originals" }
                    fragments.forEach { fragment ->
                        val original = File(researchDir, fragment.name)
                        if (!original.exists()) fragment.copyTo(original)
                        check(original.length() == fragment.length()) { "Incomplete research original" }
                        org.ncssar.rid2caltopo.storage.OperationalStorage.retain(original)
                    }
                    CaltopoClient.CTLog("RESEARCH", "DjiSeiPayload", "Preserved original fragments path=${researchDir.absolutePath}")
                }
                remuxMp4Sequence(fragments, mergedFile)
                if (todaysTrackDir != null) {
                    val targetDir = ensureTargetDir(todaysTrackDir, streamPath)
                    val preferredName = archiveRecordingFileName(streamPath, fragments.first())
                    copyFileInto(
                        resolver = context.contentResolver,
                        sourceFile = mergedFile,
                        targetDir = targetDir,
                        preferredName = preferredName,
                    )
                } else {
                    CaltopoClient.CTWarn(
                        TAG,
                        "Track archive unavailable; retaining recording for tracker access only path=$streamPath",
                    )
                }
                RecordingSaveProgress.update(RecordingSaveProgress.Step.SAVING_TRACKER)
                check(ManagedVideoSessionRecordingCatalog.retain(
                    context = context,
                    mergedFile = mergedFile,
                    streamPath = streamPath,
                ) != null) { "The completed recording could not be retained; original fragments were kept." }
                fragments.forEach { fragment ->
                    if (!org.ncssar.rid2caltopo.storage.OperationalStorage.removeIfManaged(fragment)) {
                        CaltopoClient.CTWarn(TAG, "Unable to delete staged fragment ${fragment.absolutePath}")
                    }
                }
            } finally {
                if (mergedFile.exists() && !org.ncssar.rid2caltopo.storage.OperationalStorage.removeIfManaged(mergedFile)) {
                    CaltopoClient.CTWarn(TAG, "Unable to delete temp merged recording ${mergedFile.absolutePath}")
                }
            }
            deleteEmptyDirectories(sourceRoot)
        } finally {
            protections.forEach(org.ncssar.rid2caltopo.app.FlightStorage::release)
        }
    }

    private fun remuxMp4Sequence(inputFiles: List<File>, outputFile: File) {
        val firstInput = inputFiles.firstOrNull()
            ?: throw IllegalArgumentException("No input files to remux.")
        val firstLayout = readTrackLayout(firstInput)
        if (firstLayout.trackIndices.isEmpty()) {
            throw IllegalStateException("No audio/video tracks found in ${firstInput.absolutePath}")
        }

        val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val muxerTrackMap = LinkedHashMap<Int, Int>()
        firstLayout.trackIndices.forEach { trackIndex ->
            val format = firstLayout.formats.getValue(trackIndex)
            muxerTrackMap[trackIndex] = muxer.addTrack(format)
        }
        muxer.start()

        try {
            val maximumSampleSize = maxSampleBufferSize(inputFiles, firstLayout.trackIndices)
            val readBuffer = ByteBuffer.allocateDirect(maximumSampleSize)
            val writeBuffer = ByteBuffer.allocateDirect(maximumSampleSize * 2)
            var nextSegmentOffsetUs = 0L
            inputFiles.forEach { inputFile ->
                nextSegmentOffsetUs = appendMp4IntoMuxer(
                    inputFile = inputFile,
                    muxer = muxer,
                    muxerTrackMap = muxerTrackMap,
                    trackFormats = firstLayout.formats,
                    readBuffer = readBuffer,
                    writeBuffer = writeBuffer,
                    segmentOffsetUs = nextSegmentOffsetUs,
                )
            }
        } finally {
            muxer.stop()
            muxer.release()
        }
    }

    private fun appendMp4IntoMuxer(
        inputFile: File,
        muxer: MediaMuxer,
        muxerTrackMap: Map<Int, Int>,
        trackFormats: Map<Int, MediaFormat>,
        readBuffer: ByteBuffer,
        writeBuffer: ByteBuffer,
        segmentOffsetUs: Long,
    ): Long {
        val extractor = MediaExtractor()
        extractor.setDataSource(inputFile.absolutePath)
        muxerTrackMap.keys.forEach(extractor::selectTrack)

        return try {
            var segmentFirstPtsUs = Long.MIN_VALUE
            var segmentLastWrittenPtsUs = segmentOffsetUs
            val lastWrittenPtsUsByTrack = mutableMapOf<Int, Long>()
            val h264Assemblers = trackFormats.mapNotNull { (trackIndex, format) ->
                if (format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC) {
                    trackIndex to H264ArchiveAccessUnitAssembler()
                } else {
                    null
                }
            }.toMap()
            val h264Timings = h264Assemblers.keys.associateWith { trackIndex ->
                val format = trackFormats.getValue(trackIndex)
                val nominalFps = if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                    format.getInteger(MediaFormat.KEY_FRAME_RATE).takeIf { it > 0 } ?: 30
                } else 30
                H264ArchiveTiming(nominalFps)
            }
            val bufferInfo = android.media.MediaCodec.BufferInfo()

            fun writeSample(trackIndex: Int, sample: H264ArchiveAccessUnitAssembler.Sample) {
                val muxerTrackIndex = muxerTrackMap.getValue(trackIndex)
                val timing = h264Timings[trackIndex]
                val requestedPresentationTimeUs = if (
                    timing != null && sample.data.hasVclH264NalUnit()
                ) {
                    timing.nextPresentationTimeUs(sample.presentationTimeUs)
                } else {
                    sample.presentationTimeUs
                }
                val lastTrackPtsUs = lastWrittenPtsUsByTrack[trackIndex]
                val presentationTimeUs = if (
                    lastTrackPtsUs != null && requestedPresentationTimeUs <= lastTrackPtsUs
                ) {
                    lastTrackPtsUs + 1L
                } else {
                    requestedPresentationTimeUs
                }
                require(sample.data.size <= writeBuffer.capacity()) {
                    "Combined media sample exceeds archive buffer capacity"
                }
                writeBuffer.clear()
                writeBuffer.put(sample.data)
                writeBuffer.flip()
                bufferInfo.set(0, sample.data.size, presentationTimeUs, sample.flags)
                muxer.writeSampleData(muxerTrackIndex, writeBuffer, bufferInfo)
                lastWrittenPtsUsByTrack[trackIndex] = presentationTimeUs
                segmentLastWrittenPtsUs = maxOf(segmentLastWrittenPtsUs, presentationTimeUs)
            }

            while (true) {
                val trackIndex = extractor.sampleTrackIndex
                if (trackIndex < 0) break
                val muxerTrackIndex = muxerTrackMap[trackIndex]
                if (muxerTrackIndex == null) {
                    extractor.advance()
                    continue
                }

                readBuffer.clear()
                val sampleSize = extractor.readSampleData(readBuffer, 0)
                if (sampleSize < 0) break

                val sampleTimeUs = extractor.sampleTime
                if (segmentFirstPtsUs == Long.MIN_VALUE) {
                    segmentFirstPtsUs = if (sampleTimeUs >= 0L) sampleTimeUs else 0L
                }
                val presentationTimeUs = segmentOffsetUs + maxOf(0L, sampleTimeUs - segmentFirstPtsUs)
                val sampleData = ByteArray(sampleSize)
                readBuffer.position(0)
                readBuffer.get(sampleData)
                val sample = H264ArchiveAccessUnitAssembler.Sample(
                    data = sampleData,
                    presentationTimeUs = presentationTimeUs,
                    flags = extractor.sampleFlags,
                )
                val readySamples = h264Assemblers[trackIndex]?.offer(sample) ?: listOf(sample)
                readySamples.forEach { ready -> writeSample(trackIndex, ready) }
                extractor.advance()
            }

            h264Assemblers.forEach { (trackIndex, assembler) ->
                assembler.discardTrailingSei()
                CaltopoClient.CTDebug(
                    TAG,
                    "Normalized recording segment file=${inputFile.name}" +
                        " track=$trackIndex frames=${h264Timings.getValue(trackIndex).pictureCount}" +
                        " mergedSei=${assembler.mergedSeiCount}" +
                        " discardedSei=${assembler.discardedSeiCount}" +
                        " timing=source",
                )
            }

            maxOf(
                segmentLastWrittenPtsUs + 1L,
                h264Timings.values.maxOfOrNull { timing ->
                    timing.endOffsetUs(segmentOffsetUs)
                } ?: segmentOffsetUs,
            )
        } finally {
            extractor.release()
        }
    }

    private fun readTrackLayout(inputFile: File): TrackLayout {
        val extractor = MediaExtractor()
        extractor.setDataSource(inputFile.absolutePath)
        return try {
            val trackIndices = mutableListOf<Int>()
            val formats = LinkedHashMap<Int, MediaFormat>()
            for (trackIndex in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(trackIndex)
                val mimeType = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mimeType.startsWith("video/") && !mimeType.startsWith("audio/")) continue
                trackIndices += trackIndex
                formats[trackIndex] = format
            }
            TrackLayout(trackIndices = trackIndices, formats = formats)
        } finally {
            extractor.release()
        }
    }

    private fun maxSampleBufferSize(inputFiles: List<File>, trackIndices: List<Int>): Int {
        var maxSize = DEFAULT_SAMPLE_BUFFER_SIZE
        inputFiles.forEach { inputFile ->
            val extractor = MediaExtractor()
            extractor.setDataSource(inputFile.absolutePath)
            try {
                trackIndices.forEach { trackIndex ->
                    if (trackIndex >= extractor.trackCount) return@forEach
                    val format = extractor.getTrackFormat(trackIndex)
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxSize = maxOf(maxSize, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                }
            } finally {
                extractor.release()
            }
        }
        return maxSize
    }

    private fun tempMergedRecordingFile(context: Context, streamPath: String, firstFragment: File): File {
        val timestamp = recordingTimestamp(firstFragment)
        val designator = archiveDesignator(streamPath)
        val safeTimestamp = timestamp.ifBlank { fallbackTimestamp() }
        val fileName = "${designator}_${safeTimestamp}.tmp.mp4"
        return File(getMergedRecordingRoot(context), "$streamPath/$fileName").apply {
            parentFile?.mkdirs()
        }
    }

    private fun getMergedRecordingRoot(context: Context): File =
        if (CaltopoClient.GetArchiveUri() == null) org.ncssar.rid2caltopo.storage.TemporaryStorage.directory(context, "recording-remux")
        else File(context.filesDir, "mediamtx-recordings-merged")

    internal fun archiveRecordingFileName(streamPath: String, firstFragment: File): String {
        val designator = archiveDesignator(streamPath)
        val timestamp = recordingTimestamp(firstFragment).ifBlank { fallbackTimestamp() }
        return "${designator}_${timestamp}.mp4"
    }

    private fun archiveDesignator(streamPath: String): String =
        streamPath.substringAfterLast('/').ifBlank { "recording" }

    private fun recordingTimestamp(firstFragment: File): String {
        return archiveTimestampFromFragmentName(firstFragment.name).orEmpty()
    }

    private fun fallbackTimestamp(): String =
        SimpleDateFormat("ddMMMyyyy_HHmmss_z", Locale.US).format(Date())

    internal fun archiveTimestampFromFragmentName(
        name: String,
        localZone: ZoneId = ZoneId.systemDefault(),
    ): String? {
        Regex("""(?:^|_)(\d{2}[A-Z][a-z]{2}\d{4}_\d{6}_[A-Za-z]{1,8}[+-]\d{4})(?:-|\.)""")
            .find(name)
            ?.let { return it.groupValues[1] }
        Regex("""(?:^|_)(\d{2}[A-Z][a-z]{2}\d{4}_\d{6}_[A-Za-z]{1,8})(?:-|\.)""")
            .find(name)
            ?.let { return it.groupValues[1] }
        Regex("""(?:^|_)(\d{2}[A-Z][a-z]{2}\d{4}_\d{6})(?:-|\.)""")
            .find(name)
            ?.let { match ->
                return try {
                    LocalDateTime.parse(
                        match.groupValues[1],
                        DateTimeFormatter.ofPattern("ddMMMyyyy_HHmmss", Locale.US),
                    ).atZone(localZone).format(
                        DateTimeFormatter.ofPattern("ddMMMyyyy_HHmmss_z", Locale.US)
                    )
                } catch (_: DateTimeException) {
                    null
                }
            }
        val match = Regex(
            """(?:^|_)(\d{4})-(\d{2})-(\d{2})_(\d{2})-(\d{2})-(\d{2})"""
        ).find(name) ?: return null
        return try {
            val utcTimestamp = LocalDateTime.of(
                match.groupValues[1].toInt(),
                match.groupValues[2].toInt(),
                match.groupValues[3].toInt(),
                match.groupValues[4].toInt(),
                match.groupValues[5].toInt(),
                match.groupValues[6].toInt(),
            )
            utcTimestamp
                .atZone(ZoneOffset.UTC)
                .withZoneSameInstant(localZone)
                .format(DateTimeFormatter.ofPattern("ddMMMyyyy_HHmmss_z", Locale.US))
        } catch (_: DateTimeException) {
            null
        } catch (_: NumberFormatException) {
            null
        }
    }

    private fun ensureTargetDir(root: DocumentFile, streamPath: String): DocumentFile {
        var current = root
        streamPath
            .split('/')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { segment ->
                current = current.findFile(segment)
                    ?: current.createDirectory(segment)
                    ?: throw IllegalStateException("Unable to create recording directory '$segment'")
            }
        return current
    }

    private fun availableTargetName(targetDir: DocumentFile, preferredName: String): String {
        if (targetDir.findFile(preferredName) == null) return preferredName
        val extension = preferredName.substringAfterLast('.', missingDelimiterValue = "")
        val stem = if (extension.isEmpty()) preferredName else preferredName.removeSuffix(".$extension")
        for (sequence in 2..999) {
            val candidate = if (extension.isEmpty()) "$stem-$sequence" else "$stem-$sequence.$extension"
            if (targetDir.findFile(candidate) == null) return candidate
        }
        throw IllegalStateException("Unable to allocate recording filename for '$preferredName'")
    }

    private fun copyFileInto(
        resolver: ContentResolver,
        sourceFile: File,
        targetDir: DocumentFile,
        preferredName: String,
    ) {
        val appContext = org.ncssar.rid2caltopo.app.R2CApplication.getAppCtxt()
        val folder = DocumentArchiveFolder(resolver, targetDir)
        val result = RecordingArchiveCopy.copy(
            source = sourceFile,
            folder = folder,
            preferredName = preferredName,
            availableName = { availableTargetName(targetDir, it) },
            beforeWrite = { bytes -> appContext?.let { org.ncssar.rid2caltopo.app.FlightStorage.prepareWrite(it, bytes) } },
            onProgress = { done, total ->
                RecordingSaveProgress.update(RecordingSaveProgress.Step.COPYING, done, total)
            },
        )
        if (appContext != null) {
            RecordingFinishedSizes.remember(finishedSizesFile(appContext), result.name, sourceFile.length())
        }
        when (result.placement) {
            RecordingArchiveCopy.Placement.ALREADY_COMPLETE ->
                CaltopoClient.CTInfo(TAG, "Recording already in the archive file=${result.name} bytes=${sourceFile.length()}")
            RecordingArchiveCopy.Placement.REPLACE_SHORTER ->
                CaltopoClient.CTWarn(TAG, "Replaced an incomplete archive copy file=${result.name} bytes=${result.bytesCopied}")
            else ->
                CaltopoClient.CTDebug(TAG, "Copied recording to the archive file=${result.name} bytes=${result.bytesCopied}")
        }
        if (result.placement != RecordingArchiveCopy.Placement.NEW_NAME && result.name != preferredName) {
            CaltopoClient.CTWarn(TAG, "Archive renamed the recording to ${result.name} instead of $preferredName")
        }
        val document = folder.renamed ?: targetDir.findFile(result.name)
        if (appContext != null && document != null) {
            org.ncssar.rid2caltopo.app.FlightStorage.documentChanged(appContext, document)
        }
    }

    /** The track archive folder (Storage Access Framework) as a [RecordingArchiveFolder]. */
    private class DocumentArchiveFolder(
        private val resolver: ContentResolver,
        private val dir: DocumentFile,
    ) : RecordingArchiveFolder {
        var renamed: DocumentFile? = null
            private set

        override fun length(name: String): Long? = dir.findFile(name)?.takeIf { it.isFile }?.length()
        // octet-stream keeps the hidden partial name exactly as given.
        override fun create(name: String): Boolean = dir.createFile("application/octet-stream", name) != null
        override fun openOutput(name: String) = dir.findFile(name)?.let { resolver.openOutputStream(it.uri, "w") }
        override fun delete(name: String): Boolean = dir.findFile(name)?.delete() ?: true
        override fun rename(from: String, to: String): String? {
            val document = dir.findFile(from) ?: return null
            if (!document.renameTo(to)) return null
            renamed = document
            return document.name ?: to
        }
    }

    private fun deleteEmptyDirectories(root: File): Boolean {
        if (!root.exists()) return true
        if (root.isFile) return false

        var isEmpty = true
        root.listFiles()?.forEach { child ->
            val childEmpty = if (child.isDirectory) deleteEmptyDirectories(child) else false
            if (child.isDirectory && childEmpty) {
                if (!child.delete()) {
                    isEmpty = false
                }
            } else {
                isEmpty = false
            }
        }
        return isEmpty
    }

    private fun isMediaFragment(file: File): Boolean =
        mimeTypeFor(file.name).startsWith("video/")

    private fun mimeTypeFor(fileName: String): String =
        when (fileName.substringAfterLast('.', "").lowercase()) {
            "mp4", "fmp4" -> "video/mp4"
            "ts" -> "video/mp2t"
            else -> "application/octet-stream"
        }

    private data class FoundArchive(val length: Long, val document: DocumentFile)

    private fun finishedSizesFile(context: Context): File =
        File(context.filesDir, RecordingFinishedSizes.FILE_NAME)

    /** Catalog copies, including the operational-work projection before its alias is linked. */
    private fun catalogRoots(context: Context): List<File> {
        val roots = ArrayList<File>()
        roots += File(context.filesDir, "managed-video-session-recordings")
        cacheRoots(context).forEach { cache ->
            File(cache, "operational-work").listFiles()?.forEach { hashDir ->
                if (hashDir.isDirectory) roots += File(hashDir, "recordings")
            }
        }
        return roots
    }

    /** Hidden partials live in the catalog and the remux work dir, not in the MediaMTX staging tree. */
    private fun partialRoots(context: Context): List<File> {
        val roots = ArrayList(catalogRoots(context))
        roots += File(context.filesDir, "mediamtx-recordings-merged")
        cacheRoots(context).forEach { cache ->
            File(cache, "operational-work").listFiles()?.forEach { hashDir ->
                if (hashDir.isDirectory) roots += File(hashDir, "recording-work")
            }
        }
        return roots
    }

    private fun cacheRoots(context: Context): List<File> {
        val roots = ArrayList<File>()
        roots += context.cacheDir
        for (dir in context.externalCacheDirs) if (dir != null) roots += dir
        return roots.distinctBy { it.absolutePath }
    }

    /**
     * Drops stale hidden partial copies after launch recovery. A running finalization
     * lease keeps every candidate. Staged MediaMTX fragments are not in [partialRoots].
     */
    @JvmStatic
    fun deleteStalePartialCopies(context: Context) {
        if (RecordingFinalizationActivity.shared.isAnyActive()) return
        try {
            val now = System.currentTimeMillis()
            val verified = HashMap<String, Boolean>()
            fun archiveVerified(name: String): Boolean =
                verified.getOrPut(name) { finishedArchiveVerified(context, name) }
            RecordingLaunchRecovery.deleteStalePartialFiles(
                roots = partialRoots(context),
                nowMs = now,
                leaseActive = false,
                archiveVerified = ::archiveVerified,
            ).forEach { line -> CaltopoClient.CTInfo(TAG, line) }
            deleteStaleArchivePartials(context, now, ::archiveVerified)
        } catch (error: Exception) {
            CaltopoClient.CTError(TAG, "Stale partial cleanup failed", error)
        }
    }

    /**
     * Read-only lookup of today's archive file for [streamPath]. Does not create
     * folders and does not prepare recorder storage.
     */
    private fun archiveCopy(context: Context, streamPath: String, name: String): FoundArchive? {
        return try {
            if (CaltopoClient.GetArchiveUri() == null) return null
            val day = CaltopoClient.GetArchiveDir()
                ?.findFile(org.ncssar.rid2caltopo.app.todayArchiveDirectoryName())
                ?: return null
            var dir = day
            for (segment in streamPath.split('/').map { it.trim() }.filter { it.isNotEmpty() }) {
                dir = dir.findFile(segment) ?: return null
                if (!dir.isDirectory) return null
            }
            val document = dir.findFile(name)?.takeIf { it.isFile } ?: return null
            val length = document.length()
            if (length <= 0L) null else FoundArchive(length, document)
        } catch (error: Exception) {
            CaltopoClient.CTWarn(TAG, "Archive lookup failed; recovering recording normally: ${error.message}")
            null
        }
    }

    private fun finishedArchiveVerified(context: Context, archiveName: String): Boolean {
        val length = archiveLengthByName(context, archiveName) ?: return false
        val tracker = RecordingLaunchRecovery.trackerBytes(catalogRoots(context), archiveName)
        val recorded = RecordingFinishedSizes.lookup(finishedSizesFile(context), archiveName)
        return RecordingLaunchRecovery.verifiedBytes(length, tracker, recorded) != null
    }

    /** Today's track folder, two levels deep, matching the stream-path directories recordings use. */
    private fun archiveLengthByName(context: Context, name: String): Long? {
        if (CaltopoClient.GetArchiveUri() == null) return null
        val day = CaltopoClient.GetArchiveDir()
            ?.findFile(org.ncssar.rid2caltopo.app.todayArchiveDirectoryName())
            ?: return null
        day.findFile(name)?.takeIf { it.isFile }?.length()?.takeIf { it > 0L }?.let { return it }
        for (child in day.listFiles()) {
            if (!child.isDirectory) continue
            child.findFile(name)?.takeIf { it.isFile }?.length()?.takeIf { it > 0L }?.let { return it }
            for (nested in child.listFiles()) {
                if (!nested.isDirectory) continue
                nested.findFile(name)?.takeIf { it.isFile }?.length()?.takeIf { it > 0L }?.let { return it }
            }
        }
        return null
    }

    private fun deleteStaleArchivePartials(
        context: Context,
        nowMs: Long,
        archiveVerified: (String) -> Boolean,
    ) {
        if (CaltopoClient.GetArchiveUri() == null) return
        val day = CaltopoClient.GetArchiveDir()
            ?.findFile(org.ncssar.rid2caltopo.app.todayArchiveDirectoryName())
            ?: return
        val directories = ArrayList<DocumentFile>()
        directories += day
        for (child in day.listFiles()) {
            if (!child.isDirectory) continue
            directories += child
            for (nested in child.listFiles()) if (nested.isDirectory) directories += nested
        }
        for (dir in directories) {
            for (file in dir.listFiles()) {
                val name = file.name ?: continue
                if (!file.isFile || !RecordingLaunchRecovery.isHiddenPartial(name)) continue
                val counterpartName = RecordingLaunchRecovery.counterpartName(name)
                val counterpart = dir.findFile(counterpartName)
                val counterpartNonEmpty = counterpart != null && counterpart.isFile && counterpart.length() > 0L
                val archiveName = RecordingLaunchRecovery.archiveNameForPartial(name)
                val archived = !counterpartNonEmpty && archiveName != null && archiveVerified(archiveName)
                val reason = RecordingLaunchRecovery.deletionReason(
                    name = name,
                    lastModifiedMs = file.lastModified(),
                    nowMs = nowMs,
                    leaseActive = RecordingFinalizationActivity.shared.isAnyActive(),
                    counterpartNonEmpty = counterpartNonEmpty,
                    archiveVerified = archived,
                ) ?: continue
                val bytes = file.length()
                if (file.delete()) {
                    CaltopoClient.CTInfo(TAG, "Deleted stale partial file=$name bytes=$bytes reason=$reason")
                }
            }
        }
    }

    private fun restoreTrackerFromArchiveIfCheap(
        context: Context,
        streamPath: String,
        archive: DocumentFile,
        archiveBytes: Long,
        trackerBytes: Long?,
    ) {
        val restoreBytes = RecordingLaunchRecovery.trackerRestoreBytes(archiveBytes, trackerBytes) ?: return
        val root = File(context.filesDir, "managed-video-session-recordings")
        if (!root.isDirectory && !root.mkdirs()) return
        if (root.usableSpace - restoreBytes < 256L * 1024L * 1024L) return
        val archiveName = archive.name ?: return
        val destination = File(root, archiveName)
        if (destination.isFile && destination.length() >= restoreBytes) return
        val temporary = File(root, ".$archiveName.partial")
        RecordingSaveProgress.update(RecordingSaveProgress.Step.SAVING_TRACKER)
        try {
            context.contentResolver.openInputStream(archive.uri).use { input ->
                checkNotNull(input) { "Archive recording could not be opened" }
                temporary.outputStream().use { output -> input.copyTo(output) }
            }
            check(temporary.length() == restoreBytes) { "Restored tracker copy is incomplete" }
            if (destination.exists() && !destination.delete()) {
                temporary.delete()
                return
            }
            check(temporary.renameTo(destination)) { "Unable to place the restored tracker copy" }
            CaltopoClient.CTInfo(TAG, "Restored tracker copy from the archive file=$archiveName bytes=$restoreBytes path=$streamPath")
        } catch (error: Exception) {
            temporary.delete()
            CaltopoClient.CTWarn(TAG, "Left the tracker copy; archive restore was not cheap or failed: ${error.message}")
        }
    }

    private data class TrackLayout(
        val trackIndices: List<Int>,
        val formats: Map<Int, MediaFormat>,
    )
}
