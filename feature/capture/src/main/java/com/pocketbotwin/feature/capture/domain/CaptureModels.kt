package com.pocketbotwin.feature.capture.domain

import com.pocketbotwin.core.contracts.NoteRepository
import com.pocketbotwin.core.model.*
import kotlinx.serialization.Serializable
import java.security.MessageDigest

sealed interface CaptureDestination {
    data object LocalDraft : CaptureDestination
    data class VerifiedEndpoint(val label: String, val endpoint: EndpointIdentity, val capabilities: CapabilitySnapshot) : CaptureDestination
}

data class ReviewedCapture(
    val reviewedText: String,
    val attachments: List<Attachment>,
    val provenance: List<Provenance>,
    val destination: CaptureDestination,
    val selectionId: String,
)

@Serializable data class CaptureDraft(
    val operationId: String,
    val attachment: Attachment? = null,
    val reviewedText: String = "",
    val includeText: Boolean = false,
    val includeFile: Boolean = false,
    val noteTitle: String = "Captured note",
    val savedNoteId: RecordId? = null,
    val ocrEngine: String? = null,
    val textProvenance: List<Provenance> = emptyList(),
    val attachedSelectionId: String? = null,
)

object CaptureSelection {
    const val MAX_REVIEW_CHARACTERS = 100_000
    const val MAX_LOCAL_BYTES = 20L * 1024 * 1024
    val textMimeTypes=setOf("text/plain","text/markdown","text/csv","application/json","application/xml","text/xml")
    const val DOCX="application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    val supportedMimeTypes = textMimeTypes + DOCX + setOf("image/jpeg", "image/png", "image/webp", "image/gif", "image/heic", "image/heif", "application/pdf", "text/plain")
    fun acceptsFile(attachment: Attachment, destination: CaptureDestination, now: Long): Boolean = when (destination) {
        CaptureDestination.LocalDraft -> attachment.mimeType in supportedMimeTypes && attachment.sizeBytes in 1..MAX_LOCAL_BYTES
        is CaptureDestination.VerifiedEndpoint ->
            (destination.capabilities.expiresAtEpochMillis?.let { now < it } != false) &&
            destination.capabilities.attachmentPolicy.accepts(attachment) &&
            (!attachment.mimeType.startsWith("image/") || destination.capabilities.supports(Capability.IMAGES, now))
    }
    fun review(draft: CaptureDraft, destination: CaptureDestination, now: Long): Outcome<ReviewedCapture> {
        val text = if (draft.includeText) draft.reviewedText else ""
        if (text.length > MAX_REVIEW_CHARACTERS) return Outcome.Unsupported("Reduce selected text to $MAX_REVIEW_CHARACTERS characters.")
        val file = draft.attachment?.takeIf { draft.includeFile }
        if (file != null && !acceptsFile(file, destination, now)) return Outcome.Unsupported("This destination has not verified support for this file type or size. Text can be selected separately.")
        if (text.isBlank() && file == null) return Outcome.Unsupported("Select reviewed text or the original file first.")
        val selectionId = selectionId(draft, destination)
        return Outcome.Success(ReviewedCapture(text, listOfNotNull(file), ((if (draft.includeText) draft.textProvenance else emptyList()) + listOfNotNull(file?.provenance)).distinct(), destination, selectionId))
    }
    fun selectionId(draft: CaptureDraft, destination: CaptureDestination): String {
        val bytes = buildString {
            fun add(value: String) { append(value.length).append(':').append(value) }
            add(draft.operationId)
            add(if (draft.includeText) draft.reviewedText else "")
            add(if (draft.includeFile) draft.attachment?.id?.value.orEmpty() else "")
            add(when (destination) { CaptureDestination.LocalDraft -> "local"; is CaptureDestination.VerifiedEndpoint -> "${destination.capabilities.connectionId.value}|${destination.endpoint}" })
        }.toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/** One stable local record per explicit capture save; process restarts never silently duplicate a note. */
class CaptureNoteWriter(private val notes: NoteRepository) {
    suspend fun save(draft: CaptureDraft): WriteResult<Note> {
        if (draft.reviewedText.isBlank()) return WriteResult.Rejected(listOf(ValidationIssue("body", "EMPTY", "Enter or recognize text before saving a note.")))
        val digest = MessageDigest.getInstance("SHA-256").digest(draft.operationId.toByteArray()).joinToString("") { "%02x".format(it) }
        val id = RecordId("capture-$digest")
        val provenance = draft.textProvenance
        val existing = notes.get(id)
        if (existing != null) {
            return if (existing.title == draft.noteTitle.trim() && existing.body == draft.reviewedText && existing.provenance == provenance)
                WriteResult.Saved(existing) else WriteResult.Conflict(existing)
        }
        return when (val result = notes.save(Note(id = id, title = draft.noteTitle.trim(), body = draft.reviewedText, provenance = provenance), 0)) {
            is WriteResult.Conflict -> if (result.current.body == draft.reviewedText && result.current.title == draft.noteTitle.trim() && result.current.provenance == provenance)
                WriteResult.Saved(result.current) else result
            else -> result
        }
    }
}
