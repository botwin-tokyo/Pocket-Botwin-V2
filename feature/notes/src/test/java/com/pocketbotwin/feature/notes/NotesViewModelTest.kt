package com.pocketbotwin.feature.notes

import androidx.lifecycle.ViewModelStore
import com.pocketbotwin.core.contracts.NoteRepository
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.notes.ui.NotesViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NotesViewModelTest {
    private class FakeNotes : NoteRepository {
        val notes = MutableStateFlow<List<Note>>(emptyList())
        var failure: Boolean = false
        var saveGate: CompletableDeferred<Unit>? = null
        override fun observeNotes() = notes
        override suspend fun get(id: RecordId) = notes.value.firstOrNull { it.id == id }
        override suspend fun save(note: Note, expectedRevision: Long): WriteResult<Note> {
            saveGate?.await()
            if (failure) return WriteResult.Failed(AppError("notes", "save", "DISK_FULL", "Not enough storage", true))
            val current = get(note.id)
            if (current != null && current.revision != expectedRevision) return WriteResult.Conflict(current)
            val saved = note.copy(revision = (current?.revision ?: 0) + 1)
            notes.value = notes.value.filterNot { it.id == saved.id } + saved
            return WriteResult.Saved(saved)
        }
        override suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit> { notes.value = notes.value.filterNot { it.id == id }; return WriteResult.Saved(Unit) }
    }
    @Test fun autosaveKeepsEditsTypedDuringAnInflightWrite() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repo = FakeNotes()
        val vm = NotesViewModel(repo)
        val store = ViewModelStore().apply { put("notes", vm) }
        try {
            vm.create(); runCurrent()
            repo.saveGate = CompletableDeferred()
            vm.edit { it.copy(body = "first") }; advanceTimeBy(350); runCurrent()
            vm.edit { it.copy(body = "first, then second") }
            repo.saveGate!!.complete(Unit); repo.saveGate = null
            runCurrent(); advanceTimeBy(350); runCurrent()
            assertEquals("first, then second", repo.notes.value.single().body)
            assertEquals(SaveStatus.SAVED, vm.state.value.editor!!.saveStatus)
            assertFalse(vm.state.value.editor!!.dirty)
        } finally { store.clear(); Dispatchers.resetMain() }
    }
    @Test fun failedAutosaveKeepsTextAndBlocksCloseUntilRetry() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repo = FakeNotes()
        val vm = NotesViewModel(repo)
        val store = ViewModelStore().apply { put("notes", vm) }
        try {
            vm.create(); runCurrent(); repo.failure = true
            vm.edit { it.copy(body = "Keep me") }; advanceTimeBy(350); runCurrent()
            vm.closeEditor(); runCurrent()
            assertEquals("Keep me", vm.state.value.editor!!.note.body)
            assertEquals(SaveStatus.ERROR, vm.state.value.editor!!.saveStatus)
            repo.failure = false; vm.flush(); runCurrent()
            assertEquals("Keep me", repo.notes.value.single().body)
            vm.closeEditor(); runCurrent(); assertNull(vm.state.value.editor)
        } finally { store.clear(); Dispatchers.resetMain() }
    }
    @Test fun staleAutosavePreservesBothVersionsUsingConflictCopy() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repo = FakeNotes()
        val vm = NotesViewModel(repo)
        val store = ViewModelStore().apply { put("notes", vm) }
        try {
            vm.create(); runCurrent()
            val saved = repo.notes.value.single()
            repo.notes.value = listOf(saved.copy(body = "Newer outside edit", revision = saved.revision + 1))
            vm.edit { it.copy(body = "My local writing") }; advanceTimeBy(350); runCurrent()
            assertNotNull(vm.state.value.editor!!.conflict)
            assertEquals("My local writing", vm.state.value.editor!!.note.body)
            assertEquals("Newer outside edit", repo.notes.value.single().body)
            vm.saveConflictCopy(); runCurrent()
            assertEquals(2, repo.notes.value.size)
            assertEquals(setOf("Newer outside edit", "My local writing"), repo.notes.value.map { it.body }.toSet())
            assertEquals(saved.id, repo.notes.value.first { it.id != saved.id }.conflictOf)
        } finally { store.clear(); Dispatchers.resetMain() }
    }
}
