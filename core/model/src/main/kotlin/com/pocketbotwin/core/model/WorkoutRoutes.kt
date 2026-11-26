package com.pocketbotwin.core.model

import kotlin.math.*

data class WorkoutRouteSummary(val meters:Double,val movingMillis:Long,val segments:List<Pair<WorkoutRoutePoint,WorkoutRoutePoint>>,val rejectedSegments:Int) {
    val paceMinutesPerKm:Double? get()=if(meters>0 && movingMillis>0)movingMillis/60000.0/(meters/1000) else null
}
fun validWorkoutPoint(p:WorkoutRoutePoint,nowElapsed:Long):Boolean = p.latitude.isFinite() && p.longitude.isFinite() &&
    p.latitude in -90.0..90.0 && p.longitude in -180.0..180.0 && p.accuracyMeters.isFinite() && p.accuracyMeters in 0f..30f && nowElapsed-p.elapsed in 0..30000
fun workoutDistance(a:WorkoutRoutePoint,b:WorkoutRoutePoint):Double {
    val lat=Math.toRadians(b.latitude-a.latitude);val lon=Math.toRadians(b.longitude-a.longitude)
    val h=sin(lat/2).pow(2)+cos(Math.toRadians(a.latitude))*cos(Math.toRadians(b.latitude))*sin(lon/2).pow(2)
    return 6371000*2*asin(sqrt(h.coerceIn(0.0,1.0)))
}
fun summarizeWorkoutRoute(points:List<WorkoutRoutePoint>,intervals:List<WorkoutInterval>,activity:String):WorkoutRouteSummary {
    var distance=0.0;var moving=0L;var rejected=0
    val segments=buildList {
        points.zipWithNext().forEach {(a,b)->
            val dt=b.elapsed-a.elapsed;val meters=workoutDistance(a,b)
            val paused=intervals.any {it.kind==WorkoutIntervalKind.PAUSE && it.elapsedStart<b.elapsed && (it.elapsedEnd ?: Long.MAX_VALUE)>a.elapsed}
            if(dt !in 1000..30000 || paused || meters/dt*1000>(if(activity=="cycling")35 else 12) || !meters.isFinite())rejected++
            else if(meters>max(3.0,(a.accuracyMeters+b.accuracyMeters)/2.0)) {distance+=meters;moving+=dt;add(a to b)}
        }
    }
    return WorkoutRouteSummary(distance,moving,segments,rejected)
}
