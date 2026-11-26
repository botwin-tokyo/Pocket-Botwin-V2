package com.pocketbotwin.feature.health

import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test

class RingActivitySummaryTest {
    private fun row(id:String,start:Long,end:Long,count:Double)=HealthMetricObservation(id,"steps",count,"count",start,end,0,"fixture",null,
        "record_count",true,"Synthetic fixture","fixture-v1","a".repeat(64),mapOf("history_feature" to 7L))
    @Test fun crossMidnightAndOverlappingComponentsAreExcludedWithoutSplitting() {
        val rows=listOf(row("cross",900,1100,33.0),row("a",1200,1300,10.0),row("b",1400,1600,20.0),row("c",1500,1550,30.0),row("d",1700,1800,5.0))
        val result=ringActivitySummary(HealthMetricRange(rows,5),1000,2000)
        assertEquals(15L,result.steps);assertEquals(2,result.intervals);assertEquals(3,result.excluded)
    }
    @Test fun incompletePageAndMultipleDevicesNeverProduceTotals() {
        val row=row("a",1200,1300,10.0)
        assertNull(ringActivitySummary(HealthMetricRange(listOf(row),2),1000,2000).steps)
        assertNull(ringActivitySummary(HealthMetricRange(listOf(row,row.copy(identity="b",device="other")),2),1000,2000).steps)
    }
}
