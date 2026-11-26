package com.pocketbotwin.runtime.chat

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Durable orchestration only. No HTTP, secrets, fake answers, or feature imports. */
class RuntimeChatService(
    private val store: ChatStore,
    private val gatewayFor: (ConnectionId) -> AiGateway?,
    private val clock: Clock = object : Clock { override fun nowEpochMillis() = System.currentTimeMillis() },
    private val ids: IdGenerator = object : IdGenerator { override fun next() = java.util.UUID.randomUUID().toString() },
    private val onCheckpoint:(RunRecord)->Unit = {},
) : ChatService {
    private val submissionLock = Mutex()
    private val submission=RunSubmissionService(store)
    // Process-local only: a durable SUBMITTING row is not an uncertain outcome while its
    // explicit Send is still running here. A fresh process intentionally has no such marker.
    private val inFlightSubmissions = ConcurrentHashMap.newKeySet<RequestId>()
    private val observerLocks=ConcurrentHashMap<RequestId,Mutex>()
    private val runLocks = ConcurrentHashMap<String, Mutex>()
    private fun lock(id: RequestId) = runLocks.getOrPut(id.value) { Mutex() }
    private fun failure(operation: String, code: String, message: String, id: RequestId? = null) = Outcome.Failure(AppError("chat", operation, code, message, requestId = id, remediation = Remediation.RECONCILE))

    override suspend fun submit(turn: SubmitTurn): Outcome<RunRecord> = submissionLock.withLock {
        if ((turn.text.isBlank() && turn.attachmentIds.isEmpty()) || turn.text.length > ContractLimits.MAX_MESSAGE_CHARACTERS || turn.attachmentIds.size > ContractLimits.MAX_ATTACHMENTS)
            return@withLock failure("submit", "INVALID_INPUT", "Enter a message within the supported limits", turn.requestId)
        store.getRun(turn.requestId)?.let {
            if(it.payloadDigest!=digest(turn))return@withLock failure("submit","REQUEST_CHANGED","This request identity already belongs to different content",turn.requestId)
            return@withLock Outcome.Success(it)
        } // existing identity is never submitted again
        val conversation=store.getConversation(turn.conversationId) ?: return@withLock failure("submit","MISSING_CONVERSATION","This conversation is unavailable",turn.requestId)
        if(conversation.readOnly)return@withLock Outcome.Unsupported("This imported history is a read-only projection. Create a new conversation to send a turn.")
        if(conversation.connectionId!=null && conversation.connectionId!=turn.connectionId)
            return@withLock failure("submit","CONVERSATION_AUTHORITY_MISMATCH","This conversation belongs to its original connection. Switch back or create a new conversation for the selected provider; existing history was not shared.",turn.requestId)
        val gateway = gatewayFor(turn.connectionId) ?: return@withLock Outcome.Unsupported("Configure and verify a connection before sending")
        store.activeRun()?.let { return@withLock failure("submit", "ACTIVE_RUN", "Another run is still active. Open it to check or stop it first.", it.requestId) }
        val session=when(val prepared=try { gateway.prepareSession(turn,store.getSessionMapping(turn.conversationId,turn.connectionId)) } catch(cancelled:CancellationException) { throw cancelled } catch(_:Exception) { return@withLock failure("session","SESSION_SETUP_FAILED","Could not prepare the original session. Your draft is retained; no run was submitted.",turn.requestId) }) {
            is Outcome.Success->prepared.value
            is Outcome.Failure->return@withLock prepared
            is Outcome.Unsupported->return@withLock prepared
        }
        if(session!=null) {
            if(session.localConversationId!=turn.conversationId || session.connectionId!=turn.connectionId)return@withLock failure("session","IDENTITY_MISMATCH","Session authority did not match this conversation",turn.requestId)
            val checkpoint=store.saveSessionMapping(session)
            if(checkpoint !is WriteResult.Saved)return@withLock storageFailure(checkpoint,turn.requestId)
        }
        val now = clock.nowEpochMillis()
        val digest = digest(turn)
        val pending = RunRecord(turn.requestId, turn.conversationId, turn.connectionId, ids.next(), digest, sessionMapping = session, createdAtEpochMillis = now, updatedAtEpochMillis = now)
        val message = Message(MessageId(ids.next()), turn.conversationId, MessageRole.USER, turn.text, now, turn.requestId, turn.attachmentIds, alternativeToMessageId = turn.alternativeToMessageId)
        val submitting = RunReducer.beginSubmission(pending, clock.nowEpochMillis())
        // Mark before publishing the row: Home can begin observing the same transaction's
        // SUBMITTING result before RunSubmissionService performs its durable equality check.
        inFlightSubmissions.add(turn.requestId)
        try {
            // Reserve the active generation in the same transaction as the user bubble.
            val prepared = store.appendUserMessageAndRun(message, submitting)
            if (prepared !is WriteResult.Saved) return@withLock storageFailure(prepared, turn.requestId)
            try {
                when (val result = submission.submit(gateway,turn,submitting)) {
                    is Outcome.Success -> persistSnapshot(submitting, result.value)
                    is Outcome.Failure -> if (result.error.code in SAFE_REJECTION_CODES) rejected(submitting, result.error) else unknown(submitting, result.error)
                    is Outcome.Unsupported -> unknown(submitting, AppError("chat", "submit", "SUBMISSION_UNCONFIRMED", result.reason, requestId = turn.requestId, remediation = Remediation.RECONCILE))
                }
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { unknown(submitting, AppError("chat", "submit", "SUBMISSION_INTERRUPTED", "Submission was interrupted. Check the existing run before starting another turn.", requestId = turn.requestId, remediation = Remediation.RECONCILE)) }
                throw cancelled
            } catch (_: Exception) {
                unknown(submitting, AppError("chat", "submit", "OUTCOME_UNKNOWN", "The connection ended before acknowledgement. The server may have accepted this turn. Check status; do not resend blindly.", requestId = turn.requestId, remediation = Remediation.RECONCILE))
            }
        } finally {
            inFlightSubmissions.remove(turn.requestId)
        }
    }

    /** Shared checkpoint entry for adapters; serializes with approval/stop and protects identity. */
    suspend fun checkpoint(incoming:RunRecord) = lock(incoming.requestId).withLock {
        val current=store.getRun(incoming.requestId) ?: throw RunPersistenceException()
        if(persistSnapshot(current,incoming) !is Outcome.Success)throw RunPersistenceException()
    }

    /** Collection, reconnection and navigation can only observe/reconcile an existing identity. */
    override fun observe(requestId:RequestId):Flow<RunRecord?> = channelFlow {
        val projection=launch { store.observeRun(requestId).collect {send(it)} }
        observerLocks.getOrPut(requestId){Mutex()}.withLock {
            val initial=store.getRun(requestId)
            val gateway=initial?.let {gatewayFor(it.originConnectionId)}
            if(initial!=null && gateway!=null) RunObservationService(
                current={store.getRun(requestId)},events=gateway::observe,
                accept={event->lock(requestId).withLock {
                    store.getRun(requestId)?.let {current->
                        val reduced=RunReducer.apply(current,event)
                        if(reduced!=current){val saved=store.saveRun(reduced);if(saved !is WriteResult.Saved)throw RunPersistenceException();notify(saved.value)}
                    }
                }},reconcile={reconcile(requestId)},
                submissionInFlight={requestId in inFlightSubmissions},
            ).observe()
        }
        projection.join()
    }

    override suspend fun reconcile(requestId: RequestId): Outcome<RunRecord> = lock(requestId).withLock {
        val current = store.getRun(requestId) ?: return@withLock failure("reconcile", "MISSING_RUN", "The local run could not be found", requestId)
        if (current.state.isTerminal || !current.submissionAttempted || requestId in inFlightSubmissions) return@withLock Outcome.Success(current)
        val gateway = gatewayFor(current.originConnectionId) ?: return@withLock Outcome.Unsupported("The original connection is unavailable. Restore that profile to check this run.")
        RunReconciler(gateway::reconcile,::persistSnapshot).reconcile(current)
    }

    override suspend fun requestStop(requestId: RequestId): Outcome<RunRecord> = lock(requestId).withLock {
        val current = store.getRun(requestId) ?: return@withLock failure("stop", "MISSING_RUN", "The local run could not be found", requestId)
        if (current.state.isTerminal || current.stopAttempted) return@withLock Outcome.Success(current)
        val gateway = gatewayFor(current.originConnectionId) ?: return@withLock Outcome.Unsupported("The original connection is unavailable")
        if (current.remoteRunId == null) return@withLock Outcome.Unsupported("Check the run's outcome first; the remote run identity is not known")
        val requested = RunReducer.requestStop(current, clock.nowEpochMillis()).copy(stopAttempted = true)
        val saved = store.saveRun(requested)
        if (saved !is WriteResult.Saved) return@withLock storageFailure(saved, requestId)
        try {
            when (val result = gateway.requestStop(requested)) {
                is Outcome.Success -> Outcome.Success(requested) // only a later authoritative event may say Stopped
                is Outcome.Failure -> result
                is Outcome.Unsupported -> result
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failure("stop", "STOP_UNCONFIRMED", "Stop was requested but is not confirmed. Check status.", requestId) }
    }

    override suspend fun resolveApproval(requestId: RequestId, decision: ApprovalDecision): Outcome<RunRecord> = lock(requestId).withLock {
        val current = store.getRun(requestId) ?: return@withLock failure("approval", "MISSING_RUN", "The local run could not be found", requestId)
        val approval = current.approval ?: return@withLock Outcome.Unsupported("No current approval request")
        if (current.state != RunState.AWAITING_APPROVAL || !ApprovalValidator.canResolve(approval, decision, clock.nowEpochMillis()) || decision.actionId in current.approvalDecisionAttempts)
            return@withLock failure("approval", "STALE_APPROVAL", "This request expired, changed, or already has a submitted decision. Check status.", requestId)
        val gateway = gatewayFor(current.originConnectionId) ?: return@withLock Outcome.Unsupported("The original connection is unavailable")
        // Reconcile before the consequential decision, then compare the immutable scope again.
        val verified = when (val checked = gateway.reconcile(current)) {
            is Outcome.Success -> checked.value
            is Outcome.Failure -> return@withLock checked
            is Outcome.Unsupported -> return@withLock checked
        }
        if (!sameIdentity(current, verified) || verified.state != RunState.AWAITING_APPROVAL || verified.approval != approval)
            return@withLock failure("approval", "APPROVAL_CHANGED", "The approval request changed. Check the latest request before deciding.", requestId)
        val attempted = verified.copy(approvalDecisionAttempts = (current.approvalDecisionAttempts + decision.actionId).distinct(), updatedAtEpochMillis = clock.nowEpochMillis())
        val persisted = store.saveRun(attempted)
        if (persisted !is WriteResult.Saved) return@withLock storageFailure(persisted, requestId)
        try {
            when (val result = gateway.resolveApproval(attempted, decision)) {
                is Outcome.Success -> Outcome.Success(attempted)
                is Outcome.Failure -> result
                is Outcome.Unsupported -> result
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failure("approval", "DECISION_UNCONFIRMED", "The decision may have arrived. Check status before taking another action.", requestId) }
    }

    override suspend fun releaseUnknownOutcome(requestId: RequestId): Outcome<RunRecord> = lock(requestId).withLock {
        val current = store.getRun(requestId) ?: return@withLock failure("release_active_slot", "MISSING_RUN", "The local run could not be found", requestId)
        if (current.activeSlotReleased) return@withLock Outcome.Success(current)
        if (current.state != RunState.UNKNOWN_OUTCOME)
            return@withLock failure("release_active_slot", "STATE_CHANGED", "Only a run with unknown outcome can release this device's active slot. Review its current status first.", requestId)
        // Local write only. The uncertainty, original IDs, partial text, and error are preserved.
        val released = current.copy(activeSlotReleased = true, updatedAtEpochMillis = maxOf(clock.nowEpochMillis(), current.updatedAtEpochMillis))
        return@withLock when (val saved = store.saveRun(released)) {
            is WriteResult.Saved -> Outcome.Success(saved.value)
            else -> storageFailure(saved, requestId)
        }
    }

    private suspend fun rejected(run: RunRecord, error: AppError): Outcome<RunRecord> {
        val record = run.copy(state = RunState.FAILED, needsReconciliation = false, error = error, updatedAtEpochMillis = clock.nowEpochMillis())
        return when (val saved = store.saveRun(record)) { is WriteResult.Saved -> Outcome.Success(saved.value); else -> storageFailure(saved, run.requestId) }
    }
    private suspend fun unknown(run: RunRecord, error: AppError): Outcome<RunRecord> {
        val current=store.getRun(run.requestId)?.takeIf { sameIdentity(run,it) } ?: run
        if(current.state.isTerminal)return Outcome.Success(current)
        val record = current.copy(state = RunState.UNKNOWN_OUTCOME, needsReconciliation = true, error = error, updatedAtEpochMillis = clock.nowEpochMillis())
        return when (val saved = store.saveRun(record)) { is WriteResult.Saved -> Outcome.Success(saved.value); else -> storageFailure(saved, run.requestId) }
    }
    private fun sameIdentity(a: RunRecord, b: RunRecord) = a.requestId == b.requestId && a.conversationId == b.conversationId && a.originConnectionId == b.originConnectionId && a.idempotencyKey == b.idempotencyKey && a.payloadDigest == b.payloadDigest && (a.remoteRunId == null || a.remoteRunId == b.remoteRunId) && (a.sessionMapping==null || a.sessionMapping==b.sessionMapping)
    private suspend fun persistSnapshot(previous: RunRecord, incoming: RunRecord): Outcome<RunRecord> {
        val current=store.getRun(previous.requestId)?.takeIf { sameIdentity(previous,it) } ?: previous
        if(current.state.isTerminal)return Outcome.Success(current)
        if (!sameIdentity(current, incoming)) return failure("persist", "IDENTITY_MISMATCH", "The response did not match the originating run. The saved turn is retained.", current.requestId)
        val protected = incoming.copy(activeSlotReleased = current.activeSlotReleased, state = if (current.state == RunState.STOP_REQUESTED && !incoming.state.isTerminal) RunState.STOP_REQUESTED else incoming.state, submissionAttempted = current.submissionAttempted, stopAttempted = current.stopAttempted || incoming.stopAttempted, approvalDecisionAttempts = (current.approvalDecisionAttempts + incoming.approvalDecisionAttempts).distinct(), updatedAtEpochMillis = maxOf(clock.nowEpochMillis(), current.updatedAtEpochMillis, incoming.updatedAtEpochMillis))
        return when (val saved = store.saveRun(protected)) { is WriteResult.Saved -> {notify(saved.value);Outcome.Success(saved.value)}; is WriteResult.Conflict -> Outcome.Success(saved.current); else -> storageFailure(saved, current.requestId) }
    }
    private fun storageFailure(result: WriteResult<*>, requestId: RequestId): Outcome.Failure =
        if (result is WriteResult.Failed) Outcome.Failure(result.error) else failure("persist", "LOCAL_CHECKPOINT_FAILED", "Could not safely save this turn. Your writing is retained. Check local storage before continuing.", requestId)
    private fun notify(run:RunRecord){try {onCheckpoint(run)}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){ /* Optional notice failures do not undo durable chat. */ }}
    private fun digest(turn:SubmitTurn)=MessageDigest.getInstance("SHA-256").digest(Json.encodeToString(turn).toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
    private class RunPersistenceException : Exception()
    companion object {
        // Only adapter codes that prove no accepted turn are safe to release the global active gate.
        private val SAFE_REJECTION_CODES = setOf("PROFILE_MISMATCH", "SUBMISSION_STATE", "CONTEXT_TOO_LARGE", "CONTEXT_UNAVAILABLE", "MODEL_REQUIRED", "INVALID_ENDPOINT", "KEY_REQUIRED", "KEY_UNAVAILABLE", "INVALID_KEY", "CREDENTIAL_SCOPE", "AUTH_REJECTED", "MODEL_OR_ROUTE_NOT_FOUND", "RATE_LIMITED", "REDIRECT_REJECTED", "REQUEST_REJECTED", "TLS_FAILURE")
    }
}
