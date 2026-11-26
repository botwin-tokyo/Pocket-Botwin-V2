package com.pocketbotwin.feature.workout

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.model.*
import java.time.*
import java.util.UUID

internal val workoutActivities=linkedMapOf("assault_bike" to "Assault bike","walking" to "Walking","running" to "Running","cycling" to "Cycling","rowing" to "Rowing","strength" to "Strength training","yoga" to "Yoga / mobility","other" to "Other activity")
@Composable internal fun TimedActivities(canStart:Boolean,onStart:(String,RoutineSnapshot,Boolean)->Unit,onManual:(Workout)->Unit) {
    var activity by rememberSaveable {mutableStateOf("assault_bike")};var manual by remember {mutableStateOf(false)}
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text("Start moving",style=MaterialTheme.typography.headlineSmall)
        Choice("Activity",workoutActivities[activity].orEmpty(),workoutActivities.values.toList()) {label->workoutActivities.entries.firstOrNull {it.value==label}?.let {activity=it.key}}
        Button(onClick={onStart(activity,RoutineSnapshot(name=workoutActivities[activity].orEmpty()),false)},enabled=canStart,modifier=Modifier.fillMaxWidth()){Text("Start ${workoutActivities[activity]?.lowercase()}")}
        TextButton(onClick={manual=true}){Text("Log a past workout")}
        Text("Track time and effort here. Ring connection is optional.",style=MaterialTheme.typography.bodySmall)
    }
    if(manual)ManualWorkoutDialog(activity,{manual=false}) {onManual(it);manual=false}
}
@Composable private fun ManualWorkoutDialog(activity:String,onClose:()->Unit,onSave:(Workout)->Unit) {
    var start by remember {mutableStateOf(LocalDateTime.now().withSecond(0).withNano(0).minusMinutes(30).toString())}
    var minutes by remember {mutableStateOf("30")};var distance by remember {mutableStateOf("")};var notes by remember {mutableStateOf("")};var error by remember {mutableStateOf("")}
    AlertDialog(onDismissRequest=onClose,title={Text("Log ${workoutActivities[activity]}")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(start,{start=it},label={Text("Local start (YYYY-MM-DDTHH:mm)")})
        OutlinedTextField(minutes,{minutes=it},label={Text("Active duration (minutes)")})
        OutlinedTextField(distance,{distance=it},label={Text("Distance (km, optional)")})
        OutlinedTextField(notes,{notes=it},label={Text("Notes")});if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
    }},confirmButton={Button(onClick={try {
        val wall=LocalDateTime.parse(start).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val duration=minutes.toDouble();require(duration.isFinite() && duration>0 && duration<=2880);val ms=(duration*60000).toLong()
        require(wall+ms<=System.currentTimeMillis()+60000){"A past workout cannot finish in the future"}
        val meters=distance.takeIf {it.isNotBlank()}?.toDouble()?.times(1000);require(meters==null || meters.isFinite() && meters>0)
        onSave(Workout(UUID.randomUUID().toString(),activity,wall,0,"manual",WorkoutState.COMPLETED,wall+ms,ms,notes,"manual_entry","workout-v2",details=WorkoutDetails(snapshot=RoutineSnapshot(name=workoutActivities[activity].orEmpty()),distanceMeters=meters,intervals=listOf(WorkoutInterval(WorkoutIntervalKind.WORK,wall,0,wall+ms,ms)))))
    }catch(e:Exception){error=e.message ?: "Check date and duration"}}){Text("Save workout")}},dismissButton={TextButton(onClick=onClose){Text("Cancel")}})
}
