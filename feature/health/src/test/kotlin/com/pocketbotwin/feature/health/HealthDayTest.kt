package com.pocketbotwin.feature.health

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class HealthDayTest {
    @Test fun localDayHandlesDaylightSaving() {
        val zone=ZoneId.of("America/Toronto")
        val spring=healthDayBounds(LocalDate.of(2026,3,8),zone)
        val fall=healthDayBounds(LocalDate.of(2026,11,1),zone)
        assertEquals(23L*3600000,spring.second-spring.first)
        assertEquals(25L*3600000,fall.second-fall.first)
    }
    @Test fun clockChangeIsVisible() {assertEquals("phone clock changed",ageLabel(1000,2000))}
}
