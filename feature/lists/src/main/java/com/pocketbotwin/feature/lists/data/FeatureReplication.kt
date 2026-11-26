package com.pocketbotwin.feature.lists.data

import androidx.room.withTransaction
import com.pocketbotwin.core.contracts.ReplicatedFeatureStore
import com.pocketbotwin.core.model.*
import java.security.MessageDigest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** Feature-owned v2 replication; reserved metadata rows add no database schema or network dependency. */
internal class ListsReplicationStore(private val database: ListsDatabase, private val repository: RoomListsRepository) : ReplicatedFeatureStore {
    override val collection = SyncCollection.LISTS
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    private val journal get() = database.journal()
    private data class Current(val revision: Long, val deleted: Boolean, val payload: JsonObject?)
    private val kinds = setOf(RecordKind.TASK_LIST, RecordKind.LIST_ITEM)
    override suspend fun journal(after: Long, limit: Int): List<LocalJournalMutation> {
        require(after >= -1 && limit in 1..100)
        return journal.changes(after, limit).map(::project)
    }
    override suspend fun journalSelected(after: Long, limit: Int, recordIds: Set<String>): List<LocalJournalMutation> {
        require(after >= -1 && limit in 1..100 && recordIds.size <= 500)
        recordIds.forEach { RecordId(it) }
        if (recordIds.isEmpty()) return emptyList()
        // Selection happens before SQL LIMIT, so unselected rows cannot starve a selected contact.
        return journal.selectedChanges(after, limit, recordIds).map(::project)
    }
    private fun project(row: ListsJournalEntity): LocalJournalMutation {
        val kind = RecordKind.valueOf(row.kind); require(kind in kinds && row.revision > 0 && row.baseRevision >= 0 && row.sequence > 0)
        val payload = if (row.deleted) null else objectPayload(row.payload).also { require(it["id"] == JsonPrimitive(row.recordId)) }
        return LocalJournalMutation(row.sequence, ActionId(row.operationId), RecordRef(kind, RecordId(row.recordId)), row.baseRevision, row.revision, payload, row.deleted, row.changedAt)
    }
    override suspend fun applyRemote(mutation: Mutation): ReplicaApplyResult {
        validate(mutation)
        return database.withTransaction {
            val key = receiptKey(mutation); val digest = digest(mutation)
            journal.receipt(key)?.let { previous ->
                require(previous.digest == digest) { "Replication operation identity reused" }
                if (previous.disposition == "CONFLICT_PRESERVED") {
                    val conflict = json.decodeFromString<SyncConflict>(requireNotNull(journal.metadata("conflict:$key")).payload)
                    return@withTransaction ReplicaApplyResult("CONFLICT_PRESERVED", conflict)
                }
                val revision = previous.disposition.substringAfter(':').toLong()
                return@withTransaction ReplicaApplyResult("ALREADY_APPLIED", localRevision = revision)
            }
            val current = current(mutation.record)
            val lineage = lineage(mutation.destinationId, mutation.record)
            val blocked = journal.metadata(blockKey(mutation.destinationId, mutation.record)) != null
            val issues = ListsReplicaPolicy.conflictFields(current?.revision, current?.deleted == true, lineage, mutation.baseRevision, mutation.tombstone != null, blocked) + extraConflicts(mutation, current)
            if (issues.isNotEmpty()) return@withTransaction preserve(mutation, current, issues, key, digest)
            if (current?.deleted == true && mutation.tombstone != null) {
                saveLineage(mutation.destinationId, mutation.record, mutation.baseRevision + 1, current.revision)
                journal.receipt(ListsInboxEntity(key, digest, "APPLIED:${current.revision}"))
                return@withTransaction ReplicaApplyResult("APPLIED", localRevision = current.revision)
            }
            // Room's nested transaction context is shared with the existing validated CRUD methods.
            val related = relatedBefore(mutation)
            journal.suppress(true)
            val result = try { commit(mutation, current) } finally { journal.suppress(false) }
            when (result) {
                is WriteResult.Saved -> {
                    val updated = requireNotNull(current(mutation.record))
                    updateRelatedLineage(mutation, related)
                    saveLineage(mutation.destinationId, mutation.record, mutation.baseRevision + 1, updated.revision)
                    journal.receipt(ListsInboxEntity(key, digest, "APPLIED:${updated.revision}"))
                    ReplicaApplyResult("APPLIED", localRevision = updated.revision)
                }
                is WriteResult.Failed -> error("Feature storage could not commit replication") // roll back every nested write and suppression change
                else -> preserve(mutation, current, setOf("payload"), key, digest)
            }
        }
    }
    override suspend fun acknowledgeLocal(mutation: Mutation, remoteRevision: Long) {
        validate(mutation); require(remoteRevision > 0 && mutation.localSequence > 0)
        database.withTransaction {
            val originalLocalRevision = mutation.baseRevision + 1
            val key = "ack:${receiptKey(mutation)}"; val digest = digest(mutation) + ":$remoteRevision"
            journal.receipt(key)?.let { require(it.digest == digest) { "Replication acknowledgement changed" }; return@withTransaction }
            val current = requireNotNull(current(mutation.record)) { "Acknowledged local identity is missing" }
            require(current.revision >= originalLocalRevision)
            // A later local delete can purge earlier journal payloads. The caller retains the frozen
            // outbound mutation; when the journal snapshot remains, verify its exact source identity.
            journal.change(mutation.localSequence)?.let { source ->
                require(source.operationId == mutation.operationId.value && source.recordId == mutation.record.id.value && source.kind == mutation.record.kind.name && source.revision == originalLocalRevision && source.deleted == (mutation.tombstone != null))
                mutation.payload?.let { sent -> val captured = objectPayload(source.payload); require(sent.all { captured[it.key] == it.value }) }
            }
            val previous = lineage(mutation.destinationId, mutation.record)
            if (previous == null || remoteRevision > previous.remoteRevision) {
                require(previous == null || originalLocalRevision >= previous.localRevision) { "Acknowledgement would regress local lineage" }
                // Keep the revision that was sent, never the current (possibly subsequently edited) row.
                saveLineage(mutation.destinationId, mutation.record, remoteRevision, originalLocalRevision)
            } else if (remoteRevision == previous.remoteRevision) require(originalLocalRevision <= previous.localRevision)
            journal.receipt(ListsInboxEntity(key, digest, "ACKNOWLEDGED:$originalLocalRevision"))
        }
    }
    override suspend fun conflicts(): List<SyncConflict> = journal.conflicts().map { json.decodeFromString<SyncConflict>(it.payload) }
    private suspend fun preserve(m: Mutation, current: Current?, fields: Set<String>, key: String, digest: String): ReplicaApplyResult {
        val local = if (current?.deleted == true) tombstoneSnapshot(m.record, current.revision) else current?.payload
        val remote = m.payload ?: json.encodeToJsonElement(requireNotNull(m.tombstone)).jsonObject
        val conflict = SyncConflict(m.operationId, m.record, m.baseRevision, current?.revision ?: 0, m.baseRevision + 1, local, remote, fields)
        journal.conflict(ListsConflictEntity("conflict:$key", json.encodeToString(conflict)))
        // No later remote update silently resolves an earlier unresolved conflict or tombstone.
        journal.metadata(ListsConflictEntity(blockKey(m.destinationId, m.record), "{\"blocked\":true}"))
        journal.receipt(ListsInboxEntity(key, digest, "CONFLICT_PRESERVED"))
        return ReplicaApplyResult("CONFLICT_PRESERVED", conflict)
    }
    private suspend fun lineage(destination: ConnectionId, record: RecordRef): ReplicaLineage? = journal.metadata(stateKey(destination, record))?.let {
        json.decodeFromString<ReplicaLineage>(it.payload).also { value -> require(value.record == record && value.localRevision >= 0 && value.remoteRevision >= 0) }
    }
    private suspend fun saveLineage(destination: ConnectionId, record: RecordRef, remote: Long, local: Long) {
        journal.metadata(ListsConflictEntity(stateKey(destination, record), json.encodeToString(ReplicaLineage(record, remote, local))))
    }
    private fun stateKey(destination: ConnectionId, record: RecordRef) = "state:" + hash(json.encodeToString(destination) + ":" + json.encodeToString(record))
    private fun blockKey(destination: ConnectionId, record: RecordRef) = stateKey(destination, record) + ":blocked"
    private fun receiptKey(m: Mutation) = "incoming:" + hash(json.encodeToString(m.destinationId) + ":" + json.encodeToString(m.deviceId) + ":" + json.encodeToString(m.operationId))
    private fun digest(m: Mutation) = hash(canonical(json.encodeToJsonElement(m.copy(changedFields = m.changedFields.toSortedSet()))))
    private fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun canonical(value: JsonElement): String = when (value) {
        is JsonObject -> value.toSortedMap().entries.joinToString(",", "{", "}") { JsonPrimitive(it.key).toString() + ":" + canonical(it.value) }
        is JsonArray -> value.joinToString(",", "[", "]", transform = ::canonical)
        else -> value.toString()
    }
    private fun objectPayload(text: String): JsonObject { require(text.toByteArray().size <= 262_144); return json.parseToJsonElement(text).jsonObject }
    private fun tombstoneSnapshot(record: RecordRef, revision: Long) = buildJsonObject { put("id", record.id.value); put("revision", revision); put("deleted", true) }
    private fun validate(m: Mutation) {
        require(m.isValid() && m.collection == collection && m.record.kind in kinds && m.baseRevision < Long.MAX_VALUE && m.changedFields.size <= 32)
        m.tombstone?.let { require(it.revision == m.baseRevision + 1 && it.deletedAtEpochMillis >= 0) }
        val allowed = fields(m.record.kind)
        require(m.changedFields.all { it in allowed })
        m.payload?.let { payload ->
            require(payload.toString().toByteArray().size <= 262_144 && payload["id"] == JsonPrimitive(m.record.id.value) && payload.keys.all { it in allowed })
            for (key in listOf("revision", "createdAtEpochMillis", "updatedAtEpochMillis")) payload[key]?.let { require(it is JsonPrimitive && !it.isString && it.longOrNull?.let { v -> v >= 0 } == true) }
        }
    }
    private fun fields(kind: RecordKind): Set<String> = when(kind) {
        RecordKind.TASK_LIST -> setOf("id", "revision", "createdAtEpochMillis", "updatedAtEpochMillis", "title", "archived")
        RecordKind.LIST_ITEM -> setOf("id", "revision", "createdAtEpochMillis", "updatedAtEpochMillis", "listId", "title", "completed", "position", "dueDate", "notes")
        else -> emptySet()
    }
    private suspend fun current(ref: RecordRef): Current? = when(ref.kind) {
        RecordKind.TASK_LIST -> database.records().getList(ref.id.value)?.let { Current(it.revision, it.deleted, if(it.deleted) null else objectPayload(it.payload)) }
        RecordKind.LIST_ITEM -> database.records().getItem(ref.id.value)?.let { Current(it.revision, it.deleted, if(it.deleted) null else objectPayload(it.payload)) }
        else -> null
    }?.also { row -> row.payload?.let { require(it["id"] == JsonPrimitive(ref.id.value) && it["revision"]?.jsonPrimitive?.longOrNull == row.revision) } }
    private suspend fun clean(destination:ConnectionId, ref:RecordRef, revision:Long):Boolean =
        lineage(destination,ref)?.localRevision == revision && journal.metadata(blockKey(destination,ref)) == null
    private suspend fun extraConflicts(m:Mutation, current:Current?):Set<String> {
        if(current?.deleted == true && m.tombstone != null) return emptySet()
        return try {
            if(m.record.kind == RecordKind.TASK_LIST) {
                m.payload?.let { val list=json.decodeFromJsonElement<TaskList>(it);require(list.id == m.record.id && RecordValidators.title(list.title) is ValidationResult.Valid) }
                if(m.tombstone != null) {
                    val children=database.records().items(m.record.id.value)
                    if(children.size>500 || children.any { !clean(m.destinationId,RecordRef(RecordKind.LIST_ITEM,RecordId(it.id)),it.revision) }) return setOf("children")
                }
                emptySet()
            } else {
                val proposed=m.payload?.let { json.decodeFromJsonElement<ListItem>(it).also { item -> require(item.id == m.record.id && RecordValidators.listItem(item) is ValidationResult.Valid && item.notes.length <= 100_000) } }
                val old=database.records().getItem(m.record.id.value)
                val parentId=proposed?.listId?.value ?: old?.listId ?: return setOf("listId")
                if(old!=null && old.listId!=parentId) return setOf("listId")
                val parent=database.records().getList(parentId) ?: return setOf("listId")
                if(parent.deleted || parent.archived || !clean(m.destinationId,RecordRef(RecordKind.TASK_LIST,RecordId(parentId)),parent.revision)) return setOf("parent_revision")
                if(proposed!=null) {
                    val positions=database.records().items(parentId)
                    if(positions.size>500) return setOf("position")
                    val maximum=positions.maxOfOrNull { it.position } ?: -1
                    if(old==null && (maximum==Long.MAX_VALUE || proposed.position!=maximum+1) || old!=null && proposed.position!=old.position) return setOf("position")
                }
                emptySet()
            }
        } catch (_:IllegalArgumentException) { setOf("payload") }
    }
    private suspend fun commit(m:Mutation,current:Current?):WriteResult<*> = when(m.record.kind) {
        RecordKind.TASK_LIST -> if(m.tombstone!=null) repository.deleteList(m.record.id,requireNotNull(current).revision) else repository.saveList(json.decodeFromJsonElement<TaskList>(requireNotNull(m.payload)),current?.revision ?: 0)
        RecordKind.LIST_ITEM -> if(m.tombstone!=null) repository.deleteItem(m.record.id,requireNotNull(current).revision) else repository.saveItem(json.decodeFromJsonElement<ListItem>(requireNotNull(m.payload)),current?.revision ?: 0)
        else -> error("Unsupported record kind")
    }
    private suspend fun relatedBefore(m:Mutation):Map<RecordRef,Long> = when {
        m.record.kind==RecordKind.TASK_LIST && m.tombstone!=null -> database.records().items(m.record.id.value).associate { RecordRef(RecordKind.LIST_ITEM,RecordId(it.id)) to it.revision }
        m.record.kind==RecordKind.LIST_ITEM -> {
            val parentId=m.payload?.get("listId")?.jsonPrimitive?.content ?: requireNotNull(database.records().getItem(m.record.id.value)).listId
            val parent=requireNotNull(database.records().getList(parentId))
            mapOf(RecordRef(RecordKind.TASK_LIST,RecordId(parentId)) to parent.revision)
        }
        else -> emptyMap()
    }
    private suspend fun updateRelatedLineage(m:Mutation,related:Map<RecordRef,Long>) {
        related.forEach { (ref,before) ->
            val lineage=requireNotNull(lineage(m.destinationId,ref));require(lineage.localRevision==before)
            val after=requireNotNull(current(ref));require(after.revision==before+1)
            saveLineage(m.destinationId,ref,lineage.remoteRevision,after.revision)
        }
    }
}

/** Pure, wall-clock-independent conflict policy, also covered by JVM tests. */
internal object ListsReplicaPolicy {
    fun conflictFields(localRevision: Long?, localDeleted: Boolean, lineage: ReplicaLineage?, remoteBase: Long, remoteDelete: Boolean, blocked: Boolean): Set<String> = when {
        blocked -> setOf("unresolved_conflict")
        localRevision == null && lineage == null && remoteBase == 0L && !remoteDelete -> emptySet()
        localRevision == null -> setOf(if (remoteDelete) "deleted" else "revision")
        lineage == null -> setOf("unknown_local_identity")
        localRevision != lineage.localRevision || remoteBase != lineage.remoteRevision -> setOf("revision")
        localDeleted && !remoteDelete -> setOf("deleted")
        else -> emptySet()
    }
}
