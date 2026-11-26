package com.pocketbotwin.feature.lists.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketbotwin.core.contracts.ScheduleService
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate

@Composable
fun SharedTodosScreen(service: ScheduleService, modifier: Modifier = Modifier) {
    val state by service.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val preferredZone = com.pocketbotwin.core.designsystem.LocalPocketPreferences.current.dateTime.timeZoneId
    var date by remember { mutableStateOf(LocalDate.now(java.time.ZoneId.of(preferredZone)).toString()) }
    com.pocketbotwin.core.designsystem.CurrentDayEffect(preferredZone) { date = it.toString() }
    var text by rememberSaveable { mutableStateOf("") }
    var editDay by rememberSaveable { mutableStateOf<String?>(null) }
    var editItem by rememberSaveable { mutableStateOf<String?>(null) }
    var editText by rememberSaveable { mutableStateOf("") }
    var deleteItem by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteDay by rememberSaveable { mutableStateOf<String?>(null) }
    val day = state.day?.takeIf { it.date == date }
    val validDate = runCatching { LocalDate.parse(date) }.isSuccess
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(service, date) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (state.configured && validDate && editItem == null && !state.busy) service.loadDay(date)
                delay(30_000)
            }
        }
    }
    Column(modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("SHARED DAILY TO-DOS", style = MaterialTheme.typography.titleLarge)
        Row {
            OutlinedTextField(date, { date = it }, label = { Text("Date (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.weight(1f))
            TextButton(enabled = validDate && !state.busy, onClick = { scope.launch { service.loadDay(date) } }) { Text("Load day") }
        }
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        day?.let {
            Text("${it.date} · ${it.items.count { item -> item.completed }} of ${it.items.size} complete")
            if (it.mirrorStatus.isNotBlank()) Text("Mirror: ${it.mirrorStatus}", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(text, { text = it }, label = { Text("New task") }, modifier = Modifier.fillMaxWidth())
            Button(enabled = !state.busy && text.isNotBlank() && text.length <= 10000 && date == day.date, onClick = { val sent = text; scope.launch { if (service.addTodo(day, sent) is Outcome.Success && text == sent) text = "" } }) { Text("Add task") }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (day != null && day.items.isEmpty()) item { Text("No tasks for ${day.date}") }
            itemsIndexed(day?.items.orEmpty(), key = { _, item -> item.id }) { index, item ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(8.dp)) {
                        Row {
                            Checkbox(item.completed, { completed -> scope.launch { service.updateTodo(day!!, item, item.text, completed) } }, enabled = !state.busy)
                            Text(item.text, Modifier.weight(1f).padding(top = 12.dp))
                        }
                        Row {
                            TextButton(enabled = !state.busy, onClick = { editDay = Json.encodeToString(day!!); editItem = Json.encodeToString(item); editText = item.text }) { Text("Edit") }
                            TextButton(enabled = !state.busy, onClick = { deleteDay = Json.encodeToString(day!!); deleteItem = Json.encodeToString(item) }) { Text("Delete") }
                            TextButton(enabled = !state.busy && index > 0, onClick = { val ids = day!!.items.map { it.id }.toMutableList(); java.util.Collections.swap(ids, index, index - 1); scope.launch { service.reorder(day, ids) } }) { Text("Up") }
                            TextButton(enabled = !state.busy && index < (day?.items?.lastIndex ?: 0), onClick = { val ids = day!!.items.map { it.id }.toMutableList(); java.util.Collections.swap(ids, index, index + 1); scope.launch { service.reorder(day, ids) } }) { Text("Down") }
                        }
                    }
                }
            }
        }
    }
    editItem?.let { encoded -> val item = Json.decodeFromString<ScheduleTodo>(encoded); val originalDay = Json.decodeFromString<ScheduleDay>(editDay!!)
        AlertDialog(onDismissRequest = { if (!state.busy) editItem = null }, title = { Text("Edit shared task") }, text = { Column { OutlinedTextField(editText, { editText = it }, label = { Text("Task text") }); state.message?.let { Text(it) }; Text("If another device changed this day, your edit will be retained for review.") } }, confirmButton = { TextButton(enabled = !state.busy && editText.isNotBlank() && editText.length <= 10000, onClick = { scope.launch { if (service.updateTodo(originalDay, item, editText, item.completed) is Outcome.Success) editItem = null } }) { Text("Save task") } }, dismissButton = { TextButton(enabled = !state.busy, onClick = { editItem = null }) { Text("Cancel") } })
    }
    deleteItem?.let { encoded -> val item = Json.decodeFromString<ScheduleTodo>(encoded); val originalDay = Json.decodeFromString<ScheduleDay>(deleteDay!!)
        AlertDialog(onDismissRequest = { if(!state.busy) deleteItem = null }, title = { Text("Delete shared task?") }, text = { Text("Remove ${item.text} from ${originalDay.date} on all devices?") }, confirmButton = { TextButton(enabled = !state.busy, onClick = { scope.launch { if (service.deleteTodo(originalDay, item) is Outcome.Success) deleteItem = null } }) { Text("Delete task") } }, dismissButton = { TextButton(onClick = { deleteItem = null }) { Text("Cancel") } })
    }
}
