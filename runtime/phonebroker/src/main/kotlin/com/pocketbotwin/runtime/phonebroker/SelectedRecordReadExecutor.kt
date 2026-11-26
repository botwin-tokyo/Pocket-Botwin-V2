package com.pocketbotwin.runtime.phonebroker

import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import kotlinx.serialization.json.*

/** Grants are produced only by local selection UI. No remote request can enumerate these repositories. */
fun interface SelectedRecordGrantSource { fun current(): ActionScope? }
class SelectedRecordReadExecutor(
    private val grants: SelectedRecordGrantSource,
    private val notes: NoteRepository? = null,
    private val calendar: CalendarRepository? = null,
    private val lists: ListsRepository? = null,
    private val contacts: ContactsRepository? = null,
) : PhoneActionExecutor {
    override val operation = PhoneOperation.READ_SELECTED_RECORDS
    override val allowedFields = setOf("title", "body", "pinned", "archived", "schedule", "location", "notes", "displayName", "phones", "emails", "organization")
    override suspend fun preview(proposal: ToolProposal): Outcome<PhoneActionPreview> {
        val grant = grants.current() ?: return fail("SELECTION_REQUIRED", "Select the exact local record and fields before requesting phone access")
        if (proposal.operation != operation || proposal.scope.records.size != 1 || proposal.scope.records.any { it !in grant.records } ||
            !grant.fields.containsAll(proposal.scope.fields) || proposal.scope.maxBytes > grant.maxBytes)
            return fail("SELECTION_MISMATCH", "This request exceeds the locally selected records or fields")
        val ref = proposal.scope.records.single()
        val snapshot: Snapshot = when (ref.kind) {
            RecordKind.NOTE -> {
                val note = notes?.get(ref.id) ?: return fail("RECORD_MISSING", "The selected note is unavailable")
                Snapshot(note.title, note.revision, buildJsonObject { put("title", note.title); put("body", note.body); put("pinned", note.pinned); put("archived", note.archived) })
            }
            RecordKind.CALENDAR_EVENT -> {
                val event = calendar?.get(ref.id) ?: return fail("RECORD_MISSING", "The selected event is unavailable")
                Snapshot(event.title, event.revision, buildJsonObject {
                    put("title", event.title); put("location", event.location); put("notes", event.notes); put("archived", event.archived)
                    put("schedule", when (val schedule = event.schedule) {
                        is EventSchedule.Timed -> buildJsonObject { put("kind", "timed"); put("startEpochMillis", schedule.startEpochMillis); put("endEpochMillis", schedule.endEpochMillis); put("timeZoneId", schedule.timeZoneId) }
                        is EventSchedule.AllDay -> buildJsonObject { put("kind", "allDay"); put("startDate", schedule.startDate); put("endDateExclusive", schedule.endDateExclusive) }
                    })
                })
            }
            RecordKind.TASK_LIST -> {
                val list = lists?.getList(ref.id) ?: return fail("RECORD_MISSING", "The selected list is unavailable")
                Snapshot(list.title, list.revision, buildJsonObject { put("title", list.title); put("archived", list.archived) })
            }
            RecordKind.CONTACT -> {
                val contact = contacts?.get(ref.id) ?: return fail("RECORD_MISSING", "The selected contact is unavailable")
                Snapshot(contact.displayName, contact.revision, buildJsonObject {
                    put("displayName", contact.displayName); put("organization", contact.organization); put("notes", contact.notes); put("archived", contact.archived)
                    put("phones", JsonArray(contact.phones.map { buildJsonObject { put("value", it.value); put("label", it.label) } }))
                    put("emails", JsonArray(contact.emails.map { buildJsonObject { put("value", it.value); put("label", it.label) } }))
                })
            }
            else -> return Outcome.Unsupported("That record type does not have an installed selected-read handler")
        }
        if (!snapshot.fields.keys.containsAll(proposal.scope.fields)) return fail("INVALID_FIELDS", "The selected record does not support those fields")
        val content = buildJsonObject {
            put("kind", ref.kind.name); put("id", ref.id.value); put("revision", snapshot.revision)
            put("fields", JsonObject(snapshot.fields.filterKeys { it in proposal.scope.fields }))
        }.toString()
        if (content.toByteArray().size > minOf(proposal.scope.maxBytes, grant.maxBytes)) return fail("SCOPE_TOO_LARGE", "The selected fields exceed this request's output limit")
        return Outcome.Success(PhoneActionPreview(snapshot.label.take(500).ifBlank { "Selected record" }, expectedRevision = proposal.expectedRevision,
            currentRevision = snapshot.revision, selectedContent = content))
    }
    override suspend fun execute(proposal: ToolProposal, approvedPreview: PhoneActionPreview): Outcome<List<RecordRef>> = when (val current = preview(proposal)) {
        is Outcome.Success -> if (current.value == approvedPreview && !current.value.hasConflict) Outcome.Success(proposal.scope.records)
            else fail("REVISION_CONFLICT", "The selected data changed after review. Nothing was shared")
        is Outcome.Failure -> current
        is Outcome.Unsupported -> current
    }
    private data class Snapshot(val label: String, val revision: Long, val fields: JsonObject)
    private fun fail(code: String, message: String) = Outcome.Failure(AppError("phonebroker", "selected_read", code, message))
}

/** Route typed record operations without granting all handlers the same resource kind. */
class RecordKindPhoneExecutor(
    override val operation: PhoneOperation,
    private val handlers: Map<RecordKind, PhoneActionExecutor>,
) : PhoneActionExecutor {
    init { require(handlers.isNotEmpty() && handlers.values.all { it.operation == operation }) }
    override val allowedFields = handlers.values.flatMap { it.allowedFields }.toSet()
    private fun handler(proposal: ToolProposal): PhoneActionExecutor? = proposal.scope.records.singleOrNull()?.kind?.let(handlers::get)
    override suspend fun preview(proposal: ToolProposal) = handler(proposal)?.preview(proposal) ?: Outcome.Unsupported("No typed handler is installed for this selected record")
    override suspend fun execute(proposal: ToolProposal, approvedPreview: PhoneActionPreview) = handler(proposal)?.execute(proposal, approvedPreview) ?: Outcome.Unsupported("No typed handler is installed for this selected record")
}
