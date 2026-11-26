package com.pocketbotwin.adapter.hermes

import com.pocketbotwin.core.model.*
import kotlinx.serialization.json.*

/** Display projection only. Unknown events advance the cursor via inert ToolProgress. */
class HermesEventMapper(private val profile: ConnectionProfile, private val now: () -> Long = System::currentTimeMillis) {
    fun map(run: RunRecord, frame: SseDecoder.Frame): RunEvent {
        val root = parseObject(frame.data.toByteArray())
        require(root.string("run_id") == run.remoteRunId?.value)
        val name = root.string("event")
        require(frame.event == null || frame.event == name)
        if (name == "replay.truncated") return RunEvent.Disconnected(context(run))
        require(root["seq"] == null || (root["seq"] as? JsonPrimitive)?.isString == false)
        val seq = root["seq"]?.jsonPrimitive?.longOrNull
        val idSeq = frame.id?.toLongOrNull()
        require(frame.id == null || (idSeq != null && idSeq >= 0 && (seq == null || seq == idSeq)))
        require(seq == null || seq >= 0)
        // No stable sequence means deltas cannot be safely resumed; status remains authoritative.
        if (seq == null && idSeq == null) return RunEvent.Disconnected(context(run))
        val ctx = context(run).copy(sequence = seq ?: idSeq, eventId = (seq ?: idSeq).toString())
        return when (name) {
            "message.delta" -> RunEvent.TextDelta(ctx, root.string("delta").also { require(it.length <= ContractLimits.MAX_MESSAGE_CHARACTERS) })
            "run.completed" -> {
                require(root["partial"] != JsonPrimitive(true) && root["interrupted"] != JsonPrimitive(true) && root["completed"] != JsonPrimitive(false))
                RunEvent.Completed(ctx, root.string("output").also { require(it.length <= ContractLimits.MAX_MESSAGE_CHARACTERS) })
            }
            "run.failed" -> RunEvent.Failed(ctx, AppError("hermes", "run", "REMOTE_RUN_FAILED", "Hermes reported that this run did not complete", requestId = run.requestId))
            "run.cancelled" -> RunEvent.Stopped(ctx)
            "run.interrupted" -> RunEvent.Interrupted(ctx, "Hermes reported an interrupted run")
            "approval.request" -> RunEvent.ApprovalRequired(ctx, approval(run, root))
            "tool.started" -> RunEvent.ToolProgress(ctx, "Hermes tool started")
            "tool.completed" -> RunEvent.ToolProgress(ctx, "Hermes tool finished")
            "subagent.start" -> RunEvent.ToolProgress(ctx, "Hermes delegated work")
            "subagent.complete" -> RunEvent.ToolProgress(ctx, "Hermes delegated work finished")
            // Never expose reasoning.available; commentary is progress, not duplicate final text.
            else -> RunEvent.ToolProgress(ctx, "Hermes progress")
        }
    }
    internal fun context(run: RunRecord) = EventContext(run.requestId, profile.id, runId = run.remoteRunId, observedAtEpochMillis = now())
    internal fun approval(run: RunRecord, root: JsonObject): ApprovalRequest {
        require(root.string("event") == "approval.request" && root.string("run_id") == run.remoteRunId?.value)
        val remoteId = safeId(root.string("request_id"))
        val command = root.string("command"); val description = root.string("description")
        require(command.isNotBlank() && command.length <= 16_384 && description.length <= 4000)
        val choices = root["choices"]!!.jsonArray.map { it.jsonPrimitive.content }
        require("once" in choices && "deny" in choices && choices.size <= 4)
        require((root["timestamp"] as? JsonPrimitive)?.isString == false)
        val seconds = root["timestamp"]!!.jsonPrimitive.double
        require(seconds.isFinite() && seconds >= 0 && seconds <= Long.MAX_VALUE / 1000.0 - 300)
        val created = (seconds * 1000).toLong()
        require(created <= now() + 60_000)
        // Hermes does not expose its configured server approval timeout. This is a local freshness
        // cap, never an assertion that the server will still accept a decision until this time.
        val expires = created + 300_000
        val canonical = JsonObject(root.filterKeys { it !in setOf("seq", "timestamp") })
        val digest = sha256(profile.id.value + "\n" + profile.endpointIdentity + "\n" + run.remoteRunId?.value + "\n" + canonicalJson(canonical))
        return ApprovalRequest(ActionId(remoteId), run.requestId, profile.id, "Hermes server tool", description,
            profile.endpointIdentity.origin + profile.endpointIdentity.pathScope, command, expires, digest)
    }
    internal fun snapshot(run: RunRecord, root: JsonObject): RunRecord {
        require(root.string("object") == "hermes.run" && root.string("run_id") == run.remoteRunId?.value)
        val state = when (root.string("status")) {
            "queued", "started" -> RunState.ACCEPTED
            "running" -> RunState.STREAMING
            "waiting_for_approval" -> RunState.AWAITING_APPROVAL
            "stopping" -> RunState.STOP_REQUESTED
            "completed" -> RunState.COMPLETED
            "failed" -> RunState.FAILED
            "cancelled" -> RunState.STOPPED
            "interrupted" -> RunState.INTERRUPTED
            else -> RunState.UNKNOWN_OUTCOME
        }
        if (state == RunState.COMPLETED) { require(root["partial"] != JsonPrimitive(true) && root["interrupted"] != JsonPrimitive(true) && root["completed"] != JsonPrimitive(false)); root.string("output") }
        val output = root.optionalString("output"); require((output?.length ?: 0) <= ContractLimits.MAX_MESSAGE_CHARACTERS)
        // A server may resolve a compression lineage to a new session id. Keep the stable original
        // mapping; the server follows that lineage on the next native-session request.
        root.optionalString("session_id")?.let(::safeId)
        val approval = if (state == RunState.AWAITING_APPROVAL) approval(run, root["approval"]!!.jsonObject) else null
        return run.copy(state = if (run.state == RunState.STOP_REQUESTED && !state.isTerminal) RunState.STOP_REQUESTED else state,
            partialText = if (state.isTerminal && output != null) output else run.partialText, approval = approval,
            needsReconciliation = state == RunState.UNKNOWN_OUTCOME,
            error = if (state == RunState.FAILED) AppError("hermes", "run", "REMOTE_RUN_FAILED", "Hermes reported that this run did not complete", requestId = run.requestId) else null,
            updatedAtEpochMillis = maxOf(run.updatedAtEpochMillis, now()))
    }
}
