package com.pocketbotwin.adapter.ring

import org.junit.Assert.*
import org.junit.Test
import java.time.ZonedDateTime

class SleepDownloadScheduleTest {
    private val window=SleepWindow()
    private val now=ZonedDateTime.parse("2026-10-22T03:55:00-04:00[America/Toronto]")
    private val epoch=now.toInstant().toEpochMilli()
    @Test fun downloadsBeforePreferredWakeAndDuringSleep() {
        assertTrue(SleepDownloadSchedule.mayAttempt(now,window,null,null,0,0))
        assertTrue(SleepDownloadSchedule.mayAttempt(now.minusHours(3),window,null,null,0,0))
    }
    @Test fun successfulEmptyDownloadIsRetriedAfterFifteenMinutes() {
        assertFalse(SleepDownloadSchedule.mayAttempt(now,window,epoch-60000,null,0,0))
        assertTrue(SleepDownloadSchedule.mayAttempt(now,window,epoch-900000,"2026-10-22",3,epoch-900000))
    }
    @Test fun awakeCueExpeditesButDoesNotFlood() {
        assertTrue(SleepDownloadSchedule.mayAttempt(now,window,epoch-120000,"2026-10-22",3,epoch-120000,true))
        assertFalse(SleepDownloadSchedule.mayAttempt(now,window,epoch-30000,"2026-10-22",3,epoch-30000,true))
        assertFalse(SleepDownloadSchedule.mayAttempt(now,window,null,"2026-10-22",SleepDownloadSchedule.MAX_ATTEMPTS,epoch-900000,true))
    }
    @Test fun newDayRetainsSpacingAndResetsBudget() {
        assertFalse(SleepDownloadSchedule.mayAttempt(now,window,null,"2026-10-21",SleepDownloadSchedule.MAX_ATTEMPTS,epoch-1000))
        assertTrue(SleepDownloadSchedule.mayAttempt(now,window,null,"2026-10-21",SleepDownloadSchedule.MAX_ATTEMPTS,epoch-900000))
    }
}
