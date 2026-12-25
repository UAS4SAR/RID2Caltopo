package org.ncssar.rid2caltopo.coverage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

class MapCoverageSheetDatePrefixTest {
    private val la = TimeZone.getTimeZone("America/Los_Angeles")
    // 2026-12-25 09:26 PST = 2026-12-25 17:26 UTC
    private val dec25 = 1_798_220_760_000L

    @Test fun titlesCarryLocalDayPrefix() {
        assertEquals("25Dec", MapCoveragePublisher.dayPrefix(dec25, la))
        assertEquals("25Dec Ken T.'s Samsung SM-X350 IR Coverage",
            MapCoveragePublisher.dayPrefix(dec25, la) + " " + MapCoveragePublisher.sheetTitle("Ken T.'s Samsung SM-X350", CoverageSensorMode.IR))
        assertEquals("25Dec Ken T.'s Samsung SM-X350 IR Coverage", MapCoveragePublisher.datedSheetTitle("Ken T.'s Samsung SM-X350", CoverageSensorMode.IR, dec25, la))
        assertEquals("25Dec Ken T.'s Samsung SM-X350 Visual Coverage", MapCoveragePublisher.datedSheetTitle("Ken T.'s Samsung SM-X350", CoverageSensorMode.VISUAL, dec25, la))
    }

    @Test fun prefixUsesLocalDayNotUtcAndPadsSingleDigitDays() {
        // 2026-12-26 01:00 UTC is still 2026-12-25 in Los Angeles.
        val utcNextDay = dec25 + 7 * 3_600_000L + 34 * 60_000L
        assertEquals("25Dec", MapCoveragePublisher.dayPrefix(utcNextDay, la))
        assertEquals("26Dec", MapCoveragePublisher.dayPrefix(utcNextDay, TimeZone.getTimeZone("UTC")))
        val dec2 = dec25 - 23 * 86_400_000L
        assertEquals("02Dec", MapCoveragePublisher.dayPrefix(dec2, la))
    }

    @Test fun prefixIsIdempotent() {
        val base = MapCoveragePublisher.sheetTitle("Ken T.'s Samsung SM-X350", CoverageSensorMode.IR)
        val once = MapCoveragePublisher.datedSheetTitle("Ken T.'s Samsung SM-X350", CoverageSensorMode.IR, dec25, la)
        assertEquals("25Dec " + base, once)
        // Re-dating an already prefixed title replaces the prefix instead of stacking another.
        val nextDay = MapCoveragePublisher.datedSheetTitle(once, CoverageSensorMode.IR, dec25 + 86_400_000L, la)
        assertEquals("26Dec " + base, nextDay)
        assertEquals(once, MapCoveragePublisher.datedSheetTitle(once, CoverageSensorMode.IR, dec25, la))
    }

    @Test fun sameDayKeepsSheetIdAndNewDayGetsNewSheetId() {
        val d25 = MapCoveragePublisher.dayPrefix(dec25, la)
        val d25Later = MapCoveragePublisher.dayPrefix(dec25 + 3_600_000L, la)
        val d26 = MapCoveragePublisher.dayPrefix(dec25 + 86_400_000L, la)
        val a = MapCoveragePublisher.datedDeterministicSheetId("dev", "MAP", CoverageSensorMode.IR, d25)
        assertEquals(a, MapCoveragePublisher.datedDeterministicSheetId("dev", "MAP", CoverageSensorMode.IR, d25Later))
        assertNotEquals(a, MapCoveragePublisher.datedDeterministicSheetId("dev", "MAP", CoverageSensorMode.IR, d26))
        assertNotEquals(a, MapCoveragePublisher.datedDeterministicSheetId("dev", "MAP", CoverageSensorMode.VISUAL, d25))
        assertNotEquals(a, MapCoveragePublisher.deterministicSheetId("dev", "MAP", CoverageSensorMode.IR))
    }

    @Test fun storedSheetFromEarlierDayIsNotReused() {
        val today = "26Dec Ken T.'s Samsung SM-X350 IR Coverage"
        val sheets = listOf(
            MapCoveragePublisher.MapSheet("y1", "25Dec Ken T.'s Samsung SM-X350 IR Coverage"),
            MapCoveragePublisher.MapSheet("t1", today),
        )
        assertNull(MapCoveragePublisher.storedSheetIdForTitle(sheets, "y1", today))
        assertEquals("t1", MapCoveragePublisher.storedSheetIdForTitle(sheets, "t1", today))
        assertNull(MapCoveragePublisher.matchExistingSheet(sheets.filter { it.id != "t1" }, "det-26",
            MapCoveragePublisher.storedSheetIdForTitle(sheets, "y1", today), today))
    }
}
