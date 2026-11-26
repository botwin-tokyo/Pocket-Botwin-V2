package com.pocketbotwin.feature.notes.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.pocketbotwin.core.contracts.SharedNotesService
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SharedNotesScreen(service: SharedNotesService) {
    val state by service.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var editor by rememberSaveable { mutableStateOf(state.draft != null) }
    var query by rememberSaveable { mutableStateOf(state.filter.query) }
    var collection by rememberSaveable { mutableStateOf(state.filter.collection) }
    var category by rememberSaveable { mutableStateOf(state.filter.category.orEmpty()) }
    var tags by rememberSaveable { mutableStateOf(state.filter.tags.joinToString(", ")) }
    var confirmation by rememberSaveable { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(service) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while(true) {
                if(state.configured && !state.busy && !editor) service.refresh(state.filter)
                delay(30_000)
            }
        }
    }
    fun filter() = SharedNoteFilter(collection, query, category.ifBlank { null }, tags.split(',').map { it.trim() }.filter { it.isNotBlank() })
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("SHARED NOTES", style = MaterialTheme.typography.titleLarge)
        state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if(state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val draft = state.draft
        if(editor && draft != null) {
            val base = draft.base
            val detail = state.detail?.takeIf { it.id == base?.id } ?: base
            var draftTags by remember(draft.identity, base?.revision) { mutableStateOf(draft.values.tags.joinToString(", ")) }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if(state.draftSaved) "Draft saved on this device" else "Saving draft on this device…", style = MaterialTheme.typography.bodySmall)
                if(base?.trashed == true) Text("This note is in Trash. Restore it to edit.")
                val editable = !state.busy && base?.trashed != true
                OutlinedTextField(draft.values.title, { service.edit(draft.values.copy(title = it)) }, enabled = editable, label = { Text("Shared note title") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(draft.values.body, { service.edit(draft.values.copy(body = it)) }, enabled = editable, label = { Text("Shared note body") }, modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp))
                OutlinedTextField(draft.values.category.orEmpty(), { service.edit(draft.values.copy(category = it.ifBlank { null })) }, enabled = editable, label = { Text("Note category") })
                OutlinedTextField(draftTags, { draftTags = it; service.edit(draft.values.copy(tags = it.split(',').map(String::trim).filter(String::isNotBlank))) }, enabled = editable, label = { Text("Note tags (comma separated)") })
                draft.values.validation()?.let { Text(it) }
                Button(enabled = editable && draft.values.validation() == null, onClick = { scope.launch { service.save() } }) { Text("Save shared note") }
                TextButton(enabled = !state.busy, onClick = { scope.launch { if(service.checkpoint() is Outcome.Success) editor = false } }) { Text("Back to notes") }
                TextButton(enabled = !state.busy, onClick = { confirmation = "discard" }) { Text("Discard local draft") }
                if(base != null) {
                    Text("Saved revision ${base.revision}", style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton(enabled = !state.busy, onClick = { scope.launch { service.change("setPinned", base, !base.pinned) } }) { Text(if(base.pinned) "Unpin note" else "Pin note") }
                        TextButton(enabled = !state.busy, onClick = { scope.launch { service.change("setArchived", base, !base.archived) } }) { Text(if(base.archived) "Unarchive note" else "Archive note") }
                    }
                    if(base.trashed) TextButton(enabled = !state.busy, onClick = { scope.launch { service.change("restoreNote", base) } }) { Text("Restore note") }
                    else TextButton(enabled = !state.busy, onClick = { confirmation = "trash" }) { Text("Move note to Trash") }
                    TextButton(enabled = !state.busy, onClick = { confirmation = "reload" }) { Text("Reload server copy") }
                    detail?.let { n ->
                        Text("Backup: ${n.backup.status} · acknowledged revision ${n.backup.acknowledgedRevision ?: "unknown"}")
                        Text("Memory: ${n.memory.status} · acknowledged revision ${n.memory.acknowledgedRevision ?: "unknown"}")
                        if(n.backup.hasError || n.memory.hasError) Text("A delivery channel reported an error. Your shared note remains saved.")
                    }
                    TextButton(enabled = !state.busy, onClick = { scope.launch { service.status(base.id) } }) { Text("Refresh delivery status") }
                    Row {
                        TextButton(enabled = !state.busy, onClick = { confirmation = "backup" }) { Text("Retry backup") }
                        TextButton(enabled = !state.busy, onClick = { confirmation = "memory" }) { Text("Retry memory") }
                    }
                }
            }
        } else {
            Row { listOf("all", "pinned", "archive", "trash").forEach { value ->
                TextButton(enabled = !state.busy, onClick = { collection = value; scope.launch { service.refresh(filter()) } }) { Text(value.replaceFirstChar(Char::uppercase)) }
            } }
            Text("Showing: ${state.filter.collection}${if(state.cached) " · cached" else ""}", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(query, { query = it }, label = { Text("Search shared notes") }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(category, { category = it }, label = { Text("Category filter") }, modifier = Modifier.weight(1f))
                OutlinedTextField(tags, { tags = it }, label = { Text("Tags filter") }, modifier = Modifier.weight(1f))
            }
            Row {
                TextButton(enabled = !state.busy && query.length <= 1000, onClick = { scope.launch { service.refresh(filter()) } }) { Text("Search / refresh") }
                Button(enabled = !state.busy, onClick = { scope.launch { if(service.newDraft() is Outcome.Success) editor = true } }) { Text("New shared note") }
            }
            if(draft != null) TextButton(onClick = { editor = true }) { Text("Resume saved draft") }
            TextButton(enabled = !state.busy, onClick = { confirmation = "import" }) { Text("Import from Pi backup") }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if(state.notes.isEmpty()) item { Text("No shared notes in this view") }
                items(state.notes, key = { it.id }) { note ->
                    OutlinedCard(onClick = { if(!state.busy) scope.launch {
                        service.open(note.id); if(service.state.value.draft?.base?.id == note.id) editor = true
                    } }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(note.values.title.ifBlank { "Untitled note" }, style = MaterialTheme.typography.titleMedium)
                            Text(note.values.body.take(180), maxLines = 3)
                            Text(listOfNotNull(if(note.pinned) "Pinned" else null, if(note.archived) "Archived" else null, if(note.trashed) "Trash" else null, note.values.category).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
    confirmation?.let { action ->
        val body = when(action) {
            "trash" -> "Move this shared note to Trash? It can be restored; no permanent delete is performed."
            "reload" -> "Discard the local draft and load the current server copy? Copy any text you want to keep first."
            "discard" -> "Discard this on-device draft? Your last shared save will remain."
            "import" -> "Ask V2 to import notes from its Pi backup? This can change the shared collection. Conflicts are handled by the backend."
            else -> "Retry delivery of the saved note to $action? This does not save the current draft."
        }
        AlertDialog(onDismissRequest = { confirmation = null }, title = { Text("Confirm Notes action") }, text = { Text(body) },
            confirmButton = { TextButton(enabled = !state.busy, onClick = { scope.launch {
                val base = state.draft?.base
                when(action) {
                    "discard" -> if(service.discardDraft() is Outcome.Success) editor = false
                    "reload" -> if(base != null && service.discardDraft() is Outcome.Success) service.open(base.id)
                    "trash" -> if(base != null) service.change("trashNote", base)
                    "import" -> service.importFromPi()
                    else -> if(base != null) service.retrySync(base.id, action)
                }; confirmation = null
            } }) { Text("Confirm") } }, dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } })
    }
}
