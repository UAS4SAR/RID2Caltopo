package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RC-35. Distances are the Dec 6 2026 09:34 burst in
 * ~/agent-tools/btrx-repair/rc35/ray-errors-0934.txt (Note 9, src 60811):
 * 09:34:03 about 17.4 m, ray 168.5°, error −98.6° (not a good direction), RSSI −87;
 * 09:34:07 peak −75 at 10.7 m. First hear that morning was 09:26:38, −92 dBm, 43.6 m.
 * The 15:45:33 Dec 5 row is the RC-34 keep: bit 5 set, mute table full, app did not ask.
 */
class BtrxRc35Test {
    @Test fun ignoreHidesANewSubjectAndScanShowsTheNextReport() {
        val hidden = BtrxRc35.showCues(
            BtrxRc35.ListenMode.IGNORE, appAskedMute = false, rowIgnored = false, launchMuted = false,
            steerBit5 = false, muteTableFull = false, srcId = 60811,
        )
        assertFalse(hidden.show)
        assertFalse(hidden.podMuteFromListen)
        val shown = BtrxRc35.showCues(
            BtrxRc35.ListenMode.SCAN, appAskedMute = false, rowIgnored = false, launchMuted = false,
            steerBit5 = false, muteTableFull = false, srcId = 60811,
        )
        assertTrue(shown.show)
        assertFalse(shown.podMuteFromListen)
    }

    @Test fun rowIgnoreAndLaunchMuteStillHideInScan() {
        val row = BtrxRc35.showCues(
            BtrxRc35.ListenMode.SCAN, appAskedMute = false, rowIgnored = true, launchMuted = false,
            steerBit5 = false, muteTableFull = false,
        )
        assertFalse(row.show)
        val launch = BtrxRc35.showCues(
            BtrxRc35.ListenMode.SCAN, appAskedMute = false, rowIgnored = false, launchMuted = true,
            steerBit5 = true, muteTableFull = true,
        )
        assertFalse(launch.show)
        assertFalse(launch.podMuteFromListen)
    }

    @Test fun bit5AndAFullTableStillShowInScan() {
        val keep = BtrxRc35.showCues(
            BtrxRc35.ListenMode.SCAN, appAskedMute = false, rowIgnored = false, launchMuted = false,
            steerBit5 = true, muteTableFull = true, srcId = 60811,
        )
        assertTrue(keep.show)
        assertTrue(keep.keepDespiteBit5)
        assertFalse(keep.podMuteFromListen)
        assertEquals("BBMUTE keep src=60811 bit5=1 asked=0", BtrxRc34.appRequestedMute(false, true, true, 60811).keepLog)
    }

    @Test fun oneDecibelFlickerIsSteadyAndFourSecondsOfTwelveDbIsStronger() {
        assertEquals(BtrxRc35.Trend.UNKNOWN, BtrxRc35.trend(listOf(0L to -87)))
        assertEquals(BtrxRc35.Trend.UNKNOWN, BtrxRc35.trend(listOf(0L to -80, 1_000L to -70)))
        assertEquals(BtrxRc35.Trend.STEADY, BtrxRc35.trend(listOf(0L to -80, 4_000L to -81)))
        assertEquals(BtrxRc35.Trend.STEADY, BtrxRc35.trend(listOf(0L to -80, 4_000L to -78)))
        assertEquals(BtrxRc35.Trend.STRONGER, BtrxRc35.trend(listOf(0L to -87, 4_056L to -75)))
        assertEquals(BtrxRc35.Trend.WEAKER, BtrxRc35.trend(listOf(0L to -70, 4_000L to -76)))
        assertEquals("↑", BtrxRc35.trendToken(BtrxRc35.Trend.STRONGER))
        assertEquals("↓", BtrxRc35.trendToken(BtrxRc35.Trend.WEAKER))
        assertEquals("", BtrxRc35.trendToken(BtrxRc35.Trend.STEADY))
        assertEquals("BBTREND src=60811 dir=up rssi=-75 dBm", BtrxRc35.trendLog(60811, BtrxRc35.Trend.STRONGER, -75))
    }

    @Test fun untrustedImuUsesDjiCameraYawAndTrendIsThePrimaryCue() {
        val trust = BtrxRc35.ImuTrust(rollDistrusted = true)
        assertEquals(BtrxRc35.SRC_DJI, BtrxRc35.headingSrc(trust, podHeadingUsed = false))
        assertEquals(BtrxRc35.SRC_DJI, BtrxRc35.headingSrc(trust, podHeadingUsed = true))
        assertEquals(
            "BBHEAD src=dji_sei_cam imu=untrusted reason=roll_distrusted",
            BtrxRc35.bbhead(BtrxRc35.SRC_DJI, trust),
        )
        val dropout = BtrxRc35.ImuTrust(dropout = true)
        assertEquals("BBHEAD src=dji_sei_cam imu=untrusted reason=dropout", BtrxRc35.bbhead(BtrxRc35.SRC_DJI, dropout))
        val trusted = BtrxRc35.ImuTrust()
        assertEquals(BtrxRc35.SRC_DJI, BtrxRc35.headingSrc(trusted, podHeadingUsed = false))
        assertEquals(BtrxRc35.SRC_POD, BtrxRc35.headingSrc(trusted, podHeadingUsed = true))
        assertEquals("BBHEAD src=dji_sei_cam imu=trusted", BtrxRc35.bbhead(BtrxRc35.SRC_DJI, trusted))
        val where = BtrxRc35.whereNext("Direction: AHEAD (rough, 0 s ago)", imuTrusted = false, BtrxRc35.Trend.UNKNOWN, -87)
        assertFalse(where.primary.contains("Direction:"))
        assertEquals(BtrxRc35.WATCHING_STRENGTH + " · -87 dBm", where.primary)
        assertEquals("Direction: AHEAD (rough, 0 s ago)", where.secondary)
        val stronger = BtrxRc35.whereNext("Direction: AHEAD (rough, 0 s ago)", false, BtrxRc35.Trend.STRONGER, -75)
        assertTrue(stronger.primary.startsWith(BtrxRc35.GETTING_STRONGER))
    }

    @Test fun provisionalEllipseGatesAndHidesAMajorOver100m() {
        val one = listOf(rayAt(0.0, 80.0, 0L))
        assertNull(BtrxRc35.provisionalEllipse(one, 0L, focused = false, rgb = 0, lines = emptyList()))
        val narrow = (0..2).map { i -> rayAt(i * 5.0, 200.0, i * 1_000L) }
        assertTrue(BtrxRc35.bearingSpreadDeg(narrow) < BtrxRc35.ELLIPSE_MIN_SPREAD_DEG)
        assertNull(BtrxRc35.provisionalEllipse(narrow, 2_000L, focused = false, rgb = 0, lines = emptyList()))
        val loose = (0..2).map { i -> rayAt(i * 12.0, 400.0, i * 1_000L) }
        val looseFit = BtrxRc35.provisionalEllipse(loose, 2_000L, focused = false, rgb = 0, lines = emptyList())
        if (looseFit != null) assertTrue(looseFit.majorM <= BtrxRc35.ELLIPSE_MAX_PROVISIONAL_MAJOR_M)
        val tightRays = (0 until 8).map { i -> rayAt(i * 45.0, 40.0, i * 1_000L) }
        val tight = BtrxRc35.provisionalEllipse(tightRays, 8_000L, focused = false, rgb = 0, lines = emptyList())
        assertNotNull(tight)
        assertTrue(tight!!.majorM <= BtrxRc35.ELLIPSE_MAX_PROVISIONAL_MAJOR_M)
    }

    @Test fun oneReportIsALargeProvisionalEllipseAndAWideEstimateIsDisplayGated() {
        val one = source(reports = 1, ray = ray(168.5f, half = 3f, length = 400f))
        assertNull(BtrxRc35.searchEllipse(one, 0L, BtrxRc35.Trend.UNKNOWN, focused = false, show = true))
        val wideArc = (0..2).map { i -> rayAt(i * 20.0, 80.0, i * 1_000L) }
        assertNull(BtrxRc35.provisionalEllipse(wideArc, 2_000L, focused = false, rgb = 0xE65100, lines = listOf("arc")))
        val arc = (0 until 8).map { i -> rayAt(i * 45.0, 40.0, i * 1_000L) }
        val partial = BtrxRc35.provisionalEllipse(arc, 7_000L, focused = false, rgb = 0xE65100, lines = listOf("arc"))
        assertNotNull(partial)
        assertTrue(partial!!.provisional)
        assertTrue(partial.majorM <= BtrxRc35.ELLIPSE_MAX_PROVISIONAL_MAJOR_M)
        assertFalse(partial.faint)
        val around = (0 until 12).map { i -> rayAt(i * 30.0, 40.0, i * 1_000L) }
        val tightArc = BtrxRc35.provisionalEllipse(around, 8_000L, focused = false, rgb = 0xE65100, lines = listOf("around"))
        assertNotNull(tightArc)
        assertTrue(tightArc!!.majorM < partial.majorM)
        assertNotNull(BtrxRc35.provisionalEllipse(arc, 7_000L + 9_000L, focused = false, rgb = 0, lines = emptyList()))
        assertTrue(BtrxRc35.provisionalEllipse(arc, 7_000L + 61_000L, focused = false, rgb = 0, lines = emptyList())!!.faint)
        assertNull(BtrxRc35.provisionalEllipse(arc, 7_000L + 600_001L, focused = false, rgb = 0, lines = emptyList()))
        assertNotNull(BtrxRc35.provisionalEllipse(arc, 7_000L + 600_001L, focused = true, rgb = 0, lines = emptyList()))
        val many = source(
            reports = 16,
            estimate = BtrxBearingEstimate(39.15, -121.13, 10f, 6f, 20f, false, 39.15, -121.13, 0f),
        )
        val tight = BtrxRc35.searchEllipse(many, 0L, BtrxRc35.Trend.STEADY, focused = false, show = true)
        assertNotNull(tight)
        assertFalse(tight!!.provisional)
        assertEquals(20.0, tight.majorM, 0.01)
        val wide = source(
            reports = 2,
            estimate = BtrxBearingEstimate(39.15, -121.13, 40f, 20f, 10f, false, 39.15, -121.13, 0f),
        )
        val still = BtrxRc35.searchEllipse(wide, 0L, BtrxRc35.Trend.UNKNOWN, focused = false, show = true)
        assertEquals(80.0, still!!.majorM, 0.01)
        BtrxEstimateDisplayState.reset()
        val over = source(
            reports = 8,
            estimate = BtrxBearingEstimate(39.15, -121.13, 55f, 20f, 10f, false, 39.15, -121.13, 0f),
        )
        assertNull(BtrxRc35.searchEllipse(over, 0L, BtrxRc35.Trend.UNKNOWN, focused = true, show = true))
        val atCap = source(
            reports = 8,
            estimate = BtrxBearingEstimate(39.15, -121.13, 50f, 20f, 10f, false, 39.15, -121.13, 0f),
        )
        assertEquals(100.0, BtrxRc35.searchEllipse(atCap, 0L, BtrxRc35.Trend.UNKNOWN, focused = true, show = true)!!.majorM, 0.01)
        assertNotNull(BtrxRc35.searchEllipse(wide, 9_000_000L, BtrxRc35.Trend.UNKNOWN, focused = false, show = true))
        assertTrue(BtrxRc35.searchEllipse(wide, 61_000_000L, BtrxRc35.Trend.UNKNOWN, focused = false, show = true)!!.faint)
        assertNull(BtrxRc35.searchEllipse(wide, 601_000_000L, BtrxRc35.Trend.UNKNOWN, focused = false, show = true))
        assertNotNull(BtrxRc35.searchEllipse(wide, 601_000_000L, BtrxRc35.Trend.UNKNOWN, focused = true, show = true))
        assertNull(BtrxRc35.searchEllipse(one, 0L, BtrxRc35.Trend.UNKNOWN, focused = false, show = false))
    }

    @Test fun emptyDeviceInfoRowsAreOmitted() {
        assertTrue(BtrxRc35.deviceInfoRows(null).isEmpty())
        val bare = BtrxDeviceInfo(null, false, null, null, emptyList(), 0L)
        assertTrue(BtrxRc35.deviceInfoRows(bare).isEmpty())
        val filled = bare.copy(manufacturerName = "Samsung", modelNumber = "SM-N960U")
        assertEquals(listOf("Manufacturer: Samsung", "Model: SM-N960U"), BtrxRc35.deviceInfoRows(filled))
        assertTrue(BtrxRc35.deviceInfoRows(bare.copy(manufacturerName = " ")).isEmpty())
        assertEquals("First seen 4 s ago", BtrxRc35.firstSeen(4))
        assertEquals("Samsung", BtrxRc35.companyText("Samsung", 0x0075))
        assertEquals("0x00E0", BtrxRc35.companyText(null, 0x00E0))
        assertEquals("0x00E0", BtrxRc35.companyText("  ", 0x00E0))
        assertNull(BtrxRc35.companyText(null, 0))
        assertEquals("Services: 0x180F, 0x180A", BtrxRc35.serviceLine(listOf(0, 0x180F, 0x180F, 0x180A)))
        assertNull(BtrxRc35.serviceLine(listOf(0)))
        val lines = BtrxRc35.panelDetailLines(
            BtrxRc35.PanelDetail(
                label = "Samsung/0x42-4",
                company = "Samsung",
                kind = BtrxRc34.UNKNOWN_DEVICE,
                address = "public",
                rssi = -87,
                trend = BtrxRc35.Trend.UNKNOWN,
                firstSeen = BtrxRc35.firstSeen(4),
                distance = BtrxRc35.distanceText(17.4),
                reports = 4,
            ),
        )
        assertEquals(
            listOf(
                "Samsung/0x42-4",
                "Company: Samsung",
                "Address: public",
                "Heard, watching strength · -87 dBm",
                "First seen 4 s ago",
                "17.4 m from the drone",
                "4 reports",
            ),
            lines,
        )
        assertEquals("1 of 2", BtrxRc35.ofN(1, 2))
        assertEquals("Heading: drone camera (heading_src=dji_sei_cam)", BtrxRc35.headingCaption(BtrxRc35.SRC_DJI))
    }

    @Test fun bbdrawStaysOnWhileIgnoreHidesCues() {
        val live = source(reports = 1, ray = ray(168.5f, half = 3f, length = 400f))
        assertTrue(BtrxBearingDrawLog.included(live, 0L, 0L, listenSuppressed = true))
        assertTrue(BtrxBearingDrawLog.included(live, live.key, 0L, listenSuppressed = true))
        assertTrue(BtrxRc35.keepDrawLog(listenSuppressed = true))
    }

    @Test fun bannerAndListenLogs() {
        assertEquals("BTRX IGNORING · 128 broadcasts from 14 sources", BtrxRc35.ignoringBanner(128, 14))
        assertEquals("IGNORING 128 / 14", BtrxRc35.ignoringCompact(128, 14))
        assertEquals("BBUI listen mode=ignore reason=user", BtrxRc35.listenLog(BtrxRc35.ListenMode.IGNORE))
        assertEquals("BBUI listen mode=scan reason=user", BtrxRc35.listenLog(BtrxRc35.ListenMode.SCAN))
        assertEquals("BBUI listen drop src=60811 n=16", BtrxRc35.dropLog(60811, 16))
        assertEquals("IGNORE", BtrxRc35.chipLabel(BtrxRc35.ListenUi()))
        assertEquals("IGNORE · 4", BtrxRc35.chipLabel(BtrxRc35.ListenUi(distinctSources = 4)))
        assertEquals("SCAN", BtrxRc35.chipLabel(BtrxRc35.ListenUi(mode = BtrxRc35.ListenMode.SCAN)))
        assertEquals("SCAN · +3 new", BtrxRc35.chipLabel(BtrxRc35.ListenUi(mode = BtrxRc35.ListenMode.SCAN, queuedNew = 3)))
        assertTrue(BtrxRc35.keepDrawLog(listenSuppressed = true))
    }

    @Test fun replayMissedFocusBurstStaysUpAndGetsStronger() {
        // 09:34:03.215, .531, and 09:34:07.271. est was 0. Roll distrusted. Bit 5, table full, app did not ask.
        val frames = BtrxRc35.replay(listOf(
            burst(0L, -87, 17.4, reports = 1),
            burst(316L, -87, 17.4, reports = 2),
            burst(4_056L, -75, 10.7, reports = 3),
        ))
        val first = frames[0]
        assertEquals(BtrxRc35.ListenMode.SCAN, first.mode)
        assertFalse(first.cueSuppressed)
        assertTrue(first.panelVisible)
        assertTrue(first.panelActions.contains(BtrxRc35.FOCUS))
        assertTrue(first.panelActions.contains(BtrxRc35.IGNORE))
        assertTrue(first.panelActions.contains(BtrxRc35.CLOSE_MARK))
        assertTrue(first.trend == BtrxRc35.Trend.UNKNOWN || first.trend == BtrxRc35.Trend.STEADY)
        assertFalse(first.primaryCue.contains("Direction:"))
        assertEquals(BtrxRc35.SRC_DJI, first.headingSrc)
        assertFalse(first.provisionalLarge)
        assertNull(first.ellipseMajorM)
        assertTrue(first.listShown)
        assertFalse(first.podMute)
        assertEquals("17.4 m from the drone", first.distance)
        assertTrue(frames[1].panelVisible)
        assertFalse(frames[1].cueSuppressed)
        val peak = frames[2]
        assertEquals(BtrxRc35.Trend.STRONGER, peak.trend)
        assertTrue(peak.primaryCue.startsWith(BtrxRc35.GETTING_STRONGER))
        assertTrue(peak.panelVisible)
        assertFalse(peak.cueSuppressed)
        assertEquals(BtrxRc35.SRC_DJI, peak.headingSrc)
    }

    @Test fun aSourceFirstHeardDuringIgnoreIsShownAfterScan() {
        // 09:26:38 during Ignore, then Scan before the 09:34 report. Not pod-muted for the toggle.
        val frames = BtrxRc35.replay(listOf(
            burst(0L, -92, 43.6, reports = 1, mode = BtrxRc35.ListenMode.IGNORE, ray = false),
            BtrxRc35.ReplayRow(
                tMs = 1_000L, srcId = 0, label = "", rssi = null, mode = BtrxRc35.ListenMode.SCAN, report = false,
            ),
            burst(8_000L, -87, 17.4, reports = 2, mode = BtrxRc35.ListenMode.SCAN),
        ))
        val ignored = frames[0]
        assertTrue(ignored.cueSuppressed)
        assertFalse(ignored.panelVisible)
        assertFalse(ignored.listShown)
        assertFalse(ignored.podMute)
        assertTrue(ignored.broadcasts >= 1)
        assertTrue(ignored.distinctSources >= 1)
        assertFalse(frames[1].panelVisible)
        val shown = frames[2]
        assertEquals(BtrxRc35.ListenMode.SCAN, shown.mode)
        assertFalse(shown.cueSuppressed)
        assertTrue(shown.panelVisible)
        assertTrue(shown.listShown)
        assertFalse(shown.provisionalLarge)
        assertFalse(shown.podMute)
    }

    @Test fun rc34KeepStaysVisibleInScanAndIsSuppressedInIgnoreWithoutAPodMute() {
        val scan = BtrxRc35.replay(listOf(
            burst(0L, -77, null, reports = 1, ray = false, heading = null),
        )).single()
        assertFalse(scan.cueSuppressed)
        assertTrue(scan.listShown)
        assertFalse(scan.podMute)
        assertTrue(scan.panelVisible)
        val ignore = BtrxRc35.replay(listOf(
            burst(0L, -77, null, reports = 1, ray = false, heading = null, mode = BtrxRc35.ListenMode.IGNORE),
        )).single()
        assertTrue(ignore.cueSuppressed)
        assertFalse(ignore.listShown)
        assertFalse(ignore.panelVisible)
        assertFalse(ignore.podMute)
        assertTrue(ignore.broadcasts >= 1)
    }

    @Test fun dismissHidesThePanelOnlyAndASecondArrivalWaitsForALook() {
        val session = BtrxRc35.CueSession()
        val first = session.replayStep(burst(0L, -87, 17.4, reports = 1))
        assertTrue(first.panelVisible)
        assertEquals("BBUI tap id=new_source_dismiss scope=session", session.dismiss(500L))
        val again = session.replayStep(burst(800L, -86, 16.0, reports = 2))
        assertFalse(again.panelVisible)
        assertTrue(again.listShown)
        val other = BtrxRc35.CueSession()
        other.replayStep(burst(0L, -87, 17.4, reports = 1))
        val queued = other.replayStep(burst(100L, -70, 20.0, reports = 1, srcId = 48121, label = "Samsung/0x42-9"))
        assertFalse(queued.panelVisible)
        assertEquals(2, queued.panelTotal)
    }

    @Test fun launchStartsInIgnoreAndScanCountsOnlyLaterReports() {
        val session = BtrxRc35.CueSession()
        assertEquals(BtrxRc35.ListenMode.IGNORE, session.modeNow)
        assertEquals("BBUI listen mode=ignore reason=launch", BtrxRc35.listenLog(BtrxRc35.ListenMode.IGNORE, "launch"))
        assertEquals("IGNORE", BtrxRc35.chipLabel(session.ui.value))
        repeat(15) { assertNull(session.noteDrop(60811)) }
        assertEquals("BBUI listen drop src=60811 n=16", session.noteDrop(60811))
        assertEquals("IGNORE · 1", BtrxRc35.chipLabel(session.ui.value))
        session.setMode(BtrxRc35.ListenMode.SCAN, 0L)
        assertTrue(session.consumeScanReset())
        assertEquals(0, session.arrivedSinceScan)
        assertNull(session.ui.value.cardKey)
        val keys = listOf(60811L, 48121L, 50203L)
        keys.forEachIndexed { i, key ->
            session.observe(
                listOf(source(reports = 1).copy(key = key, srcId = key.toInt(), shortLabel = "s$key")),
                nowMs = 1_000L + i, nowUs = 0L, hiddenKeys = emptySet(), followKeys = emptySet(),
                focusKey = 0L, seedIfFirst = false,
            )
            assertEquals(i + 1, session.arrivedSinceScan)
        }
    }

    @Test fun focusedSignalHidesThePanelUntilFocusClears() {
        val session = BtrxRc35.CueSession()
        session.setMode(BtrxRc35.ListenMode.SCAN, 0L)
        val first = source(reports = 1)
        session.observe(listOf(first), 0L, 0L, emptySet(), emptySet(), 0L, seedIfFirst = false)
        assertEquals(first.key, session.ui.value.cardKey)
        val other = first.copy(key = 9L, srcId = 9, shortLabel = "Other", reportsIn = 1, reportsUsed = 1)
        session.observe(listOf(first, other), 100L, 0L, emptySet(), emptySet(), first.key, seedIfFirst = false)
        assertNull(session.ui.value.cardKey)
        assertTrue(session.ui.value.queuedNew >= 1)
        assertEquals("SCAN · +${session.ui.value.queuedNew} new", BtrxRc35.chipLabel(session.ui.value))
        session.observe(listOf(first, other), 200L, 0L, emptySet(), emptySet(), 0L, seedIfFirst = false)
        assertNotNull(session.ui.value.cardKey)
        assertEquals(0, session.ui.value.queuedNew)
        assertEquals("SCAN", BtrxRc35.chipLabel(session.ui.value))
    }

    @Test fun djiNameAtLaunchIsOwnAircraftNotALaunchMute() {
        val dji = source(reports = 1).copy(
            key = 50203L, srcId = 50203, shortLabel = "DJI UAV-16148C",
            flags = BtrxBearingNative.SRC_MUTED or BtrxBearingNative.SRC_LAUNCH,
            lastRssiDbm = -35, maxRssiDbm = -35,
        )
        val phone = source(reports = 1).copy(
            key = 1L, srcId = 1, shortLabel = "Phone",
            flags = BtrxBearingNative.SRC_MUTED or BtrxBearingNative.SRC_LAUNCH,
            lastRssiDbm = -70, maxRssiDbm = -70,
        )
        val own = BtrxPodMuteSync.classify(
            listOf(dji, phone), 0L, BtrxOwnAnswers(), emptySet(), emptySet(), emptySet(), djiTelemetry = true,
        )
        assertNull(own.first { it.srcId == 50203 }.prio)
        assertFalse(own.first { it.srcId == 50203 }.namedOwn)
        val launch = BtrxPodMuteSync.classify(
            listOf(dji, phone), 0L, BtrxOwnAnswers(), emptySet(), emptySet(), emptySet(), djiTelemetry = false,
        )
        assertNull(launch.first { it.srcId == 50203 }.prio)
        assertNull(launch.first { it.srcId == 1 }.prio)
    }

    private fun rayAt(bearingFromTargetDeg: Double, distM: Double, tMs: Long): BtrxRc35.RayObs {
        val (lat, lon) = BtrxRc35.destination(39.15, -121.13, bearingFromTargetDeg, distM)
        return BtrxRc35.RayObs(lat, lon, (bearingFromTargetDeg + 180.0) % 360.0, tMs)
    }

    private fun burst(
        tMs: Long,
        rssi: Int,
        distance: Double?,
        reports: Int,
        mode: BtrxRc35.ListenMode = BtrxRc35.ListenMode.SCAN,
        ray: Boolean = true,
        heading: Double? = 263.8,
        srcId: Int = 60811,
        label: String = "Samsung/0x42-4",
    ) = BtrxRc35.ReplayRow(
        tMs = tMs,
        srcId = srcId,
        label = label,
        rssi = rssi,
        mode = mode,
        appAskedMute = false,
        steerBit5 = true,
        muteTableFull = true,
        rollDistrusted = true,
        rayDeg = if (ray) 168.5 else null,
        halfWidthDeg = if (ray) 3.0 else null,
        rayLengthM = if (ray) 400.0 else null,
        distanceM = distance,
        reports = reports,
        addrType = 0,
        companyId = 0x0075,
        kind = BtrxRc34.SAMSUNG_DEVICE,
        headingDeg = heading,
        effectiveReports = 0.8f,
    )

    private fun ray(centre: Float, half: Float, length: Float) = BtrxBearingRay(
        apexLat = 39.153069, apexLon = -121.131366, centreTrueDeg = centre, halfWidthDeg = half,
        lengthM = length, mirrorTrueDeg = null, tUs = 0L,
    )

    private fun source(
        reports: Int,
        ray: BtrxBearingRay? = null,
        estimate: BtrxBearingEstimate? = null,
    ) = BtrxBearingSource(
        index = 0, key = 60811L, shortId = "Samsung/0x42-4", provisional = false, devClass = 0, rgb = 0xE65100,
        flags = 0, firstHeardUs = 0L, lastHeardUs = 0L, reportsIn = reports, reportsUsed = reports,
        reportsInWindow = reports, peakAlpha = 1f, estimate = estimate, latestRay = ray, srcId = 60811,
        lastRssiDbm = -87, companyId = 0x0075, shortLabel = "Samsung/0x42-4",
        labelLat = if (ray == null && estimate == null) 39.15 else null,
        labelLon = if (ray == null && estimate == null) -121.13 else null,
    )
}
