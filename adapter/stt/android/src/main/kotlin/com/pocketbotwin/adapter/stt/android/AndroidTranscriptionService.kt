package com.pocketbotwin.adapter.stt.android

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.pocketbotwin.core.contracts.SpeechProfileRepository
import com.pocketbotwin.core.contracts.TranscriptionService
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import java.util.Locale

/** Short foreground dictation only. It never records a file or silently changes providers. */
class AndroidTranscriptionService(context: Context, private val profiles: SpeechProfileRepository) : TranscriptionService {
    private val context = context.applicationContext
    private val operationMutex = Mutex()
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private var focus: AudioFocusRequest? = null
    private var recognizer: SpeechRecognizer? = null
    private var downloadRecognizer: SpeechRecognizer? = null
    private var active: ActionId? = null
    private var result: CompletableDeferred<Outcome<Transcript>>? = null
    private val mutableState = MutableStateFlow(DictationState.IDLE)
    val state: StateFlow<DictationState> = mutableState.asStateFlow()

    private fun intent(profile: SpeechProfile) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, profile.languageTag)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
        // Only the explicit on-device recognizer determines the route, never this preference extra.
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, profile.route == SpeechRoute.ON_DEVICE)
    }
    private fun create(profile: SpeechProfile): SpeechRecognizer =
        if (profile.route == SpeechRoute.ON_DEVICE && Build.VERSION.SDK_INT >= 31)
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)

    override suspend fun probe(profile: SpeechProfile): Outcome<SpeechCapability> = withContext(Dispatchers.Main.immediate) {
        fun capability(availability: SpeechAvailability, reason: String) = Outcome.Success(SpeechCapability(
            profile.id, availability, System.currentTimeMillis(), reason, supportsLongAudio = false, maxDurationMillis = 60_000))
        if (profile.route !in setOf(SpeechRoute.ON_DEVICE, SpeechRoute.SYSTEM_RECOGNIZER))
            return@withContext Outcome.Unsupported("Select an Android recognition profile")
        if (Locale.forLanguageTag(profile.languageTag).language.isBlank())
            return@withContext capability(SpeechAvailability.UNSUPPORTED_LANGUAGE, "Enter a valid language tag")
        if (profile.route == SpeechRoute.ON_DEVICE && (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)))
            return@withContext capability(SpeechAvailability.UNAVAILABLE, "Explicit on-device recognition is unavailable. Choose a different route or type instead.")
        if (profile.route == SpeechRoute.SYSTEM_RECOGNIZER && !SpeechRecognizer.isRecognitionAvailable(context))
            return@withContext capability(SpeechAvailability.UNAVAILABLE, "No system recognition service is installed")
        // API 31–32 can expose the on-device factory but cannot establish language/model support.
        if (Build.VERSION.SDK_INT < 33) return@withContext capability(
            if (profile.route == SpeechRoute.SYSTEM_RECOGNIZER) SpeechAvailability.NETWORK_REQUIRED else SpeechAvailability.UNAVAILABLE,
            if (profile.route == SpeechRoute.SYSTEM_RECOGNIZER) "System recognition may send audio to its provider; offline operation is not guaranteed."
            else "This Android version cannot verify the requested on-device language/model. Use text or explicitly select the system recognizer.")
        var probeRecognizer: SpeechRecognizer? = null
        try {
            val response = CompletableDeferred<SpeechCapability>()
            probeRecognizer = create(profile)
            probeRecognizer.setRecognitionListener(EmptyRecognitionListener())
            probeRecognizer.checkRecognitionSupport(intent(profile), context.mainExecutor, object : RecognitionSupportCallback {
                override fun onSupportResult(support: RecognitionSupport) {
                    fun List<String>.hasLanguage() = any { it.equals(profile.languageTag, true) }
                    val local = profile.route == SpeechRoute.ON_DEVICE
                    val availability = when {
                        !local -> SpeechAvailability.NETWORK_REQUIRED
                        support.installedOnDeviceLanguages.hasLanguage() -> SpeechAvailability.AVAILABLE_OFFLINE
                        support.pendingOnDeviceLanguages.hasLanguage() || support.supportedOnDeviceLanguages.hasLanguage() -> SpeechAvailability.MODEL_DOWNLOAD_REQUIRED
                        else -> SpeechAvailability.UNSUPPORTED_LANGUAGE
                    }
                    response.complete(SpeechCapability(profile.id, availability, System.currentTimeMillis(),
                        when (availability) {
                            SpeechAvailability.AVAILABLE_OFFLINE -> "Installed model reported by the explicit on-device service. Device airplane-mode qualification remains required."
                            SpeechAvailability.NETWORK_REQUIRED -> "System service selected explicitly; audio may leave this device."
                            SpeechAvailability.MODEL_DOWNLOAD_REQUIRED -> "Requested language needs a system-managed model download."
                            else -> "The recognizer did not report the exact requested language tag."
                        }, supportsLongAudio = false, maxDurationMillis = 60_000))
                }
                override fun onError(error: Int) { response.complete(SpeechCapability(profile.id, SpeechAvailability.ERROR,
                    System.currentTimeMillis(), "Language/model probe failed ($error). No fallback was selected.")) }
            })
            Outcome.Success(withTimeout(8_000) { response.await() })
        } catch (_: TimeoutCancellationException) { currentCoroutineContext().ensureActive(); capability(SpeechAvailability.ERROR, "Language/model probe timed out") }
          catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { capability(SpeechAvailability.ERROR, "Recognition service could not be queried") }
        finally { probeRecognizer?.destroy() }
    }

    suspend fun requestModelDownload(profile: SpeechProfile): Outcome<Unit> = withContext(Dispatchers.Main.immediate) {
        if (Build.VERSION.SDK_INT < 33 || profile.route != SpeechRoute.ON_DEVICE) return@withContext Outcome.Unsupported("Model download requires Android 13 or newer")
        try {
            // Keep the service alive while its asynchronous bind/download request is dispatched.
            // API 33 has no completion callback; a later probe remains the authority for readiness.
            downloadRecognizer?.destroy()
            downloadRecognizer = create(profile).also { service -> service.setRecognitionListener(EmptyRecognitionListener()); service.triggerModelDownload(intent(profile)) }
            Outcome.Success(Unit)
        } catch (_: Exception) { downloadRecognizer?.destroy(); downloadRecognizer = null; failure("MODEL_DOWNLOAD", "The recognition service could not start a model download") }
    }

    /** Keep the reviewed on-device/system recognizer choice stable until execution. */
    fun forApprovedProfile(profile: SpeechProfile): TranscriptionService = object : TranscriptionService {
        override suspend fun probe(profile: SpeechProfile) = this@AndroidTranscriptionService.probe(profile)
        override suspend fun start(input: SpeechInput) = startInternal(input, profile)
        override suspend fun cancel(operationId: ActionId) = this@AndroidTranscriptionService.cancel(operationId)
    }
    override suspend fun start(input: SpeechInput): Outcome<Transcript> = startInternal(input, null)
    private suspend fun startInternal(input: SpeechInput, approvedProfile: SpeechProfile?): Outcome<Transcript> = withContext(Dispatchers.Main.immediate) {
        if (!operationMutex.tryLock()) return@withContext failure("BUSY", "Another speech operation is already active")
        try {
        if (active != null) return@withContext failure("BUSY", "Dictation is already active")
        val profile = approvedProfile ?: profiles.observeProfiles().first().firstOrNull { it.id == input.profileId }
            ?: return@withContext failure("PROFILE_MISSING", "Select a speech profile")
        if (profile.id != input.profileId) return@withContext failure("PROFILE_CHANGED", "Review the selected speech profile again")
        if (input.audioRef != MICROPHONE_REF) return@withContext Outcome.Unsupported("Android recognition accepts live short dictation only")
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            mutableState.value = DictationState.PERMISSION
            return@withContext failure("MIC_PERMISSION", "Microphone permission is needed. You can always type instead.")
        }
        if (profile.route == SpeechRoute.SYSTEM_RECOGNIZER && !input.remoteTransmissionApproved)
            return@withContext failure("CONSENT_REQUIRED", "Approve sending this dictation to the configured system recognition service first")
        val availability = when (val checked = probe(profile)) {
            is Outcome.Success -> checked.value.availability
            is Outcome.Failure -> return@withContext checked
            is Outcome.Unsupported -> return@withContext checked
        }
        if (availability !in setOf(SpeechAvailability.AVAILABLE_OFFLINE, SpeechAvailability.NETWORK_REQUIRED))
            return@withContext failure("NOT_AVAILABLE", "The selected language/model is not ready. Type instead or choose another profile.")
        val completion = CompletableDeferred<Outcome<Transcript>>()
        active = input.operationId; result = completion
        try {
            val requestFocus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setOnAudioFocusChangeListener { change -> if (change != AudioManager.AUDIOFOCUS_GAIN) main.post {
                    recognizer?.cancel(); completion.complete(failure("AUDIO_INTERRUPTED", "Dictation was interrupted by a call or another audio session. No fallback upload was sent."))
                } }.build()
            focus = requestFocus
            if (audio.requestAudioFocus(requestFocus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                return@withContext failure("AUDIO_FOCUS", "Microphone audio is in use. Try again after the call or other audio session.")
            recognizer = create(profile).also { service ->
                service.setRecognitionListener(object : EmptyRecognitionListener() {
                    override fun onReadyForSpeech(params: Bundle?) { mutableState.value = DictationState.RECORDING }
                    override fun onEndOfSpeech() { mutableState.value = DictationState.PROCESSING }
                    override fun onResults(results: Bundle?) {
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                        if (text.isBlank()) completion.complete(failure("NO_MATCH", "No speech was recognized. Try again or type instead."))
                        else completion.complete(Outcome.Success(Transcript(input.operationId, text, profile.languageTag,
                            Provenance(if (profile.route == SpeechRoute.ON_DEVICE) "android-on-device" else "android-system-recognizer", profile.id.value, System.currentTimeMillis()))))
                    }
                    override fun onError(error: Int) { completion.complete(failure("RECOGNIZER_$error", errorMessage(error))) }
                })
                mutableState.value = DictationState.RECORDING
                service.startListening(intent(profile))
            }
            val outcome = withTimeout(profile.timeoutMillis.coerceIn(5_000, 60_000)) { completion.await() }
            mutableState.value = if (outcome is Outcome.Success) DictationState.REVIEW else DictationState.ERROR
            outcome
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            mutableState.value = DictationState.ERROR; failure("TIMEOUT", "Short dictation timed out. Your typed text is unchanged.")
        } catch (cancelled: CancellationException) { mutableState.value = DictationState.CANCELLED; throw cancelled }
          catch (_: SecurityException) { mutableState.value = DictationState.ERROR; failure("MIC_PERMISSION", "Microphone permission was revoked") }
          catch (_: Exception) { mutableState.value = DictationState.ERROR; failure("ENGINE_ERROR", "Speech service failed. Type instead or retry.") }
        finally { recognizer?.cancel(); recognizer?.destroy(); recognizer = null; active = null; result = null; focus?.let { audio.abandonAudioFocusRequest(it) }; focus = null }
        } finally { operationMutex.unlock() }
    }
    /** Ends capture and requests final results; Cancel discards pending recognition instead. */
    suspend fun finishDictation() = withContext(Dispatchers.Main.immediate) { mutableState.value = DictationState.PROCESSING; recognizer?.stopListening(); Unit }
    override suspend fun cancel(operationId: ActionId): Outcome<Unit> = withContext(Dispatchers.Main.immediate) {
        if (active == operationId) { mutableState.value = DictationState.CANCELLED; recognizer?.cancel(); result?.cancel() }
        Outcome.Success(Unit)
    }
    fun close() { main.post { downloadRecognizer?.destroy(); downloadRecognizer = null; recognizer?.cancel(); recognizer?.destroy(); recognizer = null; result?.cancel(); active = null; focus?.let { audio.abandonAudioFocusRequest(it) }; focus = null } }
    private fun failure(code: String, message: String) = Outcome.Failure(AppError("speech", "dictation", code, message))
    private fun errorMessage(code: Int) = when (code) {
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission was denied or revoked"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognition service is busy; try again"
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech was recognized. Type instead or retry."
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "This language is not supported by the selected recognizer"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "The requested language model is unavailable"
        else -> "Recognition stopped ($code). No other provider was used."
    }
    companion object { const val MICROPHONE_REF = "microphone:short-dictation" }
}

private open class EmptyRecognitionListener : RecognitionListener {
    override fun onReadyForSpeech(params: Bundle?) = Unit
    override fun onBeginningOfSpeech() = Unit
    override fun onRmsChanged(rmsdB: Float) = Unit
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEndOfSpeech() = Unit
    override fun onError(error: Int) = Unit
    override fun onResults(results: Bundle?) = Unit
    override fun onPartialResults(partialResults: Bundle?) = Unit
    override fun onEvent(eventType: Int, params: Bundle?) = Unit
}
