package com.pocketbotwin.feature.meetings

import com.pocketbotwin.core.contracts.ContractJson

import com.pocketbotwin.core.contracts.SpeechProfileRepository
import com.pocketbotwin.core.contracts.TranscriptionService
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.util.UUID

/** Explicit foreground batch only; no worker, retry loop or upload-on-resume. */
class MeetingRecordingTranscriber(
    private val recordings: DurableMeetingAudioStore,
    private val profiles: SpeechProfileRepository,
    private val saveTemporary: suspend (ActionId, ByteArray, AudioFormat) -> String,
    private val deleteTemporary: suspend (String) -> Unit,
) {
    constructor(recordings: DurableMeetingAudioStore, media: PrivateSpeechMediaStore, profiles: SpeechProfileRepository) :
        this(recordings, profiles, media::saveAudio, media::deleteAudio)
    private val lock = Mutex()
    suspend fun transcribe(session: RecordedMeetingSession, approvedProfile: SpeechProfile,
                           service: TranscriptionService, remoteTransmissionApproved: Boolean): Outcome<String> {
        if (!lock.tryLock()) return failure("BUSY", "Meeting transcription is already running")
        try {
            if (!remoteTransmissionApproved) return failure("CONSENT_REQUIRED", "Review this recording and the exact transcription endpoint first")
            if (approvedProfile.route != SpeechRoute.WHISPER_COMPATIBLE || approvedProfile.audioFormat != MeetingAudioLimits.FORMAT)
                return failure("AUDIO_FORMAT", "Select a Whisper-compatible profile using WAV, 16 kHz, mono")
            val current = withContext(Dispatchers.IO) { recordings.get(session.id) }
                ?: return failure("MISSING", "This recording is unavailable")
            if (current.status == MeetingRecordingStatus.RECORDING || current.segments.isEmpty() || current.segments != session.segments)
                return failure("RECORDING_CHANGED", "Stop recording and review the finalized segments before transcription")
            val fingerprint = java.security.MessageDigest.getInstance("SHA-256").digest(ContractJson.format.encodeToString(approvedProfile).toByteArray())
                .joinToString("") { "%02x".format(it) }
            val assembled = mutableListOf<String>()
            for (segment in current.segments.sortedBy { it.ordinal }) {
                currentCoroutineContext().ensureActive()
                if (profiles.observeProfiles().first().firstOrNull { it.id == approvedProfile.id } != approvedProfile)
                    return failure("PROFILE_CHANGED", "Speech settings changed. Review the destination and approve again.")
                val cached = current.transcripts.singleOrNull { it.segmentId == segment.id && it.profileFingerprint == fingerprint }
                if (cached != null) {
                    assembled += "[Segment ${segment.ordinal + 1} • ${segment.durationMillis / 1_000}s]\n${cached.text}"
                    continue
                }
                var ref: String? = null
                val operationId = ActionId(UUID.randomUUID().toString())
                try {
                    val bytes = withContext(Dispatchers.IO) { recordings.readSegment(current.id, segment.id) }
                    try { ref = saveTemporary(operationId, bytes, MeetingAudioLimits.FORMAT) } finally { bytes.fill(0) }
                    currentCoroutineContext().ensureActive()
                    when (val result = service.start(SpeechInput(operationId, approvedProfile.id, checkNotNull(ref), MeetingAudioLimits.FORMAT,
                        segment.sizeBytes, segment.durationMillis, remoteTransmissionApproved = true))) {
                        is Outcome.Success -> {
                            if (assembled.sumOf { it.length } + result.value.text.length > MeetingValidation.MAX_TRANSCRIPT - current.segments.size * 80)
                                return failure("TEXT_LIMIT", "Transcript exceeds the 80,000-character editor limit. Completed segment transcripts remain local.")
                            withContext(Dispatchers.IO) { recordings.saveTranscript(current.id, SegmentTranscript(segment.id, result.value.text,
                                result.value.provenance.source, result.value.provenance.sourceId, result.value.provenance.capturedAtEpochMillis ?: System.currentTimeMillis(), fingerprint)) }
                            assembled += "[Segment ${segment.ordinal + 1} • ${segment.durationMillis / 1_000}s]\n${result.value.text}"
                        }
                        is Outcome.Failure -> return result
                        is Outcome.Unsupported -> return result
                    }
                } finally {
                    withContext(NonCancellable) {
                        runCatching { service.cancel(operationId) }
                        ref?.let { runCatching { deleteTemporary(it) } }
                    }
                }
            }
            return Outcome.Success(assembled.joinToString("\n\n"))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return failure("TRANSCRIPTION_FAILED", "Meeting transcription stopped. Completed segments stay local; no background retry is scheduled.") }
        finally { lock.unlock() }
    }
    private fun failure(code: String, message: String) = Outcome.Failure(AppError("meetings", "transcription", code, message))
}

/** Saved in MeetingDraft.source so provenance survives raw-audio retention cleanup. */
fun RecordedMeetingSession.transcriptSource(): String = buildJsonObject {
    put("kind", if (liveText.isNotBlank()) "websocket-microphone" else "segmented-microphone"); put("recordingId", id); put("format", "pcm16-wav-16000-mono")
    put("segments", buildJsonArray { segments.forEach { segment -> add(buildJsonObject {
        put("id", segment.id); put("sha256", segment.sha256); put("startedAtMillis", segment.startedAtMillis); put("durationMillis", segment.durationMillis)
        transcripts.singleOrNull { it.segmentId == segment.id }?.let { transcript ->
            put("profileFingerprint", transcript.profileFingerprint); put("provider", transcript.provider); put("sourceId", transcript.sourceId); put("transcribedAtMillis", transcript.createdAtMillis)
        }
    }) } })
}.toString()

/** Cleanup only after the full reviewed source has been persisted in the owning Meetings store. */
fun DurableMeetingAudioStore.deleteProcessedRecording(savedMeeting: MeetingDraft) {
    val source = runCatching { Json.parseToJsonElement(savedMeeting.source).jsonObject }.getOrNull() ?: return
    if (source["kind"]?.jsonPrimitive?.content !in setOf("segmented-microphone", "websocket-microphone")) return
    val sessionId = source["recordingId"]?.jsonPrimitive?.content ?: return
    val session = get(sessionId) ?: return
    if (session.meetingId == savedMeeting.id && session.status != MeetingRecordingStatus.RECORDING && session.deleteAfterTranscription &&
        session.segments.isNotEmpty() && ((session.streamComplete && session.liveText.isNotBlank() && savedMeeting.transcript == session.liveText) || session.segments.all { segment -> session.transcripts.any { it.segmentId == segment.id } })) delete(session.id)
}
