package com.pocketbotwin.adapter.ring

import org.junit.Assert.*
import org.junit.Test

class DaytimeScheduleTest {
    @Test fun startsImmediatelyAndKeepsAnchor() {
        assertEquals(0L,DaytimeSchedule.due(100,900000,0,100)!!.newest)
        assertNull(DaytimeSchedule.due(100,900000,1,900099))
        assertEquals(1800100L,DaytimeSchedule.due(100,900000,1,920100)!!.nextElapsed)
    }
    @Test fun lateWakeHasOnlyOneCandidateAndExplicitMissedRange() {
        val due=DaytimeSchedule.due(0,900000,1,3700000)!!
        assertEquals(4L,due.newest); assertEquals(listOf(1L,2L,3L),due.missed.toList())
        assertNull(DaytimeSchedule.due(0,900000,5,3700000))
    }
    @Test fun neverSchedulesBeforeAnchorOrIgnoresSpacing() {
        assertNull(DaytimeSchedule.due(100,900000,0,99))
        assertEquals(299999L,DaytimeSchedule.spacingRemaining(1001,1000))
        assertEquals(0L,DaytimeSchedule.spacingRemaining(301000,1000))
        assertEquals(0L,DaytimeSchedule.spacingRemaining(1,null))
    }
}
