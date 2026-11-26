package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.time.*

@Serializable data class ScheduleCalendar(val id: String, val slug: String, val name: String, val writable: Boolean)
@Serializable data class ScheduleEvent(
    val id: String, val calendarId: String, val title: String, val date: String,
    val start: String = "", val end: String = "", val endDate: String? = null,
    val timezone: String, val allDay: Boolean, val notes: String = "", val location: String = "",
    val eventType: String = "meeting", val status: String = "scheduled", val tags: List<String> = emptyList(),
    val alarmCount: Int = 0, val fingerprint: String = "",
    val alarms: List<ScheduleAlarm> = emptyList(),
)
@Serializable data class ScheduleWindow(val start: String, val end: String, val timezone: String,
    val calendars: List<ScheduleCalendar>, val events: List<ScheduleEvent>, val stale: Boolean,
    val generatedAt: String, val warnings: List<String> = emptyList())
@Serializable data class ScheduleTodo(val id: String, val text: String, val completed: Boolean)
@Serializable data class ScheduleDay(val date: String, val revision: Long, val items: List<ScheduleTodo>, val mirrorStatus: String = "")
@Serializable data class ScheduleEventInput(
    val calendarId: String, val title: String, val eventDate: String, val timezone: String,
    val allDay: Boolean = false, val eventTime: String = "09:00", val endTime: String = "10:00",
    /** Exclusive for all-day events; calendar date of end for timed events. */
    val endDate: String? = null, val location: String = "", val notes: String = "",
    val eventType: String = "meeting", val status: String = "scheduled", val tags: List<String> = emptyList(),
    /** Creation only. Existing attached reminders use their own backend identities. */
    val reminderMinutes: Int? = null,
) {
    fun validation(): String? = try {
        require(calendarId.isNotBlank() && calendarId.length <= 255) { "Choose a writable calendar" }
        require(title.isNotBlank() && title.length <= 255) { "Enter a title of 1–255 characters" }
        require(location.length <= 2000 && notes.length <= 50_000) { "Event details exceed the supported size" }
        val zone = ZoneId.of(timezone); val date = LocalDate.parse(eventDate)
        if (allDay) require(LocalDate.parse(endDate ?: date.plusDays(1).toString()) > date) { "All-day end date must follow the start date (end is exclusive)" }
        else {
            val start = LocalDateTime.of(date, LocalTime.parse(eventTime))
            val end = LocalDateTime.of(LocalDate.parse(endDate ?: eventDate), LocalTime.parse(endTime))
            require(end > start) { "End must follow start" }
            require(zone.rules.getValidOffsets(start).size == 1 && zone.rules.getValidOffsets(end).size == 1) { "This local time is ambiguous or missing due to daylight saving time" }
        }
        require(reminderMinutes == null || reminderMinutes in 0..10080) { "Reminder must be 0–10080 minutes before the event" }
        null
    } catch (e: IllegalArgumentException) { e.message ?: "Check the event fields" }
      catch (_: DateTimeException) { "Use valid ISO dates, HH:mm times and an IANA time zone" }
}
@Serializable enum class ScheduleMutationState { PREPARED, SENDING, SUCCEEDED, REJECTED, UNCERTAIN }
@Serializable data class ScheduleMutation(val key: String, val operation: String, val payload: JsonObject,
    val state: ScheduleMutationState = ScheduleMutationState.PREPARED, val message: String = "", val result: JsonObject? = null)
