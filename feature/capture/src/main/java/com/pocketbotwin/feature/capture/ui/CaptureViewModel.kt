package com.pocketbotwin.feature.capture.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketbotwin.core.contracts.NoteRepository
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.capture.data.*
import com.pocketbotwin.feature.capture.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

data class CaptureUiState(
    val draft: CaptureDraft = CaptureDraft(UUID.randomUUID().toString()),
    val loading: Boolean = true,
    val busy: Boolean = false,
    val saveStatus: SaveStatus = SaveStatus.SAVED,
    val error: String? = null,
    val notice: String? = null,
    val script: OcrScript = OcrScript.LATIN,
)

class CaptureViewModel(val store: CaptureLocalStore, notes: NoteRepository) : ViewModel() {
    private val mutable = MutableStateFlow(CaptureUiState())
    val state: StateFlow<CaptureUiState> = mutable.asStateFlow()
    private val writer = CaptureNoteWriter(notes)
    private val writes = Channel<CaptureDraft>(Channel.CONFLATED)
    private val storageMutex = Mutex()
    private var work: Job? = null
    init {
        viewModelScope.launch {
            try { store.restore()?.let { mutable.value = mutable.value.copy(draft = it) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { mutable.value = mutable.value.copy(error = "The previous capture review could not be opened. Choose a file or enter text to start a new review.") }
            finally { mutable.value = mutable.value.copy(loading = false) }
        }
        viewModelScope.launch {
            for (draft in writes) {
                try {
                    storageMutex.withLock { if (mutable.value.draft == draft) store.save(draft) }
                    if (mutable.value.draft == draft) mutable.value = mutable.value.copy(saveStatus = SaveStatus.SAVED)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { mutable.value = mutable.value.copy(saveStatus = SaveStatus.ERROR, error = "Review could not be saved locally. Keep this screen open and copy your text before leaving.") }
            }
        }
    }
    fun edit(transform: (CaptureDraft) -> CaptureDraft) {
        if (state.value.loading) return
        val draft = transform(state.value.draft)
        mutable.value = state.value.copy(draft = draft, saveStatus = SaveStatus.SAVING, notice = null)
        writes.trySend(draft)
    }
    fun setScript(script: OcrScript) { mutable.value = state.value.copy(script = script) }
    fun reportError(message: String) { mutable.value = state.value.copy(error = message, busy = false) }
    fun clearError() { mutable.value = state.value.copy(error = null) }
    fun import(uri: Uri, source: String = "Android system picker", after: () -> Unit = {}) {
        work?.cancel()
        work = viewModelScope.launch {
            mutable.value = state.value.copy(busy = true, error = null, notice = "Copying selected file to private app storage…")
            try {
                val attachment = store.import(uri, source)
                val text = if (attachment.mimeType in CaptureSelection.textMimeTypes || attachment.mimeType==CaptureSelection.DOCX) store.plainText(attachment) else ""
                edit { CaptureDraft(UUID.randomUUID().toString(), attachment = attachment, reviewedText = text,
                    noteTitle = attachment.displayName.substringBeforeLast('.').take(150).ifBlank { "Captured note" },
                    textProvenance = if (text.isNotEmpty()) listOfNotNull(attachment.provenance) else emptyList()) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: SecurityException) { reportError("Access to that file was denied or revoked. Choose it again; text chat remains available.") }
            catch (error: IllegalArgumentException) { reportError(error.message ?: "This file cannot be reviewed.") }
            catch (_: Exception) { reportError("The selected file could not be copied. Your existing review is kept. Choose it again or retry.") }
            finally { mutable.value = state.value.copy(busy = false); after() }
        }
    }
    fun recognize() {
        val input = state.value.draft.attachment ?: return
        val script = state.value.script
        work?.cancel()
        work = viewModelScope.launch {
            mutable.value = state.value.copy(busy = true, error = null, notice = "Recognizing ${script.label} text on this device…")
            try {
                val text = BundledOcr(store).recognize(input, script)
                edit { it.copy(reviewedText = text, includeText = false, ocrEngine = "Bundled ML Kit ${script.label}", textProvenance = listOfNotNull(input.provenance), savedNoteId = null) }
                mutable.value = state.value.copy(notice = if (text.isBlank()) "No text found. You can enter text manually." else "Review and redact the recognized text before choosing what to attach.")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: IllegalArgumentException) { reportError(e.message ?: "Document exceeds supported limits") }
            catch (_: Exception) { reportError("On-device recognition could not finish. Your file is kept; retry or enter text manually.") }
            finally { mutable.value = state.value.copy(busy = false) }
        }
    }
    fun cancelWork() {
        work?.cancel()
        mutable.value = state.value.copy(busy = false, notice = "Cancelled. The current review is kept.")
    }
    fun cleanup(homeReferences: suspend () -> Set<AttachmentId>) {
        if (state.value.busy || state.value.loading) return
        mutable.value = state.value.copy(busy = true, error = null, notice = null)
        work = viewModelScope.launch {
            try {
                val result = storageMutex.withLock {
                    store.cleanupUnreferenced(homeReferences, setOfNotNull(state.value.draft.attachment?.id))
                }
                val amount = "${result.bytesReclaimed / 1024} KiB"
                mutable.value = state.value.copy(notice = "Removed ${result.filesDeleted} unused files ($amount). Current review, chat references and imports from the last minute were kept." +
                    if (result.failures > 0) " ${result.failures} files could not be removed; retry cleanup." else "")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { reportError("Cleanup could not finish. To protect your attachments, capture and chat storage must both be readable. Retry when storage is available.") }
            finally { mutable.value = state.value.copy(busy = false) }
        }
    }
    fun saveNote() {
        if (state.value.busy) return
        val draft = state.value.draft
        work = viewModelScope.launch {
            mutable.value = state.value.copy(busy = true, error = null)
            try {
                when (val result = writer.save(draft)) {
                    is WriteResult.Saved -> {
                        edit { it.copy(savedNoteId = result.value.id) }
                        mutable.value = state.value.copy(notice = "Saved to local Notes · ${result.value.id.value}")
                    }
                    is WriteResult.Conflict -> reportError("This capture already has a saved note that differs from this review. Open Notes to review the existing note; it has not been overwritten.")
                    is WriteResult.Rejected -> reportError(result.issues.joinToString(" ") { it.message })
                    is WriteResult.Failed -> reportError(result.error.userMessage)
                    WriteResult.Missing -> reportError("The saved note is no longer available. Start a new capture to create a new note.")
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { reportError("Notes could not save this capture. Your reviewed text is kept.") }
            finally { mutable.value = state.value.copy(busy = false) }
        }
    }
    fun attach(destination: CaptureDestination, onAttach: suspend (ReviewedCapture) -> Outcome<Unit>) {
        if (state.value.busy) return
        val draft = state.value.draft
        if (draft.attachedSelectionId == CaptureSelection.selectionId(draft, destination)) return
        work = viewModelScope.launch {
            mutable.value = state.value.copy(busy = true, error = null)
            try {
                when (val result = CaptureHandoff.transfer(draft, destination, System.currentTimeMillis(),
                    persistReview = { value -> storageMutex.withLock {
                        store.save(value)
                        // Publish the committed ack before releasing the writer mutex so an older
                        // queued draft cannot overwrite it during the return to the UI coroutine.
                        if (value.attachedSelectionId != null) mutable.value = state.value.copy(draft = value, saveStatus = SaveStatus.SAVED)
                    } },
                    insertIntoHome = onAttach,
                )) {
                    is Outcome.Success -> mutable.value = state.value.copy(draft = result.value, saveStatus = SaveStatus.SAVED,
                        notice = "Selected content saved to the local chat draft. Nothing was sent.")
                    is Outcome.Failure -> reportError(result.error.userMessage)
                    is Outcome.Unsupported -> reportError(result.reason)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { reportError("The selected content could not be acknowledged. The review is kept; retry from here.") }
            finally { mutable.value = state.value.copy(busy = false) }
        }
    }
}
