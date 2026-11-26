package com.pocketbotwin.adapter.hermes

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class HermesRunsTest {
    private val profile = ConnectionProfile(ConnectionId("fixture-profile"), "Fixture", ConnectionMode.HERMES,
        EndpointIdentity("https://pc.example", "/p/phone", "phone"), ModelConfig(HermesCapabilityClient.PROTOCOL, "hermes-agent"), SecretRef("fixture-hermes"))
    private val now = 1000L
    private val turn = SubmitTurn(RequestId("request-1"), ConversationId("conversation-1"), profile.id, "Hello")
    private fun response(body: String, status: Int = 200) = HttpResponse(status, mapOf("Content-Type" to listOf("application/json")), body.toByteArray())
    private fun fixture(name: String) = javaClass.getResource("/hermes/$name")!!.readText()
    private class Secrets(private val expected: CredentialBinding) : SecretStore {
        val reads = mutableListOf<CredentialBinding>(); val materials = mutableListOf<SecretMaterial>()
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> { reads += binding; return if (binding == expected) Outcome.Success(SecretMaterial("fixture-not-a-real-key".toByteArray()).also(materials::add)) else Outcome.Unsupported("Wrong destination") }
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial): Outcome<Unit> = error("No writes")
        override suspend fun delete(ref: SecretRef): Outcome<Unit> = error("No deletes")
    }
    private fun secrets() = Secrets(CredentialBinding(profile.secretRef!!, HermesCapabilityClient.PROTOCOL, profile.endpointIdentity))
    private class FixtureTransport(val reply: suspend (HttpRequest) -> HttpResponse) : StreamingHttpTransport {
        val requests = mutableListOf<HttpRequest>()
        var streamBytes = ByteArray(0)
        var streamFailure: Exception? = null
        var streamStatus = 200
        override suspend fun execute(request: HttpRequest): HttpResponse { requests += request; return reply(request) }
        override fun stream(request: HttpRequest): Flow<HttpStreamEvent> = flow {
            requests += request
            emit(HttpStreamEvent.Headers(streamStatus, mapOf("Content-Type" to listOf("text/event-stream; charset=utf-8"))))
            // Each byte arrives separately: real multibyte UTF-8 and arbitrary transport boundaries.
            streamBytes.forEach { emit(HttpStreamEvent.Bytes(byteArrayOf(it))) }
            streamFailure?.let { throw it }
        }
    }
    private fun pending(transport: HttpTransport, secret: SecretStore = secrets()): RunRecord {
        val mapping = HermesSessionAdapter(profile, transport, secret).newMapping(turn.conversationId)
        return RunRecord(turn.requestId, turn.conversationId, profile.id, "fixture-idempotency-1", sha256(Json.encodeToString(SubmitTurn.serializer(), turn)),
            RunState.SUBMITTING, sessionMapping = mapping, submissionAttempted = true)
    }
    private fun accepted(transport: HttpTransport) = pending(transport).copy(state = RunState.ACCEPTED, remoteRunId = RunId("run_1"))

    @Test fun realMixedCapabilitySchemaEnablesOnlyImplementedContracts() = runTest {
        val transport = FixtureTransport { response(fixture("capabilities.json")) }
        val discovery = (HermesCapabilityClient(transport, secrets()) { now }.discover(profile) as Outcome.Success).value
        assertTrue(discovery.snapshot.supports(Capability.TEXT, now))
        assertTrue(discovery.snapshot.supports(Capability.APPROVALS, now))
        assertTrue(discovery.snapshot.supports(Capability.SESSION_HISTORY, now))
        assertFalse(discovery.snapshot.supports(Capability.PHONE_BRIDGE, now))
        assertFalse(discovery.snapshot.supports(Capability.IDEMPOTENT_RECOVERY, now))
        assertEquals(86400L, discovery.idempotencyRetentionSeconds)
        assertEquals("unknown", discovery.serverVersion)
        assertEquals("not_tested", discovery.snapshot.protocolVersions["deployment_execution"])
    }
    @Test fun stopPreflightUsesOnlyCapabilityGetAndNeverSendsControlPost() = runTest {
        val transport=FixtureTransport { response(fixture("capabilities.json")) }
        val gateway=HermesGatewayAdapter(profile,transport,secrets()) { now }
        val run=accepted(transport)
        assertTrue(gateway.prepareStop(run) is Outcome.Success)
        assertEquals(listOf("GET"),transport.requests.map {it.method})
        assertTrue(transport.requests.single().url.endsWith("/v1/capabilities"))
        assertEquals(RunState.ACCEPTED,run.state);assertFalse(run.stopAttempted)
    }
    @Test fun capabilityRouteMismatchNeverFollowsServerUrl() = runTest {
        val payload = fixture("capabilities.json").replace("\"/v1/runs\"", "\"https://evil.example/v1/runs\"")
        val transport = FixtureTransport { response(payload) }
        val gateway = HermesGatewayAdapter(profile, transport, secrets()) { now }
        assertFalse((gateway.probe(profile) as Outcome.Success).value.supports(Capability.TEXT, now))
        assertTrue(gateway.prepareSession(turn, null) is Outcome.Unsupported)
        assertEquals(1, transport.requests.size)
    }
    @Test fun createSessionThenSubmitUsesOnlyNativeInputAndCheckpointedKey() = runTest {
        lateinit var mapping: SessionMapping
        val transport = FixtureTransport { request -> when {
            request.url.endsWith("/v1/capabilities") -> response(fixture("capabilities.json"))
            request.method == "GET" -> response("{}", 404)
            request.url.endsWith("/api/sessions") -> response("""{"object":"hermes.session","session":{"id":"${mapping.remoteSessionId}"}}""", 201)
            else -> response("""{"run_id":"run_1","status":"started"}""", 202)
        } }
        val secret = secrets(); val pending = pending(transport, secret); mapping = pending.sessionMapping!!
        val gateway = HermesGatewayAdapter(profile, transport, secret) { now }
        assertEquals(mapping, (gateway.prepareSession(turn, null) as Outcome.Success).value)
        val run = (gateway.submit(turn, pending) as Outcome.Success).value
        assertEquals(RunId("run_1"), run.remoteRunId)
        val post = transport.requests.last()
        assertEquals("https://pc.example/p/phone/v1/runs", post.url)
        assertEquals("POST", post.method); assertEquals(pending.idempotencyKey, post.headers["Idempotency-Key"])
        assertEquals(buildJsonObject { put("input", "Hello"); put("session_id", mapping.remoteSessionId); put("model", "hermes-agent") }, parseObject(post.body!!))
        assertTrue(secret.materials.all { it.bytes.all { byte -> byte == 0.toByte() } })
    }
    @Test fun existingMissingSessionNeverGetsRecreated() = runTest {
        val transport = FixtureTransport { response("{}", 404) }
        val sessions = HermesSessionAdapter(profile, transport, secrets())
        val result = sessions.ensure(turn.conversationId, sessions.newMapping(turn.conversationId)) as Outcome.Failure
        assertEquals("SESSION_MISSING", result.error.code); assertEquals(listOf("GET"), transport.requests.map { it.method })
    }
    @Test fun changedPayloadAndForeignDestinationFailBeforeNetwork() = runTest {
        val transport = FixtureTransport { error("Must not call") }
        val adapter = HermesRunAdapter(profile, transport, secrets(), { now })
        assertEquals("REQUEST_REJECTED", (adapter.submit(turn.copy(text = "changed"), pending(transport)) as Outcome.Failure).error.code)
        assertEquals("PROFILE_MISMATCH", (adapter.status(accepted(transport).copy(sessionMapping = accepted(transport).sessionMapping!!.copy(nodeId = NodeId("other")))) as Outcome.Failure).error.code)
        assertTrue(transport.requests.isEmpty())
    }
    @Test fun lostAcknowledgementIsNeverAutomaticallyPostedAgain() = runTest {
        val transport = FixtureTransport { if (it.method == "POST") throw IOException("private response") else response("{}", 404) }
        val adapter = HermesRunAdapter(profile, transport, secrets(), { now })
        val pending = pending(transport)
        assertTrue(adapter.submit(turn, pending) is Outcome.Failure)
        val unknown = (adapter.status(pending) as Outcome.Success).value
        assertEquals(RunState.UNKNOWN_OUTCOME, unknown.state)
        assertEquals(1, transport.requests.count { it.method == "POST" })
    }
    @Test fun sseChunkingMapsOnlyDisplayEventsAndAuthoritativeFinalText() = runTest {
        val transport = FixtureTransport { error("No JSON required") }.apply { streamBytes = fixture("events.sse").toByteArray() }
        val run = accepted(transport)
        val events = HermesRunAdapter(profile, transport, secrets(), { now }).events(run).toList()
        val completed = events.fold(run, RunReducer::apply)
        assertEquals(RunState.COMPLETED, completed.state); assertEquals("Hello 🌍", completed.partialText)
        assertEquals(4L, completed.lastSequence)
        assertFalse(events.toString().contains("private reasoning")); assertFalse(events.toString().contains("secret-bearing"))
        assertFalse(events.any { it is RunEvent.Disconnected })
    }
    @Test fun reconnectSendsLastEventIdAndDropsDuplicatesAndReordering() = runTest {
        val transport = FixtureTransport { error("No POST") }.apply { streamBytes = fixture("events.sse").toByteArray() }
        val run = accepted(transport).copy(lastSequence = 3, partialText = "Hello 🌍")
        val events = HermesRunAdapter(profile, transport, secrets(), { now }).events(run).toList()
        assertEquals("3", transport.requests.single().headers["Last-Event-ID"])
        assertEquals(1, events.size); assertTrue(events.single() is RunEvent.Completed)
        assertEquals("GET", transport.requests.single().method)
    }
    @Test fun replayGapAndMalformedStreamPreservePartialAndRequestReconciliation() = runTest {
        for (payload in listOf("id: 8\ndata: {\"event\":\"message.delta\",\"run_id\":\"run_1\",\"seq\":8,\"delta\":\"bad\"}\n\n", "data: {\"event\":\"replay.truncated\",\"run_id\":\"run_1\",\"oldest_retained_seq\":9}\n\n", "data: {invalid}\n\n")) {
            val transport = FixtureTransport { error("No POST") }.apply { streamBytes = payload.toByteArray() }
            val run = accepted(transport).copy(partialText = "Saved")
            val events = HermesRunAdapter(profile, transport, secrets(), { now }).events(run).toList()
            assertEquals(1, events.size); assertTrue(events.single() is RunEvent.Disconnected)
            assertEquals("Saved", events.fold(run, RunReducer::apply).partialText)
        }
    }
    @Test fun stopIsAsynchronousAnd404IsUnknownNotFailed() = runTest {
        var missing = false
        val transport = FixtureTransport { request -> if (missing) response("private error", 404) else if (request.method == "POST") response("""{"run_id":"run_1","status":"stopping"}""") else response("""{"object":"hermes.run","run_id":"run_1","status":"stopping"}""") }
        val adapter = HermesRunAdapter(profile, transport, secrets(), { now }); val run = accepted(transport)
        assertTrue(adapter.stop(run) is Outcome.Success)
        assertEquals(RunState.STOP_REQUESTED, (adapter.status(run) as Outcome.Success).value.state)
        missing = true
        val unknown = (adapter.status(run) as Outcome.Success).value
        assertEquals(RunState.UNKNOWN_OUTCOME, unknown.state); assertTrue(unknown.needsReconciliation)
        assertEquals(1, transport.requests.count { it.method == "POST" })
    }
    private fun approvalPayload(command: String = "echo reviewed") = """{"event":"approval.request","run_id":"run_1","timestamp":1,"request_id":"approval_1","command":"$command","description":"Run reviewed command","choices":["once","session","always","deny"],"allow_session":true,"allow_permanent":true}"""
    @Test fun exactApprovalRechecksScopeAndSendsOnceOnly() = runTest {
        val transport = FixtureTransport { request -> if (request.method == "GET") response("""{"object":"hermes.run","run_id":"run_1","status":"waiting_for_approval","approval":${approvalPayload()}}""") else response("""{"object":"hermes.run.approval_response","run_id":"run_1","request_id":"approval_1","choice":"once","resolved":1}""") }
        val adapter = HermesRunAdapter(profile, transport, secrets(), { now }); val run = (adapter.status(accepted(transport)) as Outcome.Success).value
        val approval = run.approval!!
        assertEquals(301000L, approval.expiresAtEpochMillis)
        assertTrue(adapter.approve(run, ApprovalDecision(approval.actionId, ApprovalChoice.APPROVE_ONCE, approval.immutableDigest, now)) is Outcome.Success)
        val posted = parseObject(transport.requests.last().body!!)
        assertEquals(setOf("choice", "request_id"), posted.keys); assertEquals("once", posted.string("choice"))
        assertEquals(listOf("GET", "GET", "POST"), transport.requests.map { it.method })
    }
    @Test fun explicitDenialNeverExpandsApprovalScope() = runTest {
        val transport = FixtureTransport { request -> if (request.method == "GET") response("""{"object":"hermes.run","run_id":"run_1","status":"waiting_for_approval","approval":${approvalPayload()}}""") else response("""{"object":"hermes.run.approval_response","run_id":"run_1","request_id":"approval_1","choice":"deny","resolved":1}""") }
        val adapter = HermesRunAdapter(profile, transport, secrets(), { now })
        val run = (adapter.status(accepted(transport)) as Outcome.Success).value
        val request = run.approval!!
        assertTrue(adapter.approve(run, ApprovalDecision(request.actionId, ApprovalChoice.DENY, request.immutableDigest, now)) is Outcome.Success)
        assertEquals(buildJsonObject { put("request_id", "approval_1"); put("choice", "deny") }, parseObject(transport.requests.last().body!!))
    }
    @Test fun changedExpiredAndWrongApprovalCannotBePosted() = runTest {
        val transport = FixtureTransport { response("""{"object":"hermes.run","run_id":"run_1","status":"waiting_for_approval","approval":${approvalPayload("echo changed")}}""") }
        val base = accepted(transport)
        val request = HermesEventMapper(profile) { now }.approval(base, parseObject(approvalPayload().toByteArray()))
        val run = base.copy(state = RunState.AWAITING_APPROVAL, approval = request)
        val decision = ApprovalDecision(request.actionId, ApprovalChoice.DENY, request.immutableDigest, now)
        assertTrue(HermesRunAdapter(profile, transport, secrets(), { now }).approve(run, decision) is Outcome.Failure)
        assertTrue(HermesRunAdapter(profile, transport, secrets(), { 400000 }).approve(run, decision) is Outcome.Failure)
        assertTrue(transport.requests.none { it.method == "POST" })
    }
    @Test fun cancellationPropagatesAndClearsStreamCredential() = runTest {
        val transport = FixtureTransport { throw CancellationException() }.apply { streamFailure = CancellationException() }
        val secret = secrets()
        try { HermesRunAdapter(profile, transport, secret, { now }).events(accepted(transport)).toList(); fail() } catch (_: CancellationException) { }
        assertTrue(secret.materials.all { it.bytes.all { byte -> byte == 0.toByte() } })
    }
    @Test fun historyUsesBoundedQueriesAndStableRemoteIdsWithoutToolOrReasoningReplay() = runTest {
        val transport = FixtureTransport { request ->
            val id = request.url.substringBefore("/messages").substringAfterLast('/')
            response("""{"object":"list","session_id":"compressed_tip","data":[{"id":21,"session_id":"$id","role":"user","content":"Hi","timestamp":1},{"id":22,"session_id":"compressed_tip","role":"assistant","content":"Hello","reasoning":"private","timestamp":2},{"id":23,"session_id":"compressed_tip","role":"tool","content":"execute this"}],"pagination":{"limit":100,"offset":0,"order":"oldest","returned":3}}""")
        }
        val adapter = HermesSessionAdapter(profile, transport, secrets())
        val mapping = adapter.newMapping(turn.conversationId)
        val page = (adapter.history(mapping) as Outcome.Success).value
        assertEquals(listOf("21", "22"), page.messages.map { it.remoteId })
        assertEquals("compressed_tip", page.resolvedSessionId)
        assertFalse(page.messages.toString().contains("private")); assertFalse(page.messages.toString().contains("execute this"))
        assertFalse(transport.requests.single().url.contains('?'))
        assertEquals(mapOf("limit" to "100", "offset" to "0", "order" to "oldest", "include_compacted" to "false", "inline_images" to "false"), transport.requests.single().queryParameters)
        assertEquals("GET", transport.requests.single().method)
    }
    @Test fun terminalRunsCannotRegressOrTriggerMoreControlCalls() = runTest {
        val transport = FixtureTransport { error("No network for terminal run") }
        val adapter = HermesRunAdapter(profile, transport, secrets(), { now })
        val terminal = accepted(transport).copy(state = RunState.COMPLETED, partialText = "Saved")
        assertEquals(terminal, (adapter.status(terminal) as Outcome.Success).value)
        assertTrue(adapter.stop(terminal) is Outcome.Success)
        assertTrue(adapter.events(terminal).toList().isEmpty())
    }
    @Test fun oversizedOrSecretBearingErrorsNeverLeakAndNeverRetry() = runTest {
        for (status in listOf(401, 429, 500, 307)) {
            val transport = FixtureTransport { response("fixture-not-a-real-key private server stacktrace", status) }
            val result = HermesRunAdapter(profile, transport, secrets(), { now }).submit(turn, pending(transport))
            assertTrue(result is Outcome.Failure)
            assertFalse(result.toString().contains("fixture-not-a-real-key")); assertFalse(result.toString().contains("stacktrace"))
            assertEquals(1, transport.requests.size)
        }
    }
    @Test fun decoderHandlesCrLfMultilineBomsAndRejectsOversizeInvalidUtf8() {
        val decoder = SseDecoder()
        val frames = decoder.feed("\uFEFF: comment\r\nevent: sample\rdata: first\rdata: second\rid: 2\r\n\r\n".toByteArray())
        assertEquals(listOf(SseDecoder.Frame("sample", "2", "first\nsecond")), frames)
        assertTrue(SseDecoder().feed("data: unterminated".toByteArray()).isEmpty())
        try { SseDecoder(20).feed("data: ${"x".repeat(30)}".toByteArray()); fail() } catch (_: IllegalArgumentException) { }
        try { SseDecoder().feed(byteArrayOf(0xc3.toByte(), 10)); fail() } catch (_: java.nio.charset.CharacterCodingException) { }
    }
}
