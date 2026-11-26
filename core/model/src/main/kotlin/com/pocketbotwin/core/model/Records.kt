package com.pocketbotwin.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable enum class RecordKind { CONVERSATION, CALENDAR_EVENT, TASK_LIST, LIST_ITEM, NOTE, CONTACT, MEETING, UNKNOWN }
@Serializable data class RecordRef(val kind: RecordKind, val id: RecordId)
@Serializable data class Provenance(val source: String, val sourceId: String? = null, val capturedAtEpochMillis: Long? = null)
@Serializable data class Conversation(
    val id: ConversationId,
    val title: String,
    val createdAtEpochMillis: Long = 0,
    val updatedAtEpochMillis: Long = 0,
    val archived: Boolean = false,
    val revision: Long = 0,
    val connectionId: ConnectionId? = null,
    val readOnly: Boolean = false,
)
@Serializable enum class MessageRole { USER, ASSISTANT, SYSTEM }
@Serializable data class Message(
    val id: MessageId,
    val conversationId: ConversationId,
    val role: MessageRole,
    val text: String,
    val createdAtEpochMillis: Long = 0,
    val requestId: RequestId? = null,
    val attachmentIds: List<AttachmentId> = emptyList(),
    val cards: List<CardEnvelope> = emptyList(),
    val alternativeToMessageId: MessageId? = null,
    val remoteImageIds: List<String> = emptyList(),
)
@Serializable data class Draft(
    val conversationId: ConversationId,
    val text: String = "",
    val attachmentIds: List<AttachmentId> = emptyList(),
    val revision: Long = 0,
    val updatedAtEpochMillis: Long = 0,
)
@Serializable enum class SaveStatus { SAVED, SAVING, ERROR }
@Serializable data class Attachment(
    val id: AttachmentId,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val localContentRef: String,
    val sha256: String? = null,
    val provenance: Provenance? = null,
)
@Serializable sealed interface EventSchedule {
    @Serializable @SerialName("timed") data class Timed(val startEpochMillis: Long, val endEpochMillis: Long, val timeZoneId: String) : EventSchedule
    /** End is exclusive, so a one-day event has endDateExclusive = startDate + 1 day. */
    @Serializable @SerialName("all_day") data class AllDay(val startDate: String, val endDateExclusive: String) : EventSchedule
}
@Serializable data class CalendarEvent(
    val id: RecordId,
    val title: String,
    val schedule: EventSchedule,
    val location: String = "",
    val notes: String = "",
    val reminderMinutesBefore: Int? = null,
    val createdAtEpochMillis: Long = 0,
    val updatedAtEpochMillis: Long = 0,
    val revision: Long = 0,
    val archived: Boolean = false,
)
@Serializable data class TaskList(
    val id: RecordId,
    val title: String,
    val createdAtEpochMillis: Long = 0,
    val updatedAtEpochMillis: Long = 0,
    val revision: Long = 0,
    val archived: Boolean = false,
)
@Serializable data class ListItem(
    val id: RecordId,
    val listId: RecordId,
    val title: String,
    val completed: Boolean = false,
    val position: Long = 0,
    val dueDate: String? = null,
    val notes: String = "",
    val createdAtEpochMillis: Long = 0,
    val updatedAtEpochMillis: Long = 0,
    val revision: Long = 0,
)
@Serializable data class Note(
    val id: RecordId,
    val title: String,
    val body: String = "",
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val createdAtEpochMillis: Long = 0,
    val updatedAtEpochMillis: Long = 0,
    val revision: Long = 0,
    val provenance: List<Provenance> = emptyList(),
    val conflictOf: RecordId? = null,
)
@Serializable data class ContactField(val value: String, val label: String = "")
@Serializable data class ContactSourceLink(val provider: String, val lookupKey: String, val importedAtEpochMillis: Long)
@Serializable data class Contact(
    val id: RecordId,
    val displayName: String,
    val phones: List<ContactField> = emptyList(),
    val emails: List<ContactField> = emptyList(),
    val organization: String = "",
    val notes: String = "",
    val sourceLinks: List<ContactSourceLink> = emptyList(),
    val createdAtEpochMillis: Long = 0,
    val updatedAtEpochMillis: Long = 0,
    val revision: Long = 0,
    val archived: Boolean = false,
)
/** Display-only envelope. It never carries executable code, intents or provider tool payloads. */
@Serializable data class CardEnvelope(
    val schemaVersion: Int = CONTRACT_VERSION,
    val type: String,
    val title: String,
    val fallbackText: String,
    val recordRef: RecordRef? = null,
    val fields: Map<String, String> = emptyMap(),
)
sealed interface CardPresentation {
    data class Record(val title: String, val text: String, val ref: RecordRef, val fields: Map<String, String>) : CardPresentation
    data class Text(val text: String) : CardPresentation
}
object CardValidator {
    private val kinds = mapOf("schedule" to RecordKind.CALENDAR_EVENT, "note" to RecordKind.NOTE, "list" to RecordKind.TASK_LIST, "contact" to RecordKind.CONTACT)
    fun present(card: CardEnvelope): CardPresentation {
        val fallback = card.fallbackText.take(ContractLimits.MAX_CARD_CHARACTERS).filter { !it.isISOControl() || it == '\n' || it == '\t' }.ifBlank { "Content unavailable" }
        val expected = kinds[card.type]
        if (card.schemaVersion != CONTRACT_VERSION || expected == null || card.recordRef == null || card.recordRef.kind != expected || card.title.length > 500 || card.fields.size > 20 || card.fields.values.sumOf { it.length } > ContractLimits.MAX_CARD_CHARACTERS)
            return CardPresentation.Text(fallback)
        return CardPresentation.Record(card.title, fallback, card.recordRef, card.fields)
    }
}
sealed interface WriteResult<out T> {
    data class Saved<T>(val value: T) : WriteResult<T>
    data class Conflict<T>(val current: T) : WriteResult<T>
    data class Rejected(val issues: List<ValidationIssue>) : WriteResult<Nothing>
    data class Failed(val error: AppError) : WriteResult<Nothing>
    data object Missing : WriteResult<Nothing>
}
@Serializable data class ExportManifest(
    val schemaVersion: Int = CONTRACT_VERSION,
    val createdAtEpochMillis: Long,
    val collectionCounts: Map<String, Int>,
    val recordIds: List<RecordRef> = emptyList(),
    val attachmentHashes: Map<String, String> = emptyMap(),
    val exclusions: List<String> = listOf("credentials", "authentication", "signing_material", "temporary_audio", "raw_diagnostics"),
)
