package com.pocketbotwin.core.platform

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class OwnReminderPlannerTest {
    private fun reminder() = OwnReminder(OwnNotice("r1", OwnNoticeKind.REMINDER, "Selected event", "Open Calendar", OwnNoticeRoute.CALENDAR_EVENT, "event-1"), 10_000, 50_000)
    @Test fun reminderIsInexactNeverBeforeRequestedTime() {
        assertEquals(ReminderPlan.Schedule(10_000, 600_000), OwnReminderPlanner.plan(reminder(), 1000, true))
        assertEquals(ReminderPlan.Schedule(21_000, 600_000), OwnReminderPlanner.plan(reminder(), 20_000, true))
    }
    @Test fun deniedPermissionDoesNotLoseSavedReminder() {
        assertEquals(ReminderPlan.PermissionRequired, OwnReminderPlanner.plan(reminder(), 1000, false))
        assertTrue(OwnReminderPlanner.plan(reminder(), 1000, true) is ReminderPlan.Schedule)
    }
    @Test fun completedCancelledAndExpiredNeverRescheduleOnBoot() {
        assertEquals(ReminderPlan.Finished, OwnReminderPlanner.plan(reminder().copy(deliveredAtEpochMillis = 15_000), 20_000, true))
        assertEquals(ReminderPlan.Finished, OwnReminderPlanner.plan(reminder().copy(cancelled = true), 20_000, true))
        assertEquals(ReminderPlan.Expired, OwnReminderPlanner.plan(reminder(), 50_000, true))
    }
    @Test fun timedEventConversionUsesExactEpochAndRejectsInvalidDurations() {
        val event = OwnReminderPlanner.forTimedEvent("id", "Event", 600_000, 5)
        assertEquals(300_000, event.dueAtEpochMillis); assertEquals("calendar:id", event.notice.id)
        try { OwnReminderPlanner.forTimedEvent("id", "Event", 600_000, -1); fail() } catch (_: IllegalArgumentException) { }
        assertFalse(OwnReminderPlanner.valid(OwnNotice("id", OwnNoticeKind.APPROVAL, "Review", "Body", OwnNoticeRoute.PHONE_APPROVAL)))
    }
    @Test fun durableRemindersReopenReplaceCancelAndBoundContent() {
        val dir = Files.createTempDirectory("reminder-test").toFile()
        try {
            val file = dir.resolve("reminders.json"); FileOwnReminderStore(file).put(reminder())
            val reopened = FileOwnReminderStore(file); assertEquals(listOf(reminder()), reopened.all())
            reopened.put(reminder().copy(cancelled = true)); assertEquals(1, reopened.all().size)
            assertTrue(reopened.get("r1")!!.cancelled)
            reopened.remove("r1"); assertTrue(reopened.all().isEmpty())
            try { reopened.put(reminder().copy(notice = reminder().notice.copy(body = "x".repeat(2001)))); fail() } catch (_: IllegalArgumentException) { }
        } finally { dir.deleteRecursively() }
    }
}
