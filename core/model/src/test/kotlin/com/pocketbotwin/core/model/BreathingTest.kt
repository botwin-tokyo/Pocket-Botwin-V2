package com.pocketbotwin.core.model
import org.junit.Test
import org.junit.Assert.*
import java.time.*
class BreathingTest {
    @Test fun healthProjectionRespectsLocalDaySourceAndIncompleteTests() {
        val z=ZoneId.of("America/Toronto");val day=LocalDate.of(2026,10,24)
        val midnight=day.atStartOfDay(z).toInstant().toEpochMilli()
        fun row(id:String,at:Long,source:String="MIR_BLE",status:String="SAVED")=BreathSummary(id,at,"Test",source,status,mapOf("fvc" to 3.0),emptyList(),1)
        val a=row("a",midnight);val imported=row("b",midnight+1000,"MIR_CSV")
        val rows=listOf(a,a,imported,row("partial",midnight,status="INTERRUPTED"),row("tomorrow",day.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli()),row("old",day.minusDays(30).atStartOfDay(z).toInstant().toEpochMilli()))
        assertEquals(listOf(a,imported),breathingHistory(rows,day,z))
        assertEquals(listOf(imported),breathingHistory(rows,day,z,"MIR_CSV"))
    }
    @Test fun summaryUsesOneRealCompleteTrialRatherThanSyntheticMaxima() {
        val a=BreathTrial("a",1,mapOf("fvc" to 5.0,"fev1" to 2.0))
        val b=BreathTrial("b",2,mapOf("fvc" to 4.0,"fev1" to 4.0))
        val partial=BreathTrial("c",3,mapOf("fvc" to 9.0,"fev1" to 9.0),complete=false)
        assertEquals(b.metrics,BreathSession("s",1,trials=listOf(a,b,partial)).summary().metrics)
    }
    @Test fun mirImportPreservesCurvesAndDeterministicIdentity() {
        val csv="SESSION_DATE;FVC_M;FEV1_M;PEF_L/M;FVC_Flow_Volume_Points\n24/10/2026 06:50:00;4.5;3.5;420;(0 , 0) | (1 , 7) |"
        val a=MirCsv.parse(csv,ZoneId.of("America/Toronto"));assertTrue(a.warnings.isEmpty());assertEquals(2,a.sessions.single().trials.single().flowVolume.size)
        assertEquals(420.0,a.sessions.single().trials.single().metrics["pef"]!!,0.0)
        assertEquals(a,MirCsv.parse(csv,ZoneId.of("America/Toronto")))
    }
    @Test fun malformedRowNeverCreatesInventedReadings() {
        val a=MirCsv.parse("SESSION_DATE;FVC_M\n31/02/2026 10:00:00;NaN",ZoneId.of("UTC"));assertTrue(a.sessions.isEmpty());assertEquals(1,a.warnings.size)
        assertThrows(IllegalArgumentException::class.java){MirCsv.points("(1,2) garbage")}
    }
    @Test fun remindersRespectSkipAndDstWithoutDuplicateOccurrence() {
        val z=ZoneId.of("America/Toronto");val now=ZonedDateTime.of(2026,3,8,0,0,0,0,z).toInstant().toEpochMilli()
        val rule=BreathReminder("a",2,30);val next=rule.next(now,z);assertTrue(next>now);assertTrue(rule.next(next,z)>next)
        assertEquals(LocalDate.of(2026,3,9),Instant.ofEpochMilli(rule.copy(skippedDate="2026-03-08").next(now,z)).atZone(z).toLocalDate())
    }
}
