package com.pocketbotwin.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.health.*
import java.time.*

@Composable internal fun SleepInsightsCards(root:AppCompositionRoot,records:List<SavedSleep>,date:LocalDate) {
    val nights=remember(records,date) {mainSleepNights(records).filter {LocalDate.parse(it.record.wakeDate) in date.minusDays(27)..date}}
    var selectedId by remember {mutableStateOf<String?>(null)}
    val selected=nights.firstOrNull {it.id==selectedId} ?: nights.lastOrNull()
    Column(verticalArrangement=Arrangement.spacedBy(14.dp)) {
        HealthMetricPanel("Sleep rhythm","${nights.size} NIGHTS","Recorded main sleep sessions · past 28 days") {
            listOf(7L,28L).forEach {days ->
                val period=nights.filter {LocalDate.parse(it.record.wakeDate)>=date.minusDays(days-1)}
                val bed=clockConsistencyMinutes(period,false)
                val wake=clockConsistencyMinutes(period,true)
                Text("$days days · ${period.size} nights",style=MaterialTheme.typography.titleSmall)
                Text("Bedtime variation: "+(bed?.let {"%.0f min".format(it)} ?: "Not enough consistent clock data"))
                Text("Wake-time variation: "+(wake?.let {"%.0f min".format(it)} ?: "Not enough consistent clock data"))
            }
            Text("Mean absolute difference from your average clock time. Recorded local offsets preserve travel/DST context.",style=MaterialTheme.typography.bodySmall)
            val preference by root.sleepSync.state.collectAsState()
            Text("Preferred sleep: ${preference.window.bedtime}–${preference.window.wake} · actual records are not clipped",style=MaterialTheme.typography.labelSmall)
            InsightDots(nights.map {LocalDate.parse(it.record.wakeDate).toEpochDay().toDouble() to it.record.spanMillis/3600000.0},date.minusDays(27).toEpochDay().toDouble(),date.toEpochDay().toDouble(),"Recorded sleep interval hours")
        }
        if(selected!=null) {
            val record=selected.record
            val insight=remember(record) {sleepInsight(record)}
            val metrics by remember(record.start,record.end) {root.health.metrics.observeMetrics(record.start,record.end+1,10000)}.collectAsState(HealthMetricRange())
            HealthMetricPanel("Sleep detail",record.wakeDate,"${record.source.name.lowercase()} · ${record.stageAlgorithm ?: "No stage algorithm"}") {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    val index=nights.indexOf(selected)
                    TextButton(enabled=index>0,onClick={selectedId=nights[index-1].id}) {Text("Earlier night")}
                    TextButton(enabled=index<nights.lastIndex,onClick={selectedId=nights[index+1].id}) {Text("Later night")}
                }
                Text("${insight.sleepMillis/60000} min staged asleep · ${insight.awakeMillis/60000} min observed awake",style=MaterialTheme.typography.titleMedium)
                Text("${insight.unknownMillis/60000} min unknown · ${insight.awakenings} observed awakenings",style=MaterialTheme.typography.bodySmall)
                val colors=listOf(MaterialTheme.colorScheme.tertiary,MaterialTheme.colorScheme.primary.copy(alpha=.55f),MaterialTheme.colorScheme.primary,MaterialTheme.colorScheme.secondary,MaterialTheme.colorScheme.surfaceVariant)
                Canvas(Modifier.fillMaxWidth().height(64.dp).semantics {contentDescription="Sleep stages: "+insight.stageMillis.entries.joinToString {"${it.key} ${it.value/60000} minutes"}}) {
                    drawRect(colors[4])
                    record.stages.forEach {bin ->
                        val x=(bin.start-record.start).toFloat()/record.spanMillis*size.width
                        val width=(bin.end-bin.start).toFloat()/record.spanMillis*size.width
                        drawRect(colors[bin.stage.ordinal],Offset(x,0f),Size(width,size.height))
                    }
                }
                ChartTimeAxis(record.start,record.end,ZoneOffset.ofTotalSeconds(record.offsetSeconds))
                Text("Awake / Light / Deep / REM / Unknown",style=MaterialTheme.typography.labelSmall)
                insight.stageMillis.forEach {(stage,millis)->Text("${stage.name.lowercase()}: ${millis/60000} min",style=MaterialTheme.typography.bodySmall)}
                Text("Awakenings count contiguous awake runs of at least one minute bracketed by observed sleep. Unknown gaps are excluded; this is not a clinical arousal count.",style=MaterialTheme.typography.bodySmall)
            }
            val allowed=setOf("heart_rate","hr","sdnn","rmssd","respiration_rate","spo2","oxygen_saturation","skin_temperature_processed")
            val groups=metrics.observations.filter {it.qualified && it.device==record.device && it.kind in allowed && it.start>=record.start && it.end<=record.end}
                .groupBy {listOf(it.kind,it.statistic,it.decoderVersion,it.device)}
            if(metrics.total!=metrics.observations.size.toLong()) Text("Overnight metrics exceed the loaded range; summaries withheld.")
            else if(groups.isEmpty()) Text("No qualified overnight vital series for this sleep record. Check Ring history for processing receipts.")
            else groups.entries.sortedBy {it.key.first()}.forEach {(key,rows) ->
                val coverage=coveredMillis(rows,record.start,record.end)
                HealthMetricPanel(key.first().replace('_',' '),"%.1f–%.1f %s".format(rows.minOf {it.value},rows.maxOf {it.value},rows.first().unit ?: ""),"Observed range · ${rows.size} records · experimental") {
                    InsightDots(rows.map {it.end.toDouble() to it.value},record.start.toDouble(),record.end.toDouble(),key.first()+" "+(rows.first().unit ?: ""))
                    ChartTimeAxis(record.start,record.end,ZoneOffset.ofTotalSeconds(record.offsetSeconds))
                    Text("${coverage/60000} minutes spanned by recorded bins / ${record.spanMillis/60000} sleep-interval minutes",style=MaterialTheme.typography.bodySmall)
                    if(key.first()=="oxygen_saturation")Text("A minute summary does not imply 60 valid oxygen samples.",style=MaterialTheme.typography.labelSmall)
                    Text(key[1]+" · "+key[2],style=MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
