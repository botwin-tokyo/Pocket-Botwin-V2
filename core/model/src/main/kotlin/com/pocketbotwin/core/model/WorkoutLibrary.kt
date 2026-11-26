package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable

@Serializable data class ExerciseDefinition(
    val id:String, val name:String, val variant:String=name, val category:String="Custom", val muscle:String="",
    val equipment:List<String> = emptyList(), val difficulty:String="", val aliases:List<String> = emptyList(),
    val instructions:List<String> = emptyList(), val fields:List<String> = listOf("repetition"),
    val images:List<String> = emptyList(), val mediaComplete:Boolean=false, val custom:Boolean=false, val fieldNote:String="",
    val videoUrl:String?=null,val mediaKind:String="instruction_step",
)
@Serializable data class SetTarget(
    val reps:Int?=null, val weightKg:Double?=null, val durationSeconds:Int?=null, val distanceMeters:Double?=null,
    val restSeconds:Int=60, val warmup:Boolean=false, val notes:String="",
)
@Serializable data class RoutineEntry(val id:String, val exerciseId:String, val targets:List<SetTarget> = listOf(SetTarget()), val group:String="",val side:String="")
@Serializable data class WorkoutRoutine(val id:String,val name:String,val notes:String="",val entries:List<RoutineEntry> = emptyList(),
    val revision:Int=1,val archived:Boolean=false,val template:Boolean=false,val rounds:Int=1)
@Serializable data class PlannedExercise(val instanceId:String,val exercise:ExerciseDefinition,val targets:List<SetTarget>,val group:String="",val side:String="")
@Serializable data class RoutineSnapshot(val id:String?=null,val revision:Int=1,val name:String="Workout",val exercises:List<PlannedExercise> = emptyList())
@Serializable data class PerformedSet(val id:String,val instanceId:String,val ordinal:Int,val reps:Int?=null,val weightKg:Double?=null,
    val durationSeconds:Int?=null,val distanceMeters:Double?=null,val completedAt:Long,val skipped:Boolean=false,val notes:String="")
@Serializable enum class WorkoutIntervalKind { WORK, REST, PAUSE }
@Serializable data class WorkoutInterval(val kind:WorkoutIntervalKind,val wallStart:Long,val elapsedStart:Long,val wallEnd:Long?=null,val elapsedEnd:Long?=null) {
    fun duration(nowElapsed:Long):Long = ((elapsedEnd ?: nowElapsed)-elapsedStart).coerceAtLeast(0)
}
@Serializable data class WorkoutEstimate(val method:String,val version:Int=1,val weightKg:Double?=null,val weightMeasuredAt:Long?=null,
    val met:Double?=null,val distanceMeters:Double?=null,val activeMillis:Long=0,val grossKcal:Double?=null,val activeKcal:Double?=null,
    val consoleKcal:Double?=null,val includeRest:Boolean=true,val calculatedAt:Long,val status:String="Missing inputs",val weightSource:String="user-confirmed",val intensitySource:String="user-entered",val revision:Int=1)
@Serializable data class WorkoutRoutePoint(val time:Long,val elapsed:Long,val latitude:Double,val longitude:Double,val accuracyMeters:Float,val altitudeMeters:Double?=null)
@Serializable data class WorkoutDetails(val snapshot:RoutineSnapshot=RoutineSnapshot(),val sets:List<PerformedSet> = emptyList(),
    val intervals:List<WorkoutInterval> = emptyList(),val cursor:Int=0,val restDeadline:Long?=null,val pausedRestMillis:Long?=null,
    val estimate:WorkoutEstimate?=null,val route:List<WorkoutRoutePoint> = emptyList(),val routeEnabled:Boolean=false,
    val distanceMeters:Double?=null,val cadence:Double?=null,val powerWatts:Double?=null,val effort:Int?=null,
    val drafts:Map<String,SetTarget> = emptyMap(),
    val zone:String=java.time.ZoneId.systemDefault().id,val schema:Int=2) {
    fun activeMillis(now:Long)=intervals.filter {it.kind!=WorkoutIntervalKind.PAUSE}.sumOf {it.duration(now)}
}

sealed interface WorkoutCommand {
    data object Pause:WorkoutCommand
    data object Resume:WorkoutCommand
    data object Recover:WorkoutCommand
    data object MarkAllSetsComplete:WorkoutCommand
    data object Finish:WorkoutCommand
    data object Discard:WorkoutCommand
    data class Set(val value:PerformedSet):WorkoutCommand
    data class CompleteSet(val value:PerformedSet,val restSeconds:Int):WorkoutCommand
    data class Draft(val id:String,val target:SetTarget):WorkoutCommand
    data class Undo(val setId:String):WorkoutCommand
    data class Cursor(val index:Int):WorkoutCommand
    data class Rest(val seconds:Int):WorkoutCommand
    data object SkipRest:WorkoutCommand
    data class ReplacePlan(val exercises:List<PlannedExercise>):WorkoutCommand
    data class Estimate(val value:WorkoutEstimate):WorkoutCommand
    data class ActivityInputs(val distanceMeters:Double?,val cadence:Double?,val watts:Double?,val effort:Int?):WorkoutCommand
    data class Calculation(val inputs:ActivityInputs,val estimate:WorkoutEstimate):WorkoutCommand
    data class Location(val value:WorkoutRoutePoint):WorkoutCommand
}

fun SetTarget.validate() {
    require(reps==null || reps in 0..10000);require(weightKg==null || weightKg.isFinite() && weightKg in 0.0..2000.0)
    require(durationSeconds==null || durationSeconds in 0..172800); require(restSeconds in 0..7200)
    require(distanceMeters==null || distanceMeters.isFinite() && distanceMeters in 0.0..1000000.0)
}
fun WorkoutRoutine.validate() {
    require(name.isNotBlank() && name.length<=200);require(entries.size in 1..200);require(rounds in 1..100)
    require(entries.map {it.id}.distinct().size==entries.size)
    entries.forEach {require(it.targets.size in 1..100);it.targets.forEach(SetTarget::validate)}
    require(entries.sumOf {it.targets.size}*rounds<=2000)
}

@Serializable data class WorkoutHeartSample(val id:String,val timestamp:Long,val bpm:Int,val source:String,val start:Long=timestamp,val end:Long=timestamp)
@Serializable data class WorkoutMetricLink(val id:String,val kind:String,val start:Long,val end:Long,val value:Double,val unit:String?,val source:String,val version:String)
@Serializable data class WorkoutHealthContext(val samples:List<WorkoutHeartSample> = emptyList(),val status:String="",val datedContext:List<String> = emptyList(),val links:List<WorkoutMetricLink> = emptyList())
