package com.pocketbotwin.core.model

fun workoutHeartSamples(start:Long,end:Long,attempts:List<HealthAttempt>,events:List<HealthEvent>,metrics:List<HealthMetricObservation>):List<WorkoutHeartSample> {
    val readings=events.associateBy {it.id}
    val live=attempts.filter {it.outcome==HealthAttemptOutcome.SUCCESS && it.startedAt!=null && it.completedAt!=null && it.startedAt>=start && it.completedAt<=end}.mapNotNull {a->
        readings[a.readingId]?.takeIf {it.rawFlag==1 && it.source==HeartRateSource.INDEPENDENT_RING && it.protocolSession==a.protocolSession && it.bpm in 1..254}?.let {
            WorkoutHeartSample(it.id,a.completedAt!!,it.bpm!!,"Owned request; signal quality unverified",a.startedAt!!,a.completedAt)
        }
    }
    val history=metrics.filter {it.qualified && it.start>=start && it.end<=end && it.kind=="heart_rate" && it.unit=="bpm" && it.value in 1.0..254.0 && live.none {p->p.start<=it.end && p.end>=it.start}}.map {
        WorkoutHeartSample(it.identity,it.end,it.value.toInt(),"Ring history interval; ${it.statistic}",it.start,it.end)
    }
    return (live+history).distinctBy {it.id}.sortedBy {it.timestamp}
}
