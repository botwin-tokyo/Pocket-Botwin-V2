package com.pocketbotwin.core.designsystem

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.ZoneId

/** Reset the date on page entry/resume, and roll over while the page stays open. */
@Composable
fun CurrentDayEffect(zoneId: String = ZoneId.systemDefault().id, onToday: (LocalDate) -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val callback by rememberUpdatedState(onToday)
    LaunchedEffect(lifecycle, zoneId) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var day = LocalDate.now(ZoneId.of(zoneId))
            callback(day)
            while (true) {
                delay(1_000)
                val current = LocalDate.now(ZoneId.of(zoneId))
                if (current != day) { day = current; callback(day) }
            }
        }
    }
}
