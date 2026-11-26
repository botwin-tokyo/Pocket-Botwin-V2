package com.pocketbotwin.runtime.phonebroker

import com.pocketbotwin.core.contracts.Clock
import com.pocketbotwin.core.contracts.PhoneCapabilityBroker
import com.pocketbotwin.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Obtain this only from authenticated adapter/session state, never from model-generated fields. */
data class PhoneTrustContext(
    val principal: RemotePrincipal,
    val connectionId: ConnectionId,
    val destination: EndpointIdentity,
)

/** Implement only operations actually available. Background sensors are never invoked by this broker. */
interface PhoneActionExecutor {
    val operation: PhoneOperation
    val allowedFields: Set<String>
    suspend fun preview(proposal: ToolProposal): Outcome<PhoneActionPreview>
    /** Must enforce resource revision and scope again at the owning store. Never interpret content as code. */
    suspend fun execute(proposal: ToolProposal, approvedPreview: PhoneActionPreview): Outcome<List<RecordRef>>
}

class ScopedPhoneBroker(
    private val trust: () -> PhoneTrustContext?,
    private val ledger: PhoneActionLedger,
    executors: List<PhoneActionExecutor>,
    private val clock: Clock,
    private val isForeground: () -> Boolean,
    private val executionTimeoutMillis: Long = 30_000,
) : PhoneCapabilityBroker {
    private val handlers = executors.associateBy { it.operation }
    private val mutex = Mutex()
    private val active = ConcurrentHashMap<ActionId, Job>()
    init { require(handlers.size == executors.size); require(executionTimeoutMillis in 1..120_000) }
    override fun capabilities(): Set<PhoneOperation> = handlers.keys.filterTo(mutableSetOf()) { it in supportedOperations }

    override suspend fun propose(proposal: ToolProposal): Outcome<ApprovalRequest> = safely("propose") {
        mutex.withLock {
            validate(proposal)?.let { return@withLock it }
            val handler = handlers.getValue(proposal.operation)
            val preview = when (val result = handler.preview(proposal)) {
                is Outcome.Success -> result.value
                is Outcome.Failure -> return@withLock result
                is Outcome.Unsupported -> return@withLock result
            }
            validatePreview(proposal, preview)?.let { return@withLock it }
            val existing = ledger.get(proposal.actionId)
            if (existing != null) {
                if (existing.proposal != proposal || existing.preview != preview) return@withLock fail("ACTION_CHANGED", "This action changed. Request a new review.")
                if (existing.state != PhoneLedgerState.PENDING) return@withLock fail("ALREADY_RESOLVED", "This action was already handled. Check its saved receipt.")
            } else if (!ledger.insert(PhoneLedgerEntry(proposal, preview, clock.nowEpochMillis()))) {
                return@withLock fail("CONCURRENT_REVIEW", "This action is already being reviewed.")
            }
            Outcome.Success(approval(proposal, preview))
        }
    }

    override suspend fun resolve(proposal: ToolProposal, decision: ApprovalDecision): Outcome<ActionReceipt> = safely("resolve") {
        val executingJob = currentCoroutineContext()[Job]
            ?: return@safely fail("CANCELLABLE_CONTEXT_REQUIRED", "This action requires a cancellable foreground workflow.")
        val claimed: PhoneLedgerEntry = mutex.withLock {
            val entry = ledger.get(proposal.actionId) ?: return@safely fail("NO_REVIEW", "Open and review this action before approving it.")
            if (entry.proposal != proposal || decision.actionId != proposal.actionId || decision.immutableDigest != proposal.immutableDigest)
                return@safely fail("ACTION_CHANGED", "The displayed action no longer matches this approval.")
            entry.receipt?.let { return@safely Outcome.Success(it) }
            if (entry.state == PhoneLedgerState.STARTED && active.containsKey(proposal.actionId))
                return@safely fail("IN_PROGRESS", "This approved action is already running. Check its receipt shortly.")
            if (entry.state == PhoneLedgerState.STARTED) return@safely Outcome.Success(finish(entry, ActionStatus.UNKNOWN_OUTCOME,
                error("RECONCILE_REQUIRED", "Execution was interrupted. Check the record before requesting another action.")))
            if (clock.nowEpochMillis() >= proposal.expiresAtEpochMillis)
                return@safely Outcome.Success(finish(entry, ActionStatus.EXPIRED))
            if (!ApprovalValidator.canResolve(approval(proposal, entry.preview), decision, clock.nowEpochMillis()) || decision.decidedAtEpochMillis < entry.createdAtEpochMillis)
                return@safely fail("INVALID_APPROVAL", "Approval does not match the reviewed action or its time window.")
            validate(proposal)?.let { return@safely it }
            if (decision.choice == ApprovalChoice.DENY) return@safely Outcome.Success(finish(entry, ActionStatus.DENIED))
            if (!isForeground()) return@safely fail("OPEN_APP_REQUIRED", "Open Pocket Botwin to approve and perform this action.")
            val current = when (val result = handlers.getValue(proposal.operation).preview(proposal)) {
                is Outcome.Success -> result.value
                is Outcome.Failure -> return@safely result
                is Outcome.Unsupported -> return@safely result
            }
            if (current != entry.preview || current.hasConflict)
                return@safely fail("REVISION_CONFLICT", "The record changed after review. Review a fresh proposal before continuing.")
            validatePreview(proposal, current)?.let { return@safely it }
            val started = entry.copy(state = PhoneLedgerState.STARTED)
            if (!ledger.replace(entry, started)) return@safely fail("ALREADY_RESOLVED", "Another handler already claimed this action.")
            // Register while the claim lock is still held: cancel/receipt cannot observe an orphan STARTED claim.
            active[proposal.actionId] = executingJob
            started
        }
        try {
            currentCoroutineContext().ensureActive()
            mutex.withLock {
                val latest = ledger.get(proposal.actionId)
                    ?: return@safely fail("LEDGER_UNAVAILABLE", "Could not read the claimed action. Do not repeat this action.")
                latest.receipt?.let { return@safely Outcome.Success(it) }
                if (latest != claimed) return@safely fail("ACTION_CHANGED", "This action changed before execution. Review its saved receipt.")
                validate(proposal)?.let { invalid ->
                    return@safely Outcome.Success(finish(latest, ActionStatus.FAILED, invalid.error))
                }
                if (!isForeground()) return@safely Outcome.Success(finish(latest, ActionStatus.FAILED,
                    error("OPEN_APP_REQUIRED", "The app left the foreground before execution. Nothing was performed.")))
            }
            currentCoroutineContext().ensureActive()
            val result = withTimeout(executionTimeoutMillis) {
                handlers.getValue(proposal.operation).execute(proposal, claimed.preview)
            }
            mutex.withLock {
                val latest = ledger.get(proposal.actionId) ?: return@withLock fail("LEDGER_UNAVAILABLE", "Could not read the action receipt. Do not repeat this action.")
                latest.receipt?.let { return@withLock Outcome.Success(it) }
                when (result) {
                    is Outcome.Success -> if (result.value.all { it in proposal.scope.records })
                        Outcome.Success(finish(latest, ActionStatus.COMPLETED, outputs = result.value))
                    else Outcome.Success(finish(latest, ActionStatus.UNKNOWN_OUTCOME, error("OUTPUT_SCOPE_MISMATCH", "The handler returned an unexpected record. Check the action before retrying.")))
                    is Outcome.Failure -> Outcome.Success(finish(latest, ActionStatus.FAILED, result.error))
                    is Outcome.Unsupported -> Outcome.Success(finish(latest, ActionStatus.FAILED, error("UNSUPPORTED", result.reason)))
                }
            }
        } catch (_: TimeoutCancellationException) {
            mutex.withLock {
                val latest = ledger.get(proposal.actionId) ?: return@withLock fail("LEDGER_UNAVAILABLE", "Could not read the action receipt. Do not repeat this action.")
                Outcome.Success(latest.receipt ?: finish(latest, ActionStatus.UNKNOWN_OUTCOME,
                    error("TIMED_OUT", "The action timed out. Check the affected record before trying again.")))
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { mutex.withLock {
                ledger.get(proposal.actionId)?.takeIf { it.receipt == null }?.let {
                    finish(it, ActionStatus.UNKNOWN_OUTCOME, error("INTERRUPTED", "Execution was interrupted. Check the record before trying again."))
                }
            } }
            throw cancelled
        } catch (_: Exception) {
            mutex.withLock {
                val latest = ledger.get(proposal.actionId) ?: return@withLock fail("LEDGER_UNAVAILABLE", "Could not read the action receipt. Do not repeat this action.")
                Outcome.Success(latest.receipt ?: finish(latest, ActionStatus.UNKNOWN_OUTCOME,
                    error("EXECUTION_INTERRUPTED", "The result is uncertain. Check the record before trying again.")))
            }
        } finally { active.remove(proposal.actionId) }
    }

    override suspend fun receipt(actionId: ActionId): ActionReceipt? = mutex.withLock {
        val entry = ledger.get(actionId) ?: return@withLock null
        entry.receipt ?: if (entry.state == PhoneLedgerState.STARTED && !active.containsKey(actionId))
            finish(entry, ActionStatus.UNKNOWN_OUTCOME, error("RECONCILE_REQUIRED", "Execution was interrupted. Check the affected record.")) else null
    }

    override suspend fun cancel(actionId: ActionId): Outcome<ActionReceipt> = safely("cancel") {
        mutex.withLock {
            val entry = ledger.get(actionId) ?: return@withLock fail("NO_REVIEW", "No pending action was found.")
            entry.receipt?.let { return@withLock Outcome.Success(it) }
            val running = entry.state == PhoneLedgerState.STARTED
            val receipt = finish(entry, if (running) ActionStatus.UNKNOWN_OUTCOME else ActionStatus.CANCELLED,
                if (running) error("CANCEL_REQUESTED", "Cancellation was requested after execution began. Check the record before retrying.") else null)
            active[actionId]?.cancel()
            Outcome.Success(receipt)
        }
    }

    private fun validate(proposal: ToolProposal): Outcome.Failure? {
        val context = trust() ?: return fail("UNAUTHENTICATED", "An authenticated connection is required.")
        if (!ApprovalValidator.validateProposal(proposal, context.principal, context.connectionId, context.destination, clock.nowEpochMillis()))
            return fail("INVALID_REQUEST", "This request has invalid identity, scope, destination, or expiry.")
        val canonicalDestination = EndpointPolicy.validate(proposal.destination.origin + proposal.destination.pathScope, proposal.destination.remoteProfile).valueOrNull()
        if (canonicalDestination != proposal.destination) return fail("INVALID_DESTINATION", "This action requires a canonical verified HTTPS destination.")
        val handler = handlers[proposal.operation] ?: return fail("UNSUPPORTED", "This phone operation is not available. Text chat is still usable.")
        if (proposal.scope.fields.isEmpty() || !handler.allowedFields.containsAll(proposal.scope.fields) ||
            proposal.scope.records.isEmpty() || proposal.scope.records.distinct().size != proposal.scope.records.size ||
            proposal.scope.records.any { it.kind == RecordKind.UNKNOWN } || proposal.purpose.length > 2_000 ||
            proposal.principal.remoteProfile.isBlank() || proposal.principal.remoteSessionId.isBlank() ||
            proposal.principal.remoteProfile.length > 200 || proposal.principal.remoteSessionId.length > 200 ||
            proposal.expiresAtEpochMillis - clock.nowEpochMillis() > 15 * 60_000)
            return fail("INVALID_SCOPE", "Only explicitly selected records and supported fields can be used.")
        // Sensor and notification operations need their own verified visible workflow; no generic implementation.
        if (proposal.operation !in supportedOperations)
            return fail("UNSUPPORTED", "Use the visible, user-started capture workflow for this capability.")
        return null
    }
    private fun validatePreview(proposal: ToolProposal, preview: PhoneActionPreview): Outcome.Failure? {
        if (preview.resourceLabel.isBlank() || preview.resourceLabel.length > 500 || preview.changes.size > 100 ||
            preview.changes.map { it.field }.distinct().size != preview.changes.size ||
            preview.changes.any { it.field !in proposal.scope.fields } || preview.expectedRevision != proposal.expectedRevision ||
            preview.hasConflict) return fail("INVALID_PREVIEW", "The exact field scope or record revision could not be verified.")
        if (reviewText(preview).length > MAX_REVIEW_CHARACTERS)
            return fail("PREVIEW_TOO_LARGE", "The complete exact review is too large to display. Select fewer fields or a smaller change; nothing was approved.")
        val bytes = preview.selectedContent.toByteArray().size.toLong() + preview.changes.sumOf { (it.before.orEmpty() + it.after.orEmpty()).toByteArray().size.toLong() }
        if (bytes > proposal.scope.maxBytes || bytes > 1_000_000) return fail("SCOPE_TOO_LARGE", "The selected data exceeds this action's size limit.")
        if (PhoneRequestDigest.compute(proposal, preview) != proposal.immutableDigest)
            return fail("DIGEST_MISMATCH", "The request does not match the exact content being reviewed.")
        return null
    }
    private fun approval(proposal: ToolProposal, preview: PhoneActionPreview) = ApprovalRequest(
        proposal.actionId, proposal.requestId, proposal.connectionId, proposal.operation.name,
        proposal.purpose, proposal.destination.origin + proposal.destination.pathScope,
        preview.resourceLabel, proposal.expiresAtEpochMillis, proposal.immutableDigest, proposal.scope.fields.sorted(),
        previewText = reviewText(preview),
    )
    private fun reviewText(preview: PhoneActionPreview): String = reviewJson.encodeToString(preview)
    private suspend fun finish(entry: PhoneLedgerEntry, status: ActionStatus, failure: AppError? = null, outputs: List<RecordRef> = emptyList()): ActionReceipt {
        val receipt = ActionReceipt(entry.proposal.actionId, status, clock.nowEpochMillis(), entry.proposal.immutableDigest, outputs, failure)
        check(ledger.replace(entry, entry.copy(state = PhoneLedgerState.FINISHED, receipt = receipt))) { "Receipt changed concurrently" }
        return receipt
    }
    private suspend fun <T> safely(operation: String, block: suspend () -> Outcome<T>): Outcome<T> = try { block() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { Outcome.Failure(error("LOCAL_STORAGE_FAILED", "The action could not safely access its receipt. No automatic retry will run.", operation)) }
    private fun fail(code: String, message: String) = Outcome.Failure(error(code, message))
    private companion object {
        const val MAX_REVIEW_CHARACTERS = 32_000
        val reviewJson = Json { prettyPrint = true; encodeDefaults = true }
        val supportedOperations = setOf(PhoneOperation.READ_SELECTED_RECORDS, PhoneOperation.CREATE_RECORD, PhoneOperation.UPDATE_RECORD, PhoneOperation.DELETE_RECORD) }
    private fun error(code: String, message: String, operation: String = "phone_action") = AppError("phonebroker", operation, code, message)
}
