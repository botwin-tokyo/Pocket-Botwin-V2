package com.pocketbotwin.adapter.directllm

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class DirectProtocolTest {
    private fun frame(delta: JsonObject, finish: String? = null) = "data: " + buildJsonObject {
        put("id", "chatcmpl-tool"); put("object", "chat.completion.chunk")
        putJsonArray("choices") { add(buildJsonObject { put("index", 0); put("delta", delta); put("finish_reason", finish?.let(::JsonPrimitive) ?: JsonNull) }) }
    } + "\n\n"
    private fun toolDelta(args: String, first: Boolean) = buildJsonObject {
        putJsonArray("tool_calls") { add(buildJsonObject {
            put("index", 0)
            if (first) { put("id", "call_f1"); put("type", "function") }
            putJsonObject("function") { if (first) put("name", "apply_reviewed_action"); put("arguments", args) }
        }) }
    }
    @Test fun toolArgumentsAccumulateAcrossFramesAndBytesOnlyAfterDone() = runTest {
        val parser = DirectSseCompletion { _, _ -> error("No text in tool completion") }
        val bytes = (frame(toolDelta("{\"selection_id\":", true)) + frame(toolDelta("\"selected_change\"}", false)) +
            frame(buildJsonObject { }, "tool_calls") + "data: [DONE]\n\n").toByteArray()
        bytes.forEach { parser.accept(byteArrayOf(it)) }
        val result = parser.result()
        assertEquals("tool_calls", result.finish)
        assertEquals(DirectFunctionCall("call_f1", "apply_reviewed_action", """{"selection_id":"selected_change"}"""), result.calls.single())
    }
    @Test fun usageOnlyChunkAfterFinishIsAcceptedButCannotReplaceDone() = runTest {
        val parser = DirectSseCompletion { _, _ -> }
        val usage = """data: {"id":"chatcmpl-tool","object":"chat.completion.chunk","choices":[],"usage":{"total_tokens":5}}""" + "\n\n"
        parser.accept((frame(buildJsonObject { put("content", "OK") }) + frame(buildJsonObject { }, "stop") + usage).toByteArray())
        try { parser.result(); fail() } catch (e: DirectProtocolFailure) { assertEquals("INCOMPLETE_STREAM", e.code) }
        parser.accept("data: [DONE]\n\n".toByteArray())
        assertEquals("OK", parser.result().text)
    }
    @Test fun oversizedArgumentsAndFramesFailClosed() = runTest {
        for (body in listOf(frame(toolDelta("x".repeat(8_193), true)), "data: " + "x".repeat(32_769))) {
            try { DirectSseCompletion { _, _ -> }.accept(body.toByteArray()); fail() } catch (_: DirectProtocolFailure) { }
        }
    }
    @Test fun partialToolArgumentNeverFormsAnExecutableCall() = runTest {
        val parser = DirectSseCompletion { _, _ -> }
        parser.accept(frame(toolDelta("{\"selection_id\":", true)).toByteArray())
        try { parser.result(); fail() } catch (e: DirectProtocolFailure) { assertEquals("INCOMPLETE_STREAM", e.code) }
    }
}
