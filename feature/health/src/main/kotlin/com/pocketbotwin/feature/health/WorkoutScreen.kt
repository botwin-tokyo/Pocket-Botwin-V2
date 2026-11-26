package com.pocketbotwin.feature.health

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.contracts.HealthRepository
import com.pocketbotwin.core.model.*
import java.time.*
import java.time.format.DateTimeFormatter

fun workoutDuration(ms:Long):String {
    val seconds=ms.coerceAtLeast(0)/1000
    return "%02d:%02d:%02d".format(seconds/3600,seconds/60%60,seconds%60)
}

@Composable
fun WorkoutScreen(workouts:List<Workout>,elapsed:Long,boot:String,health:HealthRepository,
    onStart:()->Unit,onStop:(String)->Unit,onDelete:(String)->Unit,onNotes:(String,String)->Unit,
    onCorrect:(String,Long)->Unit,onExport:()->Unit,onHistory:()->Unit,notice:String,steps:(@Composable ()->Unit)?=null) {
    val active=workouts.firstOrNull {it.state==WorkoutState.ACTIVE}
    val zone=ZoneId.systemDefault()
    val today=LocalDate.now(zone)
    val completed=workouts.filter {it.state==WorkoutState.COMPLETED}
    val days=(6 downTo 0).map { today.minusDays(it.toLong()) }
    val totals=days.map { day -> completed.filter {Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate()==day}.sumOf {it.durationMillis ?: 0} }
    var selected by remember {mutableStateOf<Workout?>(null)}
    var deleting by remember {mutableStateOf<Workout?>(null)}
    LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(14.dp),contentPadding=PaddingValues(vertical=12.dp)) {
        if(steps!=null)item("phone-steps") {steps()}
        item {
            HealthMetricPanel("01 / Daily motion","ACTIVITY","Your movement, recorded on your terms.") {
                val accent=MaterialTheme.colorScheme.primary
                val track=MaterialTheme.colorScheme.surfaceVariant
                val minutes=totals.last()/60000
                Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("$minutes",style=MaterialTheme.typography.displayLarge)
                        Text("recorded workout minutes today",style=MaterialTheme.typography.bodySmall)
                    }
                    Box(Modifier.size(128.dp),contentAlignment=androidx.compose.ui.Alignment.Center) {
                    Canvas(Modifier.fillMaxSize().semantics {contentDescription="$minutes recorded minutes; display goal 30 minutes"}) {
                        val inset=12.dp.toPx();val diameter=size.width-2*inset
                        drawArc(track,-90f,360f,false,Offset(inset,inset),Size(diameter,diameter),style=Stroke(12.dp.toPx()))
                        drawArc(accent,-90f,360f*(minutes/30f).coerceIn(0f,1f),false,Offset(inset,inset),Size(diameter,diameter),style=Stroke(12.dp.toPx(),cap=StrokeCap.Round))
                    }
                    Text("${(minutes*100/30).coerceAtMost(100)}%",style=MaterialTheme.typography.headlineMedium,color=accent)
                    }
                }
                Text("30 min display goal · completed workouts only",style=MaterialTheme.typography.labelSmall)
            }
        }
        item {
            HealthMetricPanel("Assault bike",active?.elapsed(elapsed,boot)?.let(::workoutDuration) ?: "READY TO RIDE",
                if(active!=null) "Timer continues with your screen off." else "Start your timer when you get on the bike.") {
                if(active==null) Button(onClick=onStart,modifier=Modifier.fillMaxWidth()) {Text("Start assault bike")}
                else Button(onClick={onStop(active.id)},modifier=Modifier.fillMaxWidth()) {Text("Stop and save ride")}
                Text("Uses available heart-rate samples. Bike distance, power and calories are not measured.",style=MaterialTheme.typography.bodySmall)
                if(notice.isNotBlank()) Text(notice,style=MaterialTheme.typography.bodySmall)
            }
        }
        item {
            HealthMetricPanel("Workouts this week",workoutDuration(totals.sum()),"Recorded time · last seven days") {
                val color=MaterialTheme.colorScheme.primary
                Canvas(Modifier.fillMaxWidth().height(90.dp).semantics {contentDescription=days.zip(totals).joinToString {"${it.first}: ${it.second/60000} minutes"}}) {
                    val maximum=(totals.maxOrNull() ?: 0).coerceAtLeast(1)
                    totals.forEachIndexed {i,value ->
                        val height=size.height*value.toFloat()/maximum
                        drawRoundRect(color,Offset(size.width*(i+.15f)/7,size.height-height),Size(size.width*.7f/7,height),androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceAround) { days.forEach {Text(it.dayOfWeek.name.take(1),style=MaterialTheme.typography.labelSmall)} }
                TextButton(onClick=onExport) {Text("Export workouts")}
            }
        }
        item { ClippedPanel(Modifier.fillMaxWidth()) {
            Text("WALK / RUN",style=MaterialTheme.typography.titleLarge)
            Text("Automatic session detection is awaiting ring qualification. Recorded step intervals are available separately.",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick=onHistory) {Text("View recorded steps")}
        } }
        items(workouts.filter {it.state!=WorkoutState.ACTIVE},key={it.id}) {workout ->
            ClippedPanel(Modifier.fillMaxWidth(),onClick={selected=workout}) {
                Text("ASSAULT BIKE",style=MaterialTheme.typography.titleMedium)
                Text(workout.durationMillis?.let(::workoutDuration) ?: "End time unknown",style=MaterialTheme.typography.headlineMedium)
                Text(Instant.ofEpochMilli(workout.startedAt).atZone(zone).format(DateTimeFormatter.ofPattern("MMM d · HH:mm"))+" · "+workout.state.name.lowercase())
                Text("View session",color=MaterialTheme.colorScheme.primary)
            }
        }
    }
    selected?.let {workout ->
        var notes by remember(workout.id) {mutableStateOf(workout.notes)}
        var correction by remember(workout.id) {mutableStateOf("")}
        val end=workout.endedAt ?: workout.startedAt+1
        val readings by remember(workout.id,end) {health.observeDay(workout.startedAt,end.coerceAtLeast(workout.startedAt+1),1000)}.collectAsState(HealthDay())
        AlertDialog(onDismissRequest={selected=null},title={Text("Assault bike session")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(if(workout.clockChanged) "Phone clock changed during this ride. Duration uses the stopwatch; BPM association is withheld."
                else "${readings.summary.count} recorded BPM samples · gaps are unknown")
            if(!workout.clockChanged) readings.samples.take(6).forEach {Text("${Instant.ofEpochMilli(it.receivedAt).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))} · ${it.bpm} bpm · ${it.source.name.lowercase()}",style=MaterialTheme.typography.bodySmall)}
            if(workout.state==WorkoutState.INTERRUPTED) {
                Text("Phone restarted. Enter the actual ride duration to finish this record.")
                OutlinedTextField(correction,{correction=it},label={Text("Duration in minutes")},singleLine=true)
            }
            OutlinedTextField(notes,{notes=it.take(2000)},label={Text("Notes")})
            TextButton(onClick={deleting=workout;selected=null}) {Text("Delete session")}
        }},confirmButton={TextButton(onClick={
            onNotes(workout.id,notes)
            if(workout.state==WorkoutState.INTERRUPTED) correction.toLongOrNull()?.takeIf {it in 1..2880}?.let {onCorrect(workout.id,it*60000)}
            selected=null
        },enabled=workout.state!=WorkoutState.INTERRUPTED || correction.toLongOrNull() in 1L..2880L) {Text("Save")}},dismissButton={TextButton(onClick={selected=null}) {Text("Close")}})
    }
    deleting?.let {workout -> AlertDialog(onDismissRequest={deleting=null},title={Text("Delete this workout?")},text={Text("The session and notes will be removed. Original heart-rate readings remain in Vitals.")},confirmButton={TextButton(onClick={onDelete(workout.id);deleting=null}) {Text("Delete")}},dismissButton={TextButton(onClick={deleting=null}) {Text("Cancel")}}) }
}
