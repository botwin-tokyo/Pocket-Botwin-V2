package com.pocketbotwin.core.model
import java.time.LocalDate
import java.time.ZoneId

/** Clock-discontinuous records remain visible but are not assigned invented daily totals. */
fun workoutDailyMillis(workout:Workout,date:LocalDate,zone:ZoneId):Long {
    if(workout.state!=WorkoutState.COMPLETED || workout.clockChanged)return 0
    val dayStart=date.atStartOfDay(zone).toInstant().toEpochMilli();val dayEnd=date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    fun overlap(start:Long,duration:Long)=(minOf(start+duration,dayEnd)-maxOf(start,dayStart)).coerceAtLeast(0)
    val intervals=workout.details?.intervals
    return if(intervals.isNullOrEmpty() || workout.source=="manual_corrected")overlap(workout.startedAt,workout.durationMillis ?: 0)
        else intervals.filter {it.kind!=WorkoutIntervalKind.PAUSE && it.elapsedEnd!=null}.sumOf {overlap(it.wallStart,it.duration(it.elapsedEnd!!))}
}
