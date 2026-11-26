package com.pocketbotwin.feature.workout

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import java.time.*
import kotlinx.coroutines.launch
import java.util.UUID

@Composable fun WorkoutHub(store:WorkoutLibraryStore,workouts:List<Workout>,elapsed:Long,boot:String,notice:String,
    health:com.pocketbotwin.core.contracts.WorkoutHealthSource,onExport:(Boolean)->Unit,onImport:()->Unit,onStart:(String,RoutineSnapshot,Boolean)->Unit,onManual:(Workout)->Unit,onNotes:(String,String)->Unit,onCorrect:(String,Long)->Unit,onCommand:(String,WorkoutCommand)->Unit) {
    val scope=rememberCoroutineScope()
    var addIds by remember {mutableStateOf<List<String>?>(null)}
    var selected by rememberSaveable {mutableStateOf(listOf<String>())}
    var localNotice by remember {mutableStateOf("")}
    var tab by rememberSaveable {mutableStateOf("Today")}
    var day by remember {mutableStateOf(LocalDate.now())}
    CurrentDayEffect {day=it}
    val catalog by store.exercises.collectAsState()
    val routines by store.routines.collectAsState()
    val active=workouts.firstOrNull {it.running}
    var seenActive by remember {mutableStateOf(false)}
    LaunchedEffect(active?.id) {if(active!=null)seenActive=true else if(seenActive && tab=="Active")tab="History"}
    Column(Modifier.fillMaxSize().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        SectionHeader("Workout",day.toString(),compact=true)
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            listOf("Today","Library","Routines","History","Progress").forEach {name->FilterChip(selected=tab==name,onClick={tab=name},label={Text(name)})}
        }
        if(notice.isNotBlank())Text(notice,color=MaterialTheme.colorScheme.error)
        if(active!=null) ClippedPanel(Modifier.fillMaxWidth(),onClick={tab="Active"}) {
            Text(active.details?.snapshot?.name ?: "Assault bike",style=MaterialTheme.typography.titleMedium)
            Text("${workoutTime(active.elapsed(elapsed,boot))} · ${active.state.name.lowercase()} · Open workout")
            Button(
                onClick={onCommand(active.id,if(active.state==WorkoutState.PAUSED)WorkoutCommand.Resume else WorkoutCommand.Pause)},
                modifier=Modifier.fillMaxWidth(),
            ) {Text(if(active.state==WorkoutState.PAUSED)"Resume timer" else "Pause timer")}
            if(active.state==WorkoutState.PAUSED)Text("Break time is excluded from your workout.",style=MaterialTheme.typography.bodySmall)
        }
        if(localNotice.isNotBlank())Text(localNotice)
        if(tab=="Library") ExerciseLibraryScreen(store,workouts,selected,{selected=it},onRoutine={ids->addIds=ids},onStart={e->onStart("strength",RoutineSnapshot(name=e.name,exercises=listOf(PlannedExercise(UUID.randomUUID().toString(),e,listOf(SetTarget())))),false);tab="Active"},modifier=Modifier.weight(1f))
        else if(tab=="Routines") RoutinesScreen(store,active==null,onStart={r->runCatching {store.snapshot(r)}.onSuccess {onStart("strength",it,false);tab="Active"}.onFailure {localNotice=it.message.orEmpty()}},onLibrary={tab="Library"},modifier=Modifier.weight(1f))
        else if(tab=="Active" && active!=null)WorkoutPlayer(active,store,health,catalog,workouts,elapsed,boot,{onCommand(active.id,it)},Modifier.weight(1f))
        else if(tab=="History") WorkoutHistory(workouts,store,health,elapsed,boot,onCommand,onNotes,onCorrect,onRepeat={w->onStart(w.activity,w.details?.snapshot ?: RoutineSnapshot(name=w.activity.replace('_',' ')),false);tab="Active"},modifier=Modifier.weight(1f))
        else if(tab=="Progress") WorkoutProgress(workouts,Modifier.weight(1f))
        else LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(bottom=24.dp)) {
            when(tab) {
                "Today" -> {
                    item {Row {TextButton(onClick={onExport(false)}){Text("Export JSONL")};TextButton(onClick={onExport(true)}){Text("CSV")};TextButton(onClick=onImport){Text("Import")}}}
                    item {WorkoutWeekSummary(workouts,day)}
                    item {TimedActivities(active==null,onStart={a,s,g->onStart(a,s,g);tab="Active"},onManual=onManual)}
                    item {ClippedPanel(Modifier.fillMaxWidth()) {
                        Text("Make time to move",style=MaterialTheme.typography.headlineSmall)
                        Text("Build a routine or start a timed session. Your activity stays in Health.")
                        OutlinedButton(onClick={tab="Library"}) {Text("Explore ${catalog.size} exercises")}
                    }}
                    items(workouts.filter {Instant.ofEpochMilli(it.startedAt).atZone(ZoneId.systemDefault()).toLocalDate()==day},key={it.id}) {SessionCard(it,elapsed,boot)}
                }
                "Library" -> item {Text("${catalog.size} exercise definitions loaded")}
                "Routines" -> items(routines,key={it.id}) {r->ClippedPanel {Text(r.name);Text("${r.entries.size} exercises")}}
                "History","Progress" -> items(workouts,key={it.id}) {SessionCard(it,elapsed,boot)}
                "Active" -> item {active?.let {w->ClippedPanel {
                    Text("${workoutTime(w.elapsed(elapsed,boot))}",style=MaterialTheme.typography.headlineLarge)
                    Button(onClick={onCommand(w.id,WorkoutCommand.Finish)}){Text("Finish workout")}
                }}}
            }
        }
    }
    addIds?.let {ids->AddSelectionToRoutine(store,ids,{addIds=null}) {selected=emptyList();addIds=null;tab="Routines"}}
}
@Composable internal fun SessionCard(workout:Workout,elapsed:Long,boot:String,onClick:(()->Unit)?=null) {
    ClippedPanel(Modifier.fillMaxWidth(),onClick=onClick) {
        Text(workout.details?.snapshot?.name ?: workout.activity.replace('_',' '),style=MaterialTheme.typography.titleMedium)
        Text(Instant.ofEpochMilli(workout.startedAt).atZone(ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("MMM d · HH:mm")))
        workout.details?.takeIf {it.snapshot.exercises.isNotEmpty()}?.let {d->Text("${d.sets.count {!it.skipped}} / ${d.snapshot.exercises.sumOf {it.targets.size}} sets complete")}
        Text("${workoutTime(workout.elapsed(elapsed,boot))} · ${workout.state.name.lowercase()}")
    }
}
internal fun workoutTime(millis:Long?):String = millis?.let {"%02d:%02d:%02d".format(it/3600000,it/60000%60,it/1000%60)} ?: "Time needs review"
