package com.pocketbotwin.feature.health

import com.pocketbotwin.core.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.*

class HealthInsightsTest {
    private fun fixture(count:Int):Pair<List<SavedSleep>,HealthMetricRange> {
        val sleeps=(0 until count).map {day ->
            val start=Instant.parse("2026-01-01T21:00:00Z").toEpochMilli()+day*86400000L
            SavedSleep("sleep$day",SleepRecord(SleepSource.DIRECT_RING,"source$day","ring",start,start+7*3600000,0),start,"direct")
        }
        val rows=sleeps.flatMapIndexed {day,s -> (0..120).map {minute ->
            val start=s.record.start+minute*60000
            HealthMetricObservation("$day/$minute","skin_temperature_processed",30.0+day,"C",start,start+59000,0,"ring","source$day","native_minute_filtered",true,"experimental","algo","a".repeat(64))
        } }
        return sleeps to HealthMetricRange(rows,rows.size.toLong())
    }
    @Test fun chronologicalBaselineExcludesCurrentAndFuture() {
        val (sleep,range)=fixture(10)
        val nights=temperatureNights(sleep,range)
        assertNull(nights[6].baselineC)
        assertEquals(33.0,nights[7].baselineC!!,0.001)
        assertEquals(4.0,nights[7].deviationC!!,0.001)
        assertEquals(nights[7],temperatureNights(sleep.take(8),range)[7])
    }
    @Test fun incompleteOverlapAndMixedAlgorithmsAreRejected() {
        val (sleep,range)=fixture(1)
        assertTrue(temperatureNights(sleep,range.copy(total=range.total+1)).isEmpty())
        val extra=range.observations.first().copy(identity="overlap")
        assertTrue(temperatureNights(sleep,HealthMetricRange(range.observations+extra,range.total+1)).isEmpty())
        assertTrue(temperatureNights(sleep,range.copy(observations=range.observations.mapIndexed {i,m->if(i==0)m.copy(decoderVersion="other") else m})).isEmpty())
    }
    @Test fun deletingPastNightRebuildsBaselineWithoutResurrection() {
        val (sleep,range)=fixture(8)
        assertNotNull(temperatureNights(sleep,range).last().baselineC)
        assertNull(temperatureNights(sleep.drop(1),range).last().baselineC)
    }
    @Test fun awakeningsRequireContiguousSleepOnBothSides() {
        val start=100000L
        val stages=listOf(SleepStage.LIGHT,SleepStage.AWAKE,SleepStage.AWAKE,SleepStage.DEEP,SleepStage.UNKNOWN,SleepStage.AWAKE,SleepStage.AWAKE,SleepStage.REM)
            .mapIndexed {i,stage->SleepStageInterval(start+i*30000,start+(i+1)*30000,stage)}
        val result=sleepInsight(SleepRecord(SleepSource.DIRECT_RING,"s","ring",start,start+300000,0,stages=stages,stageAlgorithm="test"))
        assertEquals(1,result.awakenings)
        assertEquals(90000L,result.sleepMillis)
        assertEquals(90000L,result.unknownMillis)
    }
    @Test fun clockVariationWrapsAcrossMidnight() {
        val start=Instant.parse("2026-01-01T23:50:00Z").toEpochMilli()
        val records=listOf(start,start+86400000+20*60000).mapIndexed {i,t->SavedSleep("$i",SleepRecord(SleepSource.DIRECT_RING,"$i","ring",t,t+7*3600000,0),t,"test")}
        assertEquals(10.0,clockConsistencyMinutes(records,false)!!,0.01)
    }
}
