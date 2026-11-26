package com.pocketbotwin.feature.meetings

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.pocketbotwin.core.contracts.NoteRepository
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import java.util.UUID

@Composable
fun MeetingsScreen(
    repository: RoomMeetingRepository,
    notes: NoteRepository,
    onRequestSummary: suspend (String) -> Outcome<String>,
    summaryDestination: String,
    modifier: Modifier = Modifier,
    onShortDictation: (() -> Unit)? = null,
    onOpenNote: ((RecordRef) -> Unit)? = null,
    streamProfile: SpeechProfile? = null,
    onConfigureVoice: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val records by repository.observe().collectAsState(emptyList())
    var id by rememberSaveable { mutableStateOf(UUID.randomUUID().toString()) }
    var title by rememberSaveable { mutableStateOf("") }
    var transcript by rememberSaveable { mutableStateOf("") }
    var summary by rememberSaveable { mutableStateOf("") }
    var revision by rememberSaveable { mutableLongStateOf(0L) }
    var transcriptRevision by rememberSaveable { mutableLongStateOf(0L) }
    var summaryRevision by rememberSaveable { mutableStateOf<Long?>(null) }
    var noteId by rememberSaveable { mutableStateOf<String?>(null) }
    var source by rememberSaveable { mutableStateOf("reviewed-text") }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val recording by MeetingRecordingService.state.collectAsState()
    val locked = busy || recording.active
    var consent by remember { mutableStateOf(false) }
    var summaryJob by remember { mutableStateOf<Job?>(null) }
    var dirty by rememberSaveable { mutableStateOf(false) }
    var pendingMeeting by remember { mutableStateOf<MeetingDraft?>(null) }
    fun draft() = MeetingDraft(id, title, transcript, transcriptRevision, revision, summary, summaryRevision, noteId, source)
    fun load(value: MeetingDraft) { id=value.id; title=value.title; transcript=value.transcript; revision=value.revision; transcriptRevision=value.transcriptRevision; summary=value.summary; summaryRevision=value.summaryTranscriptRevision; noteId=value.noteId; source=value.source; dirty=false }
    fun select(value: MeetingDraft) {
        if (dirty) { pendingMeeting=value; status=null }
        else { load(value); status=null }
    }
    suspend fun save(): MeetingDraft? {
        return when (val result = repository.save(draft(), revision)) {
            is WriteResult.Saved -> {
                load(result.value)
                val cleaned = withContext(Dispatchers.IO) { runCatching { DurableMeetingAudioStore(context).deleteProcessedRecording(result.value) }.isSuccess }
                status = if (cleaned) "Saved on this device" else "Transcript saved. Audio cleanup could not finish; use Delete recording to retry."
                result.value
            }
            is WriteResult.Conflict -> { status = "A newer saved version exists. Your editor text is preserved; reopen the saved meeting to compare."; null }
            is WriteResult.Rejected -> { status = result.issues.joinToString { it.message }; null }
            is WriteResult.Failed -> { status = result.error.userMessage; null }
            WriteResult.Missing -> { status = "Saved meeting is unavailable. Your editor text is preserved."; null }
        }
    }
    LaunchedEffect(recording.meetingId, recording.active) {
        if (recording.active && recording.meetingId != id) recording.meetingId?.let { repository.get(it)?.let(::load) }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val imported = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                        val result = StringBuilder(); val buffer = CharArray(4096)
                        while (true) { val count = reader.read(buffer); if (count < 0) break; require(result.length + count <= MeetingValidation.MAX_TRANSCRIPT); result.append(buffer, 0, count) }
                        result.toString()
                    } ?: error("Unreadable transcript")
                }
                transcript = imported; source = "imported-text"; dirty = true; status = "Imported locally. Review and save before requesting a summary."
            } catch (cancelled: CancellationException) { throw cancelled }
              catch (_: Exception) { status = "Could not import this UTF-8 transcript, or it exceeded 80,000 characters. Existing text is unchanged." }
            finally { busy = false }
        }
    }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionHeader("MEETING", "Live transcription / notes and action items")
        TerminalTextField(title, { if (!locked) { title = it; dirty = true } }, Modifier.fillMaxWidth(), label = "Meeting title", singleLine = true)
        MeetingRecordingPanel(id, revision, busy, { busy = it }, { save() != null },
            { text, provenance -> transcript = text; source = provenance; dirty = true; status = "Review the recorded transcript before saving or requesting a summary" },
            streamProfile, onConfigureVoice)
        if (dirty) Text("Unsaved meeting changes", color = PocketTheme.colors.warning)
        TerminalTextField(transcript, { if (!locked && transcript != it && it.length <= MeetingValidation.MAX_TRANSCRIPT) { transcript = it; dirty = true } }, Modifier.fillMaxWidth(), label = "Review and edit transcript", minLines = 8,
            supportingText = "${transcript.length} / ${MeetingValidation.MAX_TRANSCRIPT} characters / no audio is sent with summary requests")
        Button(onClick = { scope.launch { busy = true; try { save() } finally { busy = false } } }, enabled = !locked && title.isNotBlank()) { Text("Save transcript locally") }
        Button(onClick = { consent = true }, enabled = !locked && transcript.isNotBlank() && title.isNotBlank()) { Text("Request summary and action items") }
        if (summaryJob?.isActive == true) { LinearProgressIndicator(Modifier.fillMaxWidth()); TextButton(onClick = { summaryJob?.cancel(); status = "Request cancelled. Saved transcript is preserved." }) { Text("Cancel summary request") } }
        if (summary.isNotBlank()) {
            TerminalTextField(summary, { if (!locked && summary != it && it.length <= MeetingValidation.MAX_SUMMARY) { summary = it; dirty = true } }, Modifier.fillMaxWidth(), label = "Review summary and action items", minLines = 5)
            if (summaryRevision != transcriptRevision || records.firstOrNull { it.id == id }?.transcript != transcript)
                Text("Transcript changed. Request a fresh summary before saving a linked Note.", color = PocketTheme.colors.warning)
            Button(onClick = { scope.launch {
                busy = true
                try { val saved = save() ?: return@launch
                    when (val linked = repository.saveLinkedNote(saved, notes)) {
                        is WriteResult.Saved -> { load(linked.value); status = "Saved linked Note, including the reviewed source transcript" }
                        is WriteResult.Failed -> status = linked.error.userMessage
                        is WriteResult.Rejected -> status = linked.issues.joinToString { it.message }
                        else -> status = "The meeting changed before the Note could be linked. Review the saved version."
                    }
                } finally { busy = false }
            } }, enabled = !locked) { Text("Save linked Note") }
        }
        if (noteId != null && onOpenNote != null) TextButton(onClick = { onOpenNote(RecordRef(RecordKind.NOTE, RecordId(noteId!!))) }) { Text("Open linked Note") }
        OutlinedButton(onClick = {
            val export = buildString { append(title); append("\n\n"); if (summary.isNotBlank()) { append("SUMMARY AND ACTION ITEMS\n"); append(summary); append("\n\n") }; append("REVIEWED TRANSCRIPT\n"); append(transcript) }
            try { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type="text/plain"; putExtra(Intent.EXTRA_TITLE, title); putExtra(Intent.EXTRA_TEXT, export) }, "Share reviewed meeting")) }
            catch (_: Exception) { status = "No system share target is available" }
        }, enabled = !locked && transcript.isNotBlank()) { Text("Export through system share") }
        ClippedPanel(Modifier.fillMaxWidth()) {
            Text("Short dictation is for brief notes. You can also import a transcript or type your notes below.")
            Text("Check recording consent and applicable rules with participants before using any recording tool.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { importer.launch(arrayOf("text/plain", "text/markdown")) }, enabled = !locked) { Text("Import transcript") }
            if (onShortDictation != null) OutlinedButton(onClick = onShortDictation, enabled = !locked) { Text("Open short dictation") }
        }
        if (records.isNotEmpty()) ClippedPanel(Modifier.fillMaxWidth()) {
            Text("SAVED MEETINGS", style = MaterialTheme.typography.labelLarge)
            records.take(30).forEach { record -> TextButton(onClick = { select(record) }, enabled = !locked) { Text(record.title) } }
        }
        OutlinedButton(onClick = { select(MeetingDraft(UUID.randomUUID().toString(), "")) }, enabled = !locked) { Text("New meeting") }
        status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
    if (consent) ConfirmationSheet("Send reviewed transcript?", "Destination: $summaryDestination\n\nOnly the transcript currently in this editor is included. Audio and unrelated Notes are excluded. Provider retention depends on the selected connection. Review or redact sensitive details before continuing.",
        onConfirm = { consent = false; summaryJob = scope.launch {
            busy = true
            try {
                val saved = save() ?: return@launch
                when (val result = onRequestSummary(MeetingValidation.summaryPrompt(saved))) {
                    is Outcome.Success -> {
                        if (result.value.isBlank() || result.value.length > MeetingValidation.MAX_SUMMARY) { status = "Summary response was empty or too large"; return@launch }
                        summary = result.value; summaryRevision = saved.transcriptRevision; dirty = true
                        if (save() != null) status = "Summary saved locally for review. Save linked Note when ready."
                    }
                    is Outcome.Failure -> status = result.error.userMessage
                    is Outcome.Unsupported -> status = result.reason
                }
            } catch (cancelled: CancellationException) { status = "Summary cancelled. Saved transcript is preserved."; throw cancelled }
              catch (_: Exception) { status = "Summary request failed. Your saved transcript is preserved." }
            finally { busy = false }
        } }, onDismiss = { consent = false }, confirmLabel = "Send reviewed transcript")
    pendingMeeting?.let { target ->
        AlertDialog(onDismissRequest = { if (!locked) pendingMeeting = null },
            title = { Text("Save meeting changes?") },
            text = { Column {
                Text("This meeting has unsaved edits. Save them before switching, discard them, or stay in this editor.")
                status?.let { Text(it, color = PocketTheme.colors.error) }
            } },
            confirmButton = { TextButton(enabled = !locked, onClick = {
                scope.launch {
                    busy = true
                    try {
                        if (save() != null) {
                            // Selecting this same meeting must use the newly saved version.
                            if (target.id != id) load(repository.get(target.id) ?: target)
                            pendingMeeting = null
                        }
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { status = "Could not switch meetings. Your editor is still available; retry." }
                    finally { busy = false }
                }
            }) { Text("Save and continue") } },
            dismissButton = { Row {
                TextButton(enabled = !locked, onClick = { load(target); pendingMeeting = null; status = null }) { Text("Discard changes") }
                TextButton(enabled = !locked, onClick = { pendingMeeting = null; status = null }) { Text("Cancel") }
            } })
    }
}
