package com.pocketbotwin.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.health.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.time.*

@Composable internal fun HealthInsightsRoute(root:AppCompositionRoot) {
    var dateText by remember {mutableStateOf(LocalDate.now().toString())}
    com.pocketbotwin.core.designsystem.CurrentDayEffect { dateText = it.toString() }
    var section by rememberSaveable {mutableStateOf("Temperature")}
    val date=LocalDate.parse(dateText)
    val zone=ZoneId.systemDefault()
    val end=date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val middle=end-31L*86400000
    val start=middle-31L*86400000
    val first by remember(start,middle) {root.health.sleep.observeSleepRange(start,middle)}.collectAsState(emptyList())
    val second by remember(middle,end) {root.health.sleep.observeSleepRange(middle,end)}.collectAsState(emptyList())
    val metrics by remember(start,end) {root.health.metrics.observeMetricKind("skin_temperature_processed",start,end)}.collectAsState(HealthMetricRange())
    val nights=remember(first,second,metrics) {temperatureNights(first+second,metrics)}
    val displayed=nights.filter {it.date>=date.minusDays(27) && it.date<=date}
    val latest=displayed.lastOrNull()
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var notice by remember {mutableStateOf("")}
    var exportText by remember {mutableStateOf("")}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {uri -> if(uri!=null)scope.launch {
        try {withContext(Dispatchers.IO) {requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use {it.write(exportText)}};notice="Insight export saved"}
        catch(e:Exception){notice="Export failed: ${e.message}"}
    } }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(14.dp),contentPadding=PaddingValues(vertical=12.dp)) {
        item {Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf("Temperature","Sleep").forEach {name->FilterChip(selected=section==name,onClick={section=name},label={Text(name)})}
        } }
        item {Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
            TextButton(onClick={dateText=date.minusDays(28).toString()}) {Text("Previous 28 days")}
            TextButton(enabled=date<LocalDate.now(),onClick={dateText=minOf(date.plusDays(28),LocalDate.now()).toString()}) {Text("Newer")}
        }; Text("28 days through $date",style=MaterialTheme.typography.labelLarge)}
        if(section=="Sleep") item {SleepInsightsCards(root,first+second,date)}
        if(section=="Temperature") {
        item {HealthMetricPanel("Personal temperature",latest?.deviationC?.let {"%+.2f °C".format(it)} ?: "BUILDING BASELINE",
            latest?.let {"${it.date} · ${it.baselineDates.size} eligible prior nights"} ?: "No eligible nights in this period") {
            latest?.let {
                Text("Nightly median %.2f °C".format(it.medianC))
                Text(it.baselineC?.let {base->"Personal baseline %.2f °C".format(base)} ?: "Seven prior eligible nights needed")
                LinearProgressIndicator(progress={minOf(it.baselineDates.size/7f,1f)},modifier=Modifier.fillMaxWidth())
                Text("${it.coveredMillis/60000} valid minutes / ${it.sleepMillis/60000} recorded sleep-interval minutes",style=MaterialTheme.typography.bodySmall)
            }
            Text("Experimental skin temperature · not core body temperature",style=MaterialTheme.typography.labelSmall)
        } }
        item {HealthMetricPanel("Nightly trend","28 DAYS","Dots show eligible nightly medians; gaps remain empty.") {
            InsightDots(displayed.map {it.date.toEpochDay().toDouble() to it.medianC},date.minusDays(27).toEpochDay().toDouble(),date.toEpochDay().toDouble(),"Nightly skin temperature in Celsius")
            displayed.takeLast(7).reversed().forEach {Text("${it.date}   %.2f °C".format(it.medianC)+(it.deviationC?.let {d->"   %+.2f °C vs baseline".format(d)} ?: "   baseline pending"),style=MaterialTheme.typography.bodySmall)}
        } }
        item {Text("Baseline uses the median of eligible nightly medians over the preceding 28 dates, with at least seven prior nights. Each night needs 60 valid minutes spanning two hours. Algorithm versions and devices are never mixed.",style=MaterialTheme.typography.bodySmall)}
        }
        item {
            if(metrics.total!=metrics.observations.size.toLong())Text("Incomplete loaded range: baseline withheld.")
            TextButton(onClick={
                exportText=buildJsonObject {put("format","pocket-temperature-insights-v1");put("through",date.toString());put("nights",buildJsonArray {
                    displayed.forEach {night ->add(buildJsonObject {
                        put("date",night.date.toString());put("sleep_id",night.sleepId);put("device",night.device);put("algorithm",night.algorithm);put("derivation",night.version)
                        put("median_c",night.medianC);night.baselineC?.let {put("baseline_c",it)};put("covered_ms",night.coveredMillis)
                        put("baseline_dates",buildJsonArray {night.baselineDates.forEach {add(it.toString())}})
                        put("input_ids",buildJsonArray {night.inputs.forEach {add(it)}})
                    })}
                });put("sleep_insights",buildJsonArray {
                    mainSleepNights(first+second).filter {LocalDate.parse(it.record.wakeDate)>=date.minusDays(27)}.forEach {saved ->
                        val derived=sleepInsight(saved.record)
                        add(buildJsonObject {
                            put("sleep_id",saved.id);put("source",saved.record.source.name);put("device",saved.record.device)
                            put("start",saved.record.start);put("end",saved.record.end);put("offset_seconds",saved.record.offsetSeconds)
                            put("derivation",derived.version);saved.record.stageAlgorithm?.let {put("stage_algorithm",it)}
                            put("staged_sleep_ms",derived.sleepMillis);put("awake_ms",derived.awakeMillis);put("unknown_ms",derived.unknownMillis);put("observed_awakenings",derived.awakenings)
                        })
                    }
                })}.toString()
                export.launch("temperature-insights-$date.json")
            }) {Text("Export insights with provenance")}
            Text(notice)
        }
    }
}

@Composable internal fun InsightDots(points:List<Pair<Double,Double>>,start:Double,end:Double,label:String) {
    val color=MaterialTheme.colorScheme.primary
    val line=MaterialTheme.colorScheme.outline
    Canvas(Modifier.fillMaxWidth().height(120.dp).semantics {contentDescription="$label; ${points.size} observations; "+points.joinToString {"${it.second}"}}) {
        val low=points.minOfOrNull {it.second} ?: 0.0
        val high=points.maxOfOrNull {it.second} ?: 1.0
        drawLine(line,Offset(0f,size.height-4.dp.toPx()),Offset(size.width,size.height-4.dp.toPx()))
        points.forEach {(x,y)->drawCircle(color,4.dp.toPx(),Offset(6.dp.toPx()+((x-start)/(end-start).coerceAtLeast(1.0)).toFloat()*(size.width-12.dp.toPx()),
            if(high==low)size.height/2 else 6.dp.toPx()+(1-(y-low)/(high-low)).toFloat()*(size.height-16.dp.toPx())))}
    }
}
