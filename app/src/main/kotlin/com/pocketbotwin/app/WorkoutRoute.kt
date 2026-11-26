package com.pocketbotwin.app

import android.Manifest
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.pocketbotwin.feature.health.WorkoutScreen
import com.pocketbotwin.core.model.WorkoutState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

@Composable internal fun WorkoutRoute(root:AppCompositionRoot,onPhoneSteps:()->Unit={},onHistory:()->Unit) {
    val context=LocalContext.current
    val repo=root.health.workouts
    val scope=rememberCoroutineScope()
    val workouts by repo.observeWorkouts().collectAsState(emptyList())
    val boot=remember {workoutBoot(context)}
    var elapsed by remember {mutableLongStateOf(SystemClock.elapsedRealtime())}
    var notice by remember {mutableStateOf("")}
    val serviceError by WorkoutService.error.collectAsState()
    fun start() { try {WorkoutService.start(context);notice=""}catch(e:Exception){notice="Timer could not start: ${e.message}"} }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {granted -> if(granted)start() else notice="Allow notifications to keep the timer and Stop control visible."}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {uri -> if(uri!=null)scope.launch {
        try {withContext(Dispatchers.IO) {requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use {writer ->repo.export {writer.write(it)}}};notice="Workout export saved"}
        catch(e:Exception){notice="Export failed: ${e.message}"}
    } }
    fun action(block:suspend ()->Unit) {scope.launch {try {block()}catch(e:Exception){notice="Could not save: ${e.message}"}}}
    LaunchedEffect(repo) {
        repo.recover(boot)
        if(repo.observeWorkouts().first().any {it.state==WorkoutState.ACTIVE}) WorkoutService.restore(context)
        while(true) {elapsed=SystemClock.elapsedRealtime();delay(1000)}
    }
    WorkoutScreen(workouts,elapsed,boot,root.health,
        steps={PhoneStepsRoute(root.phoneSteps,compact=true,onDetails=onPhoneSteps)},
        onStart={if(Build.VERSION.SDK_INT>=33)permission.launch(Manifest.permission.POST_NOTIFICATIONS) else start()},
        onStop={WorkoutService.stop(context,it)},onDelete={action {repo.discard(it)}},
        onNotes={id,notes->action {repo.updateNotes(id,notes)}},onCorrect={id,duration->action {repo.correctInterrupted(id,duration)}},
        onExport={export.launch("pocket-workouts.jsonl")},onHistory=onHistory,notice=listOf(notice,serviceError).filter {it.isNotBlank()}.joinToString("\n"))
}
