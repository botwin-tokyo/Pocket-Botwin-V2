package com.pocketbotwin.core.model
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
/** Immutable payload captured in the owning transaction, before destination selection/outbox import. */
@Serializable data class LocalJournalMutation(val sequence:Long,val operationId:ActionId,val record:RecordRef,val baseRevision:Long,val revision:Long,val payload:JsonObject?,val deleted:Boolean,val changedAtEpochMillis:Long)
data class ReplicaApplyResult(val disposition:String,val conflict:SyncConflict?=null,val localRevision:Long?=null)
@Serializable data class ReplicaLineage(val record:RecordRef,val remoteRevision:Long,val localRevision:Long)
