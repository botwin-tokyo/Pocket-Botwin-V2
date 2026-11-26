package com.pocketbotwin.adapter.directllm

import com.pocketbotwin.core.contracts.PhoneCapabilityBroker
import com.pocketbotwin.core.model.*
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** An exact action already staged by trusted local UI/domain code, never by model text.
 * The broker previews and validates the immutable proposal again before approval/execution.
 * This v1 tool returns only receipt IDs/status, never record contents or contact information. */
data class DirectToolSelection(val selectionId: String, val proposal: ToolProposal)
fun interface DirectToolSelectionSource { suspend fun selections(turn: SubmitTurn): List<DirectToolSelection> }

/** Injection is explicit. A missing binding leaves ordinary text fully usable. */
data class DirectLocalTools(
    val broker: PhoneCapabilityBroker,
    val receipts: DirectToolReceiptStore,
    val selectionSource: DirectToolSelectionSource,
)

data class DirectTurnLimits(
    val maxRounds: Int = 4,
    val maxToolCalls: Int = 4,
    val timeoutMillis: Long = 120_000,
    val maxToolOutputBytes: Int = 8_192,
    val maxRequestBytes: Int = 64_000,
    val maxEstimatedInputTokens: Int = 32_768,
) {
    init {
        require(maxRounds in 1..8 && maxToolCalls in 1..16)
        require(timeoutMillis in 1..300_000 && maxToolOutputBytes in 256..32_000)
        require(maxRequestBytes in 1_024..200_000 && maxEstimatedInputTokens in 512..100_000)
    }
}

@Serializable data class DirectToolReceipt(
    val key: String,
    val callDigest: String,
    val proposal: ToolProposal,
    val receipt: ActionReceipt? = null,
    val output: String? = null,
)
/** Durable compare/insert and compare/replace; never silently use volatile fallback. */
interface DirectToolReceiptStore {
    suspend fun get(key: String): DirectToolReceipt?
    suspend fun insert(entry: DirectToolReceipt): Boolean
    suspend fun finish(expected: DirectToolReceipt, completed: DirectToolReceipt): Boolean
}

class FileDirectToolReceiptStore(private val directory: File) : DirectToolReceiptStore {
    private val lock = locks.getOrPut(directory.canonicalPath) { Any() }
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    override suspend fun get(key: String) = withContext(Dispatchers.IO) { synchronized(lock) { read(key) } }
    override suspend fun insert(entry: DirectToolReceipt) = withContext(Dispatchers.IO) {
        synchronized(lock) { if (read(entry.key) != null) false else { write(entry); true } }
    }
    override suspend fun finish(expected: DirectToolReceipt, completed: DirectToolReceipt) = withContext(Dispatchers.IO) {
        require(expected.copy(receipt = completed.receipt, output = completed.output) == completed)
        require(expected.receipt == null && completed.receipt != null && completed.output != null)
        synchronized(lock) { if (read(expected.key) != expected) false else { write(completed); true } }
    }
    private fun file(key: String) = File(directory, "${directHash(key)}.json")
    private fun read(key: String): DirectToolReceipt? {
        val file = file(key)
        if (!file.exists()) return null
        require(file.length() <= 200_000)
        return json.decodeFromString<DirectToolReceipt>(file.readText()).also {
            require(it.key == key && (it.receipt == null) == (it.output == null))
            it.receipt?.let { receipt -> require(receipt.actionId == it.proposal.actionId && receipt.immutableDigest == it.proposal.immutableDigest) }
        }
    }
    private fun write(entry: DirectToolReceipt) {
        check(directory.isDirectory || directory.mkdirs())
        val bytes = json.encodeToString(entry).toByteArray(Charsets.UTF_8)
        require(bytes.size <= 200_000)
        val temporary = File.createTempFile("direct-tool-", ".pending", directory)
        try {
            FileOutputStream(temporary).use { it.write(bytes); it.fd.sync() }
            Files.move(temporary.toPath(), file(entry.key).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temporary.delete() }
    }
    private companion object { val locks = ConcurrentHashMap<String, Any>() }
}

internal data class DirectFunctionCall(val id: String, val name: String, val arguments: String) {
    fun json() = buildJsonObject {
        put("id", id); put("type", "function")
        putJsonObject("function") { put("name", name); put("arguments", arguments) }
    }
}
internal class DirectProtocolFailure(val code: String) : Exception(code)
internal fun directRequire(condition: Boolean, code: String = "MALFORMED_RESPONSE") { if (!condition) throw DirectProtocolFailure(code) }
internal fun directHash(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

internal class DirectToolRunner(
    private val binding: DirectLocalTools,
    private val selections: List<DirectToolSelection>,
    private val turn: SubmitTurn,
    private val profile: ConnectionProfile,
    private val limits: DirectTurnLimits,
    private val now: () -> Long,
) {
    init {
        directRequire(selections.size <= 16 && selections.map { it.selectionId }.distinct().size == selections.size, "INVALID_TOOL_SCOPE")
        selections.forEach { selected ->
            val p = selected.proposal
            directRequire(selected.selectionId.matches(Regex("[A-Za-z0-9_-]{1,80}")) && p.schemaVersion == CONTRACT_VERSION &&
                p.requestId == turn.requestId && p.connectionId == profile.id && p.destination == profile.endpointIdentity &&
                p.operation in setOf(PhoneOperation.CREATE_RECORD, PhoneOperation.UPDATE_RECORD, PhoneOperation.DELETE_RECORD) &&
                p.operation in binding.broker.capabilities() && p.scope.records.isNotEmpty() && p.scope.records.size <= 100 &&
                p.scope.records.distinct().size == p.scope.records.size && p.scope.records.none { it.kind == RecordKind.UNKNOWN } &&
                p.scope.fields.isNotEmpty() && p.scope.fields.size <= 100 && p.scope.maxBytes in 1..1_000_000 &&
                p.immutableDigest.isNotBlank() && p.expiresAtEpochMillis > now() && p.expiresAtEpochMillis - now() <= 900_000,
                "INVALID_TOOL_SCOPE")
        }
    }
    fun schema(): JsonArray = buildJsonArray {
        if (selections.isNotEmpty()) add(buildJsonObject {
            put("type", "function")
            putJsonObject("function") {
                put("name", NAME)
                put("description", "Request one exact local record change already selected and staged by the user. A separate local approval is required. Returns a saved receipt, not record contents.")
                put("strict", true)
                putJsonObject("parameters") {
                    put("type", "object"); put("additionalProperties", false)
                    putJsonArray("required") { add("selection_id") }
                    putJsonObject("properties") { putJsonObject("selection_id") {
                        put("type", "string"); putJsonArray("enum") { selections.forEach { add(it.selectionId) } }
                    } }
                }
            }
        })
    }
    suspend fun execute(call: DirectFunctionCall, approval: suspend (ApprovalRequest) -> ApprovalDecision): String {
        directRequire(call.name == NAME && call.id.matches(Regex("[A-Za-z0-9_-]{1,200}")), "INVALID_TOOL_CALL")
        directRequire(call.arguments.matches(Regex("""\s*\{\s*"selection_id"\s*:\s*"[A-Za-z0-9_-]{1,80}"\s*}\s*""")), "INVALID_TOOL_ARGUMENTS")
        val args = try { Json.parseToJsonElement(call.arguments) as? JsonObject } catch (_: IllegalArgumentException) { null }
        directRequire(args != null && args.keys == setOf("selection_id"), "INVALID_TOOL_ARGUMENTS")
        val id = (args!!.getValue("selection_id") as? JsonPrimitive)?.takeIf { it.isString }?.content
        val selected = selections.singleOrNull { it.selectionId == id } ?: throw DirectProtocolFailure("INVALID_TOOL_SCOPE")
        val proposal = selected.proposal
        val key = "${profile.id.value.length}:${profile.id.value}${turn.requestId.value.length}:${turn.requestId.value}${call.id}"
        val digest = directHash("${call.name}:$id:${proposal.immutableDigest}")
        val existing = binding.receipts.get(key)
        if (existing != null) {
            directRequire(existing.callDigest == digest && existing.proposal == proposal, "TOOL_CALL_CHANGED")
            if (existing.receipt != null) return completedOutput(existing)
            val recovered = binding.broker.receipt(proposal.actionId) ?: throw DirectProtocolFailure("TOOL_RECONCILE_REQUIRED")
            return persist(existing, recovered)
        }
        val entry = DirectToolReceipt(key, digest, proposal)
        directRequire(binding.receipts.insert(entry), "TOOL_RECONCILE_REQUIRED")
        // A new model call ID cannot replay an already applied local action.
        binding.broker.receipt(proposal.actionId)?.let { return persist(entry, it) }
        val review = when (val result = binding.broker.propose(proposal)) {
            is Outcome.Success -> result.value
            else -> throw DirectProtocolFailure("TOOL_REJECTED")
        }
        directRequire(review.actionId == proposal.actionId && review.requestId == turn.requestId && review.connectionId == profile.id &&
            review.immutableDigest == proposal.immutableDigest && review.destination == profile.endpointIdentity.origin + profile.endpointIdentity.pathScope &&
            review.expiresAtEpochMillis == proposal.expiresAtEpochMillis && review.schemaVersion == CONTRACT_VERSION &&
            review.operation == proposal.operation.name && review.fields.toSet() == proposal.scope.fields, "INVALID_TOOL_APPROVAL")
        val decision = try { approval(review) } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { binding.broker.cancel(proposal.actionId) }
            throw cancelled
        }
        directRequire(ApprovalValidator.canResolve(review, decision, now()), "INVALID_TOOL_APPROVAL")
        val result = when (val resolved = binding.broker.resolve(proposal, decision)) {
            is Outcome.Success -> resolved.value
            else -> throw DirectProtocolFailure("TOOL_RECONCILE_REQUIRED")
        }
        // Do not transmit a result until C5's durable receipt can be read back.
        directRequire(binding.broker.receipt(proposal.actionId) == result, "TOOL_RECONCILE_REQUIRED")
        return persist(entry, result)
    }
    private suspend fun persist(entry: DirectToolReceipt, receipt: ActionReceipt): String {
        directRequire(receipt.actionId == entry.proposal.actionId && receipt.immutableDigest == entry.proposal.immutableDigest &&
            receipt.outputRefs.all { it in entry.proposal.scope.records }, "TOOL_RECEIPT_MISMATCH")
        val output = receiptOutput(receipt)
        directRequire(output.toByteArray().size <= limits.maxToolOutputBytes, "TOOL_OUTPUT_LIMIT")
        val completed = entry.copy(receipt = receipt, output = output)
        directRequire(binding.receipts.finish(entry, completed), "TOOL_RECONCILE_REQUIRED")
        return completedOutput(completed)
    }
    private fun completedOutput(entry: DirectToolReceipt): String {
        directRequire(entry.receipt!!.status != ActionStatus.UNKNOWN_OUTCOME, "TOOL_RECONCILE_REQUIRED")
        val output = entry.output ?: throw DirectProtocolFailure("TOOL_RECONCILE_REQUIRED")
        directRequire(output.toByteArray().size <= limits.maxToolOutputBytes, "TOOL_OUTPUT_LIMIT")
        directRequire(entry.receipt.actionId == entry.proposal.actionId && entry.receipt.immutableDigest == entry.proposal.immutableDigest &&
            entry.receipt.outputRefs.all { it in entry.proposal.scope.records } && output == receiptOutput(entry.receipt), "TOOL_RECEIPT_MISMATCH")
        return output
    }
    private fun receiptOutput(receipt: ActionReceipt) = buildJsonObject {
        put("action_id", receipt.actionId.value); put("status", receipt.status.name.lowercase())
        putJsonArray("records") { receipt.outputRefs.forEach { ref -> add(buildJsonObject { put("kind", ref.kind.name.lowercase()); put("id", ref.id.value) }) } }
    }.toString()
    companion object { const val NAME = "apply_reviewed_action" }
}
