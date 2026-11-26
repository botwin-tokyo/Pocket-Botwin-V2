package com.pocketbotwin.feature.breathing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.BreathingRepository
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.designsystem.CurrentDayEffect
import java.time.*

@Composable fun BreathMetrics(repo:BreathingRepository,onOpen:(String?)->Unit) {
    val sessions by repo.sessions.collectAsState();var today by remember {mutableStateOf(LocalDate.now())};CurrentDayEffect {today=it}
    var metric by remember {mutableStateOf("fvc")};var error by remember {mutableStateOf("")};val zone=ZoneId.systemDefault()
    var source by remember {mutableStateOf<String?>(null)}
    LaunchedEffect(repo){try {repo.load()}catch(e:Exception){error=e.message.orEmpty()}}
    val start=today.minusDays(29).atStartOfDay(zone).toInstant().toEpochMilli();val end=today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val rows=breathingHistory(sessions,today,zone,source);val ink=MaterialTheme.colorScheme.primary
    LazyColumn(Modifier.fillMaxSize().padding(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item {Text("Breathing metrics",style=MaterialTheme.typography.headlineSmall);Text("$today • last 30 days • discrete tests");if(error.isNotBlank())Text(error);OutlinedButton(onClick={onOpen(null)}){Text("Open Breathing / start test")}}
        item {Row(Modifier.horizontalScroll(rememberScrollState())) {listOf(null,"MIR_BLE","MIR_CSV","MANUAL").forEach {kind->FilterChip(selected=source==kind,onClick={source=kind},label={Text(when(kind){"MIR_BLE"->"Device";"MIR_CSV"->"Imported";"MANUAL"->"Manual";else->"All sources"})})}}}
        item {Row {listOf("fvc","fev1","pef").forEach {key->FilterChip(selected=metric==key,onClick={metric=key},label={Text(breathLabel(key))})}}
            Text("${breathLabel(metric)} (${breathUnits[metric]}) • each dot is one selected real trial per session")
            val points=rows.mapNotNull {s->s.metrics[metric]?.let {s.at to it}};val max=maxOf(1.0,points.maxOfOrNull {it.second}?:0.0)
            Canvas(Modifier.fillMaxWidth().height(150.dp)){drawLine(ink.copy(alpha=.3f),Offset(0f,size.height-1),Offset(size.width,size.height-1));points.forEach {(at,value)->drawCircle(ink,5.dp.toPx(),Offset(((at-start).toDouble()/(end-start)*size.width).toFloat(),(size.height*(1-value/max)).toFloat()))}}
            Text("0–${"%.1f".format(max)} ${breathUnits[metric]} • ${today.minusDays(29)} to $today",style=MaterialTheme.typography.bodySmall)
        }
        if(rows.isEmpty())item {Text("No saved breathing tests in this range. Older readings retain their original dates.")}
        if(rows.isEmpty())sessions.filter {it.status=="SAVED"&&(source==null||it.source==source)}.maxByOrNull {it.at}?.let {latest->item {Text("Latest saved test (outside this range)");SummaryCard(latest){onOpen(latest.id)}}}
        items(rows.reversed(),key={it.id}){s->SummaryCard(s){onOpen(s.id)}}
    }
}
