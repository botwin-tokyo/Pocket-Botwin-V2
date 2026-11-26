package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

@Serializable data class WorkoutArchiveRecord(val workout:Workout,val health:WorkoutHealthContext?=null)
data class WorkoutImportResult(val added:Int,val duplicates:Int)
object WorkoutArchive {
    private val json=Json {ignoreUnknownKeys=true;encodeDefaults=true}
    const val HEADER="{\"format\":\"pocket-workouts-v2\"}\n"
    fun line(workout:Workout,health:WorkoutHealthContext?=null)=json.encodeToString(WorkoutArchiveRecord(workout,health))+"\n"
    fun parse(text:String):List<Workout> {
        require(text.length<=50_000_000){"Archive exceeds 50 MB"}
        val lines=text.lineSequence().filter {it.isNotBlank()}.iterator();require(lines.hasNext())
        val format=json.parseToJsonElement(lines.next()).jsonObject["format"]?.jsonPrimitive?.content
        require(format in listOf("pocket-workouts-v1","pocket-workouts-v2")){"Unsupported workout archive"}
        val rows=mutableListOf<Workout>()
        while(lines.hasNext()) {
            require(rows.size<10000)
            val line=lines.next();require(line.length<=10_000_000)
            val original=if(format=="pocket-workouts-v1")json.decodeFromString<Workout>(line) else json.decodeFromString<WorkoutArchiveRecord>(line).workout
            original.validateArchive()
            rows+=original.copy(state=if(original.running)WorkoutState.INTERRUPTED else original.state,details=original.details?.copy(routeEnabled=false))
        }
        require(rows.map {it.id}.distinct().size==rows.size){"Duplicate workout IDs in archive"}
        return rows
    }
    fun csvHeader()="type,workout_id,exercise_instance,set_id,start_utc,end_utc,activity,reps,weight_kg,duration_ms,distance_m,method,gross_kcal,above_rest_kcal,console_kcal,source,detail\n"
    private fun csv(values:List<Any?>)=values.joinToString(",") {value->"\""+value.toString().takeIf {value!=null}.orEmpty().replace("\"","\"\"")+"\""}+"\n"
    fun csvRows(w:Workout,health:WorkoutHealthContext?):String=buildString {
        val estimate=w.details?.estimate
        append(csv(listOf("session",w.id,null,null,w.startedAt,w.endedAt,w.activity,null,null,w.durationMillis,w.details?.distanceMeters,estimate?.method,estimate?.grossKcal,estimate?.activeKcal,estimate?.consoleKcal,w.source,w.notes)))
        w.details?.sets?.forEach {s->append(csv(listOf("set",w.id,s.instanceId,s.id,s.completedAt,null,w.activity,s.reps,s.weightKg,s.durationSeconds?.times(1000L),s.distanceMeters,null,null,null,null,"performed",if(s.skipped)"skipped" else s.notes)))}
        w.details?.intervals?.forEach {i->append(csv(listOf("interval",w.id,null,null,i.wallStart,i.wallEnd,w.activity,null,null,i.elapsedEnd?.let {i.duration(it)},null,null,null,null,null,"monotonic",i.kind)))}
        estimate?.let {append(csv(listOf("calculation_inputs",w.id,null,null,it.weightMeasuredAt,it.calculatedAt,w.activity,null,it.weightKg,it.activeMillis,it.distanceMeters,it.method,it.grossKcal,it.activeKcal,it.consoleKcal,it.intensitySource,"met=${it.met};includeRest=${it.includeRest};revision=${it.revision};weightSource=${it.weightSource}")))}
        health?.samples?.forEach {s->append(csv(listOf("bpm",w.id,null,s.id,s.start,s.end,w.activity,null,null,null,null,null,null,null,null,s.source,"${s.bpm} bpm")))}
        health?.links?.forEach {m->append(csv(listOf("health_interval",w.id,null,m.id,m.start,m.end,w.activity,null,null,null,null,null,null,null,null,m.source,"${m.kind}=${m.value} ${m.unit};${m.version}")))}
    }
}
fun Workout.validateArchive() {
    require(id.length in 1..200 && activity.length in 1..100 && notes.length<=2000 && startedAt>0 && startedElapsed>=0)
    require(durationMillis==null || durationMillis in 0..172800000)
    val d=details ?: return
    require(d.snapshot.exercises.size<=2000 && d.sets.size<=20000 && d.intervals.size<=20000 && d.route.size<=30000 && d.drafts.size<=2000)
    require(d.snapshot.exercises.map {it.instanceId}.distinct().size==d.snapshot.exercises.size)
    require(d.sets.map {it.id}.distinct().size==d.sets.size)
    d.snapshot.exercises.forEach {require(it.exercise.name.length in 1..200 && it.targets.size in 1..100);it.targets.forEach(SetTarget::validate)}
    d.sets.forEach {s->val entry=d.snapshot.exercises.firstOrNull {it.instanceId==s.instanceId};require(entry!=null && s.ordinal in entry.targets.indices && s.id=="${s.instanceId}:${s.ordinal}");SetTarget(s.reps,s.weightKg,s.durationSeconds,s.distanceMeters).validate()}
    d.route.forEach {require(validWorkoutPoint(it,it.elapsed))}
    require(d.intervals.count {it.elapsedEnd==null}<=1)
    d.intervals.forEach {require(it.elapsedEnd==null || it.elapsedEnd>=it.elapsedStart)}
}
