package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.Flow

/** Revision 0 creates; existing updates require exactly the currently stored revision. */
interface CalendarRepository {
    fun observeEvents(): Flow<List<CalendarEvent>>
    suspend fun get(id: RecordId): CalendarEvent?
    suspend fun save(event: CalendarEvent, expectedRevision: Long): WriteResult<CalendarEvent>
    suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit>
}
interface ListsRepository {
    fun observeLists(): Flow<List<TaskList>>
    fun observeItems(listId: RecordId): Flow<List<ListItem>>
    suspend fun getList(id: RecordId): TaskList?
    suspend fun saveList(list: TaskList, expectedRevision: Long): WriteResult<TaskList>
    suspend fun saveItem(item: ListItem, expectedRevision: Long): WriteResult<ListItem>
    suspend fun deleteList(id: RecordId, expectedRevision: Long): WriteResult<Unit>
    suspend fun deleteItem(id: RecordId, expectedRevision: Long): WriteResult<Unit>
    /** Entire order and each current item revision are checked in one owning-store transaction. */
    suspend fun reorder(listId: RecordId, orderedIds: List<RecordId>, expectedRevisions: Map<RecordId, Long>): WriteResult<List<ListItem>>
}
interface NoteRepository {
    fun observeNotes(): Flow<List<Note>>
    suspend fun get(id: RecordId): Note?
    suspend fun save(note: Note, expectedRevision: Long): WriteResult<Note>
    suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit>
}
interface ContactsRepository {
    fun observeContacts(): Flow<List<Contact>>
    suspend fun get(id: RecordId): Contact?
    suspend fun save(contact: Contact, expectedRevision: Long): WriteResult<Contact>
    suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit>
}
interface ProfileRepository {
    fun observeAssistant(): Flow<AssistantProfile>
    fun observePreferences(): Flow<Preferences>
    suspend fun saveAssistant(profile: AssistantProfile, expectedRevision: Long): WriteResult<AssistantProfile>
    suspend fun savePreferences(preferences: Preferences): WriteResult<Preferences>
}
interface ConnectionRepository {
    fun observeConnections(): Flow<List<ConnectionProfile>>
    suspend fun get(id: ConnectionId): ConnectionProfile?
    suspend fun save(profile: ConnectionProfile, expectedRevision: Long): WriteResult<ConnectionProfile>
    suspend fun delete(id: ConnectionId): WriteResult<Unit>
}
fun interface OpenRecord { fun open(ref: RecordRef) }
interface Clock { fun nowEpochMillis(): Long }
interface IdGenerator { fun next(): String }
