package com.pocketbotwin.core.testing

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class DemoEnvironmentTest {
    @Test fun `demo has explicit isolated identity and deterministic sources`() {
        val a = DemoEnvironment(); val b = DemoEnvironment()
        assertEquals("DEMO", a.label)
        assertTrue(a.storageNamespace.contains("demo"))
        assertEquals(a.clock.nowEpochMillis(), b.clock.nowEpochMillis())
        assertEquals(a.ids.next(), b.ids.next())
    }
    @Test fun `fake note repository protects revisions and scopes one shot failure`() = runTest {
        val clock = FakeClock()
        val notes = FakeNoteRepository(clock)
        val created = notes.save(Note(RecordId("note"), "Title"), 0) as WriteResult.Saved
        assertEquals(1L, created.value.revision)
        assertTrue(notes.save(created.value.copy(body = "stale"), 0) is WriteResult.Conflict)
        assertTrue(notes.delete(created.value.id, 0) is WriteResult.Rejected)
        notes.failures.enqueue(AppError("notes", "save", "STORAGE_FULL", "Could not save. Your text is still here."))
        assertTrue(notes.save(created.value.copy(body = "retry"), 1) is WriteResult.Failed)
        assertTrue(notes.save(created.value.copy(body = "retry"), 1) is WriteResult.Saved)
        assertEquals("retry", notes.get(created.value.id)?.body)
    }
    @Test fun `disconnection and reconciliation never cause fake resubmission`() = runTest {
        val gateway = DemoAiGateway(FakeClock(), DemoRunScript.DISCONNECTED)
        val request = RequestId("request")
        val pending = RunRecord(request, ConversationId("conversation"), ConnectionId("demo"), "key", "digest", state = RunState.SUBMITTING, submissionAttempted = true)
        val turn = SubmitTurn(request, pending.conversationId, pending.originConnectionId, "Hello")
        val accepted = (gateway.submit(turn, pending) as Outcome.Success).value
        gateway.observe(accepted).toList()
        val restored = (gateway.reconcile(accepted) as Outcome.Success).value
        assertEquals(RunState.RECONNECTING, restored.state)
        assertTrue(restored.partialText.isNotBlank())
        gateway.reconcile(restored)
        assertEquals(1, gateway.submissionCount)
    }
    @Test fun `sync mutation requires exactly payload or tombstone`() {
        val ref = RecordRef(RecordKind.NOTE, RecordId("note"))
        val mutation = Mutation(destinationId = ConnectionId("sync"), collection = SyncCollection.NOTES, record = ref, operationId = ActionId("operation"), baseRevision = 0, deviceId = DeviceId("device"), localSequence = 1)
        assertFalse(mutation.isValid())
        assertTrue(mutation.copy(tombstone = Tombstone(ref, 1, mutation.operationId, 10)).isValid())
        assertFalse(mutation.copy(tombstone = Tombstone(ref, 1, ActionId("wrong"), 10)).isValid())
    }
}
