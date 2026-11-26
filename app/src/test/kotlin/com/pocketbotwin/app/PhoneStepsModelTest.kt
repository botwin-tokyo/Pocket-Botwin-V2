package com.pocketbotwin.app

import org.junit.Test
import org.junit.Assert.*
import java.time.*

class PhoneStepsModelTest {
    private fun day(date:String="2026-10-21",session:String="a",startOffset:Long=0,endOffset:Long=3600000):PhoneStepDay {
        val start=LocalDate.parse(date).atStartOfDay(ZoneId.of("America/Toronto")).toInstant().toEpochMilli()
        return PhoneStepDay(session,date,"America/Toronto",start+startOffset,start+endOffset,listOf(StepInterval(start+startOffset,start+endOffset,123)),start+endOffset)
    }
    @Test fun separateSessionsAddWithoutAddingRingOrDuplicates() {
        val a=day();val b=day(session="b",startOffset=7200000,endOffset=10800000)
        assertEquals(246L,phoneStepTotal(listOf(a,b)));assertNull(phoneStepTotal(listOf(a,a)))
        assertNull(phoneStepTotal(listOf(a,day(session="b"))));assertNull(phoneStepTotal(emptyList()))
        assertNull(phoneStepTotal(listOf(a,day("2026-10-22"))))
    }
    @Test fun dstDaysUseActualMidnightBoundaries() {
        for((date,hours) in listOf("2026-03-08" to 23,"2026-11-01" to 25)) {
            val d=day(date,endOffset=hours*3600000L);validateStepDay(d)
            assertTrue(runCatching {validateStepDay(d.copy(coverageEnd=d.coverageEnd+1,updatedAt=d.updatedAt+1))}.isFailure)
        }
    }
    @Test fun malformedResponsesCannotReplaceHistory() {
        val d=day();validateStepDay(d)
        assertTrue(runCatching {validateStepDay(d.copy(intervals=d.intervals+d.intervals))}.isFailure)
        assertTrue(runCatching {validateStepDay(d.copy(intervals=listOf(d.intervals[0].copy(count=-1))))}.isFailure)
        assertTrue(runCatching {validateStepDay(d.copy(updatedAt=d.coverageEnd-1))}.isFailure)
    }
}
