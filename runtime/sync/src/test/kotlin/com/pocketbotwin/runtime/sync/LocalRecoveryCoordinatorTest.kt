package com.pocketbotwin.runtime.sync

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class LocalRecoveryCoordinatorTest {
    private val scope = RecoveryScope(setOf(SyncCollection.NOTES))
    private fun backup(vararg notes: Note) = RecoveryPackage(createdAtEpochMillis = 1, assistant = AssistantProfile(), preferences = Preferences(), notes = notes.toList())
    private fun note(id: String = "n1", text: String = "Incoming", revision: Long = 9) = Note(RecordId(id), "Note", text, revision = revision)

    @Test fun newDeviceRestoreUsesLocalRevisionsAndDuplicateImportIsIdempotent() = runTest {
        val fixture = Fixture()
        val bytes = RecoveryCodec.encode(backup(note()))
        val preview = fixture.coordinator.preview(bytes, scope)
        assertEquals(0, fixture.notes.writes)
        val applied = fixture.coordinator.confirm(preview.id, preview.sourceDigest, scope, RecoveryMode.MERGE)
        assertTrue(applied.finished)
        assertEquals(1L, fixture.notes.values.value.single().revision)
        assertEquals(1, fixture.notes.writes)
        val again = fixture.coordinator.preview(bytes, scope)
        fixture.coordinator.confirm(again.id, again.sourceDigest, scope, RecoveryMode.MERGE)
        assertEquals(1, fixture.notes.writes)
    }

    @Test fun mergeConflictKeepsOriginalAndStableRecoverableNoteCopy() = runTest {
        val fixture = Fixture(listOf(note(text = "Local", revision = 3)))
        val bytes = RecoveryCodec.encode(backup(note()))
        val review = fixture.coordinator.preview(bytes, scope)
        assertEquals(RecoveryStepAction.COPY_NOTE, review.steps.single().action)
        fixture.coordinator.confirm(review.id, review.sourceDigest, scope, RecoveryMode.MERGE)
        assertEquals("Local", fixture.notes.get(RecordId("n1"))?.body)
        assertEquals("Incoming", fixture.notes.values.value.single { it.conflictOf == RecordId("n1") }.body)
        val repeated = fixture.coordinator.preview(bytes, scope)
        fixture.coordinator.confirm(repeated.id, repeated.sourceDigest, scope, RecoveryMode.MERGE)
        assertEquals(2, fixture.notes.values.value.size)
        assertEquals(1, fixture.notes.writes)
    }

    @Test fun replaceMatchesOnlyAndRequiresExactReviewedScope() = runTest {
        val fixture = Fixture(listOf(note(text = "Old", revision = 3), note("absent", "Keep me", 2)))
        val preview = fixture.coordinator.preview(RecoveryCodec.encode(backup(note())), scope, RecoveryMode.REPLACE_MATCHING)
        try { fixture.coordinator.confirm(preview.id, preview.sourceDigest, scope, RecoveryMode.MERGE); fail("mode mismatch") } catch (_: IllegalArgumentException) { }
        assertEquals(0, fixture.notes.writes)
        fixture.coordinator.confirm(preview.id, preview.sourceDigest, scope, RecoveryMode.REPLACE_MATCHING)
        assertEquals("Incoming", fixture.notes.get(RecordId("n1"))?.body)
        assertEquals(4L, fixture.notes.get(RecordId("n1"))?.revision)
        assertEquals("Keep me", fixture.notes.get(RecordId("absent"))?.body)
    }

    @Test fun tombstoneBlocksMergeReplaceAndPreviewRace() = runTest {
        val fixture = Fixture()
        fixture.deleted[RecoveryRecordKind.NOTE to "n1"] = 7
        for (mode in RecoveryMode.entries) {
            val review = fixture.coordinator.preview(RecoveryCodec.encode(backup(note())), scope, mode)
            assertEquals(RecoveryStepAction.KEEP_TOMBSTONE, review.steps.single().action)
            fixture.coordinator.confirm(review.id, review.sourceDigest, scope, mode)
        }
        assertTrue(fixture.notes.values.value.isEmpty())
        val second = fixture.coordinator.preview(RecoveryCodec.encode(backup(note("n2"))), scope)
        fixture.deleted[RecoveryRecordKind.NOTE to "n2"] = 1
        fixture.coordinator.confirm(second.id, second.sourceDigest, scope, RecoveryMode.MERGE)
        assertTrue(fixture.notes.values.value.isEmpty())
    }

    @Test fun editAfterPreviewNeverOverwrites() = runTest {
        val fixture = Fixture(listOf(note(text = "Old", revision = 3)))
        val review = fixture.coordinator.preview(RecoveryCodec.encode(backup(note())), scope, RecoveryMode.REPLACE_MATCHING)
        fixture.notes.save(note(text = "Edited since preview"), 3)
        val result = fixture.coordinator.confirm(review.id, review.sourceDigest, scope, RecoveryMode.REPLACE_MATCHING)
        assertEquals(RecoveryStepState.CONFLICT, result.steps.single().state)
        assertEquals("Edited since preview", fixture.notes.get(RecordId("n1"))?.body)
    }

    @Test fun crashAfterOwningStoreCommitBeforeReceiptResumesWithoutDuplicateWrite() = runTest {
        val journal = MemoryJournal()
        val fixture = Fixture(journal = journal)
        val review = fixture.coordinator.preview(RecoveryCodec.encode(backup(note(), note("n2"))), scope)
        journal.failSaveNumber = 3 // staging, confirmation, then first record receipt
        try { fixture.coordinator.confirm(review.id, review.sourceDigest, scope, RecoveryMode.MERGE); fail("injected disk failure") } catch (_: java.io.IOException) { }
        assertEquals(1, fixture.notes.writes)
        journal.failSaveNumber = null
        val restarted = fixture.newCoordinator()
        val complete = restarted.resume(review.id)
        assertEquals(2, fixture.notes.writes)
        assertEquals(2, fixture.notes.values.value.size)
        assertTrue(complete.finished)
    }

    @Test fun unconfirmedStagingCannotResumeAndInvalidFileCannotWrite() = runTest {
        val fixture = Fixture()
        val review = fixture.coordinator.preview(RecoveryCodec.encode(backup(note())), scope)
        try { fixture.coordinator.resume(review.id); fail("unconfirmed import") } catch (_: IllegalArgumentException) { }
        try { fixture.coordinator.preview("{\"schemaVersion\":99}".toByteArray(), scope); fail("bad schema") } catch (_: IllegalArgumentException) { }
        assertEquals(0, fixture.notes.writes)
    }

    @Test fun fileJournalSurvivesNewInstanceAndRejectsTraversal() = runTest {
        val directory = Files.createTempDirectory("recovery-journal-test").toFile()
        try {
            val journal = FileRecoveryJournal(directory)
            val fixture = Fixture(journal = journal)
            val review = fixture.coordinator.preview(RecoveryCodec.encode(backup(note())), scope)
            assertEquals(review, FileRecoveryJournal(directory).read(review.id))
            assertEquals(review.id, FileRecoveryJournal(directory).latest()?.id)
            try { journal.read("../secret"); fail("path traversal") } catch (_: IllegalArgumentException) { }
        } finally { directory.deleteRecursively() }
    }

    @Test fun privateSnapshotPreservesPreImportAndNoRemoteRunMetadataExports() = runTest {
        val fixture = Fixture(listOf(note(text = "Before", revision = 2)))
        val review = fixture.coordinator.preview(RecoveryCodec.encode(backup(note())), scope, RecoveryMode.REPLACE_MATCHING)
        fixture.coordinator.confirm(review.id, review.sourceDigest, scope, RecoveryMode.REPLACE_MATCHING)
        assertEquals("Before", fixture.journal.read(review.id)?.before?.notes?.single()?.body)
        val c = ConversationId("c")
        fixture.chat.conversations.value = listOf(Conversation(c, "Chat", revision = 1, connectionId = ConnectionId("provider")))
        fixture.chat.messages.value = listOf(Message(MessageId("m"), c, MessageRole.ASSISTANT, "Text", requestId = RequestId("r"), attachmentIds = listOf(AttachmentId("photo")), cards = listOf(CardEnvelope(type = "note", title = "T", fallbackText = "F"))))
        val exported = RecoveryCodec.preview(fixture.coordinator.export(RecoveryScope(setOf(SyncCollection.HISTORY)))).packageData
        assertNull(exported.conversations.single().connectionId)
        assertNull(exported.messages.single().requestId)
        assertTrue(exported.messages.single().attachmentIds.isEmpty())
        assertTrue(exported.messages.single().cards.isEmpty())
        assertEquals(0, fixture.chat.runWrites)
    }

    @Test fun archiveRestorationOccursAfterChildItemsAndKeepsPackageOrder() = runTest {
        val fixture = Fixture()
        val listId = RecordId("list")
        val data = backup().copy(lists = listOf(TaskList(listId, "Archived", archived = true)), items = listOf(ListItem(RecordId("second"), listId, "Second", position = 10), ListItem(RecordId("first"), listId, "First", position = 0)))
        val listScope = RecoveryScope(setOf(SyncCollection.LISTS))
        val review = fixture.coordinator.preview(RecoveryCodec.encode(data), listScope)
        val applied = fixture.coordinator.confirm(review.id, review.sourceDigest, listScope, RecoveryMode.MERGE)
        assertTrue(applied.steps.all { it.state == RecoveryStepState.APPLIED })
        assertTrue(fixture.lists.values.value.single().archived)
        assertEquals(listOf("first", "second"), fixture.lists.items.value.sortedBy { it.position }.map { it.id.value })
        val parentRevision = fixture.lists.values.value.single().revision
        val repeated = fixture.coordinator.preview(RecoveryCodec.encode(data), listScope)
        fixture.coordinator.confirm(repeated.id, repeated.sourceDigest, listScope, RecoveryMode.MERGE)
        assertEquals(parentRevision, fixture.lists.values.value.single().revision)
    }

    @Test fun preferencesCompareAndSetAndProfileRestoreAreExplicit() = runTest {
        val fixture = Fixture()
        val settingsScope = RecoveryScope(emptySet(), includeSettings = true)
        val data = backup().copy(assistant = AssistantProfile(displayName = "New name"), preferences = Preferences(theme = ThemeMode.DARK))
        val review = fixture.coordinator.preview(RecoveryCodec.encode(data), settingsScope, RecoveryMode.REPLACE_MATCHING)
        fixture.coordinator.confirm(review.id, review.sourceDigest, settingsScope, RecoveryMode.REPLACE_MATCHING)
        assertEquals("New name", fixture.profiles.assistant.value.displayName)
        assertEquals(ThemeMode.DARK, fixture.profiles.preferences.value.theme)
    }

    @Test fun allCollectionsRestoreWithoutAnyRunSubmission() = runTest {
        val fixture = Fixture()
        val c = ConversationId("c")
        val data = backup(note()).copy(
            events = listOf(CalendarEvent(RecordId("event"), "Event", EventSchedule.AllDay("2026-10-01", "2026-10-02"))),
            contacts = listOf(Contact(RecordId("contact"), "Name")),
            conversations = listOf(Conversation(c, "Local history")),
            messages = listOf(Message(MessageId("message"), c, MessageRole.USER, "Old text")),
            drafts = listOf(Draft(c, "Do not send")),
        )
        val allScope = RecoveryScope()
        val review = fixture.coordinator.preview(RecoveryCodec.encode(data), allScope)
        val completed = fixture.coordinator.confirm(review.id, review.sourceDigest, allScope, RecoveryMode.MERGE)
        assertTrue(completed.steps.all { it.state == RecoveryStepState.APPLIED })
        val exported = RecoveryCodec.preview(fixture.coordinator.export(allScope)).packageData
        assertEquals(data.counts(), exported.counts())
        assertEquals("Do not send", fixture.chat.drafts.value.single().text)
        assertEquals(0, fixture.chat.runWrites)
    }

    @Test fun immutableMessageConflictCanOnlyKeepLocal() = runTest {
        val fixture = Fixture()
        val c = ConversationId("c")
        fixture.chat.conversations.value = listOf(Conversation(c, "History", revision = 1))
        fixture.chat.messages.value = listOf(Message(MessageId("m"), c, MessageRole.USER, "Local"))
        val data = backup().copy(conversations = fixture.chat.conversations.value, messages = listOf(Message(MessageId("m"), c, MessageRole.USER, "Incoming")))
        val historyScope = RecoveryScope(setOf(SyncCollection.HISTORY))
        val review = fixture.coordinator.preview(RecoveryCodec.encode(data), historyScope, RecoveryMode.REPLACE_MATCHING)
        val done = fixture.coordinator.confirm(review.id, review.sourceDigest, historyScope, RecoveryMode.REPLACE_MATCHING)
        val conflict = done.steps.single { it.kind == RecoveryRecordKind.MESSAGE }
        assertEquals(RecoveryStepState.CONFLICT, conflict.state)
        try { fixture.coordinator.resolve(done.id, conflict.key, LocalRecoveryCoordinator.ConflictChoice.USE_IMPORT); fail("immutable message") } catch (_: IllegalArgumentException) { }
        fixture.coordinator.resolve(done.id, conflict.key, LocalRecoveryCoordinator.ConflictChoice.KEEP_LOCAL)
        assertEquals("Local", fixture.chat.messages.value.single().text)
    }

    @Test fun deletedConversationPreventsChildResurrection() = runTest {
        val fixture = Fixture()
        val c = ConversationId("deleted")
        fixture.deleted[RecoveryRecordKind.CONVERSATION to c.value] = 2
        val data = backup().copy(conversations = listOf(Conversation(c, "Deleted")), messages = listOf(Message(MessageId("m"), c, MessageRole.USER, "Do not resurrect")), drafts = listOf(Draft(c, "Also deleted")))
        val historyScope = RecoveryScope(setOf(SyncCollection.HISTORY))
        val review = fixture.coordinator.preview(RecoveryCodec.encode(data), historyScope)
        fixture.coordinator.confirm(review.id, review.sourceDigest, historyScope, RecoveryMode.MERGE)
        assertTrue(fixture.chat.conversations.value.isEmpty())
        assertTrue(fixture.chat.messages.value.isEmpty())
        assertTrue(fixture.chat.drafts.value.isEmpty())
    }

    @Test fun deletingOriginalNoteAfterPreviewDoesNotRestoreItsConflictCopy() = runTest {
        val fixture = Fixture(listOf(note(text = "Local", revision = 2)))
        val review = fixture.coordinator.preview(RecoveryCodec.encode(backup(note())), scope)
        fixture.notes.values.value = emptyList()
        fixture.deleted[RecoveryRecordKind.NOTE to "n1"] = 3
        fixture.coordinator.confirm(review.id, review.sourceDigest, scope, RecoveryMode.MERGE)
        assertTrue(fixture.notes.values.value.isEmpty())
    }

    private class MemoryJournal : RecoveryJournal {
        val operations = linkedMapOf<String, RecoveryOperation>()
        var saves = 0
        var failSaveNumber: Int? = null
        override suspend fun read(id: String) = operations[id]
        override suspend fun save(operation: RecoveryOperation) { saves++; if (saves == failSaveNumber) throw java.io.IOException("injected"); operations[operation.id] = operation }
        override suspend fun latest() = operations.values.lastOrNull()
    }
    private class Fixture(seed: List<Note> = emptyList(), val journal: RecoveryJournal = MemoryJournal()) {
        val notes = Notes(seed)
        val lists = Lists()
        val chat = Chat()
        val profiles = Profiles()
        val deleted = mutableMapOf<Pair<RecoveryRecordKind, String>, Long>()
        private val calendar = Calendar()
        private val contacts = Contacts()
        val coordinator = newCoordinator()
        fun newCoordinator() = LocalRecoveryCoordinator(notes, calendar, lists, contacts, chat, profiles, journal,
            RecoveryRevisionGuard { kind, id ->
                val tombstone = deleted[kind to id]
                val revision = tombstone ?: when (kind) {
                    RecoveryRecordKind.NOTE -> notes.values.value.firstOrNull { it.id.value == id }?.revision
                    RecoveryRecordKind.EVENT -> calendar.values.value.firstOrNull { it.id.value == id }?.revision
                    RecoveryRecordKind.TASK_LIST -> lists.values.value.firstOrNull { it.id.value == id }?.revision
                    RecoveryRecordKind.LIST_ITEM -> lists.items.value.firstOrNull { it.id.value == id }?.revision
                    RecoveryRecordKind.CONTACT -> contacts.values.value.firstOrNull { it.id.value == id }?.revision
                    RecoveryRecordKind.CONVERSATION -> chat.conversations.value.firstOrNull { it.id.value == id }?.revision
                    RecoveryRecordKind.MESSAGE -> chat.messages.value.firstOrNull { it.id.value == id }?.let { 1L }
                    RecoveryRecordKind.DRAFT -> chat.drafts.value.firstOrNull { it.conversationId.value == id }?.revision
                    RecoveryRecordKind.ASSISTANT -> profiles.assistant.value.revision
                    RecoveryRecordKind.PREFERENCES -> 0L
                }
                RecoveryRecordState(revision, tombstone != null)
            }, RecoveryPreferencesWriter { value, expected -> if (profiles.preferences.value != expected) WriteResult.Conflict(profiles.preferences.value) else profiles.savePreferences(value) }, object : Clock { override fun nowEpochMillis() = 1L })
    }
    private class Notes(seed: List<Note>) : NoteRepository {
        val values = MutableStateFlow(seed); var writes = 0
        override fun observeNotes() = values
        override suspend fun get(id: RecordId) = values.value.firstOrNull { it.id == id }
        override suspend fun save(note: Note, expectedRevision: Long): WriteResult<Note> {
            val old = get(note.id)
            if (old != null && old.revision != expectedRevision) return WriteResult.Conflict(old)
            if (old == null && expectedRevision != 0L) return WriteResult.Missing
            val saved = note.copy(revision = expectedRevision + 1, createdAtEpochMillis = 123, updatedAtEpochMillis = 124)
            values.value = values.value.filterNot { it.id == saved.id } + saved; writes++; return WriteResult.Saved(saved)
        }
        override suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit> = error("Recovery must not delete")
    }
    private class Calendar : CalendarRepository {
        val values = MutableStateFlow(emptyList<CalendarEvent>())
        override fun observeEvents() = values
        override suspend fun get(id: RecordId) = values.value.firstOrNull { it.id == id }
        override suspend fun save(event: CalendarEvent, expectedRevision: Long): WriteResult<CalendarEvent> { val v = event.copy(revision = expectedRevision + 1); values.value = values.value.filterNot { it.id == v.id } + v; return WriteResult.Saved(v) }
        override suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit> = error("Recovery must not delete")
    }
    private class Contacts : ContactsRepository {
        val values = MutableStateFlow(emptyList<Contact>())
        override fun observeContacts() = values
        override suspend fun get(id: RecordId) = values.value.firstOrNull { it.id == id }
        override suspend fun save(contact: Contact, expectedRevision: Long): WriteResult<Contact> { val v = contact.copy(revision = expectedRevision + 1); values.value = values.value.filterNot { it.id == v.id } + v; return WriteResult.Saved(v) }
        override suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit> = error("Recovery must not delete")
    }
    private class Lists : ListsRepository {
        val values = MutableStateFlow(emptyList<TaskList>()); val items = MutableStateFlow(emptyList<ListItem>())
        override fun observeLists() = values
        override fun observeItems(listId: RecordId) = items.map { list -> list.filter { it.listId == listId } }
        override suspend fun getList(id: RecordId) = values.value.firstOrNull { it.id == id }
        override suspend fun saveList(list: TaskList, expectedRevision: Long): WriteResult<TaskList> { val v = list.copy(revision = expectedRevision + 1); values.value = values.value.filterNot { it.id == v.id } + v; return WriteResult.Saved(v) }
        override suspend fun saveItem(item: ListItem, expectedRevision: Long): WriteResult<ListItem> {
            val parent = getList(item.listId) ?: return WriteResult.Missing
            if (parent.archived) return WriteResult.Missing
            val old = items.value.firstOrNull { it.id == item.id }
            val v = item.copy(revision = expectedRevision + 1, position = old?.position ?: items.value.count { it.listId == item.listId }.toLong())
            items.value = items.value.filterNot { it.id == v.id } + v
            values.value = values.value.map { if (it.id == parent.id) it.copy(revision = it.revision + 1) else it }
            return WriteResult.Saved(v)
        }
        override suspend fun deleteList(id: RecordId, expectedRevision: Long): WriteResult<Unit> = error("Recovery must not delete")
        override suspend fun deleteItem(id: RecordId, expectedRevision: Long): WriteResult<Unit> = error("Recovery must not delete")
        override suspend fun reorder(listId: RecordId, orderedIds: List<RecordId>, expectedRevisions: Map<RecordId, Long>): WriteResult<List<ListItem>> = error("Existing order remains intact")
    }
    private class Profiles : ProfileRepository {
        val assistant = MutableStateFlow(AssistantProfile()); val preferences = MutableStateFlow(Preferences())
        override fun observeAssistant() = assistant
        override fun observePreferences() = preferences
        override suspend fun saveAssistant(profile: AssistantProfile, expectedRevision: Long): WriteResult<AssistantProfile> { if (assistant.value.revision != expectedRevision) return WriteResult.Conflict(assistant.value); assistant.value = profile.copy(revision = expectedRevision + 1); return WriteResult.Saved(assistant.value) }
        override suspend fun savePreferences(preferences: Preferences): WriteResult<Preferences> { this.preferences.value = preferences; return WriteResult.Saved(preferences) }
    }
    private class Chat : ChatStore {
        val conversations = MutableStateFlow(emptyList<Conversation>()); val messages = MutableStateFlow(emptyList<Message>()); val drafts = MutableStateFlow(emptyList<Draft>()); var runWrites = 0
        override fun observeConversations() = conversations
        override fun observeMessages(id: ConversationId) = messages.map { all -> all.filter { it.conversationId == id } }
        override fun observeDraft(id: ConversationId) = drafts.map { all -> all.firstOrNull { it.conversationId == id } }
        override suspend fun getConversation(id: ConversationId) = conversations.value.firstOrNull { it.id == id }
        override suspend fun saveConversation(conversation: Conversation, expectedRevision: Long): WriteResult<Conversation> { val v = conversation.copy(revision = expectedRevision + 1); conversations.value = conversations.value.filterNot { it.id == v.id } + v; return WriteResult.Saved(v) }
        override suspend fun saveDraft(draft: Draft, expectedRevision: Long): WriteResult<Draft> { val v = draft.copy(revision = expectedRevision + 1); drafts.value = drafts.value.filterNot { it.conversationId == v.conversationId } + v; return WriteResult.Saved(v) }
        override suspend fun appendMessage(message: Message): WriteResult<Message> { messages.value = messages.value + message; return WriteResult.Saved(message) }
        override suspend fun deleteLocal(id: ConversationId): WriteResult<Unit> = error("Recovery must not delete")
        override fun observeRun(requestId: RequestId): Flow<RunRecord?> = flowOf(null)
        override fun observeActiveRun(): Flow<RunRecord?> = flowOf(null)
        override suspend fun getRun(requestId: RequestId): RunRecord? = null
        override suspend fun activeRun(): RunRecord? = null
        override suspend fun appendUserMessageAndRun(message: Message, run: RunRecord): WriteResult<RunRecord> { runWrites++; error("Recovery must not submit") }
        override suspend fun saveRun(run: RunRecord): WriteResult<RunRecord> { runWrites++; error("Recovery must not modify run authority") }
    }
}
