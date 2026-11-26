package com.pocketbotwin.core.model
import org.junit.Test
import org.junit.Assert.*
class WorkoutHealthMatchingTest {
    @Test fun joinsByOwnedIntervalNotArrivalAndExcludesPartialOrDeletedSources() {
        val event=HealthEvent("e","s",1,99999,0,HeartRateSource.INDEPENDENT_RING,"heart_rate","",bpm=80,protocolSession=1,rawFlag=1)
        val attempt=HealthAttempt("a",dueAt=1000,dueElapsed=1,bootId="b",outcome=HealthAttemptOutcome.SUCCESS,startedAt=2000,completedAt=3000,protocolSession=1,readingId="e")
        assertEquals(1,workoutHeartSamples(1500,4000,listOf(attempt),listOf(event),emptyList()).size)
        assertTrue(workoutHeartSamples(2500,4000,listOf(attempt),listOf(event),emptyList()).isEmpty())
        assertTrue(workoutHeartSamples(1500,4000,listOf(attempt),emptyList(),emptyList()).isEmpty())
        assertTrue(workoutHeartSamples(1500,4000,listOf(attempt),listOf(event.copy(protocolSession=2)),emptyList()).isEmpty())
    }
}
