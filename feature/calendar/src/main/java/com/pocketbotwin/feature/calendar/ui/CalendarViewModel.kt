package com.pocketbotwin.feature.calendar.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketbotwin.core.contracts.CalendarRepository
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.calendar.domain.EventValidation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.*
import java.util.UUID

data class EventEditorState(
    val original: CalendarEvent? = null,
    val title: String = "",
    val allDay: Boolean = false,
    val start: String = LocalDate.now().atTime(9, 0).toString(),
    val end: String = LocalDate.now().atTime(10, 0).toString(),
    val zone: String = ZoneId.systemDefault().id,
    val location: String = "",
    val notes: String = "",
    val reminder: String = "",
    val laterOffset: Boolean = false,
    val error: String? = null,
)
data class CalendarUiState(val events: List<CalendarEvent> = emptyList(), val loading: Boolean = true, val error: String? = null, val editor: EventEditorState? = null, val pendingDelete: CalendarEvent? = null, val busy: Boolean = false)

class CalendarViewModel(private val repository: CalendarRepository) : ViewModel() {
    private val mutable = MutableStateFlow(CalendarUiState())
    val state = mutable.asStateFlow()
    private var observation: Job? = null
    init { retry() }
    fun retry() {
        observation?.cancel()
        mutable.update { it.copy(loading = true, error = null) }
        observation = viewModelScope.launch {
            repository.observeEvents().catch { error ->
                if (error is CancellationException) throw error
                mutable.update { it.copy(loading = false, error = "Calendar cannot read its local store. Other sections remain available. Retry to reopen it; no data has been reset.") }
            }.collect { events ->
                val valid = events.filter { RecordValidators.event(it) is ValidationResult.Valid }
                mutable.update { it.copy(events = valid, loading = false, error = if (valid.size != events.size) "Some events have invalid dates and could not be displayed. Their stored data has been kept." else null) }
            }
        }
    }
    fun create(date: LocalDate = LocalDate.now(),zoneId:String=ZoneId.systemDefault().id) { mutable.update { it.copy(editor = EventEditorState(start = date.atTime(9, 0).toString(), end = date.atTime(10, 0).toString(),zone=zoneId)) } }
    fun open(id: RecordId) {
        viewModelScope.launch {
            try {
                val event = repository.get(id)
                if (event == null) mutable.update { it.copy(error = "This event is no longer available locally.") } else edit(event)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { mutable.update { it.copy(error = "This event could not be opened. Retry without leaving Calendar.") } }
        }
    }
    fun edit(event: CalendarEvent) {
        val schedule = event.schedule
        val zone = (schedule as? EventSchedule.Timed)?.timeZoneId ?: ZoneId.systemDefault().id
        val editor = EventEditorState(original = event, title = event.title, allDay = schedule is EventSchedule.AllDay,
            start = when (schedule) { is EventSchedule.AllDay -> schedule.startDate; is EventSchedule.Timed -> Instant.ofEpochMilli(schedule.startEpochMillis).atZone(ZoneId.of(zone)).toLocalDateTime().toString() },
            end = when (schedule) { is EventSchedule.AllDay -> schedule.endDateExclusive; is EventSchedule.Timed -> Instant.ofEpochMilli(schedule.endEpochMillis).atZone(ZoneId.of(zone)).toLocalDateTime().toString() },
            zone = zone, location = event.location, notes = event.notes, reminder = event.reminderMinutesBefore?.toString().orEmpty(),
            laterOffset = schedule is EventSchedule.Timed && Instant.ofEpochMilli(schedule.startEpochMillis).atZone(ZoneId.of(zone)).let { it.offset == it.withLaterOffsetAtOverlap().offset && it.offset != it.withEarlierOffsetAtOverlap().offset })
        mutable.update { it.copy(editor = editor) }
    }
    fun updateEditor(transform: (EventEditorState) -> EventEditorState) { if (mutable.value.busy) return; mutable.update { it.copy(editor = it.editor?.let(transform)?.copy(error = null)) } }
    fun changeAllDay(value: Boolean) = updateEditor { old ->
        old.copy(allDay = value, start = if (value) old.start.take(10) else old.start.take(10) + "T09:00", end = if (value) runCatching { LocalDate.parse(old.end.take(10)).takeIf { it.isAfter(LocalDate.parse(old.start.take(10))) } ?: LocalDate.parse(old.start.take(10)).plusDays(1) }.getOrDefault(LocalDate.now().plusDays(1)).toString() else old.end.take(10) + "T10:00")
    }
    fun dismissEditor() { if (!mutable.value.busy) mutable.update { it.copy(editor = null) } }
    fun askDelete(event: CalendarEvent?) { mutable.update { it.copy(pendingDelete = event) } }
    fun delete() {
        val event = mutable.value.pendingDelete ?: return
        operation { when (val result = repository.delete(event.id, event.revision)) {
            is WriteResult.Saved -> mutable.update { it.copy(pendingDelete = null, editor = null) }
            else -> mutable.update { it.copy(error = result.message(), pendingDelete = null) }
        } }
    }
    fun save() {
        val editor = mutable.value.editor ?: return
        val issue = EventValidation.titleError(editor.title) ?: EventValidation.rangeError(editor.start, editor.end, editor.allDay, editor.zone, editor.laterOffset)
            ?: if (editor.reminder.isNotBlank() && (editor.reminder.toIntOrNull() == null || editor.reminder.toInt() !in 0..525600)) "Reminder must be 0–525600 minutes, or empty." else null
        if (issue != null) { updateEditor { it.copy(error = issue) }; mutable.update { it.copy(editor = it.editor?.copy(error = issue)) }; return }
        val schedule = if (editor.allDay) EventSchedule.AllDay(editor.start.trim(), editor.end.trim()) else EventSchedule.Timed(EventValidation.resolveLocal(editor.start, editor.zone, editor.laterOffset).toInstant().toEpochMilli(), EventValidation.resolveLocal(editor.end, editor.zone, editor.laterOffset).toInstant().toEpochMilli(), editor.zone.trim())
        val event = (editor.original ?: CalendarEvent(RecordId(UUID.randomUUID().toString()), editor.title, schedule)).copy(title = editor.title.trim(), schedule = schedule, location = editor.location.trim(), notes = editor.notes, reminderMinutesBefore = editor.reminder.toIntOrNull())
        operation { when (val result = repository.save(event, editor.original?.revision ?: 0)) {
            is WriteResult.Saved -> mutable.update { it.copy(editor = null) }
            else -> mutable.update { it.copy(editor = it.editor?.copy(error = result.message())) }
        } }
    }
    private fun operation(block: suspend () -> Unit) { if (mutable.value.busy) return; mutable.update { it.copy(busy = true, error = null) }; viewModelScope.launch { try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { mutable.update { it.copy(error = "The change could not be saved. Your editor is still available. Retry or copy your changes.") } } finally { mutable.update { it.copy(busy = false) } } } }
    private fun WriteResult<*>.message(): String = when (this) { is WriteResult.Conflict -> "This event changed elsewhere. Your proposed changes are kept. Close and reopen the event to review the latest version before applying them."; is WriteResult.Rejected -> issues.joinToString("\n") { it.message }; is WriteResult.Failed -> error.userMessage; WriteResult.Missing -> "This event was removed. Copy your changes into a new event."; is WriteResult.Saved -> "Saved" }
}
