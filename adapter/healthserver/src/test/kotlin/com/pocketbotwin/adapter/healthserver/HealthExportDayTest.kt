package com.pocketbotwin.adapter.healthserver
import com.pocketbotwin.core.contracts.HealthExportRecord
import org.junit.Assert.*
import org.junit.Test
import java.time.*
class HealthExportDayTest {
    private fun ms(s:String)=Instant.parse(s).toEpochMilli()
    @Test fun excludesOlderAndCurrentDaysAndUsesSleepWakeDay() {
        val day="2026-11-08"
        fun row(source:String,key:String,t:String)=HealthExportRecord(source,"id","{\"$key\":${ms(t)}}")
        assertFalse(HealthExportDay.includes(row("metric","start","2026-11-07T23:59:59Z"),day))
        assertTrue(HealthExportDay.includes(row("metric","start","2026-11-08T05:00:00Z"),day))
        assertFalse(HealthExportDay.includes(row("metric","start","2026-11-09T05:00:00Z"),day))
        assertTrue(HealthExportDay.includes(row("sleep","end","2026-11-08T12:00:00Z"),day))
        assertTrue(HealthExportDay.includes(row("workout","startedAt","2026-11-08T17:00:00Z"),day))
        assertFalse(HealthExportDay.includes(HealthExportRecord("sleep","old","{}",true),day))
    }
    @Test fun bodyBreathingAndStepsAreLimitedToSameDay() {
        val at=ms("2026-11-08T17:00:00Z")
        val rows=listOf(
            HealthExportRecord("body","b","{\"observation\":{\"at\":$at}}"),
            HealthExportRecord("breathing","p","{\"at\":$at}"),
            HealthExportRecord("phone_steps","s","{\"date\":\"2026-11-08\"}")
        )
        rows.forEach {assertTrue(HealthExportDay.includes(it,"2026-11-08"));assertFalse(HealthExportDay.includes(it,"2026-11-07"))}
    }
    @Test fun previousCalendarDayHandlesDst() {
        assertEquals("2026-11-01",HealthExportDay.previous(ms("2026-11-02T05:01:00Z")))
        assertEquals("2026-03-08",HealthExportDay.previous(ms("2026-03-09T04:01:00Z")))
    }
}
