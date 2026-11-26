package com.pocketbotwin.feature.workout

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

@Composable internal fun ExerciseLibraryScreen(store:WorkoutLibraryStore,workouts:List<Workout>,selected:List<String>,onSelection:(List<String>)->Unit,
    onRoutine:(List<String>)->Unit,onStart:(ExerciseDefinition)->Unit,modifier:Modifier=Modifier) {
    val catalog by store.exercises.collectAsState();val favorites by store.favorites.collectAsState()
    val scope=rememberCoroutineScope()
    var query by rememberSaveable {mutableStateOf("")};var category by rememberSaveable {mutableStateOf("")}
    var equipment by rememberSaveable {mutableStateOf("")};var muscle by rememberSaveable {mutableStateOf("")};var difficulty by rememberSaveable {mutableStateOf("")}
    var subset by rememberSaveable {mutableStateOf("All")};var grid by rememberSaveable {mutableStateOf(false)}
    var grouped by rememberSaveable {mutableStateOf(false)};var expanded by rememberSaveable {mutableStateOf(listOf<String>())}
    var detail by remember {mutableStateOf<ExerciseDefinition?>(null)};var custom by remember {mutableStateOf<ExerciseDefinition?>(null)}
    var error by remember {mutableStateOf("")}
    val recent=remember(workouts) {workouts.take(30).flatMap {it.details?.snapshot?.exercises.orEmpty()}.map {it.exercise.id}.toSet()}
    val index=remember(catalog) {catalog.associate {it.id to (it.name+" "+it.variant+" "+it.aliases.joinToString(" ")).lowercase()}}
    val filtered=remember(catalog,query,category,equipment,muscle,difficulty,subset,favorites,recent) {catalog.filter {
        index[it.id].orEmpty().contains(query.trim().lowercase()) && (category.isEmpty() || it.category==category) &&
            (equipment.isEmpty() || equipment in it.equipment) && (muscle.isEmpty() || muscle==it.muscle) && (difficulty.isEmpty() || difficulty==it.difficulty) &&
            when(subset){"Favorites"->it.id in favorites;"Recent"->it.id in recent;"Custom"->it.custom;else->true}
    }}
    Column(modifier,verticalArrangement=Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(query,{query=it},label={Text("Search exercises or aliases")},singleLine=true,modifier=Modifier.fillMaxWidth())
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            Choice("Browse",subset,listOf("All","Favorites","Recent","Custom")){subset=it}
            Choice("Category",category,catalog.map {it.category}.distinct().sorted()){category=it}
            Choice("Equipment",equipment,catalog.flatMap {it.equipment}.distinct().sorted()){equipment=it}
            Choice("Muscle",muscle,catalog.map {it.muscle}.distinct().sorted()){muscle=it}
            Choice("Level",difficulty,catalog.map {it.difficulty}.distinct().sorted()){difficulty=it}
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            TextButton(onClick={grid=!grid}){Text(if(grid)"List view" else "Grid view")}
            TextButton(onClick={grouped=!grouped;grid=false}){Text(if(grouped)"All variations" else "Group variations")}

        }
        OutlinedButton(onClick={custom=ExerciseDefinition("custom:"+UUID.randomUUID(),"",custom=true)},modifier=Modifier.fillMaxWidth()){Text("Create custom exercise")}
        Text("${filtered.size} exercises · ${selected.size} selected")
        if(selected.isNotEmpty())Button(onClick={onRoutine(selected)},modifier=Modifier.fillMaxWidth()){Text("Add ${selected.size} to routine")}
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        fun toggle(id:String){onSelection(if(id in selected)selected-id else selected+id)}
        if(grid) LazyVerticalGrid(GridCells.Adaptive(160.dp),Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            items(filtered,key={it.id}) {e->ExerciseTile(e,e.id in selected,{toggle(e.id)},{detail=e},true)}
        } else LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp),contentPadding=PaddingValues(bottom=24.dp)) {
            if(grouped) filtered.groupBy {it.variant.substringBefore(" (")}.forEach { (name,variants)->
                item(key="group:$name") {OutlinedButton(onClick={expanded=if(name in expanded)expanded-name else expanded+name},modifier=Modifier.fillMaxWidth()){Text("$name · ${variants.size} variations")}}
                if(name in expanded)items(variants,key={it.id}) {e->ExerciseTile(e,e.id in selected,{toggle(e.id)},{detail=e},false)}
            } else items(filtered,key={it.id}) {e->ExerciseTile(e,e.id in selected,{toggle(e.id)},{detail=e},false)}
        }
    }
    detail?.let {e->ExerciseDetail(e,e.id in favorites,workouts,onClose={detail=null},onFavorite={scope.launch {runCatching {store.favorite(e.id)}.onFailure {error=it.message.orEmpty()}}},
        onSelect={onSelection((selected+e.id).distinct());detail=null},onStart={onStart(e);detail=null},onEdit={custom=e;detail=null})}
    custom?.let {e->CustomExerciseDialog(e,{custom=null}) {updated->scope.launch {try {store.saveExercise(updated);onSelection((selected+updated.id).distinct());query="";category="";equipment="";muscle="";difficulty="";subset="Custom";custom=null}catch(ex:Exception){error=ex.message.orEmpty()}}}}
}

@Composable internal fun Choice(label:String,value:String,values:List<String>,onChange:(String)->Unit) {
    var open by remember {mutableStateOf(false)}
    Box {
        OutlinedButton(onClick={open=true}){Text(value.ifBlank {label})}
        DropdownMenu(expanded=open,onDismissRequest={open=false},modifier=Modifier.heightIn(max=320.dp)) {
            DropdownMenuItem(text={Text("All $label")},onClick={onChange("");open=false})
            values.filter {it.isNotBlank()}.forEach {v->DropdownMenuItem(text={Text(v)},onClick={onChange(v);open=false})}
        }
    }
}
@Composable private fun ExerciseTile(e:ExerciseDefinition,selected:Boolean,onSelect:()->Unit,onDetail:()->Unit,grid:Boolean) {
    ClippedPanel(Modifier.fillMaxWidth(),onClick=onDetail) {
        if(grid)ExerciseImage(e.images.firstOrNull(),e.name,Modifier.fillMaxWidth().height(130.dp))
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            if(!grid)ExerciseImage(e.images.firstOrNull(),e.name,Modifier.size(76.dp))
            Column(Modifier.weight(1f)){Text(e.name,style=MaterialTheme.typography.titleSmall);Text(e.equipment.joinToString().ifBlank {e.category},style=MaterialTheme.typography.bodySmall)}
            Checkbox(selected,onCheckedChange={onSelect()})
        }
    }
}
@Composable private fun ExerciseDetail(e:ExerciseDefinition,favorite:Boolean,workouts:List<Workout>,onClose:()->Unit,onFavorite:()->Unit,onSelect:()->Unit,onStart:()->Unit,onEdit:()->Unit) {
    var play by remember {mutableStateOf(false)}
    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize().padding(12.dp),shape=MaterialTheme.shapes.large) {
            LazyColumn(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                item {TextButton(onClick=onClose){Text("Back to library")};Text(e.name,style=MaterialTheme.typography.headlineSmall);Text("${e.muscle} · ${e.equipment.joinToString()} · ${e.difficulty}")}
                item {if(e.mediaKind=="video_frame")Text("Demonstration previews · pinch to zoom")}
                items(e.images) {path->ExerciseImage(path,e.name,Modifier.fillMaxWidth().height(280.dp),large=true,zoom=true)}
                item {if(e.videoUrl!=null)OutlinedButton(onClick={play=true}){Text("Play demonstration (online)")}}
                item {if(!e.mediaComplete)Text("Some original instruction images are unavailable. This variation is kept exact.")
                    Text("Track: ${e.fields.joinToString()}");if(e.fieldNote.isNotBlank())Text(e.fieldNote)}
                items(e.instructions.withIndex().toList()) {step->Text("${step.index+1}. ${step.value}",style=MaterialTheme.typography.bodyLarge)}
                item {
                    val previous=workouts.firstOrNull {w->w.details?.snapshot?.exercises?.any {it.exercise.id==e.id}==true}
                    previous?.let {Text("Last session: ${java.time.Instant.ofEpochMilli(it.startedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()}")}
                    Button(onClick=onSelect,modifier=Modifier.fillMaxWidth()){Text("Select for routine")}
                    OutlinedButton(onClick=onStart,modifier=Modifier.fillMaxWidth()){Text("Start this exercise")}
                    TextButton(onClick=onFavorite){Text(if(favorite)"Remove favorite" else "Save favorite")}
                    if(e.custom)TextButton(onClick=onEdit){Text("Edit exercise")}
                }
            }
        }
    }
    if(play && e.videoUrl!=null)Dialog(onDismissRequest={play=false}) {
        Surface {Column {
            TextButton(onClick={play=false}){Text("Close video")}
            androidx.compose.ui.viewinterop.AndroidView(factory={context->android.widget.VideoView(context).apply {
                setMediaController(android.widget.MediaController(context).also {it.setAnchorView(this)})
                setVideoURI(android.net.Uri.parse(e.videoUrl));setOnPreparedListener {start()}
            }},modifier=Modifier.fillMaxWidth().height(320.dp),onRelease={it.stopPlayback()})
            Text("Video needs a connection. Instruction images are available offline.",Modifier.padding(12.dp))
        }}
    }
}
@Composable internal fun CustomExerciseDialog(original:ExerciseDefinition,onClose:()->Unit,onSave:(ExerciseDefinition)->Unit) {
    var name by remember {mutableStateOf(original.name)};var instructions by remember {mutableStateOf(original.instructions.joinToString("\n"))}
    var fields by remember {mutableStateOf(original.fields)};var images by remember {mutableStateOf(original.images)};var error by remember {mutableStateOf("")}
    val context=LocalContext.current;val scope=rememberCoroutineScope()
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->if(uri!=null)scope.launch {
        try {val path=withContext(Dispatchers.IO) {
            val bytes=requireNotNull(context.contentResolver.openInputStream(uri)).use {it.readWorkoutBounded(16_000_000)};require(bytes.size<=16_000_000){"Image is too large"}
            val options=android.graphics.BitmapFactory.Options().apply {inJustDecodeBounds=true}
            android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
            require(options.outWidth>0 && options.outHeight>0){"Unsupported image"}
            options.inJustDecodeBounds=false;options.inSampleSize=1
            while(options.outWidth/options.inSampleSize>1440 || options.outHeight/options.inSampleSize>1440)options.inSampleSize*=2
            val bitmap=requireNotNull(android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)){"Unsupported image"}
            val file=File(context.noBackupFilesDir,"workout-images/${UUID.randomUUID()}.jpg");file.parentFile!!.mkdirs()
            file.outputStream().use {bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG,85,it)};bitmap.recycle();"custom:"+file.name
        };images=listOf(path)}catch(e:Exception){error=e.message.orEmpty()}
    }}
    AlertDialog(onDismissRequest=onClose,title={Text("Custom exercise")},text={Column(Modifier.verticalScroll(rememberScrollState())) {
        OutlinedTextField(name,{name=it},label={Text("Exercise name")})
        OutlinedTextField(instructions,{instructions=it},label={Text("Instructions (one step per line)")})
        listOf("weight","repetition","duration","distance").forEach {field->Row {Checkbox(field in fields,{fields=if(it)fields+field else fields-field});Text(field,Modifier.padding(top=12.dp))}}
        TextButton(onClick={picker.launch(arrayOf("image/*"))}){Text("Choose exercise image")};if(error.isNotBlank())Text(error)
    }},confirmButton={Button(onClick={onSave(original.copy(name=name.trim(),variant=name.trim(),instructions=instructions.lines().filter {it.isNotBlank()},fields=fields,images=images,mediaComplete=images.isNotEmpty()))},enabled=name.isNotBlank() && fields.isNotEmpty()){Text("Save")}},dismissButton={TextButton(onClick=onClose){Text("Cancel")}})
}
