package com.pocketbotwin.feature.workout

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.designsystem.CurrentDayEffect
import com.pocketbotwin.core.model.*
import java.time.LocalDate

/** Read-only totals from the same ledger used by the Workout page. */
@Composable fun HealthExerciseSummary(workouts:List<Workout>) {
    var today by remember {mutableStateOf(LocalDate.now())}
    CurrentDayEffect {today=it}
    val completed=workouts.filter {it.state==WorkoutState.COMPLETED}
    val total=completed.sumOf {it.durationMillis ?: 0L}
    val groups=completed.groupBy {it.activity}.entries.sortedByDescending {(_,rows)->rows.sumOf {it.durationMillis ?: 0L}}
    LazyColumn(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(vertical=12.dp)) {
        item {
            Text("Exercise overview",style=MaterialTheme.typography.headlineSmall)
            Text("Assault bike, library routines and all logged activities combined.")
        }
        item {WorkoutWeekSummary(workouts,today)}
        item {ClippedPanel(Modifier.fillMaxWidth()) {
            Text("All-time exercise",style=MaterialTheme.typography.titleLarge)
            Text(workoutTime(total),style=MaterialTheme.typography.headlineMedium)
            Text("${completed.size} completed sessions · ${completed.sumOf {it.details?.sets?.count {set->!set.skipped} ?: 0}} logged sets")
            Text("Active + rest time; pauses excluded. Includes explicitly corrected durations.",style=MaterialTheme.typography.bodySmall)
        }}
        if(groups.isEmpty())item {Text("Finish a session in Workout to begin your exercise totals.")}
        items(groups,key={it.key}) {(activity,rows)->
            val duration=rows.sumOf {it.durationMillis ?: 0L}
            ClippedPanel(Modifier.fillMaxWidth()) {
                Text(workoutActivities[activity] ?: activity.replace('_',' '),style=MaterialTheme.typography.titleMedium)
                Text("${rows.size} sessions · ${workoutTime(duration)}")
                LinearProgressIndicator(progress={if(total>0)(duration.toDouble()/total).toFloat() else 0f},modifier=Modifier.fillMaxWidth())
            }
        }
        if(workouts.any {it.running})item {Text("Workout in progress. It joins these totals when finished.")}
        item {Text("Open Workout in the left navigation to start your bike timer, follow a routine or review individual sessions.",style=MaterialTheme.typography.bodyMedium)}
    }
}
