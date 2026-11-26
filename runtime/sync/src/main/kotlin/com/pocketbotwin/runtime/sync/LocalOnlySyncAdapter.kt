package com.pocketbotwin.runtime.sync
import com.pocketbotwin.core.contracts.SyncAdapter
import com.pocketbotwin.core.model.*
/** Disabled until an owner-selected, documented server contract passes conformance tests. */
class LocalOnlySyncAdapter : SyncAdapter {
 override suspend fun probe(selection:SyncSelection):Outcome<SyncProbe> = Outcome.Unsupported("No verified self-hosted sync protocol is configured. No server was contacted; local records remain available.")
 override suspend fun push(selection:SyncSelection,mutations:List<Mutation>):Outcome<PushResult> = Outcome.Unsupported("Replication is disabled until a compatible server is verified")
 override suspend fun pull(selection:SyncSelection,cursor:SyncCursor?):Outcome<PullPage> = Outcome.Unsupported("Replication is disabled until a compatible server is verified")
 override suspend fun ack(cursor:SyncCursor):Outcome<Unit> = Outcome.Unsupported("No remote delivery was applied")
}
