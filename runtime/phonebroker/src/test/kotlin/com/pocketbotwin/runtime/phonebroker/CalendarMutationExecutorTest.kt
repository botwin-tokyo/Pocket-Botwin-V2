package com.pocketbotwin.runtime.phonebroker

import com.pocketbotwin.core.contracts.CalendarRepository
import com.pocketbotwin.core.model.*
import java.nio.file.Files
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CalendarMutationExecutorTest {
    private var event = CalendarEvent(RecordId("event-a"), "Event", EventSchedule.Timed(100_000, 200_000, "America/Toronto"), revision = 1)
    private var saves = 0
    private val repository = object : CalendarRepository {
        override fun observeEvents() = flowOf(listOf(event))
        override suspend fun get(id: RecordId) = event.takeIf { it.id == id }
        override suspend fun save(event: CalendarEvent, expectedRevision: Long): WriteResult<CalendarEvent> {
            if (expectedRevision != this@CalendarMutationExecutorTest.event.revision) return WriteResult.Conflict(this@CalendarMutationExecutorTest.event)
            saves++; this@CalendarMutationExecutorTest.event = event.copy(revision = expectedRevision + 1); return WriteResult.Saved(this@CalendarMutationExecutorTest.event)
        }
        override suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit> = error("Not used")
    }
    @Test fun stagedScheduleAndReminderChangeUsesExactRevisionedRepository() = runTest {
        val dir = Files.createTempDirectory("calendar-plan-test").toFile()
        try {
            val plans = FileCalendarMutationPlanStore(dir)
            val plan = CalendarMutationPlan(ActionId("change-a"), PhoneOperation.UPDATE_RECORD, event.id, event,
                event.copy(schedule = EventSchedule.AllDay("2026-11-01", "2026-11-02"), reminderMinutesBefore = 30))
            assertTrue(plans.stage(plan)); assertFalse(plans.stage(plan.copy(after = plan.after!!.copy(title = "changed"))))
            val expected = CalendarMutationExecutor.previewFor(plan)
            assertEquals(setOf("schedule", "reminderMinutesBefore"), expected.changes.map { it.field }.toSet())
            val proposal = PhoneRequestDigest.bind(ToolProposal(actionId = plan.actionId, requestId = RequestId("request"), connectionId = ConnectionId("connection"), principal = RemotePrincipal(NodeId("node"), "profile", "session"),
                operation = PhoneOperation.UPDATE_RECORD, scope = ActionScope(listOf(RecordRef(RecordKind.CALENDAR_EVENT, event.id)), expected.changes.map { it.field }.toSet(), 10_000),
                purpose = "Reviewed calendar change", destination = EndpointIdentity("https://phone.example"), expiresAtEpochMillis = 50_000, immutableDigest = "pending", expectedRevision = event.revision), expected)
            val executor = CalendarMutationExecutor(PhoneOperation.UPDATE_RECORD, repository, FileCalendarMutationPlanStore(dir))
            assertEquals(expected, (executor.preview(proposal) as Outcome.Success).value)
            assertTrue(executor.execute(proposal, expected) is Outcome.Success); assertEquals(1, saves)
            assertTrue(executor.execute(proposal, expected) is Outcome.Failure); assertEquals(1, saves)
        } finally { dir.deleteRecursively() }
    }
}
