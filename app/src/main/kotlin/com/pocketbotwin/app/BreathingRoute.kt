package com.pocketbotwin.app

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.model.*
import com.pocketbotwin.adapter.spirometer.mir.*
import com.pocketbotwin.feature.breathing.*
import com.pocketbotwin.core.designsystem.ClippedPanel
import kotlinx.coroutines.*
import java.time.ZoneId

@Composable fun BreathingRoute(root:AppCompositionRoot,incoming:Uri?=null,onConsumed:()->Unit={}) {
    val controller=root.breathing;val context=LocalContext.current;val scope=rememberCoroutineScope();val notice by controller.notice.collectAsState()
    val openSession by controller.openSession.collectAsState()
    var reminderStatus by remember {mutableStateOf(BreathReminders(context,controller.store).deliveryStatus())}
    var preview by remember {mutableStateOf<BreathImport?>(null)};var pendingText by remember {mutableStateOf<String?>(null)};var sourceZone by rememberSaveable {mutableStateOf(ZoneId.systemDefault().id)}
    var export by remember {mutableStateOf<Triple<List<String>,Boolean,String>?>(null)};var exporting by remember {mutableStateOf<Job?>(null)}
    fun parse(text:String){try {preview=MirCsv.parse(text,ZoneId.of(sourceZone))}catch(e:Exception){controller.setNotice("Import not changed: ${e.message}")}}
    fun read(uri:Uri){scope.launch {try {
        require(uri.scheme=="content"){"Choose a document from Android's file picker"}
        val text=withContext(Dispatchers.IO){requireNotNull(context.contentResolver.openInputStream(uri)).use {stream->val buffer=ByteArray(8192);val out=java.io.ByteArrayOutputStream();while(true){val n=stream.read(buffer);if(n<0)break;require(out.size()+n<=20_000_000){"CSV exceeds 20 MB"};out.write(buffer,0,n)};out.toString("UTF-8")}}
        pendingText=text;parse(text)
    }catch(e:Exception){controller.setNotice("Could not read import: ${e.message}")}}}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){it?.let(::read)}
    val writer=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->val request=export;if(uri!=null&&request!=null){exporting=scope.launch {try {withContext(Dispatchers.IO){requireNotNull(context.contentResolver.openOutputStream(uri)).use {BreathExport.write(controller.store,request.first,request.second,request.third,it,controller::setNotice)}}}catch(e:CancellationException){controller.setNotice("Export cancelled; delete any partial output file");throw e}catch(e:Exception){controller.setNotice("Export incomplete: ${e.message}")}finally {exporting=null}}}}
    val notifications=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){reminderStatus=BreathReminders(context,controller.store).deliveryStatus();controller.action {BreathReminders(context,controller.store).refresh()}}
    LaunchedEffect(incoming){incoming?.let {read(it);onConsumed()}}
    LaunchedEffect(Unit){controller.action {BreathReminders(context,controller.store).refresh()}}
    BreathingScreen(controller.store,notice,openSession,onOpened={controller.openSession.value=null},onImport={picker.launch(arrayOf("text/*","application/octet-stream","application/vnd.ms-excel"))},onExport={ids,notes,format->export=Triple(ids,notes,format);writer.launch("breathing-${System.currentTimeMillis()}.${if(format=="PDF")"pdf" else "zip"}")},onRemindersChanged={if(Build.VERSION.SDK_INT>=33)notifications.launch(Manifest.permission.POST_NOTIFICATIONS) else controller.action {BreathReminders(context,controller.store).refresh()}},reminderStatus=reminderStatus,live={BreathLive(controller)})
    preview?.let {p->AlertDialog(onDismissRequest={preview=null;pendingText=null},title={Text("Review MIR import")},text={Column {Text("${p.sessions.size} sessions • ${p.warnings.size} rejected rows");Text("MIR session exports may include selected curves rather than every trial.");OutlinedTextField(sourceZone,{sourceZone=it},label={Text("Source timezone")});TextButton(onClick={pendingText?.let(::parse)}){Text("Reparse with timezone")};p.warnings.take(5).forEach {Text(it)}}},confirmButton={Button(enabled=p.sessions.isNotEmpty(),onClick={controller.action {val count=controller.store.importSessions(p.sessions);controller.setNotice("Imported $count sessions; ${p.sessions.size-count} duplicates skipped; ${p.warnings.size} rows rejected");preview=null;pendingText=null}}){Text("Import sessions")}},dismissButton={TextButton(onClick={preview=null;pendingText=null}){Text("Cancel")}})}
    if(exporting!=null)AlertDialog(onDismissRequest={},title={Text("Exporting charts")},text={Text(notice)},confirmButton={TextButton(onClick={exporting?.cancel()}){Text("Cancel export")}})
}

@Composable private fun BreathLive(controller:BreathingController) {
    val state by controller.transport.state.collectAsState()
    var turbine by rememberSaveable {mutableStateOf<String?>(null)}
    var newSession by rememberSaveable {mutableStateOf(true)}
    var busy by remember {mutableStateOf(false)}
    var prepare by remember {mutableStateOf(false)}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){grants->
        if(grants.values.all {it})controller.action {controller.transport.scan()}
        else controller.setNotice("Nearby devices permission is needed to find your spirometer")
    }
    val trials=(state.trials+listOfNotNull(state.currentTrial)).associateBy {it.id}.values.map(::breathTrial)
    val complete=state.currentTrial?.complete==true
    val receiving=state.currentTrial?.flowVolume?.isNotEmpty()==true
    val connected=state.device!=null&&state.status!="Disconnected"
    val heading=when {
        state.recording&&!state.captureAccepted->"STARTING DEVICE - WAIT"
        state.recording&&complete->"RESULT RECEIVED"
        state.recording&&receiving->"CAPTURING YOUR BREATH"
        state.recording->"CAPTURE ON - READY TO BLOW"
        complete->"TEST SAVED"
        connected->"READY TO PREPARE"
        busy->"CONNECTING - PLEASE WAIT"
        else->"STEP 1 - CONNECT"
    }
    val instruction=when {
        state.recording&&!state.captureAccepted->"Do not blow yet. Waiting for the spirometer to accept Start."
        state.recording&&complete->"You can relax. Finishing capture and saving your charts."
        state.recording&&receiving->"Airflow data is arriving. Continue your maneuver as instructed; do not watch a timer to decide when to stop."
        state.recording->"Capture is running. Take a full breath in, seal your lips around the mouthpiece, then blow out hard and fully. Keep your tongue clear and do not block the turbine."
        complete->"Your result is stored on this phone. Review the curves and add your personal notes below."
        connected->"Sit or stand upright. Check the mouthpiece and turbine are fitted. Choose the turbine below, then tap Prepare test for the instructions."
        busy->"Keep the spirometer nearby. No measurement has started."
        else->"Find your spirometer and select it. No measurement starts until you explicitly tap Start capture."
    }
    Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        ClippedPanel(Modifier.fillMaxWidth()) {
            Text(heading,style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.primary)
            Text(instruction,style=MaterialTheme.typography.bodyMedium)
            if(state.recording)Button(onClick={controller.action {controller.stop()}},modifier=Modifier.fillMaxWidth()){Text("Stop now & save what was captured")}
            else if(complete)Button(onClick=controller::reviewLatest,modifier=Modifier.fillMaxWidth()){Text("Review saved result & add notes")}
        }
        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(bottom=24.dp)) {
            if(!state.recording)item {
                ClippedPanel(Modifier.fillMaxWidth()) {
                    state.error?.let {Text(it,color=MaterialTheme.colorScheme.error)}
                    state.device?.let {d->Text("${d.name} - ${d.model} - battery ${d.battery?.let {"$it%"}?:"unknown"}",style=MaterialTheme.typography.bodySmall)}
                    if(!connected)OutlinedButton(enabled=!state.scanning&&!busy,onClick={permission.launch(if(Build.VERSION.SDK_INT>=31)arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))},modifier=Modifier.fillMaxWidth()){Text(if(state.scanning)"Finding spirometer..." else "Find / reconnect spirometer")}
                    if(connected) {
                        Text("Turbine fitted to your device")
                        Row {MirTurbine.entries.forEach {kind->FilterChip(selected=turbine==kind.name,onClick={turbine=kind.name},label={Text(kind.name.lowercase().replaceFirstChar {it.uppercase()})})}}
                        if(trials.isNotEmpty())Row {Checkbox(newSession,{newSession=it});Text("Start a separate session",Modifier.padding(top=12.dp))}
                        Button(enabled=state.device?.fvcPlusEnabled==true&&turbine!=null&&!busy,onClick={prepare=true},modifier=Modifier.fillMaxWidth()){Text(if(complete)"Prepare another test" else "Prepare test")}
                        TextButton(onClick={controller.action {controller.transport.disconnect()}}){Text("Disconnect spirometer")}
                    }
                }
            }
            if(!connected&&!state.recording)items(state.candidates,key={it.address}) {candidate->
                OutlinedButton(enabled=!busy,onClick={busy=true;controller.action {try {controller.transport.connect(candidate)}finally {busy=false}}},modifier=Modifier.fillMaxWidth()){Text("Connect ${candidate.name}")}
            }
            if(state.recording||trials.isNotEmpty())item {
                BreathCharts(trials.takeLast(5),selected=(trials.takeLast(5).size-1).coerceAtLeast(0))
                trials.lastOrNull()?.let {t->MetricsTable(t.metrics);Text(t.quality);t.warnings.forEach {Text(it,style=MaterialTheme.typography.bodySmall)}}
            }
            item {Text("Stop if you feel unwell. A captured result is not a diagnosis or a guarantee of an acceptable maneuver.",style=MaterialTheme.typography.bodySmall)}
        }
    }
    if(prepare)AlertDialog(onDismissRequest={prepare=false},title={Text("Before you start")},text={Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Text("1 - Sit or stand upright. Keep your neck straight. Fit the mouthpiece and keep your hand clear of the turbine.")
        Text("2 - Tap Start capture below. Wait for CAPTURE ON before blowing; the app first checks that the device accepted Start.")
        Text("3 - Take a full breath in. Seal your lips around the mouthpiece beyond your teeth, keep your tongue clear, then blow out hard and fully.")
        Text("When a complete result arrives, the app stops and saves automatically. Stop now is always available. Do not repeat until you are ready.")
    }},confirmButton={Button(onClick={prepare=false;busy=true;controller.action {try {controller.start(MirTurbine.valueOf(turbine!!),newSession);newSession=false}finally {busy=false}}}){Text("I'm ready - Start capture")}},dismissButton={TextButton(onClick={prepare=false}){Text("Not yet")}})
}
