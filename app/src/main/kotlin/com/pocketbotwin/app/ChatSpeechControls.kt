package com.pocketbotwin.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.HomeUiState
import kotlinx.coroutines.*

@Composable
fun ChatSpeechControls(state: HomeUiState, root: AppCompositionRoot) {
    val context = LocalContext.current
    val controller = remember(root) { ChatSpeechController(context, root.secrets) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var enabled by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    val eligible = remember { mutableSetOf<RequestId>() }
    fun stop() { job?.cancel(); controller.stop(); job = null }
    DisposableEffect(lifecycle, controller) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) { enabled = false; eligible.clear(); stop(); status = null } }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop(); controller.close() }
    }
    LaunchedEffect(state.conversation?.id) { eligible.clear(); stop(); status = null }
    LaunchedEffect(enabled, state.runs) {
        if (!enabled) return@LaunchedEffect
        state.runs.filter { it.state.isActive && it.conversationId == state.conversation?.id }.forEach { eligible.add(it.requestId) }
        val completed = state.runs.firstOrNull { it.state == RunState.COMPLETED && it.requestId in eligible && it.partialText.isNotBlank() }
        if (completed != null && job?.isActive != true) {
            eligible.remove(completed.requestId)
            job = scope.launch {
                status = "Preparing spoken response…"
                try { controller.speak(completed) { status = "Speaking response…" }; status = "Speech finished" }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { status = "Speech unavailable. Your text response is saved." }
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = {
                if (enabled) { enabled = false; eligible.clear(); stop(); status = null }
                else if (!controller.configured()) status = "Kokoro credentials have not been configured on this device."
                else { enabled = true; status = "New replies will be spoken by Kokoro while chat is open." }
            }) { Text(if (enabled) "Voice replies: ON" else "Voice replies: OFF") }
            if (job?.isActive == true) TextButton(onClick = { eligible.clear(); stop(); status = "Speech stopped" }) { Text("Stop speech") }
        }
        status?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
    }
}
