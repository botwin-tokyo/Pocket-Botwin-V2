package com.pocketbotwin.runtime.sync

import com.pocketbotwin.core.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

@Serializable enum class RecoveryRecordKind { NOTE, EVENT, TASK_LIST, LIST_ITEM, CONTACT, CONVERSATION, MESSAGE, DRAFT, ASSISTANT, PREFERENCES }
data class RecoveryRecordState(val revision: Long?, val tombstoned: Boolean)
/** Must inspect retained deletion identity, not just a filtered live-record query. */
fun interface RecoveryRevisionGuard { suspend fun inspect(kind: RecoveryRecordKind, id: String): RecoveryRecordState }
/** Preferences lack a numeric revision; the owning store must atomically compare the whole value. */
fun interface RecoveryPreferencesWriter { suspend fun save(value: Preferences, expected: Preferences): WriteResult<Preferences> }
@Serializable enum class RecoveryMode { MERGE, REPLACE_MATCHING }
@Serializable data class RecoveryScope(val collections: Set<SyncCollection> = SyncCollection.entries.toSet(), val includeSettings: Boolean = false) {
    init { require(collections.isNotEmpty() || includeSettings) { "Select at least one collection" } }
}
@Serializable enum class RecoveryStepAction { SAVE, COPY_NOTE, KEEP_LOCAL, REVIEW, KEEP_TOMBSTONE }
@Serializable enum class RecoveryStepState { PENDING, APPLIED, SKIPPED, CONFLICT, FAILED }
@Serializable data class RecoveryStep(
    val key: String,
    val kind: RecoveryRecordKind,
    val id: String,
    val sourceRevision: Long?,
    val expectedRevision: Long?,
    val localPayload: String?,
    val incomingPayload: String,
    val writePayload: String = incomingPayload,
    val action: RecoveryStepAction,
    val state: RecoveryStepState = RecoveryStepState.PENDING,
    val detail: String? = null,
) {
    val isConflict: Boolean get() = action == RecoveryStepAction.REVIEW || action == RecoveryStepAction.COPY_NOTE
}
/** Staging and pre-import content remain private on-device; never part of a public diagnostics export. */
@Serializable data class RecoveryOperation(
    val version: Int = 1,
    val id: String,
    val sourceDigest: String,
    val source: RecoveryPackage,
    val before: RecoveryPackage,
    val scope: RecoveryScope,
    val mode: RecoveryMode,
    val steps: List<RecoveryStep>,
    val confirmed: Boolean = false,
) {
    val completedCount get() = steps.count { it.state == RecoveryStepState.APPLIED || it.state == RecoveryStepState.SKIPPED }
    val conflictCount get() = steps.count { it.state == RecoveryStepState.CONFLICT || it.action == RecoveryStepAction.COPY_NOTE }
    val pendingCount get() = steps.count { it.state == RecoveryStepState.PENDING || it.state == RecoveryStepState.FAILED }
    val finished get() = pendingCount == 0
}
interface RecoveryJournal {
    suspend fun read(id: String): RecoveryOperation?
    suspend fun save(operation: RecoveryOperation)
    suspend fun latest(): RecoveryOperation?
}
/** One coordinator/journal instance per app. Atomic per-receipt replace; feature stores remain independent. */
class FileRecoveryJournal(private val directory: File) : RecoveryJournal {
    private fun path(id: String): File {
        require(id.matches(Regex("[a-f0-9]{64}"))) { "Invalid recovery identity" }
        return File(directory, "$id.json")
    }
    override suspend fun read(id: String): RecoveryOperation? = withContext(Dispatchers.IO) {
        path(id).takeIf { it.isFile }?.let { file ->
            require(file.length() <= MAX_JOURNAL_BYTES) { "Recovery journal is too large" }
            RecoveryCodec.json.decodeFromString<RecoveryOperation>(file.readText()).also { require(it.version == 1 && it.id == id) { "Invalid recovery journal" } }
        }
    }
    override suspend fun save(operation: RecoveryOperation) = withContext(Dispatchers.IO) {
        check(directory.isDirectory || directory.mkdirs()) { "Could not create recovery journal" }
        val target = path(operation.id)
        val bytes = RecoveryCodec.json.encodeToString(operation).toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_JOURNAL_BYTES) { "Recovery journal is too large" }
        val temporary = File(directory, "${operation.id}.pending")
        FileOutputStream(temporary).use { stream -> stream.write(bytes); stream.fd.sync() }
        // Do not fall back to a non-atomic move: failure must leave the prior durable receipt intact.
        Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        Unit
    }
    override suspend fun latest(): RecoveryOperation? = withContext(Dispatchers.IO) {
        directory.listFiles()?.filter { it.extension == "json" && it.nameWithoutExtension.matches(Regex("[a-f0-9]{64}")) }
            ?.maxByOrNull { it.lastModified() }?.let { read(it.nameWithoutExtension) }
    }
    companion object { private const val MAX_JOURNAL_BYTES = 80 * 1024 * 1024L }
}
