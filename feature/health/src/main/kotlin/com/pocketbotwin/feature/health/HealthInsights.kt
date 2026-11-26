package com.pocketbotwin.feature.health

import com.pocketbotwin.core.model.*
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.*

/** One best revision per identity, then non-overlapping main sleep per recorded wake date. */
fun mainSleepNights(records:List<SavedSleep>):List<SavedSleep> = records
    .groupBy {Triple(it.record.source,it.record.device,it.record.sourceId)}.values.map { versions ->
        versions.sortedWith(compareByDescending<SavedSleep> {it.record.stagedMillis}.thenByDescending {it.receivedAt}.thenBy {it.id}).first()
    }.groupBy {it.record.wakeDate}.values.map { nights ->
        nights.sortedWith(compareByDescending<SavedSleep> {it.record.spanMillis}.thenByDescending {it.record.stagedMillis}.thenBy {it.id}).first()
    }.sortedBy {it.record.end}.let { candidates ->
        val accepted=mutableListOf<SavedSleep>()
        candidates.forEach {night -> if(accepted.none {it.record.start<night.record.end && night.record.start<it.record.end})accepted.add(night)}
        accepted
    }

data class TemperatureNight(val date:LocalDate,val sleepId:String,val device:String,val algorithm:String,
    val medianC:Double,val coveredMillis:Long,val sleepMillis:Long,val inputs:List<String>,
    val baselineC:Double?=null,val baselineDates:List<LocalDate> = emptyList(),val version:String="skin-baseline-v1") {
    val deviationC:Double? get()=baselineC?.let {medianC-it}
}
private fun median(values:List<Double>):Double {
    val sorted=values.sorted();val n=sorted.size
    return if(n%2==1) sorted[n/2] else (sorted[n/2-1]+sorted[n/2])/2
}
fun temperatureNights(sleeps:List<SavedSleep>,range:HealthMetricRange):List<TemperatureNight> {
    if(range.total!=range.observations.size.toLong())return emptyList()
    val nights=mainSleepNights(sleeps.filter {it.record.source==SleepSource.DIRECT_RING}).mapNotNull {saved ->
        val sleep=saved.record
        val candidates=range.observations.distinctBy {it.identity}.filter {
            it.kind=="skin_temperature_processed" && it.qualified && it.unit=="C" && it.value.isFinite() &&
                it.start>=sleep.start && it.end<=sleep.end && it.end>it.start && it.device==sleep.device
        }
        val groups=candidates.groupBy {it.decoderVersion}
        // Never blend algorithm versions or overlapping sensor intervals into a nightly baseline.
        if(groups.size!=1)return@mapNotNull null
        val bins=groups.values.single().sortedBy {it.start}
        if(bins.zipWithNext().any {(a,b)->a.end>b.start})return@mapNotNull null
        val coverage=bins.sumOf {it.end-it.start}
        if(coverage<3600000 || bins.last().end-bins.first().start<7200000)return@mapNotNull null
        TemperatureNight(LocalDate.parse(sleep.wakeDate),saved.id,sleep.device,groups.keys.single(),median(bins.map {it.value}),coverage,sleep.spanMillis,bins.map {it.identity})
    }
    return nights.map {night ->
        val previous=nights.filter {it.date<night.date && it.date>=night.date.minusDays(28) && it.device==night.device && it.algorithm==night.algorithm}
        night.copy(baselineC=if(previous.size>=7)median(previous.map {it.medianC}) else null,baselineDates=previous.map {it.date})
    }
}

data class SleepInsight(val sleepMillis:Long,val awakeMillis:Long,val unknownMillis:Long,val awakenings:Int,val stageMillis:Map<SleepStage,Long>,val version:String="sleep-insights-v1")
fun sleepInsight(record:SleepRecord):SleepInsight {
    record.validate()
    val totals=record.stages.groupBy {it.stage}.mapValues {(_,bins)->bins.sumOf {it.end-it.start}}
    val knownSleep=listOf(SleepStage.LIGHT,SleepStage.DEEP,SleepStage.REM).sumOf {totals[it] ?: 0}
    val awake=totals[SleepStage.AWAKE] ?: 0
    // Merge contiguous awake bins before counting; unknown gaps break observed awakenings.
    val runs=mutableListOf<SleepStageInterval>()
    record.stages.forEach {bin ->
        val last=runs.lastOrNull()
        if(last!=null && last.stage==bin.stage && last.end==bin.start)runs[runs.lastIndex]=last.copy(end=bin.end)
        else runs.add(bin)
    }
    val asleep=setOf(SleepStage.LIGHT,SleepStage.DEEP,SleepStage.REM)
    val awakenings=runs.indices.count {i ->
        val bin=runs[i];val before=runs.getOrNull(i-1);val after=runs.getOrNull(i+1)
        bin.stage==SleepStage.AWAKE && bin.end-bin.start>=60000 && before?.stage in asleep && after?.stage in asleep &&
            before?.end==bin.start && after?.start==bin.end
    }
    return SleepInsight(knownSleep,awake,(record.spanMillis-knownSleep-awake).coerceAtLeast(0),awakenings,totals)
}

/** Mean absolute circular deviation in minutes, not an invented health score. */
fun clockConsistencyMinutes(records:List<SavedSleep>,wake:Boolean):Double? {
    if(records.size<2)return null
    val minutes=records.map {s ->
        val clock=Instant.ofEpochMilli(if(wake)s.record.end else s.record.start).atOffset(ZoneOffset.ofTotalSeconds(s.record.offsetSeconds)).toLocalTime()
        clock.hour*60.0+clock.minute+clock.second/60.0
    }
    val x=minutes.sumOf {cos(it/1440*2*PI)}
    val y=minutes.sumOf {sin(it/1440*2*PI)}
    if(hypot(x,y)<1e-8)return null
    val mean=((atan2(y,x)/(2*PI)*1440)+1440)%1440
    return minutes.map {abs(((it-mean+2160)%1440)-720)}.average()
}

fun coveredMillis(rows:List<HealthMetricObservation>,start:Long,end:Long):Long {
    val intervals=rows.map {maxOf(it.start,start) to minOf(it.end,end)}.filter {it.second>it.first}.sortedBy {it.first}
    var edge=start;var total=0L
    intervals.forEach {(a,b)->if(b>edge){total+=b-maxOf(a,edge);edge=b}}
    return total
}
