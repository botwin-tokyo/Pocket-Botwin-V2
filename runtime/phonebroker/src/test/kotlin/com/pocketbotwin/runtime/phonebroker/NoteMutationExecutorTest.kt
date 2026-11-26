package com.pocketbotwin.runtime.phonebroker

import com.pocketbotwin.core.contracts.NoteRepository
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class NoteMutationExecutorTest {
    private class Notes : NoteRepository {
        var current: Note? = null
        var writes = 0
        override fun observeNotes() = flowOf(listOfNotNull(current))
        override suspend fun get(id: RecordId) = current?.takeIf { it.id == id }
        override suspend fun save(note: Note, expectedRevision: Long): WriteResult<Note> {
            if (current != null && expectedRevision != current!!.revision) return WriteResult.Conflict(current!!)
            writes++; current = note.copy(revision = expectedRevision + 1); return WriteResult.Saved(current!!)
        }
        override suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit> {
            if (current?.id != id || current?.revision != expectedRevision) return WriteResult.Missing
            writes++; current = null; return WriteResult.Saved(Unit)
        }
    }
    private class Plans(val plan: NoteMutationPlan) : NoteMutationPlanStore {
        override suspend fun get(actionId: ActionId) = plan.takeIf { it.actionId == actionId }
        override suspend fun stage(plan: NoteMutationPlan) = this.plan == plan
    }
    private fun proposal(plan: NoteMutationPlan): Pair<ToolProposal, PhoneActionPreview> {
        val preview = NoteMutationExecutor.previewFor(plan)
        val request = ToolProposal(actionId = plan.actionId, requestId = RequestId("r"), connectionId = ConnectionId("c"),
            principal = RemotePrincipal(NodeId("n"), "p", "s"), operation = plan.operation,
            scope = ActionScope(listOf(RecordRef(RecordKind.NOTE, plan.recordId)), preview.changes.map { it.field }.toSet(), 10_000),
            purpose = "Reviewed note change", destination = EndpointIdentity("https://example.com"), expiresAtEpochMillis = 10_000,
            immutableDigest = "pending", expectedRevision = preview.expectedRevision)
        return PhoneRequestDigest.bind(request, preview) to preview
    }
    @Test fun createUpdateDeleteUseTypedRepositoryAndActualRecordIds() = runTest {
        val notes = Notes(); val id = RecordId("note")
        val create = NoteMutationPlan(ActionId("create"), PhoneOperation.CREATE_RECORD, id, after = Note(id, "Review", "Document text"))
        var (request, preview) = proposal(create)
        val created = NoteMutationExecutor(PhoneOperation.CREATE_RECORD, notes, Plans(create)).execute(request, preview) as Outcome.Success
        assertEquals(listOf(RecordRef(RecordKind.NOTE, id)), created.value)
        val update = NoteMutationPlan(ActionId("update"), PhoneOperation.UPDATE_RECORD, id, notes.current, notes.current!!.copy(body = "Edited"))
        val updatePair = proposal(update); request = updatePair.first; preview = updatePair.second
        assertTrue(NoteMutationExecutor(PhoneOperation.UPDATE_RECORD, notes, Plans(update)).execute(request, preview) is Outcome.Success)
        assertEquals("Edited", notes.current?.body)
        val delete = NoteMutationPlan(ActionId("delete"), PhoneOperation.DELETE_RECORD, id, before = notes.current)
        val deletePair = proposal(delete)
        assertTrue(deletePair.second.changes.any { it.field == "revisionHistory" })
        assertTrue(NoteMutationExecutor(PhoneOperation.DELETE_RECORD, notes, Plans(delete)).execute(deletePair.first, deletePair.second) is Outcome.Success)
        assertNull(notes.current); assertEquals(3, notes.writes)
    }
    @Test fun staleUpdateAndWidenedFieldsNeverWrite() = runTest {
        val notes = Notes(); notes.current = Note(RecordId("n"), "Old", "body", revision = 2)
        val plan = NoteMutationPlan(ActionId("a"), PhoneOperation.UPDATE_RECORD, notes.current!!.id, notes.current, notes.current!!.copy(body = "new"))
        val (request, preview) = proposal(plan)
        val handler = NoteMutationExecutor(PhoneOperation.UPDATE_RECORD, notes, Plans(plan))
        assertTrue(handler.preview(request.copy(scope = request.scope.copy(fields = request.scope.fields + "title"))) is Outcome.Failure)
        notes.current = notes.current!!.copy(revision = 3)
        assertTrue(handler.execute(request, preview) is Outcome.Failure); assertEquals(0, notes.writes)
    }
}
