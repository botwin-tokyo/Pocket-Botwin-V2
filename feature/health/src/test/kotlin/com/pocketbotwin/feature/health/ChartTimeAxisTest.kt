package com.pocketbotwin.feature.health

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class ChartTimeAxisTest {
    @Test fun overnightLabelsCrossMidnightUsingRecordedOffset() {
        val offset=ZoneOffset.ofHours(-4)
        val start=OffsetDateTime.parse("2026-10-17T21:00:00-04:00").toInstant().toEpochMilli()
        assertEquals(listOf("21:00","22:45","00:30","02:15","04:00"),chartTimeLabels(start,start+7*3600000,offset))
    }
    @Test fun daylightSavingDayUsesElapsedPlotPositions() {
        val zone=ZoneId.of("America/Toronto")
        val date=LocalDate.of(2026,11,1)
        val start=date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end=date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        assertEquals(listOf("00:00","05:15","11:30","17:45","00:00"),chartTimeLabels(start,end,zone))
    }
}
