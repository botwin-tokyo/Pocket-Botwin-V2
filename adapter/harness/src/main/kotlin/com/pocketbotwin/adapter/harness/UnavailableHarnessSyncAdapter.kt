package com.pocketbotwin.adapter.harness

import com.pocketbotwin.core.contracts.SyncAdapter
import com.pocketbotwin.core.model.*

/** The owner's actual harness API/version/schema were not supplied. No speculative routes exist. */
class UnavailableHarnessSyncAdapter : SyncAdapter {
    private fun unavailable() = Outcome.Unsupported("The actual harness contract is unavailable. Pocket self-hosted sync is a separate optional protocol; local history remains available.")
    override suspend fun probe(selection: SyncSelection): Outcome<SyncProbe> = unavailable()
    override suspend fun push(selection: SyncSelection, mutations: List<Mutation>): Outcome<PushResult> = unavailable()
    override suspend fun pull(selection: SyncSelection, cursor: SyncCursor?): Outcome<PullPage> = unavailable()
    override suspend fun ack(cursor: SyncCursor): Outcome<Unit> = unavailable()
}
