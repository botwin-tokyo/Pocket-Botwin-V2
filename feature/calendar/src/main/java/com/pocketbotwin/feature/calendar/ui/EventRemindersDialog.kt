package com.pocketbotwin.feature.calendar.ui

import androidx.compose.foundation.layout.*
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
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.time.*

/** Calendar owns reminder UI; the service owns all transport, receipts and delivery. */
@Composable
fun EventRemindersDialog(service: ScheduleService, opened: ScheduleEvent, onDismiss: () -> Unit) {
    val state by service.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val event = state.window?.events?.firstOrNull { it.id == opened.id }
    val writable = event != null && state.window?.calendars?.any { it.id == event.calendarId && it.writable } == true
    var inputJson by rememberSaveable { mutableStateOf<String?>(null) }
    var baselineJson by rememberSaveable { mutableStateOf<String?>(null) }
    var alarmJson by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteJson by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteEventJson by rememberSaveable { mutableStateOf<String?>(null) }
    var discard by rememberSaveable { mutableStateOf(false) }
    fun edit(input: ScheduleAlarmInput, alarm: ScheduleAlarm?) {
        baselineJson = Json.encodeToString(requireNotNull(event))
        alarmJson = alarm?.let { Json.encodeToString(it) }
        inputJson = Json.encodeToString(input)
    }
    Dialog(onDismissRequest = { if (!state.busy && inputJson == null && deleteJson == null) onDismiss() }) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().fillMaxHeight(.85f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Event reminders", style = MaterialTheme.typography.titleLarge)
                Text(event?.title ?: opened.title)
                Text("Delivered by your backend. Absolute reminders keep their own trigger time when an event moves.", style = MaterialTheme.typography.bodySmall)
                state.message?.let { Text(it) }
                if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (event == null) Text("This event is no longer in the loaded window. Close this view and refresh the calendar.")
                if (state.window?.stale == true) Text("Showing cached reminders. Refresh for the latest settings.")
                Row {
                    TextButton(enabled = !state.busy, onClick = { state.window?.let { w -> scope.launch { service.loadWindow(w.start, w.end, w.timezone, true) } } }) { Text("Refresh reminders") }
                    TextButton(enabled = writable && !state.busy, onClick = {
                        val e = requireNotNull(event)
                        val trigger = runCatching {
                            LocalDateTime.of(LocalDate.parse(e.date), if (e.allDay) LocalTime.of(9, 0) else LocalTime.parse(e.start))
                                .atZone(ZoneId.of(e.timezone)).minusMinutes(15).toOffsetDateTime().toString()
                        }.getOrDefault("")
                        edit(ScheduleAlarmInput(e.title.take(255), trigger, e.timezone), null)
                    }) { Text("Add reminder") }
                }
                if (event?.alarms?.isEmpty() == true) Text(if (event.alarmCount == 0) "No attached reminders" else "Refresh to load reminder details")
                event?.alarms?.forEach { alarm ->
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            fun detail(key: String) = (alarm.details[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content.orEmpty()
                            Text(alarm.name, style = MaterialTheme.typography.titleMedium)
                            Text(when (detail("enabled")) { "true" -> "Enabled"; "false" -> "Disabled"; else -> "Enabled state unavailable" })
                            Text("${detail("triggerAt").ifBlank { "Trigger time unavailable" }} · ${detail("timezone")}")
                            Text("Type: ${detail("alarmType").ifBlank { detail("type") }} · Schedule: ${detail("scheduleMode")}")
                            if (detail("destination").isNotBlank()) Text("Destination: ${detail("destination")}")
                            Text("Speak: ${detail("speak").ifBlank { "unavailable" }} · Acknowledge: ${detail("requiresAck").ifBlank { "unavailable" }}")
                            if (detail("executionState").isNotBlank()) Text("Delivery: ${detail("executionState")}")
                            if (detail("nextFireAt").isNotBlank()) Text("Next trigger: ${detail("nextFireAt")}")
                            if (alarm.readOnlyReason.isNotBlank()) Text(alarm.readOnlyReason)
                            Row {
                                TextButton(enabled = writable && !state.busy && alarm.input != null, onClick = { edit(alarm.input!!, alarm) }) { Text("Edit reminder") }
                                TextButton(enabled = writable && !state.busy && alarm.removable, onClick = {
                                    deleteEventJson = Json.encodeToString(requireNotNull(event)); deleteJson = Json.encodeToString(alarm)
                                }) { Text("Remove reminder") }
                            }
                        }
                    }
                }
                TextButton(enabled = !state.busy, onClick = onDismiss) { Text("Close reminders") }
            }
        }
    }
    inputJson?.let { encoded ->
        val input = Json.decodeFromString<ScheduleAlarmInput>(encoded)
        fun change(value: ScheduleAlarmInput) { inputJson = Json.encodeToString(value) }
        Dialog(onDismissRequest = { if (!state.busy) discard = true }) {
            Surface(shape = MaterialTheme.shapes.large) {
                Column(Modifier.fillMaxWidth().fillMaxHeight(.9f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (alarmJson == null) "New event reminder" else "Edit event reminder", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(input.name, { change(input.copy(name = it)) }, enabled = !state.busy, label = { Text("Reminder name") })
                    OutlinedTextField(input.triggerAt, { change(input.copy(triggerAt = it)) }, enabled = !state.busy, label = { Text("Trigger time with UTC offset") }, supportingText = { Text("Example: 2035-02-15T11:45:00-05:00") })
                    OutlinedTextField(input.timezone, { change(input.copy(timezone = it)) }, enabled = !state.busy, label = { Text("Reminder time zone") })
                    Row { Switch(input.enabled, { change(input.copy(enabled = it)) }, enabled = !state.busy); Text("Reminder enabled", Modifier.padding(12.dp)) }
                    Text("Delivery type")
                    listOf("notification", "tts", "chat", "silent").forEach { type ->
                        Row { RadioButton(input.alarmType == type, { change(input.copy(alarmType = type)) }, enabled = !state.busy); Text(when(type) { "tts" -> "Text to speech"; "notification" -> "Notification"; "chat" -> "Chat"; else -> "Silent" }, Modifier.padding(top = 12.dp)) }
                    }
                    OutlinedTextField(input.destination.orEmpty(), { change(input.copy(destination = it.ifEmpty { null })) }, enabled = !state.busy, label = { Text("Destination (optional)") })
                    Row { Switch(input.speak, { change(input.copy(speak = it)) }, enabled = !state.busy); Text("Speak reminder", Modifier.padding(12.dp)) }
                    Row { Switch(input.requiresAck, { change(input.copy(requiresAck = it)) }, enabled = !state.busy); Text("Require acknowledgement", Modifier.padding(12.dp)) }
                    input.validation()?.let { Text(it) }
                    state.message?.let { Text(it) }
                    Button(enabled = !state.busy && input.validation() == null, onClick = {
                        val baseline = Json.decodeFromString<ScheduleEvent>(baselineJson!!)
                        val alarm = alarmJson?.let { Json.decodeFromString<ScheduleAlarm>(it) }
                        scope.launch { if (service.saveAlarm(baseline, input, alarm) is Outcome.Success) inputJson = null }
                    }) { Text("Save reminder") }
                    TextButton(enabled = !state.busy, onClick = { discard = true }) { Text("Cancel reminder edit") }
                }
            }
        }
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text("Discard reminder changes?") },
        text = { Text("Your unsaved reminder settings will be lost.") },
        confirmButton = { TextButton(onClick = { inputJson = null; discard = false }) { Text("Discard reminder changes") } },
        dismissButton = { TextButton(onClick = { discard = false }) { Text("Keep editing reminder") } })
    deleteJson?.let { encoded ->
        val alarm = Json.decodeFromString<ScheduleAlarm>(encoded)
        AlertDialog(onDismissRequest = { if (!state.busy) deleteJson = null }, title = { Text("Remove this reminder?") },
            text = { Column { Text("Remove ${alarm.name} from this event? The event itself will stay."); state.message?.let { Text(it) } } },
            confirmButton = { TextButton(enabled = !state.busy, onClick = {
                val baseline = Json.decodeFromString<ScheduleEvent>(deleteEventJson!!)
                scope.launch { if (service.removeAlarm(baseline, alarm) is Outcome.Success) deleteJson = null }
            }) { Text("Confirm removal") } },
            dismissButton = { TextButton(enabled = !state.busy, onClick = { deleteJson = null }) { Text("Keep reminder") } })
    }
}
