package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.core.contracts.WorkoutHealthSource
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId

internal class WorkoutHealthAdapter(private val context:Context,private val root:AppCompositionRoot):WorkoutHealthSource {
    override suspend fun latestBodyWeight(before:Long):BodyMeasurement? = root.bodyComposition.snapshot().selectedMeasurements
        .filter {it.observation.source==BodySource.DIRECT_SCALE&&it.observation.stable&&it.observation.at<=before}
        .maxByOrNull {it.observation.at}
    override suspend fun context(start:Long,end:Long):WorkoutHealthContext {
        if(end<=start)return WorkoutHealthContext(status="Workout has no observation window")
        val attempts=root.health.observeAttempts((start-180000).coerceAtLeast(1),end+180000).first().filter {
            it.outcome==HealthAttemptOutcome.SUCCESS && it.startedAt!=null && it.completedAt!=null && it.startedAt!!>=start && it.completedAt!!<=end
        }
        val readings=root.health.workoutReadings(attempts.mapNotNull {it.readingId}).associateBy {it.id}
        val metrics=root.health.metrics.observeMetrics(start,end,10000).first()
        val qualified=metrics.observations.filter {it.qualified && it.start>=start && it.end<=end}
        val samples=workoutHeartSamples(start,end,attempts,readings.values.toList(),qualified)
        val links=qualified.map {WorkoutMetricLink(it.identity,it.kind,it.start,it.end,it.value,it.unit,it.device,it.decoderVersion)}.toMutableList()
        val notes=mutableListOf("Only complete observation intervals inside the workout are included. Signal quality remains unverified.")
        val steps=root.phoneSteps.state.value.days.flatMap {day->day.intervals.filter {it.start>=start && it.end<=end}.map {day.session to it}}.distinctBy {(session,i)->"$session:${i.start}:${i.end}"}.sortedBy {it.second.start}
        if(steps.isNotEmpty() && steps.zipWithNext().none {(a,b)->a.second.end>b.second.start}) {
            steps.forEach {(session,i)->links+=WorkoutMetricLink("phone:$session:${i.start}","phone_steps",i.start,i.end,i.count.toDouble(),"steps","phone","phone-steps-v1")}
            notes+="Phone steps in fully contained intervals: ${steps.sumOf {it.second.count}}. Partial boundary intervals excluded; not added to ring steps."
        }
        val prior=root.health.sleep.observeSleepRange((start-48*3600000L).coerceAtLeast(1),start+1).first().filter {it.record.end<=start}.maxByOrNull {it.record.end}
        prior?.let {saved->val s=saved.record;notes+="Prior sleep · wake ${s.wakeDate} · ${s.sleepMillis?.div(60000)?.let {"$it minutes asleep"} ?: "duration unqualified"} · ${s.source}${if(!s.complete)" · incomplete" else ""}"}
        if(metrics.total>metrics.observations.size)notes+="Metric result limit reached; displayed context is partial."
        val ring=root.ringObserver.state.value
        val status="${ring.status} · battery ${ring.battery?.let {"$it%"} ?: "unknown"} · wear ${ring.worn?.let {if(it)"on body" else "off body"} ?: "unknown"} · status ${ring.statusAt?.let {Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalTime().withNano(0)} ?: "time unknown"}"
        return WorkoutHealthContext(samples,status,notes,links)
    }
    override suspend fun measure() {
        check(root.healthSchedule.state.value.owned && root.healthSchedule.state.value.run?.state==HealthRunState.ACTIVE){"Enable the daily ring collector in Health first"}
        check(!root.healthSchedule.state.value.working && root.ringObserver.requests.owner.value==null){"Ring is busy; wait for the current request"}
        root.healthSchedule.measureOnce()
    }
    override suspend fun reconnect() {
        check(root.ringObserver.requests.owner.value==null){"Ring history or measurement is busy"}
        if(root.healthSchedule.state.value.owned)root.healthSchedule.reconnect()
        else {check(RingCollectionIntent(context).enabled){"Enable ring collection in Health first"};RingObserverService.restoreIfRequested(context)}
    }
}
