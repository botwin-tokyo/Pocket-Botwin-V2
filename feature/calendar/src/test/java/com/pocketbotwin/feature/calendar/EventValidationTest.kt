package com.pocketbotwin.feature.calendar

import com.pocketbotwin.feature.calendar.domain.EventValidation
import org.junit.Assert.*
import org.junit.Test

class EventValidationTest {
    @Test fun rejectsEmptyTitle() { assertNotNull(EventValidation.titleError("  ")) }
    @Test fun rejectsDaylightSavingGap() {
        assertNotNull(EventValidation.rangeError("2026-03-08T02:30", "2026-03-08T04:30", false, "America/Toronto"))
    }
    @Test fun overlapOffsetSelectionIsExplicit() {
        val early = EventValidation.resolveLocal("2026-11-01T01:30", "America/Toronto", false)
        val late = EventValidation.resolveLocal("2026-11-01T01:30", "America/Toronto", true)
        assertEquals(3600L, late.toEpochSecond() - early.toEpochSecond())
    }
    @Test fun allDayUsesExclusiveEndDate() {
        assertNull(EventValidation.rangeError("2026-09-30", "2026-10-01", true, "UTC"))
        assertNotNull(EventValidation.rangeError("2026-09-30", "2026-09-30", true, "UTC"))
    }
    @Test fun rejectsBackwardsTimedRange() {
        assertNotNull(EventValidation.rangeError("2026-09-30T16:00", "2026-09-30T15:00", false, "UTC"))
    }
    @Test fun rejectsMalformedZone() {
        assertNotNull(EventValidation.rangeError("2026-09-30T16:00", "2026-09-30T17:00", false, "not-a-zone"))
    }
}
