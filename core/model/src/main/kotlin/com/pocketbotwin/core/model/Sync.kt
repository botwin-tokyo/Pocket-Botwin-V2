package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable enum class SyncCollection { NOTES, LISTS, CALENDAR, CONTACTS, HISTORY }
@Serializable enum class SyncPhase { LOCAL_ONLY, IDLE, SYNCING, OFFLINE, DEGRADED, PAUSED, CONFLICT, ERROR }
@Serializable data class SyncStatus(val phase: SyncPhase = SyncPhase.LOCAL_ONLY, val destinationId: ConnectionId? = null, val lastSuccessfulAtEpochMillis: Long? = null, val pendingCount: Int = 0, val conflictCount: Int = 0, val collectionErrors: Map<SyncCollection, AppError> = emptyMap(), val hasMoreLocalChanges: Boolean = false, val hasMoreRemoteChanges: Boolean = false)
@Serializable data class SyncSelection(val destinationId: ConnectionId, val collections: Set<SyncCollection>, val contactFields: Set<String> = emptySet())
@Serializable data class Tombstone(val record: RecordRef, val revision: Long, val operationId: ActionId, val deletedAtEpochMillis: Long)
@Serializable data class Mutation(
    val schemaVersion: Int = CONTRACT_VERSION,
    val destinationId: ConnectionId,
    val collection: SyncCollection,
    val record: RecordRef,
    val operationId: ActionId,
    val baseRevision: Long,
    val deviceId: DeviceId,
    val localSequence: Long,
    val changedFields: Set<String> = emptySet(),
    val payload: JsonObject? = null,
    val tombstone: Tombstone? = null,
) {
    fun isValid(): Boolean = schemaVersion == CONTRACT_VERSION && baseRevision >= 0 && localSequence >= 0 && ((payload != null) xor (tombstone != null)) && (tombstone == null || tombstone.record == record && tombstone.operationId == operationId)
}
@Serializable data class SyncCursor(val destinationId: ConnectionId, val collection: SyncCollection, val value: String)
@Serializable data class SyncConflict(val operationId: ActionId, val record: RecordRef, val baseRevision: Long, val localRevision: Long, val remoteRevision: Long, val local: JsonObject?, val remote: JsonObject?, val conflictedFields: Set<String>)
@Serializable data class SyncProbe(val compatible: Boolean, val protocolVersion: String?, val supportedCollections: Set<SyncCollection>, val reason: String? = null)
@Serializable data class PushResult(val acknowledgedOperationIds: Set<ActionId>, val conflicts: List<SyncConflict> = emptyList())
@Serializable data class PullPage(val mutations: List<Mutation>, val nextCursor: SyncCursor?, val hasMore: Boolean)
