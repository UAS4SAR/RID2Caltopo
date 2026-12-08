package org.ncssar.rid2caltopo.data

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Field 2026-12-08: a finished 1.3 GB archive copy was remuxed again for 14 minutes on the next open. */
class RecordingLaunchRecoveryTest {
    private val archiveName = "1sar7djmtrc4td_08Dec2026_043935_PST.mp4"

    @Test fun matchingArchiveSizeSkipsRemuxAndIsLogged() {
        var remuxed = false
        val logs = ArrayList<String>()
        val decision = RecordingLaunchRecovery.decide(
            archiveBytes = 1_330_405_709L,
            trackerBytes = 1_330_405_709L,
            recordedBytes = null,
            archiveName = archiveName,
            fragmentCount = 1,
        )
        RecordingLaunchRecovery.dispatch(decision, remux = { remuxed = true }, skip = { logs += it })
        assertFalse(remuxed)
        assertEquals(
            "Skipped recovery; recording already in the archive file=$archiveName bytes=1330405709 fragments=1",
            logs.single(),
        )
    }

    @Test fun recordedFinishedSizeSkipsWhenTheTrackerCopyIsMissing() {
        var remuxed = false
        val decision = RecordingLaunchRecovery.decide(
            archiveBytes = 100L,
            trackerBytes = null,
            recordedBytes = 100L,
            archiveName = archiveName,
            fragmentCount = 2,
        )
        RecordingLaunchRecovery.dispatch(decision, remux = { remuxed = true }, skip = {})
        assertFalse(remuxed)
        assertTrue(decision is RecordingLaunchRecovery.Decision.Skip)
    }

    @Test fun missingArchiveCopyIsRecoveredNormally() {
        var remuxed = false
        val decision = RecordingLaunchRecovery.decide(
            archiveBytes = null,
            trackerBytes = 100L,
            recordedBytes = 100L,
            archiveName = archiveName,
            fragmentCount = 1,
        )
        RecordingLaunchRecovery.dispatch(decision, remux = { remuxed = true }, skip = { error("must remux") })
        assertTrue(remuxed)
        assertNull(RecordingLaunchRecovery.verifiedBytes(null, 100L, 100L))
    }

    @Test fun differentArchiveSizeIsRecoveredNormally() {
        var remuxed = false
        val decision = RecordingLaunchRecovery.decide(
            archiveBytes = 90L,
            trackerBytes = 100L,
            recordedBytes = 100L,
            archiveName = archiveName,
            fragmentCount = 1,
        )
        RecordingLaunchRecovery.dispatch(decision, remux = { remuxed = true }, skip = { error("must remux") })
        assertTrue(remuxed)
        assertNull(RecordingLaunchRecovery.verifiedBytes(90L, null, null))
    }

    @Test fun launchRecoveryChecksTheArchiveBeforePreparingStorage() {
        val sync = File("src/main/java/org/ncssar/rid2caltopo/data/MediaMTXRecordingSync.kt").readText()
        val body = sync.substringAfter("fun syncOrphanedRecordings(").substringBefore("fun syncSettledStagedRecordings")
        val decide = body.indexOf("RecordingLaunchRecovery.decide(")
        val prepare = body.indexOf("getRecordingStagingDir(")
        assertTrue(decide >= 0 && prepare > decide)
        assertTrue(body.contains("recording already gone"))
    }

    @Test fun hiddenStalePartialWithCounterpartIsDeleted() {
        val root = tempDir()
        val visible = File(root, "1sar7djmtrc4td__57dc8016-1111-4111-8111-111111111111__${archiveName.removeSuffix(".mp4")}.tmp.mp4")
        visible.writeBytes(ByteArray(32))
        val partial = File(root, ".${visible.name}.tmp")
        partial.writeBytes(ByteArray(16))
        assertTrue(partial.setLastModified(System.currentTimeMillis() - RecordingLaunchRecovery.STALE_PARTIAL_MS - 1_000))
        val logs = RecordingLaunchRecovery.deleteStalePartialFiles(listOf(root), System.currentTimeMillis(), leaseActive = false) { false }
        assertFalse(partial.exists())
        assertTrue(visible.exists())
        assertTrue(logs.single().contains("reason=counterpart"))
        assertTrue(logs.single().contains("bytes=16"))
    }

    @Test fun recentPartialIsKept() {
        val root = tempDir()
        File(root, "done.mp4").writeBytes(ByteArray(8))
        val partial = File(root, ".done.mp4.partial")
        partial.writeBytes(ByteArray(4))
        partial.setLastModified(System.currentTimeMillis())
        val logs = RecordingLaunchRecovery.deleteStalePartialFiles(listOf(root), System.currentTimeMillis(), leaseActive = false) { true }
        assertTrue(partial.exists())
        assertTrue(logs.isEmpty())
    }

    @Test fun activeLeaseKeepsAStalePartial() {
        val root = tempDir()
        File(root, "done.mp4").writeBytes(ByteArray(8))
        val partial = File(root, ".done.mp4.tmp")
        partial.writeBytes(ByteArray(4))
        partial.setLastModified(System.currentTimeMillis() - RecordingLaunchRecovery.STALE_PARTIAL_MS - 5_000)
        val logs = RecordingLaunchRecovery.deleteStalePartialFiles(listOf(root), System.currentTimeMillis(), leaseActive = true) { true }
        assertTrue(partial.exists())
        assertTrue(logs.isEmpty())
    }

    @Test fun visibleTrackerCopyEndingInTmpMp4IsKept() {
        val root = tempDir()
        val tracker = File(root, "1sar7djmtrc4td__57dc8016-1111-4111-8111-111111111111__$archiveName".replace(".mp4", ".tmp.mp4"))
        tracker.writeBytes(ByteArray(64))
        tracker.setLastModified(System.currentTimeMillis() - RecordingLaunchRecovery.STALE_PARTIAL_MS - 5_000)
        assertFalse(RecordingLaunchRecovery.isHiddenPartial(tracker.name))
        val logs = RecordingLaunchRecovery.deleteStalePartialFiles(listOf(root), System.currentTimeMillis(), leaseActive = false) { true }
        assertTrue(tracker.exists())
        assertEquals(64L, tracker.length())
        assertTrue(logs.isEmpty())
    }

    @Test fun orphanedPartialWithoutAnArchiveCopyIsKept() {
        val root = tempDir()
        val partial = File(root, ".1sar7djmtrc4td__306e0aab-1111-4111-8111-306e0aab306e__$archiveName.tmp")
        partial.writeBytes(ByteArray(12))
        partial.setLastModified(System.currentTimeMillis() - RecordingLaunchRecovery.STALE_PARTIAL_MS - 5_000)
        val logs = RecordingLaunchRecovery.deleteStalePartialFiles(listOf(root), System.currentTimeMillis(), leaseActive = false) { false }
        assertTrue(partial.exists())
        assertTrue(logs.isEmpty())
    }

    @Test fun orphanedPartialWithAVerifiedArchiveCopyIsDeleted() {
        val root = tempDir()
        val partial = File(root, ".$archiveName.partial")
        partial.writeBytes(ByteArray(9))
        partial.setLastModified(System.currentTimeMillis() - RecordingLaunchRecovery.STALE_PARTIAL_MS - 5_000)
        val logs = RecordingLaunchRecovery.deleteStalePartialFiles(listOf(root), System.currentTimeMillis(), leaseActive = false) { name ->
            name == archiveName
        }
        assertFalse(partial.exists())
        assertTrue(logs.single().contains("reason=archived"))
    }

    private fun tempDir(): File = Files.createTempDirectory("partials").toFile().apply { deleteOnExit() }
}
