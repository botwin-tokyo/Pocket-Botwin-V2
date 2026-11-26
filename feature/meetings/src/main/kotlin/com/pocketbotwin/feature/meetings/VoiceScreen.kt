package com.pocketbotwin.feature.meetings

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.encodeToString
import java.util.UUID

private val ProfileSaver = Saver<SpeechProfile, String>(save = { ContractJson.format.encodeToString(it) }, restore = { ContractJson.format.decodeFromString<SpeechProfile>(it) })

/**
 * Independent speech profiles. Voice actions never change the active LLM connection.
 * Factories must bind operations to the supplied immutable profile, not re-read its ID
 * after consent: a concurrent settings write must not redirect approved audio/text.
 */
@Composable
fun VoiceScreen(
    profiles: SpeechProfileRepository,
    transcription: (SpeechProfile) -> TranscriptionService?,
    synthesis: (SpeechProfile) -> SpeechSynthesisService?,
    onInsertTranscript: (String) -> Unit,
    modifier: Modifier = Modifier,
    dictationState: StateFlow<DictationState>? = null,
    playbackState: StateFlow<PlaybackState>? = null,
    onFinishDictation: suspend () -> Unit = {},
    onModelDownload: suspend (SpeechProfile) -> Outcome<Unit> = { Outcome.Unsupported("Model download is unavailable") },
    onSaveCredential: suspend (SpeechProfile, String) -> Outcome<Unit> = { _, _ -> Outcome.Unsupported("Credential storage is not configured") },
    mediaStore: PrivateSpeechMediaStore? = null,
    initialReadText: String? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current
    val media = remember(context, mediaStore) { mediaStore ?: PrivateSpeechMediaStore(context) }
    val player = remember(media) { SpeechAudioPlayer(context, media) }
    val storedProfiles by profiles.observeProfiles().collectAsState(emptyList())
    var stt by rememberSaveable(stateSaver = ProfileSaver) { mutableStateOf(defaultProfile(true)) }
    var tts by rememberSaveable(stateSaver = ProfileSaver) { mutableStateOf(defaultProfile(false)) }
    var loaded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(storedProfiles) { if (!loaded && storedProfiles.isNotEmpty()) { storedProfiles.firstOrNull { it.id.value == "voice-stt" }?.let { stt = it }; storedProfiles.firstOrNull { it.id.value == "voice-tts" }?.let { tts = it }; loaded = true } }
    var status by remember { mutableStateOf<String?>(null) }
    var sttCapability by remember { mutableStateOf<SpeechCapability?>(null) }
    var ttsCapability by remember { mutableStateOf<SpeechCapability?>(null) }
    var stage by rememberSaveable { mutableStateOf(DictationState.IDLE) }
    var review by rememberSaveable { mutableStateOf("") }
    var readText by rememberSaveable { mutableStateOf("Hello. This is the selected Pocket Botwin voice.") }
    var appliedReadText by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(initialReadText) {
        if (initialReadText != null && initialReadText != appliedReadText) { readText = initialReadText; appliedReadText = initialReadText }
    }
    var busy by remember { mutableStateOf(false) }
    var activeOperation by remember { mutableStateOf<ActionId?>(null) }
    var operationJob by remember { mutableStateOf<Job?>(null) }
    var currentTranscriber by remember { mutableStateOf<TranscriptionService?>(null) }
    var currentSynthesizer by remember { mutableStateOf<SpeechSynthesisService?>(null) }
    var approval by remember { mutableStateOf<String?>(null) }
    var afterApproval by remember { mutableStateOf<(() -> Unit)?>(null) }
    var importedAudio by remember { mutableStateOf<SpeechInput?>(null) }
    val nativeDictation by (dictationState ?: remember { MutableStateFlow(DictationState.IDLE) }).collectAsState()
    val nativePlayback by (playbackState ?: remember { MutableStateFlow(PlaybackState.IDLE) }).collectAsState()
    val remotePlayback by player.state.collectAsState()
    val meetingRecording by MeetingRecordingService.state.collectAsState()
    LaunchedEffect(nativeDictation) { if (activeOperation != null && currentTranscriber != null) stage = nativeDictation }
    LaunchedEffect(Unit) { media.cleanupExpired() }

    fun cancel() {
        operationJob?.cancel(); player.stop(); stage = DictationState.CANCELLED
        val operation = activeOperation
        if (operation != null) scope.launch { currentTranscriber?.cancel(operation); currentSynthesizer?.stop(operation) }
        importedAudio?.let { old -> scope.launch { media.deleteAudio(old.audioRef) } }; importedAudio = null
        approval = null; afterApproval = null
        status = "Cancelled. Text input remains available."
    }
    val latestCancel by rememberUpdatedState(::cancel)
    DisposableEffect(lifecycle, player) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) latestCancel() }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); latestCancel(); player.close() }
    }
    suspend fun saveProfile(profile: SpeechProfile): Boolean = when (val result = profiles.save(profile)) {
        is WriteResult.Saved -> true
        is WriteResult.Rejected -> { status = result.issues.joinToString { it.message }; false }
        is WriteResult.Failed -> { status = result.error.userMessage; false }
        else -> { status = "Speech profile could not be saved"; false }
    }
    fun startDictation(approved: Boolean, selected: SpeechProfile = stt, selectedAudio: SpeechInput? = importedAudio) {
        if (busy) return
        if (meetingRecording.active) { status = "Stop the meeting recording before starting short dictation"; return }
        val adapter = transcription(selected)
        if (adapter == null) { status = "This transcription adapter is unavailable. Type in the review box instead."; return }
        operationJob = scope.launch {
            busy = true; currentTranscriber = adapter
            val operation = ActionId(UUID.randomUUID().toString()); activeOperation = operation
            try {
                if (!saveProfile(selected)) return@launch
                val input = if (selected.route == SpeechRoute.WHISPER_COMPATIBLE) {
                    selectedAudio?.copy(operationId = operation, profileId = selected.id, remoteTransmissionApproved = approved)
                        ?: run { status = "Select a short audio file before uploading"; return@launch }
                } else SpeechInput(operation, selected.id, "microphone:short-dictation", selected.audioFormat, 0, 0, approved)
                stage = if (selected.route == SpeechRoute.WHISPER_COMPATIBLE) DictationState.PROCESSING else DictationState.RECORDING
                when (val result = adapter.start(input)) {
                    is Outcome.Success -> { review = result.value.text; stage = DictationState.REVIEW; status = "Review and edit before inserting. Nothing has been sent to chat." }
                    is Outcome.Failure -> { stage = DictationState.ERROR; status = result.error.userMessage }
                    is Outcome.Unsupported -> { stage = DictationState.ERROR; status = result.reason }
                }
            } catch (cancelled: CancellationException) { stage = DictationState.CANCELLED; throw cancelled }
              catch (_: Exception) { stage = DictationState.ERROR; status = "Dictation failed. Type below or select another profile." }
            finally {
                selectedAudio?.let { withContext(NonCancellable) { runCatching { media.deleteAudio(it.audioRef) } } }
                busy = false; activeOperation = null; currentTranscriber = null; importedAudio = null
            }
        }
    }
    fun requestDictation() {
        val selected = stt; val selectedAudio = importedAudio
        if (stt.route == SpeechRoute.SYSTEM_RECOGNIZER || stt.route == SpeechRoute.WHISPER_COMPATIBLE) {
            approval = if (stt.route == SpeechRoute.SYSTEM_RECOGNIZER)
                "System recognizer selected. The installed recognition service may send microphone audio to its provider. Its privacy/retention policy applies, and offline operation is not guaranteed. Approve this short dictation?"
            else "Send the selected short audio file (${importedAudio?.sizeBytes ?: 0} bytes) to ${destination(stt)}? Audio only is uploaded. Server retention depends on your endpoint. The private local copy is deleted after processing or cancellation."
            afterApproval = { startDictation(true, selected, selectedAudio) }
        } else startDictation(false)
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) requestDictation() else { stage = DictationState.ERROR; status = "Microphone permission denied. Type your transcript below; phone settings can restore access later." }
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val duration = withContext(Dispatchers.IO) { MediaMetadataRetriever().use { metadata -> metadata.setDataSource(context, uri); metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0 } }
                require(duration in 1..WhisperEndpoint.MAX_DURATION_MILLIS)
                val mime = context.contentResolver.getType(uri)
                require(mime == stt.audioFormat.mimeType || (mime == "audio/x-wav" && stt.audioFormat.mimeType == "audio/wav"))
                importedAudio?.let { media.deleteAudio(it.audioRef) }
                val (ref, size) = media.importAudio(context, uri, stt.audioFormat)
                importedAudio = SpeechInput(ActionId(UUID.randomUUID().toString()), stt.id, ref, stt.audioFormat, size.toLong(), duration)
                status = "Selected locally: ${duration / 1_000}s, $size bytes. Tap Transcribe selected audio to review destination and approve upload."
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { status = "Select a matching audio format, at most 2 minutes and 20 MiB. Existing text is unchanged." }
            finally { busy = false }
        }
    }
    fun play(approved: Boolean, selected: SpeechProfile = tts, text: String = readText) {
        if (busy) return
        if (MeetingRecordingService.state.value.active) { status = "Stop the meeting recording before starting playback"; return }
        val adapter = synthesis(selected) ?: run { status = "This speech adapter is unavailable"; return }
        operationJob = scope.launch {
            busy = true; currentSynthesizer = adapter
            val operation = ActionId(UUID.randomUUID().toString()); activeOperation = operation
            try {
                if (!saveProfile(selected)) return@launch
                when (val result = adapter.synthesize(SpeechOutputRequest(operation, selected.id, text, approved))) {
                    is Outcome.Success -> { if (result.value.audioRef != null) player.play(result.value); status = "Playback completed" }
                    is Outcome.Failure -> status = result.error.userMessage
                    is Outcome.Unsupported -> status = result.reason
                }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { status = "Speech playback failed. Text is still available." }
            finally { busy = false; activeOperation = null; currentSynthesizer = null }
        }
    }
    fun requestPlay() {
        if (meetingRecording.active) { status = "Stop the meeting recording before starting playback"; return }
        if (busy) return
        val selected = tts; val text = readText
        operationJob = scope.launch {
            busy = true
            var playOffline = false
            try {
                if (!saveProfile(selected)) return@launch
                val adapter = synthesis(selected) ?: run { status = "Selected speech adapter is unavailable"; return@launch }
                when (val capability = adapter.probe(selected)) {
                    is Outcome.Success -> {
                        ttsCapability = capability.value
                        if (capability.value.availability == SpeechAvailability.NETWORK_REQUIRED) {
                            approval = "Send the reviewed Read aloud text (${text.length} characters) to ${if (selected.route == SpeechRoute.ANDROID_TTS) "the selected Android TTS engine provider (network voice)" else destination(selected)}? Provider retention depends on your service/account. Local playback audio is deleted after playback or cancellation."
                            afterApproval = { play(true, selected, text) }
                        } else if (capability.value.availability == SpeechAvailability.AVAILABLE_OFFLINE) {
                            playOffline = true
                        } else status = capability.value.reason
                    }
                    is Outcome.Failure -> status = capability.error.userMessage
                    is Outcome.Unsupported -> status = capability.reason
                }
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { status = "Speech capability check failed. Text remains available." }
            finally { busy = false }
            if (playOffline) play(false, selected, text)
        }
    }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeader("VOICE", "Speech profiles are independent of LLM mode")
        if (meetingRecording.active) { Text("A meeting is recording locally. Stop recording before dictation or playback."); OutlinedButton(onClick = { MeetingRecordingService.stop(context) }) { Text("Stop meeting recording") } }
        Text("On-device first when language/model checks pass. No failure silently switches provider. Auto-read is off; playback only starts when you request it.")
        SpeechProfileEditor(true, stt, !busy, onChange = { stt = it; sttCapability = null }, onSave = { scope.launch { if (saveProfile(stt)) status = "STT profile saved" } },
            onSaveCredential = onSaveCredential, onStatus = { status = it })
        OutlinedButton(onClick = { scope.launch { if (saveProfile(stt)) when (val result = transcription(stt)?.probe(stt)) {
            is Outcome.Success -> { sttCapability = result.value; status = result.value.reason }
            is Outcome.Failure -> status = result.error.userMessage
            is Outcome.Unsupported -> status = result.reason
            null -> status = "Selected adapter is unavailable"
        } } }, enabled = !busy) { Text("Check STT capability") }
        sttCapability?.let { Text("STT: ${availabilityLabel(it.availability)}\n${it.reason.orEmpty()}") }
        if (sttCapability?.availability == SpeechAvailability.MODEL_DOWNLOAD_REQUIRED) OutlinedButton(onClick = { scope.launch {
            when (val result = onModelDownload(stt)) { is Outcome.Success -> status = "Model download requested. Check capability again after Android finishes."; is Outcome.Failure -> status = result.error.userMessage; is Outcome.Unsupported -> status = result.reason }
        } }, enabled = !busy) { Text("Request system model download") }
        if (stt.route == SpeechRoute.WHISPER_COMPATIBLE) OutlinedButton(onClick = { audioPicker.launch(arrayOf(stt.audioFormat.mimeType)) }, enabled = !busy) { Text("Select short audio file") }
        Button(onClick = {
            if (stt.route != SpeechRoute.WHISPER_COMPATIBLE && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                stage = DictationState.PERMISSION; microphone.launch(Manifest.permission.RECORD_AUDIO)
            } else requestDictation()
        }, enabled = !busy && (stt.route != SpeechRoute.WHISPER_COMPATIBLE || importedAudio != null)) { Text(if (stt.route == SpeechRoute.WHISPER_COMPATIBLE) "Transcribe selected audio" else "Start short dictation") }
        Text("Dictation: ${stage.name.lowercase().replace('_', ' ')}")
        if (stage == DictationState.RECORDING && busy) Button(onClick = { scope.launch { onFinishDictation() } }) { Text("Finish capture and process") }
        if (busy) OutlinedButton(onClick = ::cancel) { Text("Cancel / stop") }
        TerminalTextField(review, { review = it; if (!busy) stage = DictationState.REVIEW }, Modifier.fillMaxWidth(), label = "Editable transcript / text fallback", minLines = 4)
        Button(onClick = { onInsertTranscript(review); stage = DictationState.INSERTED; status = "Inserted into your draft. Review it in chat before sending." }, enabled = !busy && review.isNotBlank()) { Text("Insert reviewed text into chat") }
        HorizontalDivider()
        SpeechProfileEditor(false, tts, !busy, onChange = { tts = it; ttsCapability = null }, onSave = { scope.launch { if (saveProfile(tts)) status = "TTS profile saved" } },
            onSaveCredential = onSaveCredential, onStatus = { status = it })
        TerminalTextField(readText, { if (!busy) readText = it }, Modifier.fillMaxWidth(), label = "Preview voice / read aloud text", minLines = 3)
        Text("Preview sample: Hello. This is the selected Pocket Botwin voice.", style = MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick = { readText = "Hello. This is the selected Pocket Botwin voice."; requestPlay() }, enabled = !busy) { Text("Preview voice") }
        Button(onClick = ::requestPlay, enabled = !busy && readText.isNotBlank()) { Text("Read aloud") }
        OutlinedButton(onClick = ::cancel, enabled = busy) { Text("Stop playback") }
        ttsCapability?.let { Text("TTS: ${availabilityLabel(it.availability)}\n${it.reason.orEmpty()}") }
        Text("Playback: ${if (tts.route == SpeechRoute.ANDROID_TTS) nativePlayback.name.lowercase() else remotePlayback.name.lowercase()}")
        Text("Pause is unsupported by these adapters. Stop cancels playback; Read aloud restarts from the beginning. Calls, audio-focus loss, and leaving this screen stop playback.", style = MaterialTheme.typography.bodySmall)
        status?.let { InlineError(it) }
    }
    approval?.let { message -> ConfirmationSheet("Approve this voice request", message,
        onConfirm = { val action = afterApproval; approval = null; afterApproval = null; action?.invoke() },
        onDismiss = { approval = null; afterApproval = null; stage = DictationState.CANCELLED }, confirmLabel = "Approve this request") }
}

@Composable
private fun SpeechProfileEditor(stt: Boolean, profile: SpeechProfile, enabled: Boolean, onChange: (SpeechProfile) -> Unit,
    onSave: () -> Unit, onSaveCredential: suspend (SpeechProfile, String) -> Outcome<Unit>, onStatus: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var endpointText by rememberSaveable(profile.id.value, profile.route) { mutableStateOf(profile.endpoint?.let { it.origin + it.pathScope }.orEmpty()) }
    var secret by remember(profile.id.value, profile.route) { mutableStateOf("") }
    var credentialBusy by remember { mutableStateOf(false) }
    LaunchedEffect(profile.endpoint) { if (endpointText.isBlank()) profile.endpoint?.let { endpointText = it.origin + it.pathScope } }
    val remote = profile.route in setOf(SpeechRoute.WHISPER_COMPATIBLE, SpeechRoute.ELEVENLABS, SpeechRoute.VERIFIED_REMOTE)
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text(if (stt) "SPEECH TO TEXT" else "TEXT TO SPEECH", style = MaterialTheme.typography.titleLarge)
        val routes = if (stt) listOf(SpeechRoute.ON_DEVICE, SpeechRoute.SYSTEM_RECOGNIZER, SpeechRoute.WHISPER_COMPATIBLE) else listOf(SpeechRoute.ANDROID_TTS, SpeechRoute.ELEVENLABS, SpeechRoute.VERIFIED_REMOTE)
        routes.forEach { route -> Row(Modifier.fillMaxWidth()) {
            RadioButton(selected = profile.route == route, onClick = { onChange(defaultProfile(stt, route).let { if(route==SpeechRoute.WHISPER_COMPATIBLE)it else it.copy(languageTag=profile.languageTag.takeUnless {tag->tag=="auto"} ?: "en-US") }) }, enabled = enabled)
            TextButton(onClick = { onChange(defaultProfile(stt, route).let { if(route==SpeechRoute.WHISPER_COMPATIBLE)it else it.copy(languageTag=profile.languageTag.takeUnless {tag->tag=="auto"} ?: "en-US") }) }, enabled = enabled) { Text(routeLabel(route)) }
        } }
        if(profile.route==SpeechRoute.WHISPER_COMPATIBLE) Text("English / Mandarin: automatic language detection")
        else TerminalTextField(profile.languageTag, { if (enabled) onChange(profile.copy(languageTag = it)) }, Modifier.fillMaxWidth(), label = "Language tag", singleLine = true)
        if (remote) {
            TerminalTextField(endpointText, { if (enabled) { endpointText = it; onChange(profile.copy(endpoint = EndpointPolicy.validate(it).valueOrNull(), secretRef = null)) } }, Modifier.fillMaxWidth(), label = "HTTPS API base URL", singleLine = true,
                supportingText = "Changing endpoint clears the credential binding. Exact protocol: ${profile.protocol}")
            TerminalTextField(profile.model.orEmpty(), { if (enabled) onChange(profile.copy(model = it)) }, Modifier.fillMaxWidth(), label = "Model ID", singleLine = true)
            if (!stt) TerminalTextField(profile.voice.orEmpty(), { if (enabled) onChange(profile.copy(voice = it)) }, Modifier.fillMaxWidth(), label = "Voice ID", singleLine = true)
            if (stt) { Text("Audio format"); listOf("audio/wav", "audio/mpeg", "audio/mp4", "audio/webm").forEach { mime ->
                TextButton(onClick = { onChange(profile.copy(audioFormat = AudioFormat(mime, if (mime == "audio/wav") MeetingAudioLimits.SAMPLE_RATE else null))) }, enabled = enabled) { Text((if (profile.audioFormat.mimeType == mime) "● " else "○ ") + mime) }
            } } else Text(if (profile.route == SpeechRoute.ELEVENLABS) "Output: MP3, documented mp3_44100_128 default (44.1 kHz). Other formats are not enabled." else "Output: MP3 via the documented audio/speech JSON contract")
            TerminalTextField(profile.timeoutMillis.toString(), { if (enabled) it.toLongOrNull()?.let { value -> onChange(profile.copy(timeoutMillis = value)) } }, Modifier.fillMaxWidth(), label = "Timeout milliseconds", singleLine = true)
            Text("Prefer your own speech proxy for vendor keys. Direct BYOK is encrypted on this device but remains exposed to a compromised device. No shared app key; no universal zero-retention promise.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(secret, { secret = it }, Modifier.fillMaxWidth(), label = { Text("Independent speech API key") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true, enabled = enabled && !credentialBusy)
            Text("${if (profile.secretRef != null) "Credential saved for this endpoint" else "No speech credential saved; an unauthenticated owner proxy may still work"}. STT and TTS do not reuse the LLM key.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { scope.launch {
                credentialBusy = true
                val withRef = profile.copy(secretRef = profile.secretRef ?: SecretRef("${profile.id.value}-key"))
                try { when (val result = onSaveCredential(withRef, secret)) {
                    is Outcome.Success -> { onChange(withRef); onStatus("Speech credential saved for this exact endpoint.") }
                    is Outcome.Failure -> onStatus(result.error.userMessage)
                    is Outcome.Unsupported -> onStatus(result.reason)
                } } finally { secret = ""; credentialBusy = false }
            } }, enabled = enabled && !credentialBusy && secret.isNotBlank() && profile.endpoint != null) { Text("Save this speech credential") }
            Text("Temporary audio is deleted after processing/cancellation, with stale crash files cleaned after one hour. Provider storage has its own policy.", style = MaterialTheme.typography.bodySmall)
        } else if (!stt) {
            TerminalTextField(profile.model.orEmpty(), { if (enabled) onChange(profile.copy(model = it.ifBlank { null })) }, Modifier.fillMaxWidth(), label = "Installed engine package (blank: default)", singleLine = true)
            TerminalTextField(profile.voice.orEmpty(), { if (enabled) onChange(profile.copy(voice = it.ifBlank { null })) }, Modifier.fillMaxWidth(), label = "Installed voice name (blank: offline-first exact locale)", singleLine = true)
            Text("Availability and network requirement are read from the installed engine's actual Voice flags.")
        }
        Button(onClick = onSave, enabled = enabled && !credentialBusy) { Text(if (stt) "Save STT profile" else "Save TTS profile") }
    }
}
private fun defaultProfile(stt: Boolean, route: SpeechRoute = if (stt) SpeechRoute.ON_DEVICE else SpeechRoute.ANDROID_TTS) = if(route==SpeechRoute.WHISPER_COMPATIBLE) WhisperEndpoint.profile() else SpeechProfile(
    SpeechProfileId(if (stt) "voice-stt" else "voice-tts"), if (stt) "Speech to text" else "Text to speech", route, "en-US",
    protocol = when (route) { SpeechRoute.WHISPER_COMPATIBLE -> WhisperEndpoint.PROTOCOL; SpeechRoute.ELEVENLABS -> "elevenlabs-convert-v1"; SpeechRoute.VERIFIED_REMOTE -> "openai-audio-speech-v1"; else -> null },
    audioFormat = AudioFormat(if (stt) "audio/wav" else "audio/mpeg", if (route == SpeechRoute.ELEVENLABS) 44_100 else if (route == SpeechRoute.WHISPER_COMPATIBLE) MeetingAudioLimits.SAMPLE_RATE else null))
private fun destination(profile: SpeechProfile) = profile.endpoint?.let { it.origin + it.pathScope } ?: "the configured speech endpoint"
private fun routeLabel(route: SpeechRoute) = when (route) { SpeechRoute.ON_DEVICE -> "On-device recognizer (capability checked)"; SpeechRoute.SYSTEM_RECOGNIZER -> "System recognizer (may use network)"; SpeechRoute.WHISPER_COMPATIBLE -> "Whisper device (English / Mandarin auto-detect)"; SpeechRoute.ANDROID_TTS -> "Installed Android TTS engine"; SpeechRoute.ELEVENLABS -> "ElevenLabs conversion API / compatible proxy"; SpeechRoute.VERIFIED_REMOTE -> "Documented OpenAI-compatible speech protocol" }
private fun availabilityLabel(value: SpeechAvailability) = when (value) { SpeechAvailability.AVAILABLE_OFFLINE -> "Available offline"; SpeechAvailability.MODEL_DOWNLOAD_REQUIRED -> "Requires model download"; SpeechAvailability.NETWORK_REQUIRED -> "Network required"; SpeechAvailability.UNSUPPORTED_LANGUAGE -> "Unsupported language"; SpeechAvailability.UNAVAILABLE -> "Unavailable"; SpeechAvailability.ERROR -> "Error" }
