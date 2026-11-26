package com.pocketbotwin.runtime.phonebroker

import com.pocketbotwin.core.contracts.Clock
import com.pocketbotwin.core.contracts.PhoneCapabilityBroker
import com.pocketbotwin.core.model.*
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Trust comes from the configured authenticated HTTPS adapter, never a JSON body's principal. */
data class AuthenticatedPhoneBridgeSession(val deviceId: DeviceId, val trust: PhoneTrustContext, val validUntilEpochMillis: Long)
@Serializable data class PhoneBridgeRequest(
    val schemaVersion: Int = 1,
    val deviceId: DeviceId,
    val requestDigest: String,
    val proposal: ToolProposal,
)
@Serializable data class PhoneBridgeResult(
    val schemaVersion: Int = 1,
    val deviceId: DeviceId,
    val requestDigest: String,
    val receipt: ActionReceipt,
    /** Only the exact locally approved READ_SELECTED_RECORDS preview, never arbitrary executor output. */
    val selectedOutput: String? = null,
)
@Serializable data class PhoneBridgeEntry(
    val request: PhoneBridgeRequest,
    val boundProposal: ToolProposal,
    val approval: ApprovalRequest? = null,
    val result: PhoneBridgeResult? = null,
)
data class PhoneBridgeState(val approval: ApprovalRequest? = null, val result: PhoneBridgeResult? = null)

interface PhoneBridgeStore {
    suspend fun get(id: ActionId): PhoneBridgeEntry?
    suspend fun insert(entry: PhoneBridgeEntry): Boolean
    suspend fun replace(expected: PhoneBridgeEntry, updated: PhoneBridgeEntry): Boolean
}
class FilePhoneBridgeStore(private val directory: File) : PhoneBridgeStore {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    private val lock = locks.getOrPut(directory.canonicalPath) { Any() }
    override suspend fun get(id: ActionId) = withContext(Dispatchers.IO) { synchronized(lock) { read(id) } }
    override suspend fun insert(entry: PhoneBridgeEntry) = withContext(Dispatchers.IO) {
        synchronized(lock) { if (read(entry.request.proposal.actionId) != null) false else { write(entry); true } }
    }
    override suspend fun replace(expected: PhoneBridgeEntry, updated: PhoneBridgeEntry) = withContext(Dispatchers.IO) {
        require(expected.request == updated.request && expected.boundProposal == updated.boundProposal)
        synchronized(lock) { if (read(expected.request.proposal.actionId) != expected) false else { write(updated); true } }
    }
    private fun file(id: ActionId) = File(directory, "${sha256(id.value)}.json")
    private fun read(id: ActionId): PhoneBridgeEntry? {
        val file = file(id); if (!file.exists()) return null
        require(file.length() <= 2_000_000)
        return json.decodeFromString<PhoneBridgeEntry>(file.readText()).also { require(it.request.proposal.actionId == id); validate(it) }
    }
    private fun validate(entry: PhoneBridgeEntry) {
        require(entry.request.proposal.copy(immutableDigest = entry.boundProposal.immutableDigest) == entry.boundProposal)
        entry.approval?.let { require(it.actionId == entry.boundProposal.actionId && it.immutableDigest == entry.boundProposal.immutableDigest) }
        entry.result?.let { require(it.requestDigest == entry.request.requestDigest && it.deviceId == entry.request.deviceId && it.receipt.actionId == entry.boundProposal.actionId && it.receipt.immutableDigest == entry.boundProposal.immutableDigest) }
    }
    private fun write(entry: PhoneBridgeEntry) {
        validate(entry)
        check(directory.isDirectory || directory.mkdirs())
        val bytes = json.encodeToString(entry).toByteArray(Charsets.UTF_8); require(bytes.size <= 2_000_000)
        val temp = File.createTempFile("phone-request-", ".pending", directory)
        try { FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }; Files.move(temp.toPath(), file(entry.request.proposal.actionId).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
        finally { temp.delete() }
    }
    private companion object { val locks = ConcurrentHashMap<String, Any>() }
}

/** Local preparation may only bind the preview digest, never widen any remote request scope. */
fun interface PhoneBridgePreparer { suspend fun prepare(proposal: ToolProposal): Outcome<ToolProposal> }
class RegisteredPhoneBridgePreparer(executors: List<PhoneActionExecutor>) : PhoneBridgePreparer {
    private val handlers = executors.associateBy { it.operation }
    init { require(handlers.size == executors.size) }
    override suspend fun prepare(proposal: ToolProposal): Outcome<ToolProposal> {
        val handler = handlers[proposal.operation] ?: return Outcome.Unsupported("This explicitly selected phone operation is not installed")
        return when (val preview = handler.preview(proposal)) {
            is Outcome.Success -> Outcome.Success(PhoneRequestDigest.bind(proposal, preview.value))
            is Outcome.Failure -> preview
            is Outcome.Unsupported -> preview
        }
    }
}

/** Versioned Pocket companion workflow. Receiving/replaying requests never executes an action. */
class PhoneBridgeCoordinator(
    private val session: () -> AuthenticatedPhoneBridgeSession?,
    private val store: PhoneBridgeStore,
    private val actionLedger: PhoneActionLedger,
    private val broker: PhoneCapabilityBroker,
    private val preparer: PhoneBridgePreparer,
    private val clock: Clock,
) {
    private val mutex = Mutex()
    suspend fun receive(request: PhoneBridgeRequest): Outcome<PhoneBridgeState> = safely {
        mutex.withLock {
            validate(request)?.let { return@withLock it }
            val existing = store.get(request.proposal.actionId)
            if (existing != null) {
                if (existing.request != request) return@withLock failure("REQUEST_CHANGED", "This operation ID was already bound to another request")
                existing.result?.let { return@withLock Outcome.Success(PhoneBridgeState(result = it)) }
                broker.receipt(request.proposal.actionId)?.let { return@withLock persistResult(existing, it) }
                return@withLock pending(existing)
            }
            if (request.proposal.expiresAtEpochMillis <= clock.nowEpochMillis()) return@withLock failure("EXPIRED", "This phone request has expired")
            val bound = when (val prepared = preparer.prepare(request.proposal)) {
                is Outcome.Success -> prepared.value
                is Outcome.Failure -> return@withLock prepared
                is Outcome.Unsupported -> return@withLock prepared
            }
            if (bound.immutableDigest.isBlank() || bound.copy(immutableDigest = request.proposal.immutableDigest) != request.proposal)
                return@withLock failure("SCOPE_CHANGED", "Local preparation did not preserve the exact request scope")
            val entry = PhoneBridgeEntry(request, bound)
            if (!store.insert(entry)) return@withLock failure("REQUEST_CHANGED", "This request is already being reviewed")
            pending(entry)
        }
    }
    private suspend fun pending(entry: PhoneBridgeEntry): Outcome<PhoneBridgeState> {
        if (entry.boundProposal.expiresAtEpochMillis <= clock.nowEpochMillis()) {
            val expired = broker.resolve(entry.boundProposal, ApprovalDecision(entry.boundProposal.actionId, ApprovalChoice.DENY, entry.boundProposal.immutableDigest, clock.nowEpochMillis()))
            return if (expired is Outcome.Success) persistResult(entry, expired.value) else failure("EXPIRED", "This phone request has expired")
        }
        val approval = when (val proposed = broker.propose(entry.boundProposal)) {
            is Outcome.Success -> proposed.value
            is Outcome.Failure -> return proposed
            is Outcome.Unsupported -> return proposed
        }
        if (approval.actionId != entry.boundProposal.actionId || approval.immutableDigest != entry.boundProposal.immutableDigest ||
            approval.requestId != entry.boundProposal.requestId || approval.connectionId != entry.boundProposal.connectionId)
            return failure("APPROVAL_CHANGED", "The local review did not match the phone request")
        if (entry.approval != approval && !store.replace(entry, entry.copy(approval = approval))) return failure("LOCAL_STORAGE_FAILED", "The phone review could not be durably saved")
        return Outcome.Success(PhoneBridgeState(approval = approval))
    }
    suspend fun decide(actionId: ActionId, decision: ApprovalDecision): Outcome<PhoneBridgeState> = safely {
        val entry = store.get(actionId) ?: return@safely failure("REQUEST_MISSING", "No reviewed phone request was found")
        validate(entry.request)?.let { return@safely it }
        entry.result?.let { return@safely Outcome.Success(PhoneBridgeState(result = it)) }
        if (entry.approval == null || decision.actionId != actionId || decision.immutableDigest != entry.boundProposal.immutableDigest)
            return@safely failure("APPROVAL_CHANGED", "Open the current exact phone review before deciding")
        // No coordinator lock across execution: cancellation must be able to reach C5 concurrently.
        when (val result = broker.resolve(entry.boundProposal, decision)) {
            is Outcome.Success -> mutex.withLock {
                val current = store.get(actionId) ?: return@withLock failure("LOCAL_STORAGE_FAILED", "The request checkpoint is missing")
                persistResult(current, broker.receipt(actionId) ?: result.value)
            }
            is Outcome.Failure -> result
            is Outcome.Unsupported -> result
        }
    }
    suspend fun cancel(actionId: ActionId, requestDigest: String): Outcome<PhoneBridgeState> = safely {
        val entry = store.get(actionId) ?: return@safely failure("REQUEST_MISSING", "No phone request was found")
        validate(entry.request)?.let { return@safely it }
        if (entry.request.requestDigest != requestDigest) return@safely failure("REQUEST_CHANGED", "Cancellation did not match this exact request")
        entry.result?.let { return@safely Outcome.Success(PhoneBridgeState(result = it)) }
        when (val cancelled = broker.cancel(actionId)) {
            is Outcome.Success -> mutex.withLock { persistResult(store.get(actionId) ?: entry, cancelled.value) }
            is Outcome.Failure -> cancelled
            is Outcome.Unsupported -> cancelled
        }
    }
    suspend fun reconcile(actionId: ActionId): Outcome<PhoneBridgeState> = safely {
        mutex.withLock {
            val entry = store.get(actionId) ?: return@withLock failure("REQUEST_MISSING", "No phone request was found")
            validate(entry.request)?.let { return@withLock it }
            entry.result?.let { return@withLock Outcome.Success(PhoneBridgeState(result = it)) }
            val receipt = broker.receipt(actionId)
            if (receipt != null) persistResult(entry, receipt) else pending(entry)
        }
    }
    private suspend fun persistResult(entry: PhoneBridgeEntry, receipt: ActionReceipt): Outcome<PhoneBridgeState> {
        entry.result?.let { return Outcome.Success(PhoneBridgeState(result = it)) }
        val proposal = entry.boundProposal
        val action = actionLedger.get(proposal.actionId)
        if (receipt.actionId != proposal.actionId || receipt.immutableDigest != proposal.immutableDigest ||
            receipt.outputRefs.any { it !in proposal.scope.records } || action?.proposal != proposal || action.receipt != receipt)
            return failure("RECONCILE_REQUIRED", "A matching durable C5 receipt is required before replying to the companion")
        val selected = if (receipt.status == ActionStatus.COMPLETED && proposal.operation == PhoneOperation.READ_SELECTED_RECORDS) action.preview.selectedContent else null
        if (selected != null && (selected.toByteArray().size > proposal.scope.maxBytes || PhoneRequestDigest.compute(proposal, action.preview) != proposal.immutableDigest))
            return failure("OUTPUT_SCOPE_CHANGED", "The approved selected output no longer matches this receipt")
        val result = PhoneBridgeResult(deviceId = entry.request.deviceId, requestDigest = entry.request.requestDigest, receipt = receipt, selectedOutput = selected)
        if (!store.replace(entry, entry.copy(result = result))) return failure("LOCAL_STORAGE_FAILED", "The reply checkpoint could not be saved")
        return Outcome.Success(PhoneBridgeState(result = result))
    }
    private fun validate(request: PhoneBridgeRequest): Outcome.Failure? {
        val authenticated = session() ?: return failure("UNAUTHENTICATED", "Connect the explicitly configured phone companion first")
        val p = request.proposal; val now = clock.nowEpochMillis()
        if (authenticated.validUntilEpochMillis <= now || request.schemaVersion != 1 || p.schemaVersion != CONTRACT_VERSION ||
            request.deviceId != authenticated.deviceId || p.principal != authenticated.trust.principal ||
            p.connectionId != authenticated.trust.connectionId || p.destination != authenticated.trust.destination)
            return failure("AUTHORITY_MISMATCH", "Phone request identity or destination does not match the authenticated session")
        if (!request.requestDigest.matches(Regex("[0-9a-f]{64}")) || p.immutableDigest.length > 128 ||
            p.scope.maxBytes !in 1..1_000_000 || p.scope.records.isEmpty() || p.scope.records.size > 100 ||
            p.scope.records.distinct().size != p.scope.records.size || p.scope.records.any { it.kind == RecordKind.UNKNOWN } ||
            p.scope.fields.isEmpty() || p.scope.fields.size > 100 || p.scope.fields.any { !it.matches(Regex("[A-Za-z][A-Za-z0-9]{0,63}")) } ||
            p.purpose.isBlank() || p.purpose.length > 2_000 || p.expiresAtEpochMillis - now > 900_000 ||
            EndpointPolicy.validate(p.destination.origin + p.destination.pathScope, p.destination.remoteProfile).valueOrNull() != p.destination)
            return failure("INVALID_SCOPE", "This phone request has invalid or excessive selected scope")
        if (p.operation !in setOf(PhoneOperation.READ_SELECTED_RECORDS, PhoneOperation.CREATE_RECORD, PhoneOperation.UPDATE_RECORD, PhoneOperation.DELETE_RECORD) || p.operation !in broker.capabilities())
            return failure("UNSUPPORTED_OPERATION", "This operation needs its own visible user-started workflow; it will not run from the phone queue")
        return null
    }
    private suspend fun <T> safely(block: suspend () -> Outcome<T>): Outcome<T> = try { block() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { failure("LOCAL_STORAGE_FAILED", "The phone request could not access its durable checkpoint; no automatic retry was performed") }
    private fun failure(code: String, message: String) = Outcome.Failure(AppError("phonebridge", "request", code, message))
}
