package com.pocketbotwin.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable data class SharedNoteValues(val title: String = "", val body: String = "", val category: String? = null, val tags: List<String> = emptyList()) {
    fun validation(): String? = when {
        title.length > 1000 -> "Title must be at most 1000 characters"
        body.length > 2_000_000 -> "Note body exceeds the supported size"
        (category?.length ?: 0) > 200 -> "Category must be at most 200 characters"
        tags.size > 100 || tags.any { it.isBlank() || it.length > 100 } -> "Use at most 100 tags of 1–100 characters"
        else -> null
    }
}
@Serializable data class NoteDelivery(val status: String = "unknown", val revision: Long? = null, val acknowledgedRevision: Long? = null, val hasError: Boolean = false)
@Serializable data class SharedNote(val id: String, val revision: Long, val values: SharedNoteValues,
    val pinned: Boolean, val archived: Boolean, val trashed: Boolean, val updatedAt: Long,
    val backup: NoteDelivery = NoteDelivery(), val memory: NoteDelivery = NoteDelivery())
@Serializable data class SharedNoteFilter(val collection: String = "all", val query: String = "", val category: String? = null, val tags: List<String> = emptyList())
@Serializable data class SharedNoteDraft(val identity: String, val base: SharedNote? = null, val values: SharedNoteValues = base?.values ?: SharedNoteValues())
@Serializable enum class NoteWriteState { PREPARED, SENDING, SUCCEEDED, REJECTED, UNCERTAIN }
@Serializable data class NoteWrite(val key: String, val operation: String, val payload: JsonObject,
    val state: NoteWriteState = NoteWriteState.PREPARED, val message: String = "", val result: kotlinx.serialization.json.JsonElement? = null, val draftIdentity: String? = null)
