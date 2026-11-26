package com.pocketbotwin.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.Assert.*
import java.time.*

class PhoneStepsStoreTest {
    @Test fun reopenReplayAndFailedSnapshotPreserveHistory() {
        val context=ApplicationProvider.getApplicationContext<Context>()
        val name="steps-test-${System.nanoTime()}.db"
        val start=LocalDate.of(2026,10,21).atStartOfDay(ZoneId.of("America/Toronto")).toInstant().toEpochMilli()
        val day=PhoneStepDay("session","2026-10-21","America/Toronto",start,start+3600000,listOf(StepInterval(start,start+3600000,123)),start+3600000)
        try {
            PhoneStepsStore(context,name).use {store->
                store.updateSettings(PhoneStepSettings(enabled=true,session="session",startedAt=start))
                store.replaceDays(listOf(day));store.replaceDays(listOf(day))
                assertEquals(1,store.days().size)
                assertTrue(runCatching {store.replaceDays(listOf(day.copy(intervals=listOf(day.intervals[0].copy(count=-1)))))}.isFailure)
                assertEquals(123L,store.days().single().total)
            }
            PhoneStepsStore(context,name).use {store->
                assertTrue(store.settings().enabled);assertEquals(123L,store.days().single().total)
                val resumed=day.copy(session="resumed",coverageStart=start+7200000,coverageEnd=start+10800000,
                    intervals=listOf(StepInterval(start+7200000,start+10800000,10)),updatedAt=start+10800000)
                store.replaceDays(listOf(resumed));assertEquals(133L,phoneStepTotal(store.days()))
            }
        } finally {context.deleteDatabase(name)}
    }
}
