package org.ncssar.rid2caltopo.btrx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodChoice.Answer
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodChoice.Candidate
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodChoice.Phase

class BtrxDeskPodChoiceTest {
    private val feed = "0xfeedface"
    private val mac = "AA:BB:CC:DD:EE:FF"

    @Test
    fun labelsNeverPairedAndHours() {
        assertEquals("Pair with BTRX $feed - never paired", BtrxDeskPodChoice.pairLabel(feed, null, 12_600_000))
        assertEquals("Pair with BTRX $feed - last paired 3.5 hours ago", BtrxDeskPodChoice.pairLabel(feed, 0, 12_600_000))
        assertEquals("0.0", BtrxDeskPodChoice.hoursText(0, 100))
        assertEquals("Pair with BTRX $feed - last paired 0.0 hours ago", BtrxDeskPodChoice.pairLabel(feed, 0, 100))
        assertEquals("1.0", BtrxDeskPodChoice.hoursText(0, 3_600_000))
        assertEquals("Pair with BTRX $feed - last paired 1.0 hours ago", BtrxDeskPodChoice.pairLabel(feed, 0, 3_600_000))
        assertEquals("0.0", BtrxDeskPodChoice.hoursText(1_000, 900))
        assertEquals("Pair with BTRX $feed - last paired 0.0 hours ago", BtrxDeskPodChoice.pairLabel(feed, 1_000, 900))
        assertEquals("36.4", BtrxDeskPodChoice.hoursText(0, 131_040_000))
        assertEquals("Pair with BTRX $feed - last paired 36.4 hours ago", BtrxDeskPodChoice.pairLabel(feed, 0, 131_040_000))
        assertTrue(BtrxDeskPodChoice.hoursText(0, 12_600_000).contains('.'))
        assertFalse(BtrxDeskPodChoice.hoursText(0, 12_600_000).contains(','))
    }

    @Test
    fun rowsSortStrongestFirstTiesByIdentifierAndCapAtFive() {
        val pods = listOf(
            Candidate("AA:BB:CC:DD:EE:01", -40),
            Candidate("AA:BB:CC:DD:EE:03", -55),
            Candidate("AA:BB:CC:DD:EE:02", -55),
            Candidate("AA:BB:CC:DD:EE:04", -70),
            Candidate("AA:BB:CC:DD:EE:05", -80),
            Candidate("AA:BB:CC:DD:EE:06", -90),
        )
        val times = mapOf("AA:BB:CC:DD:EE:02" to 300L, "AA:BB:CC:DD:EE:01" to 100L)
        val rows = BtrxDeskPodChoice.rows(pods, lastConnectedMs = times)
        assertEquals(5, rows.size)
        assertEquals(
            listOf("0xccddee01", "0xccddee02", "0xccddee03", "0xccddee04", "0xccddee05"),
            rows.map { it.text.substringBefore("  ") },
        )
        assertEquals("0xccddee02  -55 dBm (last used)", rows[1].text)
        assertEquals("-55 dBm", rows[1].text.removePrefix("0xccddee02  ").removeSuffix(" (last used)"))
        assertEquals(1, rows.count { it.lastUsed })
        assertTrue(rows[1].text.contains("-55 dBm"))
        assertFalse(rows[1].text.contains('\u2212'))
    }

    @Test
    fun lastUsedFallsBackToRememberedAndIsAbsentWhenNeverConnected() {
        val pods = listOf(Candidate("AA:BB:CC:DD:EE:01", -40), Candidate("AA:BB:CC:DD:EE:02", -50))
        val remembered = BtrxDeskPodChoice.rows(pods, rememberedId = "AA:BB:CC:DD:EE:02")
        assertEquals(listOf(false, true), remembered.map { it.lastUsed })
        assertTrue(remembered[1].text.endsWith("(last used)"))
        val none = BtrxDeskPodChoice.rows(pods)
        assertTrue(none.none { it.lastUsed })
        assertTrue(none.none { it.text.contains("last used") })
        val newerWins = BtrxDeskPodChoice.rows(
            pods,
            lastConnectedMs = mapOf("AA:BB:CC:DD:EE:01" to 5L),
            rememberedId = "AA:BB:CC:DD:EE:02",
        )
        assertEquals("AA:BB:CC:DD:EE:01", newerWins.single { it.lastUsed }.id)
    }

    @Test
    fun identifierIsEightLowercaseHexAndLearnedNodeWins() {
        assertEquals("0xccddeeff", BtrxDeskPodChoice.identifierFromMac(mac))
        assertEquals("0xccddeeff", BtrxDeskPodChoice.identifier(null, mac))
        assertEquals("0xaabbccdd", BtrxDeskPodChoice.identifier("AABBCCDD", mac))
        assertEquals("0xaabbccdd", BtrxDeskPodChoice.identifier("0xAABBCCDD", mac))
        assertEquals("0x0000a1b2", BtrxDeskPodChoice.identifierFromAdvertisedName("Meshtastic_a1b2"))
        assertEquals("0xfeedface", BtrxDeskPodChoice.identifierFromAdvertisedName("BTRX_feedface"))
        assertEquals("0xfeedface", BtrxDeskPodChoice.identifierFromNode(0xFEEDFACEL))
        listOf(
            BtrxDeskPodChoice.identifierFromMac(mac),
            BtrxDeskPodChoice.identifier("aabbccdd", mac),
            BtrxDeskPodChoice.identifierFromAdvertisedName("Meshtastic_a1b2")!!,
            BtrxDeskPodChoice.identifierFromAdvertisedName("BTRX_feedface")!!,
        ).forEach { assertTrue(it, it.matches(Regex("0x[0-9a-f]{8}"))) }
    }

    @Test
    fun oneDeskPodUsesYesNoAndSeveralUseRows() {
        val one = BtrxDeskPodChoice.onCandidates(BtrxDeskPodChoice.State(), listOf(Candidate(mac, -55)))
        val card = BtrxDeskPodChoice.cardFor(one, emptyMap(), emptyMap(), null, 0)!!
        assertEquals("Pair with BTRX 0xccddeeff - never paired", card.singleText)
        assertTrue(card.rows.isEmpty())
        val two = BtrxDeskPodChoice.onCandidates(
            BtrxDeskPodChoice.State(),
            listOf(Candidate("AA:BB:CC:DD:EE:02", -40), Candidate("AA:BB:CC:DD:EE:01", -40)),
        )
        val multi = BtrxDeskPodChoice.cardFor(two, emptyMap(), emptyMap(), null, 0)!!
        assertNull(multi.singleText)
        assertEquals(listOf("0xccddee01", "0xccddee02"), multi.rows.map { it.text.substringBefore("  ") })
    }

    @Test
    fun stateMachineAsksOnceAndNeverChangesAnApprovalByItself() {
        val seen = listOf(Candidate("AA:BB:CC:DD:EE:01", -80))
        var state = BtrxDeskPodChoice.onCandidates(BtrxDeskPodChoice.State(), seen)
        assertEquals(Phase.ASKING, state.phase)
        state = BtrxDeskPodChoice.answered(state, Answer.Yes)
        assertEquals(Phase.APPROVED, state.phase)
        assertEquals("AA:BB:CC:DD:EE:01", state.approvedId)
        val stronger = listOf(Candidate("AA:BB:CC:DD:EE:09", -20), Candidate("AA:BB:CC:DD:EE:01", -90))
        state = BtrxDeskPodChoice.onCandidates(state, stronger)
        assertEquals(Phase.APPROVED, state.phase)
        assertEquals("AA:BB:CC:DD:EE:01", state.approvedId)

        var declined = BtrxDeskPodChoice.answered(BtrxDeskPodChoice.onCandidates(BtrxDeskPodChoice.State(), seen), Answer.No)
        assertEquals(Phase.DECLINED, declined.phase)
        assertNull(declined.approvedId)
        declined = BtrxDeskPodChoice.onCandidates(declined, stronger)
        assertEquals(Phase.DECLINED, declined.phase)

        val again = BtrxDeskPodChoice.onCandidates(BtrxDeskPodChoice.reset(), seen)
        assertEquals(Phase.ASKING, again.phase)
        assertEquals(Phase.NOT_ASKED, BtrxDeskPodChoice.State().phase)
        assertEquals(Phase.NOT_ASKED, BtrxDeskPodChoice.reset().phase)
    }

    @Test
    fun askingSnapshotDoesNotChangeUnderALaterScan() {
        val first = listOf(Candidate("AA:BB:CC:DD:EE:01", -40), Candidate("AA:BB:CC:DD:EE:02", -70))
        val opened = BtrxDeskPodChoice.onCandidates(BtrxDeskPodChoice.State(), first)
        val later = BtrxDeskPodChoice.onCandidates(opened, listOf(Candidate("AA:BB:CC:DD:EE:09", -10)))
        assertEquals(opened.asking, later.asking)
        val yesOnSeveral = BtrxDeskPodChoice.answered(opened, Answer.Yes)
        assertEquals(Phase.ASKING, yesOnSeveral.phase)
        val picked = BtrxDeskPodChoice.answered(opened, Answer.Pick("AA:BB:CC:DD:EE:02"))
        assertEquals(Phase.APPROVED, picked.phase)
        assertEquals("AA:BB:CC:DD:EE:02", picked.approvedId)
    }

    @Test
    fun connectTargetIsOnlyTheApprovedAddress() {
        assertFalse(BtrxDeskPodChoice.mayConnect(null, mac))
        assertFalse(BtrxDeskPodChoice.mayConnect(null, "11:22:33:44:55:66"))
        assertTrue(BtrxDeskPodChoice.mayConnect(mac, mac))
        assertFalse(BtrxDeskPodChoice.mayConnect(mac, "11:22:33:44:55:66"))
    }

    @Test
    fun lastConnectedMapIgnoresGarbageAndForgetsOneAddress() {
        val stored = BtrxDeskPodChoice.serializeTimes(mapOf(mac to 10L, "11:22:33:44:55:66" to 20L))
        assertEquals(mapOf(mac to 10L, "11:22:33:44:55:66" to 20L), BtrxDeskPodChoice.parseTimes(stored))
        val messy = "nope\n=1\n$mac=nope\n11:22:33:44:55:66=20\n\n  $mac=10  \n"
        assertEquals(mapOf("11:22:33:44:55:66" to 20L, mac to 10L), BtrxDeskPodChoice.parseTimes(messy))
        assertEquals(
            mapOf("11:22:33:44:55:66" to 20L),
            BtrxDeskPodChoice.forgetAddress(BtrxDeskPodChoice.parseTimes(stored), mac),
        )
        val nodes = "garbage\n$mac=ccddeeff\n$mac=zzzzzzzz\n11:22:33:44:55:66=AABBCCDD\n"
        assertEquals(mapOf(mac to "ccddeeff", "11:22:33:44:55:66" to "aabbccdd"), BtrxDeskPodChoice.parseNodes(nodes))
        assertEquals(
            mapOf("11:22:33:44:55:66" to "aabbccdd"),
            BtrxDeskPodChoice.forgetAddress(BtrxDeskPodChoice.parseNodes(nodes), mac),
        )
        assertTrue(BtrxDeskPodChoice.parseTimes(null).isEmpty())
        assertTrue(BtrxDeskPodChoice.parseNodes("").isEmpty())
    }

    @Test
    fun lookForShowsOnlyWhileThereIsNoReadySession() {
        assertTrue(BtrxDeskPodChoice.showLookFor(BtrxDeskPodModel.LinkPhase.AWAITING_CHOICE))
        assertTrue(BtrxDeskPodChoice.showLookFor(BtrxDeskPodModel.LinkPhase.DECLINED))
        assertTrue(BtrxDeskPodChoice.showLookFor(BtrxDeskPodModel.LinkPhase.SCANNING))
        assertTrue(BtrxDeskPodChoice.showLookFor(BtrxDeskPodModel.LinkPhase.RETRY_WAIT))
        assertFalse(BtrxDeskPodChoice.showLookFor(BtrxDeskPodModel.LinkPhase.READY))
        assertFalse(BtrxDeskPodChoice.showLookFor(BtrxDeskPodModel.LinkPhase.CONNECTING))
        assertFalse(BtrxDeskPodChoice.showLookFor(BtrxDeskPodModel.LinkPhase.OFF))
        assertEquals("Look for Desk Pods", BtrxDeskPodChoice.LOOK_FOR)
        assertEquals("Waiting for you to choose a Desk Pod.", BtrxDeskPodChoice.AWAITING_DETAIL)
        assertEquals("No Desk Pod chosen. Tap Look for Desk Pods to choose one.", BtrxDeskPodChoice.DECLINED_DETAIL)
    }

    @Test
    fun acceptanceHoldsUntilNoOrLookFor() {
        val seen = listOf(Candidate(mac, -40))
        val asking = BtrxDeskPodChoice.onCandidates(BtrxDeskPodChoice.State(), seen)
        val approved = BtrxDeskPodChoice.answered(asking, Answer.Yes)
        assertEquals(Phase.APPROVED, approved.phase)
        val whileApproved = BtrxDeskPodChoice.onCandidates(approved, listOf(Candidate("11:22:33:44:55:66", -10)))
        assertEquals(Phase.APPROVED, whileApproved.phase)
        assertEquals(mac, whileApproved.approvedId)
        assertNull(BtrxDeskPodChoice.cardFor(whileApproved, emptyMap(), emptyMap(), null, 0))

        val declined = BtrxDeskPodChoice.answered(asking, Answer.No)
        assertEquals(Phase.DECLINED, declined.phase)
        assertEquals(Phase.DECLINED, BtrxDeskPodChoice.onCandidates(declined, seen).phase)

        val forgotten = BtrxDeskPodChoice.reset()
        assertEquals(Phase.NOT_ASKED, forgotten.phase)
        assertEquals(Phase.ASKING, BtrxDeskPodChoice.onCandidates(forgotten, seen).phase)
    }
}
