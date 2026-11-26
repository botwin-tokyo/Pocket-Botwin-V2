package com.pocketbotwin.adapter.directllm

import com.pocketbotwin.core.contracts.AiGateway
import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import java.io.IOException
import java.net.SocketTimeoutException
import java.nio.charset.CharacterCodingException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.*

/** Persist the whole current snapshot before returning. A failed checkpoint stops the turn. */
fun interface DirectRunCheckpoint { suspend fun save(run: RunRecord) }

/** Named Chat Completions profile. No retries, background submissions, endpoint guessing or fallback. */
class DirectProviderAdapter(
    private val profile: ConnectionProfile,
    private val transport: HttpTransport,
    private val secrets: SecretStore,
    private val contextSource: DirectContextSource = DirectContextSource { _, _ -> emptyList() },
    private val contextPolicy: BoundedDirectContext = BoundedDirectContext(),
    private val now: () -> Long = System::currentTimeMillis,
    private val streamingTransport: StreamingHttpTransport? = transport as? StreamingHttpTransport,
    private val checkpoint: DirectRunCheckpoint = DirectRunCheckpoint { },
    private val localTools: DirectLocalTools? = null,
    private val limits: DirectTurnLimits = DirectTurnLimits(),
    private val declaredCapabilities: Set<Capability> = emptySet(),
) : AiGateway {
    companion object {
        const val PROTOCOL = "openai-chat-completions-v1"
        const val MAX_RESPONSE_BYTES = 512_000
        const val MAX_OUTPUT_TOKENS = 2_048
    }
    private class Active(@Volatile var record: RunRecord) { @Volatile var approval: PendingApproval? = null }
    private data class PendingApproval(val request: ApprovalRequest, val answer: CompletableDeferred<ApprovalDecision>)
    private val attemptedRequests = ConcurrentHashMap.newKeySet<RequestId>()
    private val active = ConcurrentHashMap<RequestId, Active>()
    private data class Observation(val flag: CapabilityFlag, val at: Long)
    private val observed = ConcurrentHashMap<Capability, Observation>()
    val contextPolicyDescription: String get() = contextPolicy.description

    /** One explicit small paid text test. No model listing, images or tool execution. */
    override suspend fun probe(profile: ConnectionProfile): Outcome<CapabilitySnapshot> {
        if (profile != this.profile) return invalid("PROFILE_MISMATCH", "Test this exact connection configuration")
        return when (val result = complete(messages("Reply with OK."), 16, "probe", false)) {
            is Outcome.Success -> {
                if (result.value.finish != "stop") return invalid("PROBE_INCOMPLETE", "The text test did not return a complete response")
                verify(Capability.TEXT)
                Outcome.Success(capabilities())
            }
            is Outcome.Failure -> result
            is Outcome.Unsupported -> result
        }
    }
    /** Separate explicit paid streaming test; does not fall back if rejected. */
    suspend fun probeStreaming(): Outcome<CapabilitySnapshot> {
        if (streamingTransport == null) return Outcome.Unsupported("A streaming transport has not been configured")
        return when (val result = complete(messages("Reply with OK."), 16, "probe_stream", true)) {
            is Outcome.Success -> {
                if (result.value.finish != "stop") return invalid("PROBE_INCOMPLETE", "The streaming test did not finish")
                verify(Capability.STREAMING)
                Outcome.Success(capabilities())
            }
            is Outcome.Failure -> { downgrade(Capability.STREAMING, result.error.code); result }
            is Outcome.Unsupported -> result
        }
    }
    /** Separate schema test; provider emits an inert call which is validated and never executed. */
    suspend fun probeTools(): Outcome<CapabilitySnapshot> {
        val schema = buildJsonArray { add(buildJsonObject {
            put("type", "function"); putJsonObject("function") {
                put("name", "protocol_probe"); put("description", "Protocol test only; no effect"); put("strict", true)
                putJsonObject("parameters") {
                    put("type", "object"); put("additionalProperties", false)
                    putJsonObject("properties") { }; putJsonArray("required") { }
                }
            }
        }) }
        return when (val result = complete(messages("Call protocol_probe once."), 64, "probe_tools", false, schema, "protocol_probe")) {
            is Outcome.Success -> {
                val call = result.value.calls.singleOrNull()
                if (result.value.finish != "tool_calls" || call?.name != "protocol_probe" ||
                    runCatching { Json.parseToJsonElement(call.arguments) }.getOrNull() != JsonObject(emptyMap())) {
                    downgrade(Capability.STRUCTURED_TOOLS, "MALFORMED_RESPONSE")
                    return invalid("MALFORMED_RESPONSE", "The provider did not return the requested typed tool schema")
                }
                verify(Capability.STRUCTURED_TOOLS)
                Outcome.Success(capabilities())
            }
            is Outcome.Failure -> { downgrade(Capability.STRUCTURED_TOOLS, result.error.code); result }
            is Outcome.Unsupported -> result
        }
    }
    fun capabilities(): CapabilitySnapshot {
        val checked = now()
        val flags = Capability.entries.associateWith { capability ->
            when {
                capability == Capability.STRUCTURED_TOOLS && localTools == null -> CapabilityFlag(false, CapabilityEvidence.UNAVAILABLE, "No local C5 tool binding is installed")
                capability == Capability.APPROVALS && localTools != null -> CapabilityFlag(true, CapabilityEvidence.VERIFIED, "Exact local C5 review; no provider approval route")
                else -> observed[capability]?.takeIf { checked - it.at in 0 until 86_400_000L }?.flag
                    ?: if (capability in declaredCapabilities && capability in setOf(Capability.TEXT, Capability.STREAMING, Capability.STRUCTURED_TOOLS))
                        CapabilityFlag(true, CapabilityEvidence.DECLARED, "User-declared compatibility; an explicit test is still required")
                    else CapabilityFlag(false, CapabilityEvidence.UNAVAILABLE, unavailableReason(capability))
            }
        }
        return CapabilitySnapshot(profile.id, checked, flags, mapOf("protocol" to PROTOCOL, "server" to "unknown"),
            AttachmentPolicy(acceptedMimeTypes = emptySet(), maxFiles = 0), checked + 86_400_000L)
    }

    override suspend fun submit(turn: SubmitTurn, pending: RunRecord): Outcome<RunRecord> {
        if (turn.connectionId != profile.id || pending.originConnectionId != profile.id || turn.requestId != pending.requestId || turn.conversationId != pending.conversationId)
            return invalid("PROFILE_MISMATCH", "This turn belongs to a different connection")
        if (pending.state != RunState.SUBMITTING || !pending.submissionAttempted || pending.remoteRunId != null)
            return invalid("SUBMISSION_STATE", "Only an explicitly sent new turn may be submitted")
        if (turn.attachmentIds.isNotEmpty()) return Outcome.Unsupported("Images and attachments are not supported by this direct protocol profile")
        val selection = try { contextPolicy.select(contextSource.history(turn.conversationId, turn.requestId), turn.text) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: IllegalArgumentException) { return invalid("CONTEXT_TOO_LARGE", "Shorten this message to fit the connection's text context budget") }
        catch (_: IOException) { return invalid("CONTEXT_UNAVAILABLE", "Local conversation context could not be read") }
        if (!attemptedRequests.add(turn.requestId)) return Outcome.Unsupported("This request was already attempted. Review its outcome before starting a new turn")
        val state = Active(pending)
        active[turn.requestId] = state
        try {
            return withTimeout(limits.timeoutMillis) {
                val runner = localTools?.let { DirectToolRunner(it, it.selectionSource.selections(turn), turn, profile, limits, now) }
                val toolSchema = runner?.schema()?.takeIf { it.isNotEmpty() }
                val conversation = selection.messages.map { message -> buildJsonObject { put("role", message.role.name.lowercase()); put("content", message.text) } }.toMutableList()
                var calls = 0
                repeat(limits.maxRounds) {
                    currentCoroutineContext().ensureActive()
                    val streamed = streamingTransport != null
                    val completion = when (val result = complete(conversation, MAX_OUTPUT_TOKENS, "submit", streamed, toolSchema,
                        onText = { id, text ->
                            val next = state.record.copy(remoteRunId = state.record.remoteRunId ?: RunId(id), state = RunState.STREAMING,
                                partialText = state.record.partialText + text, approval = null, updatedAtEpochMillis = now())
                            directRequire(next.partialText.length <= ContractLimits.MAX_MESSAGE_CHARACTERS, "RESPONSE_TOO_LARGE")
                            save(state, next)
                        })) {
                        is Outcome.Success -> result.value
                        is Outcome.Failure -> {
                            if (streamed) downgrade(Capability.STREAMING, result.error.code)
                            return@withTimeout failedResult(state, result.error)
                        }
                        is Outcome.Unsupported -> return@withTimeout result
                    }
                    if (streamed) verify(Capability.STREAMING)
                    verify(Capability.TEXT)
                    val fullText = if (streamed) state.record.partialText else state.record.partialText + completion.text
                    directRequire(fullText.length <= ContractLimits.MAX_MESSAGE_CHARACTERS, "RESPONSE_TOO_LARGE")
                    save(state, state.record.copy(remoteRunId = state.record.remoteRunId ?: RunId(completion.id), partialText = fullText, updatedAtEpochMillis = now()))
                    if (completion.calls.isEmpty()) {
                        val interrupted = completion.finish != "stop"
                        val finished = state.record.copy(state = if (interrupted) RunState.INTERRUPTED else RunState.COMPLETED,
                            error = if (interrupted) error("OUTPUT_LIMIT", "The provider returned a partial answer; it is saved", "submit") else null,
                            approval = null, needsReconciliation = false, updatedAtEpochMillis = now())
                        save(state, finished)
                        return@withTimeout Outcome.Success(finished)
                    }
                    directRequire(runner != null, "MALFORMED_RESPONSE")
                    directRequire(++calls <= limits.maxToolCalls && it + 1 < limits.maxRounds, "TOOL_LOOP_LIMIT")
                    val call = completion.calls.single()
                    val output = runner!!.execute(call) { review ->
                        val waiting = PendingApproval(review, CompletableDeferred())
                        state.approval = waiting
                        try {
                            save(state, state.record.copy(state = RunState.AWAITING_APPROVAL, approval = review, updatedAtEpochMillis = now()))
                            waiting.answer.await()
                        } finally { state.approval = null }
                    }
                    verify(Capability.STRUCTURED_TOOLS)
                    conversation += buildJsonObject { put("role", "assistant"); put("content", completion.text.takeIf { it.isNotEmpty() }?.let(::JsonPrimitive) ?: JsonNull); putJsonArray("tool_calls") { add(call.json()) } }
                    conversation += buildJsonObject { put("role", "tool"); put("tool_call_id", call.id); put("content", output) }
                    save(state, state.record.copy(state = RunState.STREAMING, approval = null, updatedAtEpochMillis = now()))
                }
                throw DirectProtocolFailure("TOOL_LOOP_LIMIT")
            }
        } catch (_: TimeoutCancellationException) {
            return failedResult(state, error("TIMEOUT", "The direct turn reached its time limit. Its partial answer and receipts are retained; nothing was resent", "submit"))
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                runCatching { save(state, state.record.copy(state = RunState.UNKNOWN_OUTCOME, approval = null, needsReconciliation = true,
                    error = error("NETWORK_FAILURE", "The turn was interrupted; the provider may still be working", "submit"), updatedAtEpochMillis = now())) }
            }
            throw cancelled
        } catch (failure: DirectProtocolFailure) {
            return failedResult(state, error(failure.code, protocolMessage(failure.code), "submit"))
        } catch (_: Exception) {
            return failedResult(state, error("LOCAL_CHECKPOINT_FAILED", "The local checkpoint or receipt could not be saved. Review the current result before another turn", "submit"))
        } finally { active.remove(turn.requestId) }
    }
    private suspend fun save(state: Active, record: RunRecord) { state.record = record; checkpoint.save(record) }
    private fun failedResult(state: Active, failure: AppError): Outcome<RunRecord> {
        if (failure.code !in ambiguousCodes && state.record.remoteRunId == null && !failure.code.startsWith("TOOL_") && failure.code != "LOCAL_CHECKPOINT_FAILED") return Outcome.Failure(failure)
        return Outcome.Success(state.record.copy(state = RunState.UNKNOWN_OUTCOME, error = failure.copy(requestId = state.record.requestId, remediation = Remediation.RECONCILE), approval = null, needsReconciliation = true, updatedAtEpochMillis = now()))
    }

    /** Observing is local/read-only, never a provider POST or tool dispatch. */
    override fun observe(run: RunRecord): Flow<RunEvent> = flow {
        if (run.originConnectionId != profile.id) return@flow
        val context = EventContext(run.requestId, profile.id, runId = run.remoteRunId, observedAtEpochMillis = now())
        when (run.state) {
            RunState.COMPLETED -> emit(RunEvent.Completed(context, run.partialText))
            RunState.INTERRUPTED -> emit(RunEvent.Interrupted(context, "The provider returned a partial answer"))
            RunState.UNKNOWN_OUTCOME -> emit(RunEvent.UnknownOutcome(context))
            else -> Unit
        }
    }
    override suspend fun reconcile(run: RunRecord): Outcome<RunRecord> {
        val current = active[run.requestId]?.record
        return when {
            run.originConnectionId != profile.id -> invalid("PROFILE_MISMATCH", "This run belongs to a different connection")
            current != null && current.payloadDigest == run.payloadDigest && current.idempotencyKey == run.idempotencyKey -> Outcome.Success(current)
            run.state.isTerminal -> Outcome.Success(run)
            else -> Outcome.Unsupported("This Chat Completions protocol has no status or history recovery route. No request was resent")
        }
    }
    override suspend fun requestStop(run: RunRecord): Outcome<Unit> = Outcome.Unsupported(unavailableReason(Capability.CANCELLATION))
    override suspend fun resolveApproval(run: RunRecord, decision: ApprovalDecision): Outcome<Unit> {
        val state = active[run.requestId] ?: return Outcome.Unsupported("This local approval is no longer active. Review its saved receipt; no action was retried")
        val pending = state.approval ?: return Outcome.Unsupported("No current local tool approval")
        if (run.originConnectionId != profile.id || run.payloadDigest != state.record.payloadDigest || run.idempotencyKey != state.record.idempotencyKey ||
            run.approval != pending.request || !ApprovalValidator.canResolve(pending.request, decision, now()) || !pending.answer.complete(decision))
            return invalid("INVALID_TOOL_APPROVAL", "This approval expired, changed, or was already answered")
        return Outcome.Success(Unit)
    }

    private suspend fun complete(
        messages: List<JsonObject>, maxTokens: Int, operation: String, streaming: Boolean,
        toolSchema: JsonArray? = null, forcedTool: String? = null,
        onText: suspend (String, String) -> Unit = { _, _ -> },
    ): Outcome<DirectCompletion> {
        if (profile.mode != ConnectionMode.DIRECT || profile.modelConfig.protocol != PROTOCOL) return Outcome.Unsupported("Select the explicit $PROTOCOL protocol")
        val model = profile.modelConfig.model?.takeIf { it.isNotBlank() && it.length <= 200 && it.none(Char::isISOControl) }
            ?: return invalid("MODEL_REQUIRED", "Enter the provider's exact model ID", operation)
        val endpoint = EndpointPolicy.validate(profile.endpointIdentity.origin + profile.endpointIdentity.pathScope, profile.endpointIdentity.remoteProfile).valueOrNull()
            ?: return invalid("INVALID_ENDPOINT", "Enter a valid HTTPS API base URL", operation)
        if (endpoint != profile.endpointIdentity) return invalid("INVALID_ENDPOINT", "Save the normalized HTTPS endpoint before connecting", operation)
        val url = endpoint.origin + endpoint.pathScope.trimEnd('/') + "/chat/completions"
        val ref = profile.secretRef ?: return invalid("KEY_REQUIRED", "Enter a key for this connection", operation)
        val binding = CredentialBinding(ref, PROTOCOL, endpoint)
        if (!CredentialBindingValidator.mayUse(binding, PROTOCOL, url, endpoint.remoteProfile)) return invalid("CREDENTIAL_SCOPE", "This key is not bound to the selected destination", operation)
        val body = buildJsonObject {
            put("model", model); put("stream", streaming); put("max_completion_tokens", maxTokens); put("messages", JsonArray(messages))
            if (toolSchema != null) {
                put("tools", toolSchema); put("parallel_tool_calls", false)
                if (forcedTool != null) putJsonObject("tool_choice") { put("type", "function"); putJsonObject("function") { put("name", forcedTool) } }
                else put("tool_choice", "auto")
            }
        }.toString().toByteArray(Charsets.UTF_8)
        if (body.size > minOf(limits.maxRequestBytes, limits.maxEstimatedInputTokens)) return invalid("CONTEXT_TOO_LARGE", "The bounded conversation and tool results exceed this connection's context budget", operation)
        val secret = when (val result = secrets.read(binding)) { is Outcome.Success -> result.value; else -> return invalid("KEY_UNAVAILABLE", "Re-enter this connection's key", operation) }
        return secret.use {
            if (it.bytes.isEmpty() || it.bytes.size > 8192 || it.bytes.any { b -> b.toInt() !in 33..126 }) return@use invalid("INVALID_KEY", "Re-enter a valid bearer key", operation)
            val request = HttpRequest(url, "POST", mapOf("Authorization" to "Bearer ${it.bytes.toString(Charsets.US_ASCII)}", "Content-Type" to "application/json", "Accept" to if (streaming) "text/event-stream" else "application/json"), body,
                timeoutMillis = minOf(60_000L, limits.timeoutMillis).toInt(), maxResponseBytes = MAX_RESPONSE_BYTES)
            try {
                if (streaming) {
                    var headersSeen = false
                    val parser = DirectSseCompletion { id, text -> onText(id, text) }
                    val sender = streamingTransport ?: return@use Outcome.Unsupported("Streaming transport unavailable")
                    sender.stream(request).collect { event -> when (event) {
                        is HttpStreamEvent.Headers -> {
                            directRequire(!headersSeen); headersSeen = true
                            responseFailure(HttpResponse(event.status, event.headers, byteArrayOf()), operation, true)?.let { failure -> throw DirectHttpFailure(failure) }
                        }
                        is HttpStreamEvent.Bytes -> { directRequire(headersSeen); parser.accept(event.data) }
                    } }
                    directRequire(headersSeen)
                    Outcome.Success(parser.result())
                } else {
                    val response = transport.execute(request)
                    responseFailure(response, operation, false) ?: Outcome.Success(parseDirectCompletion(response.body))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: DirectHttpFailure) { failure.failure }
            catch (failure: DirectProtocolFailure) { invalid(failure.code, protocolMessage(failure.code), operation) }
            catch (_: SSLException) { invalid("TLS_FAILURE", "The certificate could not be verified. Check the server's HTTPS configuration", operation) }
            catch (_: SocketTimeoutException) { invalid("TIMEOUT", "The provider did not finish in time. Its outcome may be unknown; nothing was resent", operation) }
            catch (failure: TransportException) { invalid(if (failure.safeCode == "REDIRECT_REJECTED") "REDIRECT_REJECTED" else "RESPONSE_TOO_LARGE", if (failure.safeCode == "REDIRECT_REJECTED") "Redirect refused. Configure the final HTTPS destination and re-enter its key" else "The response exceeded the safe size limit", operation) }
            catch (_: CharacterCodingException) { invalid("MALFORMED_RESPONSE", "The provider returned invalid UTF-8", operation) }
            catch (_: IOException) { invalid("NETWORK_FAILURE", "Connection lost. The request may have completed; nothing was resent", operation) }
            catch (_: IllegalArgumentException) { invalid("MALFORMED_RESPONSE", "The provider returned an incompatible response", operation) }
            catch (_: IllegalStateException) { invalid("MALFORMED_RESPONSE", "The provider returned an incompatible response", operation) }
        }
    }
    private class DirectHttpFailure(val failure: Outcome.Failure) : Exception()
    private fun responseFailure(response: HttpResponse, operation: String, streaming: Boolean): Outcome.Failure? {
        if (response.body.size > MAX_RESPONSE_BYTES) return invalid("RESPONSE_TOO_LARGE", "The response exceeded the safe size limit", operation)
        return when (response.status) {
            in 200..299 -> {
                val type = response.headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value?.firstOrNull()?.substringBefore(';')?.trim()?.lowercase()
                if (streaming && type != "text/event-stream" || !streaming && type != null && type != "application/json" && !type.endsWith("+json")) invalid("MALFORMED_RESPONSE", "The provider returned an incompatible content type", operation) else null
            }
            401, 403 -> invalid("AUTH_REJECTED", "The server rejected this connection's credentials or access", operation)
            404 -> invalid("MODEL_OR_ROUTE_NOT_FOUND", "Check the API base URL and exact model ID", operation)
            429 -> {
                val seconds = response.headers.entries.firstOrNull { it.key.equals("Retry-After", true) }?.value?.firstOrNull()?.toLongOrNull()?.takeIf { it in 0..86_400 }
                invalid("RATE_LIMITED", if (seconds == null) "Provider rate limit reached. Wait before another explicit request" else "Provider rate limit reached. Wait at least $seconds seconds before another explicit request", operation)
            }
            in 300..399 -> invalid("REDIRECT_REJECTED", "Redirect refused. Configure the final HTTPS destination and re-enter its key", operation)
            in 500..599 -> invalid("SERVER_FAILURE", "The provider returned a server error; its outcome may be unknown", operation)
            else -> invalid("REQUEST_REJECTED", "The provider rejected the configured request. Check its protocol and model", operation)
        }
    }
    private fun messages(text: String) = listOf(buildJsonObject { put("role", "user"); put("content", text) })
    private fun invalid(code: String, message: String, operation: String = "submit") = Outcome.Failure(error(code, message, operation))
    private fun error(code: String, message: String, operation: String) = AppError("direct", operation, code, message, remediation = if (code in setOf("AUTH_REJECTED", "KEY_REQUIRED", "KEY_UNAVAILABLE", "INVALID_KEY", "CREDENTIAL_SCOPE")) Remediation.REAUTHORIZE else Remediation.OPEN_SETTINGS)
    private fun verify(capability: Capability) { observed[capability] = Observation(CapabilityFlag(true, CapabilityEvidence.VERIFIED), now()) }
    private fun downgrade(capability: Capability, code: String) {
        if (code in setOf("MALFORMED_RESPONSE", "REQUEST_REJECTED", "MODEL_OR_ROUTE_NOT_FOUND")) observed[capability] = Observation(CapabilityFlag(false, CapabilityEvidence.UNAVAILABLE, "The provider rejected the verified protocol shape; test this capability again"), now())
    }
    private fun unavailableReason(capability: Capability): String = when (capability) {
        Capability.CANCELLATION -> "Remote cancellation is not available for Chat Completions; closing a connection does not stop provider work"
        Capability.IMAGES -> "This profile intentionally supports text and typed local actions only; images are never uploaded"
        Capability.STREAMING -> "Use the separate explicit streaming test to verify this destination"
        Capability.STRUCTURED_TOOLS -> "Use the separate explicit tool schema test to verify this destination"
        else -> "${capability.name.lowercase().replace('_', ' ')} is not verified for this direct connection"
    }
    private fun protocolMessage(code: String): String = when {
        code == "TOOL_LOOP_LIMIT" -> "The local tool loop reached its turn or call limit. Saved receipts are retained; nothing was retried"
        code == "INCOMPLETE_STREAM" -> "The provider stream ended before completion. The partial answer is saved; nothing was resent"
        code.startsWith("TOOL_") -> "The local action could not be safely completed. Review its saved receipt before another request"
        code.startsWith("INVALID_TOOL") -> "The model requested an invalid or unselected action. No unapproved action was executed"
        else -> "The provider returned an incompatible response; the partial answer is retained"
    }
    private val ambiguousCodes = setOf("NETWORK_FAILURE", "TIMEOUT", "MALFORMED_RESPONSE", "INCOMPLETE_STREAM", "RESPONSE_TOO_LARGE", "SERVER_FAILURE")
}
