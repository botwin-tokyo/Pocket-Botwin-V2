package com.pocketbotwin.feature.workout

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.contracts.WorkoutHealthSource
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import java.time.*
import java.time.format.DateTimeFormatter

@Composable internal fun WorkoutHealthPanel(workout:Workout,source:WorkoutHealthSource) {
    var value by remember(workout.id) {mutableStateOf(WorkoutHealthContext(status="Loading saved ring context…"))}
    var error by remember {mutableStateOf("")};var refresh by remember {mutableIntStateOf(0)};val scope=rememberCoroutineScope()
    LaunchedEffect(workout.id,refresh,workout.endedAt) {while(true) {
        try {value=withContext(Dispatchers.IO){source.context(workout.startedAt,workout.endedAt ?: System.currentTimeMillis())};error=""}
        catch(c:CancellationException){throw c}catch(e:Exception){error=e.message.orEmpty()}
        delay(30000)
    }}
    fun action(block:suspend ()->Unit){scope.launch {try {block();refresh++}catch(e:Exception){error=e.message.orEmpty()}}}
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text("Ring & Health",style=MaterialTheme.typography.titleLarge);Text(value.status,style=MaterialTheme.typography.bodySmall)
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        if(value.samples.isEmpty())Text("No qualified BPM observations in this workout yet. Daily sampling remains on its existing schedule.")
        else {
            val bpms=value.samples.map {it.bpm}
            Text("${bpms.size} observations · ${bpms.min()}–${bpms.max()} BPM · sample mean %.0f".format(bpms.average()))
            Text("Sparse observations, not continuous heart rate or time in zones.",style=MaterialTheme.typography.bodySmall)
            HeartSamplePlot(value.samples,workout.startedAt,workout.endedAt ?: System.currentTimeMillis())
        }
        value.links.filter {it.kind!="heart_rate" && it.kind!="heart_rate_min" && it.kind!="heart_rate_max"}.groupBy {it.kind}.forEach {(kind,rows)->
            Text("${kind.replace('_',' ')} · ${rows.size} qualified intervals · latest ${rows.last().value} ${rows.last().unit.orEmpty()}",style=MaterialTheme.typography.bodySmall)
        }
        value.datedContext.forEach {Text(it,style=MaterialTheme.typography.bodySmall)}
        Row {TextButton(onClick={action {source.measure()}}){Text("Measure BPM")};TextButton(onClick={action {source.reconnect()}}){Text("Reconnect")};TextButton(onClick={refresh++}){Text("Refresh")}}
    }
}
@Composable private fun HeartSamplePlot(samples:List<WorkoutHeartSample>,start:Long,end:Long) {
    val color=MaterialTheme.colorScheme.primary;val min=(samples.minOf {it.bpm}-5).toFloat();val max=(samples.maxOf {it.bpm}+5).toFloat()
    Canvas(Modifier.fillMaxWidth().height(130.dp)) {
        samples.forEach {p->
            fun x(t:Long)=((t-start).toDouble()/(end-start).coerceAtLeast(1)).toFloat().coerceIn(0f,1f)*size.width
            val y=size.height-(p.bpm-min)/(max-min)*size.height
            drawLine(color.copy(alpha=.35f),Offset(x(p.start),y),Offset(x(p.end),y),5f)
            drawCircle(color,4.dp.toPx(),Offset(x(p.timestamp),y))
        }
    }
    val format=DateTimeFormatter.ofPattern("HH:mm")
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(Instant.ofEpochMilli(start).atZone(ZoneId.systemDefault()).format(format));Text(Instant.ofEpochMilli(end).atZone(ZoneId.systemDefault()).format(format))}
}
