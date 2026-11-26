package com.pocketbotwin.runtime.phonebroker

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Exact display data from a trusted local handler. Values are inert strings, never instructions. */
@Serializable data class PhoneFieldChange(val field: String, val before: String? = null, val after: String? = null)
@Serializable data class PhoneActionPreview(
    val resourceLabel: String,
    val changes: List<PhoneFieldChange> = emptyList(),
    val expectedRevision: Long? = null,
    val currentRevision: Long? = null,
    val selectedContent: String = "",
) {
    val hasConflict: Boolean get() = expectedRevision != null && expectedRevision != currentRevision
}
@Serializable enum class PhoneLedgerState { PENDING, STARTED, FINISHED }
@Serializable data class PhoneLedgerEntry(
    val proposal: ToolProposal,
    val preview: PhoneActionPreview,
    val createdAtEpochMillis: Long,
    val state: PhoneLedgerState = PhoneLedgerState.PENDING,
    val receipt: ActionReceipt? = null,
)

/** Implementations must persist before returning and compare the complete immutable prior entry. */
interface PhoneActionLedger {
    suspend fun get(id: ActionId): PhoneLedgerEntry?
    suspend fun insert(entry: PhoneLedgerEntry): Boolean
    suspend fun replace(expected: PhoneLedgerEntry, updated: PhoneLedgerEntry): Boolean
}

/** App-private durable ledger. A failed atomic write is a hard failure, never a volatile fallback. */
class FilePhoneActionLedger(private val directory: File) : PhoneActionLedger {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    private val lock = locks.getOrPut(directory.canonicalPath) { Any() }
    override suspend fun get(id: ActionId): PhoneLedgerEntry? = withContext(Dispatchers.IO) {
        synchronized(lock) { read(id) }
    }
    override suspend fun insert(entry: PhoneLedgerEntry): Boolean = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (read(entry.proposal.actionId) != null) false else { write(entry); true }
        }
    }
    override suspend fun replace(expected: PhoneLedgerEntry, updated: PhoneLedgerEntry): Boolean = withContext(Dispatchers.IO) {
        require(expected.proposal == updated.proposal && expected.preview == updated.preview && expected.createdAtEpochMillis == updated.createdAtEpochMillis)
        synchronized(lock) {
            if (read(expected.proposal.actionId) != expected) false else { write(updated); true }
        }
    }
    private fun file(id: ActionId) = File(directory, "${sha256(id.value)}.json")
    private fun read(id: ActionId): PhoneLedgerEntry? {
        val file = file(id)
        if (!file.exists()) return null
        check(file.length() <= 2_000_000) { "Ledger entry exceeds limit" }
        return json.decodeFromString<PhoneLedgerEntry>(file.readText()).also { check(it.proposal.actionId == id); validateEntry(it) }
    }
    private fun write(entry: PhoneLedgerEntry) {
        validateEntry(entry)
        check(directory.isDirectory || directory.mkdirs())
        val bytes = json.encodeToString(entry).toByteArray(Charsets.UTF_8)
        check(bytes.size <= 2_000_000)
        val target = file(entry.proposal.actionId)
        val pending = File.createTempFile("receipt-", ".pending", directory)
        try {
            FileOutputStream(pending).use { it.write(bytes); it.fd.sync() }
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { pending.delete() }
    }
    private fun validateEntry(entry: PhoneLedgerEntry) {
        check((entry.state == PhoneLedgerState.FINISHED) == (entry.receipt != null))
        entry.receipt?.let { check(it.actionId == entry.proposal.actionId && it.immutableDigest == entry.proposal.immutableDigest) }
    }
    private companion object { val locks = ConcurrentHashMap<String, Any>() }
}

/** Binds every request field and the locally generated exact preview. No caller-supplied digest is trusted. */
object PhoneRequestDigest {
    fun compute(proposal: ToolProposal, preview: PhoneActionPreview): String = sha256(buildString {
        fun add(value: Any?) {
            if (value == null) append("-1:") else { val text = value.toString(); append(text.length).append(':').append(text) }
        }
        add(proposal.schemaVersion); add(proposal.actionId.value); add(proposal.requestId.value)
        add(proposal.connectionId.value); add(proposal.principal.nodeId.value); add(proposal.principal.remoteProfile)
        add(proposal.principal.remoteSessionId); add(proposal.operation.name); add(proposal.purpose)
        add(proposal.destination.origin); add(proposal.destination.pathScope); add(proposal.destination.remoteProfile)
        add(proposal.expiresAtEpochMillis); add(proposal.expectedRevision); add(proposal.scope.maxBytes)
        add(proposal.scope.records.size)
        proposal.scope.records.forEach { add(it.kind.name); add(it.id.value) }
        add(proposal.scope.fields.size); proposal.scope.fields.sorted().forEach { add(it) }
        add(preview.resourceLabel); add(preview.expectedRevision); add(preview.currentRevision); add(preview.selectedContent)
        add(preview.changes.size)
        preview.changes.forEach { add(it.field); add(it.before); add(it.after) }
    })
    fun bind(proposal: ToolProposal, preview: PhoneActionPreview) = proposal.copy(immutableDigest = compute(proposal, preview))
}
internal fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
