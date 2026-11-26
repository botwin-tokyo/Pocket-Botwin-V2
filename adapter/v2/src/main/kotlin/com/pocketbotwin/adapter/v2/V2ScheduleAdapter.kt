package com.pocketbotwin.adapter.v2

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

data class V2ScheduleConnection(val endpoint: EndpointIdentity, val readSecret: SecretRef, val writeSecret: SecretRef = readSecret)

/** Fixed V2 schedule dispatch only. Read and write bindings may refer to the same key. */
class V2ScheduleAdapter(private val config: V2ScheduleConnection, private val transport: HttpTransport, private val secrets: SecretStore) {
    suspend fun capabilities(): Outcome<JsonObject> = dispatch("capabilities", buildJsonObject {})
    suspend fun window(start: String, end: String, timezone: String, sync: Boolean = false, key: String? = null): Outcome<ScheduleWindow> {
        val payload = windowPayload(start, end, timezone)
        return when (val result = dispatch(if (sync) "syncWindow" else "loadWindow", payload, key)) {
            is Outcome.Success -> decode { parseWindow(result.value, start, end, timezone) }
            else -> result.failure()
        }
    }
    suspend fun day(date: String): Outcome<ScheduleDay> {
        LocalDate.parse(date)
        return when (val result = dispatch("getTodos", buildJsonObject { put("date", date) })) {
            is Outcome.Success -> decode { parseDay(result.value).also { require(it.date == date) } }
            else -> result.failure()
        }
    }
    private val client = V2DispatchClient(config, transport, secrets, PROTOCOL, "schedule", reads, writes)
    suspend fun dispatch(operation: String, payload: JsonObject, key: String? = null): Outcome<JsonObject> =
        when (val result = client.dispatch(operation, payload, key)) {
            is Outcome.Success -> decode { result.value.jsonObject }
            else -> result.failure()
        }
    suspend fun standaloneAlarms(): Outcome<List<ScheduleAlarm>> = when(val result = client.dispatch("readStandaloneAlarms", buildJsonObject {})) {
        is Outcome.Success -> decode { result.value.jsonArray.also { require(it.size <= 10000) }.map { parseAlarm(it.jsonObject, "") } }
        else -> result.failure()
    }
    companion object {
        const val PROTOCOL = "agent-v2-schedule-v1"
        private val reads = setOf("capabilities", "loadWindow", "getTodos", "readStandaloneAlarms")
        private val writes = setOf("syncWindow", "createEvent", "updateEvent", "deleteEvent", "addTodo", "updateTodo", "deleteTodo", "replaceTodos", "addEventAlarm", "updateEventAlarm", "removeEventAlarm")
        fun alarmPayload(id: String, input: ScheduleAlarmInput): JsonObject {
            require(id.isNotBlank() && id.length <= 255 && id.none(Char::isISOControl))
            require(input.validation() == null) { input.validation().orEmpty() }
            return buildJsonObject {
                put("id", id)
                put("input", buildJsonObject {
                    put("name", input.name); put("enabled", input.enabled); put("scheduleMode", "absolute")
                    put("triggerAt", input.triggerAt); put("timezone", input.timezone); put("alarmType", input.alarmType)
                    put("destination", input.destination?.let(::JsonPrimitive) ?: JsonNull)
                    put("speak", input.speak); put("requiresAck", input.requiresAck)
                })
            }
        }
        fun removeAlarmPayload(eventId: String, alarmId: String): JsonObject {
            require(listOf(eventId, alarmId).all { it.isNotBlank() && it.length <= 255 && it.none(Char::isISOControl) })
            return buildJsonObject { put("eventId", eventId); put("alarmId", alarmId) }
        }
        fun parseAlarm(alarm: JsonObject, eventId: String): ScheduleAlarm {
            val id = alarm.id()
            val owned = alarm.optional("scopeType") == "event" && alarm.optional("scopeRefId") == eventId
            val input = runCatching {
                require(owned && alarm.string("scheduleMode") == "absolute")
                ScheduleAlarmInput(alarm.string("name"), alarm.string("triggerAt"), alarm.string("timezone"),
                    alarm["enabled"]!!.jsonPrimitive.boolean, alarm.string("alarmType"),
                    if (alarm["destination"] == JsonNull || alarm["destination"] == null) null else alarm.string("destination"),
                    alarm["speak"]!!.jsonPrimitive.boolean, alarm["requiresAck"]!!.jsonPrimitive.boolean).also { require(it.validation() == null) }
            }.getOrNull()
            return ScheduleAlarm(id, alarm.optional("name").ifBlank { "Reminder" }, input, owned,
                if (input == null) "This reminder has unsupported or incomplete settings and cannot be edited here." else "", alarm)
        }
        fun windowPayload(start: String, end: String, timezone: String): JsonObject {
            require(ChronoUnit.DAYS.between(LocalDate.parse(start), LocalDate.parse(end)) in 0..61)
            ZoneId.of(timezone)
            return buildJsonObject { put("start", start); put("end", end); put("timezone", timezone) }
        }
        fun eventPayload(input: ScheduleEventInput): JsonObject {
            require(input.validation() == null) { input.validation().orEmpty() }
            return buildJsonObject {
                put("calendarId", input.calendarId); put("title", input.title.trim()); put("eventDate", input.eventDate)
                put("timezone", input.timezone); put("allDay", input.allDay)
                if (!input.allDay) { put("eventTime", input.eventTime); put("endTime", input.endTime) }
                put("endDate", input.endDate ?: if (input.allDay) LocalDate.parse(input.eventDate).plusDays(1).toString() else input.eventDate)
                put("location", input.location); put("notes", input.notes); put("eventType", input.eventType); put("status", input.status)
                put("tags", JsonArray(input.tags.map(::JsonPrimitive)))
                input.reminderMinutes?.let { minutes -> put("notification", buildJsonObject { put("enabled", true); put("speak", false); put("leadMinutes", minutes) }) }
            }
        }
        fun parseDay(root: JsonObject): ScheduleDay {
            val date = root.string("date"); LocalDate.parse(date)
            val revision = root["revision"]!!.jsonPrimitive.long.also { require(it >= 0) }
            val items = root["items"]!!.jsonArray.also { require(it.size <= 1000) }.map { it.jsonObject.let { row -> ScheduleTodo(row.id(), row.string("text").also { require(it.length <= 10000) }, row["completed"]!!.jsonPrimitive.boolean) } }
            require(items.map { it.id }.distinct().size == items.size)
            return ScheduleDay(date, revision, items, root.optional("mirrorStatus"))
        }
        fun parseWindow(root: JsonObject, start: String, end: String, timezone: String): ScheduleWindow {
            val calendars = root["calendars"]!!.jsonArray.also { require(it.size <= 500) }.map { it.jsonObject.let { c -> ScheduleCalendar(c.id(), c.string("slug"), c.string("name"), c["writable"]!!.jsonPrimitive.boolean) } }
            require(calendars.map { it.id }.distinct().size == calendars.size && calendars.map { it.slug }.distinct().size == calendars.size)
            val events = root["events"]!!.jsonArray.also { require(it.size <= 10000) }.map { it.jsonObject.let { e ->
                val calendarId = calendars.firstOrNull { it.slug == e.string("calendar") || it.id == e.string("calendar") }?.id ?: ""
                ScheduleEvent(e.id(), calendarId, e.string("title"), e.string("date"), e.optional("start"), e.optional("end"), e.optional("endDate").ifBlank { null }, e.optional("timezone").ifBlank { timezone }, e["allDay"]!!.jsonPrimitive.boolean,
                    e.optional("description"), e.optional("location"), e.optional("eventType").ifBlank { "meeting" }, e.optional("status").ifBlank { "scheduled" },
                    e["tags"]?.jsonArray.orEmpty().map { t -> t.jsonPrimitive.content }, e["alarms"]?.jsonArray?.size ?: 0, hash(canonical(e)),
                    e["alarms"]?.jsonArray.orEmpty().also { require(it.size <= 1000) }.map { parseAlarm(it.jsonObject, e.id()) }.also { require(it.map { a -> a.id }.distinct().size == it.size) })
            } }
            require(events.map { it.id }.distinct().size == events.size)
            return ScheduleWindow(start, end, timezone, calendars, events, root["stale"]!!.jsonPrimitive.boolean, root.string("generatedAt"), root["warnings"]?.jsonArray.orEmpty().map { "The backend reported incomplete calendar data; refresh before editing." }.distinct())
        }
        /** Remote partial completion must remain reviewable, even in an HTTP 200 response. */
        fun requiresReview(result: JsonObject): Boolean = result["ok"] == JsonPrimitive(false) || result.any { (key, value) ->
            (key in setOf("status", "state", "outcome", "code") && value is JsonPrimitive && (value.content.contains("partial", true) || value.content.contains("uncertain", true))) || (value is JsonObject && requiresReview(value))
        }
        private fun canonical(value: JsonElement): String = when(value) { is JsonObject -> value.toSortedMap().entries.joinToString(",", "{", "}") { JsonPrimitive(it.key).toString() + ":" + canonical(it.value) }; is JsonArray -> value.joinToString(",", "[", "]", transform = ::canonical); else -> value.toString() }
        private fun hash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
        private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: error("Missing string")
        private fun JsonObject.optional(key: String) = if (get(key) == null || get(key) == JsonNull) "" else string(key)
        private fun JsonObject.id() = string("id").also { require(it.isNotBlank() && it.length <= 255 && it.none(Char::isISOControl)) }
        private fun error(code: String, message: String) = Outcome.Failure(AppError("schedule", "dispatch", code, message, remediation = Remediation.RECONCILE))
        private fun <T> Outcome<*>.failure(): Outcome<T> = when(this) { is Outcome.Failure -> this; is Outcome.Unsupported -> this; else -> error("Expected failure") }
        private inline fun <T> decode(block: () -> T): Outcome<T> = try { Outcome.Success(block()) } catch (_: Exception) { error("SCHEMA", "The backend returned an incompatible schedule response. Cached data is retained.") }
    }
}
