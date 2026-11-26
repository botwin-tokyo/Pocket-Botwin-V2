package com.pocketbotwin.runtime.sync

import com.pocketbotwin.core.model.*
import kotlinx.serialization.Serializable

/** Feature-owned journal and transaction boundary. Implementations never issue network requests. */
interface SyncFeaturePort {
    val collection: SyncCollection

    /**
     * Return immutable, ascending local mutations after the checkpoint, max [limit]. The feature
     * appends these in the SAME database transaction as its local edit. The operation ID is stable
     * across retries; remote-origin writes never append to this journal. Destination/device and
     * selected fields must be frozen when the owner explicitly enables replication.
     */
    suspend fun readLocalJournal(destinationId: ConnectionId, deviceId: DeviceId, afterSequence: Long, limit: Int): List<Mutation>

    /**
     * Atomically apply a remote mutation and an operation-ID inbox receipt in the owning feature.
     * If local edits/tombstones conflict, retain both versions and a review receipt atomically.
     * Replaying an applied operation returns ALREADY_APPLIED. Never execute archived tools/runs.
     * Remote revision is mutation.baseRevision + 1; return the committed localRevision for lineage
     * mapping. Do not compare wall-clock timestamps. Inbox identity includes deviceId + operationId.
     */
    suspend fun applyRemote(mutation: Mutation): SyncApplyResult

    /** Record local->remote lineage after server acceptance, idempotently in feature metadata. */
    suspend fun acknowledgeLocal(mutation: Mutation, remoteRevision: Long) = Unit
}

enum class SyncApplyDisposition { APPLIED, ALREADY_APPLIED, CONFLICT_PRESERVED }
data class SyncApplyResult(val disposition: SyncApplyDisposition, val conflict: SyncConflict? = null, val localRevision: Long? = null) {
    init { require(disposition != SyncApplyDisposition.CONFLICT_PRESERVED || conflict != null) }
}

@Serializable enum class SyncDirection { PUSH_ONLY, PULL_ONLY, BIDIRECTIONAL }
@Serializable enum class SyncDeletePolicy { NO_DELETES, PROPAGATE_TOMBSTONES }

/** This is a consent receipt, not a substitute for presenting and obtaining the user's approval. */
@Serializable data class ContactSyncConsent(
    val source: String,
    val fields: Set<String>,
    val direction: SyncDirection,
    val deletionPolicy: SyncDeletePolicy,
    val approvedAtEpochMillis: Long,
    val deviceWritesAllowed: Boolean = false,
    val recordIds: Set<String> = emptySet(),
)
@Serializable data class HistorySyncConsent(
    val conversationIds: Set<String>,
    val approvedAtEpochMillis: Long,
)
@Serializable data class SyncAuthorization(
    val destinationId: ConnectionId,
    val collections: Set<SyncCollection>,
    val approvedAtEpochMillis: Long,
    val contacts: ContactSyncConsent? = null,
    val history: HistorySyncConsent? = null,
) {
    fun selection(collection: SyncCollection) = SyncSelection(destinationId, setOf(collection), if (collection == SyncCollection.CONTACTS) contacts?.fields.orEmpty() else emptySet())
    fun permits(collection: SyncCollection, pushing: Boolean): Boolean {
        if (approvedAtEpochMillis <= 0 || collection !in collections) return false
        return when (collection) {
            SyncCollection.CONTACTS -> contacts?.let {
                it.approvedAtEpochMillis > 0 && it.source == "selected_app_contacts" && it.fields.isNotEmpty() &&
                    !it.deviceWritesAllowed && it.recordIds.isNotEmpty() && it.fields.all { field -> field in CONTACT_FIELDS } &&
                    (if (pushing) it.direction != SyncDirection.PULL_ONLY else it.direction != SyncDirection.PUSH_ONLY)
            } ?: false
            SyncCollection.HISTORY -> history?.let { it.approvedAtEpochMillis > 0 && it.conversationIds.isNotEmpty() } ?: false
            else -> true
        }
    }
    companion object {
        val CONTACT_FIELDS = setOf("displayName", "phones", "emails", "organization", "notes", "sourceLinks", "archived")
    }
}
