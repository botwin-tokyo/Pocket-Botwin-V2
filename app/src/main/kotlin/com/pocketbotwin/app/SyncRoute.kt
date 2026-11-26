package com.pocketbotwin.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketbotwin.core.model.*
import com.pocketbotwin.runtime.sync.*
import kotlinx.coroutines.launch

/** Explicit setup/consent/foreground sync. Tokens are never put in saveable Activity state. */
@Composable
fun SyncRoute(controller: SyncController, onBack: () -> Unit, onOpenRecord: ((RecordRef) -> Unit)? = null) {
    val state by controller.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var endpoint by remember { mutableStateOf("") }
    var destination by remember { mutableStateOf("") }
    var device by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<SyncCollection>()) }
    var contactIds by remember { mutableStateOf("") }
    var contactFields by remember { mutableStateOf(emptySet<String>()) }
    var contactDirection by remember { mutableStateOf(SyncDirection.PUSH_ONLY) }
    var contactDeletes by remember { mutableStateOf(false) }
    var historyIds by remember { mutableStateOf("") }
    var reviewed by remember { mutableStateOf(false) }
    var formError by remember { mutableStateOf<String?>(null) }
    var conflict by remember { mutableStateOf<SyncConflict?>(null) }
    var replayDialog by remember { mutableStateOf(false) }
    var disconnectDialog by remember { mutableStateOf(false) }
    var deferredFingerprint by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(controller) { controller.load() }
    LaunchedEffect(state.configuration) {
        state.configuration?.let { config ->
            endpoint = config.endpoint; destination = config.destinationId.value; device = config.deviceId.value
            config.authorization?.let { authorization ->
                selected = authorization.collections
                contactIds = authorization.contacts?.recordIds?.joinToString("\n").orEmpty()
                contactFields = authorization.contacts?.fields.orEmpty()
                contactDirection = authorization.contacts?.direction ?: SyncDirection.PUSH_ONLY
                contactDeletes = authorization.contacts?.deletionPolicy == SyncDeletePolicy.PROPAGATE_TOMBSTONES
                historyIds = authorization.history?.conversationIds?.joinToString("\n").orEmpty()
            }
        }
        reviewed = false
    }
    DisposableEffect(controller) { onDispose { token = ""; controller.pause() } }
    fun changed() { reviewed = false; formError = null }
    fun ids(value: String): Set<String> = value.split(',', '\n').map(String::trim).filter(String::isNotEmpty).toSet()

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { controller.pause(); onBack() }) { Text("Back to settings") }
            if (state.active) TextButton(onClick = controller::pause) { Text("Stop foreground") }
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                Text("Optional self-hosted sync", style = MaterialTheme.typography.headlineSmall)
                Text("Pocket sync/1 is an owner-operated collection store. Your actual harness service is not configured. Local-only remains available.")
                Text("No automatic startup, recurring schedule or chat submission. Leaving pauses foreground work; a separately approved one-time deferred job can still run.", style = MaterialTheme.typography.bodySmall)
            }
            item {
                Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(state.status.phase.name.replace('_', ' '), style = MaterialTheme.typography.titleMedium)
                    Text(state.message)
                    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    formError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Text("Queued pending: ${state.status.pendingCount} • Conflicts: ${maxOf(state.status.conflictCount, state.conflicts.size)}")
                    if (state.status.hasMoreLocalChanges) Text("More local journal pages remain; queued count does not include those unseen changes.")
                    if (state.status.hasMoreRemoteChanges) Text("More server pages remain; another explicit sync pass is needed.")
                    state.status.collectionErrors.forEach { (collection, error) -> Text("${collection.name}: ${error.userMessage}", color = MaterialTheme.colorScheme.error) }
                } }
            }
            item { Text("1. Owner server and device credential", style = MaterialTheme.typography.titleMedium) }
            item { OutlinedTextField(endpoint, { endpoint = it; changed() }, Modifier.fillMaxWidth(), label = { Text("HTTPS server base URL") }, singleLine = true, enabled = !state.busy) }
            item { OutlinedTextField(destination, { destination = it; changed() }, Modifier.fillMaxWidth(), label = { Text("Server destination ID") }, singleLine = true, enabled = !state.busy) }
            item { OutlinedTextField(device, { device = it; changed() }, Modifier.fillMaxWidth(), label = { Text("Provisioned device ID") }, singleLine = true, enabled = !state.busy) }
            item {
                OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), label = { Text("Per-device bearer (never shared with chat)") }, singleLine = true, enabled = !state.busy,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                Text("Save and test stores this bearer in Keystore-protected private storage and sends it only to the displayed HTTPS endpoint to verify Pocket sync/1. Use a separately provisioned device token, never a Hermes or provider API key.", style = MaterialTheme.typography.bodySmall)
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !state.busy && token.isNotBlank() && endpoint.isNotBlank() && destination.isNotBlank() && device.isNotBlank(), onClick = {
                        val secret = token.toCharArray(); token = ""; reviewed = false
                        scope.launch { try { controller.saveAndTest(endpoint, destination, device, secret) } finally { secret.fill('\u0000') } }
                    }) { Text("Save and test") }
                    OutlinedButton(enabled = !state.busy && state.configuration != null, onClick = { reviewed = false; scope.launch { controller.testConnection() } }) { Text("Test saved") }
                }
            }
            item { HorizontalDivider(); Text("2. Review exactly what can move", style = MaterialTheme.typography.titleMedium) }
            item { Text("Destination: ${state.configuration?.endpoint ?: "Not configured"}\nDevice: ${state.configuration?.deviceId?.value ?: "Not configured"}\nCollection consent is separate from testing the connection. Nothing is preselected for a new configuration.")
                Text("Changing the scope of already replicated contacts/history is unsupported in this version, including changing the receiving-device ID. Disconnect stops access and preserves existing records and receipts.", style = MaterialTheme.typography.bodySmall)
            }
            items(SyncCollection.entries) { collection ->
                val supported = state.verified && collection in state.supportedCollections
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Checkbox(checked = collection in selected, modifier = Modifier.semantics { contentDescription = "Approve ${collection.name.lowercase()} sync" }, enabled = !state.busy && !state.active && supported, onCheckedChange = { checked -> selected = if (checked) selected + collection else selected - collection; changed() })
                    Column(Modifier.weight(1f)) {
                        Text(when (collection) { SyncCollection.NOTES -> "Notes"; SyncCollection.LISTS -> "Lists and list items"; SyncCollection.CALENDAR -> "Calendar events"; SyncCollection.CONTACTS -> "Selected app contacts"; SyncCollection.HISTORY -> "Selected display-only conversation archives" })
                        Text(when {
                            !supported -> "Test a server that explicitly supports this collection"
                            collection == SyncCollection.CONTACTS -> "Exact IDs, fields and direction required below; no device-contact writes"
                            collection == SyncCollection.HISTORY -> "Only listed conversation IDs; no runs, drafts, tools or attachments"
                            else -> "Bidirectional collection snapshots and retained deletion tombstones"
                        }, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (SyncCollection.CONTACTS in selected) {
                item { OutlinedTextField(contactIds, { contactIds = it; changed() }, Modifier.fillMaxWidth(), label = { Text("Selected stable app contact IDs, one per line") }, minLines = 2, maxLines = 5, enabled = !state.busy && !state.active) }
                item { TextButton(enabled = !state.busy && !state.active, onClick = { scope.launch { controller.loadRecordOptions(SyncCollection.CONTACTS) } }) { Text("Choose from local app contacts") } }
                items(state.recordOptions[SyncCollection.CONTACTS].orEmpty(), key = { "contact-" + it.id }) { option ->
                    Row {
                        Checkbox(option.id in ids(contactIds), { checked -> contactIds = (if (checked) ids(contactIds) + option.id else ids(contactIds) - option.id).joinToString("\n"); changed() }, modifier = Modifier.semantics { contentDescription = "Select contact ${option.label}, ${option.id}" }, enabled = !state.busy && !state.active)
                        Column(Modifier.weight(1f).padding(top = 8.dp)) { Text(option.label); Text(option.id, style = MaterialTheme.typography.bodySmall) }
                    }
                }
                item { Text("Source: selected app contacts. Names and phone numbers are not stable record IDs. Android Contacts permission does not authorize upload.", style = MaterialTheme.typography.bodySmall) }
                items(SyncAuthorization.CONTACT_FIELDS.sorted()) { field ->
                    Row { Checkbox(field in contactFields, { checked -> contactFields = if (checked) contactFields + field else contactFields - field; changed() }, modifier = Modifier.semantics { contentDescription = "Share contact field $field" }, enabled = !state.busy && !state.active); Text(field, Modifier.padding(top = 12.dp)) }
                }
                item {
                    Column {
                        Text("Contact direction")
                        SyncDirection.entries.forEach { direction ->
                            Row { RadioButton(contactDirection == direction, { contactDirection = direction; changed() }, modifier = Modifier.semantics { contentDescription = "Contact sync direction ${direction.name.lowercase()}" }, enabled = !state.busy && !state.active); Text(direction.name.replace('_', ' '), Modifier.padding(top = 12.dp)) }
                        }
                        Row { Checkbox(contactDeletes, { contactDeletes = it; changed() }, modifier = Modifier.semantics { contentDescription = "Propagate selected contact deletion tombstones" }, enabled = !state.busy && !state.active); Text("Propagate selected app-contact deletion tombstones", Modifier.weight(1f).padding(top = 8.dp)) }
                        Text("Device writeback: disabled. Metadata (stable ID, revision and timestamps) travels with approved fields.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (SyncCollection.HISTORY in selected) {
                item { OutlinedTextField(historyIds, { historyIds = it; changed() }, Modifier.fillMaxWidth(), label = { Text("Selected conversation IDs, one per line") }, minLines = 2, maxLines = 5, enabled = !state.busy && !state.active) }
                item { TextButton(enabled = !state.busy && !state.active, onClick = { scope.launch { controller.loadRecordOptions(SyncCollection.HISTORY) } }) { Text("Choose local conversations") } }
                items(state.recordOptions[SyncCollection.HISTORY].orEmpty(), key = { "history-" + it.id }) { option ->
                    Row {
                        Checkbox(option.id in ids(historyIds), { checked -> historyIds = (if (checked) ids(historyIds) + option.id else ids(historyIds) - option.id).joinToString("\n"); changed() }, modifier = Modifier.semantics { contentDescription = "Select conversation ${option.label}, ${option.id}" }, enabled = !state.busy && !state.active)
                        Column(Modifier.weight(1f).padding(top = 8.dp)) { Text(option.label); Text(option.id, style = MaterialTheme.typography.bodySmall) }
                    }
                }
                item { Text("History is a display archive. It cannot run tools, continue another device's model session or overwrite operational run status.", style = MaterialTheme.typography.bodySmall) }
            }
            item {
                Row {
                    Checkbox(reviewed, { reviewed = it }, modifier = Modifier.semantics { contentDescription = "Approve reviewed server data-sharing scope" }, enabled = !state.busy && !state.active && state.verified && selected.isNotEmpty())
                    Text("I approve sharing these selected records and fields with the saved server, in the directions and deletion policy shown above.", Modifier.weight(1f).padding(top = 8.dp))
                }
                Button(enabled = reviewed && !state.busy && !state.active && state.verified && selected.isNotEmpty(), onClick = {
                    val now = System.currentTimeMillis()
                    val contacts = ids(contactIds); val conversations = ids(historyIds)
                    when {
                        contacts.size > 500 || conversations.size > 500 -> formError = "Choose at most 500 explicit IDs per collection for this bounded foreground sync."
                        SyncCollection.CONTACTS in selected && (contacts.isEmpty() || contactFields.isEmpty()) -> formError = "Select exact contact IDs and at least one approved field."
                        SyncCollection.HISTORY in selected && conversations.isEmpty() -> formError = "Select exact conversation IDs before approving history sync."
                        else -> {
                            val config = state.configuration ?: return@Button
                            val authorization = SyncAuthorization(config.destinationId, selected, now,
                                contacts = if (SyncCollection.CONTACTS in selected) ContactSyncConsent("selected_app_contacts", contactFields, contactDirection, if (contactDeletes) SyncDeletePolicy.PROPAGATE_TOMBSTONES else SyncDeletePolicy.NO_DELETES, now, false, contacts) else null,
                                history = if (SyncCollection.HISTORY in selected) HistorySyncConsent(conversations, now) else null)
                            scope.launch { controller.enable(authorization) }
                        }
                    }
                }) { Text("Enable reviewed foreground scope") }
            }
            item {
                HorizontalDivider(); Text("3. Sync, deferred approval and recovery", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = state.active && !state.busy, onClick = { scope.launch { controller.syncNow() } }) { Text("Sync now") }
                    OutlinedButton(enabled = state.active, onClick = controller::pause) { Text("Pause foreground") }
                }
                if (state.status.collectionErrors.isNotEmpty()) {
                    TextButton(enabled = state.active && !state.busy, onClick = { scope.launch { controller.resumePausedCollections() } }) { Text("Retry after reviewing errors") }
                }
                TextButton(enabled = state.active && !state.busy, onClick = { replayDialog = true }) { Text("Replay retained server history…") }
                TextButton(enabled = state.configuration != null, onClick = { controller.pause(); disconnectDialog = true }) { Text("Disconnect and remove local credential…") }
                OutlinedButton(enabled = state.active && !state.busy, onClick = { state.configuration?.let { deferredFingerprint = DeferredSyncConsentPolicy.fingerprint(it) } }) { Text("Approve one deferred sync job…") }
                state.deferredPermit?.let { permit ->
                    Text("Deferred approval: ${permit.phase.name.lowercase()} • attempts ${permit.attempts}/${DeferredSyncConsentPolicy.MAX_ATTEMPTS}")
                    if (!permit.terminal) TextButton(onClick = { controller.stopDeferredImmediately(); scope.launch { controller.cancelDeferredPass() } }) { Text("Cancel deferred approval") }
                }
                Text("A deferred job requires its own confirmation, connected network, battery not low and storage not low. Android scheduling is best effort. No periodic sync or push is configured.", style = MaterialTheme.typography.bodySmall)
            }
            if (state.conflicts.isNotEmpty()) {
                item { HorizontalDivider(); Text("Preserved conflicts", style = MaterialTheme.typography.titleMedium); Text("Both versions remain available. Review before editing or resolving; conflict entries are never discarded by this screen.") }
                items(state.conflicts, key = { it.operationId.value + it.record.id.value }) { value ->
                    OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                        Text("${value.record.kind}: ${value.record.id.value}")
                        Text("Submitted base ${value.baseRevision} • Remote revision ${value.remoteRevision}")
                        TextButton(onClick = { conflict = value }) { Text("Review preserved versions") }
                        if (onOpenRecord != null) TextButton(onClick = { controller.pause(); onOpenRecord(value.record) }) { Text("Open local record") }
                    } }
                }
            }
        }
    }
    deferredFingerprint?.let { reviewedFingerprint ->
        AlertDialog(onDismissRequest = { deferredFingerprint = null }, title = { Text("Approve one later sync job?") }, text = {
            val config = state.configuration
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Destination: ${config?.endpoint}\nCollections: ${config?.authorization?.collections?.joinToString { it.name }.orEmpty()}")
                Text("This uses the exact saved record IDs, fields, directions and deletion rules reviewed above. It may include approved-record changes present when Android runs it, even after you leave this screen.")
                Text("One bounded job, expiring in 24 hours, with up to three safe retries using exponential backoff. Requires network connected, battery not low and storage not low. No drafts, tools or chat runs are submitted. Additional pages require another explicit pass.")
                Text("Disconnecting or changing the saved endpoint, credential or scope cancels this approval. Pausing only foreground sync does not cancel it; use Cancel deferred approval.")
            }
        }, confirmButton = { TextButton(onClick = { deferredFingerprint = null; scope.launch { controller.scheduleDeferredPass(reviewedFingerprint) } }) { Text("Approve this one job") } }, dismissButton = { TextButton(onClick = { deferredFingerprint = null }) { Text("Keep foreground only") } })
    }
    if (disconnectDialog) AlertDialog(onDismissRequest = { disconnectDialog = false }, title = { Text("Disconnect this device?") }, text = { Text("Foreground and approved deferred sync stop, and the local device bearer is deleted. Your local records, pending operations and conflicts stay on this device. This does not revoke the bearer on the server; the owner must revoke it in the private device authorization file.") }, confirmButton = { TextButton(onClick = { disconnectDialog = false; scope.launch { controller.disconnect() } }) { Text("Disconnect locally") } }, dismissButton = { TextButton(onClick = { disconnectDialog = false }) { Text("Cancel") } })
    if (replayDialog) AlertDialog(onDismissRequest = { replayDialog = false }, title = { Text("Replay retained server history?") }, text = { Text("The next explicit sync pass will reread the approved server history from its beginning. Durable inbox receipts suppress duplicates. Local records, outbox entries and tombstones are kept. A staged incomplete page must finish first.") }, confirmButton = { TextButton(onClick = { replayDialog = false; scope.launch { controller.replayRetainedHistory() } }) { Text("Reset cursors for replay") } }, dismissButton = { TextButton(onClick = { replayDialog = false }) { Text("Cancel") } })
    conflict?.let { value ->
        AlertDialog(onDismissRequest = { conflict = null }, title = { Text("Preserved ${value.record.kind.name.lowercase()} conflict") }, text = {
            LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Text("Record ${value.record.id.value}\nFields: ${value.conflictedFields.joinToString()}\nAutomatic destructive conflict resolution is unavailable. Both versions are retained; opening an editor does not discard this receipt.") }
                if (value.record.kind == RecordKind.NOTE) item {
                    Column {
                        TextButton(enabled = !state.busy && value.local != null, onClick = { scope.launch { controller.preserveNoteConflict(value, local = true) } }) { Text("Save local as a separate note") }
                        TextButton(enabled = !state.busy && value.remote != null, onClick = { scope.launch { controller.preserveNoteConflict(value, local = false) } }) { Text("Save remote as a separate note") }
                        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        state.preservedNoteCopy?.let { copy ->
                            Text(state.message)
                            if (onOpenRecord != null) TextButton(onClick = { conflict = null; controller.pause(); onOpenRecord(copy) }) { Text("Open saved note copy") }
                        }
                    }
                }
                item { Text("Local version", style = MaterialTheme.typography.titleSmall) }
                items((value.local?.toString() ?: "Deletion tombstone / no content").chunked(4000)) { Text(it, style = MaterialTheme.typography.bodySmall) }
                item { Text("Remote version", style = MaterialTheme.typography.titleSmall) }
                items((value.remote?.toString() ?: "Deletion tombstone / no content").chunked(4000)) { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }, confirmButton = { TextButton(onClick = { conflict = null }) { Text("Keep both and close") } })
    }
}
