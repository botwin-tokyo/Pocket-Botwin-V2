package com.pocketbotwin.feature.health

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.HealthRepository
import com.pocketbotwin.core.contracts.SleepRepository
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VitalsDashboard(health: HealthRepository, sleep: SleepRepository, onHeart: () -> Unit, onSleep: () -> Unit,
    resetToken:Int=0,
    bodyComposition:(@Composable () -> Unit)?=null,
    steps:(@Composable () -> Unit)?=null,
    onRefreshSleep:(()->Unit)?=null,
    sleepStatus: String = "", metrics:com.pocketbotwin.core.contracts.HealthMetricRepository?=null,onMetrics:()->Unit={}) {
    var today by remember { mutableStateOf(LocalDate.now()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var dateText by remember { mutableStateOf<String?>(null) }
    val date=dateText?.let(LocalDate::parse) ?: today
    val zone=ZoneId.systemDefault()
    val bounds=healthDayBounds(date,zone)
    var day by remember { mutableStateOf(HealthDay()) }
    var week by remember { mutableStateOf<List<HealthDaySummary>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf<String?>(null) }
    var sleepFailure by remember { mutableStateOf<String?>(null) }
    var sleepLoading by remember { mutableStateOf(true) }
    var nights by remember { mutableStateOf<List<SleepNightView>>(emptyList()) }
    var sleepAnchor by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var sample by remember { mutableStateOf<HealthEvent?>(null) }
    var weekly by remember { mutableStateOf(false) }
    var table by rememberSaveable { mutableStateOf(false) }
    var history by remember {mutableStateOf(false)}
    LaunchedEffect(resetToken){today=LocalDate.now();dateText=null;weekly=false;table=false;history=false}
    LaunchedEffect(Unit) {
        while(true) {
            now=System.currentTimeMillis()
            val current=LocalDate.now()
            if(current!=today){dateText=null;today=current}
            delay(30_000)
        }
    }
    LaunchedEffect(health,bounds,retry) {
        loading=true;failure=null;day=HealthDay();week=emptyList();sample=null
        try {
            health.initialize()
            health.observeDay(bounds.first,bounds.second,500).collect { day=it;loading=false }
        } catch(c:CancellationException) { throw c }
        catch(e:Exception) { failure=e.message ?: "Readings unavailable";loading=false }
    }
    LaunchedEffect(health,date,zone,retry) {
        try {
            // Each summary covers the entire day; its single sample is not used for aggregation.
            combine((6 downTo 0).map { offset ->
                val (start,end)=healthDayBounds(date.minusDays(offset.toLong()),zone)
                health.observeDay(start,end,1)
            }) { days -> days.map { it.summary } }.collect { week=it }
        } catch(c:CancellationException) { throw c }
        catch(e:Exception) { failure=e.message ?: "Weekly readings unavailable" }
    }
    LaunchedEffect(sleep,date,retry) {
        val anchor=date
        sleepLoading=true;nights=emptyList()
        // Include every possible original offset (+/-18h), then group by recorded wake date.
        val start=anchor.minusDays(6).atStartOfDay().toInstant(ZoneOffset.ofHours(18)).toEpochMilli()
        val end=anchor.plusDays(1).atStartOfDay().toInstant(ZoneOffset.ofHours(-18)).toEpochMilli()
        try {
            sleep.observeSleepRange(start,end).collect { records ->
                nights=sleepNights(records).filter { it.wakeDate>=anchor.minusDays(6).toString() && it.wakeDate<=anchor.toString() }
                sleepLoading=false
            }
        } catch(c:CancellationException) { throw c }
        catch(e:Exception) { sleepFailure=e.message ?: "Sleep unavailable";sleepLoading=false }
    }
    sample?.let { value ->
        AlertDialog(onDismissRequest={sample=null}, title={Text("${value.bpm} BPM")}, text={Column {
            Text(Instant.ofEpochMilli(value.receivedAt).atZone(zone).format(DateTimeFormatter.ofPattern("MMM d, HH:mm:ss")))
            Text(sourceLabel(value.source));Text("Signal quality unverified")
        }}, confirmButton={TextButton(onClick={sample=null}) {Text("Close")}})
    }
    LazyColumn(Modifier.fillMaxSize().testTag("vitals-dashboard"), contentPadding=PaddingValues(top=8.dp,bottom=24.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp)) {
        if(bodyComposition!=null) item(key="body-composition") { bodyComposition() }
        item {
            Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
                Text(date.format(DateTimeFormatter.ofPattern("EEE, MMM d")),Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                TextButton(onClick={history=!history}){Text(if(history)"Hide dates" else "History")}
            }
            if(history) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                TextButton(onClick={dateText=date.minusDays(1).toString()}) {Text("Previous")}
                TextButton(onClick={dateText=null}) {Text("Today")}
                TextButton(enabled=date<today,onClick={dateText=date.plusDays(1).toString()}) {Text("Next")}
            }
        }
        if(steps!=null)item("phone-steps") {steps()}
        item {
            val night=nights.firstOrNull {it.wakeDate==date.toString()}
            HealthMetricPanel(if(date==today)"Last night's sleep" else "Sleep ending $date", if(sleepLoading) "Loading" else if(sleepFailure!=null) "Unavailable"
                else night?.asleepMillis?.let(::sleepDuration) ?: if(night==null) "Awaiting sleep data" else "Duration unavailable",
                night?.let {"Wake date · ${it.wakeDate}"} ?: "No sleep record ending $date has arrived yet") {
                if(sleepLoading)LinearProgressIndicator(Modifier.fillMaxWidth())
                sleepFailure?.let {Text(it,color=MaterialTheme.colorScheme.error);TextButton(onClick={retry++}){Text("Retry sleep")}}
                if(night!=null) {
                    if(night.overlapping)Text("Overlapping sources: review details. No combined total.",style=MaterialTheme.typography.bodySmall)
                    if(!night.overlapping) NightSleepTimeline(night)
                    else night.sessions.forEach { session -> SleepTimeline(session.selected.record) }
                    Text(when {
                        night.sessions.any {it.selected.record.source==SleepSource.SYNTHETIC} -> "Synthetic test data"
                        night.sessions.any {it.selected.acquisition=="LOCAL_MODEL_ANALYSIS"} -> "Includes experimental local stage estimates"
                        night.sessions.any {it.selected.record.source==SleepSource.SAMSUNG_EXPORT} -> "Imported Samsung history"
                        else -> "Direct ring history"
                    },style=MaterialTheme.typography.bodySmall)
                    if(night.sessions.any {!it.selected.record.complete})Text("Partial or unverified coverage",style=MaterialTheme.typography.labelSmall)
                    Text("${night.sessions.size} segment(s) · ${night.knownStageMillis?.let(::sleepDuration) ?: "Unknown"} classified",style=MaterialTheme.typography.labelSmall)
                    if(nights.size>1) SleepWeekChart(nights)
                }
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick=onSleep) {Text("Sleep details")}
                    if(onRefreshSleep!=null) TextButton(onClick=onRefreshSleep){Text("Refresh sleep")}
                }
            }
        }
        item {
            val latest=day.samples.firstOrNull()
            HealthMetricPanel("Heart rate", if(loading) "Loading" else if(failure!=null) "Unavailable" else latest?.let {"${it.bpm} BPM"} ?: "No readings",
                if(latest!=null) "Received ${Instant.ofEpochMilli(latest.receivedAt).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))} · ${ageLabel(now,latest.receivedAt)}"
                else "Measurements for the selected day") {
                if(loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                failure?.let { Text(it,color=MaterialTheme.colorScheme.error);TextButton(onClick={retry++}) {Text("Retry readings")} }
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected=!weekly,onClick={weekly=false},label={Text("Day")})
                    FilterChip(selected=weekly,onClick={weekly=true},label={Text("Week")})
                }
                if(weekly && week.size==7) {
                    WeekHeartChart(week,date) { chosen -> dateText=chosen.toString();weekly=false }
                    Text("Daily min–max · missing days stay blank", style=MaterialTheme.typography.labelSmall)
                } else if(day.samples.isNotEmpty()) {
                    HeartRateChart(day.samples,bounds.first,bounds.second) {sample=it}
                    FlowRow(horizontalArrangement=Arrangement.spacedBy(18.dp)) {
                        MetricStat("LOW", "${day.summary.minimum}")
                        MetricStat("HIGH", "${day.summary.maximum}")
                        MetricStat("MEAN", String.format(Locale.ROOT,"%.0f",day.summary.mean))
                    }
                    Text("${day.summary.count} readings · sample mean, not time-weighted",style=MaterialTheme.typography.labelSmall)
                    if(day.summary.count>day.samples.size)Text("Chart shows latest ${day.samples.size} points; statistics include the full day.",style=MaterialTheme.typography.bodySmall)
                } else if(!loading && failure==null) {
                    Text("No saved measurements for this day. Manage collection to check your connection.",style=MaterialTheme.typography.bodyMedium)
                }
                TextButton(onClick={table=!table}) {Text(if(table) "Hide chart values" else "Chart values")}
                if(table) {
                    if(weekly) week.forEachIndexed { i, summary ->
                        Text("${date.minusDays(6L-i)}: ${if(summary.count==0L) "No readings" else "${summary.minimum}–${summary.maximum} BPM · ${summary.count} readings"}",style=MaterialTheme.typography.bodySmall)
                    } else day.samples.take(10).forEach { event ->
                        TextButton(onClick={sample=event}) {Text("${event.bpm} BPM · ${Instant.ofEpochMilli(event.receivedAt).atZone(zone).toLocalTime().withNano(0)}")}
                    }
                    if(!weekly && day.samples.size>10)Text("Latest 10; all readings are available in Heart rate details.",style=MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick=onHeart) {Text("Heart rate details")}
            }
        }
        if(metrics!=null) item { RingVitalsHighlights(metrics,bounds.first,bounds.second,onMetrics) }
        item {
            ClippedPanel(Modifier.fillMaxWidth()) {
                Text("YOUR HEALTH, YOUR HISTORY",style=MaterialTheme.typography.titleMedium)
                Text("Saved on this phone. Tap a chart for readings; open details for sources, coverage and exports.",style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun RingVitalsHighlights(repository:com.pocketbotwin.core.contracts.HealthMetricRepository,start:Long,end:Long,onOpen:()->Unit) {
    var range by remember {mutableStateOf(HealthMetricRange())}
    var error by remember {mutableStateOf<String?>(null)}
    LaunchedEffect(repository,start,end) {
        range=HealthMetricRange();error=null
        try {repository.observeMetrics(start,end,10000).collect {range=it}}
        catch(c:CancellationException){throw c}
        catch(e:Exception){error=e.message ?: "Archive metrics unavailable"}
    }
    val names=mapOf("oxygen_saturation" to "Oxygen", "skin_temperature_processed" to "Skin temperature",
        "sdnn" to "HRV · SDNN", "rmssd" to "HRV · RMSSD", "respiration_rate" to "Respiration", "sleep_score" to "Sleep score", "sleep_efficiency" to "Sleep efficiency")
    val rows=range.observations.filter {it.qualified && it.kind in names}.groupBy {it.kind}
    ClippedPanel(Modifier.fillMaxWidth(),onClick=onOpen) {
        Text("RING VITALS",style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.primary)
        Text("Experimental downloaded values · selected day",style=MaterialTheme.typography.bodySmall)
        error?.let {Text(it)}
        if(rows.isEmpty()) Text("No qualified archive vitals for this day. Open Ring history to replay downloads or view another date.")
        names.forEach {(kind,label)->rows[kind]?.let {samples ->
            val latest=samples.maxBy {it.end}
            Text(label,style=MaterialTheme.typography.labelLarge)
            Text(String.format(Locale.US,"%.1f %s",latest.value,latest.unit ?: ""),style=MaterialTheme.typography.headlineSmall)
            Text("Latest "+Instant.ofEpochMilli(latest.end).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))+" · ${samples.size} records",style=MaterialTheme.typography.labelSmall)
            val color=MaterialTheme.colorScheme.primary
            val low=samples.minOf {it.value};val high=samples.maxOf {it.value}
            Canvas(Modifier.fillMaxWidth().height(48.dp).semantics {contentDescription="$label, ${samples.size} records. Range $low to $high. Open history for source and coverage."}) {
                samples.forEach {sample ->
                    val x=((sample.end-start).toDouble()/(end-start)).toFloat().coerceIn(0f,1f)*size.width
                    val y=if(high==low)size.height/2 else (1-(sample.value-low)/(high-low)).toFloat()*(size.height-8.dp.toPx())+4.dp.toPx()
                    drawCircle(color,2.dp.toPx(),Offset(x,y))
                }
            }
        }}
        if(range.total>range.observations.size)Text("Showing latest 10,000 values. No full-day aggregate is inferred.",style=MaterialTheme.typography.bodySmall)
        TextButton(onClick=onOpen) {Text("Ring history & sources")}
    }
}

private fun clock(time: Long, offset: Int) = Instant.ofEpochMilli(time).atOffset(ZoneOffset.ofTotalSeconds(offset))
    .format(DateTimeFormatter.ofPattern("HH:mm"))

@Composable private fun MetricStat(label:String,value:String) {
    Column {Text(label,style=MaterialTheme.typography.labelSmall);Text(value,style=MaterialTheme.typography.headlineSmall)}
}

@Composable private fun WeekHeartChart(days:List<HealthDaySummary>,end:LocalDate,onDate:(LocalDate)->Unit) {
    val color=MaterialTheme.colorScheme.primary
    val grid=MaterialTheme.colorScheme.outlineVariant
    val low=(days.mapNotNull {it.minimum}.minOrNull() ?: 40)-5
    val high=(days.mapNotNull {it.maximum}.maxOrNull() ?: 100)+5
    Text("$high BPM",style=MaterialTheme.typography.labelSmall)
    Canvas(Modifier.fillMaxWidth().height(116.dp).pointerInput(days,end) {
        detectTapGestures { tap -> onDate(end.minusDays(6L-(tap.x/size.width*7).toInt().coerceIn(0,6))) }
    }.semantics {contentDescription="Seven-day heart rate ranges. Use Chart values for exact daily totals."}) {
        repeat(3) { i -> val y=size.height*i/2;drawLine(grid,Offset(0f,y),Offset(size.width,y)) }
        days.forEachIndexed { i,d ->
            if(d.minimum!=null && d.maximum!=null) {
                val x=size.width*(i+.5f)/7
                fun y(value:Int)=size.height*(high-value)/(high-low)
                drawLine(color,Offset(x,y(requireNotNull(d.minimum))),Offset(x,y(requireNotNull(d.maximum))),8.dp.toPx(),androidx.compose.ui.graphics.StrokeCap.Round)
            }
        }
    }
    Text("$low BPM",style=MaterialTheme.typography.labelSmall)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Text(end.minusDays(6).format(DateTimeFormatter.ofPattern("MMM d")),style=MaterialTheme.typography.labelSmall)
        Text(end.format(DateTimeFormatter.ofPattern("MMM d")),style=MaterialTheme.typography.labelSmall)
    }
}

@Composable private fun SleepWeekChart(nights:List<SleepNightView>) {
    val end=LocalDate.parse(nights.first().wakeDate)
    val values=(6 downTo 0).map { days -> nights.firstOrNull {it.wakeDate==end.minusDays(days.toLong()).toString()}?.asleepMillis }
    val max=maxOf(8*3600000L,values.filterNotNull().maxOrNull() ?: 1)
    val color=MaterialTheme.colorScheme.primary
    val grid=MaterialTheme.colorScheme.outlineVariant
    Text("SLEEP DURATION · ${sleepDuration(max)} scale",style=MaterialTheme.typography.labelSmall)
    Canvas(Modifier.fillMaxWidth().height(72.dp).semantics {
        contentDescription=values.mapIndexed {i,value -> "${end.minusDays(6L-i)}: ${value?.let(::sleepDuration) ?: "unavailable"}"}.joinToString("; ")
    }) {
        drawLine(grid,Offset(0f,size.height),Offset(size.width,size.height))
        values.forEachIndexed { i,value -> if(value!=null) {
            val h=size.height*value/max
            drawRect(color,Offset(size.width*(i+.25f)/7,size.height-h),Size(size.width/14,h))
        } }
    }
    Text("${end.minusDays(6)} — $end · original wake dates",style=MaterialTheme.typography.labelSmall)
}
