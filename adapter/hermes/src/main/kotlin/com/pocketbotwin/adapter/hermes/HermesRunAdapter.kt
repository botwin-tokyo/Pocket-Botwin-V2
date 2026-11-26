package com.pocketbotwin.adapter.hermes

import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*

/** One POST per explicit submission. Observation and controls never submit or replay a turn. */
class HermesRunAdapter(private val profile: ConnectionProfile, transport: HttpTransport, secrets: SecretStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val streamingTransport: StreamingHttpTransport? = transport as? StreamingHttpTransport) {
    private val wire = HermesWire(profile, transport, secrets)
    private val sessions = HermesSessionAdapter(profile, transport, secrets)
    private val mapper = HermesEventMapper(profile, now)
    private val streamSlots = Semaphore(1)
    private fun belongs(run: RunRecord) = run.originConnectionId == profile.id && run.sessionMapping?.let {
        sessions.belongs(it) && it.localConversationId == run.conversationId
    } == true

    suspend fun submit(turn: SubmitTurn, pending: RunRecord): Outcome<RunRecord> {
        if (!belongs(pending) || turn.connectionId != profile.id || turn.requestId != pending.requestId || turn.conversationId != pending.conversationId)
            return hermesFailure("submit", "PROFILE_MISMATCH", "The turn must use its original Hermes session and connection")
        if (pending.state != RunState.SUBMITTING || !pending.submissionAttempted || pending.remoteRunId != null)
            return hermesFailure("submit", "SUBMISSION_STATE", "Only an explicitly checkpointed new turn may be submitted")
        if (turn.text.isBlank() || turn.text.length > ContractLimits.MAX_MESSAGE_CHARACTERS || turn.attachmentIds.isNotEmpty())
            return hermesFailure("submit", "REQUEST_REJECTED", "This Hermes adapter accepts bounded text only; attachments need a separate verified contract")
        if (!pending.idempotencyKey.matches(Regex("[!-~]{1,255}"))) return hermesFailure("submit", "REQUEST_REJECTED", "The saved request identity is invalid")
        if (profile.modelConfig.model?.let { it.length > 200 || it.any(Char::isISOControl) } == true)
            return hermesFailure("submit", "REQUEST_REJECTED", "Choose a valid configured Hermes model")
        // Matches the runtime's immutable C3 payload checkpoint; the selected profile is frozen in this adapter.
        val digest = sha256(Json.encodeToString(SubmitTurn.serializer(), turn))
        if (pending.payloadDigest != digest) return hermesFailure("submit", "REQUEST_REJECTED", "The saved turn changed after its request identity was assigned")
        val body = buildJsonObject {
            put("input", turn.text); put("session_id", pending.sessionMapping!!.remoteSessionId)
            profile.modelConfig.model?.takeIf { it.isNotBlank() }?.let { put("model", it) }
        }
        val response = wire.request("submit", "/v1/runs", "POST", body, mapOf("Idempotency-Key" to pending.idempotencyKey))
        if (response !is Outcome.Success) return response.castFailure()
        if (response.value.status != 202) return httpFailure("submit", response.value.status)
        return try {
            val root = response.value.json(); val runId = RunId(safeId(root.string("run_id")))
            require(root.string("status") in setOf("started", "queued", "running", "waiting_for_approval", "stopping", "completed", "failed", "cancelled", "interrupted"))
            // A replay's returned status is not a full snapshot. Always reconcile it before terminal UI.
            Outcome.Success(pending.copy(remoteRunId = runId, state = RunState.ACCEPTED, needsReconciliation = true, updatedAtEpochMillis = maxOf(now(), pending.updatedAtEpochMillis)))
        } catch (_: Exception) { hermesFailure("submit", "ACKNOWLEDGEMENT_UNKNOWN", "Hermes may have accepted the turn, but its acknowledgement could not be verified. Do not resend blindly") }
    }
    suspend fun status(run: RunRecord): Outcome<RunRecord> {
        if (!belongs(run)) return hermesFailure("status", "PROFILE_MISMATCH", "Restore the original Hermes session and connection to check this run")
        if (run.state.isTerminal) return Outcome.Success(run)
        val runId = run.remoteRunId ?: return Outcome.Success(run.copy(state = RunState.UNKNOWN_OUTCOME, needsReconciliation = true))
        val response = wire.request("status", "/v1/runs/${safeId(runId.value)}")
        if (response !is Outcome.Success) return response.castFailure()
        if (response.value.status == 404) return Outcome.Success(run.copy(state = RunState.UNKNOWN_OUTCOME, needsReconciliation = true,
            error = AppError("hermes", "status", "RUN_NOT_FOUND", "Hermes no longer knows this run. Its tools may already have executed; review session history", remediation = Remediation.RECONCILE)))
        if (response.value.status != 200) return httpFailure("status", response.value.status)
        return try { Outcome.Success(mapper.snapshot(run, response.value.json())) }
        catch (_: Exception) { hermesFailure("status", "PROTOCOL_SCHEMA", "Hermes returned an incompatible run status; the saved response is retained") }
    }
    suspend fun stop(run: RunRecord): Outcome<Unit> {
        if (run.originConnectionId == profile.id && run.state.isTerminal) return Outcome.Success(Unit)
        if (!belongs(run) || run.remoteRunId == null) return hermesFailure("stop", "PROFILE_MISMATCH", "The exact original remote run is required")
        val response = wire.request("stop", "/v1/runs/${safeId(run.remoteRunId!!.value)}/stop", "POST", buildJsonObject {})
        if (response !is Outcome.Success) return response.castFailure()
        if (response.value.status != 200) return httpFailure("stop", response.value.status)
        return try {
            val root = response.value.json(); require(root.string("run_id") == run.remoteRunId!!.value)
            require(root.string("status") in setOf("stopping", "cancelled", "completed", "failed", "interrupted"))
            Outcome.Success(Unit) // The durable runtime keeps STOP_REQUESTED until authoritative reconciliation.
        } catch (_: Exception) { hermesFailure("stop", "STOP_UNCONFIRMED", "Stop may have arrived; check the run's authoritative status") }
    }
    suspend fun approve(run: RunRecord, decision: ApprovalDecision): Outcome<Unit> {
        if (!belongs(run) || run.remoteRunId == null) return hermesFailure("approval", "PROFILE_MISMATCH", "The exact original remote run is required")
        val displayed = run.approval ?: return hermesFailure("approval", "APPROVAL_CHANGED", "There is no current approval to resolve")
        if (!ApprovalValidator.canResolve(displayed, decision, now())) return hermesFailure("approval", "APPROVAL_CHANGED", "The approval changed or its local review window expired")
        val checked = status(run)
        if (checked !is Outcome.Success) return checked.castFailure()
        if (checked.value.state != RunState.AWAITING_APPROVAL || checked.value.approval != displayed || !ApprovalValidator.canResolve(displayed, decision, now()))
            return hermesFailure("approval", "APPROVAL_CHANGED", "Hermes no longer reports the exact request you reviewed")
        val choice = if (decision.choice == ApprovalChoice.APPROVE_ONCE) "once" else "deny"
        val response = wire.request("approval", "/v1/runs/${safeId(run.remoteRunId!!.value)}/approval", "POST", buildJsonObject {
            put("request_id", safeId(decision.actionId.value)); put("choice", choice)
        })
        if (response !is Outcome.Success) return response.castFailure()
        if (response.value.status != 200) return httpFailure("approval", response.value.status)
        return try {
            val root = response.value.json()
            require(root.string("object") == "hermes.run.approval_response" && root.string("run_id") == run.remoteRunId!!.value)
            require(root.string("request_id") == decision.actionId.value && root.string("choice") == choice && root["resolved"]?.jsonPrimitive?.intOrNull == 1)
            Outcome.Success(Unit)
        } catch (_: Exception) { hermesFailure("approval", "DECISION_UNCONFIRMED", "The approval decision may have arrived. Check status; do not repeat it automatically") }
    }
    fun events(run: RunRecord): Flow<RunEvent> = channelFlow {
        if (!belongs(run) || run.remoteRunId == null || run.state.isTerminal) return@channelFlow
        val transport = streamingTransport ?: run { send(RunEvent.Disconnected(mapper.context(run))); return@channelFlow }
        var projected = run; var signalledDisconnect = false
        try {
            withTimeout(120_000) { streamSlots.withPermit {
                val result = wire.authorized("events", "/v1/runs/${safeId(run.remoteRunId!!.value)}/events") { url, auth ->
                    val decoder = SseDecoder(); var sawHeaders = false; var received = 0L
                    val headers = auth + mapOf("Accept" to "text/event-stream") + (run.lastSequence?.let { mapOf("Last-Event-ID" to it.toString()) } ?: emptyMap())
                    transport.stream(HttpRequest(url, headers = headers, timeoutMillis = 30_000, maxResponseBytes = 8 * 1024 * 1024)).collect { part ->
                        when (part) {
                            is HttpStreamEvent.Headers -> {
                                require(!sawHeaders && part.status == 200)
                                require(part.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value?.firstOrNull()?.substringBefore(';')?.trim()?.lowercase() == "text/event-stream")
                                sawHeaders = true
                            }
                            is HttpStreamEvent.Bytes -> {
                                require(sawHeaders); received += part.data.size; require(received <= 8 * 1024 * 1024)
                                decoder.feed(part.data).forEach { frame ->
                                    val event = mapper.map(projected, frame)
                                    val seq = event.context.sequence
                                    if (seq != null && projected.lastSequence?.let { seq <= it } == true) return@forEach
                                    if (event is RunEvent.Disconnected || (seq != null && seq > (projected.lastSequence ?: -1) + 1 && event !is RunEvent.Completed)) {
                                        send(RunEvent.Disconnected(mapper.context(projected))); signalledDisconnect = true; throw StreamFinished()
                                    }
                                    projected = RunReducer.apply(projected, event); send(event)
                                    if (projected.state.isTerminal) throw StreamFinished()
                                }
                            }
                        }
                    }
                }
                if (result !is Outcome.Success && !projected.state.isTerminal && !signalledDisconnect) { send(RunEvent.Disconnected(mapper.context(projected))); signalledDisconnect = true }
            } }
        } catch (_: StreamFinished) { /* terminal or deliberate gap detach */ }
        catch (_: TimeoutCancellationException) { currentCoroutineContext().ensureActive() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* malformed/failed streams retain partial text and require a status read */ }
        if (!projected.state.isTerminal && !signalledDisconnect) send(RunEvent.Disconnected(mapper.context(projected)))
    }
    private class StreamFinished : CancellationException()
}
