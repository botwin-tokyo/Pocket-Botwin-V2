package com.pocketbotwin.adapter.directllm

import com.pocketbotwin.core.model.ContractLimits
import com.pocketbotwin.core.network.SseDecoder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.serialization.json.*

internal data class DirectCompletion(val id: String, val text: String, val finish: String, val calls: List<DirectFunctionCall>)
internal fun JsonObject.requiredString(key: String): String = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    ?: throw DirectProtocolFailure("MALFORMED_RESPONSE")
internal fun JsonObject.optionalString(key: String): String? = when (val value = get(key)) {
    null, JsonNull -> null
    is JsonPrimitive -> value.takeIf { it.isString }?.content ?: throw DirectProtocolFailure("MALFORMED_RESPONSE")
    else -> throw DirectProtocolFailure("MALFORMED_RESPONSE")
}
internal fun strictUtf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
internal fun validCompletionId(id: String) = id.isNotBlank() && id.length <= 200 && id.none(Char::isISOControl)
internal fun parseDirectCompletion(bytes: ByteArray): DirectCompletion {
    val root = Json.parseToJsonElement(strictUtf8(bytes)).jsonObject
    directRequire(root.requiredString("object") == "chat.completion")
    val id = root.requiredString("id"); directRequire(validCompletionId(id))
    val choices = root["choices"] as? JsonArray ?: throw DirectProtocolFailure("MALFORMED_RESPONSE")
    directRequire(choices.size == 1)
    val choice = choices.single().jsonObject
    directRequire(choice["index"] == JsonPrimitive(0))
    val message = choice["message"]?.jsonObject ?: throw DirectProtocolFailure("MALFORMED_RESPONSE")
    directRequire(message.requiredString("role") == "assistant" && message["function_call"].let { it == null || it == JsonNull })
    val text = message.optionalString("content").orEmpty()
    directRequire(text.length <= ContractLimits.MAX_MESSAGE_CHARACTERS)
    val callArray = message["tool_calls"].let { if (it == null || it == JsonNull) JsonArray(emptyList()) else it as? JsonArray }
        ?: throw DirectProtocolFailure("MALFORMED_RESPONSE")
    // parallel_tool_calls=false is part of this profile; reject providers that ignore it.
    directRequire(callArray.size <= 1)
    val calls = callArray.map {
        val call = it.jsonObject
        directRequire(call.requiredString("type") == "function")
        val function = call["function"]?.jsonObject ?: throw DirectProtocolFailure("MALFORMED_RESPONSE")
        DirectFunctionCall(call.requiredString("id"), function.requiredString("name"), function.requiredString("arguments"))
    }
    val finish = choice.requiredString("finish_reason")
    validateCompletion(text, finish, calls)
    return DirectCompletion(id, text, finish, calls)
}
private fun validateCompletion(text: String, finish: String, calls: List<DirectFunctionCall>) {
    directRequire(finish in setOf("stop", "length", "tool_calls", "content_filter"))
    directRequire(if (finish == "tool_calls") calls.size == 1 else calls.isEmpty())
    directRequire(finish != "stop" || text.isNotBlank())
    calls.forEach { directRequire(it.id.matches(Regex("[A-Za-z0-9_-]{1,200}")) && it.name.matches(Regex("[A-Za-z0-9_-]{1,64}")) && it.arguments.toByteArray().size <= 8_192) }
}

/** Parses bytes incrementally, including UTF-8 sequences and CRLF split across network chunks.
 * No tool dispatch occurs until a validated finish_reason and [DONE] are both observed. */
internal class DirectSseCompletion(private val onText: suspend (String, String) -> Unit) {
    private val line = ByteArrayOutputStream()
    private val decoder = SseDecoder(32_768)
    private var previousCr = false
    private var bytes = 0
    private var id: String? = null
    private val text = StringBuilder()
    private var finish: String? = null
    private var done = false
    private var callId: String? = null
    private val callName = StringBuilder()
    private val arguments = StringBuilder()
    private var hasCall = false
    suspend fun accept(chunk: ByteArray) {
        directRequire(bytes.toLong() + chunk.size <= DirectProviderAdapter.MAX_RESPONSE_BYTES, "RESPONSE_TOO_LARGE")
        bytes += chunk.size
        for (byte in chunk) {
            if (byte == 10.toByte() && previousCr) { previousCr = false; continue }
            previousCr = byte == 13.toByte()
            if (byte == 10.toByte() || byte == 13.toByte()) {
                val value = strictUtf8(line.toByteArray()); line.reset()
                val decoded = decoder.line(value)
                if (decoded != null) frame(decoded.data)
            } else {
                directRequire(line.size() < 32_768, "RESPONSE_TOO_LARGE")
                line.write(byte.toInt())
            }
        }
    }
    private suspend fun frame(data: String) {
        directRequire(!done)
        if (data == "[DONE]") { directRequire(finish != null); done = true; return }
        val root = Json.parseToJsonElement(data).jsonObject
        directRequire(root["error"] == null && root.requiredString("object") == "chat.completion.chunk")
        val currentId = root.requiredString("id"); directRequire(validCompletionId(currentId) && (id == null || id == currentId)); id = currentId
        val choices = root["choices"] as? JsonArray ?: throw DirectProtocolFailure("MALFORMED_RESPONSE")
        // Official optional usage-only final chunk has choices:[]. It cannot finish a stream.
        if (choices.isEmpty()) { directRequire(root["usage"] is JsonObject); return }
        directRequire(choices.size == 1 && finish == null)
        val choice = choices.single().jsonObject
        directRequire(choice["index"] == JsonPrimitive(0))
        val delta = choice["delta"]?.jsonObject ?: throw DirectProtocolFailure("MALFORMED_RESPONSE")
        directRequire(delta.optionalString("role").let { it == null || it == "assistant" })
        directRequire(delta["function_call"].let { it == null || it == JsonNull })
        delta.optionalString("content")?.let { fragment ->
            directRequire(text.length + fragment.length <= ContractLimits.MAX_MESSAGE_CHARACTERS, "RESPONSE_TOO_LARGE")
            text.append(fragment)
            if (fragment.isNotEmpty()) onText(id!!, fragment)
        }
        delta["tool_calls"]?.takeUnless { it == JsonNull }?.let { raw ->
            val calls = raw as? JsonArray ?: throw DirectProtocolFailure("MALFORMED_RESPONSE")
            directRequire(calls.size <= 1)
            calls.forEach {
                val call = it.jsonObject
                directRequire(call["index"] == JsonPrimitive(0))
                call.optionalString("type")?.let { type -> directRequire(type == "function") }
                call.optionalString("id")?.let { next -> directRequire(callId == null || callId == next); callId = next }
                val function = call["function"] as? JsonObject
                function?.optionalString("name")?.let(callName::append)
                function?.optionalString("arguments")?.let(arguments::append)
                directRequire(callName.length <= 64 && arguments.toString().toByteArray().size <= 8_192)
                hasCall = true
            }
        }
        choice.optionalString("finish_reason")?.let { finish = it }
    }
    fun result(): DirectCompletion {
        directRequire(done && line.size() == 0 && id != null && finish != null, "INCOMPLETE_STREAM")
        val calls = if (hasCall) listOf(DirectFunctionCall(callId ?: throw DirectProtocolFailure("MALFORMED_RESPONSE"), callName.toString(), arguments.toString())) else emptyList()
        validateCompletion(text.toString(), finish!!, calls)
        return DirectCompletion(id!!, text.toString(), finish!!, calls)
    }
}
