package com.pocketbotwin.core.testing

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow

class FakeClock(private var current: Long = 1_790_769_600_000L) : Clock {
    override fun nowEpochMillis(): Long = current
    fun advanceBy(millis: Long) { require(millis >= 0); current += millis }
}
class DeterministicIds(private val prefix: String = "demo") : IdGenerator {
    private var sequence = 0L
    override fun next(): String = "$prefix-${++sequence}"
}
/** One-shot, feature-local failures. Nothing globally poisons another fake. */
class FailureScript {
    private val failures = ArrayDeque<AppError>()
    fun enqueue(error: AppError) { failures.addLast(error) }
    fun next(): AppError? = if (failures.isEmpty()) null else failures.removeFirst()
}

class FakeNoteRepository(private val clock: Clock, seed: List<Note> = emptyList(), val failures: FailureScript = FailureScript()) : NoteRepository {
    private val notes = MutableStateFlow(seed)
    override fun observeNotes(): Flow<List<Note>> = notes
    override suspend fun get(id: RecordId): Note? = notes.value.firstOrNull { it.id == id }
    override suspend fun save(note: Note, expectedRevision: Long): WriteResult<Note> {
        failures.next()?.let { return WriteResult.Failed(it) }
        val valid = RecordValidators.note(note)
        if (valid is ValidationResult.Invalid) return WriteResult.Rejected(valid.issues)
        val existing = get(note.id)
        if (existing != null && existing.revision != expectedRevision) return WriteResult.Conflict(existing)
        if (existing == null && expectedRevision != 0L) return WriteResult.Missing
        val saved = (valid as ValidationResult.Valid).value.copy(revision = expectedRevision + 1, updatedAtEpochMillis = clock.nowEpochMillis())
        notes.value = notes.value.filterNot { it.id == note.id } + saved
        return WriteResult.Saved(saved)
    }
    override suspend fun delete(id: RecordId, expectedRevision: Long): WriteResult<Unit> {
        failures.next()?.let { return WriteResult.Failed(it) }
        val existing = get(id) ?: return WriteResult.Missing
        if (existing.revision != expectedRevision) return WriteResult.Rejected(listOf(ValidationIssue("revision", "STALE_REVISION", "Record changed; review the latest version")))
        notes.value = notes.value.filterNot { it.id == id }
        return WriteResult.Saved(Unit)
    }
}

enum class DemoRunScript { SUCCESS, DISCONNECTED, DENIED, EXPIRED_APPROVAL, FAILURE }
class DemoAiGateway(private val clock: Clock, val script: DemoRunScript = DemoRunScript.SUCCESS) : AiGateway {
    var submissionCount: Int = 0
        private set
    private val stored = mutableMapOf<RequestId, RunRecord>()
    override suspend fun probe(profile: ConnectionProfile): Outcome<CapabilitySnapshot> = Outcome.Success(CapabilitySnapshot(profile.id, clock.nowEpochMillis(), mapOf(Capability.TEXT to CapabilityFlag(true, CapabilityEvidence.VERIFIED), Capability.STREAMING to CapabilityFlag(true, CapabilityEvidence.VERIFIED))))
    override suspend fun submit(turn: SubmitTurn, pending: RunRecord): Outcome<RunRecord> {
        stored[turn.requestId]?.let { return Outcome.Success(it) }
        submissionCount++
        val accepted = pending.copy(state = RunState.ACCEPTED, remoteRunId = RunId("demo-${turn.requestId.value}"), submissionAttempted = true)
        stored[turn.requestId] = accepted
        return Outcome.Success(accepted)
    }
    override fun observe(run: RunRecord): Flow<RunEvent> = flow {
        fun context(sequence: Long) = EventContext(run.requestId, run.originConnectionId, runId = run.remoteRunId, eventId = "demo-event-$sequence", sequence = sequence, observedAtEpochMillis = clock.nowEpochMillis())
        val events: List<RunEvent> = when (script) {
            DemoRunScript.SUCCESS -> listOf(RunEvent.TextDelta(context(1), "DEMO · A deterministic response. "), RunEvent.Completed(context(2), "DEMO · A deterministic response. No provider was contacted."))
            DemoRunScript.DISCONNECTED -> listOf(RunEvent.TextDelta(context(1), "DEMO · Partial response"), RunEvent.Disconnected(context(2)))
            DemoRunScript.DENIED -> listOf(RunEvent.Failed(context(1), AppError("demo", "run", "DENIED", "Demo request was denied")))
            DemoRunScript.EXPIRED_APPROVAL -> listOf(RunEvent.ApprovalRequired(context(1), ApprovalRequest(ActionId("demo-approval"), run.requestId, run.originConnectionId, "Read selected note", "Demonstrate expiry", "Demo only", "Example note", clock.nowEpochMillis() - 1, "demo-digest")))
            DemoRunScript.FAILURE -> listOf(RunEvent.Failed(context(1), AppError("demo", "run", "UNAVAILABLE", "The demo adapter is unavailable")))
        }
        var current = run
        for (event in events) { current = RunReducer.apply(current, event); stored[run.requestId] = current; emit(event) }
    }
    override suspend fun reconcile(run: RunRecord): Outcome<RunRecord> = Outcome.Success(stored[run.requestId] ?: run.copy(state = RunState.UNKNOWN_OUTCOME, needsReconciliation = true))
    override suspend fun requestStop(run: RunRecord): Outcome<Unit> {
        stored[run.requestId] = run.copy(state = RunState.STOPPED)
        return Outcome.Success(Unit)
    }
    override suspend fun resolveApproval(run: RunRecord, decision: ApprovalDecision): Outcome<Unit> {
        val approval = run.approval ?: return Outcome.Unsupported("No current approval")
        return if (ApprovalValidator.canResolve(approval, decision, clock.nowEpochMillis())) Outcome.Success(Unit)
        else Outcome.Failure(AppError("demo", "approval", "EXPIRED_OR_CHANGED", "This approval is no longer available"))
    }
}

/** Explicit opt-in only. Release composition must never silently instantiate this class. */
class DemoEnvironment {
    val label: String = "DEMO"
    val storageNamespace: String = "pocketbotwin_demo_v1"
    val clock = FakeClock()
    val ids = DeterministicIds()
    val assistant = AssistantProfile()
    val preferences = Preferences()
    val notes = FakeNoteRepository(clock, listOf(Note(RecordId("demo-note-1"), "Welcome to your workspace", "A local-first place for ideas, plans and small wins.", pinned = true, revision = 1)))
    val gateway = DemoAiGateway(clock)
}
