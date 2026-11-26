package com.pocketbotwin.feature.home

import android.content.Context
import android.database.sqlite.SQLiteException
import com.pocketbotwin.core.contracts.ChatStore
import kotlinx.coroutines.CancellationException
import androidx.room.Room
import androidx.room.withTransaction
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.data.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

data class DraftInsertionReceipt(val draft: Draft, val appliedNow: Boolean)

/** Feature-local content store. Credentials never enter this database. */
class HomeRepository internal constructor(internal val database: HomeDatabase, val isDemo: Boolean = false) : ChatStore {
    val replication:com.pocketbotwin.core.contracts.ReplicatedFeatureStore by lazy {HomeReplicationStore(this)}
    internal val dao = database.dao()
    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    internal fun now() = System.currentTimeMillis()
    internal fun id() = UUID.randomUUID().toString()
    override fun observeConversations(): Flow<List<Conversation>> = conversations()
    override fun observeMessages(id: ConversationId): Flow<List<Message>> = messages(id)
    override fun observeDraft(id: ConversationId): Flow<Draft?> = dao.observeDraft(id.value).map { row -> row?.let { json.decodeFromString<Draft>(it.payload) } }
    override fun observeRun(requestId: RequestId): Flow<RunRecord?> = dao.observeRun(requestId.value).map { row -> row?.let { json.decodeFromString<RunRecord>(it.payload) } }
    override fun observeActiveRun(): Flow<RunRecord?> = dao.observeAllRuns().map { rows -> rows.map { json.decodeFromString<RunRecord>(it.payload) }.firstOrNull { it.holdsActiveSlot } }
    override suspend fun getRun(requestId: RequestId): RunRecord? = dao.run(requestId.value)?.let { json.decodeFromString(it.payload) }
    override suspend fun activeRun(): RunRecord? = dao.allRuns().map { json.decodeFromString<RunRecord>(it.payload) }.firstOrNull { it.holdsActiveSlot }
    fun conversations(): Flow<List<Conversation>> = dao.observeConversations().map { rows -> rows.map { json.decodeFromString<Conversation>(it.payload) } }
    fun messages(id: ConversationId): Flow<List<Message>> = dao.observeMessages(id.value).map { rows -> rows.map { json.decodeFromString<Message>(it.payload) } }
    fun runs(id: ConversationId): Flow<List<RunRecord>> = dao.observeRuns(id.value).map { rows -> rows.map { json.decodeFromString<RunRecord>(it.payload) } }
    fun activeConversation(): Flow<ConversationId?> = dao.observeState("active_conversation").map { it?.value?.takeIf(String::isNotBlank)?.let(::ConversationId) }
    override suspend fun getConversation(id: ConversationId): Conversation? = dao.conversation(id.value)?.let { json.decodeFromString(it.payload) }
    suspend fun recoveryMessageState(id:MessageId):Pair<Long?,Boolean> = if(dao.message(id.value)!=null) Pair(1L,false) else Pair(null,false)
    suspend fun getDraft(id: ConversationId): Draft = dao.draft(id.value)?.let { json.decodeFromString(it.payload) } ?: Draft(id)
    suspend fun setActive(id: ConversationId) { require(dao.conversation(id.value) != null); dao.putState(HomeStateEntity("active_conversation", id.value)) }
    suspend fun restoreOrCreate(): Conversation = database.withTransaction {
        val active = dao.state("active_conversation")?.value?.takeIf(String::isNotBlank)?.let { dao.conversation(it) }
        active?.let { json.decodeFromString<Conversation>(it.payload) } ?: createConversation()
    }
    suspend fun createConversation(title: String = "New conversation"): Conversation = database.withTransaction {
        require(title.trim().isNotEmpty() && title.length <= 500)
        val value = Conversation(ConversationId(id()), title.trim(), now(), now(), revision = 1)
        put(value)
        dao.putDraft(DraftEntity(value.id.value, 0, json.encodeToString(Draft(value.id))))
        dao.putState(HomeStateEntity("active_conversation", value.id.value))
        value
    }
    suspend fun renameConversation(id: ConversationId, title: String) = database.withTransaction {
        require(title.trim().isNotEmpty() && title.length <= 500 && title.none(Char::isISOControl))
        val old = getConversation(id) ?: error("Conversation no longer exists")
        put(old.copy(title = title.trim(), revision = old.revision + 1, updatedAtEpochMillis = now()))
    }
    suspend fun archiveConversation(id: ConversationId, archived: Boolean) = database.withTransaction {
        val old = getConversation(id) ?: error("Conversation no longer exists")
        put(old.copy(archived = archived, revision = old.revision + 1, updatedAtEpochMillis = now()))
    }
    /** Recovery checks deletion identity even after local content has been removed. */
    suspend fun recoveryConversationState(id: ConversationId): Pair<Long?, Boolean> = database.withTransaction {
        val deleted = dao.state("deleted_conversation:${id.value}")
        if (deleted != null) return@withTransaction deleted.value.toLongOrNull() to true
        getConversation(id)?.revision to false
    }
    private suspend fun preserveDeletionIdentity(id: ConversationId) {
        getConversation(id)?.let { conversation ->
            dao.putState(HomeStateEntity("deleted_conversation:${id.value}", conversation.revision.toString()))
            if(database.journal().control()?.suppress!=true){database.archives().eraseOldContent(id.value);database.archives().append(HistoryArchiveEntity(operationId=this.id(),recordId=id.value,baseRevision=conversation.revision,revision=conversation.revision+1,payload="",deleted=true,changedAt=now()))}
        }
    }
    /** Removes only this device's copy, never sends a delete to a provider. */
    suspend fun deleteConversationLocally(id: ConversationId) = database.withTransaction {
        check(dao.allRuns().filter { it.conversationId == id.value }.none { json.decodeFromString<RunRecord>(it.payload).holdsActiveSlot }) { "Resolve the active run before deleting this conversation" }
        preserveDeletionIdentity(id)
        dao.deleteSessions(id.value)
        dao.deleteConversation(id.value)
        if (dao.state("active_conversation")?.value == id.value) dao.putState(HomeStateEntity("active_conversation", ""))
    }
    override suspend fun saveConversation(conversation: Conversation, expectedRevision: Long): WriteResult<Conversation> = write("save_conversation") {
        if (dao.state("deleted_conversation:${conversation.id.value}") != null)
            return@write WriteResult.Rejected(listOf(ValidationIssue("conversation", "DELETED_IDENTITY", "This conversation was deleted locally and cannot be restored over that deletion. Import it as a new conversation instead.")))
        val title = RecordValidators.title(conversation.title)
        if (title is ValidationResult.Invalid) return@write WriteResult.Rejected(title.issues)
        val old = getConversation(conversation.id)
        if (old != null && old.revision != expectedRevision) return@write WriteResult.Conflict(old)
        if(old!=null && ((old.connectionId!=null && old.connectionId!=conversation.connectionId) || (old.readOnly && !conversation.readOnly)))
            return@write WriteResult.Rejected(listOf(ValidationIssue("conversation","AUTHORITY_CHANGED","Restore content into a new conversation; existing history authority cannot be changed")))
        if (old == null && expectedRevision != 0L) return@write WriteResult.Missing
        val saved = conversation.copy(title = conversation.title.trim(), revision = expectedRevision + 1, updatedAtEpochMillis = now(), createdAtEpochMillis = old?.createdAtEpochMillis ?: now())
        put(saved); WriteResult.Saved(saved)
    }
    override suspend fun saveDraft(draft: Draft, expectedRevision: Long): WriteResult<Draft> = write("save_draft") {
        if (draft.text.length > ContractLimits.MAX_MESSAGE_CHARACTERS || draft.attachmentIds.size > ContractLimits.MAX_ATTACHMENTS)
            return@write WriteResult.Rejected(listOf(ValidationIssue("draft", "TOO_LARGE", "This draft exceeds the supported size")))
        if (getConversation(draft.conversationId) == null) return@write WriteResult.Missing
        val old = getDraft(draft.conversationId)
        if (old.revision != expectedRevision) return@write WriteResult.Conflict(old)
        val saved = draft.copy(revision = expectedRevision + 1, updatedAtEpochMillis = now())
        put(saved); WriteResult.Saved(saved)
    }
    /** One transaction owns selection dedupe, attachment metadata, and the exact draft revision. */
    suspend fun applyDraftInsertion(selectionId: String, draft: Draft, expectedRevision: Long, attachments: List<Attachment>): WriteResult<DraftInsertionReceipt> = write("apply_draft_insertion") {
        if (selectionId.isBlank() || selectionId.length > 500 || selectionId.any(Char::isISOControl))
            return@write WriteResult.Rejected(listOf(ValidationIssue("selection", "INVALID_SELECTION", "This selection could not be identified safely")))
        val receiptKey = "consumed_insertion:$selectionId"
        dao.state(receiptKey)?.let { receipt -> return@write WriteResult.Saved(DraftInsertionReceipt(getDraft(ConversationId(receipt.value)), false)) }
        if (getConversation(draft.conversationId) == null) return@write WriteResult.Missing
        val old = getDraft(draft.conversationId)
        if (old.revision != expectedRevision) return@write WriteResult.Conflict(DraftInsertionReceipt(old, false))
        if (draft.text.length > ContractLimits.MAX_MESSAGE_CHARACTERS || draft.attachmentIds.size > ContractLimits.MAX_ATTACHMENTS || attachments.size > ContractLimits.MAX_ATTACHMENTS || attachments.any { it.id !in draft.attachmentIds || it.sizeBytes !in 0..ContractLimits.MAX_ATTACHMENT_BYTES || it.localContentRef.isBlank() })
            return@write WriteResult.Rejected(listOf(ValidationIssue("selection", "INVALID_SELECTION", "The selected content exceeds the supported limits or is unavailable")))
        attachments.forEach { dao.putAttachment(AttachmentEntity(it.id.value, json.encodeToString(it))) }
        val saved = draft.copy(revision = expectedRevision + 1, updatedAtEpochMillis = now())
        put(saved)
        dao.putState(HomeStateEntity(receiptKey, draft.conversationId.value))
        WriteResult.Saved(DraftInsertionReceipt(saved, true))
    }

    override suspend fun deleteLocal(id: ConversationId): WriteResult<Unit> = write("delete_local_conversation") {
        if (activeRun()?.conversationId == id) return@write WriteResult.Rejected(listOf(ValidationIssue("run", "ACTIVE_RUN", "Resolve the active run before deleting its conversation")))
        preserveDeletionIdentity(id)
        dao.deleteSessions(id.value); dao.deleteConversation(id.value)
        if (dao.state("active_conversation")?.value == id.value) dao.putState(HomeStateEntity("active_conversation", ""))
        WriteResult.Saved(Unit)
    }
    override suspend fun appendUserMessageAndRun(message: Message, run: RunRecord): WriteResult<RunRecord> = write("prepare_turn") {
        getRun(run.requestId)?.let { return@write WriteResult.Conflict(it) }
        activeRun()?.let { return@write WriteResult.Conflict(it) }
        val conversation = getConversation(run.conversationId) ?: return@write WriteResult.Missing
        if(conversation.readOnly || (conversation.connectionId!=null && conversation.connectionId!=run.originConnectionId))
            return@write WriteResult.Rejected(listOf(ValidationIssue("run","AUTHORITY_CHANGED","Conversation authority changed before submission")))
        if (message.role != MessageRole.USER || message.requestId != run.requestId || message.conversationId != run.conversationId || message.text.length > ContractLimits.MAX_MESSAGE_CHARACTERS || dao.message(message.id.value) != null)
            return@write WriteResult.Rejected(listOf(ValidationIssue("message", "INVALID", "The prepared turn is invalid")))
        put(message); put(run)
        put(conversation.copy(updatedAtEpochMillis = now(), revision = conversation.revision + 1, connectionId = conversation.connectionId ?: run.originConnectionId))
        WriteResult.Saved(run)
    }
    override suspend fun saveRun(run: RunRecord): WriteResult<RunRecord> = write("save_run") {
        val old = getRun(run.requestId) ?: return@write WriteResult.Missing
        if (old.conversationId != run.conversationId || old.originConnectionId != run.originConnectionId || old.payloadDigest != run.payloadDigest || old.idempotencyKey != run.idempotencyKey || (old.remoteRunId!=null && old.remoteRunId!=run.remoteRunId) || (old.sessionMapping!=null && old.sessionMapping!=run.sessionMapping))
            return@write WriteResult.Rejected(listOf(ValidationIssue("run", "IDENTITY_CHANGED", "Run identity cannot change")))
        if ((old.activeSlotReleased && !run.activeSlotReleased) || (!old.activeSlotReleased && run.activeSlotReleased && (old.state != RunState.UNKNOWN_OUTCOME || run.state != RunState.UNKNOWN_OUTCOME)))
            return@write WriteResult.Rejected(listOf(ValidationIssue("run", "INVALID_SLOT_RELEASE", "The local active-slot recovery state cannot be changed this way")))
        if ((old.state.isTerminal && run != old) || (old.lastSequence?.let { (run.lastSequence ?: -1) < it } == true) || run.updatedAtEpochMillis < old.updatedAtEpochMillis)
            return@write WriteResult.Conflict(old)
        put(run)
        if (run.partialText.isNotEmpty() || run.cards.isNotEmpty()) {
            val original = dao.requestMessages(run.requestId.value).map { json.decodeFromString<Message>(it.payload) }.firstOrNull { it.role == MessageRole.USER }
            put(Message(MessageId("assistant-${run.requestId.value}"), run.conversationId, MessageRole.ASSISTANT, run.partialText, run.createdAtEpochMillis + 1, run.requestId, cards = run.cards, alternativeToMessageId = original?.alternativeToMessageId))
        }
        if(run.state.isTerminal)getConversation(run.conversationId)?.let {put(it.copy(revision=it.revision+1,updatedAtEpochMillis=now()))}
        WriteResult.Saved(run)
    }
    override suspend fun appendMessage(message: Message): WriteResult<Message> = write("append_message") {
        dao.message(message.id.value)?.let { return@write WriteResult.Conflict(json.decodeFromString<Message>(it.payload)) }
        if (getConversation(message.conversationId) == null) return@write WriteResult.Missing
        put(message);getConversation(message.conversationId)?.let {put(it.copy(revision=it.revision+1,updatedAtEpochMillis=now()))}; WriteResult.Saved(message)
    }
    suspend fun referencedAttachmentIds(): Set<AttachmentId> = database.withTransaction {
        (dao.allDrafts().flatMap { json.decodeFromString<Draft>(it.payload).attachmentIds } +
            dao.allMessages().flatMap { json.decodeFromString<Message>(it.payload).attachmentIds }).toSet()
    }
    suspend fun storeAttachment(attachment: Attachment) = dao.putAttachment(AttachmentEntity(attachment.id.value, json.encodeToString(attachment)))
    suspend fun getAttachment(id: AttachmentId): Attachment? = dao.attachment(id.value)?.let { json.decodeFromString(it.payload) }
    override suspend fun getSessionMapping(conversationId:ConversationId,connectionId:ConnectionId):SessionMapping? = dao.session(conversationId.value,connectionId.value)?.let { json.decodeFromString(it.payload) }
    override suspend fun saveSessionMapping(mapping:SessionMapping):WriteResult<SessionMapping> = write("save_session") {
        val conversation=getConversation(mapping.localConversationId) ?: return@write WriteResult.Missing
        if(conversation.connectionId!=null && conversation.connectionId!=mapping.connectionId)
            return@write WriteResult.Rejected(listOf(ValidationIssue("session","AUTHORITY_CHANGED","Keep the original connection for this conversation")))
        val existing=getSessionMapping(mapping.localConversationId,mapping.connectionId)
        if(existing!=null && existing!=mapping)return@write WriteResult.Conflict(existing)
        dao.putSession(SessionEntity(mapping.localConversationId.value,mapping.connectionId.value,json.encodeToString(mapping)))
        WriteResult.Saved(mapping)
    }
    suspend fun storeSession(mapping:SessionMapping) { check(saveSessionMapping(mapping) is WriteResult.Saved) }
    private suspend fun <T> write(operation: String, block: suspend () -> WriteResult<T>): WriteResult<T> = try { database.withTransaction { block() } }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: SQLiteException) { WriteResult.Failed(storageError(operation)) }
    catch (_: kotlinx.serialization.SerializationException) { WriteResult.Failed(storageError(operation)) }
    catch (_: IllegalStateException) { WriteResult.Failed(storageError(operation)) }

    internal suspend fun put(value:Conversation) {
        dao.putConversation(ConversationEntity(value.id.value,value.title,value.updatedAtEpochMillis,value.archived,value.revision,json.encodeToString(value)))
        if(database.journal().control()?.suppress!=true)database.archives().append(HistoryArchiveEntity(operationId=id(),recordId=value.id.value,baseRevision=(value.revision-1).coerceAtLeast(0),revision=value.revision,payload=HistoryArchiveCodec.snapshot(value,dao.messages(value.id.value).map {json.decodeFromString<Message>(it.payload)}).toString(),deleted=false,changedAt=value.updatedAtEpochMillis))
    }
    internal suspend fun put(value: Message) = dao.putMessage(MessageEntity(value.id.value, value.conversationId.value, value.createdAtEpochMillis, value.requestId?.value, json.encodeToString(value)))
    internal suspend fun put(value: Draft) = dao.putDraft(DraftEntity(value.conversationId.value, value.revision, json.encodeToString(value)))
    internal suspend fun put(value: RunRecord) = dao.putRun(RunEntity(value.requestId.value, value.conversationId.value, value.state.name, value.updatedAtEpochMillis, json.encodeToString(value)))
    fun close() = database.close()
    companion object {
        fun open(context: Context, demo: Boolean = false): HomeRepository = HomeRepository(
            Room.databaseBuilder(context.applicationContext, HomeDatabase::class.java, if (demo) "home-demo-v1.db" else "home-v1.db").addMigrations(HomeJournalSchema.migration,HistoryArchiveSchema.migration).addCallback(HomeJournalSchema.callback).build(), demo,
        )
    }
}

private fun storageError(operation: String) = AppError("home", operation, "LOCAL_STORAGE_FAILED", "Could not save locally. Your text is still in the editor. Free storage and retry, or copy it before leaving.", retryable = true, remediation = Remediation.RESTORE_BACKUP)
