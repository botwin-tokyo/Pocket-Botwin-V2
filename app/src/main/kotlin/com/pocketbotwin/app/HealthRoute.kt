package com.pocketbotwin.app

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.content.edit
import com.pocketbotwin.feature.health.HealthScreen
import com.pocketbotwin.feature.health.sourceLabel
import com.pocketbotwin.core.model.HeartRateSource
import com.pocketbotwin.core.model.HealthRunState
import kotlinx.coroutines.*
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HealthRoute(root: AppCompositionRoot, onDiagnostics: () -> Unit, onBreathing:(String?)->Unit = {}) {
    var metricsSource by remember {mutableStateOf("Ring")}
    var page by remember { mutableStateOf("overview") }
    var visit by remember {mutableIntStateOf(0)}
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val listener=androidx.lifecycle.LifecycleEventObserver {_,event ->
            if(event==Lifecycle.Event.ON_RESUME){if(page!="blood-pressure")page="overview";visit++;root.sleepSync.awakeOpportunity()}
        }
        lifecycle.addObserver(listener)
        onDispose {lifecycle.removeObserver(listener)}
    }
    val context=LocalContext.current
    LaunchedEffect(visit) {
        val desired=RingCollectionIntent(context)
        if(desired.enabled && !RingObserverService.busy.value && !root.healthSchedule.state.value.owned && !root.ringObserver.state.value.active) {
            runCatching {RingObserverService.restoreIfRequested(context)}
        }
    }
    val savedPages=androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val daytime by root.healthSchedule.state.collectAsState()
    val ring by root.ringObserver.state.collectAsState()
    val sleepSync by root.sleepSync.state.collectAsState()
    val owner by root.ringObserver.requests.owner.collectAsState()
    androidx.activity.compose.BackHandler(enabled=page!="overview") { page="overview" }
    Column(Modifier.fillMaxSize()) {
        if(page=="overview") HealthServerSyncCard(root.healthServerSync)
        if(page=="overview") FlowRow {
            TextButton(onClick={onBreathing(null)}){Text("Breathing tests & metrics")}
            TextButton(onClick={page="blood-pressure"}){Text("Blood pressure")}
        }
        if(page=="overview") RingStatusCard(root)
        else if(page!="blood-pressure") HealthFetchCard(root)
        if(page!="overview") TextButton(onClick={page="overview"}) { Text("Back to Vitals") }
        Box(Modifier.weight(1f)) {
            when(page) {
                "blood-pressure" -> BloodPressureRoute(root.bloodPressure)
                "heart", "manage" -> HeartRateRoute(root,onDiagnostics,page=="manage")
                "sleep" -> SleepRoute(root)
                "metrics" -> Column(Modifier.fillMaxSize()){Row {listOf("Ring","Breathing").forEach {source->FilterChip(selected=metricsSource==source,onClick={metricsSource=source},label={Text(source)})}};Box(Modifier.weight(1f)){if(metricsSource=="Ring")RingMetricsRoute(root) else com.pocketbotwin.feature.breathing.BreathMetrics(root.breathing.store,onBreathing)}}
                "phone-steps" -> PhoneStepsRoute(root.phoneSteps,onRing={page="steps"})
                "steps" -> RingMetricsRoute(root,setOf("steps","walking_steps","running_steps"))
                "insights" -> HealthInsightsRoute(root)
                else -> savedPages.SaveableStateProvider("overview") {
                com.pocketbotwin.feature.health.HealthDashboardShell(
                    resetToken=visit,
                    status=when(owner) {
                        HealthRequestKind.HISTORY -> "Downloading ring history"
                        HealthRequestKind.HEART_RATE -> "Heart-rate request in progress"
                        null -> if(daytime.owned) "${daytime.run?.state?.name?.lowercase() ?: "scheduled"} · ${daytime.run?.intervalMinutes ?: 15} min target · ${ring.status}" else ring.status
                    },
                    onManage={page="manage"},
                    onMetrics={page="metrics"},
                    onInsights={page="insights"},
                    activity={
                        val workouts by root.health.workouts.observeWorkouts().collectAsState(emptyList())
                        com.pocketbotwin.feature.workout.HealthExerciseSummary(workouts)
                    },
                    mind={RingMetricsRoute(root,setOf("stress","stress_score"))},
                ) {
                    com.pocketbotwin.feature.health.VitalsDashboard(root.health,root.health.sleep,
                        resetToken=visit,
                        bodyComposition={BodyCompositionRoute(root)},
                        steps={PhoneStepsRoute(root.phoneSteps,compact=true,onDetails={page="phone-steps"})},
                        onRefreshSleep=if(ring.canMeasure && owner==null && !sleepSync.running)({root.sleepSync.sync();Unit}) else null,
                        onHeart={page="heart"},onSleep={page="sleep"},sleepStatus=sleepSync.message,metrics=root.health.metrics,onMetrics={page="metrics"})
                }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HeartRateRoute(root: AppCompositionRoot, onDiagnostics: () -> Unit, manage: Boolean = false) {
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    val repository=remember(root) {root.health}
    val observer=root.ringObserver
    val schedule=root.healthSchedule
    val daytime by schedule.state.collectAsState()
    val runs by repository.observeRuns().collectAsState(emptyList())
    val interrupted=runs.firstOrNull {it.state==HealthRunState.INTERRUPTED}
    var interval by rememberSaveable {mutableIntStateOf(15)}
    var requestedInterval by remember {mutableStateOf<Int?>(null)}
    var resumeId by remember {mutableStateOf<String?>(null)}
    val state by observer.state.collectAsState()
    val serviceBusy by RingObserverService.busy.collectAsState()
    val busy=serviceBusy || state.active || daytime.owned
    val preferences=remember {context.getSharedPreferences("health_collection",android.content.Context.MODE_PRIVATE)}
    var address by rememberSaveable {mutableStateOf(preferences.getString("address","")!!)}
    var sourceName by rememberSaveable {mutableStateOf(preferences.getString("source",HeartRateSource.SAMSUNG_NOTIFICATION.name)!!)}
    val selectedSource=HeartRateSource.entries.firstOrNull {it.name==sourceName && it!=HeartRateSource.IMPORTED_OBSERVER} ?: HeartRateSource.SAMSUNG_NOTIFICATION
    var notice by remember {mutableStateOf("")}
    var pendingStart by remember {mutableStateOf(false)}
    var connectionSettings by rememberSaveable {mutableStateOf(false)}
    var exportRequest by remember {mutableStateOf<HealthExportRequest?>(null)}
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {grants ->
        val requested=pendingStart; pendingStart=false
        if(requested && grants.values.all {it} && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            try {
                preferences.edit {putString("address",address.trim());putString("source",selectedSource.name)}
                RingObserverService.startFromUser(context,address.trim(),if(requestedInterval!=null)HeartRateSource.INDEPENDENT_RING else selectedSource,requestedInterval,resumeId)
            } catch(e:Exception){notice=e.message ?: "Could not start"}
        } else notice="Collection not started. Nearby devices and notifications are required."
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {uri ->
        val request=exportRequest; exportRequest=null
        if(uri!=null && request!=null) scope.launch {
            try {withContext(Dispatchers.IO) {
                requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use { writer ->
                    repository.export(request.start,request.end,request.csv,request.zone) {writer.write(it)}
                }
            }; notice="Export saved"} catch(c:CancellationException){throw c} catch(e:Exception){notice="Export failed: ${e.message}. A partial file may remain."}
        }
    }
    val import=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri ->
        if(uri!=null) scope.launch {
            try {val result=withContext(Dispatchers.IO) {
                val bytes=requireNotNull(context.contentResolver.openInputStream(uri)).use {input ->
                    val output=java.io.ByteArrayOutputStream()
                    val buffer=ByteArray(8192)
                    while(true) {val count=input.read(buffer);if(count<0)break;require(output.size()+count<=20*1024*1024){"Import exceeds 20 MiB"};output.write(buffer,0,count)}
                    output.toByteArray()
                }
                repository.importArchive(bytes)
            }; notice="Imported ${result.added}; already saved ${result.ignored}; rejected ${result.rejected}; incomplete tail ${result.partialTail}"}
            catch(c:CancellationException){throw c} catch(e:Exception){notice="Import failed: ${e.message}"}
        }
    }
    DisposableEffect(lifecycle) {
        val listener=androidx.lifecycle.LifecycleEventObserver {_,event -> if(event==Lifecycle.Event.ON_STOP) pendingStart=false }
        lifecycle.addObserver(listener); onDispose {pendingStart=false;lifecycle.removeObserver(listener)}
    }
    HealthScreen(repository, controls={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            if(daytime.owned || daytime.run!=null) {
                Text(daytime.status,style=MaterialTheme.typography.titleMedium)
                Text("Interval: ${daytime.run?.intervalMinutes ?: interval} minutes. Approximate timing.")
                daytime.nextAt?.let {Text("Next target: "+java.text.DateFormat.getTimeInstance().format(java.util.Date(it)))}
            }
            Text(state.status,style=MaterialTheme.typography.titleMedium)
            Text("${state.saved} readings saved in this session",style=MaterialTheme.typography.bodySmall)
            Text(sourceLabel(if(busy) state.source ?: selectedSource else selectedSource),style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={connectionSettings=!connectionSettings}) {Text(if(connectionSettings)"Hide connection settings" else "Connection settings")}
            if(connectionSettings) {
            OutlinedTextField(address,{address=it},label={Text("Ring Bluetooth address")},singleLine=true,enabled=!busy && !pendingStart,modifier=Modifier.fillMaxWidth())
            listOf(HeartRateSource.SAMSUNG_NOTIFICATION,HeartRateSource.STANDARD_BLE,HeartRateSource.INDEPENDENT_RING).forEach { candidate ->
                Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                    RadioButton(selected=selectedSource==candidate,enabled=!busy && !pendingStart,onClick={sourceName=candidate.name})
                    Text(sourceLabel(candidate),style=MaterialTheme.typography.bodyMedium)
                }
            }
            }
            Text("Daytime heart rate",style=MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                listOf(15,30,60).forEach {minutes -> FilterChip(selected=interval==minutes,onClick={interval=minutes},enabled=!busy && !pendingStart,label={Text("$minutes min")})}
            }
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Button(enabled=!busy && !pendingStart,onClick={
                    requestedInterval=interval;resumeId=null;pendingStart=true;notice=""
                    permissions.launch(buildList {if(Build.VERSION.SDK_INT>=31)add(Manifest.permission.BLUETOOTH_CONNECT);if(Build.VERSION.SDK_INT>=33)add(Manifest.permission.POST_NOTIFICATIONS)}.toTypedArray())
                }) {Text("Start daytime collection")}
                if(!busy && interrupted!=null)OutlinedButton(enabled=!pendingStart,onClick={
                    requestedInterval=interval;resumeId=interrupted.id;pendingStart=true
                    permissions.launch(buildList {if(Build.VERSION.SDK_INT>=31)add(Manifest.permission.BLUETOOTH_CONNECT);if(Build.VERSION.SDK_INT>=33)add(Manifest.permission.POST_NOTIFICATIONS)}.toTypedArray())
                }) {Text("Resume interrupted run")}
                if(daytime.owned)OutlinedButton(enabled=!daytime.working || daytime.run?.state==HealthRunState.ACTIVE,onClick={if(daytime.run?.state==HealthRunState.PAUSED)schedule.resume() else schedule.pause()}) {Text(if(daytime.run?.state==HealthRunState.PAUSED)"Resume" else "Pause")}
            }
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Button(enabled=!busy && !pendingStart,onClick={
                    requestedInterval=null;resumeId=null;pendingStart=true;notice=""
                    permissions.launch(buildList {if(Build.VERSION.SDK_INT>=31)add(Manifest.permission.BLUETOOTH_CONNECT);if(Build.VERSION.SDK_INT>=33)add(Manifest.permission.POST_NOTIFICATIONS)}.toTypedArray())
                }) {Text("Start manual observer")}
                OutlinedButton(enabled=busy,onClick={RingObserverService.stopFromUser(context,observer)}) {Text("Stop")}
                if(state.source==HeartRateSource.INDEPENDENT_RING && busy) {
                    OutlinedButton(enabled=state.canMeasure && !daytime.working && (!daytime.owned || daytime.run?.state==HealthRunState.ACTIVE),onClick={if(daytime.owned)schedule.measureOnce() else observer.measureHeartRate()}) {Text("Measure once")}
                }
            }
            Text("Daytime collection uses our direct connection and stores readings only on this phone. Keep Samsung's ring plugin disabled for direct mode. Timing may be delayed while idle; missed attempts stay visible. Experimental until longer screen-off trials pass.",style=MaterialTheme.typography.bodySmall)
            Text(if(daytime.owned || selectedSource==HeartRateSource.INDEPENDENT_RING)
                "Experimental direct connection. Samsung's ring plugin must be stopped separately. Uses the existing pairing; Measure once requests one reading. Gestures are not implemented."
                else "Saves notifications while you use other apps. It does not request measurements. Automatic daytime delivery is not yet verified.",style=MaterialTheme.typography.bodySmall)
        }
    }, onExport={start,end,csv,zone -> exportRequest=HealthExportRequest(start,end,csv,zone);export.launch("heart-rate-$start.${if(csv) "csv" else "jsonl"}")},
        onImport={import.launch(arrayOf("*/*"))}, onLegacyImport={scope.launch {
            try {val result=withContext(Dispatchers.IO) {
                val file=File(context.noBackupFilesDir,"ring-observer.jsonl")
                require(file.exists()) {"No earlier observer journal found"};require(file.length()<=20*1024*1024) {"Journal too large"}
                repository.importObserver(file.readBytes())
            };notice="Imported ${result.added}; already saved ${result.ignored}; rejected ${result.rejected}; incomplete tail ${result.partialTail}. Original journal preserved."}
            catch(c:CancellationException){throw c} catch(e:Exception){notice="Import failed: ${e.message}"}
        }},onDiagnostics=onDiagnostics,notice=notice,collectionActive=busy,initiallyManage=manage)
}
private data class HealthExportRequest(val start:Long,val end:Long,val csv:Boolean,val zone:String)
