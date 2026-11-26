package com.pocketbotwin.core.model

fun workoutModeledMillis(workout:Workout,elapsed:Long,includeRest:Boolean):Long {
    val d=workout.details ?: return workout.durationMillis ?: 0
    return d.intervals.sumOf {interval->when {
        interval.kind==WorkoutIntervalKind.PAUSE->0
        includeRest || interval.kind==WorkoutIntervalKind.WORK->if(workout.state==WorkoutState.INTERRUPTED && interval.elapsedEnd==null)0 else interval.duration(elapsed)
        interval.elapsedEnd==null && d.restDeadline!=null && workout.running->(elapsed-d.restDeadline).coerceAtLeast(0)
        else->0
    }}
}
fun estimateWorkoutCalories(activity:String,input:WorkoutEstimate):WorkoutEstimate {
    fun missing(reason:String)=input.copy(grossKcal=null,activeKcal=null,status=reason)
    if(input.method=="console")return if(input.consoleKcal?.let {it.isFinite() && it>=0}==true)input.copy(grossKcal=null,activeKcal=null,status="Manually entered console reading") else missing("Enter console calories")
    val weight=input.weightKg ?: return missing("Confirm body weight and measurement date")
    if(!weight.isFinite() || weight<=0 || input.weightMeasuredAt==null)return missing("Body weight must be positive and dated")
    if(input.activeMillis<=0)return missing("No qualifying workout duration yet")
    val minutes=input.activeMillis/60000.0
    return when(input.method) {
        "met" -> {
            val met=input.met ?: return missing("Choose a documented intensity or enter MET")
            if(!met.isFinite() || met<1 || met>30)return missing("MET must be between 1 and 30")
            input.copy(grossKcal=met*3.5*weight*minutes/200,activeKcal=(met-1)*3.5*weight*minutes/200,status="Estimated · gross includes resting energy")
        }
        "running-argus" -> {
            val meters=input.distanceMeters
            if(activity!="running")return missing("Running formula only applies to running")
            if(meters==null || !meters.isFinite() || meters<=0)return missing("Enter or record running distance")
            input.copy(grossKcal=(0.95*weight+0.84)*(meters/1000)*1.07,activeKcal=null,status="Argus-compatible distance estimate; energy kind not established")
        }
        else -> missing("Select a supported calculation method")
    }
}
