package com.pocketbotwin.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Manual opt-in; mutates only labeled synthetic records, using the production controller. */
@RunWith(AndroidJUnit4::class)
class ScheduleLiveAcceptanceTest {
    private fun ok(result: Outcome<Unit>, label: String) {
        if(result !is Outcome.Success) throw AssertionError("$label failed: " + when(result) { is Outcome.Failure -> result.error.code; is Outcome.Unsupported -> result.reason; else -> "unknown" })
    }
    @Test fun syntheticCalendarAndTodoLifecycle() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("scheduleLive") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val root = app.root
        val fixture = File(app.filesDir, "schedule-private.json")
        val config = try { Json.parseToJsonElement(fixture.readText()).jsonObject } finally { fixture.delete() }
        val service = root.schedule
        ok(service.configure(config["origin"]!!.jsonPrimitive.content, config["key"]!!.jsonPrimitive.content, ""), "Shared-key configuration")
        root.settings.finishOnboarding()
        // Restore companion configuration after local connected tests reinstall the development app.
        val companion = ConnectionProfile(ConnectionId("companion-live-acceptance"), "Agent companion", ConnectionMode.COMPANION,
            EndpointPolicy.validate(config["companionOrigin"]!!.jsonPrimitive.content).valueOrNull()!!, ModelConfig("agent-companion-v1"))
        val old = root.settings.get(companion.id)
        val cp = old ?: companion
        val key = config["companionKey"]!!.jsonPrimitive.content
        assertTrue(root.connections.test(cp, key) is Outcome.Success)
        ok(root.connections.save(cp, key), "Companion profile restore")
        val identity = File(app.filesDir, "schedule-acceptance-id.txt")
        val token = if(identity.exists()) identity.readText() else UUID.randomUUID().toString().also { identity.writeText(it) }
        val title = "PocketBotwin synthetic acceptance $token"
        val date = "2035-01-15"
        ok(service.loadDay(date), "Read synthetic day")
        assertTrue("Chosen test day contains unrelated tasks; no writes allowed", service.state.value.day!!.items.all { it.text.startsWith(title) })
        // The seed is durable before any write; exact labels recover identities without recreating records.
        var day = service.state.value.day!!
        if(day.items.none { it.text == "$title A" }) ok(service.addTodo(day, "$title A"), "Create task A")
        day = service.state.value.day!!
        if(day.items.none { it.text == "$title B" }) ok(service.addTodo(day, "$title B"), "Create task B")
        day = service.state.value.day!!
        val first = day.items.first { it.text == "$title A" }
        ok(service.updateTodo(day, first, first.text, true), "Complete task")
        day = service.state.value.day!!; assertTrue(day.items.first { it.id == first.id }.completed)
        ok(service.reorder(day, day.items.map { it.id }.reversed()), "Reorder tasks")
        assertEquals(day.items.map { it.id }.reversed(), service.state.value.day!!.items.map { it.id })
        for (id in service.state.value.day!!.items.map { it.id }) {
            day = service.state.value.day!!
            ok(service.deleteTodo(day, day.items.single { it.id == id }), "Delete synthetic task")
        }
        assertTrue(service.state.value.day!!.items.isEmpty())
        ok(service.loadWindow(date, date, "America/Toronto", true), "Refresh calendar")
        var window = service.state.value.window!!
        val calendar = window.calendars.firstOrNull { it.writable } ?: throw AssertionError("No writable calendar")
        val existing = window.events.firstOrNull { it.title.startsWith(title) }
        if(existing == null) ok(service.saveEvent(ScheduleEventInput(calendar.id, title, date, "America/Toronto", eventTime = "12:00", endTime = "12:30")), "Create synthetic event")
        ok(service.loadWindow(date, date, "America/Toronto", true), "Verify event creation")
        window = service.state.value.window!!
        val event = window.events.single { it.title.startsWith(title) }
        ok(service.saveEvent(ScheduleEventInput(event.calendarId, "$title edited", event.date, event.timezone, event.allDay, event.start, event.end, event.endDate, event.location, "Synthetic acceptance only", event.eventType, event.status, event.tags), event), "Edit synthetic event")
        ok(service.loadWindow(date, date, "America/Toronto", true), "Verify event edit")
        val edited = service.state.value.window!!.events.single { it.id == event.id }
        assertEquals("$title edited", edited.title)
        ok(service.deleteEvent(edited), "Delete synthetic event")
        ok(service.loadWindow(date, date, "America/Toronto", true), "Verify event cleanup")
        assertFalse(service.state.value.window!!.events.any { it.id == event.id })
        // Leave useful current views on the emulator, not the synthetic test date.
        val today = java.time.LocalDate.now(java.time.ZoneId.of("America/Toronto"))
        ok(service.loadDay(today.toString()), "Current shared tasks")
        ok(service.loadWindow(today.toString(), today.plusDays(6).toString(), "America/Toronto"), "Current calendar")
        File(app.filesDir, "schedule-acceptance-result.json").writeText("""{"shared_key":"passed","todo_create_complete_reorder_delete":"passed","calendar_create_edit_delete":"passed","synthetic_cleanup":"passed"}""")
        Unit
    }
    @Test fun restartUsesKeystoreAndRetainedCache() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("scheduleRestore") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        assertFalse(File(app.filesDir, "schedule-private.json").exists())
        val service = app.root.schedule
        assertTrue(service.state.value.configured)
        val window = service.state.value.window ?: throw AssertionError("Missing persisted calendar cache")
        val day = service.state.value.day ?: throw AssertionError("Missing persisted task cache")
        ok(service.loadDay(day.date), "Restart task read")
        ok(service.loadWindow(window.start, window.end, window.timezone), "Restart calendar read")
        assertEquals(ScheduleMutationState.SUCCEEDED, service.state.value.pending?.state)
        val file = File(app.filesDir, "schedule-acceptance-result.json")
        file.writeText(JsonObject(Json.parseToJsonElement(file.readText()).jsonObject + ("process_restart" to JsonPrimitive("passed"))).toString())
        Unit
    }
}
