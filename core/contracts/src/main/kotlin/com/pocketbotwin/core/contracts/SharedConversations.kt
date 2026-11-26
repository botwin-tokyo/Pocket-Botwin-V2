package com.pocketbotwin.core.contracts

import com.pocketbotwin.core.model.*

data class SharedConversationRow(val id: String, val title: String, val source: String)
data class SharedConversationPage(val items: List<SharedConversationRow>, val hasMore: Boolean, val nextOffset: Int)
data class SharedConversationView(val conversation: Conversation, val hasOlder: Boolean)

/** Home knows only this projection port; protocol, credentials and remote control stay outside it. */
interface SharedConversations {
    val connectionId: ConnectionId
    suspend fun list(offset: Int = 0): Outcome<SharedConversationPage>
    suspend fun open(row: SharedConversationRow): Outcome<SharedConversationView>
    suspend fun refresh(local: ConversationId, older: Boolean = false): Outcome<SharedConversationView>
}
