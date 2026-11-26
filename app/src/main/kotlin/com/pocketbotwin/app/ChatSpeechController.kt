package com.pocketbotwin.app

import android.content.Context
import com.pocketbotwin.adapter.tts.remote.KokoroSpeech
import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.contracts.SecretMaterial
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.meetings.PrivateSpeechMediaStore
import com.pocketbotwin.feature.meetings.SpeechAudioPlayer
import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/** Device-local configuration and receipt fence; never claims cross-device played deduplication. */
class ChatSpeechController(context: Context, private val secrets: SecretStore) {
    private val prefs = context.getSharedPreferences("chat-speech", Context.MODE_PRIVATE)
    private val media = PrivateSpeechMediaStore(context)
    private val player = SpeechAudioPlayer(context, media)
    private val kokoro = KokoroSpeech(secrets)
    private var active: Job? = null
    fun configured() = prefs.contains("endpoint") && prefs.contains("secret")
    suspend fun configure(origin: String, key: String) {
        val endpoint = EndpointPolicy.validate(origin).valueOrNull() ?: error("Invalid Kokoro endpoint")
        val ref = SecretRef(UUID.randomUUID().toString())
        val saved = SecretMaterial(key.toByteArray()).use { secrets.store(CredentialBinding(ref, KokoroSpeech.PROTOCOL, endpoint), it) }
        check(saved is Outcome.Success) { "Cannot save speech key" }
        val old = prefs.getString("secret", null)
        if (!prefs.edit().putString("endpoint", Json.encodeToString(endpoint)).putString("secret", ref.value).commit()) {
            secrets.delete(ref); error("Cannot save speech configuration")
        }
        old?.let { secrets.delete(SecretRef(it)) }
    }
    suspend fun speak(run: RunRecord, onPlayback: () -> Unit = {}) {
        check(active == null) { "Speech busy" }
        val job = currentCoroutineContext().job; active = job
        try {
            val receipts = prefs.getStringSet("attempted", emptySet()).orEmpty()
            if (run.requestId.value in receipts) return
            check(prefs.edit().putStringSet("attempted", (receipts.toList().takeLast(499) + run.requestId.value).toSet()).commit())
            val endpoint = Json.decodeFromString<EndpointIdentity>(prefs.getString("endpoint", null) ?: error("Speech not configured"))
            val ref = SecretRef(prefs.getString("secret", null) ?: error("Speech not configured"))
            // Split at sentence/word boundaries; sequential synthesis never silently truncates a reply.
            for (text in speechChunks(run.partialText)) {
                currentCoroutineContext().ensureActive()
                val bytes = kokoro.synthesize(endpoint, ref, text)
                var audio: String? = null
                try {
                    audio = media.saveAudio(ActionId(UUID.randomUUID().toString()), bytes, AudioFormat("audio/wav", 24000))
                    onPlayback()
                    player.play(SpeechOutput(ActionId(UUID.randomUUID().toString()), audio, AudioFormat("audio/wav", 24000)))
                } finally { bytes.fill(0); audio?.let { withContext(NonCancellable) { media.deleteAudio(it) } } }
            }
        } finally { if (active == job) active = null }
    }
    fun stop() { active?.cancel(); player.stop() }
    fun close() { stop(); player.close() }
}

internal fun speechChunks(text: String): List<String> {
    val parts = mutableListOf<String>()
    var remaining = text.trim()
    while (remaining.isNotEmpty()) {
        var end = minOf(4000, remaining.length)
        if (end < remaining.length) {
            val boundary = remaining.lastIndexOfAny(charArrayOf('\n', '.', '!', '?', ' '), end - 1)
            if (boundary >= 2000) end = boundary + 1
            if (Character.isHighSurrogate(remaining[end - 1])) end--
        }
        parts += remaining.substring(0, end)
        remaining = remaining.substring(end).trimStart()
    }
    return parts
}
