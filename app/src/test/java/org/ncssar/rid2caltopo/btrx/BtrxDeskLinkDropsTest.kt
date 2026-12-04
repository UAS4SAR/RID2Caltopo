package org.ncssar.rid2caltopo.btrx

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ncssar.rid2caltopo.btrx.BtrxDeskPodModel.LinkPhase

class BtrxDeskLinkDropsTest {
    private val zone = ZoneId.of("America/Los_Angeles")
    private val at958 = ZonedDateTime.of(2026, 12, 4, 9, 58, 0, 0, zone).toInstant().toEpochMilli()
    private val at951 = ZonedDateTime.of(2026, 12, 4, 9, 51, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun clockHmaIs12HourUs() {
        assertEquals("9:58 AM", BtrxDeskPodText.clockHma(at958, zone))
        val noon = ZonedDateTime.of(2026, 12, 4, 12, 5, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("12:05 PM", BtrxDeskPodText.clockHma(noon, zone))
        assertEquals("09:58", BtrxDeskPodText.clockHm(at958, zone))
    }

    @Test
    fun durationWording() {
        assertEquals("0 s", BtrxDeskLinkDrops.durationText(0))
        assertEquals("0 s", BtrxDeskLinkDrops.durationText(-1))
        assertEquals("1 s", BtrxDeskLinkDrops.durationText(1_000))
        assertEquals("6 s", BtrxDeskLinkDrops.durationText(6_000))
        assertEquals("59 s", BtrxDeskLinkDrops.durationText(59_000))
        assertEquals("1 min", BtrxDeskLinkDrops.durationText(60_000))
        assertEquals("1 min 1 s", BtrxDeskLinkDrops.durationText(61_000))
        assertEquals("2 min 15 s", BtrxDeskLinkDrops.durationText(135_000))
        assertEquals("1 hr", BtrxDeskLinkDrops.durationText(3_600_000))
        assertEquals("1 hr 1 min", BtrxDeskLinkDrops.durationText(3_660_000))
        assertEquals("1 hr 5 min", BtrxDeskLinkDrops.durationText(3_900_000))
        assertEquals("1 hr", BtrxDeskLinkDrops.durationText(3_630_000))
    }

    @Test
    fun causeClassification() {
        assertEquals("adapter off", BtrxDeskLinkDrops.classify("Bluetooth is off."))
        assertEquals("adapter off", BtrxDeskLinkDrops.classify("Bluetooth is off. Retrying in 2 s."))
        assertEquals("adapter off", BtrxDeskLinkDrops.classify("powered off"))
        assertEquals("adapter off", BtrxDeskLinkDrops.classify("Bluetooth state"))
        assertEquals("adapter off", BtrxDeskLinkDrops.classify("adapter off"))
        assertEquals("timeout", BtrxDeskLinkDrops.classify("connection timed out"))
        assertEquals("timeout", BtrxDeskLinkDrops.classify("a Bluetooth operation timed out"))
        assertEquals("timeout", BtrxDeskLinkDrops.classify("Bluetooth link lost: connection timed out."))
        assertEquals("disconnected (status 147)", BtrxDeskLinkDrops.classify("disconnected (status 147)"))
        assertEquals("disconnected (status 147)", BtrxDeskLinkDrops.classify("Bluetooth link lost: disconnected (status 147)."))
        assertEquals("connection failed (status 8)", BtrxDeskLinkDrops.classify("connection failed (status 8)"))
        assertEquals("a FromRadio read failed (status 3)", BtrxDeskLinkDrops.classify("a FromRadio read failed (status 3)"))
        val raw = "x".repeat(90)
        assertEquals(80, BtrxDeskLinkDrops.classify(raw).length)
        assertEquals("scan failed", BtrxDeskLinkDrops.classify("Bluetooth link lost: scan failed."))
    }

    @Test
    fun firstReadyIsNotADropAndADropoutRecovers() {
        val lines = mutableListOf<String>()
        val drops = BtrxDeskLinkDrops { lines += it }
        drops.onPhase(LinkPhase.SCANNING, at958 - 10_000, "Looking for the Desk Pod.")
        drops.onPhase(LinkPhase.READY, at958 - 5_000, null)
        assertEquals(0, drops.count)
        assertTrue(drops.drops.isEmpty())
        assertEquals("No dropouts this session", drops.summary(at958, zone))
        assertNull(drops.recentLine(at958, zone))

        drops.onPhase(LinkPhase.RETRY_WAIT, at958, "disconnected (status 147)")
        assertEquals(0, drops.count)
        assertEquals("disconnected (status 147)", drops.drops.single().cause)
        assertEquals("Desk Pod link down since 9:58 AM (6 s so far)", drops.summary(at958 + 6_000, zone))
        assertEquals("Recent dropouts: 9:58 AM ongoing (6 s)", drops.recentLine(at958 + 6_000, zone))
        drops.onPhase(LinkPhase.CONNECTING, at958 + 1_000, "connection timed out")
        assertEquals(at958, drops.drops.single().startedMs)
        assertEquals("disconnected (status 147)", drops.drops.single().cause)

        drops.onPhase(LinkPhase.READY, at958 + 6_000, null)
        assertEquals(1, drops.count)
        assertEquals(at958 + 6_000, drops.drops.single().endedMs)
        assertEquals("Desk Pod link dropped 1 time this session, last at 9:58 AM for 6 s", drops.summary(at958 + 6_000, zone))
        assertEquals(
            "Recent dropouts: 9:58 AM 6 s (disconnected (status 147))",
            drops.recentLine(at958 + 6_000, zone),
        )
        assertEquals(
            listOf(
                "Desk Pod link dropped (disconnected (status 147))",
                "Desk Pod link recovered after 6 s (disconnected (status 147)); 1 drop(s) this session",
            ),
            lines,
        )
    }

    @Test
    fun aSecondDropUsesTheLaterTime() {
        val drops = BtrxDeskLinkDrops()
        drops.onPhase(LinkPhase.READY, at951, null)
        drops.onPhase(LinkPhase.RETRY_WAIT, at951, "timeout")
        drops.onPhase(LinkPhase.READY, at951 + 2_000, null)
        drops.onPhase(LinkPhase.RETRY_WAIT, at958, "disconnected (status 147)")
        drops.onPhase(LinkPhase.READY, at958 + 6_000, null)
        assertEquals(2, drops.count)
        assertEquals(
            "Desk Pod link dropped 2 times this session, last at 9:58 AM for 6 s",
            drops.summary(at958 + 6_000, zone),
        )
        assertEquals(
            "Recent dropouts: 9:58 AM 6 s (disconnected (status 147)); 9:51 AM 2 s (timeout)",
            drops.recentLine(at958 + 6_000, zone),
        )
    }

    @Test
    fun openDropAfterCompletedOnes() {
        val drops = BtrxDeskLinkDrops()
        drops.onPhase(LinkPhase.READY, at951, null)
        repeat(3) { i ->
            val start = at951 + i * 60_000
            drops.onPhase(LinkPhase.RETRY_WAIT, start, "timeout")
            drops.onPhase(LinkPhase.READY, start + 1_000, null)
        }
        drops.onPhase(LinkPhase.RETRY_WAIT, at958, "disconnected (status 147)")
        assertEquals(3, drops.count)
        assertEquals(
            "Desk Pod link dropped 3 times this session, down since 9:58 AM (6 s so far)",
            drops.summary(at958 + 6_000, zone),
        )
        assertTrue(drops.recentLine(at958 + 6_000, zone)!!.startsWith("Recent dropouts: 9:58 AM ongoing (6 s);"))
        assertEquals("Desk Pod link down since 9:58 AM (0 s so far)", BtrxDeskLinkDrops().also {
            it.onPhase(LinkPhase.READY, at958, null)
            it.onPhase(LinkPhase.RETRY_WAIT, at958, "timeout")
        }.summary(at958 - 5_000, zone))
    }

    @Test
    fun offAndUsbPauseAreNotDrops() {
        val lines = mutableListOf<String>()
        val drops = BtrxDeskLinkDrops { lines += it }
        drops.onPhase(LinkPhase.READY, at958, null)
        drops.onPhase(LinkPhase.OFF, at958 + 1_000, "Bluetooth link is off.")
        drops.onPhase(LinkPhase.SCANNING, at958 + 2_000, "Looking for the Desk Pod.")
        drops.onPhase(LinkPhase.READY, at958 + 3_000, null)
        drops.onPhase(LinkPhase.PAUSED_FOR_USB, at958 + 4_000, "USB or off")
        drops.onPhase(LinkPhase.READY, at958 + 5_000, null)
        assertEquals(0, drops.count)
        assertTrue(drops.drops.isEmpty())
        assertTrue(lines.isEmpty())
        assertEquals("No dropouts this session", drops.summary(at958 + 5_000, zone))
    }

    @Test
    fun unavailableIsAdapterOff() {
        val drops = BtrxDeskLinkDrops()
        drops.onPhase(LinkPhase.READY, at958, null)
        drops.onPhase(LinkPhase.UNAVAILABLE, at958, "Bluetooth is off.")
        assertEquals("adapter off", drops.drops.single().cause)
        assertEquals(0, drops.count)
        drops.onPhase(LinkPhase.RETRY_WAIT, at958 + 1_000, "connection timed out")
        assertEquals(1, drops.drops.size)
        assertEquals("adapter off", drops.drops.single().cause)
        assertEquals(at958, drops.drops.single().startedMs)
    }

    @Test
    fun twentyOneDropsKeepTheLastTwentyAndTheTrueCount() {
        val drops = BtrxDeskLinkDrops()
        var t = 1_000_000L
        val starts = ArrayList<Long>()
        drops.onPhase(LinkPhase.READY, t, null)
        repeat(21) {
            t += 1_000
            starts += t
            drops.onPhase(LinkPhase.RETRY_WAIT, t, "timeout")
            t += 1_000
            drops.onPhase(LinkPhase.READY, t, null)
        }
        assertEquals(21, drops.count)
        assertEquals(20, drops.drops.size)
        assertEquals(starts[1], drops.drops.first().startedMs)
        assertEquals(starts[20], drops.drops.last().startedMs)
        assertTrue(drops.summary(t, zone).startsWith("Desk Pod link dropped 21 times this session, last at "))
        assertEquals(5, drops.recentLine(t, zone)!!.split("; ").size)
        drops.reset()
        assertEquals(0, drops.count)
        assertTrue(drops.drops.isEmpty())
        assertEquals("No dropouts this session", drops.summary(t, zone))
        assertNull(drops.recentLine(t, zone))
    }

    @Test
    fun switchOffDoesNotClearApprovalInSource() {
        val manager = mainFile("java/org/ncssar/rid2caltopo/btrx/BtrxManager.kt")
        val fn = manager.substring(manager.indexOf("fun setBluetoothEnabled"), manager.indexOf("fun setUsbDebugEnabled"))
        val code = fn.lines().filter { !it.trim().startsWith("//") && !it.trim().startsWith("*") }.joinToString("\n")
        assertFalse(code, code.contains("resetDeskChoice"))
        assertFalse(code, code.contains("clearApproved"))
        assertTrue(fn.contains("clearApproved"))
        val ble = mainFile("java/org/ncssar/rid2caltopo/btrx/BtrxBleLink.kt")
        val start = ble.substring(ble.indexOf("fun start("), ble.indexOf("fun stop("))
        val stop = ble.substring(ble.indexOf("fun stop("), ble.indexOf("// ---- connect loop"))
        assertFalse(start.contains("approved"))
        assertFalse(stop.contains("approved"))
        val screen = mainFile("java/org/ncssar/rid2caltopo/ui/DeskPodScreen.kt")
        val health = screen.indexOf("SectionTitle(\"Link health\")")
        val summary = screen.indexOf("deskLinkDropLine", health)
        val recent = screen.indexOf("deskLinkDropRecent", summary)
        val lines = screen.indexOf("healthLines", recent)
        assertTrue(health < summary && summary < recent && recent < lines)
        assertTrue(screen.contains("bodySmall"))
    }

    private fun mainFile(rel: String): String {
        val wd = java.io.File(requireNotNull(System.getProperty("user.dir")))
        return listOf(java.io.File(wd, "src/main/$rel"), java.io.File(wd, "app/src/main/$rel")).first { it.isFile }.readText()
    }
}
