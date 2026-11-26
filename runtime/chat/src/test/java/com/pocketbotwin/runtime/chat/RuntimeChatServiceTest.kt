package com.pocketbotwin.runtime.chat

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class RuntimeChatServiceTest {
    private val conversation = ConversationId("conversation")
    private val connection = ConnectionId("origin")
    private fun turn() = SubmitTurn(RequestId("request"), conversation, connection, "Keep my question")
    private fun service(store: MemoryStore, gateway: FakeGateway) = RuntimeChatService(store, { if (it == connection) gateway else null }, object : Clock { override fun nowEpochMillis() = 1000L }, object : IdGenerator { var sequence = 0; override fun next() = "id-${sequence++}" })

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun observingReservationAndPendingPostNeverReconcilesAnInFlightSubmission() = runTest {
        val store=MemoryStore();val gateway=FakeGateway();val runtime=service(store,gateway)
        val reserved=CompletableDeferred<Unit>();val allowPost=CompletableDeferred<Unit>()
        val postStarted=CompletableDeferred<Unit>();val acknowledgement=CompletableDeferred<Unit>()
        store.afterReservation={reserved.complete(Unit);allowPost.await()}
        gateway.onSubmit={_,pending->postStarted.complete(Unit);acknowledgement.await();Outcome.Success(pending.copy(state=RunState.ACCEPTED,remoteRunId=RunId("remote")))}
        gateway.onReconcile={run->Outcome.Success(run.copy(state=RunState.UNKNOWN_OUTCOME,needsReconciliation=true))}
        var streams=0
        gateway.onObserve={run->streams++;flowOf(RunEvent.Completed(EventContext(run.requestId,run.originConnectionId,runId=run.remoteRunId,sequence=0,observedAtEpochMillis=1000),"Observed final"))}
        val send=async {runtime.submit(turn())}
        reserved.await()
        backgroundScope.launch {runtime.observe(turn().requestId).collect()}
        runCurrent()
        assertEquals(RunState.SUBMITTING,(runtime.reconcile(turn().requestId) as Outcome.Success).value.state)
        assertEquals(0,gateway.submits);assertEquals(0,gateway.reads)
        allowPost.complete(Unit);postStarted.await();runCurrent()
        assertEquals(RunState.SUBMITTING,(runtime.reconcile(turn().requestId) as Outcome.Success).value.state)
        assertEquals(1,gateway.submits);assertEquals(0,gateway.reads)
        acknowledgement.complete(Unit)
        assertEquals(RunState.ACCEPTED,(send.await() as Outcome.Success).value.state)
        // The original observer remains attached across acknowledgement; no UI reattach is needed.
        advanceTimeBy(250);runCurrent()
        assertEquals(1,streams);assertEquals(1,gateway.submits);assertEquals(0,gateway.reads)
        assertEquals(RunState.COMPLETED,store.run!!.state);assertEquals("Observed final",store.run!!.partialText)
        assertTrue(store.checkpoints.none {it.state in setOf(RunState.UNKNOWN_OUTCOME,RunState.FAILED)})
    }
    @Test fun cancellationClearsTheMarkerAndRestartRecoveryRemainsReadOnly() = runTest {
        val store=MemoryStore();val gateway=FakeGateway();val original=service(store,gateway)
        val reserved=CompletableDeferred<Unit>()
        store.afterReservation={reserved.complete(Unit);awaitCancellation()}
        val send=launch {original.submit(turn())}
        reserved.await();send.cancelAndJoin()
        gateway.onReconcile={run->Outcome.Success(run.copy(state=RunState.UNKNOWN_OUTCOME,needsReconciliation=true))}
        assertEquals(RunState.UNKNOWN_OUTCOME,(original.reconcile(turn().requestId) as Outcome.Success).value.state)
        val restarted=service(store,gateway)
        assertEquals(RunState.UNKNOWN_OUTCOME,(restarted.reconcile(turn().requestId) as Outcome.Success).value.state)
        assertEquals(0,gateway.submits);assertEquals(2,gateway.reads)
        assertEquals("Keep my question",store.messages.single().text)
    }

    @Test fun changedContentCannotReuseAnExistingRequestIdentity() = runTest {
        val store=MemoryStore();val gateway=FakeGateway();val runtime=service(store,gateway)
        runtime.submit(turn());assertTrue(runtime.submit(turn().copy(text="changed")) is Outcome.Failure)
        assertEquals(1,gateway.submits)
    }
    @Test fun sessionIsDurableBeforeRunPostAndCannotChangeOnSnapshot() = runTest {
        val store=MemoryStore();val gateway=FakeGateway()
        val mapping=SessionMapping(conversation,connection,NodeId("node"),"default","session")
        gateway.prepared=mapping
        gateway.onSubmit={_,pending->assertEquals(mapping,store.mapping);assertEquals(mapping,pending.sessionMapping);Outcome.Success(pending.copy(remoteRunId=RunId("remote"),state=RunState.ACCEPTED))}
        val runtime=service(store,gateway);runtime.submit(turn())
        assertTrue(runCatching { runtime.checkpoint(store.run!!.copy(sessionMapping=mapping.copy(nodeId=NodeId("wrong")))) }.isFailure)
        assertEquals(mapping,store.run!!.sessionMapping)
    }
    @Test fun failedSessionCheckpointPreventsRunPost() = runTest {
        val store=MemoryStore().apply {failWrites=true};val gateway=FakeGateway()
        gateway.prepared=SessionMapping(conversation,connection,NodeId("node"),"default","session")
        assertTrue(service(store,gateway).submit(turn()) is Outcome.Failure);assertEquals(0,gateway.submits)
    }
    @Test fun remoteSnapshotCannotReleaseALocalActiveSlot() = runTest {
        val store=MemoryStore();val gateway=FakeGateway()
        gateway.onSubmit={_,pending->Outcome.Success(pending.copy(state=RunState.ACCEPTED,remoteRunId=RunId("remote"),activeSlotReleased=true))}
        service(store,gateway).submit(turn())
        assertFalse(store.run!!.activeSlotReleased);assertTrue(store.run!!.holdsActiveSlot)
    }
    @Test fun selectingAnotherProfileCannotTransmitAnExistingConversation() = runTest {
        val store=MemoryStore().apply { boundConnection=ConnectionId("different-origin") };val gateway=FakeGateway()
        val result=service(store,gateway).submit(turn())
        assertTrue(result is Outcome.Failure);assertEquals(0,gateway.submits);assertTrue(store.messages.isEmpty())
    }
    @Test fun userAndPendingRunExistBeforeNetworkAndDuplicateSubmitNeverPostsAgain() = runTest {
        val store = MemoryStore(); val gateway = FakeGateway()
        gateway.onSubmit = { _, pending ->
            assertEquals(1, store.messages.size)
            assertEquals(RunState.SUBMITTING, store.run?.state)
            Outcome.Success(pending.copy(state = RunState.ACCEPTED, remoteRunId = RunId("remote")))
        }
        val runtime = service(store, gateway)
        assertTrue(runtime.submit(turn()) is Outcome.Success)
        runtime.submit(turn())
        assertEquals(1, gateway.submits)
        assertEquals("Keep my question", store.messages.single().text)
    }
    @Test fun ambiguousSubmissionRetainsUnknownStateAndReconcileNeverPosts() = runTest {
        val store = MemoryStore(); val gateway = FakeGateway()
        gateway.onSubmit = { _, _ -> throw IOException("sensitive raw server body") }
        val runtime = service(store, gateway)
        val result = runtime.submit(turn()) as Outcome.Success
        assertEquals(RunState.UNKNOWN_OUTCOME, result.value.state)
        assertFalse(result.value.error!!.userMessage.contains("sensitive"))
        runtime.reconcile(turn().requestId)
        runtime.reconcile(turn().requestId)
        assertEquals(1, gateway.submits)
        assertEquals(2, gateway.reads)
        assertEquals("Keep my question", store.messages.single().text)
    }
    @Test fun storageFailurePreventsNetwork() = runTest {
        val store = MemoryStore().apply { failWrites = true }; val gateway = FakeGateway()
        assertTrue(service(store, gateway).submit(turn()) is Outcome.Failure)
        assertEquals(0, gateway.submits)
    }
    @Test fun stopRemainsRequestedUntilServerConfirmsAndIsNotSentTwice() = runTest {
        val store = MemoryStore(); val gateway = FakeGateway(); val runtime = service(store, gateway)
        runtime.submit(turn())
        runtime.requestStop(turn().requestId); runtime.requestStop(turn().requestId)
        assertEquals(RunState.STOP_REQUESTED, store.run?.state)
        assertEquals(1, gateway.stops)
    }
    @Test fun originalProfileIsUsedForReconciliation() = runTest {
        val store = MemoryStore(); val gateway = FakeGateway(); val runtime = service(store, gateway)
        runtime.submit(turn()); runtime.reconcile(turn().requestId)
        assertEquals(connection, gateway.lastObservedOrigin)
    }
    @Test fun explicitRejectedRequestIsFailedButUnknownNetworkFailureIsNot() = runTest {
        val store = MemoryStore(); val gateway = FakeGateway()
        gateway.onSubmit = { _, _ -> Outcome.Failure(AppError("direct", "submit", "AUTH_REJECTED", "Check your key")) }
        service(store, gateway).submit(turn())
        assertEquals(RunState.FAILED, store.run?.state)
    }
    @Test fun mismatchedOriginSnapshotNeverOverwritesStoredRun() = runTest {
        val store = MemoryStore(); val gateway = FakeGateway()
        gateway.onSubmit = { _, pending -> Outcome.Success(pending.copy(originConnectionId = ConnectionId("wrong"))) }
        assertTrue(service(store, gateway).submit(turn()) is Outcome.Failure)
        assertEquals(connection, store.run?.originConnectionId)
    }
    @Test fun ambiguousApprovalIsFencedDurablyBeforeNetworkAndCannotRepeat() = runTest {
        val store = MemoryStore(); val gateway = FakeGateway()
        val approval = ApprovalRequest(ActionId("action"), turn().requestId, connection, "Read note", "Answer question", "Owner node", "Selected note", 2000L, "scope-digest")
        gateway.onSubmit = { _, pending -> Outcome.Success(pending.copy(state = RunState.AWAITING_APPROVAL, remoteRunId = RunId("remote"), approval = approval)) }
        gateway.failApproval = true
        val runtime = service(store, gateway); runtime.submit(turn())
        val decision = ApprovalDecision(approval.actionId, ApprovalChoice.APPROVE_ONCE, approval.immutableDigest, 1000L)
        runtime.resolveApproval(turn().requestId, decision)
        assertTrue(approval.actionId in store.run!!.approvalDecisionAttempts)
        runtime.resolveApproval(turn().requestId, decision)
        assertEquals(1, gateway.decisions)
    }
    @Test fun expiredApprovalCannotReachGateway() = runTest {
        val store = MemoryStore(); val gateway = FakeGateway()
        val approval = ApprovalRequest(ActionId("action"), turn().requestId, connection, "Read note", "Answer question", "Owner node", "Selected note", 999L, "scope-digest")
        gateway.onSubmit = { _, pending -> Outcome.Success(pending.copy(state = RunState.AWAITING_APPROVAL, remoteRunId = RunId("remote"), approval = approval)) }
        val runtime = service(store, gateway); runtime.submit(turn())
        runtime.resolveApproval(turn().requestId, ApprovalDecision(approval.actionId, ApprovalChoice.APPROVE_ONCE, approval.immutableDigest, 1000L))
        assertEquals(0, gateway.decisions)
    }

    @Test fun explicitUnknownReleaseRetainsAuditAndAllowsUnrelatedNewTurn() = runTest {
        val store = MemoryStore(); val gateway = FakeGateway()
        gateway.onSubmit = { _, _ -> throw IOException("timeout") }
        val runtime = service(store, gateway)
        runtime.submit(turn())
        assertNotNull(store.activeRun())
        assertTrue(runtime.releaseUnknownOutcome(turn().requestId) is Outcome.Success)
        val released = store.getRun(turn().requestId)!!
        assertEquals(RunState.UNKNOWN_OUTCOME, released.state)
        assertTrue(released.activeSlotReleased)
        assertFalse(released.holdsActiveSlot)
        assertEquals(0, gateway.stops)
        assertEquals(0, gateway.reads)
        gateway.onSubmit = { _, pending -> Outcome.Success(pending.copy(state = RunState.COMPLETED, partialText = "Another answer")) }
        assertTrue(runtime.submit(SubmitTurn(RequestId("unrelated"), ConversationId("other-conversation"), connection, "An unrelated question")) is Outcome.Success)
        assertEquals(2, gateway.submits)
        assertEquals(RunState.UNKNOWN_OUTCOME, store.getRun(turn().requestId)!!.state)
        assertEquals("Keep my question", store.messages.first().text)
    }
    @Test fun activeAcceptedRunCannotBeReleasedAsUnknown() = runTest {
        val store = MemoryStore(); val gateway = FakeGateway(); val runtime = service(store, gateway)
        runtime.submit(turn())
        assertTrue(runtime.releaseUnknownOutcome(turn().requestId) is Outcome.Failure)
        assertTrue(store.activeRun()!!.holdsActiveSlot)
        assertEquals(1, gateway.submits)
    }

}

private class FakeGateway : AiGateway {
    var prepared:SessionMapping?=null
    override suspend fun prepareSession(turn:SubmitTurn,existing:SessionMapping?):Outcome<SessionMapping?> = Outcome.Success(prepared ?: existing)
    var submits = 0; var reads = 0; var stops = 0; var decisions = 0; var failApproval = false
    var lastObservedOrigin: ConnectionId? = null
    var onSubmit: suspend (SubmitTurn, RunRecord) -> Outcome<RunRecord> = { _, pending -> Outcome.Success(pending.copy(state = RunState.ACCEPTED, remoteRunId = RunId("remote"))) }
    override suspend fun submit(turn: SubmitTurn, pending: RunRecord): Outcome<RunRecord> { submits++; return onSubmit(turn, pending) }
    override suspend fun probe(profile: ConnectionProfile): Outcome<CapabilitySnapshot> = Outcome.Unsupported("fixture")
    var onObserve:(RunRecord)->Flow<RunEvent> = {emptyFlow()}
    var onReconcile:suspend (RunRecord)->Outcome<RunRecord> = {Outcome.Success(it)}
    override fun observe(run: RunRecord): Flow<RunEvent> = onObserve(run)
    override suspend fun reconcile(run: RunRecord): Outcome<RunRecord> { reads++; lastObservedOrigin = run.originConnectionId; return onReconcile(run) }
    override suspend fun requestStop(run: RunRecord): Outcome<Unit> { stops++; return Outcome.Success(Unit) }
    override suspend fun resolveApproval(run: RunRecord, decision: ApprovalDecision): Outcome<Unit> { decisions++; if (failApproval) throw IOException("response lost"); return Outcome.Success(Unit) }
}
private class MemoryStore : ChatStore {
    var run: RunRecord? = null
    private val allRuns = linkedMapOf<RequestId, RunRecord>()
    val messages = mutableListOf<Message>()
    val checkpoints = mutableListOf<RunRecord>()
    var afterReservation:suspend ()->Unit={}
    var mapping:SessionMapping?=null
    override suspend fun getSessionMapping(conversationId:ConversationId,connectionId:ConnectionId)=mapping
    override suspend fun saveSessionMapping(mapping:SessionMapping):WriteResult<SessionMapping> {
        if(failWrites)return WriteResult.Failed(AppError("test","session","STORAGE","Storage unavailable"))
        this.mapping=mapping;return WriteResult.Saved(mapping)
    }
    var failWrites = false
    private val changed = MutableStateFlow<RunRecord?>(null)
    override fun observeConversations(): Flow<List<Conversation>> = flowOf(emptyList())
    override fun observeMessages(id: ConversationId): Flow<List<Message>> = flowOf(messages)
    override fun observeDraft(id: ConversationId): Flow<Draft?> = flowOf(null)
    var boundConnection:ConnectionId?=null
    override suspend fun getConversation(id: ConversationId): Conversation = Conversation(id, "Test",connectionId=boundConnection)
    override suspend fun saveConversation(conversation: Conversation, expectedRevision: Long): WriteResult<Conversation> = WriteResult.Saved(conversation)
    override suspend fun saveDraft(draft: Draft, expectedRevision: Long): WriteResult<Draft> = WriteResult.Saved(draft)
    override suspend fun deleteLocal(id: ConversationId): WriteResult<Unit> = WriteResult.Saved(Unit)
    override fun observeRun(requestId: RequestId): Flow<RunRecord?> = changed
    override fun observeActiveRun(): Flow<RunRecord?> = changed
    override suspend fun getRun(requestId: RequestId): RunRecord? = allRuns[requestId]
    override suspend fun activeRun(): RunRecord? = allRuns.values.firstOrNull { it.holdsActiveSlot }
    override suspend fun appendUserMessageAndRun(message: Message, run: RunRecord): WriteResult<RunRecord> {
        if (failWrites) return WriteResult.Failed(AppError("test", "save", "DISK_FULL", "Storage full"))
        allRuns[run.requestId]?.let { return WriteResult.Conflict(it) }
        activeRun()?.let { return WriteResult.Conflict(it) }
        messages += message; this.run = run; allRuns[run.requestId] = run; changed.value = run; checkpoints += run; afterReservation(); return WriteResult.Saved(run)
    }
    override suspend fun saveRun(run: RunRecord): WriteResult<RunRecord> { this.run = run; allRuns[run.requestId] = run; changed.value = run; checkpoints += run; return WriteResult.Saved(run) }
    override suspend fun appendMessage(message: Message): WriteResult<Message> { messages += message; return WriteResult.Saved(message) }
}
