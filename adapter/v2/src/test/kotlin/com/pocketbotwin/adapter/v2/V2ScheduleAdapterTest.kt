package com.pocketbotwin.adapter.v2

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class V2ScheduleAdapterTest {
    private val endpoint = EndpointIdentity("https://example.test")
    private val bindings = mutableListOf<CredentialBinding>()
    private val secrets = object : SecretStore {
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> { bindings += binding; return Outcome.Success(SecretMaterial("synthetic-key".toByteArray())) }
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial): Outcome<Unit> = error("No store")
        override suspend fun delete(ref: SecretRef): Outcome<Unit> = error("No delete")
    }
    private fun adapter(write: SecretRef = SecretRef("read"), execute: suspend (HttpRequest) -> HttpResponse) = V2ScheduleAdapter(V2ScheduleConnection(endpoint, SecretRef("read"), write), HttpTransport(execute), secrets)
    private fun response(body: String, status: Int = 200) = HttpResponse(status, emptyMap(), body.toByteArray())
    private val empty = buildJsonObject {}
    @Test fun sharedKeyAndSeparateKeysAreBothBoundToExactEndpoint() = runTest {
        val a = adapter(SecretRef("write")) { response("""{"result":{}}""") }
        a.capabilities(); a.dispatch("deleteEvent", buildJsonObject { put("id", "event") }, "persistent-key-0001")
        assertEquals(listOf("read", "write"), bindings.map { it.secretRef.value }); assertTrue(bindings.all { it.endpoint == endpoint && it.protocol == V2ScheduleAdapter.PROTOCOL })
        adapter { response("""{"result":{}}""") }.dispatch("deleteEvent", empty, "persistent-key-0002")
        assertEquals("read", bindings.last().secretRef.value)
    }
    @Test fun exactEnvelopeKeyIsPreservedAcrossExplicitRetry() = runTest {
        val calls = mutableListOf<HttpRequest>(); val a = adapter { calls += it; response("""{"result":{}}""") }
        repeat(2) { a.dispatch("addTodo", buildJsonObject { put("date", "2026-10-14"); put("baseRevision", 3); put("text", "Task") }, "persistent-key-0001") }
        assertArrayEquals(calls[0].body, calls[1].body); assertEquals("https://example.test/v1/schedule/dispatch", calls[0].url)
        assertEquals("PocketBotwin/0.1 Android", calls[0].headers["User-Agent"])
    }
    @Test fun windowsBoundInclusiveDatesAndValidateZone() {
        V2ScheduleAdapter.windowPayload("2026-01-01", "2026-03-03", "UTC")
        assertThrows(IllegalArgumentException::class.java) { V2ScheduleAdapter.windowPayload("2026-01-01", "2026-03-04", "UTC") }
        assertThrows(IllegalArgumentException::class.java) { V2ScheduleAdapter.windowPayload("2026-02-01", "2026-01-01", "UTC") }
    }
    @Test fun calendarSlugResolvesToWriteIdentityAndFingerprintsIgnoreObjectOrder() {
        val text = """{"generatedAt":"now","stale":false,"calendars":[{"id":"cal-id","slug":"work","name":"Work","writable":true}],"events":[{"id":"e","title":"Test","date":"2026-10-14","start":"09:00","end":"10:00","timezone":"UTC","allDay":false,"calendar":"work"}]}"""
        val root = Json.parseToJsonElement(text).jsonObject
        val parsed = V2ScheduleAdapter.parseWindow(root, "2026-10-14", "2026-10-14", "UTC")
        assertEquals("cal-id", parsed.events.single().calendarId)
        val event = root["events"]!!.jsonArray.single().jsonObject
        val changed = JsonObject(root + ("events" to JsonArray(listOf(JsonObject(event.toList().reversed().toMap())))))
        assertEquals(parsed.events.single().fingerprint, V2ScheduleAdapter.parseWindow(changed, "2026-10-14", "2026-10-14", "UTC").events.single().fingerprint)
    }
    @Test fun dayRevisionOrderAndIdentitySurviveParsing() {
        val day = V2ScheduleAdapter.parseDay(Json.parseToJsonElement("""{"date":"2026-10-14","revision":7,"items":[{"id":"b","text":"B","completed":true},{"id":"a","text":"A","completed":false}]}""").jsonObject)
        assertEquals(7L, day.revision); assertEquals(listOf("b", "a"), day.items.map { it.id })
    }
    @Test fun daylightSavingGapsAndFoldsAreRejected() {
        val input = ScheduleEventInput("calendar", "Test", "2026-03-08", "America/Toronto", eventTime = "02:30", endTime = "03:30")
        assertNotNull(input.validation()); assertNotNull(input.copy(eventDate = "2026-11-01", eventTime = "01:30", endTime = "02:30").validation())
        assertNull(input.copy(eventDate = "2026-03-09").validation())
    }
    @Test fun allDayEndIsExclusiveAndReminderIsBackendOwned() {
        val payload = V2ScheduleAdapter.eventPayload(ScheduleEventInput("calendar", "Test", "2026-10-14", "UTC", allDay = true, reminderMinutes = 10))
        assertEquals("2026-10-15", payload["endDate"]!!.jsonPrimitive.content)
        assertFalse(payload.containsKey("eventTime")); assertEquals(10, payload["notification"]!!.jsonObject["leadMinutes"]!!.jsonPrimitive.int)
    }
    @Test fun authAndConflictDoNotReflectPrivateServerText() = runTest {
        for ((status, code) in listOf(401 to "AUTH_REJECTED", 409 to "CONFLICT", 422 to "VALIDATION")) {
            val result = adapter { response("""{"error":{"code":"conflict","message":"private contents"}}""", status) }.capabilities() as Outcome.Failure
            assertEquals(code, result.error.code); assertFalse(result.error.userMessage.contains("private contents"))
        }
    }
    @Test fun partialSuccessRequiresReview() {
        assertTrue(V2ScheduleAdapter.requiresReview(Json.parseToJsonElement("""{"outcome":"partial_reminder","event":{"id":"already-created"}}""").jsonObject))
        assertFalse(V2ScheduleAdapter.requiresReview(Json.parseToJsonElement("""{"status":"scheduled"}""").jsonObject))
    }
    @Test fun networkFailureNeverRetriesAutomatically() = runTest {
        var calls = 0
        val result = adapter { calls++; throw java.io.IOException() }.dispatch("deleteEvent", empty, "persistent-key-0001")
        assertEquals(1, calls); assertEquals("UNCONFIRMED", (result as Outcome.Failure).error.code)
    }
    @Test fun alarmIdentityAndFullSettingsSurviveUpdateAndExactRetry() = runTest {
        val raw = Json.parseToJsonElement("""{"id":"alarm-1","name":"Reminder","enabled":false,"scopeType":"event","scopeRefId":"event-1","scheduleMode":"absolute","triggerAt":"2035-02-15T11:45:00-05:00","timezone":"America/Toronto","alarmType":"chat","destination":"chosen-destination","speak":true,"requiresAck":true,"executionState":"idle"}""").jsonObject
        val alarm = V2ScheduleAdapter.parseAlarm(raw, "event-1")
        assertTrue(alarm.removable); assertNotNull(alarm.input)
        val input = alarm.input!!
        val payload = V2ScheduleAdapter.alarmPayload(alarm.id, input.copy(name = "Edited"))
        assertEquals("alarm-1", payload["id"]!!.jsonPrimitive.content)
        assertEquals("chosen-destination", payload["input"]!!.jsonObject["destination"]!!.jsonPrimitive.content)
        assertTrue(payload["input"]!!.jsonObject["requiresAck"]!!.jsonPrimitive.boolean)
        assertTrue(payload["input"]!!.jsonObject["speak"]!!.jsonPrimitive.boolean)
        val requests = mutableListOf<HttpRequest>()
        val a = adapter(SecretRef("write")) { requests += it; response("""{"result":{"ok":true}}""") }
        repeat(2) { a.dispatch("updateEventAlarm", payload, "alarm-persistent-key-0001") }
        assertArrayEquals(requests[0].body, requests[1].body)
        assertEquals("write", bindings.last().secretRef.value)
        val deletion = V2ScheduleAdapter.removeAlarmPayload("event-1", alarm.id)
        assertEquals("event-1", deletion["eventId"]!!.jsonPrimitive.content)
        assertEquals("alarm-1", deletion["alarmId"]!!.jsonPrimitive.content)
        assertEquals("event-1", V2ScheduleAdapter.alarmPayload("event-1", input)["id"]!!.jsonPrimitive.content)
    }
    @Test fun unsupportedAlarmProjectionIsRetainedWithoutLossyEdit() {
        val raw = Json.parseToJsonElement("""{"id":"alarm","name":"Relative","scopeType":"event","scopeRefId":"event","scheduleMode":"relative","offsetMinutes":-15,"recurrence":"weekly"}""").jsonObject
        val alarm = V2ScheduleAdapter.parseAlarm(raw, "event")
        assertNull(alarm.input); assertTrue(alarm.removable); assertEquals(raw, alarm.details)
        assertFalse(V2ScheduleAdapter.parseAlarm(raw, "other-event").removable)
    }
    @Test fun alarmTimesRequireOffsetMatchingZoneAndPreserveExplicitFoldChoice() {
        val input = ScheduleAlarmInput("Reminder", "2026-11-01T01:30:00-04:00", "America/Toronto")
        assertNull(input.validation())
        assertNull(input.copy(triggerAt = "2026-11-01T01:30:00-05:00").validation())
        assertNotNull(input.copy(triggerAt = "2026-11-01T01:30:00-06:00").validation())
        assertNotNull(input.copy(triggerAt = "2026-03-08T02:30:00-05:00").validation())
        assertNotNull(input.copy(triggerAt = "2026-11-01T01:30:00").validation())
    }
}
