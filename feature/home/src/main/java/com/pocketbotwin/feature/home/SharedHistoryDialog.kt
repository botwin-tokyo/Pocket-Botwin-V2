package com.pocketbotwin.feature.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.launch

@Composable
internal fun SharedHistoryDialog(source: SharedConversations, onOpen: suspend (SharedConversationRow) -> Outcome<Unit>,
    onNew: () -> Unit, onDeviceHistory: () -> Unit, onDismiss: () -> Unit) {
    var rows by remember(source) { mutableStateOf(emptyList<SharedConversationRow>()) }
    var offset by remember(source) { mutableIntStateOf(0) }
    var more by remember(source) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    suspend fun load(reset: Boolean) {
        busy = true; error = null
        try {
            when (val result = source.list(if (reset) 0 else offset)) {
                is Outcome.Success -> { rows = ((if (reset) emptyList() else rows) + result.value.items).distinctBy { it.id }; offset = result.value.nextOffset; more = result.value.hasMore }
                is Outcome.Failure -> error = result.error.userMessage
                is Outcome.Unsupported -> error = result.reason
            }
        } finally { busy = false }
    }
    LaunchedEffect(source) { load(true) }
    Dialog(onDismissRequest = onDismiss) {
        Surface(Modifier.fillMaxWidth().fillMaxHeight(.9f), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("SHARED CONVERSATIONS", style = MaterialTheme.typography.titleLarge)
                Text("From your companion · same Hermes threads across devices", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(query, { query = it }, label = { Text("Search loaded titles") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row { TextButton(enabled = !busy, onClick = { scope.launch { load(true) } }) { Text("Refresh") }; TextButton(onClick = onDeviceHistory) { Text("Device history") } }
                Button(enabled = !busy, onClick = onNew, modifier = Modifier.fillMaxWidth()) { Text("New conversation") }
                Text("New conversations join shared history when you send the first message.", style = MaterialTheme.typography.bodySmall)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                LazyColumn(Modifier.weight(1f)) {
                    items(rows.filter { it.title.contains(query.trim(), true) }, key = { it.id }) { row ->
                        TextButton(enabled = !busy, onClick = { scope.launch {
                            busy = true; error = null
                            try { when (val result = onOpen(row)) {
                                is Outcome.Success -> onDismiss()
                                is Outcome.Failure -> error = result.error.userMessage
                                is Outcome.Unsupported -> error = result.reason
                            } } finally { busy = false }
                        } }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) { Text(row.title); Text(if (row.id == "agent-scheduled") "Scheduled deliveries · read-only" else row.source, style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                    if (rows.isEmpty() && !busy && error == null) item { Text("No shared conversations yet") }
                    if (more) item { TextButton(enabled = !busy, onClick = { scope.launch { load(false) } }) { Text("Load more conversations") } }
                }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        }
    }
}
