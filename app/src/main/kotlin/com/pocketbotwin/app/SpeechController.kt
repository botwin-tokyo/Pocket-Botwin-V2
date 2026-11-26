package com.pocketbotwin.app
import android.content.Context
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.SafeHttpTransport
import com.pocketbotwin.feature.settings.data.SettingsRepository
import com.pocketbotwin.feature.meetings.*
import com.pocketbotwin.adapter.stt.android.AndroidTranscriptionService
import com.pocketbotwin.adapter.stt.whisper.WhisperTranscriptionService
import com.pocketbotwin.adapter.tts.android.AndroidSpeechSynthesisService
import com.pocketbotwin.adapter.tts.elevenlabs.ElevenLabsSpeechSynthesisService
import com.pocketbotwin.adapter.tts.remote.RemoteSpeechSynthesisService
/** Created only when the user opens Voice. No route is an implicit fallback for another. */
class SpeechController(context:Context,private val settings:SettingsRepository,private val secrets:SecretStore) {
 val media=PrivateSpeechMediaStore(context)
 val recordings=DurableMeetingAudioStore(context)
 private val meetingTranscriber by lazy {MeetingRecordingTranscriber(recordings,media,settings)}
 val androidStt=AndroidTranscriptionService(context,settings)
 val androidTts=AndroidSpeechSynthesisService(context,settings)
 private val transport=SafeHttpTransport()
 private val whisper by lazy { WhisperTranscriptionService(settings,secrets,transport,media::readAudio,media::deleteAudio) }
 private val eleven by lazy { ElevenLabsSpeechSynthesisService(settings,secrets,transport,media::saveAudio,media::deleteAudio) }
 private val remote by lazy { RemoteSpeechSynthesisService(settings,secrets,transport,media::saveAudio,media::deleteAudio) }
 fun transcription(profile:SpeechProfile):TranscriptionService?=when(profile.route){SpeechRoute.ON_DEVICE,SpeechRoute.SYSTEM_RECOGNIZER->androidStt.forApprovedProfile(profile);SpeechRoute.WHISPER_COMPATIBLE->whisper.forApprovedProfile(profile);else->null}
 fun synthesis(profile:SpeechProfile):SpeechSynthesisService?=when(profile.route){SpeechRoute.ANDROID_TTS->androidTts.forApprovedProfile(profile);SpeechRoute.ELEVENLABS->eleven.forApprovedProfile(profile);SpeechRoute.VERIFIED_REMOTE->remote.forApprovedProfile(profile);else->null}
 suspend fun saveCredential(profile:SpeechProfile,key:String):Outcome<Unit> {
  val endpoint=profile.endpoint ?: return Outcome.Unsupported("Enter the exact HTTPS endpoint")
  val protocol=profile.protocol ?: return Outcome.Unsupported("Choose a supported speech protocol")
  val ref=profile.secretRef ?: return Outcome.Unsupported("No credential reference was prepared")
  if(key.isBlank())return Outcome.Unsupported("Enter a nonempty independent speech credential")
  // Clear the old reference first; a failed rotation is safely unauthenticated, never cross-bound.
  if(settings.save(profile.copy(secretRef=null)) !is WriteResult.Saved)return Outcome.Unsupported("The speech profile could not be saved")
  val stored=SecretMaterial(key.toByteArray()).use { secrets.store(CredentialBinding(ref,protocol,endpoint),it) }
  if(stored !is Outcome.Success)return stored
  return if(settings.save(profile) is WriteResult.Saved)Outcome.Success(Unit) else Outcome.Unsupported("Credential encrypted but profile update failed. Save this profile again before use")
 }
 suspend fun transcribeRecording(session:RecordedMeetingSession,approvedProfile:SpeechProfile):Outcome<String> {
  if(approvedProfile.route!=SpeechRoute.WHISPER_COMPATIBLE || approvedProfile.audioFormat!=MeetingAudioLimits.FORMAT)return Outcome.Unsupported("Configure a Whisper-compatible WAV 16 kHz mono profile, then review the audio destination")
  return meetingTranscriber.transcribe(session,approvedProfile,whisper.forApprovedProfile(approvedProfile),remoteTransmissionApproved=true)
 }
 suspend fun openStream(profile:SpeechProfile,onText:suspend (String)->Unit) = com.pocketbotwin.adapter.stt.whisper.WhisperStreamingService(secrets).open(profile,onText)
 fun close(){androidStt.close();androidTts.close()}
}
