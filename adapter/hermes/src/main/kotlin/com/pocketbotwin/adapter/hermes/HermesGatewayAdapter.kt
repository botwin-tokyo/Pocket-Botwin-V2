package com.pocketbotwin.adapter.hermes

import com.pocketbotwin.core.contracts.AiGateway
import com.pocketbotwin.core.contracts.SecretStore
import com.pocketbotwin.core.model.*
import com.pocketbotwin.core.network.HttpTransport
import com.pocketbotwin.core.network.StreamingHttpTransport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Capability-gated native Hermes sessions and durable runs; never substitutes another provider. */
class HermesGatewayAdapter(
    private val profile: ConnectionProfile,
    transport: HttpTransport,
    secrets: SecretStore,
    private val now: () -> Long = System::currentTimeMillis,
) : AiGateway {
    private val client = HermesCapabilityClient(transport, secrets, now)
    private val sessions = HermesSessionAdapter(profile, transport, secrets)
    private val runs = HermesRunAdapter(profile, transport, secrets, now)
    private val canStream = transport is StreamingHttpTransport
    private val discoveryLock = Mutex()
    @Volatile private var discovery: HermesDiscovery? = null
    override suspend fun probe(profile: ConnectionProfile): Outcome<CapabilitySnapshot> {
        if (profile != this.profile) return Outcome.Unsupported("Probe the exact Hermes connection configuration")
        return discoveryLock.withLock {
            when (val result = client.discover(profile)) {
                is Outcome.Success -> {
                    val checked = if (canStream) result.value else result.value.copy(snapshot = result.value.snapshot.copy(flags = result.value.snapshot.flags +
                        (Capability.STREAMING to CapabilityFlag(false, CapabilityEvidence.UNAVAILABLE, "Streaming transport is unavailable; status polling remains supported"))))
                    discovery = checked
                    Outcome.Success(checked.snapshot)
                }
                else -> { discovery = null; result.castFailure() }
            }
        }
    }
    private suspend fun requireCapability(capability: Capability): Outcome<Unit> {
        val cached = discovery
        if (cached == null || cached.snapshot.expiresAtEpochMillis?.let { now() >= it } == true) {
            val result = probe(profile)
            if (result !is Outcome.Success) return result.castFailure()
        }
        return if (discovery?.snapshot?.supports(capability, now()) == true) Outcome.Success(Unit)
        else Outcome.Unsupported("This Hermes deployment did not advertise the exact supported ${capability.name.lowercase()} contract")
    }
    override suspend fun prepareSession(turn: SubmitTurn, existing: SessionMapping?): Outcome<SessionMapping?> {
        if (turn.connectionId != profile.id) return hermesFailure("session", "PROFILE_MISMATCH", "Use this conversation's original connection")
        val capability = requireCapability(Capability.TEXT)
        if (capability !is Outcome.Success) return capability.castFailure()
        return sessions.ensure(turn.conversationId, existing)
    }
    override suspend fun submit(turn: SubmitTurn, pending: RunRecord): Outcome<RunRecord> {
        val capability = requireCapability(Capability.TEXT)
        if (capability !is Outcome.Success) return capability.castFailure()
        return runs.submit(turn, pending)
    }
    override fun observe(run: RunRecord): Flow<RunEvent> = flow {
        if (run.originConnectionId != profile.id || run.remoteRunId == null || run.state.isTerminal) return@flow
        if (requireCapability(Capability.STREAMING) is Outcome.Success) emitAll(runs.events(run))
        else emit(RunEvent.Disconnected(EventContext(run.requestId, profile.id, runId = run.remoteRunId, observedAtEpochMillis = now())))
    }
    override suspend fun reconcile(run: RunRecord): Outcome<RunRecord> {
        if (run.originConnectionId != profile.id) return hermesFailure("status", "PROFILE_MISMATCH", "Restore this run's original connection")
        if (run.state.isTerminal) return Outcome.Success(run)
        return runs.status(run)
    }
    /** Safe capability-only preflight; never contacts a run-control POST route. */
    suspend fun prepareStop(run: RunRecord): Outcome<Unit> {
        if (run.remoteRunId == null) return Outcome.Unsupported("The remote run identity is unknown; no stop request was sent")
        if (run.originConnectionId != profile.id || run.sessionMapping?.let { sessions.belongs(it) && it.localConversationId == run.conversationId } != true)
            return hermesFailure("stop", "PROFILE_MISMATCH", "Restore this run's original Hermes session and connection")
        return requireCapability(Capability.CANCELLATION)
    }
    override suspend fun requestStop(run: RunRecord): Outcome<Unit> {
        val capability = prepareStop(run)
        if (capability !is Outcome.Success) return capability
        return runs.stop(run)
    }
    override suspend fun resolveApproval(run: RunRecord, decision: ApprovalDecision): Outcome<Unit> {
        val capability = requireCapability(Capability.APPROVALS)
        if (capability !is Outcome.Success) return capability
        return runs.approve(run, decision)
    }
    suspend fun history(mapping: SessionMapping, offset: Int = 0, limit: Int = 100): Outcome<HermesHistoryPage> {
        val capability = requireCapability(Capability.SESSION_HISTORY)
        if (capability !is Outcome.Success) return capability.castFailure()
        return sessions.history(mapping, offset, limit)
    }
}
