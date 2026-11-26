package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.StateFlow

data class SharedNotesState(val configured: Boolean = false, val busy: Boolean = false,
    val filter: SharedNoteFilter = SharedNoteFilter(), val notes: List<SharedNote> = emptyList(),
    val draft: SharedNoteDraft? = null, val draftSaved: Boolean = true, val detail: SharedNote? = null,
    val pending: NoteWrite? = null, val message: String? = null, val cached: Boolean = true)
interface SharedNotesService {
    val state: StateFlow<SharedNotesState>
    suspend fun refresh(filter: SharedNoteFilter): Outcome<Unit>
    suspend fun open(id: String): Outcome<Unit>
    suspend fun newDraft(): Outcome<Unit>
    fun edit(values: SharedNoteValues)
    suspend fun checkpoint(): Outcome<Unit>
    suspend fun discardDraft(): Outcome<Unit>
    suspend fun save(): Outcome<Unit>
    suspend fun change(operation: String, note: SharedNote, value: Boolean? = null): Outcome<Unit>
    suspend fun status(id: String): Outcome<Unit>
    suspend fun retrySync(id: String, channel: String): Outcome<Unit>
    suspend fun importFromPi(): Outcome<Unit>
    suspend fun retryPending(): Outcome<Unit>
    suspend fun acknowledgePending(): Outcome<Unit>
}
