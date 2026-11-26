package com.pocketbotwin.app

import com.pocketbotwin.core.model.*
import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** A remote ancestor may appear in several separate local branch projections. */
internal object HermesHistoryProjection {
    fun messageId(conversationId: ConversationId, nodeId: NodeId, remoteSessionId: String, remoteMessageId: String): MessageId {
        val identity = JsonArray(listOf(conversationId.value, nodeId.value, remoteSessionId, remoteMessageId).map(::JsonPrimitive)).toString()
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
        return MessageId("remote-$hash")
    }
    /** Read-only compatibility lookup for projections saved before branch-scoped IDs. */
    fun legacyMessageId(nodeId: NodeId, remoteSessionId: String, remoteMessageId: String): MessageId {
        val identity = "${nodeId.value}|$remoteSessionId|$remoteMessageId"
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
        return MessageId("remote-$hash")
    }
    fun isSameMessage(existing: Message, incoming: Message): Boolean =
        existing.id == incoming.id && existing.conversationId == incoming.conversationId &&
            existing.role == incoming.role && existing.text == incoming.text &&
            existing.requestId == incoming.requestId && existing.attachmentIds == incoming.attachmentIds &&
            existing.cards == incoming.cards && existing.alternativeToMessageId == incoming.alternativeToMessageId

    /** Counts raw wire rows, including tools and discarded reasoning/commentary. */
    class Budget(private val maxPages: Int = 32, private val maxRawRows: Int = 2000) {
        private var pages = 0
        private var rawRows = 0
        init { require(maxPages > 0 && maxRawRows > 0) }
        fun acceptPage(returned: Int): Boolean {
            if (returned !in 0..100 || pages >= maxPages || returned > maxRawRows - rawRows) return false
            pages++; rawRows += returned
            return true
        }
    }
}
