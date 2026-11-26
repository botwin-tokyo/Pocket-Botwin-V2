package com.pocketbotwin.feature.workout

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.model.*
import java.time.*
import java.time.format.DateTimeFormatter

@Composable internal fun WorkoutWeekSummary(workouts:List<Workout>,day:LocalDate) {
    val zone=ZoneId.systemDefault();val days=(6 downTo 0).map {day.minusDays(it.toLong())}
    val totals=days.map {date->workouts.sumOf {workoutDailyMillis(it,date,zone)}}
    val accent=MaterialTheme.colorScheme.primary;val labels=DateTimeFormatter.ofPattern("MM/dd")
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text("This week · ${totals.sum()/60000} active + rest minutes",style=MaterialTheme.typography.titleMedium)
        Text("Today · ${totals.last()/60000} minutes")
        Canvas(Modifier.fillMaxWidth().height(90.dp)) {
            val max=totals.maxOrNull()?.coerceAtLeast(60000) ?: 60000;val step=size.width/7
            totals.forEachIndexed {i,v->val h=size.height*v/max.toFloat();drawRect(accent,Offset(i*step+4,size.height-h),Size((step-8).coerceAtLeast(1f),h))}
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){days.forEach {Text(it.format(labels),style=MaterialTheme.typography.labelSmall)}}
        Text("Completed sessions, split at midnight; pauses excluded.",style=MaterialTheme.typography.bodySmall)
    }
}

@Composable internal fun WorkoutProgress(workouts:List<Workout>,modifier:Modifier=Modifier) {
    val definitions=remember(workouts){workouts.flatMap {it.details?.snapshot?.exercises.orEmpty()}.map {it.exercise}.distinctBy {it.id}}
    var selected by remember {mutableStateOf("")};var metric by remember {mutableStateOf("External load volume")}
    val definition=definitions.firstOrNull {it.id==selected} ?: definitions.firstOrNull()
    val data=remember(workouts,definition?.id,metric) {workouts.filter {it.state==WorkoutState.COMPLETED}.mapNotNull {w->
        val ids=w.details?.snapshot?.exercises.orEmpty().filter {it.exercise.id==definition?.id}.map {it.instanceId}
        val sets=w.details?.sets.orEmpty().filter {it.instanceId in ids && !it.skipped}
        val value=when(metric) {
            "External load volume"->sets.filter {it.weightKg!=null && it.reps!=null}.takeIf {it.isNotEmpty()}?.sumOf {it.weightKg!!*it.reps!!}
            "Maximum external load"->sets.mapNotNull {it.weightKg}.maxOrNull()
            "Repetitions"->sets.mapNotNull {it.reps}.takeIf {it.isNotEmpty()}?.sum()?.toDouble()
            else->sets.mapNotNull {it.durationSeconds}.takeIf {it.isNotEmpty()}?.sum()?.toDouble()
        };value?.let {w.startedAt to it}
    }.sortedBy {it.first}}
    val unit=when(metric){"External load volume"->"kg·reps";"Maximum external load"->"kg";"Repetitions"->"reps";else->"seconds"}
    Column(modifier,verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Choice("Exercise",definition?.name.orEmpty(),definitions.map {it.name}){name->selected=definitions.firstOrNull {it.name==name}?.id.orEmpty()}
        Choice("Metric",metric,listOf("External load volume","Maximum external load","Repetitions","Work duration")){if(it.isNotBlank())metric=it}
        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            item {WorkoutWeekSummary(workouts,LocalDate.now())}
            item {ClippedPanel {
                Text("${definition?.name ?: "Log sets to see progress"}",style=MaterialTheme.typography.titleLarge)
                if(data.isEmpty())Text("No comparable performed values for this metric. Bodyweight or timed sets do not imply external load volume.")
                else {
                    Text("Best logged $metric · %.1f $unit".format(data.maxOf {it.second}),style=MaterialTheme.typography.titleMedium)
                    val color=MaterialTheme.colorScheme.primary
                    Canvas(Modifier.fillMaxWidth().height(150.dp)) {
                        val max=data.maxOf {it.second}.coerceAtLeast(1.0);val a=data.first().first;val span=(data.last().first-a).coerceAtLeast(1)
                        data.forEach {p->val x=8+((p.first-a).toDouble()/span*(size.width-16)).toFloat();val y=size.height-8-(p.second/max*(size.height-16)).toFloat();drawCircle(color,5.dp.toPx(),Offset(x,y))}
                    }
                    Text("Values reflect completed logged sets, including any logged warm-ups. Corrections update this chart.",style=MaterialTheme.typography.bodySmall)
                }
            }}
            items(data) {(time,value)->Text("${Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MMM d, HH:mm"))} · %.1f $unit".format(value))}
        }
    }
}
