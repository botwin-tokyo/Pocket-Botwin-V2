package com.pocketbotwin.feature.health

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun chartTimeLabels(start:Long,end:Long,zone:ZoneId):List<String> =
    (0..4).map { index ->
        Instant.ofEpochMilli(start+(end-start)*index/4).atZone(zone)
            .format(DateTimeFormatter.ofPattern("HH:mm"))
    }

/** Same elapsed-time scale as the plot, including midnight and DST transitions. */
@Composable fun ChartTimeAxis(start:Long,end:Long,zone:ZoneId=ZoneId.systemDefault()) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        chartTimeLabels(start,end,zone).forEach { Text(it,style=MaterialTheme.typography.labelSmall) }
    }
    val format=DateTimeFormatter.ofPattern("MMM d, HH:mm")
    Text("${Instant.ofEpochMilli(start).atZone(zone).format(format)} - ${Instant.ofEpochMilli(end).atZone(zone).format(format)}",
        style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
}
