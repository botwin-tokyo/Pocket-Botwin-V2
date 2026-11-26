package com.pocketbotwin.adapter.harness

import com.pocketbotwin.core.contracts.AiGateway
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** Explicit composition seam. Never selects another connection when an operation fails. */
class ConnectionGatewayRouter(private val resolve: (ConnectionId) -> AiGateway?) : AiGateway {
    override suspend fun probe(profile: ConnectionProfile): Outcome<CapabilitySnapshot> = resolve(profile.id)?.probe(profile) ?: unavailable()
    override suspend fun submit(turn: SubmitTurn, pending: RunRecord): Outcome<RunRecord> =
        if (turn.connectionId != pending.originConnectionId) Outcome.Unsupported("The turn must use its originating connection")
        else resolve(pending.originConnectionId)?.submit(turn, pending) ?: unavailable()
    override fun observe(run: RunRecord): Flow<RunEvent> = resolve(run.originConnectionId)?.observe(run) ?: emptyFlow()
    override suspend fun reconcile(run: RunRecord): Outcome<RunRecord> = resolve(run.originConnectionId)?.reconcile(run) ?: unavailable()
    override suspend fun requestStop(run: RunRecord): Outcome<Unit> = resolve(run.originConnectionId)?.requestStop(run) ?: unavailable()
    override suspend fun resolveApproval(run: RunRecord, decision: ApprovalDecision): Outcome<Unit> = resolve(run.originConnectionId)?.resolveApproval(run, decision) ?: unavailable()
    private fun unavailable(): Outcome.Unsupported = Outcome.Unsupported("The originating connection is unavailable. Configure or restore that profile; no fallback was selected")
}
