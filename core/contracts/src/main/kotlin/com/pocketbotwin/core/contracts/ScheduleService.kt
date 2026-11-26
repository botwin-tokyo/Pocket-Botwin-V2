package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.StateFlow

data class SharedScheduleState(val configured: Boolean = false, val busy: Boolean = false,
    val window: ScheduleWindow? = null, val day: ScheduleDay? = null,
    val pending: ScheduleMutation? = null, val message: String? = null,
    val cached: Boolean = true, val standaloneAlarms: List<ScheduleAlarm> = emptyList())

interface ScheduleService {
    val state: StateFlow<SharedScheduleState>
    suspend fun loadWindow(start: String, end: String, timezone: String, sync: Boolean = false): Outcome<Unit>
    suspend fun loadDay(date: String): Outcome<Unit>
    suspend fun loadStandaloneAlarms(): Outcome<Unit>
    suspend fun saveEvent(input: ScheduleEventInput, existing: ScheduleEvent? = null): Outcome<Unit>
    suspend fun deleteEvent(event: ScheduleEvent): Outcome<Unit>
    suspend fun saveAlarm(event: ScheduleEvent, input: ScheduleAlarmInput, existing: ScheduleAlarm? = null): Outcome<Unit>
    suspend fun removeAlarm(event: ScheduleEvent, alarm: ScheduleAlarm): Outcome<Unit>
    suspend fun addTodo(day: ScheduleDay, text: String): Outcome<Unit>
    suspend fun updateTodo(day: ScheduleDay, item: ScheduleTodo, text: String, completed: Boolean): Outcome<Unit>
    suspend fun deleteTodo(day: ScheduleDay, item: ScheduleTodo): Outcome<Unit>
    suspend fun reorder(day: ScheduleDay, ids: List<String>): Outcome<Unit>
    /** Explicitly retries the exact durable envelope/key; never synthesizes a replacement request. */
    suspend fun retryPending(): Outcome<Unit>
    /** User has reviewed the backend outcome. Archive the receipt, never erase it. */
    suspend fun acknowledgePending(): Outcome<Unit>
}
