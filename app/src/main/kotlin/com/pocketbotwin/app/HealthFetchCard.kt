package com.pocketbotwin.app

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.model.HeartRateSource
import java.time.*
import java.time.format.DateTimeFormatter

@Composable internal fun HealthFetchCard(root:AppCompositionRoot) {
    val context=LocalContext.current
    val state by root.healthFetch.state.collectAsState()
    var expanded by remember {mutableStateOf(false)}
    var notice by remember {mutableStateOf("")}
    fun fetch() {
        try {
            if(!root.ringObserver.state.value.active && !RingObserverService.busy.value) {
                val prefs=context.getSharedPreferences("health_collection",android.content.Context.MODE_PRIVATE)
                RingObserverService.startFromUser(context,prefs.getString("address","")!!,HeartRateSource.INDEPENDENT_RING)
            }
            root.healthFetch.start();expanded=true;notice=""
        } catch(e:Exception){notice="Could not start fetch: ${e.message}"}
    }
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {grants ->if(grants.values.all {it})fetch() else notice="Nearby devices and notifications are needed for direct collection."}
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Button(enabled=!state.running,onClick={permissions.launch(buildList {if(Build.VERSION.SDK_INT>=31)add(Manifest.permission.BLUETOOTH_CONNECT);if(Build.VERSION.SDK_INT>=33)add(Manifest.permission.POST_NOTIFICATIONS)}.toTypedArray())}) {Text(if(state.running) "Fetching…" else "Fetch readings")}
        if(state.running) TextButton(onClick={root.healthFetch.cancel()}) {Text("Cancel")}
        else TextButton(onClick={expanded=!expanded}) {Text("Results")}
    }
    if(notice.isNotBlank())Text(notice,style=MaterialTheme.typography.bodySmall)
    if(expanded) AlertDialog(onDismissRequest={expanded=false},title={Text("Fetch readings")},text={
        androidx.compose.foundation.lazy.LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp)) {
            item {Text(state.message);if(state.running)LinearProgressIndicator(Modifier.fillMaxWidth())}
            items(state.results.size) {index ->val row=state.results[index]
                Text(row.name,style=MaterialTheme.typography.titleMedium)
                FetchReadingValue(root,row)
                row.measuredAt?.let {Text("${row.status} · "+Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MMM d, HH:mm:ss")),style=MaterialTheme.typography.labelSmall)}
                if(row.detail.isNotBlank())Text(row.detail,style=MaterialTheme.typography.bodySmall)
            }
            item {Text("Oxygen, temperature, HRV, respiration and stress are stored history, not fresh spot checks. Blood pressure is unsupported.",style=MaterialTheme.typography.bodySmall)}
        }
    },confirmButton={TextButton(onClick={expanded=false}) {Text("Close")}},dismissButton={if(state.running)TextButton(onClick={root.healthFetch.cancel()}) {Text("Cancel fetch")}})
}

/** Resolve references against live repositories so deleted readings disappear from old fetch results. */
@Composable private fun FetchReadingValue(root:AppCompositionRoot,row:FetchMetricResult) {
    val time=row.measuredAt
    if(time==null || row.identity==null || row.kind==null) {Text(row.status);return}
    if(row.kind=="live_bpm") {
        val day by remember(row.identity,time) {root.health.observeDay(time,time+1,1000)}.collectAsState(initial=null)
        Text(day?.samples?.firstOrNull {it.id==row.identity}?.bpm?.let {"$it bpm"} ?: if(day==null) "Loading saved reading" else "Reading removed or unavailable")
    } else {
        val range by remember(row.identity,time) {root.health.metrics.observeMetricKind(row.kind,time,time+1)}.collectAsState(initial=null)
        val reading=range?.observations?.firstOrNull {it.identity==row.identity}
        Text(reading?.let {"%.2f %s".format(it.value,it.unit ?: "")} ?: if(range==null) "Loading saved reading" else "Reading removed or unavailable")
    }
}
