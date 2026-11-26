package com.pocketbotwin.runtime.phonebroker

import com.pocketbotwin.core.contracts.NoteRepository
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
import java.util.concurrent.ConcurrentHashMap

/** A typed local proposal, not parsed from model prose. Before and after are immutable exact snapshots. */
@Serializable data class NoteMutationPlan(
    val actionId: ActionId,
    val operation: PhoneOperation,
    val recordId: RecordId,
    val before: Note? = null,
    val after: Note? = null,
)
interface NoteMutationPlanStore {
    suspend fun get(actionId: ActionId): NoteMutationPlan?
    /** Same ID + changed plan must return false; a plan cannot be edited after staging. */
    suspend fun stage(plan: NoteMutationPlan): Boolean
}

class FileNoteMutationPlanStore(private val directory: File) : NoteMutationPlanStore {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    private val lock = locks.getOrPut(directory.canonicalPath) { Any() }
    override suspend fun get(actionId: ActionId): NoteMutationPlan? = withContext(Dispatchers.IO) { synchronized(lock) { read(actionId) } }
    override suspend fun stage(plan: NoteMutationPlan): Boolean = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val existing = read(plan.actionId)
            if (existing != null) existing == plan
            else {
                check(directory.isDirectory || directory.mkdirs())
                val bytes = json.encodeToString(plan).toByteArray(Charsets.UTF_8)
                require(bytes.size <= 2_000_000)
                val temp = File.createTempFile("note-plan-", ".pending", directory)
                try {
                    FileOutputStream(temp).use { it.write(bytes); it.fd.sync() }
                    Files.move(temp.toPath(), file(plan.actionId).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally { temp.delete() }
                true
            }
        }
    }
    private fun file(id: ActionId) = File(directory, "${sha256(id.value)}.json")
    private fun read(id: ActionId): NoteMutationPlan? {
        val file = file(id)
        if (!file.exists()) return null
        require(file.length() <= 2_000_000)
        return json.decodeFromString<NoteMutationPlan>(file.readText()).also { require(it.actionId == id) }
    }
    private companion object { val locks = ConcurrentHashMap<String, Any>() }
}

/** Compose one handler per supported operation; uses the same validated/revisioned port as Notes UI. */
class NoteMutationExecutor(
    override val operation: PhoneOperation,
    private val notes: NoteRepository,
    private val plans: NoteMutationPlanStore,
) : PhoneActionExecutor {
    override val allowedFields = setOf("title", "body", "pinned", "archived", "provenance", "revisionHistory")
    init { require(operation in setOf(PhoneOperation.CREATE_RECORD, PhoneOperation.UPDATE_RECORD, PhoneOperation.DELETE_RECORD)) }

    override suspend fun preview(proposal: ToolProposal): Outcome<PhoneActionPreview> {
        val plan = plans.get(proposal.actionId) ?: return fail("MISSING_PLAN", "The exact proposed note change is unavailable.")
        if (!valid(plan) || proposal.operation != operation || plan.operation != operation ||
            proposal.scope.records != listOf(RecordRef(RecordKind.NOTE, plan.recordId)) ||
            proposal.expectedRevision != (plan.before?.revision ?: 0)) return fail("INVALID_PLAN", "The note proposal does not match this action's scope.")
        val current = notes.get(plan.recordId)
        if (operation == PhoneOperation.CREATE_RECORD && current != null)
            return fail("REVISION_CONFLICT", "That note already exists. Review it before creating another note.")
        if (operation != PhoneOperation.CREATE_RECORD && current == null)
            return fail("RECORD_MISSING", "The selected note is no longer available.")
        if (plan.before != null && current != null && current.revision == plan.before.revision && current != plan.before)
            return fail("REVISION_CONFLICT", "The current note no longer matches the exact reviewed snapshot.")
        val preview = previewFor(plan, current?.revision ?: 0)
        if (proposal.scope.fields != preview.changes.map { it.field }.toSet())
            return fail("INVALID_SCOPE", "The selected fields do not match the exact note change.")
        return Outcome.Success(preview)
    }

    override suspend fun execute(proposal: ToolProposal, approvedPreview: PhoneActionPreview): Outcome<List<RecordRef>> {
        val currentPreview = when (val preview = preview(proposal)) {
            is Outcome.Success -> preview.value
            is Outcome.Failure -> return preview
            is Outcome.Unsupported -> return preview
        }
        if (currentPreview != approvedPreview || currentPreview.hasConflict)
            return fail("REVISION_CONFLICT", "The note changed after approval. Nothing was overwritten.")
        val plan = plans.get(proposal.actionId) ?: return fail("MISSING_PLAN", "The reviewed note proposal is unavailable.")
        val result = if (operation == PhoneOperation.DELETE_RECORD) notes.delete(plan.recordId, plan.before!!.revision)
        else notes.save(plan.after!!, plan.before?.revision ?: 0)
        return when (result) {
            is WriteResult.Saved -> Outcome.Success(listOf(RecordRef(RecordKind.NOTE, plan.recordId)))
            is WriteResult.Conflict -> fail("REVISION_CONFLICT", "The note changed after review. Nothing was overwritten.")
            is WriteResult.Rejected -> fail("VALIDATION_FAILED", result.issues.joinToString(" ") { it.message })
            is WriteResult.Failed -> Outcome.Failure(result.error)
            WriteResult.Missing -> fail("RECORD_MISSING", "The selected note is no longer available.")
        }
    }

    companion object {
        /** App stages the returned typed plan first, then binds ToolProposal with PhoneRequestDigest. */
        fun previewFor(plan: NoteMutationPlan, currentRevision: Long = plan.before?.revision ?: 0): PhoneActionPreview {
            require(valid(plan))
            val before = plan.before
            val after = plan.after
            val changes = buildList {
                fun addIfChanged(field: String, previous: String?, next: String?) {
                    if (previous != next || before == null || after == null) add(PhoneFieldChange(field, previous, next))
                }
                addIfChanged("title", before?.title, after?.title)
                addIfChanged("body", before?.body, after?.body)
                addIfChanged("pinned", before?.pinned?.toString(), after?.pinned?.toString())
                addIfChanged("archived", before?.archived?.toString(), after?.archived?.toString())
                addIfChanged("provenance", before?.provenance?.joinToString("\n") { "${it.source} · ${it.sourceId.orEmpty()} · ${it.capturedAtEpochMillis ?: ""}" },
                    after?.provenance?.joinToString("\n") { "${it.source} · ${it.sourceId.orEmpty()} · ${it.capturedAtEpochMillis ?: ""}" })
                if (after == null) add(PhoneFieldChange("revisionHistory", "Local note history", "Deleted with this note"))
            }
            return PhoneActionPreview(after?.title ?: before!!.title, changes, before?.revision ?: 0, currentRevision)
        }
        private fun valid(plan: NoteMutationPlan): Boolean {
            if (plan.before?.id?.let { it != plan.recordId } == true || plan.after?.id?.let { it != plan.recordId } == true) return false
            return when (plan.operation) {
                PhoneOperation.CREATE_RECORD -> plan.before == null && plan.after != null && plan.after.revision == 0L && plan.after.conflictOf == null
                PhoneOperation.UPDATE_RECORD -> plan.before != null && plan.after != null && plan.before.revision > 0 &&
                    plan.before.revision == plan.after.revision && plan.before.createdAtEpochMillis == plan.after.createdAtEpochMillis &&
                    plan.before.updatedAtEpochMillis == plan.after.updatedAtEpochMillis && plan.before.conflictOf == plan.after.conflictOf
                PhoneOperation.DELETE_RECORD -> plan.before != null && plan.before.revision > 0 && plan.after == null
                else -> false
            }
        }
        private fun fail(code: String, message: String) = Outcome.Failure(AppError("phonebroker", "note_mutation", code, message))
    }
}
