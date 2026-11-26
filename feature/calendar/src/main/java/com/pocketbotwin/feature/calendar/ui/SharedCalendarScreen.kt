package com.pocketbotwin.feature.calendar.ui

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
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pocketbotwin.core.contracts.ScheduleService
import com.pocketbotwin.core.designsystem.LocalPocketPreferences
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.*

@Composable
fun SharedCalendarScreen(service: ScheduleService, modifier: Modifier = Modifier) {
    val state by service.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val preferredZone = LocalPocketPreferences.current.dateTime.timeZoneId
    var zone by remember { mutableStateOf(preferredZone) }
    var start by remember { mutableStateOf(LocalDate.now(ZoneId.of(preferredZone)).toString()) }
    var end by remember { mutableStateOf(start) }
    com.pocketbotwin.core.designsystem.CurrentDayEffect(preferredZone) {
        zone = preferredZone; start = it.toString(); end = it.toString()
    }
    var editorJson by rememberSaveable { mutableStateOf<String?>(null) }
    var originalJson by rememberSaveable { mutableStateOf<String?>(null) }
    var deletionJson by rememberSaveable { mutableStateOf<String?>(null) }
    var remindersJson by rememberSaveable { mutableStateOf<String?>(null) }
    var standalone by rememberSaveable { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    val window = state.window?.takeIf { it.start == start && it.end == end && it.timezone == zone }
    val validWindow = runCatching { java.time.temporal.ChronoUnit.DAYS.between(LocalDate.parse(start), LocalDate.parse(end)) in 0..61 && ZoneId.of(zone).id.isNotBlank() }.getOrDefault(false)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(service, start, end, zone) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (state.configured && validWindow && editorJson == null && remindersJson == null && !standalone && !state.busy) service.loadWindow(start, end, zone)
                delay(30_000)
            }
        }
    }
    Column(modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("SHARED CALENDAR", style = MaterialTheme.typography.titleLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(start, { start = it }, label = { Text("Start date") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(end, { end = it }, label = { Text("End date") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        OutlinedTextField(zone, { zone = it }, label = { Text("Time zone") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row {
            TextButton(enabled = !state.busy && validWindow, onClick = { scope.launch { service.loadWindow(start, end, zone) } }) { Text("Load") }
            TextButton(enabled = !state.busy && validWindow, onClick = { scope.launch { service.loadWindow(start, end, zone, true) } }) { Text("Refresh from server") }
            Button(enabled = !state.busy && window?.calendars?.any { it.writable } == true, onClick = {
                originalJson = null
                editorJson = Json.encodeToString(ScheduleEventInput(window!!.calendars.first { it.writable }.id, "", start, zone))
            }) { Text("New event") }
        }
        if (!validWindow) Text("Choose 1–62 days using YYYY-MM-DD and a valid time zone.")
        if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        window?.let { Text("${it.start} – ${it.end} · ${it.timezone}${if (it.stale) " · backend cache is stale" else ""}", style = MaterialTheme.typography.bodySmall) }
        Text("Reminders run on the backend. Event edits have no server revision lock.", style = MaterialTheme.typography.bodySmall)
        TextButton(enabled = !state.busy, onClick = { standalone = true; scope.launch { service.loadStandaloneAlarms() } }) { Text("Standalone alarms") }
        window?.warnings?.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (window != null && window.events.isEmpty()) item { Text("No events in this window") }
            items(window?.events.orEmpty(), key = { it.id }) { event ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(event.title, style = MaterialTheme.typography.titleMedium)
                        Text("${event.date} · ${if(event.allDay) "All day" else "${event.start}–${event.end}"} · ${event.timezone}")
                        if (event.location.isNotBlank()) Text(event.location)
                        if (event.notes.isNotBlank()) Text(event.notes, maxLines = 3)
                        Text("${event.alarmCount} attached reminders", style = MaterialTheme.typography.labelSmall)
                        val writable = window?.calendars?.any { it.id == event.calendarId && it.writable } == true
                        Row {
                            TextButton(enabled = !state.busy, onClick = { remindersJson = Json.encodeToString(event) }) { Text("Reminders") }
                            TextButton(enabled = writable && !state.busy, onClick = {
                                originalJson = Json.encodeToString(event)
                                editorJson = Json.encodeToString(ScheduleEventInput(event.calendarId, event.title, event.date, event.timezone, event.allDay, event.start.ifBlank { "09:00" }, event.end.ifBlank { "10:00" }, event.endDate, event.location, event.notes, event.eventType, event.status, event.tags))
                            }) { Text("Edit") }
                            TextButton(enabled = writable && !state.busy, onClick = { deletionJson = Json.encodeToString(event) }) { Text("Delete") }
                        }
                    }
                }
            }
        }
    }
    remindersJson?.let { encoded ->
        EventRemindersDialog(service, Json.decodeFromString<ScheduleEvent>(encoded), onDismiss = { remindersJson = null })
    }
    if(standalone) Dialog(onDismissRequest = { standalone = false }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.8f).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Standalone alarms", style = MaterialTheme.typography.titleLarge)
                Text("Read-only. The connected backend has not supplied standalone-alarm write operations.")
                state.message?.let { Text(it) }
                if(state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(enabled = !state.busy, onClick = { scope.launch { service.loadStandaloneAlarms() } }) { Text("Refresh alarms") }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if(state.standaloneAlarms.isEmpty()) item { Text("No cached standalone alarms") }
                    items(state.standaloneAlarms, key = { it.id }) { alarm ->
                        OutlinedCard(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp)) {
                            Text(alarm.name, style = MaterialTheme.typography.titleMedium)
                            listOf("enabled" to "Enabled", "scheduleMode" to "Schedule", "triggerAt" to "Trigger", "timezone" to "Time zone", "nextFireAt" to "Next trigger", "executionState" to "Delivery").forEach { (key, label) ->
                                alarm.details[key]?.takeUnless { it == kotlinx.serialization.json.JsonNull }?.let { Text("$label: ${it.toString().trim('"')}") }
                            }
                        } }
                    }
                }
                TextButton(onClick = { standalone = false }) { Text("Close alarms") }
            }
        }
    }
    editorJson?.let { encoded ->
        val input = Json.decodeFromString<ScheduleEventInput>(encoded)
        val existing = originalJson?.let { Json.decodeFromString<ScheduleEvent>(it) }
        fun edit(value: ScheduleEventInput) { editorJson = Json.encodeToString(value) }
        Dialog(onDismissRequest = { if (!state.busy) discard = true }) {
            Surface(shape = MaterialTheme.shapes.large) {
                Column(Modifier.fillMaxWidth().heightIn(max = 700.dp).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (existing == null) "New shared event" else "Edit shared event", style = MaterialTheme.typography.titleLarge)
                    window?.calendars?.filter { it.writable }?.forEach { calendar ->
                        Row { RadioButton(input.calendarId == calendar.id, { edit(input.copy(calendarId = calendar.id)) }); Text(calendar.name, Modifier.padding(top = 12.dp)) }
                    }
                    OutlinedTextField(input.title, { edit(input.copy(title = it)) }, label = { Text("Event title") })
                    OutlinedTextField(input.eventDate, { edit(input.copy(eventDate = it)) }, label = { Text("Event date") })
                    Row { Checkbox(input.allDay, { edit(input.copy(allDay = it, endDate = null)) }); Text("All day", Modifier.padding(top = 12.dp)) }
                    if (!input.allDay) Row {
                        OutlinedTextField(input.eventTime, { edit(input.copy(eventTime = it)) }, label = { Text("Start time") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(input.endTime, { edit(input.copy(endTime = it)) }, label = { Text("End time") }, modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(input.endDate.orEmpty(), { edit(input.copy(endDate = it.ifBlank { null })) }, label = { Text(if(input.allDay) "Exclusive end date (optional)" else "End date (optional)") })
                    OutlinedTextField(input.timezone, { edit(input.copy(timezone = it)) }, label = { Text("Event time zone") })
                    OutlinedTextField(input.location, { edit(input.copy(location = it)) }, label = { Text("Location") })
                    OutlinedTextField(input.notes, { edit(input.copy(notes = it)) }, label = { Text("Notes") }, maxLines = 5)
                    if (existing == null) {
                        Row { Checkbox(input.reminderMinutes != null, { edit(input.copy(reminderMinutes = if(it) 10 else null)) }); Text("Backend reminder", Modifier.padding(top = 12.dp)) }
                        if(input.reminderMinutes != null) OutlinedTextField(input.reminderMinutes.toString(), { value -> value.toIntOrNull()?.let { edit(input.copy(reminderMinutes = it)) } }, label = { Text("Minutes before") })
                    } else Text("Use Reminders on the event to manage existing reminders.", style = MaterialTheme.typography.bodySmall)
                    input.validation()?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Row {
                        TextButton(enabled = !state.busy, onClick = { discard = true }) { Text("Cancel") }
                        Button(enabled = !state.busy && input.validation() == null, onClick = { scope.launch { if (service.saveEvent(input, existing) is Outcome.Success) { editorJson = null; originalJson = null } } }) { Text("Save shared event") }
                    }
                }
            }
        }
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text("Discard event editor?") }, text = { Text("Your unsaved edits will be discarded. Any submitted request remains in the operation journal.") }, confirmButton = { TextButton(onClick = { editorJson = null; originalJson = null; discard = false }) { Text("Discard") } }, dismissButton = { TextButton(onClick = { discard = false }) { Text("Keep editing") } })
    deletionJson?.let { encoded -> val event = Json.decodeFromString<ScheduleEvent>(encoded)
        AlertDialog(onDismissRequest = { if (!state.busy) deletionJson = null }, title = { Text("Delete shared event?") }, text = { Text("Delete ${event.title} from the backend and other devices?") }, confirmButton = { TextButton(enabled = !state.busy, onClick = { scope.launch { if(service.deleteEvent(event) is Outcome.Success) deletionJson = null } }) { Text("Delete shared event") } }, dismissButton = { TextButton(onClick = { deletionJson = null }) { Text("Cancel") } })
    }
}
