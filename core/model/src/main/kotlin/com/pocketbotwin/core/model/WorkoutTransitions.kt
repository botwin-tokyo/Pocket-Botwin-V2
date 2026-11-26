package com.pocketbotwin.core.model

/** Pure reducer; the repository runs it inside the canonical database transaction. */
fun Workout.transition(command:WorkoutCommand,wall:Long,elapsed:Long,boot:String):Workout {
    if (running && bootId!=boot) return copy(state=WorkoutState.INTERRUPTED)
    val d=details ?: WorkoutDetails(intervals=listOf(WorkoutInterval(WorkoutIntervalKind.WORK,startedAt,startedElapsed)))
    if(state==WorkoutState.ACTIVE && d.restDeadline!=null && elapsed>=d.restDeadline) {
        val last=d.intervals.lastOrNull()
        if(last?.kind==WorkoutIntervalKind.REST && last.elapsedEnd==null) {
            val end=d.restDeadline;val wallEnd=last.wallStart+end-last.elapsedStart
            val normalized=d.copy(restDeadline=null,intervals=d.intervals.dropLast(1)+last.copy(elapsedEnd=end,wallEnd=wallEnd)+WorkoutInterval(WorkoutIntervalKind.WORK,wallEnd,end))
            return copy(details=normalized).transition(command,wall,elapsed,boot)
        }
    }
    fun interval(kind:WorkoutIntervalKind):WorkoutDetails = d.copy(intervals=d.intervals.map {
        if(it.elapsedEnd==null) it.copy(elapsedEnd=elapsed.coerceAtLeast(it.elapsedStart),wallEnd=wall) else it
    }+WorkoutInterval(kind,wall,elapsed))
    fun closed():WorkoutDetails=d.copy(intervals=d.intervals.map {if(it.elapsedEnd==null)it.copy(elapsedEnd=elapsed.coerceAtLeast(it.elapsedStart),wallEnd=wall) else it},restDeadline=null)
    return when(command) {
        is WorkoutCommand.Calculation -> transition(command.inputs,wall,elapsed,boot).transition(WorkoutCommand.Estimate(command.estimate),wall,elapsed,boot)
        WorkoutCommand.Recover -> if(state!=WorkoutState.INTERRUPTED)this else copy(
            state=WorkoutState.ACTIVE,bootId=boot,endedAt=null,durationMillis=null,clockChanged=true,
            details=d.copy(intervals=d.intervals.map {i->
                if(i.elapsedEnd==null)i.copy(elapsedEnd=i.elapsedStart,wallEnd=i.wallStart) else i
            }+WorkoutInterval(WorkoutIntervalKind.WORK,wall,elapsed),restDeadline=null,pausedRestMillis=null,
                routeEnabled=false,estimate=d.estimate?.copy(grossKcal=null,activeKcal=null,status="Recovered session; recalculate known intervals")))
        is WorkoutCommand.CompleteSet -> if(d.sets.any {it.id==command.value.id})this else transition(WorkoutCommand.Set(command.value),wall,elapsed,boot).transition(WorkoutCommand.Rest(command.restSeconds),wall,elapsed,boot)
        is WorkoutCommand.Draft -> {command.target.validate();copy(details=d.copy(drafts=d.drafts+(command.id to command.target)))}
        WorkoutCommand.Pause -> if(state!=WorkoutState.ACTIVE)this else copy(state=WorkoutState.PAUSED,details=interval(WorkoutIntervalKind.PAUSE).copy(pausedRestMillis=d.restDeadline?.let {(it-elapsed).coerceAtLeast(0)},restDeadline=null))
        WorkoutCommand.Resume -> if(state!=WorkoutState.PAUSED)this else copy(state=WorkoutState.ACTIVE,details=interval(if((d.pausedRestMillis ?: 0)>0)WorkoutIntervalKind.REST else WorkoutIntervalKind.WORK).copy(restDeadline=d.pausedRestMillis?.takeIf {it>0}?.let {elapsed+it},pausedRestMillis=null))
        WorkoutCommand.MarkAllSetsComplete -> {
            require(state==WorkoutState.COMPLETED) {"Finish the workout before correcting its completion"}
            val sets=d.snapshot.exercises.flatMap {entry->entry.targets.indices.map {ordinal->
                val id="${entry.instanceId}:$ordinal"
                val old=d.sets.firstOrNull {it.id==id}
                if(old!=null&&!old.skipped)old else (old ?: PerformedSet(id,entry.instanceId,ordinal,completedAt=endedAt ?: wall)).copy(skipped=false,notes="Completion confirmed by user; actual values not supplied")
            }}
            copy(details=d.copy(sets=sets))
        }
        WorkoutCommand.Finish -> if(!running)this else {
            val end=closed();val result=copy(state=WorkoutState.COMPLETED,endedAt=wall,durationMillis=end.activeMillis(elapsed),details=end,clockChanged=clockChanged || kotlin.math.abs(wall-startedAt-(elapsed-startedElapsed))>5000)
            result.copy(details=end.copy(estimate=end.estimate?.let {estimateWorkoutCalories(activity,it.copy(activeMillis=workoutModeledMillis(result,elapsed,it.includeRest),calculatedAt=wall,revision=it.revision+1))}))
        }
        WorkoutCommand.Discard -> copy(state=WorkoutState.DISCARDED,endedAt=wall,details=closed())
        is WorkoutCommand.Set -> {
            require(running || state==WorkoutState.COMPLETED)
            val set=command.value
            val entry=d.snapshot.exercises.firstOrNull {it.instanceId==set.instanceId} ?: error("Exercise no longer in this session")
            require(set.ordinal in entry.targets.indices && set.id=="${set.instanceId}:${set.ordinal}")
            SetTarget(set.reps,set.weightKg,set.durationSeconds,set.distanceMeters).validate()
            copy(details=d.copy(sets=d.sets.filterNot {it.id==set.id}+set,estimate=d.estimate?.copy(grossKcal=null,activeKcal=null,status="Inputs changed; recalculate",revision=d.estimate.revision+1)))
        }
        is WorkoutCommand.Undo -> copy(details=d.copy(sets=d.sets.filterNot {it.id==command.setId},estimate=d.estimate?.copy(grossKcal=null,activeKcal=null,status="Inputs changed; recalculate",revision=d.estimate.revision+1)))
        is WorkoutCommand.Cursor -> {require(command.index in d.snapshot.exercises.indices);copy(details=d.copy(cursor=command.index))}
        is WorkoutCommand.Rest -> {
            require(command.seconds in 0..7200)
            if(state!=WorkoutState.ACTIVE)this else copy(details=interval(if(command.seconds==0)WorkoutIntervalKind.WORK else WorkoutIntervalKind.REST).copy(restDeadline=if(command.seconds>0)elapsed+command.seconds*1000L else null))
        }
        WorkoutCommand.SkipRest -> if(state!=WorkoutState.ACTIVE || d.restDeadline==null)this else copy(details=interval(WorkoutIntervalKind.WORK).copy(restDeadline=null))
        is WorkoutCommand.ReplacePlan -> {
            require(running && command.exercises.size<=2000)
            val kept=command.exercises.map {it.instanceId}.toSet()
            require(d.sets.all {it.instanceId in kept}) {"Keep exercises with recorded sets"}
            copy(details=d.copy(snapshot=d.snapshot.copy(exercises=command.exercises),cursor=d.cursor.coerceAtMost((command.exercises.size-1).coerceAtLeast(0))))
        }
        is WorkoutCommand.Estimate -> copy(details=d.copy(estimate=command.value))
        is WorkoutCommand.ActivityInputs -> {
            listOfNotNull(command.distanceMeters,command.cadence,command.watts).forEach {require(it.isFinite() && it>=0)}
            require(command.effort==null || command.effort in 1..10)
            copy(details=d.copy(distanceMeters=command.distanceMeters,cadence=command.cadence,powerWatts=command.watts,effort=command.effort,estimate=d.estimate?.copy(grossKcal=null,activeKcal=null,status="Inputs changed; recalculate",revision=d.estimate.revision+1)))
        }
        is WorkoutCommand.Location -> if(state!=WorkoutState.ACTIVE || !d.routeEnabled)this else copy(details=d.copy(route=(d.route+command.value).takeLast(30000)))
    }
}
