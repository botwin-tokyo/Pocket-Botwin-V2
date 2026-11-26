package com.pocketbotwin.core.model
import java.time.*
import org.junit.Test
import org.junit.Assert.*
class WorkoutDailyTotalsTest {
    @Test fun midnightSplitAndDstDoNotDuplicateMinutes() {
        val zone=ZoneId.of("America/Toronto");val day=LocalDate.of(2026,10,23)
        val start=day.atTime(23,50).atZone(zone).toInstant().toEpochMilli()
        val w=Workout("x",startedAt=start,startedElapsed=0,bootId="b",state=WorkoutState.COMPLETED,durationMillis=1200000)
        assertEquals(600000L,workoutDailyMillis(w,day,zone));assertEquals(600000L,workoutDailyMillis(w,day.plusDays(1),zone))
        assertEquals(0L,workoutDailyMillis(w.copy(clockChanged=true),day,zone))
        val dst=LocalDate.of(2026,11,1);val ds=dst.atStartOfDay(zone).toInstant().toEpochMilli()
        assertEquals(25*3600000L,workoutDailyMillis(w.copy(startedAt=ds,durationMillis=25*3600000L),dst,zone))
    }
}
