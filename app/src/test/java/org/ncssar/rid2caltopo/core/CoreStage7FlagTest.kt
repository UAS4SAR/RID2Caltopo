package org.ncssar.rid2caltopo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.ncssar.rid2caltopo.data.CluePhotoUploadPolicy
import org.ncssar.rid2caltopo.data.ClueUploadConfirmation

class CoreStage7FlagTest {
    @Test fun shippingDefaultsKeepLegacyDecisions() {
        CoreFlags.resetToShippingDefaults()
        org.junit.Assert.assertEquals(CoreFlags.runModeEnables("clues"), CoreFlags.clues)
        assertEquals(45, CluePhotoUploadPolicy.photoUploadTimeoutSeconds(0))
        assertEquals(
            ClueUploadConfirmation.ProbeDecision.MayAutoUpload,
            ClueUploadConfirmation.decideProbe(false, false, false, false),
        )
    }

    @Test fun rustDecisionsWhenFlagOnAndLibraryPresent() {
        CoreFlags.resetToShippingDefaults()
        if (!R2cNative.available) return
        CoreFlags.clues = true
        try {
            assertEquals(75, CluePhotoUploadPolicy.photoUploadTimeoutSeconds(100_000))
            assertEquals(
                ClueUploadConfirmation.ProbeDecision.MarkRemotelyDeleted,
                ClueUploadConfirmation.decideProbe(true, false, true, true),
            )
        } finally {
            CoreFlags.resetToShippingDefaults()
        }
    }
}
