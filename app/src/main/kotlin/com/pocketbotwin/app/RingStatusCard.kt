package com.pocketbotwin.app

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun RingStatusCard(root:AppCompositionRoot) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val ring by root.ringObserver.state.collectAsState()
    val day by root.healthSchedule.state.collectAsState()
    val owner by root.ringObserver.requests.owner.collectAsState()
    val sync by root.sleepSync.state.collectAsState()
    val latest by remember {root.health.observeDay(1,Long.MAX_VALUE,1)}.collectAsState(HealthDay())
    var details by remember {mutableStateOf(false)}
    var connecting by remember {mutableStateOf(false)}
    var notice by remember {mutableStateOf("")}
    LaunchedEffect(ring.canMeasure){if(ring.canMeasure)notice=""}
    fun reconnect() {
        scope.launch {
            connecting=true
            try {
                if(day.owned)root.healthSchedule.reconnect()
                else {
                    root.ringObserver.stop("Reconnecting at your request")
                    withTimeout(15000){root.ringObserver.state.first {!it.active};RingObserverService.busy.first {!it}}
                    val prefs=context.getSharedPreferences("health_collection",android.content.Context.MODE_PRIVATE)
                    RingObserverService.startFromUser(context,prefs.getString("address","")!!,HeartRateSource.INDEPENDENT_RING,15)
                }
                notice="Connection requested"
            }catch(c:CancellationException){throw c}catch(e:Exception){notice=e.message ?: "Reconnect failed"}
            finally {connecting=false}
        }
    }
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {grants->
        if(grants.values.all {it})reconnect() else notice="Allow Nearby devices and notifications to connect"
    }
    fun time(value:Long)=DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(value))
    Surface(color=MaterialTheme.colorScheme.surfaceVariant,shape=MaterialTheme.shapes.medium,modifier=Modifier.fillMaxWidth().padding(8.dp)) {
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Text("GALAXY RING",style=MaterialTheme.typography.titleMedium)
                Text(ring.battery?.let {"$it%"+if(ring.charging==true)" · charging" else ""} ?: "Battery —",style=MaterialTheme.typography.titleMedium)
            }
            val label=when {
                owner==HealthRequestKind.HISTORY -> "Downloading history"
                owner==HealthRequestKind.HEART_RATE -> "Measuring heart rate"
                ring.canMeasure && ring.worn==false -> "Connected · sensor reports off body"
                ring.canMeasure -> "Connected"
                day.run?.state==HealthRunState.PAUSED -> "Paused"
                ring.active -> "Connecting"
                day.owned -> "Waiting to reconnect"
                else -> "Collection stopped"
            }
            Text("$label · "+if(day.owned)"${day.run?.intervalMinutes ?: 15}-minute collection" else "Tap reconnect to start",style=MaterialTheme.typography.bodySmall)
            val reading=latest.samples.firstOrNull()
            Text(reading?.let {"Last BPM ${it.bpm} · ${time(it.receivedAt)}"} ?: "No saved heart-rate reading",style=MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(enabled=!connecting && owner==null && !day.working,onClick={
                    permissions.launch(buildList {if(Build.VERSION.SDK_INT>=31)add(Manifest.permission.BLUETOOTH_CONNECT);if(Build.VERSION.SDK_INT>=33)add(Manifest.permission.POST_NOTIFICATIONS)}.toTypedArray())
                }) {Text("Reconnect ring")}
                TextButton(onClick={details=!details}) {Text(if(details)"Hide status" else "Ring status")}
            }
            if(details) AlertDialog(onDismissRequest={details=false},title={Text("Ring status")},confirmButton={TextButton(onClick={details=false}){Text("Close")}},
                text={Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(ring.status,style=MaterialTheme.typography.bodySmall)
                Text("Wear report: "+when(ring.worn){true->"On finger";false->"Off body";null->"Unknown"})
                Text("Case battery: ${ring.caseBattery?.let {"$it%"} ?: "Not reported"}")
                Text("Firmware: ${ring.firmware ?: "Not reported"}")
                ring.statusAt?.let {Text("Battery updated ${time(it)}"+if(!ring.active)" · last known" else "")}
                ring.lastPacketAt?.let {Text("Last ring message ${time(it)}")}
                day.nextAt?.let {Text("Next BPM target ${time(it)}")}
                sync.lastSuccess?.let {Text("History downloaded ${time(it)}")}
                Text(sync.message,style=MaterialTheme.typography.bodySmall)
                Text("Android may delay targets while idle. Missing readings are shown as gaps.",style=MaterialTheme.typography.bodySmall)
                HealthFetchCard(root)
            }})
            if(notice.isNotBlank())Text(notice,style=MaterialTheme.typography.labelSmall)
        }
    }
}
