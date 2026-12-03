package com.afec.app

import com.afec.app.domain.FinishedItems
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FinishedItemsTest {

    private val zone: ZoneOffset = ZoneOffset.UTC
    private val now = at(2026, 6, 30)

    private fun at(year: Int, month: Int, day: Int, hour: Int = 12): Long =
        LocalDate.of(year, month, day).atTime(hour, 0).toInstant(zone).toEpochMilli()

    @Test
    fun cardIsVisibleUntilItIsTenDaysOld() {
        // Delivered 9 days ago: still on screen.
        assertFalse(FinishedItems.isHidden(at(2026, 6, 21), now, zone))
        // Exactly 10 days old: gone.
        assertTrue(FinishedItems.isHidden(at(2026, 6, 20), now, zone))
        assertTrue(FinishedItems.isHidden(at(2026, 6, 1), now, zone))
    }

    @Test
    fun sameDayAndFutureAnchorsStayVisible() {
        assertFalse(FinishedItems.isHidden(at(2026, 6, 30), now, zone))
        // Clock skew or a manually entered future date must never hide a card.
        assertFalse(FinishedItems.isHidden(at(2026, 7, 15), now, zone))
    }

    @Test
    fun ageIsCountedInCalendarDaysNotHours() {
        val lateDelivery = at(2026, 6, 20, hour = 23)
        val justAfterMidnight = LocalDate.of(2026, 6, 30)
            .atTime(0, 5).toInstant(zone).toEpochMilli()
        assertTrue(FinishedItems.isHidden(lateDelivery, justAfterMidnight, zone))
    }

    @Test
    fun retentionWindowEndsAtNinetyDays() {
        assertFalse(FinishedItems.isBeyondRetention(at(2026, 4, 2), now, zone)) // 89 days
        assertTrue(FinishedItems.isBeyondRetention(at(2026, 4, 1), now, zone)) // 90 days
        assertFalse(FinishedItems.isBeyondRetention(at(2026, 6, 20), now, zone)) // hidden, kept
    }

    @Test
    fun purgeCutoffKeepsTheOldestRetainedDay() {
        val cutoff = FinishedItems.purgeCutoff(now, zone)
        assertEquals(
            LocalDate.of(2026, 4, 2).atStartOfDay(zone).toInstant().toEpochMilli(),
            cutoff
        )
        // Anything anchored before the cutoff is past retention; nothing at or after it is.
        assertTrue(at(2026, 4, 1, hour = 23) < cutoff)
        assertFalse(at(2026, 4, 2, hour = 0) < cutoff)
        assertFalse(at(2026, 4, 2, hour = 23) < cutoff)
    }
}
