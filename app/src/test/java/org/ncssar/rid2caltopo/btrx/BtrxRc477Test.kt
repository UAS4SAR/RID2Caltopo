package org.ncssar.rid2caltopo.btrx

import java.io.File
import org.junit.Assert.assertEquals
import org.ncssar.rid2caltopo.data.DisplayUnits
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 477: category rank, list order, label text, link-age wording, focus panel removed. */
class BtrxRc477Test {
    @Test fun categoryRankAndIconKey() {
        assertEquals(0, BtrxRc477.categoryRank(BtrxCategory.PHONE))
        assertEquals(1, BtrxRc477.categoryRank(BtrxCategory.TABLET))
        assertEquals(2, BtrxRc477.categoryRank(BtrxCategory.WATCH))
        assertEquals(3, BtrxRc477.categoryRank(BtrxCategory.HEARING))
        assertEquals(4, BtrxRc477.categoryRank(BtrxCategory.EAR))
        assertEquals(5, BtrxRc477.categoryRank(BtrxCategory.OTHER))
        assertEquals(6, BtrxRc477.categoryRank(BtrxCategory.UNKNOWN))
        assertEquals(6, BtrxRc477.categoryRank("not-a-category"))
        assertEquals(BtrxRc477.Icon.PHONE, BtrxRc477.iconKey(BtrxCategory.PHONE))
        assertEquals(BtrxRc477.Icon.TABLET, BtrxRc477.iconKey(BtrxCategory.TABLET))
        assertEquals(BtrxRc477.Icon.WATCH, BtrxRc477.iconKey(BtrxCategory.WATCH))
        assertEquals(BtrxRc477.Icon.HEARING, BtrxRc477.iconKey(BtrxCategory.HEARING))
        assertEquals(BtrxRc477.Icon.EARPHONES, BtrxRc477.iconKey(BtrxCategory.EAR))
        assertEquals(BtrxRc477.Icon.UNKNOWN, BtrxRc477.iconKey(BtrxCategory.OTHER))
        assertEquals(BtrxRc477.Icon.UNKNOWN, BtrxRc477.iconKey(BtrxCategory.UNKNOWN))
        assertTrue(BtrxRc477.highlighted(BtrxCategory.PHONE))
        assertTrue(BtrxRc477.highlighted(BtrxCategory.EAR))
        assertFalse(BtrxRc477.highlighted(BtrxCategory.OTHER))
        assertFalse(BtrxRc477.highlighted(BtrxCategory.UNKNOWN))
    }

    @Test fun labelPriorityUsesCategoryInsideATierAndTiersStillDominate() {
        val phone = BtrxBearingView.labelPriority(src(1, reports = 3), 0L, false, BtrxCategory.PHONE)
        val watch = BtrxBearingView.labelPriority(src(2, reports = 90), 0L, false, BtrxCategory.WATCH)
        val unknown = BtrxBearingView.labelPriority(src(3, reports = 90), 0L, false, BtrxCategory.UNKNOWN)
        assertTrue(phone > watch && watch > unknown)
        val focused = BtrxBearingView.labelPriority(src(4, reports = 1), 4L, true, BtrxCategory.UNKNOWN)
        val pinnedPhone = BtrxBearingView.labelPriority(src(5, reports = 99, pinned = true), 0L, false, BtrxCategory.PHONE)
        assertTrue(focused > pinnedPhone && pinnedPhone > phone)
    }

    @Test fun rankSignalsOrdersByCategoryInsideTheLiveBucket() {
        val now = 100_000_000L
        val loudWatch = src(1, rssi = -40, last = now)
        val quietPhone = src(2, rssi = -80, last = now)
        val olderPhone = src(3, rssi = -20, last = now - 40_000_000L)
        val cats = mapOf(1L to BtrxCategory.WATCH, 2L to BtrxCategory.PHONE, 3L to BtrxCategory.PHONE)
        assertEquals(listOf(1L, 2L), BtrxRc33.rankSignals(listOf(quietPhone, loudWatch), now).map { it.key })
        assertEquals(listOf(2L, 1L, 3L), BtrxRc33.rankSignals(listOf(loudWatch, olderPhone, quietPhone), now, emptySet(), cats).map { it.key })
    }

    @Test fun frozenOrderIgnoresCategoryUntilRefresh() {
        val now = 100_000_000L
        val watch = src(1, rssi = -40, last = now)
        val phone = src(2, rssi = -80, last = now)
        val cats = mapOf(1L to BtrxCategory.WATCH, 2L to BtrxCategory.PHONE)
        val ranked = BtrxRc33.rankSignals(listOf(watch, phone), now, emptySet(), cats).map { it.key }
        assertEquals(listOf(2L, 1L), ranked)
        val order = BtrxRc39Display.SignalsOrder(listOf(1L, 2L))
        assertEquals(listOf(1L, 2L), order.merge(ranked).keys)
        assertEquals(ranked, order.refresh(ranked).keys)
    }

    @Test fun nameRuleLocalNameThenMakerCategoryThenHash() {
        val watchInfo = BtrxDeviceInfo(null, false, null, 0x00C0, emptyList(), 0L)
        val full = watch().copy(shortLabel = "Garmin watch/0x10-1")
        assertEquals("Garmin watch", BtrxRc477.labelName(full, watchInfo))
        assertEquals("Garmin watch/0x10-1", BtrxRc477.shownLabel(full, watchInfo))
        assertEquals("Garmin watch/0x10-1", BtrxCategory.logLabel(full, watchInfo))
        val numbered = watch().copy(shortLabel = "Garmin watch/0x10-1 #2")
        assertEquals("Garmin watch #2", BtrxRc477.labelName(numbered, watchInfo))
        assertEquals("Garmin watch/0x10-1 #2", BtrxRc477.shownLabel(numbered, watchInfo))
        val named = BtrxDeviceInfo("  Ada  ", false, null, 0x00C0, emptyList(), 0L)
        val advertised = watch().copy(shortLabel = "Ada #2")
        assertEquals("Ada #2", BtrxRc477.labelName(advertised, named))
        assertEquals("Ada #2", BtrxRc477.shownLabel(advertised, named))
        val makerOnly = watch().copy(shortLabel = "Garmin/0x10-1")
        assertEquals("Garmin", BtrxRc477.labelName(makerOnly, null))
        assertEquals("Garmin/0x10-1", BtrxRc477.shownLabel(makerOnly, null))
        assertFalse(BtrxRc477.labelName(makerOnly, null).contains("@"))
        val phoneInfo = BtrxDeviceInfo(null, false, null, 0x0040, emptyList(), 0L)
        val phone = bare().copy(shortId = "AbCdEf")
        assertEquals("phone", BtrxRc477.labelName(phone, phoneInfo))
        assertEquals("phone/#0010-1", BtrxRc477.shownLabel(phone, phoneInfo))
        val hash = bare().copy(shortId = "AbCdEf", instance = 2, linkState = BtrxIdentText.LINK_TENTATIVE)
        val expected = BtrxIdentText.formatName(0, BtrxIdentText.MODEL_NONE, 0, 2, true, null, 0x10, "AbCdEf")
        assertEquals("@AbCdEf/#0010-2~", expected)
        assertEquals(expected, BtrxRc477.hashName(hash))
        assertEquals(expected, BtrxRc477.labelName(hash, null))
        assertEquals(expected, BtrxRc477.shownLabel(hash, null))
        assertFalse(BtrxRc477.labelName(hash, null).contains("unknown"))
    }

    @Test fun mapLabelIsOneLineOfNameDbmAndTrend() {
        assertEquals("Ada · -61 dBm ▲", BtrxRc477.mapLabelText("Ada", -61, BtrxRc35.Trend.STRONGER))
        assertEquals("Ada · -61 dBm ▼", BtrxRc477.mapLabelText("Ada", -61, BtrxRc35.Trend.WEAKER))
        assertEquals("Ada · -61 dBm", BtrxRc477.mapLabelText("Ada", -61, BtrxRc35.Trend.STEADY))
        assertEquals("Ada · -61 dBm", BtrxRc477.mapLabelText("Ada", -61, BtrxRc35.Trend.UNKNOWN))
        assertEquals("Ada ▲", BtrxRc477.mapLabelText("Ada", null, BtrxRc35.Trend.STRONGER))
        val unknown = BtrxRc477.mapLabelText("Ada", null, BtrxRc35.Trend.UNKNOWN)
        assertEquals("Ada", unknown)
        assertFalse(unknown.contains("dBm"))
        val line = BtrxRc477.mapLabelText("Ada", -61, BtrxRc35.Trend.STRONGER)
        assertFalse(line.contains("rpt"))
        assertFalse(line.contains("reports"))
        assertEquals(BtrxRc477.LABEL_BG_PRIORITY, BtrxRc477.labelBackground(BtrxCategory.PHONE))
        assertEquals(BtrxRc477.LABEL_BG_PRIORITY, BtrxRc477.labelBackground(BtrxCategory.EAR))
        assertEquals(BtrxRc477.LABEL_BG, BtrxRc477.labelBackground(BtrxCategory.OTHER))
        assertEquals(BtrxRc477.LABEL_BG, BtrxRc477.labelBackground(BtrxCategory.UNKNOWN))
    }

    @Test fun labelLayoutSpreadsOuterRingsWithoutMovingHigherPriority() {
        fun item(id: Long, priority: Int, width: Float = 80f) =
            BtrxLabelLayout.Item(id, 100f, 100f, width, 16f, priority)
        val top = item(1, 50)
        val alone = BtrxLabelLayout.place(listOf(top), emptyList(), 8f, 2f)
        assertEquals(0, alone.getValue(1L).spot)
        assertEquals(1, alone.getValue(1L).ring)
        val with = BtrxLabelLayout.place(listOf(top) + (2L..8L).map { item(it, 10) }, emptyList(), 8f, 2f)
        assertEquals(alone.getValue(1L), with.getValue(1L))
        assertTrue(with.values.any { it.ring > 1 })
        assertTrue(with.values.all { it.ring in 1..BtrxLabelLayout.RINGS })
        val boxes = with.values.map { it.box }
        for (i in boxes.indices) for (j in i + 1 until boxes.size) assertFalse(boxes[i].overlaps(boxes[j], 2f))
        val six = BtrxLabelLayout.place((1L..6L).map { item(it, 100 - it.toInt(), 60f) }, emptyList(), 8f, 2f)
        assertEquals(6, six.size)
        val sixBoxes = six.values.map { it.box }
        for (i in sixBoxes.indices) for (j in i + 1 until sixBoxes.size) assertFalse(sixBoxes[i].overlaps(sixBoxes[j], 2f))
        val tie = BtrxLabelLayout.place(listOf(item(2, 5), item(1, 5)), emptyList(), 8f, 2f)
        assertEquals(tie, BtrxLabelLayout.place(listOf(item(1, 5), item(2, 5)), emptyList(), 8f, 2f))
        assertEquals(0, tie.getValue(1L).spot)
        assertEquals(1, tie.getValue(1L).ring)
        val nine = (1L..9L).map { BtrxLabelLayout.Item(it, 300f, 300f, 150f, 16f, 100 - it.toInt()) }
        val spread = BtrxLabelLayout.place(nine, emptyList(), 8f, 2f)
        assertEquals(1, spread.getValue(1L).ring)
        assertEquals(2, spread.getValue(5L).ring)
        assertEquals(4, spread.getValue(7L).ring)
        assertEquals(4, spread.getValue(8L).ring)
        assertNull(spread[9L])
        val boxed = BtrxLabelLayout.Item(1L, 100f, 100f, 80f, 16f, 5)
        val wall = BtrxLabelLayout.Box(0f, 0f, 400f, 400f)
        assertNull(BtrxLabelLayout.place(listOf(boxed), listOf(wall), 8f, 2f)[1L])
    }

    @Test fun leaderShownAtFiftyFeetAndNotForNonFinite() {
        assertTrue(BtrxRc477.leaderShown(15.24f))
        assertTrue(BtrxRc477.leaderShown(0f))
        assertFalse(BtrxRc477.leaderShown(15.25f))
        assertFalse(BtrxRc477.leaderShown(Float.NaN))
        assertFalse(BtrxRc477.leaderShown(Float.POSITIVE_INFINITY))
        assertFalse(BtrxRc477.leaderShown(Float.NEGATIVE_INFINITY))
        assertTrue(BtrxRc477.estimateLeader(15.24f, 6f))
        assertFalse(BtrxRc477.estimateLeader(15.24f, 5.9f))
        assertFalse(BtrxRc477.estimateLeader(15.25f, 40f))
        assertFalse(BtrxRc477.estimateLeader(Float.NaN, 40f))
        assertFalse(BtrxRc477.ellipseLeader(12f))
        assertTrue(BtrxRc477.ellipseLeader(12.1f))
        assertFalse(BtrxRc477.ellipseLeader(Float.NaN))
    }

    @Test fun mapHasOneLabelStyle() {
        val overlay = File("src/main/java/org/ncssar/rid2caltopo/video/BtrxBearingMapOverlay.kt").readText()
        assertFalse(overlay.contains("centerBg"))
        assertFalse(overlay.contains("ell.lines"))
        assertTrue(overlay.contains("BtrxRc477.mapLabelText"))
        val ios = File("../apple/App/RIDTrackMapView.swift").readText()
        assertFalse(ios.contains("drawCenteredLines"))
        assertTrue(ios.contains("BtrxRc477.mapLabelText"))
    }

    @Test fun clueTextSkipsUnknownFieldsAndClampsTheRing() {
        assertEquals("BTRX: Garmin watch/0x10", BtrxRc477.clueTitle("Garmin watch/0x10"))
        val sparse = BtrxRc477.clueDescription(BtrxRc477.ClueText(category = "unknown", timeText = "noon"))
        assertFalse(sparse.contains("unknown"))
        assertFalse(sparse.contains("Maker"))
        assertFalse(sparse.contains("Category"))
        assertFalse(sparse.contains("RSSI"))
        assertFalse(sparse.contains("accuracy"))
        assertFalse(sparse.contains("address changes"))
        assertTrue(sparse.contains(BtrxRc477.NOT_A_GPS_FIX))
        assertTrue(sparse.contains("Time: noon"))
        val lowerSparse = sparse.lowercase()
        assertFalse(lowerSparse.contains("life"))
        assertFalse(lowerSparse.contains("proximity alert"))
        BtrxSigTables.install("S\tBEEF\tBeacon\n")
        val text = BtrxRc477.ClueText(
            maker = "Garmin",
            category = BtrxCategory.WATCH,
            advertisedName = "  Ada  ",
            serviceUuids = listOf(0xBEEF, 0xBEE0, 0),
            appearance = 0x00C0,
            addressChanges = 2,
            lastRssiDbm = -61,
            maxRssiDbm = -40,
            reports = 4,
            plusMinus2sM = 3.2f,
            timeText = "noon",
        )
        val full = BtrxRc477.clueDescription(text, DisplayUnits.METRIC)
        assertTrue(full.contains("Maker: Garmin"))
        assertTrue(full.contains("Category: watch"))
        assertTrue(full.contains("Advertised name: Ada"))
        assertTrue(full.contains("Services: 0xBEE0, Beacon"))
        assertTrue(full.contains("Appearance: watch (0x00C0)"))
        assertTrue(full.contains("same device continued across 2 address changes"))
        assertTrue(full.contains("RSSI last -61 dBm, max -40 dBm, 4 reports"))
        assertTrue(full.contains("estimated, accuracy about ±3 m (2 sigma)"))
        assertTrue(full.contains("accuracy ring ±5 m"))
        assertFalse(full.lowercase().contains("life"))
        assertFalse(full.lowercase().contains("proximity alert"))
        assertFalse(full.contains("latitude"))
        val wide = BtrxRc477.clueDescription(BtrxRc477.ClueText(plusMinus2sM = 2500f), DisplayUnits.METRIC)
        assertTrue(wide.contains("±2500 m (2 sigma)"))
        assertTrue(wide.contains("accuracy ring ±2000 m"))
        val imperial = BtrxRc477.clueDescription(text, DisplayUnits.IMPERIAL)
        assertTrue(imperial.contains("estimated, accuracy about ±10 ft (2 sigma)"))
        assertTrue(imperial.contains("accuracy ring ±16 ft"))
        val wideFeet = BtrxRc477.clueDescription(BtrxRc477.ClueText(plusMinus2sM = 2500f), DisplayUnits.IMPERIAL)
        assertTrue(wideFeet.contains("±8202 ft (2 sigma)"))
        assertTrue(wideFeet.contains("accuracy ring ±6562 ft"))
        assertEquals(5.0, BtrxRc477.ringRadiusM(0f), 0.0)
        assertEquals(5.0, BtrxRc477.ringRadiusM(4.9f), 0.0)
        assertEquals(15.24, BtrxRc477.ringRadiusM(15.24f), 0.001)
        assertEquals(2000.0, BtrxRc477.ringRadiusM(2001f), 0.0)
        assertTrue(BtrxRc477.ringRadiusM(Float.NaN).isNaN())
        assertTrue(BtrxRc477.ringRadiusM(Float.POSITIVE_INFINITY).isNaN())
        assertTrue(BtrxRc477.ringRadiusM(-1f).isNaN())
        assertEquals(2, BtrxRc477.addressChangeCounts(listOf(1L to 2L, 2L to 3L)).getValue(3L))
        assertEquals(2, BtrxRc477.addressChangeCounts(listOf(1L to 2L, 4L to 2L)).getValue(2L))
        assertTrue(BtrxRc477.addressChangeCounts(emptyList()).isEmpty())
    }

    @Test fun linkAgeText() {
        assertEquals(BtrxRc477.LINK_AGE_NONE, BtrxRc477.linkAgeText(0xFFFF))
        assertEquals("0", BtrxRc477.linkAgeText(0))
        assertEquals("12", BtrxRc477.linkAgeText(12))
        val line = BtrxFrameLog.describe(BtrxProtocol.HEALTH, hex("0a00000000010300000000ffff00fc000000000000ecffffff0000000001"))
        assertTrue(line.contains("b_link_age_s=${BtrxRc477.LINK_AGE_NONE}"))
        assertFalse(line.contains("b_link_age_s=never"))
        val numeric = BtrxFrameLog.describe(BtrxProtocol.HEALTH, hex("0a00000000010300000000040000fc000000000000ecffffff0000000001"))
        assertTrue(numeric.contains("b_link_age_s=4"))
    }

    @Test fun focusPanelIsGone() {
        val ui = File("src/main/java/org/ncssar/rid2caltopo/ui/BtrxBearingUi.kt").readText()
        assertFalse(ui.contains("BtrxRc33TopCenter"))
    }

    private fun bare() = BtrxBearingSource(
        index = 0, key = 1L, shortId = "AbCdEf", provisional = false, devClass = 0, rgb = 0, flags = 0,
        firstHeardUs = 0, lastHeardUs = 0, reportsIn = 1, reportsUsed = 1, reportsInWindow = 1,
        peakAlpha = 1f, estimate = null, latestRay = null, srcId = 0x10, companyId = 0, make = 0,
        modelKind = BtrxIdentText.MODEL_NONE, model = 0, instance = 1,
    )

    private fun watch() = BtrxBearingSource(
        index = 0, key = 1L, shortId = "G", provisional = false, devClass = 2, rgb = 0, flags = 0,
        firstHeardUs = 0, lastHeardUs = 0, reportsIn = 1, reportsUsed = 1, reportsInWindow = 1,
        peakAlpha = 1f, estimate = null, latestRay = null, srcId = 1, companyId = 0x0087, make = 0x0087,
        modelKind = BtrxIdentText.MODEL_MFG_TYPE, model = 0x10, instance = 1,
    )

    private fun src(key: Long, reports: Int = 3, pinned: Boolean = false, focusMatch: Boolean = false, rssi: Int = -60, last: Long = 0L) =
        BtrxBearingSource(
            index = 0, key = key, shortId = "s$key", provisional = false, devClass = 1, rgb = 0, flags = 0,
            firstHeardUs = last, lastHeardUs = last, reportsIn = reports, reportsUsed = reports, reportsInWindow = reports,
            peakAlpha = 1f,
            estimate = BtrxBearingEstimate(39.0, -121.0, 9f, 4f, 30f, false, 0.0, 0.0, 0f),
            latestRay = null, srcId = key.toInt(), lastRssiDbm = rssi, pinned = pinned, focusMatch = focusMatch,
        )

    private fun hex(s: String) = ByteArray(s.length / 2) { i -> s.substring(i * 2, i * 2 + 2).toInt(16).toByte() }

    @Test fun btrxClueIncludesPilotDesignatorAndTrackLabel() {
        val body = BtrxRc477.clueDescription(
            BtrxRc477.ClueText(maker = "Garmin", lastRssiDbm = -80, maxRssiDbm = -71, reports = 147, timeText = "2:52 PM PST"),
        )
        val out = BtrxRc477.withAircraftIdentity(body, "Ken", "1sar7DjMtrc4td", "1sar7DjMtrc4td_144729Dec24")
        val lines = out.split("\n")
        assertEquals("found by: Ken", lines[0])
        assertEquals("Designator: 1sar7DjMtrc4td", lines[1])
        assertEquals("Track label: 1sar7DjMtrc4td_144729Dec24", lines[2])
        assertEquals(body, lines.drop(3).joinToString("\n"))
        // Applying twice does not repeat the lines.
        assertEquals(out, BtrxRc477.withAircraftIdentity(out, "Ken", "1sar7DjMtrc4td", "1sar7DjMtrc4td_144729Dec24"))
    }

    @Test fun btrxClueOmitsBlankAircraftIdentity() {
        val body = "Maker: Garmin\nEstimated from BTRX bearings; not a GPS fix of the device"
        assertEquals(body, BtrxRc477.withAircraftIdentity(body, null, null, null))
        assertEquals(body, BtrxRc477.withAircraftIdentity(body, "  ", "", " \n"))
        val partial = BtrxRc477.withAircraftIdentity(body, "", "1sar7DjMtrc4td", null)
        assertEquals("Designator: 1sar7DjMtrc4td\n" + body, partial)
        assertFalse(partial.contains("found by"))
        assertFalse(partial.contains("Track label"))
        val pilotOnly = BtrxRc477.withAircraftIdentity(body, " Ken ", null, "  ")
        assertEquals("found by: Ken\n" + body, pilotOnly)
    }
}
