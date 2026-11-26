package com.pocketbotwin.feature.health

import com.pocketbotwin.core.designsystem.PageNumberBadge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.designsystem.SectionHeader

/** Navigation only: opening Health must never acquire ownership of the ring. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HealthDashboardShell(status: String, onManage: () -> Unit, onMetrics: (() -> Unit)? = null,
    onInsights: (() -> Unit)? = null,
    resetToken:Int=0,
    activity: (@Composable () -> Unit)? = null, mind: (@Composable () -> Unit)? = null, vitals: @Composable () -> Unit) {
    var tab by remember { mutableStateOf("Vitals") }
    LaunchedEffect(resetToken){tab="Vitals"}
    Column(Modifier.fillMaxSize().padding(horizontal=12.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            Text("HEALTH",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.primary)
            PageNumberBadge()
            if(onMetrics!=null)TextButton(onClick=onMetrics){Text("Ring history")}
            TextButton(onClick=onManage){Text("Manage")}
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf("Activity", "Vitals", "Mind").forEach { name ->
                FilterChip(selected=tab==name, onClick={tab=name}, label={Text(name)})
            }
        }
        Box(Modifier.weight(1f)) {
            when(tab) {
                "Vitals" -> vitals()
                "Activity" -> if(activity!=null) activity() else HealthAvailabilityPage(false)
                else -> if(mind!=null) mind() else HealthAvailabilityPage(true)
            }
        }
        if(onInsights!=null) TextButton(onClick=onInsights,modifier=Modifier.fillMaxWidth()) {Text("Temperature & sleep insights")}
    }
}

@Composable
fun HealthMetricPanel(title: String, value: String, caption: String, onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit = {}) {
    ClippedPanel(modifier=Modifier.fillMaxWidth(), onClick=onClick) {
        Text(title.uppercase(), style=MaterialTheme.typography.titleLarge, color=MaterialTheme.colorScheme.primary)
        Text(value, style=MaterialTheme.typography.headlineMedium)
        Text(caption, style=MaterialTheme.typography.bodySmall, color=MaterialTheme.colorScheme.onSurfaceVariant)
        content()
    }
}

@Composable
private fun HealthAvailabilityPage(mind: Boolean) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical=12.dp),
        verticalArrangement=Arrangement.spacedBy(16.dp)) {
        ClippedPanel(Modifier.fillMaxWidth()) {
            Text(if(mind) "TAKE A MOMENT" else "YOUR DAILY ACTIVITY", style=MaterialTheme.typography.headlineMedium)
            val color=MaterialTheme.colorScheme.primary
            Canvas(Modifier.fillMaxWidth().height(116.dp).clearAndSetSemantics { }) {
                val diameter=size.height*.82f
                repeat(3) { i ->
                    val d=diameter-i*22.dp.toPx()
                    if(d>0) drawArc(color.copy(alpha=.65f-i*.15f), if(mind) 0f else -90f,
                        if(mind) 360f else 280f, false,
                        Offset((size.width-d)/2,(size.height-d)/2), Size(d,d), style=Stroke(3.dp.toPx()))
                }
            }
            Text(if(mind) "A space for your wellbeing." else "Movement, at a glance.", style=MaterialTheme.typography.titleMedium)
            Text(if(mind) "Mood check-ins, guided breathing and meditation are planned. No sessions are being recorded yet."
                else "Steps, active time and energy will appear after their data sources are connected and verified. No activity totals are available yet.",
                style=MaterialTheme.typography.bodyMedium)
        }
        Text(if(mind) "COMING TO MIND" else "ACTIVITY FEATURES", style=MaterialTheme.typography.labelLarge)
        (if(mind) listOf("Mood check-in" to "Your own daily reflection", "Breathing" to "A guided pause", "Stress" to "Ring data requires validation")
        else listOf("Steps & goals" to "Daily totals and weekly trends", "Workouts" to "Sessions and progress", "Activity insights" to "Only when supported by real data"))
            .forEach { (title, detail) ->
                ClippedPanel(Modifier.fillMaxWidth()) {
                    Text(title, style=MaterialTheme.typography.titleMedium)
                    Text(detail, style=MaterialTheme.typography.bodySmall)
                    Text("Planned", style=MaterialTheme.typography.labelSmall, color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        Text("Heart rate and sleep are available in Vitals.", style=MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
    }
}
