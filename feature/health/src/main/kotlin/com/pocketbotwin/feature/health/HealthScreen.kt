package com.pocketbotwin.feature.health

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import com.pocketbotwin.core.contracts.HealthCollectionRepository
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.HealthRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

fun healthDayBounds(date: LocalDate, zone: ZoneId): Pair<Long, Long> =
    date.atStartOfDay(zone).toInstant().toEpochMilli() to date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

fun sourceLabel(source: HeartRateSource) = when(source) {
    HeartRateSource.SAMSUNG_NOTIFICATION -> "Samsung ring notification"
    HeartRateSource.STANDARD_BLE -> "Standard Bluetooth HR (experimental)"
    HeartRateSource.IMPORTED_OBSERVER -> "Imported observer history"
    HeartRateSource.INDEPENDENT_RING -> "Direct ring connection (experimental)"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HealthScreen(
    repository: HealthRepository,
    controls: @Composable () -> Unit,
    onExport: (Long, Long, Boolean, String) -> Unit,
    onImport: () -> Unit,
    onLegacyImport: () -> Unit,
    onDiagnostics: () -> Unit,
    notice: String = "",
    collectionActive: Boolean = false,
    initiallyManage: Boolean = false,
    collectionRepository: HealthCollectionRepository? = repository as? HealthCollectionRepository,
) {
    var showTools by rememberSaveable { mutableStateOf(initiallyManage) }
    var showRecords by rememberSaveable { mutableStateOf(false) }
    var dateText by remember { mutableStateOf(LocalDate.now().toString()) }
    com.pocketbotwin.core.designsystem.CurrentDayEffect { dateText = it.toString() }
    var limit by rememberSaveable { mutableIntStateOf(500) }
    var retry by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var day by remember { mutableStateOf(HealthDay()) }
    var attempts by remember {mutableStateOf(emptyList<HealthAttempt>())}
    var selected by remember {mutableStateOf<HealthEvent?>(null)}
    var loading by remember { mutableStateOf(true) }
    var deleting by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val date = LocalDate.parse(dateText)
    val zone = ZoneId.systemDefault()
    val (start, end) = healthDayBounds(date, zone)
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { while(true) { now=System.currentTimeMillis(); delay(30_000) } }
    LaunchedEffect(start, end, limit, retry) {
        loading=true; error=null; day=HealthDay()
        try { repository.initialize(); repository.observeDay(start,end,limit).collect { now=System.currentTimeMillis(); day=it; loading=false } }
        catch (c: CancellationException) { throw c }
        catch (e: Exception) { loading=false; error=e.message ?: "Health storage unavailable" }
    }
    LaunchedEffect(start,end,retry,collectionRepository) {
        attempts=emptyList()
        try {collectionRepository?.observeAttempts(start,end)?.collect {attempts=it}}
        catch(c:CancellationException){throw c} catch(e:Exception){error=e.message}
    }
    selected?.let {sample ->
        val attempt=attempts.firstOrNull {it.readingId==sample.id}
        AlertDialog(onDismissRequest={selected=null},title={Text("${sample.bpm} BPM")},text={Column {
            Text("Received: ${timeLabel(sample.receivedAt,zone)}")
            Text(sourceLabel(sample.source));Text("Signal quality unverified")
            if(attempt!=null) {
                Text("${attempt.origin}: ${attempt.outcome.name.lowercase()}")
                Text("Scheduled: ${timeLabel(attempt.dueAt,zone)}")
                attempt.startedAt?.let {Text("Requested: ${timeLabel(it,zone)}")}
                Text(attempt.reason)
            } else Text("Historical reading; no scheduled attempt link")
        }},confirmButton={TextButton(onClick={selected=null}){Text("Close")}})
    }
    if (confirmDelete) AlertDialog(onDismissRequest={confirmDelete=false}, title={Text("Delete this day's readings?")},
        text={Text("${day.summary.count} readings for $date. This removes their saved values and raw packets. Import receipts remain to prevent old files restoring deleted readings. Export first if you want a copy.")},
        confirmButton={TextButton(enabled=!deleting && !collectionActive,onClick={
            confirmDelete=false; deleting=true
            scope.launch { try { repository.deleteSamples(start,end) } catch(c:CancellationException){throw c}
                catch(e:Exception){error=e.message} finally {deleting=false} }
        }) {Text("Delete readings")}}, dismissButton={TextButton(onClick={confirmDelete=false}) {Text("Keep readings")}})
    LazyColumn(Modifier.fillMaxSize().testTag("health-page").padding(horizontal=16.dp), verticalArrangement=Arrangement.spacedBy(14.dp)) {
        item(key="header") { Spacer(Modifier.height(8.dp)); com.pocketbotwin.core.designsystem.SectionHeader("HEART RATE", compact=true) }
        item(key="date") {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.SpaceBetween) {
                TextButton(onClick={dateText=date.minusDays(1).toString();limit=500}) { Text("Previous day") }
                TextButton(onClick={dateText=LocalDate.now().toString();limit=500}) { Text("Today") }
                TextButton(enabled=date<LocalDate.now(),onClick={dateText=date.plusDays(1).toString();limit=500}) { Text("Next day") }
            }
            Text(date.format(DateTimeFormatter.ofPattern("EEEE, MMM d, yyyy")),style=MaterialTheme.typography.titleMedium)
            Text("Receive times • ${zone.id}",style=MaterialTheme.typography.bodySmall)
        }
        if(loading) item(key="loading") { LinearProgressIndicator(Modifier.fillMaxWidth().testTag("health-loading")) }
        error?.let { message -> item(key="error") { Text("Health unavailable: $message"); TextButton(onClick={retry++}) {Text("Retry storage")} } }
        item(key="latest") {
            val latest=day.samples.firstOrNull()
            com.pocketbotwin.core.designsystem.ClippedPanel(Modifier.fillMaxWidth()) {
                Text("Latest recorded this day",style=MaterialTheme.typography.labelLarge)
                Text(latest?.let { "${it.bpm} BPM" } ?: "No readings yet",style=MaterialTheme.typography.headlineLarge,modifier=Modifier.testTag("health-latest"))
                if(latest!=null) {
                    Text("Received ${timeLabel(latest.receivedAt,zone)} • ${ageLabel(now,latest.receivedAt)}")
                    Text(sourceLabel(latest.source)); Text("Signal quality unverified",style=MaterialTheme.typography.bodySmall)
                } else Text("Start daytime collection for approximate 15-minute readings through our direct ring connection.")
            }
        }
        if(notice.isNotBlank()) item { Text(notice,modifier=Modifier.testTag("health-notice")) }
        if(day.summary.count>0) {
            item {
                Text("${day.summary.count} readings • ${day.summary.minimum}–${day.summary.maximum} BPM")
                Text("Sample mean ${String.format(Locale.ROOT,"%.1f",day.summary.mean)} BPM • not a time-weighted daily average",style=MaterialTheme.typography.bodySmall)
                Text("Observed readings",style=MaterialTheme.typography.titleMedium)
                HeartRateChart(day.samples,start,end){selected=it}
                Text("Points are received readings. Empty time ranges are not zero heart rate. Showing up to ${day.samples.size} latest points.",style=MaterialTheme.typography.bodySmall)
            }
        }
        item {
            TextButton(onClick={showTools=!showTools}) { Text(if(showTools) "Hide collection controls" else "Manage collection") }
            if(showTools) controls()
        }
        item { TextButton(onClick={showRecords=!showRecords}) {Text(if(showRecords) "Hide records & coverage" else "Records & coverage")} }
        if(showRecords && attempts.isNotEmpty()) {
            item {
                val coverage=healthCoverage(attempts)
                Text("Scheduled coverage",style=MaterialTheme.typography.titleMedium)
                Text("${coverage.successful} / ${coverage.eligible} completed eligible slots saved",modifier=Modifier.testTag("health-coverage"))
                Text("${coverage.missed} missed. Paused periods and manual requests are excluded.",style=MaterialTheme.typography.bodySmall)
                coverage.longestSuccessGap?.let {Text("Longest interval between successful scheduled slots: ${it/60_000} min",style=MaterialTheme.typography.bodySmall)}
                Text("Collection timeline",style=MaterialTheme.typography.titleMedium)
                Text("Scheduled times below; chart points use actual receive times.",style=MaterialTheme.typography.bodySmall)
            }
            items(attempts.sortedBy {it.dueAt},key={"attempt/"+it.id}) {attempt ->
                val reading=day.samples.firstOrNull {it.id==attempt.readingId}
                Column(Modifier.fillMaxWidth().then(if(reading!=null)Modifier.clickable {selected=reading} else Modifier).padding(vertical=4.dp)) {
                    Text("${timeLabel(attempt.dueAt,zone)} - ${attempt.origin} - ${attempt.outcome.name.lowercase().replace('_',' ')}",style=MaterialTheme.typography.titleSmall)
                    if(reading!=null)Text("${reading.bpm} BPM received ${timeLabel(reading.receivedAt,zone)}")
                    attempt.startedAt?.let {Text("Requested ${timeLabel(it,zone)}",style=MaterialTheme.typography.bodySmall)}
                    if(attempt.reason.isNotBlank())Text(attempt.reason,style=MaterialTheme.typography.bodySmall)
                }
            }
        }
        if(showRecords && day.gaps.isNotEmpty()) item {
            Text("Collection boundaries",style=MaterialTheme.typography.titleMedium)
            day.gaps.take(10).forEach { Text("${timeLabel(it.receivedAt,zone)} · ${it.detail}",style=MaterialTheme.typography.bodySmall) }
        }
        if(showTools) item {
            Text("Your records",style=MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick={onExport(start,end,true,zone.id)}) {Text("Export CSV")}
                OutlinedButton(onClick={onExport(start,end,false,zone.id)}) {Text("Export JSONL")}
            }
            TextButton(enabled=!collectionActive,onClick=onImport) {Text("Import Health archive")}
            TextButton(enabled=!collectionActive,onClick=onLegacyImport) {Text("Import earlier ring observer journal")}
            TextButton(enabled=!collectionActive && !deleting && day.summary.count>0,onClick={confirmDelete=true}) {Text("Delete this day's readings")}
            Text("Readings stay on this device until you export them. Raw diagnostics: up to 7 days / 20 MiB. Decoded readings remain until you delete them.",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick=onDiagnostics) {Text("Ring diagnostics")}
        }
        if(showRecords) items(day.samples,key={it.id}) { sample ->
            HorizontalDivider()
            Text("${sample.bpm} BPM · ${timeLabel(sample.receivedAt,zone)}",style=MaterialTheme.typography.titleMedium,modifier=Modifier.clickable {selected=sample})
            Text(sourceLabel(sample.source),style=MaterialTheme.typography.bodySmall)
            sample.measurementAt?.let { Text("Measured ${timeLabel(it,zone)}",style=MaterialTheme.typography.bodySmall) }
        }
        if(showRecords && day.summary.count>day.samples.size) item {
            if(limit<10000) TextButton(onClick={limit=(limit+500).coerceAtMost(10000)}) {Text("Show more readings")}
            else Text("Showing latest 10,000 readings. Export includes the full day.")
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

private fun timeLabel(time:Long,zone:ZoneId)=Instant.ofEpochMilli(time).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm:ss"))
internal fun ageLabel(now:Long,time:Long):String {
    val age=now-time
    return when { age<0 -> "phone clock changed"; age<60_000 -> "less than a minute ago"; age<3600_000 -> "${age/60_000} minutes ago"; else -> "${age/3600_000} hours ago" }
}

@Composable
internal fun HeartRateChart(samples:List<HealthEvent>,start:Long,end:Long,onSelect:(HealthEvent)->Unit) {
    val color=MaterialTheme.colorScheme.primary
    val outline=MaterialTheme.colorScheme.outline
    val low=(samples.minOfOrNull {it.bpm ?: 0} ?: 0)-5
    val high=(samples.maxOfOrNull {it.bpm ?: 0} ?: 100)+5
    Text("$high BPM",style=MaterialTheme.typography.labelSmall)
    Canvas(Modifier.fillMaxWidth().height(160.dp).pointerInput(samples,start,end) {
        detectTapGestures {tap ->
            val nearest=samples.minByOrNull {e ->
                val x=(e.receivedAt-start).toDouble()/(end-start)*size.width
                val y=size.height-(requireNotNull(e.bpm)-low).toDouble()/(high-low)*size.height
                (tap.x-x)*(tap.x-x)+(tap.y-y)*(tap.y-y)
            }
            nearest?.let {onSelect(it)}
        }
    }.semantics {contentDescription="Heart rate scatter plot. Individual readings are listed below. No continuous coverage is implied."}) {
        drawLine(outline,Offset(0f,size.height),Offset(size.width,size.height))
        samples.forEach { e -> e.bpm?.let { bpm ->
            val x=((e.receivedAt-start).toDouble()/(end-start)*size.width).toFloat().coerceIn(0f,size.width)
            val y=(size.height-(bpm-low).toFloat()/(high-low)*size.height).coerceIn(0f,size.height)
            drawCircle(color,3.dp.toPx(),Offset(x,y))
        } }
    }
    Text("$low BPM",style=MaterialTheme.typography.labelSmall)
    ChartTimeAxis(start,end)
}
