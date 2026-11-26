package com.pocketbotwin.app

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ScheduleControllerTest {
    private val root = ApplicationProvider.getApplicationContext<Context>()
    private val directory = File(root.cacheDir, "schedule-test-${UUID.randomUUID()}").apply { mkdirs() }
    private val context = object : ContextWrapper(root) { override fun getFilesDir() = directory }
    private val materials = mutableMapOf<SecretRef, ByteArray>()
    private val secrets = object : SecretStore {
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial): Outcome<Unit> { materials[binding.secretRef] = material.bytes.copyOf(); return Outcome.Success(Unit) }
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> = Outcome.Success(SecretMaterial(materials[binding.secretRef]!!.copyOf()))
        override suspend fun delete(ref: SecretRef): Outcome<Unit> { materials.remove(ref); return Outcome.Success(Unit) }
    }
    private fun response(result: String) = HttpResponse(200, emptyMap(), "{\"result\":$result}".toByteArray())
    private val day = ScheduleDay("2026-10-14", 2, listOf(ScheduleTodo("task", "Existing", false)))
    private fun dayResult(revision: Int = 2) = """{"date":"2026-10-14","revision":$revision,"items":[{"id":"task","text":"Existing","completed":false}]}"""
    private fun request(r: HttpRequest) = Json.parseToJsonElement(r.body!!.decodeToString()).jsonObject
    private suspend fun configured(transport: HttpTransport): ScheduleController = ScheduleController(context, secrets, transport).also { assertTrue(it.configure("https://example.test", "synthetic-key", "") is Outcome.Success) }
    @After fun cleanup() { directory.deleteRecursively() }

    @Test fun interruptedWritePersistsExactEnvelopeAcrossRestartAndReadsNeverReplay() = runBlocking {
        val mutations = mutableListOf<JsonObject>(); var fail = true
        val transport = HttpTransport { r -> val body = request(r)
            when(body["operation"]!!.jsonPrimitive.content) {
                "capabilities" -> response("""{"calendar":true,"todos":true}""")
                "getTodos" -> response(dayResult())
                else -> { mutations += body; if(fail) throw java.io.IOException(); response(dayResult(3)) }
            }
        }
        val first = configured(transport)
        assertTrue(first.addTodo(day, "Synthetic") is Outcome.Failure)
        val pending = first.state.value.pending!!; assertEquals(ScheduleMutationState.UNCERTAIN, pending.state)
        val restored = ScheduleController(context, secrets, transport)
        assertEquals(pending, restored.state.value.pending)
        restored.loadDay(day.date); assertEquals(1, mutations.size)
        assertTrue(restored.addTodo(day, "Do not duplicate") is Outcome.Unsupported)
        fail = false; assertTrue(restored.retryPending() is Outcome.Success)
        assertEquals(mutations[0], mutations[1]); assertEquals(ScheduleMutationState.SUCCEEDED, restored.state.value.pending!!.state)
    }
    @Test fun staleDayRevisionIsNotAutomaticallyRebased() = runBlocking {
        val calls = mutableListOf<JsonObject>()
        val c = configured(HttpTransport { r -> val body = request(r); calls += body
            if(body["operation"]!!.jsonPrimitive.content == "capabilities") response("""{"calendar":true,"todos":true}""")
            else HttpResponse(409, emptyMap(), """{"error":{"code":"conflict","current":{"revision":8}}}""".toByteArray())
        })
        assertTrue(c.updateTodo(day, day.items.single(), "My draft", true) is Outcome.Failure)
        assertEquals(2L, c.state.value.pending!!.payload["baseRevision"]!!.jsonPrimitive.long)
        assertEquals(ScheduleMutationState.REJECTED, c.state.value.pending!!.state)
        assertEquals(2, calls.size)
    }
    @Test fun successWithFailedRefreshDoesNotBecomeRetryableWrite() = runBlocking {
        val c = configured(HttpTransport { r -> when(request(r)["operation"]!!.jsonPrimitive.content) {
            "capabilities" -> response("""{"calendar":true,"todos":true}""")
            "getTodos" -> throw java.io.IOException()
            else -> response(dayResult(3))
        } })
        assertTrue(c.addTodo(day, "Synthetic") is Outcome.Success)
        assertEquals(ScheduleMutationState.SUCCEEDED, c.state.value.pending!!.state)
        assertTrue(c.retryPending() is Outcome.Unsupported)
        assertTrue(c.state.value.message.orEmpty().contains("No uncertain"))
    }
    @Test fun unknownConflictRetainsReceiptAndBlocksNewWrite() = runBlocking {
        val c = configured(HttpTransport { r -> if(request(r)["operation"]!!.jsonPrimitive.content == "capabilities") response("""{"calendar":true,"todos":true}""")
            else HttpResponse(409, emptyMap(), """{"error":{"code":"mutation_unknown"}}""".toByteArray()) })
        c.addTodo(day, "Synthetic")
        assertEquals(ScheduleMutationState.UNCERTAIN, c.state.value.pending!!.state)
        assertTrue(c.configure("https://different.test", "key", "") is Outcome.Unsupported)
        assertTrue(c.addTodo(day, "Another") is Outcome.Unsupported)
    }
    @Test fun partialReminderRetainsEventReceiptAndRequiresReview() = runBlocking {
        val c = configured(HttpTransport { r -> if(request(r)["operation"]!!.jsonPrimitive.content == "capabilities") response("""{"calendar":true,"todos":true}""")
            else response("""{"outcome":"partial_reminder","event":{"id":"saved-event"}}""") })
        c.addTodo(day, "Synthetic partial result")
        assertEquals(ScheduleMutationState.UNCERTAIN, c.state.value.pending!!.state)
        assertEquals("saved-event", c.state.value.pending!!.result!!["event"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        val restored = ScheduleController(context, secrets)
        assertEquals(c.state.value.pending, restored.state.value.pending)
    }
    @Test fun failedReadRetainsCachedDayAcrossRestart() = runBlocking {
        var offline = false
        val t = HttpTransport { r -> if(offline) throw java.io.IOException() else if(request(r)["operation"]!!.jsonPrimitive.content == "capabilities") response("""{"calendar":true,"todos":true}""") else response(dayResult()) }
        val c = configured(t); c.loadDay(day.date); offline = true; c.loadDay(day.date)
        assertEquals(day.items, c.state.value.day!!.items)
        assertEquals(c.state.value.day, ScheduleController(context, secrets, t).state.value.day)
    }
    @Test fun eventEditUsesFreshSyncSnapshotAndRejectsConcurrentChanges() = runBlocking {
        val operations = mutableListOf<String>()
        var title = "Original"
        fun window(stale: Boolean) = """{"stale":$stale,"generatedAt":"2026-10-14T12:00:00Z","calendars":[{"id":"calendar-id","slug":"personal","name":"Personal","writable":true}],"events":[{"id":"event-id","allDay":false,"title":"$title","calendar":"personal","date":"2026-10-14","start":"09:00","end":"10:00","timezone":"America/Toronto"}]}"""
        val c = configured(HttpTransport { r ->
            val op = request(r)["operation"]!!.jsonPrimitive.content; operations += op
            when(op) {
                "capabilities" -> response("""{"calendar":true,"todos":true}""")
                "syncWindow" -> response(window(false))
                "loadWindow" -> response(window(true))
                else -> response("{}")
            }
        })
        assertTrue(c.loadWindow(day.date, day.date, "America/Toronto", true) is Outcome.Success)
        assertFalse(c.state.value.window!!.stale)
        assertFalse(operations.contains("loadWindow"))
        val event = c.state.value.window!!.events.single()
        val input = ScheduleEventInput("calendar-id", "Edited", day.date, "America/Toronto")
        assertTrue(c.saveEvent(input, event) is Outcome.Success)
        assertEquals(listOf("syncWindow", "updateEvent", "loadWindow"), operations.takeLast(3))
        title = "Changed elsewhere"
        val writes = operations.count { it == "updateEvent" }
        assertTrue(c.saveEvent(input, event) is Outcome.Unsupported)
        assertEquals(writes, operations.count { it == "updateEvent" })
    }
    @Test fun alarmLostResponseRetainsExactIdentityAndRetryAcrossRestart() = runBlocking {
        val requests = mutableListOf<JsonObject>(); var fail = true
        val snapshot = """{"generatedAt":"now","stale":false,"calendars":[{"id":"calendar-id","slug":"personal","name":"Personal","writable":true}],"events":[{"id":"event-id","allDay":false,"title":"Event","calendar":"personal","date":"2035-02-15","start":"12:00","end":"12:30","timezone":"America/Toronto","alarms":[{"id":"alarm-id","name":"Alarm","enabled":false,"scopeType":"event","scopeRefId":"event-id","scheduleMode":"absolute","triggerAt":"2035-02-15T11:45:00-05:00","timezone":"America/Toronto","alarmType":"silent","destination":null,"speak":false,"requiresAck":true}]}]}"""
        val transport = HttpTransport { r -> val body = request(r)
            when(body["operation"]!!.jsonPrimitive.content) {
                "capabilities" -> response("""{"calendar":true,"todos":true}""")
                "loadWindow", "syncWindow" -> response(snapshot)
                else -> { requests += body; if(fail) throw java.io.IOException(); response("""{"ok":true}""") }
            }
        }
        val c = configured(transport); c.loadWindow("2035-02-15", "2035-02-15", "America/Toronto")
        val event = c.state.value.window!!.events.single(); val alarm = event.alarms.single()
        assertTrue(c.saveAlarm(event, alarm.input!!.copy(name = "Changed"), alarm) is Outcome.Failure)
        val restored = ScheduleController(context, secrets, transport)
        assertEquals(ScheduleMutationState.UNCERTAIN, restored.state.value.pending!!.state)
        assertEquals("alarm-id", restored.state.value.pending!!.payload["id"]!!.jsonPrimitive.content)
        assertTrue(restored.removeAlarm(event, alarm) is Outcome.Unsupported)
        fail = false; assertTrue(restored.retryPending() is Outcome.Success)
        assertEquals(requests[0], requests[1])
        assertTrue(restored.removeAlarm(event, alarm) is Outcome.Success)
        assertEquals("removeEventAlarm", requests.last()["operation"]!!.jsonPrimitive.content)
        assertEquals("event-id", requests.last()["payload"]!!.jsonObject["eventId"]!!.jsonPrimitive.content)
        assertEquals("alarm-id", requests.last()["payload"]!!.jsonObject["alarmId"]!!.jsonPrimitive.content)
    }
    @Test fun addingReminderRefusesChangedEventAndFalseSuccessRemainsUncertain() = runBlocking {
        var title = "Original"; var alarmWrites = 0
        val c = configured(HttpTransport { r -> when(request(r)["operation"]!!.jsonPrimitive.content) {
            "capabilities" -> response("""{"calendar":true,"todos":true}""")
            "loadWindow", "syncWindow" -> response("""{"generatedAt":"now","stale":false,"calendars":[{"id":"cal","slug":"work","name":"Work","writable":true}],"events":[{"id":"event","title":"$title","calendar":"work","date":"2035-02-15","allDay":false}]}""")
            else -> { alarmWrites++; response("""{"ok":false}""") }
        } })
        c.loadWindow("2035-02-15", "2035-02-15", "UTC")
        val event = c.state.value.window!!.events.single()
        val input = ScheduleAlarmInput("Reminder", "2035-02-15T12:00:00Z", "UTC", enabled = false)
        title = "Changed elsewhere"
        assertTrue(c.saveAlarm(event, input) is Outcome.Unsupported); assertEquals(0, alarmWrites)
        assertTrue(c.saveAlarm(c.state.value.window!!.events.single(), input) is Outcome.Unsupported)
        assertEquals(1, alarmWrites); assertEquals(ScheduleMutationState.UNCERTAIN, c.state.value.pending!!.state)
    }
}
