package com.pocketbotwin.adapter.directllm

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import java.io.IOException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DirectStreamingTest {
    private val profile = ConnectionProfile(ConnectionId("direct"), "Direct", ConnectionMode.DIRECT,
        EndpointIdentity("https://provider.example", "/v1"), ModelConfig(DirectProviderAdapter.PROTOCOL, "fixture-model"), SecretRef("key"))
    private val turn = SubmitTurn(RequestId("r"), ConversationId("c"), profile.id, "Hello")
    private val pending = RunRecord(turn.requestId, turn.conversationId, profile.id, "key", "digest", RunState.SUBMITTING, submissionAttempted = true)
    private val secrets = object : SecretStore {
        override suspend fun read(binding: CredentialBinding) = Outcome.Success(SecretMaterial("fixture-key".toByteArray()))
        override suspend fun store(binding: CredentialBinding, material: SecretMaterial) = Outcome.Success(Unit)
        override suspend fun delete(ref: SecretRef) = Outcome.Success(Unit)
    }
    private class Streaming(private val reply: (HttpRequest) -> Flow<HttpStreamEvent>) : StreamingHttpTransport {
        var posts = 0
        override suspend fun execute(request: HttpRequest): HttpResponse = error("Buffered request forbidden")
        override fun stream(request: HttpRequest): Flow<HttpStreamEvent> { posts++; return reply(request) }
    }
    private fun chunk(delta: JsonObject, finish: String? = null, id: String = "chatcmpl-stream") = buildJsonObject {
        put("id", id); put("object", "chat.completion.chunk"); put("created", 1); put("model", "fixture-model")
        putJsonArray("choices") { add(buildJsonObject { put("index", 0); put("delta", delta); put("finish_reason", finish?.let(::JsonPrimitive) ?: JsonNull) }) }
    }.toString()
    private fun textChunk(text: String) = chunk(buildJsonObject { put("content", text) })
    private fun streamBody(vararg frames: String) = frames.joinToString("") { "data: $it\r\n\r\n" }.toByteArray()
    private fun completeBody() = streamBody(chunk(buildJsonObject { put("role", "assistant"); put("content", "") }), textChunk("Héllo 🌿"), chunk(buildJsonObject { }, "stop"), "[DONE]")
    private fun response(body: ByteArray, bytesPerChunk: Int = 7): Flow<HttpStreamEvent> = flow {
        emit(HttpStreamEvent.Headers(200, mapOf("Content-Type" to listOf("text/event-stream; charset=utf-8"))))
        body.toList().chunked(bytesPerChunk).forEach { emit(HttpStreamEvent.Bytes(it.toByteArray())) }
    }
    @Test fun splitUtf8CrLfAndSseDeliverIncrementalCheckpoints() = runTest {
        val saves = mutableListOf<RunRecord>()
        val transport = Streaming { request ->
            val json = Json.parseToJsonElement(request.body!!.decodeToString()).jsonObject
            assertEquals(JsonPrimitive(true), json["stream"])
            assertEquals("text/event-stream", request.headers["Accept"])
            response(completeBody(), 1)
        }
        val adapter = DirectProviderAdapter(profile, transport, secrets, checkpoint = DirectRunCheckpoint { saves += it })
        val result = (adapter.submit(turn, pending) as Outcome.Success).value
        assertEquals("Héllo 🌿", result.partialText); assertEquals(RunState.COMPLETED, result.state)
        assertTrue(saves.any { it.state == RunState.STREAMING && it.partialText == "Héllo 🌿" })
        assertTrue(adapter.capabilities().supports(Capability.STREAMING, System.currentTimeMillis()))
        adapter.observe(result).toList(); adapter.reconcile(result)
        assertEquals(1, transport.posts)
    }
    @Test fun missingDoneAndNetworkLossRetainPartialWithoutResubmit() = runTest {
        for (throwIo in listOf(false, true)) {
            val transport = Streaming { flow {
                emitAll(response(streamBody(textChunk("partial"))))
                if (throwIo) throw IOException("secret private content")
            } }
            val adapter = DirectProviderAdapter(profile, transport, secrets)
            val result = (adapter.submit(turn, pending) as Outcome.Success).value
            assertEquals(RunState.UNKNOWN_OUTCOME, result.state); assertEquals("partial", result.partialText)
            assertEquals(if (throwIo) "NETWORK_FAILURE" else "INCOMPLETE_STREAM", result.error?.code)
            assertFalse(result.error.toString().contains("secret private")); assertEquals(1, transport.posts)
            assertTrue(adapter.submit(turn, pending) is Outcome.Unsupported)
        }
    }
    @Test fun rateLimitRejectsWithoutBodyOrRetry() = runTest {
        val transport = Streaming { flow {
            emit(HttpStreamEvent.Headers(429, mapOf("Retry-After" to listOf("8"))))
            error("Rejected body must never be read")
        } }
        val result = DirectProviderAdapter(profile, transport, secrets).submit(turn, pending) as Outcome.Failure
        assertEquals("RATE_LIMITED", result.error.code); assertTrue(result.error.userMessage.contains("8 seconds")); assertEquals(1, transport.posts)
    }
    @Test fun unsupportedImageNeverTouchesTransport() = runTest {
        val transport = Streaming { error("No image upload") }
        val result = DirectProviderAdapter(profile, transport, secrets).submit(turn.copy(attachmentIds = listOf(AttachmentId("selected-image"))), pending)
        assertTrue(result is Outcome.Unsupported); assertEquals(0, transport.posts)
    }
    @Test fun malformedFramesNeverBecomeSuccess() = runTest {
        val bodies = listOf(
            streamBody("{}", "[DONE]"),
            streamBody(textChunk("A"), chunk(buildJsonObject { }, "stop", "changed-id"), "[DONE]"),
            streamBody(textChunk("A"), "[DONE]"),
            streamBody(textChunk("A"), chunk(buildJsonObject { }, "stop"), textChunk("late"), "[DONE]"),
            streamBody(chunk(buildJsonObject { putJsonArray("tool_calls") { add(buildJsonObject { put("index", 1) }) } }, "tool_calls"), "[DONE]"),
        )
        bodies.forEach { body ->
            val transport = Streaming { response(body) }
            val result = (DirectProviderAdapter(profile, transport, secrets).submit(turn, pending) as Outcome.Success).value
            assertEquals(RunState.UNKNOWN_OUTCOME, result.state); assertEquals(1, transport.posts)
        }
    }
    @Test fun explicitStreamingProbeVerifiesOnlyAfterCompleteStream() = runTest {
        val transport = Streaming { response(completeBody()) }
        val adapter = DirectProviderAdapter(profile, transport, secrets)
        val result = adapter.probeStreaming() as Outcome.Success
        assertTrue(result.value.supports(Capability.STREAMING, System.currentTimeMillis()))
        assertFalse(result.value.supports(Capability.CANCELLATION, System.currentTimeMillis()))
        assertFalse(result.value.supports(Capability.IMAGES, System.currentTimeMillis()))
    }
    @Test fun streamTimeoutRetainsPartial() = runTest {
        val transport = Streaming { flow {
            emitAll(response(streamBody(textChunk("partial"))))
            kotlinx.coroutines.delay(500)
        } }
        val result = (DirectProviderAdapter(profile, transport, secrets, limits = DirectTurnLimits(timeoutMillis = 20)).submit(turn, pending) as Outcome.Success).value
        assertEquals(RunState.UNKNOWN_OUTCOME, result.state); assertEquals("partial", result.partialText); assertEquals("TIMEOUT", result.error?.code)
    }    @Test fun declaredCapabilitiesAreNotVerifiedAndOldObservationsExpire() = runTest {
        var now = 1000L
        val adapter = DirectProviderAdapter(profile, Streaming { response(completeBody()) }, secrets, now = { now },
            declaredCapabilities = setOf(Capability.STREAMING, Capability.IMAGES))
        assertEquals(CapabilityEvidence.DECLARED, adapter.capabilities().flags[Capability.STREAMING]?.evidence)
        assertFalse(adapter.capabilities().supports(Capability.STREAMING, now))
        assertFalse(adapter.capabilities().supports(Capability.IMAGES, now))
        adapter.probeStreaming()
        assertTrue(adapter.capabilities().supports(Capability.STREAMING, now))
        now += 86_400_001
        assertFalse(adapter.capabilities().supports(Capability.STREAMING, now))
    }

}
