package com.pocketbotwin.feature.health

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.SleepRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

fun sleepDuration(ms: Long): String = "${ms / 3600000}h ${(ms % 3600000) / 60000}m"
private fun time(ms: Long, offset: Int, seconds: Boolean = false) = Instant.ofEpochMilli(ms).atOffset(ZoneOffset.ofTotalSeconds(offset)).format(DateTimeFormatter.ofPattern(if(seconds) "MMM d, HH:mm:ss" else "MMM d, HH:mm"))

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SleepScreen(repository: SleepRepository, notice: String = "", busy: Boolean = false,
    syncControls: @Composable () -> Unit = {},
    onImport: () -> Unit, onExport: (Long, Long, Boolean) -> Unit, onDelete: (String) -> Unit) {
    var showTools by rememberSaveable { mutableStateOf(false) }
    var showFilter by rememberSaveable { mutableStateOf(false) }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    var limit by rememberSaveable { mutableIntStateOf(200) }
    var records by remember { mutableStateOf<List<SavedSleep>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var from by rememberSaveable { mutableStateOf("") }
    var until by rememberSaveable { mutableStateOf("") }
    var deleting by remember { mutableStateOf<SavedSleep?>(null) }
    LaunchedEffect(repository, limit, retry) {
        loading=true; error=null
        try { repository.observeSleep(limit).collect { records=it.sortedWith(compareByDescending<SavedSleep>{it.record.end}.thenByDescending{it.record.stages.isNotEmpty()}.thenBy{it.id}); loading=false } }
        catch(c:CancellationException){throw c}
        catch(e:Exception){error=e.message ?: "Could not load sleep history";loading=false}
    }
    val fromDate=runCatching { if(from.isBlank()) null else LocalDate.parse(from) }.getOrNull()
    val untilDate=runCatching { if(until.isBlank()) null else LocalDate.parse(until) }.getOrNull()
    val valid=(from.isBlank() || fromDate!=null) && (until.isBlank() || untilDate!=null) && (fromDate==null || untilDate==null || fromDate<=untilDate)
    val filtered=if(!valid) emptyList() else sleepSessions(records).map { it.selected }.filter { val date=LocalDate.parse(it.record.wakeDate); (fromDate==null || date>=fromDate) && (untilDate==null || date<=untilDate) }
    val selected=filtered.firstOrNull { it.id==selectedId } ?: filtered.firstOrNull()
    val index=filtered.indexOf(selected)
    LazyColumn(Modifier.fillMaxSize().testTag("sleep-page"), contentPadding=PaddingValues(16.dp), verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item {
            com.pocketbotwin.core.designsystem.SectionHeader("SLEEP", compact=true)
            Text("Your nightly history, stored on this phone.")
            TextButton(onClick={showTools=!showTools}) {Text(if(showTools) "Hide sleep tools" else "Manage sleep")}
            if(showTools) {
            syncControls()
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Button(enabled=!busy,onClick=onImport) {Text("Import sleep archive")}
                OutlinedButton(enabled=!busy && records.isNotEmpty(),onClick={onExport(1,Long.MAX_VALUE,false)}) {Text("Export all JSONL")}
                OutlinedButton(enabled=!busy && records.isNotEmpty(),onClick={onExport(1,Long.MAX_VALUE,true)}) {Text("Export all CSV")}
            }
            }
            if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if(notice.isNotBlank()) Text(notice)
        }
        item { TextButton(onClick={showFilter=!showFilter}) {Text(if(showFilter) "Hide date filters" else "Find older nights")} }
        if(showFilter) item {
            Text("Find older nights",style=MaterialTheme.typography.titleMedium)
            OutlinedTextField(from,{from=it},label={Text("From wake date (YYYY-MM-DD)")},singleLine=true,modifier=Modifier.fillMaxWidth())
            OutlinedTextField(until,{until=it},label={Text("Through wake date (YYYY-MM-DD)")},singleLine=true,modifier=Modifier.fillMaxWidth())
            if(!valid) Text("Enter valid dates with From before Through.",color=MaterialTheme.colorScheme.error)
            Text("${filtered.size} matching records among ${records.size} loaded. Dates use each record's original offset.",style=MaterialTheme.typography.bodySmall)
            if(records.size>=limit && limit<10000) TextButton(onClick={limit=(limit+500).coerceAtMost(10000)}) {Text("Load older records")}
            if(records.size>=10000)Text("Display limit reached. Export all records for complete history.")
        }
        if(loading)item {Text("Loading sleep history…")}
        error?.let { message -> item {Text(message);TextButton(onClick={retry++}) {Text("Retry")}} }
        if(!loading && error==null && filtered.isEmpty())item {Text("No sleep records in this view. Import an archive or widen the dates; an empty view does not mean you did not sleep.")}
        selected?.let { saved ->
            val r=saved.record
            val fullNight=sleepNights(records).firstOrNull {it.wakeDate==r.wakeDate}
            item {
                fullNight?.let {
                    Text("Night overview",style=MaterialTheme.typography.titleMedium)
                    Text("Estimated sleep: ${it.asleepMillis?.let(::sleepDuration) ?: "Unavailable"}")
                    NightSleepTimeline(it)
                }
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled=index+1<filtered.size,onClick={selectedId=filtered[index+1].id}) {Text("Older night")}
                    OutlinedButton(enabled=index>0,onClick={selectedId=filtered[index-1].id}) {Text("Newer night")}
                }
                Text(r.wakeDate,style=MaterialTheme.typography.headlineSmall)
                Text("${time(r.start,r.offsetSeconds)} – ${time(r.end,r.offsetSeconds)} (UTC${ZoneOffset.ofTotalSeconds(r.offsetSeconds)})")
                Text("Session span: ${sleepDuration(r.spanMillis)}")
                Text("${when(r.decoderVersion){"samsung-csv-v1-utc"->"Sleep from exported stages";"pb-sleep-analysis-v1"->"Locally estimated sleep";else->"Reported sleep"}}: ${r.sleepMillis?.let(::sleepDuration) ?: "Unavailable"}")
                if(r.stages.isNotEmpty())SleepTimeline(r)
                TextButton(onClick={showDetails=!showDetails}) {Text(if(showDetails) "Hide source & intervals" else "Source & intervals")}
                if(showDetails) {
                Text("Stage coverage: ${sleepDuration(r.stagedMillis)} of ${sleepDuration(r.spanMillis)}")
                Text(if(r.complete) "Source marks this record complete" else "Completeness unverified or partial")
                Text("Source: ${r.source.name.lowercase().replace('_',' ')} · ${r.device}")
                Text("Received through: ${saved.acquisition.lowercase().replace('_',' ')}",style=MaterialTheme.typography.bodySmall)
                if(r.source==SleepSource.SYNTHETIC)Text("Synthetic test data — not a recorded night",color=MaterialTheme.colorScheme.error)
                Text("Stage analysis: ${r.stageAlgorithm ?: "Unavailable; no stages inferred from BPM"}",style=MaterialTheme.typography.bodySmall)
                sleepSessions(records).firstOrNull {it.selected.id==saved.id}?.revisions?.takeIf {it.size>1}?.let { versions ->
                    Text("${versions.size} saved versions; one session shown",style=MaterialTheme.typography.labelMedium)
                    versions.forEach {version -> Text("${version.acquisition.lowercase().replace('_',' ')}: ${version.record.sleepMillis?.let(::sleepDuration) ?: "duration unavailable"} · ${version.record.stageAlgorithm ?: "summary"}",style=MaterialTheme.typography.bodySmall)}
                }
                }
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled=!busy,onClick={onExport(r.end,r.end+1,false)}) {Text("Export records at this wake time")}
                    TextButton(enabled=!busy,onClick={deleting=saved}) {Text("Delete record")}
                }
            }
            if(showDetails && r.stages.isNotEmpty()) item {Text("Stage intervals (gaps are unknown)",style=MaterialTheme.typography.titleMedium)}
            if(showDetails) items(r.stages.take(100)) { stage -> Text("${time(stage.start,r.offsetSeconds,true)} – ${time(stage.end,r.offsetSeconds,true)}: ${stage.stage.name.lowercase()}") }
            if(showDetails && r.stages.size>100)item {Text("First 100 intervals shown; export includes all ${r.stages.size}.")}
        }
        item {Text("Saved nights",style=MaterialTheme.typography.titleMedium)}
        items(filtered,key={it.id}) { saved ->
            OutlinedButton(onClick={selectedId=saved.id},modifier=Modifier.fillMaxWidth()) {
                Text("${saved.record.wakeDate} · ${sleepDuration(saved.record.spanMillis)} span · ${saved.record.source.name.lowercase().replace('_',' ')} · ${if(saved.acquisition=="LOCAL_MODEL_ANALYSIS") "local stages" else if(saved.record.stages.isEmpty()) "summary" else "source stages"}")
            }
        }
    }
    deleting?.let { saved -> AlertDialog(onDismissRequest={deleting=null},title={Text("Delete this sleep record?")},
        text={Text("Deletes all saved revisions of this source record and its raw data. Ordinary re-import will not restore it. Other nights are kept.")},
        confirmButton={TextButton(onClick={deleting=null;onDelete(saved.id)}){Text("Delete")}},
        dismissButton={TextButton(onClick={deleting=null}){Text("Cancel")}}) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun SleepTimeline(r:SleepRecord) = SleepTimeline(r.start,r.end,r.offsetSeconds,r.stages)

@Composable internal fun NightSleepTimeline(night:SleepNightView) {
    night.timeline()?.let { t ->
        Text("${time(t.start,t.offsetSeconds)} - ${time(t.end,t.offsetSeconds)}",style=MaterialTheme.typography.labelMedium)
        SleepTimeline(t.start,t.end,t.offsetSeconds,t.stages,t.gaps)
        if(t.gaps.isNotEmpty()) Text("Awake / unrecorded between sessions: ${sleepDuration(t.gaps.sumOf {it.end-it.start})}. Hatched gaps are not measured sleep stages.",style=MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun SleepTimeline(start:Long,end:Long,offset:Int,stages:List<SleepStageInterval>,gaps:List<SleepStageInterval> = emptyList()) {
    val span=end-start
    val colors=mapOf(SleepStage.AWAKE to Color(0xFFAD6500),SleepStage.LIGHT to Color(0xFF3A78B8),SleepStage.DEEP to Color(0xFF473C92),SleepStage.REM to Color(0xFF8A4097),SleepStage.UNKNOWN to Color.Gray)
    FlowRow(horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        listOf(SleepStage.AWAKE,SleepStage.LIGHT,SleepStage.DEEP,SleepStage.REM).forEach { stage ->
            Text(stage.name.lowercase().replaceFirstChar {it.uppercase()},style=MaterialTheme.typography.labelSmall)
        }
    }
    Canvas(Modifier.fillMaxWidth().height(100.dp).semantics {contentDescription="Sleep stage rows from top: awake, light, deep, REM. Hatched awake-row gaps are unrecorded between sessions; gray gaps are unknown. Exact intervals are available in Sleep details."}) {
        drawRect(Color.Gray.copy(alpha=.2f))
        gaps.forEach { gap ->
            val left=((gap.start-start).toDouble()/span*size.width).toFloat()
            val right=((gap.end-start).toDouble()/span*size.width).toFloat()
            drawRect(colors.getValue(SleepStage.AWAKE).copy(alpha=.35f),Offset(left,0f),Size(right-left,size.height/4))
            var x=left
            while(x<right) {
                drawLine(colors.getValue(SleepStage.AWAKE),Offset(x,0f),Offset(minOf(x+8.dp.toPx(),right),size.height/4),1.dp.toPx())
                x+=12.dp.toPx()
            }
        }
        stages.forEach { stage ->
            val x=((stage.start-start).toDouble()/span*size.width).toFloat()
            val width=((stage.end-stage.start).toDouble()/span*size.width).toFloat()
            val row=when(stage.stage){SleepStage.AWAKE->0;SleepStage.LIGHT->1;SleepStage.DEEP->2;SleepStage.REM->3;SleepStage.UNKNOWN->0}
            drawRect(colors.getValue(stage.stage),Offset(x,row*size.height/4),Size(width,size.height/4))
        }
    }
    ChartTimeAxis(start,end,java.time.ZoneOffset.ofTotalSeconds(offset))
    Text("Rows: awake → REM · gray gaps are unknown",style=MaterialTheme.typography.labelSmall)
}
