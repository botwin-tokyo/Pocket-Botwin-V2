package com.pocketbotwin.feature.workout

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pocketbotwin.core.contracts.WorkoutHealthSource
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.model.*
import java.time.*
import java.time.format.DateTimeFormatter

@Composable internal fun WorkoutHistory(workouts:List<Workout>,store:WorkoutLibraryStore,health:WorkoutHealthSource,elapsed:Long,boot:String,
    onCommand:(String,WorkoutCommand)->Unit,onNotes:(String,String)->Unit,onCorrect:(String,Long)->Unit,onRepeat:(Workout)->Unit,modifier:Modifier=Modifier) {
    var dateText by rememberSaveable {mutableStateOf(LocalDate.now().toString())};var range by rememberSaveable {mutableStateOf("Week")}
    var activity by rememberSaveable {mutableStateOf("")};var query by rememberSaveable {mutableStateOf("")};var selected by remember {mutableStateOf<String?>(null)}
    val date=runCatching {LocalDate.parse(dateText)}.getOrDefault(LocalDate.now());val zone=ZoneId.systemDefault()
    val first=when(range){"Day"->date;"Month"->date.withDayOfMonth(1);else->date.minusDays(6)}
    val last=if(range=="Month")first.plusMonths(1) else date.plusDays(1)
    val rows=workouts.filter {w->val from=first.atStartOfDay(zone).toInstant().toEpochMilli();val until=last.atStartOfDay(zone).toInstant().toEpochMilli();w.startedAt<until && (w.endedAt ?: System.currentTimeMillis())>=from && (activity.isBlank() || w.activity==activity) &&
        (query.isBlank() || w.details?.snapshot?.name?.contains(query,true)==true || w.details?.snapshot?.exercises?.any {it.exercise.name.contains(query,true)}==true)}
    Column(modifier,verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row {Choice("Range",range,listOf("Day","Week","Month")){if(it.isNotBlank())range=it};Choice("Activity",activity,workoutActivities.keys.toList()){activity=it}}
        OutlinedTextField(dateText,{dateText=it},label={Text("Date (YYYY-MM-DD)")},modifier=Modifier.fillMaxWidth())
        Row {TextButton(onClick={dateText=date.minusDays(if(range=="Day")1 else 7).toString()}){Text("Earlier")};TextButton(onClick={dateText=LocalDate.now().toString()}){Text("Today")};TextButton(onClick={dateText=date.plusDays(if(range=="Day")1 else 7).toString()}){Text("Later")}}
        OutlinedTextField(query,{query=it},label={Text("Filter routine or exercise")},modifier=Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if(rows.isEmpty())item {Text("No workouts in this range. Choose a different date or start a session.")}
            items(rows,key={it.id}) {w->SessionCard(w,elapsed,boot){selected=w.id}}
        }
    }
    workouts.firstOrNull {it.id==selected}?.let {w->WorkoutSummary(w,store,health,elapsed,{selected=null},{onCommand(w.id,it)},onNotes={onNotes(w.id,it)},onCorrect={onCorrect(w.id,it)},onRepeat={onRepeat(w);selected=null})}
}

@Composable internal fun WorkoutSummary(w:Workout,store:WorkoutLibraryStore,health:WorkoutHealthSource,elapsed:Long,onClose:()->Unit,onCommand:(WorkoutCommand)->Unit,onNotes:(String)->Unit,onCorrect:(Long)->Unit,onRepeat:()->Unit) {
    var notes by remember(w.id) {mutableStateOf(w.notes)};var duration by remember {mutableStateOf("")};var confirmDelete by remember {mutableStateOf(false)}
    var editing by remember {mutableStateOf<PerformedSet?>(null)}
    var confirmComplete by remember {mutableStateOf(false)}
    val d=w.details;val format=DateTimeFormatter.ofPattern("MMM d, HH:mm:ss")
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize().padding(10.dp),shape=MaterialTheme.shapes.large) {
            LazyColumn(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                item {TextButton(onClick=onClose){Text("Back to history")};Text(d?.snapshot?.name ?: w.activity.replace('_',' '),style=MaterialTheme.typography.headlineSmall)
                    val zone=runCatching {ZoneId.of(d?.zone ?: ZoneId.systemDefault().id)}.getOrDefault(ZoneId.systemDefault())
                    Text("${Instant.ofEpochMilli(w.startedAt).atZone(zone).format(format)} → ${w.endedAt?.let {Instant.ofEpochMilli(it).atZone(zone).format(format)} ?: "unfinished"} · ${zone.id}")
                    Text("${w.state.name.lowercase()} · ${workoutTime(w.durationMillis)} active + rest")
                    if(w.clockChanged)Text("Clock changed during this workout; excluded from daily allocated totals.")
                    if(w.state==WorkoutState.INTERRUPTED){Text("Recovery keeps recorded sets and confirmed intervals. Unknown time is excluded.");Button(onClick={onCommand(WorkoutCommand.Recover);onClose()}){Text("Resume interrupted workout")};OutlinedTextField(duration,{duration=it},label={Text("Confirm duration in minutes")});Button(onClick={duration.toLongOrNull()?.takeIf {it in 1..2880}?.let {onCorrect(it*60000)}}){Text("Save corrected duration")}}
                    if(d!=null&&w.state==WorkoutState.COMPLETED&&d.sets.count {!it.skipped}<d.snapshot.exercises.sumOf {it.targets.size})OutlinedButton(onClick={confirmComplete=true}){Text("Mark all sets complete")}
                    if(d!=null)Text("${d.sets.count {!it.skipped}} performed / ${d.snapshot.exercises.sumOf {it.targets.size}} planned sets · ${d.sets.count {it.skipped}} skipped")
                }
                if(d!=null) {
                    item {IntervalTimeline(d.intervals)}
                    items(d.snapshot.exercises,key={it.instanceId}) {e->ClippedPanel {
                        Text(e.exercise.name,style=MaterialTheme.typography.titleMedium)
                        e.targets.forEachIndexed {i,t->val set=d.sets.firstOrNull {it.instanceId==e.instanceId && it.ordinal==i}
                            Text("Set ${i+1} target ${t.reps?.let {"$it reps "}.orEmpty()}${t.weightKg?.let {"$it kg "}.orEmpty()}${t.durationSeconds?.let {"${it}s"}.orEmpty()}")
                            Text(set?.let {if(it.skipped)"Skipped" else "Actual ${it.reps?.let {"$it reps "}.orEmpty()}${it.weightKg?.let {"$it kg "}.orEmpty()}${it.durationSeconds?.let {"${it}s "}.orEmpty()} · ${Instant.ofEpochMilli(it.completedAt).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm:ss"))}"} ?: "Not completed")
                            if(set!=null&&set.notes.isNotBlank())Text(set.notes,style=MaterialTheme.typography.bodySmall)
                            if(set!=null)TextButton(onClick={editing=set}){Text("Correct set ${i+1}")}
                        }
                    }}
                }
                item {WorkoutCaloriePanel(w,store,elapsed,onCommand,health)}
                item {WorkoutHealthPanel(w,health)}
                item {OutlinedTextField(notes,{notes=it},label={Text("Workout notes")},modifier=Modifier.fillMaxWidth());TextButton(onClick={onNotes(notes)}){Text("Save notes")}
                    Button(onClick=onRepeat,enabled=!w.running){Text("Repeat workout")};TextButton(onClick={confirmDelete=true},enabled=!w.running){Text("Delete from history")}}
            }
        }
    }
    editing?.let {set->SetTargetEditor(SetTarget(set.reps,set.weightKg,set.durationSeconds,set.distanceMeters,notes=set.notes),{editing=null},onSave={v->onCommand(WorkoutCommand.Set(set.copy(reps=v.reps,weightKg=v.weightKg,durationSeconds=v.durationSeconds,distanceMeters=v.distanceMeters,notes=v.notes)));editing=null})}
    if(confirmComplete)AlertDialog(onDismissRequest={confirmComplete=false},title={Text("Confirm all sets completed?")},text={Text("Marks every planned set completed, including skipped sets. Recorded actual values stay unchanged; missing reps, weights and durations remain blank.")},confirmButton={Button(onClick={onCommand(WorkoutCommand.MarkAllSetsComplete);confirmComplete=false}){Text("Confirm completed")}},dismissButton={TextButton(onClick={confirmComplete=false}){Text("Cancel")}})
    if(confirmDelete)AlertDialog(onDismissRequest={confirmDelete=false},title={Text("Delete this workout?")},text={Text("This removes it from workout history and Health activity totals. The routine is kept.")},confirmButton={Button(onClick={onCommand(WorkoutCommand.Discard);confirmDelete=false;onClose()}){Text("Delete")}},dismissButton={TextButton(onClick={confirmDelete=false}){Text("Cancel")}})
}

@Composable private fun IntervalTimeline(intervals:List<WorkoutInterval>) {
    val closed=intervals.filter {it.elapsedEnd!=null};val colors=listOf(MaterialTheme.colorScheme.primary,MaterialTheme.colorScheme.tertiary,MaterialTheme.colorScheme.outline)
    val sum=closed.sumOf {it.duration(it.elapsedEnd!!)}.coerceAtLeast(1)
    Text("Work / rest / pause timeline",style=MaterialTheme.typography.titleMedium)
    Canvas(Modifier.fillMaxWidth().height(32.dp)) {var x=0f;closed.forEach {i->val width=size.width*i.duration(i.elapsedEnd!!)/sum.toFloat();drawRect(colors[i.kind.ordinal],Offset(x,0f),Size(width,size.height));x+=width}}
    WorkoutIntervalKind.entries.forEach {kind->Text("${kind.name.lowercase()}: ${workoutTime(closed.filter {it.kind==kind}.sumOf {it.duration(it.elapsedEnd!!)})}")}
    closed.forEach {i->Text("${Instant.ofEpochMilli(i.wallStart).atZone(ZoneId.systemDefault()).toLocalTime().withNano(0)} · ${i.kind.name.lowercase()} · ${workoutTime(i.duration(i.elapsedEnd!!))}",style=MaterialTheme.typography.bodySmall)}
    if(intervals.any {it.elapsedEnd==null})Text("Open interval has no confirmed ending; excluded from these totals.")
}
