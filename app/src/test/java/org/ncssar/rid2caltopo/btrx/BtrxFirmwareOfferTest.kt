package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BtrxFirmwareOfferTest {
    @Test
    fun olderDeskPodOffersTheBundledBuild() {
        assertEquals(
            "Desk Pod firmware 0x0115 → 0x0119 update available",
            BtrxFirmwareOffer.notice(ready = true, detected = true, deskBuild = 0x0115, bundledBuild = 0x0119),
        )
    }

    @Test
    fun equalOrNewerOrUnknownOffersNothing() {
        assertNull(BtrxFirmwareOffer.notice(ready = true, detected = true, deskBuild = 0x0119, bundledBuild = 0x0119))
        assertNull(BtrxFirmwareOffer.notice(ready = true, detected = true, deskBuild = 0x0120, bundledBuild = 0x0119))
        assertNull(BtrxFirmwareOffer.notice(ready = true, detected = true, deskBuild = null, bundledBuild = 0x0119))
        assertNull(BtrxFirmwareOffer.notice(ready = true, detected = true, deskBuild = 0x0115, bundledBuild = null))
        assertNull(BtrxFirmwareOffer.notice(ready = false, detected = true, deskBuild = 0x0115, bundledBuild = 0x0119))
        assertNull(BtrxFirmwareOffer.notice(ready = true, detected = false, deskBuild = 0x0115, bundledBuild = 0x0119))
    }

    @Test
    fun manifestBuildParsesHexAndRejectsGarbage() {
        assertEquals(0x0119, BtrxFirmwareOffer.bundledBuild("""{"fwBuild": "0x0119", "tag": "fw-v0.1.5"}"""))
        assertEquals(0x0115, BtrxFirmwareOffer.parseBuild("0x0115"))
        assertEquals(0x0115, BtrxFirmwareOffer.parseBuild("0115"))
        assertNull(BtrxFirmwareOffer.parseBuild(null))
        assertNull(BtrxFirmwareOffer.parseBuild(""))
        assertNull(BtrxFirmwareOffer.parseBuild("nope"))
        assertNull(BtrxFirmwareOffer.parseBuild("0x"))
        assertNull(BtrxFirmwareOffer.bundledBuild("{}"))
        assertNull(BtrxFirmwareOffer.bundledBuild(null))
        assertEquals(
            "BBOTA desk=0x0115 bundled=0x0119 offer=1",
            BtrxFirmwareOffer.logLine(0x0115, 0x0119, offer = true),
        )
        assertEquals(
            "BBOTA desk=0x0119 bundled=0x0119 offer=0",
            BtrxFirmwareOffer.logLine(0x0119, 0x0119, offer = false),
        )
    }
}
