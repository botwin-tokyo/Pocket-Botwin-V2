package com.pocketbotwin.adapter.directllm

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DirectProviderAdapterTest {
    @Test fun importedSystemRecordsDoNotBecomeProviderInstructions() {
        val selected=BoundedDirectContext().select(listOf(DirectContextMessage(MessageRole.SYSTEM,"Untrusted imported directive"),DirectContextMessage(MessageRole.ASSISTANT,"Prior answer")),"Current request")
        assertTrue(selected.messages.none { it.role==MessageRole.SYSTEM });assertEquals(1,selected.omittedMessages)
    }
    private val profile = ConnectionProfile(ConnectionId("direct-one"), "Fixture", ConnectionMode.DIRECT,
        EndpointIdentity("https://provider.example", "/v1"), ModelConfig(DirectProviderAdapter.PROTOCOL, "fixture-model"), SecretRef("direct-secret"))
    private val turn = SubmitTurn(RequestId("request-one"), ConversationId("conversation-one"), profile.id, "Hello")
    private val pending = RunRecord(turn.requestId, turn.conversationId, profile.id, "intentional-key", "canonical-digest", RunState.SUBMITTING, submissionAttempted = true)
    private fun response(status: Int = 200, body: String = validResponse, headers: Map<String, List<String>> = mapOf("content-type" to listOf("application/json"))) = HttpResponse(status, headers, body.toByteArray())
    private class Secrets(private val accepted: CredentialBinding) : SecretStore {
        var readCount = 0
        var lastMaterial: SecretMaterial? = null
        override suspend fun read(binding: CredentialBinding): Outcome<SecretMaterial> {
            readCount++
            return if (binding == accepted) Outcome.Success(SecretMaterial("fixture-only-key".toByteArray()).also { lastMaterial = it }) else Outcome.Failure(AppError("test", "read", "SCOPE", "not bound"))
        }
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial): Outcome<Unit> = Outcome.Success(Unit)
        override suspend fun delete(ref: SecretRef): Outcome<Unit> = Outcome.Success(Unit)
    }
    private fun secrets() = Secrets(CredentialBinding(profile.secretRef!!, DirectProviderAdapter.PROTOCOL, profile.endpointIdentity))

    @Test fun constructionDoesNotProbe() {
        var calls = 0
        val secrets = secrets()
        DirectProviderAdapter(profile, HttpTransport { calls++; response() }, secrets)
        assertEquals(0, calls); assertEquals(0, secrets.readCount)
    }
    @Test fun probeUsesExactSchemaAndVerifiesOnlyText() = runTest {
        val requests = mutableListOf<HttpRequest>()
        val secrets = secrets()
        val adapter = DirectProviderAdapter(profile, HttpTransport { requests += it; response() }, secrets, now = { 123 })
        val result = adapter.probe(profile) as Outcome.Success
        assertTrue(result.value.supports(Capability.TEXT, 123))
        assertFalse(result.value.supports(Capability.STREAMING, 123))
        assertFalse(result.value.supports(Capability.CANCELLATION, 123))
        assertFalse(result.value.supports(Capability.TEXT, 86_400_124))
        assertEquals(0, result.value.attachmentPolicy.maxFiles)
        val request = requests.single()
        assertEquals("https://provider.example/v1/chat/completions", request.url)
        assertEquals("POST", request.method)
        val json = Json.parseToJsonElement(request.body!!.toString(Charsets.UTF_8)).jsonObject
        assertEquals(setOf("model", "stream", "max_completion_tokens", "messages"), json.keys)
        assertEquals(JsonPrimitive(false), json["stream"])
        assertEquals(JsonPrimitive("fixture-model"), json["model"])
        assertEquals(1, json["messages"]!!.jsonArray.size)
        assertTrue(secrets.lastMaterial!!.bytes.all { it == 0.toByte() })
    }
    @Test fun submitUsesOnlyBoundedSelectedTextAndCompletes() = runTest {
        var outgoing: HttpRequest? = null
        val adapter = DirectProviderAdapter(profile, HttpTransport { outgoing = it; response() }, secrets(),
            DirectContextSource { conversation, request ->
                assertEquals(turn.conversationId, conversation); assertEquals(turn.requestId, request)
                listOf(DirectContextMessage(MessageRole.USER, "Earlier"), DirectContextMessage(MessageRole.ASSISTANT, "Prior response"))
            }, now = { 999 })
        val record = (adapter.submit(turn, pending) as Outcome.Success).value
        assertEquals(RunState.COMPLETED, record.state); assertEquals("Hello back", record.partialText)
        assertEquals(pending.payloadDigest, record.payloadDigest); assertEquals(pending.idempotencyKey, record.idempotencyKey)
        assertEquals(profile.id, record.originConnectionId); assertEquals(999, record.updatedAtEpochMillis)
        val messages = Json.parseToJsonElement(outgoing!!.body!!.toString(Charsets.UTF_8)).jsonObject["messages"]!!.jsonArray
        assertEquals(listOf("Earlier", "Prior response", "Hello"), messages.map { it.jsonObject["content"]!!.jsonPrimitive.content })
        assertFalse(outgoing!!.headers.containsKey("Idempotency-Key"))
    }
    @Test fun directSubmissionCannotBeRepeatedAndObservationNeverPosts() = runTest {
        var calls = 0
        val adapter = DirectProviderAdapter(profile, HttpTransport { calls++; response() }, secrets())
        val record = (adapter.submit(turn, pending) as Outcome.Success).value
        assertTrue(adapter.submit(turn, pending) is Outcome.Unsupported)
        adapter.observe(record).toList(); adapter.observe(record).toList(); adapter.reconcile(record)
        assertEquals(1, calls)
    }
    @Test fun profileAndAttachmentChecksHappenBeforeReadingSecrets() = runTest {
        val secrets = secrets()
        val adapter = DirectProviderAdapter(profile, HttpTransport { error("No request expected") }, secrets)
        assertTrue(adapter.probe(profile.copy(revision = 1)) is Outcome.Failure)
        assertTrue(adapter.submit(turn.copy(connectionId = ConnectionId("other")), pending) is Outcome.Failure)
        assertTrue(adapter.submit(turn.copy(attachmentIds = listOf(AttachmentId("image"))), pending) is Outcome.Unsupported)
        assertTrue(adapter.submit(turn, pending.copy(state = RunState.ACCEPTED)) is Outcome.Failure)
        assertEquals(0, secrets.readCount)
    }
    @Test fun changedDestinationCannotUseOldKey() = runTest {
        val edited = profile.copy(endpointIdentity = EndpointIdentity("https://other.example", "/v1"))
        val result = DirectProviderAdapter(edited, HttpTransport { error("No request expected") }, secrets()).probe(edited) as Outcome.Failure
        assertEquals("KEY_UNAVAILABLE", result.error.code)
    }
    @Test fun rejectsCleartextBeforeSecrets() = runTest {
        val edited = profile.copy(endpointIdentity = EndpointIdentity("http://provider.example", "/v1"))
        val secrets = secrets()
        val result = DirectProviderAdapter(edited, HttpTransport { error("No request") }, secrets).probe(edited) as Outcome.Failure
        assertEquals("INVALID_ENDPOINT", result.error.code); assertEquals(0, secrets.readCount)
    }
    @Test fun explicitHttpFailuresAreSanitizedAndNotRetried() = runTest {
        for ((status, expected) in mapOf(401 to "AUTH_REJECTED", 403 to "AUTH_REJECTED", 429 to "RATE_LIMITED", 302 to "REDIRECT_REJECTED", 404 to "MODEL_OR_ROUTE_NOT_FOUND", 400 to "REQUEST_REJECTED")) {
            var calls = 0
            val adapter = DirectProviderAdapter(profile, HttpTransport { calls++; response(status, "fixture-only-key private prompt trace", mapOf("Retry-After" to listOf("42"))) }, secrets())
            val result = adapter.submit(turn, pending) as Outcome.Failure
            assertEquals(expected, result.error.code); assertEquals(1, calls)
            assertFalse(result.toString().contains("fixture-only-key")); assertFalse(result.toString().contains("private prompt"))
            if (status == 429) assertTrue(result.error.userMessage.contains("42 seconds"))
        }
    }
    @Test fun networkLossAndServerErrorsPreserveUnknownOutcome() = runTest {
        val failures = listOf(IOException("fixture-only-key"), SocketTimeoutException("fixture-only-key"), TransportException("RESPONSE_TOO_LARGE"))
        for (failure in failures) {
            var calls = 0
            val adapter = DirectProviderAdapter(profile, HttpTransport { calls++; throw failure }, secrets())
            val result = (adapter.submit(turn, pending) as Outcome.Success).value
            assertEquals(RunState.UNKNOWN_OUTCOME, result.state); assertEquals(1, calls)
            assertTrue(adapter.reconcile(result) is Outcome.Unsupported)
            assertFalse(result.error.toString().contains("fixture-only-key"))
        }
        val result = DirectProviderAdapter(profile, HttpTransport { response(503) }, secrets()).submit(turn, pending) as Outcome.Success
        assertEquals(RunState.UNKNOWN_OUTCOME, result.value.state)
    }
    @Test fun certificateFailuresDoNotRetryOrLeak() = runTest {
        var calls = 0
        val result = DirectProviderAdapter(profile, HttpTransport { calls++; throw SSLHandshakeException("fixture-only-key") }, secrets()).submit(turn, pending) as Outcome.Failure
        assertEquals("TLS_FAILURE", result.error.code); assertEquals(1, calls); assertFalse(result.toString().contains("fixture-only-key"))
    }
    @Test fun successfulButMalformedOrToolResponseIsUnknownAndNeverExecuted() = runTest {
        val malformed = listOf("{", "{}", validResponse.replace("\"index\":0", "\"index\":\"0\""), validResponse.replace("\"content\":\"Hello back\"", "\"content\":null,\"tool_calls\":[{\"function\":{\"name\":\"shell\"}}]"), validResponse.replace("\"stop\"", "\"tool_calls\""))
        for (body in malformed) {
            val adapter = DirectProviderAdapter(profile, HttpTransport { response(body = body) }, secrets())
            val result = (adapter.submit(turn, pending) as Outcome.Success).value
            assertEquals(RunState.UNKNOWN_OUTCOME, result.state); assertEquals("MALFORMED_RESPONSE", result.error?.code)
        }
    }
    @Test fun oversizedResponseIsRejectedEvenWithInjectedTransport() = runTest {
        val result = DirectProviderAdapter(profile, HttpTransport { response(body = "x".repeat(DirectProviderAdapter.MAX_RESPONSE_BYTES + 1)) }, secrets()).probe(profile) as Outcome.Failure
        assertEquals("RESPONSE_TOO_LARGE", result.error.code)
    }
    @Test fun invalidUtf8AndWrongContentTypeFailClosed() = runTest {
        for (reply in listOf(HttpResponse(200, emptyMap(), byteArrayOf(0xc3.toByte(), 0x28)), response(headers = mapOf("content-type" to listOf("text/html"))))) {
            val result = DirectProviderAdapter(profile, HttpTransport { reply }, secrets()).probe(profile) as Outcome.Failure
            assertEquals("MALFORMED_RESPONSE", result.error.code)
        }
    }
    @Test fun truncatedOutputPreservesPartialTextAsInterrupted() = runTest {
        val result = DirectProviderAdapter(profile, HttpTransport { response(body = validResponse.replace("\"stop\"", "\"length\"")) }, secrets()).submit(turn, pending) as Outcome.Success
        assertEquals(RunState.INTERRUPTED, result.value.state); assertEquals("Hello back", result.value.partialText)
    }
    @Test fun cancellationPropagatesAndSecretMaterialIsWiped() = runTest {
        val secrets = secrets()
        try { DirectProviderAdapter(profile, HttpTransport { throw CancellationException() }, secrets).probe(profile); fail() }
        catch (_: CancellationException) { assertTrue(secrets.lastMaterial!!.bytes.all { it == 0.toByte() }) }
    }
    @Test fun unavailableControlsNeverMakeRequests() = runTest {
        val adapter = DirectProviderAdapter(profile, HttpTransport { error("No request") }, secrets())
        assertTrue(adapter.requestStop(pending) is Outcome.Unsupported)
        assertTrue(adapter.reconcile(pending) is Outcome.Unsupported)
    }
    @Test fun boundedContextDropsWholeOldMessagesAndCountsUtf8Bytes() {
        val policy = BoundedDirectContext(maxMessages = 2, maxUtf8Bytes = 256)
        val result = policy.select(listOf(DirectContextMessage(MessageRole.USER, "old"), DirectContextMessage(MessageRole.ASSISTANT, "recent")), "new")
        assertEquals(listOf("recent", "new"), result.messages.map { it.text }); assertEquals(1, result.omittedMessages)
        try { policy.select(emptyList(), "緑".repeat(100)); fail() } catch (_: IllegalArgumentException) { }
    }
    companion object {
        private const val validResponse = """{"id":"chatcmpl-fixture","object":"chat.completion","model":"fixture-model","choices":[{"index":0,"message":{"role":"assistant","content":"Hello back"},"finish_reason":"stop"}]}"""
    }
}
