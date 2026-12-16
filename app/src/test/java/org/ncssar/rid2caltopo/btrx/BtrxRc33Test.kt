package org.ncssar.rid2caltopo.btrx

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** RC-33: IMU hold, signals list, ignore rules, fail strip, new-source toast. */
class BtrxRc33Test {
    private fun ready(now: Long = 0L) = BtrxReadiness.Input(
        nowMs = now,
        deskReady = true,
        paired = true,
        pairedAgeMs = 60_000L,
        droneBuild = 0x0111,
        deskBuild = 0x010F,
        steerAgeS = 1f,
        steerImuOk = true,
        steerImuCal = true,
        rollDistrusted = false,
        mountCalibrated = true,
        airborne = false,
        compassSaved = true,
        compassDisturbed = false,
        hasBno055 = true,
        yawAgeS = 1f,
        hasDesignator = true,
        liveStreams = 1,
        activeScanRequested = true,
        healthScanMode = BtrxScanMode.ACTIVE,
        scanAckedActive = true,
        deskLoraRssi = -80,
        deskLoraSnr = 8,
        bLinkAgeS = 1,
        droneHealthAgeS = 5f,
        healthImuOk = true,
    )

    private fun dropped(now: Long) = ready(now).copy(
        steerImuOk = false,
        healthImuOk = false,
        healthImuMissing = true,
        mountCalibrated = null,
        rollDistrusted = true,
    )

    @Test fun oneSecondImuDropoutShowsNoFailAndNoUncalibratedText() {
        val hold = BtrxImuDropoutHold()
        hold.apply(ready(0L))
        val (adjusted, log) = hold.apply(dropped(1_000L))
        assertNull(log)
        val report = BtrxReadiness.evaluate(adjusted)
        assertTrue(report.fails.isEmpty())
        assertTrue(report.fails.none { it.text.contains("not calibrated") })
        assertTrue(report.advisories.none { it.text.contains("not calibrated") })
        assertEquals(BtrxReadiness.RESULT_PASS, report.checks.first { it.id == BtrxReadiness.ID_IMU_OK }.result)
        assertEquals(BtrxReadiness.RESULT_PASS, report.checks.first { it.id == BtrxReadiness.ID_IMU_ROLL }.result)
    }

    @Test fun elevenSecondImuDropoutShowsTheFails() {
        val hold = BtrxImuDropoutHold()
        hold.apply(ready(0L))
        hold.apply(dropped(1_000L))
        val (adjusted, log) = hold.apply(dropped(12_000L))
        assertNull(log)
        val report = BtrxReadiness.evaluate(adjusted)
        assertTrue(report.fails.any { it.id == BtrxReadiness.ID_IMU_OK })
        assertTrue(report.fails.any { it.text.contains("not calibrated") || it.id == BtrxReadiness.ID_IMU_ROLL })
    }

    @Test fun explicitNotCalibratedIsNeverHeld() {
        val hold = BtrxImuDropoutHold()
        hold.apply(ready(0L))
        val (adjusted, log) = hold.apply(ready(500L).copy(mountCalibrated = false))
        assertNull(log)
        val report = BtrxReadiness.evaluate(adjusted)
        assertTrue(report.fails.any { it.id == BtrxReadiness.ID_IMU_MOUNT })
    }

    @Test fun recoveryInsideTheHoldLogsOnceAndDoesNotFail() {
        val hold = BtrxImuDropoutHold()
        hold.apply(ready(0L))
        hold.apply(dropped(1_000L))
        val (adjusted, log) = hold.apply(ready(2_000L))
        assertEquals("BBREADY hold imu_ok dropout 1000 ms", log)
        assertTrue(BtrxReadiness.evaluate(adjusted).fails.isEmpty())
        val (_, again) = hold.apply(ready(2_500L))
        assertNull(again)
    }

    @Test fun rssiTrendUsesASampleAtLeastTenSecondsEarlier() {
        val trend = BtrxRssiTrend()
        assertEquals("·", trend.arrow(1L, 0L, -70))
        assertEquals("·", trend.arrow(1L, 5_000_000L, -60))
        assertEquals("↑", trend.arrow(1L, 10_000_000L, -66))
        assertEquals("↓", trend.arrow(1L, 20_000_000L, -80))
        assertEquals("→", trend.arrow(1L, 30_000_000L, -78))
        assertEquals("·", trend.arrow(2L, 0L, null))
    }

    @Test fun signalsSortFreshByRssiThenOlderByLastHeard() {
        val now = 200_000_000L
        val loud = src(1, rssi = -40, last = now - 5_000_000L)
        val quiet = src(2, rssi = -80, last = now - 1_000_000L)
        val older = src(3, rssi = -30, last = now - 40_000_000L)
        val stale = src(4, rssi = -20, last = now - 130_000_000L)
        val ignored = src(5, rssi = -10, last = now, flags = BtrxBearingNative.SRC_IGNORED)
        val ranked = BtrxRc33.rankSignals(listOf(quiet, older, stale, ignored, loud), now, emptySet())
        // Build 492: an ignored source is listed (it is migrated to a mute, which stays listed).
        assertEquals(listOf(5L, 1L, 2L, 3L), ranked.map { it.key })
        assertEquals(1L, BtrxRc33.strongestKey(ranked, now))
    }

    @Test fun resortWaitsThreeSecondsAndAFinger() {
        val order = BtrxSignalsOrder()
        val now = 100_000_000L
        val a = src(1, rssi = -40, last = now)
        val b = src(2, rssi = -50, last = now)
        assertEquals(listOf(1L, 2L), order.arrange(listOf(b, a), now, holding = false).map { it.key })
        val flipped = order.arrange(listOf(a.copy(lastRssiDbm = -90), b.copy(lastRssiDbm = -30)), now + 1_000_000L, holding = false)
        assertEquals(listOf(1L, 2L), flipped.map { it.key })
        val held = order.arrange(listOf(a.copy(lastRssiDbm = -90), b.copy(lastRssiDbm = -30)), now + 4_000_000L, holding = true)
        assertEquals(listOf(1L, 2L), held.map { it.key })
        val resorted = order.arrange(listOf(a.copy(lastRssiDbm = -90), b.copy(lastRssiDbm = -30)), now + 4_000_000L, holding = false)
        assertEquals(listOf(1L, 2L), resorted.map { it.key })
        val refreshed = order.refresh(listOf(a.copy(lastRssiDbm = -90), b.copy(lastRssiDbm = -30)), now + 4_000_000L)
        assertEquals(listOf(2L, 1L), refreshed.map { it.key })
    }

    @Test fun hideRulesMatchCompanyNameServiceAndAppearanceCategory() {
        val apple = subject(company = BtrxRc33.COMPANY_APPLE, name = "unknown")
        assertTrue(BtrxRc33.matches(BtrxRc33.preset(BtrxRc33.RULE_HIDE_APPLE)!!, apple))
        assertTrue(BtrxRc33.matches(BtrxRc33.preset(BtrxRc33.RULE_ANDROID_SEARCH)!!, subject(name = "Apple Watch")))
        assertTrue(BtrxRc33.matches(BtrxRc33.preset(BtrxRc33.RULE_HIDE_SAMSUNG)!!, subject(company = BtrxRc33.COMPANY_SAMSUNG)))
        assertTrue(BtrxRc33.matches(BtrxRc33.preset(BtrxRc33.RULE_HIDE_APPLIANCES)!!, subject(name = "Ring Doorbell")))
        assertTrue(BtrxRc33.matches(BtrxRc33.preset(BtrxRc33.RULE_HIDE_APPLIANCES)!!, subject(company = BtrxRc33.COMPANY_VICTRON)))
        assertTrue(BtrxRc33.matches(BtrxRc33.preset(BtrxRc33.RULE_IPHONE_SEARCH)!!, subject(company = BtrxRc33.COMPANY_GOOGLE)))
        assertTrue(BtrxRc33.matches(BtrxRc33.preset(BtrxRc33.RULE_IPHONE_SEARCH)!!, subject(services = setOf(0xFE2C))))
        assertFalse(BtrxRc33.matches(BtrxRc33.preset(BtrxRc33.RULE_HIDE_APPLE)!!, subject(name = "Garmin")))
        val appearance = BtrxRc33.HideRule(id = "appearance", label = "test", appearanceCategory = 0x03C0 ushr 6)
        assertTrue(BtrxRc33.matches(appearance, subject(appearance = 0x03C1)))
        assertFalse(BtrxRc33.matches(appearance, subject(appearance = 0x0040)))
        assertTrue(BtrxRc33.PRESETS.none { it.appearanceCategory != null })
    }

    @Test fun focusedSourceIsNotHiddenByARule() {
        val state = BtrxRc33.IgnoreState(rules = setOf(BtrxRc33.RULE_HIDE_APPLE))
        val focused = subject(key = 7, company = BtrxRc33.COMPANY_APPLE, focused = true)
        val other = subject(key = 8, company = BtrxRc33.COMPANY_APPLE)
        val decision = BtrxRc33.decide(listOf(focused, other), state, focusKey = 7L)
        assertFalse(7L in decision.hideKeys)
        assertTrue(8L in decision.hideKeys)
        assertEquals(
            listOf(
                "BBIGN hidden src=8 logical=0 by=rule:hide_apple",
                "BBIGN rule skip src=s7 logical=0 reason=focus",
            ),
            decision.logs,
        )
    }

    @Test fun rowIgnoreMatchesSrcAndLogicalAndNothingIsRestored() {
        val token = BtrxRc33.rowToken(12, 4)
        assertEquals("src:12+logical:4", token)
        val state = BtrxRc33.IgnoreState(
            rules = setOf(BtrxRc33.RULE_HIDE_SAMSUNG),
            rows = setOf(token!!),
            sessionKeys = setOf(99L),
        )
        assertTrue(state.rowMatches(12, 4, 0L))
        assertFalse(state.rowMatches(12, 0, 0L))
        assertFalse(state.rowMatches(99, 4, 0L))
        assertFalse(state.rowMatches(1, 2, 0L))
        assertTrue(state.rowMatches(0, 0, 99L))
        assertEquals(0, state.restoreCount)
        assertEquals(0, BtrxRc33.IgnoreState(rows = setOf(token), rules = state.rules).restoreCount)
        assertNull(BtrxRc33.rowToken(0, 0))
    }

    /** Session mute count: rows, sources with no src id, and Hide… matches. A focused rule match stays visible. */
    @Test fun mutedCountIsRowsSessionKeysAndRuleHides() {
        val token = BtrxRc33.rowToken(12, 4)!!
        val state = BtrxRc33.IgnoreState(
            rules = setOf(BtrxRc33.RULE_HIDE_APPLE),
            rows = setOf(token),
            sessionKeys = setOf(99L),
        )
        val focused = subject(key = 7, company = BtrxRc33.COMPANY_APPLE, focused = true)
        val hidden = subject(key = 8, company = BtrxRc33.COMPANY_APPLE)
        val plain = subject(key = 3, name = "Garmin")
        assertEquals(3, BtrxRc39Display.mutedCount(state, listOf(focused, hidden, plain), focusKey = 7L))
        assertEquals("Signals: active 2, muted 3", BtrxRc39Display.signalsSummary(2, 3))
        assertFalse(BtrxRc39Display.signalsSummary(2, 3).contains("saved"))
        assertFalse(BtrxRc39Display.signalsSummary(2, 3).contains("ignored"))
    }

    /** Build 466: rows and rules are not written. Launch deletes the two stale prefs keys. */
    @Test fun rowsAndRulesAreNotPersistedAndStaleKeysAreDeleted() {
        assertEquals("btrx.ignore.rules", BtrxRc33.STALE_KEY_RULES)
        assertEquals("btrx.ignore.rows", BtrxRc33.STALE_KEY_ROWS)
        val rc33 = source("src/main/java/org/ncssar/rid2caltopo/btrx/BtrxRc33.kt")
        val manager = source("src/main/java/org/ncssar/rid2caltopo/btrx/BtrxManager.kt")
        assertFalse(rc33.contains("fun loadIgnores"))
        assertFalse(rc33.contains("fun rulesPref"))
        assertFalse(rc33.contains("fun rowsPref"))
        assertFalse(rc33.contains("fun splitPref"))
        assertFalse(rc33.contains("const val KEY_ROWS"))
        assertFalse(rc33.contains("const val KEY_RULES"))
        assertFalse(rc33.contains("const val PREF_PREFIX"))
        assertFalse(rc33.contains("putString"))
        assertFalse(manager.contains("persistIgnores"))
        assertFalse(manager.contains("clearSavedIgnoresForScan"))
        assertFalse(manager.contains("putString(BtrxRc33.STALE_KEY_RULES"))
        assertFalse(manager.contains("putString(BtrxRc33.STALE_KEY_ROWS"))
        assertTrue(manager.contains("p.edit().remove(BtrxRc33.STALE_KEY_RULES).remove(BtrxRc33.STALE_KEY_ROWS).apply()"))
        assertTrue(manager.contains("BBUI scan mute_reset app=\$n pod=op0"))
        assertTrue(manager.contains("model.clearPodMutesForScan"))
    }

    @Test fun rowIgnoresTakePodSlotsBeforeLouderRuleHides() {
        val row = BtrxPodMuteSync.Source(1, 0, "row", 0L, 1L, BtrxPodMuteSync.PRIO_ROW, rssiDbm = -90)
        val rules = (2..10).map {
            BtrxPodMuteSync.Source(it, 0, "r$it", 0L, it.toLong(), BtrxPodMuteSync.PRIO_RULE, rssiDbm = -40 + it)
        }
        val pick = BtrxPodMuteSync.desired(listOf(row) + rules)
        assertEquals(8, pick.kept.size)
        assertEquals(1, pick.kept.first().srcId)
        assertTrue(pick.kept.drop(1).all { it.prio == BtrxPodMuteSync.PRIO_RULE })
        val loudestRule = rules.maxBy { it.rssiDbm ?: Int.MIN_VALUE }.srcId
        val quietestRule = rules.minBy { it.rssiDbm ?: Int.MIN_VALUE }.srcId
        assertEquals(loudestRule, pick.kept[1].srcId)
        assertFalse(pick.kept.any { it.srcId == quietestRule })
    }

    @Test fun failStripSuppressesAClearedOrDismissedIdForFiveMinutes() {
        val strip = BtrxRc33.FailStrip()
        val fail = BtrxReadiness.Item(BtrxReadiness.ID_IMU_OK, BtrxReadiness.RESULT_FAIL, BtrxReadiness.SHORT_IMU_OK, BtrxReadiness.TEXT_IMU_OK)
        val (first, showLogs) = strip.update(listOf(fail), 0L)
        assertEquals(BtrxReadiness.TEXT_IMU_OK, first?.text)
        assertEquals("BBUI strip show ids=${BtrxReadiness.ID_IMU_OK}", showLogs.single())
        assertEquals(listOf("BBUI tap id=strip_dismiss"), strip.dismiss(1_000L))
        val (hidden, suppressLogs) = strip.update(listOf(fail), 2_000L)
        assertNull(hidden)
        assertEquals("BBUI strip suppress id=${BtrxReadiness.ID_IMU_OK} left_s=299", suppressLogs.single())
        val (back, _) = strip.update(listOf(fail), 1_000L + BtrxRc33.STRIP_SUPPRESS_MS)
        assertEquals(BtrxReadiness.TEXT_IMU_OK, back?.text)
    }

    @Test fun newSourceToastShowsForFourSecondsThenWaitsTwenty() {
        val toasts = BtrxRc33.NewSourceToasts()
        val first = toasts.tick(0L, 5L, "Phone")
        assertEquals("New signal: Phone", first?.text)
        assertEquals("BBUI toast new_source key=5 label=Phone", first?.log)
        assertEquals("New signal: Phone", toasts.tick(3_000L, 9L, "Newer")?.text)
        assertNull(toasts.tick(5_000L, 9L, "Newer"))
        val next = toasts.tick(20_000L, 9L, "Newer")
        assertEquals("New signal: Newer", next?.text)
        assertEquals("BBUI tap id=new_source_dismiss scope=session", toasts.dismiss())
        assertNull(toasts.tick(50_000L, 9L, "Newer"))
    }

    @Test fun statusChipKeepsOnlyAnUncoveredBearingReason() {
        val roll = BtrxReadiness.TEXT_ROLL_GROUND
        assertNull(BtrxRc33.statusChipLine(roll, emptySet()))
        val heading = "Bearing layer: no drone video. The heading comes from the live stream of the drone carrying the Drone Pod"
        assertNull(BtrxRc33.statusChipLine(heading, setOf(BtrxReadiness.ID_HEADING)))
        val position = "Bearing layer: no Remote ID position for Alpha"
        assertEquals(position, BtrxRc33.statusChipLine("$roll\n$position", setOf(BtrxReadiness.ID_IMU_ROLL)))
    }

    @Test fun whereNextUsesTheRayWhenAnEstimateExists() {
        val est = BtrxBearingEstimate(1.0, 2.0, 3f, 1f, 10f, false, 0.0, 0.0, 0f)
        val ray = BtrxBearingRay(0.0, 0.0, 90f, 10f, 100f, null, 0L, false, rangeM = 42f)
        val source = src(1, rssi = -50, last = 0L).copy(estimate = est, latestRay = ray)
        assertEquals("Where next: 90° 42 m from the drone", BtrxRc33.whereNext(source, 0.0, 0L))
        val cue = src(1, rssi = -50, last = 0L)
        assertTrue(BtrxRc33.whereNext(cue, null, 0L)!!.startsWith("Where next: "))
    }

    private fun src(key: Long, rssi: Int, last: Long, flags: Int = 0) = BtrxBearingSource(
        index = 0, key = key, shortId = "s$key", provisional = false, devClass = 0, rgb = 0, flags = flags,
        firstHeardUs = last, lastHeardUs = last, reportsIn = 1, reportsUsed = 1, reportsInWindow = 1,
        peakAlpha = 1f, estimate = null, latestRay = null, srcId = key.toInt(), lastRssiDbm = rssi,
    )

    private fun source(path: String) = sequenceOf(File(path), File("../$path")).first { it.isFile }.readText()

    private fun subject(
        key: Long = 1L,
        company: Int = 0,
        name: String = "x",
        services: Set<Int> = emptySet(),
        appearance: Int? = null,
        focused: Boolean = false,
    ) = BtrxRc33.Subject(
        key = key, srcId = key.toInt(), logicalId = 0, shortId = "s$key", uiName = name,
        companyIds = if (company == 0) emptySet() else setOf(company),
        advertisedName = name, serviceIds = services, appearance = appearance,
        focused = focused, lastRssiDbm = -60, ignored = false, superseded = false,
    )
}
