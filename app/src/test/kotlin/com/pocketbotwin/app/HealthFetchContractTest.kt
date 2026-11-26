package com.pocketbotwin.app

import com.pocketbotwin.core.model.HealthAttemptOutcome
import org.junit.Assert.*
import org.junit.Test

class HealthFetchContractTest {
    @Test fun fetchUsesExistingManualAcquisitionContract() {
        val attempt=fetchHeartRateAttempt("operation",1000,500,"boot")
        assertEquals("manual",attempt.origin)
        assertEquals("operation/bpm",attempt.id)
        assertNull(attempt.runId)
        assertNull(attempt.slotIndex)
        assertEquals(HealthAttemptOutcome.PENDING,attempt.outcome)
    }
}
