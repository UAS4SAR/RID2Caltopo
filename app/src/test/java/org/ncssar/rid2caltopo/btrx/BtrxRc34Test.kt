package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RC-34. Fixture numbers are from the Dec 5 Note 9 review
 * (samsung-draw.csv at 15:35:51 and the timeline at 15:45:33) and from RC-30's
 * mid-flight hear of the same src 60811, which was not sitting on a full mute table.
 */
class BtrxRc34Test {
    @Test fun bit5AndAFullTableDoNotHideASourceTheAppDidNotAskToMute() {
        val keep = BtrxRc34.appRequestedMute(appAsked = false, steerBit5 = true, muteTableFull = true, srcId = 60811)
        assertFalse(keep.hidden)
        assertFalse(keep.appOnly)
        assertEquals("BBMUTE keep src=60811 bit5=1 asked=0", keep.keepLog)
        assertEquals(keep, BtrxRc34.treatSteerMutedBit(false, true, true, 60811))
        val asked = BtrxRc34.appRequestedMute(true, true, false, 48121)
        assertTrue(asked.hidden)
        assertFalse(asked.appOnly)
        assertNull(asked.keepLog)
        val overflow = BtrxRc34.appRequestedMute(true, true, true, 4)
        assertTrue(overflow.hidden)
        assertTrue(overflow.appOnly)
        assertEquals(
            "Drone Pod mute list full: 1 lower-priority source(s) muted in the app only.",
            BtrxPodMuteSync.overflowWarning(1),
        )
        assertFalse(BtrxPodMuteSync.overflowWarning(1).contains("(8)"))
    }

    @Test fun roughRayDoesNotWaitForEightReportsAndDropsAtEightSeconds() {
        assertEquals(BtrxRc34.RayStyle.LIVE, BtrxRc34.rayStyle(5_000L))
        assertEquals(BtrxRc34.RayStyle.GREY, BtrxRc34.rayStyle(5_001L))
        assertEquals(BtrxRc34.RayStyle.GREY, BtrxRc34.rayStyle(8_000L))
        assertEquals(BtrxRc34.RayStyle.DROPPED, BtrxRc34.rayStyle(8_001L))
        val wide = src(ray = ray(148.5f, 0L, half = 80f), effective = 0.8f)
        assertEquals("Direction: AHEAD (rough, 0 s ago)", BtrxDirectionCue.line(wide, 148.5, 0L))
        assertTrue(BtrxBearingDrawLog.included(wide, 0L, 0L))
        val quiet = src(ray = ray(10f, 0L), last = 0L)
        assertFalse(BtrxBearingDrawLog.included(quiet, 0L, 9_000_000L))
        assertTrue(BtrxBearingDrawLog.included(quiet.copy(latestRay = null, lastHeardUs = 9_000_000L), 0L, 9_000_000L))
    }

    @Test fun strongestHereIsTheLoudestHearInTheLastFiveSeconds() {
        val now = 20_000_000L
        val loud = src(key = 1L, rssi = -70, last = now - 4_000_000L)
        val louderButStale = src(key = 2L, rssi = -40, last = now - 25_000_000L)
        val tiedOlder = src(key = 3L, rssi = -70, last = now - 5_000_000L)
        assertEquals(1L, BtrxRc34.strongestSource(listOf(louderButStale, tiedOlder, loud), now)?.key)
        assertEquals(1L, BtrxRc33.strongestKey(listOf(louderButStale, tiedOlder, loud), now))
    }

    @Test fun quietCueUsesTheShortSentencesAndKeepsRadioAndIgnored() {
        assertEquals(
            "Note went quiet (0:11). Nothing else is being heard.",
            BtrxRc34.quietLine("Note", 11_000L, othersLive = false, emptyList()),
        )
        assertEquals(
            "Note went quiet (0:11). Others are still heard — it may have changed address. No likely new address yet",
            BtrxRc34.quietLine("Note", 11_000L, othersLive = true, emptyList()),
        )
        assertEquals(
            "Note went quiet (0:11). Others are still heard — it may have changed address.",
            BtrxRc34.quietLine("Note", 11_000L, true, listOf("A", "B", "C", "D")),
        )
        val radio = "No reports from the Drone Pod for 0:12 (radio link)"
        val ignored = "Quiet for 0:12; the others are ignored, so the cause is unknown"
        val longer = "Only this one is quiet (0:12); others still heard: it may have changed address or stopped"
        assertEquals(radio, BtrxRc34.priorityQuiet(radio))
        assertEquals(ignored, BtrxRc34.priorityQuiet(ignored))
        assertNull(BtrxRc34.priorityQuiet(longer))
        val focused = src(key = 7L, label = "Note", last = 0L)
        val other = src(key = 8L, label = "Other", last = 12_000_000L, company = 0x004C)
        val line = BtrxRc34.focusLine(focused, listOf(focused, other), 0.0, 12_000_000L, null)
        assertEquals(
            "Note went quiet (0:12). Others are still heard — it may have changed address. No likely new address yet",
            line,
        )
        assertEquals(radio, BtrxRc34.focusLine(focused, listOf(focused), 0.0, 12_000_000L, radio))
        val ignoredLive = src(key = 9L, label = "Ignored", last = 12_000_000L, flags = BtrxBearingNative.SRC_IGNORED)
        assertEquals(
            "Note went quiet (0:12). Nothing else is being heard.",
            BtrxRc34.focusLine(focused, listOf(focused, ignoredLive), 0.0, 12_000_000L, null),
        )
        val superseded = src(
            key = 10L, label = "Old", last = 12_000_000L, linkState = BtrxIdentText.LINK_SUPERSEDED,
        )
        assertEquals(
            "Note went quiet (0:12). Nothing else is being heard.",
            BtrxRc34.focusLine(focused, listOf(focused, superseded), 0.0, 12_000_000L, null),
        )
    }

    @Test fun deviceKindStaysInsideTheRadioFields() {
        assertEquals(BtrxRc34.SAMSUNG_DEVICE, BtrxRc34.deviceKind(samsung42()))
        assertEquals(BtrxRc34.DeviceKind.SAMSUNG, BtrxRc34.classify(samsung42()))
        assertEquals(BtrxRc34.SAMSUNG_PHONE, BtrxRc34.deviceKind(samsung42().copy(devClass = 1)))
        assertEquals(
            BtrxRc34.APPLE_PHONE,
            BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(companyId = 0x004C, modelKind = BtrxIdentText.MODEL_MFG_TYPE, model = 0x10)),
        )
        assertEquals(
            BtrxRc34.APPLE_COMPUTER,
            BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(companyId = 0x004C, modelKind = BtrxIdentText.MODEL_MFG_TYPE, model = 0x09)),
        )
        assertEquals(BtrxRc34.APPLE_DEVICE, BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(companyId = 0x004C)))
        assertEquals(
            BtrxRc34.VICTRON_CHARGER,
            BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(companyId = 0x02E1, uiName = "ConnieCharger")),
        )
        assertEquals(
            BtrxRc34.VICTRON_CHARGER,
            BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(advertisedName = "RNGSSL121BAT")),
        )
        assertEquals(
            BtrxRc34.VICTRON_CHARGER,
            BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(advertisedName = "ConnieBatteries")),
        )
        assertEquals(
            BtrxRc34.SAMSUNG_APPLIANCE,
            BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(companyId = 0x0075, advertisedName = "fridge")),
        )
        assertEquals(
            BtrxRc34.SAMSUNG_APPLIANCE,
            BtrxRc34.deviceKind(samsung42().copy(appearance = 6 shl 6)),
        )
        assertEquals(
            BtrxRc34.OTODATA_APPLIANCE,
            BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(companyId = 0x03B1)),
        )
        assertEquals("Garmin device", BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(companyId = 0x0087)))
        assertEquals(
            "Garmin, likely appliance",
            BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(companyId = 0x0087, advertisedName = "doorbell")),
        )
        assertEquals(
            "doorbell, likely appliance",
            BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(advertisedName = "doorbell")),
        )
        assertEquals(BtrxRc34.VICTRON_DEVICE, BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(makeName = "Victron Energy")))
        assertEquals(
            BtrxRc34.ANDROID_SERVICE,
            BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(serviceUuids = setOf(0xFEF3))),
        )
        assertEquals(
            BtrxRc34.ANDROID_SERVICE,
            BtrxRc34.deviceKind(
                BtrxRc34.DeviceProfile(uiName = "@J0hLX-/0xFCF1-5", serviceUuids = setOf(0xFCF1)),
            ),
        )
        assertEquals(
            BtrxRc34.ANDROID_SERVICE,
            BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(uiName = "x", serviceUuids = setOf(0xFE2C))),
        )
        assertEquals(BtrxRc34.UNKNOWN_DEVICE, BtrxRc34.deviceKind(BtrxRc34.DeviceProfile()))
        assertEquals(BtrxRc34.UNKNOWN_DEVICE, BtrxRc34.deviceKind(BtrxRc34.DeviceProfile(uiName = "x")))
        assertEquals("New signal name", BtrxRc34.toastName("New signal name", BtrxRc34.UNKNOWN_DEVICE))
        assertEquals("Samsung/0x42-4 · Samsung device", BtrxRc34.toastName("Samsung/0x42-4", BtrxRc34.SAMSUNG_DEVICE))
    }

    @Test fun publicSamsung042SourcesThatOverlapDoNotLink() {
        val old = end(48121, addr = 0, first = 0L, last = 10_000L, rssi = -88)
        val neu = end(16663, addr = 0, first = 10_000L, last = 10_000L, rssi = -90)
        assertNull(BtrxRc34.rotationLink(old, neu))
        val rotating = end(70001, addr = 2, first = 12_500L, last = 16_000L, rssi = -86, reports = 3, short = "n7")
        val quietOld = end(48121, addr = 2, first = 0L, last = 10_000L, rssi = -88, short = "o4")
        val link = BtrxRc34.rotationLink(quietOld, rotating)
        assertTrue(link!!.confirmed)
        assertEquals("BBLINK app L=48121 Samsung/0x42 old=o4 new=n7 conf=3 reason=short_burst", link.log)
        val tooSoon = rotating.copy(reportCount = 1, lastMs = rotating.firstMs)
        assertFalse(BtrxRc34.rotationLink(quietOld, tooSoon)!!.confirmed)
        val overlapped = rotating.copy(firstMs = 10_500L, reportsMs = listOf(10_500L))
        assertNull(BtrxRc34.rotationLink(quietOld, overlapped))
    }

    @Test fun replayOfTheNote9InstantsAndTheRc30Hear() {
        // 15:35:51 PT. Heading 141.8° (samsung-draw.csv 15:35:51.974). On the flight the
        // 148.5° ray was about 0° off the clue (149.6°). 16663 is a different public address.
        val at153551 = BtrxRc34.replay(
            listOf(
                sample(48121, tMs = 56_151_974L, rssi = -88, ray = 148.5, half = 2.0, age = 0L, heading = 141.8, effective = 0.8f),
                sample(16663, tMs = 56_151_974L, rssi = -92, ray = 42.0, half = 37.5, age = 0L, heading = 141.8, effective = 0.8f),
            ),
        )
        val a = at153551.first { it.srcId == 48121 }
        val b = at153551.first { it.srcId == 16663 }
        assertFalse(a.hidden)
        assertFalse(b.hidden)
        assertEquals("Direction: AHEAD (rough, 0 s ago)", a.cue)
        assertEquals("Direction: LEFT (rough, 0 s ago)", b.cue)
        assertEquals(BtrxRc34.SAMSUNG_DEVICE, a.kind)
        assertEquals(BtrxRc34.SAMSUNG_DEVICE, b.kind)
        assertFalse(a.appLink)
        assertFalse(b.appLink)
        assertTrue(a.strongest)
        assertFalse(b.strongest)

        // 15:45:33 PT. Src 60811, peak −77 dBm, bit 5 set, mute table already full, app never asked.
        val at154533 = BtrxRc34.replay(
            listOf(
                sample(
                    60811, tMs = 56_733_000L, rssi = -77, ray = null, half = null, age = 0L,
                    appAsked = false, bit5 = true, full = true,
                ),
            ),
        ).single()
        assertFalse(at154533.hidden)
        assertTrue(at154533.toastEligible)
        assertTrue(at154533.keepDespiteBit5)
        assertEquals("BBMUTE keep src=60811 bit5=1 asked=0", BtrxRc34.appRequestedMute(false, true, true, 60811).keepLog)
        assertEquals(BtrxRc34.HEARD_NO_DIRECTION, at154533.cue)
        assertEquals(BtrxRc34.SAMSUNG_DEVICE, at154533.kind)

        // RC-30 heard 60811 properly around 08:15 (about −84 dBm at 53–124 m) with the mute table not full.
        val rc30 = BtrxRc34.replay(
            listOf(
                sample(60811, tMs = 8 * 3_600_000L + 15 * 60_000L, rssi = -84, ray = 180.0, half = 20.0, age = 0L, heading = 180.0),
                sample(
                    60811, tMs = 8 * 3_600_000L + 15 * 60_000L + 1_000L, rssi = -77, ray = null, half = null, age = 0L,
                    appAsked = false, bit5 = false, full = false,
                ),
            ),
        )
        assertTrue(rc30.none { it.hidden })
        assertTrue(rc30.all { it.kind == BtrxRc34.SAMSUNG_DEVICE })
        assertFalse(rc30[1].keepDespiteBit5)
    }

    private fun samsung42() = BtrxRc34.DeviceProfile(
        companyId = 0x0075, modelKind = BtrxIdentText.MODEL_MFG_TYPE, model = 0x42, addrType = 0, devClass = 0,
    )

    private fun sample(
        srcId: Int,
        tMs: Long,
        rssi: Int,
        ray: Double?,
        half: Double?,
        age: Long,
        heading: Double? = null,
        effective: Float = 1f,
        appAsked: Boolean = false,
        bit5: Boolean = false,
        full: Boolean = false,
    ) = BtrxRc34.ReplaySample(
        tMs = tMs, srcId = srcId, label = "Samsung/0x42", company = 0x0075, mfg0 = 0x42, addrType = 0,
        rssi = rssi, rayDeg = ray, halfWidth = half, lastHeardAgeMs = age, appAskedMute = appAsked,
        steerBit5 = bit5, muteTableFull = full, headingDeg = heading, effectiveReports = effective,
    )

    private fun end(
        srcId: Int,
        addr: Int,
        first: Long,
        last: Long,
        rssi: Int,
        reports: Int = 1,
        short: String = srcId.toString(),
    ) = BtrxRc34.LinkEnd(
        srcId = srcId, companyId = 0x0075, modelKind = BtrxIdentText.MODEL_MFG_TYPE, model = 0x42,
        addrType = addr, firstMs = first, lastMs = last, rssi = rssi, reportCount = reports,
        reportsMs = listOf(first, last), short = short,
    )

    private fun src(
        key: Long = 1L,
        rssi: Int? = -80,
        last: Long = 0L,
        company: Int = 0x0075,
        effective: Float = 1f,
        ray: BtrxBearingRay? = null,
        label: String = "S$key",
        flags: Int = 0,
        linkState: Int = BtrxIdentText.LINK_NONE,
    ) = BtrxBearingSource(
        index = 0, key = key, shortId = label, provisional = false, devClass = 0, rgb = 0, flags = flags,
        firstHeardUs = last, lastHeardUs = last, reportsIn = 1, reportsUsed = 1, reportsInWindow = 1,
        peakAlpha = 1f, estimate = null, latestRay = ray, srcId = key.toInt(), lastRssiDbm = rssi,
        companyId = company, modelKind = BtrxIdentText.MODEL_MFG_TYPE, model = 0x42, linkState = linkState,
        effectiveReports = effective, shortLabel = label,
    )

    private fun ray(centre: Float, tUs: Long, half: Float = 12f) =
        BtrxBearingRay(0.0, 0.0, centre, half, 400f, null, tUs, ambiguous = false)
}
