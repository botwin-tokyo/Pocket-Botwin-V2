package com.pocketbotwin.adapter.tts.android

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.pocketbotwin.core.contracts.SpeechProfileRepository
import com.pocketbotwin.core.contracts.SpeechSynthesisService
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import java.util.Locale

/** Native playback is user initiated, non-duplex and foreground-only. Pause is unsupported. */
class AndroidSpeechSynthesisService(context: Context, private val profiles: SpeechProfileRepository) : SpeechSynthesisService {
    private val context = context.applicationContext
    private val operationMutex = Mutex()
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private var engine: TextToSpeech? = null
    private var engineName: String? = null
    private var initializing: CompletableDeferred<Int>? = null
    private var active: ActionId? = null
    private var utterance: CompletableDeferred<Unit>? = null
    private var utteranceId: String? = null
    private var focus: AudioFocusRequest? = null
    private var noisyRegistered = false
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
            engine?.stop(); utterance?.cancel(); mutableState.value = PlaybackState.STOPPED
            mutableStatus.value = "Playback stopped because the audio route changed."
        } }
    }
    private val mutableState = MutableStateFlow(PlaybackState.IDLE)
    val state: StateFlow<PlaybackState> = mutableState.asStateFlow()
    private val mutableStatus = MutableStateFlow("Ready. Pause is not supported by the Android TTS adapter.")
    val status: StateFlow<String> = mutableStatus.asStateFlow()

    private suspend fun initialized(profile: SpeechProfile): TextToSpeech {
        check(active == null || engineName == profile.model) { "Another engine is active" }
        if (engine == null || engineName != profile.model) {
            engine?.shutdown()
            engineName = profile.model
            val ready = CompletableDeferred<Int>(); initializing = ready
            engine = TextToSpeech(context, { status -> ready.complete(status) }, profile.model)
        }
        val status = try { withTimeout(10_000) { initializing!!.await() } }
        catch (failure: Exception) { engine?.shutdown(); engine = null; initializing = null; throw failure }
        if (status != TextToSpeech.SUCCESS) { engine?.shutdown(); engine = null; initializing = null; error("TTS initialization failed") }
        return checkNotNull(engine)
    }
    private fun voice(tts: TextToSpeech, profile: SpeechProfile): Voice? {
        val locale = Locale.forLanguageTag(profile.languageTag)
        val voices = tts.voices.orEmpty()
        return if (!profile.voice.isNullOrBlank()) voices.firstOrNull { it.name == profile.voice && it.locale.toLanguageTag().equals(locale.toLanguageTag(), true) }
        else voices.filter { it.locale.toLanguageTag().equals(locale.toLanguageTag(), true) }
            .sortedWith(compareBy<Voice> { it.isNetworkConnectionRequired }.thenBy { it.name }).firstOrNull()
    }
    override suspend fun probe(profile: SpeechProfile): Outcome<SpeechCapability> = withContext(Dispatchers.Main.immediate) {
        if (profile.route != SpeechRoute.ANDROID_TTS) return@withContext Outcome.Unsupported("Select an Android TTS profile")
        try {
            val tts = initialized(profile)
            val language = tts.isLanguageAvailable(Locale.forLanguageTag(profile.languageTag))
            val selected = voice(tts, profile)
            val availability = when {
                language == TextToSpeech.LANG_MISSING_DATA -> SpeechAvailability.MODEL_DOWNLOAD_REQUIRED
                language == TextToSpeech.LANG_NOT_SUPPORTED || selected == null -> SpeechAvailability.UNSUPPORTED_LANGUAGE
                selected.isNetworkConnectionRequired -> SpeechAvailability.NETWORK_REQUIRED
                else -> SpeechAvailability.AVAILABLE_OFFLINE
            }
            Outcome.Success(SpeechCapability(profile.id, availability, System.currentTimeMillis(),
                selected?.let { "Installed voice: ${it.name}. ${if (it.isNetworkConnectionRequired) "Engine reports network required." else "Engine reports no network required."} Pause is unsupported." }
                    ?: "Install a matching engine voice/language using Android TTS settings.", supportsPause = false, supportsLongAudio = false))
        } catch (_: TimeoutCancellationException) { currentCoroutineContext().ensureActive(); failure("ENGINE_TIMEOUT", "Android speech engine initialization timed out") }
          catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { failure("ENGINE_UNAVAILABLE", "Android speech engine could not initialize") }
    }
    suspend fun installedVoices(profile: SpeechProfile): List<String> = withContext(Dispatchers.Main.immediate) {
        try { initialized(profile).voices.orEmpty().filter { it.locale.toLanguageTag().equals(profile.languageTag, true) }
            .map { it.name }.sorted() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
    }
    /** Bind transmission and engine choice to the exact profile reviewed by the user. */
    fun forApprovedProfile(profile: SpeechProfile): SpeechSynthesisService = object : SpeechSynthesisService {
        override suspend fun probe(profile: SpeechProfile) = this@AndroidSpeechSynthesisService.probe(profile)
        override suspend fun synthesize(request: SpeechOutputRequest) = synthesizeInternal(request, profile)
        override suspend fun stop(operationId: ActionId) = this@AndroidSpeechSynthesisService.stop(operationId)
    }
    override suspend fun synthesize(request: SpeechOutputRequest): Outcome<SpeechOutput> = synthesizeInternal(request, null)
    private suspend fun synthesizeInternal(request: SpeechOutputRequest, approvedProfile: SpeechProfile?): Outcome<SpeechOutput> = withContext(Dispatchers.Main.immediate) {
        if (!operationMutex.tryLock()) return@withContext failure("BUSY", "Another speech operation is already active")
        try {
        if (active != null) return@withContext failure("BUSY", "Speech is already playing. Stop before starting another request.")
        if (request.text.isBlank() || request.text.length > 100_000) return@withContext failure("TEXT_LIMIT", "Enter between 1 and 100,000 characters")
        val profile = approvedProfile ?: profiles.observeProfiles().first().firstOrNull { it.id == request.profileId }
            ?: return@withContext failure("PROFILE_MISSING", "Select a TTS profile")
        if (profile.id != request.profileId) return@withContext failure("PROFILE_CHANGED", "Review the selected speech profile again")
        if (profile.route != SpeechRoute.ANDROID_TTS) return@withContext Outcome.Unsupported("Select an Android TTS profile")
        mutableState.value = PlaybackState.PREPARING
        try {
            val tts = initialized(profile)
            val selected = voice(tts, profile) ?: return@withContext failure("VOICE_UNAVAILABLE", "This voice/language is not installed")
            if (selected.isNetworkConnectionRequired && !request.remoteTransmissionApproved)
                return@withContext failure("CONSENT_REQUIRED", "This installed voice requires network. Approve sending the reviewed text to the engine provider first.")
            if (tts.setVoice(selected) != TextToSpeech.SUCCESS) return@withContext failure("VOICE_ERROR", "The speech engine rejected this voice")
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val requestFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attrs).setOnAudioFocusChangeListener { change ->
                    if (change != AudioManager.AUDIOFOCUS_GAIN) main.post {
                        mutableStatus.value = "Playback interrupted by audio-focus loss. Tap Read aloud to restart."
                        mutableState.value = PlaybackState.STOPPED; tts.stop(); utterance?.cancel()
                    }
                }.build()
            focus = requestFocus
            if (audio.requestAudioFocus(requestFocus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                return@withContext failure("AUDIO_FOCUS", "Audio is in use. Try Read aloud again when the call or other playback ends.")
            active = request.operationId
            ContextCompat.registerReceiver(context, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED); noisyRegistered = true
            tts.setAudioAttributes(attrs)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) { main.post { if (id == utteranceId) mutableState.value = PlaybackState.PLAYING } }
                override fun onDone(id: String?) { main.post { if (id == utteranceId) utterance?.complete(Unit) } }
                @Deprecated("Required platform callback") override fun onError(id: String?) { main.post { if (id == utteranceId) utterance?.completeExceptionally(IllegalStateException("Synthesis failed")) } }
                override fun onError(id: String?, errorCode: Int) { onError(id) }
                override fun onStop(id: String?, interrupted: Boolean) { main.post { if (id == utteranceId) utterance?.cancel() } }
            })
            mutableStatus.value = "Reading aloud with ${selected.name}"
            val parts = SpeechTextChunks.split(request.text, TextToSpeech.getMaxSpeechInputLength().coerceAtLeast(2))
            parts.forEachIndexed { index, part ->
                ensureActive()
                val done = CompletableDeferred<Unit>(); utterance = done; utteranceId = "${request.operationId.value}:$index"
                check(tts.speak(part, TextToSpeech.QUEUE_FLUSH, Bundle(), utteranceId) == TextToSpeech.SUCCESS)
                withTimeout((profile.timeoutMillis + part.length * 150L).coerceIn(10_000, 300_000)) { done.await() }
            }
            mutableState.value = PlaybackState.COMPLETED; mutableStatus.value = "Playback completed"
            Outcome.Success(SpeechOutput(request.operationId, null, profile.audioFormat))
        } catch (_: TimeoutCancellationException) { currentCoroutineContext().ensureActive(); mutableState.value = PlaybackState.ERROR; failure("TIMEOUT", "Speech playback timed out") }
          catch (cancelled: CancellationException) { mutableState.value = PlaybackState.STOPPED; throw cancelled }
          catch (_: Exception) { mutableState.value = PlaybackState.ERROR; failure("ENGINE_ERROR", "Speech playback failed. Text remains available.") }
        finally {
            engine?.stop(); utterance = null; utteranceId = null; active = null
            focus?.let { audio.abandonAudioFocusRequest(it) }; focus = null
            if (noisyRegistered) { runCatching { context.unregisterReceiver(noisy) }; noisyRegistered = false }
            if (mutableState.value == PlaybackState.PREPARING) mutableState.value = PlaybackState.ERROR
        }
        } finally { operationMutex.unlock() }
    }
    override suspend fun stop(operationId: ActionId): Outcome<Unit> = withContext(Dispatchers.Main.immediate) {
        if (active == operationId) { mutableState.value = PlaybackState.STOPPED; engine?.stop(); utterance?.cancel() }
        Outcome.Success(Unit)
    }
    fun close() { main.post { engine?.stop(); utterance?.cancel(); engine?.shutdown(); engine = null; focus?.let { audio.abandonAudioFocusRequest(it) }; focus = null; if (noisyRegistered) { runCatching { context.unregisterReceiver(noisy) }; noisyRegistered = false } } }
    private fun failure(code: String, message: String) = Outcome.Failure(AppError("speech", "playback", code, message))
}

/** Boundaries preserve all non-whitespace content and never split a UTF-16 surrogate pair. */
object SpeechTextChunks {
    fun split(text: String, maxLength: Int): List<String> {
        require(maxLength >= 2)
        val result = mutableListOf<String>(); var rest = text.trim()
        while (rest.isNotEmpty()) {
            if (rest.length <= maxLength) { result += rest; break }
            var end = maxLength
            if (rest[end - 1].isHighSurrogate() && rest[end].isLowSurrogate()) end--
            val natural = rest.lastIndexOfAny(charArrayOf('.', '!', '?', '\n', ' '), end - 1)
            if (natural >= end / 2) end = natural + 1
            result += rest.substring(0, end).trimEnd(); rest = rest.substring(end).trimStart()
        }
        return result
    }
}
