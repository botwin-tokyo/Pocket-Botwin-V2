package com.pocketbotwin.feature.notes.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketbotwin.core.contracts.NoteRepository
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.notes.domain.NoteValidation
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

data class NoteEditorState(val note: Note, val generation: Long = 0, val dirty: Boolean = false, val saveStatus: SaveStatus = SaveStatus.SAVED, val error: String? = null, val conflict: Note? = null)
data class NotesUiState(val notes: List<Note> = emptyList(), val loading: Boolean = true, val error: String? = null, val editor: NoteEditorState? = null, val pendingDelete: Note? = null, val busy: Boolean = false)

/** Acknowledged revisions survive restart; keystrokes have a bounded 350 ms debounce window. */
class NotesViewModel(private val repository: NoteRepository) : ViewModel() {
    private val mutable = MutableStateFlow(NotesUiState())
    val state = mutable.asStateFlow()
    private var observation: Job? = null
    private var debounce: Job? = null
    private val writeMutex = Mutex()
    init { retry() }
    fun retry() {
        observation?.cancel(); mutable.update { it.copy(loading = true, error = null) }
        observation = viewModelScope.launch { repository.observeNotes().catch { error -> if (error is CancellationException) throw error; mutable.update { it.copy(loading = false, error = "Notes cannot read its local store. Retry to reopen it; no data has been reset.") } }.collect { notes -> mutable.update { it.copy(notes = notes, loading = false) } } }
    }
    fun create() { viewModelScope.launch { if (!finishCurrent()) return@launch; mutable.update { it.copy(editor = NoteEditorState(Note(RecordId(UUID.randomUUID().toString()), "Untitled note"), dirty = true, saveStatus = SaveStatus.SAVING)) }; persist() } }
    fun open(id: RecordId) {
        if (mutable.value.editor?.note?.id == id) return
        viewModelScope.launch {
            if (!finishCurrent()) return@launch
            try { val note = repository.get(id); mutable.update { it.copy(editor = note?.let(::NoteEditorState), error = if (note == null) "This note is no longer available locally." else null) } }
            catch (e: CancellationException) { throw e } catch (_: Exception) { mutable.update { it.copy(error = "This note could not be opened. Retry without leaving Notes.") } }
        }
    }
    fun edit(change: (Note) -> Note) {
        mutable.update { state -> state.copy(editor = state.editor?.let { editor -> editor.copy(note = change(editor.note), generation = editor.generation + 1, dirty = true, saveStatus = if (editor.conflict == null) SaveStatus.SAVING else SaveStatus.ERROR, error = if (editor.conflict == null) null else editor.error) }) }
        if (mutable.value.editor?.conflict == null) scheduleSave()
    }
    private fun scheduleSave() {
        debounce?.cancel()
        debounce = viewModelScope.launch { delay(350); viewModelScope.launch { persist() } }
    }
    fun flush() { debounce?.cancel(); viewModelScope.launch { persist() } }
    fun closeEditor() { viewModelScope.launch { if (finishCurrent()) mutable.update { it.copy(editor = null) } } }
    fun discardEditor() { debounce?.cancel(); mutable.update { it.copy(editor = null) } }
    private suspend fun finishCurrent(): Boolean { debounce?.cancel(); persist(); return mutable.value.editor?.let { !it.dirty && it.saveStatus == SaveStatus.SAVED } ?: true }
    private suspend fun persist() = writeMutex.withLock {
        val editor = mutable.value.editor ?: return@withLock
        if (!editor.dirty || editor.conflict != null) return@withLock
        NoteValidation.error(editor.note.title, editor.note.body)?.let { message -> mutable.update { it.copy(editor = it.editor?.copy(saveStatus = SaveStatus.ERROR, error = message)) }; return@withLock }
        mutable.update { it.copy(editor = it.editor?.copy(saveStatus = SaveStatus.SAVING)) }
        try {
            when (val result = repository.save(editor.note, editor.note.revision)) {
                is WriteResult.Saved -> {
                    mutable.update { state ->
                        val current = state.editor
                        if (current == null || current.note.id != editor.note.id) state else {
                            val unchanged = current.generation == editor.generation
                            state.copy(editor = current.copy(note = if (unchanged) result.value else current.note.copy(revision = result.value.revision, createdAtEpochMillis = result.value.createdAtEpochMillis, updatedAtEpochMillis = result.value.updatedAtEpochMillis), dirty = !unchanged, saveStatus = if (unchanged) SaveStatus.SAVED else SaveStatus.SAVING, error = null))
                        }
                    }
                    if (mutable.value.editor?.dirty == true) scheduleSave()
                }
                is WriteResult.Conflict -> mutable.update { it.copy(editor = it.editor?.copy(saveStatus = SaveStatus.ERROR, conflict = result.current, error = "A newer revision is already saved. Your writing is kept here. Save it as a separate note or review the newer version.")) }
                else -> mutable.update { it.copy(editor = it.editor?.copy(saveStatus = SaveStatus.ERROR, error = result.message())) }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { mutable.update { it.copy(editor = it.editor?.copy(saveStatus = SaveStatus.ERROR, error = "Your writing could not be saved. It is still in this editor. Retry or copy it before leaving.")) } }
    }
    fun saveConflictCopy() {
        val current = mutable.value.editor ?: return
        debounce?.cancel()
        mutable.update { it.copy(editor = current.copy(note = current.note.copy(id = RecordId(UUID.randomUUID().toString()), title = "${current.note.title.take(220)} (conflict copy)", conflictOf = current.note.id, revision = 0, createdAtEpochMillis = 0, updatedAtEpochMillis = 0), generation = current.generation + 1, dirty = true, conflict = null, error = null, saveStatus = SaveStatus.SAVING)) }
        flush()
    }
    fun useLatestRevision() { val latest = mutable.value.editor?.conflict ?: return; mutable.update { it.copy(editor = NoteEditorState(latest)) } }
    fun askDelete(note: Note?) { mutable.update { it.copy(pendingDelete = note) } }
    fun delete() {
        val note = mutable.value.pendingDelete ?: return
        if (mutable.value.busy) return
        mutable.update { it.copy(busy = true) }
        viewModelScope.launch { writeMutex.withLock {
            try {
                val result = repository.delete(note.id, note.revision)
                mutable.update { it.copy(pendingDelete = null, editor = if (result is WriteResult.Saved && it.editor?.note?.id == note.id) null else it.editor, error = if (result is WriteResult.Saved) null else result.message()) }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { mutable.update { it.copy(error = "This note could not be deleted. No success was confirmed.", pendingDelete = null) } }
            finally { mutable.update { it.copy(busy = false) } }
        } }
    }
    fun togglePinned(note: Note) = writeMetadata(note.copy(pinned = !note.pinned))
    fun toggleArchived(note: Note) = writeMetadata(note.copy(archived = !note.archived))
    private fun writeMetadata(note: Note) { viewModelScope.launch { writeMutex.withLock {
        try { val result = repository.save(note, note.revision); if (result !is WriteResult.Saved) mutable.update { it.copy(error = result.message()) } }
        catch (e: CancellationException) { throw e } catch (_: Exception) { mutable.update { it.copy(error = "The note could not be changed. Retry after checking the current version.") } }
    } } }
    private fun WriteResult<*>.message(): String = when (this) { is WriteResult.Conflict -> "This note changed. Reopen it before trying again."; is WriteResult.Rejected -> issues.joinToString("\n") { it.message }; is WriteResult.Failed -> error.userMessage; WriteResult.Missing -> "The original note was removed. Copy your writing into a new note."; is WriteResult.Saved -> "Saved" }
}
