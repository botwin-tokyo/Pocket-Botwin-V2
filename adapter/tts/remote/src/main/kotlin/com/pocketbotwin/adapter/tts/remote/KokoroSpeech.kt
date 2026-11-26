package com.pocketbotwin.adapter.tts.remote

import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.contracts.SecretStore
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/** Direct owner-provided Kokoro endpoint. No redirects, cookie relay or automatic retry. */
class KokoroSpeech(private val secrets: SecretStore) {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    suspend fun synthesize(endpoint: EndpointIdentity, ref: SecretRef, text: String): ByteArray {
        require(text.isNotBlank() && text.codePointCount(0, text.length) <= 5000)
        val result = secrets.read(CredentialBinding(ref, PROTOCOL, endpoint))
        check(result is Outcome.Success) { "Speech credential unavailable" }
        val request = result.value.use { material ->
            val key = material.bytes.toString(Charsets.UTF_8)
            require(key.isNotBlank() && key.none(Char::isISOControl))
            Request.Builder().url(endpoint.origin + endpoint.pathScope.trimEnd('/') + "/tts/ws")
                .header("X-API-Key", key).build()
        }
        val done = CompletableDeferred<ByteArray>()
        val decoder = KokoroPcm()
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            private fun fail() { done.completeExceptionally(IllegalStateException("Kokoro speech unavailable or invalid audio")) }
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!webSocket.send(buildJsonObject { put("text", text); put("speed", 1.0); put("format", "f32") }.toString())) fail()
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                try { if (decoder.control(text)) { done.complete(decoder.wav()); webSocket.close(1000, null) } }
                catch (_: Exception) { fail(); webSocket.cancel() }
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                try { decoder.audio(bytes.toByteArray()) } catch (_: Exception) { fail(); webSocket.cancel() }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { fail() }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { if (!done.isCompleted) fail() }
        })
        return try { withTimeout(180_000) { done.await() } } finally { socket.cancel(); done.cancel() }
    }
    companion object { const val PROTOCOL = "kokoro-f32-ws-v1" }
}

/** Bounded framing and float-to-PCM16 conversion, preserving provider silence gaps. */
internal class KokoroPcm {
    private val pcm = ByteArrayOutputStream()
    private var expected = 0
    private var gap = 0
    private var finished = false
    fun control(text: String): Boolean {
        require(!finished && expected == 0 && text.length <= 32768)
        val row = Json.parseToJsonElement(text).jsonObject
        when (row["type"]?.jsonPrimitive?.content) {
            "chunk" -> {
                require(row["format"]?.jsonPrimitive?.content == "f32" && row["sample_rate"]?.jsonPrimitive?.int == 24000)
                val samples = row.getValue("samples").jsonPrimitive.int
                val seconds = row["gap_s"]?.jsonPrimitive?.double ?: 0.0
                require(samples in 1..4_320_000 && seconds.isFinite() && seconds in 0.0..10.0)
                gap = (seconds * 24000).toInt()
                require(pcm.size().toLong() + (samples.toLong() + gap) * 2 <= 8_640_000)
                expected = samples * 4
            }
            "done" -> { require(pcm.size() > 0); finished = true }
            else -> error("Speech error or unknown frame")
        }
        return finished
    }
    fun audio(bytes: ByteArray) {
        require(!finished && expected > 0 && bytes.size == expected)
        val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        while (data.hasRemaining()) {
            val value = data.float; require(value.isFinite())
            val sample = (value.coerceIn(-1f, 1f) * 32767).toInt()
            pcm.write(sample and 255); pcm.write((sample shr 8) and 255)
        }
        repeat(gap) { pcm.write(0); pcm.write(0) }
        expected = 0; gap = 0
    }
    fun wav(): ByteArray {
        require(finished && expected == 0)
        val body = pcm.toByteArray()
        return ByteBuffer.allocate(44 + body.size).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + body.size).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(24000).putInt(48000).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(body.size).put(body).array()
    }
}
