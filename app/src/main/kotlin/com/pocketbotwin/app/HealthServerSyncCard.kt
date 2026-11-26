package com.pocketbotwin.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable fun HealthServerSyncCard(controller:HealthServerSyncController) {
    val state by controller.state.collectAsState()
    val context=LocalContext.current;val scope=rememberCoroutineScope()
    var importMessage by remember {mutableStateOf<String?>(null)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri ->
        if(uri!=null)scope.launch {
            importMessage="Checking health server connection"
            try {
                val text=withContext(Dispatchers.IO) {requireNotNull(context.contentResolver.openInputStream(uri)).use {input ->
                    val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(4096)
                    while(true){val n=input.read(buffer);if(n<0)break;require(out.size()+n<=32768);out.write(buffer,0,n)}
                    val content=out.toString("UTF-8")
                    if(content.trimStart().startsWith("{"))content else Regex("```json\\s*([\\s\\S]*?)```").find(content)?.groupValues?.get(1)?:error("No configuration JSON")
                }}
                controller.configure(text);importMessage="Connection saved securely"
            }catch(c:CancellationException){throw c}catch(_:Exception){importMessage="Could not verify configuration. Check the private file and connection."}
        }
    }
    LaunchedEffect(controller){controller.refresh()}
    HealthServerSyncPanel(state,controller::send,{picker.launch(arrayOf("application/json","text/plain","text/markdown","application/octet-stream"))},controller::resendQuarantined,importMessage,controller::automatic)
}

@Composable internal fun HealthServerSyncPanel(state:HealthServerSyncUi,onSync:()->Unit,onConfigure:()->Unit,onResend:()->Unit,notice:String?=null,onAutomatic:(Boolean)->Unit={}) {
    var details by rememberSaveable {mutableStateOf(false)}
    var confirmResend by remember {mutableStateOf(false)}
    Card(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=4.dp)) {
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Text("Health server",style=MaterialTheme.typography.titleMedium)
            Text("Daily collection: ${com.pocketbotwin.adapter.healthserver.HealthExportDay.previous()} (UTC)",style=MaterialTheme.typography.bodySmall)
            Text(state.message,style=MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Button(onClick=onSync,enabled=state.configured && !state.busy){Text(if(state.busy)"Syncing health stats…" else "Health Server Sync")}
                TextButton(onClick={details=!details}){Text(if(details)"Hide details" else "Details")}
            }
            if(!state.configured)TextButton(onClick=onConfigure){Text("Connect health server")}
            if(details)Column(Modifier.heightIn(max=230.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                Text(state.host,style=MaterialTheme.typography.bodySmall)
                Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                    Switch(checked=state.automatic,onCheckedChange=onAutomatic,enabled=state.configured && !state.busy)
                    Text("Automatic midnight sync")
                }
                Text("Scheduled at midnight in UTC; sent when Android and the network permit.",style=MaterialTheme.typography.bodySmall)
                if(state.ready==false)Text("Server reports intake is not ready for clinical acceptance. Sent records may be quarantined.",style=MaterialTheme.typography.bodySmall)
                Text("Pending batches: ${state.pending}")
                Text("All receipts: ${state.accepted} accepted or duplicate · ${state.quarantined} quarantined · ${state.rejected} errors",style=MaterialTheme.typography.bodySmall)
                fun display(time:Long)=if(time==0L)"None yet" else java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT).format(java.util.Date(time))
                Text("Last attempt: ${display(state.lastAttempt)}",style=MaterialTheme.typography.bodySmall)
                if(state.automatic)Text("Next midnight target: ${display(state.nextAt)}",style=MaterialTheme.typography.bodySmall)
                Text("Last terminal receipt: ${display(state.lastReceipt)}",style=MaterialTheme.typography.bodySmall)
                Text("Last accepted: ${display(state.lastAccepted)}",style=MaterialTheme.typography.bodySmall)
                state.coverage.forEach {(category,count)->Text("$category: $count",style=MaterialTheme.typography.bodySmall)}
                state.reasons.forEach {(reason,count)->Text("$count · $reason",style=MaterialTheme.typography.bodySmall)}
                if(state.quarantined+state.rejected>0)TextButton(onClick={confirmResend=true},enabled=!state.busy){Text("Retry outstanding uploads")}
                TextButton(onClick=onConfigure,enabled=!state.busy){Text("Import connection configuration")}
            }
            notice?.let {Text(it,style=MaterialTheme.typography.bodySmall)}
        }
    }
    if(confirmResend)AlertDialog(onDismissRequest={confirmResend=false},title={Text("Retry outstanding uploads?")},
        text={Text("Previously failed or quarantined uploads will be queued for another attempt.")},
        confirmButton={TextButton(onClick={confirmResend=false;onResend()}){Text("Resend")}},dismissButton={TextButton(onClick={confirmResend=false}){Text("Cancel")}})
}
