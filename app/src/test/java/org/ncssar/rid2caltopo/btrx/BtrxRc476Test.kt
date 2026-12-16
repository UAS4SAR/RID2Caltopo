package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Build 476: automatic track continuity, device category, and cable-fault clear. */
class BtrxRc476Test {
    private val quietLast = 100_000_000L
    private val now = quietLast + 9_000_000L

    @Test fun serviceUuidQuietMergesOntoTheOneClearCandidate() {
        val quiet = svc(1, "0xFEFE-1", 0xFEFE).copy(logicalId = 42, rgb = 7, instance = 3)
        val next = svc(2, "0xFEFE-2", 0xFEFE)
        val step = tick(quiet, next)
        assertEquals(next.key, step.focusKey)
        assertEquals(next.srcId, step.pinpointSrc)
        assertEquals(1, step.fresh.size)
        assertTrue(step.logs.any { it.startsWith("BBROTATE merge quiet=0xFEFE-1 to=0xFEFE-2 score=") })
        val applied = BtrxRc476.apply(listOf(quiet, next), step.carries, step.revived)
        val carried = applied.first { it.key == next.key }
        assertEquals("0xFEFE-1", carried.shortLabel)
        assertEquals(42, carried.logicalId)
        assertEquals(7, carried.rgb)
        assertEquals(3, carried.instance)
        assertEquals(BtrxIdentText.LINK_SUPERSEDED, applied.first { it.key == quiet.key }.linkState)
    }

    @Test fun aDifferentServiceUuidDoesNotMerge() {
        val step = tick(svc(1, "0xFEFE-1", 0xFEFE), svc(2, "0xFEFD-2", 0xFEFD))
        assertTrue(step.fresh.isEmpty())
        assertTrue(step.logs.any { it.contains("rej_class=") })
    }

    @Test fun noMakeAndNoModelDoNotMerge() {
        val quiet = svc(1, "bare-1", 0).copy(modelKind = 0, model = 0, companyId = 0, make = 0)
        val next = svc(2, "bare-2", 0).copy(modelKind = 0, model = 0, companyId = 0, make = 0)
        assertTrue(tick(quiet, next).fresh.isEmpty())
    }

    @Test fun oneWinnerMergesAndTwoCloseCandidatesStaySeparate() {
        val quiet = samsung(1, "Samsung/0x42-1")
        val one = tick(quiet, samsung(2, "Samsung/0x42-2"))
        assertEquals(1, one.fresh.size)
        val a = samsung(2, "Samsung/0x42-a")
        val b = samsung(3, "Samsung/0x42-b")
        val tie = BtrxRc476.Book().tick(listOf(quiet, a, b), now, quiet.key, 0)
        assertTrue(tie.fresh.isEmpty())
        assertTrue(tie.logs.any { it.startsWith("BBROTATE ambiguous quiet=Samsung/0x42-1 n=2 ") })
    }

    @Test fun userMuteBlocksTheMergeAndPinpointTempMutesFollowTheNewAddress() {
        val quiet = samsung(1, "Samsung/0x42-1")
        val next = samsung(2, "Samsung/0x42-2")
        val blocked = BtrxRc476.Book().tick(
            listOf(quiet, next), now, quiet.key, 0, userMutedSrc = setOf(quiet.srcId),
        )
        assertTrue(blocked.fresh.isEmpty())
        val step = tick(quiet, next)
        val p = BtrxPodMutePlanner()
        val sources = listOf(
            BtrxPodMuteSync.Source(9, 0, "s9", 0L, 9L, BtrxPodMuteSync.PRIO_USER, -40),
            BtrxPodMuteSync.Source(quiet.srcId, 0, quiet.uiName, 0L, quiet.key, null, -40),
            BtrxPodMuteSync.Source(next.srcId, 0, next.uiName, 0L, next.key, null, -55),
            BtrxPodMuteSync.Source(3, 0, "s3", 0L, 3L, null, -60),
        )
        p.armPinpointTemp(quiet.srcId)
        p.push(0L, sources)
        p.armPinpointTemp(step.pinpointSrc)
        p.push(1_000L, sources)
        assertFalse(p.tempSrcIds().contains(step.pinpointSrc))
        assertEquals(setOf(9), p.keptIds())
    }

    @Test fun differingKnownCategoriesDoNotMergeAndAnUnknownCandidateStillCan() {
        val quiet = samsung(1, "Samsung/0x42-1")
        val next = samsung(2, "Samsung/0x42-2")
        val phone = BtrxRc476.MatchInfo(category = BtrxCategory.PHONE)
        val watch = BtrxRc476.MatchInfo(category = BtrxCategory.WATCH)
        val split = BtrxRc476.Book().tick(
            listOf(quiet, next), now, quiet.key, 0,
            info = mapOf(quiet.key to phone, next.key to watch),
        )
        assertTrue(split.fresh.isEmpty())
        val open = BtrxRc476.Book().tick(
            listOf(quiet, next), now, quiet.key, 0,
            info = mapOf(quiet.key to phone, next.key to BtrxRc476.MatchInfo()),
        )
        assertEquals(1, open.fresh.size)
    }

    @Test fun hearingTheOldAddressAgainDoesNotUndoTheMerge() {
        val book = BtrxRc476.Book()
        val quiet = samsung(1, "Samsung/0x42-1")
        val next = samsung(2, "Samsung/0x42-2")
        val first = book.tick(listOf(quiet, next), now, quiet.key, 0)
        assertEquals(1, first.fresh.size)
        val heard = quiet.copy(lastHeardUs = now)
        val again = book.tick(listOf(heard, next), now, next.key, 0)
        assertTrue(again.logs.any { it == "BBROTATE revive quiet=Samsung/0x42-1" })
        assertTrue(again.fresh.isEmpty())
        val applied = BtrxRc476.apply(listOf(heard, next), again.carries, again.revived)
        assertEquals(0, applied.first { it.key == quiet.key }.linkState)
        assertEquals("Samsung/0x42-1", applied.first { it.key == next.key }.shortLabel)
        val third = book.tick(listOf(heard, next), now, next.key, 0)
        assertFalse(third.logs.any { it.startsWith("BBROTATE revive") })
    }

    @Test fun sigTablesResolveMakersServicesAndMembers() {
        val file = listOf(
            File("src/main/assets/btrx/sig_tables.txt"),
            File("app/src/main/assets/btrx/sig_tables.txt"),
        ).first { it.isFile }
        val text = file.readText()
        BtrxSigTables.install(text)
        val sizes = BtrxSigTables.sizes()
        assertNotNull(sizes)
        assertEquals(4087, sizes!!.companies)
        assertEquals(76, sizes.services)
        assertEquals(732, sizes.members)
        assertEquals(text.toByteArray(Charsets.UTF_8).size, sizes.bytes)
        assertTrue(BtrxSigTables.company(0x0075)!!.contains("Samsung"))
        assertEquals("Samsung", BtrxMakers.named(0x0075))
        assertEquals("Apple", BtrxMakers.named(0x004C))
        assertEquals("Hearing Access", BtrxSigTables.service(0x1854))
        assertEquals("Google LLC", BtrxSigTables.member(0xFDF0))
    }

    @Test fun categoryUsesAppearanceFirstThenHearingUuids() {
        assertEquals(BtrxCategory.PHONE, BtrxCategory.of(0x0040, setOf(BtrxCategory.UUID_HEARING_ACCESS), 0))
        assertEquals(BtrxCategory.HEARING, BtrxCategory.of(null, setOf(BtrxCategory.UUID_HEARING_ACCESS), 0))
        assertEquals(BtrxCategory.HEARING, BtrxCategory.of(null, setOf(BtrxCategory.UUID_ASHA), 0))
        assertEquals(BtrxCategory.UNKNOWN, BtrxCategory.of(null, emptySet(), 0))
        val aid = BtrxCategory.label(
            samsung(1, "x").copy(companyId = 0x0089, make = 0x0089, modelKind = 0, model = 0, shortLabel = ""),
            BtrxDeviceInfo(null, false, null, null, emptyList(), 0L, uuid16 = listOf(0x1854)),
        )
        assertEquals("GN Hearing/#0001", aid)
        assertEquals("GN Hearing hearing aid/#0001", BtrxCategory.logLabel(
            samsung(1, "x").copy(companyId = 0x0089, make = 0x0089, modelKind = 0, model = 0, shortLabel = ""),
            BtrxDeviceInfo(null, false, null, null, emptyList(), 0L, uuid16 = listOf(0x1854)),
        ))
        val bareSrc = samsung(1, "plain").copy(companyId = 0, make = 0, modelKind = 0, model = 0, shortLabel = "plain")
        val bare = BtrxCategory.label(bareSrc, null)
        assertEquals(bareSrc.displayName, bare)
    }

    @Test fun adWalkerDecodesBothBlocksAndStopsOnATruncatedTlv() {
        val adv = tlv(0x09, "Ada".toByteArray()) + tlv(0x19, byteArrayOf(0x40, 0x00)) +
            tlv(0x03, byteArrayOf(0x54, 0x18)) + byteArrayOf(0x05)
        val rsp = tlv(0xFF, byteArrayOf(0x4C, 0x00, 0x10, 0x01)) + tlv(0x0A, byteArrayOf(0x04))
        val info = BtrxDeviceInfoParser.parse(adv, rsp)
        assertEquals("Ada", info.name)
        assertEquals(0x0040, info.appearance)
        assertTrue(info.uuid16.contains(0x1854))
        assertEquals(0x004C, info.manufacturers.single().companyId)
        assertEquals(0x10, info.manufacturers.single().continuityType)
        assertEquals(2, info.manufacturers.single().continuityLen)
        assertEquals(4, info.txPower)
        val store = BtrxDeviceInfoStore()
        store.update(7, info, 1L)
        store.update(7, BtrxDeviceInfo(null, false, null, null, emptyList(), 0L), 2L)
        assertEquals("Ada", store.known().first { it.srcId == 7 }.info.name)
    }

    @Test fun cableFaultClearsOnPortEvidenceAndComesBackOnTheNextBadHealth() {
        val cable = BtrxRc476.Cable()
        cable.onHealth(true, null, 1_000L)
        assertTrue(fails(cable).any { it.id == BtrxReadiness.ID_CABLE })
        assertNull(cable.onSrcReport(false, false, 2_000L))
        assertTrue(fails(cable).any { it.id == BtrxReadiness.ID_CABLE })
        val cleared = cable.onSrcReport(true, false, 2_500L)
        assertEquals("BBCABLE clear by=src_report_port since_health_s=1", cleared)
        assertFalse(fails(cable).any { it.id == BtrxReadiness.ID_CABLE })
        val strip = BtrxRc33.FailStrip().update(fails(cable), 2_500L).first
        assertTrue(strip == null || strip.ids.none { it == BtrxReadiness.ID_CABLE })
        val again = BtrxRc476.Cable()
        again.onHealth(true, 30, 5_000L)
        assertEquals("BBCABLE clear by=orient since_health_s=2", again.onOrient(7_000L))
        again.onHealth(true, 30, 9_000L)
        assertFalse(again.liveClear)
        assertTrue(fails(again).any { it.id == BtrxReadiness.ID_CABLE })
    }

    @Test fun aMergedRowKeepsItsFrozenPlaceAndSuggestionRowsAreGone() {
        val order = BtrxListOrder()
        order.refresh(listOf(1L, 2L, 3L))
        order.retarget(mapOf(1L to 9L))
        assertEquals(listOf(9L, 2L, 3L), order.frozenIds)
        val ui = listOf(
            File("src/main/java/org/ncssar/rid2caltopo/ui/BtrxBearingUi.kt"),
            File("app/src/main/java/org/ncssar/rid2caltopo/ui/BtrxBearingUi.kt"),
        ).first { it.isFile }.readText()
        val desk = listOf(
            File("../apple/App/DeskPodView.swift"),
            File("apple/App/DeskPodView.swift"),
        ).first { it.isFile }.readText()
        assertFalse(ui.contains("BtrxQuietRows"))
        assertFalse(ui.contains("No likely new address yet"))
        assertFalse(desk.contains("followQuiet"))
        assertFalse(desk.contains("No likely new address yet"))
    }

    private fun fails(cable: BtrxRc476.Cable) =
        BtrxReadiness.evaluate(
            BtrxReadiness.Input(
                deskReady = true,
                paired = true,
                podBMissing = true,
                cableLiveClear = cable.liveClear,
            ),
        ).fails

    private fun tick(quiet: BtrxBearingSource, next: BtrxBearingSource) =
        BtrxRc476.Book().tick(listOf(quiet, next), now, quiet.key, quiet.srcId)

    private fun samsung(key: Long, label: String) = src(key, label, 0x0075, 0x42, BtrxIdentText.MODEL_MFG_TYPE)

    private fun svc(key: Long, label: String, model: Int) = src(key, label, 0, model, BtrxIdentText.MODEL_SERVICE)

    private fun src(key: Long, label: String, company: Int, model: Int, kind: Int) = BtrxBearingSource(
        index = 0, key = key, shortId = label, provisional = false, devClass = 0, rgb = 0, flags = 0,
        firstHeardUs = if (key == 1L) quietLast - 10_000_000L else quietLast, lastHeardUs = if (key == 1L) quietLast else now,
        reportsIn = if (key == 1L) 27 else 24, reportsUsed = if (key == 1L) 27 else 24,
        reportsInWindow = if (key == 1L) 27 else 24, peakAlpha = 1f, estimate = null, latestRay = null,
        srcId = key.toInt(), lastRssiDbm = if (key == 1L) -88 else -87, companyId = company, make = company,
        modelKind = kind, model = model, shortLabel = label,
    )

    private fun tlv(type: Int, data: ByteArray): ByteArray {
        val out = ByteArray(2 + data.size)
        out[0] = (1 + data.size).toByte()
        out[1] = type.toByte()
        data.copyInto(out, 2)
        return out
    }

    /** Build 494: two carried sources with the same newKey: the last one wins (iOS used to trap). */
    @Test fun duplicateNewKeysLastWins() {
        val a = svc(1, "A", 0xFEFE)
        val b = svc(3, "B", 0xFEFE)
        val next = svc(2, "N", 0xFEFE)
        val first = BtrxRc476.Carry(oldKey = 1, newKey = 2, oldSrc = 1, newSrc = 2, label = "A", logicalId = 11, rgb = 1, instance = 1, score = 1.0)
        val last = BtrxRc476.Carry(oldKey = 3, newKey = 2, oldSrc = 3, newSrc = 2, label = "B", logicalId = 33, rgb = 3, instance = 3, score = 1.0)
        val applied = BtrxRc476.apply(listOf(a, b, next), listOf(first, last), emptySet())
        val carried = applied.first { it.key == next.key }
        assertEquals("B", carried.shortLabel)
        assertEquals(33, carried.logicalId)
    }

}
