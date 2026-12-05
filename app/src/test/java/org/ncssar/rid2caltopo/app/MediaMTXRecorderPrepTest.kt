package org.ncssar.rid2caltopo.app

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Field 2026-12-05: leftover recovery remuxed a 400 MB segment for 7.5 min on the only
 * recording thread, so live video was not recorded until that job finished.
 */
class MediaMTXRecorderPrepTest {
    @Test fun aBlockingRecoveryDoesNotDelayRecorderPreparation() {
        val release = CountDownLatch(1)
        val recoveryRunning = CountDownLatch(1)
        val prepared = CountDownLatch(1)
        try {
            MediaMTXService.recordingSyncExecutor.execute {
                recoveryRunning.countDown()
                assertTrue(release.await(10, TimeUnit.SECONDS))
            }
            assertTrue(recoveryRunning.await(5, TimeUnit.SECONDS))
            val started = System.nanoTime()
            MediaMTXService.recorderPrepExecutor.execute { prepared.countDown() }
            assertTrue("recorder preparation waited behind recovery", prepared.await(2, TimeUnit.SECONDS))
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("preparation took ${elapsedMs}ms", elapsedMs < 1_500)
        } finally {
            release.countDown()
        }
    }

    @Test fun preparationDoesNotEnterTheRemuxMonitor() {
        val service = File("src/main/java/org/ncssar/rid2caltopo/app/MediaMTXService.java").readText()
        val prep = service.substringAfter("private void prepareRecorderRoot(").substringBefore("public static void requestRestart(")
        assertTrue(prep.contains("recordingStagingDirOrTemporary"))
        assertFalse(prep.contains("syncOrphanedRecordings"))
        assertFalse(prep.contains("syncAll"))
        assertTrue(service.contains("recorderPrepExecutor.execute(guardedStorageJob(\"Recorder preparation\""))
        assertTrue(service.substringAfter("static void awaitRecordingFinalization()").contains("recorderPrepExecutor.submit"))
        val sync = File("src/main/java/org/ncssar/rid2caltopo/data/MediaMTXRecordingSync.kt").readText()
        val staging = sync.substringAfter("fun recordingStagingDirOrTemporary(").substringBefore("fun recordingStagingDirWithoutPreparing")
        assertFalse(staging.contains("synchronized"))
        assertFalse(staging.contains("syncOrphanedRecordings"))
        assertTrue(sync.contains("@Synchronized\n    fun syncOrphanedRecordings"))
    }
}
