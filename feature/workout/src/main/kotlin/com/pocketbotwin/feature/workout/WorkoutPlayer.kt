package com.pocketbotwin.feature.workout

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.delay
import java.util.UUID

@Composable internal fun WorkoutPlayer(workout:Workout,store:WorkoutLibraryStore,health:com.pocketbotwin.core.contracts.WorkoutHealthSource,catalog:List<ExerciseDefinition>,history:List<Workout>,elapsed:Long,boot:String,onCommand:(WorkoutCommand)->Unit,modifier:Modifier=Modifier) {
    val d=workout.details ?: WorkoutDetails()
    val deadline=d.restDeadline
    val current=d.snapshot.exercises.getOrNull(d.cursor)
    var finish by remember {mutableStateOf(false)};var discard by remember {mutableStateOf(false)}
    var choosing by remember {mutableStateOf<String?>(null)};var query by remember {mutableStateOf("")}
    var editing by remember {mutableStateOf<PerformedSet?>(null)}
    var switchExercise by remember {mutableStateOf(false)}
    Column(modifier) {
    if(current!=null)OutlinedButton(onClick={switchExercise=true},modifier=Modifier.fillMaxWidth()) {Text("Switch exercise: ${current.exercise.name} (${d.cursor+1}/${d.snapshot.exercises.size})")}
    LazyColumn(Modifier.weight(1f).testTag("workout-player"),verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(bottom=24.dp)) {
        item {ClippedPanel(Modifier.fillMaxWidth()) {
            Text(workoutTime(workout.elapsed(elapsed,boot)),style=MaterialTheme.typography.displaySmall)
            Text("Active + rest time · ${workout.state.name.lowercase()}")
            Button(onClick={onCommand(if(workout.state==WorkoutState.PAUSED)WorkoutCommand.Resume else WorkoutCommand.Pause)},modifier=Modifier.fillMaxWidth()) {Text(if(workout.state==WorkoutState.PAUSED)"Resume" else "Pause")}
            Row {TextButton(onClick={finish=true}){Text("Finish")};TextButton(onClick={discard=true}){Text("Discard")}}
            if(deadline!=null && workout.state==WorkoutState.ACTIVE) {
                Text(if(deadline>elapsed)"Rest · ${((deadline-elapsed)/1000).coerceAtLeast(0)}s" else "Rest complete",style=MaterialTheme.typography.headlineSmall)
                Row {TextButton(onClick={onCommand(WorkoutCommand.SkipRest)}){Text("Skip rest")};TextButton(onClick={onCommand(WorkoutCommand.Rest((((deadline-elapsed)/1000).coerceAtLeast(0)+30).toInt().coerceAtMost(7200)))}){Text("+30 seconds")}}
            }
        }}
        if(current!=null) {
            item {Text("Exercise ${d.cursor+1} / ${d.snapshot.exercises.size}");Text(current.exercise.name,style=MaterialTheme.typography.headlineSmall)
                ExerciseImage(current.exercise.images.firstOrNull(),current.exercise.name,Modifier.fillMaxWidth().height(220.dp),large=true)
                if(current.side.isNotBlank())Text(current.side)
                current.exercise.instructions.firstOrNull()?.let {Text(it)}
                Row {TextButton(onClick={onCommand(WorkoutCommand.Cursor(d.cursor-1))},enabled=d.cursor>0){Text("Previous")};TextButton(onClick={onCommand(WorkoutCommand.Cursor(d.cursor+1))},enabled=d.cursor<d.snapshot.exercises.lastIndex){Text("Next")}}
            }
            items(current.targets.withIndex().toList(),key={"${current.instanceId}:${it.index}"}) {(ordinal,target)->
                val id="${current.instanceId}:$ordinal";val done=d.sets.firstOrNull {it.id==id}
                val previous=history.asSequence().filter {it.id!=workout.id}.mapNotNull {w->val ids=w.details?.snapshot?.exercises.orEmpty().filter {it.exercise.id==current.exercise.id}.map {it.instanceId};w.details?.sets?.lastOrNull {it.instanceId in ids && !it.skipped}}.firstOrNull()
                if(done!=null)ClippedPanel {
                    Text("Set ${ordinal+1} · ${if(done.skipped)"Skipped" else "Complete"}",style=MaterialTheme.typography.titleMedium)
                    Text("${done.reps?.let {"$it reps "}.orEmpty()}${done.weightKg?.let {"$it kg "}.orEmpty()}${done.durationSeconds?.let {"${it}s"}.orEmpty()}")
                    Row {TextButton(onClick={editing=done}){Text("Edit actual")};TextButton(onClick={onCommand(WorkoutCommand.Undo(id))}){Text("Undo")}}
                } else key(id) {ActualSetEditor(id,current,ordinal,target,d.drafts[id],previous,workout.state==WorkoutState.ACTIVE,onCommand)}
            }
            item {Row {TextButton(onClick={choosing="replace"},enabled=d.sets.none {it.instanceId==current.instanceId}){Text("Substitute exercise")}
                TextButton(onClick={current.targets.indices.forEach {ordinal->onCommand(WorkoutCommand.CompleteSet(PerformedSet("${current.instanceId}:$ordinal",current.instanceId,ordinal,completedAt=System.currentTimeMillis(),skipped=true),0))}}){Text("Skip remaining sets")}}}
        }
        item {WorkoutHealthPanel(workout,health)}
        item {WorkoutCaloriePanel(workout,store,elapsed,onCommand,health)}
        item {OutlinedButton(onClick={choosing="add"}){Text("Add an exercise")}}
    }
    }
    if(switchExercise)AlertDialog(onDismissRequest={switchExercise=false},title={Text("Choose any exercise")},text={
        LazyColumn(Modifier.heightIn(max=420.dp)) {items(d.snapshot.exercises.withIndex().toList(),key={it.value.instanceId}) {(index,entry)->
            val complete=d.sets.count {it.instanceId==entry.instanceId&&!it.skipped}
            OutlinedButton(onClick={onCommand(WorkoutCommand.Cursor(index));switchExercise=false},modifier=Modifier.fillMaxWidth()) {
                Text("${index+1}. ${entry.exercise.name} - $complete/${entry.targets.size} sets complete${if(index==d.cursor)" (current)" else ""}")
            }
        }}
    },confirmButton={TextButton(onClick={switchExercise=false}){Text("Close")}})
    if(finish || discard)AlertDialog(onDismissRequest={finish=false;discard=false},title={Text(if(discard)"Discard this workout?" else "Finish this workout?")},text={Text("${d.sets.count {!it.skipped}} performed sets out of ${d.snapshot.exercises.sumOf {it.targets.size}} planned. ${if(discard)"Discarded sessions leave your visible history." else "Unfinished sets remain visibly uncompleted."}")},confirmButton={Button(onClick={onCommand(if(discard)WorkoutCommand.Discard else WorkoutCommand.Finish);finish=false;discard=false}){Text(if(discard)"Discard" else "Finish")}},dismissButton={TextButton(onClick={finish=false;discard=false}){Text("Keep working")}})
    editing?.let {set->SetTargetEditor(SetTarget(set.reps,set.weightKg,set.durationSeconds,set.distanceMeters,notes=set.notes),{editing=null},onSave={v->onCommand(WorkoutCommand.Set(set.copy(reps=v.reps,weightKg=v.weightKg,durationSeconds=v.durationSeconds,distanceMeters=v.distanceMeters,notes=v.notes)));editing=null})}
    if(choosing!=null)AlertDialog(onDismissRequest={choosing=null},title={Text("Choose exact exercise")},text={Column {
        OutlinedTextField(query,{query=it},label={Text("Search")})
        LazyColumn(Modifier.heightIn(max=340.dp)){items(catalog.filter {it.name.contains(query,true)}.take(100),key={it.id}) {e->TextButton(onClick={
            val entry=PlannedExercise(UUID.randomUUID().toString(),e,listOf(SetTarget()))
            val entries=if(choosing=="replace")d.snapshot.exercises.mapIndexed {i,old->if(i==d.cursor)entry else old} else d.snapshot.exercises+entry
            onCommand(WorkoutCommand.ReplacePlan(entries));choosing=null
        }){Text(e.name)}}}
    }},confirmButton={TextButton(onClick={choosing=null}){Text("Close")}})
}

@Composable private fun ActualSetEditor(id:String,entry:PlannedExercise,ordinal:Int,target:SetTarget,draft:SetTarget?,previous:PerformedSet?,enabled:Boolean,onCommand:(WorkoutCommand)->Unit) {
    val initial=draft ?: target
    var reps by rememberSaveable(id) {mutableStateOf(initial.reps?.toString().orEmpty())};var weight by rememberSaveable(id) {mutableStateOf(initial.weightKg?.toString().orEmpty())}
    var seconds by rememberSaveable(id) {mutableStateOf(initial.durationSeconds?.toString().orEmpty())};var distance by rememberSaveable(id) {mutableStateOf(initial.distanceMeters?.toString().orEmpty())}
    var error by remember {mutableStateOf("")}
    fun parsed():SetTarget=SetTarget(reps.takeIf {it.isNotBlank()}?.toInt(),weight.takeIf {it.isNotBlank()}?.toDouble(),seconds.takeIf {it.isNotBlank()}?.toInt(),distance.takeIf {it.isNotBlank()}?.toDouble(),target.restSeconds).also {it.validate()}
    val latestDraft by rememberUpdatedState(runCatching {parsed()}.getOrNull())
    val latestCommand by rememberUpdatedState(onCommand)
    DisposableEffect(id) {onDispose {latestDraft?.let {latestCommand(WorkoutCommand.Draft(id,it))}}}
    LaunchedEffect(reps,weight,seconds,distance){delay(500);runCatching {parsed()}.onSuccess {onCommand(WorkoutCommand.Draft(id,it))}}
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text("${if(target.warmup)"Warm-up" else "Set"} ${ordinal+1}",style=MaterialTheme.typography.titleLarge)
        if(target.notes.isNotBlank())Text(target.notes)
        Text("Target: ${target.reps?.let {"$it reps "}.orEmpty()}${target.weightKg?.let {"$it kg "}.orEmpty()}${target.durationSeconds?.let {"${it}s"}.orEmpty()}")
        if("repetition" in entry.exercise.fields)OutlinedTextField(reps,{reps=it},label={Text("Actual reps")},modifier=Modifier.fillMaxWidth())
        if("weight" in entry.exercise.fields)OutlinedTextField(weight,{weight=it},label={Text("Actual external load (kg)")},modifier=Modifier.fillMaxWidth())
        if("duration" in entry.exercise.fields)OutlinedTextField(seconds,{seconds=it},label={Text("Actual work seconds")},modifier=Modifier.fillMaxWidth())
        if("distance" in entry.exercise.fields)OutlinedTextField(distance,{distance=it},label={Text("Actual distance (meters)")},modifier=Modifier.fillMaxWidth())
        previous?.let {p->TextButton(onClick={reps=p.reps?.toString().orEmpty();weight=p.weightKg?.toString().orEmpty();seconds=p.durationSeconds?.toString().orEmpty();distance=p.distanceMeters?.toString().orEmpty()}){Text("Use last performed values")}}
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        Button(onClick={try {
            val v=parsed();require(entry.exercise.fields.all {when(it){"weight"->v.weightKg!=null;"repetition"->v.reps!=null;"duration"->v.durationSeconds!=null;"distance"->v.distanceMeters!=null;else->true}}){"Enter the actual values before completing this set"}
            onCommand(WorkoutCommand.CompleteSet(PerformedSet(id,entry.instanceId,ordinal,v.reps,v.weightKg,v.durationSeconds,v.distanceMeters,System.currentTimeMillis()),target.restSeconds))
        }catch(e:Exception){error=e.message ?: "Check actual values"}},enabled=enabled,modifier=Modifier.fillMaxWidth()){Text("Complete set · rest ${target.restSeconds}s")}
    }
}
