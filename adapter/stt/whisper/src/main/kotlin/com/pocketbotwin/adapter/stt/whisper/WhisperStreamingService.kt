package com.pocketbotwin.adapter.stt.whisper

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.*
import okhttp3.*
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal object WhisperAccelerator { val mutex = Mutex() }

/** One authenticated connection owns the device until its final transcript is received. */
class WhisperStreamingService(private val secrets: SecretStore,
    private val sockets: WebSocket.Factory = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(10, TimeUnit.SECONDS).followRedirects(false).build()) {
    suspend fun open(profile: SpeechProfile, onText: suspend (String) -> Unit): LiveTranscriptionSession {
        require(WhisperProtocol.validate(profile) == null)
        val endpoint = requireNotNull(profile.endpoint)
        val ref = requireNotNull(profile.secretRef) { "Configure the Whisper credential in Voice settings" }
        val secret = secrets.read(CredentialBinding(ref, WhisperEndpoint.PROTOCOL, endpoint))
        check(secret is Outcome.Success) { "Whisper credential unavailable" }
        val key = secret.value.use { it.bytes.toString(Charsets.UTF_8) }
        check(WhisperAccelerator.mutex.tryLock()) { "Whisper is already in use. Finish the other transcription first." }
        val session = Session(onText)
        try {
            session.socket = sockets.newWebSocket(Request.Builder()
                .url(endpoint.origin + endpoint.pathScope.trimEnd('/') + "/audio/stream").header("User-Agent", "PocketBotwin/1.0").build(),
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(buildJsonObject { put("type", "start"); put("api_key", key); put("chunk_seconds", 5) }.toString())
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (text.length > 1_000_000 || !session.events.trySend(text).isSuccess) session.fail("Whisper response backlog exceeded")
                    }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { session.fail("Whisper connection failed. Saved text and audio are preserved.") }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, null)
                        if (!session.events.trySend("{\"type\":\"closed\",\"code\":$code}").isSuccess) session.fail("Whisper disconnected")
                    }
                })
            withTimeout(15_000) { session.ready.await() }
            return session
        } catch (e: Exception) { session.close(); throw e }
    }
    private class Session(val onText: suspend (String) -> Unit) : LiveTranscriptionSession {
        lateinit var socket: WebSocket
        val events = Channel<String>(64)
        val ready = CompletableDeferred<Unit>()
        private val closed = CompletableDeferred<Unit>()
        private val done = CompletableDeferred<Unit>()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val released = AtomicBoolean(false)
        private var sequence = 0
        private var bytesSent = 0L
        @Volatile private var failure: String? = null
        @Volatile private var stopping = false
        init { scope.launch {
            try {
                for (event in events) {
                    val body = Json.parseToJsonElement(event).jsonObject
                    when (body["type"]?.jsonPrimitive?.content) {
                        "ready" -> ready.complete(Unit)
                        "transcript" -> {
                            check(ready.isCompleted && body["sequence"]?.jsonPrimitive?.int == sequence)
                            check(body["final"]?.jsonPrimitive?.boolean == true)
                            val text = body.getValue("text").jsonPrimitive.content
                            require(text.length <= 80_000)
                            onText(text)
                            sequence++
                        }
                        "done" -> { check(stopping && body["chunks"]?.jsonPrimitive?.int == sequence); done.complete(Unit) }
                        "closed" -> { closed.complete(Unit); if (!done.isCompleted) fail("Whisper disconnected. Saved text and audio are preserved."); break }
                        "error" -> { fail("Whisper rejected the stream. Check availability and Voice credentials."); break }
                        else -> error("Unexpected stream message")
                    }
                }
            } catch (_: Exception) { fail("Whisper stream interrupted. Completed text and audio are preserved.") }
        } }
        fun fail(message: String) {
            failure = message
            ready.completeExceptionally(IllegalStateException(message))
            done.completeExceptionally(IllegalStateException(message))
        }
        override suspend fun sendPcm(bytes: ByteArray) {
            failure?.let { error(it) }
            check(ready.isCompleted && !stopping && !released.get())
            require(bytes.isNotEmpty() && bytes.size <= 65_536 && bytes.size % 2 == 0)
            check(bytesSent + bytes.size <= 30L * 60 * 32_000) { "Whisper session reached 30 minutes" }
            withTimeout(15_000) {
                while (socket.queueSize() > 160_000) {
                    failure?.let { error(it) }
                    delay(25)
                }
            }
            check(socket.send(bytes.toByteString())) { "Whisper connection closed" }
            bytesSent += bytes.size
        }
        override suspend fun finish() {
            failure?.let { error(it) }
            stopping = true
            check(socket.send("{\"type\":\"stop\"}"))
            withTimeout(60_000) { done.await() }
            socket.close(1000, "Meeting finished")
            withTimeout(5_000) { closed.await() }
        }
        override fun close() {
            if (released.compareAndSet(false, true)) {
                if (::socket.isInitialized) socket.cancel()
                events.close(); scope.cancel(); WhisperAccelerator.mutex.unlock()
            }
        }
    }
}
