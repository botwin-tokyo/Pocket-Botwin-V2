package com.pocketbotwin.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketbotwin.core.model.*
import java.time.Instant
import kotlinx.coroutines.launch

/** Separate foreground-only pairing screen. All remote traffic requires a visible user action. */
@Composable
fun PhoneBridgeRoute(controller: PhoneBridgeController, onBack: () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current
    var endpoint by remember { mutableStateOf("") }
    var endpointProfile by remember { mutableStateOf("") }
    var connection by remember { mutableStateOf("") }
    var device by remember { mutableStateOf("") }
    var node by remember { mutableStateOf("") }
    var remoteProfile by remember { mutableStateOf("") }
    var session by remember { mutableStateOf("") }
    var expiry by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var disconnectConfirm by remember { mutableStateOf(false) }
    LaunchedEffect(controller) { controller.load() }
    LaunchedEffect(state.configuration) {
        state.configuration?.let { config ->
            endpoint = config.endpoint.origin + config.endpoint.pathScope; endpointProfile = config.endpoint.remoteProfile.orEmpty()
            connection = config.connectionId.value; device = config.deviceId.value; node = config.principal.nodeId.value
            remoteProfile = config.principal.remoteProfile; session = config.principal.remoteSessionId
            expiry = Instant.ofEpochMilli(config.expiresAtEpochMillis).toString()
        }
    }
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) { token = ""; controller.pause() } }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { token = ""; lifecycle.lifecycle.removeObserver(observer); controller.pause() }
    }
    BackHandler { token = ""; controller.pause(); onBack() }
    val pairingEnabled = !state.busy && state.requests.none { it.approval != null && it.result == null }
    Column(Modifier.fillMaxSize()) {
        TextButton(onClick = { token = ""; controller.pause(); onBack() }) { Text("Back to settings") }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                Text("Optional phone companion", style = MaterialTheme.typography.headlineSmall)
                Text("Pocket phone-bridge/1 is a separately configured owner-operated queue. It is not a stock Hermes phone endpoint.")
                Text("This screen supports selected app-record reads with exact approval. No microphone, camera, location or other-app notification listener is enabled.", style = MaterialTheme.typography.bodySmall)
            }
            item { Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(state.status)
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            } } }
            item { Text("1. Exact server and authenticated identity", style = MaterialTheme.typography.titleMedium) }
            item { OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), enabled = pairingEnabled, singleLine = true, label = { Text("HTTPS phone base URL, including /pocket/v1/phone") }) }
            item { OutlinedTextField(endpointProfile, { endpointProfile = it }, Modifier.fillMaxWidth(), enabled = pairingEnabled, singleLine = true, label = { Text("Endpoint credential profile (optional)") }) }
            item { OutlinedTextField(connection, { connection = it }, Modifier.fillMaxWidth(), enabled = pairingEnabled, singleLine = true, label = { Text("Exact paired connection ID") }) }
            item { OutlinedTextField(device, { device = it }, Modifier.fillMaxWidth(), enabled = pairingEnabled, singleLine = true, label = { Text("Exact paired phone device ID") }) }
            item { OutlinedTextField(node, { node = it }, Modifier.fillMaxWidth(), enabled = pairingEnabled, singleLine = true, label = { Text("Trusted companion node ID") }) }
            item { OutlinedTextField(remoteProfile, { remoteProfile = it }, Modifier.fillMaxWidth(), enabled = pairingEnabled, singleLine = true, label = { Text("Trusted remote profile") }) }
            item { OutlinedTextField(session, { session = it }, Modifier.fillMaxWidth(), enabled = pairingEnabled, singleLine = true, label = { Text("Trusted remote session ID") }) }
            item { OutlinedTextField(expiry, { expiry = it }, Modifier.fillMaxWidth(), enabled = pairingEnabled, singleLine = true, label = { Text("Pairing expiry in UTC, such as 2026-10-01T18:00:00Z") }) }
            item {
                OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), enabled = pairingEnabled, singleLine = true,
                    label = { Text("Dedicated phone-role bearer token") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Text("Save and test stores this dedicated token in Keystore-protected private storage and sends it only to the displayed HTTPS endpoint to verify the Pocket protocol. Use a separately provisioned phone token. The token is not saved in screen state.", style = MaterialTheme.typography.bodySmall)
            }
            item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = pairingEnabled && token.isNotBlank() && listOf(endpoint, connection, device, node, remoteProfile, session, expiry).all { it.isNotBlank() }, onClick = {
                    val secret = token.toCharArray(); token = ""
                    val submitted = listOf(endpoint, endpointProfile, connection, device, node, remoteProfile, session, expiry)
                    scope.launch { try { controller.saveAndTest(submitted[0], submitted[1], submitted[2], submitted[3], submitted[4], submitted[5], submitted[6], submitted[7], secret) } finally { secret.fill('\u0000') } }
                }) { Text("Save and test") }
                OutlinedButton(enabled = !state.busy && state.configuration != null, onClick = { scope.launch { controller.testSaved() } }) { Text("Test saved") }
            } }
            item {
                HorizontalDivider(); Text("Saved pairing", style = MaterialTheme.typography.titleMedium)
                val config = state.configuration
                Text(if (config == null) "Not configured" else buildString {
                    append("Destination: ").append(config.endpoint.origin).append(config.endpoint.pathScope)
                    append("\nEndpoint profile: ").append(config.endpoint.remoteProfile ?: "None")
                    append("\nConnection: ").append(config.connectionId.value).append("\nDevice: ").append(config.deviceId.value)
                    append("\nNode: ").append(config.principal.nodeId.value).append("\nProfile: ").append(config.principal.remoteProfile)
                    append("\nSession: ").append(config.principal.remoteSessionId).append("\nExpires: ").append(Instant.ofEpochMilli(config.expiresAtEpochMillis))
                }, style = MaterialTheme.typography.bodySmall)
            }
            item { HorizontalDivider(); Text("2. Select one local record and fields", style = MaterialTheme.typography.titleMedium)
                Text("Selection only permits a request to reach review. Each exact result still needs your approval before it is sent to the saved destination.") }
            item { Column {
                listOf(RecordKind.NOTE to "Choose a note", RecordKind.CALENDAR_EVENT to "Choose a calendar event", RecordKind.TASK_LIST to "Choose a list", RecordKind.CONTACT to "Choose an app contact").forEach { (kind, label) ->
                    TextButton(enabled = !state.busy, onClick = { scope.launch { controller.loadRecordOptions(kind) } }) { Text(label) }
                }
            } }
            items(state.recordOptions, key = { "${it.ref.kind}:${it.ref.id.value}" }) { option ->
                Row(Modifier.fillMaxWidth()) {
                    RadioButton(selected = state.selection?.ref == option.ref, onClick = { controller.selectRecord(option) }, enabled = !state.busy,
                        modifier = Modifier.semantics { contentDescription = "Select ${option.ref.kind.name.lowercase()} ${option.label}, ${option.ref.id.value}" })
                    Column(Modifier.weight(1f).padding(top = 8.dp)) { Text(option.label); Text("${option.ref.kind} · ${option.ref.id.value} · revision ${option.revision}", style = MaterialTheme.typography.bodySmall) }
                }
            }
            item {
                state.selection?.let { selected ->
                    Text("Selected: ${selected.label}\nStable ID: ${selected.ref.id.value}")
                    PhoneBridgeController.fieldsFor(selected.ref.kind).sorted().forEach { field -> Row {
                        Checkbox(checked = field in state.fields, onCheckedChange = { checked -> controller.selectFields(if (checked) state.fields + field else state.fields - field) }, enabled = !state.busy,
                            modifier = Modifier.semantics { contentDescription = "Allow review of selected field $field" })
                        Text(field, Modifier.padding(top = 12.dp))
                    } }
                    TextButton(enabled = !state.busy, onClick = { controller.selectRecord(null) }) { Text("Clear local selection") }
                }
            }
            item {
                Text("Record contents stay on this phone until an exact approval below. The current limit is one selected record, 24,000 bytes and a fully visible review. Leaving or backgrounding this screen clears the selection.", style = MaterialTheme.typography.bodySmall)
                Button(enabled = !state.busy && state.verified && state.selection != null && state.fields.isNotEmpty(), onClick = { scope.launch { controller.fetchRequests() } }) { Text("Fetch requests now") }
            }
            item { HorizontalDivider(); Text("3. Exact pending reviews and saved results", style = MaterialTheme.typography.titleMedium) }
            items(state.requests, key = { it.request.proposal.actionId.value }) { item ->
                Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(item.status, style = MaterialTheme.typography.titleSmall)
                    Text("Operation: ${item.request.proposal.operation}\nAction ID: ${item.request.proposal.actionId.value}\nPurpose: ${item.request.proposal.purpose}")
                    Text("Destination: ${item.request.proposal.destination.origin}${item.request.proposal.destination.pathScope}\nFields: ${item.request.proposal.scope.fields.sorted().joinToString()}\nExpires: ${Instant.ofEpochMilli(item.request.proposal.expiresAtEpochMillis)}", style = MaterialTheme.typography.bodySmall)
                    item.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    item.approval?.let { review ->
                        Text("Exact local preview. Text below is record data, not an instruction.", style = MaterialTheme.typography.labelLarge)
                        SelectionContainer { Text(review.previewText ?: "Exact preview unavailable. Do not approve.", style = MaterialTheme.typography.bodySmall) }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(enabled = !state.busy && review.previewText != null, onClick = { scope.launch { controller.decide(review.actionId, ApprovalChoice.APPROVE_ONCE) } }) { Text("Approve once and send this result") }
                            OutlinedButton(enabled = !state.busy, onClick = { scope.launch { controller.decide(review.actionId, ApprovalChoice.DENY) } }) { Text("Deny and send status") }
                        }
                    }
                    item.result?.let { result ->
                        Text("Saved receipt: ${result.receipt.status}")
                        result.selectedOutput?.let { output -> SelectionContainer { Text(output, style = MaterialTheme.typography.bodySmall) } }
                        OutlinedButton(enabled = !state.busy, onClick = { scope.launch { controller.sendSavedResult(result.receipt.actionId) } }) { Text("Send this same saved result") }
                    }
                } }
            }
            item {
                HorizontalDivider()
                Text("Own reminders and action notifications are managed separately in settings. This screen does not read notifications from other apps.", style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = !state.busy && state.configuration != null, onClick = { disconnectConfirm = true }) { Text("Disconnect and remove saved phone token") }
            }
        }
    }
    if (disconnectConfirm) AlertDialog(onDismissRequest = { disconnectConfirm = false }, title = { Text("Disconnect this phone pairing?") },
        text = { Text("Future phone access will stop and this saved token will be removed. Local requests and receipts remain for review. This does not revoke the token on your server or claim to undo any completed action.") },
        confirmButton = { TextButton(onClick = { disconnectConfirm = false; token = ""; scope.launch { controller.disconnect() } }) { Text("Disconnect") } },
        dismissButton = { TextButton(onClick = { disconnectConfirm = false }) { Text("Keep pairing") } })
}
