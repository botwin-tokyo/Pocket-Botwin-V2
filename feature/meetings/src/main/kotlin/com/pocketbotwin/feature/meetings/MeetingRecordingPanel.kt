package com.pocketbotwin.feature.meetings

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.pocketbotwin.core.designsystem.ClippedPanel
import com.pocketbotwin.core.designsystem.ConfirmationSheet
import com.pocketbotwin.core.model.SpeechProfile
import kotlinx.coroutines.*

@Composable
internal fun MeetingRecordingPanel(
    meetingId: String, savedRevision: Long, busy: Boolean, onBusyChange: (Boolean) -> Unit,
    onPrepareRecording: suspend () -> Boolean, onTranscript: (String, String) -> Unit,
    streamProfile: SpeechProfile?, onConfigureVoice: (() -> Unit)?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { DurableMeetingAudioStore(context) }
    val recording by MeetingRecordingService.state.collectAsState()
    var sessions by remember { mutableStateOf(emptyList<RecordedMeetingSession>()) }
    var retain by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<RecordedMeetingSession?>(null) }
    var recovered by remember { mutableStateOf<String?>(null) }
    suspend fun refresh() {
        sessions = withContext(Dispatchers.IO) {
            if (!MeetingRecordingService.state.value.active) store.recoverInterrupted()
            store.cleanupExpired(); store.sessions(meetingId)
        }
    }
    LaunchedEffect(meetingId, savedRevision, recording.active) {
        runCatching { refresh() }.onFailure { status = "Recording storage could not be read" }
        if (!recording.active && recording.meetingId == meetingId) {
            sessions.firstOrNull { it.id == recording.sessionId && it.liveText.isNotBlank() && it.id != recovered }?.let {
                recovered = it.id; onTranscript(it.liveText, it.transcriptSource())
            }
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        status = "Tap Start meeting to begin after granting microphone and notification access."
    }
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text(if (recording.active) "LIVE MEETING" else "MEETING RECORDER", style = MaterialTheme.typography.titleMedium)
        Text("Live transcription · English / 中文", style = MaterialTheme.typography.bodyMedium)
        Text("Audio streams to your Whisper device. Completed text is saved on this phone. Let participants know before recording.", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        if (recording.active) {
            val seconds = recording.durationMillis / 1000
            Text("%02d:%02d".format(seconds / 60, seconds % 60), style = MaterialTheme.typography.headlineLarge)
            LinearProgressIndicator(progress = { recording.level }, modifier = Modifier.fillMaxWidth())
            Text(recording.message, style = MaterialTheme.typography.bodySmall)
            Button(onClick = { MeetingRecordingService.stop(context) }, enabled = !recording.finishing) { Text(if (recording.finishing) "Finishing…" else "Stop meeting") }
            if (recording.finishing) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (recording.liveText.isNotBlank()) Text(recording.liveText, style = MaterialTheme.typography.bodyLarge)
            else Text("Your transcript will appear here as you speak.", style = MaterialTheme.typography.bodySmall)
        } else {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(retain, { retain = it }, enabled = !busy)
                Text("Keep audio for 7 days")
            }
            Text(if (retain) "Audio expires in 7 days." else "Audio expires in 24 hours; completed audio can be deleted after saving the transcript.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = {
                val required = buildList {
                    add(Manifest.permission.RECORD_AUDIO)
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                }.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
                if (required.isNotEmpty()) permission.launch(required.toTypedArray())
                else scope.launch {
                    onBusyChange(true)
                    try {
                        if (onPrepareRecording()) MeetingRecordingService.startFromUserGesture(requireNotNull(context.activity()), meetingId, retain, requireNotNull(streamProfile))
                        else status = "Enter a meeting title first."
                    } catch (_: Exception) { status = "Could not start. Check microphone access and enable meeting recording notifications in Android settings." }
                    finally { onBusyChange(false) }
                }
            }, enabled = !busy && streamProfile?.secretRef != null) { Text("Start meeting") }
            if (streamProfile?.secretRef == null) {
                Text("Set up your Whisper credential to start live transcription.")
                onConfigureVoice?.let { TextButton(onClick = it) { Text("Open Voice settings") } }
            }
            if (recording.meetingId == meetingId) Text(recording.message, style = MaterialTheme.typography.bodySmall)
        }
        sessions.filter { it.status != MeetingRecordingStatus.RECORDING }.take(20).forEach { session ->
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text("${session.durationMillis / 1000}s recording · ${if (session.streamComplete) "transcribed" else "saved audio / partial transcript"}")
            if (!session.streamComplete && session.segments.isNotEmpty() && streamProfile != null) TextButton(onClick = {
                scope.launch {
                    onBusyChange(true)
                    try {
                        val text = withContext(Dispatchers.IO) {
                            val host = context.applicationContext as com.pocketbotwin.core.contracts.LiveTranscriptionHost
                            val bytes = session.segments.sumOf { it.sizeBytes - 44 }
                            deliverMeetingAudio(store, session.id, kotlinx.coroutines.flow.MutableStateFlow(CapturedPcm(bytes, true)),
                                { receive -> host.openLiveTranscription(streamProfile, receive) }, {})
                            requireNotNull(store.get(session.id)).liveText
                        }
                        if (text.isNotBlank()) onTranscript(text, session.transcriptSource())
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { status = "Whisper could not finish. Saved audio can be retried." }
                    finally { onBusyChange(false); refresh() }
                }
            }, enabled = !busy && !recording.active) { Text("Resume transcription") }
            if (session.liveText.isNotBlank()) TextButton(onClick = { onTranscript(session.liveText, session.transcriptSource()) }, enabled = !busy && !recording.active) { Text("Restore saved transcript") }
            if (session.transcripts.isNotEmpty()) TextButton(onClick = { onTranscript(session.transcripts.joinToString("\n") { it.text }, session.transcriptSource()) }, enabled = !busy && !recording.active) { Text("Restore earlier transcript") }
            TextButton(onClick = { confirmDelete = session }, enabled = !busy && !recording.active) { Text("Delete recording") }
        }
        status?.let { Text(it) }
    }
    confirmDelete?.let { session -> ConfirmationSheet("Delete recording?", "This removes the saved audio and cached transcript. A transcript already saved to the meeting remains available.",
        onConfirm = { confirmDelete = null; scope.launch { withContext(Dispatchers.IO) { store.delete(session.id) }; refresh() } },
        onDismiss = { confirmDelete = null }, confirmLabel = "Delete recording") }
}
private tailrec fun Context.activity(): Activity? = when(this) { is Activity -> this; is ContextWrapper -> baseContext.activity(); else -> null }
