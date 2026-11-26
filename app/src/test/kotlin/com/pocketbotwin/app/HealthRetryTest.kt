package com.pocketbotwin.app
import org.junit.Assert.*
import org.junit.Test
class HealthRetryTest {
    @Test fun honorsServerDelayAndCapsBackoff() {
        assertEquals(100000L,HealthRetry.next(1000,0,100000,0))
        assertEquals(31000L,HealthRetry.next(1000,0,0,0))
        assertEquals(21601000L,HealthRetry.next(1000,40,0,0))
    }
}
