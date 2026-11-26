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

/** Opt-in only: disabled/silent future reminders on our own synthetic event. */
@RunWith(AndroidJUnit4::class)
class ScheduleReminderLiveAcceptanceTest {
    private val date = "2035-02-16"
    private val zone = "America/Toronto"
    private fun ok(result: Outcome<Unit>, label: String) {
        if (result !is Outcome.Success) throw AssertionError("$label failed: " + when(result) {
            is Outcome.Failure -> result.error.code; is Outcome.Unsupported -> result.reason; else -> "unknown"
        })
    }
    @Test fun syntheticReminderCreateAndEdit() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("reminderLive") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val fixture = File(app.filesDir, "schedule-private.json")
        val config = try { Json.parseToJsonElement(fixture.readText()).jsonObject } finally { fixture.delete() }
        val service = app.root.schedule
        ok(service.configure(config["origin"]!!.jsonPrimitive.content, config["key"]!!.jsonPrimitive.content, ""), "Shared reminder key")
        val seed = File(app.filesDir, "reminder-acceptance-id.txt")
        val token = if (seed.exists()) seed.readText() else UUID.randomUUID().toString().also { seed.writeText(it) }
        val label = "PocketBotwin synthetic reminder $token"
        suspend fun refresh() { ok(service.loadWindow(date, date, zone, true), "Refresh synthetic reminder window") }
        refresh()
        var event = service.state.value.window!!.events.firstOrNull { it.title == label }
        if (event == null) {
            val calendar = service.state.value.window!!.calendars.first { it.writable }
            ok(service.saveEvent(ScheduleEventInput(calendar.id, label, date, zone, eventTime = "12:00", endTime = "12:30")), "Create reminder test event")
            refresh(); event = service.state.value.window!!.events.single { it.title == label }
        }
        assertTrue("Unexpected attached alarm; no mutations allowed", event.alarms.all { it.name.startsWith(label) })
        val input = ScheduleAlarmInput(label, "${date}T11:45:00-05:00", zone, enabled = false, alarmType = "silent")
        if (event.alarms.isEmpty()) {
            ok(service.saveAlarm(event, input), "Add disabled future reminder")
            refresh(); event = service.state.value.window!!.events.single { it.title == label }
        }
        val alarm = event.alarms.single()
        assertNotNull("Reminder projection must be editable", alarm.input)
        assertFalse(alarm.input!!.enabled)
        val edited = alarm.input!!.copy(name = "$label edited", triggerAt = "${date}T11:40:00-05:00", enabled = false, requiresAck = true)
        ok(service.saveAlarm(event, edited, alarm), "Edit reminder settings")
        refresh(); event = service.state.value.window!!.events.single { it.title == label }
        assertEquals(edited, event.alarms.single().input)
        assertEquals(alarm.id, event.alarms.single().id)
        // Persist identities for the separate process before cleanup. The reminder stays disabled.
        File(app.filesDir, "reminder-acceptance-target.json").writeText(buildJsonObject {
            put("eventId", event.id); put("alarmId", alarm.id); put("label", label)
        }.toString())
        File(app.filesDir, "reminder-acceptance-result.json").writeText("""{"shared_key":"passed","reminder_add_edit_disabled":"passed"}""")
        Unit
    }
    @Test fun restartRetainsReminderAndCleansUp() = runBlocking {
        Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("reminderRestore") == "true")
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        assertFalse(File(app.filesDir, "schedule-private.json").exists())
        val target = Json.parseToJsonElement(File(app.filesDir, "reminder-acceptance-target.json").readText()).jsonObject
        val eventId = target["eventId"]!!.jsonPrimitive.content
        val alarmId = target["alarmId"]!!.jsonPrimitive.content
        val label = target["label"]!!.jsonPrimitive.content
        val service = app.root.schedule
        assertTrue(service.state.value.configured)
        val cached = service.state.value.window!!.events.single { it.id == eventId }
        assertEquals(alarmId, cached.alarms.single().id)
        assertFalse(cached.alarms.single().input!!.enabled)
        assertTrue(cached.alarms.single().input!!.requiresAck)
        ok(service.loadWindow(date, date, zone, true), "Restart reminder refresh")
        var event = service.state.value.window!!.events.single { it.id == eventId }
        assertEquals(label, event.title)
        val alarm = event.alarms.single { it.id == alarmId }
        assertTrue(alarm.name.startsWith(label)); assertFalse(alarm.input!!.enabled)
        ok(service.removeAlarm(event, alarm), "Remove synthetic reminder")
        ok(service.loadWindow(date, date, zone, true), "Verify reminder removal")
        event = service.state.value.window!!.events.single { it.id == eventId }
        assertTrue(event.alarms.isEmpty())
        ok(service.deleteEvent(event), "Delete reminder test event")
        ok(service.loadWindow(date, date, zone, true), "Verify reminder event cleanup")
        assertFalse(service.state.value.window!!.events.any { it.id == eventId })
        val today = java.time.LocalDate.now(java.time.ZoneId.of(zone))
        ok(service.loadWindow(today.toString(), today.plusDays(6).toString(), zone), "Restore current calendar view")
        File(app.filesDir, "reminder-acceptance-result.json").writeText("""{"shared_key":"passed","reminder_add_edit_disabled":"passed","restart_cache_keystore":"passed","reminder_remove":"passed","synthetic_cleanup":"passed"}""")
        Unit
    }
}
