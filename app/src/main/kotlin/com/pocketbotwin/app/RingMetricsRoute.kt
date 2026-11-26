package com.pocketbotwin.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.material3.*
import androidx.compose.ui.platform.LocalContext
import com.pocketbotwin.feature.health.HealthMetricsScreen
import kotlinx.coroutines.*

@Composable
internal fun RingMetricsRoute(root:AppCompositionRoot,kinds:Set<String>?=null) {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var request by remember {mutableStateOf<Pair<Long,Long>?>(null)}
    var notice by remember {mutableStateOf("")}
    val sync by root.sleepSync.state.collectAsState()
    var exporting by remember {mutableStateOf(false)}
    var toolsVisible by remember {mutableStateOf(false)}
    var packKind by remember {mutableStateOf("health")}
    val packImport=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {uri ->
        if(uri!=null) scope.launch {
            exporting=true
            try {withContext(Dispatchers.IO) {
                val temporary=java.io.File.createTempFile("health-pack-",".apk",context.cacheDir)
                try {
                    requireNotNull(context.contentResolver.openInputStream(uri)).use {input ->
                        temporary.outputStream().use {output ->
                            val buffer=ByteArray(65536);var total=0L
                            while(true) {val count=input.read(buffer);if(count<0)break;total+=count;require(total<=1_000_000_000L){"APK exceeds size limit"};output.write(buffer,0,count)}
                        }
                    }
                    if(packKind=="oxygen") NativeHealthPack.importSpO2(context,temporary)
                    else {NativeTemperaturePack.importPack(context,temporary);NativeSleepScore.importPack(context,temporary)}
                } finally {temporary.delete()}
            };notice="Verified private algorithms imported. Replay saved downloads to process existing records."}
            catch(c:CancellationException){throw c}
            catch(e:Exception){notice="Private algorithm import failed: ${e.message}"}
            finally {exporting=false}
        }
    }
    val originals=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {uri ->
        if(uri!=null) scope.launch {
            exporting=true
            try {val count=withContext(Dispatchers.IO) {
                requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).use {RingArchiveExport.export(context,it)}
            };notice="Exported $count original payloads with hashes. Originals retained on phone."}
            catch(c:CancellationException){throw c}
            catch(e:Exception){notice="Original export failed: ${e.message}. A partial file may remain."}
            finally {exporting=false}
        }
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {uri ->
        val selected=request;request=null
        if(uri!=null && selected!=null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use {writer ->
                        root.health.metrics.exportMetrics(selected.first,selected.second) {writer.write(it)}
                    }
                };notice="Export saved, including source and validation status."
            } catch(c:CancellationException){throw c}
            catch(e:Exception){notice="Export failed: ${e.message}. A partial file may remain."}
        }
    }
    HealthMetricsScreen(root.health.metrics,{start,end->request=start to end;export.launch("ring-metrics-$start.jsonl")},notice,kinds) {
        Text(sync.message,style=MaterialTheme.typography.bodySmall)
        TextButton(onClick={toolsVisible=!toolsVisible}) {Text(if(toolsVisible) "Hide archive tools" else "Archive tools")}
        if(toolsVisible) {
        TextButton(enabled=!sync.running,onClick={root.sleepSync.recoverSaved()}) {Text("Replay saved downloads")}
        TextButton(enabled=!exporting,onClick={originals.launch("ring-originals.zip")}) {Text("Export original archives")}
        TextButton(enabled=!exporting,onClick={packKind="health";packImport.launch(arrayOf("*/*"))}) {Text("Import private Health algorithms")}
        TextButton(enabled=!exporting,onClick={packKind="oxygen";packImport.launch(arrayOf("*/*"))}) {Text("Import private oxygen algorithm")}
        }
    }
}
