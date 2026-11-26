package com.pocketbotwin.feature.home

import androidx.room.withTransaction
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.data.*
import kotlinx.serialization.encodeToString

/** Remote aliases are cache indexes, never replacement session authorities. */
suspend fun HomeRepository.sharedLocal(connection: ConnectionId, remote: String): ConversationId? =
    dao.state("shared:${connection.value}:$remote")?.value?.let(::ConversationId)?.takeIf { getConversation(it) != null }
        ?: dao.sessions(connection.value).map { json.decodeFromString<SessionMapping>(it.payload) }.firstOrNull { it.remoteSessionId == remote }?.localConversationId?.takeIf { getConversation(it) != null }

suspend fun HomeRepository.sharedOffset(local: ConversationId): Int = dao.state("shared-offset:${local.value}")?.value?.toIntOrNull() ?: 0
suspend fun HomeRepository.sharedHasOlder(local: ConversationId): Boolean = dao.state("shared-more:${local.value}")?.value == "true"

/** One transaction updates the visible cache, successor binding and aliases; drafts/runs keep identity. */
suspend fun HomeRepository.cacheShared(
    mapping: SessionMapping, requestedRemote: String, title: String, readOnly: Boolean,
    messages: List<Message>, expected: SessionMapping?, older: Boolean, offset: Int, hasMore: Boolean,
    confirmedRequests: Set<RequestId> = emptySet(),
): WriteResult<Conversation> = database.withTransaction {
    val local = mapping.localConversationId
    val current = getConversation(local)
    if (activeRun()?.conversationId == local) return@withTransaction WriteResult.Rejected(listOf(ValidationIssue("run", "ACTIVE_RUN", "The active task is updating this conversation; shared history will refresh when it finishes")))
    if (current?.connectionId?.let { it != mapping.connectionId } == true || getSessionMapping(local, mapping.connectionId) != expected)
        return@withTransaction WriteResult.Rejected(listOf(ValidationIssue("session", "AUTHORITY_CHANGED", "The conversation binding changed; reopen shared history")))
    if (expected != null && (expected.nodeId != mapping.nodeId || expected.remoteProfile != mapping.remoteProfile))
        return@withTransaction WriteResult.Rejected(listOf(ValidationIssue("session", "AUTHORITY_CHANGED", "A different companion cannot replace this history")))
    val collision = sharedLocal(mapping.connectionId, mapping.remoteSessionId)
    if (collision != null && collision != local) return@withTransaction WriteResult.Rejected(listOf(ValidationIssue("session", "SUCCESSOR_ALREADY_OPEN", "The continued thread already has a local draft. Open it from shared history; this draft remains in device history.")))
    if (dao.state("deleted_conversation:${local.value}") != null) return@withTransaction WriteResult.Missing
    require(messages.size <= 500 && messages.all { it.conversationId == local && it.id.value.startsWith("shared-") && it.text.length <= ContractLimits.MAX_MESSAGE_CHARACTERS })
    val saved = (current ?: Conversation(local, title, now(), now(), connectionId = mapping.connectionId)).copy(
        title = title.take(500).ifBlank { "Shared conversation" }, connectionId = mapping.connectionId, readOnly = readOnly, updatedAtEpochMillis = now(), revision = (current?.revision ?: 0) + 1)
    // Put conversation before child messages, without taking a history archive of stale cache rows.
    dao.putConversation(ConversationEntity(local.value, saved.title, saved.updatedAtEpochMillis, saved.archived, saved.revision, json.encodeToString(saved)))
    if (expected != null && expected.remoteSessionId != mapping.remoteSessionId) dao.deleteSharedMessages(local.value)
    if (!older) dao.deleteSharedRunMessages(local.value)
    // Carry local image files into the authoritative bubble by verified content identity.
    val imagesByHash=mutableMapOf<String,AttachmentId>()
    messages.forEach { incoming ->
        dao.message(incoming.id.value)?.let { row ->
            json.decodeFromString<Message>(row.payload).attachmentIds.forEach { id -> getAttachment(id)?.sha256?.let { imagesByHash[it]=id } }
        }
    }
    confirmedRequests.forEach { request ->
        dao.requestMessages(request.value).forEach { row ->
            json.decodeFromString<Message>(row.payload).attachmentIds.forEach { id ->
                getAttachment(id)?.sha256?.let { imagesByHash[it]=id }
            }
        }
    }
    val projected=messages.map {message ->
        val localImages=message.remoteImageIds.mapNotNull {imagesByHash[it]}
        if(localImages.isNotEmpty() && localImages.size==message.remoteImageIds.size)message.copy(attachmentIds=localImages) else message
    }
    projected.forEach { put(it) }
    // Only remove local bubbles when the page proves BOTH sides of that exact completed run are present.
    confirmedRequests.forEach { request ->
        val run = getRun(request)
        // Keep the local image bubble until remote history supplies an unambiguous media mapping.
        val hasImages = dao.requestMessages(request.value).any { json.decodeFromString<Message>(it.payload).attachmentIds.isNotEmpty() }
        if (run?.conversationId == local && run.state == RunState.COMPLETED && (!hasImages || projected.any { it.role==MessageRole.USER && it.attachmentIds.isNotEmpty() &&
                dao.requestMessages(request.value).any { row -> json.decodeFromString<Message>(row.payload).attachmentIds.toSet()==it.attachmentIds.toSet() } })) dao.deleteRequestMessages(request.value)
    }
    dao.putSession(SessionEntity(local.value, mapping.connectionId.value, json.encodeToString(mapping)))
    for (remote in listOfNotNull(requestedRemote, expected?.remoteSessionId, mapping.remoteSessionId).distinct())
        dao.putState(HomeStateEntity("shared:${mapping.connectionId.value}:$remote", local.value))
    dao.putState(HomeStateEntity("shared-offset:${local.value}", offset.toString()))
    dao.putState(HomeStateEntity("shared-more:${local.value}", hasMore.toString()))
    WriteResult.Saved(saved)
}
