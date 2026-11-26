package com.pocketbotwin.app

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.designsystem.CurrentDayEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.*
import java.time.format.DateTimeFormatter
import java.text.NumberFormat

@Composable
fun PhoneStepsRoute(controller:PhoneStepsController,compact:Boolean=false,onDetails:()->Unit={},onRing:()->Unit={}) {
    val state by controller.state.collectAsStateWithLifecycle()
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var permissionNotice by remember {mutableStateOf("")}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {granted->
        if(granted){permissionNotice="";if(state.settings.stopPending)controller.finishPause() else controller.startRecording()}
        else permissionNotice="Physical activity permission is needed for phone steps. You can allow it in Android app settings."
    }
    LaunchedEffect(controller,lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while(true) {controller.refresh();delay(60_000)}
        }
    }
    val enable:()->Unit={if(controller.permissionGranted())controller.startRecording() else permission.launch(Manifest.permission.ACTIVITY_RECOGNITION);Unit}
    if(compact) PhoneStepsCard(state,onDetails)
    else PhoneStepsScreen(state,permissionNotice,controller.permissionGranted(),enable,
        onRefresh={scope.launch {controller.refresh()}},onPause={controller.stopRecording()},
        onGoal={controller.changeGoal(it)},onRing=onRing)
}

private fun stepsNumber(value:Long?)=value?.let {NumberFormat.getIntegerInstance().format(it)} ?: "--"
private fun stepClock(time:Long,zone:ZoneId)=Instant.ofEpochMilli(time).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))

@Composable
private fun StepGoalRing(total:Long?,goal:Int,modifier:Modifier=Modifier) {
    val accent=MaterialTheme.colorScheme.primary;val track=MaterialTheme.colorScheme.surfaceVariant
    val fraction=((total ?: 0).toFloat()/goal).coerceIn(0f,1f)
    Box(modifier,contentAlignment=Alignment.Center) {
        Canvas(Modifier.fillMaxSize().semantics {contentDescription="${stepsNumber(total)} phone steps; goal $goal"}) {
            val inset=10.dp.toPx();val diameter=minOf(size.width,size.height)-2*inset
            val origin=Offset((size.width-diameter)/2,(size.height-diameter)/2)
            drawArc(track,-90f,360f,false,origin,Size(diameter,diameter),style=Stroke(10.dp.toPx()))
            if(fraction>0)drawArc(accent,-90f,360f*fraction,false,origin,Size(diameter,diameter),style=Stroke(10.dp.toPx(),cap=StrokeCap.Round))
        }
        Text(if(total==null)"--" else "${(fraction*100).toInt()}%",style=MaterialTheme.typography.titleLarge,color=accent)
    }
}

@Composable
fun PhoneStepsCard(state:PhoneStepsState,onOpen:()->Unit) {
    val largeText=androidx.compose.ui.platform.LocalDensity.current.fontScale>1.3f
    val zone=ZoneId.of(state.settings.zone);val today=LocalDate.now(zone).toString()
    val total=phoneStepTotal(state.days.filter {it.date==today && it.zone==zone.id})
    ClippedPanel(Modifier.fillMaxWidth().testTag("phone-steps-card"),onClick=onOpen) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("TODAY'S STEPS",style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.primary)
                Text(stepsNumber(total),style=if(largeText)MaterialTheme.typography.titleLarge else MaterialTheme.typography.displaySmall)
                Text("Phone / ${if(state.settings.enabled && state.settings.subscribed)"Recording enabled" else if(state.settings.enabled)"Starting recording" else "Paused"}",style=MaterialTheme.typography.bodySmall)
            }
            StepGoalRing(total,state.settings.goal,Modifier.size(100.dp))
        }
        TextButton(onClick=onOpen) {Text(if(state.settings.enabled)"Steps & daily goal" else "Set up phone steps")}
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhoneStepsScreen(state:PhoneStepsState,permissionNotice:String,permissionGranted:Boolean,
    onEnable:()->Unit,onRefresh:()->Unit,onPause:()->Unit,onGoal:(Int)->Unit,onRing:()->Unit) {
    val largeText=androidx.compose.ui.platform.LocalDensity.current.fontScale>1.3f
    val zone=ZoneId.of(state.settings.zone)
    var date by remember {mutableStateOf(LocalDate.now(zone))}
    CurrentDayEffect(zone.id) {date=it}
    val today=LocalDate.now(zone)
    val records=state.days.filter {it.date==date.toString() && it.zone==zone.id}
    val total=phoneStepTotal(records)
    var goalOpen by remember {mutableStateOf(false)}
    var goalText by remember {mutableStateOf("")}
    var hourlyDetails by remember {mutableStateOf(false)}
    var pauseOpen by remember {mutableStateOf(false)}
    LazyColumn(Modifier.fillMaxSize().testTag("phone-steps-page"),verticalArrangement=Arrangement.spacedBy(14.dp),contentPadding=PaddingValues(12.dp)) {
        item {
            FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                TextButton(onClick={date=date.minusDays(1)}){Text("Previous")}
                TextButton(onClick={date=today}){Text("Today")}
                TextButton(enabled=date<today,onClick={date=date.plusDays(1)}){Text("Next")}
            }
            Text(date.format(DateTimeFormatter.ofPattern("EEEE, MMM d")),style=MaterialTheme.typography.titleMedium)
        }
        item {
            ClippedPanel(Modifier.fillMaxWidth()) {
                Text("PHONE STEPS",style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.primary)
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stepsNumber(total),Modifier.testTag("phone-step-total"),style=if(largeText || stepsNumber(total).length>5)MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displayLarge)
                        Text("of ${stepsNumber(state.settings.goal.toLong())} daily goal",style=MaterialTheme.typography.bodyMedium)
                        Text(if(total==null)"No saved reading for this day" else "Recorded steps",style=MaterialTheme.typography.labelMedium)
                    }
                    StepGoalRing(total,state.settings.goal,Modifier.size(if(largeText)80.dp else 120.dp))
                }
                TextButton(onClick={goalText=state.settings.goal.toString();goalOpen=true}){Text("Change daily goal")}
                if(state.busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(state.message,style=MaterialTheme.typography.bodySmall)
                if(permissionNotice.isNotBlank())Text(permissionNotice,color=MaterialTheme.colorScheme.error)
                if(state.lastSync>0)Text("Last imported ${Instant.ofEpochMilli(state.lastSync).atZone(zone).format(DateTimeFormatter.ofPattern("MMM d, HH:mm"))}",style=MaterialTheme.typography.labelSmall)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    if(!state.settings.enabled || !permissionGranted)Button(enabled=!state.busy && (!state.settings.stopPending || !permissionGranted),onClick=onEnable){Text(if(permissionGranted)"Enable phone steps" else "Allow Physical activity")}
                    if(state.settings.enabled) {
                        OutlinedButton(enabled=!state.busy,onClick=onRefresh){Text("Refresh steps")}
                        TextButton(enabled=!state.busy,onClick={pauseOpen=true}){Text("Pause steps")}
                    }
                    if(state.settings.stopPending)OutlinedButton(enabled=!state.busy,onClick=onRefresh){Text("Finish pausing")}
                }
            }
        }
        item {
            ClippedPanel(Modifier.fillMaxWidth()) {
                Text("HOURLY ACTIVITY",style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.primary)
                if(total==null)Text("Hourly bars appear after the first successful import.")
                else {
                    StepHours(records.flatMap {it.intervals},date,zone)
                    TextButton(onClick={hourlyDetails=!hourlyDetails}){Text(if(hourlyDetails)"Hide hourly details" else "Hourly details")}
                    if(hourlyDetails)records.flatMap {it.intervals}.sortedBy {it.start}.forEach {interval->
                        Text("${stepClock(interval.start,zone)}-${stepClock(interval.end,zone)}   ${stepsNumber(interval.count)} steps",style=MaterialTheme.typography.bodySmall)
                    }
                    if(records.all {it.intervals.isEmpty()})Text("No steps reported in the imported period.")
                    records.forEach {Text("Imported ${stepClock(it.coverageStart,zone)}-${stepClock(it.coverageEnd,zone)}",style=MaterialTheme.typography.labelSmall)}
                }
            }
        }
        item {
            ClippedPanel(Modifier.fillMaxWidth()) {
                Text("PAST SEVEN DAYS",style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.primary)
                val days=(6 downTo 0).map {date.minusDays(it.toLong())}
                val totals=days.map {d->phoneStepTotal(state.days.filter {it.date==d.toString() && it.zone==zone.id})}
                val max=maxOf(1L,totals.filterNotNull().maxOrNull() ?: 1L)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp),verticalAlignment=Alignment.Bottom) {
                    days.forEachIndexed {index,d->
                        Column(Modifier.weight(1f).clickable {date=d}.semantics {contentDescription="$d: ${stepsNumber(totals[index])} recorded phone steps"},horizontalAlignment=Alignment.CenterHorizontally) {
                            Text(stepsNumber(totals[index]),style=MaterialTheme.typography.labelSmall)
                            val accent=MaterialTheme.colorScheme.primary;val track=MaterialTheme.colorScheme.surfaceVariant
                            Canvas(Modifier.fillMaxWidth().height(85.dp)) {
                                drawRoundRect(track,cornerRadius=androidx.compose.ui.geometry.CornerRadius(6.dp.toPx()))
                                val h=size.height*((totals[index] ?: 0).toFloat()/max)
                                if(h>0)drawRect(accent,Offset(0f,size.height-h),Size(size.width,h))
                            }
                            Text(d.format(DateTimeFormatter.ofPattern("EEE")),style=MaterialTheme.typography.labelSmall)
                            Text(d.dayOfMonth.toString(),style=MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Text("-- means no saved reading",style=MaterialTheme.typography.labelSmall)
            }
        }
        item {
            Text("Carry your phone to record steps. Collection continues through Google Play services while this page is closed; imports may be delayed by Android.",style=MaterialTheme.typography.bodySmall)
            Text("Recording time zone: ${zone.id}. Only recorded periods are shown; paused or missing periods are not estimated.",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick=onRing){Text("View ring step records separately")}
        }
    }
    if(goalOpen)AlertDialog(onDismissRequest={goalOpen=false},title={Text("Daily step goal")},text={
        OutlinedTextField(goalText,{goalText=it.filter(Char::isDigit).take(6)},label={Text("100-100,000 steps")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
    },confirmButton={TextButton(enabled=goalText.toIntOrNull() in 100..100000,onClick={onGoal(goalText.toInt());goalOpen=false}){Text("Save goal")}},dismissButton={TextButton(onClick={goalOpen=false}){Text("Cancel")}})
    if(pauseOpen)AlertDialog(onDismissRequest={pauseOpen=false},title={Text("Pause phone steps?")},text={Text("Saved history stays in Pocket Botwin. New steps will not be collected until you enable recording again.")},confirmButton={TextButton(onClick={pauseOpen=false;onPause()}){Text("Pause recording")}},dismissButton={TextButton(onClick={pauseOpen=false}){Text("Keep recording")}})
}

@Composable
private fun StepHours(intervals:List<StepInterval>,date:LocalDate,zone:ZoneId) {
    val start=date.atStartOfDay(zone).toInstant().toEpochMilli()
    val end=date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    val accent=MaterialTheme.colorScheme.primary;val track=MaterialTheme.colorScheme.surfaceVariant
    val max=maxOf(1L,intervals.maxOfOrNull {it.count} ?: 1)
    Canvas(Modifier.fillMaxWidth().height(125.dp).semantics {contentDescription="Hourly recorded phone steps. Use Hourly details for exact times and counts."}) {
        val span=(end-start).toFloat()
        drawLine(track,Offset(0f,size.height),Offset(size.width,size.height),2.dp.toPx())
        intervals.forEach {v->
            val x=(v.start-start)/span*size.width;val w=(v.end-v.start)/span*size.width
            val h=v.count.toFloat()/max*(size.height-8.dp.toPx())
            if(h>0)drawRect(accent,Offset(x+1.dp.toPx(),size.height-h),Size((w-2.dp.toPx()).coerceAtLeast(1f),h))
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().height(24.dp)) {
        listOf(0,6,12,18,24).forEach {h->
            val instant=if(h==24)end else date.atTime(h,0).atZone(zone).toInstant().toEpochMilli()
            val fraction=(instant-start).toFloat()/(end-start)
            Text("%02d:00".format(h),Modifier.offset(x=(maxWidth-38.dp)*fraction).width(38.dp),
                style=MaterialTheme.typography.labelSmall,textAlign=androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}
