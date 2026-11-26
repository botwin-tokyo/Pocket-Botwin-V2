package com.pocketbotwin.feature.health

import com.pocketbotwin.core.model.*
import org.junit.Test
import org.junit.Assert.*

class HealthCoverageTest {
    @Test fun coverageExcludesManualPausedAndDuplicatesAndNeverBridgesRuns() {
        fun a(n:Long,outcome:HealthAttemptOutcome)=HealthAttempt("a$n","r",0,n,1000+n*900_000,n*900_000,"b",outcome=outcome)
        val success=a(0,HealthAttemptOutcome.SUCCESS)
        val result=healthCoverage(listOf(success,success,a(1,HealthAttemptOutcome.MISSED),a(2,HealthAttemptOutcome.SUCCESS),a(3,HealthAttemptOutcome.CANCELLED),a(4,HealthAttemptOutcome.PENDING),
            a(5,HealthAttemptOutcome.SUCCESS).copy(runId="other"),HealthAttempt("manual",dueAt=1000,dueElapsed=0,bootId="b",origin="manual",outcome=HealthAttemptOutcome.SUCCESS)))
        assertEquals(3,result.successful);assertEquals(4,result.eligible);assertEquals(1,result.missed)
        assertEquals(1_800_000L,result.longestSuccessGap)
        assertNull(healthCoverage(emptyList()).longestSuccessGap)
    }
}
