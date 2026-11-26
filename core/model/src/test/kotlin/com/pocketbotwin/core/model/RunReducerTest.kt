package com.pocketbotwin.core.model

import org.junit.Assert.*
import org.junit.Test

class RunReducerTest {
    private val request = RequestId("request")
    private val connection = ConnectionId("connection")
    private val run = RunRecord(request, ConversationId("conversation"), connection, "stable-key", "immutable-digest")
    private fun context(sequence: Long? = null, eventId: String? = null) = EventContext(request, connection, sequence = sequence, eventId = eventId, observedAtEpochMillis = 100)
    @Test fun `only explicit first send can begin submission`() {
        val pending = RunReducer.beginSubmission(run, 1)
        assertTrue(pending.submissionAttempted)
        assertEquals(RunState.SUBMITTING, pending.state)
        assertThrows(IllegalArgumentException::class.java) { RunReducer.beginSubmission(pending, 2) }
        assertEquals(RecoveryAction.NONE, RunReducer.recovery(run))
    }
    @Test fun `lost acknowledgement is unknown and recovery never submits`() {
        val pending = RunReducer.beginSubmission(run, 1)
        val lost = RunReducer.apply(pending, RunEvent.Disconnected(context()))
        assertEquals(RunState.UNKNOWN_OUTCOME, lost.state)
        assertEquals(RecoveryAction.RECONCILE_SESSION, RunReducer.recovery(lost))
        assertEquals(run.idempotencyKey, lost.idempotencyKey)
        assertEquals(run.payloadDigest, lost.payloadDigest)
    }
    @Test fun `duplicate reordered and foreign events are ignored`() {
        val accepted = RunReducer.apply(run, RunEvent.Accepted(context(0, "accepted"), RunId("remote")))
        val streamed = RunReducer.apply(accepted, RunEvent.TextDelta(context(1, "delta-1"), "hello"))
        assertEquals(streamed, RunReducer.apply(streamed, RunEvent.TextDelta(context(1, "delta-1"), "hello")))
        assertEquals(streamed, RunReducer.apply(streamed, RunEvent.TextDelta(context(0), "old")))
        assertEquals(streamed, RunReducer.apply(streamed, RunEvent.TextDelta(context(2).copy(connectionId = ConnectionId("other")), "bad")))
        assertEquals(streamed, RunReducer.apply(streamed, RunEvent.TextDelta(context(2).copy(requestId = RequestId("other")), "bad")))
        assertEquals(streamed, RunReducer.apply(streamed, RunEvent.TextDelta(context(2).copy(runId = RunId("other")), "bad")))
    }
    @Test fun `sequence gap preserves text and requires authoritative reconcile`() {
        val accepted = RunReducer.apply(run, RunEvent.Accepted(context(0), RunId("remote")))
        val gap = RunReducer.apply(accepted, RunEvent.TextDelta(context(2), "missing prefix"))
        assertEquals("", gap.partialText)
        assertTrue(gap.needsReconciliation)
        val final = RunReducer.apply(gap, RunEvent.Completed(context(4), "complete snapshot"))
        assertEquals("complete snapshot", final.partialText)
        assertEquals(RunState.COMPLETED, final.state)
    }
    @Test fun `late accepted or stream events never regress a terminal state`() {
        val complete = RunReducer.apply(run, RunEvent.Completed(context(4), "final"))
        assertEquals(complete, RunReducer.apply(complete, RunEvent.Accepted(context(5), RunId("remote"))))
        assertEquals(complete, RunReducer.apply(complete, RunEvent.TextDelta(context(6), "late")))
        assertEquals(RecoveryAction.NONE, RunReducer.recovery(complete))
        assertEquals(complete, RunReducer.requestStop(complete, 200))
    }
    @Test fun `completion marker cannot repair a missing delta without final text`() {
        val accepted = RunReducer.apply(run, RunEvent.Accepted(context(0), RunId("remote")))
        val incomplete = RunReducer.apply(accepted, RunEvent.Completed(context(2)))
        assertEquals(RunState.ACCEPTED, incomplete.state)
        assertEquals(0L, incomplete.lastSequence)
        assertTrue(incomplete.needsReconciliation)
        val repaired = RunReducer.apply(incomplete, RunEvent.Completed(context(2), "Complete answer"))
        assertEquals(RunState.COMPLETED, repaired.state)
        assertEquals("Complete answer", repaired.partialText)
        assertFalse(repaired.needsReconciliation)
    }
    @Test fun `completion marker retains outstanding reconciliation even without a sequence gap`() {
        val uncertain = run.copy(state = RunState.RECONNECTING, partialText = "Partial", needsReconciliation = true)
        assertEquals(uncertain, RunReducer.apply(uncertain, RunEvent.Completed(context())))
    }
    @Test fun `contiguous completion marker can finish a fully observed stream`() {
        val accepted = RunReducer.apply(run, RunEvent.Accepted(context(0), RunId("remote")))
        val streamed = RunReducer.apply(accepted, RunEvent.TextDelta(context(1), "Complete answer"))
        val completed = RunReducer.apply(streamed, RunEvent.Completed(context(2)))
        assertEquals(RunState.COMPLETED, completed.state)
        assertEquals("Complete answer", completed.partialText)
        assertFalse(completed.needsReconciliation)
    }
    @Test fun `stop remains pending through socket closure and token callbacks`() {
        val accepted = RunReducer.apply(run, RunEvent.Accepted(context(0), RunId("remote")))
        val stop = RunReducer.requestStop(accepted, 101)
        assertEquals(RunState.STOP_REQUESTED, RunReducer.apply(stop, RunEvent.Disconnected(context(1))).state)
        assertEquals(RunState.STOP_REQUESTED, RunReducer.apply(stop, RunEvent.TextDelta(context(1), "in flight")).state)
        assertEquals(RunState.STOPPED, RunReducer.apply(stop, RunEvent.Stopped(context(1))).state)
    }
    @Test fun `partial text survives disconnected known run`() {
        val accepted = RunReducer.apply(run, RunEvent.Accepted(context(0), RunId("remote")))
        val partial = RunReducer.apply(accepted, RunEvent.TextDelta(context(1), "partial"))
        val lost = RunReducer.apply(partial, RunEvent.Disconnected(context(2)))
        assertEquals("partial", lost.partialText)
        assertEquals(RunState.RECONNECTING, lost.state)
        assertEquals(RecoveryAction.RECONCILE_RUN, RunReducer.recovery(lost))
    }
    @Test fun `oversized delta is never appended`() {
        val large = RunReducer.apply(run, RunEvent.TextDelta(context(), "x".repeat(ContractLimits.MAX_MESSAGE_CHARACTERS + 1)))
        assertEquals("", large.partialText)
        assertTrue(large.needsReconciliation)
    }
    @Test fun `historic tool progress is display only`() {
        val projected = RunReducer.apply(run, RunEvent.ToolProgress(context(1), "delete everything"))
        assertEquals(run.state, projected.state)
        assertEquals(run.partialText, projected.partialText)
        assertEquals(run.submissionAttempted, projected.submissionAttempted)
    }
    @Test fun `approval is bound to digest identity expiry and connection`() {
        val approval = ApprovalRequest(ActionId("a"), request, connection, "Read", "Context", "https://example.test", "Note", 200, "digest")
        val decision = ApprovalDecision(approval.actionId, ApprovalChoice.APPROVE_ONCE, "digest", 100)
        assertTrue(ApprovalValidator.canResolve(approval, decision, 101))
        assertFalse(ApprovalValidator.canResolve(approval, decision, 200))
        assertFalse(ApprovalValidator.canResolve(approval, decision.copy(immutableDigest = "changed"), 101))
        assertFalse(ApprovalValidator.canResolve(approval, decision.copy(actionId = ActionId("other")), 101))
        assertEquals(run, RunReducer.apply(run, RunEvent.ApprovalRequired(context(), approval.copy(connectionId = ConnectionId("other")))))
    }
}
