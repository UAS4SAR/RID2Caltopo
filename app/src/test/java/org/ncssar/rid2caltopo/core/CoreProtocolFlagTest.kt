package org.ncssar.rid2caltopo.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol
import org.ncssar.rid2caltopo.btrx.BtrxStaleness

class CoreProtocolFlagTest {
    @Test fun shippingDefaultKeepsLegacyProtocol() {
        CoreFlags.resetToShippingDefaults()
        assertEquals(CoreFlags.runModeEnables("btrxProtocol"), CoreFlags.btrxProtocol)
        assertEquals(0x29B1, BtrxProtocol.crc16("123456789".toByteArray()))
        assertEquals(1f, BtrxStaleness.presence(25f))
    }

    @Test fun rustProtocolWhenFlagOnAndLibraryPresent() {
        CoreFlags.resetToShippingDefaults()
        if (!R2cNative.available) return
        CoreFlags.btrxProtocol = true
        try {
            assertEquals(0x29B1, BtrxProtocol.crc16("123456789".toByteArray()))
            val frame = BtrxProtocol.decodeFrame(BtrxProtocol.fromHex("b7520120010000000000005830"))
            assertEquals(BtrxProtocol.ROLE_GET, frame.type)
            assertEquals(1f, BtrxStaleness.presence(25f), 0f)
        } finally {
            CoreFlags.resetToShippingDefaults()
        }
    }
}
