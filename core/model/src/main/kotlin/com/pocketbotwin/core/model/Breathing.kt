package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable
import java.time.*

@Serializable data class BreathPoint(val x:Double,val y:Double)
@Serializable data class BreathTrial(val id:String,val at:Long,val metrics:Map<String,Double> = emptyMap(),val flowVolume:List<BreathPoint> = emptyList(),val volumeTime:List<BreathPoint> = emptyList(),val quality:String="Not evaluated",val complete:Boolean=true,val warnings:List<String> = emptyList(),val rawPackets:List<String> = emptyList(),val notes:String="")
@Serializable data class BreathContextRevision(val at:Long,val notes:String,val tags:List<String> = emptyList(),val trialId:String?=null,val title:String?=null)
@Serializable data class BreathSession(val id:String,val at:Long,val zone:String=ZoneId.systemDefault().id,val title:String="Breathing test",val source:String="MANUAL",val device:String="",val firmware:String="",val trials:List<BreathTrial> = emptyList(),val notes:String="",val tags:List<String> = emptyList(),val status:String="SAVED",val fingerprint:String?=null,val updatedAt:Long=at,val schema:Int=1,val contextHistory:List<BreathContextRevision> = emptyList()) {
    fun validate() {
        require(id.isNotBlank()&&title.isNotBlank()&&title.length<=200&&notes.length<=20000&&trials.size<=100)
        require(at>0&&status in setOf("SAVED","INTERRUPTED","DRAFT"));ZoneId.of(zone)
        require(trials.map {it.id}.distinct().size==trials.size)
        require(contextHistory.size<=50)
        trials.forEach {t->require(t.notes.length<=20000);require(t.metrics.values.all {it.isFinite()});require(t.flowVolume.size<=100000&&t.volumeTime.size<=100000);require((t.flowVolume+t.volumeTime).all {it.x.isFinite()&&it.y.isFinite()});require(t.rawPackets.size<=100000)}
    }
}
@Serializable data class BreathNote(val id:String,val at:Long,val text:String,val tags:List<String> = emptyList(),val sessionIds:List<String> = emptyList(),val updatedAt:Long=at)
@Serializable data class BreathReminder(val id:String,val hour:Int,val minute:Int,val weekdays:Set<Int> =(1..7).toSet(),val enabled:Boolean=true,val snoozeMinutes:Int=15,val skipAfterTest:Boolean=true,val skippedDate:String?=null) {
    fun next(after:Long,zone:ZoneId):Long {
        require(hour in 0..23&&minute in 0..59&&weekdays.isNotEmpty()&&weekdays.all {it in 1..7}&&snoozeMinutes in 1..120)
        val today=Instant.ofEpochMilli(after).atZone(zone).toLocalDate()
        return (0..8).map {today.plusDays(it.toLong())}.filter {it.dayOfWeek.value in weekdays&&it.toString()!=skippedDate}.map {it.atTime(hour,minute).atZone(zone).toInstant().toEpochMilli()}.first {it>after}
    }
}
data class BreathSummary(val id:String,val at:Long,val title:String,val source:String,val status:String,val metrics:Map<String,Double>,val tags:List<String>,val trialCount:Int,val context:String="")
data class BreathImport(val sessions:List<BreathSession>,val warnings:List<String>)
val breathUnits=linkedMapOf("fvc" to "L","fev1" to "L","fev1_fvc" to "%","pef" to "L/min","fev6" to "L","fef2575" to "L/s")
fun breathLabel(key:String)=when(key){"fev1_fvc"->"FEV1/FVC";"fef2575"->"FEF25-75";else->key.uppercase()}
fun breathingHistory(rows:List<BreathSummary>,today:LocalDate,zone:ZoneId,source:String?=null):List<BreathSummary> {
    val start=today.minusDays(29).atStartOfDay(zone).toInstant().toEpochMilli()
    val end=today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    return rows.filter {it.status=="SAVED"&&it.at in start until end&&(source==null||it.source==source)}.distinctBy {it.id}.sortedBy {it.at}
}
fun BreathSession.summary():BreathSummary {
    // A real trial is the summary source; never synthesize a curve from per-parameter maxima.
    val selected=trials.filter {it.complete}.maxByOrNull {(it.metrics["fvc"]?:0.0)+(it.metrics["fev1"]?:0.0)}?:trials.firstOrNull()
    return BreathSummary(id,at,title,source,status,selected?.metrics.orEmpty(),tags,trials.size,notes)
}

