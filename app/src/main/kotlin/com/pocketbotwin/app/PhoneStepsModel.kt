package com.pocketbotwin.app

import kotlinx.serialization.Serializable
import java.time.*

@Serializable data class StepInterval(val start:Long,val end:Long,val count:Long)
@Serializable data class PhoneStepDay(
    val session:String,val date:String,val zone:String,val coverageStart:Long,val coverageEnd:Long,
    val intervals:List<StepInterval>,val updatedAt:Long,
) { val total:Long get()=intervals.sumOf {it.count} }
@Serializable data class PhoneStepSettings(
    val enabled:Boolean=false,val session:String="",val startedAt:Long=0,
    val zone:String=ZoneId.systemDefault().id,val goal:Int=8000,val stoppedAt:Long=0,
    val subscribed:Boolean=false,val stopPending:Boolean=false,
)
data class PhoneStepsState(
    val settings:PhoneStepSettings=PhoneStepSettings(),val days:List<PhoneStepDay> = emptyList(),
    val busy:Boolean=false,val message:String="Enable phone steps to start recording.",val lastSync:Long=0,
)

/** Reject malformed/mixed records before replacing any previously saved day. */
fun validateStepDay(day:PhoneStepDay) {
    require(day.session.isNotBlank())
    val date=LocalDate.parse(day.date);val zone=ZoneId.of(day.zone)
    val start=date.atStartOfDay(zone).toInstant().toEpochMilli()
    val end=date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    require(day.coverageStart>=start && day.coverageEnd<=end && day.coverageStart<day.coverageEnd)
    require(day.coverageEnd<=day.updatedAt)
    val ordered=day.intervals.sortedBy {it.start}
    require(ordered.all {it.count>=0 && it.start>=day.coverageStart && it.end<=day.coverageEnd && it.start<it.end})
    require(ordered.zipWithNext().all {(a,b)->a.end<=b.start})
    ordered.fold(0L) {sum,it->Math.addExact(sum,it.count)}
}

/** Only combine distinct, non-overlapping recording sessions, never phone and ring. */
fun phoneStepTotal(days:List<PhoneStepDay>):Long? {
    if(days.isEmpty())return null
    if(days.map {it.date to it.zone}.distinct().size!=1)return null
    if(days.map {it.session}.distinct().size!=days.size)return null
    val sorted=days.sortedBy {it.coverageStart}
    if(sorted.zipWithNext().any {(a,b)->a.coverageEnd>b.coverageStart})return null
    return sorted.sumOf {it.total}
}
