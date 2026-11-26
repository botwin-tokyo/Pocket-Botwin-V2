package com.pocketbotwin.adapter.tts.elevenlabs

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import java.util.concurrent.ConcurrentHashMap

/** Non-streaming bounded MP3 synthesis. Playback is an independent, cancellable foreground step. */
class ElevenLabsSpeechSynthesisService(
    private val profiles: SpeechProfileRepository,
    private val secrets: SecretStore,
    private val transport: HttpTransport,
    private val saveAudio: suspend (ActionId, ByteArray, AudioFormat) -> String,
    private val deleteAudio: suspend (String) -> Unit,
) : SpeechSynthesisService {
    private val jobs = ConcurrentHashMap<ActionId, Job>()
    override suspend fun probe(profile: SpeechProfile): Outcome<SpeechCapability> {
        val error = ElevenLabsProtocol.validate(profile)
        return if (error != null) failure("PROFILE_INVALID", error)
        else Outcome.Success(SpeechCapability(profile.id, SpeechAvailability.NETWORK_REQUIRED, System.currentTimeMillis(),
            "Protocol configuration validated locally; server, account and selected voice/model are untested. Send only reviewed text after approval. Provider-side retention is separate from local deletion.",
            supportsPause = false, supportsLongAudio = false, maxBytes = ElevenLabsProtocol.MAX_AUDIO_BYTES.toLong()))
    }
    /** Bind transmission and engine choice to the exact profile reviewed by the user. */
    fun forApprovedProfile(profile: SpeechProfile): SpeechSynthesisService = object : SpeechSynthesisService {
        override suspend fun probe(profile: SpeechProfile) = this@ElevenLabsSpeechSynthesisService.probe(profile)
        override suspend fun synthesize(request: SpeechOutputRequest) = synthesizeInternal(request, profile)
        override suspend fun stop(operationId: ActionId) = this@ElevenLabsSpeechSynthesisService.stop(operationId)
    }
    override suspend fun synthesize(request: SpeechOutputRequest): Outcome<SpeechOutput> = synthesizeInternal(request, null)
    private suspend fun synthesizeInternal(request: SpeechOutputRequest, approvedProfile: SpeechProfile?): Outcome<SpeechOutput> = coroutineScope {
        val job = currentCoroutineContext().job
        if (jobs.putIfAbsent(request.operationId, job) != null) return@coroutineScope failure("BUSY", "Synthesis is already running")
        var responseBytes: ByteArray? = null
        var requestBytes: ByteArray? = null
        var savedRef: String? = null
        var complete = false
        try {
            val profile = approvedProfile ?: profiles.observeProfiles().first().firstOrNull { it.id == request.profileId }
                ?: return@coroutineScope failure("PROFILE_MISSING", "Select a TTS profile")
            if (profile.id != request.profileId) return@coroutineScope failure("PROFILE_CHANGED", "Review the selected speech profile again")
            ElevenLabsProtocol.validate(profile)?.let { return@coroutineScope failure("PROFILE_INVALID", it) }
            if (!request.remoteTransmissionApproved) return@coroutineScope failure("CONSENT_REQUIRED", "Approve the reviewed text and exact TTS destination before synthesis")
            if (request.text.isBlank() || request.text.length > ElevenLabsProtocol.MAX_TEXT) return@coroutineScope failure("TEXT_LIMIT", "Use 1 to 4,096 characters per remote speech request")
            val headers = mutableMapOf("Content-Type" to "application/json", "Accept" to "audio/mpeg")
            profile.secretRef?.let { ref ->
                when (val secret = secrets.read(CredentialBinding(ref, ElevenLabsProtocol.ID, profile.endpoint!!))) {
                    is Outcome.Success -> secret.value.use { material ->
                        val key = material.bytes.toString(Charsets.UTF_8)
                        if (key.isBlank() || key.length > 8_192 || key.any { it.isISOControl() }) return@coroutineScope failure("CREDENTIAL_INVALID", "Speech credential is empty or contains invalid characters")
                        headers["xi-api-key"] = key
                    }
                    is Outcome.Failure -> return@coroutineScope secret
                    is Outcome.Unsupported -> return@coroutineScope secret
                }
            }
            currentCoroutineContext().ensureActive()
            requestBytes = ElevenLabsProtocol.body(profile, request.text)
            val response = withTimeout(profile.timeoutMillis.coerceIn(1_000, 120_000)) {
                transport.execute(HttpRequest(ElevenLabsProtocol.url(profile), "POST", headers, requestBytes, profile.timeoutMillis.toInt(), ElevenLabsProtocol.MAX_AUDIO_BYTES))
            }
            responseBytes = response.body
            currentCoroutineContext().ensureActive()
            if (response.status !in 200..299) return@coroutineScope failure("HTTP_${response.status}", when (response.status) {
                401, 403 -> "Speech credentials or account access were rejected"
                429 -> "Speech rate limit reached; retry later"
                else -> "Speech endpoint returned HTTP ${response.status}"
            })
            val mime = response.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value?.firstOrNull()?.substringBefore(';')?.trim()?.lowercase(java.util.Locale.ROOT)
            if (response.body.size > ElevenLabsProtocol.MAX_AUDIO_BYTES || mime !in setOf("audio/mpeg", "audio/mp3") || !ElevenLabsProtocol.isMp3(response.body))
                return@coroutineScope failure("BAD_AUDIO", "Endpoint returned an unexpected audio MIME type or invalid MP3 header")
            val ref = saveAudio(request.operationId, response.body, profile.audioFormat); savedRef = ref
            currentCoroutineContext().ensureActive()
            complete = true
            Outcome.Success(SpeechOutput(request.operationId, ref, profile.audioFormat))
        } catch (_: TimeoutCancellationException) { currentCoroutineContext().ensureActive(); failure("TIMEOUT", "Speech synthesis timed out. No automatic retry was sent.") }
          catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { failure("SYNTHESIS_FAILED", "Speech synthesis failed. Check the endpoint, voice, model and credentials.") }
        finally {
            responseBytes?.fill(0); requestBytes?.fill(0); jobs.remove(request.operationId, job)
            if (!complete) savedRef?.let { ref -> withContext(NonCancellable) { runCatching { deleteAudio(ref) } } }
        }
    }
    override suspend fun stop(operationId: ActionId): Outcome<Unit> { jobs[operationId]?.cancel(); return Outcome.Success(Unit) }
    private fun failure(code: String, message: String) = Outcome.Failure(AppError("speech", "synthesis", code, message))
}

object ElevenLabsProtocol {
    const val ID = "elevenlabs-convert-v1"
    const val MAX_TEXT = 4096
    const val MAX_AUDIO_BYTES = 8 * 1024 * 1024
    fun validate(profile: SpeechProfile): String? = when {
        profile.route != SpeechRoute.ELEVENLABS || profile.protocol != ID -> "Select the supported elevenlabs-convert-v1 protocol"
        profile.endpoint?.let { EndpointPolicy.validate(it.origin + it.pathScope) } !is ValidationResult.Valid -> "Enter a valid HTTPS API base endpoint"
        profile.voice.isNullOrBlank() || !profile.voice.orEmpty().matches(Regex("[A-Za-z0-9_-]{1,200}")) -> "Enter the exact supported voice ID"
        profile.model.isNullOrBlank() || !profile.model.orEmpty().matches(Regex("[A-Za-z0-9._:/-]{1,200}")) -> "Enter the exact supported model ID"
        profile.audioFormat.mimeType != "audio/mpeg" || profile.audioFormat.channels !in 1..2 -> "This protocol profile supports MP3 output only"
        (profile.audioFormat.sampleRateHz != null && profile.audioFormat.sampleRateHz != 44_100) -> "ElevenLabs default MP3 output uses 44.1 kHz"
        profile.timeoutMillis !in 1_000..120_000 -> "Use a timeout from 1 to 120 seconds"
        else -> null
    }
    // Omit the query parameter to select the documented mp3_44100_128 default.
    // No enable_logging=false / zero-retention promise: account eligibility is not assumed.
    fun url(profile: SpeechProfile) = profile.endpoint!!.let { it.origin + it.pathScope.trimEnd('/') + "/text-to-speech/" + profile.voice }
    fun body(profile: SpeechProfile, text: String): ByteArray = buildJsonObject {
        put("text", text); put("model_id", profile.model!!)
    }.toString().toByteArray(Charsets.UTF_8)
    fun isMp3(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        var offset = 0
        if (bytes[0] == 0x49.toByte() && bytes[1] == 0x44.toByte() && bytes[2] == 0x33.toByte()) {
            if (bytes.size < 10 || bytes[3].toInt() !in 2..4 || (6..9).any { bytes[it].toInt() and 0x80 != 0 }) return false
            val tagBytes = (6..9).fold(0) { size, index -> (size shl 7) or (bytes[index].toInt() and 0x7f) }
            offset = 10 + tagBytes + if (bytes[3].toInt() == 4 && bytes[5].toInt() and 0x10 != 0) 10 else 0
        }
        if (offset.toLong() + 4 >= bytes.size) return false
        val first = bytes[offset].toInt() and 0xff; val second = bytes[offset + 1].toInt() and 0xff
        val third = bytes[offset + 2].toInt() and 0xff
        return first == 0xff && second and 0xe0 == 0xe0 && second and 0x18 != 0x08 && second and 0x06 == 0x02 &&
            third ushr 4 in 1..14 && third and 0x0c != 0x0c
    }
}
