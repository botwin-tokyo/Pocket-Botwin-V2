package com.pocketbotwin.app

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.designsystem.SectionHeader
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

@Composable
fun BloodPressureRoute(controller:BloodPressureController) {
    val state by controller.state.collectAsState()
    val history by controller.store.state.collectAsState()
    var editing by remember {mutableStateOf<BloodPressureReading?>(null)}
    val permissions=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if(controller.permitted())controller.sync()
    }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item {SectionHeader("Blood pressure","iHealth Track Pro · KN-550LT",compact=true)}
        item {ClippedPanel(Modifier.fillMaxWidth()) {
            Text(state.message,style=MaterialTheme.typography.titleMedium)
            Text("Tap Sync monitor, then press the monitor’s list/memory button. Saved readings transfer without running another test.")
            if(state.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(onClick=controller::stop){Text("Stop sync")}
            } else Button(onClick={
                if(controller.permitted())controller.sync() else permissions.launch(
                    if(Build.VERSION.SDK_INT>=31)arrayOf(Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT)
                    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
            }){Text("Sync monitor")}
            state.candidates.forEach {candidate ->
                OutlinedButton(onClick={controller.sync(candidate)},enabled=!state.busy){Text("Track Pro · ${candidate.address.takeLast(5)}")}
            }
            history.clockVerifiedAt?.let {Text("Monitor clock verified ${bpTime(it)}",style=MaterialTheme.typography.bodySmall)}
            Text("Each sync checks and sets the monitor’s clock to your phone’s local time. Saved readings join your configured Health Journal midnight upload. No iHealth account or telemetry.",style=MaterialTheme.typography.bodySmall)
        }}
        if(history.readings.isEmpty())item {Text("No saved readings yet. Your monitor’s memory is kept intact during sync.")}
        items(history.readings,key={it.id}) {reading ->
            ClippedPanel(Modifier.fillMaxWidth()) {
                Text("${reading.systolic} / ${reading.diastolic}",style=MaterialTheme.typography.headlineLarge)
                Text("mmHg · Pulse ${reading.pulse} bpm",style=MaterialTheme.typography.titleMedium)
                Text(reading.measuredAt?.let {bpTime(it)}?:"Measurement date needs confirmation")
                if(reading.measuredAt==null)Text("The monitor’s saved date was not verified. Received ${bpTime(reading.receivedAt)}.",style=MaterialTheme.typography.bodySmall)
                if(reading.timeQuality=="user_confirmed")Text("Date confirmed by you",style=MaterialTheme.typography.bodySmall)
                val flags=buildList {
                    if(reading.bodyMovement)add("Movement detected")
                    if(reading.cuffLoose)add("Loose cuff detected")
                    if(reading.irregularHeartbeat)add("Irregular heartbeat flag")
                }
                if(flags.isNotEmpty())Text("Monitor flags: "+flags.joinToString(" · "))
                TextButton(onClick={editing=reading}){Text(if(reading.measuredAt==null)"Confirm measurement date" else "Edit measurement date")}
            }
        }
    }
    editing?.let {reading ->
        var value by remember(reading.id) {mutableStateOf(reading.measuredAt?.let {Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(bpEditFormat)}?:"")}
        var error by remember(reading.id) {mutableStateOf<String?>(null)}
        AlertDialog(onDismissRequest={editing=null},title={Text("Measurement date")},text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Enter when you took this measurement in ${ZoneId.systemDefault().id}. The original monitor timestamp is preserved.")
            OutlinedTextField(value,{value=it;error=null},label={Text("YYYY-MM-DD HH:mm")},singleLine=true,isError=error!=null)
            error?.let {Text(it,color=MaterialTheme.colorScheme.error)}
        }},confirmButton={TextButton(onClick={
            try {controller.store.confirmTime(reading.id,LocalDateTime.parse(value.trim(),bpEditFormat));editing=null}
            catch(_:java.time.format.DateTimeParseException){error="Enter a valid date and time: YYYY-MM-DD HH:mm"}
            catch(e:Exception){error=e.message?:"Could not save date"}
        }){Text("Save date")}},dismissButton={TextButton(onClick={editing=null}){Text("Cancel")}})
    }
}
private val bpEditFormat=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT)
private fun bpTime(at:Long)=Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MMM d, yyyy · h:mm a"))
