package com.pocketbotwin.core.contracts
import com.pocketbotwin.core.model.*
/** Local transactional replication port. Owning features never instantiate a network adapter. */
interface ReplicatedFeatureStore {
    val collection:SyncCollection
    suspend fun journal(after:Long,limit:Int):List<LocalJournalMutation>
    suspend fun journalSelected(after:Long,limit:Int,recordIds:Set<String>):List<LocalJournalMutation>
    suspend fun applyRemote(mutation:Mutation):ReplicaApplyResult
    suspend fun acknowledgeLocal(mutation:Mutation,remoteRevision:Long)
    suspend fun conflicts():List<SyncConflict>
}
