package com.pocketbotwin.adapter.stt.whisper

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import okhttp3.MultipartBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Owner Whisper HTTP contract; all phone callers share one in-flight accelerator request. */
class WhisperTranscriptionService(
    private val profiles: SpeechProfileRepository,
    private val secrets: SecretStore,
    private val transport: HttpTransport,
    private val readAudio: suspend (audioRef: String, maxBytes: Int) -> ByteArray,
    private val deleteAudio: suspend (audioRef: String) -> Unit,
) : TranscriptionService {
    companion object { private val accelerator = WhisperAccelerator.mutex }
    private val jobs = ConcurrentHashMap<ActionId, Job>()
    override suspend fun probe(profile: SpeechProfile): Outcome<SpeechCapability> {
        val error = WhisperProtocol.validate(profile)
        return if (error != null) Outcome.Failure(AppError("speech", "probe", "PROFILE_INVALID", error))
        else Outcome.Success(SpeechCapability(profile.id, SpeechAvailability.NETWORK_REQUIRED, System.currentTimeMillis(),
            "Protocol settings validated locally; server/auth not tested. Explicit audio approval is required. Provider-side retention depends on your endpoint.",
            supportsLongAudio = false, maxDurationMillis = WhisperProtocol.MAX_DURATION_MS, maxBytes = WhisperProtocol.MAX_AUDIO_BYTES.toLong()))
    }
    override suspend fun start(input: SpeechInput): Outcome<Transcript> = startInternal(input, null)
    /** A reviewed immutable profile snapshot prevents settings changes from redirecting approved audio. */
    fun forApprovedProfile(profile: SpeechProfile): TranscriptionService = object : TranscriptionService {
        override suspend fun probe(profile: SpeechProfile) = this@WhisperTranscriptionService.probe(profile)
        override suspend fun start(input: SpeechInput) = startInternal(input, profile)
        override suspend fun cancel(operationId: ActionId) = this@WhisperTranscriptionService.cancel(operationId)
    }
    private suspend fun startInternal(input: SpeechInput, approvedProfile: SpeechProfile?): Outcome<Transcript> = coroutineScope {
        val job = currentCoroutineContext().job
        if (jobs.putIfAbsent(input.operationId, job) != null) return@coroutineScope failure("BUSY", "This transcription is already running")
        var audio: ByteArray? = null
        var multipart: ByteArray? = null
        var profile: SpeechProfile? = null
        var consumed = false
        var responseBytes: ByteArray? = null
        try {
            profile = approvedProfile ?: profiles.observeProfiles().first().firstOrNull { it.id == input.profileId }
                ?: return@coroutineScope failure("PROFILE_MISSING", "Select a speech profile")
            if (profile.id != input.profileId) return@coroutineScope failure("PROFILE_CHANGED", "Review the selected speech profile again")
            WhisperProtocol.validate(profile)?.let { return@coroutineScope failure("PROFILE_INVALID", it) }
            if (!input.remoteTransmissionApproved) return@coroutineScope failure("CONSENT_REQUIRED", "Approve the selected audio and exact transcription endpoint before upload")
            if (input.sizeBytes !in 1..WhisperProtocol.MAX_AUDIO_BYTES.toLong() || input.durationMillis !in 1..WhisperProtocol.MAX_DURATION_MS)
                return@coroutineScope failure("AUDIO_LIMIT", "Audio must be at most 20 MiB and 2 minutes. Longer meetings use one-minute segments.")
            if (input.format.mimeType !in WhisperProtocol.MIME_EXTENSIONS || input.format != profile.audioFormat)
                return@coroutineScope failure("AUDIO_FORMAT", "Audio format must match the selected protocol profile")
            currentCoroutineContext().ensureActive()
            consumed = true
            audio = readAudio(input.audioRef, WhisperProtocol.MAX_AUDIO_BYTES)
            if (audio.size.toLong() != input.sizeBytes || audio.size > WhisperProtocol.MAX_AUDIO_BYTES)
                return@coroutineScope failure("AUDIO_SIZE", "Selected audio changed or exceeded the size limit")
            if (!WhisperProtocol.matchesContainer(input.format.mimeType, audio))
                return@coroutineScope failure("AUDIO_FORMAT", "Selected file does not match its declared audio container")
            if (input.format.mimeType == "audio/wav" && !WhisperProtocol.matchesWavFormat(audio, input.format, input.durationMillis))
                return@coroutineScope failure("AUDIO_FORMAT", "WAV sample rate, channels or duration differ from the reviewed profile")
            val encoded = WhisperProtocol.multipart(profile, input.format, audio)
            multipart = encoded.bytes
            val headers = mutableMapOf("Content-Type" to encoded.contentType, "Accept" to "application/json", "User-Agent" to "PocketBotwin/1.0")
            profile.secretRef?.let { ref ->
                when (val secret = secrets.read(CredentialBinding(ref, WhisperProtocol.ID, profile.endpoint!!))) {
                    is Outcome.Success -> secret.value.use { material ->
                        val key = material.bytes.toString(Charsets.UTF_8)
                        if (key.isBlank() || key.length > 8_192 || key.any { it.isISOControl() }) return@coroutineScope failure("CREDENTIAL_INVALID", "Speech credential is empty or contains invalid characters")
                        headers["Authorization"] = "Bearer $key"
                    }
                    is Outcome.Failure -> return@coroutineScope secret
                    is Outcome.Unsupported -> return@coroutineScope secret
                }
            }
            currentCoroutineContext().ensureActive()
            val response = withTimeout(profile.timeoutMillis.coerceIn(1_000, 120_000)) {
                accelerator.withLock {
                    var attempt=0
                    var response:HttpResponse
                    while(true) {
                        response=transport.execute(HttpRequest(WhisperProtocol.url(profile), "POST", headers, multipart, profile.timeoutMillis.toInt(), 1_000_000))
                        if(response.status!=429 || ++attempt>=3)break
                        val retry=response.headers.entries.firstOrNull {it.key.equals("Retry-After",true)}?.value?.firstOrNull()
                        val waitMillis=WhisperProtocol.retryDelay(retry)
                        response.body.fill(0)
                        delay(waitMillis)
                    }
                    response
                }
            }
            responseBytes = response.body
            currentCoroutineContext().ensureActive()
            if (response.status !in 200..299) return@coroutineScope httpFailure(response.status)
            val mime = response.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value?.firstOrNull()?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
            if (mime != "application/json" || response.body.size > 1_000_000) return@coroutineScope failure("BAD_RESPONSE", "Transcription endpoint did not return bounded JSON")
            val body = Json.parseToJsonElement(response.text()).jsonObject
            val text = body["text"]?.jsonPrimitive?.takeIf { it.isString }?.content
                ?: return@coroutineScope failure("BAD_RESPONSE", "Transcription endpoint did not return a JSON text field")
            if (text.isBlank() || text.length > 200_000) return@coroutineScope failure("BAD_RESPONSE", "Transcription was empty or too large")
            Outcome.Success(Transcript(input.operationId, text, body["language"]?.jsonPrimitive?.contentOrNull,
                Provenance(WhisperProtocol.ID, profile.endpoint!!.origin, System.currentTimeMillis())))
        } catch (_: TimeoutCancellationException) { currentCoroutineContext().ensureActive(); failure("TIMEOUT", "Transcription timed out. No retry was automatically sent.") }
          catch (cancelled: CancellationException) { throw cancelled }
          catch (_: Exception) { failure("TRANSCRIPTION_FAILED", "Audio could not be transcribed. Check endpoint, format, and credentials.") }
        finally {
            audio?.fill(0); multipart?.fill(0); responseBytes?.fill(0); jobs.remove(input.operationId, job)
            if (consumed && profile?.retention?.deleteAfterProcessing == true) withContext(NonCancellable) { runCatching { deleteAudio(input.audioRef) } }
        }
    }
    override suspend fun cancel(operationId: ActionId): Outcome<Unit> { jobs[operationId]?.cancel(); return Outcome.Success(Unit) }
    private fun httpFailure(status: Int) = failure("HTTP_$status", when (status) {
        401, 403 -> "Transcription credentials were rejected"
        429 -> "Transcription rate limit reached; retry later"
        413 -> "Endpoint rejected the audio size"
        else -> "Transcription endpoint returned HTTP $status"
    })
    private fun failure(code: String, message: String) = Outcome.Failure(AppError("speech", "transcription", code, message))
}

object WhisperProtocol {
    const val ID = WhisperEndpoint.PROTOCOL
    const val MAX_AUDIO_BYTES = 20 * 1024 * 1024
    const val MAX_DURATION_MS = WhisperEndpoint.MAX_DURATION_MILLIS
    val MIME_EXTENSIONS = mapOf("audio/wav" to "wav", "audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/webm" to "webm")
    fun validate(profile: SpeechProfile): String? = when {
        profile.route != SpeechRoute.WHISPER_COMPATIBLE || profile.protocol != ID -> "Select the Agent Whisper transcription profile"
        profile.endpoint?.let { EndpointPolicy.validate(it.origin + it.pathScope) } !is ValidationResult.Valid -> "Enter a valid HTTPS API base endpoint"
        profile.model != WhisperEndpoint.MODEL -> "Use whisper-small for this Whisper device"
        profile.audioFormat.mimeType !in MIME_EXTENSIONS -> "Supported audio: WAV, MP3, M4A, or WebM"
        profile.audioFormat.channels !in 1..2 || (profile.audioFormat.sampleRateHz?.let { it !in 8_000..48_000 } == true) -> "Use mono/stereo audio between 8 and 48 kHz"
        profile.timeoutMillis !in 1_000..120_000 -> "Use a timeout from 1 to 120 seconds"
        profile.languageTag != "auto" -> "Whisper detects English and Mandarin automatically; use auto"
        else -> null
    }
    fun url(profile: SpeechProfile) = profile.endpoint!!.let { it.origin + it.pathScope.trimEnd('/') + "/audio/transcriptions" }
    fun matchesContainer(mime: String, bytes: ByteArray): Boolean {
        fun text(offset: Int, value: String) = bytes.size >= offset + value.length && bytes.copyOfRange(offset, offset + value.length).toString(Charsets.US_ASCII) == value
        return when (mime) {
            "audio/wav" -> wavInfo(bytes) != null
            "audio/mpeg" -> text(0, "ID3") || (bytes.size >= 2 && bytes[0].toInt() and 0xff == 0xff && bytes[1].toInt() and 0xe0 == 0xe0)
            "audio/mp4" -> text(4, "ftyp")
            "audio/webm" -> bytes.size >= 4 && bytes.take(4) == listOf(0x1a.toByte(), 0x45.toByte(), 0xdf.toByte(), 0xa3.toByte())
            else -> false
        }
    }
    private data class WavInfo(val sampleRate: Int, val channels: Int, val durationMillis: Long)
    private fun wavInfo(bytes: ByteArray): WavInfo? = runCatching {
        require(bytes.size >= 46)
        val buffer = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        fun tag(offset: Int) = bytes.copyOfRange(offset, offset + 4).toString(Charsets.US_ASCII)
        require(tag(0) == "RIFF" && tag(8) == "WAVE" && buffer.getInt(4).toLong() + 8 == bytes.size.toLong())
        var offset = 12; var channels = 0; var rate = 0; var block = 0; var data = 0L
        while (offset + 8 <= bytes.size) {
            val kind = tag(offset); val size = buffer.getInt(offset + 4)
            require(size >= 0 && size.toLong() + offset + 8 <= bytes.size)
            if (kind == "fmt ") {
                require(size >= 16)
                val encoding = buffer.getShort(offset + 8).toInt() and 0xffff
                channels = buffer.getShort(offset + 10).toInt() and 0xffff; rate = buffer.getInt(offset + 12)
                val byteRate = buffer.getInt(offset + 16); block = buffer.getShort(offset + 20).toInt() and 0xffff
                val bits = buffer.getShort(offset + 22).toInt() and 0xffff
                require(encoding in setOf(1, 3) && channels in 1..2 && rate in 8_000..48_000 && bits in setOf(8, 16, 24, 32))
                require((encoding != 3 || bits == 32) && block == channels * bits / 8 && byteRate == rate * block)
            }
            if (kind == "data") data += size
            offset += 8 + size + size % 2
        }
        require(rate > 0 && block > 0 && data > 0 && data % block == 0L)
        WavInfo(rate, channels, data * 1_000 / (rate * block))
    }.getOrNull()
    fun wavMetadata(bytes:ByteArray):Pair<AudioFormat,Long>? = wavInfo(bytes)?.let {AudioFormat("audio/wav",it.sampleRate,it.channels) to it.durationMillis}
    fun matchesWavFormat(bytes: ByteArray, format: AudioFormat, durationMillis: Long): Boolean {
        val info = wavInfo(bytes) ?: return false
        return info.channels == format.channels && (format.sampleRateHz == null || info.sampleRate == format.sampleRateHz) &&
            kotlin.math.abs(info.durationMillis - durationMillis) <= 100 && info.durationMillis in 1..MAX_DURATION_MS
    }
    data class Multipart(val bytes:ByteArray,val contentType:String)
    fun multipart(profile: SpeechProfile, format: AudioFormat, audio: ByteArray): Multipart {
        require(validate(profile) == null && audio.size <= MAX_AUDIO_BYTES)
        val body=MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model",WhisperEndpoint.MODEL)
            .addFormDataPart("file","dictation.${MIME_EXTENSIONS.getValue(format.mimeType)}",audio.toRequestBody(format.mimeType.toMediaType()))
            .build()
        val bytes=Buffer().use {buffer -> body.writeTo(buffer);buffer.readByteArray()}
        require(bytes.size<=25*1024*1024)
        return Multipart(bytes,body.contentType().toString())
    }
    internal fun retryDelay(value:String?,now:Long=System.currentTimeMillis()):Long {
        val seconds=value?.toLongOrNull()
        if(seconds!=null)return seconds.coerceIn(1,Long.MAX_VALUE/1000)*1000
        return runCatching {ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()-now}
            .getOrDefault(2000).coerceAtLeast(1000)
    }
}
