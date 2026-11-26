package com.pocketbotwin.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.material3.*
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.platform.LocalContext
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.health.*
import kotlinx.coroutines.*
import java.time.ZoneId
import java.util.UUID

@Composable internal fun BodyCompositionRoute(root:AppCompositionRoot) {
    val context=LocalContext.current;val scope=rememberCoroutineScope();val store=root.bodyComposition
    var state by remember {mutableStateOf(BodyCompositionState())};var notice by remember {mutableStateOf("")}
    val live by root.scale.state.collectAsState()
    val bluetoothPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){grants->
        if(grants.values.all {it})root.scale.scan() else root.scale.message("Nearby devices permission is needed to connect your scale")
    }
    var autoAttempted by remember {mutableStateOf(false)}
    LaunchedEffect(state.preferences.autoConnect,state.profile?.id) {
        if(!autoAttempted && state.preferences.autoConnect && state.profile!=null && root.scale.permitted()) {
            autoAttempted=true;root.scale.scan()
        }
    }
    var exportCsv by remember {mutableStateOf(false)}
    fun action(block:suspend ()->Unit){scope.launch {try {block()}catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message?:"Could not save scale data"}}}
    LaunchedEffect(store) {try {store.observe().collect {state=it}}catch(c:CancellationException){throw c}catch(e:Exception){notice="Scale storage unavailable: ${e.message}"}}
    val notificationPermission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ granted->action {
        ScaleReminders(context,store).refresh()
        notice=if(granted) "Weigh-in reminder enabled" else "Reminder saved, but notifications are disabled. Enable notifications in Android settings to receive it."
    }}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")){uri->if(uri!=null)action {
        val snapshot=BodyArchive.snapshot(store.snapshot(),System.currentTimeMillis())
        withContext(Dispatchers.IO){context.contentResolver.openOutputStream(uri,"wt")!!.bufferedWriter().use {it.write(if(exportCsv)BodyArchive.csv(snapshot) else BodyArchive.json(snapshot))}}
        notice="Export saved. Personal notes and raw packets were excluded."
    }}
    BodyCompositionPanel(state,live.status,live.busy,notice,BodyActions(
        profile={p->action {store.saveProfile(p)}},preferences={p->action {store.preferences(p);ScaleReminders(context,store).refresh()
            if(p.reminderTime!=null && android.os.Build.VERSION.SDK_INT>=33 && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED) notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)}},
        goals={g->action {store.goals(g)}},circumference={c->action {store.circumference(c)}},deleteCircumference={id->action {store.deleteCircumference(id)}},
        notes={id,n->action {store.updateNotes(id,n)}},delete={id->action {store.delete(id)}},
        manual={kg->action {val p=state.profile?:error("Select a profile first");val now=System.currentTimeMillis()
            store.save(basicBodyMeasurement(ScaleObservation(UUID.randomUUID().toString(),"Manual entry","Manual",now,now,ZoneId.systemDefault().id,kg,true,decoder="manual-weight-v1",source=BodySource.MANUAL),p));notice="Manual weight saved; not a scale capture"
        }},connect={if(root.scale.permitted())root.scale.scan() else bluetoothPermission.launch(if(android.os.Build.VERSION.SDK_INT>=31)arrayOf(android.Manifest.permission.BLUETOOTH_SCAN,android.Manifest.permission.BLUETOOTH_CONNECT) else arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION))},stop={root.scale.stop()},
        export={csv->exportCsv=csv;export.launch(if(csv)"pocket-body-composition.csv" else "pocket-body-composition.json")}
    ))
    if(live.candidates.isNotEmpty())AlertDialog(onDismissRequest={root.scale.stop()},title={Text("Choose your scale")},text={Column {
        live.candidates.forEach {candidate->TextButton(onClick={root.scale.connect(candidate)}){Text("${candidate.name} - ${candidate.address.takeLast(5)} (${candidate.rssi} dBm)")}}
    }},confirmButton={},dismissButton={TextButton(onClick={root.scale.stop()}){Text("Cancel")}})
}
