package com.pocketbotwin.feature.workout

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Composable internal fun AddSelectionToRoutine(store:WorkoutLibraryStore,ids:List<String>,onClose:()->Unit,onDone:()->Unit) {
    val routines by store.routines.collectAsState();val scope=rememberCoroutineScope()
    var name by remember {mutableStateOf("My routine")};var error by remember {mutableStateOf("")}
    fun save(old:WorkoutRoutine?) {scope.launch {try {
        val routine=old ?: WorkoutRoutine("user:"+UUID.randomUUID(),name)
        store.save(routine.copy(entries=routine.entries+ids.map {RoutineEntry(UUID.randomUUID().toString(),it)}));onDone()
    }catch(e:Exception){error=e.message.orEmpty()}}}
    AlertDialog(onDismissRequest=onClose,title={Text("Add ${ids.size} exercises")},text={Column {
        OutlinedTextField(name,{name=it},label={Text("New routine name")})
        Text("Or add to an existing routine:")
        LazyColumn(Modifier.heightIn(max=240.dp)){items(routines.filter {!it.template && !it.archived},key={it.id}) {r->TextButton(onClick={save(r)}){Text(r.name)}}}
        if(error.isNotBlank())Text(error)
    }},confirmButton={Button(onClick={save(null)},enabled=name.isNotBlank()){Text("Create routine")}},dismissButton={TextButton(onClick=onClose){Text("Cancel")}})
}

@Composable internal fun RoutinesScreen(store:WorkoutLibraryStore,canStart:Boolean,onStart:(WorkoutRoutine)->Unit,onLibrary:()->Unit,modifier:Modifier=Modifier) {
    val routines by store.routines.collectAsState();val exercises by store.exercises.collectAsState()
    var subset by rememberSaveable {mutableStateOf("My routines")};var query by rememberSaveable {mutableStateOf("")}
    var editing by remember {mutableStateOf<WorkoutRoutine?>(null)};var error by remember {mutableStateOf("")};var exportText by remember {mutableStateOf("")}
    val scope=rememberCoroutineScope();val context=LocalContext.current
    fun action(block:suspend ()->Unit){scope.launch {try {block();error=""}catch(e:Exception){error=e.message.orEmpty()}}}
    val exporter=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {uri->if(uri!=null)action {withContext(Dispatchers.IO){context.contentResolver.openOutputStream(uri,"wt")!!.bufferedWriter().use {it.write(exportText)}}}}
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->if(uri!=null)action {val text=withContext(Dispatchers.IO){context.contentResolver.openInputStream(uri)!!.use {val bytes=it.readWorkoutBounded(2_000_000);require(bytes.size<=2_000_000);bytes.toString(Charsets.UTF_8)}};store.importRoutine(text);subset="My routines"}}
    Column(modifier,verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row {Choice("Collection",subset,listOf("My routines","Packaged workouts","Archived")){subset=it};TextButton(onClick=onLibrary){Text("Add exercises")}}
        OutlinedTextField(query,{query=it},label={Text("Find a routine")},modifier=Modifier.fillMaxWidth())
        TextButton(onClick={importer.launch(arrayOf("application/json","text/*"))}){Text("Import routine JSON")}
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp),contentPadding=PaddingValues(bottom=24.dp)) {
            val visible=routines.filter {it.name.contains(query,true) && when(subset){"Packaged workouts"->it.template;"Archived"->it.archived;else->!it.template && !it.archived}}
            if(visible.isEmpty())item {ClippedPanel {Text("Choose exercises from the Library to create your first routine, or copy a packaged workout.")}}
            items(visible,key={it.id}) {r->ClippedPanel(Modifier.fillMaxWidth()) {
                Text(r.name,style=MaterialTheme.typography.titleLarge);Text("${r.entries.size} exercises · ${r.entries.sumOf {it.targets.size}*r.rounds} sets · revision ${r.revision}")
                Text(r.entries.take(3).mapNotNull {e->exercises.firstOrNull {it.id==e.exerciseId}?.name}.joinToString("\n"))
                Button(onClick={onStart(r)},enabled=canStart && !r.archived){Text("Start workout")}
                Row {
                    TextButton(onClick={editing=if(r.template)r.copy(id="user:"+UUID.randomUUID(),template=false,name=r.name+" · My copy") else r}){Text(if(r.template)"Preview / customize" else "Edit")}
                    TextButton(onClick={action {store.save(r.copy(id="user:"+UUID.randomUUID(),template=false,name=r.name+" copy",archived=false))}}){Text("Duplicate")}
                }
                Row {
                    TextButton(onClick={action {exportText=store.exportRoutine(r);exporter.launch("workout-routine.json")}}){Text("Export")}
                    if(!r.template)TextButton(onClick={action {store.save(r.copy(archived=!r.archived))}}){Text(if(r.archived)"Restore" else "Archive")}
                }
            }}
        }
    }
    editing?.let {r->RoutineEditor(r,store,exercises,{editing=null}) {updated->action {store.save(updated);store.preference("draft:${r.id}","");editing=null}}}
}

@Composable private fun RoutineEditor(original:WorkoutRoutine,store:WorkoutLibraryStore,catalog:List<ExerciseDefinition>,onClose:()->Unit,onSave:(WorkoutRoutine)->Unit) {
    val scope=rememberCoroutineScope()
    var custom by remember {mutableStateOf<ExerciseDefinition?>(null)}
    var routine by remember(original.id) {mutableStateOf(original)}
    var target by remember {mutableStateOf<Pair<Int,Int>?>(null)};var adding by remember {mutableStateOf(false)}
    var search by remember {mutableStateOf("")};var draftReady by remember {mutableStateOf(false)};var error by remember {mutableStateOf("")}
    val json=remember {Json {ignoreUnknownKeys=true}}
    LaunchedEffect(original.id) {store.preference("draft:${original.id}")?.takeIf {it.isNotBlank()}?.let {text->runCatching {json.decodeFromString<WorkoutRoutine>(text)}.onSuccess {routine=it}};draftReady=true}
    LaunchedEffect(routine,draftReady) {if(draftReady){delay(500);runCatching {store.preference("draft:${original.id}",json.encodeToString(routine))}.onFailure {error="Draft could not be saved"}}}
    fun move(from:Int,to:Int){if(to in routine.entries.indices){val entries=routine.entries.toMutableList();entries.add(to,entries.removeAt(from));routine=routine.copy(entries=entries)}}
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize().padding(10.dp),shape=MaterialTheme.shapes.large) {
            Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Row {TextButton(onClick=onClose){Text("Close · draft saved")};Button(onClick={runCatching {routine.validate()}.onSuccess {onSave(routine)}.onFailure {error=it.message ?: "Check routine inputs"}}){Text("Save routine")}}
                if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
                LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    item {
                        OutlinedTextField(routine.name,{routine=routine.copy(name=it)},label={Text("Routine name")},modifier=Modifier.fillMaxWidth())
                        OutlinedTextField(routine.notes,{routine=routine.copy(notes=it)},label={Text("Notes")},modifier=Modifier.fillMaxWidth())
                        Row {Text("Rounds: ${routine.rounds}",Modifier.padding(12.dp));TextButton(onClick={routine=routine.copy(rounds=(routine.rounds-1).coerceAtLeast(1))}){Text("−")};TextButton(onClick={routine=routine.copy(rounds=(routine.rounds+1).coerceAtMost(100))}){Text("+")}}
                        val seconds=routine.entries.sumOf {it.targets.sumOf {t->(t.durationSeconds ?: 0)+t.restSeconds}}*routine.rounds
                        Text("Planned timed work + rest: ${seconds/60} min. Untimed repetitions add more time.")
                        Text("Group adjacent exercises with the same name to alternate their sets. Long-press and drag, or use Up / Down.")
                        Button(onClick={adding=true}){Text("Add exercise")}
                        OutlinedButton(onClick={custom=ExerciseDefinition("custom:"+UUID.randomUUID(),"",custom=true)}){Text("Create custom exercise")}
                    }
                    itemsIndexed(routine.entries,key={_,e->e.id}) {index,e->
                        val exercise=catalog.firstOrNull {it.id==e.exerciseId}
                        ClippedPanel(Modifier.fillMaxWidth().pointerInput(e.id,index){var drag=0f;detectDragGesturesAfterLongPress(onDragStart={drag=0f},onDragEnd={if(kotlin.math.abs(drag)>50)move(index,index+if(drag>0)1 else -1)},onDrag={change,amount->change.consume();drag+=amount.y})}) {
                            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){ExerciseImage(exercise?.images?.firstOrNull(),exercise?.name.orEmpty(),Modifier.size(64.dp));Text(exercise?.name ?: e.exerciseId,style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))}
                            Row {TextButton(onClick={move(index,index-1)},enabled=index>0){Text("Up")};TextButton(onClick={move(index,index+1)},enabled=index<routine.entries.lastIndex){Text("Down")}
                                TextButton(onClick={routine=routine.copy(entries=routine.entries.toMutableList().apply {add(index+1,e.copy(id=UUID.randomUUID().toString()))})}){Text("Copy")}}
                            OutlinedTextField(e.group,{v->routine=routine.copy(entries=routine.entries.map {if(it.id==e.id)it.copy(group=v) else it})},label={Text("Alternating group / circuit (optional)")},modifier=Modifier.fillMaxWidth())
                            OutlinedTextField(e.side,{v->routine=routine.copy(entries=routine.entries.map {if(it.id==e.id)it.copy(side=v) else it})},label={Text("Side / instance note")},modifier=Modifier.fillMaxWidth())
                            e.targets.forEachIndexed {i,t->OutlinedButton(onClick={target=index to i},modifier=Modifier.fillMaxWidth()){Text("${if(t.warmup)"Warm-up" else "Set"} ${i+1}: ${t.reps?.let {"$it reps "}.orEmpty()}${t.weightKg?.let {"$it kg "}.orEmpty()}${t.durationSeconds?.let {"${it}s "}.orEmpty()}· rest ${t.restSeconds}s")}}
                            Row {TextButton(onClick={routine=routine.copy(entries=routine.entries.map {if(it.id==e.id)it.copy(targets=it.targets+SetTarget()) else it})}){Text("Add set")}
                                TextButton(onClick={routine=routine.copy(entries=routine.entries.filterNot {it.id==e.id})}){Text("Remove exercise")}}
                        }
                    }
                }
            }
        }
    }
    custom?.let {exercise->CustomExerciseDialog(exercise,{custom=null}) {saved->scope.launch {
        try {store.saveExercise(saved);routine=routine.copy(entries=routine.entries+RoutineEntry(UUID.randomUUID().toString(),saved.id));custom=null}
        catch(e:Exception){error=e.message ?: "Could not save exercise"}
    }}}
    target?.let {(index,ordinal)->routine.entries.getOrNull(index)?.let {entry->SetTargetEditor(entry.targets[ordinal],onClose={target=null},onDelete={if(entry.targets.size>1){routine=routine.copy(entries=routine.entries.mapIndexed {i,e->if(i==index)e.copy(targets=e.targets.filterIndexed {j,_->j!=ordinal}) else e});target=null}},onSave={value->routine=routine.copy(entries=routine.entries.mapIndexed {i,e->if(i==index)e.copy(targets=e.targets.mapIndexed {j,t->if(j==ordinal)value else t}) else e});target=null})}}
    if(adding)AlertDialog(onDismissRequest={adding=false},title={Text("Add exact variation")},text={Column {
        OutlinedTextField(search,{search=it},label={Text("Search exercise")})
        LazyColumn(Modifier.heightIn(max=350.dp)){items(catalog.filter {it.name.contains(search,true)}.take(100),key={it.id}){e->TextButton(onClick={routine=routine.copy(entries=routine.entries+RoutineEntry(UUID.randomUUID().toString(),e.id));adding=false}){Text(e.name)}}}
    }},confirmButton={TextButton(onClick={adding=false}){Text("Close")}})
}

@Composable internal fun SetTargetEditor(value:SetTarget,onClose:()->Unit,onDelete:()->Unit={},onSave:(SetTarget)->Unit) {
    var reps by remember {mutableStateOf(value.reps?.toString().orEmpty())};var weight by remember {mutableStateOf(value.weightKg?.toString().orEmpty())}
    var duration by remember {mutableStateOf(value.durationSeconds?.toString().orEmpty())};var rest by remember {mutableStateOf(value.restSeconds.toString())}
    var distance by remember {mutableStateOf(value.distanceMeters?.toString().orEmpty())};var notes by remember {mutableStateOf(value.notes)}
    var warm by remember {mutableStateOf(value.warmup)};var unit by remember {mutableStateOf("kg")};var error by remember {mutableStateOf("")}
    AlertDialog(onDismissRequest=onClose,title={Text("Set targets")},text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Leave unused fields blank. Load is external weight; it is not your body weight.")
        OutlinedTextField(reps,{reps=it},label={Text("Repetitions")})
        OutlinedTextField(weight,{weight=it},label={Text("External load ($unit)")})
        Choice("Unit",unit,listOf("kg","lb")){if(it.isNotBlank() && it!=unit){weight=weight.toDoubleOrNull()?.let {n->(if(it=="lb")n/0.45359237 else n*0.45359237).toString()}.orEmpty();unit=it}}
        OutlinedTextField(duration,{duration=it},label={Text("Duration (seconds)")})
        OutlinedTextField(distance,{distance=it},label={Text("Distance (meters)")})
        OutlinedTextField(rest,{rest=it},label={Text("Rest after set (seconds)")})
        OutlinedTextField(notes,{notes=it},label={Text("Set notes")})
        Row {Checkbox(warm,{warm=it});Text("Warm-up set",Modifier.padding(top=12.dp))}
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
    }},confirmButton={Button(onClick={try {
        val result=SetTarget(reps.takeIf {it.isNotBlank()}?.toInt(),weight.takeIf {it.isNotBlank()}?.toDouble()?.let {if(unit=="lb")it*0.45359237 else it},duration.takeIf {it.isNotBlank()}?.toInt(),distance.takeIf {it.isNotBlank()}?.toDouble(),rest.toInt(),warm,notes)
        result.validate();onSave(result)
    }catch(e:Exception){error="Use valid positive values, integral reps and seconds; load may be zero."}}){Text("Save set")}},dismissButton={Row {TextButton(onClick=onDelete){Text("Remove")};TextButton(onClick=onClose){Text("Cancel")}}})
}
