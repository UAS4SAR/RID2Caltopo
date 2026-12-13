package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 475: ranked replacement addresses after a source goes quiet. */
class BtrxRc475Test {
    private val quietLast = 100_000_000L
    private val now = quietLast + 9_000_000L

    @Test fun constantsMatchTheSpec() {
        assertEquals(10, BtrxRc475.BEFORE_S)
        assertEquals(20, BtrxRc475.AFTER_S)
        assertEquals(6, BtrxRc475.RSSI_TOL_DB)
        assertEquals(2.0, BtrxRc475.RATE_RATIO_MAX, 0.0)
        assertEquals(2, BtrxRc475.MAX_CANDIDATES)
        assertEquals(0.35, BtrxRc475.MIN_SCORE, 0.0)
    }

    @Test fun kensSamsungRanksTwoAndDropsAWeakerThird() {
        val quiet = src(1, "Samsung/0x42-1", quietLast - 10_000_000L, quietLast, -88, 27)
        val bsi = src(2, "@BsiJH6/#1D63-23", quietLast - 10_000_000L, now, -87, 41)
        val z1 = src(3, "@Z1OvO/#7FB5-25", quietLast - 5_000_000L, now, -86, 31)
        val weaker = src(4, "Samsung/0x42-9", quietLast - 8_000_000L, now, -84, 69)
        val ranked = BtrxRc475.rank(quiet, listOf(quiet, bsi, z1, weaker), now)
        assertEquals(listOf("@Z1OvO/#7FB5-25", "@BsiJH6/#1D63-23"), ranked.map { it.label })
        assertEquals(2, ranked.size)
        assertTrue(ranked[0].score >= ranked[1].score)
        assertTrue(ranked.all { it.score >= BtrxRc475.MIN_SCORE })
        assertEquals(-87, ranked.first { it.label.startsWith("@BsiJH6") }.rssiDbm)
        assertEquals(41, ranked.first { it.label.startsWith("@BsiJH6") }.reports)
        val line = BtrxRc475.logLine(quiet.uiName, ranked)
        assertTrue(line.startsWith("BBROTATE quiet=Samsung/0x42-1 n=2 best=@Z1OvO/#7FB5-25 "))
        assertNoCoordinates(line)
        val watch = BtrxRc475.Watch()
        assertEquals(line, watch.note(quiet.uiName, ranked))
        assertNull(watch.note(quiet.uiName, ranked))
    }

    @Test fun gatesDropMakeRssiRateWindowMuteAndLowScore() {
        val quiet = src(1, "Samsung/0x42-1", quietLast - 10_000_000L, quietLast, -88, 27)
        val apple = src(5, "Apple/phone", quietLast, now, -88, 24, company = 0x004C, model = 0x10)
        assertTrue(BtrxRc475.rank(quiet, listOf(quiet, apple), now).isEmpty())
        val off7 = src(6, "Samsung/0x42-7", quietLast, now, -81, 24)
        assertTrue(BtrxRc475.rank(quiet, listOf(quiet, off7), now).isEmpty())
        val edge6 = src(7, "Samsung/0x42-6", quietLast, now, -82, 24)
        assertEquals(listOf("Samsung/0x42-6"), BtrxRc475.rank(quiet, listOf(quiet, edge6), now).map { it.label })
        val fastNow = quietLast + 10_000_000L
        val fast = src(8, "Samsung/0x42-fast", quietLast, fastNow, -88, 81)
        assertTrue(BtrxRc475.rank(quiet, listOf(quiet, fast), fastNow).isEmpty())
        val twice = src(9, "Samsung/0x42-2x", quietLast, fastNow, -88, 54)
        assertEquals(listOf("Samsung/0x42-2x"), BtrxRc475.rank(quiet, listOf(quiet, twice), fastNow).map { it.label })
        val early = src(10, "Samsung/0x42-early", quietLast - 11_000_000L, now, -88, 40)
        assertTrue(BtrxRc475.rank(quiet, listOf(quiet, early), now).isEmpty())
        val muted = src(2, "@BsiJH6/#1D63-23", quietLast - 10_000_000L, now, -87, 41)
            .copy(flags = BtrxBearingNative.SRC_MUTED)
        assertTrue(BtrxRc475.rank(quiet, listOf(quiet, muted), now).isEmpty())
        assertEquals(
            listOf("@BsiJH6/#1D63-23"),
            BtrxRc475.rank(quiet, listOf(quiet, muted), now, tempAudibleKeys = setOf(muted.key)).map { it.label },
        )
        assertTrue(BtrxRc475.rank(quiet, listOf(quiet, muted), now, blockedKeys = setOf(muted.key), tempAudibleKeys = setOf(muted.key)).isEmpty())
        val weakLast = quietLast + 30_000_000L
        val weak = src(11, "Samsung/0x42-weak", quietLast + 20_000_000L, weakLast, -82, 54)
        assertTrue(BtrxRc475.rank(quiet, listOf(quiet, weak), weakLast).isEmpty())
        val none = BtrxRc475.sentence(quiet.uiName, 30_000L, othersLive = true, emptyList())
        assertFalse(none.contains("No likely new address"))
        assertFalse(none.contains("New since"))
    }

    @Test fun aCandidateOlderThanSixtySecondsDropsOut() {
        val quiet = src(1, "Samsung/0x42-1", quietLast - 10_000_000L, quietLast, -88, 27)
        val cand = src(2, "@BsiJH6/#1D63-23", quietLast, quietLast + 5_000_000L, -87, 14)
        val freshNow = quietLast + 20_000_000L
        val staleNow = quietLast + 70_000_000L
        assertEquals(listOf("@BsiJH6/#1D63-23"), BtrxRc475.rank(quiet, listOf(quiet, cand), freshNow).map { it.label })
        assertTrue(BtrxRc475.rank(quiet, listOf(quiet, cand), staleNow).isEmpty())
        val line = BtrxRc475.logLine(quiet.uiName, emptyList())
        assertTrue(line.contains("n=0 best=-"))
        assertNoCoordinates(line)
    }

    @Test fun focusMovesOnlyWhenTheRowIsTapped() {
        val quiet = src(1, "Samsung/0x42-1", quietLast - 10_000_000L, quietLast, -88, 27)
        val bsi = src(2, "@BsiJH6/#1D63-23", quietLast - 10_000_000L, now, -87, 41)
        val z1 = src(3, "@Z1OvO/#7FB5-25", quietLast - 5_000_000L, now, -86, 31)
        val sources = listOf(quiet, bsi, z1)
        val chooser = BtrxRc475.Chooser(quiet.key)
        val ranked = chooser.tick(quiet, sources, now)
        assertEquals(quiet.key, chooser.focusKey)
        assertEquals(0, chooser.pinpointSrc)
        assertTrue(ranked.isNotEmpty())
        chooser.tick(quiet, sources, now)
        assertEquals(quiet.key, chooser.focusKey)
        val follow = chooser.tap(ranked[0], quiet.uiName, BtrxRc475.VIA_FOCUS)
        assertEquals(ranked[0].key, chooser.focusKey)
        assertEquals(0, chooser.pinpointSrc)
        assertEquals("BBROTATE follow quiet=Samsung/0x42-1 to=@Z1OvO/#7FB5-25 rank=1 via=focus", follow)
        assertNoCoordinates(follow)
        chooser.tick(quiet, sources, now)
        assertEquals(ranked[0].key, chooser.focusKey)
        val pin = BtrxRc475.Chooser(quiet.key)
        val pinLog = pin.tap(ranked[0], quiet.uiName, BtrxRc475.VIA_PINPOINT)
        assertEquals(quiet.key, pin.focusKey)
        assertEquals(ranked[0].srcId, pin.pinpointSrc)
        assertTrue(pinLog.contains("via=pinpoint"))
        assertNoCoordinates(pinLog)
    }

    @Test fun pinpointPickRecomputesTempMutesAndLeavesUserMutes() {
        val p = BtrxPodMutePlanner()
        val sources = listOf(
            srcMute(9, BtrxPodMuteSync.PRIO_USER),
            srcMute(1, null),
            srcMute(2, null, rssi = -55),
            srcMute(3, null, rssi = -60),
        )
        p.armPinpointTemp(1)
        p.push(0L, sources)
        assertTrue(p.desiredIds().contains(2))
        assertEquals(setOf(9), p.keptIds())
        assertTrue(p.setRotateExempt(setOf(2, 9)))
        p.push(1_000L, sources)
        assertFalse(p.tempSrcIds().contains(2))
        assertFalse(p.desiredIds().contains(2))
        assertTrue(p.desiredIds().contains(3))
        assertTrue(p.desiredIds().contains(9))
        assertEquals(setOf(9), p.keptIds())
        val fresh = p.notePinpointFresh(2, -20, 1_500L)
        assertTrue(fresh.frames.isEmpty())
        assertFalse(p.tempSrcIds().contains(2))
        p.armPinpointTemp(2)
        p.setRotateExempt(emptySet())
        p.push(2_000L, sources)
        assertFalse(p.desiredIds().contains(2))
        assertTrue(p.desiredIds().contains(1))
        assertEquals(setOf(9), p.keptIds())
        assertFalse(p.keptIds().contains(1))
        assertFalse(p.keptIds().contains(2))
    }

    private fun assertNoCoordinates(line: String) {
        assertFalse(line.contains("lat"))
        assertFalse(line.contains("lon"))
        assertFalse(Regex("-?\\d{1,3}\\.\\d{3,}").containsMatchIn(line))
    }

    private fun srcMute(id: Int, prio: String?, rssi: Int = -40) =
        BtrxPodMuteSync.Source(id, 0, "s$id", 0L, id.toLong(), prio, rssi)

    private fun src(
        key: Long,
        label: String,
        first: Long,
        last: Long,
        rssi: Int,
        reports: Int,
        company: Int = 0x0075,
        model: Int = 0x42,
    ) = BtrxBearingSource(
        index = 0, key = key, shortId = label, provisional = false, devClass = 0, rgb = 0, flags = 0,
        firstHeardUs = first, lastHeardUs = last, reportsIn = reports, reportsUsed = reports, reportsInWindow = reports,
        peakAlpha = 1f, estimate = null, latestRay = null, srcId = key.toInt(), lastRssiDbm = rssi,
        companyId = company, make = company, modelKind = BtrxIdentText.MODEL_MFG_TYPE, model = model,
        shortLabel = label,
    )
}
