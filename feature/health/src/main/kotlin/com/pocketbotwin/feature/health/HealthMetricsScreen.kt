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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.HealthMetricRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Discrete archive measurements: never interpolate gaps or mix history groups. */
@Composable
fun HealthMetricsScreen(repository:HealthMetricRepository, onExport:(Long,Long)->Unit, notice:String="", kinds:Set<String>?=null,
    controls: @Composable () -> Unit = {}) {
    var dayText by remember {mutableStateOf(LocalDate.now().toString())}
    com.pocketbotwin.core.designsystem.CurrentDayEffect { dayText = it.toString() }
    val day=LocalDate.parse(dayText)
    val zone=ZoneId.systemDefault()
    val start=day.atStartOfDay(zone).toInstant().toEpochMilli()
    val end=day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    var limit by rememberSaveable {mutableIntStateOf(2000)}
    var range by remember {mutableStateOf(HealthMetricRange())}
    var receipts by remember {mutableStateOf<List<MetricReceipt>>(emptyList())}
    var error by remember {mutableStateOf("")}
    var loading by remember {mutableStateOf(true)}
    var deleting by remember {mutableStateOf(false)}
    var diagnostics by rememberSaveable {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(repository,start,end,limit) {
        loading=true;range=HealthMetricRange();error=""
        try {repository.observeMetrics(start,end,limit).collect {range=it;loading=false}}
        catch(c:CancellationException){throw c}
        catch(e:Exception){error=e.message ?: "Could not load metrics";loading=false}
    }
    LaunchedEffect(repository) {
        try {repository.observeMetricReceipts().collect {receipts=it}}
        catch(c:CancellationException){throw c}
        catch(e:Exception){error=e.message ?: "Could not load processing status"}
    }
    val groups=range.observations.filter {it.qualified && (kinds==null || it.kind in kinds)}.groupBy {Triple(it.kind,it.flags["history_feature"],it.statistic)}
    val activity=ringActivitySummary(range,start,end)
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item {
            Text("Ring history",style=MaterialTheme.typography.headlineMedium)
            Text(if(kinds==null) "Downloaded measurements. Live 15-minute readings remain in Heart rate." else "Filtered archive charts. Export and deletion apply to all archive metrics on this day.")
            Row {
                TextButton(onClick={dayText=day.minusDays(1).toString()}) {Text("Previous day")}
                TextButton(onClick={dayText=LocalDate.now().toString()}) {Text("Today")}
                TextButton(enabled=day<LocalDate.now(),onClick={dayText=day.plusDays(1).toString()}) {Text("Next day")}
            }
            Text("$day · ${zone.id}",style=MaterialTheme.typography.titleMedium)
            if(loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if(error.isNotEmpty()) Text(error)
            if(notice.isNotEmpty()) Text(notice)
            controls()
            Text("${range.observations.size} of ${range.total} values loaded. ${range.observations.count {!it.qualified}} await validation.")
            if(!loading && groups.isEmpty()) Text("No validated archive measurements for this day.")
            if(range.total>range.observations.size && limit<10000) TextButton(onClick={limit=10000}) {Text("Load up to 10,000 values")}
        }
        if((kinds==null || "steps" in kinds) && range.observations.any {it.kind=="steps"}) item {
            HealthMetricPanel("Recorded steps",activity.steps?.toString() ?: "Unavailable","${activity.intervals} included intervals · ${activity.excluded} excluded records") {
                Text(activity.reason,style=MaterialTheme.typography.bodySmall)
            }
        }
        items(groups.entries.toList(),key={it.key.toString()}) { (key,rows) ->
            val ordered=rows.sortedBy {it.end}
            val latest=ordered.last()
            val title=key.first.replace('_',' ')
            HealthMetricPanel(title,String.format(Locale.US,"%.1f %s",latest.value,latest.unit ?: ""),
                "${ordered.size} records · ${key.third.replace('_',' ')} · history group ${key.second}") {
                Text(latest.qualification,style=MaterialTheme.typography.bodySmall)
                val color=MaterialTheme.colorScheme.primary
                val min=ordered.minOf {it.value};val max=ordered.maxOf {it.value}
                Canvas(Modifier.fillMaxWidth().height(110.dp).semantics {contentDescription="$title: ${ordered.size} records; range $min to $max ${latest.unit ?: ""}. Gaps are not interpolated."}) {
                    ordered.forEach {row ->
                        val x=((row.end-start).toDouble()/(end-start)).toFloat().coerceIn(0f,1f)*size.width
                        val y=if(max==min)size.height/2 else (1-(row.value-min)/(max-min)).toFloat()*(size.height-8.dp.toPx())+4.dp.toPx()
                        drawCircle(color,3.dp.toPx(),Offset(x,y))
                    }
                }
                Text("00:00 — 24:00 · latest "+Instant.ofEpochMilli(latest.end).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm")))
                Text("Device ${latest.device} · ${latest.decoderVersion}",style=MaterialTheme.typography.labelSmall)
            }
        }
        item {
            Text("Per-record step counts are not daily totals. Separate groups and summaries are never added together.",style=MaterialTheme.typography.bodySmall)
            Row {
                TextButton(onClick={onExport(start,end)}) {Text("Export day")}
                TextButton(onClick={deleting=true}) {Text("Delete day")}
            }
            TextButton(onClick={diagnostics=!diagnostics}) {Text(if(diagnostics) "Hide processing details" else "Processing details")}
            if(diagnostics) {
                Text("Latest ${receipts.size} processing receipts (all dates). Unvalidated values are retained with provenance, excluded from charts, and included in export.")
                receipts.groupBy {it.feature to it.status}.forEach {(key,values)->Text("Group ${key.first}: ${key.second} (${values.size})")}
                receipts.filter {it.reason.isNotBlank()}.take(10).forEach {Text(it.reason,style=MaterialTheme.typography.bodySmall)}
            }
        }
    }
    if(deleting) AlertDialog(onDismissRequest={deleting=false},title={Text("Delete archive metrics for $day?")},
        text={Text("Removes decoded values ending on this day and prevents replay from restoring them. Original private ring archives, heart-rate readings and sleep records are retained.")},
        confirmButton={TextButton(onClick={deleting=false;scope.launch {
            try {repository.deleteMetrics(start,end)} catch(c:CancellationException){throw c} catch(e:Exception){error=e.message ?: "Delete failed"}
        }}) {Text("Delete")}},dismissButton={TextButton(onClick={deleting=false}) {Text("Cancel")}})
}
