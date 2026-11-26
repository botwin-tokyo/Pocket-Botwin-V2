package com.pocketbotwin.app

import com.pocketbotwin.core.designsystem.PageNumberBadge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.calendar.ui.SharedCalendarScreen
import com.pocketbotwin.feature.lists.ui.SharedTodosScreen
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScheduleRoute(controller: ScheduleController, calendar: Boolean, onSetup: () -> Unit, localOpenToken: String? = null, local: @Composable () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    var shared by rememberSaveable(calendar) { mutableStateOf(state.configured) }
    LaunchedEffect(localOpenToken) { if(!localOpenToken.isNullOrBlank()) shared = false }
    var review by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (shared) PageNumberBadge()
            FilterChip(shared, { shared = true }, label = { Text(if(calendar) "Shared calendar" else "Shared daily tasks") })
            FilterChip(!shared, { shared = false }, label = { Text("On this device") })
        }
        if (!shared) Box(Modifier.weight(1f)) { local() }
        else if (!state.configured) Column(Modifier.padding(16.dp)) {
            Text("Connect your shared Calendar and To-dos.")
            Button(onClick = onSetup) { Text("Set up Schedule connection") }
        } else {
            state.message?.let { Text(it, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall) }
            if (state.pending?.state in setOf(ScheduleMutationState.PREPARED, ScheduleMutationState.SENDING, ScheduleMutationState.UNCERTAIN)) {
                Text("A previous change needs review. Read the latest backend records before sending another change.", Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error)
                Row {
                    TextButton(enabled = !state.busy, onClick = { review = "retry" }) { Text("Retry saved request") }
                    TextButton(enabled = !state.busy, onClick = { review = "ack" }) { Text("I reviewed the outcome") }
                }
            }
            TextButton(onClick = onSetup) { Text("Schedule connection") }
            Box(Modifier.weight(1f)) { if (calendar) SharedCalendarScreen(controller) else SharedTodosScreen(controller) }
        }
    }
    review?.let { action -> AlertDialog(onDismissRequest = { review = null }, title = { Text(if(action == "retry") "Retry the saved request?" else "Finish reviewing this request?") }, text = { Text(if(action == "retry") "The backend may already have applied this change. This sends the original saved request with the same operation identity, not a new change. Do not recreate an event whose reminder is incomplete." else "Confirm you checked the shared records and understand whether the change took effect. The receipt stays in the journal. This does not undo or cancel a backend change.") }, confirmButton = { TextButton(enabled = !state.busy, onClick = { scope.launch { if(action == "retry") controller.retryPending() else controller.acknowledgePending(); review = null } }) { Text("Confirm") } }, dismissButton = { TextButton(onClick = { review = null }) { Text("Cancel") } }) }
}

@Composable
fun ScheduleConnectionScreen(controller: ScheduleController, onBack: () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    val saved = controller.configuration()
    var endpoint by rememberSaveable { mutableStateOf(saved?.let { it.endpoint.origin + it.endpoint.pathScope } ?: "") }
    var key by remember { mutableStateOf("") }
    var writeKey by remember { mutableStateOf("") }
    var separate by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onBack) { Text("Back") }
        Text("SCHEDULE CONNECTION", style = MaterialTheme.typography.titleLarge)
        Text("Shared Calendar and daily To-dos use your V2 backend. Local-only events and lists remain on this device.")
        OutlinedTextField(endpoint, { endpoint = it; key = ""; writeKey = "" }, label = { Text("V2 HTTPS base URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(key, { key = it }, label = { Text("API key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
        Row { Checkbox(separate, { separate = it; writeKey = "" }); Text("Use a separate write key", Modifier.padding(top = 12.dp)) }
        if(separate) OutlinedTextField(writeKey, { writeKey = it }, label = { Text("Write API key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("Without a separate write key, the same key is used for reads and writes. Keys are encrypted in Android Keystore and bound to this endpoint.", style = MaterialTheme.typography.bodySmall)
        Button(enabled = !state.busy && key.isNotBlank() && (!separate || writeKey.isNotBlank()), onClick = { scope.launch { if(controller.configure(endpoint, key, if(separate) writeKey else "") is Outcome.Success) { key = ""; writeKey = "" } } }) { Text(if(state.busy) "Checking…" else "Test reads and save") }
        state.message?.let { Text(it) }
        if(state.configured) Text("Connection saved. Calendar and Lists now offer shared views.")
    }
}
