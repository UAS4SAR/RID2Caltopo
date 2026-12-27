package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxProtocol as P

/** Build 0x011E targeted Query Details: GATTQ_CFG on = 2, NEW_SIGNAL TLV 0x10 statuses 0..8. */
class BtrxQueryDetailsTest {
    private fun h(s: String) = P.fromHex(s)

    @Test fun targetedCfgIsSixBytesWithSrcIdLittleEndian() {
        val p = BtrxRc37Wire.encodeGattqTargeted(0x1234)
        assertEquals("020000003412", P.hex(p))
        val f = P.decodeFrame(BtrxRc37Wire.gattqTargetedFrame(7, 0x01020304L, 0xBEEF))
        assertEquals(P.GATTQ_CFG, f.type)
        assertEquals("02000000efbe", P.hex(f.payload))
        // on = 0 / 1 encoding unchanged.
        assertEquals("01b503013412", P.hex(P.encodeGattqCfg(true, -75, 3, BtrxRc37Wire.GATTQ_ALLOW_TARGET, 0x1234)))
    }

    @Test fun statusesSixToEightAreKeptAndNineIsBad() {
        for (st in 0..8) {
            val n = P.parseNewSignal(h("113412215544332211c00000" + "1004" + "%02x".format(st) + "000000"))
            assertEquals(0, n.badTags)
            assertEquals(st, n.entries[0].devInfoStatus?.status)
            assertTrue(n.entries[0].hasDevInfoTags)
        }
        val bad = P.parseNewSignal(h("113412215544332211c00000" + "1004" + "09000000"))
        assertEquals(1, bad.badTags)
        assertNull(bad.entries[0].devInfoStatus)
    }

    @Test fun gates() {
        assertEquals(BtrxQueryDetails.NOT_CONNECTED, BtrxQueryDetails.gate(false, 0x011E, 0x1234, false))
        assertEquals(BtrxQueryDetails.BUILD_UNKNOWN, BtrxQueryDetails.gate(true, null, 0x1234, false))
        assertEquals(BtrxQueryDetails.tooOld(0x011D), BtrxQueryDetails.gate(true, 0x011D, 0x1234, false))
        assertTrue(BtrxQueryDetails.tooOld(0x011D).contains("0x011D"))
        assertEquals(BtrxQueryDetails.INVALID_SRC, BtrxQueryDetails.gate(true, 0x011E, 0, false))
        assertEquals(BtrxQueryDetails.INVALID_SRC, BtrxQueryDetails.gate(true, 0x011E, 0xFFFF, false))
        assertEquals(BtrxQueryDetails.ALREADY, BtrxQueryDetails.gate(true, 0x011F, 0x1234, true))
        assertNull(BtrxQueryDetails.gate(true, 0x011E, 0x1234, false))
    }

    @Test fun resultTexts() {
        assertEquals("Details received: Acme X1, serial S9", BtrxQueryDetails.resultText(0, "Acme X1, serial S9"))
        assertEquals("Partial details received.", BtrxQueryDetails.resultText(1, null))
        assertEquals("Acme X1, serial S9", BtrxQueryDetails.detailsText("Acme", "X1", "S9", null, ""))
        assertNull(BtrxQueryDetails.detailsText(null, "", null, null, null))
        val reasons = (2..8).map { BtrxQueryDetails.resultText(it, null) }
        assertEquals(7, reasons.toSet().size)
        assertTrue(reasons.none { it.contains("status") })
        assertTrue(BtrxQueryDetails.resultText(6, null).contains("not connectable"))
        assertTrue(BtrxQueryDetails.resultText(7, null).contains("denylist"))
        assertTrue(BtrxQueryDetails.resultText(8, null).contains("does not know"))
    }

    @Test fun pendingMatchesAndTimesOut() {
        val p = BtrxQueryDetails.Pending()
        assertFalse(p.busy)
        p.start(0x1234, 1_000L)
        assertTrue(p.busy)
        assertFalse(p.matches(0x1235, true))
        assertFalse(p.matches(0x1234, false))
        assertTrue(p.matches(0x1234, true))
        assertNull(p.expire(1_000L + BtrxQueryDetails.TIMEOUT_MS - 1))
        assertEquals(BtrxQueryDetails.TIMED_OUT, p.expire(1_000L + BtrxQueryDetails.TIMEOUT_MS))
        assertFalse(p.busy)
        assertNull(p.expire(1_000_000L))
    }
}
