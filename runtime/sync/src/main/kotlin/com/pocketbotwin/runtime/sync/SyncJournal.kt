package com.pocketbotwin.runtime.sync

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

@Serializable enum class OutboxDisposition { PENDING, ACKNOWLEDGED, CONFLICT }
@Serializable data class SyncOutboxEntry(val mutation: Mutation, val disposition: OutboxDisposition = OutboxDisposition.PENDING, val conflict: SyncConflict? = null, val wireMutation: Mutation? = null, val featureAcknowledged: Boolean = false)
@Serializable data class SyncInboxEntry(val mutation: Mutation, val applied: Boolean = false, val conflict: SyncConflict? = null)
@Serializable data class SyncPendingPage(val entries: List<SyncInboxEntry>, val cursor: SyncCursor, val hasMore: Boolean)
@Serializable data class SyncRevisionMapping(val record: RecordRef, val localRevision: Long, val remoteRevision: Long)
@Serializable data class SyncCollectionJournal(
    val destinationId: ConnectionId,
    val collection: SyncCollection,
    val journalSequence: Long = -1,
    val hasMoreLocalChanges: Boolean = false,
    val hasMoreRemoteChanges: Boolean = false,
    val revisionMappings: List<SyncRevisionMapping> = emptyList(),
    val outbox: List<SyncOutboxEntry> = emptyList(),
    val appliedOperationIds: Set<String> = emptySet(),
    val conflicts: List<SyncConflict> = emptyList(),
    val cursor: SyncCursor? = null,
    val pendingAck: SyncCursor? = null,
    val pendingPage: SyncPendingPage? = null,
    val pausedCode: String? = null,
)
@Serializable data class SyncJournalSnapshot(val schemaVersion: Int = 1, val collections: List<SyncCollectionJournal> = emptyList())

interface SyncJournal {
    suspend fun read(destinationId: ConnectionId, collection: SyncCollection): SyncCollectionJournal
    /** Atomic read/modify/durable replace. The transform must not perform external work. */
    suspend fun update(destinationId: ConnectionId, collection: SyncCollection, transform: (SyncCollectionJournal) -> SyncCollectionJournal): SyncCollectionJournal
}

/**
 * Small owner-operated deployment journal, app-private and excluded from portable/cloud backups.
 * No truncation on corruption/full disk/size limit. One process owns a file. A snapshot is fsynced
 * before atomic rename; never fall back to a non-atomic overwrite. Secrets are never stored here.
 */
class FileSyncJournal(private val file: File, private val maxBytes: Long = 32L * 1024 * 1024) : SyncJournal {
    private val lock = locks.computeIfAbsent(file.absoluteFile.normalize().path) { Any() }
    private fun readSnapshot(): SyncJournalSnapshot {
        if (!file.exists()) return SyncJournalSnapshot()
        require(file.length() <= maxBytes) { "Sync journal exceeds limit" }
        return json.decodeFromString<SyncJournalSnapshot>(file.readText()).also { snapshot ->
            require(snapshot.schemaVersion == 1) { "Unsupported sync journal schema" }
            require(snapshot.collections.map { it.destinationId to it.collection }.distinct().size == snapshot.collections.size) { "Duplicate collection journal" }
        }
    }
    override suspend fun read(destinationId: ConnectionId, collection: SyncCollection): SyncCollectionJournal = withContext(Dispatchers.IO) {
        synchronized(lock) { readSnapshot().collections.find { it.destinationId == destinationId && it.collection == collection } ?: SyncCollectionJournal(destinationId, collection) }
    }
    override suspend fun update(destinationId: ConnectionId, collection: SyncCollection, transform: (SyncCollectionJournal) -> SyncCollectionJournal): SyncCollectionJournal = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val snapshot = readSnapshot()
            val prior = snapshot.collections.find { it.destinationId == destinationId && it.collection == collection } ?: SyncCollectionJournal(destinationId, collection)
            val next = transform(prior)
            require(next.destinationId == destinationId && next.collection == collection)
            val bytes = json.encodeToString(snapshot.copy(collections = snapshot.collections.filterNot { it.destinationId == destinationId && it.collection == collection } + next)).toByteArray(Charsets.UTF_8)
            require(bytes.size <= maxBytes) { "Sync journal is full; preserve records and review storage" }
            val directory = file.absoluteFile.parentFile
            check(directory.isDirectory || directory.mkdirs())
            val temporary = File.createTempFile(".sync-", ".pending", directory)
            try {
                FileOutputStream(temporary).use { stream -> stream.write(bytes); stream.fd.sync() }
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally { temporary.delete() }
            next
        }
    }
    companion object {
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
        private val locks = ConcurrentHashMap<String, Any>()
    }
}
