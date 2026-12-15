package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 488: false OTA recovery notice. */
class BtrxOta488Test {
    private val saved = "AA:BB:CC:DD:42:CB"
    private val bundled = 0x011A

    @Test fun normalModeAdvertisementFromTheSavedAddressDoesNotTriggerRecovery() {
        assertFalse(BtrxOtaRecovery.advertisementIsBootloader(saved, saved, "BTRXDesk_42cb"))
        assertFalse(BtrxOtaRecovery.advertisementIsBootloader(saved, saved, "Meshtastic_42cb"))
        assertFalse(BtrxOtaRecovery.advertisementIsBootloader(saved, saved, null))
        assertFalse(BtrxOtaRecovery.advertisementIsBootloader(null, saved, "BTRXDesk_42cb"))
    }

    @Test fun adaDfuAtTheSavedAddressOrAnyAdaDfuWithoutOneTriggersRecovery() {
        assertTrue(BtrxOtaRecovery.advertisementIsBootloader(saved, saved.lowercase(), "AdaDFU"))
        assertTrue(BtrxOtaRecovery.advertisementIsBootloader(null, "11:22:33:44:55:66", "AdaDFU"))
        assertFalse(BtrxOtaRecovery.advertisementIsBootloader(saved, "11:22:33:44:55:66", "AdaDFU"))
    }

    @Test fun deskPodHealthWhileReadyClearsTheNotice() {
        val desk = BtrxFirmwareOffer.Node.DESK
        assertTrue(BtrxOtaRecovery.backInNormalMode(desk, linkReady = true, deskPodHealth = true, deskBuild = 0x0119, portBuild = null, starboardBuild = null, bundled = bundled))
        assertFalse(BtrxOtaRecovery.backInNormalMode(desk, linkReady = false, deskPodHealth = true, deskBuild = 0x0119, portBuild = null, starboardBuild = null, bundled = bundled))
        assertTrue(BtrxOtaRecovery.backInNormalMode(desk, linkReady = true, deskPodHealth = false, deskBuild = bundled, portBuild = null, starboardBuild = null, bundled = bundled))
    }

    @Test fun dronePodClearsOnlyWhenItsBuildIsAtLeastTheBundledBuild() {
        val port = BtrxFirmwareOffer.Node.PORT
        // The Desk Pod being back says nothing about a Port left in the bootloader.
        assertFalse(BtrxOtaRecovery.backInNormalMode(port, linkReady = true, deskPodHealth = true, deskBuild = bundled, portBuild = 0x0119, starboardBuild = bundled, bundled = bundled))
        assertTrue(BtrxOtaRecovery.backInNormalMode(port, linkReady = true, deskPodHealth = true, deskBuild = null, portBuild = bundled, starboardBuild = null, bundled = bundled))
        assertTrue(BtrxOtaRecovery.backInNormalMode(BtrxFirmwareOffer.Node.STARBOARD, false, false, null, null, bundled, bundled))
        assertFalse(BtrxOtaRecovery.backInNormalMode(null, true, true, bundled, null, bundled, bundled))
    }
}
