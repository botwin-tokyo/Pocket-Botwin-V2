package com.pocketbotwin.app

import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.workout.WorkoutHub
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

@Composable internal fun WorkoutHubRoute(root:AppCompositionRoot) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val repo=root.health.workouts
    val workouts by repo.observeWorkouts().collectAsState(emptyList())
    var notice by remember {mutableStateOf("")}
    var elapsed by remember {mutableLongStateOf(SystemClock.elapsedRealtime())}
    val boot=remember {workoutBoot(context)}
    fun action(block:suspend ()->Unit) {scope.launch {try {block();notice=""}catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message ?: "Could not save workout"}}}
    val healthSource=remember(root){WorkoutHealthAdapter(context.applicationContext,root)}
    var csv by remember {mutableStateOf(false)}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {uri->if(uri!=null)action {
        val snapshot=repo.observeWorkouts().first()
        withContext(Dispatchers.IO) {context.contentResolver.openOutputStream(uri,"wt")!!.bufferedWriter().use {writer->
            writer.write(if(csv)WorkoutArchive.csvHeader() else WorkoutArchive.HEADER)
            for(workout in snapshot) {
                val context=runCatching {healthSource.context(workout.startedAt,workout.endedAt ?: System.currentTimeMillis())}.getOrElse {WorkoutHealthContext(status="Context unavailable at export")}
                writer.write(if(csv)WorkoutArchive.csvRows(workout,context) else WorkoutArchive.line(workout,context))
            }
        }}
    }}
    val importer=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri->if(uri!=null)action {
        val records=withContext(Dispatchers.IO) {val bytes=context.contentResolver.openInputStream(uri)!!.use {it.readWorkoutBounded(50_000_000)};require(bytes.size<=50_000_000){"Archive too large"};WorkoutArchive.parse(bytes.toString(Charsets.UTF_8))}
        repo.restore(records)
    }}
    val serviceError by WorkoutService.error.collectAsState()
    LaunchedEffect(workouts.any {it.running}) {if(workouts.any {it.running})runCatching {WorkoutService.restore(context)}.onFailure {notice=it.message.orEmpty()}}
    LaunchedEffect(Unit) {
        try {root.workoutLibrary.load();repo.recover(boot)}catch(e:Exception){notice="Library could not load: ${e.message}"}
        while(true){elapsed=SystemClock.elapsedRealtime();delay(1000)}
    }
    WorkoutHub(root.workoutLibrary,workouts,elapsed,boot,listOf(notice,serviceError).filter {it.isNotBlank()}.joinToString("\n"),
        health=healthSource,onExport={useCsv->csv=useCsv;export.launch(if(csv)"pocket-workouts-v2.csv" else "pocket-workouts-v2.jsonl")},onImport={importer.launch(arrayOf("application/json","application/octet-stream","text/*"))},onStart={activity,snapshot,_->
            action {repo.startSession(activity,snapshot,System.currentTimeMillis(),SystemClock.elapsedRealtime(),boot,false);WorkoutService.restore(context)}
        },onManual={workout->action {repo.saveManual(workout)}},
        onNotes={id,notes->action {repo.updateNotes(id,notes)}},onCorrect={id,duration->action {repo.correctInterrupted(id,duration)}},
        onCommand={id,command->action {repo.command(id,command,System.currentTimeMillis(),SystemClock.elapsedRealtime(),boot);WorkoutService.restore(context)}})
}
