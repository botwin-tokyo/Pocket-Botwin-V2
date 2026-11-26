package com.pocketbotwin.feature.calendar.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pocketbotwin.core.contracts.CalendarRepository
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import java.time.*
import java.time.format.DateTimeFormatter

@Composable
fun CalendarScreen(repository: CalendarRepository, selectedRecordId: RecordId? = null, onSelectContext: (RecordRef) -> Unit = {}, modifier: Modifier = Modifier, onScheduleReminder:((CalendarEvent)->Unit)?=null, onCancelReminder:((RecordId)->Unit)?=null, reminderStatus:Map<RecordId,String> = emptyMap()) {
    val datePreferences=LocalPocketPreferences.current.dateTime
    val vm: CalendarViewModel = viewModel(key = "calendar-${System.identityHashCode(repository)}", factory = object : ViewModelProvider.Factory { @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = CalendarViewModel(repository) as T })
    val state by vm.state.collectAsStateWithLifecycle()
    var search by rememberSaveable { mutableStateOf("") }
    var monthMode by remember { mutableStateOf(true) }
    var monthString by rememberSaveable { mutableStateOf(YearMonth.now(ZoneId.of(datePreferences.timeZoneId)).toString()) }
    var dateString by rememberSaveable { mutableStateOf(LocalDate.now(ZoneId.of(datePreferences.timeZoneId)).toString()) }
    var contextEvent by remember { mutableStateOf<CalendarEvent?>(null) }
    CurrentDayEffect(datePreferences.timeZoneId) {
        dateString = it.toString(); monthString = YearMonth.from(it).toString(); monthMode = true; search = ""
    }
    val selectedDate = LocalDate.parse(dateString)
    val month = YearMonth.parse(monthString)
    LaunchedEffect(selectedRecordId) { selectedRecordId?.let(vm::open) }
    BackHandler(state.editor != null) { vm.dismissEditor() }
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeader("CALENDAR", "Local events · no account required")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !monthMode, onClick = { monthMode = false }, label = { Text("Agenda") })
            FilterChip(selected = monthMode, onClick = { monthMode = true }, label = { Text("Month") })
            Spacer(Modifier.weight(1f))
            Button(onClick = { vm.create(selectedDate,datePreferences.timeZoneId) }) { Text("New") }
        }
        TerminalTextField(search, { search = it }, Modifier.fillMaxWidth(), label = "Search events", singleLine = true)
        state.error?.let { InlineError(it, vm::retry) }
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        val active = state.events.filter { !it.archived && (search.isBlank() || listOf(it.title, it.location, it.notes).any { field -> field.contains(search, true) }) }
        val shown = if (monthMode) active.filter { it.occursOn(selectedDate,datePreferences.timeZoneId) } else active
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (monthMode) item { MonthPicker(month, selectedDate, active, onMonth = { monthString = it.toString() }, onDate = { dateString = it.toString() }) }
            if (!state.loading && state.error == null && shown.isEmpty()) item { EmptyState(if (search.isNotBlank()) "No matching events" else if (monthMode) "Nothing on $selectedDate" else "Your days, in one place", "Keep an appointment, a deadline or an all-day plan on this phone.", "Add event", { vm.create(selectedDate,datePreferences.timeZoneId) }) }
            items(shown, key = { it.id.value }) { event ->
                ClippedPanel(modifier = Modifier.fillMaxWidth(), onClick = { vm.edit(event) }) {
                    Text(event.title, style = MaterialTheme.typography.titleMedium)
                    Text(event.scheduleLabel(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                    if (event.location.isNotBlank()) Text(event.location, style = MaterialTheme.typography.bodySmall)
                    if (event.notes.isNotBlank()) Text(event.notes, maxLines = 2, style = MaterialTheme.typography.bodySmall)
                    event.reminderMinutesBefore?.let { minutes ->
                        Text("Reminder: $minutes min before · local Android delivery is best effort",style=MaterialTheme.typography.labelSmall)
                        reminderStatus[event.id]?.let {Text(it,style=MaterialTheme.typography.bodySmall)}
                        Row {if(onScheduleReminder!=null)TextButton(onClick={onScheduleReminder(event)}){Text("Schedule reminder")};if(onCancelReminder!=null)TextButton(onClick={onCancelReminder(event.id)}){Text("Cancel reminder")}}
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { vm.edit(event) }) { Text("Edit") }
                        TextButton(onClick = { contextEvent = event }) { Text("Use in chat") }
                        TextButton(onClick = { vm.askDelete(event) }) { Text("Delete") }
                    }
                }
            }
        }
    }
    state.editor?.let { editor -> EventEditor(editor, state.busy, vm::updateEditor, vm::changeAllDay, vm::save, vm::dismissEditor) }
    state.pendingDelete?.let { event -> ConfirmationSheet(title = "Delete local event?", message = "Delete “${event.title}” from this phone. This cannot be undone. No device-calendar event or server record will be deleted.", onConfirm = vm::delete, onDismiss = { vm.askDelete(null) }, confirmLabel = "Delete locally", destructive = true) }
    contextEvent?.let { event -> AlertDialog(onDismissRequest = { contextEvent = null }, title = { Text("1 event selected") }, text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(event.title); Text(event.scheduleLabel()); Text(event.location); Text(event.notes); Spacer(Modifier.height(12.dp)); Text("Only this event will be added to your chat draft. Review the destination before sending.") } }, confirmButton = { TextButton(onClick = { onSelectContext(RecordRef(RecordKind.CALENDAR_EVENT, event.id)); contextEvent = null }) { Text("Add to draft") } }, dismissButton = { TextButton(onClick = { contextEvent = null }) { Text("Cancel") } }) }
}

@Composable
private fun MonthPicker(month: YearMonth, selected: LocalDate, events: List<CalendarEvent>, onMonth: (YearMonth) -> Unit, onDate: (LocalDate) -> Unit) {
    val displayZoneId=LocalPocketPreferences.current.dateTime.timeZoneId
    ClippedPanel(Modifier.fillMaxWidth(), contentPadding = PaddingValues(8.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val calendarWidth = maxWidth.coerceAtLeast(336.dp)
            Column(Modifier.horizontalScroll(rememberScrollState())) {
                Column(Modifier.width(calendarWidth)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { onMonth(month.minusMonths(1)) }) { Text("Previous") }
            Text(month.format(DateTimeFormatter.ofPattern("MMM yyyy")), modifier = Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { onMonth(month.plusMonths(1)) }) { Text("Next") }
        }
        Row { listOf("M", "T", "W", "T", "F", "S", "S").forEach { Text(it, Modifier.weight(1f).padding(8.dp), style = MaterialTheme.typography.labelSmall) } }
        val offset = month.atDay(1).dayOfWeek.value - 1
        val cells = ((offset + month.lengthOfMonth() + 6) / 7) * 7
        (0 until cells).chunked(7).forEach { week ->
            Row {
                week.forEach { index ->
                    val day = index - offset + 1
                    if (day !in 1..month.lengthOfMonth()) Spacer(Modifier.weight(1f).height(48.dp)) else {
                        val date = month.atDay(day)
                        val count = events.count { it.occursOn(date,displayZoneId) }
                        Surface(modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = "$date, $count events" }.selectable(selected == date, role = Role.Button, onClick = { onDate(date) }), color = if (selected == date) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
                            Column(Modifier.padding(horizontal = 4.dp, vertical = 8.dp)) { Text(day.toString()); if (count > 0) Text("$count", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
                        }
                    }
                }
            }
        }
                }
            }
        }
    }
}

@Composable
private fun EventEditor(editor: EventEditorState, busy: Boolean, update: ((EventEditorState) -> EventEditorState) -> Unit, changeAllDay: (Boolean) -> Unit, save: () -> Unit, dismiss: () -> Unit) {
    AlertDialog(onDismissRequest = { if (!busy) dismiss() }, title = { Text(if (editor.original == null) "New event" else "Edit event") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TerminalTextField(editor.title, { value -> update { it.copy(title = value) } }, label = "Title", singleLine = true)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("All day", Modifier.padding(top = 12.dp)); Switch(editor.allDay, changeAllDay) }
            TerminalTextField(editor.start, { value -> update { it.copy(start = value) } }, label = if (editor.allDay) "Start date · YYYY-MM-DD" else "Start · YYYY-MM-DDTHH:MM", singleLine = true)
            TerminalTextField(editor.end, { value -> update { it.copy(end = value) } }, label = if (editor.allDay) "End date · exclusive" else "End · YYYY-MM-DDTHH:MM", singleLine = true)
            if (!editor.allDay) {
                TerminalTextField(editor.zone, { value -> update { it.copy(zone = value) } }, label = "Time zone · e.g. Europe/London", singleLine = true)
                Row { Checkbox(editor.laterOffset, { value -> update { it.copy(laterOffset = value) } }); Text("Use the later offset when clocks repeat an hour", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall) }
            }
            TerminalTextField(editor.location, { value -> update { it.copy(location = value) } }, label = "Location", singleLine = true)
            TerminalTextField(editor.notes, { value -> update { it.copy(notes = value) } }, label = "Notes", minLines = 3)
            TerminalTextField(editor.reminder, { value -> update { it.copy(reminder = value) } }, label = "Reminder minutes before (schedule after saving)", singleLine = true)
            Text("Save the event first, then use Schedule reminder on its card. Local Android delivery is best effort and requires notification access.", style = MaterialTheme.typography.bodySmall)
            editor.error?.let { InlineError(it) }
        }
    }, confirmButton = { TextButton(onClick = save, enabled = !busy) { Text(if (busy) "Saving…" else "Save") } }, dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("Cancel") } })
}

internal fun CalendarEvent.occursOn(date: LocalDate,displayZoneId:String?=null): Boolean = when (val value = schedule) {
    is EventSchedule.AllDay -> !date.isBefore(LocalDate.parse(value.startDate)) && date.isBefore(LocalDate.parse(value.endDateExclusive))
    is EventSchedule.Timed -> { val zone = ZoneId.of(displayZoneId ?: value.timeZoneId); val first = Instant.ofEpochMilli(value.startEpochMillis).atZone(zone).toLocalDate(); val last = Instant.ofEpochMilli(value.endEpochMillis - 1).atZone(zone).toLocalDate(); !date.isBefore(first) && !date.isAfter(last) }
}
@Composable
internal fun CalendarEvent.scheduleLabel(): String = when (val value = schedule) {
    is EventSchedule.AllDay -> "${value.startDate} → ${LocalDate.parse(value.endDateExclusive).minusDays(1)} · all day"
    is EventSchedule.Timed -> { val prefs=LocalPocketPreferences.current.dateTime;val zone = ZoneId.of(prefs.timeZoneId); val format = DateTimeFormatter.ofPattern(if(prefs.use24HourTime) "d MMM, HH:mm" else "d MMM, h:mm a"); "${Instant.ofEpochMilli(value.startEpochMillis).atZone(zone).format(format)} → ${Instant.ofEpochMilli(value.endEpochMillis).atZone(zone).format(format)} · ${zone.id} (event: ${value.timeZoneId})" }
}
