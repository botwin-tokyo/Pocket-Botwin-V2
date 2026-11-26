package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable

/** Owner-operated Whisper device, with automatic source-language detection. */
object WhisperEndpoint {
    const val PATH = "/v1"
    const val PROTOCOL = "agent-whisper-http-v1"
    const val MODEL = "whisper-small"
    const val MAX_DURATION_MILLIS = 120_000L
    fun profile(id:SpeechProfileId=SpeechProfileId("voice-stt")) = SpeechProfile(
        id,"Whisper",SpeechRoute.WHISPER_COMPATIBLE,"auto",null,PROTOCOL,MODEL,
        audioFormat=AudioFormat("audio/wav",16_000,1),timeoutMillis=120_000)
}

@Serializable enum class SpeechRoute { ON_DEVICE, SYSTEM_RECOGNIZER, WHISPER_COMPATIBLE, ANDROID_TTS, ELEVENLABS, VERIFIED_REMOTE }
@Serializable enum class SpeechAvailability { AVAILABLE_OFFLINE, MODEL_DOWNLOAD_REQUIRED, NETWORK_REQUIRED, UNSUPPORTED_LANGUAGE, UNAVAILABLE, ERROR }
@Serializable data class AudioFormat(val mimeType: String, val sampleRateHz: Int? = null, val channels: Int = 1)
@Serializable data class AudioRetentionPolicy(val deleteAfterProcessing: Boolean = true, val retainUntilEpochMillis: Long? = null)
@Serializable data class SpeechProfile(
    val id: SpeechProfileId,
    val label: String,
    val route: SpeechRoute,
    val languageTag: String,
    val endpoint: EndpointIdentity? = null,
    val protocol: String? = null,
    val model: String? = null,
    val voice: String? = null,
    val secretRef: SecretRef? = null,
    val audioFormat: AudioFormat = AudioFormat("audio/wav"),
    val timeoutMillis: Long = 30_000,
    val retention: AudioRetentionPolicy = AudioRetentionPolicy(),
)
@Serializable data class SpeechCapability(
    val profileId: SpeechProfileId,
    val availability: SpeechAvailability,
    val checkedAtEpochMillis: Long,
    val reason: String? = null,
    val supportsPause: Boolean = false,
    val supportsLongAudio: Boolean = false,
    val maxDurationMillis: Long? = null,
    val maxBytes: Long? = null,
)
@Serializable data class SpeechInput(val operationId: ActionId, val profileId: SpeechProfileId, val audioRef: String, val format: AudioFormat, val sizeBytes: Long, val durationMillis: Long, val remoteTransmissionApproved: Boolean = false)
@Serializable data class Transcript(val operationId: ActionId, val text: String, val languageTag: String?, val provenance: Provenance)
@Serializable data class SpeechOutputRequest(val operationId: ActionId, val profileId: SpeechProfileId, val text: String, val remoteTransmissionApproved: Boolean = false)
@Serializable data class SpeechOutput(val operationId: ActionId, val audioRef: String?, val format: AudioFormat)
@Serializable enum class DictationState { IDLE, PERMISSION, RECORDING, PROCESSING, REVIEW, INSERTED, CANCELLED, ERROR }
@Serializable enum class PlaybackState { IDLE, PREPARING, PLAYING, PAUSED, STOPPED, COMPLETED, ERROR }
@Serializable data class RecordingSegment(val id: String, val audioRef: String, val startedAtEpochMillis: Long, val durationMillis: Long)
@Serializable data class MeetingRecord(val id: RecordId, val title: String, val segments: List<RecordingSegment> = emptyList(), val transcript: String = "", val transcriptRevision: Long = 0, val summaryNoteId: RecordId? = null, val retention: AudioRetentionPolicy = AudioRetentionPolicy())
