package com.pocketbotwin.app

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import com.pocketbotwin.feature.calendar.ui.SharedCalendarScreen
import com.pocketbotwin.feature.lists.ui.SharedTodosScreen
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class ScheduleJourneyTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val directory = File(app.cacheDir, "schedule-ui-${UUID.randomUUID()}").apply { mkdirs() }
    private val context = object : ContextWrapper(app) { override fun getFilesDir() = directory }
    private val secrets = object : SecretStore {
        override suspend fun read(binding: CredentialBinding) = Outcome.Success(SecretMaterial("synthetic-key".toByteArray()))
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Success(Unit)
        override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
    }
    private fun response(text: String, status: Int = 200) = HttpResponse(status, emptyMap(), text.toByteArray())
    private fun ready(label: String) = rule.waitUntil(20_000) { rule.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    @Test fun taskConflictRetainsEditorAndOriginalDayRevision() {
        val writes = CopyOnWriteArrayList<JsonObject>()
        val controller = ScheduleController(context, secrets, HttpTransport { request ->
            val body = Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject
            when(body["operation"]!!.jsonPrimitive.content) {
                "capabilities" -> response("""{"result":{"calendar":true,"todos":true}}""")
                "getTodos" -> response("""{"result":{"date":"2026-10-14","revision":4,"items":[{"id":"original-task","text":"Original task","completed":false}]}}""")
                else -> { writes += body; response("""{"error":{"code":"conflict"}}""", 409) }
            }
        })
        runBlocking { controller.configure("https://example.test", "key", ""); controller.loadDay("2026-10-14") }
        rule.runOnUiThread { rule.activity.setContent { MaterialTheme { SharedTodosScreen(controller) } } }
        ready("Original task"); rule.onNodeWithText("Edit").performClick()
        rule.onNode(hasSetTextAction() and hasText("Task text")).performTextReplacement("Keep my changed task")
        rule.onNodeWithText("Save task").performClick()
        rule.waitUntil(20_000) { writes.size == 1 && !controller.state.value.busy }
        rule.onNodeWithText("Edit shared task").assertExists()
        rule.onNode(hasSetTextAction() and hasText("Keep my changed task")).assertExists()
        assertEquals(4L, writes.single()["payload"]!!.jsonObject["baseRevision"]!!.jsonPrimitive.long)
        assertEquals("original-task", writes.single()["payload"]!!.jsonObject["itemId"]!!.jsonPrimitive.content)
    }
    @Test fun eventEditorUsesCalendarIdentityAndPreservesCancelledEdits() {
        val writes = CopyOnWriteArrayList<JsonObject>()
        val controller = ScheduleController(context, secrets, HttpTransport { request ->
            val body = Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject
            when(body["operation"]!!.jsonPrimitive.content) {
                "capabilities" -> response("""{"result":{"calendar":true,"todos":true}}""")
                "loadWindow" -> response("""{"result":{"generatedAt":"now","stale":false,"calendars":[{"id":"stable-calendar-id","slug":"work","name":"Work calendar","writable":true}],"events":[]}}""")
                else -> { writes += body; response("""{"result":{"id":"new-event"}}""") }
            }
        })
        runBlocking { controller.configure("https://example.test", "key", ""); controller.loadWindow("2026-10-14", "2026-10-20", "UTC") }
        rule.runOnUiThread { rule.activity.setContent { MaterialTheme { SharedCalendarScreen(controller) } } }
        ready("New event"); rule.onNodeWithText("New event").performClick()
        rule.onNode(hasSetTextAction() and hasText("Event title")).performScrollTo().performTextReplacement("Synthetic appointment")
        rule.onNodeWithText("Cancel").performScrollTo().performClick()
        rule.onNodeWithText("Keep editing").performClick()
        rule.onNode(hasSetTextAction() and hasText("Synthetic appointment")).assertExists()
        rule.onNodeWithText("Save shared event").performScrollTo().performClick()
        rule.waitUntil(20_000) { writes.size == 1 && !controller.state.value.busy }
        assertEquals("createEvent", writes.single()["operation"]!!.jsonPrimitive.content)
        assertEquals("stable-calendar-id", writes.single()["payload"]!!.jsonObject["calendarId"]!!.jsonPrimitive.content)
        rule.waitUntil(20_000) { rule.onAllNodesWithText("New shared event").fetchSemanticsNodes().isEmpty() }
    }
    @Test fun reminderEditorRetainsDraftAndSettingsAfterConflictAndCancelledDiscard() {
        val writes = CopyOnWriteArrayList<JsonObject>()
        val controller = ScheduleController(context, secrets, HttpTransport { request ->
            val body = Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject
            when(body["operation"]!!.jsonPrimitive.content) {
                "capabilities" -> response("""{"result":{"calendar":true,"todos":true}}""")
                "loadWindow", "syncWindow" -> response("""{"result":{"generatedAt":"now","stale":false,"calendars":[{"id":"cal","slug":"work","name":"Work","writable":true}],"events":[{"id":"event","title":"Synthetic event","calendar":"work","date":"2035-02-15","allDay":false,"alarms":[{"id":"alarm","name":"Original reminder","enabled":false,"scopeType":"event","scopeRefId":"event","scheduleMode":"absolute","triggerAt":"2035-02-15T11:45:00-05:00","timezone":"America/Toronto","alarmType":"chat","destination":"preserve-destination","speak":true,"requiresAck":true}]}]}}""")
                else -> { writes += body; response("""{"error":{"code":"conflict"}}""", 409) }
            }
        })
        runBlocking { controller.configure("https://example.test", "key", ""); controller.loadWindow("2035-02-15", "2035-02-15", "America/Toronto") }
        rule.runOnUiThread { rule.activity.setContent { MaterialTheme { SharedCalendarScreen(controller) } } }
        ready("Reminders"); rule.onNodeWithText("Reminders").performClick()
        rule.onNodeWithText("Edit reminder").performScrollTo().performClick()
        rule.onNode(hasSetTextAction() and hasText("Reminder name")).performTextReplacement("Keep my reminder draft")
        rule.onNodeWithText("Cancel reminder edit").performScrollTo().performClick()
        rule.onNodeWithText("Keep editing reminder").performClick()
        rule.onNodeWithText("Save reminder").performScrollTo().performClick()
        rule.waitUntil(20_000) { writes.size == 1 && !controller.state.value.busy }
        rule.onNodeWithText("Edit event reminder").assertExists()
        rule.onNode(hasSetTextAction() and hasText("Keep my reminder draft")).assertExists()
        val payload = writes.single()["payload"]!!.jsonObject
        assertEquals("updateEventAlarm", writes.single()["operation"]!!.jsonPrimitive.content)
        assertEquals("alarm", payload["id"]!!.jsonPrimitive.content)
        val input = payload["input"]!!.jsonObject
        assertEquals("preserve-destination", input["destination"]!!.jsonPrimitive.content)
        assertTrue(input["speak"]!!.jsonPrimitive.boolean); assertTrue(input["requiresAck"]!!.jsonPrimitive.boolean)
        assertFalse(input["enabled"]!!.jsonPrimitive.boolean)
    }
}
