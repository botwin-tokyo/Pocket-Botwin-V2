package com.pocketbotwin.runtime.phonebroker

import com.pocketbotwin.core.contracts.CalendarRepository
import com.pocketbotwin.core.model.*
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable data class CalendarMutationPlan(val actionId: ActionId, val operation: PhoneOperation, val recordId: RecordId, val before: CalendarEvent? = null, val after: CalendarEvent? = null)
interface CalendarMutationPlanStore {
    suspend fun get(actionId: ActionId): CalendarMutationPlan?
    suspend fun stage(plan: CalendarMutationPlan): Boolean
}
class FileCalendarMutationPlanStore(private val directory: File) : CalendarMutationPlanStore {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }
    private val lock = locks.getOrPut(directory.canonicalPath) { Any() }
    override suspend fun get(actionId: ActionId) = withContext(Dispatchers.IO) { synchronized(lock) { read(actionId) } }
    override suspend fun stage(plan: CalendarMutationPlan) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val old = read(plan.actionId)
            if (old != null) old == plan else {
                check(directory.isDirectory || directory.mkdirs())
                val bytes = json.encodeToString(plan).toByteArray(); require(bytes.size <= 1_000_000)
                val file = File.createTempFile("calendar-plan-", ".pending", directory)
                try { FileOutputStream(file).use { it.write(bytes); it.fd.sync() }; Files.move(file.toPath(), target(plan.actionId).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
                finally { file.delete() }
                true
            }
        }
    }
    private fun target(id: ActionId) = File(directory, "${sha256(id.value)}.json")
    private fun read(id: ActionId): CalendarMutationPlan? {
        val file = target(id); if (!file.exists()) return null
        require(file.length() <= 1_000_000)
        return json.decodeFromString<CalendarMutationPlan>(file.readText()).also { require(it.actionId == id) }
    }
    private companion object { val locks = ConcurrentHashMap<String, Any>() }
}
/** Same revisioned CalendarRepository as UI. Includes schedule/timezone/reminder in exact review. */
class CalendarMutationExecutor(override val operation: PhoneOperation, private val calendar: CalendarRepository, private val plans: CalendarMutationPlanStore) : PhoneActionExecutor {
    override val allowedFields = setOf("title", "schedule", "location", "notes", "reminderMinutesBefore", "archived")
    init { require(operation in setOf(PhoneOperation.CREATE_RECORD, PhoneOperation.UPDATE_RECORD, PhoneOperation.DELETE_RECORD)) }
    override suspend fun preview(proposal: ToolProposal): Outcome<PhoneActionPreview> {
        val plan = plans.get(proposal.actionId) ?: return fail("MISSING_PLAN", "Stage the exact calendar change locally before review")
        if (!valid(plan) || plan.operation != operation || proposal.operation != operation ||
            proposal.scope.records != listOf(RecordRef(RecordKind.CALENDAR_EVENT, plan.recordId)) || proposal.expectedRevision != (plan.before?.revision ?: 0L))
            return fail("INVALID_PLAN", "The calendar plan does not match this selected action")
        val current = calendar.get(plan.recordId)
        if (plan.before == null && current != null || plan.before != null && current == null ||
            plan.before != null && current?.revision == plan.before.revision && current != plan.before)
            return fail("REVISION_CONFLICT", "The selected event changed or is no longer available")
        val preview = previewFor(plan, current?.revision ?: 0L)
        if (proposal.scope.fields != preview.changes.map { it.field }.toSet()) return fail("INVALID_SCOPE", "The field scope does not match this exact calendar change")
        return Outcome.Success(preview)
    }
    override suspend fun execute(proposal: ToolProposal, approvedPreview: PhoneActionPreview): Outcome<List<RecordRef>> {
        val preview = when (val checked = preview(proposal)) { is Outcome.Success -> checked.value; is Outcome.Failure -> return checked; is Outcome.Unsupported -> return checked }
        if (preview != approvedPreview || preview.hasConflict) return fail("REVISION_CONFLICT", "The event changed after approval; nothing was overwritten")
        val plan = plans.get(proposal.actionId) ?: return fail("MISSING_PLAN", "The reviewed calendar plan is unavailable")
        val result = if (operation == PhoneOperation.DELETE_RECORD) calendar.delete(plan.recordId, plan.before!!.revision) else calendar.save(plan.after!!, plan.before?.revision ?: 0L)
        return when (result) {
            is WriteResult.Saved -> Outcome.Success(listOf(RecordRef(RecordKind.CALENDAR_EVENT, plan.recordId)))
            is WriteResult.Conflict -> fail("REVISION_CONFLICT", "The event changed after review")
            is WriteResult.Failed -> Outcome.Failure(result.error)
            is WriteResult.Rejected -> fail("VALIDATION_FAILED", "The calendar store rejected this change")
            WriteResult.Missing -> fail("RECORD_MISSING", "The event is no longer available")
        }
    }
    companion object {
        fun previewFor(plan: CalendarMutationPlan, currentRevision: Long = plan.before?.revision ?: 0L): PhoneActionPreview {
            require(valid(plan))
            fun fields(event: CalendarEvent?): Map<String, String?> = mapOf("title" to event?.title, "schedule" to event?.schedule?.let { Json.encodeToString(it) }, "location" to event?.location,
                "notes" to event?.notes, "reminderMinutesBefore" to event?.reminderMinutesBefore?.toString(), "archived" to event?.archived?.toString())
            val before = fields(plan.before); val after = fields(plan.after)
            val changes = before.keys.filter { before[it] != after[it] || plan.before == null || plan.after == null }.map { PhoneFieldChange(it, before[it], after[it]) }
            return PhoneActionPreview(plan.after?.title ?: plan.before!!.title, changes, plan.before?.revision ?: 0L, currentRevision)
        }
        private fun valid(plan: CalendarMutationPlan): Boolean {
            if (plan.before?.id?.let { it != plan.recordId } == true || plan.after?.id?.let { it != plan.recordId } == true) return false
            return when (plan.operation) {
                PhoneOperation.CREATE_RECORD -> plan.before == null && plan.after != null && plan.after.revision == 0L
                PhoneOperation.UPDATE_RECORD -> plan.before != null && plan.after != null && plan.before.revision > 0 && plan.before.revision == plan.after.revision &&
                    plan.before.createdAtEpochMillis == plan.after.createdAtEpochMillis && plan.before.updatedAtEpochMillis == plan.after.updatedAtEpochMillis
                PhoneOperation.DELETE_RECORD -> plan.before != null && plan.before.revision > 0 && plan.after == null
                else -> false
            }
        }
        private fun fail(code: String, message: String) = Outcome.Failure(AppError("phonebroker", "calendar_mutation", code, message))
    }
}
