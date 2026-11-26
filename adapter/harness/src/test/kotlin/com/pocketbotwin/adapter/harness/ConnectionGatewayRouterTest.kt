package com.pocketbotwin.adapter.harness

import com.pocketbotwin.core.contracts.AiGateway
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ConnectionGatewayRouterTest {
    private val connection = ConnectionId("origin")
    private val run = RunRecord(RequestId("request"), ConversationId("conversation"), connection, "key", "digest", RunState.ACCEPTED, RunId("remote"))
    private class Gateway : AiGateway {
        var submits = 0; var reads = 0
        override suspend fun probe(profile: ConnectionProfile): Outcome<CapabilitySnapshot> = Outcome.Unsupported("Unavailable")
        override suspend fun submit(turn: SubmitTurn, pending: RunRecord): Outcome<RunRecord> { submits++; return Outcome.Failure(AppError("test", "submit", "OFFLINE", "offline")) }
        override fun observe(run: RunRecord): Flow<RunEvent> { reads++; return emptyFlow() }
        override suspend fun reconcile(run: RunRecord): Outcome<RunRecord> { reads++; return Outcome.Success(run) }
        override suspend fun requestStop(run: RunRecord): Outcome<Unit> = Outcome.Unsupported("No cancel")
        override suspend fun resolveApproval(run: RunRecord, decision: ApprovalDecision): Outcome<Unit> = Outcome.Unsupported("No approvals")
    }
    @Test fun usesOriginOnlyAndDoesNotFallbackOrResubmitOnObservation() = runTest {
        val origin = Gateway(); val unrelated = Gateway()
        val router = ConnectionGatewayRouter { if (it == connection) origin else unrelated }
        assertTrue(router.submit(SubmitTurn(run.requestId, run.conversationId, connection, "Hello"), run) is Outcome.Failure)
        router.observe(run).toList(); router.reconcile(run)
        assertEquals(1, origin.submits); assertEquals(2, origin.reads); assertEquals(0, unrelated.submits)
        assertTrue(router.submit(SubmitTurn(run.requestId, run.conversationId, ConnectionId("wrong"), "Hello"), run) is Outcome.Unsupported)
        assertEquals(0, unrelated.submits)
    }
    @Test fun missingOriginalConnectionNeverChoosesAnother() = runTest {
        val router = ConnectionGatewayRouter { null }
        assertTrue(router.reconcile(run) is Outcome.Unsupported)
        assertTrue(router.requestStop(run) is Outcome.Unsupported)
        assertTrue(router.observe(run).toList().isEmpty())
    }
    @Test fun duplicateReorderedAndLateEventsCannotReplayOrRegress() {
        val context = EventContext(run.requestId, connection, runId = run.remoteRunId)
        val first = RunReducer.apply(run, RunEvent.TextDelta(context.copy(eventId = "one", sequence = 1), "One"))
        assertEquals(first, RunReducer.apply(first, RunEvent.TextDelta(context.copy(eventId = "one", sequence = 1), "One")))
        val gap = RunReducer.apply(first, RunEvent.TextDelta(context.copy(eventId = "three", sequence = 3), "Missing second"))
        assertEquals("One", gap.partialText); assertTrue(gap.needsReconciliation)
        val terminal = RunReducer.apply(gap, RunEvent.Completed(context.copy(eventId = "final", sequence = 4), "Authoritative answer"))
        assertEquals(RunState.COMPLETED, terminal.state)
        assertEquals(terminal, RunReducer.apply(terminal, RunEvent.ToolProgress(context.copy(sequence = 5), "Do not execute this")))
        assertEquals(terminal, RunReducer.apply(terminal, RunEvent.TextDelta(context.copy(sequence = 2), "late")))
    }
}
