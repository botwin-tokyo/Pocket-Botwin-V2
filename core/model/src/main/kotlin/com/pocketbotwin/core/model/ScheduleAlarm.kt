package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.time.OffsetDateTime
import java.time.ZoneId

/** Absolute backend reminders only. Relative/recurring projections remain read-only. */
@Serializable data class ScheduleAlarmInput(
    val name: String, val triggerAt: String, val timezone: String,
    val enabled: Boolean = true, val alarmType: String = "notification",
    val destination: String? = null, val speak: Boolean = false, val requiresAck: Boolean = false,
) {
    fun validation(): String? = try {
        require(name.isNotBlank() && name.length <= 255) { "Enter a reminder name of 1–255 characters" }
        require(destination == null || destination.length <= 10000) { "Destination is too long" }
        require(alarmType in setOf("notification", "tts", "chat", "silent")) { "Choose a supported reminder type" }
        val time = OffsetDateTime.parse(triggerAt)
        val zone = ZoneId.of(timezone)
        require(time.offset in zone.rules.getValidOffsets(time.toLocalDateTime())) { "The UTC offset does not match this time zone and date" }
        null
    } catch (e: IllegalArgumentException) { e.message ?: "Check the reminder fields" }
      catch (_: java.time.DateTimeException) { "Enter a date/time with UTC offset and a valid time zone" }
}

@Serializable data class ScheduleAlarm(
    val id: String, val name: String, val input: ScheduleAlarmInput? = null,
    val removable: Boolean = false, val readOnlyReason: String = "",
    /** Retain unsupported settings for inspection without constructing a lossy update. */
    val details: JsonObject,
)
