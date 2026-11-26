package com.pocketbotwin.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.pocketbotwin.core.model.SleepRecord
import com.pocketbotwin.feature.health.SleepArchive
import com.pocketbotwin.feature.health.SleepScreen
import kotlinx.coroutines.*

@Composable fun SleepRoute(root:AppCompositionRoot) {
    val repository=root.health.sleep
    val sync by root.sleepSync.state.collectAsState()
    val analysis by root.sleepAnalysis.state.collectAsState()
    val ring by root.ringObserver.state.collectAsState()
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var bedtime by remember(sync.window) {mutableStateOf(sync.window.bedtime.toString())}
    var wakeTime by remember(sync.window) {mutableStateOf(sync.window.wake.toString())}
    var windowError by remember {mutableStateOf<String?>(null)}
    var notice by remember {mutableStateOf("")}
    var busy by remember {mutableStateOf(false)}
    var pending by remember {mutableStateOf<List<SleepRecord>?>(null)}
    var exportRequest by remember {mutableStateOf<Triple<Long,Long,Boolean>?>(null)}
    val analysisImport=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri ->
        if(uri!=null)scope.launch {
            busy=true
            try {requireNotNull(context.contentResolver.openInputStream(uri)).use {root.sleepAnalysis.importPack(it)};notice="Private model/reference pack imported"}
            catch(c:CancellationException){throw c}catch(e:Exception){notice="Analysis pack import failed: ${e.message}"}
            finally{busy=false}
        }
    }
    val import=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri ->
        if(uri!=null)scope.launch {
            busy=true
            try {
                pending=withContext(Dispatchers.IO) {
                    val bytes=requireNotNull(context.contentResolver.openInputStream(uri)).use { stream ->
                        val output=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
                        while(true){val count=stream.read(buffer);if(count<0)break;require(output.size()+count<=20*1024*1024){"Archive exceeds 20 MiB"};output.write(buffer,0,count)}
                        output.toByteArray()
                    }
                    SleepArchive.parse(bytes)
                }
            }catch(c:CancellationException){throw c}catch(e:Exception){notice="Import preview failed: ${e.message}. Use a Pocket Botwin sleep JSONL archive."}
            finally {busy=false}
        }
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {uri ->
        val request=exportRequest;exportRequest=null
        if(uri!=null && request!=null)scope.launch {
            busy=true
            try {withContext(Dispatchers.IO) {
                requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use {writer -> repository.exportSleep(request.first,request.second,request.third){writer.write(it)} }
            };notice="Sleep export saved"}
            catch(c:CancellationException){throw c}catch(e:Exception){notice="Export failed: ${e.message}. Partial output may remain."}
            finally {busy=false}
        }
    }
    SleepScreen(repository,notice,busy || sync.running || analysis.running,syncControls={
        Text(sync.message)
        Text("Experimental direct download. Original packets are saved before acknowledgment. Start daytime collection on Heart rate to connect.",style=MaterialTheme.typography.bodySmall)
        Button(enabled=ring.canMeasure && !sync.running && !busy && !analysis.running,onClick={root.sleepSync.sync()}) {Text("Sync sleep now")}
        if(sync.running)TextButton(onClick={root.sleepSync.cancel()}) {Text("Cancel sleep sync")}
        TextButton(enabled=!sync.running && !busy && !analysis.running,onClick={root.sleepSync.recoverSaved()}){Text("Recover saved downloads")}
        androidx.compose.foundation.layout.Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            Switch(checked=sync.automatic,onCheckedChange={root.sleepSync.setAutomatic(it)})
            Text("Automatic history refresh while collection is active")
        }
        Text("Preferred sleep window (24-hour time)",style=MaterialTheme.typography.titleSmall)
        OutlinedTextField(value=bedtime,onValueChange={bedtime=it},label={Text("Bedtime HH:mm")},singleLine=true)
        OutlinedTextField(value=wakeTime,onValueChange={wakeTime=it},label={Text("Wake HH:mm")},singleLine=true)
        TextButton(onClick={
            runCatching {
                require(Regex("[0-9]{2}:[0-9]{2}").matches(bedtime) && Regex("[0-9]{2}:[0-9]{2}").matches(wakeTime)) {"Use HH:mm in 24-hour time"}
                root.sleepSync.setWindow(com.pocketbotwin.adapter.ring.SleepWindow(java.time.LocalTime.parse(bedtime),java.time.LocalTime.parse(wakeTime)))
            }.onSuccess{windowError=null;notice="Sleep download preference saved"}.onFailure{windowError=it.message ?: "Invalid time"}
        }){Text("Save sleep window")}
        windowError?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        Text("Checks for new history every 15 minutes, including overnight. Unlocking the phone or opening Health requests an earlier refresh. Downloads wait for a free connection and avoid upcoming heart-rate readings. The preferred sleep window does not trim records or exclude naps.",style=MaterialTheme.typography.bodySmall)
        sync.lastSuccess?.let {Text("Last completed sync: "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it)))}
        Text(analysis.message)
        Text("Experimental local stages use a reconstructed pipeline and privately supplied Samsung-trained weights. Imported references remain separate. No Samsung service is required.",style=MaterialTheme.typography.bodySmall)
        Button(enabled=!busy && !sync.running && !analysis.running,onClick={analysisImport.launch(arrayOf("application/zip","application/octet-stream"))}){Text("Import private analysis pack")}
        Button(enabled=analysis.ready && !busy && !sync.running && !analysis.running,onClick={root.sleepAnalysis.analyze()}){Text("Analyze saved sleep data")}
    },onImport={import.launch(arrayOf("*/*"))},
        onExport={start,end,csv -> exportRequest=Triple(start,end,csv);export.launch("sleep-$start.${if(csv) "csv" else "jsonl"}")},
        onDelete={id ->scope.launch {
            busy=true
            try {repository.deleteSleep(id);notice="Record and its saved revisions deleted"}
            catch(c:CancellationException){throw c}catch(e:Exception){notice="Delete failed: ${e.message}"}
            finally {busy=false}
        }})
    pending?.let { records ->
        val preview=remember(records){SleepArchive.preview(records)}
        AlertDialog(onDismissRequest={pending=null},title={Text("Import sleep history?")},
            text={Text("${preview.count} records, ${preview.oldest} through ${preview.latest}. Sources: ${preview.sources.joinToString()}. Existing identical records will be skipped; changed revisions remain separate. Previously deleted records stay deleted. This imports history only and starts no ring commands.")},
            confirmButton={TextButton(onClick={pending=null;scope.launch {
                busy=true
                try {val report=withContext(Dispatchers.IO){repository.importSleep(records)};notice="Imported ${report.added}; duplicates ${report.duplicate}; previously deleted ${report.deleted}."}
                catch(c:CancellationException){throw c}catch(e:Exception){notice="Import interrupted: ${e.message}. Earlier chunks may be saved; retry safely."}
                finally {busy=false}
            }}){Text("Import")}},dismissButton={TextButton(onClick={pending=null}){Text("Cancel")}})
    }
}
