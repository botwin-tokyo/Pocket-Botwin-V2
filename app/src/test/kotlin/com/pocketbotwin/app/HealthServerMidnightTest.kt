package com.pocketbotwin.app
import java.time.*
import org.junit.Assert.*
import org.junit.Test
class HealthServerMidnightTest {
    private fun at(value:String)=ZonedDateTime.parse(value).toInstant().toEpochMilli()
    @Test fun utcDaysUseCalendarMidnight() {
        val spring=at("2026-03-08T00:00:00Z[UTC]")
        val fall=at("2026-11-01T00:00:00Z[UTC]")
        assertEquals(24*3600000L,HealthServerMidnight.next(spring)-spring)
        assertEquals(24*3600000L,HealthServerMidnight.next(fall)-fall)
    }
    @Test fun outstandingDaysSurviveTwoMissedMidnightsAndDst() {
        val start = at("2026-11-01T00:00:00Z[UTC]")
        val end = at("2026-11-03T10:00:00Z[UTC]")
        assertEquals(listOf("2026-10-31", "2026-11-01", "2026-11-02"),
            HealthServerMidnight.dueDays(start, end).map { it.toString() }.toList())
    }
    @Test fun phoneZoneDoesNotChangeScheduleZone() {
        val now=at("2026-11-09T23:59:00Z[UTC]")
        assertEquals(60000L,HealthServerMidnight.next(now)-now)
        assertEquals(at("2026-11-10T00:00:00Z[UTC]"),HealthServerMidnight.next(now))
    }
}
