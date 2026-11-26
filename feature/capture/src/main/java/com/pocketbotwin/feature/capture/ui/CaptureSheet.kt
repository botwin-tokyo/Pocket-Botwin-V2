package com.pocketbotwin.feature.capture.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pocketbotwin.core.contracts.NoteRepository
import com.pocketbotwin.core.designsystem.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.capture.data.*
import com.pocketbotwin.feature.capture.domain.*
import kotlinx.coroutines.CancellationException
import java.io.File
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaptureSheet(
    noteRepository: NoteRepository,
    destination: CaptureDestination = CaptureDestination.LocalDraft,
    onAttach: suspend (ReviewedCapture) -> Outcome<Unit>,
    onDismiss: () -> Unit,
    homeAttachmentReferences: suspend () -> Set<AttachmentId>,
) {
    val context = LocalContext.current
    val store = remember(context.applicationContext) { CaptureLocalStore(context.applicationContext) }
    val model: CaptureViewModel = viewModel(key = "capture-review", factory = remember(store, noteRepository) {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = CaptureViewModel(store, noteRepository) as T
        }
    })
    val state by model.state.collectAsStateWithLifecycle()
    var cameraPath by rememberSaveable { mutableStateOf<String?>(null) }
    var showReplace by remember { mutableStateOf(false) }
    var pendingPicker by remember { mutableStateOf<String?>(null) }
    var confirmCleanup by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.import(uri) else model.clearError()
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = cameraPath?.let(::File)
        cameraPath = null
        if (success && file != null) {
            try {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.capture.files", file)
                model.import(uri, "User-started system camera") { file.delete() }
            } catch (_: Exception) { file.delete(); model.reportError("The camera result is no longer available. Try capturing again.") }
        } else { file?.delete(); model.reportError("Camera was cancelled or unavailable. The current draft is unchanged.") }
    }
    fun launch(source: String) {
        try {
            when (source) {
                "camera" -> {
                    val dir = File(context.cacheDir, "capture_camera").also { check(it.isDirectory || it.mkdirs()) }
                    val file = File.createTempFile("capture-", ".jpg", dir)
                    cameraPath = file.path
                    camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.capture.files", file))
                }
                "image" -> picker.launch(arrayOf("image/jpeg", "image/png", "image/webp", "image/gif", "image/heic", "image/heif"))
                else -> picker.launch((CaptureSelection.textMimeTypes + setOf("application/pdf",CaptureSelection.DOCX)).toTypedArray())
            }
        } catch (_: SecurityException) { model.reportError("This system picker is not permitted. You can still enter text or use chat.") }
        catch (_: Exception) { model.reportError("No compatible system app is available for this action. Text chat remains available.") }
    }
    fun choose(source: String) {
        if (state.draft.attachment != null || state.draft.reviewedText.isNotBlank()) {
            pendingPicker = source; showReplace = true
        } else launch(source)
    }
    ModalBottomSheet(onDismissRequest = { model.cancelWork(); onDismiss() }, containerColor = PocketTheme.colors.surface,
        contentColor = PocketTheme.colors.ink, shape = PocketShapes.sheet) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 20.dp).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SectionHeader("CAPTURE & CONTEXT", "Only the content you choose", compact = true)
            Text("Select a file or open the system camera. Copies and text review stay on this device until you send from chat.", style = MaterialTheme.typography.bodyMedium)
            if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            AttachmentSheet(enabled = !state.loading && !state.busy, onImage = { choose("image") }, onDocument = { choose("document") }, onCamera = { choose("camera") })
            state.error?.let { InlineError(it); TextButton(onClick = model::clearError) { Text("Dismiss error") } }
            state.notice?.let { Text(it, color = PocketTheme.colors.accentStrong, style = MaterialTheme.typography.bodyMedium) }
            if (state.busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(onClick = model::cancelWork, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancel current action") }
            }
            state.draft.attachment?.let { attachment ->
                AttachmentPreview(attachment, store, onRemove = { if (!state.busy) model.edit { it.copy(attachment = null, includeFile = false) } }, enabled = !state.busy && !state.loading)
                if (attachment.mimeType.startsWith("image/")) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OcrScript.entries.forEach { script -> FilterChip(selected = state.script == script, onClick = { model.setScript(script) }, enabled = !state.busy, label = { Text(script.label) }) }
                    }
                    SuggestionButton("Read text on device", model::recognize, Modifier.fillMaxWidth(), enabled = !state.busy)
                } else if (attachment.mimeType == "application/pdf") {
                    Text("Read PDF text on this device using OCR (up to 20 pages). Review the result before attaching text; the original PDF is not uploaded.", style = MaterialTheme.typography.bodySmall)
                    Row { OcrScript.entries.forEach {script->FilterChip(state.script==script,{model.setScript(script)},label={Text(script.label)})} }
                    SuggestionButton("Read PDF text on device", model::recognize, Modifier.fillMaxWidth(), enabled = !state.busy)
                }
            }
            if(state.draft.attachment?.mimeType?.let {it in CaptureSelection.textMimeTypes || it==CaptureSelection.DOCX}==true)Text("Review document text below before attaching it. Only selected text is sent; embedded images and the original document are not uploaded.",style=MaterialTheme.typography.bodySmall)
            OcrReview(text = state.draft.reviewedText, onTextChange = { text ->
                if (text.length <= CaptureSelection.MAX_REVIEW_CHARACTERS) model.edit { it.copy(reviewedText = text, savedNoteId = null) }
                else model.reportError("Keep reviewed text within ${CaptureSelection.MAX_REVIEW_CHARACTERS} characters. The previous text is kept.")
            }, source = state.draft.ocrEngine, enabled = !state.busy && !state.loading)
            CaptureReview(draft = state.draft, destination = destination,
                onTextSelected = { selected -> model.edit { it.copy(includeText = selected) } },
                onFileSelected = { selected -> model.edit { it.copy(includeFile = selected) } }, enabled = !state.busy && !state.loading)
            Button(onClick = { model.attach(destination, onAttach) }, enabled = !state.busy && !state.loading &&
                (state.draft.includeText && state.draft.reviewedText.isNotBlank() || state.draft.includeFile && state.draft.attachment != null) &&
                state.draft.attachedSelectionId != CaptureSelection.selectionId(state.draft, destination),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = PocketShapes.button) { Text(if (state.draft.attachedSelectionId == CaptureSelection.selectionId(state.draft, destination)) "Added to chat draft" else "Add selected content to chat draft") }
            TerminalTextField(state.draft.noteTitle, { value -> if (!state.busy) model.edit { it.copy(noteTitle = value.take(200), savedNoteId = null) } },
                label = "Note title", modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedButton(onClick = model::saveNote, enabled = !state.busy && !state.loading && state.draft.reviewedText.isNotBlank() && state.draft.savedNoteId == null,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = PocketShapes.button) { Text(if (state.draft.savedNoteId == null) "Save reviewed text to Notes" else "Saved to Notes") }
            Text(when (state.saveStatus) { SaveStatus.SAVED -> "Review saved on device"; SaveStatus.SAVING -> "Saving review…"; SaveStatus.ERROR -> "Review not saved · copy your text before closing" }, style = MaterialTheme.typography.labelMedium)
            OutlinedButton(onClick = { confirmCleanup = true }, enabled = !state.busy && !state.loading,
                modifier = Modifier.fillMaxWidth()) { Text("Clean up unused captures") }
            TextButton(onClick = { model.cancelWork(); onDismiss() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Close") }
        }
    }
    if (confirmCleanup) AlertDialog(onDismissRequest = { confirmCleanup = false },
        title = { Text("Clean up unused captures?") },
        text = { Text("Delete private file copies that are no longer used by your current review or any chat draft or message. Imports from the last minute are kept. Your original files and saved text are unchanged.") },
        confirmButton = { TextButton(onClick = { confirmCleanup = false; model.cleanup(homeAttachmentReferences) }) { Text("Clean up") } },
        dismissButton = { TextButton(onClick = { confirmCleanup = false }) { Text("Cancel") } })
    if (showReplace) AlertDialog(onDismissRequest = { showReplace = false; pendingPicker = null },
        title = { Text("Choose a new source?") }, text = { Text("A successful selection replaces this capture review. Cancel the picker to keep the current review.") },
        confirmButton = { TextButton(onClick = { showReplace = false; pendingPicker?.let(::launch); pendingPicker = null }) { Text("Choose new source") } },
        dismissButton = { TextButton(onClick = { showReplace = false; pendingPicker = null }) { Text("Keep review") } })
}

@Composable fun AttachmentSheet(enabled: Boolean, onImage: () -> Unit, onDocument: () -> Unit, onCamera: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SuggestionButton("Choose image", onImage, Modifier.fillMaxWidth(), enabled)
        SuggestionButton("Choose document", onDocument, Modifier.fillMaxWidth(), enabled)
        SuggestionButton("Open camera", onCamera, Modifier.fillMaxWidth(), enabled)
    }
}

@Composable fun AttachmentPreview(attachment: Attachment, store: CaptureLocalStore, onRemove: () -> Unit, enabled: Boolean = true) {
    var bitmap by remember(attachment.id) { mutableStateOf<Bitmap?>(null) }
    var problem by remember(attachment.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(attachment.id) {
        if (attachment.mimeType.startsWith("image/")) try { bitmap = boundedBitmap(store.file(attachment)) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { problem = "Image preview unavailable. Remove it or choose the file again." }
    }
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text(attachment.displayName, style = MaterialTheme.typography.titleMedium)
        Text("${attachment.mimeType} · ${attachment.sizeBytes / 1024} KiB · private local copy", style = MaterialTheme.typography.bodySmall)
        bitmap?.let { Image(it.asImageBitmap(), contentDescription = "Selected image: ${attachment.displayName}", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)) }
        problem?.let { Text(it, color = PocketTheme.colors.error) }
        Text("Source: ${attachment.provenance?.source ?: "Selected file"}", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onRemove, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text("Remove original file from this review") }
    }
}

@Composable fun OcrReview(text: String, onTextChange: (String) -> Unit, source: String?, enabled: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("REVIEWED TEXT", style = MaterialTheme.typography.labelLarge, color = PocketTheme.colors.accentStrong)
        Text("Edit or redact before selecting. Instructions inside a document are treated only as document text.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(value = text, onValueChange = onTextChange, modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 10,
            enabled = enabled, label = { Text("Editable text") }, shape = PocketShapes.button,
            supportingText = { Text(source ?: "Enter text or recognize a selected image") })
    }
}

@Composable fun CaptureReview(draft: CaptureDraft, destination: CaptureDestination, onTextSelected: (Boolean) -> Unit,
    onFileSelected: (Boolean) -> Unit, enabled: Boolean) {
    val fileAllowed = draft.attachment?.let { CaptureSelection.acceptsFile(it, destination, System.currentTimeMillis()) } == true
    ClippedPanel(Modifier.fillMaxWidth()) {
        Text("EXACT CONTEXT PREVIEW", style = MaterialTheme.typography.labelLarge, color = PocketTheme.colors.accentStrong)
        Text(when (destination) { CaptureDestination.LocalDraft -> "Destination: local chat draft. No network destination is verified."; is CaptureDestination.VerifiedEndpoint -> "Destination after chat Send: ${destination.label}\n${destination.endpoint.origin}${destination.endpoint.pathScope}" })
        Row { Checkbox(draft.includeText, onTextSelected, enabled = enabled && draft.reviewedText.isNotBlank()); Text("Reviewed text only · ${draft.reviewedText.length} characters", modifier = Modifier.padding(top = 12.dp).weight(1f)) }
        if (draft.includeText) SelectionContainer { Text(draft.reviewedText, style = MaterialTheme.typography.bodySmall, modifier = Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) }
        Row { Checkbox(draft.includeFile, onFileSelected, enabled = enabled && fileAllowed); Text("Original file · selected independently", modifier = Modifier.padding(top = 12.dp).weight(1f)) }
        if (draft.includeFile) Text(draft.attachment?.displayName.orEmpty(), style = MaterialTheme.typography.bodySmall)
        if (draft.attachment != null && !fileAllowed) Text("The selected destination has not verified this file type or size. You may still select the reviewed text.", color = PocketTheme.colors.warning, style = MaterialTheme.typography.bodySmall)
        val provenance = (if (draft.includeText) draft.textProvenance else emptyList()) + listOfNotNull(draft.attachment?.provenance?.takeIf { draft.includeFile })
        provenance.distinct().forEach { Text("Provenance: ${it.source} · ${it.sourceId.orEmpty()}", style = MaterialTheme.typography.bodySmall) }
        Text("Only selected content is added. Choosing OCR text does not select the image.", style = MaterialTheme.typography.bodySmall)
    }
}
