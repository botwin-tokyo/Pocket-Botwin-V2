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
import com.pocketbotwin.feature.notes.ui.SharedNotesScreen
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable fun SharedNotesRoute(controller: SharedNotesController, onSetup: () -> Unit, localOpenToken: String? = null, local: @Composable () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    var shared by rememberSaveable { mutableStateOf(state.configured) }
    LaunchedEffect(localOpenToken) { if(!localOpenToken.isNullOrBlank()) shared = false }
    var review by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (shared) PageNumberBadge()
            FilterChip(shared, { shared = true }, label = { Text("Shared notes") })
            FilterChip(!shared, { shared = false }, label = { Text("On this device") })
        }
        if(!shared) Box(Modifier.weight(1f)) { local() }
        else if(!state.configured) Button(onClick = onSetup) { Text("Set up Notes connection") }
        else {
            if(state.pending?.state in setOf(NoteWriteState.PREPARED, NoteWriteState.SENDING, NoteWriteState.UNCERTAIN)) {
                Text("A saved Notes change needs review. Refresh the list before retrying or acknowledging its outcome.", Modifier.padding(12.dp))
                Row {
                    TextButton(enabled = !state.busy, onClick = { review = "retry" }) { Text("Retry saved Notes request") }
                    TextButton(enabled = !state.busy, onClick = { review = "ack" }) { Text("Review complete") }
                }
            }
            TextButton(onClick = onSetup) { Text("Notes connection") }
            Box(Modifier.weight(1f)) { SharedNotesScreen(controller) }
        }
    }
    review?.let { action -> AlertDialog(onDismissRequest = { review = null }, title = { Text("Review saved Notes request") },
        text = { Text(if(action == "retry") "Resend the original saved request with the same key? It may already have succeeded. Do not create a replacement note." else "Confirm you checked the shared records and know what happened. This archives the receipt; it does not undo the change. Acknowledge only after locating any note that was created.") },
        confirmButton = { TextButton(enabled = !state.busy, onClick = { scope.launch { if(action == "retry") controller.retryPending() else controller.acknowledgePending(); review = null } }) { Text("Confirm") } },
        dismissButton = { TextButton(onClick = { review = null }) { Text("Cancel") } }) }
}

@Composable fun NotesConnectionScreen(controller: SharedNotesController, schedule: ScheduleController, onBack: () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    val saved = controller.configuration()
    var endpoint by rememberSaveable { mutableStateOf(saved?.let { it.endpoint.origin + it.endpoint.pathScope } ?: schedule.configuration()?.let { it.endpoint.origin + it.endpoint.pathScope }.orEmpty()) }
    var key by remember { mutableStateOf("") }
    var writeKey by remember { mutableStateOf("") }
    var separate by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = onBack) { Text("Back") }
        Text("SHARED NOTES CONNECTION", style = MaterialTheme.typography.titleLarge)
        Text("Notes uses V2 as its authority. Backup and memory delivery happen on the backend. Your device-only notes remain separate.")
        schedule.configuration()?.let { config ->
            Button(enabled = !state.busy, onClick = { scope.launch { controller.useScheduleConnection(config) } }) { Text("Use Calendar & To-do connection") }
        }
        OutlinedTextField(endpoint, { endpoint = it; key = ""; writeKey = "" }, label = { Text("V2 HTTPS base URL") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(key, { key = it }, label = { Text("Notes API key") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        Row { Checkbox(separate, { separate = it; writeKey = "" }); Text("Separate write key", Modifier.padding(top = 12.dp)) }
        if(separate) OutlinedTextField(writeKey, { writeKey = it }, label = { Text("Notes write API key") }, visualTransformation = PasswordVisualTransformation())
        Button(enabled = !state.busy && key.isNotBlank() && (!separate || writeKey.isNotBlank()), onClick = { scope.launch {
            if(controller.configure(endpoint, key, if(separate) writeKey else "") is Outcome.Success) { key = ""; writeKey = "" }
        } }) { Text("Test Notes reads and save") }
        state.message?.let { Text(it) }
        if(state.configured) Text("Shared Notes is connected. Credentials are encrypted and separately bound to this Notes endpoint.")
    }
}
