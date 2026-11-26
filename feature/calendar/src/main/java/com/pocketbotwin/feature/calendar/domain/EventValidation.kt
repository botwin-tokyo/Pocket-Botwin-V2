package com.pocketbotwin.feature.calendar.domain

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Local date/time input never silently shifts through a daylight-saving gap. */
object EventValidation {
    fun titleError(title: String): String? = when {
        title.isBlank() -> "Add an event title."
        title.trim().length > 240 -> "Keep the title within 240 characters."
        title.any { it.isISOControl() } -> "The title cannot contain line breaks or control characters."
        else -> null
    }

    fun resolveLocal(local: String, zone: String, preferLaterOffset: Boolean = false): ZonedDateTime {
        val dateTime = LocalDateTime.parse(local.trim())
        val zoneId = ZoneId.of(zone.trim())
        val offsets = zoneId.rules.getValidOffsets(dateTime)
        require(offsets.isNotEmpty()) { "That time does not exist in $zone because clocks move forward. Choose another time." }
        return ZonedDateTime.ofLocal(dateTime, zoneId, if (preferLaterOffset) offsets.last() else offsets.first())
    }

    fun rangeError(start: String, end: String, allDay: Boolean, zone: String, laterOffset: Boolean = false): String? = try {
        if (allDay) {
            require(LocalDate.parse(end.trim()).isAfter(LocalDate.parse(start.trim()))) {
                "The end date is exclusive and must be after the start date."
            }
        } else {
            val first = resolveLocal(start, zone, laterOffset)
            val last = resolveLocal(end, zone, laterOffset)
            require(last.toInstant().isAfter(first.toInstant())) { "The end must be after the start." }
        }
        null
    } catch (e: IllegalArgumentException) {
        e.message ?: "Check the event dates."
    } catch (_: DateTimeException) {
        if (allDay) "Use dates such as 2026-09-30." else "Use times such as 2026-09-30T14:30 and a valid zone such as Europe/London."
    }
}
