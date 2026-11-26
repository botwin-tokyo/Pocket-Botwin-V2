package com.pocketbotwin.runtime.sync

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** Foreground, local-only recovery. No network, run submission or remote deletion is possible here. */
class LocalRecoveryCoordinator(
    private val notes: NoteRepository,
    private val calendar: CalendarRepository,
    private val lists: ListsRepository,
    private val contacts: ContactsRepository,
    private val chat: ChatStore,
    private val profiles: ProfileRepository,
    private val journal: RecoveryJournal,
    private val guard: RecoveryRevisionGuard,
    private val preferencesWriter: RecoveryPreferencesWriter,
    private val clock: Clock = object : Clock { override fun nowEpochMillis() = System.currentTimeMillis() },
) {
    private val mutex = Mutex()
    private val json = RecoveryCodec.json

    suspend fun export(scope: RecoveryScope = RecoveryScope()): ByteArray = mutex.withLock {
        RecoveryCodec.encode(snapshot(scope))
    }

    /** Validates the entire file and stages a private pre-import snapshot before any feature write. */
    suspend fun preview(bytes: ByteArray, scope: RecoveryScope = RecoveryScope(), mode: RecoveryMode = RecoveryMode.MERGE): RecoveryOperation = mutex.withLock {
        val decoded = RecoveryCodec.preview(bytes)
        val source = selected(decoded.packageData, scope)
        val before = snapshot(scope)
        RecoveryCodec.encode(before) // Ensure the pre-import snapshot is itself a recoverable bounded file.
        val local = entries(before, scope).associateBy { it.key }
        val listsNeedingChildWrites = source.items.filter { item ->
            val existing = local["LIST_ITEM:${item.id.value}"]
            existing == null || (mode == RecoveryMode.REPLACE_MATCHING && !same(RecoveryRecordKind.LIST_ITEM, existing.payload, json.encodeToString(item)))
        }.map { it.listId.value }.toSet()
        val steps = entries(source, scope).map { incoming ->
            val existing = local[incoming.key]
            val state = guard.inspect(incoming.kind, incoming.id)
            require(state.tombstoned || state.revision == existing?.revision || incoming.kind in setOf(RecoveryRecordKind.ASSISTANT, RecoveryRecordKind.PREFERENCES)) { "Local records changed while reading. Review the file again." }
            var action = when {
                state.tombstoned -> RecoveryStepAction.KEEP_TOMBSTONE
                existing != null && same(incoming.kind, existing.payload, incoming.payload) -> RecoveryStepAction.KEEP_LOCAL
                existing == null -> RecoveryStepAction.SAVE
                mode == RecoveryMode.REPLACE_MATCHING && incoming.kind != RecoveryRecordKind.MESSAGE -> RecoveryStepAction.SAVE
                incoming.kind == RecoveryRecordKind.NOTE -> RecoveryStepAction.COPY_NOTE
                else -> RecoveryStepAction.REVIEW
            }
            if (incoming.kind == RecoveryRecordKind.TASK_LIST && action == RecoveryStepAction.KEEP_LOCAL && json.decodeFromString<TaskList>(incoming.payload).archived && incoming.id in listsNeedingChildWrites) action = RecoveryStepAction.SAVE
            val output = if (action == RecoveryStepAction.COPY_NOTE) {
                val note = json.decodeFromString<Note>(incoming.payload)
                val copyId = RecordId("recovery-${RecoveryCodec.digest((decoded.digest + ":" + note.id.value).toByteArray()).take(40)}")
                json.encodeToString(note.copy(id = copyId, revision = 0, conflictOf = note.id))
            } else if (incoming.kind == RecoveryRecordKind.TASK_LIST && action == RecoveryStepAction.SAVE && json.decodeFromString<TaskList>(incoming.payload).archived && incoming.id in listsNeedingChildWrites) {
                json.encodeToString(json.decodeFromString<TaskList>(incoming.payload).copy(archived = false))
            } else incoming.payload
            RecoveryStep(incoming.key, incoming.kind, incoming.id, incoming.revision, existing?.revision, existing?.payload, incoming.payload, output, action,
                detail = when (action) {
                    RecoveryStepAction.KEEP_TOMBSTONE -> "A retained local deletion blocks this record. It will not be resurrected."
                    RecoveryStepAction.COPY_NOTE -> "Both versions are preserved. Incoming text is saved as a recoverable conflict copy."
                    RecoveryStepAction.REVIEW -> "Both values are kept in the private review journal. Choose a version explicitly."
                    else -> null
                })
        }
        val finalizers = steps.filter { it.kind == RecoveryRecordKind.TASK_LIST && it.action == RecoveryStepAction.SAVE && it.writePayload != it.incomingPayload }.map { step ->
            step.copy(key = "FINALIZE_TASK_LIST:${step.id}", expectedRevision = null, localPayload = step.writePayload, writePayload = step.incomingPayload, detail = "Restore the archived state after importing child items")
        }
        val plannedSteps = steps + finalizers
        val id = RecoveryCodec.digest((decoded.digest + json.encodeToString(scope) + mode.name + json.encodeToString(plannedSteps)).toByteArray())
        journal.read(id)?.let { return@withLock it }
        val operation = RecoveryOperation(id = id, sourceDigest = decoded.digest, source = source, before = before, scope = scope, mode = mode, steps = plannedSteps)
        journal.save(operation)
        operation
    }

    suspend fun latest(): RecoveryOperation? = journal.latest()

    /** User-requested recovery export; restoring it still requires normal preview and confirmation. */
    suspend fun exportPreImportSnapshot(id: String): ByteArray = mutex.withLock {
        val operation = requireNotNull(journal.read(id)) { "Recovery snapshot not found" }
        RecoveryCodec.encode(operation.before)
    }

    /** The confirmation is bound to the exact staged package, mode and collection scope. */
    suspend fun confirm(id: String, sourceDigest: String, scope: RecoveryScope, mode: RecoveryMode, onProgress: (RecoveryOperation) -> Unit = {}): RecoveryOperation = mutex.withLock {
        val operation = requireNotNull(journal.read(id)) { "Review the import first" }
        require(operation.sourceDigest == sourceDigest && operation.scope == scope && operation.mode == mode) { "The import scope changed. Review it again." }
        validateOperation(operation)
        val confirmed = operation.copy(confirmed = true)
        journal.save(confirmed)
        apply(confirmed, onProgress)
    }

    /** Restart resumes only an already confirmed operation. It never imports unconfirmed staging. */
    suspend fun resume(id: String, onProgress: (RecoveryOperation) -> Unit = {}): RecoveryOperation = mutex.withLock {
        val operation = requireNotNull(journal.read(id)) { "Recovery operation not found" }
        require(operation.confirmed) { "Confirm this import before continuing" }
        validateOperation(operation)
        apply(operation, onProgress)
    }

    enum class ConflictChoice { KEEP_LOCAL, USE_IMPORT }
    /** Called only after showing the step's actual local and incoming values and replacement warning. */
    suspend fun resolve(id: String, stepKey: String, choice: ConflictChoice, onProgress: (RecoveryOperation) -> Unit = {}): RecoveryOperation = mutex.withLock {
        var operation = requireNotNull(journal.read(id))
        require(operation.confirmed) { "Confirm this import first" }
        val step = operation.steps.single { it.key == stepKey }
        require(step.state == RecoveryStepState.CONFLICT && step.action == RecoveryStepAction.REVIEW) { "This conflict is no longer awaiting review" }
        require(choice != ConflictChoice.USE_IMPORT || step.kind != RecoveryRecordKind.MESSAGE) { "Existing history messages are immutable. Keep the local message; the imported value remains in review." }
        val updated = step.copy(action = if (choice == ConflictChoice.KEEP_LOCAL) RecoveryStepAction.KEEP_LOCAL else RecoveryStepAction.SAVE, state = RecoveryStepState.PENDING)
        operation = replace(operation, updated)
        journal.save(operation)
        apply(operation, onProgress)
    }

    private fun validateOperation(operation: RecoveryOperation) {
        require(operation.version == 1)
        RecoveryCodec.validate(operation.source)
        RecoveryCodec.validate(operation.before)
        // The selected source may have fewer collections than the original file; receipt binds its saved contents.
        require(operation.steps.map { it.key }.distinct().size == operation.steps.size)
        val sourceEntries = entries(operation.source, operation.scope).associateBy { it.key }
        operation.steps.forEach { step ->
            require(step.incomingPayload == sourceEntries["${step.kind.name}:${step.id}"]?.payload) { "The staged content changed" }
            val permitted = when {
                step.kind == RecoveryRecordKind.NOTE && step.writePayload != step.incomingPayload -> {
                    val note = json.decodeFromString<Note>(step.incomingPayload)
                    val copyId = RecordId("recovery-${RecoveryCodec.digest((operation.sourceDigest + ":" + note.id.value).toByteArray()).take(40)}")
                    json.encodeToString(note.copy(id = copyId, revision = 0, conflictOf = note.id))
                }
                step.kind == RecoveryRecordKind.TASK_LIST && !step.key.startsWith("FINALIZE_TASK_LIST:") && step.writePayload != step.incomingPayload -> json.encodeToString(json.decodeFromString<TaskList>(step.incomingPayload).copy(archived = false))
                else -> step.incomingPayload
            }
            require(step.writePayload == permitted) { "The staged write changed" }
        }
    }

    private suspend fun apply(initial: RecoveryOperation, onProgress: (RecoveryOperation) -> Unit): RecoveryOperation {
        var operation = initial
        onProgress(operation)
        for (original in operation.steps) {
            if (original.state !in setOf(RecoveryStepState.PENDING, RecoveryStepState.FAILED)) continue
            val applied = try { applyStep(original) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { original.copy(state = RecoveryStepState.FAILED, detail = "Local storage could not be read or written. Earlier saved records are retained; resume to retry.") }
            operation = replace(operation, applied)
            // If saving this receipt fails, stop. Restart rechecks content before retrying the same write identity.
            journal.save(operation)
            onProgress(operation)
            if (applied.state == RecoveryStepState.FAILED) break
        }
        return operation
    }

    private suspend fun applyStep(step: RecoveryStep): RecoveryStep {
        if (step.action == RecoveryStepAction.KEEP_LOCAL) return step.copy(state = RecoveryStepState.SKIPPED)
        if (step.action == RecoveryStepAction.KEEP_TOMBSTONE) return step.copy(state = RecoveryStepState.SKIPPED)
        if (step.action == RecoveryStepAction.REVIEW) return step.copy(state = RecoveryStepState.CONFLICT)
        if (step.action == RecoveryStepAction.COPY_NOTE && guard.inspect(RecoveryRecordKind.NOTE, step.id).tombstoned)
            return step.copy(state = RecoveryStepState.SKIPPED, detail = "The original note was deleted. No conflict copy was restored.")
        val writeId = if (step.action == RecoveryStepAction.COPY_NOTE) json.decodeFromString<Note>(step.writePayload).id.value else step.id
        val state = guard.inspect(step.kind, writeId)
        if (state.tombstoned) return step.copy(state = RecoveryStepState.SKIPPED, detail = "A local tombstone blocks this write. No record was restored.")
        val current = current(step.kind, writeId, step.writePayload)
        // Covers a crash after owning-store commit and before journal receipt. Never blindly repeat an append.
        if (current != null && same(step.kind, current.payload, step.writePayload)) return step.copy(state = RecoveryStepState.APPLIED, detail = if (step.action == RecoveryStepAction.COPY_NOTE) step.detail else "Already present; no duplicate write")
        val expected = if (step.action == RecoveryStepAction.COPY_NOTE) null else step.expectedRevision
        val base = if (step.action == RecoveryStepAction.COPY_NOTE) null else step.localPayload
        val finalizingArchive = step.key.startsWith("FINALIZE_TASK_LIST:") && step.kind == RecoveryRecordKind.TASK_LIST
        if ((!finalizingArchive && current?.revision != expected) || state.revision != current?.revision || (current != null && (base == null || !same(step.kind, current.payload, base))))
            return step.copy(state = RecoveryStepState.CONFLICT, action = RecoveryStepAction.REVIEW, detail = "The local record changed after preview. Nothing was overwritten. Review a fresh import to apply it.")
        if (!parentAvailable(step)) return step.copy(state = RecoveryStepState.CONFLICT, action = RecoveryStepAction.REVIEW, detail = "The parent is deleted, unavailable, or archived. No dependent record was written.")
        val result = write(step, current)
        return when (result) {
            is WriteResult.Saved<*> -> step.copy(state = RecoveryStepState.APPLIED)
            is WriteResult.Conflict<*> -> step.copy(state = RecoveryStepState.CONFLICT, action = RecoveryStepAction.REVIEW, detail = "A concurrent edit was preserved. Review a fresh import.")
            is WriteResult.Missing -> step.copy(state = RecoveryStepState.SKIPPED, detail = "The record or parent was deleted. It was not resurrected.")
            is WriteResult.Rejected -> step.copy(state = RecoveryStepState.CONFLICT, action = RecoveryStepAction.REVIEW, detail = "The owning store rejected this change. Existing data and staged import remain available for review.")
            is WriteResult.Failed -> step.copy(state = RecoveryStepState.FAILED, detail = "This record could not be saved. Earlier completed records are retained; resume to retry.")
        }
    }

    private suspend fun parentAvailable(step: RecoveryStep): Boolean = when (step.kind) {
        RecoveryRecordKind.LIST_ITEM -> json.decodeFromString<ListItem>(step.writePayload).let { item ->
            val parent = guard.inspect(RecoveryRecordKind.TASK_LIST, item.listId.value)
            !parent.tombstoned && lists.getList(item.listId)?.archived == false
        }
        RecoveryRecordKind.MESSAGE, RecoveryRecordKind.DRAFT -> {
            val parentId = json.parseToJsonElement(step.writePayload).jsonObject.getValue("conversationId").jsonPrimitive.content
            !guard.inspect(RecoveryRecordKind.CONVERSATION, parentId).tombstoned && chat.getConversation(ConversationId(parentId)) != null
        }
        else -> true
    }

    private suspend fun write(step: RecoveryStep, current: Entry?): WriteResult<*> {
        val revision = current?.revision ?: 0
        return when (step.kind) {
            RecoveryRecordKind.NOTE -> notes.save(json.decodeFromString<Note>(step.writePayload).copy(revision = revision), revision)
            RecoveryRecordKind.EVENT -> calendar.save(json.decodeFromString<CalendarEvent>(step.writePayload).copy(revision = revision), revision)
            RecoveryRecordKind.TASK_LIST -> lists.saveList(json.decodeFromString<TaskList>(step.writePayload).copy(revision = revision), revision)
            RecoveryRecordKind.LIST_ITEM -> lists.saveItem(json.decodeFromString<ListItem>(step.writePayload).copy(revision = revision), revision)
            RecoveryRecordKind.CONTACT -> contacts.save(json.decodeFromString<Contact>(step.writePayload).copy(revision = revision), revision)
            RecoveryRecordKind.CONVERSATION -> {
                val incoming = json.decodeFromString<Conversation>(step.writePayload)
                chat.saveConversation(incoming.copy(revision = revision, connectionId = chat.getConversation(incoming.id)?.connectionId), revision)
            }
            RecoveryRecordKind.MESSAGE -> chat.appendMessage(json.decodeFromString(step.writePayload))
            RecoveryRecordKind.DRAFT -> {
                val incoming = json.decodeFromString<Draft>(step.writePayload)
                chat.saveDraft(incoming.copy(revision = revision, attachmentIds = chat.observeDraft(incoming.conversationId).first()?.attachmentIds.orEmpty()), revision)
            }
            RecoveryRecordKind.ASSISTANT -> {
                val incoming = json.decodeFromString<AssistantProfile>(step.writePayload)
                val local = profiles.observeAssistant().first()
                profiles.saveAssistant(incoming.copy(id = local.id, avatarRef = local.avatarRef, revision = revision), revision)
            }
            RecoveryRecordKind.PREFERENCES -> preferencesWriter.save(json.decodeFromString(step.writePayload), json.decodeFromString(requireNotNull(step.localPayload)))
        }
    }

    private suspend fun snapshot(scope: RecoveryScope): RecoveryPackage {
        val allLists = if (SyncCollection.LISTS in scope.collections) lists.observeLists().first() else emptyList()
        val conversations = if (SyncCollection.HISTORY in scope.collections) chat.observeConversations().first() else emptyList()
        return RecoveryPackage(
            createdAtEpochMillis = clock.nowEpochMillis(),
            assistant = profiles.observeAssistant().first().copy(avatarRef = null),
            preferences = profiles.observePreferences().first(),
            notes = if (SyncCollection.NOTES in scope.collections) notes.observeNotes().first() else emptyList(),
            events = if (SyncCollection.CALENDAR in scope.collections) calendar.observeEvents().first() else emptyList(),
            lists = allLists,
            items = allLists.flatMap { lists.observeItems(it.id).first() },
            contacts = if (SyncCollection.CONTACTS in scope.collections) contacts.observeContacts().first() else emptyList(),
            conversations = conversations.map { it.copy(connectionId = null) },
            messages = conversations.flatMap { chat.observeMessages(it.id).first() }.map { it.copy(requestId = null, attachmentIds = emptyList(), cards = emptyList(), alternativeToMessageId = null) },
            drafts = conversations.mapNotNull { chat.observeDraft(it.id).first() }.map { it.copy(attachmentIds = emptyList()) },
        ).also(RecoveryCodec::validate)
    }

    private fun selected(value: RecoveryPackage, scope: RecoveryScope) = value.copy(
        notes = value.notes.takeIf { SyncCollection.NOTES in scope.collections }.orEmpty(),
        events = value.events.takeIf { SyncCollection.CALENDAR in scope.collections }.orEmpty(),
        lists = value.lists.takeIf { SyncCollection.LISTS in scope.collections }.orEmpty(),
        items = value.items.takeIf { SyncCollection.LISTS in scope.collections }.orEmpty(),
        contacts = value.contacts.takeIf { SyncCollection.CONTACTS in scope.collections }.orEmpty(),
        conversations = value.conversations.takeIf { SyncCollection.HISTORY in scope.collections }.orEmpty(),
        messages = value.messages.takeIf { SyncCollection.HISTORY in scope.collections }.orEmpty(),
        drafts = value.drafts.takeIf { SyncCollection.HISTORY in scope.collections }.orEmpty(),
    )
    private data class Entry(val kind: RecoveryRecordKind, val id: String, val revision: Long?, val payload: String) { val key get() = "${kind.name}:$id" }
    private fun entries(value: RecoveryPackage, scope: RecoveryScope): List<Entry> = buildList {
        value.notes.forEach { add(Entry(RecoveryRecordKind.NOTE, it.id.value, it.revision, json.encodeToString(it))) }
        value.events.forEach { add(Entry(RecoveryRecordKind.EVENT, it.id.value, it.revision, json.encodeToString(it))) }
        value.lists.forEach { add(Entry(RecoveryRecordKind.TASK_LIST, it.id.value, it.revision, json.encodeToString(it))) }
        value.items.sortedWith(compareBy({ it.listId.value }, { it.position }, { it.id.value })).forEach { add(Entry(RecoveryRecordKind.LIST_ITEM, it.id.value, it.revision, json.encodeToString(it))) }
        value.contacts.forEach { add(Entry(RecoveryRecordKind.CONTACT, it.id.value, it.revision, json.encodeToString(it))) }
        value.conversations.forEach { add(Entry(RecoveryRecordKind.CONVERSATION, it.id.value, it.revision, json.encodeToString(it))) }
        value.messages.forEach { add(Entry(RecoveryRecordKind.MESSAGE, it.id.value, 1, json.encodeToString(it))) }
        value.drafts.forEach { add(Entry(RecoveryRecordKind.DRAFT, it.conversationId.value, it.revision, json.encodeToString(it))) }
        if (scope.includeSettings) {
            add(Entry(RecoveryRecordKind.ASSISTANT, "assistant", value.assistant.revision, json.encodeToString(value.assistant)))
            add(Entry(RecoveryRecordKind.PREFERENCES, "preferences", 0, json.encodeToString(value.preferences)))
        }
    }
    private suspend fun current(kind: RecoveryRecordKind, id: String, incoming: String): Entry? = when (kind) {
        RecoveryRecordKind.NOTE -> notes.get(RecordId(id))?.let { Entry(kind, id, it.revision, json.encodeToString(it)) }
        RecoveryRecordKind.EVENT -> calendar.get(RecordId(id))?.let { Entry(kind, id, it.revision, json.encodeToString(it)) }
        RecoveryRecordKind.TASK_LIST -> lists.getList(RecordId(id))?.let { Entry(kind, id, it.revision, json.encodeToString(it)) }
        RecoveryRecordKind.LIST_ITEM -> {
            val parentId = json.decodeFromString<ListItem>(incoming).listId
            lists.observeItems(parentId).first().firstOrNull { it.id.value == id }?.let { Entry(kind, id, it.revision, json.encodeToString(it)) }
        }
        RecoveryRecordKind.CONTACT -> contacts.get(RecordId(id))?.let { Entry(kind, id, it.revision, json.encodeToString(it)) }
        RecoveryRecordKind.CONVERSATION -> chat.getConversation(ConversationId(id))?.let { Entry(kind, id, it.revision, json.encodeToString(it)) }
        RecoveryRecordKind.MESSAGE -> {
            val parentId = json.decodeFromString<Message>(incoming).conversationId
            chat.observeMessages(parentId).first().firstOrNull { it.id.value == id }?.let { Entry(kind, id, 1, json.encodeToString(it)) }
        }
        RecoveryRecordKind.DRAFT -> chat.observeDraft(ConversationId(id)).first()?.let { Entry(kind, id, it.revision, json.encodeToString(it)) }
        RecoveryRecordKind.ASSISTANT -> profiles.observeAssistant().first().let { Entry(kind, id, it.revision, json.encodeToString(it)) }
        RecoveryRecordKind.PREFERENCES -> profiles.observePreferences().first().let { Entry(kind, id, 0, json.encodeToString(it)) }
    }
    private fun same(kind: RecoveryRecordKind, left: String, right: String): Boolean {
        fun content(payload: String): JsonObject {
            val ignored = setOf("revision", "createdAtEpochMillis", "updatedAtEpochMillis") + when (kind) {
                RecoveryRecordKind.CONVERSATION -> setOf("connectionId")
                RecoveryRecordKind.MESSAGE -> setOf("requestId", "attachmentIds", "cards", "alternativeToMessageId")
                RecoveryRecordKind.DRAFT -> setOf("attachmentIds")
                RecoveryRecordKind.ASSISTANT -> setOf("id", "avatarRef")
                // Position is restored by the owning list's append policy, never by overwriting unrelated order.
                RecoveryRecordKind.LIST_ITEM -> setOf("position")
                else -> emptySet()
            }
            return JsonObject(json.parseToJsonElement(payload).jsonObject.filterKeys { it !in ignored }.mapValues { (key, value) ->
                if (key == "title" || key == "displayName") JsonPrimitive(value.jsonPrimitive.content.trim()) else value
            })
        }
        return content(left) == content(right)
    }
    private fun replace(operation: RecoveryOperation, step: RecoveryStep) = operation.copy(steps = operation.steps.map { if (it.key == step.key) step else it })
}
