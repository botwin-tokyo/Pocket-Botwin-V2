package com.pocketbotwin.adapter.companion

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpTransport
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.*
import java.util.UUID

/** Companion receipts are independent of upstream Hermes runs. Observation is read-only polling. */
class CompanionGatewayAdapter(private val profile: ConnectionProfile, transport: HttpTransport, secrets: SecretStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val images: CompanionImageSource? = null) : AiGateway {
    private val wire = CompanionWire(profile, transport, secrets)
    val sessions = CompanionSessions(profile, transport, secrets)
    private val media = CompanionMedia(profile, transport, secrets)
    private data class PreparedImages(val local: List<AttachmentId>, val remote: List<String>)
    private val preparedImages = java.util.concurrent.ConcurrentHashMap<RequestId,PreparedImages>()
    override suspend fun probe(profile: ConnectionProfile): Outcome<CapabilitySnapshot> {
        if (profile != this.profile) return Outcome.Unsupported("Test the exact companion connection")
        val result = wire.request("bootstrap", "/api/bootstrap")
        if (result !is Outcome.Success) return result.castFailure()
        if (result.value.status != 200) return httpFailure("bootstrap", result.value.status)
        return decode("bootstrap") {
            val root = result.value.json(); require(root.string("mode") == "hermes")
            require(root["connection"]!!.jsonObject.string("status") == "ready")
            val caps = root["capabilities"]!!.jsonObject
            fun enabled(key: String) = caps[key] == JsonPrimitive(true)
            require(enabled("run_submission") && enabled("run_status") && enabled("session_resources"))
            val idempotency = caps["runs_idempotency"]!!.jsonObject
            require(idempotency["supported"] == JsonPrimitive(true) && idempotency["durable"] == JsonPrimitive(true))
            CapabilitySnapshot(profile.id, now(), Capability.entries.associateWith { capability ->
                val available = when (capability) {
                    Capability.TEXT, Capability.SESSION_HISTORY -> true
                    Capability.IMAGES -> images != null
                    Capability.CANCELLATION -> enabled("run_stop")
                    Capability.APPROVALS -> enabled("run_approval_response")
                    else -> false
                }
                CapabilityFlag(available, if (available) CapabilityEvidence.VERIFIED else CapabilityEvidence.UNAVAILABLE,
                    if (capability == Capability.STREAMING) "Authoritative foreground status polling" else null)
            }, protocolVersions = mapOf("companion" to "1"), attachmentPolicy = if(images!=null) AttachmentPolicy(CompanionMedia.MIME_TYPES,CompanionMedia.MAX_BYTES.toLong(),4) else AttachmentPolicy(), expiresAtEpochMillis = now() + 15 * 60_000)
        }
    }
    override suspend fun prepareSession(turn: SubmitTurn, existing: SessionMapping?): Outcome<SessionMapping?> {
        if (turn.connectionId != profile.id) return mismatch()
        if (turn.text.length > 16_000 || turn.attachmentIds.size>4) return Outcome.Unsupported("Use up to 16,000 characters and four images")
        preparedImages.remove(turn.requestId)
        val loaded=mutableListOf<CompanionImage>()
        try {
            for(id in turn.attachmentIds) {
                val source=images ?: return Outcome.Unsupported("Image upload is unavailable")
                when(val result=source.read(id)) { is Outcome.Success->loaded+=result.value; else->return result.castFailure() }
            }
            if(loaded.any {!CompanionMedia.valid(it)} || loaded.sumOf {it.bytes.size.toLong()}>8*1024*1024) return Outcome.Unsupported("Images must be unchanged, up to 4 MiB each and 8 MiB combined")
            val ids=mutableListOf<String>()
            for(image in loaded) when(val result=media.upload(image)) {is Outcome.Success->ids+=result.value;else->return result.castFailure()}
            val session=sessions.ensure(turn.conversationId,existing)
            if(session is Outcome.Success)preparedImages[turn.requestId]=PreparedImages(turn.attachmentIds.toList(),ids.distinct())
            return session
        } finally {loaded.forEach {it.bytes.fill(0)}}
    }
    private fun belongs(run: RunRecord) = run.originConnectionId == profile.id && run.sessionMapping?.let { sessions.belongs(it) && it.localConversationId == run.conversationId } == true
    private fun mismatch() = companionFailure("run", "PROFILE_MISMATCH", "Restore this run's original companion connection and session")
    override suspend fun submit(turn: SubmitTurn, pending: RunRecord): Outcome<RunRecord> {
        if (!belongs(pending) || turn.connectionId != profile.id || turn.requestId != pending.requestId || turn.conversationId != pending.conversationId) return mismatch()
        val prepared=preparedImages.remove(turn.requestId)
        if (turn.attachmentIds.isNotEmpty() && prepared?.local != turn.attachmentIds) return Outcome.Unsupported("The selected images changed; review your draft")
        val attachments=prepared?.remote.orEmpty()
        if (!pending.submissionAttempted || pending.state != RunState.SUBMITTING || (turn.attachmentIds.isNotEmpty() && attachments.isEmpty()) || (turn.text.isBlank() && attachments.isEmpty()) || turn.text.length > 16_000) return Outcome.Unsupported("The companion turn was not durably prepared or exceeds text limits")
        UUID.fromString(pending.requestId.value)
        val result = wire.request("submit", "/api/runs", "POST", buildJsonObject {
            put("request_id", pending.requestId.value); put("session_id", pending.sessionMapping!!.remoteSessionId); put("prompt", turn.text)
            if(attachments.isNotEmpty())put("attachments",JsonArray(attachments.map(::JsonPrimitive)))
        })
        if (result !is Outcome.Success) return result.castFailure()
        if (result.value.status != 202) return httpFailure("submit", result.value.status)
        return decode("submit") { snapshot(pending, result.value.json()) }
    }
    // Empty observation hands control to RuntimeChatService's bounded, lifecycle-owned reconciler.
    // No upstream SSE and no replayed deltas; each update replaces the complete output snapshot.
    override fun observe(run: RunRecord) = emptyFlow<RunEvent>()
    override suspend fun reconcile(run: RunRecord): Outcome<RunRecord> {
        if (!belongs(run)) return mismatch()
        if (run.state.isTerminal) return Outcome.Success(run)
        val id = run.remoteRunId ?: return Outcome.Success(run.copy(state = RunState.UNKNOWN_OUTCOME, needsReconciliation = true))
        val result = wire.request("status", "/api/runs/${safeId(id.value)}")
        if (result !is Outcome.Success) return result.castFailure()
        if (result.value.status != 200) return httpFailure("status", result.value.status)
        return decode("status") { snapshot(run, result.value.json()) }
    }
    internal fun snapshot(run: RunRecord, row: JsonObject): RunRecord {
        val id = RunId(safeId(row.string("id")))
        require(run.remoteRunId == null || run.remoteRunId == id)
        require(row.string("session_id") == run.sessionMapping!!.remoteSessionId)
        val updated = epoch(row["updated"]) ?: error("Missing update time")
        // lastSequence stores the remote snapshot time, separately from local observation time.
        if (run.remoteRunId != null && run.lastSequence?.let { updated < it } == true) return run
        var state = when (row.string("state")) {
            "accepted", "submitting", "queued" -> RunState.ACCEPTED
            "running" -> RunState.STREAMING
            "waiting_for_approval" -> RunState.AWAITING_APPROVAL
            "stopping" -> RunState.STOP_REQUESTED
            "completed" -> RunState.COMPLETED
            "failed" -> RunState.FAILED
            "cancelled" -> RunState.STOPPED
            else -> RunState.UNKNOWN_OUTCOME
        }
        if (run.stopAttempted && !state.isTerminal && state != RunState.UNKNOWN_OUTCOME) state = RunState.STOP_REQUESTED
        val output = row.string("output"); require(output.length <= ContractLimits.MAX_MESSAGE_CHARACTERS)
        val approval = (row["approval"] as? JsonObject)?.takeIf { state == RunState.AWAITING_APPROVAL }?.let { a ->
            val title = a.string("title"); val description = a.string("description")
            require(title.length <= 16_384 && description.length <= 4000)
            val choices = a["choices"]!!.jsonArray.map { it.jsonPrimitive.content }; require("once" in choices && "deny" in choices)
            val action = ActionId(a.string("request_id"))
            val digest = sha256(profile.id.value + "\n" + id.value + "\n" + canonicalJson(a))
            val expiry = run.approval?.takeIf { it.immutableDigest == digest }?.expiresAtEpochMillis ?: (now() + 300_000)
            ApprovalRequest(action, run.requestId, profile.id, "Companion server tool", description, profile.endpointIdentity.origin, title, expiry, digest)
        }
        require(state != RunState.AWAITING_APPROVAL || approval != null)
        return run.copy(remoteRunId = id, state = state, partialText = output, approval = approval,
            activity = row.optionalString("activity")?.take(500)?.takeIf { it.isNotBlank() }, activityAtEpochMillis = epoch(row["activity_at"]),
            lastSequence = updated, updatedAtEpochMillis = maxOf(now(), run.updatedAtEpochMillis), needsReconciliation = state == RunState.UNKNOWN_OUTCOME,
            error = if (state == RunState.FAILED) AppError("companion", "run", "REMOTE_RUN_FAILED", "The companion task failed. Review its conversation before starting another task.") else null)
    }
    suspend fun prepareStop(run: RunRecord): Outcome<Unit> {
        if (!belongs(run) || run.remoteRunId == null) return mismatch()
        return when (val checked = probe(profile)) {
            is Outcome.Success -> if (checked.value.supports(Capability.CANCELLATION, now())) Outcome.Success(Unit) else Outcome.Unsupported("Companion stop is unavailable")
            else -> checked.castFailure()
        }
    }
    override suspend fun requestStop(run: RunRecord): Outcome<Unit> = control(run, "stop", buildJsonObject {})
    override suspend fun resolveApproval(run: RunRecord, decision: ApprovalDecision): Outcome<Unit> {
        val approval = run.approval ?: return Outcome.Unsupported("No current approval")
        if (!ApprovalValidator.canResolve(approval, decision, now())) return Outcome.Unsupported("This approval changed or expired; refresh its status")
        // Runtime reconciles and compares the exact approval before its durable decision fence.
        return control(run, "approval", buildJsonObject { put("request_id", decision.actionId.value); put("choice", if (decision.choice == ApprovalChoice.APPROVE_ONCE) "once" else "deny") })
    }
    private suspend fun control(run: RunRecord, operation: String, body: JsonObject): Outcome<Unit> {
        if (!belongs(run) || run.remoteRunId == null) return mismatch()
        val result = wire.request(operation, "/api/runs/${safeId(run.remoteRunId!!.value)}/$operation", "POST", body)
        if (result !is Outcome.Success) return result.castFailure()
        return if (result.value.status in 200..299) Outcome.Success(Unit) else httpFailure(operation, result.value.status)
    }
    companion object { const val PROTOCOL = "agent-companion-v1" }
}
