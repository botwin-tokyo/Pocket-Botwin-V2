package com.pocketbotwin.app

import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.pocketbotwin.core.contracts.*
import com.pocketbotwin.core.model.*
import com.pocketbotwin.feature.home.*
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SharedHistoryJourneyTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    @Test fun sharedSelectorOpensExactThreadAndPreservesPreviousDraft() {
        val app = ApplicationProvider.getApplicationContext<PocketApplication>()
        val home = HomeRepository.open(app, demo = true)
        val previous = runBlocking { home.createConversation("Device draft") }
        var opened: String? = null
        var sharedLocal: ConversationId? = null
        val source = object : SharedConversations {
            override val connectionId = ConnectionId("synthetic-companion")
            override suspend fun list(offset: Int) = Outcome.Success(SharedConversationPage(listOf(SharedConversationRow("hermes-exact-thread", "Shared desktop conversation", "cli")), false, 1))
            override suspend fun open(row: SharedConversationRow): Outcome<SharedConversationView> {
                opened = row.id
                val c = home.createConversation(row.title)
                sharedLocal = c.id
                val m = SessionMapping(c.id, connectionId, NodeId("synthetic-node"), "owner", row.id)
                val saved = home.cacheShared(m, row.id, row.title, false, listOf(Message(MessageId("shared-ui"), c.id, MessageRole.ASSISTANT, "Reply from desktop")), null, false, 1, false) as WriteResult.Saved
                return Outcome.Success(SharedConversationView(saved.value, false))
            }
            override suspend fun refresh(local: ConversationId, older: Boolean) = Outcome.Success(SharedConversationView(home.getConversation(local)!!, false))
        }
        rule.runOnUiThread { rule.activity.setContent { MaterialTheme { HomeScreen(home, "Agent", sharedConversations = source) } } }
        rule.waitUntil(20_000) { rule.onAllNodesWithTag("chat-composer").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("chat-composer").performTextReplacement("Keep this local draft")
        rule.onNodeWithText("History").performClick()
        rule.waitUntil(20_000) { rule.onAllNodesWithText("Shared desktop conversation").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Shared desktop conversation").performClick()
        rule.waitUntil(20_000) { rule.onAllNodesWithText("Reply from desktop").fetchSemanticsNodes().isNotEmpty() }
        assertEquals("hermes-exact-thread", opened)
        assertEquals("Keep this local draft", runBlocking { home.getDraft(previous.id).text })
        rule.onNodeWithTag("chat-composer").performTextReplacement("Continue from phone")
        rule.onNodeWithText("History").performClick(); rule.onNodeWithText("Device history").performClick()
        rule.onNodeWithText("Device draft").performClick()
        rule.waitUntil(20_000) { rule.onAllNodesWithText("Keep this local draft", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("Continue from phone", runBlocking { home.getDraft(sharedLocal!!).text })
    }
}
